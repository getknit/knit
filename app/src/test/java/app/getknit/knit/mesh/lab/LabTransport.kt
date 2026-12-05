package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.ArrivingFile
import app.getknit.knit.mesh.BulkRoute
import app.getknit.knit.mesh.CompositeMeshTransport
import app.getknit.knit.mesh.FileFeed
import app.getknit.knit.mesh.FileMeta
import app.getknit.knit.mesh.InboundFrame
import app.getknit.knit.mesh.LinkCarrier
import app.getknit.knit.mesh.LinkOutbound
import app.getknit.knit.mesh.MeshTransport
import app.getknit.knit.mesh.OwnPresenceKey
import app.getknit.knit.mesh.PartialBlobs
import app.getknit.knit.mesh.Peer
import app.getknit.knit.mesh.ReceivedDigest
import app.getknit.knit.mesh.ReceivedFile
import app.getknit.knit.mesh.TransportHealth
import app.getknit.knit.mesh.TransportKind
import app.getknit.knit.mesh.bluetooth.BleFastRoutePolicy
import app.getknit.knit.mesh.bluetooth.BleInbound
import app.getknit.knit.mesh.furthestByKey
import app.getknit.knit.mesh.link.FeedMeter
import app.getknit.knit.mesh.link.FileHeaderWire
import app.getknit.knit.mesh.link.FileIntake
import app.getknit.knit.mesh.link.FrameKey
import app.getknit.knit.mesh.link.LinkCrossings
import app.getknit.knit.mesh.link.LinkFraming
import app.getknit.knit.mesh.protocol.BlobCancelContent
import app.getknit.knit.mesh.protocol.BlobHasContent
import app.getknit.knit.mesh.protocol.BlobHaveContent
import app.getknit.knit.mesh.protocol.BlobReqContent
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.KeyReqContent
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * The in-process radio behind a [LabNode]: a [MeshTransport] whose links are other [LabTransport]s in the same
 * JVM. What it adds over `FakeLoopTransport` (which the single-SUT rigs use) is a **directed, holdable pipe per
 * link**: a scenario can [hold] what one side sends the other and [release] it in an order of its choosing,
 * which is how "custody serves the two in either order" becomes a deterministic case rather than a lucky one.
 *
 * **Bare, it is a link plane with no fast plane** — the Bluetooth plane before its side channel: every
 * originated frame floods once over `send(wire, null)`, every custody re-serve unicasts over
 * `send(wire, peer)`, and `fastFanout`/`fastSend` are the interface's no-ops.
 *
 * **With [pages] it is the Bluetooth plane as shipped** (ADR 2026-09.sjaa): [hasFastPlane], and the fast path
 * routes through the real `BleFastRoutePolicy` — [fastFanout] is the link copy to every linked peer (through
 * the same pipe as the flood, held and lost with it: one L2CAP stream) plus a page on the [LabPages] every
 * member in range hears, arriving from the frame's *author*; [fastSend] is the linked addressee over its
 * pipe and never a page. A node joins the pages the way it takes a board (`MeshLab.node(pages = …)`).
 *
 * Either way a pipe carries a frame **once**, through the same [LinkCrossings] the phone's transport keeps:
 * the flood copy and the fast path's link copy are one write, a frame that just came in is never handed back
 * over the pipe it came by, and what the memo skipped is in [dupSkipped]. Before it, every `shouldFastFanout`
 * frame crossed a real L2CAP link twice and the far end's SeenSet ate the second.
 */
