package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.ConcurrentHashMap

/**
 * The DM session's post-quantum root between real stacks, where two inits meet (ADR 2026-11.d97g; the pqxdh contract §8
 * and §9, revisions 1, 10, 11, 13 and 17): the kind rule in a crossing, re-roots crossing each other with the classical
 * root's frames still in flight, our own classical reset losing by kind, and a stranger entering the keep set. Each
 * scenario pins one rule two engines see only one half of (`RatchetEnginePqTest`, `RatchetSessionsPqTest`), and ends in the
 * oracle, whose session leg reads one root and era on both sides. [PqReRootLabTest] holds the re-root's own timing and
 * retention cases.
 *
 * Every node here has no board: a compact DM or tick on the air would race the signed frames each case orders. A pair that
 * starts classical boots with post-quantum off and is switched on by a restart ([goPostQuantum]), as a phone is by the
 * update; one that stays not ready toward its peer never receives the peer's `pqkeys` (a lossy pipe), so its seals stay
 * classical while the peer's lock binds it. The asks' grace and the reset floors run on the lab clock and move with a jump
 * and a poke ([LabNode.reoffer]); the open path's floors run on the wall clock and are never moved.
 */
@RunWith(RobolectricTestRunner::class)
class PqSessionLabTest {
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

    // --- 1. the kind race, the post-quantum side holding the larger id ---

    /**
     * Revisions 1, 13 and 17: Bob, the larger id, is ready toward Alice (he pinned her `pqkeys`); Alice is not (his never
     * reach her). Both open while their pipes are held, so Alice's classical init and Bob's v4 init cross. Bob's reaches
     * Alice first: the kind rule makes her adopt it whatever the ids, and she re-seals her unacked window (the opener)
     * under it. Her answers — the tick, the sealed profile, the re-seal — overtake her classical opener on the way to Bob,
     * so Bob confirms on them first; the classical opener then lands on a confirmed session he initiated, the race's
     * remnant by kind, read read-only under its root and never counted as a downgrade.
     *
     * Oracle: Alice's opener is one row on Bob despite its two copies, no refusal is counted, and the pair converges on one
     * post-quantum root.
     */
    @Test
    fun aClassicalOpenerOvertakenByItsOwnAnswersToTheLargerIdsV4InitIsDeliveredOnce() =
        runBlocking {
            val (alice, bob) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
            // Bob's `pqkeys` never reach Alice, flood or answer: she stays not ready toward him, so she seals classically.
            lab.link(alice, bob) { bob.transport.lossy(alice.transport) { it.isPqKeys() } }
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())

            alice.transport.hold(bob.transport)
            bob.transport.hold(alice.transport)
            assertTrue(alice.sendDm(bob, "alice opens"))
            assertTrue(bob.sendDm(alice, "bob opens"))
            val opener = alice.ownMessageId(alice.dmWith(bob), "alice opens")
            assertEquals(
                "alice's opener carries a classical init",
                listOf(Init.CLASSICAL),
                alice.transport
                    .held(bob.transport)
                    .filter { it.idIs(opener) }
                    .map { it.initKind() },
            )
            assertTrue("bob's opener carries a v4 init", bob.transport.held(alice.transport).any { it.initKind() == Init.PQ })

            bob.transport.release(alice.transport)
            lab.await(1) { alice.count(bob, "bob opens") }
            // Her re-seal of the opener (no init: she is the responder now) and at least one other answer (the tick).
            lab.await(2) {
                val held = alice.transport.held(bob.transport)
                val reSealed = held.any { it.idIs(opener) && it.initKind() == Init.NONE }
                val answers = held.count { it.isDmFrom(alice) && !it.idIs(opener) }
                (if (reSealed) 1 else 0) + minOf(answers, 1)
            }
            alice.transport.release(bob.transport) { batch ->
                // Her answers first, then the classical opener, then its re-seal.
                batch.sortedBy {
                    when {
                        !it.idIs(opener) -> 0
                        it.initKind() == Init.CLASSICAL -> 1
                        else -> 2
                    }
                }
            }

            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            assertEquals("alice's opener is one row on bob", 1, bob.count(alice, "alice opens"))
            assertEquals("a remnant read is never a refusal", 0L, bob.metrics.keys().pqDowngradeRefused)
            assertEquals(0L, bob.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertTrue("one post-quantum root", alice.rootIsPq(bob) && bob.rootIsPq(alice))
        }

