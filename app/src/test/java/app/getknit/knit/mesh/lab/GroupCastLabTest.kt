package app.getknit.knit.mesh.lab

import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkWire
import app.getknit.knit.mesh.TalkRadioPaths
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.SpoolCastInfo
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
 * A group mesh call's frames cast through a spool into the group's scope (ADR 2026-12.f92p, `docs/VOICE_CALLS.md`
 * C-3.15-20) between real stacks: a member online but out of every other member's radio range gets the call's offer
 * from a cast beacon, joins, hears and is heard, while the members in range keep their radio copies; a call whose
 * members are all in range casts nothing; and a cast that reaches a relay before the speaker's radio copy still leaves
 * that relay's one hop to a member with no Internet. Every node runs with group casts on, on one relay that carries casts.
 */
@RunWith(RobolectricTestRunner::class)
class GroupCastLabTest {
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

    private suspend fun member(
        name: String,
        spool: FakeSpool?,
    ): LabNode = lab.node(name, spool = spool, groupCasts = true).apply { setDisplayName(name.replaceFirstChar { it.uppercase() }) }

    /**
     * Alice, Bob and Carol, each the others' accepted contact, in a group Alice made and spoke in, all three on [spool]
     * and in one another's radio range; the group's scope is on the relay for each.
     */
    private suspend fun trio(spool: FakeSpool): Triple<LabNode, LabNode, LabNode> {
        val alice = member("alice", spool)
        val bob = member("bob", spool)
        val carol = member("carol", spool)
        lab.linkAll(alice to bob, bob to carol, alice to carol)
        lab.awaitAcquainted(alice, bob, carol)
        trade(alice, bob, carriers = listOf(carol))
        trade(bob, carol, carriers = listOf(alice))
        trade(alice, carol, carriers = listOf(bob))
        return Triple(alice, bob, carol)
    }

    private suspend fun groupOf(vararg nodes: LabNode): String {
        val (first, rest) = nodes.first() to nodes.drop(1)
        val groupId = first.createGroup(*rest.toTypedArray())
        assertTrue(first.sendGroup(groupId, "the call starts"))
        lab.assertConverged(nodes.toList(), atLeast = 1) { groupId }
        for (node in nodes) lab.awaitGroupScope(node, groupId, *nodes.filter { it !== node }.toTypedArray())
        return groupId
    }

    private fun join(
        node: LabNode,
        session: String,
        groupId: String,
        members: List<LabNode>,
    ) = assertEquals(GroupJoin.JOINED, node.groupCalls.join(session, groupId, members.filter { it !== node }.map { it.nodeId }))

    /**
     * Each member beacons until every other member that can hear it ([hears]: a listener and a speaker) holds its key, as
     * the walkie's 20 s loop would.
     */
    private suspend fun keyAll(
        groupId: String,
        members: List<LabNode>,
        hears: (LabNode, LabNode) -> Boolean = { _, _ -> true },
    ) {
        fun keyed(speaker: LabNode) = keyedBy(speaker, members.filter { it === speaker || hears(it, speaker) })
        repeat(BEACON_ROUNDS) {
            for (node in members) if (!keyed(node)) node.sendGroupTalkKey(groupId)
            if (lab.tryAwait(1, BEACON_WAIT_MS) { if (members.all { keyed(it) }) 1 else 0 }) return
        }
        val missing =
            members.flatMap { speaker ->
                val kid = speaker.groupCalls.ownKey()?.kid
                members
                    .filter { it !== speaker && hears(it, speaker) }
                    .filter { kid == null || it.groupCalls.talkKey(speaker.nodeId, kid) == null }
                    .map { "${it.name} lacks ${speaker.name}'s (kid $kid)" }
            }
        val calls = members.joinToString("\n") { node -> "  ${node.name} calls: ${node.callLog.takeLast(CALL_LOG_TAIL)}" }
        throw AssertionError("the members never held each other's talk keys: $missing\n$calls\n${lab.report(members)}")
    }

    private fun keyedBy(
        speaker: LabNode,
        members: List<LabNode>,
    ): Boolean {
        val kid = speaker.groupCalls.ownKey()?.kid ?: return false
        return members.filter { it !== speaker }.all { it.groupCalls.talkKey(speaker.nodeId, kid) != null }
    }

