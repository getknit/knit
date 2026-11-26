package app.getknit.knit.mesh.lab

import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkIn
import app.getknit.knit.call.TalkWire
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
 * The group walkie's own frames between real stacks (the group mesh call's Phase 1): each speaker's talk key rides a
 * signed `gcall` beacon sealed once on the group's sender-key ratchet, and each chunk is one signed `gtalk` frame for the
 * whole group under that key, relayed one hop and custodied by nobody. Members Alice, Bob and Carol sit on a line, Alice
 * to Carol through Bob; Dave, who is in no group, links Alice to Carol beside Bob; Erin hangs off Carol, two hops past
 * every relay. The scenarios send the beacons themselves, as the walkie's 20 s loop will.
 */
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
     * session; with [outsiders], Dave beside Bob and Erin past Carol.
     */
    private suspend fun pod(outsiders: Boolean = true): Pod {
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
        }
        val session = "gw-$groupId"
        for (node in members) {
            assertEquals(GroupJoin.JOINED, node.groupCalls.join(session, groupId, members.filter { it !== node }.map { it.nodeId }))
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
    private suspend fun keyAll(pod: Pod) {
        repeat(BEACON_ROUNDS) {
            for (node in pod.members) if (!keyedBy(node, pod.members)) assertTrue(node.sendGroupTalkKey(pod.groupId))
            if (lab.tryAwait(1, BEACON_WAIT_MS) { if (pod.members.all { keyedBy(it, pod.members) }) 1 else 0 }) return
        }
        throw AssertionError("the members never held each other's talk keys\n${lab.report(pod.members)}")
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
            assertTrue(carol.groupCalls.leave())
            assertNull(carol.groupCalls.talkKey(alice.nodeId, kid))
            assertEquals(GroupJoin.JOINED, carol.groupCalls.join(pod.session, pod.groupId, listOf(alice.nodeId, bob.nodeId)))
            keyAll(pod)
            assertEquals("Alice kept her key", kid, alice.groupCalls.ownKey()?.kid)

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

    // [node] leaves the session and joins it again: a new talk key, and every member's key it held forgotten.
    private fun rejoin(
        node: LabNode,
        pod: Pod,
    ) {
        assertTrue(node.groupCalls.leave())
        assertEquals(GroupJoin.JOINED, node.groupCalls.join(pod.session, pod.groupId, pod.members.filter { it !== node }.map { it.nodeId }))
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
                jobs.forEach { it.cancel() }
            }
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
        const val BEACON_WAIT_MS = 3_000L
        const val BEACON_PERIOD_MS = 20_000L

        // How long a relay that should not happen is given to show itself: the router's jitter and a chaos stall.
        const val RELAY_WINDOW_MS = 2_000L

        // Two hours of a beacon every 20 s.
        const val LONG_CALL_BEACONS = 360
    }
}