    // --- 2. crossing re-roots with S0's frames in flight ---

    /**
     * Revision 11: a classical pair (S0) both of whose sides go post-quantum, each with a DM sealed on S0 while apart
     * still in flight. The smaller id re-roots at once on its pin; the larger re-roots at its next seal before the
     * smaller's re-root reaches it, so the two v4 re-roots cross, and each side's race runs over its own pending re-root:
     * the smaller **wins** (keeps its own, the anchor set), the larger **loses by id** (adopts). Both re-seal the last 24 h
     * of unacked DMs, won or lost, since the race overwrote the previous-root slot S0 drained in. Here the smaller's
     * re-root reaches the larger first, and S0's in-flight frames land last in each batch, after the crossing.
     *
     * Oracle: every S0 and unacked DM of the window is one row on its recipient, duplicates stay bounded, and the pair
     * converges on one post-quantum root.
     */
    @Test
    fun crossingReRootsWithS0InFlightTheWinnersReRootLandingFirst() = runBlocking { crossingReRoots(smallerFirst = true) }

    /**
     * [crossingReRootsWithS0InFlightTheWinnersReRootLandingFirst] in the other order: the larger's re-root reaches the
     * smaller first (it **wins** against it, the anchor set, then the larger **loses by id** to the smaller's), and S0's
     * frames ride each batch where custody put them, ahead of the re-roots.
     */
    @Test
    fun crossingReRootsWithS0InFlightTheLosersReRootLandingFirst() = runBlocking { crossingReRoots(smallerFirst = false) }

    private suspend fun crossingReRoots(smallerFirst: Boolean) {
        val pair = classicalPairApartThenPq(lossyToSmaller = false, lossyToLarger = false)
        val (smaller, larger) = pair.smaller to pair.larger
        heldLinkUntilPinned(smaller, larger, smallerPins = true, largerPins = true)
        // The smaller's at-once re-root (accepted, active, ready) parks on its pipe; the larger re-roots at its next seal.
        lab.await(1) { smaller.transport.held(larger.transport).count { it.isReRootFrom(smaller) } }
        assertTrue(larger.sendDm(smaller, "the larger's first post-quantum dm"))
        assertTrue("the larger re-rooted at its seal", larger.transport.held(smaller.transport).any { it.isReRootFrom(larger) })
        assertTrue(smaller.sendDm(larger, "the smaller's first post-quantum dm"))

        val s0 = pair.inFlight.values.toSet()
        if (smallerFirst) {
            // S0's frames last in each batch, after the crossing.
            smaller.transport.release(larger.transport, keepHolding = true) { b -> b.sortedBy { if (it.isS0Frame()) 1 else 0 } }
            larger.transport.release(smaller.transport) { b -> b.sortedBy { if (it.isS0Frame()) 1 else 0 } }
            smaller.transport.release(larger.transport)
        } else {
            larger.transport.release(smaller.transport, keepHolding = true)
            smaller.transport.release(larger.transport)
            larger.transport.release(smaller.transport)
        }

        lab.assertConverged(listOf(smaller, larger), atLeast = WINDOW_DMS, conversation = dmThreadOf(smaller, larger))
        assertEveryDmOnce(smaller, larger)
        assertDuplicatesBounded(smaller, larger)
        assertTrue("one post-quantum root", smaller.rootIsPq(larger) && larger.rootIsPq(smaller))
        assertTrue("s0's frames were in flight: $s0", s0.isNotEmpty())
    }