    // [CHUNKS] chunks of one burst of [speaker]'s in [session], each marked with [mark] so a listener can tell bursts apart.
    private suspend fun burst(
        speaker: LabNode,
        session: String,
        b: Int,
        mark: Int,
    ) {
        repeat(CHUNKS) { q ->
            val chunk =
                TalkWire.encode(
                    TalkWire.tagOf(session),
                    TalkChunk(b = b, q = q, a = byteArrayOf(mark.toByte()), e = q == CHUNKS - 1),
                )
            assertTrue("${speaker.name} sent nothing", speaker.sendGroupTalk(chunk))
        }
    }

    // How many chunks [listener] opened from [speaker] carrying [mark].
    private fun LabNode.heardFrom(
        speaker: LabNode,
        mark: Int,
    ): Int =
        groupTalksOpened.count { (sender, chunk) ->
            sender == speaker.nodeId && TalkWire
                .decode(chunk)
                ?.second
                ?.a
                ?.firstOrNull() == mark.toByte()
        }

    /**
     * Carol walks out of Alice's and Bob's range, but all three stay online. Her radio path to them lapses with its
     * window, so Alice's beacons are cast into the group's scope: Carol gets the call's offer through the relay, joins,
     * and is heard and hears, and Alice and Bob hear each other.
     */
    @Test
    fun aMemberOnlineOutOfRangeGetsTheOfferHearsAndIsHeardThroughTheRelay() =
        runBlocking {
            val spool = FakeSpool(cast = CAST_BOUNDS)
            val (alice, bob, carol) = trio(spool)
            val groupId = groupOf(alice, bob, carol)
            lab.unlink(alice, carol)
            lab.unlink(bob, carol)
            lab.clock.advance(TalkRadioPaths.WINDOW_MS + 1)
            val session = FrameId.new()
            join(alice, session, groupId, listOf(alice, bob, carol))
            join(bob, session, groupId, listOf(alice, bob, carol))

            // Carol has no radio to anyone in the call: the offer comes as a cast.
            val offered = {
                if (carol.groupCalls.offers.value[groupId]
                        ?.sid == session
                ) {
                    1
                } else {
                    0
                }
            }
            run {
                repeat(BEACON_ROUNDS) {
                    alice.sendGroupTalkKey(groupId)
                    if (lab.tryAwait(1, BEACON_WAIT_MS) { offered() }) return@run
                }
            }
            assertEquals("the offer never came through the relay\n${lab.report(listOf(alice, bob, carol))}", 1, offered())
            join(carol, session, groupId, listOf(alice, bob, carol))
            keyAll(groupId, listOf(alice, bob, carol))

            burst(alice, session, b = 0, mark = 1)
            burst(carol, session, b = 0, mark = 2)
            burst(bob, session, b = 0, mark = 3)
            val castsBefore = spool.casts.size
            if (!lab.tryAwait(CHUNKS) { carol.heardFrom(alice, 1) }) {
                val s = alice.groupCalls.state.value
                throw AssertionError(
                    "Carol heard ${carol.heardFrom(alice, 1)} of Alice's chunks; casts ${spool.casts.size} (before the bursts " +
                        "$castsBefore); Carol opened ${carol.groupTalksOpened.size}; Alice's inCall ${s?.inCall}, keySafe " +
                        "${alice.groupCalls.castKeySafe()}, radio path to Carol ${alice.manager.talkRadioPath(carol.nodeId)}\n" +
                        lab.report(listOf(alice, bob, carol)),
                )
            }
            lab.await(CHUNKS) { carol.heardFrom(bob, 3) }
            lab.await(CHUNKS) { alice.heardFrom(carol, 2) }
            lab.await(CHUNKS) { bob.heardFrom(carol, 2) }
            lab.await(CHUNKS) { bob.heardFrom(alice, 1) }
            lab.assertConverged(listOf(alice, bob), atLeast = 1, custodyAcross = listOf(alice, bob)) { groupId }
        }

    /** Every member in every other's radio range: the call never touches the relay, beacons included. */
    @Test
    fun aCallWhoseMembersAreAllInRangeCastsNothing() =
        runBlocking {
            val spool = FakeSpool(cast = CAST_BOUNDS)
            val (alice, bob, carol) = trio(spool)
            val groupId = groupOf(alice, bob, carol)
            val session = FrameId.new()
            val members = listOf(alice, bob, carol)
            for (node in members) join(node, session, groupId, members)
            keyAll(groupId, members)
            burst(alice, session, b = 0, mark = 1)
            burst(carol, session, b = 0, mark = 2)
            lab.await(CHUNKS) { bob.heardFrom(alice, 1) }
            lab.await(CHUNKS) { bob.heardFrom(carol, 2) }
            lab.assertConverged(members, atLeast = 1) { groupId }
            // Read once the members have converged, so a wrong cast still on its way would have landed.
            assertTrue("a cast went: ${spool.casts}", spool.casts.isEmpty())
        }