@Suppress("LargeClass") // one node's whole MeshTransport fake plus the drain counters every scenario awaits on
class LabTransport(
    val nodeId: String,
    /**
     * Where a file *sent to this node* is staged before the blob store ingests it. The real transports write
     * socket bytes into the receiver's own cache; the lab copies the sender's temp file here for the same
     * reason — `MeshBlobStore.saveIncoming` deletes what it reads, and two receivers of one blob handed the
     * sender's single path would race each other for it (the loser drops the blob silently).
     */
    private val stagingDir: File,
    /**
     * This node's store for the prefixes of transfers a cut link left it (#116, ADR 2026-10.wtyc) — the receiving
     * end of a resume, shared with its manager as the phone's one store is shared by both radios.
     */
    internal val partials: PartialBlobs,
    /** The side channel's air this node advertises on and listens to, or null for a node without one. */
    private val pages: LabPages? = null,
    /**
     * The lab's scheduling noise ([LabChaos]), or null. It stretches time at the pipe — the sender descheduled
     * around a delivery, a collector late to the frame it was handed — and never what a pipe means: [send]
     * still returns after the far end has the frame (on a link with no airtime: an air link queues it, [LinkAir]), and a
     * pipe still delivers in order.
     */
    private val chaos: LabChaos? = null,
) : MeshTransport {
    /**
     * Puts this node's scanner on the pages. [LabNode.boot] calls it once the router is collecting: a page
     * heard before that would be emitted into nobody (and counted in by [awaitInboundDrained] for good).
     */
    fun joinPages() {
        pages?.join(this)
    }

    /** The side channel is the fast plane, exactly as `BluetoothMeshTransport` declares it. */
    override val hasFastPlane: Boolean get() = pages != null

    /** Every frame this node heard off a page, as `type id from` in arrival order (own echoes excluded). */
    val heardOnPages = CopyOnWriteArrayList<String>()

    /** One publish of the link set, stamped so a collector's hand-offs can be told apart from each other. */
    private class Links(
        val peers: Set<Peer>,
        val generation: Long,
    )

    private val links = MutableStateFlow(Links(emptySet(), 0L))
    private val generation = AtomicLong()

    /**
     * What `neighbors.value` answers right now — the link set as the pipes have it, set on **both** ends of
     * a link before either end's collectors are woken. The two ends publish one after the other, and the
     * first end's reaction (its profile push, its custody digest) reaches the second end before the second
     * publish on one slow core; the second end's manager then answers through the composite, which asks
     * `neighbors.value` for a child holding the link, finds none and drops the answer on the floor — a serve
     * that only the 60 s re-offer would repeat (`RoomTickPlanesLabTest` under the throttled loop, custody
     * parity never reached inside the await). Collectors still see every publish in order, through [links].
     */
    @Volatile
    private var current: Set<Peer> = emptySet()

    /**
     * Per live collector of [neighbors], the generation it was last handed. A `StateFlow` conflates: a
     * collector busy inside its body is handed only the newest value once it returns, so a link taken down
     * and brought back while `MeshManager.watchNeighbors` is still processing the previous value is a link
     * that never went down to it — no newcomer, no profile push, no digest exchange. On one slow core that
     * window is real; [awaitNeighborsObserved] is how [MeshLab.unlink] and [LabNode.restart] wait for every
     * collector to have been handed the departure before the link comes back.
     */
    private val handed = ConcurrentHashMap<Any, Long>()

    /**
     * Per live collector of [neighbors], the generation whose body it last returned from — [handed]'s other end, read
     * by [awaitNeighborsHandled]. A direct collector (`MeshManager.watchNeighbors`) returns from `emit` only once its
     * newcomer hooks have; one behind a `combine` returns at the combine's buffer, so for it the record is early.
     */
    private val handledLinks = ConcurrentHashMap<Any, Long>()

    /**
     * The link set, with the `StateFlow` contract kept (the current value on subscribe, distinct-until-changed,
     * conflated) — only the hand-off to each collector, and its return, is recorded on the way through.
     */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class) // value, replayCache and collect are the whole contract
    override val neighbors: StateFlow<Set<Peer>> =
        object : StateFlow<Set<Peer>> {
            override val value: Set<Peer> get() = current
            override val replayCache: List<Set<Peer>> get() = listOf(value)

            override suspend fun collect(collector: FlowCollector<Set<Peer>>): Nothing {
                val token = Any()
                var last: Set<Peer>? = null
                try {
                    links.collect { published ->
                        handed[token] = published.generation
                        // A collector slow to act on what it was handed; conflation is the StateFlow's own, as on
                        // a phone. Recorded first, so [awaitNeighborsObserved] sees a brand-new collector at once.
                        chaos?.jitter()
                        if (published.peers != last) {
                            last = published.peers
                            collector.emit(published.peers)
                        }
                        handledLinks[token] = published.generation
                    }
                } finally {
                    handed.remove(token)
                    handledLinks.remove(token)
                }
            }
        }

    override val health = MutableStateFlow(TransportHealth.Healthy).asStateFlow()

    // Without a bound, as the queue a phone's link keeps on the way out has none (`FramedLink.send` never waits): a
    // `send` returns once the far end has the frame, however far behind its router is. Bounded, a `send` into a full
    // queue waited on the far router, and two routers each sending the other a tick waited on each other for good
    // (`InboundBurstLabTest`). Under chaos each collector may be late to what it was handed, the router busy on the
    // frame before.
    private val _inbound = MutableSharedFlow<InboundFrame>(extraBufferCapacity = Int.MAX_VALUE)

    /**
     * Frames handed to [inbound] against frames its collector has finished. A link frame is counted in [received]
     * before its crossing is logged on the sender, so a scenario that waits on that line and then on
     * [awaitInboundDrained] never sees the frame logged but not yet counted; a page is counted in [hearPage].
     */
    private val framesIn = AtomicLong()
    private val framesHandled = AtomicLong()

    /**
     * How many frames this node has been handed so far, links and pages: what [awaitInboundDrained] waits to have
     * handled. [MeshLab.awaitAcquainted] reads it, with [digestsReceived], to drain until no node is handed another.
     */
    val framesReceived: Long get() = framesIn.get()

    /**
     * The inbound frames, counted out as the collector *finishes* each one: a direct collector (the router's
     * `collect { handleInbound(…) }`) returns from `emit` only once `handleInbound` has, so [awaitInboundDrained]
     * means "every frame this node was handed has been handled" — its custody writes and the sends it
     * provoked included. Behind a composite's `merge` (a node with a board, or a direct link plane) `emit` returns
     * at the channel, long before the router has the frame, so there the count moves at the router instead
     * ([handledDownstream], [frameHandled]): a drain that read the channel let a scenario jump the calendar under a
     * holder's unserved ask, or reset under a ✓✓ still queued for its open.
     */
    override val inbound: Flow<InboundFrame> =
        flow {
            _inbound.asSharedFlow().lagged().collect {
                emit(it)
                if (!handledDownstream) handledOne(it)
            }
        }

    /**
     * Set at the boot for a node whose manager runs on a composite: [inbound] and [incomingDigests] then count
     * nothing, and the manager's seams (`MeshManager.onInboundHandled`, `onDigestAnswered`) call [frameHandled] and
     * [digestAnswered] for each of this plane's frames and digests once it has handled them.
     */
    @Volatile
    internal var handledDownstream = false

    /** One of this plane's frames handled by the router behind a composite ([handledDownstream]). */
    internal fun frameHandled(frame: InboundFrame) {
        handledOne(frame)
    }

    // One frame the router finished: counted for the drains, and its slot freed in its own lane ([inboundSlots]): a link's
    // for a pipe waiting on one, a page's for the next page.
    private fun handledOne(frame: InboundFrame) {
        framesHandled.incrementAndGet()
        (if (frame.onLink) slots else pageSlots)?.release()
    }

    private val _incomingFiles = MutableSharedFlow<ReceivedFile>(extraBufferCapacity = BUFFER)
    override val incomingFiles: Flow<ReceivedFile> = _incomingFiles.asSharedFlow().lagged()

    // Files handed to this node's consumer that it has not taken yet ([fileTaken]), by "<from>|<key>": the lab's twin
    // of a transport's `LandingFiles` (#138), so a pipe torn down meanwhile leaves them standing. Under chaos the
    // collector is late to them, as a phone's is behind the file it is storing.
    private val landing = ConcurrentHashMap<String, ArrivingFile>()

    /** [file] from [from] is on its way to this node's consumer: it counts as arriving until taken. */
    private fun markLanding(
        from: String,
        key: String,
        file: ArrivingFile,
    ) {
        landing["$from|$key"] = file
    }

    /** Hands [received] to [target]'s consumer, landing until it is taken — every file a pipe delivers. */
    private suspend fun deliverFile(
        target: LabTransport,
        received: ReceivedFile,
    ) {
        target.markLanding(nodeId, received.key, ArrivingFile(received.key, File(received.path).length(), total = null))
        target._incomingFiles.emit(received)
    }

    // Unbounded, as [_inbound] is: an air link's writer hands a digest over without suspending ([deliverAir]), and never a
    // send waits on the far manager.
    private val _incomingDigests = MutableSharedFlow<ReceivedDigest>(extraBufferCapacity = Int.MAX_VALUE)

    // Digests a peer advertised to this node against digests its collector has answered: [awaitDigestsAnswered].
    private val digestsIn = AtomicLong()
    private val digestsAnswered = AtomicLong()

    /** How many custody digests peers have advertised to this node so far: what [awaitDigestsAnswered] waits to have answered. */
    val digestsReceived: Long get() = digestsIn.get()

    /**
     * How many of [digestsReceived] the manager has handled so far: `onDigest` returned, whether or not the answer it opened
     * or updated has ended. What a scenario waits on with an answer held open, where [awaitDigestsAnswered] would wait for
     * the answer's end.
     */
    val digestsHandled: Long get() = digestsAnswered.get()

    /**
     * The custody digests peers advertised, counted out as the collector *finishes* each one, as [inbound] counts
     * frames: the manager's `collect { forwardSync.onDigest(…) }` returns from `emit` only once its reply (every
     * frame the peer lacked) is sent. Behind a composite's `merge` the count moves at the manager instead, as
     * [inbound]'s does ([handledDownstream], [digestAnswered]).
     */
    override val incomingDigests: Flow<ReceivedDigest> =
        flow {
            _incomingDigests.asSharedFlow().lagged().collect {
                emit(it)
                if (!handledDownstream) digestsAnswered.incrementAndGet()
            }
        }

    /**
     * Hands this node's manager a custody digest listing [ids] from a link that proved nothing and claims [claimed]'s node
     * id: what a plane carries from a build older than the link proof, or from a phone that says it is someone else
     * (ADR 2026-11.264w). Its own link token, never the claimed node's pipe's, as a second link under the same id would
     * have; counted in, so [awaitDigestsAnswered] waits for its answer.
     */
    suspend fun hearClaimedDigest(
        claimed: String,
        ids: List<String>,
    ) {
        digestsIn.incrementAndGet()
        _incomingDigests.emit(ReceivedDigest(claimed, ids, proven = false, link = LabLinkToken(proven = false)))
    }

    /** One of this plane's digests answered by the manager behind a composite ([handledDownstream]). */
    internal fun digestAnswered() {
        digestsAnswered.incrementAndGet()
    }

    private fun <T> Flow<T>.lagged(): Flow<T> = chaos?.let { c -> onEach { c.jitter() } } ?: this

    /**
     * Outbound pipes, keyed by the far node id. Concurrent on purpose: the scenario thread links and unlinks
     * while the stacks' `Dispatchers.Default` workers are inside [send] — a plain map iterated on one thread
     * and written on another throws, or hands the sender a stale view of the links.
     */
    private val pipes = ConcurrentHashMap<String, Pipe>()

    /**
     * One direction of a link: frames from this transport toward [target], held while [holding], and dropped
     * on the floor when [lossy] says so (a radio that lost the packet — nothing is parked, nothing is told).
     */
    private class Pipe(
        val target: LabTransport,
        // The link both directions belong to: what each end stamps on what it delivers and answers for [linkToken].
        val link: LabLinkToken,
    ) {
        // Written and read under the `held` lock, so a frame is either parked before a release takes the batch
        // or delivered after it — never parked into a batch already taken, with no one left to release it.
        var holding = false
        val held = mutableListOf<WireEnvelope>()

        /** Parks [wire] if this pipe is holding; false means deliver it. One lock with [release]'s batch. */
        fun park(wire: WireEnvelope): Boolean =
            synchronized(held) {
                if (holding) held += wire
                holding
            }

        @Volatile
        var lossy: (WireEnvelope) -> Boolean = { false }

        // A file whose header has crossed and whose bytes have not: staged at the receiver, parked here. The
        // receiver reports its key as arriving and the sender as in flight, exactly as a slow BLE link would.
        // Under the `heldFiles` lock, for the reason [holding] is under `held`'s.
        var holdingFiles = false

        // With [holdingFiles], how many bytes of the blob a file sent now crosses before it parks ([streamFiles]);
        // null parks it with none, as [holdFiles] always has.
        var streamUntil: Long? = null

        // With [holdingFiles], a file sent now parks fed but unseen ([stackFiles]): neither end reports it.
        var stacking = false

        // Set by [disconnect] under the `heldFiles` lock: a stream begun on a pipe already torn down is cut at once.
        var closed = false

        // The link door this direction's frames cross ([LabDoor.Crossing], #313), or null for a lab link with none.
        @Volatile
        var door: LabDoor.Crossing? = null

        // With the target's [inboundSlots]: the frames this pipe carried that its target's reader has not handed its router
        // yet, in order, and that reader ([readerFor]). The phone's L2CAP stream behind a `FramedLink` reader that waits.
        // Under the pipe's own lock.
        var inbox: Channel<InboundFrame>? = null
        var reader: Job? = null

        // Set by [closeInbox] under the pipe's lock, inbox or none: a delivery racing the pipe's end gets no reader.
        var inboxClosed = false
        val heldFiles = mutableListOf<HeldFile>()

        // This direction's airtime ([LinkAir]), or null for a link with none, as every lab link had before: then nothing
        // below is used. Set before the pipe is published; on an air pipe [setAir] may change its rate after, which the
        // writer reads record by record, so a record already airing keeps the slot it was given.
        @Volatile
        var air: LinkAir? = null

        // Under [airLock]: the queue the writer airs, the record it holds while its bytes air ([inHand], where a cut still
        // finds it), the one pending custody digest, whether a cut closed the pipe, how many records were queued and how
        // many aired (in order), and the bytes still queued. One lock with the memo mark at enqueue and with delivery.
        val airLock = Any()
        val airQueue = ArrayDeque<AirRecord>()
        var inHand: AirRecord? = null
        var pendingDigest: List<String>? = null
        var airClosed = false
        var enqueuedSeq = 0L
        var airedSeq = 0L
        var queuedBytes = 0L

        // Custody's read of this direction ([LabTransport.carrier]'s outbound, the custody-carry-policy contract's §2), under
        // [airLock]: frame and digest bytes the writer delivered, so the stack model below knows what has gone down and
        // through. [stackBytes] above zero has the head of the queue that many bytes deep count as handed down to a buffer
        // below the link's count, as Bluetooth's stack holds what `FramedLink` flushed ([LabTransport.stackBelow]); with
        // [stackEstimated] the pipe adds its estimate of that buffer back, drained at the air's rate, as the plane does.
        var deliveredFrameBytes = 0L

        @Volatile
        var stackBytes = 0L

        @Volatile
        var stackEstimated = true
        var estimateBytes = 0L
        var estimateAtNanos = 0L
        var handedDownSeen = 0L

        // Bytes this direction reads as unwritten whatever it delivers ([LabTransport.countStuck]): a link whose count is
        // wedged, as a writer that stopped would leave it.
        @Volatile
        var stuckBytes = 0L

        // When a file last parked on this pipe ([parkFile], a stream's park), on the node's clock: a parked file is stalled
        // once nothing has moved for FeedMeter.STALL_MS.
        @Volatile
        var filesParkedAt = Long.MIN_VALUE

        // Wakes the writer when a record is queued; closed by a cut.
        val airWake = Channel<Unit>(Channel.CONFLATED)
        var writer: Job? = null
        val airClock = LinkClock()

        /** Parks [file] if this pipe is holding files; false means land it. One lock with [releaseFiles]. */
        fun parkFile(file: ReceivedFile): Boolean =
            synchronized(heldFiles) {
                if (holdingFiles) heldFiles += if (stacking) HeldFile.Stacked(file) else HeldFile.Whole(file)
                holdingFiles
            }
    }

    /**
     * One record on an air pipe ([LinkAir]): a frame, as it was sent ([via]), or the marker of the pipe's pending custody
     * digest ([wire] null), whose ids and size are read as the writer takes it. [seq] orders the pipe's records.
     */
    private class AirRecord(
        val wire: WireEnvelope?,
        val via: String,
        val seq: Long,
        val queuedAtNanos: Long,
        var bytes: Long,
        // A file the receiver's stack gets whole once its bytes have aired ([enqueueFile]); null for a frame or a digest.
        val file: ReceivedFile? = null,
    ) {
        var ids: List<String> = emptyList()
    }

    /**
     * A file parked on a pipe: one staged whole ([holdFiles]), one streaming into the receiver's intake, or one fed
     * into the sender's stack and not yet seen by either end ([stackFiles]).
     */
    private sealed interface HeldFile {
        val key: String

        /** What the receiver reports while it waits: nothing in yet, or the stream's real count. */
        val arriving: ArrivingFile?

        /** Whether the sender still counts it as queued or streaming ([fileInFlightTo]). */
        val inFlight: Boolean get() = true

        class Whole(
            val file: ReceivedFile,
        ) : HeldFile {
            override val key: String get() = file.key
            override val arriving: ArrivingFile get() = ArrivingFile(key, bytes = 0, total = null)
        }

        /** Fed in full and sitting in the sender's stack behind what is arriving: the sender is done with it (#121). */
        class Stacked(
            val file: ReceivedFile,
        ) : HeldFile {
            override val key: String get() = file.key
            override val arriving: ArrivingFile? get() = null
            override val inFlight: Boolean get() = false
        }

        class Streaming(
            val stream: FileStream,
        ) : HeldFile {
            override val key: String get() = stream.key
            override val arriving: ArrivingFile? get() = stream.arriving
        }
    }

    /**
     * One file crossing a pipe into the receiver's real [FileIntake] — the production header, splice, ceiling and
     * cut (#116) — fed from the sender's bytes rather than a socket. Only the slicing is the lab's.
     */
    private class FileStream(
        private val meta: FileMeta,
        private val intake: FileIntake,
        private val source: ByteArray,
        private val offset: Long,
    ) {
        val key: String get() = meta.key
        private var fed = offset

        val arriving: ArrivingFile? get() = intake.arrivingFile

        /** The header crosses — a resume is spliced onto the receiver's kept prefix, as a link's reader does it. */
        fun begin() {
            val size = source.size - offset
            val header = FileHeaderWire(meta.kind.wire, meta.key, meta.mime, size = size, offset = offset.takeIf { it > 0 })
            intake.header(LinkFraming.encodeFileHeader(header))?.let { resume ->
                resume.copy()
                intake.install(resume)
            }
        }

        /** Chunks cross until the receiver holds [until] bytes of the blob (or all of them). */
        fun feedTo(until: Long) {
            val end = minOf(until, source.size.toLong())
            while (fed < end) {
                val n = minOf(LinkFraming.FILE_CHUNK_BYTES.toLong(), end - fed).toInt()
                intake.chunk(source.copyOfRange(fed.toInt(), fed.toInt() + n))
                fed += n
            }
        }

        /** The rest crosses and the end with it: the received file, or null when the intake refused it. */
        fun land(): ReceivedFile? {
            feedTo(source.size.toLong())
            return intake.end()?.let { intake.finalize(it) }
        }

        /** The link dropped under it: the receiver keeps what came, for the next ask. */
        fun cut() = intake.cut()
    }

    /** Every frame a lossy pipe dropped, for a scenario that asserts on what the air ate. */
    val lost = CopyOnWriteArrayList<WireEnvelope>()

    /**
     * A `blobreq` that crossed one of this node's pipes: to whom, for which hash, from which byte (#116), and whether
     * it asked for the bytes over Wi-Fi Aware only (ADR 2026-10.js2p).
     */
    data class BlobAsk(
        val to: String,
        val hash: String,
        val offset: Long?,
        val fastOnly: Boolean = false,
        // The ask's pull budget and deadline, null when it carried none (ADR 2026-10.2drc).
        val pull: Int? = null,
        val until: Long? = null,
    )

    /** The peers this node armed the fast plane toward ([expectBulkTransfer]), in order: who a fetch was aimed at (#321). */
    val bulkArmed = CopyOnWriteArrayList<String>()

    /** Every `blobreq` this node sent that reached its peer, in arrival order — what an ask said, offset included. */
    val blobAsks = CopyOnWriteArrayList<BlobAsk>()

    /**
     * Every `blobcancel` this node sent that reached its peer, as (to, hash), recorded on arrival — so a scenario that
     * asserts none was sent reads it once the peer could have heard one, not when the sender's counter moved.
     */
    val blobCancels = CopyOnWriteArrayList<Pair<String, String>>()

    /** A `blobhave` that crossed one of this node's pipes: to whom, and the hashes it named (ADR 2026-10.6e5t). */
    data class BlobQuery(
        val to: String,
        val hashes: List<String>,
    )

    /** Every `blobhave` this node sent that reached its peer, in arrival order. */
    val blobQueries = CopyOnWriteArrayList<BlobQuery>()

    /** A `blobhas` that crossed one of this node's pipes: to whom, and each hash's state. */
    data class BlobAnswer(
        val to: String,
        val states: Map<String, Int>,
    )

    /** Every `blobhas` this node sent that reached its peer, in arrival order. */
    val blobAnswers = CopyOnWriteArrayList<BlobAnswer>()

    /** A `keyreq` that crossed: to whom, the profiles it asked for, and its post-quantum wants (ADR 2026-11.d97g). */
    data class KeyAsk(
        val to: String,
        val nodeIds: List<String>,
        val pq: List<PqWant>,
    )

    /**
     * Every `keyreq` this node sent that reached its peer, in arrival order, recorded on arrival as [blobAsks] is: whom a
     * post-quantum want was asked of, which `sent` cannot say (it names a frame's type, never its wants).
     */
    val keyAsks = CopyOnWriteArrayList<KeyAsk>()

    /**
     * The capabilities this node's link advertises to whoever it links with — its HELLO. Every build answers a holder
     * query, so it carries `CAP_BLOB_HAVE` unless the node plays one that predates it (`LabLimits.answersHolderQueries`).
     * Read when a link comes up, so set it before linking.
     */
    @Volatile
    var advertises: Long = 0L

    /** The plane a scenario declares a file from each peer would ride ([bulkRouteTo]); the lab has no Wi-Fi Aware. */
    val bulkRoutes = ConcurrentHashMap<String, BulkRoute>()

    /** Peers a scenario declares as linked on a slow (Coded) link ([slowLinkTo]). */
    val slowLinks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Peers a scenario declares as linked over a link near its floor ([liveLinkFading]). */
    val fadingLinks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** How many files a scenario declares this node is feeding ([feedingLoad]) — a `blobhas` answer's load. */
    @Volatile
    var feeding: Int = 0

    /**
     * A holder on a build that predates the resume (#116): whatever offset the ask named, it streams the whole file
     * with no offset in the header — what an older Android build or the iOS port before its companion change does.
     */
    @Volatile
    var ignoreOffsets = false

    /** A holder whose bytes are wrong (a bug, a bad disk): the first byte of every stream it sends is flipped. */
    @Volatile
    var corruptFiles = false

    /**
     * Every file this node sends crosses into the receiver's real `FileIntake`, as a phone's link does, rather than
     * being staged whole: the receiver's ceilings (the photo ceiling a profile photo's want sets, #234) then apply.
     */
    @Volatile
    var filesThroughIntake = false

    /**
     * A holder that misstates sizes: every `blobhas` item it answers as held carries this length instead of the real
     * one, as a modified client's answer could (#234). Null answers truthfully.
     */
    @Volatile
    var claimsHeldBytes: Long? = null

    /** Every frame this transport handed a peer, as `to type id` in send order — the diagnosis of "who served that". */
    val sent = CopyOnWriteArrayList<String>()

    /**
     * Every file this transport handed a peer, as `to kind key` in send order — the phone's `file …` log line,
     * the oracle for "one copy per (hash, link)" (#79). A held file is recorded when it is sent, not released. A
     * resume ends ` from <offset>` (#116), as the phone's line does, so an exact match still counts whole copies.
     */
    val files = CopyOnWriteArrayList<String>()

    /**
     * Whom this node advertised its custody digest to, in send order. A link-up pass sends it after the blob re-arm
     * and re-ask and after the profile push, so a scenario that re-links "as the 60 s re-offer would" waits on it to
     * know those have run. The key re-ask, the tick re-offer and the group-seed flush come after it: to know the
     * whole pass has run, wait on [awaitNeighborsHandled].
     */
    val digestsSent = CopyOnWriteArrayList<String>()

    /** Every write [crossings] skipped, as `to key via`: the second copy of a frame for one pipe, or an echo. */
    val dupSkipped = CopyOnWriteArrayList<String>()

    /**
     * This node's order of events, shared with its [LabCustodyGate.order] (`LabNode.boot` hands it the gate's): a
     * signed frame's write takes its number when [send] is called, before any lag, as the sender decided it, and a
     * custody keep when the store took the row. So a scenario can tell a keep between two writes of one frame from one
     * inside the same tick, which a step's slice of the logs cannot.
     */
    @Volatile
    var order: AtomicLong = AtomicLong()

    /** Every signed frame's write the link judged (crossed or skipped as a repeat, [dupSkipped]), numbered by [order]. */
    val writes = CopyOnWriteArrayList<LabWrite>()

    /**
     * One judged write: frame [id] toward the node whose id starts [to], numbered [seq] by [order], [skipped] when the link's
     * memo skipped it as a repeat. A lost or parked write is not one until it is judged; a held one is judged at its release.
     */
    class LabWrite(
        val seq: Long,
        val to: String,
        val id: String,
        val skipped: Boolean,
    )

    /**
     * How many writes of [key] (`FrameKey`) toward [nodeId] [crossings] has skipped, by either path, from the [since]th
     * entry of [dupSkipped] on (its size when a scenario took the mark).
     */
    fun skipsToward(
        nodeId: String,
        key: String,
        since: Int = 0,
    ): Int = dupSkipped.drop(since).count { it.startsWith("${nodeId.take(NODE_ID_CHARS)} $key ") }

    /**
     * One write per pipe per frame, either way, as `BluetoothMeshTransport` keeps it, and on the node's [clock], which
     * its router's seen window reads too. `LinkCrossings` holds a frame back only while the far end's router would drop
     * it as seen, so the two windows must lapse together. On a phone they are two clocks that run together (the memo's
     * `elapsedRealtime`, the router's wall clock); in the lab a calendar jump is time passing for both. On the wall
     * clock, which a jump does not move, a frame that crossed a live pipe could never cross it again past the window.
     * The memo stamps on this node's clock and the far router reads its own, so they lapse together only while the two
     * nodes' skews hold still: a `LabClock.skew` changed with links up needs a re-link before the jump.
     */
    private val crossings = LinkCrossings(clock = { clock() })

    /**
     * Links both ways so the two become neighbors, as a data path coming up does. With [publish] false the
     * pipes exist but neither side's `neighbors` moves yet — [publishNeighbors] does that — so a topology of
     * several links can come up at once (see [MeshLab.linkAll]). [lossy] is this side's [lossy] predicate from
     * the pipe's first frame on — set after the link, a frame the far end is already sending has a window.
     */
    fun connect(
        other: LabTransport,
        publish: Boolean = true,
        lossy: (WireEnvelope) -> Boolean = { false },
        arm: () -> Unit = {},
        // The link door's two directions, this side's toward [other] first ([MeshLab.doorLink], #313): every frame either
        // way then crosses the sockets the handshake registered. Null links with no door, as every lab link did before.
        doors: Pair<LabDoor.Crossing, LabDoor.Crossing>? = null,
        // Both directions' airtime ([LinkAir]), or null for a link that delivers as it sends, as every lab link did before.
        air: LinkAir? = null,
        // Whether the link proved both ends' node ids, as a phone's link between two builds that carry the link proof does
        // (ADR 2026-11.264w): what custody's carry ledger and memo read. False plays a link to a build older than the proof.
        proven: Boolean = true,
    ) {
        if (other.nodeId == nodeId) return
        requirePlaneReadable(other, air)
        val token = LabLinkToken(proven)
        val mine =
            Pipe(other, token).also {
                it.lossy = lossy
                it.door = doors?.first
                it.air = air
            }
        val theirs =
            Pipe(this, token).also {
                it.door = doors?.second
                it.air = air
            }
        // A replaced pipe's air is cut before the memos are forgotten below, as [disconnect] cuts it: an enqueue on the old
        // pipe after this either marked before the forget or finds it closed.
        pipes.put(other.nodeId, mine)?.let {
            cutAir(it)
            closeInbox(it)
        }
        other.pipes.put(nodeId, theirs)?.let {
            other.cutAir(it)
            closeInbox(it)
        }
        if (air != null) {
            startAirWriter(mine)
            other.startAirWriter(theirs)
        }
        // After the puts, as `BluetoothMeshTransport.registerLink` forgets after its `links.put`: a mark an old pipe's
        // reader or a send that picked the old pipe judged before them lands before this, never in the new pipe's memo.
        crossings.forget(other.nodeId)
        other.crossings.forget(nodeId)
        // The pipes exist and neither end lists the link yet — not in `neighbors.value`, not to a collector — so what
        // [arm] holds or streams is in place before anything can send over it (`MeshLab.link`).
        arm()
        // Both ends answer `neighbors.value` with the new link before either end's collectors run (see [current]).
        presentNeighbors()
        other.presentNeighbors()
        if (publish) {
            publishNeighbors()
            other.publishNeighbors()
        }
    }

    /**
     * This node's live link to [nodeId], the object it stamps on what that link delivers: a new one per [connect], as a
     * phone's plane makes a new link object per link-up (custody tells a relink from the same link by it).
     */
    override fun linkToken(nodeId: String): Any? = pipes[nodeId]?.link

    /** Whether this node's live link to [nodeId] proved both ends' ids ([LabLinkToken.proven]). */
    override fun linkProven(nodeId: String): Boolean = pipes[nodeId]?.link?.proven == true

    /** Whether [link] is one of this lab's sealed links ([LabLinkToken.sealed]): the lane a link signal takes (L-2-8). */
    override fun linkSealed(link: Any?): Boolean = (link as? LabLinkToken)?.sealed == true

    /** The lab's radio stands in for a phone's: a link signal crosses its sealed links (L-2-8), though its kind is `Other`. */
    override val phoneRadio: Boolean = true

    /**
     * The link a send to [nodeId] would go over, as the default reads it, but on the plane its air says ([LinkAir.plane]):
     * a simulator pipe on a Wi-Fi Aware data path is paced as Aware's, and on Bluetooth as Bluetooth's, re-read at each
     * round so a [setAir] onto another plane moves the pace with it. A link with no air, or an air naming no plane, reports
     * this transport's own kind, as before.
     */
    override fun carrier(nodeId: String): LinkCarrier? {
        val pipe = pipes[nodeId] ?: return null
        if (neighbors.value.none { it.nodeId == nodeId }) return null
        return LinkCarrier(pipe.air?.plane ?: kind, pipe.link, pipe.link.proven, outboundOf(pipe, nodeId))
    }

    /**
     * What [pipe] has accepted for [nodeId] and not delivered, as a plane reports it to custody ([LinkOutbound], the
     * custody-carry-policy contract's §2): on an air pipe the frames and the pending digest still queued or airing (a
     * file's bytes never); on a plain pipe, which delivers as it sends, what a [hold] parked. With [stackBelow], the
     * bytes the count handed down to the buffer below come off it, and with an estimate the pipe adds back its own
     * guess of that buffer, drained at the air's rate, which it then reports as the rate. [LinkOutbound.NOT_DRAINING]
     * once a cut closed the pipe. [LinkOutbound.fileMoving] while a file to or from the peer is queued or airing on the
     * link, or parked on it less than [FeedMeter.STALL_MS] ago by the node's clock (the blob plane's stall rule).
     */
    private fun outboundOf(
        pipe: Pipe,
        nodeId: String,
    ): LinkOutbound {
        val read = countedOutbound(pipe, nodeId)
        val stuck = pipe.stuckBytes
        if (stuck <= 0 || read.unwritten >= LinkOutbound.NOT_DRAINING) return read
        return LinkOutbound(read.unwritten + stuck, read.drainBytesPerSec, read.fileMoving)
    }

    private fun countedOutbound(
        pipe: Pipe,
        nodeId: String,
    ): LinkOutbound {
        val back = pipe.target.pipes[this.nodeId]
        val moving = filesMoving(pipe) || (back != null && pipe.target.filesMoving(back))
        // A held frame was accepted and not delivered, on either kind of pipe: it waits above any buffer below.
        val held = synchronized(pipe.held) { pipe.held.sumOf { wireBytes(it) } }
        val air = pipe.air ?: return LinkOutbound(held, fileMoving = moving)
        synchronized(pipe.airLock) {
            if (pipe.airClosed) return LinkOutbound(LinkOutbound.NOT_DRAINING)
            val queued =
                (pipe.airQueue + listOfNotNull(pipe.inHand)).sumOf { r ->
                    when {
                        r.file != null -> 0L
                        r.wire == null && r === pipe.inHand -> r.bytes
                        r.wire == null -> (pipe.pendingDigest?.sumOf { it.length + 1L } ?: 0L) + air.recordOverheadBytes
                        else -> r.bytes
                    }
                }
            val stack = pipe.stackBytes
            if (stack <= 0) return LinkOutbound(held + queued, fileMoving = moving)
            // Handed down so far: everything delivered, and the queue's head as deep as the buffer below.
            val below = minOf(stack, queued)
            val handedDown = pipe.deliveredFrameBytes + below
            val now = System.nanoTime()
            val sinceMs = if (pipe.estimateAtNanos == 0L) 0L else (now - pipe.estimateAtNanos).coerceAtLeast(0) / NANOS_PER_MS
            val drained = sinceMs * air.bytesPerSecond / MS_PER_S
            pipe.estimateBytes = (pipe.estimateBytes - drained).coerceAtLeast(0) + (handedDown - pipe.handedDownSeen).coerceAtLeast(0)
            pipe.estimateAtNanos = now
            pipe.handedDownSeen = maxOf(pipe.handedDownSeen, handedDown)
            val counted = held + queued - below
            if (!pipe.stackEstimated) return LinkOutbound(counted, fileMoving = moving)
            return LinkOutbound(counted + pipe.estimateBytes, drainBytesPerSec = air.bytesPerSecond, fileMoving = moving)
        }
    }

    // Whether a file on [pipe] (this transport's, toward its target) is queued or airing, or parked and not yet stalled.
    private fun filesMoving(pipe: Pipe): Boolean {
        if (pipe.air != null && synchronized(pipe.airLock) { (pipe.airQueue + listOfNotNull(pipe.inHand)).any { it.file != null } }) {
            return true
        }
        val parked = synchronized(pipe.heldFiles) { pipe.heldFiles.isNotEmpty() }
        return parked && clock() - pipe.filesParkedAt < FeedMeter.STALL_MS
    }

    private fun wireBytes(wire: WireEnvelope): Long = WireCodec.encodeWire(wire).size.toLong() + LinkAir.RECORD_HEADER_BYTES

    private val _outboundDrained =
        MutableSharedFlow<String>(extraBufferCapacity = DRAINED_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The peer's node id each time one of this node's pipes delivered a frame or a digest to it, or a [release] let held
     * frames through ([LinkOutbound]): what custody looks for its next round on. Never for a file, never from a cut.
     */
    override val outboundDrained: Flow<String> = _outboundDrained.asSharedFlow()

    // A link whose air names a plane ([LinkAir.plane]) reports that plane from [carrier] while this transport's own kind
    // stays `Other`. A composite asks `carries` of the child whose kind is the plane, which no lab child is, so custody
    // would read every such link as ended: refused behind a composite (a node with a board or a link plane).
    private fun requirePlaneReadable(
        other: LabTransport,
        air: LinkAir?,
    ) {
        require(air?.plane == null || !(handledDownstream || other.handledDownstream)) {
            "a ${air?.plane} air link to a node behind a composite: its carries() would never reach the radio ($nodeId–${other.nodeId})"
        }
    }

    /**
     * Has this node's link to [to] read [bytes] more unwritten than it holds from now on (0 lifts it), while it still
     * delivers what it is given: a link whose count is wedged, which custody must neither cut rounds into nor credit.
     */
    fun countStuck(
        to: LabTransport,
        bytes: Long,
    ) {
        pipe(to).stuckBytes = bytes
    }

    /**
     * Gives this node's link to [to] a buffer below its count, [bytes] deep: the head of the air queue that deep reads as
     * handed down, as `FramedLink` flushes into Bluetooth's stack, while the air still has to carry it. With [estimated]
     * the pipe reports its own estimate of that buffer, drained at the air's rate, as Bluetooth's plane does; without, it
     * reports only the count above, a plane that cannot see below. An air link only.
     */
    fun stackBelow(
        to: LabTransport,
        bytes: Long,
        estimated: Boolean = true,
    ) {
        val pipe = pipe(to)
        checkNotNull(pipe.air) { "$nodeId's link to ${to.nodeId} has no air: nothing waits below its count" }
        pipe.stackEstimated = estimated
        pipe.stackBytes = bytes
    }

    /** Whether [link] is still this node's link to [nodeId] on [kind]: the plane [carrier] reports for it now. */
    override fun carries(
        kind: TransportKind,
        nodeId: String,
        link: Any?,
    ): Boolean {
        val pipe = pipes[nodeId] ?: return false
        return kind == (pipe.air?.plane ?: this.kind) && neighbors.value.any { it.nodeId == nodeId } && pipe.link === link
    }

    /** Publishes the current link set as `neighbors`, which is what starts the profile push on the far side. */
    fun publishNeighbors() = refreshNeighbors()

    /**
     * Unlinks both ways (out of range). Held frames on that link are dropped, as a torn-down link drops them; a file
     * streaming across it either way is cut, and its receiver keeps what came — `FramedLink.close()` (#116).
     */
    fun disconnect(other: LabTransport) {
        val mine = pipes.remove(other.nodeId)
        val theirs = other.pipes.remove(nodeId)
        // Both directions' air is cut before either memo is forgotten: a mark either landed before the forget or nothing
        // was marked ([enqueueAir]), and no writer delivers once this returns ([deliverAir]).
        mine?.let(::cutAir)
        theirs?.let(other::cutAir)
        listOfNotNull(mine, theirs).forEach {
            cutStreams(it)
            it.door?.close()
            closeInbox(it)
        }
        crossings.forget(other.nodeId)
        other.crossings.forget(nodeId)
        presentNeighbors()
        other.presentNeighbors()
        refreshNeighbors()
        other.refreshNeighbors()
    }

    /** Unlinks from every peer and returns them, so a caller can wait for each to observe the departure. */
    fun disconnectAll(): List<LabTransport> = pipes.values.map { it.target }.onEach { disconnect(it) }

    /**
     * Suspends until every live collector of [neighbors] has been handed the link set as last published — so
     * a departure just published cannot be conflated away by a link the caller brings up next. Fails, rather
     * than waits forever, on a collector that never wakes.
     */
    suspend fun awaitNeighborsObserved() {
        val target = links.value.generation
        val seen = withTimeoutOrNull(MeshLab.AWAIT_MS) { while (handed.values.any { it < target }) delay(1) } != null
        check(seen) { "$nodeId: a neighbor collector never observed link publish #$target (${handed.values.sorted()})" }
    }

    /**
     * Suspends until every live collector of [neighbors] has *returned* from the link set as last published —
     * [awaitNeighborsObserved] proves the hand-off, this proves the body ran to its end. For this node's manager
     * that is every newcomer hook `MeshManager.watchNeighbors` runs on a link-up: the profile push, the digest, the
     * key and tick re-offers and, last, the group-seed flush, which sends a seed only once one exists.
     * [MeshLab.awaitAcquainted] waits here on every node it is given, so a scenario that mints a seed next finds the
     * link-up's own flush done (#201). Early behind a composite's `combine` (a node with a board), which re-publishes the
     * link set to the manager on a collector of its own; unlike [awaitInboundDrained], whose count moves at the router
     * there ([handledDownstream]).
     */
    suspend fun awaitNeighborsHandled() {
        val target = links.value.generation
        val done =
            withTimeoutOrNull(MeshLab.AWAIT_MS) {
                while (handed.keys.any { (handledLinks[it] ?: -1L) < target }) delay(1)
            } != null
        check(done) { "$nodeId: a neighbor collector never returned from link publish #$target (${handledLinks.values.sorted()})" }
    }

    /**
     * Suspends until this node's router has finished handling every frame it was handed ([inbound]):
     * `handleInbound` has returned, so `onDeliver`'s inline work is done — its custody row, and a DM's receipt
     * sealed on a link plane. Not what it launches: a relay fires 0–150 ms later, an escalated group or room
     * tick after `AckSync`'s debounce. [LabNode.restart] waits on it for every peer of the node going down, and
     * [MeshLab.unlink] for both ends, so a frame a node is still handling when the link dies is custodied before
     * the next link's digest exchange reads its store. Fails, rather than waits forever, on a collector that never finishes.
     */
    suspend fun awaitInboundDrained() {
        // On an air link a record still on its way counts too ([airInbound]): it is counted in, by [received], before it
        // stops counting as on the air, so the two never read empty together while one is in flight.
        val drained =
            withTimeoutOrNull(MeshLab.AWAIT_MS) {
                while (framesHandled.get() < framesIn.get() || airInbound.get() > 0) delay(1)
            } != null
        check(drained) {
            "$nodeId: the router never finished its inbound frames (${framesHandled.get()} of ${framesIn.get()}, " +
                "${airInbound.get()} still on the air)"
        }
    }

    /**
     * Suspends until every record this node had queued toward [to] when called has aired ([LinkAir]): what a scenario
     * waits on before it asserts at the far end, as a send there no longer means the far end has it. Not until the queue
     * is empty, which a busy link may never be. Fails on a link cut meanwhile: its records never air.
     */
    suspend fun awaitAirDrained(
        to: LabTransport,
        timeoutMs: Long = MeshLab.AWAIT_MS,
    ) {
        val pipe = pipe(to)
        checkNotNull(pipe.air) { "$nodeId's link to ${to.nodeId} has no air: it delivers as it sends" }
        val seq = synchronized(pipe.airLock) { pipe.enqueuedSeq }
        val pending = { synchronized(pipe.airLock) { !pipe.airClosed && pipe.airedSeq < seq } }
        val aired = withTimeoutOrNull(timeoutMs) { while (pending()) delay(1) } != null
        val cut = synchronized(pipe.airLock) { pipe.airClosed }
        check(aired && !cut) {
            "$nodeId: the link to ${to.nodeId} " + if (cut) "was cut before record #$seq aired" else "never aired record #$seq"
        }
    }

    /** Whether any of this node's links has airtime: the scripted helpers that cannot say what a cut does refuse it. */
    val hasAirLinks: Boolean get() = pipes.values.any { it.air != null }

    /** Whether this node's link to [other] has airtime. */
    fun airLinkTo(other: LabTransport): Boolean = pipes[other.nodeId]?.air != null

    /** The rate this node's records to [other] air at now ([setAir] may have moved it), or null for no air link. */
    fun airRateTo(other: LabTransport): Long? = pipes[other.nodeId]?.air?.bytesPerSecond

    /** Whether this node has a link to [other] now, with airtime or without. */
    fun linkedTo(other: LabTransport): Boolean = pipes.containsKey(other.nodeId)

    /**
     * Suspends until this node has answered every custody digest a peer advertised to it and every answer it opened has
     * ended (rounds go on the link's drain, the custody-carry-policy contract's §2, so the collector's return is only the
     * first): each reply's frames are sent, and a send returns once the far end holds the frame, so the far end's
     * [awaitInboundDrained] after this
     * means the exchange has landed, and custody has settled what it released: every round's credit (its hand-off and its
     * `written` stamp) is taken at the look after the link drains, not at the write, so a link event (a frame crossing, a
     * repeat skipped) is no proof custody is done with it, and a clock jumped before that look ages the hand-off out at the
     * jumped time. The memo's pending is written just after the hand-off leaves, outside custody's lock, so a read of the
     * ledger right after this can still race it. Not waited for while one of this node's pipes is held or counts stuck
     * bytes: a scenario's own stall, whose credits settle only once it lifts. The skip is node-wide: a scenario holding one
     * pipe settles its other links' credits itself, after the release. On an air link a digest still on the air is not
     * counted yet, nor is a reply's frame
     * delivered when it is sent: [MeshLab.awaitAcquainted]'s loop through [awaitInboundDrained] closes both. A digest
     * handed to a node whose manager is not collecting is never answered, and this fails on it rather than waits forever:
     * not for a node stopped or restarted since it booted.
     * [MeshLab.awaitAcquainted] waits here on every node it is given, so a link-up digest's reply is in before it returns.
     */
    suspend fun awaitDigestsAnswered() {
        val answered =
            withTimeoutOrNull(MeshLab.AWAIT_MS) { while (digestsAnswered.get() < digestsIn.get()) delay(1) } != null
        check(answered) { "$nodeId: the manager never answered its custody digests (${digestsAnswered.get()} of ${digestsIn.get()})" }
        // The collector cuts an answer's first round; the rest go on the link's drain, so the answer is sent once it ended.
        val ended = withTimeoutOrNull(MeshLab.AWAIT_MS) { while (answersLive()) delay(1) } != null
        check(ended) {
            "$nodeId: a custody answer it opened never ended within ${MeshLab.AWAIT_MS} ms: ${answersOpen()} " +
                "(a held pipe or a stalled link holding its rounds?)"
        }
        // A round's hand-off is appended before its release returns, so once the answers ended none is still to come.
        if (pipes.values.any { stalled(it) }) return
        val settled = withTimeoutOrNull(MeshLab.AWAIT_MS) { while (creditsWaiting() > 0) delay(1) } != null
        check(settled) {
            "$nodeId: ${creditsWaiting()} custody hand-offs still wait for their credit after ${MeshLab.AWAIT_MS} ms " +
                "(links: ${pipes.keys.joinToString { "${it.take(NODE_ID_CHARS)} ${outboundOf(pipes.getValue(it), it)}" }})"
        }
    }

    // A pipe the scenario stalled on purpose: held, or counting bytes that never drain.
    private fun stalled(pipe: Pipe): Boolean = synchronized(pipe.held) { pipe.holding } || pipe.stuckBytes > 0

    /**
     * Whether this node's custody still has an answer open to any lab node: set by [MeshLab.node] over the node's carry
     * ledger, read by [awaitDigestsAnswered]. None until set, as for a transport a test builds bare.
     */
    @Volatile
    internal var answersLive: () -> Boolean = { false }

    /** The answers still open, each `peer: plane` with what its link reads now: [awaitDigestsAnswered]'s failure says them. */
    @Volatile
    internal var answersOpen: () -> String = { "" }

    /**
     * How many of this node's custody rounds still wait for their credit (`ForwardSync.creditsWaiting`): set by
     * [MeshLab.node], read by [awaitDigestsAnswered]. None until set.
     */
    @Volatile
    internal var creditsWaiting: () -> Int = { 0 }

    /** From now on, frames this node sends [to] are parked instead of delivered — until [release]. */
    fun hold(to: LabTransport) {
        val pipe = pipe(to)
        synchronized(pipe.held) { pipe.holding = true }
    }

    /**
     * From now on, a frame this node sends [to] for which [drop] answers true is lost — not parked, not
     * delivered, recorded in [lost]. The default answers false, so `lossy(to)` restores a clean link. Judged
     * before [hold], so a held pipe still loses what it would have lost.
     */
    fun lossy(
        to: LabTransport,
        drop: (WireEnvelope) -> Boolean = { false },
    ) {
        pipe(to).lossy = drop
    }

    /**
     * Rewrites the next bytes this node's side of the door toward [to] writes, once ([LabDoor.Bytes.tamperNext]): the
     * hostile radio between two phones, for a scenario that flips a bit in a `SEALED` frame on a live link (#313).
     */
    fun tamperNext(
        to: LabTransport,
        rewrite: (ByteArray) -> ByteArray,
    ) {
        checkNotNull(pipe(to).door) { "$nodeId has no door toward ${to.nodeId}: link it with MeshLab.doorLink" }.raw.tamperNext = rewrite
    }

    /** What is parked for [to] right now, in send order — for a scenario that waits for a frame to be held. */
    fun held(to: LabTransport): List<WireEnvelope> = pipe(to).let { synchronized(it.held) { it.held.toList() } }

    /**
     * From now on, a file this node sends [to] is staged and parked with its header across — the receiver
     * sees it [arrivingFiles], the sender [fileInFlightTo] — until [releaseFiles]. The slow BLE transfer of
     * work item #79, made a state a scenario can hold a re-ask against.
     */
    fun holdFiles(to: LabTransport) {
        val pipe = pipe(to)
        synchronized(pipe.heldFiles) {
            pipe.holdingFiles = true
            pipe.streamUntil = null
            pipe.stacking = false
        }
    }

    /**
     * From now on, a file this node sends [to] parks fed but unseen until [releaseFiles]: the receiver does not see it
     * [arrivingFiles] and the sender no longer counts it [fileInFlightTo]. A holder whose feed outpaced the drain, so
     * that a whole photo sits in its Bluetooth stack behind the one streaming in, as a holder that cannot see its own
     * stack reads it (an older build, the iOS port). Arm [holdFiles] first, so something is arriving ahead of it, as
     * the stack has it (#121).
     */
    fun stackFiles(to: LabTransport) {
        val pipe = pipe(to)
        synchronized(pipe.heldFiles) {
            pipe.holdingFiles = true
            pipe.streamUntil = null
            pipe.stacking = true
        }
    }

    /**
     * From now on, a file this node sends [to] crosses into the receiver's real `FileIntake` until the receiver holds
     * [untilBytes] of the blob — its header and those bytes across — and parks there: the receiver reports it
     * arriving with that count, the sender in flight, until [releaseFiles] lands the rest or [disconnect] cuts it
     * (the receiver then keeps the prefix, as a phone does when a link drops mid-transfer, #116). Arm it before the
     * link publishes (`MeshLab.link`'s `arm`) when the send is a link-up's re-ask.
     */
    fun streamFiles(
        to: LabTransport,
        untilBytes: Long,
    ) {
        val pipe = pipe(to)
        synchronized(pipe.heldFiles) {
            pipe.holdingFiles = true
            pipe.streamUntil = untilBytes
            pipe.stacking = false
        }
    }

    /**
     * Loses everything parked for [to] without landing it and stops holding files, the link staying up: bytes the link
     * took and never delivered — a stack that lost them, a stream the receiver discarded (#258). Neither end reports the
     * file afterwards, as with a torn-down link, but the pipe is not torn down. Only a whole or stacked park
     * ([holdFiles], [stackFiles]); a streamed one is [disconnect]'s to cut.
     */
    fun dropFiles(to: LabTransport) {
        val pipe = pipe(to)
        val lost =
            synchronized(pipe.heldFiles) {
                pipe.heldFiles.toList().also {
                    check(it.none { held -> held is HeldFile.Streaming }) { "dropFiles cuts no streamed park" }
                    pipe.heldFiles.clear()
                    pipe.holdingFiles = false
                    pipe.streamUntil = null
                    pipe.stacking = false
                }
            }
        lost.forEach { held ->
            when (held) {
                is HeldFile.Whole -> File(held.file.path).delete()
                is HeldFile.Stacked -> File(held.file.path).delete()
                is HeldFile.Streaming -> Unit
            }
        }
    }

    /** The keys of the files parked for [to] right now, in send order. */
    fun heldFiles(to: LabTransport): List<String> = pipe(to).let { synchronized(it.heldFiles) { it.heldFiles.map { f -> f.key } } }

    /** Lands everything parked for [to] and stops holding files (frames held by [hold] are untouched). */
    suspend fun releaseFiles(to: LabTransport) {
        val pipe = pipe(to)
        // Closed until what parked has landed, as [release] keeps it: a file sent meanwhile lands after the batch.
        while (true) {
            val batch =
                synchronized(pipe.heldFiles) {
                    pipe.heldFiles.toList().also {
                        // Landing before they stop being parked, in the lock a reader takes: never in neither (#138).
                        it.forEach { held -> pipe.target.markLanding(nodeId, held.key, held.arriving ?: ArrivingFile(held.key, 0, null)) }
                        pipe.heldFiles.clear()
                        if (it.isEmpty()) {
                            pipe.holdingFiles = false
                            pipe.streamUntil = null
                            pipe.stacking = false
                        }
                    }
                }
            if (batch.isEmpty()) return
            batch.forEach { held ->
                val file =
                    when (held) {
                        is HeldFile.Whole -> held.file
                        is HeldFile.Stacked -> held.file
                        is HeldFile.Streaming -> held.stream.land()
                    }
                if (file == null) pipe.target.fileTaken(nodeId, held.key) else deliverFile(pipe.target, file)
            }
        }
    }

    /**
     * What every linked sender has parked toward this node: the headers are in, the bytes are not — or, for a
     * streamed file, some of them are, and the receiver's intake says how many.
     */
    override fun arrivingFiles(): Map<String, ArrivingFile> =
        (
            pipes.values.flatMap { link ->
                link.target.pipes[nodeId]
                    ?.let { toMe -> synchronized(toMe.heldFiles) { toMe.heldFiles.mapNotNull { it.arriving } } }
                    .orEmpty()
            } + landing.values // parked, then landing: the order a file moves in, read so it is never in neither
        ).furthestByKey()

    override fun fileTaken(
        fromNodeId: String,
        key: String,
    ) {
        landing.remove("$fromNodeId|$key")
    }

    override fun bulkRouteTo(nodeId: String): BulkRoute = bulkRoutes[nodeId] ?: BulkRoute.None

    /**
     * Recorded, and nothing armed: the lab has no on-demand plane to raise. The exchange arms only toward a holder whose
     * route is [BulkRoute.Reachable], so with no [bulkRoutes] declared every entry is a delivery's or the tap's — or a
     * live call's hold, which defaults to this (`MeshTransport.holdLink`).
     */
    override fun expectBulkTransfer(nodeId: String): Boolean {
        bulkArmed += nodeId
        return false
    }

    override fun slowLinkTo(nodeId: String): Boolean = nodeId in slowLinks

    override fun liveLinkFading(nodeId: String): Boolean = nodeId in fadingLinks

    override fun feedingLoad(nodeId: String): Int = feeding

    /** A linked sender's file streaming in to this node: one parked toward us with its header across. */
    override fun fileArrivingFrom(nodeId: String): Boolean {
        val toMe = pipes[nodeId]?.target?.pipes?.get(this.nodeId) ?: return false
        return synchronized(toMe.heldFiles) { toMe.heldFiles.any { it.arriving != null } } ||
            synchronized(toMe.airLock) { toMe.inHand?.file != null }
    }

    /** Queued on the link: a file parked toward [nodeId] under [key]. An unheld lab file lands at once. */
    override fun fileInFlightTo(
        nodeId: String,
        key: String,
    ): Boolean =
        pipes[nodeId]?.let { p ->
            "$nodeId|$key" in armedFiles ||
                synchronized(p.heldFiles) { p.heldFiles.any { it.key == key && it.inFlight } } ||
                synchronized(p.airLock) { (p.airQueue + listOfNotNull(p.inHand)).any { it.file?.key == key } }
        } ?: false

    /**
     * The lab's clock, for [crossings]' window and for how long a held pipe's feed has gone unfed ([fileFeed]); [MeshLab]
     * sets the node's.
     */
    var clock: () -> Long = System::currentTimeMillis

    /**
     * How long the head of a held pipe reads as a live feed once someone first looked at it ([fileFeed]), before it
     * counts as stalled: a held pipe is a feed whose receiver reports nothing (ADR 2026-10.nsr7). [MeshLab] sets it
     * from `LabLimits.feedStallMs`.
     */
    var feedStallMs: Long = MeshLab.FEED_STALL_MS

    /**
     * How many frames this node's router queues, handed over and not yet handled, or null for no bound ([MeshLab] sets it
     * from `LabLimits.inboundSlots`, before any link). With a bound the node is the Bluetooth plane as shipped (#331, ADR
     * 2026-11.43f7): a frame a pipe carries waits on that pipe for a slot, behind the pipe's earlier frames, as a link's
     * reader waits for room, and is marked crossed on this end only once the router's queue holds it and only while its
     * pipe is still up. A send never waits for it: the pipe takes the frame as `FramedLink.send` does. A page has a lane of
     * its own (`BleInbound.PAGE_SLOTS`), never one a waiting pipe could take: it finds room there at once or is dropped
     * ([inboundRefused]), as a scan callback cannot wait.
     */
    @Volatile
    var inboundSlots: Int? = null
        set(value) {
            field = value
            slots = value?.let { Semaphore(it) }
            pageSlots = value?.let { Semaphore(BleInbound.PAGE_SLOTS) }
        }

    // [inboundSlots] as permits: taken by a frame as it is handed to the router, given back as the router finishes it
    // ([handledOne]). Fair, so the pipes waiting take them in the order they began to wait, as a `MutableSharedFlow`
    // resumes its waiting emitters.
    @Volatile
    private var slots: Semaphore? = null

    // The pages' lane, as the plane's `BleInbound` keeps one: a pipe waiting on [slots] never shuts a page out.
    @Volatile
    private var pageSlots: Semaphore? = null

    // On the scope's threads: each pipe's reader, waiting for a slot.
    private val readers = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** This node's radio, shared by its air links both ways ([NodeAir]); [MeshLab] sets it from `LabLimits.nodeAirBytesPerSecond`. */
    @Volatile
    var nodeAir: NodeAir? = null

    /** What this node's air links aired, cut and refused on the way out ([LinkAir]). */
    val aired = AirStats()

    /**
     * Told of every record this node's air links deliver, under the sending pipe's air lock, just before the far end has it
     * ([AiredRecord]): whatever the receiver does with the record happens after its listeners ran. A listener only notes
     * it, a queue append: it never suspends, blocks, throws or calls back into the lab. A record a cut took, or one the
     * door refused, is never told.
     */
    val airTaps = CopyOnWriteArrayList<(AiredRecord) -> Unit>()

    private fun tap(record: () -> AiredRecord) {
        if (airTaps.isEmpty()) return
        val r = record()
        airTaps.forEach { it(r) }
    }

    // Records on air links toward this node, queued or airing and not yet delivered or cut: [awaitInboundDrained] waits
    // them out. Moved only under the sending pipe's air lock.
    private val airInbound = AtomicLong()

    /** Records on air links toward this node right now, queued or airing. */
    val airInboundNow: Long get() = airInbound.get()

    /** The ids of every custody digest an air link delivered to this node, in arrival order: one per digest that aired. */
    val airDigestsIn = CopyOnWriteArrayList<List<String>>()

    // On the scope's threads: each air pipe's writer, ended at [detach].
    private val airScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val refused = AtomicLong()
    private val refusedIds = ConcurrentHashMap<String, Int>()
    private val waited = AtomicLong()
    private val held = AtomicLong()

    /** Pages this node dropped because the pages' lane was full. A link frame is never dropped: it waits. */
    val inboundRefused: Long get() = refused.get()

    /** How many copies of the frame [id] this node dropped because the pages' lane was full. */
    fun inboundRefused(id: String): Int = refusedIds[id] ?: 0

    /**
     * How many times a pipe's reader found every one of this node's [inboundSlots] taken and waited for one. A reader takes
     * one frame at a time, so the frames behind it wait in its inbox and are not counted here: [inboundHeld] counts those.
     */
    val inboundWaited: Long get() = waited.get()

    /** Link frames that crossed a pipe to this node and are not yet handed to its router: what the readers hold now. */
    val inboundHeld: Long get() = held.get()

    // When each held head was first read as a feed: its stall window counts from there. By identity, under itself.
    private val feedSeenAt = java.util.IdentityHashMap<Any, Long>()

    /**
     * Fed on a shared-budget link: the first file parked toward [nodeId] that its sender still feeds is [key]'s, on a
     * pipe the scenario has not declared Wi-Fi Aware ([bulkRoutes]) or Coded ([slowLinks]) — the Bluetooth link a phone
     * splits its pace over (ADR 2026-10.g24x). A link feeds one file at a time, so a copy parked behind another is
     * queued, not fed, as `FramedLink.feed` reads it. No ETA (the lab has no rates), and live until [feedStallMs] after
     * it was first read: nothing reports its progress.
     */
    override fun fileFeed(
        nodeId: String,
        key: String,
    ): FileFeed? {
        if (bulkRouteTo(nodeId) == BulkRoute.Linked || slowLinkTo(nodeId)) return null
        val p = pipes[nodeId] ?: return null
        val head = synchronized(p.heldFiles) { p.heldFiles.firstOrNull { it.inFlight } } ?: return null
        if (head.key != key) return null
        val seen = synchronized(feedSeenAt) { feedSeenAt.getOrPut(head) { clock() } }
        return FileFeed(etaMs = null, live = clock() - seen < feedStallMs)
    }

    /**
     * Delivers everything parked for [to], in the order [reorder] returns (default: as sent), and stops holding
     * — unless [keepHolding], which parks what the far side sends back in answer to the batch as well. A
     * scenario that calls `release` and then `hold` again has a gap between the two in which a delivered frame's
     * whole answer can cross (a key request and the served key, on one slow core: `RestartLabTest` found the
     * key it meant to strand already delivered). Returns the batch as ordered, for a scenario that wants to
     * assert on the frames themselves.
     *
     * The pipe stays closed while the batch is delivered: a frame this node sends meanwhile parks behind it,
     * and is delivered after it, in send order, before the pipe opens — a pipe delivers in order, releases
     * included, so nothing sent during a release can overtake the batch (or undo a [reorder]).
     */
    suspend fun release(
        to: LabTransport,
        keepHolding: Boolean = false,
        reorder: (List<WireEnvelope>) -> List<WireEnvelope> = { it },
    ): List<WireEnvelope> {
        val pipe = pipe(to)
        val ordered = reorder(takeHeld(pipe, open = false))
        deliverHeld(pipe, ordered)
        if (keepHolding) return ordered
        while (true) {
            val more = takeHeld(pipe, open = true)
            if (more.isEmpty()) return ordered
            deliverHeld(pipe, more)
        }
    }

    /**
     * Delivers the first [count] frames parked for [to], in send order, and keeps holding the rest and whatever
     * parks meanwhile — for a scenario that read [held] and must let through exactly what it read, never a frame
     * that parked after the read. Returns the frames delivered.
     */
    suspend fun releaseFirst(
        to: LabTransport,
        count: Int,
    ): List<WireEnvelope> {
        val pipe = pipe(to)
        val first =
            synchronized(pipe.held) {
                val n = minOf(count, pipe.held.size)
                pipe.held.take(n).also { repeat(n) { pipe.held.removeAt(0) } }
            }
        deliverHeld(pipe, first)
        return first
    }

    /**
     * Delivers the frames parked for [to] that [pick] answers true for, in send order, and keeps holding the rest and
     * whatever parks meanwhile — for a scenario that lets one kind of frame overtake another (a group's frame ahead of
     * the seed it needs) and must neither drop the frames it passed over nor open the pipe. Returns the frames delivered.
     */
    suspend fun releaseWhere(
        to: LabTransport,
        pick: (WireEnvelope) -> Boolean,
    ): List<WireEnvelope> {
        val pipe = pipe(to)
        val picked =
            synchronized(pipe.held) {
                pipe.held.filter(pick).also { taken -> pipe.held.removeAll { held -> taken.any { it === held } } }
            }
        deliverHeld(pipe, picked)
        return picked
    }

    /** Takes what is parked; with [open], an empty take also stops holding, under the same lock. */
    private fun takeHeld(
        pipe: Pipe,
        open: Boolean,
    ): List<WireEnvelope> =
        synchronized(pipe.held) {
            pipe.held.toList().also {
                pipe.held.clear()
                if (open && it.isEmpty()) pipe.holding = false
            }
        }

    private suspend fun deliverHeld(
        pipe: Pipe,
        frames: List<WireEnvelope>,
    ) {
        // Two held copies of one frame (the flood's and the fast path's) are one write here, as on the phone.
        frames.forEach { held ->
            when {
                // Queued as the release sends it, and judged by the memo there, as a held frame always is.
                pipe.air != null -> {
                    enqueueAir(pipe, held, FrameKey.ofSigned(held), VIA_LINK)
                }

                !doorGone(pipe) && crosses(pipe, FrameKey.ofSigned(held), VIA_LINK, held) -> {
                    throughDoor(pipe, held)?.let { pipe.target.deliver(pipe, this, it, VIA_LINK) }
                }
            }
        }
        // A plain pipe's release is its delivery: what was held for the peer has gone, so custody may look again.
        if (pipe.air == null && frames.isNotEmpty()) _outboundDrained.tryEmit(pipe.target.nodeId)
    }

    /**
     * Whether the node's manager is collecting [inbound], [incomingFiles] and [incomingDigests] yet. Each is a
     * [MutableSharedFlow] with no replay that drops what is emitted before its collector subscribes, and each
     * collector is its own `launch` on the session dispatcher (`MeshManager.start` subscribes the files and
     * digests after the profile seed) — so a link brought up too early loses the profile push, a peer's first
     * digest (nothing re-offers it for 60 s) or a first-contact avatar. [MeshLab.node] waits on this.
     */
    val collecting: Boolean
        get() =
            _inbound.subscriptionCount.value > 0 &&
                _incomingFiles.subscriptionCount.value > 0 &&
                _incomingDigests.subscriptionCount.value > 0

    override fun start() = Unit

    override fun stop() = Unit

    override fun heal() = Unit

    /**
     * Every own presence key the manager handed this radio, in order, nulls included (ADR 2026-11.xp6d, step 5b): the
     * key a Bluetooth plane would derive its tags from. Recorded only when this transport is the manager's own; a node
     * whose radio sits in a composite (a board or a link plane beside it) records nothing, as the composite hands the key
     * to the Bluetooth plane alone.
     */
    val ownKeysHanded = CopyOnWriteArrayList<OwnPresenceKey?>()

    /** The manager's `TAG_NEXT` predicate, as the Bluetooth plane would hold it. */
    @Volatile
    private var tagNext: ((String) -> Boolean)? = null

    /** The ids [tagNextAtHandOff] asks the predicate about at each key handed, as a send right after it would. */
    @Volatile
    var tagNextProbe: Set<String> = emptySet()

    /** Each key handed with the predicate's answer for each [tagNextProbe] id, read in the same call: no hop between. */
    val tagNextAtHandOff = CopyOnWriteArrayList<Pair<OwnPresenceKey?, Map<String, Boolean>>>()

    /**
     * Every listing of the direct contacts' presence keys the manager handed this radio, in order: what a Bluetooth plane
     * would build its expected tags from (ADR 2026-11.xp6d's key feed). A composite forwards it to every child, so this
     * records on any node.
     */
    val presenceKeysHanded = CopyOnWriteArrayList<Map<String, List<ByteArray>>>()

    override fun onPresenceKeys(keys: Map<String, List<ByteArray>>) {
        presenceKeysHanded += keys
    }

    override fun onTagNextRecipients(hears: (nodeId: String) -> Boolean) {
        tagNext = hears
    }

    override fun onOwnPresenceKey(key: OwnPresenceKey?) {
        ownKeysHanded += key
        val hears = tagNext
        tagNextAtHandOff += key to tagNextProbe.associateWith { hears?.invoke(it) == true }
    }

    override suspend fun send(
        wire: WireEnvelope,
        to: Peer?,
    ) {
        // One lag before the pipes are read, none between them: a phone's `send` never suspends mid-flood, so a
        // cancelled caller cannot leave half the links served, and a pipe torn down during the lag is not written.
        val at = order.incrementAndGet()
        chaos?.jitter()
        val out = claimsHeldBytes?.let { misstated(wire, it) } ?: wire
        val targets = if (to == null) pipes.values.toList() else listOfNotNull(pipes[to.nodeId])
        val key = FrameKey.ofSigned(out)
        targets.forEach { pipe -> write(pipe, out, key, at) }
        // The far end has the frame (an air link has queued it); the sender's own bookkeeping after `send` returns may come
        // late.
        chaos?.jitter()
    }

    /**
     * Sends [frames] to [to] back to back, as a custody reply's frames reach a link's queue: one lag ahead of the lot
     * where [send] draws one on each side of every frame, for a scenario whose subject is how many frames wait at the
     * far end and not how they interleave. Each frame meets the pipe as a [send]'s does (lost, parked, or skipped as
     * a second crossing), in order, and the call returns once the far end has the last. A link that goes down on
     * the way takes the rest with it.
     */
    suspend fun sendBurst(
        to: LabTransport,
        frames: List<WireEnvelope>,
    ) {
        pipe(to) // linked at all: a burst to nobody is the scenario's mistake
        chaos?.jitter()
        for (frame in frames) {
            val pipe = pipes[to.nodeId] ?: return
            write(pipe, frame, FrameKey.ofSigned(frame))
        }
    }

    // One frame onto one pipe: lost, parked, skipped as a second crossing, or handed to the far end.
    private suspend fun write(
        pipe: Pipe,
        out: WireEnvelope,
        key: String?,
        at: Long = order.incrementAndGet(),
    ) {
        when {
            pipe.lossy(out) -> {
                lost += out
            }

            // A held frame is judged by the memo at [release], not here.
            pipe.park(out) -> {}

            pipe.air != null -> {
                enqueueAir(pipe, out, key, VIA_LINK, at)
            }

            doorGone(pipe) -> {}

            !crosses(pipe, key, VIA_LINK, out, at) -> {}

            else -> {
                throughDoor(pipe, out)?.let { pipe.target.deliver(pipe, this, it, VIA_LINK) }
                // Delivered as it was sent: nothing waits on this link for the peer, so custody may look again.
                _outboundDrained.tryEmit(pipe.target.nodeId)
            }
        }
    }

    /**
     * A door link already down — failed, or replaced since the caller read [pipes]: its frame is lost before the memo, so
     * the key never lands in the memo of a newer link to the same node (a phone's dead `FramedLink` touches no new one).
     */
    private fun doorGone(pipe: Pipe): Boolean {
        val door = pipe.door ?: return false
        return door.broken || pipes[pipe.target.nodeId] !== pipe
    }

    /**
     * [wire] as the far end read it off the link's door ([LabDoor.Crossing]), or [wire] itself on a link with none. Null
     * when the door failed under it — a frame that would not open, a record no seal carries: the link is down from here,
     * as `FramedLink`'s reader ends it, and the frame is lost with it.
     */
    private fun throughDoor(
        pipe: Pipe,
        wire: WireEnvelope,
    ): WireEnvelope? {
        val door = pipe.door ?: return wire
        return door.cross(wire) ?: run {
            if (pipes[pipe.target.nodeId] === pipe) disconnect(pipe.target)
            null
        }
    }

    /**
     * The phone's `writeOnce`: true when [key] is new to this pipe (write it), false when it already crossed
     * either way (skip it, recorded in [dupSkipped]). Judged after `lossy`, which models a radio that lost the
     * packet rather than a link that took it, and after `hold`: a held frame is judged when [release] delivers
     * it, because a scenario may drop it from the batch (the air lost it too) and a frame the far end never
     * got must not count as crossed — the served key `KeyExchangeLabTest` waits for is the same signed bytes
     * as the profile the hold swallowed. An unsigned frame (null key) always crosses, as on the phone.
     */
    private fun crosses(
        pipe: Pipe,
        key: String?,
        via: String,
        wire: WireEnvelope,
        at: Long = order.incrementAndGet(),
    ): Boolean {
        if (key == null) return true
        val first = crossings.firstCrossing(pipe.target.nodeId, key)
        WireCodec.decodeEnvelope(wire.signed)?.let { e -> writes += LabWrite(at, pipe.target.nodeId.take(NODE_ID_CHARS), e.id, !first) }
        if (first) return true
        dupSkipped += "${pipe.target.nodeId.take(NODE_ID_CHARS)} $key via=$via"
        return false
    }

    /**
     * The fan-out arm of the fast path, routed here only while [pages] makes this a fast plane: the real
     * `BleFastRoutePolicy.fanout` — the link copy to every linked peer over its pipe (held and lost as the
     * flood is, one stream), plus a page when another member is in range. Non-suspending like
     * `FramedLink.send`: the far end's queue has no bound, so the frame is never refused.
     */
    override fun fastFanout(wire: WireEnvelope) {
        val pages = pages ?: return
        val env = WireCodec.decodeEnvelope(wire.signed) ?: return
        val route = BleFastRoutePolicy.fanout(env, pipes.keys.toSet(), sideAvailable = pages.others(this).isNotEmpty())
        val key = FrameKey.of(wire, env)
        route.linkTargets.forEach { pipes[it]?.let { pipe -> offer(pipe, wire, key) } }
        if (route.side != null) pages.air(this, wire, env)
    }

    /** The targeted arm: the linked addressee over its pipe, never a page (`BleFastRoutePolicy.send`). */
    override fun fastSend(
        wire: WireEnvelope,
        to: Peer,
    ) {
        if (pages == null) return
        val key = FrameKey.ofSigned(wire)
        BleFastRoutePolicy.send(to.nodeId, pipes.keys.toSet()).linkTargets.forEach { pipes[it]?.let { pipe -> offer(pipe, wire, key) } }
    }

    /** [send]'s pipe discipline for a non-suspending caller — the fast path's link copy. */
    private fun offer(
        pipe: Pipe,
        wire: WireEnvelope,
        key: String?,
    ) {
        chaos?.stall()
        when {
            pipe.lossy(wire) -> lost += wire

            // A held frame is judged by the memo at [release], not here.
            pipe.park(wire) -> Unit

            pipe.air != null -> enqueueAir(pipe, wire, key, VIA_FAST)

            doorGone(pipe) -> Unit

            !crosses(pipe, key, VIA_FAST, wire) -> Unit

            else -> throughDoor(pipe, wire)?.let { pipe.target.deliverNow(pipe, this, it, VIA_FAST) }
        }
    }

    /**
     * A page from [LabPages] landed on this node's scanner: it enters where a link frame does, from the
     * frame's author (a page carries no hop identity), and our own frame paged back by a neighbor is
     * dropped — `BluetoothMeshTransport`'s side listener, line for line.
     */
    internal fun hearPage(
        wire: WireEnvelope,
        env: RelayEnvelope,
    ) {
        if (env.senderId == nodeId) return // OWN_ECHO
        heardOnPages += "${env.type} ${env.id} ${env.senderId.take(NODE_ID_CHARS)}"
        framesIn.incrementAndGet()
        // A page takes a slot in its own lane or is dropped: nothing waits, and a pipe waiting for a link slot takes none.
        if (pageSlots?.tryAcquire() == false) return refuse(env.id)
        emitNow(InboundFrame(wire, env, env.senderId))
    }

    override suspend fun sendFile(
        file: File,
        to: Peer,
        meta: FileMeta,
    ): Boolean {
        chaos?.jitter()
        val pipe = pipes[to.nodeId] ?: return false
        val target = pipe.target
        // As `FramedLink.streamFile` reads it: a resume up to the whole length, anything else a whole file — and an
        // older holder's whole file whatever the ask said (#116).
        val offset = if (ignoreOffsets) 0L else meta.offset.takeIf { it in 1..file.length() } ?: 0L
        val line = "${to.nodeId} ${meta.kind.wire} ${meta.key}" + if (offset > 0) " from $offset" else ""
        val viaIntake = corruptFiles || filesThroughIntake
        if (offset > 0 || viaIntake || streams(pipe)) return sendThroughIntake(pipe, file, meta, offset, line)
        files += line
        // The receiver ingests and then deletes the staged copy; it must be the receiver's own copy.
        val staged = File(target.stagingDir.apply { mkdirs() }, "${meta.key}-${UUID.randomUUID()}")
        file.copyTo(staged, overwrite = true)
        val received = ReceivedFile(nodeId, staged.absolutePath, meta.kind, meta.key, meta.mime)
        if (arms(pipe, to.nodeId, staged.length(), meta)) return armFile(to.nodeId, received, meta)
        return land(pipe, received)
    }

    // Whether a file to [peer] waits for the fast plane first ([armFile]): on an air link the fast plane sees [peer] on
    // but holds no link to, a fast-only copy whatever its size, else one of `BULK_MIN_BYTES` or more, as the composite arms.
    private fun arms(
        pipe: Pipe,
        peer: String,
        bytes: Long,
        meta: FileMeta,
    ): Boolean =
        pipe.air != null &&
            bulkRoutes[peer] == BulkRoute.Reachable &&
            (meta.fastOnly || bytes >= CompositeMeshTransport.BULK_MIN_BYTES)

    // [received] over [pipe] as a pipe takes a file: parked on a held pipe, queued on an air link, else delivered at once.
    private suspend fun land(
        pipe: Pipe,
        received: ReceivedFile,
    ): Boolean {
        if (pipe.parkFile(received)) {
            pipe.filesParkedAt = clock()
            return true
        }
        if (pipe.air != null) return enqueueFile(pipe, received)
        deliverFile(pipe.target, received)
        chaos?.jitter()
        return true
    }

    /**
     * A large attachment toward a peer the fast plane sees but holds no link to, as `CompositeMeshTransport.sendFile` arms
     * one: the send returns at once, and a waiter gives the fast link up to [CompositeMeshTransport.BULK_GRACE_MS] to come
     * up ([bulkRoutes] reads [BulkRoute.Linked]) before it lands the file over whatever link toward [peer] is up then
     * ([land]). A fast-only copy whose fast link never came is dropped instead and [FileMeta.onDropped] told, as
     * `CompositeMeshTransport.awaitPlaneThenSend` drops it; so is any copy with no link left, and the receiver asks again.
     * The file counts as in flight from the arm until it is queued or dropped ([fileInFlightTo]), and as on the air toward
     * the receiver ([awaitInboundDrained]); a waiter cancelled by [detach] drops it too, so no arm outlives it.
     */
    private fun armFile(
        peer: String,
        received: ReceivedFile,
        meta: FileMeta,
    ): Boolean {
        val armed = "$peer|${received.key}"
        val target = pipes[peer]?.target
        armedFiles += armed
        bulkArmed += peer
        target?.airInbound?.incrementAndGet()
        airScope.launch {
            var landed = false
            try {
                withTimeoutOrNull(CompositeMeshTransport.BULK_GRACE_MS) {
                    while (bulkRoutes[peer] == BulkRoute.Reachable && pipes[peer] != null) delay(ARM_POLL_MS)
                }
                val pipe = pipes[peer]
                val fastCame = bulkRoutes[peer] == BulkRoute.Linked
                landed = pipe != null && (fastCame || !meta.fastOnly) && land(pipe, received)
            } finally {
                armedFiles -= armed
                target?.airInbound?.decrementAndGet()
                if (!landed) {
                    File(received.path).delete()
                    if (meta.fastOnly) meta.onDropped?.invoke()
                }
            }
        }
        return true
    }

    // Large attachments waiting for the fast link ([armFile]), as `peer|key`.
    private val armedFiles: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Changes the airtime of the link to [other], both ways, while it stays up: a radio moving the link onto another plane
     * (Wi-Fi Aware coming up beside Bluetooth, or going away). A record already airing keeps its slot; the next is aired at
     * [air]. A link with no airtime, or none at all, is left as it is.
     */
    fun setAir(
        other: LabTransport,
        air: LinkAir,
    ) {
        requirePlaneReadable(other, air)
        for (pipe in listOfNotNull(pipes[other.nodeId], other.pipes[nodeId])) {
            synchronized(pipe.airLock) { if (pipe.air != null && !pipe.airClosed) pipe.air = air }
            pipe.airWake.trySend(Unit)
        }
    }

    /**
     * [received] onto [pipe]'s air queue, behind every record already on it, as `FramedLink.streamFile` writes a file into
     * the link's one stream: its bytes air at the link's rate and its share of both radios, and the receiver's stack has it
     * whole once they have. Refused on a pipe already down, its staged copy deleted.
     */
    private fun enqueueFile(
        pipe: Pipe,
        received: ReceivedFile,
    ): Boolean {
        val air = checkNotNull(pipe.air)
        val staged = File(received.path)
        val bytes = staged.length() + air.recordOverheadBytes
        synchronized(pipe.airLock) {
            if (!airOpen(pipe)) {
                aired.refused.incrementAndGet()
                staged.delete()
                return false
            }
            pipe.airQueue.addLast(AirRecord(null, VIA_FILE, ++pipe.enqueuedSeq, System.nanoTime(), bytes, file = received))
            noteQueued(pipe, bytes)
        }
        pipe.airWake.trySend(Unit)
        return true
    }

    /** [wire] with every held item of a `blobhas` claiming [bytes] ([claimsHeldBytes]); any other frame as it is. */
    private fun misstated(
        wire: WireEnvelope,
        bytes: Long,
    ): WireEnvelope? {
        val env = WireCodec.decodeEnvelope(wire.signed)?.takeIf { it.type == FrameType.BLOB_HAS } ?: return null
        val answer = WireCodec.decodePayload<BlobHasContent>(env.payload) ?: return null
        val items = answer.items.map { if (it.size != null) it.copy(size = bytes) else it }
        val payload = WireCodec.encodePayload(answer.copy(items = items))
        val signed =
            WireCodec.encodeEnvelope(
                RelayEnvelope(env.type, env.id, env.senderId, env.sentAt, env.recipientId, env.group, payload),
            )
        return WireEnvelope(relay = wire.relay, sig = wire.sig, signed = signed)
    }

    private fun streams(pipe: Pipe): Boolean = synchronized(pipe.heldFiles) { pipe.holdingFiles && pipe.streamUntil != null }

    /**
     * A resume, a holder's wrong bytes or a streamed hold: the bytes cross into the receiver's real `FileIntake`,
     * which splices a resume onto its kept prefix exactly as a phone's link does. A streamed hold parks after its
     * mark; anything else lands (or parks whole, under a plain hold) once its end is in.
     */
    private suspend fun sendThroughIntake(
        pipe: Pipe,
        file: File,
        meta: FileMeta,
        offset: Long,
        // The `files` line, recorded only once the send is committed: a pipe torn down under it refuses the send,
        // `BlobExchange` forgets the serve, and a line for it would read as a second copy when the next ask is served.
        line: String,
    ): Boolean {
        // A holder with wrong bytes: the first byte this stream carries is flipped, whatever its offset.
        val source = file.readBytes().also { if (corruptFiles && offset < it.size) it[offset.toInt()] = it[offset.toInt()].inc() }
        val stream = FileStream(meta, pipe.target.intakeFrom(nodeId), source, offset)
        val parked =
            synchronized(pipe.heldFiles) {
                val until = pipe.streamUntil
                when {
                    pipe.closed -> {
                        return false
                    }

                    !pipe.holdingFiles || until == null -> {
                        false
                    }

                    else -> {
                        files += line
                        stream.begin()
                        stream.feedTo(until)
                        pipe.heldFiles += HeldFile.Streaming(stream)
                        pipe.filesParkedAt = clock()
                        true
                    }
                }
            }
        if (parked) return true
        files += line
        stream.begin()
        val received = stream.land() ?: return true // refused at the receiver: the link carried it for nothing
        if (pipe.parkFile(received)) {
            pipe.filesParkedAt = clock()
            return true
        }
        deliverFile(pipe.target, received)
        chaos?.jitter()
        return true
    }

    /** A receive side for a file from [from], as each phone link holds one: this node's staging dir and partials. */
    private fun intakeFrom(from: String): FileIntake =
        FileIntake(stagingDir.apply { mkdirs() }, partials, from, now = System::currentTimeMillis)

    /** [pipe] went down: every file streaming across it is cut, under its lock, so none is begun after. */
    private fun cutStreams(pipe: Pipe) {
        val cut =
            synchronized(pipe.heldFiles) {
                pipe.closed = true
                // Out of the list in the same lock, so a release racing the teardown never lands what was cut.
                pipe.heldFiles.filterIsInstance<HeldFile.Streaming>().also { pipe.heldFiles.removeAll(it.toSet()) }
            }
        cut.forEach { it.stream.cut() }
    }

    override suspend fun sendDigest(
        to: Peer,
        ids: List<String>,
    ) {
        chaos?.jitter()
        digestsSent += to.nodeId
        val pipe = pipes[to.nodeId]
        if (pipe?.air != null) {
            enqueueDigest(pipe, ids)
        } else {
            pipe?.let { p ->
                p.target.digestsIn.incrementAndGet()
                p.target._incomingDigests.emit(ReceivedDigest(nodeId, ids, proven = p.link.proven, link = p.link))
            }
        }
        chaos?.jitter()
    }

    private fun pipe(to: LabTransport): Pipe = checkNotNull(pipes[to.nodeId]) { "$nodeId is not linked to ${to.nodeId}" }

    // [wire] off [pipe], which [sender] wrote it to: straight to the router, or with [inboundSlots] into the pipe's inbox.
    private suspend fun deliver(
        pipe: Pipe,
        sender: LabTransport,
        wire: WireEnvelope,
        via: String,
    ) {
        val bounded = slots != null
        val frame = received(wire, sender.nodeId, via, mark = !bounded, pipe.link) ?: return
        if (bounded) hold(pipe, sender, frame) else _inbound.emit(frame)
    }

    private fun deliverNow(
        pipe: Pipe,
        sender: LabTransport,
        wire: WireEnvelope,
        via: String,
    ) {
        val bounded = slots != null
        val frame = received(wire, sender.nodeId, via, mark = !bounded, pipe.link) ?: return
        if (bounded) hold(pipe, sender, frame) else emitNow(frame)
    }

    // [frame] joins [pipe]'s inbox, behind what its reader has yet to hand over.
    private fun hold(
        pipe: Pipe,
        sender: LabTransport,
        frame: InboundFrame,
    ) {
        held.incrementAndGet()
        // Refused only by an inbox its pipe's end already closed, which calls no [gone] for a refused send.
        if (readerFor(pipe, sender).trySend(frame).isFailure) gone()
    }

    // A held frame that died with its pipe: counted in on arrival, so counted handled, and no longer held.
    private fun gone() {
        held.decrementAndGet()
        framesHandled.incrementAndGet()
    }

    /**
     * [pipe]'s inbox at this end, and the reader that hands its frames to the router one slot at a time: the link's
     * `FramedLink` reader waiting in `LinkInbound.hand`. Unbounded, so the sender never waits. A frame left in it when the
     * pipe goes down ([closeInbox]) dies with the link and counts as handled, so a drain never waits on it.
     */
    private fun readerFor(
        pipe: Pipe,
        sender: LabTransport,
    ): Channel<InboundFrame> =
        synchronized(pipe) {
            // A pipe already down hands back a closed inbox, so [hold] counts the frame gone; no reader nobody cancels.
            if (pipe.inboxClosed) return@synchronized Channel<InboundFrame>(Channel.RENDEZVOUS).apply { close() }
            pipe.inbox ?: Channel<InboundFrame>(Channel.UNLIMITED, onUndeliveredElement = { gone() })
                .also { inbox ->
                    pipe.inbox = inbox
                    pipe.reader = readers.launch { for (frame in inbox) handOver(pipe, sender, frame) }
                }
        }

    /**
     * One frame off [pipe] to the router once a slot is free, as `LinkInbound.hand` does it: nothing off a pipe that went
     * down meanwhile, and the crossing marked after the hand-off, only while the pipe is still the one [sender] writes to.
     */
    private suspend fun handOver(
        pipe: Pipe,
        sender: LabTransport,
        frame: InboundFrame,
    ) {
        val gate = checkNotNull(slots)
        val live = { sender.pipes[nodeId] === pipe }
        var handed = false
        try {
            if (!live()) return
            if (!gate.tryAcquire()) {
                waited.incrementAndGet()
                gate.acquire()
            }
            if (!live()) return gate.release()
            _inbound.emit(frame) // unbounded: at once
            handed = true
            held.decrementAndGet()
            if (LinkCrossings.marksInbound(frame.wire)) {
                crossings.firstCrossingIf(sender.nodeId, FrameKey.of(frame.wire, frame.envelope), live)
            }
        } finally {
            if (!handed) gone() // the router will never have it
        }
    }

    /** [pipe] went down or was replaced: its reader stops, and what it had not handed over is gone with the link. */
    private fun closeInbox(pipe: Pipe) {
        synchronized(pipe) {
            pipe.inboxClosed = true
            pipe.reader?.cancel()
            pipe.inbox?.cancel()
        }
    }

    // Starts [pipe]'s writer, on this node (its sender), before the link is published: nothing is queued on it yet.
    private fun startAirWriter(pipe: Pipe) {
        pipe.writer = airScope.launch { airWriter(pipe) }
    }

    // Whether [pipe] still takes records: not cut, still the pipe this node writes to its target, its door (if any) up.
    // Under the pipe's air lock.
    private fun airOpen(pipe: Pipe): Boolean = !pipe.airClosed && pipes[pipe.target.nodeId] === pipe && pipe.door?.broken != true

    /**
     * [out] onto [pipe]'s air queue, as `FramedLink.send` takes it: never waits. The liveness check, the memo mark and the
     * enqueue are one step under the pipe's air lock, the lock a cut takes before the memos are forgotten: a mark lands
     * only on a pipe that will air the frame or have it counted cut.
     */
    private fun enqueueAir(
        pipe: Pipe,
        out: WireEnvelope,
        key: String?,
        via: String,
        at: Long = order.incrementAndGet(),
    ) {
        val air = checkNotNull(pipe.air)
        val bytes = WireCodec.encodeWire(out).size.toLong() + air.recordOverheadBytes
        synchronized(pipe.airLock) {
            if (!airOpen(pipe)) {
                aired.refused.incrementAndGet()
                return
            }
            if (!crosses(pipe, key, via, out, at)) return
            pipe.airQueue.addLast(AirRecord(out, via, ++pipe.enqueuedSeq, System.nanoTime(), bytes))
            noteQueued(pipe, bytes)
        }
        pipe.airWake.trySend(Unit)
    }

    /**
     * [ids] as [pipe]'s one pending custody digest, as `FramedLink.sendDigest` keeps one: a digest sent while one waits
     * replaces its ids in place and queues nothing; the first queues the marker the writer airs it at.
     */
    private fun enqueueDigest(
        pipe: Pipe,
        ids: List<String>,
    ) {
        val queued =
            synchronized(pipe.airLock) {
                if (!airOpen(pipe)) {
                    aired.refused.incrementAndGet()
                    return
                }
                val first = pipe.pendingDigest == null
                pipe.pendingDigest = ids
                if (first) {
                    pipe.airQueue.addLast(AirRecord(null, VIA_DIGEST, ++pipe.enqueuedSeq, System.nanoTime(), bytes = 0))
                    noteQueued(pipe, bytes = 0)
                }
                first
            }
        if (queued) pipe.airWake.trySend(Unit)
    }

    // One record queued on [pipe]: on the air toward its target from here, and the queue's depth noted. Under its air lock.
    private fun noteQueued(
        pipe: Pipe,
        bytes: Long,
    ) {
        pipe.target.airInbound.incrementAndGet()
        pipe.queuedBytes += bytes
        val depth = pipe.airQueue.size.toLong() + if (pipe.inHand == null) 0 else 1
        aired.noteQueue(depth, backlogMs = pipe.queuedBytes * MS_PER_S / checkNotNull(pipe.air).bytesPerSecond)
    }

    /**
     * [pipe]'s writer, as `FramedLink.writeLoop` airs a link's queue: one record at a time, in order, each in its slot
     * ([AirLedger]) on the monotonic clock, then delivered ([deliverAir]). It takes a record into [Pipe.inHand] under the
     * air lock, so a cut finds it there while its bytes air; it ends once a cut has closed the pipe.
     */
    private suspend fun airWriter(pipe: Pipe) {
        while (true) {
            val air = checkNotNull(pipe.air)
            val record =
                synchronized(pipe.airLock) {
                    if (pipe.airClosed) return
                    pipe.airQueue.removeFirstOrNull()?.also { r ->
                        pipe.inHand = r
                        // A file's header is in once the writer starts on it: the receiver counts it as arriving.
                        r.file?.let { f ->
                            val total = r.bytes - air.recordOverheadBytes
                            pipe.target.markLanding(nodeId, f.key, ArrivingFile(f.key, 0, total = total))
                        }
                        if (r.wire == null && r.file == null) {
                            // The digest as it stands now: one sent from here on queues a marker of its own.
                            r.ids = checkNotNull(pipe.pendingDigest)
                            pipe.pendingDigest = null
                            r.bytes = r.ids.sumOf { it.length + 1L } + air.recordOverheadBytes
                        }
                        pipe.queuedBytes -= if (r.wire == null && r.file == null) 0 else r.bytes
                    }
                }
            if (record == null) {
                if (pipe.airWake.receiveCatching().isClosed) return
                continue
            }
            // A plane with its own radio (Wi-Fi Aware beside Bluetooth) takes no share of either end's Bluetooth radio.
            val endNanos =
                AirLedger.reserve(
                    pipe.airClock,
                    air.bytesPerSecond,
                    nodeAir.takeIf { air.sharesNodeAir },
                    pipe.target.nodeAir.takeIf { air.sharesNodeAir },
                    record.bytes,
                    System.nanoTime(),
                )
            val waitMs = (endNanos - System.nanoTime()) / NANOS_PER_MS
            if (waitMs > 0) delay(waitMs)
            chaos?.jitter()
            if (!deliverAir(pipe, record)) return
        }
    }

    /**
     * [record] off [pipe] to its target, under the air lock and with no suspension in it: nothing once a cut took it, so
     * no delivery lands after [disconnect] returns. A frame crosses the door here, on the air, as a socket write would; a
     * door that fails under it loses the frame and takes the link down, once the lock is let go. The target counts the
     * frame in ([received]) before it stops counting as on the air. False when the pipe is done.
     */
    private fun deliverAir(
        pipe: Pipe,
        record: AirRecord,
    ): Boolean {
        val target = pipe.target
        val doorFailed =
            synchronized(pipe.airLock) {
                if (pipe.airClosed || pipe.inHand !== record || pipes[target.nodeId] !== pipe) return false
                pipe.inHand = null
                pipe.airedSeq = record.seq
                // One instant for the record, taken before the far end has it: whatever the receiver does with it, an
                // answer included, is told after it with a later time.
                val at = System.nanoTime()
                val file = record.file
                if (file != null) landAiredFile(target, record, file, at) else landAiredRecord(pipe, record, at)
            }
        if (record.file == null) _outboundDrained.tryEmit(target.nodeId)
        if (!doorFailed) return true
        if (pipes[target.nodeId] === pipe) disconnect(target)
        return false
    }

    // [deliverAir]'s frame or digest: through the door, if the link has one, to the target. True when the door failed under
    // it, which takes the link down once the lock is let go. Under the sending pipe's air lock.
    private fun landAiredRecord(
        pipe: Pipe,
        record: AirRecord,
        at: Long,
    ): Boolean {
        val target = pipe.target
        val wire = record.wire
        val door = pipe.door
        val crossed = if (wire == null || door == null) wire else door.cross(wire)
        // Off the link's count either way: delivered, or lost with a door that failed.
        pipe.deliveredFrameBytes += record.bytes
        if (wire != null && crossed == null) {
            aired.cut.incrementAndGet()
            FrameKey.ofSigned(wire)?.let { aired.cutKeys += it }
            target.airInbound.decrementAndGet()
            return true
        }
        aired.bytes.addAndGet(record.bytes)
        aired.records.incrementAndGet()
        aired.recordWait((at - record.queuedAtNanos) / NANOS_PER_MS)
        tap {
            if (wire != null) {
                AiredRecord(target.nodeId, at, record.bytes, AiredRecord.Kind.FRAME, wire = wire)
            } else {
                AiredRecord(target.nodeId, at, record.bytes, AiredRecord.Kind.DIGEST, digestIds = record.ids)
            }
        }
        if (crossed != null) {
            target.deliverNow(pipe, this, crossed, record.via)
        } else {
            target.airDigestsIn += record.ids
            target.digestsIn.incrementAndGet()
            val digest = ReceivedDigest(nodeId, record.ids, proven = pipe.link.proven, link = pipe.link)
            check(target._incomingDigests.tryEmit(digest)) { "an unbounded flow refused a digest" }
        }
        // Counted in at the target ([received]) before it stops counting as on the air.
        target.airInbound.decrementAndGet()
        return false
    }

    // [deliverAir]'s file: its bytes have aired, so the receiver's stack has it whole. Under the sending pipe's air lock.
    private fun landAiredFile(
        target: LabTransport,
        record: AirRecord,
        file: ReceivedFile,
        at: Long,
    ): Boolean {
        aired.bytes.addAndGet(record.bytes)
        aired.records.incrementAndGet()
        aired.recordWait((at - record.queuedAtNanos) / NANOS_PER_MS)
        tap { AiredRecord(target.nodeId, at, record.bytes, AiredRecord.Kind.FILE) }
        target.markLanding(nodeId, file.key, ArrivingFile(file.key, File(file.path).length(), total = null))
        check(target._incomingFiles.tryEmit(file)) { "the file buffer refused ${file.key}" }
        target.airInbound.decrementAndGet()
        return false
    }

    /**
     * [pipe] went down or was replaced: it takes no record from here, and every record it still had, queued or airing, is
     * lost with the link and stops counting as on the air, before [disconnect] returns. The writer, woken, finds the pipe
     * closed and ends. Under the pipe's air lock, and taken before the memos are forgotten.
     */
    private fun cutAir(pipe: Pipe) {
        if (pipe.air == null) return
        synchronized(pipe.airLock) {
            if (pipe.airClosed) return
            pipe.airClosed = true
            val lost = pipe.airQueue.toList() + listOfNotNull(pipe.inHand)
            val airing = pipe.inHand?.file
            pipe.airQueue.clear()
            pipe.inHand = null
            pipe.pendingDigest = null
            pipe.queuedBytes = 0
            lost.mapNotNullTo(aired.cutKeys) { r -> r.wire?.let { FrameKey.ofSigned(it) } }
            for (file in lost.mapNotNull { it.file }) {
                // The airing one's header is in: the receiver stops counting it as arriving. A queued one marked nothing, and
                // an earlier copy of the same key still landing keeps its mark. Every staged copy goes.
                if (file === airing) pipe.target.fileTaken(nodeId, file.key)
                File(file.path).delete()
                aired.filesCut.incrementAndGet()
            }
            aired.cut.addAndGet(lost.size.toLong())
            pipe.target.airInbound.addAndGet(-lost.size.toLong())
        }
        pipe.airWake.close()
        pipe.writer?.cancel()
    }

    /** Mirror the real transport: decode the routing envelope on receipt (drop undecodable bytes), and log it on the sender. */
    private fun received(
        wire: WireEnvelope,
        fromNodeId: String,
        via: String,
        // Whether the crossing is marked here: always but with [inboundSlots], where [handOver] marks it.
        mark: Boolean,
        // The link it came over, stamped on the frame as a phone's plane stamps its own (custody's source reads it).
        link: LabLinkToken,
    ): InboundFrame? {
        val envelope = WireCodec.decodeEnvelope(wire.signed) ?: return null
        // In counts, a relayed frame's (`LinkCrossings.marksInbound`): it never goes back this way.
        if (mark && LinkCrossings.marksInbound(wire)) crossings.firstCrossing(fromNodeId, FrameKey.of(wire, envelope))
        when (envelope.type) {
            FrameType.BLOB_REQ -> {
                WireCodec.decodePayload<BlobReqContent>(envelope.payload)?.let { ask ->
                    pipes[fromNodeId]?.target?.blobAsks?.add(
                        BlobAsk(nodeId, ask.hash, ask.offset, ask.fastOnly == true, ask.pull, ask.until),
                    )
                }
            }

            FrameType.BLOB_CANCEL -> {
                WireCodec.decodePayload<BlobCancelContent>(envelope.payload)?.let { c ->
                    pipes[fromNodeId]?.target?.blobCancels?.add(nodeId to c.hash)
                }
            }

            FrameType.BLOB_HAVE -> {
                WireCodec.decodePayload<BlobHaveContent>(envelope.payload)?.let { q ->
                    pipes[fromNodeId]?.target?.blobQueries?.add(BlobQuery(nodeId, q.hashes))
                }
            }

            FrameType.KEY_REQ -> {
                WireCodec.decodePayload<KeyReqContent>(envelope.payload)?.let { ask ->
                    pipes[fromNodeId]?.target?.keyAsks?.add(KeyAsk(nodeId, ask.nodeIds, ask.pq.orEmpty()))
                }
            }

            FrameType.BLOB_HAS -> {
                WireCodec.decodePayload<BlobHasContent>(envelope.payload)?.let { a ->
                    pipes[fromNodeId]?.target?.blobAnswers?.add(BlobAnswer(nodeId, a.items.associate { it.hash to it.state }))
                }
            }
        }
        framesIn.incrementAndGet() // before the sender's log line: see framesIn
        pipes[fromNodeId]?.target?.sent?.add(
            "#${SEQ.incrementAndGet()} ${nodeId.take(NODE_ID_CHARS)} ${envelope.type} ${envelope.id} relay=${wire.relay} via=$via",
        )
        // Every pipe delivery is a link's, the fast path's copy too (the real one rides the same `FramedLink`): the frame's
        // hop identity is the linked peer, as `FramedLink.handleFrame` says (ADR 2026-11.264w). [hearPage] is not a link.
        return InboundFrame(wire, envelope, fromNodeId, onLink = true, proven = link.proven, link = link)
    }

    // A page heard with every slot taken: dropped, and counted handled at once, so a drain waits only on what the router
    // was given.
    private fun refuse(id: String) {
        refused.incrementAndGet()
        refusedIds.merge(id, 1, Int::plus)
        framesHandled.incrementAndGet()
    }

    private fun emitNow(frame: InboundFrame) {
        check(_inbound.tryEmit(frame)) { "$nodeId: the inbound queue refused a fast-path frame" }
    }

    /** Leaves the pages, for a node whose live stack is going down ([LabNode.restart] boots a new transport). */
    fun detach() {
        pages?.leave(this)
        // Every air pipe was cut before this ([disconnectAll]), so no writer can deliver again: this only ends them. The
        // scope itself lives on, for a paused node resumed on this same transport and linked again ([LabNode.pauseMesh]).
        airScope.coroutineContext.cancelChildren()
    }

    /** Makes `neighbors.value` answer with the pipes as they are now, without waking a collector. */
    private fun presentNeighbors() {
        current = pipes.map { (id, pipe) -> Peer(id, capabilities = pipe.target.advertises) }.toSet()
    }

    private fun refreshNeighbors() {
        presentNeighbors()
        links.value = Links(current, generation.incrementAndGet())
    }

    private companion object {
        const val BUFFER = 1024
        const val NODE_ID_CHARS = 6

        /** How a frame crossed a pipe, in [sent]: the router's flood / unicast, or the fast path's link copy. */
        const val VIA_LINK = "link"
        const val VIA_FAST = "fast"

        /** An air pipe's custody digest marker ([AirRecord]): never a frame's way, never in [sent]. */
        const val VIA_DIGEST = "digest"
        const val VIA_FILE = "file"
        const val ARM_POLL_MS = 50L
        const val NANOS_PER_MS = 1_000_000L

        // A drain signal is a hint to look again: a burst of them keeps the newest, never suspends the writer.
        const val DRAINED_BUFFER = 64
        const val MS_PER_S = 1_000L

        /** One counter across every transport in the JVM, so two nodes' send logs interleave by time. */
        val SEQ =
            java.util.concurrent.atomic
                .AtomicLong()
    }
}