    /**
     * Revision 10, a lost race **by kind** with the peer locked: the smaller (we) never receives the larger's `pqkeys`, so
     * it is not ready and its forced reset is classical; the larger pinned ours, so it is locked against us and re-roots S0
     * v4 at its next seal. The two cross with S0's frames in flight. The smaller would win by id but loses by kind: it adopts
     * the v4 init over its own pending classical reset, sends the reset's ask again under it as responder, and re-seals its
     * unacked window. The larger refuses our classical reset as a downgrade (counted) and resets nothing (its own v4 init is
     * what we take), then runs the reset arm on the ask: its 24 h re-seal and the forced seed flush.
     *
     * Oracle: every S0 and unacked DM of the window is one row on its recipient, duplicates stay bounded, the larger counts
     * our classical reset as a refusal and sends no reset of its own, and the pair converges on the larger's root.
     */
    @Test
    fun ourClassicalResetLosesByKindToTheLockedPeersReRootWithS0InFlight() =
        runBlocking {
            val pair = classicalPairApartThenPq(lossyToSmaller = true, lossyToLarger = false)
            val (we, peer) = pair.smaller to pair.larger
            heldLinkUntilPinned(we, peer, smallerPins = false, largerPins = true)
            assertEquals("not ready toward the peer", null, we.pqKeysOf(peer.nodeId))

            assertEquals(null, we.resetSession(peer))
            assertTrue("our reset is classical", we.transport.held(peer.transport).any { it.isResetFrom(we, Init.CLASSICAL) })
            assertTrue(peer.sendDm(we, "the peer's first post-quantum dm"))
            assertTrue("the peer re-rooted at its seal", peer.transport.held(we.transport).any { it.isReRootFrom(peer) })
            val refusedBefore = peer.metrics.keys().pqDowngradeRefused

            peer.transport.release(we.transport, keepHolding = true)
            assertTrue(
                "we never adopted the peer's v4 init over our classical reset",
                lab.tryAwait(1) { if (we.rootIsPq(peer)) 1 else 0 },
            )
            we.transport.release(peer.transport)
            peer.transport.release(we.transport)

            lab.assertConverged(listOf(we, peer), atLeast = WINDOW_DMS - 1, conversation = dmThreadOf(we, peer))
            assertEveryDmOnce(we, peer)
            assertDuplicatesBounded(we, peer)
            assertTrue("the peer counted our classical reset", peer.metrics.keys().pqDowngradeRefused > refusedBefore)
            assertEquals("the peer's own init is what we take: no reset of its own", 0L, peer.ratchetRow(we)?.lastUnreadableResetAt)
            assertTrue("we answer the peer's root", we.ratchetRow(peer)?.weAreInitiator == false && we.rootIsPq(peer))
        }

    /**
     * Revisions 10 and 11, both rules on one race: neither side is ready, and both force a classical reset. The larger's
     * reaches the smaller first, which **keeps** its own over it (same kind, the smaller id) with the larger's init as its
     * anchor. Then the larger becomes ready (it asks for and pins our `pqkeys`) and re-roots v4 at its next seal over its
     * own pending classical reset — the re-root carries `CTL_SESSION_RESET`. That v4 init reaches the smaller, whose
     * anchored classical reset now **loses by kind**: it adopts, sends its reset's ask again and re-seals its window. Our
     * classical reset reaches the larger afterwards and is refused as a downgrade.
     *
     * Oracle: every S0 and unacked DM of the window is one row on its recipient, duplicates stay bounded, and the pair
     * converges on the larger's post-quantum root.
     */
    @Test
    fun ourClassicalResetKeepsOverAClassicalInitThenLosesByKindToAV4Init() =
        runBlocking {
            val pair = classicalPairApartThenPq(lossyToSmaller = true, lossyToLarger = true)
            val (we, peer) = pair.smaller to pair.larger
            heldLinkUntilPinned(we, peer, smallerPins = false, largerPins = false)

            assertEquals(null, we.resetSession(peer))
            assertEquals(null, peer.resetSession(we))
            val ours = checkNotNull(we.rootTagFor(peer))
            assertTrue(peer.transport.held(we.transport).any { it.isResetFrom(peer, Init.CLASSICAL) })
            peer.transport.releaseWhere(we.transport) { true }
            assertTrue(
                "we never anchored the peer's classical reset",
                lab.tryAwait(1) { if (we.ratchetRow(peer)?.peerInitEphPub != null) 1 else 0 },
            )
            assertEquals("our classical reset keeps over a same-kind init from the larger id", ours, we.rootTagFor(peer))

            // The peer becomes ready toward us: our `pqkeys` reach it once it asks, past the grace (and the reset floor). Its
            // own never reach us: ready, we would re-root over our reset ourselves.
            we.transport.lossy(peer.transport)
            peer.reoffer() // the want's first sight: the grace runs from it
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            peer.reoffer()
            passKeysUntil(we, peer) { peer.pqKeysOf(we.nodeId) != null }
            assertTrue(peer.sendDm(we, "the peer's first post-quantum dm"))
            assertTrue("the peer re-rooted at its seal", peer.transport.held(we.transport).any { it.isReRootFrom(peer) })

            peer.transport.release(we.transport, keepHolding = true)
            assertTrue(
                "our anchored classical reset never lost by kind",
                lab.tryAwait(1) { if (we.rootIsPq(peer)) 1 else 0 },
            )
            we.transport.release(peer.transport)
            peer.transport.release(we.transport)

            lab.assertConverged(listOf(we, peer), atLeast = WINDOW_DMS - 1, conversation = dmThreadOf(we, peer))
            assertEveryDmOnce(we, peer)
            assertDuplicatesBounded(we, peer)
            assertTrue("we answer the peer's root", we.ratchetRow(peer)?.weAreInitiator == false && peer.rootIsPq(we))
        }

