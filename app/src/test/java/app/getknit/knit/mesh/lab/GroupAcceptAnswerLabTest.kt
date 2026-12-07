package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.FakeSpool
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A co-member's init that opens while its group is still a request is answered when the group becomes accepted, by
 * whatever accepts it (#387, ADR 2026-11.sc3w and ADR 2026-12.ajfq, both amended 2026-12-05).
 *
 * Alice creates a group with Bob and Carol, both her contacts, and posts. Bob adopts her root and echoes it to Carol, a
 * stranger to him, so his root gossip seals an X3DH init and he is the initiator. When that echo reaches Carol before
 * anything of Alice's, Carol pins the group from its roster with no message in it: a request, so the answer gate holds
 * her answer to Bob. Alice's post then lands and accepts the group through its sender, which moves none of the accepted,
 * verified or blocked sets. Before the fix nothing asked the gate again, and Bob stayed an unconfirmed initiator until a
 * later trigger: the 60 s neighbour re-offer when the two are linked, and over a relay only a seal of either or a profile
 * re-pin. The chaos sweep found it as `LinkBesideRadioLabTest`'s one-sided Bob↔Carol session (seed 47491938832).
 */
@RunWith(RobolectricTestRunner::class)
class GroupAcceptAnswerLabTest {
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

    /** The medic's forced order: Bob and Carol linked, as in the sweep's failure. */
    @Test
    fun aCoMembersInitOpenedWhileTheGroupIsARequestIsAnsweredWhenAContactsPostAcceptsIt() =
        runBlocking { forcedOrder(bobAndCarolLinked = true, restartCarol = false) }

    /**
     * Bob and Carol never linked: each reaches the other only through Alice's radio or the relay, so no neighbour re-offer
     * between them can pay the answer whatever the wait. Only the group's accept does.
     */
    @Test
    fun aCoMemberNeverLinkedToUsIsAnsweredWhenAContactsPostAcceptsTheGroup() =
        runBlocking { forcedOrder(bobAndCarolLinked = false, restartCarol = false) }

    /**
     * Carol restarts after opening Bob's init, which drops IntroSync's in-memory debt, and Alice's post reaches her only
     * after the restart, in the backlog of her first link-up or the relay: before or after the acceptance watcher's first
     * snapshot, both of which must answer the responder row Bob's init left.
     */
    @Test
    fun aCoMembersInitOpenedBeforeARestartIsAnsweredWhenTheBacklogAcceptsTheGroup() =
        runBlocking { forcedOrder(bobAndCarolLinked = false, restartCarol = true) }

    /**
     * #387's regression guard: the ack on accept must not be suppressed for a seed whose ack was held. Bob, a stranger to
     * Carol, posts while the group is still a request to her, so his seed reaches her and is adopted with its ack held
     * (she is quiet toward him). Alice's post then accepts the group, and Carol's pass acks Bob's seed at once, on the lab
     * clock as it stood: Bob's outbox records the ack without a re-send of his, which his seed floor would hold back for
     * 15 minutes. Only that is checked here: that an adoption's own ack is never repeated by the pass (a duplicate) is
     * `CustodyLabTest`'s card-only contact and `MeshManagerTest`'s seed-in-flight cases.
     *
     * Alice's frames reach Carol first and alone, the relay still muted: Bob's post, released with them, could draw
     * Carol's tick to Bob, which seals on her row before the pass reads it as never sealed, and the pass then rightly
     * leaves the ack to Bob's re-send.
     */
    @Test
    fun aSeedAdoptedWhileTheGroupIsARequestIsAckedWhenAContactsPostAcceptsIt() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob, carol) = trio(spool, bobAndCarolLinked = false)
            val groupId = openBobsInitWhileTheGroupIsARequest(spool, alice, bob, carol, bobAndCarolLinked = false)
            val heldBefore = carol.metrics.groups().groupSeedAcksHeld
            assertTrue(bob.sendGroup(groupId, "from bob"))
            // Bob's seed to Carol rides Alice's held pipe; his post, a group frame, stays held behind it.
            val bobsSeedToCarol = { w: WireEnvelope ->
                WireCodec.decodeEnvelope(w.signed)?.let { it.senderId == bob.nodeId && it.recipientId == carol.nodeId } == true
            }
            lab.await(1) { alice.transport.held(carol.transport).count(bobsSeedToCarol) }
            alice.transport.releaseWhere(carol.transport, bobsSeedToCarol)
            lab.await(1) { if (carol.metrics.groups().groupSeedAcksHeld > heldBefore) 1 else 0 }
            assertEquals("bob's outbox saw carol's ack while she was quiet", 0, seedAckedBy(bob, groupId, carol))

            val fromBob = { w: WireEnvelope -> WireCodec.decodeEnvelope(w.signed)?.senderId == bob.nodeId }
            alice.transport.releaseWhere(carol.transport) { !fromBob(it) }
            assertTrue(
                "carol's held ack of bob's seed never went when alice's post accepted the group:\n${lab.report(listOf(alice, bob, carol))}",
                lab.tryAwait(1) { if (seedAckedBy(bob, groupId, carol) > 0) 1 else 0 },
            )
            alice.transport.release(carol.transport)
            spool.unmute()
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 2) { groupId }
        }

    /** The epoch [member] has acknowledged of [author]'s seed for [groupId], as [author]'s outbox records it (0: none). */
    private suspend fun seedAckedBy(
        author: LabNode,
        groupId: String,
        member: LabNode,
    ): Int =
        author.db
            .groupRatchetDao()
            .keySend(groupId, member.nodeId)
            ?.ackedEpoch ?: 0

    /**
     * Alice is a contact of both, Bob and Carol strangers to each other. Nothing reaches Carol but what this lets through:
     * the relay muted, her radio pipes held. Alice creates the group and posts; once Bob holds the initiator's row toward
     * Carol, only his DMs to her go, and once she holds the responder's row with her answer held, the rest follows (with
     * [restartCarol], after a restart that loses what the held pipe parked, so custody and the relay bring it).
     */
    private suspend fun forcedOrder(
        bobAndCarolLinked: Boolean,
        restartCarol: Boolean,
    ) {
        val spool = FakeSpool()
        val (alice, bob, carol) = trio(spool, bobAndCarolLinked)
        val groupId = openBobsInitWhileTheGroupIsARequest(spool, alice, bob, carol, bobAndCarolLinked)
        if (restartCarol) {
            // The links go with the stack, and what the held pipes parked with them: Alice's post comes back through her
            // custody on the next link-up, or the relay.
            carol.restart()
            lab.linkAll(*links(alice, bob, carol, bobAndCarolLinked).filter { carol in it.toList() }.toTypedArray())
        } else {
            alice.transport.release(carol.transport)
            if (bobAndCarolLinked) bob.transport.release(carol.transport)
        }
        spool.unmute()
        assertTrue(
            "carol never answered bob's init once the group was accepted:\n${lab.report(listOf(alice, bob, carol))}",
            lab.tryAwait(1) { if (bob.session(carol)?.confirmed == true) 1 else 0 },
        )
        lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
    }

    /** The radio links: Alice to each, and Bob to Carol only when [bobAndCarolLinked]. */
    private fun links(
        alice: LabNode,
        bob: LabNode,
        carol: LabNode,
        bobAndCarolLinked: Boolean,
    ): List<Pair<LabNode, LabNode>> = listOfNotNull(alice to bob, alice to carol, (bob to carol).takeIf { bobAndCarolLinked })

    /** Alice met each on the relay (a contact of both), then the radios of [links], everyone acquainted. */
    private suspend fun trio(
        spool: FakeSpool,
        bobAndCarolLinked: Boolean,
    ): Triple<LabNode, LabNode, LabNode> {
        val alice = lab.node("alice", spool = spool).apply { setDisplayName("Alice") }
        val bob = lab.node("bob", spool = spool).apply { setDisplayName("Bob") }
        val carol = lab.node("carol", spool = spool).apply { setDisplayName("Carol") }
        lab.meetOnTheRelay(alice, bob)
        lab.meetOnTheRelay(alice, carol)
        lab.linkAll(*links(alice, bob, carol, bobAndCarolLinked).toTypedArray())
        lab.awaitAcquainted(alice, bob, carol)
        listOf(alice, bob, carol).forEach { it.awaitLinksActedOn() }
        return Triple(alice, bob, carol)
    }

    /**
     * Mutes the relay and holds Carol's radio pipes, then has Alice create the group and post. Once Bob has echoed her root
     * to Carol as an init, only his DMs to Carol go; returns once Carol holds the responder's row and has held her answer,
     * every pipe to her still held and the relay still muted.
     */
    private suspend fun openBobsInitWhileTheGroupIsARequest(
        spool: FakeSpool,
        alice: LabNode,
        bob: LabNode,
        carol: LabNode,
        bobAndCarolLinked: Boolean,
    ): String {
        val heldBefore = carol.metrics.keys().introAnswersHeld
        spool.mute()
        // The pipe Bob's DMs reach Carol through: his own link to her, or Alice's relay.
        val viaToCarol = if (bobAndCarolLinked) bob.transport else alice.transport
        alice.transport.hold(carol.transport)
        if (bobAndCarolLinked) bob.transport.hold(carol.transport)
        val groupId = alice.createGroup(bob, carol)
        assertTrue(alice.sendGroup(groupId, "hello all"))
        // Bob adopts Alice's root and echoes it to Carol, sealing an init: he is the initiator.
        lab.await(1) { if (bob.holdsRowWith(carol, initiator = true)) 1 else 0 }
        val bobsDmToCarol = { w: WireEnvelope ->
            WireCodec.decodeEnvelope(w.signed)?.let { it.senderId == bob.nodeId && it.recipientId == carol.nodeId } == true
        }
        lab.await(1) { viaToCarol.held(carol.transport).count(bobsDmToCarol) }
        viaToCarol.releaseWhere(carol.transport, bobsDmToCarol)
        // Carol opened it while the group, pinned from its roster, had no known sender: her answer is held.
        lab.await(1) { if (carol.holdsRowWith(bob, initiator = false)) 1 else 0 }
        lab.await(1) { if (carol.metrics.keys().introAnswersHeld > heldBefore) 1 else 0 }
        assertTrue("bob is still unconfirmed", bob.session(carol)?.confirmed != true)
        return groupId
    }

    /** Whether this node holds a DM session with [peer] in the role [initiator] names. */
    private suspend fun LabNode.holdsRowWith(
        peer: LabNode,
        initiator: Boolean,
    ): Boolean = session(peer)?.let { it.hasSession && it.weAreInitiator == initiator } == true
}
