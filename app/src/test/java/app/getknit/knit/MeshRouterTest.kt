package app.getknit.knit

import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.FakeLoopTransport
import app.getknit.knit.mesh.FileMeta
import app.getknit.knit.mesh.GroupLaneSource
import app.getknit.knit.mesh.InboundFrame
import app.getknit.knit.mesh.IngressBudget
import app.getknit.knit.mesh.LinkSignalLane
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.MeshRouter
import app.getknit.knit.mesh.MeshTransport
import app.getknit.knit.mesh.Peer
import app.getknit.knit.mesh.ReceivedFile
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.TransportHealth
import app.getknit.knit.mesh.TransportKind
import app.getknit.knit.mesh.protocol.DEFAULT_TTL
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.protocol.frameIdOf
import app.getknit.knit.mesh.spool.ScopeSync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass") // the router's whole contract: dedup, relay, hand-on, suppression and the reopen guard
class MeshRouterTest {
    /** Transport double that records what the router sends. */
    private class RecordingTransport(
        neighborIds: Set<String>,
    ) : MeshTransport {
        val sent = mutableListOf<Pair<WireEnvelope, Peer?>>()
        private val _neighbors = MutableStateFlow(neighborIds.map { Peer(it) }.toSet())
        override val neighbors = _neighbors.asStateFlow()
        override val health = MutableStateFlow(TransportHealth.Healthy).asStateFlow()
        private val inboundFlow = MutableSharedFlow<InboundFrame>(extraBufferCapacity = 16)
        override val inbound = inboundFlow.asSharedFlow()

        /** Hands the router a frame as if the radio had just received it. */
        fun emit(frame: InboundFrame) = inboundFlow.tryEmit(frame)

        override val incomingFiles = emptyFlow<ReceivedFile>()

        override fun start() = Unit

        override fun stop() = Unit

        override fun heal() = Unit

        override suspend fun send(
            wire: WireEnvelope,
            to: Peer?,
        ) {
            sent += wire to to
        }

        override suspend fun sendFile(
            file: File,
            to: Peer,
            meta: FileMeta,
        ): Boolean = true

        /** The link tokens this transport calls sealed ([linkSealed], L-2-8): none unless a case seals one. */
        val sealedLinks = mutableSetOf<Any>()

        // A phone radio, as the plane a router sits on is (L-2-8).
        override val phoneRadio = true

        override fun linkSealed(link: Any?): Boolean = link != null && link in sealedLinks
    }