    // --- 8. entering the keep set locks and re-roots ---

    /**
     * Revision 10: Wren pinned Sam's `pqkeys` but has not accepted him, so he is a pinned stranger, not locked; Sam never
     * receives Wren's (he stays not ready). Sam opens classically: Wren opens it, no refusal, no count. Then Wren accepts
     * him: he enters the keep set, is locked, and the next re-offer tick re-roots their classical session at once (Wren,
     * the smaller id, ready, the thread active). Beside it, Tess, another pinned stranger, sends a classical reset over a
     * post-quantum root Wren opened with her: dropped `RATCHET_CLASSICAL_REFUSED`, with no count and no reset.
     *
     * Oracle: no downgrade counted for either stranger, Wren resets nothing toward Tess, and Wren and Sam converge on one
     * post-quantum root.
     */
    @Test
    fun aStrangerEnteringTheKeepSetIsLockedAndReRootedAtOnce() =
        runBlocking {
            val three = listOf(lab.pqNode("one"), lab.pqNode("two"), lab.pqNode("three")).sortedBy { it.nodeId }
            val (wren, sam, tess) = three
            lab.link(wren, sam) { wren.transport.lossy(sam.transport) { it.isPqKeys() } }
            lab.link(wren, tess) { wren.transport.lossy(tess.transport) { it.isPqKeys() } }
            lab.awaitAcquainted(wren, sam, tess)
            lab.awaitPinned(wren, sam, sam.publishedVersion())
            lab.awaitPinned(wren, tess, tess.publishedVersion())
            assertFalse(wren.manager.pqKeepSet().keeps(sam.nodeId))

            assertTrue(sam.sendDm(wren, "a stranger opens classically"))
            lab.await(1) { wren.count(sam, "a stranger opens classically") }
            assertFalse("classical", wren.rootIsPq(sam))

            // Tess: a post-quantum root Wren opens (a forced reset of hers, v4: she is ready toward Tess), then Tess's
            // classical reset over it.
            assertTrue(tess.sendDm(wren, "tess opens classically"))
            lab.await(1) { wren.count(tess, "tess opens classically") }
            // Wren's ✓✓ lands before her reset, or it rides the reset's v4 init (#87) and reaches Tess after Tess's own
            // classical reset, which she would then lose by kind.
            assertTrue(
                "wren's tick never reached tess",
                lab.tryAwait(1) { if (tess.missingAcks(tess.dmWith(wren), listOf(tess, wren)).isEmpty()) 1 else 0 },
            )
            assertEquals(null, wren.resetSession(tess))
            assertTrue(wren.rootIsPq(tess))
            assertTrue(
                "tess never took wren's v4 reset: ${tess.rowLine(wren)}",
                lab.tryAwait(1) { if (tess.ratchetRow(wren)?.rootIsPq == true) 1 else 0 },
            )
            // Tess's answer confirms Wren's root first: the classical reset then meets a post-quantum root Wren holds, never
            // her own init still unanswered (which the kind rule keeps by another path).
            assertTrue(
                "tess never answered wren's v4 reset: ${wren.rowLine(tess)}",
                lab.tryAwait(1) { if (wren.ratchetRow(tess)?.confirmed == true) 1 else 0 },
            )
            withContext(Dispatchers.Default) { listOf(wren, tess).forEach { it.transport.awaitInboundDrained() } }
            val classicalRefused = wren.drops(DropReason.RATCHET_CLASSICAL_REFUSED)
            val wrenResetAt = wren.ratchetRow(tess)?.lastResetSentAt
            assertEquals(null, tess.resetSession(wren))
            assertFalse("tess's reset is classical", tess.rootIsPq(wren))
            assertTrue(
                "wren never dropped tess's classical reset as refused: ${wren.rowLine(tess)} / ${tess.rowLine(wren)}, " +
                    "drops ${wren.metricsLine()}",
                lab.tryAwait(1) { (wren.drops(DropReason.RATCHET_CLASSICAL_REFUSED) - classicalRefused).toInt() },
            )
            assertEquals("a pinned stranger's refusal is never counted", 0L, wren.metrics.keys().pqDowngradeRefused)
            assertEquals("and draws no reset", wrenResetAt, wren.ratchetRow(tess)?.lastResetSentAt)
            assertTrue("wren keeps its own post-quantum root", wren.rootIsPq(tess))

            lab.befriend(wren, sam)
            assertTrue(wren.manager.pqKeepSet().keeps(sam.nodeId))
            // Wren holds the classical root as its responder: past its stamp plus the skew, or the re-root waits (revision 11).
            lab.clock.advance(Protocol.MAX_FUTURE_SKEW_MS + PQ_SLACK_MS)
            wren.reoffer()
            lab.awaitOneRoot(wren, sam)
            assertTrue("wren's re-root at once", wren.rootIsPq(sam) && wren.ratchetRow(sam)?.weAreInitiator == true)
            assertEquals(0L, wren.metrics.keys().pqDowngradeRefused)

            lab.assertConverged(listOf(wren, sam), atLeast = 1, carriers = listOf(tess), conversation = dmThreadOf(wren, sam))
        }

