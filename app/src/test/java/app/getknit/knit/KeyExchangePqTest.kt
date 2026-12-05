package app.getknit.knit

import app.getknit.knit.mesh.FakeLoopTransport
import app.getknit.knit.mesh.InboundFrame
import app.getknit.knit.mesh.KeyExchange
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.Peer
import app.getknit.knit.mesh.PqAnswerGate
import app.getknit.knit.mesh.StoredPqKeys
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.KeyReqContent
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [KeyExchange]'s post-quantum asks and answers (ADR 2026-11.d97g, the pqxdh contract §5) on the JVM with
 * [FakeLoopTransport], as [KeyExchangeTest] does for the profile. Every node runs on one injected clock and an unconfined
 * dispatcher, so a send has reached its neighbour's collector, and its answer has come back, before the call returns.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyExchangePqTest {
    private var clock = 0L

    /** A node: what it wants, which of its neighbours carry `CAP_PQ`, the `pqkeys` frames it holds, and every frame in. */
    private class Node(
        val id: String,
        scope: CoroutineScope,
        clock: () -> Long,
        maxMissing: Int = 256,
        maxPqAsks: Int = 256,
        gate: PqAnswerGate = PqAnswerGate(),
        val profiles: Map<String, WireEnvelope> = emptyMap(),
    ) {
        val transport = FakeLoopTransport(id)
        val received = CopyOnWriteArrayList<InboundFrame>()
        var pqOn = true
        var wants: List<PqWant> = emptyList()
        val capable = HashSet<String>()
        val accepts = HashSet<String>()
        val stored = HashMap<String, StoredPqKeys>()
        val storeReads = CopyOnWriteArrayList<String>()
        val metrics = MeshMetrics()
        val exchange =
            KeyExchange(
                transport = transport,
                selfId = { id },
                signRaw = { byteArrayOf(SIG_MARKER) },
                now = clock,
                metrics = metrics,
                maxMissing = maxMissing,
                storedProfile = { profiles[it] },
                pqOn = { pqOn },
                pqWants = { wants },
                pqCapable = { it in capable },
                storedPqKeys = {
                    storeReads += it
                    stored[it]
                },
                maxPqAsks = maxPqAsks,
                pqAnswers = gate,
                acceptsPeer = { it in accepts },
            )

        init {
            scope.launch {
                transport.inbound.collect { frame ->
                    received.add(frame)
                    if (frame.envelope.type == FrameType.KEY_REQ) {
                        val req = WireCodec.decodePayload<KeyReqContent>(frame.envelope.payload)!!
                        exchange.onRequest(req.nodeIds, req.pq, frame.fromNodeId)
                    }
                }
            }
        }

        fun asks(): List<KeyReqContent> =
            received.filter { it.envelope.type == FrameType.KEY_REQ }.map { WireCodec.decodePayload<KeyReqContent>(it.envelope.payload)!! }

        fun pqAsked(): List<PqWant> = asks().flatMap { it.pq.orEmpty() }

        fun pqFrames(): List<InboundFrame> = received.filter { it.envelope.type == FrameType.PQKEYS }
    }

    private fun CoroutineScope.node(
        id: String,
        maxMissing: Int = 256,
        maxPqAsks: Int = 256,
        gate: PqAnswerGate = PqAnswerGate(),
        profiles: Map<String, WireEnvelope> = emptyMap(),
    ) = Node(id, this, { clock }, maxMissing, maxPqAsks, gate, profiles)

    @Test
    fun theLinkedAuthorIsAskedAfterTheGraceAndAnswersItsOwnIdByteForByte() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val a = backgroundScope.node(A)
            val h = backgroundScope.node("h")
            r.transport.connect(a.transport)
            r.transport.connect(h.transport)
            r.capable += listOf(A, "h")
            val frame = pqFrame(A, 5)
            a.stored[A] = StoredPqKeys(frame, 5)
            r.wants = listOf(PqWant(A, 5))

            r.exchange.onPqTick() // first sight: the flood beside the `pqv` gets its grace
            clock = GRACE_MS - 1
            r.exchange.onPqTick()
            assertEquals("nothing is asked before the grace", 0, a.asks().size + h.asks().size)

            clock = GRACE_MS
            r.exchange.onPqTick()

            assertEquals("the linked author alone is asked", listOf(PqWant(A, 5)), a.pqAsked())
            assertEquals(0, h.asks().size)
            val ask = a.asks().single()
            assertEquals("nodeIds is still written, empty", emptyList<String>(), ask.nodeIds)
            val got = r.pqFrames().single()
            assertFalse("an answer is never flooded", got.wire.relay)
            assertArrayEquals(frame.signed, got.wire.signed)
            assertArrayEquals(frame.sig, got.wire.sig)
            assertEquals(1L, a.metrics.keys().keysServed)
        }

    @Test
    fun aHolderBelowTheWantedVersionSendsNothingAndAsksNobody() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val h = backgroundScope.node("h")
            val x = backgroundScope.node("x")
            r.transport.connect(h.transport)
            h.transport.connect(x.transport)
            h.capable += "x"
            h.stored[A] = StoredPqKeys(pqFrame(A, 4), 4)

            h.exchange.onRequest(emptyList(), listOf(PqWant(A, 5)), "r")
            h.exchange.onRequest(emptyList(), listOf(PqWant(A, 3)), "r") // the barrier: a want it can answer

            assertEquals("only the answerable want was served", 1, r.pqFrames().size)
            assertEquals("a pq ask is never forwarded", 0, x.asks().size)
            assertEquals("and records nothing", 0, h.exchange.pqAskCount())
        }

    @Test
    fun aFrameOverTheCapIsNeverServed() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val h = backgroundScope.node("h")
            r.transport.connect(h.transport)
            h.stored[A] = StoredPqKeys(pqFrame(A, 5, signedBytes = PqKeysContent.MAX_SIGNED_BYTES + 1), 5)
            h.stored[B] = StoredPqKeys(pqFrame(B, 5, signedBytes = PqKeysContent.MAX_SIGNED_BYTES), 5)

            h.exchange.onRequest(emptyList(), listOf(PqWant(A, 1), PqWant(B, 1)), "r")

            assertEquals(listOf(B), r.pqFrames().map { it.envelope.senderId })
        }

    @Test
    fun anAskCarriesAtMost32WantsAndAnAnswerReadsAtMost32() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val h = backgroundScope.node("h")
            r.transport.connect(h.transport)
            r.capable += "h"
            val authors = (1..40).map { "author$it" }
            r.wants = authors.map { PqWant(it, 1) }

            r.exchange.onPqTick()
            clock = GRACE_MS
            r.exchange.onPqTick()

            assertTrue("each ask within the cap", h.asks().all { it.pq!!.size <= 32 })
            assertEquals("every want asked once across the asks", authors.toSet(), h.pqAsked().map { it.n }.toSet())
            assertEquals(40, h.pqAsked().size)

            val holder = backgroundScope.node("holder")
            val asker = backgroundScope.node("asker")
            holder.transport.connect(asker.transport)
            authors.forEach { holder.stored[it] = StoredPqKeys(pqFrame(it, 1), 1) }
            holder.exchange.onRequest(emptyList(), authors.map { PqWant(it, 1) }, "asker")
            assertEquals("a reader takes the first 32", authors.take(32), asker.pqFrames().map { it.envelope.senderId })
        }

    @Test
    fun theServeMemoStopsTheSameFrameToTheSameAskerInsideItsWindow() =
        runTest(UnconfinedTestDispatcher()) {
            val h = backgroundScope.node("h", gate = PqAnswerGate(memoMs = 1_000))
            val r = backgroundScope.node("r")
            val s = backgroundScope.node("s")
            h.transport.connect(r.transport)
            h.transport.connect(s.transport)
            h.stored[A] = StoredPqKeys(pqFrame(A, 5), 5)
            val want = listOf(PqWant(A, 5))

            h.exchange.onRequest(emptyList(), want, "r")
            h.exchange.onRequest(emptyList(), want, "r")
            h.exchange.onRequest(emptyList(), want, "s") // another asker is not held by r's memo
            assertEquals(1, r.pqFrames().size)
            assertEquals(1, s.pqFrames().size)

            clock = 1_000
            h.exchange.onRequest(emptyList(), want, "r")
            assertEquals("past the window it goes again", 2, r.pqFrames().size)
        }

    @Test
    fun thePerAskerBudgetStopsARepeatAskerAndRefills() =
        runTest(UnconfinedTestDispatcher()) {
            val frames = (1..6).map { pqFrame("author$it", 1) }
            val cost = frames.first().let { it.signed.size + it.sig.size }.toLong()
            val h =
                backgroundScope.node(
                    "h",
                    gate = PqAnswerGate(burstBytes = 3 * cost, globalBurstBytes = 100 * cost, refillWindowMs = 3_000),
                )
            val r = backgroundScope.node("r")
            val s = backgroundScope.node("s")
            h.transport.connect(r.transport)
            h.transport.connect(s.transport)
            frames.forEachIndexed { i, f -> h.stored["author${i + 1}"] = StoredPqKeys(f, 1) }
            val all = (1..6).map { PqWant("author$it", 1) }

            h.exchange.onRequest(emptyList(), all, "r")
            assertEquals(
                "three frames' worth, then nothing",
                listOf("author1", "author2", "author3"),
                r.pqFrames().map { it.envelope.senderId },
            )
            h.exchange.onRequest(emptyList(), all, "r")
            assertEquals("a repeat asker buys nothing more", 3, r.pqFrames().size)
            h.exchange.onRequest(emptyList(), all, "s")
            assertEquals("another asker has its own budget", 3, s.pqFrames().size)

            clock = 1_000 // a third of the window: one frame's worth back
            h.exchange.onRequest(emptyList(), all, "r")
            assertEquals(listOf("author4"), r.pqFrames().drop(3).map { it.envelope.senderId })
        }

    @Test
    fun theOverallBudgetBoundsACrowdOfFreshIdentities() =
        runTest(UnconfinedTestDispatcher()) {
            val frame = pqFrame(A, 5)
            val cost = (frame.signed.size + frame.sig.size).toLong()
            val h = backgroundScope.node("h", gate = PqAnswerGate(burstBytes = 10 * cost, globalBurstBytes = 2 * cost))
            val askers = (1..3).map { backgroundScope.node("sybil$it") }
            askers.forEach { h.transport.connect(it.transport) }
            h.stored[A] = StoredPqKeys(frame, 5)

            askers.forEach { h.exchange.onRequest(emptyList(), listOf(PqWant(A, 5)), it.id) }

            assertEquals(listOf(1, 1, 0), askers.map { it.pqFrames().size })
        }

    @Test
    fun aCrowdThatDrainsTheAuthorsOverallBudgetStarvesNeitherAKeptAskerNorAnUnkeptOne() =
        runTest(UnconfinedTestDispatcher()) {
            val frame = pqFrame(A, 5)
            val cost = (frame.signed.size + frame.sig.size).toLong()
            // A refill far slower than the test, so the drained overall bucket stays drained throughout.
            val gate = PqAnswerGate(burstBytes = 2 * cost, globalBurstBytes = 4 * cost, refillWindowMs = 1_000 * 60_000L)
            val a = backgroundScope.node(A, gate = gate)
            a.stored[A] = StoredPqKeys(frame, 5)
            val sybils = (1..4).map { backgroundScope.node("sybil$it") }
            sybils.forEach { a.transport.connect(it.transport) }
            sybils.forEach { a.exchange.onRequest(emptyList(), listOf(PqWant(A, 5)), it.id) }
            assertEquals("four fresh keys drain the overall bucket", listOf(1, 1, 1, 1), sybils.map { it.pqFrames().size })

            val kept = backgroundScope.node("kept")
            a.transport.connect(kept.transport)
            a.accepts += "kept"
            a.exchange.onRequest(emptyList(), listOf(PqWant(A, 5)), "kept")
            assertEquals("a peer the author keeps is still answered", 1, kept.pqFrames().size)

            // An asker the author doesn't keep: linked to it, and to a CAP_PQ neighbour that holds the frame.
            val u = backgroundScope.node("u")
            val h = backgroundScope.node("h")
            u.transport.connect(a.transport)
            u.transport.connect(h.transport)
            u.capable += listOf(A, "h")
            h.stored[A] = StoredPqKeys(frame, 5)
            u.wants = listOf(PqWant(A, 5))
            u.exchange.onPqTick()
            clock = GRACE_MS
            u.exchange.onPqTick()
            clock += COOLDOWN_MS
            u.exchange.onPqTick()
            assertEquals("the author alone, twice", listOf(2, 0), listOf(a.asks().size, h.asks().size))
            assertEquals("and unanswered", 0, u.pqFrames().size)

            clock += 2 * COOLDOWN_MS
            u.exchange.onPqTick()
            assertEquals("the CAP_PQ neighbour joins", 1, h.asks().size)
            assertEquals(2, a.asks().size)
            assertEquals("and answers", 1, u.pqFrames().size)
        }

    @Test
    fun aLinkThatDropsAndReturnsInsideARoundIsNotAskedAgain() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val holders = (1..2).map { backgroundScope.node("h$it") }
            holders.forEach { r.transport.connect(it.transport) }
            r.capable += holders.map { it.id }
            r.wants = listOf(PqWant(A, 5))
            r.exchange.onPqTick()
            clock = GRACE_MS
            r.exchange.onPqTick()
            val asked = holders.single { it.asks().isNotEmpty() }
            val other = holders.single { it !== asked }

            r.transport.disconnect(asked.transport)
            clock += 1_000
            r.exchange.onPqTick() // a pass while it is gone, inside the cooldown
            r.transport.connect(asked.transport)
            r.exchange.onNeighborAdded(Peer(asked.id))
            r.transport.disconnect(other.transport)
            r.transport.connect(other.transport)
            r.exchange.onNeighborAdded(Peer(other.id)) // the barrier: a candidate not yet asked is

            assertEquals("still asked this round", 1, asked.asks().size)
            assertEquals(1, other.asks().size)
        }

    @Test
    fun pastTheCapTheWantsAlreadyHeldKeepTheirPlaceAndTheirGrace() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r", maxPqAsks = 2)
            val h = backgroundScope.node("h")
            r.transport.connect(h.transport)
            r.capable += "h"
            r.wants = listOf(PqWant("a1", 1), PqWant("a2", 1))
            r.exchange.onPqTick()

            clock = GRACE_MS
            r.wants = listOf(PqWant("new", 1), PqWant("a2", 1), PqWant("a1", 1)) // a new want first, the order moved
            r.exchange.onPqTick()

            assertEquals(setOf("a1", "a2"), h.pqAsked().map { it.n }.toSet())
            assertEquals(2, h.pqAsked().size)
            assertEquals(2, r.exchange.pqAskCount())
        }

    @Test
    fun withTheAuthorUnlinkedOneCapableNeighbourIsAskedThenTheAskWidens() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val holders = (1..3).map { backgroundScope.node("h$it") }
            val old = backgroundScope.node("old") // a neighbour whose profile lacks CAP_PQ
            holders.forEach { r.transport.connect(it.transport) }
            r.transport.connect(old.transport)
            r.capable += holders.map { it.id }
            r.wants = listOf(PqWant(A, 5))

            r.exchange.onPqTick()
            clock = GRACE_MS
            r.exchange.onPqTick()
            assertEquals("one capable neighbour", 1, holders.count { it.asks().isNotEmpty() })

            clock += COOLDOWN_MS - 1
            r.exchange.onPqTick()
            assertEquals("nothing more inside the cooldown", 1, holders.sumOf { it.asks().size })

            clock += 1
            r.exchange.onPqTick()
            assertEquals("unanswered, the ask widens to the two not yet asked", listOf(1, 1, 1), holders.map { it.asks().size })
            assertEquals("a neighbour without the bit is never asked", 0, old.asks().size)
        }

    @Test
    fun aLinkUpAsksANewCandidateAtOnceButAReplacedLinkWaitsOutTheCooldown() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val h = backgroundScope.node("h")
            val a = backgroundScope.node(A)
            r.transport.connect(h.transport)
            r.capable += "h"
            r.wants = listOf(PqWant(A, 5))
            r.exchange.onPqTick()
            clock = GRACE_MS
            r.exchange.onPqTick()
            assertEquals(1, h.asks().size)

            clock += 1_000 // well inside the cooldown
            r.exchange.onNeighborAdded(Peer("h")) // the same holder on a replaced link
            assertEquals("asked this round already", 1, h.asks().size)

            r.transport.connect(a.transport)
            r.exchange.onNeighborAdded(Peer(A))
            assertEquals("the author, linked now, is asked at once", listOf(PqWant(A, 5)), a.pqAsked())
        }

    @Test
    fun nothingIsAskedWhilePostQuantumIsOffAndTheGraceRestartsWhenItIsOn() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val a = backgroundScope.node(A)
            r.transport.connect(a.transport)
            r.wants = listOf(PqWant(A, 5))
            r.exchange.onPqTick()

            r.pqOn = false
            clock = GRACE_MS
            r.exchange.onPqTick()
            r.exchange.retryMissing()
            r.exchange.onNeighborAdded(Peer(A))
            assertEquals(0, a.asks().size)

            r.pqOn = true
            r.exchange.onPqTick() // first sight again
            assertEquals(0, a.asks().size)
            clock += GRACE_MS
            r.exchange.retryMissing() // heal re-reads the wants too
            assertEquals(1, a.asks().size)
        }

    @Test
    fun aPinAtOrAboveTheWantedVersionEndsTheAsksAndCountsARecovery() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r")
            val a = backgroundScope.node(A)
            r.transport.connect(a.transport)
            r.wants = listOf(PqWant(A, 5))
            r.exchange.onPqTick()
            clock = GRACE_MS
            r.exchange.onPqTick()
            assertEquals(1, a.asks().size)

            r.exchange.onPqKeysPinned(A, 4) // older than wanted: the ask stands
            clock += COOLDOWN_MS
            r.exchange.onPqTick()
            assertEquals(2, a.asks().size)
            assertEquals(0L, r.metrics.keys().keysRecovered)

            r.exchange.onPqKeysPinned(A, 5)
            assertEquals(1L, r.metrics.keys().keysRecovered)
            assertEquals(0, r.exchange.pqAskCount())
            r.wants = emptyList() // the caller's want set no longer names it
            clock += 10 * COOLDOWN_MS
            r.exchange.onPqTick()
            assertEquals(2, a.asks().size)
        }

    @Test
    fun postQuantumWantsNeverEvictAProfileWant() =
        runTest(UnconfinedTestDispatcher()) {
            val r = backgroundScope.node("r", maxMissing = 2, maxPqAsks = 4)
            val n = backgroundScope.node("n")
            r.exchange.want("p1") // no neighbours yet: remembered as missing
            r.wants = (1..300).map { PqWant("author$it", 1) }
            r.exchange.onPqTick()
            // The clock stays inside the profile cooldown: n, lacking p1 too, asks r back, and r must not re-ask n.
            assertEquals("the post-quantum table holds its own bound", 4, r.exchange.pqAskCount())

            r.transport.connect(n.transport)
            r.exchange.onNeighborAdded(Peer("n"))

            assertEquals(listOf("p1"), n.asks().flatMap { it.nodeIds })
        }

    @Test
    fun anOldShapeRequestIsAnsweredExactlyAsBefore() =
        runTest(UnconfinedTestDispatcher()) {
            val profile = profileWire(A)
            val h = backgroundScope.node("h", profiles = mapOf(A to profile))
            val r = backgroundScope.node("r")
            h.transport.connect(r.transport)
            h.stored[A] = StoredPqKeys(pqFrame(A, 5), 5)
            val old = WireCodec.decodePayload<KeyReqContent>(WireCodec.encodePayload(KeyReqContent(listOf(A, "h"))))!!

            h.exchange.onRequest(old.nodeIds, old.pq, "r")

            assertEquals(null, old.pq)
            assertEquals("the profile alone, and our own id skipped", listOf(FrameType.PROFILE), r.received.map { it.envelope.type })
            assertEquals("the post-quantum store is not read", emptyList<String>(), h.storeReads)
        }

    @Test
    fun theKeyAheadOfABacklogStaysTheProfile() =
        runTest(UnconfinedTestDispatcher()) {
            val h = backgroundScope.node("h")
            h.stored[A] = StoredPqKeys(pqFrame(A, 5), 5)

            assertEquals(null, h.exchange.keyFor(A))
            assertEquals(emptyList<String>(), h.storeReads)
        }

    /** A `pqkeys` frame from [author] as a holder keeps it, its `signed` padded to [signedBytes] when given. */
    private fun pqFrame(
        author: String,
        version: Long,
        signedBytes: Int? = null,
    ): WireEnvelope {
        fun signed(pad: Int) =
            WireCodec.encodeEnvelope(
                RelayEnvelope(type = FrameType.PQKEYS, id = FrameId.new(), senderId = author, sentAt = version, payload = ByteArray(pad)),
            )
        val bytes =
            if (signedBytes == null) {
                signed(PAYLOAD_BYTES)
            } else {
                // CBOR's length prefix moves with the payload's size: step the pad until the frame is exactly the size.
                generateSequence(signedBytes - (signed(0).size)) { it - 1 }.map { signed(it) }.first { it.size <= signedBytes }.also {
                    check(it.size == signedBytes) { "pad ${it.size} != $signedBytes" }
                }
            }
        return WireEnvelope(relay = true, sig = ByteArray(64) { 3 }, signed = bytes)
    }

    private fun profileWire(nodeId: String): WireEnvelope {
        val env =
            RelayEnvelope(
                type = FrameType.PROFILE,
                id = FrameId.profileId(nodeId, 0L),
                senderId = nodeId,
                payload = WireCodec.encodePayload(ProfileContent(name = nodeId, status = "", pubKey = "K")),
            )
        return WireEnvelope(relay = false, sig = byteArrayOf(9), signed = WireCodec.encodeEnvelope(env))
    }

    private companion object {
        const val SIG_MARKER: Byte = 0x5A

        // KeyExchange's defaults, from the contract and today's profile cooldown: the first ask a minute after first
        // sight, the second thirty seconds after the first.
        const val GRACE_MS = 60_000L
        const val COOLDOWN_MS = 30_000L

        const val PAYLOAD_BYTES = 200
        const val A = "authorA"
        const val B = "authorB"
    }
}
