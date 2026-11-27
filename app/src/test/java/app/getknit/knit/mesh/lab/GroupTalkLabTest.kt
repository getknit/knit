package app.getknit.knit.mesh.lab

import app.getknit.knit.call.GroupBeacon
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkIn
import app.getknit.knit.call.TalkWire
import app.getknit.knit.data.ratchet.GroupRatchetRepository
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The group walkie's own frames between real stacks (the group mesh call, ADR 2026-11.ry36): each speaker's talk key rides
 * a signed `gcall` here beacon sealed once on the group's sender-key ratchet, a leave beacon ends its join, and each chunk
 * is one signed `gtalk` frame for the whole group under that key, relayed one hop — by a relay that verified it — and
 * custodied by nobody. Members Alice, Bob and Carol sit on a line, Alice to Carol through Bob; Dave, who is in no group,
 * links Alice to Carol beside Bob; Erin hangs off Carol, two hops past every relay. The scenarios send the here beacons
 * themselves, as the walkie's 20 s loop will; a node's leave goes out from its call layer's `left` flow, as the app's.
 */
@Suppress("LargeClass") // one scenario per rule of the group frame over one shared pod; splitting would scatter it
@RunWith(RobolectricTestRunner::class)
class GroupTalkLabTest {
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

    private class Pod(
        val members: List<LabNode>,
        val outsiders: List<LabNode>,
        val groupId: String,
        val session: String,
    ) {
        val alice get() = members[0]
        val bob get() = members[1]
        val carol get() = members[2]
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

    /**
     * The three members, each the others' accepted contact, in a group Alice made and spoke in, every one joined to its
     * session [session] when [join]; with [outsiders], Dave beside Bob and Erin past Carol, each holding the profiles of
     * the members it is linked to, so it can verify what it relays.
     */
    private suspend fun pod(
        outsiders: Boolean = true,
        join: Boolean = true,
        session: String = FrameId.new(),
    ): Pod {
        val alice = lab.node("alice").apply { setDisplayName("Alice") }
        val bob = lab.node("bob").apply { setDisplayName("Bob") }
        // Carol's router keeps a small seen set, so a scenario can turn it over (`flushSeen`) with a burst of hundreds.
        val carol = lab.node("carol", LabLimits(seenMax = CAROL_SEEN)).apply { setDisplayName("Carol") }
        val members = listOf(alice, bob, carol)
        val others =
            if (outsiders) {
                listOf(lab.node("dave").apply { setDisplayName("Dave") }, lab.node("erin").apply { setDisplayName("Erin") })
            } else {
                emptyList()
            }
        lab.linkAll(alice to bob, bob to carol)
        lab.awaitAcquainted(alice, bob, carol)
        trade(alice, bob, carriers = listOf(carol))
        trade(bob, carol, carriers = listOf(alice))
        trade(alice, carol, carriers = listOf(bob))
        val groupId = alice.createGroup(bob, carol)
        assertTrue(alice.sendGroup(groupId, "the call starts"))
        lab.assertConverged(members, atLeast = 1) { groupId }
        // The outsiders link last: neither needs a key or a contact to relay, and neither is a custody party here.
        if (outsiders) {
            val (dave, erin) = others
            lab.linkAll(alice to dave, dave to carol, carol to erin)
            // A relay hands on only a one-hop frame it can verify: the outsiders hold their neighbours' profiles first.
            lab.await(1) { if (dave.knows(alice) && dave.knows(carol) && erin.knows(carol)) 1 else 0 }
        }
        if (join) {
            for (node in members) {
                assertEquals(GroupJoin.JOINED, node.groupCalls.join(session, groupId, members.filter { it !== node }.map { it.nodeId }))
            }
        }
        return Pod(members, others, groupId, session)
    }

    // Whether every other member holds [speaker]'s current talk key.
    private fun keyedBy(
        speaker: LabNode,
        members: List<LabNode>,
    ): Boolean {
        val kid = speaker.groupCalls.ownKey()?.kid ?: return false
        return members.filter { it !== speaker }.all { it.groupCalls.talkKey(speaker.nodeId, kid) != null }
    }

    /**
     * Each member beacons until every other member holds its key, as the walkie's 20 s loop would: a member's first beacon
     * seals its first group frame, so it can outrun the seed it needs, and a later copy of the same ciphertext opens.
     */
    private suspend fun keyAll(pod: Pod) = keyAll(pod.groupId, pod.members)

    private suspend fun keyAll(
        groupId: String,
        members: List<LabNode>,
    ) {
        repeat(BEACON_ROUNDS) {
            for (node in members) if (!keyedBy(node, members)) assertTrue(node.sendGroupTalkKey(groupId))
            if (lab.tryAwait(1, BEACON_WAIT_MS) { if (members.all { keyedBy(it, members) }) 1 else 0 }) return
        }
        val missing =
            members.flatMap { speaker ->
                val kid = speaker.groupCalls.ownKey()?.kid
                members
                    .filter {
                        it !== speaker && (kid == null || it.groupCalls.talkKey(speaker.nodeId, kid) == null)
                    }.map { "${it.name} lacks ${speaker.name}'s" }
            }
        val calls = members.joinToString("\n") { node -> "  ${node.name} calls: ${node.callLog.takeLast(CALL_LOG_TAIL)}" }
        throw AssertionError("the members never held each other's talk keys: $missing\n$calls\n${lab.report(members)}")
    }

    /** [speaker] beacons here until [done], as its 20 s loop would; fails when it never comes. */
    private suspend fun beaconUntil(
        speaker: LabNode,
        groupId: String,
        nodes: List<LabNode>,
        done: suspend () -> Boolean,
    ) {
        repeat(BEACON_ROUNDS) {
            speaker.sendGroupTalkKey(groupId)
            if (lab.tryAwait(1, BEACON_WAIT_MS) { if (done()) 1 else 0 }) return
        }
        throw AssertionError("${speaker.name}'s beacons never did it\n${lab.report(nodes)}")
    }

    // No node custodies a beacon or a chunk any of them sent.
    private suspend fun assertNoWalkieCustody(nodes: List<LabNode>) {
        val walkie = nodes.flatMapTo(HashSet()) { it.sentIds(FrameType.GROUP_TALK) + it.sentIds(FrameType.GROUP_CALL) }
        assertTrue(walkie.isNotEmpty())
        for (node in nodes) assertTrue("${node.name} custodies a walkie frame", node.custodyIds().none { it in walkie })
    }

    private fun chunk(
        session: String,
        b: Int,
        q: Int,
        mark: Int,
    ): ByteArray = TalkWire.encode(TalkWire.tagOf(session), TalkChunk(b = b, q = q, a = byteArrayOf(mark.toByte()), e = false))

    // The ids of the frames of [type] this node's transport handed [to] (or anyone), from its send log (`#n to type id …`).
    private fun LabNode.sentIds(
        type: String,
        to: LabNode? = null,
    ): Set<String> =
        transport.sent
            .map { it.split(" ") }
            .filter { it[2] == type && (to == null || to.nodeId.startsWith(it[1])) }
            .mapTo(HashSet()) { it[3] }

    // The id of the last frame of [type] this node sent anyone.
    private fun LabNode.lastSent(type: String): String =
        transport.sent
            .map { it.split(" ") }
            .last { it[2] == type }[3]

    // The chunks [speaker]'s chunks this node's call layer played, by their mark byte.
    private fun List<TalkIn>.marks(speaker: LabNode): List<Int> = filter { it.speaker == speaker.nodeId }.map { it.chunk.a[0].toInt() }

    // What each of [nodes]' call layer plays, collected from now on; cancel the jobs when done.
    private fun CoroutineScope.collect(nodes: List<LabNode>): Pair<Map<LabNode, MutableList<TalkIn>>, List<Job>> {
        val heard = nodes.associateWith { CopyOnWriteArrayList<TalkIn>() }
        val jobs = nodes.map { node -> launch(Dispatchers.Default) { node.calls.talk.collect { heard.getValue(node) += it } } }
        return heard to jobs
    }

    /**
     * A chunk crosses one relay to the member past it, under its speaker's name, once the speaker's beacon has keyed it:
     * one sent ahead of the beacon is dropped (no key yet) and the chunks after it play. Dave, in no group, forwards every
     * frame and opens none; Carol, one relay past Alice, hands nothing on to Erin. No node custodies either type, and the
     * group's chat still converges.
     */
    @Test
    fun aChunkCrossesOneRelayUnderItsSpeakerOnceItsBeaconKeyedIt() =
        runBlocking {
            val pod = pod()
            val (alice, bob, carol) = pod.members
            val (dave, erin) = pod.outsiders
            // The group chat's own seed race may have dropped a frame ahead of its seed while the pod formed (healed by
            // custody); from here on only beacons and chunks move.
            val ratchetDrops = DropReason.entries.filter { it.name.startsWith("GROUP_RATCHET_") }
            val dropsBefore = pod.members.associateWith { node -> ratchetDrops.associateWith { node.drops(it) } }
            val (heard, jobs) = collect(pod.members)
            try {
                // Ahead of any beacon: both relays hand it to Carol, and nobody can open it.
                assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 0, q = 0, mark = EARLY)))
                val early = alice.lastSent(FrameType.GROUP_TALK)
                lab.await(2) { listOf(bob, dave).count { early in it.sentIds(FrameType.GROUP_TALK, to = carol) } }
                carol.transport.awaitInboundDrained()
                bob.transport.awaitInboundDrained()
                assertTrue(pod.members.all { node -> node.groupTalksOpened.isEmpty() })