    /**
     * Alice, Bob and Dave sit on a line, Alice to Dave through Bob; Carol is online and out of range. Alice casts each chunk
     * for Carol, and Bob, online too, takes every one of those casts before Alice's radio copy: her link to Bob is held
     * until he has. Dave has no Internet and hears Alice only through Bob's one relay hop, so nothing reaches him until the
     * radio copies land; then he hears every chunk, so each radio copy behind its cast was relayed.
     */
    @Test
    fun aRelayThatTookTheCastFirstStillRelaysTheRadioCopyToAMemberWithNoInternet() =
        runBlocking {
            val spool = FakeSpool(cast = CAST_BOUNDS)
            val alice = member("alice", spool)
            val bob = member("bob", spool)
            val carol = member("carol", spool)
            val dave = member("dave", null)
            lab.linkAll(alice to bob, bob to dave, alice to carol, bob to carol, dave to carol)
            lab.awaitAcquainted(alice, bob, carol, dave)
            trade(alice, bob, carriers = listOf(carol, dave))
            trade(alice, carol, carriers = listOf(bob, dave))
            trade(bob, carol, carriers = listOf(alice, dave))
            trade(alice, dave, carriers = listOf(bob, carol))
            trade(bob, dave, carriers = listOf(alice, carol))
            trade(carol, dave, carriers = listOf(alice, bob))
            val groupId = alice.createGroup(bob, carol, dave)
            assertTrue(alice.sendGroup(groupId, "the call starts"))
            val members = listOf(alice, bob, carol, dave)
            lab.assertConverged(members, atLeast = 1) { groupId }
            for (node in listOf(
                alice,
                bob,
                carol,
            )) {
                lab.awaitGroupScope(node, groupId, *listOf(alice, bob, carol).filter { it !== node }.toTypedArray())
            }
            lab.unlink(alice, carol)
            lab.unlink(bob, carol)
            lab.unlink(dave, carol)
            lab.clock.advance(TalkRadioPaths.WINDOW_MS + 1)
            val session = FrameId.new()
            for (node in members) join(node, session, groupId, members)
            // Dave has no Internet and Carol no radio: with no bridge (ADR 2026-12.f92p) the two never hear each other.
            keyAll(groupId, members) { listener, speaker -> setOf(listener, speaker) != setOf(carol, dave) }

            // Alice's radio copies wait on her link to Bob, so every one reaches him after its cast did.
            alice.transport.hold(bob.transport)
            repeat(BURSTS) { b -> burst(alice, session, b = b, mark = 1) }
            val all = BURSTS * CHUNKS
            if (!lab.tryAwait(all) { bob.heardFrom(alice, 1) } || !lab.tryAwait(all) { carol.heardFrom(alice, 1) }) {
                throw AssertionError(
                    "Bob heard ${bob.heardFrom(alice, 1)} and Carol ${carol.heardFrom(alice, 1)} of Alice's $all chunks through " +
                        "the relay; casts ${spool.casts.size}\n${lab.report(members)}",
                )
            }
            assertEquals("Dave hears Alice only through Bob's radio relay", 0, dave.heardFrom(alice, 1))
            alice.transport.release(bob.transport)
            if (!lab.tryAwait(all) { dave.heardFrom(alice, 1) }) {
                throw AssertionError("Dave heard ${dave.heardFrom(alice, 1)} of Alice's $all chunks\n${lab.report(members)}")
            }
            assertEquals(BURSTS * CHUNKS, dave.heardFrom(alice, 1))
            lab.assertConverged(listOf(alice, bob, dave), atLeast = 1, custodyAcross = listOf(alice, bob, dave)) { groupId }
        }

    private companion object {
        // Room for a burst a node sends at once, and a beacon round beside it.
        val CAST_BOUNDS = SpoolCastInfo(maxBytes = 2_048, rate = 50)
        const val CHUNKS = 4
        const val BURSTS = 3
        const val BEACON_ROUNDS = 10
        const val BEACON_WAIT_MS = 3_000L
        const val CALL_LOG_TAIL = 12
    }
}
