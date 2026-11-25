package app.getknit.knit.mesh.lab

import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkIn
import app.getknit.knit.call.TalkWire
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.mesh.protocol.FrameType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The group walkie between real stacks (the group mesh call's Phase 1): each member's burst fans out as one ordinary
 * `talk` frame per member, so a member two hops away hears it through a relay, and every member's call layer takes it
 * under the session's id naming its speaker — the author, never the relay — with no row in a thread or a custody. A
 * phone in a session is busy to a 1:1 call. The session is joined out of band, as the debug bridge joins it.
 */
@RunWith(RobolectricTestRunner::class)
class GroupWalkieLabTest {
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

    /** [a] and [b] trade a DM each: a confirmed session, and each other's accepted contact. */
    private suspend fun trade(
        a: LabNode,
        b: LabNode,
        carriers: List<LabNode>,
    ) {
        assertTrue(a.sendDm(b, "${a.name} opens"))
        lab.assertConverged(listOf(a, b), atLeast = 1, carriers = carriers) { it.dmWith(if (it === a) b else a) }
        assertTrue(b.sendDm(a, "${b.name} answers"))
        lab.assertConverged(listOf(a, b), atLeast = 2, carriers = carriers) { it.dmWith(if (it === a) b else a) }
    }

    // Every node joins the session with the others as its members.
    private fun joinAll(nodes: List<LabNode>) {
        for (node in nodes) {
            val others = nodes.filter { it !== node }.map { it.nodeId }
            assertEquals(GroupJoin.JOINED, node.groupCalls.join(SESSION, GROUP, others))
        }
    }

    // One burst of [from]'s, each chunk sent to every other member, as `WalkieTalk` fans a group's out.
    private suspend fun burst(
        from: LabNode,
        members: List<LabNode>,
    ) = (0 until CHUNKS).forEach { q ->
        val chunk = TalkWire.encode(TalkWire.tagOf(SESSION), TalkChunk(b = 0, q = q, a = byteArrayOf(q.toByte()), e = q == CHUNKS - 1))
        val took = members.filter { it !== from }.map { from.sendTalk(it, chunk) }
        assertTrue("${from.name}'s chunk $q went nowhere", took.any { it })
    }

    // The chunk numbers [heard] holds from [speaker] in the session.
    private fun List<TalkIn>.from(speaker: LabNode): Set<Int> =
        filter { it.callId == SESSION && it.speaker == speaker.nodeId }.mapTo(HashSet()) { it.chunk.q }

    // The talk frame ids this node's transport handed a peer, from its send log (`#n peer type id …`).
    private fun LabNode.talkIds(): Set<String> =
        transport.sent
            .map { it.split(" ") }
            .filter { it[2] == FrameType.TALK }
            .mapTo(HashSet()) { it[3] }

    @Test
    fun eachMembersBurstReachesEveryOtherAcrossARelayUnderItsSpeaker() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            val members = listOf(alice, bob, carol)
            // A line: Alice and Carol hear each other only through Bob.
            lab.linkAll(alice to bob, bob to carol)
            lab.awaitAcquainted(alice, bob, carol)
            trade(alice, bob, carriers = listOf(carol))
            trade(bob, carol, carriers = listOf(alice))
            trade(alice, carol, carriers = listOf(bob))
            joinAll(members)
            val heard = members.associateWith { CopyOnWriteArrayList<TalkIn>() }
            val collectors = members.map { node -> launch(Dispatchers.Default) { node.calls.talk.collect { heard.getValue(node) += it } } }
            try {
                burst(alice, members)
                lab.await(2 * CHUNKS) { heard.getValue(bob).from(alice).size + heard.getValue(carol).from(alice).size }
                burst(carol, members)
                lab.await(2 * CHUNKS) { heard.getValue(alice).from(carol).size + heard.getValue(bob).from(carol).size }
                // Bob relayed Alice's chunks to Carol, and Carol's to Alice; none of them is his.
                assertTrue(heard.getValue(carol).from(bob).isEmpty() && heard.getValue(alice).from(bob).isEmpty())
                assertTrue(heard.getValue(alice).from(alice).isEmpty() && heard.getValue(carol).from(carol).isEmpty())
                // Each session heard only the members who spoke.
                assertEquals(
                    setOf(carol.nodeId),
                    alice.groupCalls.state.value
                        ?.heard
                        ?.keys,
                )
                assertEquals(
                    setOf(alice.nodeId, carol.nodeId),
                    bob.groupCalls.state.value
                        ?.heard
                        ?.keys,
                )
            } finally {
                collectors.forEach { it.cancel() }
            }

            // Nothing reached a thread or a custody: each pair still holds the two DMs it traded.
            lab.assertConverged(listOf(alice, carol), atLeast = 2, carriers = listOf(bob)) { it.dmWith(if (it === alice) carol else alice) }
            assertEquals(2, alice.decrypted(alice.dmWith(carol)).size)
            val talk = alice.talkIds() + carol.talkIds()
            assertEquals(4 * CHUNKS, talk.size)
            for (node in members) assertTrue("${node.name} custodies a talk frame", node.custodyIds().none { it in talk })
        }

    @Test
    fun aPhoneInAGroupSessionAnswersACallBusyWithoutAlerting() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol)
            lab.awaitAcquainted(alice, bob, carol)
            trade(alice, bob, carriers = listOf(carol))
            assertEquals(GroupJoin.JOINED, alice.groupCalls.join(SESSION, GROUP, listOf(carol.nodeId)))

            assertEquals(null, bob.calls.start(alice.nodeId))
            lab.await(1) {
                if (bob.calls.state.value
                        ?.phase == CallPhase.Ended
                ) {
                    1
                } else {
                    0
                }
            }
            assertEquals(
                CallPayload.REASON_BUSY,
                bob.calls.state.value
                    ?.reason,
            )
            assertEquals(null, alice.calls.state.value)
            // Leaving frees the phone.
            assertTrue(alice.groupCalls.leave())
            assertEquals(null, alice.calls.start(bob.nodeId))
            alice.calls.hangUp()
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol)) { it.dmWith(if (it === alice) bob else alice) }
        }

    private companion object {
        const val SESSION = "group-session-1"
        const val GROUP = "group-1"
        const val CHUNKS = 4
    }
}