    // --- 9. a downgrade refused while not ready, owed until the keys come ---

    /**
     * The owed downgrade reset (the pqxdh contract §8, revisions 1 and 8; the stage 3 crypto review). Bob holds Alice locked
     * (her ML-DSA key pinned, she a contact), but her `pqkeys` frame is gone from him (evicted; the pin and its version floor
     * stay), so he is not ready toward her. Alice, never ready toward Bob (his `pqkeys` never reach her), sends one classical
     * DM and then stays silent. Bob refuses it and, not ready, owes the reset and asks for her keys. Once her frame reaches
     * him (his ask past the grace, her answer re-pinned at the floor), `afterPqPin` retries the owed reset at once, whichever
     * id is smaller, with no further copy of the DM. It is v4: Alice adopts it over her own classical init by kind and
     * re-seals her unacked window.
     *
     * Oracle: no reset while Bob is not ready; then exactly one v4 reset from Bob (distinct frame ids, custody re-serves
     * included); Alice's DM is one row on Bob; the pair converges on Bob's post-quantum root.
     */
    @Test
    fun aDowngradeRefusedWhileNotReadyDrawsOneResetOnceTheKeysComeTheSenderSmaller() =
        runBlocking { owedDowngradeReset(senderSmaller = true) }

    /** [aDowngradeRefusedWhileNotReadyDrawsOneResetOnceTheKeysComeTheSenderSmaller] with Alice the larger id. */
    @Test
    fun aDowngradeRefusedWhileNotReadyDrawsOneResetOnceTheKeysComeTheSenderLarger() =
        runBlocking { owedDowngradeReset(senderSmaller = false) }

