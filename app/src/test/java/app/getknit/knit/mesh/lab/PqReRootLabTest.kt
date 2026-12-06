package app.getknit.knit.mesh.lab

import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The post-quantum re-root's timing and what it must keep readable, between real stacks (ADR 2026-11.d97g; the pqxdh
 * contract §6, §8 and §9, revisions 11, 13, 18 and 21): a re-root over our own classical reset the peer refused (at the
 * next seal, at once, and the drained root's frames racing it), the responder's skew wait, an anchored v4 init outliving its
 * KEM prekey, and the local-epoch sweep after a quiet pair's re-root. [PqSessionLabTest] holds the crossings.
 *
 * Every node here has no board, for the reason [PqSessionLabTest] gives. A side that stays not ready toward its peer never
 * receives the peer's `pqkeys` (a lossy pipe) until the case lifts the loss and has it ask ([becomeReady]). The asks' grace
 * and the reset floors run on the lab clock and move with a jump and a poke ([LabNode.reoffer]); the open path's floors run
 * on the wall clock and are never moved.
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

    // --- 3. a re-root over our own classical reset the peer refused ---

    /**
     * Revision 18: Alice is not ready toward Bob (his `pqkeys` never reach her); Bob, locked against her, opened their
     * session v4. Alice forces a reset, which is classical; Bob refuses it as a downgrade and resets nothing yet: his reset
     * is declined inside qerd's minute ([refusedResetPair]). Her DMs meanwhile ride her refused reset and are refused too,
     * and Bob's go unacked. Once
     * Alice pins Bob's `pqkeys` past the minute's floor she re-roots v4 over her own pending classical reset **at her next
     * seal**: the re-root carries `CTL_SESSION_RESET`, so Bob runs his reset arm (re-seals his 24 h, flushes his seeds), and
     * she re-seals her own unacked window under it.
     *
     * Bob's own DM of the window never reaches Alice before the re-root: its bytes are lost on the air, every custody
     * re-serve of them included (a loss keyed on the signature, which a re-seal does not share), so only his reset arm can
     * bring it. Without that loss Alice reads it under the drained root and acks it, and the arm has nothing to re-seal.
     *
     * Oracle: every DM of Alice's window is one row on Bob, Bob's DM is one row on Alice (his reset arm's re-seal), and the
     * pair converges on Alice's post-quantum root, ✓✓ included.
     */
    @Test
    fun aReRootAtTheNextSealOverOurOwnRefusedClassicalResetRunsThePeersResetArm() = runBlocking { reRootOverRefusedReset(atOnce = false) }

    /**
     * [aReRootAtTheNextSealOverOurOwnRefusedClassicalResetRunsThePeersResetArm] with Alice the smaller id: her re-root goes
     * **at once**, on her pin (or the re-offer tick once the floor ends), with no DM of hers to carry it.
     */
    @Test
    fun aReRootAtOnceOverOurOwnRefusedClassicalResetRunsThePeersResetArm() = runBlocking { reRootOverRefusedReset(atOnce = true) }

    private suspend fun reRootOverRefusedReset(atOnce: Boolean) {
        val (alice, bob) = refusedResetPair(aliceSmaller = atOnce)
        assertTrue(alice.sendDm(bob, "alice while refused"))
        // Bob's DM parks, then its bytes are lost on this pipe until the reset arm has been seen; whatever else he sent
        // meanwhile goes through. `lossy` replaces the pipe's predicate, so each one below carries every loss still wanted.
        bob.transport.hold(alice.transport)
        assertTrue(bob.sendDm(alice, "bob while refused"))
        val bobsUnacked = bob.ownMessageId(bob.dmWith(alice), "bob while refused")
        val original = checkNotNull(bob.transport.held(alice.transport).firstOrNull { it.idIs(bobsUnacked) }) { "bob's dm never parked" }
        val theOriginal = { w: WireEnvelope -> w.sig.contentEquals(original.sig) }
        bob.transport.lossy(alice.transport) { it.isPqKeys() || theOriginal(it) }
        bob.transport.release(alice.transport) { held -> held.filterNot(theOriginal) }
        assertEquals("bob's reset is declined inside qerd's minute", 0L, bob.ratchetRow(alice)?.lastResetSentAt)

        becomeReady(alice, bob, keep = theOriginal)
        if (!atOnce) assertTrue(alice.sendDm(bob, "alice after the re-root"))
        alice.reoffer() // the at-once re-root's tick, past the floor
        lab.awaitOneRoot(alice, bob)
        assertTrue("alice's re-root is v4 and hers", alice.rootIsPq(bob) && alice.ratchetRow(bob)?.weAreInitiator == true)

        assertTrue(
            "bob's reset arm never re-sealed his unacked dm: ${bob.transport.sent.filter { bobsUnacked in it }}",
            lab.tryAwait(1) { alice.count(bob, "bob while refused") },
        )
        val held = checkNotNull(alice.custodySig(bobsUnacked)) { "alice custodies no copy of bob's dm" }
        assertFalse("alice holds bob's original bytes, not his reset arm's re-seal", held.contentEquals(original.sig))
        bob.transport.lossy(alice.transport)
        lab.assertConverged(listOf(alice, bob), atLeast = if (atOnce) 4 else 5, conversation = dmThreadOf(alice, bob))
        assertEquals("alice's refused dm is one row on bob", 1, bob.count(alice, "alice while refused"))
        assertEquals("bob's dm is one row on alice", 1, alice.count(bob, "bob while refused"))
    }

    /**
     * The drained case of revision 21: Alice's re-root comes after the minute's floor, while Bob is still on the root
     * Alice's refused classical reset drained (his own v4 root, at its first epochs) and seals against it during the
     * race — his DM sealed after her re-root left and before it reached him. Her re-root numbers its epochs past every
     * local epoch she still holds, so the key his frame is sealed against survives under the drained root.
     *
     * Oracle: Bob's frames on the drained root open on Alice — no `AEAD_FAIL` with no init — and the pair converges.
     */
    @Test
    fun theRefusedPeersFramesOnTheDrainedRootOpenThroughTheReRootRace() =
        runBlocking {
            val (alice, bob) = refusedResetPair(aliceSmaller = false)
            becomeReady(alice, bob)
            bob.transport.hold(alice.transport)
            alice.transport.hold(bob.transport)
            assertTrue(alice.sendDm(bob, "alice after the re-root"))
            assertTrue("alice re-rooted", alice.transport.held(bob.transport).any { it.isReRootFrom(alice) })
            assertTrue(bob.sendDm(alice, "bob during the race"))
            val failsBefore = alice.drops(DropReason.RATCHET_AEAD_FAIL)

            bob.transport.release(alice.transport, keepHolding = true)
            assertTrue(
                "bob's frame on the drained root never opened on alice: aead=${alice.drops(DropReason.RATCHET_AEAD_FAIL) - failsBefore} " +
                    "(${alice.rowLine(bob)}; local epochs ${alice.session(bob)?.localEpochs})\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { alice.count(bob, "bob during the race") },
            )
            alice.transport.release(bob.transport)
            bob.transport.release(alice.transport)

            lab.awaitOneRoot(alice, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
            assertEquals("bob's frames on the drained root open", failsBefore, alice.drops(DropReason.RATCHET_AEAD_FAIL))
        }

    /**
     * Alice and Bob, a locked pair on Bob's v4 root (Bob opened it; Bob's `pqkeys` never reach Alice, so she is not ready),
     * and Alice's forced classical reset over it, which Bob refuses (counted) without a reset of his own. Not because his v4
     * init settles the refusal: since revision 30 a confirmed init of ours no longer does, and the refusal is live evidence.
     * His reset is declined inside qerd's minute (Alice answered his init seconds before, and both stamps are on the wall
     * clock, which the lab never moves here), and stays owed for his real 60 s re-offer round, which these cases end before.
     * A run slowed past a minute of wall time would see it go. [aliceSmaller] picks who is Alice by node id. Returns
     * (alice, bob).
     */
    private suspend fun refusedResetPair(aliceSmaller: Boolean): Pair<LabNode, LabNode> {
        val (smaller, larger) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
        val (alice, bob) = if (aliceSmaller) smaller to larger else larger to smaller
        lab.link(alice, bob) { bob.transport.lossy(alice.transport) { it.isPqKeys() } }
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        assertTrue(bob.sendDm(alice, "bob opens"))
        lab.await(1) { alice.count(bob, "bob opens") }
        assertTrue(alice.sendDm(bob, "alice answers"))
        lab.await(1) { bob.count(alice, "alice answers") }
        assertTrue("bob's root is v4", alice.rootIsPq(bob) && bob.rootIsPq(alice))

        val refused = bob.metrics.keys().pqDowngradeRefused
        assertEquals(null, alice.resetSession(bob))
        assertFalse("alice's reset is classical", alice.rootIsPq(bob))
        lab.await(1) { (bob.metrics.keys().pqDowngradeRefused - refused).toInt() }
        // The count moves inside the refusal's handling: Bob finishes it (its reset gates) before the case goes on.
        withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
        return alice to bob
    }

    /**
     * Lifts the loss of [peer]'s `pqkeys` toward [node] and has [node] ask for them past the grace, until it pins them.
     * [keep] is the loss the pipe keeps instead (`lossy` replaces its predicate): none by default.
     */
    private suspend fun becomeReady(
        node: LabNode,
        peer: LabNode,
        keep: (WireEnvelope) -> Boolean = { false },
    ) {
        peer.transport.lossy(node.transport, keep)
        node.reoffer() // the want's first sight: the grace runs from it
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        node.reoffer()
        lab.awaitPinned(node, peer, peer.publishedVersion())
    }

    // --- 4. the responder waits out the skew ---

    /**
     * Revision 11: the responder of a classical root holds `establishedAt` on the initiator's clock, which runs
     * [SKEW_MS] ahead of its own — past `MAX_FUTURE_SKEW_MS`. Ready toward the initiator (which is not ready toward it), it
     * re-roots neither at once nor at its next seal while its own clock is at or before `establishedAt + MAX_FUTURE_SKEW_MS`:
     * a v4 init stamped earlier would read as stale there. Past that, its next seal re-roots and the initiator adopts.
     *
     * Oracle: no re-root inside the window (the DM sealed classically), one after it, and the pair converges on the
     * responder's post-quantum root once the clocks agree again (the initiator's frames are future-stamped to the responder's
     * custody while the skew lasts, so the oracle runs after it).
     */
    @Test
    fun aResponderBehindTheInitiatorsClockReRootsOnlyPastTheSkew() =
        runBlocking {
            val (smaller, larger) = bySize(lab.node("alice", board = false), lab.node("bob", board = false))
            // The smaller initiates, so the larger's at-once rule never applies to the responder and only its seal re-roots.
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

            assertTrue(responder.sendDm(initiator, "inside the skew"))
            responder.reoffer()
            lab.await(1) { initiator.count(responder, "inside the skew") }
            assertFalse("the responder re-rooted inside the skew", responder.rootIsPq(initiator))
            assertEquals("and minted nothing", 0L, responder.metrics.keys().pqRoots)

            lab.clock.advance(establishedAt + Protocol.MAX_FUTURE_SKEW_MS - responder.now() + PQ_SLACK_MS)
            assertTrue(responder.sendDm(initiator, "past the skew"))
            lab.awaitOneRoot(initiator, responder)
            assertTrue(
                "the responder's re-root",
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

    // --- 5. a KEM prekey rotated out under an anchored init ---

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

    // --- 6. the local-epoch sweep after a quiet pair's re-root ---

    /**
     * The quiet pair (finding hunt, revision 21's numbering): Xavi and Yuri hold a classical root a day and 23 hours old,
     * Xavi's one local epoch minted when it began. Yuri, apart, seals a DM on it (a fresh epoch of his, based on Xavi's
     * old one); it sits in his custody, lost on the air. Both go post-quantum; Xavi re-roots (Yuri never receives Xavi's
     * `pqkeys`, so only Xavi re-roots) and they talk enough for three new local epochs and an ack past the old one. An hour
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
        /** The initiator's lead in [aResponderBehindTheInitiatorsClockReRootsOnlyPastTheSkew]: past the 5 min bound. */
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
