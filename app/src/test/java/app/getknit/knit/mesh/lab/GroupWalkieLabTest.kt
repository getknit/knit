package app.getknit.knit.mesh.lab

import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkIn
import app.getknit.knit.call.TalkWire
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.mesh.protocol.FrameId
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
 * The group walkie beside the 1:1 call layer between real stacks (ADR 2026-11.ry36): a phone in a group session is busy
 * to a 1:1 call, and leaving frees it; and the group frame over a topology `GroupTalkLabTest`'s pod does not have, a
 * member that one relay alone reaches beside a second relay of the speaker's. Phase 1's pairwise fan-out is gone; the
 * group frame's other scenarios are `GroupTalkLabTest`'s.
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

    @Test
    fun aPhoneInAGroupSessionAnswersACallBusyWithoutAlerting() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol)
            lab.awaitAcquainted(alice, bob, carol)
            trade(alice, bob, carriers = listOf(carol))
            assertEquals(GroupJoin.JOINED, alice.groupCalls.join(FrameId.new(), GROUP, listOf(carol.nodeId)))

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

    /**
     * The three-phone trial of 2026-11-27's shape: Alice speaks, Bob relays, and Carol hears only through Bob, while Dave,
     * in no group, links Alice to Bob and relays her frames too. Dave's copy reaching Bob inside Bob's jitter is an
     * overhear, and an overhear used to cancel Bob's relay, the only one that reaches Carol (3 to 8 chunks of 13 lost on
     * the phones). A call frame's relay is now only narrowed by the overhear, so Carol hears every chunk of Alice's, all
     * of them handed on by Bob. Then the other order, pinned: with Alice's link to Bob held, Dave's relay of each chunk is
     * the first copy Bob meets. It has spent its hop, so it schedules nothing, and Alice's own copy after it used to be
     * just a duplicate; Bob relays that one now, so Carol hears the second burst too. Nobody custodies a walkie frame, and
     * the group's chat still converges.
     */
    @Test
    fun aMemberOneRelayAloneReachesHearsEveryChunkWhenTheSpeakersOtherNeighbourRelaysToo() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            val members = listOf(alice, bob, carol)
            lab.linkAll(alice to bob, bob to carol)
            lab.awaitAcquainted(alice, bob, carol)
            trade(alice, bob, carriers = listOf(carol))
            trade(bob, carol, carriers = listOf(alice))
            trade(alice, carol, carriers = listOf(bob))
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "the call starts"))
            lab.assertConverged(members, atLeast = 1) { groupId }
            val session = FrameId.new()
            for (node in members) {
                assertEquals(GroupJoin.JOINED, node.groupCalls.join(session, groupId, members.filter { it !== node }.map { it.nodeId }))
            }
            keyAll(groupId, members)
            // Dave links last, once the call is keyed on the line, beside Bob and never to Carol; he verifies what he relays,
            // so he holds Alice's profile first. While he is linked only beacons and chunks move, none of them custodied.
            // He links to Alice alone until his profile reaches Carol down the line: once he is beside Bob, Bob hears it
            // twice and cancels the relay, a flooded frame's ordinary suppression, which this scenario is not about.
            val dave = lab.node("dave").apply { setDisplayName("Dave") }
            lab.linkAll(alice to dave)
            awaitProfileDownTheLine(dave, alice, carol)
            lab.linkAll(dave to bob)
            lab.await(1) { if (dave.knows(bob)) 1 else 0 }

            val heard = CopyOnWriteArrayList<TalkIn>()
            val job = launch(Dispatchers.Default) { carol.calls.talk.collect { heard += it } }
            try {
                repeat(CHUNKS) { q -> assertTrue(alice.sendGroupTalk(chunk(session, q))) }
                val chunks = alice.sentIds(FrameType.GROUP_TALK)
                lab.await(CHUNKS) { heard.count { it.speaker == alice.nodeId } }
                assertEquals((0 until CHUNKS).toList(), heard.marks(alice))
                // Every one came through Bob: Carol has no other link, and Bob handed her each.
                lab.await(1) { if (bob.sentIds(FrameType.GROUP_TALK, to = carol).containsAll(chunks)) 1 else 0 }

                // Dave's copy first: Alice's chunks wait on her link to Bob until Dave has handed Bob every one.
                alice.transport.hold(bob.transport)
                repeat(CHUNKS) { q -> assertTrue(alice.sendGroupTalk(chunk(session, CHUNKS + q))) }
                val late = alice.sentIds(FrameType.GROUP_TALK) - chunks
                lab.await(1) { if (dave.sentIds(FrameType.GROUP_TALK, to = bob).containsAll(late)) 1 else 0 }
                bob.transport.awaitInboundDrained()
                alice.transport.release(bob.transport)
                lab.await(2 * CHUNKS) { heard.count { it.speaker == alice.nodeId } }
                assertEquals((0 until 2 * CHUNKS).toList(), heard.marks(alice))
                lab.await(1) { if (bob.sentIds(FrameType.GROUP_TALK, to = carol).containsAll(late)) 1 else 0 }
            } finally {
                job.cancel()
            }
            val walkie = (members + dave).flatMapTo(HashSet()) { it.sentIds(FrameType.GROUP_TALK) + it.sentIds(FrameType.GROUP_CALL) }
            for (node in members + dave) assertTrue("${node.name} custodies a walkie frame", node.custodyIds().none { it in walkie })

            // The chat ends on the line alone. Beside Dave a chat frame is still suppressed like any flooded frame, so his copy
            // can cancel Bob's relay of it to Carol, which custody is left to heal; that is not this scenario's subject.
            lab.unlink(dave, bob)
            lab.unlink(alice, dave)
            assertTrue(alice.sendGroup(groupId, "over"))
            lab.assertConverged(members, atLeast = 2) { groupId }
        }

    // Each member beacons until every other member holds its key, as the walkie's 20 s loop would.
    private suspend fun keyAll(
        groupId: String,
        members: List<LabNode>,
    ) {
        repeat(BEACON_ROUNDS) {
            for (node in members) if (!keyedBy(node, members)) assertTrue(node.sendGroupTalkKey(groupId))
            if (lab.tryAwait(1, BEACON_WAIT_MS) { if (members.all { keyedBy(it, members) }) 1 else 0 }) return
        }
        throw AssertionError("the members never held each other's talk keys\n${lab.report(members)}")
    }

    // Whether every other member holds [speaker]'s current talk key.
    private fun keyedBy(
        speaker: LabNode,
        members: List<LabNode>,
    ): Boolean {
        val kid = speaker.groupCalls.ownKey()?.kid ?: return false
        return members.filter { it !== speaker }.all { it.groupCalls.talkKey(speaker.nodeId, kid) != null }
    }

    // The marks of [speaker]'s chunks heard, in order.
    private fun List<TalkIn>.marks(speaker: LabNode): List<Int> =
        filter { it.speaker == speaker.nodeId }.map { it.chunk.a[0].toInt() }.sorted()

    // Chunk [q] of burst 1 in [session], marked [q].
    private fun chunk(
        session: String,
        q: Int,
    ): ByteArray = TalkWire.encode(TalkWire.tagOf(session), TalkChunk(b = 1, q = q, a = byteArrayOf(q.toByte()), e = false))

    // The ids of the frames of [type] this node's transport handed [to] (or anyone), from its send log (`#n to type id …`).
    private fun LabNode.sentIds(
        type: String,
        to: LabNode? = null,
    ): Set<String> =
        transport.sent
            .map { it.split(" ") }
            .filter { it[2] == type && (to == null || to.nodeId.startsWith(it[1])) }
            .mapTo(HashSet()) { it[3] }

    private companion object {
        const val GROUP = "group-1"

        // One burst's worth: 13 on the phones. Before the fix each was lost about half the time, so all twelve getting
        // through by luck is about one run in four thousand.
        const val CHUNKS = 12
        const val BEACON_ROUNDS = 10
        const val BEACON_WAIT_MS = 3_000L
    }

    /**
     * Waits until [newcomer] knows [first] and every version of its profile it minted (at boot, then on its name), read
     * from its own custody, is held by [first] and [last]: a first poll of [first]'s custody could see one of the two and
     * pass before the other went down the line.
     */
    private suspend fun awaitProfileDownTheLine(
        newcomer: LabNode,
        first: LabNode,
        last: LabNode,
    ) = lab.await(1) {
        val versions = newcomer.custodyIds().filter { it.startsWith("profile-${newcomer.nodeId}") }
        val down = versions.isNotEmpty() && first.custodyIds().containsAll(versions) && last.custodyIds().containsAll(versions)
        if (newcomer.knows(first) && down) 1 else 0
    }
}