/**
 * A Nearby-room post [nodeId] wrote — a chat frame with no recipient and no group. The distinction matters
 * on a held pipe: a node's *first* sealed frame to a peer carries the X3DH init, and the peer answers it with a
 * sealed profile (`IntroSync.onPeerFrameOpened`) — a second chat frame from the same author that a relay
 * carries some jitter later. A scenario that waits for "a chat frame from alice" and releases by that test
 * sometimes holds two (`KeyExchangeLabTest` flaked exactly so); this names the one it means.
 */
internal fun WireEnvelope.isRoomPostFrom(nodeId: String): Boolean =
    WireCodec.decodeEnvelope(signed)?.let {
        it.type == FrameType.CHAT && it.senderId == nodeId && it.recipientId == null && it.group == null
    } == true

/** The cleartext `profile` frame [nodeId] signed — what a rename floods, and what a first contact pushes. */
internal fun WireEnvelope.isProfileFrom(nodeId: String): Boolean =
    WireCodec.decodeEnvelope(signed)?.let { it.type == FrameType.PROFILE && it.senderId == nodeId } == true

/**
 * One record an air link delivered ([LabTransport.airTaps]): to whom, when (`System.nanoTime`), how many bytes it aired,
 * and what it was: a frame as it was sent ([wire]), a custody digest and the ids it advertised ([digestIds]), or a file.
 */
class AiredRecord(
    val to: String,
    val atNanos: Long,
    val bytes: Long,
    val kind: Kind,
    val wire: WireEnvelope? = null,
    val digestIds: List<String> = emptyList(),
) {
    enum class Kind { FRAME, DIGEST, FILE }
}

/**
 * One lab link's identity, shared by its two directions ([LabTransport.connect]): stamped on every frame and digest it
 * delivers and answered by [LabTransport.linkToken], compared by identity. [proven] says the link proved both ends' node
 * ids, as every lab radio link between two current builds does; [sealed] that its bytes ride the link seal, which every
 * proven lab link between two current builds does too (a sealed link is always proven, ADR 2026-11.8mhs).
 */
class LabLinkToken(
    val proven: Boolean,
    val sealed: Boolean = proven,
)
