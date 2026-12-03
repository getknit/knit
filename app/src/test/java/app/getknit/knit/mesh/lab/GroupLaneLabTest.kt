package app.getknit.knit.mesh.lab

import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkIn
import app.getknit.knit.call.TalkWire
import app.getknit.knit.mesh.GroupLanePort
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A group call's Wi-Fi Direct lane between real stacks (ADR 2026-12.fc65), the lane itself faked by a hub that does what
 * the host does: checks each member's frame (`MeshManager.laneCheck`), drops a duplicate, and hands it to every other lane
 * member (`MeshManager.laneDeliver`). Alice hosts and Bob is on her lane; Carol is off it, linked over Bluetooth to Bob
 * alone, so Alice and Carol hear each other only through Bob. On the lane Bob relays no call frame over the radios: Carol
 * hears Alice only while Bob bridges, and Alice hears Carol through Bob's uplink either way.
 */
@RunWith(RobolectricTestRunner::class)
class GroupLaneLabTest {
    private lateinit var lab: MeshLab
    private val hubFailures = CopyOnWriteArrayList<Throwable>()

    // A fresh scope each run: the chaos rule runs a scenario several times on one instance, and tearDown cancels it.
    private lateinit var hubScope: CoroutineScope

    @get:Rule
    val chaos = LabChaos.rule()

