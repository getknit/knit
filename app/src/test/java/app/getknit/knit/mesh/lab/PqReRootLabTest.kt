package app.getknit.knit.mesh.lab

import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.protocol.Protocol
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A classical pair going post-quantum, and what must stay readable across it, between real stacks (ADR 2026-11.d97g; the
 * pqxdh contract §6 and §8, revisions 11, 13 and 21, as the session set reads them): the responder behind the initiator's
 * clock entering the set at its seal, an anchored v4 init outliving its KEM prekey, and the local-epoch sweep after a quiet
 * pair moved to a v4 session. The `CTL_PQ_ROOT` re-root these cases were first written around is deleted (the session-set
 * contract §9, revision 186), with the three cases that pinned it. [PqSessionLabTest] holds the crossings.
 *
 * Every node here has no board, for the reason [PqSessionLabTest] gives. The asks' grace and the reset floors run on the lab
 * clock and move with a jump and a poke ([LabNode.reoffer]); the open path's floors run on the wall clock and are never moved.
 */
@RunWith(RobolectricTestRunner::class)
class PqReRootLabTest {
    private lateinit var lab: MeshLab

    @get:Rule
    val chaos = LabChaos.rule()

    @Before
    fun setUp() {
        lab = MeshLab()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    // --- 1. the responder behind the initiator's clock ---

    /**
     * Revision 11's case, read in the session set: the responder of a classical root holds `establishedAt` on the initiator's
     * clock, which runs [SKEW_MS] ahead of its own — past `MAX_FUTURE_SKEW_MS`. Ready toward the initiator (which is not
     * ready toward it), it enters the set at its next seal (its peer's key is pinned, contract §1) and starts a v4 session
     * there: §8 compares no two clocks, so revision 11's skew wait has no counterpart (§9), and the initiator takes the v4
     * session from that frame.
     *
     * Oracle: the responder in the set at its first seal inside the old window, and the pair converges on the
     * responder's post-quantum session once the clocks agree again (the initiator's frames are future-stamped to the responder's
     * custody while the skew lasts, so the oracle runs after it).
     */
    @Test
    fun aResponderBehindTheInitiatorsClockEntersTheSetAtItsSealWithNoSkewWait() =
        runBlocking {
            val (smaller, larger) = bySize(lab.node("alice", board = false), lab.node("bob", board = false))
            // The smaller initiates; the responder enters the session set at its own seal, which starts its v4 session.
            val (initiator, responder) = smaller to larger
            lab.link(initiator, responder)
            lab.awaitAcquainted(initiator, responder)
            lab.befriend(initiator, responder)
            // The initiator's clock jumps ahead (never back): from here its frames are future-stamped to the responder's
            // custody, which refuses them, so no step waits on custody parity until the clocks agree again.
            lab.unlink(initiator, responder)
            lab.clock.skew(initiator.name, SKEW_MS)
            lab.link(initiator, responder)
            assertTrue(initiator.sendDm(responder, "classical, from ahead"))
            lab.await(1) { responder.count(initiator, "classical, from ahead") }
            assertTrue(responder.sendDm(initiator, "classical, from behind"))
            lab.await(1) { initiator.count(responder, "classical, from behind") }
            val establishedAt = checkNotNull(responder.ratchetRow(initiator)).establishedAt
            assertTrue("the responder's era is on the initiator's clock", establishedAt > responder.now())

            // Both go post-quantum; the initiator's frame, published on its clock, is within the skew bound of the
            // responder's once the calendar has moved a little.
            lab.goPostQuantum(initiator, responder)
            lab.clock.advance(SKEW_MS - Protocol.MAX_FUTURE_SKEW_MS + PQ_SLACK_MS)
            lab.link(initiator, responder) { responder.transport.lossy(initiator.transport) { it.isPqKeys() } }
            lab.awaitPinned(responder, initiator, initiator.publishedVersion())
            assertTrue("still inside the skew window", responder.now() <= establishedAt + Protocol.MAX_FUTURE_SKEW_MS)

            // In the session set (contract §1, §8) the responder enters at this seal and starts its v4 session at once: no
            // rule compares its clock with the initiator's, so there is no skew wait (§9 deletes revision 11's).
            assertTrue(responder.sendDm(initiator, "inside the skew"))
            responder.reoffer()
            lab.await(1) { initiator.count(responder, "inside the skew") }
            assertTrue("the responder entered the set at its seal", responder.sessionSetWith(initiator) != null)

            lab.clock.advance(establishedAt + Protocol.MAX_FUTURE_SKEW_MS - responder.now() + PQ_SLACK_MS)
            assertTrue(responder.sendDm(initiator, "past the skew"))
            lab.awaitOneRoot(initiator, responder)
            assertTrue(
                "the responder's v4 session, started at its seal on entering the set",
                responder.rootIsPq(initiator) && responder.ratchetRow(initiator)?.weAreInitiator == true,
            )

            // The responder's clock catches up (forward), and past its seen window a re-link lets custody hand it what it
            // refused as future-stamped (inside the window the router takes each re-serve for the copy it delivered).
            lab.unlink(initiator, responder)
            lab.clock.skew(responder.name, SKEW_MS)
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + PQ_SLACK_MS)
            lab.link(initiator, responder)
            lab.assertConverged(listOf(initiator, responder), atLeast = 4, conversation = dmThreadOf(initiator, responder))
        }

