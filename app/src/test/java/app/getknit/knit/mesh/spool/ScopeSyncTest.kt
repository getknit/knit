package app.getknit.knit.mesh.spool

import app.getknit.knit.data.crypto.PqSpoolWrapper
import app.getknit.knit.data.crypto.PublishedPqKeys
import app.getknit.knit.fieldlog.FieldEvent
import app.getknit.knit.fieldlog.FieldRecorder
import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.ForwardStore
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.PRESENCE_FRESH_MS
import app.getknit.knit.mesh.SPOOL_COVER_MS
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.TypingContent
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.protocol.frameIdOf
import app.getknit.knit.mesh.sha256Hex
import com.google.crypto.tink.subtle.X25519
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * The plane end to end, two members over one in-process spool: §9.1's bidirectional heal, §9.3's
 * invalid-set quarantine, §9.2's outward dead-on-arrival guard, and §9.4's bridge into mesh delivery.
 *
 * This is the correctness oracle for the milestone — the device bench proves the socket, this proves
 * the protocol. Virtual time is stepped rather than drained (`advanceUntilIdle` would never return: the
 * supervisor, the per-spool worker and the tick loop are all deliberately infinite).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass") // cohesive single-SUT suite over one shared member()/pump() harness, as InboundPipelineTest
class ScopeSyncTest {
    private val alice = "aaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val bob = "bbbbbbbbbbbbbbbbbbbbbbbbbe"
    private val carol = "ccccccccccccccccccccccccce"

    /** A frame id the spool door admits ([FrameId.admits]), named by a label. */
    private fun fid(label: String) = frameIdOf(label)

    private val pairwiseRoot = ByteArray(32) { it.toByte() }
    private val groupRoot = ByteArray(32) { (it + 30).toByte() }
    private val now = 1_000L

    // A drain long enough to run well past the reference push bucket's burst of forty.
    private val drain = 400

    // An hour's LISTs on one scope: the tick's, and a few more per reconnect.
    private val roundsInAnHour = 120

    // Ten minutes' LISTs on a settled scope: the tick's, and a few more.
    private val roundsInTenMinutes = 20

    /** A frame's age in the band: past mesh custody's 24 h TTL, inside a DM scope's 48 h. */
    private val bandAgeMs = 25 * 60 * 60_000L
    private val url = "ws://spool.test/spool/v1"

    private class Member(
        val custody: FakeCustody,
        val sync: ScopeSync,
        val metrics: MeshMetrics,
        val delivered: MutableList<RelayEnvelope>,
        val blobs: FakeBlobs,
        val obtained: MutableList<String>,
        // The wire each delivery came in, beside [delivered]: what a cast's delivery wrapper is checked on.
        val wires: MutableList<WireEnvelope> = mutableListOf(),
    )

    /** The local content-addressed store, in memory. Content-addressed, so a save is write-once. */
    private class FakeBlobs(
        vararg initial: Pair<String, ByteArray>,
    ) : ScopeBlobs {
        val stored = LinkedHashMap<String, ByteArray>().apply { putAll(initial) }
        val mimes = LinkedHashMap<String, String>()

        /** What this member's own screening refused, bytes dropped (#109). */
        val refused = mutableSetOf<String>()

        override suspend fun has(aHash: String): Boolean = aHash in stored

        override suspend fun refused(aHash: String): Boolean = aHash in refused

        /** The conversations this member holds as message requests not accepted yet (#282): every attachment in them waits. */
        val requests = mutableSetOf<String>()

        override suspend fun accepted(conversationId: String): Boolean = conversationId !in requests

        override suspend fun held(
            aHash: String,
            conversationId: String,
        ): Boolean = conversationId in requests

        override suspend fun bytes(aHash: String): ByteArray? = stored[aHash]

        override suspend fun save(
            aHash: String,
            mime: String,
            bytes: ByteArray,
        ) {
            stored[aHash] = bytes
            mimes[aHash] = mime
        }
    }

    @Suppress("LongMethod") // one argument per ScopeSync seam, threaded once
    private fun TestScope.member(
        spool: FakeSpool,
        self: String,
        peer: String,
        custody: FakeCustody = FakeCustody(),
        carryGate: suspend (WireEnvelope, RelayEnvelope) -> Boolean = { _, _ -> true },
        groups: List<GroupScopeRoots> = emptyList(),
        // [groups] read live instead, so a test can drop a group mid-run.
        groupsLive: (() -> List<GroupScopeRoots>)? = null,
        blobs: FakeBlobs = FakeBlobs(),
        deferAttachment: suspend (Scope, ScopeAttachments.Ref) -> Boolean = { _, _ -> false },
        provedAttachment: suspend (Scope, ScopeAttachments.Ref) -> Boolean = { _, _ -> false },
        holdsForProof: suspend (Scope, ScopeAttachments.Ref) -> Boolean = { _, _ -> false },
        // The confirmed-session roots (a DM scope per entry) and the intro driver's pair-scope inputs
        // (spec §3.5), both read live so a test can move a peer between them mid-run.
        roots: () -> List<ScopeRoots> = { listOf(ScopeRoots(peer, pairwiseRoot)) },
        pairs: () -> List<PairScopeRoots> = { emptyList() },
        // This member's own wall clock. Only the per-scope presence stamp reads it against a frame's
        // `sentAt`, so running one member late is how a test makes an arriving frame look like a backlog
        // pull without moving the fixture's `now` under every other assertion.
        clock: () -> Long = { now },
        // What the member dials — the spool itself, or a wrapper that watches the dials and closes.
        dialer: SpoolDialer = spool,
        // The present-set callback (ADR 2026-09.y5f3); the default drops it, as every earlier test did.
        presence: (Set<String>) -> Unit = {},
        // The relays this member dials, and the tickets it holds for them (VOICE_CALLS.md §2.6);
        // [liveUrls] reads the list live instead, so a test can switch the relays off mid-run.
        urls: List<String> = listOf(url),
        liveUrls: () -> List<String> = { urls },
        tickets: SpoolTickets? = null,
        log: (String) -> Unit = {},
        // The refresher's wake for an upload locked for want of a ticket (C-7.6-27 amended).
        onUploadWanted: (String) -> Unit = {},
        field: FieldRecorder = FieldRecorder.NONE,
        // Where each scope lives (ADR 2026-10.8kfx); null, as before homes, puts every scope at every relay.
        placement: () -> ScopePlacement? = { null },
        onRelaysChanged: (Set<String>) -> Unit = {},
        onTurnHosts: (List<String>) -> Unit = {},
        // The peer-written blobs this phone uploaded (ADR 2026-11.b9q8); a [MemoryUploadLedger] shared by two members
        // stands in for one phone across a restart.
        uploads: SpoolUploadLedger = SpoolUploadLedger.None,
        // §9.6's accounted set across a restart; a [MemoryAccountedLedger] shared by two members is one phone's database.
        accountedLedger: SpoolAccountedLedger = SpoolAccountedLedger.None,
        // `InboundPipeline.mayOpenLater`: whether a delivered frame's open failed in a way later state may cure.
        openLater: (String) -> Boolean = { false },
        // Whether the router admits a delivered copy (`MeshRouter.handleInbound`'s answer); false is its dedup dropping it.
        admitted: (RelayEnvelope) -> Boolean = { true },
        // Whether a copy the router didn't admit was one it couldn't hand to the sealed-again test (its queue full), and
        // whether that test would take the copy (`InboundPipeline.sealedAgainCandidate`).
        untested: suspend (RelayEnvelope) -> Boolean = { false },
        sealedAgainCandidate: suspend (RelayEnvelope) -> Boolean = { true },
        // How many copies the router's seen-copy queue has room for (`MeshManager.seenCopyRoom`).
        seenCopyRoom: () -> Int = { Int.MAX_VALUE },
        // A group mesh call's casts (ADR 2026-12.f92p), and whether the call layer wants a chunk (groupId, sender).
        groupCasts: Boolean = false,
        groupTalkWanted: (String, String) -> Boolean = { _, _ -> true },
        // Our own `pqkeys` for a round's TTL ([OwnPq.keys]), and whose pinned profile carries `CAP_PQ` (the pqxdh contract §5).
        ownPqKeys: suspend (Long) -> CarriedFrame? = { null },
        pqCapable: suspend (String) -> Boolean = { false },
        // Which held re-seals' DMs have a ticked row, the scope the peer's current root derives (C-4.4-19), and whether a
        // frame id has a message row (C-9.6-5).
        ackedAmong: suspend (String, Set<String>) -> Set<String> = { _, _ -> emptySet() },
        existingAmong: suspend (String, Set<String>) -> Set<String> = { _, ids -> ids },
        dmScopeOf: suspend (String) -> String? = { null },
        openedHere: suspend (String, String) -> Boolean = { _, _ -> true },
        // The sender's DM root generation (`RatchetSessions.rootGeneration`); the default never moves.
        rootGeneration: (String) -> Long = { 0L },
        resealMarks: ResealMarks = ResealMarks.None,
        // The root tags of a set peer's held sessions (`RatchetSessions.heldRootTags`), null for a classical one; and the
        // copy count's ledger across a restart (the session-set contract §11).
        heldRootTags: suspend (String) -> Set<Long>? = { null },
        copyLedger: SpoolCopyLedger = SpoolCopyLedger.None,
        // A set peer's relay unit by root tag (a unit move's re-rank); the default knows none.
        unitOf: suspend (String) -> Map<Long, Int?>? = { null },
        // Awaited before every read of [roots]: one that never completes is a derivation that never ends.
        rootsGate: CompletableDeferred<Unit>? = null,
        // The `sub` pacer's monotonic clock: virtual time, so a paced pass moves on as the test steps it.
        pace: () -> Long = { testScheduler.currentTime },
        // How many ids each relay's memo of what it was sent holds.
        uploadMemoCap: Int = UploadMemo.CAP,
        // Mines a stamp (§8); a test counts or fails the mines.
        miner: StampMiner = ::mineStamp,
        // The table's peers' standing for the subscription plan; the default admits every peer.
        standing: suspend (Set<String>) -> PlanPeers = { PlanPeers() },
    ): Member {
        val metrics = MeshMetrics()
        val delivered = mutableListOf<RelayEnvelope>()
        val wires = mutableListOf<WireEnvelope>()
        val obtained = mutableListOf<String>()
        val sync =
            ScopeSync(
                registry =
                    ScopeRegistry(
                        selfId = { self },
                        roots = {
                            rootsGate?.await()
                            roots()
                        },
                        groupRoots = { groupsLive?.invoke() ?: groups },
                        pairs = { pairs() },
                        placement = { placement() },
                    ),
                dialer = dialer,
                store = custody,
                selfId = { self },
                urls = liveUrls,
                canCarry = carryGate,
                // Stands in for MeshRouter.handleInbound: deliver, then capture into custody exactly as
                // InboundPipeline.onDeliver does, so the next heal round folds the frame into our digest.
                deliver = { wire, env, _ ->
                    delivered.add(env)
                    wires.add(wire)
                    // Only custodial types are custodied (InboundPipeline.onDeliver): never a walkie chunk or a typing cue. And
                    // only a copy the router admitted: one it dropped never reaches the pipeline that stores it.
                    val took = admitted(env)
                    if (took && FrameType.isCustodial(env.type)) {
                        custody.store(CarriedFrame(env, wire.sig, wire.signed), ForwardStore.ORIGIN_RELAY, now)
                    }
                    when {
                        took -> ScopeSync.Bridged.ADMITTED
                        untested(env) -> ScopeSync.Bridged.UNTESTED
                        else -> ScopeSync.Bridged.NOT_ADMITTED
                    }
                },
                sealedAgainCandidate = sealedAgainCandidate,
                seenCopyRoom = seenCopyRoom,
                blobs = blobs,
                onAttachmentObtained = { obtained.add(it) },
                deferAttachment = deferAttachment,
                provedAttachment = provedAttachment,
                holdsForProof = holdsForProof,
                onPresenceChanged = presence,
                metrics = metrics,
                clock = clock,
                jitter = { 0L },
                tickets = tickets,
                onUploadWanted = onUploadWanted,
                log = log,
                field = field,
                onRelaysChanged = onRelaysChanged,
                onTurnHosts = onTurnHosts,
                uploads = uploads,
                accountedLedger = accountedLedger,
                openLater = openLater,
                groupCasts = groupCasts,
                groupTalkWanted = groupTalkWanted,
                ownPqKeys = ownPqKeys,
                pqCapable = pqCapable,
                ackedAmong = ackedAmong,
                existingAmong = existingAmong,
                dmScopeOf = dmScopeOf,
                openedHere = openedHere,
                rootGeneration = rootGeneration,
                resealMarks = resealMarks,
                heldRootTags = heldRootTags,
                copyLedger = copyLedger,
                unitOf = unitOf,
                pace = pace,
                uploadMemoCap = uploadMemoCap,
                searches = StampSearches(miner),
                standing = standing,
            )
        return Member(custody, sync, metrics, delivered, blobs, obtained, wires)
    }

    /** Bytes plus their content address — what a frame's cleartext `attachmentHash` names. */
    private fun image(size: Int = 100_000): Pair<String, ByteArray> {
        val bytes = ByteArray(size) { ((it * 13) and 0xFF).toByte() }
        return sha256Hex(bytes) to bytes
    }

    private fun aidHex(
        self: String,
        peer: String,
        aHash: String,
    ): String {
        val id = ScopeCrypto.dmScopeId(pairwiseRoot, self, peer)
        val keys = ScopeCrypto.dmSealKeys(pairwiseRoot, self, peer)
        return hex(ScopeCrypto.attachmentId(keys, id, ScopeAttachments.hashBytes(aHash)!!))
    }

    private fun scopeHex(
        self: String,
        peer: String,
    ) = hex(ScopeCrypto.dmScopeId(pairwiseRoot, self, peer))

    // Whether each SUB of [scopeHex] carried a stamp, in order.
    private fun List<Pair<String, Boolean>>.stampedFor(scopeHex: String): List<Boolean> =
        synchronized(this) { filter { it.first == scopeHex }.map { it.second } }

    /** [scopeHex]'s row in this member's status. */
    private fun Member.scopeStatus(scopeHex: String) =
        sync
            .status()
            .single()
            .scopes
            .single { it.scopeHex == scopeHex }

    // Two virtual hours with a reconnect every half hour (the memo's bounds).
    private fun TestScope.twoHours(spool: FakeSpool) {
        repeat(4) {
            repeat(30) { minute() }
            spool.dropSockets()
        }
    }

    // A relay that keeps nothing and answers every push with [code], and the frames a member pushed it over two hours.
    private suspend fun TestScope.refusingRelay(code: String): Pair<FakeSpool, List<CarriedFrame>> {
        val spool =
            FakeSpool().apply {
                keepsNothing = true
                keptRefusal = code
            }
        // Parks end on the member's own clock, so it runs with virtual time.
        val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
        val frames = (0 until 3).map { dmFrame(fid("$code-$it"), from = alice, to = bob, sentAt = now) }
        frames.forEach { sender.custody.store(it, ForwardStore.ORIGIN_SELF, now) }
        sender.sync.start(backgroundScope)
        twoHours(spool)
        sender.sync.stop()
        return spool to frames
    }

    // The rated last chunk's puts in an hour under the back-off: [anAttachmentWhoseLastChunkIsRatedIsBackedOff].
    private val lastChunkPutsAnHour = 10

    // A virtual minute, every round it brings run (the hour-long cases).
    private fun TestScope.minute() {
        advanceTimeBy(60_000)
        runCurrent()
    }

    /** Steps virtual time in small slices so the infinite loops make progress without being drained. */
    private fun TestScope.pump(rounds: Int = 8) {
        repeat(rounds) {
            advanceTimeBy(1_000)
            runCurrent()
        }
    }

    /** A socket that is dead the moment it is handed over, as a refused WebSocket upgrade is. */
    private class DialLog(
        val retryAfterMs: Long?,
    ) {
        val at = mutableListOf<Long>()
    }

    private fun TestScope.busyRelay(log: DialLog): ScopeSync {
        val scheduler = testScheduler
        val dialer =
            object : SpoolDialer {
                override suspend fun dial(url: String): SpoolSocket {
                    log.at += scheduler.currentTime
                    return object : SpoolSocket {
                        private val ch = Channel<ByteArray>(Channel.UNLIMITED).also { it.close() }

                        override val incoming get() = ch
                        override val closeReason = "http 503"
                        override val retryAfterMs = log.retryAfterMs

                        override fun send(bytes: ByteArray) = false

                        override fun close(
                            code: Int,
                            reason: String,
                        ) = Unit
                    }
                }
            }
        return ScopeSync(
            registry = ScopeRegistry({ alice }, { listOf(ScopeRoots(bob, pairwiseRoot)) }),
            dialer = dialer,
            store = FakeCustody(),
            selfId = { alice },
            urls = { listOf(url) },
            canCarry = { _, _ -> true },
            deliver = { _, _, _ -> ScopeSync.Bridged.ADMITTED },
            clock = { now },
            // Fixed rather than zero: the floor must not be allowed to swallow the jitter that
            // de-synchronises a population of clients one full spool refused in the same instant.
            jitter = { 250L },
        )
    }

    /**
     * Watches one member's sessions against a real [FakeSpool]: when each socket was dialled and when the
     * client first closed it. The gap between a close and the next dial is the reconnect backoff — the
     * one observable that says whether a session counted as "reached".
     */
    private inner class SessionLog(
        private val spool: FakeSpool,
        private val scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
    ) : SpoolDialer {
        val dialedAt = mutableListOf<Long>()
        val closedAt = mutableListOf<Long>()

        override suspend fun dial(url: String): SpoolSocket {
            dialedAt += scheduler.currentTime
            val inner = spool.dial(url)
            val index = closedAt.size.also { closedAt += -1L }
            return object : SpoolSocket by inner {
                override fun close(
                    code: Int,
                    reason: String,
                ) {
                    if (closedAt[index] < 0) closedAt[index] = scheduler.currentTime
                    inner.close(code, reason)
                }
            }
        }

        /** Reconnect waits, in ms: each dial minus the close of the session before it. */
        fun gaps(): List<Long> = dialedAt.drop(1).mapIndexed { i, at -> at - closedAt[i] }
    }

    @Test
    fun `a frame one member custodies reaches the other through the spool`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals("the sender pushed its custody", 1, spool.pushed.size)
            assertEquals(listOf(fid("m1")), receiver.delivered.map { it.id })
            assertTrue("the bridged frame lands in the receiver's custody", receiver.custody.has(fid("m1")))
            assertEquals(1, sender.metrics.spool().spoolPushed)
            assertEquals(1, receiver.metrics.spool().spoolBridged)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a call asks a turn spool carrying the peer's scope for a credential and no other spool at all`() =
        runTest {
            val spool = FakeSpool(turn = true)
            val caller = member(spool, alice, bob)
            caller.sync.start(backgroundScope)
            pump()

            // Experimental (docs/VOICE_CALLS.md §2): the DM scope is subscribed and answered, so the spool counts it.
            val creds = caller.sync.turnCredentials(bob)
            assertEquals(listOf(listOf("turn:spool.test:3478?transport=udp")), creds.map { it.urls })
            assertEquals(1, spool.turnIssued)
            // A peer this phone shares no scope with gets none, and costs the spool nothing.
            assertTrue(caller.sync.turnCredentials("nobody").isEmpty())
            assertEquals(1, spool.turnIssued)
            caller.sync.stop()

            // C-7.6-3: a spool that never advertised turn is never sent a TURNREQ it would leave hanging.
            val older = FakeSpool()
            val other = member(older, alice, bob)
            other.sync.start(backgroundScope)
            pump()
            assertTrue(other.sync.turnCredentials(bob).isEmpty())
            assertFalse(SpoolRecordType.TURNREQ in older.skippedRecords)
            other.sync.stop()
        }

    @Test
    fun `a spool that names its servers is asked for the one the ranking picks, and an older one as before`() =
        runTest {
            // C-7.6-51: the new spool lists two servers; the old one lists none and must get today's bytes.
            val named = FakeSpool(turn = true, turnHosts = listOf("a.example:3478", "b.example:3478"))
            val old = FakeSpool(turn = true)
            val urls = listOf("ws://named.test/spool/v1", "ws://old.test/spool/v1")
            val relays = Relays(mapOf(urls[0] to named, urls[1] to old))
            val lines = mutableListOf<String>()
            val caller = member(named, alice, bob, dialer = relays, urls = urls, log = { lines += it })
            caller.sync.start(backgroundScope)
            pump()

            val offered = mutableListOf<List<String>>()
            val issues =
                caller.sync.turnCredentials(bob) { hosts ->
                    offered += hosts
                    hosts.last()
                }
            // The picker saw the new spool's list alone, and that spool signed for the server it named.
            assertEquals(listOf(listOf("a.example:3478", "b.example:3478")), offered)
            assertEquals(listOf<String?>("b.example:3478"), named.turnHostsAsked)
            assertEquals(listOf<String?>(null), old.turnHostsAsked)
            val byList = issues.associateBy { it.hosts.isEmpty() }
            assertEquals(listOf("turn:b.example:3478?transport=udp"), byList.getValue(false).reply.urls)
            assertEquals(listOf("turn:spool.test:3478?transport=udp"), byList.getValue(true).reply.urls)
            // The log names the server by its slot, never by its host.
            assertTrue(lines.any { it.contains("TURN ask for slot 2 of 2: credential") })
            assertTrue(lines.none { it.contains("b.example") })

            // C-7.6-54's ask for one named server goes to the spool that lists it, and to no other.
            val next = caller.sync.turnCredentialFor(bob, "a.example:3478")
            assertEquals(listOf("turn:a.example:3478?transport=udp"), next?.reply?.urls)
            assertEquals(listOf<String?>("b.example:3478", "a.example:3478"), named.turnHostsAsked)
            assertEquals(1, old.turnIssued)
            assertNull(caller.sync.turnCredentialFor(bob, "elsewhere.example:3478"))
            caller.sync.stop()
        }

    @Test
    fun `the servers to measure are published as hellos complete and sessions end`() =
        runTest {
            val named = FakeSpool(turn = true, turnHosts = listOf("a.example:3478", "b.example:3478"))
            val other = FakeSpool(turn = true, turnHosts = listOf("b.example:3478", "c.example:3478"))
            // A spool that gates TURN behind a ticket this phone does not hold would issue it none: not measured.
            val gated = FakeSpool(turn = true, ent = true, entGates = SpoolTicket.FL_TURN, turnHosts = listOf("d.example:3478"))
            val urls = listOf("ws://named.test/spool/v1", "ws://other.test/spool/v1", "ws://gated.test/spool/v1")
            val relays = Relays(mapOf(urls[0] to named, urls[1] to other, urls[2] to gated))
            val published = mutableListOf<List<String>>()
            val caller = member(named, alice, bob, dialer = relays, urls = urls, onTurnHosts = { published += it })
            caller.sync.start(backgroundScope)
            pump()

            assertEquals(setOf("a.example:3478", "b.example:3478", "c.example:3478"), published.last().toSet())
            assertEquals(published.last().size, published.last().toSet().size)

            // A session that ends takes its servers with it, until its next hello (no time passes, so no redial yet).
            other.dropSockets()
            runCurrent()
            assertEquals(setOf("a.example:3478", "b.example:3478"), published.last().toSet())
            caller.sync.stop()
        }

    /** Dials each relay URL to its own [FakeSpool]: several spools, one member. */
    private class Relays(
        val byUrl: Map<String, FakeSpool>,
    ) : SpoolDialer {
        override suspend fun dial(url: String): SpoolSocket = byUrl.getValue(url).dial(url)
    }

    @Test
    fun `a ticketed spool is asked for turn on every call and first, and an unticketed ent spool not at all`() =
        runTest {
            // Two plain relays carry the peer's scope; the lab relay takes tickets, and holds nothing of Bob's.
            val plain1 = FakeSpool(turn = true)
            val plain2 = FakeSpool(turn = true)
            val lab = FakeSpool(turn = true, ent = true, stun = listOf("stun:lab.example:3478"))
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1", "ws://lab.example:9480/spool/v1?k=t")
            val relays = Relays(mapOf(urls[0] to plain1, urls[1] to plain2, urls[2] to lab))
            val journal = SpoolTicketsTest.MemoryJournal()
            val tickets = SpoolTickets(journal) { now }
            val lines = mutableListOf<String>()
            val caller = member(plain1, alice, bob, dialer = relays, urls = urls, tickets = tickets, log = { lines += it })
            caller.sync.start(backgroundScope)
            pump()

            // No ticket yet: S-7.6-16 would refuse a turnreq there, so none goes, and the log says it was skipped.
            assertEquals(2, caller.sync.turnCredentials(bob).size)
            assertEquals(0, lab.turnIssued)
            assertTrue(lab.turnRefusals.isEmpty())
            assertTrue(lines.any { it.startsWith("lab.example:9480: TURN ask skipped") })
            // What "Relay all calls" is offered on: the plain relays issue TURN to anyone, the lab one not yet.
            assertEquals(
                listOf(true, true, false),
                urls.map { url ->
                    caller.sync
                        .status()
                        .single { it.url == url }
                        .turnForUs
                },
            )

            // Imported mid-connection, the ticket goes out at once and is accepted.
            assertTrue(tickets.import(urls[2], SpoolTicketsTest.TEXT) is SpoolTickets.Import.Held)
            pump(2)
            assertEquals(1, lab.ents.size)
            val status = caller.sync.status().single { it.url == urls[2] }
            assertTrue(status.ent)
            assertTrue(status.turn)
            assertEquals(listOf("stun:lab.example:3478"), status.stun)
            assertEquals(SpoolTicketState.Accepted(exp = 1_800_086_400L, fl = SpoolTicket.FL_TURN), status.ticket)
            assertTrue(status.turnForUs)

            // C-7.6-21: asked with no answered SUB for the peer (a peer this phone shares no scope with)...
            assertEquals(1, caller.sync.turnCredentials("nobody").size)
            assertEquals(1, lab.turnIssuedTicketed)
            // ...and first: three candidates, two asked, and the ticketed one is always among them.
            val before = plain1.turnIssued + plain2.turnIssued
            assertEquals(2, caller.sync.turnCredentials(bob).size)
            assertEquals(2, lab.turnIssuedTicketed)
            assertEquals(before + 1, plain1.turnIssued + plain2.turnIssued)
            assertEquals(listOf("stun:lab.example:3478"), caller.sync.stunUrls())
            caller.sync.stop()
        }

    @Test
    fun `a refused ticket is not presented again on every round, and only early earns a second connection`() =
        runTest {
            val lab = FakeSpool(turn = true, ent = true)
            val labUrl = "ws://lab.example:9480/spool/v1"
            val journal = SpoolTicketsTest.MemoryJournal()
            val tickets = SpoolTickets(journal) { now }
            tickets.import(labUrl, SpoolTicketsTest.TEXT)
            lab.entAnswer = { "early" }
            val member = member(lab, alice, bob, urls = listOf(labUrl), tickets = tickets)
            member.sync.start(backgroundScope)
            pump()
            // Right after the hello, once — the verdict it left changes the store, and that does not re-send it.
            assertEquals(1, lab.ents.size)
            assertEquals(
                SpoolTicketState.Refused("early"),
                member.sync
                    .status()
                    .single()
                    .ticket,
            )
            pump(70)
            assertEquals(1, lab.ents.size)

            lab.dropSockets()
            pump(30)
            assertEquals("early's one retry, on the next connection", 2, lab.ents.size)
            lab.dropSockets()
            pump(30)
            assertEquals(2, lab.ents.size)
            assertEquals(
                "early",
                journal.state.value
                    .getValue("lab.example")
                    .verdict,
            )

            // A different ticket is a fresh start; `expired` drops it, so the next connection presents nothing.
            tickets.import(labUrl, SpoolTicketsTest.ticket(sigByte = 3).text)
            lab.entAnswer = { "expired" }
            pump(2)
            assertEquals(3, lab.ents.size)
            assertTrue(journal.state.value.isEmpty())
            lab.dropSockets()
            pump(30)
            assertEquals(3, lab.ents.size)

            // `signature` keeps the bytes but never presents them again, a reconnect included.
            tickets.import(labUrl, SpoolTicketsTest.ticket(sigByte = 4).text)
            lab.entAnswer = { "signature" }
            pump(2)
            assertEquals(4, lab.ents.size)
            lab.dropSockets()
            pump(30)
            assertEquals(4, lab.ents.size)
            // And none of it ever cost the connection a strike.
            assertTrue(
                member.sync
                    .status()
                    .single()
                    .connected,
            )
            member.sync.stop()
        }

    @Test
    fun `no log line the plane writes carries a ticket`() =
        runTest {
            val lab = FakeSpool(turn = true, ent = true, stun = listOf("stun:lab.example:3478"))
            val labUrl = "ws://lab.example:9480/spool/v1"
            val tickets = SpoolTickets(SpoolTicketsTest.MemoryJournal()) { now }
            tickets.import(labUrl, SpoolTicketsTest.TEXT)
            val lines = mutableListOf<String>()
            val member = member(lab, alice, bob, urls = listOf(labUrl), tickets = tickets, log = { lines += it })
            member.sync.start(backgroundScope)
            pump()
            member.sync.turnCredentials(bob)
            lab.entAnswer = { "signature" }
            tickets.import(labUrl, SpoolTicketsTest.ticket(sigByte = 6).text)
            pump(2)
            member.sync.stop()

            assertTrue(lines.toString(), lines.any { "ticket accepted" in it } && lines.any { "ticket refused: signature" in it })
            assertTrue(lines.any { "TURN ask (ticketed): credential" in it })
            for (line in lines) assertFalse(line, SpoolTicketsTest.leaks(line) || "fake-pass" in line)
        }

    @Test
    fun `a ticket the refresher fetches is presented at once and no line names the key or the ticket`() =
        runTest {
            // ADR 2026-10.3sk7: the key swap's ticket enters through the import door, so the live connection's store
            // watch presents it with no adb line, and the refresher's lines join the plane's under the same guard.
            val lab = FakeSpool(turn = true, ent = true)
            val labUrl = "ws://lab.example:9480/spool/v1"
            val ticketJournal = SpoolTicketsTest.MemoryJournal()
            val tickets = SpoolTickets(ticketJournal) { now }
            val keys = TicketRefresherTest.MemoryKeyJournal(ticketJournal)
            val key = "kak1_FBsiKTA3PkVMU1phaG92fYSLkpmgp661vMPK0djf5u0"
            keys.putKey("lab.example", HeldKey("https://anywhere.example.org", key))
            val lines = mutableListOf<String>()
            val member = member(lab, alice, bob, urls = listOf(labUrl), tickets = tickets, log = { lines += it })
            member.sync.start(backgroundScope)
            pump()
            assertEquals(0, lab.ents.size)
            val issuer =
                object : TicketIssuer {
                    override suspend fun swap(
                        origin: String,
                        key: String,
                        device: DeviceSigner?,
                    ) = IssuerAnswer.Issued(SpoolTicketsTest.TEXT, now + 30L * 86_400_000L)
                }
            val refresher =
                TicketRefresher(keys, tickets, issuer, MutableStateFlow(setOf(labUrl)), clock = { now }, log = { lines += it })
            refresher.runOnce()
            pump(2)
            assertEquals(1, lab.ents.size)
            member.sync.stop()

            assertTrue(lines.toString(), lines.any { "ticket fetched" in it } && lines.any { "ticket presented" in it })
            for (line in lines) {
                assertFalse(line, SpoolTicketsTest.leaks(line))
                assertFalse(line, key.removePrefix("kak1_").take(12) in line)
            }
        }

    /**
     * A scope is derived from the pairwise ratchet root, so it is subscribed and converged whether or not
     * its peer has been online this month — which is why nothing else on [ScopeStatus] can be read as
     * "this peer is reachable". [ScopeStatus.peerSeenAt] is the only field that says otherwise, and it is
     * set only by that peer's own recent traffic (ADR 2026-09.2ajk).
     */
    @Test
    fun `a scope reports its peer seen only once that peer has pushed something recent`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            receiver.sync.start(backgroundScope)
            pump()

            assertNull(
                "converged and connected, but alice has never spoken here",
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .peerSeenAt,
            )

            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()

            assertEquals(listOf(fid("m1")), receiver.delivered.map { it.id })
            assertEquals(
                "alice's own fresh frame is what makes the scope a live path",
                now,
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .peerSeenAt,
            )
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a connected spool reports the build it published, and stops claiming one when the session ends`() =
        runTest {
            // The row is a fact about the live connection, like the attachment budget and the PoW cost
            // beside it: a redeploy is exactly what drops the session, so a build left standing under
            // "offline" would name the version of a process that is no longer there.
            val spool = FakeSpool()
            val publishing =
                object : SpoolDialer by spool {
                    override suspend fun fetchSoftware(url: String) =
                        parseSpoolSoftware("""{"name":"knit-spool","version":"0.3.0","commit":"e8a7790"}""")
                }
            val member = member(spool, alice, bob, dialer = publishing)
            member.sync.start(backgroundScope)
            pump()

            assertEquals(
                "knit-spool 0.3.0 (e8a7790)",
                member.sync
                    .status()
                    .single()
                    .software
                    ?.label,
            )

            // The spool goes away; read the row before the reconnect backoff expires and re-fetches.
            spool.dropSockets()
            runCurrent()
            val offline = member.sync.status().single()
            assertFalse(offline.connected)
            assertNull("no connection, nothing to claim about it", offline.software)
            member.sync.stop()
        }

    @Test
    fun `a spool that publishes no build is reported without one`() =
        runTest {
            // A third-party spool implementation, or ours behind a proxy that swallows the route. Nothing
            // about the plane depends on the answer, so the whole row is simply absent.
            val spool = FakeSpool()
            val member = member(spool, alice, bob)
            member.sync.start(backgroundScope)
            pump()

            assertTrue(
                "still a working connection",
                member.sync
                    .status()
                    .single()
                    .connected,
            )
            assertNull(
                member.sync
                    .status()
                    .single()
                    .software,
            )
            member.sync.stop()
        }

    @Test
    fun `a backlog pull does not make its author present`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            // A spool holds blobs for 48 h and a client pulls whatever it lacks whenever it next connects,
            // so a scope yields old frames as a matter of course. Bob comes back long after alice wrote.
            val late = now + PRESENCE_FRESH_MS + 1
            val receiver = member(spool, bob, alice, clock = { late })
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals("the frame still bridges — presence is never a delivery gate", listOf(fid("m1")), receiver.delivered.map { it.id })
            assertNull(
                "but a frame alice wrote before she left does not put her back on the plane",
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .peerSeenAt,
            )
            sender.sync.stop()
            receiver.sync.stop()
        }

    /**
     * The 2026-11-25 field trial (ADR 2026-11.b9q8): the §4.4 rule lets bob push alice's own profile into their scope,
     * so a scope whose peer never connects still fills with blobs she wrote, all of them bob's uploads. After a restart
     * (or a custody sweep) bob pulls his own upload back; it must not put alice on the relay.
     */
    @Test
    fun `a peer frame this phone uploaded and pulled back after a restart is not that peer's presence`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryUploadLedger()
            val seen = mutableListOf<Set<String>>()
            val before = member(spool, bob, alice, uploads = ledger)
            // alice's profile reached bob over a radio; she has never dialled a relay.
            before.custody.store(profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now), ForwardStore.ORIGIN_RELAY, now)
            before.sync.start(backgroundScope)
            pump()
            assertEquals("bob carried alice's profile to the relay", 1, spool.pushedTo(scopeHex(bob, alice)).size)
            assertEquals("and remembers it is his upload", 1, ledger.count(scopeHex(bob, alice)))
            before.sync.stop()

            // The restart: a fresh process, the same database, custody without the profile (swept or evicted).
            val after = member(spool, bob, alice, uploads = ledger, presence = { seen += it })
            after.sync.start(backgroundScope)
            pump()

            assertEquals(
                "the blob is still pulled and delivered: presence is never a gate",
                listOf(
                    FrameId.profileId(alice, now),
                ),
                after.delivered.map {
                    it.id
                },
            )
            val scope =
                after.sync
                    .status()
                    .single()
                    .scopes
                    .single()
            assertNull("our own upload is not alice on the relay", scope.peerSeenAt)
            assertNull(scope.peerLiveAt)
            assertTrue("and nothing covers her", seen.none { alice in it })
            assertEquals(emptySet<String>(), after.sync.presentPeers(now))
            after.sync.stop()
        }

    /**
     * The session-set contract §11: a round reads its scopes at its start and suspends after, here on a relay slow to
     * answer its first push into bob's scope. The table drops that scope meanwhile (a dropped session's), and the round,
     * resuming, pushes nothing more into it: the table is read at each push, not once a round.
     */
    @Test
    fun `a round suspended past a table change pushes nothing more into the scope the table dropped`() =
        runTest {
            val spool = FakeSpool()
            val scope = scopeHex(alice, bob)
            var roots = listOf(ScopeRoots(bob, pairwiseRoot), ScopeRoots(carol, pairwiseRoot))
            val member = member(spool, alice, bob, roots = { roots })
            member.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            member.custody.store(dmFrame(fid("m2"), from = alice, to = bob, sentAt = now + 1), ForwardStore.ORIGIN_SELF, now)
            // The relay takes the first push and is slow to say so: the round waits on it, its next push still to come.
            spool.holdPushReplies(scopeHex = scope)
            member.sync.start(backgroundScope)
            pump()
            assertEquals("one push in flight", 1, spool.pushAttempts[scope])

            roots = listOf(ScopeRoots(carol, pairwiseRoot))
            member.sync.onScopeTableChanged()
            pump()
            spool.releasePushReplies()
            pump(rounds = 60)
            assertEquals("nothing more went into the dropped scope", 1, spool.pushAttempts[scope])
            member.sync.stop()
        }

    /** The DM scope [self] holds with [peer] under [root], by hex, and the id an attachment [aHash] takes there. */
    private fun scopeAndAid(
        self: String,
        peer: String,
        root: ByteArray,
        aHash: String,
    ): Pair<String, String> {
        val id = ScopeCrypto.dmScopeId(root, self, peer)
        val keys = ScopeCrypto.dmSealKeys(root, self, peer)
        return hex(id) to hex(ScopeCrypto.attachmentId(keys, id, ScopeAttachments.hashBytes(aHash)!!))
    }

    /**
     * The session-set contract §11: an attachment's pass asks the relay what it holds and waits on the answer. The table
     * drops the scope meanwhile, and once the answer comes no chunk goes into it.
     */
    @Test
    fun `an attachment waiting on the relay's answer puts no chunk into a scope the table dropped`() =
        runTest {
            val spool = FakeSpool()
            val (hash, bytes) = image()
            var roots = listOf(ScopeRoots(bob, pairwiseRoot), ScopeRoots(carol, pairwiseRoot))
            val member = member(spool, alice, bob, blobs = FakeBlobs(hash to bytes), roots = { roots })
            member.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = hash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            val aid = aidHex(alice, bob, hash)
            spool.holdAhaves()
            member.sync.start(backgroundScope)
            pump(rounds = 16)
            assertTrue("the pass asked", aid in spool.presenceAsks)

            roots = listOf(ScopeRoots(carol, pairwiseRoot))
            member.sync.onScopeTableChanged()
            pump()
            spool.releaseAhaves()
            pump(rounds = 40)
            assertTrue("a chunk went into the dropped scope: ${spool.aputs}", spool.aputs.none { it.startsWith(aid) })
            member.sync.stop()
        }

    /**
     * ADR 2026-11.b9q8's record, written at the send before the push goes out: a peer frame whose scope leaves the table
     * while that write is under way is not pushed, and its record is taken back, in memory and on disk.
     */
    @Test
    fun `a peer frame whose scope leaves while its record is written is neither pushed nor recorded`() =
        runTest {
            val spool = FakeSpool()
            val gate = CompletableDeferred<Unit>()
            val writing = CompletableDeferred<Unit>()
            val ledger =
                object : SpoolUploadLedger by MemoryUploadLedger() {
                    val inner = MemoryUploadLedger()

                    override suspend fun record(
                        scopeHex: String,
                        blobIdHex: String,
                        expiresAt: Long,
                        keep: Int,
                    ) {
                        writing.complete(Unit)
                        gate.await()
                        inner.record(scopeHex, blobIdHex, expiresAt, keep)
                    }

                    override suspend fun forget(
                        scopeHex: String,
                        blobIdHex: String,
                    ) = inner.forget(scopeHex, blobIdHex)
                }
            val scope = scopeHex(bob, alice)
            var roots = listOf(ScopeRoots(alice, pairwiseRoot), ScopeRoots(carol, pairwiseRoot))
            val member = member(spool, bob, alice, uploads = ledger, roots = { roots })
            member.custody.store(profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now), ForwardStore.ORIGIN_RELAY, now)
            member.sync.start(backgroundScope)
            pump()
            assertTrue("the record is being written", writing.isCompleted)

            roots = listOf(ScopeRoots(carol, pairwiseRoot))
            member.sync.onScopeTableChanged()
            pump()
            gate.complete(Unit)
            pump(rounds = 16)
            assertEquals("nothing went into the scope", 0, spool.pushedTo(scope).size)
            assertEquals("and nothing is recorded", 0, ledger.inner.count(scope))
            member.sync.stop()
        }

    /** ADR 2026-11.b9q8: a process that dies after a peer frame's push went out, before the relay's answer, keeps its record. */
    @Test
    fun `a peer frame's record survives a process that dies before the relay answers its push`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryUploadLedger()
            val scope = scopeHex(bob, alice)
            spool.holdPushReplies(scopeHex = scope)
            val member = member(spool, bob, alice, uploads = ledger)
            member.custody.store(profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now), ForwardStore.ORIGIN_RELAY, now)
            member.sync.start(backgroundScope)
            pump()
            assertEquals("the push went out", 1, spool.pushAttempts[scope])
            member.sync.stop()
            assertEquals("its record is on disk", 1, ledger.count(scope))
        }

    /**
     * An attachment pass whose first chunk is withheld (its scope left the table while the pass waited on the relay's
     * answer) has sent nothing: once the scope is back in the table, its chunks go at the next round, not an hour later.
     */
    @Test
    fun `an attachment withheld before any chunk goes once its scope is back in the table`() =
        runTest {
            val spool = FakeSpool()
            val (hash, bytes) = image()
            val both = listOf(ScopeRoots(bob, pairwiseRoot), ScopeRoots(carol, pairwiseRoot))
            var roots = both
            val member = member(spool, alice, bob, blobs = FakeBlobs(hash to bytes), roots = { roots })
            member.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = hash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            val scope = scopeHex(alice, bob)
            val aid = aidHex(alice, bob, hash)
            spool.holdAhaves()
            member.sync.start(backgroundScope)
            pump(rounds = 16)
            assertTrue("the pass asked", aid in spool.presenceAsks)

            roots = listOf(ScopeRoots(carol, pairwiseRoot))
            member.sync.onScopeTableChanged()
            pump()
            spool.releaseAhaves()
            pump(rounds = 16)
            assertEquals("nothing went while it was out of the table", 0, spool.chunkCount(scope, aid))

            roots = both
            member.sync.onScopeTableChanged()
            repeat(3) { minute() }
            assertEquals("all of it went once it was back", 3, spool.chunkCount(scope, aid))
            member.sync.stop()
        }

    /**
     * The session-set contract §11: a push waiting in the pacer for its turn, when the table drops its scope, never goes. The
     * pacer's clock stands still once its burst is spent, so the next push waits until the test moves it.
     */
    @Test
    fun `a push waiting in the pacer never goes into a scope the table dropped meanwhile`() =
        runTest {
            val spool = FakeSpool()
            val scope = scopeHex(alice, bob)
            var roots = listOf(ScopeRoots(bob, pairwiseRoot), ScopeRoots(carol, pairwiseRoot))
            var paceAt = 0L
            val member = member(spool, alice, bob, roots = { roots }, pace = { paceAt })
            val burst = PushPacer.BURST.toInt()
            repeat(
                burst + 1,
            ) { member.custody.store(dmFrame(fid("m$it"), from = alice, to = bob, sentAt = now + it), ForwardStore.ORIGIN_SELF, now) }
            member.sync.start(backgroundScope)
            pump(rounds = 16)
            val pushed = spool.pushAttempts[scope] ?: 0
            assertEquals("the burst spent, one push waiting", burst, pushed)

            roots = listOf(ScopeRoots(carol, pairwiseRoot))
            member.sync.onScopeTableChanged()
            pump()
            paceAt += 60_000L
            pump(rounds = 40)
            assertEquals("nothing more went into the dropped scope", pushed, spool.pushAttempts[scope] ?: 0)
            member.sync.stop()
        }

    /**
     * The session-set contract §11, revision 157: an attachment's place in a scope is spent at its first stored chunk, so a
     * run the relay ends partway has spent it; the run that resumes there later spends no second one.
     */
    @Test
    fun `an attachment run ended partway has taken its place, and resuming there takes none more`() =
        runTest {
            val spool = FakeSpool()
            spool.refuseChunk = 1
            spool.refuseChunkWith = SpoolErrCode.RATE
            val (hash, bytes) = image()
            val ledger = MemoryCopyLedger()
            val member = member(spool, alice, bob, blobs = FakeBlobs(hash to bytes), copyLedger = ledger)
            member.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = hash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            member.sync.start(backgroundScope)
            pump(rounds = 16)
            val scope = scopeHex(alice, bob)
            val aid = aidHex(alice, bob, hash)
            assertTrue("the run stopped short", spool.chunkCount(scope, aid) in 1 until 3)
            val key = SpoolCopies.attachmentKey(bob, hash)
            assertEquals(
                "its place is spent",
                listOf(scope),
                ledger.rows.values
                    .single { it.countKey == key }
                    .places,
            )

            spool.refuseChunk = null
            repeat(3) { minute() }
            assertEquals("the resumed run finished", 3, spool.chunkCount(scope, aid))
            assertEquals(
                "and took no second place",
                listOf(scope),
                ledger.rows.values
                    .single { it.countKey == key }
                    .places,
            )
            member.sync.stop()
        }

    /**
     * The session-set contract §11: one attachment of ours across more than four of a peer's scopes, each in the table in
     * turn and dropped for the next (sessions replaced one after another), reaches at most four of them, though each run
     * there ends partway (the relay keeps refusing a later chunk).
     */
    @Test
    fun `one attachment reaches at most four of a peer's scopes taken in turn`() =
        runTest {
            val spool = FakeSpool()
            spool.refuseChunk = 1
            spool.refuseChunkWith = SpoolErrCode.RATE
            val (hash, bytes) = image()
            val rootsInTurn = (1..6).map { n -> ByteArray(32) { (it + n * 7).toByte() } }
            var roots = listOf(ScopeRoots(bob, rootsInTurn.first()))
            val member = member(spool, alice, bob, blobs = FakeBlobs(hash to bytes), roots = { roots })
            member.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = hash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            member.sync.start(backgroundScope)
            for (root in rootsInTurn) {
                roots = listOf(ScopeRoots(bob, root))
                member.sync.onScopeTableChanged()
                repeat(2) { minute() }
            }
            val reached = rootsInTurn.count { root -> scopeAndAid(alice, bob, root, hash).let { (s, a) -> spool.chunkCount(s, a) > 0 } }
            assertTrue("reached $reached scopes", reached in 1..SpoolCopies.MAX_PLACES)
            member.sync.stop()
        }

    @Test
    fun `a scope's uploads are forgotten when it leaves the table, never because a table lacks it yet`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryUploadLedger()
            val scope = scopeHex(bob, alice)
            ledger.record(scope, "b1", expiresAt = Long.MAX_VALUE, keep = 8)
            // The first tables derive before alice's root loads: carol's scope only, so the prune runs on a live set that
            // lacks alice's. A scope this process never saw derived is not one that left.
            var roots = listOf(ScopeRoots(carol, pairwiseRoot))
            val member = member(spool, bob, alice, uploads = ledger, roots = { roots })
            member.sync.start(backgroundScope)
            pump()
            assertEquals("a table that lacks the scope yet forgets nothing", 1, ledger.count(scope))

            roots = listOf(ScopeRoots(alice, pairwiseRoot), ScopeRoots(carol, pairwiseRoot))
            member.sync.onScopeTableChanged()
            pump()
            assertEquals(1, ledger.count(scope))

            // alice removed: her scope leaves a table this process derived, and takes its rows (removal removes).
            roots = listOf(ScopeRoots(carol, pairwiseRoot))
            member.sync.onScopeTableChanged()
            pump()
            assertEquals(0, ledger.count(scope))
            member.sync.stop()
        }

    /**
     * The session-set contract §11, revision 134: a peer the plan doesn't admit has its DM scope in the table but no `sub`.
     * Once its standing moves (a DM we wrote, an accept), the table re-derives unchanged and the plan alone admits it: that
     * takes a `sub` pass at once, not the next timed round.
     */
    @Test
    fun `a standing that admits a peer subscribes its scope with the table unchanged`() =
        runTest {
            val spool = FakeSpool()
            var accepted = emptySet<String>()
            val member = member(spool, bob, alice, standing = { PlanPeers(accepted = accepted) })
            member.sync.start(backgroundScope)
            pump()
            val scope = scopeHex(bob, alice)
            assertFalse("not admitted, not subscribed", scope in spool.subscribedScopes)

            accepted = setOf(alice)
            member.sync.onDmAuthored(alice)
            pump()
            assertTrue("admitted, subscribed with no timed round", scope in spool.subscribedScopes)

            // Admitted now: the conversation's next DM derives nothing.
            val derived = member.metrics.spool().spoolTablesDerived
            member.sync.onDmAuthored(alice)
            pump()
            assertEquals("a second DM to an admitted peer derives nothing", derived, member.metrics.spool().spoolTablesDerived)
            member.sync.stop()
        }

    /** A DM to a peer the table holds no DM scope for (our init unanswered) derives nothing: its confirmation will. */
    @Test
    fun `a DM to a peer with no scope in the table derives nothing`() =
        runTest {
            val spool = FakeSpool()
            val member = member(spool, bob, alice, standing = { PlanPeers(accepted = emptySet()) })
            member.sync.start(backgroundScope)
            pump()
            val derived = member.metrics.spool().spoolTablesDerived
            member.sync.onDmAuthored(carol)
            member.sync.onDmAuthored(carol)
            pump()
            assertEquals("no scope, no derivation", derived, member.metrics.spool().spoolTablesDerived)
            member.sync.stop()
        }

    /**
     * C-9.6-4's permitted half (ADR 2026-11.p76f): the accounted set kept across a restart. Before it, every restart
     * re-pulled and re-delivered the whole 24–48 h band (352 and 487 blobs on two lab phones on 2026-11-25) and flooded
     * it back onto the radios.
     */
    @Test
    fun `a band blob accounted before a restart is not pulled again after it`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryAccountedLedger()
            val before = member(spool, alice, bob, accountedLedger = ledger)
            before.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            before.sync.start(backgroundScope)
            pump()
            before.custody.sweep(fid("m1"))
            pump(rounds = 120)
            assertEquals("pulled once after the sweep, then accounted", 1, spool.pulled.size)
            assertEquals("and written down", 1, ledger.ids(scopeHex(alice, bob)).size)
            before.sync.stop()

            // The restart: a fresh process, the same database, custody still without the frame.
            val after = member(spool, alice, bob, custody = before.custody, accountedLedger = ledger)
            after.sync.start(backgroundScope)
            pump(rounds = 120)

            assertEquals("never pulled again", 1, spool.pulled.size)
            assertEquals("nor delivered", emptyList<RelayEnvelope>(), after.delivered)
            val scope =
                after.sync
                    .status()
                    .single()
                    .scopes
                    .single { it.scopeHex == scopeHex(alice, bob) }
            assertEquals("folded from the stored row", 1, scope.accountedCount)
            assertTrue("so the scope converges with no pull", scope.converged)
            after.sync.stop()

            // The negative control: the same restart with nothing kept pulls the band again, as before.
            val forgetful = member(spool, alice, bob, custody = before.custody)
            forgetful.sync.start(backgroundScope)
            pump(rounds = 120)
            assertEquals("without the ledger the restart re-pulls it", 2, spool.pulled.size)
            forgetful.sync.stop()
        }

    /**
     * The ledgers load in the first reconcile, whichever starts it (#366's lab scenario found this). An event's reconcile,
     * such as the ratchet roots loading at startup, used to run beside the supervisor's load and adopt the DM scope before
     * its stored ids were read; the scope then never took them for the rest of the process, and pulled the band again.
     */
    @Test
    fun `a reconcile an event starts before the ledger has loaded still hands the scope its stored ids`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryAccountedLedger()
            val before = member(spool, alice, bob, accountedLedger = ledger)
            before.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            before.sync.start(backgroundScope)
            pump()
            before.custody.sweep(fid("m1"))
            pump(rounds = 120)
            assertEquals("accounted and written down", 1, ledger.ids(scopeHex(alice, bob)).size)
            before.sync.stop()

            // The restart, with a database slow to answer and a scope-table event while it is.
            val loaded = CompletableDeferred<Unit>()
            val slow =
                object : SpoolAccountedLedger by ledger {
                    override suspend fun load(now: Long): Map<String, Map<String, List<String>>> {
                        loaded.await()
                        return ledger.load(now)
                    }
                }
            val after = member(spool, alice, bob, custody = before.custody, accountedLedger = slow)
            after.sync.start(backgroundScope)
            after.sync.onScopeTableChanged()
            pump()
            loaded.complete(Unit)
            pump(rounds = 120)

            assertEquals("never pulled again", 1, spool.pulled.size)
            assertEquals("folded from the stored row", 1, after.scopeStatus(scopeHex(alice, bob)).accountedCount)
            after.sync.stop()
        }

    /**
     * #366: C-9.6-1's "custody does not hold it" is a live row. A frame past its 24 h keeps its expired row until the next
     * custody sweep (15 min on a phone), and the heal round pulls the blob back well inside that, so asking whether the
     * row existed left the blob neither held nor accounted, and the scope listing on every tick until a reconnect.
     */
    @Test
    fun `a band blob pulled before custody sweeps its expired row is accounted all the same`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryAccountedLedger()
            var late = 0L
            val holder = member(spool, alice, bob, accountedLedger = ledger, clock = { now + late })
            holder.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            holder.sync.start(backgroundScope)
            pump()
            assertEquals("pushed first", 1, spool.pushed.size)

            // A day and an hour on: custody's live view has lost the frame, and nothing has swept its row.
            late = bandAgeMs
            pump(rounds = 120)
            assertTrue("the expired row is still there", holder.custody.has(fid("m1")))
            assertEquals("pulled once", 1, spool.pulled.size)
            val scope = holder.scopeStatus(scopeHex(alice, bob))
            assertEquals("and accounted", 1, scope.accountedCount)
            assertTrue("so the scope converges", scope.converged)
            assertEquals("and the ledger keeps it", 1, ledger.ids(scopeHex(alice, bob)).size)
            holder.sync.stop()
        }

    /**
     * #366's other half: a frame delivered on this connection that custody kept, then aged out while the connection
     * lived. The per-connection guard stops the round pulling it again, so C-9.6-1 never met it, and the scope listed on
     * every tick until the next reconnect. It is accounted now, with no pull, and kept as its admitted delivery earned.
     */
    @Test
    fun `a delivered frame that ages out of custody mid-connection is accounted without a pull`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryAccountedLedger()
            var late = 0L
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice, accountedLedger = ledger, clock = { now + late })
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            receiver.sync.start(backgroundScope)
            pump()
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.stop()
            assertEquals("delivered once", listOf(fid("m1")), receiver.delivered.map { it.id })
            assertEquals("custody kept it, so nothing is accounted yet", 0, receiver.scopeStatus(scopeHex(alice, bob)).accountedCount)
            val pulled = spool.pulled.size

            late = bandAgeMs
            pump(rounds = 120)
            val scope = receiver.scopeStatus(scopeHex(alice, bob))
            assertEquals("never pulled again", pulled, spool.pulled.size)
            assertEquals("nor delivered again", 1, receiver.delivered.size)
            assertEquals("but accounted", 1, scope.accountedCount)
            assertTrue("so the scope converges", scope.converged)
            assertEquals("and the ledger keeps it", 1, ledger.ids(scopeHex(alice, bob)).size)
            receiver.sync.stop()
        }

    @Test
    fun `a frame that may open later stays out of the ledger, so a restart pulls it once more`() =
        runTest {
            // A group frame ahead of its seed, a DM behind a floored reset: custody refused it as dead on arrival, so the
            // restart's re-pull is the only second delivery it can get (crypto-reviewer, ADR 2026-11.p76f).
            val spool = FakeSpool()
            val ledger = MemoryAccountedLedger()
            val before = member(spool, alice, bob, accountedLedger = ledger, openLater = { it == fid("m1") })
            before.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            before.sync.start(backgroundScope)
            pump()
            before.custody.sweep(fid("m1"))
            pump(rounds = 120)
            assertEquals("pulled once in this process, as any band blob", 1, spool.pulled.size)
            assertEquals("accounted in memory only", emptySet<String>(), ledger.ids(scopeHex(alice, bob)))
            before.sync.stop()

            val after = member(spool, alice, bob, custody = before.custody, accountedLedger = ledger)
            after.sync.start(backgroundScope)
            pump(rounds = 120)
            assertEquals("delivered again after the restart", listOf(fid("m1")), after.delivered.map { it.id })
            assertEquals("and, opened now, written down", 1, ledger.ids(scopeHex(alice, bob)).size)
            after.sync.stop()
        }

    @Test
    fun `a copy that may open later is pulled again once its sender's init is adopted, not only after a restart`() =
        runTest {
            // The relay-reroot contract's rule 4 (revisions 13 and 15): a DM our replacement floor alone refused, which custody
            // never kept, is re-pulled at the next connected round once the pipeline adopts the init it rides (or the floor
            // ends) — `repullOpenable`, MeshManager's call after its custody replay. Another sender's adoption moves nothing,
            // and a frame that opened since is never pulled again.
            val spool = FakeSpool()
            var waits = true
            val member = member(spool, alice, bob, openLater = { it == fid("m1") && waits })
            member.custody.store(dmFrame(fid("m1"), from = bob, to = alice, sentAt = now), ForwardStore.ORIGIN_RELAY, now)
            member.sync.start(backgroundScope)
            pump()
            member.custody.sweep(fid("m1"))
            pump(rounds = 120)
            assertEquals("pulled once, and accounted in memory", 1, spool.pulled.size)

            member.sync.repullOpenable(alice)
            pump(rounds = 120)
            assertEquals("another sender's adoption pulls nothing", 1, spool.pulled.size)

            member.sync.repullOpenable(bob)
            pump(rounds = 120)
            assertEquals("pulled again at the next round", 2, spool.pulled.size)
            assertEquals(2, member.delivered.count { it.id == fid("m1") })

            waits = false
            member.sync.repullOpenable(bob)
            pump(rounds = 120)
            assertEquals("a frame that opened is never pulled again", 2, spool.pulled.size)
            assertTrue("and the scope converges", member.scopeStatus(scopeHex(alice, bob)).converged)
            member.sync.stop()
        }

    @Test
    fun `a copy whose sender's root moved during its delivery is pulled again at once, keeping its one re-pull`() =
        runTest {
            // The sender's root moved while the copy was delivered (our own re-root, a forget, or the adoption itself): the
            // copy is handed back at once, without waiting for a repullOpenable that may already have run. That hand-back is
            // not its one re-pull: an adoption after it still pulls it once more, and only then is it spent.
            val spool = FakeSpool()
            var generation = 0L
            val delivered = mutableListOf<RelayEnvelope>()
            val deliveries = { synchronized(delivered) { delivered.count { it.id == fid("m1") } } }
            val member =
                member(
                    spool,
                    alice,
                    bob,
                    openLater = { it == fid("m1") },
                    rootGeneration = { generation },
                    admitted = { env ->
                        synchronized(delivered) { delivered += env }
                        // The first delivery moves the sender's root before its failure is noted.
                        if (env.id == fid("m1") && deliveries() == 1) generation++
                        true
                    },
                )
            member.custody.store(dmFrame(fid("m1"), from = bob, to = alice, sentAt = now), ForwardStore.ORIGIN_RELAY, now)
            member.sync.start(backgroundScope)
            pump()
            member.custody.sweep(fid("m1"))
            pump(rounds = 60)
            assertEquals("handed back at once and pulled again", 2, deliveries())

            member.sync.repullOpenable(bob)
            pump(rounds = 60)
            assertEquals("its one re-pull still stands", 3, deliveries())
            member.sync.repullOpenable(bob)
            pump(rounds = 60)
            assertEquals("and is spent now", 3, deliveries())
            member.sync.stop()
        }

    @Test
    fun `a re-pulled copy whose sender's root moves during the re-pull is still handed back at once`() =
        runTest {
            // The move is tested ahead of the one re-pull: a copy whose re-pull spent its rePulled mark, and whose sender's
            // root moves while that re-pull is delivered, comes back once more at once. Bounded by committed root changes.
            val spool = FakeSpool()
            var generation = 0L
            val delivered = mutableListOf<RelayEnvelope>()
            val deliveries = { synchronized(delivered) { delivered.count { it.id == fid("m1") } } }
            val member =
                member(
                    spool,
                    alice,
                    bob,
                    openLater = { it == fid("m1") },
                    rootGeneration = { generation },
                    admitted = { env ->
                        synchronized(delivered) { delivered += env }
                        // The re-pull's delivery (the second) moves the sender's root before its failure is noted.
                        if (env.id == fid("m1") && deliveries() == 2) generation++
                        true
                    },
                )
            member.custody.store(dmFrame(fid("m1"), from = bob, to = alice, sentAt = now), ForwardStore.ORIGIN_RELAY, now)
            member.sync.start(backgroundScope)
            pump()
            member.custody.sweep(fid("m1"))
            pump(rounds = 60)
            assertEquals("pulled once, waiting", 1, deliveries())

            member.sync.repullOpenable(bob)
            pump(rounds = 60)
            assertEquals("the re-pull, then the hand-back its move owes", 3, deliveries())
            member.sync.repullOpenable(bob)
            pump(rounds = 60)
            assertEquals("no move, re-pull spent: nothing more", 3, deliveries())
            member.sync.stop()
        }

    @Test
    fun `a contact adopted every minute pulls each waiting copy back once, and an honest one still opens`() =
        runTest {
            // The relay-reroot contract's rule 4 against a contact that gets a flagged reset adopted every 61 s (the receiver's
            // floor is a minute) for two hours while its copies keep failing: C-9.6-6's "pulled once more" is one re-pull per
            // copy, ever, so each hostile copy is pulled at most twice. An honest copy that opens on its re-pull is unaffected.
            val adoptionEveryMs = 61_000L
            val spool = FakeSpool()
            var t = now
            val hostile = (1..8).map { fid("h$it") }.toSet()
            val honest = fid("honest")
            val delivered = mutableListOf<RelayEnvelope>()
            val deliveries = { id: String -> synchronized(delivered) { delivered.count { it.id == id } } }
            val member =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { t },
                    openLater = { id -> id in hostile || (id == honest && deliveries(honest) < 2) },
                    admitted = { env ->
                        synchronized(delivered) { delivered += env }
                        true
                    },
                )
            (hostile + honest).forEach {
                member.custody.store(dmFrame(it, from = bob, to = alice, sentAt = now), ForwardStore.ORIGIN_RELAY, now)
            }
            member.sync.start(backgroundScope)
            pump()
            (hostile + honest).forEach { member.custody.sweep(it) }
            pump(rounds = 60)
            (hostile + honest).forEach { assertEquals("pulled once, failing", 1, deliveries(it)) }

            repeat((2 * 60 * 60_000L / adoptionEveryMs).toInt()) {
                t += adoptionEveryMs
                member.sync.repullOpenable(bob)
                pump(rounds = 10)
            }
            hostile.forEach { assertTrue("$it pulled ${deliveries(it)} times", deliveries(it) <= 2) }
            assertEquals("the honest copy came back once and opened", 2, deliveries(honest))
            member.sync.stop()
        }

    @Test
    fun `a copy the router dropped as a duplicate stays out of the ledger, so a restart pulls it once more`() =
        runTest {
            // The copy that won the router's dedup may have been another sender's junk under the same cleartext id, or a
            // radio twin still decrypting: a dropped copy says nothing about whether the frame was ever opened (security-
            // and crypto-reviewer, ADR 2026-11.p76f).
            val spool = FakeSpool()
            val ledger = MemoryAccountedLedger()
            val before = member(spool, alice, bob, accountedLedger = ledger, admitted = { it.id != fid("m1") })
            before.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            before.sync.start(backgroundScope)
            pump()
            before.custody.sweep(fid("m1"))
            pump(rounds = 120)
            assertEquals("pulled once in this process, as any band blob", 1, spool.pulled.size)
            assertEquals("accounted in memory only", emptySet<String>(), ledger.ids(scopeHex(alice, bob)))
            before.sync.stop()

            // The restart's re-pull: the router admits it now (a fresh process), and its own open decides.
            val after = member(spool, alice, bob, custody = before.custody, accountedLedger = ledger)
            after.sync.start(backgroundScope)
            pump(rounds = 120)
            assertEquals("delivered again after the restart", listOf(fid("m1")), after.delivered.map { it.id })
            assertEquals("and, admitted now, written down", 1, ledger.ids(scopeHex(alice, bob)).size)
            after.sync.stop()
        }

    @Test
    fun `an accounted blob the spool expires leaves the ledger with it`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryAccountedLedger()
            val holder = member(spool, alice, bob, accountedLedger = ledger)
            holder.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            holder.sync.start(backgroundScope)
            pump()
            val blobId = spool.pushed.single()
            holder.custody.sweep(fid("m1"))
            pump(rounds = 120)
            assertEquals(setOf(blobId), ledger.ids(scopeHex(alice, bob)))

            // C-9.6-3 on disk: a stored id the spool no longer lists would fold, after the next restart, a blob the spool
            // does not count.
            spool.expire(scopeHex(alice, bob), blobId)
            pump(rounds = 120)
            assertEquals(emptySet<String>(), ledger.ids(scopeHex(alice, bob)))
            holder.sync.stop()
        }

    @Test
    fun `a scope's accounted rows go when it leaves the table, never because a table lacks it yet`() =
        runTest {
            val spool = FakeSpool()
            val ledger = MemoryAccountedLedger()
            val scope = scopeHex(alice, bob)
            val first = member(spool, alice, bob, accountedLedger = ledger)
            first.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            first.sync.start(backgroundScope)
            pump()
            first.custody.sweep(fid("m1"))
            pump(rounds = 120)
            first.sync.stop()
            assertEquals(1, ledger.ids(scope).size)

            // After the restart the first tables derive before bob's root loads: carol's scope only.
            var roots = listOf(ScopeRoots(carol, pairwiseRoot))
            val second = member(spool, alice, bob, custody = first.custody, accountedLedger = ledger, roots = { roots })
            second.sync.start(backgroundScope)
            pump()
            assertEquals("a table that lacks the scope yet forgets nothing", 1, ledger.ids(scope).size)

            roots = listOf(ScopeRoots(bob, pairwiseRoot), ScopeRoots(carol, pairwiseRoot))
            second.sync.onScopeTableChanged()
            pump(rounds = 120)
            assertEquals("seeded when it arrives, so it is not pulled", 1, spool.pulled.size)

            // A table gone empty is as likely a derivation that has not seen the roots as the last contact gone.
            roots = emptyList()
            second.sync.onScopeTableChanged()
            pump(rounds = 120)
            assertEquals("an empty table forgets nothing", 1, ledger.ids(scope).size)
            roots = listOf(ScopeRoots(bob, pairwiseRoot), ScopeRoots(carol, pairwiseRoot))
            second.sync.onScopeTableChanged()
            pump(rounds = 120)

            // bob removed: his scope leaves a table this worker adopted it in, and takes its rows.
            roots = listOf(ScopeRoots(carol, pairwiseRoot))
            second.sync.onScopeTableChanged()
            pump(rounds = 120)
            assertEquals(0, ledger.ids(scope).size)
            second.sync.stop()
        }

    @Test
    fun `without the uploads ledger the same re-pull reads as presence`() =
        runTest {
            // The negative control for the test above: the field trial's fault, reproduced, so the ledger is shown to be
            // what keeps alice off the plane.
            val spool = FakeSpool()
            val before = member(spool, bob, alice)
            before.custody.store(profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now), ForwardStore.ORIGIN_RELAY, now)
            before.sync.start(backgroundScope)
            pump()
            before.sync.stop()

            val after = member(spool, bob, alice)
            after.sync.start(backgroundScope)
            pump()

            assertEquals(
                now,
                after.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .peerSeenAt,
            )
            after.sync.stop()
        }

    @Test
    fun `a pulled profile hours old reaches the presence dot but never a route`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            // alice really did push her profile, two hours before bob connects: she was on the relay, once.
            val late = now + 2 * 60 * 60_000L
            val receiver = member(spool, bob, alice, clock = { late })
            sender.custody.store(profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.stop()

            receiver.sync.start(backgroundScope)
            pump()

            val scope =
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
            assertEquals("the dot keeps the profile's 13 h window (ADR 2026-09.2ajk)", late, scope.peerSeenAt)
            assertNull("but a 2 h old pull holds no DM off the air", scope.peerLiveAt)
            assertEquals(emptySet<String>(), receiver.sync.presentPeers(late))
            receiver.sync.stop()
        }

    @Test
    fun `a peer profile pushed while this phone listens is a route whatever its publish stamp`() =
        runTest {
            val spool = FakeSpool()
            val late = now + 2 * 60 * 60_000L
            val receiver = member(spool, bob, alice, clock = { late })
            receiver.sync.start(backgroundScope)
            pump()

            // alice connects and pushes her profile, published two hours ago: the spool fans it to bob as a live event,
            // which only her own upload can be.
            val sender = member(spool, alice, bob, clock = { late })
            sender.custody.store(profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()

            val scope =
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
            assertEquals(late, scope.peerLiveAt)
            assertEquals(setOf(alice), receiver.sync.presentPeers(late))
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a held frame a spool fans out again is not a live upload`() =
        runTest {
            // A hostile spool can re-send any blob it holds as an `event`; an honest one never fans a duplicate out
            // (S-7.2-7). One for a frame bob already holds, and never uploaded, must not read as alice pushing it now.
            val spool = FakeSpool()
            val late = now + 2 * 60 * 60_000L
            val profile = profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now)
            // alice put it on the spool herself, so bob, who holds it too, never pushes it: the ledger stays empty.
            val sender = member(spool, alice, bob, clock = { late })
            sender.custody.store(profile, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.stop()
            val receiver = member(spool, bob, alice, clock = { late })
            receiver.custody.store(profile, ForwardStore.ORIGIN_RELAY, now)
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals(
                "bob uploaded nothing of alice's",
                0,
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .ownUploads,
            )

            val sealed = ScopeFrames.seal(dmScope(), profile.sig, profile.signed)
            spool.gossip(
                SpoolCodec.encode(
                    SpoolEvent(t = SpoolRecordType.EVENT, scope = unhex(scopeHex(bob, alice)), blobId = sealed.blobId, data = sealed.blob),
                ),
            )
            pump()

            val scope =
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
            assertEquals("the dot still takes a 2 h old profile", late, scope.peerSeenAt)
            assertNull("but a copy bob already holds is no live upload", scope.peerLiveAt)
            assertEquals(emptySet<String>(), receiver.sync.presentPeers(late))
            receiver.sync.stop()
        }

    @Test
    fun `a pulled frame covers from its own stamp, not from the fetch`() =
        runTest {
            // A DM alice pushed 14 minutes before bob connects: route evidence, but only for the minute left of it.
            val spool = FakeSpool()
            var t = now + 14 * 60_000L
            val sender = member(spool, alice, bob)
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.stop()

            val receiver = member(spool, bob, alice, clock = { t })
            receiver.sync.start(backgroundScope)
            pump()

            val scope =
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
            assertEquals("stamped with the frame's own sentAt", now, scope.peerLiveAt)
            assertEquals(setOf(alice), receiver.sync.presentPeers(t))
            t = now + SPOOL_COVER_MS + 1
            assertEquals("lapsing 15 min after alice wrote it, not after bob fetched it", emptySet<String>(), receiver.sync.presentPeers(t))
            receiver.sync.stop()
        }

    @Test
    fun `a peer's presence is reported once when it appears and withdrawn when it lapses`() =
        runTest {
            // The mesh reads presence as a push, not a poll (ADR 2026-09.y5f3): the LoRa plane's Internet cover
            // and AckSync's spool route follow this callback, at the 15-min window, and a stamp that lapses
            // is withdrawn on the worker's own tick.
            val spool = FakeSpool()
            var t = now
            val seen = mutableListOf<Set<String>>()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice, clock = { t }, presence = { seen += it })
            receiver.sync.start(backgroundScope)
            pump()
            assertTrue("a connected, converged scope says nothing about its peer", seen.none { alice in it })

            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()
            assertEquals("alice's fresh frame puts her on the plane, once", listOf(setOf(alice)), seen.filter { it.isNotEmpty() })
            assertEquals(setOf(alice), receiver.sync.presentPeers(t))

            t = now + SPOOL_COVER_MS + 1
            pump(70) // past the worker's 60 s tick, which is what lets a stamp lapse
            assertEquals("and the cover is withdrawn when the window closes", emptySet<String>(), seen.last())
            assertEquals(emptySet<String>(), receiver.sync.presentPeers(t))
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `switching the relays off withdraws every peer they covered`() =
        runTest {
            // #196: the switch-off empties the relay list, and the reconcile that removes the workers is the
            // last thing to run on this plane — a removed worker's stop() never reaches its session's
            // teardown. Without a republish there the LoRa plane keeps the old cover and never airs a DM.
            val spool = FakeSpool()
            val seen = mutableListOf<Set<String>>()
            var relays = listOf(url)
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice, presence = { seen += it }, liveUrls = { relays })
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            receiver.sync.start(backgroundScope)
            sender.sync.start(backgroundScope)
            pump()
            assertEquals("alice's fresh frame puts her on the plane", setOf(alice), seen.lastOrNull())

            relays = emptyList()
            receiver.sync.onScopeTableChanged()
            pump()
            assertEquals("the receiver's workers are gone", emptyList<SpoolStatus>(), receiver.sync.status())
            assertEquals("and so is the cover they gave", emptySet<String>(), seen.last())
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `presence is stamped before the frame is delivered`() =
        runTest {
            // The receipt answering the DM that reveals the peer is originated inside `deliver`; the cover has
            // to already know the peer for that receipt to stay off the board (ADR 2026-09.y5f3). Still never a
            // gate — the frame is delivered either way.
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            var presentAtDelivery: Set<String>? = null
            val custody = FakeCustody()
            lateinit var receiverSync: ScopeSync
            receiverSync =
                ScopeSync(
                    registry = ScopeRegistry({ bob }, { listOf(ScopeRoots(alice, pairwiseRoot)) }),
                    dialer = spool,
                    store = custody,
                    selfId = { bob },
                    urls = { listOf(url) },
                    canCarry = { _, _ -> true },
                    deliver = { wire, env, _ ->
                        presentAtDelivery = receiverSync.presentPeers(now)
                        custody.store(CarriedFrame(env, wire.sig, wire.signed), ForwardStore.ORIGIN_RELAY, now)
                        ScopeSync.Bridged.ADMITTED
                    },
                    clock = { now },
                    jitter = { 0L },
                )
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            receiverSync.start(backgroundScope)
            pump()

            assertEquals(setOf(alice), presentAtDelivery)
            sender.sync.stop()
            receiverSync.stop()
        }

    // --- the direct push (spec §9.4 C-9.4-3, ADR 2026-09.y5f3) ---

    /** A room post's delivery tick as the ride deadline seals it: signed, `relay = false`, and never custodied here. */
    private fun tickWire(frame: CarriedFrame) = WireEnvelope(relay = false, sig = frame.sig, signed = frame.signed)

    @Test
    fun `a directly pushed tick reaches the peer, is never re-pulled by its pusher, and leaves both digests converged`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            val tick = dmFrame(fid("tick-1"), from = alice, to = bob, sentAt = now)
            assertTrue(sender.sync.pushDirect(bob, tick.envelope, tickWire(tick)))
            pump()

            assertEquals("the peer has it", listOf(fid("tick-1")), receiver.delivered.map { it.id })
            assertEquals(1, spool.pushed.size)
            assertFalse("the pusher never custodied it", sender.custody.has(fid("tick-1")))
            assertEquals(1, sender.metrics.spool().spoolPushed)

            // The pusher's own heal loop must neither pull it back nor list on its account: many ticks, then
            // a dropped socket and a fresh session, and the scope reads converged throughout.
            pump(130)
            spool.dropSockets()
            pump(130)
            assertTrue("never delivered back to its pusher", sender.delivered.isEmpty())
            val scope =
                sender.sync
                    .status()
                    .single()
                    .scopes
                    .single()
            assertTrue("the pusher's digest matches the spool's", scope.converged)
            assertEquals("carried in the accounted band, not custody", 1, scope.accountedCount)
            assertEquals(scope.spoolCount, scope.localCount)
            assertTrue(
                "and the peer's does too",
                receiver.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .converged,
            )
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a direct push reports false when no connected spool holds the scope`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val tick = dmFrame(fid("tick-1"), from = alice, to = bob, sentAt = now)
            assertFalse("not started: nothing is connected", sender.sync.pushDirect(bob, tick.envelope, tickWire(tick)))

            sender.sync.start(backgroundScope)
            pump()
            assertFalse("no scope with carol", sender.sync.pushDirect("carol", tick.envelope, tickWire(tick)))
            assertTrue(spool.pushed.isEmpty())
            sender.sync.stop()
        }

    @Test
    fun `a direct push is refused for a frame outside the scope rule`() =
        runTest {
            // §4.4 governs both directions; the direct push is not a way around it.
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            sender.sync.start(backgroundScope)
            pump()
            val stray = dmFrame(fid("stray"), from = alice, to = "carol", sentAt = now)
            assertFalse(sender.sync.pushDirect(bob, stray.envelope, tickWire(stray)))
            val stale = dmFrame(fid("stale"), from = alice, to = bob, sentAt = now - ScopeRegistry.DEFAULT_TTL_MS)
            assertFalse("dead on arrival at the spool's own TTL", sender.sync.pushDirect(bob, stale.envelope, tickWire(stale)))
            assertTrue(spool.pushed.isEmpty())
            sender.sync.stop()
        }

    /**
     * The contact-card bootstrap (spec §3.5, ADR 042): two members with NO session share only each other's
     * identity. Each derives the pair scope from the identity DH agreement; the profiles (the prekeys) and
     * the sealed intro cross it under the ordinary DM rule; once the intro driver stops naming the peer,
     * the scope leaves the table and only a DM scope would remain.
     */
    @Test
    fun `two members with no session meet at the pair scope and the intro crosses it`() =
        runTest {
            val spool = FakeSpool()
            val alicePriv = ByteArray(32) { (it + 1).toByte() }
            val bobPriv = ByteArray(32) { (it + 101).toByte() }
            val secretAtAlice = ScopeCrypto.pairSecret(alicePriv, X25519.publicFromPrivate(bobPriv))
            val secretAtBob = ScopeCrypto.pairSecret(bobPriv, X25519.publicFromPrivate(alicePriv))
            var alicePairs = listOf(PairScopeRoots(bob, secretAtAlice))
            var bobPairs = listOf(PairScopeRoots(alice, secretAtBob))
            val sender = member(spool, alice, bob, roots = { emptyList() }, pairs = { alicePairs })
            val receiver = member(spool, bob, alice, roots = { emptyList() }, pairs = { bobPairs })
            // Alice custodies her own profile plus the intro — a sealed DM-form ctl to Bob; Bob only his profile.
            sender.custody.store(profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.custody.store(dmFrame(fid("intro"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            receiver.custody.store(profileFrame(FrameId.profileId(bob, now), from = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            val pairHex = hex(ScopeCrypto.pairScopeId(secretAtAlice, alice, bob))
            assertEquals("both sides derive one pair scope", pairHex, hex(ScopeCrypto.pairScopeId(secretAtBob, bob, alice)))
            assertEquals(setOf(FrameId.profileId(bob, now)), sender.delivered.map { it.id }.toSet())
            assertEquals(setOf(FrameId.profileId(alice, now), fid("intro")), receiver.delivered.map { it.id }.toSet())
            assertEquals(3, spool.liveIds(pairHex).size)

            // Both sessions confirmed and the grace lapsed: the driver stops naming the peer and reports it
            // (`IntroSync.onPairsChanged`, ADR 2026-09.dcah); the pair scope leaves the table on that cue.
            alicePairs = emptyList()
            bobPairs = emptyList()
            sender.sync.onScopeTableChanged()
            receiver.sync.onScopeTableChanged()
            pump()
            assertTrue(
                sender.sync
                    .status()
                    .flatMap { it.scopes }
                    .none { it.scopeHex == pairHex },
            )
            assertTrue(
                receiver.sync
                    .status()
                    .flatMap { it.scopes }
                    .none { it.scopeHex == pairHex },
            )
            sender.sync.stop()
            receiver.sync.stop()
        }

    /**
     * The table derives on its inputs' events (ADR 2026-09.dcah), and a burst of them — every DM session on a
     * phone confirming as it comes back online — is one re-derivation, not one per event: a request that lands
     * while one is queued folds into it, and one that lands while one *runs* queues exactly one more, since the
     * running one may have read its inputs before the change.
     */
    @Test
    fun `a burst of table changes is one queued re-derivation`() =
        runTest {
            val spool = FakeSpool()
            var derivations = 0
            val member =
                member(spool, alice, bob, roots = {
                    derivations++
                    listOf(ScopeRoots(bob, pairwiseRoot))
                })
            member.sync.start(backgroundScope)
            pump()
            assertEquals("the start derives once", 1, derivations)

            repeat(5) { member.sync.onScopeTableChanged() }
            pump()
            assertEquals("five events before any ran are one derivation", 2, derivations)

            pump(rounds = 60)
            assertEquals("the poll is a minute, not fifteen seconds", 3, derivations)
            assertEquals("the device oracle counts the same derivations", 3L, member.metrics.spool().spoolTablesDerived)
            member.sync.stop()
        }

    @Test
    fun `a group frame bridges to another member over the group scope`() =
        runTest {
            val spool = FakeSpool()
            val groupId = "g-00112233445566778899aabb"
            val roster = setOf(alice, bob, carol)
            val group = GroupScopeRoots(groupId, roster, groupRoot, rootVersion = 1)
            val sender = member(spool, alice, bob, groups = listOf(group))
            val receiver = member(spool, bob, alice, groups = listOf(group))
            // A chat from carol that alice merely CARRIES: the bridge is a custody property, not an
            // authorship one, so a third member's frame crosses the Internet through either of the two.
            sender.custody.store(
                groupChatFrame(fid("gc1"), from = carol, groupId = groupId, members = roster.toList(), sentAt = now),
                ForwardStore.ORIGIN_RELAY,
                now,
            )
            sender.custody.store(groupLeaveFrame(fid("gl1"), from = carol, groupId = groupId, sentAt = now), ForwardStore.ORIGIN_RELAY, now)

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals(setOf(fid("gc1"), fid("gl1")), receiver.delivered.map { it.id }.toSet())
            assertEquals(2, spool.liveIds(hex(ScopeCrypto.groupScopeId(groupRoot, groupId, 1))).size)
            sender.sync.stop()
            receiver.sync.stop()
        }

    /**
     * Leaving purges the group's root, so the derivation that follows drops its scope. One that runs before the worker's
     * push round leaves our `groupleave` in custody with no scope to ride: the leave goes into the scope first.
     */
    @Test
    fun `a group leave reaches the relay though the scope leaves the table before a push round`() =
        runTest {
            val spool = FakeSpool()
            val groupId = "g-00112233445566778899aabb"
            val group = GroupScopeRoots(groupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            var groups = listOf(group)
            val member = member(spool, alice, bob, groups = emptyList(), groupsLive = { groups })
            member.sync.start(backgroundScope)
            pump()
            val scope = hex(ScopeCrypto.groupScopeId(groupRoot, groupId, 1))
            assertTrue("the group's scope is subscribed", scope in spool.subscribedScopes)

            // Custodied with no round woken, as a leave's derivation can win the race to the worker.
            val leave = groupLeaveFrame(fid("gl1"), from = alice, groupId = groupId, sentAt = now)
            member.custody.store(leave, ForwardStore.ORIGIN_SELF, now)
            assertTrue(
                "the leave went into the scope",
                member.sync.pushGroupLeave(groupId, leave.envelope, WireEnvelope(sig = leave.sig, signed = leave.signed)),
            )
            groups = emptyList()
            member.sync.onScopeTableChanged()
            pump()
            assertTrue("the relay holds the leave", groupBlob(groupId, leave) in spool.liveIds(scope))
            member.sync.stop()
        }

    /** A relay slow to answer the leave's push costs the leave at most [ScopeSync.GROUP_LEAVE_PUSH_MS]; it still holds it. */
    @Test
    fun `a group leave waits for a slow relay no longer than its bound`() =
        runTest {
            val spool = FakeSpool()
            val groupId = "g-00112233445566778899aabb"
            val group = GroupScopeRoots(groupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val member = member(spool, alice, bob, groups = listOf(group))
            member.sync.start(backgroundScope)
            pump()
            val scope = hex(ScopeCrypto.groupScopeId(groupRoot, groupId, 1))
            val leave = groupLeaveFrame(fid("gl1"), from = alice, groupId = groupId, sentAt = now)
            spool.holdPushReplies()

            val started = testScheduler.currentTime
            val took = member.sync.pushGroupLeave(groupId, leave.envelope, WireEnvelope(sig = leave.sig, signed = leave.signed))
            assertFalse("no answer in time", took)
            assertTrue("bounded", testScheduler.currentTime - started <= ScopeSync.GROUP_LEAVE_PUSH_MS)
            assertTrue("the relay took the leave all the same", groupBlob(groupId, leave) in spool.liveIds(scope))
            spool.releasePushReplies()
            member.sync.stop()
        }

    /**
     * A leave asked from the screen's thread pushes nothing there: each relay's push, and the stamp step with it, run on the
     * plane's session, and the caller keeps to its bound. The caller's coroutine carries a marker its own work would see; the
     * session's does not.
     */
    @Test
    fun `a group leave pushes nothing on its caller and keeps to its bound`() =
        runTest {
            val spool = FakeSpool(powBits = 4)
            val groupId = "g-00112233445566778899aabb"
            val group = GroupScopeRoots(groupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val member = member(spool, alice, bob, groups = listOf(group))
            member.sync.start(backgroundScope)
            pump()
            val scope = hex(ScopeCrypto.groupScopeId(groupRoot, groupId, 1))
            assertTrue("the group's scope is subscribed", scope in spool.subscribedScopes)
            val caller = ThreadLocal.withInitial { false }
            val pushedOnCaller = mutableListOf<Boolean>()
            spool.pushSeen = { if (it == scope) pushedOnCaller += caller.get() == true }
            spool.holdPushReplies()
            val leave = groupLeaveFrame(fid("gl1"), from = alice, groupId = groupId, sentAt = now)

            val started = testScheduler.currentTime
            withContext(caller.asContextElement(true)) {
                member.sync.pushGroupLeave(groupId, leave.envelope, WireEnvelope(sig = leave.sig, signed = leave.signed))
            }
            assertTrue("bounded", testScheduler.currentTime - started <= ScopeSync.GROUP_LEAVE_PUSH_MS)
            assertEquals("pushed once, never on the caller", listOf(false), pushedOnCaller)
            assertTrue("and the relay holds the leave", groupBlob(groupId, leave) in spool.liveIds(scope))
            spool.releasePushReplies()
            member.sync.stop()
        }

    // The blob id [frame] seals to in [groupId]'s scope at version 1 of [groupRoot].
    private fun groupBlob(
        groupId: String,
        frame: CarriedFrame,
    ): String {
        val scope =
            Scope(
                ScopeCrypto.groupScopeId(groupRoot, groupId, 1),
                ScopeCrypto.groupSealKeys(groupRoot, groupId, 1),
                ScopeRegistry.DEFAULT_BOUNDS,
            )
        return hex(ScopeFrames.seal(scope, frame.sig, frame.signed).blobId)
    }

    @Test
    fun `a re-minted root moves the group to a fresh scope and drains the old one`() =
        runTest {
            val spool = FakeSpool()
            val groupId = "g-00112233445566778899aabb"
            val roster = setOf(alice, bob, carol)
            val v1 = hex(ScopeCrypto.groupScopeId(groupRoot, groupId, 1))
            val newRoot = ByteArray(32) { (it + 60).toByte() }
            val v2 = hex(ScopeCrypto.groupScopeId(newRoot, groupId, 2))

            // Post-departure state: the rotated root is live, the old lineage is still inside its drain.
            val rotated =
                GroupScopeRoots(
                    groupId = groupId,
                    roster = roster,
                    root = newRoot,
                    rootVersion = 2,
                    prevRoot = groupRoot,
                    prevRootVersion = 1,
                    prevRootExpiresAt = now + 1_000_000L,
                )
            val holder = member(spool, alice, bob, groups = listOf(rotated))
            holder.custody.store(
                groupChatFrame(fid("gc1"), from = bob, groupId = groupId, members = roster.toList(), sentAt = now),
                ForwardStore.ORIGIN_RELAY,
                now,
            )

            holder.sync.start(backgroundScope)
            pump()

            // §3.3: old blobs are never migrated. The frame is re-sealed under the new keys into a fresh,
            // unlinkable id; the retiring scope is subscribed and healed but never refilled.
            assertEquals(1, spool.liveIds(v2).size)
            assertTrue("the retiring scope is drained, not refilled", spool.liveIds(v1).isEmpty())
            assertTrue(v1 != v2)
            holder.sync.stop()
        }

    /**
     * C-3.1-5 (ADR 2026-10.j67x, #182), end to end over one spool: alice reset the session and bob, away from her
     * radios, is still on the old root. Her retiring scope — the one bob is subscribed to — takes the reset and
     * only the reset; the new scope takes everything of hers; bob pulls the reset out of the scope he holds, and
     * his own old-era DM still drains to her through it.
     */
    @Test
    fun `our unanswered reset is pushed into the scope it replaced, and nothing else of ours is`() =
        runTest {
            val spool = FakeSpool()
            val newRoot = ByteArray(32) { (it + 90).toByte() }
            val eph = ByteArray(32) { 3 }
            val old = hex(ScopeCrypto.dmScopeId(pairwiseRoot, alice, bob))
            val fresh = hex(ScopeCrypto.dmScopeId(newRoot, alice, bob))
            val resetting =
                member(
                    spool,
                    alice,
                    bob,
                    roots = {
                        listOf(
                            ScopeRoots(
                                bob,
                                newRoot,
                                prevPairwiseRoot = pairwiseRoot,
                                prevRootExpiresAt = now + 1_000_000L,
                                pendingResetInit = eph,
                            ),
                        )
                    },
                )
            val init = RatchetInit(eph = eph, pkid = 1, at = now)
            val header = { flags: Int -> RatchetHeader(se = 1, ek = ByteArray(32) { 7 }, pe = 0, n = 0, init = init, flags = flags) }
            val reset = dmFrame(fid("reset"), from = alice, to = bob, sentAt = now, header = header(RatchetHeader.FLAG_RESET))
            val after = dmFrame(fid("after"), from = alice, to = bob, sentAt = now, header = header(0))
            resetting.custody.store(reset, ForwardStore.ORIGIN_SELF, now)
            resetting.custody.store(after, ForwardStore.ORIGIN_SELF, now)
            val away = member(spool, bob, alice)
            away.custody.store(dmFrame(fid("old-era"), from = bob, to = alice, sentAt = now), ForwardStore.ORIGIN_SELF, now)

            resetting.sync.start(backgroundScope)
            away.sync.start(backgroundScope)
            pump()

            fun blob(
                root: ByteArray,
                frame: CarriedFrame,
            ): String {
                val scope =
                    Scope(ScopeCrypto.dmScopeId(root, alice, bob), ScopeCrypto.dmSealKeys(root, alice, bob), ScopeRegistry.DEFAULT_BOUNDS)
                return hex(ScopeFrames.seal(scope, frame.sig, frame.signed).blobId)
            }
            assertTrue("the reset refills the scope bob is on", blob(pairwiseRoot, reset) in spool.liveIds(old))
            assertFalse("and nothing else of alice's does (#90)", blob(pairwiseRoot, after) in spool.liveIds(old))
            assertTrue(
                "everything of alice's goes to the new scope",
                spool.liveIds(fresh).containsAll(listOf(blob(newRoot, reset), blob(newRoot, after))),
            )
            assertTrue("bob pulled the reset", fid("reset") in away.delivered.map { it.id })
            assertTrue("bob's old-era DM still drains to alice", fid("old-era") in resetting.delivered.map { it.id })
            resetting.sync.stop()
            away.sync.stop()
        }

    /**
     * The custody change that carries our reset can wake a round before the table has re-derived: that round
     * sees the old scope still live and the reset not yet pending, and rightly refuses it. The table change that
     * follows keeps every scope id — the old scope only turns retiring and starts carrying the reset — so it must
     * mark that scope itself, or the reset waits out the 60 s tick (found by the chaos sweep on
     * `ResetOverRelayLabTest`, 14 runs in 20).
     */
    @Test
    fun `a scope whose push set changed with the table is healed at once, not on the tick`() =
        runTest {
            val spool = FakeSpool()
            val newRoot = ByteArray(32) { (it + 90).toByte() }
            val eph = ByteArray(32) { 3 }
            val old = hex(ScopeCrypto.dmScopeId(pairwiseRoot, alice, bob))
            var table = listOf(ScopeRoots(bob, pairwiseRoot))
            val member = member(spool, alice, bob, roots = { table })
            member.sync.start(backgroundScope)
            pump(3)

            val header =
                RatchetHeader(
                    se = 1,
                    ek = ByteArray(32) { 7 },
                    pe = 0,
                    n = 0,
                    init = RatchetInit(eph, 1, now),
                    flags = RatchetHeader.FLAG_RESET,
                )
            member.custody.store(
                dmFrame(fid("reset"), from = alice, to = bob, sentAt = now, header = header),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            member.sync.onCustodyChanged() // the round runs on the old table and refuses the reset
            pump(2)
            assertEquals("the stale-table round refused it", 0, spool.liveIds(old).size)

            table =
                listOf(
                    ScopeRoots(bob, newRoot, prevPairwiseRoot = pairwiseRoot, prevRootExpiresAt = now + 1_000_000L, pendingResetInit = eph),
                )
            member.sync.onScopeTableChanged()
            pump(3)
            assertEquals("the retiring scope took the reset without waiting for the tick", 1, spool.liveIds(old).size)
            member.sync.stop()
        }

    @Test
    fun `heal is bidirectional — a member refills a spool that lost everything`() =
        runTest {
            val spool = FakeSpool()
            val holder = member(spool, alice, bob)
            listOf("m1", "m2", "m3").forEach {
                holder.custody.store(dmFrame(fid(it), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            }

            holder.sync.start(backgroundScope)
            pump()

            // A fresh spool starts empty and heals from whichever member is connected — the "client union
            // is the federation" property, with no spool-to-spool traffic anywhere.
            assertEquals(3, spool.liveIds(scopeHex(alice, bob)).size)
            assertEquals(3, holder.metrics.spool().spoolPushed)
            holder.sync.stop()
        }

    @Test
    fun `both members converge on the same blob ids because the seal is deterministic`() =
        runTest {
            val spool = FakeSpool()
            val one = member(spool, alice, bob)
            val two = member(spool, bob, alice)
            // The same frame in both custodies: a naive random-nonce seal would upload it twice under two
            // ids and the digests would never converge.
            val frame = dmFrame(fid("m1"), from = alice, to = bob, sentAt = now)
            one.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            two.custody.store(frame, ForwardStore.ORIGIN_RELAY, now)

            one.sync.start(backgroundScope)
            two.sync.start(backgroundScope)
            pump()

            assertEquals("one frame, one blob", 1, spool.liveIds(scopeHex(alice, bob)).size)
            assertEquals(1, spool.pushed.size)
            listOf(one, two).forEach { m ->
                val scope =
                    m.sync
                        .status()
                        .single()
                        .scopes
                        .single()
                assertTrue("digests must agree after a heal round", scope.converged)
                assertEquals(1, scope.localCount)
            }
            one.sync.stop()
            two.sync.stop()
        }

    @Test
    fun `a blob delivered by a live event is not delivered again by the heal round that raced it`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            listOf("m1", "m2", "m3").forEach {
                sender.custody.store(dmFrame(fid(it), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            }

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            // Events and the pull set race by construction — the pull set is computed before the events
            // land — so the same blob legitimately arrives twice. Re-delivering is harmless (the router's
            // SeenSet dedups) but it would double-count the number Diagnostics shows as messages received.
            assertEquals(3, receiver.delivered.size)
            assertEquals(3, receiver.metrics.spool().spoolBridged)
            assertEquals(3, receiver.metrics.spool().spoolPulled)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a frame swept from custody while the spool still holds it is not re-pulled every heal round`() =
        runTest {
            val spool = FakeSpool()
            val holder = member(spool, alice, bob)
            holder.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            holder.sync.start(backgroundScope)
            pump()
            assertEquals("pushed and converged first", 1, spool.pushed.size)

            // The scope TTL (48 h) deliberately outlives mesh custody (24 h), so a frame we already
            // delivered gets swept locally while the spool keeps it for another day. From then on it is
            // absent from `local` forever and our digest can never match — and re-pulling it achieves
            // nothing, because the custody store refuses it as dead on arrival every single time.
            holder.custody.sweep(fid("m1"))
            pump(rounds = 120) // several 60 s heal ticks
            val afterFirstSweep = spool.pulled.size
            pump(rounds = 120)

            assertEquals("pulled at most once after the sweep", 1, afterFirstSweep)
            assertEquals("and never again", afterFirstSweep, spool.pulled.size)
            holder.sync.stop()
        }

    @Test
    fun `a swept frame the spool still holds is not re-pulled after a reconnect either`() =
        runTest {
            val spool = FakeSpool()
            val holder = member(spool, alice, bob)
            holder.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            holder.sync.start(backgroundScope)
            pump()
            holder.custody.sweep(fid("m1"))
            pump(rounds = 120)
            val afterSweep = spool.pulled.size
            assertEquals("pulled once after the sweep", 1, afterSweep)

            // ADR 062. The per-connection guard held inside one session and nowhere else, so every
            // reconnect — Doze, a Wi-Fi flip, a spool restart — re-pulled the whole aged band and
            // re-bridged it into delivery. On a lab Pixel that was ~200 undecryptable re-deliveries per
            // reconnect, every 15-20 minutes, with nobody touching the app.
            repeat(3) {
                spool.dropSockets()
                pump(rounds = 120)
            }

            assertEquals("and never again, across three reconnects", afterSweep, spool.pulled.size)
            assertEquals("bridged once, not once per connection", 1, holder.metrics.spool().spoolBridged)
            holder.sync.stop()
        }

    @Test
    fun `a scope the spool outlives converges anyway, on the accounted band`() =
        runTest {
            val spool = FakeSpool()
            val holder = member(spool, alice, bob)
            holder.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            holder.sync.start(backgroundScope)
            pump()
            holder.custody.sweep(fid("m1"))
            pump(rounds = 120)

            // The whole point of §9.6: a blob custody can never hold again is folded in as if held, so the
            // two digests agree and the round goes quiet. Before it, this scope sat `converged = false`
            // for the second half of the spool's retention and LISTed on every tick to prove it.
            val scope =
                holder.sync
                    .status()
                    .single()
                    .scopes
                    .single { it.scopeHex == scopeHex(alice, bob) }
            assertTrue("the aged band is accounted, so the digests agree", scope.converged)
            assertEquals("and it is counted, so local == spool still reads as converged", scope.spoolCount, scope.localCount)
            assertEquals(1, scope.accountedCount)
            assertEquals(1, holder.metrics.spool().spoolAccounted)
            holder.sync.stop()
        }

    @Test
    fun `an accounted blob the spool finally expires leaves our digest with it`() =
        runTest {
            val spool = FakeSpool()
            val holder = member(spool, alice, bob)
            holder.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            holder.sync.start(backgroundScope)
            pump()
            val blobId = spool.pushed.single()
            holder.custody.sweep(fid("m1"))
            pump(rounds = 120)

            // The mirror of the bug: an accounted id the spool has since aged out would leave our fold
            // carrying something the spool no longer counts — permanent divergence, the other way round.
            spool.expire(scopeHex(alice, bob), blobId)
            pump(rounds = 120)

            val scope =
                holder.sync
                    .status()
                    .single()
                    .scopes
                    .single { it.scopeHex == scopeHex(alice, bob) }
            assertEquals("pruned once the listing stopped naming it", 0, scope.accountedCount)
            assertTrue("and an empty scope converges on an empty fold", scope.converged)
            holder.sync.stop()
        }

    @Test
    fun `a spool that rejects the connection reports why, instead of just looking disconnected`() =
        runTest {
            // A spool with a token configured closes 4001 before saying anything. Without the close code
            // reaching the status, that is indistinguishable from "not connected yet" — which is exactly
            // how a wrong/missing `?k=` token presents in the field.
            val rejecting =
                object : SpoolDialer {
                    override suspend fun dial(url: String): SpoolSocket =
                        object : SpoolSocket {
                            private val ch = Channel<ByteArray>(Channel.UNLIMITED).also { it.close() }

                            override val incoming get() = ch
                            override val closeReason = "close 4001 auth"

                            override fun send(bytes: ByteArray) = false

                            override fun close(
                                code: Int,
                                reason: String,
                            ) = Unit
                        }
                }
            val member =
                member(FakeSpool(), alice, bob).let { base ->
                    ScopeSync(
                        registry = ScopeRegistry({ alice }, { listOf(ScopeRoots(bob, pairwiseRoot)) }),
                        dialer = rejecting,
                        store = base.custody,
                        selfId = { alice },
                        urls = { listOf(url) },
                        canCarry = { _, _ -> true },
                        deliver = { _, _, _ -> ScopeSync.Bridged.ADMITTED },
                        clock = { now },
                        jitter = { 0L },
                    )
                }

            member.start(backgroundScope)
            pump()

            val status = member.status().single()
            assertFalse(status.connected)
            assertEquals("close 4001 auth", status.lastError)
            member.stop()
        }

    @Test
    fun `a spool that answers Retry-After is not dialled again before it asked`() =
        runTest {
            // A spool at its connection cap refuses the upgrade (503) and says how long to stay away.
            // The default backoff would dial ~7 times in the first two minutes, and each of those costs
            // its reverse proxy a full TLS handshake for a refusal the daemon makes for free.
            val refused = DialLog(retryAfterMs = 30_000L)
            val plain = DialLog(retryAfterMs = null)
            for (log in listOf(refused, plain)) {
                val sync = busyRelay(log)
                sync.start(backgroundScope)
                pump(rounds = 200)
                sync.stop()
            }

            val gaps = refused.at.zipWithNext { a, b -> b - a }
            // A floor, not a replacement, and the jitter survives it: the first wait is the spool's 30 s
            // winning over the backoff, plus the fixed jitter this test injects.
            assertEquals("honoured the spool's ask over the initial backoff", 30_250L, gaps.first())
            assertTrue("never dialled sooner than asked", gaps.all { it >= 30_000L })
            // Once the exponential backoff overtakes the floor it keeps growing — a floor that pinned
            // every wait at 30 s would make a long outage *more* expensive than doing nothing.
            assertTrue("the backoff still grows underneath", gaps.any { it > 30_250L })
            assertEquals("the control run keeps its own first retry", 2_250L, plain.at.zipWithNext { a, b -> b - a }.first())
            assertTrue("and dials more often for it", plain.at.size > refused.at.size)
        }

    @Test
    fun `a socket that will not open at all is reported as unreachable`() =
        runTest {
            val dead =
                object : SpoolDialer {
                    override suspend fun dial(url: String): SpoolSocket? = null
                }
            val member =
                ScopeSync(
                    registry = ScopeRegistry({ alice }, { listOf(ScopeRoots(bob, pairwiseRoot)) }),
                    dialer = dead,
                    store = FakeCustody(),
                    selfId = { alice },
                    urls = { listOf(url) },
                    canCarry = { _, _ -> true },
                    deliver = { _, _, _ -> ScopeSync.Bridged.ADMITTED },
                    clock = { now },
                    jitter = { 0L },
                )

            member.start(backgroundScope)
            pump()

            assertEquals(ScopeSync.UNREACHABLE, member.status().single().lastError)
            member.stop()
        }

    /**
     * A socket that opens and then dies before any hello, the way a validated-but-dead Wi-Fi ends every
     * dial: open for [aliveMs], then closed with the dialer's `unreachable` verdict. Records when each
     * dial happened and when each socket died, so the reconnect backoff is observable.
     */
    @Test
    fun `an idle converged relay reads custody once per tick, not per reconcile`() =
        runTest {
            // The 15 s reconcile used to wake every worker whether or not its scope table changed, and each
            // wake ran a full custody read per scope: four rounds a minute on a converged, idle relay.
            val spool = FakeSpool()
            val member = member(spool, alice, bob)
            member.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            member.sync.start(backgroundScope)
            pump(rounds = 8)
            assertTrue(
                member.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .converged,
            )

            val reads = member.custody.liveFramesReads
            pump(rounds = 120) // two ticks; eight of the old reconcile wakes
            assertEquals("one custody read per 60 s tick", reads + 2, member.custody.liveFramesReads)
            member.sync.stop()
        }

    @Test
    fun `one custody read serves every scope in a round`() =
        runTest {
            val spool = FakeSpool()
            val group = GroupScopeRoots("g-00112233445566778899aabb", setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val member = member(spool, alice, bob, groups = listOf(group))
            member.sync.start(backgroundScope)
            pump(rounds = 8)
            assertEquals(
                2,
                member.sync
                    .status()
                    .single()
                    .scopes.size,
            )

            val reads = member.custody.liveFramesReads
            pump(rounds = 60) // one tick, two scopes
            assertEquals("the round reads custody once, not once per scope", reads + 1, member.custody.liveFramesReads)
            member.sync.stop()
        }

    @Test
    fun `an unchanged digest does not wake the heal, a changed one heals at once`() =
        runTest {
            val spool = FakeSpool()
            val member = member(spool, alice, bob)
            member.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            member.sync.start(backgroundScope)
            pump(rounds = 8)
            val reads = member.custody.liveFramesReads

            // The spool's unsolicited fan-out repeats an anchor we already hold: nothing to look at.
            spool.announce(scopeHex(alice, bob))
            pump(rounds = 3)
            assertEquals("a repeated digest is not a reason to heal", reads, member.custody.liveFramesReads)

            // A digest that moved is — the round runs on the digest, not on the tick.
            spool.expire(scopeHex(alice, bob), spool.liveIds(scopeHex(alice, bob)).single())
            pump(rounds = 3)
            assertTrue("a moved digest heals inside the tick", member.custody.liveFramesReads > reads)
            member.sync.stop()
        }

    @Test
    fun `a digest that lands while a listing is in flight survives the round and the next round lists again`() =
        runTest {
            // #322: the pump stores a digest off the round's lock. One that lands while the LIST is in flight
            // counts a blob the listing predates; re-anchoring over it on the listing's fold left the anchor
            // equal to our own, and no round — the tick included — ever listed that blob.
            val spool = FakeSpool()
            val member = member(spool, alice, bob)
            val scope = scopeHex(alice, bob)
            member.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            member.sync.start(backgroundScope)
            pump(rounds = 8)
            assertEquals("converged before the race", 1, spool.liveIds(scope).size)

            spool.holdLists(scope)
            spool.gossipDigest(scope, 0x5eedL) // the anchor moves, so the next round lists
            pump(rounds = 3)
            assertEquals("the round's LIST is in flight", 1, spool.heldLists())
            val listsBefore = spool.listsFor(scope)

            // A blob the member takes no event for lands behind the LIST, and the spool says so.
            val id = spool.plantGarbage(scope, "not a sealed frame".toByteArray())
            spool.announce(scope)
            pump(rounds = 1)
            spool.releaseLists() // answered with the live set from before the plant
            pump(rounds = 10)

            assertTrue("the round after the stale listing lists again", spool.listsFor(scope) > listsBefore)
            assertEquals("the blob the digest counted is pulled, inside the tick", 1, spool.pulled.count { it == id })
            assertEquals("and quarantined", 1L, member.metrics.spool().spoolInvalid)

            pump(rounds = 70) // past a timed round
            assertEquals("asked for exactly once", 1, spool.pulled.count { it == id })
            member.sync.stop()
        }

    @Test
    fun `a dead relay backs off to fifteen minutes and a new network starts it over`() =
        runTest {
            // ~1,440 dials a day at the old 60 s ceiling, each a DNS lookup, a TCP connect and a TLS handshake
            // on a radio that could sleep; the long tier makes it ~100 and a route change still dials at once.
            val relay = DeadRelay(this)
            val sync = lone(relay)
            sync.start(backgroundScope)
            pump(rounds = 3_200)

            val gaps = relay.gaps()
            assertEquals("the status names when the last dial began", now, sync.status().single().lastDialAt)
            assertEquals("the first tier is the curve it always was", listOf(2_000L, 4_000L, 8_000L), gaps.take(3))
            assertTrue("the first tier's ceiling is a minute", 60_000L in gaps)
            assertTrue("then the long tier doubles on", gaps.containsAll(listOf(120_000L, 240_000L, 480_000L)))
            assertEquals("to a quarter of an hour", 900_000L, gaps.last())

            val before = relay.dialedAt.size
            sync.onRouteChanged()
            pump(rounds = 1)
            assertEquals("a new network dials at once", before + 1, relay.dialedAt.size)
            pump(rounds = 3)
            assertEquals("and the backoff is the first step again", 2_000L, relay.gaps().last())
            sync.stop()
        }

    @Test
    fun `Retry-After still floors the long tier`() =
        runTest {
            val log = DialLog(retryAfterMs = 30_000L)
            val sync = busyRelay(log)
            sync.start(backgroundScope)
            pump(rounds = 3_600)
            sync.stop()

            val gaps = log.at.zipWithNext { a, b -> b - a }
            assertEquals(30_250L, gaps.first())
            assertTrue("never sooner than the spool asked", gaps.all { it >= 30_000L })
            assertEquals("and the long tier runs above the floor", 900_250L, gaps.last())
        }

    @Test
    fun `no route means no dial until one appears`() =
        runTest {
            // A dial with no validated route can only fail, and would count against a relay that did nothing.
            val relay = DeadRelay(this)
            var online = false
            val sync = lone(relay, online = { online })
            sync.start(backgroundScope)
            pump(rounds = 90)
            assertTrue("dialled with no route: ${relay.dialedAt}", relay.dialedAt.isEmpty())
            assertNull("no verdict was invented", sync.status().single().lastError)
            assertNull("and no dial was stamped", sync.status().single().lastDialAt)

            online = true
            sync.onRouteChanged()
            pump(rounds = 1)
            assertEquals("the new route is dialled at once", 1, relay.dialedAt.size)
            sync.stop()
        }

    @Test
    fun `an offline phone keeps the relay's last verdict`() =
        runTest {
            val relay = DeadRelay(this)
            var online = true
            val sync = lone(relay, online = { online })
            sync.start(backgroundScope)
            pump(rounds = 2)
            assertEquals(ScopeSync.UNREACHABLE, sync.status().single().lastError)
            val dials = relay.dialedAt.size

            online = false
            pump(rounds = 300)
            assertEquals("no dial while offline", dials, relay.dialedAt.size)
            assertEquals("the verdict is the relay's, not the phone's", ScopeSync.UNREACHABLE, sync.status().single().lastError)
            sync.stop()
        }

    private inner class BlackHole(
        private val scope: TestScope,
        private val aliveMs: Long,
    ) : SpoolDialer {
        val dialedAt = mutableListOf<Long>()
        val diedAt = mutableListOf<Long>()

        override suspend fun dial(url: String): SpoolSocket {
            dialedAt += scope.testScheduler.currentTime
            val ch = Channel<ByteArray>(Channel.UNLIMITED)
            var dead = false
            scope.backgroundScope.launch {
                delay(aliveMs)
                dead = true
                diedAt += scope.testScheduler.currentTime
                ch.close()
            }
            return object : SpoolSocket {
                override val incoming get() = ch
                override val closeReason get() = if (dead) ScopeSync.UNREACHABLE else null

                override fun send(bytes: ByteArray) = !dead

                override fun close(
                    code: Int,
                    reason: String,
                ) {
                    ch.close()
                }
            }
        }

        /** Reconnect waits, in ms: each dial minus the death of the socket before it. */
        fun gaps(): List<Long> = dialedAt.drop(1).mapIndexed { i, at -> at - diedAt[i] }
    }

    private fun TestScope.lone(
        dialer: SpoolDialer,
        urls: List<String> = listOf(url),
        online: () -> Boolean = { true },
        field: FieldRecorder = FieldRecorder.NONE,
    ): ScopeSync =
        ScopeSync(
            registry = ScopeRegistry({ alice }, { listOf(ScopeRoots(bob, pairwiseRoot)) }),
            dialer = dialer,
            store = FakeCustody(),
            selfId = { alice },
            urls = { urls },
            canCarry = { _, _ -> true },
            deliver = { _, _, _ -> ScopeSync.Bridged.ADMITTED },
            online = online,
            clock = { now },
            jitter = { 0L },
            field = field,
        )

    /** What a member wrote to the field log, in order. */
    private class FieldLines : FieldRecorder {
        private val events = mutableListOf<FieldEvent>()

        override fun record(event: FieldEvent) {
            synchronized(events) { events += event }
        }

        fun <T : FieldEvent> of(kind: Class<T>): List<T> = synchronized(events) { events.filterIsInstance(kind) }
    }

    @Test
    fun `the field log keeps a spool's hello and how its session ended, under the relay's redacted url`() =
        runTest {
            val spool = FakeSpool()
            val lines = FieldLines()
            val holder = member(spool, alice, bob, urls = listOf("$url?k=secret"), field = lines)

            holder.sync.start(backgroundScope)
            pump()
            val up = lines.of(FieldEvent.SpoolUp::class.java).single()
            assertEquals(url, up.relay)
            assertEquals(0, up.fails)
            assertTrue("this spool carries attachments", up.attachments)

            spool.dropSockets()
            pump(rounds = 30)
            val down = lines.of(FieldEvent.SpoolDown::class.java).single()
            assertEquals(url, down.relay)
            assertEquals("the spool's end, not ours", SpoolVerdict.NONE, down.reason)
            assertFalse(down.ours)
            assertEquals("a dropped session reconnects and says hello again", 2, lines.of(FieldEvent.SpoolUp::class.java).size)
            assertEquals(emptyList<FieldEvent.SpoolFail>(), lines.of(FieldEvent.SpoolFail::class.java))
            holder.sync.stop()
        }

    @Test
    fun `the field log keeps each dial that never reached a hello, with its streak`() =
        runTest {
            val lines = FieldLines()
            val member = lone(DeadRelay(this), field = lines)

            member.start(backgroundScope)
            pump(rounds = 20)
            val fails = lines.of(FieldEvent.SpoolFail::class.java)
            assertTrue("dialled more than twice: ${fails.size}", fails.size >= 3)
            assertEquals(listOf(SpoolVerdict.UNREACHABLE), fails.map { it.reason }.distinct())
            assertEquals((1..fails.size).toList(), fails.map { it.streak })
            assertEquals(emptyList<FieldEvent.SpoolUp>(), lines.of(FieldEvent.SpoolUp::class.java))
            member.stop()
        }

    @Test
    fun `a refused upgrade is logged with its status and the spool's retry-after`() =
        runTest {
            val busy =
                object : SpoolDialer {
                    override suspend fun dial(url: String): SpoolSocket =
                        object : SpoolSocket {
                            private val ch = Channel<ByteArray>(Channel.UNLIMITED).also { it.close() }

                            override val incoming get() = ch
                            override val closeReason = "http 503"
                            override val retryAfterMs = 30_000L

                            override fun send(bytes: ByteArray) = false

                            override fun close(
                                code: Int,
                                reason: String,
                            ) = Unit
                        }
                }
            val lines = FieldLines()
            val member = lone(busy, field = lines)

            member.start(backgroundScope)
            pump(rounds = 2)
            val fail = lines.of(FieldEvent.SpoolFail::class.java).first()
            assertEquals(SpoolVerdict.HTTP, fail.reason)
            assertEquals(503, fail.code)
            assertEquals(30_000L, fail.retryAfterMs)
            assertEquals(1, fail.streak)
            member.stop()
        }

    /** A relay nobody answers at: every dial is the dialer's `unreachable` verdict, logged by the clock. */
    private inner class DeadRelay(
        private val scope: TestScope,
    ) : SpoolDialer {
        val dialedAt = mutableListOf<Long>()

        override suspend fun dial(url: String): SpoolSocket? {
            dialedAt += scope.testScheduler.currentTime
            return null
        }

        override suspend fun fetchSoftware(url: String): SpoolSoftware? = null

        fun gaps(): List<Long> = dialedAt.zipWithNext { a, b -> b - a }
    }

    @Test
    fun `a socket that dies before the hello is unreachable and never counts as connected`() =
        runTest {
            // Work item 50: the P7 sat on a public Wi-Fi Android had validated that black-holed the relay
            // host. Each dial held a socket for the whole connect timeout, and "a socket exists" was what
            // the status called connected — so the plane, the header and every coverage rule said live
            // about a relay that had never said a word.
            val route = BlackHole(this, aliveMs = 1_500L)
            val member = lone(route)

            member.start(backgroundScope)
            repeat(40) {
                pump(rounds = 1)
                assertFalse("connected at t=${testScheduler.currentTime}", member.status().single().connected)
            }

            val status = member.status().single()
            assertEquals(ScopeSync.UNREACHABLE, status.lastError)
            assertTrue("failures keep counting: ${status.dialFailures}", status.dialFailures >= 3)
            // Still a failed session each time, so the backoff still grows rather than dialling once a second.
            assertEquals(listOf(2_000L, 4_000L, 8_000L), route.gaps().take(3))
            member.stop()
        }

    @Test
    fun `a socket that opens and never says hello is dropped as no_hello, and a real hello clears it`() =
        runTest {
            // A proxy that accepts the upgrade and forwards it nowhere. Before, the handshake timeout left
            // `lastError` untouched, so the row read "Connecting…" for as long as the condition lasted.
            var silent = true
            val spool = FakeSpool()
            val dialer =
                object : SpoolDialer {
                    override suspend fun dial(url: String): SpoolSocket {
                        if (!silent) return spool.dial(url)
                        val ch = Channel<ByteArray>(Channel.UNLIMITED)
                        return object : SpoolSocket {
                            override val incoming get() = ch

                            override fun send(bytes: ByteArray) = true

                            override fun close(
                                code: Int,
                                reason: String,
                            ) {
                                ch.close()
                            }
                        }
                    }
                }
            val member = lone(dialer)

            member.start(backgroundScope)
            repeat(19) {
                pump(rounds = 1)
                assertFalse(member.status().single().connected)
            }
            pump(rounds = 3) // past the 20 s handshake timeout
            val dropped = member.status().single()
            assertFalse(dropped.connected)
            assertEquals(ScopeSync.NO_HELLO, dropped.lastError)
            assertEquals(1, dropped.dialFailures)

            silent = false
            // The dial already in flight is a second silent socket: it sits out its own 20 s, then the
            // grown backoff, and only the dial after that meets a spool.
            pump(rounds = 30)
            val back = member.status().single()
            assertTrue("reconnected to a spool that says hello", back.connected)
            assertNull("a completed hello is the whole condition, no request needed", back.lastError)
            assertEquals(0, back.dialFailures)
            member.stop()
        }

    @Test
    fun `a new default network re-dials a failing relay at once and starts its backoff over`() =
        runTest {
            // Leaving the Wi-Fi that swallowed the socket used to recover only at the end of whatever
            // backoff the dead route had earned — up to a minute — while the phone already had a good one.
            val route = BlackHole(this, aliveMs = 1_500L)
            val member = lone(route)

            member.start(backgroundScope)
            pump(rounds = 12) // dials at 0, 3.5 and 9 s; the third socket died at 10.5 s, the next dial is due at 18.5 s
            assertEquals(3, route.dialedAt.size)

            member.onRouteChanged()
            pump(rounds = 1)
            assertEquals("dialled on the nudge, not at the end of the 8 s wait", 12_000L, route.dialedAt.last())

            pump(rounds = 6)
            // That dial failed too, and the backoff that follows it is the *first* step again, not the fourth.
            assertEquals(2_000L, route.gaps().last())
            member.stop()
        }

    @Test
    fun `a route change never shortens a spool's Retry-After`() =
        runTest {
            // A spool at its connection cap said 30 s. A new network changes nothing about its load, so the
            // nudge that shortens our own backoff leaves its ask exactly where it was.
            val log = DialLog(retryAfterMs = 30_000L)
            val sync = busyRelay(log)

            sync.start(backgroundScope)
            pump(rounds = 5)
            sync.onRouteChanged()
            pump(rounds = 40)

            assertEquals("the second dial waited out the floor", 30_250L, log.at[1] - log.at[0])
            sync.stop()
        }

    @Test
    fun `a route change while a relay is connected does not cost it an extra dial later`() =
        runTest {
            // A worker with a live session ignores the nudge; and when that session later ends on the
            // spool's terms, the reconnect is the ordinary first backoff, not an instant re-dial with the
            // backoff reset by a token that sat in the channel for the whole session.
            val spool = FakeSpool()
            val log = SessionLog(spool, testScheduler)
            val member = member(spool, alice, bob, dialer = log)

            member.sync.start(backgroundScope)
            pump()
            assertTrue(
                member.sync
                    .status()
                    .single()
                    .connected,
            )
            member.sync.onRouteChanged()
            pump()
            assertEquals("no re-dial while connected", 1, log.dialedAt.size)

            spool.dropSockets()
            pump(rounds = 5)
            assertEquals(2, log.dialedAt.size)
            assertEquals("a reached session reconnects after MIN_BACKOFF, untouched by the stale nudge", 1_000L, log.gaps().single())
            member.sync.stop()
        }

    @Test
    fun `a frames-only relay that is up and a photo relay that is dead read as exactly that`() =
        runTest {
            // The field shape behind work item 50 and the chat's loading hint: two relays configured, the
            // one that carries photos black-holed, the frames-only one fine. The status must show one
            // connected relay with no attachment budget and one unreachable — not two connected relays.
            val framesOnly = FakeSpool(attachments = false)
            val photos = "ws://photos.test/spool/v1"
            val dead = BlackHole(this, aliveMs = 1_500L)
            val dialer =
                object : SpoolDialer {
                    override suspend fun dial(url: String): SpoolSocket = if (url == photos) dead.dial(url) else framesOnly.dial(url)
                }
            val member = lone(dialer, urls = listOf(url, photos))

            member.start(backgroundScope)
            pump(rounds = 20)

            val byUrl = member.status().associateBy { it.url }
            val up = byUrl.getValue(url)
            assertTrue(up.connected)
            assertNull("a frames-only relay advertises no budget", up.maxAttachBytes)
            assertNull(up.lastError)
            val down = byUrl.getValue(photos)
            assertFalse(down.connected)
            assertEquals(ScopeSync.UNREACHABLE, down.lastError)
            assertTrue(down.dialFailures >= 2)
            member.stop()
        }

    @Test
    fun `a sub record carries no more entries than the spool's advertised maxScopes`() =
        runTest {
            // Revision 110: `maxScopes` bounds one record, not a connection; a later record adds the rest.
            val spool = FakeSpool(maxScopes = 1)
            val group = GroupScopeRoots("g-00112233445566778899aabb", setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val holder = member(spool, alice, bob, groups = listOf(group))

            holder.sync.start(backgroundScope)
            pump(rounds = 70)

            assertEquals("both scopes, one record each", 2, spool.subscribedScopes.size)
            assertTrue(spool.subRecordSizes.isNotEmpty() && spool.subRecordSizes.all { it <= 1 })
            assertNull(
                "and no refusal to show for it",
                holder.sync
                    .status()
                    .single()
                    .lastError,
            )
            holder.sync.stop()
        }

    @Test
    fun `a scope the spool refused is parked, not asked for again every tick`() =
        runTest {
            // The daemon's cap is spool-wide, so the client cannot know in advance which SUB will be the
            // one over it: the refusal is the signal, and it must not be re-provoked on every 60 s tick.
            val spool = FakeSpool(scopeQuota = 1)
            val group = GroupScopeRoots("g-00112233445566778899aabb", setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            // The park is measured on the member's own clock, so this one has to move with virtual time.
            val holder = member(spool, alice, bob, groups = listOf(group), clock = { now + testScheduler.currentTime })

            holder.sync.start(backgroundScope)
            pump(rounds = 200)
            val refused = spool.subAttempts.keys.single { it !in spool.subscribedScopes }
            assertEquals("asked once, then parked", 1, spool.subAttempts[refused])
            assertEquals(
                SpoolErrCode.QUOTA,
                holder.sync
                    .status()
                    .single()
                    .lastError,
            )

            pump(rounds = 200) // past the 5 min park: one more try, then parked again
            assertEquals(2, spool.subAttempts[refused])
            holder.sync.stop()
        }

    @Test
    fun `a refusal the spool repeats in one session is one field log line`() =
        runTest {
            val spool = FakeSpool(scopeQuota = 1)
            val group = GroupScopeRoots("g-00112233445566778899aabb", setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val lines = FieldLines()
            val holder = member(spool, alice, bob, groups = listOf(group), clock = { now + testScheduler.currentTime }, field = lines)

            holder.sync.start(backgroundScope)
            pump(rounds = 400) // refused, parked, asked again past the 5 min park and refused again
            val refused = spool.subAttempts.keys.single { it !in spool.subscribedScopes }
            assertEquals("the spool refused it twice", 2, spool.subAttempts[refused])
            assertEquals(listOf(SpoolVerdict.QUOTA), lines.of(FieldEvent.SpoolErr::class.java).map { it.code })
            holder.sync.stop()
        }

    @Test
    fun `a spool's retryMs on a refusal is a hint inside our own window, never a permanent park`() =
        runTest {
            val spool = FakeSpool(scopeQuota = 1, quotaRetryMs = 10L * 24 * 60 * 60_000L)
            val group = GroupScopeRoots("g-00112233445566778899aabb", setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val holder = member(spool, alice, bob, groups = listOf(group), clock = { now + testScheduler.currentTime })

            holder.sync.start(backgroundScope)
            pump(rounds = 3700) // just past the one-hour cap
            val refused = spool.subAttempts.keys.single { it !in spool.subscribedScopes }

            assertEquals("ten days asked for, one hour granted", 2, spool.subAttempts[refused])
            holder.sync.stop()
        }

    @Test
    fun `a spool whose maxRecord cannot carry a sub is dropped and reported, not shown connected forever`() =
        runTest {
            // Large enough for our 12-byte hello reply — the handshake passes — and too small for a SUB.
            val spool = FakeSpool(maxRecord = 32)
            val log = SessionLog(spool, testScheduler)
            val holder = member(spool, alice, bob, dialer = log)

            holder.sync.start(backgroundScope)
            pump(rounds = 12)

            assertEquals(
                SpoolErrCode.TOO_LARGE,
                holder.sync
                    .status()
                    .single()
                    .lastError,
            )
            assertFalse(
                holder.sync
                    .status()
                    .single()
                    .connected,
            )
            assertTrue(spool.subscribedScopes.isEmpty())
            // A session we had to abort is not a reached one: the reconnect backoff grows.
            assertEquals(listOf(2_000L, 4_000L), log.gaps().take(2))
            holder.sync.stop()
        }

    @Test
    fun `a spool that goes quiet after the handshake is dropped after three unanswered requests`() =
        runTest {
            val spool = FakeSpool()
            spool.mute()
            val log = SessionLog(spool, testScheduler)
            val holder = member(spool, alice, bob, dialer = log)
            // Something to ask about, so each heal round issues a request the spool then swallows.
            spool.plantGarbage(scopeHex(alice, bob), "never served".toByteArray())

            holder.sync.start(backgroundScope)
            // An unanswered LIST re-marks its scope, so the heal loop keeps asking; each LIST times out at
            // 30 s, so the third strike lands at 90 s and the redial two seconds later.
            pump(rounds = 120)

            assertEquals("the first socket was dropped and a second dialled", 2, log.dialedAt.size)
            assertTrue(spool.swallowed.count { it == SpoolRecordType.LIST } >= 3)
            assertEquals("and not dialled again a second later", 2_000L, log.gaps().single())
            // Still the diagnosis while the second session runs: the spool answered the hello again, but
            // "connected" would be the lie the relay row told for the whole first session.
            assertEquals(
                SpoolConnection.UNRESPONSIVE,
                holder.sync
                    .status()
                    .single()
                    .lastError,
            )

            // Until it demonstrably talks again — one answered request, and the verdict is retired.
            spool.unmute()
            pump(rounds = 70)
            assertNull(
                holder.sync
                    .status()
                    .single()
                    .lastError,
            )
            assertEquals("its garbage was pulled once the spool answered", 1, holder.metrics.spool().spoolInvalid)
            holder.sync.stop()
        }

    @Test
    fun `a garbage blob at the spool is quarantined once, never delivered, never re-pulled`() =
        runTest {
            val spool = FakeSpool()
            val victim = member(spool, bob, alice)
            spool.plantGarbage(scopeHex(bob, alice), "not a sealed frame".toByteArray())

            victim.sync.start(backgroundScope)
            pump()
            val afterFirst = victim.metrics.spool().spoolInvalid
            pump()

            assertTrue("the garbage must be quarantined", afterFirst >= 1)
            assertTrue("nothing forged is ever delivered", victim.delivered.isEmpty())
            assertEquals("a quarantined id is never re-pulled", afterFirst, victim.metrics.spool().spoolInvalid)
            assertEquals(0, victim.metrics.spool().spoolBridged)
            victim.sync.stop()
        }

    @Test
    fun `a blob over the bound we declared at sub is quarantined, never buffered`() =
        runTest {
            val spool = FakeSpool()
            val victim = member(spool, bob, alice)
            // Bigger than the `maxBlob` this scope declares at SUB, so it can never be a frame we hold —
            // but the spool still lists it, so merely dropping it would diverge the digests forever.
            val id = spool.plantGarbage(scopeHex(bob, alice), ByteArray(200_000))

            victim.sync.start(backgroundScope)
            pump()
            val afterFirst = victim.metrics.spool().spoolInvalid
            pump()

            assertTrue("an oversize answer must still be accounted", afterFirst >= 1)
            assertTrue(victim.delivered.isEmpty())
            assertEquals("a quarantined id is never re-pulled", afterFirst, victim.metrics.spool().spoolInvalid)
            assertEquals("...so it is asked for exactly once", 1, spool.pulled.count { it == id })
            victim.sync.stop()
        }

    @Test
    fun `an oversize live event never reaches the quarantine set`() =
        runTest {
            val spool = FakeSpool()
            val victim = member(spool, bob, alice)
            val scope = unhex(scopeHex(bob, alice))

            victim.sync.start(backgroundScope)
            pump()
            // An event is unsolicited by design, so nothing correlates it — without a size gate a flood
            // of these evicts genuine entries from the bounded per-scope sets `accept` writes.
            repeat(20) { n ->
                spool.gossip(
                    SpoolCodec.encode(
                        SpoolEvent(
                            t = SpoolRecordType.EVENT,
                            scope = scope,
                            blobId = sha256(byteArrayOf(n.toByte())),
                            data = ByteArray(200_000),
                        ),
                    ),
                )
            }
            pump()

            assertEquals("an oversize event is not ours to quarantine", 0, victim.metrics.spool().spoolInvalid)
            assertTrue(victim.delivered.isEmpty())
            victim.sync.stop()
        }

    @Test
    fun `a blob whose sender fails the mesh carry gate is quarantined, not delivered`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice, carryGate = { _, _ -> false })
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)

            // Pushed before the receiver connects, so m1 reaches it by SUB → LIST → pull: the pull path is
            // the one C-9.3-1 quarantines on. (Arriving as a live event instead, it is released and dropped.)
            sender.sync.start(backgroundScope)
            pump()
            receiver.sync.start(backgroundScope)
            pump()

            assertTrue(receiver.delivered.isEmpty())
            assertFalse(receiver.custody.has(fid("m1")))
            assertTrue(receiver.metrics.spool().spoolInvalid >= 1)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a blob whose frame id is not canonical is quarantined, never accounted and never pulled again`() =
        runTest {
            // #178: on Android the twin's id binds as the real one's, so had it reached custody, `store.has` would answer
            // for the real frame, §9.6 would never account the blob and every connection would pull it again. It is
            // refused at the open instead, before the carry gate, and quarantined.
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.custody.store(dmFrame("\uFEFF" + fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.stop()

            receiver.sync.start(backgroundScope)
            pump()
            assertEquals("each blob pulled once", 2, spool.pulled.size)
            assertEquals(listOf(fid("m1")), receiver.delivered.map { it.id })
            assertEquals(1, receiver.metrics.spool().spoolInvalid)
            assertEquals("only the real frame bridged", 1, receiver.metrics.spool().spoolBridged)
            assertEquals("the twin is never accounted", 0, receiver.metrics.spool().spoolAccounted)

            repeat(3) {
                spool.dropSockets()
                pump(rounds = 120)
            }
            assertEquals("the quarantine outlives every reconnect", 2, spool.pulled.size)
            assertEquals(listOf(fid("m1")), receiver.delivered.map { it.id })
            receiver.sync.stop()
        }

    @Test
    fun `a garbage live event is dropped, not quarantined — the listing that names it is what quarantines it`() =
        runTest {
            val spool = FakeSpool()
            val victim = member(spool, bob, alice)
            val scope = unhex(scopeHex(bob, alice))
            val garbage = "not a sealed frame".toByteArray()
            val id = hex(sha256(garbage))

            victim.sync.start(backgroundScope)
            pump()
            // Under the size gate, so it reaches `accept` and fails there. C-9.3-1 is written for a
            // *pulled* blob: an id nobody asked for cannot start the re-pull loop the invalid set stops,
            // and letting it in would hand the spool a way to evict the entries that matter.
            spool.gossip(SpoolCodec.encode(SpoolEvent(t = SpoolRecordType.EVENT, scope = scope, blobId = unhex(id), data = garbage)))
            pump()
            assertEquals("an unsolicited failure is not ours to quarantine", 0, victim.metrics.spool().spoolInvalid)
            assertEquals(
                0,
                victim.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .invalidCount,
            )

            // The spool really holds it: the listing names it, the pull path quarantines it — once.
            spool.plantGarbage(scopeHex(bob, alice), garbage)
            spool.announce(scopeHex(bob, alice))
            pump()
            pump()

            assertEquals(1, victim.metrics.spool().spoolInvalid)
            assertEquals("asked for exactly once", 1, spool.pulled.count { it == id })
            assertTrue(victim.delivered.isEmpty())
            victim.sync.stop()
        }

    @Test
    fun `a hostile event for a genuine id does not block the pull of that id`() =
        runTest {
            val spool = FakeSpool()
            val victim = member(spool, bob, alice)
            val frame = dmFrame(fid("m1"), from = alice, to = bob, sentAt = now)
            val blob =
                ScopeCrypto.seal(
                    ScopeCrypto.dmSealKeys(pairwiseRoot, alice, bob),
                    ScopeCrypto.dmScopeId(pairwiseRoot, alice, bob),
                    frame.sig,
                    frame.signed,
                )
            val id = hex(ScopeCrypto.blobId(blob))
            val scope = unhex(scopeHex(bob, alice))

            victim.sync.start(backgroundScope)
            pump()
            // The event claims m1's id with bytes that do not open. If the claim were kept — or the id
            // quarantined — the genuine blob behind that id could never be pulled on this connection.
            spool.gossip(
                SpoolCodec.encode(SpoolEvent(t = SpoolRecordType.EVENT, scope = scope, blobId = unhex(id), data = ByteArray(64) { 9 })),
            )
            pump()
            spool.plantGarbage(scopeHex(bob, alice), blob) // "garbage" to the fake; a real sealed frame to bob
            spool.announce(scopeHex(bob, alice))
            pump()

            assertEquals(listOf(fid("m1")), victim.delivered.map { it.id })
            assertEquals(1, victim.metrics.spool().spoolBridged)
            assertEquals(0, victim.metrics.spool().spoolInvalid)
            victim.sync.stop()
        }

    @Test
    fun `an event flood cannot evict a delivered id from the per-connection guard`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            val scope = unhex(scopeHex(bob, alice))
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals(1, receiver.metrics.spool().spoolBridged)

            // More garbage than the guard holds. Every one of these claims a slot and fails; if a claim
            // could evict, m1 would be pushed out and — once custody sweeps it — pulled and bridged again.
            repeat(600) { n ->
                val junk = ByteArray(32) { (it + n).toByte() }
                spool.gossip(SpoolCodec.encode(SpoolEvent(t = SpoolRecordType.EVENT, scope = scope, blobId = sha256(junk), data = junk)))
            }
            pump()
            receiver.custody.sweep(fid("m1"))
            pump(rounds = 120)

            assertEquals("m1 stayed guarded — bridged once, not once more after the sweep", 1, receiver.metrics.spool().spoolBridged)
            assertEquals(0, receiver.metrics.spool().spoolInvalid)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a quarantined id the spool drops leaves the invalid set with it`() =
        runTest {
            val spool = FakeSpool()
            val victim = member(spool, bob, alice)
            val g1 = spool.plantGarbage(scopeHex(bob, alice), "garbage one".toByteArray())
            spool.plantGarbage(scopeHex(bob, alice), "garbage two".toByteArray())

            victim.sync.start(backgroundScope)
            pump()
            assertEquals(
                2,
                victim.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .invalidCount,
            )

            // The quarantine exists to stop a re-pull; an id the listing no longer names cannot be
            // re-pulled, so holding it any longer only denies a clean re-push after the garbage expired.
            spool.expire(scopeHex(bob, alice), g1)
            pump(rounds = 70)

            assertEquals(
                1,
                victim.sync
                    .status()
                    .single()
                    .scopes
                    .single()
                    .invalidCount,
            )
            assertEquals("the entry that left was the one the spool dropped", 1, spool.pulled.count { it == g1 })
            victim.sync.stop()
        }

    @Test
    fun `a spool listing more ids than a conforming one can hold is refused, not pulled from`() =
        runTest {
            // Well past §12.2's default `maxFrames` (400) and the set bound (512) the client tracks with,
            // but comfortably inside the 128 KiB record cap that was the only bound on it.
            val spool = FakeSpool(listingPadding = 600)
            val victim = member(spool, bob, alice)
            spool.plantGarbage(scopeHex(bob, alice), "forces a listing".toByteArray())

            victim.sync.start(backgroundScope)
            pump(rounds = 70)

            assertTrue("nothing from that listing is pulled", spool.pulled.isEmpty())
            assertEquals(
                ScopeSync.OVERLONG_LISTING,
                victim.sync
                    .status()
                    .single()
                    .lastError,
            )
            assertTrue(victim.metrics.spool().spoolErrors >= 1)
            assertEquals("and nothing quarantined on its say-so", 0, victim.metrics.spool().spoolInvalid)
            victim.sync.stop()
        }

    @Test
    fun `a spool listing more tombstones than the count bound is refused too`() =
        runTest {
            val spool = FakeSpool(tombstonePadding = 1100)
            val victim = member(spool, bob, alice)
            spool.plantGarbage(scopeHex(bob, alice), "forces a listing".toByteArray())

            victim.sync.start(backgroundScope)
            pump(rounds = 70)

            assertTrue(spool.pulled.isEmpty())
            assertEquals(
                ScopeSync.OVERLONG_LISTING,
                victim.sync
                    .status()
                    .single()
                    .lastError,
            )
            victim.sync.stop()
        }

    @Test
    fun `a listing inside the bound is worked whole — the threshold is a refusal, not a truncation`() =
        runTest {
            val spool = FakeSpool(listingPadding = 100)
            val victim = member(spool, bob, alice)
            val id = spool.plantGarbage(scopeHex(bob, alice), "garbage".toByteArray())

            victim.sync.start(backgroundScope)
            pump()

            assertEquals("the round ran: the garbage it named was pulled and quarantined", 1, spool.pulled.count { it == id })
            assertEquals(1, victim.metrics.spool().spoolInvalid)
            assertNull(
                victim.sync
                    .status()
                    .single()
                    .lastError,
            )
            victim.sync.stop()
        }

    @Test
    fun `an expired frame is never pushed — the outward dead-on-arrival guard`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob, custody = FakeCustody(ttlMs = Long.MAX_VALUE / 2))
            // Held locally (the custody TTL here is generous) but already past the scope's 48 h horizon.
            sender.custody.store(
                dmFrame(fid("old"), from = alice, to = bob, sentAt = now - ScopeRegistry.DEFAULT_TTL_MS),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.custody.store(dmFrame(fid("fresh"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)

            sender.sync.start(backgroundScope)
            pump()

            assertEquals(1, spool.pushed.size)
            assertEquals(1, sender.metrics.spool().spoolPushed)
            sender.sync.stop()
        }

    @Test
    fun `a frame that fails the frame-set rule is never sealed into the scope`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val carol = "ccccccccccccccccccccccccce"
            sender.custody.store(dmFrame(fid("mine"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.custody.store(dmFrame(fid("theirs"), from = alice, to = carol, sentAt = now), ForwardStore.ORIGIN_SELF, now)

            sender.sync.start(backgroundScope)
            pump()

            assertEquals("only this scope's own DM may ride it", 1, spool.pushed.size)
            sender.sync.stop()
        }

    @Test
    fun `a profile crosses the DM scope, which is how a prekey reaches a peer off the radios`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.custody.store(profileFrame(FrameId.profileId(alice, now), from = alice, sentAt = now), ForwardStore.ORIGIN_SELF, now)

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals(listOf(FrameId.profileId(alice, now)), receiver.delivered.map { it.id })
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a co-member's profile crosses the group scope even with no DM session between them`() =
        runTest {
            val spool = FakeSpool()
            // carol shares only the group with bob — no DM scope exists between them, which is exactly the
            // case that stranded group sender-key seeds: the seed rides a ctl DM that needs carol's prekey.
            val groupId = "g-00112233445566778899aabb"
            val roster = setOf(alice, bob, carol)
            val group = GroupScopeRoots(groupId, roster, groupRoot, rootVersion = 1)
            val holder = member(spool, alice, bob, groups = listOf(group))
            val reader = member(spool, bob, alice, groups = listOf(group))
            holder.custody.store(profileFrame(FrameId.profileId(carol, now), from = carol, sentAt = now), ForwardStore.ORIGIN_RELAY, now)

            holder.sync.start(backgroundScope)
            reader.sync.start(backgroundScope)
            pump()

            assertEquals(listOf(FrameId.profileId(carol, now)), reader.delivered.map { it.id })
            holder.sync.stop()
            reader.sync.stop()
        }

    @Test
    fun `pull batches at the spool's maxPull and re-pulls the truncated remainder`() =
        runTest {
            val spool = FakeSpool(maxPull = 2)
            val holder = member(spool, alice, bob)
            val ids = (1..5).map { fid("m$it") }
            ids.forEach { holder.custody.store(dmFrame(it, from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now) }
            holder.sync.start(backgroundScope)
            pump()
            holder.sync.stop()

            val receiver = member(spool, bob, alice)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals("every blob arrives despite the 2-per-PULL cap", ids.toSet(), receiver.delivered.map { it.id }.toSet())
            receiver.sync.stop()
        }

    @Test
    fun `mines a hashcash stamp only when the spool demands one`() =
        runTest {
            val open = FakeSpool(powBits = 0)
            val gated = FakeSpool(powBits = 8)
            val a = member(open, alice, bob)
            val b = member(gated, alice, bob)

            a.sync.start(backgroundScope)
            b.sync.start(backgroundScope)
            pump()

            assertTrue("a PoW-free spool must not be handed a stamp", open.stamps.isEmpty())
            val stamp = gated.stamps[scopeHex(alice, bob)]
            assertTrue("the gated spool must get a valid stamp", stamp != null)
            a.sync.stop()
            b.sync.stop()
        }

    @Test
    fun `a scope the spool asks a stamp for is re-sent with one at once, with no error and no park`() =
        runTest {
            val spool = FakeSpool(powBits = 8)
            val hex = scopeHex(alice, bob)
            val member = member(spool, alice, bob)

            member.sync.start(backgroundScope)
            pump()

            assertEquals("asked bare, refused, asked again with a stamp", listOf(false, true), spool.subStamped.stampedFor(hex))
            assertEquals(1, spool.powRefusals[hex])
            assertTrue("subscribed well inside the 5 min park", hex in spool.subscribedScopes)
            assertNull(
                "a demand for a stamp is the protocol working, not a fault",
                member.sync
                    .status()
                    .single()
                    .lastError,
            )
            member.sync.stop()
        }

    @Test
    fun `a spool that already holds the scope is never sent a stamp`() =
        runTest {
            val spool = FakeSpool(powBits = 8)
            val hex = scopeHex(alice, bob)
            val first = member(spool, alice, bob)
            first.sync.start(backgroundScope)
            pump()
            first.sync.stop()
            val before = spool.subStamped.size

            // The peer's phone, on the same DM scope the spool now holds: no demand, so nothing to mine.
            val second = member(spool, bob, alice)
            second.sync.start(backgroundScope)
            pump()

            val later = spool.subStamped.drop(before).filter { it.first == hex }
            assertTrue("the peer subscribed", later.isNotEmpty())
            assertTrue("and never with a stamp", later.none { it.second })
            assertEquals("only the scope's creation met the gate", 1, spool.powRefusals[hex])
            second.sync.stop()
        }

    @Test
    fun `a reconnect to a spool that still holds the scope sends no stamp, one that shed it is asked again`() =
        runTest {
            val spool = FakeSpool(powBits = 8)
            val hex = scopeHex(alice, bob)
            val member = member(spool, alice, bob)
            member.sync.start(backgroundScope)
            pump()

            spool.dropSockets()
            pump(rounds = 40)
            assertEquals("the reconnect's SUB went bare and was taken", listOf(false, true, false), spool.subStamped.stampedFor(hex))

            spool.forget(hex)
            spool.dropSockets()
            pump(rounds = 40)
            assertEquals(listOf(false, true, false, false, true), spool.subStamped.stampedFor(hex))
            assertEquals(2, spool.powRefusals[hex])
            assertTrue("subscribed again", hex in spool.subscribedScopes)
            member.sync.stop()
        }

    @Test
    fun `a stamp the spool turns down parks the scope`() =
        runTest {
            val spool = FakeSpool(powBits = 8, rejectStamps = true)
            val hex = scopeHex(alice, bob)
            // The park is measured on the member's own clock, so this one has to move with virtual time.
            val member = member(spool, alice, bob, clock = { now + testScheduler.currentTime })

            member.sync.start(backgroundScope)
            pump(rounds = 200)

            assertEquals("asked bare, then with a stamp, then parked", listOf(false, true), spool.subStamped.stampedFor(hex))
            assertEquals(
                SpoolErrCode.POW,
                member.sync
                    .status()
                    .single()
                    .lastError,
            )
            member.sync.stop()
        }

    // --- Attachments, spec §4.5/§9.5 ---

    @Test
    fun `an image one member holds reaches the other through the spool`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            val receiver = member(spool, bob, alice)
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump(rounds = 16)

            // 100 000 bytes at the spec's 48 KiB chunk: three chunks, uploaded whole.
            val aid = aidHex(alice, bob, aHash)
            assertEquals(3, spool.chunkCount(scopeHex(alice, bob), aid))
            assertEquals(3, sender.metrics.spool().spoolAttachPushed)

            // The receiver got the frame, then the bytes it names — verified against that same address.
            assertEquals(listOf(fid("m1")), receiver.delivered.map { it.id })
            assertTrue("the image landed locally", receiver.blobs.stored.containsKey(aHash))
            assertTrue(bytes.contentEquals(receiver.blobs.stored.getValue(aHash)))
            assertEquals(listOf(aHash), receiver.obtained)
            assertEquals(1, receiver.metrics.spool().spoolAttachPulled)
            assertEquals(0, receiver.metrics.spool().spoolInvalid)
            sender.sync.stop()
            receiver.sync.stop()
        }

    /** A files-gated lab spool (knit-spool ADR 2026-10.h6pt): `ent`, and `entGates` naming bit 1 alone. */
    private val filesUrl = "ws://lab.example:9480/spool/v1"

    private suspend fun filesTickets(vararg held: HeldTicket): SpoolTickets =
        SpoolTickets(SpoolTicketsTest.MemoryJournal()) { now }.also { tickets -> held.forEach { tickets.import(filesUrl, it.text) } }

    @Test
    fun `an unticketed member never uploads to a files-gated spool, and still fetches what a ticketed one sent`() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES)
            val (mine, mineBytes) = image()
            val (theirs, theirBytes) = image(size = 60_000)
            // Alice holds no ticket; Bob holds one that grants files.
            val alicePhone = member(spool, alice, bob, blobs = FakeBlobs(mine to mineBytes), urls = listOf(filesUrl))
            val bobTickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES))
            val bobPhone = member(spool, bob, alice, blobs = FakeBlobs(theirs to theirBytes), urls = listOf(filesUrl), tickets = bobTickets)
            alicePhone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = mine),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            bobPhone.custody.store(
                dmFrame(fid("m2"), from = bob, to = alice, sentAt = now, attachmentHash = theirs),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            // Alice alone first: the attachment's id is the same for both members, so Bob's fetch would ask about it too.
            alicePhone.sync.start(backgroundScope)
            pump(rounds = 16)
            val aliceStatus = alicePhone.sync.status().single()
            assertEquals(SpoolTicket.FL_FILES, aliceStatus.entGates)
            assertEquals(SpoolUploads.Locked(SpoolUploads.MISSING), aliceStatus.uploads)
            // Locked at once: not one `aput` for her photo, nor the `ahave` that would precede one.
            val mineAid = aidHex(alice, bob, mine)
            assertTrue(spool.aputs.isEmpty())
            assertFalse(mineAid in spool.presenceAsks)
            assertTrue(alicePhone.metrics.spool().spoolAttachLocked > 0)
            // Settled, not owed: the 15 s re-look never comes back for it.
            pump(rounds = 40)
            assertTrue(spool.aputs.isEmpty())
            assertFalse(mineAid in spool.presenceAsks)
            assertTrue("the spool refused nothing: nothing was tried", spool.aputRefusals.isEmpty())

            // The ticketed member uploads, and the unticketed one fetches it (S-7.6-23).
            bobPhone.sync.start(backgroundScope)
            pump(rounds = 16)
            assertEquals(
                SpoolUploads.Open,
                bobPhone.sync
                    .status()
                    .single()
                    .uploads,
            )
            assertTrue(alicePhone.blobs.stored.containsKey(theirs))
            assertTrue(spool.uploadCharged(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES)) > 0)
            // Still nothing of hers went up, and the text plane is untouched by the gate.
            assertTrue(spool.aputs.none { it.startsWith(mineAid) })
            assertTrue(spool.aputRefusals.isEmpty())
            assertEquals(listOf(fid("m2")), alicePhone.delivered.map { it.id })
            alicePhone.sync.stop()
            bobPhone.sync.stop()
        }

    @Test
    fun `a spent budget holds across a reconnect and a same-ps ticket, and another pseudonym reopens uploads`() =
        runTest {
            // Room for one sealed chunk a day: the second chunk is refused `budget`.
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES, ticketAttachBytes = 60_000L)
            val (first, firstBytes) = image()
            val (second, secondBytes) = image(size = 30_000)
            val today = SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES)
            val tickets = filesTickets(today)
            val phone =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(first to firstBytes, second to secondBytes),
                    urls = listOf(filesUrl),
                    tickets = tickets,
                )
            phone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = first),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.custody.store(
                dmFrame(fid("m2"), from = alice, to = bob, sentAt = now, attachmentHash = second),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.sync.start(backgroundScope)
            pump(rounds = 16)

            assertEquals(listOf("budget"), spool.aputRefusals)
            assertEquals(
                SpoolUploads.Spent,
                phone.sync
                    .status()
                    .single()
                    .uploads,
            )
            val tried = spool.aputs.size
            pump(rounds = 40)
            assertEquals("no aput after budget, nor the re-look", tried, spool.aputs.size)

            // A reconnect presents the same ticket again; its pseudonym is still spent here.
            spool.dropSockets()
            pump(rounds = 30)
            assertEquals(2, spool.ents.size)
            assertEquals(
                SpoolUploads.Spent,
                phone.sync
                    .status()
                    .single()
                    .uploads,
            )
            assertEquals(tried, spool.aputs.size)

            // So does a different ticket of the same day (the refresher's next fetch): same `ps`.
            tickets.import(filesUrl, SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES, sigByte = 7).text)
            pump(rounds = 16)
            assertEquals(3, spool.ents.size)
            assertEquals(tried, spool.aputs.size)

            // A ticket with another pseudonym reopens uploads at once, without waiting for the hourly recheck.
            val tomorrow = SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES, sigByte = 8, psSeed = 1)
            tickets.import(filesUrl, tomorrow.text)
            pump(rounds = 16)
            assertTrue(spool.aputs.size > tried)
            assertTrue(spool.uploadCharged(tomorrow) > 0)
            phone.sync.stop()
        }

    @Test
    fun `a files ticket accepted after a round locked the upload sends it on the next round`() =
        runTest {
            // The spool is slow to judge the ticket: the first rounds see it pending, and lock the upload.
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES).apply { holdEnts = true }
            val (aHash, bytes) = image()
            val tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES))
            val phone = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes), urls = listOf(filesUrl), tickets = tickets)
            phone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.sync.start(backgroundScope)
            pump(rounds = 16)
            assertEquals(
                SpoolUploads.Locked(SpoolUploads.PENDING),
                phone.sync
                    .status()
                    .single()
                    .uploads,
            )
            assertTrue(spool.aputs.isEmpty())
            assertTrue(phone.metrics.spool().spoolAttachLocked > 0)

            // Accepted: the locked attachment is looked at again at once — not at the 15 s re-look, and not at the
            // timed round's ten-minute recheck.
            spool.releaseEnts()
            pump(rounds = 4)
            assertEquals(
                SpoolUploads.Open,
                phone.sync
                    .status()
                    .single()
                    .uploads,
            )
            assertEquals(3, spool.chunkCount(scopeHex(alice, bob), aidHex(alice, bob, aHash)))
            phone.sync.stop()
        }

    @Test
    fun `an attachment over the ticket's am is never uploaded there, and a smaller one is`() =
        runTest {
            // am = 49 152 B: one chunk (C-7.6-32). A 100 000 B photo is three; a 30 000 B one fits.
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES)
            val (big, bigBytes) = image()
            val (small, smallBytes) = image(size = 30_000)
            val tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES, am = 49_152))
            val phone =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(big to bigBytes, small to smallBytes),
                    urls = listOf(filesUrl),
                    tickets = tickets,
                )
            phone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = big),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.custody.store(
                dmFrame(fid("m2"), from = alice, to = bob, sentAt = now, attachmentHash = small),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.sync.start(backgroundScope)
            pump(rounds = 16)
            val status = phone.sync.status().single()
            assertEquals(SpoolUploads.Open, status.uploads)
            assertEquals(1, status.uploadLimitChunks)
            // The big one: not an `aput`, nor the `ahave` before one. The small one went up whole.
            val bigAid = aidHex(alice, bob, big)
            assertTrue(spool.aputs.none { it.startsWith(bigAid) })
            assertFalse(bigAid in spool.presenceAsks)
            assertEquals(1, spool.chunkCount(scopeHex(alice, bob), aidHex(alice, bob, small)))
            assertTrue("nothing was refused: nothing too large was tried", spool.aputRefusals.isEmpty())
            // Settled: the re-look never asks about it again.
            pump(rounds = 40)
            assertFalse(bigAid in spool.presenceAsks)
            phone.sync.stop()
        }

    @Test
    fun `the last hello's attachments and gates are kept for a photo staged while the relay is down`() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES)
            var down = false
            val dialer =
                object : SpoolDialer {
                    override suspend fun dial(url: String): SpoolSocket? = if (down) null else spool.dial(url)
                }
            val phone = lone(dialer, urls = listOf(filesUrl))
            assertNull(phone.status().singleOrNull()?.seenGates)
            phone.start(backgroundScope)
            pump(rounds = 8)
            val up = phone.status().single()
            assertTrue(up.connected)
            assertEquals(true, up.seenAttachments)
            assertEquals(SpoolTicket.FL_FILES, up.seenGates)
            // The relay goes away and stays away: the status forgets the live hello, not what it said.
            down = true
            spool.dropSockets()
            pump(rounds = 8)
            val gone = phone.status().single()
            assertFalse(gone.connected)
            assertNull(gone.maxAttachBytes)
            assertEquals(true, gone.seenAttachments)
            assertEquals(SpoolTicket.FL_FILES, gone.seenGates)
            phone.stop()
        }

    @Test
    fun `a size refusal settles that attachment without locking uploads or spending the ticket`() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES).apply { refuseSizeOver = 1 }
            val (big, bigBytes) = image()
            val (small, smallBytes) = image(size = 30_000)
            val ticket = SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES)
            val phone =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(big to bigBytes, small to smallBytes),
                    urls = listOf(filesUrl),
                    tickets = filesTickets(ticket),
                )
            phone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = big),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.sync.start(backgroundScope)
            pump(rounds = 16)
            assertEquals(listOf("size"), spool.aputRefusals)
            // Not a lock and not a spent day: uploads stay open, and nothing was charged.
            assertEquals(
                SpoolUploads.Open,
                phone.sync
                    .status()
                    .single()
                    .uploads,
            )
            assertEquals(0L, spool.uploadCharged(ticket))
            val tried = spool.aputs.size
            pump(rounds = 40)
            assertEquals("the refused attachment is not tried again", tried, spool.aputs.size)
            // The next attachment goes up under the same ticket.
            phone.custody.store(
                dmFrame(fid("m2"), from = alice, to = bob, sentAt = now, attachmentHash = small),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            pump(rounds = 16)
            assertEquals(1, spool.chunkCount(scopeHex(alice, bob), aidHex(alice, bob, small)))
            assertEquals(listOf("size"), spool.aputRefusals)
            phone.sync.stop()
        }

    @Test
    fun `an upload locked for want of a ticket wakes the refresher, and one waiting on its answer does not`() =
        runTest {
            val wanted = mutableListOf<String>()
            val (aHash, bytes) = image()
            // No ticket: locked `missing`, a reason to ask now.
            val bare = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES)
            val phone =
                member(bare, alice, bob, blobs = FakeBlobs(aHash to bytes), urls = listOf(filesUrl), onUploadWanted = { wanted += it })
            phone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.sync.start(backgroundScope)
            pump(rounds = 16)
            assertTrue(wanted.isNotEmpty())
            assertTrue(wanted.all { it == filesUrl })
            phone.sync.stop()

            // A ticket on its way (`pending`) is no reason to ask for another.
            val slow = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES).apply { holdEnts = true }
            val waiting = mutableListOf<String>()
            val other =
                member(
                    slow,
                    alice,
                    bob,
                    blobs = FakeBlobs(aHash to bytes),
                    urls = listOf(filesUrl),
                    tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES)),
                    onUploadWanted = { waiting += it },
                )
            other.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            other.sync.start(backgroundScope)
            pump(rounds = 16)
            assertEquals(
                SpoolUploads.Locked(SpoolUploads.PENDING),
                other.sync
                    .status()
                    .single()
                    .uploads,
            )
            assertTrue(waiting.isEmpty())
            other.sync.stop()
        }

    @Test
    fun `a photo in its proof round on a locked relay wakes the refresher once, when the round ends without proof`() =
        runTest {
            // ADR 2026-10.vy27: inside the round it is no upload that waits yet, so nothing may ask for a ticket.
            val wanted = mutableListOf<String>()
            val (aHash, bytes) = image()
            val roundEnds = testScheduler.currentTime + AttachmentDeferPolicy.PROOF_WAIT_MS
            val locked = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES) // no ticket: locked `missing`
            val phone =
                member(
                    locked,
                    alice,
                    bob,
                    blobs = FakeBlobs(aHash to bytes),
                    urls = listOf(filesUrl),
                    holdsForProof = { _, _ -> testScheduler.currentTime < roundEnds },
                    onUploadWanted = { wanted += it },
                )
            phone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.sync.start(backgroundScope)
            pump(rounds = 3)
            // However often the scope is passed inside the round, none of them locks it or wakes anything.
            repeat(3) {
                phone.sync.onCustodyChanged()
                pump(rounds = 2)
            }
            assertTrue("the round was held", phone.metrics.spool().spoolAttachDeferred > 0)
            assertEquals(0L, phone.metrics.spool().spoolAttachLocked)
            assertEquals(emptyList<String>(), wanted)

            // The re-look the held pass scheduled comes back after the round and locks it: one wake, and no more.
            advanceTimeBy(ScopeSync.ATTACHMENT_RETRY_MS)
            runCurrent()
            assertEquals(1L, phone.metrics.spool().spoolAttachLocked)
            assertEquals(listOf(filesUrl), wanted)
            pump(rounds = 60)
            assertEquals("one wake per round", listOf(filesUrl), wanted)
            assertEquals(emptyList<String>(), locked.chunksPut)
            phone.sync.stop()
        }

    @Test
    fun `a photo proved inside its proof round on a locked relay settles proved and wakes nothing`() =
        runTest {
            val wanted = mutableListOf<String>()
            val (aHash, bytes) = image()
            val start = testScheduler.currentTime
            val locked = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES)
            val phone =
                member(
                    locked,
                    alice,
                    bob,
                    blobs = FakeBlobs(aHash to bytes),
                    urls = listOf(filesUrl),
                    // The recipient's HAVE lands a few seconds into the round.
                    provedAttachment = { _, _ -> testScheduler.currentTime >= start + 3_000 },
                    holdsForProof = { _, _ -> testScheduler.currentTime < start + AttachmentDeferPolicy.PROOF_WAIT_MS },
                    onUploadWanted = { wanted += it },
                )
            phone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.sync.start(backgroundScope)
            pump(rounds = 2)
            assertTrue("held while unproved", phone.metrics.spool().spoolAttachDeferred > 0)

            advanceTimeBy(ScopeSync.ATTACHMENT_RETRY_MS)
            runCurrent()
            pump(rounds = 60)
            assertTrue("settled on the proof", phone.metrics.spool().spoolAttachProved > 0)
            assertEquals(0L, phone.metrics.spool().spoolAttachLocked)
            assertEquals("nothing asked for a ticket, in the round or after it", emptyList<String>(), wanted)
            assertEquals(emptyList<String>(), locked.chunksPut)
            phone.sync.stop()
        }

    @Test
    fun `a free phone's locked upload fetches a free ticket and goes up, after a reconnect too`() =
        runTest {
            // The whole loop on JVM: the plane's wake, the refresher's free account and swap (scripted issuer), the
            // import, the plane presenting the ticket, the upload. The socket drops while the ticket is fetched.
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES)
            val (aHash, bytes) = image(size = 30_000)
            val journal = SpoolTicketsTest.MemoryJournal()
            val tickets = SpoolTickets(journal) { now }
            val keys = TicketRefresherTest.MemoryKeyJournal(journal)
            val host = SpoolUrl.hostname(filesUrl)!!
            val swap = LoopSwap(host) { now }
            val refresher = freeRefresher(host, keys, tickets, swap)
            val phone =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(aHash to bytes),
                    urls = listOf(filesUrl),
                    tickets = tickets,
                    onUploadWanted = refresher::uploadWanted,
                )
            phone.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            phone.sync.start(backgroundScope)
            pump(rounds = 16)
            assertEquals(
                SpoolUploads.Locked(SpoolUploads.MISSING),
                phone.sync
                    .status()
                    .single()
                    .uploads,
            )
            assertTrue(refresher.isWaiting(host))
            assertTrue(spool.aputs.isEmpty())

            // Offline while the ticket is fetched: the socket goes, the refresher makes the account and swaps its key.
            spool.dropSockets()
            refresher.runOnce()
            assertEquals(1, swap.asks)
            assertTrue(
                keys.held.value
                    .getValue(host)
                    .free,
            )
            assertFalse(refresher.isWaiting(host))
            // Back online: the new connection presents the ticket, and the waiting photo goes up whole.
            pump(rounds = 30)
            assertEquals(
                SpoolUploads.Open,
                phone.sync
                    .status()
                    .single()
                    .uploads,
            )
            assertEquals(1, spool.chunkCount(scopeHex(alice, bob), aidHex(alice, bob, aHash)))
            // Nothing more waits, so the free key asks nothing more, however long the session runs.
            refresher.runOnce()
            assertEquals(1, swap.asks)
            phone.sync.stop()
        }

    /** A refresher for [filesUrl] whose host has a free issuer the person allowed, over [keys] and [tickets]. */
    private fun freeRefresher(
        host: String,
        keys: TicketRefresherTest.MemoryKeyJournal,
        tickets: SpoolTickets,
        swap: TicketIssuer,
    ): TicketRefresher {
        val free =
            MemoryFree(keys).apply {
                issuers.value = mapOf(host to "https://free.example")
                consent.value = mapOf(host to true)
            }
        return TicketRefresher(
            keys = keys,
            tickets = tickets,
            issuer = swap,
            urls = MutableStateFlow(setOf(filesUrl)),
            clock = { now },
            free = free,
            accounts = LoopAccounts(),
        )
    }

    /** The key swap for the free loop: one 25 h files ticket with a five-chunk `am` per ask, counted. */
    private class LoopSwap(
        private val host: String,
        private val clock: () -> Long,
    ) : TicketIssuer {
        var asks = 0

        override suspend fun swap(
            origin: String,
            key: String,
            device: DeviceSigner?,
        ): IssuerAnswer {
            asks++
            val nowS = clock() / 1_000
            val ticket = SpoolTicketsTest.ticket(aud = host, nbf = nowS, exp = nowS + 90_000, fl = SpoolTicket.FL_FILES, am = 262_144)
            return IssuerAnswer.Issued(ticket.text, clock() + 30 * 86_400_000L)
        }
    }

    /** The account route for the free loop: a 4-bit stamp, and an account for any stamp. */
    private class LoopAccounts : AccountIssuer {
        override suspend fun accountParams(
            origin: String,
            aud: String,
        ) = AccountAnswer.Params(aud, 4, 20_000)

        override suspend fun createAccount(
            origin: String,
            aud: String,
            day: Long,
            nonce: ByteArray,
            n: Long,
        ) = AccountAnswer.Created("kak1_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", aud)
    }

    /** The free half of the key store in memory, beside [TicketRefresherTest.MemoryKeyJournal]'s one slot per host. */
    private class MemoryFree(
        private val keys: TicketRefresherTest.MemoryKeyJournal,
    ) : FreeKeyJournal {
        val issuers = MutableStateFlow<Map<String, String>>(emptyMap())
        val consent = MutableStateFlow<Map<String, Boolean>>(emptyMap())
        val states = MutableStateFlow<Map<String, FreeState>>(emptyMap())
        override val freeIssuers: Flow<Map<String, String>> = issuers
        override val freeConsent: Flow<Map<String, Boolean>> = consent
        override val freeStates: Flow<Map<String, FreeState>> = states

        override suspend fun setFreeIssuer(
            host: String,
            origin: String?,
        ) {
            issuers.value = if (origin == null) issuers.value - host else issuers.value + (host to origin)
        }

        override suspend fun setFreeConsent(
            host: String,
            allowed: Boolean?,
        ) {
            consent.value = if (allowed == null) consent.value - host else consent.value + (host to allowed)
        }

        override suspend fun putFreeState(
            host: String,
            state: FreeState,
        ) {
            states.value += host to state
        }

        override suspend fun forgetFreeKey(
            host: String,
            key: HeldKey,
            notBefore: Long,
        ) {
            if (keys.held.value[host] == key) keys.forgetHost(host)
            states.value += host to FreeState(notBefore = notBefore)
        }
    }

    @Test
    fun `a free phone on a spool that gates only files still asks it for turn`() =
        runTest {
            val spool = FakeSpool(turn = true, ent = true, entGates = SpoolTicket.FL_FILES)
            val lines = mutableListOf<String>()
            val phone = member(spool, alice, bob, urls = listOf(filesUrl), log = { lines += it })
            phone.sync.start(backgroundScope)
            pump()
            assertEquals(1, phone.sync.turnCredentials(bob).size)
            assertEquals(1, spool.turnIssued)
            assertTrue(spool.turnRefusals.isEmpty())
            assertFalse(lines.any { "TURN ask skipped" in it })
            assertTrue(
                phone.sync
                    .status()
                    .single()
                    .turnForUs,
            )
            assertTrue(phone.sync.turnAvailable())
            phone.sync.stop()
        }

    @Test
    fun `a free files ticket on a spool that gates turn leaves no turn for relay-only calls`() =
        runTest {
            val lab = FakeSpool(turn = true, ent = true)
            val url = "ws://lab.example:9480/spool/v1?k=t"
            val tickets = SpoolTickets(SpoolTicketsTest.MemoryJournal()) { now }
            val phone = member(lab, alice, bob, urls = listOf(url), tickets = tickets)
            phone.sync.start(backgroundScope)
            pump()
            val free = SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES)
            assertTrue(tickets.import(url, free.text) is SpoolTickets.Import.Held)
            pump(2)
            val status = phone.sync.status().single()
            assertTrue(status.turn)
            assertEquals(SpoolTicketState.Accepted(exp = 1_800_086_400L, fl = SpoolTicket.FL_FILES), status.ticket)
            assertFalse(status.turnForUs)
            assertFalse(phone.sync.turnAvailable())
            assertTrue(phone.sync.turnCredentials(bob).isEmpty())
            phone.sync.stop()
        }

    @Test
    fun `a late ticket refusal of an aput leaves the scope subscribed`() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES)
            val phone = member(spool, alice, bob, urls = listOf(filesUrl))
            phone.sync.start(backgroundScope)
            pump()
            val scope = scopeHex(alice, bob)
            val subs = spool.subAttempts[scope]
            // An `aput`'s refusal whose request has already timed out names a `q` nothing waits on any more.
            spool.gossip(
                SpoolCodec.encode(
                    SpoolErr(t = SpoolRecordType.ERR, code = SpoolErrCode.TICKET, q = 9_999L, scope = unhex(scope), msg = "missing"),
                ),
            )
            pump(rounds = 70)
            val status = phone.sync.status().single()
            assertNull(status.lastError)
            assertEquals("never re-subscribed as if the SUB had been refused", subs, spool.subAttempts[scope])
            assertTrue(status.scopes.single().converged)
            phone.sync.stop()
        }

    @Test
    fun `a spool that advertises no attachment support is never sent an attachment record`() =
        runTest {
            val spool = FakeSpool(attachments = false)
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            val receiver = member(spool, bob, alice)
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump(rounds = 16)

            // The frame plane is unaffected — that is what makes attachments additive.
            assertEquals(listOf(fid("m1")), receiver.delivered.map { it.id })
            // Not one attachment record went out. A v1 spool would have skipped it without answering,
            // stalling that q until the request timeout.
            assertEquals(emptyList<String>(), spool.skippedRecords)
            assertEquals(emptyList<String>(), spool.chunksPut)
            assertFalse(receiver.blobs.stored.containsKey(aHash))
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `an upload resumes from the spool's bitmap instead of restarting`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            pump(rounds = 12)
            val aid = aidHex(alice, bob, aHash)
            assertEquals(3, spool.chunkCount(scopeHex(alice, bob), aid))

            // The spool loses the middle chunk. The bitmap is what tells the client which one — asked again on
            // the next session (or a timed round ten minutes on): a pushed-whole attachment is settled against
            // the connection it was pushed over, and nothing on the wire says a spool dropped a chunk.
            spool.dropChunk(scopeHex(alice, bob), aid, index = 1)
            spool.chunksPut.clear()
            // An attachment a relay took whole goes to it again only after an hour.
            advanceTimeBy(UploadMemo.WINDOW_MS)
            runCurrent()
            spool.dropSockets()
            pump(rounds = 12)

            assertEquals(3, spool.chunkCount(scopeHex(alice, bob), aid))
            assertEquals("only the missing chunk is re-sent", listOf("$aid:1"), spool.chunksPut)
            sender.sync.stop()
        }

    @Test
    fun `a chunk that fails to open quarantines the attachment instead of being refetched forever`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            val receiver = member(spool, bob, alice)
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            pump(rounds = 12)
            // A spool is untrusted storage: it can serve bytes no member ever sealed.
            spool.corruptChunk(scopeHex(alice, bob), aidHex(alice, bob, aHash), index = 0)

            receiver.sync.start(backgroundScope)
            pump(rounds = 16)
            val afterFirst = spool.chunkGets.size
            pump(rounds = 16)

            assertFalse("the garbage never becomes a stored image", receiver.blobs.stored.containsKey(aHash))
            assertEquals(1, receiver.metrics.spool().spoolInvalid)
            // The whole point of the invalid set: an accounted failure, not an infinite re-pull.
            assertEquals("no further aget after the quarantine", afterFirst, spool.chunkGets.size)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a quarantined attachment is tried again once the scope TTL has passed`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            var receiverClock = now
            // Custody kept long, so the frame still names the attachment once the receiver's clock moves.
            val receiver = member(spool, bob, alice, custody = FakeCustody(ttlMs = Long.MAX_VALUE / 2), clock = { receiverClock })
            val scope = scopeHex(alice, bob)
            val aid = aidHex(alice, bob, aHash)
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            pump(rounds = 12)
            spool.corruptChunk(scope, aid, index = 0)
            receiver.sync.start(backgroundScope)
            pump(rounds = 16)
            assertEquals(1, receiver.metrics.spool().spoolInvalid)
            assertFalse(receiver.blobs.stored.containsKey(aHash))

            // The spool's copy is mended (a member re-uploads the chunk it now lacks, on its next session —
            // a pushed-whole attachment is settled for the connection it went over) — which within the
            // horizon changes nothing, because a bad chunk is permanent for a copy's life (S-6.5-7) and a
            // retry against a hostile spool buys nothing at all.
            spool.dropChunk(scope, aid, index = 0)
            // An attachment a relay took whole goes to it again only after an hour.
            advanceTimeBy(UploadMemo.WINDOW_MS)
            runCurrent()
            spool.dropSockets()
            pump(rounds = 70)
            assertEquals(3, spool.chunkCount(scope, aid))
            val gets = spool.chunkGets.size
            pump(rounds = 70)
            assertEquals("still quarantined inside the horizon", gets, spool.chunkGets.size)

            // Past the scope TTL the poisoned copy would be gone from an honest spool anyway (S-6.5-4), so
            // the quarantine is spent: one more look, and the image lands.
            receiverClock = now + ScopeRegistry.DEFAULT_TTL_MS + 1
            pump(rounds = 70)

            assertTrue("fetched after the horizon", receiver.blobs.stored.containsKey(aHash))
            assertEquals(listOf(aHash), receiver.obtained)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `an attachment whose frame has aged out is not uploaded`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            // sentAt far enough back that the scope TTL has lapsed: §9.2's guard, on the frame that
            // references the image. Custody still holds it (its own TTL is longer than this gap).
            val stale = now - ScopeRegistry.DEFAULT_TTL_MS
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = stale, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            sender.sync.start(backgroundScope)
            pump(rounds = 12)

            assertEquals(emptyList<String>(), spool.chunksPut)
            assertEquals(0, sender.metrics.spool().spoolAttachPushed)
            sender.sync.stop()
        }

    @Test
    fun `an upload the pair's spool would take is not refused, one past its budget is`() =
        runTest {
            val phone = member(FakeSpool(maxAttachBytes = 100_000), alice, bob)
            phone.sync.start(backgroundScope)
            pump(rounds = 4)
            assertFalse(phone.sync.refusesUpload(bob, 50_000))
            assertFalse("the budget itself fits", phone.sync.refusesUpload(bob, 100_000))
            assertTrue("over the spool's attachment budget", phone.sync.refusesUpload(bob, 100_001))
            phone.sync.stop()
        }

    @Test
    fun `no upload is refused while no spool carries the pair's scope`() =
        runTest {
            // The scope is derived, but its only spool never answers the dial: the DM itself has no spool, and its tick
            // wait covers it — an attachment is no reason for a link at once.
            val closed =
                object : SpoolDialer {
                    override suspend fun dial(url: String): SpoolSocket =
                        object : SpoolSocket {
                            private val ch = Channel<ByteArray>(Channel.UNLIMITED).also { it.close() }

                            override val incoming get() = ch
                            override val closeReason = "close 4001 auth"

                            override fun send(bytes: ByteArray) = false

                            override fun close(
                                code: Int,
                                reason: String,
                            ) = Unit
                        }
                }
            val phone = member(FakeSpool(maxAttachBytes = 100_000), alice, bob, dialer = closed)
            phone.sync.start(backgroundScope)
            pump(rounds = 4)
            assertFalse(phone.sync.refusesUpload(bob, 100_001))
            phone.sync.stop()
        }

    @Test
    fun `one spool of the pair's that takes an upload is enough`() =
        runTest {
            val urls = listOf("ws://small.test/spool/v1", "ws://large.test/spool/v1")
            val small = FakeSpool(maxAttachBytes = 100_000)
            val relays = Relays(mapOf(urls[0] to small, urls[1] to FakeSpool()))
            val phone = member(small, alice, bob, dialer = relays, urls = urls)
            phone.sync.start(backgroundScope)
            pump(rounds = 4)
            assertFalse("the larger spool takes it", phone.sync.refusesUpload(bob, 100_001))
            phone.sync.stop()
        }

    @Test
    fun `an upload to a spool that takes no attachments is refused`() =
        runTest {
            val phone = member(FakeSpool(attachments = false), alice, bob)
            phone.sync.start(backgroundScope)
            pump(rounds = 4)
            assertTrue(phone.sync.refusesUpload(bob, 1_000))
            phone.sync.stop()
        }

    @Test
    fun `an upload past the files ticket's chunk limit is refused`() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES)
            val am = 2L * ScopeCrypto.ATTACH_CHUNK_BYTES
            val tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES, am = am))
            val phone = member(spool, alice, bob, urls = listOf(filesUrl), tickets = tickets)
            phone.sync.start(backgroundScope)
            pump(rounds = 8)
            assertFalse("two chunks fit", phone.sync.refusesUpload(bob, am.toInt()))
            assertTrue("a third does not", phone.sync.refusesUpload(bob, am.toInt() + 1))
            phone.sync.stop()
        }

    @Test
    fun `an upload behind a files gate with no ticket is refused`() =
        runTest {
            val phone = member(FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES), alice, bob, urls = listOf(filesUrl))
            phone.sync.start(backgroundScope)
            pump(rounds = 4)
            assertTrue(phone.sync.refusesUpload(bob, 1_000))
            phone.sync.stop()
        }

    @Test
    fun `a deferred attachment is neither uploaded nor asked about`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes), deferAttachment = { _, _ -> true })
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            sender.sync.start(backgroundScope)
            pump(rounds = 12)

            assertEquals(emptyList<String>(), spool.chunksPut)
            // Deferring before the `ahave` is the point: no chunks *and* no round trip.
            assertEquals(emptyList<String>(), spool.presenceAsks)
            assertEquals(0, sender.metrics.spool().spoolAttachPushed)
            assertTrue("the deferral is counted", sender.metrics.spool().spoolAttachDeferred > 0)
            // The frame itself is untouched by the gate — only its bytes wait.
            assertEquals(1, sender.metrics.spool().spoolPushed)
            sender.sync.stop()
        }

    @Test
    fun `a deferred attachment uploads once the deferral lapses`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            var deferring = true
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes), deferAttachment = { _, _ -> deferring })
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            sender.sync.start(backgroundScope)
            pump(rounds = 12)
            assertEquals(emptyList<String>(), spool.chunksPut)

            // The peer walks out of range: the gate re-opens by itself, no restart, no new custody event.
            deferring = false
            pump(rounds = 12)

            val aid = aidHex(alice, bob, aHash)
            assertEquals(ScopeAttachments.chunkCount(bytes.size), spool.chunkCount(scopeHex(alice, bob), aid))
            sender.sync.stop()
        }

    @Test
    fun `an attachment its recipient provably holds is never uploaded, asked about or deferred`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            // Deferral says push (the peers parted): the proof still holds it, for good (ADR 2026-10.vy27).
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(aHash to bytes),
                    deferAttachment = { _, _ -> false },
                    provedAttachment = { _, ref -> ref.aHash == aHash },
                )
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            sender.sync.start(backgroundScope)
            pump(rounds = 12)

            assertEquals(emptyList<String>(), spool.chunksPut)
            assertEquals("settled before the `ahave`: no round trip", emptyList<String>(), spool.presenceAsks)
            assertEquals(0, sender.metrics.spool().spoolAttachPushed)
            assertEquals("settled, not deferred", 0L, sender.metrics.spool().spoolAttachDeferred)
            assertEquals("counted once, then settled: no retry", 1L, sender.metrics.spool().spoolAttachProved)
            assertEquals("the frame goes up regardless (C-9.5-9)", 1, sender.metrics.spool().spoolPushed)
            sender.sync.stop()
        }

    @Test
    fun `a proved attachment is proved once per connection, not at every recheck`() =
        runTest {
            // #369: the proof settled into the same map as a pushed photo, so every timed round past the ten-minute
            // recheck read the proof again, counted it again and logged it again — 144 times a day per scope. A
            // photo never uploaded has nothing a spool could evict; the proof is asked once per connection.
            val spool = FakeSpool()
            val (proved, provedBytes) = image()
            val (pushed, pushedBytes) = image(size = 30_000)
            val provedAsks = mutableListOf<Long>()
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(proved to provedBytes, pushed to pushedBytes),
                    provedAttachment = { _, ref ->
                        if (ref.aHash == proved) provedAsks += testScheduler.currentTime
                        ref.aHash == proved
                    },
                    // The recheck's horizon is read on this clock: the fixture's fixed `now` would never pass it.
                    clock = { now + testScheduler.currentTime },
                )
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = proved),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.custody.store(
                dmFrame(fid("m2"), from = alice, to = bob, sentAt = now, attachmentHash = pushed),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            val provedAid = aidHex(alice, bob, proved)
            val pushedAid = aidHex(alice, bob, pushed)

            sender.sync.start(backgroundScope)
            pump(rounds = 12)
            assertEquals(
                "the pushed one went up whole",
                ScopeAttachments.chunkCount(pushedBytes.size),
                spool.chunkCount(scopeHex(alice, bob), pushedAid),
            )
            assertEquals(1, provedAsks.size)
            val pushedAsksBefore = spool.presenceAsks.count { it == pushedAid }

            pump(rounds = 35 * 60) // past three timed rechecks on one connection

            assertEquals("the proof is read once per connection", 1, provedAsks.size)
            assertEquals("counted once: the count says how many uploads it spared", 1L, sender.metrics.spool().spoolAttachProved)
            assertFalse("never asked about at the spool", provedAid in spool.presenceAsks)
            assertTrue(
                "the recheck still asks after a pushed one, which the spool may have evicted",
                spool.presenceAsks.count { it == pushedAid } > pushedAsksBefore,
            )

            // A new connection settles nothing it did not see: the proof is read once more, and only once.
            spool.dropSockets()
            pump(rounds = 12)
            assertEquals(2, provedAsks.size)
            assertEquals(2L, sender.metrics.spool().spoolAttachProved)
            assertFalse(provedAid in spool.presenceAsks)
            sender.sync.stop()
        }

    @Test
    fun `a deferral never blocks the fetch half`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            // The receiver defers everything, yet holds none of the bytes: the gate is push-only, so it
            // must not starve a member of an image it is missing.
            val receiver = member(spool, bob, alice, deferAttachment = { _, _ -> true })
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump(rounds = 16)

            assertTrue("the image still landed", receiver.blobs.stored.containsKey(aHash))
            assertTrue(bytes.contentEquals(receiver.blobs.stored.getValue(aHash)))
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a photo our own screening refused is neither asked about nor fetched until it is no longer refused`() =
        runTest {
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            var receiverClock = now
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    custody = FakeCustody(ttlMs = Long.MAX_VALUE / 2),
                    blobs = FakeBlobs().apply { refused += aHash },
                    clock = { receiverClock },
                )
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            pump(rounds = 12)
            sender.sync.stop()
            val aid = aidHex(alice, bob, aHash)
            assertEquals(ScopeAttachments.chunkCount(bytes.size), spool.chunkCount(scopeHex(alice, bob), aid))
            spool.presenceAsks.clear()

            receiver.sync.start(backgroundScope)
            pump(rounds = 16)

            // #109: the bytes were dropped on purpose and would only be dropped again — the radios skip it too.
            assertTrue("the frame itself still crossed", receiver.delivered.isNotEmpty())
            assertFalse(receiver.blobs.stored.containsKey(aHash))
            assertEquals(emptyList<String>(), receiver.obtained)
            assertEquals("no round trip for a refused photo", emptyList<String>(), spool.presenceAsks)
            assertEquals(emptyList<String>(), spool.chunkGets)

            // Filtering turned off: the next timed look fetches it like any other.
            receiver.blobs.refused.clear()
            receiverClock = now + 11 * 60_000L
            pump(rounds = 70)

            assertTrue("fetched once no longer refused", receiver.blobs.stored.containsKey(aHash))
            assertEquals(listOf(aHash), receiver.obtained)
            receiver.sync.stop()
        }

    @Test
    fun `a message request's attachment is neither asked about nor fetched until the request is accepted`() =
        runTest {
            // #282: a stranger's DM scope confirms on their first init, so their custody frame reaches the attachment pass.
            // Its bytes wait, asked about by nobody, and are not settled, so the 60 s timed round after the acceptance
            // fetches them.
            val spool = FakeSpool()
            val (aHash, bytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(aHash to bytes))
            val receiver = member(spool, bob, alice, blobs = FakeBlobs().apply { requests += alice })
            sender.custody.store(
                dmFrame(fid("m1"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            pump(rounds = 12)
            sender.sync.stop()
            spool.presenceAsks.clear()

            receiver.sync.start(backgroundScope)
            pump(rounds = 16)

            assertTrue("the frame itself still crossed", receiver.delivered.isNotEmpty())
            assertFalse(receiver.blobs.stored.containsKey(aHash))
            assertEquals("no round trip for a held request's attachment", emptyList<String>(), spool.presenceAsks)
            assertEquals(emptyList<String>(), spool.chunkGets)

            // Accepted: the 60 s timed round fetches it; no settled-attachment recheck is owed.
            receiver.blobs.requests.clear()
            pump(rounds = 70)

            assertTrue("fetched once accepted", receiver.blobs.stored.containsKey(aHash))
            assertTrue(bytes.contentEquals(receiver.blobs.stored.getValue(aHash)))
            assertEquals(listOf(aHash), receiver.obtained)
            receiver.sync.stop()
        }

    @Test
    fun `deferred attachments spend none of the round-trip budget`() =
        runTest {
            val spool = FakeSpool()
            // Five attachments against a four-per-round budget: the first four defer, so the fifth must
            // still be reached in the same round rather than queuing behind them.
            val images = (1..5).map { image(1_000 * it) }
            val held = FakeBlobs(*images.toTypedArray())
            val wanted = images.last().first
            val sender =
                member(spool, alice, bob, blobs = held, deferAttachment = { _, ref -> ref.aHash != wanted })
            images.forEachIndexed { index, (aHash, _) ->
                sender.custody.store(
                    dmFrame(fid("m$index"), from = alice, to = bob, sentAt = now, attachmentHash = aHash),
                    ForwardStore.ORIGIN_SELF,
                    now,
                )
            }

            sender.sync.start(backgroundScope)
            pump(rounds = 12)

            val aid = aidHex(alice, bob, wanted)
            assertEquals(listOf(aid), spool.presenceAsks.distinct())
            assertEquals(
                ScopeAttachments.chunkCount(images.last().second.size),
                spool.chunkCount(scopeHex(alice, bob), aid),
            )
            sender.sync.stop()
        }

    @Test
    fun `a group photo crosses on the groupupdate that advertises it`() =
        runTest {
            val spool = FakeSpool()
            val groupId = "g-00112233445566778899aabb"
            val roster = setOf(alice, bob, carol)
            val group = GroupScopeRoots(groupId, roster, groupRoot, rootVersion = 1)
            val (photoHash, bytes) = image(60_000)
            val sender = member(spool, alice, bob, groups = listOf(group), blobs = FakeBlobs(photoHash to bytes))
            val receiver = member(spool, bob, alice, groups = listOf(group))
            sender.custody.store(
                groupUpdateFrame(
                    fid("gu1"),
                    from = alice,
                    groupId = groupId,
                    members = roster.toList(),
                    sentAt = now,
                    photoHash = photoHash,
                ),
                ForwardStore.ORIGIN_SELF,
                now,
            )

            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump(rounds = 16)

            assertEquals(listOf(fid("gu1")), receiver.delivered.map { it.id })
            assertTrue("the group photo landed", receiver.blobs.stored.containsKey(photoHash))
            assertTrue(bytes.contentEquals(receiver.blobs.stored.getValue(photoHash)))
            // GroupInfo carries no mime, so the fetcher's fallback names it.
            assertEquals("image/jpeg", receiver.blobs.mimes[photoHash])
            sender.sync.stop()
            receiver.sync.stop()
        }

    // ---- casts (experimental, docs/VOICE_CALLS.md §2.7) ----

    private val castBounds = SpoolCastInfo(maxBytes = 2_048, rate = 4)
    private val castSig = ByteArray(ScopeCrypto.SIG_BYTES) { 7 }

    private fun talk(
        id: String = "t1",
        from: String = alice,
        to: String = bob,
    ) = RelayEnvelope(
        type = FrameType.TALK,
        id = id,
        senderId = from,
        sentAt = now,
        recipientId = to,
        payload = ByteArray(40) { it.toByte() },
    )

    private suspend fun Member.castTalk(
        env: RelayEnvelope = talk(),
        sig: ByteArray = castSig,
        peerTicketed: Boolean = false,
    ): Int =
        sync.cast(peerId = env.recipientId!!, peerTicketed = peerTicketed, env = env, sig = sig, signed = WireCodec.encodeEnvelope(env))

    @Test
    fun `a cast reaches the peer as a frame for it alone, and the spool stores nothing`() =
        runTest {
            val spool = FakeSpool(cast = castBounds)
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertTrue(sender.sync.canCast(bob, peerTicketed = false))
            // The relay row's call details read the hello's bounds off the status.
            assertEquals(
                2_048,
                sender.sync
                    .status()
                    .single()
                    .cast
                    ?.maxBytes,
            )
            assertEquals(1, sender.castTalk())
            pump(1)

            assertEquals(listOf("t1"), receiver.delivered.map { it.id })
            val wire = receiver.wires.single()
            assertEquals("delivered to this phone and flooded nowhere", 0, wire.ttl)
            assertFalse(wire.relay)
            assertTrue("the cast's signature rides as the frame's own", wire.sig.contentEquals(castSig))
            assertTrue("nothing was pushed: a cast is never a blob", spool.pushed.isEmpty())
            assertEquals(1, spool.castsFanned)
            assertFalse(receiver.custody.has("t1"))
            assertEquals(0, receiver.metrics.spool().spoolInvalid)
            assertEquals(0, receiver.metrics.spool().spoolAccounted)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a spool that never advertised casts is sent none`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            sender.sync.start(backgroundScope)
            pump()
            assertFalse(sender.sync.canCast(bob, peerTicketed = true))
            assertNull(
                sender.sync
                    .status()
                    .single()
                    .cast,
            )
            assertEquals(0, sender.castTalk())
            assertFalse(SpoolRecordType.CAST in spool.skippedRecords)
            assertTrue(spool.casts.isEmpty())
            // And a peer this phone shares no DM scope with is cast nothing anywhere.
            assertFalse(sender.sync.canCast("nobody", peerTicketed = true))
            sender.sync.stop()
        }

    @Test
    fun `a spool that would cast covers the peer only once the peer was seen on it`() =
        runTest {
            // C-3.3-5: the walkie's "through the relay" needs the peer on that relay; a cast it would take but fan out to
            // nobody (two phones on disjoint relays, device-observed 2026-10-14) is still cast, but labelled for what it is.
            val spool = FakeSpool(cast = castBounds)
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()
            assertTrue(sender.sync.canCast(bob, peerTicketed = false))
            assertFalse("subscribed and converged says nothing about bob", sender.sync.castCovers(bob, peerTicketed = false))

            receiver.custody.store(dmFrame(fid("m1"), from = bob, to = alice, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            receiver.sync.onCustodyChanged()
            pump()
            assertTrue("bob's own fresh frame came through this spool", sender.sync.castCovers(bob, peerTicketed = false))
            assertFalse(sender.sync.castCovers("nobody", peerTicketed = false))
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a cast goes to every spool that carries it`() =
        runTest {
            val one = FakeSpool(cast = castBounds)
            val two = FakeSpool(cast = castBounds)
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1")
            val relays = Relays(mapOf(urls[0] to one, urls[1] to two))
            val sender = member(one, alice, bob, dialer = relays, urls = urls)
            val receiver = member(one, bob, alice, dialer = relays, urls = urls)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals(2, sender.castTalk())
            pump(1)
            assertEquals(1, one.castsFanned)
            assertEquals(1, two.castsFanned)
            // Both copies are the same frame; the router behind `deliver` keeps one (`SeenSet`, by id).
            assertEquals(listOf("t1", "t1"), receiver.delivered.map { it.id })
            sender.sync.stop()
            receiver.sync.stop()
        }

    /** A cast never waits on a heal round: the round lock is held, for up to a request timeout, while the spool is silent. */
    @Test
    fun `a heal round stuck on a silent spool does not hold a cast back`() =
        runTest {
            val spool = FakeSpool(cast = castBounds)
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            spool.mute()
            sender.custody.store(dmFrame(fid("m1"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.onCustodyChanged()
            pump(2)
            assertTrue("the round is waiting on a request the spool swallowed", spool.swallowed.isNotEmpty())

            assertEquals(1, sender.castTalk())
            runCurrent()
            assertEquals(listOf("t1"), receiver.delivered.map { it.id })
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a cast the carry gate refuses, or outside the cast set, is dropped and remembered nowhere`() =
        runTest {
            val spool = FakeSpool(cast = castBounds)
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice, carryGate = { wire, _ -> wire.sig.contentEquals(castSig) })
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals(1, sender.castTalk(talk(id = "forged"), sig = ByteArray(ScopeCrypto.SIG_BYTES)))
            // A chat frame is not cast, whatever the caller asks: the outward set refuses it before the seal.
            assertEquals(0, sender.sync.cast(bob, false, dmFrame(fid("c1"), alice, bob).envelope, castSig, ByteArray(8)))
            assertEquals(1, sender.castTalk(talk(id = "real")))
            pump(1)
            assertEquals(listOf("real"), receiver.delivered.map { it.id })
            assertEquals(0, receiver.metrics.spool().spoolInvalid)
            sender.sync.stop()
            receiver.sync.stop()
        }

    /**
     * On a spool that sells casts (`ent`), a cast leaves only beside a cast ticket — ours, or the peer's by its walkie
     * signal — and the spool carries it only once one subscriber of the scope holds one.
     */
    @Test
    fun `an ent spool carries casts once a subscriber holds a cast ticket`() =
        runTest {
            val lab = FakeSpool(cast = castBounds, ent = true)
            val labUrl = "ws://lab.example:9480/spool/v1"
            val tickets = SpoolTickets(SpoolTicketsTest.MemoryJournal()) { now }
            val payer = member(lab, alice, bob, urls = listOf(labUrl), tickets = tickets)
            val friend = member(lab, bob, alice, urls = listOf(labUrl))
            payer.sync.start(backgroundScope)
            friend.sync.start(backgroundScope)
            pump()

            assertFalse(payer.sync.canCast(bob, peerTicketed = false))
            assertFalse(payer.sync.castTicketed())
            // The friend believes the payer holds a ticket, but nobody does yet: the cast goes, and the spool drops it.
            assertEquals(1, friend.castTalk(talk(id = "early", from = bob, to = alice), peerTicketed = true))
            pump(1)
            assertTrue(payer.delivered.isEmpty())

            // A TURN-only ticket unlocks nothing; one that carries the cast flag does, both ways.
            assertTrue(
                tickets.import(
                    labUrl,
                    SpoolTicketsTest.ticket(fl = SpoolTicket.FL_TURN or SpoolTicket.FL_CAST).text,
                ) is SpoolTickets.Import.Held,
            )
            pump(2)
            assertTrue(payer.sync.castTicketed())
            assertTrue(payer.sync.canCast(bob, peerTicketed = false))
            assertEquals(1, payer.castTalk(talk(id = "paid")))
            assertEquals(1, friend.castTalk(talk(id = "free", from = bob, to = alice), peerTicketed = true))
            pump(1)
            assertEquals(listOf("paid"), friend.delivered.map { it.id })
            assertEquals(listOf("free"), payer.delivered.map { it.id })
            payer.sync.stop()
            friend.sync.stop()
        }

    // ---- group casts (ADR 2026-12.f92p): a group mesh call's frames on its group's scope ----

    private val castGroupId = "g-00112233445566778899aabb"

    private fun groupCallFrame(
        id: String = fid("gt1"),
        from: String = alice,
        type: String = FrameType.GROUP_TALK,
    ) = RelayEnvelope(
        type = type,
        id = id,
        senderId = from,
        sentAt = now,
        group = if (type == FrameType.GROUP_CALL) GroupInfo(id = castGroupId, members = emptyList(), createdBy = from) else null,
        payload = ByteArray(40) { it.toByte() },
    )

    private suspend fun Member.castGroupFrame(
        env: RelayEnvelope = groupCallFrame(),
        unlocked: Boolean = false,
    ): Int = sync.castGroup(castGroupId, unlocked, env, castSig, WireCodec.encodeEnvelope(env))

    @Test
    fun `a group call's chunk and beacon are cast into the group's scope and reach every other member online`() =
        runTest {
            val spool = FakeSpool(cast = castBounds)
            val group = GroupScopeRoots(castGroupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val sender = member(spool, alice, bob, groups = listOf(group), groupCasts = true)
            val bobSide = member(spool, bob, alice, groups = listOf(group), groupCasts = true)
            val carolSide = member(spool, carol, alice, roots = { emptyList() }, groups = listOf(group), groupCasts = true)
            listOf(sender, bobSide, carolSide).forEach { it.sync.start(backgroundScope) }
            pump()

            assertTrue(sender.sync.canCastGroup(castGroupId, unlocked = false))
            assertFalse("a group this phone holds no scope of", sender.sync.canCastGroup("g-ffeeddccbbaa998877665544", unlocked = true))
            assertEquals(1, sender.castGroupFrame())
            assertEquals(1, sender.castGroupFrame(groupCallFrame(id = fid("gc1"), type = FrameType.GROUP_CALL)))
            pump(1)

            assertEquals(listOf(fid("gt1"), fid("gc1")), bobSide.delivered.map { it.id })
            assertEquals(listOf(fid("gt1"), fid("gc1")), carolSide.delivered.map { it.id })
            assertTrue("a cast goes to this phone alone", bobSide.wires.all { it.ttl == 0 && !it.relay })
            assertEquals(setOf(hex(ScopeCrypto.groupScopeId(groupRoot, castGroupId, 1))), spool.casts.toSet())
            assertTrue("nothing was pushed", spool.pushed.isEmpty())
            assertFalse(bobSide.custody.has(fid("gt1")))
            listOf(sender, bobSide, carolSide).forEach { it.sync.stop() }
        }

    @Test
    fun `with group casts off nothing of a group call is cast, and one cast anyway opens to nothing`() =
        runTest {
            val spool = FakeSpool(cast = castBounds)
            val group = GroupScopeRoots(castGroupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val sender = member(spool, alice, bob, groups = listOf(group))
            val castingAnyway = member(spool, carol, alice, roots = { emptyList() }, groups = listOf(group), groupCasts = true)
            val bobSide = member(spool, bob, alice, groups = listOf(group))
            listOf(sender, castingAnyway, bobSide).forEach { it.sync.start(backgroundScope) }
            pump()

            assertFalse(sender.sync.canCastGroup(castGroupId, unlocked = true))
            assertEquals(0, sender.castGroupFrame())
            assertEquals(1, castingAnyway.castGroupFrame(groupCallFrame(from = carol)))
            pump(1)
            assertTrue("an older or switched-off build drops a group cast unread", bobSide.delivered.isEmpty())
            listOf(sender, castingAnyway, bobSide).forEach { it.sync.stop() }
        }

    @Test
    fun `a chunk the call layer holds no key for is dropped before its signature, a beacon never`() =
        runTest {
            val spool = FakeSpool(cast = castBounds)
            val group = GroupScopeRoots(castGroupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val checked = mutableListOf<String>()
            val sender = member(spool, alice, bob, groups = listOf(group), groupCasts = true)
            val bobSide =
                member(
                    spool,
                    bob,
                    alice,
                    groups = listOf(group),
                    groupCasts = true,
                    carryGate = { _, env -> checked.add(env.id) },
                    groupTalkWanted = { gid, from -> gid == castGroupId && from == carol },
                )
            listOf(sender, bobSide).forEach { it.sync.start(backgroundScope) }
            pump()

            assertEquals(1, sender.castGroupFrame(groupCallFrame(id = fid("junk"))))
            assertEquals(1, sender.castGroupFrame(groupCallFrame(id = fid("here"), type = FrameType.GROUP_CALL)))
            pump(1)
            assertEquals(listOf(fid("here")), checked)
            assertEquals(listOf(fid("here")), bobSide.delivered.map { it.id })
            listOf(sender, bobSide).forEach { it.sync.stop() }
        }

    @Test
    fun `on an ent spool a free member casts into the group's scope once a member's HERE said it holds a ticket`() =
        runTest {
            val lab = FakeSpool(cast = castBounds, ent = true)
            val labUrl = "ws://lab.example:9480/spool/v1"
            val tickets = SpoolTickets(SpoolTicketsTest.MemoryJournal()) { now }
            val group = GroupScopeRoots(castGroupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val payer = member(lab, alice, bob, urls = listOf(labUrl), tickets = tickets, groups = listOf(group), groupCasts = true)
            val free = member(lab, bob, alice, urls = listOf(labUrl), groups = listOf(group), groupCasts = true)
            payer.sync.start(backgroundScope)
            free.sync.start(backgroundScope)
            pump()

            assertFalse(free.sync.canCastGroup(castGroupId, unlocked = false))
            assertTrue("a member said it holds one", free.sync.canCastGroup(castGroupId, unlocked = true))
            assertTrue(
                tickets.import(labUrl, SpoolTicketsTest.ticket(fl = SpoolTicket.FL_CAST).text) is SpoolTickets.Import.Held,
            )
            pump(2)
            assertTrue(payer.sync.canCastGroup(castGroupId, unlocked = false))
            assertEquals(1, free.castGroupFrame(groupCallFrame(id = fid("free"), from = bob), unlocked = true))
            assertEquals(1, payer.castGroupFrame(groupCallFrame(id = fid("paid"))))
            pump(1)
            assertEquals(listOf(fid("free")), payer.delivered.map { it.id })
            assertEquals(listOf(fid("paid")), free.delivered.map { it.id })
            payer.sync.stop()
            free.sync.stop()
        }

    // C-3.15-21: what the call screen says of the relays — which reach a chunk has, and which spool is why it has none.
    @Test
    fun `a group's cast reach names a ticket gate and a spool without casts, and the best spool wins`() =
        runTest {
            val gated = FakeSpool(cast = castBounds, ent = true, entGates = SpoolTicket.FL_CAST)
            val gatedUrl = "ws://lab.example:9480/spool/v1"
            val bare = FakeSpool()
            val bareUrl = "ws://bare.example:9480/spool/v1"
            val open = FakeSpool(cast = castBounds)
            val openUrl = "ws://open.example:9480/spool/v1"
            val group = GroupScopeRoots(castGroupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val tickets = SpoolTickets(SpoolTicketsTest.MemoryJournal()) { now }
            val onGated = member(gated, alice, bob, urls = listOf(gatedUrl), tickets = tickets, groups = listOf(group), groupCasts = true)
            val onBare = member(bare, bob, alice, urls = listOf(bareUrl), groups = listOf(group), groupCasts = true)
            val onBoth =
                member(
                    bare,
                    carol,
                    alice,
                    urls = listOf(bareUrl, openUrl),
                    dialer = Relays(mapOf(bareUrl to bare, openUrl to open)),
                    groups = listOf(group),
                    groupCasts = true,
                )
            // On a gated spool and one without casts: a ticket would help, so the gate is the reason named.
            val onGatedAndBare =
                member(
                    gated,
                    carol,
                    alice,
                    urls = listOf(gatedUrl, bareUrl),
                    dialer = Relays(mapOf(gatedUrl to gated, bareUrl to bare)),
                    groups = listOf(group),
                    groupCasts = true,
                )
            listOf(onGated, onBare, onBoth, onGatedAndBare).forEach { it.sync.start(backgroundScope) }
            pump()

            assertEquals(GroupCastReach.LOCKED, onGated.sync.groupCastReach(castGroupId, unlocked = false))
            assertEquals("a member's flag", GroupCastReach.CARRIED, onGated.sync.groupCastReach(castGroupId, unlocked = true))
            assertEquals(GroupCastReach.NO_CASTS, onBare.sync.groupCastReach(castGroupId, unlocked = true))
            assertEquals("the spool that carries it wins", GroupCastReach.CARRIED, onBoth.sync.groupCastReach(castGroupId, false))
            assertEquals("a ticket gate before no casts", GroupCastReach.LOCKED, onGatedAndBare.sync.groupCastReach(castGroupId, false))
            assertEquals("no scope of that group", GroupCastReach.NONE, onGated.sync.groupCastReach("g-ffeeddccbbaa998877665544", true))
            assertTrue(tickets.import(gatedUrl, SpoolTicketsTest.ticket(fl = SpoolTicket.FL_CAST).text) is SpoolTickets.Import.Held)
            pump(2)
            assertEquals("this phone's own ticket", GroupCastReach.CARRIED, onGated.sync.groupCastReach(castGroupId, unlocked = false))
            listOf(onGated, onBare, onBoth, onGatedAndBare).forEach { it.sync.stop() }
        }

    // #380: a call started by a member without a ticket is alone in it, so no member's HERE can unlock its beacons.
    @Test
    fun `on an ent spool a free member's beacon goes without the unlock and reaches a ticket holder, while a chunk waits for it`() =
        runTest {
            val lab = FakeSpool(cast = castBounds, ent = true, entGates = SpoolTicket.FL_CAST or SpoolTicket.FL_FILES)
            val labUrl = "ws://lab.example:9480/spool/v1"
            // A files ticket alone, as the field's P8 held: free for casts.
            val filesOnly = SpoolTickets(SpoolTicketsTest.MemoryJournal()) { now }
            assertTrue(filesOnly.import(labUrl, SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES).text) is SpoolTickets.Import.Held)
            val payerTickets = SpoolTickets(SpoolTicketsTest.MemoryJournal()) { now }
            val group = GroupScopeRoots(castGroupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val free = member(lab, bob, alice, urls = listOf(labUrl), tickets = filesOnly, groups = listOf(group), groupCasts = true)
            val payer = member(lab, alice, bob, urls = listOf(labUrl), tickets = payerTickets, groups = listOf(group), groupCasts = true)
            free.sync.start(backgroundScope)
            payer.sync.start(backgroundScope)
            pump(2)

            assertFalse("a files ticket unlocks no cast", free.sync.castTicketed())
            assertTrue("a beacon passes the gate", free.sync.canCastGroup(castGroupId, unlocked = false, beacon = true))
            assertFalse("a chunk does not", free.sync.canCastGroup(castGroupId, unlocked = false))
            assertEquals(0, free.castGroupFrame(groupCallFrame(id = fid("chunk0"), from = bob)))
            // Nobody subscribed holds a cast ticket: the spool drops the beacon silently.
            val castsBefore = lab.casts.size
            assertEquals(1, free.castGroupFrame(groupCallFrame(id = fid("here0"), from = bob, type = FrameType.GROUP_CALL)))
            pump(1)
            assertEquals(castsBefore + 1, lab.casts.size)
            assertTrue("dropped at the spool", payer.delivered.isEmpty())

            assertTrue(payerTickets.import(labUrl, SpoolTicketsTest.ticket(fl = SpoolTicket.FL_CAST).text) is SpoolTickets.Import.Held)
            pump(2)
            assertTrue(payer.sync.castTicketed())
            assertEquals(1, free.castGroupFrame(groupCallFrame(id = fid("here1"), from = bob, type = FrameType.GROUP_CALL)))
            assertEquals("a chunk still needs a member's flag", 0, free.castGroupFrame(groupCallFrame(id = fid("chunk1"), from = bob)))
            pump(1)
            assertEquals(listOf(fid("here1")), payer.delivered.map { it.id })
            free.sync.stop()
            payer.sync.stop()
        }

    // ---- sigs (§7.8): the signal lane typing rides, open to every phone ----

    private val sigBounds = SpoolSigInfo(maxBytes = 8_192, rate = 2)

    private fun typingCue(
        id: String = fid("ty1"),
        from: String = alice,
        to: String? = bob,
        group: String? = null,
    ) = RelayEnvelope(
        type = FrameType.TYPING,
        id = id,
        senderId = from,
        sentAt = now,
        recipientId = to,
        payload = WireCodec.encodePayload(TypingContent(group)),
    )

    /** Sends [env] as a sig of [conversationId]'s: the peer's node id for a DM, the group id for a group. */
    private suspend fun Member.sigCue(
        env: RelayEnvelope = typingCue(),
        conversationId: String = env.recipientId ?: WireCodec.decodePayload<TypingContent>(env.payload)!!.groupId!!,
        sig: ByteArray = castSig,
    ): Int = sync.sig(conversationId, env, sig, WireCodec.encodeEnvelope(env))

    @Test
    fun `a typing sig reaches the DM peer as a frame for it alone, and the spool stores nothing`() =
        runTest {
            val spool = FakeSpool(sig = sigBounds)
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals(
                8_192,
                sender.sync
                    .status()
                    .single()
                    .sig
                    ?.maxBytes,
            )
            assertEquals(1, sender.sigCue())
            pump(1)

            assertEquals(listOf(fid("ty1")), receiver.delivered.map { it.id })
            val wire = receiver.wires.single()
            assertEquals("delivered to this phone and flooded nowhere", 0, wire.ttl)
            assertFalse(wire.relay)
            assertTrue("the sig's signature rides as the frame's own", wire.sig.contentEquals(castSig))
            assertTrue("nothing was pushed: a sig is never a blob", spool.pushed.isEmpty())
            assertEquals(1, spool.sigsFanned)
            assertEquals("a sig is not a cast", 0, spool.castsFanned)
            assertEquals(0, receiver.metrics.spool().spoolInvalid)
            assertEquals(0, receiver.metrics.spool().spoolAccounted)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a group typing sig reaches the other members on the group's scope`() =
        runTest {
            val spool = FakeSpool(sig = sigBounds)
            val groupId = "g-00112233445566778899aabb"
            val group = GroupScopeRoots(groupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val sender = member(spool, alice, bob, groups = listOf(group))
            val bobSide = member(spool, bob, alice, groups = listOf(group))
            val carolSide = member(spool, carol, alice, roots = { emptyList() }, groups = listOf(group))
            listOf(sender, bobSide, carolSide).forEach { it.sync.start(backgroundScope) }
            pump()

            assertEquals(1, sender.sigCue(typingCue(to = null, group = groupId)))
            pump(1)

            assertEquals(listOf(fid("ty1")), bobSide.delivered.map { it.id })
            assertEquals(listOf(fid("ty1")), carolSide.delivered.map { it.id })
            assertEquals(hex(ScopeCrypto.groupScopeId(groupRoot, groupId, 1)), spool.sigs.single())
            listOf(sender, bobSide, carolSide).forEach { it.sync.stop() }
        }

    @Test
    fun `a spool that never advertised sigs is sent none`() =
        runTest {
            val spool = FakeSpool(cast = castBounds)
            val sender = member(spool, alice, bob)
            sender.sync.start(backgroundScope)
            pump()
            assertNull(
                sender.sync
                    .status()
                    .single()
                    .sig,
            )
            assertEquals("a spool with casts alone is still sent no sig", 0, sender.sigCue())
            assertFalse(SpoolRecordType.SIG in spool.skippedRecords)
            assertTrue(spool.sigs.isEmpty())
            // And a conversation this phone holds no scope for is sent nothing anywhere.
            assertEquals(0, sender.sigCue(typingCue(to = "nobody"), conversationId = "nobody"))
            sender.sync.stop()
        }

    @Test
    fun `a sig the carry gate refuses, or outside the signal set, is dropped and remembered nowhere`() =
        runTest {
            val spool = FakeSpool(sig = sigBounds)
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice, carryGate = { wire, _ -> wire.sig.contentEquals(castSig) })
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals(1, sender.sigCue(sig = ByteArray(ScopeCrypto.SIG_BYTES)))
            // A chat frame or a walkie chunk is no typing cue, whatever the caller asks: the outward set refuses it before
            // the seal.
            assertEquals(0, sender.sync.sig(bob, dmFrame(fid("c1"), alice, bob).envelope, castSig, ByteArray(8)))
            assertEquals(0, sender.sync.sig(bob, talk(), castSig, WireCodec.encodeEnvelope(talk())))
            // Nor does a cue for one conversation ride another's scope.
            assertEquals(0, sender.sigCue(typingCue(to = carol), conversationId = bob))
            // The forged copy was refused, and the genuine one under its id still lands.
            assertEquals(1, sender.sigCue())
            pump(1)
            assertEquals(listOf(fid("ty1")), receiver.delivered.map { it.id })
            assertEquals(0, receiver.metrics.spool().spoolInvalid)
            sender.sync.stop()
            receiver.sync.stop()
        }

    /** S-7.8-4: on a spool that gates every verb it can behind a ticket, a phone holding none still sends and gets sigs. */
    @Test
    fun `no ticket gates a sig, even on a spool that gates everything else`() =
        runTest {
            val spool =
                FakeSpool(
                    sig = sigBounds,
                    cast = castBounds,
                    ent = true,
                    entGates =
                        SpoolTicket.LEGACY_GATES or SpoolTicket.FL_FILES,
                )
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertFalse("casts here want a ticket nobody holds", sender.sync.canCast(bob, peerTicketed = false))
            assertEquals(1, sender.sigCue())
            assertEquals(1, receiver.sigCue(typingCue(id = fid("back"), from = bob, to = alice)))
            pump(1)
            assertEquals(listOf(fid("ty1")), receiver.delivered.map { it.id })
            assertEquals(listOf(fid("back")), sender.delivered.map { it.id })
            sender.sync.stop()
            receiver.sync.stop()
        }

    // ---- a direct link's signal (C-7.8-17): a sig, through every spool that advertises sigs, and never a cast ----

    private fun linkSignal(
        id: String = fid("ln1"),
        to: String = bob,
    ) = RelayEnvelope(
        type = FrameType.LINK,
        id = id,
        senderId = alice,
        sentAt = now,
        recipientId = to,
        payload = ByteArray(48) { it.toByte() },
    )

    private suspend fun Member.signalLink(env: RelayEnvelope = linkSignal()): Int =
        sync.sig(bob, env, castSig, WireCodec.encodeEnvelope(env))

    @Test
    fun `a link signal goes as a sig, never as the spool's cast`() =
        runTest {
            val spool = FakeSpool(sig = sigBounds, cast = castBounds)
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertTrue(sender.sync.canSig(bob))
            assertEquals(1, sender.signalLink())
            pump(1)
            assertEquals(listOf(fid("ln1")), receiver.delivered.map { it.id })
            assertEquals(1, spool.sigsFanned)
            assertTrue("a link signal went as a cast: ${spool.casts}", spool.casts.isEmpty())
            // And a link sealed as a cast is no cast at all: the cast set is the walkie's `talk` alone.
            val asCast = linkSignal(id = fid("ln2"))
            assertEquals(0, sender.sync.cast(bob, true, asCast, castSig, WireCodec.encodeEnvelope(asCast)))
            sender.sync.stop()
            receiver.sync.stop()
        }

    /** S-7.8-4 for the link: on a spool whose casts want a ticket nobody holds, a free phone still offers over its sigs. */
    @Test
    fun `a free phone signals a link over sigs where casts want a ticket`() =
        runTest {
            val spool =
                FakeSpool(
                    sig = sigBounds,
                    cast = castBounds,
                    ent = true,
                    entGates = SpoolTicket.LEGACY_GATES or SpoolTicket.FL_FILES,
                )
            val sender = member(spool, alice, bob)
            val receiver = member(spool, bob, alice)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertFalse("casts here want a ticket nobody holds", sender.sync.canCast(bob, peerTicketed = false))
            assertTrue(sender.sync.canSig(bob))
            assertEquals(1, sender.signalLink())
            pump(1)
            assertEquals(listOf(fid("ln1")), receiver.delivered.map { it.id })
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a spool without sigs carries no link signal, whatever its casts`() =
        runTest {
            val withSigs = FakeSpool(sig = sigBounds)
            val castsOnly = FakeSpool(cast = castBounds)
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1")
            val relays = Relays(mapOf(urls[0] to withSigs, urls[1] to castsOnly))
            val sender = member(withSigs, alice, bob, dialer = relays, urls = urls)
            val receiver = member(withSigs, bob, alice, dialer = relays, urls = urls)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals("the one spool with sigs takes it", 1, sender.signalLink())
            pump(1)
            assertEquals(1, withSigs.sigsFanned)
            assertTrue("a spool without sigs is sent no sig: ${castsOnly.sigs}", castsOnly.sigs.isEmpty())
            assertTrue("nor a cast in its place: ${castsOnly.casts}", castsOnly.casts.isEmpty())
            assertEquals(listOf(fid("ln1")), receiver.delivered.map { it.id })
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `no sig lane, no signal, and nothing outside the pair's DM is sent`() =
        runTest {
            // Casts alone, even ungated, carry no link signal: the links read that as no attempt (NO_SIG).
            val castsOnly = FakeSpool(cast = castBounds)
            val sender = member(castsOnly, alice, bob)
            sender.sync.start(backgroundScope)
            pump()
            // Connected, so what follows is "no sig lane advertised", never "not connected".
            assertTrue(
                sender.sync
                    .status()
                    .single()
                    .connected,
            )
            assertTrue("the cast lane is open", sender.sync.canCast(bob, peerTicketed = false))
            assertFalse(sender.sync.canSig(bob))
            assertEquals(0, sender.signalLink())
            assertTrue(castsOnly.casts.isEmpty())
            sender.sync.stop()

            val spool = FakeSpool(sig = sigBounds)
            val other = member(spool, alice, bob)
            other.sync.start(backgroundScope)
            pump()
            // A lane is open, so it is the set that refuses: a signal addressed to a third party, or a chat frame.
            assertTrue(other.sync.canSig(bob))
            val stray = linkSignal(to = carol)
            assertEquals(0, other.sync.sig(bob, stray, castSig, WireCodec.encodeEnvelope(stray)))
            val chat = dmFrame(fid("c1"), alice, bob).envelope
            assertEquals(0, other.sync.sig(bob, chat, castSig, WireCodec.encodeEnvelope(chat)))
            assertTrue("a sig leaked: ${spool.sigs}", spool.sigs.isEmpty())
            other.sync.stop()
        }

    /** The DM fixture's scope, as both members derive it: what a hostile spool's own sig is sealed under. */
    private fun dmScope() =
        Scope(
            id = ScopeCrypto.dmScopeId(pairwiseRoot, alice, bob),
            keys = ScopeCrypto.dmSealKeys(pairwiseRoot, alice, bob),
            bounds = ScopeRegistry.DEFAULT_BOUNDS,
            peerId = bob,
        )

    /**
     * A well-formed sig from Alice to Bob, as a spool would relay it. [padded] grows it past 512 bytes of `data` with a
     * key `TypingContent` does not know (`{"pad": 300 bytes}`), so it is still a cue the signal set admits: only its size
     * is wrong.
     */
    private fun relayedSig(padded: Boolean = false): ByteArray {
        val pad = byteArrayOf(0xa1.toByte(), 0x63) + "pad".toByteArray() + byteArrayOf(0x59, 0x01, 0x2c) + ByteArray(300)
        val cue = typingCue()
        val env = if (padded) RelayEnvelope(cue.type, cue.id, cue.senderId, cue.sentAt, cue.recipientId, payload = pad) else cue
        val data = ScopeFrames.sealSig(dmScope(), castSig, WireCodec.encodeEnvelope(env))
        return SpoolCodec.encode(SpoolSig(t = SpoolRecordType.SIG, scope = dmScope().id, data = data))
    }

    /** C-7.8-9's other side: a spool whose HELLO never said `sig` has its sigs ignored, and one over `maxBytes` is dropped. */
    @Test
    fun `a sig off a spool that never advertised sigs, or over its maxBytes, is ignored`() =
        runTest {
            val older = FakeSpool()
            val receiver = member(older, bob, alice)
            receiver.sync.start(backgroundScope)
            pump()
            older.gossip(relayedSig())
            pump(1)
            assertTrue("a spool without `sig` is never read for one", receiver.delivered.isEmpty())
            receiver.sync.stop()

            val small = FakeSpool(sig = SpoolSigInfo(maxBytes = 300, rate = 2))
            val bob2 = member(small, bob, alice)
            bob2.sync.start(backgroundScope)
            pump()
            small.gossip(relayedSig(padded = true))
            pump(1)
            assertTrue("over the advertised maxBytes", bob2.delivered.isEmpty())
            // The positive control: the same spool's sig inside its bound lands.
            small.gossip(relayedSig())
            pump(1)
            assertEquals(listOf(fid("ty1")), bob2.delivered.map { it.id })
            bob2.sync.stop()
        }

    @Test
    fun `a sig goes to every spool that carries it`() =
        runTest {
            val one = FakeSpool(sig = sigBounds)
            val two = FakeSpool(sig = sigBounds)
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1")
            val relays = Relays(mapOf(urls[0] to one, urls[1] to two))
            val sender = member(one, alice, bob, dialer = relays, urls = urls)
            val receiver = member(one, bob, alice, dialer = relays, urls = urls)
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            assertEquals(2, sender.sigCue())
            pump(1)
            assertEquals(1, one.sigsFanned)
            assertEquals(1, two.sigsFanned)
            // Both copies are the same frame; the router behind `deliver` keeps the first (C-7.8-15, `SeenSet`, by id).
            assertEquals(listOf(fid("ty1"), fid("ty1")), receiver.delivered.map { it.id })
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a scope is subscribed at its own relays alone, and a worker follows it when they move`() =
        runTest {
            // ADR 2026-10.8kfx: the base is public-1, and Bob's DM lives at public-2 (both homes there), which this phone
            // dials for it alone; when the DM moves to public-1 the public-2 worker goes.
            val p1 = PublicSpools.LEGACY_URL
            val p2 = PublicSpools.urlOf("public-2.spool.getknit.app")
            val one = FakeSpool()
            val two = FakeSpool()
            val directory = listOf("public-1", "public-2").map { PublicSpool("$it.spool.getknit.app", PublicSpool.OPEN, 1) }
            var home = "public-2.spool.getknit.app"
            var configured = listOf(p2)
            val relays = mutableListOf<Set<String>>()
            val member =
                member(
                    one,
                    alice,
                    bob,
                    dialer = Relays(mapOf(p1 to one, p2 to two)),
                    urls = listOf(p1),
                    placement = {
                        ScopePlacement(
                            configs = mapOf(bob to ScopeConfig(bob, null, bob, configured, 400, 1_000L, 64, 1)),
                            declared = setOf(bob),
                            home = home,
                            active = setOf(p1),
                            parked = emptySet(),
                            directory = directory,
                        )
                    },
                    onRelaysChanged = { relays += it },
                )
            member.sync.start(backgroundScope)
            pump()
            val scope = scopeHex(alice, bob)
            assertEquals(setOf(p1, p2), relays.last())
            assertTrue(scope in two.subscribedScopes)
            // The public-1 worker has had its hello, so its not subscribing is a decision, not a round still to come.
            assertTrue(
                member.sync
                    .status()
                    .single { it.url == p1 }
                    .connected,
            )
            assertFalse(scope in one.subscribedScopes)

            home = PublicSpools.LEGACY_HOST
            configured = listOf(p1)
            member.sync.onScopeTableChanged()
            pump()
            assertEquals(setOf(p1), relays.last())
            assertTrue(scope in one.subscribedScopes)
            assertEquals(listOf(p1), member.sync.status().map { it.url })
            member.sync.stop()
            assertEquals(emptySet<String>(), relays.last())
        }

    // Our own `pqkeys` on the spool (ADR 2026-11.d97g; the pqxdh contract §5, revisions 1, 3 and 5; spec C-4.4-15 to C-4.4-18).

    /**
     * One member's own post-quantum keys as `identity.key` holds them, in memory: the published `pqkeys` frame, the one spool
     * wrapper, and every write of it in order. Wrapper ids are minted in order (`w1`, `w2`, …), so a run is the same every
     * time; the signer is SHA-512, as long as an Ed25519 signature.
     */
    private class OwnPq(
        self: String,
        publishedAt: Long,
    ) {
        val published: PublishedPqKeys =
            pqKeysFrame(
                frameIdOf("published"),
                from = self,
                sentAt = publishedAt,
            ).let { PublishedPqKeys(publishedAt, 1, it.sig, it.signed) }

        @Volatile
        var on = true

        @Volatile
        var failWrites = false

        @Volatile
        var wrapper: PqSpoolWrapper? = null

        val writes: MutableList<PqSpoolWrapper> = java.util.Collections.synchronizedList(mutableListOf())

        // Called with each wrapper as it is stored, before the round that wrapped it goes on.
        var onWrite: (PqSpoolWrapper) -> Unit = {}
        private var minted = 0

        fun keys(clock: () -> Long) =
            SpoolPqKeys(
                on = { on },
                published = { published },
                stored = { wrapper },
                record = {
                    check(!failWrites) { "the keystore refused the write" }
                    onWrite(it)
                    wrapper = it
                    writes += it
                },
                signRaw = { MessageDigest.getInstance("SHA-512").digest(it) },
                lock = Mutex(),
                clock = clock,
                newId = { frameIdOf("w${++minted}") },
            )
    }

    /** The DM scope [self] derives with [peer] from [root], as the registry builds it. */
    private fun dmScope(
        self: String,
        peer: String,
        root: ByteArray = pairwiseRoot,
    ) = Scope(
        ScopeCrypto.dmScopeId(root, self, peer),
        ScopeCrypto.dmSealKeys(root, self, peer),
        ScopeRegistry.DEFAULT_BOUNDS,
        peerId = peer,
    )

    /** The blob id [wrapper] seals to in [scope], hex. */
    private fun blobOf(
        scope: Scope,
        wrapper: PqSpoolWrapper,
    ): String = hex(ScopeFrames.seal(scope, wrapper.sig, wrapper.signed).blobId)

    private val dayMs = 24 * 60 * 60_000L

    @Test
    fun `our own pqkeys reaches a CAP_PQ peer as a stored wrapper of the published frame, and is delivered there for it alone`() =
        runTest {
            val spool = FakeSpool()
            // Published three days ago: past the DM scope's 48 h, so the frame itself could never be pushed (C-9.2-1).
            val wall = 10 * dayMs
            val own = OwnPq(alice, publishedAt = wall - 3 * dayMs)
            val keys = own.keys { wall }
            val sender = member(spool, alice, bob, clock = { wall }, ownPqKeys = { keys.current(it) }, pqCapable = { it == bob })
            val receiver = member(spool, bob, alice, clock = { wall })
            sender.sync.start(backgroundScope)
            receiver.sync.start(backgroundScope)
            pump()

            val wrapper = checkNotNull(own.wrapper) { "a round with a CAP_PQ peer wraps" }
            assertEquals("one wrap, stored once", listOf(wrapper), own.writes.toList())
            val dm = dmScope(alice, bob)
            assertEquals("the wrapper and nothing else went in", listOf(blobOf(dm, wrapper)), spool.pushedTo(dm.idHex))
            val original = checkNotNull(WireCodec.decodeEnvelope(own.published.signed))
            val wrapped = checkNotNull(WireCodec.decodeEnvelope(wrapper.signed))
            assertEquals(FrameType.PQKEYS, wrapped.type)
            assertEquals(alice, wrapped.senderId)
            assertTrue("a new canonical id", wrapped.id != original.id && FrameId.toBytesOrNull(wrapped.id) != null)
            assertEquals("stamped at the wrap", wall, wrapper.sentAt)
            assertEquals(wall, wrapped.sentAt)
            assertArrayEquals("the published payload, byte for byte", original.payload, wrapped.payload)
            val published = checkNotNull(WireCodec.decodePayload<PqKeysContent>(original.payload))
            val carried = checkNotNull(WireCodec.decodePayload<PqKeysContent>(wrapped.payload))
            assertEquals("no new version: a wrap is not a publish", published.version, carried.version)
            assertArrayEquals(published.kem.pub, carried.kem.pub)
            assertArrayEquals(published.kem.sig, carried.kem.sig)
            assertArrayEquals(published.idk.sig, carried.idk.sig)

            // The peer takes it like any frame from the scope, for itself alone: the router floods a `ttl = 0`,
            // `relay = false` copy to no neighbour. It is not custodial, so it is accounted, and both sides converge.
            val at = receiver.delivered.indexOfFirst { it.id == wrapped.id }
            assertTrue("the peer was handed the wrapper", at >= 0)
            assertEquals(0, receiver.wires[at].ttl)
            assertFalse(receiver.wires[at].relay)
            assertEquals(1L, receiver.metrics.spool().spoolAccounted)
            assertTrue(sender.scopeStatus(dm.idHex).converged)
            assertTrue(receiver.scopeStatus(dm.idHex).converged)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `the round re-wraps at half the scope's retention and not before, and stores the new wrapper before it pushes`() =
        runTest {
            val spool = FakeSpool()
            val start = 10 * dayMs
            var wall = start
            val own = OwnPq(alice, publishedAt = start - dayMs)
            val keys = own.keys { wall }
            val dm = dmScope(alice, bob)
            // What the spool had taken into the scope when each wrapper was stored.
            val pushedAtWrite = mutableListOf<List<String>>()
            own.onWrite = { pushedAtWrite += spool.pushedTo(dm.idHex) }
            val member = member(spool, alice, bob, clock = { wall }, ownPqKeys = { keys.current(it) }, pqCapable = { true })
            member.sync.start(backgroundScope)
            pump()
            val first = checkNotNull(own.wrapper)

            // A millisecond short of half the DM scope's 48 h: the timed round keeps it.
            wall = start + ScopeRegistry.DEFAULT_TTL_MS / 2 - 1
            advanceTimeBy(ScopeSync.TICK_INTERVAL_MS)
            runCurrent()
            assertEquals("kept short of half the retention", listOf(first), own.writes.toList())
            assertEquals(listOf(blobOf(dm, first)), spool.pushedTo(dm.idHex))

            // At half of it: re-wrapped, stored, then pushed.
            wall = start + ScopeRegistry.DEFAULT_TTL_MS / 2
            advanceTimeBy(ScopeSync.TICK_INTERVAL_MS)
            runCurrent()
            assertEquals(2, own.writes.size)
            val second = own.writes.last()
            assertEquals(wall, second.sentAt)
            val (old, new) = listOf(first, second).map { checkNotNull(WireCodec.decodeEnvelope(it.signed)) }
            assertTrue("a new id", old.id != new.id)
            assertArrayEquals("the same content", old.payload, new.payload)
            assertEquals(listOf(blobOf(dm, first), blobOf(dm, second)), spool.pushedTo(dm.idHex))
            assertEquals(
                "each wrapper was stored while the spool still lacked it",
                listOf(emptyList(), listOf(blobOf(dm, first))),
                pushedAtWrite,
            )
            member.sync.stop()
        }

    /**
     * A re-wrap leaves the old wrapper at the spool for the rest of its retention. It was accounted as it went in, so it
     * folds as accounted from then on: never pulled back, and the scope still converges. Pulled back, it would cost the
     * author a 9 kB download per scope a day on top of the upload, and run its own frame through the router.
     */
    @Test
    fun `a wrapper a re-wrap replaced is never pulled back, and the scope converges`() =
        runTest {
            val spool = FakeSpool()
            val start = 10 * dayMs
            var wall = start
            val own = OwnPq(alice, publishedAt = start - dayMs)
            val keys = own.keys { wall }
            val dm = dmScope(alice, bob)
            val member = member(spool, alice, bob, clock = { wall }, ownPqKeys = { keys.current(it) }, pqCapable = { true })
            member.sync.start(backgroundScope)
            pump()
            val first = checkNotNull(own.wrapper)

            wall = start + ScopeRegistry.DEFAULT_TTL_MS / 2
            advanceTimeBy(ScopeSync.TICK_INTERVAL_MS)
            runCurrent()
            pump()
            val second = own.writes.last()
            assertEquals("the round re-wrapped", 2, own.writes.size)
            // Two more timed rounds, so a pull would have had its chance.
            repeat(2) {
                advanceTimeBy(ScopeSync.TICK_INTERVAL_MS)
                runCurrent()
            }

            assertEquals("the spool lists both", setOf(blobOf(dm, first), blobOf(dm, second)), spool.liveIds(dm.idHex))
            assertTrue("never asked for", blobOf(dm, first) !in spool.pulled)
            assertTrue(member.delivered.isEmpty())
            val status = member.scopeStatus(dm.idHex)
            assertTrue("the held wrapper and the accounted one fold to the spool's digest", status.converged)
            assertEquals(2, status.localCount)
            member.sync.stop()
        }

    @Test
    fun `the wrapper goes only to a peer whose pinned profile carries the bit, once it gains it, and again when the listing lacks it`() =
        runTest {
            val spool = FakeSpool()
            val wall = 10 * dayMs
            val own = OwnPq(alice, publishedAt = wall - dayMs)
            val keys = own.keys { wall }
            val carolRoot = ByteArray(32) { (it + 50).toByte() }
            val capable = mutableSetOf(bob)
            val member =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { wall },
                    roots = { listOf(ScopeRoots(bob, pairwiseRoot), ScopeRoots(carol, carolRoot)) },
                    ownPqKeys = { keys.current(it) },
                    pqCapable = { it in capable },
                )
            // A DM to Carol in custody: its push shows her scope's round ran, so what that round left out is a fact.
            val toHer = dmFrame(fid("to-carol"), from = alice, to = carol, sentAt = wall)
            member.custody.store(toHer, ForwardStore.ORIGIN_SELF, wall)
            val toBob = dmScope(alice, bob)
            val toCarol = dmScope(alice, carol, carolRoot)
            member.sync.start(backgroundScope)
            pump()
            val wrapper = checkNotNull(own.wrapper)
            assertEquals(listOf(blobOf(toBob, wrapper)), spool.pushedTo(toBob.idHex))
            assertEquals(
                "Carol's build would quarantine it: her scope got her DM and no pqkeys",
                listOf(hex(ScopeFrames.seal(toCarol, toHer.sig, toHer.signed).blobId)),
                spool.pushedTo(toCarol.idHex),
            )

            // Her pinned profile gains the bit: the next timed round keeps the same wrapper live in her scope too.
            capable += carol
            advanceTimeBy(ScopeSync.TICK_INTERVAL_MS)
            runCurrent()
            assertTrue(blobOf(toCarol, wrapper) in spool.pushedTo(toCarol.idHex))
            assertEquals("no re-wrap for a new member", 1, own.writes.size)

            // The spool sheds Bob's scope (S-6.2-8): the next session's listing lacks the wrapper, and the same blob goes again.
            spool.forget(toBob.idHex)
            spool.dropSockets()
            pump(10)
            assertEquals(listOf(blobOf(toBob, wrapper), blobOf(toBob, wrapper)), spool.pushedTo(toBob.idHex))
            assertEquals(1, own.writes.size)
            member.sync.stop()
        }

    @Test
    fun `a pair scope takes our pqkeys and a retiring scope does not`() =
        runTest {
            val spool = FakeSpool()
            val wall = 10 * dayMs
            val own = OwnPq(alice, publishedAt = wall - dayMs)
            val keys = own.keys { wall }
            val oldRoot = ByteArray(32) { (it + 90).toByte() }
            val pairSecret = ByteArray(32) { (it + 110).toByte() }
            val member =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { wall },
                    roots = { listOf(ScopeRoots(bob, pairwiseRoot, prevPairwiseRoot = oldRoot, prevRootExpiresAt = wall + dayMs)) },
                    pairs = { listOf(PairScopeRoots(bob, pairSecret)) },
                    ownPqKeys = { keys.current(it) },
                    pqCapable = { true },
                )
            member.sync.start(backgroundScope)
            pump()

            val wrapper = checkNotNull(own.wrapper)
            val live = dmScope(alice, bob)
            val pair =
                Scope(
                    ScopeCrypto.pairScopeId(pairSecret, alice, bob),
                    ScopeCrypto.pairSealKeys(pairSecret, alice, bob),
                    ScopeRegistry.DEFAULT_BOUNDS,
                    peerId = bob,
                    pair = true,
                )
            val retiring = dmScope(alice, bob, oldRoot)
            assertEquals(listOf(blobOf(live, wrapper)), spool.pushedTo(live.idHex))
            assertEquals(listOf(blobOf(pair, wrapper)), spool.pushedTo(pair.idHex))
            assertTrue("the retiring scope was subscribed", retiring.idHex in spool.subscribedScopes)
            assertEquals("a retiring scope is drained, never refilled (C-3.1-3)", emptyList<String>(), spool.pushedTo(retiring.idHex))
            assertTrue("and our view of it does not count a wrapper it never takes", member.scopeStatus(retiring.idHex).converged)
            member.sync.stop()
        }

    @Test
    fun `nothing is wrapped or pushed while post-quantum is off`() =
        runTest {
            val spool = FakeSpool()
            val wall = 10 * dayMs
            val own = OwnPq(alice, publishedAt = wall - dayMs).apply { on = false }
            val keys = own.keys { wall }
            val member = member(spool, alice, bob, clock = { wall }, ownPqKeys = { keys.current(it) }, pqCapable = { true })
            // The round's own push proves it ran; it is the only thing that went in.
            val dm = dmFrame(fid("hello"), from = alice, to = bob, sentAt = wall)
            member.custody.store(dm, ForwardStore.ORIGIN_SELF, wall)
            member.sync.start(backgroundScope)
            pump()

            assertEquals(listOf(hex(ScopeFrames.seal(dmScope(alice, bob), dm.sig, dm.signed).blobId)), spool.pushedTo(scopeHex(alice, bob)))
            assertNull(own.wrapper)
            assertTrue(own.writes.isEmpty())
            member.sync.stop()
        }

    @Test
    fun `a wrapper the keystore will not store is never pushed, and the next round wraps one`() =
        runTest {
            val spool = FakeSpool()
            val wall = 10 * dayMs
            val own = OwnPq(alice, publishedAt = wall - dayMs).apply { failWrites = true }
            val keys = own.keys { wall }
            val lines = mutableListOf<String>()
            val member =
                member(spool, alice, bob, clock = { wall }, ownPqKeys = { keys.current(it) }, pqCapable = { true }, log = { lines += it })
            val dm = dmFrame(fid("hello"), from = alice, to = bob, sentAt = wall)
            member.custody.store(dm, ForwardStore.ORIGIN_SELF, wall)
            member.sync.start(backgroundScope)
            pump()
            assertEquals("the round went on without it", 1, spool.pushedTo(scopeHex(alice, bob)).size)
            assertNull(own.wrapper)
            assertTrue(lines.any { it.contains("no post-quantum keys this round") })

            own.failWrites = false
            advanceTimeBy(ScopeSync.TICK_INTERVAL_MS)
            runCurrent()
            val wrapper = checkNotNull(own.wrapper) { "the next round wraps again" }
            assertTrue(blobOf(dmScope(alice, bob), wrapper) in spool.pushedTo(scopeHex(alice, bob)))
            assertTrue(
                "on the same session",
                member.sync
                    .status()
                    .single()
                    .connected,
            )
            member.sync.stop()
        }

    // Our own re-seals of DMs on the spool (the relay-reroot contract §3, #325, #392; spec C-4.4-19 and C-9.6-5).

    /**
     * [original] re-sealed: the same id and `sentAt`, new bytes under a new signature. [dmFrame]'s signature keys on the id
     * alone, which no two real signatures over different bytes share, so the re-seal signs its bytes as a real one would.
     */
    private fun resealOf(
        original: CarriedFrame,
        body: ByteArray = byteArrayOf(9, 9, 9),
    ): CarriedFrame {
        val env = original.envelope
        val frame = dmFrame(env.id, env.senderId, checkNotNull(env.recipientId), env.sentAt, body)
        return CarriedFrame(frame.envelope, MessageDigest.getInstance("SHA-512").digest(frame.signed), frame.signed)
    }

    /** The blob id [frame] seals to in [scope], hex. */
    private fun blobOf(
        scope: Scope,
        frame: CarriedFrame,
    ): String = hex(ScopeFrames.seal(scope, frame.sig, frame.signed).blobId)

    /** One timed round at [step] later on both the member's clock and virtual time. */
    private fun TestScope.tick(advance: () -> Unit = {}) {
        advance()
        advanceTimeBy(ScopeSync.TICK_INTERVAL_MS)
        runCurrent()
    }

    /** The settings DataStore's re-seal marks, in memory: outlives the [ScopeSync] it was handed to, as a process does not. */
    private class MemoryMarks : ResealMarks {
        val ids: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())

        override suspend fun load(): Set<String> = ids.toSet()

        override suspend fun add(ids: Collection<String>) {
            this.ids += ids
        }

        override suspend fun remove(ids: Collection<String>) {
            this.ids -= ids.toSet()
            restartedIds -= ids.toSet()
        }

        val restartedIds: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())

        override suspend fun restarted(): Set<String> = restartedIds.toSet()

        override suspend fun addRestarted(ids: Collection<String>) {
            restartedIds += ids
        }

        override suspend fun removeRestarted(ids: Collection<String>) {
            restartedIds -= ids.toSet()
        }
    }

    @Test
    fun `a re-seal's restart mark stays until every relay of the placement took it`() =
        runTest {
            val one = FakeSpool()
            val two = FakeSpool()
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1")
            val marks = MemoryMarks()
            // The second relay is slow to answer the scope's SUB, so its round cannot push yet.
            two.holdSubscriptions(scopeHex(alice, bob))
            val sender = member(one, alice, bob, dialer = Relays(mapOf(urls[0] to one, urls[1] to two)), urls = urls, resealMarks = marks)
            sender.sync.start(backgroundScope)
            pump()
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            assertEquals("marked as it is held", setOf(fid("dm1")), marks.ids.toSet())
            pump()
            assertEquals(1, one.pushedTo(scopeHex(alice, bob)).size)
            assertEquals("one relay of two took it: the mark stays", setOf(fid("dm1")), marks.ids.toSet())

            two.releaseSubscriptions(scopeHex(alice, bob))
            pump()
            assertEquals(1, two.pushedTo(scopeHex(alice, bob)).size)
            assertEquals(emptySet<String>(), marks.ids.toSet())
            sender.sync.stop()
        }

    @Test
    fun `a re-seal's restart mark goes when its DM is acked or its TTL ends, pushed or not`() =
        runTest {
            val spool = FakeSpool()
            val marks = MemoryMarks()
            var wall = 10 * dayMs
            val acked = mutableSetOf<String>()
            val scope = scopeHex(alice, bob)
            // The relay is slow to answer the scope's SUB, so nothing is pushed before the ack and the TTL land.
            spool.holdSubscriptions(scope)
            val sender =
                member(spool, alice, bob, clock = { wall }, ackedAmong = { _, ids -> ids intersect acked }, resealMarks = marks)
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(
                bob,
                listOf(
                    Resealed(resealOf(dmFrame(fid("acked"), alice, bob, sentAt = wall)), scope),
                    Resealed(resealOf(dmFrame(fid("lapsing"), alice, bob, sentAt = wall - ScopeRegistry.DEFAULT_TTL_MS + 1)), scope),
                ),
            )
            assertEquals(setOf(fid("acked"), fid("lapsing")), marks.ids.toSet())
            acked += fid("acked")
            wall += 1
            spool.releaseSubscriptions(scope)
            pump()
            assertEquals("neither was pushed", emptyList<String>(), spool.pushedTo(scope))
            assertEquals(emptySet<String>(), marks.ids.toSet())
            assertEquals(0, sender.sync.heldReseals())
            sender.sync.stop()
        }

    @Test
    fun `nothing is held or marked while no relay is configured, or for a re-seal whose root exports no scope`() =
        runTest {
            // B1, revision 8: with no relay configured no round would push or drop the entry, so its mark would never clear
            // and every start would re-seal it again. A mark left from before goes.
            val spool = FakeSpool()
            val marks = MemoryMarks().apply { ids += fid("dm1") }
            var relays = emptyList<String>()
            val sender = member(spool, alice, bob, liveUrls = { relays }, resealMarks = marks)
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("dm1"), alice, bob)), scopeHex(alice, bob))))
            assertEquals(0, sender.sync.heldReseals())
            assertEquals(emptySet<String>(), marks.ids.toSet())

            relays = listOf(url)
            sender.sync.onScopeTableChanged()
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("dm2"), alice, bob)), null)))
            assertEquals("no scope to ride", 0, sender.sync.heldReseals())
            assertEquals(emptySet<String>(), marks.ids.toSet())
            sender.sync.stop()
        }

    @Test
    fun `a held re-seal the spool already lists is taken there, and its mark clears`() =
        runTest {
            // B3: another pusher put the same bytes in first, so this phone never pushes them and its own push never marks
            // them taken; the listing, or digests that already agree, must.
            val spool = FakeSpool()
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val first = member(spool, alice, bob, custody = FakeCustody().apply { store(reseal, ForwardStore.ORIGIN_SELF, now) })
            first.sync.start(backgroundScope)
            pump()
            val dm = dmScope(alice, bob)
            assertEquals(listOf(blobOf(dm, reseal)), spool.pushedTo(dm.idHex))
            first.sync.stop()

            val marks = MemoryMarks()
            val sender = member(spool, alice, bob, resealMarks = marks)
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, dm.idHex)))
            pump()
            assertEquals("never pushed again", 1, spool.pushedTo(dm.idHex).size)
            assertEquals(emptySet<String>(), marks.ids.toSet())
            assertTrue(sender.scopeStatus(dm.idHex).converged)
            sender.sync.stop()
        }

    @Test
    fun `a re-seal the router dedups is held back even when custody holds no copy of the id`() =
        runTest {
            // B2: the original came only as a LoRa compact copy, or custody evicted it: no row under the id at all.
            val spool = FakeSpool()
            var wall = now
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val sender = member(spool, alice, bob, clock = { wall })
            var deduping = true
            val rows = mutableSetOf<String>()
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    clock = { wall },
                    admitted = { env -> !deduping.also { if (!it) rows += env.id } },
                    // Matched on sender and id, as the pipeline's record is: the call site must hand the copy's sender.
                    openedHere = { sender, id -> sender == alice && id in rows },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals(1L, receiver.metrics.spool().spoolResealHeldBack)
            deduping = false
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals(listOf(fid("dm1")), rows.toList())
            assertTrue(receiver.scopeStatus(scopeHex(alice, bob)).converged)
            sender.sync.stop()
            receiver.sync.stop()
        }

    // A copy the router's seen-copy queue refused (the session-set contract §4, "every route reaches the test").

    @Test
    fun `an untested copy met while the held-back set is full is accounted and counted`() =
        runTest {
            // Room at the spool for every copy, so none is evicted there and pruned from the set: the counts are exact.
            val spool = FakeSpool(maxFrames = 1_000)
            var wall = now
            val count = 600
            val copies = (0 until count).map { resealOf(dmFrame(fid("u$it"), alice, bob, body = byteArrayOf(1))) }
            val flooder =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { wall },
                    custody = FakeCustody().apply { copies.forEach { store(it, ForwardStore.ORIGIN_SELF, now) } },
                )
            // Every copy a held DM's, refused by a full queue: held back until the set is full, then accounted.
            val receiver = member(spool, bob, alice, clock = { wall }, admitted = { false }, untested = { true })
            receiver.sync.start(backgroundScope)
            pump()
            flooder.sync.start(backgroundScope)
            pump(20)
            tick { wall += ScopeSync.TICK_INTERVAL_MS }

            val stats = receiver.metrics.spool()
            assertEquals("held up to the set's bound", HELD_BACK_SET_MAX.toLong(), stats.spoolResealHeldBack)
            assertEquals("every copy past the set met it full", (count - HELD_BACK_SET_MAX).toLong(), stats.spoolHeldBackFull)
            assertTrue("every copy past the set accounted: ${stats.spoolAccounted}", stats.spoolAccounted >= stats.spoolHeldBackFull)
            flooder.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `an untested copy is not pulled again while the queue stays full, then once after it drains, and tested`() =
        runTest {
            val spool = FakeSpool()
            var wall = now
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val sender = member(spool, alice, bob, clock = { wall })
            var full = true
            val rows = mutableSetOf<String>()
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    clock = { wall },
                    admitted = { env -> !full.also { if (!it) rows += env.id } },
                    untested = { full },
                    seenCopyRoom = { if (full) 0 else Int.MAX_VALUE },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals("held once", 1L, receiver.metrics.spool().spoolResealHeldBack)
            val pulledOnce = spool.pulled.size
            // Past the dedup window, the queue still full: not pulled again at all (released by the drain, not a schedule).
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("no re-pull while the queue is full", pulledOnce, spool.pulled.size)
            assertEquals("not accounted while untested", 0L, receiver.metrics.spool().spoolAccounted)
            assertTrue("never admitted yet", rows.isEmpty())
            // The queue drains: one pull, admitted, tested.
            full = false
            repeat(4) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("one pull after the drain", pulledOnce + 1, spool.pulled.size)
            assertEquals("admitted once the queue had room", listOf(fid("dm1")), rows.toList())
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `an untested exact copy of a held dm is held back, not remembered as custodied`() =
        runTest {
            val spool = FakeSpool()
            var wall = now
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val sender = member(spool, alice, bob, clock = { wall })
            // By the time the copy settles, the receiver's custody holds these very bytes (they landed between its listing
            // and its pull, as a radio copy can): the relay's copy is byte-identical to custody's row.
            val custody = FakeCustody()
            var full = true
            val rows = mutableSetOf<String>()
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    clock = { wall },
                    custody = custody,
                    admitted = { env -> !full.also { if (!it) rows += env.id } },
                    untested = { custody.store(reseal, ForwardStore.ORIGIN_RELAY, now).let { full } },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals("held back for its test", 1L, receiver.metrics.spool().spoolResealHeldBack)
            // Past its wait it is pulled again although custody folds its bytes, and tested then.
            val pulledOnce = spool.pulled.size
            full = false
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("pulled again past its wait", pulledOnce + 1, spool.pulled.size)
            assertEquals("tested then", listOf(fid("dm1")), rows.toList())
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a drain releases no more untested copies in a round than the queue has room for`() =
        runTest {
            val spool = FakeSpool()
            var wall = now
            val reseals = (1..3).map { resealOf(dmFrame(fid("dm$it"), alice, bob)) }
            val sender = member(spool, alice, bob, clock = { wall })
            var room = 0
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    clock = { wall },
                    admitted = { false },
                    untested = { true },
                    seenCopyRoom = { room },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, reseals.map { Resealed(it, scopeHex(alice, bob)) })
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals("all three held", 3L, receiver.metrics.spool().spoolResealHeldBack)
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            val pulledHeld = spool.pulled.size
            // Room for one: one round releases one copy, not three.
            room = 1
            tick { wall += ScopeSync.TICK_INTERVAL_MS }
            assertEquals("one re-pull for room for one", pulledHeld + 1, spool.pulled.size)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `an untested copy met untested again at its retry is held again in its entry, waits for room again, then is tested`() =
        runTest {
            val spool = FakeSpool()
            var wall = now
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val sender = member(spool, alice, bob, clock = { wall })
            var full = true
            var room = 0
            val rows = mutableSetOf<String>()
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    clock = { wall },
                    admitted = { env -> !full.also { if (!it) rows += env.id } },
                    untested = { full },
                    seenCopyRoom = { room },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals("held once", 1L, receiver.metrics.spool().spoolResealHeldBack)
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            val pulledOnce = spool.pulled.size
            // The queue drains for a moment and refills: the drained retry comes back untested again.
            room = 1
            tick { wall += ScopeSync.TICK_INTERVAL_MS }
            room = 0
            assertEquals("pulled again on the drain", pulledOnce + 1, spool.pulled.size)
            val again = receiver.metrics.spool()
            assertEquals("held again", 2L, again.spoolResealHeldBack)
            assertEquals("never accounted untested", 0L, again.spoolAccounted)
            assertEquals("in its own entry: the set never met full", 0L, again.spoolHeldBackFull)
            assertTrue("never admitted yet", rows.isEmpty())
            // Past its new wait, the queue full again: it waits for room once more.
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("no re-pull while the queue is full again", pulledOnce + 1, spool.pulled.size)
            // Room returns: one pull, admitted, tested.
            full = false
            room = Int.MAX_VALUE
            repeat(4) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("one pull once room returns", pulledOnce + 2, spool.pulled.size)
            assertEquals("admitted then", listOf(fid("dm1")), rows.toList())
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a c-9-6-5 hold met untested at its retry is held again and waits for the queue's room like any untested hold`() =
        runTest {
            val spool = FakeSpool()
            var wall = now
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val sender = member(spool, alice, bob, clock = { wall })
            var full = false
            var room = 0
            var admit = false
            val rows = mutableSetOf<String>()
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    clock = { wall },
                    // Not admitted and not untested at first: C-9.6-5's hold (no row opened here), not the queue's.
                    admitted = { env -> admit.also { if (it) rows += env.id } },
                    untested = { full },
                    seenCopyRoom = { room },
                    openedHere = { _, _ -> false },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals("held for C-9.6-5", 1L, receiver.metrics.spool().spoolResealHeldBack)
            val pulledOnce = spool.pulled.size
            // Its one retry falls due (no room needed: it isn't untested) and meets a full queue.
            full = true
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("its retry pulled", pulledOnce + 1, spool.pulled.size)
            val again = receiver.metrics.spool()
            assertEquals("held again", 2L, again.spoolResealHeldBack)
            assertEquals("never accounted untested", 0L, again.spoolAccounted)
            // Now an untested hold: past its new wait, with no room, it isn't pulled.
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("no re-pull while the queue is full", pulledOnce + 1, spool.pulled.size)
            full = false
            admit = true
            room = Int.MAX_VALUE
            repeat(4) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("one pull once room returns", pulledOnce + 2, spool.pulled.size)
            assertEquals("admitted then", listOf(fid("dm1")), rows.toList())
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a held exact copy whose retry is handed on but not admitted leaves the set and lists no more`() =
        runTest {
            val spool = FakeSpool()
            var wall = now
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val sender = member(spool, alice, bob, clock = { wall })
            val custody = FakeCustody()
            var untested = true
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    clock = { wall },
                    custody = custody,
                    admitted = { false },
                    // Untested at first (held), then handed on and not admitted (a reopen guard, a refusal, the id re-marked).
                    untested = { custody.store(reseal, ForwardStore.ORIGIN_RELAY, now).let { untested } },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals("held back for its test", 1L, receiver.metrics.spool().spoolResealHeldBack)
            untested = false
            val pulledOnce = spool.pulled.size
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("pulled again once past its wait", pulledOnce + 1, spool.pulled.size)
            // Settled then, not held again: its entry is gone, so equal digests list no more and nothing is pulled again, even
            // on a new connection (which forgets what this one accepted).
            val lists = spool.listsFor(scopeHex(alice, bob))
            val pulls = spool.pulled.size
            spool.dropSockets()
            repeat(12) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals("no listing per round once settled", lists, spool.listsFor(scopeHex(alice, bob)))
            assertEquals("no further pulls", pulls, spool.pulled.size)
            assertEquals("never held again", 1L, receiver.metrics.spool().spoolResealHeldBack)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `an untested copy the sealed-again test would not take is accounted, not held`() =
        runTest {
            val spool = FakeSpool()
            val wall = now
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val sender = member(spool, alice, bob, clock = { wall })
            // A ctl DM, a peer outside the set, or an id no row holds: the test would not take it.
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    clock = { wall },
                    admitted = { false },
                    untested = { true },
                    sealedAgainCandidate = { false },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals("not held", 0L, receiver.metrics.spool().spoolResealHeldBack)
            assertTrue("accounted: ${receiver.metrics.spool()}", receiver.metrics.spool().spoolAccounted > 0)
            assertTrue(receiver.scopeStatus(scopeHex(alice, bob)).converged)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a contact that floods the held-back set gets each copy pulled at most twice and every listed one accounted`() =
        runTest {
            // S1: the set evicts nothing. Past its 512 a copy is accounted at once, and every held one is retried once.
            val spool = FakeSpool()
            var wall = now
            val count = 600
            val copies = (0 until count).map { resealOf(dmFrame(fid("o$it"), alice, bob, body = byteArrayOf(1))) }
            val flooder =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { wall },
                    custody = FakeCustody().apply { copies.forEach { store(it, ForwardStore.ORIGIN_SELF, now) } },
                )
            // No copy of any id in custody (B2's shape), so the receiver pushes nothing of its own into the scope.
            val receiver = member(spool, bob, alice, clock = { wall }, admitted = { false }, openedHere = { _, _ -> false })
            receiver.sync.start(backgroundScope)
            pump()
            flooder.sync.start(backgroundScope)
            pump(20)
            repeat(14) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }

            val scope = scopeHex(alice, bob)
            val stats = receiver.metrics.spool()
            assertTrue("the set filled: ${stats.spoolHeldBackFull}", stats.spoolHeldBackFull > 0)
            assertTrue(
                "no blob pulled more than twice",
                spool.pulled
                    .groupingBy { it }
                    .eachCount()
                    .values
                    .all { it <= 2 },
            )
            val status = receiver.scopeStatus(scope)
            assertTrue("every listed copy is accounted: ${status.localCount} vs ${status.spoolCount}", status.converged)
            flooder.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a held re-seal whose row is deleted leaves the hold and its mark within a round, and reaches no relay that lacked it`() =
        runTest {
            // Revision 7: a DM the person deleted is never pushed. Relay two never answered the SUB, so it never took it.
            val one = FakeSpool()
            val two = FakeSpool()
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1")
            val scope = scopeHex(alice, bob)
            two.holdSubscriptions(scope)
            val marks = MemoryMarks()
            val rows = mutableSetOf(fid("dm1"))
            val sender =
                member(
                    one,
                    alice,
                    bob,
                    dialer = Relays(mapOf(urls[0] to one, urls[1] to two)),
                    urls = urls,
                    existingAmong = { _, ids -> ids intersect rows },
                    resealMarks = marks,
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("dm1"), alice, bob)), scope)))
            pump()
            assertEquals(1, one.pushedTo(scope).size)
            assertEquals(setOf(fid("dm1")), marks.ids.toSet())

            rows.clear()
            tick()
            assertEquals(0, sender.sync.heldReseals())
            assertEquals(emptySet<String>(), marks.ids.toSet())
            two.releaseSubscriptions(scope)
            pump()
            assertEquals("never pushed where it was not", emptyList<String>(), two.pushedTo(scope))
            sender.sync.stop()
        }

    @Test
    fun `a failed row read keeps the held re-seal and pushes nothing for that peer that round`() =
        runTest {
            val spool = FakeSpool()
            var failing = true
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    existingAmong = { _, ids -> if (failing) error("the database is locked") else ids },
                )
            sender.sync.start(backgroundScope)
            pump()
            val scope = scopeHex(alice, bob)
            sender.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("dm1"), alice, bob)), scope)))
            pump()
            tick()
            assertEquals("kept: a failed read is no missing row", 1, sender.sync.heldReseals())
            assertEquals("and not pushed on a guess", emptyList<String>(), spool.pushedTo(scope))

            failing = false
            tick()
            assertEquals(1, spool.pushedTo(scope).size)
            sender.sync.stop()
        }

    @Test
    fun `a re-seal made while a relay is configured but not connected is held, and pushed once it connects`() =
        runTest {
            // Revision 8: the hold reads the configured relays, not the running workers.
            val spool = FakeSpool()
            var up = false
            val dialer =
                object : SpoolDialer {
                    override suspend fun dial(url: String): SpoolSocket? = if (up) spool.dial(url) else null
                }
            val marks = MemoryMarks()
            val sender = member(spool, alice, bob, dialer = dialer, resealMarks = marks)
            sender.sync.start(backgroundScope)
            pump()
            val scope = scopeHex(alice, bob)
            sender.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("dm1"), alice, bob)), scope)))
            assertEquals(1, sender.sync.heldReseals())
            assertEquals(setOf(fid("dm1")), marks.ids.toSet())

            up = true
            sender.sync.onRouteChanged()
            pump()
            assertEquals(1, spool.pushedTo(scope).size)
            assertEquals(emptySet<String>(), marks.ids.toSet())
            sender.sync.stop()
        }

    @Test
    fun `a start re-seal is recorded only once held, and a later re-seal of the same id is owed its own`() =
        runTest {
            // N-blobs: (a) a reset re-seals X again in the process whose start re-sealed it; (b) a start pass cut short before
            // its re-seal was held. Either way the next start must re-seal X, not clear its mark.
            val spool = FakeSpool()
            val scope = scopeHex(alice, bob)
            spool.holdSubscriptions(scope) // the relay never takes the push
            val marks = MemoryMarks().apply { ids += fid("x") }

            // (b): the start pass hands X out and the process dies before it is re-sealed.
            val cut = member(spool, alice, bob, resealMarks = marks)
            cut.sync.start(backgroundScope)
            pump()
            assertEquals(setOf(fid("x")), cut.sync.takeStartReseals())
            assertEquals("nothing recorded before the hold", emptySet<String>(), marks.restartedIds.toSet())
            cut.sync.stop()

            // (a): the next start re-seals X, then a reset re-seals it again in the same process.
            val next = member(spool, alice, bob, resealMarks = marks)
            next.sync.start(backgroundScope)
            pump()
            assertEquals("not cleared: never re-sealed", setOf(fid("x")), next.sync.takeStartReseals())
            next.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("x"), alice, bob), byteArrayOf(1)), scope)))
            assertEquals(setOf(fid("x")), marks.restartedIds.toSet())
            next.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("x"), alice, bob), byteArrayOf(2)), scope)))
            assertEquals("the reset's re-seal is owed its own start re-seal", emptySet<String>(), marks.restartedIds.toSet())
            next.sync.stop()

            val third = member(spool, alice, bob, resealMarks = marks)
            third.sync.start(backgroundScope)
            pump()
            assertEquals(setOf(fid("x")), third.sync.takeStartReseals())
            third.sync.stop()
        }

    @Test
    fun `the same signed bytes under another signature are accounted, and the scope converges`() =
        runTest {
            // Revision 8: a signature names one signing, and the blob seals it, so equal signed bytes alone are not this blob.
            val spool = FakeSpool()
            val original = dmFrame(fid("dm1"), alice, bob)
            val resigned = CarriedFrame(original.envelope, ByteArray(ScopeCrypto.SIG_BYTES) { 42 }, original.signed)
            val sender = member(spool, alice, bob, custody = FakeCustody().apply { store(resigned, ForwardStore.ORIGIN_SELF, now) })
            val receiver = member(spool, bob, alice, custody = FakeCustody().apply { store(original, ForwardStore.ORIGIN_RELAY, now) })
            sender.sync.start(backgroundScope)
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            repeat(2) { tick() }

            val scope = scopeHex(alice, bob)
            assertTrue("accounted, not taken as custodied", receiver.metrics.spool().spoolAccounted >= 1)
            assertTrue(receiver.scopeStatus(scope).converged)
            assertTrue(sender.scopeStatus(scope).converged)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `aCopyUnderAnIdCustodyHoldsFromAnotherSenderIsAccounted`() =
        runTest {
            // Revision 9: held back only for the sender custody already holds under the id.
            val spool = FakeSpool()
            val copy = resealOf(dmFrame(fid("x"), alice, bob))
            val sender = member(spool, alice, bob, custody = FakeCustody().apply { store(copy, ForwardStore.ORIGIN_SELF, now) })
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    custody = FakeCustody().apply { store(dmFrame(fid("x"), carol, bob), ForwardStore.ORIGIN_RELAY, now) },
                    admitted = { false },
                    openedHere = { _, _ -> false },
                )
            sender.sync.start(backgroundScope)
            pump()
            receiver.sync.start(backgroundScope)
            pump()
            assertEquals(0L, receiver.metrics.spool().spoolResealHeldBack)
            assertEquals(1L, receiver.metrics.spool().spoolAccounted)
            assertTrue(receiver.scopeStatus(scopeHex(alice, bob)).converged)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a start-pass id the caller skipped leaves the pass, so a later re-seal of it is its own`() =
        runTest {
            val spool = FakeSpool()
            val scope = scopeHex(alice, bob)
            spool.holdSubscriptions(scope) // the relay never takes the push
            val marks = MemoryMarks().apply { ids += fid("x") }
            val first = member(spool, alice, bob, resealMarks = marks)
            first.sync.start(backgroundScope)
            pump()
            assertEquals(setOf(fid("x")), first.sync.takeStartReseals())
            // The caller could not re-seal X (no key, or its row went stale) and ends the pass.
            first.sync.endStartPass()
            assertEquals("its mark goes with it", emptySet<String>(), marks.ids.toSet())
            first.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("x"), alice, bob)), scope)))
            assertEquals("a later re-seal is its own, not the start's", emptySet<String>(), marks.restartedIds.toSet())
            assertEquals(setOf(fid("x")), marks.ids.toSet())
            first.sync.stop()

            val next = member(spool, alice, bob, resealMarks = marks)
            next.sync.start(backgroundScope)
            pump()
            assertEquals("the next start re-seals it", setOf(fid("x")), next.sync.takeStartReseals())
            next.sync.stop()
        }

    @Test
    fun `a mark is re-sealed at most once at start, ever, beside a relay that never takes the push`() =
        runTest {
            // B1/S3: relay two never answers the scope's SUB, so it never takes the re-seal and the mark never clears by
            // push. Three restarts, each re-sealing what its start pass hands over (MeshManager.resealMarkedAtStart).
            val one = FakeSpool()
            val two = FakeSpool()
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1")
            val relays = Relays(mapOf(urls[0] to one, urls[1] to two))
            val scope = scopeHex(alice, bob)
            two.holdSubscriptions(scope)
            val marks = MemoryMarks()
            val first = member(one, alice, bob, dialer = relays, urls = urls, resealMarks = marks)
            first.sync.start(backgroundScope)
            pump()
            first.sync.onReseal(bob, listOf(Resealed(resealOf(dmFrame(fid("dm1"), alice, bob)), scope)))
            pump()
            first.sync.stop()
            assertEquals(setOf(fid("dm1")), marks.ids.toSet())

            var startReseals = 0
            repeat(3) { restart ->
                val next = member(one, alice, bob, dialer = relays, urls = urls, resealMarks = marks)
                next.sync.start(backgroundScope)
                pump()
                val due = next.sync.takeStartReseals()
                assertEquals("a pause and resume is no start", emptySet<String>(), next.sync.takeStartReseals())
                startReseals += due.size
                due.forEach { id ->
                    next.sync.onReseal(
                        bob,
                        listOf(Resealed(resealOf(dmFrame(id, alice, bob), byteArrayOf((restart + 10).toByte())), scope)),
                    )
                }
                pump()
                next.sync.stop()
            }
            assertEquals("one start re-seal for the mark, not one per start", 1, startReseals)
            assertEquals(emptySet<String>(), marks.ids.toSet())
        }

    @Test
    fun `a held re-seal with its custody original's id seals to its own blob and is pushed beside it`() =
        runTest {
            // Required finding 1: the seal cache keyed by (scope, id) handed the re-seal its original's blob, so `held`
            // kept one of the two and the re-seal never left.
            val spool = FakeSpool()
            val original = dmFrame(fid("dm1"), alice, bob)
            val reseal = resealOf(original)
            val custody = FakeCustody().apply { store(original, ForwardStore.ORIGIN_SELF, now) }
            val sender = member(spool, alice, bob, custody = custody)
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()

            val dm = dmScope(alice, bob)
            assertTrue("two blobs for one id", blobOf(dm, original) != blobOf(dm, reseal))
            assertEquals(setOf(blobOf(dm, original), blobOf(dm, reseal)), spool.pushedTo(dm.idHex).toSet())
            assertEquals(2, spool.pushedTo(dm.idHex).size)
            val status = sender.scopeStatus(dm.idHex)
            assertTrue("custody's original and the held re-seal fold to the spool's digest", status.converged)
            assertEquals(2, status.localCount)
            sender.sync.stop()
        }

    @Test
    fun `a re-seal and custody's copy of the same bytes fold as one blob, never XORed out`() =
        runTest {
            // Custody evicted the original and stored the re-seal's own flood once the id was free: the hold and custody
            // carry the same bytes, which must fold once, or the XOR fold would cancel the pair.
            val spool = FakeSpool()
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            val sender = member(spool, alice, bob, custody = FakeCustody().apply { store(reseal, ForwardStore.ORIGIN_SELF, now) })
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()

            val dm = dmScope(alice, bob)
            assertEquals(listOf(blobOf(dm, reseal)), spool.pushedTo(dm.idHex))
            val status = sender.scopeStatus(dm.idHex)
            assertTrue(status.converged)
            assertEquals(1, status.localCount)
            sender.sync.stop()
        }

    @Test
    fun `a re-seal rides the scope of the root it was sealed under, once the table derives it, and leaves when the root moves on`() =
        runTest {
            // The re-seal lands right after the commit that moved the root, before the table re-derives: it must not ride
            // the old live scope, where it cannot open, and must reach the new one once the table catches up.
            val spool = FakeSpool()
            val newRoot = ByteArray(32) { (it + 70).toByte() }
            val thirdRoot = ByteArray(32) { (it + 130).toByte() }
            var root = pairwiseRoot
            var current: String? = hex(ScopeCrypto.dmScopeId(newRoot, alice, bob))
            val sender = member(spool, alice, bob, roots = { listOf(ScopeRoots(bob, root)) }, dmScopeOf = { current })
            sender.sync.start(backgroundScope)
            pump()
            val old = dmScope(alice, bob)
            val new = dmScope(alice, bob, newRoot)
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            sender.sync.onReseal(bob, listOf(Resealed(reseal, new.idHex)))
            pump()
            assertEquals("not into the table's stale live scope", emptyList<String>(), spool.pushedTo(old.idHex))
            assertTrue(sender.scopeStatus(old.idHex).converged)

            root = newRoot
            sender.sync.onScopeTableChanged()
            pump()
            assertEquals(listOf(blobOf(new, reseal)), spool.pushedTo(new.idHex))

            // The session moves on again: the stale re-seal leaves the hold and goes into no newer scope.
            current = hex(ScopeCrypto.dmScopeId(thirdRoot, alice, bob))
            root = thirdRoot
            sender.sync.onScopeTableChanged()
            pump()
            tick()
            assertEquals(0, sender.sync.heldReseals())
            val third = dmScope(alice, bob, thirdRoot)
            assertEquals(emptyList<String>(), spool.pushedTo(third.idHex))
            assertTrue(sender.scopeStatus(third.idHex).converged)
            sender.sync.stop()
        }

    @Test
    fun `a re-seal held before the relays answer is pushed at the first round after, at every relay`() =
        runTest {
            val one = FakeSpool()
            val two = FakeSpool()
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1")
            val scope = scopeHex(alice, bob)
            one.holdSubscriptions(scope)
            two.holdSubscriptions(scope)
            val sender = member(one, alice, bob, dialer = Relays(mapOf(urls[0] to one, urls[1] to two)), urls = urls)
            sender.sync.start(backgroundScope)
            pump()
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scope)))
            pump()
            assertEquals(1, sender.sync.heldReseals())
            assertEquals(emptyList<String>(), one.pushedTo(scope))
            one.releaseSubscriptions(scope)
            two.releaseSubscriptions(scope)
            pump()

            val dm = dmScope(alice, bob)
            assertEquals(listOf(blobOf(dm, reseal)), one.pushedTo(dm.idHex))
            assertEquals(listOf(blobOf(dm, reseal)), two.pushedTo(dm.idHex))
            assertTrue(sender.sync.status().all { status -> status.scopes.single { it.scopeHex == dm.idHex }.converged })
            sender.sync.stop()
        }

    @Test
    fun `a held re-seal rides its peer's live DM scope alone, never a retiring one, a pair scope or another peer's`() =
        runTest {
            val spool = FakeSpool()
            val oldRoot = ByteArray(32) { (it + 90).toByte() }
            val pairSecret = ByteArray(32) { (it + 110).toByte() }
            val carolRoot = ByteArray(32) { (it + 50).toByte() }
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    roots = {
                        listOf(
                            ScopeRoots(bob, pairwiseRoot, prevPairwiseRoot = oldRoot, prevRootExpiresAt = now + dayMs),
                            ScopeRoots(carol, carolRoot),
                        )
                    },
                    pairs = { listOf(PairScopeRoots(bob, pairSecret)) },
                )
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()

            val live = dmScope(alice, bob)
            val retiring = dmScope(alice, bob, oldRoot)
            val pair =
                Scope(
                    ScopeCrypto.pairScopeId(pairSecret, alice, bob),
                    ScopeCrypto.pairSealKeys(pairSecret, alice, bob),
                    ScopeRegistry.DEFAULT_BOUNDS,
                    peerId = bob,
                    pair = true,
                )
            val carols = dmScope(alice, carol, carolRoot)
            assertEquals(listOf(blobOf(live, reseal)), spool.pushedTo(live.idHex))
            for (other in listOf(retiring, pair, carols)) {
                assertTrue("${other.idHex} was subscribed", other.idHex in spool.subscribedScopes)
                assertEquals(emptyList<String>(), spool.pushedTo(other.idHex))
                assertTrue("and its fold never counts the re-seal", sender.scopeStatus(other.idHex).converged)
            }
            sender.sync.stop()
        }

    @Test
    fun `a re-seal past its sentAt plus the scope's TTL is never held, folded or pushed`() =
        runTest {
            val spool = FakeSpool()
            var wall = 10 * dayMs
            val scope = scopeHex(alice, bob)
            spool.holdSubscriptions(scope)
            val sender = member(spool, alice, bob, clock = { wall })
            sender.sync.start(backgroundScope)
            pump()
            // Dead on arrival (C-9.2-1): refused at the hand-off.
            val dead = resealOf(dmFrame(fid("dm1"), alice, bob, sentAt = wall - ScopeRegistry.DEFAULT_TTL_MS))
            sender.sync.onReseal(bob, listOf(Resealed(dead, scope)))
            assertEquals(0, sender.sync.heldReseals())
            // Live when held, dead by the first round that can push.
            val lapsing = resealOf(dmFrame(fid("dm2"), alice, bob, sentAt = wall - ScopeRegistry.DEFAULT_TTL_MS + 1))
            sender.sync.onReseal(bob, listOf(Resealed(lapsing, scope)))
            assertEquals(1, sender.sync.heldReseals())
            wall += 1
            spool.releaseSubscriptions(scope)
            pump()

            val dm = dmScope(alice, bob)
            assertEquals(emptyList<String>(), spool.pushedTo(dm.idHex))
            assertEquals(0, sender.sync.heldReseals())
            assertTrue(sender.scopeStatus(dm.idHex).converged)
            sender.sync.stop()
        }

    @Test
    fun `a newer re-seal replaces the older, whose spool copy folds as accounted and is never pulled back`() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val original = dmFrame(fid("dm1"), alice, bob)
            val first = resealOf(original, byteArrayOf(4))
            val second = resealOf(original, byteArrayOf(5))
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(first, scopeHex(alice, bob))))
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(second, scopeHex(alice, bob))))
            pump()
            repeat(2) { tick() }

            val dm = dmScope(alice, bob)
            assertEquals(1, sender.sync.heldReseals())
            assertEquals(listOf(blobOf(dm, first), blobOf(dm, second)), spool.pushedTo(dm.idHex))
            assertEquals(setOf(blobOf(dm, first), blobOf(dm, second)), spool.liveIds(dm.idHex))
            assertTrue("never asked for", spool.pulled.isEmpty())
            assertTrue(sender.delivered.isEmpty())
            val status = sender.scopeStatus(dm.idHex)
            assertTrue(status.converged)
            assertEquals(2, status.localCount)
            sender.sync.stop()
        }

    @Test
    fun `a re-seal that expires from the hold leaves the digest equal, with no re-push and no pull`() =
        runTest {
            val spool = FakeSpool()
            var wall = 10 * dayMs
            val sender = member(spool, alice, bob, clock = { wall })
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob, sentAt = wall))
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            val dm = dmScope(alice, bob)
            assertEquals(listOf(blobOf(dm, reseal)), spool.pushedTo(dm.idHex))

            // Past its sentAt + 48 h; this spool keeps the copy (its own retention runs from its receipt).
            tick { wall += ScopeRegistry.DEFAULT_TTL_MS }
            tick()
            assertEquals(0, sender.sync.heldReseals())
            assertEquals("pushed once", listOf(blobOf(dm, reseal)), spool.pushedTo(dm.idHex))
            assertTrue(spool.pulled.isEmpty())
            assertTrue("the accounted copy folds in its place", sender.scopeStatus(dm.idHex).converged)
            sender.sync.stop()
        }

    @Test
    fun `an ack ends the hold, so a copy the spool evicts is never pushed again`() =
        runTest {
            val spool = FakeSpool()
            val acked = mutableSetOf<String>()
            val sender = member(spool, alice, bob, ackedAmong = { _, ids -> ids intersect acked })
            val reseal = resealOf(dmFrame(fid("dm1"), alice, bob))
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            val dm = dmScope(alice, bob)
            assertEquals(listOf(blobOf(dm, reseal)), spool.pushedTo(dm.idHex))

            acked += fid("dm1") // Bob's sealed receipt ticked the row
            tick()
            assertEquals(0, sender.sync.heldReseals())
            spool.expire(dm.idHex, blobOf(dm, reseal))
            pump()
            tick()
            assertEquals("not pushed again", listOf(blobOf(dm, reseal)), spool.pushedTo(dm.idHex))
            assertTrue(sender.scopeStatus(dm.idHex).converged)
            sender.sync.stop()
        }

    @Test
    fun `a pulled re-seal whose original custody holds is accounted, its original custodied, and both sides converge`() =
        runTest {
            // Required finding 3: custody keeps the original's bytes under the id,
            // so the re-seal's blob is one it never folds. Remembered as custodied,
            // it would sit unfolded until custody aged the original out a day later.
            val spool = FakeSpool()
            val original = dmFrame(fid("dm1"), alice, bob)
            val reseal = resealOf(original)
            val sender = member(spool, alice, bob, custody = FakeCustody().apply { store(original, ForwardStore.ORIGIN_SELF, now) })
            val receiver = member(spool, bob, alice, custody = FakeCustody().apply { store(original, ForwardStore.ORIGIN_RELAY, now) })
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            receiver.sync.start(backgroundScope)
            pump()

            val dm = dmScope(alice, bob)
            assertEquals("the re-seal was pulled and handed to the router", listOf(fid("dm1")), receiver.delivered.map { it.id })
            assertArrayEquals(reseal.signed, receiver.wires.single().signed)
            assertEquals("the re-seal accounted; the original, whose bytes custody holds, not", 1L, receiver.metrics.spool().spoolAccounted)
            val status = receiver.scopeStatus(dm.idHex)
            assertTrue("the next round's anchor equals the local fold", status.converged)
            assertEquals(2, status.localCount)
            assertTrue(sender.scopeStatus(dm.idHex).converged)
            // A further round lists nothing and pulls nothing.
            val pulls = spool.pulled.size
            tick()
            assertEquals(pulls, spool.pulled.size)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a re-seal the router dedups, with no message row, is pulled again once the window ends, and then accounted`() =
        runTest {
            // C-9.6-5: the original was refused without a reopen (a downgrade the gates settled), so the router drops the
            // re-seal's id for its window. Settled or accounted now, the re-seal would never open.
            val spool = FakeSpool()
            var wall = now
            val original = dmFrame(fid("dm1"), alice, bob)
            val reseal = resealOf(original)
            val sender = member(spool, alice, bob, clock = { wall })
            var deduping = true
            val rows = mutableSetOf<String>()
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    custody = FakeCustody().apply { store(original, ForwardStore.ORIGIN_RELAY, now) },
                    clock = { wall },
                    admitted = { env -> !deduping.also { if (!it) rows += env.id } },
                    openedHere = { _, id -> id in rows },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            pump()
            // Joins after the push, so its first copy is a pull, as a backlog's is.
            receiver.sync.start(backgroundScope)
            pump()
            val dm = dmScope(alice, bob)
            val blob = blobOf(dm, reseal)
            assertEquals(1, spool.pulled.count { it == blob })
            assertEquals(1L, receiver.metrics.spool().spoolResealHeldBack)
            assertEquals("held back, not accounted", 0L, receiver.metrics.spool().spoolAccounted)

            // Inside the window: listed, never pulled again.
            repeat(5) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals(1, spool.pulled.count { it == blob })

            // Past the window and a round: the router's dedup has lapsed, and the copy opens.
            deduping = false
            repeat(8) { tick { wall += ScopeSync.TICK_INTERVAL_MS } }
            assertEquals(2, spool.pulled.count { it == blob })
            assertEquals(listOf(fid("dm1")), rows.toList())
            assertEquals(1L, receiver.metrics.spool().spoolAccounted)
            assertTrue(receiver.scopeStatus(dm.idHex).converged)
            sender.sync.stop()
            receiver.sync.stop()
        }

    @Test
    fun `a re-seal the router dedups while a row already answers its id is accounted at once`() =
        runTest {
            // The re-seal reached this phone over a radio first: the row exists, so no hold-back, and the spool copy folds.
            val spool = FakeSpool()
            val original = dmFrame(fid("dm1"), alice, bob)
            val reseal = resealOf(original)
            val sender = member(spool, alice, bob)
            val receiver =
                member(
                    spool,
                    bob,
                    alice,
                    custody = FakeCustody().apply { store(original, ForwardStore.ORIGIN_RELAY, now) },
                    admitted = { false },
                    openedHere = { _, _ -> true },
                )
            sender.sync.start(backgroundScope)
            pump()
            sender.sync.onReseal(bob, listOf(Resealed(reseal, scopeHex(alice, bob))))
            receiver.sync.start(backgroundScope)
            pump()
            val dm = dmScope(alice, bob)
            assertEquals(0L, receiver.metrics.spool().spoolResealHeldBack)
            assertEquals(1L, receiver.metrics.spool().spoolAccounted)
            assertTrue(receiver.scopeStatus(dm.idHex).converged)
            sender.sync.stop()
            receiver.sync.stop()
        }

    /** A [SpoolUploadLedger] that outlives the [ScopeSync] it was handed to, as the database does a process. */
    private class MemoryUploadLedger : SpoolUploadLedger {
        private val rows = mutableMapOf<String, MutableMap<String, Long>>()

        fun count(scopeHex: String): Int = synchronized(rows) { rows[scopeHex]?.size ?: 0 }

        override suspend fun load(now: Long): Map<String, Map<String, Long>> =
            synchronized(rows) { rows.mapValues { (_, ids) -> ids.filterValues { it > now } } }

        override suspend fun record(
            scopeHex: String,
            blobIdHex: String,
            expiresAt: Long,
            keep: Int,
        ) {
            synchronized(rows) { rows.getOrPut(scopeHex) { linkedMapOf() }[blobIdHex] = expiresAt }
        }

        override suspend fun forget(
            scopeHex: String,
            blobIdHex: String,
        ) {
            synchronized(rows) { rows[scopeHex]?.remove(blobIdHex) }
        }

        override suspend fun expire(now: Long) {
            synchronized(rows) { rows.values.forEach { ids -> ids.values.removeAll { it <= now } } }
        }

        override suspend fun forgetScopes(scopes: Set<String>) {
            synchronized(rows) { rows.keys.removeAll(scopes) }
        }
    }

    // --- The session set over a relay (the session-set contract §11): every session a scope, and the copy count. ---

    /** A held session's export root, by index. */
    private fun setRoot(i: Int) = ByteArray(32) { (i * 7 + it).toByte() }

    /** [peer]'s set roots for sessions [indices], in add order, the first the unit anchor and the last the second member. */
    private fun setRoots(
        peer: String,
        indices: List<Int>,
    ) = ScopeRoots(
        peer,
        setRoot(indices.first()),
        sessions =
            indices.mapIndexed { at, i ->
                SetSessionRoot(
                    setRoot(i),
                    i.toLong(),
                    unitIndex =
                        if (at == 0) {
                            0
                        } else if (at == indices.lastIndex) {
                            1
                        } else {
                            null
                        },
                )
            },
    )

    /** The set scope session [i] with [peer] derives, as [self] sees it. */
    private fun setScope(
        self: String,
        peer: String,
        i: Int,
    ) = Scope(
        id = ScopeCrypto.dmScopeId(setRoot(i), self, peer),
        keys = ScopeCrypto.dmSealKeys(setRoot(i), self, peer),
        bounds = ScopeRegistry.DEFAULT_BOUNDS,
        peerId = peer,
        set = true,
    )

    /** The set scopes [frame] was pushed into, of sessions [indices]. */
    private fun FakeSpool.scopesHolding(
        self: String,
        peer: String,
        indices: List<Int>,
        frame: CarriedFrame,
    ): List<Int> = indices.filter { i -> setScope(self, peer, i).let { blobOf(it, frame) in pushedTo(it.idHex) } }

    @Test
    fun `each own frame kind reaches each of three set scopes`() =
        runTest {
            val spool = FakeSpool()
            val custody = FakeCustody()
            val dm = dmFrame(fid("dm"), alice, bob)
            val profile = profileFrame(fid("profile"), alice)
            val pq = pqKeysFrame(fid("pq"), alice)
            custody.store(dm, ForwardStore.ORIGIN_SELF, now)
            custody.store(profile, ForwardStore.ORIGIN_SELF, now)
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    custody = custody,
                    roots = { listOf(setRoots(bob, listOf(1, 2, 3))) },
                    ownPqKeys = { pq },
                    pqCapable = { true },
                )
            sender.sync.start(backgroundScope)
            pump()
            for (frame in listOf(dm, profile, pq)) {
                assertEquals(
                    "${frame.envelope.type} in every scope",
                    listOf(1, 2, 3),
                    spool.scopesHolding(alice, bob, listOf(1, 2, 3), frame),
                )
            }
            sender.sync.stop()
        }

    @Test
    fun `a frame in two set scopes is pulled once a round, and both scopes converge`() =
        runTest {
            val spool = FakeSpool()
            val theirs = FakeCustody()
            val frame = dmFrame(fid("from-bob"), bob, alice)
            theirs.store(frame, ForwardStore.ORIGIN_SELF, now)
            val bobs = member(spool, bob, alice, custody = theirs, roots = { listOf(setRoots(alice, listOf(1, 2))) })
            bobs.sync.start(backgroundScope)
            pump()
            assertEquals(listOf(1, 2), spool.scopesHolding(bob, alice, listOf(1, 2), frame))
            bobs.sync.stop()

            val alices = member(spool, alice, bob, roots = { listOf(setRoots(bob, listOf(1, 2))) })
            alices.sync.start(backgroundScope)
            pump()
            assertEquals("delivered once", 1, alices.delivered.count { it.id == frame.envelope.id })
            assertEquals("pulled from one scope only", 1, spool.pulled.size)
            listOf(1, 2).forEach { assertTrue("session $it converges", alices.scopeStatus(setScope(alice, bob, it).idHex).converged) }
            alices.sync.stop()
        }

    /**
     * A contact that adds a session every minute for an hour, each new one the unit anchor: our frame reaches at most four
     * of its scopes on the relay, its own frame we custody one, and each scope still reaches digest equality.
     */
    @Test
    fun `an hour of a session a minute spends four places for our frame and one for the peer's`() =
        runTest {
            val spool = FakeSpool()
            val custody = FakeCustody()
            val ours = dmFrame(fid("ours"), alice, bob)
            val peers = dmFrame(fid("theirs"), bob, alice)
            custody.store(ours, ForwardStore.ORIGIN_SELF, now)
            custody.store(peers, ForwardStore.ORIGIN_RELAY, now)
            var minute = 1
            // The set holds four sessions at most; the newest is the anchor, and the oldest goes as each is added.
            val held = { (maxOf(1, minute - 3)..minute).toList().reversed() }
            val sender = member(spool, alice, bob, custody = custody, roots = { listOf(setRoots(bob, held())) })
            sender.sync.start(backgroundScope)
            pump()
            repeat(59) {
                minute++
                sender.sync.onScopeTableChanged()
                pump(rounds = 60)
            }
            val all = (1..60).toList()
            val ourScopes = spool.scopesHolding(alice, bob, all, ours)
            val peerScopes = spool.scopesHolding(alice, bob, all, peers)
            assertEquals("our frame: four places", 4, ourScopes.size)
            assertEquals("the peer's frame: one place, the anchor at the time", 1, peerScopes.size)
            assertEquals("no blob pushed twice", spool.pushed.size, spool.pushed.toSet().size)
            held().forEach { i -> assertTrue("session $i converges", sender.scopeStatus(setScope(alice, bob, i).idHex).converged) }
            sender.sync.stop()
        }

    @Test
    fun `our profile and pqkeys count four places for each peer`() =
        runTest {
            val spool = FakeSpool()
            val custody = FakeCustody()
            val profile = profileFrame(fid("profile"), alice)
            val pq = pqKeysFrame(fid("pq"), alice)
            custody.store(profile, ForwardStore.ORIGIN_SELF, now)
            val bobSessions = listOf(1, 2, 3, 4, 5)
            val carolSessions = listOf(11, 12, 13)
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    custody = custody,
                    roots = { listOf(setRoots(bob, bobSessions), setRoots(carol, carolSessions)) },
                    ownPqKeys = { pq },
                    pqCapable = { true },
                )
            sender.sync.start(backgroundScope)
            pump()
            for (frame in listOf(profile, pq)) {
                assertEquals(4, spool.scopesHolding(alice, bob, bobSessions, frame).size)
                assertEquals(
                    "another peer's scopes are counted apart",
                    carolSessions,
                    spool.scopesHolding(alice, carol, carolSessions, frame),
                )
            }
            sender.sync.stop()
        }

    /**
     * Revision 137 item 1: a restart mark's "everywhere" is every plan scope of the peer at each relay that isn't parked. A set
     * re-seal taken by one of the peer's two scopes at the relay, its other scope's SUB still unanswered (so it can't push
     * there yet), keeps its mark through a kill; the mark goes once that scope takes it too.
     */
    @Test
    fun `a set re-seal's mark stays until every scope of the peer at the relay took it`() =
        runTest {
            val spool = FakeSpool()
            val marks = MemoryMarks()
            val roots = { listOf(setRoots(bob, listOf(1, 2))) }
            val other = setScope(alice, bob, 2).idHex
            spool.holdSubscriptions(other)
            val first = member(spool, alice, bob, roots = roots, heldRootTags = { setOf(1L, 2L) }, resealMarks = marks)
            first.sync.start(backgroundScope)
            pump()
            val reseal = resealOf(dmFrame(fid("dm"), alice, bob))
            first.sync.onReseal(bob, listOf(Resealed(reseal, setScope(alice, bob, 1).idHex, sessionTag = 1L)))
            pump()
            assertEquals("one scope took it", listOf(1), spool.scopesHolding(alice, bob, listOf(1), reseal))
            assertEquals("the other scope can't take it yet: the mark stays", setOf(fid("dm")), marks.ids.toSet())
            first.sync.stop()

            // A kill between the scopes: the mark is still there for the next start, whose push the other scope takes.
            spool.releaseSubscriptions(other)
            val next = member(spool, alice, bob, roots = roots, heldRootTags = { setOf(1L, 2L) }, resealMarks = marks)
            assertEquals(setOf(fid("dm")), next.sync.markedReseals())
            next.sync.start(backgroundScope)
            pump()
            next.sync.onReseal(bob, listOf(Resealed(reseal, setScope(alice, bob, 1).idHex, sessionTag = 1L)))
            pump()
            assertEquals(listOf(1, 2), spool.scopesHolding(alice, bob, listOf(1, 2), reseal))
            assertEquals("every scope took it", emptySet<String>(), marks.ids.toSet())
            next.sync.stop()
        }

    /** The same mark, with the peer's other scope parked (`quota`): a parked scope is owed nothing, and the mark goes. */
    @Test
    fun `a set re-seal's mark goes once the peer's only other scope is parked`() =
        runTest {
            val spool = FakeSpool()
            val marks = MemoryMarks()
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    roots = { listOf(setRoots(bob, listOf(1, 2))) },
                    heldRootTags = { setOf(1L, 2L) },
                    resealMarks = marks,
                )
            sender.sync.start(backgroundScope)
            pump()
            spool.pushQuota += setScope(alice, bob, 2).idHex
            val reseal = resealOf(dmFrame(fid("dm"), alice, bob))
            sender.sync.onReseal(bob, listOf(Resealed(reseal, setScope(alice, bob, 1).idHex, sessionTag = 1L)))
            pump()
            assertEquals(listOf(1), spool.scopesHolding(alice, bob, listOf(1, 2), reseal))
            assertEquals("the parked scope is owed nothing", emptySet<String>(), marks.ids.toSet())
            sender.sync.stop()
        }

    @Test
    fun `a set re-seal rides every scope through a second pass, and leaves with its session`() =
        runTest {
            val spool = FakeSpool()
            var tags: Set<Long> = setOf(1L, 2L, 3L)
            val sender = member(spool, alice, bob, roots = { listOf(setRoots(bob, listOf(1, 2, 3))) }, heldRootTags = { tags })
            sender.sync.start(backgroundScope)
            pump()
            val dm = dmFrame(fid("dm"), alice, bob)
            val first = resealOf(dm, byteArrayOf(1))
            sender.sync.onReseal(bob, listOf(Resealed(first, setScope(alice, bob, 2).idHex, sessionTag = 2L)))
            pump()
            assertEquals(listOf(1, 2, 3), spool.scopesHolding(alice, bob, listOf(1, 2, 3), first))
            // The second pass seals again under session 3: its new bytes replace the first in the hold, into every scope.
            val second = resealOf(dm, byteArrayOf(2))
            sender.sync.onReseal(bob, listOf(Resealed(second, setScope(alice, bob, 3).idHex, sessionTag = 3L)))
            pump()
            assertEquals(listOf(1, 2, 3), spool.scopesHolding(alice, bob, listOf(1, 2, 3), second))
            assertEquals(1, sender.sync.heldReseals())
            // Session 3 leaves the set: its re-seal leaves the hold.
            tags = setOf(1L, 2L)
            sender.sync.onCustodyChanged()
            pump()
            assertEquals(0, sender.sync.heldReseals())
            sender.sync.stop()
        }

    @Test
    fun `a re-seal run refunds the pushes a frame spent, and a heard loss opens the new session's scope`() =
        runTest {
            val spool = FakeSpool()
            val custody = FakeCustody()
            val dm = dmFrame(fid("dm"), alice, bob)
            custody.store(dm, ForwardStore.ORIGIN_SELF, now)
            var sessions = listOf(1, 2, 3, 4)
            val sender = member(spool, alice, bob, custody = custody, roots = { listOf(setRoots(bob, sessions)) })
            sender.sync.start(backgroundScope)
            pump()
            assertEquals(listOf(1, 2, 3, 4), spool.scopesHolding(alice, bob, listOf(1, 2, 3, 4), dm))
            // A heard loss: the peer's new session 5 joins, and the run's re-seal is sealed under it.
            sessions = listOf(1, 2, 3, 4, 5)
            sender.sync.onScopeTableChanged()
            pump()
            assertEquals("no place left for a fifth scope", emptyList<Int>(), spool.scopesHolding(alice, bob, listOf(5), dm))
            sender.sync.onResealRun(bob, lossSessionTag = 5L)
            val reseal = resealOf(dm)
            sender.sync.onReseal(bob, listOf(Resealed(reseal, setScope(alice, bob, 5).idHex, sessionTag = 5L)))
            pump()
            assertEquals("the new session's scope takes the original", listOf(5), spool.scopesHolding(alice, bob, listOf(5), dm))
            assertEquals("and the re-seal", listOf(1, 2, 3, 4, 5), spool.scopesHolding(alice, bob, listOf(1, 2, 3, 4, 5), reseal))
            sender.sync.stop()
        }

    @Test
    fun `a set peer subscribes only once accepted`() =
        runTest {
            val spool = FakeSpool()
            val custody = FakeCustody()
            custody.store(profileFrame(fid("profile"), alice), ForwardStore.ORIGIN_SELF, now)
            custody.store(dmFrame(fid("dm"), alice, bob), ForwardStore.ORIGIN_SELF, now)
            // The ratchet's export lists a set peer only once it is accepted (revision 113); before that, nothing.
            var accepted = false
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    custody = custody,
                    roots = { if (accepted) listOf(setRoots(bob, listOf(1, 2))) else emptyList() },
                    pqCapable = { true },
                    ownPqKeys = { pqKeysFrame(fid("pq"), alice) },
                )
            sender.sync.start(backgroundScope)
            pump()
            assertTrue("no subscription", spool.subAttempts.isEmpty())
            assertTrue("no push", spool.pushed.isEmpty())
            accepted = true
            sender.sync.onScopeTableChanged()
            pump()
            listOf(1, 2).forEach { i ->
                val scope = setScope(alice, bob, i)
                assertTrue(spool.subAttempts.containsKey(scope.idHex))
                assertEquals(3, spool.pushedTo(scope.idHex).size)
                assertTrue(sender.scopeStatus(scope.idHex).converged)
            }
            sender.sync.stop()
        }

    /**
     * A scope whose digests stay apart for a reason no round can mend (our own frame tombstoned there) lists once a tick, not
     * back to back, while it also holds aside a frame of the peer's that it accounted.
     */
    @Test
    fun `a set scope that cannot converge lists once a tick, with a frame held aside`() =
        runTest {
            val spool = FakeSpool()
            val theirs = FakeCustody()
            val bobsDm = dmFrame(fid("from-bob"), bob, alice)
            theirs.store(bobsDm, ForwardStore.ORIGIN_SELF, now)
            val bobs = member(spool, bob, alice, custody = theirs, roots = { listOf(setRoots(alice, listOf(1, 2))) })
            bobs.sync.start(backgroundScope)
            pump()
            bobs.sync.stop()

            assertTrue("bob's DM sits in the second scope", 2 in spool.scopesHolding(bob, alice, listOf(1, 2), bobsDm))

            val ours = FakeCustody()
            val alicesDm = dmFrame(fid("from-alice"), alice, bob)
            ours.store(alicesDm, ForwardStore.ORIGIN_SELF, now)
            val alices = member(spool, alice, bob, custody = ours, roots = { listOf(setRoots(bob, listOf(1, 2))) })
            alices.sync.start(backgroundScope)
            pump()
            val second = setScope(alice, bob, 2)
            assertEquals(listOf(2), spool.scopesHolding(alice, bob, listOf(2), alicesDm))
            // The spool ages Alice's DM out of the second scope: she still holds it, so that scope's digests never meet.
            spool.expire(second.idHex, blobOf(second, alicesDm))
            pump()
            val lists = spool.listsFor(second.idHex)
            val pushes = spool.pushedTo(second.idHex).size
            repeat(10) { pump(rounds = 60) }
            assertTrue("listed ${spool.listsFor(second.idHex) - lists} times in 10 ticks", spool.listsFor(second.idHex) - lists <= 10)
            assertTrue(
                "pushed ${spool.pushedTo(second.idHex).size - pushes} times in 10 ticks",
                spool.pushedTo(second.idHex).size - pushes <= 10,
            )
            // Bob's DM sits in the second scope, which isn't his unit anchor for Alice: held aside there, never pulled from it.
            assertFalse("the frame held aside is never pulled", blobOf(second, bobsDm) in spool.pulled)
            assertTrue("and delivered at most once", alices.delivered.count { it.id == bobsDm.envelope.id } <= 1)
            alices.sync.stop()
        }

    @Test
    fun `a unit move re-ranks only a peer in the table, with no re-derivation`() =
        runTest {
            val spool = FakeSpool()
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    roots = { listOf(setRoots(bob, listOf(1, 2))) },
                    unitOf = { peer -> if (peer == bob) mapOf(1L to 1, 2L to 0) else mapOf(9L to 0) },
                )
            sender.sync.start(backgroundScope)
            pump()
            val derived = sender.metrics.spool().spoolTablesDerived
            val first = setScope(alice, bob, 1).idHex
            val second = setScope(alice, bob, 2).idHex
            assertEquals(mapOf(first to 0, second to 1), sender.sync.unitRanks())

            val launches = sender.sync.unitMoves.launches()
            sender.sync.onUnitMoved(carol)
            assertEquals("a peer outside the table launches nothing", launches, sender.sync.unitMoves.launches())
            pump()
            assertEquals("a peer outside the table moves nothing", derived, sender.metrics.spool().spoolTablesDerived)
            assertEquals(mapOf(first to 0, second to 1), sender.sync.unitRanks())

            sender.sync.onUnitMoved(bob)
            pump()
            assertEquals("re-ranked in place", mapOf(first to 1, second to 0), sender.sync.unitRanks())
            assertEquals("never re-derived", derived, sender.metrics.spool().spoolTablesDerived)
            sender.sync.stop()
        }

    @Test
    fun `a burst of unit moves leaves one pending re-rank and reads the unit once`() =
        runTest {
            val spool = FakeSpool()
            var reads = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    roots = { listOf(setRoots(bob, listOf(1, 2))) },
                    unitOf = { peer ->
                        reads++
                        if (peer == bob) mapOf(1L to 1, 2L to 0) else null
                    },
                )
            sender.sync.start(backgroundScope)
            pump()
            val launches = sender.sync.unitMoves.launches()
            // A thousand moves before the drain gets its turn: one job, one pending peer.
            repeat(1_000) { sender.sync.onUnitMoved(bob) }
            assertEquals(1, sender.sync.unitMoves.launches() - launches)
            assertEquals(1, sender.sync.unitMoves.pendingCount())
            pump()
            assertEquals("the unit read once", 1, reads)
            assertEquals(0, sender.sync.unitMoves.pendingCount())
            assertEquals(mapOf(setScope(alice, bob, 1).idHex to 1, setScope(alice, bob, 2).idHex to 0), sender.sync.unitRanks())
            sender.sync.stop()
        }

    @Test
    fun `a refund asked for before the first table is applied once it is derived`() =
        runTest {
            val spool = FakeSpool()
            val logged = java.util.Collections.synchronizedList(mutableListOf<String>())
            val sender = member(spool, alice, bob, roots = { listOf(setRoots(bob, listOf(1, 2))) }, log = { logged += it })
            sender.sync.start(backgroundScope)
            // Asked before the first derivation ran: it waits for the table rather than finding no scope.
            val first = async(start = CoroutineStart.UNDISPATCHED) { sender.sync.onResealRun(bob, lossSessionTag = 2L) }
            pump()
            assertTrue("final once the table is derived", first.await())
            assertTrue("a second inside the floor refunds nothing", sender.sync.onResealRun(bob, lossSessionTag = null))
            assertEquals(1, logged.count { "inside its floor" in it })
            sender.sync.stop()
        }

    @Test
    fun `a set peer briefly missing from the table keeps its refund pending until it is back`() =
        runTest {
            val spool = FakeSpool()
            val logged = java.util.Collections.synchronizedList(mutableListOf<String>())
            var admitted = true
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    roots = { if (admitted) listOf(setRoots(bob, listOf(1, 2))) else emptyList() },
                    heldRootTags = { setOf(1L, 2L) },
                    log = { logged += it },
                )
            sender.sync.start(backgroundScope)
            pump()
            admitted = false
            sender.sync.onScopeTableChanged()
            pump()
            assertFalse("missing for now: pending", sender.sync.onResealRun(bob, lossSessionTag = 2L))
            admitted = true
            sender.sync.onScopeTableChanged()
            pump()
            assertTrue("back: refunded", sender.sync.onResealRun(bob, lossSessionTag = 2L))
            assertTrue("and the floor holds the next", sender.sync.onResealRun(bob, lossSessionTag = null))
            assertEquals(1, logged.count { "inside its floor" in it })
            sender.sync.stop()
        }

    @Test
    fun `a first derivation that throws leaves a set peer's refund pending, and the poll goes on`() =
        runTest {
            val spool = FakeSpool()
            var calls = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    roots = {
                        calls++
                        check(calls > 1) { "the first read fails" }
                        listOf(setRoots(bob, listOf(1, 2)))
                    },
                    heldRootTags = { setOf(1L, 2L) },
                )
            sender.sync.start(backgroundScope)
            val asked = async(start = CoroutineStart.UNDISPATCHED) { sender.sync.onResealRun(bob, lossSessionTag = 2L) }
            // Long before the wait's bound: the failed first round alone ends the wait.
            advanceTimeBy(1)
            runCurrent()
            assertTrue("answered once the failed first round ended", asked.isCompleted)
            assertFalse("pending, not final", asked.await())
            // The poll survived the throw: the next derivation, a minute on, holds the peer and the refund goes through.
            advanceTimeBy(60_000)
            runCurrent()
            pump()
            assertTrue(sender.sync.onResealRun(bob, lossSessionTag = 2L))
            sender.sync.stop()
        }

    @Test
    fun `a first derivation that never ends leaves the refund pending at the wait's bound`() =
        runTest {
            val spool = FakeSpool()
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    roots = { listOf(setRoots(bob, listOf(1, 2))) },
                    heldRootTags = { setOf(1L, 2L) },
                    rootsGate = CompletableDeferred(),
                )
            sender.sync.start(backgroundScope)
            val asked = async(start = CoroutineStart.UNDISPATCHED) { sender.sync.onResealRun(bob, lossSessionTag = 2L) }
            advanceTimeBy(4_999)
            runCurrent()
            assertFalse("still waiting before the bound", asked.isCompleted)
            advanceTimeBy(2)
            runCurrent()
            assertTrue("answered at the bound", asked.isCompleted)
            assertFalse("pending, not final", asked.await())
            sender.sync.stop()
        }

    /** [count] set peers of [self]'s, two sessions each: the many-scope table a first join brings to a relay. */
    private fun manyPeers(count: Int): List<ScopeRoots> =
        (0 until count).map { i ->
            val peer = "p%04d".format(i) + "z".repeat(21)
            ScopeRoots(
                peer,
                setRoot(i * 2 + 100),
                sessions = listOf(SetSessionRoot(setRoot(i * 2 + 100), i * 2L, 0), SetSessionRoot(setRoot(i * 2 + 101), i * 2L + 1, 1)),
            )
        }

    /**
     * S-6.4-4: a 400-frame drain into one scope against the reference daemon's push bucket (10 a second, 40 at once). Paced,
     * it strikes at most once and is never closed, and every frame reaches the relay; before, about every second push past
     * the burst was refused, and each refused blob was stepped over.
     */
    @Test
    fun `a paced drain of four hundred frames strikes a reference spool at most once`() =
        runTest {
            val spool = FakeSpool(recordLimits = FakeSpool.RecordLimits(clock = { testScheduler.currentTime }, pushesPerSecond = 10.0))
            val sender = member(spool, alice, bob)
            repeat(
                drain,
            ) { sender.custody.store(dmFrame(fid("d$it"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now) }
            sender.sync.start(backgroundScope)
            repeat(8) { pump(rounds = 10) }
            assertTrue("at most one strike: ${spool.pushRateRefusals}", spool.pushRateRefusals <= 1)
            assertEquals("never closed", 0, spool.abuseCloses)
            assertEquals("every frame reached the relay", drain, spool.liveIds(scopeHex(alice, bob)).size)
            sender.sync.stop()
        }

    /** The same bucket across a DM scope, a group scope and a photo's chunks: one connection, at most one strike, no close. */
    @Test
    fun `a paced drain across scopes and an attachment strikes a reference spool at most once`() =
        runTest {
            val spool = FakeSpool(recordLimits = FakeSpool.RecordLimits(clock = { testScheduler.currentTime }, pushesPerSecond = 10.0))
            val groupId = "g-00112233445566778899aabb"
            val group = GroupScopeRoots(groupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val (photo, photoBytes) = image(size = 300_000)
            val sender = member(spool, alice, bob, groups = listOf(group), blobs = FakeBlobs(photo to photoBytes))
            repeat(drain / 4) {
                sender.custody.store(dmFrame(fid("d$it"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
                sender.custody.store(
                    groupChatFrame(fid("g$it"), from = alice, groupId = groupId, members = group.roster.toList(), sentAt = now),
                    ForwardStore.ORIGIN_SELF,
                    now,
                )
            }
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(8) { pump(rounds = 10) }
            assertTrue("at most one strike: ${spool.pushRateRefusals}", spool.pushRateRefusals <= 1)
            assertEquals("never closed", 0, spool.abuseCloses)
            assertEquals(drain / 4 + 1, spool.liveIds(scopeHex(alice, bob)).size)
            assertEquals(drain / 4, spool.liveIds(hex(ScopeCrypto.groupScopeId(groupRoot, groupId, 1))).size)
            assertTrue("the photo went up", spool.aputs.any { it.startsWith(aidHex(alice, bob, photo)) })
            sender.sync.stop()
        }

    /** Across two hours and four connections, each blob goes at most four times. */
    @Test
    fun eachFrameGoesAtMostFourTimesInTwoHours() =
        runTest {
            val spool = FakeSpool().apply { keepsNothing = true }
            val sender = member(spool, alice, bob)
            val frames = (0 until 5).map { dmFrame(fid("k$it"), from = alice, to = bob, sentAt = now) }
            frames.forEach { sender.custody.store(it, ForwardStore.ORIGIN_SELF, now) }
            sender.sync.start(backgroundScope)
            twoHours(spool)
            for (frame in frames) {
                val pushes = spool.pushesOf[blobOf(dmScope(), frame)] ?: 0
                assertTrue("pushed $pushes times in two hours", pushes in 1..4)
            }
            val lists = spool.listsFor(scopeHex(alice, bob))
            assertTrue("rounds bounded: $lists lists", lists <= 2 * roundsInAnHour)
            sender.sync.stop()
        }

    /** A scope read as shed gets what it held back once. */
    @Test
    fun aShedScopeGetsItsFramesBackOnce() =
        runTest {
            val spool = FakeSpool()
            val sender = member(spool, alice, bob)
            val frames = (0 until 3).map { dmFrame(fid("s$it"), from = alice, to = bob, sentAt = now) }
            frames.forEach { sender.custody.store(it, ForwardStore.ORIGIN_SELF, now) }
            sender.sync.start(backgroundScope)
            pump()
            val scope = scopeHex(alice, bob)
            assertEquals(3, spool.liveIds(scope).size)
            spool.forget(scope)
            spool.announce(scope)
            pump()
            assertEquals("each frame went back", 3, spool.liveIds(scope).size)
            for (frame in frames) assertEquals(2, spool.pushesOf[blobOf(dmScope(), frame)])
            sender.sync.stop()
        }

    /** An answer about the blob counts; each blob goes at most four times in two hours. */
    @Test
    fun aBlobAnswerCountsWithinFourInTwoHours() =
        runTest {
            for (code in listOf(SpoolErrCode.TOMBSTONED, SpoolErrCode.BAD_ID, SpoolErrCode.TOO_LARGE, SpoolErrCode.MALFORMED)) {
                val (spool, frames) = refusingRelay(code)
                for (frame in frames) {
                    val pushes = spool.pushesOf[blobOf(dmScope(), frame)] ?: 0
                    assertTrue("$code: pushed $pushes times in two hours", pushes in 1..4)
                }
            }
        }

    /**
     * An answer about the scope or the connection parks the scope and counts, a code nobody named among them, and a
     * `ticket` or `conflict` on a push.
     */
    @Test
    fun aScopeAnswerParksAndCounts() =
        runTest {
            for (code in listOf(SpoolErrCode.INTERNAL, "unheard-of", SpoolErrCode.TICKET, SpoolErrCode.CONFLICT)) {
                val spool =
                    FakeSpool().apply {
                        keepsNothing = true
                        keptRefusal = code
                    }
                val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
                val frames = (0 until 2).map { dmFrame(fid("$code-$it"), from = alice, to = bob, sentAt = now) }
                frames.forEach { sender.custody.store(it, ForwardStore.ORIGIN_SELF, now) }
                sender.sync.start(backgroundScope)
                repeat(3) { minute() }
                assertEquals("$code: parked after the first refusal", 1, frames.sumOf { spool.pushesOf[blobOf(dmScope(), it)] ?: 0 })
                repeat(117) { minute() }
                for (frame in frames) {
                    val pushes = spool.pushesOf[blobOf(dmScope(), frame)] ?: 0
                    assertTrue("$code: pushed $pushes times in two hours", pushes <= 4)
                }
                sender.sync.stop()
            }
        }

    /** `quota` and `pow` park the scope and don't count; the blob goes once the park ends. */
    @Test
    fun aComeBackLaterAnswerParksAndDoesNotCount() =
        runTest {
            for (code in listOf(SpoolErrCode.QUOTA, SpoolErrCode.POW)) {
                val spool = FakeSpool().apply { refuseNextPushWith = code }
                // The park ends on the member's own clock, so it runs with virtual time here.
                val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
                val frame = dmFrame(fid("$code"), from = alice, to = bob, sentAt = now)
                sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
                sender.sync.start(backgroundScope)
                repeat(10) { minute() }
                assertEquals("$code: stored once the park ended", 1, spool.liveIds(scopeHex(alice, bob)).size)
                sender.sync.stop()
            }
        }

    /** A lost subscription is re-subscribed once, uncounted, and the blob goes at once. */
    @Test
    fun aLostSubscriptionIsResubscribedAndTheBlobGoes() =
        runTest {
            val spool = FakeSpool().apply { unsubscribesNextPush = true }
            val sender = member(spool, alice, bob)
            val frame = dmFrame(fid("ns"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(3) { minute() }
            assertEquals("stored after the re-sub", 1, spool.liveIds(scopeHex(alice, bob)).size)
            sender.sync.stop()
        }

    /**
     * With `not_subscribed` on every push, each blob goes at most five times in two hours, over four connections. The
     * scope's first `not_subscribed` re-subscribes, uncounted, once: the mark stays across connections while nothing is stored.
     * Each later one parks and counts, and the memo lets a blob go twice in its hour: two windows, four counted sends, plus
     * that one uncounted push.
     */
    @Test
    fun notSubscribedPushesStayWithinFiveInTwoHours() =
        runTest {
            val (spool, frames) = refusingRelay(SpoolErrCode.NOT_SUBSCRIBED)
            for (frame in frames) {
                val pushes = spool.pushesOf[blobOf(dmScope(), frame)] ?: 0
                assertTrue("pushed $pushes times in two hours", pushes in 1..5)
            }
        }

    /** A single `rate` clears on the retry. */
    @Test
    fun aSingleRateClearsOnTheRetry() =
        runTest {
            val spool = FakeSpool().apply { refuseNextPushWith = SpoolErrCode.RATE }
            val sender = member(spool, alice, bob)
            val frame = dmFrame(fid("r"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            minute()
            assertEquals("stored within the minute", 1, spool.liveIds(scopeHex(alice, bob)).size)
            assertEquals(2, spool.pushesOf[blobOf(dmScope(), frame)])
            sender.sync.stop()
        }

    /** With `rate` on every push, about ten go in the first hour, then about one an hour. */
    @Test
    fun rateBackOffReachesHourly() =
        runTest {
            val spool =
                FakeSpool().apply {
                    keepsNothing = true
                    keptRefusal = SpoolErrCode.RATE
                }
            val sender = member(spool, alice, bob)
            val frame = dmFrame(fid("rr"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(60) { minute() }
            val firstHour = spool.pushesOf[blobOf(dmScope(), frame)] ?: 0
            assertTrue("first hour: $firstHour", firstHour in 8..12)
            repeat(60) { minute() }
            val secondHour = (spool.pushesOf[blobOf(dmScope(), frame)] ?: 0) - firstHour
            assertTrue("second hour: $secondHour", secondHour in 0..2)
            sender.sync.stop()
        }

    /**
     * For an attachment whose last chunk always draws `rate`: backed off, not counted. The back-off ([RateBackoff])
     * starts at 5 s and doubles with each `rate`; the first run's in-run retry (after its 5 s wait) takes the second
     * step, and every later run waits its step out first, so runs start at about 0, 15, 40, 85, 170, 335, 660, 1305 and
     * 2590 s, the next past the hour: at most 9 runs and 10 puts of the last chunk in the hour. Without the back-off it
     * goes on every retry.
     */
    @Test
    fun anAttachmentWhoseLastChunkIsRatedIsBackedOff() =
        runTest {
            val (photo, photoBytes) = image()
            val chunks = ScopeAttachments.chunkCount(photoBytes.size)
            val spool =
                FakeSpool().apply {
                    keepsNothing = true
                    refuseChunk = chunks - 1
                    refuseChunkWith = SpoolErrCode.RATE
                }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes))
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(60) { minute() }
            val aid = aidHex(alice, bob, photo)
            val runs = spool.aputs.count { it == "$aid:0" }
            // The back-off allows two whole runs in the hour here; a run counted as sent allows one.
            assertTrue("whole runs in the hour: $runs", runs in 2..12)
            val last = spool.aputs.count { it == "$aid:${chunks - 1}" }
            assertTrue("the rated last chunk went $last times in the hour", last in 1..lastChunkPutsAnHour)
            sender.sync.stop()
        }

    /** A `not_subscribed` in the middle of an upload doesn't count it: the attachment is whole within minutes. */
    @Test
    fun anUploadCutByALostSubscriptionFinishesAfterTheResub() =
        runTest {
            val (photo, photoBytes) = image()
            val chunks = ScopeAttachments.chunkCount(photoBytes.size)
            val spool =
                FakeSpool().apply {
                    refuseChunk = 1
                    refuseChunkWith = SpoolErrCode.NOT_SUBSCRIBED
                    refuseChunkOnce = true
                }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes), clock = { now + testScheduler.currentTime })
            sender.custody.store(
                dmFrame(fid("ns"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            val aid = aidHex(alice, bob, photo)
            repeat(5) { minute() }
            assertTrue("the second chunk was refused once", spool.refuseChunk == null)
            assertEquals("whole within minutes", chunks, spool.chunkCount(scopeHex(alice, bob), aid))
            sender.sync.stop()
        }

    /** Each chunk answered `ok` goes at most twice an hour, whatever the `ahave` says. */
    @Test
    fun eachChunkGoesAtMostTwiceAnHour() =
        runTest {
            val (photo, photoBytes) = image()
            val chunks = ScopeAttachments.chunkCount(photoBytes.size)
            val spool =
                FakeSpool().apply {
                    keepsNothing = true
                    refuseChunk = chunks - 1
                    refuseChunkWith = SpoolErrCode.RATE
                }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes))
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(60) { minute() }
            val aid = aidHex(alice, bob, photo)
            for (index in 0 until chunks - 1) {
                val puts = spool.aputs.count { it == "$aid:$index" }
                assertTrue("chunk $index went $puts times in the hour", puts in 1..2)
            }
            // The rated last chunk is never stored, so it is bound by the back-off, not this memo.
            val last = spool.aputs.count { it == "$aid:${chunks - 1}" }
            assertTrue("the rated last chunk went $last times in the hour", last in 1..lastChunkPutsAnHour)
            sender.sync.stop()
        }

    /**
     * Revision 166: an attachment's copy into the pair scope spends no place, so its bound there is the memos'. Against a relay
     * that answers `ok` and then lists nothing, each chunk goes at most twice an hour, and none once `sentAt + ttl` has passed.
     * Custody here keeps the frame past the scope's TTL so that stop is what ends the puts. In production custody drops the
     * frame that names the attachment at `sentAt` + 24 h, which ends the puts first; the scope's 48 h is a second stop.
     */
    @Test
    fun aPairScopeAttachmentAtARelayThatKeepsNothingIsPutTwiceAnHourAtMostAndNotPastItsTtl() =
        runTest {
            val (photo, photoBytes) = image()
            val chunks = ScopeAttachments.chunkCount(photoBytes.size)
            val spool = FakeSpool().apply { keepsNothing = true }
            val pairSecret = ByteArray(32) { (it + 110).toByte() }
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    roots = { emptyList() },
                    pairs = { listOf(PairScopeRoots(bob, pairSecret)) },
                    blobs = FakeBlobs(photo to photoBytes),
                    clock = { now + testScheduler.currentTime },
                    // Custody holds the frame past the scope's TTL, so the scope's own gate is what stops the chunks.
                    custody = FakeCustody(ttlMs = 3 * ScopeRegistry.DEFAULT_BOUNDS.ttlMs),
                )
            sender.custody.store(
                dmFrame(fid("pp"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            val pairId = ScopeCrypto.pairScopeId(pairSecret, alice, bob)
            val aid =
                hex(ScopeCrypto.attachmentId(ScopeCrypto.pairSealKeys(pairSecret, alice, bob), pairId, ScopeAttachments.hashBytes(photo)!!))

            fun puts(index: Int) = spool.aputs.count { it == "$aid:$index" }
            sender.sync.start(backgroundScope)
            val hour = 60 * 60_000L
            val ttlHours = ScopeRegistry.DEFAULT_BOUNDS.ttlMs / hour
            var before = List(chunks) { 0 }
            val byHour = ArrayList<List<Int>>()
            for (h in 1..ttlHours) {
                advanceTimeBy(hour)
                runCurrent()
                val after = (0 until chunks).map(::puts)
                for (index in 0 until chunks) {
                    val inHour = after[index] - before[index]
                    assertTrue("chunk $index went $inHour times in hour $h", inHour <= 2)
                }
                byHour += after
                before = after
            }
            // It still went in the last hours before the TTL, so the gate below has something to stop.
            assertTrue(
                "puts in the last two hours before the TTL; totals by hour ${byHour.map { it.sum() }}",
                byHour[ttlHours.toInt() - 1].sum() > byHour[ttlHours.toInt() - 3].sum(),
            )
            val atTtl = (0 until chunks).map(::puts)
            repeat(2) {
                advanceTimeBy(hour)
                runCurrent()
            }
            assertEquals("nothing past sentAt + ttl", atTtl, (0 until chunks).map(::puts))
            sender.sync.stop()
        }

    /** For an attachment chunk refused `conflict`: counted, at most twice an hour across three connections. */
    @Test
    fun anAttachmentChunkInConflictCounts() =
        runTest {
            val (photo, photoBytes) = image()
            val spool =
                FakeSpool().apply {
                    refuseChunk = 1
                    refuseChunkWith = SpoolErrCode.CONFLICT
                }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes))
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(3) {
                repeat(15) { minute() }
                spool.dropSockets()
            }
            val puts = spool.aputs.count { it == "${aidHex(alice, bob, photo)}:1" }
            assertTrue("the chunk in conflict went $puts times in the hour", puts in 1..2)
            sender.sync.stop()
        }

    /** For an attachment one of whose chunks is refused. */
    @Test
    fun anAttachmentWithARefusedChunkGoesAtMostTwiceAnHour() =
        runTest {
            val (photo, photoBytes) = image()
            val spool = FakeSpool().apply { refuseChunk = 1 }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes))
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(25) { minute() }
            spool.dropSockets()
            repeat(25) { minute() }
            val aid = aidHex(alice, bob, photo)
            val puts = spool.aputs.count { it == "$aid:1" }
            assertTrue("the refused chunk went $puts times in the hour", puts in 1..2)
            sender.sync.stop()
        }

    /** An upload cut by a dropped socket goes again as soon as the next connection reads the scope. */
    @Test
    fun anUploadCutByADroppedSocketGoesAgainOnTheNextConnection() =
        runTest {
            val (photo, photoBytes) = image()
            val spool = FakeSpool().apply { dropSocketsAfterAputs = 1 }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes))
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(5) { minute() }
            val aid = aidHex(alice, bob, photo)
            assertEquals("whole within minutes", ScopeAttachments.chunkCount(photoBytes.size), spool.chunkCount(scopeHex(alice, bob), aid))
            sender.sync.stop()
        }

    /** An upload a stamp was demanded for goes again, with the stamp, on the next round. */
    @Test
    fun anUploadAStampWasDemandedForGoesAgainTheNextRound() =
        runTest {
            val (photo, photoBytes) = image()
            val spool = FakeSpool().apply { refuseNextAputWith = SpoolErrCode.POW }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes))
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(5) { minute() }
            val aid = aidHex(alice, bob, photo)
            assertEquals("whole within minutes", ScopeAttachments.chunkCount(photoBytes.size), spool.chunkCount(scopeHex(alice, bob), aid))
            sender.sync.stop()
        }

    @Test
    fun eachAnswerIsReadByItsKind() {
        fun failed(code: String) = SpoolReply.Failed(code, null)
        assertEquals(PushAnswer.STORED, answerOf(SpoolReply.Ok(emptyList())))
        assertEquals(PushAnswer.CLOSED, answerOf(SpoolReply.Closed))
        assertEquals(PushAnswer.RATE, answerOf(failed(SpoolErrCode.RATE)))
        for (code in listOf(SpoolErrCode.QUOTA, SpoolErrCode.POW)) assertEquals(code, PushAnswer.COME_BACK, answerOf(failed(code)))
        for (code in listOf(SpoolErrCode.TOMBSTONED, SpoolErrCode.TOO_LARGE, SpoolErrCode.BAD_ID, SpoolErrCode.MALFORMED)) {
            assertEquals(code, PushAnswer.BLOB, answerOf(failed(code)))
        }
        assertEquals(PushAnswer.RESUB, answerOf(failed(SpoolErrCode.NOT_SUBSCRIBED)))
        for (code in listOf(SpoolErrCode.INTERNAL, SpoolErrCode.TICKET, SpoolErrCode.CONFLICT, "unheard-of")) {
            assertEquals("$code on a push", PushAnswer.PARK, answerOf(failed(code)))
        }
        assertEquals("a ticket on an aput", PushAnswer.COME_BACK, answerOf(failed(SpoolErrCode.TICKET), aput = true))
        assertEquals("a conflict on an aput", PushAnswer.BLOB, answerOf(failed(SpoolErrCode.CONFLICT), aput = true))
        assertTrue(listOf(PushAnswer.STORED, PushAnswer.BLOB, PushAnswer.PARK, PushAnswer.CLOSED).all { it.counted })
        assertFalse(listOf(PushAnswer.RATE, PushAnswer.COME_BACK, PushAnswer.RESUB).any { it.counted })
    }

    /**
     * The memo and the copy count across a restart: a frame whose pushes on the relay are spent, and that the relay
     * lists, folds there (no endless LIST), and two sheds each get it back, since the restart evicted nothing.
     */
    @Test
    fun aFrameAtItsPushCapFoldsAfterARestartAndComesBackAfterEachShed() =
        runTest {
            // Bounded: a client that lists without end meets silence, and the assertion below names it.
            val spool = FakeSpool().apply { answersListsUpTo = 10 * roundsInTenMinutes }
            val frame = dmFrame(fid("cap"), from = alice, to = bob, sentAt = now)
            val scope = scopeHex(alice, bob)
            val first = member(spool, alice, bob)
            first.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            first.sync.start(backgroundScope)
            pump()
            first.sync.stop()
            assertEquals(1, spool.liveIds(scope).size)

            // The persisted count says the frame's pushes on this relay are spent, its blob among those taken.
            val ledger = MemoryCopyLedger()
            val seed = SpoolCopies(ledger)
            seed.load(now)
            val key = SpoolCopies.key(frame.envelope, bob)
            val relayKey = SpoolAccountedLedger.spoolKey(url)
            val until = now + 100 * UploadMemo.WINDOW_MS
            seed.onPushed(relayKey, key, bob, scope, blobOf(dmScope(), frame), until)
            repeat(SpoolCopies.MAX_PUSHES - 1) { seed.onPushed(relayKey, key, bob, scope, "spent$it", until) }
            seed.flush()

            val next = member(spool, alice, bob, copyLedger = ledger)
            next.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            next.sync.start(backgroundScope)
            val listsBefore = spool.listsFor(scope)
            repeat(10) { minute() }
            val lists = spool.listsFor(scope) - listsBefore
            assertTrue("listed and folded, not listed on: $lists", lists <= roundsInTenMinutes)

            repeat(2) { shed ->
                spool.forget(scope)
                spool.announce(scope)
                repeat(2) { minute() }
                assertEquals("back after shed ${shed + 1}", 1, spool.liveIds(scope).size)
            }
            next.sync.stop()
        }

    /** An id the memo evicted, whose pushes on the relay are spent and which the relay lacks, folds as aside. */
    @Test
    fun anEvictedIdAtItsPushCapFoldsAsideAndTheScopeStopsListing() =
        runTest {
            val spool = FakeSpool().apply { answersListsUpTo = 200 }
            val dm = scopeHex(alice, bob)
            spool.dropPushes("alice") { it == dm }
            val frame = dmFrame(fid("x"), from = alice, to = bob, sentAt = now)
            val ledger = MemoryCopyLedger()
            val seed = SpoolCopies(ledger)
            seed.load(now)
            val key = SpoolCopies.key(frame.envelope, bob)
            val relayKey = SpoolAccountedLedger.spoolKey(url)
            val until = now + 100 * UploadMemo.WINDOW_MS
            seed.onPushed(relayKey, key, bob, dm, blobOf(dmScope(), frame), until)
            repeat(SpoolCopies.MAX_PUSHES - 1) { seed.onPushed(relayKey, key, bob, dm, "spent$it", until) }
            seed.flush()
            val groupId = "g-00112233445566778899aabb"
            val group = GroupScopeRoots(groupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    dialer = spool.dialerFor("alice"),
                    copyLedger = ledger,
                    uploadMemoCap = 1,
                    groups = listOf(group),
                )
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            pump()
            // A frame into the group's scope takes the memo's one place: the DM frame's entry is evicted.
            sender.custody.store(
                groupChatFrame(fid("g"), from = alice, groupId = groupId, members = group.roster.toList(), sentAt = now),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.onCustodyChanged()
            pump()
            // The spool's own digest, which lacks the dropped frame: what the scope must agree with.
            spool.announce(dm)
            pump()
            val before = spool.listsFor(dm)
            repeat(5) { minute() }
            val lists = spool.listsFor(dm) - before
            assertTrue("the scope listed $lists times in five minutes", lists <= 2)
            val scope =
                sender.sync
                    .status()
                    .single()
                    .scopes
                    .single { it.scopeHex == dm }
            assertTrue("held aside, the scope converges", scope.converged)
            sender.sync.stop()
        }

    /** A ticket accepted after a round locked the upload doesn't free what was already sent. */
    @Test
    fun aLateTicketDoesNotSendAnAttachmentAgain() =
        runTest {
            val spool =
                FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES).apply {
                    holdEnts = true
                    keepsNothing = true
                }
            val (photo, photoBytes) = image()
            val tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES))
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes), urls = listOf(filesUrl), tickets = tickets)
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(4) {
                repeat(2) { minute() }
                spool.releaseEnts()
                repeat(10) { minute() }
                spool.dropSockets()
            }
            val runs = spool.aputs.count { it == "${aidHex(alice, bob, photo)}:0" }
            assertTrue("whole runs in the hour: $runs", runs in 1..2)
            sender.sync.stop()
        }

    /**
     * With `pow` on every push, the scope parks at the second, at most four pushes a blob in two hours. In each window
     * of the memo a blob goes at most twice: the push a first demand answers (counted, and freed once) and the stamped one
     * after it (a repeat: counted, and parked). Two windows in two hours: four.
     */
    @Test
    fun stampDemandsStayWithinFourPushesInTwoHours() =
        runTest {
            for (bits in listOf(0, 4)) {
                val spool =
                    FakeSpool(powBits = bits).apply {
                        keepsNothing = true
                        keptRefusal = SpoolErrCode.POW
                    }
                val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
                val frames = (0 until 3).map { dmFrame(fid("pow$bits-$it"), from = alice, to = bob, sentAt = now) }
                frames.forEach { sender.custody.store(it, ForwardStore.ORIGIN_SELF, now) }
                sender.sync.start(backgroundScope)
                repeat(3) { minute() }
                val early = frames.sumOf { spool.pushesOf[blobOf(dmScope(), it)] ?: 0 }
                assertTrue("bits $bits: parked after the second demand: $early", early <= 2)
                // Two hours, their last instant left out: a demand's hour starts again on the hour, at 0, 1 h and 2 h.
                repeat(116) { minute() }
                for (frame in frames) {
                    val pushes = spool.pushesOf[blobOf(dmScope(), frame)] ?: 0
                    assertTrue("bits $bits: pushed $pushes times in two hours", pushes <= 4)
                }
                sender.sync.stop()
            }
        }

    /** For an attachment: with `pow` on every `aput`, at most five runs in two hours. */
    @Test
    fun attachmentStampDemandsStayWithinFiveRunsInTwoHours() =
        runTest {
            val (photo, photoBytes) = image()
            val spool =
                FakeSpool().apply {
                    keepsNothing = true
                    refuseChunk = 0
                    refuseChunkWith = SpoolErrCode.POW
                }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes), clock = { now + testScheduler.currentTime })
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(120) { minute() }
            val runs = spool.aputs.count { it == "${aidHex(alice, bob, photo)}:0" }
            assertTrue("runs in two hours: $runs", runs in 1..5)
            sender.sync.stop()
        }

    /**
     * With a connection every 31 s and `pow` on every unstamped request, at most one push and one `aput` without a
     * stamp go per scope an hour.
     */
    @Test
    fun unstampedRequestsStayWithinOnePerScopePerHour() =
        runTest {
            val (photo, photoBytes) = image()
            val spool =
                FakeSpool(powBits = 4).apply {
                    demandsStamps = true
                    keepsNothing = true
                }
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes), clock = { now + testScheduler.currentTime })
            sender.custody.store(
                dmFrame(fid("cy-photo"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            (0 until 3).forEach {
                sender.custody.store(
                    dmFrame(fid("cy$it"), from = alice, to = bob, sentAt = now),
                    ForwardStore.ORIGIN_SELF,
                    now,
                )
            }
            sender.sync.start(backgroundScope)
            val dm = scopeHex(alice, bob)
            repeat(2) { hour ->
                val pushesBefore = spool.unstampedPushes[dm] ?: 0
                val aputsBefore = spool.unstampedAputs[dm] ?: 0
                repeat(116) {
                    advanceTimeBy(31_000)
                    runCurrent()
                    spool.dropSockets()
                }
                val pushes = (spool.unstampedPushes[dm] ?: 0) - pushesBefore
                val aputs = (spool.unstampedAputs[dm] ?: 0) - aputsBefore
                assertTrue("hour $hour: $pushes pushes without a stamp", pushes <= 1)
                assertTrue("hour $hour: $aputs aputs without a stamp", aputs <= 1)
            }
            assertTrue("stamped pushes went", (spool.pushAttempts[dm] ?: 0) > (spool.unstampedPushes[dm] ?: 0))
            assertTrue("chunks went", spool.aputs.isNotEmpty())
            sender.sync.stop()
        }

    /** With a stamp asked for and none to be found, no push or `aput` goes without one, and the scope parks. */
    @Test
    fun aStampThatCannotBeMinedHoldsThePushBackAndParks() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 4).apply {
                    demandsStamps = true
                    hold(dm)
                }
            val (photo, photoBytes) = image()
            val lines = mutableListOf<String>()
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(photo to photoBytes),
                    clock = { now + testScheduler.currentTime },
                    miner = { _, _, _, _ -> Mined.Exhausted },
                    log = { lines += it },
                )
            sender.custody.store(
                dmFrame(fid("nm"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            // Inside the demand's hour: past it, one more push may go without a stamp. A reconnect just after a push was held
            // back: the scope's SUB goes at once.
            repeat(30) { minute() }
            val heldSoFar = lines.count { "its request held back" in it }
            var waited = 0
            while (lines.count { "its request held back" in it } == heldSoFar && waited < 600) {
                advanceTimeBy(1_000)
                runCurrent()
                waited++
            }
            assertTrue("a push held back within 10 min", waited < 600)
            val subs = spool.subAttempts[dm] ?: 0
            spool.dropSockets()
            pump()
            assertTrue("the scope's SUB went while its pushes were held", (spool.subAttempts[dm] ?: 0) > subs)
            repeat(15) { minute() }
            assertTrue("at most the push a demand answered went", (spool.pushAttempts[dm] ?: 0) <= 1)
            assertEquals("no chunk went without a stamp", 0, spool.unstampedAputs[dm] ?: 0)
            val held = lines.count { "its request held back" in it }
            assertTrue("held back $held times in the hour, across park ends", held in 3..15)
            assertEquals("the demand stands: one push without a stamp", 1, spool.unstampedPushes[dm] ?: 0)
            sender.sync.stop()
        }

    /** A reconnect inside the hour of a demand sends the held stamp, with no demand first. */
    @Test
    fun aReconnectInsideTheHourSendsTheHeldStamp() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 4).apply {
                    demandsStamps = true
                    // Not empty, so no digest reads as shed: the stamp goes only on a demand.
                    plantGarbage(dm, byteArrayOf(1, 2, 3))
                }
            val lines = mutableListOf<String>()
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime }, log = { lines += it })
            sender.custody.store(dmFrame(fid("hs0"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(3) { minute() }
            assertEquals("stored after the demand", 2, spool.liveIds(dm).size)
            spool.dropSockets()
            repeat(2) { minute() }
            sender.custody.store(dmFrame(fid("hs1"), from = alice, to = bob, sentAt = now + 1), ForwardStore.ORIGIN_SELF, now)
            repeat(3) { minute() }
            assertEquals("stored on the new connection", 3, spool.liveIds(dm).size)
            assertEquals("one push without a stamp", 1, spool.unstampedPushes[dm] ?: 0)
            assertEquals("one stamp mined", 1, lines.count { "mined a" in it })
            sender.sync.stop()
        }

    /** With `err ticket` on each connection's first `aput` and a connection every 31 s, an attachment goes once an hour. */
    @Test
    fun aTicketRefusalLocksUploadsForTheHour() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES).apply { ticketFirstAputWith = SpoolUploads.MISSING }
            val (photo, photoBytes) = image()
            val tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES))
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(photo to photoBytes),
                    urls = listOf(filesUrl),
                    tickets = tickets,
                    clock = { now + testScheduler.currentTime },
                )
            sender.custody.store(
                dmFrame(fid("tk"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(116) {
                advanceTimeBy(31_000)
                runCurrent()
                spool.dropSockets()
            }
            val runs = spool.aputs.count { it == "${aidHex(alice, bob, photo)}:0" }
            assertEquals("first chunk put once in the hour: the lock holds across connections", 1, runs)
            sender.sync.stop()
        }

    /** A files ticket of other bytes accepted lifts the upload lock; one every ten minutes, and the bound holds. */
    @Test
    fun aNewTicketLiftsTheUploadLockWithinTheSameBound() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES).apply { ticketFirstAputWith = SpoolUploads.EXPIRED }
            val (photo, photoBytes) = image()
            val tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES))
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(photo to photoBytes),
                    urls = listOf(filesUrl),
                    tickets = tickets,
                    clock = { now + testScheduler.currentTime },
                )
            sender.custody.store(
                dmFrame(fid("tn"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(116) {
                val renewed = SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES, sigByte = (2 + it / 20).toByte())
                if (it % 20 == 19) tickets.import(filesUrl, renewed.text)
                advanceTimeBy(31_000)
                runCurrent()
                spool.dropSockets()
            }
            val runs = spool.aputs.count { it == "${aidHex(alice, bob, photo)}:0" }
            assertTrue("first chunk put $runs times in the hour", runs in 1..2)
            sender.sync.stop()
        }

    /** An `aput` with a stamp asked for and none to be found sends nothing without one, and the scope parks. */
    @Test
    fun anAputWithNoStampIsHeldBack() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 4).apply {
                    aputsDemandStamps = true
                    plantGarbage(dm, byteArrayOf(1, 2, 3))
                }
            val (photo, photoBytes) = image()
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(photo to photoBytes),
                    clock = { now + testScheduler.currentTime },
                    miner = { _, _, _, _ -> Mined.Exhausted },
                )
            sender.custody.store(
                dmFrame(fid("ah"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(59) { minute() }
            assertEquals("only the `aput` the demand answered went without a stamp", 1, spool.unstampedAputs[dm] ?: 0)
            sender.sync.stop()
        }

    /** After an empty digest for a scope the relay digested before, a push carries the stamp already held, mining none. */
    @Test
    fun aShedScopesPushCarriesTheHeldStamp() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 4).apply {
                    demandsStamps = true
                    hold(dm)
                }
            var mines = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { id, day, bits, alive ->
                        mines++
                        mineStamp(id, day, bits, alive)
                    },
                )
            sender.custody.store(dmFrame(fid("hd0"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(2) { minute() }
            assertEquals("one stamp, for the demand", 1, mines)
            // Past the demand's hour, a digest ends its mark; the stamp is still the day's.
            repeat(61) { minute() }
            spool.dropSockets()
            pump()
            spool.shed(dm)
            pump()
            sender.custody.store(dmFrame(fid("hd1"), from = alice, to = bob, sentAt = now + 1), ForwardStore.ORIGIN_SELF, now)
            sender.sync.onCustodyChanged()
            pump()
            assertEquals("both back at the relay", 2, spool.liveIds(dm).size)
            assertEquals("the held stamp went: no push without one since the demand", 1, spool.unstampedPushes[dm] ?: 0)
            assertEquals("and none was mined", 1, mines)
            sender.sync.stop()
        }

    /**
     * After an empty digest for a scope the relay digested before, with no stamp held, a push goes without one and
     * nothing is mined; the relay's `pow` on it is a first demand: mined, sent again stamped, no park.
     */
    @Test
    fun aShedScopesPushWithNoStampHeldGoesBareThenStamped() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4).apply { hold(dm) }
            var mines = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { id, day, bits, alive ->
                        mines++
                        mineStamp(id, day, bits, alive)
                    },
                )
            sender.sync.start(backgroundScope)
            pump()
            spool.dropSockets()
            pump()
            assertEquals("nothing mined on the shed", 0, mines)
            spool.demandsStamps = true
            sender.custody.store(dmFrame(fid("hb"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.onCustodyChanged()
            // Two minutes: well inside the shortest park.
            repeat(2) { minute() }
            assertEquals("one push without a stamp", 1, spool.unstampedPushes[dm] ?: 0)
            assertEquals("then mined once", 1, mines)
            assertEquals("and stored inside two minutes, unparked", 1, spool.liveIds(dm).size)
            sender.sync.stop()
        }

    /** A count-0 digest from an expiry mines nothing and holds no push back. */
    @Test
    fun anExpiryThatEmptiesAScopeMinesNothing() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4).apply { hold(dm) }
            var mines = 0
            val lines = mutableListOf<String>()
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { _, _, _, _ ->
                        mines++
                        Mined.Exhausted
                    },
                    log = { lines += it },
                )
            val frame = dmFrame(fid("ex0"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(2) { minute() }
            spool.expire(dm, blobOf(dmScope(), frame))
            pump()
            sender.custody.store(dmFrame(fid("ex1"), from = alice, to = bob, sentAt = now + 1), ForwardStore.ORIGIN_SELF, now)
            sender.sync.onCustodyChanged()
            repeat(2) { minute() }
            assertEquals("nothing mined", 0, mines)
            assertTrue("the new frame went", spool.liveIds(dm).isNotEmpty())
            assertEquals("nothing held back", 0, lines.count { "its request held back" in it })
            sender.sync.stop()
        }

    /** A scope whose first digest is empty is not marked: its push goes without a stamp, and nothing is mined. */
    @Test
    fun aFirstEmptyDigestMarksNothing() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4).apply { hold(dm) }
            var mines = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { _, _, _, _ ->
                        mines++
                        Mined.Found(0L)
                    },
                )
            sender.custody.store(dmFrame(fid("fe"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(2) { minute() }
            assertEquals("stored", 1, spool.liveIds(dm).size)
            assertEquals("nothing mined", 0, mines)
            sender.sync.stop()
        }

    /**
     * A shed that lands while a push without a stamp is on its way leaves that push's `pow` a first demand: no park,
     * and the push goes again stamped inside two minutes.
     */
    @Test
    fun aDemandOnAPushSentBeforeTheMarkIsAFirst() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 4).apply {
                    demandsStamps = true
                    hold(dm)
                }
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            sender.sync.start(backgroundScope)
            pump()
            var shedOnce = true
            spool.pushSeen = {
                if (shedOnce) {
                    shedOnce = false
                    spool.shed(dm)
                }
            }
            val frame = dmFrame(fid("if"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.onCustodyChanged()
            // Two minutes: well inside the shortest park.
            repeat(2) { minute() }
            assertEquals("one push went without a stamp", 1, spool.unstampedPushes[dm] ?: 0)
            assertEquals("not parked: stored stamped inside two minutes", 1, spool.liveIds(dm).size)
            sender.sync.stop()
        }

    /** A SUB sent before a push's stamp demand is judged a first demand when its `pow` lands: no park, it goes again. */
    @Test
    fun aSubSentBeforeAPushsDemandIsAFirst() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4).apply { subPow.hold(dm) }
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime }, miner = { _, _, _, _ -> Mined.Exhausted })
            sender.sync.start(backgroundScope)
            pump()
            val tick = dmFrame(fid("sb"), from = alice, to = bob, sentAt = now)
            assertFalse(sender.sync.pushDirect(bob, tick.envelope, tickWire(tick)))
            spool.subPow.release()
            pump()
            assertEquals("a second SUB went, unparked", 2, spool.subStamped.stampedFor(dm).size)
            sender.sync.stop()
        }

    /**
     * Past a demand's hour, a re-SUB after a bare SUB's `pow` carries the stamp already held, and nothing is mined.
     * This doesn't guard the drop of a held stamp on a bare SUB's `pow`: no SUB reaches that with a stamp held.
     */
    @Test
    fun aStampedReSubAfterTheHourReusesTheHeldStamp() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 4).apply {
                    demandsStamps = true
                    hold(dm)
                }
            var mines = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { id, day, bits, alive ->
                        mines++
                        mineStamp(id, day, bits, alive)
                    },
                )
            sender.custody.store(dmFrame(fid("bs0"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(2) { minute() }
            assertEquals("one stamp, for the push's demand", 1, mines)
            // Past the demand's hour; then the relay loses the scope, and the reconnect's bare SUB draws `pow`.
            repeat(61) { minute() }
            spool.dropSockets()
            pump()
            spool.forget(dm)
            spool.dropSockets()
            repeat(2) { minute() }
            assertTrue("the SUB went bare, then stamped", spool.subStamped.stampedFor(dm).takeLast(2) == listOf(false, true))
            assertEquals("with the stamp held: none mined", 1, mines)
            sender.sync.stop()
        }

    /** A push whose stamp the relay refuses for its day goes again after the park, not an hour later. */
    @Test
    fun aRefusedStampsFrameGoesAgainAfterThePark() =
        runTest {
            val spool = FakeSpool(powBits = 4)
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            sender.sync.start(backgroundScope)
            // The scope's creation takes a stamp, held for the day; the reconnect's empty digest reads as a shed.
            pump()
            spool.dropSockets()
            pump()
            spool.stampDay = -1L
            val frame = dmFrame(fid("sd"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.onCustodyChanged()
            repeat(8) { minute() }
            assertEquals("refused for its day, then again after the park", 2, spool.pushesOf[blobOf(dmScope(), frame)] ?: 0)
            sender.sync.stop()
        }

    /** An `aput` whose stamp the relay refuses for its day counts: at most two puts of it in the hour. */
    @Test
    fun aRefusedStampsAputCounts() =
        runTest {
            val (photo, photoBytes) = image()
            val spool = FakeSpool(powBits = 4)
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes), clock = { now + testScheduler.currentTime })
            sender.sync.start(backgroundScope)
            pump()
            spool.dropSockets()
            pump()
            spool.aputStampDay = -1L
            sender.custody.store(
                dmFrame(fid("sa"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.onCustodyChanged()
            repeat(10) { minute() }
            val aid = aidHex(alice, bob, photo)
            assertEquals("refused for its day, then once more", 2, spool.aputs.count { it == "$aid:0" })
            // A shed frees what went once; what went twice stays held for the hour.
            spool.shed(scopeHex(alice, bob))
            repeat(30) { minute() }
            assertEquals("still twice in the hour", 2, spool.aputs.count { it == "$aid:0" })
            sender.sync.stop()
        }

    /** After an `err ticket`, a files ticket of other bytes accepted on the same connection lets the chunk go again at once. */
    @Test
    fun aRenewedTicketLetsALockedAttachmentGoAgain() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES).apply { ticketFirstAputWith = SpoolUploads.EXPIRED }
            val (photo, photoBytes) = image()
            val tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES))
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(photo to photoBytes),
                    urls = listOf(filesUrl),
                    tickets = tickets,
                    clock = { now + testScheduler.currentTime },
                )
            sender.custody.store(
                dmFrame(fid("rt"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(2) { minute() }
            val aid = aidHex(alice, bob, photo)
            assertEquals("refused once", 1, spool.aputs.count { it == "$aid:0" })
            tickets.import(filesUrl, SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES, sigByte = 2).text)
            pump()
            assertEquals("put again on the same connection", 2, spool.aputs.count { it == "$aid:0" })
            sender.sync.stop()
        }

    /**
     * The lock an `aput` draws names the ticket accepted when it went, not one presented and still unanswered: that
     * ticket's acceptance lifts it.
     */
    @Test
    fun aTicketAcceptedAfterARefusedAputLiftsTheLock() =
        runTest {
            val spool = FakeSpool(ent = true, entGates = SpoolTicket.FL_FILES).apply { ticketFirstAputWith = SpoolUploads.EXPIRED }
            val (photo, photoBytes) = image()
            val tickets = filesTickets(SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES))
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    blobs = FakeBlobs(photo to photoBytes),
                    urls = listOf(filesUrl),
                    tickets = tickets,
                    clock = { now + testScheduler.currentTime },
                )
            sender.sync.start(backgroundScope)
            pump()
            // A renewed ticket goes out, its answer held, and an `aput` under the first one is refused meanwhile.
            spool.holdEnts = true
            tickets.import(filesUrl, SpoolTicketsTest.ticket(fl = SpoolTicket.FL_FILES, sigByte = 2).text)
            pump()
            sender.custody.store(
                dmFrame(fid("ta"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.onCustodyChanged()
            pump()
            val aid = aidHex(alice, bob, photo)
            assertEquals("refused once", 1, spool.aputs.count { it == "$aid:0" })
            spool.releaseEnts()
            pump()
            assertEquals("the renewed ticket's acceptance lifted the lock", 2, spool.aputs.count { it == "$aid:0" })
            sender.sync.stop()
        }

    /**
     * A frame stored, then shed after the relay's UTC day rolled past the stamp held, lands again within the memo's
     * window and two ticks. Its push after the shed (on the next tick) is its second send in the window, and the relay
     * refuses its stamp; a refused stamp's retry frees only a first send, so its next push waits out
     * [UploadMemo.WINDOW_MS] from that send, then goes on the next tick.
     */
    @Test
    fun aShedAfterTheRelaysDayRolledConvergesWithinTheHour() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4)
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            val frame = dmFrame(fid("sm"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(10) { minute() }
            assertEquals("stored, under the stamp the scope's creation took", 1, spool.liveIds(dm).size)
            spool.stampDay = -1L
            val before = spool.pushesOf[blobOf(dmScope(), frame)] ?: 0
            spool.shed(dm)
            val shedAt = testScheduler.currentTime
            // The push after the shed carries the held stamp and is refused; then our day catches up with the relay's.
            repeat(2) { minute() }
            assertTrue("pushed again after the shed", (spool.pushesOf[blobOf(dmScope(), frame)] ?: 0) > before)
            spool.stampDay = null
            var landedAt: Long? = null
            repeat(90) {
                if (landedAt == null) {
                    minute()
                    if (spool.liveIds(dm).isNotEmpty()) landedAt = testScheduler.currentTime
                }
            }
            val after = landedAt?.let { it - shedAt }
            assertTrue("back after $after ms", after != null && after <= UploadMemo.WINDOW_MS + 2 * ScopeSync.TICK_INTERVAL_MS)
            sender.sync.stop()
        }

    /**
     * A frame stored in a scope another member created on the relay, so that we never held a stamp for it,
     * then shed and asked a stamp, lands again within the memo's window and two ticks. Its push after the shed
     * (on the next tick) goes without a stamp and is its second send in the window; the relay's `pow` on it is
     * a first demand, whose retry frees only a first send, so its stamped push waits out
     * [UploadMemo.WINDOW_MS] from that send, then goes on the next tick.
     */
    @Test
    fun aShedOfAScopeWeNeverStampedConvergesWithinTheHour() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4).apply { hold(dm) }
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            val frame = dmFrame(fid("sn"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(10) { minute() }
            assertEquals("stored with no stamp", 1, spool.liveIds(dm).size)
            spool.shed(dm)
            val shedAt = testScheduler.currentTime
            var landedAt: Long? = null
            repeat(90) {
                if (landedAt == null) {
                    minute()
                    if (spool.liveIds(dm).isNotEmpty()) landedAt = testScheduler.currentTime
                }
            }
            val after = landedAt?.let { it - shedAt }
            assertTrue("back after $after ms", after != null && after <= UploadMemo.WINDOW_MS + 2 * ScopeSync.TICK_INTERVAL_MS)
            sender.sync.stop()
        }

    /**
     * After a restart the memo of what a relay was sent is empty, so a frame's push after a shed is its first send: the
     * relay's `pow` on it is a first demand, and the stamped push lands within minutes.
     */
    @Test
    fun aShedAfterARestartConvergesWithinMinutes() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4).apply { hold(dm) }
            val before = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            val frame = dmFrame(fid("sr"), from = alice, to = bob, sentAt = now)
            before.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            before.sync.start(backgroundScope)
            repeat(10) { minute() }
            assertEquals(1, spool.liveIds(dm).size)
            before.sync.stop()
            val after = member(spool, alice, bob, custody = before.custody, clock = { now + testScheduler.currentTime })
            after.sync.start(backgroundScope)
            pump()
            spool.shed(dm)
            repeat(3) { minute() }
            assertEquals("back within minutes", 1, spool.liveIds(dm).size)
            after.sync.stop()
        }

    /** A search that found no stamp isn't run again that day for the scope at those bits, on any relay. */
    @Test
    fun aSearchThatFoundNothingRunsOnceADayAcrossRelays() =
        runTest {
            val dm = scopeHex(alice, bob)
            val one =
                FakeSpool(powBits = 8).apply {
                    demandsStamps = true
                    hold(dm)
                }
            val two =
                FakeSpool(powBits = 8).apply {
                    demandsStamps = true
                    hold(dm)
                }
            val urls = listOf("ws://one.test/spool/v1", "ws://two.test/spool/v1")
            var mines = 0
            val sender =
                member(
                    one,
                    alice,
                    bob,
                    dialer = Relays(mapOf(urls[0] to one, urls[1] to two)),
                    urls = urls,
                    clock = { now + testScheduler.currentTime },
                    miner = { _, _, _, _ ->
                        mines++
                        Mined.Exhausted
                    },
                )
            sender.custody.store(dmFrame(fid("fs"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(59) { minute() }
            assertEquals("one search for the scope, day and bits, across both relays and every hold", 1, mines)
            sender.sync.stop()
        }

    /** A search stopped before it ran its budget records nothing: the next ask searches again. */
    @Test
    fun aStoppedSearchIsSearchedAgain() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 8).apply {
                    demandsStamps = true
                    hold(dm)
                }
            var mines = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { _, _, _, _ ->
                        mines++
                        Mined.Stopped
                    },
                )
            sender.custody.store(dmFrame(fid("ss"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(15) { minute() }
            assertTrue("searched again after the hold: $mines", mines >= 2)
            sender.sync.stop()
        }

    /**
     * A SUB that went without a stamp under a demand, its `pow` arriving after a push found one, leaves that stamp
     * held: the next stamped request carries it, and nothing more is mined.
     */
    @Test
    fun aBareSubsPowLeavesAStampFoundMeanwhile() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4)
            var mines = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { id, day, bits, alive ->
                        mines++
                        // The SUB under the demand finds none and goes bare; its `pow` is held until a push has found one.
                        if (mines == 1) {
                            spool.subPow.hold(dm)
                            Mined.Stopped
                        } else {
                            mineStamp(id, day, bits, alive)
                        }
                    },
                )
            sender.sync.start(backgroundScope)
            pump()
            val tick = dmFrame(fid("bp"), from = alice, to = bob, sentAt = now)
            assertTrue("the push found a stamp and went", sender.sync.pushDirect(bob, tick.envelope, tickWire(tick)))
            assertEquals(2, mines)
            spool.subPow.release()
            repeat(6) { minute() }
            val next = dmFrame(fid("bp2"), from = alice, to = bob, sentAt = now)
            sender.sync.pushDirect(bob, next.envelope, tickWire(next))
            pump()
            assertEquals("the stamp found was kept: none mined since", 2, mines)
            sender.sync.stop()
        }

    /** A stamp the relay turned down is dropped, and the next ask at the same bits takes the one found that day. */
    @Test
    fun aFoundStampIsNotMinedAgainForItsDay() =
        runTest {
            val spool = FakeSpool(powBits = 4)
            var mines = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { id, day, bits, alive ->
                        mines++
                        mineStamp(id, day, bits, alive)
                    },
                )
            sender.sync.start(backgroundScope)
            // The scope's creation takes a stamp; the reconnect's empty digest reads as a shed.
            pump()
            spool.dropSockets()
            pump()
            assertEquals("one search, for the scope's creation", 1, mines)
            spool.stampDay = -1L
            val frame = dmFrame(fid("fm"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.onCustodyChanged()
            repeat(8) { minute() }
            assertEquals("refused, then again after the park", 2, spool.pushesOf[blobOf(dmScope(), frame)] ?: 0)
            assertEquals("the stamp found that day answered the second ask", 1, mines)
            assertEquals("both pushes stamped", 0, spool.unstampedPushes[scopeHex(alice, bob)] ?: 0)
            sender.sync.stop()
        }

    /** A direct push sends nothing into a parked scope. */
    @Test
    fun aDirectPushSkipsAParkedScope() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool().apply { pushQuota += dm }
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            sender.custody.store(dmFrame(fid("dq"), from = alice, to = bob, sentAt = now), ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(2) { minute() }
            val before = spool.pushAttempts[dm] ?: 0
            assertTrue("the round's push was refused", before >= 1)
            val tick = dmFrame(fid("dq-t"), from = alice, to = bob, sentAt = now)
            assertFalse(sender.sync.pushDirect(bob, tick.envelope, tickWire(tick)))
            assertEquals("nothing went into the parked scope", before, spool.pushAttempts[dm] ?: 0)
            sender.sync.stop()
        }

    /** A direct push with a stamp asked for and none to be found sends nothing without one, and the scope parks. */
    @Test
    fun aDirectPushWithNoStampIsHeldBack() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 4).apply {
                    demandsStamps = true
                    hold(dm)
                }
            val lines = mutableListOf<String>()
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { _, _, _, _ -> Mined.Exhausted },
                    log = { lines += it },
                )
            sender.sync.start(backgroundScope)
            pump()
            repeat(2) {
                val tick = dmFrame(fid("dh$it"), from = alice, to = bob, sentAt = now)
                assertFalse(sender.sync.pushDirect(bob, tick.envelope, tickWire(tick)))
            }
            assertTrue("at most the push a demand answered went", (spool.pushAttempts[dm] ?: 0) <= 1)
            assertEquals(1, lines.count { "its request held back" in it })
            sender.sync.stop()
        }

    /** A second `pow` inside the hour on a direct push keeps the stamp and parks the scope. */
    @Test
    fun aRepeatDemandOnADirectPushKeepsTheStampAndParks() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool =
                FakeSpool(powBits = 4).apply {
                    hold(dm)
                    keepsNothing = true
                    keptRefusal = SpoolErrCode.POW
                }
            var mines = 0
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    clock = { now + testScheduler.currentTime },
                    miner = { _, _, _, _ ->
                        mines++
                        Mined.Found(0L)
                    },
                )
            sender.sync.start(backgroundScope)
            pump()

            suspend fun direct(tag: String) =
                dmFrame(fid(tag), from = alice, to = bob, sentAt = now).let {
                    sender.sync.pushDirect(bob, it.envelope, tickWire(it))
                }
            assertFalse(direct("dr0"))
            assertEquals("without a stamp, then with one", 2, spool.pushAttempts[dm] ?: 0)
            assertFalse(direct("dr1"))
            assertEquals("parked", 2, spool.pushAttempts[dm] ?: 0)
            repeat(6) { minute() }
            assertFalse(direct("dr2"))
            assertEquals(3, spool.pushAttempts[dm] ?: 0)
            assertFalse(direct("dr2b"))
            assertEquals("parked again", 3, spool.pushAttempts[dm] ?: 0)
            assertEquals("the stamp was kept", 1, mines)
            sender.sync.stop()
        }

    /** A direct push's counted refusal counts against the frame: no round sends it again in the hour. */
    @Test
    fun aDirectPushRefusalCountsAgainstTheFrame() =
        runTest {
            val spool =
                FakeSpool().apply {
                    keepsNothing = true
                    refuseNextPushWith = SpoolErrCode.MALFORMED
                }
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            sender.sync.start(backgroundScope)
            pump()
            val frame = dmFrame(fid("dc"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            assertFalse(sender.sync.pushDirect(bob, frame.envelope, WireEnvelope(sig = frame.sig, signed = frame.signed)))
            repeat(59) { minute() }
            val pushes = spool.pushesOf[blobOf(dmScope(), frame)] ?: 0
            assertEquals("counted: no round pushes it again in the hour", 1, pushes)
            sender.sync.stop()
        }

    /** A group leave whose scope is parked at a relay goes there when the park ends. */
    @Test
    fun aGroupLeaveIntoAParkedScopeGoesWhenTheParkEnds() =
        runTest {
            val spool = FakeSpool()
            val groupId = "g-00112233445566778899aabb"
            val group = GroupScopeRoots(groupId, setOf(alice, bob, carol), groupRoot, rootVersion = 1)
            var groups = listOf(group)
            val member =
                member(spool, alice, bob, groups = emptyList(), groupsLive = { groups }, clock = { now + testScheduler.currentTime })
            member.sync.start(backgroundScope)
            pump()
            val scope = hex(ScopeCrypto.groupScopeId(groupRoot, groupId, 1))
            spool.pushQuota += scope
            val chat = groupChatFrame(fid("gq"), from = alice, groupId = groupId, members = group.roster.toList(), sentAt = now)
            member.custody.store(chat, ForwardStore.ORIGIN_SELF, now)
            member.sync.onCustodyChanged()
            pump()
            spool.pushQuota -= scope
            val leave = groupLeaveFrame(fid("gq-l"), from = alice, groupId = groupId, sentAt = now)
            member.custody.store(leave, ForwardStore.ORIGIN_SELF, now)
            assertFalse(
                "parked: not inside the bound",
                member.sync.pushGroupLeave(groupId, leave.envelope, WireEnvelope(sig = leave.sig, signed = leave.signed)),
            )
            groups = emptyList()
            member.sync.onScopeTableChanged()
            pump()
            assertFalse(groupBlob(groupId, leave) in spool.liveIds(scope))
            repeat(6) { minute() }
            assertTrue("the relay holds the leave", groupBlob(groupId, leave) in spool.liveIds(scope))
            member.sync.stop()
        }

    /** A scope read as shed on a relay that asks stamps takes its frame back stamped, within two ticks. */
    @Test
    fun aShedScopeTakesItsFrameBackStamped() =
        runTest {
            val dm = scopeHex(alice, bob)
            val spool = FakeSpool(powBits = 4)
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            val frame = dmFrame(fid("sx"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(2) { minute() }
            assertEquals(1, spool.liveIds(dm).size)
            repeat(8) { minute() }
            spool.shed(dm)
            repeat(2) { minute() }
            assertEquals("back within two ticks", 1, spool.liveIds(dm).size)
            sender.sync.stop()
        }

    /**
     * With `pow` on every stamped request at 24 bits, twenty messages mine a bounded number of stamps and push nothing
     * into a parked scope.
     */
    @Test
    fun stampsAndDirectPushesStayBoundedUnderPowRefusals() =
        runTest {
            for (held in listOf(false, true)) {
                val dm = scopeHex(alice, bob)
                val spool =
                    FakeSpool(powBits = 24, rejectStamps = true).apply {
                        keepsNothing = true
                        keptRefusal = SpoolErrCode.POW
                        if (held) hold(dm)
                    }
                var mines = 0
                val sender =
                    member(
                        spool,
                        alice,
                        bob,
                        clock = { now + testScheduler.currentTime },
                        miner = { _, _, _, _ ->
                            mines++
                            Mined.Found(0L)
                        },
                    )
                sender.sync.start(backgroundScope)
                val ticks = mutableListOf<String>()
                repeat(20) {
                    val message = dmFrame(fid("sm$held-$it"), from = alice, to = bob, sentAt = now)
                    sender.custody.store(message, ForwardStore.ORIGIN_SELF, now)
                    sender.sync.onCustodyChanged()
                    val tick = dmFrame(fid("st$held-$it"), from = alice, to = bob, sentAt = now)
                    ticks += blobOf(dmScope(), tick)
                    sender.sync.pushDirect(bob, tick.envelope, tickWire(tick))
                    minute()
                }
                val direct = ticks.sumOf { spool.pushesOf[it] ?: 0 }
                assertTrue("held $held: $mines stamps mined", mines <= 6)
                assertTrue("held $held: $direct direct pushes", direct <= 6)
                assertTrue("held $held: ${spool.pushAttempts[dm]} pushes", (spool.pushAttempts[dm] ?: 0) <= 12)
                sender.sync.stop()
            }
        }

    /** An answer about the scope parks it, and the refused id goes again once the park ends, not an hour later. */
    @Test
    fun aParkedScopesRefusedIdGoesAgainWhenTheParkEnds() =
        runTest {
            val spool = FakeSpool().apply { refuseNextPushWith = SpoolErrCode.INTERNAL }
            val sender = member(spool, alice, bob, clock = { now + testScheduler.currentTime })
            val frame = dmFrame(fid("pk"), from = alice, to = bob, sentAt = now)
            sender.custody.store(frame, ForwardStore.ORIGIN_SELF, now)
            sender.sync.start(backgroundScope)
            repeat(8) { minute() }
            assertEquals("stored once the park ended", 1, spool.liveIds(scopeHex(alice, bob)).size)
            sender.sync.stop()
        }

    /** An attachment goes at most twice an hour. */
    @Test
    fun eachAttachmentGoesAtMostTwiceAnHour() =
        runTest {
            val spool = FakeSpool().apply { keepsNothing = true }
            val (photo, photoBytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes))
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            // Three connections in the hour: the second's first digest frees the photo once, the third's not again.
            repeat(15) { minute() }
            spool.dropSockets()
            repeat(15) { minute() }
            spool.dropSockets()
            repeat(15) { minute() }
            val aid = aidHex(alice, bob, photo)
            val chunks = ScopeAttachments.chunkCount(photoBytes.size)
            val puts = spool.aputs.count { it.startsWith(aid) }
            assertTrue("at most two whole uploads in the hour: $puts puts of $chunks chunks", puts in chunks..2 * chunks)
            sender.sync.stop()
        }

    /** An attachment refused for good is put once in the hour. */
    @Test
    fun aRefusedAttachmentIsNotPutAgainEachRetry() =
        runTest {
            val spool = FakeSpool().apply { refuseAputsWith = SpoolErrCode.INTERNAL }
            val (photo, photoBytes) = image()
            val sender = member(spool, alice, bob, blobs = FakeBlobs(photo to photoBytes))
            sender.custody.store(
                dmFrame(fid("p"), from = alice, to = bob, sentAt = now, attachmentHash = photo),
                ForwardStore.ORIGIN_SELF,
                now,
            )
            sender.sync.start(backgroundScope)
            repeat(50) { minute() }
            val aid = aidHex(alice, bob, photo)
            assertEquals("one refused put in the hour", 1, spool.aputs.count { it.startsWith(aid) })
            sender.sync.stop()
        }

    @Test
    fun `a paced client subscribes a large table without striking out a reference spool`() =
        runTest {
            val spool = FakeSpool(recordLimits = FakeSpool.RecordLimits(clock = { testScheduler.currentTime }))
            val roots = manyPeers(200)
            val sender = member(spool, alice, bob, roots = { roots })
            sender.sync.start(backgroundScope)
            repeat(12) { pump(rounds = 10) }
            assertEquals("never closed", 0, spool.abuseCloses)
            assertEquals("never refused", 0, spool.rateRefusedRecords)
            assertEquals("every scope subscribed", 400, spool.subscribedScopes.size)
            sender.sync.stop()
        }

    @Test
    fun `a spool tuned lower holds what it refuses rate and never strikes the client out`() =
        runTest {
            val spool =
                FakeSpool(recordLimits = FakeSpool.RecordLimits(perSecond = 2.0, burst = 8.0, clock = { testScheduler.currentTime }))
            val roots = manyPeers(30)
            val sender = member(spool, alice, bob, roots = { roots })
            sender.sync.start(backgroundScope)
            pump(rounds = 2)
            assertTrue("the spool refused some", spool.rateRefusedRecords > 0)
            val attempts = spool.subAttempts.values.sum()
            val refused = spool.rateRefusedRecords
            // Inside the 5 s hold (refused at the first pass, two seconds in) nothing refused is asked again.
            advanceTimeBy(2_500)
            runCurrent()
            assertEquals(attempts, spool.subAttempts.values.sum())
            assertEquals(refused, spool.rateRefusedRecords)
            repeat(20) { pump(rounds = 10) }
            assertEquals("never closed", 0, spool.abuseCloses)
            assertEquals("every scope subscribed in the end", 60, spool.subscribedScopes.size)
            sender.sync.stop()
        }

    @Test
    fun `a push refused quota parks the scope's pushes`() =
        runTest {
            val spool = FakeSpool()
            val custody = FakeCustody()
            custody.store(dmFrame(fid("dm"), alice, bob), ForwardStore.ORIGIN_SELF, now)
            custody.store(dmFrame(fid("dm2"), alice, bob), ForwardStore.ORIGIN_SELF, now)
            spool.pushQuota += scopeHex(alice, bob)
            // The park is measured on the member's own clock, so it moves with virtual time here.
            val sender = member(spool, alice, bob, custody = custody, clock = { now + testScheduler.currentTime })
            sender.sync.start(backgroundScope)
            pump()
            assertEquals("the round stopped at the refusal", 1, spool.pushAttempts[scopeHex(alice, bob)])
            repeat(3) { pump(rounds = 60) }
            assertEquals("parked: three timed rounds push nothing", 1, spool.pushAttempts[scopeHex(alice, bob)])
            // Past the park's floor (5 min) and a round, the scope is pushed to again.
            advanceTimeBy(5 * 60_000L + 60_000L)
            runCurrent()
            assertEquals("asked again once the park ends", 2, spool.pushAttempts[scopeHex(alice, bob)])
            sender.sync.stop()
        }

    @Test
    fun `a refund recorded over two days ago lapses and spends no floor`() =
        runTest {
            val spool = FakeSpool()
            val logged = java.util.Collections.synchronizedList(mutableListOf<String>())
            val sender =
                member(spool, alice, bob, roots = { listOf(setRoots(bob, listOf(1, 2))) }, heldRootTags = { setOf(1L, 2L) }, log = {
                    logged +=
                        it
                })
            sender.sync.start(backgroundScope)
            pump()
            val old = now - 48 * 60 * 60_000L - 1
            assertTrue("final", sender.sync.onResealRun(bob, lossSessionTag = 2L, recordedAt = old))
            assertTrue(sender.sync.onResealRun(bob, lossSessionTag = 2L, recordedAt = now))
            assertEquals("the lapsed one spent no floor", 0, logged.count { "inside its floor" in it })
            sender.sync.stop()
        }

    @Test
    fun `a refund whose loss's session is no longer held lapses and spends no floor`() =
        runTest {
            val spool = FakeSpool()
            val logged = java.util.Collections.synchronizedList(mutableListOf<String>())
            val sender =
                member(spool, alice, bob, roots = { listOf(setRoots(bob, listOf(1, 2))) }, heldRootTags = { setOf(1L, 2L) }, log = {
                    logged +=
                        it
                })
            sender.sync.start(backgroundScope)
            pump()
            assertTrue("final", sender.sync.onResealRun(bob, lossSessionTag = 9L, recordedAt = now))
            assertTrue(sender.sync.onResealRun(bob, lossSessionTag = 2L, recordedAt = now))
            assertEquals("the lapsed one spent no floor", 0, logged.count { "inside its floor" in it })
            sender.sync.stop()
        }

    /**
     * Revision 133's sequence: a refund left pending while the relays were off lapses once its loss's session is gone, so a
     * real loss inside the next 6 h still refunds, and its owed place reaches the new session's scope.
     */
    @Test
    fun `a stale pending refund lapses and a later real loss's owed place reaches its new scope`() =
        runTest {
            val spool = FakeSpool()
            val custody = FakeCustody()
            val dm = dmFrame(fid("dm"), alice, bob)
            custody.store(dm, ForwardStore.ORIGIN_SELF, now)
            var on = false
            var sessions = listOf(1, 2, 4, 5)
            // Session 7 is the stale loss's: held while the relays are off, gone once they are on.
            var held = setOf(1L, 2L, 4L, 5L, 7L)
            val sender =
                member(
                    spool,
                    alice,
                    bob,
                    custody = custody,
                    liveUrls = { if (on) listOf(url) else emptyList() },
                    roots = { listOf(setRoots(bob, sessions)) },
                    heldRootTags = { held },
                )
            sender.sync.start(backgroundScope)
            pump()
            assertFalse("relays off: pending", sender.sync.onResealRun(bob, lossSessionTag = 7L, recordedAt = now))
            on = true
            held = setOf(1L, 2L, 4L, 5L)
            sender.sync.onScopeTableChanged()
            pump()
            assertEquals(listOf(1, 2, 4, 5), spool.scopesHolding(alice, bob, listOf(1, 2, 4, 5), dm))
            assertTrue("its session is gone: lapsed", sender.sync.onResealRun(bob, lossSessionTag = 7L, recordedAt = now))
            // A real loss: the peer's new session 3 joins, and its refund owes that scope a place beyond the four.
            sessions = listOf(1, 2, 3, 4, 5)
            held = setOf(1L, 2L, 3L, 4L, 5L)
            sender.sync.onScopeTableChanged()
            pump()
            assertTrue(sender.sync.onResealRun(bob, lossSessionTag = 3L, recordedAt = now))
            pump()
            assertEquals("the new session's scope takes it", listOf(3), spool.scopesHolding(alice, bob, listOf(3), dm))
            sender.sync.stop()
        }

    @Test
    fun `a sub refused whole by a rate with no q is subscribed again on the same connection`() =
        runTest {
            val spool = FakeSpool(subClock = { testScheduler.currentTime })
            val logged = java.util.Collections.synchronizedList(mutableListOf<String>())
            var sessions = listOf(1, 2)
            val sender = member(spool, alice, bob, roots = { listOf(setRoots(bob, sessions)) }, log = { logged += it })
            sender.sync.start(backgroundScope)
            pump()
            // The bucket runs dry under the round's other records: the next `sub` is refused whole, with no `q`.
            spool.refuseSubRecords = SpoolErrCode.RATE to 2_000L
            sessions = listOf(1, 2, 3)
            sender.sync.onScopeTableChanged()
            pump(rounds = 2)
            val third = setScope(alice, bob, 3).idHex
            assertFalse("refused", third in spool.subscribedScopes)
            spool.refuseSubRecords = null
            pump(rounds = 10)
            assertTrue("subscribed again", third in spool.subscribedScopes)
            assertEquals("on the same connection", 0, logged.count { "disconnected" in it })
            sender.sync.stop()
        }

    /**
     * Every whole-record refusal, each `retryMs` a spool might send. A `rate` is held exactly its clamped hint (5 s for -1, 0
     * or none, 60 s for the maximum); a `quota` parks for its clamped hint (5 min, or 60 min for the maximum), an unknown
     * code for the park's floor, and a `pow` the same as a `quota` once the stamp it first demands has been sent; each park
     * ends with the next 60 s round. No ten seconds carry more than seven `sub` records.
     */
    @Test
    fun `whole sub refusals hold or park for exactly their clamped hint, whatever the retryMs`() {
        val minute = 60_000L
        for (code in listOf(SpoolErrCode.RATE, SpoolErrCode.QUOTA, "frobnicated", SpoolErrCode.POW)) {
            for (retryMs in listOf(-1L, 0L, Long.MAX_VALUE, null)) {
                val max = retryMs == Long.MAX_VALUE
                val expected =
                    when (code) {
                        SpoolErrCode.RATE -> if (max) minute else 5_000L
                        SpoolErrCode.QUOTA, SpoolErrCode.POW -> if (max) 60 * minute else 5 * minute
                        else -> 5 * minute
                    }
                runTest {
                    val spool = FakeSpool(subClock = { testScheduler.currentTime })
                    spool.refuseSubRecords = code to retryMs
                    // A park is measured on the member's own clock, so it moves with virtual time here.
                    val sender =
                        member(
                            spool,
                            alice,
                            bob,
                            roots = { listOf(setRoots(bob, listOf(1, 2))) },
                            clock = { now + testScheduler.currentTime },
                        )
                    sender.sync.start(backgroundScope)
                    advanceTimeBy(1)
                    runCurrent()
                    // A `pow` is first a demand for a stamp, asked again at once; the park follows the stamped refusal.
                    if (code == SpoolErrCode.POW) {
                        advanceTimeBy(1_000)
                        runCurrent()
                    }
                    advanceTimeBy(expected + 2 * minute)
                    runCurrent()
                    val times = spool.subTimes.toList()
                    val from = if (code == SpoolErrCode.POW) 1 else 0
                    assertTrue("$code/$retryMs: asked again: $times", times.size > from + 1)
                    val gap = times[from + 1] - times[from]
                    if (code == SpoolErrCode.RATE) {
                        assertEquals("$code/$retryMs: held its hint: $times", expected, gap)
                    } else {
                        assertTrue("$code/$retryMs: parked $expected to a round more: $times", gap in expected..expected + minute)
                    }
                    for (t in times) {
                        assertTrue("$code/$retryMs: seven a window", times.count { it in t..t + 10_000 } <= SubPacer.MAX_RECORDS)
                    }
                    sender.sync.stop()
                }
            }
        }
    }

    /**
     * A record bucket that runs dry under pushes while a `sub` waits: a `rate` with no `q` is the oldest record still
     * unanswered, so a push refused that way fails its own request, and a `sub` the spool took stays marked. Every scope
     * ends subscribed once, with no `sub` entry asked twice but the ones truly refused.
     */
    @Test
    fun `a rate with no q refuses only the record it cut, and accepted subs stay marked`() =
        runTest {
            val spool =
                FakeSpool(
                    recordLimits =
                        FakeSpool.RecordLimits(
                            perSecond = 5.0,
                            burst = 12.0,
                            strikes = 1_000,
                            clock = { testScheduler.currentTime },
                        ),
                )
            val custody = FakeCustody()
            (0 until 6).forEach { custody.store(dmFrame(fid("dm$it"), alice, bob), ForwardStore.ORIGIN_SELF, now) }
            var sessions = (1..5).toList()
            val sender = member(spool, alice, bob, custody = custody, roots = { listOf(setRoots(bob, sessions)) })
            sender.sync.start(backgroundScope)
            pump(rounds = 2)
            // Five more scopes while the first five's pushes drain the bucket: their `sub` interleaves with the pushes.
            sessions = (1..10).toList()
            sender.sync.onScopeTableChanged()
            repeat(30) { pump(rounds = 10) }
            assertTrue("the bucket ran dry", spool.rateRefusedRecords > 0)
            assertTrue("a push was cut: ${spool.refusedByType}", (spool.refusedByType[SpoolRecordType.PUSH] ?: 0) > 0)
            assertEquals("never closed", 0, spool.abuseCloses)
            val all = (1..10).map { setScope(alice, bob, it).idHex }
            assertTrue("every scope subscribed", all.all { it in spool.subscribedScopes })
            assertTrue("each answered once", all.all { spool.subAttempts[it] == 1 })
            assertTrue(
                "no entry asked twice but the refused: ${spool.subRecordSizes} against ${spool.refusedSubEntries} refused",
                spool.subRecordSizes.sum() <= 10 + spool.refusedSubEntries,
            )
            sender.sync.stop()
        }
}

/** `ScopeSync.BLOB_SET_MAX` (private to its companion): the held-back set's bound per scope, which these cases mirror. */
private const val HELD_BACK_SET_MAX = 512
