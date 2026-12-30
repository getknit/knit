package app.getknit.knit.mesh

import androidx.datastore.preferences.core.emptyPreferences
import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.room3.withWriteTransaction
import androidx.test.core.app.ApplicationProvider
import app.getknit.knit.TempFiles
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.contacts.DirectContacts
import app.getknit.knit.data.AttachmentIdentities
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.MeshBlobStore
import app.getknit.knit.data.MessageReceiptRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.PinRepository
import app.getknit.knit.data.ReactionRepository
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.blob.RequestOnlyBlob
import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.DatabaseLossMark
import app.getknit.knit.data.crypto.FakeKeystoreCipher
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.data.crypto.KeystoreSecret
import app.getknit.knit.data.crypto.KeystoreUnavailableException
import app.getknit.knit.data.crypto.PqSignedPrekey
import app.getknit.knit.data.crypto.PublishedPqKeys
import app.getknit.knit.data.crypto.SignedPrekey
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.group.toFoundingInfo
import app.getknit.knit.data.message.AttachmentFetchRow
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.EditRules
import app.getknit.knit.data.message.MentionStore
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.MissingAttachment
import app.getknit.knit.data.message.ResendPassEntity
import app.getknit.knit.data.message.ResendWaitEntity
import app.getknit.knit.data.message.album
import app.getknit.knit.data.message.replyRef
import app.getknit.knit.data.peer.MetPeerRepository
import app.getknit.knit.data.peer.PeerAdvertised
import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.data.pin.PinEntity
import app.getknit.knit.data.presencekey.PresenceKeyRepository
import app.getknit.knit.data.ratchet.GroupRatchetRepository
import app.getknit.knit.data.ratchet.GroupRootRepository
import app.getknit.knit.data.ratchet.HeldReceiptEntity
import app.getknit.knit.data.ratchet.HeldReceiptRepository
import app.getknit.knit.data.ratchet.HeldReceiptStore
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.data.reaction.ReactionEntity
import app.getknit.knit.data.receipt.ReadMarkEntity
import app.getknit.knit.data.scopeanchor.DmScopeAnchorEntity
import app.getknit.knit.data.settings.FakeContactRequests
import app.getknit.knit.data.settings.LoraBoard
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.identity.Identity
import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.crypto.GroupTalkSeal
import app.getknit.knit.mesh.crypto.LinkSignals
import app.getknit.knit.mesh.crypto.LoraDirectSeal
import app.getknit.knit.mesh.crypto.MeshcoreBindFixture
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.PresenceKeyPolicy
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.ReadMask
import app.getknit.knit.mesh.crypto.TinkInit
import app.getknit.knit.mesh.crypto.b64
import app.getknit.knit.mesh.crypto.pq.PostQuantumSwitch
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.ratchet.AnsweredInitWriter
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.SessionKeys
import app.getknit.knit.mesh.crypto.ratchet.SessionSetRecord
import app.getknit.knit.mesh.crypto.ratchet.SessionTransactor
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.PeerSessions
import app.getknit.knit.mesh.crypto.ratchet.set.Session
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.inet.LinkSignalLanes
import app.getknit.knit.mesh.link.FileIntake
import app.getknit.knit.mesh.lora.BoardAddr
import app.getknit.knit.mesh.lora.BoardKind
import app.getknit.knit.mesh.lora.DirectKind
import app.getknit.knit.mesh.lora.LoraBoardHolder
import app.getknit.knit.mesh.lora.LoraContactPolicy
import app.getknit.knit.mesh.lora.LoraDirectBudget
import app.getknit.knit.mesh.lora.LoraDirectRouter
import app.getknit.knit.mesh.lora.LoraDirectSink
import app.getknit.knit.mesh.lora.LoraSizeHint
import app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.BlobReqContent
import app.getknit.knit.mesh.protocol.BodyStyle
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.CommonsPost
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.GroupKeyPayload
import app.getknit.knit.mesh.protocol.GroupSeed
import app.getknit.knit.mesh.protocol.GroupTalkKeyPayload
import app.getknit.knit.mesh.protocol.LinkCand
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.mesh.protocol.LinkSignal
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.ReactionContent
import app.getknit.knit.mesh.protocol.ReactionPayload
import app.getknit.knit.mesh.protocol.ReceiptContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.TalkSeal
import app.getknit.knit.mesh.protocol.TransferPayload
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.CommonsMember
import app.getknit.knit.mesh.spool.CommonsRoom
import app.getknit.knit.mesh.spool.CommonsRoots
import app.getknit.knit.mesh.spool.CommonsStore
import app.getknit.knit.mesh.spool.DmScopeAnchors
import app.getknit.knit.mesh.spool.GroupRootStore
import app.getknit.knit.mesh.spool.Scope
import app.getknit.knit.mesh.spool.ScopeFrames
import app.getknit.knit.mesh.spool.ScopeRegistry
import app.getknit.knit.mesh.spool.hex
import app.getknit.knit.moderation.ImageScreeningService
import app.getknit.knit.moderation.ScopedTextModerator
import app.getknit.knit.moderation.TextVerdict
import app.getknit.knit.notifications.Notifier
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Drives the **real** [MeshManager] outbound send-and-originate workflow — `sendChat` and the origination
 * choke it funnels through (`originateSigned` → `sign` → custody capture → fast-fanout) — with real Tink
 * keypairs / [MessageCrypto], a recording [MeshTransport], a real in-memory [ForwardStore], and mockk
 * stand-ins for the Room-backed repos. It pins the highest-risk branch surface of the class the mesh is
 * built around: the moderation block-on-send gate, the broadcast-plaintext vs DM/group-E2E-encrypt split,
 * the `pendingKey` deferral when a recipient's key isn't known yet, and the attachment re-seal.
 *
 * Runs under Robolectric so `android.util.Log` / `android.util.Base64` (used by the send + crypto path)
 * resolve on the JVM, mirroring [InboundPipelineTest]. Timestamps are pinned via the injected `clock`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass") // cohesive single-SUT suite over one shared Rig; splitting would scatter it, as InboundPipelineTest
class MeshManagerTest {
    // Every temp dir a rig makes is deleted after its test, failed or not (they had gathered in /tmp by the thousand).
    @get:Rule
    val temps = TempFiles()

    /** A device identity: its cipher (private keys) + its published bundle; nodeId derives from the bundle. */
    private class Party(
        val crypto: MessageCrypto,
        val bundle: PublicKeyBundle,
    ) {
        val nodeId: String = NodeId.fromPublicKeyBundle(bundle.encoded)
    }

    private fun party(): Party {
        TinkInit.ensure()
        val hybrid = KeysetHandle.generateNew(KeyTemplates.get(HYBRID_TEMPLATE).toParameters(), RegistryConfiguration.get())
        val sig = KeysetHandle.generateNew(KeyTemplates.get("ED25519_RAW").toParameters(), RegistryConfiguration.get())
        return Party(MessageCrypto(hybrid, sig), PublicKeyBundle.fromPrivate(hybrid, sig))
    }

    /** A [MeshTransport] that records every frame the manager originates (both flood + fast-fanout copies). */
    private class RecordingTransport(
        scope: CoroutineScope,
    ) : MeshTransport {
        // Appended by the manager's session coroutines (a real Default thread) while a test's `await` poll
        // reads them from another: snapshot-iterated, so a read never trips over a write in flight.
        val sent = CopyOnWriteArrayList<Pair<WireEnvelope, Peer?>>()
        val fastFanouts = CopyOnWriteArrayList<WireEnvelope>()
        val fastSends = CopyOnWriteArrayList<Pair<WireEnvelope, Peer>>()
        val internetCovers = CopyOnWriteArrayList<Set<String>>()

        /** The peers the manager armed the fast plane toward ([expectBulkTransfer]), in order (#321). */
        val bulkArmed = CopyOnWriteArrayList<String>()

        override fun expectBulkTransfer(nodeId: String): Boolean {
            bulkArmed += nodeId
            return false
        }

        /** Drivable, so a test can bring a peer into range (the met-peers watcher reads the nearby set). */
        val nearby = MutableStateFlow<Set<Peer>>(emptySet())

        // Per live collector of [neighbors], the set it was last handed, and the one whose body it last returned from.
        private val handed = ConcurrentHashMap<Any, Set<Peer>>()
        private val handled = ConcurrentHashMap<Any, Set<Peer>>()

        /** [nearby] with the `StateFlow` contract kept, recording each collector's hand-off and its return. */
        @OptIn(ExperimentalForInheritanceCoroutinesApi::class) // value, replayCache and collect are the whole contract
        override val neighbors: StateFlow<Set<Peer>> =
            object : StateFlow<Set<Peer>> {
                override val value: Set<Peer> get() = nearby.value
                override val replayCache: List<Set<Peer>> get() = nearby.replayCache

                override suspend fun collect(collector: FlowCollector<Set<Peer>>): Nothing {
                    val token = Any()
                    try {
                        nearby.collect {
                            handed[token] = it
                            collector.emit(it)
                            handled[token] = it
                        }
                    } finally {
                        handed.remove(token)
                        handled.remove(token)
                    }
                }
            }

        /** Every collector of [neighbors] has been handed [links] — one busy elsewhere may not have acted on it yet. */
        fun everyCollectorHanded(links: Set<Peer>): Boolean = handed.isNotEmpty() && handed.values.all { it == links }

        /** Every collector of [neighbors] has returned from [links]. */
        fun everyCollectorHandled(links: Set<Peer>): Boolean = handed.isNotEmpty() && handed.keys.all { handled[it] == links }

        /** Peers sighted but not linked — an author heard only over a board. [reachable] is the union. */
        val sighted = MutableStateFlow<Set<Peer>>(emptySet())
        override val reachable: StateFlow<Set<Peer>> =
            combine(nearby, sighted) { linked, seen -> linked + seen }.stateIn(scope, SharingStarted.Eagerly, emptySet())
        override val health = MutableStateFlow(TransportHealth.Healthy).asStateFlow()
        override val inbound = MutableSharedFlow<InboundFrame>().asSharedFlow()
        override val incomingFiles = emptyFlow<ReceivedFile>()

        /** Runs as the manager starts this transport: what a test reads at the moment frames could first arrive. */
        var onStart: () -> Unit = {}

        override fun start() = onStart()

        override fun stop() = Unit

        /** The peers a phone radio holds a sealed link to ([sealedRadioLinked]): none unless a case links one (L-2-8). */
        val sealedRadio: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** Every frame sent over a sealed radio link alone ([sendShortRange]), in order. */
        val shortRangeSent = CopyOnWriteArrayList<Pair<WireEnvelope, Peer>>()

        override fun sealedRadioLinked(nodeId: String): Boolean = nodeId in sealedRadio

        override suspend fun sendShortRange(
            wire: WireEnvelope,
            to: Peer,
        ): Boolean {
            if (to.nodeId !in sealedRadio) return false
            shortRangeSent += wire to to
            return true
        }

        /** How often the manager poked the radios — every [MeshManager.heal], basket or no basket. */
        val heals = AtomicInteger()

        override fun heal() {
            heals.incrementAndGet()
        }

        /** Runs inside [send], before it records — what a test reads at the moment a frame goes on the air. */
        @Volatile
        var onSend: suspend (WireEnvelope) -> Unit = {}

        override suspend fun send(
            wire: WireEnvelope,
            to: Peer?,
        ) {
            onSend(wire)
            sent += wire to to
        }

        override fun fastFanout(wire: WireEnvelope) {
            fastFanouts += wire
        }

        override fun fastSend(
            wire: WireEnvelope,
            to: Peer,
        ) {
            fastSends += wire to to
        }

        /** The `TAG_NEXT` predicate and the own keys the manager handed this radio (ADR 2026-11.xp6d, step 5b). */
        @Volatile var tagNext: ((String) -> Boolean)? = null
        val ownKeysHanded = CopyOnWriteArrayList<OwnPresenceKey?>()

        override fun onTagNextRecipients(hears: (nodeId: String) -> Boolean) {
            tagNext = hears
        }

        override fun onOwnPresenceKey(key: OwnPresenceKey?) {
            ownKeysHanded += key
        }

        /** How this radio asks the key engine for a pass (a stale mark, step 5b): the session's, installed at each start. */
        @Volatile var passRequester: (() -> Unit)? = null

        override fun onPresenceKeyPassRequester(request: () -> Unit) {
            passRequester = request
        }

        override fun coveredByInternet(peers: Set<String>) {
            internetCovers += peers
        }

        override suspend fun sendFile(
            file: File,
            to: Peer,
            meta: FileMeta,
        ): Boolean = true

        /** Whom each custody digest went to, in order — the newcomer batch's digest and the re-offer round's. */
        val digestsTo = CopyOnWriteArrayList<String>()

        /** Each custody digest's peer and how many frames [sent] held when it went: a digest's place among the frames. */
        val digestsAt = CopyOnWriteArrayList<Pair<String, Int>>()

        override suspend fun sendDigest(
            to: Peer,
            ids: List<String>,
        ) {
            digestsAt += to.nodeId to sent.size
            digestsTo += to.nodeId
        }

        /** Custody digests a test hands the manager, as a plane hands it a neighbour's. */
        val digestsIn = MutableSharedFlow<ReceivedDigest>(extraBufferCapacity = 16)
        override val incomingDigests = digestsIn

        /** What each peer's link holds unwritten, as a plane counts it ([LinkCarrier.outbound]); absent, it can't say. */
        val unwritten = ConcurrentHashMap<String, Long>()

        override fun carrier(nodeId: String): LinkCarrier? =
            super.carrier(nodeId)?.let { c -> unwritten[nodeId]?.let { LinkCarrier(c.kind, c.link, c.proven, LinkOutbound(it)) } ?: c }

        /** A link's drain, as a plane signals it, and every drain the manager's collector took. */
        val drains = MutableSharedFlow<String>(extraBufferCapacity = 16)
        val drainsTaken = CopyOnWriteArrayList<String>()
        override val outboundDrained = drains.onEach { drainsTaken += it }
    }

    /** Minimal in-memory [ForwardStore] so a test can assert what the send path captured for custody. */
    private class FakeForwardStore : ForwardStore {
        /** Runs at each store: past a tick's seal and before it files itself, since custody comes first in `originateSigned`. */
        var duringStore: suspend () -> Unit = {}

        // Written from the manager's session coroutines and read by a test's `await` poll on another thread.
        private val frames = linkedMapOf<String, CarriedFrame>()

        override suspend fun store(
            frame: CarriedFrame,
            origin: Int,
            now: Long,
            source: String?,
        ): Boolean {
            synchronized(frames) { frames.putIfAbsent(frame.envelope.id, frame) }
            duringStore()
            return true
        }

        override suspend fun liveFrames(now: Long): List<CarriedFrame> = frames()

        /** How many of custody's index reads are still to fail, and how many were read: a digest answered from nothing. */
        val liveIndexFailures = AtomicInteger()
        val liveIndexReads = AtomicInteger()

        override suspend fun liveIndex(now: Long): List<IndexedFrame> {
            liveIndexReads.incrementAndGet()
            if (liveIndexFailures.getAndUpdate { maxOf(0, it - 1) } > 0) throw IOException("the custody index read failed")
            return super.liveIndex(now)
        }

        /** How many of custody's frame loads are still to fail: a round that throws from inside its cut. */
        val liveFramesByIdsFailures = AtomicInteger()

        override suspend fun liveFramesByIds(
            ids: Collection<String>,
            now: Long,
        ): List<CarriedFrame> {
            if (liveFramesByIdsFailures.getAndUpdate { maxOf(0, it - 1) } > 0) throw IOException("the custody frame read failed")
            return super.liveFramesByIds(ids, now)
        }

        /** How often the custody replay asked for the group chat — the heal basket's hourly step (work item #63). */
        val groupChatReads = AtomicInteger()

        override suspend fun liveGroupChatFrames(
            excludingSender: String,
            now: Long,
        ): List<CarriedFrame> {
            groupChatReads.incrementAndGet()
            return super.liveGroupChatFrames(excludingSender, now)
        }

        /** While set, the custody id read throws: the digest a link-up or a re-offer round sends fails with it (#206). */
        @Volatile
        var liveIdsFail = false

        /** While set, the custody id read waits for it: a digest held mid-pass. [liveIdsWaiting] counts the reads held. */
        @Volatile
        var liveIdsGate: CompletableDeferred<Unit>? = null
        val liveIdsWaiting = AtomicInteger()

        override suspend fun liveIds(now: Long): List<String> {
            if (liveIdsFail) throw IOException("the custody read failed")
            liveIdsGate?.let {
                liveIdsWaiting.incrementAndGet()
                it.await()
            }
            return synchronized(frames) { frames.keys.toList() }
        }

        /** Carried frames naming an attachment we lack, as a test sets them (ADR 2026-10.js2p's custody re-arm). */
        @Volatile
        var carried: List<CarriedAttachment> = emptyList()

        /** Hashes custody's first read names and its per-frame read no longer has: a frame trimmed between the two (#141). */
        @Volatile
        var trimmed: Map<String, String> = emptyMap()

        // The trimmed hashes go first: the re-arm steps its wants in this order, so a test whose control is the last
        // carried hash has stepped every held one by the time its ask is seen.
        override suspend fun attachmentsNeedingFetch(now: Long): Map<String, String> =
            trimmed + carried.associate { it.hash to it.senderId.orEmpty() }

        override suspend fun carriedAttachments(now: Long): List<CarriedAttachment> = carried

        override suspend fun recipientOf(id: String): String? = synchronized(frames) { frames[id]?.envelope?.recipientId }

        // No expiry is modelled here, so every row is live.
        override suspend fun has(
            id: String,
            now: Long,
        ): Boolean = has(id)

        fun has(id: String): Boolean = synchronized(frames) { frames.containsKey(id) }

        override suspend fun remove(id: String) {
            synchronized(frames) { frames.remove(id) }
        }

        /**
         * How often the TTL sweep — the heal basket's first step — ran; set [holdSweep] to park a basket there. The
         * start's own pass (`resumePendingFetches`) sweeps once too: await it before counting baskets.
         */
        val sweeps = AtomicInteger()
        var holdSweep: CompletableDeferred<Unit>? = null

        override suspend fun sweepExpired(now: Long): Int {
            sweeps.incrementAndGet()
            holdSweep?.await()
            return 0
        }

        /** Insertion-ordered view of everything custodied, for asserting what a re-serve would hand over. */
        fun frames(): List<CarriedFrame> = synchronized(frames) { frames.values.toList() }
    }

    /** The real [GroupRootRepository] with its retention sweep counted — the heal basket's hourly step (work item #63). */
    private class CountingGroupRoots(
        private val delegate: GroupRootStore,
    ) : GroupRootStore by delegate {
        val sweeps = AtomicInteger()

        override suspend fun sweep(now: Long) {
            sweeps.incrementAndGet()
            delegate.sweep(now)
        }
    }

    /** An in-memory [CommonsStore]: one joined room, everything the manager writes to it recorded. */
    private class FakeCommonsStore(
        val conversationId: String,
        val secret: ByteArray,
    ) : CommonsStore {
        val posted = mutableListOf<Triple<MessageEntity, ByteArray, ByteArray>>()
        val reacted = mutableListOf<Pair<String, CarriedFrame>>()
        val members = mutableListOf<Pair<String, String>>()
        var swept: Long? = null

        override suspend fun roots(): List<CommonsRoots> = listOf(CommonsRoots(conversationId, "wss://home.test/spool/v1", secret))

        override suspend fun find(conversationId: String): CommonsRoom? =
            if (conversationId == this.conversationId) CommonsRoom(conversationId, "wss://home.test/spool/v1", secret, "Home") else null

        override suspend fun frames(conversationId: String): List<CarriedFrame> = emptyList()

        override suspend fun post(
            row: MessageEntity,
            sig: ByteArray,
            signed: ByteArray,
        ) {
            posted += Triple(row, sig, signed)
        }

        override suspend fun postReaction(
            conversationId: String,
            messageId: String,
            frameId: String,
            sentAt: Long,
            sig: ByteArray,
            signed: ByteArray,
        ) {
            reacted += messageId to CarriedFrame(envelope = WireCodec.decodeEnvelope(signed)!!, sig = sig, signed = signed)
        }

        override suspend fun recordMember(
            conversationId: String,
            nodeId: String,
            now: Long,
        ) {
            members += conversationId to nodeId
        }

        override suspend fun allMembers(): List<CommonsMember> = members.map { CommonsMember(it.first, it.second, 0L) }

        override suspend fun sweepOutbox(before: Long) {
            swept = before
        }
    }

    /** The manager under test, wired with real crypto + a recording transport + real custody + mocked repos. */
    private inner class Rig(
        private val scope: CoroutineScope,
        val commons: FakeCommonsStore? = null,
        // When set, stands in for the ratchet facade's `rootChanges`, so a test can say "a root moved" for a peer.
        private val rootChanges: MutableSharedFlow<String>? = null,
        // When set, the manager runs a presence-key engine over it (ADR 2026-11.xp6d); null runs none, as before.
        private val directContacts: DirectContacts? = null,
        // When set, the manager keeps its sealed MeshCore claim here (ADR 2026-11.gsqu, Stage 4); null reads none, as before.
        private val meshcoreClaims: MeshcoreClaimJournal? = null,
        // True: [messages] is a spy over the real repository on [db], for a case about the database's own locking.
        private val realMessages: Boolean = false,
    ) {
        val me = party()
        val bob = party()
        val transport = RecordingTransport(scope)
        val forwardStore = FakeForwardStore()
        val messages: MessageRepository by lazy {
            if (realMessages) spyk(MessageRepository(db.messageDao())) else mockk<MessageRepository>(relaxed = true)
        }
        val receipts = mockk<MessageReceiptRepository>(relaxed = true)
        val peers = mockk<PeerRepository>(relaxed = true)
        val blobs = mockk<BlobRepository>(relaxed = true)
        val groups = mockk<GroupRepository>(relaxed = true)
        val reactions = mockk<ReactionRepository>(relaxed = true)

        // The requests to add someone back (ADR 2026-11.sc3w), in memory: a relaxed store's would never emit.
        val contactRequests = FakeContactRequests()
        val settings = mockk<SettingsStore>(relaxed = true).also { every { it.contactRequests } returns contactRequests }
        val imageScreening = mockk<ImageScreeningService>(relaxed = true)
        val blobStore = mockk<MeshBlobStore>(relaxed = true)
        val notifier = mockk<Notifier>(relaxed = true)
        val textModeration = mockk<ScopedTextModerator>(relaxed = true)
        val identity = mockk<Identity>(relaxed = true)

        // A real (empty) in-memory DB as the manager's ctor arg; the send path never touches it (only the
        // inbound pipeline's reconcileGroup does), so it just satisfies construction. Mirrors InboundPipelineTest.
        val db =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
                .allowMainThreadQueries()
                .build()

        val saved = mutableListOf<MessageEntity>()
        val now = 1_700_000_000_000L
        val metrics = MeshMetrics()

        /**
         * The manager's clock. A `var` so a test that needs two *distinguishable* instants can advance it;
         * it starts at [now], so every test that never touches it sees the original fixed clock.
         */
        var clockNow = now

        /**
         * The avatar clock [MeshManager.watchProfileChanges] combines with the name and status. Hoisted
         * because nothing else in the manager collects it, which makes its `subscriptionCount` an exact
         * signal that the watcher is up — see [awaitProfileWatcher].
         */
        val avatarUpdatedAt = MutableStateFlow(0L)

        /** The own open-to-chat flag, the fourth input of the profile watcher's combine. */
        val openToChat = MutableStateFlow(false)

        /**
         * The status line, the second input — a replaying shared flow rather than a state flow, so a test
         * can re-emit an *equal* value: every [SettingsStore] projection is a `map` over the one DataStore,
         * which re-emits on a write to any key, and a `MutableStateFlow` dedupes exactly the case that
         * matters.
         */
        val status = MutableSharedFlow<String>(replay = 1).apply { tryEmit("") }

        /**
         * The bound LoRa board, the fifth input — null until one reports in. One [SettingsStore.loraBoard]
         * value per edit, as on a phone: a bind or an unbind reaches the watcher as exactly one emission of
         * one collector, so a test that saw the bind's flood knows the watcher holds the board before it
         * clears it. (Two projections of this flow gave the watcher two collectors, and the one that missed
         * the bind saw the unbind as no change — the clear step's CI flake.)
         */
        val loraBoard = MutableStateFlow<LoraBoard?>(null)

        /** The LoRa plane's two switches (ADR 2026-10.x9fa): the profile names the board and claims the compact door by them. */
        val loraEnabled = MutableStateFlow(true)
        val loraDmEnabled = MutableStateFlow(true)

        /** The read-receipts setting (ADR 2026-11.z6jw): on, as the app defaults. */
        val readReceiptsEnabled = MutableStateFlow(true)

        /** Every compact copy the manager offered the LoRa plane, once [bindLora] has bound a sink (ADR 2026-10.x9fa). */
        val loraOffers = CopyOnWriteArrayList<LoraOffer>()

        /** Runs inside each compact offer, before it is recorded: what a concurrent path sees while the offer is in flight. */
        var duringLoraOffer: () -> Unit = {}

        // Hoisted so a test can pre-shape group-ratchet state (e.g. a stale outbox ack) around the
        // manager's own send/flush paths — same instance the manager is wired with below.
        val groupRatchet = GroupRatchetSessions(store = GroupRatchetRepository(db.groupRatchetDao()), transact = db.sessionTransactor())

        /** The group-root store with its retention sweep counted; the manager is wired with this instance. */
        val groupRoots = CountingGroupRoots(GroupRootRepository(db.groupRootDao()))

        /**
         * The user's display name, live so a test can set it before a send reads it. Stubbed for every rig
         * rather than only the profile ones, since a relaxed mock hands back a Flow that never emits and a
         * `.first()` on one hangs rather than failing.
         */
        val displayName = MutableStateFlow("")

        /**
         * The user's Bluetooth download limit (ADR 2026-10.js2p), null for never asking — stubbed for every rig, since
         * the database re-arm reads it on every link-up and tick and a relaxed mock's flow would hang that read.
         */
        val bluetoothDownloadLimit = MutableStateFlow<Long?>(null)

        /** The faces an unblock owes and the block list the watch last acted on (ADR 2026-11.nsbf). */
        val blockState = MemoryBlockListState()

        /** What the board was handed by [MeshManager.sendPublicPost], and what it answers. */
        val publicPosts = mutableListOf<String>()
        var publicChannelRefusal: PublicPostRefusal? = null

        /** What the MeshCore board was handed (ADR 2026-11.gsqu's Stage 6 amendment), what it answers, and its ends. */
        val meshcorePosts = mutableListOf<String>()
        var meshcoreAnswer: PublicChannelAnswer = PublicChannelAnswer.Queued("mc-row-1")
        val meshcoreEnds = MutableSharedFlow<PublicPostEnd>()
        val manager: MeshManager

        /** The manager's kept prefixes and per-hash caps: where a photo want's ceiling shows (#234, #282). */
        val partials = PartialBlobs(temps.dir("mm-parts"))

        init {
            coEvery { identity.nodeId() } returns me.nodeId
            coEvery { settings.displayName } returns displayName
            coEvery { settings.loraBoard } returns loraBoard
            coEvery { settings.loraEnabled } returns loraEnabled
            coEvery { settings.loraDmEnabled } returns loraDmEnabled
            coEvery { settings.readReceiptsEnabled } returns readReceiptsEnabled
            coEvery { settings.bluetoothDownloadLimitBytes } returns bluetoothDownloadLimit
            // The local delivery of anything we originate runs the inbound path, whose first act is a
            // blocklist read with `.first()`. A relaxed mock's empty flow throws there rather than hanging.
            coEvery { settings.blockedNodeIds } returns MutableStateFlow(emptySet())
            coEvery { settings.acceptedConversations } returns MutableStateFlow(emptySet())
            // The acceptance collector's other input (#282): a relaxed mock's flow would end without a value, and no
            // acceptance would ever re-arm.
            coEvery { peers.observeVerifiedNodeIds() } returns flowOf(emptyList())
            // And its group half (#387): the group rows, each group's senders and the conversations we wrote in. A relaxed
            // mock's flow would end without a value, and the watcher would never pass at all.
            coEvery { groups.observeGroups() } returns flowOf(emptyList())
            coEvery { messages.observeGroupSenders(any()) } returns flowOf(emptyMap())
            coEvery { messages.observeConversationsIAuthoredIn(any()) } returns flowOf(emptyList())
            // Every database re-arm reads the owed faces, and the block-list watch its last-acted list, with `.first()`.
            coEvery { settings.blockList } returns blockState
            // And the filter its peer-photo pass reads (ADR 2026-11.4ckq); a test that moves it stubs its own.
            coEvery { settings.contentFilteringEnabled } returns MutableStateFlow(true)
            coEvery { textModeration.classify(any(), any()) } returns TextVerdict.ALLOWED
            coEvery { messages.save(any()) } answers { saved += firstArg<MessageEntity>() }
            // Nothing is held for the quote check (ADR 2026-10.gpa3): a relaxed mock would answer a made-up row.
            coEvery { messages.find(any()) } returns null
            // Nor for the receive gates' sender read: a relaxed mock's "" would read as another sender holding every id.
            coEvery { messages.senderOf(any()) } returns null
            // And for the sealed reaction's conversation read: "" would place every target in no conversation of ours.
            coEvery { messages.conversationOf(any()) } returns null
            coEvery { messages.repliesAwaiting(any(), any(), any()) } returns emptyList()
            coEvery { messages.unsettledQuotes(any(), any()) } returns emptyList()
            coEvery { peers.find(any()) } returns null // default: no recipient key is known
            // No proof of key held (ADR 2026-09.g64k): relaxed, this would hand KeyExchange a mock frame to serve.
            coEvery { peers.profileFrame(any()) } returns null
            coEvery { blobs.bytes(any()) } returns null
            manager = build()
        }

        /** A manager over this rig's stores — the same phone's next build when [extraCapabilities] differs. */
        fun build(
            extraCapabilities: Long = 0L,
            groupCastsWired: Boolean = false,
            hereTicketed: (() -> Boolean)? = null,
            postQuantum: PostQuantumSwitch? = null,
            ratchet: RatchetSessions =
                RatchetSessions(
                    store = RatchetRepository(db.ratchetDao(), clock = { now }),
                    transact = db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } }, // send-path tests never derive
                    spkPrivFor = { null },
                ).let { real ->
                    val tap = rootChanges ?: return@let real
                    spyk(real).also { every { it.rootChanges } returns tap }
                },
            dmReAcks: DmReAckLedger = DmReAckLedger(),
            // The session set's answered-init writer (§3); null keeps none, as before.
            answeredInits: AnsweredInitWriter? = null,
            // The held ✓✓'s store; null keeps the manager's own over [db].
            heldReceiptStore: HeldReceiptStore? = null,
            // A lost database key's mark (revision 176); null keeps none, as before.
            databaseLoss: DatabaseLossMark? = null,
        ): MeshManager =
            MeshManager(
                transport = transport,
                messages = messages,
                receipts = receipts,
                groups = groups,
                reactions = reactions,
                pins = PinRepository(db.pinDao(), db),
                peers = peers,
                metPeers = MetPeerRepository(db.metPeerDao(), db),
                identity = identity,
                settings = settings,
                blobs = blobs,
                imageScreening = imageScreening,
                blobStore = blobStore,
                partials = partials,
                forwardStore = forwardStore,
                notifier = notifier,
                textModeration = textModeration,
                messageCrypto = me.crypto,
                ratchet = ratchet,
                groupRatchet = groupRatchet,
                groupRoots = groupRoots,
                scope = scope,
                metrics = metrics,
                // The relaxed settings mock is the journal: nothing here collects the totals, and a flush's
                // write is a no-op on it.
                ledger = ContributionLedger(journal = settings, selfId = { me.nodeId }, clock = { clockNow }),
                db = db,
                clock = { clockNow },
                publicChannel = { body ->
                    publicPosts += body
                    publicChannelRefusal
                },
                meshcorePublicChannel = { body, _ ->
                    meshcorePosts += body
                    meshcoreAnswer
                },
                meshcorePostsEnded = meshcoreEnds,
                commons = commons,
                extraCapabilities = extraCapabilities,
                directContacts = directContacts,
                meshcoreClaims = meshcoreClaims,
                groupCastsWired = groupCastsWired,
                hereTicketed = hereTicketed,
                postQuantum = postQuantum,
                dmReAcks = dmReAcks,
                answeredInits = answeredInits,
                heldReceiptStore = heldReceiptStore ?: HeldReceiptRepository(db),
                databaseLoss = databaseLoss,
            )

        /**
         * Binds the compact-DM seams as `di/MeshModule` does on a build with the LoRa plane: a sink recording every offer
         * into [loraOffers], and a pair seal (whose index the send path only tops up). Unbound, nothing is offered.
         */
        fun bindLora(target: MeshManager = manager) {
            val sink =
                object : LoraDirectSink {
                    override fun offer(
                        recipientId: String,
                        frameId: String,
                        sentAtMs: Long,
                        plaintext: ByteArray,
                        kind: DirectKind,
                    ) {
                        duringLoraOffer()
                        loraOffers += LoraOffer(recipientId, frameId, sentAtMs, plaintext, kind)
                    }
                }
            target.bindLoraDirect(sink = { sink }, seal = LoraDirectSeal(ownDhPrivate = { ByteArray(32) { 1 } }, clock = { clockNow }))
        }

        /**
         * Gives this phone a confirmed session with [p] — the state it holds once [p] has answered (ADR 2026-10.x9fa): a
         * ✓✓ or a reaction is sealed only as an answer, under a session the peer holds, never as a fresh init.
         */
        suspend fun answered(p: Party) {
            val prekey = RatchetEngine.PeerPrekey(1, RatchetCrypto.generateKeyPair().pub)
            val init = RatchetEngine().initiate(p.nodeId, ByteArray(32) { 1 }, p.bundle.dhPublicKey(), prekey, now)
            RatchetRepository(db.ratchetDao(), clock = { now }).commitSend(init.session.copy(confirmed = true), init.epoch)
        }

        /** Pins [p]'s real key under its nodeId, as the profile handler would once its profile arrives. */
        fun pin(p: Party) {
            coEvery { peers.find(p.nodeId) } returns PeerEntity(nodeId = p.nodeId, pubKey = p.bundle.encoded, updatedAt = 1L)
        }

        // The capabilities the last signed profile carried, as [stubProfileState] wires them (ADR 2026-11.264w).
        val ownProfileCapabilities = MutableStateFlow<Long?>(Protocol.LOCAL_CAPABILITIES)

        // The profile frame signed last, as [stubProfileState] wires it (#335): null until the start's seed keeps one.
        val ownProfileFrame = MutableStateFlow<WireEnvelope?>(null)

        /**
         * Wires the settings/identity reads [MeshManager.currentProfileEnvelope] and
         * [MeshManager.watchProfileChanges] make, with [displayName] and [publishedAt] as *live* state
         * rather than fixed stubs: the manager writes the publish stamp itself, and the frame id it then
         * builds is derived from it, so a relaxed mock (which swallows the write) could not show the id
         * moving. Returns the display-name flow the test edits.
         */
        fun stubProfileState(publishedAt: MutableStateFlow<Long>): MutableStateFlow<String> {
            coEvery { settings.displayName } returns displayName
            coEvery { settings.status } returns status
            coEvery { settings.avatarUpdatedAt } returns avatarUpdatedAt
            coEvery { settings.openToChat } returns openToChat
            coEvery { settings.loraBoard } returns loraBoard
            // start() also reads the open-to-chat cue's persisted state once, with .first().
            coEvery { settings.openToChatNamed } returns MutableStateFlow(emptySet())
            coEvery { settings.openToChatLastPostAt } returns MutableStateFlow(0L)
            coEvery { settings.ownAvatarHash } returns MutableStateFlow(null)
            // 0 keeps broadcastSealedProfile's early return in play: the sealed CTL_PROFILE half is a
            // separate carrier with its own test surface, and this case is about the cleartext frame id.
            coEvery { settings.profileVersion } returns MutableStateFlow(0L)
            coEvery { settings.profilePublishedAt } returns publishedAt
            // The capabilities the last signed profile carried (ADR 2026-11.264w): this build's, so a start republishes
            // only when a build changes them. A test of the first start after the upgrade sets it to null.
            coEvery { settings.ownProfileCapabilities } returns ownProfileCapabilities
            coEvery { settings.setOwnProfileCapabilities(any()) } answers {
                ownProfileCapabilities.value = firstArg()
                mockk(relaxed = true)
            }
            coEvery { settings.ownProfileFrame } returns ownProfileFrame
            coEvery { settings.setOwnProfileFrame(any()) } answers {
                ownProfileFrame.value = firstArg()
                mockk(relaxed = true)
            }
            // start() also runs the group-root mint and the local-storage sweep before it seeds the
            // profile; both read a settings flow with .first(), which throws on a relaxed mock's empty flow
            // and would abort the seeding coroutine before it ever reached the profile.
            coEvery { settings.spoolEnabled } returns MutableStateFlow(false)
            coEvery { settings.activeSpoolUrls } returns MutableStateFlow(emptySet())
            coEvery { settings.acceptedConversations } returns MutableStateFlow(emptySet())
            // And the restore flag (`finishRestore`), read first: without it the seeding coroutine died there, and
            // the watcher's own custody read used to seed the row in its place. That read no longer signs one.
            coEvery { settings.restorePending } returns MutableStateFlow(false)
            // setProfilePublishedAt returns DataStore's Preferences; the test only cares about the write.
            coEvery { settings.setProfilePublishedAt(any()) } answers {
                publishedAt.value = firstArg()
                mockk(relaxed = true)
            }
            coEvery { identity.publicKeyBundle() } returns me.bundle.encoded
            coEvery { identity.deviceTag() } returns "tag"
            coEvery { identity.currentPrekey(any()) } returns SignedPrekey(1, ByteArray(32), ByteArray(64), now)
            return displayName
        }

        /**
         * What [MeshManager.heal]'s basket reads beyond [stubProfileState]: the restore flag (`finishRestore`, which
         * [stubProfileState] stubs too, for the start's seeding pass) and the intro driver's two settings sets, which
         * the basket reads before its completion counter.
         */
        fun stubHealState() {
            coEvery { settings.restorePending } returns MutableStateFlow(false)
            coEvery { settings.pendingIntros } returns MutableStateFlow(emptySet())
            coEvery { settings.introGrace } returns MutableStateFlow(emptySet())
            coEvery { settings.pendingIntroRequests } returns MutableStateFlow(emptySet())
        }

        /**
         * Runs [MeshManager.heal] and waits for its basket job to end. A basket still under way is joined first: `heal`
         * launches none while one is active, and `healsCompleted` moves one statement before the job ends, so a heal right
         * after the count moved could land on the old job and run nothing.
         */
        suspend fun healAndAwait(on: MeshManager = manager) {
            val before = metrics.frames().healsCompleted.toInt()
            withContext(Dispatchers.Default) { withTimeout(AWAIT_MS) { on.healBasketJob?.join() } }
            on.heal()
            withContext(Dispatchers.Default) { withTimeout(AWAIT_MS) { on.healBasketJob?.join() } }
            await(before + 1) { metrics.frames().healsCompleted.toInt() }
        }

        /** Every PROFILE frame that reached custody, oldest first — what a late joiner would be re-served. */
        fun custodiedProfiles(): List<RelayEnvelope> = forwardStore.frames().map { it.envelope }.filter { it.type == FrameType.PROFILE }

        /** The `pqkeys` frames the manager flooded, with their wire (copies collapsed by id). */
        fun floodedPqKeys(): List<Pair<WireEnvelope, RelayEnvelope>> =
            transport.sent
                .mapNotNull { (wire, _) -> WireCodec.decodeEnvelope(wire.signed)?.let { wire to it } }
                .filter { it.second.type == FrameType.PQKEYS }
                .distinctBy { it.second.id }

        /**
         * Backs [identity]'s post-quantum members with a fake store: a KEM prekey [kemId] (its id moved by a test to
         * rotate), an ML-DSA key, and the publication it records — what `IdentityKeyStore` answers with post-quantum on.
         * [signFails] makes the signing seam throw, as a Keystore refusal would.
         */
        inner class PqKeysFake {
            val xi = ByteArray(PqCrypto.MLDSA_SEED_BYTES) { it.toByte() }
            val idkPub: ByteArray = PqCrypto.mlDsaPublicKey(xi)
            private val kemPubs = HashMap<Int, ByteArray>()

            // Read by the test and written on the manager's Default-dispatcher threads.
            @Volatile var kemId = 1

            @Volatile var published: PublishedPqKeys? = null

            @Volatile var floodOwed = false

            @Volatile var signFails = false

            @Volatile var markFails = false

            fun kemPub(id: Int): ByteArray = kemPubs.getOrPut(id) { PqCrypto.mlKemPublicKey(PqCrypto.mlKemNewSeed()) }

            init {
                coEvery { identity.currentPqPrekey(any()) } answers {
                    val pub = kemPub(kemId)
                    PqSignedPrekey(kemId, pub, me.crypto.signRaw(RatchetCrypto.pqspkSigningBytes(kemId, pub)), now)
                }
                coEvery { identity.pqPublishOwed() } answers { published?.kpkid != kemId }
                coEvery { identity.nextPqKeysVersion(any()) } answers { maxOf(firstArg<Long>(), (published?.version ?: 0L) + 1) }
                coEvery { identity.pqIdentityPublicKey() } returns idkPub
                coEvery { identity.pqSign(any()) } answers {
                    check(!signFails) { "the Keystore refused" }
                    PqCrypto.mlDsaSign(xi, firstArg())
                }
                coEvery { identity.recordPublishedPqKeys(any()) } answers {
                    published = firstArg()
                    floodOwed = true
                }
                coEvery { identity.pqFloodOwed() } answers { floodOwed }
                coEvery { identity.markPqKeysFlooded(any()) } answers {
                    if (markFails) throw KeystoreUnavailableException("the pqkeys flag", null)
                    if (published?.version == firstArg<Long>()) floodOwed = false
                }
                coEvery { identity.lastPublishedPqKeys() } answers { published }
            }
        }

        /** The PROFILE frames the manager actually put on the wire (flood copies collapsed by id). */
        fun floodedProfiles(): List<RelayEnvelope> =
            transport.sent
                .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                .filter { it.type == FrameType.PROFILE }
                .distinctBy { it.id }

        /** Every flood copy of the PROFILE frame [id] put on the wire — NOT collapsed, so a re-flood counts. */
        fun profileCopiesOnWire(id: String): Int =
            transport.sent.count { (wire, to) -> to == null && WireCodec.decodeEnvelope(wire.signed)?.id == id }

        /**
         * Takes [peer] out of the sighted set and brings it back — a Wi-Fi Aware edge peer across the linger.
         * `reachable` is a StateFlow and the manager's collector runs on a real thread, so two writes back to
         * back conflate into no change at all; the departure is given time to land before the return.
         */
        suspend fun flap(peer: Peer) {
            transport.sighted.value = transport.sighted.value - peer
            withContext(Dispatchers.Default) { delay(200) }
            transport.sighted.value = transport.sighted.value + peer
        }

        /**
         * Polls [have] until it reaches [count]. [MeshManager.start] builds its session scope on
         * [Dispatchers.Default] rather than the injected [scope]'s dispatcher, so the profile watcher runs
         * on a real thread and `advanceUntilIdle()` cannot see it — poll on that same real dispatcher
         * instead of virtual time. Waits on work that happens either way (a seed, a flood), never on the
         * behaviour under test, so a regression fails its assertion instead of stalling to the timeout.
         */
        suspend fun await(
            count: Int,
            have: () -> Int,
        ) = withContext(Dispatchers.Default) {
            withTimeout(AWAIT_MS) { while (have() < count) delay(POLL_MS) }
        }

        /**
         * Waits until [MeshManager.watchProfileChanges] is collecting. `start()` launches that watcher and
         * the custody seed as siblings on `Dispatchers.Default`, so awaiting the seed does not order the
         * watcher: an edit written before its `combine` subscribes arrives as that combine's *initial*
         * value, which the watcher takes as the state it starts from rather than an edit, and nothing
         * floods for it. The combine subscribes each input in its own coroutine, so one input subscribed says
         * nothing of the others: this waits on [SettingsStore.avatarUpdatedAt], [SettingsStore.displayName] and
         * [SettingsStore.loraDmEnabled] (the inner board combine's last input), none of which anything else in
         * the manager collects, so one subscriber each is the watcher.
         */
        suspend fun awaitProfileWatcher() {
            await(1) { avatarUpdatedAt.subscriptionCount.value }
            await(1) { displayName.subscriptionCount.value }
            await(1) { loraDmEnabled.subscriptionCount.value }
        }

        /** The distinct CHAT routing envelopes the manager originated (collapsing the flood + fast-fanout copies). */
        fun sentChatFrames(): List<RelayEnvelope> = sentFrames().filter { it.type == FrameType.CHAT }

        /** Every distinct routing envelope the manager originated (collapsing the flood + fast-fanout copies). */
        fun sentFrames(): List<RelayEnvelope> =
            transport.sent
                .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                .distinctBy { it.id }
    }

    // --- their LoRa radio has it (ADR 040's 2026-10-31 amendment) ---

    @Test
    fun aSeenCopyFromASenderOutsideTheSetIsNeverQueuedWhileASetSendersIs() =
        runTest(UnconfinedTestDispatcher()) {
            // The router's dedup hook (the session-set contract §4): a slot only for a set sender's copy, read off the
            // non-waiting snapshot, so a stranger's duplicates can't fill the queue ahead of a set peer's re-seal.
            val rig = Rig(backgroundScope)
            val stranger = party()
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { 0L }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                ).also { every { it.setPeersNow() } returns setOf(rig.bob.nodeId) }
            val manager = rig.build(ratchet = ratchet)

            fun field(name: String) = MeshManager::class.java.getDeclaredField(name).apply { isAccessible = true }
            field("seenCopiesOwnId").set(manager, rig.me.nodeId)
            field("seenCopies").set(manager, kotlinx.coroutines.channels.Channel<Any>(SEEN_COPY_BOUND))
            val queue =
                MeshManager::class.java
                    .getDeclaredMethod(
                        "queueSeenCopy",
                        WireEnvelope::class.java,
                        RelayEnvelope::class.java,
                        String::class.java,
                        TransportKind::class.java,
                    ).apply { isAccessible = true }
            val wire = WireEnvelope(relay = false, sig = ByteArray(64), signed = ByteArray(1))

            fun copy(from: String) =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "dm1",
                    senderId = from,
                    sentAt = 10L,
                    recipientId = rig.me.nodeId,
                    payload = ByteArray(1),
                )

            fun offer(from: String): Any? = queue.invoke(manager, wire, copy(from), "radio-peer", TransportKind.Other)

            assertEquals("a stranger's copy is not one to queue", true, offer(stranger.nodeId))
            assertEquals(1L, rig.metrics.seenCopyCounts().notSet)
            assertEquals(0L, rig.metrics.seenCopyCounts().queued)
            assertEquals("a set sender's copy is queued", true, offer(rig.bob.nodeId))
            assertEquals(1L, rig.metrics.seenCopyCounts().queued)
            repeat(100) { offer(stranger.nodeId) }
            assertEquals("a stranger's flood fills nothing", 0L, rig.metrics.seenCopyCounts().dropped)
            assertEquals(101L, rig.metrics.seenCopyCounts().notSet)
            assertEquals(1L, rig.metrics.seenCopyCounts().queued)
        }

    @Test
    fun theLoraPlanesRadioReachedEdgeIsStampedOnTheWallClockAnOnTimeAckWinsAndEmits() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val seen = mutableListOf<Map<String, LoraRadioReached>>()
            backgroundScope.launch { rig.manager.loraRadioReached.collect { seen += it } }

            rig.clockNow = 1_000L
            rig.manager.onLoraRadioReached("f1", "bob", late = false)
            rig.clockNow = 2_000L
            rig.manager.onLoraRadioReached("f1", "bob", late = true) // the re-probe's ack, or the same ack replayed
            rig.manager.onLoraRadioReached("f2", "bob", late = true)
            rig.clockNow = 3_000L
            rig.manager.onLoraRadioReached("f2", "bob", late = false) // a re-probe acked on time replaces the late replay

            val expected = mapOf("f1" to LoraRadioReached(1_000L, late = false), "f2" to LoraRadioReached(3_000L, late = false))
            val lateF2 = expected + ("f2" to LoraRadioReached(2_000L, late = true))
            assertEquals(expected, rig.manager.loraRadioReached.value)
            assertEquals(
                "emitted on each change: a repeat changes nothing, an on-time ack replaces a late one",
                listOf(emptyMap(), expected - "f2", lateF2, expected),
                seen,
            )
        }

    // --- moderation gate ---

    @Test
    fun flaggedTextIsBlockedOnSendInTheRoomAndNeitherStoredNorFlooded() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            coEvery { rig.textModeration.classify(any(), any()) } returns
                TextVerdict(allowed = false, category = TextVerdict.Category.TOXICITY)

            val ok = rig.manager.sendChat("something abusive")
            advanceUntilIdle()

            assertFalse("block-on-send: a flagged room message is refused", ok)
            assertTrue("nothing is persisted locally", rig.saved.isEmpty())
            assertTrue("and nothing hits the wire", rig.transport.sent.isEmpty())
            coVerify(exactly = 0) { rig.messages.save(any()) }
            coVerify(exactly = 1) { rig.textModeration.classify("something abusive", true) }
        }

    @Test
    fun aDmAndAGroupMessageAreNeverClassifiedOnTheWayOut() =
        runTest(UnconfinedTestDispatcher()) {
            // Only the public rooms screen what is sent (ADR 2026-10.9rh6): a private message's receivers
            // screen it and hide it behind their own Content filtering toggle.
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            coEvery { rig.textModeration.classify(any(), any()) } returns
                TextVerdict(allowed = false, category = TextVerdict.Category.TOXICITY)
            val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)

            assertTrue(rig.manager.sendChat("something abusive", recipientId = rig.bob.nodeId))
            assertTrue(rig.manager.sendChat("something abusive", group = group))
            advanceUntilIdle()

            assertEquals(2, rig.saved.size)
            assertTrue(rig.saved.all { it.moderation == MessageEntity.MODERATION_NONE })
            coVerify(exactly = 0) { rig.textModeration.classify(any(), any()) }
        }

    @Test
    fun aCallerMintedFrameIdIsTheStoredRowsIdOnEveryPath() =
        runTest(UnconfinedTestDispatcher()) {
            // The debug USB control mints the id so it can answer it; the row (and its frame) must carry exactly that.
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)
            val ids = List(3) { FrameId.new() }

            assertTrue(rig.manager.sendChat("room", frameId = ids[0]))
            assertTrue(rig.manager.sendChat("dm", recipientId = rig.bob.nodeId, frameId = ids[1]))
            assertTrue(rig.manager.sendChat("group", group = group, frameId = ids[2]))
            advanceUntilIdle()

            assertEquals(ids, rig.saved.map { it.id })
            assertTrue(
                "a malformed id is refused before anything is stored",
                runCatching { rig.manager.sendChat("x", frameId = "not-an-id") }.exceptionOrNull() is IllegalArgumentException,
            )
            assertEquals(3, rig.saved.size)
        }

    @Test
    fun aSharedPositionIsTakenOutOfTheTextBeforeAnyModeratorSeesIt() =
        runTest(UnconfinedTestDispatcher()) {
            // The room's lexical pass maps leet digits to letters, so a run of coordinates can spell a blocked
            // word (LexicalTextFilterTest pins one). The strip lives in `isTextFlagged`, which every send path
            // and the inbound classify go through, so one capture here covers all of them.
            val rig = Rig(backgroundScope)
            val classified = mutableListOf<String>()
            coEvery { rig.textModeration.classify(any(), any()) } answers {
                classified += firstArg<String>()
                TextVerdict.ALLOWED
            }

            assertTrue(rig.manager.sendChat("See you at the gate\ngeo:37.421998,-122.084000;u=12"))
            advanceUntilIdle()

            assertTrue(classified.isNotEmpty())
            assertEquals(listOf("See you at the gate"), classified.distinct())
            assertEquals("the body itself is stored whole", "See you at the gate\ngeo:37.421998,-122.084000;u=12", rig.saved.single().body)
        }

    @Test
    fun aPositionAloneIsNeverClassified() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            var classified = 0
            coEvery { rig.textModeration.classify(any(), any()) } answers {
                classified++
                TextVerdict(allowed = false, category = TextVerdict.Category.TOXICITY)
            }

            assertTrue(
                "numbers are not words; a moderator that would flag them is not asked",
                rig.manager.sendChat("geo:37.421998,-122.084000;u=12"),
            )
            advanceUntilIdle()

            assertEquals(0, classified)
            assertEquals(MessageEntity.MODERATION_NONE, rig.saved.single().moderation)
        }

    @Test
    fun aPublicPostIsScreenedByTheRoomModeratorOnce() =
        runTest(UnconfinedTestDispatcher()) {
            // `sendChat` infers the scope from the addressing shape, which for a post addressed to nobody
            // would say "not a room". A cleartext radio channel deserves the room moderator (profanity as well
            // as toxicity) at least as much as Nearby does. Once: the row is written directly, never
            // re-delivered through the inbound path.
            val rig = Rig(backgroundScope)
            val scopes = mutableListOf<Boolean>()
            coEvery { rig.textModeration.classify(any(), any()) } answers {
                scopes += secondArg<Boolean>()
                TextVerdict.ALLOWED
            }

            assertEquals(PublicPostOutcome.Queued, rig.manager.sendPublicPost(Conversations.MESHTASTIC, "hello mesh"))
            advanceUntilIdle()

            assertEquals(listOf(true), scopes)
        }

    @Test
    fun aFlaggedPublicPostIsBlockedBeforeItReachesTheBoard() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            coEvery { rig.textModeration.classify(any(), any()) } returns
                TextVerdict(allowed = false, category = TextVerdict.Category.TOXICITY)

            assertEquals(PublicPostOutcome.Blocked, rig.manager.sendPublicPost(Conversations.MESHTASTIC, "something abusive"))
            advanceUntilIdle()

            assertTrue("nothing is persisted locally", rig.saved.isEmpty())
            assertTrue("the board never sees it", rig.publicPosts.isEmpty())
            assertTrue("and nothing hits the wire", rig.transport.sent.isEmpty())
        }

    @Test
    fun aQueuedPublicPostIsHandedToTheBoardAsTypedAndStoredAsOurOwnRow() =
        runTest(UnconfinedTestDispatcher()) {
            // The board is handed the words and nothing else — the author's name never leaves this phone
            // (ADR 2026-09.9469) even when they have one — and the row is ours (no origin), on the LoRa
            // plane, with nothing of it crossing Knit's mesh.
            val rig = Rig(backgroundScope)
            rig.displayName.value = "Alice"

            assertEquals(PublicPostOutcome.Queued, rig.manager.sendPublicPost(Conversations.MESHTASTIC, "hello mesh"))
            advanceUntilIdle()

            assertEquals(listOf("hello mesh"), rig.publicPosts)
            val row = rig.saved.single()
            assertEquals(Conversations.MESHTASTIC, row.conversationId)
            assertEquals("hello mesh", row.body)
            assertEquals(rig.me.nodeId, row.senderId)
            assertNull("our own post, so no origin", row.originNode)
            assertEquals(DeliveryPlane.LoRa.code, row.receivedVia)
            assertTrue("nothing crosses Knit's mesh", rig.transport.sent.isEmpty())
            assertTrue("and nothing is custodied", rig.forwardStore.frames().isEmpty())
        }

    @Test
    fun aRefusedPublicPostStoresNothing() =
        runTest(UnconfinedTestDispatcher()) {
            // The composer keeps the draft and says why; a row that never reached the air would lie.
            val rig = Rig(backgroundScope)
            rig.publicChannelRefusal = PublicPostRefusal.TOO_SOON

            assertEquals(
                PublicPostOutcome.Refused(PublicPostRefusal.TOO_SOON),
                rig.manager.sendPublicPost(Conversations.MESHTASTIC, "hello mesh"),
            )
            advanceUntilIdle()

            assertEquals(listOf("hello mesh"), rig.publicPosts)
            assertTrue(rig.saved.isEmpty())
            assertTrue(rig.transport.sent.isEmpty())
        }

    @Test
    fun aMeshcorePostGoesThroughItsOwnBoardAndItsRowTakesTheIdItsReceiversKeyItOn() =
        runTest(UnconfinedTestDispatcher()) {
            // Routed by the room (security N13), and the own row is written under the id the board's answer names — the
            // stamp fixed at enqueue and `Knit xxxx: ` + the text — so a re-air of it lands here (lora N4, security N5).
            val rig = Rig(backgroundScope)
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-row-7")

            assertEquals(PublicPostOutcome.Queued, rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "hello mesh"))
            advanceUntilIdle()

            assertEquals(listOf("hello mesh"), rig.meshcorePosts)
            assertTrue("never the Meshtastic board", rig.publicPosts.isEmpty())
            val row = rig.saved.single()
            assertEquals("mc-row-7", row.id)
            assertEquals(Conversations.MESHCORE_PUBLIC, row.conversationId)
            assertEquals(rig.me.nodeId, row.senderId)
            assertNull("our own post, so no origin", row.originNode)
            assertEquals(DeliveryPlane.LoRa.code, row.receivedVia)
            assertTrue("nothing crosses Knit's mesh", rig.transport.sent.isEmpty())
            assertTrue("and nothing is custodied", rig.forwardStore.frames().isEmpty())
        }

    @Test
    fun aMeshtasticRoomPostNeverReachesTheMeshcoreBoard() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)

            rig.manager.sendPublicPost(Conversations.MESHTASTIC, "hello mesh")
            advanceUntilIdle()

            assertEquals(listOf("hello mesh"), rig.publicPosts)
            assertTrue(rig.meshcorePosts.isEmpty())
        }

    @Test
    fun aRefusedMeshcorePostStoresNothingAndKeepsItsReason() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.meshcoreAnswer = PublicChannelAnswer.Refused(PublicPostRefusal.NOT_SET_UP)

            assertEquals(
                PublicPostOutcome.Refused(PublicPostRefusal.NOT_SET_UP),
                rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "hello mesh"),
            )
            advanceUntilIdle()

            assertTrue(rig.saved.isEmpty())
            assertTrue(rig.transport.sent.isEmpty())
        }

    @Test
    fun aPublicPostOutsideTheBridgedRoomsReachesNoBoard() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)

            assertEquals(
                PublicPostOutcome.Refused(PublicPostRefusal.NO_BOARD),
                rig.manager.sendPublicPost(Conversations.NEARBY, "hello mesh"),
            )

            assertTrue(rig.publicPosts.isEmpty())
            assertTrue(rig.meshcorePosts.isEmpty())
            assertTrue(rig.saved.isEmpty())
        }

    @Test
    fun aMeshcorePostThatEndedWithoutAiringMarksItsOwnRow() =
        runTest(UnconfinedTestDispatcher()) {
            // The plane's ends are a hot flow with no replay, collected from the start: never sent (`STALE`) and
            // given up at the write, which may have aired, are marked apart — and nothing resends either.
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            val marked = mutableListOf<Pair<String, Boolean>>()
            coEvery { rig.messages.markPublicPostEnded(any(), any(), any()) } answers {
                synchronized(marked) { marked += firstArg<String>() to thirdArg<Boolean>() }
                true
            }
            rig.manager.start()
            // The session runs on its own dispatcher: an end emitted before its collector subscribes would be lost, as
            // the plane's are for a collector that is not there yet.
            rig.await(1) { rig.meshcoreEnds.subscriptionCount.value }

            rig.meshcoreEnds.emit(PublicPostEnd("mc-row-1", neverSent = true))
            rig.meshcoreEnds.emit(PublicPostEnd("mc-row-2", neverSent = false))
            rig.await(2) { synchronized(marked) { marked.size } }

            assertEquals(listOf("mc-row-1" to true, "mc-row-2" to false), synchronized(marked) { marked.toList() })
            coVerify { rig.messages.markPublicPostEnded("mc-row-1", rig.me.nodeId, true) }
            assertTrue("nothing is resent", rig.meshcorePosts.isEmpty())
            rig.manager.stop()
        }

    @Test
    fun anEndThatOutranItsOwnRowsSaveStillMarksIt() =
        runTest(UnconfinedTestDispatcher()) {
            // The pacer can give a post up at the write before `sendPublicPost` has saved its row: the end finds no row, is
            // held, and the save marks it.
            val rig = Rig(backgroundScope)
            coEvery { rig.messages.markPublicPostEnded(any(), any(), any()) } returns false
            rig.manager.markPublicPostEnded(PublicPostEnd("mc-row-9", neverSent = false))
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-row-9")

            rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "hello mesh")
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-row-10")
            rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "hello again")

            coVerify(exactly = 2) { rig.messages.markPublicPostEnded("mc-row-9", rig.me.nodeId, false) }
            coVerify(exactly = 0) { rig.messages.markPublicPostEnded("mc-row-10", any(), any()) }
        }

    // --- MeshCore One reactions in the MeshCore room (ADR 2026-11.gsqu's 2026-11-21 amendment) ---

    private val boardName = MeshcoreHandle("Knit 1a2b".encodeToByteArray())

    /** Backs the reaction reads and writes [MeshManager.sendMeshcoreReaction] makes with a map, last writer winning. */
    private fun Rig.backReactions(): MutableMap<Pair<String, String>, ReactionEntity> {
        val held = ConcurrentHashMap<Pair<String, String>, ReactionEntity>()
        coEvery { reactions.currentEmoji(any(), any()) } answers { held[firstArg<String>() to secondArg<String>()]?.emoji }
        coEvery { reactions.apply(any()) } answers {
            val next = firstArg<ReactionEntity>()
            val key = next.messageId to next.reactorNodeId
            val current = held[key]
            if (current != null && next.updatedAt <= current.updatedAt) {
                false
            } else {
                held[key] = next
                current?.emoji != next.emoji
            }
        }
        return held
    }

    /** A MeshCore room row [find] answers for: a heard post under [name] unless [mine]. */
    private fun Rig.meshcoreRow(
        id: String,
        tag: String? = "b45pc4ek",
        name: String? = "Alice",
        mine: Boolean = false,
        conversationId: String = Conversations.MESHCORE_PUBLIC,
        moderation: Int = MessageEntity.MODERATION_NONE,
    ): MessageEntity {
        val row =
            MessageEntity(
                id = id,
                senderId = me.nodeId,
                conversationId = conversationId,
                body = "see you at the trailhead",
                sentAt = 1L,
                originNode = if (mine) null else MeshPostOrigin.MESHCORE_NODE,
                originName = if (mine) null else name,
                moderation = moderation,
                meshcoreTag = tag,
            )
        coEvery { messages.find(id) } returns row
        coEvery { messages.conversationOf(id) } returns conversationId
        return row
    }

    @Test
    fun aMeshcoreReactionToAHeardPostAirsMeshcoreOnesTextAndWritesNoRow() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val held = rig.backReactions()
            rig.meshcoreRow("mc-heard")

            assertEquals(MeshcoreReactionOutcome.Queued, rig.manager.sendMeshcoreReaction("mc-heard", "👍", boardName))

            assertEquals("the current order, the claimed name, the row's tag", listOf("@[Alice]👍\nb45pc4ek"), rig.meshcorePosts)
            assertEquals("👍", held["mc-heard" to rig.me.nodeId]?.emoji)
            assertTrue("a reaction is never a row", rig.saved.isEmpty())
            assertTrue("never a Knit frame", rig.transport.sent.isEmpty())
            assertTrue(rig.publicPosts.isEmpty())
        }

    @Test
    fun aMeshcoreReactionToOurOwnPostNamesTheBoardTheConsentWasGivenUnder() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.backReactions()
            rig.meshcoreRow("mc-own", tag = "0123abcd", mine = true)

            assertEquals(MeshcoreReactionOutcome.Queued, rig.manager.sendMeshcoreReaction("mc-own", "🎉", boardName))

            assertEquals(listOf("@[Knit 1a2b]🎉\n0123abcd"), rig.meshcorePosts)
        }

    @Test
    fun tappingOurOwnMeshcoreReactionRemovesItHereAndAirsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val held = rig.backReactions()
            rig.meshcoreRow("mc-heard")
            rig.manager.sendMeshcoreReaction("mc-heard", "👍", boardName)
            rig.clockNow += 1

            assertEquals(MeshcoreReactionOutcome.RemovedHere, rig.manager.sendMeshcoreReaction("mc-heard", "👍", boardName))

            assertNull(held["mc-heard" to rig.me.nodeId]?.emoji)
            assertEquals("only the add aired", 1, rig.meshcorePosts.size)
        }

    @Test
    fun aRefusedMeshcoreReactionPutsBackWhatWeShowedBefore() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val held = rig.backReactions()
            rig.meshcoreRow("mc-heard")
            rig.manager.sendMeshcoreReaction("mc-heard", "❤️", boardName)
            rig.clockNow += 1 // a later tap, so its optimistic write is newer and really lands before the refusal
            rig.meshcoreRow("mc-fresh", tag = "0123abcd")
            rig.meshcoreAnswer = PublicChannelAnswer.Refused(PublicPostRefusal.TOO_SOON) // the shared 30 s floor

            assertEquals(
                MeshcoreReactionOutcome.Refused(PublicPostRefusal.TOO_SOON),
                rig.manager.sendMeshcoreReaction("mc-heard", "👍", boardName),
            )
            assertEquals(
                MeshcoreReactionOutcome.Refused(PublicPostRefusal.TOO_SOON),
                rig.manager.sendMeshcoreReaction("mc-fresh", "👍", boardName),
            )

            // The optimistic 👍 landed first, then the refusal put the ❤️ back over it.
            coVerify { rig.reactions.apply(ReactionEntity("mc-heard", rig.me.nodeId, "👍", rig.clockNow)) }
            assertEquals("the earlier emoji is back", "❤️", held["mc-heard" to rig.me.nodeId]?.emoji)
            assertNull("and none where there was none", held["mc-fresh" to rig.me.nodeId]?.emoji)
        }

    @Test
    fun aPostMeshcoreOneCannotNameTakesNoReaction() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.backReactions()
            rig.meshcoreRow("untagged", tag = null) // stored before v38
            rig.meshcoreRow("flagged", moderation = MessageEntity.MODERATION_TEXT_FLAGGED)
            rig.meshcoreRow("unnamed", name = null)
            rig.meshcoreRow("bracketed", name = "a]b") // a name the token can't carry
            rig.meshcoreRow("nearby", conversationId = Conversations.NEARBY)
            rig.meshcoreRow("meshtastic", conversationId = Conversations.MESHTASTIC)

            for (id in listOf("untagged", "flagged", "unnamed", "bracketed", "nearby", "meshtastic", "not-held")) {
                assertEquals(id, MeshcoreReactionOutcome.Unaddressable, rig.manager.sendMeshcoreReaction(id, "👍", boardName))
            }
            // On a post that could take a reaction, so only the emoji refuses it.
            rig.meshcoreRow("addressable")
            assertEquals(
                "two emoji are no reaction",
                MeshcoreReactionOutcome.Unaddressable,
                rig.manager.sendMeshcoreReaction("addressable", "👍👍", boardName),
            )

            assertTrue(rig.meshcorePosts.isEmpty())
            coVerify(exactly = 0) { rig.reactions.apply(any()) }
        }

    @Test
    fun aMeshcoreReactionThatNeverAiredIsPutBackAndMarksNoRow() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val held = rig.backReactions()
            coEvery { rig.messages.markPublicPostEnded(any(), any(), any()) } returns false
            rig.meshcoreRow("mc-a")
            rig.meshcoreRow("mc-b", tag = "0123abcd")
            rig.manager.sendMeshcoreReaction("mc-a", "❤️", boardName)
            rig.clockNow += 1
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-react-a")
            rig.manager.sendMeshcoreReaction("mc-a", "👍", boardName)
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-react-b")
            rig.manager.sendMeshcoreReaction("mc-b", "👍", boardName)

            assertEquals("👍", held["mc-a" to rig.me.nodeId]?.emoji)

            rig.manager.markPublicPostEnded(PublicPostEnd("mc-react-a", neverSent = true))
            // Given up at the write: it may have aired, so it stays.
            rig.manager.markPublicPostEnded(PublicPostEnd("mc-react-b", neverSent = false))

            assertEquals("never aired: the earlier emoji is back", "❤️", held["mc-a" to rig.me.nodeId]?.emoji)
            assertEquals("👍", held["mc-b" to rig.me.nodeId]?.emoji)
            coVerify(exactly = 0) { rig.messages.markPublicPostEnded(any(), any(), any()) }
            // Nor is a reaction's end held for a row: a post later saved under that id is not marked by it.
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-react-a")
            rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "hello mesh")
            coVerify(exactly = 0) { rig.messages.markPublicPostEnded(any(), any(), any()) }
        }

    @Test
    fun aMeshcoreReactionEndedBeforeItWasRecordedIsStillPutBack() =
        runTest(UnconfinedTestDispatcher()) {
            // The pacer can give the reaction up at the write before `sendMeshcoreReaction` records it: the end waits as a
            // post's would, and the record takes it.
            val rig = Rig(backgroundScope)
            val held = rig.backReactions()
            coEvery { rig.messages.markPublicPostEnded(any(), any(), any()) } returns false
            rig.meshcoreRow("mc-a")
            rig.manager.markPublicPostEnded(PublicPostEnd("mc-react-z", neverSent = true))
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-react-z")

            assertEquals(MeshcoreReactionOutcome.Queued, rig.manager.sendMeshcoreReaction("mc-a", "👍", boardName))

            assertNull("never aired: nothing is shown", held["mc-a" to rig.me.nodeId]?.emoji)
            // Taken, not left for a post: one later saved under that id is not marked by it.
            rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "hello mesh")
            coVerify(exactly = 1) { rig.messages.markPublicPostEnded("mc-react-z", any(), any()) }
        }

    @Test
    fun aMeshcoreReactionTheOutgoingModeratorFlagsIsBlockedAndChangesNothing() =
        runTest(UnconfinedTestDispatcher()) {
            // The token carries the target's chosen name under ours: screened as a room post is on the way out.
            val rig = Rig(backgroundScope)
            val held = rig.backReactions()
            rig.meshcoreRow("mc-heard", name = "Slurname")
            coEvery { rig.textModeration.classify(any(), any()) } returns
                TextVerdict(allowed = false, category = TextVerdict.Category.TOXICITY)

            assertEquals(MeshcoreReactionOutcome.Blocked, rig.manager.sendMeshcoreReaction("mc-heard", "👍", boardName))

            assertTrue(rig.meshcorePosts.isEmpty())
            assertNull(held["mc-heard" to rig.me.nodeId])
        }

    @Test
    fun ourMeshcorePostKeepsTheTagItsBoardAnswered() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-row-7", tag = "b45pc4ek")

            rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "hello mesh")

            assertEquals("b45pc4ek", rig.saved.single().meshcoreTag)
        }

    /**
     * A MeshCore reply (ADR 2026-11.gsqu's 2026-12-05 amendment) airs its `@[name] ` prefix with the words, while our row
     * keeps the words and the quote for its card; the row id and the tag stay the board's answer over the aired text.
     */
    @Test
    fun ourMeshcoreReplyAirsItsPrefixAndKeepsTheWordsAndTheQuote() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.meshcoreAnswer = PublicChannelAnswer.Queued("mc-row-8", tag = "b45pc4ek")
            val ref = ReplyRef(messageId = "mc-heard", authorId = "", author = "Alice", snippet = "Heading to the trailhead")

            rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "@[Alice] on my way", reply = PublicPostReply("@[Alice] ", ref))

            assertEquals(listOf("@[Alice] on my way"), rig.meshcorePosts)
            val row = rig.saved.single()
            assertEquals("mc-row-8", row.id)
            assertEquals("b45pc4ek", row.meshcoreTag)
            assertEquals("on my way", row.body)
            assertEquals(ref, row.replyRef())
        }

    @Test
    fun aReplyWhosePrefixDidNotAirKeepsNoQuote() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val ref = ReplyRef(messageId = "mc-heard", authorId = "", author = "Alice", snippet = "hi")

            rig.manager.sendPublicPost(Conversations.MESHCORE_PUBLIC, "on my way", reply = PublicPostReply("@[Alice] ", ref))
            rig.manager.sendPublicPost(Conversations.MESHTASTIC, "@[Alice] hi", reply = PublicPostReply("@[Alice] ", ref))

            assertEquals(listOf("on my way", "@[Alice] hi"), rig.saved.map { it.body })
            assertTrue(rig.saved.all { it.replyToId == null })
        }

    @Test
    fun aKnitReactionToABridgedRoomsPostSendsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            // A bridged room's row id is derivable from the air: a Knit flood naming one would tell every Knit node what we
            // reacted to.
            val rig = Rig(backgroundScope)
            rig.meshcoreRow("mc-heard")
            rig.meshcoreRow("mt-heard", conversationId = Conversations.MESHTASTIC)

            rig.manager.sendReaction("mc-heard", "👍")
            rig.manager.sendReaction("mt-heard", "👍")
            advanceUntilIdle()

            assertTrue(rig.transport.sent.isEmpty())
            assertTrue(rig.forwardStore.frames().isEmpty())
            coVerify(exactly = 0) { rig.reactions.apply(any()) }
        }

    // --- the commons (docs/SPOOL_PROTOCOL.md §7.4) ---

    private val roomSecret = ByteArray(32) { (it + 3).toByte() }
    private val roomId = Conversations.commonsIdFor(hex(ScopeCrypto.commonsScopeId(roomSecret)))

    @Test
    fun aCommonsPostIsStoredWithItsSignedBytesAndNeverLeavesForTheRadios() =
        runTest(UnconfinedTestDispatcher()) {
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)

            assertTrue(rig.manager.sendCommons(roomId, "dinner at 7?", emptyList(), null))
            advanceUntilIdle()

            val (row, sig, signed) = store.posted.single()
            assertEquals(roomId, row.conversationId)
            assertEquals(rig.me.nodeId, row.senderId)
            assertEquals(DeliveryPlane.Internet.code, row.receivedVia)
            assertEquals("dinner at 7?", row.body)
            // The bytes the plane will re-seal on every round: our signature over a `commons` frame naming the room.
            assertTrue(MessageCrypto.verify(rig.me.bundle, sig, signed))
            val env = checkNotNull(WireCodec.decodeEnvelope(signed))
            assertEquals(FrameType.COMMONS, env.type)
            assertEquals(row.id, env.id)
            val post = checkNotNull(WireCodec.decodePayload<CommonsPost>(env.payload))
            assertArrayEquals(ScopeCrypto.commonsScopeId(roomSecret), post.scope)
            val chat = checkNotNull(post.chat)
            assertEquals("dinner at 7?", chat.body)
            assertNull(chat.enc)
            assertNull(post.reaction)
            // Spool only: nothing originated, nothing custodied, and the row went through the commons store.
            assertTrue(rig.transport.sent.isEmpty())
            assertTrue(rig.transport.fastFanouts.isEmpty())
            assertTrue(rig.forwardStore.frames().isEmpty())
            assertTrue(rig.saved.isEmpty())
        }

    // --- formatting (ADR 2026-10.p95v) ---

    private val bold = listOf(StyleSpan(8, 12, BodyStyle.BOLD))

    @Test
    fun aRoomPostsStylesAreStoredAndRideTheRoomField() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)

            assertTrue(rig.manager.sendChat("make it bold", styles = bold + StyleSpan(40, 50, BodyStyle.ITALIC)))
            advanceUntilIdle()

            assertEquals("normalised against the text: the span past its end is gone", "[[8,4,0]]", rig.saved.single().styles)
            assertEquals(bold, WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.styles)
        }

    @Test
    fun anUnformattedSendStoresAndCarriesNoStyles() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)

            assertTrue(rig.manager.sendChat("make it bold"))
            advanceUntilIdle()

            assertNull(rig.saved.single().styles)
            val payload = rig.sentChatFrames().single().payload
            assertEquals(emptyList<StyleSpan>(), WireCodec.decodePayload<ChatContent>(payload)!!.styles)
            assertArrayEquals("the room payload is the bytes it was", WireCodec.encodePayload(ChatContent(body = "make it bold")), payload)
        }

    /**
     * `sendChat` takes spans indexed against exactly the text it is handed and never rebases them: the caller trims and
     * rebases first. Spans given against the final text land unchanged, and only what runs past its end is clipped.
     */
    @Test
    fun aDmsStylesAreSealedNeverOnTheShellAndIndexedAgainstTheTextAsGiven() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val text = "  make it bold"
            val styles = listOf(StyleSpan(0, 2, BodyStyle.ITALIC), StyleSpan(10, 30, BodyStyle.BOLD))

            assertTrue(rig.manager.sendChat(text, recipientId = rig.bob.nodeId, styles = styles))
            advanceUntilIdle()

            val expected = listOf(StyleSpan(0, 2, BodyStyle.ITALIC), StyleSpan(10, 14, BodyStyle.BOLD))
            assertEquals("[[0,2,1],[10,4,0]]", rig.saved.single().styles)
            val frame = rig.sentChatFrames().single()
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            assertEquals("the cleartext shell carries none", emptyList<StyleSpan>(), content.styles)
            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
            assertEquals(
                expected,
                rig.bob.crypto
                    .open(content.enc!!, header, rig.bob.nodeId)!!
                    .styles,
            )
        }

    /** A reset's re-seal reads the row back through `sealedContent`, so it carries the styles the first seal did. */
    @Test
    fun aResealCarriesTheRowsStyles() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            assertTrue(rig.manager.sendChat("make it bold", recipientId = rig.bob.nodeId, styles = bold))
            advanceUntilIdle()
            val row = rig.saved.single()
            rig.transport.sent.clear()

            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(row)
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()

            val again = rig.sentChatFrames().single()
            assertEquals("the re-seal goes out under the original id", row.id, again.id)
            val enc = WireCodec.decodePayload<ChatContent>(again.payload)!!.enc!!
            val header = MessageCrypto.header(again.id, rig.me.nodeId, again.sentAt, rig.bob.nodeId)
            assertEquals(
                bold,
                rig.bob.crypto
                    .open(enc, header, rig.bob.nodeId)!!
                    .styles,
            )
        }

    /** ADR 054's room is counted with the styles' bytes: a body that leaves room for exactly one ack leaves none styled. */
    @Test
    fun aStyledDmsInlineAckRoomCountsItsStyles() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val text = "x".repeat(LoraSizeHint.DM_BODY_BYTES - INLINE_ACK_BYTES)

            rig.manager.dmAcks.hold(rig.bob.nodeId, "in-1".padEnd(22, 'x'))
            assertTrue(rig.manager.sendChat(text, recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            assertTrue(
                "unstyled, the one ack fits",
                rig.manager.dmAcks
                    .pending(rig.bob.nodeId)
                    .isEmpty(),
            )

            rig.manager.dmAcks.hold(rig.bob.nodeId, "in-2".padEnd(22, 'x'))
            assertTrue(rig.manager.sendChat(text, recipientId = rig.bob.nodeId, styles = listOf(StyleSpan(0, 4, BodyStyle.BOLD))))
            advanceUntilIdle()
            assertEquals("styled, it waits for its own tick", listOf("in-2".padEnd(22, 'x')), rig.manager.dmAcks.pending(rig.bob.nodeId))
        }

    @Test
    fun aCommonsPostsStylesRideItsChatAndItsRow() =
        runTest(UnconfinedTestDispatcher()) {
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)

            assertTrue(rig.manager.sendCommons(roomId, "make it bold", emptyList(), null, styles = bold))
            advanceUntilIdle()

            val (row, _, signed) = store.posted.single()
            assertEquals("[[8,4,0]]", row.styles)
            val post = checkNotNull(WireCodec.decodePayload<CommonsPost>(checkNotNull(WireCodec.decodeEnvelope(signed)).payload))
            assertEquals(bold, checkNotNull(post.chat).styles)
        }

    @Test
    fun aCommonsPostIsNeverClassifiedOnTheWayOutAndARoomThisDeviceIsNotInRefusesIt() =
        runTest(UnconfinedTestDispatcher()) {
            // A commons lives on a private spool, so like a DM its members screen what arrives (ADR 2026-10.9rh6).
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)
            coEvery { rig.textModeration.classify(any(), any()) } returns
                TextVerdict(allowed = false, category = TextVerdict.Category.TOXICITY)

            assertTrue(rig.manager.sendCommons(roomId, "something vile", emptyList(), null))
            assertFalse(rig.manager.sendCommons(Conversations.commonsIdFor("ff".repeat(32)), "hello?", emptyList(), null))
            advanceUntilIdle()

            assertEquals(listOf("something vile"), store.posted.map { it.first.body })
            assertTrue(rig.transport.sent.isEmpty())
            coVerify(exactly = 0) { rig.textModeration.classify(any(), any()) }
        }

    @Test
    fun aCommonsAttachmentIsSealedToItsOwnKeyWithItsTypeAndNameAndNeverLeavesForTheRadios() =
        runTest(UnconfinedTestDispatcher()) {
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)
            val plainHash = "ab".repeat(32)
            coEvery { rig.blobs.bytes(plainHash) } returns "raw-pdf-bytes".toByteArray()
            val file = AttachmentStore.Ingested(hash = plainHash, mime = "application/pdf", name = "menu.pdf", sizeBytes = 3_000_000)

            assertTrue(rig.manager.sendCommons(roomId, "menu", emptyList(), null, file))
            advanceUntilIdle()

            val (row, _, signed) = store.posted.single()
            val chat = checkNotNull(WireCodec.decodePayload<CommonsPost>(checkNotNull(WireCodec.decodeEnvelope(signed)).payload)?.chat)
            // The blob is the ciphertext under a fresh key: its address names nothing a holder of the PDF could compute.
            val ctHash = checkNotNull(chat.attachmentHash)
            assertNotEquals(plainHash, ctHash)
            coVerify { rig.blobs.insert(ctHash, "application/pdf", any()) }
            assertEquals(ctHash, row.attachmentHash)
            assertEquals(plainHash, row.attachmentPlainHash)
            assertEquals(checkNotNull(chat.attachmentKey), row.attachmentKey)
            assertEquals("application/pdf", chat.attachmentMime)
            assertEquals("menu.pdf", chat.attachmentName)
            assertEquals("menu.pdf", row.attachmentName)
            assertEquals(3_000_000L, chat.attachmentSize)
            assertNull(chat.enc)
            assertTrue(rig.transport.sent.isEmpty())
            assertTrue(rig.forwardStore.frames().isEmpty())
        }

    @Test
    fun aRoomPictureReusedInACommonsIsSealedFreshNeverPostedUnderItsPlaintextAddress() =
        runTest(UnconfinedTestDispatcher()) {
            // ADR 2026-10.mptm hands a picture this phone holds from the Nearby room its key-less identity; the room's
            // post must not name that (ADR 2026-10.xhfr), and one with no key would be refused by every member, us too.
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)
            val plainHash = "cd".repeat(32)
            coEvery { rig.blobs.exists(plainHash) } returns true
            coEvery { rig.blobs.bytes(plainHash) } returns "raw-image-bytes".toByteArray()
            val held = AttachmentIdentities.Held(hash = plainHash, key = null, mime = "image/jpeg", animated = false, plainHash = plainHash)
            val photo = AttachmentStore.Ingested(hash = plainHash, mime = "image/jpeg", reuse = held)

            assertTrue(rig.manager.sendCommons(roomId, "look", emptyList(), null, photo))
            advanceUntilIdle()

            val frame = checkNotNull(WireCodec.decodeEnvelope(store.posted.single().third))
            val chat = checkNotNull(WireCodec.decodePayload<CommonsPost>(frame.payload)?.chat)
            assertNotEquals(plainHash, chat.attachmentHash)
            assertNotNull(chat.attachmentKey)
            assertTrue(ScopeFrames.pushableToCommons(frame, rig.me.nodeId, ScopeCrypto.commonsScopeId(roomSecret)))
        }

    @Test
    fun aCommonsReactionIsPostedIntoTheRoomSignedAndNeverTakesTheMeshPath() =
        runTest(UnconfinedTestDispatcher()) {
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)
            val target = FrameId.new()

            assertTrue(rig.manager.sendCommonsReaction(roomId, target, "👍"))
            advanceUntilIdle()

            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity(target, rig.me.nodeId, "👍", rig.now)) }
            val (messageId, frame) = store.reacted.single()
            assertEquals(target, messageId)
            assertTrue(MessageCrypto.verify(rig.me.bundle, frame.sig, frame.signed))
            assertEquals(FrameType.COMMONS, frame.envelope.type)
            val post = checkNotNull(WireCodec.decodePayload<CommonsPost>(frame.envelope.payload))
            assertArrayEquals(ScopeCrypto.commonsScopeId(roomSecret), post.scope)
            assertNull(post.chat)
            assertEquals(ReactionContent(target, "👍"), post.reaction)
            assertTrue(ScopeFrames.pushableToCommons(frame.envelope, rig.me.nodeId, ScopeCrypto.commonsScopeId(roomSecret)))
            // Neither the sealed nor the cleartext form, and nothing for the radios or custody.
            assertTrue(rig.transport.sent.isEmpty())
            assertTrue(rig.sentReactionFrames().isEmpty())
            assertTrue(rig.forwardStore.frames().isEmpty())
            assertTrue(store.posted.isEmpty())
        }

    @Test
    fun aCommonsReactionOnTheEmojiAlreadyChosenRetractsAndARoomThisDeviceIsNotInRefusesIt() =
        runTest(UnconfinedTestDispatcher()) {
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)
            val target = FrameId.new()
            coEvery { rig.reactions.currentEmoji(target, rig.me.nodeId) } returns "👍"

            assertTrue(rig.manager.sendCommonsReaction(roomId, target, "👍"))
            assertFalse(rig.manager.sendCommonsReaction(Conversations.commonsIdFor("ff".repeat(32)), target, "👍"))
            assertFalse(rig.manager.sendCommonsReaction(roomId, target, "👍".repeat(17)))
            advanceUntilIdle()

            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity(target, rig.me.nodeId, null, rig.now)) }
            val post =
                checkNotNull(
                    WireCodec.decodePayload<CommonsPost>(
                        store.reacted
                            .single()
                            .second.envelope.payload,
                    ),
                )
            assertEquals(ReactionContent(target, null), post.reaction)
        }

    @Test
    fun aCommonsMemberIsRecordedAndBecomesAnAcceptedContactButNeverOurselves() =
        runTest(UnconfinedTestDispatcher()) {
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)

            rig.manager.onCommonsMember(roomId, rig.bob.nodeId)
            rig.manager.onCommonsMember(roomId, rig.me.nodeId)
            advanceUntilIdle()

            assertEquals(listOf(roomId to rig.bob.nodeId), store.members)
            // Accepted as the commons' (ADR 2026-11.xp6d): marked, so never a direct contact the presence key goes to.
            coVerify(exactly = 1) { rig.settings.acceptFromCommons(rig.bob.nodeId) }
            coVerify(exactly = 0) { rig.settings.acceptFromCommons(rig.me.nodeId) }
            coVerify(exactly = 0) { rig.settings.accept(any()) }
        }

    @Test
    fun aCommonsMemberIsAcceptedOnTheirFirstSightingOnly() =
        runTest(UnconfinedTestDispatcher()) {
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)

            repeat(3) { rig.manager.onCommonsMember(roomId, rig.bob.nodeId) }
            advanceUntilIdle()

            // Every sighting is still recorded (it stamps the latest), but only the first made a contact.
            assertEquals(3, store.members.size)
            coVerify(exactly = 1) { rig.settings.acceptFromCommons(rig.bob.nodeId) }
        }

    @Test
    fun aRemovedCommonsMemberIsNotReacceptedWhenARestartRepullsTheRoom() =
        runTest(UnconfinedTestDispatcher()) {
            // Bob was a member before, and the user has since removed him from contacts (ADR 2026-09.adgd).
            val store = FakeCommonsStore(roomId, roomSecret)
            val rig = Rig(backgroundScope, commons = store)
            store.members += roomId to rig.bob.nodeId

            rig.manager.onCommonsMember(roomId, rig.bob.nodeId)
            advanceUntilIdle()

            coVerify(exactly = 0) { rig.settings.acceptFromCommons(any()) }
            coVerify(exactly = 0) { rig.settings.accept(any()) }
        }

    @Test
    fun cancelIntroWithdrawsThePendingIntroAndKeepsGrace() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carolId = "c".repeat(8)
            coEvery { rig.settings.pendingIntros } returns MutableStateFlow(setOf("${rig.bob.nodeId}|1000"))
            coEvery { rig.settings.introGrace } returns MutableStateFlow(setOf("$carolId|${Long.MAX_VALUE}"))
            coEvery { rig.settings.pendingIntroRequests } returns MutableStateFlow(emptySet())

            rig.manager.cancelIntro(rig.bob.nodeId)

            coVerify(exactly = 1) { rig.settings.setIntroState(emptySet(), setOf("$carolId|${Long.MAX_VALUE}"), emptySet()) }
        }

    @Test
    fun importingAnIPhonesCodeRegistersNoIntro() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            coEvery { rig.settings.pendingIntros } returns MutableStateFlow(emptySet())
            coEvery { rig.settings.introGrace } returns MutableStateFlow(emptySet())
            coEvery { rig.settings.pendingIntroRequests } returns MutableStateFlow(emptySet())
            // Met over the radios first: its profile pinned E2E | GROUPS | REACTIONS | STORE_FORWARD, no ratchet.
            coEvery { rig.peers.find(rig.bob.nodeId) } returns
                PeerEntity(
                    nodeId = rig.bob.nodeId,
                    pubKey = rig.bob.bundle.encoded,
                    protoVersion = Protocol.VERSION,
                    capabilities = 0xFL,
                    updatedAt = 1L,
                )

            rig.manager.importContact(rig.bob.nodeId)

            coVerify(exactly = 0) { rig.settings.setIntroState(any(), any(), any()) }
            assertNull(rig.manager.introState(rig.bob.nodeId).first())
        }

    @Test
    fun importingACardWhoseProfileIsUnknownRegistersTheIntro() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            coEvery { rig.settings.pendingIntros } returns MutableStateFlow(emptySet())
            coEvery { rig.settings.introGrace } returns MutableStateFlow(emptySet())
            coEvery { rig.settings.pendingIntroRequests } returns MutableStateFlow(emptySet())
            rig.pin(rig.bob) // the card's bundle alone: no version, no bits

            rig.manager.importContact(rig.bob.nodeId)

            // Registered as the user's add (ADR 2026-11.sc3w): every copy will ask Bob to add us back.
            coVerify(exactly = 1) {
                rig.settings.setIntroState(match { set -> set.single().startsWith(rig.bob.nodeId) }, emptySet(), setOf(rig.bob.nodeId))
            }
        }

    @Test
    fun aCommonsSendWithoutTheStoreIsRefused() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            assertFalse(rig.manager.sendCommons(roomId, "hi", emptyList(), null))
            assertTrue(rig.transport.sent.isEmpty())
        }

    // --- broadcast room (plaintext) ---

    @Test
    fun broadcastMessageIsStoredPlaintextFloodedAndCustodyCaptured() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()

            val ok = rig.manager.sendChat("gm mesh")
            advanceUntilIdle()

            assertTrue(ok)
            val saved = rig.saved.single()
            assertEquals("gm mesh", saved.body)
            assertNull("the broadcast room has no addressed recipient", saved.recipientId)
            assertFalse("plaintext room message is never pending-key", saved.pendingKey)
            assertEquals(rig.now, saved.sentAt)
            assertNull("a message we authored never arrived anywhere — only the inbound path stamps that", saved.arrivedAt)

            val frame = rig.sentChatFrames().single()
            assertEquals(rig.me.nodeId, frame.senderId)
            assertNull(frame.recipientId)
            assertEquals("the flooded frame shares the stored copy's id + timestamp", saved.id, frame.id)
            assertEquals(rig.now, frame.sentAt)

            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            assertEquals("the room is plaintext — body rides in the clear", "gm mesh", content.body)
            assertNull("and is not encrypted", content.enc)
            assertTrue("the message is captured for store-and-forward custody", rig.forwardStore.has(frame.id))
            assertTrue("a room post is never offered compact (ADR 2026-10.x9fa)", rig.loraOffers.isEmpty())
        }

    /**
     * Our own frame is in custody before it is on the air (#141): a link raised between the flood and a later custody
     * write would read a digest without it and have missed the flood, and get it only from the 60 s re-offer.
     */
    @Test
    fun anOwnFrameIsCustodiedBeforeItIsFlooded() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val heldAtSend = CopyOnWriteArrayList<Pair<String, Boolean>>()
            rig.transport.onSend = { wire ->
                val id = WireCodec.decodeEnvelope(wire.signed)?.id
                if (id != null) heldAtSend += id to rig.forwardStore.has(id)
            }

            assertTrue(rig.manager.sendChat("custodied first"))
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            val copies = heldAtSend.filter { it.first == frame.id }
            assertTrue("the flood went out", copies.isNotEmpty())
            assertTrue("every copy went out with its custody row already written", copies.all { it.second })
        }

    // --- DM: end-to-end encrypted when the key is known ---

    @Test
    fun directMessageIsEncryptedToRecipientAndOnlyTheyCanDecryptIt() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pin(rig.bob)

            val ok = rig.manager.sendChat("meet at 8", recipientId = rig.bob.nodeId)
            advanceUntilIdle()

            assertTrue(ok)
            val saved = rig.saved.single()
            assertEquals("the sender keeps a local plaintext copy", "meet at 8", saved.body)
            assertEquals(rig.bob.nodeId, saved.recipientId)
            assertFalse("the key is known, so it is not deferred", saved.pendingKey)
            assertNull("a message we authored never arrived anywhere — only the inbound path stamps that", saved.arrivedAt)

            val frame = rig.sentChatFrames().single()
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            assertEquals("no plaintext body leaks on the wire", "", content.body)
            assertNotNull("the encrypted envelope rides the frame", content.enc)

            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
            val opened = rig.bob.crypto.open(content.enc!!, header, rig.bob.nodeId)
            assertNotNull("the addressed recipient can decrypt", opened)
            assertEquals("meet at 8", opened!!.body)
            // ADR 2026-10.x9fa: nothing compact toward a pinned profile without CAP_LORA_DIRECT — their board would ack it
            // and their phone throw it away.
            assertTrue(rig.loraOffers.isEmpty())
            // ...and to the targeted coordination-plane arm, exactly once, addressed to the recipient and never
            // fanned at every neighbor (FrameFanout.shouldFastSend). Same signed bytes on both planes.
            val (near, to) = rig.transport.fastSends.single()
            assertEquals(frame.id, WireCodec.decodeEnvelope(near.signed)!!.id)
            assertEquals(rig.bob.nodeId, to.nodeId)
            assertTrue("a DM is never fanned at every neighbor", rig.transport.fastFanouts.isEmpty())
        }

    @Test
    fun aTransferSignalIsSealedToThePeerAsAControlDmAndRefusedForAnUnpinnedOne() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            // A peer that can answer at all runs this build: pinned with a prekey, so the seal has a session to open.
            rig.pinCryptoV3(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val payload = TransferPayload(id = "t1", phase = TransferPayload.PHASE_OFFER, name = "clip.mp4", size = 5L, mime = "video/mp4")

            assertTrue(rig.manager.sendTransferSignal(rig.bob.nodeId, payload))
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            assertEquals(rig.bob.nodeId, frame.recipientId)
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            assertEquals("no plaintext body leaks on the wire", "", content.body)
            // The transfer ctl has no compact form, so it rides the named v2 layout even toward a v3 reader.
            assertEquals(EncEnvelope.VERSION_RATCHET, content.enc!!.v)
            assertNull("a ctl carries no attachment hint", content.attachmentHash)
            assertTrue("a ctl is never a local message", rig.saved.isEmpty())
            assertFalse("nothing to seal to", rig.manager.sendTransferSignal("nobody", payload))
        }

    @Test
    fun aTransferSignalToAPeerWithoutTheRatchetSendsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            // IOS-7: an iPhone's profile, E2E | GROUPS | REACTIONS | STORE_FORWARD, here even with a prekey pinned — the
            // case where sealDm would otherwise have started an X3DH the peer can never open.
            val rig = Rig(backgroundScope)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, 0xFL)
            val payload = TransferPayload(id = "t1", phase = TransferPayload.PHASE_OFFER, name = "clip.mp4", size = 5L, mime = "video/mp4")

            assertFalse(rig.manager.sendTransferSignal(rig.bob.nodeId, payload))
            advanceUntilIdle()

            assertTrue(rig.sentChatFrames().isEmpty())
        }

    @Test
    fun aCallSignalIsSealedToThePeerAsAControlDmAndRefusedForAnUnpinnedOne() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinCryptoV3(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val payload = CallPayload(id = "c1", ph = CallPayload.PHASE_OFFER, sdp = "v=0")

            assertTrue(rig.manager.sendCallSignal(rig.bob.nodeId, payload))
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            assertEquals(rig.bob.nodeId, frame.recipientId)
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            assertEquals("no plaintext body leaks on the wire", "", content.body)
            // The call ctl has no compact form either: the named v2 layout, even toward a v3 reader.
            assertEquals(EncEnvelope.VERSION_RATCHET, content.enc!!.v)
            assertTrue("a ctl is never a local message", rig.saved.isEmpty())
            assertFalse("nothing to seal to", rig.manager.sendCallSignal("nobody", payload))
        }

    // --- sealed ctl DMs counted by purpose (measurement only, #335) ---

    /** A transfer signal counts as TRANSFER and nothing else; a refused one counts nothing. */
    @Test
    fun aSealedTransferSignalCountsAsTransfer() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinCryptoV3(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val payload = TransferPayload(id = "t1", phase = TransferPayload.PHASE_OFFER, name = "clip.mp4", size = 5L, mime = "video/mp4")

            assertTrue(rig.manager.sendTransferSignal(rig.bob.nodeId, payload))
            assertFalse(rig.manager.sendTransferSignal("nobody", payload))
            advanceUntilIdle()

            assertEquals(mapOf(CtlDmPurpose.TRANSFER to 1L), rig.metrics.seals().ctlDmSealedBy)
        }

    /** A call signal counts as CALL and nothing else; a refused one counts nothing. */
    @Test
    fun aSealedCallSignalCountsAsCall() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinCryptoV3(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val payload = CallPayload(id = "c1", ph = CallPayload.PHASE_OFFER, sdp = "v=0")

            assertTrue(rig.manager.sendCallSignal(rig.bob.nodeId, payload))
            assertFalse(rig.manager.sendCallSignal("nobody", payload))
            advanceUntilIdle()

            assertEquals(mapOf(CtlDmPurpose.CALL to 1L), rig.metrics.seals().ctlDmSealedBy)
        }

    /** A card import's intro, sealed off the pinned prekey with no session yet, counts as INTRO. */
    @Test
    fun aSealedContactCardIntroCountsAsIntro() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)

            rig.manager.importContact(rig.bob.nodeId)
            advanceUntilIdle()

            assertEquals(1L, rig.metrics.keys().introsSent)
            assertEquals(1, rig.sentChatFrames().size)
            assertEquals(mapOf(CtlDmPurpose.INTRO to 1L), rig.metrics.seals().ctlDmSealedBy)
        }

    /**
     * The fan-out GitLab #335's figure rests on: a profile version above 0 and one confirmed session seal one sealed
     * profile to that peer, counted as PROFILE_FANOUT, and the per-version dedupe keeps a second heal from counting again.
     */
    @Test
    fun aSealedProfileFanOutToAConfirmedSessionCountsAsProfileFanout() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            coEvery { rig.settings.profileVersion } returns MutableStateFlow(3L)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)

            rig.manager.start()
            rig.healAndAwait()
            rig.await(1) {
                rig.metrics
                    .seals()
                    .ctlDmSealedBy.values
                    .sum()
                    .toInt()
            }
            assertEquals(mapOf(CtlDmPurpose.PROFILE_FANOUT to 1L), rig.metrics.seals().ctlDmSealedBy)

            rig.healAndAwait()
            assertEquals(mapOf(CtlDmPurpose.PROFILE_FANOUT to 1L), rig.metrics.seals().ctlDmSealedBy)
            rig.manager.stop()
        }

    // --- the compact LoRa copy (ADR 2026-10.x9fa) ---

    /** Pins [p] as a peer whose profile claims the compact door: every bit of this build plus [Protocol.CAP_LORA_DIRECT]. */
    private fun Rig.pinLoraDirect(p: Party) =
        pinWithCaps(
            p,
            RatchetCrypto.generateKeyPair().pub,
            Protocol.LOCAL_CAPABILITIES or Protocol.CAP_LORA_DIRECT,
        )

    /**
     * A DM to a peer that claims the compact door is offered compact beside the signed copy (Crypto 4): the same frame id
     * and stamp, and the content the signed copy sealed — read back off the signed frame by the recipient and off the
     * compact plaintext, which must say the same thing.
     */
    @Test
    fun aDmToAPeerWithTheCapabilityIsOfferedCompactWithTheSignedCopysContent() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            val held = FrameId.new()
            rig.manager.dmAcks.hold(rig.bob.nodeId, held)

            assertTrue(rig.manager.sendChat("meet at 8", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            val offer = rig.loraOffers.single()
            assertEquals(rig.bob.nodeId, offer.recipientId)
            assertEquals(DirectKind.MESSAGE, offer.kind)
            assertEquals("one id and one stamp for both copies", frame.id to frame.sentAt, offer.frameId to offer.sentAt)
            val compact = checkNotNull(MessageContentV2.decode(offer.plaintext))
            assertEquals("meet at 8", compact.body)
            assertNull(compact.ctl)
            assertEquals("the inline ack the signed copy carried rides the compact one too", listOf(held), compact.acks)
            assertTrue("one packet's worth", offer.plaintext.size <= LORA_DIRECT_PLAINTEXT_BYTES)
        }

    /** Crypto 4: a compact copy sheds its inline acks rather than its packet — they ride the signed copy anyway. */
    @Test
    fun aCompactCopyShedsItsInlineAcksToFitOnePacket() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            repeat(MAX_INLINE_ACKS) { rig.manager.dmAcks.hold(rig.bob.nodeId, FrameId.new()) }
            // The composer's budget counts the body and its styles, not its mentions: four of them and four inline acks
            // are past one packet (about 200 B), the mentions alone are not (about 130 B).
            val mentions = List(4) { Mention(nodeId = party().nodeId, name = "abcdefghij") }

            assertTrue(rig.manager.sendChat("hi", mentions = mentions, recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val signed = rig.sentChatFrames().single()
            assertEquals("the signed copy carried all four", MAX_INLINE_ACKS.toLong(), rig.metrics.receipts().receiptsCoalesced)
            val offer = rig.loraOffers.single()
            assertEquals(signed.id, offer.frameId)
            val compact = checkNotNull(MessageContentV2.decode(offer.plaintext))
            assertEquals("hi", compact.body)
            assertEquals(mentions, compact.mentions)
            assertNull("shed", compact.acks)
            assertTrue(offer.plaintext.size <= LORA_DIRECT_PLAINTEXT_BYTES)
        }

    /**
     * ADR 2026-11.gsqu, Stage 1a.4: a compact copy that sheds its inline acks gives the LoRa-held ones back to the
     * coalescer, so a standalone compact ✓✓ still takes them to a peer who hears only the board — never the room rider,
     * which is AckSync's and never airs. The sink's budget is asked twice by the send: by `inlineAcksFor` (168, so all
     * three ride the signed copy) and by the offer (a smaller board's, so the compact copy sheds them).
     */
    @Test
    fun aShedCompactCopyGivesItsLoraHeldAcksBackForAStandaloneTick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val sink = rig.bindBudgetedLora(LoraDirectBudget(168, 9), LoraDirectBudget(40, 1))
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val held = List(2) { FrameId.new() }
            val rider = FrameId.new()
            held.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf(rider))

            assertTrue(rig.manager.sendChat("hi", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            assertEquals("the signed copy carried both DM acks inline", 2L, rig.metrics.receipts().receiptsCoalesced)
            assertEquals("and the room rider", 1L, rig.metrics.receipts().receiptsRidden)
            val offer = sink.offers.single()
            assertEquals(DirectKind.MESSAGE, offer.kind)
            assertNull("the compact copy shed them", checkNotNull(MessageContentV2.decode(offer.plaintext)).acks)
            assertEquals("the coalescer holds the DM acks again, never the rider", held, rig.manager.dmAcks.pending(rig.bob.nodeId))

            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            val ticks = sink.offers.filter { it.kind == DirectKind.RECEIPT }
            assertEquals("a standalone compact ✓✓ takes both", held.toSet(), ticks.flatMap(::ackedBy).toSet())
            assertTrue("never the rider", ticks.flatMap(::ackedBy).none { it == rider })
        }

    /** The control: a compact copy that fits keeps its acks, and nothing is given back or ticked again. */
    @Test
    fun aCompactCopyThatFitsGivesNothingBack() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val sink = rig.bindBudgetedLora(LoraDirectBudget(168, 9))
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val held = List(2) { FrameId.new() }
            held.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }

            assertTrue(rig.manager.sendChat("hi", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            assertEquals(held, checkNotNull(MessageContentV2.decode(sink.offers.single().plaintext)).acks)
            assertTrue(
                rig.manager.dmAcks
                    .pending(rig.bob.nodeId)
                    .isEmpty(),
            )
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()
            assertTrue("no compact receipt for them", sink.offers.none { it.kind == DirectKind.RECEIPT })
        }

    // --- a ✓✓ whose compact tick did not land waits for a ride (ADR 2026-10.x9fa's 2026-11-19 amendment) ---

    /** Holds [ids] for bob and flushes them: one signed tick and its one compact RECEIPT offer, which this returns. */
    private suspend fun Rig.flushedTick(
        ids: List<String>,
        offers: List<LoraOffer>,
        settle: () -> Unit,
    ): LoraOffer {
        ids.forEach { manager.dmAcks.hold(bob.nodeId, it) }
        clockNow += DmAckCoalescer.HOLD_MS
        manager.dmAcks.flushDue()
        settle()
        return offers.single { it.kind == DirectKind.RECEIPT }
    }

    /**
     * The field case (P7 → P9, 2026-11-19): the compact ✓✓ did not land, so its ids wait in the ride-only hold — never on
     * the coalescer's timer, which would offer a tick the plane holds again every 45 s — and the next DM the user writes
     * to that author carries them inline, in its signed copy and its compact one, with no second signed receipt.
     */
    @Test
    fun aTickThatDidNotLandRidesTheNextDmInlineAndNeverTicksOnTheTimer() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val held = List(2) { FrameId.new() } // the compact layout carries canonical frame ids only
            val tick = rig.flushedTick(held, rig.loraOffers) { advanceUntilIdle() }
            val custodied = rig.metrics.receipts().receiptsCustodied
            val coalesced = rig.metrics.receipts().receiptsCoalesced

            rig.manager.onLoraDirectUndelivered(tick.frameId, rig.bob.nodeId)
            rig.manager.onLoraDirectUndelivered(tick.frameId, rig.bob.nodeId) // a second report of one tick
            assertEquals(held, acks.riding(rig.bob.nodeId))
            assertEquals("held for a ride once", 2L, rig.metrics.receipts().receiptsRideHeld)

            rig.clockNow += DmAckCoalescer.HOLD_MS * 4
            acks.flushDue()
            advanceUntilIdle()
            assertEquals("no tick on the timer", 1, rig.loraOffers.count { it.kind == DirectKind.RECEIPT })

            val inlined = CopyOnWriteArrayList<Pair<String, List<String>>>()
            rig.manager.onDmAcksInlined = { to, ids -> inlined += to to ids }
            assertTrue(rig.manager.sendChat("on my way", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val dm = rig.loraOffers.single { it.kind == DirectKind.MESSAGE }
            assertEquals("the compact copy carries them", held, checkNotNull(MessageContentV2.decode(dm.plaintext)).acks)
            assertEquals("the signed copy sealed them", listOf(rig.bob.nodeId to held), inlined)
            assertTrue("taken out of the ride-only hold", acks.riding(rig.bob.nodeId).isEmpty())
            assertEquals("counted as coalesced", coalesced + 2, rig.metrics.receipts().receiptsCoalesced)
            assertEquals("no second signed receipt", custodied, rig.metrics.receipts().receiptsCustodied)
            assertEquals("and no compact one", 1, rig.loraOffers.count { it.kind == DirectKind.RECEIPT })
        }

    /** The control: a report for a tick never offered, or naming another peer, holds nothing. */
    @Test
    fun anUndeliveredReportForAnUnknownTickOrAnotherPeerHoldsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val tick = rig.flushedTick(listOf(FrameId.new()), rig.loraOffers) { advanceUntilIdle() }

            rig.manager.onLoraDirectUndelivered("never-offered", rig.bob.nodeId)
            rig.manager.onLoraDirectUndelivered(tick.frameId, "someone-else")
            assertTrue(acks.riding(rig.bob.nodeId).isEmpty())
            assertTrue(acks.riding("someone-else").isEmpty())
            assertEquals(0L, rig.metrics.receipts().receiptsRideHeld)
        }

    /**
     * A ride-only ✓✓ the compact copy has to shed goes back to the ride-only hold, never the timed one: its tick already
     * failed to land, and the timed hold's flush would offer it again against the same board.
     */
    @Test
    fun aShedRideOnlyAckGoesBackToTheRideNotTheTimer() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            // The flush's tick offer, then the send's inline room (168: they ride the signed copy), then the DM's offer
            // (a smaller board's: the compact copy sheds them).
            val sink = rig.bindBudgetedLora(LoraDirectBudget(168, 9), LoraDirectBudget(168, 9), LoraDirectBudget(40, 1))
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val held = List(2) { FrameId.new() }
            val tick = rig.flushedTick(held, sink.offers) { advanceUntilIdle() }
            rig.manager.onLoraDirectUndelivered(tick.frameId, rig.bob.nodeId)

            assertTrue(rig.manager.sendChat("hi", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            assertNull("the compact copy shed them", checkNotNull(MessageContentV2.decode(sink.offers.last().plaintext)).acks)
            assertEquals("back to the ride", held.toSet(), acks.riding(rig.bob.nodeId).toSet())
            assertTrue("never the timed hold", acks.pending(rig.bob.nodeId).isEmpty())
            rig.clockNow += DmAckCoalescer.HOLD_MS
            acks.flushDue()
            advanceUntilIdle()
            assertEquals("no tick on the timer", 1, sink.offers.count { it.kind == DirectKind.RECEIPT })
        }

    /**
     * Their board just acked one of our compact frames: the link is up, perhaps only briefly, so what waited for a ride
     * goes now, as one compact tick and no second signed receipt (the ledger has them answered). Nothing waiting: nothing
     * goes.
     */
    @Test
    fun aBoardAckFromTheAuthorReleasesTheRideOnlyAcksAsOneCompactTick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.manager.start()
            try {
                val held = List(2) { FrameId.new() }
                val tick = rig.flushedTick(held, rig.loraOffers) { advanceUntilIdle() }
                val custodied = rig.metrics.receipts().receiptsCustodied

                rig.manager.onLoraBoardAcked("our-dm", rig.bob.nodeId)
                assertEquals("nothing waiting: nothing released", 0L, rig.metrics.receipts().receiptsRideReleased)

                rig.manager.onLoraDirectUndelivered(tick.frameId, rig.bob.nodeId)
                rig.manager.onLoraBoardAcked("our-dm", rig.bob.nodeId)
                // The release's last write: its offer comes before it on the same coroutine.
                rig.await(2) { released(rig) }

                val released = rig.loraOffers.last { it.kind == DirectKind.RECEIPT }
                assertEquals("one compact tick released", 2, rig.loraOffers.count { it.kind == DirectKind.RECEIPT })
                assertTrue("a tick of its own", released.frameId != tick.frameId)
                assertEquals(held, checkNotNull(MessageContentV2.decode(released.plaintext)).acks)
                assertEquals(2L, rig.metrics.receipts().receiptsRideReleased)
                assertTrue(acks.riding(rig.bob.nodeId).isEmpty())
                assertEquals("no second signed receipt", custodied, rig.metrics.receipts().receiptsCustodied)
            } finally {
                rig.manager.stop()
            }
        }

    /**
     * The 2026-11-20 field case: the first ✓✓ to an author did not land, and the next one going to them does carry it, in
     * the room its packet has anyway — one RECEIPT offer, never a packet of its own, and no second signed receipt. A tick
     * that then does not land holds both again.
     */
    @Test
    fun aHeldAckRidesTheNextTickToItsAuthorInTheRoomItHas() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val first = FrameId.new()
            val lost = rig.flushedTick(listOf(first), rig.loraOffers) { advanceUntilIdle() }
            rig.manager.onLoraDirectUndelivered(lost.frameId, rig.bob.nodeId)
            assertEquals(listOf(first), acks.riding(rig.bob.nodeId))
            val custodied = rig.metrics.receipts().receiptsCustodied

            val second = FrameId.new()
            acks.hold(rig.bob.nodeId, second)
            rig.clockNow += DmAckCoalescer.HOLD_MS
            acks.flushDue()
            advanceUntilIdle()

            val ticks = rig.loraOffers.filter { it.kind == DirectKind.RECEIPT }
            assertEquals("one more tick, no packet of the rider's own", 2, ticks.size)
            assertEquals("the held one rides after the flushed one", listOf(second, first), ackedBy(ticks.last()))
            assertTrue(acks.riding(rig.bob.nodeId).isEmpty())
            assertEquals(1L, rig.metrics.receipts().receiptsRideReleased)
            assertEquals("a signed receipt for the new id alone", custodied + 1, rig.metrics.receipts().receiptsCustodied)

            rig.manager.onLoraDirectUndelivered(ticks.last().frameId, rig.bob.nodeId)
            assertEquals("that tick lost too: both wait again", setOf(first, second), acks.riding(rig.bob.nodeId).toSet())
        }

    /**
     * The author's board is marked unreachable: the plane holds the tick at its offer and reports it undelivered from
     * inside the offer, so its riders are held again — and not counted as released, since nothing aired (lora-reviewer).
     */
    @Test
    fun ridersOfATickHeldAtItsOfferAreHeldAgainAndNotCountedReleased() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            val held = CopyOnWriteArrayList<String>()
            // The plane holding every RECEIPT at its offer, as `LoraMeshTransport.clearOfMark` does for an unreachable board.
            val sink =
                object : LoraDirectSink {
                    override fun offer(
                        recipientId: String,
                        frameId: String,
                        sentAtMs: Long,
                        plaintext: ByteArray,
                        kind: DirectKind,
                    ) {
                        if (kind == DirectKind.RECEIPT) {
                            held += frameId
                            rig.manager.onLoraDirectUndelivered(frameId, recipientId)
                        }
                    }
                }
            val seal = LoraDirectSeal(ownDhPrivate = { ByteArray(32) { 1 } }, clock = { rig.clockNow })
            rig.manager.bindLoraDirect(sink = { sink }, seal = seal)
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val riders = List(2) { FrameId.new() }
            acks.holdRiding(rig.bob.nodeId, riders)

            val fresh = FrameId.new()
            acks.hold(rig.bob.nodeId, fresh)
            rig.clockNow += DmAckCoalescer.HOLD_MS
            acks.flushDue()
            advanceUntilIdle()

            assertEquals("one tick, held at its offer", 1, held.size)
            assertEquals("all held again", (riders + fresh).toSet(), acks.riding(rig.bob.nodeId).toSet())
            assertEquals("nothing aired: nothing released", 0L, rig.metrics.receipts().receiptsRideReleased)
        }

    /** Riders fill only the free places of the packets going anyway: past them they keep waiting. */
    @Test
    fun ridersPastTheTicksRoomKeepWaiting() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            val twoPerTick = LoraDirectBudget(168, 2)
            val sink = rig.bindBudgetedLora(twoPerTick, twoPerTick, twoPerTick, twoPerTick)
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val riders = List(3) { FrameId.new() }
            acks.holdRiding(rig.bob.nodeId, riders)

            val fresh = FrameId.new()
            acks.hold(rig.bob.nodeId, fresh)
            rig.clockNow += DmAckCoalescer.HOLD_MS
            acks.flushDue()
            advanceUntilIdle()

            val tick = sink.offers.single { it.kind == DirectKind.RECEIPT }
            assertEquals("one place left beside the flushed id", listOf(fresh, riders[0]), ackedBy(tick))
            assertEquals(riders.drop(1), acks.riding(rig.bob.nodeId))
        }

    /** A tick that is never offered (the author's profile no longer claims the compact door) gives its riders back. */
    @Test
    fun ridersOfATickNeverOfferedGoBackToTheRide() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            rig.bindLora()
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_LORA_DIRECT.inv())
            rig.answered(rig.bob)
            val riders = List(2) { FrameId.new() }
            acks.holdRiding(rig.bob.nodeId, riders)

            acks.hold(rig.bob.nodeId, FrameId.new())
            rig.clockNow += DmAckCoalescer.HOLD_MS
            acks.flushDue()
            advanceUntilIdle()

            assertTrue("nothing offered", rig.loraOffers.none { it.kind == DirectKind.RECEIPT })
            assertEquals(riders, acks.riding(rig.bob.nodeId))
            assertEquals(0L, rig.metrics.receipts().receiptsRideReleased)
        }

    /**
     * security-reviewer's loop: a tick the plane gave up on holds its ids again, and a late ack of that same tick — honest
     * or forged — proves they landed, so they leave the hold rather than being released as a new tick, without end.
     */
    @Test
    fun aLateAckOfAGivenUpTickDropsItsIdsAndReleasesNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            // Not started: with no session scope a release could only be the regression's, and it cannot run, so the
            // drop must be the synchronous one this test is about (unit-test-reviewer).
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val tick = rig.flushedTick(listOf(FrameId.new()), rig.loraOffers) { advanceUntilIdle() }
            rig.manager.onLoraDirectUndelivered(tick.frameId, rig.bob.nodeId)
            assertEquals(1, acks.ridingFor(rig.bob.nodeId))

            rig.manager.onLoraBoardAcked(tick.frameId, rig.bob.nodeId) // the late ack of that very tick
            assertEquals("its ids landed: out of the hold", 0, acks.ridingFor(rig.bob.nodeId))
            rig.manager.onLoraDirectUndelivered(tick.frameId, rig.bob.nodeId) // reported again: holds nothing
            assertEquals(0, acks.ridingFor(rig.bob.nodeId))
            assertEquals("nothing released", 0L, rig.metrics.receipts().receiptsRideReleased)
            assertEquals("no second tick", 1, rig.loraOffers.count { it.kind == DirectKind.RECEIPT })
        }

    /** A released tick that is lost too, then acked late, ends there: no third tick for the same ids. */
    @Test
    fun aReleasedTickLostThenAckedLateReleasesNoThird() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val acks = rig.manager.dmAcks
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.manager.start()
            try {
                val first = rig.flushedTick(listOf(FrameId.new()), rig.loraOffers) { advanceUntilIdle() }
                rig.manager.onLoraDirectUndelivered(first.frameId, rig.bob.nodeId)
                rig.manager.onLoraBoardAcked("our-dm", rig.bob.nodeId) // a DM's ack: the held one is released
                rig.await(1) { released(rig) }
                val second = rig.loraOffers.last { it.kind == DirectKind.RECEIPT }
                rig.manager.onLoraDirectUndelivered(second.frameId, rig.bob.nodeId)
                assertEquals("lost again: held again", 1, acks.ridingFor(rig.bob.nodeId))

                rig.manager.onLoraBoardAcked(second.frameId, rig.bob.nodeId) // its late ack
                assertEquals(0, acks.ridingFor(rig.bob.nodeId))
                assertEquals("two ticks, never a third", 2, rig.loraOffers.count { it.kind == DirectKind.RECEIPT })
                assertEquals(1L, rig.metrics.receipts().receiptsRideReleased)
            } finally {
                rig.manager.stop()
            }
        }

    /** The ride-only ✓✓ ids released so far, as an Int for [Rig.await]. */
    private fun released(rig: Rig): Int {
        val receipts = rig.metrics.receipts()
        return receipts.receiptsRideReleased.toInt()
    }

    /** A LoRa sink that records its offers and answers [budgets] in turn, the last one from then on. */
    private class BudgetedSink(
        private val budgets: List<LoraDirectBudget>,
    ) : LoraDirectSink {
        val offers = java.util.concurrent.CopyOnWriteArrayList<LoraOffer>()
        private var asked = 0

        override fun offer(
            recipientId: String,
            frameId: String,
            sentAtMs: Long,
            plaintext: ByteArray,
            kind: DirectKind,
        ) {
            offers += LoraOffer(recipientId, frameId, sentAtMs, plaintext, kind)
        }

        @Synchronized
        override fun budgetFor(recipientId: String): LoraDirectBudget = budgets[minOf(asked++, budgets.lastIndex)]
    }

    /** Binds a [BudgetedSink] the way `bindLora` binds the rig's own, and returns it. */
    private fun Rig.bindBudgetedLora(vararg budgets: LoraDirectBudget): BudgetedSink {
        val sink = BudgetedSink(budgets.toList() + LoraDirectBudget(168, 9))
        manager.bindLoraDirect(sink = { sink }, seal = LoraDirectSeal(ownDhPrivate = { ByteArray(32) { 1 } }, clock = { clockNow }))
        return sink
    }

    /**
     * ADR 2026-11.gsqu, Stage 2: the manager binds the router and asks it once per offer, with the recipient, so the
     * budget and the offer read one sink (the crypto design pass's rule). That the router reads no board map is a
     * property of its constructor, which takes none.
     */
    @Test
    fun theRouterIsAskedOncePerOfferWithTheRecipient() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val sink = BudgetedSink(listOf(LoraDirectBudget(168, 9)))
            val asked = CopyOnWriteArrayList<String>()
            val router = LoraDirectRouter(mapOf(BoardKind.MESHTASTIC to { sink }), boundKind = { null })
            rig.manager.bindLoraDirect(
                sinkFor = { peerId -> router.sinkFor(peerId).also { asked += peerId } },
                seal = LoraDirectSeal(ownDhPrivate = { ByteArray(32) { 1 } }, clock = { rig.clockNow }),
            )
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)

            assertTrue(rig.manager.sendChat("before the map", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val offer = sink.offers.single()
            assertEquals(rig.bob.nodeId, offer.recipientId)
            assertEquals(DirectKind.MESSAGE, offer.kind)
            assertEquals("resolved once, for the recipient", listOf(rig.bob.nodeId), asked)
        }

    /** A bound kind with no plane in this build offers nothing compact; the signed copy still goes. */
    @Test
    fun aBoundKindWithNoPlaneOffersNothingCompact() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val sink = BudgetedSink(listOf(LoraDirectBudget(168, 9)))
            val router = LoraDirectRouter(mapOf(BoardKind.MESHTASTIC to { sink }), boundKind = { BoardKind.MESHCORE })
            rig.manager.bindLoraDirect(
                sinkFor = router::sinkFor,
                seal = LoraDirectSeal(ownDhPrivate = { ByteArray(32) { 1 } }, clock = { rig.clockNow }),
            )
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)

            assertTrue(rig.manager.sendChat("no plane", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            assertTrue(sink.offers.isEmpty())
            assertEquals(1, rig.sentChatFrames().size)
        }

    /** Nothing compact toward a group, toward a peer without the capability, or from a manager no plane is bound to. */
    @Test
    fun noCompactCopyWithoutTheCapabilityOrABoundPlane() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinLoraDirect(rig.bob)
            assertTrue(rig.manager.sendChat("unbound", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            assertTrue("no sink bound, nothing offered", rig.loraOffers.isEmpty())

            rig.bindLora()
            val carol = party()
            rig.pinCryptoV3(carol, RatchetCrypto.generateKeyPair().pub)
            assertTrue(rig.manager.sendChat("no door", recipientId = carol.nodeId))
            advanceUntilIdle()
            assertTrue("carol's profile does not claim it", rig.loraOffers.isEmpty())
        }

    /** A DM reaction rides compact as [DirectKind.REACTION], under the sealed reaction's own id and stamp. */
    @Test
    fun aDmReactionIsOfferedCompact() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val target = FrameId.new()

            rig.manager.sendReaction(target, "👍", recipientId = rig.bob.nodeId, group = null)
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            val offer = rig.loraOffers.single()
            assertEquals(DirectKind.REACTION, offer.kind)
            assertEquals(frame.id, offer.frameId)
            val compact = checkNotNull(MessageContentV2.decode(offer.plaintext))
            assertEquals(MessageContent.CTL_REACTION, compact.ctl)
            assertEquals(target, compact.rp?.messageId)
            assertEquals("👍", compact.rp?.emoji)
        }

    /**
     * The ctl-seal gate (ADR 2026-10.x9fa): with no session bob holds yet, the coalesced ✓✓ for DMs that came over the board
     * opens none — no signed tick, no cleartext receipt — and only its compact copy goes, under a fresh id.
     */
    @Test
    fun aCoalescedTickWithNoSessionToAnswerUnderGoesCompactOnly() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            val held = List(2) { FrameId.new() }
            held.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            assertTrue("no signed tick, no init", rig.sentChatFrames().isEmpty())
            assertTrue("and no cleartext receipt", rig.sentFrames().none { it.type == FrameType.RECEIPT })
            val compact = rig.loraOffers.single()
            assertEquals(DirectKind.RECEIPT, compact.kind)
            assertEquals(held, checkNotNull(MessageContentV2.decode(compact.plaintext)).acks)
            assertNull("bob's ratchet started nothing", rig.db.ratchetDao().session(rig.bob.nodeId))
        }

    /** A DM reaction with no session to answer under airs compact, is never flooded cleartext, and opens no session. */
    @Test
    fun aDmReactionWithNoSessionToAnswerUnderGoesCompactAndIsHeld() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)

            rig.manager.sendReaction(FrameId.new(), "👍", recipientId = rig.bob.nodeId, group = null)
            advanceUntilIdle()

            assertEquals(DirectKind.REACTION, rig.loraOffers.single().kind)
            assertTrue(rig.sentChatFrames().isEmpty())
            assertTrue("never the cleartext flood", rig.sentReactionFrames().isEmpty())
            assertNull(rig.db.ratchetDao().session(rig.bob.nodeId))

            // Bob answers; the held reaction goes signed, and its compact copy is not aired a second time.
            rig.answered(rig.bob)
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("one signed reaction", 1, rig.sentChatFrames().size)
            assertEquals("one compact copy in all", 1, rig.loraOffers.size)
        }

    /**
     * Revision 147, §8: a held reaction toward a set peer goes as the reactor's current state under the seal's own stamp,
     * never as the held copy at its held time; our own row takes that stamp in the same unit, so the frame echoed back is
     * a tie that changes nothing. The echo half replays our row into a real repository: it shows the repository's tie,
     * not the pipeline's handling of our own frame.
     */
    @Test
    fun aHeldReactionFlushesTheCurrentStateUnderTheSealsStamp() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            coEvery { ratchet.sealsInSet(any()) } returns true
            // The stamp source's draw: a burst past the clock, as a set seal under the lock returns it.
            val draws = CopyOnWriteArrayList<Long>()
            val sealedPlain = CopyOnWriteArrayList<ByteArray>()
            coEvery {
                ratchet.sealAnswer(any(), any(), any(), any(), any<RatchetSessions.SealAad>(), any(), any(), any(), any(), any())
            } coAnswers {
                when (val out = callOriginal()) {
                    is RatchetSessions.AnswerSeal.Sealed -> {
                        sealedPlain += arg<ByteArray>(3)
                        RatchetSessions.AnswerSeal.Sealed(out.env, out.rootTag, rig.clockNow + 7L).also { drawn -> draws += drawn.sentAt }
                    }

                    else -> {
                        out
                    }
                }
            }
            val manager = rig.build(ratchet = ratchet)
            coEvery { rig.reactions.currentEmoji("m1", rig.me.nodeId) } returns null
            manager.sendReaction("m1", "👍", recipientId = rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue("held: no session Bob holds yet", rig.sentChatFrames().isEmpty())

            // Changed meanwhile: the row holds ❤️ now, and the held copy still names 👍.
            coEvery { rig.reactions.currentEmoji("m1", rig.me.nodeId) } returns "❤️"
            rig.clockNow += 60_000L
            rig.answered(rig.bob)
            manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            val draw = draws.single()
            assertEquals("the frame goes on the seal's stamp", draw, frame.sentAt)
            val content = checkNotNull(MessageContent.decode(sealedPlain.single()))
            assertEquals("the current state, not the held copy", ReactionPayload("m1", "❤️"), content.rp)
            val ours = ReactionEntity("m1", rig.me.nodeId, "❤️", draw)
            coVerify(exactly = 1) { rig.reactions.apply(ours) }

            // Our row and the echo of our frame carry one stamp: the echo is a tie, and a tie changes nothing.
            val rows = ReactionRepository(rig.db.reactionDao(), rig.db)
            assertTrue(rows.apply(ours))
            assertFalse("the echo changes nothing", rows.apply(ours.copy()))
            assertEquals("❤️", rows.currentEmoji("m1", rig.me.nodeId))
        }

    /**
     * Revision 147, §8: a held reaction's flush whose draw equals the clock still writes the draw into our row, which holds
     * the earlier tap time: the frame and our row keep one stamp. The echo half shows the repository's tie only.
     */
    @Test
    fun aHeldReactionFlushedOnADrawEqualToTheClockStillMovesOurRow() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            coEvery { ratchet.sealsInSet(any()) } returns true
            // The stamp source's draw: the clock itself, as a set seal under the lock returns it when nothing leads.
            val draws = CopyOnWriteArrayList<Long>()
            val sealedPlain = CopyOnWriteArrayList<ByteArray>()
            coEvery {
                ratchet.sealAnswer(any(), any(), any(), any(), any<RatchetSessions.SealAad>(), any(), any(), any(), any(), any())
            } coAnswers {
                when (val out = callOriginal()) {
                    is RatchetSessions.AnswerSeal.Sealed -> {
                        sealedPlain += arg<ByteArray>(3)
                        RatchetSessions.AnswerSeal.Sealed(out.env, out.rootTag, rig.clockNow).also { drawn -> draws += drawn.sentAt }
                    }

                    else -> {
                        out
                    }
                }
            }
            val manager = rig.build(ratchet = ratchet)
            coEvery { rig.reactions.currentEmoji("m1", rig.me.nodeId) } returns null
            manager.sendReaction("m1", "👍", recipientId = rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue("held: no session Bob holds yet", rig.sentChatFrames().isEmpty())

            // Changed meanwhile: the row holds ❤️ now, and the held copy still names 👍.
            coEvery { rig.reactions.currentEmoji("m1", rig.me.nodeId) } returns "❤️"
            rig.clockNow += 60_000L
            rig.answered(rig.bob)
            manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            val draw = draws.single()
            assertEquals("the frame goes on the seal's stamp", draw, frame.sentAt)
            val content = checkNotNull(MessageContent.decode(sealedPlain.single()))
            assertEquals("the current state, not the held copy", ReactionPayload("m1", "❤️"), content.rp)
            val ours = ReactionEntity("m1", rig.me.nodeId, "❤️", draw)
            coVerify(exactly = 1) { rig.reactions.apply(ours) }

            // Our row and the echo of our frame carry one stamp: the echo is a tie, and a tie changes nothing.
            val rows = ReactionRepository(rig.db.reactionDao(), rig.db)
            assertTrue(rows.apply(ours))
            assertFalse("the echo changes nothing", rows.apply(ours.copy()))
            assertEquals("❤️", rows.currentEmoji("m1", rig.me.nodeId))
        }

    /**
     * Revision 147, §8: our own row can hold a draw ahead of the clock (a set seal stamped it). A change made inside that
     * stamps above it, so it wins over the state it replaces.
     */
    @Test
    fun aReactionChangedWhileOurRowIsStampedAheadStillWins() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val drawn = rig.clockNow + 5_000L
            coEvery { rig.reactions.currentEmoji("m1", rig.me.nodeId) } returns "👍"
            coEvery { rig.reactions.updatedAt("m1", rig.me.nodeId) } returns drawn
            rig.manager.sendReaction("m1", "❤️", recipientId = rig.bob.nodeId)
            advanceUntilIdle()
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m1", rig.me.nodeId, "❤️", drawn + 1)) }
        }

    /** The compact ✓✓ carries the DM ids alone: room ticks riding the signed tick never air (rp3s). */
    @Test
    fun theCompactTickCarriesNoRoomRiders() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val dm = FrameId.new()
            val riders = List(2) { FrameId.new() }
            rig.manager.dmAcks.hold(rig.bob.nodeId, dm)
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, riders)
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            assertEquals("the riders rode the signed tick", 2L, rig.metrics.receipts().receiptsRidden)
            val compact = checkNotNull(MessageContentV2.decode(rig.loraOffers.single().plaintext))
            assertEquals(listOf(dm), listOfNotNull(compact.ack) + compact.acks.orEmpty())
        }

    /** An AckSync group escalation is never offered compact: a group ✓✓ never airs (rp3s). */
    @Test
    fun aGroupEscalationIsNeverOfferedCompact() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.manager.ackSync.owe(FrameId.new(), rig.bob.nodeId, escalatable = true)
            rig.clockNow += AckSync.TICK_BATCH_DEBOUNCE_MS + 1
            rig.manager.ackSync.retryPending()
            advanceUntilIdle()

            assertEquals("the escalated tick went signed", 1, rig.sentChatFrames().size)
            assertTrue(rig.loraOffers.isEmpty())
        }

    /**
     * A held ✓✓ sealed meanwhile by another path — here the coalescer's flush once the session was answered — is not
     * sealed again when the hold is flushed: a seal releases the id from the hold. A second seal would spend a chain key
     * on an id already answered (shape 9 in `crypto-reviewer.md`: a re-seal that burns keys).
     */
    @Test
    fun aHeldTickSealedMeanwhileIsNotSealedAgain() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinLoraDirect(rig.bob)
            val id = FrameId.new()
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            rig.answered(rig.bob)
            rig.manager.dmAcks.hold(rig.bob.nodeId, id)
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()
            assertEquals(1, rig.sentChatFrames().size)

            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("exactly one signed ✓✓ for it", 1, rig.sentChatFrames().size)
        }

    /** Runs [ids] through the coalescer's hold and out of it, as a batch off the board does. */
    private suspend fun Rig.coalesce(vararg ids: String) {
        ids.forEach { manager.dmAcks.hold(bob.nodeId, it) }
        clockNow += DmAckCoalescer.HOLD_MS
        manager.dmAcks.flushDue()
    }

    /** The ids a compact ✓✓ [offer] carries. */
    private fun ackedBy(offer: LoraOffer): List<String> =
        checkNotNull(MessageContentV2.decode(offer.plaintext)).let { listOfNotNull(it.ack) + it.acks.orEmpty() }

    /**
     * #300: the coalescer's tick files itself in the re-ack ledger, so a later compact copy of the same DM flushes no
     * second signed tick. Its compact tick still goes, under a fresh id: no signed tick goes to lend it one, and an
     * earlier receipt's would be a frame id the far side already took.
     */
    @Test
    fun aBatchAlreadyAnsweredFlushesItsCompactTickAndNoSignedTick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val dm = FrameId.new()

            rig.coalesce(dm)
            advanceUntilIdle()
            val signed = rig.sentChatFrames().single()
            assertEquals(signed.id, rig.loraOffers.single().frameId)

            rig.coalesce(dm)
            advanceUntilIdle()

            assertEquals("exactly one signed ✓✓ for it", 1, rig.sentChatFrames().size)
            assertEquals(2, rig.loraOffers.size)
            assertEquals(listOf(dm), ackedBy(rig.loraOffers.last()))
            assertTrue("a fresh id, never the earlier receipt's", rig.loraOffers.last().frameId != signed.id)
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
            assertEquals("no -1 from an empty batch", 0L, rig.metrics.receipts().receiptsCoalesced)
        }

    /**
     * #300: a batch part answered seals only the rest, and its compact ticks cover every id in one offer under that one
     * signed tick's id. The answered id keeps its own floor: it does not re-record, so a batch cannot push its re-arm out.
     */
    @Test
    fun aBatchPartAnsweredSealsTheRestAndAirsEveryIdUnderThatTick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val answered = FrameId.new()
            val fresh = FrameId.new()
            rig.coalesce(answered)
            advanceUntilIdle()

            rig.coalesce(answered, fresh)
            advanceUntilIdle()

            assertEquals(2, rig.sentChatFrames().size)
            assertEquals("one compact offer", 2, rig.loraOffers.size)
            assertEquals(rig.sentChatFrames().last().id, rig.loraOffers.last().frameId)
            assertEquals(listOf(answered, fresh), ackedBy(rig.loraOffers.last()))
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
            assertEquals("the tick sealed one id", 0L, rig.metrics.receipts().receiptsCoalesced)

            // Past the answered id's own floor, counted from its one seal, whatever the batch between did.
            rig.clockNow += DmReAckLedger.FLOOR_MS - 2 * DmAckCoalescer.HOLD_MS
            rig.coalesce(answered)
            advanceUntilIdle()
            assertEquals("its floor ran from its own seal", 3, rig.sentChatFrames().size)
        }

    /** Every id answered and room ticks waiting: nothing seals, since a riders-only tick would answer nothing it owes. */
    @Test
    fun aBatchAlreadyAnsweredSealsNoTickOfRidersAlone() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val dm = FrameId.new()
            rig.coalesce(dm)
            advanceUntilIdle()

            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf(FrameId.new()))
            rig.coalesce(dm)
            advanceUntilIdle()

            assertEquals(1, rig.sentChatFrames().size)
            assertEquals("the rider waits for a real tick", 0L, rig.metrics.receipts().receiptsRidden)
            assertEquals(1, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    /** A room id that rode a DM's signed tick was never answered as a DM: the ledger files [ackIds] alone (8hn6). */
    @Test
    fun aRoomRiderIsNeverFiledAsAnAnsweredDm() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val rider = FrameId.new()
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf(rider))
            rig.coalesce(FrameId.new())
            advanceUntilIdle()
            assertEquals(1L, rig.metrics.receipts().receiptsRidden)

            rig.coalesce(rider)
            advanceUntilIdle()

            assertEquals("not read as answered", 2, rig.sentChatFrames().size)
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * #300, declined then the root moves: the signed copy's re-ack waited in the hold while the coalescer held the same
     * id. The hold seals it and files it, so the coalescer's flush owes only the compact tick.
     */
    @Test
    fun aHeldTickSealedFirstLeavesTheCoalescerItsCompactTickAlone() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            val id = FrameId.new()
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            rig.answered(rig.bob)
            rig.manager.dmAcks.hold(rig.bob.nodeId, id)

            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            val signed = rig.sentChatFrames().single()
            assertTrue("a held tick's retry airs nothing", rig.loraOffers.isEmpty())

            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            assertEquals("exactly one signed ✓✓ for it", 1, rig.sentChatFrames().size)
            assertEquals(listOf(id), ackedBy(rig.loraOffers.single()))
            assertTrue(rig.loraOffers.single().frameId != signed.id)
        }

    /**
     * Measurement only: each signed DM ✓✓ a flush seals counts under its path, the coalescer's or the hold's, and an id
     * the ledger already held counts the branch that let it through; a first one counts none.
     */
    @Test
    fun aFlushCountsItsSignedTickByPathAndAReSealByCause() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val id = FrameId.new()
            rig.coalesce(id)
            advanceUntilIdle()
            assertEquals(mapOf(DmReceiptPath.COALESCER_FLUSH to 1L), rig.metrics.receipts().receiptsDmSealedBy)
            assertEquals(emptyMap<DmReSealCause, Long>(), rig.metrics.receipts().receiptsReSealedBy)

            rig.clockNow += DmReAckLedger.FLOOR_MS
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()

            assertEquals(2, rig.sentChatFrames().size)
            assertEquals(
                mapOf(DmReceiptPath.COALESCER_FLUSH to 1L, DmReceiptPath.HELD_FLUSH to 1L),
                rig.metrics.receipts().receiptsDmSealedBy,
            )
            assertEquals(mapOf(DmReSealCause.FLOOR_ELAPSED to 1L), rig.metrics.receipts().receiptsReSealedBy)
        }

    /**
     * A sealed-again answer and the held flush never both seal a ✓✓ for one id (step 3a's diagnosis): the pipeline's
     * re-answer takes its ids out of the hold before it seals. Driven through a tick that never seals (the author lost the
     * ratchet bit: CANNOT_SEAL, sent cleartext), so the seal path's own release can't stand in: the id left the hold, and
     * a later flush sends nothing more for it.
     */
    @Test
    fun aSealedAgainAnswerTakesItsIdOutOfTheHold() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val id = FrameId.new()
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            rig.manager.answerSealedAgain(rig.bob.nodeId, listOf(id))
            advanceUntilIdle()
            assertFalse("out of the hold", id in rig.manager.heldTicksFor(rig.bob.nodeId))
            val receipts = { rig.sentFrames().count { it.type == FrameType.RECEIPT } }
            val sent = receipts()
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the held flush sends nothing more for it", sent, receipts())
        }

    /**
     * The held flush takes its ids out of the pipeline's pacer (unit-test review, step 3a), driven through the real flush:
     * an id the pacer owes Bob is held, the held flush seals it, and the pacer no longer owes it.
     */
    @Test
    fun theHeldFlushTakesItsIdsOutOfThePipelinesPacer() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val pipeline =
                MeshManager::class.java
                    .getDeclaredField("pipeline")
                    .apply { isAccessible = true }
                    .get(rig.manager) as InboundPipeline
            val id = FrameId.new()
            // The minute's first id goes at once; the next is owed to its end.
            assertNotNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, FrameId.new(), rig.now))
            assertNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, id, rig.now))
            assertEquals(setOf(id), pipeline.reAnswersOwedTo(rig.bob.nodeId))
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue("the flush took it out of the pacer", pipeline.reAnswersOwedTo(rig.bob.nodeId).isEmpty())
        }

    /**
     * Crypto review of step 3a, revision 65 §5 on the held flush: a heal's flush of a set peer's held answer that comes
     * back NOT_SENT (no live session) puts it back in the hold, rather than dropping it with the detached set.
     */
    @Test
    fun aHealFlushNotSentKeepsTheAnswerHeld() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            coEvery {
                ratchet.sealCtl(any(), any(), any(), any(), any(), any<RatchetSessions.SealAad>(), any(), any(), any(), any(), any(), any())
            } returns RatchetSessions.AnswerSeal.NotSent
            val manager = rig.build(ratchet = ratchet)
            val id = FrameId.new()
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            // What the heal runs for every peer with a hold.
            manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue("still held", id in manager.heldTicksFor(rig.bob.nodeId))
        }

    /**
     * The 60 s pass's held flush guards each peer alone (the supervisor's round 5): a peer whose read throws doesn't end the
     * walk, so Bob, whose held ✓✓ a live session takes, still has it flushed. Bob reads no sealed receipt, so it goes in the
     * clear, where a test sees it.
     */
    @Test
    fun theHeldPassGoesOnPastPeersWhoseReadThrows() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val ratchet = heldPassRatchet(rig)
            coEvery { ratchet.answerSessionOf(any()) } throws IllegalStateException("the set store threw")
            coEvery { ratchet.answerSessionOf(rig.bob.nodeId) } returns "live"
            coEvery { ratchet.sealsInSet(any()) } returns false
            val manager = rig.build(ratchet = ratchet)
            (1..THROWING_PEERS).forEach { manager.holdDeclinedTicks("peer$it", listOf(FrameId.new())) }
            val id = FrameId.new()
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            // The walk's order isn't fixed: every throwing peer was still read, whichever came before Bob.
            (1..THROWING_PEERS).forEach { coVerify { ratchet.answerSessionOf("peer$it") } }
            assertFalse("bob's held ✓✓ went", id in manager.heldTicksFor(rig.bob.nodeId))
            assertEquals("in the clear: bob reads no sealed one", 1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
        }

    /**
     * A ✓✓ held only because the set store's read failed is released once it answers (the supervisor's round 5, revision
     * 177): toward a peer the set doesn't govern it goes by today's classical path at the next pass, never waiting for a
     * set session that won't exist. Bob reads no sealed receipt, so that path is the cleartext receipt.
     */
    @Test
    fun aTickHeldOnAFailedSetReadGoesByTheClassicalPathOnceTheReadSucceeds() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val ratchet = heldPassRatchet(rig)
            var fault = true
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                check(!fault) { "the set store threw" }
                false
            }
            val manager = rig.build(ratchet = ratchet)
            val id = FrameId.new()
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            val receipts = { rig.sentFrames().count { it.type == FrameType.RECEIPT } }
            assertTrue("held on the fault, never in the clear", id in manager.heldTicksFor(rig.bob.nodeId))
            assertEquals(0, receipts())

            fault = false
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertFalse("released", id in manager.heldTicksFor(rig.bob.nodeId))
            assertEquals("by the classical path: the cleartext receipt bob reads", 1, receipts())
        }

    /**
     * The same release for a first delivery's ✓✓ held for consent on a failed read (crypto's round 5 finding C): once the
     * read says the set doesn't govern Bob, it goes by the classical path, and Bob, who can't take a sealed tick, gets the
     * cleartext receipt rather than a hold renewed at every heal.
     */
    @Test
    fun aWithheldTickHeldOnAFailedSetReadGoesInTheClearToAPeerThatCantReadASealedOne() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val ratchet = heldPassRatchet(rig)
            var fault = true
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                check(!fault) { "the set store threw" }
                false
            }
            val manager = rig.build(ratchet = ratchet)
            // Routed on the failed read: held for consent, the fault noted.
            val id = FrameId.new()
            assertTrue("read as the set's", pipelineOf(manager).readsSealedInSet(rig.bob.nodeId, holding = listOf(id)))
            manager.holdWithheldTick(rig.bob.nodeId, id)

            fault = false
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertTrue("released", manager.withheldTicksFor(rig.bob.nodeId).isEmpty())
            assertEquals("in the clear: bob reads no sealed tick", 1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
        }

    /**
     * Crypto's round 5 finding A: the heal is still the backstop of a classical pair's held answers. Bob, outside the keep
     * set and no set peer, has a ✓✓ held (our own init unanswered when it was due) and no open's flush took it; the heal
     * flushes it as before the set, in the clear since Bob reads no sealed one.
     */
    @Test
    fun theHealStillFlushesAClassicalAuthorsHeldAnswers() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val manager = rig.build(ratchet = heldPassRatchet(rig))
            val id = FrameId.new()
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            manager.flushHeldOnHeal()
            advanceUntilIdle()
            assertFalse("the heal flushed it", id in manager.heldTicksFor(rig.bob.nodeId))
            assertEquals(1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
        }

    /**
     * Crypto's round 5 finding B: the re-answer pacer's gate read throwing gives the due batch back, owed, rather than
     * losing it with the detached batch (§4: owed ids are never dropped).
     */
    @Test
    fun aReAnswerBatchWhoseGateReadThrowsStaysOwed() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES)
            val ratchet = heldPassRatchet(rig)
            // A set peer, so the pass's sweep of gone peers leaves its debt alone.
            coEvery { ratchet.isInSet(rig.bob.nodeId) } returns true
            coEvery { ratchet.answerSessionOf(any()) } throws IllegalStateException("the set store threw")
            val pipeline = pipelineOf(rig.build(ratchet = ratchet))
            val id = FrameId.new()
            // The minute's first id goes at once; the next is owed to its end.
            assertNotNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, FrameId.new(), rig.now))
            assertNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, id, rig.now))
            pipeline.stepSetTimers(rig.now + 2 * MINUTE_MS, restarted = false)
            advanceUntilIdle()
            assertEquals("still owed", setOf(id), pipeline.reAnswersOwedTo(rig.bob.nodeId))
        }

    /**
     * Round 6 (the security review): the release after a failed set read sends the ids held on the fault alone. A ✓✓
     * withheld for Bob's consent beside them stays held when the read then says the set doesn't govern Bob.
     */
    @Test
    fun theReleaseSendsOnlyTheIdsHeldOnTheFault() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val ratchet = heldPassRatchet(rig)
            var fault = true
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                check(!fault) { "the set store threw" }
                false
            }
            val manager = rig.build(ratchet = ratchet)
            val consent = FrameId.new()
            manager.holdWithheldTick(rig.bob.nodeId, consent)
            val onFault = FrameId.new()
            assertTrue(pipelineOf(manager).readsSealedInSet(rig.bob.nodeId, holding = listOf(onFault)))
            manager.holdWithheldTick(rig.bob.nodeId, onFault)

            fault = false
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertEquals("the consent hold stays, the fault's id went", setOf(consent), manager.withheldTicksFor(rig.bob.nodeId))
            assertEquals("one receipt, the fault's", 1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
        }

    /**
     * Round 6 (crypto and security): a release whose seal throws loses nothing. The id goes back to the hold, noted again,
     * and the next pass releases it.
     */
    @Test
    fun aReleaseWhoseSealThrowsHoldsTheIdAgainAndRetriesIt() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val ratchet = heldPassRatchet(rig)
            var fault = true
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                check(!fault) { "the set store threw" }
                false
            }
            var sealThrows = true
            coEvery {
                ratchet.sealCtl(any(), any(), any(), any(), any(), any<RatchetSessions.SealAad>(), any(), any(), any(), any(), any(), any())
            } answers {
                check(!sealThrows) { "the seal threw" }
                // Bob takes no sealed tick here: the classical fallback is the cleartext receipt.
                RatchetSessions.AnswerSeal.CannotSeal
            }
            val manager = rig.build(ratchet = ratchet)
            val id = FrameId.new()
            assertTrue(pipelineOf(manager).readsSealedInSet(rig.bob.nodeId, holding = listOf(id)))
            manager.holdWithheldTick(rig.bob.nodeId, id)

            fault = false
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertEquals("held again", setOf(id), manager.withheldTicksFor(rig.bob.nodeId))

            sealThrows = false
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertTrue("released at the next pass", manager.withheldTicksFor(rig.bob.nodeId).isEmpty())
            assertEquals("by the classical fallback", 1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
        }

    /**
     * Round 6 (crypto): a re-answer batch whose row read throws inside its send stays owed (§4: owed ids are never
     * dropped), though the gate had already handed it on.
     */
    @Test
    fun aReAnswerBatchWhoseRowReadThrowsStaysOwed() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES)
            val ratchet = heldPassRatchet(rig)
            coEvery { ratchet.isInSet(rig.bob.nodeId) } returns true
            coEvery { ratchet.answerSessionOf(rig.bob.nodeId) } returns "live"
            val pipeline = pipelineOf(rig.build(ratchet = ratchet))
            coEvery { rig.messages.find(any()) } throws IllegalStateException("the row read threw")
            val id = FrameId.new()
            assertNotNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, FrameId.new(), rig.now))
            assertNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, id, rig.now))
            pipeline.stepSetTimers(rig.now + 2 * MINUTE_MS, restarted = false)
            advanceUntilIdle()
            assertEquals("still owed", setOf(id), pipeline.reAnswersOwedTo(rig.bob.nodeId))
        }

    // --- The session-set contract §8, revision 177: a blocked peer receives nothing held ---

    /** [heldPassRatchet], with Bob's answer session read as live by the passes' reads that seal nothing. */
    private fun liveAnswerRatchet(rig: Rig): RatchetSessions =
        heldPassRatchet(rig).also { coEvery { it.answerSessionOf(rig.bob.nodeId) } returns "live" }

    /** A DM of [p]'s to this phone, as a row in the rig's database: what a held ✓✓ answers. */
    private suspend fun Rig.dmRowFrom(p: Party): String =
        FrameId.new().also { id ->
            db.messageDao().upsert(MessageEntity(id = id, senderId = p.nodeId, conversationId = p.nodeId, body = "hi", sentAt = 1L))
        }

    /**
     * A blocked peer receives nothing held ([MeshManager.flushHeldReactions]).
     */
    @Test
    fun aBlockedPeerReceivesNothingHeldOne() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val manager = rig.build(ratchet = liveAnswerRatchet(rig))
            val id = FrameId.new()
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            rig.blockList().value = setOf(rig.bob.nodeId)
            manager.flushHeldOnHeal()
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertTrue("nothing sent toward bob", rig.sentFrames().none { it.recipientId == rig.bob.nodeId })
            assertEquals("still held", setOf(id), manager.heldTicksFor(rig.bob.nodeId))

            rig.blockList().value = emptySet()
            manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("one frame toward bob", 1, rig.sentChatFrames().count { it.recipientId == rig.bob.nodeId })
            assertTrue(manager.heldTicksFor(rig.bob.nodeId).isEmpty())
        }

    /** A blocked peer receives nothing held ([MeshManager.flushHeldReactions]). */
    @Test
    fun aBlockedPeerReceivesNothingHeldTwo() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val manager = rig.build(ratchet = liveAnswerRatchet(rig))
            manager.sendReaction("m1", "👍", recipientId = rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue("held: no session Bob holds yet", manager.holdsReactionFor(rig.bob.nodeId))
            rig.answered(rig.bob)
            rig.blockList().value = setOf(rig.bob.nodeId)
            manager.flushHeldOnHeal()
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertTrue("nothing sent toward bob", rig.sentChatFrames().isEmpty())
            assertTrue("still held", manager.holdsReactionFor(rig.bob.nodeId))

            rig.blockList().value = emptySet()
            manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("one frame toward bob", 1, rig.sentChatFrames().count { it.recipientId == rig.bob.nodeId })
            assertFalse(manager.holdsReactionFor(rig.bob.nodeId))
        }

    /**
     * A blocked peer receives nothing held ([InboundPipeline.dropReAnswersAtBlock], revision 68 §4).
     */
    @Test
    fun aBlockedPeerReceivesNothingHeldThree() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES)
            val ratchet = heldPassRatchet(rig)
            coEvery { ratchet.isInSet(rig.bob.nodeId) } returns true
            coEvery { ratchet.answerSessionOf(rig.bob.nodeId) } returns "live"
            val pipeline = pipelineOf(rig.build(ratchet = ratchet))
            val id = FrameId.new()
            assertNotNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, FrameId.new(), rig.now))
            assertNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, id, rig.now))
            rig.blockList().value = setOf(rig.bob.nodeId)
            // What [BlockListWatch] runs.
            pipeline.onBlocked(rig.bob.nodeId)
            pipeline.dropReAnswersAtBlock(rig.bob.nodeId)
            assertTrue("nothing owed", pipeline.reAnswersOwedTo(rig.bob.nodeId).isEmpty())

            rig.blockList().value = emptySet()
            pipeline.stepSetTimers(rig.now + 2 * MINUTE_MS, restarted = true)
            advanceUntilIdle()
            assertTrue("nothing owed again", pipeline.reAnswersOwedTo(rig.bob.nodeId).isEmpty())
            assertTrue("and nothing sent", rig.sentFrames().none { it.recipientId == rig.bob.nodeId })
        }

    /**
     * A blocked peer receives nothing held ([MeshManager.flushHeldTicksNowLive]).
     */
    @Test
    fun aBlockedPeerReceivesNothingHeldFour() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val ratchet = heldPassRatchet(rig)
            var fault = true
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                check(!fault) { "the set store threw" }
                false
            }
            val manager = rig.build(ratchet = ratchet)
            val id = FrameId.new()
            assertTrue("read as the set's", pipelineOf(manager).readsSealedInSet(rig.bob.nodeId, holding = listOf(id)))
            manager.holdWithheldTick(rig.bob.nodeId, id)
            val receipts = { rig.sentFrames().count { it.type == FrameType.RECEIPT } }

            rig.blockList().value = setOf(rig.bob.nodeId)
            fault = false
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertEquals("still held", setOf(id), manager.withheldTicksFor(rig.bob.nodeId))
            assertEquals("nothing sent", 0, receipts())

            rig.blockList().value = emptySet()
            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertTrue("released", manager.withheldTicksFor(rig.bob.nodeId).isEmpty())
            assertEquals("by the classical path", 1, receipts())
        }

    /** A blocked peer receives nothing held ([HeldReceipts.MAX_OUTSIDE_AUTHORS], revision 177). */
    @Test
    fun aBlockedPeerReceivesNothingHeldFive() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carol = party()
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId, carol.nodeId))
            rig.blockList().value = setOf(rig.bob.nodeId)
            val manager = rig.manager
            manager.holdDeclinedTicks(carol.nodeId, listOf(FrameId.new()))
            rig.clockNow += 1
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(FrameId.new()))
            (1..OUTSIDE_AUTHORS).forEach {
                rig.clockNow += 1
                manager.holdDeclinedTicks("stranger$it", listOf(FrameId.new()))
            }
            advanceUntilIdle()
            // The bound is applied off the hold's path (a hold inside a DM's claim can't read the keep set).
            awaitTrue("bob, held longest outside, evicted") { manager.heldTicksFor(rig.bob.nodeId).isEmpty() }
            assertEquals("the kept contact lost nothing", 1, manager.heldTicksFor(carol.nodeId).size)
            assertEquals(
                "every stranger kept",
                OUTSIDE_AUTHORS,
                (1..OUTSIDE_AUTHORS).count { manager.heldTicksFor("stranger$it").isNotEmpty() },
            )
        }

    /**
     * Revision 177's outside budget over a group route out of the keep set: a co-member's departure from an accepted
     * group's roster counts its holds as outside at once, so past the budget they go with no further hold to wake a trim.
     */
    @Test
    fun aCoMemberWhoDepartsTheRosterCountsAsOutsideAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            val carol = party()

            fun roster(vararg members: String) =
                GroupEntity(
                    groupId = "g-roster",
                    name = "",
                    members = GroupMembersStore.encode(listOf(rig.me.nodeId) + members),
                    createdBy = rig.me.nodeId,
                    createdAt = 0L,
                )
            val rows = MutableStateFlow(listOf(roster(carol.nodeId)))
            coEvery { rig.groups.observeGroups() } returns rows
            coEvery { rig.groups.active() } answers { rows.value }
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf("g-roster"))
            val manager = rig.manager
            manager.start()
            // The start's first acceptance pass, which flushes what waits toward a kept peer, before anything is held.
            rig.await(1) {
                rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            // The roster watch's first read, so the departure below is its diff and not its first read.
            rig.await(1) {
                rig.metrics
                    .keys()
                    .rosterPasses
                    .toInt()
            }
            manager.holdDeclinedTicks(carol.nodeId, listOf(FrameId.new()))
            (1..OUTSIDE_AUTHORS).forEach {
                rig.clockNow += 1
                manager.holdDeclinedTicks("stranger$it", listOf(FrameId.new()))
            }
            advanceUntilIdle()
            awaitTrue("the last stranger's trim kept carol") { !manager.heldOverBound() }
            assertEquals("carol held, a kept co-member", 1, manager.heldTicksFor(carol.nodeId).size)

            rows.value = listOf(roster())
            awaitTrue("carol, held longest outside, evicted") { manager.heldTicksFor(carol.nodeId).isEmpty() }
            assertEquals(
                "every stranger kept",
                OUTSIDE_AUTHORS,
                (1..OUTSIDE_AUTHORS).count { manager.heldTicksFor("stranger$it").isNotEmpty() },
            )
            manager.stop()
        }

    /**
     * Revision 177's outside budget over the delete route out of the keep set: Bob, kept only because this phone wrote to
     * him, leaves it when that DM goes, and past the budget his holds go with no further hold to wake a trim.
     */
    @Test
    fun aPeerKeptByOurOwnDmCountsAsOutsideOnceItIsDeleted() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope, realMessages = true)
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(emptySet())
            val mine = FrameId.new()
            rig.db.messageDao().upsert(
                MessageEntity(id = mine, senderId = rig.me.nodeId, conversationId = rig.bob.nodeId, body = "mine", sentAt = 1L),
            )
            val manager = rig.manager
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(rig.dmRowFrom(rig.bob)))
            (1..OUTSIDE_AUTHORS).forEach {
                rig.clockNow += 1
                manager.holdDeclinedTicks("stranger$it", listOf(FrameId.new()))
            }
            advanceUntilIdle()
            awaitTrue("the last stranger's trim kept bob") { !manager.heldOverBound() }
            assertEquals("bob held, kept by our DM", 1, manager.heldTicksFor(rig.bob.nodeId).size)

            rig.messages.delete(mine)
            awaitTrue("bob, held longest outside, evicted") { manager.heldTicksFor(rig.bob.nodeId).isEmpty() }
            assertEquals(
                "every stranger kept",
                OUTSIDE_AUTHORS,
                (1..OUTSIDE_AUTHORS).count { manager.heldTicksFor("stranger$it").isNotEmpty() },
            )
        }

    /**
     * Revision 177's outside budget when the roster watch never sees a member: Room's flow keeps only the latest roster, so a
     * co-member added and gone between two emissions is in neither, while a trim between them reads him as kept. Every
     * roster emission makes the held bounds read the keep set again, so past the budget he goes all the same.
     */
    @Test
    fun aCoMemberTheRosterWatchNeverSawCountsAsOutsideAtTheNextRoster() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            val carol = party()

            fun roster(vararg members: String) =
                GroupEntity(
                    groupId = "g-roster",
                    name = "",
                    members = GroupMembersStore.encode(listOf(rig.me.nodeId) + members),
                    createdBy = rig.me.nodeId,
                    createdAt = 0L,
                )
            // What the watch's flow emits, and what the keep set's own read finds: apart, as a conflated flow leaves them.
            val emitted = MutableStateFlow(emptyList<GroupEntity>())
            var active = emptyList<GroupEntity>()
            coEvery { rig.groups.observeGroups() } returns emitted
            coEvery { rig.groups.active() } answers { active }
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf("g-roster"))
            val manager = rig.manager
            manager.start()
            // The start's first acceptance pass sends what waits toward a kept peer, and the watch's first read forgets: both
            // before anything is held.
            rig.await(1) {
                rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            rig.await(1) {
                rig.metrics
                    .keys()
                    .rosterPasses
                    .toInt()
            }

            // Carol is a co-member only in the roster no emission carries.
            active = listOf(roster(carol.nodeId))
            manager.holdDeclinedTicks(carol.nodeId, listOf(FrameId.new()))
            (1..OUTSIDE_AUTHORS).forEach {
                rig.clockNow += 1
                manager.holdDeclinedTicks("stranger$it", listOf(FrameId.new()))
            }
            awaitTrue("the last stranger's trim kept carol") { !manager.heldOverBound() }
            assertEquals("carol held, a kept co-member", 1, manager.heldTicksFor(carol.nodeId).size)

            active = listOf(roster())
            emitted.value = listOf(roster())
            rig.await(2) {
                rig.metrics
                    .keys()
                    .rosterPasses
                    .toInt()
            }
            awaitTrue("carol, held longest outside, evicted") { manager.heldTicksFor(carol.nodeId).isEmpty() }
            assertEquals(
                "every stranger kept",
                OUTSIDE_AUTHORS,
                (1..OUTSIDE_AUTHORS).count { manager.heldTicksFor("stranger$it").isNotEmpty() },
            )
            manager.stop()
        }

    /**
     * As [aCoMemberTheRosterWatchNeverSawCountsAsOutsideAtTheNextRoster], with the roster the same before and after: Carol
     * joins and leaves between two emissions, so the second equals the first (Room emits it all the same, once per
     * invalidation). A trim between them reads her as kept; the second emission makes the bounds read the keep set again.
     */
    @Test
    fun aCoMemberWhoCameAndWentBetweenEqualRostersCountsAsOutside() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            val alice = party()
            val carol = party()

            fun roster(vararg members: String) =
                GroupEntity(
                    groupId = "g-roster",
                    name = "",
                    members = GroupMembersStore.encode(listOf(rig.me.nodeId) + members),
                    createdBy = rig.me.nodeId,
                    createdAt = 0L,
                )
            // Room's flow emits after every invalidation, equal rows or not: a shared flow keeps both equal values.
            val emitted = MutableSharedFlow<List<GroupEntity>>(replay = 1)
            emitted.emit(listOf(roster(alice.nodeId)))
            var active = listOf(roster(alice.nodeId))
            coEvery { rig.groups.observeGroups() } returns emitted
            coEvery { rig.groups.active() } answers { active }
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf("g-roster"))
            val manager = rig.manager
            manager.start()
            // The start's first acceptance pass and the watch's first read, before anything is held.
            rig.await(1) {
                rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            rig.await(1) {
                rig.metrics
                    .keys()
                    .rosterPasses
                    .toInt()
            }

            // Carol joins, held for and read as kept by the strangers' trim, and leaves again: no emission carries her.
            active = listOf(roster(alice.nodeId, carol.nodeId))
            manager.holdDeclinedTicks(carol.nodeId, listOf(FrameId.new()))
            (1..OUTSIDE_AUTHORS).forEach {
                rig.clockNow += 1
                manager.holdDeclinedTicks("stranger$it", listOf(FrameId.new()))
            }
            awaitTrue("the last stranger's trim kept carol") { !manager.heldOverBound() }
            assertEquals("carol held, a kept co-member", 1, manager.heldTicksFor(carol.nodeId).size)

            active = listOf(roster(alice.nodeId))
            emitted.emit(listOf(roster(alice.nodeId)))
            awaitTrue("carol, held longest outside, evicted") { manager.heldTicksFor(carol.nodeId).isEmpty() }
            assertEquals(
                "every stranger kept",
                OUTSIDE_AUTHORS,
                (1..OUTSIDE_AUTHORS).count { manager.heldTicksFor("stranger$it").isNotEmpty() },
            )
            manager.stop()
        }

    /**
     * A roster read that fails fails closed: every author counts as outside until a trim reads the keep set, so a co-member
     * gone meanwhile is evicted past the budget, and the watch reads again rather than ending for the session.
     */
    @Test
    fun aRosterReadThatFailsCountsEveryAuthorAsOutside() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            val carol = party()
            val row =
                GroupEntity(
                    groupId = "g-roster",
                    name = "",
                    members = GroupMembersStore.encode(listOf(rig.me.nodeId, carol.nodeId)),
                    createdBy = rig.me.nodeId,
                    createdAt = 0L,
                )
            // The watch's rows, null while the read fails; the keep set's own read, apart.
            val watched = MutableStateFlow<List<GroupEntity>?>(listOf(row))
            var active = listOf(row)
            coEvery { rig.groups.observeGroups() } returns watched.map { it ?: error("the rosters can't be read") }
            coEvery { rig.groups.active() } answers { active }
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf("g-roster"))
            val manager = rig.manager
            manager.start()
            rig.await(1) {
                rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            manager.holdDeclinedTicks(carol.nodeId, listOf(FrameId.new()))
            (1..OUTSIDE_AUTHORS).forEach {
                rig.clockNow += 1
                manager.holdDeclinedTicks("stranger$it", listOf(FrameId.new()))
            }
            awaitTrue("the last stranger's trim kept carol") { !manager.heldOverBound() }
            assertEquals("carol held, a kept co-member", 1, manager.heldTicksFor(carol.nodeId).size)

            active = emptyList()
            watched.value = null
            awaitTrue("carol, held longest outside, evicted") { manager.heldTicksFor(carol.nodeId).isEmpty() }
            watched.value = listOf(row)
            manager.stop()
        }

    /**
     * Revision 177's total of 4,096 still holds while the keep set can't be read: the author holding the most loses its
     * oldest, whoever it is, rather than the store growing for as long as the read fails.
     */
    @Test
    fun pastTheTotalWithTheKeepSetUnreadableTheLargestHolderGivesWay() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            coEvery { rig.settings.acceptedConversations } returns flow { throw IllegalStateException("the keep set can't be read") }
            val manager = rig.manager
            (1..TOTAL_AUTHORS).forEach { author ->
                rig.clockNow += 1
                manager.holdDeclinedTicks("author$author", (1..PER_AUTHOR).map { FrameId.new() })
            }
            advanceUntilIdle()
            awaitTrue("the total holds") { manager.heldTickCount() == TOTAL_HELD }
            assertEquals(TOTAL_HELD, (1..TOTAL_AUTHORS).sumOf { manager.heldTicksFor("author$it").size })
        }

    /** Held ✓✓, an answer and a first delivery's, survive a restart. */
    @Test
    fun heldTicksSurviveARestart() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val answer = rig.dmRowFrom(rig.bob)
            val first = rig.dmRowFrom(rig.bob)
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(answer))
            rig.manager.holdWithheldTick(rig.bob.nodeId, first)
            advanceUntilIdle()
            // Written off the hold's path.
            awaitTrue("both written") {
                rig.db
                    .heldReceiptDao()
                    .readable()
                    .size == 2
            }

            rig.stubProfileState(MutableStateFlow(0L))
            val again = rig.build()
            again.start()
            try {
                assertEquals("the answer held", setOf(answer), again.heldTicksFor(rig.bob.nodeId))
                assertEquals("the first delivery's held", setOf(first), again.withheldTicksFor(rig.bob.nodeId))
            } finally {
                again.stop()
            }
        }

    /**
     * The mark of a ✓✓ held on a failed set read survives a restart: after it, the read succeeds and the classical path
     * releases that id alone, while the id held for Bob's consent beside it stays held.
     */
    @Test
    fun theFaultMarkSurvivesARestartAndTheConsentHoldStaysHeld() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val ratchet = heldPassRatchet(rig)
            var fault = true
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                check(!fault) { "the set store threw" }
                false
            }
            val manager = rig.build(ratchet = ratchet)
            val consent = rig.dmRowFrom(rig.bob)
            manager.holdWithheldTick(rig.bob.nodeId, consent)
            val onFault = rig.dmRowFrom(rig.bob)
            assertTrue(pipelineOf(manager).readsSealedInSet(rig.bob.nodeId, holding = listOf(onFault)))
            manager.holdWithheldTick(rig.bob.nodeId, onFault)
            advanceUntilIdle()
            awaitTrue("both written, the fault's marked") {
                rig.db
                    .heldReceiptDao()
                    .readable()
                    .map { it.messageId to it.onFault }
                    .toSet() == setOf(consent to false, onFault to true)
            }

            fault = false
            rig.stubProfileState(MutableStateFlow(0L))
            val again = rig.build(ratchet = ratchet)
            again.start()
            try {
                again.flushHeldTicksNowLive()
                advanceUntilIdle()
                awaitTrue("the fault's id released") { again.withheldTicksFor(rig.bob.nodeId) == setOf(consent) }
                assertEquals("one receipt, the fault's", 1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
            } finally {
                again.stop()
            }
        }

    /**
     * Revision 177's periodic passes toward a classical author outside the keep set: its held answer goes at the heal, as
     * before the set, while its first delivery's ✓✓, held only because the check failed, goes at the next 60 s pass by the
     * classical path once the check reads. Bob reads no sealed receipt, so both go in the clear.
     */
    @Test
    fun aClassicalOutsideAuthorsAnswerGoesAtTheHealAndItsFaultHeldFirstDeliveryAtThePass() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val ratchet = heldPassRatchet(rig)
            var fault = true
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                check(!fault) { "the set store threw" }
                false
            }
            val manager = rig.build(ratchet = ratchet)
            val first = FrameId.new()
            assertTrue("read as the set's", pipelineOf(manager).readsSealedInSet(rig.bob.nodeId, holding = listOf(first)))
            manager.holdWithheldTick(rig.bob.nodeId, first)
            val answer = FrameId.new()
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(answer))
            val receipts = { rig.sentFrames().count { it.type == FrameType.RECEIPT } }
            fault = false

            manager.flushHeldOnHeal()
            advanceUntilIdle()
            assertTrue("the answer went at the heal", manager.heldTicksFor(rig.bob.nodeId).isEmpty())
            assertEquals("the first delivery waits for the pass", setOf(first), manager.withheldTicksFor(rig.bob.nodeId))
            assertEquals(1, receipts())

            manager.flushHeldTicksNowLive()
            advanceUntilIdle()
            assertTrue("the first delivery went at the pass", manager.withheldTicksFor(rig.bob.nodeId).isEmpty())
            assertEquals("by the classical path", 2, receipts())
        }

    /**
     * A blocked peer receives nothing held ([InboundPipeline.sendReAnswers], revisions 68 and 177).
     */
    @Test
    fun aBlockedPeerReceivesNothingHeldSix() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES)
            val ratchet = heldPassRatchet(rig)
            coEvery { ratchet.isInSet(rig.bob.nodeId) } returns true
            coEvery { ratchet.answerSessionOf(rig.bob.nodeId) } returns "live"
            val pipeline = pipelineOf(rig.build(ratchet = ratchet))
            val id = FrameId.new()
            coEvery { rig.messages.find(id) } returns
                MessageEntity(id = id, senderId = rig.bob.nodeId, conversationId = rig.bob.nodeId, body = "hi", sentAt = 1L)
            assertNotNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, FrameId.new(), rig.now))
            assertNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, id, rig.now))
            val frames = pipeline.reAnswerFrames
            // [InboundSettings.blockedNodeIds] by read: the pass's first, the sweep's ([InboundPipeline.dropGoneReAnswerPeers]),
            // reads an empty set, so the batch reaches the send; the later three, [InboundPipeline.dropGoneAnswerTags]', the
            // keep set's and the send's, read `blocked`.
            val reads = AtomicInteger()
            val blocked = MutableStateFlow(setOf(rig.bob.nodeId))
            coEvery { rig.settings.blockedNodeIds } answers {
                if (reads.incrementAndGet() == 1) MutableStateFlow(emptySet()) else blocked
            }

            pipeline.stepSetTimers(rig.now + 2 * MINUTE_MS, restarted = false)
            advanceUntilIdle()
            assertEquals("the sweep's, dropGoneAnswerTags', the keep set's and the send's reads", 4, reads.get())
            assertEquals("nothing sealed toward bob", frames, pipeline.reAnswerFrames)
            assertTrue("dropped, not owed", pipeline.reAnswersOwedTo(rig.bob.nodeId).isEmpty())
        }

    /** Every `held_receipts` row's message id, read raw: no join with the messages. */
    private suspend fun Rig.heldRowIds(): List<String> =
        db.useReaderConnection { connection ->
            connection.usePrepared("SELECT messageId FROM held_receipts") { statement ->
                buildList { while (statement.step()) add(statement.getText(0)) }
            }
        }

    /** A store in memory that records every author's rows as each write leaves them. */
    private class RecordingHeldStore : HeldReceiptStore {
        val writes = CopyOnWriteArrayList<List<HeldReceiptEntity>>()

        override suspend fun load(): List<HeldReceiptEntity> = emptyList()

        override suspend fun replace(
            peerId: String,
            rows: () -> List<HeldReceiptEntity>,
        ) {
            writes += rows()
        }
    }

    /**
     * The classical release takes a fault-held first delivery with its mark in one step: no write between leaves it held
     * unmarked, which a restart would read as held for consent and never release.
     */
    @Test
    fun theClassicalReleaseNeverWritesAFaultHeldFirstDeliveryUnmarked() =
        runTest(UnconfinedTestDispatcher()) {
            // The store's writer runs inline at each change, always dispatched (an inline executor), never queued behind the
            // test body as `Dispatchers.Unconfined`'s event loop queues it: a write between two steps shows.
            val writes = CoroutineScope(SupervisorJob() + Executor(Runnable::run).asCoroutineDispatcher())
            try {
                val rig = Rig(writes)
                rig.bindLora()
                rig.pinLoraDirect(rig.bob)
                rig.answered(rig.bob)
                rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
                val ratchet = heldPassRatchet(rig)
                var fault = true
                coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                    check(!fault) { "the set store threw" }
                    false
                }
                val store = RecordingHeldStore()
                val manager = rig.build(ratchet = ratchet, heldReceiptStore = store)
                val first = FrameId.new()
                assertTrue(pipelineOf(manager).readsSealedInSet(rig.bob.nodeId, holding = listOf(first)))
                manager.holdWithheldTick(rig.bob.nodeId, first)
                manager.holdDeclinedTicks(rig.bob.nodeId, listOf(FrameId.new()))
                advanceUntilIdle()
                fault = false
                manager.flushHeldTicksNowLive()
                advanceUntilIdle()
                assertTrue("released", manager.withheldTicksFor(rig.bob.nodeId).isEmpty())
                val unmarked = store.writes.flatten().filter { it.messageId == first && !it.onFault }
                assertTrue("written marked: ${store.writes}", store.writes.flatten().any { it.messageId == first && it.onFault })
                assertEquals("never written held and unmarked", emptyList<HeldReceiptEntity>(), unmarked)
            } finally {
                writes.cancel()
            }
        }

    /** The store's write never takes an id whose DM row from that author is gone: a deleted DM's id isn't written back. */
    @Test
    fun aHeldIdWithNoRowIsNotWritten() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val kept = rig.dmRowFrom(rig.bob)
            val gone = FrameId.new()
            HeldReceiptRepository(rig.db).replace(rig.bob.nodeId) {
                listOf(kept, gone).map { HeldReceiptEntity(rig.bob.nodeId, it, firstDelivery = false, onFault = false, heldAt = 1L) }
            }
            assertEquals("nothing unreadable was written", 0, rig.db.heldReceiptDao().deleteUnreadable())
            assertEquals(
                listOf(kept),
                rig.db
                    .heldReceiptDao()
                    .readable()
                    .map { it.messageId },
            )
        }

    /**
     * A whole-thread delete lets go only of the ids whose rows went: a ✓✓ held for a DM that arrived after the delete, before
     * the delete's own drop ran, stays held.
     */
    @Test
    fun aHoldThatLandsAfterAThreadDeleteStays() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope, realMessages = true)
            val old = rig.dmRowFrom(rig.bob)
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(old))
            // The delete's drop, held back until the new DM's ✓✓ is held.
            val drop = checkNotNull(rig.messages.heldReceiptsDropped)
            val owed = CopyOnWriteArrayList<Pair<String, Boolean>>()
            rig.messages.heldReceiptsDropped = { peer, whole -> owed += peer to whole }
            rig.messages.deleteByConversation(rig.bob.nodeId)
            val fresh = rig.dmRowFrom(rig.bob)
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(fresh))
            owed.forEach { (peer, whole) -> drop(peer, whole) }
            advanceUntilIdle()
            awaitTrue("the old one went") { old !in rig.manager.heldTicksFor(rig.bob.nodeId) }
            assertEquals("the new one stays", setOf(fresh), rig.manager.heldTicksFor(rig.bob.nodeId))
        }

    /** A held ✓✓ goes with its DM: deleting the DM drops it, in memory and on disk. */
    @Test
    fun deletingTheDmDropsItsHeldTick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope, realMessages = true)
            val id = rig.dmRowFrom(rig.bob)
            val other = rig.dmRowFrom(rig.bob)
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id, other))
            advanceUntilIdle()
            rig.messages.delete(id)
            advanceUntilIdle()
            awaitTrue("dropped in memory") { rig.manager.heldTicksFor(rig.bob.nodeId) == setOf(other) }
            // The table itself, not the read-back that leaves out a row with no DM.
            awaitTrue("dropped on disk") { rig.heldRowIds() == listOf(other) }

            rig.stubProfileState(MutableStateFlow(0L))
            val again = rig.build()
            again.start()
            try {
                assertEquals("the other survives a restart", setOf(other), again.heldTicksFor(rig.bob.nodeId))
            } finally {
                again.stop()
            }
        }

    /** The manager's pipeline, for a case that drives it. */
    private fun pipelineOf(manager: MeshManager): InboundPipeline =
        MeshManager::class.java
            .getDeclaredField("pipeline")
            .apply { isAccessible = true }
            .get(manager) as InboundPipeline

    /** A real facade over the rig's store, spied so a case can make its reads throw. */
    private fun heldPassRatchet(rig: Rig) =
        spyk(
            RatchetSessions(
                store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                transact = rig.db.sessionTransactor(),
                dhIdentityPriv = { ByteArray(32) { 1 } },
                spkPrivFor = { null },
            ),
        )

    /**
     * Crypto review of step 3a, through the real flush: a held id the pacer owes is taken from it for the flush, and a
     * seal that throws gives it back, so the pacer (and the disk beside it) still owes it rather than neither.
     */
    @Test
    fun aHeldFlushWhoseSealThrowsGivesItsIdsBackToThePacer() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            coEvery {
                ratchet.sealCtl(any(), any(), any(), any(), any(), any<RatchetSessions.SealAad>(), any(), any(), any(), any(), any(), any())
            } throws IllegalStateException("the seal failed")
            val manager = rig.build(ratchet = ratchet)
            val pipeline =
                MeshManager::class.java
                    .getDeclaredField("pipeline")
                    .apply { isAccessible = true }
                    .get(manager) as InboundPipeline
            val id = FrameId.new()
            assertNotNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, FrameId.new(), rig.now))
            assertNull(pipeline.oweReAnswerForTest(rig.bob.nodeId, id, rig.now))
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            val thrown = runCatching { manager.flushHeldReactions(rig.bob.nodeId) }.exceptionOrNull()
            advanceUntilIdle()
            assertEquals("given back to the pacer", setOf(id), pipeline.reAnswersOwedTo(rig.bob.nodeId))
            assertTrue("and held again", id in manager.heldTicksFor(rig.bob.nodeId))
            // The flush's round may catch the throw or pass it on; either way the id is owed.
            thrown?.let { assertTrue(it.message.orEmpty(), it is IllegalStateException) }
        }

    /**
     * Revision 65 §5 on the re-answer: an answer is held, never dropped. A sealed-again re-answer that comes back NOT_SENT
     * (no live session) after its pre-release took it out of the hold goes back to the hold.
     */
    @Test
    fun aReAnswerNotSentGoesBackToTheHold() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            coEvery {
                ratchet.sealCtl(any(), any(), any(), any(), any(), any<RatchetSessions.SealAad>(), any(), any(), any(), any(), any(), any())
            } returns RatchetSessions.AnswerSeal.NotSent
            val manager = rig.build(ratchet = ratchet)
            val id = FrameId.new()
            manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            manager.answerSealedAgain(rig.bob.nodeId, listOf(id))
            advanceUntilIdle()
            assertTrue("held again", id in manager.heldTicksFor(rig.bob.nodeId))
        }

    /**
     * What a flush does with AUTHOR_CANNOT_SEAL today (measurement only): the claim's read names the cause, but the
     * seal asks the same pin and the same bit, so the tick cannot seal, the ✓✓ goes cleartext, nothing is recorded and
     * the cause is dropped with the claim. A sequential flush never counts it; only an author re-pinned with the bit
     * between the claim and the seal would.
     */
    @Test
    fun aFlushToAnAuthorThatLostTheRatchetBitSendsCleartextAndCountsNoReSeal() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val id = FrameId.new()
            rig.coalesce(id)
            advanceUntilIdle()
            assertEquals(mapOf(DmReceiptPath.COALESCER_FLUSH to 1L), rig.metrics.receipts().receiptsDmSealedBy)

            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()

            val cleartext = rig.sentFrames().filter { it.type == FrameType.RECEIPT }
            assertEquals(listOf(id), cleartext.map { WireCodec.decodePayload<ReceiptContent>(it.payload)?.ackId })
            assertEquals(mapOf(DmReceiptPath.COALESCER_FLUSH to 1L), rig.metrics.receipts().receiptsDmSealedBy)
            assertEquals(emptyMap<DmReSealCause, Long>(), rig.metrics.receipts().receiptsReSealedBy)
        }

    /**
     * The hold's own read (#300): an id answered while the set was detached from [MeshManager.releaseHeldTicks]' reach is
     * dropped, not sealed. Here it is held after its answer, which is the state that race leaves.
     */
    @Test
    fun aHeldTickAlreadyAnsweredIsDroppedNotSealed() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val id = FrameId.new()
            rig.coalesce(id)
            advanceUntilIdle()

            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(id))
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()

            assertEquals(1, rig.sentChatFrames().size)
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * An author who drops the ratchet bit between the rule's read and the seal's own (ADR 2026-10.x9fa): the seal cannot be
     * made, the unanswered id takes the cleartext receipt, and the answered id, with no signed tick to carry it, keeps its
     * compact tick under a fresh id.
     */
    @Test
    fun aFailedSealLeavesAnAnsweredIdItsCompactTick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val answered = FrameId.new()
            val fresh = FrameId.new()
            rig.coalesce(answered)
            advanceUntilIdle()
            val signed = rig.sentChatFrames().single()

            // The rule's read sees the bit, and the seal's own read a moment later does not: the author unpinned meanwhile.
            val capable = checkNotNull(rig.peers.find(rig.bob.nodeId))
            var reads = 0
            coEvery { rig.peers.find(rig.bob.nodeId) } answers { if (++reads == 2) capable.copy(capabilities = 0L) else capable }
            rig.coalesce(answered, fresh)
            advanceUntilIdle()

            assertEquals("no second signed ✓✓", 1, rig.sentChatFrames().size)
            assertEquals("the unanswered id's cleartext receipt", 1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
            assertEquals(listOf(answered), ackedBy(rig.loraOffers.last()))
            assertTrue(rig.loraOffers.last().frameId != signed.id)
        }

    /** A held ✓✓ the flush took out of the hold is not gone when its seal throws: it goes back, and the next flush seals it. */
    @Test
    fun aHeldTickWhoseSealThrewGoesBackToTheHold() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.answered(rig.bob)
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(FrameId.new()))

            coEvery { rig.peers.find(rig.bob.nodeId) } throws IllegalStateException("store gone")
            assertTrue(runCatching { rig.manager.flushHeldReactions(rig.bob.nodeId) }.isFailure)

            rig.pinLoraDirect(rig.bob)
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, rig.sentChatFrames().size)
        }

    /**
     * A declined flush holds its ids before its compact offer, which suspends: the answer can commit inside the offer, and
     * the root flush it fires must find the ids. It does, under the flush's claim, so it gives way and contests (counted
     * as held), and the release wakes the hold. Held after the offer, that flush would find nothing and the ids would wait
     * for a heal.
     */
    @Test
    fun aRootFlushDuringADeclinedFlushsOfferFindsTheIdHeld() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            var heldDuringOffer = -1L
            rig.duringLoraOffer = {
                rig.duringLoraOffer = {}
                runBlocking { rig.manager.flushHeldReactions(rig.bob.nodeId) }
                heldDuringOffer = rig.metrics.receipts().receiptsHeld
            }

            rig.coalesce(FrameId.new())
            advanceUntilIdle()

            assertEquals("the root flush met the id under the claim", 1L, heldDuringOffer)
            assertEquals("the compact tick still went", 1, rig.loraOffers.size)
            assertTrue(rig.sentChatFrames().isEmpty())

            rig.answered(rig.bob)
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("still held, and the claim let go", 1, rig.sentChatFrames().size)
        }

    /**
     * The contest's wake, on a started manager: the answer commits inside a declined flush's offer, the root flush gives
     * way to the flush's claim, and the claim's end seals the held ✓✓ with no further flush from anyone.
     */
    @Test
    fun theEndOfAContestedClaimSealsTheHeldTickWithNoFurtherFlush() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.manager.start()
            rig.duringLoraOffer = {
                rig.duringLoraOffer = {}
                runBlocking {
                    rig.answered(rig.bob)
                    rig.manager.flushHeldReactions(rig.bob.nodeId)
                }
            }

            rig.coalesce(FrameId.new())

            rig.await(1) { rig.sentChatFrames().size }
            rig.manager.stop()
        }

    /**
     * A tick files the root its seal committed under, never one read after it (ADR 2026-10.8hn6): a new root committing
     * between the seal and the record leaves the id answered in the old era only, so the new era owes it a tick.
     */
    @Test
    fun aTickFilesTheRootItsSealCommittedUnderNotTheOneHeldAfter() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val dm = FrameId.new()
            rig.forwardStore.duringStore = {
                rig.forwardStore.duringStore = {}
                rig.answered(rig.bob)
            }

            rig.coalesce(dm)
            advanceUntilIdle()
            assertEquals(1, rig.sentChatFrames().size)

            rig.coalesce(dm)
            advanceUntilIdle()
            assertEquals("the new era's own tick", 2, rig.sentChatFrames().size)
        }

    /**
     * A held flush that throws on a later chunk keeps what it had not settled: the chunk that threw goes back to the hold,
     * and the chunk already sealed does not.
     */
    @Test
    fun aHeldFlushThatThrewOnItsSecondChunkKeepsThoseIds() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.answered(rig.bob)
            rig.pinLoraDirect(rig.bob)
            val capable = checkNotNull(rig.peers.find(rig.bob.nodeId))
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, List(DmAckCoalescer.MAX_LORA_TICK_ACKS + 1) { FrameId.new() })
            var reads = 0
            coEvery { rig.peers.find(rig.bob.nodeId) } answers { if (++reads == 2) error("store gone") else capable }

            assertTrue(runCatching { rig.manager.flushHeldReactions(rig.bob.nodeId) }.isFailure)
            assertEquals("the first chunk sealed", 1, rig.sentChatFrames().size)

            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the second chunk's id", 2, rig.sentChatFrames().size)
            assertEquals("the sealed chunk did not go back", 0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /** The hold comes first, so a declined flush whose offer throws leaves the id held and its claim released. */
    @Test
    fun aDeclinedFlushWhoseOfferThrewLeavesTheIdHeld() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.duringLoraOffer = { error("board gone") }

            assertTrue(runCatching { rig.coalesce(FrameId.new()) }.isFailure)

            rig.duringLoraOffer = {}
            rig.answered(rig.bob)
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, rig.sentChatFrames().size)
        }

    /** A decline files nothing: an id the flush could not seal is still unanswered when the session is, and seals then. */
    @Test
    fun aDeclinedFlushFilesNothingSoTheHeldTickStillSeals() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.coalesce(FrameId.new())
            advanceUntilIdle()
            assertTrue(rig.sentChatFrames().isEmpty())

            rig.answered(rig.bob)
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()

            assertEquals(1, rig.sentChatFrames().size)
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * 8hn6 rule 2 at the flush (#300): an author who lost the ratchet bit reads as unanswered whatever the ledger holds,
     * so the flush still reaches its cleartext branch, the only ✓✓ they read.
     */
    @Test
    fun anAuthorWhoLostTheRatchetBitKeepsTheFlushsCleartextReceipt() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val dm = FrameId.new()
            rig.coalesce(dm)
            advanceUntilIdle()

            rig.pin(rig.bob)
            rig.coalesce(dm)
            advanceUntilIdle()

            assertEquals(1, rig.sentChatFrames().size)
            assertEquals(1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /** A root moving for the author ([RatchetSessions.rootChanges]) is what seals a held ✓✓: the manager's own collector. */
    @Test
    fun aRootChangeSealsTheHeldTick() =
        runTest(UnconfinedTestDispatcher()) {
            val roots = MutableSharedFlow<String>(extraBufferCapacity = 8)
            val rig = Rig(backgroundScope, rootChanges = roots)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            rig.pinLoraDirect(rig.bob)
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(FrameId.new()))
            rig.answered(rig.bob)
            rig.manager.start()
            assertTrue("held until the root moves", rig.sentChatFrames().isEmpty())

            // Re-emitted until the tick goes: `rootChanges` has more than one subscriber (the held ticks' collector and the
            // scope anchors' keeper, ADR 2026-11.dgj2), so a subscriber count says nothing about which one is listening.
            // The flush seals a held tick once, and `single()` below still catches a second send.
            rig.await(1) {
                roots.tryEmit(rig.bob.nodeId)
                rig.sentChatFrames().size
            }
            assertEquals(rig.bob.nodeId, rig.sentChatFrames().single().recipientId)
            rig.manager.stop()
        }

    /** A held ✓✓ still declined at the flush is held again, and sealed exactly once when a later flush finds the session. */
    @Test
    fun aHeldTickStillDeclinedIsHeldAgainAndSealedOnceAnswered() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinLoraDirect(rig.bob)
            rig.manager.holdDeclinedTicks(rig.bob.nodeId, listOf(FrameId.new()))

            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue("still nothing to answer under", rig.sentFrames().none { it.type == FrameType.CHAT || it.type == FrameType.RECEIPT })

            rig.answered(rig.bob)
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the re-held id sealed", 1, rig.sentChatFrames().size)
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("and not again", 1, rig.sentChatFrames().size)
        }

    /** A held ✓✓ whose author can no longer read a sealed tick (the ratchet bit gone) goes as the legacy receipt. */
    @Test
    fun aHeldTickForAnAuthorWhoCannotReadASealedOneGoesCleartext() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carol = party()
            rig.pinWithCaps(carol, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            val id = FrameId.new()
            rig.manager.holdDeclinedTicks(carol.nodeId, listOf(id))

            rig.manager.flushHeldReactions(carol.nodeId)
            advanceUntilIdle()
            assertTrue(rig.sentChatFrames().isEmpty())
            assertEquals("the legacy receipt", 1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
        }

    /** [HeldReactions] keeps the newest stamp per message, whatever order they were declined in; other messages stand apart. */
    @Test
    fun heldReactionsKeepTheNewestPerMessage() {
        val held = HeldReactions()

        fun reaction(
            message: String,
            emoji: String,
        ) = MessageContent(body = "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload(messageId = message, emoji = emoji))
        held.hold("bob", reaction("m1", "👍"), at = 2)
        held.hold("bob", reaction("m1", "❤️"), at = 3)
        held.hold("bob", reaction("m1", "😮"), at = 1) // older, declined later: never replaces the newer
        held.hold("bob", reaction("m2", "👍"), at = 1)
        val taken = held.take("bob")
        assertEquals(listOf("m1" to "❤️", "m2" to "👍"), taken.map { (c, _) -> c.rp?.messageId to c.rp?.emoji })
        assertEquals(listOf(3L, 1L), taken.map { it.second })
        assertTrue("taken once", held.take("bob").isEmpty())
    }

    /** Two declined reactions to one message hold the newer only: one signed reaction once the session is answered. */
    @Test
    fun twoDeclinedReactionsToOneMessageSealOnlyTheNewer() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            val message = FrameId.new()
            rig.manager.sendReaction(message, "👍", recipientId = rig.bob.nodeId, group = null)
            rig.clockNow += 1_000
            val newerAt = rig.clockNow
            rig.manager.sendReaction(message, "❤️", recipientId = rig.bob.nodeId, group = null)
            advanceUntilIdle()
            assertEquals("each aired compact as it was declined", 2, rig.loraOffers.size)
            assertTrue(rig.sentChatFrames().isEmpty())

            // The flush runs later than either stamp, so a `sentAt` of `newerAt` is the held stamp, not the flush's clock.
            rig.clockNow += 1_000
            rig.answered(rig.bob)
            rig.manager.flushHeldReactions(rig.bob.nodeId)
            advanceUntilIdle()
            // Sealed under its original stamp (`sealDmReaction` stamps `sentAt` with the hold's `at`): the ❤️'s, not the 👍's.
            assertEquals("one signed reaction, the newer", newerAt, rig.sentChatFrames().single().sentAt)
            assertEquals("no compact copy re-aired", 2, rig.loraOffers.size)
        }

    /**
     * No cleartext receipt where a sealed one was declined: a cleartext receipt purges the DM's signed copy from every
     * custody, so the ratchet step it carries is a frame nobody will re-serve (shape 8 in `crypto-reviewer.md`). With
     * no session, a ratchet-capable author whose prekey will not decode still gets no cleartext receipt for a
     * compact-delivered DM, while an author without the ratchet bit keeps the legacy receipt, the only ✓✓ it reads.
     */
    @Test
    fun aNoSessionTickDeclinesForARatchetPeerAndStaysLegacyForAV1Peer() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            coEvery { rig.peers.find(rig.bob.nodeId) } returns
                PeerEntity(
                    nodeId = rig.bob.nodeId,
                    pubKey = rig.bob.bundle.encoded,
                    capabilities = Protocol.LOCAL_CAPABILITIES,
                    prekeyId = 1,
                    prekeyPub = "not-base64!!!",
                    prekeyProfileAt = 1L,
                    updatedAt = 1L,
                )
            rig.manager.dmAcks.hold(rig.bob.nodeId, FrameId.new())
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()
            assertTrue(
                "declined: no receipt of any form",
                rig.sentFrames().none { it.type == FrameType.RECEIPT || it.type == FrameType.CHAT },
            )

            val carol = party()
            rig.pinWithCaps(carol, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            rig.manager.dmAcks.hold(carol.nodeId, FrameId.new())
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()
            assertEquals("the v1 peer's legacy receipt", 1, rig.sentFrames().count { it.type == FrameType.RECEIPT })
        }

    /**
     * Crypto 5: a coalesced flush past one packet's ids leaves as several compact ticks of at most [LORA_DIRECT_TICK_ACKS]
     * ids, riders included, covering every id once; the signed tick stays one frame at `MAX_LORA_TICK_ACKS`.
     */
    @Test
    fun aCoalescedFlushPastOnePacketLeavesAsSeveralCompactTicks() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val held = List(DmAckCoalescer.MAX_LORA_TICK_ACKS) { FrameId.new() }
            held.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            advanceUntilIdle()

            assertEquals("the signed tick is one frame", 1, rig.sentChatFrames().size)
            val ticks = rig.loraOffers.toList()
            assertEquals(2, ticks.size)
            assertTrue(ticks.all { it.kind == DirectKind.RECEIPT })
            assertEquals("the first under the signed tick's id", rig.sentChatFrames().single().id, ticks.first().frameId)
            val carried = ticks.map { checkNotNull(MessageContentV2.decode(it.plaintext)) }
            assertTrue(carried.all { listOfNotNull(it.ack).size + it.acks.orEmpty().size <= LORA_DIRECT_TICK_ACKS })
            assertEquals(held, carried.flatMap { listOfNotNull(it.ack) + it.acks.orEmpty() })
            assertTrue("each one packet", ticks.all { it.plaintext.size <= LORA_DIRECT_PLAINTEXT_BYTES })
        }

    /**
     * Crypto 6: a DM that waited on its key past the window the far phone takes a compact copy in is flushed signed
     * only; one inside it goes compact too. The post-reset re-seal never does: it repairs the ratchet, which the compact
     * leg never rode.
     */
    @Test
    fun thePendingFlushOffersCompactInsideTheWindowAndTheResetResealNever() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            val fresh = rig.dmRow("fresh", sentAt = rig.now)
            val stale = rig.dmRow("stale", sentAt = rig.now - LORA_DIRECT_SEND_WINDOW_MS)
            coEvery { rig.messages.pendingForRecipient(rig.bob.nodeId) } returns listOf(fresh, stale)

            rig.manager.flushPendingFor(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("both flooded signed", 2, rig.sentChatFrames().size)
            assertEquals(listOf(fresh.id), rig.loraOffers.map { it.frameId })

            rig.loraOffers.clear()
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(fresh)
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue(rig.loraOffers.isEmpty())
        }

    /** One of our DM rows to bob, as `sendChat` writes it. */
    private fun Rig.dmRow(
        body: String,
        sentAt: Long,
    ) = MessageEntity(
        id = FrameId.new(),
        senderId = me.nodeId,
        recipientId = bob.nodeId,
        conversationId = bob.nodeId,
        body = body,
        sentAt = sentAt,
        received = false,
    )

    /**
     * #294: a DM whose board acked its compact copy reads `boardTook`, and a catch-up's `untakenOnly` read drops those rows
     * before the limit, so three newer taken DMs cannot hide an older stranded one.
     */
    @Test
    fun theLoraSourceMarksWhatABoardTookAndLeavesItOutBeforeTheLimitForACatchUp() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val rows = (0 until 4).map { rig.dmRow("dm $it", sentAt = rig.now - 60_000 + it * 1_000L) }
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns rows
            val (oldest, taken) = rows.first() to rows.drop(1)
            taken.forEach { rig.manager.onLoraRadioReached(it.id, "bob", late = false) }
            val source = rig.manager.loraDirectSource()

            assertEquals(listOf(oldest.id), source.unackedTo(rig.bob.nodeId, limit = 3, untakenOnly = true).map { it.frameId })
            val all = source.unackedTo(rig.bob.nodeId, limit = 3)
            assertEquals(taken.reversed().map { it.id }, all.map { it.frameId })
            assertTrue(all.all { it.boardTook })
        }

    /**
     * [MeshManager.loraDirectSource] (Crypto 6): our unacked DMs inside the window, newest first, as compact plaintext with
     * no inline acks and only those that fit one packet; `isUnacked` asks the row again — ours, a DM, no ✓✓, not parked
     * on its key, still young.
     */
    @Test
    fun theLoraSourceIsOurYoungUnackedDmsThatFitOnePacketNewestFirst() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val older = rig.dmRow("older", sentAt = rig.now - 60_000)
            val newer = rig.dmRow("newer", sentAt = rig.now - 1_000)
            val long = rig.dmRow("y".repeat(LORA_DIRECT_PLAINTEXT_BYTES), sentAt = rig.now)
            val stale = rig.dmRow("stale", sentAt = rig.now - LORA_DIRECT_SEND_WINDOW_MS)
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(older, stale, long, newer)
            val source = rig.manager.loraDirectSource()

            val due = source.unackedTo(rig.bob.nodeId, limit = 3)
            assertEquals(listOf(newer.id, older.id), due.map { it.frameId })
            assertEquals(listOf("newer", "older"), due.map { MessageContentV2.decode(it.plaintext)?.body })
            assertEquals(listOf(newer.sentAt, older.sentAt), due.map { it.sentAtMs })
            assertEquals(listOf(newer.id), source.unackedTo(rig.bob.nodeId, limit = 1).map { it.frameId })

            coEvery { rig.messages.find(newer.id) } returns newer
            coEvery { rig.messages.find(older.id) } returns older.copy(received = true)
            coEvery { rig.messages.find(stale.id) } returns stale
            assertTrue(source.isUnacked(newer.id))
            assertFalse("acked", source.isUnacked(older.id))
            assertFalse("past the window", source.isUnacked(stale.id))
            assertFalse("not ours to know", source.isUnacked(FrameId.new()))
        }

    /**
     * [MeshManager.loraBoardMap] (ADR 2026-10.x9fa): pinned peers whose profile names a board, the capability read off the
     * pinned profile, a board two profiles name going to the newer claim alone, never ourselves, and the map following the
     * table on one subscription.
     */
    @Test
    fun theBoardMapRanksAContactBeforeAStrangerThenTheNewestClaimAndNeverHoldsOurOwnBoard() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carol = party()
            val dave = party()

            fun row(
                p: Party,
                node: Long?,
                caps: Long?,
                at: Long,
                key: String? = null,
            ) = PeerEntity(
                nodeId = p.nodeId,
                pubKey = p.bundle.encoded,
                loraNode = node,
                capabilities = caps,
                updatedAt = at,
                loraKey = key,
            )
            val table =
                MutableStateFlow(
                    listOf(
                        row(rig.bob, 0x1234L, Protocol.CAP_LORA_DIRECT, 5L, key = "Ym9i"),
                        // An older claim to bob's board: carol held it before him.
                        row(carol, 0x1234L, Protocol.CAP_LORA_DIRECT, 2L),
                        row(dave, 0x5678L, Protocol.LOCAL_CAPABILITIES, 3L),
                        // Our own row (a pre-fix self pin) and an unpinned claimant never count.
                        row(rig.me, 0x9999L, Protocol.CAP_LORA_DIRECT, 9L),
                        PeerEntity(nodeId = "unpinned", loraNode = 0x4444L, updatedAt = 1L),
                    ),
                )
            coEvery { rig.peers.observePeers() } returns table
            val accepted = MutableStateFlow(emptySet<String>())
            coEvery { rig.settings.acceptedConversations } returns accepted
            coEvery { rig.messages.observeConversationsIAuthoredIn(any()) } returns MutableStateFlow(emptyList())
            val map = rig.manager.loraBoardMap().stateIn(backgroundScope)

            assertEquals(
                mapOf(
                    // Carol's losing claim carries no key that binds the board, so it contests nothing (ADR 2026-10.aajj). The
                    // holder carries the profile's key and its rank.
                    rig.bob.nodeId to LoraBoardHolder(BoardAddr(0x1234u), direct = true, profileVersion = 5L, loraKey = "Ym9i"),
                    dave.nodeId to LoraBoardHolder(BoardAddr(0x5678u), direct = false, profileVersion = 3L),
                ),
                map.value,
            )

            table.value = listOf(row(rig.bob, 0x1234L, Protocol.CAP_LORA_DIRECT, 5L), row(carol, 0x1234L, Protocol.CAP_LORA_DIRECT, 7L))
            withTimeout(AWAIT_MS) { map.first { it.keys == setOf(carol.nodeId) } }

            // A contact outranks a stranger's newer claim: bob's thread is accepted, carol is a stranger.
            accepted.value = setOf(rig.bob.nodeId)
            withTimeout(AWAIT_MS) { map.first { it.keys == setOf(rig.bob.nodeId) } }
            assertTrue("an accepted conversation is a contact's rank", map.value.getValue(rig.bob.nodeId).contact)

            // Our own board is nobody's, whatever stale claim still names it.
            rig.loraBoard.value = LoraBoard(0x1234L, null)
            withTimeout(AWAIT_MS) { map.first { it.isEmpty() } }
        }

    /**
     * A board two profiles claim is contested only by a rival whose own key binds it — the CRC32 of the key is the node
     * number, as on 2.8 — so a bare claim anybody can type never stops our board being taught the holder's key
     * (ADR 2026-10.aajj).
     */
    @Test
    fun aRivalClaimContestsABoardOnlyWhenItsOwnKeyBindsIt() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carol = party()
            val key = ByteArray(32) { it.toByte() }
            val node = LoraContactPolicy.crc32(key).toLong()

            fun row(
                p: Party,
                at: Long,
                k: ByteArray,
            ) = PeerEntity(
                nodeId = p.nodeId,
                pubKey = p.bundle.encoded,
                loraNode = node,
                capabilities = Protocol.CAP_LORA_DIRECT,
                updatedAt = at,
                loraKey = b64(k),
            )
            val table = MutableStateFlow(listOf(row(rig.bob, 5L, key), row(carol, 2L, ByteArray(32) { 9 })))
            coEvery { rig.peers.observePeers() } returns table
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId))
            coEvery { rig.messages.observeConversationsIAuthoredIn(any()) } returns MutableStateFlow(emptyList())
            val map = rig.manager.loraBoardMap().stateIn(backgroundScope)
            withTimeout(AWAIT_MS) { map.first { it.keys == setOf(rig.bob.nodeId) } }
            assertFalse("a key that does not bind the board contests nothing", map.value.getValue(rig.bob.nodeId).contested)
            assertTrue(map.value.getValue(rig.bob.nodeId).contact)

            table.value = listOf(row(rig.bob, 5L, key), row(carol, 2L, key))
            withTimeout(AWAIT_MS) { map.first { it[rig.bob.nodeId]?.contested == true } }
        }

    /**
     * Our profile names the board only while the plane is on, and claims [Protocol.CAP_LORA_DIRECT] only while its DM
     * switch is on too, and only on a manager bound to read `0x11` (ADR 2026-10.x9fa).
     */
    @Test
    fun theProfileNamesTheBoardWhilePlaneIsOnAndClaimsTheDoorWhileDmsAreToo() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            rig.loraBoard.value = LoraBoard(0x1234L, null)

            fun latest(): ProfileContent = WireCodec.decodePayload<ProfileContent>(rig.custodiedProfiles().last().payload)!!

            rig.bindLora()
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            assertEquals(0x1234L, latest().loraNode)
            assertTrue((latest().capabilities ?: 0L) and Protocol.CAP_LORA_DIRECT != 0L)

            rig.loraDmEnabled.value = false
            rig.await(2) { rig.custodiedProfiles().size }
            assertEquals("the board still named", 0x1234L, latest().loraNode)
            assertEquals("the door no longer claimed", 0L, (latest().capabilities ?: 0L) and Protocol.CAP_LORA_DIRECT)

            rig.loraEnabled.value = false
            rig.await(3) { rig.custodiedProfiles().size }
            assertNull("no board named while the plane is off", latest().loraNode)
            rig.manager.stop()
        }

    /**
     * [Protocol.CAP_LORA_DIRECT] is Meshtastic's door (ADR 2026-11.gsqu, Stage 4): claimed only beside a bound Meshtastic
     * board. A MeshCore bind clears the Meshtastic identity ([app.getknit.knit.data.settings.BoardBindPolicy]), and the
     * profile then drops `loraNode` / `loraKey` and the bit together, where it used to keep the bit.
     */
    @Test
    fun theLoraDoorIsClaimedOnlyBesideABoundMeshtasticBoard() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()

            fun latest(): ProfileContent = WireCodec.decodePayload<ProfileContent>(rig.custodiedProfiles().last().payload)!!

            fun claims(): Boolean = (latest().capabilities ?: 0L) and Protocol.CAP_LORA_DIRECT != 0L

            rig.bindLora()
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            assertNull(latest().loraNode)
            assertFalse("no board bound, no door: the switches alone claim nothing", claims())

            rig.loraBoard.value = LoraBoard(0x1234L, "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=")
            rig.await(2) { rig.custodiedProfiles().size }
            assertEquals(0x1234L, latest().loraNode)
            assertTrue(claims())

            // A MeshCore bind: BoardBindPolicy clears lora_board_node and lora_board_key, the switches stay on.
            rig.loraBoard.value = null
            rig.await(3) { rig.custodiedProfiles().size }
            assertNull(latest().loraNode)
            assertNull(latest().loraKey)
            assertFalse("the door goes with the board", claims())
            rig.manager.stop()
        }

    /**
     * Our sealed profile's MeshCore key (ADR 2026-11.gsqu, Stage 4) is claimed only with the seam bound, the plane and its
     * DM switch on and a MeshCore board's key reported with its signature over our bind (Stage 5d, which may land after the
     * key); each change of the claim mints exactly one sealed-only version, and the cleartext profile never moves for it
     * (the key is not on it, and its version moving would tell every carrier).
     */
    @Test
    fun theMeshcoreClaimMintsOneSealedVersionPerChangeAndNeedsTheSeam() =
        runTest(UnconfinedTestDispatcher()) {
            val claims = FakeMeshcoreClaims()
            val rig = Rig(backgroundScope, meshcoreClaims = claims)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            claims.boardKey.value = MESHCORE_KEY

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            rig.healAndAwait()
            assertEquals("a board bound, the switches on, but no seam: no claim, so nothing to publish", 0, claims.puts.size)

            rig.manager.bindMeshcoreDirect()
            rig.healAndAwait()
            assertEquals("bound, but the board has not signed our bind yet (Stage 5d): no claim", 0, claims.puts.size)

            // The signature lands alone, for the key already stored: the one flow wakes the watcher, and the claim mints.
            claims.bindSig.value = MeshcoreBindFixture.sig(rig.me.nodeId)
            rig.await(1) { claims.puts.size }
            rig.healAndAwait()
            assertEquals("one version for the claim, and a heal with nothing changed mints none", 1, claims.puts.size)

            rig.loraDmEnabled.value = false
            rig.await(2) { claims.puts.size }
            rig.loraDmEnabled.value = true
            rig.await(3) { claims.puts.size }
            // The board unbound, then a report that is not a key: both claim nothing, so only the first is a change.
            claims.boardKey.value = null
            rig.await(4) { claims.puts.size }
            claims.boardKey.value = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
            rig.healAndAwait()
            assertEquals(4, claims.puts.size)
            assertEquals("each version is past the one before", claims.puts.sorted(), claims.puts.distinct())
            assertTrue(claims.puts.first() >= rig.now)
            assertEquals("the cleartext profile never moved for it", 1, rig.custodiedProfiles().size)
            rig.manager.stop()
        }

    /**
     * #171 (ADR 2026-10.dmgw): a relay that saw an id in its ten-minute window drops the reset's re-seal, so the
     * same ids are re-sealed once more after [ResetReseal.SECOND_PASS_MS] — only those still unacked, once.
     */
    @Test
    fun aResetsResealGoesOutOnceMoreAfterTheDedupWindow() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            repeat(3) { i -> assertTrue(rig.manager.sendChat("dm $i", recipientId = rig.bob.nodeId)) }
            advanceUntilIdle()
            val (acked, stillOwed, alsoOwed) = rig.saved.toList()

            // Every distinct seal of [id] that went out: a re-seal keeps the original id, so count by payload.
            fun seals(id: String): Int =
                rig.transport.sent
                    .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                    .filter { it.type == FrameType.CHAT && it.id == id }
                    .distinctBy { it.payload.toList() }
                    .size

            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns
                listOf(acked, stillOwed, alsoOwed)
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the reset re-seals each at once", listOf(2, 2, 2), rig.saved.take(3).map { seals(it.id) })

            rig.clockNow += ResetReseal.SECOND_PASS_MS - 1
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("nothing before the window has passed", listOf(2, 2, 2), rig.saved.take(3).map { seals(it.id) })

            // Since the reset: one acked, and a new DM sent under the fresh session.
            assertTrue(rig.manager.sendChat("after the reset", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val afterReset = rig.saved.last()
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns
                listOf(stillOwed, alsoOwed, afterReset)
            rig.clockNow += 1
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the acked one is left alone", 2, seals(acked.id))
            assertEquals("the still-unacked ones go once more", listOf(3, 3), listOf(seals(stillOwed.id), seals(alsoOwed.id)))
            assertEquals("a DM sent after the reset is not the reset's to re-seal", 1, seals(afterReset.id))

            rig.clockNow += ResetReseal.SECOND_PASS_MS
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals(
                "once per reset: the second pass never re-arms",
                listOf(2, 3, 3, 1),
                listOf(acked, stillOwed, alsoOwed, afterReset).map { seals(it.id) },
            )
        }

    /**
     * #434: every re-seal is held for the link, and a linked peer is sent it point to point in the form custody serves —
     * `relay` true, its signed bytes verbatim, its hop spent so the peer floods nothing — oldest seal first and ahead of
     * the custody digest, once until its back-off; an acked DM's copy goes, and a newer re-seal replaces the row and goes in
     * its place. Unlinked, nothing goes; a blocked peer is sent nothing and loses its copies.
     */
    @Test
    @Suppress("LongMethod") // one sequence of ticks, each step's oracle read off the one before
    fun aHeldResealGoesToItsLinkedPeerVerbatimWithItsHopSpentUntilTheTick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope, realMessages = true)
            rig.pin(rig.bob)
            repeat(2) { i -> assertTrue(rig.manager.sendChat("dm $i", recipientId = rig.bob.nodeId)) }
            advanceUntilIdle()
            val (first, second) = rig.saved.toList()
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(first, second)
            val acked = HashSet<String>()
            coEvery { rig.messages.ackedAmong(any(), rig.me.nodeId, rig.bob.nodeId) } answers {
                firstArg<Collection<String>>().filterTo(HashSet()) { id -> id in acked }
            }
            coEvery { rig.messages.presentAmong(any(), rig.me.nodeId, rig.bob.nodeId) } answers { firstArg<Collection<String>>().toSet() }

            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            val held = rig.manager.heldResealsTo(rig.bob.nodeId)
            assertEquals("each re-seal held, in seal order", listOf(first.id, second.id), held.map { it.messageId })
            // The held bytes are the flood's: the last flooded copy of each id.
            val floods =
                rig.transport.sent
                    .filter { it.second == null }
                    .map { it.first }
            held.forEach { row ->
                val flood = floods.last { WireCodec.decodeEnvelope(it.signed)?.id == row.messageId }
                assertArrayEquals(flood.signed, row.signed)
                assertArrayEquals(flood.sig, row.sig)
            }

            // Unlinked: swept, never sent.
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            assertTrue(rig.transport.sent.none { it.second?.nodeId == rig.bob.nodeId })

            rig.transport.nearby.value = setOf(Peer(rig.bob.nodeId))
            val sentBefore = rig.transport.sent.size
            val digestsBefore = rig.transport.digestsAt.size
            // Forced, so the custody digest goes whatever its back-off says: the order is what this reads.
            rig.manager.reofferToNeighbors(force = true)
            advanceUntilIdle()
            val toBob =
                rig.transport.sent
                    .filter { it.second?.nodeId == rig.bob.nodeId }
                    .map { it.first }
            val copies = toBob.filter { w -> held.any { it.signed.contentEquals(w.signed) } }
            assertEquals(
                "each held copy once, oldest seal first",
                held.map { it.messageId },
                copies.map { WireCodec.decodeEnvelope(it.signed)?.id },
            )
            copies.forEach { wire ->
                assertTrue("the form custody serves: a relay = false CHAT reads as the sealed tick", wire.relay)
                assertEquals("its hop spent: the peer delivers and floods nothing", wire.ttl, wire.hops)
            }
            assertEquals("ahead of any other frame the tick sends the peer", copies, toBob.take(copies.size))
            // And ahead of the tick's custody digest to it (the tick only: the link-up's order isn't driven here).
            val lastCopyAt =
                rig.transport.sent
                    .withIndex()
                    .drop(sentBefore)
                    .last { (_, sent) -> copies.any { it === sent.first } }
                    .index
            val digest =
                rig.transport.digestsAt
                    .drop(digestsBefore)
                    .firstOrNull { it.first == rig.bob.nodeId }
            assertTrue("the tick offered bob its digest", digest != null)
            assertTrue("every copy went before the digest: $digest, last copy at $lastCopyAt", checkNotNull(digest).second > lastCopyAt)
            assertEquals(2L, rig.metrics.seals().heldResealsSent)

            // Inside the back-off: not again.
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals(2L, rig.metrics.seals().heldResealsSent)

            // The first is acked; the second pass re-seals the second, whose newer seal replaces its row and goes at once.
            acked += first.id
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(second)
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            val now = rig.manager.heldResealsTo(rig.bob.nodeId)
            assertEquals("the acked copy went", listOf(second.id), now.map { it.messageId })
            assertTrue("the second pass's seal replaced the row", now.single().sealSeq > held.last().sealSeq)
            assertEquals("and went to bob", rig.clockNow, now.single().lastSentAt)
            assertEquals(3L, rig.metrics.seals().heldResealsSent)

            // Blocked: sent nothing, its copies gone.
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(rig.bob.nodeId))
            rig.clockNow += HeldReseals.MAX_BACKOFF_MS
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals(3L, rig.metrics.seals().heldResealsSent)
            assertTrue(rig.manager.heldResealsTo(rig.bob.nodeId).isEmpty())
        }

    /**
     * A DM's row says whether every copy of it was sealed inside a session its recipient had confirmed. The first
     * contact's DM carries our init, so it is false; one sealed once the peer answered is true. A re-seal under the
     * confirmed session leaves both as they are, never raising the first, and one under a fresh init of ours (a reset
     * still unanswered) clears the second before it floods.
     */
    @Test
    fun aDmRecordsWhetherItWasSealedInsideAConfirmedSessionAndAReSealOnlyClearsIt() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val prekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(rig.bob, prekey.pub)
            assertTrue(rig.manager.sendChat("first contact", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val first = rig.saved.last()
            assertFalse("the first contact carries our init", first.sealedConfirmed)

            rig.answered(rig.bob)
            assertTrue(rig.manager.sendChat("answered", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val second = rig.saved.last()
            assertTrue("sealed inside the session bob confirmed", second.sealedConfirmed)

            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(first, second)
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            coVerify(exactly = 0) { rig.messages.clearSealedConfirmed(any()) }
            assertEquals("a re-seal never writes the row whole", 2, rig.saved.size)

            // Our own fresh init, unanswered: what a reset leaves us holding until the peer answers it.
            val init =
                RatchetEngine().initiate(
                    rig.bob.nodeId,
                    ByteArray(32) {
                        1
                    },
                    rig.bob.bundle.dhPublicKey(),
                    RatchetEngine.PeerPrekey(1, prekey.pub),
                    rig.now,
                )
            RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }).commitSend(init.session, init.epoch)
            val sent = rig.transport.sent.size
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue("re-sealed", rig.transport.sent.size > sent)
            coVerify(exactly = 1) { rig.messages.clearSealedConfirmed(second.id) }
            coVerify(exactly = 0) { rig.messages.clearSealedConfirmed(first.id) }
        }

    /**
     * The session set's re-seal has no window (contract §6, revision 64): a heard loss re-seals every DM to the peer still
     * unacked, one older than 48 h included, and so does its second pass. FSR §7's keeps its 24 h.
     */
    @Test
    fun theSetsResealTakesEveryUnackedDmWithNoWindow() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val manager = rig.setSealing()
            rig.pin(rig.bob)
            assertTrue(manager.sendChat("three days old", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val old = rig.saved.single().copy(sentAt = rig.now - 72 * 60 * 60_000L)
            val since = mutableListOf<Long>()
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } answers {
                since += thirdArg<Long>()
                listOf(old)
            }
            val sent = rig.transport.sent.size
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("no window: every unacked DM", listOf(Long.MIN_VALUE), since)
            assertTrue("the pass sent a frame (the stubbed re-seal's)", rig.transport.sent.size > sent)

            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("its second pass too", listOf(Long.MIN_VALUE, Long.MIN_VALUE), since)
        }

    /** The second pass honours a block that landed after the reset, as the first pass does. */
    @Test
    fun aResetsSecondResealSkipsAPeerBlockedSince() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            assertTrue(rig.manager.sendChat("hello", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val row = rig.saved.single()
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(row)
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            val sealsAfterReset = rig.transport.sent.size

            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(rig.bob.nodeId))
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("nothing sealed to a blocked peer", sealsAfterReset, rig.transport.sent.size)
        }

    /**
     * The session set's re-seal runs in batches (contract §6, revisions 68 and 71): [count] unacked DMs to Bob, oldest
     * first, a second apart, backed by [unacked] and [acked] so a test moves them between the two; and how many distinct
     * seals of each id went out (a re-seal keeps the id, so count by payload).
     */
    private inner class RunRig(
        val rig: Rig,
        count: Int,
    ) {
        val rows =
            (1..count).map { i ->
                MessageEntity(
                    id = "run-$i",
                    senderId = rig.me.nodeId,
                    recipientId = rig.bob.nodeId,
                    conversationId = rig.bob.nodeId,
                    body = "dm $i",
                    sentAt = rig.now - (count - i) * 1_000L,
                )
            }
        val unacked = rows.toMutableList()
        val acked = mutableSetOf<String>()

        init {
            rig.pin(rig.bob)
            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } answers { unacked.toList() }
            coEvery { rig.messages.ackedAmong(any(), rig.me.nodeId, rig.bob.nodeId) } answers
                { firstArg<Collection<String>>().filter { id -> id in acked }.toSet() }
        }

        fun seals(id: String): Int =
            rig.transport.sent
                .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                .filter { it.type == FrameType.CHAT && it.id == id }
                .distinctBy { it.payload.toList() }
                .size

        fun sealsOf(range: IntRange): List<Int> = range.map { seals("run-$it") }

        /** Bob's ✓✓ for DM [i] arrived. */
        fun ack(i: Int) {
            unacked.removeAll { it.id == "run-$i" }
            acked += "run-$i"
        }
    }

    /**
     * Revision 68: a run of more than 50 unacked DMs seals the newest 50 at once, and the rest only at the first pass after
     * a ✓✓ for one of that batch arrives; a pass with no ✓✓ seals nothing more.
     */
    @Test
    fun aSetRunOfMoreThanFiftyDmsGoesInBatchesEachReleasedByATick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val manager = rig.setSealing()
            val run = RunRig(rig, ResealRuns.BATCH + 10)
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the newest 50 go", List(ResealRuns.BATCH) { 1 }, run.sealsOf(11..60))
            assertEquals("the oldest 10 wait", List(10) { 0 }, run.sealsOf(1..10))

            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("no ✓✓, no next batch", List(10) { 0 }, run.sealsOf(1..10))

            run.ack(42)
            rig.clockNow += 1
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("a ✓✓ released the rest", List(10) { 1 }, run.sealsOf(1..10))
            assertEquals("and only the rest", List(ResealRuns.BATCH) { 1 }, run.sealsOf(11..60))

            run.ack(5)
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertFalse("nothing left: the run ended", manager.resealRunGoing(rig.bob.nodeId))
        }

    /** Revision 71: deleting a DM takes it out of the run and releases nothing; only a ✓✓ does. */
    @Test
    fun aDeletedDmLeavesTheRunAndReleasesNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val manager = rig.setSealing()
            val run = RunRig(rig, ResealRuns.BATCH + 10)
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()

            // Two deletes: one in the batch that went, one still waiting. A deleted row is neither unacked nor ticked.
            run.unacked.removeAll { it.id == "run-30" || it.id == "run-3" }
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("a delete releases nothing", List(10) { 0 }, run.sealsOf(1..10))

            run.ack(31)
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the ✓✓ released the rest, the deleted one left out", listOf(1, 1, 0, 1, 1, 1, 1, 1, 1, 1), run.sealsOf(1..10))
        }

    /**
     * Revision 75: each batch has its own second pass, due 11 min after its own batch went, and a later batch never replaces
     * a pending one. The second batch's DMs went at a ✓✓ five minutes into the run, inside a relay's seen window if one had
     * back-filled them in the ten minutes before; their pass still comes, after the first batch's, and re-seals them.
     */
    @Test
    fun aSecondBatchsDmsGetTheirOwnSecondPassAfterTheFirstBatchsOne() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val manager = rig.setSealing()
            val run = RunRig(rig, ResealRuns.BATCH + 10)
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            val firstWent = rig.clockNow

            rig.clockNow = firstWent + 5 * 60_000L
            run.ack(60)
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the second batch went", List(10) { 1 }, run.sealsOf(1..10))
            assertEquals("two passes owed, neither replaced", 2, manager.secondPassesPending(rig.bob.nodeId).size)

            rig.clockNow = firstWent + ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the first batch's pass: its still-unacked ids", List(ResealRuns.BATCH - 1) { 2 } + 1, run.sealsOf(11..60))
            assertEquals("the second batch's is not due yet", List(10) { 1 }, run.sealsOf(1..10))

            rig.clockNow = firstWent + 5 * 60_000L + ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the second batch's own pass", List(10) { 2 }, run.sealsOf(1..10))
            assertTrue(manager.secondPassesPending(rig.bob.nodeId).isEmpty())
        }

    /**
     * A manager whose ratchet reads every peer as a set peer at the seal (so a re-send travels) while v1 still seals to a
     * pinned one, and reads [readiness] for whether a peer's re-sends can go (revision 92).
     */
    private fun Rig.setSealing(
        readiness: (peer: String) -> RatchetSessions.ResendReadiness = { RatchetSessions.ResendReadiness.GOES },
    ): MeshManager {
        val ratchet =
            spyk(
                RatchetSessions(
                    store = RatchetRepository(db.ratchetDao(), clock = { now }),
                    transact = db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                ),
            )
        coEvery { ratchet.sealsInSet(any()) } returns true
        coEvery { ratchet.resendReadiness(any(), any()) } answers { readiness(firstArg()) }
        return build(ratchet = ratchet)
    }

    /** [ids] as the quota ledger tags them, for [rig]'s own node. */
    private fun tags(
        rig: Rig,
        ids: List<String>,
    ): Set<String> = ids.mapTo(HashSet()) { ResendQuota.tag(rig.me.nodeId, it) }

    /**
     * Revisions 86 and 90: a run's first batch quota holds whole goes at a later pass once the copies holding the room age
     * out, with no ✓✓, since nothing of it reached the peer.
     */
    @Test
    fun aRunsFirstBatchHeldAtTheQuotaGoesOnceCopiesAgeOutWithNoTick() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 10)
            var live = tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            coEvery { rig.messages.liveResentCopies(any()) } answers { live }
            val manager = rig.setSealing()
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("held whole", List(10) { 0 }, run.sealsOf(1..10))
            assertTrue(manager.resealRunGoing(rig.bob.nodeId))

            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("still no room", List(10) { 0 }, run.sealsOf(1..10))

            live = emptySet()
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the copies aged out: it goes, with no ✓✓", List(10) { 1 }, run.sealsOf(1..10))
        }

    /** D8: the last batch's ✓✓'d DMs were deleted; the sealed ✓✓ noted for one still releases the next batch. */
    @Test
    fun aTickForADeletedDmOfTheLastBatchReleasesTheNext() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val manager = rig.setSealing()
            val run = RunRig(rig, ResealRuns.BATCH + 10)
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            // The last batch's DMs are deleted: neither unacked nor ticked in the database.
            run.unacked.removeAll { row -> row.id in (11..60).map { "run-$it" } }
            manager.noteSealedTick(rig.bob.nodeId, "run-42")
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the next batch went", List(10) { 1 }, run.sealsOf(1..10))
        }

    /** Revision 68: a ✓✓ for a DM of an earlier batch, not the last, releases nothing. */
    @Test
    fun aTickOnAnEarlierBatchReleasesNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val manager = rig.setSealing()
            val run = RunRig(rig, 2 * ResealRuns.BATCH + 10)
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            run.ack(100)
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("batch 2 went", List(ResealRuns.BATCH) { 1 }, run.sealsOf(11..60))

            run.ack(110)
            rig.clockNow += 1
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("a ✓✓ on batch 1 releases nothing", List(10) { 0 }, run.sealsOf(1..10))
        }

    /**
     * Revision 69's `servable` filter is the set's: a set second pass skips an id whose latest copy is past custody's DM TTL
     * plus the skew, and a classical reset's second pass still seals it, as FSR §7 always has.
     */
    @Test
    fun onlyASetSecondPassSkipsAnIdPastTheTtlPlusTheSkew() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            val old = rig.clockNow - ForwardRepository.DEFAULT_TTL_MS - Protocol.MAX_FUTURE_SKEW_MS - 60 * 60_000L
            run.unacked[0] = run.rows[0].copy(sentAt = old, frameSentAt = old)

            val setManager = rig.setSealing()
            setManager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            setManager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the set pass skipped it", 1, run.seals("run-1"))

            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            rig.manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the classical pass sealed it twice", 3, run.seals("run-1"))
        }

    /** Revisions 68 and 87: a set re-seal travels on our clock, raises its row's latest-copy stamp and counts toward the hold. */
    @Test
    fun aSetReSealRaisesItsRowsStampAndCountsTowardTheHold() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            RunRig(rig, 1)
            val manager = rig.setSealing()
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            coVerify { rig.messages.raiseFrameSentAt("run-1", rig.me.nodeId, rig.clockNow) }
            coVerify { rig.messages.recordResentCopy(ResendQuota.tag(rig.me.nodeId, "run-1"), rig.clockNow) }
        }

    /** Revision 87: a classical peer's re-seal keeps its written time and counts toward nothing. */
    @Test
    fun aClassicalReSealCountsTowardNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            RunRig(rig, 1)
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            coVerify(exactly = 0) { rig.messages.recordResentCopy(any(), any()) }
        }

    /**
     * Revision 147, §8: a DM that waited from before a declaration and is flushed now goes out on the stamp its seal
     * returns, never its written time or the clock: the frame, the row's latest-copy stamp and the compact copy all take
     * the seal's draw, here one that leads the clock as a burst's does.
     */
    @Test
    fun aWaitedDmFlushedNowGoesOnItsSealsStamp() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinLoraDirect(rig.bob)
            rig.answered(rig.bob)
            val written = rig.clockNow - 30_000L
            val waited =
                MessageEntity(
                    id = "waited",
                    senderId = rig.me.nodeId,
                    recipientId = rig.bob.nodeId,
                    conversationId = rig.bob.nodeId,
                    body = "it waited for keys",
                    sentAt = written,
                    pendingKey = true,
                )
            coEvery { rig.messages.pendingForRecipient(rig.bob.nodeId) } returns listOf(waited)
            val draw = rig.clockNow + 7L
            val ratchet = rig.drawingRatchet(draw)
            val manager = rig.build(ratchet = ratchet)
            rig.bindLora(manager)
            manager.flushPendingFor(rig.bob.nodeId)
            advanceUntilIdle()
            val frame = rig.sentChatFrames().single()
            assertEquals("the seal's stamp, not the written time or the clock", draw, frame.sentAt)
            coVerify { rig.messages.raiseFrameSentAt("waited", rig.me.nodeId, draw) }
            assertEquals("the compact copy shares it", draw, rig.loraOffers.single { it.frameId == "waited" }.sentAt)
        }

    /**
     * A ratchet whose DM seals go out on [draw], as a set seal's stamp source returns it, leading the clock: each seal runs
     * on a real facade over this rig's store, and the spy hands back its result on the draw.
     */
    private fun Rig.drawingRatchet(draw: Long): RatchetSessions {
        val real =
            RatchetSessions(
                store = RatchetRepository(db.ratchetDao(), clock = { now }),
                transact = db.sessionTransactor(),
                dhIdentityPriv = { ByteArray(32) { 1 } },
                spkPrivFor = { null },
            )
        val ratchet = spyk(real)
        coEvery { ratchet.sealsInSet(any()) } returns true
        coEvery {
            ratchet.sealDmTagged(
                any(),
                any(),
                any(),
                any(),
                any<RatchetSessions.SealAad>(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } coAnswers {
            real
                .sealDmTagged(
                    arg<String>(0),
                    arg<ByteArray>(1),
                    arg<RatchetEngine.PeerPrekey?>(2),
                    arg<ByteArray>(3),
                    arg<RatchetSessions.SealAad>(4),
                    arg<Long>(5),
                    arg<Int>(6),
                    arg<Boolean>(7),
                    arg<(() -> ByteArray)?>(8),
                    arg<Boolean>(9),
                    arg<(suspend () -> Boolean)?>(10),
                    arg<Boolean>(11),
                )?.let { sealed -> RatchetSessions.TaggedSeal(sealed.envelope, sealed.rootTag, sealed.confirmed, draw) }
        }
        return ratchet
    }

    /**
     * Revisions 86, 87 and 147: a first send toward a set peer that waited a few seconds for keys carries `ot` (its draw is
     * not its written time) but is no late first send, so it doesn't count toward the quota.
     */
    @Test
    fun aFirstSendThatWaitedSecondsDoesNotCount() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val waited =
                MessageEntity(
                    id = "waited",
                    senderId = rig.me.nodeId,
                    recipientId = rig.bob.nodeId,
                    conversationId = rig.bob.nodeId,
                    body = "it waited a moment",
                    sentAt = rig.clockNow - 3_000L,
                    pendingKey = true,
                )
            coEvery { rig.messages.pendingForRecipient(rig.bob.nodeId) } returns listOf(waited)
            val manager = rig.setSealing()
            manager.flushPendingFor(rig.bob.nodeId)
            advanceUntilIdle()
            coVerify { rig.messages.clearPending("waited") }
            coVerify(exactly = 0) { rig.messages.recordResentCopy(any(), any()) }
        }

    /** Revision 87: a late first send toward a set peer counts toward the hold, and is never held by it. */
    @Test
    fun aLateFirstSendCountsAndIsNeverHeld() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            coEvery { rig.messages.liveResentCopies(any()) } returns tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            val waited =
                MessageEntity(
                    id = "waited",
                    senderId = rig.me.nodeId,
                    recipientId = rig.bob.nodeId,
                    conversationId = rig.bob.nodeId,
                    body = "it waited for keys",
                    sentAt = rig.now - 60 * 60_000L,
                    pendingKey = true,
                )
            coEvery { rig.messages.pendingForRecipient(rig.bob.nodeId) } returns listOf(waited)
            val manager = rig.setSealing()
            manager.flushPendingFor(rig.bob.nodeId)
            advanceUntilIdle()
            coVerify { rig.messages.clearPending("waited") }
            coVerify { rig.messages.recordResentCopy(ResendQuota.tag(rig.me.nodeId, "waited"), rig.clockNow) }
        }

    /**
     * The start pass (spec C-4.4-19, revision 68): a set peer's own unacked DM older than the scope's TTL is re-sealed once,
     * under the quota hold; the same row toward a classical peer seals nothing and its mark clears.
     */
    @Test
    fun theStartPassReSealsASetPeersOldDmAndClearsAClassicalPeers() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            val old = run.rows[0].copy(sentAt = rig.clockNow - ScopeRegistry.DEFAULT_TTL_MS - 60_000L)
            coEvery { rig.messages.find("run-1") } returns old
            val unmarked = mutableListOf<String>()
            var ended = 0
            val marks =
                object : MeshManager.StartMarks {
                    override suspend fun unmark(ids: Collection<String>) {
                        unmarked += ids
                    }

                    override suspend fun endPass() {
                        ended++
                    }
                }

            val setManager = rig.setSealing()
            setManager.resealStartIds(setOf("run-1"), marks)
            advanceUntilIdle()
            assertEquals("one seal", 1, run.seals("run-1"))
            assertTrue(unmarked.isEmpty())
            assertEquals(1, ended)

            rig.manager.resealStartIds(setOf("run-1"), marks)
            advanceUntilIdle()
            assertEquals("nothing more sealed", 1, run.seals("run-1"))
            assertEquals("its mark cleared", listOf("run-1"), unmarked)
        }

    /** The quota hold's waits ([MessageRepository.resendWaits] and the rest) backed by a list, as the table keeps them. */
    private fun Rig.backWaits(): MutableList<ResendWaitEntity> {
        val rows = java.util.Collections.synchronizedList(mutableListOf<ResendWaitEntity>())
        var seq = 0L
        coEvery { messages.resendWaits() } answers { rows.toList() }
        coEvery { messages.addResendWait(any(), any(), any(), any()) } answers {
            val next = ++seq
            rows += ResendWaitEntity(next, firstArg(), secondArg(), thirdArg<List<String>>().joinToString(","), arg(3))
            next
        }
        coEvery { messages.updateResendWait(any(), any()) } answers {
            val at = firstArg<Long>()
            val ids = secondArg<List<String>>().joinToString(",")
            rows.replaceAll { row -> if (row.seq == at) row.copy(ids = ids) else row }
        }
        coEvery { messages.removeResendWait(any()) } answers {
            val gone = firstArg<Long>()
            rows.removeAll { row -> row.seq == gone }
        }
        coEvery { messages.forgetResendWaitsOf(any()) } answers {
            val peer = firstArg<String>()
            rows.removeAll { row -> row.peerId == peer }
        }
        return rows
    }

    /** The set's pending second passes ([MessageRepository.resendPasses] and the rest) backed by a list, as the table keeps them. */
    private fun Rig.backPasses(): MutableList<ResendPassEntity> {
        val rows = java.util.Collections.synchronizedList(mutableListOf<ResendPassEntity>())
        var seq = 0L
        coEvery { messages.resendPasses() } answers { rows.toList() }
        coEvery { messages.addResendPass(any(), any(), any(), any()) } answers {
            val next = ++seq
            rows +=
                ResendPassEntity(
                    next,
                    firstArg(),
                    secondArg(),
                    thirdArg<Collection<String>>().joinToString(","),
                    arg<Collection<String>>(3).joinToString(","),
                )
            next
        }
        coEvery { messages.updateResendPass(any(), any(), any()) } answers {
            val at = firstArg<Long>()
            val ids = secondArg<Collection<String>>()
            val unsealed = thirdArg<Collection<String>>().joinToString(",")
            if (ids.isEmpty()) {
                rows.removeAll { row -> row.seq == at }
            } else {
                rows.replaceAll { row -> if (row.seq == at) row.copy(ids = ids.joinToString(","), unsealed = unsealed) else row }
            }
        }
        coEvery { messages.removeResendPass(any()) } answers {
            val gone = firstArg<Long>()
            rows.removeAll { row -> row.seq == gone }
        }
        coEvery { messages.forgetResendPassesOf(any()) } answers {
            val peer = firstArg<String>()
            rows.removeAll { row -> row.peerId == peer }
        }
        return rows
    }

    /** Revision 95: a set second pass is stored; after a restart before it falls due it still goes, at the first pass after. */
    @Test
    fun aSecondPassStoredBeforeARestartStillGoes() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            rig.backWaits()
            val passes = rig.backPasses()
            rig.setSealing().resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, run.seals("run-1"))
            assertEquals(listOf("run-1"), passes.map { it.ids })

            val restarted = rig.setSealing()
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            restarted.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("its second pass, after the restart", 2, run.seals("run-1"))
            assertTrue(passes.isEmpty())
        }

    /**
     * Revision 94 after a restart: a stored pass for an id the start pass seals again lets go of it, so the id gets the start
     * seal and one second pass, never a third copy.
     */
    @Test
    fun aStartSealAfterARestartTakesItsIdsOutOfARestoredPass() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            rig.backWaits()
            val passes = rig.backPasses()
            coEvery { rig.messages.find("run-1") } returns run.rows[0]
            rig.setSealing().resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, passes.size)
            val before = run.seals("run-1")

            val restarted = rig.setSealing()
            rig.clockNow += 60_000L
            restarted.resealStartIds(setOf("run-1"), RecordingMarks())
            advanceUntilIdle()
            repeat(3) {
                rig.clockNow += ResetReseal.SECOND_PASS_MS
                restarted.reofferToNeighbors()
                advanceUntilIdle()
            }
            assertEquals("the start seal and one second pass", 2, run.seals("run-1") - before)
        }

    /** Revision 95: a delete handled before the first tick of a new process still reaches the stored passes. */
    @Test
    fun aDeleteBeforeTheFirstTickStripsTheStoredPasses() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            RunRig(rig, 2)
            rig.backWaits()
            val passes = rig.backPasses()
            rig.setSealing().resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(
                setOf("run-1", "run-2"),
                passes
                    .single()
                    .ids
                    .split(",")
                    .toSet(),
            )

            val restarted = rig.setSealing()
            restarted.onDmsDeleted(rig.bob.nodeId, listOf("run-1"))
            assertEquals(listOf("run-2"), passes.map { it.ids })
            rig.setSealing().onDmsDeleted(rig.bob.nodeId, null)
            assertTrue("a whole-thread delete", passes.isEmpty())
        }

    /**
     * Revision 95 with FSR §7: a classical reset whose standing read failed took the set's route; when the run's first
     * batch then reads the peer out of the set, the classical re-seal still goes.
     */
    @Test
    fun aClassicalResetWhoseStandingReadRecoversStillReSeals() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            rig.backWaits()
            rig.backPasses()
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            var reads = 0
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } answers {
                if (reads++ == 0) error("unreadable") else false
            }
            val manager = rig.build(ratchet = ratchet)
            manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the classical re-seal went", 1, run.seals("run-1"))
            assertFalse("no set run", manager.resealRunGoing(rig.bob.nodeId))
            assertEquals("its classical second pass", 1, manager.secondPassesPending(rig.bob.nodeId).size)
        }

    /** [Rig.build]'s manager over a ratchet whose `sealsInSet` read fails, reading [readiness] for Bob's re-sends. */
    private fun Rig.unreadableStanding(readiness: () -> RatchetSessions.ResendReadiness): MeshManager {
        val ratchet =
            spyk(
                RatchetSessions(
                    store = RatchetRepository(db.ratchetDao(), clock = { now }),
                    transact = db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                ),
            )
        coEvery { ratchet.sealsInSet(bob.nodeId) } answers { error("unreadable") }
        coEvery { ratchet.resendReadiness(bob.nodeId, any()) } answers { readiness() }
        return build(ratchet = ratchet)
    }

    /**
     * Revision 95 with FSR §7: a classical reset on the set's route only because the standing couldn't be read keeps that as
     * its run's state; when a later pass reads the peer out of the set, FSR §7's re-seal goes, once.
     */
    @Test
    fun aFellBackRunReadOutOfTheSetOnALaterPassReSealsClassicallyOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            rig.backWaits()
            rig.backPasses()
            var ready = RatchetSessions.ResendReadiness.WAITS
            val manager = rig.unreadableStanding { ready }
            manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the set's first batch", 1, run.seals("run-1"))

            ready = RatchetSessions.ResendReadiness.GONE
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("FSR section 7's re-seal", 2, run.seals("run-1"))
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("once", 2, run.seals("run-1"))
        }

    /** A blocked peer receives nothing held ([MeshManager.endGonePeer]). */
    @Test
    fun aBlockedPeerReceivesNothingHeldSeven() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            rig.backWaits()
            rig.backPasses()
            var ready = RatchetSessions.ResendReadiness.WAITS
            val manager = rig.unreadableStanding { ready }
            manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, run.seals("run-1"))

            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(rig.bob.nodeId))
            ready = RatchetSessions.ResendReadiness.GONE
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("nothing more", 1, run.seals("run-1"))
        }

    /** A set run that didn't fall back, later read out of the set, ends with no classical re-seal. */
    @Test
    fun aSetRunReadOutOfTheSetLaterReSealsNothingClassically() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            rig.backWaits()
            rig.backPasses()
            var ready = RatchetSessions.ResendReadiness.GOES
            val manager = rig.setSealing { ready }
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, run.seals("run-1"))

            ready = RatchetSessions.ResendReadiness.GONE
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("nothing more", 1, run.seals("run-1"))
            assertTrue(manager.secondPassesPending(rig.bob.nodeId).isEmpty())
        }

    /** Revision 95: a stored second pass toward a peer gone from the set ends unsent. */
    @Test
    fun aSecondPassTowardAGonePeerEnds() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            rig.backWaits()
            val passes = rig.backPasses()
            var ready = RatchetSessions.ResendReadiness.GOES
            val manager = rig.setSealing { ready }
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, passes.size)

            // Read out of the set before the pass is due: the run's next batch, released by a ✓✓, ends it, its pass with it.
            ready = RatchetSessions.ResendReadiness.GONE
            run.ack(1)
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertTrue("the stored pass went with the peer", passes.isEmpty())

            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("never sealed again", 1, run.seals("run-1"))
        }

    /** Revision 95: a user's delete strips its ids from a stored second pass, which then seals nothing. */
    @Test
    fun aDeleteStripsItsIdsFromAStoredSecondPass() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 2)
            rig.backWaits()
            val passes = rig.backPasses()
            val manager = rig.setSealing()
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(
                setOf("run-1", "run-2"),
                passes
                    .single()
                    .ids
                    .split(",")
                    .toSet(),
            )

            manager.onDmsDeleted(rig.bob.nodeId, listOf("run-1"))
            assertEquals(listOf("run-2"), passes.map { it.ids })
            manager.onDmsDeleted(rig.bob.nodeId, listOf("run-2"))
            assertTrue(passes.isEmpty())
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("nothing more sealed", listOf(1, 1), run.sealsOf(1..2))
        }

    /** Revision 95: a peer whose standing can't be read takes the set's route on a classical reset, never the whole-day one. */
    @Test
    fun aClassicalResetWithAnUnreadableStandingTakesTheSetRoute() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            RunRig(rig, 1)
            rig.backWaits()
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } throws IllegalStateException("unreadable")
            // The same unreadable standing reads WAITS (revision 95), so the run keeps going.
            coEvery { ratchet.resendReadiness(rig.bob.nodeId, any()) } returns RatchetSessions.ResendReadiness.WAITS
            val manager = rig.build(ratchet = ratchet)
            manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue("a set run", manager.resealRunGoing(rig.bob.nodeId))
        }

    /** Revision 92: with no run going, a peer gone from the set takes its retry and start waits with it, sealing nothing. */
    @Test
    fun aGonePeersWaitsGoWithNoRunGoing() = runTest(UnconfinedTestDispatcher()) { waitsGoWithNoRun(blocked = false) }

    /** A blocked peer receives nothing held ([ResendQuota]). */
    @Test
    fun aBlockedPeerReceivesNothingHeldEight() = runTest(UnconfinedTestDispatcher()) { waitsGoWithNoRun(blocked = true) }

    private suspend fun kotlinx.coroutines.test.TestScope.waitsGoWithNoRun(blocked: Boolean) {
        val rig = Rig(backgroundScope)
        val run = RunRig(rig, 2)
        val waits = rig.backWaits()
        waits += ResendWaitEntity(1, rig.bob.nodeId, ResendQuota.WaitKind.RETRY.code, "run-1", rig.now)
        waits += ResendWaitEntity(2, rig.bob.nodeId, ResendQuota.WaitKind.START.code, "run-2", rig.now)
        coEvery { rig.messages.find(any()) } answers { run.rows.firstOrNull { row -> row.id == firstArg<String>() } }
        coEvery { rig.messages.liveResentCopies(any()) } returns emptySet()
        if (blocked) coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(rig.bob.nodeId))
        val manager =
            rig.setSealing {
                if (blocked) RatchetSessions.ResendReadiness.GOES else RatchetSessions.ResendReadiness.GONE
            }
        manager.reofferToNeighbors()
        advanceUntilIdle()
        assertTrue(waits.isEmpty())
        assertEquals(listOf(0, 0), run.sealsOf(1..2))
    }

    /**
     * The pass store takes the transaction before its own lock (crypto review, the lock order): a delete handled inside a
     * caller's write transaction, and a classical reset whose pass reads the stored passes back under that lock, both
     * finish. The reset reaches the pass store with nothing ahead of it that would open the transaction first.
     */
    @Test
    fun aDeleteInsideAWriteTransactionAndAPassReadingTheStoreBackBothFinish() =
        runBlocking {
            val rig = Rig(this, realMessages = true)
            val run = RunRig(rig, 1)
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            // A classical peer, read with no database access, so the reset goes straight to the pass store.
            coEvery { ratchet.sealsInSet(rig.bob.nodeId) } returns false
            val manager = rig.build(ratchet = ratchet)
            val inLock = CompletableDeferred<Unit>()
            coEvery { rig.messages.resendPasses() } coAnswers {
                inLock.complete(Unit)
                callOriginal()
            }
            val inTx = CompletableDeferred<Unit>()
            withTimeout(DEADLOCK_MS) {
                val delete =
                    launch(Dispatchers.IO) {
                        rig.db.withWriteTransaction {
                            inTx.complete(Unit)
                            // Gives the reset every chance to hold the pass store's lock first, as the reversed order allowed.
                            withTimeoutOrNull(GRACE_MS) { inLock.await() }
                            manager.onDmsDeleted(rig.bob.nodeId, listOf("other"))
                        }
                    }
                val reset =
                    launch(Dispatchers.IO) {
                        inTx.await()
                        manager.resealRecentDmsTo(rig.bob.nodeId)
                    }
                joinAll(delete, reset)
            }
            assertEquals(1, run.seals("run-1"))
            coroutineContext.cancelChildren()
        }

    /**
     * A delete whose drain never ran (the process died first): at the next process's first read of the waits and the stored
     * passes, before any tick, neither names the deleted id.
     */
    @Test
    fun aRestartReadsBackOnlyIdsStillPresentAndUnacked() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 2)
            val waits = rig.backWaits()
            val passes = rig.backPasses()
            waits += ResendWaitEntity(1, rig.bob.nodeId, ResendQuota.WaitKind.RETRY.code, "run-1,run-2", rig.now)
            passes += ResendPassEntity(1, rig.bob.nodeId, rig.now + ResetReseal.SECOND_PASS_MS, "run-1,run-2", "")
            run.unacked.removeAll { it.id == "run-1" }
            val manager = rig.setSealing()
            // Any first use reads both back; this one touches no peer of theirs.
            manager.onDmsDeleted("nobody", listOf("none"))
            assertEquals(listOf("run-2"), waits.map { it.ids })
            assertEquals(listOf("run-2"), passes.map { it.ids })
        }

    /** Start marks that record what the pass does with them. */
    private class RecordingMarks : MeshManager.StartMarks {
        val unmarked = mutableListOf<String>()
        var ended = 0

        override suspend fun unmark(ids: Collection<String>) {
            unmarked += ids
        }

        override suspend fun endPass() {
            ended++
        }
    }

    /**
     * Revision 91: second-pass ids quota couldn't fit stay waiting after their run has ended, and go once they fit, with no
     * ✓✓ and no run.
     */
    @Test
    fun idsASecondPassCouldNotFitStillGoAfterTheirRunEnds() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 2)
            val waits = rig.backWaits()
            var live = emptySet<String>()
            coEvery { rig.messages.liveResentCopies(any()) } answers { live }
            val manager = rig.setSealing()
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(listOf(1, 1), run.sealsOf(1..2))

            live = tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the second pass couldn't fit them", listOf(1, 1), run.sealsOf(1..2))
            assertEquals(listOf(ResendQuota.WaitKind.RETRY.code), waits.map { it.kind })

            run.ack(1)
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertFalse("the run ended", manager.resealRunGoing(rig.bob.nodeId))
            assertEquals("run-2 still waits", listOf("run-2"), waits.single().ids.split(","))

            // A new run doesn't take it either (revision 92): its own batch waits behind it.
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(
                listOf(ResendQuota.WaitKind.RETRY.code, ResendQuota.WaitKind.BATCH.code),
                waits.map { it.kind },
            )

            live = emptySet()
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("it went", 2, run.seals("run-2"))
            assertTrue(waits.isEmpty())
        }

    /**
     * Revision 91: every pass visits every wait. A start chunk toward a peer with no run owed still goes once it fits, and a
     * held batch whose run ended since leaves the head of the queue rather than hold it up.
     */
    @Test
    fun aWaitWithNoRunDueStillGoesAndAnEndedRunsBatchLeavesTheQueue() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 10)
            val waits = rig.backWaits()
            var live = tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            coEvery { rig.messages.liveResentCopies(any()) } answers { live }
            val marked =
                MessageEntity(
                    id = "marked",
                    senderId = rig.me.nodeId,
                    recipientId = rig.bob.nodeId,
                    conversationId = rig.bob.nodeId,
                    body = "marked",
                    sentAt = rig.now - 1_000L,
                )
            coEvery { rig.messages.find("marked") } returns marked
            val manager = rig.setSealing()
            manager.resealSetDmsTo(rig.bob.nodeId)
            manager.resealStartIds(setOf("marked"), RecordingMarks())
            advanceUntilIdle()
            assertEquals(
                listOf(ResendQuota.WaitKind.BATCH.code, ResendQuota.WaitKind.START.code),
                waits.map { it.kind },
            )

            (1..10).forEach { run.ack(it) }
            live = emptySet()
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertFalse("the run ended with nothing left", manager.resealRunGoing(rig.bob.nodeId))
            assertEquals("the start chunk went", 1, run.seals("marked"))
            assertTrue(waits.isEmpty())
        }

    /** Revision 91: a batch held before a restart keeps its place and goes from the store once it fits. */
    @Test
    fun aBatchHeldBeforeARestartGoesFromTheStoreOnceItFits() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 10)
            val waits = rig.backWaits()
            var live = tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            coEvery { rig.messages.liveResentCopies(any()) } answers { live }
            rig.setSealing().resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, waits.size)

            val restarted = rig.setSealing()
            live = emptySet()
            rig.clockNow += 60_000L
            restarted.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("the held batch went", List(10) { 1 }, run.sealsOf(1..10))
            assertTrue(waits.isEmpty())

            // Revision 93: its second pass, 11 min after that seal.
            rig.clockNow += ResetReseal.SECOND_PASS_MS
            restarted.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("its second pass", List(10) { 2 }, run.sealsOf(1..10))
        }

    /** Revision 92: a wait whose peer's seal would wait keeps its place and is passed over, and goes once it can. */
    @Test
    fun aWaitWhosePeersSealWouldWaitIsPassedOverAndGoesOnceItCan() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 10)
            val waits = rig.backWaits()
            var live = tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            coEvery { rig.messages.liveResentCopies(any()) } answers { live }
            var ready = RatchetSessions.ResendReadiness.WAITS
            val manager = rig.setSealing { ready }
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, waits.size)

            live = emptySet()
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("passed over, in place", List(10) { 0 }, run.sealsOf(1..10))
            assertEquals(1, waits.size)

            ready = RatchetSessions.ResendReadiness.GOES
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("it went", List(10) { 1 }, run.sealsOf(1..10))
            assertTrue(waits.isEmpty())
        }

    /** Revision 93: an id first sealed off a retry gets its own second pass, 11 min after that seal. */
    @Test
    fun anIdFirstSealedOffARetryGetsItsOwnSecondPass() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            val waits = rig.backWaits()
            waits += ResendWaitEntity(1, rig.bob.nodeId, ResendQuota.WaitKind.RETRY.code, "run-1", rig.now)
            coEvery { rig.messages.liveResentCopies(any()) } returns emptySet()
            val manager = rig.setSealing()
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("sealed off the retry", 1, run.seals("run-1"))
            assertTrue(waits.isEmpty())

            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("and its second pass", 2, run.seals("run-1"))
        }

    /** Revision 94: a start-pass chunk that seals on its first try gets its second pass 11 min later. */
    @Test
    fun aStartChunkSealedOnItsFirstTryGetsItsSecondPass() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            rig.backWaits()
            coEvery { rig.messages.find("run-1") } returns run.rows[0]
            coEvery { rig.messages.liveResentCopies(any()) } returns emptySet()
            val manager = rig.setSealing()
            manager.resealStartIds(setOf("run-1"), RecordingMarks())
            advanceUntilIdle()
            assertEquals(1, run.seals("run-1"))
            assertEquals(listOf(setOf("run-1")), manager.secondPassesPending(rig.bob.nodeId))

            rig.clockNow += ResetReseal.SECOND_PASS_MS
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("its second pass", 2, run.seals("run-1"))
        }

    /**
     * Revision 93: an id whose first seal failed goes off a retry, and gets exactly one second pass, the retry's: the
     * failed batch's pending pass leaves it alone.
     */
    @Test
    fun anIdWhoseFirstSealFailedGoesTwiceInAll() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            val waits = rig.backWaits()
            coEvery { rig.messages.liveResentCopies(any()) } returns emptySet()
            val manager = rig.setSealing()
            coEvery { rig.peers.find(rig.bob.nodeId) } returns null
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("no key: nothing sealed", 0, run.seals("run-1"))
            assertEquals(listOf(ResendQuota.WaitKind.RETRY.code), waits.map { it.kind })

            rig.pin(rig.bob)
            val start = rig.clockNow
            rig.clockNow = start + 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("off the retry", 1, run.seals("run-1"))
            for (at in listOf(
                start + ResetReseal.SECOND_PASS_MS,
                start + 60_000L + ResetReseal.SECOND_PASS_MS,
                start + 3 * ResetReseal.SECOND_PASS_MS,
            )) {
                rig.clockNow = at
                manager.reofferToNeighbors()
                advanceUntilIdle()
            }
            assertEquals("the retry and its one second pass", 2, run.seals("run-1"))
        }

    /** Revision 90: a batch held before a restart whose seal fails when it goes waits on as a retry, its ids unsent. */
    @Test
    fun aStoredBatchsUnsealedIdsWaitAsARetry() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            RunRig(rig, 3)
            val waits = rig.backWaits()
            var live = tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            coEvery { rig.messages.liveResentCopies(any()) } answers { live }
            rig.setSealing().resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(listOf(ResendQuota.WaitKind.BATCH.code), waits.map { it.kind })

            // After a restart, with no key toward Bob: nothing can seal.
            coEvery { rig.peers.find(rig.bob.nodeId) } returns null
            val restarted = rig.setSealing()
            live = emptySet()
            rig.clockNow += 60_000L
            restarted.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals(listOf(ResendQuota.WaitKind.RETRY.code), waits.map { it.kind })
            assertEquals(
                setOf("run-1", "run-2", "run-3"),
                waits
                    .single()
                    .ids
                    .split(",")
                    .toSet(),
            )
        }

    /**
     * Revision 92: a passed-over peer's waits keep only ids still present and unacked. With every DM they named deleted,
     * the waits go at the next pass, and another peer's wait goes in that same pass.
     */
    @Test
    fun aPassedOverPeersWaitsGoOnceEveryDmTheyNamedIsDeleted() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 3)
            val carol = party()
            rig.pin(carol)
            val toCarol =
                MessageEntity(
                    id = "to-carol",
                    senderId = rig.me.nodeId,
                    recipientId = carol.nodeId,
                    conversationId = carol.nodeId,
                    body = "to carol",
                    sentAt = rig.now - 1_000L,
                )
            coEvery { rig.messages.unackedDmsTo(carol.nodeId, rig.me.nodeId, any()) } returns listOf(toCarol)
            val waits = rig.backWaits()
            waits += ResendWaitEntity(1, rig.bob.nodeId, ResendQuota.WaitKind.BATCH.code, "run-1,run-2", rig.now)
            waits += ResendWaitEntity(2, rig.bob.nodeId, ResendQuota.WaitKind.RETRY.code, "run-3", rig.now)
            waits += ResendWaitEntity(3, carol.nodeId, ResendQuota.WaitKind.RETRY.code, "to-carol", rig.now)
            coEvery { rig.messages.liveResentCopies(any()) } returns emptySet()
            val manager =
                rig.setSealing { peer ->
                    if (peer == rig.bob.nodeId) RatchetSessions.ResendReadiness.WAITS else RatchetSessions.ResendReadiness.GOES
                }
            run.unacked.clear()
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertTrue("no wait left toward bob", waits.none { it.peerId == rig.bob.nodeId })
            assertEquals("carol's went in the same pass", 1, run.seals("to-carol"))
            assertTrue(waits.isEmpty())
        }

    /** A classical reset toward a peer whose seal goes through the set re-seals as the set's run does, under the hold. */
    @Test
    fun aClassicalResetTowardAPeerSealingInTheSetStaysUnderTheHold() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 20)
            rig.backWaits()
            coEvery { rig.messages.liveResentCopies(any()) } returns tags(rig, (1..90).map { "elsewhere-$it" })
            val manager = rig.setSealing()
            manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("90 live and 20 more would pass 100: held", List(20) { 0 }, run.sealsOf(1..20))
            assertTrue(manager.resealRunGoing(rig.bob.nodeId))
        }

    /** Revision 92: a run toward a peer that reads GONE seals nothing at its next batch and ends, its waits with it. */
    @Test
    fun aRunTowardAGonePeerSealsNothingAndEnds() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 10)
            val waits = rig.backWaits()
            // A wait toward bob held before the run: the run's end must take it too.
            waits += ResendWaitEntity(1, rig.bob.nodeId, ResendQuota.WaitKind.RETRY.code, "run-1", rig.now)
            val manager = rig.setSealing { RatchetSessions.ResendReadiness.GONE }
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(List(10) { 0 }, run.sealsOf(1..10))
            assertFalse(manager.resealRunGoing(rig.bob.nodeId))
            assertTrue(waits.isEmpty())
        }

    /** A blocked peer receives nothing held ([MeshManager.sealOwedBatch]). */
    @Test
    fun aBlockedPeerReceivesNothingHeldNine() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 10)
            val waits = rig.backWaits()
            var live = tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            coEvery { rig.messages.liveResentCopies(any()) } answers { live }
            val manager = rig.setSealing()
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("held", listOf(rig.bob.nodeId), waits.map { it.peerId })

            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(rig.bob.nodeId))
            live = emptySet()
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("nothing sealed", List(10) { 0 }, run.sealsOf(1..10))
            assertTrue("no wait toward bob", waits.none { it.peerId == rig.bob.nodeId })
            assertFalse(manager.resealRunGoing(rig.bob.nodeId))
        }

    /** Revision 92: a peer out of the set takes its waits and its run with it. */
    @Test
    fun aPeerOutOfTheSetTakesItsWaitsWithIt() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            RunRig(rig, 10)
            val waits = rig.backWaits()
            coEvery { rig.messages.liveResentCopies(any()) } returns tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            var ready = RatchetSessions.ResendReadiness.GOES
            val manager = rig.setSealing { ready }
            manager.resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, waits.size)

            ready = RatchetSessions.ResendReadiness.GONE
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertTrue("pruned", waits.isEmpty())
            assertFalse(manager.resealRunGoing(rig.bob.nodeId))
        }

    /** Revision 92: a held batch whose ids all went another way since (acked, deleted) is released from the queue. */
    @Test
    fun aHeldBatchWhoseIdsAreAllGoneIsReleased() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 3)
            val waits = rig.backWaits()
            coEvery { rig.messages.liveResentCopies(any()) } returns tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            rig.setSealing().resealSetDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(1, waits.size)

            // After a restart, with no run in memory: the stored batch's DMs were deleted meanwhile.
            run.unacked.clear()
            val restarted = rig.setSealing()
            rig.clockNow += 60_000L
            restarted.reofferToNeighbors()
            advanceUntilIdle()
            assertTrue("released", waits.isEmpty())
        }

    /** Revision 91's two crash rules: a start wait with no ids left is dropped; marks with no wait are claimed again. */
    @Test
    fun anEmptyStartWaitIsDroppedAndMarksWithNoWaitAreClaimedAgain() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            val waits = rig.backWaits()
            waits += ResendWaitEntity(seq = 99, peerId = rig.bob.nodeId, kind = ResendQuota.WaitKind.START.code, ids = "", heldAt = rig.now)
            coEvery { rig.messages.find("run-1") } returns run.rows[0]
            coEvery { rig.messages.liveResentCopies(any()) } returns tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            val manager = rig.setSealing()
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertTrue("the empty wait dropped", waits.isEmpty())

            val marks = RecordingMarks()
            manager.resealStartIds(setOf("run-1"), marks)
            advanceUntilIdle()
            assertEquals("the mark claimed again, held", listOf("run-1"), waits.single().ids.split(","))
            assertTrue(marks.unmarked.isEmpty())
        }

    /**
     * Revision 91, the start pass's marks: a chunk quota holds keeps every mark it still owes, and the pass ends only once a
     * later pass has sealed it.
     */
    @Test
    fun aHeldStartChunkKeepsEveryMarkItStillOwes() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, ResealRuns.BATCH + 10)
            rig.backWaits()
            coEvery { rig.messages.find(any()) } answers { run.rows.firstOrNull { row -> row.id == firstArg<String>() } }
            var live = tags(rig, (1..ResealRuns.BATCH).map { "elsewhere-$it" })
            val recorded = java.util.Collections.synchronizedSet(HashSet<String>())
            coEvery { rig.messages.recordResentCopy(any(), any()) } answers { recorded += firstArg<String>() }
            coEvery { rig.messages.liveResentCopies(any()) } answers { live + recorded }
            val marks = RecordingMarks()
            val manager = rig.setSealing()
            manager.resealStartIds(run.rows.mapTo(LinkedHashSet()) { it.id }, marks)
            advanceUntilIdle()
            assertEquals("the first chunk went", List(ResealRuns.BATCH) { 1 }, run.sealsOf(1..ResealRuns.BATCH))
            assertEquals("the second waits", List(10) { 0 }, run.sealsOf(ResealRuns.BATCH + 1..ResealRuns.BATCH + 10))
            assertTrue("no mark dropped", marks.unmarked.isEmpty())
            assertEquals("the pass stays open", 0, marks.ended)

            // A restart: the held chunk comes back from the waits, its marks with the start pass's; it seals once, and that
            // process's start pass ends then.
            val restarted = rig.setSealing()
            live = emptySet()
            rig.clockNow += ResendQuota.RESERVE_MS
            val marks2 = RecordingMarks()
            restarted.resealStartIds(run.rows.drop(ResealRuns.BATCH).mapTo(LinkedHashSet()) { it.id }, marks2)
            advanceUntilIdle()
            assertEquals(List(10) { 1 }, run.sealsOf(ResealRuns.BATCH + 1..ResealRuns.BATCH + 10))
            assertTrue("no mark dropped", marks2.unmarked.isEmpty())
            assertEquals(1, marks2.ended)
        }

    /** Revision 87: start-pass ids quota holds keep their marks until a later pass seals them, and the pass ends then. */
    @Test
    fun aStartBatchQuotaHoldsKeepsItsMarkUntilALaterPassSealsIt() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val run = RunRig(rig, 1)
            coEvery { rig.messages.find("run-1") } returns run.rows[0]
            var live = tags(rig, (1..ResendQuota.LIMIT).map { "elsewhere-$it" })
            coEvery { rig.messages.liveResentCopies(any()) } answers { live }
            val unmarked = mutableListOf<String>()
            var ended = 0
            val marks =
                object : MeshManager.StartMarks {
                    override suspend fun unmark(ids: Collection<String>) {
                        unmarked += ids
                    }

                    override suspend fun endPass() {
                        ended++
                    }
                }
            val manager = rig.setSealing()
            manager.resealStartIds(setOf("run-1"), marks)
            advanceUntilIdle()
            assertEquals("held", 0, run.seals("run-1"))
            assertEquals("the pass stays open: its mark stays on file", 0, ended)

            live = emptySet()
            rig.clockNow += 60_000L
            manager.reofferToNeighbors()
            advanceUntilIdle()
            assertEquals("a later pass sealed it", 1, run.seals("run-1"))
            assertEquals(1, ended)
            assertTrue(unmarked.isEmpty())
        }

    // --- DM: deferred (pendingKey) when the recipient's key is not yet known ---

    @Test
    fun directMessageWithoutARecipientKeyIsParkedPendingKeyAndNotFlooded() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            // peers.find(bob) defaults to null → no published key → nothing can decrypt it yet.

            val ok = rig.manager.sendChat("ping", recipientId = rig.bob.nodeId)
            advanceUntilIdle()

            assertTrue("still succeeds: the local copy is stored", ok)
            val saved = rig.saved.single()
            assertTrue("and marked pending until the key arrives", saved.pendingKey)
            assertEquals("ping", saved.body)
            assertTrue("nothing is flooded — no peer could read it", rig.sentChatFrames().isEmpty())
        }

    // --- group: encrypt to members with keys, excluding self and keyless members ---

    @Test
    fun groupMessageEncryptsOnlyToMembersWithKeysAndCarriesTheRoster() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            val carol = party() // a member WITH a published key
            rig.pin(carol)
            // "dave" has no key (peers.find defaults to null) → excluded from the wrapped-key set.
            val members = listOf(rig.me.nodeId, carol.nodeId, "dave")
            val group = GroupInfo(id = "g-1", members = members, createdBy = rig.me.nodeId)

            val ok = rig.manager.sendChat("standup in 5", group = group)
            advanceUntilIdle()

            assertTrue(ok)
            val frame = rig.sentChatFrames().single()
            assertEquals("the roster rides on the frame so members can rebuild the group", members, frame.group?.members)
            assertTrue("group-form chat is never offered compact (ADR 2026-10.x9fa)", rig.loraOffers.isEmpty())

            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            val enc = content.enc!!
            assertEquals(
                "one wrapped key: the sender excludes itself and the keyless member",
                listOf(carol.nodeId),
                enc.keys.map { it.to },
            )
            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, group.id)
            assertEquals("the keyed member can decrypt", "standup in 5", carol.crypto.open(enc, header, carol.nodeId)?.body)
        }

    /** `@everyone` (ADR 2026-10.6h2g): a full group's seven same-named entries ride the sealed content unchanged. */
    @Test
    fun aFullGroupsSevenEveryoneEntriesRideTheSealedContentUnchanged() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carol = party()
            rig.pin(carol)
            val others = (1..6).map { "dave$it" }
            val members = listOf(rig.me.nodeId, carol.nodeId) + others
            val group = GroupInfo(id = "g-8", members = members, createdBy = rig.me.nodeId)
            val everyone = (members - rig.me.nodeId).sorted().map { Mention(nodeId = it, name = "everyone") }
            assertEquals(7, everyone.size)

            assertTrue(rig.manager.sendChat("@everyone standup", mentions = everyone, group = group))
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            val enc = WireCodec.decodePayload<ChatContent>(frame.payload)!!.enc!!
            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, group.id)
            val opened = carol.crypto.open(enc, header, carol.nodeId)!!
            assertEquals(everyone, opened.mentions)
            assertEquals(MentionStore.encode(everyone), rig.saved.single().mentions)
        }

    // --- attachment: re-seal under a ciphertext hash, key stays sealed ---

    @Test
    fun attachmentIsReSealedUnderItsCiphertextHashWithTheKeyKeptInsideTheSealedContent() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val plainHash = "plain-hash"
            coEvery { rig.blobs.bytes(plainHash) } returns "raw-image-bytes".toByteArray()

            val ok =
                rig.manager.sendChat(
                    "look",
                    attachment = AttachmentStore.Ingested(hash = plainHash, mime = "image/jpeg"),
                    recipientId = rig.bob.nodeId,
                )
            advanceUntilIdle()

            assertTrue(ok)
            val frame = rig.sentChatFrames().single()
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            val ctHash = content.attachmentHash!!

            assertNotEquals("the frame is re-addressed by the ciphertext hash, not the plaintext one", plainHash, ctHash)
            assertNull(
                "the mime does NOT ride in the clear (ADR 035) — custody addresses bytes by hash and never needed the type",
                content.attachmentMime,
            )
            coVerify { rig.blobs.insert(ctHash, "image/jpeg", any()) } // ciphertext stored under its hash
            coVerify { rig.blobs.deleteIfUnreferenced(plainHash) } // now-unreferenced plaintext dropped

            // The decryption key AND the mime are sealed inside the encrypted content (never in the cleartext frame).
            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
            val opened = rig.bob.crypto.open(content.enc!!, header, rig.bob.nodeId)!!
            assertEquals("the sealed content references the same ciphertext blob", ctHash, opened.attachmentHash)
            assertEquals("and is the only carrier of the type", "image/jpeg", opened.attachmentMime)
            assertNotNull("and carries the AES key the recipient needs", opened.attachmentKey)
        }

    // --- attachment: a file this phone already holds goes out under that identity (ADR 2026-10.mptm) ---

    @Test
    fun aForwardGoesOutUnderTheIdentityItArrivedUnderAndSealsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val held =
                AttachmentIdentities.Held(
                    hash = "ct-hash",
                    key = "a2V5",
                    mime = "image/jpeg",
                    animated = true,
                    plainHash = "plain-hash",
                )
            coEvery { rig.blobs.exists("ct-hash") } returns true

            assertTrue(
                rig.manager.sendChat(
                    "passing this on",
                    attachment = AttachmentStore.Ingested(hash = "plain-hash", mime = "image/jpeg", animated = true, reuse = held),
                    recipientId = rig.bob.nodeId,
                ),
            )
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            assertEquals("every holder of the first copy already holds this one", "ct-hash", content.attachmentHash)
            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
            val opened = rig.bob.crypto.open(content.enc!!, header, rig.bob.nodeId)!!
            assertEquals("ct-hash", opened.attachmentHash)
            assertEquals("the same key opens it", "a2V5", opened.attachmentKey)
            coVerify(exactly = 0) { rig.blobs.insert(any(), any(), any()) } // no fresh ciphertext
            coVerify { rig.blobs.deleteIfUnreferenced("plain-hash") } // the staged plaintext goes as ever
            val row = rig.saved.single()
            assertEquals("ct-hash", row.attachmentHash)
            assertEquals("a2V5", row.attachmentKey)
            assertEquals("the row keeps the plaintext's name for the next forward", "plain-hash", row.attachmentPlainHash)
        }

    @Test
    fun aRoomPictureForwardedToADmKeepsItsPublicKeylessName() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val held =
                AttachmentIdentities.Held(
                    hash = "room-hash",
                    key = null,
                    mime = "image/jpeg",
                    animated = false,
                    plainHash = "room-hash",
                )
            coEvery { rig.blobs.exists("room-hash") } returns true

            assertTrue(
                rig.manager.sendChat(
                    "",
                    attachment = AttachmentStore.Ingested(hash = "room-hash", mime = "image/jpeg", reuse = held),
                    recipientId = rig.bob.nodeId,
                ),
            )
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            assertEquals("named as the room names it, so everyone nearby already holds it", "room-hash", content.attachmentHash)
            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
            val opened = rig.bob.crypto.open(content.enc!!, header, rig.bob.nodeId)!!
            assertNull("no key: the bytes are the room's plaintext", opened.attachmentKey)
            assertEquals("the mime still rides only inside the seal", "image/jpeg", opened.attachmentMime)
            assertNull(content.attachmentMime)
            coVerify(exactly = 0) { rig.blobs.deleteIfUnreferenced("room-hash") } // the room's blob is the one sent
            val row = rig.saved.single()
            assertNull(row.attachmentKey)
            assertNull("a key-less row's hash already is its plaintext's", row.attachmentPlainHash)
        }

    @Test
    fun anIdentityWhoseBlobWentBeforeTheSendIsSealedFresh() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val held =
                AttachmentIdentities.Held(
                    hash = "ct-hash",
                    key = "a2V5",
                    mime = "image/jpeg",
                    animated = false,
                    plainHash = "plain-hash",
                )
            coEvery { rig.blobs.exists("ct-hash") } returns false
            coEvery { rig.blobs.bytes("plain-hash") } returns "raw-image-bytes".toByteArray()

            rig.manager.sendChat(
                "",
                attachment = AttachmentStore.Ingested(hash = "plain-hash", mime = "image/jpeg", reuse = held),
                recipientId = rig.bob.nodeId,
            )
            advanceUntilIdle()

            val ctHash = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.attachmentHash!!
            assertNotEquals("ct-hash", ctHash)
            coVerify { rig.blobs.insert(ctHash, "image/jpeg", any()) }
            assertEquals("plain-hash", rig.saved.single().attachmentPlainHash)
        }

    @Test
    fun ourOwnSendRemembersThePickersBytesWhenTheIngestChangedThem() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.manager.sendChat(
                "",
                attachment = AttachmentStore.Ingested(hash = "plain-hash", mime = "image/webp", sourceHash = "gif-hash"),
            )
            advanceUntilIdle()
            assertEquals("gif-hash", rig.saved.single().attachmentSourceHash)
        }

    @Test
    fun aVoiceNotesDescriptionIsStoredAgainstTheCiphertextHashTheRowActuallyHolds() =
        runTest(UnconfinedTestDispatcher()) {
            // The trap this pins: a voice note's duration/waveform are derived at ingest, when only the
            // *plaintext* hash exists — but a DM re-seals the attachment and the stored row records the
            // *ciphertext* hash. Writing the description anywhere that keys off the staged plaintext hash
            // silently updates no rows, and the sender's own bubble renders a length-less flat waveform
            // forever. Nothing on the wire changes either way, so only the stored row can catch it.
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val plainHash = "plain-voice-hash"
            coEvery { rig.blobs.bytes(plainHash) } returns "raw-adts-bytes".toByteArray()

            val ok =
                rig.manager.sendChat(
                    "",
                    attachment =
                        AttachmentStore.Ingested(
                            hash = plainHash,
                            mime = VoiceAudio.MIME,
                            voice = VoiceAudio.Description(durationMs = 9_300, peaks = "AAECAw=="),
                        ),
                    recipientId = rig.bob.nodeId,
                )
            advanceUntilIdle()

            assertTrue(ok)
            val row = rig.saved.single()
            val frame = rig.sentChatFrames().single()
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!

            assertEquals("the row is addressed by the ciphertext hash", content.attachmentHash, row.attachmentHash)
            assertNotEquals("which is not the hash the description was derived under", plainHash, row.attachmentHash)
            assertEquals("and the description landed on that row anyway", 9_300, row.voiceDurationMs)
            assertEquals("AAECAw==", row.voicePeaks)
            assertNull(
                "no audio/aac in the clear: since ADR 035 the wire cost of a voice note is its size alone",
                content.attachmentMime,
            )
            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
            assertEquals(
                "the type is sealed, where only the recipient reads it",
                VoiceAudio.MIME,
                rig.bob.crypto
                    .open(content.enc!!, header, rig.bob.nodeId)
                    ?.attachmentMime,
            )
        }

    @Test
    fun anOrdinaryImageLeavesTheVoiceColumnsNull() =
        runTest(UnconfinedTestDispatcher()) {
            // The other half of the rule: an attachment is not a voice note just by being an attachment.
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            coEvery { rig.blobs.bytes("plain-hash") } returns "raw-image-bytes".toByteArray()

            rig.manager.sendChat(
                "look",
                attachment = AttachmentStore.Ingested(hash = "plain-hash", mime = "image/jpeg"),
                recipientId = rig.bob.nodeId,
            )
            advanceUntilIdle()

            val row = rig.saved.single()
            assertNull(row.voiceDurationMs)
            assertNull(row.voicePeaks)
            assertNull("nor is it a file", row.attachmentName)
            assertNull(row.attachmentSize)
        }

    @Test
    fun aFilesNameAndSizeAreSealedAndLandOnTheCiphertextRow() =
        runTest(UnconfinedTestDispatcher()) {
            // The same trap the voice test pins, for the two facts a file cannot derive: the name and size are
            // known at ingest against the *plaintext* hash, while the row records the *ciphertext* one. And
            // the half that is unique to files: both must be inside the seal. A cleartext filename would tell
            // every relay and spool what the message is about, which is a louder signal than the mime ADR 035
            // deliberately removed.
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val plainHash = "plain-file-hash"
            coEvery { rig.blobs.bytes(plainHash) } returns "%PDF-1.7 bytes".toByteArray()

            val ok =
                rig.manager.sendChat(
                    "",
                    attachment =
                        AttachmentStore.Ingested(
                            hash = plainHash,
                            mime = "application/pdf",
                            name = "quarterly-report.pdf",
                            sizeBytes = 1_400_000,
                        ),
                    recipientId = rig.bob.nodeId,
                )
            advanceUntilIdle()

            assertTrue(ok)
            val row = rig.saved.single()
            val frame = rig.sentChatFrames().single()
            val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!

            assertEquals("the row is addressed by the ciphertext hash", content.attachmentHash, row.attachmentHash)
            assertNotEquals(plainHash, row.attachmentHash)
            assertEquals("and the name landed on that row anyway", "quarterly-report.pdf", row.attachmentName)
            assertEquals(1_400_000L, row.attachmentSize)

            val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
            val opened = rig.bob.crypto.open(content.enc!!, header, rig.bob.nodeId)!!
            assertEquals("the recipient reads the name from inside the seal", "quarterly-report.pdf", opened.attachmentName)
            assertEquals(1_400_000L, opened.attachmentSize)
            assertEquals("application/pdf", opened.attachmentMime)
            assertNull("and a carrier learns neither the name nor the type", content.attachmentMime)
        }

    /**
     * #131: the re-seal rebuilt the sealed content by hand and dropped the file's name and size. After a reset its
     * copy is the first one the peer can open, so the file landed nameless and its bubble fell to the image arm.
     * Both re-seal doors — the reset's [MeshManager.resealRecentDmsTo] and the key-arrival flush — must seal what
     * the first send sealed.
     */
    @Test
    fun aResealedFileDmCarriesItsNameAndSize() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val plainHash = "plain-file-hash"
            coEvery { rig.blobs.bytes(plainHash) } returns "%PDF-1.7 bytes".toByteArray()
            assertTrue(
                rig.manager.sendChat(
                    "",
                    attachment =
                        AttachmentStore.Ingested(
                            hash = plainHash,
                            mime = "application/pdf",
                            name = "quarterly-report.pdf",
                            sizeBytes = 1_400_000,
                        ),
                    recipientId = rig.bob.nodeId,
                ),
            )
            advanceUntilIdle()
            val row = rig.saved.single()

            // Every seal of this id that went out, in order: [Rig.sentChatFrames] collapses copies by id, and a
            // re-seal keeps the original one.
            fun seals(): List<RelayEnvelope> =
                rig.transport.sent
                    .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                    .filter { it.type == FrameType.CHAT && it.id == row.id }
                    .distinctBy { it.payload.toList() }

            fun opened(frame: RelayEnvelope): MessageContent {
                val content = WireCodec.decodePayload<ChatContent>(frame.payload)!!
                assertEquals("a re-seal still exposes only the ciphertext hash", row.attachmentHash, content.attachmentHash)
                assertNull(content.attachmentMime)
                val header = MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
                return rig.bob.crypto.open(content.enc!!, header, rig.bob.nodeId)!!
            }
            assertEquals(1, seals().size)

            coEvery { rig.messages.unackedDmsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(row)
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the reset re-sealed one fresh copy", 2, seals().size)
            val afterReset = opened(seals().last())
            assertEquals("the reset's re-seal names the file", "quarterly-report.pdf", afterReset.attachmentName)
            assertEquals(1_400_000L, afterReset.attachmentSize)
            assertEquals("application/pdf", afterReset.attachmentMime)
            assertEquals(row.attachmentKey, afterReset.attachmentKey)

            coEvery { rig.messages.pendingForRecipient(rig.bob.nodeId) } returns listOf(row)
            rig.manager.flushPendingFor(rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals("the flush re-sealed one fresh copy", 3, seals().size)
            val afterFlush = opened(seals().last())
            assertEquals("the key-arrival flush names the file", "quarterly-report.pdf", afterFlush.attachmentName)
            assertEquals(1_400_000L, afterFlush.attachmentSize)
            assertEquals("application/pdf", afterFlush.attachmentMime)
            assertEquals(row.attachmentKey, afterFlush.attachmentKey)
        }

    @Test
    fun theBroadcastRoomStillFillsTheCleartextMimeBecauseTheRoomIsPlaintext() =
        runTest(UnconfinedTestDispatcher()) {
            // The deliberate exception to ADR 035. In the Nearby room ChatContent *is* the content — there is
            // no seal to move the mime into — so withholding it there would break rendering and buy nothing:
            // the body, the mentions and the attachment bytes are already flooded in the clear.
            val rig = Rig(backgroundScope)
            coEvery { rig.blobs.bytes("plain-hash") } returns "raw-image-bytes".toByteArray()

            val ok =
                rig.manager.sendChat(
                    "look",
                    attachment = AttachmentStore.Ingested(hash = "plain-hash", mime = "image/webp"),
                )
            advanceUntilIdle()

            assertTrue(ok)
            val content = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!
            assertNull("a room attachment is not re-sealed, so the plaintext hash rides as-is", content.enc)
            assertEquals("plain-hash", content.attachmentHash)
            assertEquals("and its mime stays in the clear with the rest of the room's content", "image/webp", content.attachmentMime)
        }

    @Test
    fun aLinkPreviewCardRidesADmSealedLikeAPhotoAndTheRoomInTheClear() =
        runTest(UnconfinedTestDispatcher()) {
            // A card is an ordinary attachment under its own MIME (ADR 2026-09.n752): in a DM the container is
            // re-sealed under its ciphertext hash with the MIME and key inside the seal, and the cleartext frame
            // names the hash alone; in the room the plaintext container and its MIME ride as-is.
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val container = LinkPreviewBlob(LinkPreviewBlob.VERSION, "https://example.com/a", "Title").encode()
            val card = LinkPreviewBlob.decodeOrNull(container)!!.toCard()
            coEvery { rig.blobs.bytes("card-plain") } returns container
            val staged = AttachmentStore.Ingested(hash = "card-plain", mime = LinkPreviewBlob.MIME, link = card)

            assertTrue(rig.manager.sendChat("see https://example.com/a", attachment = staged, recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val dm = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!
            val ctHash = dm.attachmentHash!!
            assertNotEquals("card-plain", ctHash)
            assertNull("the card's type never rides the cleartext frame", dm.attachmentMime)
            coVerify { rig.blobs.insert(ctHash, LinkPreviewBlob.MIME, any()) }
            val header =
                MessageCrypto.header(
                    rig.sentChatFrames().single().id,
                    rig.me.nodeId,
                    rig.sentChatFrames().single().sentAt,
                    rig.bob.nodeId,
                )
            val opened = rig.bob.crypto.open(dm.enc!!, header, rig.bob.nodeId)!!
            assertEquals(LinkPreviewBlob.MIME, opened.attachmentMime)
            assertNotNull(opened.attachmentKey)
            assertNull("a card has no name and no declared size", opened.attachmentName)

            assertTrue(rig.manager.sendChat("see https://example.com/a", attachment = staged))
            advanceUntilIdle()
            val room = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().last().payload)!!
            assertNull(room.enc)
            assertEquals("card-plain", room.attachmentHash)
            assertEquals(LinkPreviewBlob.MIME, room.attachmentMime)
        }

    /**
     * A picture sent in an album (ADR 2026-12.tpnz): the DM seals its tag (never on the shell) and our row keeps the place,
     * the room post carries it in the clear and signed, and a non-picture sent with one goes as sent alone.
     */
    @Test
    fun aPictureInAnAlbumSealsItsTagAndKeepsItsPlaceAndAnythingElseGoesAlone() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            coEvery { rig.blobs.bytes("photo-plain") } returns ByteArray(64) { it.toByte() }
            val photo = AttachmentStore.Ingested(hash = "photo-plain", mime = "image/jpeg")
            val place = checkNotNull(Album.of(id = 1234, index = 2, count = 3))

            assertTrue(rig.manager.sendChat("", attachment = photo, recipientId = rig.bob.nodeId, album = place))
            advanceUntilIdle()
            val frame = rig.sentChatFrames().single()
            val dm = WireCodec.decodePayload<ChatContent>(frame.payload)!!
            assertNull("the tag never rides the cleartext shell", dm.al)
            val opened =
                rig.bob.crypto.open(
                    dm.enc!!,
                    MessageCrypto.header(frame.id, rig.me.nodeId, frame.sentAt, rig.bob.nodeId),
                    rig.bob.nodeId,
                )!!
            assertEquals(place, Album.ofWire(opened.al))
            assertEquals(place, rig.saved.last().album())

            assertTrue(rig.manager.sendChat("", attachment = photo, album = place))
            advanceUntilIdle()
            val room = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().last().payload)!!
            assertEquals(place, Album.ofWire(room.al))
            assertEquals(place, rig.saved.last().album())

            val voice = AttachmentStore.Ingested(hash = "photo-plain", mime = "audio/ogg")
            assertTrue(rig.manager.sendChat("", attachment = voice, album = place))
            advanceUntilIdle()
            assertNull(WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().last().payload)!!.al)
            assertNull(rig.saved.last().albumId)
        }

    @Test
    fun theSpoolFetcherSavesThroughTheSameScreeningIngestAsARadioPull() =
        runTest(UnconfinedTestDispatcher()) {
            // #109: a bare insert here left a spool-pulled group photo or avatar with no verdict. The mime rule
            // and the screen both live in MeshBlobStore.ingest now (pinned in MeshBlobStoreTest).
            val rig = Rig(backgroundScope)
            val bytes = "group-photo-bytes".toByteArray()

            rig.manager.scopeBlobs().save("group-photo-hash", "image/jpeg", bytes)

            coVerify(exactly = 1) { rig.blobStore.ingest("group-photo-hash", "image/jpeg", bytes) }
            coVerify(exactly = 0) { rig.blobs.insert(any(), any(), any()) }
        }

    @Test
    fun theSpoolSkipsAPhotoScreeningRefusedOnlyWhileContentFilteringIsOn() =
        runTest(UnconfinedTestDispatcher()) {
            // The radios' re-want skips it the same way (rewantMissingBlobs, ADR 2026-09.nxcq).
            val rig = Rig(backgroundScope)
            val filtering = MutableStateFlow(true)
            coEvery { rig.settings.contentFilteringEnabled } returns filtering
            coEvery { rig.imageScreening.isImageFlagged("explicit") } returns true
            coEvery { rig.imageScreening.isImageFlagged("fine") } returns false
            val store = rig.manager.scopeBlobs()

            assertTrue(store.refused("explicit"))
            assertFalse(store.refused("fine"))
            filtering.value = false
            assertFalse("filtering off shows a flagged image, so it is fetched", store.refused("explicit"))
        }

    // --- reply + mentions ride the frame and are persisted ---

    @Test
    fun replyAndMentionsAreStoredAndRideOnTheBroadcastFrame() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val mentions = listOf(Mention(nodeId = "u1", name = "Alice"))
            val reply = ReplyRef(messageId = "m0", authorId = "u1", author = "Alice", snippet = "hi")

            val ok = rig.manager.sendChat("@Alice yo", mentions = mentions, replyTo = reply)
            advanceUntilIdle()

            assertTrue(ok)
            val saved = rig.saved.single()
            assertEquals("mentions are persisted on the stored row", MentionStore.encode(mentions), saved.mentions)
            assertEquals("the quoted reply is denormalized onto the row", "m0", saved.replyToId)

            val content = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!
            assertEquals(mentions, content.mentions)
            assertEquals(reply, content.replyTo)
        }

    // --- the v2 (epoch-ratchet) send gate ---

    /**
     * Pins [p] as ratchet-capable — CAP_RATCHET advertised plus a pinned prekey, as handleProfile stores them —
     * but WITHOUT `CAP_CRYPTO_V3`: the v2 peer every "seals v2" assertion below is about. [pinCryptoV3] is the
     * current build's full set.
     */
    private fun Rig.pinRatchetCapable(
        p: Party,
        prekeyPub: ByteArray,
    ) = pinWithCaps(p, prekeyPub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_CRYPTO_V3.inv())

    /** Pins [p] with this build's whole capability set — a peer that reads crypto scheme v3 (ADR 059). */
    private fun Rig.pinCryptoV3(
        p: Party,
        prekeyPub: ByteArray,
    ) = pinWithCaps(p, prekeyPub, Protocol.LOCAL_CAPABILITIES)

    /** Pins [p] with an explicit capability set plus a prekey — for the inline-ack gate (ADR 054). */
    private fun Rig.pinWithCaps(
        p: Party,
        prekeyPub: ByteArray,
        capabilities: Long,
    ) {
        coEvery { peers.find(p.nodeId) } returns
            PeerEntity(
                nodeId = p.nodeId,
                pubKey = p.bundle.encoded,
                capabilities = capabilities,
                prekeyId = 1,
                prekeyPub = b64(prekeyPub),
                prekeyProfileAt = 1L,
                updatedAt = 1L,
            )
    }

    // --- direct-link signals (ADR 2026-10.a5yj) ---

    private fun linkOffer() =
        LinkSignal(
            ph = LinkSignal.PHASE_OFFER,
            id = ByteArray(LinkSignal.ID_BYTES) { 4 },
            k = ByteArray(LinkSignal.KEY_BYTES) { 5 },
            c = listOf(LinkCand(byteArrayOf(203.toByte(), 0, 113, 9), 40_000, 3)),
        )

    /**
     * A link-wired manager over [rig]'s stores and Bob's phone, stood in for by the session layer over its own database:
     * Bob initiates, so this phone holds the session as its confirmed responder.
     */
    private inner class LinkPair(
        val rig: Rig,
        extraCapabilities: Long = Protocol.CAP_INET_LINK,
        // Spies our facade, so a test can see what the manager asks of it.
        spyRatchet: Boolean = false,
    ) {
        val myIk = RatchetCrypto.generateKeyPair()
        private val mySpk = RatchetCrypto.generateKeyPair()
        val ratchet =
            RatchetSessions(
                store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                transact = rig.db.sessionTransactor(),
                dhIdentityPriv = { myIk.priv },
                spkPrivFor = { if (it == 1) mySpk.priv else null },
            ).let { if (spyRatchet) spyk(it) else it }
        val manager = rig.build(extraCapabilities = extraCapabilities, ratchet = ratchet)
        val me = rig.me.nodeId
        val bob = rig.bob.nodeId
        private val bobDb =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        private val bobIk = RatchetCrypto.generateKeyPair()
        val bobSide =
            RatchetSessions(
                store = RatchetRepository(bobDb.ratchetDao(), clock = { rig.now }),
                transact = bobDb.sessionTransactor(),
                dhIdentityPriv = { bobIk.priv },
                spkPrivFor = { null },
            )

        fun pinBob(capabilities: Long = Protocol.LOCAL_CAPABILITIES or Protocol.CAP_INET_LINK or Protocol.CAP_GROUP_WALKIE) =
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, capabilities)

        /** Bob's opening DM, opened and committed here: this phone's session is the confirmed responder's. */
        suspend fun confirm() {
            val aad = MessageCrypto.header("hello", bob, rig.now, me)
            val hello = checkNotNull(bobSide.sealDm(me, myIk.pub, RatchetEngine.PeerPrekey(1, mySpk.pub), "hi".toByteArray(), aad, rig.now))
            val r = checkNotNull(hello.r)
            assertTrue(ratchet.peekOpen(me, bob, bobIk.pub, r, hello.nonce, hello.ct, aad, rig.now) is RatchetEngine.OpenOutcome.Opened)
            assertTrue(ratchet.commitOpen(me, bob, bobIk.pub, r, hello.nonce, hello.ct, aad, rig.now) {})
            assertTrue(checkNotNull(ratchet.sessionFor(bob)).confirmed)
        }

        suspend fun sendCount(): Int = checkNotNull(ratchet.sessionFor(bob)).sendCount

        fun close() = bobDb.close()
    }

    private val linkSecret = ByteArray(32) { 7 }

    private fun dmScope(
        self: String,
        peer: String,
    ) = Scope(
        id = ScopeCrypto.dmScopeId(linkSecret, self, peer),
        keys = ScopeCrypto.dmSealKeys(linkSecret, self, peer),
        bounds = ScopeRegistry.DEFAULT_BOUNDS,
        peerId = peer,
    )

    /**
     * A link signal is sealed only under a session this phone holds confirmed (`confirmedOnly`), never by opening one,
     * and only when a spool would take the sig: without one nothing is sealed and the chain does not move. What it seals
     * is a signed `link` frame for its addressee alone, which the pair's DM scope carries as a sig, never a cast
     * (C-7.8-17), and the peer opens to the signal.
     */
    @Test
    fun aLinkSignalIsSealedOnlyUnderAConfirmedSessionAndOnlyForASigASpoolWouldTake() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val (me, bob) = pair.me to pair.bob
            pair.pinBob()

            // No session: nothing is sealed, and none is opened for the signal.
            assertNull(pair.manager.linkSignalFrame(bob, linkOffer()))
            assertNull(pair.ratchet.sessionFor(bob))
            pair.confirm()

            // No spool plane and no radio lane in this rig, so sendLinkSignal refuses before anything is sealed. (That a
            // connected spool without a sig lane is asked before the seal is sendLinkSignal's order; this rig has no spool.)
            val before = pair.sendCount()
            assertNull(pair.manager.sendLinkSignal(bob, linkOffer()))
            assertEquals("with no lane nothing is sealed", before, pair.sendCount())

            // The frame itself: signed, ttl 0, for Bob alone, the pair's DM scope carries it as a sig — never a cast
            // (C-7.8-17) — and it opens to the signal.
            val (env, wire) = checkNotNull(pair.manager.linkSignalFrame(bob, linkOffer()))
            assertEquals(FrameType.LINK, env.type)
            assertEquals(bob, env.recipientId)
            assertEquals(0, wire.ttl)
            assertFalse(wire.relay)
            assertTrue(MessageCrypto.verify(pair.rig.me.bundle, wire.sig, wire.signed))
            assertTrue(ScopeFrames.sigEligible(env, me, dmScope(me, bob), inbound = false))
            assertFalse(ScopeFrames.castEligible(env, me, dmScope(me, bob), inbound = false))
            val sig = ScopeFrames.sealSig(dmScope(me, bob), wire.sig, wire.signed)
            assertEquals(FrameType.LINK, checkNotNull(ScopeFrames.openSig(dmScope(bob, me), bob, sig)).env.type)
            val (header, ct) = checkNotNull(TalkSeal.decode(env.payload)) { "a v3 peer gets the compact seal" }
            val aad = MessageCrypto.header(env.id, me, env.sentAt, bob)
            val read = pair.bobSide.peekOpen(bob, me, pair.myIk.pub, header, null, ct, aad, pair.rig.now)
            assertTrue("bob opens it: $read", read is RatchetEngine.OpenOutcome.Opened)
            val signal = checkNotNull(LinkSignals.decode((read as RatchetEngine.OpenOutcome.Opened).plaintext))
            assertArrayEquals(ByteArray(LinkSignal.KEY_BYTES) { 5 }, signal.k)
            pair.close()
        }

    /**
     * The group walkie's pairwise HERE (ADR 2026-11.ry36's amendment of 2026-11-27): sealed on the DM ratchet only under a
     * session this phone holds confirmed, never opening one and never in any other form; only while the call layer still
     * owes it and the member is current in the group, both read under the seal's lock, so a refusal moves no chain; and
     * only with a radio link. What goes is a signed `gcall` at ttl 1 for the member alone, naming no group in the clear,
     * whose v2 seal opens at the member to the talk key and the group's id.
     */
    @Test
    fun aPairwiseHereIsSealedOnlyUnderAConfirmedSessionToACurrentMemberAndNamesNoGroupInTheClear() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val (me, bob) = pair.me to pair.bob
            pair.pinBob()
            val row =
                GroupEntity(groupId = "g-1", name = "", members = GroupMembersStore.encode(listOf(me, bob)), createdBy = me, createdAt = 1L)
            coEvery { pair.rig.groups.find("g-1") } returns row
            pair.rig.transport.nearby.value = setOf(Peer(bob))
            val key = GroupCallManager.freshKey()
            val sid = FrameId.new()

            // No session: nothing sealed, none opened.
            assertFalse(pair.manager.sendGroupTalkKeyTo("g-1", sid, bob, key) { true })
            assertNull(pair.ratchet.sessionFor(bob))
            assertTrue(pair.rig.sentFrames().isEmpty())
            pair.confirm()
            val steps = pair.sendCount()

            // Bob's build reads no group walkie (a 2.13 phone): it would drop the frame unread, so none is sealed.
            pair.pinBob(capabilities = Protocol.LOCAL_CAPABILITIES or Protocol.CAP_INET_LINK)
            assertFalse(pair.manager.sendGroupTalkKeyTo("g-1", sid, bob, key) { true })
            assertEquals("a here for a build that drops it spent a chain step", steps, pair.sendCount())
            pair.pinBob()

            // The call layer no longer owes it, the member departed, the group left, or no radio link: nothing moves.
            assertFalse(pair.manager.sendGroupTalkKeyTo("g-1", sid, bob, key) { false })
            coEvery { pair.rig.groups.find("g-1") } returns
                row.copy(members = GroupMembersStore.encode(listOf(me)), departed = GroupMembersStore.encode(listOf(bob)))
            assertFalse(pair.manager.sendGroupTalkKeyTo("g-1", sid, bob, key) { true })
            coEvery { pair.rig.groups.find("g-1") } returns row.copy(left = true)
            assertFalse(pair.manager.sendGroupTalkKeyTo("g-1", sid, bob, key) { true })
            coEvery { pair.rig.groups.find("g-1") } returns row
            pair.rig.transport.nearby.value = emptySet()
            assertFalse(pair.manager.sendGroupTalkKeyTo("g-1", sid, bob, key) { true })
            assertEquals("a refused pairwise here spent a chain step", steps, pair.sendCount())
            assertTrue(pair.rig.sentFrames().isEmpty())
            assertEquals(
                0L,
                pair.rig.metrics
                    .groups()
                    .groupTalkKeysPairwise,
            )

            pair.rig.transport.nearby.value = setOf(Peer(bob), Peer("someone-else"))
            assertTrue(pair.manager.sendGroupTalkKeyTo("g-1", sid, bob, key) { true })
            val (wire, to) =
                pair.rig.transport.sent
                    .single()
            assertEquals("a linked member is sent it alone", bob, to?.nodeId)
            val gt = openedAtBob(pair, wire)
            assertEquals("g-1", gt.g)
            assertEquals(sid, gt.sid)
            assertEquals(key.kid, gt.kid)
            assertArrayEquals(key.k, gt.k)
            assertEquals(GroupTalkKeyPayload.PHASE_HERE, gt.ph)
            assertEquals(
                1L,
                pair.rig.metrics
                    .groups()
                    .groupTalkKeysPairwise,
            )
            pair.close()
        }

    // [wire], a pairwise HERE: a signed one-hop `gcall` for Bob alone, no group in the clear, a v2 seal with no init that
    // Bob's side opens to its talk key.
    private suspend fun openedAtBob(
        pair: LinkPair,
        wire: WireEnvelope,
    ): GroupTalkKeyPayload {
        val (me, bob) = pair.me to pair.bob
        val env = checkNotNull(WireCodec.decodeEnvelope(wire.signed))
        assertEquals(FrameType.GROUP_CALL, env.type)
        assertEquals(bob, env.recipientId)
        assertNull(env.group)
        assertEquals(1, wire.ttl)
        assertTrue(MessageCrypto.verify(pair.rig.me.bundle, wire.sig, wire.signed))
        val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(env.payload)?.enc)
        assertEquals(EncEnvelope.VERSION_RATCHET, enc.v)
        val header = checkNotNull(enc.r)
        assertNull(header.init)
        val aad = MessageCrypto.header(env.id, me, env.sentAt, bob)
        val read = pair.bobSide.peekOpen(bob, me, pair.myIk.pub, header, enc.nonce, enc.ct, aad, pair.rig.now)
        return checkNotNull(MessageContent.decode((read as RatchetEngine.OpenOutcome.Opened).plaintext)?.gt)
    }

    /** Under our own first contact, still unanswered, a pairwise HERE is never sealed: it would carry the init (#290). */
    @Test
    fun aPairwiseHereIsNeverSealedUnderOurOwnUnansweredInit() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val (me, bob) = pair.me to pair.bob
            pair.pinBob()
            coEvery { pair.rig.groups.find("g-1") } returns
                GroupEntity(groupId = "g-1", name = "", members = GroupMembersStore.encode(listOf(me, bob)), createdBy = me, createdAt = 1L)
            pair.rig.transport.nearby.value = setOf(Peer(bob))
            val aad = MessageCrypto.header("first", me, pair.rig.now, bob)
            checkNotNull(
                pair.ratchet.sealDm(
                    bob,
                    RatchetCrypto.generateKeyPair().pub,
                    RatchetEngine.PeerPrekey(1, RatchetCrypto.generateKeyPair().pub),
                    "hi".toByteArray(),
                    aad,
                    pair.rig.now,
                ),
            )
            assertFalse(checkNotNull(pair.ratchet.sessionFor(bob)).confirmed)
            val steps = pair.sendCount()

            assertFalse(pair.manager.sendGroupTalkKeyTo("g-1", FrameId.new(), bob, GroupCallManager.freshKey()) { true })
            assertEquals(steps, pair.sendCount())
            assertTrue(pair.rig.sentFrames().isEmpty())
            pair.close()
        }

    /**
     * The radio lane (docs/DIRECT_LINKS.md L-2-8): with no spool, a signal goes over a phone radio's sealed link to a peer
     * whose pinned profile takes one there, sealed once and sent on that link alone — never flooded, custodied or fast-sent.
     * With no such link, toward a profile without the bit (an older build, whose spool-only door would mark the id and
     * drop it), or from a build without the lane, nothing is sealed and the chain does not move.
     */
    @Test
    fun aLinkSignalWithNoSpoolRidesASealedRadioLinkToAPeerWhoseProfileTakesItAndNothingElse() =
        runTest(UnconfinedTestDispatcher()) {
            val both = Protocol.CAP_INET_LINK or Protocol.CAP_LINK_SIG_RADIO
            val pair = LinkPair(Rig(backgroundScope), extraCapabilities = both)
            val (rig, bob) = pair.rig to pair.bob
            pair.pinBob(capabilities = Protocol.LOCAL_CAPABILITIES or both)
            pair.confirm()

            var before = pair.sendCount()
            assertFalse("no sealed radio link yet", pair.manager.canSignalLink(bob))
            assertNull(pair.manager.sendLinkSignal(bob, linkOffer()))
            assertEquals(before, pair.sendCount())

            rig.transport.sealedRadio += bob
            assertTrue(pair.manager.canSignalLink(bob))
            assertEquals(LinkSignalLanes.RADIO, pair.manager.sendLinkSignal(bob, linkOffer()))
            assertEquals("sealed once", before + 1, pair.sendCount())
            val (wire, to) = rig.transport.shortRangeSent.single()
            assertEquals(bob, to.nodeId)
            assertEquals(0, wire.ttl)
            assertFalse(wire.relay)
            assertEquals(FrameType.LINK, checkNotNull(WireCodec.decodeEnvelope(wire.signed)).type)
            assertTrue(MessageCrypto.verify(rig.me.bundle, wire.sig, wire.signed))
            assertTrue("never flooded or handed on", rig.transport.sent.isEmpty())
            assertTrue("never fast-sent", rig.transport.fastSends.isEmpty() && rig.transport.fastFanouts.isEmpty())

            val pinned = checkNotNull(rig.peers.find(bob))
            coEvery { rig.peers.find(bob) } returns pinned.copy(capabilities = Protocol.LOCAL_CAPABILITIES or Protocol.CAP_INET_LINK)
            before = pair.sendCount()
            assertFalse("an older build's profile takes no radio signal", pair.manager.canSignalLink(bob))
            assertNull(pair.manager.sendLinkSignal(bob, linkOffer()))
            assertEquals(before, pair.sendCount())
            coEvery { rig.peers.find(bob) } returns pinned

            val laneless = rig.build(extraCapabilities = Protocol.CAP_INET_LINK, ratchet = pair.ratchet)
            assertFalse("a build without the lane", laneless.canSignalLink(bob))
            assertNull(laneless.sendLinkSignal(bob, linkOffer()))
            assertEquals(before, pair.sendCount())
            assertEquals(1, rig.transport.shortRangeSent.size)
            pair.close()
        }

    /** An OFFER toward a profile without the link bit is never sealed, nor anything by a build that does not wire links. */
    @Test
    fun aLinkOfferNeedsThePeersLinkBitAndEverySignalNeedsALinkWiredBuild() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob(capabilities = Protocol.LOCAL_CAPABILITIES)
            pair.confirm()
            val answer = LinkSignal(LinkSignal.PHASE_ANSWER, ByteArray(LinkSignal.ID_BYTES), ByteArray(LinkSignal.KEY_BYTES))

            val held = pair.sendCount()
            assertNull(pair.manager.linkSignalFrame(pair.bob, linkOffer()))
            assertEquals(held, pair.sendCount())
            // An ANSWER goes back on the OFFER's word, whatever profile this phone holds.
            assertNotNull(pair.manager.linkSignalFrame(pair.bob, answer))

            val unwired = pair.rig.build(ratchet = pair.ratchet)
            val sent = pair.sendCount()
            assertNull(unwired.linkSignalFrame(pair.bob, answer))
            assertEquals(sent, pair.sendCount())
            pair.close()
        }

    /**
     * The offerer's consent rule (docs/DIRECT_LINKS.md L-1-1, `mayOfferLink`): a confirmed session with a contact this
     * person wrote to or verified, whose pinned profile carries the link bit — never a blocked contact, never ourselves,
     * never in a build without links.
     */
    @Test
    fun aLinkIsOfferedOnlyToAConfirmedContactWrittenToOrVerifiedWithTheLinkBit() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val (rig, me, bob) = Triple(pair.rig, pair.me, pair.bob)
            pair.pinBob()
            coEvery { rig.messages.conversationsIAuthoredIn(me) } returns listOf(bob)
            assertFalse("no session yet", pair.manager.mayOfferLink(bob))
            pair.confirm()
            assertTrue(pair.manager.mayOfferLink(bob))

            assertFalse("never ourselves", pair.manager.mayOfferLink(me))
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(bob))
            assertFalse("never a blocked contact", pair.manager.mayOfferLink(bob))
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(emptySet())

            // Neither written to nor verified — a member met only through the commons — then verified.
            coEvery { rig.messages.conversationsIAuthoredIn(me) } returns emptyList()
            assertFalse(pair.manager.mayOfferLink(bob))
            val pinned = checkNotNull(rig.peers.find(bob))
            coEvery { rig.peers.find(bob) } returns pinned.copy(verified = true)
            assertTrue(pair.manager.mayOfferLink(bob))

            coEvery { rig.peers.find(bob) } returns pinned.copy(verified = true, capabilities = Protocol.LOCAL_CAPABILITIES)
            assertFalse("no link bit on the peer's profile", pair.manager.mayOfferLink(bob))
            coEvery { rig.peers.find(bob) } returns pinned.copy(verified = true)
            assertFalse("a build without links", rig.build(ratchet = pair.ratchet).mayOfferLink(bob))
            pair.close()
        }

    /** Our own first contact, still unanswered, is not a confirmed session: the signal waits for the answer, unsealed. */
    @Test
    fun aLinkSignalIsNeverSealedOverOurOwnUnansweredInit() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val ratchet =
                RatchetSessions(
                    store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                    transact = rig.db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                )
            val manager = rig.build(extraCapabilities = Protocol.CAP_INET_LINK, ratchet = ratchet)
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES or Protocol.CAP_INET_LINK)
            // A first-contact DM opens our side of the session: an init the peer has not answered.
            assertTrue(manager.sendChat("hello", recipientId = rig.bob.nodeId))
            val session = checkNotNull(ratchet.sessionFor(rig.bob.nodeId))
            assertFalse(session.confirmed)
            assertNull(manager.linkSignalFrame(rig.bob.nodeId, linkOffer()))
            assertEquals(session.sendCount, checkNotNull(ratchet.sessionFor(rig.bob.nodeId)).sendCount)
        }

    /**
     * The pqxdh contract §6 (revision 10): a walkie chunk goes unsigned, so it never carries an init, classical or
     * post-quantum. With no session it seals nothing and opens none; over a confirmed session (here the responder's) it
     * seals and sends. Before the fix a chunk with no session minted a classical init and flew unsigned.
     */
    @Test
    fun aWalkieChunkIsSealedOnlyUnderAConfirmedSession() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val bob = pair.bob
            pair.pinBob()
            pair.rig.transport.nearby.value = setOf(Peer(bob))
            val chunk = ByteArray(40) { 3 }

            assertNull("no session: nothing sealed", pair.manager.sendCallTalk(bob, chunk))
            assertNull("and none opened", pair.ratchet.sessionFor(bob))
            assertTrue(pair.rig.sentFrames().none { it.type == FrameType.TALK })

            pair.confirm()
            val before = pair.sendCount()
            assertNotNull("a confirmed session seals the chunk", pair.manager.sendCallTalk(bob, chunk))
            assertEquals(before + 1, pair.sendCount())
            pair.close()
        }

    /** Our own first contact, still unanswered: the chunk waits for the answer, and the row is left as it was. */
    @Test
    fun aWalkieChunkIsNeverSealedOverOurOwnUnansweredInit() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val ratchet =
                RatchetSessions(
                    store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                    transact = rig.db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                )
            val manager = rig.build(ratchet = ratchet)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.transport.nearby.value = setOf(Peer(rig.bob.nodeId))
            assertTrue(manager.sendChat("hello", recipientId = rig.bob.nodeId))
            val session = checkNotNull(ratchet.sessionFor(rig.bob.nodeId))
            assertFalse(session.confirmed)
            val tag = ratchet.rootTagFor(rig.bob.nodeId)

            assertNull(manager.sendCallTalk(rig.bob.nodeId, ByteArray(40) { 3 }))
            val after = checkNotNull(ratchet.sessionFor(rig.bob.nodeId))
            assertEquals("the chain did not move", session.sendCount, after.sendCount)
            assertEquals(session.sendEpoch, after.sendEpoch)
            assertEquals("the root did not move", tag, ratchet.rootTagFor(rig.bob.nodeId))
            assertTrue(rig.sentFrames().none { it.type == FrameType.TALK })
        }

    /**
     * ADR 054: LoRa-held receipts flush as ONE originated sealed tick, counted as coalesced — and, toward a peer whose
     * profile claims the compact door, its compact copy back over the board under the signed tick's id (ADR 2026-10.x9fa).
     */
    @Test
    fun heldLoraReceiptsFlushAsOneTickAndItsCompactCopy() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES or Protocol.CAP_LORA_DIRECT)
            rig.answered(rig.bob)
            val held = List(2) { FrameId.new() }
            held.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            val tick = rig.sentChatFrames().single()
            assertEquals(rig.bob.nodeId, tick.recipientId)
            val compact = rig.loraOffers.single()
            assertEquals(DirectKind.RECEIPT, compact.kind)
            assertEquals("under the signed tick's own id and stamp", tick.id to tick.sentAt, compact.frameId to compact.sentAt)
            val content = checkNotNull(MessageContentV2.decode(compact.plaintext))
            assertEquals(MessageContent.CTL_RECEIPT, content.ctl)
            assertEquals(held, content.acks)
            assertEquals(1L, rig.metrics.receipts().receiptsCustodied)
            assertEquals(1L, rig.metrics.receipts().receiptsCoalesced)
            assertTrue(
                rig.manager.dmAcks
                    .pending(rig.bob.nodeId)
                    .isEmpty(),
            )
        }

    /**
     * Read receipts over LoRa (ADR 2026-11.z6jw): the coalesced flush's compact ✓✓ carries the read bit for a held id the
     * person read — computed in `offerLoraTicks`, after the signed tick was handed off and told it — and costs no compact
     * offer, and no byte, more than a flush with no read. Toward a capable author the mask is always there.
     */
    @Test
    fun aReadInsideTheLoraHoldRidesTheCompactTickWithNoExtraOffer() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES or Protocol.CAP_LORA_DIRECT)
            rig.answered(rig.bob)

            val plain = List(2) { FrameId.new() }
            plain.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()
            val offersWithout = rig.loraOffers.size
            val withoutBytes =
                rig.loraOffers
                    .last()
                    .plaintext.size
            val without = checkNotNull(MessageContentV2.decode(rig.loraOffers.last().plaintext))
            assertEquals("a capable author's tick always carries a mask", 0L, without.rm)

            val read = List(2) { FrameId.new() }
            read.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            rig.manager.readSync.onRead(
                listOf(
                    ReadMarkEntity(messageId = read[0], authorId = rig.bob.nodeId, conversationId = rig.bob.nodeId, readAt = rig.clockNow),
                ),
            )
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            assertEquals("no compact offer of its own", offersWithout, rig.loraOffers.size - offersWithout)
            assertEquals(
                "and no byte",
                withoutBytes,
                rig.loraOffers
                    .last()
                    .plaintext.size,
            )
            val compact = checkNotNull(MessageContentV2.decode(rig.loraOffers.last().plaintext))
            assertEquals(read, compact.acks)
            assertEquals(setOf(read[0]), ReadMask.readIn(compact.acks!!, compact.rm))
            assertEquals(1L, rig.metrics.receipts().readsLoraOffered)
            // The signed tick carried the bit too, and was originated: the read is told, nothing owed rides again.
            assertEquals(1L, rig.metrics.receipts().readsSealed)
            assertTrue(
                rig.manager.readSync
                    .takeRiders(rig.bob.nodeId, Protocol.LOCAL_CAPABILITIES, 12, emptyList())
                    .isEmpty(),
            )
        }

    /**
     * A declined flush (no session the author holds yet) still airs its compact ✓✓ with the read bit — the mask is the
     * offer's own — and tells nothing: no signed frame carried it, so the read stays owed for the signed path.
     */
    @Test
    fun aDeclinedFlushsCompactTickCarriesTheReadBitAndTellsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinLoraDirect(rig.bob)
            val held = List(2) { FrameId.new() }
            held.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            rig.manager.readSync.onRead(
                listOf(
                    ReadMarkEntity(messageId = held[1], authorId = rig.bob.nodeId, conversationId = rig.bob.nodeId, readAt = rig.clockNow),
                ),
            )
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            assertTrue("declined: no signed tick", rig.sentChatFrames().isEmpty())
            val compact = checkNotNull(MessageContentV2.decode(rig.loraOffers.single().plaintext))
            assertEquals(setOf(held[1]), ReadMask.readIn(compact.acks!!, compact.rm))
            assertEquals("a compact bit never tells", 0L, rig.metrics.receipts().readsSealed)
            assertEquals(listOf(held[1]), rig.manager.readSync.takeRiders(rig.bob.nodeId, Protocol.LOCAL_CAPABILITIES, 12, emptyList()))
        }

    /**
     * `readsLoraOffered` counts a compact ✓✓ with a read in it, never a mask alone: past four ids every mask carries its
     * width bit, read or not (ADR 2026-11.z6jw).
     */
    @Test
    fun aWideCompactTickCountsAnOfferOnlyWhenSomethingInItWasRead() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES or Protocol.CAP_LORA_DIRECT)
            rig.answered(rig.bob)

            List(6) { FrameId.new() }.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()
            val unread = checkNotNull(MessageContentV2.decode(rig.loraOffers.last().plaintext))
            assertTrue("a six-id mask is never 0", unread.rm != 0L)
            assertEquals("nothing read, nothing counted", 0L, rig.metrics.receipts().readsLoraOffered)

            val read = List(6) { FrameId.new() }
            read.forEach { rig.manager.dmAcks.hold(rig.bob.nodeId, it) }
            rig.manager.readSync.onRead(
                listOf(
                    ReadMarkEntity(messageId = read[4], authorId = rig.bob.nodeId, conversationId = rig.bob.nodeId, readAt = rig.clockNow),
                ),
            )
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()
            assertEquals("one read, one counted offer", 1L, rig.metrics.receipts().readsLoraOffered)
        }

    /** An author whose pinned profile lacks the bit gets a compact ✓✓ byte-identical to one built before read receipts. */
    @Test
    fun anIncapableAuthorsCompactTickCarriesNoMask() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.bindLora()
            val caps = (Protocol.LOCAL_CAPABILITIES or Protocol.CAP_LORA_DIRECT) and Protocol.CAP_READ_RECEIPTS.inv()
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, caps)
            rig.answered(rig.bob)
            val held = FrameId.new()
            rig.manager.dmAcks.hold(rig.bob.nodeId, held)
            rig.manager.readSync.onRead(
                listOf(ReadMarkEntity(messageId = held, authorId = rig.bob.nodeId, conversationId = rig.bob.nodeId, readAt = rig.clockNow)),
            )
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            val compact = rig.loraOffers.single().plaintext
            assertArrayEquals(
                MessageContentV2.encodeOrNull(MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = held)),
                compact,
            )
        }

    /**
     * ADR 054's piggyback: a DM to a peer that reads inline acks carries the receipts we owe it inside the
     * ciphertext (the only place they can go), and takes them out of the coalescer so no tick follows; a peer
     * whose profile lacks the bit is never sent one and keeps its standalone tick.
     */
    @Test
    fun aDmToAnInlineAckCapablePeerCarriesThePendingAcksAndOneWithoutTheBitDoesNot() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            assertTrue(rig.manager.sendChat("plain", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val bare =
                WireCodec
                    .decodePayload<ChatContent>(rig.sentChatFrames().last().payload)!!
                    .enc!!
                    .ct.size

            // Real-length ids: the size check below is what pins INLINE_ACK_BYTES to the wire.
            rig.manager.dmAcks.hold(rig.bob.nodeId, "in-1".padEnd(22, 'x'))
            rig.manager.dmAcks.hold(rig.bob.nodeId, "in-2".padEnd(22, 'x'))
            assertTrue(rig.manager.sendChat("plain", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val carrying =
                WireCodec
                    .decodePayload<ChatContent>(rig.sentChatFrames().last().payload)!!
                    .enc!!
                    .ct.size
            val grew = carrying - bare
            // Two 22-char ids plus the `acks` key and array header — nothing else in the frame changed.
            assertTrue("the two ids ride inside the ciphertext (+$grew B)", grew in 2 * INLINE_ACK_BYTES..2 * INLINE_ACK_BYTES + 12)
            assertTrue(
                "taken out of the coalescer — no standalone tick will follow",
                rig.manager.dmAcks
                    .pending(rig.bob.nodeId)
                    .isEmpty(),
            )
            assertEquals(2L, rig.metrics.receipts().receiptsCoalesced)

            val carol = party()
            rig.pinWithCaps(carol, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_INLINE_ACK.inv())
            rig.manager.dmAcks.hold(carol.nodeId, "c-1")
            assertTrue(rig.manager.sendChat("plain", recipientId = carol.nodeId))
            advanceUntilIdle()
            assertEquals(listOf("c-1"), rig.manager.dmAcks.pending(carol.nodeId))
            assertEquals(2L, rig.metrics.receipts().receiptsCoalesced)
        }

    /**
     * ADR 2026-09.aa27: a room tick waiting for a ride takes the inline-ack slots a DM ack leaves free, and
     * the coalesced `CTL_RECEIPT` carries whatever is still waiting. Both frames are ones this device was
     * sending to that author anyway, so the tick crosses for no frame and no custody row of its own.
     */
    @Test
    fun aRoomTickWaitingForARideTakesTheSlotsADmAckLeaves() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.manager.dmAcks.hold(rig.bob.nodeId, "dm-1")
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf("room-1", "room-2"))

            assertTrue(rig.manager.sendChat("plain", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            assertEquals("the DM ack rode", 1L, rig.metrics.receipts().receiptsCoalesced)
            assertEquals("and the room ticks filled the rest of the slots", 2L, rig.metrics.receipts().receiptsRidden)
            assertEquals("nothing left waiting for a carrier", 0, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    @Test
    fun theCoalescedTickCarriesTheRoomTicksWaitingForTheSameAuthor() =
        runTest(UnconfinedTestDispatcher()) {
            // The field case (Pixel 8, 2026-09-05): two room ticks owed since 19:08 and a DM ack flushing at
            // 19:11 toward the same absent author. One frame, already sealed to them and already custodied.
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)
            rig.manager.dmAcks.hold(rig.bob.nodeId, "dm-1")
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf("room-1", "room-2"))
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            assertEquals("one originated tick, not three", 1, rig.sentChatFrames().size)
            assertEquals(1L, rig.metrics.receipts().receiptsCustodied)
            assertEquals(2L, rig.metrics.receipts().receiptsRidden)
            assertEquals(0, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    @Test
    fun aCoalescedTickNeverCarriesMoreRidersThanTheLoraHopFits() =
        runTest(UnconfinedTestDispatcher()) {
            // The coalesced tick is built for the 3-packet LoRa hop, which `MAX_LORA_TICK_ACKS` sizes at
            // twelve ids in all; aa27 let up to 64 riders onto it (ADR 2026-09.y5f3 caps the riders).
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)
            repeat(DmAckCoalescer.MAX_LORA_TICK_ACKS) { rig.manager.dmAcks.hold(rig.bob.nodeId, "dm-$it") }
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, List(5) { "room-$it" })
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            assertEquals(1, rig.sentChatFrames().size)
            assertEquals("no room left on a full LoRa tick", 0L, rig.metrics.receipts().receiptsRidden)
            assertEquals("the riders wait for the next carrier", 5, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    @Test
    fun theGroupBatchTickCarriesTheRoomTicksWaitingForTheSameAuthor() =
        runTest(UnconfinedTestDispatcher()) {
            // The third carrier (ADR 2026-09.y5f3): an escalated group tick is a frame already sealed and
            // custodied toward the author, so the room ticks parked for them ride it too.
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf("room-1"))
            rig.manager.ackSync.owe("group-1", rig.bob.nodeId, escalatable = true)
            rig.clockNow += AckSync.TICK_BATCH_DEBOUNCE_MS + 1
            rig.manager.ackSync.retryPending()
            advanceUntilIdle()

            assertEquals("one originated tick", 1, rig.sentChatFrames().size)
            assertEquals(1L, rig.metrics.receipts().receiptsCustodied)
            assertEquals(1L, rig.metrics.receipts().receiptsRidden)
            assertEquals(0, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    @Test
    fun theRideDeadlineSendsATickOverTheFastPlaneToAReachableAuthor() =
        runTest(UnconfinedTestDispatcher()) {
            // The field day's missing send (ADR 2026-09.y5f3): bob is heard over the board and nowhere else,
            // nothing rode, and the deadline puts one sealed `relay = false` tick on the targeted path.
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.transport.sighted.value = setOf(Peer(rig.bob.nodeId))
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf("room-1", "room-2"))
            rig.clockNow += AckSync.RIDE_HOLD_MS + 1
            rig.manager.ackSync.retryPending()
            advanceUntilIdle()

            val (wire, to) = rig.transport.fastSends.single()
            assertEquals(rig.bob.nodeId, to.nodeId)
            assertFalse("point-to-point, never custodied", wire.relay)
            assertEquals(FrameType.CHAT, WireCodec.decodeEnvelope(wire.signed)!!.type)
            assertEquals("nothing originated into custody", 0, rig.sentChatFrames().size)
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(0, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    @Test
    fun theRideDeadlineKeepsHoldingWhenTheAuthorIsNowhere() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf("room-1"))
            rig.clockNow += AckSync.RIDE_HOLD_MS + 1
            rig.manager.ackSync.retryPending()
            advanceUntilIdle()

            assertTrue(rig.transport.fastSends.isEmpty())
            assertEquals("no chain key spent on nobody", 0L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    @Test
    fun aNewSightingOfTheAuthorFlushesADueRideAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.manager.start() // watchReachable is the session's; it is what turns a sighting into onReachable
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf("room-1"))
            rig.clockNow += AckSync.RIDE_HOLD_MS + 1
            rig.manager.ackSync.retryPending()
            advanceUntilIdle()
            assertTrue("nowhere to send it yet", rig.transport.fastSends.isEmpty())

            rig.transport.sighted.value = setOf(Peer(rig.bob.nodeId)) // the board hears bob
            rig.await(1) { rig.transport.fastSends.size }

            assertEquals("the sighting is the event the hold was waiting for", 1, rig.transport.fastSends.size)
            assertEquals(0, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    /** A seal that falls back to v1 cannot carry inline acks (a v1 reader never looks): they go back to the coalescer. */
    @Test
    fun aV1FallbackGivesTheInlineAcksBack() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            // Capability bits without a pinned prekey: the seal falls back to v1 (the AND-gate case).
            coEvery { rig.peers.find(rig.bob.nodeId) } returns
                PeerEntity(
                    nodeId = rig.bob.nodeId,
                    pubKey = rig.bob.bundle.encoded,
                    capabilities = Protocol.LOCAL_CAPABILITIES,
                    updatedAt = 1L,
                )
            rig.manager.dmAcks.hold(rig.bob.nodeId, "in-1")

            assertTrue(rig.manager.sendChat("careful", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(1, enc.v)
            assertEquals("given back for the standalone tick", listOf("in-1"), rig.manager.dmAcks.pending(rig.bob.nodeId))
            assertEquals(0L, rig.metrics.receipts().receiptsCoalesced)
        }

    @Test
    fun aDmToARatchetCapablePeerSealsV2() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)

            assertTrue(rig.manager.sendChat("fs hello", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val content = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!
            val enc = content.enc!!
            assertEquals(EncEnvelope.VERSION_RATCHET, enc.v)
            assertTrue(enc.keys.isEmpty())
            val header = enc.r!!
            assertEquals(1, header.se)
            assertEquals(0, header.pe)
            assertNotNull("the first frame carries the X3DH init", header.init)
            assertEquals(1, header.init!!.pkid)
            assertFalse("the stored row is not pendingKey", rig.saved.single().pendingKey)
            assertEquals(1L, rig.metrics.seals().dmSealedV2)

            // A second DM continues the chain in the same epoch, init still attached (unconfirmed).
            assertTrue(rig.manager.sendChat("again", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val second = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().last().payload)!!.enc!!.r!!
            assertEquals(1, second.se)
            assertEquals(1, second.n)
            assertNotNull(second.init)
        }

    /** ADR 059: a peer whose pinned profile carries `CAP_CRYPTO_V3` gets the compact scheme — still signed, still custodied. */
    @Test
    fun aDmToACryptoV3PeerSealsV3() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinCryptoV3(rig.bob, RatchetCrypto.generateKeyPair().pub)

            assertTrue(rig.manager.sendChat("fs hello", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val (wire, _) = rig.transport.sent.single()
            assertEquals("a flooded DM keeps its signature", 64, wire.sig.size)
            assertTrue(wire.relay)
            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(EncEnvelope.VERSION_DM_V3, enc.v)
            assertEquals("the nonce is derived, the field rides empty", 0, enc.nonce.size)
            assertTrue(enc.keys.isEmpty())
            assertNotNull(enc.r)
            assertEquals(1L, rig.metrics.seals().dmSealedV3)
            assertEquals("v3 is still a ratchet seal", 1L, rig.metrics.seals().dmSealedV2)

            // Inline acks ride the v3 arm too, and are taken out of the coalescer like on v2.
            rig.manager.dmAcks.hold(rig.bob.nodeId, FrameId.new())
            assertTrue(rig.manager.sendChat("reply", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            assertTrue(
                rig.manager.dmAcks
                    .pending(rig.bob.nodeId)
                    .isEmpty(),
            )
            assertEquals(1L, rig.metrics.receipts().receiptsCoalesced)
        }

    /** ADR 059: the coalesced LoRa tick toward a v3 author is v3 but ORIGINATED — flooded, custodied, and therefore signed. */
    @Test
    fun theCoalescedTickToAV3AuthorIsV3AndStillSigned() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinCryptoV3(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)
            rig.manager.dmAcks.hold(rig.bob.nodeId, FrameId.new())
            rig.manager.dmAcks.hold(rig.bob.nodeId, FrameId.new())
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            val (wire, _) = rig.transport.sent.single()
            assertEquals(64, wire.sig.size)
            assertTrue(wire.relay)
            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(EncEnvelope.VERSION_DM_V3, enc.v)
            assertEquals(0, enc.nonce.size)
            assertEquals(1L, rig.metrics.receipts().receiptsCustodied)
            assertEquals(0L, rig.metrics.receipts().ticksUnsigned)
        }

    /** A tick acking an id the compact codec cannot carry falls back to v2 — and a v2 tick is never unsigned. */
    @Test
    fun aTickAckingANonCanonicalIdToAV3AuthorFallsBackToV2() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinCryptoV3(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)
            rig.manager.dmAcks.hold(rig.bob.nodeId, "not-a-frame-id")
            rig.clockNow += DmAckCoalescer.HOLD_MS
            rig.manager.dmAcks.flushDue()
            advanceUntilIdle()

            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(EncEnvelope.VERSION_RATCHET, enc.v)
            assertEquals(12, enc.nonce.size)
            assertEquals(0L, rig.metrics.seals().dmSealedV3)
        }

    @Test
    fun aDmToAPeerWithoutTheCapabilityStaysV1() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob) // pinned key, no capabilities, no prekey — a pre-ratchet build

            assertTrue(rig.manager.sendChat("legacy", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(1, enc.v)
            assertNull(enc.r)
            assertTrue(enc.keys.isNotEmpty())
            assertEquals(0L, rig.metrics.seals().dmSealedV2)
        }

    @Test
    fun aCapableClaimWithoutAPrekeyFallsBackToV1AndCounts() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            // Capability bit without a pinned prekey — the stale/partial case the AND-gate exists for.
            coEvery { rig.peers.find(rig.bob.nodeId) } returns
                PeerEntity(
                    nodeId = rig.bob.nodeId,
                    pubKey = rig.bob.bundle.encoded,
                    capabilities = Protocol.LOCAL_CAPABILITIES,
                    updatedAt = 1L,
                )

            assertTrue(rig.manager.sendChat("careful", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(1, enc.v)
            assertEquals(1L, rig.metrics.seals().dmSealedV1Fallback)
        }

    // --- #172: a pinned key X25519 refuses is "cannot seal", never a throw ---

    /** 32 zero bytes: a point a peer can sign as its prekey (the signature verifies) and every X25519 DH refuses. */
    private val lowOrderPoint = ByteArray(RatchetCrypto.KEY_BYTES)

    @Test
    fun aDmToALowOrderPrekeyFallsBackToV1AndCounts() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, lowOrderPoint)

            assertTrue(rig.manager.sendChat("hello", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(1, enc.v)
            assertTrue(enc.keys.isNotEmpty())
            assertFalse(rig.saved.single().pendingKey)
            assertEquals(1L, rig.metrics.seals().dmSealedV1Fallback)
            assertEquals(0L, rig.metrics.seals().dmSealedV2)
        }

    @Test
    fun aRoomTickHeldForALowOrderPrekeysAuthorGoesAsTheCleartextReceiptOverTheLink() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, lowOrderPoint)
            rig.manager.ackSync.giveBackRiding(rig.bob.nodeId, listOf("room-1"))
            val bob = Peer(rig.bob.nodeId)
            rig.transport.nearby.value = setOf(bob)

            rig.manager.ackSync.onNeighborAdded(bob)
            advanceUntilIdle()

            val receipt =
                rig.transport.sent
                    .single { (_, to) -> to == bob }
                    .first
            assertEquals(FrameType.RECEIPT, WireCodec.decodeEnvelope(receipt.signed)?.type)
            assertEquals(1L, rig.metrics.receipts().receiptsSealedFallback)
            assertEquals(0, rig.manager.ackSync.ridingFor(rig.bob.nodeId))
        }

    // --- quiet ticks (ADR 2026-12.ajfq, #377) ---

    /**
     * Bob's opening DM makes this phone a responder that has never sealed ([LinkPair.confirm]); [setup] then sets what the
     * user has accepted or blocked, and a room tick owed to Bob rides to him when his link comes up. Returns the frame
     * type that went to Bob — `chat` when it sealed, `receipt` when it went as the cleartext receipt.
     */
    private suspend fun TestScope.roomTickOverTheLink(
        pair: LinkPair,
        setup: suspend () -> Unit = {},
    ): String? {
        pair.pinBob()
        pair.confirm()
        setup()
        val bob = Peer(pair.bob)
        pair.manager.ackSync.giveBackRiding(pair.bob, listOf("room-1"))
        pair.rig.transport.nearby.value = setOf(bob)
        pair.manager.ackSync.onNeighborAdded(bob)
        advanceUntilIdle()
        val wire =
            pair.rig.transport.sent
                .single { (_, to) -> to == bob }
                .first
        return WireCodec.decodeEnvelope(wire.signed)?.type
    }

    private suspend fun LinkPair.sendEpoch(): Int = checkNotNull(ratchet.sessionFor(bob)).sendEpoch

    /**
     * The issue's case: a room tick to a quiet author — a responder row never sealed on, the author not accepted — goes
     * as the cleartext receipt, so the author's intro is neither answered nor confirmed: nothing on the row moves.
     */
    @Test
    fun aRoomTickToAQuietUnacceptedAuthorGoesAsTheCleartextReceiptAndSealsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            assertEquals(FrameType.RECEIPT, roomTickOverTheLink(pair))
            assertEquals("nothing sealed on the row", 0, pair.sendEpoch())
            assertEquals(
                1L,
                pair.rig.metrics
                    .receipts()
                    .receiptsQuiet,
            )
            assertEquals(
                "not a failed seal",
                0L,
                pair.rig.metrics
                    .receipts()
                    .receiptsSealedFallback,
            )
            assertEquals(0, pair.manager.ackSync.ridingFor(pair.bob))
            pair.close()
        }

    /** The author's DM accepted: the answer gate would answer, so the tick seals as before. */
    @Test
    fun aRoomTickToAnAcceptedAuthorSeals() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val type =
                roomTickOverTheLink(pair) {
                    coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(pair.bob))
                }
            assertEquals(FrameType.CHAT, type)
            assertTrue(pair.sendEpoch() > 0)
            assertEquals(
                0L,
                pair.rig.metrics
                    .receipts()
                    .receiptsQuiet,
            )
            pair.close()
        }

    /** A co-member of an active group the user accepted counts (the gate's group clause); a request group does not. */
    @Test
    fun aRoomTickToACoMemberOfAnAcceptedGroupSealsAndOfARequestGroupGoesClear() =
        runTest(UnconfinedTestDispatcher()) {
            fun shared(
                pair: LinkPair,
                groupId: String,
            ) = GroupEntity(
                groupId = groupId,
                name = "G",
                members = GroupMembersStore.encode(listOf(pair.me, pair.bob)),
                createdBy = pair.bob,
                createdAt = 0L,
            )

            val accepted = LinkPair(Rig(backgroundScope))
            val sealed =
                roomTickOverTheLink(accepted) {
                    coEvery { accepted.rig.groups.active() } returns listOf(shared(accepted, "g-accepted"))
                    coEvery { accepted.rig.settings.acceptedConversations } returns MutableStateFlow(setOf("g-accepted"))
                }
            assertEquals(FrameType.CHAT, sealed)
            accepted.close()

            val request = LinkPair(Rig(backgroundScope))
            val clear =
                roomTickOverTheLink(request) {
                    coEvery { request.rig.groups.active() } returns listOf(shared(request, "g-request"))
                }
            assertEquals(FrameType.RECEIPT, clear)
            assertEquals(0, request.sendEpoch())
            request.close()
        }

    /**
     * A block plays no part (ADR 010): a blocked author never accepted gets the clear tick any quiet author gets, and an
     * accepted author then blocked still gets a sealed one, so blocking never shows in how a tick goes.
     */
    @Test
    fun aBlockNeverChangesWhetherATickSeals() =
        runTest(UnconfinedTestDispatcher()) {
            val never = LinkPair(Rig(backgroundScope))
            val clear =
                roomTickOverTheLink(never) {
                    coEvery { never.rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(never.bob))
                }
            assertEquals(FrameType.RECEIPT, clear)
            never.close()

            val then = LinkPair(Rig(backgroundScope))
            val sealed =
                roomTickOverTheLink(then) {
                    coEvery { then.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(then.bob))
                    coEvery { then.rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(then.bob))
                }
            assertEquals(FrameType.CHAT, sealed)
            then.close()
        }

    // --- ack on accept (ADR 2026-12.ajfq, contract revision 6) ---

    /** A group of this phone and Bob, held, with Bob's seeds for [epochs] adopted: what a quiet member holds unacked. */
    private suspend fun LinkPair.groupWithBobsSeeds(vararg epochs: Int): String {
        // The accept now answers Bob's held init first (#387), which reads the own-profile settings: live, not a relaxed
        // mock's empty flow. It stubs the accepted set too, so the callers set theirs after.
        rig.stubProfileState(MutableStateFlow(0L))
        val gid = Conversations.groupIdFor(listOf(me, bob))
        val row =
            GroupEntity(groupId = gid, name = "G", members = GroupMembersStore.encode(listOf(me, bob)), createdBy = bob, createdAt = 0L)
        coEvery { rig.groups.find(gid) } returns row
        coEvery { rig.groups.active() } returns listOf(row)
        for (e in epochs) rig.groupRatchet.adoptSeeds(gid, bob, listOf(GroupSeed(e, ByteArray(32) { e.toByte() }, e.toLong())), rig.now)
        return gid
    }

    /** Every v2 ctl DM this phone sealed to Bob, as Bob opens them (a v3 frame, our own DM, reads as nothing here). */
    private suspend fun LinkPair.ctlsToBob(): List<MessageContent> =
        rig.sentChatFrames().filter { it.recipientId == bob }.mapNotNull { env ->
            val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(env.payload)?.enc)
            if (enc.v != EncEnvelope.VERSION_RATCHET) return@mapNotNull null
            val aad = MessageCrypto.header(env.id, me, env.sentAt, bob)
            val opened = bobSide.peekOpen(bob, me, myIk.pub, checkNotNull(enc.r), enc.nonce, enc.ct, aad, rig.now)
            (opened as? RatchetEngine.OpenOutcome.Opened)?.let { runCatching { MessageContent.decode(it.plaintext) }.getOrNull() }
        }

    /** The epochs of every `CTL_GROUP_KEY_ACK` this phone sealed to Bob, as Bob opens them. */
    private suspend fun LinkPair.acksToBob(): List<Int?> =
        ctlsToBob().filter { it.ctl == MessageContent.CTL_GROUP_KEY_ACK }.map { it.gk?.ackEpoch }

    /** How many `CTL_GROUP_KEY` seed DMs this phone sealed to Bob. */
    private suspend fun LinkPair.seedsToBob(): Int = ctlsToBob().count { it.ctl == MessageContent.CTL_GROUP_KEY }

    /** Mints this phone's own chain in [gid] (a seal of ours there), so a seed is owed to Bob that the outbox lacks. */
    private suspend fun LinkPair.mintOurSeed(gid: String) {
        val sealed = rig.groupRatchet.sealGroup(gid, me, "ours".toByteArray(), ByteArray(0), rig.now) { listOf(me, bob) }
        assertNotNull((sealed as GroupRatchetSessions.GroupSeal.Sealed).minted)
    }

    /**
     * Accepting a group acks, once, each member's newest adopted seed, through the quiet gate: still a request, it is held
     * (counted, nothing sealed); accepted, one ack names the newest epoch, and a second pass sends the same epoch again,
     * which is a no-op at the sender.
     */
    @Test
    fun acceptingAGroupAcksEachMembersNewestAdoptedSeedThroughTheGate() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(1, 3, 2)

            pair.manager.ackSeedsOnGroupAccept(gid, pair.me)
            assertEquals("held while a request", emptyList<Int?>(), pair.acksToBob())
            assertEquals(0, pair.sendEpoch())
            assertTrue(
                pair.rig.metrics
                    .groups()
                    .groupSeedAcksHeld >= 1,
            )

            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(gid))
            pair.manager.ackSeedsOnGroupAccept(gid, pair.me)
            assertEquals("one ack, the newest epoch", listOf<Int?>(3), pair.acksToBob())
            pair.close()
        }

    /**
     * Contract revision 8: the ack names the newest MINT, greatest `(mintedAt, epoch)`, never the highest epoch number. Bob
     * wiped and re-minted from epoch 1 while his old era's epochs 5 and 6 still drain here: acking 6 would mark epochs he
     * re-mints later as acked, and he would never send them.
     */
    @Test
    fun acceptingAGroupAcksAReMintedSendersNewMintNotItsDrainingHigherEpoch() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds()
            for ((epoch, mintedAt) in listOf(5 to 100L, 6 to 200L, 1 to 300L)) {
                pair.rig.groupRatchet.adoptSeeds(
                    gid,
                    pair.bob,
                    listOf(GroupSeed(epoch, ByteArray(32) { epoch.toByte() }, mintedAt)),
                    pair.rig.now,
                )
            }
            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(gid))
            pair.manager.ackSeedsOnGroupAccept(gid, pair.me)
            assertEquals("the new mint's epoch", listOf<Int?>(1), pair.acksToBob())
            pair.close()
        }

    /**
     * Contract revision 7: after the accept's ack, what this phone held toward the member while quiet goes at once: here its
     * own seed, which the quiet gate held when the group was still a request.
     */
    @Test
    fun acceptingAGroupFlushesTheSeedHeldTowardTheMember() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(1)
            pair.mintOurSeed(gid)

            pair.manager.ackSeedsOnGroupAccept(gid, pair.me)
            assertEquals("held while a request", 0, pair.seedsToBob())
            assertTrue(
                pair.rig.metrics
                    .groups()
                    .groupSeedSendsHeld >= 1,
            )

            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(gid))
            pair.manager.ackSeedsOnGroupAccept(gid, pair.me)
            assertEquals(listOf<Int?>(1), pair.acksToBob())
            assertEquals("our seed went with it", 1, pair.seedsToBob())
            pair.close()
        }

    /**
     * Contract revision 7: accepting the member's DM flushes the seed held toward them, and acks nothing — a blocked member
     * too (review round 1): seeds go to a blocked member (ADR 010), so a block must not move their timing.
     */
    private suspend fun TestScope.aDmAcceptFlushesTheHeldSeed(blocked: Boolean) {
        val pair = LinkPair(Rig(backgroundScope))
        pair.pinBob()
        pair.confirm()
        val gid = pair.groupWithBobsSeeds(1)
        pair.mintOurSeed(gid)
        val accepted = MutableStateFlow(emptySet<String>())
        pair.rig.stubProfileState(MutableStateFlow(0L))
        coEvery { pair.rig.groups.observeGroups() } returns flowOf(emptyList())
        coEvery { pair.rig.settings.acceptedConversations } returns accepted
        if (blocked) coEvery { pair.rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(pair.bob))
        pair.manager.start()
        // The watcher's own first pass, never a sibling collector's: a write before it would be its first snapshot.
        pair.rig.await(1) {
            pair.rig.metrics
                .keys()
                .acceptancePasses
                .toInt()
        }

        accepted.value = setOf(pair.bob)
        // The accept's whole pass, flush and the group-ack step after it, before the negative read below.
        pair.rig.await(2) {
            pair.rig.metrics
                .keys()
                .acceptancePasses
                .toInt()
        }
        assertTrue("the held seed went", pair.seedsToBob() >= 1)
        assertEquals("a DM accept acks nothing", emptyList<Int?>(), pair.acksToBob())
        pair.manager.stop()
        pair.close()
    }

    @Test
    fun acceptingAMembersDmFlushesTheHeldSeedAndAcksNothing() =
        runTest(UnconfinedTestDispatcher()) {
            aDmAcceptFlushesTheHeldSeed(blocked = false)
        }

    @Test
    fun acceptingABlockedMembersDmFlushesTheHeldSeedAllTheSame() =
        runTest(UnconfinedTestDispatcher()) {
            aDmAcceptFlushesTheHeldSeed(blocked = true)
        }

    /**
     * Review round 1: one flush toward a member reads acceptance once for all its groups, however many hold a seed for
     * them: two groups held toward a quiet Bob cost one acceptance snapshot (one read of the accepted set and of the
     * verified ids), and both sends are held.
     */
    @Test
    fun oneFlushReadsAcceptanceOnceForAllItsGroups() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val g1 = Conversations.groupIdFor(listOf(pair.me, pair.bob, "carol-node"))
            val g2 = Conversations.groupIdFor(listOf(pair.me, pair.bob, "dave-node"))
            val rows =
                listOf(g1 to "carol-node", g2 to "dave-node").map { (gid, third) ->
                    GroupEntity(gid, "G", GroupMembersStore.encode(listOf(pair.me, pair.bob, third)), pair.bob, 0L)
                }
            coEvery { pair.rig.groups.active() } returns rows
            rows.forEach { row ->
                coEvery { pair.rig.groups.find(row.groupId) } returns row
                val sealed =
                    pair.rig.groupRatchet.sealGroup(
                        row.groupId,
                        pair.me,
                        "ours".toByteArray(),
                        ByteArray(0),
                        pair.rig.now,
                    ) { listOf(pair.bob) }
                assertNotNull((sealed as GroupRatchetSessions.GroupSeal.Sealed).minted)
            }

            pair.manager.flushPendingGroupKeysFor(pair.bob)
            assertEquals(
                "both held",
                2L,
                pair.rig.metrics
                    .groups()
                    .groupSeedSendsHeld,
            )
            coVerify(exactly = 1) { pair.rig.peers.verifiedNodeIds() }
            assertEquals(0, pair.seedsToBob())
            pair.close()
        }

    /** Contract revision 7: the first DM the user writes to someone whose request stands flushes the seed held toward them. */
    @Test
    fun theFirstDmToARequesterFlushesTheHeldSeed() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(1)
            pair.mintOurSeed(gid)
            pair.rig.contactRequests.record(pair.bob, ByteArray(32) { 9 }, pair.rig.now)

            assertTrue(pair.manager.sendChat("hi bob", recipientId = pair.bob))
            advanceUntilIdle()
            assertEquals(1, pair.seedsToBob())
            assertEquals(emptyList<Int?>(), pair.acksToBob())
            pair.close()
        }

    /** The trigger is a group newly in the accepted set: never a DM accept, never an unchanged set. */
    @Test
    fun onlyAGroupNewlyAcceptedTriggersTheAcks() {
        val g = Conversations.groupIdFor(listOf("me", "bob"))
        assertEquals(setOf(g), newlyAcceptedGroups(setOf("carol"), setOf("carol", g)))
        assertEquals("a DM accept", emptySet<String>(), newlyAcceptedGroups(emptySet(), setOf("bob")))
        assertEquals("already accepted", emptySet<String>(), newlyAcceptedGroups(setOf(g), setOf(g, "bob")))
    }

    /**
     * #387: the watcher's group trigger is the answer gate's group rule, read over the same inputs. An explicit accept, a
     * post by a contact (accepted or verified), and our own write accept a group; a stranger's post alone does not, until
     * the stranger's DM is accepted; a group not held (left, or never pinned) never counts. Each answer equals
     * [AcceptanceSnapshot.isAccepted] over the same reads, so the trigger is never wider than the gate.
     */
    @Test
    fun theAcceptedGroupsAreTheAnswerGatesGroupRuleOverEveryWayAGroupIsAccepted() =
        runTest {
            fun gid(third: String) = Conversations.groupIdFor(listOf("me", "bob", third))
            val explicit = gid("x1")
            val byContactsPost = gid("x2")
            val byVerifiedsPost = gid("x3")
            val byOurWrite = gid("x4")
            val byStrangersPost = gid("x5")
            val accepted = setOf(explicit, "carol")
            val verified = setOf("vic")
            val authored = setOf(byOurWrite)
            val senders =
                mapOf(byContactsPost to setOf("carol"), byVerifiedsPost to setOf("vic"), byStrangersPost to setOf("stranger"))
            val active = listOf(explicit, byContactsPost, byVerifiedsPost, byOurWrite, byStrangersPost)

            val groups = acceptedGroupsOf(active, accepted, verified, authored, senders)
            assertEquals(setOf(explicit, byContactsPost, byVerifiedsPost, byOurWrite), groups)
            val gate = AcceptanceSnapshot({ accepted }, { verified }, { authored }, { senders[it].orEmpty() })
            for (g in active) assertEquals("the gate's own answer for $g", gate.isAccepted(g), g in groups)

            assertEquals(
                "a group not held is never one",
                emptySet<String>(),
                acceptedGroupsOf(emptyList(), accepted, verified, authored, senders),
            )
            assertEquals(
                "accepting the stranger's DM accepts the group they posted in",
                setOf(byStrangersPost),
                newlyAcceptedGroups(groups, acceptedGroupsOf(active, accepted + "stranger", verified, authored, senders)),
            )
        }

    /** A group of this phone, Bob and Carol, held, with Bob's session the unanswered responder row his init left. */
    private suspend fun LinkPair.trioWithBobsInitOpened(carol: String): GroupEntity {
        // First: it stubs the accepted set too, which Carol's contact standing below replaces.
        rig.stubProfileState(MutableStateFlow(0L))
        pinBob()
        confirm()
        val gid = Conversations.groupIdFor(listOf(me, bob, carol))
        val row = GroupEntity(gid, "G", GroupMembersStore.encode(listOf(me, bob, carol)), carol, 0L)
        coEvery { rig.groups.find(gid) } returns row
        coEvery { rig.groups.active() } returns listOf(row)
        coEvery { rig.groups.observeGroups() } returns flowOf(listOf(row))
        // Carol is a contact: her post in the group accepts it (the Message Requests rule), and Bob is a stranger.
        coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(carol))
        return row
    }

    private fun LinkPair.introsAnswered(): Long = rig.metrics.keys().introsAnswered

    /**
     * #387, the issue's case: Bob's init opened while the group was a request, so his answer was held. A contact's post then
     * accepts the group through its sender, which moves none of the accepted, verified or blocked sets: the watcher sees the
     * group's acceptance itself, and the group's accept answers Bob at once rather than at his next seal.
     */
    @Test
    fun aGroupAcceptedByAContactsPostAnswersAMembersHeldInit() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val carol = "carol-node"
            val row = pair.trioWithBobsInitOpened(carol)
            val senders = MutableStateFlow(emptyMap<String, Set<String>>())
            coEvery { pair.rig.messages.observeGroupSenders(any()) } returns senders
            pair.manager.start()
            pair.rig.await(1) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            assertEquals("a request answers nothing", 0L, pair.introsAnswered())

            coEvery { pair.rig.messages.sendersIn(row.groupId) } returns listOf(carol)
            senders.value = mapOf(row.groupId to setOf(carol))
            awaitTrue("the contact's post accepting the group answered Bob's held init") { pair.introsAnswered() >= 1 }
            assertEquals(1L, pair.introsAnswered())
            assertTrue("the answer is sealed on Bob's row", pair.sendEpoch() > 0)
            pair.manager.stop()
            pair.close()
        }

    /**
     * #387's guard: an explicit group accept answers a member's held init too, though nothing else is due toward them (no
     * root held to gossip, no seed of ours), so it never rides on a root gossip happening to be owed.
     */
    @Test
    fun anExplicitGroupAcceptAnswersAMembersHeldInitWithNothingElseDue() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val row = pair.trioWithBobsInitOpened("carol-node")
            pair.manager.ackSeedsOnGroupAccept(row.groupId, pair.me)
            assertEquals("still a request: the gate holds it", 0L, pair.introsAnswered())

            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(row.groupId))
            pair.manager.ackSeedsOnGroupAccept(row.groupId, pair.me)
            assertEquals(1L, pair.introsAnswered())
            assertEquals("nothing else was due", 0, pair.seedsToBob())
            pair.close()
        }

    /**
     * #387: an accept that is not the user's Accept of the group (a contact's post, our own write, a row pinned into a group
     * already accepted) acks and flushes only a member whose row we have never sealed on, the one case where we were quiet
     * toward them. Bob's row is never sealed: his seed is acked once, after the answer, and our own seed held toward him
     * goes. A second such accept finds the row sealed and sends nothing, where the user's own Accept still acks every member,
     * duplicate included, as ADR 2026-12.ajfq's revision 6 does: a contact's new group would otherwise cost every member a
     * second sealed ack per sender, and a creator a second seed copy per member.
     */
    @Test
    fun anAcceptOtherThanTheUsersAcksAndFlushesOnlyAMemberWhoseRowWasNeverSealed() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(2)
            pair.mintOurSeed(gid)
            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(gid))

            pair.manager.ackSeedsOnGroupAccept(gid, pair.me, ackEvery = false, pair.manager.neverSealedMembersOf(setOf(gid), pair.me))
            assertEquals("the held ack, after the answer", listOf<Int?>(2), pair.acksToBob())
            assertEquals(1L, pair.introsAnswered())
            assertEquals("our held seed went", 1, pair.seedsToBob())

            pair.manager.ackSeedsOnGroupAccept(gid, pair.me, ackEvery = false, pair.manager.neverSealedMembersOf(setOf(gid), pair.me))
            assertEquals("a row sealed on: its ack may have gone, none again", listOf<Int?>(2), pair.acksToBob())
            assertEquals(1, pair.seedsToBob())

            pair.manager.ackSeedsOnGroupAccept(gid, pair.me, ackEvery = true)
            assertEquals("the user's Accept acks every member", listOf<Int?>(2, 2), pair.acksToBob())
            pair.close()
        }

    /** The pipeline of [LinkPair]'s manager, whose [InboundPipeline.ackGroupSeed] the race below drives by hand. */
    private val LinkPair.pipeline: InboundPipeline
        get() =
            MeshManager::class.java
                .getDeclaredField("pipeline")
                .apply { isAccessible = true }
                .get(manager) as InboundPipeline

    /**
     * The never-sealed set an accept other than the user's reads before its pass seals, read here on the test thread so the
     * pass's start cannot fall after a seal the test makes; Bob must be in it.
     */
    private suspend fun LinkPair.quietMembers(gid: String): Set<String> =
        manager.neverSealedMembersOf(setOf(gid), me).also { assertTrue("bob's row never sealed on", bob in it) }

    /**
     * An accept other than the user's, as the watcher runs it, over [quiet] ([quietMembers]), started undispatched so it
     * runs to its wait on the ledger before the test goes on.
     */
    private fun TestScope.acceptByAnotherWay(
        pair: LinkPair,
        gid: String,
        quiet: Set<String>,
    ) = async(start = CoroutineStart.UNDISPATCHED) { pair.manager.ackSeedsOnGroupAccept(gid, pair.me, ackEvery = false, quiet) }

    /**
     * #387's regression, order (a): Bob's re-sent seed is in the pipeline, whose gate read quiet just before another
     * trigger accepted the group. The pass waits on its ticket rather than act, and on the held ack (`Quiet`) acks once:
     * a pending seed never by itself suppresses the pass's ack.
     */
    @Test
    fun thePassWaitsOnASeedInFlightAndAcksOnceWhenItsAckWasHeld() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(2)
            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(gid))
            val inFlight = pair.manager.seedAcks.begin(gid, pair.bob)

            val pass = acceptByAnotherWay(pair, gid, pair.quietMembers(gid))
            assertFalse("the pass waits for the seed in flight", pass.isCompleted)
            assertEquals(emptyList<Int?>(), pair.acksToBob())

            inFlight.settle(SeedAckLedger.Outcome.Quiet)
            pass.await()
            assertEquals("exactly one ack, the pass's", listOf<Int?>(2), pair.acksToBob())
            pair.close()
        }

    /**
     * #387's regression, order (b), `CustodyLabTest`'s card-only contact: the seed's own write accepts the group, so the
     * pass and the pipeline's post-commit ack, its gate now open, both want the same epoch. Whichever runs first, exactly
     * one ack is sealed, the pipeline's, and the pass still flushes. Before, the pass read Bob as never sealed and acked too.
     */
    @Test
    fun theSeedWhoseCommitAcceptsTheGroupIsAckedOnceInEitherOrder() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(2)
            pair.mintOurSeed(gid)
            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(gid))

            // The pass first: it reads Bob as never sealed, then waits on the ticket the seed took before its commit.
            val first = pair.manager.seedAcks.begin(gid, pair.bob)
            val pass = acceptByAnotherWay(pair, gid, pair.quietMembers(gid))
            assertFalse(pass.isCompleted)
            pair.pipeline.ackGroupSeed(pair.bob, gid, 2, pair.me, pair.rig.now) { first.settle(it) }
            pass.await()
            assertEquals("the pipeline's ack alone", listOf<Int?>(2), pair.acksToBob())
            assertEquals("the flush is not the ledger's to gate", 1, pair.seedsToBob())

            // The pipeline first, then the user's own Accept: its ack is left to the pipeline's too.
            val second = pair.manager.seedAcks.begin(gid, pair.bob)
            pair.pipeline.ackGroupSeed(pair.bob, gid, 2, pair.me, pair.rig.now) { second.settle(it) }
            pair.manager.ackSeedsOnGroupAccept(gid, pair.me, ackEvery = true)
            assertEquals("one more, the pipeline's re-ack; none from the pass", listOf<Int?>(2, 2), pair.acksToBob())
            pair.close()
        }

    /**
     * The pass skips only on a sealed ack at exactly the epoch it would ack: the pipeline acks the highest number adopted,
     * the pass the newest mint, and a re-minted sender's two differ (ADR 2026-12.ajfq's revision 8).
     */
    @Test
    fun aSealedAckAtAnotherEpochDoesNotStopThePassesAck() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(2)
            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(gid))
            pair.manager.seedAcks
                .begin(gid, pair.bob)
                .settle(SeedAckLedger.Outcome.Sealed(6))

            acceptByAnotherWay(pair, gid, pair.quietMembers(gid)).await()
            assertEquals(listOf<Int?>(2), pair.acksToBob())
            pair.close()
        }

    /** A seed that never committed (or adopted nothing) releases the pass, which acks by its own rule and does not hang. */
    @Test
    fun aSeedThatNeverCommitsDoesNotHoldThePass() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(2)
            coEvery { pair.rig.settings.acceptedConversations } returns MutableStateFlow(setOf(gid))
            val refused = pair.manager.seedAcks.begin(gid, pair.bob)

            val pass = acceptByAnotherWay(pair, gid, pair.quietMembers(gid))
            assertFalse("the pass waits for the seed in flight", pass.isCompleted)
            refused.settle(SeedAckLedger.Outcome.NotAdopted)
            pass.await()
            assertEquals("no record: the never-sealed rule acks", listOf<Int?>(2), pair.acksToBob())
            pair.close()
        }

    /**
     * #387's follow-up: accepting the DM of Bob, who posted in a group still a request, accepts the group in the same pass.
     * The DM half answers Bob's held init first, which seals on his row; the group hook's never-sealed set was read before
     * that seal, so Bob's seed, adopted with its ack held while we were quiet, is acked at once rather than at his re-send.
     */
    @Test
    fun acceptingThePostersDmAcksTheirHeldSeedInTheGroupItAccepts() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(1)
            assertEquals("held while a request", emptyList<Int?>(), pair.acksToBob())
            assertTrue("Bob's row never sealed on", RatchetSessions.neverSealed(checkNotNull(pair.ratchet.sessionFor(pair.bob))))
            val accepted = MutableStateFlow(emptySet<String>())
            coEvery { pair.rig.settings.acceptedConversations } returns accepted
            coEvery { pair.rig.groups.observeGroups() } returns flowOf(pair.rig.groups.active())
            // Bob, a stranger, posted in the group: a request until his DM is accepted (the Message Requests rule).
            coEvery { pair.rig.messages.observeGroupSenders(any()) } returns flowOf(mapOf(gid to setOf(pair.bob)))
            coEvery { pair.rig.messages.sendersIn(gid) } returns listOf(pair.bob)
            pair.manager.start()
            // The watcher's own first pass, never a sibling collector's: a write before it would be its first snapshot.
            pair.rig.await(1) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            assertEquals("a request answers nothing", 0L, pair.introsAnswered())

            accepted.value = setOf(pair.bob)
            pair.rig.await(2) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            assertEquals("the intro answer went, once", 1L, pair.introsAnswered())
            assertEquals("Bob's held seed ack went, once", listOf<Int?>(1), pair.acksToBob())
            pair.manager.stop()
            pair.close()
        }

    /**
     * #387, the design pass's revision 2: a group accepted before the watcher's first snapshot (a post in the start's
     * backlog, or an accept made while the mesh was stopped, after a restart dropped IntroSync's debts) answers the
     * member's unanswered responder row on that first snapshot, and acks nothing (ADR 2026-12.ajfq).
     */
    @Test
    fun theFirstSnapshotAnswersAMembersHeldInitInAGroupAlreadyAccepted() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope))
            val carol = "carol-node"
            val row = pair.trioWithBobsInitOpened(carol)
            pair.rig.groupRatchet.adoptSeeds(row.groupId, pair.bob, listOf(GroupSeed(1, ByteArray(32) { 1 }, 1L)), pair.rig.now)
            coEvery { pair.rig.messages.observeGroupSenders(any()) } returns flowOf(mapOf(row.groupId to setOf(carol)))
            coEvery { pair.rig.messages.sendersIn(row.groupId) } returns listOf(carol)
            pair.manager.start()
            awaitTrue("the first snapshot answered Bob's held init") { pair.introsAnswered() >= 1 }
            pair.rig.await(1) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            assertEquals(1L, pair.introsAnswered())
            assertEquals("the first snapshot acks nothing", emptyList<Int?>(), pair.acksToBob())
            pair.manager.stop()
            pair.close()
        }

    /**
     * The acceptance watcher acks on a later pass, never on its first snapshot: a group already accepted when the mesh
     * starts draws nothing (its next re-send is acked), and one accepted while it runs is acked at once.
     */
    @Test
    fun theAcceptanceWatchersFirstSnapshotAcksNothingAndALaterGroupAcceptAcks() =
        runTest(UnconfinedTestDispatcher()) {
            suspend fun started(accepted: MutableStateFlow<Set<String>>): Pair<LinkPair, String> {
                val pair = LinkPair(Rig(backgroundScope))
                pair.pinBob()
                pair.confirm()
                val gid = pair.groupWithBobsSeeds(2)
                accepted.value = accepted.value.map { if (it == "GROUP") gid else it }.toSet()
                pair.rig.stubProfileState(MutableStateFlow(0L))
                // The group's row, which the watcher reads as the gate does: a group with no active row is never accepted (#387).
                coEvery { pair.rig.groups.observeGroups() } returns flowOf(pair.rig.groups.active())
                coEvery { pair.rig.settings.acceptedConversations } returns accepted
                pair.manager.start()
                // The watcher's own first pass, never a sibling collector's: a write before it would be its first snapshot.
                pair.rig.await(1) {
                    pair.rig.metrics
                        .keys()
                        .acceptancePasses
                        .toInt()
                }
                return pair to gid
            }

            val atStart = MutableStateFlow(setOf("GROUP"))
            val (first, _) = started(atStart)
            assertEquals("the first snapshot acks nothing", emptyList<Int?>(), first.acksToBob())
            first.manager.stop()
            first.close()

            val later = MutableStateFlow(emptySet<String>())
            val (pair, gid) = started(later)
            later.value = setOf(gid)
            pair.rig.await(1) { runBlocking { pair.acksToBob().size } }
            assertEquals(listOf<Int?>(2), pair.acksToBob())
            pair.manager.stop()
            pair.close()
        }

    /**
     * The session-set contract §6, revision 143: every way a peer becomes kept is an accept, so a declaration owed toward it
     * is asked for at once. A group accepted while the mesh runs makes its co-members kept (revision 140), and the pass asks
     * for each one's owed declaration; a peer leaving `blockedNodeIds` does the same.
     */
    @Test
    fun aGroupAcceptAndAListRemovalAskForTheOwedDeclarationAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope), spyRatchet = true)
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(2)
            val accepted = MutableStateFlow(emptySet<String>())
            val blocked = MutableStateFlow(emptySet<String>())
            pair.rig.stubProfileState(MutableStateFlow(0L))
            coEvery { pair.rig.groups.observeGroups() } returns flowOf(pair.rig.groups.active())
            coEvery { pair.rig.settings.acceptedConversations } returns accepted
            coEvery { pair.rig.settings.blockedNodeIds } returns blocked
            pair.manager.start()
            pair.rig.await(1) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            coVerify(exactly = 0) { pair.ratchet.declarationDue(pair.bob) }

            accepted.value = setOf(gid)
            pair.rig.await(2) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            coVerify(exactly = 1) { pair.ratchet.declarationDue(pair.bob) }

            blocked.value = setOf(pair.bob)
            pair.rig.await(3) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            coVerify(exactly = 1) { pair.ratchet.declarationDue(pair.bob) }
            blocked.value = emptySet()
            pair.rig.await(4) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            coVerify(exactly = 2) { pair.ratchet.declarationDue(pair.bob) }
            pair.manager.stop()
            pair.close()
        }

    /**
     * The session-set contract §6, revision 145: this phone creating a group is an accept of its co-members. The created
     * line `createGroup` writes is ours ([MessageRepository.observeConversationsIAuthoredIn]), so the group becomes newly
     * accepted and the pass asks for each co-member's owed declaration at once.
     */
    @Test
    fun creatingAGroupAsksForItsCoMembersOwedDeclarationAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope), spyRatchet = true)
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(2)
            val rows = pair.rig.groups.active()
            val held = MutableStateFlow(emptyList<GroupEntity>())
            val authored = MutableStateFlow(emptyList<String>())
            pair.rig.stubProfileState(MutableStateFlow(0L))
            coEvery { pair.rig.groups.observeGroups() } returns held
            coEvery { pair.rig.messages.observeConversationsIAuthoredIn(any()) } returns authored
            pair.manager.start()
            pair.rig.await(1) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            coVerify(exactly = 0) { pair.ratchet.declarationDue(pair.bob) }

            // The row, then the created line `createGroup` writes under our own id.
            held.value = rows
            authored.value = listOf(gid)
            awaitTrue(
                "declarationDue(bob) never asked",
            ) { runCatching { coVerify(atLeast = 1) { pair.ratchet.declarationDue(pair.bob) } }.isSuccess }
            coVerify(exactly = 1) { pair.ratchet.declarationDue(pair.bob) }
            pair.manager.stop()
            pair.close()
        }

    /**
     * The session-set contract §6, revision 145: this phone's own first post in a group it held as a request accepts it, and
     * the pass asks for each co-member's owed declaration at once.
     */
    @Test
    fun ourOwnFirstPostInAGroupAsksForItsCoMembersOwedDeclarationAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope), spyRatchet = true)
            pair.pinBob()
            pair.confirm()
            val gid = pair.groupWithBobsSeeds(2)
            val authored = MutableStateFlow(emptyList<String>())
            pair.rig.stubProfileState(MutableStateFlow(0L))
            coEvery { pair.rig.groups.observeGroups() } returns flowOf(pair.rig.groups.active())
            coEvery { pair.rig.messages.observeConversationsIAuthoredIn(any()) } returns authored
            pair.manager.start()
            pair.rig.await(1) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            coVerify(exactly = 0) { pair.ratchet.declarationDue(pair.bob) }

            authored.value = listOf(gid)
            awaitTrue(
                "declarationDue(bob) never asked",
            ) { runCatching { coVerify(atLeast = 1) { pair.ratchet.declarationDue(pair.bob) } }.isSuccess }
            coVerify(exactly = 1) { pair.ratchet.declarationDue(pair.bob) }
            pair.manager.stop()
            pair.close()
        }

    /**
     * The session-set contract §6, revisions 145 and 146: verifying a peer is an accept. The verified set is one of the
     * acceptance pass's inputs, a verified peer is added, and the pass asks for its owed declaration at once.
     */
    @Test
    fun verifyingAPeerAsksForItsOwedDeclarationAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope), spyRatchet = true)
            pair.pinBob()
            pair.confirm()
            val verified = MutableStateFlow(emptyList<String>())
            pair.rig.stubProfileState(MutableStateFlow(0L))
            coEvery { pair.rig.peers.observeVerifiedNodeIds() } returns verified
            pair.manager.start()
            pair.rig.await(1) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            coVerify(exactly = 0) { pair.ratchet.declarationDue(pair.bob) }

            verified.value = listOf(pair.bob)
            awaitTrue(
                "declarationDue(bob) never asked",
            ) { runCatching { coVerify(atLeast = 1) { pair.ratchet.declarationDue(pair.bob) } }.isSuccess }
            coVerify(exactly = 1) { pair.ratchet.declarationDue(pair.bob) }
            pair.manager.stop()
            pair.close()
        }

    /**
     * The session-set contract §6, revisions 145 and 146: a group a verified peer posted in is accepted (the Message
     * Requests rule), so verifying that peer makes the group's co-members kept, and the pass asks for each one's owed
     * declaration at once.
     */
    @Test
    fun verifyingAPeerWhoPostedInAGroupAsksForItsCoMembersOwedDeclarationAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val pair = LinkPair(Rig(backgroundScope), spyRatchet = true)
            pair.pinBob()
            pair.confirm()
            val carol = "carol-node"
            val gid = Conversations.groupIdFor(listOf(pair.me, pair.bob, carol))
            val row = GroupEntity(gid, "G", GroupMembersStore.encode(listOf(pair.me, pair.bob, carol)), carol, 0L)
            val verified = MutableStateFlow(emptyList<String>())
            pair.rig.stubProfileState(MutableStateFlow(0L))
            coEvery { pair.rig.groups.find(gid) } returns row
            coEvery { pair.rig.groups.active() } returns listOf(row)
            coEvery { pair.rig.groups.observeGroups() } returns flowOf(listOf(row))
            coEvery { pair.rig.messages.observeGroupSenders(any()) } returns flowOf(mapOf(gid to setOf(carol)))
            coEvery { pair.rig.peers.observeVerifiedNodeIds() } returns verified
            pair.manager.start()
            pair.rig.await(1) {
                pair.rig.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            coVerify(exactly = 0) { pair.ratchet.declarationDue(pair.bob) }

            verified.value = listOf(carol)
            awaitTrue(
                "declarationDue(bob) never asked",
            ) { runCatching { coVerify(atLeast = 1) { pair.ratchet.declarationDue(pair.bob) } }.isSuccess }
            coVerify(exactly = 1) { pair.ratchet.declarationDue(pair.bob) }
            pair.manager.stop()
            pair.close()
        }

    /** Under a session this phone started, nothing is quiet: the tick seals with no acceptance read, unaccepted or not. */
    @Test
    fun aRoomTickUnderASessionWeStartedSeals() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val pair = LinkPair(rig)
            pair.pinBob()
            // Our own first DM to Bob: we initiate, so the row is ours as initiator.
            assertTrue(pair.manager.sendChat("hi", recipientId = pair.bob))
            advanceUntilIdle()
            assertTrue(checkNotNull(pair.ratchet.sessionFor(pair.bob)).weAreInitiator)
            rig.transport.sent.clear()
            val bob = Peer(pair.bob)
            pair.manager.ackSync.giveBackRiding(pair.bob, listOf("room-1"))
            rig.transport.nearby.value = setOf(bob)
            pair.manager.ackSync.onNeighborAdded(bob)
            advanceUntilIdle()
            val wire =
                rig.transport.sent
                    .single { (_, to) -> to == bob }
                    .first
            assertEquals(FrameType.CHAT, WireCodec.decodeEnvelope(wire.signed)?.type)
            assertEquals(0L, rig.metrics.receipts().receiptsQuiet)
            pair.close()
        }

    @Test
    fun aGroupPostWhoseSeedCannotSealToALowOrderPrekeyFallsBackToV1() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, lowOrderPoint)
            val group = GroupInfo(id = "g-1", name = "Team", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)

            assertTrue(rig.manager.sendChat("group", group = group))
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            assertNotNull("the post itself, not a seed DM", frame.group)
            val enc = WireCodec.decodePayload<ChatContent>(frame.payload)!!.enc!!
            assertEquals(1, enc.v)
            assertTrue(enc.keys.isNotEmpty())
            assertEquals(1L, rig.metrics.groups().groupSealedV1Fallback)
            assertEquals(0L, rig.metrics.groups().groupSeedsSent)
        }

    /**
     * The reviewer's finding on #172: a group member whose identity key X25519 refuses used to strand the whole
     * group — no seed could seal to it, the v1 wrap then refused the whole message, and the row was saved unsent
     * with nothing to retry it. The group now goes v1 (no seed minted), wrapped to every member but that one.
     */
    @Test
    fun aGroupMemberWithALowOrderIdentityKeyIsSkippedAndTheRestGetThePost() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val mallory = party()
            val forged = checkNotNull(PublicKeyBundle.fromRaw(mallory.bundle.sigPublicKey(), lowOrderPoint))
            coEvery { rig.peers.find(mallory.nodeId) } returns
                PeerEntity(
                    nodeId = mallory.nodeId,
                    pubKey = forged.encoded,
                    capabilities = Protocol.LOCAL_CAPABILITIES,
                    prekeyId = 1,
                    prekeyPub = b64(RatchetCrypto.generateKeyPair().pub),
                    prekeyProfileAt = 1L,
                    updatedAt = 1L,
                )
            val group =
                GroupInfo(
                    id = "g-1",
                    name = "Team",
                    members = listOf(rig.me.nodeId, rig.bob.nodeId, mallory.nodeId),
                    createdBy = rig.me.nodeId,
                )

            assertTrue(rig.manager.sendChat("still reaches bob", group = group))
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single()
            assertNotNull("the post itself, no seed DM", frame.group)
            val enc = WireCodec.decodePayload<ChatContent>(frame.payload)!!.enc!!
            assertEquals(1, enc.v)
            assertEquals(listOf(rig.bob.nodeId), enc.keys.map { it.to })
            assertEquals(0L, rig.metrics.groups().groupSeedsSent)
            assertNull("no seed was minted for a distribution that cannot succeed", rig.groupRatchet.currentSeeds("g-1").firstOrNull())
        }

    /**
     * A low-order *identity* key: every DH against it refuses, the ratchet's X3DH and the v1 HPKE wrap alike. The
     * DM is kept as a pendingKey row, as for a peer whose key is unknown, rather than crashing the send.
     */
    @Test
    fun aDmToALowOrderIdentityKeyIsKeptPendingNotThrown() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val bundle = checkNotNull(PublicKeyBundle.fromRaw(rig.bob.bundle.sigPublicKey(), lowOrderPoint))
            coEvery { rig.peers.find(rig.bob.nodeId) } returns
                PeerEntity(
                    nodeId = rig.bob.nodeId,
                    pubKey = bundle.encoded,
                    capabilities = Protocol.LOCAL_CAPABILITIES,
                    prekeyId = 1,
                    prekeyPub = b64(RatchetCrypto.generateKeyPair().pub),
                    prekeyProfileAt = 1L,
                    updatedAt = 1L,
                )

            assertTrue(rig.manager.sendChat("hello", recipientId = rig.bob.nodeId))
            advanceUntilIdle()

            assertTrue(rig.sentChatFrames().isEmpty())
            assertTrue(rig.saved.single().pendingKey)
            assertEquals(1L, rig.metrics.seals().dmSealedV1Fallback)
        }

    // --- the group sender-key send gate ---

    /** Pins [p] with [capabilities] and a prekey (the partially-capable cases the AND-gate exists for). */
    private fun Rig.pinWithCaps(
        p: Party,
        capabilities: Long,
    ) {
        coEvery { peers.find(p.nodeId) } returns
            PeerEntity(
                nodeId = p.nodeId,
                pubKey = p.bundle.encoded,
                capabilities = capabilities,
                prekeyId = 1,
                prekeyPub = b64(RatchetCrypto.generateKeyPair().pub),
                prekeyProfileAt = 1L,
                updatedAt = 1L,
            )
    }

    @Test
    fun aGroupWithAllCapableMembersSealsV3AndDistributesTheSeed() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val group = GroupInfo(id = "g-1", name = "Team", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)

            assertTrue(rig.manager.sendChat("group fs", group = group))
            advanceUntilIdle()

            val frames = rig.sentChatFrames()
            // The group frame sealed under the ratchet: derived key, empty wraps, the tiny sender-key header.
            val groupEnc = WireCodec.decodePayload<ChatContent>(frames.single { it.group != null }.payload)!!.enc!!
            assertEquals(EncEnvelope.VERSION_RATCHET, groupEnc.v)
            assertTrue(groupEnc.keys.isEmpty())
            assertNull(groupEnc.r)
            val header = checkNotNull(groupEnc.g)
            assertEquals(1, header.se)
            assertEquals(0, header.n)
            // The minted epoch's seed rode ahead, pairwise, as a v2 ctl DM.
            val seedDm = frames.single { it.recipientId == rig.bob.nodeId }
            assertEquals(EncEnvelope.VERSION_RATCHET, WireCodec.decodePayload<ChatContent>(seedDm.payload)!!.enc!!.v)
            assertEquals(1L, rig.metrics.groups().groupSealedRatchet)
            assertEquals(1L, rig.metrics.groups().groupSeedsSent)
            assertFalse("the stored group row is never pendingKey", rig.saved.single().pendingKey)
        }

    /**
     * The departure guard (the crypto design pass of 2026-11-26): a group send read its roster before the seal took the
     * lock, and Carol's departure committed in between — its forced rekey is what makes this seal mint. The minted seed
     * goes to the roster the row holds after the seal, so Bob gets it and Carol, who left, gets nothing, on the chat path
     * and the beacon's alike; a group left in between takes no seed and sends nothing.
     */
    @Test
    fun aMintAfterADepartureCommittedBetweenTheFindAndTheSealSkipsTheLeaver() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carol = party()
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.pinRatchetCapable(carol, RatchetCrypto.generateKeyPair().pub)
            val everyone = listOf(rig.me.nodeId, rig.bob.nodeId, carol.nodeId)
            val held =
                GroupEntity(
                    groupId = "g-1",
                    name = "",
                    members = GroupMembersStore.encode(everyone),
                    createdBy = rig.me.nodeId,
                    createdAt = 1L,
                )
            val departed =
                held.copy(
                    members = GroupMembersStore.encode(everyone - carol.nodeId),
                    departed = GroupMembersStore.encode(listOf(carol.nodeId)),
                )
            val stale = GroupInfo(id = "g-1", members = everyone, createdBy = rig.me.nodeId)

            // The chat path: the caller's roster is from before the departure, the row is from after.
            coEvery { rig.groups.find("g-1") } returns departed
            assertTrue(rig.manager.sendChat("after carol left", group = stale))
            advanceUntilIdle()
            val seeds = rig.sentChatFrames().filter { it.group == null }
            assertEquals(listOf(rig.bob.nodeId), seeds.map { it.recipientId })
            assertNull("a seed went to the member who left", rig.groupRatchet.keySend("g-1", carol.nodeId))
            assertEquals(1, rig.groupRatchet.keySend("g-1", rig.bob.nodeId)?.sentEpoch)

            // The beacon's: its own find still saw Carol, the departure commits (retiring the chain) before the seal.
            GroupRatchetRepository(rig.db.groupRatchetDao()).retireSendChains("g-1")
            coEvery { rig.groups.find("g-1") } returnsMany listOf(held, departed)
            val sent = rig.sentChatFrames().size
            rig.manager.sendGroupTalkKey("g-1", FrameId.new(), GroupCallManager.freshKey())
            advanceUntilIdle()
            val beaconSeeds = rig.sentChatFrames().drop(sent).filter { it.group == null }
            assertEquals(listOf(rig.bob.nodeId), beaconSeeds.map { it.recipientId })
            assertNull(rig.groupRatchet.keySend("g-1", carol.nodeId))
            assertEquals(2, rig.groupRatchet.keySend("g-1", rig.bob.nodeId)?.sentEpoch)

            // Left in between: the mint distributes nothing and the seal is dropped.
            GroupRatchetRepository(rig.db.groupRatchetDao()).retireSendChains("g-1")
            coEvery { rig.groups.find("g-1") } returnsMany listOf(held, held.copy(left = true))
            val before = rig.sentFrames().size
            assertFalse(rig.manager.sendGroupTalkKey("g-1", FrameId.new(), GroupCallManager.freshKey()))
            advanceUntilIdle()
            assertEquals("a left group drew a seed or a beacon", before, rig.sentFrames().size)
        }

    /**
     * A HERE's cast flag (ADR 2026-12.f92p): where group casts are wired, every group-form HERE carries `c` as the ticket
     * read when it was sealed, true or false; where they are not, and on a LEAVE, it is absent. The flag is not part of the
     * seal's key: a ticket that lapses between two sends of one kid's HERE re-sends the first seal verbatim and spends no
     * chain step, and only the next kid's HERE reads the ticket again.
     */
    @Test
    fun aHereCarriesItsCastFlagOnlyWhereGroupCastsAreWiredAndATicketChangeNeverReseals() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            coEvery { rig.groups.find("g-1") } returns
                GroupEntity(
                    groupId = "g-1",
                    name = "",
                    members = GroupMembersStore.encode(listOf(rig.me.nodeId, rig.bob.nodeId)),
                    createdBy = rig.me.nodeId,
                    createdAt = 1L,
                )
            rig.transport.nearby.value = setOf(Peer(rig.bob.nodeId))
            var ticketed = true
            val wired = rig.build(groupCastsWired = true, hereTicketed = { ticketed })
            // A member's side: our seeds adopted into a store of its own, each beacon opened on the peek.
            val memberDb =
                Room
                    .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            val member =
                GroupRatchetSessions(store = GroupRatchetRepository(memberDb.groupRatchetDao()), transact = memberDb.sessionTransactor())

            suspend fun sent(send: suspend () -> Boolean): RelayEnvelope {
                val before = rig.sentFrames().map { it.id }.toSet()
                assertTrue(send())
                advanceUntilIdle()
                return rig.sentFrames().single { it.type == FrameType.GROUP_CALL && it.id !in before }
            }

            suspend fun opened(frame: RelayEnvelope): GroupTalkKeyPayload {
                member.adoptSeeds("g-1", rig.me.nodeId, rig.groupRatchet.currentSeeds("g-1"), rig.now)
                val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(frame.payload)?.enc)
                val aad = GroupTalkSeal.beaconAad(rig.me.nodeId, "g-1")
                val read = member.peekOpen("g-1", rig.me.nodeId, checkNotNull(enc.g), enc.nonce, enc.ct, aad, rig.now)
                assertTrue("the member opens it: $read", read is GroupRatchetEngine.OpenOutcome.Opened)
                return checkNotNull(MessageContent.decode((read as GroupRatchetEngine.OpenOutcome.Opened).plaintext)?.gt)
            }

            val sid = FrameId.new()
            val key = GroupCallManager.freshKey()
            val first = sent { wired.sendGroupTalkKey("g-1", sid, key) }
            assertEquals(true, opened(first).c)
            val chain = rig.groupRatchet.currentSeeds("g-1").map { it.epoch }

            // The ticket lapses: the same kid's HERE goes again as the same seal, under a fresh envelope.
            ticketed = false
            val again = sent { wired.sendGroupTalkKey("g-1", sid, key) }
            assertNotEquals(first.id, again.id)
            assertArrayEquals("re-sent verbatim, never resealed for the ticket", first.payload, again.payload)
            assertEquals(chain, rig.groupRatchet.currentSeeds("g-1").map { it.epoch })

            // A LEAVE carries none; the next kid's HERE reads the ticket as it seals.
            assertNull(opened(sent { wired.sendGroupCallLeave("g-1", sid, key.kid) }).c)
            val next = GroupCallManager.freshKey()
            val nextHere = opened(sent { wired.sendGroupTalkKey("g-1", sid, next) })
            assertEquals(false, nextHere.c)
            assertEquals(
                "a supporter's HERE is as long as anyone's",
                first.payload.size,
                sent {
                    wired.sendGroupTalkKey("g-1", sid, next)
                }.payload.size,
            )

            // Without group casts wired, a HERE carries no flag whatever the ticket says: its bytes are the release ones.
            val unwired = rig.build(hereTicketed = { true })
            val plain = opened(sent { unwired.sendGroupTalkKey("g-1", FrameId.new(), GroupCallManager.freshKey()) })
            assertNull(plain.c)
            memberDb.close()
        }

    /**
     * The departure guard's left case on the paths a null used to turn into a fallback (the crypto review of 2026-11-26):
     * a local leave committing between the caller's read of the group and the seal. The chat path floods no v1 wrap to
     * the stale roster and writes no row into the thread the leave deleted; a reaction floods no cleartext frame; and no
     * keyed send chain is left in the group for a re-created one of the same id to inherit.
     */
    @Test
    fun aLeaveCommittedBetweenTheFindAndTheSealSendsNothingInAnyFormAndMintsNoChain() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val everyone = listOf(rig.me.nodeId, rig.bob.nodeId)
            val left =
                GroupEntity(
                    groupId = "g-1",
                    name = "",
                    members = GroupMembersStore.encode(everyone),
                    createdBy = rig.me.nodeId,
                    createdAt = 1L,
                    left = true,
                )
            val stale = GroupInfo(id = "g-1", members = everyone, createdBy = rig.me.nodeId)
            coEvery { rig.groups.find("g-1") } returns left

            assertFalse(rig.manager.sendChat("after i left", group = stale))
            rig.manager.sendReaction("gm1", "🔥", group = stale)
            advanceUntilIdle()

            assertTrue("a frame went out for a left group", rig.sentFrames().isEmpty())
            assertTrue("a row was written into the left thread", rig.saved.isEmpty())
            assertNull("a left group holds a send chain", GroupRatchetRepository(rig.db.groupRatchetDao()).sendChain("g-1"))
            assertEquals(0L, rig.metrics.groups().groupSealedV1Fallback)
            assertEquals(0L, rig.metrics.seals().reactionsSealedFallback)
        }

    /**
     * A departure between the caller's read and the seal, then a seed that cannot seal to a remaining member: the post
     * falls back to v1, wrapped to the roster the seal read — never to the caller's, which still names the leaver.
     */
    @Test
    fun aV1FallbackAfterADepartureUnderTheSealWrapsToTheRosterTheSealRead() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carol = party()
            rig.pinRatchetCapable(rig.bob, lowOrderPoint)
            rig.pinRatchetCapable(carol, RatchetCrypto.generateKeyPair().pub)
            val everyone = listOf(rig.me.nodeId, rig.bob.nodeId, carol.nodeId)
            coEvery { rig.groups.find("g-1") } returns
                GroupEntity(
                    groupId = "g-1",
                    name = "",
                    members = GroupMembersStore.encode(everyone - carol.nodeId),
                    createdBy = rig.me.nodeId,
                    createdAt = 1L,
                    departed = GroupMembersStore.encode(listOf(carol.nodeId)),
                )

            assertTrue(
                rig.manager.sendChat("bob's seed fails", group = GroupInfo(id = "g-1", members = everyone, createdBy = rig.me.nodeId)),
            )
            advanceUntilIdle()

            val frame = rig.sentChatFrames().single { it.group != null }
            val enc = WireCodec.decodePayload<ChatContent>(frame.payload)!!.enc!!
            assertEquals(1, enc.v)
            assertEquals(listOf(rig.bob.nodeId), enc.keys.map { it.to })
            assertTrue("a seed went to the member who left", rig.sentChatFrames().none { it.recipientId == carol.nodeId })
            assertEquals(1L, rig.metrics.groups().groupSealedV1Fallback)
        }

    @Test
    fun theSeedDmCarriesTheGroupsFoundingRosterWhenTheRowIsHeld() =
        runTest(UnconfinedTestDispatcher()) {
            // Work item #47: every CTL_GROUP_KEY carries the roster half of the row (toFoundingInfo — the
            // founding set, the creator, the name; never the photo), so a member holding no row can pin the
            // group from the seed. The rig cannot open bob's DM (his prekey private is discarded), so the
            // pin is the plaintext's growth: AES-GCM keeps `ct` at plaintext + tag, and the same content
            // sealed with and without the row differs by exactly the founding info's CBOR.
            suspend fun seedCtSize(withRow: Boolean): Int {
                val rig = Rig(backgroundScope)
                rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
                val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)
                // Explicit either way: the relaxed mock would otherwise hand back a blank entity, not null.
                val row =
                    GroupEntity(
                        groupId = "g-1",
                        name = "Team",
                        members = GroupMembersStore.encode(group.members),
                        createdBy = rig.me.nodeId,
                        createdAt = 1L,
                        photoHash = "ph1",
                        photoUpdatedAt = 42L,
                    )
                // Without a row the seed carries no roster. The mint's own read of the row (the departure guard) must
                // still find it, or nothing is distributed at all: the row goes between that read and the payload's.
                if (withRow) {
                    coEvery { rig.groups.find("g-1") } returns row
                } else {
                    coEvery { rig.groups.find("g-1") } returnsMany listOf(row, null)
                }
                assertTrue(rig.manager.sendChat("mint", group = group))
                advanceUntilIdle()
                val seedDm = rig.sentChatFrames().single { it.recipientId == rig.bob.nodeId }
                return WireCodec
                    .decodePayload<ChatContent>(seedDm.payload)!!
                    .enc!!
                    .ct.size
            }
            // Node ids are fixed-width, so any two stand in for the rigs' own when sizing the roster.
            val a = "a".repeat(NodeId.LENGTH)
            val b = "b".repeat(NodeId.LENGTH)
            val bare = GroupKeyPayload("g-1", keys = listOf(GroupSeed(epoch = 1, seed = ByteArray(32), mintedAt = 1L)))
            val founding =
                GroupEntity(
                    groupId = "g-1",
                    name = "Team",
                    members = GroupMembersStore.encode(listOf(a, b)),
                    createdBy = a,
                    createdAt = 1L,
                    photoHash = "ph1",
                    photoUpdatedAt = 42L,
                ).toFoundingInfo()
            assertEquals(GroupInfo(id = "g-1", name = "Team", members = listOf(a, b), createdBy = a), founding)
            val rosterBytes =
                WireCodec.encodePayload(bare.copy(group = founding)).size - WireCodec.encodePayload(bare).size

            val without = seedCtSize(withRow = false)
            val with = seedCtSize(withRow = true)
            assertEquals("without=$without with=$with roster=$rosterBytes", without + rosterBytes, with)
        }

    @Test
    fun aSecondGroupSendReusesTheChainWithoutRedistributing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)

            assertTrue(rig.manager.sendChat("one", group = group))
            assertTrue(rig.manager.sendChat("two", group = group))
            advanceUntilIdle()

            val frames = rig.sentChatFrames()
            assertEquals("one seed DM total — the chain is reused", 1, frames.count { it.recipientId == rig.bob.nodeId })
            val second = WireCodec.decodePayload<ChatContent>(frames.last { it.group != null }.payload)!!.enc!!.g!!
            assertEquals(1, second.se)
            assertEquals(1, second.n)
            assertEquals(2L, rig.metrics.groups().groupSealedRatchet)
        }

    @Test
    fun aGroupWithAnIncapableMemberFallsBackToV1Entirely() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val carol = party()
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            // A pre-ratchet build's capability set (everything except CAP_RATCHET — one bit covers both
            // ratchet forms now, so "DM-capable but not group-capable" cannot exist).
            rig.pinWithCaps(
                carol,
                capabilities = Protocol.CAP_E2E or Protocol.CAP_GROUPS or Protocol.CAP_REACTIONS or Protocol.CAP_STORE_FORWARD,
            )
            val group =
                GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId, carol.nodeId), createdBy = rig.me.nodeId)

            assertTrue(rig.manager.sendChat("mixed", group = group))
            advanceUntilIdle()

            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(1, enc.v)
            assertNull(enc.g)
            assertEquals(2, enc.keys.size)
            assertEquals(0L, rig.metrics.groups().groupSealedRatchet)
            // Ineligible (not eligible-but-fell-back): the fallback counter stays untouched — DM semantics.
            assertEquals(0L, rig.metrics.groups().groupSealedV1Fallback)
        }

    @Test
    fun anUnpinnedMemberKeepsTheGroupV1AndIsSkippedFromTheWraps() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val ghost = party() // never pinned — no profile ever arrived
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val group =
                GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId, ghost.nodeId), createdBy = rig.me.nodeId)

            assertTrue(rig.manager.sendChat("who's there", group = group))
            advanceUntilIdle()

            val enc = WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single().payload)!!.enc!!
            assertEquals(1, enc.v)
            // The v1 silent-skip of unpinned members is unchanged (their recovery plane is the ratchet + NACK,
            // or the key-gap roadmap note for pure-v1 groups).
            assertEquals(listOf(rig.bob.nodeId), enc.keys.map { it.to })
        }

    @Test
    fun aKeyRequestReSendsCurrentSeedsOncePerFloor() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val members = listOf(rig.me.nodeId, rig.bob.nodeId)
            val group = GroupInfo(id = "g-1", members = members, createdBy = rig.me.nodeId)
            coEvery { rig.groups.find("g-1") } returns
                GroupEntity(
                    groupId = "g-1",
                    name = "",
                    members = GroupMembersStore.encode(members),
                    createdBy = rig.me.nodeId,
                    createdAt = 1L,
                )
            assertTrue(rig.manager.sendChat("mint it", group = group))
            advanceUntilIdle()

            fun seedDmsToBob() = rig.sentChatFrames().count { it.recipientId == rig.bob.nodeId }
            val afterMint = seedDmsToBob()

            // A member's key request re-seals the current seeds…
            rig.manager.redistributeGroupKey("g-1", rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(afterMint + 1, seedDmsToBob())

            // …once per floor window (the fixed test clock keeps the window closed)…
            rig.manager.redistributeGroupKey("g-1", rig.bob.nodeId)
            advanceUntilIdle()
            assertEquals(afterMint + 1, seedDmsToBob())

            // …and a non-member's request re-seals nothing.
            val outsider = party()
            rig.manager.redistributeGroupKey("g-1", outsider.nodeId)
            advanceUntilIdle()
            assertEquals(0, rig.sentChatFrames().count { it.recipientId == outsider.nodeId })
        }

    @Test
    fun seedsAreStillDistributedToBlockedMembers() =
        runTest(UnconfinedTestDispatcher()) {
            // ADR 010: blocking is local presentation only — withholding a seed would reveal the block
            // through the blocked member's decrypt failures.
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(rig.bob.nodeId))
            val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)

            assertTrue(rig.manager.sendChat("still sealed", group = group))
            advanceUntilIdle()

            assertEquals(1, rig.sentChatFrames().count { it.recipientId == rig.bob.nodeId })
            assertEquals(
                EncEnvelope.VERSION_RATCHET,
                WireCodec.decodePayload<ChatContent>(rig.sentChatFrames().single { it.group != null }.payload)!!.enc!!.v,
            )
        }

    @Test
    fun theProfileAdvertisesTheRatchetCapabilityAndAVerifiablePrekey() {
        assertTrue(Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET != 0L)
    }

    @Test
    fun aForcedFlushBypassesTheStaleAckGuardAfterAPeerWipe() =
        runTest(UnconfinedTestDispatcher()) {
            // The wipe-recovery hole the branch review caught: bob acked our current epoch, then lost
            // his DB. His session reset must get the seed re-sent, but our outbox row still says
            // "acked" — only the forced (reset-path) flush may bypass that guard; the routine
            // profile-arrival/neighbor-join paths must keep short-circuiting on it.
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)
            // The flush reads the active groups once and picks the member's own (ADR 2026-12.ajfq, review round 1).
            coEvery { rig.groups.active() } returns
                listOf(
                    GroupEntity(
                        groupId = "g-1",
                        name = "Team",
                        members = GroupMembersStore.encode(group.members),
                        createdBy = rig.me.nodeId,
                        createdAt = 1L,
                    ),
                )
            assertTrue(rig.manager.sendChat("mint", group = group)) // mints epoch 1 + distributes its seed
            advanceUntilIdle()
            rig.groupRatchet.onKeyAck("g-1", rig.bob.nodeId, 1, rig.now) // bob acked… then wiped
            val seedsBefore = rig.sentChatFrames().count { it.recipientId == rig.bob.nodeId }

            rig.manager.flushPendingGroupKeysFor(rig.bob.nodeId) // routine path: stale ack short-circuits
            assertEquals(seedsBefore, rig.sentChatFrames().count { it.recipientId == rig.bob.nodeId })

            rig.manager.flushPendingGroupKeysFor(rig.bob.nodeId, force = true) // the session-reset path
            assertEquals(
                "the forced flush must actually originate a seed DM",
                seedsBefore + 1,
                rig.sentChatFrames().count { it.recipientId == rig.bob.nodeId },
            )
            assertEquals(2L, rig.metrics.groups().groupSeedsSent)
        }

    /**
     * ADR 2026-09.qerd: the seed floor counts only sends under the root we hold with the member now. A restored
     * member's reset lands after our post already sealed its seed under the session the restore wiped; the
     * forced flush the reset asks for must not meet the floor that dead send stamped. Under an unchanged root
     * the floor holds, forced or not.
     */
    @Test
    fun aSeedSentUnderARootTheMemberHasLeftDoesNotHoldBackTheNextOne() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)
            // The flush reads the active groups once and picks the member's own (ADR 2026-12.ajfq, review round 1).
            coEvery { rig.groups.active() } returns
                listOf(
                    GroupEntity(
                        groupId = "g-1",
                        name = "Team",
                        members = GroupMembersStore.encode(group.members),
                        createdBy = rig.me.nodeId,
                        createdAt = 1L,
                    ),
                )
            assertTrue(rig.manager.sendChat("mint", group = group))
            advanceUntilIdle()

            fun seeds() = rig.sentChatFrames().count { it.recipientId == rig.bob.nodeId && it.group == null }

            rig.manager.flushPendingGroupKeysFor(rig.bob.nodeId) // unacked: one re-send, which stamps the floor
            val floored = seeds()
            rig.manager.flushPendingGroupKeysFor(rig.bob.nodeId, force = true)
            assertEquals("same root: the floor holds, forced or not", floored, seeds())

            // Bob's replacement landed: the session we hold with him now has another root.
            val store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now })
            val session = checkNotNull(store.session(rig.bob.nodeId))
            store.upsertSession(session.copy(root = ByteArray(32) { 9 }))
            rig.manager.flushPendingGroupKeysFor(rig.bob.nodeId, force = true)
            assertEquals("the seed under the left root no longer counts", floored + 1, seeds())
            rig.manager.flushPendingGroupKeysFor(rig.bob.nodeId, force = true)
            assertEquals("and the new root has a floor of its own", floored + 1, seeds())
        }

    // --- sealed reactions (CTL_REACTION) ---

    /** The REACTION routing envelopes the manager originated (the legacy cleartext form). */
    private fun Rig.sentReactionFrames(): List<RelayEnvelope> =
        transport.sent
            .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
            .filter { it.type == FrameType.REACTION }
            .distinctBy { it.id }

    @Test
    fun aDmReactionToACapablePeerRidesSealedNeverAsACleartextFrame() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)

            rig.manager.sendReaction("m1", "👍", recipientId = rig.bob.nodeId)
            advanceUntilIdle()

            assertTrue("no cleartext reaction may leak the target/emoji", rig.sentReactionFrames().isEmpty())
            val frame = rig.sentChatFrames().single()
            assertEquals(rig.bob.nodeId, frame.recipientId)
            val enc = WireCodec.decodePayload<ChatContent>(frame.payload)!!.enc!!
            assertEquals(EncEnvelope.VERSION_RATCHET, enc.v)
            assertTrue("the DM form carries the epoch-ratchet header", enc.r != null)
            // The local row applied optimistically with the same LWW clock the frame carries.
            // Every write of our row carries the frame's stamp: the tap's, and the seal's own unit's, last-writer-wins.
            val ours = ReactionEntity("m1", rig.me.nodeId, "👍", rig.now)
            coVerify(atLeast = 1) { rig.reactions.apply(ours) }
            coVerify(exactly = 0) { rig.reactions.apply(match { it.messageId == "m1" && it != ours }) }
            assertEquals(1L, rig.metrics.seals().reactionsSealed)
        }

    @Test
    fun aReactionToAnIncapablePeerFallsBackToTheCleartextFrame() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob) // pinned, no CAP_RATCHET

            rig.manager.sendReaction("m1", "👍", recipientId = rig.bob.nodeId)
            advanceUntilIdle()

            val reaction = rig.sentReactionFrames().single()
            assertEquals("m1", WireCodec.decodePayload<ReactionContent>(reaction.payload)!!.messageId)
            assertTrue(rig.sentChatFrames().isEmpty())
            assertEquals(1L, rig.metrics.seals().reactionsSealedFallback)
        }

    @Test
    fun aGroupReactionWithEveryMemberEligibleRidesTheGroupFormAndDistributesItsSeed() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)

            rig.manager.sendReaction("gm1", "🔥", group = group)
            advanceUntilIdle()

            assertTrue(rig.sentReactionFrames().isEmpty())
            val frames = rig.sentChatFrames()
            // First reaction in the group mints the sender epoch: its seed ctl DM to bob + the group frame.
            val groupFrame = frames.single { it.group != null }
            val enc = WireCodec.decodePayload<ChatContent>(groupFrame.payload)!!.enc!!
            assertEquals(EncEnvelope.VERSION_RATCHET, enc.v)
            assertTrue("the group form carries the sender-key header", enc.g != null)
            assertEquals(1, frames.count { it.recipientId == rig.bob.nodeId })
            assertEquals(1L, rig.metrics.seals().reactionsSealed)
        }

    @Test
    fun aGroupReactionWithAnIneligibleMemberFallsBackToTheCleartextFrame() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            val group = GroupInfo(id = "g-1", members = listOf(rig.me.nodeId, rig.bob.nodeId), createdBy = rig.me.nodeId)

            rig.manager.sendReaction("gm1", "🔥", group = group)
            advanceUntilIdle()

            assertTrue(rig.sentChatFrames().isEmpty())
            assertEquals(1, rig.sentReactionFrames().size)
            assertEquals(1L, rig.metrics.seals().reactionsSealedFallback)
        }

    @Test
    fun aBroadcastReactionStaysCleartextByDesignAndCountsNoFallback() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)

            rig.manager.sendReaction("room1", "👍")
            advanceUntilIdle()

            assertEquals(1, rig.sentReactionFrames().size)
            assertTrue(rig.sentChatFrames().isEmpty())
            assertEquals(0L, rig.metrics.seals().reactionsSealedFallback)
        }

    @Test
    fun aRetractionRidesTheSealedPathWithANullEmoji() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)
            coEvery { rig.reactions.currentEmoji("m1", rig.me.nodeId) } returns "👍" // same emoji → toggle off

            rig.manager.sendReaction("m1", "👍", recipientId = rig.bob.nodeId)
            advanceUntilIdle()

            // Every write of our row carries the frame's stamp: the tap's, and the seal's own unit's, last-writer-wins.
            val ours = ReactionEntity("m1", rig.me.nodeId, null, rig.now)
            coVerify(atLeast = 1) { rig.reactions.apply(ours) }
            coVerify(exactly = 0) { rig.reactions.apply(match { it.messageId == "m1" && it != ours }) }
            assertTrue(rig.sentReactionFrames().isEmpty())
            assertEquals(1L, rig.metrics.seals().reactionsSealed)
        }

    @Test
    fun aCtlReactionNeverFallsBackToTheV1Wrap() =
        runTest(UnconfinedTestDispatcher()) {
            // A capable-looking peer whose prekey is garbled: sealDm cannot bootstrap a session, and a
            // ctl must NEVER take the v1 wrap (a pre-ratchet build would decrypt it, strip the unknown
            // ctl field, and persist an empty bubble) — the fallback is the legacy cleartext frame.
            val rig = Rig(backgroundScope)
            coEvery { rig.peers.find(rig.bob.nodeId) } returns
                PeerEntity(
                    nodeId = rig.bob.nodeId,
                    pubKey = rig.bob.bundle.encoded,
                    capabilities = Protocol.LOCAL_CAPABILITIES,
                    prekeyId = 1,
                    prekeyPub = "not-base64!!!",
                    prekeyProfileAt = 1L,
                    updatedAt = 1L,
                )

            rig.manager.sendReaction("m1", "👍", recipientId = rig.bob.nodeId)
            advanceUntilIdle()

            assertTrue("no v1 EncEnvelope for a ctl payload, ever", rig.sentChatFrames().isEmpty())
            // A ratchet-capable peer with no session is an answer to wait on (ADR 2026-10.x9fa), whatever its prekey: held,
            // not flooded cleartext. Only a peer without the ratchet bit takes the legacy frame.
            assertTrue(rig.sentReactionFrames().isEmpty())
            rig.pinWithCaps(rig.bob, RatchetCrypto.generateKeyPair().pub, Protocol.LOCAL_CAPABILITIES and Protocol.CAP_RATCHET.inv())
            rig.manager.sendReaction("m2", "👍", recipientId = rig.bob.nodeId)
            advanceUntilIdle()
            assertTrue(rig.sentChatFrames().isEmpty())
            assertEquals("the v1 peer's legacy frame", 1, rig.sentReactionFrames().size)
            assertEquals(1L, rig.metrics.seals().reactionsSealedFallback)
        }

    @Test
    fun anOversizedReactionIsRefusedBeforeItTouchesTheRowOrTheWire() =
        runTest(UnconfinedTestDispatcher()) {
            // The picker can't produce one, but the debug bridge can: past TextLimits.REACTION the manager
            // logs and ignores — no optimistic row, no frame of either form, no counter.
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)

            rig.manager.sendReaction("m1", "👍".repeat(17), recipientId = rig.bob.nodeId)
            rig.manager.sendReaction("m1", " ", recipientId = rig.bob.nodeId)
            advanceUntilIdle()

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            assertTrue(rig.sentChatFrames().isEmpty())
            assertTrue(rig.sentReactionFrames().isEmpty())
            assertEquals(0L, rig.metrics.seals().reactionsSealed)
            assertEquals(0L, rig.metrics.seals().reactionsSealedFallback)
        }

    @Test
    fun aReactionAddressedToARoomIdIsRefusedBeforeItTouchesTheRowOrTheWire() =
        runTest(UnconfinedTestDispatcher()) {
            // A room id is no peer: nothing to seal for, so it used to reach the cleartext flood and name a commons
            // message (or a Meshtastic room post) to every node in range.
            val rig = Rig(backgroundScope)

            rig.manager.sendReaction("m1", "👍", recipientId = Conversations.COMMONS_PREFIX + "ab".repeat(32))
            rig.manager.sendReaction("m2", "👍", recipientId = Conversations.MESHTASTIC)
            advanceUntilIdle()

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            assertTrue(rig.sentChatFrames().isEmpty())
            assertTrue(rig.sentReactionFrames().isEmpty())
            assertEquals(0L, rig.metrics.seals().reactionsSealedFallback)
        }

    @Test
    fun theLongestRgiSequenceRidesSealedVerbatim() =
        runTest(UnconfinedTestDispatcher()) {
            // An open emoji set is no wire change: a 10-code-point ZWJ sequence is just a longer string.
            val rig = Rig(backgroundScope)
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)
            val kiss = "\uD83D\uDC69\uD83C\uDFFD\u200D\u2764\uFE0F\u200D\uD83D\uDC8B\u200D\uD83D\uDC68\uD83C\uDFFC"

            rig.manager.sendReaction("m1", kiss, recipientId = rig.bob.nodeId)
            advanceUntilIdle()

            // Every write of our row carries the frame's stamp: the tap's, and the seal's own unit's, last-writer-wins.
            val ours = ReactionEntity("m1", rig.me.nodeId, kiss, rig.now)
            coVerify(atLeast = 1) { rig.reactions.apply(ours) }
            coVerify(exactly = 0) { rig.reactions.apply(match { it.messageId == "m1" && it != ours }) }
            assertTrue(rig.sentReactionFrames().isEmpty())
            assertEquals(1, rig.sentChatFrames().size)
            assertEquals(1L, rig.metrics.seals().reactionsSealed)
        }

    // --- Ask before large Bluetooth-only downloads (ADR 2026-10.js2p) ---

    /**
     * One row naming [hash], by [sender], in [conversationId]: a room's by default, which is never a message request (#282),
     * so a case about something else is not held by one.
     */
    private fun missing(
        hash: String,
        sender: String,
        size: Long?,
        approved: Boolean = false,
        conversationId: String = Conversations.NEARBY,
    ) = MissingAttachment(
        hash,
        sender,
        listOf(AttachmentFetchRow(hash, sender, size, approved, own = false, conversationId = conversationId)),
    )

    /** Every blob request the manager sent, as (to, content). */
    private fun Rig.blobAsks(): List<Pair<String?, BlobReqContent>> =
        transport.sent.mapNotNull { (wire, to) ->
            WireCodec
                .decodeEnvelope(wire.signed)
                ?.takeIf { it.type == FrameType.BLOB_REQ }
                ?.let { env -> WireCodec.decodePayload<BlobReqContent>(env.payload)?.let { to?.nodeId to it } }
        }

    /**
     * The distinct hashes asked for. A start-up with a link already up re-arms three times — the limit collector's first
     * value, the acceptance collector's first value (#282) and the newcomer's pass, whose `linked` + `reask` may ask the
     * author again — so a wait counts hashes, never asks.
     */
    private fun Rig.askedHashes(): Set<String> = blobAsks().mapTo(HashSet()) { it.second.hash }

    /**
     * Counts the re-arms that reached their wants, through [MeshManager.beforeRewantApplies]. Installed before `start()`,
     * so [awaitStartupReArms] can tell when both start-up passes have run.
     */
    private fun Rig.countReArms(): AtomicInteger = AtomicInteger().also { n -> manager.beforeRewantApplies = { n.incrementAndGet() } }

    /**
     * Returns once the three start-up re-arms (the limit collector's first value, the acceptance collector's first value
     * and the newcomer's pass) have applied their wants, so a "held" read sees every pass and not only the first. Three
     * have entered the lock; the re-offer's own re-arm queues behind the third and runs only after its wants applied — and
     * is one more pass the hold must survive.
     */
    private suspend fun Rig.awaitStartupReArms(passes: AtomicInteger) {
        await(3) { passes.get() }
        manager.reofferToNeighbors()
    }

    @Test
    fun startupSweepsPinsWhoseMessageIsGoneOrWhoseSenderIsBlocked() =
        runTest(UnconfinedTestDispatcher()) {
            // ADR 2026-10.2r7e: the pins table has no FK cascade, so the startup sweep beside the reactions' reclaims a
            // pin whose message went (a deleted thread, a retention trim) and one a block path left on a blocked sender.
            val rig = Rig(backgroundScope)
            val messages = rig.db.messageDao()
            messages.upsert(MessageEntity(id = "kept", senderId = "bob", conversationId = "bob", body = "hi", sentAt = 1L))
            messages.upsert(MessageEntity(id = "blocked", senderId = "mallory", conversationId = "g-x", body = "spam", sentAt = 1L))
            listOf("kept", "blocked", "gone").forEach { rig.db.pinDao().insert(PinEntity(it, pinnedAt = 1L)) }
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf("mallory"))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())

            rig.manager.start()
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(AWAIT_MS) { while (rig.db.pinDao().isPinned("gone")) delay(POLL_MS) }
            }

            val left = listOf("kept", "blocked", "gone").filter { rig.db.pinDao().isPinned(it) }
            assertEquals("pins left after the startup sweep", listOf("kept"), left)
            rig.manager.stop()
        }

    // --- Who hears TAG_NEXT (ADR 2026-11.xp6d, step 5b's W5) ---

    /** The block-list inputs [MeshManager.hearsTagNext] reads, as drivable flows; [tags] emits nothing until a test says. */
    private class TagNextInputs(
        val blocked: MutableStateFlow<Set<String>> = MutableStateFlow(setOf("mallory")),
        val tags: MutableSharedFlow<Set<String>> = MutableSharedFlow(replay = 1),
        val pinned: MutableStateFlow<List<PeerEntity>> = MutableStateFlow(listOf(PeerEntity("trent", deviceTag = "tag-t"))),
    )

    private fun Rig.stubTagNext(inputs: TagNextInputs = TagNextInputs()): TagNextInputs {
        coEvery { settings.blockedNodeIds } returns inputs.blocked
        coEvery { settings.blockedDeviceTags } returns inputs.tags
        // The keyed query over the drivable table: the ids pinned under the asked tags, re-run on every table change.
        every { peers.observeNodeIdsWithDeviceTags(any()) } answers {
            val tags = firstArg<Set<String>>()
            inputs.pinned.map { rows -> rows.filter { it.deviceTag in tags }.mapTo(HashSet()) { it.nodeId } }
        }
        stubProfileState(MutableStateFlow(0L))
        coEvery { groups.observeGroups() } returns flowOf(emptyList())
        return inputs
    }

    private suspend fun awaitTrue(
        message: String = "the condition never held",
        what: suspend () -> Boolean,
    ) {
        val held = withContext(Dispatchers.Default) { withTimeoutOrNull(AWAIT_MS) { while (!what()) delay(POLL_MS) } } != null
        assertTrue(message, held)
    }

    /**
     * The radio's `TAG_NEXT` predicate is the manager's: no until the session has read the block list, then never to a
     * blocked node id, an id whose pinned device tag is blocked, or one pinned under a blocked tag after the block.
     */
    @Test
    fun tagNextIsRefusedBeforeTheBlockListIsReadAndToABlockedOrTagBlockedId() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val inputs = rig.stubTagNext()
            assertFalse("nothing read before a start", rig.manager.hearsTagNext("stranger"))

            rig.manager.start()
            val hears = checkNotNull(rig.transport.tagNext) { "the start installs the predicate" }
            assertFalse("the device-tag block list is not read yet", hears("stranger"))

            inputs.tags.emit(setOf("tag-t"))
            awaitTrue { hears("stranger") }
            assertFalse("a blocked node id", hears("mallory"))
            assertFalse("a node whose pinned device tag is blocked", hears("trent"))
            assertTrue(hears("ursula"))

            // Ursula is pinned later under the blocked tag: the peer table's change re-reads it.
            inputs.pinned.value = inputs.pinned.value + PeerEntity("ursula", deviceTag = "tag-t")
            awaitTrue { !hears("ursula") }
            inputs.blocked.value = setOf("mallory", "victor")
            awaitTrue { !hears("victor") }
            rig.manager.stop()
        }

    /**
     * A new session starts with both halves unread ([MeshManager.clearOwnPresenceKey]): the radio is handed no key, and
     * `TAG_NEXT` goes to no one until this session has read the block list again and the key engine's first pass has run.
     * The second session's engine pass runs while its block list is still unread: the last session's list (which allowed
     * the stranger) must not answer for it.
     */
    @Test
    fun aNewSessionRefusesTagNextUntilItReadsTheBlockListAndTheEngineHasPassed() =
        runTest(UnconfinedTestDispatcher()) {
            val secondPass = CompletableDeferred<Unit>()
            val session = AtomicInteger()
            val contacts = mockk<DirectContacts>()
            every { contacts.sets() } returns MutableStateFlow(emptySet())
            every { contacts.observe() } returns MutableStateFlow(emptySet())
            coEvery { contacts.read() } coAnswers {
                if (session.get() > 1) secondPass.await()
                emptySet()
            }
            val rig = Rig(backgroundScope, directContacts = contacts)
            rig.stubKeyGenerations()
            rig.stubTagNext(TagNextInputs(tags = MutableSharedFlow<Set<String>>(replay = 1).apply { tryEmit(emptySet()) }))
            session.set(1)
            rig.manager.start()
            awaitTrue { rig.transport.tagNext?.invoke("stranger") == true }
            awaitTrue { rig.transport.ownKeysHanded.any { it != null } }
            rig.manager.stop()

            // This session's device-tag list says nothing until the test emits: only the start's reset can make the
            // predicate say no once the engine has passed, since the last session's list and departures both allowed it.
            val later = MutableSharedFlow<Set<String>>(replay = 1)
            coEvery { rig.settings.blockedDeviceTags } returns later
            val handedBefore = rig.transport.ownKeysHanded.size
            session.set(2)
            rig.manager.start()
            val hears = checkNotNull(rig.transport.tagNext)
            assertNull("the radio is handed no key at the start", rig.transport.ownKeysHanded[handedBefore])
            assertFalse("neither half read yet", hears("stranger"))
            assertTrue(
                "no key before the engine's pass",
                rig.transport.ownKeysHanded
                    .drop(handedBefore)
                    .all { it == null },
            )

            secondPass.complete(Unit)
            awaitTrue {
                rig.transport.ownKeysHanded
                    .drop(handedBefore)
                    .any { it != null }
            }
            assertFalse("the engine has passed, this session's block list is unread", hears("stranger"))

            later.emit(emptySet())
            awaitTrue { hears("stranger") }
            assertFalse(hears("mallory"))
            rig.manager.stop()
        }

    /**
     * A manager running a real key engine over a direct-contact set the test drives: `sets()` (the trigger's stream),
     * `read()` (what a pass reads, holdable just after it read) and a mint that can be made to fail once.
     */
    private inner class KeyTriggerRig(
        scope: CoroutineScope,
    ) {
        val roots = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val direct = AtomicReference(setOf("bob"))
        val sets = MutableSharedFlow<Set<String>>(replay = 1).apply { tryEmit(setOf("bob")) }
        val failNextMint = AtomicBoolean()

        /**
         * Armed: the next read() that sees carol completes the first once it has read, and returns only when the second
         * completes. A read without her (a pass another trigger started first) passes, so the hold lands on the root pass.
         */
        @Volatile
        var holdNextRead: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null
        private val contacts =
            mockk<DirectContacts>().also { contacts ->
                every { contacts.sets() } returns sets
                every { contacts.observe() } returns sets.distinctUntilChanged()
                coEvery { contacts.read() } coAnswers {
                    val read = direct.get()
                    if ("carol" in read) {
                        holdNextRead?.let { (reached, release) ->
                            holdNextRead = null
                            reached.complete(Unit)
                            release.await()
                        }
                    }
                    read
                }
            }
        val rig = Rig(scope, rootChanges = roots, directContacts = contacts)
        private val keys = PresenceKeyRepository(rig.db)

        /** Starts the manager and returns the generation of the first key it hands the radio. */
        suspend fun start(): Long {
            rig.stubKeyGenerations(failNextMint)
            rig.stubTagNext()
            rig.manager.start()
            awaitTrue { rig.transport.ownKeysHanded.any { it != null } }
            return checkNotNull(rig.transport.ownKeysHanded.last { it != null }).generation
        }

        suspend fun audience(): Set<String>? = PresenceKeyPolicy.keysOf(keys.ownKeys()).current?.audience

        /** A root change runs a pass that reads {bob, carol}: she joins the key's audience. The contacts flow never saw her. */
        suspend fun carolJoinsByARootPass() {
            direct.set(setOf("bob", "carol"))
            roots.emit("carol")
        }

        /** Waits for a key newer than [first] at the radio, and checks the fresh pair names bob alone. */
        suspend fun awaitFreshPairWithoutCarol(
            first: Long,
            why: String,
        ) {
            awaitTrue(why) {
                rig.transport.ownKeysHanded
                    .lastOrNull { it != null }
                    ?.generation
                    ?.let { it > first } == true
            }
            assertEquals("the fresh pair names bob alone", setOf("bob"), audience())
            rig.manager.stop()
        }
    }

    /**
     * The removal's trigger compares with what the engine last acted on, never with a deduplicated flow's own last value
     * (knit-next #285, step 5b). The engine reads {bob, carol} through another trigger while the contacts flow, its query
     * lagging, never computed carol: its next set after the removal is {bob}, equal to `DirectContacts.observe`'s last
     * emission, which would drop it. `sets()` emits it, it differs from the engine's last read, and a pass runs.
     */
    @Test
    fun aRemovalTheContactsFlowNeverSawStillRunsAPassThatRotates() =
        runTest(UnconfinedTestDispatcher()) {
            val k = KeyTriggerRig(backgroundScope)
            val first = k.start()
            k.carolJoinsByARootPass()
            awaitTrue { k.audience()?.contains("carol") == true }

            k.direct.set(setOf("bob"))
            k.sets.emit(setOf("bob"))
            k.awaitFreshPairWithoutCarol(first, "no pass followed a removal the contacts flow's dedup would drop")
        }

    /**
     * A removal while a pass that read the contact runs (security's race): the pass reads {bob, carol}, carol is removed
     * and `sets()` emits {bob}, equal to what the last completed pass acted on, then the pass ends and hands carol the
     * key. The engine records what it acted on only when the pass ends, and the watcher re-compares then: a pass follows.
     */
    @Test
    fun aRemovalWhileAPassThatReadTheContactRunsIsFollowedByAPass() =
        runTest(UnconfinedTestDispatcher()) {
            val k = KeyTriggerRig(backgroundScope)
            val first = k.start()
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            k.holdNextRead = reached to release
            k.carolJoinsByARootPass()
            awaitTrue { reached.isCompleted } // the root pass has read {bob, carol} and has not acted yet

            k.direct.set(setOf("bob"))
            k.sets.emit(setOf("bob"))
            release.complete(Unit)
            k.awaitFreshPairWithoutCarol(first, "a removal that raced a pass's read waited for a heal")
        }

    /** A pass that throws after its read records nothing it read: the trigger's next set kicks again. */
    @Test
    fun aPassThatThrowsAfterItsReadIsFollowedByAnother() =
        runTest(UnconfinedTestDispatcher()) {
            val k = KeyTriggerRig(backgroundScope)
            val first = k.start()
            k.carolJoinsByARootPass()
            awaitTrue { k.audience()?.contains("carol") == true }

            k.failNextMint.set(true)
            k.direct.set(setOf("bob"))
            k.sets.emit(setOf("bob")) // the removal's pass reads {bob}, then its fresh pair's mint throws
            awaitTrue { !k.failNextMint.get() }
            k.sets.emit(setOf("bob")) // a later write that recomputes the same set
            k.awaitFreshPairWithoutCarol(first, "a removal whose pass threw waited for a heal")
        }

    /**
     * The radio's pass requester (a stale mark, ADR 2026-11.xp6d step 5b) runs one engine pass on the session: the engine
     * reads the contacts again. A request from a radio that outlived its session throws nothing, and the next start installs
     * the requester anew.
     */
    @Test
    fun theRadiosPassRequesterRunsAnEnginePassOnTheSession() =
        runTest(UnconfinedTestDispatcher()) {
            val reads = AtomicInteger()
            val contacts = mockk<DirectContacts>()
            // A feed that never emits: no contacts kick can stand in for the requester's pass, whatever the schedule.
            every { contacts.sets() } returns MutableSharedFlow()
            every { contacts.observe() } returns MutableSharedFlow()
            coEvery { contacts.read() } coAnswers {
                reads.incrementAndGet()
                setOf("bob")
            }
            val rig = Rig(backgroundScope, directContacts = contacts)
            rig.stubKeyGenerations()
            rig.stubTagNext()
            rig.manager.start()
            awaitTrue { rig.transport.ownKeysHanded.any { it != null } }
            val request = checkNotNull(rig.transport.passRequester) { "no requester installed at the start" }

            val before = reads.get()
            request()
            awaitTrue("the requester ran no pass") { reads.get() > before }

            rig.manager.stop()
            val stopped = reads.get()
            request() // a request from a radio that outlived its session
            rig.transport.passRequester = null
            rig.manager.start()
            assertNotNull("the next start installs the requester again", rig.transport.passRequester)
            awaitTrue { reads.get() > stopped } // the new session's own passes
            rig.manager.stop()
        }

    /** The settings a key engine mints by: its last generation, read back as written; [failNext] fails one read. */
    private fun Rig.stubKeyGenerations(failNext: AtomicBoolean = AtomicBoolean()) {
        val last = AtomicLong()
        coEvery { settings.presenceKeyLastGeneration() } answers {
            check(!failNext.getAndSet(false)) { "the store refused the read" }
            last.get()
        }
        coEvery { settings.setPresenceKeyLastGeneration(any()) } answers {
            last.set(firstArg())
            emptyPreferences()
        }
    }

    // --- The block list's presentation hooks (ADR 2026-11.nsbf, #249) ---

    /** Backs [Rig.peers]' row reads and writes with a map, so a hook's write is what the next read sees. */
    private fun Rig.peerRows(vararg rows: PeerEntity): ConcurrentHashMap<String, PeerEntity> {
        val map = ConcurrentHashMap<String, PeerEntity>()
        rows.forEach { map[it.nodeId] = it }
        coEvery { peers.find(any()) } answers { map[firstArg()] }
        coEvery { peers.upsert(any()) } answers { map[firstArg<PeerEntity>().nodeId] = firstArg() }
        return map
    }

    /**
     * The block list the rig's settings serve. The manager's watch took this very flow when it was built, so a test
     * changes the list by setting it, never by stubbing a new one.
     */
    @Suppress("UNCHECKED_CAST")
    private fun Rig.blockList(): MutableStateFlow<Set<String>> = settings.blockedNodeIds as MutableStateFlow<Set<String>>

    /**
     * Starts the manager and returns once the block-list watch holds its baseline and the start's storage sweep has run
     * (the first re-arm follows it), so a list change after this is the watch's alone to act on.
     */
    private suspend fun Rig.startPastTheSweep() {
        val passes = countReArms()
        manager.start()
        await(1) { passes.get() }
        await(1) { if (manager.blockListWatch.ready.value) 1 else 0 }
    }

    /** Holds a signed profile of Bob's at version 10 as his proof of key (`peer_profiles`), what an unblock re-applies. */
    private fun Rig.holdProfile(
        name: String,
        status: String,
    ) {
        val held =
            RelayEnvelope(
                type = FrameType.PROFILE,
                id = "profile-held",
                senderId = bob.nodeId,
                sentAt = 10L,
                payload = WireCodec.encodePayload(ProfileContent(name = name, status = status, pubKey = bob.bundle.encoded, version = 10L)),
            )
        val signed = WireCodec.encodeEnvelope(held)
        coEvery { peers.profileFrame(bob.nodeId) } returns WireEnvelope(relay = false, sig = bob.crypto.signRaw(signed), signed = signed)
    }

    @Test
    fun anUnblockMadeWhileTheMeshWasStoppedIsReappliedAtStart() =
        runTest(UnconfinedTestDispatcher()) {
            // Contract revision 2: the watch's first value is diffed against the list it last acted on, kept outside Room.
            val rig = Rig(backgroundScope)
            rig.blockList().value = emptySet()
            rig.blockState.actedOn.value = setOf(rig.bob.nodeId)
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            val rows = rig.peerRows(PeerEntity(nodeId = rig.bob.nodeId, pubKey = rig.bob.bundle.encoded, name = "Old", updatedAt = 10L))
            rig.holdProfile(name = "New", status = "away")

            rig.startPastTheSweep()
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(AWAIT_MS) { while (rows.getValue(rig.bob.nodeId).name != "New") delay(POLL_MS) }
            }

            assertEquals("New", rows.getValue(rig.bob.nodeId).name)
            assertEquals("what was acted on is recorded", emptySet<String>(), rig.blockState.actedOn.value)
            rig.manager.stop()
        }

    @Test
    fun aBlockClearsTheFaceAndReleasesItsBytes() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val blocked = rig.blockList().apply { value = emptySet<String>() }
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            val rows = rig.peerRows(PeerEntity(nodeId = rig.bob.nodeId, pubKey = rig.bob.bundle.encoded, name = "Bob", avatarHash = "face"))
            rig.startPastTheSweep()

            blocked.value = setOf(rig.bob.nodeId)
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(AWAIT_MS) { while (rows.getValue(rig.bob.nodeId).avatarHash != null) delay(POLL_MS) }
            }

            assertNull("their face draws as the monogram", rows.getValue(rig.bob.nodeId).avatarHash)
            assertEquals("their name stays", "Bob", rows.getValue(rig.bob.nodeId).name)
            // Released through the safe path: a message, a group photo, another row or a carried frame naming the bytes
            // keeps them (BlobRepositoryTest's `keeps a blob referenced by a message attachment`).
            coVerify(timeout = AWAIT_MS) { rig.blobs.deleteIfUnreferenced("face") }
            rig.manager.stop()
        }

    @Test
    fun anUnblockReappliesTheHeldProfile() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val blocked = rig.blockList().apply { value = setOf(rig.bob.nodeId) }
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            val rows = rig.peerRows(PeerEntity(nodeId = rig.bob.nodeId, pubKey = rig.bob.bundle.encoded, name = "Old", updatedAt = 10L))
            rig.holdProfile(name = "New", status = "away")
            rig.startPastTheSweep()

            blocked.value = emptySet()
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(AWAIT_MS) { while (rows.getValue(rig.bob.nodeId).name != "New") delay(POLL_MS) }
            }

            assertEquals("New", rows.getValue(rig.bob.nodeId).name)
            assertEquals("away", rows.getValue(rig.bob.nodeId).status)
            rig.manager.stop()
        }

    @Test
    fun theStorageSweepClearsABlockedRowsFace() =
        runTest(UnconfinedTestDispatcher()) {
            // The backstop for a block made on any path while nothing watched: here, before the session started.
            val rig = Rig(backgroundScope)
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(rig.bob.nodeId))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            val rows = rig.peerRows(PeerEntity(nodeId = rig.bob.nodeId, pubKey = rig.bob.bundle.encoded, name = "Bob", avatarHash = "face"))

            rig.manager.sweepLocalStorage()

            assertNull(rows.getValue(rig.bob.nodeId).avatarHash)
            coVerify(exactly = 1) { rig.blobs.deleteIfUnreferenced("face") }
        }

    @Test
    fun theDatabaseReArmHoldsAnAttachmentOverTheLimitToWifiAwareAndChoosingNeverFetchesItAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val author = "author-node"
            rig.bluetoothDownloadLimit.value = 1_000_000L
            coEvery { rig.messages.attachmentsNeedingFetch(any()) } returns
                listOf(
                    missing("big", author, 2_000_000L),
                    missing("tapped", author, 2_000_000L, approved = true),
                    missing("small", author, 400_000L),
                    // A stranger's row naming it with an inflated size: the contact's row, declaring nothing, fetches it.
                    MissingAttachment(
                        "shared",
                        author,
                        listOf(
                            AttachmentFetchRow("shared", author, null, false, false, conversationId = Conversations.NEARBY),
                            AttachmentFetchRow("shared", "x", 9_000_000L, false, false, conversationId = Conversations.NEARBY),
                        ),
                    ),
                )
            rig.transport.nearby.value = setOf(Peer(author)) // a Bluetooth link only: no Wi-Fi Aware route
            rig.stubProfileState(MutableStateFlow(0L)) // start() reads the profile settings too
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList()) // the startup storage sweep's read

            val passes = rig.countReArms()
            rig.manager.start()
            rig.await(3) { rig.askedHashes().size }
            rig.awaitStartupReArms(passes)
            assertEquals(
                "the tapped, the small and the shared one asked plain; the large one not at all",
                setOf("tapped", "small", "shared"),
                rig.blobAsks().mapTo(HashSet()) { it.second.hash },
            )
            assertTrue(rig.blobAsks().none { it.second.fastOnly != null })

            rig.bluetoothDownloadLimit.value = null // the user chose "Never ask"
            rig.await(4) { rig.askedHashes().size }
            assertEquals(
                author to BlobReqContent("big", pull = BlobExchange.PULL_BUDGET),
                rig.blobAsks().first { it.second.hash == "big" },
            )
            rig.manager.stop()
        }

    @Test
    fun theDatabaseReArmWantsTheAdvertisedFacesOfThePeersItHasAReasonToShow() =
        runTest(UnconfinedTestDispatcher()) {
            // ADR 2026-11.4ckq, #258: the row is the durable want, bounded to contacts, co-members, conversations and the
            // recently heard, at most 64, never a blocked peer.
            val rig = Rig(backgroundScope)
            val author = "author-node"
            val member = "member-node"
            coEvery { rig.messages.attachmentsNeedingFetch(any()) } returns listOf(missing("att", author, null))
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf("mallory"))
            coEvery { rig.groups.active() } returns
                listOf(
                    GroupEntity(
                        groupId = "g-1",
                        name = "G",
                        members = GroupMembersStore.encode(listOf(rig.me.nodeId, member)),
                        createdBy = member,
                        createdAt = 0L,
                    ),
                )
            coEvery { rig.peers.facesNeedingFetch(any(), any(), any(), any(), any()) } returns
                // The refused one first: broken seeding would ask it before the face, so the wait below cannot miss it.
                listOf(PeerAdvertised(author, "refused"), PeerAdvertised(author, "face"))
            // Refused over its ceiling in an earlier session: seeded at the start, never wanted (ADR 2026-11.4ckq).
            coEvery { rig.blobs.photoRefusals() } returns listOf("refused")
            coEvery { rig.blobs.holderMarks() } returns emptyList()
            rig.transport.nearby.value = setOf(Peer(author))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId, "g-group"))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())

            rig.manager.start()
            rig.await(2) { rig.askedHashes().size }
            assertEquals("the attachment and the face, never the refused one", setOf("att", "face"), rig.askedHashes())
            assertTrue("each asked of its author", rig.blobAsks().all { it.first == author })
            coVerify {
                rig.peers.facesNeedingFetch(
                    setOf(rig.bob.nodeId, member),
                    setOf("mallory"),
                    true,
                    rig.clockNow - 24 * 60 * 60_000L,
                    64,
                )
            }
            coVerify { rig.peers.clearDanglingFaces() }
            rig.manager.stop()
        }

    @Test
    fun theReArmCarriesADmsCustodyWindowAsItsAsksDeadlineAndNoneForAGroupsRow() =
        runTest(UnconfinedTestDispatcher()) {
            // #195, ADR 2026-10.2drc: the deadline is the latest DM row's sentAt plus custody's TTL; a group's row has none.
            val rig = Rig(backgroundScope)
            val author = "author-node"
            val sentAt = 1_000_000L
            coEvery { rig.messages.attachmentsNeedingFetch(any()) } returns
                listOf(
                    MissingAttachment(
                        "dm",
                        author,
                        listOf(
                            AttachmentFetchRow("dm", author, null, false, false, frameSentAt = sentAt, dm = true, conversationId = author),
                        ),
                    ),
                    MissingAttachment(
                        "group",
                        author,
                        listOf(
                            AttachmentFetchRow(
                                "group",
                                author,
                                null,
                                false,
                                false,
                                frameSentAt = sentAt,
                                dm = false,
                                conversationId = GROUP_THREAD,
                            ),
                        ),
                    ),
                )
            rig.transport.nearby.value = setOf(Peer(author))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            // Both threads accepted: neither row is a message request held back (#282).
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(author, GROUP_THREAD))

            rig.manager.start()
            rig.await(2) { rig.askedHashes().size }
            val asks = rig.blobAsks().associate { it.second.hash to it.second }
            assertEquals(sentAt + ForwardRepository.DEFAULT_TTL_MS, asks.getValue("dm").until)
            assertEquals(null, asks.getValue("group").until)
            assertEquals(BlobExchange.PULL_BUDGET, asks.getValue("dm").pull)
            rig.manager.stop()
        }

    @Test
    fun aCarrierPullsADmsPictureThroughForItsCustodyWindowAndAGroupsWithoutOne() =
        runTest(UnconfinedTestDispatcher()) {
            // #195's review: a carrier's want of a DM's picture once had no deadline. It keys on the frame's own sentAt,
            // frame-global, so every carrier stops pulling it through at the same moment.
            val rig = Rig(backgroundScope)
            val author = "author-node"
            val sentAt = 1_000_000L
            rig.forwardStore.carried =
                listOf(
                    CarriedAttachment("dm", recipientId = "carol", carriedAt = 0L, senderId = author, sentAt = sentAt),
                    CarriedAttachment("group", recipientId = null, carriedAt = 0L, senderId = author, groupId = "g-1", sentAt = sentAt),
                )
            rig.transport.nearby.value = setOf(Peer(author))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())

            rig.manager.start()
            rig.await(2) { rig.askedHashes().size }
            val asks = rig.blobAsks().associate { it.second.hash to it.second }
            assertEquals(sentAt + ForwardRepository.DEFAULT_TTL_MS, asks.getValue("dm").until)
            assertEquals(null, asks.getValue("group").until)
            rig.manager.stop()
        }

    @Test
    fun anUnopenedCarriedAttachmentIsFastOnlyOnlyWhenEveryFrameNamingItIsOurs() =
        runTest(UnconfinedTestDispatcher()) {
            // Round 3 of ADR 2026-10.js2p's review: a stranger's DM to us naming a hash we carry for somebody else must
            // not make our carrier pull Wi-Fi Aware only. Folded as the rows are: it can lift the gate, never impose it.
            val rig = Rig(backgroundScope)
            val author = "author-node"
            val me = rig.me.nodeId
            rig.bluetoothDownloadLimit.value = 1_000_000L
            rig.forwardStore.carried =
                listOf(
                    CarriedAttachment("ours", recipientId = me, carriedAt = 0L, senderId = author),
                    CarriedAttachment("carried", recipientId = "carol", carriedAt = 0L, senderId = author),
                    CarriedAttachment("carried", recipientId = me, carriedAt = 0L, senderId = "stranger"),
                )
            rig.transport.nearby.value = setOf(Peer(author))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())

            val passes = rig.countReArms()
            rig.manager.start()
            rig.await(1) { rig.askedHashes().size }
            rig.awaitStartupReArms(passes)
            assertEquals(
                "the carrier pull stays plain; the unopened DM to us is held",
                setOf("carried"),
                rig.blobAsks().mapTo(HashSet()) {
                    it.second.hash
                },
            )
            rig.manager.stop()
        }

    @Test
    fun aRequestGroupFrameNamingAThirdMemberIsACarrierPullTheFastOnlyHoldLeavesPlain() =
        runTest(UnconfinedTestDispatcher()) {
            // #291 (the blobs-reviewer's N1 on #282): a stranger's group naming a third member, not accepted, is that member's
            // carrier copy, which `onCarriedFrame` pulls plain (`RequestHold.carriedForOthers`). Under a Bluetooth limit the
            // re-arm's fast-only hold once counted it as ours and re-held that pull. Two controls stay held: the stranger's
            // unopened DM to us (a message request), and an accepted group's unopened frame (ours, its size still sealed).
            val rig = Rig(backgroundScope)
            val stranger = "stranger-node"
            val bob = "bob-node"
            val me = rig.me.nodeId
            val requestGroup = Conversations.groupIdFor(listOf(me, stranger, "carol"))
            val acceptedGroup = Conversations.groupIdFor(listOf(me, bob, "carol"))
            rig.bluetoothDownloadLimit.value = 1_000_000L
            rig.forwardStore.carried =
                listOf(
                    CarriedAttachment(
                        "third",
                        recipientId = null,
                        carriedAt = 0L,
                        senderId = stranger,
                        groupId = requestGroup,
                        member = true,
                        roster = setOf(me, stranger, "carol"),
                    ),
                    CarriedAttachment("request-dm", recipientId = me, carriedAt = 0L, senderId = stranger),
                    CarriedAttachment(
                        "ours-sealed",
                        recipientId = null,
                        carriedAt = 0L,
                        senderId = bob,
                        groupId = acceptedGroup,
                        member = true,
                        roster = setOf(me, bob, "carol"),
                    ),
                )
            rig.transport.nearby.value = setOf(Peer(stranger), Peer(bob))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(acceptedGroup)) // after the profile's stubs

            val passes = rig.countReArms()
            rig.manager.start()
            // The ask is the behaviour under test, so the wait falls through to the assertion rather than timing out: a held
            // carrier pull fails as `expected:<[third]> but was:<[]>`, naming the hash.
            withContext(Dispatchers.Default) { withTimeoutOrNull(AWAIT_MS) { while (rig.askedHashes().isEmpty()) delay(POLL_MS) } }
            rig.awaitStartupReArms(passes)
            assertEquals("the carrier pull is asked; the request DM and our sealed frame are held", setOf("third"), rig.askedHashes())
            rig.manager.stop()
        }

    @Test
    fun theReArmHoldsAMessageRequestsRowsAndItsFramesToUsAndAsksTheRest() =
        runTest(UnconfinedTestDispatcher()) {
            // #282: a stranger's row, and a custodied frame of theirs addressed to us that no row names yet, wait for the
            // acceptance; a contact's row and a frame we carry for somebody else are asked for as before.
            val rig = Rig(backgroundScope)
            val stranger = "stranger-node"
            val bob = "bob-node"
            val me = rig.me.nodeId
            coEvery { rig.messages.attachmentsNeedingFetch(any()) } returns
                listOf(
                    missing("request-row", stranger, null, conversationId = stranger),
                    missing("contact-row", bob, null, conversationId = bob),
                )
            rig.forwardStore.carried =
                listOf(
                    CarriedAttachment("request-frame", recipientId = me, carriedAt = 0L, senderId = stranger),
                    CarriedAttachment("carried", recipientId = "carol", carriedAt = 0L, senderId = stranger),
                )
            rig.transport.nearby.value = setOf(Peer(stranger), Peer(bob))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(bob)) // after the profile's stubs

            val passes = rig.countReArms()
            rig.manager.start()
            rig.await(2) { rig.askedHashes().size }
            rig.awaitStartupReArms(passes)
            assertEquals("the contact's row and the carrier's pull", setOf("contact-row", "carried"), rig.askedHashes())
            assertEquals(setOf("contact-row", "carried"), rig.manager.wantedBlobs())
            rig.manager.stop()
        }

    @Test
    fun anAskForAParkedRequestsAttachmentNoRowNamesIsHeldByItsCustodiedFrames() =
        runTest(UnconfinedTestDispatcher()) {
            // #282: a stranger's frame to us waiting on its key is custodied before any row names its hash, so the echo of a
            // carrier's ask falls back to custody's frames — as the re-arm's carried half folds them — and declines it. A
            // hash we carry for somebody else, or one a contact sent us, is still echoed.
            val rig = Rig(backgroundScope)
            val me = rig.me.nodeId
            val stranger = "stranger-node"
            val bob = "bob-node"
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(bob))
            coEvery { rig.messages.attachmentFetchRows(any(), any()) } returns emptyList()
            rig.forwardStore.carried =
                listOf(
                    CarriedAttachment("parked-dm", recipientId = me, carriedAt = 0L, senderId = stranger),
                    CarriedAttachment("parked-group", null, 0L, stranger, GROUP_THREAD, roster = setOf(me, stranger)),
                    CarriedAttachment("carried", recipientId = "carol", carriedAt = 0L, senderId = stranger),
                    CarriedAttachment("contacts", recipientId = me, carriedAt = 0L, senderId = bob),
                    CarriedAttachment("contacts-group", null, 0L, bob, GROUP_THREAD, roster = setOf(me, bob)),
                )

            assertTrue("a stranger's DM to us", rig.manager.requestHeld("parked-dm"))
            assertTrue("a stranger's group frame we are a member of", rig.manager.requestHeld("parked-group"))
            assertFalse("a frame we carry for carol", rig.manager.requestHeld("carried"))
            assertFalse("a contact's DM", rig.manager.requestHeld("contacts"))
            assertFalse("a contact's group frame: its sender counts as the group's", rig.manager.requestHeld("contacts-group"))
            assertFalse("a hash nothing names", rig.manager.requestHeld("unknown"))
        }

    @Test
    fun aStrangersRequestNamingAThirdPartysPictureNeverStopsOurCarrierWork() =
        runTest(UnconfinedTestDispatcher()) {
            // #282's B4: a stranger's request row naming the hash of Alice→Bob's picture, which we carry, must not stop our
            // custody pull of it, nor our echo of Bob's ask: the hold covers our own pull for ourselves, nothing else.
            val rig = Rig(backgroundScope)
            val stranger = "stranger-node"
            val alice = "alice-node"
            val heldRow = missing("shared", stranger, null, conversationId = stranger)
            coEvery { rig.messages.attachmentsNeedingFetch(any()) } returns listOf(heldRow)
            coEvery { rig.messages.attachmentFetchRows("shared", any()) } returns heldRow.rows
            rig.forwardStore.carried = listOf(CarriedAttachment("shared", recipientId = "bob-node", carriedAt = 0L, senderId = alice))
            rig.transport.nearby.value = setOf(Peer(alice))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())

            rig.manager.start()
            rig.await(1) { rig.askedHashes().size }
            assertEquals(
                "the carrier's pull, asked of its author",
                alice to "shared",
                rig.blobAsks().first().let {
                    it.first to
                        it.second.hash
                },
            )
            assertFalse("and Bob's ask is echoed", rig.manager.requestHeld("shared"))
            assertEquals(BlobExchange.EchoGate.OPEN, rig.manager.echoGate("shared"))
            rig.manager.stop()
        }

    @Test
    fun anAskForAGroupsPhotoIsHeldUntilTheGroupIsAcceptedAndCappedAfter() =
        runTest(UnconfinedTestDispatcher()) {
            // #282's B5: a neighbour's ask for the photo only a request group decides makes no want of ours; an accepted
            // group's photo is echoed under the face ceiling, and any other hash as before.
            val rig = Rig(backgroundScope)

            fun group(
                id: String,
                photo: String,
            ) = GroupEntity(
                groupId = id,
                name = "",
                members = GroupMembersStore.encode(listOf(rig.me.nodeId, "x")),
                createdBy = "x",
                createdAt = 0L,
                photoHash = photo,
            )
            coEvery { rig.groups.active() } returns listOf(group(GROUP_THREAD, "request-photo"), group("g-known", "known-photo"))
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf("g-known"))
            coEvery { rig.messages.attachmentFetchRows(any(), any()) } returns emptyList()

            assertEquals(BlobExchange.EchoGate.HELD, rig.manager.echoGate("request-photo"))
            assertEquals(BlobExchange.EchoGate.PHOTO, rig.manager.echoGate("known-photo"))
            assertEquals(BlobExchange.EchoGate.OPEN, rig.manager.echoGate("anything-else"))
        }

    @Test
    fun theReArmWantsOnlyAnAcceptedGroupsPhotoAndUnderTheFaceCeiling() =
        runTest(UnconfinedTestDispatcher()) {
            // #282's B5 at the tick: a decided group photo not shown yet is a durable want (ADR 2026-09.nxcq) only for a group
            // that is accepted, and a photo's want is capped as a face's is.
            val rig = Rig(backgroundScope)
            val holder = "holder-node"

            fun group(
                id: String,
                photo: String,
            ) = GroupEntity(
                groupId = id,
                name = "",
                members = GroupMembersStore.encode(listOf(rig.me.nodeId, holder)),
                createdBy = holder,
                createdAt = 0L,
                photoHash = photo,
            )
            coEvery { rig.groups.photoHashesNeedingFetch() } returns listOf("req-photo", "known-photo")
            coEvery { rig.groups.active() } returns listOf(group(GROUP_THREAD, "req-photo"), group("g-known", "known-photo"))
            rig.transport.nearby.value = setOf(Peer(holder))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf("g-known")) // after the profile's stubs

            val passes = rig.countReArms()
            rig.manager.start()
            rig.await(1) { rig.askedHashes().size }
            rig.awaitStartupReArms(passes)
            assertEquals("only the accepted group's photo", setOf("known-photo"), rig.askedHashes())
            assertEquals("under the face ceiling", FileIntake.MAX_AVATAR_BYTES, rig.partials.capFor("known-photo"))
            rig.manager.stop()
        }

    @Test
    fun theRequestSweepRereadsAcceptanceJustBeforeItDrops() =
        runTest(UnconfinedTestDispatcher()) {
            // #282: the sweep lists a request's bytes, and the user accepts the request while it does. The drop is handed the
            // requests as they stand after that, so the repository's re-check keeps the newly accepted conversation's bytes.
            val rig = Rig(backgroundScope)
            val stranger = "stranger-node"
            val accepted = MutableStateFlow(emptySet<String>())
            coEvery { rig.settings.acceptedConversations } returns accepted
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            coEvery { rig.messages.distinctConversations() } returns listOf(stranger)
            coEvery { rig.blobs.requestOnlyBlobs(listOf(stranger), any()) } coAnswers {
                accepted.value = setOf(stranger) // the Accept lands while the bytes are listed
                listOf(RequestOnlyBlob("request-bytes", 4L, carried = false))
            }

            rig.manager.sweepLocalStorage()

            coVerify { rig.blobs.dropRequestOnly(listOf("request-bytes"), match { stranger !in it }, any()) }
            coVerify(exactly = 0) { rig.blobs.dropRequestOnly(any(), match { stranger in it }, any()) }
        }

    /**
     * The session set's answered-init record (contract §3): a request thread the retention sweep drops whole is a request
     * discarded, so the sweep has the writer forget that peer, a DM's id being its peer's node id. A group's id names no
     * peer and is left out. The writer is the real one over a recording store, whose forget predicate is read back.
     */
    @Test
    fun aSweepForgetsTheAnsweredInitsOfTheDmRequestThreadsItDroppedOnly() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val forgets = CopyOnWriteArrayList<(String) -> Boolean>()
            val writer = AnsweredInitWriter(backgroundScope, { _, _ -> }, { drop -> forgets += drop }, clock = { rig.now })
            val manager = rig.build(answeredInits = writer)
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            coEvery { rig.messages.sweepRetention(any(), any(), any()) } returns setOf("stranger-node", "g-strangers")

            manager.sweepLocalStorage()

            val drop = forgets.single()
            assertTrue("the dropped DM thread's peer is forgotten", drop("stranger-node"))
            assertFalse("a group id names no peer", drop("g-strangers"))
            assertFalse("nor anyone the sweep kept", drop(rig.bob.nodeId))
        }

    @Test
    fun acceptingARequestFetchesItsAttachmentWithoutATick() =
        runTest(UnconfinedTestDispatcher()) {
            // #282: the acceptance collector re-arms on the write itself; the 60 s tick runs on real time and never fires here.
            val rig = Rig(backgroundScope)
            val stranger = "stranger-node"
            val accepted = MutableStateFlow(emptySet<String>())
            coEvery { rig.messages.attachmentsNeedingFetch(any()) } returns
                listOf(missing("request-row", stranger, null, conversationId = stranger))
            rig.transport.nearby.value = setOf(Peer(stranger))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            coEvery { rig.settings.acceptedConversations } returns accepted // after the profile's stubs, which set their own

            val passes = rig.countReArms()
            rig.manager.start()
            rig.awaitStartupReArms(passes) // every pass the start owes has read the request as held
            assertTrue("held while a request: ${rig.askedHashes()}", rig.askedHashes().isEmpty())
            assertFalse("request-row" in rig.manager.wantedBlobs())

            val before = passes.get()
            accepted.value = setOf(stranger)
            rig.await(1) { if ("request-row" in rig.askedHashes()) 1 else 0 }
            assertEquals(stranger, rig.blobAsks().first { it.second.hash == "request-row" }.first)
            assertTrue("a re-arm of its own ran", passes.get() > before)
            rig.manager.stop()
        }

    @Test
    fun aCarriedRoomPostNoRowNamesIsJudgedByTheSizeItDeclares() =
        runTest(UnconfinedTestDispatcher()) {
            // ADR 2026-10.hmfe: a room post is every node's and declares its size in the clear. A tick between custody's
            // write and the delivery's row, a blocked sender's post, a swept row: the re-arm judges the post as its row
            // would be, never as a carrier pull over Bluetooth. Folded as the rows are: an undeclared post lifts it.
            val rig = Rig(backgroundScope)
            val author = "author-node"
            rig.bluetoothDownloadLimit.value = 1_000_000L
            rig.forwardStore.carried =
                listOf(
                    CarriedAttachment("big-clip", recipientId = null, carriedAt = 0L, senderId = author, declaredSize = 3_000_000L),
                    CarriedAttachment("small-clip", recipientId = null, carriedAt = 0L, senderId = author, declaredSize = 400_000L),
                    CarriedAttachment("lifted", recipientId = null, carriedAt = 0L, senderId = author, declaredSize = 3_000_000L),
                    CarriedAttachment("lifted", recipientId = null, carriedAt = 0L, senderId = "older-build"),
                )
            rig.transport.nearby.value = setOf(Peer(author)) // a Bluetooth link only: no Wi-Fi Aware route
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())

            val passes = rig.countReArms()
            rig.manager.start()
            rig.await(2) { rig.askedHashes().size }
            rig.awaitStartupReArms(passes)
            assertEquals(
                "the large room post is held to Wi-Fi Aware; the small and the lifted one asked plain",
                setOf("small-clip", "lifted"),
                rig.blobAsks().mapTo(HashSet()) { it.second.hash },
            )
            assertTrue(rig.blobAsks().none { it.second.fastOnly != null })

            rig.bluetoothDownloadLimit.value = null // "Never ask": the room post is fetched as a carrier pull
            rig.await(3) { rig.askedHashes().size }
            assertEquals(
                author to BlobReqContent("big-clip", pull = BlobExchange.PULL_BUDGET),
                rig.blobAsks().first { it.second.hash == "big-clip" },
            )
            rig.manager.stop()
        }

    @Test
    fun aCarriedHashCustodyCouldNotJudgeBetweenTheReArmsReadsIsHeldUntilTheNext() =
        runTest(UnconfinedTestDispatcher()) {
            // #141's finding 6: a room post a row named when custody read it brought no size, and the rows' read after it
            // found no row (a room cap's sweep between them); a carried hash whose frame was trimmed between custody's own
            // two reads has no frame to judge at all. Neither is wanted plain on a guess: both are held to Wi-Fi Aware
            // until the next re-arm. The small post is the control: the rule still lifts what declares under the limit.
            val rig = Rig(backgroundScope)
            val author = "author-node"
            rig.bluetoothDownloadLimit.value = 1_000_000L
            rig.forwardStore.carried =
                listOf(
                    CarriedAttachment("swept-row", recipientId = null, carriedAt = 0L, senderId = author, rowCovered = true),
                    CarriedAttachment("small-clip", recipientId = null, carriedAt = 0L, senderId = author, declaredSize = 400_000L),
                )
            rig.forwardStore.trimmed = mapOf("trimmed" to author)
            rig.transport.nearby.value = setOf(Peer(author)) // a Bluetooth link only: no Wi-Fi Aware route
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())

            val passes = rig.countReArms()
            rig.manager.start()
            rig.await(1) { rig.askedHashes().size }
            rig.awaitStartupReArms(passes)
            assertEquals("only the small post is asked for", setOf("small-clip"), rig.blobAsks().mapTo(HashSet()) { it.second.hash })

            rig.bluetoothDownloadLimit.value = null // "Never ask": nothing is held, so both are carrier pulls again
            rig.await(3) { rig.askedHashes().size }
            assertEquals(setOf("small-clip", "swept-row", "trimmed"), rig.blobAsks().mapTo(HashSet()) { it.second.hash })
            assertTrue(rig.blobAsks().none { it.second.fastOnly != null })
            rig.manager.stop()
        }

    @Test
    fun tapToDownloadApprovesTheRowsAndAsksTheAuthorPlainAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val author = "author-node"
            coEvery { rig.messages.attachmentFetchRows("big", any()) } returns
                listOf(AttachmentFetchRow("big", author, 2_000_000L, true, false, conversationId = author))
            rig.transport.nearby.value = setOf(Peer(author))

            rig.manager.downloadAttachment("big")

            coVerify { rig.messages.approveAttachmentFetch("big") }
            assertEquals(listOf(author to BlobReqContent("big", pull = BlobExchange.PULL_BUDGET)), rig.blobAsks())
        }

    /** A DM row naming [hash], by [sender] in their own thread, sent at [sentAt]: what #321's cases fold. */
    private fun dmFetchRow(
        hash: String,
        sender: String,
        sentAt: Long,
        approved: Boolean = false,
    ) = AttachmentFetchRow(hash, sender, null, approved, own = false, frameSentAt = sentAt, dm = true, conversationId = sender)

    @Test
    fun aTapAsksTheContactAndArmsNoLinkTowardAHeldStrangerWhoseRowsNameTheSameFile() =
        runTest(UnconfinedTestDispatcher()) {
            // #321: a stranger's request names the picture first, and again later; a contact's DM names it between them. The
            // tap approves every row naming the hash (ADR 2026-10.js2p), the stranger's too, and still asks the contact, arms
            // the fast plane toward the contact alone, and pulls it through by the contact's custody window, not the
            // stranger's later row (ADR 2026-11.qu98).
            val rig = Rig(backgroundScope)
            val stranger = "stranger-node"
            val bob = "bob-node"
            val tapped = AtomicBoolean()
            coEvery { rig.messages.approveAttachmentFetch("shared") } answers { tapped.set(true) }
            coEvery { rig.messages.attachmentFetchRows("shared", any()) } answers {
                listOf(
                    dmFetchRow("shared", stranger, sentAt = 1_000L, approved = tapped.get()),
                    dmFetchRow("shared", bob, sentAt = 2_000L, approved = tapped.get()),
                    dmFetchRow("shared", stranger, sentAt = 9_000_000L, approved = tapped.get()),
                )
            }
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(bob))
            rig.transport.nearby.value = setOf(Peer(stranger), Peer(bob))

            rig.manager.downloadAttachment("shared")

            coVerify { rig.messages.approveAttachmentFetch("shared") }
            val asked = BlobReqContent("shared", pull = BlobExchange.PULL_BUDGET, until = 2_000L + ForwardRepository.DEFAULT_TTL_MS)
            assertEquals("the contact is asked, by the contact's window", listOf(bob to asked), rig.blobAsks())
            assertEquals("the fast plane is armed toward the contact alone", listOf(bob), rig.transport.bulkArmed.toList())
        }

    @Test
    fun aTapNeverNamesABlockedSenderWhoseEarlierRowNamesTheSameFile() =
        runTest(UnconfinedTestDispatcher()) {
            // #321's other half: a thread accepted before its sender was blocked still releases its rows, and the blocked
            // sender is never the holder asked first nor the peer a link is armed toward.
            val rig = Rig(backgroundScope)
            val mallory = "mallory-node"
            val bob = "bob-node"
            coEvery { rig.messages.attachmentFetchRows("shared", any()) } returns
                listOf(dmFetchRow("shared", mallory, sentAt = 1_000L, approved = true), dmFetchRow("shared", bob, 2_000L, approved = true))
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(mallory, bob))
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(mallory))
            rig.transport.nearby.value = setOf(Peer(mallory), Peer(bob))

            rig.manager.downloadAttachment("shared")

            assertEquals("the unblocked contact is asked", listOf(bob), rig.blobAsks().map { it.first })
            assertEquals(listOf(bob), rig.transport.bulkArmed.toList())
        }

    @Test
    fun theReArmAfterATapAsksTheContactAndNeverTheHeldStrangerTheTapApproved() =
        runTest(UnconfinedTestDispatcher()) {
            // #321: the tap's approval is on every row naming the hash, so a held stranger's row releases it too
            // (`RequestHold.releases`). A re-arm in a later session — nothing in the exchange remembers the tap's own want —
            // still names the contact and the contact's window; a blocked sender's earlier row is passed over the same way.
            val rig = Rig(backgroundScope)
            val stranger = "stranger-node"
            val mallory = "mallory-node"
            val bob = "bob-node"
            coEvery { rig.messages.attachmentsNeedingFetch(any()) } returns
                listOf(
                    MissingAttachment(
                        "tapped",
                        stranger,
                        listOf(
                            dmFetchRow("tapped", stranger, sentAt = 1_000L, approved = true),
                            dmFetchRow("tapped", bob, sentAt = 2_000L, approved = true),
                            dmFetchRow("tapped", stranger, sentAt = 9_000_000L, approved = true),
                        ),
                    ),
                    MissingAttachment(
                        "blocked",
                        mallory,
                        listOf(dmFetchRow("blocked", mallory, sentAt = 1_000L), dmFetchRow("blocked", bob, sentAt = 2_000L)),
                    ),
                )
            rig.transport.nearby.value = setOf(Peer(stranger), Peer(mallory), Peer(bob))
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(mallory, bob)) // after the profile's stubs
            coEvery { rig.settings.blockedNodeIds } returns MutableStateFlow(setOf(mallory))

            val passes = rig.countReArms()
            rig.manager.start()
            rig.await(2) { rig.askedHashes().size }
            rig.awaitStartupReArms(passes)
            val asks = rig.blobAsks()
            assertEquals("every ask goes to the contact: $asks", setOf<String?>(bob), asks.mapTo(HashSet()) { it.first })
            val until = asks.filter { it.second.hash == "tapped" }.mapTo(HashSet()) { it.second.until }
            assertEquals("pulled through by the contact's window", setOf<Long?>(2_000L + ForwardRepository.DEFAULT_TTL_MS), until)
            rig.manager.stop()
        }

    // A carried DM for someone else, [bytes] of payload: two of them pass a Bluetooth round's 16 KiB.
    private fun bigCarried(
        id: String,
        sentAt: Long,
        bytes: Int = 10_000,
    ): CarriedFrame {
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = "carried",
                sentAt = sentAt,
                recipientId = "q",
                payload = ByteArray(bytes),
            )
        return CarriedFrame(env, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))
    }

    private fun RecordingTransport.sentOf(ids: Set<String>): Int =
        sent.count { (wire, _) -> WireCodec.decodeEnvelope(wire.signed)?.id in ids }

    /**
     * The serve loop cuts an answer's later rounds as the link drains (the custody-carry-policy contract's §2): a digest's
     * first round goes at the digest, one 10 KB frame of two; the second waits while the link holds a round, and goes once
     * the link drains, from the loop, with no further digest and no move of the clock. The session runs on real threads
     * and this link gives no rate, so the loop's 1 s fallback look would also cut the second round: what pins the drain
     * signal's wiring is that the manager's collector took the drain ([RecordingTransport.drainsTaken]); that the signal
     * wakes the loop at once is `ForwardSyncTest.aLinkThatDrainedGetsItsNextRoundAtOnce`'s.
     */
    @Test
    fun theServeLoopCutsTheSecondRoundWhenTheLinkDrains() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            val big = setOf("big-1", "big-2")
            big.forEachIndexed {
                i,
                id,
                ->
                rig.forwardStore.store(bigCarried(id, rig.now - 10 + i), ForwardStore.ORIGIN_RELAY, rig.now, null)
            }
            rig.transport.nearby.value = setOf(Peer("zed"))
            rig.transport.unwritten["zed"] = 20_000L
            rig.manager.start()
            rig.await(1) { rig.transport.digestsIn.subscriptionCount.value }
            rig.await(1) { rig.transport.drains.subscriptionCount.value }

            rig.transport.digestsIn.emit(ReceivedDigest("zed", emptyList()))
            rig.await(1) { rig.transport.sentOf(big) }
            assertEquals("the first round is one frame", 1, rig.transport.sentOf(big))

            rig.transport.unwritten["zed"] = 0L
            rig.transport.drains.emit("zed")
            // The round is counted after its send (ForwardSync.release), so wait on the counter and read the send it pins.
            rig.await(2) {
                rig.metrics
                    .frames()
                    .custodyRoundsCut
                    .toInt()
            }
            assertEquals("two rounds, the second the loop's", 2, rig.transport.sentOf(big))
            rig.await(1) { rig.transport.drainsTaken.count { it == "zed" } }
            rig.manager.stop()
        }

    /**
     * A digest that comes while custody's index cannot be read is dropped by `ForwardSync` before any answer moves (its
     * `readIndex`), not answered from nothing: nothing is released for it, and the next digest from the same neighbour
     * is answered.
     */
    @Test
    fun aDigestWhoseIndexReadFailsIsDroppedAndTheNextIsAnswered() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            val one = setOf("only")
            rig.forwardStore.store(bigCarried("only", rig.now - 10, bytes = 100), ForwardStore.ORIGIN_RELAY, rig.now, null)
            rig.transport.nearby.value = setOf(Peer("zed"))
            rig.manager.start()
            rig.await(1) { rig.transport.digestsIn.subscriptionCount.value }

            // The start's roster read is the index's one reader before a digest: past it, the failure is the digest's.
            rig.await(1) { rig.forwardStore.liveIndexReads.get() }
            val reads = rig.forwardStore.liveIndexReads.get()
            rig.forwardStore.liveIndexFailures.set(1)
            rig.transport.digestsIn.emit(ReceivedDigest("zed", emptyList()))
            rig.await(1) { if (rig.forwardStore.liveIndexFailures.get() == 0 && rig.forwardStore.liveIndexReads.get() > reads) 1 else 0 }
            assertEquals("a dropped digest released nothing", 0, rig.transport.sentOf(one))

            rig.transport.digestsIn.emit(ReceivedDigest("zed", emptyList()))
            rig.await(1) { rig.transport.sentOf(one) }
            rig.manager.stop()
        }

    /**
     * A round that throws from inside its cut (the frame load) escapes `ForwardSync.onDigest` to the digest collector's
     * `runRound`, which counts it a failed custody round and goes on: the next digest, another neighbour's, is answered,
     * and the failed answer is tried again by the serve loop once its retry-after passes.
     */
    @Test
    fun aRoundThatThrowsInsideItsCutCountsAFailedRoundAndTheCollectorAnswersTheNext() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(rig.now))
            rig.stubHealState()
            val one = setOf("only")
            rig.forwardStore.store(bigCarried("only", rig.now - 10, bytes = 100), ForwardStore.ORIGIN_RELAY, rig.now, null)
            rig.transport.nearby.value = setOf(Peer("zed"), Peer("yan"))
            rig.manager.start()
            rig.await(1) { rig.transport.digestsIn.subscriptionCount.value }

            rig.forwardStore.liveFramesByIdsFailures.set(1)
            rig.transport.digestsIn.emit(ReceivedDigest("zed", emptyList()))
            rig.await(1) {
                rig.metrics
                    .frames()
                    .roundsFailedBy[MeshRound.CUSTODY]
                    ?.toInt() ?: 0
            }
            assertEquals("the failed round released nothing", 0, rig.transport.sentOf(one))

            rig.transport.digestsIn.emit(ReceivedDigest("yan", emptyList()))
            rig.await(1) {
                rig.transport.sent.count { (wire, to) ->
                    to?.nodeId == "yan" &&
                        WireCodec.decodeEnvelope(wire.signed)?.id == "only"
                }
            }
            assertEquals(1L, rig.metrics.frames().roundsFailedBy[MeshRound.CUSTODY])

            rig.clockNow += ForwardSync.CUSTODY_RETRY_MS
            rig.await(1) {
                rig.transport.sent.count { (wire, to) ->
                    to?.nodeId == "zed" &&
                        WireCodec.decodeEnvelope(wire.signed)?.id == "only"
                }
            }
            rig.manager.stop()
        }

    private companion object {
        const val DEADLOCK_MS = 20_000L

        /** How long before the rig's clock [lostKeyRig]'s key was lost, and its in-window init answered before that. */
        const val LOST_AT_OFFSET = 60 * 60_000L
        val ANSWERED_IN: SessionId = SessionId.of(ByteArray(SessionId.SIZE) { 0x31 })
        val ANSWERED_BEFORE: SessionId = SessionId.of(ByteArray(SessionId.SIZE) { 0x32 })
        val ANSWERED_AHEAD: SessionId = SessionId.of(ByteArray(SessionId.SIZE) { 0x33 })
        const val GRACE_MS = 3_000L
        const val HYBRID_TEMPLATE = "DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM_RAW"

        /** Real-time budget for work the manager's session runs off the test dispatcher (see awaitCustodiedProfiles). */
        const val AWAIT_MS = 10_000L
        const val POLL_MS = 5L

        /**
         * Peers whose read throws in [theHeldPassGoesOnPastPeersWhoseReadThrows]. The walk's order is the hold map's, so the
         * case asserts every one of them was read, rather than counting on one walking before Bob.
         */
        const val THROWING_PEERS = 8

        const val MINUTE_MS = 60_000L

        /** How many prekey-moving profiles [aNeverAnsweringPeerMovingItsPrekeyGetsAtMostTheCapOfReRoots] pins. */
        const val PROFILES_PINNED = 50

        const val DAY_MS = 24 * 60 * 60_000L

        /** How long [twoOverlappingAnchorPassesAcrossAConfirmationKeepTheFreshRow] lets an unserialised pass write. */
        const val FRESH_PASS_MS = 1_000L

        /** A group thread's id, as `Conversations.groupIdFor` shapes one. */
        const val GROUP_THREAD = "g-thread"

        /** Revision 177's budget of authors outside the keep set with a ✓✓ held. */
        const val OUTSIDE_AUTHORS = 128

        /** Revision 177's ✓✓ held per author, and in all. */
        const val PER_AUTHOR = 64
        const val TOTAL_HELD = 4_096

        /** Authors holding [PER_AUTHOR] each, one more than [TOTAL_HELD] takes. */
        const val TOTAL_AUTHORS = TOTAL_HELD / PER_AUTHOR + 1
    }

    // --- self hygiene at start ---

    /**
     * What the self-pin loop (`45763fb6`) left behind on a phone that ran it: the `peers` row is gone since
     * 2.6.0's first start, but the session the ratchet opened with ourselves and the seed-outbox rows the
     * group flush wrote toward us are keyed on our own id and nothing else removes them — the ratchet dump
     * walks `peers`, so they do not even show. Start sweeps all three, and only for our own id: another
     * peer's session survives untouched.
     */
    @Test
    fun startForgetsTheSessionAndOutboxRowsADeviceHeldWithItself() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now })
            store.upsertSession(selfSession(rig.me.nodeId))
            store.upsertSession(selfSession(rig.bob.nodeId))

            rig.manager.start()

            rig.await(1) { if (runBlocking { store.session(rig.me.nodeId) } == null) 1 else 0 }
            assertNotNull("another peer's session is not the sweep's business", store.session(rig.bob.nodeId))
            coVerify { rig.peers.forgetSelf(rig.me.nodeId) }
            // The outbox sweep runs after the session delete on the manager's real-thread session, so seeing
            // the row gone does not mean it has been called yet: wait for it rather than race it.
            coVerify(timeout = AWAIT_MS) { rig.groups.forgetSelf(rig.me.nodeId) }
        }

    private fun selfSession(peerId: String) =
        RatchetEngine.SessionState(
            peerId = peerId,
            confirmed = false,
            weAreInitiator = true,
            root = ByteArray(32) { 1 },
            establishedAt = 1L,
            sendEpoch = 4,
            sendEpochPub = ByteArray(32) { 2 },
            sendChainKey = ByteArray(32) { 3 },
            sendEpochStartedAt = 1L,
            highestPeAcked = 0,
        )

    // --- the link-set watcher outlives a failed pass (#206) ---

    /**
     * A newcomer hook that throws ends that pass, not the watcher: the next link-set change is acted on, and the newcomer
     * whose hooks failed is a newcomer again, never marked acted on. Before, the throw ended the collector for the
     * session, and no later departure or link-up was acted on.
     */
    @Test
    fun aLinkSetPassThatThrowsCostsThatPassAloneAndItsNewcomerIsActedOnAgain() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            rig.forwardStore.liveIdsFail = true
            rig.manager.start()
            val bob = Peer(rig.bob.nodeId)

            rig.transport.nearby.value = setOf(bob)
            rig.await(1) { rig.failedPasses() }
            assertEquals("its departure step ran before the throw", setOf(bob.nodeId), rig.manager.linksActedOn)
            assertTrue(rig.transport.digestsTo.isEmpty())

            rig.forwardStore.liveIdsFail = false
            val carol = Peer("carol-node")
            rig.transport.nearby.value = setOf(bob, carol)
            rig.await(2) { rig.digestedPeers() }
            assertEquals(setOf(bob.nodeId, carol.nodeId), rig.manager.linksActedOn)
            assertEquals("bob's hooks ran again, beside carol's", setOf(bob.nodeId, carol.nodeId), rig.transport.digestsTo.toSet())
            assertEquals(1L, rig.metrics.frames().roundsFailedBy[MeshRound.NEIGHBORS])
            rig.manager.stop()
        }

    /**
     * `neighbors` emits only on a change, so a pass that failed on a link set that then holds still is re-run by the
     * re-offer round: the newcomer's profile push, which the round alone never sends, goes again.
     */
    @Test
    fun aFailedLinkSetPassIsRunAgainByTheReofferRound() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            rig.forwardStore.liveIdsFail = true
            rig.manager.start()
            val bob = Peer(rig.bob.nodeId)

            fun profilePushes() =
                rig.transport.sent.count { (wire, to) -> to == bob && WireCodec.decodeEnvelope(wire.signed)?.type == FrameType.PROFILE }

            rig.transport.nearby.value = setOf(bob)
            rig.await(1) { rig.failedPasses() }
            assertEquals("the push ran before the digest threw", 1, profilePushes())

            rig.forwardStore.liveIdsFail = false
            // Forced: the round's own custody digest, right behind the pass's link-up one, would be held by its back-off.
            rig.manager.reofferToNeighbors(force = true)
            assertEquals("the owed pass ran inside the round", 2, profilePushes())
            assertEquals("its digest and the round's own", listOf(bob.nodeId, bob.nodeId), rig.transport.digestsTo.toList())

            rig.manager.reofferToNeighbors()
            assertEquals("and once it ran to its end, nothing more is owed", 2, profilePushes())
            rig.manager.stop()
        }

    /**
     * A newcomer whose pass failed after its asks went out is still departed when it goes (#140): the ask on it moves to
     * the next holder at once, not at the first ask's grace. The pass never marked it known, and departures read against
     * the known links would never see it go.
     */
    @Test
    fun aNewcomerWhosePassFailedIsStillDepartedAndItsAskMovesOnAtOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            val p = Peer(rig.bob.nodeId)
            val q = Peer("q-node")
            val wanted = AtomicBoolean(false)
            coEvery { rig.messages.attachmentsNeedingFetch(any()) } answers {
                if (wanted.get()) listOf(missing("h", p.nodeId, null)) else emptyList()
            }
            val passes = rig.countReArms()
            rig.manager.start()
            rig.transport.nearby.value = setOf(q)
            rig.awaitStartupReArms(passes) // the limit collector's re-arm and q's newcomer pass, so neither asks q
            rig.await(1) { if (rig.transport.everyCollectorHandled(setOf(q))) 1 else 0 } // and q's pass has run to its end

            wanted.set(true)
            rig.forwardStore.liveIdsFail = true
            rig.transport.nearby.value = setOf(q, p)
            rig.await(1) { rig.failedPasses() }
            assertEquals("p, the author, is asked alone; its pass then threw", listOf(p.nodeId to "h"), rig.hAsks())

            rig.forwardStore.liveIdsFail = false
            rig.transport.nearby.value = setOf(q)
            rig.await(1) { if (rig.manager.linksActedOn == setOf(q.nodeId)) 1 else 0 }
            assertEquals(
                "p's departure moved the ask to q before the pass marked it acted on",
                listOf(p.nodeId to "h", q.nodeId to "h"),
                rig.hAsks(),
            )
            rig.manager.stop()
        }

    /**
     * A retry of a failed pass and the watcher's own pass act in the order the watcher was handed the link sets: a retry
     * that read a newer set than one the watcher holds queued would be undone by it, departing a peer still linked and
     * acting on it as a newcomer twice.
     */
    @Test
    fun aRetryNeverActsOnALinkSetNewerThanTheWatcherHolds() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.groups.observeGroups() } returns flowOf(emptyList())
            rig.forwardStore.liveIdsFail = true
            rig.manager.start()
            val p = Peer(rig.bob.nodeId)
            val s = Peer("s-node")
            val r = Peer("r-node")
            rig.transport.nearby.value = setOf(p)
            rig.await(1) { rig.failedPasses() }

            // The first retry holds the pass lock in its digest; the second queues behind it, then the watcher behind that.
            rig.forwardStore.liveIdsFail = false
            val gate = CompletableDeferred<Unit>()
            rig.forwardStore.liveIdsGate = gate
            val first = launch(start = CoroutineStart.UNDISPATCHED) { rig.manager.reofferToNeighbors() }
            rig.await(1) { rig.forwardStore.liveIdsWaiting.get() }
            // Undispatched: it has reached the lock, queued behind the first, when launch returns.
            val second = launch(start = CoroutineStart.UNDISPATCHED) { rig.manager.reofferToNeighbors() }
            rig.transport.nearby.value = setOf(p, s)
            rig.await(1) { if (rig.transport.everyCollectorHanded(setOf(p, s))) 1 else 0 }
            rig.transport.nearby.value = setOf(p, s, r)
            gate.complete(Unit)
            first.join()
            second.join()
            rig.await(1) { if (rig.transport.everyCollectorHandled(setOf(p, s, r))) 1 else 0 }

            assertEquals("r is a newcomer once", 1, rig.profilePushesTo(r))
            assertEquals(setOf(p.nodeId, s.nodeId, r.nodeId), rig.manager.linksActedOn)
            rig.manager.stop()
        }

    /** How many link-set passes failed ([MeshRound.NEIGHBORS]). */
    private fun Rig.failedPasses(): Int = metrics.frames().roundsFailedBy[MeshRound.NEIGHBORS]?.toInt() ?: 0

    /** Every blob request for the hash `h`, as (to, hash), in send order. */
    private fun Rig.hAsks(): List<Pair<String?, String>> = blobAsks().map { it.first to it.second.hash }.filter { it.second == "h" }

    /** How many profile pushes went to [peer] point to point — a newcomer pass's, never a round's. */
    private fun Rig.profilePushesTo(peer: Peer): Int =
        transport.sent.count { (wire, to) -> to == peer && WireCodec.decodeEnvelope(wire.signed)?.type == FrameType.PROFILE }

    /** How many peers got a custody digest. */
    private fun Rig.digestedPeers(): Int = transport.digestsTo.toSet().size

    // --- people met ---

    /**
     * A phone entering the nearby set is recorded as met, once — the same set the header's count reads, so
     * "nearby" and "met" agree about what proximity means. A peer that leaves and returns never adds a row
     * (the repository test covers the `lastMetAt` touch; a StateFlow collector may conflate the leave away).
     */
    @Test
    fun aNearbyNewcomerIsRecordedAsMetOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.manager.start()

            rig.transport.nearby.value = setOf(Peer(rig.bob.nodeId))
            rig.await(1) { runBlocking { rig.db.metPeerDao().count() } }
            rig.transport.nearby.value = emptySet()
            rig.clockNow = rig.now + 5_000
            rig.transport.nearby.value = setOf(Peer(rig.bob.nodeId), Peer("stranger"))
            rig.await(2) { runBlocking { rig.db.metPeerDao().count() } }

            val bob = rig.db.metPeerDao().find(rig.bob.nodeId)!!
            assertEquals("the first sighting's stamp stays", rig.now, bob.firstMetAt)
            assertEquals(
                "the stranger is the only new row",
                rig.now + 5_000,
                rig.db
                    .metPeerDao()
                    .find("stranger")!!
                    .firstMetAt,
            )
            assertEquals(2, rig.db.metPeerDao().count())
        }

    // --- the first start after a backup restore (ADR 2026-09.6mj7, ADR 2026-09.qerd) ---

    /**
     * #86: a contact we share only a group with lost its session in the restore as surely as a DM peer did —
     * group seeds travel as control DMs — so it gets a reset too. And the resets go out before the profile
     * bump, whose arrival makes a peer flush its seeds under whatever session it holds at that moment.
     */
    @Test
    fun aRestoreResetsEveryWipedPeerBeforeItsProfileBump() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val restorePending = MutableStateFlow(true)
            coEvery { rig.settings.restorePending } returns restorePending
            coEvery { rig.settings.clearRestorePending() } answers {
                restorePending.value = false
                mockk(relaxed = true)
            }
            val carol = party()
            val dave = party()
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.pinRatchetCapable(carol, RatchetCrypto.generateKeyPair().pub)
            rig.pinRatchetCapable(dave, RatchetCrypto.generateKeyPair().pub)
            coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId, "g-room")
            coEvery { rig.groups.active() } returns
                listOf(
                    GroupEntity(
                        groupId = "g-1",
                        name = "Group",
                        members = GroupMembersStore.encode(listOf(rig.me.nodeId, rig.bob.nodeId, carol.nodeId)),
                        createdBy = rig.me.nodeId,
                        createdAt = 1L,
                    ),
                    GroupEntity(
                        groupId = "g-2",
                        name = "Other",
                        members = GroupMembersStore.encode(listOf(rig.me.nodeId, dave.nodeId)),
                        createdBy = dave.nodeId,
                        createdAt = 1L,
                    ),
                )

            // Revision 53: the restore's marks are written inside start(), ahead of the transport, for every wiped peer.
            val markedAtTransportStart = rig.marksAtTransportStart(listOf(rig.bob, carol, dave))
            rig.manager.start()
            assertEquals("every wiped peer marked before the transport started", listOf(true), markedAtTransportStart.take(1))
            rig.await(1) { if (restorePending.value) 0 else 1 }

            val sent =
                rig.transport.sent
                    .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                    .distinctBy { it.id }
            val resets =
                sent.filter {
                    it.type == FrameType.CHAT &&
                        WireCodec
                            .decodePayload<ChatContent>(it.payload)
                            ?.enc
                            ?.r
                            ?.flags == RatchetHeader.FLAG_RESET
                }
            assertEquals(
                "one reset per wiped peer: the DM peer, and each group's other members, never ourselves",
                setOf(rig.bob.nodeId, carol.nodeId, dave.nodeId),
                resets.map { it.recipientId }.toSet(),
            )
            assertEquals(3, resets.size)
            val bump = sent.indexOfFirst { it.type == FrameType.PROFILE }
            assertTrue("the profile bump went out", bump >= 0)
            assertTrue("every reset precedes the profile bump", resets.all { sent.indexOf(it) < bump })
        }

    /**
     * Revision 53 makes a restore's marks law: a start whose mark write failed writes them when the restore finishes,
     * ahead of its resets, rather than clearing the restore with the marks lost for good.
     */
    @Test
    fun aRestoreMarkWriteThatFailedAtStartIsWrittenWhenTheRestoreFinishes() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, restorePending) = restoreRig()
            val calls = AtomicInteger()
            val ratchet = markRefusingRatchet(rig) { calls.incrementAndGet() == 1 }
            val manager = rig.build(ratchet = ratchet)

            manager.start()
            rig.await(1) { if (restorePending.value) 0 else 1 }

            assertEquals("tried at start, then again at the finish", 2, calls.get())
            assertTrue("the mark landed", RatchetRepository(rig.db.ratchetDao(), clock = { 0L }).restoredMark(rig.bob.nodeId, 0L))
            manager.stop()
        }

    /** [aRestoreMarkWriteThatFailedAtStartIsWrittenWhenTheRestoreFinishes] when the write fails again: the restore stays pending. */
    @Test
    fun aRestoreWhoseMarksFailAgainStaysPendingAndResetsNobody() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, restorePending) = restoreRig()
            val calls = AtomicInteger()
            val ratchet = markRefusingRatchet(rig) { calls.incrementAndGet() > 0 }
            val manager = rig.build(ratchet = ratchet)

            manager.start()
            rig.await(2) { calls.get() }
            // The start's key sweep runs after the restore's finish has returned.
            rig.await(1) { rig.groupRoots.sweeps.get() }

            assertTrue("the restore stays pending for the next start", restorePending.value)
            val resets =
                rig.transport.sent
                    .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                    .filter {
                        WireCodec
                            .decodePayload<ChatContent>(it.payload)
                            ?.enc
                            ?.r
                            ?.flags == RatchetHeader.FLAG_RESET
                    }
            assertTrue("no reset went without the marks", resets.isEmpty())
            manager.stop()
        }

    /**
     * Whether every one of [wiped] holds its restore mark at each start of the rig's transport, the first moment an inbound
     * frame could arrive: read in the transport's own start.
     */
    private fun Rig.marksAtTransportStart(wiped: List<Party>): List<Boolean> {
        val marks = RatchetRepository(db.ratchetDao(), clock = { 0L })
        val seen = CopyOnWriteArrayList<Boolean>()
        transport.onStart = { seen += runBlocking { wiped.all { marks.restoredMark(it.nodeId, 0L) } } }
        return seen
    }

    /** A rig mid-restore with one wiped DM peer (Bob), and the restore flag it clears. */
    private fun TestScope.restoreRig(): Pair<Rig, MutableStateFlow<Boolean>> {
        val rig = Rig(backgroundScope)
        rig.stubProfileState(MutableStateFlow(0L))
        rig.stubHealState()
        val restorePending = MutableStateFlow(true)
        coEvery { rig.settings.restorePending } returns restorePending
        coEvery { rig.settings.clearRestorePending() } answers {
            restorePending.value = false
            mockk(relaxed = true)
        }
        rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
        coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId)
        coEvery { rig.groups.active() } returns emptyList()
        return rig to restorePending
    }

    /** The rig's ratchet facade, its restore-mark write refused while [refuses] says so (a failing set store). */
    private fun markRefusingRatchet(
        rig: Rig,
        refuses: () -> Boolean,
    ): RatchetSessions {
        val real =
            RatchetSessions(
                store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                transact = rig.db.sessionTransactor(),
                dhIdentityPriv = { ByteArray(32) { 1 } },
                spkPrivFor = { null },
            )
        val ratchet = spyk(real)
        coEvery { ratchet.markRestored(any(), any(), any()) } coAnswers {
            if (refuses()) error("the set store refused")
            real.markRestored(firstArg(), secondArg(), thirdArg())
        }
        return ratchet
    }

    // --- the first start after a lost database key (the session-set contract §3, revision 176) ---

    /**
     * Revisions 176 and 183: a lost database key's marks are written inside start(), ahead of the transport. Of the record
     * `identity.key` kept, the inits answered within 48 h before the loss are marked, by peer, with a state loss; one
     * answered earlier isn't. The loss's mark clears once they are in, and nothing is reset.
     */
    @Test
    fun aLostDatabaseKeysMarksAreWrittenBeforeTheTransportAndItsMarkClears() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, loss) = lostKeyRig()
            val store = RatchetRepository(rig.db.ratchetDao(), clock = { 0L })
            val atTransportStart = CopyOnWriteArrayList<List<SessionId>>()
            rig.transport.onStart = { atTransportStart += runBlocking { store.restoredAnswered(rig.bob.nodeId, rig.clockNow) } }
            val manager = rig.build(databaseLoss = loss)

            manager.start()
            assertEquals("marked before the transport started", listOf(listOf(ANSWERED_IN)), atTransportStart.take(1))
            assertTrue("a state loss (revision 183)", store.restoredMark(rig.bob.nodeId, rig.clockNow))
            assertTrue("of the lost key's kind", store.lostKeyMark(rig.bob.nodeId, rig.clockNow))
            assertNull("the loss's mark cleared", loss.lostAt())
            val resets =
                rig.transport.sent
                    .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                    .filter {
                        WireCodec
                            .decodePayload<ChatContent>(it.payload)
                            ?.enc
                            ?.r
                            ?.flags == RatchetHeader.FLAG_RESET
                    }
            assertTrue("no reset after the wipe", resets.isEmpty())
            manager.stop()
        }

    /** Revision 176: a start whose mark write failed keeps the loss's mark, and the next start writes the marks. */
    @Test
    fun aLostDatabaseKeysMarkOutlivesAFailedWriteForTheNextStart() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, loss) = lostKeyRig()
            val real =
                RatchetSessions(
                    store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                    transact = rig.db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                )
            val refusing = spyk(real)
            coEvery { refusing.markAnsweredBeforeLoss(any(), any()) } throws IllegalStateException("the set store refused")
            val first = rig.build(ratchet = refusing, databaseLoss = loss)
            first.start()
            first.stop()
            assertEquals("kept for the next start", LOST_AT_OFFSET, rig.clockNow - checkNotNull(loss.lostAt()))

            val second = rig.build(databaseLoss = loss)
            second.start()
            assertEquals(
                listOf(ANSWERED_IN),
                RatchetRepository(rig.db.ratchetDao(), clock = { 0L }).restoredAnswered(rig.bob.nodeId, rig.clockNow),
            )
            assertNull(loss.lostAt())
            second.stop()
        }

    /**
     * A clock stepped back by more than the skew bound between an answer and the wipe stamps the answer an hour after the
     * loss. The start's read of the real `identity.key` record still marks it: the record keeps an entry stamped ahead
     * (`IdentityKeyStore.answeredInWindow`, the session-set contract §8).
     */
    @Test
    fun aLostDatabaseKeyMarksAnInitStampedAfterTheLossByAClockSteppedBack() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, loss) = lostKeyRig(ahead = true)
            val manager = rig.build(databaseLoss = loss)
            manager.start()
            val store = RatchetRepository(rig.db.ratchetDao(), clock = { 0L })
            assertEquals(
                "the init stamped after the loss is marked",
                listOf(ANSWERED_AHEAD),
                store.restoredAnswered(rig.bob.nodeId, rig.clockNow),
            )
            manager.stop()
        }

    /**
     * A rig on its first start after a lost database key an hour ago: the loss's mark recorded, and a real `identity.key`
     * whose record holds two inits of Bob's, one answered within 48 h before the loss ([ANSWERED_IN]) and one before that;
     * with [ahead], instead one stamped an hour after the loss by a clock stepped back since ([ANSWERED_AHEAD]). The rig's
     * identity reads its record from that store.
     */
    private fun TestScope.lostKeyRig(ahead: Boolean = false): Pair<Rig, DatabaseLossMark> {
        val rig = Rig(backgroundScope)
        rig.stubProfileState(MutableStateFlow(0L))
        rig.stubHealState()
        coEvery { rig.settings.restorePending } returns MutableStateFlow(false)
        val lostAt = rig.clockNow - LOST_AT_OFFSET
        val loss = DatabaseLossMark(File(temps.dir("mm-loss"), DatabaseLossMark.FILE)).apply { record(lostAt) }
        rig.readsAnsweredRecord(
            if (ahead) {
                listOf(ANSWERED_AHEAD to lostAt + LOST_AT_OFFSET)
            } else {
                listOf(ANSWERED_BEFORE to lostAt - IdentityKeyStore.ANSWERED_TTL_MS - 1, ANSWERED_IN to lostAt - LOST_AT_OFFSET)
            },
        )
        return rig to loss
    }

    /**
     * The rig's identity reads option (d)'s record from a real `IdentityKeyStore` (a fake Keystore, a temp dir) holding
     * Bob's [answers], each written on the clock it was answered by, as `AnsweredInitWriter` writes it.
     */
    private fun Rig.readsAnsweredRecord(answers: List<Pair<SessionId, Long>>) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val secret =
            KeystoreSecret(
                context,
                IdentityKeyStore.KEYSTORE_ALIAS,
                IdentityKeyStore.FILE_NAME,
                dir = temps.dir("mm-identity"),
                cipher = FakeKeystoreCipher(),
                sleep = {},
            )
        val keyStore = IdentityKeyStore(secret, sleep = {})
        answers.forEach { (id, at) -> keyStore.recordAnsweredInits(listOf(AnsweredInit(bob.nodeId, id.toByteArray(), at)), at) }
        every { identity.answeredInits(any()) } answers { keyStore.answeredInits(firstArg()) }
    }

    /**
     * The session-set contract §8 (revisions 63 and 65): the answered record keeps an entry stamped ahead of the clock. An
     * answer stamped an hour after the restore, by a clock stepped back since, is still marked with the restore's record.
     */
    @Test
    fun aRestoreMarksAnInitStampedAheadOfTheClockByAStepBack() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, restorePending) = restoreRig()
            rig.readsAnsweredRecord(listOf(ANSWERED_AHEAD to rig.clockNow + LOST_AT_OFFSET))
            val manager = rig.build()
            manager.start()
            rig.await(1) { if (restorePending.value) 0 else 1 }
            assertEquals(
                "the init stamped ahead is marked",
                listOf(ANSWERED_AHEAD),
                RatchetRepository(rig.db.ratchetDao(), clock = { 0L }).restoredAnswered(rig.bob.nodeId, rig.clockNow),
            )
            manager.stop()
        }

    /**
     * ADR 2026-11.dgj2 (#324): the restore arms the anchors its backup carried before any reset is sealed, so the first
     * derivation after a reset already holds the scope the peer reads. Only this restore's arming counts: a carried row
     * of a peer the restore does not reset, armed far ahead by the file, is disarmed, and the reconcile at the end of the
     * restore drops it. Every wiped peer's row stays armed for the window and no longer.
     */
    @Test
    fun aRestoreArmsEachWipedPeersAnchorBeforeItsResetAndDisarmsTheRest() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val restorePending = MutableStateFlow(true)
            coEvery { rig.settings.restorePending } returns restorePending
            coEvery { rig.settings.clearRestorePending() } answers {
                restorePending.value = false
                mockk(relaxed = true)
            }
            val stranger = party()
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId)
            coEvery { rig.groups.active() } returns emptyList()
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId))
            val anchors = rig.db.dmScopeAnchorDao()
            anchors.put(anchorRow(rig.bob.nodeId, armedUntil = 0L))
            anchors.put(anchorRow(stranger.nodeId, armedUntil = Long.MAX_VALUE))

            val real =
                RatchetSessions(
                    store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                    transact = rig.db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                )
            val ratchet = spyk(real)
            val armedAtSeal = CopyOnWriteArrayList<Map<String, Long>>()
            coEvery { ratchet.sealResetDm(any(), any(), any(), any(), any<RatchetSessions.SealAad>(), any(), any(), any()) } coAnswers {
                armedAtSeal += anchors.all().associate { row -> row.peerId to row.armedUntil }
                callOriginal()
            }
            val manager = rig.build(ratchet = ratchet)

            manager.start()
            rig.await(1) { if (restorePending.value) 0 else 1 }

            val window = rig.clockNow + DmScopeAnchors.ARM_WINDOW_MS
            assertEquals("one reset, to the one wiped peer", 1, armedAtSeal.size)
            assertEquals(
                "armed for the window, the file's own arming gone, before the reset was sealed",
                mapOf(rig.bob.nodeId to window, stranger.nodeId to 0L),
                armedAtSeal.single(),
            )
            withContext(Dispatchers.Default) {
                withTimeout(AWAIT_MS) { while (anchors.all().any { it.peerId == stranger.nodeId }) delay(POLL_MS) }
            }
            val after = anchors.all().associate { it.peerId to it.armedUntil }
            assertEquals("the closing reconcile keeps the armed anchor and drops the rest", mapOf(rig.bob.nodeId to window), after)
            manager.stop()
        }

    /**
     * ADR 2026-11.dgj2: a restore's reset is re-sent while its anchor is armed and the peer has not answered, because our
     * custody keeps it a day and a spool two. Once its last copy is [DmScopeAnchors.RESEND_FLOOR_MS] old the heal basket
     * sends the marker under the same init, never a new root; inside the floor nothing goes. A peer whose pinned prekey
     * moves past the reset's gets one re-rooted reset on the new prekey, once.
     */
    @Test
    fun aRestoreResetIsReSentUnderItsInitPastTheFloorAndReRootedOnceOnAMovedPrekey() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val restorePending = MutableStateFlow(true)
            coEvery { rig.settings.restorePending } returns restorePending
            coEvery { rig.settings.clearRestorePending() } answers {
                restorePending.value = false
                mockk(relaxed = true)
            }
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId)
            coEvery { rig.groups.active() } returns emptyList()
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId))
            rig.db.dmScopeAnchorDao().put(anchorRow(rig.bob.nodeId, armedUntil = 0L))

            rig.manager.start()
            rig.await(1) { if (restorePending.value) 0 else 1 }
            rig.await(1) { rig.resetInitsTo(rig.bob).size }
            val restoreInit = rig.resetInitsTo(rig.bob).single()

            rig.clockNow += DmScopeAnchors.RESEND_FLOOR_MS - 1
            rig.healAndAwait()
            assertEquals("inside the floor nothing is re-sent", 1, rig.resetInitsTo(rig.bob).size)

            rig.clockNow += 1
            rig.healAndAwait()
            val afterResend = rig.resetInitsTo(rig.bob)
            assertEquals("one re-send past the floor", 2, afterResend.size)
            assertEquals("under the same init: no new root", restoreInit, afterResend.last())
            rig.healAndAwait()
            assertEquals("the re-send restamps the floor", 2, rig.resetInitsTo(rig.bob).size)

            // A pin inside Bob's retention owes nothing (C1): he still opens the reset we hold.
            rig.repin(rig.bob, prekeyId = 2)
            rig.healAndAwait()
            assertEquals("a rotation Bob still keeps owes no new root", 2, rig.resetInitsTo(rig.bob).size)

            // Past it, one re-root at once: the re-send just before is a marker, not a re-root, so the hour-long floor
            // (S1), measured from the last re-root, does not hold it (round-2 finding 1). Then nothing more.
            rig.repin(rig.bob, prekeyId = 1 + IdentityKeyStore.SPK_KEEP)
            rig.healAndAwait()
            val afterMove = rig.resetInitsTo(rig.bob)
            assertEquals("one reset on the moved prekey", 3, afterMove.size)
            assertTrue("a fresh root for it", afterMove.last() != restoreInit)
            rig.healAndAwait()
            assertEquals("and only one: the pending reset is on the pinned prekey now", 3, rig.resetInitsTo(rig.bob).size)
            rig.manager.stop()
        }

    /**
     * Round-1 finding S1: an armed peer that never answers and pins a new prekey id far past ours at every turn would
     * otherwise buy one flooded re-root per profile for the whole window. Fifty such pins, each an hour apart so the floor
     * never holds one back, still get the cap and no more.
     */
    @Test
    fun aNeverAnsweringPeerMovingItsPrekeyGetsAtMostTheCapOfReRoots() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = restoredWithBobArmed()
            val restoreInit = rig.resetInitsTo(rig.bob).single()
            repeat(PROFILES_PINNED) { turn ->
                rig.repin(rig.bob, prekeyId = 1 + (turn + 1) * IdentityKeyStore.SPK_KEEP)
                rig.clockNow += RatchetSessions.RESTORE_REROOT_FLOOR_MS
                rig.healAndAwait()
            }
            val inits = rig.resetInitsTo(rig.bob)
            assertEquals("the restore's reset and the cap's re-roots, nothing else", 1 + RatchetSessions.RESTORE_REROOT_CAP, inits.size)
            assertEquals(restoreInit, inits.first())
            assertEquals("each a re-root", inits.size, inits.toSet().size)
            rig.manager.stop()
        }

    /**
     * Round-1 finding S2: an anchor is kept only for a contact, never for an unaccepted Message Request or a blocked
     * sender, though each holds a confirmed session; a restore arms none for them, whatever the file carried; and a
     * block drops an accepted contact's row with no root change.
     */
    @Test
    fun anchorsAreKeptForAcceptedContactsAloneAndABlockDropsOne() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val stranger = party()
            val blockedSender = party()
            listOf(rig.bob, stranger, blockedSender).forEach { rig.answered(it) }
            coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId, stranger.nodeId, blockedSender.nodeId)
            coEvery { rig.groups.active() } returns emptyList()
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId, blockedSender.nodeId))
            val blocked = rig.blockList().apply { value = setOf(blockedSender.nodeId) }
            val anchors = rig.db.dmScopeAnchorDao()

            rig.manager.start()
            rig.await(1) { if (runBlocking { anchors.all() }.any { it.peerId == rig.bob.nodeId }) 1 else 0 }
            rig.healAndAwait() // a full reconcile after the one that wrote Bob's: any stranger's row would be in by now
            assertEquals("the contact alone", setOf(rig.bob.nodeId), anchors.all().mapTo(HashSet()) { row -> row.peerId })

            blocked.value = setOf(blockedSender.nodeId, rig.bob.nodeId)
            rig.await(1) { if (runBlocking { anchors.all() }.isEmpty()) 1 else 0 }
            rig.manager.stop()
        }

    /** The same, across a restore whose file carried a row for each: only the contact's is armed, the others go. */
    @Test
    fun aRestoreArmsNoAnchorForARequestOrABlockedSender() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val restorePending = MutableStateFlow(true)
            coEvery { rig.settings.restorePending } returns restorePending
            val stranger = party()
            val blockedSender = party()
            coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId, stranger.nodeId, blockedSender.nodeId)
            coEvery { rig.groups.active() } returns emptyList()
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId, blockedSender.nodeId))
            rig.blockList().value = setOf(blockedSender.nodeId)
            val anchors = rig.db.dmScopeAnchorDao()
            listOf(rig.bob, stranger, blockedSender).forEach { anchors.put(anchorRow(it.nodeId, armedUntil = 0L)) }
            // The rows as the restore's arming left them, before its closing reconcile prunes: that pass would delete the
            // stranger's and the blocked sender's rows whatever the arming did, so the end state alone proves nothing.
            var armedAtFinish: Map<String, Long>? = null
            coEvery { rig.settings.clearRestorePending() } answers {
                armedAtFinish = runBlocking { anchors.all() }.associate { row -> row.peerId to row.armedUntil }
                restorePending.value = false
                mockk(relaxed = true)
            }

            rig.manager.start()
            rig.await(1) { if (restorePending.value) 0 else 1 }
            val window = rig.clockNow + DmScopeAnchors.ARM_WINDOW_MS
            assertEquals(
                "only the contact armed by the restore",
                mapOf(rig.bob.nodeId to window, stranger.nodeId to 0L, blockedSender.nodeId to 0L),
                armedAtFinish,
            )
            rig.await(1) { if (runBlocking { anchors.all() }.size == 1) 1 else 0 }
            val row = anchors.all().single()
            assertEquals(rig.bob.nodeId, row.peerId)
            assertTrue("armed", row.armedUntil > rig.clockNow)
            rig.manager.stop()
        }

    /**
     * The S1 bound across a restart, which clears the in-memory re-root count: the floor reads our init's own persisted
     * stamp, so a relaunched phone still keeps two re-roots toward one peer an hour apart.
     */
    @Test
    fun aRestartKeepsRestoreReRootsAnHourApart() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = restoredWithBobArmed()
            rig.repin(rig.bob, prekeyId = 1 + IdentityKeyStore.SPK_KEEP)
            rig.clockNow += RatchetSessions.RESTORE_REROOT_FLOOR_MS
            rig.healAndAwait()
            assertEquals("one re-root, an hour after the restore's", 2, rig.resetInitsTo(rig.bob).size)
            rig.manager.stop()

            val relaunched = rig.build()
            relaunched.start()
            rig.repin(rig.bob, prekeyId = 1 + 2 * IdentityKeyStore.SPK_KEEP)
            rig.clockNow += RatchetSessions.RESTORE_REROOT_FLOOR_MS / 2
            rig.healAndAwait(relaunched)
            assertEquals("held inside the hour after the restart", 2, rig.resetInitsTo(rig.bob).size)
            rig.clockNow += RatchetSessions.RESTORE_REROOT_FLOOR_MS / 2
            rig.healAndAwait(relaunched)
            assertEquals("and sent once it is over", 3, rig.resetInitsTo(rig.bob).size)
            relaunched.stop()
        }

    /**
     * Round-2 finding 3: while a restore is still to finish, the anchor rows carry the restore file's own arming, so the
     * scope table gets no restore input at all: a row armed for a day with a pending reset to its peer gives nothing until
     * the flag clears, and then the scopes.
     */
    @Test
    fun aRestoreFilesArmedRowGivesNoScopeUntilTheRestoreFinishes() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            val restorePending = MutableStateFlow(true)
            coEvery { rig.settings.restorePending } returns restorePending
            val ratchet =
                RatchetSessions(
                    store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                    transact = rig.db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                )
            val prekey = RatchetEngine.PeerPrekey(1, RatchetCrypto.generateKeyPair().pub)
            val sealed =
                ratchet.sealResetDm(
                    rig.bob.nodeId,
                    rig.bob.bundle.dhPublicKey(),
                    prekey,
                    "reset".toByteArray(),
                    "aad".toByteArray(),
                    rig.clockNow,
                    RatchetSessions.ResetCause.AFTER_WIPE,
                )
            assertTrue(sealed is RatchetSessions.ResetSeal.Sealed)
            rig.db.dmScopeAnchorDao().put(anchorRow(rig.bob.nodeId, armedUntil = rig.clockNow + DAY_MS))
            val manager = rig.build(ratchet = ratchet)

            assertTrue("nothing while the restore is pending", manager.restoredDmRoots().isEmpty())
            restorePending.value = false
            assertEquals("the scopes once it is not", listOf(rig.bob.nodeId), manager.restoredDmRoots().map { it.peerId })
        }

    /**
     * The session-set contract §11, revisions 153 and 154: a set peer's restore declaration gives its anchor only its own
     * frame id, and a declaration with none recorded gives an empty set, never null; a classical reset's anchor keeps
     * null, its flagged frames taken by init as before.
     */
    @Test
    fun aSetPeersAnchorTakesOnlyItsDeclarationsFrameIdAndNoneWhenNoneWasRecorded() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.settings.restorePending } returns MutableStateFlow(false)
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            val prekey = RatchetEngine.PeerPrekey(1, RatchetCrypto.generateKeyPair().pub)
            val sealed =
                ratchet.sealResetDm(
                    rig.bob.nodeId,
                    rig.bob.bundle.dhPublicKey(),
                    prekey,
                    "reset".toByteArray(),
                    "aad".toByteArray(),
                    rig.clockNow,
                    RatchetSessions.ResetCause.AFTER_WIPE,
                )
            assertTrue(sealed is RatchetSessions.ResetSeal.Sealed)
            val unrecorded = "c".repeat(32)
            val recorded = "d".repeat(32)
            coEvery { ratchet.ownPendingDeclarations() } returns
                listOf(
                    RatchetSessions.PendingDeclaration(unrecorded, ByteArray(32) { 5 }, ByteArray(32) { 6 }),
                    RatchetSessions.PendingDeclaration(recorded, ByteArray(32) { 7 }, ByteArray(32) { 8 }, frameId = "f1"),
                )
            listOf(rig.bob.nodeId, unrecorded, recorded).forEach {
                rig.db.dmScopeAnchorDao().put(anchorRow(it, armedUntil = rig.clockNow + DAY_MS))
            }
            val manager = rig.build(ratchet = ratchet)

            val byPeer = manager.restoredDmRoots().associateBy { it.peerId }
            assertEquals(setOf(rig.bob.nodeId, unrecorded, recorded), byPeer.keys)
            assertNull("a classical reset's anchor", checkNotNull(byPeer[rig.bob.nodeId]).anchorFrameIds)
            assertEquals("no frame id recorded: nothing admitted", emptySet<String>(), checkNotNull(byPeer[unrecorded]).anchorFrameIds)
            assertEquals("the declaration's own frame", setOf("f1"), checkNotNull(byPeer[recorded]).anchorFrameIds)
        }

    /**
     * The session-set contract §11, revision 156: an armed anchor of a contact with nothing of ours pending is listed on its
     * own from the restore itself, with no root, no init and an empty id list; a contact with a pending reset keeps that
     * entry as before; an unaccepted request's armed row and a contact's unarmed row list nothing.
     */
    @Test
    fun anArmedAnchorWithNothingPendingIsListedOnItsOwn() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            coEvery { rig.settings.restorePending } returns MutableStateFlow(false)
            val carol = party()
            val dave = party()
            val stranger = party()
            coEvery { rig.messages.distinctConversations() } returns
                listOf(rig.bob.nodeId, carol.nodeId, dave.nodeId, stranger.nodeId)
            coEvery { rig.groups.active() } returns emptyList()
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId, carol.nodeId, dave.nodeId))
            val ratchet =
                RatchetSessions(
                    store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                    transact = rig.db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                )
            val sealed =
                ratchet.sealResetDm(
                    rig.bob.nodeId,
                    rig.bob.bundle.dhPublicKey(),
                    RatchetEngine.PeerPrekey(1, RatchetCrypto.generateKeyPair().pub),
                    "reset".toByteArray(),
                    "aad".toByteArray(),
                    rig.clockNow,
                    RatchetSessions.ResetCause.AFTER_WIPE,
                )
            assertTrue(sealed is RatchetSessions.ResetSeal.Sealed)
            listOf(rig.bob.nodeId, carol.nodeId, stranger.nodeId).forEach {
                rig.db.dmScopeAnchorDao().put(anchorRow(it, armedUntil = rig.clockNow + DAY_MS))
            }
            rig.db.dmScopeAnchorDao().put(anchorRow(dave.nodeId, armedUntil = 0L))
            val manager = rig.build(ratchet = ratchet)

            val byPeer = manager.restoredDmRoots().associateBy { it.peerId }
            assertEquals(setOf(rig.bob.nodeId, carol.nodeId), byPeer.keys)
            val bob = checkNotNull(byPeer[rig.bob.nodeId])
            assertNotNull("the pending reset's entry", bob.pairwiseRoot)
            assertNotNull(bob.resetInit)
            assertNull(bob.anchorFrameIds)
            val carolsAnchor = checkNotNull(byPeer[carol.nodeId])
            assertNull("no root", carolsAnchor.pairwiseRoot)
            assertNull("no init", carolsAnchor.resetInit)
            assertEquals("nothing admitted", emptySet<String>(), carolsAnchor.anchorFrameIds)
        }

    /**
     * The session-set contract §11, revision 158: a set peer's anchor row names the first live session in §5's order (the
     * session a frame with no init goes under), not the unit anchor. Two live sessions, and a late frame that opened under
     * the one sent under less recently: the unit's anchor moves back to it, and the row stays on the first live one.
     */
    @Test
    fun aSetPeersAnchorRowStaysOnTheFirstLiveSessionWhenALateFrameMovesTheUnitBack() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            rig.storeSetWith(
                setSession(1, Kind.POST_QUANTUM, ours = false, SessionState.LIVE, openSeq = 1),
                setSession(2, Kind.POST_QUANTUM, ours = true, SessionState.LIVE, openSeq = 2),
            )
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()

            assertArrayEquals(
                "the unit's anchor is the session the late frame opened under",
                RatchetCrypto.exportRoot(setRoot(2)),
                checkNotNull(ratchet.exportOf(rig.bob.nodeId)).pairwiseRoot,
            )
            assertEquals("the row: the first live session", 1, rig.anchorSession())
        }

    /** Revision 158: with a live classical session and our own pending upgrade, the row names the classical session. */
    @Test
    fun aSetPeersAnchorRowNamesTheLiveClassicalSessionBesideOurPendingUpgrade() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            rig.storeSetWith(
                setSession(5, Kind.CLASSICAL, ours = false, SessionState.LIVE, openSeq = 1),
                setSession(1, Kind.POST_QUANTUM, ours = true, SessionState.PENDING, openSeq = null),
            )
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()

            assertEquals(5, rig.anchorSession())
        }

    /**
     * Revision 158: the row is rewritten when the first live session changes, here a newer live session of the peer's that
     * comes first in §5's order, while the unit's anchor stays where the last frame opened.
     */
    @Test
    fun aSetPeersAnchorRowMovesWhenTheFirstLiveSessionDoes() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            val classical = setSession(7, Kind.CLASSICAL, ours = false, SessionState.LIVE, openSeq = 2)
            val first = setSession(4, Kind.POST_QUANTUM, ours = true, SessionState.LIVE, openSeq = 1)
            rig.storeSetWith(classical, first)
            val manager = rig.build(ratchet = ratchet)
            manager.reconcileScopeAnchors()
            assertEquals(4, rig.anchorSession())

            rig.storeSetWith(classical, first, setSession(2, Kind.POST_QUANTUM, ours = false, SessionState.LIVE, openSeq = null))
            manager.reconcileScopeAnchors()

            assertEquals("the row follows the new first live session", 2, rig.anchorSession())
            assertArrayEquals(
                "the unit's anchor stayed",
                RatchetCrypto.exportRoot(setRoot(7)),
                checkNotNull(ratchet.exportOf(rig.bob.nodeId)).pairwiseRoot,
            )
        }

    /** Revision 158: while our declaration stands, the stored row stays as it is, armed or not. */
    @Test
    fun aSetPeersStoredAnchorRowStaysWhileOurDeclarationStands() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            val declared = setSession(3, Kind.POST_QUANTUM, ours = true, SessionState.PENDING, openSeq = null).copy(flagged = true)
            rig.storeSetWith(
                setSession(6, Kind.POST_QUANTUM, ours = false, SessionState.RECEIVE_ONLY, openSeq = 1),
                declared,
                declared = declared.id,
            )
            val stored = anchorRow(rig.bob.nodeId, armedUntil = rig.clockNow + DAY_MS)
            rig.db.dmScopeAnchorDao().put(stored)
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()

            val row =
                checkNotNull(
                    rig.db
                        .dmScopeAnchorDao()
                        .all()
                        .singleOrNull { it.peerId == rig.bob.nodeId },
                ) { "the row was pruned" }
            assertArrayEquals(stored.scopeId, row.scopeId)
            assertArrayEquals(stored.sealKey, row.sealKey)
            assertEquals("still armed", stored.armedUntil, row.armedUntil)
        }

    /**
     * Revision 158 with §11's arm: a restore owes its state loss toward Bob, and his declaration has entered the set (his
     * session, confirmed at adoption) before ours is minted. The restore's armed row stays as stored, still armed.
     */
    @Test
    fun aRestoredSetPeersArmedRowStaysArmedWhileItsStateLossIsOwed() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            rig.storeSetWith(setSession(4, Kind.POST_QUANTUM, ours = false, SessionState.LIVE, openSeq = null), stateLost = true)
            val stored = anchorRow(rig.bob.nodeId, armedUntil = rig.clockNow + DAY_MS)
            rig.db.dmScopeAnchorDao().put(stored)
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()

            val row =
                checkNotNull(
                    rig.db
                        .dmScopeAnchorDao()
                        .all()
                        .singleOrNull { it.peerId == rig.bob.nodeId },
                ) { "the row was pruned" }
            assertArrayEquals(stored.scopeId, row.scopeId)
            assertEquals("still armed", stored.armedUntil, row.armedUntil)
        }

    /**
     * Revision 161 with no session confirmed: a state loss owed, Bob's one session not yet confirmed and none of ours to name
     * a row by. The stored row, unarmed, stays as it is.
     */
    @Test
    fun aStoredUnarmedRowStaysWhileAStateLossIsOwedWithNoSessionConfirmed() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            val received = setSession(5, Kind.POST_QUANTUM, ours = false, SessionState.RECEIVE_ONLY, openSeq = null)
            rig.storeSetWith(received, stateLost = true, unconfirmed = setOf(received.id))
            val stored = anchorRow(rig.bob.nodeId, armedUntil = 0L)
            rig.db.dmScopeAnchorDao().put(stored)
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()

            val row =
                checkNotNull(
                    rig.db
                        .dmScopeAnchorDao()
                        .all()
                        .singleOrNull { it.peerId == rig.bob.nodeId },
                ) { "the row was pruned" }
            assertArrayEquals(stored.scopeId, row.scopeId)
            assertEquals("unarmed", 0L, row.armedUntil)
        }

    /**
     * Revision 162: with a declaration standing and no row stored, the pass writes one, unarmed, naming the peer's live
     * session (the first live one as if no standing held).
     */
    @Test
    fun aStandingWithNoRowStoredWritesOneNamingThePeersLiveSession() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            val declared = setSession(3, Kind.POST_QUANTUM, ours = true, SessionState.PENDING, openSeq = null).copy(flagged = true)
            rig.storeSetWith(
                setSession(6, Kind.POST_QUANTUM, ours = false, SessionState.LIVE, openSeq = 1),
                declared,
                declared = declared.id,
            )
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()

            assertEquals(6, rig.anchorSession())
            assertEquals("unarmed", 0L, rig.anchorArmedUntil())
        }

    /** Revision 162: a declaration standing with no live session and no row stored: the row names the declared session. */
    @Test
    fun aStandingWithNoLiveSessionAndNoRowStoredWritesOneNamingTheDeclaredSession() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            val declared = setSession(3, Kind.POST_QUANTUM, ours = true, SessionState.PENDING, openSeq = null).copy(flagged = true)
            rig.storeSetWith(
                setSession(6, Kind.POST_QUANTUM, ours = false, SessionState.RECEIVE_ONLY, openSeq = 1),
                declared,
                declared = declared.id,
            )
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()

            assertEquals(3, rig.anchorSession())
        }

    /** Revision 162: with only our own unconfirmed start held, the row names it, and the next pass keeps it. */
    @Test
    fun ourUnconfirmedStartAloneGetsARowThatTheNextPassKeeps() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            rig.storeSetWith(setSession(2, Kind.POST_QUANTUM, ours = true, SessionState.PENDING, openSeq = null))
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()
            assertEquals(2, rig.anchorSession())
            manager.reconcileScopeAnchors()

            assertEquals("kept", 2, rig.anchorSession())
        }

    /** Revision 162: a stored row stays as it is through a standing, and follows the first live session once it ends. */
    @Test
    fun aStoredRowStaysThroughAStandingAndFollowsTheFirstLiveSessionAfter() =
        runTest(UnconfinedTestDispatcher()) {
            val (rig, ratchet) = setAnchorRig()
            val declared = setSession(3, Kind.POST_QUANTUM, ours = true, SessionState.PENDING, openSeq = null).copy(flagged = true)
            rig.storeSetWith(
                setSession(6, Kind.POST_QUANTUM, ours = false, SessionState.LIVE, openSeq = 1),
                declared,
                declared = declared.id,
            )
            val stored = anchorRow(rig.bob.nodeId, armedUntil = 0L)
            rig.db.dmScopeAnchorDao().put(stored)
            val manager = rig.build(ratchet = ratchet)

            manager.reconcileScopeAnchors()
            assertNull("the stored row, naming none of the sessions", rig.anchorSession())
            assertEquals(
                1,
                rig.db
                    .dmScopeAnchorDao()
                    .all()
                    .count { it.peerId == rig.bob.nodeId && it.scopeId.contentEquals(stored.scopeId) },
            )

            rig.storeSetWith(
                setSession(6, Kind.POST_QUANTUM, ours = false, SessionState.LIVE, openSeq = 1),
                declared.copy(state = SessionState.LIVE),
            )
            manager.reconcileScopeAnchors()

            assertEquals("the first live session once the standing ended", 3, rig.anchorSession())
        }

    private suspend fun Rig.anchorArmedUntil(): Long? =
        db
            .dmScopeAnchorDao()
            .all()
            .singleOrNull { it.peerId == bob.nodeId }
            ?.armedUntil

    /** A rig whose one DM contact, Bob, is a set peer of a real [RatchetSessions] that exports his scopes. */
    private fun TestScope.setAnchorRig(): Pair<Rig, RatchetSessions> {
        val rig = Rig(backgroundScope)
        rig.stubProfileState(MutableStateFlow(0L))
        rig.stubHealState()
        coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId)
        coEvery { rig.groups.active() } returns emptyList()
        coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId))
        val ratchet =
            RatchetSessions(
                store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                transact = rig.db.sessionTransactor(),
                dhIdentityPriv = { ByteArray(32) { 1 } },
                spkPrivFor = { null },
                exportsSet = { it },
            )
        return rig to ratchet
    }

    // One stored set session, named by its fill byte; [openSeq] is its place in the open order (the unit's anchor reads it).
    private fun setSession(
        fill: Int,
        kind: Kind,
        ours: Boolean,
        state: SessionState,
        openSeq: Long?,
    ) = Session(
        id = SessionId.of(ByteArray(SessionId.SIZE) { fill.toByte() }),
        kind = kind,
        ours = ours,
        state = state,
        flagged = false,
        initAt = 1L,
        arrivedAt = 1L,
        addedAt = 1L,
        lastActivityAt = 1L,
        agingSince = null,
        prekeys = null,
        rootTag = null,
        migrated = false,
        lastOpenSeq = openSeq,
    )

    private fun setRoot(fill: Int) = ByteArray(32) { (fill * 13 + it).toByte() }

    // Stores [sessions] as the set toward Bob, each keyed by its fill's root; our pending ones unconfirmed with an init.
    private suspend fun Rig.storeSetWith(
        vararg sessions: Session,
        declared: SessionId? = null,
        stateLost: Boolean = false,
        unconfirmed: Set<SessionId> = emptySet(),
    ) {
        val keys =
            sessions.associate {
                val pending = it.ours && it.state == SessionState.PENDING
                it.id to
                    SessionKeys(
                        root = setRoot(it.id.toByteArray()[0].toInt()),
                        confirmed = !pending && it.id !in unconfirmed,
                        initEphPub = if (pending) ByteArray(32) { 9 } else null,
                    )
            }
        val record =
            SessionSetRecord(PeerSessions(sessions = sessions.toList(), declared = declared, stateLost = stateLost), keys, enteredAt = 1L)
        RatchetRepository(db.ratchetDao(), clock = { now }).storeSet(bob.nodeId, record)
    }

    // The fill of the session Bob's anchor row names, or null with no row or a row naming none of [setRoot]'s.
    private suspend fun Rig.anchorSession(): Int? {
        val row = db.dmScopeAnchorDao().all().singleOrNull { it.peerId == bob.nodeId } ?: return null
        return (0..Byte.MAX_VALUE).firstOrNull {
            ScopeCrypto.dmScopeId(RatchetCrypto.exportRoot(setRoot(it)), me.nodeId, bob.nodeId).contentEquals(row.scopeId)
        }
    }

    /**
     * Round-4 finding 1: two keeper passes overlapping a confirmation. The stale one read the sessions before Bob
     * answered (nothing confirmed) and is held between its reads; the fresh one, after, writes Bob's new scope unarmed.
     * Were the stale one to prune after that write, `deleteUnarmed` would delete the fresh row (no session confirmed, no
     * pending reset in its reads) and a backup would carry no anchor. One pass at a time: the fresh row stays.
     */
    @Test
    fun twoOverlappingAnchorPassesAcrossAConfirmationKeepTheFreshRow() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId)
            coEvery { rig.groups.active() } returns emptyList()
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId))
            val ratchet =
                spyk(
                    RatchetSessions(
                        store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.now }),
                        transact = rig.db.sessionTransactor(),
                        dhIdentityPriv = { ByteArray(32) { 1 } },
                        spkPrivFor = { null },
                    ),
                )
            val root = ByteArray(32) { 4 }
            val answered = AtomicBoolean(false)
            coEvery { ratchet.exportedRoots() } answers {
                if (answered.get()) listOf(RatchetSessions.ExportedRoots(rig.bob.nodeId, root, null, 0L)) else emptyList()
            }
            val staleRead = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            coEvery { ratchet.ownPendingResets() } coAnswers {
                if (calls.getAndIncrement() == 0) {
                    staleRead.complete(Unit)
                    release.await()
                }
                emptyList()
            }
            val anchors = rig.db.dmScopeAnchorDao()
            anchors.put(anchorRow(rig.bob.nodeId, armedUntil = rig.clockNow + DAY_MS))
            val manager = rig.build(ratchet = ratchet)

            withContext(Dispatchers.Default) {
                val stale = launch { manager.reconcileScopeAnchors() }
                withTimeout(AWAIT_MS) { staleRead.await() }
                answered.set(true)
                val fresh = launch { manager.reconcileScopeAnchors() }
                // Without the lock the fresh pass writes now; with it, it waits behind the stale one. Either way, give it
                // the time to, then let the stale pass prune.
                withTimeoutOrNull(FRESH_PASS_MS) { fresh.join() }
                release.complete(Unit)
                withTimeout(AWAIT_MS) {
                    stale.join()
                    fresh.join()
                }
            }
            val row = checkNotNull(anchors.all().singleOrNull { it.peerId == rig.bob.nodeId }) { "the fresh row was pruned" }
            assertArrayEquals(ScopeCrypto.dmScopeId(root, rig.me.nodeId, rig.bob.nodeId), row.scopeId)
            assertEquals("unarmed: Bob answered", 0L, row.armedUntil)
        }

    /** A restored rig whose one DM contact, Bob, has an armed anchor and our restore reset; returns once it went. */
    private suspend fun TestScope.restoredWithBobArmed(): Rig {
        val rig = Rig(backgroundScope)
        rig.stubProfileState(MutableStateFlow(0L))
        rig.stubHealState()
        val restorePending = MutableStateFlow(true)
        coEvery { rig.settings.restorePending } returns restorePending
        coEvery { rig.settings.clearRestorePending() } answers {
            restorePending.value = false
            mockk(relaxed = true)
        }
        rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
        coEvery { rig.messages.distinctConversations() } returns listOf(rig.bob.nodeId)
        coEvery { rig.groups.active() } returns emptyList()
        coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId))
        rig.db.dmScopeAnchorDao().put(anchorRow(rig.bob.nodeId, armedUntil = 0L))
        rig.manager.start()
        rig.await(1) { if (restorePending.value) 0 else 1 }
        rig.await(1) { rig.resetInitsTo(rig.bob).size }
        return rig
    }

    /** Pins [p] again with prekey [prekeyId] (a fresh public half), as a newer profile of theirs would. */
    private fun Rig.repin(
        p: Party,
        prekeyId: Int,
    ) {
        coEvery { peers.find(p.nodeId) } returns
            PeerEntity(
                nodeId = p.nodeId,
                pubKey = p.bundle.encoded,
                capabilities = Protocol.LOCAL_CAPABILITIES and Protocol.CAP_CRYPTO_V3.inv(),
                prekeyId = prekeyId,
                prekeyPub = b64(RatchetCrypto.generateKeyPair().pub),
                prekeyProfileAt = prekeyId.toLong(),
                updatedAt = prekeyId.toLong(),
            )
    }

    /** The init ephemerals (hex) of every flagged reset this rig sent [p], one per frame id, in send order. */
    private fun Rig.resetInitsTo(p: Party): List<String> =
        transport.sent
            .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
            .distinctBy { it.id }
            .filter { it.type == FrameType.CHAT && it.recipientId == p.nodeId }
            .mapNotNull { env ->
                val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r ?: return@mapNotNull null
                r.init
                    ?.eph
                    ?.takeIf { r.flags and RatchetHeader.FLAG_RESET != 0 }
                    ?.let { hex(it) }
            }

    /** The flagged reset frames this rig sent [p], one per frame id, in send order. */
    private fun Rig.resetFramesTo(p: Party): List<RelayEnvelope> =
        transport.sent
            .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
            .distinctBy { it.id }
            .filter { env ->
                val flags =
                    WireCodec
                        .decodePayload<ChatContent>(env.payload)
                        ?.enc
                        ?.r
                        ?.flags ?: 0
                env.type == FrameType.CHAT && env.recipientId == p.nodeId && flags and RatchetHeader.FLAG_RESET != 0
            }

    /** A well-formed carried anchor row for [peer] (ADR 2026-11.dgj2), armed until [armedUntil]. */
    private fun anchorRow(
        peer: String,
        armedUntil: Long,
    ) = DmScopeAnchorEntity(peer, ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(32) { 3 }, armedUntil, updatedAt = 1L)

    // --- the heal basket (work item #63) ---

    @Test
    fun healRunsTheRetentionSweepsAndTheCustodyReplayOncePastTheirHourNotOnEveryCall() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the start's own pass sweeps and replays before it seeds
            assertEquals(1, rig.groupRoots.sweeps.get())
            assertEquals(1, rig.forwardStore.groupChatReads.get())

            rig.clockNow += HealFloors.RETENTION_SWEEP_MS / 4 // the first heartbeat, a quarter of an hour on
            rig.healAndAwait()
            assertEquals("a heal inside the hour leaves the retention sweep to the next", 1, rig.groupRoots.sweeps.get())
            assertEquals("a heal inside the hour leaves the custody replay to the next", 1, rig.forwardStore.groupChatReads.get())

            rig.clockNow += HealFloors.RETENTION_SWEEP_MS
            rig.healAndAwait()
            assertEquals(2, rig.groupRoots.sweeps.get())
            assertEquals(2, rig.forwardStore.groupChatReads.get())

            rig.clockNow += HealFloors.GROUP_REPLAY_MS - 1
            rig.healAndAwait()
            assertEquals("the floor is measured from the last run, not the last heal", 2, rig.groupRoots.sweeps.get())
            assertEquals(2, rig.forwardStore.groupChatReads.get())
        }

    @Test
    fun aHealWhileTheBasketIsStillRunningPokesTheRadiosAndLaunchesNoSecondBasket() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            // The start sweeps once too, in `resumePendingFetches`, a sibling of the seed awaited above: counted
            // before it lands, that sweep reads as a second basket (or parks on the hold below and passes for the
            // first).
            rig.await(1) { rig.forwardStore.sweeps.get() }
            val healsBefore =
                rig.metrics
                    .frames()
                    .healsCompleted
                    .toInt()
            val sweepsBefore = rig.forwardStore.sweeps.get()

            val hold = CompletableDeferred<Unit>()
            rig.forwardStore.holdSweep = hold
            rig.manager.heal() // the basket parks on its first step
            rig.await(sweepsBefore + 1) { rig.forwardStore.sweeps.get() }
            rig.manager.heal() // the pocket's motion trigger a second ahead of the open app's resume
            rig.manager.heal()
            assertEquals("every heal reaches the radios", 3, rig.transport.heals.get())

            hold.complete(Unit)
            rig.await(healsBefore + 1) {
                rig.metrics
                    .frames()
                    .healsCompleted
                    .toInt()
            }
            assertEquals("one basket ran for the three heals", sweepsBefore + 1, rig.forwardStore.sweeps.get())

            rig.forwardStore.holdSweep = null
            rig.healAndAwait() // the finished basket no longer stands in the way of the next
            assertEquals(sweepsBefore + 2, rig.forwardStore.sweeps.get())
        }

    // --- profile propagation ---

    @Test
    fun profileEditPublishesUnderAFreshFrameIdSoNothingDedupesItAwayAsAlreadySeen() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val publishedAt = MutableStateFlow(0L)
            val displayName = rig.stubProfileState(publishedAt)

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed, still nameless
            val seeded = rig.custodiedProfiles().single()

            rig.awaitProfileWatcher() // the edit must not beat the watcher's combine to the flow
            // A real edit lands at a later instant than the seed — as the lab capture showed, a display name
            // is typically saved seconds after onboarding published the (still nameless) profile.
            rig.clockNow = rig.now + 26_000
            displayName.value = "Alex"
            rig.await(1) { rig.floodedProfiles().size } // the edit re-floods either way; the id is the question

            val flooded = rig.floodedProfiles().single()
            assertEquals("the edit floods the new name", "Alex", WireCodec.decodePayload<ProfileContent>(flooded.payload)?.name)
            assertNotEquals(
                "the edit must carry a FRESH frame id — under the seeded id a receiver drops it at the " +
                    "SeenSet before handleProfile ever parses it, and the new name is never applied",
                seeded.id,
                flooded.id,
            )

            val custodied = rig.custodiedProfiles()
            assertEquals(
                "and it must reach custody as its own row: on a repeated id ForwardSync.onSeen " +
                    "short-circuits on store.has(id), leaving the pre-edit bytes to be re-served",
                2,
                custodied.size,
            )
            assertEquals(
                "the row a late joiner is re-served carries the edited name",
                "Alex",
                WireCodec.decodePayload<ProfileContent>(custodied.last().payload)?.name,
            )
        }

    @Test
    fun aSettingsWriteThatChangesNothingNeverRepublishesTheProfile() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val publishedAt = MutableStateFlow(0L)
            rig.stubProfileState(publishedAt)

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed
            rig.awaitProfileWatcher()

            // What a write to ANY DataStore key looks like to the watcher: every projection re-emits its
            // unchanged value. With `drop(1)` ahead of `distinctUntilChanged` this was the first value distinct
            // ever saw, and every launch published a "changed" profile on the first settings write after start.
            rig.status.emit("")
            withContext(Dispatchers.Default) { delay(300) }
            assertEquals("nothing changed, so nothing floods", 0, rig.floodedProfiles().size)
            assertEquals("and custody keeps the one seeded row", 1, rig.custodiedProfiles().size)

            // A real edit still publishes, once.
            rig.clockNow = rig.now + 26_000
            rig.status.emit("out walking")
            rig.await(1) { rig.floodedProfiles().size }
            assertEquals("out walking", WireCodec.decodePayload<ProfileContent>(rig.floodedProfiles().single().payload)?.status)
        }

    /**
     * #335: custody's quota evicts our own profile frame like anyone's, and a settings write to any key after that is no
     * edit. It used to count as one — a fresh version, a flood, and a sealed copy to every confirmed session, each of which
     * custody kept everywhere — so in a crowd the stores filled with an unchanged profile and DMs left them undelivered. The
     * watcher judges the frame we published, kept beside its stamp; a real edit still publishes once.
     */
    @Test
    fun aSettingsWriteWithOurProfileGoneFromCustodyMintsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val version = MutableStateFlow(3L)
            coEvery { rig.settings.profileVersion } returns version
            coEvery { rig.settings.setProfileVersion(any()) } answers {
                version.value = firstArg()
                mockk(relaxed = true)
            }
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            rig.answered(rig.bob)

            fun fanouts() = (rig.metrics.seals().ctlDmSealedBy[CtlDmPurpose.PROFILE_FANOUT] ?: 0L).toInt()

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed
            rig.awaitProfileWatcher()
            // The whole seeding pass, not just its first row: one still running would write the row back after the remove.
            rig.await(1) { if (rig.manager.profileSeedDone) 1 else 0 }
            // The start's own sealed copy: the per-version dedupe is in memory, so the first heal owes bob this version.
            rig.healAndAwait()
            rig.await(1) { fanouts() }
            val versionBefore = version.value
            val floodedBefore = rig.floodedProfiles().size

            // As custody's quota would evict it: the frame for the current stamp is gone from our own store.
            rig.custodiedProfiles().forEach { rig.forwardStore.remove(it.id) }
            rig.clockNow = rig.now + 26_000
            rig.status.emit("") // a write that changes nothing the profile carries
            withContext(Dispatchers.Default) { delay(300) }
            assertEquals("an eviction is not an edit: no new version", versionBefore, version.value)
            assertEquals("and nothing floods", floodedBefore, rig.floodedProfiles().size)
            rig.healAndAwait()
            assertEquals("and nothing is sealed to the session again", 1, fanouts())

            // A real edit still publishes, once, and is the only republish counted.
            rig.clockNow = rig.now + 52_000
            rig.status.emit("out walking")
            rig.await(floodedBefore + 1) { rig.floodedProfiles().size }
            assertEquals("out walking", WireCodec.decodePayload<ProfileContent>(rig.floodedProfiles().last().payload)?.status)
            assertEquals(mapOf(ProfileRepublishCause.PRESENTATION_CHANGED to 1L), rig.metrics.seals().profileRepublishedBy)
            rig.manager.stop()
        }

    /**
     * After an eviction our profile goes back into custody, and onto the air, as the bytes peers already hold under its id
     * (ADR 2026-09.y5f3, #335), never re-signed from what the envelope reads now: here a prekey that moved under the same
     * stamp, which a re-signing would carry as a second set of bytes under one id — a spool scope that never converges.
     */
    @Test
    fun anEvictedProfileGoesBackByteForByteThoughThePrekeyMoved() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed
            rig.await(1) { if (rig.manager.profileSeedDone) 1 else 0 }
            val seeded = rig.forwardStore.frames().single { it.envelope.type == FrameType.PROFILE }
            val id = seeded.envelope.id

            rig.forwardStore.remove(id)
            coEvery { rig.identity.currentPrekey(any()) } returns SignedPrekey(2, ByteArray(32) { 7 }, ByteArray(64) { 7 }, rig.now)
            rig.transport.sighted.value = setOf(Peer(rig.bob.nodeId)) // first sighting: the bootstrap flood reads ownProfile()
            rig.await(1) { rig.profileCopiesOnWire(id) }

            val flooded =
                rig.transport.sent
                    .first { (wire, to) -> to == null && WireCodec.decodeEnvelope(wire.signed)?.id == id }
                    .first
            assertArrayEquals("the flood carries the bytes signed at the seed", seeded.signed, flooded.signed)
            assertArrayEquals(seeded.sig, flooded.sig)
            val held = rig.forwardStore.frames().single { it.envelope.id == id }
            assertArrayEquals("and custody holds them again", seeded.signed, held.signed)
            assertArrayEquals(seeded.sig, held.sig)
            rig.manager.stop()
        }

    /**
     * A re-store after an eviction is not a fresh signing, so the check that makes a fresh signing with other capabilities
     * an edit (ADR 2026-11.264w) does not run on it: the frame goes back under its own id, and no version or stamp moves.
     */
    @Test
    fun anEvictedProfileGoesBackUnderItsOwnStampThoughTheRecordedCapabilitiesMoved() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val publishedAt = MutableStateFlow(0L)
            rig.stubProfileState(publishedAt)
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed
            rig.await(1) { if (rig.manager.profileSeedDone) 1 else 0 }
            val id = rig.custodiedProfiles().single().id
            val stamp = publishedAt.value

            rig.forwardStore.remove(id)
            rig.ownProfileCapabilities.value = (rig.ownProfileCapabilities.value ?: 0L) xor Protocol.CAP_LORA_DIRECT
            rig.transport.sighted.value = setOf(Peer(rig.bob.nodeId))
            rig.await(1) { rig.floodedProfiles().size }

            assertEquals("the reflood carries the evicted frame's id", listOf(id), rig.floodedProfiles().map { it.id })
            assertEquals("and the stamp did not move: nothing was minted", stamp, publishedAt.value)
            rig.manager.stop()
        }

    /**
     * The first start of a build that keeps the frame: custody's row for the current stamp is what every plane has been
     * serving, so it becomes the kept frame, and an eviction after that mints nothing.
     */
    @Test
    fun aCustodiedRowBecomesTheKeptFrameAndItsEvictionMintsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed
            rig.awaitProfileWatcher()
            rig.await(1) { if (rig.manager.profileSeedDone) 1 else 0 }
            val row = rig.forwardStore.frames().single { it.envelope.type == FrameType.PROFILE }

            rig.ownProfileFrame.value = null // as a build before #335 left it
            rig.transport.sighted.value = setOf(Peer(rig.bob.nodeId)) // the reflood reads ownProfile(): the row, kept
            rig.await(1) { rig.profileCopiesOnWire(row.envelope.id) } // keeps before it returns the bytes it floods
            val kept = rig.ownProfileFrame.value
            assertNotNull("the row became the kept frame", kept)
            assertArrayEquals(row.signed, kept!!.signed)
            assertArrayEquals(row.sig, kept.sig)

            rig.forwardStore.remove(row.envelope.id)
            rig.clockNow = rig.now + 26_000
            rig.status.emit("")
            withContext(Dispatchers.Default) { delay(300) }
            assertEquals("one frame, the seed's", listOf(row.envelope.id), rig.floodedProfiles().map { it.id })

            // A real edit, awaited: the watcher judges one value at a time, so a republish the eviction caused, however
            // late, is counted before this one and fails the exact map below.
            rig.clockNow = rig.now + 52_000
            rig.status.emit("out walking")
            rig.await(2) { rig.floodedProfiles().size }
            assertEquals(mapOf(ProfileRepublishCause.PRESENTATION_CHANGED to 1L), rig.metrics.seals().profileRepublishedBy)
            rig.manager.stop()
        }

    /**
     * The first-sighting reflood (#73): a peer flapping in and out of `reachable` — a Wi-Fi Aware edge peer
     * across the 150 s linger — re-enters as a newcomer every time, but the frame id is stable and every
     * receiver drops a copy inside its SeenSet window, so re-flooding for it is airtime nobody keeps. One
     * flood per (frame, peer) per window; a genuinely new peer still floods, and a lapsed window floods again.
     */
    @Test
    fun aLingerFlapDoesNotRefloodTheProfileInsideTheSeenWindow() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed
            val id = rig.custodiedProfiles().single().id

            rig.transport.sighted.value = setOf(Peer(rig.bob.nodeId)) // first sighting: the bootstrap flood
            rig.await(1) { rig.profileCopiesOnWire(id) }

            // Out past the linger and back, well past the 30 s floor: a newcomer again, but one that holds the id.
            rig.clockNow += 40_000
            rig.flap(Peer(rig.bob.nodeId))
            withContext(Dispatchers.Default) { delay(300) }
            assertEquals("a flap inside the seen window is not a flood", 1, rig.profileCopiesOnWire(id))

            // A peer never flooded for is still owed the frame on first sighting.
            rig.clockNow += 40_000
            rig.transport.sighted.value = setOf(Peer(rig.bob.nodeId), Peer("stranger"))
            rig.await(2) { rig.profileCopiesOnWire(id) }

            // Once the receivers' window has lapsed, a returning peer would keep a copy again — so it gets one.
            rig.clockNow += SeenSet.DEFAULT_TTL_MS + 1
            rig.flap(Peer(rig.bob.nodeId))
            rig.await(3) { rig.profileCopiesOnWire(id) }
        }

    /** The memo is keyed on the frame too: an edit's fresh id is owed to a flapping peer whatever it held before. */
    @Test
    fun aProfileEditIsRefloodedToAFlappingPeerOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val displayName = rig.stubProfileState(MutableStateFlow(0L))
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            val seeded = rig.custodiedProfiles().single().id
            rig.awaitProfileWatcher()

            rig.transport.sighted.value = setOf(Peer(rig.bob.nodeId))
            rig.await(1) { rig.profileCopiesOnWire(seeded) }

            rig.clockNow = rig.now + 26_000
            displayName.value = "Alex"
            rig.await(2) { rig.floodedProfiles().size } // the edit floods under a fresh id, to everyone
            val edited = rig.floodedProfiles().map { it.id }.single { it != seeded }
            assertEquals(1, rig.profileCopiesOnWire(edited))

            // Bob flaps: it was memoed for the seeded frame, never for this one — so it floods, once.
            rig.clockNow += 40_000
            rig.flap(Peer(rig.bob.nodeId))
            rig.await(2) { rig.profileCopiesOnWire(edited) }

            rig.clockNow += 40_000
            rig.flap(Peer(rig.bob.nodeId))
            withContext(Dispatchers.Default) { delay(300) }
            assertEquals("the second flap is inside the window", 2, rig.profileCopiesOnWire(edited))
            assertEquals("and the seeded frame was never re-flooded", 1, rig.profileCopiesOnWire(seeded))
        }

    @Test
    fun anEditMadeWhileTheMeshWasStoppedIsPublishedWhenItStarts() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val publishedAt = MutableStateFlow(0L)
            val displayName = rig.stubProfileState(publishedAt)

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed, still nameless
            rig.awaitProfileWatcher()
            val seeded = rig.custodiedProfiles().single()
            rig.manager.stop()

            // The name is set while the mesh is off: no watcher runs, and the next start finds a stamp that
            // is not stale, so the seed reuses the custodied — nameless — bytes. The watcher's first value
            // is what catches it: custody presents something other than the settings, so it publishes once.
            displayName.value = "Alex"
            rig.clockNow = rig.now + 26_000
            rig.manager.start()
            rig.await(1) { rig.floodedProfiles().size }
            val flooded = rig.floodedProfiles().single()
            assertEquals("Alex", WireCodec.decodePayload<ProfileContent>(flooded.payload)?.name)
            assertNotEquals("under a fresh id, so nobody dedupes it as the seed", seeded.id, flooded.id)
        }

    @Test
    fun aBuildThatGainsACapabilityRepublishesItsProfileWhenItStarts() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            rig.awaitProfileWatcher()
            val seeded = rig.custodiedProfiles().single()
            assertEquals(0L, WireCodec.decodePayload<ProfileContent>(seeded.payload)!!.capabilities!! and Protocol.CAP_CALL)
            assertTrue("an unchanged build publishes nothing at start", rig.floodedProfiles().isEmpty())
            rig.manager.stop()

            // The same phone's next build wires calls. Its stamp is not stale, so without the capability check the
            // start would reuse the held bytes, and peers would not learn CAP_CALL until an edit or the 12 h republish.
            val calling = rig.build(extraCapabilities = Protocol.CAP_CALL)
            rig.clockNow = rig.now + 26_000
            calling.start()
            rig.await(1) { rig.floodedProfiles().size }
            val flooded = rig.floodedProfiles().single()
            assertEquals(Protocol.CAP_CALL, WireCodec.decodePayload<ProfileContent>(flooded.payload)!!.capabilities!! and Protocol.CAP_CALL)
            assertNotEquals("under a fresh stamp, never a second set of bytes under the old one", seeded.id, flooded.id)
            calling.stop()
        }

    /**
     * The first start of a build that records its profile's capabilities finds none and republishes as an edit, one
     * version bump past every profile from before (ADR 2026-11.264w): a peer's stored capabilities follow the profile
     * version, so an older frame at the old version can never take the link-proof bit back. The next start finds them
     * recorded and bumps nothing.
     */
    @Test
    fun theFirstStartWithNoRecordedCapabilitiesBumpsTheVersionOnceAndTheNextDoesNot() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            val version = MutableStateFlow(41L)
            coEvery { rig.settings.profileVersion } returns version
            coEvery { rig.settings.setProfileVersion(any()) } answers {
                version.value = firstArg()
                mockk(relaxed = true)
            }
            rig.ownProfileCapabilities.value = null

            rig.manager.start()
            rig.await(1) { rig.floodedProfiles().size }
            rig.awaitProfileWatcher()
            val bumped = WireCodec.decodePayload<ProfileContent>(rig.floodedProfiles().single().payload)!!
            assertTrue("past every profile from before", bumped.version!! > 41L)
            assertEquals(Protocol.CAP_LINK_PROOF, bumped.capabilities!! and Protocol.CAP_LINK_PROOF)
            assertEquals(bumped.capabilities, rig.ownProfileCapabilities.value)
            val after = version.value
            rig.manager.stop()

            val next = rig.build()
            rig.clockNow = rig.now + 26_000
            next.start()
            // The second seeding's end, past its capability check and its stale refresh: only then is "nothing" a reading.
            rig.await(1) { if (next.profileSeedDone) 1 else 0 }
            rig.awaitProfileWatcher()
            assertEquals("the next start publishes nothing", 1, rig.floodedProfiles().size)
            assertEquals("and bumps nothing", after, version.value)
            next.stop()
        }

    /**
     * A neighbour linked before the start's seeding runs gets our profile from its link-up push, which signs before the
     * start-time capability check: that signing is the edit itself, never the new bits at the old version (ADR
     * 2026-11.264w; the crypto-reviewer's race).
     */
    @Test
    fun aProfileSignedAheadOfTheStartsCheckStillCarriesNewCapabilitiesOnlyPastTheOldVersion() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            val version = MutableStateFlow(41L)
            coEvery { rig.settings.profileVersion } returns version
            coEvery { rig.settings.setProfileVersion(any()) } answers {
                version.value = firstArg()
                mockk(relaxed = true)
            }
            rig.ownProfileCapabilities.value = null
            rig.transport.nearby.value = setOf(Peer(NodeId.derive("linked-early")))

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            rig.awaitProfileWatcher()

            val signed = (rig.custodiedProfiles() + rig.floodedProfiles()).map { WireCodec.decodePayload<ProfileContent>(it.payload)!! }
            val proving = signed.filter { it.capabilities!! and Protocol.CAP_LINK_PROOF != 0L }
            assertTrue("a profile carrying the bit was signed", proving.isNotEmpty())
            for (p in proving) {
                assertTrue("signed at ${p.version}, not past 41", p.version!! > 41L)
            }
        }

    @Test
    fun theProfileAdvertisesTheBoundBoardAndRepublishesWhenItChangesOrClears() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val publishedAt = MutableStateFlow(0L)
            rig.stubProfileState(publishedAt)

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed, no board
            assertNull(WireCodec.decodePayload<ProfileContent>(rig.custodiedProfiles().single().payload)!!.loraNode)

            rig.awaitProfileWatcher()
            rig.clockNow = rig.now + 26_000
            rig.loraBoard.value = LoraBoard(0xdeadbeefL, "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=") // one edit: one flood
            rig.await(1) { rig.floodedProfiles().size }
            val claimed = WireCodec.decodePayload<ProfileContent>(rig.floodedProfiles().single().payload)!!
            assertEquals("the profile now names the board", 0xdeadbeefL, claimed.loraNode)
            assertEquals("and the key it signs under", "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=", claimed.loraKey)

            rig.clockNow = rig.now + 52_000
            rig.loraBoard.value = null // unbound: the next profile omits both, which is how a clear arrives
            rig.await(2) { rig.floodedProfiles().size }
            val cleared = WireCodec.decodePayload<ProfileContent>(rig.floodedProfiles().last().payload)!!
            assertNull(cleared.loraNode)
            assertNull(cleared.loraKey)
        }

    @Test
    fun aBoardWithoutASigningKeyAdvertisesOnlyItsNumber() =
        runTest(UnconfinedTestDispatcher()) {
            // A pre-2.8 board reports in with no key (the transport withholds one that would verify nothing).
            val rig = Rig(backgroundScope)
            val publishedAt = MutableStateFlow(0L)
            rig.stubProfileState(publishedAt)
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            rig.awaitProfileWatcher()
            rig.clockNow = rig.now + 26_000
            rig.loraBoard.value = LoraBoard(0xdeadbeefL, key = null)
            rig.await(1) { rig.floodedProfiles().size }
            val content = WireCodec.decodePayload<ProfileContent>(rig.floodedProfiles().single().payload)!!
            assertEquals(0xdeadbeefL, content.loraNode)
            assertNull("no key, no key field", content.loraKey)
        }

    /**
     * Edits queued behind a busy watcher are judged as the settings stand when it reaches them, never as each was
     * written. A status edit's publish is held at its version write while a board binds and a rename land behind it,
     * which is how a boards-everywhere lab boot goes (the board binds, then the rename, while the watcher is still on
     * an earlier value). The held publish signs the settings of its own moment, so its frame already carries all
     * three; each queued value used to mint that frame again under a new version, one flood and one sealed update to
     * every contact apiece.
     */
    @Test
    fun editsQueuedBehindAPublishAreCarriedByItsFrameAndNotFloodedAgain() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val displayName = rig.stubProfileState(MutableStateFlow(0L))
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed
            rig.awaitProfileWatcher()

            // The first publish waits at its version write: an event the watcher reaches only once it is busy.
            val publishing = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var held = false
            coEvery { rig.settings.setProfileVersion(any()) } coAnswers {
                if (!held) {
                    held = true
                    publishing.complete(Unit)
                    release.await()
                }
                mockk(relaxed = true)
            }
            rig.clockNow = rig.now + 26_000
            rig.status.emit("out walking")
            withContext(Dispatchers.Default) { withTimeout(AWAIT_MS) { publishing.await() } }
            rig.loraBoard.value = LoraBoard(0xdeadbeefL, key = null)
            displayName.value = "Alex"
            release.complete(Unit)

            rig.await(1) { rig.floodedProfiles().size }
            val first = WireCodec.decodePayload<ProfileContent>(rig.floodedProfiles().first().payload)!!
            assertEquals(
                "the held publish signed the settings of its moment",
                Triple("out walking", 0xdeadbeefL, "Alex"),
                Triple(first.status, first.loraNode, first.name),
            )
            // An absence, so a bound: the time the values queued behind it get to flood if they are going to.
            withContext(Dispatchers.Default) { delay(2_000) }
            assertEquals("so nothing queued behind it floods again", 1, rig.floodedProfiles().size)
        }

    /**
     * An edit and its revert, written while a publish signs the edit, are both published. DataStore hands a busy
     * subscriber only its latest data, so the watcher can miss a bind the publish in flight read and signed, and see
     * the unbind as a re-emission of the value it last had. A `distinctUntilChanged` dropped that re-emission as no
     * change, and the profile kept naming a board the settings no longer held until the next edit. The rig's board
     * flow is a StateFlow, which can't miss a value that way, so the miss is staged: the getter answers the bind only
     * inside the status edit's own publish (armed by its version write, which comes ahead of the signing's reads and
     * which no judgment makes), and the watcher's subscription, taken at start, never sees it.
     */
    @Test
    fun aRevertWrittenWhileAPublishSignsTheEditIsPublishedToo() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed
            rig.awaitProfileWatcher()

            // The bind, as the next publish's reads see it and the watcher's subscription never does. Scoped to that one
            // publish, so a judgment still running (the watcher's first, behind the seed's tail) reads the board unbound.
            val bound = MutableStateFlow(LoraBoard(0xdeadbeefL, key = null))
            val armed = AtomicBoolean(true)
            val signing = AtomicBoolean(false)
            coEvery { rig.settings.setProfileVersion(any()) } coAnswers {
                if (armed.compareAndSet(true, false)) signing.set(true)
                mockk(relaxed = true)
            }
            every { rig.settings.loraBoard } answers { if (signing.get()) bound else rig.loraBoard }
            rig.clockNow = rig.now + 26_000
            rig.status.emit("out walking")
            rig.await(1) { rig.floodedProfiles().size }

            fun boards() = rig.floodedProfiles().map { WireCodec.decodePayload<ProfileContent>(it.payload)?.loraNode }
            assertEquals("the status edit's publish signed the bind", listOf(0xdeadbeefL), boards())

            // The unbind: the settings read the board gone again, and its write re-emits the value the watcher last had.
            signing.set(false)
            rig.status.emit("out walking")
            val second =
                withContext(Dispatchers.Default) {
                    withTimeoutOrNull(AWAIT_MS) { while (rig.floodedProfiles().size < 2) delay(POLL_MS) }
                }
            assertNotNull("the revert was never published, flooded boards ${boards()}", second)
            assertEquals("then its revert took the board off again", listOf(0xdeadbeefL, null), boards())
        }

    @Test
    fun switchingOpenToChatOnRepublishesAProfileCarryingTheFlag() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val publishedAt = MutableStateFlow(0L)
            rig.stubProfileState(publishedAt)

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size } // the startup custody seed, flag off
            assertFalse(WireCodec.decodePayload<ProfileContent>(rig.custodiedProfiles().single().payload)!!.openToChat)

            rig.awaitProfileWatcher()
            rig.clockNow = rig.now + 26_000
            rig.openToChat.value = true // the switch on the Settings screen: a profile edit like a rename
            rig.await(1) { rig.floodedProfiles().size }

            val flooded = rig.floodedProfiles().single()
            assertTrue(
                "the flip publishes a fresh profile carrying the flag",
                WireCodec.decodePayload<ProfileContent>(flooded.payload)!!.openToChat,
            )
        }

    /**
     * Publishing our `pqkeys` (ADR 2026-11.d97g, the pqxdh contract §4 "When a phone publishes"): with post-quantum on, the
     * first start mints, signs and floods the frame — a canonical id, `relay = true`, never custodied — records it, and
     * then republishes the profile, which carries `CAP_PQ` and `pqv` = the frame's version. A rotation publishes again at
     * a higher version; nothing else does.
     */
    @Test
    fun withPostQuantumOnTheFirstMintPublishesPqkeysThenAProfileCarryingTheBitAndPqv() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val pq = rig.PqKeysFake()
            val manager = rig.build(postQuantum = PostQuantumSwitch(buildDefault = true))
            rig.transport.nearby.value = setOf(Peer(rig.bob.nodeId))

            manager.start()
            rig.await(1) { rig.floodedPqKeys().size }

            val (wire, env) = rig.floodedPqKeys().single()
            assertTrue("a canonical id, or every shipped build drops it", FrameId.admits(env))
            assertTrue(wire.relay)
            assertTrue(MessageCrypto.verify(rig.me.bundle, wire.sig, wire.signed))
            val content = checkNotNull(WireCodec.decodePayload<PqKeysContent>(env.payload))
            val recorded = checkNotNull(pq.published)
            assertEquals(recorded.version, content.version)
            assertArrayEquals("the author serves its frame byte for byte", recorded.signed, wire.signed)
            assertEquals(1, content.kem.id)
            assertTrue(MessageCrypto.verify(rig.me.bundle, content.kem.sig, RatchetCrypto.pqspkSigningBytes(1, content.kem.pub)))
            val signedBytes =
                RatchetCrypto.pqkeysSigningBytes(
                    rig.me.nodeId,
                    rig.me.bundle.sigPublicKey(),
                    rig.me.bundle.dhPublicKey(),
                    content.version,
                    content.kem.id,
                    content.kem.pub,
                )
            assertTrue(PqCrypto.mlDsaVerify(content.idk.pub, signedBytes, content.idk.sig))
            rig.await(1) { rig.floodedProfiles().count { p -> profileCarriesPq(p, content.version) } }
            // After that barrier: the publish and the profile behind it are done, and neither custodied the frame.
            assertTrue("pqkeys is not custodial", rig.forwardStore.frames().none { it.envelope.type == FrameType.PQKEYS })

            // A rotation (the X25519 prekey's week): published again, at a higher version, and the profile follows.
            pq.kemId = 2
            rig.healAndAwait(manager)
            assertEquals(2, rig.floodedPqKeys().size)
            val rotated =
                checkNotNull(
                    WireCodec.decodePayload<PqKeysContent>(
                        rig
                            .floodedPqKeys()
                            .last()
                            .second.payload,
                    ),
                )
            assertEquals(2, rotated.kem.id)
            assertTrue(rotated.version > content.version)
            rig.await(1) { rig.floodedProfiles().count { p -> profileCarriesPq(p, rotated.version) } }

            // A heal with nothing rotated publishes nothing.
            rig.healAndAwait(manager)
            assertEquals(2, rig.floodedPqKeys().size)
            manager.stop()
        }

    /**
     * The start-up publish with nothing linked (the pqxdh contract §4, revision 9): recorded at once, flooded once at the
     * session's first link-up as the same frame under the same id; and a restart before that link-up floods at the next
     * session's. A later link-up floods nothing more.
     */
    @Test
    fun aPublishWithNothingLinkedFloodsOnceAtTheFirstLinkUpEvenAcrossARestart() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val pq = rig.PqKeysFake()
            val first = rig.build(postQuantum = PostQuantumSwitch(buildDefault = true))

            first.start()
            rig.await(1) { rig.custodiedProfiles().size }
            val recorded = checkNotNull(pq.published)
            assertTrue("nothing linked: nothing flooded yet", rig.floodedPqKeys().isEmpty())
            assertTrue(pq.floodOwed)
            first.stop()

            // A restart before any link-up: the next session floods at its first.
            val second = rig.build(postQuantum = PostQuantumSwitch(buildDefault = true))
            second.start()
            rig.transport.nearby.value = setOf(Peer(rig.bob.nodeId))
            rig.await(1) { rig.floodedPqKeys().size }

            val (wire, _) = rig.floodedPqKeys().single()
            assertArrayEquals("the recorded frame, byte for byte", recorded.signed, wire.signed)
            // The mark follows the originate on another thread: awaited, never read as implied by the frame.
            rig.await(1) { if (pq.floodOwed) 0 else 1 }
            val copies = rig.transport.sent.size
            val both = setOf(Peer(rig.bob.nodeId), Peer("carol"))
            rig.transport.nearby.value = both
            rig.await(1) { if (rig.transport.everyCollectorHandled(both)) 1 else 0 }
            assertEquals("one publish, one frame id", 1, rig.floodedPqKeys().size)
            assertEquals(
                "no second flood of it",
                rig.transport.sent
                    .take(copies)
                    .count { WireCodec.decodeEnvelope(it.first.signed)?.type == FrameType.PQKEYS },
                rig.transport.sent.count { WireCodec.decodeEnvelope(it.first.signed)?.type == FrameType.PQKEYS },
            )
            assertEquals("never a republish", recorded.version, pq.published?.version)
            second.stop()
        }

    /**
     * The deferred flood runs in its own round after the newcomers' hooks: a Keystore refusing the flag's write leaves the
     * frame flooded (originate goes first), the flag owed, and every newcomer hook run — our profile reached the newcomer.
     */
    @Test
    fun aFloodWhoseFlagWriteThrowsStillRunsEveryNewcomerHook() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val pq = rig.PqKeysFake()
            pq.markFails = true
            val manager = rig.build(postQuantum = PostQuantumSwitch(buildDefault = true))
            manager.start()
            rig.await(1) { rig.custodiedProfiles().size }
            assertTrue(rig.floodedPqKeys().isEmpty())

            val bob = Peer(rig.bob.nodeId)
            rig.transport.nearby.value = setOf(bob)
            rig.await(1) { rig.floodedPqKeys().size }
            rig.await(1) { if (rig.transport.everyCollectorHandled(setOf(bob))) 1 else 0 }

            assertTrue("the flag stays owed", pq.floodOwed)
            assertTrue(
                "the newcomer was handed our profile",
                rig.transport.sent.any { (wire, to) -> to == bob && WireCodec.decodeEnvelope(wire.signed)?.type == FrameType.PROFILE },
            )
            manager.stop()
        }

    @Test
    fun withPostQuantumOffNothingIsPublishedAndTheProfileCarriesNoBit() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            val pq = rig.PqKeysFake()

            rig.manager.start()
            rig.await(1) { rig.custodiedProfiles().size }

            assertTrue(rig.floodedPqKeys().isEmpty())
            assertNull(pq.published)
            // Every profile custodied so far: a second can land between the await and the read.
            rig.custodiedProfiles().forEach { custodied ->
                val profile = checkNotNull(WireCodec.decodePayload<ProfileContent>(custodied.payload))
                assertEquals(0L, (profile.capabilities ?: 0L) and Protocol.CAP_PQ)
                assertNull(profile.pqv)
            }
            rig.manager.stop()
        }

    @Test
    fun aPublishThatFailsLeavesTheBitOffTheProfileAndStaysOwed() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            val pq = rig.PqKeysFake()
            pq.signFails = true
            val manager = rig.build(postQuantum = PostQuantumSwitch(buildDefault = true))
            rig.transport.nearby.value = setOf(Peer(rig.bob.nodeId))

            manager.start()
            rig.await(1) { rig.custodiedProfiles().size }

            assertTrue(rig.floodedPqKeys().isEmpty())
            // Every profile custodied so far: a second can land between the await and the read (a stress run's flake).
            rig.custodiedProfiles().forEach { custodied ->
                val profile = checkNotNull(WireCodec.decodePayload<ProfileContent>(custodied.payload))
                assertEquals("the bit rides only after a publish", 0L, (profile.capabilities ?: 0L) and Protocol.CAP_PQ)
                assertNull(profile.pqv)
            }
            // The next heal tries again.
            pq.signFails = false
            rig.healAndAwait(manager)
            assertEquals(1, rig.floodedPqKeys().size)
            manager.stop()
        }

    /**
     * The stage 3 reviews (#329's shape, and main's restore re-seal kept): a restore's reset held for our readiness goes at
     * the pin toward a kept peer or a group co-member, blocked or not (ADR 010); a peer blocked, or only a request, keeps
     * its hold, which goes once it is unblocked or accepted.
     */
    @Test
    fun aRestoreResetHeldForThePinGoesToAKeptPeerOrACoMemberAndWaitsForTheRest() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val me = rig.me.nodeId
            val carol = "carol-accepted"
            val dave = "dave-a-request"
            val eve = "eve-blocked-member"
            val blocked = MutableStateFlow(setOf(rig.bob.nodeId, eve))
            val accepted = MutableStateFlow(setOf(rig.bob.nodeId, carol))
            coEvery { rig.settings.blockedNodeIds } returns blocked
            coEvery { rig.settings.acceptedConversations } returns accepted
            coEvery { rig.messages.observeConversationsIAuthoredIn(any()) } returns MutableStateFlow(emptyList())
            val members = GroupMembersStore.encode(listOf(me, eve))
            val group = GroupEntity(groupId = "g-1", name = "", members = members, createdBy = me, createdAt = 1L)
            coEvery { rig.groups.active() } returns listOf(group)
            rig.manager.restoreResetsAwaitingPq += listOf(rig.bob.nodeId, carol, dave, eve)

            assertTrue("a kept contact", rig.manager.takeRestoreResetOwed(carol))
            assertTrue("a blocked co-member still gets it (ADR 010)", rig.manager.takeRestoreResetOwed(eve))
            assertFalse("blocked: held", rig.manager.takeRestoreResetOwed(rig.bob.nodeId))
            assertFalse("only a request: held", rig.manager.takeRestoreResetOwed(dave))
            assertEquals(setOf(rig.bob.nodeId, dave), rig.manager.restoreResetsAwaitingPq.toSet())

            blocked.value = setOf(eve)
            assertTrue("unblocked: it goes", rig.manager.takeRestoreResetOwed(rig.bob.nodeId))
            accepted.value = setOf(rig.bob.nodeId, carol, dave)
            assertTrue("accepted: it goes", rig.manager.takeRestoreResetOwed(dave))
            assertTrue("every hold ended", rig.manager.restoreResetsAwaitingPq.isEmpty())
        }

    /**
     * The release itself (the stage 3 reviews, the unit-test review): a restore's reset held for a peer blocked at the pin
     * is not sent while the block stands, and goes — v4, flagged, once — when the unblock releases it
     * ([MeshManager.releaseRestoreReset], the block-list watch's `onUnblocked`), with readiness toward the peer staged.
     */
    @Test
    fun aRestoreResetHeldForABlockedPeerIsSentWhenTheUnblockReleasesIt() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            val blocked = MutableStateFlow(setOf(rig.bob.nodeId))
            coEvery { rig.settings.blockedNodeIds } returns blocked
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(rig.bob.nodeId))
            coEvery { rig.messages.observeConversationsIAuthoredIn(any()) } returns MutableStateFlow(emptyList())
            coEvery { rig.groups.active() } returns emptyList()
            val bobKem = PqCrypto.mlKemPublicKey(PqCrypto.mlKemNewSeed())
            val readyPeer = RatchetSessions.PqPeer(locked = true, kem = RatchetEngine.PeerKemPrekey(1, bobKem))
            val ratchet =
                RatchetSessions(
                    store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.clockNow }),
                    transact = rig.db.sessionTransactor(),
                    dhIdentityPriv = { ByteArray(32) { 1 } },
                    spkPrivFor = { null },
                    pqPeer = { readyPeer },
                )
            val manager = rig.build(postQuantum = PostQuantumSwitch(buildDefault = true), ratchet = ratchet)
            val idk = ByteArray(PqCrypto.MLDSA_PK_BYTES) { 7 }
            manager.pqKeys.store(
                nodeId = rig.bob.nodeId,
                idkPub = idk,
                version = rig.clockNow,
                kemId = 1,
                kemPub = bobKem,
                signed = ByteArray(8),
                sig = ByteArray(64),
                now = 1L,
            )
            assertTrue("ready toward Bob", manager.pqReady(rig.bob.nodeId))
            manager.restoreResetsAwaitingPq += rig.bob.nodeId

            assertFalse("blocked: held", manager.releaseRestoreReset(rig.bob.nodeId))
            assertTrue("nothing sent", rig.resetInitsTo(rig.bob).isEmpty())

            blocked.value = emptySet()
            assertTrue("unblocked: released", manager.releaseRestoreReset(rig.bob.nodeId))
            assertEquals("the restore's reset, once", 1, rig.resetInitsTo(rig.bob).size)
            assertTrue("the hold ended", manager.restoreResetsAwaitingPq.isEmpty())
            assertFalse("nothing left to release", manager.releaseRestoreReset(rig.bob.nodeId))
            assertEquals(1, rig.resetInitsTo(rig.bob).size)
        }

    /** A post-quantum manager whose ratchet is ready toward Bob while [ready] says so, Bob accepted and pinned. */
    private inner class RestoreHoldRig(
        val rig: Rig,
        prekey: Boolean = true,
    ) {
        var ready = true
        private val bobKem = PqCrypto.mlKemPublicKey(PqCrypto.mlKemNewSeed())
        val ratchet =
            RatchetSessions(
                store = RatchetRepository(rig.db.ratchetDao(), clock = { rig.clockNow }),
                transact = rig.db.sessionTransactor(),
                dhIdentityPriv = { ByteArray(32) { 1 } },
                spkPrivFor = { null },
                pqPeer = {
                    if (ready) {
                        RatchetSessions.PqPeer(locked = true, kem = RatchetEngine.PeerKemPrekey(1, bobKem))
                    } else {
                        RatchetSessions.PqPeer.CLASSICAL
                    }
                },
            )
        val manager: MeshManager
        val bob = rig.bob.nodeId

        init {
            rig.stubProfileState(MutableStateFlow(0L))
            rig.stubHealState()
            if (prekey) {
                rig.pinRatchetCapable(rig.bob, RatchetCrypto.generateKeyPair().pub)
            } else {
                coEvery { rig.peers.find(bob) } returns
                    PeerEntity(nodeId = bob, pubKey = rig.bob.bundle.encoded, capabilities = Protocol.LOCAL_CAPABILITIES, updatedAt = 1L)
            }
            coEvery { rig.settings.acceptedConversations } returns MutableStateFlow(setOf(bob))
            coEvery { rig.messages.observeConversationsIAuthoredIn(any()) } returns MutableStateFlow(emptyList())
            coEvery { rig.groups.active() } returns emptyList()
            manager = rig.build(postQuantum = PostQuantumSwitch(buildDefault = true), ratchet = ratchet)
        }

        suspend fun pinBob() {
            manager.pqKeys.store(bob, ByteArray(PqCrypto.MLDSA_PK_BYTES) { 7 }, rig.clockNow, 1, bobKem, ByteArray(8), ByteArray(64), 1L)
            assertTrue("ready toward Bob", manager.pqReady(bob))
        }
    }

    /**
     * The pqxdh contract §8, revision 38: a held restore reset whose release is declined for a reason that will clear keeps
     * its hold. Our own classical reset to Bob went just before we became ready toward him, so the release meets that
     * reset's floor and declines (§7's rule 2). The hold stays, with a retry a minute on; the next periodic pass past the
     * floor sends it, v4. Before the fix the release took the hold before sending, and the decline dropped it for good.
     */
    @Test
    fun aRestoreResetDeclinedInsideOurFloorStaysHeldAndGoesOnTheNextPassAfterIt() =
        runTest(UnconfinedTestDispatcher()) {
            val h = RestoreHoldRig(Rig(backgroundScope))
            h.ready = false
            assertNull("our classical reset goes", h.manager.forceRatchetReset(h.bob))
            assertEquals(1, h.rig.resetInitsTo(h.rig.bob).size)
            h.ready = true
            h.pinBob()
            h.manager.restoreResetsAwaitingPq += h.bob

            assertTrue(h.manager.releaseRestoreReset(h.bob))
            assertEquals("declined inside the floor: nothing more sent", 1, h.rig.resetInitsTo(h.rig.bob).size)
            assertTrue("still held", h.bob in h.manager.restoreResetsAwaitingPq)
            assertEquals(h.rig.clockNow + MeshManager.RestoreRetry.FIRST_RETRY_MS, h.manager.restoreResetRetryAt(h.bob))

            h.rig.clockNow += RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS
            h.manager.pqRetryTick()
            val frames = h.rig.resetFramesTo(h.rig.bob)
            assertEquals("the pass after the floor sends it", 2, frames.size)
            assertEquals(EncEnvelope.VERSION_DM_PQ, checkNotNull(WireCodec.decodePayload<ChatContent>(frames.last().payload)?.enc).v)
            assertTrue("the hold ended", h.manager.restoreResetsAwaitingPq.isEmpty())
            assertNull(h.manager.restoreResetRetryAt(h.bob))
        }

    /**
     * Revision 38: a release declined because a reset already went since the restore ends the hold, since that reset did
     * the restore's job. Our own v4 reset to Bob is pending; the restore's reset declines and is never retried.
     */
    @Test
    fun aRestoreResetDeclinedBecauseAResetAlreadyWentIsDropped() =
        runTest(UnconfinedTestDispatcher()) {
            val h = RestoreHoldRig(Rig(backgroundScope))
            h.pinBob()
            assertNull(h.manager.forceRatchetReset(h.bob))
            h.manager.restoreResetsAwaitingPq += h.bob

            assertTrue(h.manager.releaseRestoreReset(h.bob))
            assertTrue("dropped", h.manager.restoreResetsAwaitingPq.isEmpty())
            assertNull("no retry owed", h.manager.restoreResetRetryAt(h.bob))
            h.rig.clockNow += MeshManager.RestoreRetry.MAX_RETRY_MS
            h.manager.pqRetryTick()
            assertEquals("only our own reset ever went", 1, h.rig.resetInitsTo(h.rig.bob).size)
        }

    /**
     * Revision 38: the periodic pass is not a fourth trigger. A hold that never declined (Bob is ready and kept, but no pin,
     * accept, verify or unblock has run since it was held) is not sent by the pass, and stays held for those triggers.
     */
    @Test
    fun thePeriodicPassNeverSendsAHoldThatHasNotDeclined() =
        runTest(UnconfinedTestDispatcher()) {
            val h = RestoreHoldRig(Rig(backgroundScope))
            h.pinBob()
            h.manager.restoreResetsAwaitingPq += h.bob

            h.manager.pqRetryTick()
            h.rig.clockNow += MeshManager.RestoreRetry.MAX_RETRY_MS
            h.manager.pqRetryTick()
            assertTrue("nothing sent", h.rig.resetInitsTo(h.rig.bob).isEmpty())
            assertTrue("still held for a trigger", h.bob in h.manager.restoreResetsAwaitingPq)
        }

    /**
     * Revision 38's back-off: a hold declined for want of a usable prekey is retried by the pass from a minute on, doubling
     * per decline, and a pass before the retry-not-before leaves it alone.
     */
    @Test
    fun aDeclinedRestoreHoldBacksOffDoubling() =
        runTest(UnconfinedTestDispatcher()) {
            val h = RestoreHoldRig(Rig(backgroundScope), prekey = false)
            h.pinBob()
            h.manager.restoreResetsAwaitingPq += h.bob
            val t = h.rig.clockNow

            h.manager.releaseRestoreReset(h.bob)
            assertEquals("no prekey: held, a minute on", t + MeshManager.RestoreRetry.FIRST_RETRY_MS, h.manager.restoreResetRetryAt(h.bob))
            h.rig.clockNow = t + MeshManager.RestoreRetry.FIRST_RETRY_MS / 2
            h.manager.pqRetryTick()
            assertEquals("not yet due: untouched", t + MeshManager.RestoreRetry.FIRST_RETRY_MS, h.manager.restoreResetRetryAt(h.bob))
            h.rig.clockNow = t + MeshManager.RestoreRetry.FIRST_RETRY_MS
            h.manager.pqRetryTick()
            assertEquals("then two", t + 3 * MeshManager.RestoreRetry.FIRST_RETRY_MS, h.manager.restoreResetRetryAt(h.bob))
            h.rig.clockNow = t + 3 * MeshManager.RestoreRetry.FIRST_RETRY_MS
            h.manager.pqRetryTick()
            assertEquals("then four", t + 7 * MeshManager.RestoreRetry.FIRST_RETRY_MS, h.manager.restoreResetRetryAt(h.bob))
            assertTrue(h.bob in h.manager.restoreResetsAwaitingPq)
            assertTrue(h.rig.resetInitsTo(h.rig.bob).isEmpty())
        }

    private fun profileCarriesPq(
        env: RelayEnvelope,
        version: Long,
    ): Boolean {
        val content = WireCodec.decodePayload<ProfileContent>(env.payload) ?: return false
        return (content.capabilities ?: 0L) and Protocol.CAP_PQ != 0L && content.pqv == version
    }

    // --- message edits (ADR 2026-12.awwd) ---

    /** Backs the edit reads and writes of [Rig.messages] with one row, as the guarded SQL would. */
    private fun Rig.editableRow(row: MessageEntity): () -> MessageEntity {
        var current = row
        coEvery { messages.find(row.id) } answers { current }
        coEvery { messages.applyOwnEdit(any(), any(), any()) } answers {
            val e = firstArg<MessageRepository.EditWrite>()
            if (e.messageId != current.id || e.editSeq != current.editSeq + 1) {
                false
            } else {
                current =
                    current.copy(
                        body = e.body,
                        styles = e.styles,
                        mentions = e.mentions,
                        editSeq = e.editSeq,
                        editSentAt = e.editSentAt,
                        editedAt = e.editedAt,
                        editId = e.editId,
                        editAcked = false,
                    )
                true
            }
        }
        return { current }
    }

    /**
     * Our edit writes our row first (numbered one past it, on our clock), then sends an ordinary sealed chat under a fresh
     * id: the new words, a reply naming the original with an empty author and snippet, and `ed`. A reset's re-seal sends
     * the unacked edit again under that id and stamp, never a new one.
     */
    @Test
    fun anEditIsANumberedReplyAndAResetResealsItUnderItsOwnIdAndStamp() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            rig.pin(rig.bob)
            assertTrue(rig.manager.sendChat("see you at 6", recipientId = rig.bob.nodeId))
            advanceUntilIdle()
            val current = rig.editableRow(rig.saved.single().copy(sentAt = rig.clockNow))

            assertEquals(EditOutcome.Unchanged, rig.manager.editMessage(current().id, "see you at 6"))
            assertEquals(EditOutcome.Refused, rig.manager.editMessage(current().id, "   "))
            assertEquals(EditOutcome.Sent, rig.manager.editMessage(current().id, "see you at 7"))
            advanceUntilIdle()
            val edited = current()
            assertEquals("see you at 7", edited.body)
            assertEquals(1, edited.editSeq)
            assertEquals(rig.clockNow, edited.editSentAt)
            val editId = checkNotNull(edited.editId)
            assertEquals("no row of its own", 1, rig.saved.size)

            val frame = rig.sentChatFrames().single { it.id == editId }
            assertEquals(edited.editSentAt, frame.sentAt)
            val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(frame.payload)?.enc)
            val header = MessageCrypto.header(editId, rig.me.nodeId, frame.sentAt, rig.bob.nodeId)
            val opened = checkNotNull(rig.bob.crypto.open(enc, header, rig.bob.nodeId))
            assertEquals("see you at 7", opened.body)
            assertEquals(1L, opened.ed)
            assertEquals(ReplyRef(edited.id, rig.me.nodeId, "", ""), opened.replyTo)
            assertNull(opened.attachmentHash)

            coEvery { rig.messages.unackedEditsTo(rig.bob.nodeId, rig.me.nodeId, any()) } returns listOf(edited)
            rig.clockNow += 60_000 // a re-seal stamped on the clock would now differ from the edit's own stamp
            rig.manager.resealRecentDmsTo(rig.bob.nodeId)
            advanceUntilIdle()
            val again =
                rig.transport.sent
                    .mapNotNull { WireCodec.decodeEnvelope(it.first.signed) }
                    .filter { it.type == FrameType.CHAT && it.id == editId }
            assertEquals("re-sealed once, under its own id", 2, again.distinctBy { it.payload.toList() }.size)
            assertTrue("and its own stamp", again.all { it.sentAt == edited.editSentAt })
        }

    /**
     * An edit whose seal finds no key stays unsent on its row ([MessageEntity.editSent], persisted, so a restart in between
     * loses nothing: nothing in memory carries it), a DM's and a group's alike, and goes out under its own id and stamp once
     * someone it can be sealed to is pinned, and only then is marked sent.
     */
    @Test
    fun aKeylessEditStaysUnsentOnItsRowAndGoesOnceItsPeerIsPinned() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val me = rig.me.nodeId
            val bob = rig.bob.nodeId
            val dm =
                MessageEntity(
                    id = FrameId.new(),
                    senderId = me,
                    recipientId = bob,
                    conversationId = bob,
                    body = "hi",
                    sentAt = rig.clockNow,
                    received = false,
                )
            val dmNow = rig.editableRow(dm)
            assertEquals(EditOutcome.Sent, rig.manager.editMessage(dm.id, "hello"))
            val dmEdited = dmNow()

            val gid = Conversations.groupIdFor(listOf(me, bob))
            coEvery { rig.groups.find(gid) } returns GroupEntity(gid, "G", GroupMembersStore.encode(listOf(me, bob)), me, 0L)
            val post = dm.copy(id = FrameId.new(), recipientId = null, conversationId = gid, body = "g")
            val postNow = rig.editableRow(post)
            assertEquals(EditOutcome.Sent, rig.manager.editMessage(post.id, "g, edited"))
            val postEdited = postNow()
            advanceUntilIdle()

            val editIds = listOf(checkNotNull(dmEdited.editId), checkNotNull(postEdited.editId))
            assertTrue("nothing sealed: no key", rig.sentChatFrames().none { it.id in editIds })
            coVerify(exactly = 0) { rig.messages.markEditSent(any(), any()) }

            // What a restarted process reads: the rows alone.
            coEvery { rig.messages.unsentEditsFor(bob, me) } returns listOf(dmEdited, postEdited)
            rig.pin(rig.bob)
            rig.clockNow += 60_000 // a flush stamped on the clock would now differ from each edit's own stamp
            rig.manager.flushPendingFor(bob)
            advanceUntilIdle()
            val sent = rig.sentChatFrames().filter { it.id in editIds }
            assertEquals(editIds.toSet(), sent.map { it.id }.toSet())
            assertEquals(setOf(dmEdited.editSentAt, postEdited.editSentAt), sent.map { it.sentAt }.toSet())
            editIds.forEach { id -> coVerify { rig.messages.markEditSent(id, me) } }
        }

    /** A message that never left is rewritten in place: no edit number, no frame. Past ten edits nothing is edited. */
    @Test
    fun anUnsentMessageIsRewrittenAndTheTenthEditIsTheLast() =
        runTest(UnconfinedTestDispatcher()) {
            val rig = Rig(backgroundScope)
            val unsent =
                MessageEntity(
                    id = FrameId.new(),
                    senderId = rig.me.nodeId,
                    recipientId = rig.bob.nodeId,
                    conversationId = rig.bob.nodeId,
                    body = "teh",
                    sentAt = rig.clockNow,
                    received = false,
                    pendingKey = true,
                )
            rig.editableRow(unsent)
            coEvery { rig.messages.rewriteUnsent(any(), any(), any(), any(), any(), any(), any()) } returns true
            assertEquals(EditOutcome.Rewritten, rig.manager.editMessage(unsent.id, "the"))
            coVerify(exactly = 0) { rig.messages.applyOwnEdit(any(), any(), any()) }
            assertTrue(rig.sentChatFrames().isEmpty())

            val tenTimes = unsent.copy(id = FrameId.new(), pendingKey = false, editSeq = EditRules.MAX_EDITS)
            rig.editableRow(tenTimes)
            assertEquals(EditOutcome.Refused, rig.manager.editMessage(tenTimes.id, "once more"))
            val stale = unsent.copy(id = FrameId.new(), pendingKey = false, sentAt = rig.clockNow - EditRules.EDIT_WINDOW_MS - 1)
            rig.editableRow(stale)
            assertEquals(EditOutcome.Refused, rig.manager.editMessage(stale.id, "too late"))
        }
}

/** One compact copy the manager offered the LoRa plane ([LoraDirectSink.offer]). */
internal class LoraOffer(
    val recipientId: String,
    val frameId: String,
    val sentAt: Long,
    val plaintext: ByteArray,
    val kind: DirectKind,
)

/** The sealed MeshCore claim's journal in memory (ADR 2026-11.gsqu, Stage 4), recording each version minted. */
private class FakeMeshcoreClaims : MeshcoreClaimJournal {
    override val boardKey = MutableStateFlow<String?>(null)

    /** The board's bind signature, beside [boardKey] (ADR 2026-11.gsqu, Stage 5d). */
    val bindSig = MutableStateFlow<String?>(null)
    override val board = combine(boardKey, bindSig) { key, sig -> MeshcoreBoardReport(key, sig) }
    override val sealedVersion = MutableStateFlow(0L)
    override val publishedFingerprint = MutableStateFlow<String?>(null)
    val puts = CopyOnWriteArrayList<Long>()

    override suspend fun putSealed(
        version: Long,
        fingerprint: String,
    ) {
        sealedVersion.value = version
        publishedFingerprint.value = fingerprint
        puts += version
    }
}

/** RFC 8032 TEST 1's public key: a full-order Ed25519 point, as a MeshCore board's is. */
private const val MESHCORE_KEY = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo="

/**
 * The stand-in seen-copy queue's capacity in the set-sender case: below its 101-copy flood, so a stranger's copy that took a
 * slot would show as a drop. Not a mirror of `MeshManager.SEEN_COPY_QUEUE`.
 */
private const val SEEN_COPY_BOUND = 64

/**
 * The production order for a facade over a rig's real database (`di/MeshModule`): its write transaction, then the facade's
 * mutex. A pass-through over a real database inverts it against the decrypt path's `db.withWriteTransaction { commitOpen }`,
 * the deadlock [SessionTransactor] records; it hung `InboundPipelineTest`'s rig.
 */
private fun KnitDatabase.sessionTransactor(): SessionTransactor =
    object : SessionTransactor {
        override suspend fun <T> transact(block: suspend () -> T): T = withWriteTransaction { block() }
    }
