package app.getknit.knit.mesh.lab

import app.getknit.knit.call.GroupBeacon
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.PairwiseWindows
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
import kotlinx.coroutines.coroutineScope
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
        // The honest copies first: once the calendar jumps, a relay hands none of them on.
        awaitHandedOn(pod, recorded)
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
                awaitHandedOn(pod, recorded)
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
                val beacon =
                    recordFrom(alice, dave, setOf(FrameType.GROUP_CALL), count = 1) { assertTrue(alice.sendGroupTalkKey(pod.groupId)) }
                beacons += beacon
                awaitHandedOn(pod, beacon)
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
        awaitHandedOn(pod, recorded)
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

    /**
     * Until both relays beside Alice, Bob and Dave, have handed Carol every one of [recorded], and she has handled them.
     * Called before the calendar jumps too: a relay hands on no walkie frame stamped past the freshness minute
     * (`InboundPipeline.verifiesOneHop`), so a copy still in its jitter when the clock moves would never reach her.
     */
    private suspend fun awaitHandedOn(
        pod: Pod,
        recorded: List<WireEnvelope>,
    ) {
        val ids = recorded.mapNotNull { WireCodec.decodeEnvelope(it.signed)?.id }.toSet()
        val relays = listOf(pod.bob, pod.outsiders[0])
        lab.await(relays.size) { relays.count { relay -> relay.handedTo(pod.carol).containsAll(ids) } }
        pod.carol.transport.awaitInboundDrained()
    }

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
     * a seed under the seed floor, so the outbox stays bounded; every rejoin opens a pairwise window toward her, and the
     * heres sent her pairwise stay within one member's hourly bound (ADR 2026-11.ry36's amendment), whatever the number of
     * flips; and afterwards each honest member's chat opens at the others, no receiver past its adoption budget for an
     * honest sender.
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
            val pairwise = honest.associateWith { it.metrics.groups().groupTalkKeysPairwise }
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
                // Every rejoin opens a pairwise window toward Mallory, and each is bounded per member, never per flip.
                val heals = node.metrics.groups().groupTalkKeysPairwise - pairwise.getValue(node)
                assertTrue("${node.name} sent Mallory $heals pairwise heres", heals <= PairwiseWindows.SENDS_PER_HOUR)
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

    /**
     * (l) The three-phone trial of 2026-11-27. Carol leaves the group and comes back, which spends each member's call
     * rekeys for the day (`REKEYS_PER_DAY`): one for the departure, one for the return. She leaves again, and the members
     * mint no new talk key, so each one's here beacon stays the one group seal it made before her departure, under the
     * epoch that departure retired. She comes back inside the rejoin-rekey floor, by a chat, well past `OFFER_MS` after the
     * last here she heard, so her own phone kept no key from it, and her own leave dropped every chain she held: she opens
     * none of their group heres. Each member, joined and owing her its key (it was minted while she was in the roster),
     * sends her its current here sealed to her alone on their DM ratchet, at its beacon's cadence (ADR 2026-11.ry36's
     * amendment). She is offered the one session the call is in, enters it rather than starting a second, and hears each
     * member's next burst. The heal spends no group epoch: Alice's and Bob's send chains, and Carol's adoptions, stand as
     * they were; nothing fails to open on a DM ratchet and nobody asks for a reset. The pairwise frame names no group in
     * its envelope, and nobody custodies it.
     */
    @Test
    fun aMemberBackPastTheOfferWindowAfterTheRekeyBudgetIsSpentIsOfferedTheCallAndHearsIt() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            val others = listOf(alice, bob)
            keyAll(pod)

            spendRekeys(pod)
            awaitOutPastTheOfferWindow(pod)
            val before = HealBook.of(pod)
            // Back inside the rejoin-rekey floor, by a chat: the members' rejoin rekey is floored.
            assertEquals(pod.groupId, carol.createGroup(alice, bob))
            assertTrue(carol.sendGroup(pod.groupId, "back again"))
            awaitMembership(others, pod.groupId, carol, inGroup = true)
            for (node in others) node.refreshGroupCallMembers(pod.groupId)
            // The roster row commits before the rejoin cues the window (`InboundPipeline.onGroupRejoin`, after the seed), so
            // the row alone is no sign that a round sends her anything: wait for each member's window toward her.
            awaitPairwiseDue(others, pod, carol)
            // Alice's next round, as Bob's radio took it: her group here and her pairwise here, which Bob relays to Carol.
            val round =
                recordFrom(alice, bob, setOf(FrameType.GROUP_CALL), count = 2) { assertTrue(alice.sendGroupTalkKey(pod.groupId)) }
                    .map { checkNotNull(WireCodec.decodeEnvelope(it.signed)) }
            val pairwise = round.single { it.recipientId != null }
            assertEquals(carol.nodeId, pairwise.recipientId)
            assertNull("the pairwise here names its group in the clear", pairwise.group)
            assertEquals(pod.groupId, round.single { it.recipientId == null }.group?.id)
            awaitOffer(carol, pod, others)
            assertEquals(GroupJoin.JOINED to pod.session, carol.groupCalls.enter(pod.groupId, others.map { it.nodeId }))
            keyAll(pod)
            hearEachSpeaker(pod, others, listOf(carol))
            for (node in pod.members) {
                val sid =
                    node.groupCalls.state.value
                        ?.id
                assertEquals("${node.name} is in another session", pod.session, sid)
            }
            before.assertHealedWithoutAnEpoch(pod)
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(others, atLeast = 2, carriers = listOf(carol)) { pod.groupId }
        }

    /**
     * (l), the other side of the call's minute: Carol is back as in (l), and taps Join only after the members' beacon loop
     * has run for minutes, long past `OFFER_MS` after her return. Each round's pairwise here keeps her offer live, so she
     * still enters the call's one session. The members keep sending her one a round until the window ages (her here in
     * the session says she is in it, not that she holds their keys), one a round at most.
     */
    @Test
    fun aMemberBackPastTheBudgetWhoJoinsMinutesLaterEntersTheOneSession() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            val others = listOf(alice, bob)
            keyAll(pod)
            spendRekeys(pod)
            awaitOutPastTheOfferWindow(pod)
            assertEquals(pod.groupId, carol.createGroup(alice, bob))
            assertTrue(carol.sendGroup(pod.groupId, "back again"))
            awaitMembership(others, pod.groupId, carol, inGroup = true)
            for (node in others) node.refreshGroupCallMembers(pod.groupId)
            beaconFor(others, pod, rounds = LATE_JOIN_ROUNDS)
            awaitOffer(carol, pod, others)
            assertEquals(GroupJoin.JOINED to pod.session, carol.groupCalls.enter(pod.groupId, others.map { it.nodeId }))
            keyAll(pod)
            val sent = others.associateWith { it.metrics.groups().groupTalkKeysPairwise }
            beaconFor(others, pod, rounds = 2)
            for (node in others) {
                val more = node.metrics.groups().groupTalkKeysPairwise - sent.getValue(node)
                assertTrue("${node.name} sent Carol $more heres in two rounds", more <= 2)
            }
            hearEachSpeaker(pod, others, listOf(carol))
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(others, atLeast = 2, carriers = listOf(carol)) { pod.groupId }
        }

    /**
     * (l), had she not waited: Carol is back as in (l), and before any member's next round she starts a call of her own.
     * The members' windows toward her stay open, and remember that her return was inside the floor though her here names
     * another session; their pairwise heres raise her count of their session, and she moves into it by ordinary glare.
     */
    @Test
    fun aMemberBackPastTheBudgetWhoStartedHerOwnCallMergesIntoTheCall() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            val others = listOf(alice, bob)
            keyAll(pod)
            spendRekeys(pod)
            awaitOutPastTheOfferWindow(pod)
            assertEquals(pod.groupId, carol.createGroup(alice, bob))
            assertTrue(carol.sendGroup(pod.groupId, "back again"))
            awaitMembership(others, pod.groupId, carol, inGroup = true)
            for (node in others) node.refreshGroupCallMembers(pod.groupId)
            val (started, own) = carol.groupCalls.start(pod.groupId, others.map { it.nodeId })
            assertEquals(GroupJoin.JOINED, started)
            beaconUntil(carol, pod.groupId, pod.members) {
                others.all { node -> node.groupBeaconsHeard.any { it.sender == carol.nodeId && it.sid == own } }
            }
            awaitGlare(carol, pod, others)
            keyAll(pod)
            hearEachSpeaker(pod, others, listOf(carol))
            for (node in pod.members) {
                assertEquals(
                    "${node.name} is in another session",
                    pod.session,
                    node.groupCalls.state.value
                        ?.id,
                )
            }
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(others, atLeast = 2, carriers = listOf(carol)) { pod.groupId }
        }

    /**
     * (m) A member whose leave nobody heard (its `groupleave` reached no one): Carol leaves on her phone alone, which drops
     * every group chain she held, comes back by re-creating the group, and, offered nothing she can open, starts a call of
     * her own. Neither Alice nor Bob records a rejoin, since for them she never left; but her here names another session
     * of the group, so each sends her its own here pairwise, and she, alone in hers, moves into theirs by ordinary glare
     * once each has beaconed it twice. Everyone ends in the one session and Carol hears both.
     */
    @Test
    fun aMemberWhoseLeaveNobodyHeardAndWhoStartedHerOwnCallMergesIntoTheCall() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            val others = listOf(alice, bob)
            keyAll(pod)
            leaveUnheard(carol, pod.groupId)
            assertEquals(pod.groupId, carol.createGroup(alice, bob))
            val (started, own) = carol.groupCalls.start(pod.groupId, others.map { it.nodeId })
            assertEquals(GroupJoin.JOINED, started)
            // Alice and Bob open her here for her session, sealed on her new epoch, once its seed has landed.
            beaconUntil(carol, pod.groupId, pod.members) {
                others.all { node -> node.groupBeaconsHeard.any { it.sender == carol.nodeId && it.sid == own } }
            }
            for (node in others) {
                assertFalse(
                    "${node.name} recorded her leave",
                    carol.nodeId in node.groupShape(pod.groupId)?.departed.orEmpty(),
                )
            }
            awaitGlare(carol, pod, others)
            keyAll(pod)
            hearEachSpeaker(pod, others, listOf(carol))
            for (node in pod.members) {
                assertEquals(
                    "${node.name} is in another session",
                    pod.session,
                    node.groupCalls.state.value
                        ?.id,
                )
            }
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(others, atLeast = 2, carriers = listOf(carol)) { pod.groupId }
        }

    /**
     * (p) A member who enters the call before one member's pairwise here reaches her still gets it. Carol, back after a
     * leave nobody heard, starts a call of her own whose id sorts after the call's, so she moves into the call on glare's
     * tie rule once Bob alone has beaconed it twice, holding Bob's key and not Alice's. Her here for the call then reaches
     * Alice. Alice's window toward her stays open: her here says she is in the session, not that she holds Alice's key,
     * since Alice's group here is sealed on a chain Carol dropped when she left. Alice's next round hands it to her
     * pairwise, and Carol hears both. Until the lab sweep of 2026-12-01 that here closed the window, and Carol never heard
     * Alice in the call.
     */
    @Test
    fun aMemberWhoEntersBeforeOneMembersPairwiseHereLandsIsStillHandedIt() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            val others = listOf(alice, bob)
            keyAll(pod)
            leaveUnheard(carol, pod.groupId)
            // Past the minute an offer lives, so nothing she heard before her leave keys her.
            lab.clock.advance(GroupCallManager.OFFER_MS + BEACON_STEP_MS)
            assertEquals(pod.groupId, carol.createGroup(alice, bob))
            // The largest id there is in glare's order: of as many members, the call's id wins.
            val own = "z".repeat(ID_CHARS - 1) + "w"
            assertTrue(FrameId.toBytesOrNull(own) != null && pod.session < own)
            assertEquals(GroupJoin.JOINED, carol.groupCalls.join(own, pod.groupId, others.map { it.nodeId }))
            beaconUntil(carol, pod.groupId, pod.members) {
                others.all { node -> node.groupBeaconsHeard.any { it.sender == carol.nodeId && it.sid == own } }
            }
            awaitPairwiseDue(others, pod, carol)
            // Bob alone beacons: Carol moves on his here, one member against her one.
            awaitGlare(carol, pod, listOf(bob))
            // Her here for the call under the key her move minted: one she sent before her leave named the call too.
            val carolKid = checkNotNull(carol.groupCalls.ownKey()).kid
            beaconUntil(carol, pod.groupId, pod.members) {
                alice.groupBeaconsHeard.any { it.sender == carol.nodeId && it.sid == pod.session && it.kid == carolKid }
            }
            val aliceKid = checkNotNull(alice.groupCalls.ownKey()).kid
            assertNull("Carol already held Alice's key", carol.groupCalls.talkKey(alice.nodeId, aliceKid))
            val due = alice.groupCalls.pairwiseDue(pod.groupId, pod.session)
            assertEquals("Alice's window closed on Carol's here", listOf(carol.nodeId), due)
            keyAll(pod)
            hearEachSpeaker(pod, others, listOf(carol))
            for (node in pod.members) {
                val sid =
                    node.groupCalls.state.value
                        ?.id
                assertEquals("${node.name} is in another session", pod.session, sid)
            }
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(others, atLeast = 2, carriers = listOf(carol)) { pod.groupId }
        }

    /**
     * (n) A key is never handed to a member it was minted without. Carol leaves; Alice's and Bob's departure rekey mints
     * each a key she must not hear. She comes back at once, by a chat, and it is her first return within the hour, so it
     * rekeys the group's chains rather than sending her a seed; the call layers' own rekey for her return is held to
     * `REKEY_FLOOR_MS`. Meanwhile their pairwise windows toward her are open, and send nothing: the key was minted for a
     * roster without her and her rejoin was not floored. She never hears the post-departure key.
     */
    @Test
    fun aMemberBackOutsideTheFloorIsNeverHandedTheKeyMintedWhileSheWasOut() =
        runBlocking {
            val pod = pod(outsiders = false)
            val (alice, bob, carol) = pod.members
            val others = listOf(alice, bob)
            keyAll(pod)
            val kids = others.associateWith { checkNotNull(it.groupCalls.ownKey()).kid }
            assertTrue(carol.leaveGroupWithCall(pod.groupId))
            awaitMembership(others, pod.groupId, carol, inGroup = false)
            for (node in others) node.refreshGroupCallMembers(pod.groupId)
            keyAll(pod.groupId, others)
            val outKids = others.associateWith { checkNotNull(it.groupCalls.ownKey()).kid }
            for (node in others) assertTrue("${node.name} kept its key", outKids.getValue(node) != kids.getValue(node))
            val sent = others.associateWith { it.metrics.groups().groupTalkKeysPairwise }

            assertEquals(pod.groupId, carol.createGroup(alice, bob))
            assertTrue(carol.sendGroup(pod.groupId, "back at once"))
            awaitMembership(others, pod.groupId, carol, inGroup = true)
            for (node in others) node.refreshGroupCallMembers(pod.groupId)
            repeat(OUT_BEACONS) {
                lab.clock.advance(BEACON_STEP_MS)
                for (node in others) assertTrue(node.sendGroupTalkKey(pod.groupId))
                for (node in pod.members) node.transport.awaitInboundDrained()
            }
            for (node in others) {
                assertEquals(
                    "${node.name} still holds the key minted while Carol was out",
                    outKids.getValue(node),
                    node.groupCalls.ownKey()?.kid,
                )
                assertEquals("${node.name} sent Carol a key", sent.getValue(node), node.metrics.groups().groupTalkKeysPairwise)
                assertTrue(
                    "Carol heard ${node.name}'s key minted while she was out",
                    carol.groupBeaconsHeard.none { it.sender == node.nodeId && it.kid == outKids.getValue(node) },
                )
            }
            assertNoWalkieCustody(pod.members)
            assertTrue(alice.sendGroup(pod.groupId, "welcome back"))
            lab.assertConverged(others, atLeast = 2, carriers = listOf(carol)) { pod.groupId }
        }

    /**
     * (o) Equivocation: Carol, back after a leave nobody heard and in a call of her own, is handed two sessions pairwise —
     * the call's, by Alice and Bob, and another, by Mallory, a member who beacons a session of her own choosing to Carol
     * alone, every round. Carol moves into the one more members are in, never the hostile one, and hears Alice and Bob.
     * Her own session has the smallest id there is in glare's order (the ids' string order, where `-` sorts first), so a
     * session of one never wins her on glare's tie rule (of as many members, the smaller id): what moves her is the count
     * alone.
     */
    @Test
    fun aMemberOfferedTwoSessionsPairwiseJoinsTheOneMoreMembersAreIn() =
        runBlocking {
            val pod = pod(outsiders = false, join = false)
            val (alice, bob, carol) = pod.members
            val (mallory, groupId) = withMallory(pod)
            val call = listOf(alice, bob)
            val everyone = pod.members + mallory
            leaveUnheard(carol, groupId)
            assertEquals(groupId, carol.createGroup(alice, bob, mallory))
            val own = "-".repeat(ID_CHARS - 1) + "A"
            val hostile = "-".repeat(ID_CHARS - 1) + "Q"
            assertTrue(FrameId.toBytesOrNull(own) != null && FrameId.toBytesOrNull(hostile) != null)
            assertTrue(own < hostile && own < pod.session)
            assertEquals(GroupJoin.JOINED, carol.groupCalls.join(own, groupId, listOf(alice, bob, mallory).map { it.nodeId }))
            val hostileKey = GroupCallManager.freshKey()
            var moved = false

            fun heardHostile() = carol.groupBeaconsHeard.count { it.sender == mallory.nodeId && it.sid == hostile }
            repeat(BEACON_ROUNDS) {
                if (moved) return@repeat
                lab.clock.advance(BEACON_STEP_MS)
                // Mallory's offer first, and taken by Carol's call layer before the call's go out: nothing else orders the
                // two, and an offer still in flight when Carol moves would never have competed.
                val heard = heardHostile()
                assertTrue(mallory.manager.sendGroupTalkKeyTo(groupId, hostile, carol.nodeId, hostileKey) { true })
                lab.await(heard + 1) { heardHostile() }
                carol.sendGroupTalkKey(groupId)
                for (node in call) node.sendGroupTalkKey(groupId)
                moved =
                    lab.tryAwait(1, BEACON_WAIT_MS) {
                        if (carol.groupCalls.state.value
                                ?.id == pod.session
                        ) {
                            1
                        } else {
                            0
                        }
                    }
            }
            assertTrue("Carol never moved into the call: ${carol.callLog.takeLast(CALL_LOG_TAIL)}\n${lab.report(everyone)}", moved)
            assertTrue(
                "Mallory's session never reached Carol (unopened ${carol.drops(DropReason.GROUP_CALL_UNOPENED)}, " +
                    "refused ${carol.drops(DropReason.GROUP_CALL_REFUSED)})\n${lab.report(everyone)}",
                heardHostile() > 0,
            )
            keyAll(groupId, pod.members)
            hearEachSpeaker(pod, call, listOf(carol))
            assertEquals(
                pod.session,
                carol.groupCalls.state.value
                    ?.id,
            )
            assertNoWalkieCustody(everyone)
            assertTrue(alice.sendGroup(groupId, "welcome back"))
            lab.assertConverged(call, atLeast = 2, carriers = listOf(carol)) { groupId }
        }

    /** Waits until each of [owing] has a pairwise window open toward [member] in [pod]'s session: a round then sends it. */
    private suspend fun awaitPairwiseDue(
        owing: List<LabNode>,
        pod: Pod,
        member: LabNode,
    ) = lab.await(owing.size) { owing.count { member.nodeId in it.groupCalls.pairwiseDue(pod.groupId, pod.session) } }

    /**
     * (o)'s group: Mallory, linked to Carol alone and Carol's contact, and [pod]'s three in a group of four Alice made and
     * spoke in, Alice and Bob joined to [pod]'s session and keyed by each other. Mallory and the group's id.
     */
    private suspend fun withMallory(pod: Pod): Pair<LabNode, String> {
        val (alice, bob, carol) = pod.members
        val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
        lab.linkAll(carol to mallory)
        lab.awaitAcquainted(alice, bob, carol, mallory)
        trade(carol, mallory, carriers = emptyList())
        val groupId = alice.createGroup(bob, carol, mallory)
        // Mallory has accepted the group (ADR 2026-12.ajfq): quiet toward Alice, she would tick her in the clear, point to
        // point, and she links to Carol alone, so the tick would have no carrier. That cost is OneSidedAddLabTest's.
        mallory.accept(groupId)
        assertTrue(alice.sendGroup(groupId, "the call starts"))
        val everyone = pod.members + mallory
        lab.assertConverged(everyone, atLeast = 1) { groupId }
        for (node in listOf(alice, bob)) {
            assertEquals(GroupJoin.JOINED, node.groupCalls.join(pod.session, groupId, everyone.filter { it !== node }.map { it.nodeId }))
        }
        keyAll(groupId, listOf(alice, bob))
        return mallory to groupId
    }

    // What (l)'s heal must leave as it was: each member's group send epoch, Carol's seed adoptions, every node's DM-ratchet
    // drops, and the pairwise heres sent so far.
    private class HealBook(
        val epochs: Map<LabNode, Int>,
        val adopted: Long,
        val ratchetDrops: Map<LabNode, Long>,
        val pairwise: Map<LabNode, Long>,
    ) {
        suspend fun assertHealedWithoutAnEpoch(pod: Pod) {
            val (alice, bob, carol) = pod.members
            for (node in listOf(alice, bob)) {
                assertEquals("${node.name} minted a group epoch for the heal", epochs.getValue(node), sendEpoch(node, pod.groupId))
                val sent = node.metrics.groups().groupTalkKeysPairwise - pairwise.getValue(node)
                assertTrue("${node.name} sent $sent pairwise heres", sent in 1..PairwiseWindows.SENDS_PER_HOUR)
            }
            assertEquals("Carol adopted a seed for the heal", adopted, carol.metrics.groups().groupSeedsAdopted)
            for (node in pod.members) {
                assertEquals("${node.name} dropped a DM frame", ratchetDrops.getValue(node), ratchetDropsOf(node))
                for (peer in pod.members) {
                    if (peer !==
                        node
                    ) {
                        assertFalse("${node.name} sent ${peer.name} a reset", node.holdsOwnPendingResetTo(peer))
                    }
                }
            }
        }

        companion object {
            suspend fun of(pod: Pod): HealBook {
                val (alice, bob, carol) = pod.members
                return HealBook(
                    epochs = listOf(alice, bob).associateWith { sendEpoch(it, pod.groupId) },
                    adopted = carol.metrics.groups().groupSeedsAdopted,
                    ratchetDrops = pod.members.associateWith(::ratchetDropsOf),
                    pairwise = pod.members.associateWith { it.metrics.groups().groupTalkKeysPairwise },
                )
            }

            private suspend fun sendEpoch(
                node: LabNode,
                groupId: String,
            ): Int = checkNotNull(GroupRatchetRepository(node.db.groupRatchetDao()).sendChain(groupId)).epoch

            private fun ratchetDropsOf(node: LabNode): Long =
                DropReason.entries.filter { it.name.startsWith("RATCHET_") }.sumOf { node.drops(it) }
        }
    }

    // [nodes] run [rounds] of their beacon loop, 20 s apart on the lab clock, every inbound frame handled after each.
    private suspend fun beaconFor(
        nodes: List<LabNode>,
        pod: Pod,
        rounds: Int,
    ) {
        repeat(rounds) {
            lab.clock.advance(BEACON_PERIOD_MS)
            for (node in nodes) {
                node.groupCalls.tick()
                assertTrue(node.sendGroupTalkKey(pod.groupId))
            }
            for (node in pod.members) node.transport.awaitInboundDrained()
        }
    }

    // Each of [speakers] speaks one live burst, and each of [listeners] hears every one of them.
    private suspend fun hearEachSpeaker(
        pod: Pod,
        speakers: List<LabNode>,
        listeners: List<LabNode>,
    ) = coroutineScope {
        val (heard, jobs) = collect(listeners)
        try {
            for (speaker in speakers) assertTrue(speaker.sendGroupTalk(chunk(pod.session, b = LIVE_BURST, q = 0, mark = LIVE)))
            lab.await(speakers.size * listeners.size) {
                listeners.sumOf { listener -> speakers.sumOf { speaker -> heard.getValue(listener).marks(speaker).count { it == LIVE } } }
            }
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    // [node] leaves [groupId] on its own phone alone, as one whose `groupleave` reached nobody: its call ends without a
    // leave beacon, and the group is left (its chains dropped) with no frame sent.
    private suspend fun leaveUnheard(
        node: LabNode,
        groupId: String,
    ) {
        node.groupCalls.leaveGroup(groupId)
        node.groups.leave(groupId)
    }

    // Until [node], in a session of its own, moves into [pod]'s session by glare, [others] beaconing as their loop would,
    // a little apart, so each of their pairwise heres is a newer beacon of the same session. Fails when it never moves.
    private suspend fun awaitGlare(
        node: LabNode,
        pod: Pod,
        others: List<LabNode>,
    ) {
        var moved = false
        repeat(BEACON_ROUNDS) {
            if (moved) return@repeat
            lab.clock.advance(BEACON_STEP_MS)
            for (other in others) other.sendGroupTalkKey(pod.groupId)
            moved =
                lab.tryAwait(1, BEACON_WAIT_MS) {
                    if (node.groupCalls.state.value
                            ?.id == pod.session
                    ) {
                        1
                    } else {
                        0
                    }
                }
        }
        assertTrue("${node.name} never moved into the call: ${node.callLog.takeLast(CALL_LOG_TAIL)}\n${lab.report(pod.members)}", moved)
    }

    // (l)'s first turn: Carol leaves and comes back by her beacon, which spends Alice's and Bob's two rekeys of the day.
    private suspend fun spendRekeys(pod: Pod) {
        val (alice, bob, carol) = pod.members
        val others = listOf(alice, bob)
        assertTrue(carol.leaveGroupWithCall(pod.groupId))
        awaitMembership(others, pod.groupId, carol, inGroup = false)
        for (node in others) node.refreshGroupCallMembers(pod.groupId)
        keyAll(pod.groupId, others)
        returnByBeacon(carol, pod.groupId, pod.session, others)
        for (node in others) node.refreshGroupCallMembers(pod.groupId)
        lab.clock.advance(GroupCallManager.REKEY_FLOOR_MS + 1_000L)
        for (node in others) node.groupCalls.tick()
        keyAll(pod)
    }

    // (l)'s second leave: the budget is spent, so each member's key, and with it its cached here, stays while the walkie's
    // 20 s loop runs past `OFFER_MS`, so every here Carol heard is past its offer window.
    private suspend fun awaitOutPastTheOfferWindow(pod: Pod) {
        val (alice, bob, carol) = pod.members
        val others = listOf(alice, bob)
        val kids = others.associateWith { checkNotNull(it.groupCalls.ownKey()).kid }
        assertTrue(carol.leaveGroupWithCall(pod.groupId))
        awaitMembership(others, pod.groupId, carol, inGroup = false)
        for (node in others) node.refreshGroupCallMembers(pod.groupId)
        repeat(OUT_BEACONS) {
            lab.clock.advance(BEACON_PERIOD_MS)
            for (node in others) {
                node.groupCalls.tick()
                assertTrue(node.sendGroupTalkKey(pod.groupId))
            }
            for (node in pod.members) node.transport.awaitInboundDrained()
        }
        for (node in others) assertEquals("${node.name} rekeyed past the budget", kids.getValue(node), node.groupCalls.ownKey()?.kid)
    }

    // Until [node] is offered [pod]'s session with every one of [others] in it, they beaconing as their loop would; [node]'s
    // call layer ticks before each read, so an offer read is one their beacons hold up now, never the one it published as
    // it left. Fails when it never comes.
    private suspend fun awaitOffer(
        node: LabNode,
        pod: Pod,
        others: List<LabNode>,
    ) {
        val ids = others.mapTo(HashSet()) { it.nodeId }

        fun offered(): Boolean {
            node.groupCalls.tick()
            val offer = node.groupCalls.offers.value[pod.groupId]
            return offer?.sid == pod.session && offer.members == ids
        }
        var offeredYet = false
        repeat(BEACON_ROUNDS) {
            if (offeredYet) return@repeat
            lab.clock.advance(BEACON_STEP_MS)
            for (other in others) other.sendGroupTalkKey(pod.groupId)
            offeredYet = lab.tryAwait(1, BEACON_WAIT_MS) { if (offered()) 1 else 0 }
        }
        val unopened = node.drops(DropReason.GROUP_CALL_UNOPENED)
        val report = lab.report(pod.members)
        assertTrue("${node.name} was never offered the call: $unopened beacons unopened\n$report", offeredYet)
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
            lab.await(1) { loser.groupLeavesSent.count { it.sid == maxOf(a, b) && it.moved } }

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
            val moves = alice.groupCallsLeft.count { it.moved }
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

        /** A frame id's length in characters: [FrameId.ID_BYTES] in unpadded base64url. */
        const val ID_CHARS = 22
        const val BEACON_PERIOD_MS = 20_000L

        // The beacon periods a member is out for in (l): past `GroupCallManager.OFFER_MS`, inside the rejoin-rekey floor.
        const val OUT_BEACONS = 5

        // The beacon rounds Carol lets pass, 20 s apart, before she taps Join: minutes past `OFFER_MS`.
        const val LATE_JOIN_ROUNDS = 6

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