                keyAll(pod)
                repeat(CHUNKS) { q -> assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = q))) }
                lab.await(2 * CHUNKS) { heard.getValue(bob).marks(alice).size + heard.getValue(carol).marks(alice).size }
                repeat(CHUNKS) { q -> assertTrue(carol.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = q))) }
                lab.await(2 * CHUNKS) { heard.getValue(alice).marks(carol).size + heard.getValue(bob).marks(carol).size }

                // Each heard every chunk of the other's once, the early one never, and nothing under a relay's name.
                assertEquals((0 until CHUNKS).toList(), heard.getValue(carol).marks(alice).sorted())
                assertEquals((0 until CHUNKS).toList(), heard.getValue(alice).marks(carol).sorted())
                assertFalse(pod.members.any { node -> heard.getValue(node).any { it.chunk.a[0].toInt() == EARLY } })
                assertTrue(heard.getValue(carol).marks(bob).isEmpty() && heard.getValue(alice).marks(bob).isEmpty())
                assertTrue(heard.getValue(carol).all { it.callId == pod.session })
            } finally {
                jobs.forEach { it.cancel() }
            }

            // Dave forwarded Alice's chunks to Carol and opened none; he holds no group, no key, and the call layer never
            // saw a frame of his.
            val aliceChunks = alice.sentIds(FrameType.GROUP_TALK)
            lab.await(1) { if (dave.sentIds(FrameType.GROUP_TALK, to = carol).containsAll(aliceChunks)) 1 else 0 }
            assertTrue(dave.groupTalksOpened.isEmpty() && erin.groupTalksOpened.isEmpty())
            assertNull(dave.groupShape(pod.groupId))
            // One hop: Carol, a relay past Alice, hands Erin none of Alice's chunks or beacons, which reached her already
            // relayed once. (Her own she sends Erin, and Bob's, which reach her from Bob himself, she relays once.) What
            // Alice sent Bob is Alice's own: she relays nothing back to the neighbour that handed it to her.
            val alices = alice.sentIds(FrameType.GROUP_CALL, to = bob) + aliceChunks
            assertTrue(alices.isNotEmpty())
            assertTrue(carol.sentIds(FrameType.GROUP_TALK, to = erin).none { it in alices })
            assertTrue(carol.sentIds(FrameType.GROUP_CALL, to = erin).none { it in alices })
            assertTrue("Carol's own chunks reach Erin", carol.sentIds(FrameType.GROUP_TALK, to = erin).isNotEmpty())
            // Nobody custodies a beacon or a chunk.
            val walkie =
                (pod.members + pod.outsiders).flatMapTo(HashSet()) { it.sentIds(FrameType.GROUP_TALK) + it.sentIds(FrameType.GROUP_CALL) }
            assertTrue(walkie.isNotEmpty())
            for (node in pod.members + pod.outsiders) {
                assertTrue(
                    "${node.name} custodies a walkie frame",
                    node.custodyIds().none {
                        it in
                            walkie
                    },
                )
            }
            // No beacon or chunk ever bought a group-ratchet drop (the key request's heuristic reads only those) or a key request.
            for (node in pod.members) {
                for (reason in ratchetDrops) {
                    assertEquals(
                        "${node.name}: $reason",
                        dropsBefore.getValue(node).getValue(reason),
                        node.drops(reason),
                    )
                }
            }

            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * Two hostile radios. A relay that rewrites a chunk's ttl to 8 does not carry it past one hop: Carol plays it and
     * relays it nowhere. A recorded chunk re-aired a little over a minute later, with Carol's seen set flushed (a fork's
     * radio beside her), is too old to open: counted as stale, and nothing plays twice.
     */
    @Test
    fun aRewrittenTtlGoesOneHopAndAReplayPastTheSeenWindowPlaysNothing() =
        runBlocking {
            val pod = pod()
            val alice = pod.alice
            val carol = pod.carol
            val dave = pod.outsiders[0]
            val bob = pod.bob
            keyAll(pod)
            val (heard, jobs) = collect(listOf(carol))
            try {
                // Alice's chunk held on both of her links, so the forged copy is the first Carol meets.
                alice.transport.hold(bob.transport)
                alice.transport.hold(dave.transport)
                assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = 0, mark = 1)))

                // Other traffic parks on the link too (custody, profiles): the chunk is the one `gtalk` among it.
                fun heldChunks() =
                    alice.transport.held(dave.transport).filter {
                        WireCodec.decodeEnvelope(it.signed)?.type ==
                            FrameType.GROUP_TALK
                    }
                lab.await(1) { heldChunks().size }
                val recorded = heldChunks().single()
                dave.flood(WireEnvelope(ttl = 8, hops = 1, relay = true, sig = recorded.sig, signed = recorded.signed))
                lab.await(1) { heard.getValue(carol).marks(alice).size }
                carol.transport.awaitInboundDrained()
                alice.transport.release(bob.transport)
                alice.transport.release(dave.transport)
                val id = checkNotNull(WireCodec.decodeEnvelope(recorded.signed)).id
                // Nothing to wait for: a relay would fire inside the router's 0–150 ms jitter, so the window is that and
                // a chaos stall several times over.
                assertFalse(
                    "Carol relayed a one-hop chunk past one hop",
                    lab.tryAwait(1, RELAY_WINDOW_MS) { if (id in carol.sentIds(FrameType.GROUP_TALK)) 1 else 0 },
                )

                // Past the freshness minute, with Carol's seen set flushed so her router does not stop it first, the same
                // bytes again from Erin (whose link never carried them, so its crossing memo lets them by): too old to
                // open, counted, never handed on.
                lab.clock.advance(GroupCallManager.FRESH_MS + STALE_MARGIN_MS)
                val erin = pod.outsiders[1]
                flushSeen(pod, listOf(recorded))
                val opened = carol.groupTalksOpened.size
                val stale = carol.drops(DropReason.GROUP_WALKIE_STALE)
                erin.flood(recorded)
                lab.await(1) { (carol.drops(DropReason.GROUP_WALKIE_STALE) - stale).toInt() }
                assertEquals(opened, carol.groupTalksOpened.size)
                // A chunk after it, through the same call layer's one queue: once it plays, anything the replay had
                // queued ahead of it has been collected too.
                assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 2, q = 0, mark = 2)))
                lab.await(2) { heard.getValue(carol).marks(alice).size }
                assertEquals("a replayed chunk played", listOf(1, 2), heard.getValue(carol).marks(alice))
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * A long call on the virtual clock: hours of Alice's 20 s beacons are one seal, so her group chain does not move, no
     * member adopts a new seed and none of the copies fails to open; her group message at the end still delivers.
     */
    @Test
    fun hoursOfBeaconsSealOnceAndTheGroupStillTalks() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            keyAll(pod)
            val adopted = listOf(bob, carol).associateWith { it.metrics.groups().groupSeedsAdopted }
            val unopened = listOf(bob, carol).associateWith { it.drops(DropReason.GROUP_CALL_UNOPENED) }
            repeat(LONG_CALL_BEACONS) {
                lab.clock.advance(BEACON_PERIOD_MS)
                assertTrue(alice.sendGroupTalkKey(pod.groupId))
            }
            bob.transport.awaitInboundDrained()
            carol.transport.awaitInboundDrained()
            for (node in listOf(bob, carol)) {
                assertEquals("${node.name} adopted a seed during the call", adopted.getValue(node), node.metrics.groups().groupSeedsAdopted)
                assertEquals("${node.name} failed to open a beacon", unopened.getValue(node), node.drops(DropReason.GROUP_CALL_UNOPENED))
            }
            assertTrue(keyedBy(alice, pod.members))

            assertTrue(alice.sendGroup(pod.groupId, "still here"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
            for (node in listOf(bob, carol)) {
                assertEquals("${node.name} adopted a seed for the message", adopted.getValue(node), node.metrics.groups().groupSeedsAdopted)
            }
        }

    /**
     * A member who leaves and joins again while the speaker stays on one key takes that key from the speaker's next
     * beacon — the same ciphertext it opened before it left — and hears the speaker again. A beacon the receiver had
     * committed would read as a duplicate for the rest of the speaker's join, so it is decided on the peek and never
     * committed (`InboundPipeline.handleGroupCall`).
     */
    @Test
    fun aMemberWhoRejoinsTakesTheSpeakersKeyFromItsNextBeacon() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            keyAll(pod)
            val kid = checkNotNull(alice.groupCalls.ownKey()).kid
            val carolsOld = checkNotNull(carol.groupCalls.ownKey()).kid
            // Carol joins again at once, so the app's scope may send her LEAVE after her new HERE: it names her old key,
            // and every member retires that one alone (`GroupCallManager.onBeacon`), so keyAll still sees her new one.
            assertTrue(carol.groupCalls.leave())
            assertNull(carol.groupCalls.talkKey(alice.nodeId, kid))
            assertEquals(GroupJoin.JOINED, carol.groupCalls.join(pod.session, pod.groupId, listOf(alice.nodeId, bob.nodeId)))
            keyAll(pod)
            assertEquals("Alice kept her key", kid, alice.groupCalls.ownKey()?.kid)
            // The same, pinned whichever way the race above went: her first join's LEAVE again, the cached seal in a new
            // envelope stamped after her new HERE. Alice and Bob retire the old key alone and keep the new one.
            val others = listOf(alice, bob)

            fun lateLeaves(node: LabNode) =
                node.groupBeaconsHeard.count { it.sender == carol.nodeId && it.phase == GroupBeacon.LEAVE && it.kid == carolsOld }
            // Her first join's own LEAVE says the same: it is let land first, so the count below rises for the re-send alone.
            lab.await(1) { carol.groupCallsLeft.count { it.kid == carolsOld } }
            if (carol.groupLeavesSent.any { it.kid == carolsOld }) lab.await(others.size) { others.count { lateLeaves(it) >= 1 } }
            val leavesBefore = others.associateWith(::lateLeaves)
            assertTrue(carol.manager.sendGroupCallLeave(pod.groupId, pod.session, carolsOld))
            lab.await(others.size) { others.count { lateLeaves(it) > leavesBefore.getValue(it) } }
            assertTrue("a LEAVE of Carol's earlier join took her new key", keyedBy(carol, pod.members))

            val (heard, jobs) = collect(listOf(carol))
            try {
                assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = 0, mark = 1)))
                lab.await(1) { heard.getValue(carol).marks(alice).size }
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * Records what [speaker] sends [carrier] while [send] runs — the frames of [types] it authored, [count] of them — by
     * holding that link meanwhile, then lets the link go on: what a fork beside the speaker would have recorded.
     */
    private suspend fun recordFrom(
        speaker: LabNode,
        carrier: LabNode,
        types: Set<String>,
        count: Int,
        send: suspend () -> Unit,
    ): List<WireEnvelope> {
        speaker.transport.hold(carrier.transport)
        send()

        fun held() =
            speaker.transport.held(carrier.transport).filter { wire ->
                WireCodec.decodeEnvelope(wire.signed)?.let { it.type in types && it.senderId == speaker.nodeId } == true
            }
        lab.await(count) { held().size }
        val recorded = held()
        speaker.transport.release(carrier.transport)
        return recorded
    }

    // [node] leaves the session — its leave beacon sent first, as the app's scope sends it — and joins it again: a new
    // talk key, and every member's key it held forgotten.
    private suspend fun rejoin(
        node: LabNode,
        pod: Pod,
    ) {
        leaveCall(node)
        assertEquals(GroupJoin.JOINED, node.groupCalls.join(pod.session, pod.groupId, pod.members.filter { it !== node }.map { it.nodeId }))
    }

    // [node] leaves its session, and its leave beacon has been sent (or refused) before this returns.
    private suspend fun leaveCall(node: LabNode) {
        val before = node.groupCallsLeft.size
        assertTrue(node.groupCalls.leave())
        lab.await(before + 1) { node.groupCallsLeft.size }
    }

    // Alice's first beacon and two chunks of her first join, as Dave's radio recorded them.
    private suspend fun recordFirstJoin(pod: Pod): List<WireEnvelope> =
        recordFrom(pod.alice, pod.outsiders[0], setOf(FrameType.GROUP_CALL, FrameType.GROUP_TALK), count = 3) {
            assertTrue(pod.alice.sendGroupTalkKey(pod.groupId))
            repeat(2) { q -> assertTrue(pod.alice.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = OLD + q))) }
        }

    // Past the freshness minute, with Carol's seen set flushed, Erin re-airs [recorded] (Dave's recording; Erin's link never
    // carried it, so its crossing memo lets it by), then Alice speaks live: once her live chunk plays, every replayed frame
    // ahead of it in Carol's one queue has been handled. Returns the stale drops the replay cost Carol, the freshness
    // window's own oracle.
    private suspend fun replayThenSpeak(
        pod: Pod,
        recorded: List<WireEnvelope>,
        heard: Map<LabNode, MutableList<TalkIn>>,
    ): Long {
        val carol = pod.carol
        val erin = pod.outsiders[1]
        lab.clock.advance(GroupCallManager.FRESH_MS + STALE_MARGIN_MS)
        flushSeen(pod, recorded)
        val stale = carol.drops(DropReason.GROUP_WALKIE_STALE)
        val before = heard.getValue(carol).marks(pod.alice).size
        recorded.forEach { erin.flood(it) }
        carol.transport.awaitInboundDrained()
        assertTrue(pod.alice.sendGroupTalk(chunk(pod.session, b = LIVE_BURST, q = 0, mark = LIVE)))
        lab.await(before + 1) { heard.getValue(carol).marks(pod.alice).size }
        return carol.drops(DropReason.GROUP_WALKIE_STALE) - stale
    }

    /**
     * The security pass's replay, speaker side: Alice joins, leaves and joins twice more while Carol stays. Alice's first
     * beacon and its chunks are re-aired past the freshness minute: too old to open, so the first key never comes back
     * with an empty floor, nothing more plays, and Alice's live chunks still do. The stale count is the window's oracle;
     * the playback holds by the call layer's retirement of the first kid as well.
     */
    @Test
    fun aSpeakersOldBeaconReAiredAfterTwoRejoinsPlaysNothingAndTheLiveKeyStillDoes() =
        runBlocking {
            val pod = pod()
            val (alice, _, carol) = pod.members
            keyAll(pod)
            val (heard, jobs) = collect(listOf(carol))
            try {
                val recorded = recordFirstJoin(pod)
                lab.await(2) { heard.getValue(carol).marks(alice).size }
                repeat(2) {
                    lab.clock.advance(GroupCallManager.KEY_OVERLAP_MS + 1_000L)
                    rejoin(alice, pod)
                    keyAll(pod)
                }
                assertTrue(replayThenSpeak(pod, recorded, heard) >= 1)
                // The two old chunks in whichever order their relays brought them, then only the live one.
                val marks = heard.getValue(carol).marks(alice)
                assertEquals(listOf(OLD, OLD + 1, LIVE), marks.take(2).sorted() + marks.drop(2))
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * The same replay, listener side: Carol leaves and joins again, then Alice's first beacon and chunks are re-aired past
     * the freshness minute. The rejoin comes seconds after the recording, well inside `KEEP_AFTER_LEAVE_MS` (two minutes),
     * so Carol's new session got back the floor her old one held for Alice's key; and the replay comes a little over a
     * minute later, so the window refuses it before her pipeline opens it. Nothing but Alice's live chunk plays under
     * either defence alone: the stale count is what shows the window did it.
     */
    @Test
    fun aListenerWhoRejoinedHearsNothingOfAReAiredOldBeacon() =
        runBlocking {
            val pod = pod()
            val (alice, _, carol) = pod.members
            keyAll(pod)
            val (heard, jobs) = collect(listOf(carol))
            try {
                val recorded = recordFirstJoin(pod)
                lab.await(2) { heard.getValue(carol).marks(alice).size }
                rejoin(carol, pod)
                keyAll(pod)
                assertTrue(replayThenSpeak(pod, recorded, heard) >= 1)
                // The two old chunks in whichever order their relays brought them, then only the live one.
                val marks = heard.getValue(carol).marks(alice)
                assertEquals(listOf(OLD, OLD + 1, LIVE), marks.take(2).sorted() + marks.drop(2))
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * Two of Alice's old beacons, from two earlier joins, re-aired in turn past the freshness minute while she speaks on a
     * third key: neither can evict the live key, so she is never silenced, and each stale beacon is counted (the window's
     * oracle; an older stamp could not evict the live key in the call layer either).
     */
    @Test
    fun twoStaleBeaconsAlternatedNeverSilenceTheSpeaker() =
        runBlocking {
            val pod = pod()
            val (alice, _, carol) = pod.members
            val dave = pod.outsiders[0]
            keyAll(pod)
            val beacons = mutableListOf<WireEnvelope>()
            repeat(2) {
                beacons +=
                    recordFrom(alice, dave, setOf(FrameType.GROUP_CALL), count = 1) { assertTrue(alice.sendGroupTalkKey(pod.groupId)) }
                lab.clock.advance(GroupCallManager.KEY_OVERLAP_MS + 1_000L)
                rejoin(alice, pod)
                keyAll(pod)
            }
            val (heard, jobs) = collect(listOf(carol))
            try {
                val stale = replayThenSpeak(pod, beacons + beacons, heard)
                // Each re-aired beacon counted (a repeat inside the seen window is the router's duplicate); an honest beacon
                // still in a relay's jitter when the calendar jumped counts too, so at least the two.
                assertTrue("the stale beacons were not counted ($stale)", stale >= 2L)
                assertEquals(listOf(LIVE), heard.getValue(carol).marks(alice))
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * Fills Carol's router seen set past its ids ([CAROL_SEEN]) with junk from Erin alone — unsigned `blobcancel` frames
     * marked for relay, which the pipeline drops at its first check (`POINT_TO_POINT_FLOODED`: no database read, no key
     * request) and the router never relays — so the ids of [recorded] are new to her again: what a busy mesh does to a
     * phone's dedup window inside its ten minutes (#233). First it waits for both relays beside Alice, Bob and Dave, to
     * have handed Carol every one of [recorded] and for her to have handled them, or an honest copy landing after the
     * flush would put the id back.
     */
    private suspend fun flushSeen(
        pod: Pod,
        recorded: List<WireEnvelope>,
    ) {
        val carol = pod.carol
        val erin = pod.outsiders[1]
        val ids = recorded.mapNotNull { WireCodec.decodeEnvelope(it.signed)?.id }.toSet()
        val relays = listOf(pod.bob, pod.outsiders[0])
        lab.await(relays.size) { relays.count { relay -> relay.handedTo(carol).containsAll(ids) } }
        carol.transport.awaitInboundDrained()
        val junk =
            List(SEEN_FLUSH) {
                val env = RelayEnvelope(type = FrameType.BLOB_CANCEL, id = FrameId.new(), senderId = erin.nodeId, payload = ByteArray(0))
                WireEnvelope(relay = true, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))
            }
        // One burst, not a send per frame: a send draws a chaos lag on each side of every frame.
        erin.transport.sendBurst(carol.transport, junk)
        carol.transport.awaitInboundDrained()
    }

    // The ids of every frame this node's transport handed [to], whatever their type.
    private fun LabNode.handedTo(to: LabNode): Set<String> =
        transport.sent
            .map { it.split(" ") }
            .filter { to.nodeId.startsWith(it[1]) }
            .mapTo(HashSet()) { it[3] }

    /**
     * The security follow-up's listener case, all inside the freshness minute (no clock jump; the flush is one burst, so
     * the replay comes seconds after the recording): Carol leaves and joins again inside `KEEP_AFTER_LEAVE_MS` while Alice keeps one
     * key, Alice beacons that same key again, and Erin re-airs the chunks Dave recorded once Carol's seen set has been
     * flushed. Carol's pipeline opens them again (they are fresh and the key is held), but her call layer kept the key's
     * floor across the leave and refuses them: nothing plays twice, and Alice's live chunk still plays.
     */
    @Test
    fun aListenerWhoRejoinsInsideTheSeenWindowHearsNoReplay() =
        runBlocking {
            val pod = pod()
            val (alice, _, carol) = pod.members
            val dave = pod.outsiders[0]
            keyAll(pod)
            val kid = checkNotNull(alice.groupCalls.ownKey()).kid
            val (heard, jobs) = collect(listOf(carol))
            // The lab's calendar is the wall's: a slow runner stretching the flush below must not carry the honest
            // recording past `FRESH_MS`, which this scenario needs it inside.
            lab.clock.pace(PACED_MS)
            try {
                val recorded =
                    recordFrom(alice, dave, setOf(FrameType.GROUP_TALK), count = 2) {
                        repeat(2) { q -> assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = OLD + q))) }
                    }
                lab.await(2) { heard.getValue(carol).marks(alice).size }
                rejoin(carol, pod)
                keyAll(pod)
                assertEquals("Alice kept her key", kid, alice.groupCalls.ownKey()?.kid)

                // Erin re-airs Dave's recording: her link never carried Alice's chunks, so its crossing memo, which would
                // skip a frame a pipe already carried, lets them through as the radio of a fork beside Carol would.
                val erin = pod.outsiders[1]
                flushSeen(pod, recorded)
                val opened = carol.groupTalksOpened.size
                recorded.forEach { erin.flood(it) }
                // The pipeline opens both again: the seen set no longer stops them, so the call layer is what refuses.
                lab.await(opened + 2) { carol.groupTalksOpened.size }
                assertTrue(alice.sendGroupTalk(chunk(pod.session, b = LIVE_BURST, q = 0, mark = LIVE)))
                lab.await(3) { heard.getValue(carol).marks(alice).size }
                val marks = heard.getValue(carol).marks(alice)
                assertEquals("a replayed chunk played", listOf(OLD, OLD + 1, LIVE), marks.take(2).sorted() + marks.drop(2))
            } finally {
                lab.clock.endPace()
                jobs.forEach { it.cancel() }
            }
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    // --- Phase 2 (ADR 2026-11.ry36): offers, leaves, verify before relay, the departure rekey, glare ---

    /**
     * (a, b, c) Alice starts a call and beacons it. Bob and Carol, joined to nothing, each get an offer naming Alice's
     * session, and nothing rings: no call, no session. Bob enters from the offer and hears Alice's next chunk at once — the
     * key came with the here he saw while not joined, no new beacon needed — and so does Carol, on the line's far end,
     * through Bob.
     */
    @Test
    fun aStartedCallIsOfferedWithoutRingingAndAMemberWhoEntersHearsTheNextBurstAtOnce() =
        runBlocking {
            val pod = pod(outsiders = false, join = false)
            val (alice, bob, carol) = pod.members
            val (joined, sid) = alice.groupCalls.start(pod.groupId, listOf(bob.nodeId, carol.nodeId))
            assertEquals(GroupJoin.JOINED, joined)
            val session = checkNotNull(sid)
            beaconUntil(alice, pod.groupId, pod.members) {
                listOf(bob, carol).all {
                    it.groupCalls.offers.value[pod.groupId]
                        ?.sid == session
                }
            }
            for (node in listOf(bob, carol)) {
                assertEquals(
                    setOf(alice.nodeId),
                    node.groupCalls.offers.value
                        .getValue(pod.groupId)
                        .members,
                )
                assertNull("${node.name} rang", node.calls.state.value)
                assertNull("${node.name} joined on its own", node.groupCalls.state.value)
            }

            val (heard, jobs) = collect(listOf(bob, carol))
            try {
                for (node in listOf(bob, carol)) {
                    val others = pod.members.filter { it !== node }.map { it.nodeId }
                    assertEquals(GroupJoin.JOINED to session, node.groupCalls.enter(pod.groupId, others))
                    assertTrue(
                        "${node.name} took no key from the offer's here",
                        node.groupCalls.talkKey(alice.nodeId, alice.groupCalls.ownKey()!!.kid) != null,
                    )
                }
                assertTrue(alice.sendGroupTalk(chunk(session, b = 1, q = 0, mark = 1)))
                lab.await(2) { heard.getValue(bob).marks(alice).size + heard.getValue(carol).marks(alice).size }
                // Carol heard it through Bob, the line's only way.
                assertTrue(alice.lastSent(FrameType.GROUP_TALK) in bob.sentIds(FrameType.GROUP_TALK, to = carol))
                assertTrue(
                    listOf(bob, carol).none {
                        it.groupCalls.offers.value
                            .containsKey(pod.groupId)
                    },
                )
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * (d) Verify before relay. Carol hears Alice through Dave alone, who is in no group, and a fork beside Dave floods
     * hundreds of junk chunks a Sybil signed — an identity nobody pinned. Dave relays none of them (each refused relay
     * counted) and keeps relaying Alice's, which he can verify, so the junk never spends the walkie tokens Carol holds for
     * Dave's link and she hears every chunk of Alice's.
     */
    @Test
    fun aRelayHandsOnNoUnverifiedChunkSoASybilFloodCannotSilenceTheSpeaker() =
        runBlocking {
            val pod = pod()
            val (alice, bob, carol) = pod.members
            val dave = pod.outsiders[0]
            keyAll(pod)
            lab.unlink(bob, carol)
            val mallory = lab.node("mallory")
            lab.link(mallory, dave)
            lab.await(1) { if (dave.knows(mallory)) 1 else 0 }
            val sybil = LabSybil(seed = 7, name = "sybil")
            val (heard, jobs) = collect(listOf(carol))
            try {
                val junk = List(JUNK) { sybil.groupTalk(lab.clock.now()) }
                val junkIds = junk.mapTo(HashSet()) { checkNotNull(WireCodec.decodeEnvelope(it.signed)).id }
                mallory.transport.sendBurst(dave.transport, junk)
                dave.transport.awaitInboundDrained()
                repeat(CHUNKS) { q -> assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = q, mark = q))) }
                lab.await(CHUNKS) { heard.getValue(carol).marks(alice).size }
                assertEquals((0 until CHUNKS).toList(), heard.getValue(carol).marks(alice).sorted())
                assertTrue("Dave relayed a Sybil's chunk", dave.sentIds(FrameType.GROUP_TALK).none { it in junkIds })
                assertTrue("Dave counted no refused relay", dave.drops(DropReason.ONE_HOP_UNVERIFIED) > 0)
                assertEquals("Carol refused none of Alice's chunks at the meter", 0L, carol.drops(DropReason.INGRESS_REFUSED))
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertTrue(dave.groupTalksOpened.isEmpty())
            assertNoWalkieCustody(pod.members + pod.outsiders)
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * (e) A member leaves the group and keeps listening: Carol floods her signed leave but keeps her row, her session and
     * Alice's old key. Alice's departure rekey lands while a seal of hers is in flight (a here for a fresh key, sealed as
     * Bob's relay hands her Carol's leave). Then Alice's roster changes, her call layer mints a new key and beacons it:
     * Bob takes it, Carol cannot open it, and none of what Alice says under it opens at Carol. Alice's seed outbox never
     * holds an epoch past the departure for Carol, and Carol holds no receive chain of it. Which of the seal and the
     * departure takes the seal's lock first is left to the scheduler: both orders converge here, and
     * `MeshManagerTest.aMintAfterADepartureCommittedBetweenTheFindAndTheSealSkipsTheLeaver` pins the one in between.
     */
    @Test
    fun aMemberWhoLeftTheGroupOpensNothingSpokenAfterTheRekeyEvenWithASealInFlight() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            keyAll(pod)
            val aliceStore = GroupRatchetRepository(alice.db.groupRatchetDao())
            // Carol's leave is held on Bob's link to Alice, then let go while Alice seals.
            bob.transport.hold(alice.transport)
            carol.manager.sendGroupLeave(pod.groupId)
            lab.await(1) {
                bob.transport
                    .held(alice.transport)
                    .count { WireCodec.decodeEnvelope(it.signed)?.type == FrameType.GROUP_LEAVE }
            }
            val inFlight =
                launch(Dispatchers.Default) { alice.manager.sendGroupTalkKey(pod.groupId, pod.session, GroupCallManager.freshKey()) }
            bob.transport.release(alice.transport)
            inFlight.join()
            lab.await(1) { if (carol.nodeId in alice.groupShape(pod.groupId)?.departed.orEmpty()) 1 else 0 }
            lab.await(1) { if (carol.nodeId in bob.groupShape(pod.groupId)?.departed.orEmpty()) 1 else 0 }

            val remaining = listOf(alice, bob)
            val oldKid = checkNotNull(alice.groupCalls.ownKey()).kid
            alice.refreshGroupCallMembers(pod.groupId)
            bob.refreshGroupCallMembers(pod.groupId)
            val newKid = checkNotNull(alice.groupCalls.ownKey()).kid
            assertTrue("the roster change minted no key", newKid != oldKid)
            val unopened = carol.drops(DropReason.GROUP_CALL_UNOPENED)
            keyAll(pod.groupId, remaining)
            // Carol hears Alice's new here, through Bob's relay, and cannot open it. Bob's own here reaching her says
            // nothing of Alice's, so the relay of Alice's is what is awaited.
            val here = alice.lastSent(FrameType.GROUP_CALL)
            lab.await(1) { if (here in bob.sentIds(FrameType.GROUP_CALL, to = carol)) 1 else 0 }
            carol.transport.awaitInboundDrained()
            assertTrue(carol.drops(DropReason.GROUP_CALL_UNOPENED) > unopened)
            assertNull(carol.groupCalls.talkKey(alice.nodeId, newKid))

            val opened = carol.groupTalksOpened.count { it.first == alice.nodeId }
            val (heard, jobs) = collect(listOf(bob))
            try {
                val before = alice.sentIds(FrameType.GROUP_TALK)
                repeat(CHUNKS) { q -> assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 2, q = q, mark = q))) }
                lab.await(CHUNKS) { heard.getValue(bob).marks(alice).size }
                // Bob relays each chunk up to 150 ms after he plays it: Carol's inbound is read once every one has gone to her.
                val spoken = alice.sentIds(FrameType.GROUP_TALK) - before
                lab.await(spoken.size) { (spoken intersect bob.sentIds(FrameType.GROUP_TALK, to = carol)).size }
                carol.transport.awaitInboundDrained()
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertEquals("Carol opened a chunk spoken after the rekey", opened, carol.groupTalksOpened.count { it.first == alice.nodeId })
            val epoch = checkNotNull(aliceStore.sendChain(pod.groupId)).epoch
            val toCarol = aliceStore.keySend(pod.groupId, carol.nodeId)
            assertTrue("a seed of epoch $epoch went to Carol", toCarol == null || toCarol.sentEpoch < epoch)
            assertEquals(epoch, aliceStore.keySend(pod.groupId, bob.nodeId)?.sentEpoch)
            assertTrue(GroupRatchetRepository(carol.db.groupRatchetDao()).recvChains(pod.groupId, alice.nodeId, epoch).isEmpty())
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "without carol"))
            lab.assertConverged(remaining, atLeast = 2) { pod.groupId }
        }

    // Until each of [nodes] holds [member] in [groupId]'s roster ([inGroup]) or departed from it.
    private suspend fun awaitMembership(
        nodes: List<LabNode>,
        groupId: String,
        member: LabNode,
        inGroup: Boolean,
    ) {
        lab.await(nodes.size) {
            nodes.count { node ->
                val shape = node.groupShape(groupId)
                if (inGroup) member.nodeId in shape?.members.orEmpty() else member.nodeId in shape?.departed.orEmpty()
            }
        }
    }

    // [node] comes back to [groupId] by its own beacon, as a member who re-creates the group and joins its call does: the
    // beacon's seal mints, and the seed it sends each member carries the roster that rejoins it (no chat).
    private suspend fun returnByBeacon(
        node: LabNode,
        groupId: String,
        session: String,
        others: List<LabNode>,
    ) {
        assertEquals(groupId, node.createGroupWith(others.map { it.nodeId }))
        assertEquals(GroupJoin.JOINED, node.groupCalls.join(session, groupId, others.map { it.nodeId }))
        assertTrue(node.sendGroupTalkKey(groupId))
        awaitMembership(others, groupId, node, inGroup = true)
    }

    /**
     * (i) A member who comes back inside the rejoin-rekey floor hears the call again (the crypto review of 2026-11-26).
     * Carol left the group and came back once before the call, which spent each member's rejoin rekey for her (one an hour,
     * ADR 2026-09.v6fu). In the call she leaves again: Alice's departure rekey mints an epoch Carol is not sent, and nothing
     * Alice says under it opens at Carol while she is out. Carol comes back by her own beacon, inside the hour and with no
     * chat. That rejoin no longer rekeys and her own leave dropped every chain she held, so each member sends her its current
     * seed, and Alice's next beacon — the same ciphertext — keys her: she hears Alice's next burst.
     */
    @Test
    fun aMemberWhoRejoinsInsideTheRekeyFloorTakesTheCurrentSeedAndHearsTheNextBurst() =
        runBlocking {
            val pod = pod(outsiders = false, join = false)
            val (alice, bob, carol) = pod.members
            val others = listOf(alice, bob)
            carol.leaveGroup(pod.groupId)
            awaitMembership(others, pod.groupId, carol, inGroup = false)
            assertEquals(pod.groupId, carol.createGroup(alice, bob))
            assertTrue(carol.sendGroup(pod.groupId, "back once"))
            awaitMembership(others, pod.groupId, carol, inGroup = true)
            for (node in pod.members) {
                assertEquals(
                    GroupJoin.JOINED,
                    node.groupCalls.join(pod.session, pod.groupId, pod.members.filter { it !== node }.map { it.nodeId }),
                )
            }
            keyAll(pod)

            assertTrue(carol.leaveGroupWithCall(pod.groupId))
            awaitMembership(others, pod.groupId, carol, inGroup = false)
            for (node in others) node.refreshGroupCallMembers(pod.groupId)
            keyAll(pod.groupId, others)
            val aliceStore = GroupRatchetRepository(alice.db.groupRatchetDao())
            val epoch = checkNotNull(aliceStore.sendChain(pod.groupId)).epoch
            assertNull("a seed of the departure's epoch went to Carol", aliceStore.keySend(pod.groupId, carol.nodeId))
            val opened = carol.groupTalksOpened.size
            val (heard, jobs) = collect(listOf(bob, carol))
            try {
                assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 2, q = 0, mark = OLD)))
                lab.await(1) { heard.getValue(bob).marks(alice).size }
                carol.transport.awaitInboundDrained()
                assertEquals("Carol opened a chunk spoken while she was out", opened, carol.groupTalksOpened.size)
                assertTrue(GroupRatchetRepository(carol.db.groupRatchetDao()).recvChains(pod.groupId, alice.nodeId, epoch).isEmpty())

                returnByBeacon(carol, pod.groupId, pod.session, others)
                for (node in others) node.refreshGroupCallMembers(pod.groupId)
                keyAll(pod)
                assertEquals("Carol was not sent Alice's current seed", epoch, aliceStore.keySend(pod.groupId, carol.nodeId)?.sentEpoch)
                assertTrue(alice.sendGroupTalk(chunk(pod.session, b = LIVE_BURST, q = 0, mark = LIVE)))
                lab.await(1) { heard.getValue(carol).marks(alice).count { it == LIVE } }
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(others, atLeast = 3, carriers = listOf(carol)) { pod.groupId }
        }

    /**
     * (j) The security review's flipper (2026-11-26): Mallory, a fork of a founding member, flips groupleave and rejoin
     * every 4.5 s for over two minutes beside a call the three honest members are in, coming back each time by her own beacon.
     * Each departure retires every honest chain and each change of roster makes a rekey due, but the call layer spends at
     * most `REKEYS_PER_DAY`, so no honest phone mints more epochs from the call than that; a rejoin inside the floor is sent
     * a seed under the seed floor, so the outbox stays bounded; and afterwards each honest member's chat opens at the
     * others, no receiver past its adoption budget for an honest sender.
     */
    @Test
    fun aMemberFlippingLeaveAndRejoinMintsNoMoreThanTheRekeyBudgetAndStrandsNoChat() =
        runBlocking {
            val pod = pod(outsiders = false, join = false)
            val honest = pod.members
            val (alice, bob, carol) = honest
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.linkAll(alice to mallory, bob to mallory, carol to mallory)
            lab.awaitAcquainted(alice, bob, carol, mallory)
            // A group of four, founded by Alice: Mallory is a founding member, so her own frame can always rejoin her.
            val groupId = alice.createGroup(bob, carol, mallory)
            assertTrue(alice.sendGroup(groupId, "the call starts"))
            lab.assertConverged(honest + mallory, atLeast = 1) { groupId }
            val everyone = honest + mallory
            for (node in everyone) {
                assertEquals(
                    GroupJoin.JOINED,
                    node.groupCalls.join(pod.session, groupId, everyone.filter { it !== node }.map { it.nodeId }),
                )
            }
            keyAll(groupId, honest)

            val stores = honest.associateWith { GroupRatchetRepository(it.db.groupRatchetDao()) }
            val epochs = honest.associateWith { checkNotNull(stores.getValue(it).sendChain(groupId)).epoch }
            val seeds = honest.associateWith { it.metrics.groups().groupSeedsSent }
            var sinceBeacon = 0L
            // An even count of turns, so Mallory ends in the group: none of her seeds is left parked on a departed sender.
            repeat(FLIP_TURNS) { flips ->
                if (flips % 2 == 0) {
                    mallory.leaveGroupWithCall(groupId)
                    awaitMembership(honest, groupId, mallory, inGroup = false)
                } else {
                    returnByBeacon(mallory, groupId, pod.session, honest)
                }
                // As `GroupWalkieEntry.watchMembers` hands each change of the row, and the walkie's loop ticks and beacons.
                for (node in honest) {
                    node.refreshGroupCallMembers(groupId)
                    node.groupCalls.tick()
                }
                lab.clock.advance(FLIP_MS)
                sinceBeacon += FLIP_MS
                if (sinceBeacon >= BEACON_PERIOD_MS) {
                    sinceBeacon = 0L
                    for (node in honest) node.sendGroupTalkKey(groupId)
                }
            }
            for (node in honest) {
                val store = stores.getValue(node)
                val minted = (store.sendChain(groupId)?.epoch ?: 0) - epochs.getValue(node)
                assertTrue("${node.name} minted $minted epochs from the call", minted in 1..GroupCallManager.REKEYS_PER_DAY)
                assertTrue(
                    "${node.name}'s seed outbox grew past the roster",
                    node.db
                        .groupRatchetDao()
                        .keySends(groupId)
                        .size <= everyone.size - 1,
                )
                val sent = node.metrics.groups().groupSeedsSent - seeds.getValue(node)
                assertTrue("${node.name} sent $sent seeds", sent <= (GroupCallManager.REKEYS_PER_DAY + 2) * (everyone.size - 1))
            }

            for (node in honest) assertTrue(node.sendGroup(groupId, "${node.name} after the flips"))
            lab.assertConverged(honest, atLeast = 1 + honest.size, carriers = listOf(mallory)) { groupId }
        }

    /**
     * (k) Three phones in a call; Carol leaves the group and comes back by her own beacon, then leaves and comes back again
     * inside the hour, with no chat. While she is out, nothing Alice or Bob says opens at her. Each time she is back she
     * hears Alice's and Bob's next bursts: the first return takes the members' rejoin rekey, and the call layer's own rekey
     * for it (held to the next tick past `REKEY_FLOOR_MS`) is the first seal of a fresh epoch, which goes to her; the second
     * is inside the rekey floor, and the members' current seed goes to her, while their call layers, out of rekeys for the
     * day, kept the key she took before she left.
     */
    @Test
    fun aMemberWhoLeavesTheGroupAndComesBackTwiceInsideTheHourHearsTheNextBursts() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            val others = listOf(alice, bob)
            keyAll(pod)
            val (heard, jobs) = collect(pod.members)
            try {
                repeat(2) { turn ->
                    assertTrue(carol.leaveGroupWithCall(pod.groupId))
                    awaitMembership(others, pod.groupId, carol, inGroup = false)
                    for (node in others) node.refreshGroupCallMembers(pod.groupId)
                    keyAll(pod.groupId, others)
                    val opened = carol.groupTalksOpened.size
                    for (speaker in others) {
                        assertTrue(
                            speaker.sendGroupTalk(chunk(pod.session, b = 2 * turn + 1, q = 0, mark = OLD + turn)),
                        )
                    }
                    lab.await(2) {
                        others.sumOf { node ->
                            heard.getValue(node).marks(others.first { it !== node }).count { it == OLD + turn }
                        }
                    }
                    carol.transport.awaitInboundDrained()
                    assertEquals("Carol opened a chunk spoken while she was out", opened, carol.groupTalksOpened.size)

                    returnByBeacon(carol, pod.groupId, pod.session, others)
                    for (node in others) node.refreshGroupCallMembers(pod.groupId)
                    lab.clock.advance(GroupCallManager.REKEY_FLOOR_MS + 1_000L)
                    for (node in others) node.groupCalls.tick()
                    keyAll(pod)
                    for (speaker in others) {
                        assertTrue(
                            speaker.sendGroupTalk(chunk(pod.session, b = 2 * turn + 2, q = 0, mark = LIVE + turn)),
                        )
                    }
                    lab.await(2) { others.sumOf { speaker -> heard.getValue(carol).marks(speaker).count { it == LIVE + turn } } }
                }
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(others, atLeast = 2, carriers = listOf(carol)) { pod.groupId }
        }

    // Alice and Bob, each other's contact in a group of two both spoke in, then out of range.
    private suspend fun pairApart(): Pair<List<LabNode>, String> {
        val alice = lab.node("alice").apply { setDisplayName("Alice") }
        val bob = lab.node("bob").apply { setDisplayName("Bob") }
        val pair = listOf(alice, bob)
        lab.linkAll(alice to bob)
        lab.awaitAcquainted(alice, bob)
        trade(alice, bob, carriers = emptyList())
        val groupId = alice.createGroup(bob)
        assertTrue(alice.sendGroup(groupId, "hi"))
        lab.assertConverged(pair, atLeast = 1) { groupId }
        assertTrue(bob.sendGroup(groupId, "hello"))
        lab.assertConverged(pair, atLeast = 2) { groupId }
        lab.unlink(alice, bob)
        return pair to groupId
    }

    /**
     * (f) Glare. Two members apart each start a call, then come in range: each sees the other's session beaconed, the one
     * whose id orders later says leave for its own and moves, and both end in the smaller session, hearing each other.
     */
    @Test
    fun twoPhonesThatStartedApartConvergeOnOneSession() =
        runBlocking {
            val (pair, groupId) = pairApart()
            val (alice, bob) = pair

            val a = checkNotNull(alice.groupCalls.start(groupId, listOf(bob.nodeId)).second)
            val b = checkNotNull(bob.groupCalls.start(groupId, listOf(alice.nodeId)).second)
            val winner = minOf(a, b)
            lab.link(alice, bob)
            repeat(BEACON_ROUNDS) {
                lab.clock.advance(BEACON_STEP_MS)
                for (node in pair) {
                    node.sendGroupTalkKey(groupId)
                    node.groupCalls.tick()
                }
                if (lab.tryAwait(1, BEACON_WAIT_MS) {
                        if (pair.all {
                                it.groupCalls.state.value
                                    ?.id == winner
                            }
                        ) {
                            1
                        } else {
                            0
                        }
                    }
                ) {
                    return@repeat
                }
            }
            for (node in pair) {
                assertEquals(
                    "${node.name} is in another session",
                    winner,
                    node.groupCalls.state.value
                        ?.id,
                )
            }
            val loser = if (a == winner) bob else alice
            lab.await(1) { loser.groupLeavesSent.count { it.sid == maxOf(a, b) && !it.record } }

            keyAll(groupId, pair)
            val (heard, jobs) = collect(pair)
            try {
                val speaker = pair.first { it !== loser }
                assertTrue(speaker.sendGroupTalk(chunk(winner, b = 1, q = 0, mark = 1)))
                lab.await(1) { heard.getValue(loser).marks(speaker).size }
            } finally {
                jobs.forEach { it.cancel() }
            }
            assertNoWalkieCustody(pair)
            assertTrue(alice.sendGroup(groupId, "one call"))
            lab.assertConverged(pair, atLeast = 3) { groupId }
        }

    /**
     * (g) A hostile member grinds glare: Bob beacons ten fresh session ids, each smaller than the last and each twice, a
     * glare floor apart. Alice moves at most `GLARE_PER_HOUR` times — each move seals a leave on her chain — and her group
     * chat still opens at every other member.
     */
    @Test
    fun aMemberGrindingSmallerSessionIdsMovesUsOnlyWithinTheGlareCap() =
        runBlocking {
            val ids = List(HOSTILE_SIDS + 1) { FrameId.new() }.sortedDescending()
            val pod = pod(outsiders = false, session = ids.first())
            val (alice, bob, carol) = pod.members
            // Bob's chain is distributed first, so his beacons open from the first copy.
            assertTrue(bob.sendGroup(pod.groupId, "bob here"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
            for (sid in ids.drop(1)) {
                val key = GroupCallManager.freshKey()
                assertTrue(bob.manager.sendGroupTalkKey(pod.groupId, sid, key))
                lab.clock.advance(1_000L)
                assertTrue(bob.manager.sendGroupTalkKey(pod.groupId, sid, key))
                alice.transport.awaitInboundDrained()
                lab.clock.advance(GroupCallManager.GLARE_FLOOR_MS + 1_000L)
            }
            val moves = alice.groupCallsLeft.count { !it.record }
            assertTrue("Alice moved $moves times", moves in 1..GroupCallManager.GLARE_PER_HOUR)
            assertTrue(alice.sendGroup(pod.groupId, "still talking"))
            lab.assertConverged(pod.members, atLeast = 3) { pod.groupId }
            assertTrue(carol.drops(DropReason.GROUP_CALL_MALFORMED) == 0L)
        }

    /**
     * (h) A recorded leave re-aired after its speaker came back moves nothing: Alice leaves (Dave's radio records her
     * leave) and joins again, and once Carol's seen set is flushed the leave comes back from Erin inside the freshness
     * minute. It is older than Alice's here since, so Alice stays in Carol's call and her next chunk plays.
     */
    @Test
    fun aReplayedLeaveAfterARejoinLeavesTheSpeakerInTheCall() =
        runBlocking {
            val pod = pod()
            val (alice, _, carol) = pod.members
            val (dave, erin) = pod.outsiders
            keyAll(pod)
            val (heard, jobs) = collect(listOf(carol))
            lab.clock.pace(PACED_MS)
            try {
                val recorded = recordFrom(alice, dave, setOf(FrameType.GROUP_CALL), count = 1) { leaveCall(alice) }
                lab.await(1) {
                    if (carol.groupCalls.state.value
                            ?.inCall
                            ?.contains(alice.nodeId) == false
                    ) {
                        1
                    } else {
                        0
                    }
                }
                assertEquals(GroupJoin.JOINED, alice.groupCalls.join(pod.session, pod.groupId, listOf(pod.bob.nodeId, carol.nodeId)))
                keyAll(pod)
                lab.await(1) {
                    if (carol.groupCalls.state.value
                            ?.inCall
                            ?.contains(alice.nodeId) == true
                    ) {
                        1
                    } else {
                        0
                    }
                }

                flushSeen(pod, recorded)
                val stale = carol.drops(DropReason.GROUP_WALKIE_STALE)
                recorded.forEach { erin.flood(it) }
                carol.transport.awaitInboundDrained()
                assertEquals("the replay was too old to test anything", stale, carol.drops(DropReason.GROUP_WALKIE_STALE))
                assertTrue(
                    carol.groupCalls.state.value
                        ?.inCall
                        ?.contains(alice.nodeId) == true,
                )
                assertTrue(alice.sendGroupTalk(chunk(pod.session, b = 1, q = 0, mark = LIVE)))
                lab.await(1) { heard.getValue(carol).marks(alice).count { it == LIVE } }
            } finally {
                lab.clock.endPace()
                jobs.forEach { it.cancel() }
            }
            assertNoWalkieCustody(pod.members + pod.outsiders)
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    /**
     * (h) A leave is never an offer: Alice starts a call and leaves it without a here, so the members' first beacon of the
     * session is its leave. Nobody is offered it; a here for her next call is, which shows the leave was heard.
     */
    @Test
    fun aLeaveOnlyFirstContactMakesNoOffer() =
        runBlocking {
            val pod = pod(outsiders = false, join = false)
            val (alice, bob, carol) = pod.members
            val first = checkNotNull(alice.groupCalls.start(pod.groupId, listOf(bob.nodeId, carol.nodeId)).second)
            leaveCall(alice)
            assertTrue("no leave went out", alice.groupLeavesSent.any { it.sid == first })
            bob.transport.awaitInboundDrained()
            carol.transport.awaitInboundDrained()
            for (node in listOf(
                bob,
                carol,
            )) {
                assertNull("${node.name} was offered a call it only heard leave", node.groupCalls.offers.value[pod.groupId])
            }

            val next = checkNotNull(alice.groupCalls.start(pod.groupId, listOf(bob.nodeId, carol.nodeId)).second)
            beaconUntil(alice, pod.groupId, pod.members) {
                listOf(bob, carol).all {
                    it.groupCalls.offers.value[pod.groupId]
                        ?.sid == next
                }
            }
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "over"))
            lab.assertConverged(pod.members, atLeast = 2) { pod.groupId }
        }

    private companion object {
        const val CHUNKS = 4
        const val EARLY = 0x7e
        const val OLD = 0x40
        const val LIVE = 0x50
        const val LIVE_BURST = 9

        // How far past the freshness minute a stale replay is stamped: well clear of the edge.
        const val STALE_MARGIN_MS = 5_000L

        // Carol's seen set, and the junk ids past it that flush it: a field phone's is 4,096, which a busy mesh turns over
        // the same way; the lab's chaos dispatch makes four thousand frames cost more than the freshness minute.
        const val CAROL_SEEN = 512
        const val SEEN_FLUSH = CAROL_SEEN + 128
        const val BEACON_ROUNDS = 10

        // How much of each node's call log a failure report shows.
        const val CALL_LOG_TAIL = 12
        const val BEACON_WAIT_MS = 3_000L
        const val BEACON_PERIOD_MS = 20_000L

        // How far the calendar moves between two glare rounds: past a beacon's stamp, inside the freshness minute.
        const val BEACON_STEP_MS = 2_000L

        // How long a relay that should not happen is given to show itself: the router's jitter and a chaos stall.
        const val RELAY_WINDOW_MS = 2_000L

        // Two hours of a beacon every 20 s.
        const val LONG_CALL_BEACONS = 360

        // How far the paced calendar runs at the wall's rate: half the freshness minute (`LabClock.pace`).
        const val PACED_MS = GroupCallManager.FRESH_MS / 2

        // The Sybil's junk chunks: past the walkie budget's burst of 64 at the phone behind the relay.
        const val JUNK = 200

        // The hostile member's fresh session ids, each beaconed twice: past `GLARE_PER_HOUR` within the hour.
        const val HOSTILE_SIDS = 10

        // The security review's flipper: a leave or a rejoin every 4.5 s, for over two minutes. Its last tick, at turn 28
        // (126 s), is past two of `REKEY_FLOOR_MS` from the first rekey, so the floor alone would allow a third and only
        // `REKEYS_PER_DAY` holds it back. Even, so Mallory ends in the group.
        const val FLIP_MS = 4_500L
        const val FLIP_TURNS = 30
    }
}