    /** Builds a (wrapper, envelope) pair for an addressed-or-broadcast frame, chat by default, under [label]'s id. */
    private fun frame(
        label: String,
        ttl: Int = DEFAULT_TTL,
        hops: Int = 0,
        recipientId: String? = null,
        relay: Boolean = true,
        type: String = FrameType.CHAT,
        group: GroupInfo? = null,
    ): Pair<WireEnvelope, RelayEnvelope> {
        val env =
            RelayEnvelope(
                type = type,
                id = frameIdOf(label),
                senderId = "a",
                sentAt = 0L,
                recipientId = recipientId,
                group = group,
                payload = ByteArray(0),
            )
        val wire = WireEnvelope(ttl = ttl, hops = hops, relay = relay, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))
        return wire to env
    }

    /** The neighbours [transport] sent the frame under [label]'s id to, in send order. */
    private fun sentTo(
        transport: RecordingTransport,
        label: String,
    ): List<String> =
        transport.sent
            .filter { (wire, _) -> checkNotNull(WireCodec.decodeEnvelope(wire.signed)).id == frameIdOf(label) }
            .map { (_, to) -> checkNotNull(to).nodeId }

    @Test
    fun startForwardsTheFrameKindToOnDeliver() =
        runTest(UnconfinedTestDispatcher()) {
            // The regression this pins: the collect used to destructure the frame positionally, which silently
            // drops any component past the ones named — every frame would have read as TransportKind.Other.
            val transport = RecordingTransport(setOf("b"))
            val kinds = mutableListOf<TransportKind>()
            val router = MeshRouter(transport, backgroundScope, jitter = { 0L }) { _, _, _, kind, _, _ -> kinds += kind }
            router.start()
            advanceUntilIdle()

            val (wire, env) = frame("m1")
            assertTrue(transport.emit(InboundFrame(wire, env, "b", kind = TransportKind.LoRa)))
            advanceUntilIdle()

            assertEquals(listOf(TransportKind.LoRa), kinds)
        }

    @Test
    fun handleInboundPassesTheKindToOnDeliverAndDefaultsToOther() =
        runTest {
            val kinds = mutableListOf<TransportKind>()
            val router = MeshRouter(RecordingTransport(setOf("b")), this, jitter = { 0L }) { _, _, _, kind, _, _ -> kinds += kind }
            val (w1, e1) = frame("m1")
            val (w2, e2) = frame("m2")

            router.handleInbound(w1, e1, fromNodeId = "b", kind = TransportKind.LoRa)
            // A source with no radio (the Internet plane's bridge) calls the three-argument form.
            router.handleInbound(w2, e2, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(listOf(TransportKind.LoRa, TransportKind.Other), kinds)
        }

    /**
     * The link's proof reaches the pipeline as the child stamped it (custody-carry-policy §3): never set by the router, and
     * never folded into `onLink`, so a proven frame off no link stays distinguishable from one off a link.
     */
    @Test
    fun startHandsOnDeliverTheFramesProofUnchanged() =
        runTest(UnconfinedTestDispatcher()) {
            val transport = RecordingTransport(setOf("b"))
            val seen = mutableListOf<Pair<Boolean, Boolean>>()
            val router = MeshRouter(transport, backgroundScope, jitter = { 0L }) { _, _, _, _, onLink, proven -> seen += onLink to proven }
            router.start()
            advanceUntilIdle()

            val (w1, e1) = frame("m1")
            val (w2, e2) = frame("m2")
            val (w3, e3) = frame("m3")
            assertTrue(transport.emit(InboundFrame(w1, e1, "b", proven = true)))
            assertTrue(transport.emit(InboundFrame(w2, e2, "b", onLink = true, proven = true)))
            assertTrue(transport.emit(InboundFrame(w3, e3, "b", onLink = true)))
            advanceUntilIdle()

            assertEquals(listOf(false to true, true to true, true to false), seen)
        }

    /** A copy delivered under a reopen guard (#347) carries its proof through too. */
    @Test
    fun aGuardedCopyHandsOnDeliverItsProofUnchanged() =
        runTest {
            val seen = mutableListOf<Pair<Boolean, Boolean>>()
            val router =
                MeshRouter(RecordingTransport(setOf("b", "c")), this, jitter = { 0L }, verifyReopened = { _, _ -> true }) {
                    _,
                    _,
                    _,
                    _,
                    onLink,
                    proven,
                    ->
                    seen += onLink to proven
                }
            val (original, env) = dm("x", sig = 1)
            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            assertTrue(router.reopen(env.id, "a"))

            router.handleInbound(dm("x", sig = 2).first, env, "c", onLink = false, proven = true)
            router.handleInbound(dm("x", sig = 3).first, env, "c", onLink = true, proven = true)
            advanceUntilIdle()

            assertEquals(listOf(false to false, false to true, true to true), seen)
        }

    @Test
    fun deliversNewFrameOnceAndDropsDuplicates() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val delivered = mutableListOf<String>()
            val router = MeshRouter(transport, this) { _, env, _, _, _, _ -> delivered += env.id }

            val (wire, env) = frame("m1")
            // The spool keeps a frame's id on disk only for a copy the router admitted (ADR 2026-11.p76f).
            assertTrue("the first copy is admitted", router.handleInbound(wire, env, "b"))
            assertFalse("a duplicate is not", router.handleInbound(wire, env, "b"))

            assertEquals(1, delivered.size)
        }

    @Test
    fun relaysToOtherNeighborsExcludingSourceAndIncrementsHop() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle() // relay is scheduled after a jitter window, so let it fire

            assertEquals(1, transport.sent.size)
            val (relayed, to) = transport.sent.single()
            assertEquals("c", to?.nodeId)
            assertEquals(1, relayed.hops)
        }

    @Test
    fun floodsAddressedDmFramesSoTheyReachAnOutOfRangeRecipient() =
        runTest {
            // DMs have no routing table: an addressed frame must still flood like room traffic, or it could
            // never reach a recipient that isn't a direct neighbor. (Recipient-only delivery is in MeshManager.)
            val transport = RecordingTransport(setOf("b", "c"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("dm1", recipientId = "z")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            val (relayed, to) = transport.sent.single()
            assertEquals("c", to?.nodeId)
            assertEquals(1, relayed.hops)
        }

    @Test
    fun doesNotRelayOnceTtlReached() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val router = MeshRouter(transport, this) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1", ttl = 3, hops = 3)
            router.handleInbound(wire, env, fromNodeId = "b")

            assertEquals(0, transport.sent.size)
        }

    @Test
    fun clampsForgedOversizedTtlOnRelay() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1", ttl = Int.MAX_VALUE, hops = 0)
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            val (relayed, _) = transport.sent.single()
            assertEquals(DEFAULT_TTL, relayed.ttl) // forwarded with a sane, bounded ttl
            assertEquals(1, relayed.hops)
        }

    @Test
    fun doesNotRelayForgedTtlOnceHopsReachLocalDefault() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1", ttl = Int.MAX_VALUE, hops = DEFAULT_TTL)
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(0, transport.sent.size)
        }

    /**
     * The group walkie's beacon and chunk go one relay hop, whatever ttl the wrapper claims (the group mesh call's Phase
     * 1): the ttl is unsigned, so a relay that rewrote it to 8 must not carry live audio past its own neighbours. The
     * originator's neighbour relays a fresh frame once, its signature verified; a copy that already took that hop goes no
     * further.
     */
    @Test
    fun aGroupWalkieFrameIsRelayedOneHopWhateverItsTtlSays() =
        runTest {
            for (type in listOf(FrameType.GROUP_CALL, FrameType.GROUP_TALK)) {
                val transport = RecordingTransport(setOf("b", "c"))
                val router = MeshRouter(transport, this, jitter = { 0L }, verifyOneHop = { _, _ -> true }) { _, _, _, _, _, _ -> }

                val (fresh, freshEnv) = frame("$type-fresh", ttl = 8, hops = 0, type = type)
                router.handleInbound(fresh, freshEnv, fromNodeId = "b", onLink = true)
                advanceUntilIdle()
                val (relayed, _) = transport.sent.single()
                assertEquals(type, 1, relayed.hops)

                val (rewritten, rewrittenEnv) = frame("$type-hop", ttl = 8, hops = 1, type = type)
                router.handleInbound(rewritten, rewrittenEnv, fromNodeId = "b")
                advanceUntilIdle()
                assertEquals("$type relayed past one hop", 1, transport.sent.size)
            }
            // Any other type keeps the mesh's own cap.
            val transport = RecordingTransport(setOf("b", "c"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }
            val (chat, chatEnv) = frame("chat-hop", ttl = 8, hops = 1)
            router.handleInbound(chat, chatEnv, fromNodeId = "b")
            advanceUntilIdle()
            assertEquals(1, transport.sent.size)
        }

    /**
     * A member on its call's Wi-Fi Direct lane relays no call frame over the radios (ADR 2026-12.fc65): the lane carries
     * them, and a bridge sends its own copy. Off the lane, the same frame is relayed one hop as before. A chat frame is
     * never held back by it.
     */
    @Test
    fun aMemberOnTheLaneRelaysNoCallFrameOverTheRadios() =
        runTest {
            for (type in listOf(FrameType.GROUP_CALL, FrameType.GROUP_TALK)) {
                val transport = RecordingTransport(setOf("b", "c"))
                val router = MeshRouter(transport, this, jitter = { 0L }, verifyOneHop = { _, _ -> true }) { _, _, _, _, _, _ -> }
                var onLane = true
                router.laneMember = { onLane }
                val (held, heldEnv) = frame("$type-lane", ttl = 1, hops = 0, type = type)
                router.handleInbound(held, heldEnv, fromNodeId = "b", onLink = true)
                advanceUntilIdle()
                assertTrue("$type relayed while on the lane", transport.sent.isEmpty())
                onLane = false
                val (free, freeEnv) = frame("$type-off", ttl = 1, hops = 0, type = type)
                router.handleInbound(free, freeEnv, fromNodeId = "b", onLink = true)
                advanceUntilIdle()
                assertEquals(1, transport.sent.size)
            }
            // A beacon addressed to one member keeps its hop on the lane: its addressee may be off it.
            run {
                val transport = RecordingTransport(setOf("b", "c"))
                val router = MeshRouter(transport, this, jitter = { 0L }, verifyOneHop = { _, _ -> true }) { _, _, _, _, _, _ -> }
                router.laneMember = { true }
                val (addressed, addressedEnv) = frame("gcall-to-c", ttl = 1, hops = 0, type = FrameType.GROUP_CALL, recipientId = "c")
                router.handleInbound(addressed, addressedEnv, fromNodeId = "b", onLink = true)
                advanceUntilIdle()
                assertEquals(1, transport.sent.size)
            }
            val transport = RecordingTransport(setOf("b", "c"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }
            router.laneMember = { true }
            val (chat, chatEnv) = frame("chat-lane", ttl = 8, hops = 0)
            router.handleInbound(chat, chatEnv, fromNodeId = "b")
            advanceUntilIdle()
            assertEquals(1, transport.sent.size)
        }

    /**
     * A lane copy comes under the lane's source, never a link peer (ADR 2026-12.fc65): its hop spent, it is delivered once
     * and never relayed, and the speaker's own radio copy after it is a duplicate, never delivered again.
     */
    @Test
    fun aLaneCopyIsDeliveredUnderTheLanesSourceAndNeverRelayed() =
        runTest {
            val transport = RecordingTransport(setOf("a", "f"))
            val delivered = mutableListOf<String>()
            val router =
                MeshRouter(transport, this, jitter = { 0L }, verifyOneHop = { _, _ -> true }) { _, _, from, _, _, _ ->
                    delivered += from
                }
            val (lane, laneEnv) = frame("gtalk-lane", ttl = 0, hops = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(lane, laneEnv, fromNodeId = GroupLaneSource.of("host"))
            advanceUntilIdle()
            assertEquals(listOf(GroupLaneSource.of("host")), delivered)
            assertTrue(transport.sent.isEmpty())
            val (radio, radioEnv) = frame("gtalk-lane", ttl = 1, hops = 0, type = FrameType.GROUP_TALK)
            router.handleInbound(radio, radioEnv, fromNodeId = "a", onLink = true)
            advanceUntilIdle()
            assertEquals(1, delivered.size)
        }

    /** A bridge's copy goes to every radio neighbour as it is, its hop spent (ADR 2026-12.fc65). */
    @Test
    fun aBridgeCopyGoesToEveryNeighbourAsItIs() =
        runTest {
            val transport = RecordingTransport(setOf("a", "f"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }
            val (spent, _) = frame("gtalk-bridge", ttl = 1, hops = 1, type = FrameType.GROUP_TALK)
            router.bridgeSend(spent)
            val (sent, to) = transport.sent.single()
            assertEquals(1, sent.hops)
            assertNull(to)
        }

    /**
     * A group walkie frame's relay is never cancelled by an overhear, only narrowed to the neighbours not yet heard
     * sending it: the speaker `a`'s second neighbour `x` relaying first says nothing about `f`, a member past us that only
     * we reach. The three-phone trial of 2026-11-27 lost 3 to 8 of a burst's 13 chunks to that cancel. A neighbour set
     * that has all been heard sending it gets nothing. A chat frame in the same spot is still suppressed.
     */
    @Test
    fun anOverheardGroupWalkieFrameIsRelayedToTheNeighboursNotYetHeardAndNeverSuppressed() =
        runTest {
            for (type in listOf(FrameType.GROUP_CALL, FrameType.GROUP_TALK)) {
                val metrics = MeshMetrics()
                val transport = RecordingTransport(setOf("a", "x", "f"))
                val router =
                    MeshRouter(
                        transport,
                        this,
                        metrics = metrics,
                        jitter = { 100L },
                        verifyOneHop = { _, _ -> true },
                    ) { _, _, _, _, _, _ -> }

                val (wire, env) = frame("$type-overheard", ttl = 1, type = type)
                router.handleInbound(wire, env, fromNodeId = "a", onLink = true)
                advanceTimeBy(40) // inside the jitter: x relayed it first
                router.handleInbound(wire.relayed(), env, fromNodeId = "x", onLink = true)
                advanceUntilIdle()
                assertEquals(type, listOf("f"), transport.sent.map { (_, to) -> to?.nodeId })
                assertEquals(type, 0, metrics.frames().framesSuppressed)

                val (everywhere, everywhereEnv) = frame("$type-everywhere", ttl = 1, type = type)
                router.handleInbound(everywhere, everywhereEnv, fromNodeId = "a", onLink = true)
                router.handleInbound(everywhere.relayed(), everywhereEnv, fromNodeId = "x", onLink = true)
                router.handleInbound(everywhere.relayed(), everywhereEnv, fromNodeId = "f", onLink = true)
                advanceUntilIdle()
                assertEquals("$type sent where every neighbour has it", 1, transport.sent.size)

                // Off a link the sender a copy names is a claim (#283, the security review of 2026-12-01): f's id claimed
                // on an overhear, or on the first copy, never keeps f out of the relay.
                val (overheard, overheardEnv) = frame("$type-claimed-overhear", ttl = 1, type = type)
                router.handleInbound(overheard, overheardEnv, fromNodeId = "a", onLink = true)
                router.handleInbound(overheard.relayed(), overheardEnv, fromNodeId = "f")
                advanceUntilIdle()
                assertEquals(type, listOf("f", "x"), sentTo(transport, "$type-claimed-overhear").sorted())
                val (first, firstEnv) = frame("$type-claimed-first", ttl = 1, type = type)
                router.handleInbound(first, firstEnv, fromNodeId = "f")
                advanceUntilIdle()
                assertEquals(type, listOf("a", "f", "x"), sentTo(transport, "$type-claimed-first").sorted())
            }
            val metrics = MeshMetrics()
            val transport = RecordingTransport(setOf("a", "x", "f"))
            val router = MeshRouter(transport, this, metrics = metrics, jitter = { 100L }) { _, _, _, _, _, _ -> }
            val (chat, chatEnv) = frame("chat-overheard")
            router.handleInbound(chat, chatEnv, fromNodeId = "a")
            advanceTimeBy(40)
            router.handleInbound(chat.relayed(), chatEnv, fromNodeId = "x")
            advanceUntilIdle()
            assertTrue(transport.sent.isEmpty())
            assertEquals(1, metrics.frames().framesSuppressed)
        }

    /**
     * A neighbour's relay of a group walkie frame that reaches us before the speaker's own copy (it has spent its one hop,
     * so it schedules nothing) does not stop us relaying: the speaker's copy, come after, is relayed then, to every
     * neighbour not yet heard sending it. One that never comes sends nothing, and a chat frame in the same order is not
     * relayed, as before.
     */
    @Test
    fun aGroupWalkieFrameWhoseRelayedCopyCameFirstIsRelayedOnTheSpeakersOwn() =
        runTest {
            for (type in listOf(FrameType.GROUP_CALL, FrameType.GROUP_TALK)) {
                val transport = RecordingTransport(setOf("a", "x", "f"))
                val router = MeshRouter(transport, this, jitter = { 0L }, verifyOneHop = { _, _ -> true }) { _, _, _, _, _, _ -> }

                val (wire, env) = frame("$type-late", ttl = 1, type = type)
                router.handleInbound(wire.relayed(), env, fromNodeId = "x", onLink = true)
                advanceUntilIdle()
                assertTrue(type, transport.sent.isEmpty())
                router.handleInbound(wire, env, fromNodeId = "a", onLink = true)
                advanceUntilIdle()
                assertEquals(type, listOf("f"), transport.sent.map { (_, to) -> to?.nodeId })

                val (never, neverEnv) = frame("$type-never", ttl = 1, type = type)
                router.handleInbound(never.relayed(), neverEnv, fromNodeId = "x", onLink = true)
                router.handleInbound(never.relayed(), neverEnv, fromNodeId = "f", onLink = true)
                advanceUntilIdle()
                assertEquals("$type relayed with no copy left to relay", 1, transport.sent.size)
            }
            val transport = RecordingTransport(setOf("a", "x", "f"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }
            val (chat, chatEnv) = frame("chat-late", ttl = 1)
            router.handleInbound(chat.relayed(), chatEnv, fromNodeId = "x")
            router.handleInbound(chat, chatEnv, fromNodeId = "a")
            advanceUntilIdle()
            assertTrue(transport.sent.isEmpty())
        }

    /**
     * What a spent copy's duplicates may do to the late relay, bounded (the security review of 2026-11-27): a thousand
     * distinct senders fill its set no further than its cap, so a neighbour named after them is still sent the frame; a
     * sender claimed off a link (the side channel, a hop-less fast frame, LoRa) is never left out; a forged copy with a
     * hop left, whose signature fails, does not use up the relay ahead of the originator's own; and a stream of forged
     * copies is verified three times, then no more.
     */
    @Test
    fun aSpentGroupWalkieCopysDuplicatesNeitherGrowItsMemoNorKeepAMemberOutNorSpendItsRelay() =
        runTest {
            val metrics = MeshMetrics()
            val transport = RecordingTransport(setOf("a", "x", "f"))
            val forged = byteArrayOf(1)
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitter = { 0L },
                    verifyOneHop = { wire, _ -> !wire.sig.contentEquals(forged) },
                ) { _, _, _, _, _, _ -> }

            fun sentTo(label: String) =
                transport.sent
                    .filter { (wire, _) -> checkNotNull(WireCodec.decodeEnvelope(wire.signed)).id == frameIdOf(label) }
                    .map { (_, to) -> to?.nodeId }

            val (flooded, floodedEnv) = frame("flooded", ttl = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(flooded.relayed(), floodedEnv, fromNodeId = "x", onLink = true)
            repeat(1_000) { router.handleInbound(flooded.relayed(), floodedEnv, fromNodeId = "s$it", onLink = true) }
            router.handleInbound(flooded.relayed(), floodedEnv, fromNodeId = "f", onLink = true)
            router.handleInbound(flooded, floodedEnv, fromNodeId = "a", onLink = true)
            advanceUntilIdle()
            assertEquals("the cap held, so f was never left out", listOf("f"), sentTo("flooded"))

            val (claimed, claimedEnv) = frame("claimed", ttl = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(claimed.relayed(), claimedEnv, fromNodeId = "x", onLink = true)
            router.handleInbound(claimed.relayed(), claimedEnv, fromNodeId = "f") // f's id, claimed off a link
            router.handleInbound(claimed, claimedEnv, fromNodeId = "a", onLink = true)
            advanceUntilIdle()
            assertEquals(listOf("f"), sentTo("claimed"))

            val (genuine, genuineEnv) = frame("genuine", ttl = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(genuine.relayed(), genuineEnv, fromNodeId = "x", onLink = true)
            router.handleInbound(
                WireEnvelope(ttl = 1, hops = 0, relay = true, sig = forged, signed = genuine.signed),
                genuineEnv,
                fromNodeId = "x",
                onLink = true,
            )
            advanceUntilIdle()
            assertTrue("a forged copy was relayed", sentTo("genuine").isEmpty())
            assertEquals(1L, metrics.frames().dropsByReason[DropReason.ONE_HOP_UNVERIFIED])
            router.handleInbound(genuine, genuineEnv, fromNodeId = "a", onLink = true)
            advanceUntilIdle()
            assertEquals(listOf("f"), sentTo("genuine"))

            // A stream of forged copies costs three verifies, then none.
            val (spammed, spammedEnv) = frame("spammed", ttl = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(spammed.relayed(), spammedEnv, fromNodeId = "x", onLink = true)
            repeat(100) {
                router.handleInbound(
                    WireEnvelope(ttl = 1, hops = 0, relay = true, sig = forged, signed = spammed.signed),
                    spammedEnv,
                    fromNodeId = "x",
                    onLink = true,
                )
            }
            advanceUntilIdle()
            assertEquals(4L, metrics.frames().dropsByReason[DropReason.ONE_HOP_UNVERIFIED])
            assertTrue(sentTo("spammed").isEmpty())
        }

    /**
     * A spent copy writes the late-relay memo only when it came on a link (the security review of 2026-12-01): off one its
     * sender is a claim the walkie meter cannot hold to a rate (#280), so fresh ids claimed off a link, more than the memo
     * holds, never flush an honest entry. The speaker's own copy of the honest frame is still relayed when it comes.
     */
    @Test
    fun spentGroupWalkieCopiesClaimedOffALinkNeverFlushTheLateRelayMemo() =
        runTest {
            val transport = RecordingTransport(setOf("a", "x", "f"))
            val router = MeshRouter(transport, this, jitter = { 0L }, verifyOneHop = { _, _ -> true }) { _, _, _, _, _, _ -> }

            val (kept, keptEnv) = frame("kept", ttl = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(kept.relayed(), keptEnv, fromNodeId = "x", onLink = true)
            // Past the memo's 256 entries.
            repeat(300) {
                val (flush, flushEnv) = frame("flush-$it", ttl = 1, type = FrameType.GROUP_TALK)
                router.handleInbound(flush.relayed(), flushEnv, fromNodeId = "c$it")
            }
            router.handleInbound(kept, keptEnv, fromNodeId = "a", onLink = true)
            advanceUntilIdle()
            assertEquals(listOf("f"), sentTo(transport, "kept"))
        }

    /**
     * Verify before relay (the security design pass of 2026-11-26): a group walkie frame whose signature does not verify
     * under its sender's pinned key is still delivered — the pipeline judges it — but never relayed, so junk a stranger
     * mints spends no walkie tokens downstream; each refused relay is counted. A frame of any other type never asks.
     */
    @Test
    fun anUnverifiedGroupWalkieFrameIsDeliveredButNeverRelayed() =
        runTest {
            val metrics = MeshMetrics()
            val delivered = mutableListOf<String>()
            val asked = mutableListOf<String>()
            val signed = setOf(frameIdOf("good-gcall"), frameIdOf("good-gtalk"))
            val transport = RecordingTransport(setOf("b", "c"))
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitter = { 0L },
                    verifyOneHop = { _, env ->
                        asked += env.id
                        env.id in signed
                    },
                ) { _, env, _, _, _, _ -> delivered += env.id }

            for (type in listOf(FrameType.GROUP_CALL, FrameType.GROUP_TALK)) {
                val (junk, junkEnv) = frame("junk-$type", ttl = 1, type = type)
                router.handleInbound(junk, junkEnv, fromNodeId = "b", onLink = true)
                val (good, goodEnv) = frame("good-$type", ttl = 1, type = type)
                router.handleInbound(good, goodEnv, fromNodeId = "b", onLink = true)
            }
            val (chat, chatEnv) = frame("chat", ttl = 1)
            router.handleInbound(chat, chatEnv, fromNodeId = "b")
            advanceUntilIdle()

            val ids = listOf("junk-gcall", "good-gcall", "junk-gtalk", "good-gtalk", "chat").map(::frameIdOf)
            assertEquals("every copy is delivered", ids, delivered)
            assertEquals("only the one-hop types are asked", ids.take(4), asked)
            val relayed = transport.sent.map { (wire, _) -> checkNotNull(WireCodec.decodeEnvelope(wire.signed)).id }
            assertEquals(listOf("good-gcall", "good-gtalk", "chat").map(::frameIdOf), relayed)
            assertEquals(2L, metrics.frames().dropsByReason[DropReason.ONE_HOP_UNVERIFIED])
        }

    @Test
    fun aGroupWalkieFloodOverALinkIsRefusedByItsOwnMeterAndLeavesTheRoomPostsBudgetAlone() =
        runTest {
            val metrics = MeshMetrics()
            val delivered = mutableListOf<String>()
            val now = 0L
            val router =
                MeshRouter(
                    RecordingTransport(setOf("b", "c")),
                    this,
                    metrics = metrics,
                    jitter = { 0L },
                    budget = IngressBudget(burst = 1, perMinute = 0, clock = { now }),
                    walkieBudget = IngressBudget(burst = 2, perMinute = 0, clock = { now }, metered = IngressBudget::isGroupWalkie),
                ) { _, env, _, _, _, _ -> delivered += env.id }

            // Two group walkie frames spend b's walkie tokens; the third (a beacon or a chunk alike) is refused.
            for ((i, type) in listOf(FrameType.GROUP_TALK, FrameType.GROUP_CALL, FrameType.GROUP_TALK).withIndex()) {
                val (w, e) = frame("gw$i", ttl = 1, type = type)
                router.handleInbound(w, e, fromNodeId = "b")
            }
            // The room post's own token is still there, and c's walkie bucket is its own.
            val (post, postEnv) = frame("post")
            router.handleInbound(post, postEnv, fromNodeId = "b")
            val (other, otherEnv) = frame("gw-c", ttl = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(other, otherEnv, fromNodeId = "c")
            advanceUntilIdle()

            assertEquals(listOf("gw0", "gw1", "post", "gw-c").map(::frameIdOf), delivered)
            assertEquals(1L, metrics.frames().dropsByReason[DropReason.INGRESS_REFUSED])
        }

    @Test
    fun deliversButDoesNotRelayNonRelayableControlFrame() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val delivered = mutableListOf<String>()
            val router = MeshRouter(transport, this) { _, env, _, _, _, _ -> delivered += env.id }

            val (wire, env) = frame("req1", relay = false)
            router.handleInbound(wire, env, fromNodeId = "b")

            assertEquals(1, delivered.size) // handled locally
            assertEquals(0, transport.sent.size) // but never flooded onward
        }

    /**
     * The blob traffic is point-to-point by type: a copy marked for relay is handed to the pipeline (which refuses it)
     * and flooded nowhere. A chat in the same wrapper, from the same neighbour, is relayed: the router would have.
     */
    @Test
    fun neverFloodsTheUnsignedBlobTrafficWhateverItsWrapperSays() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val delivered = mutableListOf<String>()
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, env, _, _, _, _ -> delivered += env.type }
            val blobTypes =
                listOf(FrameType.BLOB_REQ, FrameType.BLOB_HAVE, FrameType.BLOB_HAS, FrameType.BLOB_PROGRESS, FrameType.BLOB_CANCEL)

            blobTypes.forEach { type ->
                val (wire, env) = frame("flooded-$type", relay = true, type = type)
                router.handleInbound(wire, env, fromNodeId = "b")
            }
            advanceUntilIdle()

            assertEquals(blobTypes, delivered)
            assertEquals(0, transport.sent.size)
            val (wire, env) = frame("control", relay = true)
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()
            assertEquals(listOf("c"), transport.sent.map { it.second?.nodeId })
        }

    /**
     * A direct link's signal is cast-only (ADR 2026-10.a5yj): a copy that reaches the router anyway is delivered and
     * handed on to nobody — not flooded when marked for relay, and not handed its last hop to a linked addressee.
     */
    @Test
    fun neverHandsOnALinkSignalWhateverItsWrapperSays() =
        runTest {
            val transport = RecordingTransport(setOf("a", "b", "c", "z"))
            val delivered = mutableListOf<String>()
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, env, _, _, _, _ -> delivered += env.id }
            val spool = "${ScopeSync.SPOOL_SOURCE_PREFIX}wss://relay.example"
            val sealed = Any().also { transport.sealedLinks += it }

            // A spool's copy is taken whatever its wrapper says (its sig is opened to ttl 0); it is still never handed on.
            val (flooded, floodedEnv) = frame("link-flood", relay = true, type = FrameType.LINK)
            router.handleInbound(flooded, floodedEnv, fromNodeId = spool)
            val (direct, directEnv) = frame("link-hop", recipientId = "z", relay = false, type = FrameType.LINK)
            router.handleInbound(direct, directEnv, fromNodeId = spool)
            // Nor is a radio copy its author handed us on their own sealed link, addressed to someone this phone links.
            val (radio, radioEnv) = frame("link-radio", ttl = 0, recipientId = "z", relay = false, type = FrameType.LINK)
            router.handleInbound(radio, radioEnv, fromNodeId = "a", TransportKind.Bluetooth, onLink = true, proven = true, link = sealed)
            advanceUntilIdle()

            assertEquals(listOf(frameIdOf("link-flood"), frameIdOf("link-hop"), frameIdOf("link-radio")), delivered)
            assertEquals(0, transport.sent.size)
        }

    /**
     * A direct link's signal by no lane (docs/DIRECT_LINKS.md L-2-8) — off a link, on a plain link, from a hop that is
     * not its author, over LoRa or a direct link, or in a flooded wrapper — is dropped ahead of the seen mark, so the
     * honest copy under the same id, from the spool or the author's own sealed radio link, still lands, once.
     */
    @Test
    fun aLinkSignalByNoLaneIsDroppedBeforeItsIdIsMarkedSoTheHonestCopyStillLands() =
        runTest {
            val transport = RecordingTransport(setOf("a", "b"))
            val metrics = MeshMetrics()
            val delivered = mutableListOf<Pair<String, String>>()
            // What the pipeline's link arm asks again, with the link's proof standing for its seal: a copy the router let
            // through must pass it, or the router would have marked an id the pipeline then refuses.
            val pipelineLanes = mutableListOf<LinkSignalLane.Lane?>()
            val router =
                MeshRouter(transport, this, metrics = metrics, jitter = { 0L }) { w, env, from, kind, onLink, proven ->
                    delivered += env.id to from
                    pipelineLanes += LinkSignalLane.of(w, env, from, kind, onLink, sealed = proven)
                }
            val sealed = Any().also { transport.sealedLinks += it }
            val plain = Any()
            val (wire, env) = frame("link-1", ttl = 0, recipientId = "me", relay = false, type = FrameType.LINK)
            val (flood, _) = frame("link-1", ttl = 3, recipientId = "me", relay = true, type = FrameType.LINK)

            router.handleInbound(wire, env, "a", TransportKind.Bluetooth, onLink = false, proven = false, link = null)
            router.handleInbound(wire, env, "a", TransportKind.Bluetooth, onLink = true, proven = true, link = plain)
            router.handleInbound(wire, env, "b", TransportKind.WifiAware, onLink = true, proven = true, link = sealed)
            router.handleInbound(wire, env, "a", TransportKind.LoRa, onLink = true, proven = true, link = sealed)
            router.handleInbound(wire, env, "a", TransportKind.DirectLink, onLink = true, proven = true, link = sealed)
            router.handleInbound(flood, env, "a", TransportKind.Bluetooth, onLink = true, proven = true, link = sealed)
            assertEquals(6L, metrics.frames().dropsByReason[DropReason.LINK_NOT_FROM_LINK])
            assertTrue(delivered.isEmpty())

            router.handleInbound(wire, env, "a", TransportKind.WifiAware, onLink = true, proven = true, link = sealed)
            router.handleInbound(wire, env, "${ScopeSync.SPOOL_SOURCE_PREFIX}wss://relay.example")
            advanceUntilIdle()

            assertEquals("the radio's copy, and the spool's deduped behind it", listOf(env.id to "a"), delivered)
            assertEquals(listOf(LinkSignalLane.Lane.RADIO), pipelineLanes)
            assertEquals(0, transport.sent.size)
        }

    /**
     * Issue #48: a point-to-point frame is never flooded, but it is not finished either. Addressed to a peer
     * this node holds a **live link** to, it takes that one hop — which is how a far pocket's ✓✓ reaches a
     * board-less author sitting behind the gateway that heard it off the air.
     */
    @Test
    fun handsAPointToPointFrameTheLastHopToALinkedAddressee() =
        runTest {
            val transport = RecordingTransport(setOf("b", "z"))
            val metrics = MeshMetrics()
            val router = MeshRouter(transport, this, metrics = metrics, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("tick1", recipientId = "z", relay = false)
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(1, transport.sent.size)
            val (sent, to) = transport.sent.single()
            assertEquals(Peer("z"), to)
            assertEquals(1, sent.hops) // the hop is counted, exactly as a relay counts one
            assertEquals(false, sent.relay) // …and it still goes no further at the addressee
            assertEquals(1L, metrics.frames().framesHandedOn)
        }

    @Test
    fun neverHandsAPointToPointFrameBackToTheHopItCameFrom() =
        runTest {
            val transport = RecordingTransport(setOf("b"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("tick1", recipientId = "b", relay = false)
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(0, transport.sent.size)
        }

    /** A link, never a sighting (ADR 044): a peer we are not linked to has no path we can hand anything over. */
    @Test
    fun doesNotHandOnToAnAddresseeWeHoldNoLinkTo() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("tick1", recipientId = "z", relay = false)
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(0, transport.sent.size)
        }

    /**
     * DM-form chat only. A `typing` cue is worthless a moment later, a group-form frame is not this plane's
     * business, and `blobreq`/`keyreq` name no recipient at all — they propagate through their own handlers.
     */
    @Test
    fun doesNotHandOnAFrameThatIsNotDmFormChat() =
        runTest {
            val transport = RecordingTransport(setOf("b", "z"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val typing = frame("t1", recipientId = "z", relay = false, type = FrameType.TYPING)
            val keyReq = frame("k1", relay = false, type = FrameType.KEY_REQ)
            val grouped =
                frame(
                    "g1",
                    recipientId = "z",
                    relay = false,
                    group = GroupInfo(id = "g", members = listOf("a", "z"), createdBy = "a"),
                )
            listOf(typing, keyReq, grouped).forEach { (wire, env) -> router.handleInbound(wire, env, fromNodeId = "b") }
            advanceUntilIdle()

            assertEquals(0, transport.sent.size)
        }

    /** The same forged-ttl cap the flood path applies, so a hand-on chain is bounded by hop count too. */
    @Test
    fun doesNotHandOnOnceHopsReachLocalDefault() =
        runTest {
            val transport = RecordingTransport(setOf("b", "z"))
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("tick1", ttl = Int.MAX_VALUE, hops = DEFAULT_TTL, recipientId = "z", relay = false)
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(0, transport.sent.size)
        }

    /** The hand-on is a hand-off like any other: the Your mesh ledger hears about it (ADR 2026-09.2v2t). */
    @Test
    fun aHandedOnFrameReportsTheAddresseeToOnRelayed() =
        runTest {
            val transport = RecordingTransport(setOf("b", "z"))
            val relayed = mutableListOf<Pair<String, Set<String>>>()
            val router =
                MeshRouter(transport, this, jitter = { 0L }, onRelayed = { env, to -> relayed += env.id to to }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("tick1", recipientId = "z", relay = false)
            router.handleInbound(wire, env, fromNodeId = "b")
            router.handleInbound(wire, env, fromNodeId = "c") // a duplicate is never a second hand-on
            advanceUntilIdle()

            assertEquals(listOf(frameIdOf("tick1") to setOf("z")), relayed)
        }

    @Test
    fun multiHopRelayReachesNodeOutOfDirectRange() =
        runTest(UnconfinedTestDispatcher()) {
            // Topology: a — b — c  (a and c are NOT directly connected)
            val a = FakeLoopTransport("a")
            val b = FakeLoopTransport("b")
            val c = FakeLoopTransport("c")
            a.connect(b)
            b.connect(c)

            val deliveredAtC = mutableListOf<String>()
            val ra = MeshRouter(a, backgroundScope, jitter = { 0L }) { _, _, _, _, _, _ -> }
            val rb = MeshRouter(b, backgroundScope, jitter = { 0L }) { _, _, _, _, _, _ -> }
            val rc = MeshRouter(c, backgroundScope, jitter = { 0L }) { _, env, _, _, _, _ -> deliveredAtC += env.id }
            ra.start()
            rb.start()
            rc.start()

            val (wire, env) = frame("m1")
            ra.originate(wire, env.id)
            advanceUntilIdle() // let b's jittered relay fire so the frame reaches c

            assertEquals(listOf(frameIdOf("m1")), deliveredAtC)
        }

    /**
     * `onRelayed` is the fact behind the Your mesh screen's "passed along": a relay that fired AND went to at
     * least one neighbor reports the frame and exactly the neighbors it was sent to (split horizon applied);
     * a relay with nobody left to send to, or one the overhear suppression cancelled, reports nothing.
     */
    @Test
    fun aFiredRelayReportsTheEnvelopeAndTheNeighborsItWentTo() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c", "d"))
            val relayed = mutableListOf<Pair<String, Set<String>>>()
            val router =
                MeshRouter(transport, this, jitter = { 0L }, onRelayed = { env, to -> relayed += env.id to to }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(listOf(frameIdOf("m1") to setOf("c", "d")), relayed)
        }

    @Test
    fun aRelayToNobodyIsNotReported() =
        runTest {
            val transport = RecordingTransport(setOf("b")) // the only neighbor is the one we heard it from
            val relayed = mutableListOf<String>()
            val router = MeshRouter(transport, this, jitter = { 0L }, onRelayed = { env, _ -> relayed += env.id }) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertTrue(transport.sent.isEmpty())
            assertTrue(relayed.isEmpty())
        }

    @Test
    fun aSuppressedRelayIsNotReported() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c", "d"))
            val relayed = mutableListOf<String>()
            val router =
                MeshRouter(
                    transport,
                    this,
                    jitterWindowMs = 150L,
                    suppressThreshold = 2,
                    jitter = { 100L },
                    onRelayed = { env, _ -> relayed += env.id },
                ) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceTimeBy(40)
            router.handleInbound(wire, env, fromNodeId = "c")
            advanceUntilIdle()

            assertTrue(relayed.isEmpty())
        }

    @Test
    fun suppressesRelayWhenDuplicateOverheardDuringJitterWindow() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c", "d"))
            val metrics = MeshMetrics()
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitterWindowMs = 150L,
                    suppressThreshold = 2,
                    jitter = { 100L },
                ) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceTimeBy(40) // still inside the 100ms jitter window
            router.handleInbound(wire, env, fromNodeId = "c") // overheard duplicate → suppress
            advanceUntilIdle()

            assertEquals(0, transport.sent.size)
            assertEquals(1, metrics.frames().framesSuppressed)
        }

    /**
     * A second copy from the **same** neighbor is not an overhear. The link-up profile exchange produces
     * exactly this pair — the live push, then the custody re-serve of the same frame after the digest
     * exchange — and counting it cancelled the relay that carries a newcomer's profile past the first hop.
     */
    @Test
    fun doesNotSuppressOnADuplicateFromTheSameNeighbor() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c", "d"))
            val metrics = MeshMetrics()
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitterWindowMs = 150L,
                    suppressThreshold = 2,
                    jitter = { 100L },
                ) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceTimeBy(40)
            router.handleInbound(wire, env, fromNodeId = "b") // the same source again → still one neighbor
            advanceUntilIdle()

            assertEquals(setOf("c", "d"), transport.sent.mapNotNull { it.second?.nodeId }.toSet())
            assertEquals(1, metrics.frames().framesRelayed)
            assertEquals(0, metrics.frames().framesSuppressed)
        }

    /**
     * A copy that came off a spool is not an overhear either (ADR 2026-09.dcah): it says a relay holds the
     * frame, not that any radio neighbour heard it — and it is routinely our own push echoed back. Once the
     * DM scope derived on the session's confirmation, that echo landed inside the jitter window and cancelled
     * the one radio hop a carrier behind us depended on (`InternetPlaneLabTest`'s photo-to-the-neighbour case).
     */
    @Test
    fun doesNotSuppressOnADuplicateOffASpool() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c", "d"))
            val metrics = MeshMetrics()
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitterWindowMs = 150L,
                    suppressThreshold = 2,
                    jitter = { 100L },
                ) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceTimeBy(40)
            router.handleInbound(wire, env, fromNodeId = "${ScopeSync.SPOOL_SOURCE_PREFIX}wss://relay.example") // the echo
            advanceUntilIdle()

            assertEquals(setOf("c", "d"), transport.sent.mapNotNull { it.second?.nodeId }.toSet())
            assertEquals(1, metrics.frames().framesRelayed)
            assertEquals(1, metrics.frames().framesDeduped)
            assertEquals(0, metrics.frames().framesSuppressed)
        }

    /**
     * Issue #84, the other order: the relay's copy is our first sighting and the originator's radio copy lands
     * inside the jitter. Seeding the pending relay with the spool made that radio copy the second "neighbour"
     * and cancelled the one hop a radio-only carrier behind us depended on.
     */
    @Test
    fun doesNotSuppressWhenTheSpoolCopyWasFirst() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c", "d"))
            val metrics = MeshMetrics()
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitterWindowMs = 150L,
                    suppressThreshold = 2,
                    jitter = { 100L },
                ) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "${ScopeSync.SPOOL_SOURCE_PREFIX}wss://relay.example")
            advanceTimeBy(40)
            router.handleInbound(wire, env, fromNodeId = "b") // the originator's radio copy
            advanceUntilIdle()

            assertEquals(setOf("c", "d"), transport.sent.mapNotNull { it.second?.nodeId }.toSet())
            assertEquals(1, metrics.frames().framesRelayed)
            assertEquals(1, metrics.frames().framesDeduped)
            assertEquals(0, metrics.frames().framesSuppressed)
        }

    /**
     * C-7.8-15: a typing cue that reaches us over a radio link and as a sig off a relay (`ttl = 0`, `relay = false`) is
     * delivered once, whichever copy is first, and neither copy is handed on.
     */
    @Test
    fun aTypingCueOverARadioAndASigIsDeliveredOnceWhicheverIsFirst() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val delivered = mutableListOf<Pair<String, String>>()
            val router = MeshRouter(transport, this, jitter = { 0L }) { _, env, from, _, _, _ -> delivered += env.id to from }
            val spool = "${ScopeSync.SPOOL_SOURCE_PREFIX}wss://relay.example"

            val (radio, env) = frame("ty1", recipientId = "me", relay = false, type = FrameType.TYPING)
            val sig = WireEnvelope(ttl = 0, hops = 0, relay = false, sig = radio.sig, signed = radio.signed)
            router.handleInbound(radio, env, fromNodeId = "b")
            router.handleInbound(sig, env, fromNodeId = spool)
            val (radio2, env2) = frame("ty2", recipientId = "me", relay = false, type = FrameType.TYPING)
            router.handleInbound(WireEnvelope(ttl = 0, hops = 0, relay = false, sig = radio2.sig, signed = radio2.signed), env2, spool)
            router.handleInbound(radio2, env2, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(listOf(env.id to "b", env2.id to spool), delivered)
            assertEquals(0, transport.sent.size)
        }

    /** A spool-first relay is still suppressed — by two radio neighbours, exactly as a radio-first one is. */
    @Test
    fun aSpoolFirstRelayIsStillSuppressedByTwoRadioNeighbours() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c", "d"))
            val metrics = MeshMetrics()
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitterWindowMs = 150L,
                    suppressThreshold = 2,
                    jitter = { 100L },
                ) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "${ScopeSync.SPOOL_SOURCE_PREFIX}wss://relay.example")
            advanceTimeBy(20)
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceTimeBy(20)
            router.handleInbound(wire, env, fromNodeId = "c")
            advanceUntilIdle()

            assertTrue(transport.sent.isEmpty())
            assertEquals(0, metrics.frames().framesRelayed)
            assertEquals(1, metrics.frames().framesSuppressed)
        }

    @Test
    fun relaysAfterJitterWhenNoDuplicateOverheard() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c", "d"))
            val metrics = MeshMetrics()
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitterWindowMs = 150L,
                    suppressThreshold = 2,
                    jitter = { 100L },
                ) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("m1")
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(setOf("c", "d"), transport.sent.mapNotNull { it.second?.nodeId }.toSet())
            assertTrue(transport.sent.all { it.first.hops == 1 })
            assertEquals(1, metrics.frames().framesRelayed)
            assertEquals(0, metrics.frames().framesSuppressed)
        }

    @Test
    fun aRoomPostOverTheLinksBudgetIsRefusedBeforeDeliveryRelayAndDedup() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val metrics = MeshMetrics()
            val delivered = mutableListOf<String>()
            var now = 0L
            val budget = IngressBudget(burst = 1, perMinute = 60, clock = { now })
            val router =
                MeshRouter(transport, this, metrics = metrics, jitter = { 0L }, budget = budget) { _, env, _, _, _, _ ->
                    delivered +=
                        env.id
                }

            val (w1, e1) = frame("m1")
            val (w2, e2) = frame("m2")
            router.handleInbound(w1, e1, fromNodeId = "b") // spends b's one token
            // refused: not delivered, not relayed, not seen, and not admitted
            assertFalse(router.handleInbound(w2, e2, fromNodeId = "b"))
            advanceUntilIdle()

            assertEquals(listOf(frameIdOf("m1")), delivered)
            assertEquals(1, transport.sent.size)
            assertEquals(1L, metrics.frames().dropsByReason[DropReason.INGRESS_REFUSED])

            // A refused frame was never marked seen, so the custody re-serve brings it through once the bucket
            // refills — a delay, not a veto.
            now += 1_000L
            router.handleInbound(w2, e2, fromNodeId = "b")
            advanceUntilIdle()
            assertEquals(listOf(frameIdOf("m1"), frameIdOf("m2")), delivered)
        }

    @Test
    fun duplicatesAndAddressedFramesAreNotMetered() =
        runTest {
            val transport = RecordingTransport(setOf("b", "c"))
            val metrics = MeshMetrics()
            val delivered = mutableListOf<String>()
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitter = { 0L },
                    budget = IngressBudget(burst = 1, perMinute = 0),
                ) { _, env, _, _, _, _ ->
                    delivered +=
                        env.id
                }

            val (w1, e1) = frame("m1")
            router.handleInbound(w1, e1, fromNodeId = "b")
            // Every later copy of m1 is a dedup, never a token: a re-serve from the same link and an overhear
            // from another both cost nothing.
            router.handleInbound(w1, e1, fromNodeId = "b")
            router.handleInbound(w1, e1, fromNodeId = "c")
            // A DM over the exhausted link is not a room post, so it is not the meter's business.
            val (wd, ed) = frame("dm1", recipientId = "z")
            router.handleInbound(wd, ed, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(listOf(frameIdOf("m1"), frameIdOf("dm1")), delivered)
            assertEquals(null, metrics.frames().dropsByReason[DropReason.INGRESS_REFUSED])
            assertEquals(2L, metrics.frames().framesDeduped)
        }

    @Test
    fun aFrameWhoseIdIsNotCanonicalIsRefusedBeforeDeliveryRelayAndDedup() =
        runTest {
            // #178: SQLite drops a leading U+FEFF from every id Android binds, so this twin would pass the in-memory
            // dedup and then take the real frame's custody and message rows. The door refuses it first.
            val transport = RecordingTransport(setOf("b", "c"))
            val metrics = MeshMetrics()
            val delivered = mutableListOf<String>()
            val router = MeshRouter(transport, this, metrics = metrics, jitter = { 0L }) { _, env, _, _, _, _ -> delivered += env.id }
            val (wire, env) = frame("m1")
            val twin = RelayEnvelope(type = env.type, id = "\uFEFF" + env.id, senderId = "a", payload = ByteArray(0))
            val twinWire = WireEnvelope(sig = ByteArray(0), signed = WireCodec.encodeEnvelope(twin))

            assertFalse("a refused twin is not admitted", router.handleInbound(twinWire, twin, fromNodeId = "b"))
            advanceUntilIdle()
            assertEquals(emptyList<String>(), delivered)
            assertTrue("a refused frame is never relayed", transport.sent.isEmpty())
            assertEquals(1L, metrics.frames().dropsByReason[DropReason.NONCANONICAL_ID])

            // Refused, not seen: the real frame behind it is delivered and relayed as if the twin had never come, and
            // the twin is refused again, not deduplicated.
            router.handleInbound(wire, env, fromNodeId = "b")
            router.handleInbound(twinWire, twin, fromNodeId = "c")
            advanceUntilIdle()
            assertEquals(listOf(env.id), delivered)
            assertEquals(setOf("c"), transport.sent.mapNotNull { it.second?.nodeId }.toSet())
            assertEquals(2L, metrics.frames().dropsByReason[DropReason.NONCANONICAL_ID])
            assertEquals(0L, metrics.frames().framesDeduped)
        }

    /**
     * #141 finding 11: once the dedup has admitted a frame, its delivery is not the caller's to cut short. The Internet
     * plane hands a pulled frame to [MeshRouter.handleInbound] on its worker's own coroutine, and a reconcile that no
     * longer wants the relay cancels that coroutine; the frame is already seen, so the copy being delivered is the only
     * one this node takes for a SeenSet window. The radio's copy arriving after the cut must not be all that is left.
     */
    @Test
    fun aDeliveryWhoseCallerIsCancelledStillFinishes() =
        runTest {
            val parked = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            val finished = mutableListOf<String>()
            val transport = RecordingTransport(setOf("b"))
            val router =
                MeshRouter(transport, backgroundScope, jitter = { 0L }) { _, env, _, _, _, _ ->
                    parked.complete(Unit)
                    proceed.await()
                    finished += env.id
                }
            val (wire, env) = frame("m1")
            val worker = launch { router.handleInbound(wire, env, fromNodeId = "${ScopeSync.SPOOL_SOURCE_PREFIX}wss://relay.example") }
            parked.await()
            worker.cancel()
            proceed.complete(Unit)
            advanceUntilIdle()
            // The relay runs past the cut too: a spool source puts nobody in heardFrom, so "b" is its one target. It is
            // launched on backgroundScope, which advanceUntilIdle leaves waiting once the foreground is idle.
            runCurrent()
            assertEquals("the cut delivery's relay never ran", 1, transport.sent.size)
            // The radio's copy, after the cut: deduplicated, as it must be once the first delivery has run.
            router.handleInbound(wire, env, fromNodeId = "b")
            advanceUntilIdle()

            assertEquals(listOf(env.id), finished)
        }

    /** A sealed DM from [sender] to "me" under [label]'s id, signed [sig] (one byte, so two copies can differ). */
    private fun dm(
        label: String,
        sig: Byte,
        sender: String = "a",
    ): Pair<WireEnvelope, RelayEnvelope> {
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = frameIdOf(label),
                senderId = sender,
                sentAt = 0L,
                recipientId = "me",
                payload = ByteArray(0),
            )
        return WireEnvelope(ttl = DEFAULT_TTL, hops = 0, relay = true, sig = byteArrayOf(sig), signed = WireCodec.encodeEnvelope(env)) to
            env
    }

    /**
     * #347: a reopened DM stays unmarked until a copy of it opens. A repeat of the copy that failed is delivered again,
     * never marked and never relayed, and so is a fresh signature 11 minutes on, past the window a mark taken by the
     * repeat would have held. Once a copy has opened (the pipeline's settle), the next is a duplicate.
     */
    @Test
    fun aReopenedDmIsDeliveredUnmarkedUntilItSettles() =
        runTest {
            var now = 0L
            val seen = SeenSet(clock = { now })
            val metrics = MeshMetrics()
            val transport = RecordingTransport(setOf("b", "c"))
            val delivered = mutableListOf<Byte>()
            val router =
                MeshRouter(transport, this, seen = seen, metrics = metrics, jitter = { 0L }, verifyReopened = {
                    _,
                    _,
                    ->
                    true
                }) { wire, _, _, _, _, _ ->
                    delivered += wire.sig[0]
                }
            val (original, env) = dm("x", sig = 1)
            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            assertTrue("the failure reopens it", router.reopen(env.id, "a"))
            transport.sent.clear()

            // Delivered under the guard, yet not admitted: a guarded copy is not the router's to vouch for (ADR 2026-11.p76f).
            assertFalse(router.handleInbound(original, env, "c"))
            advanceUntilIdle()
            assertEquals("the repeat is delivered", listOf<Byte>(1, 1), delivered)
            assertTrue("and never relayed", transport.sent.isEmpty())
            assertEquals("nor marked", false, seen.contains(env.id))

            now += 11 * 60_000L
            val (reseal, _) = dm("x", sig = 2)
            router.handleInbound(reseal, env, "b")
            advanceUntilIdle()
            assertEquals("the second-pass re-seal is delivered", listOf<Byte>(1, 1, 2), delivered)
            assertTrue(transport.sent.isEmpty())
            assertEquals(2L, metrics.frames().framesReopenedDelivered)

            router.settle(env.id, "a")
            router.handleInbound(reseal, env, "c")
            advanceUntilIdle()
            assertEquals("once settled, a duplicate", listOf<Byte>(1, 1, 2), delivered)
            assertEquals(1L, metrics.frames().framesDeduped)
        }

    /** #347: a copy under a guarded id that fails the sender's signature, or names another sender, is dropped unmarked. */
    @Test
    fun aGuardedIdDropsACopyThatIsNotItsSendersSignedDm() =
        runTest {
            val seen = SeenSet(clock = { 0L })
            val metrics = MeshMetrics()
            val transport = RecordingTransport(setOf("b", "c"))
            val delivered = mutableListOf<Byte>()
            val router =
                MeshRouter(
                    transport,
                    this,
                    seen = seen,
                    metrics = metrics,
                    jitter = { 0L },
                    verifyReopened = { wire, _ -> wire.sig[0] != BAD_SIG },
                ) { wire, _, _, _, _, _ -> delivered += wire.sig[0] }
            val (original, env) = dm("x", sig = 1)
            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            router.reopen(env.id, "a")
            transport.sent.clear()

            val (forged, _) = dm("x", sig = BAD_SIG)
            router.handleInbound(forged, env, "c")
            val (stranger, strangerEnv) = dm("x", sig = 3, sender = "z")
            router.handleInbound(stranger, strangerEnv, "c")
            advanceUntilIdle()
            assertEquals("neither is delivered", listOf<Byte>(1), delivered)
            assertTrue("nor relayed", transport.sent.isEmpty())
            assertEquals("nor marked", false, seen.contains(env.id))
            assertEquals(2L, metrics.frames().dropsByReason[DropReason.REOPENED_UNVERIFIED])
            assertTrue("the guard stands", seen.guardFor(env.id) != null)

            val (reseal, _) = dm("x", sig = 2)
            router.handleInbound(reseal, env, "b")
            advanceUntilIdle()
            assertEquals("the sender's re-seal still gets through", listOf<Byte>(1, 2), delivered)
        }

    /**
     * #347: one signature is delivered [SeenSet.REOPEN_TRIES] times per window, then dropped as spent until the window
     * from its first try has passed; another signature always has tries of its own.
     */
    @Test
    fun aGuardedSignatureIsDeliveredThreeTimesAWindow() =
        runTest {
            var now = 0L
            val seen = SeenSet(clock = { now })
            val metrics = MeshMetrics()
            val delivered = mutableListOf<Byte>()
            val router =
                MeshRouter(RecordingTransport(setOf("b")), this, seen = seen, metrics = metrics, jitter = { 0L }, verifyReopened = {
                    _,
                    _,
                    ->
                    true
                }) {
                    wire,
                    _,
                    _,
                    _,
                    _,
                    _,
                    ->
                    delivered += wire.sig[0]
                }
            val (original, env) = dm("x", sig = 1)
            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            router.reopen(env.id, "a")

            repeat(SeenSet.REOPEN_TRIES + 1) { router.handleInbound(original, env, "b") }
            advanceUntilIdle()
            assertEquals("the first copy and three tries", 1 + SeenSet.REOPEN_TRIES, delivered.size)
            assertEquals(1L, metrics.frames().dropsByReason[DropReason.REOPENED_SPENT])
            val (fresh, _) = dm("x", sig = 2)
            router.handleInbound(fresh, env, "b")
            advanceUntilIdle()
            assertEquals("a new signature passes", 2 + SeenSet.REOPEN_TRIES, delivered.size)

            now += SeenSet.DEFAULT_TTL_MS
            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            assertEquals("a window on, the spent signature refills", 3 + SeenSet.REOPEN_TRIES, delivered.size)
            assertEquals(false, seen.contains(env.id))
        }

    /**
     * #347: guarded copies of one id take turns. Two re-seals arriving together are never opened at once: the second
     * waits for the first, and once the first has opened (settled) it reads the id as marked and dedups.
     */
    @Test
    fun guardedCopiesOfOneIdTakeTurnsAndTheSecondDedupsAfterASettle() =
        runTest {
            val seen = SeenSet(clock = { 0L })
            val metrics = MeshMetrics()
            val opening = CompletableDeferred<Unit>()
            val opened = CompletableDeferred<Unit>()
            val delivered = mutableListOf<Byte>()
            lateinit var router: MeshRouter
            router =
                MeshRouter(RecordingTransport(setOf("b")), this, seen = seen, metrics = metrics, jitter = { 0L }, verifyReopened = {
                    _,
                    _,
                    ->
                    true
                }) {
                    wire,
                    env,
                    _,
                    _,
                    _,
                    _,
                    ->
                    delivered += wire.sig[0]
                    if (wire.sig[0] == 2.toByte()) {
                        opening.complete(Unit)
                        opened.await()
                        router.settle(env.id, "a")
                    }
                }
            val (original, env) = dm("x", sig = 1)
            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            router.reopen(env.id, "a")

            val (first, _) = dm("x", sig = 2)
            val (second, _) = dm("x", sig = 3)
            val one = launch { router.handleInbound(first, env, "b") }
            opening.await()
            val two = launch { router.handleInbound(second, env, "b") }
            runCurrent()
            assertEquals("the second waits its turn", listOf<Byte>(1, 2), delivered)
            opened.complete(Unit)
            one.join()
            two.join()
            assertEquals("and dedups once the first has opened", listOf<Byte>(1, 2), delivered)
            assertEquals(1L, metrics.frames().framesDeduped)
            assertEquals(1L, metrics.frames().framesReopenedDelivered)
        }

    /** #347: a guard no copy settles lapses at [SeenSet.REOPEN_GUARD_MS], and the id is marked and deduped as before. */
    @Test
    fun aGuardNoCopySettlesLapsesAndNormalDedupResumes() =
        runTest {
            var now = 0L
            val seen = SeenSet(clock = { now })
            val metrics = MeshMetrics()
            val transport = RecordingTransport(setOf("b", "c"))
            val delivered = mutableListOf<Byte>()
            val router =
                MeshRouter(transport, this, seen = seen, metrics = metrics, jitter = { 0L }, verifyReopened = {
                    _,
                    _,
                    ->
                    true
                }) { wire, _, _, _, _, _ ->
                    delivered += wire.sig[0]
                }
            val (original, env) = dm("x", sig = 1)
            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            router.reopen(env.id, "a")
            transport.sent.clear()

            now += SeenSet.REOPEN_GUARD_MS
            router.handleInbound(original, env, "b")
            advanceUntilIdle() // the relay fires before the next copy could suppress it
            router.handleInbound(original, env, "c")
            advanceUntilIdle()
            assertEquals("the first copy past the lapse is delivered, the next deduped", listOf<Byte>(1, 1), delivered)
            assertEquals(0L, metrics.frames().framesReopenedDelivered)
            assertEquals(1L, metrics.frames().framesDeduped)
            assertTrue("marked again", seen.contains(env.id))
            assertEquals("and relayed, as any first-seen copy is", setOf("c"), transport.sent.mapNotNull { it.second?.nodeId }.toSet())
        }

    /**
     * #347, the honest variant of a full guard table: a restore whose failures outnumber it, all from one sender, evicts
     * a guard of that sender's. The evicted id is left unmarked, not marked, so nothing there can drop the second pass: a
     * stale copy of the original that arrives first is admitted, fails and reopens the id afresh, and the re-seal behind
     * it is delivered under the new guard.
     */
    @Test
    fun anEvictedGuardLeavesItsIdUnmarkedAndTheSecondPassStillGetsThrough() =
        runTest {
            val seen = SeenSet(clock = { 0L })
            val transport = RecordingTransport(setOf("b"))
            val delivered = mutableListOf<Byte>()
            lateinit var router: MeshRouter
            router =
                MeshRouter(transport, this, seen = seen, jitter = { 0L }, verifyReopened = { _, _ -> true }) { wire, env, _, _, _, _ ->
                    delivered += wire.sig[0]
                    // The pipeline's answer to a copy of the original: it fails, and reopens.
                    if (wire.sig[0] == 1.toByte()) router.reopen(env.id, "a")
                }
            // The rest of the backlog, all from the same sender, then x: its newest guard when the table fills.
            (1 until SeenSet.REOPENED_MAX).forEach {
                seen.add("backlog$it")
                seen.reopen("backlog$it", "a")
            }
            val (original, env) = dm("x", sig = 1)
            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            assertTrue("x is guarded", seen.guardFor(env.id) != null)
            seen.add("one-more")
            seen.reopen("one-more", "a")
            assertEquals("x's guard made room", null, seen.guardFor(env.id))
            assertEquals("and x is unmarked", false, seen.contains(env.id))

            router.handleInbound(original, env, "b")
            advanceUntilIdle()
            assertTrue("the stale copy re-armed the guard", seen.guardFor(env.id) != null)
            val (secondPass, _) = dm("x", sig = 2)
            router.handleInbound(secondPass, env, "b")
            advanceUntilIdle()
            assertEquals("the second pass is delivered", listOf<Byte>(1, 1, 2), delivered)
        }

    private companion object {
        /** The signature byte the guarded cases' fake verifier refuses. */
        const val BAD_SIG: Byte = 9
    }

    // ---- a group call's frames cast through a spool (ADR 2026-12.f92p) ----

    private val spoolSource = "spool:ws://relay.example/spool/v1"

    // More casts than either late-relay memo keeps (`ONE_HOP_SPENT_MAX`, `ONE_HOP_CAST_MAX`: 256 each).
    private val castFlood = 300

    // [wire] as a spool's cast delivers it: to this phone alone, flooded nowhere (`ScopeFrames.openCast`).
    private fun asCast(wire: WireEnvelope) = WireEnvelope(ttl = 0, hops = 0, relay = false, sig = wire.sig, signed = wire.signed)

    /**
     * A cast often beats Bluetooth here, and then the radio copy is a duplicate: it must still be relayed one hop and
     * handed over once, as a first copy, to what reads the radios' first copies (the walkie's radio path, the lane), or
     * members two hops out lose the chunk and the cast never stops. Spent or not, the first radio copy that verifies is
     * handed over; the first with its hop left is relayed; a copy off a spool never is.
     */
    @Test
    fun aGroupWalkieFrameCastFirstLeavesItsRadioCopyTheRelayAndAFirstCopysWorkOnce() =
        runTest {
            for (type in listOf(FrameType.GROUP_CALL, FrameType.GROUP_TALK)) {
                val transport = RecordingTransport(setOf("a", "x", "f"))
                val handed = mutableListOf<Pair<String, Boolean>>()
                val router =
                    MeshRouter(
                        transport,
                        this,
                        jitter = { 0L },
                        verifyOneHop = { _, _ -> true },
                        onRadioAfterCast = { _, _, from, _, onLink -> handed += from to onLink },
                    ) { _, _, _, _, _, _ -> }

                val (wire, env) = frame("$type-cast", ttl = 1, type = type)
                router.handleInbound(asCast(wire), env, fromNodeId = spoolSource)
                advanceUntilIdle()
                assertTrue("$type: a cast copy goes nowhere", transport.sent.isEmpty())
                router.handleInbound(wire, env, fromNodeId = "a", onLink = true)
                advanceUntilIdle()
                assertEquals(type, listOf("x", "f"), sentTo(transport, "$type-cast"))
                assertEquals(type, listOf("a" to true), handed)
                router.handleInbound(wire.relayed(), env, fromNodeId = "x", onLink = true)
                advanceUntilIdle()
                assertEquals("$type: handed over once", 1, handed.size)

                // A neighbour's relay comes before the speaker's own: it is handed over, and the speaker's is relayed.
                val (late, lateEnv) = frame("$type-cast-late", ttl = 1, type = type)
                router.handleInbound(asCast(late), lateEnv, fromNodeId = spoolSource)
                router.handleInbound(late.relayed(), lateEnv, fromNodeId = "x", onLink = true)
                advanceUntilIdle()
                assertEquals(type, "x" to true, handed.last())
                assertTrue(type, sentTo(transport, "$type-cast-late").isEmpty())
                router.handleInbound(late, lateEnv, fromNodeId = "a", onLink = true)
                advanceUntilIdle()
                assertEquals(type, listOf("f"), sentTo(transport, "$type-cast-late"))
                assertEquals("$type: still handed over once", 2, handed.size)
            }
        }

    /**
     * The cast copy's delivery decrypts and may take a while; a radio copy that comes meanwhile must find the relay armed
     * already (the lab, 2026-12-03: one chunk in twelve was lost to a member two hops out).
     */
    @Test
    fun aRadioCopyThatComesWhileTheCastCopyIsStillBeingDeliveredIsRelayed() =
        runTest {
            val transport = RecordingTransport(setOf("a", "x", "f"))
            val delivering = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            val router =
                MeshRouter(transport, this, jitter = { 0L }, verifyOneHop = { _, _ -> true }) { _, _, from, _, _, _ ->
                    if (from == spoolSource) {
                        delivering.complete(Unit)
                        released.await()
                    }
                }
            val (wire, env) = frame("cast-slow", ttl = 1, type = FrameType.GROUP_TALK)
            val cast = launch { router.handleInbound(asCast(wire), env, fromNodeId = spoolSource) }
            delivering.await()
            router.handleInbound(wire, env, fromNodeId = "a", onLink = true)
            released.complete(Unit)
            cast.join()
            advanceUntilIdle()
            assertEquals(listOf("x", "f"), sentTo(transport, "cast-slow"))
        }

    /** Casts fill a memo of their own: a far member's bursts never push out the late relay a neighbour's copy armed. */
    @Test
    fun castFirstFramesNeverPushALinkSpentLateRelayOut() =
        runTest {
            val transport = RecordingTransport(setOf("a", "x", "f"))
            val router =
                MeshRouter(
                    transport,
                    this,
                    jitter = { 0L },
                    verifyOneHop = { _, _ -> true },
                    // Room for the whole flood at the meter, so every cast reaches the memo.
                    castWalkieBudget = IngressBudget(castFlood, castFlood, { 0L }) { IngressBudget.isGroupWalkie(it) },
                ) { _, _, _, _, _, _ -> }
            val (late, lateEnv) = frame("spent-first", ttl = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(late.relayed(), lateEnv, fromNodeId = "x", onLink = true)
            repeat(castFlood) { i ->
                val (cast, castEnv) = frame("cast-$i", ttl = 1, type = FrameType.GROUP_TALK)
                router.handleInbound(asCast(cast), castEnv, fromNodeId = spoolSource)
            }
            router.handleInbound(late, lateEnv, fromNodeId = "a", onLink = true)
            advanceUntilIdle()
            assertEquals(listOf("f"), sentTo(transport, "spent-first"))
        }

    @Test
    fun aRadioCopyBehindACastIsHandedOverAndRelayedOnlyOnceItVerifies() =
        runTest {
            val metrics = MeshMetrics()
            val transport = RecordingTransport(setOf("a", "x", "f"))
            val handed = mutableListOf<String>()
            val forged = byteArrayOf(1)
            val router =
                MeshRouter(
                    transport,
                    this,
                    metrics = metrics,
                    jitter = { 0L },
                    verifyOneHop = { wire, _ -> !wire.sig.contentEquals(forged) },
                    onRadioAfterCast = { _, _, from, _, _ -> handed += from },
                ) { _, _, _, _, _, _ -> }

            val (wire, env) = frame("cast-forged", ttl = 1, type = FrameType.GROUP_TALK)
            router.handleInbound(asCast(wire), env, fromNodeId = spoolSource)
            router.handleInbound(WireEnvelope(ttl = 1, hops = 0, sig = forged, signed = wire.signed), env, fromNodeId = "x", onLink = true)
            advanceUntilIdle()
            assertTrue(handed.isEmpty())
            assertTrue(transport.sent.isEmpty())
            assertEquals(1L, metrics.frames().dropsByReason[DropReason.ONE_HOP_UNVERIFIED])
            router.handleInbound(wire, env, fromNodeId = "a", onLink = true)
            advanceUntilIdle()
            assertEquals(listOf("a"), handed)
            assertEquals(listOf("x", "f"), sentTo(transport, "cast-forged"))
        }

    /**
     * A spool's casts are metered per (spool, sender) in a meter of their own: one member talking at the burst's limit
     * never silences another on the same spool, and never spends a radio link's tokens.
     */
    @Test
    fun aSpoolsGroupWalkieCastsAreMeteredPerSenderApartFromTheRadios() =
        runTest {
            val metrics = MeshMetrics()
            val delivered = mutableListOf<String>()
            val router =
                MeshRouter(
                    RecordingTransport(setOf("a")),
                    this,
                    metrics = metrics,
                    jitter = { 0L },
                    // A stopped clock, so no token comes back while the burst is spent.
                    walkieBudget = IngressBudget.groupWalkie(clock = { 0L }),
                    castWalkieBudget = IngressBudget.groupWalkie(clock = { 0L }),
                ) { _, env, _, _, _, _ -> delivered += env.id }

            fun cast(
                label: String,
                sender: String,
            ): Pair<WireEnvelope, RelayEnvelope> {
                val env =
                    RelayEnvelope(
                        type = FrameType.GROUP_TALK,
                        id = frameIdOf(label),
                        senderId = sender,
                        sentAt = 0L,
                        payload = ByteArray(0),
                    )
                return WireEnvelope(ttl = 0, hops = 0, relay = false, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env)) to env
            }
            repeat(IngressBudget.GROUP_WALKIE_BURST + 1) { i ->
                val (wire, env) = cast("talker-$i", "talker")
                router.handleInbound(wire, env, fromNodeId = spoolSource)
            }
            assertEquals(IngressBudget.GROUP_WALKIE_BURST, delivered.size)
            assertEquals(1L, metrics.frames().dropsByReason[DropReason.INGRESS_REFUSED])
            val (other, otherEnv) = cast("other-0", "other")
            assertTrue(router.handleInbound(other, otherEnv, fromNodeId = spoolSource))
            val (radio, radioEnv) = frame("radio-0", ttl = 1, type = FrameType.GROUP_TALK)
            assertTrue(router.handleInbound(radio, radioEnv, fromNodeId = "a", onLink = true))
        }
}
