package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.IntroState
import app.getknit.knit.mesh.IntroSync
import app.getknit.knit.mesh.SeedSendFloor
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.ScopeConfigPayload
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.FakeSpool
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

    /**
     * Alice and Bob on one radio link, each holding the other's profile and prekey, neither a contact of the other. With
     * [spool] both are on that relay too, which is what makes a group hold a root.
     */
    private suspend fun pair(spool: FakeSpool? = null): Pair<LabNode, LabNode> {
        val alice = lab.node("alice", spool = spool).apply { setDisplayName("Alice") }
        val bob = lab.node("bob", spool = spool).apply { setDisplayName("Bob") }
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

    /**
     * Bob is still quiet toward Alice (ADR 2026-12.ajfq, #377): nothing he sent on his own answered her add. Her intro
     * stays unconfirmed at SENT, he has sealed nothing on his responder row and answered nothing, and his request stands.
     */
    private suspend fun assertStillOneSided(
        alice: LabNode,
        bob: LabNode,
        step: String,
    ) {
        assertFalse("$step: alice is unconfirmed", alice.session(bob)?.confirmed == true)
        assertEquals("$step: alice's intro waits", IntroState.SENT, alice.introState(bob))
        assertEquals("$step: bob sealed nothing on his row", 0, bob.session(alice)?.sendEpoch)
        assertEquals("$step: bob answered nothing", 0L, bob.metrics.keys().introsAnswered)
        assertTrue("$step: bob's request stands", alice.nodeId in bob.contactRequesters())
    }

    /** Bob adds Alice back by [add]; both sessions confirm on one root and a DM from each converges. */
    private suspend fun addBackAndConverge(
        alice: LabNode,
        bob: LabNode,
        add: suspend () -> Unit,
    ) {
        add()
        lab.await(2) { listOf(alice.session(bob), bob.session(alice)).count { it?.confirmed == true } }
        // Awaited, not read once (chaos seed 918829841): an init of Alice's that opens between the accept's write and Bob's
        // acceptance watcher is answered at once by the gate, which reads the accept live, so Alice can confirm before the
        // watcher's pass clears the request. The clear follows; a request that stood for good still fails here.
        lab.await(1) { if (alice.nodeId in bob.contactRequesters()) 0 else 1 }
        lab.await(2) { listOf(alice.dmExportRoot(bob), bob.dmExportRoot(alice)).count { it != null } }
        assertArrayEquals("one DM scope root on both sides", alice.dmExportRoot(bob), bob.dmExportRoot(alice))

        assertTrue(alice.sendDm(bob, "you added me back"))
        assertTrue(bob.sendDm(alice, "I did"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
        // Bob has handled Alice's DM, and a pipe delivers in order: a request raised again after the clear shows here.
        assertFalse("the request stays cleared", alice.nodeId in bob.contactRequesters())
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

    /**
     * #377's case (ADR 2026-12.ajfq): Alice adds Bob and posts in Nearby. Bob delivers the post and ticks it, but he is
     * quiet toward her — her intro made him a responder that has never sealed, and he has not added her — so the tick goes
     * as the cleartext receipt. Alice still sees his tick, while her add stays unanswered: her intro waits and is re-sent,
     * her session stays unconfirmed, and his request stands. Adding her back then meets on one root.
     */
    @Test
    fun aRoomTickToSomeoneWhoAddedUsGoesClearAndAnswersNothing() =
        runBlocking {
            val (alice, bob) = pair()
            alice.importCard(bob.mintCard())
            awaitHeldRequest(alice, bob)

            assertTrue(alice.sendRoom("hello, nearby"))
            val post = alice.ownMessageId(Conversations.NEARBY, "hello, nearby")
            lab.awaitReceipt(alice, post, bob)
            assertTrue("bob's tick went clear", bob.metrics.receipts().receiptsQuiet >= 1)
            assertStillOneSided(alice, bob, "after the tick")

            // Her intro is still pending: past its floor her heal re-sends it, and his tick changed nothing about that.
            val sent = alice.metrics.keys().introsSent
            val holds = bob.metrics.keys().introAnswersHeld
            lab.clock.advance(IntroSync.RESEND_FLOOR_MS)
            alice.heal()
            lab.await(1) { if (alice.metrics.keys().introsSent > sent) 1 else 0 }
            // Bob opened the re-send and held it again, before he adds her (chaos seed 736482187), and its post-commit half
            // has run too: the request's record runs after the hold is counted, and one still in flight at the accept could
            // land after the accept's clear. That would be the request store's race, not this scenario's.
            lab.await(1) { if (bob.metrics.keys().introAnswersHeld > holds) 1 else 0 }
            bob.transport.awaitInboundDrained()
            assertStillOneSided(alice, bob, "after the re-send")
            // As in the dismiss case: the jump moved the calendar, and the digest exchange is the re-offer's. Poke it.
            alice.reoffer()
            bob.reoffer()

            addBackAndConverge(alice, bob) { bob.accept(alice.nodeId) }
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { Conversations.NEARBY }
        }

    /**
     * The group half of #377 (ADR 2026-12.ajfq), with the spool off so the group holds no root and no root gossip runs:
     * Alice adds Bob, then makes a group with him and writes in it. The group is still a request on Bob's side. Bob adopts
     * her seed (so he reads the post) but holds its ack, and his tick goes clear: her add stays unanswered, as in the room
     * case, across her seed's re-send. Once Bob accepts the group, the quiet test's group clause opens and his phone acks
     * her newest seed at once (contract revision 6), and that ack confirms Alice.
     */
    @Test
    fun aGroupRequestsSeedIsAdoptedButUnackedAndItsTickGoesClearUntilTheGroupIsAccepted() =
        runBlocking {
            val (alice, bob) = pair()
            alice.importCard(bob.mintCard())
            awaitHeldRequest(alice, bob)

            val groupId = alice.createGroup(bob)
            assertTrue(alice.sendGroup(groupId, "a group bob never asked for"))
            val post = alice.ownMessageId(groupId, "a group bob never asked for")
            lab.awaitReceipt(alice, post, bob)
            assertTrue("bob adopted her seed", bob.metrics.groups().groupSeedsAdopted >= 1)
            assertTrue("and held its ack", bob.metrics.groups().groupSeedAcksHeld >= 1)
            assertTrue("his tick went clear", bob.metrics.receipts().receiptsQuiet >= 1)
            assertStillOneSided(alice, bob, "after the group post")

            // Her outbox re-sends the unacked seed on the re-offer; still a request, so still held.
            val held = bob.metrics.groups().groupSeedAcksHeld
            // Past the back-off's cap, so this re-offer's flush is never floored by a re-send an earlier pass already made
            // (a link-up or profile flush under a slow schedule: chaos seed 918829849).
            lab.clock.advance(SeedSendFloor.CAP_MS)
            alice.reoffer()
            lab.await(1) { if (bob.metrics.groups().groupSeedAcksHeld > held) 1 else 0 }
            assertStillOneSided(alice, bob, "after the seed's re-send")

            // Bob accepts the group: his phone acks her newest seed at once (contract revision 6), which confirms her.
            bob.accept(groupId)
            lab.await(1) { if (alice.session(bob)?.confirmed == true) 1 else 0 }
            assertTrue("bob sealed his first frame to her", (bob.session(alice)?.sendEpoch ?: 0) > 0)
            assertTrue(alice.sendGroup(groupId, "now you are in"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2) { groupId }
        }

    /**
     * A group scope config Bob's phone issues for a group that is still a request (ADR 2026-12.ajfq, quiet-ticks §3): the
     * config seals only while every other member's session is confirmed and exported, and Bob's quiet row with Alice isn't
     * exported, so it mints Bob no seed and seals nothing to her. Once Bob accepts the group, the ack that accept sends
     * ends the quiet row, and the config goes.
     */
    @Test
    fun aGroupScopeConfigSealsNothingTowardSomeoneWhoAddedUs() =
        runBlocking {
            val (alice, bob) = pair()
            alice.importCard(bob.mintCard())
            awaitHeldRequest(alice, bob)
            val groupId = alice.createGroup(bob)
            assertTrue(alice.sendGroup(groupId, "a group bob never asked for"))
            lab.awaitReceipt(alice, alice.ownMessageId(groupId, "a group bob never asked for"), bob)

            val config =
                ScopeConfigPayload(
                    groupId = groupId,
                    spools = listOf("wss://public-2.spool.getknit.app/spool/v1"),
                    maxFrames = 400,
                    ttlMs = 48 * 60 * 60_000L,
                    maxBlob = 65_536,
                    version = 1,
                )
            assertFalse("bob's config waits for the group", bob.sendScopeConfig(groupId, config))
            assertEquals("bob minted no seed", 0L, bob.metrics.groups().groupSeedsSent)
            assertStillOneSided(alice, bob, "after bob's config")

            bob.accept(groupId)
            lab.await(1) { if (alice.session(bob)?.confirmed == true) 1 else 0 }
            assertTrue("bob's config goes once he has sealed to her", bob.sendScopeConfig(groupId, config))
            assertTrue(alice.sendGroup(groupId, "now you are in"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2) { groupId }
        }

    /**
     * The spool-on group case (ADR 2026-12.ajfq, quiet-ticks revision 2): Alice's group holds a root, which her seed
     * carries. Bob adopts seed and root, and his root-only gossip back to her — the root echoed from her own seed, since
     * adoption records no gossip — is held while he is quiet, across a re-link and the 60 s re-offer: her add stays
     * unanswered. Once Bob accepts the group, his next re-offer sends the gossip, his first seal to her.
     */
    @Test
    fun aQuietMembersRootGossipWaitsUntilTheGroupIsAccepted() =
        runBlocking {
            val (alice, bob) = pair(FakeSpool())
            alice.importCard(bob.mintCard())
            awaitHeldRequest(alice, bob)

            val groupId = alice.createGroup(bob)
            assertTrue(alice.sendGroup(groupId, "a group with a root"))
            lab.awaitReceipt(alice, alice.ownMessageId(groupId, "a group with a root"), bob)
            lab.await(1) { if (bob.metrics.groups().groupRootsAdopted >= 1) 1 else 0 }

            // Bob's re-offer and a re-link each reach his flush: the root is due to Alice, and held.
            val held = bob.metrics.groups().groupSeedSendsHeld
            bob.reoffer()
            lab.await(1) { if (bob.metrics.groups().groupSeedSendsHeld > held) 1 else 0 }
            lab.unlink(alice, bob)
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            bob.reoffer()
            assertStillOneSided(alice, bob, "with the root held")

            // Accepted: his phone acks her seed at once, and the held send left no floor and no gossip mark behind, so the
            // next re-offer sends the gossip too, held no more.
            bob.accept(groupId)
            val heldBefore = bob.metrics.groups().groupSeedSendsHeld
            bob.reoffer()
            assertEquals("nothing held once accepted", heldBefore, bob.metrics.groups().groupSeedSendsHeld)
            assertTrue("the gossip went, sealed", (bob.session(alice)?.sendEpoch ?: 0) > 0)
            lab.await(1) { if (alice.session(bob)?.confirmed == true) 1 else 0 }
            lab.assertConverged(listOf(alice, bob), atLeast = 1) { groupId }
        }

    /**
     * A key request toward someone who added us waits (ADR 2026-12.ajfq, quiet-ticks §3). Alice adds Bob and makes a group
     * with him; her seed is held on the pipe, so her posts reach Bob unreadable. His third unreadable post would ask Alice for
     * the key, but he is quiet toward her: the request is held, nothing is sealed, and the pair stays one-sided. Once Bob
     * accepts the group, the next unreadable post asks at once (the held one spent no budget), and the pair converges.
     * Board-less, so the held pipe is Bob's only way to Alice's seed.
     */
    @Test
    fun aKeyRequestTowardSomeoneWhoAddedUsWaitsUntilTheGroupIsAccepted() =
        runBlocking {
            val alice = lab.node("alice", board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", board = false).apply { setDisplayName("Bob") }
            lab.linkAll(alice to bob)
            lab.awaitAcquainted(alice, bob)
            alice.importCard(bob.mintCard())
            awaitHeldRequest(alice, bob)

            val groupId = alice.createGroup(bob)
            alice.transport.hold(bob.transport)
            (1..3).forEach { assertTrue(alice.sendGroup(groupId, "unreadable $it")) }
            lab.await(3) { alice.transport.held(bob.transport).count { it.isGroupFrame() } }
            alice.transport.releaseWhere(bob.transport) { it.isGroupFrame() }
            lab.await(1) { if (bob.metrics.groups().groupKeyRequestsHeld >= 1) 1 else 0 }
            assertEquals("nothing asked while quiet", 0L, bob.metrics.groups().groupKeyRequestsSent)
            assertStillOneSided(alice, bob, "with the request held")

            bob.accept(groupId)
            assertTrue(alice.sendGroup(groupId, "one more"))
            lab.await(1) { alice.transport.held(bob.transport).count { it.isGroupFrame() } }
            alice.transport.releaseWhere(bob.transport) { it.isGroupFrame() }
            lab.await(1) {
                bob.metrics
                    .groups()
                    .groupKeyRequestsSent
                    .toInt()
            }
            alice.transport.release(bob.transport)
            lab.assertConverged(listOf(alice, bob), atLeast = 4) { groupId }
        }

    /**
     * A block plays no part in quietness (ADR 2026-12.ajfq, quiet-ticks §1; ADR 010): Bob blocks Alice, who added him, and
     * later unblocks her. Her room posts are ticked in the clear all along, and Bob seals nothing to her, so neither the
     * block nor its lifting shows on the air.
     */
    @Test
    fun blockingAndUnblockingSomeoneWhoAddedUsMovesNeitherTheTickNorTheQuiet() =
        runBlocking {
            val (alice, bob) = pair()
            alice.importCard(bob.mintCard())
            awaitHeldRequest(alice, bob)

            suspend fun tickGoesClear(text: String) {
                val quiet = bob.metrics.receipts().receiptsQuiet
                assertTrue(alice.sendRoom(text))
                lab.awaitReceipt(alice, alice.ownMessageId(Conversations.NEARBY, text), bob)
                assertTrue("$text: the tick went clear", bob.metrics.receipts().receiptsQuiet > quiet)
                assertEquals("$text: bob sealed nothing", 0, bob.session(alice)?.sendEpoch)
                assertFalse("$text: alice is unconfirmed", alice.session(bob)?.confirmed == true)
                // Bob's request goes with the block, by design; Alice's intro does not, and still waits for an answer.
                assertEquals("$text: alice's intro waits", IntroState.SENT, alice.introState(bob))
            }
            bob.block(alice)
            tickGoesClear("while blocked")
            bob.unblock(alice)
            tickGoesClear("after the unblock")
            // The post that landed while Bob blocked Alice never shows in his room (ADR 010), so he rides the oracle as a
            // carrier, holding what she holds, as `BlockAndRequestLabTest` does.
            lab.assertConverged(listOf(alice), atLeast = 2, carriers = listOf(bob)) { Conversations.NEARBY }
        }

    /** A group frame: a chat frame naming a group. */
    private fun WireEnvelope.isGroupFrame(): Boolean =
        WireCodec.decodeEnvelope(signed)?.let { it.type == FrameType.CHAT && it.group != null } == true

    /** A Nearby-room post by either side, the original or a copy one relays back to its author. */
    private fun WireEnvelope.isRoomPost(): Boolean =
        WireCodec.decodeEnvelope(signed)?.let { it.type == FrameType.CHAT && it.recipientId == null && it.group == null } == true

    /** A chat frame [node] addressed to someone: a sealed DM-form frame, here the tick for the other's post. */
    private fun WireEnvelope.isAddressedChatFrom(node: LabNode): Boolean =
        WireCodec.decodeEnvelope(signed)?.let { it.type == FrameType.CHAT && it.senderId == node.nodeId && it.recipientId != null } == true
}