    private suspend fun owedDowngradeReset(senderSmaller: Boolean) {
        val (smaller, larger) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
        val (alice, bob) = if (senderSmaller) smaller to larger else larger to smaller
        // Every v4 reset Bob hands Alice's pipe, by frame id; his `pqkeys` are lost on it, so Alice is never ready.
        val resets = ConcurrentHashMap.newKeySet<String>()
        val bobToAlice = { w: WireEnvelope ->
            if (w.isResetFrom(bob, Init.PQ)) WireCodec.decodeEnvelope(w.signed)?.id?.let(resets::add)
            w.isPqKeys()
        }
        lab.link(alice, bob) { bob.transport.lossy(alice.transport, bobToAlice) }
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        bob.evictPqKeysOf(alice)
        assertTrue("bob holds alice locked", bob.pqPinned(alice.nodeId) && bob.manager.pqKeepSet().keeps(alice.nodeId))
        assertEquals("and not ready toward her", null, bob.pqKeysOf(alice.nodeId))

        val refused = bob.metrics.keys().pqDowngradeRefused
        assertTrue(alice.sendDm(bob, "the one classical dm"))
        lab.await(1) { (bob.metrics.keys().pqDowngradeRefused - refused).toInt() }
        withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
        assertEquals("no reset while not ready", emptySet<String>(), resets.toSet())
        assertEquals(0, bob.count(alice, "the one classical dm"))

        // Alice's `pqkeys` reach Bob: his want's first sight, the grace, then his ask, which she answers.
        bob.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        bob.reoffer()
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        assertTrue(
            "alice's dm never came back to bob: ${resets.size} resets, ${bob.rowLine(alice)} / ${alice.rowLine(bob)}",
            lab.tryAwait(1) { bob.count(alice, "the one classical dm") },
        )

        lab.assertConverged(listOf(alice, bob), atLeast = 1, conversation = dmThreadOf(alice, bob))
        assertEquals("alice's dm is one row on bob", 1, bob.count(alice, "the one classical dm"))
        assertEquals("exactly one v4 reset from bob", 1, resets.size)
        assertTrue("bob's root", bob.rootIsPq(alice) && bob.ratchetRow(alice)?.weAreInitiator == true)
    }

    // --- shared setup and reads ---

    /** A classical pair gone post-quantum ([classicalPairApartThenPq]): its two sides by id, and S0's in-flight DMs. */
    private class GoingPq(
        val smaller: LabNode,
        val larger: LabNode,
        val inFlight: Map<String, String>,
    )

    /**
     * Alice and Bob, contacts with post-quantum off, on a confirmed classical root S0 (a DM each way), with the clock past
     * the responder's skew wait; then apart, each seals one more DM on S0 (custodied, in flight), and both go post-quantum
     * ([goPostQuantum]). [lossyToSmaller] / [lossyToLarger]: the other side's `pqkeys` never reach that side once linked.
     * Not linked on return.
     */
    private suspend fun classicalPairApartThenPq(
        lossyToSmaller: Boolean,
        lossyToLarger: Boolean,
    ): GoingPq {
        val (smaller, larger) = bySize(lab.node("alice", board = false), lab.node("bob", board = false))
        lab.link(smaller, larger)
        lab.awaitAcquainted(smaller, larger)
        lab.befriend(smaller, larger)
        assertTrue(smaller.sendDm(larger, "s0 opens"))
        lab.await(1) { larger.count(smaller, "s0 opens") }
        assertTrue(larger.sendDm(smaller, "s0 answers"))
        lab.await(1) { smaller.count(larger, "s0 answers") }
        lab.unlink(smaller, larger)
        // Past the classical root's stamp plus the skew, so the responder may re-root too (revision 11).
        lab.clock.advance(Protocol.MAX_FUTURE_SKEW_MS + PQ_SLACK_MS)
        assertTrue(smaller.sendDm(larger, "s0 in flight from the smaller"))
        assertTrue(larger.sendDm(smaller, "s0 in flight from the larger"))
        val inFlight =
            mapOf(
                smaller.ownMessageId(smaller.dmWith(larger), "s0 in flight from the smaller") to "s0 in flight from the smaller",
                larger.ownMessageId(larger.dmWith(smaller), "s0 in flight from the larger") to "s0 in flight from the larger",
            )
        lab.goPostQuantum(smaller, larger)
        lossy[smaller.nodeId] = lossyToSmaller
        lossy[larger.nodeId] = lossyToLarger
        s0Ids += inFlight.keys
        return GoingPq(smaller, larger, inFlight)
    }

    private val lossy = HashMap<String, Boolean>()
    private val s0Ids = HashSet<String>()

