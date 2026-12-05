@file:OptIn(ExperimentalCoroutinesApi::class) // UnconfinedTestDispatcher / setMain / advanceUntilIdle are experimental kotlinx APIs

package app.getknit.knit.mesh

import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import app.getknit.knit.TextLimits
import app.getknit.knit.call.GroupBeacon
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.LaneKeyLookup
import app.getknit.knit.call.SessionKey
import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkWire
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.MeshBlobStore
import app.getknit.knit.data.MessageReceiptRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerPqRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.ReactionRepository
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.adts
import app.getknit.knit.data.blob.RequestOnlyBlob
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.group.toGroupInfo
import app.getknit.knit.data.image.PreviewThumbs
import app.getknit.knit.data.message.AttachmentFetchRow
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.MentionStore
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.PeerRename
import app.getknit.knit.data.message.QuoteSettlement
import app.getknit.knit.data.message.REPLY_SNIPPET_MAX
import app.getknit.knit.data.message.StatusNotices
import app.getknit.knit.data.message.isStatusNotice
import app.getknit.knit.data.message.receivedPlane
import app.getknit.knit.data.message.settledWith
import app.getknit.knit.data.message.videoInfo
import app.getknit.knit.data.message.writtenBy
import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.data.presencekey.PresenceKeyRepository
import app.getknit.knit.data.ratchet.GroupRatchetRepository
import app.getknit.knit.data.ratchet.LoraDirectSeenEntity
import app.getknit.knit.data.ratchet.LoraDirectSeenRepository
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.data.reaction.ReactionEntity
import app.getknit.knit.data.receipt.MessageReceiptEntity
import app.getknit.knit.data.scopeconfig.ScopeConfigRepository
import app.getknit.knit.data.settings.ChatMutes
import app.getknit.knit.data.settings.ContactRequestBook
import app.getknit.knit.data.settings.FakeContactRequests
import app.getknit.knit.data.settings.InboundSettings
import app.getknit.knit.identity.Alias
import app.getknit.knit.identity.IdentitySource
import app.getknit.knit.identity.NamePresenter
import app.getknit.knit.identity.NodeId
import app.getknit.knit.identity.PeerLabels
import app.getknit.knit.mesh.crypto.AesGcm
import app.getknit.knit.mesh.crypto.AttachmentCrypto
import app.getknit.knit.mesh.crypto.GroupLaneSeal
import app.getknit.knit.mesh.crypto.GroupTalkSeal
import app.getknit.knit.mesh.crypto.MeshcoreBindFixture
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.PresenceKeyFrame
import app.getknit.knit.mesh.crypto.PresenceKeyPolicy
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.SealBytes
import app.getknit.knit.mesh.crypto.TinkInit
import app.getknit.knit.mesh.crypto.XeddsaVerify
import app.getknit.knit.mesh.crypto.b64
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.sealBytes
import app.getknit.knit.mesh.link.FileIntake
import app.getknit.knit.mesh.link.LinkClaims
import app.getknit.knit.mesh.lora.OpenedDirect
import app.getknit.knit.mesh.protocol.BlobCancelContent
import app.getknit.knit.mesh.protocol.BlobHasContent
import app.getknit.knit.mesh.protocol.BlobHasItem
import app.getknit.knit.mesh.protocol.BlobHaveContent
import app.getknit.knit.mesh.protocol.BlobProgressContent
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
import app.getknit.knit.mesh.protocol.GroupLaneInvite
import app.getknit.knit.mesh.protocol.GroupLeaveContent
import app.getknit.knit.mesh.protocol.GroupRatchetHeader
import app.getknit.knit.mesh.protocol.GroupSeed
import app.getknit.knit.mesh.protocol.GroupTalkKeyPayload
import app.getknit.knit.mesh.protocol.KeyReqContent
import app.getknit.knit.mesh.protocol.LinkCand
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.mesh.protocol.LinkSignal
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.PqIdentity
import app.getknit.knit.mesh.protocol.PqInit
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.PqPrekey
import app.getknit.knit.mesh.protocol.PrekeyInfo
import app.getknit.knit.mesh.protocol.PresenceKeyPayload
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.ProfilePayload
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import app.getknit.knit.mesh.protocol.ReactionContent
import app.getknit.knit.mesh.protocol.ReactionPayload
import app.getknit.knit.mesh.protocol.ReceiptContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.ScopeConfigPayload
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.TestThumbs
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.mesh.protocol.TranscriptJson
import app.getknit.knit.mesh.protocol.TransferPayload
import app.getknit.knit.mesh.protocol.TypingContent
import app.getknit.knit.mesh.protocol.VectorFiles
import app.getknit.knit.mesh.protocol.VectorParty
import app.getknit.knit.mesh.protocol.VideoInfo
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.protocol.fromHex
import app.getknit.knit.mesh.protocol.toHex
import app.getknit.knit.mesh.spool.ScopeSync
import app.getknit.knit.moderation.ImageScreeningService
import app.getknit.knit.moderation.ShippedWordList
import app.getknit.knit.notifications.NotifConversation
import app.getknit.knit.notifications.NotifMessage
import app.getknit.knit.notifications.Notifier
import app.getknit.knit.notifications.meshcoreReactionKey
import app.getknit.knit.notifications.reactionNotificationKey
import app.getknit.knit.transfer.TransferNotice
import app.getknit.knit.ui.chat.EVERYONE_NAME
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.hybrid.HpkePrivateKey
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/**
 * The keystone integration test the review's finding #4 called for: it drives the **real**
 * [InboundPipeline.onDeliver] end-to-end (verify → custody → dispatch → decrypt → deliver/ack) with real
 * Tink keypairs, the real DTN services ([ForwardSync]/[KeyExchange]/[PendingInbound]/[AckSync]), a
 * [FakeLoopTransport], and mockk stand-ins for the concrete Room-backed repos. It pins down the security
 * gate and all three ordering contracts the extraction exists to make mechanical:
 *
 *  - **custody-before-relay** — a relayed floodable frame is carried before it is (or isn't) delivered.
 *  - **replay-runs-last** — a profile pins the sender's key, then replays the frame parked before it.
 *  - **no-throw-out-of-onDeliver** — an unauthenticatable frame is dropped (counted) without throwing.
 *
 * Runs under Robolectric so `android.util.Log` (used throughout the pipeline) is shadowed on the JVM.
 */
@Suppress("LargeClass", "TooManyFunctions") // cohesive single-SUT suite over one shared Rig; splitting would scatter it
@RunWith(RobolectricTestRunner::class)
class InboundPipelineTest {
    /** A device identity: its cipher (private keys), its public bundle, and the nodeId it derives to. */
    private class Party(
        val crypto: MessageCrypto,
        val bundle: PublicKeyBundle,
        /** The raw X25519 identity scalar (the extraction IdentityKeyStore.dhIdentityPrivate performs). */
        val dhPriv: ByteArray,
    ) {
        val nodeId: String = NodeId.fromPublicKeyBundle(bundle.encoded)

        /** Wraps + signs [env] with this party's key (mirrors MeshManager.sign). */
        fun sign(
            env: RelayEnvelope,
            relay: Boolean = true,
        ): WireEnvelope {
            val signed = WireCodec.encodeEnvelope(env)
            return WireEnvelope(relay = relay, sig = crypto.signRaw(signed), signed = signed)
        }
    }

    private fun party(): Party {
        TinkInit.ensure()
        val hybrid = KeysetHandle.generateNew(KeyTemplates.get(HYBRID_TEMPLATE).toParameters(), RegistryConfiguration.get())
        val sig = KeysetHandle.generateNew(KeyTemplates.get("ED25519_RAW").toParameters(), RegistryConfiguration.get())
        val dhPriv =
            (hybrid.primary.key as HpkePrivateKey).privateKeyBytes.toByteArray(InsecureSecretKeyAccess.get())
        return Party(MessageCrypto(hybrid, sig), PublicKeyBundle.fromPrivate(hybrid, sig), dhPriv)
    }

    private class FakeIdentity(
        private val self: Party,
    ) : IdentitySource {
        override suspend fun nodeId(): String = self.nodeId

        override fun publicKeyBundle(): String = self.bundle.encoded
    }

    private class FakeSettings : InboundSettings {
        val blocked = MutableStateFlow(emptySet<String>())
        override val blockedNodeIds get() = blocked
        override val blockedDeviceTags = MutableStateFlow(emptySet<String>())
        override val contentFilteringEnabled = MutableStateFlow(true)
        override val bluetoothDownloadLimitBytes = MutableStateFlow<Long?>(null)
        override val ownAvatarHash = MutableStateFlow<String?>(null)
        override val displayName = MutableStateFlow("Me")
        val accepted = MutableStateFlow(emptySet<String>())
        override val acceptedConversations get() = accepted
        override val typingIndicatorsEnabled = MutableStateFlow(true)
        val muted = MutableStateFlow(emptyMap<String, Long>())
        override val chatMutedUntil get() = muted

        override suspend fun block(
            nodeId: String,
            deviceTag: String?,
        ) {
            blocked.value = blocked.value + nodeId
            // As SettingsStore.block does: the tag rides beside the id, so continuity can follow a re-keyed phone.
            if (deviceTag != null) blockedDeviceTags.value = blockedDeviceTags.value + deviceTag
        }
    }

    /** Minimal in-memory [ForwardStore] so a test can assert what the pipeline custodied. */
    private class FakeForwardStore : ForwardStore {
        private val frames = linkedMapOf<String, CarriedFrame>()

        // id → the source each write named (custody-carry-policy §3), as the store was told it.
        val sources = linkedMapOf<String, String?>()

        // id → how far [age] moved the row's expiry back.
        private val aged = mutableMapOf<String, Long>()

        override suspend fun store(
            frame: CarriedFrame,
            origin: Int,
            now: Long,
            source: String?,
        ): Boolean {
            frames.putIfAbsent(frame.envelope.id, frame)
            sources[frame.envelope.id] = source
            return true
        }

        override suspend fun liveFrames(now: Long): List<CarriedFrame> = frames.values.toList()

        override suspend fun liveIds(now: Long): List<String> = frames.keys.toList()

        override suspend fun attachmentsNeedingFetch(now: Long): Map<String, String> = emptyMap()

        override suspend fun recipientOf(id: String): String? = frames[id]?.envelope?.recipientId

        override suspend fun has(id: String): Boolean = frames.containsKey(id)

        // As `ForwardDao.liveRow` reads it (`expiresAt >= now`): a row past its frame-global expiry is not served though
        // `has` still counts it unswept. DM-form rows only; the room's shorter TTL is not modelled.
        override suspend fun frame(
            id: String,
            now: Long,
        ): CarriedFrame? = frames[id]?.takeIf { now <= it.envelope.sentAt - (aged[id] ?: 0L) + ForwardRepository.DEFAULT_TTL_MS }

        override suspend fun remove(id: String) {
            frames.remove(id)
        }

        /** Re-dates the held row [id] [byMs] earlier, so its frame-global expiry passes while it stays unswept (`has` true). */
        fun age(
            id: String,
            byMs: Long,
        ) {
            check(frames.containsKey(id))
            aged[id] = byMs
        }

        override suspend fun sweepExpired(now: Long): Int = 0
    }

    /** The pipeline under test wired with real DTN services + crypto + transport and mocked repos. */
    private inner class Rig(
        scope: CoroutineScope,
        // A fixed identity and prekey for a test that replays a vector file's frames (ratchet-v1.json's negatives).
        val self: Party = party(),
        val selfSpk: RatchetCrypto.KeyPair = RatchetCrypto.generateKeyPair(),
        holdsSpk: Boolean = true,
        // Spies the ratchet facade, so a test can see what it is asked to seal (the vector replay's tick check).
        spyRatchet: Boolean = false,
        // The facade's engine — a vector replay injects the recorded draws for the party's own seals.
        ratchetEngine: RatchetEngine = RatchetEngine(),
        // False wires no DM ✓✓ coalescer, as a pipeline with no LoRa plane runs: a LoRa DM's ✓✓ is sealed at once.
        withDmAcks: Boolean = true,
        // Whether the build takes direct links (ADR 2026-10.a5yj); only the `link` frames read it.
        linksWired: Boolean = true,
        // The re-ack ledger's bound, so a test can evict an entry at the cap.
        reAckCap: Int = ForwardRepository.DEFAULT_MAX_ROWS,
        // Whether the build runs the group walkie (`GROUP_WALKIE_WIRED`); only the `gcall` and `gtalk` frames read it.
        groupWalkie: Boolean = true,
        // Whether post-quantum is on (ADR 2026-11.d97g): off, as in every build before the flip, unless a test says.
        pq: Boolean = false,
        /** Our KEM prekey 1 (ADR 2026-11.d97g): what a v4 init to us encapsulates to. A vector replay passes the file's. */
        val selfKemSeed: ByteArray = PqCrypto.mlKemNewSeed(),
    ) {
        /** The post-quantum switch the pipeline reads, live; and the keep set ([PqKeepSet]) it reads. */
        @Volatile
        var pqOn = pq
        val pqKept: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** Every pin the pipeline reported after its commit: (node id, version, first pin). */
        val pqPinned = mutableListOf<Triple<String, Long, Boolean>>()

        /** The ids the pipeline reopened at the router (`MeshRouter.reopen`): (frame id, sender). */
        val reopened = mutableListOf<Pair<String, String>>()

        /**
         * The facade's one-minute reset floor, read on every use. The open path stamps the floor on the wall clock, so a
         * test that needs it to end (the floored reset's re-open, ADR 2026-11.sfms) holds the full minute while a reset is
         * refused and then sets this to 0, rather than racing a short floor against the scheduler.
         */
        @Volatile
        var floorMs = RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS
        val transport = FakeLoopTransport(self.nodeId)
        val metrics = MeshMetrics()
        val forwardStore = FakeForwardStore()
        val peerMap = ConcurrentHashMap<String, PeerEntity>()

        /** Who must prove a link (ADR 2026-11.264w): fed each stored profile's capabilities after its commit. */
        val linkClaims = LinkClaims(metrics)

        /** `nodeId -> (signed bytes, stamp)` of every proof of key the pipeline handed the pin store (ADR 2026-09.g64k). */
        val proofs = ConcurrentHashMap<String, Pair<ByteArray, Long>>()

        /** `nodeId -> (frame, stamp)` the pin store keeps, newest stamp winning as `PeerDao.recordProfile` does. */
        val heldProfiles = ConcurrentHashMap<String, Pair<WireEnvelope, Long>>()
        val msgMap = ConcurrentHashMap<String, MessageEntity>()
        val groupMap = ConcurrentHashMap<String, GroupEntity>()

        // (groupId, memberId) -> the member's leave clock, as `group_member_clocks` holds it (ADR 2026-09.v6fu).
        val leftAtMap = ConcurrentHashMap<Pair<String, String>, Long>()
        val peers = mockk<PeerRepository>(relaxed = true)
        val messages = mockk<MessageRepository>(relaxed = true)

        // (messageId, acker) -> the stored per-recipient delivery row, so a test can assert WHO acked.
        val receiptMap = ConcurrentHashMap<Pair<String, String>, MessageReceiptEntity>()
        val receipts = mockk<MessageReceiptRepository>(relaxed = true)
        val groups = mockk<GroupRepository>(relaxed = true)
        val reactions = mockk<ReactionRepository>(relaxed = true)
        val blobs = mockk<BlobRepository>(relaxed = true)
        val imageScreening = mockk<ImageScreeningService>(relaxed = true)
        val blobStore = mockk<MeshBlobStore>(relaxed = true)

        /** The blobs the rig holds: [blobStore]'s `has` answers from it, and a mocked `blobs.insertArrived` adds to it. */
        val heldBlobs: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // A real in-memory DB purely as the transaction runner for reconcileGroup's db.withWriteTransaction; the repos
        // are mocked, so the mocked find/upsert calls just run harmlessly inside a real (empty) transaction.
        val db =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
                .allowMainThreadQueries()
                .build()

        /** The post-quantum pins and frames (ADR 2026-11.d97g), over the rig's real database. */
        val pqKeys = PeerPqRepository(db)
        val notifier = mockk<Notifier>(relaxed = true)
        val settings = FakeSettings()
        val blockList = MemoryBlockListState()

        // The requests to add someone back a marked intro records (ADR 2026-11.sc3w).
        val contactRequests = FakeContactRequests()

        // What the direct-transfer hook saw, and what it answers (true = a live incoming offer was admitted).
        val transferSignals = mutableListOf<Triple<String, TransferPayload, Long>>()

        // What the voice-call hook saw (CTL_CALL, call/CallManager).
        val callSignals = mutableListOf<Triple<String, CallPayload, Long>>()

        // What the walkie hook saw (handleTalk): each chunk's author, the hop it named and the link's transport.
        val talkHops = mutableListOf<Triple<String, String?, TransportKind>>()

        // The group walkie's seams (handleGroupCall, handleGroupTalk): each here beacon's key handed the call layer, as
        // (sender, group, sid, kid); each beacon of either phase, as (sender, group, sid, phase, kid); whether the call layer
        // takes a here's key; the keys it holds by (sender, kid); and each chunk it was handed.
        val groupTalkKeyCalls = mutableListOf<List<Any>>()
        val groupBeacons = mutableListOf<List<Any>>()
        var takesTalkKey: (sender: String, groupId: String, sid: String) -> Boolean = { _, _, _ -> true }
        val heldTalkKeys = ConcurrentHashMap<Pair<String, Int>, SessionKey>()
        val talkKeyStamps = mutableListOf<Long>()

        // Each beacon's cast flag as the hook was handed it (ADR 2026-12.f92p), in the order of [groupBeacons].
        val beaconCasts = mutableListOf<Boolean>()
        val groupChunks = mutableListOf<Pair<String, ByteArray>>()

        // The lane invite's seams (handleLaneInvite, ADR 2026-12.fc65): what the call layer answers for (sender, kid), every
        // `Newest` key it handed (to see each zeroed), each invite taken as (sender, group, sid, kid, ssid), and each
        // taken invite's object (to see its secret zeroed once the hook returned).
        var laneKeyOf: (sender: String, kid: Int) -> LaneKeyLookup = { _, _ -> LaneKeyLookup.NotJoined }
        val handedLaneKeys = mutableListOf<LaneKeyLookup.Newest>()
        val laneInvites = mutableListOf<List<Any>>()
        val laneInviteObjects = mutableListOf<GroupLaneInvite>()

        // Each committed rejoin the walkie was told of ([InboundPipeline]'s onGroupRejoin): (group, member, floored).
        val groupRejoins = mutableListOf<Triple<String, String, Boolean>>()

        // What the direct-link hook saw (handleLink): each signal's author, the signal and its stamp.
        val linkSignals = mutableListOf<Triple<String, LinkSignal, Long>>()

        // Whether each signal in [linkSignals] came over its sender's own sealed radio link (L-2-8), not a spool's sig.
        val linkViaRadio = mutableListOf<Boolean>()

        // The publish stamps of our own profile looping back — what the clone watch is handed (ADR 2026-09.ypcc).
        val selfProfileStamps = mutableListOf<Long>()

        // What the transfer manager makes of an offer: by default the payload's own name and size.
        var transferNotice: (TransferPayload) -> TransferNotice? = { TransferNotice(it.name.orEmpty(), it.size ?: 0L) }
        val forwardSync = ForwardSync(transport, forwardStore, clock = { 0L })

        // A spy so a test can verify what the pipeline asked to pull (the transport has no neighbor to ask).
        val blobExchange =
            spyk(
                BlobExchange(
                    transport,
                    blobStore,
                    selfId = { self.nodeId },
                    onObtained = { _, _ -> },
                    partials = PartialBlobs(Files.createTempDirectory("pipeline-parts").toFile()),
                ),
            )
        val keyExchange = KeyExchange(transport, selfId = { self.nodeId }, signRaw = self.crypto::signRaw, metrics = metrics)

        // AckSync's custody-escalation hooks, read lazily so a test can arm them (defaults keep escalation
        // off — every pre-existing test behaves exactly as before). ackNowMs is the tick clock a test
        // advances past the batch debounce.
        var ackNowMs = 0L
        var canSealTick: suspend (String) -> Boolean = { false }
        var originateTickHook: suspend (String, List<String>) -> Boolean = { _, _ -> false }
        val ackSync =
            AckSync(
                transport,
                selfId = { self.nodeId },
                signRaw = self.crypto::signRaw,
                metrics = metrics,
                now = { ackNowMs },
                canSeal = { canSealTick(it) },
                originateTick = { authorId, ids -> originateTickHook(authorId, ids) },
            )
        val pendingInbound = PendingInbound(metrics = metrics)
        val typingTracker = TypingTracker(scope)

        // Our side of the v2 epoch ratchet: a signed-prekey pair the fake "identity" serves, and the
        // session service over the REAL Room-backed store (the in-memory DB above) — v2 tests exercise
        // the actual applyOpen/commit SQL, not a fake.
        val ratchetMutex = Mutex()
        val ratchetStore = RatchetRepository(db.ratchetDao(), clock = { 5L })

        val ratchet =
            RatchetSessions(
                store = ratchetStore,
                dhIdentityPriv = { self.dhPriv },
                spkPrivFor = { id -> if (holdsSpk && id == SPK_ID) selfSpk.priv else null },
                engine = ratchetEngine,
                mutex = ratchetMutex,
                resetFloorMs = { floorMs },
                // As `di/MeshModule` wires it: our KEM seeds, and the lock and readiness off the rig's real pin table.
                kemSeedFor = { if (it == 1) selfKemSeed.copyOf() else null },
                pqKept = { it in pqKept },
                pqPeer = { id ->
                    val locked = pqKeys.locked(id)
                    PqReadiness.ratchetPeer(pqOn, locked, if (locked) pqKeys.keys(id) else null, nowMs)
                },
            ).let { if (spyRatchet) spyk(it) else it }

        /** The peers a refused downgrade raised a one-off post-quantum want for, and the kind rule's re-seals (peer, since). */
        val downgradeWants = mutableListOf<String>()
        val resealedSince = mutableListOf<Pair<String, Long>>()

        /** The KEM prekey our [self] publishes, as a peer's [RatchetEngine.initiate] takes it. */
        fun selfKem() = RatchetEngine.PeerKemPrekey(1, PqCrypto.mlKemPublicKey(selfKemSeed))

        /**
         * Pins [p]'s post-quantum keys (the lock) and a KEM prekey we are ready toward at [version], as a verified `pqkeys`
         * frame would; the pin's own time is [pinnedAt]. The frame bytes are placeholders: nothing here re-verifies them.
         * [kept] puts [p] in the keep set too, which the lock binds to (the pqxdh contract §8, revision 10).
         */
        suspend fun pinPq(
            p: Party,
            kemPub: ByteArray = PqCrypto.mlKemPublicKey(PqCrypto.mlKemNewSeed()),
            version: Long = nowMs,
            pinnedAt: Long = 1L,
            kept: Boolean = true,
        ) {
            if (kept) pqKept += p.nodeId
            pqKeys.store(p.nodeId, ByteArray(PqCrypto.MLDSA_PK_BYTES) { 7 }, version, 1, kemPub, ByteArray(8), ByteArray(64), pinnedAt)
        }

        /** `(sender, payload)` for every gossiped root the pipeline asked MeshManager to adopt, and what it answers. */
        val rootAdoptions = mutableListOf<Pair<String, GroupKeyPayload>>()
        var adoptRoot: (GroupKeyPayload) -> Boolean = { false }

        /** `(sender, payload, adopted)` for every post-commit root exchange the pipeline handed MeshManager. */
        val rootCtls = mutableListOf<Triple<String, GroupKeyPayload, Boolean>>()

        /** Every peer the ratchet reported a scope-root change for (ADR 2026-09.dcah), in order. */
        val rootChanges = mutableListOf<String>()

        init {
            scope.launch(Dispatchers.Unconfined) { ratchet.rootChanges.collect { rootChanges += it } }
        }

        // The group-ratchet facade over the REAL Room-backed store, sharing the DM facade's mutex exactly
        // as production wiring does (seed adoption runs inside a DM commit under that one lock).
        val groupRatchetStore = GroupRatchetRepository(db.groupRatchetDao())
        val groupRatchet = GroupRatchetSessions(store = groupRatchetStore, mutex = ratchetMutex)
        val originated = mutableListOf<RelayEnvelope>()
        val dmFlushes = mutableListOf<Pair<String, List<String>>>()
        val dmAcks = DmAckCoalescer(now = { nowMs }, flush = { a, ids -> dmFlushes += a to ids })

        /** The sealed DM receipts the pipeline filed, so a test can read an entry's era and floor (ADR 2026-10.8hn6). */
        val dmReAcks = DmReAckLedger(cap = reAckCap)

        /** `(authorId, frameId, content)` of every compact ✓✓ the pipeline offered the board (ADR 2026-10.x9fa). */
        val loraReceipts = mutableListOf<Triple<String, String, MessageContent>>()

        /** How many ✓✓ the hold had taken when each compact ✓✓ was offered: a decline holds first, since the offer suspends. */
        val heldAtLoraOffer = mutableListOf<Int>()

        /** Runs inside each compact ✓✓ offer: past a sealed receipt's seal, before its record, with its claim held. */
        var duringLoraReceiptOffer: suspend () -> Unit = {}

        /** Runs as a ✓✓ reaches MeshManager's hold, before the path that held it goes on. */
        var duringDeclinedHold: () -> Unit = {}

        /** `(authorId, ackId)` of every ✓✓ declined as an answer and handed to MeshManager's hold. */
        val heldTicks = mutableListOf<Pair<String, String>>()

        /** `(authorId, ackIds)` of every ✓✓ sealed and sent, for MeshManager to let go of a held copy. */
        val releasedTicks = mutableListOf<Pair<String, List<String>>>()

        /** Every author whose hold a claim's end asked MeshManager to flush. */
        val contestedFlushes = mutableListOf<String>()

        /**
         * The pipeline's clock. Fixed by default so every existing test behaves exactly as before; a test
         * that needs time to pass — the per-peer replacement floors are the only such case — advances it.
         */
        var nowMs = 42L

        // The seed-before-roster hold, on the rig clock so a test can age a parked seed past its TTL.
        val pendingGroupKeys = PendingGroupKeys(now = { nowMs }, metrics = metrics)
        val flushed = mutableListOf<String>()
        val resealed = mutableListOf<String>()
        val redistributed = mutableListOf<Pair<String, String>>()
        val groupKeysFlushed = mutableListOf<Pair<String, Boolean>>()
        val custodyReplays = mutableListOf<Pair<String?, String?>>()

        /** `(groupId, except)` for every first-sight seed-custody replay the pipeline asked for. */
        val seedCustodyReplays = mutableListOf<Pair<String, String?>>()
        var failClassify = false

        /** What every inbound classification answers: true flags the text. */
        var flagText = false

        /** When set, decides each classification from its text instead of [flagText]. */
        var flagWhen: ((String) -> Boolean)? = null

        /** When set, hears the `isRoom` scope each inbound classification ran under. */
        var onClassifyScope: ((isRoom: Boolean) -> Unit)? = null

        /** When set, hears each classified text first — and may suspend there, as the real moderator's inference does. */
        var onClassifyText: (suspend (String) -> Unit)? = null

        /** The ThumbHashes the pipeline kept (ADR 2026-11.sv25), keyed by sender and id. */
        val previewThumbs = PreviewThumbs()

        /** `(name, body)` for every post the pipeline handed to the foreign public channel. */
        val pipeline: InboundPipeline

        init {
            coEvery { peers.find(any()) } answers { peerMap[firstArg()] }
            coEvery { peers.upsert(any()) } answers { peerMap[firstArg<PeerEntity>().nodeId] = firstArg() }
            coEvery { peers.recordProfileFrame(any(), any(), any()) } answers {
                proofs[firstArg()] = secondArg<WireEnvelope>().signed to thirdArg<Long>()
                val held = heldProfiles[firstArg()]
                if (held == null || thirdArg<Long>() > held.second) heldProfiles[firstArg()] = secondArg<WireEnvelope>() to thirdArg()
            }
            coEvery { peers.profileFrame(any()) } answers { heldProfiles[firstArg()]?.first }
            // The rows that decided on a photo and do not show it yet (ADR 2026-11.4ckq), over the same fake map.
            coEvery { peers.awaitingAvatar(any()) } answers {
                peerMap.values.filter { peer -> peer.advertisedAvatar == firstArg<String>() && peer.avatarHash != peer.advertisedAvatar }
            }
            coEvery { peers.advertisedUnknown() } answers {
                peerMap.values.filter { peer -> !peer.advertisedKnown && heldProfiles.containsKey(peer.nodeId) }.map { peer -> peer.nodeId }
            }
            // The real query orders claimants by updatedAt DESC and takes the first; the fake does the same.
            coEvery { peers.findByLoraNode(any()) } answers {
                val node = firstArg<Long>()
                peerMap.values.filter { peer -> peer.loraNode == node }.maxByOrNull { peer -> peer.updatedAt }
            }
            // isAccepted now reads the batch "verified" signal; derive it from the same fake map the repo backs.
            coEvery { peers.verifiedNodeIds() } answers { peerMap.values.filter { peer -> peer.verified }.map { peer -> peer.nodeId } }
            coEvery { peers.labelIndex() } answers { PeerLabels.index(peerMap.values.map { peer -> peer.nodeId to peer.name }) }
            coEvery { messages.exists(any()) } answers { msgMap.containsKey(firstArg<String>()) }
            coEvery { messages.senderOf(any()) } answers { msgMap[firstArg<String>()]?.senderId }
            coEvery { messages.save(any()) } answers { msgMap[firstArg<MessageEntity>().id] = firstArg() }
            coEvery { messages.saveIfAbsent(any()) } answers {
                msgMap.putIfAbsent(firstArg<MessageEntity>().id, firstArg()) == null
            }
            coEvery { messages.recipientOf(any()) } answers { msgMap[firstArg<String>()]?.recipientId }
            coEvery { messages.sealedConfirmedOf(any()) } answers { msgMap[firstArg<String>()]?.sealedConfirmed }
            // The quote check's reads and its guarded write (ADR 2026-10.gpa3), over the same fake map.
            coEvery { messages.find(any()) } answers { msgMap[firstArg<String>()] }
            // What BluetoothFetchGate folds a want's verdict over (ADR 2026-10.js2p), over the same fake map.
            coEvery { messages.attachmentFetchRows(any(), any()) } answers {
                val me = secondArg<String>()
                msgMap.values
                    .filter { msg -> msg.attachmentHash == firstArg<String>() }
                    .sortedWith(compareBy({ msg -> msg.sentAt }, { msg -> msg.id }))
                    .map { msg ->
                        AttachmentFetchRow(
                            msg.attachmentHash!!,
                            msg.senderId,
                            msg.attachmentSize,
                            msg.attachmentFetchApproved,
                            msg.senderId == me,
                            sentAt = msg.sentAt,
                            dm = msg.recipientId != null,
                            conversationId = msg.conversationId,
                        )
                    }
            }
            coEvery { messages.repliesAwaiting(any(), any(), any()) } answers {
                msgMap.values
                    .filter { msg ->
                        msg.replyToId == firstArg<String>() &&
                            msg.replyCheck == MessageEntity.REPLY_UNCHECKED &&
                            msg.senderId != secondArg<String>()
                    }.take(thirdArg())
            }
            coEvery { messages.applyQuoteVerdict(any(), any()) } answers {
                val row = msgMap[firstArg<String>()]
                if (row == null || row.replyCheck != MessageEntity.REPLY_UNCHECKED) {
                    false
                } else {
                    msgMap[row.id] = row.settledWith(secondArg<QuoteSettlement>())
                    true
                }
            }
            coEvery { messages.conversationOf(any()) } answers { msgMap[firstArg<String>()]?.conversationId }
            coEvery { groups.leftAt(any(), any()) } answers { leftAtMap[firstArg<String>() to secondArg<String>()] ?: 0L }
            // The real repository writes the tick and the acker row in one transaction; the fake keeps that
            // pairing so the existing markReceived verifications still describe what the pipeline did.
            coEvery { receipts.record(any(), any(), any(), any(), any()) } coAnswers {
                val id = firstArg<String>()
                val acker = secondArg<String?>()
                val via = thirdArg<DeliveryPlane>()
                val at = arg<Long>(3)
                val read = arg<Boolean>(4)
                messages.markReceived(id, via)
                if (acker != null) {
                    receiptMap.putIfAbsent(id to acker, MessageReceiptEntity(id, acker, at, via.code, readAt = if (read) at else null))
                    // The real write's fill-null-only read stamp (ADR 2026-11.z6jw).
                    if (read) receiptMap.computeIfPresent(id to acker) { _, row -> if (row.readAt == null) row.copy(readAt = at) else row }
                }
            }
            coEvery { groups.find(any()) } answers { groupMap[firstArg()] }
            // The quiet test's group clause (ADR 2026-12.ajfq) reads the active groups, as `GroupRepository.active` does.
            coEvery { groups.active() } answers { groupMap.values.filter { row -> !row.left } }
            coEvery { groups.upsert(any()) } answers { groupMap[firstArg<GroupEntity>().groupId] = firstArg() }
            coEvery { groups.awaitingPhoto(any()) } answers {
                val hash = firstArg<String>()
                groupMap.values.filter { group -> !group.left && group.photoHash == hash && group.photoShownHash != hash }
            }
            // isAccepted's group branch reads the thread's senders; back it with the fake message map.
            // Status notices are excluded exactly as the real query is: a notice's senderId is the
            // event's subject, not an author, so it must not make anyone count as having spoken here.
            coEvery { messages.sendersIn(any()) } answers {
                msgMap.values
                    .filter { msg -> msg.conversationId == firstArg<String>() && !msg.isStatusNotice }
                    .map { msg -> msg.senderId }
                    .distinct()
            }
            // The gate on writing a peer status notice — an ordinary message must already exist in the
            // thread. Mirrors the real query, status rows included in what does NOT satisfy it.
            coEvery { messages.hasMessagesIn(any()) } answers {
                msgMap.values.any { msg -> msg.conversationId == firstArg<String>() && !msg.isStatusNotice }
            }
            // Realistic "nothing held" defaults: relaxed mockk otherwise returns "" for a String? and a bare
            // Object (not a byte[]) for a ByteArray?, which would crash the attachment-screen path in onObtained.
            coEvery { messages.attachmentKeyForHash(any()) } returns null
            coEvery { blobs.bytes(any()) } returns null
            // Held bytes: an insert holds them (a push's), and a test may hold them outright ([heldBlobs], what a landing
            // pull's ingest did before `onObtained`). A test's own `blobStore.has(x)` stub, declared later, wins over this.
            coEvery { blobs.insertArrived(any(), any(), any()) } answers { heldBlobs += firstArg<String>() }
            coEvery { blobStore.has(any()) } answers { firstArg<String>() in heldBlobs }
            pipeline =
                InboundPipeline(
                    transport = transport,
                    messages = messages,
                    receipts = receipts,
                    groups = groups,
                    reactions = reactions,
                    peers = peers,
                    blobs = blobs,
                    imageScreening = imageScreening,
                    blobStore = blobStore,
                    db = db,
                    identity = FakeIdentity(self),
                    settings = settings,
                    blockList = blockList,
                    messageCrypto = self.crypto,
                    notifier = notifier,
                    metrics = metrics,
                    forwardSync = forwardSync,
                    blobExchange = blobExchange,
                    keyExchange = keyExchange,
                    ackSync = ackSync,
                    pendingInbound = pendingInbound,
                    pendingGroupKeys = pendingGroupKeys,
                    typingTracker = typingTracker,
                    ratchet = ratchet,
                    groupRatchet = groupRatchet,
                    clock = { nowMs },
                    originate = { originated += it },
                    // Our own receipt is custodied before it floods, as MeshManager.originateSigned does, so the re-ack
                    // ledger's custody read (ADR 2026-10.8hn6) sees what production sees.
                    originateTick = { tick ->
                        originated += tick
                        val wire = self.sign(tick)
                        forwardStore.store(CarriedFrame(tick, wire.sig, wire.signed), ForwardStore.ORIGIN_SELF, nowMs)
                    },
                    dmAcks = dmAcks.takeIf { withDmAcks },
                    dmReAcks = dmReAcks,
                    holdsLive = forwardStore::holdsLiveReceipt,
                    offerLoraReceipt = { author, frameId, _, content ->
                        heldAtLoraOffer += heldTicks.size
                        duringLoraReceiptOffer()
                        loraReceipts += Triple(author, frameId, content)
                    },
                    holdDeclinedTick = { author, ackId ->
                        heldTicks += author to ackId
                        duringDeclinedHold()
                    },
                    releaseHeldTicks = { author, ackIds -> releasedTicks += author to ackIds },
                    flushContestedTicks = { contestedFlushes += it },
                    flushPending = { flushed += it },
                    classifyText = { text, _, isRoom ->
                        if (failClassify) error("moderation boom")
                        onClassifyText?.invoke(text)
                        onClassifyScope?.invoke(isRoom)
                        flagWhen?.invoke(text) ?: flagText
                    },
                    resealUnacked = { resealed += it },
                    redistributeGroupKey = { groupId, requester -> redistributed += groupId to requester },
                    flushGroupKeys = { member, force -> groupKeysFlushed += member to force },
                    replayGroupCustody = { groupId, senderId -> custodyReplays += groupId to senderId },
                    replaySeedCustody = { groupId, except -> seedCustodyReplays += groupId to except },
                    adoptGroupRoot = { sender, gk, _ ->
                        rootAdoptions += sender to gk
                        adoptRoot(gk)
                    },
                    onGroupRootCtl = { sender, gk, adopted -> rootCtls += Triple(sender, gk, adopted) },
                    onTransferCtl = { sender, xf, at ->
                        transferSignals += Triple(sender, xf, at)
                        transferNotice(xf)
                    },
                    onCallCtl = { sender, cl, at -> callSignals += Triple(sender, cl, at) },
                    onCallTalk = { sender, _, _, _, hop, kind -> talkHops += Triple(sender, hop, kind) },
                    groupWalkieWired = groupWalkie,
                    onGroupBeacon = { sender, groupId, beacon, stamp, cast ->
                        groupBeacons += listOf(sender, groupId, beacon.sid, beacon.phase, beacon.kid)
                        beaconCasts += cast
                        talkKeyStamps += stamp
                        val k = beacon.k
                        if (beacon.phase == GroupBeacon.HERE && k != null) {
                            groupTalkKeyCalls += listOf(sender, groupId, beacon.sid, beacon.kid)
                            takesTalkKey(sender, groupId, beacon.sid).also {
                                if (it) heldTalkKeys[sender to beacon.kid] = SessionKey(beacon.sid, k.copyOf())
                            }
                        } else {
                            false
                        }
                    },
                    onGroupRejoin = { groupId, member, floored -> groupRejoins += Triple(groupId, member, floored) },
                    groupTalkKey = { sender, kid -> heldTalkKeys[sender to kid]?.let { SessionKey(it.sid, it.k.copyOf()) } },
                    groupLaneKey = { sender, kid ->
                        when (val found = laneKeyOf(sender, kid)) {
                            is LaneKeyLookup.Newest -> {
                                LaneKeyLookup.Newest(found.groupId, found.sid, found.k.copyOf()).also {
                                    handedLaneKeys +=
                                        it
                                }
                            }

                            else -> {
                                found
                            }
                        }
                    },
                    onGroupLaneInvite = { sender, groupId, sid, kid, invite ->
                        laneInvites += listOf(sender, groupId, sid, kid, invite.s)
                        laneInviteObjects += invite
                        check(invite.k.any { it != 0.toByte() }) { "the secret must reach the hook whole" }
                    },
                    onGroupCallTalk = { sender, _, chunk, _, _, _, _ -> groupChunks += sender to chunk },
                    linksWired = linksWired,
                    onLinkSignal = { sender, signal, at, viaRadio ->
                        linkSignals += Triple(sender, signal, at)
                        linkViaRadio += viaRadio
                    },
                    onSelfProfile = { selfProfileStamps += it },
                    linkClaims = linkClaims,
                    contactRequests = contactRequests,
                    previewThumbs = previewThumbs,
                    pqKeys = pqKeys,
                    pqOn = { pqOn },
                    pqKeepSet = { PqKeepSet { it in pqKept } },
                    onPqKeysPinned = { nodeId, version, first -> pqPinned += Triple(nodeId, version, first) },
                    reopenFrame = { id, sender -> reopened += id to sender },
                    onDowngradeWant = { downgradeWants += it },
                    resealSince = { peer, since -> resealedSince += peer to since },
                )
        }

        /** Pins [p]'s real key under its nodeId, as [handleProfile] would after receiving its profile. */
        fun pin(p: Party) {
            peerMap[p.nodeId] = PeerEntity(nodeId = p.nodeId, pubKey = p.bundle.encoded, updatedAt = 1L)
        }

        /** Pins [p] as ratchet-capable (CAP_RATCHET + a prekey), as [handleProfile] stores a v2 profile. */
        fun pinRatchetCapable(
            p: Party,
            prekeyPub: ByteArray,
        ) {
            peerMap[p.nodeId] =
                PeerEntity(
                    nodeId = p.nodeId,
                    pubKey = p.bundle.encoded,
                    capabilities = Protocol.LOCAL_CAPABILITIES,
                    prekeyId = 2,
                    prekeyPub = b64(prekeyPub),
                    prekeyProfileAt = 1L,
                    updatedAt = 1L,
                )
        }

        /**
         * Signs [env] with [author]'s key and drives it through the pipeline (the common onDeliver call).
         * [from] names the source it arrived from — a neighbouring node by default, or a spool-tagged
         * source (`ScopeSync.SPOOL_SOURCE_PREFIX`) to stand in for a pull off the Internet plane; [kind]
         * the radio it came over (the composite's stamp), LoRa standing in for a frame off the board.
         */
        suspend fun deliver(
            author: Party,
            env: RelayEnvelope,
            from: String = author.nodeId,
            kind: TransportKind = TransportKind.Other,
        ) = pipeline.onDeliver(author.sign(env), env, from, kind)

        /** [env] signed by [author] and handed in point to point (`ttl = 0`, unflooded), as a radio link delivers it. */
        @Suppress("LongParameterList") // each fact about how the copy arrived
        suspend fun deliverOnLink(
            author: Party,
            env: RelayEnvelope,
            kind: TransportKind,
            from: String = author.nodeId,
            onLink: Boolean = true,
            proven: Boolean = true,
            ttl: Int = 0,
            relay: Boolean = false,
        ) {
            val signed = author.sign(env, relay = relay)
            val wire = WireEnvelope(ttl = ttl, relay = relay, sig = signed.sig, signed = signed.signed)
            pipeline.onDeliver(wire, env, from, kind, onLink, proven)
        }

        fun drops(reason: DropReason): Long = metrics.frames().dropsByReason[reason] ?: 0L

        /** A plaintext broadcast-room chat frame, quoting [replyTo] when given. */
        fun broadcastChat(
            author: Party,
            id: String,
            body: String,
            replyTo: ReplyRef? = null,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = author.nodeId,
                sentAt = 5L,
                payload = WireCodec.encodePayload(ChatContent(body = body, replyTo = replyTo)),
            )

        /** An E2E DM chat frame from [author] addressed to [to], sealed to [to]'s bundle. */
        fun dmChat(
            author: Party,
            to: Party,
            id: String,
            body: String,
            replyTo: ReplyRef? = null,
            mentions: List<Mention> = emptyList(),
        ): RelayEnvelope {
            val header = MessageCrypto.header(id, author.nodeId, 5L, to.nodeId)
            val content = MessageContent(body = body, replyTo = replyTo, mentions = mentions)
            val enc = author.crypto.seal(content.encode(), header, mapOf(to.nodeId to to.bundle))!!
            return RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = author.nodeId,
                sentAt = 5L,
                recipientId = to.nodeId,
                payload = WireCodec.encodePayload(ChatContent(enc = enc)),
            )
        }

        fun profile(
            author: Party,
            avatarHash: String? = null,
            sentAt: Long = 6L,
            name: String = "Peer",
            status: String = "",
            openToChat: Boolean = false,
            loraNode: Long? = null,
            loraKey: String? = null,
            deviceTag: String? = null,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.PROFILE,
                id = "profile-${author.nodeId}-$sentAt",
                senderId = author.nodeId,
                sentAt = sentAt,
                payload =
                    WireCodec.encodePayload(
                        ProfileContent(
                            name = name,
                            status = status,
                            pubKey = author.bundle.encoded,
                            avatarHash = avatarHash,
                            openToChat = openToChat,
                            loraNode = loraNode,
                            loraKey = loraKey,
                            deviceTag = deviceTag,
                        ),
                    ),
            )

        /** A plaintext broadcast chat that @-mentions [mentionOf]. */
        fun mentionChat(
            author: Party,
            id: String,
            body: String,
            mentionOf: Party,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = author.nodeId,
                sentAt = 5L,
                payload =
                    WireCodec.encodePayload(
                        ChatContent(body = body, mentions = listOf(Mention(nodeId = mentionOf.nodeId, name = "Me"))),
                    ),
            )

        /** A plaintext group chat carrying [group]'s roster (delivered when we're a member). */
        fun groupChat(
            author: Party,
            group: GroupInfo,
            id: String,
            body: String,
            mentions: List<Mention> = emptyList(),
            sentAt: Long = 5L,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = author.nodeId,
                sentAt = sentAt,
                group = group,
                payload = WireCodec.encodePayload(ChatContent(body = body, mentions = mentions)),
            )

        /** A plaintext broadcast chat that references an out-of-band attachment blob [attachmentHash]. */
        fun attachmentChat(
            author: Party,
            id: String,
            attachmentHash: String,
            mime: String? = null,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = author.nodeId,
                sentAt = 5L,
                payload = WireCodec.encodePayload(ChatContent(body = "", attachmentHash = attachmentHash, attachmentMime = mime)),
            )

        /** A sealed DM carrying a file: the name rides inside the seal only, the hash is the cleartext hint. */
        fun sealedFileDm(
            author: Party,
            id: String,
            attachmentHash: String,
            fileName: String,
            body: String = "",
            attachmentSize: Long? = null,
        ): RelayEnvelope {
            val header = MessageCrypto.header(id, author.nodeId, 5L, self.nodeId)
            val sealed =
                MessageContent(
                    body = body,
                    attachmentHash = attachmentHash,
                    attachmentMime = "application/octet-stream",
                    attachmentKey = "a2V5",
                    attachmentName = fileName,
                    attachmentSize = attachmentSize,
                )
            val enc = author.crypto.seal(sealed.encode(), header, mapOf(self.nodeId to self.bundle))!!
            return RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = author.nodeId,
                sentAt = 5L,
                recipientId = self.nodeId,
                payload = WireCodec.encodePayload(ChatContent(enc = enc, attachmentHash = attachmentHash)),
            )
        }

        /**
         * A sealed DM carrying a voice note whose stored bytes are [blob] sealed with [key]: the key rides inside the
         * seal only. The Nearby room takes no voice notes (RoomAttachments), so a note is always one of these.
         */
        fun sealedVoiceDm(
            author: Party,
            id: String,
            attachmentHash: String,
            key: ByteArray = ByteArray(32),
        ): RelayEnvelope {
            val header = MessageCrypto.header(id, author.nodeId, 5L, self.nodeId)
            val sealed =
                MessageContent(body = "", attachmentHash = attachmentHash, attachmentMime = VoiceAudio.MIME, attachmentKey = b64(key))
            val enc = author.crypto.seal(sealed.encode(), header, mapOf(self.nodeId to self.bundle))!!
            return RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = author.nodeId,
                sentAt = 5L,
                recipientId = self.nodeId,
                payload = WireCodec.encodePayload(ChatContent(enc = enc, attachmentHash = attachmentHash)),
            )
        }

        /** A DM whose encrypted envelope claims crypto-scheme version [v] (for the decrypt version gate). */
        fun dmWithEnvVersion(
            author: Party,
            to: Party,
            id: String,
            v: Int,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = author.nodeId,
                sentAt = 5L,
                recipientId = to.nodeId,
                payload =
                    WireCodec.encodePayload(
                        ChatContent(enc = EncEnvelope(v = v, nonce = ByteArray(12), ct = ByteArray(0), keys = emptyList())),
                    ),
            )

        fun reaction(
            author: Party,
            messageId: String,
            emoji: String?,
            sentAt: Long = 7L,
            id: String = "react-$messageId-${author.nodeId}",
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.REACTION,
                id = id,
                senderId = author.nodeId,
                sentAt = sentAt,
                payload = WireCodec.encodePayload(ReactionContent(messageId = messageId, emoji = emoji)),
            )

        fun receipt(
            author: Party,
            ackId: String,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.RECEIPT,
                id = "receipt-$ackId-${author.nodeId}",
                senderId = author.nodeId,
                sentAt = 7L,
                payload = WireCodec.encodePayload(ReceiptContent(ackId = ackId)),
            )

        fun groupLeave(
            author: Party,
            groupId: String,
            sentAt: Long = 7L,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.GROUP_LEAVE,
                id = "leave-$groupId-${author.nodeId}",
                senderId = author.nodeId,
                sentAt = sentAt,
                payload = WireCodec.encodePayload(GroupLeaveContent(groupId = groupId)),
            )

        fun groupUpdate(
            author: Party,
            group: GroupInfo,
            sentAt: Long = 7L,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.GROUP_UPDATE,
                id = "gupd-${group.id}-$sentAt",
                senderId = author.nodeId,
                sentAt = sentAt,
                group = group,
                payload = ByteArray(0),
            )

        fun typing(
            author: Party,
            groupId: String? = null,
            recipientId: String? = null,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.TYPING,
                id = "typing-${author.nodeId}",
                senderId = author.nodeId,
                sentAt = 7L,
                recipientId = recipientId,
                payload = WireCodec.encodePayload(TypingContent(groupId = groupId)),
            )

        fun keyReq(
            author: Party,
            wanted: List<String>,
        ): RelayEnvelope =
            RelayEnvelope(
                type = FrameType.KEY_REQ,
                id = "keyreq-${author.nodeId}",
                senderId = author.nodeId,
                sentAt = 7L,
                payload = WireCodec.encodePayload(KeyReqContent(nodeIds = wanted)),
            )

        /** A blob request is unsigned by design; build the wire directly with an empty signature. */
        fun blobReqWire(
            fromNodeId: String,
            hash: String,
            relay: Boolean = false,
        ): Pair<WireEnvelope, RelayEnvelope> {
            val env =
                RelayEnvelope(
                    type = FrameType.BLOB_REQ,
                    id = "blobreq-$hash",
                    senderId = fromNodeId,
                    sentAt = 7L,
                    payload = WireCodec.encodePayload(BlobReqContent(hash = hash)),
                )
            return WireEnvelope(relay = relay, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env)) to env
        }

        /** The blob holder query and its answer (ADR 2026-10.6e5t): unsigned and point-to-point, like a blob request. */
        fun blobHolderWire(
            fromNodeId: String,
            type: String,
            payload: ByteArray,
            relay: Boolean = false,
        ): Pair<WireEnvelope, RelayEnvelope> {
            val env = RelayEnvelope(type = type, id = "$type-$fromNodeId", senderId = fromNodeId, payload = payload)
            return WireEnvelope(relay = relay, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env)) to env
        }

        /** Builds a self-describing roster; [id] defaults to the real derivation over the founding set
         *  (members ∪ departed), which `vetRoster` verifies on first sight. Pass an explicit id only to
         *  model a forged or legacy-truncated frame. */
        fun group(
            members: List<String>,
            createdBy: String,
            id: String? = null,
            name: String? = null,
            photoHash: String? = null,
            photoUpdatedAt: Long? = null,
            departed: List<String>? = null,
        ) = GroupInfo(
            id = id ?: Conversations.groupIdFor(members + departed.orEmpty()),
            name = name,
            members = members,
            createdBy = createdBy,
            photoHash = photoHash,
            photoUpdatedAt = photoUpdatedAt,
            departed = departed,
        )
    }

    @Test
    fun validDmToSelfIsDecryptedDeliveredAndAcked() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.dmChat(alice, rig.self, id = "dm1", body = "hi dm")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            // Decrypted + delivered.
            assertEquals("hi dm", rig.msgMap["dm1"]?.body)
            // A DM addressed to us floods a RECEIPT back via the origination choke.
            val ack = rig.originated.filter { it.type == FrameType.RECEIPT }
            assertTrue("a receipt should be originated", ack.isNotEmpty())
            // Custody derives the frame-global expiry from sentAt, so an unset 0 is refused dead-on-arrival
            // at every store and the receipt is never carried (work item #16).
            assertEquals("the receipt must be stamped with the wall clock", 42L, ack.single().sentAt)
            // A DM for us is delivered, not custodied.
            assertFalse(rig.forwardStore.has("dm1"))
        }

    @Test
    fun aSealedAttachmentsTypeIsReadFromInsideTheSealNotTheCleartextFrame() =
        runTest {
            // The receiving half of ADR 035. The frame names the ciphertext hash and NOTHING else about the
            // attachment; the type lives in the sealed MessageContent, and plaintextContent is what carries
            // it out to the row. Get this wrong and every inbound voice note renders as a broken photo —
            // the bubble forks on the row's mime (VoiceAudio.isVoice), not on the bytes.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val id = "dm-voice"
            val header = MessageCrypto.header(id, alice.nodeId, 5L, rig.self.nodeId)
            val sealed =
                MessageContent(
                    body = "",
                    attachmentHash = "ct-hash",
                    attachmentMime = VoiceAudio.MIME,
                    attachmentKey = "a2V5",
                )
            val enc = alice.crypto.seal(sealed.encode(), header, mapOf(rig.self.nodeId to rig.self.bundle))!!
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = id,
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = rig.self.nodeId,
                    // The cleartext hint a carrier sees: the hash alone, no mime.
                    payload = WireCodec.encodePayload(ChatContent(enc = enc, attachmentHash = "ct-hash")),
                )

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            val row = rig.msgMap.getValue(id)
            assertEquals("the row is addressed by the cleartext hash", "ct-hash", row.attachmentHash)
            assertEquals("and typed from inside the seal, the only place the mime rides", VoiceAudio.MIME, row.attachmentMime)
            assertNull(
                "nothing on the frame said so — a carrier relaying this never learned it was audio",
                WireCodec.decodePayload<ChatContent>(env.payload)!!.attachmentMime,
            )
        }

    @Test
    fun relayedDmForSomeoneElseIsCustodiedNotDelivered() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val other = party()
            rig.pin(alice)
            val env = rig.dmChat(alice, other, id = "dm2", body = "secret")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            // custody-before-relay: we carry a DM we're only relaying toward someone else...
            assertTrue("relayed DM should be custodied", rig.forwardStore.has("dm2"))
            // ...but never deliver it locally (it isn't ours to read).
            assertFalse(rig.msgMap.containsKey("dm2"))
        }

    /**
     * Custody names the neighbour a relayed frame came from as its source only when the frame came in on a link that
     * proved that neighbour (custody-carry-policy §3): a proof stamped on a frame off no link names nobody.
     */
    @Test
    fun aRelayedFrameNamesItsSourceOnlyWhenItsLinkProvedIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val other = party()
            rig.pin(alice)
            val offLink = rig.dmChat(alice, other, id = "d1", body = "one")
            val onLink = rig.dmChat(alice, other, id = "d2", body = "two")
            val unproven = rig.dmChat(alice, other, id = "d3", body = "three")

            rig.pipeline.onDeliver(alice.sign(offLink), offLink, alice.nodeId, onLink = false, proven = true)
            rig.pipeline.onDeliver(alice.sign(onLink), onLink, alice.nodeId, onLink = true, proven = true)
            rig.pipeline.onDeliver(alice.sign(unproven), unproven, alice.nodeId, onLink = true, proven = false)

            assertEquals(
                mapOf("d1" to null, "d2" to alice.nodeId, "d3" to null),
                rig.forwardStore.sources.filterKeys { it in setOf("d1", "d2", "d3") },
            )
        }

    /**
     * The one custodial type that is custodied out of a point-to-point wrapper (ADR 2026-09.7bu7): a
     * `keyreq` answer is a `relay = false` profile, and it is not addressed to anyone — so it is carried
     * exactly as a flooded copy would be. Without this the requester pinned the key and stored nothing,
     * and its router's seen mark deduped the holder's custody re-serve for the rest of the window.
     */
    @Test
    fun servedProfileIsCustodiedThoughItArrivedPointToPoint() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val env = rig.profile(alice, name = "Alice")

            // No pin first: a served profile authenticates on the key in its own payload, like a flooded one.
            rig.pipeline.onDeliver(alice.sign(env, relay = false), env, party().nodeId)

            assertTrue("the served profile should be custodied", rig.forwardStore.has(env.id))
            assertEquals("Alice", rig.peerMap[alice.nodeId]?.name)
        }

    @Test
    fun badSignatureIsDroppedWithoutThrowingAndNotDelivered() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.broadcastChat(alice, id = "c3", body = "hi")
            val signed = WireCodec.encodeEnvelope(env)
            // Signed by a different key than the one alice's pinned bundle holds.
            val forgedSig = party().crypto.signRaw(signed)
            val wire = WireEnvelope(relay = true, sig = forgedSig, signed = signed)

            rig.pipeline.onDeliver(wire, env, alice.nodeId) // must not throw

            assertEquals(1L, rig.drops(DropReason.SIG_INVALID))
            assertFalse(rig.msgMap.containsKey("c3"))
        }

    @Test
    fun frameFromUnpinnedSenderIsDroppedParkedAndKeyRequested() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party() // deliberately NOT pinned
            val env = rig.broadcastChat(alice, id = "c4", body = "early")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            assertEquals(1L, rig.drops(DropReason.NO_SENDER_KEY))
            assertFalse(rig.msgMap.containsKey("c4"))
            // The frame is parked for replay-on-key-arrival.
            val parked = rig.pendingInbound.release(alice.nodeId)
            assertEquals(1, parked.size)
            assertEquals("c4", parked.single().env.id)
        }

    @Test
    fun profileArrivalPinsKeyAndReplaysParkedFrameLast() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party() // unpinned

            // 1) A chat races ahead of alice's profile → dropped + parked, not delivered.
            val chat = rig.broadcastChat(alice, id = "c5", body = "replayed hi")
            rig.pipeline.onDeliver(alice.sign(chat), chat, alice.nodeId)
            assertFalse(rig.msgMap.containsKey("c5"))
            assertEquals(1L, rig.drops(DropReason.NO_SENDER_KEY))

            // 2) alice's profile arrives → pins her key, then (last) replays the parked chat.
            val profile = rig.profile(alice)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            assertNotNull("alice's key should be pinned", rig.peerMap[alice.nodeId]?.pubKey)
            assertEquals("the parked chat should now deliver", "replayed hi", rig.msgMap["c5"]?.body)
            assertTrue(rig.metrics.keys().framesReplayed >= 1)
        }

    @Test
    fun frameWhoseKeyDoesNotDeriveToSenderIdIsDropped() =
        runTest {
            val rig = Rig(backgroundScope)
            val victim = party()
            val attacker = party()
            // A corrupted/stale pin: attacker's key stored under the victim's nodeId.
            rig.peerMap[victim.nodeId] = PeerEntity(nodeId = victim.nodeId, pubKey = attacker.bundle.encoded, updatedAt = 1L)
            val env = rig.broadcastChat(victim, id = "c6", body = "hi")

            // Signed by the attacker (matches the bad pin), but the pinned key doesn't derive to the senderId.
            rig.pipeline.onDeliver(attacker.sign(env), env, victim.nodeId)

            assertEquals(1L, rig.drops(DropReason.KEY_NODEID_MISMATCH))
            assertFalse(rig.msgMap.containsKey("c6"))
            assertNull(rig.msgMap["c6"])
        }

    @Test
    fun aThrowingHandlerIsContainedAndDoesNotEscapeOnDeliver() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.failClassify = true // deliverChat's on-device moderation classify() throws
            val env = rig.broadcastChat(alice, id = "c7", body = "hi")

            // Must NOT throw even though a handler does — the router relays only after onDeliver returns.
            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            // Delivery was aborted by the throw, but custody-before-relay already captured it, so it re-serves later.
            assertFalse(rig.msgMap.containsKey("c7"))
            assertTrue(rig.forwardStore.has("c7"))
        }

    @Test
    fun profileWithADifferentKeyForAPinnedSenderIsRefusedAndKeepsVerified() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val other = party() // stands in for the (infeasible-to-generate) colliding key

            // alice is already pinned AND user-verified. A real key-for-nodeId collision can't be
            // generated in a test (128-bit), so we plant a pin whose key differs from the incoming
            // self-certifying profile — reaching the exact "pinned key changed" branch in handleProfile.
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = other.bundle.encoded, verified = true, updatedAt = 1L)

            // alice's genuine, self-certifying profile arrives (its key derives to her nodeId, newer sentAt).
            val profile = rig.profile(alice)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            // Refused: the first-pinned key and its verified badge are untouched, and the drop is counted.
            assertEquals("pin must not change", other.bundle.encoded, rig.peerMap[alice.nodeId]?.pubKey)
            assertTrue("verified badge must survive", rig.peerMap[alice.nodeId]?.verified == true)
            assertEquals(1L, rig.drops(DropReason.PIN_CHANGE_REFUSED))
        }

    /**
     * The profile a key was pinned from is kept beside the pin, verbatim, so this phone can prove the key to a
     * newcomer after a restart and after custody lost the frame (ADR 2026-09.g64k). Its stamp is the peer's, so
     * it is bounded to the skew window before it orders anything.
     */
    @Test
    fun aPinnedProfileIsKeptAsItsSendersProofOfKeyUnderABoundedStamp() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val profile = rig.profile(alice)
            val wire = alice.sign(profile)

            rig.pipeline.onDeliver(wire, profile, alice.nodeId)
            rig.deliver(bob, rig.profile(bob, sentAt = Long.MAX_VALUE))

            assertArrayEquals("the signed bytes, verbatim", wire.signed, rig.proofs[alice.nodeId]?.first)
            assertEquals(profile.sentAt, rig.proofs[alice.nodeId]?.second)
            assertEquals(rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS, rig.proofs[bob.nodeId]?.second)
        }

    /**
     * A received name and status are stored cleaned — no line break, control or bidi override reaches a header — while
     * the signed frame kept as proof of key stays byte-exact (ADR 2026-10.2kfr).
     */
    @Test
    fun aReceivedProfileIsStoredCleanedAndItsProofStaysVerbatim() =
        runTest {
            val rig = Rig(backgroundScope)
            val bob = party()
            val profile = rig.profile(bob, name = "Bob\nevil", status = "Away\u202E\u0007 now\n")
            val wire = bob.sign(profile)

            rig.pipeline.onDeliver(wire, profile, bob.nodeId)

            assertEquals("Bob evil", rig.peerMap[bob.nodeId]?.name)
            assertEquals("Away now", rig.peerMap[bob.nodeId]?.status)
            assertArrayEquals("the signed bytes, verbatim", wire.signed, rig.proofs[bob.nodeId]?.first)
            val kept = WireCodec.decodeEnvelope(rig.proofs.getValue(bob.nodeId).first)
            assertEquals("Bob\nevil", kept?.let { WireCodec.decodePayload<ProfileContent>(it.payload) }?.name)
        }

    /** A row stored raw before names were cleaned is not "renamed" by the same name arriving cleaned. */
    @Test
    fun aRawRowFromBeforeTheUpgradeIsNotRenamedByItsOwnNameCleaned() =
        runTest {
            val rig = Rig(backgroundScope)
            val bob = party()
            rig.peerMap[bob.nodeId] = PeerEntity(nodeId = bob.nodeId, name = "Bob\nevil", pubKey = bob.bundle.encoded, updatedAt = 1L)
            // The DM thread holds a real message, so the notice gate is open: only the comparison decides.
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = bob.nodeId, conversationId = bob.nodeId, body = "hi", sentAt = 1L)

            rig.deliver(bob, rig.profile(bob, name = "Bob\nevil", sentAt = 7L))

            assertEquals("Bob evil", rig.peerMap[bob.nodeId]?.name)
            assertTrue(rig.msgMap.values.none { it.kind == MessageEntity.KIND_PEER_RENAMED })
            // The gate is open: a real rename from the same raw row posts its line.
            rig.deliver(bob, rig.profile(bob, name = "Robert", sentAt = 8L))
            val notice = rig.msgMap.values.single { it.kind == MessageEntity.KIND_PEER_RENAMED }
            assertEquals(PeerRename(from = "Bob evil", to = "Robert"), PeerRename.decode(notice.body))
        }

    /** The sealed `CTL_PROFILE` writer cleans what it stores the same way (ADR 2026-10.2kfr). */
    @Test
    fun aSealedProfileIsStoredCleaned() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            rig.deliver(
                alice,
                V2Author(alice, rig).dm(
                    "ctl-clean",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann\nevil", status = "Away\u202E\u0007 now\n", version = 20L),
                ),
            )
            assertEquals("Ann evil", rig.peerMap[alice.nodeId]?.name)
            assertEquals("Away now", rig.peerMap[alice.nodeId]?.status)
        }

    /** Only a profile that pins keeps a proof: never our own, never one refusing a pinned key, never one stale on both clocks. */
    @Test
    fun aProfileThatPinsNothingKeepsNoProofOfKey() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            val other = party()
            rig.peerMap[alice.nodeId] = PeerEntity(nodeId = alice.nodeId, pubKey = other.bundle.encoded, updatedAt = 1L)
            rig.peerMap[carol.nodeId] =
                PeerEntity(nodeId = carol.nodeId, pubKey = carol.bundle.encoded, updatedAt = 100L, prekeyProfileAt = 100L)

            rig.deliver(rig.self, rig.profile(rig.self, name = "Me"))
            rig.deliver(alice, rig.profile(alice))
            rig.deliver(carol, rig.profile(carol, sentAt = 6L))

            assertTrue(rig.proofs.isEmpty())
        }

    // --- Status notices (MessageEntity.kind) -------------------------------------------------------
    // Every one of these is derived on-device from a change both ends can already see, so none of them
    // costs a wire field. What the tests pin is the two things that makes fragile: that a notice fires on
    // a real CHANGE rather than on every re-assertion of the same value, and that it stays out of threads
    // it has no business creating.

    @Test
    fun aRenamedContactGetsOneNoticeCarryingBothNames() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Old", updatedAt = 1L)
            // The DM thread must already hold a real message, or the notice is suppressed (see below).
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            val profile = rig.profile(alice, name = "New", sentAt = 7L)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            val notice = rig.msgMap.values.single { it.kind == MessageEntity.KIND_PEER_RENAMED }
            assertEquals("the notice belongs in the DM thread with them", alice.nodeId, notice.conversationId)
            assertEquals("its subject is the peer, not an author", alice.nodeId, notice.senderId)
            // Both names are stored, so the line stays a record of this one step after a later rename.
            assertEquals(PeerRename(from = "Old", to = "New"), PeerRename.decode(notice.body))
            assertEquals("New", rig.peerMap[alice.nodeId]?.name)
        }

    @Test
    fun aSecondRenameReadsAsAProgressionRatherThanTwoLinesEndingInTheNewestName() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "I am a songwriter", updatedAt = 1L)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            // The bug this pins: with only the old name stored, each line's second half was the live label,
            // so once "Kai" arrived both lines read "… is now Kai" and the first looked like a duplicate.
            val first = rig.profile(alice, name = "Bushybramblepatch", sentAt = 7L)
            rig.pipeline.onDeliver(alice.sign(first), first, alice.nodeId)
            val second = rig.profile(alice, name = "Kai", sentAt = 9L)
            rig.pipeline.onDeliver(alice.sign(second), second, alice.nodeId)

            val renames =
                rig.msgMap.values
                    .filter { it.kind == MessageEntity.KIND_PEER_RENAMED }
                    .sortedBy { it.sentAt }
                    .map { PeerRename.decode(it.body) }
            assertEquals(
                listOf(
                    PeerRename(from = "I am a songwriter", to = "Bushybramblepatch"),
                    PeerRename(from = "Bushybramblepatch", to = "Kai"),
                ),
                renames,
            )
        }

    @Test
    fun aRepublishedProfileAtTheSameVersionDoesNotStackASecondNotice() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Old", updatedAt = 1L)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            // The same publish arriving twice — the ordinary case, since a profile is re-flooded on every
            // peer-epoch and re-served from custody. The deterministic row id is what collapses them.
            val profile = rig.profile(alice, name = "New", sentAt = 7L)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            assertEquals(1, rig.msgMap.values.count { it.kind == MessageEntity.KIND_PEER_RENAMED })
        }

    @Test
    fun anUnchangedProfileProducesNoNotice() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Peer", updatedAt = 1L)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            // A profile republishes every 12h whether or not anything changed. Winning the last-writer-wins
            // race is not the same question as being different, and only the second earns a line.
            val profile = rig.profile(alice, name = "Peer", sentAt = 99L)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            assertTrue(rig.msgMap.values.none { it.isStatusNotice })
        }

    @Test
    fun aFirstProfileIsNotARenameAndProducesNoNotice() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            // No stored row at all: this is first contact. There is no old name to have changed from, and
            // pinning a stranger's key must not conjure a thread out of nothing.
            val profile = rig.profile(alice, name = "Peer")
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            assertTrue(rig.msgMap.values.none { it.isStatusNotice })
        }

    @Test
    fun aReceivedNameIsCutAtACodePointBoundary() =
        runTest {
            // IOS-8, receive side: a 33-unit name whose 32nd unit opens 👋 is stored as its first 31.
            val rig = Rig(backgroundScope)
            val alice = party()
            val profile = rig.profile(alice, name = "x".repeat(31) + "\uD83D\uDC4B")
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            assertEquals("x".repeat(31), rig.peerMap[alice.nodeId]?.name)
        }

    @Test
    fun aStrangersRenameNeverConjuresAThread() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            // Known and renamed, but we have never exchanged a message. A `profile` frame floods the whole
            // mesh, so without this gate the chat list would slowly fill with people we have never spoken to.
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Old", updatedAt = 1L)

            val profile = rig.profile(alice, name = "New", sentAt = 7L)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            assertEquals("New", rig.peerMap[alice.nodeId]?.name)
            assertTrue("the rename applied, but silently", rig.msgMap.isEmpty())
        }

    @Test
    fun aNewAvatarIsAnnouncedOnceEvenBeforeItsBytesLand() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Peer", updatedAt = 1L)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            // The hash isn't adopted until its blob arrives, so "stored != advertised" stays true on every
            // re-serve. Keying the notice on the hash rather than the profile version is what bounds it to one.
            val profile = rig.profile(alice, avatarHash = "avatar-hash", sentAt = 7L)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            val notice = rig.msgMap.values.single { it.kind == MessageEntity.KIND_PEER_AVATAR }
            assertEquals(alice.nodeId, notice.conversationId)
            // The name the profile carried, so a later rename cannot rewrite who this line says changed it.
            assertEquals("Peer", notice.body)
        }

    @Test
    fun aLaterProfileVersionDoesNotReAnnounceAnAvatarStillInFlight() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Peer", updatedAt = 1L)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            // One photo change, then a later profile version carrying the same (still un-adopted) hash —
            // a status edit, a prekey rotation, a board re-bind. A device trial found two lines 58 minutes
            // apart for one change, because the version-keyed row id could not see they were the same photo.
            val change = rig.profile(alice, avatarHash = "avatar-hash", sentAt = 7L)
            rig.pipeline.onDeliver(alice.sign(change), change, alice.nodeId)
            val later = rig.profile(alice, avatarHash = "avatar-hash", sentAt = 9L)
            rig.pipeline.onDeliver(alice.sign(later), later, alice.nodeId)

            val notice = rig.msgMap.values.single { it.kind == MessageEntity.KIND_PEER_AVATAR }
            // …and the one line keeps the time of the change, not of whatever re-asserted it.
            assertEquals(7L, notice.sentAt)
        }

    @Test
    fun aSecondAvatarIsAnnouncedOnItsOwnLine() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Peer", updatedAt = 1L)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            // Keying on the hash must still tell two different photos apart, blob or no blob.
            val first = rig.profile(alice, avatarHash = "avatar-one", sentAt = 7L)
            rig.pipeline.onDeliver(alice.sign(first), first, alice.nodeId)
            val second = rig.profile(alice, avatarHash = "avatar-two", sentAt = 9L)
            rig.pipeline.onDeliver(alice.sign(second), second, alice.nodeId)

            val notices = rig.msgMap.values.filter { it.kind == MessageEntity.KIND_PEER_AVATAR }
            assertEquals(listOf(7L, 9L), notices.map { it.sentAt }.sorted())
        }

    @Test
    fun aRefusedPinChangeIsSurfacedInTheThread() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val other = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = other.bundle.encoded, verified = true, updatedAt = 1L)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            val profile = rig.profile(alice)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            // Counted AND visible: this is the one profile event a user could act on, so a metric only a
            // maintainer reads is the wrong place to leave it.
            assertEquals(1L, rig.drops(DropReason.PIN_CHANGE_REFUSED))
            assertEquals(1, rig.msgMap.values.count { it.kind == MessageEntity.KIND_KEY_PIN_REFUSED })
        }

    @Test
    fun firstSightOfAGroupIsCreatedNotRenamed() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val g = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, name = "Book Club")

            rig.deliver(alice, rig.groupUpdate(alice, g, sentAt = 7L))

            // A group arriving with a name and a photo has not been renamed or re-photographed — it has
            // been created, and it gets exactly one line saying so. (It is also the only join-shaped
            // notice there is: a group's id is the hash of its founding roster, so nobody ever joins one.)
            val notice = rig.msgMap.values.single { it.isStatusNotice }
            assertEquals(MessageEntity.KIND_GROUP_CREATED, notice.kind)
            assertEquals(g.id, notice.conversationId)
            assertEquals("its subject is the creator", alice.nodeId, notice.senderId)
        }

    @Test
    fun aGroupRenameIsAnnouncedOnceAndItsReAssertionIsNot() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            rig.seedGroup("g-r", members = members, createdBy = alice.nodeId, name = "Book Club", nameUpdatedAt = 5L)

            val renamed = rig.group(members = members, createdBy = alice.nodeId, id = "g-r", name = "Reading Group")
            rig.deliver(alice, rig.groupUpdate(alice, renamed, sentAt = 8L))
            // GroupInfo rides on every frame, so the new name is re-asserted constantly. Winning the
            // last-writer-wins race is not the same question as being different.
            rig.deliver(alice, rig.groupUpdate(alice, renamed, sentAt = 9L))

            val notice = rig.msgMap.values.single { it.kind == MessageEntity.KIND_GROUP_RENAMED }
            // The NEW name is stored, the mirror image of a peer rename: a group's old name is gone from
            // live state, so carrying the new one keeps the line readable after a LATER rename too.
            assertEquals("Reading Group", notice.body)
            assertEquals("its subject is whoever renamed it", alice.nodeId, notice.senderId)
            assertEquals("g-r", notice.conversationId)
        }

    @Test
    fun aGroupPhotoChangeIsAnnouncedOnceAndItsReAssertionIsNot() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            rig.seedGroup("g-p", members = members, createdBy = alice.nodeId)

            val withPhoto =
                rig.group(members = members, createdBy = alice.nodeId, id = "g-p", photoHash = "ph", photoUpdatedAt = 8L)
            rig.deliver(alice, rig.groupUpdate(alice, withPhoto, sentAt = 8L))
            // Announced when the change is DECIDED, not when the bytes land — "they changed the photo" is
            // true either way and the image fills in behind it. So the re-assertion must not add a second.
            rig.deliver(alice, rig.groupUpdate(alice, withPhoto, sentAt = 9L))

            assertEquals(1, rig.msgMap.values.count { it.kind == MessageEntity.KIND_GROUP_PHOTO })
        }

    @Test
    fun reProfileWithTheSameKeyIsNotRefusedAndKeepsVerified() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            // Pinned with her real key, user-verified, an older name.
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, name = "Old", updatedAt = 1L)

            // A normal profile update (same key, newer sentAt, name "Peer") must pass the guard untouched.
            val profile = rig.profile(alice)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)

            assertEquals(0L, rig.drops(DropReason.PIN_CHANGE_REFUSED))
            assertTrue("verified must survive a same-key update", rig.peerMap[alice.nodeId]?.verified == true)
            assertEquals("name should update", "Peer", rig.peerMap[alice.nodeId]?.name)
            assertEquals(alice.bundle.encoded, rig.peerMap[alice.nodeId]?.pubKey)
        }

    // --- Tier 1: metadata handlers + dispatchByType arms ---

    @Test
    fun reactionFromAnAllowedSenderIsApplied() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.reaction(alice, messageId = "m1", emoji = "👍")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify {
                rig.reactions.apply(
                    match {
                        it.messageId == "m1" && it.reactorNodeId == alice.nodeId && it.emoji == "👍" && it.updatedAt == 7L
                    },
                )
            }
        }

    @Test
    fun reactionFromABlockedSenderIsDropped() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf(alice.nodeId)
            val env = rig.reaction(alice, messageId = "m1", emoji = "👍")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
        }

    @Test
    fun anOversizedCleartextReactionIsRefusedAndCountedButStillCustodied() =
        runTest {
            // The open emoji set's one receiver rule: past TextLimits.REACTION nothing is applied — never
            // truncated, never read as a retraction — while custody (and so relay) is untouched, because a
            // size gate is a delivery gate and canCarry never reads the emoji.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.reaction(alice, messageId = "m1", emoji = "👍".repeat(17))

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            assertEquals(1L, rig.drops(DropReason.REACTION_REFUSED))
            assertTrue("still custodied for onward carry", rig.forwardStore.has(env.id))
        }

    @Test
    fun aBlankCleartextReactionIsRefusedRatherThanReadAsARetraction() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.reaction(alice, messageId = "m1", emoji = " ")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            assertEquals(1L, rig.drops(DropReason.REACTION_REFUSED))
        }

    @Test
    fun theLongestRgiSequenceIsAppliedVerbatim() =
        runTest {
            // Length-only on purpose: a 10-code-point ZWJ sequence — or any emoji Unicode adds later — must
            // never be dropped by a build that predates it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.reaction(alice, messageId = "m1", emoji = LONGEST_RGI)

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m1", alice.nodeId, LONGEST_RGI, 7L)) }
            assertEquals(0L, rig.drops(DropReason.REACTION_REFUSED))
        }

    @Test
    fun receiptFromTheDmRecipientMarksTheMessageReceived() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // The acked DM's recipient is alice — she's allowed to ack it.
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = rig.self.nodeId, recipientId = alice.nodeId, body = "", sentAt = 1L)
            val env = rig.receipt(alice, ackId = "m1")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            // Delivered from a neighbouring node, so the tick records the radio plane.
            coVerify { rig.messages.markReceived("m1", DeliveryPlane.Nearby) }
        }

    @Test
    fun receiptPulledOffASpoolMarksTheTickInternetDelivered() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = rig.self.nodeId, recipientId = alice.nodeId, body = "", sentAt = 1L)
            val env = rig.receipt(alice, ackId = "m1")

            // The same receipt, bridged in by ScopeSync instead of a radio: same delivery, different plane.
            rig.deliver(alice, env, from = ScopeSync.SPOOL_SOURCE_PREFIX + "spool.example")

            coVerify { rig.messages.markReceived("m1", DeliveryPlane.Internet) }
        }

    @Test
    fun anIncomingDmRecordsThePlaneItArrivedOn() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            // An inbound message needs no receipt to know how it travelled — the frame IS the evidence.
            rig.deliver(
                alice,
                rig.dmChat(alice, rig.self, id = "in-relay", body = "from far away"),
                from = ScopeSync.SPOOL_SOURCE_PREFIX + "spool.example",
            )
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "in-radio", body = "from next door"))

            assertEquals(DeliveryPlane.Internet, rig.msgMap["in-relay"]?.receivedPlane)
            assertEquals(DeliveryPlane.Nearby, rig.msgMap["in-radio"]?.receivedPlane)
        }

    @Test
    fun aDmHeardOverLoraRecordsTheLoraPlane() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "in-lora", body = "from the hills"), kind = TransportKind.LoRa)
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "in-ble", body = "from next door"), kind = TransportKind.Bluetooth)

            assertEquals(DeliveryPlane.LoRa, rig.msgMap["in-lora"]?.receivedPlane)
            assertEquals(DeliveryPlane.Bluetooth, rig.msgMap["in-ble"]?.receivedPlane)
        }

    /**
     * ADR 2026-10.e42d: each phone radio records itself, for the developer view and the field log's latency lines, and a
     * kind that names no radio (a fake, the demo transport, the lab) still records Nearby.
     */
    @Test
    fun eachPhoneRadioRecordsItselfAndAnUnnamedKindRecordsNearby() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "in-ble", body = "a"), kind = TransportKind.Bluetooth)
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "in-nan", body = "b"), kind = TransportKind.WifiAware)
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "in-other", body = "c"), kind = TransportKind.Other)

            assertEquals(DeliveryPlane.Bluetooth, rig.msgMap["in-ble"]?.receivedPlane)
            assertEquals(DeliveryPlane.WifiAware, rig.msgMap["in-nan"]?.receivedPlane)
            assertEquals(DeliveryPlane.Nearby, rig.msgMap["in-other"]?.receivedPlane)
        }

    @Test
    fun aReceiptHeardOverWifiAwareMarksTheTickAndTheAckerRowWifiAware() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = rig.self.nodeId, recipientId = alice.nodeId, body = "", sentAt = 1L)

            rig.deliver(alice, rig.receipt(alice, ackId = "m1"), kind = TransportKind.WifiAware)

            coVerify { rig.messages.markReceived("m1", DeliveryPlane.WifiAware) }
            assertEquals(DeliveryPlane.WifiAware.code, rig.receiptMap["m1" to alice.nodeId]?.via)
        }

    @Test
    fun aReceiptHeardOverLoraMarksTheTickLoraDelivered() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = rig.self.nodeId, recipientId = alice.nodeId, body = "", sentAt = 1L)

            rig.deliver(alice, rig.receipt(alice, ackId = "m1"), kind = TransportKind.LoRa)

            coVerify { rig.messages.markReceived("m1", DeliveryPlane.LoRa) }
        }

    @Test
    fun aParkedLoraFrameKeepsItsPlaneThroughTheReplay() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party() // unpinned: the chat races ahead of her beacon, as it does over LoRa

            val chat = rig.broadcastChat(alice, id = "c-lora", body = "over the hills")
            rig.deliver(alice, chat, kind = TransportKind.LoRa)
            assertFalse(rig.msgMap.containsKey("c-lora"))

            // The beacon lands (over whichever plane) and the parked frame replays — as the LoRa arrival it was.
            rig.deliver(alice, rig.profile(alice))

            assertEquals("over the hills", rig.msgMap["c-lora"]?.body)
            assertEquals(DeliveryPlane.LoRa, rig.msgMap["c-lora"]?.receivedPlane)
        }

    @Test
    fun aReServedRoomPostKeepsThePlaneItFirstArrivedOn() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val post = rig.broadcastChat(alice, id = "room-1", body = "hello valley")

            rig.deliver(alice, post, kind = TransportKind.LoRa)
            // The same signed frame, re-served over Bluetooth custody once the router's SeenSet lapsed: the
            // plaintext room path runs deliverChat again, and the row must keep the plane it first arrived on.
            rig.deliver(alice, post, kind = TransportKind.Bluetooth)

            assertEquals(DeliveryPlane.LoRa, rig.msgMap["room-1"]?.receivedPlane)
        }

    @Test
    fun anInboundMessageIsStampedWithOurClockNotTheSenders() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.nowMs = 9_000L
            val env = rig.dmChat(alice, rig.self, id = "dm-arrived", body = "hi dm")

            rig.deliver(alice, env)

            val row = rig.msgMap.getValue("dm-arrived")
            // sentAt is Alice's clock off the frame; arrivedAt is ours. The gap between them is the
            // store-and-forward latency, which is the whole reason the column exists.
            assertEquals(5L, row.sentAt)
            assertEquals(9_000L, row.arrivedAt)
        }

    @Test
    fun aReServedRoomPostKeepsTheArrivalTimeOfItsFirstCrossing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val post = rig.broadcastChat(alice, id = "room-arrived", body = "hello valley")

            rig.nowMs = 1_000L
            rig.deliver(alice, post)
            // The plaintext room path deliberately skips the pre-decrypt exists-gate and runs deliverChat on
            // every re-serve, so first-write-wins rests entirely on saveIfAbsent — hours later, same frame.
            rig.nowMs = 5_000_000L
            rig.deliver(alice, post)

            assertEquals(1_000L, rig.msgMap.getValue("room-arrived").arrivedAt)
        }

    @Test
    fun ourOwnRoomPostLoopingBackAfterRetentionIsNeverStampedAsArrived() =
        runTest {
            val rig = Rig(backgroundScope)
            // Our own post, re-served by a peer after the retention sweep took our row: deliverChat writes it
            // afresh, but we did not receive this message — we sent it — so it must carry no arrival time.
            val post = rig.broadcastChat(rig.self, id = "mine-arrived", body = "my own post")

            rig.deliver(rig.self, post)

            val row = rig.msgMap.getValue("mine-arrived")
            assertEquals(rig.self.nodeId, row.senderId)
            assertNull(row.arrivedAt)
        }

    /**
     * Our own profile looping back — re-served by a peer, or echoed off the LoRa plane — must not pin
     * `peers[me]`. It did, once `verifyInbound` started admitting self frames for the custody reconverge:
     * the row then made every seal-to-a-pinned-peer path take us for a peer, and `flushGroupKeys(me)` sealed
     * every group's seed to ourselves on each arrival — the source of the hourly self-addressed frames found
     * in every lab phone's custody. Custody still takes the frame (that is what the reconverge needs).
     */
    @Test
    fun ourOwnProfileLoopingBackIsCustodiedButNeverPinnedAndFlushesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val profile = rig.profile(rig.self, name = "Me")

            rig.deliver(rig.self, profile)

            assertNull("we never pin our own key", rig.peerMap[rig.self.nodeId])
            assertTrue("the reconverge still re-carries it", rig.forwardStore.has(profile.id))
            assertTrue("no group seeds are flushed toward ourselves", rig.groupKeysFlushed.none { it.first == rig.self.nodeId })
            assertTrue("nothing is originated in answer", rig.originated.isEmpty())
            assertEquals("the clone watch is handed its stamp, and only ours", listOf(profile.sentAt), rig.selfProfileStamps)
        }

    /** A peer's profile is theirs to pin; it is never mistaken for evidence about our own identity. */
    @Test
    fun aPeersProfileNeverReachesTheCloneWatch() =
        runTest {
            val rig = Rig(backgroundScope)
            val bob = party()
            rig.deliver(bob, rig.profile(bob, name = "Bob"))

            assertNotNull("pinned like any first contact", rig.peerMap[bob.nodeId])
            assertTrue(rig.selfProfileStamps.isEmpty())
        }

    /**
     * A DM from us to us is not a shape this app produces; the ones in the field are the residue of the
     * self-pin above, re-served for a day. Opening one fails and feeds the reset heuristic, so it is dropped
     * ahead of the decrypt: not delivered, not acked, no reset — and still custodied, like any own frame.
     */
    @Test
    fun aDmFromUsToUsIsDroppedBeforeTheDecryptAndAnswersNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val env = rig.dmChat(rig.self, rig.self, id = "self-dm", body = "to me")

            rig.deliver(rig.self, env)

            assertFalse(rig.msgMap.containsKey("self-dm"))
            assertTrue("no receipt and no session reset go out", rig.originated.isEmpty())
            assertTrue(rig.forwardStore.has("self-dm"))
        }

    @Test
    fun ourOwnRoomPostReServedByAPeerNeverResetsItsTick() =
        runTest {
            val rig = Rig(backgroundScope)
            val post = rig.broadcastChat(rig.self, id = "mine-1", body = "my own post")
            rig.msgMap["mine-1"] =
                MessageEntity(
                    id = "mine-1",
                    senderId = rig.self.nodeId,
                    body = "my own post",
                    sentAt = 5L,
                    received = true,
                    receivedVia = DeliveryPlane.Nearby.code,
                )

            // Our own frame looping back after our SeenSet lapsed (a peer re-served it): verifyInbound admits
            // it so custody re-carries it, but the row we wrote when we sent it must stay exactly as it is.
            rig.deliver(rig.self, post, kind = TransportKind.LoRa)

            val row = rig.msgMap.getValue("mine-1")
            assertTrue(row.received)
            assertEquals(DeliveryPlane.Nearby, row.receivedPlane)
        }

    @Test
    fun forgedReceiptFromANonRecipientDoesNotMarkReceived() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // The acked DM is addressed to bob, not alice — alice can't spoof its delivery tick.
            rig.msgMap["m2"] = MessageEntity(id = "m2", senderId = rig.self.nodeId, recipientId = "bob", body = "", sentAt = 1L)
            val env = rig.receipt(alice, ackId = "m2")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify(exactly = 0) { rig.messages.markReceived("m2", any()) }
        }

    @Test
    fun typingCueForADmScopesToTheSenderThread() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            val env = rig.typing(alice, recipientId = rig.self.nodeId)

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            assertTrue(
                rig.typingTracker.typing.value[alice.nodeId]
                    ?.contains(alice.nodeId) == true,
            )
        }

    @Test
    fun typingCueForTheBroadcastRoomScopesToNearby() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.typing(alice)

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            assertTrue(
                rig.typingTracker.typing.value[Conversations.NEARBY]
                    ?.contains(alice.nodeId) == true,
            )
        }

    @Test
    fun typingCueWhosePayloadWontDecodeIsCountedNotReadAsADmOrRoomCue() =
        runTest {
            // Every port encodes a DM or room cue as {}, so a payload that won't decode is malformed (AND-12): it
            // lights no thread, where it once fell through to the room or the DM.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val room =
                RelayEnvelope(type = FrameType.TYPING, id = "typing-room", senderId = alice.nodeId, sentAt = 7L, payload = UNDECODABLE)
            val dm =
                RelayEnvelope(
                    type = FrameType.TYPING,
                    id = "typing-dm",
                    senderId = alice.nodeId,
                    sentAt = 7L,
                    recipientId = rig.self.nodeId,
                    payload = UNDECODABLE,
                )

            rig.deliver(alice, room)
            rig.deliver(alice, dm)

            assertTrue(
                rig.typingTracker.typing.value
                    .isEmpty(),
            )
            assertEquals(2L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
        }

    @Test
    fun aBlobAskWhosePayloadWontDecodeIsCounted() =
        runTest {
            val rig = Rig(backgroundScope)
            val neighbour = party()
            val bad =
                RelayEnvelope(
                    type = FrameType.BLOB_REQ,
                    id = "blobreq-bad",
                    senderId = neighbour.nodeId,
                    sentAt = 7L,
                    payload = UNDECODABLE,
                )
            rig.pipeline.onDeliver(
                WireEnvelope(relay = false, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(bad)),
                bad,
                neighbour.nodeId,
                onLink = true,
            )
            assertEquals(1L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
        }

    @Test
    fun aReceiptAReactionAndALeaveWhosePayloadsWontDecodeAreEachCounted() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            for (type in listOf(FrameType.RECEIPT, FrameType.REACTION, FrameType.GROUP_LEAVE)) {
                rig.deliver(alice, RelayEnvelope(type = type, id = "$type-1", senderId = alice.nodeId, sentAt = 7L, payload = UNDECODABLE))
            }
            assertEquals(3L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
            coVerify(exactly = 0) { rig.receipts.record(any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.groups.recordDeparture(any(), any(), any()) }
        }

    @Test
    fun aRoomChatWhosePayloadWontDecodeIsCountedAndNotSaved() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.deliver(
                alice,
                RelayEnvelope(type = FrameType.CHAT, id = "c-1", senderId = alice.nodeId, sentAt = 7L, payload = UNDECODABLE),
            )
            assertEquals("counted once, not again at the carry gate", 1L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
            assertNull(rig.msgMap["c-1"])
        }

    @Test
    fun theCarryGateRefusesAnUndecodablePayloadWithoutCountingIt() =
        runTest {
            // The gate runs before any signature check, for every frame a carrier sees; only delivery counts (AND-12).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = RelayEnvelope(type = FrameType.CHAT, id = "c-3", senderId = alice.nodeId, sentAt = 7L, payload = UNDECODABLE)
            assertFalse(rig.pipeline.canCarry(alice.sign(env), env))
            assertEquals(0L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
        }

    @Test
    fun aRoomChatWhoseBodyIsNotUtf8IsCountedAndNotSaved() =
        runTest {
            // kotlinx would repair the body into U+FFFD; iOS refuses the payload, and so does Android now (ADR 2026-10.qjap).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val payload = WireCodec.encodePayload(ChatContent(body = "hi-Q"))
            payload[payload.size - 1] = 0xFF.toByte()
            rig.deliver(alice, RelayEnvelope(type = FrameType.CHAT, id = "c-2", senderId = alice.nodeId, sentAt = 7L, payload = payload))
            assertEquals("counted once, not again at the carry gate", 1L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
            assertNull(rig.msgMap["c-2"])
        }

    @Test
    fun aProfileWhosePayloadWontDecodeIsCountedAndPinsNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val env =
                RelayEnvelope(
                    type = FrameType.PROFILE,
                    id = "profile-${alice.nodeId}-7",
                    senderId = alice.nodeId,
                    sentAt = 7L,
                    payload = UNDECODABLE,
                )
            rig.deliver(alice, env)
            assertEquals("counted once, not again at the carry gate", 1L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
            assertNull(rig.peerMap[alice.nodeId])
        }

    /** One of `keyed-v1.json`'s profile cap frames, as Alice signed it (#234). */
    private fun keyedCapFrame(
        name: String,
        relay: Boolean = true,
    ): Pair<WireEnvelope, RelayEnvelope> {
        val hex =
            VectorFiles
                .read("keyed-v1.json")
                .getValue("frames")
                .jsonObject
                .getValue(name)
                .jsonObject
                .getValue("wire")
                .jsonPrimitive.content
        val pinned = checkNotNull(WireCodec.decodeWire(hex.fromHex()))
        val wire = WireEnvelope(relay = relay, sig = pinned.sig, signed = pinned.signed)
        return wire to checkNotNull(WireCodec.decodeEnvelope(wire.signed))
    }

    /**
     * A profile whose `signed` is exactly the profile cap (#234) is an ordinary profile: it pins, keeps its proof, is
     * custodied and cached for key requests, and its padded status is clamped for display.
     */
    @Test
    fun aProfileAtTheCapPinsKeepsItsProofAndIsCached() =
        runTest {
            val rig = Rig(backgroundScope)
            val (wire, env) = keyedCapFrame("aliceProfileAtCap")
            assertEquals(ForwardRepository.DEFAULT_MAX_PROFILE_SIGNED_BYTES, wire.signed.size)

            rig.pipeline.onDeliver(wire, env, "neighbour")

            val peer = checkNotNull(rig.peerMap[env.senderId]) { "the at-cap profile pins its sender" }
            assertEquals(TextLimits.STATUS, peer.status.length)
            assertArrayEquals(wire.signed, rig.proofs[env.senderId]?.first)
            assertTrue("custodied", rig.forwardStore.has(env.id))
            assertTrue("cached for a key request", rig.keyExchange.serveKey(env.senderId, Peer("asker")))
            assertEquals(0L, rig.metrics.frames().profileOversizeRefused)
        }

    /**
     * One byte over the profile cap (#234), the frame is refused before anything reads its payload: no pin, no proof, no
     * custody row, no cache entry, no key request or park, and it is not a missing key. The router relays it regardless
     * (`MaliciousForkLabTest` shows that end to end); here only the refusal and its count are visible.
     */
    @Test
    fun aProfileOneByteOverTheCapIsRefusedAtTheDoorAndCountedOnce() =
        runTest {
            val rig = Rig(backgroundScope)
            val (wire, env) = keyedCapFrame("aliceProfileOverCap")
            assertEquals(ForwardRepository.DEFAULT_MAX_PROFILE_SIGNED_BYTES + 1, wire.signed.size)

            rig.pipeline.onDeliver(wire, env, "neighbour")

            assertRefusedAtTheDoor(rig, env)
        }

    /** The same refusal for a key answer, which arrives point to point (`relay = false`) and is custodied when kept. */
    @Test
    fun anOverCapProfileAnsweringAKeyRequestIsRefusedTheSameWay() =
        runTest {
            val rig = Rig(backgroundScope)
            val (wire, env) = keyedCapFrame("aliceProfileOverCap", relay = false)

            rig.pipeline.onDeliver(wire, env, "holder")

            assertRefusedAtTheDoor(rig, env)
        }

    private suspend fun assertRefusedAtTheDoor(
        rig: Rig,
        env: RelayEnvelope,
    ) {
        assertNull("no pin", rig.peerMap[env.senderId])
        assertNull("no proof", rig.proofs[env.senderId])
        assertFalse("no custody row", rig.forwardStore.has(env.id))
        assertFalse("no cache entry", rig.keyExchange.serveKey(env.senderId, Peer("asker")))
        assertEquals("not a missing key", 0L, rig.drops(DropReason.NO_SENDER_KEY))
        assertEquals("not a decode failure: never decoded", 0L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
        assertEquals(0L, rig.metrics.keys().keyRequestsSent)
        assertEquals(1L, rig.metrics.frames().profileOversizeRefused)
    }

    /**
     * `keyed-v1.json`'s `pqkeysRejects` (the pqxdh contract's Vectors), through the real pipeline with post-quantum on: Alice
     * pinned and kept, the rig's clock at the entry's fixed `now`, and — where `after` names it — `frames.alicePqKeys` pinned
     * first. Each must leave exactly its stated drop and nothing pinned past what `after` pinned.
     */
    @Test
    fun theKeyedPqkeysRejectsDropAsTheFileSays() =
        runTest {
            val file = VectorFiles.read("keyed-v1.json")
            val alice = vectorParty(file, "alice")
            val frames = file.getValue("frames").jsonObject
            val rejects = file.getValue("pqkeysRejects").jsonObject
            for ((name, element) in rejects) {
                val entry = element.jsonObject
                assertTrue(name, entry.getValue("pipelineReplay").jsonPrimitive.boolean)
                val rig = Rig(backgroundScope, pq = true)
                rig.pin(alice)
                rig.pqKept += alice.nodeId
                rig.nowMs = entry.getValue("now").jsonPrimitive.long
                val after = entry.getValue("after").jsonPrimitive.contentOrNull
                if (after != null) {
                    rig.onDeliverHex(frames.getValue(after).jsonObject.hex("wire"), alice)
                    assertNotNull("$name: $after pins first", rig.pqKeys.pin(alice.nodeId))
                }
                val pinnedVersion = rig.pqKeys.keys(alice.nodeId)?.version
                rig.onDeliverHex(entry.hex("wire"), alice)
                val drop = DropReason.valueOf(entry.getValue("drop").jsonPrimitive.content)
                assertEquals(name, 1L, rig.drops(drop))
                assertEquals(
                    name,
                    1L,
                    rig.metrics
                        .frames()
                        .dropsByReason.values
                        .sum(),
                )
                assertEquals("$name: the held frame does not move", pinnedVersion, rig.pqKeys.keys(alice.nodeId)?.version)
                if (after == null) assertNull("$name: nothing pinned", rig.pqKeys.pin(alice.nodeId))
            }
        }

    /**
     * `keyed-v1.json`'s `pqkeysAccepts` through the real pipeline, as the rejects are: each pins, with no drop. The clock
     * windows' inside edges (`futureVersionEdge`, `agedVersionEdge`), and the equal version re-served after the pool evicted
     * the frame while the pin stayed (`equalVersionNoPrekey`, revision 10: the eviction is `PeerPqRepository.boundPool`'s
     * delete of the keys row, done here directly).
     */
    @Test
    fun theKeyedPqkeysAcceptsPinAsTheFileSays() =
        runTest {
            val file = VectorFiles.read("keyed-v1.json")
            val alice = vectorParty(file, "alice")
            val frames = file.getValue("frames").jsonObject
            for ((name, element) in file.getValue("pqkeysAccepts").jsonObject) {
                val entry = element.jsonObject
                assertTrue(name, entry.getValue("pipelineReplay").jsonPrimitive.boolean)
                assertEquals(name, "PINNED", entry.getValue("expect").jsonPrimitive.content)
                val rig = Rig(backgroundScope, pq = true)
                rig.pin(alice)
                rig.pqKept += alice.nodeId
                rig.nowMs = entry.getValue("now").jsonPrimitive.long
                entry.getValue("after").jsonPrimitive.contentOrNull?.let { after ->
                    rig.onDeliverHex(frames.getValue(after).jsonObject.hex("wire"), alice)
                    assertNotNull("$name: $after pins first", rig.pqKeys.keys(alice.nodeId))
                }
                if (entry.getValue("prekeyEvicted").jsonPrimitive.boolean) {
                    rig.db.peerPqDao().deleteKeys(listOf(alice.nodeId))
                    assertNull(rig.pqKeys.keys(alice.nodeId))
                    assertNotNull("$name: the pin stays", rig.pqKeys.pin(alice.nodeId))
                }
                val wire = entry.hex("wire")
                rig.onDeliverHex(wire, alice)
                val version =
                    checkNotNull(
                        WireCodec.decodePayload<PqKeysContent>(
                            checkNotNull(WireCodec.decodeEnvelope(checkNotNull(WireCodec.decodeWire(wire)).signed)).payload,
                        ),
                    ).version
                assertEquals(
                    name,
                    0L,
                    rig.metrics
                        .frames()
                        .dropsByReason.values
                        .sum(),
                )
                assertNotNull("$name: pinned", rig.pqKeys.pin(alice.nodeId))
                assertEquals("$name: its prekey held", version, rig.pqKeys.keys(alice.nodeId)?.version)
            }
        }

    /**
     * `ios-emitted-v1.json`'s `carolPqKeys` (the iPhone's, signed hedged by CryptoKit) through the real `handlePqKeys` with
     * post-quantum on: Carol pinned and kept, the clock at her frame's version. It pins her ML-DSA key and her KEM prekey
     * with no drop, at the version her post-quantum profile's `pqv` names.
     */
    @Test
    fun carolsIosPqkeysFramePinsThroughThePipeline() =
        runTest {
            val file = VectorFiles.read("ios-emitted-v1.json")
            val carol = vectorParty(file, "carol")
            val frames = file.getValue("frames").jsonObject
            val rig = Rig(backgroundScope, pq = true)
            rig.pin(carol)
            rig.pqKept += carol.nodeId
            val version =
                frames
                    .getValue("carolPqKeys")
                    .jsonObject
                    .getValue("version")
                    .jsonPrimitive.long
            rig.nowMs = version

            rig.onDeliverHex(frames.getValue("carolPqKeys").jsonObject.hex("wire"), carol)

            assertEquals(
                0L,
                rig.metrics
                    .frames()
                    .dropsByReason.values
                    .sum(),
            )
            assertNotNull("her ML-DSA key is pinned", rig.pqKeys.pin(carol.nodeId))
            assertEquals(1L, rig.metrics.keys().pqKeysPinned)
            val held = checkNotNull(rig.pqKeys.keys(carol.nodeId))
            assertEquals(version, held.version)
            val profileWire = checkNotNull(WireCodec.decodeWire(frames.getValue("carolPqProfile").jsonObject.hex("wire")))
            val profile =
                checkNotNull(WireCodec.decodePayload<ProfileContent>(checkNotNull(WireCodec.decodeEnvelope(profileWire.signed)).payload))
            assertEquals("her profile's pqv names the frame pinned", held.version, profile.pqv)
        }

    /** `ratchet-v1.json`'s `malformedEncapsulationKey`: Bob's `pqkeys` frame carrying it is refused before its pin. */
    @Test
    fun theMalformedEncapsulationKeyVectorIsRefusedBeforeItsPin() =
        runTest {
            val file = VectorFiles.read("ratchet-v1.json")
            val bob = vectorParty(file, "bob")
            val case =
                file
                    .getValue("negative")
                    .jsonArray
                    .map { it.jsonObject }
                    .single { it.getValue("name").jsonPrimitive.content == "malformedEncapsulationKey" }
            val entry = case.getValue("pqkeys").jsonObject
            assertTrue(entry.getValue("pipelineReplay").jsonPrimitive.boolean)
            val rig = Rig(backgroundScope, pq = true)
            rig.pin(bob)
            rig.pqKept += bob.nodeId
            rig.nowMs = entry.getValue("now").jsonPrimitive.long

            rig.onDeliverHex(entry.hex("wire"), bob)

            assertEquals(1L, rig.drops(DropReason.valueOf(entry.getValue("drop").jsonPrimitive.content)))
            assertEquals(
                1L,
                rig.metrics
                    .frames()
                    .dropsByReason.values
                    .sum(),
            )
            assertNull(rig.pqKeys.pin(bob.nodeId))
            assertNull(rig.pqKeys.keys(bob.nodeId))
        }

    /** A vector file's signed [hex] wire, delivered as [author]'s flood from [author] itself. */
    private suspend fun Rig.onDeliverHex(
        hex: ByteArray,
        author: Party,
    ) {
        val wire = checkNotNull(WireCodec.decodeWire(hex))
        pipeline.onDeliver(wire, checkNotNull(WireCodec.decodeEnvelope(wire.signed)), author.nodeId)
    }

    @Test
    fun typingCueForAnUnknownGroupIsIgnored() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.typing(alice, groupId = "g-unknown")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            assertTrue(
                "no typing recorded for a group we don't know",
                rig.typingTracker.typing.value
                    .isEmpty(),
            )
        }

    /** A cue is shown only where the conversation is no longer a message request, whatever plane it came over. */
    @Test
    fun typingCueInAMessageRequestIsNotShown() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.typing(alice, recipientId = rig.self.nodeId)

            rig.pipeline.onDeliver(alice.sign(env), env, ScopeSync.SPOOL_SOURCE_PREFIX + "wss://lab.example/spool/v1")

            assertTrue(
                "a stranger's DM is a request, so its cue shows nowhere",
                rig.typingTracker.typing.value
                    .isEmpty(),
            )
        }

    /** C-7.8-14: a cue off a relay's signal lane (`ttl = 0`, `relay = false`) is shown and custodied by nobody. */
    @Test
    fun typingCueOffTheSignalLaneIsShownAndNeverCustodied() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            val env = rig.typing(alice, recipientId = rig.self.nodeId)
            val signed = alice.sign(env)
            val sig = WireEnvelope(ttl = 0, hops = 0, relay = false, sig = signed.sig, signed = signed.signed)

            rig.pipeline.onDeliver(sig, env, ScopeSync.SPOOL_SOURCE_PREFIX + "wss://lab.example/spool/v1")

            assertEquals(setOf(alice.nodeId), rig.typingTracker.typing.value[alice.nodeId])
            assertFalse(rig.forwardStore.has(env.id))
        }

    @Test
    fun typingCueFromABlockedSenderIsNotShown() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            rig.settings.blocked.value = setOf(alice.nodeId)
            val env = rig.typing(alice, recipientId = rig.self.nodeId)

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            assertTrue(
                rig.typingTracker.typing.value
                    .isEmpty(),
            )
        }

    @Test
    fun noTypingCueIsShownWhileTypingIndicatorsAreOff() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            rig.settings.typingIndicatorsEnabled.value = false
            val first = rig.typing(alice, recipientId = rig.self.nodeId)

            rig.pipeline.onDeliver(alice.sign(first), first, alice.nodeId)
            assertTrue(
                "off: the cue is not tracked",
                rig.typingTracker.typing.value
                    .isEmpty(),
            )

            // Back on, the next cue shows, so the switch hid cues rather than breaking the path.
            rig.settings.typingIndicatorsEnabled.value = true
            val second = RelayEnvelope(first.type, "typing-again", first.senderId, first.sentAt, first.recipientId, payload = first.payload)
            rig.pipeline.onDeliver(alice.sign(second), second, alice.nodeId)
            assertEquals(setOf(alice.nodeId), rig.typingTracker.typing.value[alice.nodeId])
        }

    @Test
    fun typingCueInAnAcceptedGroupShowsAndInAGroupRequestDoesNot() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val accepted = "g-00112233445566778899aabb"
            val request = "g-ffeeddccbbaa998877665544"
            rig.seedGroup(accepted, listOf(alice.nodeId, rig.self.nodeId), createdBy = alice.nodeId)
            rig.seedGroup(request, listOf(alice.nodeId, rig.self.nodeId), createdBy = alice.nodeId)
            rig.settings.accepted.value = setOf(accepted)

            val inRequest =
                RelayEnvelope(FrameType.TYPING, "typing-r", alice.nodeId, 7L, payload = WireCodec.encodePayload(TypingContent(request)))
            rig.pipeline.onDeliver(alice.sign(inRequest), inRequest, alice.nodeId)
            val inGroup = rig.typing(alice, groupId = accepted)
            rig.pipeline.onDeliver(alice.sign(inGroup), inGroup, alice.nodeId)

            assertEquals(mapOf(accepted to setOf(alice.nodeId)), rig.typingTracker.typing.value)
        }

    @Test
    fun ourOwnTypingCueLoopingBackIsIgnored() =
        runTest {
            val rig = Rig(backgroundScope)
            val env = rig.typing(rig.self)

            rig.pipeline.onDeliver(rig.self.sign(env), env, rig.self.nodeId)

            assertTrue(
                rig.typingTracker.typing.value
                    .isEmpty(),
            )
        }

    @Test
    fun anUnknownFrameTypeIsNeitherDeliveredNorThrows() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env =
                RelayEnvelope(type = "mystery", id = "u1", senderId = alice.nodeId, sentAt = 7L, payload = ByteArray(0))

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId) // must not throw

            assertTrue(rig.msgMap.isEmpty())
        }

    @Test
    fun aBlobRequestIsDispatchedToBlobExchange() =
        runTest {
            val rig = Rig(backgroundScope)
            val requester = party()
            val (wire, env) = rig.blobReqWire(requester.nodeId, hash = "bhash")

            rig.pipeline.onDeliver(wire, env, requester.nodeId, onLink = true)

            // onRequest consults the store to decide whether to serve — proves the arm ran (blobreq is unsigned).
            coVerify { rig.blobStore.fileFor("bhash") }
        }

    /**
     * A blob frame marked for relay is nobody's: refused at the door and counted, so a flooded ask is neither served
     * nor pulled through at the hop that took it. The same ask point-to-point is served.
     */
    @Test
    fun aFloodedBlobRequestIsNeitherServedNorWanted() =
        runTest {
            val rig = Rig(backgroundScope)
            val requester = party()
            val (flooded, floodedEnv) = rig.blobReqWire(requester.nodeId, hash = "bhash", relay = true)

            rig.pipeline.onDeliver(flooded, floodedEnv, requester.nodeId, onLink = true)

            coVerify(exactly = 0) { rig.blobExchange.onRequest(any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.blobStore.fileFor(any()) }
            assertEquals(1L, rig.drops(DropReason.POINT_TO_POINT_FLOODED))
            val (ask, askEnv) = rig.blobReqWire(requester.nodeId, hash = "bhash")
            rig.pipeline.onDeliver(ask, askEnv, requester.nodeId, onLink = true)
            coVerify(exactly = 1) { rig.blobExchange.onRequest("bhash", requester.nodeId, any(), any(), any(), any()) }
            assertEquals(1L, rig.drops(DropReason.POINT_TO_POINT_FLOODED))
        }

    @Test
    fun aHolderQueryFromAnUnpinnedNeighbourIsAnsweredWithoutAKeyRequest() =
        runTest {
            val rig = Rig(backgroundScope)
            val requester = party() // never pinned: the query is unsigned, and spends no key request
            rig.transport.connect(FakeLoopTransport("neighbor-node"))
            val (wire, env) =
                rig.blobHolderWire(requester.nodeId, FrameType.BLOB_HAVE, WireCodec.encodePayload(BlobHaveContent(listOf("bhash"))))

            rig.pipeline.onDeliver(wire, env, requester.nodeId, onLink = true)

            coVerify { rig.blobExchange.onHaveQuery(listOf("bhash"), requester.nodeId, env.id) }
            assertEquals(0L, rig.metrics.keys().keyRequestsSent)
        }

    @Test
    fun aHolderQueryOrAnswerIsTakenOnlyPointToPointAndFromItsOwnSender() =
        runTest {
            val rig = Rig(backgroundScope)
            val requester = party()
            val query = WireCodec.encodePayload(BlobHaveContent(listOf("bhash")))
            val answer = WireCodec.encodePayload(BlobHasContent(listOf(BlobHasItem("bhash", BlobHasItem.HAVE, 10))))

            val (flooded, floodedEnv) = rig.blobHolderWire(requester.nodeId, FrameType.BLOB_HAVE, query, relay = true)
            rig.pipeline.onDeliver(flooded, floodedEnv, requester.nodeId, onLink = true)
            val (stray, strayEnv) = rig.blobHolderWire(requester.nodeId, FrameType.BLOB_HAS, answer)
            rig.pipeline.onDeliver(stray, strayEnv, "someone-else", onLink = true) // the link's peer is not the frame's sender

            coVerify(exactly = 0) { rig.blobExchange.onHaveQuery(any(), any(), any()) }
            coVerify(exactly = 0) { rig.blobExchange.onHaveAnswer(any(), any()) }
            val (ok, okEnv) = rig.blobHolderWire(requester.nodeId, FrameType.BLOB_HAS, answer)
            rig.pipeline.onDeliver(ok, okEnv, requester.nodeId, onLink = true)
            coVerify { rig.blobExchange.onHaveAnswer(any(), requester.nodeId) }
        }

    /**
     * The blob control is unsigned, so only the link it came in on says who sent it (ADR 2026-11.264w). A third node's
     * `blobcancel`, `blobprog` or `blobreq` naming a real asker, heard off a link — a side-channel page, a hop-less fast
     * frame, a LoRa packet — is dropped and counted, and the asker's ask, parked ask and progress are never touched. The
     * same frames on the asker's own link are acted on, which is the barrier the negatives are read behind.
     */
    @Test
    fun blobControlHeardOffALinkIsDroppedAndCountedAndTouchesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val asker = party()
            val cancel = WireCodec.encodePayload(BlobCancelContent("bhash"))
            val progress = WireCodec.encodePayload(BlobProgressContent("bhash", held = 10L, ms = 100L))
            for (kind in listOf(TransportKind.Bluetooth, TransportKind.WifiAware, TransportKind.LoRa)) {
                val (c, cEnv) = rig.blobHolderWire(asker.nodeId, FrameType.BLOB_CANCEL, cancel)
                rig.pipeline.onDeliver(c, cEnv, asker.nodeId, kind)
                val (p, pEnv) = rig.blobHolderWire(asker.nodeId, FrameType.BLOB_PROGRESS, progress)
                rig.pipeline.onDeliver(p, pEnv, asker.nodeId, kind)
                val (r, rEnv) = rig.blobReqWire(asker.nodeId, hash = "bhash")
                rig.pipeline.onDeliver(r, rEnv, asker.nodeId, kind)
            }
            assertEquals(9L, rig.drops(DropReason.BLOB_CONTROL_NOT_FROM_LINK))
            assertEquals(0L, rig.metrics.files().blobAsksHandled)

            val (c, cEnv) = rig.blobHolderWire(asker.nodeId, FrameType.BLOB_CANCEL, cancel)
            rig.pipeline.onDeliver(c, cEnv, asker.nodeId, TransportKind.Bluetooth, onLink = true)
            val (p, pEnv) = rig.blobHolderWire(asker.nodeId, FrameType.BLOB_PROGRESS, progress)
            rig.pipeline.onDeliver(p, pEnv, asker.nodeId, TransportKind.Bluetooth, onLink = true)
            coVerify(exactly = 1) { rig.blobExchange.onCancel("bhash", asker.nodeId) }
            coVerify(exactly = 1) { rig.blobExchange.onProgressReport(any(), asker.nodeId) }
            coVerify(exactly = 0) { rig.blobExchange.onRequest(any(), any(), any(), any(), any(), any()) }
            assertEquals(9L, rig.drops(DropReason.BLOB_CONTROL_NOT_FROM_LINK))
        }

    /**
     * A `blobreq` on X's link naming Y as its sender is a crafted frame: dropped and counted, never served, never turned
     * into a want, never counted as a handled ask. The same ask under X's own id on X's link is served.
     */
    @Test
    fun aBlobRequestNamingSomeoneElseOnALinkIsDroppedAndNotServed() =
        runTest {
            val rig = Rig(backgroundScope)
            val linkPeer = party()
            val named = party()
            val (forged, forgedEnv) = rig.blobReqWire(named.nodeId, hash = "bhash")

            rig.pipeline.onDeliver(forged, forgedEnv, linkPeer.nodeId, TransportKind.Bluetooth, onLink = true)

            assertEquals(1L, rig.drops(DropReason.BLOB_CONTROL_NOT_FROM_LINK))
            assertEquals(0L, rig.metrics.files().blobAsksHandled)
            val (ask, askEnv) = rig.blobReqWire(linkPeer.nodeId, hash = "bhash")
            rig.pipeline.onDeliver(ask, askEnv, linkPeer.nodeId, TransportKind.Bluetooth, onLink = true)
            coVerify(exactly = 1) { rig.blobExchange.onRequest(any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { rig.blobExchange.onRequest("bhash", linkPeer.nodeId, any(), any(), any(), any()) }
            assertEquals(1L, rig.metrics.files().blobAsksHandled)
            assertEquals(1L, rig.drops(DropReason.BLOB_CONTROL_NOT_FROM_LINK))
        }

    /** An honest holder answer on its sender's own link still records under the plane it came in on (ADR 2026-10.a5yj). */
    @Test
    fun anHonestHolderAnswerOnItsLinkRecordsUnderItsPlane() =
        runTest {
            val rig = Rig(backgroundScope)
            val holder = party()
            val answer = WireCodec.encodePayload(BlobHasContent(listOf(BlobHasItem("bhash", BlobHasItem.HAVE, 10))))
            val (wire, env) = rig.blobHolderWire(holder.nodeId, FrameType.BLOB_HAS, answer)

            rig.pipeline.onDeliver(wire, env, holder.nodeId, TransportKind.DirectLink, onLink = true)

            coVerify(exactly = 1) { rig.blobExchange.onHaveAnswer(any(), holder.nodeId, DeliveryPlane.DirectLink) }
            assertEquals(0L, rig.drops(DropReason.BLOB_CONTROL_NOT_FROM_LINK))
        }

    @Test
    fun aKeyRequestIsDispatchedToKeyExchange() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // A neighbor must exist for the recursive key request to actually go out (and bump the metric).
            rig.transport.connect(FakeLoopTransport("neighbor-node"))
            val env = rig.keyReq(alice, wanted = listOf("wanted-node"))

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            // For an unheld key, onRequest records the wanter and fires an outbound key request to neighbors.
            assertTrue(rig.metrics.keys().keyRequestsSent >= 1)
        }

    // --- Tier 2: group path (reconcileGroup runs inside the rig's real in-memory Room transaction) ---

    private fun Rig.seedGroup(
        id: String,
        members: List<String>,
        createdBy: String,
        name: String = "",
        nameUpdatedAt: Long = 0L,
        left: Boolean = false,
        photoHash: String? = null,
        photoUpdatedAt: Long = 0L,
        photoShownHash: String? = photoHash,
    ) {
        groupMap[id] =
            GroupEntity(
                groupId = id,
                name = name,
                members = GroupMembersStore.encode(members),
                createdBy = createdBy,
                createdAt = 1L,
                nameUpdatedAt = nameUpdatedAt,
                left = left,
                photoHash = photoHash,
                photoUpdatedAt = photoUpdatedAt,
                photoShownHash = photoShownHash,
            )
    }

    /**
     * Backs the authored set and the request candidates with the fake message map, mirroring the real
     * queries: any row in our sender column counts as authored, status notices included, heard Meshtastic
     * posts not. The relaxed default answers "authored nowhere", which hides any row that claims us.
     */
    private fun Rig.backAuthoredByMessages() {
        coEvery { messages.conversationsIAuthoredIn(any()) } answers {
            msgMap.values
                .filter { msg -> msg.senderId == firstArg<String>() && msg.originNode == null }
                .map { msg -> msg.conversationId }
                .distinct()
        }
        coEvery { messages.distinctConversations() } answers { msgMap.values.map { msg -> msg.conversationId }.distinct() }
    }

    @Test
    fun groupLeaveFromAMemberRecordsTheDeparture() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.groupLeave(alice, groupId = "g-1")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify { rig.groups.recordDeparture("g-1", alice.nodeId, 7L) }
        }

    @Test
    fun groupLeaveFromABlockedSenderIsIgnored() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf(alice.nodeId)
            val env = rig.groupLeave(alice, groupId = "g-1")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify(exactly = 0) { rig.groups.recordDeparture(any(), any(), any()) }
        }

    @Test
    fun aNewGroupUpdateCreatesTheGroupFromItsRoster() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, name = "Trip")

            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = 7L))

            val stored = rig.groupMap[group.id]
            assertNotNull(stored)
            assertEquals("Trip", stored?.name)
            assertEquals(7L, stored?.nameUpdatedAt)
            assertEquals(alice.nodeId, stored?.createdBy)
            assertEquals(listOf(rig.self.nodeId, alice.nodeId), GroupMembersStore.decode(stored!!.members))
        }

    @Test
    fun aGroupNameIsLastWriterWinsOnSentAt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.seedGroup(
                "g-3",
                members = listOf(rig.self.nodeId, alice.nodeId),
                createdBy = alice.nodeId,
                name = "Old",
                nameUpdatedAt = 10L,
            )
            val members = listOf(rig.self.nodeId, alice.nodeId)

            // An older rename (sentAt 5 < clock 10) must not win.
            val stale = rig.group(members = members, createdBy = alice.nodeId, id = "g-3", name = "Stale")
            rig.deliver(alice, rig.groupUpdate(alice, stale, sentAt = 5L))
            assertEquals("Old", rig.groupMap["g-3"]?.name)

            // A newer rename (sentAt 20 >= 10) wins.
            val newer = rig.group(members = members, createdBy = alice.nodeId, id = "g-3", name = "Newer")
            rig.deliver(alice, rig.groupUpdate(alice, newer, sentAt = 20L))
            assertEquals("Newer", rig.groupMap["g-3"]?.name)
            assertEquals(20L, rig.groupMap["g-3"]?.nameUpdatedAt)
        }

    @Test
    fun aGroupFrameFromANonMemberIsRefused() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // Roster does not include us → not our group: refused silently (we are merely a carrier —
            // this is every relayed foreign-group frame, so it must NOT pollute the drops dashboard).
            val group = rig.group(members = listOf(alice.nodeId), createdBy = alice.nodeId, name = "Secret")

            rig.deliver(alice, rig.groupUpdate(alice, group))

            assertNull(rig.groupMap[group.id])
            assertEquals(0L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
        }

    @Test
    fun aFrameForALeftGroupDoesNotResurrectIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.seedGroup("g-5", members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, name = "Gone", left = true)
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, id = "g-5", name = "Back")

            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = 9L))

            assertTrue("a left group stays left", rig.groupMap["g-5"]?.left == true)
            assertEquals("Gone", rig.groupMap["g-5"]?.name)
        }

    @Test
    fun aNewGroupWhoseCreatorIsBlockedIsRefused() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf("evil")
            // A non-blocked member (alice) relays the first frame for a group created by a blocked node.
            val group = rig.group(members = listOf(rig.self.nodeId, "evil", alice.nodeId), createdBy = "evil")

            rig.deliver(alice, rig.groupUpdate(alice, group))

            assertNull(rig.groupMap[group.id])
        }

    // --- Roster integrity (vetRoster): the pin, the derivation check, and the sender gate ---

    @Test
    fun aFirstSightGroupWithANonDerivedIdIsRefused() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // Claims an id the roster does not derive to — an id forgery, refused before any pin exists.
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, id = "g-forged")

            rig.deliver(alice, rig.groupUpdate(alice, group))

            assertNull(rig.groupMap["g-forged"])
            assertEquals(1L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
        }

    @Test
    fun aPinnedRosterRefusesASmuggledMember() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            val id = Conversations.groupIdFor(members)
            rig.seedGroup(id, members = members, createdBy = alice.nodeId)
            // A member re-broadcasts the roster with a sock puppet appended, keeping the pinned id: no set
            // containing the puppet derives to that id, so the frame is refused outright.
            val forged = rig.group(members = members + "puppet-node", createdBy = alice.nodeId, id = id)

            rig.deliver(alice, rig.groupChat(alice, forged, id = "gm-smuggle", body = "hi"))

            assertEquals(members, GroupMembersStore.decode(rig.groupMap.getValue(id).members))
            assertFalse("a frame with a smuggled member must not deliver", rig.msgMap.containsKey("gm-smuggle"))
            assertEquals(1L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
        }

    @Test
    fun aShrunkRosterIsAcceptedButNeverMutatesThePin() =
        runTest {
            // A frame whose roster omits bob (a "kick" attempt, or just a stale view) still delivers — but
            // the stored roster keeps bob: membership shrinks only via his own signed groupleave.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId, "bob-node")
            val id = Conversations.groupIdFor(members)
            rig.seedGroup(id, members = members, createdBy = alice.nodeId)
            val shrunk = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, id = id)

            rig.deliver(alice, rig.groupChat(alice, shrunk, id = "gm-shrunk", body = "hi"))

            assertEquals("hi", rig.msgMap["gm-shrunk"]?.body)
            assertEquals(members, GroupMembersStore.decode(rig.groupMap.getValue(id).members))
        }

    @Test
    fun aFrameOmittingUsStillDeliversOncePinned() =
        runTest {
            // Anti-starvation: once pinned, membership is decided by the pin, not by whichever roster a
            // frame happens to carry — a member can't cut us out by flooding rosters without us.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId, "bob-node")
            val id = Conversations.groupIdFor(members)
            rig.seedGroup(id, members = members, createdBy = alice.nodeId)
            val cutOut = rig.group(members = listOf(alice.nodeId, "bob-node"), createdBy = alice.nodeId, id = id)

            rig.deliver(alice, rig.groupChat(alice, cutOut, id = "gm-cut", body = "still ours"))

            assertEquals("still ours", rig.msgMap["gm-cut"]?.body)
            assertEquals(members, GroupMembersStore.decode(rig.groupMap.getValue(id).members))
        }

    @Test
    fun aNonFoundingSenderIsRefused() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pin(alice)
            rig.pin(carol)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            val id = Conversations.groupIdFor(members)
            rig.seedGroup(id, members = members, createdBy = alice.nodeId)
            // carol (never a founding member) sends a chat carrying the true roster.
            val group = rig.group(members = members, createdBy = alice.nodeId)

            rig.deliver(carol, rig.groupChat(carol, group, id = "gm-outsider", body = "let me in"))

            assertFalse(rig.msgMap.containsKey("gm-outsider"))
            assertEquals(1L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
        }

    @Test
    fun aFirstSightWithDepartedTombstonesVerifiesTheFoundingSet() =
        runTest {
            // The id derives over members ∪ departed, so a first sight after a departure verifies. The
            // departed list is arithmetic only: bob stays in our effective roster until his own signed
            // groupleave arrives (adopting another member's word for a departure would be a kick-forgery).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group =
                rig.group(
                    members = listOf(rig.self.nodeId, alice.nodeId),
                    createdBy = alice.nodeId,
                    departed = listOf("bob-node"),
                )

            rig.deliver(alice, rig.groupUpdate(alice, group))

            val stored = rig.groupMap[group.id]
            assertNotNull(stored)
            assertTrue(
                "bob stays effective until his signed leave arrives",
                "bob-node" in GroupMembersStore.decode(stored!!.members),
            )
            assertEquals(emptyList<String>(), GroupMembersStore.decode(stored.departed))
        }

    @Test
    fun aVerifiedSupersetRepairsATruncatedPin() =
        runTest {
            // A pin first made from a legacy departed-less frame (founding truncated to the then-effective
            // roster) heals when a full, self-verifying roster arrives.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val founding = listOf(rig.self.nodeId, alice.nodeId, "bob-node")
            val id = Conversations.groupIdFor(founding)
            rig.seedGroup(id, members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId)
            val full = rig.group(members = founding, createdBy = alice.nodeId)

            rig.deliver(alice, rig.groupUpdate(alice, full))

            assertEquals(founding, GroupMembersStore.decode(rig.groupMap.getValue(id).members))
        }

    @Test
    fun anOversizedFoundingRosterIsRefusedOnFirstSight() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId) + (1..7).map { "extra-$it" }
            val group = rig.group(members = members, createdBy = alice.nodeId)

            rig.deliver(alice, rig.groupUpdate(alice, group))

            assertNull(rig.groupMap[group.id])
            assertEquals(1L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
        }

    @Test
    fun aGroupPhotoWithLocalBytesIsAdoptedImmediately() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            coEvery { rig.blobStore.has("photoA") } returns true
            val group =
                rig.group(
                    members = listOf(rig.self.nodeId, alice.nodeId),
                    createdBy = alice.nodeId,
                    photoHash = "photoA",
                    photoUpdatedAt = 100L,
                )

            rig.deliver(alice, rig.groupUpdate(alice, group))

            assertEquals("photoA", rig.groupMap[group.id]?.photoHash)
            assertEquals("photoA", rig.groupMap[group.id]?.photoShownHash)
            assertEquals(100L, rig.groupMap[group.id]?.photoUpdatedAt)
        }

    @Test
    fun aGroupPhotoWithoutLocalBytesIsDecidedAtOnceAndShownOnArrival() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId) // a contact's group: not a message request (#282)
            // blobStore.has("photoB") defaults false → decide on it, keep showing nothing, arm a pull.
            val group =
                rig.group(
                    members = listOf(rig.self.nodeId, alice.nodeId),
                    createdBy = alice.nodeId,
                    photoHash = "photoB",
                    photoUpdatedAt = 100L,
                )

            rig.deliver(alice, rig.groupUpdate(alice, group))
            assertEquals("decided the moment it is heard", "photoB", rig.groupMap[group.id]?.photoHash)
            assertEquals(100L, rig.groupMap[group.id]?.photoUpdatedAt)
            assertNull("not shown until its bytes arrive", rig.groupMap[group.id]?.photoShownHash)
            // A photo's pull, under the face ceiling (#282).
            coVerify {
                rig.blobExchange.want(
                    "photoB",
                    any(),
                    any(),
                    any(),
                    until = null,
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                )
            }

            // The pulled blob lands → the group shows it now that it still decides on it.
            rig.pipeline.onObtained("photoB")
            assertEquals("photoB", rig.groupMap[group.id]?.photoShownHash)
        }

    /**
     * ADR 2026-09.nxcq: the group goes on advertising the photo it decided on, so a refused photo stays the
     * decided one — but never shows, its bytes go, and its kept verdict stops the next frame re-pulling it.
     */
    @Test
    fun anExplicitGroupPhotoIsDecidedButNeverShownOrPulledAgain() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice) // content filtering is on in the rig
            rig.settings.accepted.value = setOf(alice.nodeId) // a contact's group: not a message request (#282)
            val group =
                rig.group(
                    members = listOf(rig.self.nodeId, alice.nodeId),
                    createdBy = alice.nodeId,
                    photoHash = "photoC",
                    photoUpdatedAt = 100L,
                )

            rig.deliver(alice, rig.groupUpdate(alice, group))
            // Screened explicit on arrival (MeshBlobStore.saveIncoming records the verdict before onObtained).
            coEvery { rig.imageScreening.isImageFlagged("photoC") } returns true
            rig.pipeline.onObtained("photoC")

            assertEquals("still the decided photo", "photoC", rig.groupMap[group.id]?.photoHash)
            assertNull("an explicit photo is never shown", rig.groupMap[group.id]?.photoShownHash)
            coVerify { rig.blobs.dropRefusedGroupPhoto("photoC") }
            coVerify(exactly = 0) { rig.blobs.deleteIfUnreferenced("photoC") }

            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = 8L))
            coVerify(exactly = 1) {
                rig.blobExchange.want(
                    "photoC",
                    any(),
                    any(),
                    any(),
                    until = null,
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                )
            }
        }

    /**
     * #108: a member still pulling a new photo advertises it — never the photo it still shows at the new
     * clock, which would switch every member already showing the new one back.
     */
    @Test
    fun aMemberStillPullingANewPhotoAdvertisesIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            rig.seedGroup("g-p", members = members, createdBy = alice.nodeId, photoHash = "old", photoUpdatedAt = 5L)

            val newer = rig.group(members = members, createdBy = alice.nodeId, id = "g-p", photoHash = "new", photoUpdatedAt = 9L)
            rig.deliver(alice, rig.groupUpdate(alice, newer, sentAt = 9L))

            val row = checkNotNull(rig.groupMap["g-p"])
            assertEquals("old", row.photoShownHash)
            assertEquals("new", row.toGroupInfo().photoHash)
            assertEquals(9L, row.toGroupInfo().photoUpdatedAt)
        }

    @Test
    fun anOlderPhotoAtAnEqualClockNeverReplacesTheNewerOne() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            rig.seedGroup("g-p", members = members, createdBy = alice.nodeId, photoHash = "new", photoUpdatedAt = 9L)
            coEvery { rig.blobStore.has("old") } returns true

            // The stale pair an older build sends while it pulls: the photo it still shows, at the new clock.
            val stale = rig.group(members = members, createdBy = alice.nodeId, id = "g-p", photoHash = "old", photoUpdatedAt = 9L)
            rig.deliver(alice, rig.groupUpdate(alice, stale, sentAt = 10L))

            assertEquals("new", rig.groupMap["g-p"]?.photoHash)
            assertEquals("new", rig.groupMap["g-p"]?.photoShownHash)
            assertEquals(0, rig.msgMap.values.count { it.kind == MessageEntity.KIND_GROUP_PHOTO })
        }

    @Test
    fun aTieWithNoPhotoHeldStillTakes() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            coEvery { rig.blobStore.has("ph") } returns true
            val members = listOf(rig.self.nodeId, alice.nodeId)
            rig.seedGroup("g-p", members = members, createdBy = alice.nodeId)

            // A hash with no clock reads as clock 0 — the clock a photo-less row holds.
            rig.deliver(alice, rig.groupUpdate(alice, rig.group(members = members, createdBy = alice.nodeId, id = "g-p", photoHash = "ph")))

            assertEquals("ph", rig.groupMap["g-p"]?.photoHash)
            assertEquals("ph", rig.groupMap["g-p"]?.photoShownHash)
        }

    /**
     * The want a restart or the fetch TTL lost comes back with the group's next frame: the row already
     * decides on the photo, so the frame changes nothing and announces nothing, but its bytes are pulled again.
     */
    @Test
    fun aReAssertedPhotoWithoutItsBytesIsPulledAgainWithoutANotice() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId) // a contact's group: not a message request (#282)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            rig.seedGroup(
                "g-p",
                members = members,
                createdBy = alice.nodeId,
                photoHash = "new",
                photoUpdatedAt = 9L,
                photoShownHash = "old",
            )

            val same = rig.group(members = members, createdBy = alice.nodeId, id = "g-p", photoHash = "new", photoUpdatedAt = 9L)
            rig.deliver(alice, rig.groupUpdate(alice, same, sentAt = 12L))

            coVerify {
                rig.blobExchange.want(
                    "new",
                    alice.nodeId,
                    null,
                    null,
                    until = null,
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                )
            }
            assertEquals("old", rig.groupMap["g-p"]?.photoShownHash)
            assertEquals(0, rig.msgMap.values.count { it.kind == MessageEntity.KIND_GROUP_PHOTO })

            // And if the bytes came by another road (the spool plane), the next frame shows them.
            coEvery { rig.blobStore.has("new") } returns true
            rig.deliver(alice, rig.groupUpdate(alice, same, sentAt = 13L))
            assertEquals("new", rig.groupMap["g-p"]?.photoShownHash)
            coVerify { rig.blobs.deleteIfUnreferenced("old") }
        }

    @Test
    fun aPhotoLandingAfterANewerOneWasDecidedIsNotShown() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            rig.seedGroup("g-p", members = members, createdBy = alice.nodeId)
            val first = rig.group(members = members, createdBy = alice.nodeId, id = "g-p", photoHash = "p1", photoUpdatedAt = 5L)
            val second = rig.group(members = members, createdBy = alice.nodeId, id = "g-p", photoHash = "p2", photoUpdatedAt = 6L)
            rig.deliver(alice, rig.groupUpdate(alice, first, sentAt = 5L))
            rig.deliver(alice, rig.groupUpdate(alice, second, sentAt = 6L))

            rig.pipeline.onObtained("p1")

            assertEquals("p2", rig.groupMap["g-p"]?.photoHash)
            assertNull("a superseded photo never shows", rig.groupMap["g-p"]?.photoShownHash)
        }

    // --- Tier 3: custody gate, notifications, avatar path, attachment screening, decrypt version ---

    /**
     * ADR 2026-09.bts9 (#45): the block list is a delivery-path input and never a custody one — a blocker's
     * refusal would diverge its digest from every peer's for the life of the block.
     */
    @Test
    fun canCarryStillCarriesABlockedSender() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf(alice.nodeId)
            val env = rig.broadcastChat(alice, id = "c1", body = "hi")

            assertTrue(rig.pipeline.canCarry(alice.sign(env), env))
            assertEquals(0L, rig.drops(DropReason.CARRY_REFUSED))
        }

    // --- A block also holds a person's profile presentation (ADR 2026-11.nsbf, #249) ---

    /** Whether the exchange holds a want of [hash] — what a profile, a pull or an unblock asked it for. */
    private fun Rig.wants(hash: String): Boolean = hash in blobExchange.wantedHashes()

    /** A profile carrying every field a block holds or lets move: presentation, prekey, capabilities, tag and board. */
    private fun fullProfile(
        author: Party,
        prekey: PrekeyInfo,
    ): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.PROFILE,
            id = "profile-blocked",
            senderId = author.nodeId,
            sentAt = 10L,
            payload =
                WireCodec.encodePayload(
                    ProfileContent(
                        name = "New",
                        status = "new status",
                        avatarHash = "newFace",
                        pubKey = author.bundle.encoded,
                        deviceTag = "tag-a",
                        capabilities = Protocol.LOCAL_CAPABILITIES,
                        prekey = prekey,
                        version = 10L,
                        openToChat = true,
                        loraNode = 77L,
                        loraKey = "lora-key",
                    ),
                ),
        )

    @Test
    fun aBlockedPeersNewerProfileMovesEverythingButItsPresentation() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(
                    nodeId = alice.nodeId,
                    pubKey = alice.bundle.encoded,
                    name = "Old",
                    status = "old status",
                    avatarHash = "oldFace",
                    updatedAt = 1L,
                )
            // An ordinary message in the thread, so a rename or a new photo would earn its notice there.
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)
            rig.settings.blocked.value = setOf(alice.nodeId)
            // The new photo's bytes are even held: still never adopted for a blocked person.
            coEvery { rig.blobStore.has("newFace") } returns true
            val prekey = signedPrekey(alice)
            val env = fullProfile(alice, prekey)
            val wire = alice.sign(env)

            rig.pipeline.onDeliver(wire, env, "relay-node")

            val row = rig.peerMap.getValue(alice.nodeId)
            // Held: the presentation, as the row showed it at the block.
            assertEquals("Old", row.name)
            assertEquals("old status", row.status)
            assertEquals("oldFace", row.avatarHash)
            assertFalse(row.openToChat)
            // Moved: everything that is not presentation.
            assertEquals(10L, row.updatedAt)
            assertEquals(7, row.prekeyId)
            assertEquals(b64(prekey.pub), row.prekeyPub)
            assertEquals(Protocol.LOCAL_CAPABILITIES, row.capabilities)
            assertEquals("tag-a", row.deviceTag)
            assertEquals(77L, row.loraNode)
            assertEquals("lora-key", row.loraKey)
            assertTrue("the proof of key is kept", rig.proofs.containsKey(alice.nodeId))
            assertEquals("the key cache serves it", 1, rig.keyExchange.cachedCount())
            assertEquals(listOf(alice.nodeId), rig.flushed)
            // No notice, no count; custody and relay as for anyone (ADR 2026-09.bts9). No want is
            // aBlockedPeersProfileWantsNoPhoto's: these bytes are held, so nothing would want them anyway.
            assertTrue(rig.msgMap.values.none { it.isStatusNotice })
            assertTrue(
                rig.metrics
                    .frames()
                    .dropsByReason
                    .isEmpty(),
            )
            assertTrue(rig.forwardStore.has("profile-blocked"))
            assertTrue(rig.pipeline.canCarry(wire, env))
        }

    @Test
    fun aBlockedPeersProfileWantsNoPhoto() =
        runTest {
            // The photo's bytes are not held, so only the block keeps the pull from asking for them.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.deliver(alice, rig.profile(alice, avatarHash = "face"), from = "relay-node")

            assertFalse("wanted while blocked: ${rig.blobExchange.wantedHashes()}", rig.wants("face"))
            assertNull(rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun aProfileHeldAsBlockedWhoseSenderIsUnblockedBeforeItCommitsIsReapplied() =
        runTest {
            // The block list moved between the profile's block read and its commit: the watch's unblock re-apply ran
            // against the frame held before this one, so the profile itself re-applies once its frame is kept.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] = PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Old", updatedAt = 1L)
            rig.settings.blocked.value = setOf(alice.nodeId)
            // The unblock lands inside the profile's transaction, after its row was written as a blocked one.
            coEvery { rig.peers.recordProfileFrame(alice.nodeId, any(), any()) } answers {
                rig.heldProfiles[alice.nodeId] = secondArg<WireEnvelope>() to thirdArg()
                rig.settings.blocked.value = emptySet()
            }

            rig.deliver(alice, rig.profile(alice, name = "New", avatarHash = "newFace", sentAt = 10L), from = "relay-node")

            assertEquals("New", rig.peerMap.getValue(alice.nodeId).name)
            assertTrue("the face is owed: ${rig.blobExchange.wantedHashes()}", rig.wants("newFace"))
            assertTrue("no notice for the held change", rig.msgMap.values.none { it.isStatusNotice })
        }

    @Test
    fun aProfileCaughtByDeviceTagContinuityPresentsNothingEvenOnItsFirstProfile() =
        runTest {
            // A blocked phone re-keyed: a new node id, the old device tag. Continuity blocks the id, and the profile that
            // carried the tag shows nothing — no name, no photo, no fetch — not even as the row's first write.
            val rig = Rig(backgroundScope)
            val mallory = party()
            rig.settings.blockedDeviceTags.value = setOf("tag-m")

            rig.deliver(
                mallory,
                rig.profile(mallory, name = "Mallory again", avatarHash = "face", deviceTag = "tag-m"),
                from = "relay-node",
            )

            assertTrue(mallory.nodeId in rig.settings.blocked.value)
            val row = rig.peerMap.getValue(mallory.nodeId)
            assertEquals("", row.name)
            assertNull(row.avatarHash)
            assertEquals("tag-m", row.deviceTag)
            assertEquals(mallory.bundle.encoded, row.pubKey)
            assertFalse(rig.wants("face"))
        }

    @Test
    fun aPushedAvatarFromABlockedSenderIsNotStoredAndMakesNoRow() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.settings.blocked.value = setOf(alice.nodeId)
            val bytes = byteArrayOf(9, 8, 7, 6)
            val hash = sha256Hex(bytes)
            val file = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }

            rig.pipeline.onAvatarReceived(alice.nodeId, hash, "image/jpeg", file.absolutePath)

            assertNull(rig.peerMap[alice.nodeId])
            coVerify(exactly = 0) { rig.blobs.insertArrived(any(), any(), any()) }
            coVerify(exactly = 0) { rig.blobs.insert(any(), any(), any()) }
            assertFalse("the staging file is deleted", file.exists())
        }

    @Test
    fun aPhotoWantedBeforeTheBlockIsNotAdoptedWhenItLandsAfterIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "av1"), from = "relay-node")
            assertTrue("wanted before the block: ${rig.blobExchange.wantedHashes()}", rig.wants("av1"))
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.heldBlobs += "av1" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("av1")

            assertNull(rig.peerMap[alice.nodeId]?.avatarHash)
            coVerify { rig.blobs.deleteIfUnreferenced("av1") }
        }

    /**
     * #289: a pulled photo's landing reads the block list before the block, and the block-list watch runs while the landing
     * is inside its write, with no face yet to clear. The write is settled against the block after its commit, so the
     * blocked person shows no face.
     */
    @Test
    fun aPulledPhotoLandingAcrossABlockShowsNoFace() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "av1"), from = "relay-node")
            rig.heldBlobs += "av1" // landed: its ingest holds the bytes
            // The block lands once the landing has read the list, as its write's transaction reads the row.
            var blockedMidLanding = false
            coEvery { rig.peers.find(alice.nodeId) } coAnswers {
                if (!blockedMidLanding) {
                    blockedMidLanding = true
                    rig.settings.blocked.value = setOf(alice.nodeId)
                    rig.pipeline.onBlocked(alice.nodeId)
                }
                rig.peerMap[firstArg()]
            }

            rig.pipeline.onObtained("av1")

            assertTrue("the block landed inside the landing", blockedMidLanding)
            assertNull("a blocked person shows no face", rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    /** #289, the push: a neighbour's second push of a shown photo is screened after its block read, and the block lands there. */
    @Test
    fun aPushedPhotoLandingAcrossABlockDoesNotPutTheFaceBack() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bytes = byteArrayOf(1, 2, 3, 4, 5)
            val hash = sha256Hex(bytes)
            rig.deliver(alice, rig.profile(alice, avatarHash = hash))
            val first = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }
            rig.pipeline.onAvatarReceived(alice.nodeId, hash, "image/jpeg", first.absolutePath)
            assertEquals("the first push shows the face", hash, rig.peerMap.getValue(alice.nodeId).avatarHash)
            var blockedMidPush = false
            coEvery { rig.imageScreening.screenImage(hash, any()) } coAnswers {
                if (!blockedMidPush) {
                    blockedMidPush = true
                    rig.settings.blocked.value = setOf(alice.nodeId)
                    rig.pipeline.onBlocked(alice.nodeId)
                    assertNull("the watch cleared the face", rig.peerMap.getValue(alice.nodeId).avatarHash)
                }
            }

            val second = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }
            rig.pipeline.onAvatarReceived(alice.nodeId, hash, "image/jpeg", second.absolutePath)

            assertTrue("the block landed inside the push", blockedMidPush)
            assertNull("a blocked person's face stays cleared", rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    /**
     * #269: two adoptions of one landing race the ceiling's release. The winner finds the photo over the ceiling and
     * deletes its bytes; the loser reads no size for it (no row), so the ceiling says nothing, and it used to write the
     * face anyway. A face is written only while its bytes are held, read inside the write's transaction.
     */
    @Test
    fun aLandingWhoseBytesAreAlreadyGoneWritesNoFace() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "released"), from = "relay-node")
            assertEquals("released", rig.peerMap.getValue(alice.nodeId).advertisedAvatar)
            // Held when the adoption looks, and released by the race's winner once it is inside the write's transaction
            // (its row read is the first thing there), so only a check in that transaction refuses the face.
            rig.heldBlobs += "released"
            coEvery { rig.peers.find(alice.nodeId) } coAnswers {
                rig.heldBlobs -= "released"
                rig.peerMap[firstArg()]
            }

            rig.pipeline.onObtained("released")

            assertNull("a face is never written without its bytes", rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun onBlockedClearsTheFaceAndReleasesItsBytes() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Ann", avatarHash = "face", updatedAt = 1L)

            rig.pipeline.onBlocked(alice.nodeId)

            assertNull(rig.peerMap.getValue(alice.nodeId).avatarHash)
            assertEquals("the name stays", "Ann", rig.peerMap.getValue(alice.nodeId).name)
            coVerify(exactly = 1) { rig.blobs.deleteIfUnreferenced("face") }
        }

    @Test
    fun aBlockedPeersSealedProfileDiesAtTheBlockedGate() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.deliver(
                alice,
                V2Author(alice, rig).dm(
                    "ctl-p1",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "New", status = "away", avatarHash = "face", version = 20L),
                ),
            )

            val row = rig.peerMap.getValue(alice.nodeId)
            assertEquals("", row.name)
            assertEquals(1L, row.updatedAt)
            assertFalse(rig.wants("face"))
        }

    /** A blocked person's newer profile, delivered while blocked, then the unblock's re-apply (ADR 2026-11.nsbf). */
    private suspend fun Rig.blockedRename(alice: Party) {
        peerMap[alice.nodeId] = PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Old", updatedAt = 1L)
        msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)
        settings.blocked.value = setOf(alice.nodeId)
        deliver(alice, profile(alice, name = "New", status = "away", avatarHash = "newFace", sentAt = 10L), from = "relay-node")
        assertEquals("Old", peerMap.getValue(alice.nodeId).name)
        settings.blocked.value = emptySet()
    }

    @Test
    fun anUnblockReappliesTheHeldProfileWithNoNoticeAndWantsItsPhoto() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.blockedRename(alice)

            rig.pipeline.reapplyHeldProfile(alice.nodeId)

            val row = rig.peerMap.getValue(alice.nodeId)
            assertEquals("New", row.name)
            assertEquals("away", row.status)
            assertNull("no face until its bytes land", row.avatarHash)
            assertTrue("no notice for what changed during the block", rig.msgMap.values.none { it.isStatusNotice })
            coVerify(exactly = 1) {
                rig.blobExchange.want(
                    "newFace",
                    alice.nodeId,
                    any(),
                    any(),
                    fastOnly = any(),
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                    pushedBy = any(),
                )
            }
            // Nothing of a delivery ran again: one flush, from the blocked profile itself.
            assertEquals(listOf(alice.nodeId), rig.flushed)

            rig.heldBlobs += "newFace" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("newFace")
            assertEquals("newFace", rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun anUnblockWantsThePhotoEvenFromALinkedNeighbour() =
        runTest {
            // A linked neighbour pushes its photo once per hash, and its memo already holds this one: the ordinary rule
            // (a neighbour's photo is pushed, not pulled) would leave the face blank for good.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.transport.connect(FakeLoopTransport(alice.nodeId))
            rig.blockedRename(alice)

            rig.pipeline.reapplyHeldProfile(alice.nodeId)

            assertTrue("wanted from any holder: ${rig.blobExchange.wantedHashes()}", rig.wants("newFace"))
        }

    @Test
    fun anUnblockWithNoHeldProfileAppliesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] = PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Old", updatedAt = 1L)

            rig.pipeline.reapplyHeldProfile(alice.nodeId)

            assertEquals("Old", rig.peerMap.getValue(alice.nodeId).name)
            coVerify(exactly = 0) { rig.peers.upsert(any()) }
        }

    @Test
    fun anUnblockWithAStaleProfileKeepsTheNameButTheFaceFollowsItsPhoto() =
        runTest {
            // Contract revision 1: a sealed profile raised the row's presentation past the held cleartext frame (a badge-only
            // sealed change does). The name and status stay; the face, which the block cleared, still follows the frame.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.blockedRename(alice)
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(name = "Newest", status = "here", updatedAt = 20L)

            rig.pipeline.reapplyHeldProfile(alice.nodeId)

            assertEquals("Newest", rig.peerMap.getValue(alice.nodeId).name)
            assertEquals("here", rig.peerMap.getValue(alice.nodeId).status)
            assertEquals(20L, rig.peerMap.getValue(alice.nodeId).updatedAt)
            assertTrue("wanted from any holder: ${rig.blobExchange.wantedHashes()}", rig.wants("newFace"))
            rig.heldBlobs += "newFace" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("newFace")
            assertEquals("newFace", rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun anUnblockAdoptsAPhotoStillHeldAtOnce() =
        runTest {
            // A quick block and unblock: the bytes were never collected, so nothing would land to adopt them, and a want of
            // held bytes makes nothing. The face is adopted on the spot.
            val rig = Rig(backgroundScope)
            val alice = party()
            coEvery { rig.blobStore.has("newFace") } returns true
            rig.blockedRename(alice)
            assertNull("held but never adopted while blocked", rig.peerMap.getValue(alice.nodeId).avatarHash)

            rig.pipeline.reapplyHeldProfile(alice.nodeId)

            assertEquals("newFace", rig.peerMap.getValue(alice.nodeId).avatarHash)
            assertFalse(rig.wants("newFace"))
        }

    // --- The face an unblock owes outlives its want (ADR 2026-11.nsbf, contract revision 2) ---

    private fun Rig.owed(alice: Party) = blockList.owedFaces.value.filter { it.startsWith(alice.nodeId) }

    /** How many times [hash] was wanted with the photo ceiling. */
    private fun Rig.faceWants(hash: String): Int {
        val ceilings = mutableListOf<Long?>()
        coVerify(atLeast = 0) {
            blobExchange.want(
                hash,
                any(),
                any(),
                any(),
                fastOnly = any(),
                approved = any(),
                pull = any(),
                until = any(),
                untilKnown = any(),
                ceiling = captureNullable(ceilings),
                pushedBy = any(),
            )
        }
        return ceilings.count { it == FileIntake.MAX_AVATAR_BYTES }
    }

    @Test
    fun anOwedFaceIsWantedAgainOnEveryPassAfterItsWantLapses() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.transport.connect(FakeLoopTransport(alice.nodeId))
            rig.blockedRename(alice)
            rig.pipeline.reapplyHeldProfile(alice.nodeId)
            assertEquals(listOf("${alice.nodeId} newFace"), rig.owed(alice))

            rig.pipeline.rewantOwedFaces()
            rig.pipeline.rewantOwedFaces()

            // The unblock's want and one per pass: each re-arm asks again, whatever happened to the last want.
            assertEquals(3, rig.faceWants("newFace"))
            assertEquals(listOf("${alice.nodeId} newFace"), rig.owed(alice))
        }

    @Test
    fun anOwedFaceSurvivesARestartAndClearsOnceItShows() =
        runTest {
            val before = Rig(backgroundScope)
            val alice = party()
            before.blockedRename(alice)
            before.pipeline.reapplyHeldProfile(alice.nodeId)
            // The process goes: the in-memory owner map and the exchange's want with it. The database and settings stay.
            val after = Rig(backgroundScope)
            after.peerMap.putAll(before.peerMap)
            after.heldProfiles.putAll(before.heldProfiles)
            after.blockList.owedFaces.value = before.blockList.owedFaces.value

            after.pipeline.rewantOwedFaces()
            assertTrue("wanted again after the restart: ${after.blobExchange.wantedHashes()}", after.wants("newFace"))
            after.heldBlobs += "newFace" // landed: its ingest holds the bytes
            after.pipeline.onObtained("newFace")
            assertEquals("newFace", after.peerMap.getValue(alice.nodeId).avatarHash)
            coEvery { after.blobStore.has("newFace") } returns true // the bytes the face names are held: shown
            after.pipeline.rewantOwedFaces()

            assertEquals(emptyList<String>(), after.owed(alice))
        }

    @Test
    fun anOwedFaceWhoseBytesTheStartUpCollectionTookIsStillOwedAndWantedFromThePerson() =
        runTest {
            // #256's state: the face names the owed hash, its bytes gone. It draws the monogram, so it is not shown, and
            // the entry stands: settled on it, the face was cleared by the re-arm and nothing wanted it again (the
            // stage-2 review's finding, `BlockAndRequestLabTest`'s failing seeds).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.blockedRename(alice)
            rig.pipeline.reapplyHeldProfile(alice.nodeId)
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(avatarHash = "newFace")

            rig.pipeline.rewantOwedFaces()

            assertEquals(listOf("${alice.nodeId} newFace"), rig.owed(alice))
            assertEquals(2, rig.faceWants("newFace"))
            // Wanted from the person alone while linked: they push it themselves (ADR 2026-11.4ckq).
            coVerify(atLeast = 2) {
                rig.blobExchange.want(
                    "newFace",
                    alice.nodeId,
                    any(),
                    any(),
                    fastOnly = any(),
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                    pushedBy = alice.nodeId,
                )
            }
        }

    @Test
    fun anOwedFaceWhoseBytesAreHeldIsAdoptedAndSettled() =
        runTest {
            // The bytes landed with no owner to adopt them (a restart between the want and the landing).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.blockedRename(alice)
            rig.pipeline.reapplyHeldProfile(alice.nodeId)
            coEvery { rig.blobStore.has("newFace") } returns true

            rig.pipeline.rewantOwedFaces()

            assertEquals("newFace", rig.peerMap.getValue(alice.nodeId).avatarHash)
            assertEquals(emptyList<String>(), rig.owed(alice))
        }

    @Test
    fun anOwedFaceClearsWhenANewerProfileTakesOver() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.blockedRename(alice)
            rig.pipeline.reapplyHeldProfile(alice.nodeId)

            rig.deliver(alice, rig.profile(alice, name = "Newer", avatarHash = "newerFace", sentAt = 20L), from = "relay-node")
            rig.pipeline.rewantOwedFaces()

            assertEquals(emptyList<String>(), rig.owed(alice))
            assertEquals("the pass asked for the superseded photo", 1, rig.faceWants("newFace"))
        }

    @Test
    fun anOwedFaceClearsWhenThePersonIsBlockedAgain() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.blockedRename(alice)
            rig.pipeline.reapplyHeldProfile(alice.nodeId)
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.pipeline.rewantOwedFaces()

            assertEquals(emptyList<String>(), rig.owed(alice))
            assertEquals("the pass asked for a blocked person's photo", 1, rig.faceWants("newFace"))
        }

    @Test
    fun canCarryRefusesADmWithNoEncryptedPayload() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // A DM (recipientId set) whose ChatContent carries no enc envelope must not be custodied in the clear.
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "c2",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = "bob",
                    payload = WireCodec.encodePayload(ChatContent(body = "plaintext dm")),
                )

            assertFalse(rig.pipeline.canCarry(alice.sign(env), env))
        }

    @Test
    fun canCarryRefusesAnUnauthenticatableFrame() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party() // deliberately NOT pinned → no key to verify with
            val env = rig.broadcastChat(alice, id = "c3", body = "hi")

            assertFalse(rig.pipeline.canCarry(alice.sign(env), env))
            assertEquals(1L, rig.drops(DropReason.CARRY_REFUSED))
        }

    @Test
    fun canCarryAcceptsAValidBroadcastFrame() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.broadcastChat(alice, id = "c4", body = "hi")

            assertTrue(rig.pipeline.canCarry(alice.sign(env), env))
        }

    /**
     * Custody is a promise to re-serve a frame to every peer for days, so the carry gate holds a pinned sender's frame
     * to the sender's own signature: a modified client cannot get its words custodied in alice's name by signing them
     * itself. The same frame under alice's signature is the control: it is carried, and counts nothing.
     */
    @Test
    fun canCarryRefusesAPinnedSendersFrameUnderAnotherKeysSignature() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val mallory = party()
            rig.pin(alice)
            val env = rig.broadcastChat(alice, id = "c5", body = "words alice never wrote")

            assertFalse(rig.pipeline.canCarry(mallory.sign(env), env))
            assertEquals(1L, rig.drops(DropReason.CARRY_REFUSED))

            assertTrue("the same frame under alice's own signature is carried", rig.pipeline.canCarry(alice.sign(env), env))
            assertEquals(1L, rig.drops(DropReason.CARRY_REFUSED))
        }

    /**
     * A pin is believed only for the nodeId its key derives to (a nodeId IS the hash of the bundle): a row that pins
     * someone else's key under alice's id, stale or forged, never lets that key's frames be custodied as alice's, though
     * they verify under the pinned key.
     */
    @Test
    fun canCarryRefusesAFrameWhosePinnedKeyDoesNotDeriveItsSender() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val mallory = party()
            rig.peerMap[alice.nodeId] = PeerEntity(nodeId = alice.nodeId, pubKey = mallory.bundle.encoded, updatedAt = 1L)
            val env = rig.broadcastChat(alice, id = "c6", body = "hi")

            assertFalse(rig.pipeline.canCarry(mallory.sign(env), env))
            assertEquals(1L, rig.drops(DropReason.CARRY_REFUSED))
        }

    /**
     * A verification that throws (here the peer store, failing under it) drops that frame and counts it; it never
     * escapes into the router, which would lose every frame behind it. The next frame, once the store answers again,
     * lands: the barrier that shows the first was refused, not merely not yet looked at.
     */
    @Test
    fun aVerificationThatThrowsDropsThatFrameAndTheNextOneStillLands() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            coEvery { rig.peers.find(alice.nodeId) } throws IllegalStateException("peer store closed")

            rig.deliver(alice, rig.broadcastChat(alice, id = "v1", body = "first"))

            assertEquals(1L, rig.drops(DropReason.VERIFY_ERROR))
            assertNull(rig.msgMap["v1"])

            coEvery { rig.peers.find(any()) } answers { rig.peerMap[firstArg()] }
            rig.deliver(alice, rig.broadcastChat(alice, id = "v2", body = "second"))
            assertEquals("second", rig.msgMap["v2"]?.body)
            assertNull("the dropped frame is not delivered late", rig.msgMap["v1"])
        }

    @Test
    fun onCarriedFrameWantsAnAbsentAttachmentBlob() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val env = rig.attachmentChat(alice, id = "a1", attachmentHash = "att1")

            rig.pipeline.onCarriedFrame(env)

            // Passed the have-it gate (has=false) and the budget gate (bytes=0) → pulled, asked of its author first.
            coVerify { rig.blobStore.has("att1") }
            coVerify { rig.blobs.carrierOnlyBlobBytes() }
            coVerify { rig.blobExchange.want("att1", alice.nodeId, null, null, until = null, untilKnown = any()) }

            rig.pipeline.onCarriedFrame(rig.attachmentChat(alice, id = "a9", attachmentHash = "att9"), via = "carrier")
            coVerify { rig.blobExchange.want("att9", alice.nodeId, "carrier", null, until = null, untilKnown = any()) }
        }

    /** #136: the first ask goes to the likeliest holder alone — the author, and the hop the frame came from ranks too. */
    @Test
    fun aDeliveredAttachmentIsWantedWithItsAuthorAndTheHopItCameFrom() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)

            rig.deliver(alice, rig.attachmentChat(alice, id = "r1", attachmentHash = "room-pic", mime = "image/jpeg"), from = "carrier")
            rig.deliver(alice, rig.sealedFileDm(alice, id = "d1", attachmentHash = "dm-doc", fileName = "plan.pdf"), from = "carrier")

            coVerify { rig.blobExchange.want("room-pic", alice.nodeId, "carrier", null, until = null, untilKnown = any()) }
            coVerify {
                rig.blobExchange.want(
                    "dm-doc",
                    alice.nodeId,
                    "carrier",
                    null,
                    until = 5L + ForwardRepository.DEFAULT_TTL_MS,
                    untilKnown = true,
                )
            }
        }

    /**
     * ADR 2026-10.js2p: an attachment declared over the user's Bluetooth download limit is wanted fast-only; one under it,
     * or one declaring no size, plain. A room post declares none, so it is never held.
     */
    @Test
    fun aDeliveredAttachmentOverTheBluetoothLimitIsWantedFastOnlyAndEveryOtherPlain() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            rig.settings.bluetoothDownloadLimitBytes.value = 1_000_000L

            rig.deliver(
                alice,
                rig.sealedFileDm(alice, id = "d1", attachmentHash = "big", fileName = "a.zip", attachmentSize = 2_000_000L),
                from = "c",
            )
            rig.deliver(
                alice,
                rig.sealedFileDm(alice, id = "d2", attachmentHash = "small", fileName = "b.pdf", attachmentSize = 400_000L),
                from = "c",
            )
            rig.deliver(alice, rig.sealedFileDm(alice, id = "d3", attachmentHash = "unsized", fileName = "c.pdf"), from = "c")
            rig.deliver(alice, rig.attachmentChat(alice, id = "r1", attachmentHash = "room-pic", mime = "image/jpeg"), from = "c")

            coVerify(exactly = 0) {
                rig.blobExchange.want("big", any(), any(), any(), false, approved = any(), pull = any(), until = any(), untilKnown = any())
            }
            coVerify { rig.blobExchange.want("big", alice.nodeId, "c", null, true, until = more(0L), untilKnown = any()) }
            // Judged small, so plain — which lifts the fast-only want custody made before the frame was opened.
            coVerify { rig.blobExchange.want("small", alice.nodeId, "c", null, false, until = any(), untilKnown = any()) }
            coVerify { rig.blobExchange.want("unsized", alice.nodeId, "c", null, false, until = any(), untilKnown = any()) }
            coVerify(exactly = 0) {
                rig.blobExchange.want(
                    "room-pic",
                    any(),
                    any(),
                    any(),
                    true,
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                )
            }
        }

    /**
     * A room video (ADR 2026-10.hmfe) declares its size in the post itself, so "Ask before large Bluetooth downloads"
     * holds it like a sealed file — js2p had no size to judge a room post by. Its description lands on the row and its
     * poster is screened at once; a description on a non-video, or an absurd one, is dropped.
     */
    @Test
    fun aRoomVideoDeclaresItsSizeIsHeldAndCarriesItsScreenedPoster() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            rig.settings.bluetoothDownloadLimitBytes.value = 1_000_000L
            val poster = byteArrayOf(9, 8, 7)
            coEvery { rig.imageScreening.isPosterExplicit(poster) } returns true

            fun roomPost(
                id: String,
                hash: String,
                mime: String,
                video: VideoInfo?,
            ) = RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = alice.nodeId,
                sentAt = 5L,
                payload =
                    WireCodec.encodePayload(
                        ChatContent(attachmentHash = hash, attachmentMime = mime, attachmentSize = 3_000_000L, video = video),
                    ),
            )

            rig.deliver(alice, roomPost("r1", "clip", "video/mp4", VideoInfo(30_000L, 480, 854, poster)), from = "c")
            rig.deliver(alice, roomPost("r2", "pic", "image/jpeg", VideoInfo(30_000L, 480, 854, poster)), from = "c")
            rig.deliver(alice, roomPost("r3", "odd", "video/mp4", VideoInfo(30_000L, 0, 854, poster)), from = "c")

            coVerify { rig.blobExchange.want("clip", alice.nodeId, "c", null, true, until = null, untilKnown = any()) }
            val row = checkNotNull(rig.msgMap["r1"])
            assertEquals(3_000_000L, row.attachmentSize)
            assertEquals(VideoInfo(30_000L, 480, 854, poster), row.videoInfo())
            coVerify(exactly = 1) { rig.imageScreening.isPosterExplicit(poster) }
            coVerify(exactly = 1) { rig.messages.markPosterFlagged("r1") }
            assertNull("a photo carries no video", checkNotNull(rig.msgMap["r2"]).videoDurationMs)
            assertNull("an absurd description is dropped", checkNotNull(rig.msgMap["r3"]).videoDurationMs)
        }

    /**
     * A room video whose bytes were held before any row named them was tried as a picture on arrival and got no
     * verdict; once its row lands, it is screened as the video it is (the #132 "both orders" rule).
     */
    @Test
    fun aRoomVideoHeldBeforeItsRowIsScreenedOnceTheRowNamesIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            val clip = byteArrayOf(0, 0, 0, 24)
            coEvery { rig.blobStore.has("early") } returns true
            coEvery { rig.blobs.bytes("early") } returns clip

            rig.deliver(alice, rig.attachmentChat(alice, id = "r9", attachmentHash = "early", mime = "video/mp4"), from = "c")

            coVerify { rig.imageScreening.screenAttachment("early", clip, "video/mp4", isRoom = true) }
        }

    /** A sealed video's description comes from inside the seal; the cleartext shell's room fields are never read. */
    @Test
    fun aSealedVideoTakesItsDescriptionFromTheSealNeverTheShell() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            val header = MessageCrypto.header("v1", alice.nodeId, 5L, rig.self.nodeId)
            val sealed =
                MessageContent(
                    body = "",
                    attachmentHash = "sealed-clip",
                    attachmentMime = "video/mp4",
                    attachmentKey = "a2V5",
                    attachmentName = "video.mp4",
                    attachmentSize = 2_500_000L,
                    video = VideoInfo(20_000L, 854, 480, byteArrayOf(1)),
                )
            val enc = alice.crypto.seal(sealed.encode(), header, mapOf(rig.self.nodeId to rig.self.bundle))!!
            val shell =
                ChatContent(
                    enc = enc,
                    attachmentHash = "sealed-clip",
                    attachmentSize = 9L,
                    video = VideoInfo(1L, 1, 1, byteArrayOf(2)),
                )
            rig.deliver(
                alice,
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "v1",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = rig.self.nodeId,
                    payload = WireCodec.encodePayload(shell),
                ),
                from = "c",
            )
            val row = checkNotNull(rig.msgMap["v1"])
            assertEquals(2_500_000L, row.attachmentSize)
            assertEquals(VideoInfo(20_000L, 854, 480, byteArrayOf(1)), row.videoInfo())
        }

    /**
     * A stranger's row naming a contact's attachment with an inflated size must not hold the contact's fetch: the rows
     * are folded, and one that would fetch it — here the contact's, declaring nothing — fetches it for all.
     */
    @Test
    fun oneRowThatWouldFetchAnAttachmentFetchesItForEveryRowNamingIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            rig.settings.bluetoothDownloadLimitBytes.value = 1_000_000L
            // The contact's thread is accepted: since #282's fold, only rows that would fetch the hash judge it.
            rig.settings.accepted.value = setOf("contact-node")
            rig.msgMap["contact"] =
                MessageEntity(
                    id = "contact",
                    senderId = "contact-node",
                    conversationId = "contact-node",
                    body = "",
                    sentAt = 1L,
                    attachmentHash = "shared",
                )

            val inflated = rig.sealedFileDm(alice, id = "d1", attachmentHash = "shared", fileName = "x.zip", attachmentSize = 9_000_000L)
            rig.deliver(alice, inflated, from = "c")

            coVerify(
                exactly = 0,
            ) { rig.blobExchange.want("shared", any(), any(), any(), true, any(), pull = any(), until = any(), untilKnown = any()) }
            coVerify { rig.blobExchange.want("shared", alice.nodeId, "c", null, false, until = any(), untilKnown = any()) }
        }

    /** A row arriving after the user tapped its attachment comes in tapped, and its want is plain (ADR 2026-10.js2p). */
    @Test
    fun aRowArrivingAfterTheTapInheritsIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            rig.settings.bluetoothDownloadLimitBytes.value = 1_000_000L
            rig.msgMap["first"] =
                MessageEntity(
                    id = "first",
                    senderId = alice.nodeId,
                    conversationId = alice.nodeId,
                    body = "",
                    sentAt = 1L,
                    attachmentHash = "big",
                    attachmentSize = 2_000_000L,
                    attachmentFetchApproved = true,
                )

            rig.deliver(
                alice,
                rig.sealedFileDm(alice, id = "d2", attachmentHash = "big", fileName = "a.zip", attachmentSize = 2_000_000L),
                from = "c",
            )

            assertTrue("the new row comes in tapped", rig.msgMap.getValue("d2").attachmentFetchApproved)
            coVerify(
                exactly = 0,
            ) { rig.blobExchange.want("big", any(), any(), any(), true, any(), pull = any(), until = any(), untilKnown = any()) }
        }

    @Test
    fun withNoBluetoothLimitEveryAttachmentIsWantedPlain() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)

            rig.deliver(
                alice,
                rig.sealedFileDm(alice, id = "d1", attachmentHash = "big", fileName = "a.zip", attachmentSize = 2_000_000L),
                from = "c",
            )

            coVerify(exactly = 0) {
                rig.blobExchange.want("big", any(), any(), any(), true, approved = any(), pull = any(), until = any(), untilKnown = any())
            }
            coVerify { rig.blobExchange.want("big", alice.nodeId, "c", null, false, until = more(0L), untilKnown = any()) }
        }

    @Test
    fun onCarriedFrameLeavesAnUnopenedFrameToUsToDeliveryAndJudgesAStoredOneByItsRows() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.settings.bluetoothDownloadLimitBytes.value = 1_000_000L
            // A contact's DMs: a message request's are held whatever the limit (#282), the request-hold cases' business.
            rig.settings.accepted.value = setOf(alice.nodeId)

            fun dm(
                id: String,
                hash: String,
                to: String,
            ) = rig.attachmentChat(alice, id = id, attachmentHash = hash).let {
                RelayEnvelope(
                    type = it.type,
                    id = it.id,
                    senderId = it.senderId,
                    sentAt = it.sentAt,
                    recipientId = to,
                    payload = it.payload,
                )
            }

            rig.pipeline.onCarriedFrame(dm("d1", "ours-unopened", rig.self.nodeId))
            rig.pipeline.onCarriedFrame(dm("d2", "carols", "carol"))
            rig.pipeline.onCarriedFrame(rig.attachmentChat(alice, id = "r1", attachmentHash = "room-pic"))
            // Not opened yet, its size sealed: left to the delivery right behind, not wanted here at all.
            coVerify(
                exactly = 0,
            ) { rig.blobExchange.want("ours-unopened", any(), any(), any(), any(), any(), pull = any(), until = any(), untilKnown = any()) }
            coVerify { rig.blobExchange.want("carols", alice.nodeId, null, null, false, until = more(0L), untilKnown = any()) }
            coVerify { rig.blobExchange.want("room-pic", alice.nodeId, null, null, false, until = null, untilKnown = any()) }

            // A re-served DM we already stored: no delivery follows, so its row judges it — here, tapped.
            rig.msgMap["d3"] =
                MessageEntity(
                    id = "d3",
                    senderId = alice.nodeId,
                    recipientId = rig.self.nodeId,
                    conversationId = alice.nodeId,
                    body = "",
                    sentAt = 5L,
                    attachmentHash = "ours-tapped",
                    attachmentSize = 2_000_000L,
                    attachmentFetchApproved = true,
                )
            rig.pipeline.onCarriedFrame(dm("d3", "ours-tapped", rig.self.nodeId))
            coVerify { rig.blobExchange.want("ours-tapped", alice.nodeId, null, null, false, until = any(), untilKnown = any()) }

            rig.settings.bluetoothDownloadLimitBytes.value = null
            rig.pipeline.onCarriedFrame(dm("d4", "ours-no-limit", rig.self.nodeId))
            coVerify { rig.blobExchange.want("ours-no-limit", alice.nodeId, null, null, false, until = any(), untilKnown = any()) }
        }

    // --- A message request's attachments wait for its acceptance (#282, RequestHold) ---

    /** Fails if any want of [hash] was made, whatever its arguments. */
    private fun Rig.assertNeverWanted(hash: String) =
        coVerify(exactly = 0) {
            blobExchange.want(
                hash,
                any(),
                any(),
                any(),
                any(),
                any(),
                pull = any(),
                until = any(),
                untilKnown = any(),
                ceiling = any(),
                pushedBy = any(),
            )
        }

    /** A chat frame from [author] naming [hash], to [to] or into [group]: what custody hands [InboundPipeline.onCarriedFrame]. */
    private fun Rig.carried(
        author: Party,
        id: String,
        hash: String,
        to: String? = null,
        group: GroupInfo? = null,
    ) = attachmentChat(author, id = id, attachmentHash = hash).let {
        RelayEnvelope(
            type = it.type,
            id = it.id,
            senderId = it.senderId,
            sentAt = it.sentAt,
            recipientId = to,
            group = group,
            payload = it.payload,
        )
    }

    @Test
    fun aStrangersDmAttachmentIsStoredAndAckedButNeverFetched() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            rig.pin(stranger) // a key and nothing else: their DM is a message request

            rig.deliver(stranger, rig.sealedFileDm(stranger, id = "r1", attachmentHash = "req-file", fileName = "a.zip"), from = "c")

            assertEquals("the row is stored", "req-file", rig.msgMap["r1"]?.attachmentHash)
            assertTrue("and acked", rig.originated.any { it.type == FrameType.RECEIPT })
            assertEquals("its fetch is held, once", 1L, rig.metrics.files().requestHolds)
            rig.assertNeverWanted("req-file")
        }

    @Test
    fun anAcceptedPeersDmAttachmentIsFetchedFromThemAtOnce() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)

            rig.deliver(alice, rig.sealedFileDm(alice, id = "a1", attachmentHash = "acc-file", fileName = "a.zip"), from = "c")

            coVerify { rig.blobExchange.want("acc-file", alice.nodeId, "c", null, false, until = more(0L), untilKnown = any()) }
            assertEquals(0L, rig.metrics.files().requestHolds)
        }

    /**
     * One row that would fetch it fetches it for all, as `BluetoothFetchGate` folds them: a contact's DM naming the same file
     * fetches the stranger's copy too — asked of the contact, whose row releases it, never of the stranger.
     */
    @Test
    fun aRequestsAttachmentAContactAlsoSentIsFetchedFromTheContact() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            val bob = party()
            rig.pin(stranger)
            rig.settings.accepted.value = setOf(bob.nodeId)
            rig.msgMap["b1"] =
                MessageEntity(
                    id = "b1",
                    senderId = bob.nodeId,
                    recipientId = rig.self.nodeId,
                    conversationId = bob.nodeId,
                    body = "",
                    sentAt = 4L,
                    attachmentHash = "shared",
                )

            rig.deliver(stranger, rig.sealedFileDm(stranger, id = "r2", attachmentHash = "shared", fileName = "a.zip"), from = "c")

            coVerify { rig.blobExchange.want("shared", bob.nodeId, "c", null, false, until = any(), untilKnown = any()) }
            coVerify(exactly = 0) {
                rig.blobExchange.want(
                    "shared",
                    stranger.nodeId,
                    any(),
                    any(),
                    any(),
                    any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                )
            }
        }

    /** A stored DM row from [sender] in their own thread naming [hash], for the rig's fetch-row fold. */
    private fun Rig.storedDm(
        id: String,
        sender: String,
        hash: String,
        sentAt: Long,
        approved: Boolean = false,
    ) {
        msgMap[id] =
            MessageEntity(
                id = id,
                senderId = sender,
                recipientId = self.nodeId,
                conversationId = sender,
                body = "",
                sentAt = sentAt,
                attachmentHash = hash,
                attachmentFetchApproved = approved,
            )
    }

    /**
     * #321: a tap approves every row naming the hash (ADR 2026-10.js2p), a held stranger's earlier row included, so that
     * row releases the fetch as well. A second request naming the file is then still asked of the contact, and the fast
     * plane armed toward the contact alone.
     */
    @Test
    fun aRequestsAttachmentIsAskedOfTheContactAfterATapApprovedAnEarlierStrangersRow() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            val bob = party()
            rig.pin(stranger)
            rig.settings.accepted.value = setOf(bob.nodeId)
            rig.storedDm("s1", "earlier-stranger", "shared", sentAt = 1L, approved = true)
            rig.storedDm("b1", bob.nodeId, "shared", sentAt = 4L, approved = true)

            // Handed over by the stranger themselves: they are not the hop the want ranks either.
            val request = rig.sealedFileDm(stranger, id = "r2", attachmentHash = "shared", fileName = "a.zip")
            rig.deliver(stranger, request, from = stranger.nodeId)

            coVerify { rig.blobExchange.want("shared", bob.nodeId, null, null, false, until = any(), untilKnown = true) }
            assertEquals("the fast plane is armed toward the contact alone", listOf(bob.nodeId), rig.transport.bulkArmed.toList())
        }

    /** #321's other half: a blocked sender's earlier row, in a thread accepted before the block, names nobody. */
    @Test
    fun aRequestsAttachmentIsNeverAskedOfABlockedSenderWhoseEarlierRowFetchesIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            val bob = party()
            rig.pin(stranger)
            rig.settings.accepted.value = setOf("mallory", bob.nodeId)
            rig.settings.blocked.value = setOf("mallory")
            rig.storedDm("m1", "mallory", "shared", sentAt = 1L)
            rig.storedDm("b1", bob.nodeId, "shared", sentAt = 4L)
            rig.storedDm("m2", "mallory", "theirs-alone", sentAt = 1L)

            rig.deliver(stranger, rig.sealedFileDm(stranger, id = "r2", attachmentHash = "shared", fileName = "a.zip"), from = "c")
            rig.deliver(stranger, rig.sealedFileDm(stranger, id = "r3", attachmentHash = "theirs-alone", fileName = "b.zip"), from = "c")

            coVerify { rig.blobExchange.want("shared", bob.nodeId, "c", null, false, until = any(), untilKnown = true) }
            // Only the blocked sender's row fetches it: still wanted, of nobody by name, and no link armed for it.
            coVerify { rig.blobExchange.want("theirs-alone", null, "c", null, false, until = any(), untilKnown = true) }
            assertEquals(listOf(bob.nodeId), rig.transport.bulkArmed.toList())
        }

    /**
     * #321 at custody's door, which runs ahead of the delivery: a request's DM to us naming a file a contact's row
     * fetches is wanted of the contact, by the contact's row, never of the stranger whose frame it is.
     */
    @Test
    fun onCarriedFrameAsksTheContactForARequestsFrameAContactsRowFetches() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            val bob = party()
            rig.settings.accepted.value = setOf(bob.nodeId)
            rig.storedDm("b1", bob.nodeId, "shared", sentAt = 4L)
            rig.storedDm("b2", bob.nodeId, "relayed", sentAt = 4L)

            // One handed over by the stranger, who is then not the hop to rank either; one through a carrier, who is.
            rig.pipeline.onCarriedFrame(rig.carried(stranger, "d1", "shared", to = rig.self.nodeId), via = stranger.nodeId)
            rig.pipeline.onCarriedFrame(rig.carried(stranger, "d2", "relayed", to = rig.self.nodeId), via = "c")

            // By the contact's row (sent at 4), not the window of the stranger's own frame.
            val contactsWindow = 4L + ForwardRepository.DEFAULT_TTL_MS
            coVerify { rig.blobExchange.want("shared", bob.nodeId, null, null, false, until = contactsWindow, untilKnown = false) }
            coVerify { rig.blobExchange.want("relayed", bob.nodeId, "c", null, false, until = contactsWindow, untilKnown = false) }
            assertEquals("the request's own frames are not what held them", 0L, rig.metrics.files().requestHolds)
            coVerify(exactly = 0) {
                rig.blobExchange.want(
                    any(),
                    stranger.nodeId,
                    any(),
                    any(),
                    any(),
                    any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                    ceiling = any(),
                    pushedBy = any(),
                )
            }
        }

    @Test
    fun aRequestsAttachmentAlreadyHeldIsStillDescribed() =
        runTest {
            // Bytes already here (carried, or off a spool first) cost nothing more: the row is described as any other.
            val rig = Rig(backgroundScope)
            val stranger = party()
            rig.pin(stranger)
            val note = adts(frames = 216)
            val seal = AttachmentCrypto.seal(note)
            coEvery { rig.blobStore.has("req-note") } returns true
            coEvery { rig.blobs.bytes("req-note") } returns seal.blob
            coEvery { rig.messages.voiceMetaWanted("req-note") } returns true

            rig.deliver(stranger, rig.sealedVoiceDm(stranger, id = "r3", attachmentHash = "req-note", key = seal.key))

            coVerify(exactly = 1) { rig.messages.setVoiceMeta("req-note", VoiceAudio.durationMs(note)!!, null) }
            rig.assertNeverWanted("req-note")
        }

    /**
     * Custody runs ahead of the delivery: a stranger's DM to us is custodied before it is opened, and its attachment is not
     * wanted there either, while the same stranger's DM we carry for somebody else is the carrier's, wanted as before.
     */
    @Test
    fun onCarriedFrameHoldsAStrangersDmToUsAndWantsOneItCarriesForSomebodyElse() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()

            rig.pipeline.onCarriedFrame(rig.carried(stranger, "d1", "for-us", to = rig.self.nodeId))
            rig.pipeline.onCarriedFrame(rig.carried(stranger, "d2", "for-carol", to = "carol"))

            coVerify { rig.blobExchange.want("for-carol", stranger.nodeId, null, null, false, until = more(0L), untilKnown = any()) }
            rig.assertNeverWanted("for-us")
            assertEquals(1L, rig.metrics.files().requestHolds)
        }

    /**
     * A group frame to us counts its own sender as one of the group's senders (#282): a contact's new group is pulled at
     * once, as its delivery right behind will judge it; a stranger's waits.
     */
    @Test
    fun onCarriedFrameWantsAContactsGroupAttachmentAndHoldsAStrangers() =
        runTest {
            val rig = Rig(backgroundScope)
            val bob = party()
            val stranger = party()
            rig.settings.accepted.value = setOf(bob.nodeId)
            val bobs = rig.group(members = listOf(rig.self.nodeId, bob.nodeId), createdBy = bob.nodeId)
            val strangers = rig.group(members = listOf(rig.self.nodeId, stranger.nodeId), createdBy = stranger.nodeId)

            rig.pipeline.onCarriedFrame(rig.carried(stranger, "g2", "strangers-pic", group = strangers))
            rig.pipeline.onCarriedFrame(rig.carried(bob, "g1", "bobs-pic", group = bobs))

            coVerify { rig.blobExchange.want("bobs-pic", bob.nodeId, null, null, false, until = null, untilKnown = any()) }
            rig.assertNeverWanted("strangers-pic")
        }

    /**
     * #282's B1: the bytes only a request's rows name are carrier bytes, counted against the carrier budget, so a stranger
     * cannot pair request rows with carried frames naming the same hashes to have us pull them all outside it.
     */
    @Test
    fun aRequestsBytesCountAgainstTheCarrierBudget() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            coEvery { rig.blobs.carrierOnlyBlobBytes() } returns CARRIER_BLOB_BUDGET_BYTES - 10
            coEvery { rig.messages.distinctConversations() } returns listOf(stranger.nodeId)
            coEvery { rig.blobs.requestOnlyBlobs(listOf(stranger.nodeId), any()) } returns
                listOf(RequestOnlyBlob("held", 20, carried = true))

            rig.pipeline.onCarriedFrame(rig.carried(stranger, "d1", "over-budget", to = "carol"))
            rig.assertNeverWanted("over-budget")

            coEvery { rig.blobs.requestOnlyBlobs(any(), any()) } returns emptyList()
            rig.pipeline.onCarriedFrame(rig.carried(stranger, "d2", "under-budget", to = "carol"))
            coVerify { rig.blobExchange.want("under-budget", stranger.nodeId, null, null, false, until = more(0L), untilKnown = any()) }
        }

    /** #282's B2: a stranger who lists us only as departed still addresses the group frame to us, and it is held. */
    @Test
    fun onCarriedFrameHoldsAStrangersGroupFrameListingUsOnlyAsDeparted() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            val group = rig.group(members = listOf(stranger.nodeId), createdBy = stranger.nodeId, departed = listOf(rig.self.nodeId))

            rig.pipeline.onCarriedFrame(rig.carried(stranger, "g1", "departed-pic", group = group))

            assertEquals(1L, rig.metrics.files().requestHolds)
            rig.assertNeverWanted("departed-pic")
        }

    /**
     * #282's B3: a stranger's group that names a third member is carried for that member — who may know the stranger and
     * want the picture through us — so our custody pull follows the carrier rules; our own row of it stays held.
     */
    @Test
    fun onCarriedFramePullsAStrangersGroupPictureNamingAThirdMemberAsTheirCarrier() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            val group = rig.group(members = listOf(rig.self.nodeId, stranger.nodeId, "mira"), createdBy = stranger.nodeId)

            rig.pipeline.onCarriedFrame(rig.carried(stranger, "g1", "third-pic", group = group))

            coVerify { rig.blobExchange.want("third-pic", stranger.nodeId, null, null, false, until = null, untilKnown = any()) }
            assertEquals(0L, rig.metrics.files().requestHolds)
        }

    /**
     * #282's round 3: with a Bluetooth limit set, the same third-party group frame is still the carrier's pull — never left to
     * a delivery that holds our own row of it, which would leave the third member waiting on our tick.
     */
    @Test
    fun onCarriedFramePullsAThirdMembersPictureAsACarrierUnderABluetoothLimit() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            rig.settings.bluetoothDownloadLimitBytes.value = 1_000_000L
            val group = rig.group(members = listOf(rig.self.nodeId, stranger.nodeId, "mira"), createdBy = stranger.nodeId)

            rig.pipeline.onCarriedFrame(rig.carried(stranger, "g1", "third-pic", group = group))

            coVerify { rig.blobExchange.want("third-pic", stranger.nodeId, null, null, false, until = null, untilKnown = any()) }
        }

    /**
     * #282's N1: an accepted row is judged with the other rows that would fetch the hash, never a held request's. A
     * stranger's group row naming the same file would otherwise strip the contact's DM of its pull-through deadline.
     */
    @Test
    fun anAcceptedDmsDeadlineIgnoresAHeldRequestsRowNamingTheSameFile() =
        runTest {
            val rig = Rig(backgroundScope)
            val bob = party()
            rig.pin(bob)
            rig.settings.accepted.value = setOf(bob.nodeId)
            rig.msgMap["s1"] =
                MessageEntity(
                    id = "s1",
                    senderId = "stranger",
                    conversationId = "g-request",
                    body = "",
                    sentAt = 3L,
                    attachmentHash = "shared",
                )

            rig.deliver(bob, rig.sealedFileDm(bob, id = "b1", attachmentHash = "shared", fileName = "a.zip"), from = "c")

            coVerify {
                rig.blobExchange.want(
                    "shared",
                    bob.nodeId,
                    "c",
                    null,
                    false,
                    until = 5L + ForwardRepository.DEFAULT_TTL_MS,
                    untilKnown = any(),
                )
            }
        }

    /**
     * #321: the tap's approval reaches a held request's row too, so it releases the fetch — and still moves no deadline: a
     * contact's DM delivered after the tap is pulled through by its own custody window, not left without one by the
     * request's group row.
     */
    @Test
    fun anAcceptedDmsDeadlineIgnoresARequestsRowATapApproved() =
        runTest {
            val rig = Rig(backgroundScope)
            val bob = party()
            rig.pin(bob)
            rig.settings.accepted.value = setOf(bob.nodeId)
            rig.msgMap["s1"] =
                MessageEntity(
                    id = "s1",
                    senderId = "stranger",
                    conversationId = "g-request",
                    body = "",
                    sentAt = 3L,
                    attachmentHash = "shared",
                    attachmentFetchApproved = true,
                )

            rig.deliver(bob, rig.sealedFileDm(bob, id = "b1", attachmentHash = "shared", fileName = "a.zip"), from = "c")

            coVerify {
                rig.blobExchange.want(
                    "shared",
                    bob.nodeId,
                    "c",
                    null,
                    false,
                    until = 5L + ForwardRepository.DEFAULT_TTL_MS,
                    untilKnown = any(),
                )
            }
        }

    @Test
    fun aStrangersGroupPhotoIsHeldUntilTheGroupIsAcceptedThenPulledUnderTheFaceCeiling() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            rig.pin(stranger)
            val group =
                rig.group(
                    members = listOf(rig.self.nodeId, stranger.nodeId),
                    createdBy = stranger.nodeId,
                    photoHash = "their-photo",
                    photoUpdatedAt = 100L,
                )

            rig.deliver(stranger, rig.groupUpdate(stranger, group))
            assertEquals("decided all the same", "their-photo", rig.groupMap[group.id]?.photoHash)
            assertEquals("its pull is held", 1L, rig.metrics.files().requestHolds)
            rig.assertNeverWanted("their-photo")

            rig.settings.accepted.value = setOf(group.id)
            rig.deliver(stranger, rig.groupUpdate(stranger, group, sentAt = 8L))
            coVerify(exactly = 1) {
                rig.blobExchange.want(
                    "their-photo",
                    stranger.nodeId,
                    null,
                    null,
                    until = null,
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                )
            }
        }

    /**
     * ADR 2026-10.hmfe: custody runs ahead of delivery, so a room post's carried want comes first. Its size is in the
     * clear, so it is judged there as its row will be — a plain want would ask a Bluetooth holder before the delivery's
     * fast-only want could hold it. Folded with the rows: a tapped hash or a row declaring nothing fetches it plain.
     */
    @Test
    fun onCarriedFrameJudgesARoomPostByTheSizeItDeclares() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.settings.bluetoothDownloadLimitBytes.value = 1_000_000L

            fun roomPost(
                id: String,
                hash: String,
                size: Long?,
            ) = RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = alice.nodeId,
                sentAt = 5L,
                payload = WireCodec.encodePayload(ChatContent(attachmentHash = hash, attachmentMime = "video/mp4", attachmentSize = size)),
            )

            rig.pipeline.onCarriedFrame(roomPost("r1", "big-clip", 3_000_000L), via = "c")
            rig.pipeline.onCarriedFrame(roomPost("r2", "small-clip", 400_000L), via = "c")
            rig.pipeline.onCarriedFrame(roomPost("r3", "undeclared", null), via = "c")
            coVerify { rig.blobExchange.want("big-clip", alice.nodeId, "c", null, true, until = null, untilKnown = any()) }
            coVerify(exactly = 0) {
                rig.blobExchange.want(
                    "big-clip",
                    any(),
                    any(),
                    any(),
                    false,
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                )
            }
            coVerify { rig.blobExchange.want("small-clip", alice.nodeId, "c", null, false, until = null, untilKnown = any()) }
            coVerify { rig.blobExchange.want("undeclared", alice.nodeId, "c", null, false, until = null, untilKnown = any()) }

            // The user already tapped the hash on another row: the post comes in tapped, and its fetch is plain.
            rig.msgMap["r0"] =
                MessageEntity(
                    id = "r0",
                    senderId = alice.nodeId,
                    conversationId = Conversations.NEARBY,
                    body = "",
                    sentAt = 4L,
                    attachmentHash = "tapped-clip",
                    attachmentSize = 3_000_000L,
                    attachmentFetchApproved = true,
                )
            rig.pipeline.onCarriedFrame(roomPost("r4", "tapped-clip", 3_000_000L), via = "c")
            coVerify { rig.blobExchange.want("tapped-clip", alice.nodeId, "c", null, false, until = null, untilKnown = any()) }

            rig.settings.bluetoothDownloadLimitBytes.value = null // "Never ask"
            rig.pipeline.onCarriedFrame(roomPost("r5", "never-clip", 3_000_000L), via = "c")
            coVerify { rig.blobExchange.want("never-clip", alice.nodeId, "c", null, false, until = null, untilKnown = any()) }
        }

    /** ADR 2026-10.g24x: a DM's linked recipient is fetching its picture now, so a carrier holds its own pull back. */
    @Test
    fun onCarriedFrameHoldsBackTheAttachmentOfADmWhoseRecipientIsLinked() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = FakeLoopTransport("bob")

            fun dm(
                id: String,
                hash: String,
                to: String,
            ) = rig.attachmentChat(alice, id = id, attachmentHash = hash).let {
                RelayEnvelope(
                    type = it.type,
                    id = it.id,
                    senderId = it.senderId,
                    sentAt = it.sentAt,
                    recipientId = to,
                    payload = it.payload,
                )
            }

            rig.transport.connect(bob)
            rig.pipeline.onCarriedFrame(dm("d1", "for-linked-bob", "bob"))
            rig.pipeline.onCarriedFrame(dm("d2", "for-absent-carol", "carol"))
            rig.pipeline.onCarriedFrame(rig.attachmentChat(alice, id = "r1", attachmentHash = "room-pic"))

            coVerify(exactly = 0) {
                rig.blobExchange.want(
                    "for-linked-bob",
                    any(),
                    any(),
                    any(),
                    fastOnly = any(),
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                )
            }
            coVerify {
                rig.blobExchange.want(
                    "for-absent-carol",
                    alice.nodeId,
                    null,
                    null,
                    until = 5L + ForwardRepository.DEFAULT_TTL_MS,
                    untilKnown = false,
                )
            }
            coVerify { rig.blobExchange.want("room-pic", alice.nodeId, null, null, until = null, untilKnown = any()) }

            rig.transport.disconnect(bob)
            rig.pipeline.onCarriedFrame(dm("d3", "for-gone-bob", "bob"))
            coVerify { rig.blobExchange.want("for-gone-bob", alice.nodeId, null, null, until = any(), untilKnown = any()) }
        }

    @Test
    fun onCarriedFrameSkipsABlobWeAlreadyHold() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            coEvery { rig.blobStore.has("att2") } returns true
            val env = rig.attachmentChat(alice, id = "a2", attachmentHash = "att2")

            rig.pipeline.onCarriedFrame(env)

            // Short-circuited at has()==true, so the budget was never consulted.
            coVerify(exactly = 0) { rig.blobs.carrierOnlyBlobBytes() }
        }

    @Test
    fun onCarriedFrameSkipsAChatWithNoAttachment() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val env = rig.broadcastChat(alice, id = "a3", body = "text only")

            rig.pipeline.onCarriedFrame(env)

            coVerify(exactly = 0) { rig.blobStore.has(any()) }
        }

    @Test
    fun onCarriedFrameSkipsWhenOverTheCarrierBudget() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            coEvery { rig.blobs.carrierOnlyBlobBytes() } returns Long.MAX_VALUE
            val env = rig.attachmentChat(alice, id = "a4", attachmentHash = "att4")

            rig.pipeline.onCarriedFrame(env)

            // Reached the budget gate (proving has()==false was passed) and bailed there.
            coVerify { rig.blobs.carrierOnlyBlobBytes() }
        }

    @Test
    fun aBroadcastChatNotifiesOnTheNearbyChannel() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            rig.deliver(alice, rig.broadcastChat(alice, id = "b1", body = "hello room"))

            assertEquals("hello room", rig.msgMap["b1"]?.body)
            coVerify { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aFlaggedMessageNotifiesAsHiddenOnlyWhileContentFilteringIsOn() =
        runTest {
            // A DM is no longer screened on the way out (ADR 2026-10.9rh6), and a notification has no tap to
            // reveal: while filtering is on, the shade says only what the collapsed thread says.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            val bodies = mutableListOf<String>()
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { bodies += firstArg<NotifMessage>().body }
            rig.flagText = true

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "x1", body = "something vile"))
            rig.settings.contentFilteringEnabled.value = false
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "x2", body = "something vile"))

            assertEquals(listOf("Message hidden", "something vile"), bodies)
            assertEquals("the row keeps the words either way", "something vile", rig.msgMap["x1"]?.body)
            assertEquals(MessageEntity.MODERATION_TEXT_FLAGGED, rig.msgMap["x1"]?.moderation)
        }

    @Test
    fun aReplyWhoseOriginalIsHeldShowsTheOriginalsWordsNotTheSenders() =
        runTest {
            // ADR 2026-10.gpa3: a quote is the sender's claim. Held, the original is the authority.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)

            rig.deliver(alice, rig.broadcastChat(alice, id = "o1", body = "Meet at the trailhead"))
            rig.deliver(
                bob,
                rig.broadcastChat(bob, id = "r1", body = "lol", replyTo = ReplyRef("o1", alice.nodeId, "Alice", "I hate you all")),
            )

            val reply = rig.msgMap.getValue("r1")
            assertEquals(MessageEntity.REPLY_VERIFIED, reply.replyCheck)
            assertEquals("Meet at the trailhead", reply.replyToSnippet)
            assertFalse(reply.replyToFlagged)
        }

    @Test
    fun aReplyAheadOfItsOriginalIsScreenedThenRebuiltWhenTheOriginalLands() =
        runTest {
            // Custody serves newest-first, so the reply often lands first: its snippet is all the bubble has, and it
            // is screened like a body. Once the original lands the quote is rebuilt and judged on the real words.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            rig.flagWhen = { it == "something vile" }

            rig.deliver(
                bob,
                rig.broadcastChat(bob, id = "r1", body = "lol", replyTo = ReplyRef("o1", alice.nodeId, "Alice", "something vile")),
            )
            val early = rig.msgMap.getValue("r1")
            assertEquals(MessageEntity.REPLY_UNCHECKED, early.replyCheck)
            assertTrue("the unverified words were screened", early.replyToFlagged)
            assertEquals(MessageEntity.MODERATION_NONE, early.moderation)

            rig.deliver(alice, rig.broadcastChat(alice, id = "o1", body = "Meet at the trailhead"))

            val settled = rig.msgMap.getValue("r1")
            assertEquals(MessageEntity.REPLY_VERIFIED, settled.replyCheck)
            assertEquals("Meet at the trailhead", settled.replyToSnippet)
            assertFalse("judged on the original's own words now", settled.replyToFlagged)
        }

    @Test
    fun aQuoteNamingTheWrongAuthorIsAMismatchAndKeepsNothingOfTheClaim() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val carol = party()
            rig.pin(alice)
            rig.pin(bob)

            rig.deliver(alice, rig.broadcastChat(alice, id = "o1", body = "Meet at the trailhead"))
            rig.deliver(
                bob,
                rig.broadcastChat(bob, id = "r1", body = "lol", replyTo = ReplyRef("o1", carol.nodeId, "Carol", "words Carol never said")),
            )

            val reply = rig.msgMap.getValue("r1")
            assertEquals(MessageEntity.REPLY_MISMATCH, reply.replyCheck)
            assertEquals("", reply.replyToSnippet)
        }

    @Test
    fun aReplyToAFlaggedMessageNotifiesAsHiddenWhileContentFilteringIsOn() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            val bodies = mutableListOf<String>()
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { bodies += firstArg<NotifMessage>().body }
            rig.flagWhen = { it == "something vile" }

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "x1", body = "something vile"))
            rig.deliver(
                alice,
                rig.dmChat(alice, rig.self, id = "x2", body = "and I meant it", replyTo = ReplyRef("x1", alice.nodeId, "Alice", "")),
            )

            assertEquals(listOf("Message hidden", "Message hidden"), bodies)
            val reply = rig.msgMap.getValue("x2")
            assertEquals("its own words were not flagged", MessageEntity.MODERATION_NONE, reply.moderation)
            assertTrue(reply.replyToFlagged)
            // The quote keeps the original's words for a reader who turns filtering off.
            assertEquals("something vile", reply.replyToSnippet)
        }

    @Test
    fun aQuoteThatCannotNameAnOriginalIsDroppedAndAnOversizedOneIsCut() =
        runTest {
            val rig = Rig(backgroundScope)
            val bob = party()
            rig.pin(bob)

            rig.deliver(bob, rig.broadcastChat(bob, id = "r1", body = "lol", replyTo = ReplyRef("", "someone", "Alice", "words")))
            rig.deliver(
                bob,
                rig.broadcastChat(bob, id = "r2", body = "lol", replyTo = ReplyRef("o9", "someone", "A".repeat(500), "w".repeat(5_000))),
            )

            assertNull(rig.msgMap.getValue("r1").replyToId)
            val cut = rig.msgMap.getValue("r2")
            assertEquals(REPLY_SNIPPET_MAX, cut.replyToSnippet!!.length)
            assertEquals(TextLimits.DISPLAY_NAME, cut.replyToAuthor!!.length)
        }

    @Test
    fun anAttachmentOnlyMessageNotifiesWithAPlaceholderForItsKind() =
        runTest {
            // An attachment-only message has a blank body, and a blank body is one the notifier drops — so the
            // pipeline draws a placeholder from what it knows: the sealed file name first, else the kind by
            // mime. Get the fork wrong and every voice note on the lock screen reads as a photo.
            val rig = Rig(backgroundScope)
            val alice = party()
            // Pinned and verified: a contact, so her DMs notify rather than land as a silent request.
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            val bodies = mutableListOf<String>()
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { bodies += firstArg<NotifMessage>().body }

            rig.deliver(alice, rig.attachmentChat(alice, id = "p1", attachmentHash = "photo", mime = "image/jpeg"))
            rig.deliver(alice, rig.sealedVoiceDm(alice, id = "v1", attachmentHash = "note"))
            rig.deliver(alice, rig.attachmentChat(alice, id = "l1", attachmentHash = "card", mime = LinkPreviewBlob.MIME))
            rig.deliver(alice, rig.attachmentChat(alice, id = "u1", attachmentHash = "unknown", mime = null))
            rig.deliver(alice, rig.attachmentChat(alice, id = "g1", attachmentHash = "gif", mime = "image/gif"))
            rig.deliver(alice, rig.sealedFileDm(alice, id = "f1", attachmentHash = "doc", fileName = "budget.xlsx"))
            rig.deliver(
                alice,
                rig.sealedFileDm(alice, id = "f2", attachmentHash = "doc2", fileName = "with a caption", body = "here it is"),
            )

            assertEquals(
                listOf("📷 Photo", "🎤 Voice message", "🔗 Link", "📷 Photo", "🎞️ GIF", "📎 budget.xlsx", "here it is"),
                bodies,
            )
        }

    @Test
    fun aPulledVoiceNoteIsDescribedOnArrivalAndTheRowLearnsItsDuration() =
        runTest {
            // The receiving half of the voice-note symmetry: nothing about the duration rides the wire, so
            // the bytes are read the moment the blob lands, and only for a blob a row calls audio. (The
            // waveform needs the platform decoder, which the host has not got; the duration is header
            // arithmetic and is what this pins.)
            val rig = Rig(backgroundScope)
            val note = adts(frames = 216)
            coEvery { rig.messages.attachmentMimeForHash("note") } returns VoiceAudio.MIME
            coEvery { rig.messages.attachmentKeyForHash("note") } returns null
            coEvery { rig.messages.voiceMetaWanted("note") } returns true
            coEvery { rig.blobs.bytes("note") } returns note
            coEvery { rig.messages.attachmentMimeForHash("photo") } returns "image/jpeg"
            coEvery { rig.messages.voiceMetaWanted("photo") } returns true
            coEvery { rig.blobs.bytes("photo") } returns note

            rig.pipeline.onObtained("note")
            rig.pipeline.onObtained("photo")
            rig.pipeline.onObtained("nobody-claims-this")

            coVerify(exactly = 1) { rig.messages.setVoiceMeta("note", VoiceAudio.durationMs(note)!!, null) }
            coVerify(exactly = 0) { rig.messages.setVoiceMeta("photo", any(), any()) }
            coVerify(exactly = 0) { rig.messages.setVoiceMeta("nobody-claims-this", any(), any()) }
        }

    @Test
    fun aRoomVoiceNoteWhoseBytesLandedFirstIsNeverDescribed() =
        runTest {
            // A room post that is only a voice note keeps no row at all (RoomAttachments), so even bytes already held
            // (#132's order) are never described or drawn: no row calls them audio.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            coEvery { rig.blobStore.has("room-note") } returns true
            coEvery { rig.blobs.bytes("room-note") } returns adts(frames = 216)
            coEvery { rig.messages.voiceMetaWanted("room-note") } returns true

            rig.deliver(alice, rig.attachmentChat(alice, id = "v1", attachmentHash = "room-note", mime = VoiceAudio.MIME))

            assertNull(rig.msgMap["v1"])
            coVerify(exactly = 0) { rig.messages.voiceMetaWanted(any()) }
            coVerify(exactly = 0) { rig.messages.setVoiceMeta(any(), any(), any()) }
        }

    @Test
    fun aSealedVoiceNoteWhoseCiphertextLandedFirstIsOpenedWithTheFramesKey() =
        runTest {
            // The likeliest route into #132: a DM parked for its sender's key while custody pulled its ciphertext.
            // The key rides only inside the seal, so the delivery describes it with the frame's own key.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val note = adts(frames = 216)
            val seal = AttachmentCrypto.seal(note)
            coEvery { rig.blobStore.has("dm-note") } returns true
            coEvery { rig.blobs.bytes("dm-note") } returns seal.blob
            coEvery { rig.messages.voiceMetaWanted("dm-note") } returns true
            val header = MessageCrypto.header("v2", alice.nodeId, 5L, rig.self.nodeId)
            val sealed =
                MessageContent(body = "", attachmentHash = "dm-note", attachmentMime = VoiceAudio.MIME, attachmentKey = b64(seal.key))
            val enc = alice.crypto.seal(sealed.encode(), header, mapOf(rig.self.nodeId to rig.self.bundle))!!
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "v2",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = rig.self.nodeId,
                    payload = WireCodec.encodePayload(ChatContent(enc = enc, attachmentHash = "dm-note")),
                )

            rig.deliver(alice, env)

            coVerify(exactly = 1) { rig.messages.setVoiceMeta("dm-note", VoiceAudio.durationMs(note)!!, null) }
        }

    @Test
    fun aReservedVoiceNoteAlreadyDescribedIsNotDecodedAgain() =
        runTest {
            // A held blob meets its row again on every re-serve of the frame. Once each row has its duration, the
            // audio is not read again: on a phone the description is a full decode.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val seal = AttachmentCrypto.seal(adts(frames = 216))
            coEvery { rig.blobStore.has("dm-note") } returns true
            coEvery { rig.blobs.bytes("dm-note") } returns seal.blob
            coEvery { rig.messages.voiceMetaWanted("dm-note") } returns false

            rig.deliver(alice, rig.sealedVoiceDm(alice, id = "v3", attachmentHash = "dm-note", key = seal.key))

            coVerify { rig.messages.voiceMetaWanted("dm-note") }
            coVerify(exactly = 0) { rig.messages.setVoiceMeta(any(), any(), any()) }
        }

    @Test
    fun aPulledAnimatedImageMarksItsRowsAndAStillOneDoesNot() =
        runTest {
            // The recipient's half of the "GIF" label: a picked GIF travels as an animated WebP under the MIME a
            // still sticker has, so the frames are counted the moment the blob lands — and only for a MIME
            // whose container can animate.
            val rig = Rig(backgroundScope)
            val animated =
                "RIFF".toByteArray() + ByteArray(4) + "WEBPVP8X".toByteArray() + byteArrayOf(10, 0, 0, 0, 0x02, 0, 0, 0)
            val still = animated.copyOf().also { it[20] = 0x10 } // alpha only: a transparent sticker
            coEvery { rig.messages.attachmentMimeForHash("gif") } returns "image/webp"
            coEvery { rig.messages.attachmentKeyForHash("gif") } returns null
            coEvery { rig.blobs.bytes("gif") } returns animated
            coEvery { rig.messages.attachmentMimeForHash("sticker") } returns "image/webp"
            coEvery { rig.messages.attachmentKeyForHash("sticker") } returns null
            coEvery { rig.blobs.bytes("sticker") } returns still
            // Animated bytes under a MIME that cannot animate are never looked at.
            coEvery { rig.messages.attachmentMimeForHash("jpeg") } returns "image/jpeg"
            coEvery { rig.blobs.bytes("jpeg") } returns animated

            rig.pipeline.onObtained("gif")
            rig.pipeline.onObtained("sticker")
            rig.pipeline.onObtained("jpeg")
            rig.pipeline.onObtained("nobody-claims-this")

            coVerify(exactly = 1) { rig.messages.markAttachmentAnimated("gif") }
            coVerify(exactly = 0) { rig.messages.markAttachmentAnimated("sticker") }
            coVerify(exactly = 0) { rig.messages.markAttachmentAnimated("jpeg") }
            coVerify(exactly = 0) { rig.messages.markAttachmentAnimated("nobody-claims-this") }
        }

    @Test
    fun aPulledStickerMarksItsRowsOnceOpenedAndAPhotoDoesNot() =
        runTest {
            // The recipient's half of a sticker's bubble-less look (ADR 2026-11.rk6d): read off the landed bytes, after
            // the seal is opened, from the same header the sender read at ingest.
            val rig = Rig(backgroundScope)

            fun vp8x(
                flags: Int,
                edge: Int,
            ): ByteArray {
                val less = edge - 1
                val size = byteArrayOf((less and 0xFF).toByte(), (less shr 8).toByte(), 0)
                return "RIFF".toByteArray() + ByteArray(4) + "WEBPVP8X".toByteArray() + byteArrayOf(10, 0, 0, 0, flags.toByte(), 0, 0, 0) +
                    size + size
            }
            val sealed = AttachmentCrypto.seal(vp8x(flags = 0x10, edge = 512))
            coEvery { rig.messages.attachmentMimeForHash("dm-sticker") } returns "image/webp"
            coEvery { rig.messages.attachmentKeyForHash("dm-sticker") } returns b64(sealed.key)
            coEvery { rig.blobs.bytes("dm-sticker") } returns sealed.blob
            // Transparent, but a photo's size: a cut-out drawn as the picture it is.
            coEvery { rig.messages.attachmentMimeForHash("cut-out") } returns "image/webp"
            coEvery { rig.messages.attachmentKeyForHash("cut-out") } returns null
            coEvery { rig.blobs.bytes("cut-out") } returns vp8x(flags = 0x10, edge = 1280)
            // Opaque: a GIF made a WebP.
            coEvery { rig.messages.attachmentMimeForHash("opaque") } returns "image/webp"
            coEvery { rig.messages.attachmentKeyForHash("opaque") } returns null
            coEvery { rig.blobs.bytes("opaque") } returns vp8x(flags = 0x02, edge = 480)

            rig.pipeline.onObtained("dm-sticker")
            rig.pipeline.onObtained("cut-out")
            rig.pipeline.onObtained("opaque")

            coVerify(exactly = 1) { rig.messages.markAttachmentSticker("dm-sticker") }
            coVerify(exactly = 0) { rig.messages.markAttachmentSticker("cut-out") }
            coVerify(exactly = 0) { rig.messages.markAttachmentSticker("opaque") }
            coVerify(exactly = 1) { rig.messages.markAttachmentAnimated("opaque") }
        }

    @Test
    fun aPulledSealedAttachmentLearnsItsPlaintextNameAndARowlessOneDoesNot() =
        runTest {
            // What a later forward of the file finds it by (ADR 2026-10.mptm): its plaintext's own hash, recorded the
            // moment the bytes and the key are both here. A carrier's blob has no row, so nothing is opened for it.
            val rig = Rig(backgroundScope)
            val plain = "the photo itself".toByteArray()
            val seal = AttachmentCrypto.seal(plain)
            coEvery { rig.messages.attachmentKeyWantingPlain("ct") } returns b64(seal.key)
            coEvery { rig.blobs.bytes("ct") } returns seal.blob
            coEvery { rig.messages.attachmentKeyWantingPlain("carried") } returns null

            rig.pipeline.onObtained("ct")
            rig.pipeline.onObtained("carried")

            coVerify(exactly = 1) { rig.messages.setAttachmentPlainHash("ct", sha256Hex(plain)) }
            coVerify(exactly = 0) { rig.messages.setAttachmentPlainHash("carried", any()) }
        }

    @Test
    fun aKeylessForwardOfARoomPictureWeHoldIsShownWithNothingPulled() =
        runTest {
            // A DM forwarding a room picture names it by the room's own key-less hash (ADR 2026-10.mptm). Holding the
            // post already, the recipient pulls nothing, and the row carries no key, so every reader treats the
            // stored bytes as the plaintext they are. The row also learns its plaintext name if it is a sealed one.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            coEvery { rig.blobStore.has("room-hash") } returns true
            val header = MessageCrypto.header("fw1", alice.nodeId, 5L, rig.self.nodeId)
            val sealed = MessageContent(body = "", attachmentHash = "room-hash", attachmentMime = "image/jpeg")
            val enc = alice.crypto.seal(sealed.encode(), header, mapOf(rig.self.nodeId to rig.self.bundle))!!
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "fw1",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = rig.self.nodeId,
                    payload = WireCodec.encodePayload(ChatContent(enc = enc, attachmentHash = "room-hash")),
                )

            rig.deliver(alice, env)

            val row = rig.msgMap.getValue("fw1")
            assertEquals("room-hash", row.attachmentHash)
            assertEquals("image/jpeg", row.attachmentMime)
            assertNull(row.attachmentKey)
            coVerify(exactly = 0) {
                rig.blobExchange.want(
                    "room-hash",
                    any(),
                    any(),
                    any(),
                    fastOnly = any(),
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                )
            } // held already: nothing asked of the mesh
            coVerify { rig.messages.attachmentKeyWantingPlain("room-hash") }
        }

    /** A notification names its sender by the collision-aware label when another pinned peer shares the name (ADR 058). */
    @Test
    fun aNotificationFromOneOfTwoSameNamedPeersCarriesTheAlias() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alice2 = party()
            rig.pin(alice)
            rig.pin(alice2)
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(name = "Alice")
            rig.peerMap[alice2.nodeId] = rig.peerMap.getValue(alice2.nodeId).copy(name = "alice")
            val posted = slot<NotifMessage>()

            rig.deliver(alice, rig.broadcastChat(alice, id = "b1", body = "hello room"))

            coVerify { rig.notifier.notify(capture(posted), any(), any(), any(), any()) }
            assertEquals("Alice (${Alias.aliasFor(alice.nodeId)})", posted.captured.senderName)
        }

    @Test
    fun aMessageThatMentionsUsNotifiesOnTheMentionsChannel() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            rig.deliver(alice, rig.mentionChat(alice, id = "b2", body = "hey @me", mentionOf = rig.self))

            coVerify { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    /** `@everyone` (ADR 2026-10.6h2g) is seven ordinary entries: the receiver notifies on the node-id match, once. */
    @Test
    fun aGroupMessageCarryingSevenEveryoneEntriesNotifiesOnceOnTheMentionsChannel() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val others = (1..6).map { "other$it" }
            val members = listOf(alice.nodeId, rig.self.nodeId) + others
            val group = rig.group(members = members, createdBy = alice.nodeId, name = "Crew")
            rig.settings.accepted.value = setOf(group.id)
            val everyone = (members - alice.nodeId).map { Mention(nodeId = it, name = "everyone") }
            assertEquals(7, everyone.size)

            rig.deliver(alice, rig.groupChat(alice, group, id = "ev1", body = "@everyone standup", mentions = everyone))

            coVerify(exactly = 1) { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aGroupMessageWhoseEveryoneEntriesNameNoOneButOthersDoesNotNotifyOnTheMentionsChannel() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val others = (1..6).map { "other$it" }
            val group = rig.group(members = listOf(alice.nodeId, rig.self.nodeId) + others, createdBy = alice.nodeId, name = "Crew")
            rig.settings.accepted.value = setOf(group.id)
            val everyone = (others + "other7").map { Mention(nodeId = it, name = "everyone") }

            rig.deliver(alice, rig.groupChat(alice, group, id = "ev2", body = "@everyone standup", mentions = everyone))

            coVerify(exactly = 0) { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
            coVerify { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun anAcceptedGroupMessageIsDeliveredAndNotifiedViaItsGroupConversation() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, name = "Crew")
            rig.settings.accepted.value = setOf(group.id) // an accepted group — not a stranger request

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm1", body = "team hi"))

            assertEquals("team hi", rig.msgMap["gm1"]?.body)
            coVerify { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aPhotoLessGroupNotificationCarriesItsOtherMembersFacesByNodeId() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            // Alice has a photo the blob store can hand over; Bob has none and will get a tinted initial.
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(name = "Alice", avatarHash = "av-alice")
            coEvery { rig.blobs.bytes("av-alice") } returns byteArrayOf(1, 2, 3)
            // Roster order puts Bob first; the faces must not.
            val group = rig.group(members = listOf(rig.self.nodeId, bob.nodeId, alice.nodeId), createdBy = alice.nodeId, name = "Crew")
            rig.settings.accepted.value = setOf(group.id)

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm2", body = "faces?"))

            val conv = slot<NotifConversation>()
            coVerify { rig.notifier.notify(any(), capture(conv), any(), any(), any()) }
            val faces = conv.captured.faces
            assertEquals(listOf(alice.nodeId, bob.nodeId).sorted(), faces.map { it.nodeId })
            val aliceFace = faces.single { it.nodeId == alice.nodeId }
            assertEquals("Alice", aliceFace.name)
            assertArrayEquals(byteArrayOf(1, 2, 3), aliceFace.avatarBytes)
            assertNull("no photo, no bytes — the shade draws Bob's initial", faces.single { it.nodeId == bob.nodeId }.avatarBytes)
        }

    @Test
    fun aGroupWithAPhotoCarriesNoFacesToTheShade() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            // A shown photo always renders, so the pipeline shows one only once its bytes are local.
            coEvery { rig.blobStore.has("group-photo") } returns true
            coEvery { rig.blobs.bytes("group-photo") } returns byteArrayOf(9)
            val group =
                rig.group(
                    members = listOf(rig.self.nodeId, alice.nodeId, bob.nodeId),
                    createdBy = alice.nodeId,
                    name = "Crew",
                    photoHash = "group-photo",
                    photoUpdatedAt = 3L,
                )
            rig.settings.accepted.value = setOf(group.id)

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm3", body = "photo covers us"))

            val conv = slot<NotifConversation>()
            coVerify { rig.notifier.notify(any(), capture(conv), any(), any(), any()) }
            assertArrayEquals(byteArrayOf(9), conv.captured.avatarBytes)
            assertTrue("the photo is the icon; the members are not read", conv.captured.faces.isEmpty())
        }

    // --- direct-transfer signaling (CTL_TRANSFER, transfer/TransferManager) ---

    private fun offerPayload(id: String = "t1") =
        TransferPayload(id = id, phase = TransferPayload.PHASE_OFFER, name = "clip.mp4", size = 2_500_000L, mime = "video/mp4")

    @Test
    fun aTransferOfferFromAnAcceptedContactReachesTheHookAndNotifies() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("xf-1", "", ctl = MessageContent.CTL_TRANSFER, xf = offerPayload(), sentAt = 7L))

            val (sender, xf, at) = rig.transferSignals.single()
            assertEquals(alice.nodeId, sender)
            assertEquals("clip.mp4", xf.name)
            assertEquals(7L, at)
            assertNull("a ctl is never a message", rig.msgMap["xf-1"])
            // Its own heads-up, not a line in the thread's: that is what lets it wear the transfer mark.
            coVerify {
                rig.notifier.notifyTransferOffer(
                    peerId = alice.nodeId,
                    peerName = any(),
                    peerAvatarBytes = any(),
                    fileName = "clip.mp4",
                    sizeBytes = 2_500_000L,
                )
            }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aTransferOfferTheManagerRefusesOrAnAnswerPhaseIsHandedOnButNotNotified() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)
            val admit = rig.transferNotice
            rig.transferNotice = { null }
            rig.deliver(alice, author.dm("xf-2", "", ctl = MessageContent.CTL_TRANSFER, xf = offerPayload("t2")))
            rig.transferNotice = admit
            rig.deliver(
                alice,
                author.dm(
                    "xf-3",
                    "",
                    ctl = MessageContent.CTL_TRANSFER,
                    xf = TransferPayload(id = "t2", phase = TransferPayload.PHASE_ACCEPT),
                ),
            )

            assertEquals(listOf(TransferPayload.PHASE_OFFER, TransferPayload.PHASE_ACCEPT), rig.transferSignals.map { it.second.phase })
            coVerify(exactly = 0) { rig.notifier.notifyTransferOffer(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aTransferNotificationNamesWhatTheManagerReadNotThePayloadsText() =
        runTest {
            // A models offer carries no name (ADR 2026-11.ejn8): the heads-up wears this phone's own label for it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)
            rig.transferNotice = { TransferNotice("English → Spanish", 36_000_000L) }
            val offer = TransferPayload(id = "t5", phase = TransferPayload.PHASE_OFFER, name = "from the wire", md = listOf(0x3b1c3995L))

            rig.deliver(alice, author.dm("xf-5", "", ctl = MessageContent.CTL_TRANSFER, xf = offer))

            coVerify {
                rig.notifier.notifyTransferOffer(
                    peerId = alice.nodeId,
                    peerName = any(),
                    peerAvatarBytes = any(),
                    fileName = "English → Spanish",
                    sizeBytes = 36_000_000L,
                )
            }
        }

    @Test
    fun aTransferOfferFromAStrangerNeverReachesTheHook() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice) // key pinned, but this DM thread is a message request: not accepted, never posted in
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("xf-4", "", ctl = MessageContent.CTL_TRANSFER, xf = offerPayload("t4")))

            assertTrue(rig.transferSignals.isEmpty())
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    // --- per-chat mute (ADR 2026-11.sp7k): the shade is spared, nothing else moves ---

    @Test
    fun aMutedDmIsStoredAndAckedButNotNotified() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            rig.settings.muted.value = mapOf(alice.nodeId to ChatMutes.ALWAYS)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-muted", body = "quiet please"))

            assertEquals("quiet please", rig.msgMap["dm-muted"]?.body)
            assertTrue("a muted DM still acks", rig.originated.any { it.type == FrameType.RECEIPT })
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aMuteThatHasLapsedNotifiesAsBefore() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            // Ends exactly now on the pipeline's clock: a deadline not ahead of the clock is no mute.
            rig.settings.muted.value = mapOf(alice.nodeId to rig.nowMs)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-lapsed", body = "back again"))

            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aMuteOfAnotherChatLeavesThisOneNotifying() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            rig.settings.muted.value = mapOf("someone-else" to ChatMutes.ALWAYS)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-other", body = "hi"))

            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aMutedDmIsNotBrokenByAMentionOfUs() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            rig.settings.muted.value = mapOf(alice.nodeId to ChatMutes.ALWAYS)

            rig.deliver(
                alice,
                rig.dmChat(alice, rig.self, id = "dm-at", body = "@me look", mentions = listOf(Mention(rig.self.nodeId, "Me"))),
            )

            assertEquals("@me look", rig.msgMap["dm-at"]?.body)
            coVerify(exactly = 0) { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aMutedGroupStillNotifiesAMentionOfUsByName() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, name = "Crew")
            rig.settings.accepted.value = setOf(group.id)
            rig.settings.muted.value = mapOf(group.id to ChatMutes.ALWAYS)

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm-plain", body = "lunch?"))
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }

            val mention = listOf(Mention(nodeId = rig.self.nodeId, name = "Me"))
            rig.deliver(alice, rig.groupChat(alice, group, id = "gm-at", body = "@Me you in?", mentions = mention))
            coVerify(exactly = 1) { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aMutedGroupHoldsAgainstEveryone() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(alice.nodeId, rig.self.nodeId, "other1")
            val group = rig.group(members = members, createdBy = alice.nodeId, name = "Crew")
            rig.settings.accepted.value = setOf(group.id)
            rig.settings.muted.value = mapOf(group.id to ChatMutes.ALWAYS)
            val everyone = (members - alice.nodeId).map { Mention(nodeId = it, name = EVERYONE_NAME) }

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm-ev", body = "@everyone standup", mentions = everyone))

            assertEquals("@everyone standup", rig.msgMap["gm-ev"]?.body)
            coVerify(exactly = 0) { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aReactionInAMutedDmIsAppliedButNotNotified() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)
            rig.settings.muted.value = mapOf(alice.nodeId to ChatMutes.ALWAYS)

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))

            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("mine", alice.nodeId, "👍", 7L)) }
            assertTrue(rig.postedLines().isEmpty())
        }

    @Test
    fun aMutedDmStillRingsAndStillOffersAFile() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            rig.settings.muted.value = mapOf(alice.nodeId to ChatMutes.ALWAYS)
            val author = V2Author(alice, rig)
            val offer = CallPayload(id = "c-m", ph = CallPayload.PHASE_OFFER, sdp = "v=0")

            rig.deliver(alice, author.dm("cl-m", "", ctl = MessageContent.CTL_CALL, cl = offer, sentAt = 7L))
            rig.deliver(alice, author.dm("xf-m", "", ctl = MessageContent.CTL_TRANSFER, xf = offerPayload("t-m"), sentAt = 8L))

            assertEquals(listOf(Triple(alice.nodeId, offer, 7L)), rig.callSignals)
            coVerify(exactly = 1) {
                rig.notifier.notifyTransferOffer(
                    peerId = alice.nodeId,
                    peerName = any(),
                    peerAvatarBytes = any(),
                    fileName = "clip.mp4",
                    sizeBytes = 2_500_000L,
                )
            }
        }

    // --- voice-call signaling (CTL_CALL, call/CallManager; experimental) ---

    @Test
    fun aCallSignalFromAnAcceptedContactReachesTheHookAndNothingElse() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)
            val offer = CallPayload(id = "c1", ph = CallPayload.PHASE_OFFER, sdp = "v=0")

            rig.deliver(alice, author.dm("cl-1", "", ctl = MessageContent.CTL_CALL, cl = offer, sentAt = 7L))

            assertEquals(listOf(Triple(alice.nodeId, offer, 7L)), rig.callSignals)
            assertNull("a ctl is never a message", rig.msgMap["cl-1"])
            // The call layer owns ringing: the pipeline notifies nothing for it.
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notifyTransferOffer(any(), any(), any(), any(), any()) }
            assertTrue(rig.transferSignals.isEmpty())
        }

    @Test
    fun aCallFromAStrangerNeverReachesTheHook() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice) // key pinned, but a message request: not accepted
            val author = V2Author(alice, rig)

            rig.deliver(
                alice,
                author.dm("cl-2", "", ctl = MessageContent.CTL_CALL, cl = CallPayload(id = "c2", ph = CallPayload.PHASE_OFFER)),
            )

            assertTrue(rig.callSignals.isEmpty())
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    /** A blocked contact's call never reaches the call layer, accepted or not: every DM of theirs drops before decrypt. */
    @Test
    fun aCallFromABlockedContactNeverReachesTheHook() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)
            rig.settings.blocked.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)

            rig.deliver(
                alice,
                author.dm(
                    "cl-3",
                    "",
                    ctl = MessageContent.CTL_CALL,
                    cl = CallPayload(id = "c3", ph = CallPayload.PHASE_OFFER, sdp = "v=0"),
                ),
            )

            assertTrue(rig.callSignals.isEmpty())
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }

            // The control: the same contact unblocked rings.
            rig.settings.blocked.value = emptySet()
            val offer = CallPayload(id = "c4", ph = CallPayload.PHASE_OFFER, sdp = "v=0")
            rig.deliver(alice, author.dm("cl-4", "", ctl = MessageContent.CTL_CALL, cl = offer, sentAt = 8L))
            assertEquals(listOf(offer), rig.callSignals.map { it.second })
        }

    // --- Message Requests: a stranger's DM/group is delivered + acked but silent until "accepted" ---

    @Test
    fun aStrangerGroupInviteIsDeliveredButNotNotified() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice) // key pinned (so it verifies) but the group is neither accepted nor one we've posted in
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, name = "Randos")

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm-req", body = "join us"))

            assertEquals("join us", rig.msgMap["gm-req"]?.body) // still delivered/persisted…
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) } // …but not notified
        }

    /**
     * #107. `createdBy` is the frame's claim and our node id is on every advert, so a stranger can name us as
     * the creator of their group. The first-sight `created` line stores its subject as its sender, and the
     * authored set counts notices — so naming us used to make the stranger's group one we "wrote in", and
     * their first message notified like a chat's, listed among the chats, and stayed out of the requests.
     */
    @Test
    fun aStrangersGroupNamingUsAsCreatorStaysARequest() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backAuthoredByMessages()
            val alice = party()
            rig.pin(alice) // verifies, but neither accepted, verified nor replied to: a stranger
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = rig.self.nodeId)

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm-forged-creator", body = "hey"))

            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            coVerify { rig.notifier.notifyMessageRequests(1) }
            assertEquals("the line names who sent it", alice.nodeId, rig.msgMap["created:${group.id}"]?.senderId)
        }

    @Test
    fun ourOwnGroupFrameServedBackStillNamesUsAsCreator() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backAuthoredByMessages()
            val alice = party()
            rig.pin(alice)
            // Our own frame, re-served after a wipe took the group's row: the claim is ours, so it stands.
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = rig.self.nodeId)

            rig.deliver(rig.self, rig.groupChat(rig.self, group, id = "gm-own", body = "mine"))

            assertEquals(rig.self.nodeId, rig.msgMap["created:${group.id}"]?.senderId)
        }

    @Test
    fun aGroupMessageFromAKnownSenderNotifiesLikeANormalChat() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            // alice is pinned AND out-of-band verified → a known contact who has now spoken in the group.
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            val group =
                rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId, name = "Crew")

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm-known", body = "hey all"))

            assertEquals("hey all", rig.msgMap["gm-known"]?.body) // delivered…
            coVerify { rig.notifier.notify(any(), any(), any(), any(), any()) } // …and notified as a normal chat
            coVerify(exactly = 0) { rig.notifier.notifyMessageRequests(any()) } // not silenced as a request
        }

    @Test
    fun aGroupMessageFromAStrangerIsSilentEvenWhenAKnownPeerIsAMember() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice) // the sender is pinned (verifies) but NOT verified/accepted → a stranger
            // A verified contact "bob" is in the roster but has not posted here — membership isn't enough.
            rig.peerMap["bob-node"] = PeerEntity(nodeId = "bob-node", verified = true, updatedAt = 1L)
            val group =
                rig.group(
                    members = listOf(rig.self.nodeId, alice.nodeId, "bob-node"),
                    createdBy = alice.nodeId,
                    name = "Randos",
                )

            rig.deliver(alice, rig.groupChat(alice, group, id = "gm-mixed", body = "join us"))

            assertEquals("join us", rig.msgMap["gm-mixed"]?.body) // delivered…
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) } // …but silent: the sender is a stranger
        }

    @Test
    fun aStrangerDmIsDeliveredAndAckedButNotNotified() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice) // pinned so it verifies, but NOT verified/accepted and we've never replied → a request

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-req", body = "hi stranger"))

            assertEquals("hi stranger", rig.msgMap["dm-req"]?.body) // delivered
            assertTrue("keep-ack: a pending DM still acks", rig.originated.any { it.type == FrameType.RECEIPT })
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) } // but silent
        }

    @Test
    fun anExplicitlyAcceptedDmSenderNotifies() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId) // the user accepted this DM request

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-ok", body = "thanks"))

            coVerify { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aVerifiedDmSenderNotifiesWithoutAnExplicitAccept() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            // Pinned AND out-of-band verified → a known contact, not a request.
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-v", body = "hey"))

            coVerify { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aDmInAThreadWeHaveAlreadyRepliedInNotifies() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // We've authored in this thread → known. isAccepted now reads conversationsIAuthoredIn (batch).
            coEvery { rig.messages.conversationsIAuthoredIn(rig.self.nodeId) } returns listOf(alice.nodeId)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-r", body = "reply?"))

            coVerify { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aStrangerDmRefreshesTheCoalescedRequestNotificationInsteadOfNotifying() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice) // pinned (verifies) but not accepted/verified/replied → a request
            // Two pending request threads on file, so the coalesced heads-up shows the running total.
            coEvery { rig.messages.distinctConversations() } returns listOf(alice.nodeId, "bob-node")

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-req2", body = "hello?"))

            coVerify { rig.notifier.notifyMessageRequests(2) } // one quiet coalesced heads-up…
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) } // …not a per-message notify
        }

    @Test
    fun anAcceptedDmTakesTheNormalNotifyPathNotTheRequestSummary() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.accepted.value = setOf(alice.nodeId)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "dm-ok2", body = "yo"))

            coVerify { rig.notifier.notify(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notifyMessageRequests(any()) }
        }

    // --- Blocking is a local presentation choice: a blocked sender's *broadcast/group* message is never
    //     surfaced, but its best-effort delivery tick still goes home so blocking stays invisible and the
    //     sender's ✓✓ isn't stranded when we're their only reachable acker. A blocked DM is not acked. ---

    /**
     * Links [author] as a live neighbor and records every frame we send it over that link, so a test can
     * observe the best-effort broadcast/group delivery tick [AckSync] routes home. Call before delivering.
     */
    private fun TestScope.recordFramesSentTo(
        rig: Rig,
        author: Party,
    ): List<RelayEnvelope> {
        val theirs = FakeLoopTransport(author.nodeId)
        rig.transport.connect(theirs)
        val received = mutableListOf<RelayEnvelope>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            theirs.inbound.collect { received += it.envelope }
        }
        return received
    }

    // --- The Meshtastic room: a post the bound board heard on its primary channel, delivered locally. Its
    //     author is an attribution, never an identity, and nothing about it ever leaves this phone. ---

    private fun heardPost(
        body: String,
        node: Long = 0x1234abcd,
        packetId: Long = 9911,
        name: String? = "Bob",
        viaMqtt: Boolean = false,
        signature: ByteArray? = null,
        boardVerified: Boolean = false,
    ) = MeshPost(
        node = node,
        packetId = packetId,
        body = body,
        name = name,
        channel = "LongFast",
        hops = 2,
        snrDeci = -73,
        viaMqtt = viaMqtt,
        signature = signature,
        boardVerified = boardVerified,
    )

    // A room post signed by firmware 2.8.1's own code (`XeddsaVerifyTest`'s `roomPost` vector: the harness at tag
    // v2.8.1.8e6a88d, a fixed test key), with the envelope as the phone decodes it — the only layout Knit accepts
    // since Meshtastic withdrew 2.8.0 (ADR 2026-09.ggq4, amendment 2026-10-29).
    private val labNode = 0x28f1a7c3L
    private val labPacketId = 0x5eed0001L
    private val labBody = "hello from a 2.8.1 board"
    private val labKey = "56DtGtSIpf+ITCc8Khez0s7jGV8iMIMm84RfcKhbWis="
    private val otherKey = "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4="
    private val labSignature =
        "f934ee948475ffb5722d955e8db775bb8fa65d7eb7823a9d4c90d63a7a88b40b64d90938a8c86838daa7a92cc3b0d8cb7fc5e78526f8a62a254a8c639b43980c"
            .chunked(
                2,
            ).map {
                it.toInt(16).toByte()
            }.toByteArray()
    private val labFields = XeddsaVerify.SignedFields(to = 0xFFFF_FFFFu, bitfield = 1u)

    private fun labPost(
        signature: ByteArray? = labSignature,
        boardVerified: Boolean = false,
        packetId: Long = labPacketId,
        fields: XeddsaVerify.SignedFields = labFields,
    ) = heardPost(labBody, node = labNode, packetId = packetId, name = "Knit a7c3", signature = signature, boardVerified = boardVerified)
        .copy(signedFields = fields)

    @Test
    fun aSignedPostFromAContactsAdvertisedKeyIsVerifiedAtIngest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = labNode, loraKey = labKey))

            rig.pipeline.deliverMeshPost(labPost())
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals(alice.nodeId, row.originPeerId)
            assertEquals("the words provably came from her radio", MessageEntity.ORIGIN_SIGNED_BY_CONTACT, row.originSigned)
            assertEquals(1L, rig.metrics.meshtastic().meshPostVerified)
            assertEquals(1L, rig.metrics.meshtastic().meshPostMatched)
        }

    @Test
    fun aSignedPostThatFailsTheContactsKeyIsNotAttributedToThem() =
        runTest {
            // Alice's profile names a different key than the one that signed — some other radio is on her
            // number. Worse than a stranger, and shown as one: her name goes nowhere near the words.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = labNode, loraKey = otherKey))

            rig.pipeline.deliverMeshPost(labPost())
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertNull("never attributed", row.originPeerId)
            assertEquals(MessageEntity.ORIGIN_SIGNATURE_MISMATCH, row.originSigned)
            assertEquals("Knit a7c3", row.originName)
            assertEquals(1L, rig.metrics.meshtastic().meshPostSignatureMismatch)
            assertEquals("a mismatch is not a match", 0L, rig.metrics.meshtastic().meshPostMatched)
        }

    // The `tapback` vector beside `roomPost`: a reply id, an emoji and a present-zero bitfield, all signed (#242).
    private fun labTapback() =
        labPost(
            signature =
                (
                    "a6d552725c4a84c325a2fad70fb9d258df8d35465153335a1a300cbea8b133fd" +
                        "7abfd03089e992b9eed4e5094d5f6d22ab02dbaae4771c03e441582ceef97105"
                ).chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
            packetId = 0x5eed0002L,
            fields = XeddsaVerify.SignedFields(to = 0xFFFF_FFFFu, replyId = 0x5eed0001u, emoji = 1u, bitfield = 0u),
        ).copy(body = "\uD83D\uDC4D", payload = byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x91.toByte(), 0x8D.toByte()))

    @Test
    fun aContactsTapbackSignedInTheTwoEightOneLayoutIsVerifiedAtIngest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = labNode, loraKey = labKey))

            rig.pipeline.deliverMeshPost(labTapback())
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals(alice.nodeId, row.originPeerId)
            assertEquals("a 2.8.1 contact is not a stranger", MessageEntity.ORIGIN_SIGNED_BY_CONTACT, row.originSigned)
            assertEquals(1L, rig.metrics.meshtastic().meshPostVerified)
        }

    @Test
    fun aContactsPostSignedInTheWithdrawnTwoEightZeroLayoutIsAMismatch() =
        runTest {
            // A real 2.8.0 post: the lab board `!e681a7c3` signed it under its own key (`XeddsaVerifyTest` vector c).
            // Meshtastic withdrew 2.8.0 and Knit verifies only 2.8.1's layout (2026-10-30), so a contact still on a
            // 2.8.0 board fails the check and reads as a stranger — the accepted consequence.
            val rig = Rig(backgroundScope)
            val alice = party()
            val legacyNode = 0xe681a7c3L
            val legacyKey = "7Wtkw91w64ahkmd8ESSsCtQ5oSnjy6lMR+fies5QPls="
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = legacyNode, loraKey = legacyKey))
            val legacySignature =
                (
                    "fbda52354547235b7400409ac34bdfbaea6a9e5d89cae1134e92efaefbe8179b" +
                        "2d581fc366e0af43f04e7228096e0b5b0a6f02da87c2721d8f9a79c31975760d"
                ).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

            rig.pipeline.deliverMeshPost(
                heardPost("hello from Knit a7c3", node = legacyNode, packetId = 0x1234abcdL, signature = legacySignature)
                    .copy(signedFields = labFields),
            )
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertNull("never attributed", row.originPeerId)
            assertEquals(MessageEntity.ORIGIN_SIGNATURE_MISMATCH, row.originSigned)
            assertEquals(0L, rig.metrics.meshtastic().meshPostVerified)
        }

    @Test
    fun aMergeShapedPostUnderTheWrongKeyIsOneMismatch() =
        runTest {
            // One verdict and one count per post, however many candidates were tried.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = labNode, loraKey = otherKey))

            rig.pipeline.deliverMeshPost(labPost(fields = XeddsaVerify.SignedFields(to = 0xFFFF_FFFFu, wantResponse = true, bitfield = 3u)))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertNull("never attributed", row.originPeerId)
            assertEquals(MessageEntity.ORIGIN_SIGNATURE_MISMATCH, row.originSigned)
            assertEquals(1L, rig.metrics.meshtastic().meshPostSignatureMismatch)
            assertEquals(0L, rig.metrics.meshtastic().meshPostVerified)
        }

    @Test
    fun anUnsignedPostFromAContactsBoardStaysAnUnverifiedAttribution() =
        runTest {
            // Unsigned is not evidence — a long post cannot be signed and a pre-2.8 radio never signs — so the
            // match stands exactly as it did before signatures existed: attributed, and unverified.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = labNode, loraKey = labKey))

            rig.pipeline.deliverMeshPost(labPost(signature = null))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals(alice.nodeId, row.originPeerId)
            assertEquals(MessageEntity.ORIGIN_UNSIGNED, row.originSigned)
            assertEquals(0L, rig.metrics.meshtastic().meshPostVerified)
        }

    @Test
    fun aSignedPostWithoutItsEnvelopeIsNoVerdictNeverAMismatch() =
        runTest {
            // Key and signature present, but the fields 2.8.1 signs were not carried: nothing to check the signature
            // over, so no contact verdict either way — the board's own verdict, else unsigned, and no mismatch.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = labNode, loraKey = labKey))

            rig.pipeline.deliverMeshPost(labPost().copy(signedFields = null))
            rig.pipeline.deliverMeshPost(labPost(packetId = labPacketId + 1, boardVerified = true).copy(signedFields = null))
            advanceUntilIdle()

            val rows = rig.msgMap.values.associateBy { it.id }
            val plain = checkNotNull(rows[FrameId.forMeshPost(labNode, labPacketId)])
            val vouched = checkNotNull(rows[FrameId.forMeshPost(labNode, labPacketId + 1)])
            assertEquals(alice.nodeId, plain.originPeerId)
            assertEquals(MessageEntity.ORIGIN_UNSIGNED, plain.originSigned)
            assertEquals(MessageEntity.ORIGIN_SIGNED_BY_BOARD, vouched.originSigned)
            assertEquals(0L, rig.metrics.meshtastic().meshPostSignatureMismatch)
            assertEquals(0L, rig.metrics.meshtastic().meshPostVerified)
        }

    @Test
    fun aStrangersPostTheBoardVouchedForIsMarkedSignedByBoard() =
        runTest {
            val rig = Rig(backgroundScope)

            rig.pipeline.deliverMeshPost(heardPost("hi", signature = labSignature, boardVerified = true))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertNull(row.originPeerId)
            assertEquals(MessageEntity.ORIGIN_SIGNED_BY_BOARD, row.originSigned)
            assertEquals(1L, rig.metrics.meshtastic().meshPostBoardVerified)
        }

    @Test
    fun aContactWithoutAnAdvertisedKeyGetsTheBoardsVerdictAtMost() =
        runTest {
            // A contact on a build before this one, or on a board that does not sign: nothing on this phone
            // can bind the signature to them, so the board's word is the ceiling and the match stays unverified.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = labNode))

            rig.pipeline.deliverMeshPost(labPost(boardVerified = true))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals(alice.nodeId, row.originPeerId)
            assertEquals(MessageEntity.ORIGIN_SIGNED_BY_BOARD, row.originSigned)
        }

    @Test
    fun theVerdictIsFrozenWhenTheContactLaterRotatesTheirKey() =
        runTest {
            // Judged once, at ingest, and written once: the board replaying the packet after Alice's profile
            // moved to a new key re-judges it (a mismatch now) but never rewrites the row it already made.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = labNode, loraKey = labKey))
            rig.pipeline.deliverMeshPost(labPost())
            advanceUntilIdle()
            assertEquals(
                MessageEntity.ORIGIN_SIGNED_BY_CONTACT,
                rig.msgMap.values
                    .single()
                    .originSigned,
            )

            rig.deliver(alice, rig.profile(alice, sentAt = 11L, name = "Alice", loraNode = labNode, loraKey = otherKey))
            rig.pipeline.deliverMeshPost(labPost())
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals("still her words, judged when they were said", MessageEntity.ORIGIN_SIGNED_BY_CONTACT, row.originSigned)
            assertEquals(alice.nodeId, row.originPeerId)
        }

    @Test
    fun aProfileCarryingABoardKeyStoresItOnThePeerAndAClearedOneRemovesIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()

            rig.deliver(alice, rig.profile(alice, sentAt = 10L, loraNode = labNode, loraKey = labKey))
            assertEquals(labKey, checkNotNull(rig.peerMap[alice.nodeId]).loraKey)

            // Absent on a newer profile clears it — a board that stopped signing, or was unpaired.
            rig.deliver(alice, rig.profile(alice, sentAt = 11L, loraNode = labNode))
            assertNull(checkNotNull(rig.peerMap[alice.nodeId]).loraKey)
            assertEquals("the number is its own field", labNode, rig.peerMap[alice.nodeId]?.loraNode)
        }

    @Test
    fun aSealedProfileCarriesTheBoardKeyWithTheRestOfThePresentation() =
        runTest {
            // The sealed path copies the whole presentation set (ProfilePayload): a key it did not carry
            // would be reverted by every sealed update after the cleartext frame that set it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            val author = V2Author(alice, rig)
            rig.deliver(
                alice,
                author.dm(
                    "ctl-key-1",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "", version = 20L, loraNode = labNode, loraKey = labKey),
                ),
            )
            assertEquals(labKey, checkNotNull(rig.peerMap[alice.nodeId]).loraKey)
            assertEquals(labNode, rig.peerMap[alice.nodeId]?.loraNode)
            rig.deliver(
                alice,
                author.dm("ctl-key-2", "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "Ann", status = "", version = 30L)),
            )
            assertNull(checkNotNull(rig.peerMap[alice.nodeId]).loraKey)
        }

    // --- The MeshCore board a sealed profile claims (ADR 2026-11.gsqu, Stage 4) ---

    /** RFC 8032 TEST 1's public key: a full-order Ed25519 point, as a MeshCore board's is. */
    private val meshcoreKey = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo="

    /**
     * A sealed `CTL_PROFILE` from [author] at [version], compact (v3) whenever its content has a compact form. A [key]
     * carries, by default, the RFC 8032 TEST 1 board's signature over the author's bind (Stage 5d): a proof for [key] only
     * when [key] is that board's.
     */
    private fun V2Author.sealedProfile(
        id: String,
        version: Long,
        name: String = "Ann",
        key: String? = null,
        sig: String? = key?.let { MeshcoreBindFixture.sig(party.nodeId) },
    ): RelayEnvelope {
        val pr = ProfilePayload(name = name, status = "", version = version, meshcoreKey = key, meshcoreSig = sig)
        val v3 = MessageContentV2.encodeOrNull(MessageContent(body = "", ctl = MessageContent.CTL_PROFILE, pr = pr)) != null
        return dm(id, "", ctl = MessageContent.CTL_PROFILE, pr = pr, v3 = v3)
    }

    /**
     * The key is the sealed writer's alone: a sealed profile stores it, a newer cleartext profile neither sets nor clears
     * it (it has no such field), a sealed name edit over v3 carries it again and keeps it, a stale sealed profile moves
     * nothing, and a newer sealed one without it clears it.
     */
    @Test
    fun aSealedProfileStoresTheMeshcoreKeyAndOnlyANewerSealedOneMovesIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            val author = V2Author(alice, rig)

            fun row() = checkNotNull(rig.peerMap[alice.nodeId])

            rig.deliver(alice, author.sealedProfile("mc-1", version = 20L, key = meshcoreKey))
            assertEquals(meshcoreKey, row().meshcoreKey)

            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 30L, prekey = null, version = 30L, name = "Clear"))
            assertEquals("the cleartext profile applied", "Clear", row().name)
            assertEquals("and left the key alone", meshcoreKey, row().meshcoreKey)

            rig.deliver(alice, author.sealedProfile("mc-2", version = 40L, name = "Ann B", key = meshcoreKey))
            assertEquals("Ann B", row().name)
            assertEquals(meshcoreKey, row().meshcoreKey)

            // Custody re-serving an older sealed profile, one that predates the claim: refused whole.
            rig.deliver(alice, author.sealedProfile("mc-3", version = 35L, name = "Stale"))
            assertEquals("Ann B", row().name)
            assertEquals("a stale sealed profile clears nothing", meshcoreKey, row().meshcoreKey)

            rig.deliver(alice, author.sealedProfile("mc-4", version = 50L))
            assertNull("absent on a newer sealed profile clears it", row().meshcoreKey)
        }

    /**
     * A key that is not a canonical, full-order Ed25519 key drops the field alone: the rest of the profile applies, and,
     * the profile being newer, the key it replaces is cleared. Since Stage 5d each bad key carries the RFC 8032 TEST 1
     * board's signature, which is over another key, so most cases are refused twice, by the key check and the signature.
     * "the identity" carries the forgery that verifies under it (R = identity, S = 0, which Tink alone accepts), so for it
     * the key check, run first, is the only refusal.
     */
    @Test
    fun aBadMeshcoreKeyDropsTheFieldNotTheProfile() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            val author = V2Author(alice, rig)

            fun hexKey(hex: String): String = b64(ByteArray(32) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() })
            val bad =
                listOf(
                    "stray bits" to "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURp=",
                    "unpadded" to meshcoreKey.trimEnd('='),
                    "31 bytes" to b64(ByteArray(31) { 9 }),
                    "33 bytes" to b64(ByteArray(33) { 9 }),
                    "all zero" to b64(ByteArray(32)),
                    "not a point" to hexKey("02" + "00".repeat(31)),
                    "the identity" to hexKey("01" + "00".repeat(31)),
                    "order 8" to hexKey("c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a"),
                    "y ≥ p" to hexKey("ed" + "ff".repeat(30) + "7f"),
                )
            var version = 20L
            // R = the identity, S = 0: verifies every message under the identity as a key, in a cofactorless verifier.
            val identityForgery = b64(ByteArray(32).also { it[0] = 1 } + ByteArray(32))
            for ((what, key) in bad) {
                rig.deliver(alice, author.sealedProfile("mc-good-$version", version = version++, key = meshcoreKey))
                assertEquals(meshcoreKey, rig.peerMap[alice.nodeId]?.meshcoreKey)
                val sig = if (what == "the identity") identityForgery else MeshcoreBindFixture.sig(alice.nodeId)
                rig.deliver(alice, author.sealedProfile("mc-bad-$version", version = version, name = "Ann $what", key = key, sig = sig))
                assertEquals("$what: the profile applied", "Ann $what", rig.peerMap[alice.nodeId]?.name)
                assertNull("$what: the key dropped and cleared", rig.peerMap[alice.nodeId]?.meshcoreKey)
                version++
            }
        }

    /**
     * Stage 5d: a key is stored only beside the board's signature over the sender's own bind, checked against the frame's
     * authenticated sender. Mallory copying Alice's key and Alice's signature into her own sealed profile is refused, as
     * are a missing, foreign or malformed signature: the field alone, which clears a stored key, the profile applying.
     * Each such refusal is counted (`meshcoreBindUnproven`); a keyless profile counts nothing.
     */
    @Test
    fun aMeshcoreKeyIsStoredOnlyWithASignatureThatBindsItsSender() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val mallory = party()
            for (p in listOf(alice, mallory)) rig.deliver(p, rig.profileWithPrekey(p, sentAt = 10L, prekey = null, version = 10L))
            val ann = V2Author(alice, rig)
            val mal = V2Author(mallory, rig)
            val alicesSig = MeshcoreBindFixture.sig(alice.nodeId)

            fun unproven() = rig.metrics.seals().meshcoreBindUnproven

            rig.deliver(alice, ann.sealedProfile("bind-1", version = 20L, key = meshcoreKey))
            assertEquals(meshcoreKey, rig.peerMap[alice.nodeId]?.meshcoreKey)
            assertEquals(0L, unproven())

            // The copy attack: Mallory seals Alice's key and Alice's signature. It names Alice's node, not Mallory's.
            rig.deliver(mallory, mal.sealedProfile("bind-m", version = 20L, name = "Mal", key = meshcoreKey, sig = alicesSig))
            assertEquals("the profile applied", "Mal", rig.peerMap[mallory.nodeId]?.name)
            assertNull("the copied claim did not", rig.peerMap[mallory.nodeId]?.meshcoreKey)
            assertEquals(1L, unproven())
            assertEquals("Alice keeps hers", meshcoreKey, rig.peerMap[alice.nodeId]?.meshcoreKey)

            val refused =
                listOf(
                    "no signature" to null,
                    "another board's" to MeshcoreBindFixture.sig(alice.nodeId, ByteArray(32) { 7 }),
                    "63 bytes" to b64(MeshcoreBindFixture.sigBytes(alice.nodeId).copyOf(63)),
                    "unpadded" to alicesSig.trimEnd('='),
                )
            var version = 30L
            for ((what, sig) in refused) {
                rig.deliver(alice, ann.sealedProfile("bind-good-$version", version = version++, key = meshcoreKey))
                assertEquals(what, meshcoreKey, rig.peerMap[alice.nodeId]?.meshcoreKey)
                val before = unproven()
                rig.deliver(
                    alice,
                    ann.sealedProfile("bind-bad-$version", version = version, name = "Ann $what", key = meshcoreKey, sig = sig),
                )
                assertEquals("$what: the profile applied", "Ann $what", rig.peerMap[alice.nodeId]?.name)
                assertNull("$what: the key dropped and cleared", rig.peerMap[alice.nodeId]?.meshcoreKey)
                assertEquals(what, before + 1, unproven())
                version++
            }

            // A keyless profile, and a signature beside no key, count nothing.
            val before = unproven()
            rig.deliver(alice, ann.sealedProfile("bind-keyless", version = version++))
            rig.deliver(alice, ann.sealedProfile("bind-sig-alone", version = version++, sig = alicesSig))
            assertNull(rig.peerMap[alice.nodeId]?.meshcoreKey)
            assertEquals(before, unproven())
        }

    @Test
    fun aMismatchFromABlockedContactsNumberIsAStrangersPostNotTheirs() =
        runTest {
            // Blocking Alice drops her board's posts; a post on her number that her key disowns is not her
            // board's, so it lands as any stranger's would rather than vanishing under her block.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, loraNode = labNode, loraKey = otherKey))
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.pipeline.deliverMeshPost(labPost())
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertNull(row.originPeerId)
            assertEquals(MessageEntity.ORIGIN_SIGNATURE_MISMATCH, row.originSigned)
            assertNull(rig.metrics.meshtastic().meshPostRefusedByReason[MESH_POST_BLOCKED_CONTACT])
        }

    @Test
    fun aHeardPostLandsInItsOwnRoomWithItsSpeakerAttributed() =
        runTest {
            val rig = Rig(backgroundScope)

            rig.pipeline.deliverMeshPost(heardPost("anyone around?", viaMqtt = true))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals("one packet, one row, whoever hears it", FrameId.forMeshPost(0x1234abcd, 9911), row.id)
            assertEquals(Conversations.MESHTASTIC, row.conversationId)
            assertEquals("anyone around?", row.body)
            // The sender column is ours by convention — there is no frame and no signer — and the origin
            // beside it is what says the words are somebody else's.
            assertEquals(rig.self.nodeId, row.senderId)
            assertEquals(0x1234abcdL, row.originNode)
            assertEquals("Bob", row.originName)
            assertEquals("LongFast", row.originChannel)
            assertEquals(2, row.originHops)
            assertEquals(-73, row.originSnrDeci)
            assertTrue(row.originViaMqtt)
            assertEquals("it reached us over the board", DeliveryPlane.LoRa.code, row.receivedVia)
        }

    @Test
    fun aHeardPostIsNeverAckedAndNeverLeavesThePhone() =
        runTest {
            // There is nobody to tick — the speaker has no Knit identity — and, more than that, nothing about
            // a heard post is originated at all: no frame of any type may leave for it.
            val rig = Rig(backgroundScope)

            rig.pipeline.deliverMeshPost(heardPost("hi"))
            advanceUntilIdle()

            assertEquals(1, rig.msgMap.size)
            assertTrue("nothing is originated for a heard post", rig.originated.isEmpty())
            assertEquals(0, rig.metrics.receipts().receiptsResent)
        }

    @Test
    fun aHeardPostCreatesNoPeerRowForItsSpeaker() =
        runTest {
            // A Meshtastic node number is not a Knit identity and is trivially spoofable, so nothing about the
            // speaker may reach `peers` — no presence, no contacts entry, no DM target.
            val rig = Rig(backgroundScope)

            rig.pipeline.deliverMeshPost(heardPost("hi", name = "Bob"))
            advanceUntilIdle()

            assertTrue(rig.peerMap.isEmpty())
        }

    @Test
    fun aHeardPostNotifiesUnderItsSpeakersNameEvenThoughThisPhoneIsItsSender() =
        runTest {
            // The row's senderId is ours by convention, and `incomingNotification` suppresses our own messages
            // — so the notification must be keyed on the speaker, or the one device that hears the channel is
            // the one device that never notifies.
            val rig = Rig(backgroundScope)
            val notification = slot<NotifMessage>()
            coEvery { rig.notifier.notify(capture(notification), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshPost(heardPost("anyone around?", name = "Bob"))
            advanceUntilIdle()

            assertEquals("Bob", notification.captured.senderName)
            assertEquals("keyed on the speaker, not on us", "!1234abcd", notification.captured.senderId)
            assertNull("a stranger wears no face", notification.captured.avatarBytes)
        }

    // --- The MeshCore room (ADR 2026-11.gsqu's Stage 6 amendment): a post a bound MeshCore board heard on its Public
    //     channel, always a stranger's, never resolved, keyed on what every drain of it carries. ---

    private val meshcoreStamp = 1_763_200_000L

    private fun meshcorePost(
        body: String,
        name: String? = "Bob",
        stamp: Long = meshcoreStamp,
        raw: ByteArray = (name?.let { "$it: " }.orEmpty() + body).encodeToByteArray(),
        mentionedAs: String? = null,
        tag: String? = null,
        underOwnName: Boolean = false,
        hops: Int? = null,
        snrDeci: Int? = null,
    ) = MeshcorePost(
        name = name,
        body = body,
        timestampSecs = stamp,
        raw = raw,
        mentionedAs = mentionedAs,
        tag = tag,
        underOwnName = underOwnName,
        hops = hops,
        snrDeci = snrDeci,
    )

    /**
     * A MeshCore post's reception lands in the row's existing columns (`originHops` / `originSnrDeci`), as the Meshtastic
     * room's does, and the first copy's stays: a replay of the post heard over another path changes nothing.
     */
    @Test
    fun aMeshcorePostsRowKeepsTheFirstCopysHopsAndSnr() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.pipeline.deliverMeshcorePost(meshcorePost("anyone around?", hops = 2, snrDeci = -45))
            advanceUntilIdle()
            val row = rig.msgMap.values.single()
            assertEquals(2, row.originHops)
            assertEquals(-45, row.originSnrDeci)
            assertFalse("never an MQTT copy", row.originViaMqtt)

            // The board's offline-queue replay, drained again with another reading: the row it already wrote stays as it was.
            rig.pipeline.deliverMeshcorePost(meshcorePost("anyone around?", hops = 5, snrDeci = 30))
            advanceUntilIdle()
            val again = rig.msgMap.values.single()
            assertEquals(2, again.originHops)
            assertEquals(-45, again.originSnrDeci)

            // Arrived direct (`0xFF`) off a V1 frame: neither carried, both absent.
            rig.pipeline.deliverMeshcorePost(meshcorePost("direct", hops = null, snrDeci = null))
            advanceUntilIdle()
            val direct = rig.msgMap.values.single { it.body == "direct" }
            assertNull(direct.originHops)
            assertNull(direct.originSnrDeci)
        }

    @Test
    fun aMeshcorePostLandsInItsRoomAsAStrangerUnderTheSentinel() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.nowMs = 9_000L

            rig.pipeline.deliverMeshcorePost(meshcorePost("anyone around?"))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals(
                "keyed on the stamp and the raw text",
                FrameId.forMeshcorePost(meshcoreStamp, "Bob: anyone around?".encodeToByteArray()),
                row.id,
            )
            assertEquals(Conversations.MESHCORE_PUBLIC, row.conversationId)
            assertEquals("anyone around?", row.body)
            // Our sender column by convention, and the fixed sentinel beside it says the words are somebody else's
            // (security B1): never null, never a node number.
            assertEquals(rig.self.nodeId, row.senderId)
            assertEquals(MeshPostOrigin.MESHCORE_NODE, row.originNode)
            assertFalse("not ours to write", row.writtenBy(rig.self.nodeId))
            assertEquals("Bob", row.originName)
            assertNull("never resolved to a contact", row.originPeerId)
            assertEquals("never signed", MessageEntity.ORIGIN_UNSIGNED, row.originSigned)
            assertNull("a channel text names no channel", row.originChannel)
            assertNull(row.originHops)
            assertEquals(DeliveryPlane.LoRa.code, row.receivedVia)
            // Ordered and aged by its arrival (security N4): the sender's stamp is inside the id and nowhere else.
            assertEquals(9_000L, row.sentAt)
            assertEquals(9_000L, row.arrivedAt)
        }

    /** A bridged room's rows as the room's query lists them (`sentAt`, then `id`), as their bodies. */
    private fun Rig.roomOrder(conversationId: String): List<String> =
        msgMap.values
            .filter { it.conversationId == conversationId }
            .sortedWith(compareBy<MessageEntity>({ it.sentAt }, { it.id }))
            .map { it.body }

    /**
     * Part 6c: two heard Meshtastic posts delivered in the same millisecond are stamped `t` and `t + 1` in delivery order
     * ([InboundPipeline.heardStamp]), so the room lists them as the board handed them over. The first delivered is the one
     * whose id sorts last: on equal stamps the room's id tie-break would list them the other way round.
     */
    @Test
    fun twoMeshtasticPostsInOneMillisecondAreListedInDeliveryOrder() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.nowMs = 9_000L
            val (first, second) = listOf(9_901L, 9_902L).sortedByDescending { FrameId.forMeshPost(0x1234abcd, it) }

            rig.pipeline.deliverMeshPost(heardPost("first", packetId = first))
            rig.pipeline.deliverMeshPost(heardPost("second", packetId = second))
            advanceUntilIdle()

            assertEquals(
                listOf(9_000L, 9_001L),
                listOf("first", "second").map { b ->
                    rig.msgMap.values
                        .single { it.body == b }
                        .sentAt
                },
            )
            assertEquals(listOf("first", "second"), rig.roomOrder(Conversations.MESHTASTIC))
        }

    /** [twoMeshtasticPostsInOneMillisecondAreListedInDeliveryOrder]'s MeshCore twin: the room's other call site. */
    @Test
    fun twoMeshcorePostsInOneMillisecondAreListedInDeliveryOrder() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.nowMs = 9_000L
            val (first, second) =
                listOf("north", "south").sortedByDescending { FrameId.forMeshcorePost(meshcoreStamp, "Bob: $it".encodeToByteArray()) }

            rig.pipeline.deliverMeshcorePost(meshcorePost(first))
            rig.pipeline.deliverMeshcorePost(meshcorePost(second))
            advanceUntilIdle()

            assertEquals(
                listOf(9_000L, 9_001L),
                listOf(first, second).map { b ->
                    rig.msgMap.values
                        .single { it.body == b }
                        .sentAt
                },
            )
            assertEquals(listOf(first, second), rig.roomOrder(Conversations.MESHCORE_PUBLIC))
        }

    @Test
    fun aMeshcorePostIsNeverAckedResolvedOrOriginated() =
        runTest {
            val rig = Rig(backgroundScope)

            rig.pipeline.deliverMeshcorePost(meshcorePost("hi"))
            advanceUntilIdle()

            assertEquals(1, rig.msgMap.size)
            assertTrue("nothing is originated for a heard post", rig.originated.isEmpty())
            assertEquals(0, rig.metrics.receipts().receiptsResent)
            assertTrue("no peer row for its speaker", rig.peerMap.isEmpty())
            // The Meshtastic room's two resolutions are never asked: a channel text names no node, and no name is ever
            // looked up (security B1).
            coVerify(exactly = 0) { rig.peers.findByLoraNode(any()) }
            assertEquals(0L, rig.metrics.meshtastic().meshPostMatched)
        }

    @Test
    fun aMeshcorePostUnderAContactsNameIsStillAStranger() =
        runTest {
            // Anyone on the key can write any name, a contact's and our own board's included.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice"))
            val notification = slot<NotifMessage>()
            coEvery { rig.notifier.notify(capture(notification), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshcorePost(meshcorePost("it's me", name = "Alice"))
            advanceUntilIdle()

            val row = rig.msgMap.values.single { it.conversationId == Conversations.MESHCORE_PUBLIC }
            assertNull(row.originPeerId)
            assertEquals("Alice", row.originName)
            // Keyed on a hash of the name (security N3): never the contact's id, never the raw name, never a face.
            assertEquals(meshcoreSpeakerKey("Alice"), notification.captured.senderId)
            assertNotEquals(alice.nodeId, notification.captured.senderId)
            assertFalse(notification.captured.senderId.contains("Alice"))
            assertTrue(notification.captured.senderId.startsWith("mc:"))
            // A contact's name is marked, never drawn bare (security review round 1).
            assertEquals(NotificationLabels.ENGLISH.claimedName.format("Alice"), notification.captured.senderName)
            assertNull("a stranger wears no face", notification.captured.avatarBytes)
        }

    @Test
    fun anUnnamedMeshcorePostNotifiesAsUnnamedNeverAsAHexNode() =
        runTest {
            val rig = Rig(backgroundScope)
            val notification = slot<NotifMessage>()
            coEvery { rig.notifier.notify(capture(notification), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshcorePost(meshcorePost("hi", name = null))
            advanceUntilIdle()

            assertNull(
                rig.msgMap.values
                    .single()
                    .originName,
            )
            assertEquals(NotificationLabels.ENGLISH.unnamed, notification.captured.senderName)
            assertEquals(meshcoreSpeakerKey(null), notification.captured.senderId)
            assertFalse(notification.captured.senderName.startsWith("!"))
        }

    @Test
    fun aMeshcorePostsNameIsModeratedWithItsWordsAndAHiddenOneNamesNobody() =
        runTest {
            // The name is the sender's own words too (security N2): the room moderator reads the line as the channel
            // carried it, and a post it flags notifies as hidden under no name.
            val rig = Rig(backgroundScope)
            val texts = mutableListOf<String>()
            val scopes = mutableListOf<Boolean>()
            rig.onClassifyText = { texts += it }
            rig.onClassifyScope = { scopes += it }
            rig.flagWhen = { it.startsWith("Slurname") }
            rig.settings.contentFilteringEnabled.value = true
            val notification = slot<NotifMessage>()
            coEvery { rig.notifier.notify(capture(notification), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshcorePost(meshcorePost("hello", name = "Slurname"))
            advanceUntilIdle()

            assertEquals(listOf("Slurname: hello"), texts)
            assertEquals(listOf(true), scopes)
            assertEquals(
                MessageEntity.MODERATION_TEXT_FLAGGED,
                rig.msgMap.values
                    .single()
                    .moderation,
            )
            assertEquals(NotificationLabels.ENGLISH.hidden, notification.captured.body)
            assertEquals(NotificationLabels.ENGLISH.unnamed, notification.captured.senderName)
        }

    /**
     * A `@[name]` token naming our own board (ADR 2026-11.gsqu's 2026-11-19 amendment) is a mention of us: stored bound to
     * our id, and notified on the Mentions channel under its speaker as the room's own notification names them — never under
     * this phone, whose id is the row's sender by convention.
     */
    @Test
    fun aMeshcorePostNamingOurBoardNotifiesAsAMentionUnderItsSpeaker() =
        runTest {
            val rig = Rig(backgroundScope)
            val mention = slot<NotifMessage>()
            coEvery { rig.notifier.notifyMention(capture(mention), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[walter] on my way", mentionedAs = "walter"))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals(listOf(Mention(rig.self.nodeId, "[walter]")), MentionStore.decode(row.mentions))
            assertEquals(meshcoreSpeakerKey("Bob"), mention.captured.senderId)
            assertEquals(NotificationLabels.ENGLISH.claimedName.format("Bob"), mention.captured.senderName)
            assertEquals("@[walter] on my way", mention.captured.body)
            assertNull("a stranger wears no face", mention.captured.avatarBytes)
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    /**
     * A post the seam marked as no mention of us notifies in its room, bound to nobody, whatever tokens its text holds:
     * the pipeline never reads the body for one (`LoraPlaneWiringTest` pins the match against the board's name).
     */
    @Test
    fun aMeshcorePostWithNoMentionOfUsNotifiesInItsRoom() =
        runTest {
            val rig = Rig(backgroundScope)

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Sam] on my way"))
            advanceUntilIdle()

            assertTrue(
                MentionStore
                    .decode(
                        rig.msgMap.values
                            .single()
                            .mentions,
                    ).isEmpty(),
            )
            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
        }

    /** A mention the filter hides says only that it is hidden, under no name, as the room's own notification does. */
    @Test
    fun aHiddenMeshcoreMentionNamesNobody() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.flagWhen = { it.startsWith("Slurname") }
            rig.settings.contentFilteringEnabled.value = true
            val mention = slot<NotifMessage>()
            coEvery { rig.notifier.notifyMention(capture(mention), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[walter] hello", name = "Slurname", mentionedAs = "walter"))
            advanceUntilIdle()

            assertEquals(NotificationLabels.ENGLISH.hidden, mention.captured.body)
            assertEquals(NotificationLabels.ENGLISH.unnamed, mention.captured.senderName)
            assertEquals(meshcoreSpeakerKey(null), mention.captured.senderId)
        }

    /**
     * Security review round 2 (the maintainer's call, 2026-11-15): every MeshCore room author is marked in the shade,
     * whatever its name matches — "You", a contact, our own board's `Knit xxxx` and a plain "Bob" alike; "Unnamed" stays
     * plain.
     */
    @Test
    fun everyMeshcoreAuthorIsMarkedInTheShade() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice"))
            val names = mutableListOf<String>()
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { names += firstArg<NotifMessage>().senderName }

            val claimed = listOf("You", "alice", "Knit 1a2b", "Bob")
            for ((i, name) in claimed.withIndex()) rig.pipeline.deliverMeshcorePost(meshcorePost("post $i", name = name))
            rig.pipeline.deliverMeshcorePost(meshcorePost("post 9", name = null))
            advanceUntilIdle()

            val claimedName = NotificationLabels.ENGLISH.claimedName
            assertEquals(claimed.map { claimedName.format(it) } + NotificationLabels.ENGLISH.unnamed, names)
        }

    /**
     * ADR 2026-11.y4pc on the Stage 6 room: the shade's person is the author's name as this phone shows names, so one the
     * name screen hides is "Unnamed" while Content filtering is on, never the quoted name, and the post's words still
     * notify (the words' filter passed them). The label index is built as `PeerRepository` builds it, screened exactly
     * while the toggle is on; the row keeps the name as it came either way.
     */
    @Test
    fun aMeshcoreAuthorTheNameScreenHidesNotifiesAsUnnamedUntilFilteringIsOff() =
        runTest {
            val rig = Rig(backgroundScope)
            val names = ShippedWordList.shownNames()
            coEvery { rig.peers.labelIndex() } answers {
                val presenter = if (rig.settings.contentFilteringEnabled.value) names.person else NamePresenter.AS_STORED
                PeerLabels.index(rig.peerMap.values.map { peer -> peer.nodeId to peer.name }, presenter = presenter)
            }
            val posted = mutableListOf<NotifMessage>()
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { posted += firstArg<NotifMessage>() }

            rig.pipeline.deliverMeshcorePost(meshcorePost("hello", name = ShippedWordList.FLAGGED_NAME))
            advanceUntilIdle()
            rig.settings.contentFilteringEnabled.value = false
            rig.pipeline.deliverMeshcorePost(meshcorePost("again", name = ShippedWordList.FLAGGED_NAME))
            advanceUntilIdle()

            val texts = NotificationLabels.ENGLISH
            assertEquals(
                listOf("hello" to texts.unnamed, "again" to texts.claimedName.format(ShippedWordList.FLAGGED_NAME)),
                posted.map { it.body to it.senderName },
            )
            // The Person key is the shown name's (security review of the rebase merge): a hidden author shares the
            // unnamed key, so no hash of the hidden name reaches the notification store.
            assertEquals(
                listOf(meshcoreSpeakerKey(null), meshcoreSpeakerKey(ShippedWordList.FLAGGED_NAME)),
                posted.map { it.senderId },
            )
            assertEquals(
                "never rewritten on the row",
                listOf(ShippedWordList.FLAGGED_NAME, ShippedWordList.FLAGGED_NAME),
                rig.msgMap.values.map { it.originName },
            )
        }

    /**
     * Security review round 1 (finding 3): a bridged board room takes no tapback, and its rows' ids anyone can derive
     * from the air, our own post's included. A Knit identity's reaction to one is refused and counted, in either room, and
     * nothing notifies.
     */
    @Test
    fun aReactionToABridgedRoomRowIsRefusedAndCounted() =
        runTest {
            val rig = Rig(backgroundScope)
            val carol = party()
            rig.pin(carol)
            rig.ownMessage("mc-own", conversationId = Conversations.MESHCORE_PUBLIC)
            rig.msgMap["mc-heard"] =
                MessageEntity(
                    id = "mc-heard",
                    senderId = rig.self.nodeId,
                    conversationId = Conversations.MESHCORE_PUBLIC,
                    body = "hi",
                    sentAt = 1L,
                    originNode = MeshPostOrigin.MESHCORE_NODE,
                )
            rig.ownMessage("mt-own", conversationId = Conversations.MESHTASTIC)

            for (id in listOf("mc-own", "mc-heard", "mt-own")) rig.deliver(carol, rig.reaction(carol, messageId = id, emoji = "👍"))

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertEquals(3L, rig.drops(DropReason.REACTION_OUTSIDE_THREAD))
        }

    // --- Quoted replies in the MeshCore room (ADR 2026-11.gsqu's 2026-12-05 amendment) ---

    /** Backs [MessageRepository.newestIn] with [Rig.msgMap] as the real query answers it: one room's rows, newest first. */
    private fun Rig.backMeshcoreRoom() {
        coEvery { messages.newestIn(any(), any()) } answers {
            val room = firstArg<String>()
            msgMap.values
                .filter { row -> row.conversationId == room }
                .sortedWith(compareByDescending<MessageEntity> { row -> row.sentAt }.thenByDescending { row -> row.id })
                .take(secondArg())
        }
    }

    /** One of our own posts in the MeshCore room, as [MeshManager.sendPublicPost] stores it. */
    private fun Rig.ownMeshcoreRow(
        id: String,
        body: String,
        neverSent: Boolean = false,
    ) {
        msgMap[id] =
            MessageEntity(
                id = id,
                senderId = self.nodeId,
                conversationId = Conversations.MESHCORE_PUBLIC,
                body = body,
                sentAt = 1L,
                pendingKey = neverSent,
            )
    }

    private fun Rig.meshcoreRowWithBody(body: String): MessageEntity = msgMap.values.single { it.body == body }

    @Test
    fun aMeshcoreQuotedReplyKeepsItsWordsAndPlacesOnTheHeardPostItQuotes() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            val notification = slot<NotifMessage>()
            coEvery { rig.notifier.notify(capture(notification), any(), any(), any(), any()) } returns Unit
            rig.pipeline.deliverMeshcorePost(meshcorePost("Heading to the trailhead now", name = "Alice", stamp = 1))
            advanceUntilIdle()
            val original = rig.meshcoreRowWithBody("Heading to the trailhead now")

            // A token that names Alice only by NameKey, so the stored name can only be the held post's.
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[ALICE]\n>Heading to..\nNice!", name = "Bob", stamp = 2))
            advanceUntilIdle()

            val reply = rig.meshcoreRowWithBody("Nice!")
            assertEquals(original.id, reply.replyToId)
            assertEquals("named as the held post was heard, never by the token", "Alice", reply.replyToAuthor)
            assertEquals("", reply.replyToAuthorId)
            assertEquals("rebuilt from the held post", "Heading to the trailhead now", reply.replyToSnippet)
            assertEquals(MessageEntity.REPLY_VERIFIED, reply.replyCheck)
            assertFalse(reply.replyToFlagged)
            val aired = "Bob: @[ALICE]\n>Heading to..\nNice!".encodeToByteArray()
            assertEquals("the row id is still the aired text's", FrameId.forMeshcorePost(2, aired), reply.id)
            assertEquals("the shade reads the words", "Nice!", notification.captured.body)
        }

    /** A placed quote of a reply reads the reply's words, past the name that reply addressed, as MeshCore One's preview does. */
    @Test
    fun aPlacedMeshcoreQuoteOfAReplyLeavesItsTokenOut() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Pacheco] try the download on Apple app store", name = "Ann", stamp = 1))
            advanceUntilIdle()

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Ann]\n>try the do..\nMeshtrax?", stamp = 2))
            advanceUntilIdle()

            val reply = rig.meshcoreRowWithBody("Meshtrax?")
            assertEquals(rig.meshcoreRowWithBody("@[Pacheco] try the download on Apple app store").id, reply.replyToId)
            assertEquals("try the download on Apple app store", reply.replyToSnippet)
        }

    @Test
    fun aMeshcoreQuoteOfOurOwnPostPlacesOnlyWhenItIsAddressedToOurBoard() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            rig.ownMeshcoreRow("own", "Heading to the trailhead")
            val mention = slot<NotifMessage>()
            coEvery { rig.notifier.notifyMention(capture(mention), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[walter]\n>Heading to..\nsee you", mentionedAs = "walter", stamp = 2))
            advanceUntilIdle()
            val toUs = rig.meshcoreRowWithBody("see you")
            assertEquals("own", toUs.replyToId)
            assertEquals(rig.self.nodeId, toUs.replyToAuthorId)
            assertEquals("still a mention of us, worded as its words", "see you", mention.captured.body)

            // The same token, but the seam read no mention of our board in it: a namesake's, never placed on ours.
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[walter]\n>Heading to..\nme too", stamp = 3))
            advanceUntilIdle()
            assertEquals("", rig.meshcoreRowWithBody("me too").replyToId)
        }

    /** Security design pass, N2: a post of ours marked never sent was seen by no one, so no quote names it. */
    @Test
    fun aMeshcoreQuoteNeverPlacesOnOurPostThatNeverAired() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            rig.ownMeshcoreRow("unsent", "Heading to the trailhead", neverSent = true)

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[walter]\n>Heading to..\nsee you", mentionedAs = "walter", stamp = 2))
            advanceUntilIdle()

            assertEquals("", rig.meshcoreRowWithBody("see you").replyToId)
        }

    /** Security design pass, B2 and N3: a quote placed nowhere keeps the sender's words and name, cleaned, and is screened alone. */
    @Test
    fun aMeshcoreQuotePlacedNowhereKeepsTheSendersWordsCleanedAndScreenedAlone() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            val screened = mutableListOf<String>()
            rig.onClassifyText = { screened += it }
            rig.flagWhen = { it == "Heading to" }

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Al\u202Eice]\n>Heading to..\nNice!", stamp = 2))
            advanceUntilIdle()

            val reply = rig.meshcoreRowWithBody("Nice!")
            assertEquals("an empty id that jumps nowhere", "", reply.replyToId)
            assertEquals("Alice", reply.replyToAuthor)
            assertEquals("", reply.replyToAuthorId)
            assertEquals("Heading to…", reply.replyToSnippet)
            assertEquals(MessageEntity.REPLY_UNCHECKED, reply.replyCheck)
            assertTrue("the quote alone was flagged", reply.replyToFlagged)
            assertTrue("screened with the post", screened.any { it == "Bob: @[Al\u202Eice]\n>Heading to..\nNice!" })
        }

    @Test
    fun aMeshcoreQuoteOfAFlaggedPostCarriesThatPostsVerdictAndKeepsItsWords() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            rig.flagWhen = { it == "Alice: something vile here" }
            rig.pipeline.deliverMeshcorePost(meshcorePost("something vile here", name = "Alice", stamp = 1))
            advanceUntilIdle()

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]\n>something..\nugh", stamp = 2))
            advanceUntilIdle()

            val reply = rig.meshcoreRowWithBody("ugh")
            assertTrue(reply.replyToId!!.isNotEmpty())
            assertTrue(reply.replyToFlagged)
            assertEquals("the reader's filter decides whether they show", "something vile here", reply.replyToSnippet)
        }

    /** A reply placed on a flagged post is hidden in the shade too, while Content filtering is on: one predicate for both. */
    @Test
    fun aMeshcoreQuoteOfAFlaggedPostHidesItsNotification() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            rig.settings.contentFilteringEnabled.value = true
            rig.flagWhen = { it == "Alice: something vile here" }
            val lines = mutableListOf<NotifMessage>()
            coEvery { rig.notifier.notify(capture(lines), any(), any(), any(), any()) } returns Unit
            rig.pipeline.deliverMeshcorePost(meshcorePost("something vile here", name = "Alice", stamp = 1))
            advanceUntilIdle()

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]\n>something..\nugh", stamp = 2))
            advanceUntilIdle()

            assertTrue(rig.meshcoreRowWithBody("ugh").replyToFlagged)
            assertEquals(listOf(NotificationLabels.ENGLISH.hidden, NotificationLabels.ENGLISH.hidden), lines.map { it.body })
        }

    @Test
    fun twoPostsAMeshcoreQuoteFitsLeaveItPlacedNowhere() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            rig.pipeline.deliverMeshcorePost(meshcorePost("Heading to the trailhead", name = "Alice", stamp = 1))
            rig.pipeline.deliverMeshcorePost(meshcorePost("Heading to the bar", name = "alice", stamp = 2))
            advanceUntilIdle()

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]\n>Heading to..\nNice!", stamp = 3))
            advanceUntilIdle()

            assertEquals("", rig.meshcoreRowWithBody("Nice!").replyToId)
        }

    @Test
    fun aMeshcoreQuoteWithNoWordsStaysItsText() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]\n>Heading to.."))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals("@[Alice]\n>Heading to..", row.body)
            assertNull(row.replyToId)
        }

    @Test
    fun aReplayOfAMeshcoreQuotedReplyIsNotPlacedOrScreenedAgain() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreRoom()
            val screened = mutableListOf<String>()
            rig.onClassifyText = { screened += it }
            val post = meshcorePost("@[Alice]\n>Heading to..\nNice!", stamp = 2)

            rig.pipeline.deliverMeshcorePost(post)
            rig.pipeline.deliverMeshcorePost(post)
            advanceUntilIdle()

            assertEquals(1, rig.msgMap.size)
            assertEquals(1, screened.count { it == "Heading to" })
            coVerify(exactly = 1) { rig.messages.newestIn(any(), any()) }
        }

    // --- MeshCore One reactions in the MeshCore room (ADR 2026-11.gsqu's 2026-11-21 amendment) ---

    /**
     * Backs the two reads the reaction branch makes with the rig's own state: [ReactionRepository.meshcoreTagged] over
     * [Rig.msgMap] as the real query answers it (the room's rows carrying the tag, by id, at most two), and
     * [ReactionRepository.applyMeshcore] over the returned map with the repository's last-writer-wins answer.
     */
    private fun Rig.backMeshcoreReactions(): MutableMap<Pair<String, String>, ReactionEntity> {
        val held = ConcurrentHashMap<Pair<String, String>, ReactionEntity>()
        coEvery { reactions.meshcoreTagged(any()) } answers {
            val tag = firstArg<String>()
            msgMap.values
                .filter { row -> row.meshcoreTag == tag && row.conversationId == Conversations.MESHCORE_PUBLIC }
                .sortedBy { row -> row.id }
                .take(2)
        }
        coEvery { reactions.applyMeshcore(any()) } answers {
            val next = firstArg<ReactionEntity>()
            val key = next.messageId to next.reactorNodeId
            val current = held[key]
            if (current != null && next.updatedAt <= current.updatedAt) {
                ReactionRepository.MeshcoreApplied(changed = false, evicted = 0)
            } else {
                held[key] = next
                ReactionRepository.MeshcoreApplied(changed = current?.emoji != next.emoji, evicted = 0)
            }
        }
        return held
    }

    /** A post heard in the MeshCore room carrying MeshCore One's reaction [tag]. */
    private fun Rig.heardMeshcoreRow(
        id: String,
        tag: String,
    ) {
        msgMap[id] =
            MessageEntity(
                id = id,
                senderId = self.nodeId,
                conversationId = Conversations.MESHCORE_PUBLIC,
                body = "see you at the trailhead",
                sentAt = 1L,
                originNode = MeshPostOrigin.MESHCORE_NODE,
                originName = "Alice",
                meshcoreTag = tag,
            )
    }

    @Test
    fun aHeardMeshcorePostKeepsTheTagThePlaneComputed() =
        runTest {
            val rig = Rig(backgroundScope)

            rig.pipeline.deliverMeshcorePost(meshcorePost("anyone around?", tag = "b45pc4ek"))
            advanceUntilIdle()

            assertEquals(
                "b45pc4ek",
                rig.msgMap.values
                    .single()
                    .meshcoreTag,
            )
        }

    @Test
    fun aMeshcoreOneReactionLandsOnTheTaggedPostUnderItsClaimedNameAndWritesNoRow() =
        runTest {
            val rig = Rig(backgroundScope)
            val held = rig.backMeshcoreReactions()
            rig.heardMeshcoreRow("mc-heard", tag = "b45pc4ek")
            rig.heardMeshcoreRow("mc-other", tag = "0123abcd")

            // The token names "Alice", but the tag, not the name, places it; both orders MeshCore One has sent.
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]👍\nb45pc4ek", name = "Bob"))
            rig.pipeline.deliverMeshcorePost(meshcorePost("🎉@[Someone]\n0123ABCD", name = "Carol"))
            advanceUntilIdle()

            assertEquals("never a row of its own", setOf("mc-heard", "mc-other"), rig.msgMap.keys)
            assertEquals("👍", held["mc-heard" to "mc:Bob"]?.emoji)
            assertEquals("🎉", held["mc-other" to "mc:Carol"]?.emoji)
            assertEquals(2, held.size)
            // A heard post is nobody's words of ours: nothing notifies.
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aMeshcoreOneReactionNamingNoHeldPostOrTwoIsDroppedQuietly() =
        runTest {
            val rig = Rig(backgroundScope)
            val held = rig.backMeshcoreReactions()
            rig.heardMeshcoreRow("mc-a", tag = "b45pc4ek")
            rig.heardMeshcoreRow("mc-b", tag = "b45pc4ek") // a tag is 40 bits over public inputs: two can share one

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]👍\nb45pc4ek"))
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]👍\nzzzzzzzz"))
            advanceUntilIdle()

            assertEquals(2L, rig.drops(DropReason.MESHCORE_REACTION_UNPLACED))
            assertTrue("nothing placed", held.isEmpty())
            assertEquals("and never drawn as text", setOf("mc-a", "mc-b"), rig.msgMap.keys)
        }

    @Test
    fun aMeshcoreOneReactionUnnamedUnderOurBoardsNameOrFlaggedIsRefused() =
        runTest {
            val rig = Rig(backgroundScope)
            val held = rig.backMeshcoreReactions()
            rig.heardMeshcoreRow("mc-heard", tag = "b45pc4ek")
            rig.flagWhen = { it.startsWith("Slurname") }

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]👍\nb45pc4ek", name = null))
            // Our own reaction re-aired after the board's seen ring forgot it, or a namesake: either way never a stranger's.
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]👍\nb45pc4ek", name = "Knit 1a2b", underOwnName = true))
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]👍\nb45pc4ek", name = "Slurname"))
            advanceUntilIdle()

            assertEquals(3L, rig.drops(DropReason.MESHCORE_REACTION_REFUSED))
            assertTrue(held.isEmpty())
            assertEquals(setOf("mc-heard"), rig.msgMap.keys)
            // The neighbour: the same reaction under an ordinary name is placed.
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]👍\nb45pc4ek", name = "Bob"))
            advanceUntilIdle()
            assertEquals("👍", held["mc-heard" to "mc:Bob"]?.emoji)
        }

    @Test
    fun anExactEchoOfOurOwnMeshcoreReactionIsRefusedWhateverOurBoardIsNamedNow() =
        runTest {
            // Our board renamed since we reacted: the echo comes back under the old name, which no longer reads as ours.
            val rig = Rig(backgroundScope)
            val held = rig.backMeshcoreReactions()
            rig.heardMeshcoreRow("mc-heard", tag = "b45pc4ek")
            val echo = meshcorePost("@[Alice]👍\nb45pc4ek", name = "Old Name")
            rig.pipeline.noteOwnMeshcoreReaction(FrameId.forMeshcorePost(echo.timestampSecs, echo.raw))

            rig.pipeline.deliverMeshcorePost(echo)
            advanceUntilIdle()

            assertEquals(1L, rig.drops(DropReason.MESHCORE_REACTION_REFUSED))
            assertTrue(held.isEmpty())
            // The neighbour: the same words from someone else, another stamp, are a stranger's and land.
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Alice]👍\nb45pc4ek", name = "Old Name", stamp = meshcoreStamp + 1))
            advanceUntilIdle()
            assertEquals("👍", held["mc-heard" to "mc:Old Name"]?.emoji)
        }

    @Test
    fun aMeshcoreOneReactionToOurOwnPostNotifiesOnceAcrossTheBoardsReplay() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.backMeshcoreReactions()
            rig.ownMessage("mc-own", conversationId = Conversations.MESHCORE_PUBLIC)
            rig.msgMap["mc-own"] = rig.msgMap.getValue("mc-own").copy(meshcoreTag = "b45pc4ek")
            val notifications = mutableListOf<NotifMessage>()
            coEvery { rig.notifier.notify(capture(notifications), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Knit 1a2b]👍\nb45pc4ek", name = "Bob"))
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Knit 1a2b]👍\nb45pc4ek", name = "Bob")) // the offline-queue replay
            advanceUntilIdle()

            val line = notifications.single()
            assertEquals("one line per post, replaced by the newest", meshcoreReactionKey("mc-own"), line.key)
            // Worn as the room's posts wear their speakers: keyed on the name's hash, quoted and marked, no face.
            assertEquals(meshcoreSpeakerKey("Bob"), line.senderId)
            assertEquals(NotificationLabels.ENGLISH.claimedName.format("Bob"), line.senderName)
            assertNull(line.avatarBytes)
            assertTrue(line.body, line.body.contains("👍"))

            // A second name replaces the line in place: the same key, never a line each.
            rig.pipeline.deliverMeshcorePost(meshcorePost("@[Knit 1a2b]🎉\nb45pc4ek", name = "Carol"))
            advanceUntilIdle()
            assertEquals(listOf(meshcoreReactionKey("mc-own")), notifications.drop(1).map { it.key })
        }

    @Test
    fun theBoardReplayingAMeshcorePostWritesOneRowAndNotifiesOnce() =
        runTest {
            val rig = Rig(backgroundScope)
            var notified = 0
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { notified += 1 }

            rig.pipeline.deliverMeshcorePost(meshcorePost("hi"))
            rig.pipeline.deliverMeshcorePost(meshcorePost("hi"))
            advanceUntilIdle()

            assertEquals(1, rig.msgMap.size)
            assertEquals(1, notified)
        }

    @Test
    fun aReplayRacingALiveCopyAtConnectNotifiesOnceInEitherRoom() =
        runTest {
            // At connect the board's offline queue can hand up a post while a live copy of it lands: each on its own
            // coroutine (security N9). Both read no row, and the moderator's inference is a suspension between that
            // read and the write — without the heard-post lock both notify.
            val rig = Rig(backgroundScope)
            rig.onClassifyText = { yield() }
            var notified = 0
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { notified += 1 }

            launch { rig.pipeline.deliverMeshcorePost(meshcorePost("hi")) }
            launch { rig.pipeline.deliverMeshcorePost(meshcorePost("hi")) }
            launch { rig.pipeline.deliverMeshPost(heardPost("hi")) }
            launch { rig.pipeline.deliverMeshPost(heardPost("hi")) }
            advanceUntilIdle()

            assertEquals(2, rig.msgMap.size)
            assertEquals("one notification per post, whichever copy won", 2, notified)
        }

    @Test
    fun ourOwnMeshcorePostReAiredLandsOnOurRowAndNeverNotifies() =
        runTest {
            // The board marks our flood seen at origination, but its 160-entry ring forgets: a repeater's re-air then
            // reaches us as a stranger's post named after our board. Our row was written under the same id (the stamp
            // fixed at enqueue, `Knit xxxx: ` + the text), so it dedups there — never by the name.
            val rig = Rig(backgroundScope)
            val raw = "Knit 1a2b: hello mesh".encodeToByteArray()
            val own =
                MessageEntity(
                    id = FrameId.forMeshcorePost(meshcoreStamp, raw),
                    senderId = rig.self.nodeId,
                    conversationId = Conversations.MESHCORE_PUBLIC,
                    body = "hello mesh",
                    sentAt = 7L,
                    receivedVia = DeliveryPlane.LoRa.code,
                )
            rig.msgMap[own.id] = own
            var notified = 0
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { notified += 1 }

            rig.pipeline.deliverMeshcorePost(meshcorePost("hello mesh", name = "Knit 1a2b", raw = raw))
            advanceUntilIdle()

            assertEquals(own, rig.msgMap.values.single())
            assertEquals(0, notified)
        }

    // --- The commons door (docs/SPOOL_PROTOCOL.md §7.4) ---

    private val room = Conversations.commonsIdFor("ab".repeat(32))

    private fun commonsEnv(
        author: Party,
        id: String,
        body: String,
    ): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.COMMONS,
            id = id,
            senderId = author.nodeId,
            sentAt = 7L,
            payload = WireCodec.encodePayload(CommonsPost(scope = ByteArray(32) { 0xab.toByte() }, chat = ChatContent(body = body))),
        )

    @Test
    fun aCommonsPostIsARoomPostOverTheInternetFromItsRealAuthor() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, name = "Alice"))
            val scopes = mutableListOf<Boolean>()
            rig.onClassifyScope = { scopes += it }
            val notification = slot<NotifMessage>()
            val conversation = slot<NotifConversation>()
            coEvery { rig.notifier.notify(capture(notification), capture(conversation), any(), any(), any()) } returns Unit

            rig.pipeline.deliverCommonsPost(commonsEnv(alice, "cp1", "dinner at 7?"), ChatContent(body = "dinner at 7?"), room)
            advanceUntilIdle()

            val row = checkNotNull(rig.msgMap["cp1"])
            assertEquals(room, row.conversationId)
            assertEquals("the author is the pinned peer, not this phone", alice.nodeId, row.senderId)
            assertEquals(DeliveryPlane.Internet, row.receivedPlane)
            assertNull("no Meshtastic origin — the name comes from the peer row", row.originNode)
            assertEquals(listOf(true), scopes) // room moderation
            assertTrue("the post itself never leaves for the radios", rig.originated.none { it.type == FrameType.COMMONS })
            assertEquals("Alice", notification.captured.senderName)
            assertEquals(ConversationKind.COMMONS, conversation.captured.kind)
            assertNull("the operator set no name, so the notifier titles it generically", conversation.captured.title)
            // A second delivery of the same signed post (a reconnect re-pull) is a no-op: one row, one notification.
            rig.pipeline.deliverCommonsPost(commonsEnv(alice, "cp1", "dinner at 7?"), ChatContent(body = "dinner at 7?"), room)
            advanceUntilIdle()
            assertEquals(1, rig.msgMap.size)
            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aCommonsPostTicksItsAuthorTheGroupWayNeverThroughTheRoom() =
        runTest {
            // The author is absent from the radios and sealed-capable, as a commons member usually is: the
            // tick batches, then escalates into ONE sealed receipt DM to the author — which rides the pair's
            // own DM scope over the relay. Nothing is ever put into the room's scope for it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val escalated = mutableListOf<Pair<String, List<String>>>()
            rig.canSealTick = { true }
            rig.originateTickHook = { authorId, ids ->
                escalated += authorId to ids
                true
            }

            rig.pipeline.deliverCommonsPost(commonsEnv(alice, "cp1", "dinner at 7?"), ChatContent(body = "dinner at 7?"), room)
            advanceUntilIdle()
            assertTrue("no unicast tick while the batch debounces", rig.originated.none { it.type == FrameType.RECEIPT })
            assertTrue(escalated.isEmpty())

            rig.ackNowMs += AckSync.TICK_BATCH_DEBOUNCE_MS + 1
            rig.ackSync.retryPending()

            assertEquals(listOf(alice.nodeId to listOf("cp1")), escalated)
        }

    /** The commons half of the per-chat mute's mention rule (ADR 2026-11.sp7k), driven through the room's own door. */
    @Test
    fun aMutedCommonsStillNotifiesAMentionOfUsByNameAndNothingElse() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.muted.value = mapOf(room to ChatMutes.ALWAYS)

            rig.pipeline.deliverCommonsPost(commonsEnv(alice, "cp1", "dinner at 7?"), ChatContent(body = "dinner at 7?"), room)
            advanceUntilIdle()
            assertNotNull("a muted room still stores the post", rig.msgMap["cp1"])
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }

            val mention = ChatContent(body = "@Me you in?", mentions = listOf(Mention(nodeId = rig.self.nodeId, name = "Me")))
            rig.pipeline.deliverCommonsPost(commonsEnv(alice, "cp2", "@Me you in?"), mention, room)
            advanceUntilIdle()
            coVerify(exactly = 1) { rig.notifier.notifyMention(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aCommonsPostFromABlockedMemberWritesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.pipeline.deliverCommonsPost(commonsEnv(alice, "cp1", "hi"), ChatContent(body = "hi"), room)
            advanceUntilIdle()

            assertTrue(rig.msgMap.isEmpty())
        }

    private fun commonsReaction(
        author: Party,
        id: String,
        messageId: String,
        emoji: String?,
    ): Pair<RelayEnvelope, CommonsPost> {
        val post = CommonsPost(scope = ByteArray(32) { 0xab.toByte() }, reaction = ReactionContent(messageId, emoji))
        return RelayEnvelope(
            type = FrameType.COMMONS,
            id = id,
            senderId = author.nodeId,
            sentAt = 7L,
            payload = WireCodec.encodePayload(post),
        ) to post
    }

    @Test
    fun aCommonsAttachmentKeepsItsNameAndIsNeverWantedOverTheRadios() =
        runTest {
            // Its bytes live on the room's relay alone (§7.4): the room's own pass fetches them, never a blob ask.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val file =
                ChatContent(
                    body = "menu",
                    attachmentHash = "ab".repeat(32),
                    attachmentMime = "application/pdf",
                    attachmentName = "menu.pdf",
                    attachmentKey = "a2V5",
                )

            rig.pipeline.deliverCommonsPost(commonsEnv(alice, "cp1", "menu"), file, room)
            advanceUntilIdle()

            val row = checkNotNull(rig.msgMap["cp1"])
            assertEquals("ab".repeat(32), row.attachmentHash)
            assertEquals("application/pdf", row.attachmentMime)
            assertEquals("menu.pdf", row.attachmentName)
            assertEquals("its own key, from inside the room's seal", "a2V5", row.attachmentKey)
            coVerify(exactly = 0) { rig.blobExchange.want(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun aNearbyRoomPostCannotNameOrKeyItsAttachment() =
        runTest {
            // The cleartext name and key are commons fields; the Nearby room takes no files and seals nothing.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val post =
                ChatContent(
                    body = "pic",
                    attachmentHash = "cd".repeat(32),
                    attachmentMime = "image/webp",
                    attachmentName = "x.exe",
                    attachmentKey = "a2V5",
                )

            rig.deliver(
                alice,
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "r1",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    payload = WireCodec.encodePayload(post),
                ),
            )
            advanceUntilIdle()

            val row = checkNotNull(rig.msgMap["r1"])
            assertNull(row.attachmentName)
            assertNull("the Nearby room is key-less by design", row.attachmentKey)
        }

    /**
     * The room's composer offers no mic and no paperclip, and nothing screens a voice note or a file, so one a modified
     * client names in a room post is dropped from the row whole: the words land, the attachment is never pulled.
     */
    @Test
    fun aNearbyRoomPostsVoiceNoteOrFileIsDroppedFromItsRowAndNeverPulled() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            fun post(
                id: String,
                hash: String,
                mime: String,
            ) = RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = alice.nodeId,
                sentAt = 5L,
                payload =
                    WireCodec.encodePayload(
                        ChatContent(body = "listen", attachmentHash = hash, attachmentMime = mime, attachmentSize = 4_000L),
                    ),
            )

            rig.deliver(alice, post("r1", "aa".repeat(32), "audio/aac"))
            rig.deliver(alice, post("r2", "bb".repeat(32), "application/pdf"))
            advanceUntilIdle()

            for (id in listOf("r1", "r2")) {
                val row = checkNotNull(rig.msgMap[id])
                assertEquals("listen", row.body)
                assertNull(row.attachmentHash)
                assertNull(row.attachmentMime)
                assertNull(row.attachmentSize)
            }
            coVerify(exactly = 0) { rig.blobExchange.want(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    /**
     * A room post that was only a voice note has nothing left to draw once the note is dropped, so it keeps no row (no
     * empty bubble), yet its author's tick still goes back, as a blocked sender's does. A post with words beside the
     * note keeps them (the test above).
     */
    @Test
    fun aRoomPostThatWasOnlyAVoiceNoteKeepsNoRowAndIsStillAcked() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, verified = true, updatedAt = 1L)
            val acksToAlice = recordFramesSentTo(rig, alice)

            rig.deliver(alice, rig.attachmentChat(alice, id = "v1", attachmentHash = "aa".repeat(32), mime = VoiceAudio.MIME))
            rig.deliver(alice, rig.attachmentChat(alice, id = "p1", attachmentHash = "bb".repeat(32), mime = "image/jpeg"))
            advanceUntilIdle()

            assertNull(rig.msgMap["v1"])
            assertNotNull("the control lands", rig.msgMap["p1"])
            assertTrue(
                "the dropped post's tick never went back",
                acksToAlice.any { it.type == FrameType.RECEIPT && WireCodec.decodePayload<ReceiptContent>(it.payload)?.ackId == "v1" },
            )
            // The dropped note never reaches the shade, and is never pulled; the stripped attachment alone also holds
            // these two, so they guard against the strip regressing rather than proving the row is gone.
            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.blobExchange.want("aa".repeat(32), any(), any(), any(), any(), any(), any(), any(), any()) }
        }

    /** A carrier never pulls the voice note a room post names: no row on any Knit will want it (RoomAttachments). */
    @Test
    fun aCarriedRoomPostsVoiceNoteIsNeverPulled() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()

            rig.pipeline.onCarriedFrame(rig.attachmentChat(alice, id = "a1", attachmentHash = "note", mime = "audio/aac"))
            rig.pipeline.onCarriedFrame(rig.attachmentChat(alice, id = "a2", attachmentHash = "pic", mime = "image/jpeg"))

            coVerify(exactly = 0) { rig.blobExchange.want("note", any(), any(), any(), any(), any(), any(), any(), any()) }
            coVerify { rig.blobExchange.want("pic", alice.nodeId, null, null, until = null, untilKnown = any()) }
        }

    @Test
    fun aCommonsReactionAppliesOnTheFramesSentAtAndNotifiesOnMyPost() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = room)

            val (env, post) = commonsReaction(alice, "cr1", messageId = "mine", emoji = "👍")
            rig.pipeline.deliverCommons(env, post, room)
            advanceUntilIdle()

            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("mine", alice.nodeId, "👍", 7L)) }
            assertEquals(reactionNotificationKey("mine", alice.nodeId), rig.postedLines().single().key)
            assertTrue("a commons reaction never leaves for the radios", rig.originated.isEmpty())
        }

    @Test
    fun aCommonsReactionReachesOnlyItsRoomsPostsAndKeepsOneNotHeldYet() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("dm1", conversationId = alice.nodeId)

            // An id from another thread is someone naming it from elsewhere: dropped.
            val (elsewhere, elsewherePost) = commonsReaction(alice, "cr1", messageId = "dm1", emoji = "👍")
            rig.pipeline.deliverCommons(elsewhere, elsewherePost, room)
            // A post the unordered listing has not brought yet: kept, for the row to join when it lands.
            val (early, earlyPost) = commonsReaction(alice, "cr2", messageId = "later", emoji = "🎉")
            rig.pipeline.deliverCommons(early, earlyPost, room)
            advanceUntilIdle()

            coVerify(exactly = 0) { rig.reactions.apply(match { it.messageId == "dm1" }) }
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("later", alice.nodeId, "🎉", 7L)) }
        }

    @Test
    fun aCommonsReactionFromABlockedMemberOrWithARefusedEmojiWritesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            rig.settings.blocked.value = setOf(alice.nodeId)

            val (blocked, blockedPost) = commonsReaction(alice, "cr1", messageId = "m1", emoji = "👍")
            rig.pipeline.deliverCommons(blocked, blockedPost, room)
            val (oversized, oversizedPost) = commonsReaction(bob, "cr2", messageId = "m1", emoji = "👍".repeat(17))
            rig.pipeline.deliverCommons(oversized, oversizedPost, room)
            advanceUntilIdle()

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
        }

    @Test
    fun aCommonsFrameMetOnARadioIsNeverDelivered() =
        runTest {
            // The spool door is the only way in; a stray copy on a link — pinned author or not — is relayed
            // like any unknown type and delivered by nobody, and an unpinned one costs no park slot either.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.deliver(alice, commonsEnv(alice, "cp1", "hi"))
            val mallory = party()
            rig.deliver(mallory, commonsEnv(mallory, "cp2", "hi"))
            advanceUntilIdle()

            assertTrue(rig.msgMap.isEmpty())
            assertEquals(1L, rig.drops(DropReason.NO_SENDER_KEY))
            assertTrue("not parked: nothing would replay it", rig.pendingInbound.release(mallory.nodeId).isEmpty())
        }

    @Test
    fun aHeardPostIsModeratedAsAPublicRoom() =
        runTest {
            // Its authors are strangers by definition and nothing screens them before they reach the air, so
            // it takes the room moderator (the lexical profanity pass on top of the ML one) — the same
            // `isRoom = true` Nearby gets, which is what `Conversations.isPublicRoom` is for.
            val rig = Rig(backgroundScope)
            val scopes = mutableListOf<Boolean>()
            rig.onClassifyScope = { scopes += it }

            rig.pipeline.deliverMeshPost(heardPost("hi"))
            advanceUntilIdle()

            assertEquals(listOf(true), scopes)
        }

    @Test
    fun aReServedMessageIsNotClassifiedAgain() =
        runTest {
            // The verdict lands on the row and the exists-gated persist discards the row for a re-served
            // frame, so a second delivery — the other radio, a custody re-serve, a restart that emptied the
            // SeenSet — used to buy a full ML inference for nothing, queued behind every real one.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val scopes = mutableListOf<Boolean>()
            rig.onClassifyScope = { scopes += it }

            rig.deliver(alice, rig.broadcastChat(alice, id = "b1", body = "hello room"))
            rig.deliver(alice, rig.broadcastChat(alice, id = "b1", body = "hello room"))

            assertEquals("hello room", rig.msgMap["b1"]?.body)
            assertEquals(listOf(true), scopes)
        }

    @Test
    fun theBoardReplayingAPacketWritesOneRowAndNotifiesOnce() =
        runTest {
            // The firmware replays the packets it queued while the phone was away. The derived row id makes
            // the second hearing a no-op on the exists-gate, and `isNew` keeps the notification to the first.
            val rig = Rig(backgroundScope)
            var notified = 0
            coEvery { rig.notifier.notify(any(), any(), any(), any(), any()) } answers { notified += 1 }

            rig.pipeline.deliverMeshPost(heardPost("hi"))
            rig.pipeline.deliverMeshPost(heardPost("hi"))
            advanceUntilIdle()

            assertEquals(1, rig.msgMap.size)
            assertEquals(1, notified)
        }

    @Test
    fun aProfileCarryingABoardNodeStoresItOnThePeerAndAClearedOneRemovesIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()

            rig.deliver(alice, rig.profile(alice, sentAt = 10L, loraNode = 0x1234abcdL))
            assertEquals(0x1234abcdL, checkNotNull(rig.peerMap[alice.nodeId]).loraNode)

            // Absent on a newer profile clears it — an unpaired or handed-on board is unsaid by omission.
            rig.deliver(alice, rig.profile(alice, sentAt = 11L))
            assertNull(checkNotNull(rig.peerMap[alice.nodeId]).loraNode)
        }

    @Test
    fun aHeardPostFromAContactsBoardIsAttributedToThatContactAtIngest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, name = "Alice", loraNode = 0x1234abcdL))
            val notification = slot<NotifMessage>()
            coEvery { rig.notifier.notify(capture(notification), any(), any(), any(), any()) } returns Unit

            rig.pipeline.deliverMeshPost(heardPost("hi", node = 0x1234abcdL, name = "Knit abcd"))
            advanceUntilIdle()

            val row = rig.msgMap.values.single()
            assertEquals(alice.nodeId, row.originPeerId)
            assertEquals("the row keeps what went on the air", "hi", row.body)
            assertEquals("Knit abcd", row.originName)
            assertEquals("the notification is the contact's, keyed like their DM", alice.nodeId, notification.captured.senderId)
            assertEquals("Alice", notification.captured.senderName)
            assertEquals("the words are the whole post", "hi", notification.captured.body)
            assertEquals(1L, rig.metrics.meshtastic().meshPostMatched)
        }

    @Test
    fun aHeardPostFromABlockedContactsBoardIsDropped() =
        runTest {
            // A stranger cannot be blocked (a node number is spoofable), but a contact can, and their board is
            // their board.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, loraNode = 0x1234abcdL))
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.pipeline.deliverMeshPost(heardPost("hi", node = 0x1234abcdL))
            advanceUntilIdle()

            assertTrue(rig.msgMap.isEmpty())
            assertEquals(1L, rig.metrics.meshtastic().meshPostRefusedByReason[MESH_POST_BLOCKED_CONTACT])
        }

    @Test
    fun whenTwoPeersClaimOneNodeTheNewerProfileWins() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, loraNode = 0x1234abcdL))
            rig.deliver(bob, rig.profile(bob, sentAt = 20L, loraNode = 0x1234abcdL)) // the board changed hands

            rig.pipeline.deliverMeshPost(heardPost("hi", node = 0x1234abcdL))
            advanceUntilIdle()

            assertEquals(
                bob.nodeId,
                rig.msgMap.values
                    .single()
                    .originPeerId,
            )
        }

    @Test
    fun aLaterProfileChangeNeverReattributesHistory() =
        runTest {
            // Resolved once, at ingest, and frozen on the row: what Alice said while she held the board stays
            // hers after Bob takes it over.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, loraNode = 0x1234abcdL))
            rig.pipeline.deliverMeshPost(heardPost("first", node = 0x1234abcdL, packetId = 1))
            advanceUntilIdle()
            rig.deliver(bob, rig.profile(bob, sentAt = 20L, loraNode = 0x1234abcdL))
            rig.pipeline.deliverMeshPost(heardPost("second", node = 0x1234abcdL, packetId = 2))
            advanceUntilIdle()

            val byBody = rig.msgMap.values.associateBy { it.body }
            assertEquals(alice.nodeId, byBody.getValue("first").originPeerId)
            assertEquals(bob.nodeId, byBody.getValue("second").originPeerId)
        }

    @Test
    fun aHeardPostStampsWhenItArrived() =
        runTest {
            // Our own room posts looping back get no arrivedAt (we sent them); a heard post sits in our sender
            // column by convention yet did arrive, off the board, so the origin overrides the sender test.
            val rig = Rig(backgroundScope)

            rig.pipeline.deliverMeshPost(heardPost("hi"))
            advanceUntilIdle()

            assertNotNull(
                rig.msgMap.values
                    .single()
                    .arrivedAt,
            )
        }

    @Test
    fun aBlockedSendersBroadcastIsNotSurfacedButStillAcked() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf(alice.nodeId)
            val acksToAlice = recordFramesSentTo(rig, alice)

            rig.deliver(alice, rig.broadcastChat(alice, id = "blk-b", body = "hi room"))
            advanceUntilIdle()

            // Nothing from a blocked sender is surfaced locally…
            assertFalse("a blocked sender's message is not persisted", rig.msgMap.containsKey("blk-b"))
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            // …but the best-effort delivery tick still goes back, so blocking stays invisible and their ✓✓
            // isn't stranded when we're their only reachable acker (the reported bug).
            assertTrue(
                "a blocked broadcast should still be acked",
                acksToAlice.any {
                    it.type == FrameType.RECEIPT && WireCodec.decodePayload<ReceiptContent>(it.payload)?.ackId == "blk-b"
                },
            )
        }

    @Test
    fun aBlockedMembersGroupMessageIsNotSurfacedButStillAcked() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // We're a member of this group locally; we then blocked co-member alice.
            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = rig.self.nodeId)
            rig.groupMap[group.id] =
                GroupEntity(
                    groupId = group.id,
                    name = "",
                    members = GroupMembersStore.encode(listOf(rig.self.nodeId, alice.nodeId)),
                    createdBy = rig.self.nodeId,
                    createdAt = 1L,
                )
            rig.settings.blocked.value = setOf(alice.nodeId)
            val acksToAlice = recordFramesSentTo(rig, alice)

            rig.deliver(alice, rig.groupChat(alice, group, id = "blk-g", body = "team hi"))
            advanceUntilIdle()

            assertFalse("a blocked member's group message is not persisted", rig.msgMap.containsKey("blk-g"))
            assertTrue(
                "a blocked member's group message should still be acked when we're a member",
                acksToAlice.any {
                    it.type == FrameType.RECEIPT && WireCodec.decodePayload<ReceiptContent>(it.payload)?.ackId == "blk-g"
                },
            )
        }

    @Test
    fun aBlockedSendersDmIsNeitherDeliveredNorAcked() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "blk-dm", body = "let me in"))

            // A DM is deliberately excluded: not delivered, and no flooded receipt originated (which would
            // also vaccine-purge it from custody) — unlike the best-effort broadcast/group tick above.
            assertFalse(rig.msgMap.containsKey("blk-dm"))
            assertTrue(
                "a blocked DM must not be acked",
                rig.originated.none { it.type == FrameType.RECEIPT },
            )
        }

    // --- Fix 1: inbound body + future-dated sentAt are clamped ---

    @Test
    fun anOversizedInboundBodyIsClampedToTheMessageLimit() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            rig.deliver(alice, rig.broadcastChat(alice, id = "big", body = "x".repeat(TextLimits.MESSAGE * 3)))

            assertEquals(TextLimits.MESSAGE, rig.msgMap["big"]?.body?.length)
        }

    // --- Formatting (ADR 2026-10.p95v): every door's styles are normalised once, against the stored body ---

    @Test
    fun aRoomPostsStylesLandNormalisedAgainstItsBody() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val body = "so 👍 good"
            val sent =
                listOf(
                    StyleSpan(9, 13, BodyStyle.ITALIC),
                    // Ends inside the 👍 pair (units 3 and 4): snaps on to 5.
                    StyleSpan(3, 4, BodyStyle.BOLD),
                    StyleSpan(0, 2, BodyStyle.BOLD),
                    // Touches the bold before it: merges.
                    StyleSpan(2, 3, BodyStyle.BOLD),
                    // Past the body: dropped.
                    StyleSpan(40, 50, BodyStyle.MONOSPACE),
                )
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "styled",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    payload = WireCodec.encodePayload(ChatContent(body = body, styles = sent)),
                )

            rig.deliver(alice, env)
            rig.deliver(alice, rig.broadcastChat(alice, id = "plain", body = "plain"))

            assertEquals("[[0,5,0],[9,1,1]]", rig.msgMap["styled"]?.styles)
            assertNull("an unformatted post stores nothing", rig.msgMap["plain"]?.styles)
        }

    @Test
    fun theClampClipsAStyleRunningPastIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val limit = TextLimits.MESSAGE
            val styles =
                listOf(StyleSpan(limit - 5, limit + 100, BodyStyle.BOLD), StyleSpan(limit + 10, limit + 20, BodyStyle.ITALIC))
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "long",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    payload = WireCodec.encodePayload(ChatContent(body = "x".repeat(limit * 2), styles = styles)),
                )

            rig.deliver(alice, env)

            assertEquals("[[${limit - 5},5,0]]", rig.msgMap["long"]?.styles)
        }

    @Test
    fun aSealedDmsStylesComeFromThePlaintextNeverTheShell() =
        runTest {
            for (v3 in listOf(true, false)) {
                val rig = Rig(backgroundScope)
                val alice = party()
                rig.pin(alice)
                val author = V2Author(alice, rig)

                rig.deliver(
                    alice,
                    author.dm(
                        "dm-styled",
                        "make it bold",
                        v3 = v3,
                        styles = listOf(StyleSpan(8, 12, BodyStyle.BOLD)),
                        shellStyles = listOf(StyleSpan(0, 4, BodyStyle.STRIKETHROUGH)),
                    ),
                )
                rig.deliver(alice, author.dm("dm-plain", "plain words", v3 = v3, shellStyles = listOf(StyleSpan(0, 5, BodyStyle.BOLD))))

                assertEquals("v3=$v3", "[[8,4,0]]", rig.msgMap["dm-styled"]?.styles)
                assertNull("v3=$v3: a shell's styles never format a sealed message", rig.msgMap["dm-plain"]?.styles)
            }
        }

    @Test
    fun aGroupRatchetMessagesStylesLand() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val seed = GroupKeyPayload(group.id, keys = listOf(author.seed()))
            rig.deliver(alice, V2Author(alice, rig).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = seed))

            val code = listOf(StyleSpan(11, 15, BodyStyle.MONOSPACE))
            rig.deliver(alice, author.groupFrame(group, id = "gm-styled", body = "team, code here", styles = code))

            assertEquals("[[11,4,3]]", rig.msgMap["gm-styled"]?.styles)
        }

    // --- Declared languages (ADR 2026-10.t2h6's 2026-10-29 amendment): a sealed message's come from its plaintext ---

    @Test
    fun aSealedDmsDeclaredLanguagesComeFromThePlaintextNeverTheShell() =
        runTest {
            for (v3 in listOf(true, false)) {
                val rig = Rig(backgroundScope)
                val alice = party()
                rig.pin(alice)
                val author = V2Author(alice, rig)

                // Spanish, by a reader of an index this phone does not know (a newer registry's): the body's language lands,
                // the unknown one reads as nothing. The shell's claims are ignored.
                rig.deliver(alice, author.dm("dm-es", "hola", v3 = v3, lang = 1, reads = 200, shellLang = 2, shellReads = 3))
                rig.deliver(alice, author.dm("dm-uk-en", "привіт", v3 = v3, lang = 2, reads = 0))
                rig.deliver(alice, author.dm("dm-shell", "hi", v3 = v3, shellLang = 1, shellReads = 1))

                assertEquals("v3=$v3", "es", rig.msgMap["dm-es"]?.bodyLang)
                assertNull("v3=$v3: an unknown index reads as nothing", rig.msgMap["dm-es"]?.authorReads)
                assertEquals("v3=$v3", "uk", rig.msgMap["dm-uk-en"]?.bodyLang)
                assertEquals("v3=$v3", "en", rig.msgMap["dm-uk-en"]?.authorReads)
                assertNull("v3=$v3: a shell's declaration never labels a sealed message", rig.msgMap["dm-shell"]?.bodyLang)
                assertNull("v3=$v3", rig.msgMap["dm-shell"]?.authorReads)
            }
        }

    @Test
    fun aGroupRatchetMessagesDeclaredLanguagesLand() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val seed = GroupKeyPayload(group.id, keys = listOf(author.seed()))
            rig.deliver(alice, V2Author(alice, rig).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = seed))

            rig.deliver(alice, author.groupFrame(group, id = "gm-lang", body = "hallo", lang = 5, reads = 24))

            assertEquals("de", rig.msgMap["gm-lang"]?.bodyLang)
            assertEquals("cs", rig.msgMap["gm-lang"]?.authorReads)
        }

    /**
     * A declaration's value is a CBOR uint forever: a text under it fails the plaintext's decode after the AEAD opened,
     * which drops that one frame `DECRYPT_FAILED` before anything commits — never a `RATCHET_*` reason the reset
     * heuristic reads, and the chain is left where it was, so the sender's next message still opens.
     */
    @Test
    fun aWrongTypedDeclarationDropsOnlyItsFrameAsDecryptFailed() =
        runTest {
            for (v3 in listOf(true, false)) {
                val rig = Rig(backgroundScope)
                val alice = party()
                rig.pin(alice)
                val author = V2Author(alice, rig)
                // {1: "hi", 18: "es"} and {"body": "hi", "l": "es"}
                val hostile =
                    if (v3) {
                        "a2" + "01" + "626869" + "12" + "626573"
                    } else {
                        "a2" + "64626f6479" + "626869" + "616c" + "626573"
                    }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

                rig.deliver(alice, author.dm("dm-bad", "hi", v3 = v3, plaintextOverride = hostile))
                rig.deliver(alice, author.dm("dm-next", "still here", v3 = v3, lang = 1))

                assertNull("v3=$v3", rig.msgMap["dm-bad"])
                assertEquals("v3=$v3", 1L, rig.drops(DropReason.DECRYPT_FAILED))
                for (reason in DropReason.entries.filter { it.name.startsWith("RATCHET_") }) {
                    assertEquals("v3=$v3: $reason", 0L, rig.drops(reason))
                }
                assertEquals("v3=$v3", "still here", rig.msgMap["dm-next"]?.body)
                assertEquals("v3=$v3", "es", rig.msgMap["dm-next"]?.bodyLang)
            }
        }

    @Test
    fun aHeardMeshtasticPostCarriesNoStyles() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.pipeline.deliverMeshPost(heardPost("**not bold** to a Meshtastic client"))
            advanceUntilIdle()

            assertNull(
                rig.msgMap.values
                    .single()
                    .styles,
            )
        }

    @Test
    fun aFutureDatedInboundSentAtIsClampedForLocalOrdering() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "fut",
                    senderId = alice.nodeId,
                    sentAt = Long.MAX_VALUE,
                    payload = WireCodec.encodePayload(ChatContent(body = "from the future")),
                )

            rig.deliver(alice, env)

            // Bounded on the pipeline's own clock, so the edge is exact rather than "somewhere below".
            assertEquals(rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS, rig.msgMap.getValue("fut").sentAt)
        }

    // Every sender-supplied last-writer-wins clock the pipeline stores is bounded by the same window as
    // the message row above (work item #25): a far-future stamp may win for at most MAX_FUTURE_SKEW_MS,
    // after which an honest update from the same sender takes the row back. Each test below pins one
    // writer — the bound it stores, that it holds inside the window, and that it yields after it.

    @Test
    fun aFarFutureSealedProfileVersionCannotFreezeThePeersRow() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)
            val edge = rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS

            rig.deliver(
                alice,
                author.dm(
                    "ctl-far",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Far", status = "", version = Long.MAX_VALUE),
                ),
            )
            assertEquals("Far", rig.peerMap[alice.nodeId]?.name)
            assertEquals(edge, rig.peerMap[alice.nodeId]?.updatedAt)

            // Inside the window the bounded stamp still holds: it is a ceiling, not a rollback.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = rig.nowMs, prekey = null, version = rig.nowMs, name = "Now"))
            assertEquals("Far", rig.peerMap[alice.nodeId]?.name)

            // Past it, an honest update wins on either path — the wedge the raw value would have been.
            rig.nowMs = edge + 1
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = rig.nowMs, prekey = null, version = rig.nowMs, name = "Clear"))
            assertEquals("Clear", rig.peerMap[alice.nodeId]?.name)
            assertEquals(edge + 1, rig.peerMap[alice.nodeId]?.updatedAt)
            rig.deliver(
                alice,
                author.dm(
                    "ctl-after",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr =
                        ProfilePayload(
                            name = "Sealed",
                            status = "",
                            version =
                                edge + 2,
                        ),
                ),
            )
            assertEquals("Sealed", rig.peerMap[alice.nodeId]?.name)
            assertEquals(edge + 2, rig.peerMap[alice.nodeId]?.updatedAt)
        }

    @Test
    fun aFarFutureCleartextProfileVersionIsBoundedOnBothWatermarks() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val edge = rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS

            rig.deliver(
                alice,
                rig.profileWithPrekey(alice, sentAt = 10L, prekey = signedPrekey(alice), version = Long.MAX_VALUE, name = "Far"),
            )

            // One clamp feeds both the presentation and the prekey watermark (ADR 022's split).
            assertEquals("Far", rig.peerMap[alice.nodeId]?.name)
            assertEquals(edge, rig.peerMap[alice.nodeId]?.updatedAt)
            assertEquals(edge, rig.peerMap[alice.nodeId]?.prekeyProfileAt)

            // A sealed update inside the window is stale against the bound, as the raw path would say.
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("ctl-in", "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "In", status = "", version = rig.nowMs)),
            )
            assertEquals("Far", rig.peerMap[alice.nodeId]?.name)

            rig.nowMs = edge + 1
            val rotated = signedPrekey(alice, id = 9)
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = rig.nowMs, prekey = rotated, version = rig.nowMs, name = "Clear"))
            assertEquals("Clear", rig.peerMap[alice.nodeId]?.name)
            assertEquals(9, rig.peerMap[alice.nodeId]?.prekeyId)
            assertEquals(edge + 1, rig.peerMap[alice.nodeId]?.prekeyProfileAt)

            // A peer predating the version field orders on its frame's sentAt — bounded the same way.
            val bob = party()
            rig.deliver(bob, rig.profileWithPrekey(bob, sentAt = Long.MAX_VALUE, prekey = null, version = null, name = "Legacy"))
            assertEquals(rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS, rig.peerMap[bob.nodeId]?.updatedAt)
        }

    @Test
    fun aFarFutureReactionCannotOutrankTheSendersOwnRetraction() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val edge = rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS

            // Cleartext form.
            rig.deliver(alice, rig.reaction(alice, messageId = "m1", emoji = "👍", sentAt = Long.MAX_VALUE))
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m1", alice.nodeId, "👍", edge)) }

            // Sealed DM form.
            val author = V2Author(alice, rig)
            rig.deliver(
                alice,
                author.dm("ctl-far", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("m2", "🔥"), sentAt = Long.MAX_VALUE),
            )
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m2", alice.nodeId, "🔥", edge)) }

            // Past the window the sender's retraction carries a later clock than the bounded add, so the
            // repository's strict last-writer-wins (ReactionRepositoryTest) lets it through — with the raw
            // value it would have lost to the add forever, on every recipient.
            rig.nowMs = edge + 1
            rig.deliver(alice, rig.reaction(alice, messageId = "m1", emoji = null, sentAt = rig.nowMs))
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m1", alice.nodeId, null, edge + 1)) }
            rig.deliver(
                alice,
                author.dm("ctl-retract", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("m2"), sentAt = rig.nowMs),
            )
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m2", alice.nodeId, null, edge + 1)) }
        }

    @Test
    fun aFarFutureSealedGroupReactionIsBoundedInsideTheChainCommit() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-far", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            rig.deliver(
                alice,
                author.groupFrame(
                    group,
                    id = "ctl-gfar",
                    body = "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload("gm1", "🔥"),
                    sentAt = Long.MAX_VALUE,
                ),
            )

            coVerify(
                exactly = 1,
            ) { rig.reactions.apply(ReactionEntity("gm1", alice.nodeId, "🔥", rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS)) }
        }

    @Test
    fun aFarFutureLeaveCannotLockAMemberOutOfTheirOwnRejoin() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val edge = rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS
            val group = rig.seedRatchetGroup(alice)

            // The leave is recorded on the bounded clock…
            rig.deliver(alice, rig.groupLeave(alice, groupId = group.id, sentAt = Long.MAX_VALUE))
            coVerify(exactly = 1) { rig.groups.recordDeparture(group.id, alice.nodeId, edge) }

            // …so the member's own rejoin needs only to beat that edge, not Long.MAX_VALUE. Inside the
            // window a far-future rejoin clamps to the same edge and does not beat it (strict >).
            rig.depart(group, alice, leftAt = edge)
            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = Long.MAX_VALUE))
            assertEquals(setOf(alice.nodeId), rig.departed(group.id))
            coVerify(exactly = 0) { rig.groups.recordRejoin(any(), any(), any(), any()) }

            rig.nowMs = edge + 1
            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = rig.nowMs))
            assertEquals(setOf(rig.self.nodeId, alice.nodeId), rig.members(group.id))
            assertTrue(rig.departed(group.id).isEmpty())
            coVerify(exactly = 1) { rig.groups.recordRejoin(group.id, alice.nodeId, edge + 1, rekey = true) }
        }

    @Test
    fun aFarFutureGroupRenameCannotFreezeTheName() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val edge = rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS
            val members = listOf(rig.self.nodeId, alice.nodeId)
            rig.seedGroup("g-far", members = members, createdBy = alice.nodeId, name = "Old", nameUpdatedAt = 10L)

            val far = rig.group(members = members, createdBy = alice.nodeId, id = "g-far", name = "Far")
            rig.deliver(alice, rig.groupUpdate(alice, far, sentAt = Long.MAX_VALUE))
            assertEquals("Far", rig.groupMap["g-far"]?.name)
            assertEquals(edge, rig.groupMap["g-far"]?.nameUpdatedAt)
            // The rename notice sits at the bound too, not pinned to the top of the thread forever.
            assertEquals(edge, rig.msgMap["grename:g-far:$edge"]?.sentAt)

            val now = rig.group(members = members, createdBy = alice.nodeId, id = "g-far", name = "Now")
            rig.deliver(alice, rig.groupUpdate(alice, now, sentAt = rig.nowMs))
            assertEquals("Far", rig.groupMap["g-far"]?.name)

            rig.nowMs = edge + 1
            val clear = rig.group(members = members, createdBy = alice.nodeId, id = "g-far", name = "Clear")
            rig.deliver(alice, rig.groupUpdate(alice, clear, sentAt = rig.nowMs))
            assertEquals("Clear", rig.groupMap["g-far"]?.name)
            assertEquals(edge + 1, rig.groupMap["g-far"]?.nameUpdatedAt)
        }

    @Test
    fun aFarFutureGroupPhotoClockIsBoundedAndStillShowsOnArrival() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val edge = rig.nowMs + Protocol.MAX_FUTURE_SKEW_MS
            val members = listOf(rig.self.nodeId, alice.nodeId)

            val far = rig.group(members = members, createdBy = alice.nodeId, photoHash = "photoFar", photoUpdatedAt = Long.MAX_VALUE)
            rig.deliver(alice, rig.groupUpdate(alice, far))
            assertEquals(edge, rig.groupMap[far.id]?.photoUpdatedAt)
            // Decided on the bounded clock at once, and shown once its bytes land.
            assertEquals("photoFar", rig.groupMap[far.id]?.photoHash)
            assertNull(rig.groupMap[far.id]?.photoShownHash)
            rig.pipeline.onObtained("photoFar")
            assertEquals("photoFar", rig.groupMap[far.id]?.photoShownHash)

            // Inside the window an honest newer photo is still behind the bound…
            coEvery { rig.blobStore.has("photoNow") } returns true
            val now = rig.group(members = members, createdBy = alice.nodeId, photoHash = "photoNow", photoUpdatedAt = rig.nowMs)
            rig.deliver(alice, rig.groupUpdate(alice, now, sentAt = 8L))
            assertEquals("photoFar", rig.groupMap[far.id]?.photoHash)

            // …and past it, it wins.
            rig.nowMs = edge + 1
            coEvery { rig.blobStore.has("photoClear") } returns true
            val clear = rig.group(members = members, createdBy = alice.nodeId, photoHash = "photoClear", photoUpdatedAt = rig.nowMs)
            rig.deliver(alice, rig.groupUpdate(alice, clear, sentAt = 9L))
            assertEquals("photoClear", rig.groupMap[far.id]?.photoHash)
            assertEquals(edge + 1, rig.groupMap[far.id]?.photoUpdatedAt)
        }

    @Test
    fun aRelayedPeerAvatarIsPulledThenAdoptedOnArrival() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            // A profile self-certifies its key, so no pin needed. blobStore.has("av1") is false → pull, don't adopt yet.
            rig.deliver(alice, rig.profile(alice, avatarHash = "av1"))
            assertNull("avatar not shown until its bytes arrive", rig.peerMap[alice.nodeId]?.avatarHash)

            rig.heldBlobs += "av1" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("av1")

            assertEquals("av1", rig.peerMap[alice.nodeId]?.avatarHash)
        }

    // --- A peer's advertised photo is the durable want (ADR 2026-11.4ckq, #258) ---

    @Test
    fun everyProfileWriterRecordsTheAdvertisedPhotoAtOnceUnderThePresentationWatermark() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "av1", sentAt = 6L))
            val row = rig.peerMap.getValue(alice.nodeId)
            assertEquals("decided before its bytes", "av1", row.advertisedAvatar)
            assertTrue(row.advertisedKnown)
            assertNull("and never drawn until they land", row.avatarHash)

            rig.deliver(alice, rig.profile(alice, avatarHash = "stale", sentAt = 5L))
            assertEquals("an older profile moves nothing", "av1", rig.peerMap.getValue(alice.nodeId).advertisedAvatar)

            rig.deliver(alice, rig.profile(alice, avatarHash = null, sentAt = 7L))
            assertNull("no photo advertised clears it", rig.peerMap.getValue(alice.nodeId).advertisedAvatar)
            assertTrue(rig.peerMap.getValue(alice.nodeId).advertisedKnown)

            // Blocked: the presentation is held, the decided photo still moves (it is not presentation; nsbf's want and
            // adoption sites read the block).
            rig.settings.blocked.value = setOf(alice.nodeId)
            rig.deliver(alice, rig.profile(alice, avatarHash = "av2", sentAt = 8L))
            assertEquals("av2", rig.peerMap.getValue(alice.nodeId).advertisedAvatar)
            assertNull(rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun aSealedProfileRecordsItsAdvertisedPhotoInTheCtlCommit() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            // A contact's sealed profile: a stranger's keeps the row's photo (ADR 2026-11.sc3w).
            rig.settings.accepted.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)
            rig.deliver(
                alice,
                author.dm(
                    "ctl-adv-1",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "", version = 20L, avatarHash = "sealed"),
                ),
            )
            assertEquals("sealed", rig.peerMap.getValue(alice.nodeId).advertisedAvatar)
            assertTrue(rig.peerMap.getValue(alice.nodeId).advertisedKnown)
        }

    /** A sealed profile from [author], marked as a request to add its sender back when [request] (ADR 2026-11.sc3w). */
    private fun V2Author.intro(
        id: String,
        request: Boolean = true,
        version: Long = 20L,
        avatarHash: String? = null,
    ): RelayEnvelope =
        dm(
            id,
            "",
            ctl = MessageContent.CTL_PROFILE,
            pr =
                ProfilePayload(
                    name = "Ann",
                    status = "",
                    version = version,
                    avatarHash = avatarHash,
                    contactRequest = true.takeIf { request },
                ),
        )

    @Test
    fun aMarkedIntroFromAStrangerRaisesOneRequestAndItsResendNeverNotifiesAgain() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.intro("intro-1"))
            assertEquals(setOf(alice.nodeId), rig.contactRequests.requesters)
            assertEquals(1L, rig.metrics.keys().contactRequestsRaised)
            coVerify(exactly = 1) { rig.notifier.notifyMessageRequests(1) }
            assertNull("an intro is never a message row", rig.msgMap["intro-1"])

            // The re-send of the same pending intro: a new frame, the same init.
            rig.deliver(alice, author.intro("intro-2", version = 21L))
            assertEquals(1, rig.contactRequests.book.value.requests.size)
            assertEquals(1L, rig.metrics.keys().contactRequestsRaised)
            coVerify(exactly = 1) { rig.notifier.notifyMessageRequests(any()) }
        }

    @Test
    fun anUnmarkedIntroRaisesNoRequest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))

            rig.deliver(alice, V2Author(alice, rig).intro("intro-plain", request = false))

            assertTrue(rig.contactRequests.requesters.isEmpty())
            coVerify(exactly = 0) { rig.notifier.notifyMessageRequests(any()) }
            assertEquals("the presentation still applies", "Ann", rig.peerMap[alice.nodeId]?.name)
        }

    /** An accepted sender's marked intro raises nothing (a blocked one's never opens: `handleChat` drops it first). */
    @Test
    fun aMarkedIntroFromAnAcceptedSenderRaisesNoRequest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            rig.settings.accepted.value = setOf(alice.nodeId)

            rig.deliver(alice, V2Author(alice, rig).intro("intro-accepted"))

            assertTrue(rig.contactRequests.requesters.isEmpty())
            coVerify(exactly = 0) { rig.notifier.notifyMessageRequests(any()) }
        }

    @Test
    fun aDismissedInitRaisesNothingAndANewInitRaisesANewRequest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            val author = V2Author(alice, rig)
            rig.deliver(alice, author.intro("intro-a1"))
            rig.contactRequests.dismiss(alice.nodeId, now = 50L)

            rig.deliver(alice, author.intro("intro-a2", version = 21L))
            assertTrue("the dismissed intro's re-send raises nothing", rig.contactRequests.requesters.isEmpty())

            // A reinstall or a reset: a new init from the same sender.
            val again = V2Author(alice, rig, at = 40L)
            rig.deliver(alice, again.intro("intro-b1", version = 22L))
            assertEquals(setOf(alice.nodeId), rig.contactRequests.requesters)
            coVerify(exactly = 2) { rig.notifier.notifyMessageRequests(1) }
        }

    @Test
    fun theStandingRequestsAreCappedOldestFirst() =
        runTest {
            val rig = Rig(backgroundScope)
            val senders = List(ContactRequestBook.MAX_REQUESTS + 1) { party() }
            senders.forEachIndexed { i, sender ->
                rig.deliver(sender, rig.profileWithPrekey(sender, sentAt = 10L, prekey = null, version = 10L))
                rig.nowMs = 1_000L + i
                rig.deliver(sender, V2Author(sender, rig).intro("intro-cap-$i"))
            }
            assertEquals(ContactRequestBook.MAX_REQUESTS, rig.contactRequests.requesters.size)
            assertTrue("the first seen went", senders.first().nodeId !in rig.contactRequests.requesters)
        }

    /**
     * A sealed profile from a sender whose DM we have not accepted keeps the row's photo (ADR 2026-11.sc3w): a hash only
     * the sealed copy names would otherwise be wanted, and the want would tell the sender its intro opened here.
     */
    @Test
    fun aStrangersSealedProfileKeepsTheRowsPhotoAndAnAcceptedOnesMovesIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.intro("intro-photo-1", avatarHash = "sealed-only"))
            val held = rig.peerMap.getValue(alice.nodeId)
            assertNull(held.advertisedAvatar)
            assertEquals("the rest of the presentation still applies", "Ann", held.name)
            coVerify(
                exactly = 0,
            ) { rig.blobExchange.want("sealed-only", any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }

            rig.settings.accepted.value = setOf(alice.nodeId)
            rig.deliver(alice, author.intro("intro-photo-2", version = 21L, avatarHash = "sealed-only"))
            assertEquals("sealed-only", rig.peerMap.getValue(alice.nodeId).advertisedAvatar)
        }

    /**
     * #271: a sealed profile that passed `handleChat`'s block read is still being opened when the block lands and the
     * block-list watch clears the face; its commit then writes the face again. The CTL_PROFILE branch re-reads the block
     * after the commit, as the cleartext path settles, so the blocked person's face does not come back.
     */
    @Test
    fun aSealedProfileOpenedAcrossABlockDoesNotPutTheFaceBack() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            // A contact's sealed profile: a stranger's keeps the row's photo (ADR 2026-11.sc3w).
            rig.settings.accepted.value = setOf(alice.nodeId)
            // A face showing, for the block to clear.
            rig.heldBlobs += "old"
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(avatarHash = "old")
            val author = V2Author(alice, rig)
            rig.heldBlobs += "face"
            // The block lands while the sealed profile is inside its commit (its held-bytes read), and the watch clears the
            // face — after the sealed write read the row, before it writes it back.
            var blockedMidCommit = false
            coEvery { rig.blobStore.has("face") } coAnswers {
                if (!blockedMidCommit) {
                    blockedMidCommit = true
                    rig.settings.blocked.value = setOf(alice.nodeId)
                    rig.pipeline.onBlocked(alice.nodeId)
                    assertNull("the watch cleared the face", rig.peerMap.getValue(alice.nodeId).avatarHash)
                }
                true
            }

            rig.deliver(
                alice,
                author.dm(
                    "ctl-block-1",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "", version = 20L, avatarHash = "face"),
                ),
            )

            assertTrue("the block landed inside the commit", blockedMidCommit)
            assertNull("a blocked person's face stays cleared", rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun aPhotoTheRowMovedOnFromPointsNobodyBackAtItWhenItLandsLate() =
        runTest {
            // The owner is the row: a late arrival of an old photo, pulled before a newer profile, is no face of theirs.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "old", sentAt = 6L))
            rig.deliver(alice, rig.profile(alice, avatarHash = "new", sentAt = 7L))

            rig.heldBlobs += "old" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("old")
            assertNull(rig.peerMap.getValue(alice.nodeId).avatarHash)
            rig.heldBlobs += "new" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("new")
            assertEquals("new", rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun aPulledPhotoIsAdoptedByItsRowAfterARestartWithNoPullMadeThisSession() =
        runTest {
            // Before the column the owner map was memory: a pull lapsed to a restart was attributed to nobody.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(
                    nodeId = alice.nodeId,
                    pubKey = alice.bundle.encoded,
                    updatedAt = 6L,
                    advertisedAvatar = "av1",
                    advertisedKnown = true,
                )
            rig.heldBlobs += "av1" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("av1")
            assertEquals("av1", rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun aPushTheRowDoesNotAdvertiseKeepsItsBytesAndTheProfileNamingItAdoptsThemTheRenameOrder() =
        runTest {
            // #253: the photo's push lands before the rename's profile (no photo), which lands before the photo's own. The
            // push moves no face, the rename clears nothing of it, and the photo's profile finds it held: no refetch.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = null, sentAt = 5L, name = "Old"))
            val bytes = byteArrayOf(9, 8, 7)
            val hash = sha256Hex(bytes)
            val file = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }

            rig.pipeline.onAvatarReceived(alice.nodeId, hash, "image/jpeg", file.absolutePath)
            coVerify { rig.blobs.insertArrived(hash, "image/jpeg", any()) }
            assertNull("the row advertises no photo: the push is not its face yet", rig.peerMap.getValue(alice.nodeId).avatarHash)
            coEvery { rig.blobStore.has(hash) } returns true

            rig.deliver(alice, rig.profile(alice, avatarHash = null, sentAt = 6L, name = "New"))
            assertNull(rig.peerMap.getValue(alice.nodeId).avatarHash)
            coVerify(exactly = 0) { rig.blobs.deleteIfUnreferenced(hash) }

            rig.deliver(alice, rig.profile(alice, avatarHash = hash, sentAt = 7L, name = "New"))
            assertEquals(hash, rig.peerMap.getValue(alice.nodeId).avatarHash)
        }

    @Test
    fun aPushIsAdoptedByARowThatAdvertisesItOrDoesNotKnowWhatItAdvertises() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val bytes = byteArrayOf(4, 4, 4)
            val hash = sha256Hex(bytes)
            rig.deliver(alice, rig.profile(alice, avatarHash = hash, sentAt = 6L))
            // A row from before the column, its advertised photo unknown: a push is adopted as it always was.
            rig.peerMap[bob.nodeId] = PeerEntity(nodeId = bob.nodeId, pubKey = bob.bundle.encoded, updatedAt = 6L)

            rig.pipeline.onAvatarReceived(
                alice.nodeId,
                hash,
                "image/jpeg",
                File
                    .createTempFile("avatar-a", ".bin")
                    .apply {
                        writeBytes(bytes)
                    }.absolutePath,
            )
            rig.pipeline.onAvatarReceived(
                bob.nodeId,
                hash,
                "image/jpeg",
                File
                    .createTempFile("avatar-b", ".bin")
                    .apply {
                        writeBytes(bytes)
                    }.absolutePath,
            )

            assertEquals(hash, rig.peerMap.getValue(alice.nodeId).avatarHash)
            assertEquals(hash, rig.peerMap.getValue(bob.nodeId).avatarHash)
        }

    @Test
    fun aRefusedFaceKeepsItsVerdictAndIsNeverWantedAgainWhileFilteringIsOn() =
        runTest {
            // Blocking finding 1 of #258's design pass: deleting the verdict with the bytes made every re-arm fetch, refuse
            // and delete it again.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "bad", sentAt = 6L))
            coEvery { rig.imageScreening.isImageFlagged("bad") } returns true // screened as it landed
            rig.heldBlobs += "bad" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("bad")
            coVerify { rig.blobs.dropRefusedFace("bad") }
            coVerify(exactly = 0) { rig.blobs.deleteIfUnreferenced("bad") }
            assertNull(rig.peerMap.getValue(alice.nodeId).avatarHash)

            // The next profile naming it asks for nothing.
            rig.deliver(alice, rig.profile(alice, avatarHash = "bad", sentAt = 7L))
            assertEquals(1, rig.faceWants("bad"))
        }

    @Test
    fun theStartUpPassReadsTheAdvertisedPhotoFromTheHeldFrameUnlessTheRowMovedPastIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "av1", sentAt = 6L))
            rig.deliver(bob, rig.profile(bob, avatarHash = "bv1", sentAt = 6L))
            // As a row from before DB v30: unknown. Bob's row was moved past his frame by a newer sealed profile.
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(advertisedAvatar = null, advertisedKnown = false)
            rig.peerMap[bob.nodeId] =
                rig.peerMap.getValue(bob.nodeId).copy(advertisedAvatar = null, advertisedKnown = false, updatedAt = 9L)

            rig.pipeline.backfillAdvertisedAvatars()

            assertEquals("av1", rig.peerMap.getValue(alice.nodeId).advertisedAvatar)
            assertTrue(rig.peerMap.getValue(alice.nodeId).advertisedKnown)
            assertNull(rig.peerMap.getValue(bob.nodeId).advertisedAvatar)
            assertFalse("left to his next profile", rig.peerMap.getValue(bob.nodeId).advertisedKnown)
        }

    @Test
    fun aPhotoTheRowAdvertisedAndNeverShowedIsReleasedWhenTheProfileMovesOffIt() =
        runTest {
            // releasedByProfile's second kind: its verdict, refusal and any unadopted pushed bytes were kept only because
            // the row advertised it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "was", sentAt = 6L))
            rig.deliver(alice, rig.profile(alice, avatarHash = "next", sentAt = 7L))
            coVerify(exactly = 1) { rig.blobs.deleteIfUnreferenced("was") }
            coVerify(exactly = 0) { rig.blobs.deleteIfUnreferenced("next") }
        }

    @Test
    fun aPushIsAdoptedByEveryOtherRowAdvertisingItToo() =
        runTest {
            // onAvatarReceived ends with the landing's own adoption: another peer showing the same picture takes it too.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val bytes = byteArrayOf(6, 6, 6)
            val hash = sha256Hex(bytes)
            rig.deliver(alice, rig.profile(alice, avatarHash = hash, sentAt = 6L))
            rig.deliver(bob, rig.profile(bob, avatarHash = hash, sentAt = 6L))

            rig.pipeline.onAvatarReceived(
                alice.nodeId,
                hash,
                "image/jpeg",
                File
                    .createTempFile("avatar-c", ".bin")
                    .apply {
                        writeBytes(bytes)
                    }.absolutePath,
            )

            assertEquals(hash, rig.peerMap.getValue(alice.nodeId).avatarHash)
            assertEquals(hash, rig.peerMap.getValue(bob.nodeId).avatarHash)
        }

    @Test
    fun aRelayedPeerAvatarIsFetchedUnderThePhotoCeiling() =
        runTest {
            // #234: the fetch made for a profile photo carries the photo ceiling down to the link that receives it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "av1"))

            coVerify(exactly = 1) {
                rig.blobExchange.want(
                    "av1",
                    alice.nodeId,
                    any(),
                    any(),
                    fastOnly = any(),
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                    pushedBy = alice.nodeId,
                )
            }
        }

    @Test
    fun aPulledAvatarOverThePhotoCeilingIsReleasedNotAdoptedAndNotFetchedAgain() =
        runTest {
            // #234's backstop: bytes that arrived by a fetch that was not the photo's (an attachment's, a neighbour's pull)
            // are never a face. Released, refused for the session, and the next profile does not ask for them again.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, avatarHash = "av5", sentAt = 5L))
            coEvery { rig.blobs.sizes(listOf("av5")) } returns mapOf("av5" to FileIntake.MAX_AVATAR_BYTES + 1)

            rig.heldBlobs += "av5" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("av5")

            assertNull(rig.peerMap[alice.nodeId]?.avatarHash)
            coVerify { rig.blobs.deleteIfUnreferenced("av5") }
            assertTrue(rig.blobExchange.refusedAsPhoto("av5"))
            // And past the session (ADR 2026-11.4ckq): the re-arm would fetch it again after every restart.
            coVerify { rig.blobs.refuseAsPhoto("av5", FileIntake.MAX_AVATAR_BYTES + 1) }
            rig.deliver(alice, rig.profile(alice, avatarHash = "av5", sentAt = 6L))
            coVerify(exactly = 1) {
                rig.blobExchange.want(
                    "av5",
                    any(),
                    any(),
                    any(),
                    fastOnly = any(),
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                    ceiling = any(),
                    pushedBy = any(),
                )
            }
        }

    @Test
    fun aHeldAvatarOverThePhotoCeilingIsNotAdoptedByAProfileAndIsReleased() =
        runTest {
            // The profile writers' path (avatarAdoptable): the blob is already held, so nothing is pulled — and a copy
            // over the ceiling is not adopted, it is released and refused.
            val rig = Rig(backgroundScope)
            val alice = party()
            coEvery { rig.blobStore.has("av6") } returns true
            coEvery { rig.blobs.sizes(listOf("av6")) } returns mapOf("av6" to FileIntake.MAX_AVATAR_BYTES + 1)

            rig.deliver(alice, rig.profile(alice, avatarHash = "av6"))

            assertNull(rig.peerMap[alice.nodeId]?.avatarHash)
            coVerify { rig.blobs.deleteIfUnreferenced("av6") }
            assertTrue(rig.blobExchange.refusedAsPhoto("av6"))

            // Exactly the ceiling is a face.
            coEvery { rig.blobStore.has("av7") } returns true
            coEvery { rig.blobs.sizes(listOf("av7")) } returns mapOf("av7" to FileIntake.MAX_AVATAR_BYTES)
            rig.deliver(alice, rig.profile(alice, avatarHash = "av7", sentAt = 7L))
            assertEquals("av7", rig.peerMap[alice.nodeId]?.avatarHash)
        }

    @Test
    fun anExplicitRelayedAvatarIsNotAdopted() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            coEvery { rig.imageScreening.isImageFlagged("av2") } returns true

            rig.deliver(alice, rig.profile(alice, avatarHash = "av2"))
            rig.heldBlobs += "av2" // landed: its ingest holds the bytes
            rig.pipeline.onObtained("av2")

            assertNull(rig.peerMap[alice.nodeId]?.avatarHash)
            // The verdict is kept with the row's advertised photo (ADR 2026-11.4ckq): only the bytes go.
            coVerify { rig.blobs.dropRefusedFace("av2") }
        }

    @Test
    fun aHeldAvatarScreeningRefusedIsNotAdoptedByTheNextProfile() =
        runTest {
            // #109: a refused avatar's bytes can stay held — the sealed profile that named them pins them in
            // custody, and the spool fetches from custody before any owner is registered — so "held" alone
            // must not adopt. Filtering gates only the hiding: off, the same profile adopts it.
            val rig = Rig(backgroundScope)
            val alice = party()
            coEvery { rig.blobStore.has("av3") } returns true
            coEvery { rig.imageScreening.isImageFlagged("av3") } returns true

            rig.deliver(alice, rig.profile(alice, avatarHash = "av3", sentAt = 5L))

            assertNull("a held but refused avatar stays off the row", rig.peerMap[alice.nodeId]?.avatarHash)
            coVerify(exactly = 0) {
                rig.blobExchange.want(
                    "av3",
                    any(),
                    any(),
                    any(),
                    fastOnly = any(),
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                    ceiling = any(),
                    pushedBy = any(),
                )
            }

            rig.settings.contentFilteringEnabled.value = false
            rig.deliver(alice, rig.profile(alice, avatarHash = "av3", sentAt = 6L))

            assertEquals("av3", rig.peerMap[alice.nodeId]?.avatarHash)
        }

    @Test
    fun aSealedProfileDoesNotAdoptAHeldAvatarScreeningRefused() =
        runTest {
            // The sealed writer shares the rule: a CTL_PROFILE whose avatar the spool already fetched, screened
            // and refused keeps the current avatar, and never re-wants bytes it holds.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            // A contact's sealed profile: a stranger's keeps the row's photo (ADR 2026-11.sc3w).
            rig.settings.accepted.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)
            coEvery { rig.blobStore.has("av4") } returns true
            coEvery { rig.imageScreening.isImageFlagged("av4") } returns true

            rig.deliver(
                alice,
                author.dm(
                    "ctl-av-1",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "", version = 20L, avatarHash = "av4"),
                ),
            )

            assertEquals("Ann", rig.peerMap[alice.nodeId]?.name)
            assertNull("a held but refused avatar stays off the row", rig.peerMap[alice.nodeId]?.avatarHash)
            coVerify(exactly = 0) {
                rig.blobExchange.want(
                    "av4",
                    any(),
                    any(),
                    any(),
                    fastOnly = any(),
                    approved = any(),
                    pull = any(),
                    until = any(),
                    untilKnown = any(),
                )
            }

            rig.settings.contentFilteringEnabled.value = false
            rig.deliver(
                alice,
                author.dm(
                    "ctl-av-2",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "", version = 30L, avatarHash = "av4"),
                ),
            )

            assertEquals("av4", rig.peerMap[alice.nodeId]?.avatarHash)
        }

    @Test
    fun clearingAnAvatarReclaimsTheOldBlob() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            // Already pinned with an avatar; a newer profile with no avatar clears it and reclaims the blob.
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, avatarHash = "old", updatedAt = 1L)

            rig.deliver(alice, rig.profile(alice, avatarHash = null, sentAt = 6L))

            assertNull(rig.peerMap[alice.nodeId]?.avatarHash)
            coVerify { rig.blobs.deleteIfUnreferenced("old") }
        }

    @Test
    fun onAvatarReceivedAdoptsAValidPushedAvatar() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bytes = byteArrayOf(1, 2, 3, 4, 5)
            val hash = sha256Hex(bytes)
            val file = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }

            rig.pipeline.onAvatarReceived(alice.nodeId, hash, "image/jpeg", file.absolutePath)

            assertEquals(hash, rig.peerMap[alice.nodeId]?.avatarHash)
            coVerify { rig.blobs.insertArrived(hash, "image/jpeg", any()) }
            assertFalse("the staging file is deleted after ingest", file.exists())
        }

    /**
     * #98: the avatar push and the profile frame arrive on two collectors (the files flow and the router), and
     * both writers read the peer row, copy it and upsert the whole row back. An avatar push that read the row
     * before a newer profile landed wrote the older row back over it — the profile's name, version and prekey
     * pin were gone, and the frame is already deduped and custodied, so nothing re-applies it. Each writer's
     * read and write now share one write transaction, so the profile waits for the push and reads its row.
     */
    @Test
    fun anAvatarPushThatReadTheRowBeforeANewerProfileKeepsThatProfile() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Old", updatedAt = 1L)
            val bytes = byteArrayOf(4, 3, 2, 1)
            val hash = sha256Hex(bytes)
            val file = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }

            // The avatar path reads the row, then is descheduled before its write.
            val read = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            var gated = true
            coEvery { rig.peers.find(alice.nodeId) } coAnswers {
                val row = rig.peerMap[firstArg()]
                if (gated) {
                    gated = false
                    read.complete(Unit)
                    resume.await()
                }
                row
            }
            val push = launch { rig.pipeline.onAvatarReceived(alice.nodeId, hash, "image/jpeg", file.absolutePath) }
            read.await()

            // The newer profile advertises the photo it rides with, as broadcastProfile's frame does.
            val newer = rig.profile(alice, avatarHash = hash, name = "New", sentAt = 9L)
            val profile = launch { rig.pipeline.onDeliver(alice.sign(newer), newer, alice.nodeId) }
            runCurrent()

            resume.complete(Unit)
            push.join()
            profile.join()
            val row = rig.peerMap.getValue(alice.nodeId)
            assertEquals("the pushed avatar is adopted", hash, row.avatarHash)
            assertEquals("the newer profile's name survives the avatar write", "New", row.name)
            assertEquals("the newer profile's version survives the avatar write", 9L, row.updatedAt)
        }

    /**
     * #98, the other direction: the profile checked for its advertised blob, found none and kept the old hash,
     * then the pushed avatar stored the blob and set the hash — and the profile's upsert, from the row it read
     * before, put the old hash back. The blob is held from then on, so no pull ever lands to correct it.
     */
    @Test
    fun aProfileThatCheckedTheBlobBeforeAnAvatarPushLandedKeepsThatAvatar() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Old", updatedAt = 1L)
            val bytes = byteArrayOf(5, 6, 7, 8)
            val hash = sha256Hex(bytes)
            val file = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }

            // The profile path finds the blob missing, then is descheduled before its write.
            val checked = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            var gated = true
            coEvery { rig.blobStore.has(hash) } coAnswers {
                if (gated) {
                    gated = false
                    checked.complete(Unit)
                    resume.await()
                    return@coAnswers false
                }
                hash in rig.heldBlobs // the push's insert holds it
            }
            val newer = rig.profile(alice, avatarHash = hash, name = "New", sentAt = 9L)
            val profile = launch { rig.pipeline.onDeliver(alice.sign(newer), newer, alice.nodeId) }
            checked.await()

            val push = launch { rig.pipeline.onAvatarReceived(alice.nodeId, hash, "image/jpeg", file.absolutePath) }
            runCurrent()

            resume.complete(Unit)
            profile.join()
            push.join()
            val row = rig.peerMap.getValue(alice.nodeId)
            assertEquals("the pushed avatar survives the profile write", hash, row.avatarHash)
            assertEquals("the newer profile is applied", "New", row.name)
        }

    /** #98 on the pull path: adopting a relayed peer's pulled avatar must not revert a profile that landed meanwhile. */
    @Test
    fun anAdoptedPulledAvatarKeepsANewerProfile() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val hash = sha256Hex(byteArrayOf(1, 1, 2, 3))
            // Not a neighbour, and the blob is not here yet: the profile arms a pull of its advertised avatar.
            val first = rig.profile(alice, avatarHash = hash, name = "Old", sentAt = 5L)
            rig.pipeline.onDeliver(alice.sign(first), first, alice.nodeId)
            assertNull(rig.peerMap.getValue(alice.nodeId).avatarHash)

            // The adopt reads the row, then is descheduled before its write.
            val read = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            var gated = true
            coEvery { rig.peers.find(alice.nodeId) } coAnswers {
                val row = rig.peerMap[firstArg()]
                if (gated) {
                    gated = false
                    read.complete(Unit)
                    resume.await()
                }
                row
            }
            coEvery { rig.blobStore.has(hash) } returns true
            val adopt = launch { rig.pipeline.onObtained(hash) }
            read.await()

            val newer = rig.profile(alice, avatarHash = hash, name = "New", sentAt = 9L)
            val profile = launch { rig.pipeline.onDeliver(alice.sign(newer), newer, alice.nodeId) }
            runCurrent()

            resume.complete(Unit)
            adopt.join()
            profile.join()
            val row = rig.peerMap.getValue(alice.nodeId)
            assertEquals("the pulled avatar is adopted", hash, row.avatarHash)
            assertEquals("the newer profile's name survives the adopt", "New", row.name)
            assertEquals("the newer profile's version survives the adopt", 9L, row.updatedAt)
        }

    @Test
    fun onAvatarReceivedRejectsBytesThatDoNotMatchTheClaimedHash() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bytes = byteArrayOf(9, 9, 9)
            val wrongHash = "0".repeat(64) // valid format, but not sha256(bytes)
            val file = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }

            rig.pipeline.onAvatarReceived(alice.nodeId, wrongHash, "image/jpeg", file.absolutePath)

            assertNull(rig.peerMap[alice.nodeId])
            coVerify(exactly = 0) { rig.blobs.insertArrived(any(), any(), any()) }
            coVerify(exactly = 0) { rig.blobs.insert(any(), any(), any()) }
            assertFalse("a spoofed avatar's staging file is deleted", file.exists())
        }

    @Test
    fun onAvatarReceivedDropsAnExplicitPushedAvatar() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bytes = byteArrayOf(7, 7, 7, 7)
            val hash = sha256Hex(bytes)
            coEvery { rig.imageScreening.isImageFlagged(hash) } returns true
            val file = File.createTempFile("avatar", ".bin").apply { writeBytes(bytes) }

            rig.pipeline.onAvatarReceived(alice.nodeId, hash, "image/jpeg", file.absolutePath)

            assertNull("an explicit avatar is not adopted onto the peer", rig.peerMap[alice.nodeId]?.avatarHash)
            // Its bytes go and its verdict stays (ADR 2026-11.4ckq), so the database re-arm never fetches it again.
            coVerify { rig.blobs.dropRefusedFace(hash) }
        }

    @Test
    fun anObtainedBlobIsNotScreenedWithoutAKey() =
        runTest {
            val rig = Rig(backgroundScope)
            // No attachment key held (the harness default) → screening is skipped, no bitmap decode.
            rig.pipeline.onObtained("somehash")

            coVerify { rig.messages.attachmentKeyForHash("somehash") }
            coVerify(exactly = 0) { rig.imageScreening.screenImage(any(), any()) }
            coVerify(exactly = 0) { rig.imageScreening.screenAttachment(any(), any(), any(), any()) }
        }

    @Test
    fun screenEncryptedAttachmentReturnsWhenTheBlobIsAbsent() =
        runTest {
            val rig = Rig(backgroundScope)
            // We hold the key but not the ciphertext blob yet → nothing to screen.
            coEvery { rig.messages.attachmentKeyForHash("h2") } returns "a2V5"

            rig.pipeline.onObtained("h2")

            coVerify { rig.blobs.bytes("h2") }
            coVerify(exactly = 0) { rig.imageScreening.screenImage(any(), any()) }
            coVerify(exactly = 0) { rig.imageScreening.screenAttachment(any(), any(), any(), any()) }
        }

    @Test
    fun aSealedCardIsDecryptedAndScreenedAsACardOnceItsBytesLand() =
        runTest {
            // A link-preview card in a DM is sealed like any attachment; the container is opened after decryption
            // and screened as a card (picture and text), under the ciphertext hash the row and the UI both use.
            val rig = Rig(backgroundScope)
            val plain = LinkPreviewBlob(LinkPreviewBlob.VERSION, "https://example.com/", "Title").encode()
            val sealed = AttachmentCrypto.seal(plain)
            coEvery { rig.messages.attachmentKeyForHash("card-ct") } returns b64(sealed.key)
            coEvery { rig.messages.attachmentMimeForHash("card-ct") } returns LinkPreviewBlob.MIME
            coEvery { rig.blobs.bytes("card-ct") } returns sealed.blob

            rig.pipeline.onObtained("card-ct")

            coVerify { rig.imageScreening.screenAttachment("card-ct", plain, LinkPreviewBlob.MIME, isRoom = false) }
        }

    @Test
    fun aRoomCardHeldBeforeItsRowArrivedIsScreenedAsACardAtDelivery() =
        runTest {
            // The blob was relayed first (so saveIncoming saw no row and could only try it as an image, a no-op on
            // a container); when the room message arrives naming it, the delivery screens it as a card, room scope.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val container = LinkPreviewBlob(LinkPreviewBlob.VERSION, "https://example.com/", "Title").encode()
            coEvery { rig.blobStore.has("card-plain") } returns true
            coEvery { rig.blobs.bytes("card-plain") } returns container
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "room-card",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = null,
                    payload =
                        WireCodec.encodePayload(
                            ChatContent(
                                body = "see https://example.com/",
                                attachmentHash = "card-plain",
                                attachmentMime = LinkPreviewBlob.MIME,
                            ),
                        ),
                )

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            coVerify { rig.imageScreening.screenAttachment("card-plain", container, LinkPreviewBlob.MIME, isRoom = true) }
        }

    @Test
    fun aDmWithAnUnsupportedEnvelopeVersionIsDropped() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.dmWithEnvVersion(alice, rig.self, id = "dmv", v = EncEnvelope.MAX_SUPPORTED_VERSION + 1)

            rig.deliver(alice, env)

            assertEquals(1L, rig.drops(DropReason.UNKNOWN_ENVELOPE_VERSION))
            assertFalse(rig.msgMap.containsKey("dmv"))
        }

    // --- post-quantum: v4, the lock and the re-root (ADR 2026-11.d97g, the pqxdh contract §6–§9) ---

    /**
     * [author]'s session confirmed by a frame the rig seals back (the author opens it), after [author]'s first contact has
     * reached the rig: its frames carry no init from then on — the only unsigned tick a build of this stage sends
     * (`MeshManager` signs a tick that rides an init). The door itself still admits a classical init on an unsigned v3 tick
     * (`ratchet-v1.json`'s `ctlPlane` step 17); these fixtures model the sender as it is.
     */
    private suspend fun Rig.confirm(author: V2Author) {
        val aad = "confirm|${author.party.nodeId}".toByteArray()
        val back = checkNotNull(ratchet.sealDm(author.party.nodeId, author.party.bundle.dhPublicKey(), null, "back".toByteArray(), aad, 5L))
        author.confirmFrom(back, aad)
    }

    /** A pinned, ratchet-capable [p] whose prekey we hold, so a reset toward it can be sealed. */
    private fun Rig.pinRatchetPeer(p: Party): RatchetEngine.PeerPrekey {
        val pub = RatchetCrypto.generateKeyPair().pub
        pinRatchetCapable(p, pub)
        return RatchetEngine.PeerPrekey(2, pub)
    }

    /** The DM frames the pipeline originated toward [p]: their envelopes, decoded. */
    private fun Rig.sentTo(p: Party): List<EncEnvelope> =
        originated.filter { it.recipientId == p.nodeId }.mapNotNull { WireCodec.decodePayload<ChatContent>(it.payload)?.enc }

    /**
     * Contract §2 and WIRE_COMPAT rule 5: an envelope of a version this build does not read — v5 always, v4 with post-quantum
     * off — is dropped locally and still carried (the carry gate never reads `v`) and kept in custody for onward relay.
     */
    @Test
    fun anEnvelopeOfAnUnknownVersionIsDroppedLocallyAndStillCarried() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetPeer(alice)
            val v5 = rig.dmWithEnvVersion(alice, rig.self, id = "dm-v5", v = EncEnvelope.MAX_SUPPORTED_VERSION + 1)
            assertTrue(rig.pipeline.canCarry(alice.sign(v5), v5))
            rig.deliver(alice, v5)
            assertEquals(1L, rig.drops(DropReason.UNKNOWN_ENVELOPE_VERSION))
            assertFalse(rig.msgMap.containsKey("dm-v5"))
            assertTrue("custodied for onward relay", rig.forwardStore.has("dm-v5"))

            val v4 = V2Author(alice, rig, kem = rig.selfKem()).dm("dm-v4", "post-quantum")
            assertEquals(EncEnvelope.VERSION_DM_PQ, WireCodec.decodePayload<ChatContent>(v4.payload)?.enc?.v)
            assertTrue(rig.pipeline.canCarry(alice.sign(v4), v4))
            rig.deliver(alice, v4)
            assertEquals("post-quantum off reads v4 as a shipped build does", 2L, rig.drops(DropReason.UNKNOWN_ENVELOPE_VERSION))
            assertFalse(rig.msgMap.containsKey("dm-v4"))
            assertTrue(rig.forwardStore.has("dm-v4"))
            assertNull(rig.ratchetStore.session(alice.nodeId))
        }

    /** Contract §6: with post-quantum on, a v4 first contact opens, delivers, and holds a post-quantum root. */
    @Test
    fun aV4FirstContactOpensUnderAPostQuantumRoot() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pinRatchetPeer(alice)
            rig.deliver(alice, V2Author(alice, rig, kem = rig.selfKem()).dm("pq-1", "hello"))
            assertEquals("hello", rig.msgMap["pq-1"]?.body)
            assertTrue(checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
        }

    /**
     * The bad headers (contract §6), refused before any key work and never reset evidence: a v4 envelope without its init's
     * KEM half, a v2 envelope claiming v4, and a v3 envelope carrying a KEM half.
     */
    @Test
    fun aV4WithoutItsKemHalfOrAV3CarryingOneIsABadHeader() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pinRatchetPeer(alice)
            val stripped =
                V2Author(alice, rig, kem = rig.selfKem()).dm("bad-1", "x", mutateHeader = { h ->
                    RatchetHeader(h.se, h.ek, h.pe, h.n, h.init?.let { RatchetInit(it.eph, it.pkid, it.at) }, h.flags)
                })
            rig.deliver(alice, stripped)
            rig.deliver(alice, V2Author(alice, rig).dm("bad-2", "x", versionOverride = EncEnvelope.VERSION_DM_PQ))
            rig.deliver(alice, V2Author(alice, rig, kem = rig.selfKem()).dm("bad-3", "x", versionOverride = EncEnvelope.VERSION_DM_V3))
            assertEquals(3L, rig.drops(DropReason.RATCHET_BAD_HEADER))
            assertTrue(rig.msgMap.isEmpty())
            assertNull(rig.ratchetStore.session(alice.nodeId))
            assertTrue("no reset", rig.sentTo(alice).isEmpty())
        }

    /**
     * The lock (contract §8, revision 1): a classical init from a peer whose post-quantum key is pinned is refused, counted,
     * and — signed, in era, ready toward it — answered at once by our post-quantum reset (threshold one): v4, `FLAG_RESET`,
     * `CTL_SESSION_RESET`. A second refusal inside the 6 h floor sends nothing more.
     */
    @Test
    fun aClassicalInitFromALockedPeerIsRefusedAndAnsweredByOnePostQuantumReset() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pinRatchetPeer(alice)
            rig.pinPq(alice)
            rig.deliver(alice, V2Author(alice, rig).dm("classical-1", "downgraded"))
            assertEquals(1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertFalse(rig.msgMap.containsKey("classical-1"))
            val reset = rig.sentTo(alice).single()
            assertEquals(EncEnvelope.VERSION_DM_PQ, reset.v)
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(reset.r).flags)
            assertTrue(checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
            assertTrue("the frame's re-seal under the same id is let through", rig.reopened.contains("classical-1" to alice.nodeId))

            rig.deliver(alice, V2Author(alice, rig, at = 6L).dm("classical-2", "again"))
            assertEquals(2L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertEquals("our own v4 init now answers the second refusal (meetsOwnInit): nothing more goes", 1, rig.sentTo(alice).size)
        }

    /**
     * Revision 8: refusing a classical init from a locked peer we are not ready toward (its prekey aged past 28 days)
     * raises one post-quantum want for it, and no classical reset ever goes to it.
     */
    @Test
    fun aRefusalWeAreNotReadyForRaisesAWantAndSendsNoReset() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pinRatchetPeer(alice)
            rig.pinPq(alice, version = rig.nowMs - PqReadiness.PQ_PREKEY_MAX_AGE_MS - 60_000L)
            rig.deliver(alice, V2Author(alice, rig).dm("classical-1", "downgraded"))
            assertEquals(1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertEquals(listOf(alice.nodeId), rig.downgradeWants)
            assertTrue(rig.sentTo(alice).isEmpty())
        }

    /**
     * Counted only in era (contract §8, pz9g): a classical init sealed before the session we initiated began is refused but
     * never answered by a reset — custody's re-serve of the peer's past is no evidence. And an unsigned v4 frame is refused at
     * the door, before any open, and never counted (contract §6).
     */
    @Test
    fun aPreEraRefusalOrAnUnsignedV4NeverSendsAReset() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            val spk = rig.pinRatchetPeer(alice)
            val now = System.currentTimeMillis()
            assertNotNull(rig.ratchet.sealDm(alice.nodeId, alice.bundle.dhPublicKey(), spk, "ours".toByteArray(), AAD_PQ, now))
            rig.pinPq(alice)
            rig.deliver(alice, V2Author(alice, rig).dm("old-1", "from before our init", sentAt = 5L))
            assertEquals(1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertTrue("pre-era: no reset", rig.sentTo(alice).isEmpty())
            assertTrue("and no want", rig.downgradeWants.isEmpty())

            val unsigned =
                V2Author(
                    alice,
                    rig,
                    kem = rig.selfKem(),
                ).dm("unsigned-1", "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new())
            rig.pipeline.onDeliver(
                WireEnvelope(relay = false, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(unsigned)),
                unsigned,
                alice.nodeId,
            )
            assertEquals(1L, rig.drops(DropReason.UNSIGNED_REFUSED))
            assertEquals("never counted", 1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
        }

    /** The lock's v1 half (contract §8, revision 1): a v1 DM to us from a locked peer is refused; a group frame never is. */
    @Test
    fun aV1DmFromALockedPeerIsRefusedAndAGroupFrameIsNot() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pinRatchetPeer(alice)
            rig.pinPq(alice)
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "v1-dm", body = "v1"))
            assertEquals(1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertFalse(rig.msgMap.containsKey("v1-dm"))
            assertEquals("counted after the pin: the post-quantum reset goes", 1, rig.sentTo(alice).size)

            val group = rig.group(members = listOf(rig.self.nodeId, alice.nodeId), createdBy = alice.nodeId)
            val header = MessageCrypto.header("v1-group", alice.nodeId, 5L, group.id)
            val enc =
                checkNotNull(
                    alice.crypto.seal(
                        MessageContent(body = "group").encode(),
                        header,
                        mapOf(rig.self.nodeId to rig.self.bundle),
                    ),
                )
            val groupFrame =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "v1-group",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    group = group,
                    payload = WireCodec.encodePayload(ChatContent(enc = enc)),
                )
            rig.deliver(alice, groupFrame)
            assertEquals("a group v1 frame is never a downgrade", 1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertEquals("and it is delivered", "group", rig.msgMap["v1-group"]?.body)
        }

    /**
     * The re-root (contract §9): a v4 init with `FLAG_RESET` and `CTL_PQ_ROOT` replaces the classical session through the
     * ordinary path, and nothing else happens — no re-seal, no forced seed flush, no row, and no echo.
     */
    @Test
    fun aPostQuantumReRootReplacesTheSessionAndDoesNothingElse() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pinRatchetPeer(alice)
            rig.deliver(alice, V2Author(alice, rig).dm("classical", "hello"))
            assertFalse(checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
            rig.originated.clear()
            rig.resealed.clear()
            rig.groupKeysFlushed.clear()

            val reRoot =
                V2Author(alice, rig, at = 2 * 60_000L, kem = rig.selfKem())
                    .dm("re-root", "", ctl = MessageContent.CTL_PQ_ROOT, sentAt = 2 * 60_000L, flags = RatchetHeader.FLAG_RESET)
            rig.deliver(alice, reRoot)
            val session = checkNotNull(rig.ratchetStore.session(alice.nodeId))
            assertTrue("replaced under the post-quantum init", session.rootIsPq)
            assertFalse(session.prevRootIsPq)
            assertNotNull("the old root drains", session.prevRoot)
            assertTrue("no 24 h re-seal", rig.resealed.isEmpty())
            assertTrue("no forced seed flush", rig.groupKeysFlushed.isEmpty())
            assertFalse("no row", rig.msgMap.containsKey("re-root"))
            assertTrue("no echo", rig.sentTo(alice).none { it.v == EncEnvelope.VERSION_DM_PQ })
        }

    /**
     * The kind rule's re-seal (contract §8, revision 1): our own classical first contact crosses the peer's post-quantum
     * init; we adopt theirs whatever the ids, and the DMs we sealed under ours are handed to the re-seal from its stamp.
     */
    @Test
    fun adoptingAPostQuantumInitOverOurClassicalOneReSealsWhatWeSentUnderIt() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            val spk = rig.pinRatchetPeer(alice)
            val ours = 1_000L
            assertNotNull(rig.ratchet.sealDm(alice.nodeId, alice.bundle.dhPublicKey(), spk, "ours".toByteArray(), AAD_PQ, ours))
            rig.deliver(alice, V2Author(alice, rig, at = 2_000L, kem = rig.selfKem()).dm("theirs", "hello", sentAt = 2_000L))
            assertEquals("hello", rig.msgMap["theirs"]?.body)
            assertTrue(checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
            assertEquals("the whole window (revision 17)", listOf(alice.nodeId to 0L), rig.resealedSince)
        }

    /**
     * The stage 3 crypto review's era test: a classical init from a locked peer that meets our own post-quantum init still
     * unanswered (the race branch) is refused and counted, but answered by nothing more — the kind rule makes the peer adopt
     * ours, and a reset on top would only re-root past it. No reset, no want.
     */
    @Test
    fun aRefusalThatMeetsOurOwnPostQuantumInitSendsNoReset() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            val spk = rig.pinRatchetPeer(alice)
            rig.pinPq(alice)
            assertNotNull(rig.ratchet.sealDm(alice.nodeId, alice.bundle.dhPublicKey(), spk, "ours".toByteArray(), AAD_PQ, 1_000L))
            assertTrue(checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)

            rig.deliver(alice, V2Author(alice, rig, at = 2_000L).dm("classical-late", "x", sentAt = 2_000L))
            assertEquals(1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertTrue("no reset", rig.sentTo(alice).isEmpty())
            assertTrue("no want", rig.downgradeWants.isEmpty())
            assertTrue("our own init stands", checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
        }

    /**
     * The stage 3 reviews: an unsigned v3 tick carrying a classical init from a locked peer is anyone's bytes — counted
     * `UNSIGNED_REFUSED` and nothing else: no `pqDowngradeRefused`, no reset, no want. A signed v1 DM older than the pin is
     * counted as a downgrade but answered by nothing.
     */
    @Test
    fun anUnsignedOrPrePinRefusalIsNeverEvidence() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pinRatchetPeer(alice)
            rig.pinPq(alice, pinnedAt = 20 * 60_000L)

            val tick = V2Author(alice, rig).dm("u-tick", "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new(), v3 = true)
            assertNotNull(
                WireCodec
                    .decodePayload<ChatContent>(tick.payload)
                    ?.enc
                    ?.r
                    ?.init,
            )
            rig.pipeline.onDeliver(unsigned(tick), tick, alice.nodeId)
            assertEquals(1L, rig.drops(DropReason.UNSIGNED_REFUSED))
            assertEquals(0L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertEquals(0L, rig.metrics.keys().pqDowngradeRefused)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "v1-old", body = "before the pin"))
            assertEquals(1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertEquals(1L, rig.metrics.keys().pqDowngradeRefused)
            assertTrue("nothing sent", rig.sentTo(alice).isEmpty())
            assertTrue("nothing asked", rig.downgradeWants.isEmpty())
        }

    /**
     * The stage 3 crypto review: a peer's post-quantum reset that wins over our own classical init by kind re-seals our
     * unacked DMs once — the reset's own recovery — never a second time through the kind rule's re-seal.
     */
    @Test
    fun aPostQuantumResetOverOurClassicalInitReSealsOnce() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            val spk = rig.pinRatchetPeer(alice)
            assertNotNull(rig.ratchet.sealDm(alice.nodeId, alice.bundle.dhPublicKey(), spk, "ours".toByteArray(), AAD_PQ, 1_000L))
            rig.resealed.clear()
            rig.deliver(
                alice,
                V2Author(alice, rig, at = 2_000L, kem = rig.selfKem())
                    .dm("pq-reset", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 2_000L, flags = RatchetHeader.FLAG_RESET),
            )
            assertTrue(checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
            assertEquals("the reset's own re-seal", listOf(alice.nodeId), rig.resealed)
            assertTrue("and not the kind rule's too", rig.resealedSince.isEmpty())
        }

    /**
     * The pqxdh contract §8, revision 10: a pinned peer outside the keep set isn't locked. Its classical first contact and
     * its v1 DM open as before, uncounted; but a classical init that would replace a post-quantum root with it is dropped
     * (`RATCHET_CLASSICAL_REFUSED`), with no count, no reset and no want.
     */
    @Test
    fun aPinnedStrangerIsNotLockedButNeverReplacesAPostQuantumRoot() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pinRatchetPeer(alice)
            rig.pinPq(alice, kept = false)
            rig.deliver(alice, V2Author(alice, rig).dm("first", "hello"))
            assertEquals("hello", rig.msgMap["first"]?.body)
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "v1", body = "v1"))
            assertEquals("v1", rig.msgMap["v1"]?.body)
            assertEquals(0L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))

            val bob = party()
            rig.pinRatchetPeer(bob)
            rig.pinPq(bob, kept = false)
            rig.deliver(bob, V2Author(bob, rig, kem = rig.selfKem()).dm("pq", "post-quantum"))
            assertTrue(checkNotNull(rig.ratchetStore.session(bob.nodeId)).rootIsPq)
            rig.originated.clear() // the DM's own receipt
            rig.deliver(
                bob,
                V2Author(bob, rig, at = 2 * 60_000L).dm("classical-reset", "", sentAt = 2 * 60_000L, flags = RatchetHeader.FLAG_RESET),
            )
            assertEquals(1L, rig.drops(DropReason.RATCHET_CLASSICAL_REFUSED))
            assertEquals(0L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            assertEquals(0L, rig.metrics.keys().pqDowngradeRefused)
            assertTrue("the post-quantum root stands", checkNotNull(rig.ratchetStore.session(bob.nodeId)).rootIsPq)
            assertTrue(rig.sentTo(bob).isEmpty())
            assertTrue(rig.downgradeWants.isEmpty())
        }

    /**
     * The pqxdh contract §8, revision 10: a restored phone's classical reset (its backup predates `CAP_PQ`) meets a peer
     * that has it locked; the peer refuses it unread and answers with its own v4 reset. Adopting that by kind, the restored
     * phone asks again: a `CTL_SESSION_RESET` sealed under the adopted root as its responder — no init, no flag — so the
     * peer's ordinary ctl arm re-seals its downtime DMs and force-flushes its seeds.
     */
    @Test
    fun adoptingAPostQuantumResetOverOurOwnClassicalResetAsksAgainUnderTheNewRoot() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            val spk = rig.pinRatchetPeer(alice)
            rig.pqKept += alice.nodeId
            val ours =
                rig.ratchet.sealResetDm(
                    alice.nodeId,
                    alice.bundle.dhPublicKey(),
                    spk,
                    MessageContent(body = "", ctl = MessageContent.CTL_SESSION_RESET).encode(),
                    AAD_PQ,
                    1_000L,
                    RatchetSessions.ResetCause.AFTER_WIPE,
                )
            assertTrue((ours as RatchetSessions.ResetSeal.Sealed).reRooted)
            rig.originated.clear()
            rig.resealed.clear()

            val author = V2Author(alice, rig, at = 2_000L, kem = rig.selfKem())
            rig.deliver(
                alice,
                author.dm("pq-reset", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 2_000L, flags = RatchetHeader.FLAG_RESET),
            )
            val held = checkNotNull(rig.ratchetStore.session(alice.nodeId))
            assertTrue(held.rootIsPq)
            assertFalse("we are the adopted root's responder", held.weAreInitiator)
            assertEquals("the peer's own reset re-seals our side once", listOf(alice.nodeId), rig.resealed)

            val ask = rig.originated.single { it.recipientId == alice.nodeId }
            val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(ask.payload)?.enc)
            assertNull("as responder: no init", enc.r?.init)
            assertEquals(0, checkNotNull(enc.r).flags)
            assertEquals("and the peer reads our reset's ask", MessageContent.CTL_SESSION_RESET, author.openFrom(ask).ctl)
        }

    /**
     * Security (revision 10): no reset goes to a stranger. A stranger that draws our classical reset and answers with a v4
     * init wins by kind, as anyone's does, but is never asked again: no `CTL_SESSION_RESET` follows.
     */
    @Test
    fun aStrangerThatWinsOverOurClassicalResetIsNeverAskedAgain() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            val spk = rig.pinRatchetPeer(alice)
            val ours =
                rig.ratchet.sealResetDm(
                    alice.nodeId,
                    alice.bundle.dhPublicKey(),
                    spk,
                    MessageContent(body = "", ctl = MessageContent.CTL_SESSION_RESET).encode(),
                    AAD_PQ,
                    1_000L,
                    RatchetSessions.ResetCause.UNREADABLE,
                )
            assertTrue("our classical reset went", ours is RatchetSessions.ResetSeal.Sealed)
            rig.originated.clear()
            rig.deliver(
                alice,
                V2Author(alice, rig, at = 2_000L, kem = rig.selfKem())
                    .dm("pq-reset", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 2_000L, flags = RatchetHeader.FLAG_RESET),
            )
            assertTrue(checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
            assertTrue("no ask to a stranger", rig.originated.none { it.recipientId == alice.nodeId })
        }

    /**
     * Revision 11's Q5: only our own *post-quantum* init exempts a refusal. Our own classical init unanswered is refused by
     * the locked peer too, so its in-era classical init is answered by our v4 reset at once.
     */
    @Test
    fun aRefusalOverOurOwnClassicalInitIsAnsweredByThePostQuantumReset() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            val spk = rig.pinRatchetPeer(alice)
            assertNotNull(rig.ratchet.sealDm(alice.nodeId, alice.bundle.dhPublicKey(), spk, "ours".toByteArray(), AAD_PQ, 1_000L))
            assertFalse(checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
            rig.pinPq(alice)

            rig.deliver(alice, V2Author(alice, rig, at = 2_000L).dm("classical", "x", sentAt = 2_000L))
            assertEquals(1L, rig.drops(DropReason.RATCHET_DOWNGRADE_REFUSED))
            val reset = rig.sentTo(alice).single()
            assertEquals(EncEnvelope.VERSION_DM_PQ, reset.v)
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(reset.r).flags)
        }

    /**
     * The pqxdh contract §8, revision 16: threshold-one resets to peers kept only through a group share one budget of 4 an
     * hour; the fifth is declined (counted, left to the 3-frame heuristic), while a direct contact is never capped. Every
     * signed refusal still counts `pqDowngradeRefused`.
     */
    @Test
    fun groupOnlyPeersShareAnHourlyResetBudgetAndADirectContactIsNeverCapped() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val peers = (1..5).map { party() }
            peers.forEachIndexed { i, p ->
                rig.pinRatchetPeer(p)
                rig.pinPq(p)
                rig.deliver(p, V2Author(p, rig).dm("classical-$i", "x"))
            }
            assertEquals(listOf(1, 1, 1, 1, 0), peers.map { rig.sentTo(it).size })
            assertEquals(1L, rig.metrics.keys().pqDowngradeResetDeclined)
            assertEquals(5L, rig.metrics.keys().pqDowngradeRefused)

            val direct = party()
            rig.pinRatchetPeer(direct)
            rig.pinPq(direct)
            rig.settings.accepted.value = setOf(direct.nodeId)
            rig.deliver(direct, V2Author(direct, rig).dm("classical-direct", "x"))
            assertEquals("a direct contact is never capped", 1, rig.sentTo(direct).size)
            assertEquals(1L, rig.metrics.keys().pqDowngradeResetDeclined)
        }

    /**
     * The stage 3 crypto review: a threshold-one reset that seals nothing (here no prekey pinned for the peer) hands its
     * slot back, so four more group-only peers still get theirs within the hour.
     */
    @Test
    fun aDeclinedResetSpendsNothingOfTheGroupOnlyBudget() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val noPrekey = party()
            rig.pin(noPrekey)
            rig.pinPq(noPrekey)
            rig.deliver(noPrekey, V2Author(noPrekey, rig).dm("declined", "x"))
            assertTrue("declined: nothing sent", rig.sentTo(noPrekey).isEmpty())
            assertEquals(0L, rig.metrics.keys().pqDowngradeResetDeclined)

            val peers = (1..4).map { party() }
            peers.forEachIndexed { i, p ->
                rig.pinRatchetPeer(p)
                rig.pinPq(p)
                rig.deliver(p, V2Author(p, rig).dm("classical-$i", "x"))
            }
            assertEquals("the declined reset spent no slot", listOf(1, 1, 1, 1), peers.map { rig.sentTo(it).size })
            assertEquals(0L, rig.metrics.keys().pqDowngradeResetDeclined)
        }

    /**
     * The security follow-up: past the group-only budget, the 3-frame heuristic takes over — the third distinct refused
     * frame of a declined peer fires its reset — and each declined frame is reopened at the router, so the sender's
     * re-seal under the same id is not deduped.
     */
    @Test
    fun pastTheBudgetTheThirdDistinctRefusalFiresTheHeuristicReset() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            repeat(PQ_RESET_BUDGET_FILL) {
                val p = party()
                rig.pinRatchetPeer(p)
                rig.pinPq(p)
                rig.deliver(p, V2Author(p, rig).dm("spend-$it", "x"))
            }
            val late = party()
            rig.pinRatchetPeer(late)
            rig.pinPq(late)
            val author = V2Author(late, rig)
            rig.deliver(late, author.dm("late-1", "x"))
            rig.deliver(late, author.dm("late-2", "x"))
            assertTrue("two distinct refusals: below the heuristic's three", rig.sentTo(late).isEmpty())
            assertTrue(rig.reopened.contains("late-1" to late.nodeId))
            rig.deliver(late, author.dm("late-3", "x"))
            assertEquals("the third fires the heuristic's reset", 1, rig.sentTo(late).size)
            assertEquals(3L, rig.metrics.keys().pqDowngradeResetDeclined)
        }

    // --- the v2 epoch-ratchet decrypt path ---

    /** Author-side v2 ratchet: real engine state driving real wire frames at the pipeline. */
    private inner class V2Author(
        val party: Party,
        private val rig: Rig,
        /** The author's session-establishment clock (a later value models a wiped, re-initiating device). */
        private val at: Long = 5L,
        /** Our KEM prekey when the author is ready toward us: its init is then post-quantum and its frames v4 (d97g). */
        kem: RatchetEngine.PeerKemPrekey? = null,
    ) {
        private val engine = RatchetEngine()
        private var session: RatchetEngine.SessionState

        /** Our epoch privates by number, so the author can open what the rig seals back ([confirmFrom]). */
        private val localEpochs = mutableMapOf<Int, ByteArray>()

        init {
            val initiation =
                engine.initiate(
                    peerId = rig.self.nodeId,
                    ownIkPriv = party.dhPriv,
                    peerIkPub = rig.self.bundle.dhPublicKey(),
                    peerSpk = RatchetEngine.PeerPrekey(id = SPK_ID, pub = rig.selfSpk.pub),
                    now = at,
                    peerKem = kem,
                )
            session = initiation.session
            localEpochs[initiation.epoch.epoch] = initiation.epoch.priv
        }

        /** Opens [frame], a DM the rig sent the author, and returns its plaintext (the session takes what it teaches). */
        fun openFrom(frame: RelayEnvelope): MessageContent {
            val env = checkNotNull(WireCodec.decodePayload<ChatContent>(frame.payload)?.enc)
            val aad = MessageCrypto.header(frame.id, frame.senderId, frame.sentAt, frame.recipientId.orEmpty())
            return checkNotNull(MessageContent.decode(confirmFrom(env, aad)))
        }

        /**
         * Opens [env], a frame the rig sealed back to the author under [aad], and takes what it teaches: the rig's epoch as
         * the DH base and, sealed against one of ours, the confirmation. From then on the author's frames carry no init —
         * the only kind an unsigned tick may be (the pqxdh contract §6, revision 1).
         */
        fun confirmFrom(
            env: EncEnvelope,
            aad: ByteArray,
        ): ByteArray {
            val r = checkNotNull(env.r)
            val header =
                RatchetEngine.FrameHeader(
                    se = r.se,
                    ek = r.ek,
                    pe = r.pe,
                    n = r.n,
                    init = r.init?.let { RatchetEngine.InitPayload(it.eph, it.pkid, it.at) },
                    flags = r.flags,
                )
            val ctx =
                RatchetEngine.OpenContext(
                    selfNodeId = party.nodeId,
                    peerId = rig.self.nodeId,
                    session = session,
                    recvEpochs = emptyList(),
                    skippedMsgKeys = emptyList(),
                    ownBasePriv = localEpochs[r.pe],
                    ownIkPriv = party.dhPriv,
                    peerIkPub = rig.self.bundle.dhPublicKey(),
                    spkPrivForInit = null,
                )
            val nonce = env.nonce.takeIf { env.v == EncEnvelope.VERSION_RATCHET }
            val opened = engine.open(ctx, header, nonce, env.ct, aad, 5L) as RatchetEngine.OpenOutcome.Opened
            session = opened.delta.session
            check(session.confirmed) { "the rig's frame confirms the author" }
            return opened.plaintext
        }

        @Suppress("LongMethod") // one parameter per field a fixture may seal; the body is one constructor call
        fun dm(
            id: String,
            body: String,
            ctl: Int? = null,
            gk: GroupKeyPayload? = null,
            ack: String? = null,
            rp: ReactionPayload? = null,
            pr: ProfilePayload? = null,
            acks: List<String>? = null,
            xf: TransferPayload? = null,
            cl: CallPayload? = null,
            sc: ScopeConfigPayload? = null,
            /** A presence key (ADR 2026-11.xp6d), beside `ctl = CTL_PRESENCE_KEY`. */
            pk: PresenceKeyPayload? = null,
            sentAt: Long = 5L,
            /** Seal crypto scheme v3 (derived nonce, compact plaintext, header-bound AAD) instead of v2. */
            v3: Boolean = false,
            /** The sealed body's styles (ADR 2026-10.p95v). */
            styles: List<StyleSpan> = emptyList(),
            /** Styles put on the cleartext shell beside the seal — what no honest sender does, and no receiver reads. */
            shellStyles: List<StyleSpan> = emptyList(),
            /** The sealed body's declared language and its author's (ADR 2026-10.t2h6's 2026-10-29 amendment). */
            lang: Int? = null,
            reads: Int? = null,
            /** The read mask (ADR 2026-11.z6jw). */
            rm: Long? = null,
            /** Declarations put on the cleartext shell — what no honest sender does, and no receiver reads. */
            shellLang: Int? = null,
            shellReads: Int? = null,
            /** A sealed picture (ADR 2026-11.sv25): its hash, MIME, key and thumb, inside the plaintext. */
            attachmentHash: String? = null,
            attachmentMime: String? = null,
            attachmentKey: String? = null,
            thumb: Thumb? = null,
            /** A thumb put on the cleartext shell — what no honest sender does, and no receiver reads. */
            shellThumb: Thumb? = null,
            /** Seals these bytes, in the layout [v3] names, in place of the content's: a hostile sender's plaintext. */
            plaintextOverride: ByteArray? = null,
            /** Overrides the envelope's nonce field after sealing — the malformed-shape tests. */
            nonceOverride: ByteArray? = null,
            /** Header flags sealed in (a v4 frame binds them, so [mutateHeader] can't add them after). */
            flags: Int = 0,
            /** Overrides the envelope version after sealing — the bad-header tests. */
            versionOverride: Int? = null,
            mutateHeader: (RatchetHeader) -> RatchetHeader = { it },
        ): RelayEnvelope {
            val to = rig.self.nodeId
            val aad = MessageCrypto.header(id, party.nodeId, sentAt, to)
            val (plain, scheme) =
                MessageContent(
                    body = body,
                    ctl = ctl,
                    gk = gk,
                    ack = ack,
                    rp = rp,
                    pr = pr,
                    acks = acks,
                    xf = xf,
                    cl = cl,
                    sc = sc,
                    pk = pk,
                    styles = styles,
                    lang = lang,
                    reads = reads,
                    rm = rm,
                    attachmentHash = attachmentHash,
                    attachmentMime = attachmentMime,
                    attachmentKey = attachmentKey,
                    thumb = thumb,
                ).let { content ->
                    if (RatchetEngine.sealsV4(session)) SealBytes(content.encode(), EncEnvelope.VERSION_DM_PQ) else content.sealBytes(v3)
                }
            check(!v3 || scheme != EncEnvelope.VERSION_RATCHET) { "fixture asked for v3 but the content has no compact form" }
            val sealed =
                checkNotNull(
                    engine.seal(session, plaintextOverride ?: plain, aad, rig.selfSpk.pub, now = 5L, v3 = v3, flags = flags),
                )
            session = sealed.session
            sealed.newLocalEpoch?.let { localEpochs[it.epoch] = it.priv }
            val h = sealed.header
            val header =
                mutateHeader(
                    RatchetHeader(
                        se = h.se,
                        ek = h.ek,
                        pe = h.pe,
                        n = h.n,
                        init =
                            h.init?.let {
                                RatchetInit(eph = it.eph, pkid = it.pkid, at = it.at, pq = it.pq?.let { pq -> PqInit(pq.kpkid, pq.kct) })
                            },
                        flags = h.flags,
                    ),
                )
            return RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = party.nodeId,
                sentAt = sentAt,
                recipientId = to,
                payload =
                    WireCodec.encodePayload(
                        ChatContent(
                            enc =
                                EncEnvelope(
                                    v = versionOverride ?: scheme,
                                    nonce = nonceOverride ?: sealed.nonce ?: ByteArray(0),
                                    ct = sealed.ct,
                                    keys = emptyList(),
                                    r = header,
                                ),
                            styles = shellStyles,
                            lang = shellLang,
                            reads = shellReads,
                            thumb = shellThumb,
                        ),
                    ),
            )
        }

        /**
         * A direct link's signal frame (ADR 2026-10.a5yj) sealed raw on this author's chain, in a [ChatContent]. This
         * author is an initiator nobody answered, so the header still carries its init — the frame a confirmed sender
         * never seals ([LinkAuthor] is that sender), here for the refusal of exactly that shape.
         */
        fun link(
            id: String,
            signal: LinkSignal,
            sentAt: Long,
            plaintext: ByteArray = WireCodec.encodePayload(signal),
        ): RelayEnvelope {
            val to = rig.self.nodeId
            val aad = MessageCrypto.header(id, party.nodeId, sentAt, to)
            val sealed = checkNotNull(engine.seal(session, plaintext, aad, rig.selfSpk.pub, now = 5L))
            session = sealed.session
            val h = sealed.header
            val init = h.init?.let { RatchetInit(eph = it.eph, pkid = it.pkid, at = it.at) }
            val header = RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n, init = init, flags = h.flags)
            val enc =
                EncEnvelope(
                    v = EncEnvelope.VERSION_RATCHET,
                    nonce = sealed.nonce ?: ByteArray(0),
                    ct = sealed.ct,
                    keys = emptyList(),
                    r = header,
                )
            return RelayEnvelope(
                type = FrameType.LINK,
                id = id,
                senderId = party.nodeId,
                sentAt = sentAt,
                recipientId = to,
                payload = WireCodec.encodePayload(ChatContent(enc = enc)),
            )
        }
    }

    @Test
    fun aV2InitDmDecryptsPersistsAndEstablishesTheSession() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("v2-1", "ratchet hello"))

            assertEquals("ratchet hello", rig.msgMap["v2-1"]?.body)
            val session = rig.ratchetStore.session(alice.nodeId)
            assertTrue(session != null && session.confirmed && !session.weAreInitiator)
            assertEquals(listOf(1), rig.ratchetStore.recvEpochs(alice.nodeId, 1).map { it.next })
            // The DM ack flooded back as usual.
            assertTrue(rig.originated.any { it.type == FrameType.RECEIPT })
            // The confirmed session is a scope-table input landing — reported once, to the spool plane.
            assertEquals(listOf(alice.nodeId), rig.rootChanges)

            // A second frame on the same session steps the chain and moves no root: nothing to report.
            rig.deliver(alice, author.dm("v2-2", "still here"))
            assertEquals("still here", rig.msgMap["v2-2"]?.body)
            assertEquals(listOf(alice.nodeId), rig.rootChanges)
        }

    @Test
    fun v2OutOfOrderDeliveryDrainsThroughSkippedKeys() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)
            val m0 = author.dm("v2-m0", "first")
            val m1 = author.dm("v2-m1", "second")

            rig.deliver(alice, m1)
            rig.deliver(alice, m0)

            assertEquals("second", rig.msgMap["v2-m1"]?.body)
            assertEquals("first", rig.msgMap["v2-m0"]?.body)
            // The out-of-order key was stored, consumed, and removed.
            assertTrue(rig.ratchetStore.skippedKeys(alice.nodeId, 1, 0).isEmpty())
        }

    @Test
    fun aReServedV2FrameShortCircuitsBeforeTheRatchetAndStillAcks() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)
            val frame = author.dm("v2-r", "once")
            rig.deliver(alice, frame)
            val acksAfterFirst = rig.originated.count { it.type == FrameType.RECEIPT }

            // Nuke the ratchet state entirely: if the re-serve reached the engine it would now fail and
            // count a ratchet drop. The exists-gate must answer before any crypto runs.
            rig.ratchetStore.deletePeer(alice.nodeId)
            rig.deliver(alice, frame)

            assertEquals("once", rig.msgMap["v2-r"]?.body)
            assertEquals(acksAfterFirst + 1, rig.originated.count { it.type == FrameType.RECEIPT })
            assertEquals(0L, rig.drops(DropReason.RATCHET_NO_SESSION))
            assertEquals(0L, rig.drops(DropReason.DECRYPT_FAILED))
            assertEquals("the establishment reported once; the re-serve never reached the ratchet", listOf(alice.nodeId), rig.rootChanges)
        }

    // --- the compact LoRa door (ADR 2026-10.x9fa) ---

    /** What the seal hands the pipeline for a compact copy of [content] from [from]: the sender is the index's, never the packet's. */
    private fun openedFrom(
        from: Party,
        id: String,
        content: MessageContent,
        sentAt: Long = 5L,
    ): OpenedDirect = OpenedDirect(from.nodeId, id, sentAt, checkNotNull(MessageContentV2.encodeOrNull(content)))

    /** [alice] as a contact whose board may carry a compact copy: ratchet-capable, accepted, and claiming the door. */
    private fun Rig.pinLoraPeer(alice: Party) {
        pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
        peerMap[alice.nodeId] = peerMap.getValue(alice.nodeId).copy(capabilities = Protocol.LOCAL_CAPABILITIES or Protocol.CAP_LORA_DIRECT)
        settings.accepted.value = settings.accepted.value + alice.nodeId
    }

    private suspend fun Rig.seen(id: String) = db.loraDirectSeenDao().find(id)

    @Test
    fun aCompactDmIsDeliveredOnceMarkedAndItsTickHeldForTheBoard() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val id = FrameId.new()

            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "over the air")))

            val row = checkNotNull(rig.msgMap[id])
            assertEquals("over the air", row.body)
            assertEquals(alice.nodeId, row.senderId)
            assertEquals(rig.self.nodeId, row.recipientId)
            assertEquals(alice.nodeId, row.conversationId)
            assertEquals(DeliveryPlane.LoRa.code, row.receivedVia)
            val mark = checkNotNull(rig.seen(id))
            assertEquals(alice.nodeId, mark.peerId)
            assertFalse("the signed copy's ratchet step is still owed", mark.ratchetDone)
            assertEquals("the ✓✓ waits for the board's coalesced tick (ADR 054)", listOf(id), rig.dmAcks.pending(alice.nodeId))
            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertEquals(1L, rig.metrics.lora().loraTickDeferred)
            assertEquals("the first copy is no duplicate", 0L, rig.metrics.lora().loraDirectDuplicates)

            // The packet replayed (a resend, a re-probe, a captured copy): refused before anything is written, acked again
            // — a second deferral into the same pending id (the coalescer's set holds it once either way) — and counted
            // absorbed, the event a doubled MeshCore attempt's scenario waits on (ADR 2026-11.gsqu's Stage 8 amendment).
            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "over the air, again")))
            assertEquals("over the air", rig.msgMap[id]?.body)
            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertEquals("acked again", 2L, rig.metrics.lora().loraTickDeferred)
            assertEquals("absorbed", 1L, rig.metrics.lora().loraDirectDuplicates)
            assertEquals(listOf(id), rig.dmAcks.pending(alice.nodeId))
        }

    /**
     * Crypto 1: the signed copy of a DM the compact copy delivered opens through the ratchet alone — the key it would
     * have left skipped is consumed, the row the compact copy wrote is not rewritten, and the inline ack the compact copy
     * shed is applied off the signed one.
     */
    @Test
    fun theSignedCopyOfACompactDmRunsTheRatchetAloneAndLeavesNoSkippedKey() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val mine = FrameId.new()
            rig.msgMap[mine] =
                MessageEntity(
                    id = mine,
                    senderId = rig.self.nodeId,
                    recipientId = alice.nodeId,
                    conversationId = alice.nodeId,
                    body = "q",
                    sentAt = 1L,
                    received = false,
                )
            val author = V2Author(alice, rig)
            val (id0, id1) = FrameId.new() to FrameId.new()
            val signed0 = author.dm(id0, "first", acks = listOf(mine), v3 = true)
            val signed1 = author.dm(id1, "second", v3 = true)

            rig.pipeline.deliverLoraDirect(openedFrom(alice, id0, MessageContent(body = "first")))
            rig.deliver(alice, signed1)
            assertEquals("second", rig.msgMap[id1]?.body)
            assertTrue(
                "index 0 is a skipped key while its signed copy is out",
                rig.ratchetStore.skippedKeys(alice.nodeId, 1, 0).isNotEmpty(),
            )
            assertTrue("no ack applied yet", rig.receiptMap.isEmpty())

            rig.deliver(alice, signed0)

            assertTrue("consumed by the ratchet-only open", rig.ratchetStore.skippedKeys(alice.nodeId, 1, 0).isEmpty())
            assertEquals("the compact copy's row stands", DeliveryPlane.LoRa.code, rig.msgMap[id0]?.receivedVia)
            assertTrue(checkNotNull(rig.seen(id0)).ratchetDone)
            assertEquals("the inline ack rode the signed copy", setOf(mine to alice.nodeId), rig.receiptMap.keys)
            coVerify(exactly = 2) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertEquals(0L, rig.drops(DropReason.LORA_DIRECT_RATCHET_MISSED))
        }

    /**
     * Q1: every frame of the opening run by LoRa, the X3DH init with it. The signed copy's ratchet-only open processes the
     * init, so the session confirms (and is reported to the spool plane) exactly as it would have without the LoRa leg,
     * and the next DM, signed only, opens through the ratchet.
     */
    @Test
    fun anOpeningRunThatCameByLoraStillEstablishesTheSessionWhenItsSignedCopyLands() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val author = V2Author(alice, rig)
            val id = FrameId.new()
            val signed = author.dm(id, "hello", v3 = true)

            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "hello")))
            assertNull("no session from the compact copy", rig.ratchetStore.session(alice.nodeId))

            rig.deliver(alice, signed)
            val session = checkNotNull(rig.ratchetStore.session(alice.nodeId))
            assertTrue(session.confirmed && !session.weAreInitiator)
            assertEquals(listOf(alice.nodeId), rig.rootChanges)

            val next = FrameId.new()
            rig.deliver(alice, author.dm(next, "on the ratchet", v3 = true))
            assertEquals("on the ratchet", rig.msgMap[next]?.body)
        }

    /**
     * #261: the compact copy and the signed copy of a first contact's DM land at once, on two coroutines, and the compact
     * copy's transaction (mark and row together) commits inside the signed copy's pre-decrypt gate, before the gate's row
     * read answers. The signed copy still opens through the ratchet and the init is processed. The gate once read the mark
     * first, and a row seen after a missing mark acked the copy unopened, leaving no session. A commit between the two reads
     * (a mark and no row) takes the deleted message's door, `aDeletedCompactDmStaysDeletedWhenItsPacketReplaysOrItsSignedCopyLands`.
     */
    @Test
    fun aCompactCopyCommittingBeforeTheSignedCopysRowReadStillLetsItsInitThrough() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val author = V2Author(alice, rig)
            val id = FrameId.new()
            val signed = author.dm(id, "hello", v3 = true)
            var interleaved = false
            coEvery { rig.messages.senderOf(id) } coAnswers {
                if (!interleaved) {
                    interleaved = true
                    rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "hello")))
                }
                rig.msgMap[id]?.senderId
            }

            rig.deliver(alice, signed)

            assertTrue("the compact copy committed inside the gate", interleaved)
            assertEquals("the compact copy's row stands", DeliveryPlane.LoRa.code, rig.msgMap[id]?.receivedVia)
            val session = checkNotNull(rig.ratchetStore.session(alice.nodeId)) { "the signed copy's init was never processed" }
            assertTrue(session.confirmed && !session.weAreInitiator)
            assertTrue(checkNotNull(rig.seen(id)).ratchetDone)
            assertEquals(0L, rig.drops(DropReason.LORA_DIRECT_RATCHET_MISSED))
            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    /** A ratchet-only open that fails is its own count and never reset evidence (Crypto 1); the row and the ack stand. */
    @Test
    fun aFailedRatchetOnlyOpenIsCountedAndNeverFeedsTheResetHeuristic() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val author = V2Author(alice, rig)
            repeat(RatchetSessions.RESET_DISTINCT_FRAMES) {
                val id = FrameId.new()
                rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "unreadable $it")))
                // A signed copy the ratchet cannot open: no init, a base epoch we never minted.
                rig.deliver(
                    alice,
                    author.dm(
                        id,
                        "unreadable $it",
                        v3 = true,
                    ) { h -> RatchetHeader(se = h.se, ek = h.ek, pe = 1, n = h.n, init = null, flags = h.flags) },
                )
            }

            assertEquals(RatchetSessions.RESET_DISTINCT_FRAMES.toLong(), rig.drops(DropReason.LORA_DIRECT_RATCHET_MISSED))
            // onRatchetFailure counts one of these before it ever asks the heuristic: none, so three distinct failed ids
            // were never evidence.
            assertEquals(
                0L,
                rig.drops(DropReason.RATCHET_NO_SESSION) + rig.drops(DropReason.RATCHET_EPOCH_GONE) +
                    rig.drops(DropReason.RATCHET_AEAD_FAIL),
            )
            assertEquals(RatchetSessions.RESET_DISTINCT_FRAMES, rig.msgMap.size)
            // The re-ack is an answer with no session to answer under: declined, and never the cleartext receipt — each
            // id held for MeshManager to seal once a session is answered, none released.
            assertTrue(rig.originated.none { it.type == FrameType.RECEIPT })
            assertEquals(
                rig.msgMap.keys
                    .map { alice.nodeId to it }
                    .toSet(),
                rig.heldTicks.toSet(),
            )
            assertEquals(RatchetSessions.RESET_DISTINCT_FRAMES, rig.heldTicks.size)
            assertTrue(rig.releasedTicks.isEmpty())
            assertNull("nor a fresh init of ours", rig.ratchetStore.session(alice.nodeId))
        }

    /** Every signed-first DM from a pinned peer is marked, whatever capability we hold for them (a stale profile). */
    @Test
    fun aSignedFirstDmIsMarkedWhateverCapabilityWeHoldForItsSender() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val id = FrameId.new()
            rig.deliver(alice, V2Author(alice, rig).dm(id, "no door claimed", v3 = true))
            assertTrue(checkNotNull(rig.seen(id)).ratchetDone)
            rig.msgMap.remove(id)
            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "no door claimed")))
            assertNull("a re-aired compact copy cannot bring it back", rig.msgMap[id])
        }

    /** Crypto 2 / Q2: a deleted compact-delivered DM stays deleted whatever copy comes next, and nothing notifies again. */
    @Test
    fun aDeletedCompactDmStaysDeletedWhenItsPacketReplaysOrItsSignedCopyLands() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val author = V2Author(alice, rig)
            val id = FrameId.new()
            val signed = author.dm(id, "delete me", v3 = true)
            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "delete me")))
            rig.msgMap.remove(id) // LocalMessageDelete: the row goes, the mark stays

            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "delete me")))
            assertNull("the replay brings nothing back", rig.msgMap[id])
            rig.deliver(alice, signed)
            assertNull("nor does the signed copy", rig.msgMap[id])
            assertTrue("whose ratchet step still ran", checkNotNull(rig.seen(id)).ratchetDone)
            assertTrue(checkNotNull(rig.ratchetStore.session(alice.nodeId)).confirmed)
            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    /**
     * A signed copy that lands first marks the id toward a peer that claims the door, so a compact copy their board airs
     * later neither rewrites the row nor resurrects it once deleted — and is acked again, the lost compact ✓✓'s retry.
     */
    @Test
    fun aSignedCopyThatLandsFirstKeepsALateCompactCopyFromRewritingOrResurrecting() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val id = FrameId.new()
            rig.deliver(alice, V2Author(alice, rig).dm(id, "signed first", v3 = true))
            assertTrue(checkNotNull(rig.seen(id)).ratchetDone)
            val plane = rig.msgMap.getValue(id).receivedVia

            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "signed first")))
            assertEquals("not rewritten", plane, rig.msgMap.getValue(id).receivedVia)
            assertEquals("re-acked over the board", listOf(id), rig.dmAcks.pending(alice.nodeId))

            rig.msgMap.remove(id)
            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "signed first")))
            assertNull(rig.msgMap[id])
        }

    /** Q3: a compact ✓✓ ticks only what its authenticated sender was sent; a compact reaction applies under its stamp. */
    @Test
    fun compactReceiptsAndReactionsApplyUnderThePairsOwnSender() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinLoraPeer(alice)
            val toAlice = FrameId.new()
            val toCarol = FrameId.new()
            for ((id, to) in listOf(toAlice to alice, toCarol to carol)) {
                rig.msgMap[id] =
                    MessageEntity(
                        id = id,
                        senderId = rig.self.nodeId,
                        recipientId = to.nodeId,
                        conversationId = to.nodeId,
                        body = "x",
                        sentAt = 1L,
                        received = false,
                    )
            }

            rig.pipeline.deliverLoraDirect(
                openedFrom(
                    alice,
                    FrameId.new(),
                    MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = listOf(toAlice, toCarol)),
                ),
            )
            assertEquals("alice may tick her own, never carol's", setOf(toAlice to alice.nodeId), rig.receiptMap.keys)
            assertEquals(DeliveryPlane.LoRa.code, rig.receiptMap.getValue(toAlice to alice.nodeId).via)

            val reaction = FrameId.new()
            rig.pipeline.deliverLoraDirect(
                openedFrom(
                    alice,
                    reaction,
                    MessageContent(body = "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload(toAlice, "👍")),
                    sentAt = 9L,
                ),
            )
            coVerify { rig.reactions.apply(ReactionEntity(toAlice, alice.nodeId, "👍", 9L)) }
            assertNull("receipts and reactions keep no mark", rig.seen(reaction))
            assertEquals(0L, rig.drops(DropReason.LORA_DIRECT_REFUSED))
        }

    /** Crypto 3: the compact door takes a message, a receipt or a reaction, and nothing else; a blocked sender, nothing. */
    @Test
    fun everyOtherShapeIsRefusedAtTheCompactDoorAndABlockedSenderGetsNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val refused =
                listOf(
                    MessageContent(body = "", ctl = MessageContent.CTL_SESSION_RESET),
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr = ProfilePayload(name = "Mallory", status = "", version = 9L),
                    ),
                    MessageContent(body = "", ctl = 99),
                )
            refused.forEach { rig.pipeline.deliverLoraDirect(openedFrom(alice, FrameId.new(), it)) }
            rig.pipeline.deliverLoraDirect(OpenedDirect(alice.nodeId, FrameId.new(), 5L, byteArrayOf(0x7F, 0x01)))
            assertEquals(4L, rig.drops(DropReason.LORA_DIRECT_REFUSED))
            assertTrue(rig.msgMap.isEmpty())

            rig.settings.blocked.value = setOf(alice.nodeId)
            val id = FrameId.new()
            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "from a blocked contact")))
            assertNull(rig.msgMap[id])
            assertNull(rig.seen(id))
            assertTrue("no ✓✓ to a blocked sender", rig.dmAcks.pending(alice.nodeId).isEmpty())
        }

    /**
     * Crypto 3, the payload half: the compact layout can carry a profile (`pr`), so a message, a receipt or a reaction
     * that brings one along is refused whole at the compact door, profile and all, as a profile ctl is. A sealed profile
     * reaching us off the board would be a rename nobody's radio link vouched for. The same message without the profile
     * is the control: it lands.
     */
    @Test
    fun aProfileRidingAMessageReceiptOrReactionIsRefusedAtTheCompactDoor() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val nameBefore = rig.peerMap.getValue(alice.nodeId).name
            val forged = ProfilePayload(name = "Mallory", status = "", version = 9L)
            val mine = FrameId.new()
            rig.msgMap[mine] =
                MessageEntity(
                    id = mine,
                    senderId = rig.self.nodeId,
                    recipientId = alice.nodeId,
                    conversationId = alice.nodeId,
                    body = "x",
                    sentAt = 1L,
                    received = false,
                )
            val smuggled =
                listOf(
                    MessageContent(body = "hello", pr = forged),
                    MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = listOf(mine), pr = forged),
                    MessageContent(body = "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload(mine, "👍"), pr = forged),
                )
            val ids = smuggled.map { content -> FrameId.new().also { rig.pipeline.deliverLoraDirect(openedFrom(alice, it, content)) } }

            assertEquals(3L, rig.drops(DropReason.LORA_DIRECT_REFUSED))
            ids.forEach { assertNull("nothing a smuggling frame carried is saved", rig.msgMap[it]) }
            assertTrue("the receipt ticked nothing", rig.receiptMap.isEmpty())
            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            assertEquals("the profile was not applied", nameBefore, rig.peerMap.getValue(alice.nodeId).name)

            val plain = FrameId.new()
            rig.pipeline.deliverLoraDirect(openedFrom(alice, plain, MessageContent(body = "hello")))
            assertEquals("hello", rig.msgMap[plain]?.body)
            assertEquals(3L, rig.drops(DropReason.LORA_DIRECT_REFUSED))
        }

    // --- a frame id another sender holds (the receive gates ask which sender holds the id) ---

    // --- A picture's ThumbHash (ADR 2026-11.sv25): kept after the commit, by sender and id, from the plaintext alone ---

    private val pictureHash = "ab".repeat(32)
    private val pictureKey = b64(ByteArray(32) { it.toByte() })

    /** A room post naming [mime] under [id], carrying [thumb] (cleartext and signed, as a room post's is). */
    private fun roomPicture(
        author: Party,
        id: String,
        thumb: Thumb?,
        mime: String = "image/jpeg",
        body: String = "",
    ): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.CHAT,
            id = id,
            senderId = author.nodeId,
            sentAt = 5L,
            payload = WireCodec.encodePayload(ChatContent(body = body, attachmentHash = pictureHash, attachmentMime = mime, thumb = thumb)),
        )

    /** A sealed photo DM's thumb is kept under its sender and id, in both layouts, and only once its row is committed. */
    @Test
    fun aSealedPicturesThumbIsKeptAfterItsRowCommits() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.settings.accepted.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)
            coEvery { rig.messages.save(any()) } answers {
                assertNull("nothing kept ahead of the commit", rig.previewThumbs.get(alice.nodeId, firstArg<MessageEntity>().id))
                rig.msgMap[firstArg<MessageEntity>().id] = firstArg()
            }
            for (v3 in listOf(false, true)) {
                val id = FrameId.new()
                rig.deliver(
                    alice,
                    author.dm(
                        id,
                        "",
                        attachmentHash = pictureHash,
                        attachmentMime = "image/jpeg",
                        attachmentKey = pictureKey,
                        thumb = TestThumbs.LARGEST,
                        v3 = v3,
                    ),
                )
                assertEquals("v3=$v3", alice.nodeId, rig.msgMap[id]?.senderId)
                assertEquals("v3=$v3", TestThumbs.LARGEST, rig.previewThumbs.get(alice.nodeId, id))
            }
        }

    /** A sealed frame's shell is a carrier's to write: a thumb on it never reaches the store, nor does a malformed one. */
    @Test
    fun aSealedFramesShellThumbAndAMalformedThumbAreNeverKept() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.settings.accepted.value = setOf(alice.nodeId)
            val author = V2Author(alice, rig)
            val (shell, malformed) = FrameId.new() to FrameId.new()
            rig.deliver(
                alice,
                author.dm(
                    shell,
                    "",
                    attachmentHash = pictureHash,
                    attachmentMime = "image/jpeg",
                    attachmentKey = pictureKey,
                    shellThumb = TestThumbs.LARGEST,
                ),
            )
            rig.deliver(
                alice,
                author.dm(
                    malformed,
                    "",
                    attachmentHash = pictureHash,
                    attachmentMime = "image/jpeg",
                    attachmentKey = pictureKey,
                    thumb = Thumb(ByteArray(1024)),
                ),
            )
            assertNotNull("the message landed", rig.msgMap[shell])
            assertNotNull("the message around a bad thumb landed", rig.msgMap[malformed])
            assertTrue(
                rig.previewThumbs.thumbs.value
                    .isEmpty(),
            )
        }

    /** A stranger's request thread draws no thumb (the plan's hidden surfaces): the row lands, the store stays empty. */
    @Test
    fun aStrangersPhotoDmIntoAnUnacceptedThreadKeepsNoThumb() =
        runTest {
            val rig = Rig(backgroundScope)
            val stranger = party()
            rig.pinRatchetCapable(stranger, RatchetCrypto.generateKeyPair().pub)
            val id = FrameId.new()
            rig.deliver(
                stranger,
                V2Author(stranger, rig).dm(
                    id,
                    "",
                    attachmentHash = pictureHash,
                    attachmentMime = "image/jpeg",
                    attachmentKey = pictureKey,
                    thumb = TestThumbs.LARGEST,
                    v3 = true,
                ),
            )
            assertEquals(stranger.nodeId, rig.msgMap[id]?.senderId)
            assertNull(rig.previewThumbs.get(stranger.nodeId, id))
        }

    /**
     * A room post keeps a well-formed picture thumb (no acceptance gate: the room's own filter is the UI's), and drops
     * one beside an attachment the room refuses, a video, or bytes no encoder writes; the post itself lands every time.
     */
    @Test
    fun aRoomPostKeepsAPicturesThumbAndDropsEveryOther() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val picture = FrameId.new()
            rig.deliver(alice, roomPicture(alice, picture, TestThumbs.LANDSCAPE))
            assertEquals(TestThumbs.LANDSCAPE, rig.previewThumbs.get(alice.nodeId, picture))
            val refused = FrameId.new()
            rig.deliver(alice, roomPicture(alice, refused, TestThumbs.LANDSCAPE, mime = "audio/ogg", body = "listen"))
            assertNull("the room refused the attachment, and its thumb with it", rig.msgMap[refused]?.attachmentHash)
            val video = FrameId.new()
            rig.deliver(alice, roomPicture(alice, video, TestThumbs.LANDSCAPE, mime = "video/mp4"))
            val malformed = FrameId.new()
            rig.deliver(alice, roomPicture(alice, malformed, Thumb(ByteArray(0))))
            for (id in listOf(refused, video, malformed)) {
                assertNotNull("the post landed", rig.msgMap[id])
                assertNull(rig.previewThumbs.get(alice.nodeId, id))
            }
        }

    /** A compact copy that shed its thumb to fit one packet: the signed copy's ratchet-only open back-fills it. */
    @Test
    fun theSignedCopyBackFillsAThumbItsCompactCopyShed() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val id = FrameId.new()
            val bare = MessageContent(body = "", attachmentHash = pictureHash, attachmentMime = "image/jpeg", attachmentKey = pictureKey)
            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, bare))
            assertEquals(alice.nodeId, rig.msgMap[id]?.senderId)
            assertNull("the compact copy carried none", rig.previewThumbs.get(alice.nodeId, id))

            rig.deliver(
                alice,
                V2Author(alice, rig).dm(
                    id,
                    "",
                    attachmentHash = pictureHash,
                    attachmentMime = "image/jpeg",
                    attachmentKey = pictureKey,
                    thumb = TestThumbs.LARGEST,
                    v3 = true,
                ),
            )
            assertTrue("the ratchet-only open ran", checkNotNull(rig.seen(id)).ratchetDone)
            assertEquals(TestThumbs.LARGEST, rig.previewThumbs.get(alice.nodeId, id))
        }

    /** The compact copy's commit landing inside the signed copy's (persistWithInlineAcks' marked branch) back-fills too. */
    @Test
    fun aSignedCopyLosingTheRaceToItsCompactCopyBackFillsTheThumb() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val id = FrameId.new()
            // The gate's read sees nothing; the compact copy's row and mark land just after deliverChat's read.
            var reads = 0
            coEvery { rig.messages.senderOf(id) } coAnswers {
                reads++
                if (reads == 2) {
                    rig.rowFrom(alice, id)
                    rig.db.loraDirectSeenDao().insertIfAbsent(LoraDirectSeenEntity(id, alice.nodeId, 1L, ratchetDone = false))
                    null
                } else {
                    rig.msgMap[id]?.senderId
                }
            }
            rig.deliver(
                alice,
                V2Author(alice, rig).dm(
                    id,
                    "",
                    attachmentHash = pictureHash,
                    attachmentMime = "image/jpeg",
                    attachmentKey = pictureKey,
                    thumb = TestThumbs.LARGEST,
                    v3 = true,
                ),
            )
            assertEquals("the compact copy's row stands", "held", rig.msgMap.getValue(id).body)
            assertTrue(checkNotNull(rig.seen(id)).ratchetDone)
            assertEquals(TestThumbs.LARGEST, rig.previewThumbs.get(alice.nodeId, id))
        }

    /**
     * A second sender under alice's id, on every door a frame takes past alice's row: the default persist (a room post),
     * the DM commit that decides (her row landing inside it), the held-id ratchet step, and the compact door. Alice's
     * entry stays as it was, and nothing is kept under the second sender for her row to read.
     */
    @Test
    fun aSecondSenderUnderAlicesIdNeverTouchesHerThumb() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.pinLoraPeer(carol)
            rig.settings.accepted.value = setOf(alice.nodeId, carol.nodeId)
            val sybil = V2Author(carol, rig)

            fun sealed(id: String) =
                sybil.dm(
                    id,
                    "",
                    attachmentHash = pictureHash,
                    attachmentMime = "image/jpeg",
                    attachmentKey = pictureKey,
                    thumb = TestThumbs.LARGEST,
                    v3 = true,
                )

            // The default persist: a room post under alice's room post's id.
            val room = FrameId.new()
            rig.rowFrom(alice, room, conversationId = Conversations.NEARBY, recipientId = null)
            rig.previewThumbs.putIfAbsent(alice.nodeId, room, TestThumbs.LANDSCAPE, PreviewThumbs.Partition.PUBLIC)
            rig.deliver(carol, roomPicture(carol, room, TestThumbs.LARGEST))

            // The deciding DM commit: alice's row lands between deliverChat's read and the commit.
            val raced = FrameId.new()
            rig.landRowAfterRead(raced, nth = 2, sender = alice)
            rig.deliver(carol, sealed(raced))

            // The held-id step: alice's row and her thumb are there first.
            val held = FrameId.new()
            rig.rowFrom(alice, held)
            rig.previewThumbs.putIfAbsent(alice.nodeId, held, TestThumbs.LANDSCAPE, PreviewThumbs.Partition.PRIVATE)
            rig.deliver(carol, sealed(held))

            // The compact door under the same held id.
            val compact =
                MessageContent(
                    body = "",
                    attachmentHash = pictureHash,
                    attachmentMime = "image/jpeg",
                    attachmentKey = pictureKey,
                    thumb = TestThumbs.LARGEST,
                )
            rig.pipeline.deliverLoraDirect(openedFrom(carol, held, compact))

            for (id in listOf(room, raced, held)) {
                assertEquals("alice's row", alice.nodeId, rig.msgMap.getValue(id).senderId)
                assertNull("nothing under carol", rig.previewThumbs.get(carol.nodeId, id))
            }
            assertEquals(TestThumbs.LANDSCAPE, rig.previewThumbs.get(alice.nodeId, room))
            assertEquals(TestThumbs.LANDSCAPE, rig.previewThumbs.get(alice.nodeId, held))
            assertNull("alice never sent one under the raced id", rig.previewThumbs.get(alice.nodeId, raced))
            assertEquals(2, rig.previewThumbs.thumbs.value.size)
        }

    /** A message row [sender] holds under [id], addressed to us, as its own delivery would have written it. */
    private fun Rig.rowFrom(
        sender: Party,
        id: String,
        body: String = "held",
        conversationId: String = sender.nodeId,
        recipientId: String? = self.nodeId,
    ) {
        msgMap[id] =
            MessageEntity(
                id = id,
                senderId = sender.nodeId,
                recipientId = recipientId,
                conversationId = conversationId,
                body = body,
                sentAt = 1L,
                received = false,
            )
    }

    /** Answers the [nth] (1-based) read of [id]'s sender as "none held", landing [sender]'s row just after it. */
    private fun Rig.landRowAfterRead(
        id: String,
        nth: Int,
        sender: Party,
        conversationId: String = sender.nodeId,
    ) {
        var reads = 0
        coEvery { messages.senderOf(id) } answers {
            reads++
            if (reads == nth) {
                rowFrom(sender, id, conversationId = conversationId)
                null
            } else {
                msgMap[id]?.senderId
            }
        }
    }

    /** No ✓✓ of any form toward [author]: no receipt frame, no sealed receipt DM, no held, coalesced or ledgered one. */
    private fun Rig.assertNoAckTo(
        author: Party,
        id: String,
    ) {
        assertTrue("no cleartext receipt", originated.none { it.type == FrameType.RECEIPT })
        assertTrue("no sealed receipt", originated.none { it.type == FrameType.CHAT && it.recipientId == author.nodeId })
        assertTrue("nothing held for a later seal", heldTicks.isEmpty())
        assertTrue("nothing waiting for the board's tick", dmAcks.pending(author.nodeId).isEmpty())
        assertTrue("no compact ✓✓", loraReceipts.isEmpty())
        assertNull("nothing in the re-ack ledger", dmReAcks.entry(author.nodeId, id))
    }

    @Test
    fun aSignedDmUnderAnIdAnotherSenderHoldsKeepsThatRowAndStillOpensItsSession() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.pin(carol)
            val id = FrameId.new()
            rig.rowFrom(carol, id, body = "carol's")
            val author = V2Author(alice, rig)
            val first = author.dm(id, "hello", v3 = true)

            rig.deliver(alice, first)

            assertEquals("the row stays carol's", "carol's", rig.msgMap.getValue(id).body)
            assertEquals(carol.nodeId, rig.msgMap.getValue(id).senderId)
            rig.assertNoAckTo(alice, id)
            assertNull("no mark", rig.seen(id))
            assertEquals(1L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
            // The ratchet step still ran: alice's init was processed and the key consumed, and nothing was reset evidence.
            val session = checkNotNull(rig.ratchetStore.session(alice.nodeId)) { "the init was never processed" }
            assertTrue(session.confirmed && !session.weAreInitiator)
            assertEquals(0L, rig.drops(DropReason.LORA_DIRECT_RATCHET_MISSED))
            assertEquals(
                0L,
                rig.drops(DropReason.RATCHET_NO_SESSION) + rig.drops(DropReason.RATCHET_EPOCH_GONE) +
                    rig.drops(DropReason.RATCHET_AEAD_FAIL) + rig.drops(DropReason.RATCHET_DUPLICATE),
            )

            // A re-serve of the same copy: refused again and never reset evidence, and the session goes on.
            rig.deliver(alice, first)
            val next = FrameId.new()
            rig.deliver(alice, author.dm(next, "next", v3 = true))
            assertEquals("carol's", rig.msgMap.getValue(id).body)
            assertEquals("next", rig.msgMap[next]?.body)
            assertNull(rig.dmReAcks.entry(alice.nodeId, id))
            assertEquals("counted on each arrival", 2L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
            assertEquals(
                "the re-serve's spent key is this gate's count, not a compact copy's",
                0L,
                rig.drops(DropReason.LORA_DIRECT_RATCHET_MISSED),
            )
            assertEquals(
                0L,
                rig.drops(DropReason.RATCHET_NO_SESSION) + rig.drops(DropReason.RATCHET_EPOCH_GONE) +
                    rig.drops(DropReason.RATCHET_AEAD_FAIL) + rig.drops(DropReason.RATCHET_DUPLICATE),
            )
        }

    /** A control frame writes no row, so a row another sender holds under its id does not decide it: a seed is adopted. */
    @Test
    fun aSeedUnderAnIdAnotherSenderHoldsIsStillAdopted() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.pin(carol)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val id = FrameId.new()
            rig.rowFrom(carol, id, body = "carol's")

            val seed = GroupKeyPayload(group.id, keys = listOf(author.seed()))
            rig.deliver(alice, V2Author(alice, rig).dm(id, "", ctl = MessageContent.CTL_GROUP_KEY, gk = seed))

            assertEquals("the seed was adopted", 1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            assertEquals("carol's", rig.msgMap.getValue(id).body)
            assertEquals(0L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
            val next = FrameId.new()
            rig.deliver(alice, author.groupFrame(group, next, "after the seed"))
            assertEquals("after the seed", rig.msgMap[next]?.body)
        }

    /**
     * Another sender's row with this sender's own mark beside it (a phone upgrading from a build that let the pair form):
     * the row decides, so neither the compact re-air nor the signed copy is acknowledged, and the mark is left alone.
     */
    @Test
    fun anotherSendersRowDecidesOverThisSendersMarkOnBothDoors() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinLoraPeer(alice)
            rig.pin(carol)
            val id = FrameId.new()
            rig.rowFrom(carol, id, body = "carol's")
            rig.db.loraDirectSeenDao().insertIfAbsent(LoraDirectSeenEntity(id, alice.nodeId, 1L, ratchetDone = false))
            val signed = V2Author(alice, rig).dm(id, "hello", v3 = true)

            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "hello")))
            rig.assertNoAckTo(alice, id)
            assertEquals(0L, rig.metrics.lora().loraTickDeferred)

            rig.deliver(alice, signed)
            rig.assertNoAckTo(alice, id)
            assertEquals("carol's", rig.msgMap.getValue(id).body)
            assertFalse("the mark is not this copy's to touch", checkNotNull(rig.seen(id)).ratchetDone)
            assertTrue("the step still ran", checkNotNull(rig.ratchetStore.session(alice.nodeId)).confirmed)
            assertEquals(2L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
        }

    /** The compact door answers only for this sender's row, or with no row this sender's mark; its inline acks still apply. */
    @Test
    fun aCompactDmUnderAnotherSendersRowOrMarkDrawsNoAck() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinLoraPeer(alice)
            rig.pin(carol)
            val mine = FrameId.new()
            rig.msgMap[mine] =
                MessageEntity(
                    id = mine,
                    senderId = rig.self.nodeId,
                    recipientId = alice.nodeId,
                    conversationId = alice.nodeId,
                    body = "q",
                    sentAt = 1L,
                )
            val held = FrameId.new()
            rig.rowFrom(carol, held, body = "carol's")
            val marked = FrameId.new()
            rig.db.loraDirectSeenDao().insertIfAbsent(LoraDirectSeenEntity(marked, carol.nodeId, 1L, ratchetDone = true))

            rig.pipeline.deliverLoraDirect(openedFrom(alice, held, MessageContent(body = "hello", acks = listOf(mine))))
            rig.pipeline.deliverLoraDirect(openedFrom(alice, marked, MessageContent(body = "hello")))

            rig.assertNoAckTo(alice, held)
            assertNull(rig.dmReAcks.entry(alice.nodeId, marked))
            assertEquals("carol's", rig.msgMap.getValue(held).body)
            assertNull("no mark beside carol's row", rig.seen(held))
            assertNull("a mark with no row stays a deleted message", rig.msgMap[marked])
            assertEquals(carol.nodeId, checkNotNull(rig.seen(marked)).peerId)
            assertEquals("alice's inline ack still applied", setOf(mine to alice.nodeId), rig.receiptMap.keys)
            assertEquals(2L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
        }

    /** Another sender's row landing between the compact door's gate and its write: no mark, no row, no ✓✓; acks apply. */
    @Test
    fun aCompactWriteFindingAnotherSendersRowWritesNoMarkAndStillAppliesItsAcks() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinLoraPeer(alice)
            rig.pin(carol)
            val mine = FrameId.new()
            rig.msgMap[mine] =
                MessageEntity(
                    id = mine,
                    senderId = rig.self.nodeId,
                    recipientId = alice.nodeId,
                    conversationId = alice.nodeId,
                    body = "q",
                    sentAt = 1L,
                )
            val id = FrameId.new()
            // The gate's read and deliverChat's both see no row; carol's lands before the write.
            rig.landRowAfterRead(id, nth = 2, sender = carol)

            rig.pipeline.deliverLoraDirect(openedFrom(alice, id, MessageContent(body = "hello", acks = listOf(mine))))

            assertEquals(carol.nodeId, rig.msgMap.getValue(id).senderId)
            assertNull("no mark", rig.seen(id))
            assertEquals(setOf(mine to alice.nodeId), rig.receiptMap.keys)
            rig.assertNoAckTo(alice, id)
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertEquals(1L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
        }

    /** Another sender's row landing inside the DM commit: it is not replaced, and the ratchet step still commits. */
    @Test
    fun aDmCommitFindingAnotherSendersRowKeepsItAndCommitsTheStep() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.pin(carol)
            val id = FrameId.new()
            // The gate's read and deliverChat's both see no row; carol's lands before the commit.
            rig.landRowAfterRead(id, nth = 2, sender = carol)

            rig.deliver(alice, V2Author(alice, rig).dm(id, "hello", v3 = true))

            assertEquals("not replaced", carol.nodeId, rig.msgMap.getValue(id).senderId)
            assertEquals("held", rig.msgMap.getValue(id).body)
            assertNull("no mark", rig.seen(id))
            rig.assertNoAckTo(alice, id)
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertTrue("the step committed", checkNotNull(rig.ratchetStore.session(alice.nodeId)).confirmed)
            assertEquals(1L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
        }

    /** The group commit's twin: another sender's row landing inside it is kept, and the chain step still commits. */
    @Test
    fun aGroupCommitFindingAnotherSendersRowKeepsItAndCommitsTheStep() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.pin(carol)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm(FrameId.new(), "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            val escalated = mutableListOf<Pair<String, List<String>>>()
            rig.canSealTick = { true }
            rig.originateTickHook = { authorId, ids ->
                escalated += authorId to ids
                true
            }
            val id = FrameId.new()
            rig.landRowAfterRead(id, nth = 2, sender = carol)

            rig.deliver(alice, author.groupFrame(group, id, "hello group"))
            assertEquals("not replaced", carol.nodeId, rig.msgMap.getValue(id).senderId)
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }

            rig.deliver(alice, author.groupFrame(group, FrameId.new(), "next"))
            assertTrue("index 0 committed, not left skipped", rig.groupRatchetStore.skippedKeys(group.id, alice.nodeId, 1, 0).isEmpty())
            rig.ackNowMs += AckSync.TICK_BATCH_DEBOUNCE_MS + 1
            rig.ackSync.retryPending()
            assertFalse("no tick for the refused id", escalated.any { (_, ids) -> id in ids })
            assertEquals(1L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
        }

    /** A room post under an id another sender holds: no row is written, nothing is pulled, and no tick goes. */
    @Test
    fun aRoomPostUnderAnIdAnotherSenderHoldsIsNotWrittenPulledOrTicked() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pin(alice)
            rig.pinRatchetCapable(carol, RatchetCrypto.generateKeyPair().pub)
            val quoted = FrameId.new()
            rig.rowFrom(alice, quoted, body = "original")
            val id = FrameId.new()
            rig.rowFrom(alice, id, body = "alice's")
            val post =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = id,
                    senderId = carol.nodeId,
                    sentAt = 5L,
                    payload =
                        WireCodec.encodePayload(
                            ChatContent(
                                body = "a post",
                                attachmentHash = "h".repeat(64),
                                attachmentMime = "image/jpeg",
                                replyTo = ReplyRef(messageId = quoted, authorId = alice.nodeId, author = "Alice", snippet = "original"),
                            ),
                        ),
                )

            rig.deliver(carol, post)

            assertEquals("alice's", rig.msgMap.getValue(id).body)
            assertEquals(alice.nodeId, rig.msgMap.getValue(id).senderId)
            assertFalse("no pull", rig.wants("h".repeat(64)))
            coVerify(exactly = 0) { rig.messages.saveIfAbsent(any()) }
            assertEquals(1L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))

            // The commons door is a room door too: no tick, batched or escalated.
            val escalated = mutableListOf<Pair<String, List<String>>>()
            rig.canSealTick = { true }
            rig.originateTickHook = { authorId, ids ->
                escalated += authorId to ids
                true
            }
            rig.pipeline.deliverCommonsPost(commonsEnv(carol, id, "a post"), ChatContent(body = "a post"), room)
            rig.ackNowMs += AckSync.TICK_BATCH_DEBOUNCE_MS + 1
            rig.ackSync.retryPending()
            assertTrue(escalated.isEmpty())
            assertEquals("alice's", rig.msgMap.getValue(id).body)
            assertEquals(2L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))

            // A re-serve of a row its own sender holds is no refusal.
            val fresh = rig.broadcastChat(alice, FrameId.new(), "fresh")
            rig.deliver(alice, fresh)
            rig.deliver(alice, fresh)
            assertEquals(2L, rig.drops(DropReason.ROW_HELD_BY_OTHER_SENDER))
        }

    /** A sealed reaction reaches only the conversation it was sealed in; a target not held yet is still kept. */
    @Test
    fun aSealedReactionAppliesOnlyInsideTheConversationItWasSealedIn() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.pin(carol)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val dm = V2Author(alice, rig)
            rig.deliver(
                alice,
                dm.dm(FrameId.new(), "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            val inCarolsDm = FrameId.new()
            rig.rowFrom(carol, inCarolsDm)
            val inGroup = FrameId.new()
            rig.rowFrom(carol, inGroup, conversationId = group.id, recipientId = null)
            val inAlicesDm = FrameId.new()
            rig.rowFrom(alice, inAlicesDm)
            val notHeld = FrameId.new()

            fun groupReaction(target: String) =
                author.groupFrame(group, FrameId.new(), "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload(target, "👍"))

            fun dmReaction(target: String) = dm.dm(FrameId.new(), "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload(target, "👍"))

            rig.deliver(alice, groupReaction(inCarolsDm))
            rig.deliver(alice, dmReaction(inGroup))
            coVerify(exactly = 0) { rig.reactions.apply(any()) }

            rig.deliver(alice, groupReaction(inGroup))
            rig.deliver(alice, dmReaction(inAlicesDm))
            rig.deliver(alice, dmReaction(notHeld))
            coVerify { rig.reactions.apply(match { it.messageId == inGroup }) }
            coVerify { rig.reactions.apply(match { it.messageId == inAlicesDm }) }
            coVerify { rig.reactions.apply(match { it.messageId == notHeld }) }
            coVerify(exactly = 3) { rig.reactions.apply(any()) }
        }

    // --- a DM sealed inside a confirmed session: its recipient answers it sealed (#301) ---

    /**
     * Our own DM [id] to [to], held as [MessageEntity.sealedConfirmed] says, and its signed copy in our own custody, so a
     * test can see whether a receipt's carrier half ran.
     */
    private suspend fun Rig.ownDm(
        id: String,
        to: Party,
        sealedConfirmed: Boolean,
    ) {
        msgMap[id] =
            MessageEntity(
                id = id,
                senderId = self.nodeId,
                recipientId = to.nodeId,
                conversationId = to.nodeId,
                body = "for you",
                sentAt = 5L,
                sealedConfirmed = sealedConfirmed,
            )
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = self.nodeId,
                sentAt = 5L,
                recipientId = to.nodeId,
                payload =
                    WireCodec.encodePayload(
                        ChatContent(enc = EncEnvelope(v = 2, nonce = ByteArray(0), ct = ByteArray(1), keys = emptyList())),
                    ),
            )
        val wire = self.sign(env)
        forwardStore.store(CarriedFrame(env, wire.sig, wire.signed), ForwardStore.ORIGIN_SELF, nowMs)
        backAuthoredByMessages()
    }

    @Test
    fun aCleartextReceiptForADmSealedInsideAConfirmedSessionDoesNotTickItAndStillRunsTheCarrierHalf() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.ownDm("dm-out", alice, sealedConfirmed = true)
            val receipt = rig.receipt(alice, ackId = "dm-out")
            val bytes = alice.sign(receipt)

            rig.pipeline.onDeliver(bytes, receipt, alice.nodeId)

            coVerify(exactly = 0) { rig.receipts.record(any(), any(), any(), any()) }
            assertEquals(1L, rig.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
            assertFalse("the carrier half ran: our copy is purged", rig.forwardStore.has("dm-out"))

            // The same signed bytes again, once our copy is gone: still no tick, counted again.
            rig.pipeline.onDeliver(bytes, receipt, party().nodeId)
            coVerify(exactly = 0) { rig.receipts.record(any(), any(), any(), any()) }
            assertEquals(2L, rig.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
        }

    @Test
    fun aCleartextReceiptTicksADmSealedOutsideAConfirmedSessionOrToAPeerThatNoLongerSeals() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.pin(bob) // a pin without CAP_RATCHET: an older build, or a peer whose ratchet is switched off
            rig.ownDm("first-contact", alice, sealedConfirmed = false)
            rig.ownDm("to-bob", bob, sealedConfirmed = true)

            rig.deliver(alice, rig.receipt(alice, ackId = "first-contact"))
            rig.deliver(bob, rig.receipt(bob, ackId = "to-bob"))

            coVerify(exactly = 1) { rig.receipts.record("first-contact", alice.nodeId, any(), any()) }
            coVerify(exactly = 1) { rig.receipts.record("to-bob", bob.nodeId, any(), any()) }
            assertEquals(0L, rig.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
        }

    @Test
    fun aSealedReceiptTicksADmSealedInsideAConfirmedSession() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.ownDm("dm-out", alice, sealedConfirmed = true)

            rig.deliver(alice, V2Author(alice, rig).dm(FrameId.new(), "", ctl = MessageContent.CTL_RECEIPT, ack = "dm-out"))

            coVerify(exactly = 1) { rig.receipts.record("dm-out", alice.nodeId, any(), any()) }
            assertEquals(0L, rig.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
        }

    @Test
    fun aCleartextReactionFromTheRecipientOfADmSealedInsideAConfirmedSessionIsNotAppliedNorNotified() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.ownDm("dm-out", alice, sealedConfirmed = true)
            coEvery { rig.reactions.apply(any()) } returns true

            rig.deliver(alice, rig.reaction(alice, messageId = "dm-out", emoji = "👍"))

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertEquals(1L, rig.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
            assertEquals("the recipient is in the thread", 0L, rig.drops(DropReason.REACTION_OUTSIDE_THREAD))

            // Its sealed form is that peer's answer, and lands.
            rig.deliver(
                alice,
                V2Author(alice, rig).dm(FrameId.new(), "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("dm-out", "👍")),
            )
            coVerify(exactly = 1) { rig.reactions.apply(match { it.messageId == "dm-out" && it.reactorNodeId == alice.nodeId }) }
        }

    @Test
    fun aCleartextReactionFromOutsideTheThreadIsNotApplied() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pin(alice)
            rig.pin(carol)
            rig.ownDm("dm-out", alice, sealedConfirmed = false)
            val group = rig.seedRatchetGroup(alice)
            rig.ownMessage("gmine", conversationId = group.id)

            rig.deliver(carol, rig.reaction(carol, messageId = "dm-out", emoji = "👍"))
            rig.deliver(carol, rig.reaction(carol, messageId = "gmine", emoji = "👍"))

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertEquals("no answer of the recipient's to refuse", 0L, rig.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
            assertEquals(2L, rig.drops(DropReason.REACTION_OUTSIDE_THREAD))
            // A reaction to a message this phone does not hold is kept, and not counted.
            rig.deliver(carol, rig.reaction(carol, messageId = "not-held", emoji = "👍"))
            coVerify(exactly = 1) { rig.reactions.apply(match { it.messageId == "not-held" && it.reactorNodeId == carol.nodeId }) }
            assertEquals(2L, rig.drops(DropReason.REACTION_OUTSIDE_THREAD))
        }

    @Test
    fun aRoomReactionAndAGroupMembersReactionStillApply() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pin(alice)
            rig.pin(carol)
            rig.ownMessage("room-post", conversationId = Conversations.NEARBY)
            val group = rig.seedRatchetGroup(alice)
            rig.ownMessage("gmine", conversationId = group.id)

            rig.deliver(carol, rig.reaction(carol, messageId = "room-post", emoji = "👍"))
            rig.deliver(alice, rig.reaction(alice, messageId = "gmine", emoji = "🔥"))

            coVerify(exactly = 1) { rig.reactions.apply(match { it.messageId == "room-post" && it.reactorNodeId == carol.nodeId }) }
            coVerify(exactly = 1) { rig.reactions.apply(match { it.messageId == "gmine" && it.reactorNodeId == alice.nodeId }) }
            assertEquals(0L, rig.drops(DropReason.REACTION_OUTSIDE_THREAD))
        }

    /**
     * The answer seal's declined arm never falls back to the cleartext receipt: a DM to us off the board from an author we
     * hold no session with draws a held ✓✓, and no frame of either form.
     */
    @Test
    fun aDeclinedAnswerHoldsTheTickAndSendsNoCleartextReceipt() =
        runTest {
            // No coalescer, so the board's ✓✓ is answered at once rather than held for a batch.
            val rig = Rig(backgroundScope, withDmAcks = false)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "v1-off-board", body = "from the hills"), kind = TransportKind.LoRa)

            assertEquals("from the hills", rig.msgMap["v1-off-board"]?.body)
            assertTrue("no cleartext receipt", rig.originated.none { it.type == FrameType.RECEIPT })
            assertTrue("no sealed receipt", rig.originated.none { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertEquals(listOf(alice.nodeId to "v1-off-board"), rig.heldTicks)
        }

    @Test
    fun aV2EnvelopeWithoutItsHeaderIsBadHeaderNotACrash() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.dmWithEnvVersion(alice, rig.self, id = "v2-bad", v = EncEnvelope.VERSION_RATCHET)

            rig.deliver(alice, env)

            assertEquals(1L, rig.drops(DropReason.RATCHET_BAD_HEADER))
            assertFalse(rig.msgMap.containsKey("v2-bad"))
        }

    @Test
    fun aV2FrameWithoutInitToAFreshDeviceIsNoSession() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)
            // Strip the init and claim an established epoch — what a peer with stale session state sends.
            val orphan =
                author.dm("v2-orphan", "lost") { h ->
                    RatchetHeader(se = h.se, ek = h.ek, pe = 1, n = h.n, init = null, flags = h.flags)
                }

            rig.deliver(alice, orphan)

            assertEquals(1L, rig.drops(DropReason.RATCHET_NO_SESSION))
            assertFalse(rig.msgMap.containsKey("v2-orphan"))
        }

    @Test
    fun aSplitBrainRootRequestsAResetInsteadOfDeadlockingForever() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            val author = V2Author(alice, rig)

            // Key material resolves (the init establishes the session) but the AEAD refuses, because the
            // header claims a chain index the sender never sealed at. That is the shape of a divergent root
            // era: both sides hold a session, neither can read the other. Three DISTINCT frames, since one
            // stuck frame re-served from custody must never trigger anything.
            listOf("sb1", "sb2", "sb3").forEach { id ->
                rig.deliver(
                    alice,
                    author.dm(
                        id,
                        "unreadable",
                    ) { h -> RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n + 5, init = h.init, flags = h.flags) },
                )
            }

            assertEquals(3L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals("a split brain must not be filed under the generic v1 failure", 0L, rig.drops(DropReason.DECRYPT_FAILED))
            // Exactly one reset for the burst — the per-peer floor holds, so a peer re-serving custody at us
            // cannot turn every undecryptable frame into a fresh X3DH init.
            val resets =
                rig.originated.filter {
                    WireCodec
                        .decodePayload<ChatContent>(it.payload)
                        ?.enc
                        ?.r
                        ?.init != null
                }
            assertEquals(1, resets.size)
            assertEquals(alice.nodeId, resets.single().recipientId)
        }

    @Test
    fun sealingAResetDropsOurOwnRecvStateSoThePeersFreshEpochsAreNotJudgedStale() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            val author = V2Author(alice, rig)

            // A good frame first, so we actually hold a recv epoch for alice to go stale.
            val good = author.dm("ok-1", "hello")
            rig.deliver(alice, good)
            val se = checkNotNull(WireCodec.decodePayload<ChatContent>(good.payload)?.enc?.r).se
            assertTrue("precondition: a recv epoch exists", rig.ratchetStore.recvEpochs(alice.nodeId, se).isNotEmpty())

            // Now drive the reset heuristic, which seals a reset and abandons that root era.
            listOf("sb1", "sb2", "sb3").forEach { id ->
                rig.deliver(
                    alice,
                    author.dm(
                        id,
                        "unreadable",
                    ) { h -> RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n + 5, init = h.init, flags = h.flags) },
                )
            }
            assertTrue(
                "precondition: a reset was actually sent",
                rig.originated.any {
                    WireCodec
                        .decodePayload<ChatContent>(it.payload)
                        ?.enc
                        ?.r
                        ?.init !=
                        null
                },
            )

            // The dead era's recv rows must be gone. Left behind, they judge alice's post-replacement
            // epochs — whose numbers may reuse these — against a stale chain index, dropping fresh frames
            // as DUPLICATE. That is terminal: a duplicate is benign, so it triggers no further recovery.
            assertTrue(rig.ratchetStore.recvEpochs(alice.nodeId, se).isEmpty())
        }

    @Test
    fun distinctFramesLandingOnConsumedChainIndicesNeverRequestAReset() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            val author = V2Author(alice, rig)
            // Consume a few indices normally, so replays of them land as DUPLICATE.
            val consumed = listOf("d1", "d2", "d3").map { author.dm(it, "body-$it") }
            consumed.forEach { rig.deliver(alice, it) }

            // Three DISTINCT frames each claiming an already-consumed index. This is what a re-served
            // BACKLOG looks like — many ids, every one of them ciphertext we already read — and the
            // distinct-id rule cannot tell it from a sender that restarted its chain. Since a consumed
            // index is proof the frame decrypted once, the benign reading is the only sound one, and
            // acting on it re-roots a healthy session and strands a whole TTL of custody (ADR 024).
            val consumedIndices = consumed.map { checkNotNull(WireCodec.decodePayload<ChatContent>(it.payload)?.enc?.r).n }
            consumedIndices.forEachIndexed { i, n ->
                // Keep the live header — only the chain index goes backwards onto an index we already used.
                rig.deliver(
                    alice,
                    author.dm(
                        "replayer-$i",
                        "x",
                    ) { h -> RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = n, init = h.init, flags = h.flags) },
                )
            }
            assertEquals(3L, rig.drops(DropReason.RATCHET_DUPLICATE))
            assertEquals(
                "a duplicate is our own delivered history coming back, never evidence of divergence",
                0,
                rig.originated.count {
                    WireCodec
                        .decodePayload<ChatContent>(it.payload)
                        ?.enc
                        ?.r
                        ?.init != null
                },
            )
        }

    @Test
    fun framesSealedBeforeTheCurrentEraAreNotEvidenceThatItIsBroken() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)

            // Establish an era at t=1000. `establishedAt` is the init's `at`, which both peers converge on.
            val live = V2Author(alice, rig, at = 1_000L)
            rig.deliver(alice, live.dm("era-1", "hello", sentAt = 1_000L))
            assertEquals(1_000L, rig.ratchetStore.session(alice.nodeId)?.establishedAt)

            // Three DISTINCT undecryptable frames authored BEFORE that era — the tail every reset leaves
            // in custody, re-served for a full TTL. Past the distinct-frame rule (three ids, not one
            // repeated) and past the 6 h floor, so the era stamp is the only thing standing between us and
            // re-rooting a session that is working.
            listOf("old1", "old2", "old3").forEach { id ->
                rig.deliver(
                    alice,
                    live.dm(
                        id,
                        "unreadable",
                        sentAt = 900L,
                    ) { h -> RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n + 5, init = h.init, flags = h.flags) },
                )
            }

            assertEquals(3L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals(
                "ciphertext from an era we already left is unreadable by construction",
                0,
                rig.originated.count {
                    WireCodec
                        .decodePayload<ChatContent>(it.payload)
                        ?.enc
                        ?.r
                        ?.init != null
                },
            )

            // Same failure, authored inside the live era: still a reset, so the gate narrows the
            // population rather than disarming the heuristic.
            listOf("new1", "new2", "new3").forEach { id ->
                rig.deliver(
                    alice,
                    live.dm(
                        id,
                        "unreadable",
                        sentAt = 1_000L,
                    ) { h -> RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n + 9, init = h.init, flags = h.flags) },
                )
            }
            assertEquals(
                1,
                rig.originated.count {
                    WireCodec
                        .decodePayload<ChatContent>(it.payload)
                        ?.enc
                        ?.r
                        ?.init != null
                },
            )
        }

    // --- #251: a peer's reset our replacement floor refuses is held and re-opened (ADR 2026-11.sfms) ---

    /** The header of a peer's reset as `sealResetDm` writes it: the init it carries, flagged. */
    private fun flagged(h: RatchetHeader): RatchetHeader =
        RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n, init = h.init, flags = RatchetHeader.FLAG_RESET)

    /**
     * Alice and we share a session (her first contact), then she resets and we adopt it, which starts our one-minute
     * floor. Returns her second reset's author, re-initiated at [secondAt] on her clock: its frames carry its init.
     */
    private suspend fun Rig.adoptedOneResetFrom(
        alice: Party,
        secondAt: Long = 2_000L,
    ): V2Author {
        pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
        deliver(alice, V2Author(alice, this).dm("first-contact", "hello"))
        val first = V2Author(alice, this, at = 1_000L)
        deliver(alice, first.dm("reset-1", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 1_000L, mutateHeader = ::flagged))
        assertEquals("the first reset is adopted", 1_000L, ratchetStore.session(alice.nodeId)?.establishedAt)
        return V2Author(alice, this, at = secondAt)
    }

    /** Ends our reset floor for [peer] at once (the rig's [Rig.floorMs] to 0); true when the facade then reads it open. */
    private fun Rig.endFloor(peer: Party): Boolean {
        floorMs = 0L
        return ratchet.resetFloorOpen(peer.nodeId, System.currentTimeMillis())
    }

    /**
     * #251: Alice resets again a few seconds after we adopted her first. Her numbering restarted, so the second reset's
     * `se = 1 n = 0` meets the row the first left, and inside our floor it used to drop as a duplicate that nothing ever
     * re-ran. It is floored now, counted as such, and held; her follow-ups under it — her own unflagged init on each, which
     * we cannot open until we adopt it — are explained by the hold and never walk our reset heuristic.
     */
    @Test
    fun aResetInsideOurFloorIsHeldNeverADuplicateAndItsFollowUpsAreNoEvidence() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val second = rig.adoptedOneResetFrom(alice)
            val duplicates = rig.drops(DropReason.RATCHET_DUPLICATE)

            rig.deliver(alice, second.dm("reset-2", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 2_000L, mutateHeader = ::flagged))
            assertEquals(1L, rig.drops(DropReason.RATCHET_RESET_FLOORED))
            assertEquals("never a duplicate", duplicates, rig.drops(DropReason.RATCHET_DUPLICATE))
            assertEquals("refused: still on her first reset", 1_000L, rig.ratchetStore.session(alice.nodeId)?.establishedAt)
            assertTrue("held, not due inside the floor", rig.pipeline.dueFlooredResets().isEmpty())

            (1..RatchetSessions.RESET_DISTINCT_FRAMES).forEach {
                rig.deliver(
                    alice,
                    second.dm("after-$it", "after the reset $it", sentAt = 3_000L),
                )
            }
            assertEquals(RatchetSessions.RESET_DISTINCT_FRAMES.toLong(), rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals("her follow-ups ride the reset we hold: no reset of ours", 0, rig.resetsSent())
        }

    /**
     * Once the floor ends the held reset is due, and re-delivered as `MeshManager.reopenFlooredResets` does it — whole,
     * `relay = false` — it is adopted and runs the reset's recovery. Her follow-up then opens on replay.
     */
    @Test
    fun aHeldResetIsDueOnceTheFloorEndsAndIsAdoptedWhenReDelivered() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val second = rig.adoptedOneResetFrom(alice)
            val reset = second.dm("reset-2", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 2_000L, mutateHeader = ::flagged)
            rig.deliver(alice, reset)
            val followUp = second.dm("after", "after the reset", sentAt = 3_000L)
            rig.deliver(alice, followUp)
            assertEquals(1L, rig.drops(DropReason.RATCHET_RESET_FLOORED))
            assertFalse(rig.msgMap.containsKey("after"))
            rig.resealed.clear()

            assertTrue("the floor never ended", rig.endFloor(alice))
            val due = rig.pipeline.dueFlooredResets().single()
            assertEquals("reset-2", due.frame.env.id)
            assertTrue("taken out of the hold", rig.pipeline.dueFlooredResets().isEmpty())

            rig.pipeline.onDeliver(
                WireEnvelope(relay = false, sig = due.frame.wire.sig, signed = due.frame.wire.signed),
                due.frame.env,
                due.frame.fromNodeId,
            )
            val session = checkNotNull(rig.ratchetStore.session(alice.nodeId))
            assertEquals("adopted", 2_000L, session.establishedAt)
            assertArrayEquals(due.initEph, session.peerInitEphPub)
            assertEquals("the reset's recovery ran", listOf(alice.nodeId), rig.resealed)

            rig.pipeline.onDeliver(alice.sign(followUp, relay = false), followUp, alice.nodeId)
            assertEquals("after the reset", rig.msgMap["after"]?.body)
        }

    /** Any root change for the peer drops the hold: our own reset since, here, so the held init may name a root it left. */
    @Test
    fun aHeldResetIsDroppedOnceTheRootMoves() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val second = rig.adoptedOneResetFrom(alice)
            rig.deliver(alice, second.dm("reset-2", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 2_000L, mutateHeader = ::flagged))
            assertEquals(1L, rig.drops(DropReason.RATCHET_RESET_FLOORED))

            assertNull("our own reset went out", rig.pipeline.sendSessionReset(alice.nodeId, rig.self.nodeId, System.currentTimeMillis()))
            assertTrue("the floor never ended", rig.endFloor(alice))
            assertTrue("dropped, never re-opened", rig.pipeline.dueFlooredResets().isEmpty())
        }

    /** The flag rides outside a v2 frame's AEAD: a frame no signature vouches for is counted and holds nothing. */
    @Test
    fun anUnsignedFlooredResetHoldsNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val second = rig.adoptedOneResetFrom(alice)
            val env =
                second.dm(
                    "reset-2",
                    "",
                    ctl = MessageContent.CTL_RECEIPT,
                    ack = FrameId.new(),
                    sentAt = 2_000L,
                    v3 = true,
                    mutateHeader = ::flagged,
                )
            rig.pipeline.onDeliver(unsigned(env), env, alice.nodeId)
            assertEquals(1L, rig.drops(DropReason.RATCHET_RESET_FLOORED))

            assertTrue("the floor never ended", rig.endFloor(alice))
            assertTrue("nothing was held", rig.pipeline.dueFlooredResets().isEmpty())
        }

    // --- mayOpenLater: the failed opens later state may cure, which the spool keeps re-pullable across a restart ---

    /**
     * A group frame ahead of its seed may open later, and says so whichever hop handed it in: a radio copy that failed
     * answers for the spool's copy the router then dedups. Once a later delivery opens it, it no longer does.
     */
    @Test
    fun aGroupFrameAheadOfItsSeedMayOpenLaterUntilItOpens() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val early = author.groupFrame(group, id = "gm-early", body = "too soon")

            rig.deliver(alice, early, from = "radio-hop")
            assertEquals(1L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
            assertTrue(rig.pipeline.mayOpenLater("gm-early"))
            assertTrue("reading it changes nothing", rig.pipeline.mayOpenLater("gm-early"))

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-late", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            assertFalse("a seed that opened was never curable", rig.pipeline.mayOpenLater("seed-late"))
            // What MeshManager's custody replay does with our own copy.
            rig.pipeline.onDeliver(alice.sign(early, relay = false), early, alice.nodeId)
            assertEquals("too soon", rig.msgMap["gm-early"]?.body)
            assertFalse(rig.pipeline.mayOpenLater("gm-early"))
        }

    /** A seed parked for a group we do not hold yet may open later, until the roster lands and its replay adopts it. */
    @Test
    fun aSeedParkedForAGroupWeDoNotHoldMayOpenLaterUntilItsReplayAdoptsIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.unknownRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-early", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertTrue(rig.pipeline.mayOpenLater("seed-early"))

            rig.deliver(alice, author.groupFrame(group, "g-first", "stock group"))
            assertEquals(1L, rig.metrics.groups().groupSeedsAdopted)
            assertFalse("the replay opened it", rig.pipeline.mayOpenLater("seed-early"))
            assertFalse(rig.pipeline.mayOpenLater("g-first"))
        }

    /**
     * A reset our floor refused may open later, and so may the follow-up it explains (ADR 2026-11.sfms): the re-open
     * replays only custody's copies. Each says false once it opens.
     */
    @Test
    fun aFlooredResetAndTheFollowUpItExplainsMayOpenLaterUntilEachOpens() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val second = rig.adoptedOneResetFrom(alice)
            rig.deliver(alice, second.dm("reset-2", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 2_000L, mutateHeader = ::flagged))
            val followUp = second.dm("after", "after the reset", sentAt = 3_000L)
            rig.deliver(alice, followUp)
            assertEquals(1L, rig.drops(DropReason.RATCHET_RESET_FLOORED))
            assertEquals(1L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertTrue(rig.pipeline.mayOpenLater("reset-2"))
            assertTrue("explained by the held reset", rig.pipeline.mayOpenLater("after"))
            assertFalse("the first reset opened", rig.pipeline.mayOpenLater("reset-1"))

            assertTrue("the floor never ended", rig.endFloor(alice))
            val due = rig.pipeline.dueFlooredResets().single()
            rig.pipeline.onDeliver(
                WireEnvelope(relay = false, sig = due.frame.wire.sig, signed = due.frame.wire.signed),
                due.frame.env,
                due.frame.fromNodeId,
            )
            assertFalse(rig.pipeline.mayOpenLater("reset-2"))
            assertTrue("not opened yet", rig.pipeline.mayOpenLater("after"))

            rig.pipeline.onDeliver(alice.sign(followUp, relay = false), followUp, alice.nodeId)
            assertEquals("after the reset", rig.msgMap["after"]?.body)
            assertFalse(rig.pipeline.mayOpenLater("after"))
        }

    /** The flag rides outside a v2 frame's AEAD: a floored reset no signature vouches for is not one we can re-open. */
    @Test
    fun anUnsignedFlooredResetIsNeverCurable() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val second = rig.adoptedOneResetFrom(alice)
            val env =
                second.dm(
                    "reset-2",
                    "",
                    ctl = MessageContent.CTL_RECEIPT,
                    ack = FrameId.new(),
                    sentAt = 2_000L,
                    v3 = true,
                    mutateHeader = ::flagged,
                )
            rig.pipeline.onDeliver(unsigned(env), env, alice.nodeId)
            assertEquals(1L, rig.drops(DropReason.RATCHET_RESET_FLOORED))
            assertFalse(rig.pipeline.mayOpenLater("reset-2"))
        }

    /**
     * The failures no later state here cures are never recorded (ADR 062's numbers: their retries never land): a consumed
     * index, a malformed header, and a DM sealed under state we do not hold with no floored reset to explain it, whose
     * recovery is the sender's re-seal under a new blob, never this one.
     */
    @Test
    fun failuresNoLaterStateCuresNeverMayOpenLater() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val v2 = V2Author(alice, rig)
            rig.deliver(
                alice,
                v2.dm("seed-ok", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            val receipt = v2.dm("dm-dup", "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new())
            rig.deliver(alice, receipt)
            rig.deliver(alice, receipt)
            assertEquals(1L, rig.drops(DropReason.RATCHET_DUPLICATE))
            val groupCtl =
                author.groupFrame(group, id = "g-dup", body = "", ctl = MessageContent.CTL_SCOPE_CONFIG, sc = scopeConfig(2, "g-other"))
            rig.deliver(alice, groupCtl)
            rig.deliver(alice, groupCtl)
            assertEquals(1L, rig.drops(DropReason.GROUP_RATCHET_DUPLICATE))

            // Malformed by construction: a group-addressed envelope without the group header, a DM one with only it.
            fun malformed(
                id: String,
                grouped: Boolean,
            ) = RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = alice.nodeId,
                sentAt = 5L,
                recipientId = rig.self.nodeId.takeUnless { grouped },
                group = group.takeIf { grouped },
                payload =
                    WireCodec.encodePayload(
                        ChatContent(
                            enc =
                                EncEnvelope(
                                    v = EncEnvelope.VERSION_RATCHET,
                                    nonce = ByteArray(12),
                                    ct = ByteArray(4),
                                    keys = emptyList(),
                                    g = GroupRatchetHeader(se = 1, n = 0).takeUnless { grouped },
                                ),
                        ),
                    ),
            )
            rig.deliver(alice, malformed("g-bad", grouped = true))
            assertEquals(1L, rig.drops(DropReason.GROUP_RATCHET_BAD_HEADER))
            rig.deliver(alice, malformed("dm-bad", grouped = false))
            assertEquals(1L, rig.drops(DropReason.RATCHET_BAD_HEADER))

            val bob = party()
            rig.pinRatchetCapable(bob, RatchetCrypto.generateKeyPair().pub)
            rig.deliverUnreadable(bob, "unreadable", sentAt = System.currentTimeMillis())
            assertEquals(
                RatchetSessions.RESET_DISTINCT_FRAMES.toLong(),
                rig.drops(DropReason.RATCHET_NO_SESSION) + rig.drops(DropReason.RATCHET_EPOCH_GONE) +
                    rig.drops(DropReason.RATCHET_AEAD_FAIL),
            )

            val ids =
                listOf("dm-dup", "g-dup", "g-bad", "dm-bad") + (0 until RatchetSessions.RESET_DISTINCT_FRAMES).map { "unreadable-$it" }
            ids.forEach { assertFalse(it, rig.pipeline.mayOpenLater(it)) }
        }

    /**
     * Drives the rig into the INITIATOR half of the era gate — the half `establishedAt` is stamped from
     * OUR clock, and the only one `env.sentAt` cannot be compared against directly (ADR 026). [era] is
     * both the session's era stamp and its outbound-reset stamp, so placing it further back than
     * `RESET_MIN_INTERVAL_MS` is what leaves the heuristic reachable again.
     */
    private suspend fun Rig.initiateEraAt(
        peer: Party,
        era: Long,
    ) {
        pinRatchetCapable(peer, RatchetCrypto.generateKeyPair().pub)
        assertNull(pipeline.sendSessionReset(peer.nodeId, self.nodeId, era))
        val session = checkNotNull(ratchetStore.session(peer.nodeId))
        assertTrue("the rig must be the initiator for these cases", session.weAreInitiator)
        assertEquals(era, session.establishedAt)
    }

    /** Reset requests we have originated: a v2 DM whose header carries a fresh X3DH init. */
    private fun Rig.resetsSent(): Int =
        originated.count {
            WireCodec
                .decodePayload<ChatContent>(it.payload)
                ?.enc
                ?.r
                ?.init != null
        }

    /**
     * [count] undecryptable frames from [peer], each stamped [sentAt] on the PEER's clock. The init is
     * dropped and the base epoch moved to our own live one: steady-state traffic from a peer that
     * considers the session settled, DHing against a key we hold but sealed under a root we no longer
     * share. That is the split-brain shape — signature-valid, authenticated, and `AEAD_FAIL` — so with
     * distinct ids only the era gate stands between these and a reset request.
     */
    private suspend fun Rig.deliverUnreadable(
        peer: Party,
        tag: String,
        sentAt: Long,
        count: Int = RatchetSessions.RESET_DISTINCT_FRAMES,
    ) {
        val author = V2Author(peer, this)
        repeat(count) { i ->
            deliver(
                peer,
                author.dm("$tag-$i", "unreadable", sentAt = sentAt) { h ->
                    RatchetHeader(se = h.se, ek = h.ek, pe = 1, n = h.n, init = null, flags = h.flags)
                },
            )
        }
    }

    @Test
    fun aPeerWhoseClockLagsOursStillProvesTheSessionIsBroken() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val era = System.currentTimeMillis() - 7 * HOUR_MS
            rig.initiateEraAt(alice, era)
            val before = rig.resetsSent()

            // Alice authored these AFTER our era began, but her clock lags ours, so they carry a `sentAt`
            // behind our `establishedAt`. Raw, that comparison spans two devices' clocks: it read live
            // failures as a doomed pre-era tail and silently disarmed the heuristic in this direction for
            // as long as the skew lasted (GitLab #22). Within MAX_FUTURE_SKEW_MS the house tolerance
            // covers it — beyond that only the retention-window escape below does.
            rig.deliverUnreadable(alice, "lag", sentAt = era - (Protocol.MAX_FUTURE_SKEW_MS - 60_000L))

            assertEquals(3L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals(
                "clock skew within the house tolerance must not disarm the reset heuristic",
                before + 1,
                rig.resetsSent(),
            )
        }

    @Test
    fun aTailFromTheEraWeLeftIsStillNotEvidenceOnTheInitiatorSide() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val era = System.currentTimeMillis() - 7 * HOUR_MS
            rig.initiateEraAt(alice, era)
            val before = rig.resetsSent()

            // 23 h before the era — far past any clock disagreement worth tolerating, and the era is still
            // young enough that custody could genuinely be re-serving that tail. ADR 024's case, unchanged.
            rig.deliverUnreadable(alice, "tail", sentAt = System.currentTimeMillis() - 30 * HOUR_MS)

            assertEquals(3L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals(
                "ciphertext from an era we already left is unreadable by construction",
                before,
                rig.resetsSent(),
            )
        }

    @Test
    fun anEraOlderThanEveryRetentionWindowRearmsTheHeuristic() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            // Older than RatchetSessions.STRANDED_TAIL_MS: custody (24 h) and the spool's default scope
            // retention (48 h) have both expired, so nothing sealed under the previous era survives
            // anywhere to be re-served at us.
            val era = System.currentTimeMillis() - 49 * HOUR_MS
            rig.initiateEraAt(alice, era)
            val before = rig.resetsSent()

            // Stamped well before the era, which on this half proves nothing — the peer's clock could be
            // set to any year. The local elapsed measure is what decides, and it says no tail can survive.
            rig.deliverUnreadable(alice, "stale", sentAt = System.currentTimeMillis() - 60 * HOUR_MS)

            assertEquals(
                "past every retention window an unreadable frame is real divergence, whatever the clocks say",
                before + 1,
                rig.resetsSent(),
            )
        }

    /**
     * The field's shape (2026-10-16, ADR 2026-10.9wvr): a session we initiated more than 48 h ago, so the era gate's
     * escape is open, whose epochs have churned past the 16-row cap. A restart's custody re-serve brings frames the
     * peer sealed against epochs we retired long since, behind one it has sealed against after. They are doomed like a
     * pre-era tail and must neither buy a reset nor sit in the distinct-id LRU; an EPOCH_GONE on an epoch at or above
     * the lowest we hold (a hole) is still the split-era case and still counts.
     */
    @Test
    fun anEpochGoneOnAnEpochWeRetiredBehindThePeersAckIsNeverEvidence() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.initiateEraAt(alice, System.currentTimeMillis() - 49 * HOUR_MS)
            // A long-lived session: confirmed, Alice's newest seal against us on our epoch 20, epochs 12..20 kept.
            val session =
                checkNotNull(
                    rig.ratchetStore.session(alice.nodeId),
                ).copy(confirmed = true, initEphPub = null, highestPeAcked = 20)
            rig.db.ratchetDao().deleteLocalEpochs(alice.nodeId, listOf(1))
            (12..20).forEach { epoch ->
                val pair = RatchetCrypto.generateKeyPair()
                rig.ratchetStore.commitSend(session, RatchetEngine.LocalEpoch(epoch, pair.priv, pair.pub, createdAt = epoch.toLong()))
            }
            rig.db.ratchetDao().deleteLocalEpochs(alice.nodeId, listOf(15))
            val before = rig.resetsSent()
            val author = V2Author(alice, rig)

            // An epoch of Alice's we hold no chain for, based on the epoch named: the open reaches the fresh derivation
            // and finds no base key.
            fun basedOn(
                id: String,
                pe: Int,
            ) = author.dm(id, "x", sentAt = System.currentTimeMillis() - 51 * HOUR_MS) { h ->
                RatchetHeader(se = h.se + 1, ek = h.ek, pe = pe, n = h.n, init = null, flags = h.flags)
            }

            (1..3).forEach { rig.deliver(alice, basedOn("retired-$it", pe = 5)) }
            assertEquals(3L, rig.drops(DropReason.RATCHET_EPOCH_GONE))
            assertEquals("ciphertext on a key retention already took is doomed, not divergence", before, rig.resetsSent())

            // Two holes: had the doomed three entered the LRU, these would make five distinct and fire.
            (1..2).forEach { rig.deliver(alice, basedOn("hole-$it", pe = 15)) }
            assertEquals("the doomed frames never took a slot in the distinct-id LRU", before, rig.resetsSent())
            rig.deliver(alice, basedOn("hole-3", pe = 15))
            assertEquals("a missing epoch we should still hold is the split-era case", before + 1, rig.resetsSent())
        }

    @Test
    fun oneFrameReservedFromCustodyNeverRequestsAResetHoweverOftenItArrives() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            val author = V2Author(alice, rig)
            val once = author.dm("d1", "body")
            rig.deliver(alice, once)

            // The same id over and over — custody re-serving it, or two links delivering it. The router's
            // SeenSet catches most of these upstream; the heuristic must be safe even when one slips past.
            repeat(8) { rig.deliver(alice, once) }

            assertEquals(
                "a replay must never reach the distinct threshold",
                0,
                rig.originated.count {
                    WireCodec
                        .decodePayload<ChatContent>(it.payload)
                        ?.enc
                        ?.r
                        ?.init !=
                        null
                },
            )
        }

    @Test
    fun aCtlFrameAdvancesTheChainButNeverPersistsNotifiesOrAcks() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("v2-ctl", "", ctl = MessageContent.CTL_SESSION_RESET))

            assertFalse(rig.msgMap.containsKey("v2-ctl"))
            assertTrue(rig.originated.none { it.type == FrameType.RECEIPT })
            // The session still advanced — the control frame's chain step is not a hole.
            assertEquals(listOf(1), rig.ratchetStore.recvEpochs(alice.nodeId, 1).map { it.next })
        }

    // --- session reset ---

    @Test
    fun repeatedUndecryptableFramesTriggerExactlyOneRateLimitedResetRequest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)

            fun orphan(id: String) =
                author.dm(id, "lost") { h -> RatchetHeader(se = h.se, ek = h.ek, pe = 1, n = h.n, init = null, flags = h.flags) }

            rig.deliver(alice, orphan("o1"))
            rig.deliver(alice, orphan("o2"))
            assertTrue("below the distinct-frames threshold, no reset yet", rig.originated.isEmpty())

            rig.deliver(alice, orphan("o3"))
            val resets =
                rig.originated.mapNotNull { WireCodec.decodePayload<ChatContent>(it.payload)?.enc?.r }.filter {
                    it.flags and RatchetHeader.FLAG_RESET != 0
                }
            assertEquals(1, resets.size)
            assertNotNull("the reset carries a fresh X3DH init", resets.single().init)

            // More undecryptable traffic inside the rate-limit window must not fire again.
            rig.deliver(alice, orphan("o4"))
            val after =
                rig.originated.mapNotNull { WireCodec.decodePayload<ChatContent>(it.payload)?.enc?.r }.count {
                    it.flags and RatchetHeader.FLAG_RESET != 0
                }
            assertEquals(1, after)
        }

    /**
     * A structurally invalid header says nothing about our session, so it must never walk the reset
     * heuristic. `pe = -1` used to slip past `headerSane` on the strength of its init and land as
     * `EPOCH_GONE` — a member of `RESET_TRIGGERING_DROPS` — so three of them bought a reset request.
     */
    @Test
    fun structurallyInvalidHeadersNeverTriggerAResetRequest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)

            repeat(RatchetSessions.RESET_DISTINCT_FRAMES) { i ->
                rig.deliver(
                    alice,
                    author.dm("bad-$i", "malformed") { h ->
                        RatchetHeader(se = h.se, ek = h.ek, pe = -1, n = h.n, init = h.init, flags = h.flags)
                    },
                )
            }

            assertEquals(RatchetSessions.RESET_DISTINCT_FRAMES.toLong(), rig.drops(DropReason.RATCHET_BAD_HEADER))
            assertEquals(0L, rig.drops(DropReason.RATCHET_EPOCH_GONE))
            assertEquals("a malformed header is not evidence the session is broken", 0, rig.resetsSent())
        }

    /**
     * A walkie chunk's failed open is never reset evidence (docs/VOICE_CALLS.md §3.11), and the signed copy a spool casts
     * (§2.7) is no exception: the signature authenticates the frame at the door, but a raced or lost chunk fails to open
     * as a matter of course, and that must not cost the pair its session. The same unreadable frames as `chat` are the
     * control: they do buy a reset, so the setup could have shown one.
     */
    @Test
    fun aSignedTalkFrameThatFailsToOpenIsNeverResetEvidence() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val era = System.currentTimeMillis() - 7 * HOUR_MS
            rig.initiateEraAt(alice, era)
            // An accepted contact, or handleTalk would refuse the frame before it ever tried to open it.
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = true)
            val before = rig.resetsSent()
            val author = V2Author(alice, rig)
            val sentAt = era + 60_000L

            fun unreadable(id: String) =
                author.dm(
                    id,
                    "unreadable",
                    sentAt = sentAt,
                ) { h -> RatchetHeader(se = h.se, ek = h.ek, pe = 1, n = h.n, init = null, flags = h.flags) }

            repeat(RatchetSessions.RESET_DISTINCT_FRAMES) { i ->
                val chat = unreadable("talk-$i")
                val talk =
                    RelayEnvelope(
                        type = FrameType.TALK,
                        id = chat.id,
                        senderId = chat.senderId,
                        sentAt = chat.sentAt,
                        recipientId = chat.recipientId,
                        payload = chat.payload,
                    )
                rig.deliver(alice, talk, from = ScopeSync.SPOOL_SOURCE_PREFIX + "wss://spool.test/spool/v1")
            }
            assertEquals(RatchetSessions.RESET_DISTINCT_FRAMES.toLong(), rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals("a signed talk frame that fails to open is not reset evidence", before, rig.resetsSent())

            repeat(RatchetSessions.RESET_DISTINCT_FRAMES) { i -> rig.deliver(alice, unreadable("chat-$i")) }
            assertEquals("the same frames as chat do prove the session broken", before + 1, rig.resetsSent())
        }

    /**
     * A walkie chunk names its hop only when a short-range radio handed it over (docs/VOICE_CALLS.md §3.11): that is the
     * link-bound evidence `TalkRadioPaths` keeps. Since each phone radio records itself (ADR 2026-10.e42d) the test is
     * `shortRange`, never `== Nearby`, or a chunk over either radio would name no hop at all.
     */
    @Test
    fun aTalkChunkNamesItsHopOverEitherPhoneRadioAndNoneOverTheLongRangePlanes() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            // An accepted contact, or handleTalk would refuse the frame before it ever tried to open it.
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = true)
            val author = V2Author(alice, rig)

            fun talk(id: String): RelayEnvelope {
                val chat = author.dm(id, "chunk")
                return RelayEnvelope(
                    type = FrameType.TALK,
                    id = chat.id,
                    senderId = chat.senderId,
                    sentAt = chat.sentAt,
                    recipientId = chat.recipientId,
                    payload = chat.payload,
                )
            }

            rig.deliver(alice, talk("t-ble"), kind = TransportKind.Bluetooth)
            rig.deliver(alice, talk("t-nan"), kind = TransportKind.WifiAware)
            rig.deliver(alice, talk("t-lora"), kind = TransportKind.LoRa)
            rig.deliver(alice, talk("t-spool"), from = ScopeSync.SPOOL_SOURCE_PREFIX + "spool.example")

            assertEquals(
                listOf(
                    Triple(alice.nodeId, alice.nodeId, TransportKind.Bluetooth),
                    Triple(alice.nodeId, alice.nodeId, TransportKind.WifiAware),
                    Triple(alice.nodeId, null, TransportKind.LoRa),
                    Triple(alice.nodeId, null, TransportKind.Other),
                ),
                rig.talkHops,
            )
        }

    /**
     * A walkie chunk reaches the call layer only from an accepted contact who is not blocked (docs/VOICE_CALLS.md §3.11):
     * one of the two shapes the unsigned door admits, so the refusal ladder in handleTalk is all that stands between a
     * stranger, or someone blocked, and this phone's speaker. Alice's chunk after her unblock is the barrier: it reaches
     * the call, so the two before it were refused rather than not yet handled.
     */
    @Test
    fun aTalkChunkFromABlockedOrUnacceptedSenderNeverReachesTheCall() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val stranger = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = true)
            rig.pinRatchetCapable(stranger, RatchetCrypto.generateKeyPair().pub) // pinned, never accepted
            val fromAlice = V2Author(alice, rig)
            val fromStranger = V2Author(stranger, rig)

            rig.settings.blocked.value = setOf(alice.nodeId)
            rig.deliver(alice, talkOf(fromAlice.dm("t-blocked", "chunk")), kind = TransportKind.Bluetooth)
            rig.deliver(stranger, talkOf(fromStranger.dm("t-stranger", "chunk")), kind = TransportKind.Bluetooth)

            rig.settings.blocked.value = emptySet()
            rig.deliver(alice, talkOf(fromAlice.dm("t-ok", "chunk")), kind = TransportKind.Bluetooth)

            assertEquals(listOf(Triple(alice.nodeId, alice.nodeId, TransportKind.Bluetooth)), rig.talkHops)
        }

    /** [chat]'s sealed DM as a walkie chunk: the same seal under `FrameType.TALK`, as `MeshManager.sendCallTalk` writes it. */
    private fun talkOf(chat: RelayEnvelope): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.TALK,
            id = chat.id,
            senderId = chat.senderId,
            sentAt = chat.sentAt,
            recipientId = chat.recipientId,
            payload = chat.payload,
        )

    // --- the group walkie's beacon (`gcall`) and chunk (`gtalk`), the group mesh call's Phase 1 ---

    /**
     * A rig holding a ratchet group with [alice], an accepted contact whose seed it adopted, and her chain's author. The
     * group thread is accepted too (out of message requests), as a beacon needs.
     */
    private suspend fun Rig.walkieGroup(alice: Party): Pair<GroupInfo, GroupRatchetAuthor> {
        pin(alice)
        peerMap[alice.nodeId] = peerMap.getValue(alice.nodeId).copy(verified = true)
        val group = seedRatchetGroup(alice)
        settings.accepted.value += group.id
        val author = GroupRatchetAuthor(alice, group.id)
        deliver(
            alice,
            V2Author(
                alice,
                this,
            ).dm(
                "seed-${group.id.take(4)}",
                "",
                ctl = MessageContent.CTL_GROUP_KEY,
                gk = GroupKeyPayload(group.id, keys = listOf(author.seed())),
            ),
        )
        check(groupRatchetStore.recvChains(group.id, alice.nodeId, 1).isNotEmpty())
        return group to author
    }

    private fun talkKeyContent(
        kid: Int = KID,
        sid: String = SESSION,
        k: ByteArray = TALK_KEY,
        ph: Int = GroupTalkKeyPayload.PHASE_HERE,
        c: Boolean? = null,
    ) = MessageContent(
        body = "",
        ctl = MessageContent.CTL_GROUP_TALK_KEY,
        gt = GroupTalkKeyPayload(sid = sid, kid = kid, k = k.copyOf(), ph = ph, c = c),
    )

    /** One `gcall` envelope around [enc] from [from] on [groupId]: a fresh id and stamp each time, no members, no recipient. */
    private fun beacon(
        from: Party,
        groupId: String,
        enc: EncEnvelope,
        id: String = FrameId.new(),
        sentAt: Long = 7L,
    ) = RelayEnvelope(
        type = FrameType.GROUP_CALL,
        id = id,
        senderId = from.nodeId,
        sentAt = sentAt,
        group = GroupInfo(id = groupId, members = emptyList(), createdBy = from.nodeId),
        payload = WireCodec.encodePayload(ChatContent(enc = enc)),
    )

    /**
     * One `gtalk` frame from [from]: a TalkWire chunk numbered [b], [q], sealed under [k] for [sid], its clear numbers
     * [clearB], [clearQ].
     */
    private fun chunkFrame(
        from: Party,
        b: Int = 0,
        q: Int = 0,
        kid: Int = KID,
        sid: String = SESSION,
        k: ByteArray = TALK_KEY,
        clearB: Int = b,
        clearQ: Int = q,
        sentAt: Long = 9L,
    ): RelayEnvelope {
        val id = FrameId.new()
        val plain = TalkWire.encode(TalkWire.tagOf(sid), TalkChunk(b = b, q = q, a = byteArrayOf(1, 2, 3)))
        val payload = checkNotNull(GroupTalkSeal.seal(k, sid, id, from.nodeId, sentAt, kid, clearB, clearQ, plain))
        return RelayEnvelope(type = FrameType.GROUP_TALK, id = id, senderId = from.nodeId, sentAt = sentAt, payload = payload)
    }

    /**
     * A beacon hands its key to the call layer, and a chunk under that key opens and is handed on. Every re-sent envelope
     * around the one ciphertext opens again — the beacon is never committed — so a phone that joins after the first copy
     * still takes the key from the next: here the call layer refuses the first two copies (not joined yet) and takes the
     * third. Nothing is persisted, acked or counted as a group-ratchet failure.
     */
    @Test
    fun aBeaconKeysTheChunksAndEveryCopyOfItOpensUntilTheCallLayerTakesIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            val enc = author.sealBeacon(talkKeyContent())
            rig.takesTalkKey = { _, _, _ -> false }

            rig.deliver(alice, beacon(alice, group.id, enc))
            rig.deliver(alice, chunkFrame(alice))
            assertTrue("no key held yet, so no chunk", rig.groupChunks.isEmpty())
            rig.deliver(alice, beacon(alice, group.id, enc))
            rig.takesTalkKey = { _, _, _ -> true }
            rig.deliver(alice, beacon(alice, group.id, enc))
            rig.deliver(alice, beacon(alice, group.id, enc))

            assertEquals(List(4) { listOf(alice.nodeId, group.id, SESSION, KID) }, rig.groupTalkKeyCalls)
            rig.deliver(alice, chunkFrame(alice, b = 2, q = 3))
            val (speaker, chunk) = rig.groupChunks.single()
            assertEquals(alice.nodeId, speaker)
            assertEquals(2 to 3, TalkWire.decode(chunk)!!.second.let { it.b to it.q })
            assertTrue(rig.msgMap.values.none { it.conversationId == group.id })
            for (reason in DropReason.entries.filter { it.name.startsWith("GROUP_") }) assertEquals("$reason", 0L, rig.drops(reason))
        }

    /**
     * The beacon's gate, each with its hostile input: a group this phone does not hold or has left (uncounted: carrier
     * traffic), and from a group of ours a departed member, a non-member, a blocked member and one not accepted (each
     * counted), and our own beacon looping back. None reaches the call layer, writes a row or asks for a key.
     */
    @Test
    fun aBeaconIsTakenOnlyFromACurrentAcceptedUnblockedMemberOfAGroupThisPhoneHolds() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            val enc = author.sealBeacon(talkKeyContent())

            // A group this phone does not hold: never a row, a request or a seed.
            rig.deliver(alice, beacon(alice, "unknown-group", enc))
            assertNull(rig.groupMap["unknown-group"])
            // A group left.
            rig.groupMap[group.id] = rig.groupMap.getValue(group.id).copy(left = true)
            rig.deliver(alice, beacon(alice, group.id, enc))
            assertEquals("a beacon for a group this phone does not hold is not counted", 0L, rig.drops(DropReason.GROUP_CALL_REFUSED))
            rig.groupMap[group.id] = rig.groupMap.getValue(group.id).copy(left = false)

            // Departed: still on the founding roster, no longer a member.
            val held = rig.groupMap.getValue(group.id)
            rig.groupMap[group.id] =
                held.copy(
                    members = GroupMembersStore.encode(listOf(rig.self.nodeId)),
                    departed = GroupMembersStore.encode(listOf(alice.nodeId)),
                )
            rig.deliver(alice, beacon(alice, group.id, enc))
            rig.groupMap[group.id] = held
            // Not a member at all: a stranger with a pinned key.
            val mallory = party()
            rig.pin(mallory)
            rig.peerMap[mallory.nodeId] = rig.peerMap.getValue(mallory.nodeId).copy(verified = true)
            rig.deliver(mallory, beacon(mallory, group.id, enc))
            // Not accepted.
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = false)
            rig.deliver(alice, beacon(alice, group.id, enc))
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = true)
            // Blocked.
            rig.settings.block(alice.nodeId, null)
            rig.deliver(alice, beacon(alice, group.id, enc))
            rig.settings.blocked.value = emptySet()
            // Our own, looping back.
            rig.deliver(rig.self, beacon(rig.self, group.id, enc))

            assertTrue(rig.groupTalkKeyCalls.isEmpty())
            assertEquals(4L, rig.drops(DropReason.GROUP_CALL_REFUSED))
            assertEquals(0L, rig.drops(DropReason.GROUP_CALL_UNOPENED))
            for (reason in DropReason.entries.filter {
                it.name.startsWith(
                    "GROUP_RATCHET_",
                )
            }) {
                assertEquals("$reason", 0L, rig.drops(reason))
            }

            // The same beacon from the member, gate open, opens.
            rig.deliver(alice, beacon(alice, group.id, enc))
            assertEquals(listOf(listOf(alice.nodeId, group.id, SESSION, KID)), rig.groupTalkKeyCalls)
        }

    /**
     * Every well-shaped beacon of a group this phone holds reaches the call layer, here or leave, for a session this
     * phone is in or not (ADR 2026-11.ry36: one it is not in is an offer): a leave names its kid and carries no key. Each
     * copy is the peek's, never committed, so the same leave opens again.
     */
    @Test
    fun aHereOrALeaveForAnySessionReachesTheCallLayerAndALeaveCarriesNoKey() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            val other = FrameId.new()
            // The call layer has joined nothing: a here for a session it is not in still reaches it.
            rig.takesTalkKey = { _, _, _ -> false }
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent(sid = other))))
            val leave = author.sealBeacon(talkKeyContent(sid = other, k = ByteArray(0), ph = GroupTalkKeyPayload.PHASE_LEAVE))
            rig.deliver(alice, beacon(alice, group.id, leave))
            rig.deliver(alice, beacon(alice, group.id, leave))

            assertEquals(
                listOf(
                    listOf(alice.nodeId, group.id, other, GroupBeacon.HERE, KID),
                    listOf(alice.nodeId, group.id, other, GroupBeacon.LEAVE, KID),
                    listOf(alice.nodeId, group.id, other, GroupBeacon.LEAVE, KID),
                ),
                rig.groupBeacons,
            )
            assertEquals("only the here carried a key", 1, rig.groupTalkKeyCalls.size)
            assertTrue(rig.heldTalkKeys.isEmpty())
            assertTrue(rig.msgMap.values.none { it.conversationId == group.id })
            for (reason in DropReason.entries.filter { it.name.startsWith("GROUP_") }) assertEquals("$reason", 0L, rig.drops(reason))
        }

    /**
     * A beacon that opens but breaks the shape goes nowhere and is counted (ADR 2026-11.ry36): a session id `FrameId.new`
     * never mints, a here whose key is short, long or empty, a leave that carries a key, and a phase this build does not
     * know. Nothing commits, so the well-shaped beacon after them still opens, and nothing asks for a key or counts as a
     * group-ratchet failure.
     */
    @Test
    fun aMalformedBeaconIsCountedAndNeverReachesTheCallLayer() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            val malformed =
                listOf(
                    talkKeyContent(sid = "gw-${group.id.take(4)}"),
                    talkKeyContent(sid = SESSION + "A"),
                    talkKeyContent(k = ByteArray(31)),
                    talkKeyContent(k = ByteArray(33)),
                    talkKeyContent(k = ByteArray(0)),
                    talkKeyContent(ph = GroupTalkKeyPayload.PHASE_LEAVE),
                    talkKeyContent(k = ByteArray(1), ph = GroupTalkKeyPayload.PHASE_LEAVE),
                    talkKeyContent(ph = 2),
                    talkKeyContent(k = ByteArray(0), ph = -1),
                )
            for (content in malformed) rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(content)))

            assertTrue(rig.groupBeacons.isEmpty())
            assertEquals(malformed.size.toLong(), rig.drops(DropReason.GROUP_CALL_MALFORMED))
            assertEquals(0L, rig.drops(DropReason.GROUP_CALL_UNOPENED))
            for (reason in DropReason.entries.filter {
                it.name.startsWith(
                    "GROUP_RATCHET_",
                )
            }) {
                assertEquals("$reason", 0L, rig.drops(reason))
            }
            assertTrue(rig.redistributed.isEmpty())
            // Nothing committed: a later well-shaped beacon on the same chain opens.
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            assertEquals(listOf(listOf(alice.nodeId, group.id, SESSION, KID)), rig.groupTalkKeyCalls)
        }

    /**
     * A group still in message requests takes no beacon, though its sender is an accepted contact (the security design
     * pass of 2026-11-26): a beacon makes an offer, and a group the user has not accepted is not one to be called in. The
     * refusal is counted; once the thread is accepted the same beacon opens.
     */
    @Test
    fun aBeaconForAGroupStillInRequestsIsRefused() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            rig.settings.accepted.value -= group.id
            val enc = author.sealBeacon(talkKeyContent())

            rig.deliver(alice, beacon(alice, group.id, enc))
            assertTrue(rig.groupBeacons.isEmpty())
            assertEquals(1L, rig.drops(DropReason.GROUP_CALL_REFUSED))

            rig.settings.accepted.value += group.id
            rig.deliver(alice, beacon(alice, group.id, enc))
            assertEquals(listOf(listOf(alice.nodeId, group.id, SESSION, KID)), rig.groupTalkKeyCalls)
        }

    /**
     * The router's relay check for a one-hop frame (`MeshRouter.verifyOneHop`): a beacon or chunk signed by its sender under
     * the key pinned for them passes; one unsigned, signed by someone else, from a sender with no pinned key, or of another
     * type does not. Side-effect free: no drop is counted and no key is asked for.
     */
    @Test
    fun aOneHopFrameVerifiesForRelayOnlyUnderItsSendersPinnedKey() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            val stranger = party()
            val dropsBefore = DropReason.entries.associateWith { rig.drops(it) }

            fun signedBy(
                signer: Party,
                env: RelayEnvelope,
            ): WireEnvelope {
                val bytes = WireCodec.encodeEnvelope(env)
                return WireEnvelope(ttl = 1, sig = signer.crypto.signRaw(bytes), signed = bytes)
            }
            val here = beacon(alice, group.id, author.sealBeacon(talkKeyContent()))
            val chunk = chunkFrame(alice)
            assertTrue(rig.pipeline.verifiesOneHop(signedBy(alice, here), here))
            assertTrue(rig.pipeline.verifiesOneHop(signedBy(alice, chunk), chunk))
            // Unsigned, or another's signature over Alice's frame.
            assertFalse(rig.pipeline.verifiesOneHop(WireEnvelope(sig = ByteArray(0), signed = WireCodec.encodeEnvelope(chunk)), chunk))
            assertFalse(rig.pipeline.verifiesOneHop(signedBy(stranger, chunk), chunk))
            // A sender with no pinned key, signing its own frame: a relay hands on only what it can authenticate.
            val strangers = chunkFrame(stranger)
            assertFalse(rig.pipeline.verifiesOneHop(signedBy(stranger, strangers), strangers))
            // Not a one-hop type.
            val chat = RelayEnvelope(type = FrameType.CHAT, id = FrameId.new(), senderId = alice.nodeId, payload = ByteArray(0))
            assertFalse(rig.pipeline.verifiesOneHop(signedBy(alice, chat), chat))

            assertEquals(dropsBefore, DropReason.entries.associateWith { rig.drops(it) })
            assertTrue(rig.redistributed.isEmpty())
        }

    /**
     * Only a `CTL_GROUP_TALK_KEY` in a beacon is acted on. Anything else sealed in one commits its chain step and delivers
     * nothing — a second copy of it is then a duplicate, a bare counted drop that requests no key — and a talk key sealed
     * into an ordinary group `chat` is the chain-advancing no-op: no hook, no row.
     */
    @Test
    fun aBeaconActsOnATalkKeyAloneAndATalkKeyInAChatDoesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)

            val wrongCtl = author.sealBeacon(MessageContent(body = "", ctl = MessageContent.CTL_SCOPE_CONFIG))
            rig.deliver(alice, beacon(alice, group.id, wrongCtl))
            rig.deliver(alice, beacon(alice, group.id, wrongCtl))
            val plain = author.sealBeacon(MessageContent(body = "not a key"))
            rig.deliver(alice, beacon(alice, group.id, plain))
            assertTrue(rig.groupTalkKeyCalls.isEmpty())
            assertEquals("the second copy of a committed step", 1L, rig.drops(DropReason.GROUP_CALL_UNOPENED))
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_DUPLICATE))

            val inChat =
                author.groupFrame(
                    group,
                    id = "chat-key",
                    body = "",
                    ctl = MessageContent.CTL_GROUP_TALK_KEY,
                    gt = talkKeyContent().gt,
                )
            rig.deliver(alice, inChat)
            assertTrue(rig.groupTalkKeyCalls.isEmpty())
            assertNull(rig.msgMap["chat-key"])
            assertTrue(rig.redistributed.isEmpty())
        }

    /**
     * A chunk's gate, each with its hostile input: an unsigned copy (the unsigned door never admits `gtalk`), a blocked
     * speaker, a chunk naming a group or a recipient, an unknown kid and a chunk ahead of its beacon (both dropped
     * quietly: no key request, no reset), a chunk sealed for another session, and clear numbers that differ from the
     * plaintext's. A replayed chunk is handed on again: the call layer's floor (`GroupCallManager.admit`) refuses it.
     */
    @Test
    fun aChunkOpensOnlySignedUnderAHeldKeyForItsSessionWithItsOwnNumbers() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)

            // Ahead of its beacon: no key, a quiet drop.
            rig.deliver(alice, chunkFrame(alice))
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))

            // Unsigned.
            val unsigned = chunkFrame(alice)
            rig.pipeline.onDeliver(WireEnvelope(sig = ByteArray(0), signed = WireCodec.encodeEnvelope(unsigned)), unsigned, alice.nodeId)
            assertEquals(1L, rig.drops(DropReason.UNSIGNED_REFUSED))
            // A kid no beacon named.
            rig.deliver(alice, chunkFrame(alice, kid = KID + 1))
            // Naming a group, or a recipient.
            val good = chunkFrame(alice)
            rig.deliver(
                alice,
                RelayEnvelope(
                    type = good.type,
                    id = good.id,
                    senderId = good.senderId,
                    sentAt = good.sentAt,
                    recipientId = rig.self.nodeId,
                    payload = good.payload,
                ),
            )
            rig.deliver(
                alice,
                RelayEnvelope(
                    type = good.type,
                    id = FrameId.new(),
                    senderId = good.senderId,
                    sentAt = good.sentAt,
                    group = group,
                    payload = good.payload,
                ),
            )
            assertTrue(rig.groupChunks.isEmpty())
            assertEquals("quiet drops are not counted", 0L, rig.drops(DropReason.GROUP_TALK_UNOPENED))

            // Sealed for another session, and numbers that lie.
            rig.deliver(alice, chunkFrame(alice, sid = "gw-another"))
            rig.deliver(alice, chunkFrame(alice, b = 1, q = 1, clearB = 0))
            rig.deliver(alice, chunkFrame(alice, b = 1, q = 1, clearQ = 2))
            assertEquals(3L, rig.drops(DropReason.GROUP_TALK_UNOPENED))
            assertTrue(rig.groupChunks.isEmpty())

            // Blocked: refused per chunk.
            rig.settings.block(alice.nodeId, null)
            rig.deliver(alice, chunkFrame(alice))
            assertTrue(rig.groupChunks.isEmpty())
            rig.settings.blocked.value = emptySet()

            // A replay is handed on again; the call layer's floor is what refuses it.
            val chunk = chunkFrame(alice, b = 4, q = 1)
            rig.deliver(alice, chunk)
            rig.deliver(alice, chunk)
            assertEquals(2, rig.groupChunks.size)
            for (reason in DropReason.entries.filter { it.name.startsWith("GROUP_RATCHET_") || it.name.startsWith("RATCHET_") }) {
                assertEquals("$reason", 0L, rig.drops(reason))
            }
            assertTrue(rig.redistributed.isEmpty())
        }

    /**
     * The freshness window (the security pass's fix for an old key coming back with an empty replay floor): a beacon or a
     * chunk whose signed `sentAt` is more than `GroupCallManager.FRESH_MS` from this phone's clock, either way, is counted
     * and dropped before any open, so a re-aired old beacon never reaches the call layer. Both edges are taken, a fresh
     * beacon hands its stamp, and a chunk a slow relay delivers half a minute late still opens.
     */
    @Test
    fun aBeaconOrChunkOutsideTheFreshnessWindowIsDroppedBeforeItOpens() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            rig.nowMs = 100 * SeenSet.DEFAULT_TTL_MS
            val enc = author.sealBeacon(talkKeyContent())
            val now = rig.nowMs
            val fresh = GroupCallManager.FRESH_MS

            // One past and one future refusal for each type, a millisecond outside the minute either way.
            rig.deliver(alice, beacon(alice, group.id, enc, sentAt = now - fresh - 1))
            rig.deliver(alice, beacon(alice, group.id, enc, sentAt = now + fresh + 1))
            assertTrue(rig.groupTalkKeyCalls.isEmpty())
            assertEquals(2L, rig.drops(DropReason.GROUP_WALKIE_STALE))
            assertEquals(0L, rig.drops(DropReason.GROUP_CALL_UNOPENED))

            // Both edges are taken, the stamp handed on as sent.
            rig.deliver(alice, beacon(alice, group.id, enc, sentAt = now - fresh))
            rig.deliver(alice, beacon(alice, group.id, enc, sentAt = now + fresh))
            assertEquals(listOf(now - fresh, now + fresh), rig.talkKeyStamps)

            rig.deliver(alice, chunkFrame(alice, sentAt = now - fresh - 1))
            rig.deliver(alice, chunkFrame(alice, sentAt = now + fresh + 1))
            assertTrue(rig.groupChunks.isEmpty())
            assertEquals(4L, rig.drops(DropReason.GROUP_WALKIE_STALE))
            rig.deliver(alice, chunkFrame(alice, b = 1, sentAt = now - fresh))
            rig.deliver(alice, chunkFrame(alice, b = 2, sentAt = now + fresh))
            // A slow relay: a chunk heard half a minute after its stamp still opens.
            rig.deliver(alice, chunkFrame(alice, b = 3, sentAt = now - 30_000L))
            assertEquals(3, rig.groupChunks.size)
            assertEquals(4L, rig.drops(DropReason.GROUP_WALKIE_STALE))
            // A chunk under no key of ours is a carrier's and goes uncounted, stale or not.
            rig.deliver(alice, chunkFrame(alice, kid = KID + 1, sentAt = 1L))
            assertEquals(4L, rig.drops(DropReason.GROUP_WALKIE_STALE))
        }

    /** A build without the group walkie drops both types before it reads them: no peek, no hook, no count. */
    @Test
    fun aBuildWithoutTheGroupWalkieNeverOpensABeaconOrAChunk() =
        runTest {
            val rig = Rig(backgroundScope, groupWalkie = false)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            rig.heldTalkKeys[alice.nodeId to KID] = SessionKey(SESSION, TALK_KEY.copyOf())
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            rig.deliver(alice, chunkFrame(alice))
            assertTrue(rig.groupTalkKeyCalls.isEmpty() && rig.groupChunks.isEmpty())
            for (reason in DropReason.entries.filter { it.name.startsWith("GROUP_") }) assertEquals("$reason", 0L, rig.drops(reason))
        }

    // --- a group call's lane invite (ADR 2026-12.fc65) ---

    private fun laneInvite(port: Int = 45_000) =
        GroupLaneInvite("DIRECT-kn-abcdefgh", "passphrase0123456789ABCD", port, ByteArray(32) { (0x40 + it).toByte() })

    /** One lane invite `gcall` from [from] naming [groupId], sealed under [k] ([kid]) of [sid] for [sealGroup]. */
    @Suppress("LongParameterList") // one default per bound field, so each case moves one
    private fun laneInviteFrame(
        from: Party,
        groupId: String,
        kid: Int = KID,
        sid: String = SESSION,
        k: ByteArray = TALK_KEY,
        sentAt: Long = 7L,
        sealGroup: String = groupId,
        invite: GroupLaneInvite = laneInvite(),
    ): RelayEnvelope {
        val id = FrameId.new()
        val payload = checkNotNull(GroupLaneSeal.seal(k, sid, sealGroup, id, from.nodeId, sentAt, kid, invite))
        return RelayEnvelope(
            type = FrameType.GROUP_CALL,
            id = id,
            senderId = from.nodeId,
            sentAt = sentAt,
            group = GroupInfo(id = groupId, members = emptyList(), createdBy = from.nodeId),
            payload = payload,
        )
    }

    private fun Rig.joinedWith(
        sender: Party,
        groupId: String,
    ) {
        laneKeyOf =
            { s, kid -> if (s == sender.nodeId && kid == KID) LaneKeyLookup.Newest(groupId, SESSION, TALK_KEY) else LaneKeyLookup.Unknown }
    }

    private fun Rig.groupDrops(): Map<DropReason, Long> =
        DropReason.entries
            .filter { it.name.startsWith("GROUP_") }
            .associateWith { drops(it) }
            .filterValues { it > 0 }

    /**
     * An invite under the sender's newest talk key, in a `gcall` naming the joined session's group, opens and reaches the
     * call layer whole; the key handed for it and the invite's secret are zeroed once the hook returns. It never reaches
     * the beacon path (no beacon handed on, nothing counted, no row): its first byte sends it to its own. A copy no newer
     * than the last taken from the sender is not taken again; a newer one is.
     */
    @Test
    fun anInviteUnderTheSendersNewestKeyReachesTheCallLayerAndIsZeroedAfter() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, _) = rig.walkieGroup(alice)
            rig.joinedWith(alice, group.id)

            rig.deliver(alice, laneInviteFrame(alice, group.id))
            assertEquals(listOf(listOf(alice.nodeId, group.id, SESSION, KID, "DIRECT-kn-abcdefgh")), rig.laneInvites)
            assertTrue(
                "the invite's secret is zeroed after the hook",
                rig.laneInviteObjects
                    .single()
                    .k
                    .all { it == 0.toByte() },
            )
            assertTrue("the key handed for it is zeroed", rig.handedLaneKeys.all { k -> k.k.all { it == 0.toByte() } })
            assertTrue(rig.groupBeacons.isEmpty())
            assertTrue(rig.msgMap.values.none { it.conversationId == group.id })

            // Another frame stamped the same, and an older one: a copy or a recording, not taken.
            rig.deliver(alice, laneInviteFrame(alice, group.id, sentAt = 7L))
            rig.deliver(alice, laneInviteFrame(alice, group.id, sentAt = 6L))
            assertEquals(1, rig.laneInvites.size)
            rig.deliver(alice, laneInviteFrame(alice, group.id, sentAt = 8L))
            assertEquals(2, rig.laneInvites.size)
            assertEquals(emptyMap<DropReason, Long>(), rig.groupDrops())
        }

    /**
     * An invite this phone cannot open is dropped on its own path, uncounted: joined to no session, under an older kid
     * of the sender's after its newer one (`Outlived`), or under a kid not held yet (`Unknown`, held for the key). Never a
     * beacon's `GROUP_CALL_UNOPENED` / `GROUP_TALK_UNOPENED` / `GROUP_CALL_MALFORMED`, never a group-ratchet drop.
     */
    @Test
    fun anInviteThisPhoneCannotOpenIsDroppedUncountedOnItsOwnPath() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, _) = rig.walkieGroup(alice)

            rig.deliver(alice, laneInviteFrame(alice, group.id))
            rig.laneKeyOf = { _, kid -> if (kid == KID - 1) LaneKeyLookup.Outlived else LaneKeyLookup.Unknown }
            rig.deliver(alice, laneInviteFrame(alice, group.id, kid = KID - 1))
            rig.deliver(alice, laneInviteFrame(alice, group.id, kid = 0x0bad))

            assertTrue(rig.laneInvites.isEmpty())
            assertTrue(rig.handedLaneKeys.isEmpty())
            assertEquals(emptyMap<DropReason, Long>(), rig.groupDrops())
        }

    /**
     * The key's session must be of the group the frame names, and the seal binds the group too: an invite sealed for
     * another group and re-wrapped in this one's `gcall`, or a key whose session is another group's, does not open and is
     * counted `GROUP_LANE_UNOPENED`. One that opens but does not validate is `GROUP_LANE_MALFORMED`, and so is a payload
     * too short for the form. None reaches the call layer, and every key handed is zeroed.
     */
    @Test
    fun anInviteForAnotherGroupOrBrokenIsCountedAsALaneDrop() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, _) = rig.walkieGroup(alice)
            rig.joinedWith(alice, group.id)

            rig.deliver(alice, laneInviteFrame(alice, group.id, sealGroup = "g-another-group"))
            rig.laneKeyOf = { _, _ -> LaneKeyLookup.Newest("g-another-group", SESSION, TALK_KEY) }
            rig.deliver(alice, laneInviteFrame(alice, group.id))
            assertEquals(2L, rig.drops(DropReason.GROUP_LANE_UNOPENED))

            rig.joinedWith(alice, group.id)
            rig.deliver(alice, laneInviteFrame(alice, group.id, invite = laneInvite(port = 80)))
            val short =
                RelayEnvelope(
                    type = FrameType.GROUP_CALL,
                    id = FrameId.new(),
                    senderId = alice.nodeId,
                    sentAt = 7L,
                    group = GroupInfo(id = group.id, members = emptyList(), createdBy = alice.nodeId),
                    payload = byteArrayOf(GroupLaneSeal.VERSION.toByte(), 0, 0, 0x5e, 0xed.toByte()),
                )
            rig.deliver(alice, short)
            assertEquals(2L, rig.drops(DropReason.GROUP_LANE_MALFORMED))

            assertTrue(rig.laneInvites.isEmpty())
            assertTrue(rig.handedLaneKeys.all { k -> k.k.all { it == 0.toByte() } })
            assertEquals(0L, rig.drops(DropReason.GROUP_CALL_UNOPENED))
            assertEquals(0L, rig.drops(DropReason.GROUP_CALL_MALFORMED))
        }

    /**
     * The beacon's own gate and freshness come first: an invite from a departed member, a blocked one, or stamped more
     * than a minute from our clock never reaches the key lookup; and a build without the group walkie reads none.
     */
    @Test
    fun anInvitePassesTheBeaconsGateAndFreshnessFirst() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, _) = rig.walkieGroup(alice)
            var asked = 0
            rig.laneKeyOf = { _, _ ->
                asked++
                LaneKeyLookup.Newest(group.id, SESSION, TALK_KEY)
            }

            val held = rig.groupMap.getValue(group.id)
            rig.groupMap[group.id] =
                held.copy(
                    members = GroupMembersStore.encode(listOf(rig.self.nodeId)),
                    departed = GroupMembersStore.encode(listOf(alice.nodeId)),
                )
            rig.deliver(alice, laneInviteFrame(alice, group.id))
            rig.groupMap[group.id] = held
            rig.settings.block(alice.nodeId, null)
            rig.deliver(alice, laneInviteFrame(alice, group.id))
            rig.settings.blocked.value = emptySet()
            rig.deliver(alice, laneInviteFrame(alice, group.id, sentAt = rig.nowMs + GroupCallManager.FRESH_MS + 1))
            assertEquals(0, asked)
            assertEquals(2L, rig.drops(DropReason.GROUP_CALL_REFUSED))
            assertEquals(1L, rig.drops(DropReason.GROUP_WALKIE_STALE))
            assertTrue(rig.laneInvites.isEmpty())

            val off = Rig(backgroundScope, groupWalkie = false)
            val bob = party()
            val (bobGroup, _) = off.walkieGroup(bob)
            off.joinedWith(bob, bobGroup.id)
            off.deliver(bob, laneInviteFrame(bob, bobGroup.id))
            assertTrue(off.laneInvites.isEmpty())
            assertEquals(emptyMap<DropReason, Long>(), off.groupDrops())
        }

    /**
     * An invite that arrives before the sender's key is held, and opens once a beacon gives the joined session that key:
     * held, one per sender, and tried once more when the beacon's hook says it took a key. Tried once: the next beacon
     * finds nothing held. A held invite under a kid the arriving key did not make the newest is dropped.
     */
    @Test
    fun anInviteAheadOfItsKeyIsHeldAndOpensWhenTheKeyArrives() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            rig.laneKeyOf = { _, _ -> LaneKeyLookup.Unknown }

            rig.deliver(alice, laneInviteFrame(alice, group.id))
            assertTrue(rig.laneInvites.isEmpty())

            rig.joinedWith(alice, group.id)
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            assertEquals(listOf(listOf(alice.nodeId, group.id, SESSION, KID, "DIRECT-kn-abcdefgh")), rig.laneInvites)
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            assertEquals("tried once", 1, rig.laneInvites.size)

            // Held under a kid that stays unknown after the key arrives: dropped, not held again.
            rig.deliver(alice, laneInviteFrame(alice, group.id, kid = 0x0bad, sentAt = 9L))
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            rig.laneKeyOf = { _, _ -> LaneKeyLookup.Newest(group.id, SESSION, TALK_KEY) }
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            assertEquals(1, rig.laneInvites.size)
            assertEquals(emptyMap<DropReason, Long>(), rig.groupDrops())
        }

    /**
     * A lane invite that came off a spool (a cast, ADR 2026-12.f92p) is dropped and counted `GROUP_LANE_FROM_SPOOL` before
     * anything reads its kid: the call layer is never asked for a key, nothing is held for one, and the inbox records no
     * stamp, so the radio copy of an invite stamped the same is still taken. A phone out of range cannot join the Wi-Fi
     * Direct group an invite names.
     */
    @Test
    fun aLaneInviteOffASpoolIsDroppedBeforeItsKidIsHeldOrItsStampRecorded() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            val spool = ScopeSync.SPOOL_SOURCE_PREFIX + "https://relay.example"
            var asked = 0
            rig.laneKeyOf = { _, _ ->
                asked++
                LaneKeyLookup.Unknown
            }

            // Under a kid the call layer does not hold yet: a radio copy would be held for the key; the spool's is not.
            rig.deliver(alice, laneInviteFrame(alice, group.id), from = spool)
            assertEquals(0, asked)
            assertEquals(1L, rig.drops(DropReason.GROUP_LANE_FROM_SPOOL))
            rig.joinedWith(alice, group.id)
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            assertTrue("nothing was held to retry", rig.laneInvites.isEmpty())

            // Under the sender's newest key: still dropped, and its stamp leaves the inbox untouched.
            rig.deliver(alice, laneInviteFrame(alice, group.id, sentAt = 7L), from = spool)
            assertTrue(rig.laneInvites.isEmpty())
            assertTrue(rig.handedLaneKeys.isEmpty())
            assertEquals(2L, rig.drops(DropReason.GROUP_LANE_FROM_SPOOL))
            rig.deliver(alice, laneInviteFrame(alice, group.id, sentAt = 7L))
            assertEquals("the radio copy stamped the same is taken", 1, rig.laneInvites.size)
            assertEquals(0L, rig.drops(DropReason.GROUP_LANE_UNOPENED))
            assertEquals(0L, rig.drops(DropReason.GROUP_LANE_MALFORMED))
        }

    /**
     * A group-form HERE's cast flag (`GroupTalkKeyPayload.c`, ADR 2026-12.f92p) reaches the call layer as sealed: true as
     * true, false as false, and absent — every earlier build's HERE — as false. A LEAVE hands false whatever it carries.
     */
    @Test
    fun aGroupHeresCastFlagReachesTheCallLayerAndAbsentReadsAsFalse() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)

            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent(c = true))))
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent(c = false))))
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            val leave = talkKeyContent(k = ByteArray(0), ph = GroupTalkKeyPayload.PHASE_LEAVE, c = true)
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(leave)))

            assertEquals(4, rig.groupBeacons.size)
            assertEquals(listOf(true, false, false, false), rig.beaconCasts)
            for (reason in DropReason.entries.filter { it.name.startsWith("GROUP_") }) assertEquals("$reason", 0L, rig.drops(reason))
        }

    // --- the group walkie's pairwise HERE (ADR 2026-11.ry36's amendment of 2026-11-27) ---

    /** A ratchet group with [alice], an accepted contact with whom both ends hold a confirmed session; its thread accepted. */
    private suspend fun Rig.pairwiseGroup(alice: Party): Pair<GroupInfo, LinkAuthor> {
        val author = confirmedContact(alice)
        val group = seedRatchetGroup(alice)
        settings.accepted.value += group.id
        return group to author
    }

    private fun pairwiseHere(
        g: String?,
        sid: String = SESSION,
        k: ByteArray = TALK_KEY,
        ph: Int = GroupTalkKeyPayload.PHASE_HERE,
        c: Boolean? = null,
    ) = MessageContent(
        body = "",
        ctl = MessageContent.CTL_GROUP_TALK_KEY,
        gt = GroupTalkKeyPayload(sid = sid, kid = KID, k = k.copyOf(), ph = ph, g = g, c = c),
    )

    private fun Rig.ratchetDrops(): Long = DropReason.entries.filter { it.name.startsWith("RATCHET_") }.sumOf { drops(it) }

    /**
     * A HERE sealed to this phone alone on the DM ratchet, naming a group it holds inside the seal, reaches the call layer
     * exactly as a group HERE does, stamped with the frame's signed `sentAt` and attributed to its signed sender. It writes
     * no row, is never acked, and a copy of it again is a consumed index: a bare drop, counted as an unopened beacon and
     * never as a DM-ratchet failure, so no reset is asked for.
     */
    @Test
    fun aPairwiseHereNamingAHeldGroupReachesTheCallLayerAsAGroupHereDoes() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.pairwiseGroup(alice)
            val frame = author.pairwiseBeacon(pairwiseHere(group.id), sentAt = LINK_NOW - 5_000L)
            val originated = rig.originated.size

            rig.deliver(alice, frame)
            assertEquals(listOf(listOf(alice.nodeId, group.id, SESSION, GroupBeacon.HERE, KID)), rig.groupBeacons)
            assertEquals(listOf(LINK_NOW - 5_000L), rig.talkKeyStamps)
            assertEquals("a pairwise HERE hands no cast flag", listOf(false), rig.beaconCasts)
            assertArrayEquals(TALK_KEY, rig.heldTalkKeys.getValue(alice.nodeId to KID).k)
            for (reason in DropReason.entries.filter { it.name.startsWith("GROUP_") }) assertEquals("$reason", 0L, rig.drops(reason))

            rig.deliver(alice, frame)
            assertEquals("a copy again reaches nothing", 1, rig.groupBeacons.size)
            assertEquals(1L, rig.drops(DropReason.GROUP_CALL_UNOPENED))
            assertEquals(0L, rig.ratchetDrops())
            assertTrue(rig.msgMap.values.none { it.conversationId == group.id || it.id == frame.id })
            assertEquals("nothing was sent: no ack, no reset", originated, rig.originated.size)
        }

    /**
     * The pairwise HERE carries no cast flag (ADR 2026-12.f92p): one whose seal sets `c` anyway reaches the call layer as
     * false, so only a group-form HERE can say a member holds a cast ticket.
     */
    @Test
    fun aPairwiseHereThatSetsACastFlagHandsFalse() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.pairwiseGroup(alice)

            rig.deliver(alice, author.pairwiseBeacon(pairwiseHere(group.id, c = true), sentAt = LINK_NOW - 5_000L))
            assertEquals(listOf(listOf(alice.nodeId, group.id, SESSION, GroupBeacon.HERE, KID)), rig.groupBeacons)
            assertEquals(listOf(false), rig.beaconCasts)
        }

    /**
     * A pairwise HERE that fails to open — three of them, under three ids, the reset heuristic's count — is a bare drop
     * every time: counted as an unopened beacon, never as a DM-ratchet failure, never a reset or a key request. One with an
     * init or the reset flag in its header is refused before the open: a sender seals one only under a confirmed session.
     */
    @Test
    fun aPairwiseHereThatFailsToOpenIsABareDropAndNeverResetEvidence() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.pairwiseGroup(alice)
            val originated = rig.originated.size
            repeat(3) {
                val tampered =
                    author.pairwiseBeacon(pairwiseHere(group.id)) { enc ->
                        EncEnvelope(enc.v, enc.nonce, enc.ct.copyOf().also { it[0] = (it[0] + 1).toByte() }, enc.keys, enc.r)
                    }
                rig.deliver(alice, tampered)
            }
            val flagged =
                author.pairwiseBeacon(pairwiseHere(group.id)) { enc ->
                    val r = checkNotNull(enc.r)
                    EncEnvelope(enc.v, enc.nonce, enc.ct, enc.keys, RatchetHeader(r.se, r.ek, r.pe, r.n, r.init, RatchetHeader.FLAG_RESET))
                }
            rig.deliver(alice, flagged)

            assertTrue(rig.groupBeacons.isEmpty())
            assertEquals(4L, rig.drops(DropReason.GROUP_CALL_UNOPENED))
            assertEquals(0L, rig.ratchetDrops())
            assertEquals("no reset, no key request", originated, rig.originated.size)
            // The session stands: the next one opens.
            rig.deliver(alice, author.pairwiseBeacon(pairwiseHere(group.id)))
            assertEquals(1, rig.groupBeacons.size)
        }

    /**
     * A pairwise HERE from a sender this phone blocked, or one it never accepted, is refused before it opens, as a DM
     * walkie chunk is (the crypto review of 2026-12-01): counted [DropReason.GROUP_CALL_REFUSED] and never committed, so the
     * very same frame still opens once the sender is accepted and unblocked. Nobody the user blocked moves its ratchet.
     */
    @Test
    fun aPairwiseHereFromABlockedOrUnacceptedSenderIsRefusedBeforeItOpens() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.pairwiseGroup(alice)
            val frame = author.pairwiseBeacon(pairwiseHere(group.id))

            rig.settings.blocked.value = setOf(alice.nodeId)
            rig.deliver(alice, frame)
            rig.settings.blocked.value = emptySet()
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = false)
            rig.deliver(alice, frame)
            assertTrue(rig.groupBeacons.isEmpty())
            assertEquals(2L, rig.drops(DropReason.GROUP_CALL_REFUSED))
            assertEquals(0L, rig.drops(DropReason.GROUP_CALL_UNOPENED))

            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = true)
            rig.deliver(alice, frame)
            assertEquals("its index was never consumed", 1, rig.groupBeacons.size)
        }

    /**
     * Refused before any open, uncounted unless it claims a minute this phone can check: one addressed to another, one
     * that came over a direct link or a spool (a sender sends one on its radios alone), one with a group in its envelope,
     * and one stamped past the freshness minute ([DropReason.GROUP_WALKIE_STALE]).
     */
    @Test
    fun aPairwiseHereIsRefusedBeforeItOpensOffTheRadiosOrPastTheMinute() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.pairwiseGroup(alice)
            val content = pairwiseHere(group.id)

            rig.deliver(alice, author.pairwiseBeacon(content, recipientId = party().nodeId))
            rig.deliver(alice, author.pairwiseBeacon(content), kind = TransportKind.DirectLink)
            rig.deliver(alice, author.pairwiseBeacon(content), from = linkSpool)
            rig.deliver(
                alice,
                author.pairwiseBeacon(content, group = GroupInfo(id = group.id, members = emptyList(), createdBy = alice.nodeId)),
            )
            rig.deliver(alice, author.pairwiseBeacon(content, sentAt = LINK_NOW - GroupCallManager.FRESH_MS - 1))

            assertTrue(rig.groupBeacons.isEmpty())
            assertEquals(1L, rig.drops(DropReason.GROUP_WALKIE_STALE))
            for (reason in DropReason.entries.filter { it.name.startsWith("GROUP_CALL_") }) assertEquals("$reason", 0L, rig.drops(reason))
            assertEquals(0L, rig.ratchetDrops())
        }

    /**
     * After the open, the beacon's own rules: a talk key naming no group, a group id in another spelling, a group this
     * phone does not hold (never created from it) or has left are dropped uncounted; a leave or a short key is malformed;
     * a departed, blocked or unaccepted sender, or a thread still in requests, is refused by this phone's own roster. Each
     * spent its chain step, and the well-shaped one after them opens.
     */
    @Test
    fun aPairwiseHereIsHeldToTheGroupBeaconsShapeAndGate() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.pairwiseGroup(alice)

            suspend fun send(content: MessageContent) = rig.deliver(alice, author.pairwiseBeacon(content))

            send(pairwiseHere(null))
            send(pairwiseHere(group.id.uppercase()))
            val unknown = Conversations.groupIdFor(listOf(rig.self.nodeId, alice.nodeId, party().nodeId))
            send(pairwiseHere(unknown))
            assertNull("a pairwise here made a group", rig.groupMap[unknown])
            rig.groupMap[group.id] = rig.groupMap.getValue(group.id).copy(left = true)
            send(pairwiseHere(group.id))
            rig.groupMap[group.id] = rig.groupMap.getValue(group.id).copy(left = false)
            assertEquals(0L, rig.drops(DropReason.GROUP_CALL_REFUSED) + rig.drops(DropReason.GROUP_CALL_MALFORMED))

            send(pairwiseHere(group.id, k = ByteArray(0), ph = GroupTalkKeyPayload.PHASE_LEAVE))
            send(pairwiseHere(group.id, k = ByteArray(31)))
            send(pairwiseHere(group.id, sid = "gw-${group.id.take(4)}"))
            assertEquals(3L, rig.drops(DropReason.GROUP_CALL_MALFORMED))

            val held = rig.groupMap.getValue(group.id)
            rig.groupMap[group.id] =
                held.copy(
                    members = GroupMembersStore.encode(listOf(rig.self.nodeId)),
                    departed = GroupMembersStore.encode(listOf(alice.nodeId)),
                )
            send(pairwiseHere(group.id))
            rig.groupMap[group.id] = held
            rig.settings.block(alice.nodeId, null)
            send(pairwiseHere(group.id))
            rig.settings.blocked.value = emptySet()
            rig.settings.accepted.value -= group.id
            send(pairwiseHere(group.id))
            rig.settings.accepted.value += group.id
            assertEquals(3L, rig.drops(DropReason.GROUP_CALL_REFUSED))

            assertTrue(rig.groupBeacons.isEmpty())
            assertEquals(0L, rig.drops(DropReason.GROUP_CALL_UNOPENED) + rig.ratchetDrops())
            send(pairwiseHere(group.id))
            assertEquals(listOf(listOf(alice.nodeId, group.id, SESSION, GroupBeacon.HERE, KID)), rig.groupBeacons)
        }

    /** One meaning per form: a group-sealed beacon that names a group inside its seal is malformed and goes nowhere. */
    @Test
    fun aGroupSealedBeaconNamingAGroupInsideItsSealIsMalformed() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(pairwiseHere(group.id))))
            assertTrue(rig.groupBeacons.isEmpty())
            assertEquals(1L, rig.drops(DropReason.GROUP_CALL_MALFORMED))
            rig.deliver(alice, beacon(alice, group.id, author.sealBeacon(talkKeyContent())))
            assertEquals(1, rig.groupBeacons.size)
        }

    /** A relay hands on no walkie frame stamped past the freshness minute, either way, however well it is signed. */
    @Test
    fun aStaleWalkieFrameIsNeverVerifiedForRelay() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val (group, author) = rig.walkieGroup(alice)
            val now = rig.nowMs
            for (sentAt in listOf(now - GroupCallManager.FRESH_MS, now + GroupCallManager.FRESH_MS)) {
                val here = beacon(alice, group.id, author.sealBeacon(talkKeyContent()), sentAt = sentAt)
                assertTrue(rig.pipeline.verifiesOneHop(alice.sign(here), here))
            }
            for (sentAt in listOf(
                now - GroupCallManager.FRESH_MS - 1,
                now + GroupCallManager.FRESH_MS + 1,
                Long.MIN_VALUE,
                Long.MAX_VALUE,
            )) {
                val here = beacon(alice, group.id, author.sealBeacon(talkKeyContent()), sentAt = sentAt)
                assertFalse("stamped $sentAt", rig.pipeline.verifiesOneHop(alice.sign(here), here))
                val chunk = chunkFrame(alice, sentAt = sentAt)
                assertFalse("stamped $sentAt", rig.pipeline.verifiesOneHop(alice.sign(chunk), chunk))
            }
        }

    /**
     * A member's own signed rejoin cues the walkie once it commits, saying whether it was inside the rejoin-rekey floor; a
     * third party's roster that still lists a departed member re-adds nobody and cues nothing.
     */
    @Test
    fun aMembersOwnRejoinCuesTheWalkieAndAThirdPartysRosterNever() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            val group = rig.seedRatchetGroup(alice, bob)
            rig.depart(group, alice, leftAt = 10L)

            rig.deliver(bob, rig.groupUpdate(bob, group, sentAt = 20L))
            assertEquals(setOf(alice.nodeId), rig.departed(group.id))
            assertTrue(rig.groupRejoins.isEmpty())

            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = 30L))
            rig.depart(group, alice, leftAt = 40L)
            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = 50L))
            assertEquals(listOf(Triple(group.id, alice.nodeId, false), Triple(group.id, alice.nodeId, true)), rig.groupRejoins)
        }

    // --- direct-link signals (ADR 2026-10.a5yj): cast-only, signed, sealed on a confirmed session ---

    private val linkSpool = ScopeSync.SPOOL_SOURCE_PREFIX + "wss://spool.test/spool/v1"

    private fun linkOffer(k: Byte = 2) =
        LinkSignal(
            ph = LinkSignal.PHASE_OFFER,
            id = ByteArray(LinkSignal.ID_BYTES) { 1 },
            k = ByteArray(LinkSignal.KEY_BYTES) { k },
            c = listOf(LinkCand(ByteArray(16) { 0x20 }, 40_000, 0)),
            nt = LinkSignal.NET_CELLULAR,
        )

    /**
     * A contact's phone as a link sender is: the session layer over its own database, holding a session with the rig that
     * it has heard back on, so its seals carry no init — what `MeshManager.linkSignalFrame` seals under `confirmedOnly`.
     */
    private inner class LinkAuthor(
        val party: Party,
        private val rig: Rig,
    ) {
        private val db =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val sessions =
            RatchetSessions(
                store = RatchetRepository(db.ratchetDao(), clock = { LINK_NOW }),
                dhIdentityPriv = { party.dhPriv },
                spkPrivFor = { null },
            )

        /** The author's first-contact DM to the rig, then the rig's sealed answer, opened here: both ends confirmed. */
        suspend fun meet() {
            val to = rig.self.nodeId
            val helloAt = LINK_NOW - 60_000L
            val aad = MessageCrypto.header("hello-${party.nodeId.take(4)}", party.nodeId, helloAt, to)
            val prekey = RatchetEngine.PeerPrekey(id = SPK_ID, pub = rig.selfSpk.pub)
            val body = MessageContent(body = "hello").encode()
            val hello = checkNotNull(sessions.sealDm(to, rig.self.bundle.dhPublicKey(), prekey, body, aad, helloAt))
            rig.deliver(party, dmFrame("hello-${party.nodeId.take(4)}", helloAt, hello))
            assertTrue("the rig's session must be confirmed", checkNotNull(rig.ratchetStore.session(party.nodeId)).confirmed)

            val replyAad = MessageCrypto.header("reply", to, LINK_NOW, party.nodeId)
            val reply =
                checkNotNull(rig.ratchet.sealDm(party.nodeId, party.bundle.dhPublicKey(), null, "hi".toByteArray(), replyAad, LINK_NOW))
            val r = checkNotNull(reply.r)
            val rigIk = rig.self.bundle.dhPublicKey()
            val peek = sessions.peekOpen(party.nodeId, to, rigIk, r, reply.nonce, reply.ct, replyAad, LINK_NOW)
            assertTrue("the author opens the rig's answer: $peek", peek is RatchetEngine.OpenOutcome.Opened)
            assertTrue(sessions.commitOpen(party.nodeId, to, rigIk, r, reply.nonce, reply.ct, replyAad, LINK_NOW) {})
            assertTrue("the author's session must be confirmed", checkNotNull(sessions.sessionFor(to)).confirmed)
        }

        /** A `link` frame sealed under the confirmed session: [plaintext] is [signal]'s CBOR unless a test hands other bytes. */
        suspend fun link(
            id: String,
            signal: LinkSignal,
            sentAt: Long,
            plaintext: ByteArray = WireCodec.encodePayload(signal),
        ): RelayEnvelope {
            val to = rig.self.nodeId
            val aad = MessageCrypto.header(id, party.nodeId, sentAt, to)
            val prekey = RatchetEngine.PeerPrekey(id = SPK_ID, pub = rig.selfSpk.pub)
            val sealed =
                checkNotNull(sessions.sealDm(to, rig.self.bundle.dhPublicKey(), prekey, plaintext, aad, sentAt, confirmedOnly = true))
            val header = checkNotNull(sealed.r)
            check(header.init == null && header.flags == 0) { "a confirmed sender's seal carries no init and no flag" }
            return RelayEnvelope(
                type = FrameType.LINK,
                id = id,
                senderId = party.nodeId,
                sentAt = sentAt,
                recipientId = to,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed)),
            )
        }

        /**
         * A `gcall` sealed to the rig alone under the confirmed session, its payload [content] in the named form: what
         * `MeshManager.sendGroupTalkKeyTo` sends. [mutate] tampers with the envelope after the seal.
         */
        suspend fun pairwiseBeacon(
            content: MessageContent,
            id: String = FrameId.new(),
            sentAt: Long = LINK_NOW,
            recipientId: String = rig.self.nodeId,
            group: GroupInfo? = null,
            mutate: (EncEnvelope) -> EncEnvelope = { it },
        ): RelayEnvelope {
            val to = rig.self.nodeId
            val aad = MessageCrypto.header(id, party.nodeId, sentAt, to)
            val prekey = RatchetEngine.PeerPrekey(id = SPK_ID, pub = rig.selfSpk.pub)
            val sealed =
                checkNotNull(
                    sessions.sealDm(to, rig.self.bundle.dhPublicKey(), prekey, content.encode(), aad, sentAt, confirmedOnly = true),
                )
            check(sealed.v == EncEnvelope.VERSION_RATCHET && checkNotNull(sealed.r).init == null)
            return RelayEnvelope(
                type = FrameType.GROUP_CALL,
                id = id,
                senderId = party.nodeId,
                sentAt = sentAt,
                recipientId = recipientId,
                group = group,
                payload = WireCodec.encodePayload(ChatContent(enc = mutate(sealed))),
            )
        }

        private fun dmFrame(
            id: String,
            sentAt: Long,
            enc: EncEnvelope,
        ) = RelayEnvelope(
            type = FrameType.CHAT,
            id = id,
            senderId = party.nodeId,
            sentAt = sentAt,
            recipientId = rig.self.nodeId,
            payload = WireCodec.encodePayload(ChatContent(enc = enc)),
        )
    }

    /** [peer] as an accepted contact this rig and [peer]'s phone each hold a confirmed session with, and [peer]'s phone. */
    private suspend fun Rig.confirmedContact(peer: Party): LinkAuthor {
        nowMs = LINK_NOW
        pinRatchetCapable(peer, RatchetCrypto.generateKeyPair().pub)
        peerMap[peer.nodeId] = peerMap.getValue(peer.nodeId).copy(verified = true)
        return LinkAuthor(peer, this).also { it.meet() }
    }

    @Test
    fun aCastLinkOfferFromAConfirmedContactReachesTheLinkLayer() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val author = rig.confirmedContact(alice)

            rig.deliver(alice, author.link("l-1", linkOffer(), sentAt = LINK_NOW - 30_000L), from = linkSpool)

            val (sender, signal, sentAt) = rig.linkSignals.single()
            assertEquals(alice.nodeId, sender)
            assertEquals(LinkSignal.PHASE_OFFER, signal.ph)
            assertArrayEquals(ByteArray(LinkSignal.KEY_BYTES) { 2 }, signal.k)
            assertEquals(LINK_NOW - 30_000L, sentAt)
            assertFalse("a link signal is never a message", rig.msgMap.containsKey("l-1"))
            assertFalse("and never custodied", rig.forwardStore.has("l-1"))
        }

    /**
     * The radio lane (L-2-8): a signal its author hands us on their own proven Bluetooth or Wi-Fi Aware link, point to
     * point, reaches the link layer marked as such. Every other way off a spool is refused unopened — off a link (a
     * side-channel page, a fast frame), an unproven link, a hop that is not the author, a flooded or relayable wrapper,
     * LoRa or a contact's direct link — leaving a hole in the sender's chain that the next good signal opens past.
     */
    @Test
    fun aLinkSignalReachesTheLinkLayerFromASpoolOrItsAuthorsOwnProvenRadioLinkAlone() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            val author = rig.confirmedContact(alice)

            rig.deliverOnLink(alice, author.link("l-off-link", linkOffer(), sentAt = LINK_NOW), TransportKind.WifiAware, onLink = false)
            rig.deliverOnLink(alice, author.link("l-unproven", linkOffer(), sentAt = LINK_NOW), TransportKind.Bluetooth, proven = false)
            val handedOn = author.link("l-hop", linkOffer(), sentAt = LINK_NOW)
            rig.deliverOnLink(alice, handedOn, TransportKind.Bluetooth, from = carol.nodeId)
            rig.deliverOnLink(alice, author.link("l-flood", linkOffer(), sentAt = LINK_NOW), TransportKind.Bluetooth, ttl = 3, relay = true)
            rig.deliverOnLink(alice, author.link("l-ttl", linkOffer(), sentAt = LINK_NOW), TransportKind.Bluetooth, ttl = 1)
            rig.deliverOnLink(alice, author.link("l-lora", linkOffer(), sentAt = LINK_NOW), TransportKind.LoRa)
            rig.deliverOnLink(alice, author.link("l-direct", linkOffer(), sentAt = LINK_NOW), TransportKind.DirectLink)
            assertTrue(rig.linkSignals.isEmpty())
            val openFailures = rig.drops(DropReason.RATCHET_AEAD_FAIL) + rig.drops(DropReason.RATCHET_NO_SESSION)
            assertEquals("each was refused unopened", 0L, openFailures)

            rig.deliverOnLink(alice, author.link("l-wifi", linkOffer(k = 4), sentAt = LINK_NOW), TransportKind.WifiAware)
            rig.deliverOnLink(alice, author.link("l-bt", linkOffer(k = 5), sentAt = LINK_NOW), TransportKind.Bluetooth)
            rig.deliver(alice, author.link("l-spool", linkOffer(k = 6), sentAt = LINK_NOW), from = linkSpool)
            assertEquals(listOf(4, 5, 6), rig.linkSignals.map { (_, signal, _) -> signal.k.first().toInt() })
            assertEquals("the radio's two, then the spool's", listOf(true, true, false), rig.linkViaRadio)
        }

    /**
     * Every refusal ahead of the hand-off on the spool's lane: an unsigned copy (the unsigned door is `talk`'s alone), an
     * OFFER stamped outside the skew bound either way, and a plaintext that is not a signal. The unsigned one is dropped
     * unopened, so the sender's chain has a hole there — and the well-formed signal after them still opens.
     */
    @Test
    fun aLinkSignalUnsignedStaleOrMalformedNeverReachesTheLinkLayer() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val author = rig.confirmedContact(alice)

            val unsigned = author.link("l-unsigned", linkOffer(), sentAt = LINK_NOW)
            rig.pipeline.onDeliver(
                WireEnvelope(ttl = 0, relay = false, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(unsigned)),
                unsigned,
                linkSpool,
            )
            assertEquals(1L, rig.drops(DropReason.UNSIGNED_REFUSED))
            val skew = Protocol.MAX_FUTURE_SKEW_MS
            rig.deliver(alice, author.link("l-old", linkOffer(), sentAt = LINK_NOW - skew - 1), from = linkSpool)
            rig.deliver(alice, author.link("l-ahead", linkOffer(), sentAt = LINK_NOW + skew + 1), from = linkSpool)
            // Counted, so a pair kept dark by a drifted clock shows apart from one with no UDP path.
            assertEquals(2L, rig.drops(DropReason.LINK_STALE))
            val decodeDrops = rig.drops(DropReason.PAYLOAD_DECODE_FAILED)
            rig.deliver(alice, author.link("l-junk", linkOffer(), sentAt = LINK_NOW, plaintext = byteArrayOf(1, 2, 3)), from = linkSpool)
            assertEquals(decodeDrops + 1, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
            val shortId = LinkSignal(ph = LinkSignal.PHASE_ANSWER, id = ByteArray(15), k = ByteArray(LinkSignal.KEY_BYTES))
            rig.deliver(alice, author.link("l-short", shortId, sentAt = LINK_NOW), from = linkSpool)
            assertTrue(rig.linkSignals.isEmpty())

            rig.deliver(alice, author.link("l-good", linkOffer(k = 9), sentAt = LINK_NOW), from = linkSpool)
            val (_, signal, _) = rig.linkSignals.single()
            assertArrayEquals(ByteArray(LinkSignal.KEY_BYTES) { 9 }, signal.k)

            // An ANSWER is judged by its link id against the offerer's own attempt (L-2-4), never by its stamp.
            val staleAnswer =
                LinkSignal(ph = LinkSignal.PHASE_ANSWER, id = ByteArray(LinkSignal.ID_BYTES), k = ByteArray(LinkSignal.KEY_BYTES))
            rig.deliver(alice, author.link("l-answer", staleAnswer, sentAt = LINK_NOW - skew - 1), from = linkSpool)
            val (_, answer, _) = rig.linkSignals.last()
            assertEquals(LinkSignal.PHASE_ANSWER, answer.ph)
        }

    /** Who may: an accepted, unblocked sender, over a session confirmed on this side, in a build that wires links. */
    @Test
    fun aLinkSignalFromAStrangerABlockedContactOrOverAnUnconfirmedSessionIsDroppedUnopened() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val author = rig.confirmedContact(alice)

            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = false)
            rig.deliver(alice, author.link("l-stranger", linkOffer(), sentAt = LINK_NOW), from = linkSpool)
            rig.peerMap[alice.nodeId] = rig.peerMap.getValue(alice.nodeId).copy(verified = true)
            rig.settings.blocked.value = setOf(alice.nodeId)
            rig.deliver(alice, author.link("l-blocked", linkOffer(), sentAt = LINK_NOW), from = linkSpool)
            rig.settings.blocked.value = emptySet()
            assertTrue(rig.linkSignals.isEmpty())

            // Our own reset, unanswered: the session is no longer confirmed, so nothing is opened, nothing fails and
            // nothing counts toward a second reset.
            val resets = rig.resetsSent()
            assertNull(rig.pipeline.sendSessionReset(alice.nodeId, rig.self.nodeId, LINK_NOW))
            assertFalse(checkNotNull(rig.ratchetStore.session(alice.nodeId)).confirmed)
            rig.deliver(alice, author.link("l-pending", linkOffer(), sentAt = LINK_NOW), from = linkSpool)
            assertTrue(rig.linkSignals.isEmpty())
            assertEquals(0L, rig.drops(DropReason.RATCHET_AEAD_FAIL) + rig.drops(DropReason.RATCHET_NO_SESSION))
            assertEquals(resets + 1, rig.resetsSent())

            // And a build without links opens none, however good the frame.
            val unwired = Rig(backgroundScope, linksWired = false)
            val bob = party()
            val bobAuthor = unwired.confirmedContact(bob)
            unwired.deliver(bob, bobAuthor.link("l-unwired", linkOffer(), sentAt = LINK_NOW), from = linkSpool)
            assertTrue(unwired.linkSignals.isEmpty())
        }

    /**
     * A signal that fails to open is never reset evidence, though the spool's copy is signed: a reset racing an OFFER
     * leaves it unreadable as a matter of course, and must not buy the pair a second reset. The same unreadable frames as
     * `chat` are the control: they do.
     */
    @Test
    fun aLinkSignalThatFailsToOpenIsNeverResetEvidence() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val author = rig.confirmedContact(alice)
            val before = rig.resetsSent()

            suspend fun tampered(
                id: String,
                type: String,
            ): RelayEnvelope {
                val frame = author.link(id, linkOffer(), sentAt = LINK_NOW)
                val chat = checkNotNull(WireCodec.decodePayload<ChatContent>(frame.payload))
                val enc = checkNotNull(chat.enc)
                val ct = enc.ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
                val broken = EncEnvelope(v = enc.v, nonce = enc.nonce, ct = ct, keys = enc.keys, r = enc.r)
                return RelayEnvelope(
                    type = type,
                    id = id,
                    senderId = frame.senderId,
                    sentAt = frame.sentAt,
                    recipientId = frame.recipientId,
                    payload = WireCodec.encodePayload(ChatContent(enc = broken)),
                )
            }

            repeat(RatchetSessions.RESET_DISTINCT_FRAMES) { i ->
                rig.deliver(alice, tampered("l-bad-$i", FrameType.LINK), from = linkSpool)
            }
            assertEquals(RatchetSessions.RESET_DISTINCT_FRAMES.toLong(), rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals("a link signal that fails to open is not reset evidence", before, rig.resetsSent())
            assertTrue(rig.linkSignals.isEmpty())

            repeat(RatchetSessions.RESET_DISTINCT_FRAMES) { i -> rig.deliver(alice, tampered("c-bad-$i", FrameType.CHAT)) }
            assertEquals("the same frames as chat do prove the session broken", before + 1, rig.resetsSent())
        }

    /**
     * A sender under `confirmedOnly` never seals an init or a reset flag into a signal, so a signed cast `link` whose
     * header carries either is refused before the open as `RATCHET_BAD_HEADER`: it can neither race nor replace the
     * session, nor count toward a reset. The init case is a first-contact author's frame; the flag is set on a confirmed
     * sender's header, which no open reaches.
     */
    @Test
    fun aLinkSignalWhoseHeaderCarriesAnInitOrTheResetFlagIsDroppedUnopened() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val author = rig.confirmedContact(alice)
            val root = checkNotNull(rig.ratchetStore.session(alice.nodeId)).root.copyOf()
            val resets = rig.resetsSent()
            val badHeaders = rig.drops(DropReason.RATCHET_BAD_HEADER)

            // Another session's opening frame: an init a fresh initiator still attaches.
            val initiator = V2Author(alice, rig, at = LINK_NOW)
            rig.deliver(alice, initiator.link("l-init", linkOffer(), sentAt = LINK_NOW), from = linkSpool)

            val good = author.link("l-flagged", linkOffer(), sentAt = LINK_NOW)
            val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(good.payload)?.enc)
            val h = checkNotNull(enc.r)
            val flagged = RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n, init = h.init, flags = RatchetHeader.FLAG_RESET)
            val payload = ChatContent(enc = EncEnvelope(v = enc.v, nonce = enc.nonce, ct = enc.ct, keys = enc.keys, r = flagged))
            rig.deliver(
                alice,
                RelayEnvelope(
                    type = FrameType.LINK,
                    id = good.id,
                    senderId = good.senderId,
                    sentAt = good.sentAt,
                    recipientId = good.recipientId,
                    payload = WireCodec.encodePayload(payload),
                ),
                from = linkSpool,
            )

            assertEquals(badHeaders + 2, rig.drops(DropReason.RATCHET_BAD_HEADER))
            assertTrue(rig.linkSignals.isEmpty())
            val openFailures = rig.drops(DropReason.RATCHET_AEAD_FAIL) + rig.drops(DropReason.RATCHET_NO_SESSION)
            assertEquals("nothing opened, so nothing failed", 0L, openFailures)
            assertEquals("no reset requested", resets, rig.resetsSent())
            val session = checkNotNull(rig.ratchetStore.session(alice.nodeId))
            assertTrue("the session was neither raced nor replaced", session.confirmed && session.root.contentEquals(root))

            // The confirmed sender's next signal still opens past the hole the refused one left.
            rig.deliver(alice, author.link("l-after", linkOffer(k = 7), sentAt = LINK_NOW), from = linkSpool)
            val (_, after, _) = rig.linkSignals.single()
            assertArrayEquals(ByteArray(LinkSignal.KEY_BYTES) { 7 }, after.k)
        }

    @Test
    fun anInboundResetReplacesTheSessionAndTriggersTheUnackedReseal() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.deliver(alice, V2Author(alice, rig, at = 5L).dm("pre-wipe", "before"))
            assertEquals(5L, rig.ratchetStore.session(alice.nodeId)?.establishedAt)

            // Alice wipes and re-initiates: a fresh engine with a later establishment clock sends the
            // reset control frame (what maybeRequestReset's counterpart produces on her side).
            val reborn = V2Author(alice, rig, at = 60_000L)
            rig.deliver(alice, reborn.dm("reset-1", "", ctl = MessageContent.CTL_SESSION_RESET))

            assertEquals(60_000L, rig.ratchetStore.session(alice.nodeId)?.establishedAt)
            assertEquals(listOf(alice.nodeId), rig.resealed)
            assertFalse("a control frame is never persisted", rig.msgMap.containsKey("reset-1"))
            assertEquals("the establishment and the replacement each moved the root", listOf(alice.nodeId, alice.nodeId), rig.rootChanges)
            val ackedIds =
                rig.originated
                    .filter { it.type == FrameType.RECEIPT }
                    .mapNotNull { WireCodec.decodePayload<ReceiptContent>(it.payload)?.ackId }
            assertFalse("a control frame is never acked (the pre-wipe DM's ack is fine)", "reset-1" in ackedIds)
        }

    /**
     * The other writer of the root (ADR 2026-09.dcah): a reset request WE send replaces a confirmed session
     * with an unconfirmed one, and `exportedRoots` moves the peer to the reset's view — the new root beside the
     * replaced one, which carries the reset (ADR 2026-10.j67x) — a change to report. A reset toward a peer we
     * hold no session with mints an unconfirmed session out of nothing, which the table never saw: nothing to
     * report.
     */
    @Test
    fun ourOwnResetRequestMovesAConfirmedPeerToTheResetsScopeView() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.pinRatchetCapable(carol, RatchetCrypto.generateKeyPair().pub)
            rig.deliver(alice, V2Author(alice, rig, at = 5L).dm("est", "hello"))
            assertEquals(listOf(alice.nodeId), rig.rootChanges)

            assertNull(rig.pipeline.sendSessionReset(alice.nodeId, rig.self.nodeId, rig.nowMs))
            assertFalse(checkNotNull(rig.ratchetStore.session(alice.nodeId)).confirmed)
            assertEquals(listOf(alice.nodeId, alice.nodeId), rig.rootChanges)
            assertNotNull(
                "the peer stays on the table, carrying the reset",
                rig.ratchet
                    .exportedRoots()
                    .single()
                    .pendingResetInit,
            )

            assertNull(rig.pipeline.sendSessionReset(carol.nodeId, rig.self.nodeId, rig.nowMs))
            assertEquals("an initiation from nothing was never on the table", 2, rig.rootChanges.size)
        }

    @Test
    fun aSecondReplacementInsideTheRateLimitWindowIsInert() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.deliver(alice, V2Author(alice, rig, at = 5L).dm("est", "hello"))
            rig.deliver(alice, V2Author(alice, rig, at = 60_000L).dm("r1", "", ctl = MessageContent.CTL_SESSION_RESET))
            assertEquals(60_000L, rig.ratchetStore.session(alice.nodeId)?.establishedAt)

            // A third session claim right away: the replacement gate holds the previous session.
            rig.deliver(alice, V2Author(alice, rig, at = 120_000L).dm("r2", "", ctl = MessageContent.CTL_SESSION_RESET))

            assertEquals(60_000L, rig.ratchetStore.session(alice.nodeId)?.establishedAt)
            assertEquals(listOf(alice.nodeId), rig.resealed)
            assertEquals("a refused replacement moves no root", 2, rig.rootChanges.size)
        }

    /**
     * The receiving half of ADR 2026-09.qerd: a peer that already opened a session with us — a restored phone
     * whose group post went out first — seals its reset under that session instead of minting a second root we
     * would refuse. The frame opens as the same session, and the recovery still runs.
     */
    @Test
    fun aResetMarkerUnderTheSessionWeAlreadyHoldStillReSealsAndFlushes() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val restored = V2Author(alice, rig, at = 5L)
            rig.deliver(alice, restored.dm("seed", "hello"))
            val root = checkNotNull(rig.ratchetStore.session(alice.nodeId)).root

            rig.deliver(
                alice,
                restored.dm("mark", "", ctl = MessageContent.CTL_SESSION_RESET) { h ->
                    RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n, init = h.init, flags = RatchetHeader.FLAG_RESET)
                },
            )

            assertEquals(listOf(alice.nodeId), rig.resealed)
            assertEquals(listOf(alice.nodeId to true), rig.groupKeysFlushed)
            assertArrayEquals("the same session", root, checkNotNull(rig.ratchetStore.session(alice.nodeId)).root)
            assertEquals("only the establishment moved a root", listOf(alice.nodeId), rig.rootChanges)
        }

    @Test
    fun aResetTheRatchetDeclinesOriginatesNothingAndSaysWhy() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            assertNull(rig.pipeline.sendSessionReset(alice.nodeId, rig.self.nodeId, rig.nowMs))
            val sent = rig.originated.size

            assertNotNull("our reset is still on its way", rig.pipeline.sendSessionReset(alice.nodeId, rig.self.nodeId, rig.nowMs))
            assertNotNull(
                "a restore finds the reset already sent",
                rig.pipeline.sendSessionReset(alice.nodeId, rig.self.nodeId, rig.nowMs, RatchetSessions.ResetCause.AFTER_WIPE),
            )
            assertEquals(sent, rig.originated.size)
        }

    // --- post-quantum keys (ADR 2026-11.d97g, the pqxdh contract §4 and §8) ---

    /** A party's post-quantum keys for a test: a random ML-DSA-87 seed ξ and ML-KEM-1024 seed. */
    private class PqParty(
        val xi: ByteArray = ByteArray(PqCrypto.MLDSA_SEED_BYTES).also { java.security.SecureRandom().nextBytes(it) },
        kemSeed: ByteArray = PqCrypto.mlKemNewSeed(),
    ) {
        val idkPub: ByteArray = PqCrypto.mlDsaPublicKey(xi)
        val kemPub: ByteArray = PqCrypto.mlKemPublicKey(kemSeed)
    }

    /**
     * [author]'s `pqkeys` frame at [version] carrying [keys], signed as a publisher signs it: `kem.sig` by the Ed25519
     * identity, `idk.sig` by ML-DSA over the bytes built from [author]'s node id and bundle. [kemPub] / [signedVersion] /
     * [kemSig] / [idkSig] override one part to break one step.
     */
    @Suppress("LongParameterList") // one override per step a test breaks
    private fun pqKeysFrame(
        author: Party,
        keys: PqParty,
        version: Long,
        kemId: Int = 1,
        kemPub: ByteArray = keys.kemPub,
        signedVersion: Long = version,
        kemSig: ByteArray? = null,
        idkSig: ByteArray? = null,
        id: String = FrameId.new(),
        // The `kem.pub` the frame carries, when it is not the one signed (a short key: nothing can sign over it).
        wireKemPub: ByteArray = kemPub,
    ): RelayEnvelope {
        val signedBytes =
            RatchetCrypto.pqkeysSigningBytes(
                author.nodeId,
                author.bundle.sigPublicKey(),
                author.bundle.dhPublicKey(),
                signedVersion,
                kemId,
                kemPub,
            )
        val content =
            PqKeysContent(
                version = version,
                kem = PqPrekey(kemId, wireKemPub, kemSig ?: author.crypto.signRaw(RatchetCrypto.pqspkSigningBytes(kemId, kemPub))),
                idk = PqIdentity(keys.idkPub, idkSig ?: PqCrypto.mlDsaSign(keys.xi, signedBytes)),
            )
        return RelayEnvelope(
            type = FrameType.PQKEYS,
            id = id,
            senderId = author.nodeId,
            sentAt = version,
            payload = WireCodec.encodePayload(content),
        )
    }

    @Test
    fun aPqkeysFramePinsItsSenderAndANewerOneReplacesThePrekeyButNeverThePin() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pin(alice)
            rig.pqKept += alice.nodeId
            val keys = PqParty()
            rig.nowMs = 10_000L

            rig.deliver(alice, pqKeysFrame(alice, keys, version = 9_000L))

            val pin = checkNotNull(rig.pqKeys.pin(alice.nodeId))
            assertArrayEquals(PeerPqRepository.idkHash(keys.idkPub), pin.idkHash)
            assertEquals("pinnedAt is our clock", 10_000L, pin.pinnedAt)
            assertEquals(9_000L, rig.pqKeys.keys(alice.nodeId)?.version)
            assertEquals(1L, rig.metrics.keys().pqKeysPinned)
            assertEquals(listOf(Triple(alice.nodeId, 9_000L, true)), rig.pqPinned)

            // A rotation: the same identity key, a new KEM prekey and a newer version.
            val rotated = PqParty(xi = keys.xi)
            rig.nowMs = 20_000L
            rig.deliver(alice, pqKeysFrame(alice, rotated, version = 19_000L, kemId = 2))

            val held = checkNotNull(rig.pqKeys.keys(alice.nodeId))
            assertEquals(19_000L, held.version)
            assertEquals(2, held.kemId)
            assertArrayEquals(rotated.kemPub, held.kemPub)
            assertEquals("the pin is the first one's", 10_000L, rig.pqKeys.pin(alice.nodeId)?.pinnedAt)
            assertEquals("a replacement is no first pin", 1L, rig.metrics.keys().pqKeysPinned)
            assertEquals(Triple(alice.nodeId, 19_000L, false), rig.pqPinned.last())
        }

    @Test
    fun aPqkeysFrameNoNewerThanTheOneHeldIsIgnoredBeforeAnySignatureIsChecked() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pin(alice)
            val keys = PqParty()
            rig.nowMs = 10_000L
            rig.deliver(alice, pqKeysFrame(alice, keys, version = 9_000L))

            // The same version again (a spool's re-wrap), and an older one whose ML-DSA signature is junk: neither moves the
            // row, and the junk one is never verified, so it counts as stale rather than as a bad signature.
            rig.deliver(alice, pqKeysFrame(alice, PqParty(xi = keys.xi), version = 9_000L, kemId = 2))
            rig.deliver(alice, pqKeysFrame(alice, keys, version = 8_000L, idkSig = ByteArray(PqCrypto.MLDSA_SIG_BYTES)))

            assertEquals(2L, rig.drops(DropReason.PQKEYS_STALE))
            assertEquals(0L, rig.drops(DropReason.PQKEYS_IDK_SIG_INVALID))
            assertEquals(1, rig.pqKeys.keys(alice.nodeId)?.kemId)
            assertEquals(1, rig.pqPinned.size)
        }

    /**
     * The same frame re-served after the pool evicted it re-pins (Android-local step 4, `PeerPqRepository.staleFor`): with no
     * frame held, the floor's own version is that frame, while an older one is still refused.
     */
    @Test
    fun aPqkeysFrameThePoolEvictedRePinsWhenServedAgain() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pin(alice)
            rig.pqKept += alice.nodeId
            val keys = PqParty()
            rig.nowMs = 10_000L
            val frame = pqKeysFrame(alice, keys, version = 9_000L)
            rig.deliver(alice, frame)
            rig.db.peerPqDao().deleteKeys(listOf(alice.nodeId))
            assertNull(rig.pqKeys.keys(alice.nodeId))

            rig.deliver(alice, pqKeysFrame(alice, keys, version = 8_000L))
            assertEquals("below the floor: still stale", 1L, rig.drops(DropReason.PQKEYS_STALE))
            rig.deliver(alice, frame)
            assertEquals(9_000L, rig.pqKeys.keys(alice.nodeId)?.version)
            assertEquals(Triple(alice.nodeId, 9_000L, false), rig.pqPinned.last())
            rig.deliver(alice, frame)
            assertEquals("held again: stale", 2L, rig.drops(DropReason.PQKEYS_STALE))
        }

    @Test
    fun aPqkeysFrameFromTheFutureIsRefusedNeverClamped() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pin(alice)
            rig.nowMs = 10_000L

            rig.deliver(alice, pqKeysFrame(alice, PqParty(), version = 10_000L + Protocol.MAX_FUTURE_SKEW_MS + 1))

            assertEquals(1L, rig.drops(DropReason.PQKEYS_FUTURE))
            assertNull(rig.pqKeys.pin(alice.nodeId))
            assertNull(rig.pqKeys.keys(alice.nodeId))
        }

    /**
     * Revision 8: a frame older than 28 days is refused at step 4 like a far-future one, never pinned or stored, and its id
     * kept so a later answer under it is reopened. One exactly at the edge is taken.
     */
    @Test
    fun aPqkeysFrameOlderThanTwentyEightDaysIsRefusedAndOneAtTheEdgeIsTaken() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pin(alice)
            rig.nowMs = 100L * 24 * 60 * 60_000
            val edge = rig.nowMs - PqReadiness.PQ_PREKEY_MAX_AGE_MS
            val aged = pqKeysFrame(alice, PqParty(), version = edge - 1)

            rig.deliver(alice, aged)

            assertEquals(1L, rig.drops(DropReason.PQKEYS_AGED))
            assertNull(rig.pqKeys.pin(alice.nodeId))
            assertNull(rig.pqKeys.keys(alice.nodeId))
            rig.pipeline.reopenPqKeysFor(alice.nodeId)
            assertEquals("its id is kept for a later answer", listOf(aged.id to alice.nodeId), rig.reopened)

            rig.deliver(alice, pqKeysFrame(alice, PqParty(), version = edge))
            assertEquals(edge, rig.pqKeys.keys(alice.nodeId)?.version)
        }

    @Test
    fun aStrangersNewerPqkeysInsideTheHourIsRefusedLocallyAndAKeptPeersIsNot() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val stranger = party()
            val contact = party()
            rig.pin(stranger)
            rig.pin(contact)
            rig.pqKept += contact.nodeId
            rig.nowMs = 10_000_000L
            val strangerKeys = PqParty()
            val contactKeys = PqParty()
            rig.deliver(stranger, pqKeysFrame(stranger, strangerKeys, version = 9_000_000L))
            rig.deliver(contact, pqKeysFrame(contact, contactKeys, version = 9_000_000L))

            rig.nowMs += 30 * 60_000L
            rig.deliver(stranger, pqKeysFrame(stranger, strangerKeys, version = 9_500_000L, kemId = 2))
            rig.deliver(contact, pqKeysFrame(contact, contactKeys, version = 9_500_000L, kemId = 2))

            assertEquals(1L, rig.drops(DropReason.PQKEYS_SENDER_FLOOR))
            assertEquals(9_000_000L, rig.pqKeys.keys(stranger.nodeId)?.version)
            assertEquals(9_500_000L, rig.pqKeys.keys(contact.nodeId)?.version)
            // An hour on, the stranger's next frame is taken.
            rig.nowMs += 31 * 60_000L
            rig.deliver(stranger, pqKeysFrame(stranger, strangerKeys, version = 9_600_000L, kemId = 3))
            assertEquals(9_600_000L, rig.pqKeys.keys(stranger.nodeId)?.version)
        }

    /**
     * The floor ticks on every verify attempt, not only an accept (the security review): a pinned stranger's second bad
     * frame inside the hour is refused before any verify, its id noted for a later answer, and a kept peer is never floored.
     */
    @Test
    fun aStrangersSecondBadPqkeysInsideTheHourIsFlooredBeforeAnyVerifyAndAKeptPeersIsNot() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val stranger = party()
            val contact = party()
            rig.pin(stranger)
            rig.pin(contact)
            rig.pqKept += contact.nodeId
            rig.nowMs = 10_000_000L
            val junk = ByteArray(PqCrypto.MLDSA_SIG_BYTES)
            for (p in listOf(stranger, contact)) {
                rig.deliver(p, pqKeysFrame(p, PqParty(), version = 9_000_000L, idkSig = junk))
            }
            assertEquals(2L, rig.drops(DropReason.PQKEYS_IDK_SIG_INVALID))

            val second = pqKeysFrame(stranger, PqParty(), version = 9_100_000L, idkSig = junk)
            rig.deliver(stranger, second)
            rig.deliver(contact, pqKeysFrame(contact, PqParty(), version = 9_100_000L, idkSig = junk))

            assertEquals("the stranger's second attempt never reached a verify", 1L, rig.drops(DropReason.PQKEYS_SENDER_FLOOR))
            assertEquals("the contact's did", 3L, rig.drops(DropReason.PQKEYS_IDK_SIG_INVALID))
            rig.pipeline.reopenPqKeysFor(stranger.nodeId)
            assertEquals(listOf(second.id to stranger.nodeId), rig.reopened)
        }

    @Test
    fun aPqkeysFrameWithAnotherIdentityKeyIsRefusedAndCounted() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pin(alice)
            rig.pqKept += alice.nodeId // past the hourly floor a stranger's second frame would meet first
            val keys = PqParty()
            rig.nowMs = 10_000L
            rig.deliver(alice, pqKeysFrame(alice, keys, version = 9_000L))

            // Validly signed by another ML-DSA key, newer: the lock holds.
            rig.deliver(alice, pqKeysFrame(alice, PqParty(), version = 9_500L, kemId = 2))

            assertEquals(1L, rig.drops(DropReason.PQKEYS_PIN_REFUSED))
            assertEquals(1L, rig.metrics.keys().pqPinRefused)
            assertArrayEquals(PeerPqRepository.idkHash(keys.idkPub), rig.pqKeys.pin(alice.nodeId)?.idkHash)
            assertEquals(9_000L, rig.pqKeys.keys(alice.nodeId)?.version)
        }

    @Test
    fun eachBrokenStepOfAPqkeysFrameIsRefusedUnderItsOwnReasonAndPinsNothing() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pin(alice)
            rig.pqKept += alice.nodeId // kept: a stranger's second attempt inside the hour would meet the floor first
            val keys = PqParty()
            rig.nowMs = 10_000L
            // Step 3: a KEM id below 1.
            rig.deliver(alice, pqKeysFrame(alice, keys, version = 9_000L, kemId = 0))
            // Step 3: a short key.
            rig.deliver(alice, pqKeysFrame(alice, keys, version = 9_000L, wireKemPub = keys.kemPub.copyOf(100)))
            // Step 5: kem.sig by someone else.
            val mallory = party()
            rig.deliver(alice, pqKeysFrame(alice, keys, version = 9_000L, kemSig = mallory.crypto.signRaw(byteArrayOf(1))))
            // Step 6: an encapsulation key with a coefficient past q, signed in full, so only the modulus check refuses it.
            val badKem =
                keys.kemPub.copyOf().also {
                    it[0] = 0xFF.toByte()
                    it[1] = (it[1].toInt() or 0x0F).toByte()
                }
            rig.deliver(alice, pqKeysFrame(alice, keys, version = 9_000L, kemPub = badKem))
            // Step 8: an ML-DSA signature over other bytes (another version than the frame's).
            rig.deliver(alice, pqKeysFrame(alice, keys, version = 9_000L, signedVersion = 8_000L))

            assertEquals(2L, rig.drops(DropReason.PQKEYS_MALFORMED))
            assertEquals(1L, rig.drops(DropReason.PQKEYS_KEM_SIG_INVALID))
            assertEquals(1L, rig.drops(DropReason.PQKEYS_KEM_INVALID))
            assertEquals(1L, rig.drops(DropReason.PQKEYS_IDK_SIG_INVALID))
            assertNull(rig.pqKeys.pin(alice.nodeId))
            assertNull(rig.pqKeys.keys(alice.nodeId))
            assertEquals(0L, rig.metrics.keys().pqKeysPinned)
            assertTrue(rig.pqPinned.isEmpty())
        }

    @Test
    fun ourOwnPqkeysFrameLoopingBackIsSkippedAndNeverPinned() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            rig.nowMs = 10_000L
            // Pinned as a peer would be, so only the self-skip, not a missing bundle, keeps it from pinning.
            rig.pin(rig.self)

            rig.deliver(rig.self, pqKeysFrame(rig.self, PqParty(), version = 9_000L))

            assertNull(rig.pqKeys.pin(rig.self.nodeId))
            assertNull(rig.pqKeys.keys(rig.self.nodeId))
            assertEquals(
                0L,
                rig.metrics
                    .frames()
                    .dropsByReason
                    .filterKeys { it.name.startsWith("PQKEYS_") }
                    .values
                    .sum(),
            )
        }

    @Test
    fun anUnpinnedSendersPqkeysAsksNoKeyParksNothingAndIsReopenedWhenWanted() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val neighbour = FakeLoopTransport(party().nodeId)
            rig.transport.connect(neighbour)
            val alice = party() // not pinned
            val env = pqKeysFrame(alice, PqParty(), version = 9_000L)
            rig.nowMs = 10_000L

            rig.deliver(alice, env)

            assertEquals(1L, rig.drops(DropReason.NO_SENDER_KEY))
            assertEquals("no key request for a pqkeys frame", 0L, rig.metrics.keys().keyRequestsSent)
            assertTrue("never parked", rig.pendingInbound.release(alice.nodeId).isEmpty())
            // An ask for alice's keys later reopens that id at the router, once, so the answer under it gets through.
            rig.pipeline.reopenPqKeysFor(alice.nodeId)
            rig.pipeline.reopenPqKeysFor(alice.nodeId)
            assertEquals(listOf(env.id to alice.nodeId), rig.reopened)
            // Alice is wanted once her profile pinned her; the router's check on a reopened copy then takes her own signed
            // pqkeys frame, and nobody else's under her name.
            rig.pin(alice)
            assertTrue(rig.pipeline.signedBySender(alice.sign(env), env))
            assertFalse(rig.pipeline.signedBySender(party().sign(env), env))
        }

    @Test
    fun withPostQuantumOffAPqkeysFrameIsKeptNowhereAndPinsNothing() =
        runTest {
            val rig = Rig(backgroundScope, pq = false)
            val alice = party()
            rig.pin(alice)
            rig.nowMs = 10_000L
            val env = pqKeysFrame(alice, PqParty(), version = 9_000L)

            rig.deliver(alice, env)

            assertNull(rig.pqKeys.pin(alice.nodeId))
            assertNull(rig.pqKeys.keys(alice.nodeId))
            assertTrue(rig.pqPinned.isEmpty())
            assertTrue("not custodial", rig.forwardStore.liveIds(rig.nowMs).isEmpty())
            // Turned on later, an ask for alice's keys reopens the id this phone saw while off.
            rig.pipeline.reopenPqKeysFor(alice.nodeId)
            assertEquals(listOf(env.id to alice.nodeId), rig.reopened)
        }

    @Test
    fun aPqkeysFrameOverTheCapIsDroppedAtTheDoorBeforeDecode() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            rig.pin(alice)
            val env =
                RelayEnvelope(
                    type = FrameType.PQKEYS,
                    id = FrameId.new(),
                    senderId = alice.nodeId,
                    sentAt = 9_000L,
                    payload = ByteArray(PqKeysContent.MAX_SIGNED_BYTES),
                )

            rig.deliver(alice, env)

            assertEquals(1L, rig.drops(DropReason.PQKEYS_OVERSIZE))
            assertEquals("never decoded", 0L, rig.drops(DropReason.PAYLOAD_DECODE_FAILED))
        }

    @Test
    fun aLockedPeersProfileCanClearNeitherItsBitsNorItsPrekeyAndAnUnlockedOnesPqBitStaysToo() =
        runTest {
            val rig = Rig(backgroundScope, pq = true)
            val alice = party()
            val bob = party()
            val spk = RatchetCrypto.generateKeyPair()
            val bits = Protocol.LOCAL_CAPABILITIES or Protocol.CAP_PQ
            rig.nowMs = 10_000L
            for (p in listOf(alice, bob)) {
                val prekey = PrekeyInfo(id = 3, pub = spk.pub, sig = p.crypto.signRaw(RatchetCrypto.spkSigningBytes(3, spk.pub)))
                rig.deliver(p, rig.profileWithPrekey(p, sentAt = 100L, prekey = prekey, version = 100L, capabilities = bits, pqv = 9_000L))
            }
            assertEquals(9_000L, rig.peerMap[alice.nodeId]?.pqv)
            // Alice is locked: her ML-DSA key is pinned. Bob is not.
            rig.deliver(alice, pqKeysFrame(alice, PqParty(), version = 9_000L))
            assertNotNull(rig.pqKeys.pin(alice.nodeId))

            // A newer profile from each with no bits, no prekey and no pqv: a downgraded build, or a forged downgrade.
            for (p in listOf(alice, bob)) {
                rig.deliver(p, rig.profileWithPrekey(p, sentAt = 200L, prekey = null, version = 200L, capabilities = 0L))
            }

            val locked = checkNotNull(rig.peerMap[alice.nodeId])
            val lockedBits = Protocol.CAP_PQ or Protocol.CAP_RATCHET or Protocol.CAP_CRYPTO_V3
            assertEquals(lockedBits, (locked.capabilities ?: 0L) and lockedBits)
            assertEquals("a locked peer's prekey pin stays", 3, locked.prekeyId)
            assertEquals("pqv only climbs", 9_000L, locked.pqv)
            val unlocked = checkNotNull(rig.peerMap[bob.nodeId])
            assertEquals("CAP_PQ is sticky for anyone", Protocol.CAP_PQ, unlocked.capabilities)
            assertNull("FSR §2.1 still clears an unlocked peer's prekey", unlocked.prekeyId)
        }

    // --- profile prekey pinning ---

    private fun Rig.profileWithPrekey(
        author: Party,
        sentAt: Long,
        prekey: PrekeyInfo?,
        version: Long? = null,
        name: String = "Ann",
        capabilities: Long? = null,
        pqv: Long? = null,
    ): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.PROFILE,
            id = "prof-${author.nodeId}-$sentAt",
            senderId = author.nodeId,
            sentAt = sentAt,
            payload =
                WireCodec.encodePayload(
                    ProfileContent(
                        name = name,
                        status = "",
                        pubKey = author.bundle.encoded,
                        prekey = prekey,
                        version = version,
                        capabilities = capabilities,
                        pqv = pqv,
                    ),
                ),
        )

    /**
     * The claims follow the stored profile (ADR 2026-11.264w): a gain of the link-proof bit tells the planes once (R4), a
     * profile from before the upgrade — older on both watermarks, so stale before it reaches the row — leaves the bit
     * and the claim, and a newer profile without the bit (a downgraded build) clears both. The capabilities line's own
     * gate is [aPresentationStalePrekeyFreshProfileLeavesTheCapabilitiesAlone].
     */
    @Test
    fun theClaimsFollowTheStoredProfileThroughAStaleReplayAndADowngrade() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val told = mutableListOf<String>()
            rig.linkClaims.onCapable { told += it }
            val proving = Protocol.LOCAL_CAPABILITIES
            val older = Protocol.LOCAL_CAPABILITIES and Protocol.CAP_LINK_PROOF.inv()

            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 100L, prekey = null, version = 100L, capabilities = proving))
            assertEquals(proving, rig.peerMap[alice.nodeId]?.capabilities)
            assertTrue(rig.linkClaims.isProofCapable(alice.nodeId))
            assertEquals("the gain tells the planes (R4)", listOf(alice.nodeId), told)

            // The same phone's profile from before its upgrade, re-served from custody after the bumped one.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 50L, prekey = null, version = 50L, capabilities = older))
            assertEquals(proving, rig.peerMap[alice.nodeId]?.capabilities)
            assertTrue(rig.linkClaims.isProofCapable(alice.nodeId))

            // A downgraded build republishes past the version it persisted, without the bit: taken as newer.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 200L, prekey = null, version = 200L, capabilities = older))
            assertEquals(older, rig.peerMap[alice.nodeId]?.capabilities)
            assertFalse(rig.linkClaims.isProofCapable(alice.nodeId))
        }

    /**
     * The prekey rides its own watermark, so a frame older than the row's presentation but newer than its prekey still
     * reaches the row write (ADR 022's split). It moves the prekey watermark and never the capabilities, which follow
     * the presentation version (ADR 2026-11.264w).
     */
    @Test
    fun aPresentationStalePrekeyFreshProfileLeavesTheCapabilitiesAlone() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val proving = Protocol.LOCAL_CAPABILITIES
            // A sealed CTL_PROFILE advanced the presentation to 100 past the last cleartext prekey at 40.
            rig.peerMap[alice.nodeId] =
                PeerEntity(
                    nodeId = alice.nodeId,
                    pubKey = alice.bundle.encoded,
                    updatedAt = 100L,
                    prekeyProfileAt = 40L,
                    capabilities = proving,
                )
            val older = Protocol.LOCAL_CAPABILITIES and Protocol.CAP_LINK_PROOF.inv()

            rig.deliver(
                alice,
                rig.profileWithPrekey(alice, sentAt = 60L, prekey = signedPrekey(alice), version = 60L, capabilities = older),
            )

            assertEquals("the frame was applied, prekey half", 60L, rig.peerMap[alice.nodeId]?.prekeyProfileAt)
            assertEquals(proving, rig.peerMap[alice.nodeId]?.capabilities)
            assertTrue(rig.linkClaims.isProofCapable(alice.nodeId))
        }

    private fun signedPrekey(
        author: Party,
        id: Int = 7,
    ): PrekeyInfo {
        val pub = RatchetCrypto.generateKeyPair().pub
        return PrekeyInfo(id = id, pub = pub, sig = author.crypto.signRaw(RatchetCrypto.spkSigningBytes(id, pub)))
    }

    @Test
    fun aProfilePinsItsVerifiedPrekeyAndAForgedOneIsIgnored() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val good = signedPrekey(alice)

            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = good))
            assertEquals(7, rig.peerMap[alice.nodeId]?.prekeyId)
            assertEquals(b64(good.pub), rig.peerMap[alice.nodeId]?.prekeyPub)

            // A newer profile with a tampered signature: profile applies, prekey pin is dropped (treated
            // as "no prekey" — the field is independent of the rest of the profile).
            val forged = PrekeyInfo(id = 8, pub = good.pub, sig = ByteArray(64))
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 11L, prekey = forged))
            assertEquals(null, rig.peerMap[alice.nodeId]?.prekeyId)
        }

    /** #172: a signature over a low-order point verifies, and every seal against it would throw — never pinned. */
    @Test
    fun aSignedLowOrderPrekeyIsNotPinned() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = signedPrekey(alice)))
            assertEquals(7, rig.peerMap[alice.nodeId]?.prekeyId)

            val lowOrder = ByteArray(RatchetCrypto.KEY_BYTES)
            val signed = PrekeyInfo(id = 8, pub = lowOrder, sig = alice.crypto.signRaw(RatchetCrypto.spkSigningBytes(8, lowOrder)))
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 11L, prekey = signed))

            assertEquals("read as no prekey: the earlier pin is cleared, not replaced", null, rig.peerMap[alice.nodeId]?.prekeyId)
            assertEquals(null, rig.peerMap[alice.nodeId]?.prekeyPub)
            assertEquals("the rest of the profile still applies", "Ann", rig.peerMap[alice.nodeId]?.name)
        }

    @Test
    fun aNewerProfileWithoutAPrekeyClearsThePin() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = signedPrekey(alice)))
            assertTrue(rig.peerMap[alice.nodeId]?.prekeyPub != null)

            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 20L, prekey = null))

            assertEquals(null, rig.peerMap[alice.nodeId]?.prekeyPub)
            assertEquals("Ann", rig.peerMap[alice.nodeId]?.name)
        }

    // The pin outcomes `vectors/ratchet-v1.json` states for its signed profiles (companion change A9) are this
    // pipeline's, not a copy of its rule: each frame goes through onDeliver as it would arrive off the air.
    @Test
    fun theRatchetVectorProfilesPinAsTheFileSays() =
        runTest {
            val rig = Rig(backgroundScope)
            val profiles = VectorFiles.read("ratchet-v1.json").getValue("profiles").jsonObject
            val frames = profiles.getValue("frames").jsonObject
            rig.nowMs =
                frames.values.maxOf {
                    it.jsonObject
                        .getValue("publishedAt")
                        .jsonPrimitive.long
                }
            for (step in profiles.getValue("sequence").jsonArray.map { it.jsonObject }) {
                val name = step.getValue("deliver").jsonPrimitive.content
                val wire =
                    checkNotNull(
                        WireCodec.decodeWire(
                            frames
                                .getValue(name)
                                .jsonObject
                                .getValue("wire")
                                .jsonPrimitive.content
                                .fromHex(),
                        ),
                    )
                val env = checkNotNull(WireCodec.decodeEnvelope(wire.signed))
                rig.pipeline.onDeliver(wire, env, env.senderId, TransportKind.Other)
                val expect = step.getValue("expect").jsonObject
                val row = checkNotNull(rig.peerMap[env.senderId]) { "$name pinned no row" }
                assertEquals(name, expect.getValue("prekeyId").jsonPrimitive.intOrNull, row.prekeyId)
                assertEquals(
                    name,
                    expect
                        .getValue("prekeyPub")
                        .jsonPrimitive.contentOrNull
                        ?.fromHex()
                        ?.let(::b64),
                    row.prekeyPub,
                )
                assertEquals(name, expect.getValue("prekeyProfileAt").jsonPrimitive.long, row.prekeyProfileAt)
            }
        }

    // The iPhone's ratchet profile (`ios-emitted-v1.json`, companion change A10) through the same door, straight after
    // her plain one: her prekey, her capabilities and her presentation land as an Android profile's would.
    @Test
    fun theIphoneRatchetProfilePinsItsPrekeyAfterItsPlainProfile() =
        runTest {
            val rig = Rig(backgroundScope)
            val file = VectorFiles.read("ios-emitted-v1.json")
            val frames = file.getValue("frames").jsonObject
            val carol = VectorParty.identity(file, "carol")
            val delivered =
                listOf("carolProfile", "carolRatchetProfile").map { name ->
                    val wire =
                        checkNotNull(
                            WireCodec.decodeWire(
                                frames
                                    .getValue(name)
                                    .jsonObject
                                    .getValue("wire")
                                    .jsonPrimitive.content
                                    .fromHex(),
                            ),
                        )
                    wire to checkNotNull(WireCodec.decodeEnvelope(wire.signed))
                }
            rig.nowMs = delivered.maxOf { it.second.sentAt }
            for ((wire, env) in delivered) rig.pipeline.onDeliver(wire, env, env.senderId, TransportKind.Other)
            val env = delivered.last().second
            val profile = checkNotNull(WireCodec.decodePayload<ProfileContent>(env.payload))
            val entry = frames.getValue("carolRatchetProfile").jsonObject
            val spk =
                file
                    .getValue("ratchet")
                    .jsonObject
                    .getValue("prekeys")
                    .jsonObject
                    .getValue(entry.getValue("prekey").jsonPrimitive.content)
                    .jsonObject
            val row = checkNotNull(rig.peerMap[carol.nodeId]) { "carol pinned no row" }
            assertEquals(carol.bundle.encoded, row.pubKey)
            assertEquals(entry.getValue("capabilities").jsonPrimitive.long, row.capabilities)
            assertEquals(spk.getValue("id").jsonPrimitive.int, row.prekeyId)
            assertEquals(b64(spk.hex("pub")), row.prekeyPub)
            assertEquals(b64(checkNotNull(profile.prekey).sig), row.prekeySig)
            // The prekey watermark is the profile's own stamp, its version, as the presentation's is.
            assertEquals(entry.getValue("version").jsonPrimitive.long, row.prekeyProfileAt)
            assertEquals(profile.name, row.name)
            assertEquals(profile.status, row.status)
        }

    /**
     * `ratchet-v1.json`'s `negative` cases with no setup on the receiver's side, through the real pipeline as Bob: each
     * frame is signed by Alice, whom Bob has pinned as ratchet-capable, and must leave exactly the drop the file
     * states, no message row, no ratchet session and no reset request. This is the layer the file's `pipeline`
     * cases are refused at (a nonce of the wrong shape, v3 to a group, a small-order init key), and it pins the
     * engine cases' drop mapping too. The pipeline opens with `System.currentTimeMillis()` as the ratchet's `now`, not
     * the rig clock, so only a case whose outcome is independent of time may set `pipelineReplay`. A post-quantum case
     * runs on a rig with post-quantum on and Bob's KEM seed ([negativeRig]).
     */
    @Test
    fun theRatchetVectorNegativesDropAsTheFileSays() =
        runTest {
            val file = VectorFiles.read("ratchet-v1.json")
            val keys = vectorPrekeys(file)
            val alice = vectorParty(file, "alice")
            val bob = vectorParty(file, "bob")
            val kemKat =
                file
                    .getValue("kats")
                    .jsonObject
                    .getValue("mlkem1024")
                    .jsonObject
            var replayed = 0
            var pqControls = 0
            for (case in file.getValue("negative").jsonArray.map { it.jsonObject }) {
                if (!case.getValue("pipelineReplay").jsonPrimitive.boolean) continue
                val name = case.getValue("name").jsonPrimitive.content
                val rig = negativeRig(case, keys, bob, kemKat)
                rig.pinRatchetCapable(alice, keys.getValue("aliceSpk1").pub)
                case["groupMembers"]?.jsonArray?.let { names ->
                    val members = names.map { VectorParty.identity(file, it.jsonPrimitive.content).nodeId }
                    rig.seedGroup(Conversations.groupIdFor(members), members = members, createdBy = alice.nodeId)
                }
                val step =
                    case
                        .getValue("steps")
                        .jsonArray
                        .last()
                        .jsonObject
                val wire = checkNotNull(WireCodec.decodeWire(step.hex("wire")))
                val env = checkNotNull(WireCodec.decodeEnvelope(wire.signed))
                rig.nowMs = env.sentAt
                rig.pipeline.onDeliver(wire, env, alice.nodeId, TransportKind.Other)
                val drop = DropReason.valueOf(step.getValue("drop").jsonPrimitive.content)
                assertEquals(name, 1L, rig.drops(drop))
                assertEquals(
                    name,
                    1L,
                    rig.metrics
                        .frames()
                        .dropsByReason.values
                        .sum(),
                )
                assertTrue(name, rig.msgMap.isEmpty())
                assertNull(name, rig.ratchet.sessionFor(alice.nodeId))
                assertEquals(name, 0, rig.resetsSent())
                if (case
                        .getValue("parties")
                        .jsonObject
                        .getValue("bob")
                        .jsonObject["holdsKemPrekeys"] != null
                ) {
                    assertPqOpeningOpens(case, keys, alice, bob, kemKat)
                    pqControls++
                }
                replayed++
            }
            assertTrue("the file has pipeline cases to replay", replayed > 0)
            assertTrue("the file has post-quantum cases to replay", pqControls > 0)
        }

    /**
     * The positive control of a post-quantum negative (the unit-test review): on a rig built as the case's own, Alice's
     * untampered v4 opening (the case's step 0) opens — a message row and a session whose root is post-quantum — so the
     * KAT seed wiring holds and a refusal above is the change's, never a key mismatch.
     */
    private suspend fun TestScope.assertPqOpeningOpens(
        case: JsonObject,
        keys: Map<String, RatchetCrypto.KeyPair>,
        alice: Party,
        bob: Party,
        kemKat: JsonObject,
    ) {
        val name = case.getValue("name").jsonPrimitive.content
        val rig = negativeRig(case, keys, bob, kemKat)
        rig.pinRatchetCapable(alice, keys.getValue("aliceSpk1").pub)
        val opening =
            case
                .getValue("steps")
                .jsonArray
                .first()
                .jsonObject
        assertEquals(name, "seal", opening.getValue("op").jsonPrimitive.content)
        val wire = checkNotNull(WireCodec.decodeWire(opening.hex("wire")))
        val env = checkNotNull(WireCodec.decodeEnvelope(wire.signed))
        rig.nowMs = env.sentAt
        rig.pipeline.onDeliver(wire, env, alice.nodeId, TransportKind.Other)
        assertEquals(
            "$name: the untampered opening drops nothing",
            0L,
            rig.metrics
                .frames()
                .dropsByReason.values
                .sum(),
        )
        assertNotNull("$name: the untampered opening is delivered", rig.msgMap[env.id])
        assertTrue("$name: under a post-quantum root", checkNotNull(rig.ratchetStore.session(alice.nodeId)).rootIsPq)
    }

    /**
     * `ratchet-v1.json`'s `dm` scenarios marked `pipelineReplay` (stage 3b's `ctlPlane`) through the real pipeline as
     * Bob, holding the rows `fixtures.bobSent` names: every frame is Alice's, in file order, and each open must apply
     * exactly what its `applies` says and nothing more — the message rows added, the receipts recorded against Alice,
     * the reaction applies, the writes to Alice's peer row, and the one sealed `CTL_RECEIPT` acking this frame that
     * Bob sends back (or none) — and the pipeline-layer refusal must leave its drop and no row. Like the negatives,
     * only a scenario whose outcomes do not depend on the wall clock may set `pipelineReplay`.
     */
    @Test
    fun theRatchetVectorCtlPlaneAppliesAsTheFileSays() =
        runTest {
            val file = VectorFiles.read("ratchet-v1.json")
            val keys = vectorPrekeys(file)
            val alice = vectorParty(file, "alice")
            val bob = vectorParty(file, "bob")
            val cases =
                file
                    .getValue("dm")
                    .jsonArray
                    .map { it.jsonObject }
                    .filter { it["pipelineReplay"]?.jsonPrimitive?.boolean == true }
            assertTrue("the file has a dm scenario to replay", cases.isNotEmpty())
            for (case in cases) {
                val name = case.getValue("name").jsonPrimitive.content
                val replay = CtlReplay(Rig(backgroundScope, self = bob, selfSpk = keys.getValue("bobSpk1"), spyRatchet = true), alice)
                replay.rig.pinRatchetCapable(alice, keys.getValue("aliceSpk1").pub)
                for (row in case
                    .getValue("fixtures")
                    .jsonObject
                    .getValue("bobSent")
                    .jsonArray
                    .map { it.jsonObject }) {
                    val id = row.getValue("id").jsonPrimitive.content
                    replay.rig.msgMap[id] =
                        MessageEntity(
                            id = id,
                            senderId = bob.nodeId,
                            recipientId = alice.nodeId,
                            conversationId = alice.nodeId,
                            body = id,
                            sentAt = 1L,
                        )
                }
                for (step in case.getValue("steps").jsonArray.map { it.jsonObject }) {
                    if (step.getValue("op").jsonPrimitive.content != "open") continue
                    replay.step("$name step ${step.getValue("step").jsonPrimitive.content}", step)
                }
            }
        }

    /** One `pipelineReplay` scenario's replay: the deltas each step may cause, checked exactly. */
    private inner class CtlReplay(
        val rig: Rig,
        private val alice: Party,
    ) {
        /** Every DM-form seal Bob's ratchet made toward Alice: its plaintext and scheme. */
        private val sealedToAlice = mutableListOf<Pair<ByteArray, Int>>()
        private var reactionApplies = 0

        init {
            coEvery {
                rig.ratchet.sealDmTagged(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } coAnswers
                {
                    if (arg<String>(0) == alice.nodeId) sealedToAlice += arg<ByteArray>(3) to arg<Int>(6)
                    callOriginal()
                }
        }

        suspend fun step(
            label: String,
            step: JsonObject,
        ) {
            val wire = checkNotNull(WireCodec.decodeWire(step.hex("wire")))
            val env = checkNotNull(WireCodec.decodeEnvelope(wire.signed))
            rig.nowMs = env.sentAt
            val rowsBefore = rig.msgMap.keys.toSet()
            val receiptsBefore = rig.receiptMap.keys.toSet()
            val peerBefore = rig.peerMap[alice.nodeId]
            val sealsBefore = sealedToAlice.size
            val dropsBefore = totalDrops()
            rig.pipeline.onDeliver(wire, env, alice.nodeId, TransportKind.Other)
            if (step.getValue("layer").jsonPrimitive.content == "pipeline") {
                assertEquals(label, 1L, rig.drops(DropReason.valueOf(step.getValue("drop").jsonPrimitive.content)))
                assertEquals("$label: one drop", dropsBefore + 1, totalDrops())
                assertEquals("$label: no row", rowsBefore, rig.msgMap.keys.toSet())
                assertEquals("$label: no tick back", sealsBefore, sealedToAlice.size)
                return
            }
            assertEquals("$label: nothing dropped", dropsBefore, totalDrops())
            val applies = step.getValue("applies").jsonObject
            val message = applies["message"]?.jsonObject
            val expectedRows = rowsBefore + listOfNotNull(message?.getValue("id")?.jsonPrimitive?.content)
            assertEquals("$label: rows", expectedRows, rig.msgMap.keys.toSet())
            message?.let {
                assertEquals(
                    label,
                    it.getValue("body").jsonPrimitive.content,
                    rig.msgMap[it.getValue("id").jsonPrimitive.content]?.body,
                )
            }
            val listed =
                applies.getValue("receipts").jsonArray.map {
                    it.jsonObject
                        .getValue("id")
                        .jsonPrimitive.content to alice.nodeId
                }
            assertEquals("$label: receipts", listed.toSet(), rig.receiptMap.keys - receiptsBefore)
            checkReaction(applies["reaction"]?.jsonObject)
            checkProfile(label, applies["profile"]?.jsonObject, peerBefore)
            checkTickBack(label, applies.getValue("acksBack").jsonPrimitive.boolean, env.id, sealsBefore)
        }

        private fun totalDrops(): Long =
            rig.metrics
                .frames()
                .dropsByReason.values
                .sum()

        private fun checkReaction(reaction: JsonObject?) {
            if (reaction != null) {
                reactionApplies++
                val expected =
                    ReactionEntity(
                        reaction.getValue("messageId").jsonPrimitive.content,
                        alice.nodeId,
                        reaction.getValue("emoji").jsonPrimitive.contentOrNull,
                        reaction.getValue("at").jsonPrimitive.long,
                    )
                coVerify(exactly = 1) { rig.reactions.apply(expected) }
            }
            coVerify(exactly = reactionApplies) { rig.reactions.apply(any()) }
        }

        private fun checkProfile(
            label: String,
            profile: JsonObject?,
            before: PeerEntity?,
        ) {
            val row = checkNotNull(rig.peerMap[alice.nodeId])
            if (profile == null) {
                assertEquals("$label: Alice's row untouched", before, row)
                return
            }
            assertEquals(label, profile.getValue("name").jsonPrimitive.content, row.name)
            assertEquals(label, profile.getValue("status").jsonPrimitive.content, row.status)
            assertEquals(label, profile.getValue("avatarHash").jsonPrimitive.contentOrNull, row.avatarHash)
            assertEquals(label, profile.getValue("version").jsonPrimitive.long, row.updatedAt)
            assertEquals(label, profile.getValue("openToChat").jsonPrimitive.boolean, row.openToChat)
        }

        private fun checkTickBack(
            label: String,
            acksBack: Boolean,
            ackedId: String,
            sealsBefore: Int,
        ) {
            val seals = sealedToAlice.drop(sealsBefore)
            assertEquals("$label: ticks back", if (acksBack) 1 else 0, seals.size)
            for ((plaintext, scheme) in seals) {
                val tick = if (scheme == EncEnvelope.VERSION_DM_V3) MessageContentV2.decode(plaintext) else MessageContent.decode(plaintext)
                assertEquals("$label: the tick is a receipt", MessageContent.CTL_RECEIPT, tick?.ctl)
                assertEquals("$label: acking this frame", ackedId, tick?.ack)
                assertTrue("$label: and nothing else", tick?.acks.isNullOrEmpty())
            }
        }
    }

    /**
     * `ratchet-v1.json`'s `group` scenarios through the real pipeline as each of their `pipelineReceivers`, every other
     * party pinned ratchet-capable, every step marked `pipelineChecked` checked. An open must apply exactly what its
     * `applies` says and nothing else — message and notice rows, receipts and reaction, the roster pinned from a seed
     * (and the first-sight seed-custody replay with it), the chains adopted, an ack's outbox stamp, the seals sent back
     * (a delivery tick, a `CTL_GROUP_KEY_ACK`), the custody replay after an adoption, the key-request answer, a reset's
     * answer, the root handed to MeshManager — and a stated drop. A receiver marked `replaysOwnSeals` also re-seals its
     * own DM seal steps through its `RatchetSessions` from the step's recorded draws, and the bytes must match.
     *
     * Clocks: the rig's `clock()` and every re-seal take the step's `now`, but `decryptAndDeliverV2` and
     * `decryptAndDeliverGroup` read `System.currentTimeMillis()`, so a replayed open runs at wall time — fine for
     * these scenarios, whose outcomes do not hang on it. The 48 h age gate before a key request reads that wall clock
     * too, so `keyRequestDue` is the mirror's alone — and Carol's own-seal replay is exact only because the gate fails
     * at wall time: if it ever passed, her pipeline would seal its own `CTL_GROUP_KEY_REQ`, spend that chain index,
     * and her re-sealed request would no longer match. MeshManager's root verdict answers as the file says
     * (RatchetVectorTest checks it against GroupRootPolicy).
     */
    @Test
    fun theRatchetVectorGroupScenariosApplyAsTheFileSays() =
        runTest {
            val file = VectorFiles.read("ratchet-v1.json")
            val cases = file.getValue("group").jsonArray.map { it.jsonObject }
            assertTrue("the file has group scenarios", cases.isNotEmpty())
            var checked = 0
            for (case in cases) {
                for (receiver in case.getValue("pipelineReceivers").jsonArray.map { it.jsonObject }) {
                    checked += replayVectorCase(file, case, receiver.getValue("name").jsonPrimitive.content)
                }
            }
            val marked =
                cases.sumOf { case ->
                    case.getValue("steps").jsonArray.count { it.jsonObject["pipelineChecked"]?.jsonPrimitive?.boolean == true }
                }
            assertEquals("every pipelineChecked step was checked", marked, checked)
        }

    /**
     * `ratchet-v1.json`'s `carol` section — the iPhone's sessions with Bob and Alice — through the real pipeline as
     * each scenario's Android receiver, exactly as [theRatchetVectorGroupScenariosApplyAsTheFileSays] replays the group
     * section (the same clock caveat: opens run at wall time): the receiver re-seals its own DMs from their recorded
     * draws and must match them byte for byte, and each open it ticks back hands its pipeline's tick the draws the
     * transcript's `sealedByPipeline` step drew.
     */
    @Test
    fun theRatchetVectorCarolScenariosApplyAsTheFileSays() =
        runTest {
            val file = VectorFiles.read("ratchet-v1.json")
            val cases = file.getValue("carol").jsonArray.map { it.jsonObject }
            assertTrue("the file has carol scenarios", cases.isNotEmpty())
            var checked = 0
            for (case in cases) {
                for (receiver in case.getValue("pipelineReceivers").jsonArray.map { it.jsonObject }) {
                    checked += replayVectorCase(file, case, receiver.getValue("name").jsonPrimitive.content, compareState = true)
                }
            }
            val marked =
                cases.sumOf { case ->
                    case.getValue("steps").jsonArray.count { it.jsonObject["pipelineChecked"]?.jsonPrimitive?.boolean == true }
                }
            assertEquals("every pipelineChecked step was checked", marked, checked)
        }

    /** One scenario as [receiver]; returns how many steps it checked. */
    private suspend fun TestScope.replayVectorCase(
        file: JsonObject,
        case: JsonObject,
        receiver: String,
        // Compare the receiver's session with the step's `state` after each open (the carol section: every seal the
        // receiver's pipeline makes there is a listed step, so its state is the transcript's).
        compareState: Boolean = false,
    ): Int {
        val keys = vectorPrekeys(file)
        val entries = case.getValue("parties").jsonObject.mapValues { it.value.jsonObject }
        val parties =
            entries.mapValues {
                vectorParty(
                    file,
                    it.value
                        .getValue("identity")
                        .jsonPrimitive.content,
                )
            }

        fun prekeyName(name: String) =
            entries
                .getValue(name)
                .getValue("holdsPrekeys")
                .jsonArray
                .first()
                .jsonPrimitive.content
        val draws = OwnDraws()
        val rig =
            Rig(
                backgroundScope,
                self = parties.getValue(receiver),
                selfSpk = keys.getValue(prekeyName(receiver)),
                spyRatchet = true,
                ratchetEngine = RatchetEngine(newKeyPair = draws::keyPair, newIv = draws::iv),
            )
        for ((name, party) in parties) if (name != receiver) rig.pinRatchetCapable(party, keys.getValue(prekeyName(name)).pub)
        // The carol section's scenarios hold no group: no id, no founders, nothing seeded.
        val groupId = case["groupId"]?.jsonPrimitive?.content.orEmpty()
        val founders = case["founders"]?.jsonArray?.map { parties.getValue(it.jsonPrimitive.content).nodeId }.orEmpty()
        if (case["holdsAtStart"]?.jsonArray.orEmpty().any { it.jsonPrimitive.content == receiver }) {
            rig.seedGroup(groupId, members = founders, createdBy = parties.getValue("alice").nodeId)
        }
        // The receiver has accepted the group (pinned now or from a seed later): the file's `groupKeyAckBack` assumes a
        // receiver that is not quiet toward the seed's sender (ADR 2026-12.ajfq, quiet-ticks §3). A fresh, never-sealed,
        // unaccepted responder holds its ack; InboundPipelineTest's quiet cases cover that, and the bytes stay as they are.
        if (groupId.isNotEmpty()) rig.settings.accepted.value = setOf(groupId)
        val stepsByIndex = case.getValue("steps").jsonArray.map { it.jsonObject }
        val plan =
            case
                .getValue("draws")
                .jsonObject
                .getValue(receiver)
                .jsonArray
                .map { it.jsonObject }
        val replay = GroupReplay(rig, parties, groupId, draws)
        var checked = 0
        for (step in case.getValue("steps").jsonArray.map { it.jsonObject }) {
            val mine = step.getValue("actor").jsonPrimitive.content == receiver && step["pipelineChecked"]?.jsonPrimitive?.boolean == true
            if (!mine) continue
            val label = "${case.getValue("name").jsonPrimitive.content} as $receiver, step ${step.getValue("step").jsonPrimitive.content}"
            if (step.getValue("op").jsonPrimitive.content == "seal") {
                resealOwn(rig, draws, plan, parties, keys, entries, groupId, label, step)
            } else {
                replayOpen(replay, draws, plan, stepsByIndex, label, step)
                if (compareState) {
                    val peer = parties.getValue(step.getValue("peer").jsonPrimitive.content).nodeId
                    assertRigState(label, rig, peer, (tickOf(step, stepsByIndex) ?: step).getValue("state").jsonObject)
                }
            }
            checked++
        }
        return checked
    }

    /**
     * One open of a vector replay. An open the pipeline ticks back hands its tick the draws the listed
     * `sealedByPipeline` step drew, so the rig's chain stays the transcript's (the tick's id and clock are the
     * pipeline's own).
     */
    @Suppress("LongParameterList") // the replay's context for one open
    private suspend fun replayOpen(
        replay: GroupReplay,
        draws: OwnDraws,
        plan: List<JsonObject>,
        steps: List<JsonObject>,
        label: String,
        step: JsonObject,
    ) {
        val tick = tickOf(step, steps)
        if (tick != null) {
            // The open itself draws nothing (an empty queue throws); the tick's draws arm for its seal alone.
            draws.pending = ArrayDeque()
            draws.armed = ArrayDeque(tick.getValue("drawsUsed").jsonArray.map { i -> plan[i.jsonPrimitive.int] })
        }
        replay.step(label, step)
        if (tick != null) {
            assertNull("$label: the pipeline sealed its tick", draws.armed)
            assertTrue("$label: the tick drew what the transcript's did", draws.pending?.isEmpty() == true)
            draws.pending = null
            assertEquals("$label: the tick's scheme", tick.getValue("v").jsonPrimitive.int, replay.lastSealScheme)
        }
    }

    /**
     * What `MeshManager` keeps beside an own seal: a seed DM's outbox stamp (`sendSeedDm`), so a later ack has a row to
     * land on, and a plain DM's message row (`sendChat`), which a later receipt for it lands on.
     */
    @Suppress("LongParameterList") // one seal's bookkeeping inputs
    private suspend fun recordOwnSend(
        rig: Rig,
        groupId: String,
        peer: Party,
        step: JsonObject,
        plaintext: ByteArray,
        now: Long,
    ) {
        val content =
            if (step.getValue("v").jsonPrimitive.int ==
                EncEnvelope.VERSION_DM_V3
            ) {
                MessageContentV2.decode(plaintext)
            } else {
                MessageContent.decode(plaintext)
            }
        val epoch =
            content
                ?.gk
                ?.keys
                ?.firstOrNull()
                ?.epoch
        if (content?.ctl == MessageContent.CTL_GROUP_KEY && epoch != null) rig.groupRatchet.markKeySent(groupId, peer.nodeId, epoch, now)
        // A plain DM is a row of ours, as MeshManager.sendChat saves it: what a later receipt for it lands on.
        if (content != null && content.ctl == null) {
            val id = checkNotNull(WireCodec.decodeEnvelope(checkNotNull(WireCodec.decodeWire(step.hex("wire"))).signed)).id
            rig.msgMap[id] =
                MessageEntity(
                    id = id,
                    senderId = rig.self.nodeId,
                    recipientId = peer.nodeId,
                    conversationId = peer.nodeId,
                    body = content.body,
                    sentAt = now,
                )
        }
    }

    /** The tick step an open names in `applies.tickStep`, if it ticks back. */
    private fun tickOf(
        step: JsonObject,
        steps: List<JsonObject>,
    ): JsonObject? =
        step["applies"]
            ?.jsonObject
            ?.get("tickStep")
            ?.jsonPrimitive
            ?.int
            ?.let { steps[it] }

    /** [store]'s ratchet state for [peerId] in the transcript's digest, `lastUsedAt` left out of the receive chains. */
    private suspend fun rigStateJson(
        store: RatchetRepository,
        peerId: String,
    ): JsonObject {
        val recv = (1..STATE_EPOCHS).flatMap { store.recvEpochs(peerId, it) }.sortedWith(compareBy({ it.epoch }, { it.rootTag }))
        val skipped =
            (1..STATE_EPOCHS)
                .flatMap { e -> (0 until STATE_INDICES).flatMap { i -> store.skippedKeys(peerId, e, i) } }
                .sortedWith(compareBy({ it.epoch }, { it.rootTag }, { it.idx }))
        return buildJsonObject {
            put("session", store.session(peerId)?.let { TranscriptJson.session(it) } ?: JsonNull)
            put(
                "recvEpochs",
                JsonArray(
                    recv.map {
                        buildJsonObject {
                            put("epoch", it.epoch)
                            put("rootTag", "%016x".format(it.rootTag))
                            put("next", it.next)
                            put("chainKeySha256", TranscriptJson.sha256(it.chainKey))
                        }
                    },
                ),
            )
            put("skippedKeyCount", skipped.size)
            put("skippedKeys", TranscriptJson.skippedRuns(skipped))
            put(
                "localEpochs",
                JsonArray(
                    store.debugLocalEpochs(peerId).map { (epoch, createdAt) ->
                        buildJsonObject {
                            put("epoch", epoch)
                            put("createdAt", createdAt)
                            put("pub", RatchetCrypto.publicFromPrivate(checkNotNull(store.localEpochPriv(peerId, epoch))).toHex())
                        }
                    },
                ),
            )
        }
    }

    /**
     * The rig's ratchet state for [peerId], in the transcript's digest, against [expected] (a step's `state`): the
     * session, the receive chains, the skipped keys and our local epochs. Two fields are left out, by name, because
     * the pipeline's opens stamp them from `System.currentTimeMillis()` rather than the step's `now`: each receive
     * chain's `lastUsedAt` and the session's `prevRootExpiresAt`.
     */
    private suspend fun assertRigState(
        label: String,
        rig: Rig,
        peerId: String,
        expected: JsonObject,
    ) {
        val actual = rigStateJson(rig.ratchetStore, peerId)
        val wanted =
            buildJsonObject {
                put(
                    "session",
                    expected.getValue("session").let { s ->
                        (s as? JsonObject)?.let { JsonObject(it - "prevRootExpiresAt") } ?: s
                    },
                )
                put("recvEpochs", JsonArray(expected.getValue("recvEpochs").jsonArray.map { JsonObject(it.jsonObject - "lastUsedAt") }))
                put("skippedKeyCount", expected.getValue("skippedKeyCount"))
                put("skippedKeys", expected.getValue("skippedKeys"))
                put("localEpochs", expected.getValue("localEpochs"))
            }
        val got =
            buildJsonObject {
                for ((k, v) in actual) {
                    put(
                        k,
                        if (k == "session" &&
                            v is JsonObject
                        ) {
                            JsonObject(v - "prevRootExpiresAt")
                        } else {
                            v
                        },
                    )
                }
            }
        assertEquals("$label: the receiver's ratchet state", wanted, got)
    }

    /** The receiver's own recorded draws, served to its rig's engine only while one of its own seals is re-sealed. */
    private class OwnDraws {
        var pending: ArrayDeque<JsonObject>? = null

        /** A tick's draws, handed over only when the pipeline's seal begins ([onSeal]), so none can serve the open. */
        var armed: ArrayDeque<JsonObject>? = null

        fun onSeal() {
            armed?.let {
                pending = it
                armed = null
            }
        }

        fun keyPair(): RatchetCrypto.KeyPair {
            val draw = pending?.removeFirst() ?: return RatchetCrypto.generateKeyPair()
            check(draw.getValue("kind").jsonPrimitive.content == "keyPair")
            return RatchetCrypto.KeyPair(draw.hex("priv"), draw.hex("pub"))
        }

        fun iv(): ByteArray {
            val draw = pending?.removeFirst() ?: return AesGcm.randomIv()
            check(draw.getValue("kind").jsonPrimitive.content == "iv")
            return draw.hex("iv")
        }

        private fun JsonObject.hex(key: String): ByteArray = getValue(key).jsonPrimitive.content.fromHex()
    }

    /**
     * Re-seals one of the receiver's own DM seal steps through its rig's `RatchetSessions.sealDm` with the step's
     * draws, plaintext, AAD and clock, and asserts the envelope bytes; a seed DM also stamps the outbox as
     * `MeshManager.sendSeedDm` does, so a later ack has a row to land on.
     */
    @Suppress("LongParameterList") // the replay's whole context for one seal; a holder would only rename it
    private suspend fun resealOwn(
        rig: Rig,
        draws: OwnDraws,
        plan: List<JsonObject>,
        parties: Map<String, Party>,
        keys: Map<String, RatchetCrypto.KeyPair>,
        entries: Map<String, JsonObject>,
        groupId: String,
        label: String,
        step: JsonObject,
    ) {
        val peer = parties.getValue(step.getValue("peer").jsonPrimitive.content)
        val prekeyName = step["peerPrekey"]?.jsonPrimitive?.contentOrNull
        val prekey =
            prekeyName?.let { name ->
                val owner =
                    entries.entries.first { (_, e) ->
                        e.getValue("holdsPrekeys").jsonArray.any { it.jsonPrimitive.content == name }
                    }
                check(owner.key == step.getValue("peer").jsonPrimitive.content)
                RatchetEngine.PeerPrekey(SPK_ID, keys.getValue(name).pub)
            }
        draws.pending = ArrayDeque(step.getValue("drawsUsed").jsonArray.map { plan[it.jsonPrimitive.int] })
        val now = step.getValue("now").jsonPrimitive.long
        val plaintext = step.hex("plaintext")
        val enc =
            checkNotNull(
                rig.ratchet.sealDm(
                    peer.nodeId,
                    peer.bundle.dhPublicKey(),
                    prekey,
                    plaintext,
                    step.hex("aad"),
                    now,
                    step.getValue("v").jsonPrimitive.int,
                ),
            )
        assertTrue("$label: every recorded draw was drawn", draws.pending?.isEmpty() == true)
        draws.pending = null
        assertEquals(
            "$label: the re-sealed envelope",
            step.getValue("encEnvelope").jsonPrimitive.content,
            WireCodec.encodePayload(enc).toHex(),
        )
        recordOwnSend(rig, groupId, peer, step, plaintext, now)
    }

    /** One group scenario's replay: every delta a step may cause, checked exactly. */
    private inner class GroupReplay(
        private val rig: Rig,
        private val parties: Map<String, Party>,
        private val groupId: String,
        private val draws: OwnDraws? = null,
    ) {
        private val sealed = mutableListOf<Triple<String, ByteArray, Int>>()
        private var reactionApplies = 0

        /** The scheme of the last seal the pipeline made. */
        val lastSealScheme: Int? get() = sealed.lastOrNull()?.third

        init {
            coEvery {
                rig.ratchet.sealDmTagged(
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } coAnswers
                {
                    sealed += Triple(arg<String>(0), arg<ByteArray>(3), arg<Int>(6))
                    draws?.onSeal()
                    callOriginal()
                }
            // A gated ctl (a tick, a seed ack, a key request: ADR 2026-12.ajfq) seals without passing sealDmTagged. The
            // receiver has accepted the group, so each one seals.
            coEvery { rig.ratchet.sealCtl(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                if (arg<Any?>(10) != null) {
                    sealed += Triple(arg<String>(1), arg<ByteArray>(4), arg<Int>(7))
                    draws?.onSeal()
                }
                callOriginal()
            }
        }

        private fun counts() =
            listOf(
                rig.redistributed.size,
                rig.groupKeysFlushed.size,
                rig.resealed.size,
                rig.custodyReplays.size,
                rig.seedCustodyReplays.size,
                rig.rootAdoptions.size,
                rig.rootCtls.size,
                sealed.size,
            )

        suspend fun step(
            label: String,
            step: JsonObject,
        ) {
            val wire = checkNotNull(WireCodec.decodeWire(step.hex("wire")))
            val env = checkNotNull(WireCodec.decodeEnvelope(wire.signed))
            val sender = env.senderId
            val applies = step.getValue("applies").jsonObject
            val seeds = applies["seeds"]?.jsonArray?.map { it.jsonObject }
            val epochs = seeds.orEmpty().map { it.getValue("epoch").jsonPrimitive.int }

            suspend fun mints(): Map<Int, List<Long>> {
                val out = LinkedHashMap<Int, List<Long>>()
                for (e in epochs) out[e] = rig.groupRatchetStore.recvChains(groupId, sender, e).map { it.mintedAt }
                return out
            }
            val before = Snapshot(rig.msgMap.keys.toSet(), rig.receiptMap.keys.toSet(), rig.groupMap[groupId], counts(), totalDrops())
            val reasonBefore = step["drop"]?.jsonPrimitive?.contentOrNull?.let { rig.drops(DropReason.valueOf(it)) } ?: 0L
            val mintsBefore = mints()
            rig.adoptRoot = {
                applies["groupRoot"]
                    ?.jsonObject
                    ?.getValue("adopted")
                    ?.jsonPrimitive
                    ?.boolean == true
            }
            rig.nowMs = step.getValue("now").jsonPrimitive.long
            rig.pipeline.onDeliver(wire, env, sender, TransportKind.Other)
            checkDrop(label, step, before.drops, reasonBefore)
            val message = applies["message"]?.jsonObject
            val notices = applies["statusNotices"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            val newRows = listOfNotNull(message?.getValue("id")?.jsonPrimitive?.content) + notices
            assertEquals("$label: rows", before.rows + newRows, rig.msgMap.keys.toSet())
            message?.let {
                assertEquals(
                    label,
                    it.getValue("body").jsonPrimitive.content,
                    rig.msgMap[it.getValue("id").jsonPrimitive.content]?.body,
                )
            }
            val receipts =
                applies.getValue("receipts").jsonArray.map {
                    it.jsonObject
                        .getValue("id")
                        .jsonPrimitive.content to sender
                }
            assertEquals("$label: receipts", receipts.toSet(), rig.receiptMap.keys - before.receipts)
            checkReaction(sender, applies["reaction"]?.jsonObject)
            checkRoster(label, applies["groupPinned"]?.jsonObject, before.group)
            for (seed in seeds.orEmpty()) {
                val epoch = seed.getValue("epoch").jsonPrimitive.int
                val mintedAt = seed.getValue("mintedAt").jsonPrimitive.long
                val adopted = seed.getValue("outcome").jsonPrimitive.content == "ADOPT"
                val expected = if (adopted) mintsBefore.getValue(epoch) + mintedAt else mintsBefore.getValue(epoch)
                assertEquals("$label: epoch $epoch chains", expected.toSet(), mints().getValue(epoch).toSet())
            }
            checkCalls(label, applies, env, before.counts, seeds != null)
            checkSealsBack(label, applies, env, before.counts.last(), requestDue = step["keyRequestDue"] != null)
            applies["groupKeyAcked"]?.jsonPrimitive?.int?.let {
                assertEquals("$label: the outbox stamp", it, rig.groupRatchetStore.keySend(groupId, sender)?.ackedEpoch)
            }
        }

        private fun totalDrops(): Long =
            rig.metrics
                .frames()
                .dropsByReason.values
                .sum()

        private fun checkDrop(
            label: String,
            step: JsonObject,
            dropsBefore: Long,
            reasonBefore: Long,
        ) {
            val drop = step["drop"]?.jsonPrimitive?.contentOrNull
            if (drop == null) {
                assertEquals("$label: nothing dropped", dropsBefore, totalDrops())
            } else {
                // One drop, of the stated reason: the reason's own count is the last one the step added.
                assertEquals("$label: one drop", dropsBefore + 1, totalDrops())
                assertTrue("$label: dropped as $drop", rig.drops(DropReason.valueOf(drop)) >= 1L)
                assertEquals(label, totalDrops() - dropsBefore, rig.drops(DropReason.valueOf(drop)) - reasonBefore)
            }
        }

        private fun checkReaction(
            sender: String,
            reaction: JsonObject?,
        ) {
            if (reaction != null) {
                reactionApplies++
                val expected =
                    ReactionEntity(
                        reaction.getValue("messageId").jsonPrimitive.content,
                        sender,
                        reaction.getValue("emoji").jsonPrimitive.contentOrNull,
                        reaction.getValue("at").jsonPrimitive.long,
                    )
                coVerify(exactly = 1) { rig.reactions.apply(expected) }
            }
            coVerify(exactly = reactionApplies) { rig.reactions.apply(any()) }
        }

        private fun checkRoster(
            label: String,
            pinned: JsonObject?,
            before: GroupEntity?,
        ) {
            val row = rig.groupMap[groupId]
            if (pinned == null) {
                assertEquals("$label: the group row untouched", before, row)
                return
            }
            assertNull("$label: pinned from nothing", before)

            fun ids(key: String) = pinned.getValue(key).jsonArray.map { parties.getValue(it.jsonPrimitive.content).nodeId }
            assertEquals(label, ids("members"), GroupMembersStore.decode(checkNotNull(row).members))
            assertEquals(label, ids("departed"), GroupMembersStore.decode(row.departed))
            assertEquals(label, parties.getValue(pinned.getValue("createdBy").jsonPrimitive.content).nodeId, row.createdBy)
        }

        private fun checkCalls(
            label: String,
            applies: JsonObject,
            env: RelayEnvelope,
            before: List<Int>,
            isSeedDm: Boolean,
        ) {
            val sender = env.senderId

            fun <T> delta(
                list: List<T>,
                index: Int,
            ) = list.drop(before[index])
            assertEquals(
                "$label: key-request answer",
                listOfNotNull(
                    (groupId to sender).takeIf {
                        applies["redistribute"] != null
                    },
                ),
                delta(rig.redistributed, 0),
            )
            val reset = applies["resetAnswer"] != null
            assertEquals("$label: seed flush", listOfNotNull((sender to true).takeIf { reset }), delta(rig.groupKeysFlushed, 1))
            assertEquals("$label: re-seal", listOfNotNull(sender.takeIf { reset }), delta(rig.resealed, 2))
            val replay = applies["custodyReplay"]?.jsonPrimitive?.boolean == true
            assertEquals("$label: custody replay", listOfNotNull((groupId to sender).takeIf { replay }), delta(rig.custodyReplays, 3))
            val pinned = applies["groupPinned"] != null
            assertEquals(
                "$label: seed custody replay",
                listOfNotNull((groupId to env.id).takeIf { pinned }),
                delta(rig.seedCustodyReplays, 4),
            )
            val root = applies["groupRoot"]?.jsonObject
            val adoptions = delta(rig.rootAdoptions, 5)
            assertEquals("$label: root asks", if (isSeedDm) 1 else 0, adoptions.size)
            adoptions.forEach { (from, gk) ->
                assertEquals(label, sender, from)
                assertEquals(label, root?.getValue("version")?.jsonPrimitive?.int, gk.gr?.version)
                val minter =
                    root
                        ?.getValue("minter")
                        ?.jsonPrimitive
                        ?.content
                        ?.let { parties.getValue(it).nodeId }
                assertEquals("$label: the root's minter", minter, gk.gr?.minter)
                assertEquals("$label: the root", root?.getValue("rootSha256")?.jsonPrimitive?.contentOrNull, gk.gr?.root?.let(::sha256Hex))
            }
            val ctls = delta(rig.rootCtls, 6)
            assertEquals("$label: root exchange", if (isSeedDm) 1 else 0, ctls.size)
            ctls.forEach { assertEquals(label, root?.getValue("adopted")?.jsonPrimitive?.boolean == true, it.third) }
        }

        private fun checkSealsBack(
            label: String,
            applies: JsonObject,
            env: RelayEnvelope,
            sealsBefore: Int,
            requestDue: Boolean,
        ) {
            val seals =
                sealed.drop(sealsBefore).filterNot { (_, plaintext, _) ->
                    // A key request's seal hangs on the wall-clock age gate (see the test's KDoc): neither required nor
                    // forbidden here.
                    requestDue && MessageContent.decode(plaintext)?.ctl == MessageContent.CTL_GROUP_KEY_REQ
                }
            val expected =
                listOfNotNull(
                    "receipt:${env.id}".takeIf { applies.getValue("acksBack").jsonPrimitive.boolean },
                    applies["groupKeyAckBack"]?.jsonPrimitive?.intOrNull?.let { "groupKeyAck:$it" },
                )
            val actual =
                seals.map { (to, plaintext, scheme) ->
                    assertEquals("$label: sealed back to the sender", env.senderId, to)
                    val content =
                        if (scheme ==
                            EncEnvelope.VERSION_DM_V3
                        ) {
                            MessageContentV2.decode(plaintext)
                        } else {
                            MessageContent.decode(plaintext)
                        }
                    when (content?.ctl) {
                        MessageContent.CTL_RECEIPT -> "receipt:${content.ack}"
                        MessageContent.CTL_GROUP_KEY_ACK -> "groupKeyAck:${content.gk?.ackEpoch}"
                        else -> "other:${content?.ctl}"
                    }
                }
            assertEquals("$label: seals back", expected.sorted(), actual.sorted())
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private class Snapshot(
        val rows: Set<String>,
        val receipts: Set<Pair<String, String>>,
        val group: GroupEntity?,
        val counts: List<Int>,
        val drops: Long,
    )

    private fun JsonObject.hex(key: String): ByteArray = getValue(key).jsonPrimitive.content.fromHex()

    /** A vector file's identity as this test's [Party]: the same raw keys, so it opens and signs what the file holds. */
    private fun vectorParty(
        file: JsonObject,
        name: String,
    ): Party {
        val vector = VectorParty.identity(file, name)
        return Party(vector.crypto, vector.bundle, vector.agreementScalar)
    }

    /**
     * Bob's rig for one `ratchet-v1.json` negative case: the X25519 prekey it holds (none, or `bobSpk1`) and, for a
     * post-quantum case whose Bob holds `bobKem1` (kpkid 1, `kats.mlkem1024`'s seed), post-quantum on and that KEM seed.
     */
    private fun TestScope.negativeRig(
        case: JsonObject,
        keys: Map<String, RatchetCrypto.KeyPair>,
        bob: Party,
        kemKat: JsonObject,
    ): Rig {
        val name = case.getValue("name").jsonPrimitive.content
        val holds =
            case
                .getValue("parties")
                .jsonObject
                .getValue("bob")
                .jsonObject
                .getValue("holdsPrekeys")
                .jsonArray
                .map { it.jsonPrimitive.content }
        check(holds.isEmpty() || holds == listOf("bobSpk1")) { "$name: the rig holds one prekey, id $SPK_ID" }
        // A post-quantum case's Bob holds bobKem1 (kpkid 1, kats.mlkem1024's seed): post-quantum on, and that seed.
        val kemHolds =
            case
                .getValue("parties")
                .jsonObject
                .getValue("bob")
                .jsonObject["holdsKemPrekeys"]
                ?.jsonArray
                ?.map { it.jsonPrimitive.content }
                .orEmpty()
        check(kemHolds.isEmpty() || kemHolds == listOf(kemKat.getValue("prekey").jsonPrimitive.content)) {
            "$name: the rig holds one KEM prekey, kpkid 1"
        }
        return Rig(
            backgroundScope,
            self = bob,
            selfSpk = keys.getValue("bobSpk1"),
            holdsSpk = holds.isNotEmpty(),
            pq = kemHolds.isNotEmpty(),
            selfKemSeed = if (kemHolds.isNotEmpty()) kemKat.hex("seed") else PqCrypto.mlKemNewSeed(),
        )
    }

    /** `ratchet-v1.json`'s `profiles.prekeys`, by name, as key pairs. */
    private fun vectorPrekeys(file: JsonObject): Map<String, RatchetCrypto.KeyPair> =
        file
            .getValue("profiles")
            .jsonObject
            .getValue("prekeys")
            .jsonArray
            .map { it.jsonObject }
            .associate { it.getValue("name").jsonPrimitive.content to RatchetCrypto.KeyPair(it.hex("priv"), it.hex("pub")) }

    @Test
    fun theProfileVersionOrdersLwwAndFallsBackToSentAtForAPeerWithoutTheField() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()

            // version wins over sentAt: a frame published later but carrying an OLDER version must not
            // overwrite the newer profile — that is the re-publish case (fresh stamp, unchanged profile).
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 50L, name = "New"))
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 99L, prekey = null, version = 20L, name = "Old"))
            assertEquals("New", rig.peerMap[alice.nodeId]?.name)
            assertEquals(50L, rig.peerMap[alice.nodeId]?.updatedAt)

            // A peer predating the field sends no version, and for those sentAt IS the version.
            val bob = party()
            rig.deliver(bob, rig.profileWithPrekey(bob, sentAt = 70L, prekey = null, version = null, name = "Legacy"))
            assertEquals("Legacy", rig.peerMap[bob.nodeId]?.name)
            assertEquals(70L, rig.peerMap[bob.nodeId]?.updatedAt)
        }

    // --- the open-to-chat profile flag (rides both profile paths under the presentation watermark) ---

    @Test
    fun theOpenToChatFlagArrivesWithTheCleartextProfileAndLeavesByOmission() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, openToChat = true))
            assertTrue(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
            // A newer profile without the key is the peer switching it off: absence reads false.
            rig.deliver(alice, rig.profile(alice, sentAt = 11L))
            assertFalse(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
            // A re-served older copy cannot switch it back on.
            rig.deliver(alice, rig.profile(alice, sentAt = 10L, openToChat = true))
            assertFalse(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
        }

    @Test
    fun theSealedProfileCarriesTheFlagAndAStaleOneCannotRevertIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            assertFalse(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
            val author = V2Author(alice, rig)
            rig.deliver(
                alice,
                author.dm(
                    "ctl-otc-1",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "", version = 20L, openToChat = true),
                ),
            )
            assertTrue(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
            assertEquals(20L, rig.peerMap[alice.nodeId]?.updatedAt)
            // An older sealed update is ignored whole, flag included.
            rig.deliver(
                alice,
                author.dm("ctl-otc-2", "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "Ann", status = "", version = 15L)),
            )
            assertTrue(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
            // A newer one that omits it switches it off — the sealed path copies the whole presentation set.
            rig.deliver(
                alice,
                author.dm("ctl-otc-3", "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "Ann", status = "", version = 30L)),
            )
            assertFalse(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
        }

    @Test
    fun aPrekeyOnlyAdmissionOfAnOlderProfileDoesNotRegressTheFlag() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm(
                    "ctl-otc-4",
                    "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "", version = 100L, openToChat = true),
                ),
            )
            assertTrue(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
            // Older on the presentation clock, newer on the prekey clock (the ADR 022 race): admitted for its
            // prekey only, so the flag — a presentation field — must not move.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 50L, prekey = signedPrekey(alice), version = 50L))
            assertTrue("the stale half must not revert the flag", checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
        }

    @Test
    fun anOpenToChatFlipProducesNoStatusNotice() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.peerMap[alice.nodeId] =
                PeerEntity(nodeId = alice.nodeId, pubKey = alice.bundle.encoded, name = "Peer", updatedAt = 1L)
            rig.msgMap["m1"] = MessageEntity(id = "m1", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)
            val profile = rig.profile(alice, name = "Peer", sentAt = 99L, openToChat = true)
            rig.pipeline.onDeliver(alice.sign(profile), profile, alice.nodeId)
            assertTrue(checkNotNull(rig.peerMap[alice.nodeId]).openToChat)
            assertTrue("a flag flip is not a rename or a new photo", rig.msgMap.values.none { it.isStatusNotice })
        }

    @Test
    fun aRepublishedProfileDoesNotAdvanceTheWatermarkSoItIsNotMistakenForAnEdit() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L))
            // Same profile, refreshed publish stamp — exactly what republishProfileIfStale emits to keep the
            // frame inside custody's `sentAt + ttl` window. The watermark must track the version, not the stamp.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 9_000L, prekey = null, version = 10L))
            assertEquals(10L, rig.peerMap[alice.nodeId]?.updatedAt)
        }

    @Test
    fun aSealedProfileUpdateCannotSuppressTheCleartextFrameCarryingThePrekey() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val prekey = signedPrekey(alice)
            // Pin the key at an early version, so the prekey watermark sits well behind the presentation one.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 10L, prekey = null, version = 10L, name = "Ann"))

            // A sealed CTL_PROFILE carries presentation only — never a prekey (ADR 020) — yet advances
            // `updatedAt`. This is the real field race: a live spool EVENT delivers it before the heal round
            // pulls the cleartext profile behind it.
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("ctl-p1", "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "Newest", status = "", version = 100L)),
            )
            assertEquals("Newest", rig.peerMap[alice.nodeId]?.name)
            assertEquals(100L, rig.peerMap[alice.nodeId]?.updatedAt)

            // Now the cleartext frame carrying the prekey arrives, older on the presentation clock. Under one
            // shared watermark it was dropped whole, so the prekey never landed and a broken DM session with
            // an Internet-only peer could never be re-established.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 50L, prekey = prekey, version = 50L, name = "Older"))

            assertEquals(b64(prekey.pub), rig.peerMap[alice.nodeId]?.prekeyPub)
            assertEquals("the stale half must not revert presentation", "Newest", rig.peerMap[alice.nodeId]?.name)
            assertEquals("nor drag the watermark back", 100L, rig.peerMap[alice.nodeId]?.updatedAt)
        }

    @Test
    fun aPrekeyOlderThanTheOneWeHoldIsIgnoredOnItsOwnWatermark() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val newer = signedPrekey(alice, id = 9)
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 80L, prekey = newer, version = 80L))
            assertEquals(9, rig.peerMap[alice.nodeId]?.prekeyId)

            // A re-served older profile must not roll the prekey back, and must not clear it either.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 40L, prekey = signedPrekey(alice, id = 3), version = 40L))
            assertEquals(9, rig.peerMap[alice.nodeId]?.prekeyId)

            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 41L, prekey = null, version = 41L))
            assertEquals(9, rig.peerMap[alice.nodeId]?.prekeyId)
        }

    @Test
    fun aClearedPrekeyPinIsNotReopenedByAReservedOlderProfile() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 80L, prekey = signedPrekey(alice, id = 9), version = 80L))
            // The peer downgrades: a newer profile carrying no prekey clears the pin (ADR 020).
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 100L, prekey = null, version = 100L))
            assertEquals(null, rig.peerMap[alice.nodeId]?.prekeyId)

            // Custody re-serves the pre-downgrade profile. The clear advanced the prekey watermark, so this
            // must not look newer and re-pin a key the peer has stopped serving.
            rig.deliver(alice, rig.profileWithPrekey(alice, sentAt = 50L, prekey = signedPrekey(alice, id = 3), version = 50L))
            assertEquals(null, rig.peerMap[alice.nodeId]?.prekeyId)
        }

    // --- group sender-key ratchet (v2 group form): seed adoption over real ctl DMs + the group decrypt path ---

    /** Drives a real [GroupRatchetEngine] as one group member authoring group-form frames toward the rig. */
    private inner class GroupRatchetAuthor(
        val party: Party,
        val groupId: String,
        at: Long = 5L,
    ) {
        private val engine = GroupRatchetEngine()
        var chain = engine.mint(groupId, party.nodeId, prevEpoch = 0, now = at)

        fun seed() = GroupSeed(epoch = chain.epoch, seed = chain.seed, mintedAt = chain.mintedAt)

        /** Models a device wipe: all chain state lost, numbering restarts at 1 with a fresh mint. */
        fun wipeAndRemint(at: Long) {
            chain = engine.mint(groupId, party.nodeId, prevEpoch = 0, now = at)
        }

        /** [content] sealed on this member's chain under the `gcall` beacon's AAD: sealed once, wrapped per envelope. */
        fun sealBeacon(content: MessageContent): EncEnvelope {
            val sealed = checkNotNull(engine.seal(chain, content.encode(), GroupTalkSeal.beaconAad(party.nodeId, groupId)))
            chain = sealed.chain
            return EncEnvelope(
                v = EncEnvelope.VERSION_RATCHET,
                nonce = sealed.nonce,
                ct = sealed.ct,
                keys = emptyList(),
                g = GroupRatchetHeader(se = sealed.header.se, n = sealed.header.n),
            )
        }

        fun groupFrame(
            group: GroupInfo,
            id: String,
            body: String,
            sentAt: Long = 5L,
            ctl: Int? = null,
            rp: ReactionPayload? = null,
            sc: ScopeConfigPayload? = null,
            styles: List<StyleSpan> = emptyList(),
            lang: Int? = null,
            reads: Int? = null,
            gt: GroupTalkKeyPayload? = null,
            /** Seals these bytes in place of the content's: a hostile or newer member's plaintext. */
            plaintextOverride: ByteArray? = null,
        ): RelayEnvelope {
            val aad = MessageCrypto.header(id, party.nodeId, sentAt, groupId)
            val plain =
                plaintextOverride
                    ?: MessageContent(
                        body = body,
                        ctl = ctl,
                        rp = rp,
                        sc = sc,
                        styles = styles,
                        lang = lang,
                        reads = reads,
                        gt = gt,
                    ).encode()
            val sealed = checkNotNull(engine.seal(chain, plain, aad))
            chain = sealed.chain
            return RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = party.nodeId,
                sentAt = sentAt,
                group = group,
                payload =
                    WireCodec.encodePayload(
                        ChatContent(
                            enc =
                                EncEnvelope(
                                    v = EncEnvelope.VERSION_RATCHET,
                                    nonce = sealed.nonce,
                                    ct = sealed.ct,
                                    keys = emptyList(),
                                    g = GroupRatchetHeader(se = sealed.header.se, n = sealed.header.n),
                                ),
                        ),
                    ),
            )
        }
    }

    /** Seeds the rig's group row + returns the wire GroupInfo, both from the derived id. */
    private fun Rig.seedRatchetGroup(vararg others: Party): GroupInfo {
        val members = listOf(self.nodeId) + others.map { it.nodeId }
        val id = Conversations.groupIdFor(members)
        seedGroup(id, members = members, createdBy = others.first().nodeId)
        return group(members = members, createdBy = others.first().nodeId)
    }

    @Test
    fun aSeedCtlDmAdoptsTheChainAndIsNeverPersistedOrAcked() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            // Accepted, so the ack below is not held as a quiet member's would be (ADR 2026-12.ajfq; the quiet cases follow).
            rig.settings.accepted.value = setOf(group.id)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            // The chain was adopted through the real ctl path…
            assertEquals(1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            // …the ctl frame was never persisted, notified, or acked as a message…
            assertFalse(rig.msgMap.containsKey("seed1"))
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            // …and an adoption ack rode back to the sender as an ordinary v2 ctl DM.
            assertTrue(rig.originated.any { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
        }

    // --- a quiet member's seed ack and key request wait (ADR 2026-12.ajfq, #377) ---

    /**
     * A seed from a co-member whose intro made us a responder that has never sealed, in a group that is still a request:
     * adopted, its custody replayed, and no ack — an ack sealed there would confirm the sender and answer its intro. The
     * outbox re-sends the seed, and the first copy after the user accepts the group is acked.
     */
    @Test
    fun aSeedFromAQuietCoMemberIsAdoptedUnackedUntilTheGroupIsAccepted() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val seed = GroupRatchetAuthor(alice, group.id).seed()
            val from = V2Author(alice, rig)

            fun acksToAlice() = rig.originated.count { it.type == FrameType.CHAT && it.recipientId == alice.nodeId }
            rig.deliver(
                alice,
                from.dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(seed))),
            )

            assertEquals("adopted", 1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            assertEquals("no ack while quiet", 0, acksToAlice())
            assertTrue(rig.metrics.groups().groupSeedAcksHeld >= 1)
            assertEquals("nothing sealed on the row", 0, checkNotNull(rig.ratchet.sessionFor(alice.nodeId)).sendEpoch)

            // A re-send while still a request: held again.
            rig.deliver(
                alice,
                from.dm("seed2", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(seed))),
            )
            assertEquals(0, acksToAlice())

            // The user accepts the group: the gate opens by its group clause, and the next re-send is acked.
            rig.settings.accepted.value = setOf(group.id)
            rig.deliver(
                alice,
                from.dm("seed3", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(seed))),
            )
            assertEquals("acked once accepted", 1, acksToAlice())
            assertTrue(checkNotNull(rig.ratchet.sessionFor(alice.nodeId)).sendEpoch > 0)
        }

    /**
     * A key request toward a quiet sender is held without spending the request budget: nothing is sent, logged or marked,
     * so once the group is accepted the next undecryptable frame asks at once rather than an hour on.
     */
    @Test
    fun aKeyRequestTowardAQuietSenderIsHeldWithoutSpendingTheBudget() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            // Alice's intro: a ctl nothing answers, so this phone holds her session as a responder that has never sealed.
            rig.deliver(alice, V2Author(alice, rig).dm("intro", "", ctl = MessageContent.CTL_RECEIPT, ack = "nothing-of-ours"))
            assertTrue(RatchetSessions.neverSealed(checkNotNull(rig.ratchet.sessionFor(alice.nodeId))))

            fun chatFramesToAlice() = rig.originated.count { it.type == FrameType.CHAT && it.recipientId == alice.nodeId }
            val fresh = System.currentTimeMillis() // the pipeline age-gates on the real clock
            (1..4).forEach { rig.deliver(alice, author.groupFrame(group, id = "nk$it", body = "x", sentAt = fresh)) }
            assertEquals("held while quiet", 0, chatFramesToAlice())
            assertEquals(0L, rig.metrics.groups().groupKeyRequestsSent)
            assertTrue(rig.metrics.groups().groupKeyRequestsHeld >= 1)
            assertEquals(0, checkNotNull(rig.ratchet.sessionFor(alice.nodeId)).sendEpoch)

            // Accepted: the very next undecryptable frame asks, the budget unspent.
            rig.settings.accepted.value = setOf(group.id)
            rig.deliver(alice, author.groupFrame(group, id = "nk5", body = "x", sentAt = fresh))
            assertEquals(1, chatFramesToAlice())
            assertEquals(1L, rig.metrics.groups().groupKeyRequestsSent)
        }

    @Test
    fun aSealedDmReceiptFlipsTheTickWithoutPurgingCustody() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // Our outbound DM to alice: known to messages (the forged-ack guard reads its recipient)
            // and held in our own custody, exactly the state after a real send.
            rig.msgMap["dm-out"] =
                MessageEntity(id = "dm-out", senderId = rig.self.nodeId, recipientId = alice.nodeId, body = "", sentAt = 1L)
            val outbound = rig.dmChat(rig.self, alice, id = "dm-out", body = "hi")
            rig.forwardSync.onSeen(rig.self.sign(outbound), outbound, ForwardStore.ORIGIN_SELF)

            rig.deliver(alice, V2Author(alice, rig).dm("ctl-r1", "", ctl = MessageContent.CTL_RECEIPT, ack = "dm-out"))

            // The tick flipped through the sealed path, on the radio plane it arrived by…
            coVerify(exactly = 1) { rig.messages.markReceived("dm-out", DeliveryPlane.Nearby) }
            // …but nothing vaccine-purged: a carrier can't read a sealed receipt, so nobody purges —
            // the delivered DM ages out on the custody TTL uniformly (the retirement contract).
            assertTrue(rig.forwardStore.has("dm-out"))
            // And the ctl frame kept the machinery contract: no row, no notification, no ack-of-an-ack.
            assertFalse(rig.msgMap.containsKey("ctl-r1"))
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aDeliveredDmAcksSealedWhenTheAuthorIsCapable() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("v2-cap1", "hello"))

            assertEquals("hello", rig.msgMap["v2-cap1"]?.body)
            // The ack rode back sealed — an ordinary v2 ctl chat frame, never a cleartext RECEIPT…
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
            val ctlAck = rig.originated.single { it.type == FrameType.CHAT && it.recipientId == alice.nodeId }
            // …custodial like any chat frame, so its sentAt must carry the wall clock (work item #16).
            assertEquals(42L, ctlAck.sentAt)
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            // Sealed-era custody contract: the delivered DM stays in our own custody (nobody purges;
            // it ages out on the TTL with every carrier's copy — that convergence IS the retirement).
            assertTrue(rig.forwardStore.has("v2-cap1"))
        }

    @Test
    fun aSealedDmReceiptCarriesTheRoomTicksWaitingForItsAuthor() =
        runTest {
            // The field case aa27's carriers missed (ADR 2026-09.y5f3): the DM came off the spool, so its
            // receipt was sealed instantly — a frame already going to the author, and now a ride too.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.ackSync.giveBackRiding(alice.nodeId, listOf("room-1", "room-2"))
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("v2-ride", "hello"))

            assertEquals(1, rig.originated.count { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertEquals("both room ticks rode the receipt", 2L, rig.metrics.receipts().receiptsRidden)
            assertEquals("nothing left waiting", 0, rig.ackSync.ridingFor(alice.nodeId))
            rig.ackSync.owe("room-1", alice.nodeId)
            assertEquals("and a re-serve of the post parks nothing", 0, rig.ackSync.ridingFor(alice.nodeId))
        }

    /**
     * A DM off the board with no coalescer to hold its ✓✓ (ADR 2026-10.x9fa): the signed tick is sealed at once and takes
     * the room riders, while its compact copy offered to the board names the DM alone — under the signed tick's own id
     * and stamp, so the two dedupe as one — and the id is released from any hold.
     */
    @Test
    fun aLoraDmWithNoCoalescerOffersACompactTickNamingOnlyTheDm() =
        runTest {
            val rig = Rig(backgroundScope, withDmAcks = false)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.ackSync.giveBackRiding(alice.nodeId, listOf("room-1", "room-2"))
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("lora-dm", "over the hills"), kind = TransportKind.LoRa)

            val signed = rig.originated.single { it.type == FrameType.CHAT && it.recipientId == alice.nodeId }
            assertEquals("the riders rode the signed tick", 2L, rig.metrics.receipts().receiptsRidden)
            val (to, frameId, content) = rig.loraReceipts.single()
            assertEquals(alice.nodeId, to)
            assertEquals("under the signed tick's id", signed.id, frameId)
            assertEquals(MessageContent.CTL_RECEIPT, content.ctl)
            assertEquals("lora-dm", content.ack)
            assertNull("no room rider goes on the air", content.acks)
            assertEquals(listOf(alice.nodeId to listOf("lora-dm")), rig.releasedTicks)
            assertTrue(rig.heldTicks.isEmpty())
        }

    // --- crypto scheme v3 and the unsigned door (ADR 059) ---

    /** The unsigned form of [env]: `relay = false`, an empty signature — what `MeshManager.sealDeliveryTick` sends a v3 author. */
    private fun unsigned(env: RelayEnvelope): WireEnvelope =
        WireEnvelope(relay = false, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))

    /** [env] with its ciphertext replaced by garbage under the same (v3) header — a forgery that will fail the AEAD. */
    private fun forged(env: RelayEnvelope): RelayEnvelope {
        val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(env.payload)?.enc)
        val junk =
            EncEnvelope(
                v = enc.v,
                nonce = enc.nonce,
                ct = ByteArray(enc.ct.size) { (it * 37 + 11).toByte() },
                keys = emptyList(),
                r = enc.r,
            )
        return RelayEnvelope(
            env.type,
            env.id,
            env.senderId,
            env.sentAt,
            env.recipientId,
            env.group,
            WireCodec.encodePayload(ChatContent(enc = junk)),
        )
    }

    /** Our outbound DM [id] to [peer], as the forged-ack guard and the custody store know it after a real send. */
    private suspend fun Rig.ownDmTo(
        peer: Party,
        id: String,
    ) {
        msgMap[id] = MessageEntity(id = id, senderId = self.nodeId, recipientId = peer.nodeId, body = "", sentAt = 1L)
        val outbound = dmChat(self, peer, id = id, body = "hi")
        forwardSync.onSeen(self.sign(outbound), outbound, ForwardStore.ORIGIN_SELF)
    }

    @Test
    fun anUnsignedV3TickFromAPinnedPeerAppliesTheReceipt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dmOut = FrameId.new()
            rig.ownDmTo(alice, dmOut)
            // A tick from a confirmed session, the unsigned tick a sender of this stage sends (it signs one riding an init).
            val author = V2Author(alice, rig)
            rig.deliver(alice, author.dm("hello-1", "hello"))
            rig.confirm(author)
            rig.originated.clear()

            val tick = author.dm("tick-1", "", ctl = MessageContent.CTL_RECEIPT, ack = dmOut, v3 = true)
            assertNull(
                WireCodec
                    .decodePayload<ChatContent>(tick.payload)
                    ?.enc
                    ?.r
                    ?.init,
            )
            rig.pipeline.onDeliver(unsigned(tick), tick, alice.nodeId, TransportKind.Bluetooth)

            coVerify(exactly = 1) { rig.messages.markReceived(dmOut, DeliveryPlane.Bluetooth) }
            assertEquals(0L, rig.drops(DropReason.UNSIGNED_REFUSED))
            assertEquals(0L, rig.drops(DropReason.SIG_INVALID))
            // A ctl frame, so no row, no ack-of-an-ack, and — being relay = false — nothing custodied.
            assertFalse(rig.msgMap.containsKey("tick-1"))
            assertTrue(rig.originated.none { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertFalse(rig.forwardStore.has("tick-1"))
        }

    @Test
    fun theUnsignedDoorRefusesEveryOtherShape() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dmOut = FrameId.new()
            rig.ownDmTo(alice, dmOut)
            val author = V2Author(alice, rig)

            // Flooded: the signature is what every relay and carrier would need, so an empty one is refused.
            val flooded = author.dm("u-relay", "", ctl = MessageContent.CTL_RECEIPT, ack = dmOut, v3 = true)
            rig.pipeline.onDeliver(
                WireEnvelope(relay = true, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(flooded)),
                flooded,
                alice.nodeId,
            )
            assertEquals(1L, rig.drops(DropReason.UNSIGNED_REFUSED))
            assertFalse("never custodied either", rig.forwardStore.has("u-relay"))

            // Addressed to someone else: not our tick, not our session.
            val foreign = author.dm("u-foreign", "", ctl = MessageContent.CTL_RECEIPT, ack = dmOut, v3 = true)
            val reAddressed = RelayEnvelope(foreign.type, foreign.id, foreign.senderId, foreign.sentAt, bob.nodeId, null, foreign.payload)
            rig.pipeline.onDeliver(unsigned(reAddressed), reAddressed, alice.nodeId)
            assertEquals(2L, rig.drops(DropReason.UNSIGNED_REFUSED))

            // A v2 envelope: the right shape at the door, the wrong scheme behind it.
            val v2 = author.dm("u-v2", "", ctl = MessageContent.CTL_RECEIPT, ack = dmOut)
            rig.pipeline.onDeliver(unsigned(v2), v2, alice.nodeId)
            assertEquals(3L, rig.drops(DropReason.UNSIGNED_REFUSED))

            // A cleartext DM with no seal at all.
            val clear = rig.dmChat(alice, rig.self, id = "u-clear", body = "hello")
            rig.pipeline.onDeliver(unsigned(clear), clear, alice.nodeId)
            assertEquals(4L, rig.drops(DropReason.UNSIGNED_REFUSED))
            assertFalse(rig.msgMap.containsKey("u-clear"))

            // A v3 plain chat with its signature stripped: it OPENS, and is refused anyway — before commit, so
            // the chain index is untouched and the genuine signed copy still delivers afterwards.
            val plain = author.dm("u-plain", "a real message", v3 = true)
            rig.pipeline.onDeliver(unsigned(plain), plain, alice.nodeId)
            assertEquals(5L, rig.drops(DropReason.UNSIGNED_REFUSED))
            assertFalse(rig.msgMap.containsKey("u-plain"))
            rig.deliver(alice, plain)
            assertEquals("a real message", rig.msgMap["u-plain"]?.body)

            coVerify(exactly = 0) { rig.messages.markReceived(dmOut, any()) }
            assertEquals(0, rig.resetsSent())
        }

    @Test
    fun aMisshapenNonceIsABadHeaderNeverAResetTrigger() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)

            // v3 must carry the field empty; v2 must carry twelve bytes.
            rig.deliver(alice, author.dm("v3-with-nonce", "x", v3 = true, nonceOverride = ByteArray(12)))
            rig.deliver(alice, author.dm("v2-without-nonce", "y", nonceOverride = ByteArray(0)))
            rig.deliver(alice, author.dm("v2-short-nonce", "z", nonceOverride = ByteArray(3)))

            assertEquals(3L, rig.drops(DropReason.RATCHET_BAD_HEADER))
            assertEquals(0L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals(0, rig.resetsSent())
            assertTrue(rig.msgMap.isEmpty())
        }

    @Test
    fun forgedUnsignedFramesFeedNeitherTheResetHeuristicNorTheExistsGate() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            // A live session, so the forgeries carry a header the receiver can resolve — the worst case: confirmed, as the
            // sessions whose ticks a sender of this stage sends unsigned are.
            val real1 = FrameId.new()
            rig.deliver(alice, author.dm(real1, "hello", v3 = true))
            assertEquals("hello", rig.msgMap[real1]?.body)
            rig.confirm(author)
            // (The genuine DM earned its one sealed receipt; nothing below may add another.)
            val receiptsBefore = rig.originated.count { it.type == FrameType.CHAT && it.recipientId == alice.nodeId }
            assertEquals(1, receiptsBefore)

            repeat(RatchetSessions.RESET_DISTINCT_FRAMES) { i ->
                val f = forged(author.dm("forged-$i", "", ctl = MessageContent.CTL_RECEIPT, ack = real1, v3 = true))
                rig.pipeline.onDeliver(unsigned(f), f, alice.nodeId)
            }
            assertEquals(RatchetSessions.RESET_DISTINCT_FRAMES.toLong(), rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals("forgeries anyone can mint must never buy a session reset", 0, rig.resetsSent())

            // A forgery naming an id we already hold must not make us re-acknowledge it: the unsigned door
            // never takes the exists-gate shortcut.
            val oracle = forged(author.dm(real1, "", ctl = MessageContent.CTL_RECEIPT, ack = real1, v3 = true))
            rig.pipeline.onDeliver(unsigned(oracle), oracle, alice.nodeId)
            assertEquals(receiptsBefore, rig.originated.count { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertTrue(rig.originated.none { it.type == FrameType.RECEIPT })

            // And the genuine session is unharmed: the next real v3 frame still opens.
            rig.deliver(alice, author.dm("real-2", "still here", v3 = true))
            assertEquals("still here", rig.msgMap["real-2"]?.body)

            // An unsigned tick from a sender we have never pinned is a missing-key drop, not an unsigned refusal.
            val stranger = party()
            val orphan = V2Author(stranger, rig).dm("orphan", "", ctl = MessageContent.CTL_RECEIPT, ack = real1, v3 = true)
            rig.pipeline.onDeliver(unsigned(orphan), orphan, stranger.nodeId)
            assertEquals(1L, rig.drops(DropReason.NO_SENDER_KEY))
            assertEquals(0L, rig.drops(DropReason.UNSIGNED_REFUSED))
        }

    @Test
    fun aV3DmDecryptsWithItsCompactContentAndItsInlineAcks() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val mine1 = FrameId.new()
            val mine2 = FrameId.new()
            rig.ownDmTo(alice, mine1)
            rig.ownDmTo(alice, mine2)
            val author = V2Author(alice, rig)

            // A real frame id: the receipt names it, and the compact codec carries only canonical ids.
            val dmId = FrameId.new()
            val frame = author.dm(dmId, "compact hello", acks = listOf(mine1, mine2), v3 = true)
            val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(frame.payload)?.enc)
            assertEquals(EncEnvelope.VERSION_DM_V3, enc.v)
            assertEquals(0, enc.nonce.size)
            rig.deliver(alice, frame, kind = TransportKind.Bluetooth)

            assertEquals("compact hello", rig.msgMap[dmId]?.body)
            coVerify(exactly = 1) { rig.messages.markReceived(mine1, DeliveryPlane.Bluetooth) }
            coVerify(exactly = 1) { rig.messages.markReceived(mine2, DeliveryPlane.Bluetooth) }
            // The instant receipt back to a v3 author seals v3 — and, being originated, stays signed and custodied.
            val receipt = rig.originated.single { it.type == FrameType.CHAT && it.recipientId == alice.nodeId }
            val receiptEnc = checkNotNull(WireCodec.decodePayload<ChatContent>(receipt.payload)?.enc)
            assertEquals(EncEnvelope.VERSION_DM_V3, receiptEnc.v)
            assertEquals(0, receiptEnc.nonce.size)
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1L, rig.metrics.seals().dmSealedV3)
            assertEquals(0L, rig.metrics.receipts().ticksUnsigned)
        }

    /**
     * ADR 054: a DM off the board holds its ✓✓ for the coalescer — no instant seal, one id however many
     * copies re-deliver inside the hold — and the batch flushes once as one tick when the hold runs out.
     */
    @Test
    fun aDmHeardOverLoraHoldsItsReceiptThenTicksOnce() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("lora-1", "hello from the hills"), kind = TransportKind.LoRa)

            assertEquals("hello from the hills", rig.msgMap["lora-1"]?.body)
            assertTrue("no instant receipt", rig.originated.none { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertEquals(0L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1L, rig.metrics.lora().loraTickDeferred)
            assertEquals(listOf("lora-1"), rig.dmAcks.pending(alice.nodeId))

            // A second DM joins the batch; a re-delivery of the first (the exists-gate) adds nothing.
            rig.deliver(alice, author.dm("lora-2", "still here"), kind = TransportKind.LoRa)
            rig.deliver(alice, author.dm("lora-1", "hello from the hills"), kind = TransportKind.LoRa)
            assertEquals(listOf("lora-1", "lora-2"), rig.dmAcks.pending(alice.nodeId))
            assertEquals(3L, rig.metrics.lora().loraTickDeferred)

            rig.nowMs += DmAckCoalescer.HOLD_MS
            rig.dmAcks.flushDue()
            assertEquals(listOf(alice.nodeId to listOf("lora-1", "lora-2")), rig.dmFlushes)
            assertTrue(rig.dmAcks.pending(alice.nodeId).isEmpty())
        }

    /** The hold is a LoRa-only trade: a DM off the phone radios keeps today's instant sealed receipt. */
    @Test
    fun aDmHeardOverBluetoothStillAcksInstantly() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)

            rig.deliver(alice, V2Author(alice, rig).dm("ble-1", "next door"), kind = TransportKind.Bluetooth)

            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(0L, rig.metrics.lora().loraTickDeferred)
            assertTrue(rig.dmAcks.pending(alice.nodeId).isEmpty())
        }

    /** An author who cannot read a sealed receipt gets the cleartext one at once — there is nothing to coalesce. */
    @Test
    fun anIncapableAuthorsLoraDmKeepsTheInstantCleartextReceipt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "lora-clear", body = "hi"), kind = TransportKind.LoRa)

            assertTrue(rig.originated.any { it.type == FrameType.RECEIPT })
            assertTrue(rig.dmAcks.pending(alice.nodeId).isEmpty())
            assertEquals(0L, rig.metrics.lora().loraTickDeferred)
        }

    /**
     * ADR 054's piggyback, receive side: a plain sealed DM's `acks` flip our ticks under the same forged-ack
     * guard as a `CTL_RECEIPT` (an id addressed to someone else never flips), and a re-delivered copy never
     * re-applies them — the exists-gate stops it before the decrypt.
     */
    @Test
    fun aPlainDmCarryingInlineAcksFlipsThoseTicksUnderTheForgedAckGuard() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            rig.msgMap["dm-out"] =
                MessageEntity(id = "dm-out", senderId = rig.self.nodeId, recipientId = alice.nodeId, body = "", sentAt = 1L)
            rig.msgMap["dm-x"] =
                MessageEntity(id = "dm-x", senderId = rig.self.nodeId, recipientId = "someone-else", body = "", sentAt = 1L)

            rig.deliver(alice, author.dm("reply-1", "thanks", acks = listOf("dm-out", "dm-x")))

            assertEquals("thanks", rig.msgMap["reply-1"]?.body)
            coVerify(exactly = 1) { rig.messages.markReceived("dm-out", DeliveryPlane.Nearby) }
            coVerify(exactly = 0) { rig.messages.markReceived("dm-x", any()) }

            rig.deliver(alice, author.dm("reply-1", "thanks", acks = listOf("dm-out", "dm-x")))
            coVerify(exactly = 1) { rig.messages.markReceived("dm-out", any()) }
        }

    @Test
    fun aBatchedSealedTickFlipsEveryListedId() =
        runTest {
            // The custody-escalated group tick: one sealed CTL_RECEIPT whose `acks` list covers several
            // messages. The forged-ack guard runs PER id — group sends (null recipient) flip, a DM
            // addressed to someone else does not — and the machinery contract holds (no row, no ack).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)
            rig.msgMap["gm-a"] = MessageEntity(id = "gm-a", senderId = rig.self.nodeId, body = "", sentAt = 1L)
            rig.msgMap["gm-b"] = MessageEntity(id = "gm-b", senderId = rig.self.nodeId, body = "", sentAt = 1L)
            rig.msgMap["dm-x"] = MessageEntity(id = "dm-x", senderId = rig.self.nodeId, recipientId = "bob", body = "", sentAt = 1L)

            rig.deliver(alice, author.dm("tick-b1", "", ctl = MessageContent.CTL_RECEIPT, acks = listOf("gm-a", "gm-b", "dm-x")))

            coVerify { rig.messages.markReceived("gm-a", any()) }
            coVerify { rig.messages.markReceived("gm-b", any()) }
            coVerify(exactly = 0) { rig.messages.markReceived("dm-x", any()) }
            assertFalse(rig.msgMap.containsKey("tick-b1"))
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
        }

    @Test
    fun aDeliveredGroupMessageBatchesItsTickIntoCustodyWhenTheAuthorIsAbsent() =
        runTest {
            // End-to-end: a real group-ratchet delivery owes its tick; with the author absent and
            // sealed-capable, the tick batches and — once past the debounce — escalates through the
            // originate hook (production: sealed relay = true → custody/flood/spool) instead of any
            // unicast receipt.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-t1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            val escalated = mutableListOf<Pair<String, List<String>>>()
            rig.canSealTick = { true }
            rig.originateTickHook = { authorId, ids ->
                escalated += authorId to ids
                true
            }

            rig.deliver(alice, author.groupFrame(group, "g-m1", "hello group"))

            assertEquals("hello group", rig.msgMap["g-m1"]?.body)
            assertTrue("no unicast tick while the batch debounces", rig.originated.none { it.type == FrameType.RECEIPT })
            assertTrue(escalated.isEmpty())

            rig.ackNowMs += AckSync.TICK_BATCH_DEBOUNCE_MS + 1
            rig.ackSync.retryPending()

            assertEquals(listOf(alice.nodeId to listOf("g-m1")), escalated)
        }

    @Test
    fun anIncapableAuthorsDmGetsTheCleartextReceiptAndSelfVaccinates() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice) // pinned but NOT ratchet-capable — the legacy population
            val env = rig.dmChat(alice, rig.self, id = "v1-dm1", body = "old style")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            assertEquals("old style", rig.msgMap["v1-dm1"]?.body)
            // Cleartext receipt flooded (the old author's build can read nothing else)…
            assertTrue(rig.originated.any { it.type == FrameType.RECEIPT })
            // …and our own custody copy followed the same rule every carrier applies to that receipt:
            // captured at delivery (we custody our own inbound DMs now), then vaccine-purged right out.
            assertFalse(rig.forwardStore.has("v1-dm1"))
            // The tombstone half: a stale carrier re-planting the delivered DM is refused.
            rig.forwardSync.onSeen(alice.sign(env), env, ForwardStore.ORIGIN_RELAY)
            assertFalse(rig.forwardStore.has("v1-dm1"))
        }

    /** The sealed receipt the pipeline sent [author] last: our own frame, a DM-form chat to them. */
    private fun Rig.lastReceiptTo(author: Party): RelayEnvelope =
        originated.last {
            it.type == FrameType.CHAT &&
                it.recipientId == author.nodeId
        }

    /**
     * #176: a DM re-delivered past our seen window, inside the re-arm floor, is answered by the receipt we already
     * sealed in this era and still hold in custody, so no second one is minted (ADR 2026-10.8hn6). This test used to
     * pin the opposite: one sealed receipt per copy, each flooded and custodied for a day.
     */
    @Test
    fun aReServedDeliveredDmIsAnsweredByTheReceiptAlreadySealedInItsEra() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            val dm = author.dm("v2-re1", "again")

            rig.deliver(alice, dm)
            val receipt = rig.lastReceiptTo(alice)
            rig.nowMs += DmReAckLedger.FLOOR_MS - 1
            rig.deliver(alice, dm) // a custody re-serve past the router's window: exists-gate path

            assertEquals("again", rig.msgMap["v2-re1"]?.body)
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
            assertEquals(receipt.id, rig.dmReAcks.entry(alice.nodeId, "v2-re1")?.receiptId)
        }

    /** Our receipt is gone from our own custody (quota, a sweep): nobody re-serves it, so the re-delivery re-seals. */
    @Test
    fun aReServedDmWhoseReceiptLeftOurCustodyReAcks() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-gone", "evicted receipt")

            rig.deliver(alice, dm)
            val first = rig.lastReceiptTo(alice)
            rig.forwardStore.remove(first.id)
            rig.deliver(alice, dm)

            assertEquals(2L, rig.metrics.receipts().receiptsSealed)
            val second = rig.lastReceiptTo(alice)
            assertTrue("a fresh receipt, under its own id", second.id != first.id)
            assertTrue("and custodied like the first", rig.forwardStore.has(second.id))
            assertEquals(second.id, rig.dmReAcks.entry(alice.nodeId, "v2-gone")?.receiptId)
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /** An expired receipt the sweep has not reached yet still counts in `has`; it is not live, so it re-seals. */
    @Test
    fun aReServedDmWhoseReceiptExpiredUnsweptReAcks() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-expired", "stale receipt")

            rig.deliver(alice, dm)
            val first = rig.lastReceiptTo(alice)
            rig.forwardStore.age(first.id, ForwardRepository.DEFAULT_TTL_MS + 1)
            assertTrue("unswept", rig.forwardStore.has(first.id))
            rig.deliver(alice, dm)

            assertEquals(2L, rig.metrics.receipts().receiptsSealed)
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * Held in custody is not applied at the author (it custodies a frame before it opens it), so past the floor a
     * re-delivery re-seals even though ours is held, and the floor doubles for the next one.
     */
    @Test
    fun aReServedDmPastItsFloorReAcksAndTheFloorDoubles() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-floor", "heal me")

            rig.deliver(alice, dm)
            rig.nowMs += DmReAckLedger.FLOOR_MS
            rig.deliver(alice, dm)
            assertEquals("past 15 min, held or not", 2L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1, rig.dmReAcks.entry(alice.nodeId, "v2-floor")?.step)

            rig.nowMs += DmReAckLedger.FLOOR_MS
            rig.deliver(alice, dm)
            assertEquals("inside the doubled 30 min floor", 2L, rig.metrics.receipts().receiptsSealed)

            rig.nowMs += DmReAckLedger.FLOOR_MS
            rig.deliver(alice, dm)
            assertEquals(3L, rig.metrics.receipts().receiptsSealed)
            assertEquals(2, rig.dmReAcks.entry(alice.nodeId, "v2-floor")?.step)
        }

    /**
     * A reset re-roots the pair (here the author's, adopted as a replacement): the receipt we sealed under the old root
     * may be unreadable to an author that dropped that era, so the next re-delivery seals exactly one under the new root,
     * and a copy after that is answered by it. The re-delivery is a verbatim re-serve of the old era's frame: it never
     * reaches the ratchet (the signed-first mark takes it), so the era is read from the facade, never from the copy.
     */
    @Test
    fun aReServedDmAfterAResetDrawsExactlyOneReceiptInTheNewEra() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig, at = 5L).dm("v2-reset", "before the reset")

            rig.deliver(alice, dm)
            val oldTag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            assertEquals(oldTag, rig.dmReAcks.entry(alice.nodeId, "v2-reset")?.rootTag)

            rig.deliver(alice, V2Author(alice, rig, at = 60_000L).dm("v2-reset-ctl", "", ctl = MessageContent.CTL_SESSION_RESET))
            assertEquals("the author's replacement was adopted", 60_000L, rig.ratchetStore.session(alice.nodeId)?.establishedAt)
            val newTag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            assertTrue(newTag != oldTag)
            rig.releasedTicks.clear()

            rig.deliver(alice, dm)
            assertEquals("one receipt for the new era", 2L, rig.metrics.receipts().receiptsSealed)
            assertEquals(newTag, rig.dmReAcks.entry(alice.nodeId, "v2-reset")?.rootTag)
            assertEquals("a new era starts its own floor", 0, rig.dmReAcks.entry(alice.nodeId, "v2-reset")?.step)
            assertEquals("a sealed re-ack lets go of any held copy", listOf(alice.nodeId to listOf("v2-reset")), rig.releasedTicks)

            rig.deliver(alice, dm)
            assertEquals("and only one", 2L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /** The signed DM ✓✓ frames sealed, by path, and the re-seals by cause (measurement only). */
    private fun Rig.sealedBy() = metrics.receipts().receiptsDmSealedBy

    private fun Rig.reSealedBy() = metrics.receipts().receiptsReSealedBy

    /**
     * The custody-pressure hypothesis's shape: our receipt left our own custody (evicted at the cap), so the re-delivery
     * seals again and counts as a re-delivery let through by "not live", and nothing else moves.
     */
    @Test
    fun aReDeliveryWhoseReceiptLeftOurCustodyCountsAsNotLive() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-count-gone", "evicted receipt")

            rig.deliver(alice, dm)
            assertEquals(mapOf(DmReceiptPath.FIRST_DELIVERY to 1L), rig.sealedBy())
            assertEquals("a first delivery is no re-seal", emptyMap<DmReSealCause, Long>(), rig.reSealedBy())

            rig.forwardStore.remove(rig.lastReceiptTo(alice).id)
            rig.deliver(alice, dm)

            assertEquals(mapOf(DmReceiptPath.FIRST_DELIVERY to 1L, DmReceiptPath.RE_DELIVERY to 1L), rig.sealedBy())
            assertEquals(mapOf(DmReSealCause.NOT_LIVE to 1L), rig.reSealedBy())
        }

    /** A re-delivery the ledger answers moves the skip alone: no path, no cause. */
    @Test
    fun aSkippedReDeliveryCountsNoSealAndNoCause() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-count-skip", "again")

            rig.deliver(alice, dm)
            rig.deliver(alice, dm)

            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
            assertEquals(mapOf(DmReceiptPath.FIRST_DELIVERY to 1L), rig.sealedBy())
            assertEquals(emptyMap<DmReSealCause, Long>(), rig.reSealedBy())
        }

    /** Past the floor, with our receipt still live: the floor let it through. */
    @Test
    fun aReDeliveryPastItsFloorCountsAsFloorElapsed() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-count-floor", "heal me")

            rig.deliver(alice, dm)
            rig.nowMs += DmReAckLedger.FLOOR_MS
            rig.deliver(alice, dm)

            assertEquals(mapOf(DmReceiptPath.FIRST_DELIVERY to 1L, DmReceiptPath.RE_DELIVERY to 1L), rig.sealedBy())
            assertEquals(mapOf(DmReSealCause.FLOOR_ELAPSED to 1L), rig.reSealedBy())
        }

    /** Our clock stepped back past the receipt's stamp: counted apart from the floor. */
    @Test
    fun aReDeliveryAfterOurClockSteppedBackCountsAsClockBack() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-count-back", "stepped back")

            rig.deliver(alice, dm)
            rig.nowMs -= 1
            rig.deliver(alice, dm)

            assertEquals(mapOf(DmReSealCause.CLOCK_BACK to 1L), rig.reSealedBy())
        }

    /** The author's reset moved the root: the era let it through. */
    @Test
    fun aReDeliveryAfterAResetCountsAsRootChanged() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig, at = 5L).dm("v2-count-reset", "before the reset")

            rig.deliver(alice, dm)
            rig.deliver(alice, V2Author(alice, rig, at = 60_000L).dm("v2-count-reset-ctl", "", ctl = MessageContent.CTL_SESSION_RESET))
            rig.deliver(alice, dm)

            assertEquals(1L, rig.sealedBy()[DmReceiptPath.RE_DELIVERY])
            assertEquals(mapOf(DmReSealCause.ROOT_CHANGED to 1L), rig.reSealedBy())
        }

    /** Evicted from the ledger at its cap: the re-delivery has no entry, and still counts as a re-seal, for that. */
    @Test
    fun aReDeliveryEvictedFromTheLedgerCountsAsNoEntry() =
        runTest {
            val rig = Rig(backgroundScope, reAckCap = 1)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            val dm = author.dm("v2-count-evicted", "first")

            rig.deliver(alice, dm)
            rig.deliver(alice, author.dm("v2-count-next", "second"))
            assertNull(rig.dmReAcks.entry(alice.nodeId, "v2-count-evicted"))
            rig.deliver(alice, dm)

            assertEquals(mapOf(DmReceiptPath.FIRST_DELIVERY to 2L, DmReceiptPath.RE_DELIVERY to 1L), rig.sealedBy())
            assertEquals(mapOf(DmReSealCause.NO_ENTRY to 1L), rig.reSealedBy())
        }

    /** Over the board with no coalescer the ledger is never asked: an unbounded re-seal, counted as such. */
    @Test
    fun aLoraReDeliveryWithNoCoalescerCountsAsUnbounded() =
        runTest {
            val rig = Rig(backgroundScope, withDmAcks = false)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-count-lora", "over the board")

            rig.deliver(alice, dm, kind = TransportKind.Bluetooth)
            rig.deliver(alice, dm, kind = TransportKind.LoRa)

            assertEquals(mapOf(DmReceiptPath.FIRST_DELIVERY to 1L, DmReceiptPath.RE_DELIVERY to 1L), rig.sealedBy())
            assertEquals(mapOf(DmReSealCause.UNBOUNDED to 1L), rig.reSealedBy())
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * A flush's ids: one the ledger held, whose receipt left custody, counts its cause when the tick is recorded; one it
     * never heard of is a first delivery and counts none; and a cause never outlives its claim.
     */
    @Test
    fun aFlushCountsTheCauseOfAnIdTheLedgerHeldWhenItsTickIsRecorded() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-count-flush", "held")
            rig.deliver(alice, dm, kind = TransportKind.Bluetooth)
            rig.forwardStore.remove(rig.lastReceiptTo(alice).id)
            val tag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            val ids = listOf("v2-count-flush", "v2-count-fresh")

            assertEquals(ids, rig.pipeline.claimUnansweredDmAcks(alice.nodeId, ids))
            assertEquals("counted at the record, not the read", emptyMap<DmReSealCause, Long>(), rig.reSealedBy())
            rig.pipeline.recordDmReceipts(alice.nodeId, ids, tag, "tick-count", rig.nowMs)
            rig.pipeline.releaseDmAcks(alice.nodeId, ids)
            assertEquals(mapOf(DmReSealCause.NOT_LIVE to 1L), rig.reSealedBy())

            // A claim given up without a record counts nothing, and leaves nothing for a later record to count.
            rig.forwardStore.remove("tick-count")
            assertEquals(listOf("v2-count-flush"), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-count-flush")))
            rig.pipeline.releaseDmAcks(alice.nodeId, listOf("v2-count-flush"))
            rig.pipeline.recordDmReceipts(alice.nodeId, listOf("v2-count-flush"), tag, "tick-late", rig.nowMs)
            assertEquals(mapOf(DmReSealCause.NOT_LIVE to 1L), rig.reSealedBy())
        }

    /**
     * A flush's id the ledger held for an author who no longer reads a sealed receipt (the ratchet bit gone from the
     * pin): the claim's read stops at the author before the era, and a record counts it as such. Ahead of NOT_LIVE and
     * the ledger's own causes: the receipt here is still live and inside its floor. MeshManager's own flush seals
     * nothing for that author and records nothing, so this count needs the bit back between claim and seal
     * (`MeshManagerTest.aFlushToAnAuthorThatLostTheRatchetBitSendsCleartextAndCountsNoReSeal`).
     */
    @Test
    fun aFlushCountsAnAuthorThatCannotReadASealedReceiptAsAuthorCannotSeal() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-count-unpinned", "held")
            rig.deliver(alice, dm, kind = TransportKind.Bluetooth)
            val tag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            assertNotNull(rig.dmReAcks.entry(alice.nodeId, "v2-count-unpinned"))
            val pinned = checkNotNull(rig.peerMap[alice.nodeId])
            rig.peerMap[alice.nodeId] = pinned.copy(capabilities = pinned.capabilities!! and Protocol.CAP_RATCHET.inv())
            val ids = listOf("v2-count-unpinned")

            assertEquals(ids, rig.pipeline.claimUnansweredDmAcks(alice.nodeId, ids))
            assertEquals("counted at the record, not the read", emptyMap<DmReSealCause, Long>(), rig.reSealedBy())
            rig.pipeline.recordDmReceipts(alice.nodeId, ids, tag, "tick-unpinned", rig.nowMs)
            rig.pipeline.releaseDmAcks(alice.nodeId, ids)

            assertEquals(mapOf(DmReSealCause.AUTHOR_CANNOT_SEAL to 1L), rig.reSealedBy())
            assertEquals("never skipped as answered", 0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * Our own reset, still unanswered (ADR 2026-10.8hn6 meets x9fa's answer gate): the new era's receipt would ride our
     * reset's init unflagged, which the author's incidental floor refuses (#90), so the re-delivery seals nothing, falls
     * back to nothing cleartext, and hands the ✓✓ to MeshManager's hold, sealed once the root moves or on a heal. The
     * ledger is neither consulted to skip it (its entry is the old era's) nor written: only a receipt that was sealed
     * files an era, so the held ✓✓ can never be skipped as already answered.
     */
    @Test
    fun aReServedDmUnderOurOwnUnansweredResetIsHeldNeitherSealedNorSkipped() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            val dm = V2Author(alice, rig).dm("v2-ours", "before our reset")

            rig.deliver(alice, dm)
            val oldTag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            val reset =
                rig.ratchet.sealResetDm(
                    alice.nodeId,
                    alice.bundle.dhPublicKey(),
                    RatchetEngine.PeerPrekey(id = 2, pub = alicePrekey.pub),
                    "reset".toByteArray(),
                    "aad".toByteArray(),
                    rig.nowMs,
                )
            assertTrue("re-rooted: $reset", reset is RatchetSessions.ResetSeal.Sealed)
            assertTrue(checkNotNull(rig.ratchet.rootTagFor(alice.nodeId)) != oldTag)
            val sent = rig.originated.size

            rig.deliver(alice, dm)
            rig.nowMs += DmReAckLedger.MAX_FLOOR_MS
            rig.deliver(alice, dm)

            assertEquals("no receipt under our unanswered reset", 1L, rig.metrics.receipts().receiptsSealed)
            assertEquals("and no skip: the ledger holds the old era only", 0L, rig.metrics.receipts().receiptsReAckSkipped)
            assertEquals("nothing originated, cleartext or sealed", sent, rig.originated.size)
            assertEquals(listOf(alice.nodeId to "v2-ours", alice.nodeId to "v2-ours"), rig.heldTicks)
            assertEquals("a decline files no era", oldTag, rig.dmReAcks.entry(alice.nodeId, "v2-ours")?.rootTag)
            assertEquals(0, rig.dmReAcks.entry(alice.nodeId, "v2-ours")?.step)
        }

    /**
     * First contact: the author's DM arrived v1 and the receipt's own seal opened the session through the prekey path,
     * so there was no root to read before it. The tag comes from that seal, and a second copy is answered by it.
     */
    @Test
    fun aReceiptThatOpenedTheSessionAnswersTheNextCopy() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = rig.dmChat(alice, rig.self, id = "v1-first", body = "hello, stranger")
            assertNull(rig.ratchet.rootTagFor(alice.nodeId))

            rig.deliver(alice, dm)
            val tag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId)) { "the receipt's seal initiated the session" }
            assertEquals(tag, rig.dmReAcks.entry(alice.nodeId, "v1-first")?.rootTag)

            rig.deliver(alice, dm)
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * 8hn6's rule 5 after a v1 first contact (x9fa's 2026-10-29 amendment): our only session is the init our first
     * receipt minted, and the author may hold that receipt in custody without having applied it. Past the floor the
     * re-delivery re-seals under that same init rather than wait on an answer that may never come; held, the ✓✓ would
     * be lost until either side sent again. Our own reset over it is still declined and held (#90).
     */
    @Test
    fun aV1FirstContactsReceiptIsReSealedPastItsFloorUnderItsOwnInitButNeverUnderOurReset() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            val dm = rig.dmChat(alice, rig.self, id = "v1-heal", body = "first words")

            rig.deliver(alice, dm)
            val first = rig.lastReceiptTo(alice)
            val init =
                checkNotNull(
                    WireCodec
                        .decodePayload<ChatContent>(first.payload)
                        ?.enc
                        ?.r
                        ?.init,
                ) { "the first receipt opened the session" }
            rig.nowMs += DmReAckLedger.FLOOR_MS
            rig.deliver(alice, dm)

            assertEquals("past the floor, one more receipt", 2L, rig.metrics.receipts().receiptsSealed)
            val second = rig.lastReceiptTo(alice)
            assertTrue(second.id != first.id)
            val again =
                checkNotNull(
                    WireCodec
                        .decodePayload<ChatContent>(second.payload)
                        ?.enc
                        ?.r
                        ?.init,
                ) { "riding our first-contact init" }
            assertArrayEquals("the same init", init.eph, again.eph)
            assertTrue("nothing held", rig.heldTicks.isEmpty())

            val reset =
                rig.ratchet.sealResetDm(
                    alice.nodeId,
                    alice.bundle.dhPublicKey(),
                    RatchetEngine.PeerPrekey(id = 2, pub = alicePrekey.pub),
                    "reset".toByteArray(),
                    "aad".toByteArray(),
                    rig.nowMs,
                )
            assertTrue("marked over our init: $reset", reset is RatchetSessions.ResetSeal.Sealed)
            rig.nowMs += DmReAckLedger.MAX_FLOOR_MS
            rig.deliver(alice, dm)
            assertEquals("never under our reset", 2L, rig.metrics.receipts().receiptsSealed)
            assertEquals(listOf(alice.nodeId to "v1-heal"), rig.heldTicks)
        }

    /**
     * The other half of the rule above: a **marked** copy's re-ack never rides our own init, first contact or not. There
     * our init would be a race's winner, whose answers re-served to a restored loser are #189 (x9fa's 2026-10-29
     * amendment). Our first-contact init (no reset stamp) is unanswered and a compact-marked DM is re-served past the
     * floor: declined and held, nothing sealed.
     */
    @Test
    fun aMarkedCopysReAckNeverRidesOurOwnFirstContactInit() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            assertNotNull(
                "our first contact",
                rig.ratchet.sealDm(
                    alice.nodeId,
                    alice.bundle.dhPublicKey(),
                    RatchetEngine.PeerPrekey(id = 2, pub = alicePrekey.pub),
                    "hello".toByteArray(),
                    "aad".toByteArray(),
                    rig.nowMs,
                ),
            )
            val ours = checkNotNull(rig.ratchetStore.session(alice.nodeId))
            assertTrue(ours.weAreInitiator && !ours.confirmed && ours.lastResetSentAt == 0L)

            val dm = V2Author(alice, rig).dm("v2-marked", "came compact first")
            rig.msgMap[dm.id] =
                MessageEntity(
                    id = dm.id,
                    senderId = alice.nodeId,
                    recipientId = rig.self.nodeId,
                    conversationId = alice.nodeId,
                    body = "x",
                    sentAt = 5L,
                )
            LoraDirectSeenRepository(rig.db).recordIfAbsent(dm.id, alice.nodeId, rig.nowMs, ratchetDone = true)
            rig.nowMs += DmReAckLedger.FLOOR_MS
            rig.deliver(alice, dm)

            assertEquals("nothing sealed under our init", 0L, rig.metrics.receipts().receiptsSealed)
            assertEquals(0L, rig.metrics.receipts().receiptsSealedFallback)
            assertEquals(listOf(alice.nodeId to "v2-marked"), rig.heldTicks)
        }

    /** A copy off the board still takes the coalescer whatever the ledger holds: LoRa heals a lost tick by its re-ack (ADR 039). */
    @Test
    fun aReServedDmOverLoraStillTakesTheCoalescer() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-lora", "heard twice")

            rig.deliver(alice, dm, kind = TransportKind.Bluetooth)
            rig.deliver(alice, dm, kind = TransportKind.LoRa)

            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
            assertEquals(1L, rig.metrics.lora().loraTickDeferred)
            assertEquals(listOf("v2-lora"), rig.dmAcks.pending(alice.nodeId))
        }

    /**
     * #300, compact then signed: the board's copy waits in the coalescer, the signed copy's re-ack seals at once, and the
     * flush's question finds the id answered, so the flush seals nothing. That the compact tick still goes is
     * `MeshManagerTest`'s; here the ledger's half, through the door the manager uses.
     */
    @Test
    fun aDmHeldOverLoraAndAnsweredByItsSignedCopyLeavesTheFlushNothingToSeal() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-both", "two copies")

            rig.deliver(alice, dm, kind = TransportKind.LoRa)
            rig.deliver(alice, dm, kind = TransportKind.Bluetooth)

            assertEquals("the signed copy's instant receipt", 1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(listOf("v2-both"), rig.dmAcks.pending(alice.nodeId))
            assertEquals(emptyList<String>(), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-both")))
            assertEquals("counted, so reAcksSkipped= stays true", 1L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /** #300, signed then compact: the first delivery's receipt answers the board's later copy at the flush too. */
    @Test
    fun aDmAnsweredOffTheBoardAndHeardOverItLaterLeavesTheFlushNothingToSeal() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-late", "the board was slower")

            rig.deliver(alice, dm, kind = TransportKind.Bluetooth)
            rig.deliver(alice, dm, kind = TransportKind.LoRa)

            assertEquals(listOf("v2-late"), rig.dmAcks.pending(alice.nodeId))
            assertEquals(emptyList<String>(), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-late")))
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
        }

    /** #300, flush then signed: a tick the flush filed answers the signed copy's re-ack, which seals nothing more. */
    @Test
    fun aDmFlushedOffTheHoldIsNotAnsweredAgainByItsSignedCopy() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-flush", "held first")
            rig.deliver(alice, dm, kind = TransportKind.LoRa)
            val tag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))

            assertEquals(listOf("v2-flush"), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-flush")))
            rig.custodyOwnTick("tick-1", alice)
            rig.pipeline.recordDmReceipts(alice.nodeId, listOf("v2-flush"), tag, "tick-1", rig.nowMs)
            rig.pipeline.releaseDmAcks(alice.nodeId, listOf("v2-flush"))

            rig.deliver(alice, dm, kind = TransportKind.Bluetooth)

            assertEquals(0L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
            assertEquals("the ledger keeps the flush's own tick", "tick-1", rig.dmReAcks.entry(alice.nodeId, "v2-flush")?.receiptId)
        }

    /**
     * The claim's point (#300): an id another path is sealing right now draws no seal of ours, whether the ledger has heard
     * of it yet or not, and is not dropped either: that path may not answer it. It stands in for the collector
     * `rootChanges` woke, which detached the hold and is inside its seal, so nothing is recorded and `releaseHeldTicks`
     * finds nothing. The id goes to the hold, and the next flush asks the ledger.
     */
    @Test
    fun anIdAnotherPathIsSealingDrawsNoSecondSealAndIsHeld() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            val dm = author.dm("v2-race", "one event, two sealers")
            rig.deliver(alice, author.dm("v2-open", "opens the session"))
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)

            assertTrue("the other path holds it", rig.dmReAcks.claim(alice.nodeId, "v2-race"))
            rig.deliver(alice, dm)
            assertEquals("the copy delivered", "one event, two sealers", rig.msgMap["v2-race"]?.body)
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertEquals("held, not lost", listOf(alice.nodeId to "v2-race"), rig.heldTicks)
            assertEquals("no skip yet: nothing says it is answered", 0L, rig.metrics.receipts().receiptsReAckSkipped)

            rig.heldTicks.clear()
            assertEquals(
                "a flush that loses it holds it too",
                emptyList<String>(),
                rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-race")),
            )
            assertEquals(listOf(alice.nodeId to "v2-race"), rig.heldTicks)

            rig.dmReAcks.release(alice.nodeId, listOf("v2-race"))
            assertEquals(
                "the winner recorded nothing, so the next flush seals it",
                listOf("v2-race"),
                rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-race")),
            )
        }

    /**
     * A ✓✓ that gave way waits only as long as the claim: the winner may decline just before the session is answered, and
     * no root move comes after that to wake the hold. The winner's release asks for the flush; so does the loser, when
     * the winner let go before it could say it had held the id.
     */
    @Test
    fun theEndOfAContestedClaimFlushesTheHold() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)

            assertEquals(listOf("v2-a"), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-a")))
            rig.pipeline.releaseDmAcks(alice.nodeId, listOf("v2-a"))
            assertTrue("no contest, no flush", rig.contestedFlushes.isEmpty())

            assertEquals(listOf("v2-a"), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-a")))
            assertEquals(emptyList<String>(), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-a")))
            assertTrue("not while the claim stands", rig.contestedFlushes.isEmpty())
            rig.pipeline.releaseDmAcks(alice.nodeId, listOf("v2-a"))
            assertEquals(listOf(alice.nodeId), rig.contestedFlushes)
        }

    /** A declined ✓✓ over the board is held before its compact offer, which suspends: a root flush inside it must find the id. */
    @Test
    fun aDeclinedReceiptOverTheBoardIsHeldBeforeItsCompactTickIsOffered() =
        runTest {
            val rig = Rig(backgroundScope, withDmAcks = false)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            val dm = V2Author(alice, rig).dm("v2-order", "before our reset")
            rig.deliver(alice, dm)
            rig.ratchet.sealResetDm(
                alice.nodeId,
                alice.bundle.dhPublicKey(),
                RatchetEngine.PeerPrekey(id = 2, pub = alicePrekey.pub),
                "reset".toByteArray(),
                "aad".toByteArray(),
                rig.nowMs,
            )

            rig.deliver(alice, dm, kind = TransportKind.LoRa)

            assertEquals(listOf(alice.nodeId to "v2-order"), rig.heldTicks)
            assertEquals("the compact tick still went, after the hold", listOf(1), rig.heldAtLoraOffer)
        }

    /** The author chooses the id, so a claim is the author's: another's on the same id costs this author nothing. */
    @Test
    fun anotherAuthorsClaimOnTheSameIdLeavesThisAuthorsReceiptToSeal() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val other = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)

            assertTrue(rig.dmReAcks.claim(other.nodeId, "v2-shared"))
            rig.deliver(alice, V2Author(alice, rig).dm("v2-shared", "hers"))

            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertTrue(rig.heldTicks.isEmpty())
            assertEquals(rig.lastReceiptTo(alice).id, rig.dmReAcks.entry(alice.nodeId, "v2-shared")?.receiptId)
        }

    /** The ledger's entry is the author's too: a receipt to another author under one id moves neither her era nor her floor. */
    @Test
    fun anotherAuthorsReceiptUnderTheSameIdLeavesThisAuthorsEntry() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val other = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-entry", "hers")
            rig.deliver(alice, dm)
            val entry = checkNotNull(rig.dmReAcks.entry(alice.nodeId, "v2-entry"))

            rig.pipeline.recordDmReceipts(other.nodeId, listOf("v2-entry"), entry.rootTag + 1, "theirs", rig.nowMs)
            rig.deliver(alice, dm)

            assertEquals("her receipt still answers her copy", 1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
            assertEquals(entry.receiptId, rig.dmReAcks.entry(alice.nodeId, "v2-entry")?.receiptId)
        }

    /** Only our own frame under a receipt's id is that receipt: a row anyone else sent under it reads as the receipt gone. */
    @Test
    fun aRowUnderOurReceiptsIdThatIsNotOursReadsAsGone() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-row", "evicted receipt")
            rig.deliver(alice, dm)
            val first = rig.lastReceiptTo(alice)

            rig.forwardStore.remove(first.id)
            val row =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = first.id,
                    senderId = alice.nodeId,
                    sentAt = rig.nowMs,
                    recipientId = rig.self.nodeId,
                    payload = ByteArray(0),
                )
            val wire = alice.sign(row)
            rig.forwardStore.store(CarriedFrame(row, wire.sig, wire.signed), ForwardStore.ORIGIN_RELAY, rig.nowMs)
            rig.deliver(alice, dm)

            assertEquals("it re-seals", 2L, rig.metrics.receipts().receiptsSealed)
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * A first delivery asks the ledger too (#300): a copy that lost the commit race acks with the `isNew` it read before
     * either persist, so `reDelivery` cannot tell it from a true first. The entry the winner filed answers it.
     */
    @Test
    fun aFirstDeliveryTheLedgerFindsAnsweredDrawsNoSecondSeal() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            rig.deliver(alice, author.dm("v2-open", "opens the session"))
            val tag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            rig.custodyOwnTick("tick-race", alice)
            rig.pipeline.recordDmReceipts(alice.nodeId, listOf("v2-commit"), tag, "tick-race", rig.nowMs)

            rig.deliver(alice, author.dm("v2-commit", "lost the race"))

            assertEquals(1L, rig.metrics.receipts().receiptsSealed)
            assertEquals(1L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /**
     * A real seal in flight across a reset's adoption. The compact offer runs past the seal and before its record, with
     * the claim held: the author's reset lands there, and the new era's copy loses the claim and holds the id. The seal
     * then files the root it committed under, not the one held by then, so the next flush finds that era gone and owes the
     * DM a seal in the era the author is on.
     */
    @Test
    fun aSealInFlightAcrossAResetAdoptionStillTicksTheDmInTheNewEra() =
        runTest {
            val rig = Rig(backgroundScope, withDmAcks = false)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val old = V2Author(alice, rig, at = 5L)
            rig.deliver(alice, old.dm("v2-open", "opens the session"))
            val oldTag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            val dm = old.dm("v2-flight", "before the reset")
            rig.duringLoraReceiptOffer = {
                rig.duringLoraReceiptOffer = {}
                assertNull("sealed, and not filed yet", rig.dmReAcks.entry(alice.nodeId, "v2-flight"))
                rig.deliver(alice, V2Author(alice, rig, at = 60_000L).dm("v2-flight-ctl", "", ctl = MessageContent.CTL_SESSION_RESET))
                assertTrue(checkNotNull(rig.ratchet.rootTagFor(alice.nodeId)) != oldTag)
                rig.deliver(alice, dm)
            }

            rig.deliver(alice, dm, kind = TransportKind.LoRa)

            assertEquals("the new era's copy gave way, and holds the id", listOf(alice.nodeId to "v2-flight"), rig.heldTicks)
            assertEquals("filed under the seal's own root", oldTag, rig.dmReAcks.entry(alice.nodeId, "v2-flight")?.rootTag)
            assertEquals("the claim's end woke the hold", listOf(alice.nodeId), rig.contestedFlushes)
            assertEquals(
                "the next flush owes it a seal",
                listOf("v2-flight"),
                rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-flight")),
            )
        }

    /** A seal that threw past its commit lets go of its claim, or the DM could never be sealed again by any path. */
    @Test
    fun aSealThatThrewLetsGoOfItsClaim() =
        runTest {
            val rig = Rig(backgroundScope, withDmAcks = false)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            rig.deliver(alice, author.dm("v2-open", "opens the session"))
            rig.duringLoraReceiptOffer = { error("board gone") }

            // The inbound handler swallows the throw, so the seal running is what shows the offer was reached.
            rig.deliver(alice, author.dm("v2-throw", "over the board"), kind = TransportKind.LoRa)

            assertEquals("the seal ran", 2, rig.originated.count { it.type == FrameType.CHAT })
            assertTrue("a seal that threw kept no claim", rig.dmReAcks.claim(alice.nodeId, "v2-throw"))
        }

    /**
     * The other order of [theEndOfAContestedClaimFlushesTheHold]: the winner lets go while the loser is still holding the
     * id, so `contest` finds no claim, and the loser asks for the flush itself.
     */
    @Test
    fun aLoserWhoseWinnerHasGoneFlushesTheHoldItself() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            assertEquals(listOf("v2-a"), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-a")))
            rig.duringDeclinedHold = {
                rig.duringDeclinedHold = {}
                rig.pipeline.releaseDmAcks(alice.nodeId, listOf("v2-a"))
            }

            assertEquals(emptyList<String>(), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-a")))

            assertEquals(listOf(alice.nodeId), rig.contestedFlushes)
        }

    /** A flush's claims are its own until it lets go, and a path that reads an id as answered keeps no claim on it. */
    @Test
    fun aFlushHoldsOnlyTheIdsItMustSeal() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            rig.deliver(alice, V2Author(alice, rig).dm("v2-done", "answered"))

            assertEquals(listOf("v2-open"), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-done", "v2-open")))

            assertTrue("an answered id is let go at once", rig.dmReAcks.claim(alice.nodeId, "v2-done"))
            assertFalse("the unanswered one is the caller's", rig.dmReAcks.claim(alice.nodeId, "v2-open"))
            rig.pipeline.releaseDmAcks(alice.nodeId, listOf("v2-open"))
            assertTrue(rig.dmReAcks.claim(alice.nodeId, "v2-open"))
        }

    /** A seal that gave up lets go of its id, so the next copy is free to answer: a decline first, then a ledger read that threw. */
    @Test
    fun aDeclineOrAReadThatThrewLetsGoOfItsClaim() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val alicePrekey = RatchetCrypto.generateKeyPair()
            rig.pinRatchetCapable(alice, alicePrekey.pub)
            val dm = V2Author(alice, rig).dm("v2-gave-up", "before our reset")
            rig.deliver(alice, dm)
            rig.ratchet.sealResetDm(
                alice.nodeId,
                alice.bundle.dhPublicKey(),
                RatchetEngine.PeerPrekey(id = 2, pub = alicePrekey.pub),
                "reset".toByteArray(),
                "aad".toByteArray(),
                rig.nowMs,
            )

            rig.deliver(alice, dm)
            assertEquals(listOf(alice.nodeId to "v2-gave-up"), rig.heldTicks)
            assertTrue("a declining winner let go, after it held the id", rig.dmReAcks.claim(alice.nodeId, "v2-gave-up"))
            rig.dmReAcks.release(alice.nodeId, listOf("v2-gave-up"))

            coEvery { rig.peers.find(alice.nodeId) } throws IllegalStateException("store gone")
            runCatching { rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-gave-up")) }
            assertTrue("a read that threw kept no claim", rig.dmReAcks.claim(alice.nodeId, "v2-gave-up"))
        }

    /**
     * 8hn6 rule 2, asked by id: an author who dropped the ratchet bit never reads as answered, or the flush would skip the
     * one form they read. On the re-ack and at the flush alike, and a claim never costs them the cleartext receipt.
     */
    @Test
    fun anAuthorWhoLostTheRatchetBitNeverReadsAsAnswered() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val dm = V2Author(alice, rig).dm("v2-bit", "sealed once")
            rig.deliver(alice, dm)
            assertEquals(1L, rig.metrics.receipts().receiptsSealed)

            rig.pin(alice)

            assertEquals(listOf("v2-bit"), rig.pipeline.claimUnansweredDmAcks(alice.nodeId, listOf("v2-bit")))
            rig.deliver(alice, dm)
            assertEquals(
                "claimed by the flush, and the cleartext receipt goes all the same",
                1,
                rig.originated.count {
                    it.type ==
                        FrameType.RECEIPT
                },
            )
            assertEquals(0L, rig.metrics.receipts().receiptsReAckSkipped)
        }

    /** The stand-in for a tick the flush originated: the row custody holds, so [holdsLive] reads it as `originateSigned` left it. */
    private suspend fun Rig.custodyOwnTick(
        id: String,
        author: Party,
    ) {
        val tick =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = self.nodeId,
                sentAt = nowMs,
                recipientId = author.nodeId,
                payload = ByteArray(0),
            )
        val wire = self.sign(tick)
        forwardStore.store(CarriedFrame(tick, wire.sig, wire.signed), ForwardStore.ORIGIN_SELF, nowMs)
    }

    @Test
    fun aSealedReceiptFromANonRecipientIsIgnored() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // The acked DM is addressed to bob, not to alice — alice's receipt must not flip it.
            rig.msgMap["dm-bob"] = MessageEntity(id = "dm-bob", senderId = rig.self.nodeId, recipientId = "bob", body = "", sentAt = 1L)

            rig.deliver(alice, V2Author(alice, rig).dm("ctl-r2", "", ctl = MessageContent.CTL_RECEIPT, ack = "dm-bob"))

            coVerify(exactly = 0) { rig.messages.markReceived(any(), any()) }
        }

    @Test
    fun aSealedTickForAGroupMessageStillFlipsTheTick() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // A group/broadcast message has no recipientId, so recipientOf is null — the null-allowing
            // guard (mirroring the cleartext path) is what lets the sealed AckSync tick land.
            rig.msgMap["gm-out"] = MessageEntity(id = "gm-out", senderId = rig.self.nodeId, conversationId = "g-1", body = "", sentAt = 1L)

            rig.deliver(alice, V2Author(alice, rig).dm("ctl-r3", "", ctl = MessageContent.CTL_RECEIPT, ack = "gm-out"))

            coVerify(exactly = 1) { rig.messages.markReceived("gm-out", DeliveryPlane.Nearby) }
        }

    // --- Per-recipient delivery: the receipt's acker, kept locally (message_receipts) ---
    //
    // The acker was always on the wire as the receipt's authenticated senderId; these pin that we now
    // store it, and — the part that matters — that storing it changes NOTHING about when the tick flips.
    // The tick's "≥1 recipient received it" rule is a wire semantic; the row is local bookkeeping, so the
    // row (and only the row) takes a roster gate the tick must never inherit.

    @Test
    fun aGroupMembersSealedTickRecordsWhichMemberItWas() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.seedGroup("g-2", members = listOf(rig.self.nodeId, alice.nodeId), createdBy = rig.self.nodeId)
            rig.msgMap["gm-1"] =
                MessageEntity(id = "gm-1", senderId = rig.self.nodeId, conversationId = "g-2", body = "", sentAt = 1L)

            rig.deliver(alice, V2Author(alice, rig).dm("ctl-p1", "", ctl = MessageContent.CTL_RECEIPT, ack = "gm-1"))

            coVerify(exactly = 1) { rig.messages.markReceived("gm-1", DeliveryPlane.Nearby) }
            assertEquals(alice.nodeId, rig.receiptMap["gm-1" to alice.nodeId]?.ackerNodeId)
            assertEquals(DeliveryPlane.Nearby.code, rig.receiptMap["gm-1" to alice.nodeId]?.via)
        }

    @Test
    fun aNonMembersGroupTickStillFlipsTheTickButNamesNobody() =
        runTest {
            // The forged-ack guard's null arm accepts any signed sender, and it must keep doing so — that
            // null arm IS the group tick (ADR 033). What must NOT happen is a stranger writing themselves
            // into the roster list the author reads as "who has this".
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.seedGroup("g-3", members = listOf(rig.self.nodeId, "sam"), createdBy = rig.self.nodeId)
            rig.msgMap["gm-2"] =
                MessageEntity(id = "gm-2", senderId = rig.self.nodeId, conversationId = "g-3", body = "", sentAt = 1L)

            rig.deliver(alice, V2Author(alice, rig).dm("ctl-p2", "", ctl = MessageContent.CTL_RECEIPT, ack = "gm-2"))

            coVerify(exactly = 1) { rig.messages.markReceived("gm-2", DeliveryPlane.Nearby) }
            assertTrue(rig.receiptMap.isEmpty())
        }

    @Test
    fun aBatchedSealedTickRecordsItsSenderAgainstEveryIdItCovers() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.seedGroup("g-4", members = listOf(rig.self.nodeId, alice.nodeId), createdBy = rig.self.nodeId)
            rig.msgMap["gb-a"] =
                MessageEntity(id = "gb-a", senderId = rig.self.nodeId, conversationId = "g-4", body = "", sentAt = 1L)
            rig.msgMap["gb-b"] =
                MessageEntity(id = "gb-b", senderId = rig.self.nodeId, conversationId = "g-4", body = "", sentAt = 1L)

            rig.deliver(alice, V2Author(alice, rig).dm("ctl-p3", "", ctl = MessageContent.CTL_RECEIPT, acks = listOf("gb-a", "gb-b")))

            assertEquals(setOf("gb-a" to alice.nodeId, "gb-b" to alice.nodeId), rig.receiptMap.keys.toSet())
        }

    @Test
    fun aCleartextBroadcastReceiptRecordsItsSender() =
        runTest {
            // The public room has no roster to check against, so any signed peer counts — an open
            // "received by" list is the only honest shape there.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.msgMap["room-1"] =
                MessageEntity(
                    id = "room-1",
                    senderId = rig.self.nodeId,
                    conversationId = Conversations.NEARBY,
                    body = "",
                    sentAt = 1L,
                )
            val env = rig.receipt(alice, ackId = "room-1")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            assertEquals(alice.nodeId, rig.receiptMap["room-1" to alice.nodeId]?.ackerNodeId)
        }

    @Test
    fun aReServedReceiptKeepsTheFirstCrossingsTimeAndPlane() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.seedGroup("g-5", members = listOf(rig.self.nodeId, alice.nodeId), createdBy = rig.self.nodeId)
            rig.msgMap["gm-3"] =
                MessageEntity(id = "gm-3", senderId = rig.self.nodeId, conversationId = "g-5", body = "", sentAt = 1L)
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("ctl-p4", "", ctl = MessageContent.CTL_RECEIPT, ack = "gm-3"))
            val first = rig.receiptMap.getValue("gm-3" to alice.nodeId)
            rig.nowMs += 60_000L
            rig.deliver(
                alice,
                author.dm("ctl-p5", "", ctl = MessageContent.CTL_RECEIPT, ack = "gm-3"),
                from = ScopeSync.SPOOL_SOURCE_PREFIX + "spool.example",
            )

            // First evidence wins on BOTH columns, the markReceived rule one table over: the row says when
            // the message got there and how, not every route its receipt has since travelled.
            assertEquals(first, rig.receiptMap.getValue("gm-3" to alice.nodeId))
            assertEquals(DeliveryPlane.Nearby.code, rig.receiptMap.getValue("gm-3" to alice.nodeId).via)
        }

    @Test
    fun aReceiptForAMessageWeDoNotHoldRecordsNothing() =
        runTest {
            // markReceived is already a harmless no-op for an unheld id; the row must be too, or a peer
            // could plant orphans keyed on ids we never sent.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env = rig.receipt(alice, ackId = "never-sent")

            rig.pipeline.onDeliver(alice.sign(env), env, alice.nodeId)

            assertTrue(rig.receiptMap.isEmpty())
        }

    @Test
    fun aSealedDmReceiptPulledOffASpoolMarksTheTickInternetDelivered() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.msgMap["dm-out"] =
                MessageEntity(id = "dm-out", senderId = rig.self.nodeId, recipientId = alice.nodeId, body = "", sentAt = 1L)

            // The sealed receipt is the DM path's tick, so this is the case that normally paints the globe:
            // alice was nowhere near a radio and answered us across the spool.
            rig.deliver(
                alice,
                V2Author(alice, rig).dm("ctl-r4", "", ctl = MessageContent.CTL_RECEIPT, ack = "dm-out"),
                from = ScopeSync.SPOOL_SOURCE_PREFIX + "spool.example",
            )

            coVerify(exactly = 1) { rig.messages.markReceived("dm-out", DeliveryPlane.Internet) }
        }

    @Test
    fun aSealedDmReactionAppliesAndRetractsWithTheFramesSentAtAsTheLwwClock() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)

            rig.deliver(alice, author.dm("ctl-x1", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("m1", "👍"), sentAt = 7L))
            rig.deliver(alice, author.dm("ctl-x2", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("m1"), sentAt = 9L))

            // Same table, same LWW clock as the cleartext path: reactor = authenticated sender,
            // updatedAt = the frame's signed sentAt; emoji null inside a present payload = retraction.
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m1", alice.nodeId, "👍", 7L)) }
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m1", alice.nodeId, null, 9L)) }
            assertFalse(rig.msgMap.containsKey("ctl-x1"))
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aSealedGroupReactionAppliesInsideTheChainCommit() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-x", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            rig.deliver(
                alice,
                author.groupFrame(
                    group,
                    id = "ctl-gx1",
                    body = "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload("gm7", "🔥"),
                    sentAt = 11L,
                ),
            )

            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("gm7", alice.nodeId, "🔥", 11L)) }
            // The chain advanced through the commit (n consumed), and the ctl kept its contract:
            // never persisted, never notified, and no delivery tick owed for machinery.
            assertFalse(rig.msgMap.containsKey("ctl-gx1"))
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
        }

    // --- A reaction to a message we wrote notifies (ADR 2026-10.59fu) ---

    /** Stores [id] as a message we wrote in [conversationId], backs the authored set, and makes every reaction write land. */
    private fun Rig.ownMessage(
        id: String,
        conversationId: String,
        body: String = "see you at 6",
        attachmentHash: String? = null,
        attachmentMime: String? = null,
        moderation: Int = MessageEntity.MODERATION_NONE,
    ) {
        msgMap[id] =
            MessageEntity(
                id = id,
                senderId = self.nodeId,
                conversationId = conversationId,
                body = body,
                sentAt = 1L,
                attachmentHash = attachmentHash,
                attachmentMime = attachmentMime,
                moderation = moderation,
            )
        backAuthoredByMessages()
        coEvery { reactions.apply(any()) } returns true
    }

    /** Every notification line the pipeline posted, in order. */
    private fun Rig.postedLines(): List<NotifMessage> {
        val posted = mutableListOf<NotifMessage>()
        coVerify(atLeast = 0) { notifier.notify(capture(posted), any(), any(), any(), any()) }
        return posted
    }

    @Test
    fun aCleartextReactionToMyMessageNotifiesUnderItsKey() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))

            val line = rig.postedLines().single()
            assertEquals("Reacted 👍 to “see you at 6”", line.body)
            assertEquals(alice.nodeId, line.senderId)
            assertEquals(alice.nodeId, line.conversationId)
            assertEquals(reactionNotificationKey("mine", alice.nodeId), line.key)
        }

    @Test
    fun aSealedDmReactionToMyMessageNotifiesAfterTheCommit() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)

            rig.deliver(alice, V2Author(alice, rig).dm("ctl-r1", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("mine", "👍")))

            val line = rig.postedLines().single()
            assertEquals("Reacted 👍 to “see you at 6”", line.body)
            assertEquals(alice.nodeId, line.senderId)
            assertEquals(alice.nodeId, line.conversationId)
            assertEquals(reactionNotificationKey("mine", alice.nodeId), line.key)
            // Still machinery: never a message row, never a tick.
            assertFalse(rig.msgMap.containsKey("ctl-r1"))
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
        }

    @Test
    fun aSealedGroupReactionToMyMessageNotifiesAfterTheCommitAndOnlyOnce() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(alice, rig).dm(
                    "seed-n",
                    "",
                    ctl = MessageContent.CTL_GROUP_KEY,
                    gk = GroupKeyPayload(group.id, keys = listOf(author.seed())),
                ),
            )
            rig.ownMessage("gmine", conversationId = group.id)
            val frame =
                author.groupFrame(group, id = "ctl-gn", body = "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("gmine", "🔥"))

            rig.deliver(alice, frame)
            // The same frame again (custody re-serve): the chain refuses it, so nothing commits and nothing posts.
            rig.deliver(alice, frame, from = party().nodeId)

            val line = rig.postedLines().single()
            assertEquals("Reacted 🔥 to “see you at 6”", line.body)
            assertEquals(alice.nodeId, line.senderId)
            assertEquals(group.id, line.conversationId)
            assertEquals(reactionNotificationKey("gmine", alice.nodeId), line.key)
        }

    @Test
    fun aReactionThatChangedNothingDoesNotNotify() =
        runTest {
            // A stale replay or the same emoji re-delivered: the repository answers false, and that is the dedupe.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)
            coEvery { rig.reactions.apply(any()) } returns false

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))
            rig.deliver(alice, V2Author(alice, rig).dm("ctl-s1", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("mine", "👍")))

            coVerify(exactly = 2) { rig.reactions.apply(any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.retractReaction(any(), any()) }
        }

    @Test
    fun aReactionToSomeoneElsesMessageDoesNotNotify() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)
            rig.msgMap["theirs"] =
                MessageEntity(id = "theirs", senderId = alice.nodeId, conversationId = alice.nodeId, body = "hi", sentAt = 1L)

            rig.deliver(alice, rig.reaction(alice, messageId = "theirs", emoji = "👍"))

            coVerify(exactly = 1) { rig.reactions.apply(any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aReactionToAnOrphanOrAHeardPostDoesNotNotify() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = Conversations.MESHTASTIC)
            // A heard Meshtastic post sits in our sender column, but not a word of it is ours.
            rig.msgMap["mine"] = rig.msgMap.getValue("mine").copy(originNode = 7L)

            rig.deliver(alice, rig.reaction(alice, messageId = "nowhere", emoji = "👍"))
            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))

            // The orphan is kept; the bridged room's row takes no tapback at all (ADR 2026-11.gsqu's Stage 6 amendment).
            coVerify(exactly = 1) { rig.reactions.apply(match { it.messageId == "nowhere" }) }
            coVerify(exactly = 0) { rig.reactions.apply(match { it.messageId == "mine" }) }
            assertEquals(1L, rig.drops(DropReason.REACTION_OUTSIDE_THREAD))
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aReactionFromSomeoneOutsideTheThreadDoesNotNotify() =
        runTest {
            // A carrier sees every DM's id; its reaction to one is not a conversation we are in.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            rig.ownMessage("mine", conversationId = alice.nodeId)
            val group = rig.seedRatchetGroup(alice)
            rig.ownMessage("gmine", conversationId = group.id)

            rig.deliver(bob, rig.reaction(bob, messageId = "mine", emoji = "👍"))
            rig.deliver(bob, rig.reaction(bob, messageId = "gmine", emoji = "👍"))

            // Nor is it written (#301): a held target takes a reaction only from someone in its thread.
            coVerify(exactly = 0) { rig.reactions.apply(any()) }
            assertEquals(2L, rig.drops(DropReason.REACTION_OUTSIDE_THREAD))
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aReactorBlockedBetweenTheWriteAndTheNoticeDoesNotNotify() =
        runTest {
            // Every inbound door drops a blocked sender before the write; the notice re-reads the list so a
            // block that lands while the reaction is being applied still silences it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)
            coEvery { rig.reactions.apply(any()) } answers {
                rig.settings.blocked.value = setOf(alice.nodeId)
                true
            }

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))

            coVerify(exactly = 1) { rig.reactions.apply(any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun myOwnReactionLoopingBackDoesNotNotify() =
        runTest {
            val rig = Rig(backgroundScope)
            rig.ownMessage("mine", conversationId = Conversations.NEARBY)

            // The add is silenced by the notification builder too; the retraction only by the notice's own gate.
            rig.deliver(rig.self, rig.reaction(rig.self, messageId = "mine", emoji = "👍"), from = party().nodeId)
            val retraction = rig.reaction(rig.self, messageId = "mine", emoji = null, sentAt = 8L, id = "react-x")
            rig.deliver(rig.self, retraction, from = party().nodeId)

            coVerify(exactly = 2) { rig.reactions.apply(any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { rig.notifier.retractReaction(any(), any()) }
        }

    @Test
    fun aReactionInAnUnacceptedThreadDoesNotNotify() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)
            // The relaxed default: authored nowhere, accepted nowhere — a stranger's thread.
            coEvery { rig.messages.conversationsIAuthoredIn(any()) } returns emptyList()

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))

            coVerify(exactly = 1) { rig.reactions.apply(any()) }
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aRefusedEmojiDoesNotNotify() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍".repeat(17)))
            rig.deliver(alice, V2Author(alice, rig).dm("ctl-f1", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("mine", " ")))

            assertEquals(2L, rig.drops(DropReason.REACTION_REFUSED))
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aChangedEmojiReplacesTheLineAndARetractionWithdrawsIt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId)
            val key = reactionNotificationKey("mine", alice.nodeId)

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍", sentAt = 7L))
            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "🔥", sentAt = 8L, id = "react-2"))
            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = null, sentAt = 9L, id = "react-3"))

            val lines = rig.postedLines()
            assertEquals(listOf("Reacted 👍 to “see you at 6”", "Reacted 🔥 to “see you at 6”"), lines.map { it.body })
            assertTrue(lines.all { it.key == key })
            coVerify(exactly = 1) { rig.notifier.retractReaction(alice.nodeId, key) }
        }

    @Test
    fun aReactionToAHiddenMessageSaysOnlyThatItIsHidden() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId, body = "rude words", moderation = MessageEntity.MODERATION_TEXT_FLAGGED)

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))

            assertEquals("Reacted 👍 to “Message hidden”", rig.postedLines().single().body)
        }

    @Test
    fun aReactionToALongMessageEndsItsQuoteInAnEllipsis() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId, body = "y".repeat(REPLY_SNIPPET_MAX + 10))

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))

            assertEquals("Reacted 👍 to “${"y".repeat(REPLY_SNIPPET_MAX - 1)}…”", rig.postedLines().single().body)
        }

    @Test
    fun aReactionToAnAttachmentOnlyMessageNamesTheAttachment() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.ownMessage("mine", conversationId = alice.nodeId, body = "", attachmentHash = "h1", attachmentMime = "image/gif")

            rig.deliver(alice, rig.reaction(alice, messageId = "mine", emoji = "👍"))

            assertEquals("Reacted 👍 to “${NotificationLabels.ENGLISH.gif}”", rig.postedLines().single().body)
        }

    @Test
    fun anOversizedSealedDmReactionAdvancesTheChainAndAppliesNothing() =
        runTest {
            // The sealed twin of the cleartext refusal: the ratchet consumed the frame (the next one from
            // the same author still opens), the row was never written, and the drop is counted.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)

            rig.deliver(
                alice,
                author.dm("ctl-o1", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("m1", "👍".repeat(17)), sentAt = 7L),
            )
            rig.deliver(alice, author.dm("ctl-o2", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("m1", "👍"), sentAt = 9L))

            coVerify(exactly = 1) { rig.reactions.apply(any()) }
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("m1", alice.nodeId, "👍", 9L)) }
            assertEquals(1L, rig.drops(DropReason.REACTION_REFUSED))
            assertFalse(rig.msgMap.containsKey("ctl-o1"))
        }

    @Test
    fun anOversizedSealedGroupReactionAppliesNothingInsideTheChainCommit() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-o", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            rig.deliver(
                alice,
                author.groupFrame(
                    group,
                    id = "ctl-go1",
                    body = "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload("gm7", " "),
                    sentAt = 11L,
                ),
            )
            rig.deliver(
                alice,
                author.groupFrame(
                    group,
                    id = "ctl-go2",
                    body = "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload("gm7", "🔥"),
                    sentAt = 12L,
                ),
            )

            coVerify(exactly = 1) { rig.reactions.apply(any()) }
            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity("gm7", alice.nodeId, "🔥", 12L)) }
            assertEquals(1L, rig.drops(DropReason.REACTION_REFUSED))
        }

    @Test
    fun aSealedV3ReactionWithTheLongestRgiSequenceApplies() =
        runTest {
            // The v3 compact layout raw-encodes the message id but keeps the emoji a text string: a 35-byte
            // sequence round-trips untouched.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val author = V2Author(alice, rig)
            val target = FrameId.new() // the compact form needs a canonical id to raw-encode

            rig.deliver(
                alice,
                author.dm(
                    "ctl-v3l",
                    "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload(target, LONGEST_RGI),
                    sentAt = 7L,
                    v3 = true,
                ),
            )

            coVerify(exactly = 1) { rig.reactions.apply(ReactionEntity(target, alice.nodeId, LONGEST_RGI, 7L)) }
            assertEquals(0L, rig.drops(DropReason.REACTION_REFUSED))
        }

    @Test
    fun aBlockedPeersSealedCtlDiesAtTheBlockedGate() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.settings.blocked.value = setOf(alice.nodeId)

            rig.deliver(alice, V2Author(alice, rig).dm("ctl-b1", "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload("m1", "👍")))

            coVerify(exactly = 0) { rig.reactions.apply(any()) }
        }

    @Test
    fun anUnknownCtlCodeAdvancesTheChainAndDoesNothing() =
        runTest {
            // The forward-compat contract that lets ctl values ship additively: a build without a code
            // (a ratchet-era lab build seeing CTL_RECEIPT, or this build seeing a future 99) consumes
            // the frame as a silent no-op — chain advanced, nothing persisted, notified, or acked.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val v2 = V2Author(alice, rig)
            rig.deliver(
                alice,
                v2.dm("seed-u", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            rig.deliver(alice, author.groupFrame(group, id = "ctl-u1", body = "", ctl = 99))
            rig.deliver(alice, v2.dm("ctl-u2", "", ctl = 99))
            rig.deliver(alice, v2.dm("dm-after", "still alive"))

            // Both forms advanced their state (the later DM opens against the same session), and the
            // unknown ctl frames left no trace.
            assertEquals("still alive", rig.msgMap["dm-after"]?.body)
            assertFalse(rig.msgMap.containsKey("ctl-u1"))
            assertFalse(rig.msgMap.containsKey("ctl-u2"))
            coVerify(exactly = 0) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    /** A padded presence-key payload, as the key engine seals it (ADR 2026-11.xp6d). */
    private fun presenceKey(vararg keys: Pair<Long, Int>): PresenceKeyPayload =
        checkNotNull(PresenceKeyFrame.content(keys.map { (generation, seed) -> generation to ByteArray(32) { (it + seed).toByte() } }).pk)

    private fun V2Author.presenceKeyDm(
        id: String,
        vararg keys: Pair<Long, Int>,
    ) = dm(id, "", ctl = MessageContent.CTL_PRESENCE_KEY, pk = presenceKey(*keys))

    /**
     * The `CTL_PRESENCE_KEY` arm (ADR 2026-11.xp6d): a peer's keys land inside the commit that opened them, under the root
     * they opened under; a re-send is the silent no-op and is not counted; a conflicting key, an older one and a malformed
     * one are each refused and counted, never reset evidence, and the chain still advances. Nothing is a message.
     */
    @Test
    fun aPresenceKeyIsStoredUnderItsRootAndAResendIsNoOpWhileEachRefusalIsCounted() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val v2 = V2Author(alice, rig)
            val keys = PresenceKeyRepository(rig.db)

            rig.deliver(alice, v2.presenceKeyDm("pk-1", 500L to 1, 501L to 2))
            val tag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            assertEquals(listOf(501L, 500L), keys.heldBy(alice.nodeId).map { it.generation })
            assertTrue(keys.heldBy(alice.nodeId).all { it.rootTag == tag })
            assertEquals(1L, rig.metrics.keys().presenceKeysStored)

            // The same keys again, sealed afresh after a link came back: nothing, and not counted.
            rig.deliver(alice, v2.presenceKeyDm("pk-2", 500L to 1, 501L to 2))
            assertEquals(1L, rig.metrics.keys().presenceKeysStored)
            assertEquals(0L, rig.drops(DropReason.PRESENCE_KEY_REFUSED))

            rig.deliver(alice, v2.presenceKeyDm("pk-conflict", 501L to 9))
            assertEquals(1L, rig.drops(DropReason.PRESENCE_KEY_REFUSED))
            rig.deliver(alice, v2.presenceKeyDm("pk-older", 499L to 3))
            assertEquals(2L, rig.drops(DropReason.PRESENCE_KEY_REFUSED))
            rig.deliver(alice, v2.dm("pk-short", "", ctl = MessageContent.CTL_PRESENCE_KEY, pk = PresenceKeyPayload(502L, ByteArray(31))))
            assertEquals(3L, rig.drops(DropReason.PRESENCE_KEY_REFUSED))
            assertEquals("nothing a refusal carried was stored", listOf(501L, 500L), keys.heldBy(alice.nodeId).map { it.generation })

            rig.deliver(alice, v2.presenceKeyDm("pk-3", 501L to 2, 502L to 4))
            assertEquals(listOf(502L, 501L, 500L), keys.heldBy(alice.nodeId).map { it.generation })
            rig.deliver(alice, v2.presenceKeyDm("pk-4", 503L to 5))
            assertEquals("three generations kept", listOf(503L, 502L, 501L), keys.heldBy(alice.nodeId).map { it.generation })

            rig.deliver(alice, v2.dm("dm-after", "still alive"))
            assertEquals("still alive", rig.msgMap["dm-after"]?.body)
            assertTrue(listOf("pk-1", "pk-2", "pk-conflict", "pk-older", "pk-short", "pk-3", "pk-4").none { rig.msgMap.containsKey(it) })
            assertEquals("a refusal is never reset evidence", 0L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
        }

    /**
     * The era a frame opened under decides (the pz9g predicate, `RatchetSessions.OpenedUnder`): after the sender's reset,
     * its keys under the new active root replace the old era's even with lower generations (a restored sender whose clock
     * had run ahead, B3), and a late frame of the old session, opened on the draining `prevRoot`, never starts an era —
     * lower, it is refused; newer, it joins the held keys under their tag.
     */
    @Test
    fun aNewActiveRootReplacesTheKeysAndADrainOpenNeverDoes() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val keys = PresenceKeyRepository(rig.db)
            val old = V2Author(alice, rig, at = 5L)
            rig.deliver(alice, old.presenceKeyDm("pk-old", 900L to 1, 901L to 2))
            val oldTag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))

            val reborn = V2Author(alice, rig, at = 60_000L)
            rig.deliver(alice, reborn.dm("reset", "", ctl = MessageContent.CTL_SESSION_RESET))
            val newTag = checkNotNull(rig.ratchet.rootTagFor(alice.nodeId))
            assertNotEquals(oldTag, newTag)
            rig.deliver(alice, reborn.presenceKeyDm("pk-new", 20L to 3, 21L to 4))
            assertEquals(listOf(21L, 20L), keys.heldBy(alice.nodeId).map { it.generation })
            assertTrue(keys.heldBy(alice.nodeId).all { it.rootTag == newTag })
            assertEquals(1L, rig.metrics.keys().presenceKeysReplaced)

            // The old session's late frames drain under prevRoot: never a new era.
            rig.deliver(alice, old.presenceKeyDm("pk-late-low", 10L to 5))
            assertEquals(1L, rig.drops(DropReason.PRESENCE_KEY_REFUSED))
            assertEquals(listOf(21L, 20L), keys.heldBy(alice.nodeId).map { it.generation })
            rig.deliver(alice, old.presenceKeyDm("pk-late-high", 902L to 6))
            assertEquals(listOf(902L, 21L, 20L), keys.heldBy(alice.nodeId).map { it.generation })
            assertTrue("a drain never moves a tag", keys.heldBy(alice.nodeId).all { it.rootTag == newTag })
            assertEquals(1L, rig.metrics.keys().presenceKeysReplaced)
        }

    /**
     * The store lists what it holds: a tag is bound to its owner's id, so a key equal to another's or to one of ours needs
     * no rule here (ADR 2026-11.xp6d's owner-bound amendment; `PresenceKeyForkLabTest` carries it through to the resolver).
     */
    @Test
    fun everyStoredKeyOfADirectContactIsListedAndNoOneElses() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val carol = party()
            listOf(alice, bob, carol).forEach { rig.pin(it) }
            val keys = PresenceKeyRepository(rig.db)
            keys.applyOwn(
                inserted =
                    listOf(
                        PresenceKeyPolicy.Own(
                            7L,
                            ByteArray(32) { (it + 30).toByte() },
                            mintedAt = 1L,
                            activatedAt = 1L,
                            audience = emptySet(),
                        ),
                    ),
                updated = emptyList(),
                keep = setOf(7L),
            )
            rig.deliver(alice, V2Author(alice, rig).presenceKeyDm("pk-a", 100L to 10, 101L to 11))
            rig.deliver(bob, V2Author(bob, rig).presenceKeyDm("pk-b", 200L to 10))
            rig.deliver(carol, V2Author(carol, rig).presenceKeyDm("pk-c", 300L to 30, 301L to 31))

            val listed = keys.presenceKeysFor(setOf(alice.nodeId, bob.nodeId, carol.nodeId))
            assertEquals("newest first", listOf(101L, 100L), listed.getValue(alice.nodeId).map { it.generation })
            assertEquals("bob's only key is alice's too", listOf(200L), listed.getValue(bob.nodeId).map { it.generation })
            assertEquals("carol's first key is ours", listOf(301L, 300L), listed.getValue(carol.nodeId).map { it.generation })
            assertArrayEquals(
                "one key, two contacts: listed for both",
                listed.getValue(alice.nodeId).last().key,
                listed.getValue(bob.nodeId).single().key,
            )
            assertEquals(
                "a stored key of anyone else is never listed",
                setOf(alice.nodeId),
                keys.presenceKeysFor(setOf(alice.nodeId)).keys,
            )
            assertEquals("and of no one held", emptyMap<String, Any>(), keys.presenceKeysFor(setOf("someone")))
            assertEquals("and with no one asked for", emptyMap<String, Any>(), keys.presenceKeysFor(emptySet()))
        }

    private fun scopeConfig(
        version: Int,
        groupId: String? = null,
        spools: List<String> = listOf("wss://public-2.spool.getknit.app/spool/v1"),
    ) = ScopeConfigPayload(groupId = groupId, spools = spools, maxFrames = 400, ttlMs = 172_800_000L, maxBlob = 65_536, version = version)

    /**
     * The DM arm of `CTL_SCOPE_CONFIG` (docs/SPOOL_PROTOCOL.md §5): a config lands under the peer, issued by the
     * frame's authenticated sender, inside the commit that advanced the chain; one naming a group is refused and still
     * advances it; one far ahead of any clock is held and never read, never refused; and the sender counts as declared
     * either way. Nothing is a message.
     */
    @Test
    fun aDmScopeConfigLandsUnderThePeerAndARefusedOneStillAdvancesTheChain() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            // Accepted, so the thread notifies: the one notification below is the chat's, and a ctl that notified would show.
            rig.settings.accepted.value = setOf(alice.nodeId)
            val v2 = V2Author(alice, rig)
            val configs = ScopeConfigRepository(rig.db)

            rig.deliver(alice, v2.dm("sc-1", "", ctl = MessageContent.CTL_SCOPE_CONFIG, sc = scopeConfig(version = 2)))
            val held = configs.winning(alice.nodeId)
            assertEquals(alice.nodeId, held?.issuer)
            assertEquals(2, held?.version)
            assertEquals(listOf("wss://public-2.spool.getknit.app/spool/v1"), held?.spools)
            assertEquals(setOf(alice.nodeId), configs.declared())

            val wrongConversation =
                v2.dm(
                    "sc-group",
                    "",
                    ctl = MessageContent.CTL_SCOPE_CONFIG,
                    sc = scopeConfig(version = 3, groupId = "g-x"),
                )
            rig.deliver(alice, wrongConversation)
            // The refusal committed the chain step: the same frame again is a consumed index, and is never judged twice.
            rig.deliver(alice, wrongConversation)
            assertEquals(1L, rig.drops(DropReason.RATCHET_DUPLICATE))
            // A version far ahead of any clock is held, never refused (a refusal is final and clocks differ), and never read.
            rig.deliver(
                alice,
                v2.dm("sc-far", "", ctl = MessageContent.CTL_SCOPE_CONFIG, sc = scopeConfig(version = Int.MAX_VALUE)),
            )
            assertEquals(1L, rig.drops(DropReason.SCOPE_CONFIG_REFUSED))
            assertEquals(2, configs.winning(alice.nodeId)?.version)
            // An older config, re-issued or re-ordered, is kept past rather than refused.
            rig.deliver(alice, v2.dm("sc-old", "", ctl = MessageContent.CTL_SCOPE_CONFIG, sc = scopeConfig(version = 1)))
            assertEquals(1L, rig.drops(DropReason.SCOPE_CONFIG_REFUSED))
            assertEquals(2, configs.winning(alice.nodeId)?.version)

            rig.deliver(alice, v2.dm("dm-after", "still alive"))
            assertEquals("still alive", rig.msgMap["dm-after"]?.body)
            listOf("sc-1", "sc-group", "sc-far", "sc-old").forEach { assertFalse(rig.msgMap.containsKey(it)) }
            assertEquals(1L, rig.drops(DropReason.RATCHET_DUPLICATE))
            coVerify(exactly = 1) { rig.notifier.notify(any(), any(), any(), any(), any()) }
        }

    /**
     * The group arm: a config from a member lands under the group, inside the chain commit; one naming another group, or
     * sealed before its sender's last recorded leave (a rejoined member's pre-leave config, re-served), is refused and
     * the chain still advances.
     */
    @Test
    fun aGroupScopeConfigFromAMemberLandsAndOneForAnotherGroupOrFromBeforeTheirLeaveIsRefused() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val v2 = V2Author(alice, rig)
            rig.deliver(
                alice,
                v2.dm("seed-sc", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            val configs = ScopeConfigRepository(rig.db)

            rig.deliver(
                alice,
                author.groupFrame(group, id = "gsc-1", body = "", ctl = MessageContent.CTL_SCOPE_CONFIG, sc = scopeConfig(1, group.id)),
            )
            assertEquals(alice.nodeId, configs.winning(group.id)?.issuer)
            assertEquals(group.id, configs.winning(group.id)?.groupId)
            assertNull("a group config is never filed under its sender's DM", configs.winning(alice.nodeId))

            val otherGroup =
                author.groupFrame(group, id = "gsc-other", body = "", ctl = MessageContent.CTL_SCOPE_CONFIG, sc = scopeConfig(2, "g-other"))
            rig.deliver(alice, otherGroup)
            // The refusal committed the chain step: the same frame again is a consumed index, never judged twice.
            rig.deliver(alice, otherGroup)
            assertEquals(1L, rig.drops(DropReason.GROUP_RATCHET_DUPLICATE))
            assertEquals(1L, rig.drops(DropReason.SCOPE_CONFIG_REFUSED))
            rig.deliver(
                alice,
                author.groupFrame(group, id = "gsc-dm", body = "", ctl = MessageContent.CTL_SCOPE_CONFIG, sc = scopeConfig(2)),
            )
            rig.leftAtMap[group.id to alice.nodeId] = 100L
            rig.deliver(
                alice,
                author.groupFrame(
                    group,
                    id = "gsc-stale",
                    body = "",
                    sentAt = 50L,
                    ctl = MessageContent.CTL_SCOPE_CONFIG,
                    sc = scopeConfig(2, group.id),
                ),
            )
            assertEquals(3L, rig.drops(DropReason.SCOPE_CONFIG_REFUSED))
            assertEquals(1, configs.winning(group.id)?.version)

            rig.deliver(alice, author.groupFrame(group, id = "gm-after", body = "still alive", sentAt = 150L))
            assertEquals("still alive", rig.msgMap["gm-after"]?.body)
            listOf("gsc-1", "gsc-other", "gsc-dm", "gsc-stale").forEach { assertFalse(rig.msgMap.containsKey(it)) }
        }

    @Test
    fun aGroupRatchetFrameAfterItsSeedDecryptsAndDelivers() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            rig.deliver(alice, author.groupFrame(group, id = "gm1", body = "sealed team hi"))

            assertEquals("sealed team hi", rig.msgMap["gm1"]?.body)
            assertEquals(group.id, rig.msgMap["gm1"]?.conversationId)
        }

    @Test
    fun aGroupRatchetFrameBeforeItsSeedDropsNoKeyAndStillCustodies() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(alice, author.groupFrame(group, id = "gm-early", body = "too soon"))

            assertFalse(rig.msgMap.containsKey("gm-early"))
            assertEquals(1L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
            // Delivery-local: the frame still custodied for members who CAN read it.
            assertTrue(rig.forwardStore.has("gm-early"))
        }

    @Test
    fun outOfOrderGroupFramesGapFillAndConsumeSkippedKeys() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            val frames = (0..2).map { author.groupFrame(group, id = "gm$it", body = "msg $it") }

            rig.deliver(alice, frames[2])
            rig.deliver(alice, frames[0])
            rig.deliver(alice, frames[1])

            assertEquals("msg 0", rig.msgMap["gm0"]?.body)
            assertEquals("msg 1", rig.msgMap["gm1"]?.body)
            assertEquals("msg 2", rig.msgMap["gm2"]?.body)
            // Both banked keys were consumed on use.
            assertTrue(rig.groupRatchetStore.skippedKeys(group.id, alice.nodeId, 1, 0).isEmpty())
            assertTrue(rig.groupRatchetStore.skippedKeys(group.id, alice.nodeId, 1, 1).isEmpty())
        }

    @Test
    fun aReServedGroupFrameShortCircuitsAtTheExistsGate() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            val frame = author.groupFrame(group, id = "gm-r", body = "once")
            rig.deliver(alice, frame)

            rig.deliver(alice, frame)

            assertEquals("once", rig.msgMap["gm-r"]?.body)
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_DUPLICATE))
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_AEAD_FAIL))
        }

    @Test
    fun aReMintedSeedIsAdoptedAndTheOldEraStillDrains() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            val preWipe = author.groupFrame(group, id = "gm-old", body = "old era")

            author.wipeAndRemint(at = 60_000L)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                    at = 60_000L,
                ).dm("seed2", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            rig.deliver(alice, author.groupFrame(group, id = "gm-new", body = "new era"))
            rig.deliver(alice, preWipe)

            // Both eras of epoch 1 decrypt: the re-mint on its fresh chain, the old frame on the drain.
            assertEquals("new era", rig.msgMap["gm-new"]?.body)
            assertEquals("old era", rig.msgMap["gm-old"]?.body)
            assertEquals(2, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
        }

    @Test
    fun aSeedFromANonMemberAdoptsNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val carol = party()
            rig.pin(alice)
            rig.pin(carol)
            val group = rig.seedRatchetGroup(alice) // carol is NOT in the roster
            val author = GroupRatchetAuthor(carol, group.id)

            rig.deliver(
                carol,
                V2Author(
                    carol,
                    rig,
                ).dm("seed-c", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            assertTrue(rig.groupRatchetStore.recvChains(group.id, carol.nodeId, 1).isEmpty())
            // No adoption ⇒ no ack DM back to carol either.
            assertFalse(rig.originated.any { it.type == FrameType.CHAT && it.recipientId == carol.nodeId })
        }

    @Test
    fun aGroupRatchetFrameForALeftGroupIsRefusedBeforeDecrypt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val members = listOf(rig.self.nodeId, alice.nodeId)
            val id = Conversations.groupIdFor(members)
            rig.seedGroup(id, members = members, createdBy = alice.nodeId, left = true)
            val group = rig.group(members = members, createdBy = alice.nodeId)
            val author = GroupRatchetAuthor(alice, id)

            rig.deliver(alice, author.groupFrame(group, id = "gm-left", body = "gone"))

            assertFalse(rig.msgMap.containsKey("gm-left"))
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
        }

    @Test
    fun aGroupAddressedEnvelopeWithoutTheGroupHeaderIsMalformed() =
        runTest {
            // A group-addressed v2 envelope routes to the group form, which requires `g`: header-less
            // is malformed by construction (regression pin on the routing + gate).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "v2-grouped",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    group = group,
                    payload =
                        WireCodec.encodePayload(
                            ChatContent(
                                enc =
                                    EncEnvelope(
                                        v = EncEnvelope.VERSION_RATCHET,
                                        nonce = ByteArray(12),
                                        ct = ByteArray(4),
                                        keys = emptyList(),
                                    ),
                            ),
                        ),
                )

            rig.deliver(alice, env)

            assertEquals(1L, rig.drops(DropReason.GROUP_RATCHET_BAD_HEADER))
        }

    @Test
    fun aDmAddressedEnvelopeWithOnlyAGroupHeaderIsMalformed() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val env =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "gdm",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = rig.self.nodeId,
                    payload =
                        WireCodec.encodePayload(
                            ChatContent(
                                enc =
                                    EncEnvelope(
                                        v = EncEnvelope.VERSION_RATCHET,
                                        nonce = ByteArray(12),
                                        ct = ByteArray(4),
                                        keys = emptyList(),
                                        g = GroupRatchetHeader(se = 1, n = 0),
                                    ),
                            ),
                        ),
                )

            rig.deliver(alice, env)

            // A DM routes to the DM form, which requires `r` — a stray `g` doesn't make it a group frame.
            assertEquals(1L, rig.drops(DropReason.RATCHET_BAD_HEADER))
            assertFalse(rig.msgMap.containsKey("gdm"))
        }

    @Test
    fun aV3GroupAddressedEnvelopeIsABadHeaderNeverAGroupFrame() =
        runTest {
            // v3 is the DM form only (ADR 059): a group-addressed v3 envelope, even one carrying a
            // well-formed `g`, routes to the DM arm and is refused there as structural — before the group
            // engine, the group key-request heuristic, and the reset heuristic. This is the executable
            // half of "a compact group form takes v4": a v3 build drops it rather than misrouting it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)

            fun chatFramesToAlice() = rig.originated.count { it.type == FrameType.CHAT && it.recipientId == alice.nodeId }

            // Three distinct ids: enough to fire the group key-request heuristic, were it ever reached.
            repeat(3) { i ->
                rig.deliver(
                    alice,
                    RelayEnvelope(
                        type = FrameType.CHAT,
                        id = "v3-grouped-$i",
                        senderId = alice.nodeId,
                        sentAt = 5L,
                        group = group,
                        payload =
                            WireCodec.encodePayload(
                                ChatContent(
                                    enc =
                                        EncEnvelope(
                                            v = EncEnvelope.VERSION_DM_V3,
                                            nonce = ByteArray(0),
                                            ct = ByteArray(4),
                                            keys = emptyList(),
                                            g = GroupRatchetHeader(se = 1, n = i),
                                        ),
                                ),
                            ),
                    ),
                )
            }

            assertEquals(3L, rig.drops(DropReason.RATCHET_BAD_HEADER))
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_BAD_HEADER))
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_AEAD_FAIL))
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
            assertEquals(0, chatFramesToAlice())
            assertEquals(0, rig.resetsSent())
            assertTrue(rig.msgMap.isEmpty())
        }

    @Test
    fun threeDistinctUndecryptableGroupFramesTriggerOneRateLimitedKeyRequest() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub) // request needs cap + prekey
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)

            fun chatFramesToAlice() = rig.originated.count { it.type == FrameType.CHAT && it.recipientId == alice.nodeId }
            val fresh = System.currentTimeMillis() // the pipeline age-gates on the real clock

            // Two distinct undecryptable frames: heuristic not yet satisfied.
            rig.deliver(alice, author.groupFrame(group, id = "nk1", body = "x", sentAt = fresh))
            rig.deliver(alice, author.groupFrame(group, id = "nk2", body = "x", sentAt = fresh))
            assertEquals(0, chatFramesToAlice())

            // The third distinct id fires exactly one CTL_GROUP_KEY_REQ…
            rig.deliver(alice, author.groupFrame(group, id = "nk3", body = "x", sentAt = fresh))
            assertEquals(1, chatFramesToAlice())

            // …and further undecryptable frames inside the floor add nothing.
            rig.deliver(alice, author.groupFrame(group, id = "nk4", body = "x", sentAt = fresh))
            rig.deliver(alice, author.groupFrame(group, id = "nk5", body = "x", sentAt = fresh))
            rig.deliver(alice, author.groupFrame(group, id = "nk6", body = "x", sentAt = fresh))
            assertEquals(1, chatFramesToAlice())
        }

    @Test
    fun ancientUndecryptableFramesNeverBurnTheKeyRequestBudget() =
        runTest {
            // Replay of frames older than the age window (their epoch is legitimately swept everywhere)
            // must not feed the heuristic — the custody dead-on-arrival guard applied to recovery.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)

            repeat(4) { i ->
                // sentAt = 1L: far past REQUEST_MAX_FRAME_AGE_MS relative to the pipeline's wall clock.
                rig.deliver(alice, author.groupFrame(group, id = "old$i", body = "x", sentAt = 1L))
            }

            assertEquals(0, rig.originated.count { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertTrue(rig.drops(DropReason.GROUP_RATCHET_NO_KEY) >= 4L)
        }

    @Test
    fun aKeyRequestCtlInvokesTheRedistributionLambda() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)

            rig.deliver(
                alice,
                V2Author(alice, rig).dm("req1", "", ctl = MessageContent.CTL_GROUP_KEY_REQ, gk = GroupKeyPayload(group.id)),
            )

            assertEquals(listOf(group.id to alice.nodeId), rig.redistributed)
            assertFalse(rig.msgMap.containsKey("req1"))
        }

    @Test
    fun aSessionResetAlsoReSendsGroupSeeds() =
        runTest {
            // ctl frames are never persisted, so resealRecentDmsTo can't recover a seed DM the wiped
            // peer lost — the reset hook is the wipe-side seed plane.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            rig.deliver(alice, V2Author(alice, rig).dm("est", "hello"))
            rig.deliver(alice, V2Author(alice, rig, at = 60_000L).dm("rst", "", ctl = MessageContent.CTL_SESSION_RESET))

            assertEquals(listOf(alice.nodeId), rig.resealed)
            // Forced: the peer's pre-wipe ack of our current epoch is exactly the stale outbox state
            // that would otherwise swallow this re-send (the acked-epoch guard in
            // MeshManager.flushPendingGroupKeysFor — bypass pinned there by
            // aForcedFlushBypassesTheStaleAckGuardAfterAPeerWipe).
            assertEquals(listOf(alice.nodeId to true), rig.groupKeysFlushed)
        }

    @Test
    fun aSeedAdoptionReplaysOurCustodyForThatGroupAndSender() =
        runTest {
            // A group frame that arrives before its seed is custodied by US — and a frame we already
            // hold is never re-served by a peer (no digest divergence), so adoption must trigger the
            // local replay half of the re-serve heal (found by the first on-device smoke).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            assertEquals(listOf<Pair<String?, String?>>(group.id to alice.nodeId), rig.custodyReplays)
        }

    // --- the seed-before-roster race (PendingGroupKeys) ---

    /** The wire roster of a group we do NOT hold a row for — what a creator's first frame carries. */
    private fun Rig.unknownRatchetGroup(vararg others: Party): GroupInfo {
        val members = listOf(self.nodeId) + others.map { it.nodeId }
        return group(members = members, createdBy = others.first().nodeId)
    }

    @Test
    fun aSeedThatOutransItsGroupsFirstFrameIsParkedAndAdoptedWhenTheRosterLands() =
        runTest {
            // The lab repro (Pixel 9 → Pixel 7, 2026-09-10): the creator floods the epoch seed BEFORE the
            // first group frame, so it reaches a member who holds no group row yet. Adoption is gated on
            // holding the group, and the ratchet used to consume the ctl frame regardless — the seed was
            // lost and the first message sat at GROUP_RATCHET_NO_KEY with nothing due to re-send it.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.unknownRatchetGroup(alice)
            // Accepted, so its ack and key request go: a quiet member holds them (ADR 2026-12.ajfq), not this test's subject.
            rig.settings.accepted.value = setOf(group.id)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-early", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            // Parked, not consumed: no chain, no ack, no custody replay — and the group row still absent.
            assertTrue(rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).isEmpty())
            assertFalse(rig.originated.any { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertTrue(rig.custodyReplays.isEmpty())
            assertFalse(rig.groupMap.containsKey(group.id))
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(0L, rig.metrics.groups().groupSeedsAdopted)

            rig.deliver(alice, author.groupFrame(group, "g-first", "stock group"))

            // The roster landed, the parked seed replayed and adopted, and the first message opened on its
            // own first pass — never a NO_KEY drop, so the key-request heuristic was never even needed.
            assertTrue(rig.groupMap.containsKey(group.id))
            assertEquals(1L, rig.metrics.groups().groupSeedsReplayed)
            assertEquals(1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            assertEquals("stock group", rig.msgMap["g-first"]?.body)
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
            assertEquals(0L, rig.drops(DropReason.RATCHET_DUPLICATE))
            // The adoption's post-commit half ran as for any seed: the ack rode back, custody was replayed.
            assertTrue(rig.originated.any { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertEquals(listOf<Pair<String?, String?>>(group.id to alice.nodeId), rig.custodyReplays)
            // And the seed frame kept the ctl contract on replay: never a message row, never a receipt.
            assertFalse(rig.msgMap.containsKey("seed-early"))
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })
        }

    @Test
    fun aParkedSeedLeavesTheChainWhereItWasSoItsReServeStillOpens() =
        runTest {
            // The property the hold rests on: parking happens before the ratchet commit. Even when the hold
            // ages out (TTL, restart), a custody re-serve of the very same seed frame is a fresh open — not
            // the RATCHET_DUPLICATE that consuming-then-discarding used to leave behind.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.unknownRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            val seed =
                V2Author(
                    alice,
                    rig,
                ).dm("seed-aged", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed())))

            rig.deliver(alice, seed)
            rig.nowMs += 2 * HOUR_MS
            assertEquals(1, rig.pendingGroupKeys.sweepExpired())
            // The roster arrives with nothing parked any more: the pre-fix symptom, one NO_KEY drop…
            rig.deliver(alice, author.groupFrame(group, "g-first", "stock group"))
            assertEquals(1L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
            assertFalse(rig.msgMap.containsKey("g-first"))

            // …and then custody re-serves the seed to a member who now holds the group.
            rig.deliver(alice, seed)

            assertEquals(0L, rig.drops(DropReason.RATCHET_DUPLICATE))
            assertEquals(1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            assertEquals(1L, rig.metrics.groups().groupSeedsAdopted)
            assertEquals(listOf<Pair<String?, String?>>(group.id to alice.nodeId), rig.custodyReplays)
        }

    // --- self-rejoin: a founding member who left re-adds themselves by their own signed frame ---

    /** Puts [member] in the rig's tombstones for [group] as `recordDeparture` leaves things: out of the
     *  members, in `departed`, with their leave clock and the leave notice stamped [leftAt]. */
    private fun Rig.depart(
        group: GroupInfo,
        member: Party,
        leftAt: Long,
    ) {
        val stored = checkNotNull(groupMap[group.id])
        groupMap[group.id] =
            stored.copy(
                members = GroupMembersStore.encode(GroupMembersStore.decode(stored.members) - member.nodeId),
                departed = GroupMembersStore.encode(GroupMembersStore.decode(stored.departed) + member.nodeId),
            )
        leftAtMap[group.id to member.nodeId] = leftAt
        msgMap[StatusNotices.leaveId(group.id, member.nodeId)] = StatusNotices.memberLeft(group.id, member.nodeId, leftAt)
    }

    private fun Rig.members(groupId: String) = GroupMembersStore.decode(checkNotNull(groupMap[groupId]).members).toSet()

    private fun Rig.departed(groupId: String) = GroupMembersStore.decode(checkNotNull(groupMap[groupId]).departed).toSet()

    @Test
    fun aDepartedMemberRejoinsByItsOwnFrameAndItsEarlySeedIsReplayed() =
        runTest {
            // The lab repro (Pixel 9, 2026-09-11): leave a group, then "create" it again with the same
            // people — the same id everywhere — and send. The seed floods first (held: sender departed),
            // then the frame that carries the roster rejoins the sender, the seed replays and adopts, and
            // the message opens on its first pass.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            rig.depart(group, alice, leftAt = 10L)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-back", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertTrue(rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).isEmpty())
            assertEquals(setOf(alice.nodeId), rig.departed(group.id))

            rig.deliver(alice, author.groupFrame(group, "g-back", "back again", sentAt = 20L))

            assertEquals(setOf(rig.self.nodeId, alice.nodeId), rig.members(group.id))
            assertTrue(rig.departed(group.id).isEmpty())
            coVerify(exactly = 1) { rig.groups.recordRejoin(group.id, alice.nodeId, 20L, rekey = true) }
            assertEquals(1L, rig.metrics.groups().groupSeedsReplayed)
            assertEquals(1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            assertEquals("back again", rig.msgMap["g-back"]?.body)
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
            assertTrue("a rejoin that rekeys sends no seed of its own", rig.groupKeysFlushed.none { it.first == alice.nodeId })

            // A second leave/rejoin inside the hour restores membership again but does not rekey again —
            // the fan-out floor — so our current seed goes to her instead: her own leave dropped every chain she held,
            // and nothing else would send it (the crypto review of 2026-11-26). Not forced: her outbox row went with her
            // departure, and the seed floor bounds it.
            rig.depart(group, alice, leftAt = 30L)
            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = 40L))
            assertEquals(setOf(rig.self.nodeId, alice.nodeId), rig.members(group.id))
            coVerify(exactly = 1) { rig.groups.recordRejoin(group.id, alice.nodeId, 40L, rekey = false) }
            assertEquals(listOf(alice.nodeId to false), rig.groupKeysFlushed.filter { it.first == alice.nodeId })
        }

    @Test
    fun anotherMembersFrameLeavesADepartedSendersSeedParkedUntilTheyRejoin() =
        runTest {
            // Work item 44: bob's frames used to release alice's parked seed on every pass, the replay found
            // her still departed and parked it again with a fresh clock — the hold never aged out and the
            // held/replayed counts climbed once per group frame. Her seed waits on her own rejoin, not on
            // the roster, so bob's traffic must leave it exactly where it is.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            val group = rig.seedRatchetGroup(alice, bob)
            rig.depart(group, alice, leftAt = 10L)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-parked", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)

            // Bob never saw alice's leave, so his roster still lists her — but only her own signature lifts
            // the tombstone, and none of his frames touches her seed.
            for (sentAt in 20L..22L) rig.deliver(bob, rig.groupUpdate(bob, group, sentAt = sentAt))

            assertEquals(setOf(alice.nodeId), rig.departed(group.id))
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(0L, rig.metrics.groups().groupSeedsReplayed)
            assertTrue(rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).isEmpty())

            // Her own frame rejoins her, and that is what releases the seed: replayed, adopted, opened.
            rig.deliver(alice, author.groupFrame(group, "g-back", "back again", sentAt = 30L))

            assertTrue(rig.departed(group.id).isEmpty())
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(1L, rig.metrics.groups().groupSeedsReplayed)
            assertEquals(1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            assertEquals("back again", rig.msgMap["g-back"]?.body)
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
        }

    @Test
    fun aDepartedSendersParkedSeedAgesOutDespiteTheGroupsTraffic() =
        runTest {
            // The TTL half of the same bug: with the seed no longer re-parked on every frame, its original
            // park time is what the sweep sees, and an hour of bob's messages does not keep it alive.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            val group = rig.seedRatchetGroup(alice, bob)
            rig.depart(group, alice, leftAt = 10L)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-stale", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            rig.nowMs += 2 * HOUR_MS
            rig.deliver(bob, rig.groupUpdate(bob, group, sentAt = 20L))

            assertEquals(1, rig.pendingGroupKeys.sweepExpired())
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(0L, rig.metrics.groups().groupSeedsReplayed)
        }

    @Test
    fun aReServedPreLeaveFrameDoesNotRejoinADepartedMember() =
        runTest {
            // Custody re-serves a frame alice sent BEFORE she left — she was a member then, so it lists her.
            // It must not undo the leave: the rejoin needs a frame newer than the recorded departure.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            rig.depart(group, alice, leftAt = 10L)

            rig.deliver(alice, rig.groupUpdate(alice, group, sentAt = 5L))

            assertEquals(setOf(rig.self.nodeId), rig.members(group.id))
            assertEquals(setOf(alice.nodeId), rig.departed(group.id))
            coVerify(exactly = 0) { rig.groups.recordRejoin(any(), any(), any(), any()) }
        }

    @Test
    fun anotherMembersFrameCannotReAddADepartedMember() =
        runTest {
            // Bob never saw alice's leave, so his roster still lists her. Only alice's own signature can
            // lift her tombstone — the mirror of "only her own signed leave can remove her".
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            val group = rig.seedRatchetGroup(alice, bob)
            rig.depart(group, alice, leftAt = 10L)

            rig.deliver(bob, rig.groupUpdate(bob, group, sentAt = 20L))

            assertEquals(setOf(rig.self.nodeId, bob.nodeId), rig.members(group.id))
            assertEquals(setOf(alice.nodeId), rig.departed(group.id))
            coVerify(exactly = 0) { rig.groups.recordRejoin(any(), any(), any(), any()) }
        }

    // --- a member who left changes neither the photo nor the name without rejoining (#363, ADR 2026-11.zpdc) ---

    /** Alice, bob and us share [LEAVER_GROUP], named "Book Club" with photo "kept" (shown) at clock 5; alice left at 10. */
    private fun Rig.leaverGroup(
        alice: Party,
        bob: Party,
    ): List<String> {
        pin(alice)
        pin(bob)
        // A contact's group, so a pull would be made rather than held as a request's (#282).
        settings.accepted.value = setOf(alice.nodeId, bob.nodeId)
        val members = listOf(self.nodeId, alice.nodeId, bob.nodeId)
        seedGroup(
            LEAVER_GROUP,
            members = members,
            createdBy = bob.nodeId,
            name = "Book Club",
            nameUpdatedAt = 5L,
            photoHash = "kept",
            photoUpdatedAt = 5L,
        )
        depart(group(members = members, createdBy = bob.nodeId, id = LEAVER_GROUP), alice, leftAt = 10L)
        return members
    }

    /** The row still holds the name and the photo [leaverGroup] seeded, and no rename or photo line was written. */
    private fun Rig.assertNameAndPhotoUnchanged() {
        val row = checkNotNull(groupMap[LEAVER_GROUP])
        assertEquals("Book Club", row.name)
        assertEquals(5L, row.nameUpdatedAt)
        assertEquals("kept", row.photoHash)
        assertEquals(5L, row.photoUpdatedAt)
        assertEquals("kept", row.photoShownHash)
        assertEquals(0, msgMap.values.count { it.kind == MessageEntity.KIND_GROUP_RENAMED })
        assertEquals(0, msgMap.values.count { it.kind == MessageEntity.KIND_GROUP_PHOTO })
    }

    /** The one status line of [kind] the rig holds. */
    private fun Rig.lineOf(kind: Int) = msgMap.values.single { it.kind == kind }

    @Test
    fun aDepartedMembersUpdateNamingANewPhotoChangesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val members = rig.leaverGroup(alice, bob)

            // Accepted (she is a founding member), but she is not a current one, so its photo is not read.
            val frame =
                rig.group(
                    members = members - alice.nodeId,
                    departed = listOf(alice.nodeId),
                    createdBy = bob.nodeId,
                    id = LEAVER_GROUP,
                    photoHash = "theirs",
                    photoUpdatedAt = 20L,
                )
            rig.deliver(alice, rig.groupUpdate(alice, frame, sentAt = 20L))

            rig.assertNameAndPhotoUnchanged()
            rig.assertNeverWanted("theirs")
            assertEquals(setOf(alice.nodeId), rig.departed(LEAVER_GROUP))
        }

    @Test
    fun aDepartedMembersUpdateReArmsTheHeldPhotosPullAndNotItsOwn() =
        runTest {
            // The decided photo is not shown yet and its bytes are not here: the frame re-arms that pull, as a frame
            // naming no photo does (ADR 2026-09.nxcq), and never wants the photo it names.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val members = rig.leaverGroup(alice, bob)
            rig.groupMap[LEAVER_GROUP] = checkNotNull(rig.groupMap[LEAVER_GROUP]).copy(photoShownHash = null)

            val frame =
                rig.group(
                    members = members - alice.nodeId,
                    departed = listOf(alice.nodeId),
                    createdBy = bob.nodeId,
                    id = LEAVER_GROUP,
                    photoHash = "theirs",
                    photoUpdatedAt = 20L,
                )
            rig.deliver(alice, rig.groupUpdate(alice, frame, sentAt = 20L))

            assertEquals("kept", rig.groupMap[LEAVER_GROUP]?.photoHash)
            assertNull(rig.groupMap[LEAVER_GROUP]?.photoShownHash)
            coVerify(exactly = 1) {
                rig.blobExchange.want(
                    "kept",
                    alice.nodeId,
                    null,
                    null,
                    until = null,
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                )
            }
            rig.assertNeverWanted("theirs")
            assertEquals(0, rig.msgMap.values.count { it.kind == MessageEntity.KIND_GROUP_PHOTO })
        }

    @Test
    fun aDepartedMembersUpdateNamingANewNameChangesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val members = rig.leaverGroup(alice, bob)

            val frame =
                rig.group(
                    members = members - alice.nodeId,
                    departed = listOf(alice.nodeId),
                    createdBy = bob.nodeId,
                    id = LEAVER_GROUP,
                    name = "Renamed",
                )
            rig.deliver(alice, rig.groupUpdate(alice, frame, sentAt = 20L))

            rig.assertNameAndPhotoUnchanged()
            assertEquals(setOf(alice.nodeId), rig.departed(LEAVER_GROUP))
        }

    @Test
    fun aDepartedMembersFrameListingThemWithoutRejoiningChangesNeither() =
        runTest {
            // Listing her does not make her current; only a rejoin does, and this frame is no rejoin.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val members = rig.leaverGroup(alice, bob)

            val frame =
                rig.group(
                    members = members,
                    createdBy = bob.nodeId,
                    id = LEAVER_GROUP,
                    name = "Renamed",
                    photoHash = "theirs",
                    photoUpdatedAt = 20L,
                )
            rig.deliver(alice, rig.groupUpdate(alice, frame, sentAt = 8L))

            rig.assertNameAndPhotoUnchanged()
            rig.assertNeverWanted("theirs")
            assertEquals(setOf(alice.nodeId), rig.departed(LEAVER_GROUP))
            coVerify(exactly = 0) { rig.groups.recordRejoin(any(), any(), any(), any()) }
        }

    @Test
    fun aDepartedMembersGroupChatIsHandledAsBeforeButChangesNeither() =
        runTest {
            // A chat frame's roster meets the same rule: the chat is handled as before, its name and photo unread.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val members = rig.leaverGroup(alice, bob)

            val frame =
                rig.group(
                    members = members - alice.nodeId,
                    departed = listOf(alice.nodeId),
                    createdBy = bob.nodeId,
                    id = LEAVER_GROUP,
                    name = "Renamed",
                    photoHash = "theirs",
                    photoUpdatedAt = 20L,
                )
            rig.deliver(alice, rig.groupChat(alice, frame, "g-left", "still here", sentAt = 20L))

            rig.assertNameAndPhotoUnchanged()
            rig.assertNeverWanted("theirs")
            assertEquals("still here", rig.msgMap["g-left"]?.body)
        }

    @Test
    fun aFrameThatRejoinsADepartedMemberTakesItsPhotoAndName() =
        runTest {
            // Her own newer frame listing her brings her back, and with that she is current: the frame's photo
            // and name are decided as anyone's, and the rejoin, rename and photo lines are written.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val members = rig.leaverGroup(alice, bob)

            val frame =
                rig.group(
                    members = members,
                    createdBy = bob.nodeId,
                    id = LEAVER_GROUP,
                    name = "Renamed",
                    photoHash = "theirs",
                    photoUpdatedAt = 20L,
                )
            rig.deliver(alice, rig.groupUpdate(alice, frame, sentAt = 20L))

            val row = checkNotNull(rig.groupMap[LEAVER_GROUP])
            assertEquals("Renamed", row.name)
            assertEquals(20L, row.nameUpdatedAt)
            assertEquals("theirs", row.photoHash)
            assertEquals(20L, row.photoUpdatedAt)
            assertEquals("not shown until its bytes arrive", "kept", row.photoShownHash)
            assertTrue(rig.departed(LEAVER_GROUP).isEmpty())
            coVerify(exactly = 1) { rig.groups.recordRejoin(LEAVER_GROUP, alice.nodeId, 20L, rekey = true) }
            assertEquals(alice.nodeId, rig.lineOf(MessageEntity.KIND_GROUP_RENAMED).senderId)
            assertEquals(alice.nodeId, rig.lineOf(MessageEntity.KIND_GROUP_PHOTO).senderId)
            coVerify(exactly = 1) {
                rig.blobExchange.want(
                    "theirs",
                    alice.nodeId,
                    null,
                    null,
                    until = null,
                    untilKnown = any(),
                    ceiling = FileIntake.MAX_AVATAR_BYTES,
                )
            }
        }

    @Test
    fun aCurrentMemberReAssertingTheLeaversPreLeavePhotoIsStillTaken() =
        runTest {
            // A photo alice set before she left, heard here only after the leave, lands with a current member's
            // frame (ADR 2026-11.zpdc).
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            val members = rig.leaverGroup(alice, bob)

            val frame =
                rig.group(
                    members = members,
                    createdBy = bob.nodeId,
                    id = LEAVER_GROUP,
                    photoHash = "alices",
                    photoUpdatedAt = 8L,
                )
            rig.deliver(bob, rig.groupUpdate(bob, frame, sentAt = 15L))

            val row = checkNotNull(rig.groupMap[LEAVER_GROUP])
            assertEquals("alices", row.photoHash)
            assertEquals(8L, row.photoUpdatedAt)
            assertEquals(bob.nodeId, rig.lineOf(MessageEntity.KIND_GROUP_PHOTO).senderId)
            assertEquals(setOf(alice.nodeId), rig.departed(LEAVER_GROUP))
        }

    @Test
    fun aSeedForAGroupWeHoldTakesTheOrdinaryPathUntouched() =
        runTest {
            // The hold is only for a group with no row: a seed for one we already hold adopts inline, exactly
            // as before, and never touches the buffer.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed-known", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            assertEquals(0L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(1L, rig.metrics.groups().groupSeedsAdopted)
            assertTrue(rig.pendingGroupKeys.release(group.id).isEmpty())
        }

    // --- the seed carries its founding roster (work item #47) ---

    /** A `CTL_GROUP_KEY` from [author]'s party carrying the seed and [roster], as a #47-era sender emits it. */
    private fun Rig.rosterSeed(
        author: GroupRatchetAuthor,
        roster: GroupInfo,
        id: String,
        sentAt: Long = 5L,
    ) = V2Author(author.party, this).dm(
        id,
        "",
        ctl = MessageContent.CTL_GROUP_KEY,
        gk = GroupKeyPayload(author.groupId, keys = listOf(author.seed()), group = roster),
        sentAt = sentAt,
    )

    @Test
    fun aSeedCarryingItsRosterPinsTheGroupAndAdoptsOnItsFirstPass() =
        runTest {
            // The relay-only member of work item #47: the seed is the only frame their DM scope can carry,
            // so the roster it now carries is what creates the row — through reconcileGroup, exactly as a
            // group frame would — and the same pass then adopts the seed and the root.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.unknownRatchetGroup(alice).copy(name = "Team")
            // Accepted, so its ack and key request go: a quiet member holds them (ADR 2026-12.ajfq), not this test's subject.
            rig.settings.accepted.value = setOf(group.id)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(alice, rig.rosterSeed(author, group, "seed-roster", sentAt = 7L))

            // Pinned from the seed: the founding roster, the creator, the name — and no photo to pull.
            val row = checkNotNull(rig.groupMap[group.id])
            assertEquals(group.members.toSet(), GroupMembersStore.decode(row.members).toSet())
            assertEquals(alice.nodeId, row.createdBy)
            assertEquals("Team", row.name)
            assertEquals(7L, row.createdAt)
            assertNull(row.photoHash)
            assertEquals(MessageEntity.KIND_GROUP_CREATED, rig.msgMap["created:${group.id}"]?.kind)
            // Adopted on this pass, nothing parked, the ack rode back, custody replayed as for any seed.
            assertEquals(0L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(1L, rig.metrics.groups().groupSeedsAdopted)
            assertEquals(1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            assertTrue(rig.originated.any { it.type == FrameType.CHAT && it.recipientId == alice.nodeId })
            assertEquals(listOf<Pair<String?, String?>>(group.id to alice.nodeId), rig.custodyReplays)
            assertEquals(0L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
            // The first-sight custody replay ran once and was told to skip the seed itself: it is already
            // custodied when the pipeline dispatches it, and re-entering it nested under its own pin would
            // move the adopt, the ack and the root gossip out of this pass.
            assertEquals(listOf(group.id to "seed-roster"), rig.seedCustodyReplays)
            // The seed frame kept the ctl contract: never a message row, never a receipt.
            assertFalse(rig.msgMap.containsKey("seed-roster"))
            assertFalse(rig.originated.any { it.type == FrameType.RECEIPT })

            // The founding frame then opens on its own first pass — no NO_KEY, no replay needed.
            rig.deliver(alice, author.groupFrame(group, "g-first", "founded across the relay", sentAt = 8L))
            assertEquals("founded across the relay", rig.msgMap["g-first"]?.body)
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
            assertEquals(0L, rig.drops(DropReason.RATCHET_DUPLICATE))
        }

    @Test
    fun aSeedWhoseRosterDoesNotDeriveToItsIdIsParkedNotPinned() =
        runTest {
            // vetRoster's first-sight rule applies to a seed exactly as to a frame: an id that is not the
            // hash of the founding set is refused, counted, and the seed parks as a roster-less one would.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val forged = rig.unknownRatchetGroup(alice).copy(id = "g-forged")
            val author = GroupRatchetAuthor(alice, forged.id)

            rig.deliver(alice, rig.rosterSeed(author, forged, "seed-forged"))

            assertNull(rig.groupMap["g-forged"])
            assertEquals(1L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(0L, rig.metrics.groups().groupSeedsAdopted)
            assertTrue(rig.seedCustodyReplays.isEmpty())
        }

    @Test
    fun aSeedWhoseRosterOmitsUsIsParkedSilently() =
        runTest {
            // Not our group (the roster derives, but we are not in it): nothing to vet, nothing to count —
            // the seed is parked, as any seed naming a group we do not hold.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            val theirs = rig.group(members = listOf(alice.nodeId, bob.nodeId), createdBy = alice.nodeId)
            val author = GroupRatchetAuthor(alice, theirs.id)

            rig.deliver(alice, rig.rosterSeed(author, theirs, "seed-theirs"))

            assertNull(rig.groupMap[theirs.id])
            assertEquals(0L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
        }

    @Test
    fun aSeedWhoseRosterNamesAnotherGroupIsParkedWithTheRosterIgnored() =
        runTest {
            // `group.id` must be the seed's own `groupId`: a roster for some other group is malformed and
            // ignored outright — never reconciled under either id.
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            val ours = rig.unknownRatchetGroup(alice)
            val other = rig.unknownRatchetGroup(alice, bob)
            val author = GroupRatchetAuthor(alice, ours.id)

            rig.deliver(alice, rig.rosterSeed(author, other, "seed-mismatch"))

            // Parked first (the positive effect of this very seed), then nothing else: no row under either id, no
            // adoption, no first-sight replay. The refusal counter separates this guard from vetRoster's, which counts.
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertNull(rig.groupMap[ours.id])
            assertNull(rig.groupMap[other.id])
            assertEquals(0L, rig.metrics.groups().groupSeedsAdopted)
            assertTrue(rig.seedCustodyReplays.isEmpty())
            assertEquals(0L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
        }

    @Test
    fun aSeedWhoseRosterNamesABlockedCreatorIsParkedNotPinned() =
        runTest {
            // groupFrameRefused's new-group rule, the proxy case: a non-blocked member's seed carries a
            // roster whose creator we blocked. A group a blocked user starts is never created here,
            // whichever frame carries its roster (the blocked creator's own frames never reach delivery).
            val rig = Rig(backgroundScope)
            val alice = party()
            val bob = party()
            rig.pin(alice)
            rig.pin(bob)
            rig.settings.blocked.value = setOf(alice.nodeId)
            val group = rig.unknownRatchetGroup(alice, bob)
            val author = GroupRatchetAuthor(bob, group.id)

            rig.deliver(bob, rig.rosterSeed(author, group, "seed-blocked"))

            assertNull(rig.groupMap[group.id])
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(0L, rig.metrics.groups().groupSeedsAdopted)
        }

    @Test
    fun aDepartedSendersRosterCarryingSeedRejoinsThemAndAdopts() =
        runTest {
            // The second park shape, retired for a #47-era sender: the rejoiner's seed is their own signed
            // frame listing them as a member, so it rejoins them (sentAt beats the leave), rekeys, and
            // adopts on the same pass — no park, no wait for the frame that follows.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            rig.depart(group, alice, leftAt = 10L)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(alice, rig.rosterSeed(author, group, "seed-rejoin", sentAt = 20L))

            assertEquals(setOf(rig.self.nodeId, alice.nodeId), rig.members(group.id))
            assertTrue(rig.departed(group.id).isEmpty())
            coVerify(exactly = 1) { rig.groups.recordRejoin(group.id, alice.nodeId, 20L, rekey = true) }
            assertEquals(0L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(1L, rig.metrics.groups().groupSeedsAdopted)
            assertEquals(1, rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).size)
            // Not a first sight: the row existed, so no seed-custody replay was asked for.
            assertTrue(rig.seedCustodyReplays.isEmpty())

            rig.deliver(alice, author.groupFrame(group, "g-back", "back again", sentAt = 21L))
            assertEquals("back again", rig.msgMap["g-back"]?.body)
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
        }

    @Test
    fun aReServedPreLeaveRosterCarryingSeedStaysParked() =
        runTest {
            // Custody re-serves a seed alice sent BEFORE she left: it lists her, but the rejoin needs a frame
            // newer than the recorded departure, so the tombstone stands and the seed parks as before.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            rig.depart(group, alice, leftAt = 10L)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(alice, rig.rosterSeed(author, group, "seed-preleave", sentAt = 5L))

            assertEquals(setOf(rig.self.nodeId), rig.members(group.id))
            assertEquals(setOf(alice.nodeId), rig.departed(group.id))
            coVerify(exactly = 0) { rig.groups.recordRejoin(any(), any(), any(), any()) }
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(0L, rig.metrics.groups().groupSeedsAdopted)
            assertTrue(rig.groupRatchetStore.recvChains(group.id, alice.nodeId, 1).isEmpty())
        }

    @Test
    fun aReServedPreLeaveSeedNamingTheGroupAnewLeavesTheName() =
        runTest {
            // A departed sender's pre-leave seed still runs reconcileGroup (ADR 2026-09.mjaj) and carries the
            // name (`toFoundingInfo`), but its sender is not current, so the name stands (ADR 2026-11.zpdc).
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            rig.groupMap[group.id] = checkNotNull(rig.groupMap[group.id]).copy(name = "Book Club", nameUpdatedAt = 2L)
            rig.depart(group, alice, leftAt = 10L)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(alice, rig.rosterSeed(author, group.copy(name = "Renamed"), "seed-renamed", sentAt = 8L))

            assertEquals("Book Club", rig.groupMap[group.id]?.name)
            assertEquals(2L, rig.groupMap[group.id]?.nameUpdatedAt)
            assertEquals(0, rig.msgMap.values.count { it.kind == MessageEntity.KIND_GROUP_RENAMED })
            assertEquals(setOf(alice.nodeId), rig.departed(group.id))
            assertEquals(1L, rig.metrics.groups().groupSeedsHeld)
        }

    @Test
    fun aRosterCarryingSeedForAGroupWeHoldTakesTheOrdinaryPathUntouched() =
        runTest {
            // The pin runs only for the two shapes that would otherwise park. A seed for a group we hold,
            // from a member, adopts inline and its roster is never reconciled — not even a newer name.
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)

            rig.deliver(alice, rig.rosterSeed(author, group.copy(name = "Renamed"), "seed-held", sentAt = 99L))

            assertEquals("", rig.groupMap[group.id]?.name)
            assertEquals(0L, rig.metrics.groups().groupSeedsHeld)
            assertEquals(1L, rig.metrics.groups().groupSeedsAdopted)
            assertTrue(rig.seedCustodyReplays.isEmpty())
            coVerify(exactly = 0) { rig.groups.upsert(any()) }
        }

    // --- Read receipts (ADR 2026-11.z6jw): the author's side of the read mask ---

    /** One of our own messages in [conversationId], to [recipientId] for a DM. */
    private fun Rig.authoredHere(
        id: String,
        conversationId: String,
        recipientId: String? = null,
        senderId: String = self.nodeId,
    ) {
        msgMap[id] =
            MessageEntity(id = id, senderId = senderId, recipientId = recipientId, conversationId = conversationId, body = "x", sentAt = 1L)
    }

    @Test
    fun aSealedReadAppliesAndImpliesTheDelivery() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.authoredHere("dm-1", alice.nodeId, recipientId = alice.nodeId)
            rig.authoredHere("dm-2", alice.nodeId, recipientId = alice.nodeId)

            // Read before any delivery receipt: both the tick and the read land from this one frame.
            rig.deliver(
                alice,
                V2Author(alice, rig).dm("r1", "", ctl = MessageContent.CTL_RECEIPT, ack = "dm-1", acks = listOf("dm-2"), rm = 0b01L),
            )

            coVerify { rig.messages.markReceived("dm-1", any()) }
            coVerify { rig.messages.markReceived("dm-2", any()) }
            assertNotNull("read", rig.receiptMap["dm-1" to alice.nodeId]?.readAt)
            assertNull("delivered, not read", rig.receiptMap["dm-2" to alice.nodeId]?.readAt)
        }

    @Test
    fun everyBitSetReadsEveryIdAndBitsPastTheListAreIgnored() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.authoredHere("dm-1", alice.nodeId, recipientId = alice.nodeId)
            rig.authoredHere("dm-2", alice.nodeId, recipientId = alice.nodeId)
            rig.authoredHere("dm-3", alice.nodeId, recipientId = alice.nodeId)

            val author = V2Author(alice, rig)
            rig.deliver(alice, author.dm("r1", "", ctl = MessageContent.CTL_RECEIPT, acks = listOf("dm-1", "dm-2"), rm = -1L))
            // Bit 0 clear and every bit past the one-id list set: the id stays unread.
            rig.deliver(alice, author.dm("r2", "", ctl = MessageContent.CTL_RECEIPT, ack = "dm-3", rm = -2L))

            assertNotNull(rig.receiptMap["dm-1" to alice.nodeId]?.readAt)
            assertNotNull(rig.receiptMap["dm-2" to alice.nodeId]?.readAt)
            assertNull(rig.receiptMap["dm-3" to alice.nodeId]?.readAt)
        }

    @Test
    fun aReceiptWithoutAMaskReadsNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.authoredHere("dm-1", alice.nodeId, recipientId = alice.nodeId)

            rig.deliver(alice, V2Author(alice, rig).dm("r1", "", ctl = MessageContent.CTL_RECEIPT, ack = "dm-1"))

            assertEquals(alice.nodeId, rig.receiptMap["dm-1" to alice.nodeId]?.ackerNodeId)
            assertNull(rig.receiptMap["dm-1" to alice.nodeId]?.readAt)
        }

    @Test
    fun aGroupMembersReadIsRecordedAndANonMembersNamesNobody() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            val mallory = party()
            rig.pin(alice)
            rig.pin(mallory)
            rig.seedGroup("g-r1", members = listOf(rig.self.nodeId, alice.nodeId), createdBy = rig.self.nodeId)
            rig.authoredHere("gm-1", "g-r1")

            rig.deliver(mallory, V2Author(mallory, rig).dm("r0", "", ctl = MessageContent.CTL_RECEIPT, ack = "gm-1", rm = -1L))
            assertTrue("a non-member names nobody", rig.receiptMap.isEmpty())

            rig.deliver(alice, V2Author(alice, rig).dm("r1", "", ctl = MessageContent.CTL_RECEIPT, ack = "gm-1", rm = -1L))
            assertNotNull(rig.receiptMap["gm-1" to alice.nodeId]?.readAt)
        }

    @Test
    fun aReadOfARoomPostACommonsPostOrSomeoneElsesGroupMessageRecordsNoReadAt() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.seedGroup("g-r2", members = listOf(rig.self.nodeId, alice.nodeId, "sam"), createdBy = rig.self.nodeId)
            rig.authoredHere("room-1", Conversations.NEARBY)
            rig.authoredHere("commons-1", Conversations.commonsIdFor("ab"))
            rig.authoredHere("sams-1", "g-r2", senderId = "sam")

            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("r1", "", ctl = MessageContent.CTL_RECEIPT, acks = listOf("room-1", "commons-1", "sams-1"), rm = -1L),
            )

            assertEquals("the room still names any signed acker", alice.nodeId, rig.receiptMap["room-1" to alice.nodeId]?.ackerNodeId)
            assertTrue("no read anywhere", rig.receiptMap.values.all { it.readAt == null })
        }

    @Test
    fun anUnheldIdRecordsNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)

            rig.deliver(alice, V2Author(alice, rig).dm("r1", "", ctl = MessageContent.CTL_RECEIPT, ack = "nobody-has-it", rm = -1L))

            assertTrue(rig.receiptMap.isEmpty())
        }

    @Test
    fun aPlainDmsMaskIndexesItsInlineAcksAlone() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            rig.authoredHere("dm-1", alice.nodeId, recipientId = alice.nodeId)
            rig.authoredHere("dm-2", alice.nodeId, recipientId = alice.nodeId)

            // Bit 0 is acks[0]: the frame's own id is never in the list.
            rig.deliver(alice, V2Author(alice, rig).dm(FrameId.new(), "reply", acks = listOf("dm-1", "dm-2"), rm = 0b10L))

            assertNull(rig.receiptMap["dm-1" to alice.nodeId]?.readAt)
            assertNotNull(rig.receiptMap["dm-2" to alice.nodeId]?.readAt)
        }

    @Test
    fun aCompactReceiptsMaskApplies() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinLoraPeer(alice)
            val (a, b) = FrameId.new() to FrameId.new()
            rig.authoredHere(a, alice.nodeId, recipientId = alice.nodeId)
            rig.authoredHere(b, alice.nodeId, recipientId = alice.nodeId)

            rig.pipeline.deliverLoraDirect(
                openedFrom(
                    alice,
                    FrameId.new(),
                    MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = listOf(a, b), rm = 0b10L),
                ),
            )

            assertNull(rig.receiptMap[a to alice.nodeId]?.readAt)
            assertNotNull(rig.receiptMap[b to alice.nodeId]?.readAt)
            assertEquals(DeliveryPlane.LoRa.code, rig.receiptMap[b to alice.nodeId]?.via)
        }

    // --- hostile input on the decrypt, seed and roster paths: refused, never committed, never evidence ---

    /** A content schema this build does not read: what a member on a newer build seals, opened by this one. */
    private fun futureContent(): ByteArray = MessageContent(body = "from a newer build", v = MessageContent.MAX_SUPPORTED + 1).encode()

    /**
     * A v2 DM whose plaintext is a newer content schema opens and is refused before the commit, so its chain key stays
     * where it was (mjaj: the ratchet consumes a key only on commit). It has no row and no ack, so custody re-serves it
     * for 24 h, and a build updated meanwhile must still be able to open it: every copy here is the same refusal, never
     * a DUPLICATE, never a reset, and the sender's next DM opens over it.
     */
    @Test
    fun aDmOfAFutureContentVersionIsRefusedUncommittedAndStillOpensOnEveryCopy() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            rig.deliver(alice, author.dm("dm-now", "hello"))
            assertEquals("hello", rig.msgMap["dm-now"]?.body)

            val future = author.dm("dm-future", "", plaintextOverride = futureContent())
            rig.deliver(alice, future)
            rig.deliver(alice, future)
            rig.deliver(alice, author.dm("dm-next", "still here"))
            assertEquals("the next index opens over the refused one", "still here", rig.msgMap["dm-next"]?.body)
            // Past the next index the refused one is a skipped key, not a consumed one: a third copy still opens.
            rig.deliver(alice, future)

            assertEquals(3L, rig.drops(DropReason.UNKNOWN_CONTENT_VERSION))
            assertEquals("a refused copy consumed its key", 0L, rig.drops(DropReason.RATCHET_DUPLICATE))
            assertNull(rig.msgMap["dm-future"])
            assertEquals(0, rig.resetsSent())
        }

    /** [aDmOfAFutureContentVersionIsRefusedUncommittedAndStillOpensOnEveryCopy] on the group form: the chain step stays too. */
    @Test
    fun aGroupFrameOfAFutureContentVersionIsRefusedUncommittedAndStillOpensOnEveryCopy() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            rig.deliver(alice, author.groupFrame(group, id = "g-now", body = "hello"))
            assertEquals("hello", rig.msgMap["g-now"]?.body)

            val future = author.groupFrame(group, id = "g-future", body = "", plaintextOverride = futureContent())
            rig.deliver(alice, future)
            rig.deliver(alice, future)
            rig.deliver(alice, author.groupFrame(group, id = "g-next", body = "still here"))
            assertEquals("the next index opens over the refused one", "still here", rig.msgMap["g-next"]?.body)
            rig.deliver(alice, future)

            assertEquals(3L, rig.drops(DropReason.UNKNOWN_CONTENT_VERSION))
            assertEquals("a refused copy consumed its chain step", 0L, rig.drops(DropReason.GROUP_RATCHET_DUPLICATE))
            assertNull(rig.msgMap["g-future"])
            assertEquals(0, rig.resetsSent())
        }

    /** The legacy v1 seal's own content-version gate: a newer schema is dropped as such, and the next v1 DM delivers. */
    @Test
    fun aV1DmOfAFutureContentVersionIsDroppedAndTheNextOneDelivers() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val header = MessageCrypto.header("v1-future", alice.nodeId, 5L, rig.self.nodeId)
            val enc = checkNotNull(alice.crypto.seal(futureContent(), header, mapOf(rig.self.nodeId to rig.self.bundle)))
            val future =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "v1-future",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = rig.self.nodeId,
                    payload = WireCodec.encodePayload(ChatContent(enc = enc)),
                )

            rig.deliver(alice, future)
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "v1-next", body = "still here"))

            assertEquals("still here", rig.msgMap["v1-next"]?.body)
            assertEquals(1L, rig.drops(DropReason.UNKNOWN_CONTENT_VERSION))
            assertNull(rig.msgMap["v1-future"])
        }

    /**
     * A v1 DM sealed under another frame's header (the AAD binds the id), then signed: verify passes, the open fails, and
     * the frame drops `DECRYPT_FAILED` with nothing delivered. Authored wrong rather than flipped after signing, which
     * would die at verify (ADR 005) and never reach the open.
     */
    @Test
    fun aSignedV1DmThatFailsToOpenIsDecryptFailedAndDeliversNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val wrongHeader = MessageCrypto.header("some-other-id", alice.nodeId, 5L, rig.self.nodeId)
            val enc =
                checkNotNull(
                    alice.crypto.seal(
                        MessageContent(body = "unreadable").encode(),
                        wrongHeader,
                        mapOf(rig.self.nodeId to rig.self.bundle),
                    ),
                )
            val bad =
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = "v1-bad",
                    senderId = alice.nodeId,
                    sentAt = 5L,
                    recipientId = rig.self.nodeId,
                    payload = WireCodec.encodePayload(ChatContent(enc = enc)),
                )

            rig.deliver(alice, bad)
            rig.deliver(alice, rig.dmChat(alice, rig.self, id = "v1-next", body = "still here"))

            assertEquals("still here", rig.msgMap["v1-next"]?.body)
            assertEquals(0L, rig.drops(DropReason.SIG_INVALID))
            assertEquals(1L, rig.drops(DropReason.DECRYPT_FAILED))
            assertNull(rig.msgMap["v1-bad"])
        }

    /**
     * An unsigned v3 tick whose compact plaintext is a newer schema. The compact decoder gates its own version (label 0)
     * and answers null, so this is `DECRYPT_FAILED`, never `UNKNOWN_CONTENT_VERSION` (a v3 frame cannot reach that
     * counter: the domain content it decodes to is always this build's version). Either way it is refused before
     * [unsignedButNotATick] and before the commit: no UNSIGNED_REFUSED, no consumed key, no reset, and the real tick at
     * the next index still applies.
     */
    @Test
    fun anUnsignedTickOfAFutureCompactSchemaIsDecryptFailedAndConsumesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val author = V2Author(alice, rig)
            val hello = FrameId.new()
            rig.deliver(alice, author.dm(hello, "hello", v3 = true))
            assertEquals("hello", rig.msgMap[hello]?.body)
            rig.confirm(author)
            val dmOut = FrameId.new()
            rig.ownDmTo(alice, dmOut)

            // {0: 2}: the compact layout's version label, one past what this build reads.
            val future =
                author.dm(
                    "u-future",
                    "",
                    ctl = MessageContent.CTL_RECEIPT,
                    ack = dmOut,
                    v3 = true,
                    plaintextOverride = byteArrayOf(0xa1.toByte(), 0x00, 0x02),
                )
            rig.pipeline.onDeliver(unsigned(future), future, alice.nodeId)
            rig.pipeline.onDeliver(unsigned(future), future, alice.nodeId)
            val tick = author.dm("u-tick", "", ctl = MessageContent.CTL_RECEIPT, ack = dmOut, v3 = true)
            rig.pipeline.onDeliver(unsigned(tick), tick, alice.nodeId, TransportKind.Bluetooth)
            coVerify(exactly = 1) { rig.messages.markReceived(dmOut, DeliveryPlane.Bluetooth) }
            // Past the next index, a third copy still opens (its key is a skipped one, never consumed) and is refused again.
            rig.pipeline.onDeliver(unsigned(future), future, alice.nodeId)

            assertEquals(3L, rig.drops(DropReason.DECRYPT_FAILED))
            assertEquals(0L, rig.drops(DropReason.UNKNOWN_CONTENT_VERSION))
            assertEquals(0L, rig.drops(DropReason.UNSIGNED_REFUSED))
            assertEquals(0L, rig.drops(DropReason.RATCHET_DUPLICATE))
            assertEquals(0, rig.resetsSent())
        }

    /** A group frame whose AEAD opens to bytes that are no content at all: `DECRYPT_FAILED`, uncommitted, the next one opens. */
    @Test
    fun aGroupFrameThatOpensToNoContentIsDecryptFailedAndConsumesNothing() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val group = rig.seedRatchetGroup(alice)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )

            val junk = author.groupFrame(group, id = "g-junk", body = "", plaintextOverride = UNDECODABLE)
            rig.deliver(alice, junk)
            rig.deliver(alice, author.groupFrame(group, id = "g-next", body = "still here"))
            assertEquals("still here", rig.msgMap["g-next"]?.body)
            rig.deliver(alice, junk)

            assertEquals(2L, rig.drops(DropReason.DECRYPT_FAILED))
            for (reason in DropReason.entries.filter { it.name.startsWith("GROUP_RATCHET_") }) {
                assertEquals("$reason", 0L, rig.drops(reason))
            }
            assertNull(rig.msgMap["g-junk"])
            assertEquals(0, rig.resetsSent())
        }

    /**
     * Group frames sealed under a seed we never adopted (the same member and epoch, another mint) and then signed: verify
     * passes and the AEAD refuses. That is the group plane's "the seed this frame needs is not here" (a sender who
     * re-minted after a wipe), so three distinct ids send one key request, and never a session reset: the group path
     * recovers by asking for the seed, not by re-rooting the pairwise session.
     */
    @Test
    fun groupFramesThatFailTheirAeadRequestTheKeyOnceAndNeverAReset() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val group = rig.seedRatchetGroup(alice)
            // Accepted, so its ack and key request go: a quiet member holds them (ADR 2026-12.ajfq), not this test's subject.
            rig.settings.accepted.value = setOf(group.id)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            assertEquals(1L, rig.metrics.groups().groupSeedsAdopted)
            val reMinted = GroupRatchetAuthor(alice, group.id)
            val fresh = System.currentTimeMillis() // the pipeline age-gates on the real clock

            rig.deliver(alice, reMinted.groupFrame(group, id = "wa-0", body = "x", sentAt = fresh))
            rig.deliver(alice, reMinted.groupFrame(group, id = "wa-1", body = "x", sentAt = fresh))
            assertEquals("two distinct ids are below the heuristic", 0L, rig.metrics.groups().groupKeyRequestsSent)
            rig.deliver(alice, reMinted.groupFrame(group, id = "wa-2", body = "x", sentAt = fresh))
            // The chain we hold is unharmed: the adopted seed's own frame still opens.
            rig.deliver(alice, author.groupFrame(group, id = "g-ok", body = "still here", sentAt = fresh))
            assertEquals("still here", rig.msgMap["g-ok"]?.body)

            assertEquals(3L, rig.drops(DropReason.GROUP_RATCHET_AEAD_FAIL))
            assertEquals(0L, rig.drops(DropReason.GROUP_RATCHET_NO_KEY))
            assertEquals(1L, rig.metrics.groups().groupKeyRequestsSent)
            (0..2).forEach { assertNull("wa-$it", rig.msgMap["wa-$it"]) }
            assertEquals(0, rig.resetsSent())
        }

    /**
     * [ancientUndecryptableFramesNeverBurnTheKeyRequestBudget] for the AEAD_FAIL arm: frames past the age window take no
     * slot in the distinct-id count, so after four of them two fresh ones still sit below the threshold, and the third
     * fresh one (the control) fires the request.
     */
    @Test
    fun ancientGroupFramesThatFailTheirAeadNeverBurnTheKeyRequestBudget() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val group = rig.seedRatchetGroup(alice)
            // Accepted, so its ack and key request go: a quiet member holds them (ADR 2026-12.ajfq), not this test's subject.
            rig.settings.accepted.value = setOf(group.id)
            val author = GroupRatchetAuthor(alice, group.id)
            rig.deliver(
                alice,
                V2Author(
                    alice,
                    rig,
                ).dm("seed1", "", ctl = MessageContent.CTL_GROUP_KEY, gk = GroupKeyPayload(group.id, keys = listOf(author.seed()))),
            )
            val reMinted = GroupRatchetAuthor(alice, group.id)

            // sentAt = 1L: far past REQUEST_MAX_FRAME_AGE_MS against the pipeline's wall clock.
            repeat(4) { i -> rig.deliver(alice, reMinted.groupFrame(group, id = "old-$i", body = "x", sentAt = 1L)) }
            assertEquals(4L, rig.drops(DropReason.GROUP_RATCHET_AEAD_FAIL))
            val fresh = System.currentTimeMillis()
            rig.deliver(alice, reMinted.groupFrame(group, id = "new-0", body = "x", sentAt = fresh))
            rig.deliver(alice, reMinted.groupFrame(group, id = "new-1", body = "x", sentAt = fresh))
            assertEquals("ancient frames took a slot in the distinct-id count", 0L, rig.metrics.groups().groupKeyRequestsSent)

            rig.deliver(alice, reMinted.groupFrame(group, id = "new-2", body = "x", sentAt = fresh))
            assertEquals(7L, rig.drops(DropReason.GROUP_RATCHET_AEAD_FAIL))
            assertEquals("the third fresh one is the control: the heuristic was reachable", 1L, rig.metrics.groups().groupKeyRequestsSent)
        }

    /**
     * A seed whose roster is over [GroupInfo.MAX_MEMBERS] (its id derives from its members, so only the cap is wrong) is
     * parked by [pinRosterFromSeed]'s own guard before it reaches [reconcileGroup]. vetRoster would refuse it too, so the
     * outcome alone cannot tell the two apart: the refusal counter is the only discriminant — 0 here, 1 if the guard
     * were removed and vetRoster did the refusing.
     */
    @Test
    fun aSeedWhoseRosterIsOverTheMemberCapIsParkedWithoutReachingTheRosterVet() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pin(alice)
            val others = (1 until GroupInfo.MAX_MEMBERS).map { party() }
            val roster = rig.unknownRatchetGroup(alice, *others.toTypedArray())
            assertEquals(GroupInfo.MAX_MEMBERS + 1, roster.members.size)
            val author = GroupRatchetAuthor(alice, roster.id)

            rig.deliver(alice, rig.rosterSeed(author, roster, "seed-over-cap"))

            assertEquals("the seed parked", 1L, rig.metrics.groups().groupSeedsHeld)
            assertNull(rig.groupMap[roster.id])
            assertEquals(0L, rig.metrics.groups().groupSeedsAdopted)
            assertTrue(rig.seedCustodyReplays.isEmpty())
            assertEquals("refused by the seed's own guard, not by vetRoster", 0L, rig.drops(DropReason.GROUP_ROSTER_REFUSED))
        }

    /**
     * Shape 4, the era a frame comes from: Alice reset our session, so the root of her first contact drains as `prevRoot`.
     * Three distinct signed frames she sealed in that drained era, re-served now and failing their AEAD, are ciphertext
     * that was doomed before it arrived and must not count toward a reset. What refuses them is the responder's
     * `sentAt < establishedAt` check in `isLiveEvidence` (ADR 024/026): no gate reads which root a frame was tried
     * under. This adds a real `prevRoot` drain to `framesSealedBeforeTheCurrentEraAreNotEvidenceThatItIsBroken`, which
     * pins the same check. The control is the same failure, three ids, from the live era: it does fire, so the setup
     * could have shown a reset.
     */
    @Test
    fun aDrainedEraFailingItsAeadIsNoResetEvidenceWhileTheLiveEraIs() =
        runTest {
            val rig = Rig(backgroundScope)
            val alice = party()
            rig.pinRatchetCapable(alice, RatchetCrypto.generateKeyPair().pub)
            val drained = V2Author(alice, rig)
            rig.deliver(alice, drained.dm("first-contact", "hello"))
            val live = V2Author(alice, rig, at = 1_000L)
            rig.deliver(alice, live.dm("reset-1", "", ctl = MessageContent.CTL_SESSION_RESET, sentAt = 1_000L, mutateHeader = ::flagged))
            val session = checkNotNull(rig.ratchetStore.session(alice.nodeId))
            assertEquals("the reset is adopted", 1_000L, session.establishedAt)
            assertNotNull("the first era drains", session.prevRoot)
            val before = rig.resetsSent()

            fun skipped(h: RatchetHeader) = RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n + 5, init = h.init, flags = h.flags)
            (1..3).forEach { rig.deliver(alice, drained.dm("drain-$it", "unreadable", sentAt = 500L, mutateHeader = ::skipped)) }
            assertEquals(3L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals("a drained era's ciphertext is not evidence against the live one", before, rig.resetsSent())

            (1..3).forEach { rig.deliver(alice, live.dm("live-$it", "unreadable", sentAt = 1_000L, mutateHeader = ::skipped)) }
            assertEquals(6L, rig.drops(DropReason.RATCHET_AEAD_FAIL))
            assertEquals("the live era's failure is the control", before + 1, rig.resetsSent())
        }

    private companion object {
        /** The group-only threshold-one resets one hour holds (`InboundPipeline.GROUP_ONLY_RESETS_PER_HOUR`). */
        const val PQ_RESET_BUDGET_FILL = InboundPipeline.GROUP_ONLY_RESETS_PER_HOUR

        /** The AAD of a seal of ours a post-quantum test makes outside the pipeline: never opened, only its session counts. */
        val AAD_PQ = "pq|test".toByteArray()

        // The group walkie's talk key and session in the beacon and chunk tests.
        const val KID = 0x5eed

        // A session id as `FrameId.new` mints one: a beacon naming anything else is malformed (ADR 2026-11.ry36).
        val SESSION = FrameId.fromBytes(ByteArray(16) { (0x30 + it).toByte() })
        val TALK_KEY = ByteArray(32) { 0x42 }

        const val HYBRID_TEMPLATE = "DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM_RAW"

        /** CBOR for the integer 1: a valid item that no content type is, so every payload read fails on it (AND-12). */
        val UNDECODABLE = byteArrayOf(0x01)

        /** Era/skew offsets in the reset-heuristic cases are all whole hours. */
        const val HOUR_MS = 60 * 60_000L

        /** The prekey id the Rig's fake identity serves (mirrors IdentityKeyStore.prekeyPrivFor). */
        const val SPK_ID = 1

        /** The group the leaver cases hold (`leaverGroup`); within the pin, so its id need not derive. */
        const val LEAVER_GROUP = "g-leaver"

        /** The rig clock in the direct-link cases: far enough from zero that a stamp outside the skew bound is positive. */
        const val LINK_NOW = 1_700_000_000_000L

        /** How far [assertRigState] looks for receive chains and skipped keys: past anything a vector scenario holds. */
        const val STATE_EPOCHS = 8
        const val STATE_INDICES = 16

        /** 👩🏽‍❤️‍💋‍👨🏼 — the longest RGI emoji sequence Unicode ships: 10 code points, 15 UTF-16 units, 35 B UTF-8. */
        const val LONGEST_RGI = "\uD83D\uDC69\uD83C\uDFFD\u200D\u2764\uFE0F\u200D\uD83D\uDC8B\u200D\uD83D\uDC68\uD83C\uDFFC"
    }
}