    @Before
    fun setUp() {
        lab = MeshLab()
        hubFailures.clear()
        hubScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> hubFailures += e })
    }

    @After
    fun tearDown() {
        hubScope.cancel()
        lab.close()
        assertTrue("the lane hub threw: $hubFailures", hubFailures.isEmpty())
    }

    /** The lane's host forwarding, faked: [host] checks a member's frame, and every other lane member gets it once. */
    private inner class Hub(
        val host: LabNode,
        val lane: List<LabNode>,
        bridges: Set<LabNode>,
    ) {
        private val seen = HashSet<String>()
        val ports = lane.associateWith { Port(it, it in bridges) }

        inner class Port(
            private val node: LabNode,
            override val bridging: Boolean,
        ) : GroupLanePort {
            override val up = true
            override val onLane: Set<String> = lane.mapTo(HashSet()) { it.nodeId }

            @Volatile var last: WireEnvelope? = null

            override fun send(wire: WireEnvelope) {
                last = wire
                hubScope.launch { forward(node, wire) }
            }

            override fun onHeardDirect(sender: String) = Unit

            val laneFrames = CopyOnWriteArrayList<String>()

            override fun onLaneFrame(sender: String) {
                laneFrames += sender
            }

            override fun onHereHeard(sender: String) = Unit
        }

        private suspend fun forward(
            from: LabNode,
            wire: WireEnvelope,
        ) {
            if (from !== host && host.manager.laneCheck(wire) == null) return
            val key = MessageDigest.getInstance("SHA-256").digest(wire.signed + wire.sig).joinToString("") { "%02x".format(it) }
            if (!synchronized(seen) { seen.add(key) }) return
            lane.filter { it !== from }.forEach { it.manager.laneDeliver(wire, host.nodeId) }
        }

        fun install() = ports.forEach { (node, port) -> node.manager.groupLane = port }
    }

    private class Pod(
        val alice: LabNode,
        val bob: LabNode,
        val carol: LabNode,
        val groupId: String,
        val session: String,
    ) {
        val members get() = listOf(alice, bob, carol)
    }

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

    // Alice, Bob and Carol on a line, each the others' contact, in a group Alice made, all in one session, every one
    // holding every other's talk key (sent over the radios, before any lane).
    private suspend fun pod(): Pod {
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
        repeat(BEACON_ROUNDS) {
            for (node in members) if (!keyedBy(node, members)) assertTrue(node.sendGroupTalkKey(groupId))
            if (lab.tryAwait(1, BEACON_WAIT_MS) { if (members.all { keyedBy(it, members) }) 1 else 0 }) {
                return Pod(alice, bob, carol, groupId, session)
            }
        }
        throw AssertionError("the members never held each other's talk keys\n${lab.report(members)}")
    }

    private fun keyedBy(
        speaker: LabNode,
        members: List<LabNode>,
    ): Boolean {
        val kid = speaker.groupCalls.ownKey()?.kid ?: return false
        return members.filter { it !== speaker }.all { it.groupCalls.talkKey(speaker.nodeId, kid) != null }
    }

    private fun chunk(
        session: String,
        b: Int,
        q: Int,
        mark: Int,
    ): ByteArray = TalkWire.encode(TalkWire.tagOf(session), TalkChunk(b = b, q = q, a = byteArrayOf(mark.toByte()), e = false))

    private fun List<TalkIn>.marks(speaker: LabNode): List<Int> = filter { it.speaker == speaker.nodeId }.map { it.chunk.a[0].toInt() }

    // What each of [nodes]' call layer plays, from now on.
    private fun collect(nodes: List<LabNode>): Map<LabNode, MutableList<TalkIn>> {
        val heard = nodes.associateWith { CopyOnWriteArrayList<TalkIn>() }
        nodes.forEach { node -> hubScope.launch { node.calls.talk.collect { heard.getValue(node) += it } } }
        return heard
    }

    /**
     * With Bob bridging, Alice's chunks reach Carol (off the lane, out of Alice's range) through Bob's bridge, and
     * Carol's reach Alice through Bob's uplink; every chunk plays once on each, and the group's chat still converges.
     */
    @Test
    fun anOffLaneMemberIsHeardAndHearsThroughABridge() =
        runBlocking {
            val pod = pod()
            val (alice, bob, carol) = pod.members
            Hub(alice, listOf(alice, bob), bridges = setOf(bob)).install()
            val heard = collect(pod.members)
            for (q in 0 until CHUNKS) assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = 10 + q)))
            for (q in 0 until CHUNKS) assertTrue(carol.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = 40 + q)))
            lab.await(CHUNKS * 2) { heard.getValue(carol).marks(alice).size + heard.getValue(alice).marks(carol).size }
            assertEquals((10 until 10 + CHUNKS).toList(), heard.getValue(carol).marks(alice).sorted())
            assertEquals((40 until 40 + CHUNKS).toList(), heard.getValue(alice).marks(carol).sorted())
            lab.await(CHUNKS * 2) { heard.getValue(bob).marks(alice).size + heard.getValue(bob).marks(carol).size }
            assertTrue(alice.sendGroup(pod.groupId, "after the lane"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * The negative control: with nobody bridging, Bob on the lane relays none of Alice's chunks over the radios, so
     * Carol hears none of them; Carol's still reach Alice through Bob's uplink.
     */
    @Test
    fun withNoBridgeTheOffLaneMemberHearsNothingFromTheLane() =
        runBlocking {
            val pod = pod()
            val (alice, bob, carol) = pod.members
            Hub(alice, listOf(alice, bob), bridges = emptySet()).install()
            val heard = collect(pod.members)
            for (q in 0 until CHUNKS) assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = 10 + q)))
            for (q in 0 until CHUNKS) assertTrue(carol.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = 40 + q)))
            lab.await(CHUNKS * 2) { heard.getValue(bob).marks(alice).size + heard.getValue(alice).marks(carol).size }
            // Bob took every one of Alice's and Carol's chunks; a relay of any would be on the air within its jitter, so the
            // send log and Carol are read again after the chat converges below, well past it.
            lab.await(CHUNKS) { heard.getValue(bob).marks(carol).size }
            assertTrue("bob relayed a call frame over the radios", bob.transport.sent.none { it.split(" ")[2] == "gtalk" })
            assertEquals(emptyList<Int>(), heard.getValue(carol).marks(alice))
            assertTrue(alice.sendGroup(pod.groupId, "after the lane"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
            assertTrue("bob relayed a call frame over the radios", bob.transport.sent.none { it.split(" ")[2] == "gtalk" })
            assertEquals(emptyList<Int>(), heard.getValue(carol).marks(alice))
        }

    /**
     * The liveness check counts only a lane frame its sender signed: a copy naming Alice with a signature that is not
     * hers, as a host forging her presence would send, counts for nobody; her own copy counts.
     */
    @Test
    fun aLaneFrameWithAForgedSenderKeepsNobodyAlive() =
        runBlocking {
            val pod = pod()
            val (alice, bob, _) = pod.members
            val hub = Hub(alice, listOf(alice, bob), bridges = emptySet()).also { it.install() }
            val bobs = hub.ports.getValue(bob)
            val heard = collect(listOf(bob))
            assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = 0, mark = 7)))
            lab.await(1) { heard.getValue(bob).marks(alice).size }
            assertTrue(alice.nodeId in bobs.laneFrames)
            // Alice's next chunk, its signature bytes flipped: the same sender id, signed by nobody.
            val genuine = hub.ports.getValue(alice).last!!
            val flipped = ByteArray(genuine.sig.size) { (genuine.sig[it].toInt() xor 1).toByte() }
            val forged = WireEnvelope(ttl = genuine.ttl, hops = genuine.hops, relay = genuine.relay, sig = flipped, signed = genuine.signed)
            bobs.laneFrames.clear()
            bob.manager.laneDeliver(forged, alice.nodeId)
            assertTrue(bobs.laneFrames.none { it == alice.nodeId })
            assertTrue(alice.sendGroup(pod.groupId, "after the lane"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    private companion object {
        const val CHUNKS = 5
        const val BEACON_ROUNDS = 10
        const val BEACON_WAIT_MS = 3_000L
    }
}
