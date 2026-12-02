package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.IntroState
import app.getknit.knit.mesh.IntroSync
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * One side adds, the other is asked (ADR 2026-11.sc3w). Alice adds Bob — imports his link or scans his code — over the
 * radio. Bob's phone opens her intro, which is marked `contactRequest`, records a request to add her back and holds its
 * answer: her line stays at SENT, and Bob exports no DM scope for a responder he has never sealed on (#290 for intros).
 * Once Bob adds her the answer goes at once, both sessions confirm on one root, and a DM converges. Dismissed, the same
 * intro's re-send raises nothing.
 */
@RunWith(RobolectricTestRunner::class)
class OneSidedAddLabTest {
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

    /** Alice and Bob on one radio link, each holding the other's profile and prekey, neither a contact of the other. */
    private suspend fun pair(): Pair<LabNode, LabNode> {
        val alice = lab.node("alice").apply { setDisplayName("Alice") }
        val bob = lab.node("bob").apply { setDisplayName("Bob") }
        lab.linkAll(alice to bob)
        lab.awaitAcquainted(alice, bob)
        return alice to bob
    }

    /**
     * Bob has opened Alice's marked intro and held his answer: the request stands, his responder session exists, the
     * gate counted the hold, and nothing of his reached her. The hold count is the event the rest is read after — the
     * answer it replaced would have gone in the same step.
     */
    private suspend fun awaitHeldRequest(
        alice: LabNode,
        bob: LabNode,
        holdsBefore: Long = 0L,
    ) {
        lab.await(1) { if (alice.nodeId in bob.contactRequesters()) 1 else 0 }
        lab.await(1) { if (bob.metrics.keys().introAnswersHeld > holdsBefore) 1 else 0 }
        assertTrue("bob opened the intro", bob.session(alice)?.hasSession == true)
        assertFalse("alice heard nothing back", alice.session(bob)?.confirmed == true)
        assertEquals(IntroState.SENT, alice.introState(bob))
        assertNull("bob exports no DM scope for a stranger he never sealed on", bob.dmExportRoot(alice))
        assertNull("alice's own init exports nothing either", alice.dmExportRoot(bob))
    }

    /** Bob adds Alice back by [add]; both sessions confirm on one root and a DM from each converges. */
    private suspend fun addBackAndConverge(
        alice: LabNode,
        bob: LabNode,
        add: suspend () -> Unit,
    ) {
        add()
        lab.await(2) { listOf(alice.session(bob), bob.session(alice)).count { it?.confirmed == true } }
        assertFalse("the request clears", alice.nodeId in bob.contactRequesters())
        lab.await(2) { listOf(alice.dmExportRoot(bob), bob.dmExportRoot(alice)).count { it != null } }
        assertArrayEquals("one DM scope root on both sides", alice.dmExportRoot(bob), bob.dmExportRoot(alice))

        assertTrue(alice.sendDm(bob, "you added me back"))
        assertTrue(bob.sendDm(alice, "I did"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
    }

    /**
     * The crypto review's first blocking finding: two strangers in the room tick each other's posts while their pipes
     * hold, so both seal a first frame to the other and both initiate. The race's loser (the higher node id) adopts the
     * winner's root as its responder, and holds no answer: it has sealed to the winner before, its own init, so the gate
     * lets it answer at once (ADR 2026-11.sc3w). Held, the winner stayed an unconfirmed initiator on a root the loser
     * exports, which over a relay strands every DM between them. The oracle excuses only a responder that never sealed.
     */
    @Test
    fun strangersWhoRaceOnRoomTicksStillMeetOnOneRoot() =
        runBlocking {
            val (alice, bob) = pair()
            val (winner, loser) = if (alice.nodeId < bob.nodeId) alice to bob else bob to alice

            alice.transport.hold(bob.transport)
            bob.transport.hold(alice.transport)
            assertTrue(alice.sendRoom("alice posts"))
            assertTrue(bob.sendRoom("bob posts"))
            // Each post crosses; each side's tick for it, its first sealed frame to the other, parks behind the pipe.
            lab.await(1) { alice.transport.held(bob.transport).count { it.isRoomPostFrom(alice.nodeId) } }
            lab.await(1) { bob.transport.held(alice.transport).count { it.isRoomPostFrom(bob.nodeId) } }
            // Only the posts go: with every node a board a post also crosses the air, which no pipe holds, so one side's
            // tick may already be parked here. Let through with the posts, it reaches the other before that side ticks,
            // and nothing then parks for the wait below.
            alice.transport.releaseWhere(bob.transport) { it.isRoomPost() }
            bob.transport.releaseWhere(alice.transport) { it.isRoomPost() }
            lab.await(1) { alice.transport.held(bob.transport).count { it.isAddressedChatFrom(alice) } }
            lab.await(1) { bob.transport.held(alice.transport).count { it.isAddressedChatFrom(bob) } }
            alice.transport.release(bob.transport)
            bob.transport.release(alice.transport)

            lab.await(1) { if (loser.session(winner)?.weAreInitiator == false) 1 else 0 }
            assertTrue("the loser had sealed to the winner first: a race", (loser.session(winner)?.sendEpoch ?: 0) > 0)
            lab.assertConverged(listOf(alice, bob), atLeast = 2) { Conversations.NEARBY }
            assertTrue("the winner confirmed on the loser's answer", winner.session(loser)?.confirmed == true)
        }

    @Test
    fun aLinkImportReachesTheOtherAsARequestAndConnectsOnlyOnceAdded() =
        runBlocking {
            val (alice, bob) = pair()

            alice.importCard(bob.mintCard())
            awaitHeldRequest(alice, bob)

            addBackAndConverge(alice, bob) { bob.accept(alice.nodeId) }
            lab.await(1) { if (alice.introState(bob) == IntroState.CONNECTED) 1 else 0 }
        }

    @Test
    fun aScanReachesTheCodesOwnerAsARequest() =
        runBlocking {
            val (alice, bob) = pair()

            alice.scanCode(bob.mintCard())
            awaitHeldRequest(alice, bob)

            // Bob taps Add on the request rather than scanning Alice's code back.
            addBackAndConverge(alice, bob) { bob.accept(alice.nodeId) }
        }

    @Test
    fun aDismissedRequestIsNotRaisedAgainByTheSameIntrosResend() =
        runBlocking {
            val (alice, bob) = pair()

            alice.importCard(bob.mintCard())
            awaitHeldRequest(alice, bob)
            bob.dismissRequest(alice)
            assertTrue(bob.contactRequesters().isEmpty())

            // Past the re-send floor Alice's heal sends the same pending intro again, under the same init.
            val holds = bob.metrics.keys().introAnswersHeld
            val sent = alice.metrics.keys().introsSent
            lab.clock.advance(IntroSync.RESEND_FLOOR_MS)
            alice.heal()
            lab.await(1) { if (alice.metrics.keys().introsSent > sent) 1 else 0 }
            lab.await(1) { if (bob.metrics.keys().introAnswersHeld > holds) 1 else 0 }
            assertTrue("the dismissed intro raises nothing", bob.contactRequesters().isEmpty())
            assertFalse(alice.session(bob)?.confirmed == true)
            // The jump moved the calendar, not the schedulers: the heal republished Alice's profile past the reflood
            // floor, and the digest exchange that carries it to Bob is the 60 s re-offer's. Poke it.
            alice.reoffer()
            bob.reoffer()

            // Adding her later still connects: the accept answers the init the re-send left owed.
            addBackAndConverge(alice, bob) { bob.accept(alice.nodeId) }
        }

    /** A Nearby-room post by either side, the original or a copy one relays back to its author. */
    private fun WireEnvelope.isRoomPost(): Boolean =
        WireCodec.decodeEnvelope(signed)?.let { it.type == FrameType.CHAT && it.recipientId == null && it.group == null } == true

    /** A chat frame [node] addressed to someone: a sealed DM-form frame, here the tick for the other's post. */
    private fun WireEnvelope.isAddressedChatFrom(node: LabNode): Boolean =
        WireCodec.decodeEnvelope(signed)?.let { it.type == FrameType.CHAT && it.senderId == node.nodeId && it.recipientId != null } == true
}
