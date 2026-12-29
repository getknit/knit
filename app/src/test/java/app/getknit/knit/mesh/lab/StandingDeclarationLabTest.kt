package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.PqSenderFloor
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.ConcurrentHashMap

/**
 * While a declaration stands, its phone starts no init (the session-set contract §6, revision 175). Before it, every move
 * of the peer's prekeys during a standing minted a new flagged declaration, and a fifth session past the cap could evict
 * one the peer had just heard and was re-sealing under, losing the sealed ✓✓ among those frames (`UserDmConsentLabTest`'s
 * `aDmOutsideTheKeepSetGoesUnderTheHeldSessionAndMintsNothing`, traced at the cap).
 *
 * The same order as that case: Alice and Bob in the set; apart, Alice declares and removes Bob; Bob's prekeys move and Alice
 * pins them over a link that loses every chat frame of hers; [LabNode.block], she writes, [LabNode.unblock], she writes
 * again; on a
 * clean link Bob's prekeys move once more. Every DM arrives both ways, Alice's room post is ticked, and Alice declared once.
 */
@RunWith(RobolectricTestRunner::class)
class StandingDeclarationLabTest {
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

    @Test
    fun prekeyMovesDuringAStandingDeclareOnceAndLoseNoTick() =
        runBlocking {
            val (alice, bob) = inTheSet()
            val declaredBefore = alice.metrics.keys().dmLossesDeclared
            lab.unlink(alice, bob)
            assertNull("alice's declaration went out", alice.resetSession(bob))
            val first = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice declared nothing" }
            alice.removeContact(bob)
            val before = checkNotNull(alice.pinned(bob.nodeId)?.prekeyId)
            bob.rotatePrekeysNow()
            // Armed before the link-up's own sends, so the digest exchange can't hand Bob her frames either.
            lab.link(alice, bob) { alice.transport.lossy(bob.transport) { isChatFrom(alice, it) } }
            lab.await(1) { if ((alice.pinned(bob.nodeId)?.prekeyId ?: 0) > before) 1 else 0 }
            // The filter goes with the link: the next link-up's pipe is clean. Cleared before the cut, it would hand Bob her frames.
            lab.unlink(alice, bob)
            assertEquals("the prekey move minted nothing", first, alice.sessionSetWith(bob)?.set?.declared)

            alice.block(bob)
            assertTrue(alice.sendDm(bob, TEXT))
            alice.unblock(bob)
            assertTrue(alice.sendDm(bob, "afterwards"))
            assertEquals("still the one declaration", first, alice.sessionSetWith(bob)?.set?.declared)

            lab.link(alice, bob)
            bob.rotatePrekeysNow()
            lab.await(1) { bob.count(alice, TEXT) }
            lab.await(1) { bob.count(alice, "afterwards") }
            assertTrue(bob.sendDm(alice, "bob after"))
            lab.await(1) { alice.count(bob, "bob after") }
            assertTrue(alice.sendRoom("after"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { Conversations.NEARBY }
            assertEquals("alice declared once", declaredBefore + 1, alice.metrics.keys().dmLossesDeclared)
            assertFalse("bob declared nothing", bob.metrics.keys().dmLossesDeclared > 0)
        }

    /**
     * The session-set contract §6, revision 38 as revision 179 reads it: Alice's keys for Bob were evicted, so she isn't
     * ready toward him, though he is kept and his signed prekey is pinned. Her reset is held, a second adds nothing, and a
     * pass while she isn't ready keeps it. Once his keys pin again it goes as one declaration, and the pair converges.
     */
    @Test
    fun aResetHeldForReadinessGoesOnceThePeersKeysPin() =
        runBlocking {
            val (alice, bob) = notReadyInTheSet()
            val declared = alice.metrics.keys().dmLossesDeclared
            assertHeld(alice.resetSession(bob))
            assertHeld(alice.resetSession(bob), already = true)
            assertEquals(setOf(bob.nodeId), alice.heldOnDemandResets())
            alice.reoffer()
            assertEquals("a pass while not ready keeps it", setOf(bob.nodeId), alice.heldOnDemandResets())
            assertEquals("nothing went", declared, alice.metrics.keys().dmLossesDeclared)

            becomeReadyToward(alice, bob)
            lab.await(1) { if (alice.metrics.keys().dmLossesDeclared > declared) 1 else 0 }
            assertTrue("taken", alice.heldOnDemandResets().isEmpty())
            assertTrue(bob.sendDm(alice, "bob after the reset"))
            assertTrue(alice.sendDm(bob, "alice after the reset"))
            lab.await(1) { alice.count(bob, "bob after the reset") }
            lab.await(1) { bob.count(alice, "alice after the reset") }
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
            alice.reoffer()
            assertEquals("one declaration", declared + 1, alice.metrics.keys().dmLossesDeclared)
        }

    /** Revision 179 (§6): a loss heard from Bob while Alice's reset is held covers it, and it never goes. */
    @Test
    fun aLossHeardWhileHeldDropsTheHeldReset() =
        runBlocking {
            val (alice, bob) = notReadyInTheSet()
            val declared = alice.metrics.keys().dmLossesDeclared
            val mark = alice.lossMark(bob)
            assertHeld(alice.resetSession(bob))
            assertNull("bob's declaration went out", bob.resetSession(alice))
            // The mark itself, which the pass reads: the heard-loss counter moves before it.
            lab.await(1) { if (alice.lossMark(bob) > mark) 1 else 0 }
            alice.reoffer()
            assertTrue("dropped at the pass", alice.heldOnDemandResets().isEmpty())

            becomeReadyToward(alice, bob)
            assertTrue(bob.sendDm(alice, "bob after"))
            assertTrue(alice.sendDm(bob, "alice after"))
            lab.await(1) { alice.count(bob, "bob after") }
            lab.await(1) { bob.count(alice, "alice after") }
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
            assertEquals("alice declared nothing", declared, alice.metrics.keys().dmLossesDeclared)
        }

    /**
     * Revision 179 (§6): Alice's reset is held; Bob declares and she hears it, and before a pass drops the first hold she
     * resets again. That loss covers the first tap, not the second, so the second is held in its place, a pass keeps it,
     * and once her keys for Bob pin it goes as one declaration.
     */
    @Test
    fun aTapAfterAHeardLossIsHeldInPlaceOfTheOneItCovers() =
        runBlocking {
            val (alice, bob) = notReadyInTheSet()
            val declared = alice.metrics.keys().dmLossesDeclared
            val mark = alice.lossMark(bob)
            assertHeld(alice.resetSession(bob))
            assertNull("bob's declaration went out", bob.resetSession(alice))
            // The mark itself, which the tap reads: the heard-loss counter moves before it.
            lab.await(1) { if (alice.lossMark(bob) > mark) 1 else 0 }
            assertHeld(alice.resetSession(bob))
            alice.reoffer()
            assertEquals("the later tap is still held", setOf(bob.nodeId), alice.heldOnDemandResets())
            assertEquals("nothing went yet", declared, alice.metrics.keys().dmLossesDeclared)

            becomeReadyToward(alice, bob)
            lab.await(1) { if (alice.metrics.keys().dmLossesDeclared > declared) 1 else 0 }
            assertTrue("taken", alice.heldOnDemandResets().isEmpty())
            assertTrue(bob.sendDm(alice, "bob after"))
            assertTrue(alice.sendDm(bob, "alice after"))
            lab.await(1) { alice.count(bob, "bob after") }
            lab.await(1) { bob.count(alice, "alice after") }
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
            alice.reoffer()
            assertEquals("one declaration, the later tap's", declared + 1, alice.metrics.keys().dmLossesDeclared)
        }

    /**
     * Revision 179 (§6): Alice's declaration stands unanswered; her keys for Bob are evicted; her reset a minute on is
     * held. The 48 h retry falls due at a pass, which drops the held reset: the retry's own declaration covers it, and once
     * ready only that one goes.
     */
    @Test
    fun theRetryWhileHeldDropsTheHeldReset() =
        runBlocking {
            val (alice, bob) = inTheSet()
            lab.unlink(alice, bob)
            val declared = alice.metrics.keys().dmLossesDeclared
            assertNull("alice's declaration went out", alice.resetSession(bob))
            alice.evictPqKeysOf(bob)
            lab.clock.advance(2 * MINUTE_MS)
            assertHeld(alice.resetSession(bob))
            lab.clock.advance(RETRY_MS)
            alice.reoffer()
            assertTrue("dropped at the pass", alice.heldOnDemandResets().isEmpty())

            lab.link(alice, bob)
            becomeReadyToward(alice, bob)
            alice.reoffer()
            lab.await(1) { if (alice.metrics.keys().dmLossesDeclared >= declared + 2) 1 else 0 }
            assertTrue(alice.sendDm(bob, "alice after"))
            assertTrue(bob.sendDm(alice, "bob after"))
            lab.await(1) { bob.count(alice, "alice after") }
            lab.await(1) { alice.count(bob, "bob after") }
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
            assertEquals("the tap and the retry, nothing for the held reset", declared + 2, alice.metrics.keys().dmLossesDeclared)
        }

    /**
     * Revision 179 (§6): Alice removes Bob while her reset is held, so the next pass drops it. She adds him back and his keys
     * pin: nothing goes until she resets again.
     */
    @Test
    fun aPeerRemovedWhileHeldIsDroppedAtTheNextPass() =
        runBlocking {
            val (alice, bob) = notReadyInTheSet()
            val declared = alice.metrics.keys().dmLossesDeclared
            assertHeld(alice.resetSession(bob))
            alice.removeContact(bob)
            lab.await(1) { if (alice.manager.pqKeepSet().keeps(bob.nodeId)) 0 else 1 }
            alice.reoffer()
            assertTrue("dropped at the pass", alice.heldOnDemandResets().isEmpty())

            lab.befriend(alice, bob)
            becomeReadyToward(alice, bob)
            alice.reoffer()
            assertEquals("nothing went", declared, alice.metrics.keys().dmLossesDeclared)
            assertNull("the user's new reset goes", alice.resetSession(bob))
            lab.await(1) { if (alice.metrics.keys().dmLossesDeclared > declared) 1 else 0 }
            assertTrue(alice.sendDm(bob, "alice after"))
            assertTrue(bob.sendDm(alice, "bob after"))
            lab.await(1) { bob.count(alice, "alice after") }
            lab.await(1) { alice.count(bob, "bob after") }
            // The removal deleted Alice's side of the DM thread, so the pair converges on the room.
            assertTrue(alice.sendRoom("after"))
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { Conversations.NEARBY }
        }

    /** A blocked peer receives nothing held (revision 179, §6). */
    @Test
    fun aBlockedPeerReceivesNothingHeldOne() =
        runBlocking {
            val (alice, bob) = notReadyInTheSet()
            val declared = alice.metrics.keys().dmLossesDeclared
            val bobHeard = bob.metrics.keys().dmLossesHeard
            // Every flagged frame Alice hands Bob's pipe from the tap on, by id.
            val flagged = ConcurrentHashMap.newKeySet<String>()
            alice.transport.lossy(bob.transport) { w ->
                if (w.isFlaggedFrom(alice)) WireCodec.decodeEnvelope(w.signed)?.id?.let(flagged::add)
                false
            }
            assertHeld(alice.resetSession(bob))
            alice.block(bob)
            lab.await(1) { if (alice.manager.pqKeepSet().keeps(bob.nodeId)) 0 else 1 }
            alice.reoffer()
            assertTrue("dropped at the pass", alice.heldOnDemandResets().isEmpty())
            assertEquals("the drop names the keep set", 1, droppedOutsideTheKeepSet(bob))

            // Bob's keys reach her now: the filter goes and, past the hour's floor on a sender beyond her direct contacts
            // (in her `blockedNodeIds`, he is one), he publishes new ones and she pins them.
            bob.transport.lossy(alice.transport)
            lab.clock.advance(PqSenderFloor.FLOOR_MS + PQ_SLACK_MS)
            bob.rotatePrekeysNow()
            alice.reoffer()
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            // The pin launches `MeshManager.afterPqPin` and nothing signals its end. What this proves: the pass emptied the
            // hold, so the pin's release finds none, and nothing flagged had gone by the time both inboxes drained after the
            // pin. It doesn't prove afterPqPin had returned by then; [LabNode.unblock] below and its own pin's pass
            // come after it.
            withContext(Dispatchers.Default) { listOf(alice, bob).forEach { it.transport.awaitInboundDrained() } }
            assertEquals("no flagged frame of hers went to him", emptySet<String>(), flagged.toSet())
            assertEquals("alice declared nothing", declared, alice.metrics.keys().dmLossesDeclared)
            assertEquals("bob heard nothing", bobHeard, bob.metrics.keys().dmLossesHeard)
            alice.transport.lossy(bob.transport)

            alice.unblock(bob)
            lab.await(1) { if (alice.manager.pqKeepSet().keeps(bob.nodeId)) 1 else 0 }
            becomeReadyToward(alice, bob)
            alice.reoffer()
            assertEquals("nothing went since", declared, alice.metrics.keys().dmLossesDeclared)
            assertTrue(alice.sendDm(bob, "alice after"))
            assertTrue(bob.sendDm(alice, "bob after"))
            lab.await(1) { bob.count(alice, "alice after") }
            lab.await(1) { alice.count(bob, "bob after") }
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
            assertEquals("still nothing declared", declared, alice.metrics.keys().dmLossesDeclared)
        }

    /**
     * The session-set contract §8 (revision 178 as amended): Alice's clock runs 72 h fast when she declares, apart from Bob,
     * and is then corrected. Her 48 h retry restarts at the correction and also waits for her clock to pass the declared
     * stamp, then for the 6 h floor stamped with it: nothing 48 h on, nothing short of the floor's end, and one retry past
     * it. Its init is newer than the declaration it replaces, so Bob hears it as a loss, never as overtaken. Here the first
     * declaration reaches him first: a loss of its own, then the retry a second.
     */
    @Test
    fun aClockCorrectedThreeDaysBackRetriesOnceHeardAfterTheFirst() = clockCorrectedThreeDaysBack(firstLandsFirst = true)

    /**
     * [aClockCorrectedThreeDaysBackRetriesOnceHeardAfterTheFirst] with the retry reaching Bob first: it is one loss, and
     * the first declaration, older than a loss he holds, is added overtaken and is no loss.
     */
    @Test
    fun aClockCorrectedThreeDaysBackRetriesOnceHeardBeforeTheFirst() = clockCorrectedThreeDaysBack(firstLandsFirst = false)

    private fun clockCorrectedThreeDaysBack(firstLandsFirst: Boolean) =
        runBlocking {
            val (alice, bob) = inTheSet()
            lab.unlink(alice, bob)
            val declared = alice.metrics.keys().dmLossesDeclared
            val bobHeard = bob.metrics.keys().dmLossesHeard
            lab.clock.skew(alice.name, THREE_DAYS_MS)
            val beforeFirst = alice.custodyIdsTo(bob)
            assertNull("alice's declaration went out", alice.resetSession(bob))
            val firstIds = alice.custodyIdsTo(bob) - beforeFirst
            val standing = checkNotNull(alice.sessionSetWith(bob)).set
            val first = checkNotNull(standing.declared) { "alice declared nothing" }
            val initAt = checkNotNull(standing.session(first)?.initAt)
            // The floor's stamp, taken at the tap: a pass before its 6 h end mints nothing, whatever wall time runs meanwhile.
            val floorEnds = checkNotNull(standing.lossDeclaredAt) + FLOOR_MS

            lab.clock.skew(alice.name, 0L)
            alice.reoffer()
            lab.clock.advance(RETRY_MS)
            alice.reoffer()
            assertNoRetry(alice, bob, first, "48 h after the correction")
            lab.clock.advance(floorEnds - FLOOR_MARGIN_MS - lab.clock.now())
            alice.reoffer()
            assertNoRetry(alice, bob, first, "short of the 6 h floor's end")
            assertEquals("one declaration so far", declared + 1, alice.metrics.keys().dmLossesDeclared)

            val beforeRetry = alice.custodyIdsTo(bob)
            lab.clock.advance(2 * FLOOR_MARGIN_MS)
            alice.reoffer()
            val record = checkNotNull(alice.sessionSetWith(bob)).set
            assertTrue("the retry fell due: $record", record.declared != first || record.owedDeclaration != null)
            lab.await(1) { if (alice.metrics.keys().dmLossesDeclared >= declared + 2) 1 else 0 }
            val retry = checkNotNull(alice.sessionSetWith(bob)?.set?.declared)
            assertTrue("newer than the one it replaces", checkNotNull(sessionOf(alice, bob, retry)?.initAt) > initAt)
            lab.await(1) { if ((alice.custodyIdsTo(bob) - beforeRetry).isNotEmpty()) 1 else 0 }
            val retryIds = alice.custodyIdsTo(bob) - beforeRetry - firstIds

            if (firstLandsFirst) {
                // Every flagged frame of hers but the first declaration's waits: the retry's init rides only flagged frames.
                lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.isFlaggedFrom(alice) && it.envelopeId() !in firstIds } }
                lab.await(1) { if (sessionOf(bob, alice, first)?.heardLoss == true) 1 else 0 }
                assertEquals("the first is a loss", bobHeard + 1, bob.metrics.keys().dmLossesHeard)
                lab.unlink(alice, bob)
                lab.link(alice, bob)
                lab.await(1) { if (sessionOf(bob, alice, retry)?.heardLoss == true) 1 else 0 }
            } else {
                lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.envelopeId() in firstIds } }
                lab.await(1) { if (sessionOf(bob, alice, retry)?.heardLoss == true) 1 else 0 }
                lab.unlink(alice, bob)
                lab.link(alice, bob)
                lab.await(1) { if (sessionOf(bob, alice, first) != null) 1 else 0 }
                assertFalse("the first, landing after, is overtaken", checkNotNull(sessionOf(bob, alice, first)).heardLoss)
            }
            assertTrue("the retry's frames were caught: $retryIds", retryIds.isNotEmpty())
            assertTrue(alice.sendDm(bob, "alice after"))
            assertTrue(bob.sendDm(alice, "bob after"))
            lab.await(1) { bob.count(alice, "alice after") }
            lab.await(1) { alice.count(bob, "bob after") }
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
            alice.reoffer()
            assertEquals("the tap and one retry", declared + 2, alice.metrics.keys().dmLossesDeclared)
            assertEquals("bob's losses", bobHeard + if (firstLandsFirst) 2 else 1, bob.metrics.keys().dmLossesHeard)
        }

    /** [node]'s session [id] in its set toward [peer], if held. */
    private suspend fun sessionOf(
        node: LabNode,
        peer: LabNode,
        id: SessionId,
    ) = node.sessionSetWith(peer)?.set?.session(id)

    /** Alice's declaration [first] toward [peer] still stands, and nothing is owed. */
    private suspend fun assertNoRetry(
        alice: LabNode,
        peer: LabNode,
        first: SessionId,
        at: String,
    ) {
        val set = checkNotNull(alice.sessionSetWith(peer)).set
        assertEquals("$at: still the first declaration", first, set.declared)
        assertNull("$at: nothing owed", set.owedDeclaration)
    }

    /** How many times a pass dropped a held reset toward [peer] as outside the keep set, read off its log line. */
    private fun droppedOutsideTheKeepSet(peer: LabNode): Int =
        ShadowLog.getLogs().count {
            it.msg.startsWith(
                "dropped the held on-demand reset to ${peer.nodeId}: the peer is outside the keep set",
            )
        }

    /**
     * [inTheSet], then Alice's held `pqkeys` frame of Bob's evicted (the pin and its floor stay), and every `pqkeys` frame
     * of his withheld from her until [becomeReadyToward]: she isn't ready toward him, while he stays kept and pinned.
     */
    private suspend fun notReadyInTheSet(): Pair<LabNode, LabNode> {
        val (alice, bob) = inTheSet()
        bob.transport.lossy(alice.transport) { it.isPqKeysFrom(bob) }
        alice.evictPqKeysOf(bob)
        assertFalse("alice isn't ready toward bob", alice.manager.pqReady(bob.nodeId))
        return alice to bob
    }

    /** [node]'s ask for [peer]'s `pqkeys` past the grace, the filter gone, until [node] pins them, as `PqOwedResetLabTest`. */
    private suspend fun becomeReadyToward(
        node: LabNode,
        peer: LabNode,
    ) {
        peer.transport.lossy(node.transport)
        node.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        node.reoffer()
        lab.awaitPinned(node, peer, peer.publishedVersion())
    }

    /** [why] is the answer of a tap that was held: a new hold, or one at the held mark that adds nothing ([already]). */
    private fun assertHeld(
        why: String?,
        already: Boolean = false,
    ) = assertTrue("held: $why", why?.startsWith(if (already) "held already until ready" else "held until ready") == true)

    /** Alice and Bob met, befriended, and each wrote once, both in the set. */
    private suspend fun inTheSet(): Pair<LabNode, LabNode> {
        val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        assertTrue(alice.sendDm(bob, "alice opens"))
        assertTrue(bob.sendDm(alice, "bob answers"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        lab.awaitTickedBothWays(alice, bob)
        assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
        return alice to bob
    }

    private fun isChatFrom(
        node: LabNode,
        wire: WireEnvelope,
    ): Boolean = WireCodec.decodeEnvelope(wire.signed)?.let { it.type == FrameType.CHAT && it.senderId == node.nodeId } == true

    private companion object {
        const val TEXT = "to bob"
        const val MINUTE_MS = 60_000L

        /** Past §6's 48 h retry. */
        const val RETRY_MS = 48 * 60 * MINUTE_MS + MINUTE_MS
        const val THREE_DAYS_MS = 72 * 60 * MINUTE_MS
        const val FLOOR_MS = 6 * 60 * MINUTE_MS
        const val FLOOR_MARGIN_MS = 20 * MINUTE_MS
    }
}