    /**
     * Links [smaller] and [larger] with every frame held both ways, and passes everything but DM frames (profiles,
     * `pqkeys`, asks) until each side that [smallerPins] / [largerPins] says pins the other's `pqkeys`: S0's custody
     * re-serves and every root the pins set off stay parked. A side [classicalPairApartThenPq] made lossy loses the other's
     * `pqkeys` on the way.
     */
    private suspend fun heldLinkUntilPinned(
        smaller: LabNode,
        larger: LabNode,
        smallerPins: Boolean,
        largerPins: Boolean,
    ) {
        lab.link(smaller, larger) {
            smaller.transport.hold(larger.transport)
            larger.transport.hold(smaller.transport)
            if (lossy[larger.nodeId] == true) smaller.transport.lossy(larger.transport) { it.isPqKeys() }
            if (lossy[smaller.nodeId] == true) larger.transport.lossy(smaller.transport) { it.isPqKeys() }
        }
        // Each side's post-quantum profile (`pqv`) too: a want is first seen only once it is pinned.
        passKeysUntil(smaller, larger) {
            smaller.pinned(larger.nodeId)?.pqv != null && larger.pinned(smaller.nodeId)?.pqv != null &&
                (!smallerPins || smaller.pqKeysOf(larger.nodeId) != null) && (!largerPins || larger.pqKeysOf(smaller.nodeId) != null)
        }
        // The link-up's custody serve of S0's in-flight frames, parked both ways.
        lab.await(1) { if (smaller.transport.held(larger.transport).any { it.isS0Frame() }) 1 else 0 }
        lab.await(1) { if (larger.transport.held(smaller.transport).any { it.isS0Frame() }) 1 else 0 }
        withContext(Dispatchers.Default) { listOf(smaller, larger).forEach { it.transport.awaitInboundDrained() } }
    }

    /** Lets every non-DM frame through both ways, again and again, until [done]. */
    private suspend fun passKeysUntil(
        a: LabNode,
        b: LabNode,
        done: suspend () -> Boolean,
    ) {
        val ok =
            lab.tryAwait(1) {
                a.transport.releaseWhere(b.transport) { !it.isDm() }
                b.transport.releaseWhere(a.transport) { !it.isDm() }
                if (done()) 1 else 0
            }
        assertTrue(
            "the pins never landed: ${a.name} holds ${a.pqKeysOf(b.nodeId)?.version}, ${b.name} holds ${b.pqKeysOf(a.nodeId)?.version}",
            ok,
        )
    }

    /** No DM is two rows on either side (a re-seal keeps its id, so a second row is a second delivery), S0's included. */
    private suspend fun assertEveryDmOnce(
        a: LabNode,
        b: LabNode,
    ) {
        for (n in listOf(a, b)) {
            val bodies = n.decrypted(dmThreadOf(a, b)(n)).map { it.second }
            val twice = bodies.groupingBy { it }.eachCount().filterValues { it > 1 }
            assertTrue("${n.name} holds rows twice: $twice", twice.isEmpty())
        }
        for (text in S0_IN_FLIGHT) {
            val rows = listOf(a, b).map { n -> n.decrypted(dmThreadOf(a, b)(n)).count { it.second == text } }
            assertEquals("$text is one row on each side", listOf(1, 1), rows)
        }
    }

    /** RATCHET_DUPLICATE stays within the window's copies: each DM of it at most re-sealed and re-served once more. */
    private fun assertDuplicatesBounded(
        a: LabNode,
        b: LabNode,
    ) {
        for (n in listOf(a, b)) {
            val dupes = n.drops(DropReason.RATCHET_DUPLICATE)
            assertTrue("${n.name} dropped $dupes duplicates", dupes <= DUPLICATE_BOUND)
        }
    }

    private fun WireEnvelope.isS0Frame(): Boolean = WireCodec.decodeEnvelope(signed)?.id in s0Ids

    private companion object {
        /** The DMs every crossing scenario's window holds: S0's two, the two in flight, and the post-quantum ones. */
        const val WINDOW_DMS = 6

        /** Each DM of the window re-sealed and re-served once more, on both sides. */
        const val DUPLICATE_BOUND = 2L * WINDOW_DMS

        val S0_IN_FLIGHT = listOf("s0 in flight from the smaller", "s0 in flight from the larger")
    }
}