    // --- 2. a KEM prekey rotated out under an anchored init ---

    /**
     * Revision 13 (the `pe = 0` base): Bob opens to Alice v4 against her newest X25519 prekey and a KEM prekey four
     * rotations old (his `pqkeys` frame from her first publish is still within its 28 days, while her re-flooded profile
     * gave him each new X25519 prekey). Alice resolves the init; her answers never reach Bob, so he stays unconfirmed and
     * every frame he seals rides the init at `pe = 0`. Two more rotations retire that KEM prekey (five kept) and keep the
     * X25519 one, and the frames Bob sealed meanwhile are re-served from his custody.
     *
     * Rotations are driven by hand, not by a five-week jump and a heal, whose ratchet sweep would judge the calendar by a
     * clock the open path does not run on (as `SessionLabTest`'s #174 scenarios do).
     *
     * Oracle: the re-served `pe = 0` frames open, none dropped `EPOCH_GONE`, and the pair converges once Alice's answers
     * flow.
     */
    @Test
    fun anAnchoredV4InitsFramesOpenAfterItsKemPrekeyRotatesOut() =
        runBlocking {
            val alice = lab.pqNode("alice")
            val bob = lab.pqNode("bob")
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            val kem = checkNotNull(bob.pqKeysOf(alice.nodeId))

            rotateByHand(alice, bob, times = KEM_ROTATIONS_BEFORE)
            assertEquals("bob still holds the first pqkeys frame", kem.version, bob.pqKeysOf(alice.nodeId)?.version)

            alice.transport.lossy(bob.transport) { it.isDmFrom(alice) }
            assertTrue(bob.sendDm(alice, "the init's first"))
            lab.await(1) { alice.count(bob, "the init's first") }
            assertNotNull("alice anchored the init", alice.ratchetRow(bob)?.peerInitEphPub)

            lab.unlink(alice, bob)
            assertTrue(bob.sendDm(alice, "pe zero, carried"))
            assertTrue(bob.sendDm(alice, "pe zero, carried again"))
            rotateByHand(alice, bob = null, times = KEM_ROTATIONS_AFTER)
            assertEquals(false, bob.session(alice)?.confirmed)

            // A link's pipes are fresh: Alice's answers are lost again, so Bob stays unconfirmed past the assertion.
            lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.isDmFrom(alice) } }
            lab.await(1) { alice.count(bob, "pe zero, carried again") }
            assertEquals(1, alice.count(bob, "pe zero, carried"))
            assertEquals("an anchored init's frames never read as a missing prekey", 0L, alice.drops(DropReason.RATCHET_EPOCH_GONE))

            alice.transport.lossy(bob.transport)
            lab.unlink(alice, bob)
            lab.link(alice, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        }

    /**
     * Rotates [node]'s prekeys [times] cadences on, X25519 and KEM in one write each, without publishing its `pqkeys`
     * (only a start or a heal does) or moving the clock; with [bob], re-floods [node]'s profile after each so Bob pins the
     * new X25519 prekey, as the weekly republish would.
     */
    private suspend fun rotateByHand(
        node: LabNode,
        bob: LabNode?,
        times: Int,
    ) {
        repeat(times) {
            rotations++
            assertTrue(node.identity.rotatePrekeyIfDue(node.now() + rotations * WEEK_MS))
            if (bob != null) {
                val pinned = bob.pinned(node.nodeId)?.prekeyId ?: 0
                node.setStatus("rotated $rotations")
                lab.await(1) { if ((bob.pinned(node.nodeId)?.prekeyId ?: 0) > pinned) 1 else 0 }
            }
        }
    }

    private var rotations = 0

    // --- 3. the local-epoch sweep after a quiet pair goes post-quantum ---

    /**
     * The quiet pair (finding hunt, revision 21's numbering): Xavi and Yuri hold a classical root a day and 23 hours old,
     * Xavi's one local epoch minted when it began. Yuri, apart, seals a DM on it (a fresh epoch of his, based on Xavi's
     * old one); it sits in his custody, lost on the air. Both go post-quantum; Xavi enters the session set at his next seal
     * and starts a v4 session there (Yuri never receives Xavi's `pqkeys`, so only Xavi does) and they talk enough for
     * three new local epochs and an ack past the old one. An hour
     * on, Xavi's local-epoch sweep runs: the old epoch is superseded, acked past, and 48 h old **by mint time**, though Yuri
     * sealed against it inside the last day. Then Yuri's custody serves the DM.
     *
     * Oracle (the question the brief asks): the DM opens on Xavi — it is in its 24 h, on a root still draining — and the
     * pair converges. A failure here is the finding: the retirement rule's "48 h since mint" read as "no custody re-serve
     * based on it is left", which a quiet pair's long-lived epoch breaks.
     */
    @Test
    fun aQuietPairsS0FrameInCustodyOpensAfterTheLocalEpochSweepPastTheReRoot() =
        runBlocking {
            val (x, y) = bySize(lab.node("xavi", board = false), lab.node("yuri", board = false))
            lab.link(x, y)
            lab.awaitAcquainted(x, y)
            lab.befriend(x, y)
            assertTrue(x.sendDm(y, "s0 opens"))
            lab.await(1) { y.count(x, "s0 opens") }
            assertTrue(y.sendDm(x, "s0 answers"))
            lab.await(1) { x.count(y, "s0 answers") }
            // Both ✓✓ land before the link goes: one still in flight at the cut would outlive custody's day with its DM.
            awaitTicksBothWays(x, y)
            val s0Epochs = checkNotNull(x.session(y)).localEpochs.map { it.first }

            lab.unlink(x, y)
            lab.clock.advance(QUIET_MS)
            assertTrue(y.sendDm(x, "sealed on s0, in custody"))
            val inCustody = y.ownMessageId(y.dmWith(x), "sealed on s0, in custody")
            lab.goPostQuantum(x, y)
            // Custody cannot agree while the DM is lost on the air, so no acquaintance wait: the pin is what the re-root needs.
            lab.link(x, y) {
                y.transport.lossy(x.transport) { it.idIs(inCustody) }
                x.transport.lossy(y.transport) { it.isPqKeys() }
            }
            lab.awaitPinned(x, y, y.publishedVersion())
            assertTrue(x.sendDm(y, "re-rooted"))
            lab.awaitOneRoot(x, y)
            assertTrue("xavi re-rooted", x.ratchetRow(y)?.weAreInitiator == true && x.rootIsPq(y))

            var turn = 0
            while (newerLocalEpochs(x, y, s0Epochs) < KEEP_NEWEST || (x.ratchetRow(y)?.highestPeAcked ?: 0) <= s0Epochs.max()) {
                turn++
                assertTrue("xavi's epochs never moved past the sweep's keep: ${x.session(y)?.localEpochs}", turn <= MAX_TURNS)
                assertTrue(y.sendDm(x, "yuri turn $turn"))
                lab.await(1) { x.count(y, "yuri turn $turn") }
                assertTrue(x.sendDm(y, "xavi turn $turn"))
                lab.await(1) { y.count(x, "xavi turn $turn") }
            }
            assertTrue(y.sendDm(x, "yuri acks past s0"))
            lab.await(1) { x.count(y, "yuri acks past s0") }

            assertTrue(
                "xavi's s0 epochs were gone before the sweep: ${x.session(y)?.localEpochs}",
                s0Epochs.all { e -> checkNotNull(x.session(y)).localEpochs.any { it.first == e } },
            )
            // An hour past the restart's sweep stamp, so the heal's retention sweep runs: s0's epoch is now 48 h old.
            // lab-lint: allow clock-jump-over-48h — the subject is an epoch minted 48 h ago on the lab clock; the sweep also
            // reaps every receive epoch (stamped on the wall clock), as a quiet pair's are, and Xavi speaks first after it.
            lab.clock.advance(HOUR_MS + PQ_SLACK_MS)
            x.heal()
            val swept = s0Epochs.filter { e -> checkNotNull(x.session(y)).localEpochs.none { it.first == e } }

            y.transport.lossy(x.transport)
            x.transport.lossy(y.transport)
            lab.unlink(x, y)
            lab.link(x, y)
            val opened = lab.tryAwait(1) { x.count(y, "sealed on s0, in custody") }
            assertTrue(
                "yuri's s0 frame in custody was lost to the sweep (s0 epochs $s0Epochs, swept $swept, " +
                    "drops aead=${x.drops(DropReason.RATCHET_AEAD_FAIL)} gone=${x.drops(DropReason.RATCHET_EPOCH_GONE)})",
                opened,
            )
            assertTrue(x.sendDm(y, "after the sweep"))
            lab.assertConverged(listOf(x, y), atLeast = 6 + 2 * turn, conversation = dmThreadOf(x, y))
        }

    /** Waits until every DM [x] and [y] authored to each other holds the other's ✓✓. */
    private suspend fun awaitTicksBothWays(
        x: LabNode,
        y: LabNode,
    ) {
        val landed =
            lab.tryAwait(1) {
                val missing = x.missingAcks(x.dmWith(y), listOf(x, y)) + y.missingAcks(y.dmWith(x), listOf(x, y))
                if (missing.isEmpty()) 1 else 0
            }
        assertTrue("the ticks between ${x.name} and ${y.name} never landed", landed)
    }

    private suspend fun newerLocalEpochs(
        x: LabNode,
        y: LabNode,
        s0: List<Int>,
    ): Int = checkNotNull(x.session(y)).localEpochs.count { it.first !in s0 }

    private companion object {
        /** The initiator's lead in [aResponderBehindTheInitiatorsClockEntersTheSetAtItsSealWithNoSkewWait]: past the 5 min bound. */
        const val SKEW_MS = Protocol.MAX_FUTURE_SKEW_MS + 2 * 60_000L

        const val WEEK_MS = 7 * PQ_DAY_MS
        const val HOUR_MS = 60 * 60_000L

        /** The quiet pair's silence before its re-root: under the lint's 48 h until the sweep's own hour. */
        const val QUIET_MS = 47 * HOUR_MS

        /** The KEM rotations before Bob's init (his frame's prekey then four behind) and after it (out of the kept five). */
        const val KEM_ROTATIONS_BEFORE = 4
        const val KEM_ROTATIONS_AFTER = 2

        /** `RatchetRepository`'s newest local epochs always kept, by mint time. */
        const val KEEP_NEWEST = RatchetRepository.KEEP_NEWEST_LOCAL_EPOCHS

        const val MAX_TURNS = 12
    }
}
