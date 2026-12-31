package app.getknit.knit.mesh

import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import androidx.room3.withWriteTransaction
import app.getknit.knit.BuildConfig
import app.getknit.knit.TextLimits
import app.getknit.knit.badge.BadgeIssuer
import app.getknit.knit.badge.BadgeJournal
import app.getknit.knit.badge.BadgeRefresher
import app.getknit.knit.badge.PinnedBadgeKey
import app.getknit.knit.badge.hexOf
import app.getknit.knit.badge.sha256
import app.getknit.knit.call.CallSignals
import app.getknit.knit.call.GroupBeacon
import app.getknit.knit.call.GroupCastPolicy
import app.getknit.knit.call.GroupRelayGap
import app.getknit.knit.call.LaneKeyLookup
import app.getknit.knit.call.SessionKey
import app.getknit.knit.call.TalkKey
import app.getknit.knit.call.TalkWire
import app.getknit.knit.call.TurnServer
import app.getknit.knit.call.TurnSource
import app.getknit.knit.clampToUtf16
import app.getknit.knit.contacts.DirectContacts
import app.getknit.knit.data.AttachmentIdentities
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.MeshBlobStore
import app.getknit.knit.data.MessageReceiptRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerPqRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.PinRepository
import app.getknit.knit.data.QuoteVerifier
import app.getknit.knit.data.ReactionRepository
import app.getknit.knit.data.crypto.DatabaseLossMark
import app.getknit.knit.data.crypto.PublishedPqKeys
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.group.toFoundingInfo
import app.getknit.knit.data.group.toGroupInfo
import app.getknit.knit.data.image.PreviewThumbs
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.EditRules
import app.getknit.knit.data.message.EditSeenRepository
import app.getknit.knit.data.message.HeldResealEntity
import app.getknit.knit.data.message.MentionStore
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.PendingEditRepository
import app.getknit.knit.data.message.StyleStore
import app.getknit.knit.data.message.isStatusNotice
import app.getknit.knit.data.message.withAlbum
import app.getknit.knit.data.message.withReply
import app.getknit.knit.data.message.withVideo
import app.getknit.knit.data.message.writtenBy
import app.getknit.knit.data.peer.MetPeerRepository
import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.data.presencekey.PresenceKeyRepository
import app.getknit.knit.data.ratchet.HeldReceiptRepository
import app.getknit.knit.data.ratchet.HeldReceiptStore
import app.getknit.knit.data.ratchet.LoraDirectSeenRepository
import app.getknit.knit.data.reaction.ReactionEntity
import app.getknit.knit.data.receipt.ReadMarkEntity
import app.getknit.knit.data.receipt.ReadMarkRepository
import app.getknit.knit.data.scopeconfig.ScopeConfigRepository
import app.getknit.knit.data.settings.LoraBoard
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.data.spoolledger.RoomSpoolAccountedLedger
import app.getknit.knit.data.spoolledger.RoomSpoolCopyLedger
import app.getknit.knit.data.spoolledger.RoomSpoolUploadLedger
import app.getknit.knit.data.spoolledger.RosterKey
import app.getknit.knit.fieldlog.FieldLog
import app.getknit.knit.fieldlog.FieldRecorder
import app.getknit.knit.identity.Identity
import app.getknit.knit.isValidReactionEmoji
import app.getknit.knit.location.GeoUri
import app.getknit.knit.mesh.bluetooth.FormKeys
import app.getknit.knit.mesh.crypto.AttachmentCrypto
import app.getknit.knit.mesh.crypto.GroupLaneCrypto
import app.getknit.knit.mesh.crypto.GroupLaneSeal
import app.getknit.knit.mesh.crypto.GroupTalkSeal
import app.getknit.knit.mesh.crypto.LinkSignals
import app.getknit.knit.mesh.crypto.LoraDirectSeal
import app.getknit.knit.mesh.crypto.MeshcoreBind
import app.getknit.knit.mesh.crypto.MeshcoreKey
import app.getknit.knit.mesh.crypto.MeshcoreProfilePad
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.PresenceKeyPolicy
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.ReadMask
import app.getknit.knit.mesh.crypto.admittedThumb
import app.getknit.knit.mesh.crypto.b64
import app.getknit.knit.mesh.crypto.b64d
import app.getknit.knit.mesh.crypto.pq.PostQuantumSwitch
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.crypto.ratchet.AnsweredInitWriter
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.LostDatabaseKey
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.SessionTransactor
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.readsCryptoV3
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.crypto.sealBytes
import app.getknit.knit.mesh.crypto.sealedContent
import app.getknit.knit.mesh.inet.LinkHolderProof
import app.getknit.knit.mesh.inet.LinkSignalLanes
import app.getknit.knit.mesh.link.FileIntake
import app.getknit.knit.mesh.link.LinkClaims
import app.getknit.knit.mesh.lora.BoardAddr
import app.getknit.knit.mesh.lora.DirectDm
import app.getknit.knit.mesh.lora.DirectKind
import app.getknit.knit.mesh.lora.LoraBoardHolder
import app.getknit.knit.mesh.lora.LoraBoardMap
import app.getknit.knit.mesh.lora.LoraContactPolicy
import app.getknit.knit.mesh.lora.LoraDirectBudget
import app.getknit.knit.mesh.lora.LoraDirectSink
import app.getknit.knit.mesh.lora.LoraDirectSource
import app.getknit.knit.mesh.lora.LoraSizeHint
import app.getknit.knit.mesh.lora.OpenedDirect
import app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.AppUpdatePayload
import app.getknit.knit.mesh.protocol.BadgeEntry
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.CommonsPost
import app.getknit.knit.mesh.protocol.DeclaredLangs
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.GroupKeyPayload
import app.getknit.knit.mesh.protocol.GroupLaneInvite
import app.getknit.knit.mesh.protocol.GroupLeaveContent
import app.getknit.knit.mesh.protocol.GroupRootPayload
import app.getknit.knit.mesh.protocol.GroupSeed
import app.getknit.knit.mesh.protocol.GroupTalkKeyPayload
import app.getknit.knit.mesh.protocol.LinkSignal
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.PqIdentity
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.PqPrekey
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.PrekeyInfo
import app.getknit.knit.mesh.protocol.PresenceKeyPayload
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.ProfilePayload
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.ReactionContent
import app.getknit.knit.mesh.protocol.ReactionPayload
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.ScopeConfigPayload
import app.getknit.knit.mesh.protocol.StyleKey
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.StyleSpans
import app.getknit.knit.mesh.protocol.TalkSeal
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.mesh.protocol.TransferPayload
import app.getknit.knit.mesh.protocol.TypingContent
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.AccountIssuer
import app.getknit.knit.mesh.spool.AttachmentDeferPolicy
import app.getknit.knit.mesh.spool.CommonsStore
import app.getknit.knit.mesh.spool.DeviceKeyring
import app.getknit.knit.mesh.spool.DmScopeAnchors
import app.getknit.knit.mesh.spool.FreeKeyJournal
import app.getknit.knit.mesh.spool.GroupCastReach
import app.getknit.knit.mesh.spool.GroupRootPolicy
import app.getknit.knit.mesh.spool.GroupRootStore
import app.getknit.knit.mesh.spool.GroupScopeRoots
import app.getknit.knit.mesh.spool.HolderAskBatch
import app.getknit.knit.mesh.spool.HomeJournal
import app.getknit.knit.mesh.spool.HomeRefresher
import app.getknit.knit.mesh.spool.IssuerGroup
import app.getknit.knit.mesh.spool.MoveResult
import app.getknit.knit.mesh.spool.PairScopeRoots
import app.getknit.knit.mesh.spool.PlanPeers
import app.getknit.knit.mesh.spool.PublicSpoolSource
import app.getknit.knit.mesh.spool.ResealMarks
import app.getknit.knit.mesh.spool.Resealed
import app.getknit.knit.mesh.spool.RestoredDmRoots
import app.getknit.knit.mesh.spool.RosterPeer
import app.getknit.knit.mesh.spool.ScopeBlobs
import app.getknit.knit.mesh.spool.ScopeConfigIssuer
import app.getknit.knit.mesh.spool.ScopeConfigPolicy
import app.getknit.knit.mesh.spool.ScopePlacement
import app.getknit.knit.mesh.spool.ScopeRegistry
import app.getknit.knit.mesh.spool.ScopeRoots
import app.getknit.knit.mesh.spool.ScopeSpools
import app.getknit.knit.mesh.spool.ScopeSync
import app.getknit.knit.mesh.spool.SetSessionRoot
import app.getknit.knit.mesh.spool.SpoolCopies
import app.getknit.knit.mesh.spool.SpoolDialer
import app.getknit.knit.mesh.spool.SpoolPqKeys
import app.getknit.knit.mesh.spool.SpoolStatus
import app.getknit.knit.mesh.spool.SpoolTickets
import app.getknit.knit.mesh.spool.SubscriptionPlan
import app.getknit.knit.mesh.spool.ThreadActivity
import app.getknit.knit.mesh.spool.ThreadHead
import app.getknit.knit.mesh.spool.TicketIssuer
import app.getknit.knit.mesh.spool.TicketKeyJournal
import app.getknit.knit.mesh.spool.TicketRefresher
import app.getknit.knit.mesh.spool.TurnIssue
import app.getknit.knit.mesh.spool.fieldSample
import app.getknit.knit.mesh.spool.hex
import app.getknit.knit.moderation.ImageScreeningService
import app.getknit.knit.moderation.ScopedTextModerator
import app.getknit.knit.normalizeSingleLine
import app.getknit.knit.notifications.Notifier
import app.getknit.knit.presence.OpenToChatPolicy
import app.getknit.knit.presence.OpenToChatWatch
import app.getknit.knit.transfer.TransferNotice
import app.getknit.knit.transfer.TransferSignals
import app.getknit.knit.update.UpdateRequest
import app.getknit.knit.update.UpdateSignals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** What one inline ack costs inside a DM's ciphertext (a 22-char frame id plus its CBOR header), ADR 054. */
internal const val INLINE_ACK_BYTES = 23

/** Most receipts one reply carries inline (ADR 054) — beyond this the standalone coalesced tick is the cheaper form. */
internal const val MAX_INLINE_ACKS = 4

/**
 * Most owed reads one outbound DM's signed copy carries as extra inline acks (ADR 2026-11.z6jw): the coalesced DM tick's
 * figure. The compact copy never carries them, so no LoRa byte budget applies.
 */
internal const val MAX_READ_RIDERS = DmAckCoalescer.MAX_LORA_TICK_ACKS

/**
 * The plaintext one compact LoRa DM carries at the MTU-255 floor on a Meshtastic board (ADR 2026-10.x9fa and its PKI
 * amendment): the plane's own compact-DM cap (`LoraDirectPolicy.payloadCap` — the firmware's PKI size check, 219 B, under
 * the `want_ack` write's 226 B) less the 51 bytes of header and GCM tag around the content — 168 B. Meshtastic's
 * [LoraDirectBudget] (ADR 2026-11.gsqu, Stage 1a.4): a compact copy is sized by its sink's own `budgetFor`, and this is
 * the figure where there is no sink to ask. One function with the transport's, so the two cannot drift: a copy sized
 * here and refused there is a ✓✓ re-probed every 4 h.
 */
internal val LORA_DIRECT_PLAINTEXT_BYTES: Int = LoraDirectBudget.MESHTASTIC.plaintextBytes

/**
 * Most ids one compact ✓✓ carries on a Meshtastic board, riders included (Crypto 5): a v3 `CTL_RECEIPT` holds each as its
 * 16 raw bytes and a one-byte header, and [LORA_DIRECT_PLAINTEXT_BYTES] less the receipt's fixed fields leaves room for
 * nine — ten until the PKC overhead was reserved (ADR 2026-10.x9fa's PKI amendment). Derived from the budget
 * ([LoraDirectBudget.tickAcks]) and pinned by `CoordinationPlaneSizeBudgetTest.aCompactTickAtItsCapIsOnePacketAtTheMtuFloor`
 * (nine fit, ten do not). A coalesced flush past it leaves as several compact ticks; the signed tick keeps
 * `DmAckCoalescer.MAX_LORA_TICK_ACKS`.
 */
internal val LORA_DIRECT_TICK_ACKS: Int = LoraDirectBudget.MESHTASTIC.tickAcks

/**
 * A compact copy of a DM's content ([compactCopyOf]): its [plaintext], and the ids among the LoRa-held receipts it
 * carried inline that it shed to fit ([giveBack]) — owed back to the coalescer, so a standalone compact ✓✓ still takes
 * them to a peer who hears only the board (ADR 2026-11.gsqu, Stage 1a.4).
 */
internal class CompactCopy(
    val plaintext: ByteArray,
    val giveBack: List<String> = emptyList(),
)

/**
 * [content] in the v3 compact layout within [budgetBytes] — its picture's thumb shed first when that is what it takes,
 * then its inline acks too (Crypto 4: they are idempotent and ride the signed copy) — or null when the layout has no
 * canonical form for it. Still too long, it goes at its smallest, and the plane counts it `loraDirectTooLong` against
 * its own cap. A shed copy names the ids of [loraHeld] — the receipts the coalescer gave this DM to carry — that it
 * dropped, for [CompactCopy.giveBack].
 */
internal fun compactCopyOf(
    content: MessageContent,
    budgetBytes: Int,
    loraHeld: List<String> = emptyList(),
): CompactCopy? {
    val whole = MessageContentV2.encodeOrNull(content) ?: return null
    if (whole.size <= budgetBytes || content.ctl != null) return CompactCopy(whole)
    // A picture's thumb goes first, and alone when that is enough (ADR 2026-11.sv25): a placeholder never costs an ack, a
    // packet or a copy that fits without it, and it rides the signed copy, whose delivery back-fills it.
    val thumbless =
        if (content.thumb == null) {
            whole
        } else {
            MessageContentV2.encodeOrNull(content.copy(thumb = null)) ?: return null
        }
    if (thumbless.size <= budgetBytes) return CompactCopy(thumbless)
    val acks = content.acks
    if (acks.isNullOrEmpty()) return CompactCopy(thumbless)
    // The read mask indexes the acks, so it goes with them.
    val shed = MessageContentV2.encodeOrNull(content.copy(thumb = null, acks = null, rm = null)) ?: return null
    return CompactCopy(shed, acks.filter { it in loraHeld })
}

/**
 * How far under a compact DM's plaintext budget the composer's DM body budget sits ([LoraSizeHint.DM_BODY_BYTES], 160 of
 * Meshtastic's 168): the v3 layout's field headers and a few bytes' margin. The inline-ack room is cut from the
 * recipient's own budget by it.
 */
private val DM_BODY_MARGIN_BYTES: Int = LORA_DIRECT_PLAINTEXT_BYTES - LoraSizeHint.DM_BODY_BYTES

/**
 * How old a DM of ours may be and still ride LoRa compact (Crypto 6): an hour inside the receiver's window
 * ([LoraDirectSeal.WINDOW_MS], custody's 24 h), so a resend or a re-probe never airs a packet the far phone refuses as
 * stale after its board acked it.
 */
internal val LORA_DIRECT_SEND_WINDOW_MS: Long = LoraDirectSeal.WINDOW_MS - 60 * 60_000L

/**
 * Orchestrates the mesh: owns the [MeshTransport] and [MeshRouter], handles delivery of new frames
 * (persist chat, ack delivery, cache profiles/avatars, mark receipts), broadcasts this device's
 * profile, and exposes the send/start API used by the foreground service and UI. A process singleton
 * (provided by Koin) so the bound service and the UI share one instance.
 *
 * The central mesh orchestrator: many small frame handlers, and many collaborators injected by design.
 */
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
class MeshManager(
    private val transport: MeshTransport,
    private val messages: MessageRepository,
    // Who has acked each message. Owns the delivery write (tick + per-acker row in one transaction), so
    // the inbound receipt paths go through it rather than straight to [messages].
    private val receipts: MessageReceiptRepository,
    private val groups: GroupRepository,
    private val reactions: ReactionRepository,
    // This phone's pinned messages (ADR 2026-10.2r7e): only swept here, at startup, beside the reactions. Required, not
    // defaulted: a rig that forgets it should fail to compile.
    private val pins: PinRepository,
    private val peers: PeerRepository,
    // The phones this one has met — the lifetime union of the nearby set, fed by [watchMetPeers] for the
    // Your mesh screen. Required, not defaulted: a rig that forgets it should fail to compile.
    private val metPeers: MetPeerRepository,
    private val identity: Identity,
    private val settings: SettingsStore,
    private val blobs: BlobRepository,
    private val imageScreening: ImageScreeningService,
    private val blobStore: MeshBlobStore,
    // The prefixes of attachments a link drop cut off (work item #116, ADR 2026-10.wtyc), shared with both radios:
    // [blobExchange] asks with their length. Purged at every [start] beside the blobtx copies, so no plaintext
    // outlives a session. Required, not defaulted: a rig that forgets it should fail to compile.
    private val partials: PartialBlobs,
    private val forwardStore: ForwardStore,
    private val notifier: Notifier,
    private val textModeration: ScopedTextModerator,
    private val messageCrypto: MessageCrypto,
    private val ratchet: RatchetSessions,
    private val groupRatchet: GroupRatchetSessions,
    // The spool plane's shared group roots (docs/SPOOL_PROTOCOL.md §3.2). NOT gated on the Internet plane
    // being wired: a device with it switched off still adopts and re-gossips roots, which is what carries
    // one across a plane-off member sitting between two plane-on ones. Only minting checks the switch.
    private val groupRoots: GroupRootStore,
    private val scope: CoroutineScope,
    private val metrics: MeshMetrics,
    // What this phone does for other people's messages, credited at the two hand-off points below (the
    // router's relay fan-out and the custody re-serve) and flushed on the metrics tick + [stop].
    private val ledger: ContributionLedger,
    db: KnitDatabase,
    // Opens WebSocket sessions to spools for [scopeSync]. Null (the default) means the app is built
    // without the Internet plane at all — which is what every unit test wants, and what keeps the mesh
    // seam free of any transitive knowledge of it. A plain parameter: only the [scopeSync] initializer reads it.
    spoolDialer: SpoolDialer? = null,
    // Who holds each carried frame, and what each proven peer was released and did not keep (the custody-carry-policy
    // contract's §3 and §6): the process's one instance, which the forward store reads `spread` from too (di/MeshModule).
    // A fresh one by default, for the rigs that build a manager by hand.
    carryLedger: CarryLedger = CarryLedger(metrics = metrics),
    // The round each carrying plane's custody answers are cut to (the custody-carry-policy contract's §2): the contract's
    // table. Injectable for `mesh/lab` (`LabLimits.custodyPace`).
    custodyPace: CustodyPace = CustodyPace.CONTRACT,
    // Whether the 60 s tick's custody offer backs off while offers draw nothing (§7): always in production. Injectable for
    // `mesh/lab`, whose scenarios about the loop itself tick it on a short real interval.
    custodyReofferBackoff: Boolean = true,
    // One event per *new* validated default network (`InternetGate.routeChanges`): the Internet plane's
    // cue to dial a relay it is backing off from again at once, because a socket the old route swallowed
    // says nothing about this one. The default never fires, which is every test and every build without
    // the plane; production wiring hands in the platform gate's stream.
    private val routeChanges: Flow<Unit> = emptyFlow(),
    // The TURN servers this phone would measure (C-7.6-52), each time the Internet plane's set changes: the call graph's
    // `TurnMeasure` follows them (di/CallWiring). The default listens to nothing, as every test and a build with no
    // live calls want.
    onTurnHosts: (List<String>) -> Unit = {},
    // Whether the phone has a validated Internet route this instant (`InternetGate.isOnline`): the Internet
    // plane reads it before every dial, so a relay is never dialled — and never counted as failing — over
    // no route at all. The default always says yes, which is every test and every build without the plane.
    online: () -> Boolean = { true },
    // Whether this phone's current network is metered (`InternetGate.isMetered`): a fast-only blob want asks over a
    // contact's direct link only from an unmetered one (ADR 2026-10.js2p, a5yj). The default says unmetered, which is
    // every test, `mesh/lab` unless a node sets it, and every build without the platform gate.
    blobMetered: () -> Boolean = { false },
    // The commons (docs/SPOOL_PROTOCOL.md §7.4): the joined rooms, their outbox and their members. Null —
    // every test, and a build with no Internet plane — derives no commons scope and refuses a commons send.
    private val commons: CommonsStore? = null,
    // Injectable wall clock so the send path's timestamps (a frame and its stored local copy share one
    // sentAt) are deterministic under test. Defaults to the real clock, so production wiring (the Koin
    // module) is unchanged; mirrors the house convention — ForwardSync(clock = …), AckSync, KeyExchange.
    private val clock: () -> Long = { System.currentTimeMillis() },
    // How long a group tick toward an absent author batches before it escalates into custody
    // ([AckSync.TICK_BATCH_DEBOUNCE_MS]). A policy number, injectable like [clock] so the multi-node JVM
    // harness (`mesh/lab`) can watch a tick cross a relay in milliseconds rather than wait out the field
    // value; production wiring takes the default.
    tickDebounceMs: Long = AckSync.TICK_BATCH_DEBOUNCE_MS,
    // How long a room tick waits for a ride before it is sealed and sent by itself
    // ([AckSync.RIDE_HOLD_MS], ADR 2026-09.y5f3). Injectable for `mesh/lab` exactly like [tickDebounceMs].
    rideHoldMs: Long = AckSync.RIDE_HOLD_MS,
    // How long the ✓✓ for a DM that arrived over the LoRa board batches ([DmAckCoalescer.HOLD_MS], ADR 054).
    // Injectable for `mesh/lab` exactly like [tickDebounceMs].
    dmAckHoldMs: Long = DmAckCoalescer.HOLD_MS,
    // The Internet plane's timed round and attachment re-look ([ScopeSync.TICK_INTERVAL_MS],
    // [ScopeSync.ATTACHMENT_RETRY_MS]) — the waits a calendar-only transition rides, which a jumped clock
    // cannot shorten. Injectable for `mesh/lab` like [tickDebounceMs]; only [scopeSync]'s initializer reads them.
    spoolTickMs: Long = ScopeSync.TICK_INTERVAL_MS,
    spoolAttachmentRetryMs: Long = ScopeSync.ATTACHMENT_RETRY_MS,
    // How long a blob round's first ask has before every other neighbour is asked ([BlobExchange.FIRST_ASK_GRACE_MS],
    // ADR 2026-10.f7gg). Injectable for `mesh/lab`, whose scenarios must not hang an assertion on a wall-clock race.
    firstAskGraceMs: Long = BlobExchange.FIRST_ASK_GRACE_MS,
    // The carrier budget ([CARRIER_BLOB_BUDGET_BYTES]): the bytes held for others, request-only blobs included (#282).
    // Injectable for `mesh/lab`, which fills a small one with a few pictures.
    private val carrierBlobBudgetBytes: Long = CARRIER_BLOB_BUDGET_BYTES,
    // How long a send of ours with nothing else to defer on holds for its proof round
    // ([AttachmentDeferPolicy.PROOF_WAIT_MS], ADR 2026-10.vy27). Injectable for `mesh/lab`, whose wall-clock hold a stall
    // must not outlast.
    proofWaitMs: Long = AttachmentDeferPolicy.PROOF_WAIT_MS,
    // How often the re-offer round runs for the linked neighbours ([NEIGHBOR_REOFFER_INTERVAL_MS]). Injectable for
    // `mesh/lab`, whose scenario that a failing round does not end the loop (#206) must let the real loop run.
    private val reofferIntervalMs: Long = NEIGHBOR_REOFFER_INTERVAL_MS,
    // How many reopened DM ids the router's seen set guards ([SeenSet.REOPENED_MAX], #347). Injectable for `mesh/lab`,
    // whose scenario about a full guard table fills a small one.
    private val reopenedMax: Int = SeenSet.REOPENED_MAX,
    // How many ids the router's seen set keeps ([SeenSet.DEFAULT_MAX_SIZE]). Injectable for `mesh/lab`, whose scenarios
    // about a seen set a busy mesh has turned over (#233) flush a small one rather than four thousand ids.
    private val seenMax: Int = SeenSet.DEFAULT_MAX_SIZE,
    // Whether this build queries neighbours for a blob's holders before it asks (ADR 2026-10.6e5t;
    // `BuildConfig.BLOB_QUERY`, on in every build by default), and how long it waits for their answers.
    // Off, every neighbour gets ADR 2026-10.f7gg's blind round; answering a query is never gated.
    blobHolderQuery: BlobExchange.HolderQuery = BlobExchange.HolderQuery(),
    // Whether the blob exchange carries the pull budget and deadline (ADR 2026-10.2drc). On in every build; `mesh/lab`
    // turns it off to play the iOS port's rules beside ours.
    blobPullBudgets: Boolean = true,
    // What the session's collectors and everything they launch run on. Production takes the default; the
    // `mesh/lab` harness hands in its seeded chaos dispatcher (`LabChaos`), a busy pool on demand.
    private val sessionDispatcher: CoroutineDispatcher = Dispatchers.Default,
    // The per-link meter on broadcast-room posts ([IngressBudget]), handed to the router. A policy object,
    // injectable like [tickDebounceMs] so `mesh/lab` can flood a room past a tiny budget in one scenario;
    // production wiring takes the default and shares [clock].
    private val ingressBudget: IngressBudget = IngressBudget(clock = clock),
    // Puts a post typed in the Meshtastic room on this phone's own board — the LoRa transport's
    // [PublicChannelSink]. A lambda rather than the interface for the reason [MeshPostSink] is a seam in the
    // other direction: the two ends construct each other, so one of them has to be late-bound. The default
    // refuses with NO_BOARD, which is what every test and every board-less build wants.
    private val publicChannel: suspend (body: String) -> PublicPostRefusal? = { PublicPostRefusal.NO_BOARD },
    // The MeshCore room's outbound half (ADR 2026-11.gsqu's Stage 6 amendment): a bound MeshCore board's Public channel,
    // answering with the id our own row takes ([PublicChannelAnswer.Queued.rowId], what the post's receivers key it on).
    // Late-bound for publicChannel's reason; the default refuses with NO_BOARD, as every test and board-less build wants.
    // [consented] is the board name the composer's consent saw (ADR 2026-11.f4d3), which the plane checks against the board's.
    private val meshcorePublicChannel: suspend (body: String, consented: MeshcoreHandle?) -> PublicChannelAnswer = { _, _ ->
        PublicChannelAnswer.Refused(PublicPostRefusal.NO_BOARD)
    },
    // The MeshCore room's posts that the board queued and then gave up without airing ([PublicPostEnd]), by row id: our own
    // row is marked never sent or unconfirmed ([markPublicPostEnded]). A hot flow with no replay, collected from start.
    private val meshcorePostsEnded: Flow<PublicPostEnd> = emptyFlow(),
    // A sealed CTL_TRANSFER landed (transfer/TransferManager.onSignal): direct-transfer signaling, late-bound
    // like publicChannel because the manager sends through this class. The default admits nothing. Not a
    // property: the only reader is [pipeline]'s initializer, which hands it straight to onTransferCtl.
    onTransferSignal: suspend (senderId: String, payload: TransferPayload, sentAt: Long) -> TransferNotice? = { _, _, _ -> null },
    // A sealed CTL_APP_UPDATE landed (update/PeerUpdates.onSignal, ADR 2026-11.29m7), late-bound for onTransferSignal's
    // reason. The default admits nothing: every test, and every build without peer updates.
    onAppUpdateSignal: suspend (senderId: String, payload: AppUpdatePayload, fromOwnLink: Boolean) -> UpdateRequest? =
        { _, _, _ -> null },
    // A sealed CTL_CALL landed (call/CallManager.onSignal; experimental, docs/VOICE_CALLS.md): voice-call signaling,
    // late-bound for onTransferSignal's reason. Called on the inbound path, so the far end must return without
    // waiting on the network or the media. The default ignores it — every test, and every build without calls.
    onCallSignal: suspend (senderId: String, payload: CallPayload, sentAt: Long) -> Unit = { _, _, _ -> },
    // A walkie chunk's plaintext from an accepted contact (a `talk` frame, docs/VOICE_CALLS.md §3.11), late-bound and
    // bound to return at once the same way; viaRelay is whether a spool cast it. The default drops it.
    onCallTalk: suspend (senderId: String, chunk: ByteArray, sentAt: Long, frameBytes: Int, viaRelay: Boolean) -> Unit =
        { _, _, _, _, _ -> },
    // The group walkie's three seams (experimental, the group mesh call, ADR 2026-11.ry36, `GROUP_WALKIE_WIRED`), late-bound
    // and bound to return at once like onCallTalk: every opened `gcall` beacon of a group this phone holds, here or leave,
    // joined or not, with its signed stamp (`GroupCallManager.onBeacon`, true when it gave the joined session a key; a
    // here's key is zeroed once it returns); the key a `gtalk` chunk under a kid opens with and its session, a copy
    // (`GroupCallManager.talkKey`); and an opened chunk's plaintext (`CallManager.onGroupTalk`), viaRelay as for
    // onCallTalk. [groupWalkieWired] gates both frame types before anything reads them. The defaults take nothing: every
    // test, and every build without the group walkie.
    groupWalkieWired: Boolean = false,
    // A HERE's cast flag (ADR 2026-12.f92p): whether the beacon came group-sealed with `c` true, a pairwise HERE's always
    // false (`GroupCallManager.castUnlocked` reads it).
    onGroupBeacon: suspend (senderId: String, groupId: String, beacon: GroupBeacon, stamp: Long, cast: Boolean) -> Boolean =
        { _, _, _, _, _ -> false },
    // Whether this build casts a group call's frames through a spool (`GROUP_CASTS_WIRED`, ADR 2026-12.f92p): where it does,
    // every group-form HERE carries its cast flag `c`, true or false ([beaconPayload]); where it does not, none does, so a
    // release HERE stays byte-identical. False by default, so every rig chooses.
    private val groupCastsWired: Boolean = false,
    // What a HERE's cast flag reads as it is sealed: null, as in the app, reads [castTicketed], this phone's own ticket on
    // a connected spool; a rig with no spool hands its own, to move it between two seals.
    private val hereTicketed: (() -> Boolean)? = null,
    // Whether the call layer holds a talk key from this sender in a session of this group (groupId, senderId): a group's
    // `gtalk` cast it does not is dropped before its signature is checked (ADR 2026-12.f92p, `ScopeSync.groupTalkWanted`).
    // The default wants every chunk.
    groupTalkWanted: (groupId: String, senderId: String) -> Boolean = { _, _ -> true },
    groupTalkKey: (senderId: String, kid: Int) -> SessionKey? = { _, _ -> null },
    // A group call's lane invite (ADR 2026-12.fc65): the key one opens with (`GroupCallManager.laneKey`, a copy) and the
    // opened, validated invite (its `k` zeroed once the hook returns), late-bound and bound to return at once like the
    // seams above. The defaults take nothing.
    groupLaneKey: (senderId: String, kid: Int) -> LaneKeyLookup = { _, _ -> LaneKeyLookup.NotJoined },
    onGroupLaneInvite: suspend (senderId: String, groupId: String, sid: String, kid: Int, invite: GroupLaneInvite) -> Unit =
        { _, _, _, _, _ -> },
    onGroupCallTalk: suspend (senderId: String, kid: Int, chunk: ByteArray, sentAt: Long, frameBytes: Int, viaRelay: Boolean) -> Unit =
        { _, _, _, _, _, _ -> },
    // A member's own signed rejoin of a group committed, [floored] when inside the rejoin-rekey floor (ADR 2026-09.v6fu):
    // the group walkie's cue to hand them its HERE pairwise (`GroupCallManager.onRejoin`, ADR 2026-11.ry36's amendment of
    // 2026-11-27). Late-bound and bound to return at once like the seams above; the default takes nothing.
    onGroupRejoin: (groupId: String, memberId: String, floored: Boolean) -> Unit = { _, _, _ -> },
    // A direct link's OFFER or ANSWER from an accepted contact over a confirmed session (a `link` frame from a spool's sig
    // or its sender's own sealed radio link, `viaRadio`, ADR 2026-10.a5yj, L-2-8), late-bound and bound to return at once
    // the same way. Taken only where [extraCapabilities] carries [Protocol.CAP_INET_LINK]; the default drops it.
    onLinkSignal: (senderId: String, signal: LinkSignal, sentAt: Long, viaRadio: Boolean) -> Unit = { _, _, _, _ -> },
    // Capability bits this build advertises beyond [Protocol.LOCAL_CAPABILITIES] — [Protocol.CAP_CALL] when the call
    // media is wired (di/CallWiring). OR-ed into our own profile; a change republishes it at the next start.
    private val extraCapabilities: Long = 0L,
    // Bits of [Protocol.LOCAL_CAPABILITIES] this build leaves out of its profile: none in the app. The mesh lab models a
    // build from before a bit shipped with it (`LabLimits.blindAdvert` off withholds [Protocol.CAP_BLIND_ADVERT]).
    private val withheldCapabilities: Long = 0L,
    // Whether post-quantum is on (ADR 2026-11.d97g, the pqxdh contract §2): the app's one switch (di/MeshModule), shared
    // with `IdentityKeyStore`. Null — every rig — builds one that stays off whatever the identity holds (a rig's identity
    // is often a relaxed mock); a rig that runs post-quantum hands its own, built over the same withheld bits.
    postQuantum: PostQuantumSwitch? = null,
    // One plaintext, one identity (ADR 2026-10.mptm): handed to the inbound pipeline, which records each sealed
    // attachment's plaintext name and makes a room copy from a sealed one this phone holds. Stateless over [messages]
    // and [blobs], so the default is what every test wants; production hands in the Koin single.
    identities: AttachmentIdentities = AttachmentIdentities(messages, blobs),
    // Judges an inbound reply's quote against the original it names (ADR 2026-10.gpa3): handed to the inbound
    // pipeline, and run over the held backlog once per start. The default labels rebuilt quotes in English, which is
    // what every test wants; production hands in the Koin single, which reads the reader's own strings.
    private val quotes: QuoteVerifier = QuoteVerifier(messages),
    // What a notification says in place of a body it cannot show — handed to the inbound pipeline. English by
    // default, which every test wants; production reads the reader's own strings (`notificationLabels(context)`).
    notificationLabels: () -> NotificationLabels = { NotificationLabels.ENGLISH },
    // The field log (ADR 2026-10.a239): each session's start, stop, power and radio status, and the counters'
    // quarter-hourly movement. Null — every test — keeps none.
    private val fieldLog: FieldLog? = null,
    // The ticket key swap (experimental, docs/VOICE_CALLS.md §2.6, ADR 2026-10.3sk7): the customer keys invites handed
    // this phone and the issuer they are traded with. Both null in a build without Knit Anywhere (release:
    // `di/AnywhereWiring`'s `ANYWHERE_WIRED`), and then nothing ever asks an issuer for anything.
    ticketKeys: TicketKeyJournal? = null,
    ticketIssuer: TicketIssuer? = null,
    // The free half of the swap (docs/VOICE_CALLS.md C-7.6-33 to C-7.6-38): the free issuers, the person's answer to
    // the notice, and the account route. Null with the rest of tickets, so release makes no free account.
    freeKeys: FreeKeyJournal? = null,
    accountIssuer: AccountIssuer? = null,
    // The customer keys' device keys (docs/VOICE_CALLS.md C-7.6-39, ADR 2026-10.wk3m), which sign every request a
    // customer key makes. Null with the rest of tickets, and in every test that signs nothing.
    deviceKeys: DeviceKeyring? = null,
    allowCleartext: Boolean = false,
    // The supporter badge (docs/SUPPORTER_BADGE.md, ADR 2026-10.r99s): the holder's toggle and held badges, read into the
    // sealed profile, and the issuer that signs them. The journal is wired in every build (a release build simply never
    // holds a badge); the refresher runs only where tickets are wired, since earning one takes a customer key.
    private val badgeJournal: BadgeJournal? = null,
    // The sealed profile's MeshCore claim (ADR 2026-11.gsqu, Stage 4): the bound board's key and the sealed-only version a
    // claim change was published under. Wired in every build; null in a test that claims nothing, which reads nothing.
    private val meshcoreClaims: MeshcoreClaimJournal? = null,
    badgeIssuer: BadgeIssuer? = null,
    badgePins: List<PinnedBadgeKey> = emptyList(),
    // This phone's home relay and the public directory it is picked from (ADR 2026-10.8kfx). Null in a test that keeps
    // none; [directory] is null where the build reads no directory (`BuildConfig.SPOOL_DIRECTORY`), and the home then
    // comes from the copy the build ships.
    private val homes: HomeJournal? = null,
    directory: PublicSpoolSource? = null,
    // Who must prove the node id its link HELLO claims (ADR 2026-11.264w): seeded from the stored profiles at each start,
    // fed every stored profile by the pipeline, and read for the displacements the neighbour set cannot show. The DI
    // hands the planes' shared one; a test that runs no link plane gets its own.
    private val linkClaims: LinkClaims = LinkClaims(metrics),
    // Who this phone hands its presence key to (ADR 2026-11.xp6d): the direct contacts, read fresh by the key engine. Null
    // — every rig that wires none — runs no presence-key engine, and a restore sends every reset it sent before.
    private val directContacts: DirectContacts? = null,
    // A monotonic clock that counts deep sleep (`SystemClock.elapsedRealtime`): the presence-key engine's once-a-day floor
    // on a clock-or-mark advance. The default is the JVM's monotonic clock, which every rig wants.
    elapsedRealtime: () -> Long = { System.nanoTime() / NANOS_PER_MS },
    // The wall clock the presence-key engine mints and rotates by: [clock] in production. `mesh/lab` runs one ahead of
    // the node's own clock to stage a clock-ahead mint (B3) without stamping every frame it sends into the future.
    presenceKeyClock: (() -> Long)? = null,
    // Whether this phone mints and sends its own presence keys (`BuildConfig.PRESENCE_KEYS`, ADR 2026-11.xp6d's staging):
    // on in every build, independent of writing tags (`BLIND_ADVERT`). Off, contacts' keys are still received, stored and
    // resolved and a restore's link-owed resets still go. `mesh/lab` models a node with it off.
    sendsPresenceKeys: Boolean = true,
    // Where the presence-key engine's per-decision lines go (each pass's direct-contact count, whom keys were sealed to, a
    // new generation, a leaver sweep, a link-owed reset's step; ids, counts and generations, never bytes or a tag): a debug
    // build's logcat, for device trials (the maintainer, 2026-11-04), and never a release build's, since a dated count
    // that drops, or a dated fresh generation, says when the user removed or blocked someone (ADR 2026-11.xp6d, step 6);
    // `mesh/lab` keeps them as warnings so a failed scenario's report holds them.
    presenceDebugLog: (String) -> Unit = { if (BuildConfig.DEBUG) Log.d(TAG, it) },
    // How long a link-up waits before its presence-key reconcile (the brief: a random 2–20 s, so the ctl does not ride
    // the link's first second). `mesh/lab` shortens it.
    private val presenceLinkUpDelayMs: () -> Long = {
        Random.nextLong(PresenceKeyEngine.LINK_UP_DELAY_MIN_MS, PresenceKeyEngine.LINK_UP_DELAY_MAX_MS + 1)
    },
    // The reader's durable read marks (ADR 2026-11.z6jw): what [readSync] tells authors. Stateless over [db], so the default is
    // what every rig wants; production hands in the Koin single.
    readMarks: ReadMarkRepository = ReadMarkRepository(db.readMarkDao(), db),
    // The held DM ✓✓ (the session-set contract §8, revision 177): persisted so a hold outlives a restart. Over [db].
    heldReceiptStore: HeldReceiptStore = HeldReceiptRepository(db),
    // How long an owed read waits for a ride toward a linked author, and toward an absent one before it doubles
    // ([ReadSync.LINKED_DEADLINE_MS], [ReadSync.ABSENT_BASE_MS]). Injectable for `mesh/lab` like [tickDebounceMs].
    readLinkedDeadlineMs: Long = ReadSync.LINKED_DEADLINE_MS,
    readAbsentBaseMs: Long = ReadSync.ABSENT_BASE_MS,
    // Standalone custodied read frames per rolling 24 h ([ReadSync.DAILY_BUDGET]). Injectable for `mesh/lab`, whose cost
    // scenario sets it under a carrier's tight per-sender slack.
    readBudget: Int = ReadSync.DAILY_BUDGET,
    // How long after a read the quick copy goes to a near author ([ReadSync.QUICK_DELAY_MS]). Injectable for `mesh/lab`,
    // whose scenarios about the other routes set it out of reach.
    readQuickDelayMs: Long = ReadSync.QUICK_DELAY_MS,
    // The ThumbHashes messages carried (ADR 2026-11.sv25), in memory only and keyed by sender and id: what our own picture
    // DMs' re-seals and compact copies read back, and what the pipeline writes for a delivered one. Production hands the
    // Koin single the chat UI reads; a rig gets its own.
    internal val previewThumbs: PreviewThumbs = PreviewThumbs(),
    // The sealed DM ✓✓ ledger (ADR 2026-10.8hn6), handed to the inbound pipeline. In memory, so the default is what
    // production wants; a test seeds it to stage a tick that rode an init of ours.
    dmReAcks: DmReAckLedger = DmReAckLedger(),
    // Option (d)'s coalesced writer of the session set's answered-init record (the session-set contract §3): flushed when
    // the mesh stops, and told by [BlockListWatch] and a removal. Null in a rig that keeps no record.
    private val answeredInits: AnsweredInitWriter? = null,
    // A lost database key's mark (the session-set contract §3, revision 176), which `DatabaseKey`'s wipe writes: read at
    // start, before the transport, to mark option (d)'s record ([markLostKeyIfPending]). Null in a rig that loses no key.
    private val databaseLoss: DatabaseLossMark? = null,
    // Whether a reset of a DM session leaves a line in its thread, a diagnostic handed to the pipeline: debug builds only.
    sessionResetNotices: Boolean = false,
) : MeshController,
    TransferSignals,
    UpdateSignals,
    CallSignals,
    TurnSource,
    MeshPostSink {
    // Per-session scope for the collectors + metrics loop + router; cancelled in stop() so they don't
    // accumulate across start/stop cycles (e.g. a Diagnostics-triggered restart()). Volatile: written on the lifecycle
    // worker ([OffMainMeshController]), read by sends and heals on the main thread and the app scope.
    @Volatile
    private var sessionScope: CoroutineScope? = null

    /**
     * Where the compact LoRa copy of a DM, a DM reaction or a ✓✓ we just sealed for a peer is offered (ADR 2026-10.x9fa) —
     * the plane `LoraDirectRouter` answers for that peer (ADR 2026-11.gsqu, Stage 2: the bound kind's), resolved at call
     * time because the transport and this manager construct each other, and **once** per offer: the budget and the offer
     * read the one sink it answered, so nothing sized for one board goes to another. Null in a build without the plane
     * and in every rig that binds none ([bindLoraDirect]).
     */
    @Volatile
    private var loraDirectSink: suspend (peerId: String) -> LoraDirectSink? = { null }

    /** The pair seal the plane seals and opens compact DMs with; its index is kept off the peer table ([watchLoraPairs]). */
    @Volatile
    private var loraSeal: LoraDirectSeal? = null

    /**
     * Binds the compact-DM seams (ADR 2026-10.x9fa), before [start]: `di/MeshModule` where the build carries the LoRa
     * plane, and the lab for a node with a board. Unbound, nothing is offered compact, the seal's index is never built and
     * our profile never claims [Protocol.CAP_LORA_DIRECT]: a build that cannot read `0x11` must not say it can.
     */
    internal fun bindLoraDirect(
        sink: () -> LoraDirectSink?,
        seal: LoraDirectSeal,
    ) = bindLoraDirect(sinkFor = { _ -> sink() }, seal = seal)

    /**
     * [bindLoraDirect] with a per-peer sink (ADR 2026-11.gsqu, Stage 2): `di/MeshModule` binds `LoraDirectRouter.sinkFor`,
     * which answers the bound board kind's plane. Asked once per offer, with the recipient.
     */
    internal fun bindLoraDirect(
        sinkFor: suspend (peerId: String) -> LoraDirectSink?,
        seal: LoraDirectSeal,
    ) {
        loraDirectSink = sinkFor
        loraSeal = seal
    }

    /**
     * Whether this build reads a compact DM off a MeshCore board ([bindMeshcoreDirect]): one of the four things our sealed
     * profile's `meshcoreKey` needs before it is sent ([ownMeshcoreKey]). A flow, so a bind after [start] is a change the
     * claim watcher sees.
     */
    private val meshcoreDirectBound = MutableStateFlow(false)

    /**
     * Binds the MeshCore compact-DM seam (ADR 2026-11.gsqu, Stage 4), beside [bindLoraDirect]. Our sealed profile names the
     * MeshCore board it drives — which is the claim of the compact DM door on it, there being no capability bit — only on
     * a manager bound here. Nothing binds it in Stage 4: Stage 5 binds it from `di/MeshModule` once the MeshCore child, the
     * teaching and the inbox exist, so a build that cannot open a MeshCore DM never claims one, even when a backup brought
     * `meshcore_board_pubkey` into it. The tests and the lab bind it themselves.
     *
     * **Bind it before [start]** (ADR 2026-11.gsqu, Stage 5b-1). The claim is in the sealed profile's fingerprint, so bound
     * after it every start mints twice: [watchMeshcoreClaim]'s first pass reads the seam unbound and mints an unclaimed
     * version, a full fan-out to every confirmed session, then the bind mints the claim and fans out again. A bind after
     * [start] still works, which is why the seam is a flow; it is logged, so a wiring that does it shows in the field log.
     */
    internal fun bindMeshcoreDirect() {
        if (meshcoreDirectBound.value) return
        if (started) Log.w(TAG, "MeshCore DM seam bound after start: this start mints the sealed profile twice")
        meshcoreDirectBound.value = true
    }

    // Serialises the database re-arm and the user's tap (ADR 2026-10.js2p): see [rewantMissingBlobsLocked].
    private val rewantLock = Mutex()

    /**
     * Test seam: runs inside a re-arm between its reads and its wants, under [rewantLock] — where `mesh/lab` parks one
     * to race the user's tap against it (`LargeAttachmentLabTest`). Null in production.
     */
    @Volatile
    internal var beforeRewantApplies: (suspend () -> Unit)? = null

    /**
     * Test seam: runs inside a re-arm between custody's reads and the rows' read, under [rewantLock] — where `mesh/lab`
     * writes or deletes a row to race the delivery and a sweep against the re-arm's read order (#141's finding 6,
     * `LargeAttachmentLabTest`). Null in production.
     */
    @Volatile
    internal var betweenRewantReads: (suspend () -> Unit)? = null

    /**
     * Test seam: told of each transport frame once the router has handled it ([MeshRouter.onHandled]), by every router
     * this manager builds. `mesh/lab` drains a node behind a composite by it. Null in production.
     */
    @Volatile
    internal var onInboundHandled: ((InboundFrame) -> Unit)? = null

    /** Test seam: told of each custody digest once [ForwardSync.onDigest] has answered it. Null in production. */
    @Volatile
    internal var onDigestAnswered: ((ReceivedDigest) -> Unit)? = null

    // Content-addressed image fetch over the mesh, backed by the encrypted blob store.
    private val blobExchange =
        BlobExchange(
            transport = transport,
            store = blobStore,
            selfId = { identity.nodeId() },
            now = clock,
            // The chat list observes the blobs table for presence, so no per-message path write is needed
            // when an attachment arrives. A pulled blob may also be a (multi-hop) peer's avatar or a group
            // photo, so attribute it back to whoever advertised it, and — for an E2E attachment — screen its
            // decrypted bytes now that both the ciphertext and (from the delivered message) its key are on hand.
            onObtained = { hash, _ -> pipeline.onObtained(hash) },
            partials = partials,
            onSpliceRefused = metrics::onSpliceRefused,
            // A first ask's grace runs on the session (ADR 2026-10.f7gg); stopped, the tick and link-ups step it.
            firstAskGraceMs = firstAskGraceMs,
            holderQuery = blobHolderQuery,
            pullBudgets = blobPullBudgets,
            onEvent = metrics::onBlobEvent,
            timers = { sessionScope },
            addressees = ::addresseesOf,
            // The recipient of a DM photo of ours said, over a live radio or direct link, that it holds the bytes: the
            // proof that keeps the photo off every spool for good (ADR 2026-10.vy27, a5yj). Recorded under the plane the
            // answer crossed, which the exchange took only because it `provesHold`.
            onPeerHolds = { hash, peer, plane -> blobs.recordHolder(hash, peer, plane, clock()) },
            log = { Log.d(TAG, it) },
            metered = blobMetered,
            echoGate = { echoGate(it) },
        )

    /**
     * Whom each conversation naming blob [hash] is addressed to, for a contact's direct link: a blob crosses one when
     * any of them is addressed to both ends (ADR 2026-10.a5yj). Every conversation, never the first row's: a picture
     * forwarded under its sealed identity (ADR 2026-10.mptm) from a group the peer is not in into the pair's DM is the
     * pair's too, and reading one row refused it the link — its proof query, its ask and its file.
     */
    suspend fun blobAddressees(hash: String): List<Set<String>> =
        messages.conversationsOfAttachment(hash).mapNotNull { addresseesOfConversation(it) }

    /**
     * When the newest message naming blob [hash], in a conversation addressed to both this phone and [peerId], reached
     * this phone on our own clock (`MessageDao.attachmentNamedAt`), or null when none says: what a contact's decline is
     * weighed against before a direct link is raised for it (`DirectLinks.raiseBulk`, `docs/DIRECT_LINKS.md` L-2-6).
     */
    suspend fun blobNamedAt(
        hash: String,
        peerId: String,
    ): Long? {
        val me = identity.nodeId()
        return messages
            .attachmentNamedAt(hash, me)
            .filter { row -> addresseesOfConversation(row.conversationId)?.let { me in it && peerId in it } == true }
            .mapNotNull { it.at }
            .maxOrNull()
    }

    /**
     * A contact's direct link to [peerId] was adopted (ADR 2026-10.a5yj): a push answered to an earlier link of theirs may
     * have died with it, so custody answers their next digest in full. The only reset: a link replaced under a peer that
     * stays a neighbour never shows in the neighbour set, and the newcomer pass runs after the link-up's first digests
     * may have been answered, so a reset there pushed what the peer had not kept twice per link-up (#235).
     */
    fun onDirectLinkUp(peerId: String) = forwardSync.linked(setOf(peerId))

    /**
     * Whom the conversations naming blob [hash] are addressed to, every one of them ([BlobExchange.addresseesAcross]): a
     * group's members, a DM's two ends; null when one is a room's or no message we hold names it. A holder serves those
     * ahead of carriers (ADR 2026-10.nsr7). Every conversation, as [blobAddressees] reads them for the link: a picture
     * forwarded under its identity (ADR 2026-10.mptm) from a group into a DM with someone outside it is both's, and the
     * first row alone classed one side carriers by row order.
     */
    private suspend fun addresseesOf(hash: String): Set<String>? =
        BlobExchange.addresseesAcross(messages.conversationsOfAttachment(hash).map { addresseesOfConversation(it) })

    /** Whom [conversation] is addressed to: a group's members, a DM's two ends; null for the room or an unknown group. */
    private suspend fun addresseesOfConversation(conversation: String): Set<String>? =
        when (Conversations.kindFor(conversation)) {
            ConversationKind.GROUP -> groups.find(conversation)?.let { GroupMembersStore.decode(it.members).toSet() }
            ConversationKind.DM -> setOf(conversation, identity.nodeId())
            else -> null
        }

    // Store-and-forward DM custody: carries DMs we originate/relay and re-offers them to neighbors that
    // join later, so a message reaches a recipient that wasn't connected when it was first flooded.
    private val forwardSync =
        ForwardSync(
            transport = transport,
            store = forwardStore,
            clock = clock,
            authenticate = { wire, env -> pipeline.canCarry(wire, env) },
            // Fired once when a chat frame is actually carried: eager-pull its image blob so a custodied image
            // survives to a late joiner (the carrier holds ciphertext it can't read, like the frame itself).
            onCarried = { env, from -> pipeline.onCarriedFrame(env, from) },
            // A carried frame actually sent to a peer that lacked it — the ledger decides whether it counts.
            // A contact's direct link earns nothing: Your mesh credits what this phone's radios carried.
            onServed = { env, to -> if (radioLinked(to)) ledger.onHandedOff(env, setOf(to)) },
            // A sender whose backlog goes to a peer that may not hold their key, and whose profile custody no
            // longer holds: the pin store's copy goes first (ADR 2026-09.g64k), read first so its round is charged for it.
            keyFor = { senderId -> keyExchange.keyFor(senderId) },
            sendKey = { key, to -> keyExchange.sendKey(key, to) },
            carry = carryLedger,
            pace = custodyPace,
            metrics = metrics,
            reofferBackoff = custodyReofferBackoff,
            // Counts only: no peer id beside frame ids in a log line.
            onDigestDropped = { Log.w(TAG, "custody digest dropped: the index read failed (${it.message})") },
            onRoundFailed = { roundFailed(MeshRound.CUSTODY, it) },
            // (The carry store grew → the store impl folds the id into StoreDigest, whose version change re-cues.)
        )

    // Demand-driven recovery of a peer's key/profile: a frame dropped for a missing sender key (the
    // NO_SENDER_KEY case in verifyInbound) triggers a signed, point-to-point request that walks hop-by-hop
    // to a holder, which re-serves the peer's cached signed profile so future frames from it verify.
    private val keyExchange =
        KeyExchange(
            transport = transport,
            selfId = { identity.nodeId() },
            signRaw = messageCrypto::signRaw,
            now = clock,
            metrics = metrics,
            // The signed frame each pin came from, so a restart never leaves a carrier unable to prove a key.
            storedProfile = { peers.profileFrame(it) },
            // The profile cap (#234): a stored proof longer than the door would take is never cached or served.
            maxProfileSignedBytes = forwardStore.maxProfileSignedBytes,
            // Post-quantum keys (ADR 2026-11.d97g, the pqxdh contract §5): the switch, the want set re-read each pass, who
            // may be asked, what this phone holds to answer with (our own frame for our own id), and the keep set.
            pqOn = ::pqOn,
            pqWants = ::pqWants,
            pqCapable = ::carriesPq,
            storedPqKeys = ::storedPqKeys,
            acceptsPeer = { nodeId -> pqKeepSet().keeps(nodeId) },
            // A want is asked only of an author whose classical key is pinned: the answer verifies against it.
            pinned = { nodeId -> peers.find(nodeId)?.pubKey != null },
        )

    // The same-identity clone watch (ADR 2026-09.ypcc): a `profile` under our own node id whose stamp this
    // phone never minted lights the "also active on another phone" state in the settings store. Its one
    // side effect is the counter-flood — a fresh stamp so the other phone sees us within a contact — fired
    // once per not-visible → visible edge; `broadcastProfile` bumps the version too, harmlessly (same content).
    private val cloneWatch = CloneWatch(settings, clock) { broadcastProfile() }

    // The contact-card intro driver (docs/CONTACT_CARD.md): turns a peer pinned from an out-of-band card
    // into a confirmed ratchet session by sealing a CTL_PROFILE DM as soon as the peer's prekey is known,
    // re-sending on a floor while unconfirmed, and answering an unconfirmed peer. Its pending/grace peers
    // are what the spool plane derives pair scopes for (spec §3.5). State lives in the settings store.
    private val introSync =
        IntroSync(
            store =
                object : IntroStore {
                    override suspend fun pending(): Map<String, Long> = decodeStamped(settings.pendingIntros.first())

                    override suspend fun grace(): Map<String, Long> = decodeStamped(settings.introGrace.first())

                    override suspend fun requests(): Set<String> = settings.pendingIntroRequests.first()

                    override suspend fun write(
                        pending: Map<String, Long>,
                        grace: Map<String, Long>,
                        requests: Set<String>,
                    ) {
                        settings.setIntroState(encodeStamped(pending), encodeStamped(grace), requests)
                    }
                },
            canSeal = { peerId -> canSealTickTo(peerId) && ratchetPrekeyOf(peers.find(peerId)) != null },
            sendIntro = ::sendIntroTo,
            sessionConfirmed = { peerId -> ratchet.sessionFor(peerId)?.confirmed == true },
            // A profile has pinned (it carries the version and the bits; a card alone carries neither) without
            // CAP_RATCHET: a v1-only peer no intro can reach.
            ratchetless = { peerId ->
                peers.find(peerId)?.let { peer ->
                    (peer.protoVersion != null || peer.capabilities != null) &&
                        (peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L
                } == true
            },
            // The answer gate (ADR 2026-11.sc3w): never a blocked peer; otherwise a peer whose session row we have already
            // sealed on (a race loser's adopted root, which it exports), one whose DM the user accepted (accepted set,
            // commons accepts included, verified, or authored in), or a member of a group the user accepted (a
            // co-member's root-only first contact adopts no seed, so nothing else would answer it). Cheapest read first.
            mayAnswer = { peerId ->
                // One snapshot for both acceptance clauses, built only if the sealed-row clause did not decide.
                var snapshot: AcceptanceSnapshot? = null
                val snapshotOnce: suspend () -> AcceptanceSnapshot = { snapshot ?: acceptance().also { snapshot = it } }
                IntroSync.answerGate(
                    blocked = peerId in settings.blockedNodeIds.first(),
                    sealedBefore = { ratchet.sessionFor(peerId)?.let { !RatchetSessions.neverSealed(it) } == true },
                    // The two reads `AcceptanceSnapshot.acceptsPeer` makes, so the quiet test of a tick, a seed ack or a key
                    // request (ADR 2026-12.ajfq) judges acceptance exactly as this gate does.
                    dmAccepted = { snapshotOnce().isAccepted(peerId) },
                    acceptedGroupMember = { snapshotOnce().isAcceptedGroupMember(peerId) { groups.active() } },
                )
            },
            // A session the peer started with nothing sealed under its current root: its init, still unanswered. A row
            // from before the init was recorded answers with an empty one, which no re-serve can match.
            unansweredResponder = { peerId ->
                ratchet
                    .sessionFor(peerId)
                    ?.takeIf { !it.weAreInitiator && it.sendChainKey == null }
                    ?.let { it.peerInitEphPub ?: ByteArray(0) }
            },
            blocked = { peerId -> peerId in settings.blockedNodeIds.first() },
            // A pair peer named, evicted, lapsed or pinned is a scope-table input landing (ADR 2026-09.dcah).
            // `scopeSync` is declared below; the lambda reads it at call time, like `reopenFrame`.
            onPairsChanged = { scopeSync?.onScopeTableChanged() },
            metrics = metrics,
            clock = clock,
        )

    // Delay-tolerant "delivered" tick for broadcast/group messages. A live-linked author gets today's
    // unicast, non-custodied tick; an absent-but-sealed-capable author's acks batch per author and, after
    // a short debounce, escalate as ONE originated (`relay = true`) ctl frame — flooded, custodied, and
    // spool-eligible, so the tick converges exactly like the message it acks. Legacy (cleartext) ticks and
    // the broadcast room stay unicast-only: flooding a cleartext receipt would re-leak the delivery event
    // ADR 018 sealed away. The lambdas read this manager's fields lazily at call time (the pipeline's
    // originate pattern); flushScope defers to the session scope so debounce wakes die with stop() —
    // retryPending() on the heal heartbeat is the backstop.
    // `internal` for the same reason [dmAcks] is: the JVM tests drive the ride hold directly rather than
    // staging a whole absent-author delivery to get one id into it.
    internal val ackSync =
        AckSync(
            transport = transport,
            selfId = { identity.nodeId() },
            signRaw = messageCrypto::signRaw,
            now = clock,
            metrics = metrics,
            sealTick = { authorId, ackIds -> sealDeliveryTick(authorId, ackIds) },
            canSeal = { authorId -> canSealTickTo(authorId) },
            originateTick = { authorId, ackIds -> originateDeliveryTick(authorId, ackIds) == TickSent.SENT },
            flushScope = { sessionScope },
            debounceMs = tickDebounceMs,
            rideHoldMs = rideHoldMs,
            // Both read [scopeSync], declared below — lazily, at call time, like every other lambda here.
            spoolPresent = { authorId -> isSpoolPresent(authorId) },
            spoolTick = { authorId, ackIds -> spoolDeliveryTick(authorId, ackIds) },
        )

    // The ✓✓ for a DM that arrived over the LoRa board waits here (ADR 054): a burst from one author becomes
    // one sealed tick, and a reply we send meanwhile carries the acks inline (sendChat). The flush is the
    // group escalation's own path — one originated ctl frame, and its compact copies back over the board in one-packet
    // ticks (ADR 2026-10.x9fa, ranked as feedback there) — falling back per id to the cleartext receipt, exactly as
    // AckSync does. heal() is the backstop timer.
    internal val dmAcks =
        DmAckCoalescer(
            now = clock,
            flush = { authorId, ackIds -> flushDmAcks(authorId, ackIds) },
            flushScope = { sessionScope },
            holdMs = dmAckHoldMs,
        )

    // Read receipts, the reader's half: which reads ride the frames sealed toward their author anyway, and the one
    // standalone form for the rest (a custodied answer-only receipt, or the spool push). Its routes read this manager's
    // fields lazily at call time, like [ackSync]'s; its wakes die with the session. `internal` for the JVM tests.
    internal val readSync =
        ReadSync(
            marks = ReadMarkStore.of(readMarks),
            enabled = { settings.readReceiptsEnabled.first() },
            // A live data path that proves the author's id (review round 1, N1): an id is proof-capable here once its pinned
            // profile carries CAP_LINK_PROOF, as every read-capable build's does, and then LinkClaims' R1/R4 admit no unproven
            // link claiming it — so a fork claiming the author's id cannot pull reads onto the linked deadline.
            linked = { authorId -> readLinked(authorId) },
            spoolPresent = { authorId -> isSpoolPresent(authorId) },
            originate = { authorId, ids -> originateReads(authorId, ids) },
            spoolPush = { authorId, ids -> spoolReads(authorId, ids) },
            now = clock,
            // The quick copy's reach (the maintainer's ask, 2026-11-16): best effort, so a link or plane that merely claims
            // the author's id costs one sealed frame it cannot open, and moves no deadline.
            nearby = { authorId -> readNearby(authorId) },
            quick = { authorId, ids -> quickReads(authorId, ids) },
            liveRoot = { authorId -> ratchet.rootTagFor(authorId) },
            wakeScope = { sessionScope },
            metrics = metrics,
            linkedDeadlineMs = readLinkedDeadlineMs,
            absentBaseMs = readAbsentBaseMs,
            budget = readBudget,
            quickDelayMs = readQuickDelayMs,
        )

    // The "someone nearby is open to chat" cue: the join of our own flag, the short-range reachable set, the
    // peer rows carrying the flag, the block list and everyone we've already exchanged messages with,
    // batched and cooled down by OpenToChatPolicy. Started on the session scope in start(); its durable half
    // (who was named when, the last post) lives in settings. The acquainted query needs our node id, which
    // only a suspend call can give, so it hangs off a `flow {}` rather than running in this initializer.
    internal val openToChatWatch =
        OpenToChatWatch(
            ownFlag = settings.openToChat,
            neighborIds = nearbyPeers.map { nearby -> nearby.mapTo(HashSet()) { it.nodeId } },
            openIds = peers.observePeers().map { rows -> rows.filter { it.openToChat }.mapTo(HashSet()) { it.nodeId } },
            blocked = settings.blockedNodeIds,
            acquainted = flow { emitAll(messages.observeAcquaintedPeers(identity.nodeId()).map { it.toHashSet() }) },
            loadState = {
                OpenToChatWatch.Persisted(
                    named = OpenToChatPolicy.decodeNamed(settings.openToChatNamed.first()),
                    lastPostAt = settings.openToChatLastPostAt.first(),
                )
            },
            persist = { settings.setOpenToChatCueState(OpenToChatPolicy.encodeNamed(it.named), it.lastPostAt) },
            post = ::postOpenToChat,
            clear = notifier::clearOpenToChat,
            now = clock,
            log = { Log.d(TAG, it) },
        )

    // The one place mesh code reacts to the block list (ADR 2026-11.nsbf): a block drops the person's face and photo
    // pull, an unblock applies their held profile again. Started on the session scope in start(), diffing against the list
    // it last acted on, so a change made while the mesh was stopped is acted on then; the storage sweep backs up blocks.
    internal val blockListWatch =
        BlockListWatch(
            blocked = settings.blockedNodeIds,
            actedOn = { settings.blockList.actedOn.first() },
            recordActed = { settings.blockList.setActedOn(it) },
            onBlocked = {
                // Each step guarded alone, so one that throws doesn't skip the other; the hook's throw still goes on to the
                // watch, which then leaves the change owed to its retry.
                val hook = runCatchingUnlessCancelled { pipeline.onBlocked(it) }
                // A blocked peer receives nothing held (revision 68).
                runCatchingUnlessCancelled { pipeline.dropReAnswersAtBlock(it) }
                    .onFailure { e -> Log.w(TAG, "dropReAnswersAtBlock failed: ${e.javaClass.simpleName}") }
                hook.getOrThrow()
                // [BlockListWatch]'s hook takes the peer's answered inits from the session set's record (§3).
                answeredInits?.forget(it)
            },
            onUnblocked = {
                pipeline.reapplyHeldProfile(it)
                afterKeptByUser(it)
            },
            onFailure = { Log.w(TAG, "block-list hook failed: ${it.message}") },
        )

    // Bounded in-memory buffer of frames dropped for a missing sender key: parked alongside the key
    // request in verifyInbound and replayed through the deliver path once handleProfile pins the key, so
    // a frame that raced ahead of its sender's profile still lands. The inbound complement of flushPendingFor.
    // One served backlog parks whole: the park's per-sender cap is the custody quota (ADR 2026-09.9xuu).
    private val pendingInbound =
        PendingInbound(now = clock, metrics = metrics, maxPerSender = ForwardRepository.DEFAULT_MAX_PER_SENDER)

    // The group-key sibling: a seed ctl DM that arrived for a group we hold no row for yet (the creator
    // floods the seed before the first frame that carries the roster) is parked before the ratchet commit
    // and replayed by InboundPipeline.reconcileGroup once the group lands. Swept beside pendingInbound.
    private val pendingGroupKeys = PendingGroupKeys(now = clock, metrics = metrics)

    // A peer's reset our one-minute replacement floor refused, held by the pipeline and re-opened by the 60 s tick once
    // the floor ends ([reopenFlooredResets], ADR 2026-11.sfms).
    private val flooredResets = FlooredResets()

    // Receiver-side state for the best-effort "now typing" indicator: which senders are typing in which
    // conversation. Ephemeral and never custodied — a typing cue is fire-and-forget, so nothing is persisted
    // (a live typer re-cues within the TTL). Populated by handleTyping, cleared by deliverChat on a real message.
    private val typingTracker = TypingTracker(scope)

    // Who reached us over the radio mesh through another phone (ADR 2026-10.fw8g) — fed by the pipeline after
    // its signature gate, swept on the metrics tick, read only by the reach tiers. Not a routing input.
    private val relayedPresence = RelayedPresence(selfId = { identity.nodeId() }, clock = clock)

    // Whose own frames crossed the radios to us lately, and through which link (ADR 2026-10.79yb's tenth amendment):
    // the walkie's send path reads it, and nothing else does. Not [relayedPresence], whose linger is for a reader.
    private val talkRadioPaths = TalkRadioPaths(clock = clock)

    // A group call's own radio evidence (ADR 2026-12.f92p): which members' own call frames (`gcall`, `gtalk`) reached this
    // phone over a radio link lately. Never a spool's frame a neighbour passed on, as [talkRadioPaths] can be: a call frame
    // is never stored, so no spool feeds this, and a group session has no reports to catch a path that carries nothing.
    // What a group frame is cast by ([groupCasts]).
    private val callRadioPaths = TalkRadioPaths(clock = clock)

    /**
     * Every accepted frame, once, after `InboundPipeline.verifyInbound`: the indirect-reach tracker reads it, and so
     * does the name-clash fade's `lastSeenAt` (ADR 2026-10.k8ge), which only buffers here — the metrics tick writes
     * it. Runs ahead of the relay, so nothing in it may throw or wait on the database.
     */
    private suspend fun noteVerified(
        wire: WireEnvelope,
        env: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
    ) {
        relayedPresence.note(wire, env, fromNodeId, kind)
        if (wire.sig.isNotEmpty() &&
            !FrameType.isUnsignedPointToPoint(env.type)
        ) {
            talkRadioPaths.note(env.senderId, fromNodeId, kind, env.sentAt)
            if (env.type == FrameType.GROUP_CALL || env.type == FrameType.GROUP_TALK) {
                callRadioPaths.note(env.senderId, fromNodeId, kind, env.sentAt)
            }
        }
        if (isHeardEvidence(wire, env) && env.senderId != identity.nodeId()) peers.noteSeen(env.senderId, heardAt(env, clock()))
    }

    /**
     * Every conversation's scope config (`CTL_SCOPE_CONFIG`, docs/SPOOL_PROTOCOL.md §5) and the peers that declared
     * one: written by the pipeline's two inbound arms and by [sendScopeConfig], read by the scope table. Declared
     * ahead of [pipeline], which takes it.
     */
    internal val scopeConfigs: ScopeConfigRepository = ScopeConfigRepository(db, clock)

    /** The DMs a compact LoRa copy delivered (ADR 2026-10.x9fa): written by the pipeline, swept with the ratchet's keys. */
    private val loraSeen = LoraDirectSeenRepository(db)

    /**
     * Message edits (ADR 2026-12.awwd): an edit held for an original not here yet, and every edit frame opened, per
     * sender. Written by the pipeline inside each door's commit, read by the replays' gate, swept with the LoRa marks.
     */
    private val pendingEdits = PendingEditRepository(db)
    private val editSeen = EditSeenRepository(db)

    /** The presence keys' rows (ADR 2026-11.xp6d): the engine's own keys, and the peers' the inbound arm stores. */
    private val presenceKeyStore = PresenceKeyRepository(db)

    /**
     * The post-quantum pins and frames (ADR 2026-11.d97g): written by the pipeline's `pqkeys` arm, read by the want set,
     * the key answers and (stage 3) readiness. Declared ahead of [pipeline], which takes it.
     */
    internal val pqKeys = PeerPqRepository(db)

    /** The post-quantum switch every reader here shares ([pqOn]); see the constructor's `postQuantum`. */
    internal val postQuantum: PostQuantumSwitch =
        postQuantum ?: PostQuantumSwitch(buildDefault = false, withheldCapabilities = withheldCapabilities)

    /**
     * Each DM peer's scope anchor (spec C-3.1-6, ADR 2026-11.dgj2, #324): kept from confirmed sessions by
     * [watchScopeAnchors], carried by a backup, armed by [finishRestore] until the peer answers, for at most
     * [DmScopeAnchors.ARM_WINDOW_MS], its reset re-sent meanwhile by [resendRestoreResets].
     */
    private val scopeAnchors = DmScopeAnchors(db.dmScopeAnchorDao(), clock, DmScopeAnchors.ARM_WINDOW_MS)

    // The stored rows themselves, read only by the reconcile pass under [anchorPass] (revision 162: a row is written only
    // where none is stored).
    private val anchorRows = db.dmScopeAnchorDao()

    // What became of the pipeline's ack of each adopted seed, so the ack on a group's accept does not seal the same
    // epoch again ([ackSeedsOnGroupAccept], [SeedAckLedger]). In memory; a restart leaves the pass on its own rule.
    internal val seedAcks = SeedAckLedger()

    // The inbound half of the mesh: verify → custody → dispatch → deliver/ack, plus the store-and-forward
    // carry gate and the avatar/group-photo/attachment screening. MeshManager still OWNS the DTN services
    // above and the outbound origination choke; the pipeline receives the services by reference and reaches
    // origination through the originate/flushPending lambdas (moderation through classifyText). Declared
    // after the services it consumes; the services' authenticate/onCarried/onObtained callbacks read
    // `pipeline` lazily (they never fire during construction — first only in start()'s launches), so the
    // mutual reference is safe.
    // Explicit type: the DTN services above take `pipeline.*` lambdas while `pipeline` takes the services,
    // so the type must be stated to break the inference cycle (the values still resolve — pipeline is a
    // stable field the deferred lambdas read at call time).
    private val pipeline: InboundPipeline =
        InboundPipeline(
            dmReAcks = dmReAcks,
            seedAcks = seedAcks,
            carrierBlobBudgetBytes = carrierBlobBudgetBytes,
            transport = transport,
            messages = messages,
            receipts = receipts,
            groups = groups,
            reactions = reactions,
            peers = peers,
            blobs = blobs,
            imageScreening = imageScreening,
            blobStore = blobStore,
            identities = identities,
            quotes = quotes,
            notificationLabels = notificationLabels,
            db = db,
            identity = identity,
            settings = settings,
            blockList = settings.blockList,
            actingOnBlock = { blockListWatch.actingOnBlock(it) },
            messageCrypto = messageCrypto,
            notifier = notifier,
            metrics = metrics,
            forwardSync = forwardSync,
            maxProfileSignedBytes = forwardStore.maxProfileSignedBytes,
            blobExchange = blobExchange,
            keyExchange = keyExchange,
            ackSync = ackSync,
            pendingInbound = pendingInbound,
            pendingGroupKeys = pendingGroupKeys,
            typingTracker = typingTracker,
            ratchet = ratchet,
            groupRatchet = groupRatchet,
            clock = clock,
            originate = ::originateSigned,
            offerLoraReceipt = ::offerLoraReceipt,
            holdDeclinedTick = { authorId, ackId -> holdDeclinedTicks(authorId, listOf(ackId)) },
            holdWithheldTick = { authorId, ackId -> holdWithheldTick(authorId, ackId) },
            noteHeldOnFault = ::noteHeldOnFault,
            answerAgain = { authorId, ids -> answerSealedAgain(authorId, ids) },
            releaseHeldTicks = { authorId, ids -> releaseHeldTicks(authorId, ids) },
            flushContestedTicks = ::flushContestedTicks,
            dmAcks = dmAcks,
            holdsLive = forwardStore::holdsLiveReceipt,
            custodyReceivedAt = { id -> forwardStore.receivedAt(id, clock()) },
            flushPending = ::flushPendingFor,
            classifyText = ::isTextFlagged,
            resealUnacked = ::resealRecentDmsTo,
            resealSet = ::resealSetDmsTo,
            onSealedTick = { peer, id -> noteSealedTick(peer, id) },
            onResealRun = { peer, lossSessionTag, recordedAt -> scopeSync?.onResealRun(peer, lossSessionTag, recordedAt) ?: true },
            floorEndRefundDue = { peer -> scopeSync?.floorEndRefundDue(peer) ?: false },
            // `router` is rebuilt per session (declared below); the lambda reads the current one.
            reopenFrame = { id, sender -> router.reopen(id, sender) },
            settleReopened = { id, sender -> router.settle(id, sender) },
            redistributeGroupKey = ::redistributeGroupKey,
            flushGroupKeys = ::flushPendingGroupKeysFor,
            replayGroupCustody = ::replayCustodiedGroupFrames,
            replaySeedCustody = ::replayCustodiedSeedDms,
            onInitAnchored = ::replayAnchoredInit,
            flooredResets = flooredResets,
            adoptGroupRoot = ::adoptGroupRoot,
            onGroupRootCtl = ::onGroupRootCtl,
            onProfilePinned = {
                introSync.onProfilePinned(it)
                resetOnRestoredPeersPrekey(it)
            },
            onSelfProfile = { cloneWatch.onSelfProfile(it) },
            onPeerFrameOpened = { senderId, initEph, flagged -> introSync.onPeerFrameOpened(senderId, initEph, flagged) },
            onTransferCtl = onTransferSignal,
            onAppUpdateCtl = onAppUpdateSignal,
            onCallCtl = onCallSignal,
            onCallTalk = { senderId, chunk, sentAt, frameBytes, hop, kind ->
                // An opened chunk is the peer's own bytes over the radio, as good as a signature (C-3.11-6).
                if (hop != null) talkRadioPaths.note(senderId, hop, kind, sentAt)
                // One over the contact's direct link came the speaker's own way, not cast: it counts with the radios'
                // in the listener's report (C-3.11-10), so the speaker never casts beside a link that delivers.
                onCallTalk(senderId, chunk, sentAt, frameBytes, hop == null && kind != TransportKind.DirectLink)
            },
            groupWalkieWired = groupWalkieWired,
            onGroupBeacon = onGroupBeacon,
            onGroupRejoin = onGroupRejoin,
            groupTalkKey = groupTalkKey,
            groupLaneKey = groupLaneKey,
            onGroupLaneInvite = onGroupLaneInvite,
            onGroupFrameTaken = ::laneTaken,
            // A group chunk names no hop off the phone radios, as a `talk` does; it is never cast and never crosses a
            // direct link (LinkPairFilter admits nothing addressed to nobody), so the radios are its only way here.
            onGroupCallTalk = { senderId, kid, chunk, sentAt, frameBytes, hop, kind ->
                onGroupCallTalk(senderId, kid, chunk, sentAt, frameBytes, hop == null && kind != TransportKind.DirectLink)
            },
            linksWired = extraCapabilities and Protocol.CAP_INET_LINK != 0L,
            onLinkSignal = onLinkSignal,
            commonsTitle = { commons?.find(it)?.name },
            noteVerified = ::noteVerified,
            scopeConfigs = scopeConfigs,
            linkClaims = linkClaims,
            loraSeen = loraSeen,
            presenceKeys = presenceKeyStore,
            onProfileCapabilities = ::onProfileCapabilities,
            reads = readSync,
            contactRequests = settings.contactRequests,
            previewThumbs = previewThumbs,
            pqKeys = pqKeys,
            pqOn = ::pqOn,
            pqKeepSet = ::pqKeepSet,
            onPqKeysPinned = { nodeId, _, _ ->
                this.postQuantum.notePinned()
                sessionScope?.launch { runRound({ Log.w(TAG, "after a post-quantum pin: ${it.message}") }) { afterPqPin(nodeId) } }
            },
            resealSince = ::resealSince,
            pendingEdits = pendingEdits,
            editSeen = editSeen,
            sessionResetNotices = sessionResetNotices,
        )

    // Reconstructed per session so its inbound collector + relay jobs live on the session scope and are
    // cancelled by stop() (rather than leaking on the never-cancelled app scope). Declared after `pipeline`
    // so onDeliver targets it. Volatile, as [sessionScope] is: [start] replaces it on the lifecycle worker.
    @Volatile
    private var router = newRouter(scope)

    // The block list as [hearsTagNext] reads it (node ids and tag-blocked ids), null until this session read it.
    private val tagNextBlocked = MutableStateFlow<Set<String>?>(null)

    /**
     * This phone's presence keys and their delivery to linked direct contacts (ADR 2026-11.xp6d): null without a
     * direct-contact source. Its lock is taken outside any transaction and never by the inbound path (its KDoc).
     */
    private val presenceKeys: PresenceKeyEngine? =
        directContacts?.let { contacts ->
            val wall = presenceKeyClock ?: clock
            PresenceKeyEngine(
                store = PresenceKeyEngineStore(presenceKeyStore, settings, clock),
                sendsOwnKeys = sendsPresenceKeys,
                direct = contacts::read,
                // A live link to a proof-capable id is a proven one: an unproven link claiming it is refused or closed
                // (ADR 2026-11.264w, R1–R4). The frame is sealed to the peer's session anyway, so a squatter reads nothing.
                linked = { transport.neighbors.value.filter { linkClaims.isProofCapable(it.nodeId) } },
                pinnedCapabilities = { peers.find(it)?.capabilities },
                rootTagFor = ratchet::rootTagFor,
                sessionConfirmed = { ratchet.sessionFor(it)?.confirmed == true },
                sealKeys = ::sealPresenceKeys,
                sealReset = ::sealLinkReset,
                pendingReset = ::pendingResetOf,
                send = { peer, frame -> router.sendOwn(frame.wire, frame.id, to = peer, live = true) },
                wall = wall,
                elapsed = elapsedRealtime,
                metrics = metrics,
                log = { Log.i(TAG, it) },
                debug = presenceDebugLog,
            )
        }

    /**
     * The §9.5 rounds' holder queries for a DM photo of ours, sent as one frame per peer per window (ADR 2026-10.vy27).
     * On the session, which a stop cancels: the batch survives a cancelled flush and goes out with the next.
     */
    private val holderAsks =
        HolderAskBatch(
            scope = { sessionScope },
            send = { peer, hashes -> blobExchange.confirmHeld(hashes, peer) },
        )

    /**
     * The proof of a DM photo of ours that a contact's direct link carried because no spool would take it (ADR
     * 2026-10.a5yj L-7-7, vy27): the spool plane settled its upload before the link was up and asks no holder query for
     * it, so the link demand's rounds ask instead ([proveStuckOverLinks]), through the same batch.
     */
    private val linkProof =
        LinkHolderProof(
            messages = messages,
            selfId = { identity.nodeId() },
            radioLinked = { transport.radioLinked(it) },
            stuck = { peerId, aHash -> attachmentStuck(peerId, aHash) },
            ask = { aHash, peerId -> holderAsks.ask(aHash, peerId) },
            clock = clock,
        )

    /**
     * §9.5's push-half deferral: an attachment a short-range radio already carried between us and this
     * DM's peer stays off the Internet while that peer is still on the presence plane — and, for
     * [AttachmentDeferPolicy.ACK_GRACE_MS] after a send of ours, one whose ack simply hasn't had time to
     * come back. Wired unconditionally (it is pure and cheap) but only ever consulted by [scopeSync].
     */
    private val attachmentDefer =
        AttachmentDeferPolicy(
            // The short-range set, not the full reach: a LoRa-only sighting can't carry the bytes, so it must
            // not defer a spool upload (H5). [nearbyPeers] is the one definition of that set — a lambda, so
            // reading the property here is safe however late this field is initialized.
            reachable = { nearbyPeers.value.mapTo(mutableSetOf()) { peer -> peer.nodeId } },
            // A contact's direct link is the deferral's other sighting (ADR 2026-10.a5yj): it carries the pair's DM
            // photos and its delivery is proof, so a photo to a recipient only it reaches waits out the ack grace and
            // the proof round instead of going up in the send's own round. A link neighbour is a neighbour no radio
            // holds (a board holds none). Read live, never stamped: it lapses the moment the link idles out or closes.
            // This set feeds the deferral alone — [nearbyPeers], presence, credit and walkie paths never see it.
            directLinked = {
                transport.neighbors.value.mapNotNullTo(mutableSetOf()) { peer ->
                    peer.nodeId.takeUnless(transport::radioLinked)
                }
            },
            // Same line drawn on the evidence: only a hop that crossed a short-range radio proves a data path
            // moved these bytes. A spool one would defer on the plane the push feeds, a LoRa one on a plane
            // that carries no blob at all. Read from whichever end of the DM we are — our send that they
            // acked, or their send that reached us — so a recipient stops re-uploading what BLE just gave it.
            carriedByRadio = { aHash, peerId -> messages.attachmentCarriedByRadio(aHash, identity.nodeId(), peerId) },
            // The grace's subject: for a minute after a send, a missing ack means the receipt is still in
            // flight rather than that the radios failed. Only a message we authored is waiting on one.
            authoredHere = { aHash -> messages.attachmentAuthoredHere(aHash, identity.nodeId()) },
            // The bytes themselves, which never lapse: the recipient's own radio arrival (written below, once the
            // store took them) or its answer to our holder query. A DM photo so proved never goes up (ADR 2026-10.vy27).
            heldByRecipient = { aHash, peerId -> blobs.heldInPair(aHash, identity.nodeId(), peerId) },
            // Asked over a live radio or direct link only, and floored per (hash, peer) by the exchange; the answer lands
            // in the same table through `onPeerHolds`, never in this round. Batched per peer ([holderAsks]).
            askHolder = { aHash, peerId -> holderAsks.ask(aHash, peerId) },
            // The same test `BlobExchange.confirmHeld` sends on — a live link whose peer answers the holder query: a
            // phone radio's, or a contact's direct link's for a hash that link carries (ADR 2026-10.a5yj; a board holds
            // none) — so a pass holds its proof round only when the question really went out. Per hash: a picture
            // forwarded under its sealed identity (ADR 2026-10.mptm) can be named by a conversation the link refuses.
            canAskHolder = { aHash, peerId ->
                transport.neighbors.value.any { it.nodeId == peerId && it.capabilities and Protocol.CAP_BLOB_HAVE != 0L } &&
                    (transport.radioLinked(peerId) || transport.pairView(peerId)?.admitsBlob(aHash) == true)
            },
            custodyTtlMs = ForwardRepository.DEFAULT_TTL_MS,
            clock = clock,
            proofWaitMs = proofWaitMs,
        )

    private val spoolTickets = SpoolTickets(settings, clock)

    // The relays a `ScopeSync` worker runs for, published at each reconcile: a peer's home a config names joins the
    // person's own list here (ADR 2026-10.8kfx).
    private val workerRelays = MutableStateFlow<Set<String>>(emptySet())

    // The relays in use: the active list and every relay a worker runs for, empty while the plane is off.
    private val relaysInUse: Flow<Set<String>> =
        combine(settings.activeSpoolUrls, workerRelays) { active, workers -> if (active.isEmpty()) emptySet() else active + workers }

    /**
     * Fetches each active relay's ticket from the issuer its invite named, before the held one runs low (C-7.6-27,
     * ADR 2026-10.3sk7). Built only with the plane, a key store and an issuer; runs only while the session does, and
     * asks nothing while [SettingsStore.activeSpoolUrls] is empty — the plane off, or every relay parked.
     */
    private val ticketRefresher: TicketRefresher? =
        if (spoolDialer != null && ticketKeys != null && ticketIssuer != null) {
            TicketRefresher(
                keys = ticketKeys,
                tickets = spoolTickets,
                issuer = ticketIssuer,
                urls = relaysInUse,
                online = online,
                routeChanges = routeChanges,
                allowCleartext = allowCleartext,
                clock = clock,
                log = { Log.i(SPOOL_TAG, it) },
                free = freeKeys,
                accounts = accountIssuer,
                devices = deviceKeys,
            )
        } else {
            null
        }

    /**
     * Keeps this phone's home relay (ADR 2026-10.8kfx): settles it at each start, reads the public directory at most
     * daily while a relay is active, and re-derives the scope table when the home moves. Built only with the plane.
     */
    private val homeRefresher: HomeRefresher? =
        if (spoolDialer != null && homes != null) {
            HomeRefresher(
                journal = homes,
                source = directory,
                selfId = { identity.nodeId() },
                planeOn = settings.activeSpoolUrls.map { it.isNotEmpty() },
                online = online,
                routeChanges = routeChanges,
                onHomeChanged = { _, _ ->
                    scopeSync?.onScopeTableChanged()
                    scopeIssuer?.poke()
                },
                clock = clock,
                log = { Log.i(SPOOL_TAG, it) },
            )
        } else {
            null
        }

    /**
     * Asks the issuer of a live customer key for this phone's supporter badge while "Show my supporter badge" is on
     * (docs/SUPPORTER_BADGE.md §5, ADR 2026-10.r99s), on the ticket refresher's session. Built only with a key store, an
     * issuer and the journal: a build without tickets never asks.
     */
    private val badgeRefresher: BadgeRefresher? =
        if (ticketKeys != null && badgeJournal != null && badgeIssuer != null) {
            BadgeRefresher(
                journal = badgeJournal,
                keys = ticketKeys,
                issuer = badgeIssuer,
                selfId = { identity.nodeId() },
                pins = badgePins,
                online = online,
                routeChanges = routeChanges,
                allowCleartext = allowCleartext,
                clock = clock,
                log = { Log.i(SPOOL_TAG, it) },
                devices = deviceKeys,
            )
        } else {
            null
        }

    /**
     * The Internet plane (`docs/SPOOL_PROTOCOL.md`) — a custody-plane sibling of [forwardSync], not a
     * third transport. Null when no dialer is injected (unit tests, and any build that ships without
     * it); off at runtime unless the user opts in and configures a spool, so the default install opens
     * no socket. Inbound frames re-enter through [router] exactly as a radio's would, and outbound
     * frames come from the same custody store the radios re-serve from.
     */
    private val scopeSync: ScopeSync? =
        spoolDialer?.let { dialer ->
            ScopeSync(
                registry =
                    ScopeRegistry(
                        selfId = { identity.nodeId() },
                        roots = {
                            ratchet.exportedRoots().map {
                                ScopeRoots(
                                    it.peerId,
                                    it.pairwiseRoot,
                                    it.prevPairwiseRoot,
                                    it.prevRootExpiresAt,
                                    it.pendingResetInit,
                                    // A set peer's every held session, each its own live scope (the session-set contract §11).
                                    sessions =
                                        it.sessions.map { session ->
                                            SetSessionRoot(session.exportRoot, session.rootTag, session.unitIndex)
                                        },
                                )
                            }
                        },
                        groupRoots = ::groupScopeRoots,
                        pairs = ::pairScopeRoots,
                        // A set peer's thread activity on our clock, for its relay unit's rank (§11, revisions 108, 117).
                        activity = ::threadActivity,
                        commons = { commons?.roots().orEmpty() },
                        restored = ::restoredDmRoots,
                        placement = ::scopePlacement,
                    ),
                dialer = dialer,
                store = forwardStore,
                selfId = { identity.nodeId() },
                urls = ::baseRelays,
                online = online,
                canCarry = pipeline::canCarry,
                commons = commons,
                hasKey = { peers.find(it)?.pubKey != null },
                deliverCommons = { env, post, conversationId, _ -> pipeline.deliverCommons(env, post, conversationId) },
                onCommonsMember = ::onCommonsMember,
                onOwnProfileTombstoned = { republishProfile(force = true) },
                onPresenceChanged = ::onSpoolPresenceChanged,
                blobs = scopeBlobs(),
                // The same hook a radio pull fires, after the same screening ingest (`scopeBlobs().save`), so
                // NSFW screening, the message rows, and the UI all run unchanged for a spool-delivered image
                // (§9.5). A neighbor that asked us for these bytes
                // while we lacked them asks again on its own tick and is served then (ADR 2026-09.4tx5).
                onAttachmentObtained = { hash -> pipeline.onObtained(hash) },
                deferAttachment = attachmentDefer::defer,
                provedAttachment = attachmentDefer::proved,
                holdsForProof = attachmentDefer::holdsForProof,
                sealedAgainCandidate = { env -> pipeline.sealedAgainCandidate(env) },
                seenCopyRoom = ::seenCopyRoom,
                deliver = { wire, env, from ->
                    var untested = false
                    val admitted = router.handleInbound(wire, env, from, onUntested = { untested = true })
                    when {
                        admitted -> ScopeSync.Bridged.ADMITTED
                        untested -> ScopeSync.Bridged.UNTESTED
                        else -> ScopeSync.Bridged.NOT_ADMITTED
                    }
                },
                metrics = metrics,
                clock = clock,
                tickIntervalMs = spoolTickMs,
                attachmentRetryMs = spoolAttachmentRetryMs,
                // Entitlement tickets (experimental, docs/VOICE_CALLS.md §2.6, ADR 2026-10.xkp4), held beside the relay
                // list. Imported by [ticketRefresher] from an invite's issuer, or through the debug bridge.
                tickets = spoolTickets,
                // An upload locked for want of a files ticket asks the refresher now (C-7.6-27 amended). Read late:
                // the refresher is built below this field.
                onUploadWanted = { url -> ticketRefresher?.uploadWanted(url) },
                log = { Log.i(SPOOL_TAG, it) },
                field = fieldLog ?: FieldRecorder.NONE,
                onRelaysChanged = { workerRelays.value = it },
                onTurnHosts = onTurnHosts,
                uploads = RoomSpoolUploadLedger(db),
                accountedLedger = RoomSpoolAccountedLedger(db),
                // A frame whose open failed for want of a seed or a reset's end is kept out of the stored set, so a restart
                // re-pulls it: in the 24–48 h band the spool holds its only copy (ADR 2026-11.p76f).
                openLater = pipeline::mayOpenLater,
                groupCasts = groupCastsWired,
                groupTalkWanted = groupTalkWanted,
                // Our own `pqkeys` for the DM and pair scopes (ADR 2026-11.d97g, the pqxdh contract §5): the one spool
                // wrapper, re-wrapped under [profileLock]. Read late: [spoolPqKeys] is built below this field. Only for a
                // peer whose pinned profile carries the bit, and asked only while post-quantum is on, so an off build
                // reads no peer row for it.
                ownPqKeys = { ttlMs -> spoolPqKeys.current(ttlMs) },
                pqCapable = { peerId -> pqOn() && carriesPq(peerId) },
                // A held re-seal leaves the spool plane once its DM's row is ticked (C-4.4-19): the tick is what a sealed
                // receipt sets, and custody's `onAck` never sees one for a DM.
                ackedAmong = { peerId, ids -> messages.ackedAmong(ids, identity.nodeId(), peerId) },
                // And once its row is gone (revision 7): a DM the person deleted is never pushed.
                existingAmong = { peerId, ids -> messages.presentAmong(ids, identity.nodeId(), peerId) },
                // And once the session's root has moved past the one it was sealed under (read from the ratchet, never the
                // table, which may lag the commit that moved it).
                dmScopeOf = ::currentDmScopeOf,
                // A set peer's held re-seals last while their session is held (relay-reroot rule 3 by session).
                heldRootTags = ratchet::heldRootTags,
                // A set peer's relay unit, for a unit move's re-rank: that peer's export alone, under the same gates.
                unitOf = { peer -> ratchet.exportOf(peer)?.sessions?.associate { it.rootTag to it.unitIndex } },
                // The table's peers' standing for the subscription plan (§11, revisions 117, 119, 121, 132 and 134).
                standing = ::planPeers,
                // The copy count per relay (the session-set contract §11), kept across a restart; never in a backup.
                copyLedger = RoomSpoolCopyLedger(db, refundFloorMs = SpoolCopies.REFUND_FLOOR_MS),
                openedHere = pipeline::openedHere,
                rootGeneration = ratchet::rootGeneration,
                // The hold's restart marks: message ids in the settings DataStore, never in a backup.
                resealMarks =
                    object : ResealMarks {
                        override suspend fun load(): Set<String> = settings.resealMarks()

                        override suspend fun add(ids: Collection<String>) = settings.addResealMarks(ids)

                        override suspend fun remove(ids: Collection<String>) = settings.removeResealMarks(ids)

                        override suspend fun restarted(): Set<String> = settings.resealRestarted()

                        override suspend fun addRestarted(ids: Collection<String>) = settings.addResealRestarted(ids)

                        override suspend fun removeRestarted(ids: Collection<String>) = settings.removeResealRestarted(ids)
                    },
            ).also { sync -> fieldLog?.sampler(SPOOL_FIELD_SAMPLER) { sync.status().map { it.fieldSample() } } }
        }

    /**
     * Issues the scope configs that tell this phone's peers where its conversations live (ADR 2026-10.8kfx). Built only
     * with the plane and a home; issues nothing while the home is `public-1`.
     */
    private val scopeIssuer: ScopeConfigIssuer? =
        if (scopeSync != null && homes != null) {
            ScopeConfigIssuer(
                journal = homes,
                selfId = { identity.nodeId() },
                active = settings.activeSpoolUrls,
                winners = scopeConfigs.observeWinners(),
                peerOwn = scopeConfigs::newestOf,
                groups =
                    groups.observeGroups().map { rows ->
                        rows.filter { !it.left }.map { IssuerGroup(it.groupId, GroupMembersStore.decode(it.members).toSet(), it.createdBy) }
                    },
                rootChanges = ratchet.rootChanges,
                dmPeers = { ratchet.exportedRoots().filter { it.confirmed }.mapTo(HashSet()) { it.peerId } },
                send = ::sendScopeConfig,
                clock = clock,
                log = { Log.i(SPOOL_TAG, it) },
            )
        } else {
            null
        }

    @Volatile
    private var started = false

    // nodeId -> avatar hash we last pushed that neighbour, so an unchanged avatar is not pushed again on every profile
    // edit, re-offer round or reconnect. Kept for the process, across link flaps on purpose ([neighborPass]): a push is
    // never retried from here. A push that does not land is asked for by its receiver's database re-arm, which asks us
    // alone while we are linked, and served once our push's serve memo lapses ([sendAvatarIfNeeded], ADR 2026-11.4ckq).
    private val sentAvatarHashes = ConcurrentHashMap<String, String>()

    /**
     * Profile version last sealed to each peer — the per-(peer, version) dedupe of [broadcastSealedProfile] — or marked
     * sent to it unsealed, because the copy it holds is that version's but for the number ([MeshcoreFanOutRule]), with
     * when the copy it holds was sealed (a spare carries it on). Written only under [sealedFanOutLock].
     */
    private val sentProfileVersions = ConcurrentHashMap<String, SealedRecord>()

    /**
     * What each version [broadcastSealedProfile] sealed this process was sealed for, the newest [MAX_SEALED_ERAS]: how a
     * later audience-only mint tells which sessions already hold its copy (ADR 2026-11.gsqu, Stage 5b-1). In memory, as
     * [sentProfileVersions] is: after a restart neither knows anything, and the first fan-out seals to every session.
     */
    private val sealedEras = ConcurrentHashMap<Long, SealedProfileEra>()

    /** Versions [rememberEra] found two different copies of: never judged against. Under [sealedFanOutLock]. */
    private val ambiguousEras = HashSet<Long>()

    /**
     * Peers sent a sealed profile outside the fan-out ([sendIntroTo]) since the fan-out last sealed them one, each with
     * the token of its newest such send: what they hold is not what [sentProfileVersions] says, so [MeshcoreFanOutRule]
     * never spares them, and the next fan-out owes them a seal whatever the record says. Marked before the intro's seal
     * and cleared only by a fan-out seal that read the same token before it sealed, so an intro racing a fan-out always
     * leaves its mark. Lock-free: the intro answers an init from inside the inbound pipeline, which must never wait on a
     * fan-out that may itself be waiting on the ratchet.
     */
    private val sealedOutsideFanOut = ConcurrentHashMap<String, Long>()

    /** The tokens [sealedOutsideFanOut] holds. */
    private val outsideFanOutTokens = AtomicLong()

    /**
     * Serialises [broadcastSealedProfile] with itself: a session is spared a seal on what it was last sent, so that
     * record must not move between the decision and the mark (a slower fan-out's older seal landing after a newer one's
     * mark would leave a peer holding a copy the record does not name). Outside [profileLock], never inside it; never
     * taken by [sendIntroTo] (see [sealedOutsideFanOut]).
     */
    private val sealedFanOutLock = Mutex()

    /**
     * Serializes every signer of our own profile against every writer of its publish stamp ([broadcastProfile],
     * [republishProfile], [ownProfile]). The frame id keys on the stamp and the bytes are signed from live
     * settings, read one key at a time — so a signing that overlaps an edit reads a mix of before and after
     * (the new stamp with the old version, say): same id, different `signed`. Custody keeps whichever landed
     * first while the flood carried the other, and the two byte-variants never fold at the spool
     * (`rules/mesh.md`, "one frame id, one set of bytes"; the lab's `meetOnTheRelay` caught it on a slow
     * runner). Under the lock a stamp is signed exactly once, by whoever wrote it, and every later caller
     * reads that row.
     */
    private val profileLock = Mutex()

    /**
     * Our `pqkeys` frame as the spool carries it ([SpoolPqKeys], ADR 2026-11.d97g, the pqxdh contract §5): one wrapper of
     * the published frame for every DM and pair scope, kept in `identity.key`, signed as every frame of ours is and under
     * [profileLock], the lock [publishPqKeysIfOwed] records a new frame under, so a wrap never outlives the frame it wraps.
     */
    private val spoolPqKeys =
        SpoolPqKeys(
            on = ::pqOn,
            published = identity::lastPublishedPqKeys,
            stored = identity::pqSpoolWrapper,
            record = identity::recordPqSpoolWrapper,
            signRaw = messageCrypto::signRaw,
            lock = profileLock,
            clock = clock,
        )

    /**
     * Nearby peers — the smoothed [MeshTransport.reachable] set (seen over the coordination plane), not the
     * ≤1 live data-path link, so the UI doesn't blink as the cue-driven transport rotates through ephemeral
     * syncs. Restricted to the **short-range** children
     * ([CompositeMeshTransport.shortRangeReachable]), so *nearby* means a radio saw this peer's own radio;
     * a LoRa sighting is keyed on the frame author and a gateway carries other people's frames, so it says
     * nothing about proximity and belongs in [reachable]. Falls back to the whole set for a non-composite
     * transport (demo/fakes), exactly as the attachment-deferral presence hook does.
     */
    private val nearbyPeers: StateFlow<Set<Peer>>
        get() = (transport as? CompositeMeshTransport)?.shortRangeReachable ?: transport.reachable

    /** Number of nearby peers for the UI status header. */
    override val neighborCount: StateFlow<Int> =
        nearbyPeers
            .map { it.size }
            .stateIn(scope, SharingStarted.Eagerly, 0)

    /** Nearby peers for the contact picker (message someone nearby) — see [nearbyPeers]. */
    override val neighbors: StateFlow<Set<Peer>> get() = nearbyPeers

    /** Every peer reachable over any plane, long-range included — a superset of [neighbors]. */
    override val reachable: StateFlow<Set<Peer>> get() = transport.reachable

    /** Peers heard over the radio mesh through another phone — see [RelayedPresence]. */
    override val heardIndirectly: StateFlow<Map<String, RelayedHeard>> get() = relayedPresence.heard

    /** The short-range planes, so Diagnostics can tag a direct radio apart from a relay path. */
    override val shortRangeKinds: Set<TransportKind> =
        (transport as? CompositeMeshTransport)?.shortRangeKinds ?: setOf(transport.kind)

    /** Radio health for the Diagnostics screen (Healthy vs Degraded — e.g. radios seized by Quick Share). */
    override val transportHealth: StateFlow<TransportHealth> get() = transport.health

    /**
     * Per-radio status for the Diagnostics screen (Bluetooth vs Wi-Fi Aware: health + live-link/nearby counts),
     * so the merged [transportHealth]/[neighbors] can be broken back out by plane. In production the transport is
     * always a [CompositeMeshTransport]; the fallback describes a single non-composite transport (demo/fakes) as
     * one entry.
     */
    override val transportStatuses: StateFlow<List<TransportStatus>> =
        (transport as? CompositeMeshTransport)?.statuses
            ?: combine(transport.neighbors, transport.reachable, transport.health) { linked, nearby, health ->
                listOf(TransportStatus(transport.kind, health, linked.size, nearby.size))
            }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** nodeId → the radios each node is reachable over, so Diagnostics can tag a connected node BLE / NAN. */
    override val peerTransports: StateFlow<Map<String, Set<TransportKind>>> =
        (transport as? CompositeMeshTransport)?.peerTransports
            ?: transport.reachable
                .map { set -> set.associate { it.nodeId to setOf(transport.kind) } }
                .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** nodeId → what protects each live link to it, by plane (ADR 2026-11.8mhs): the Diagnostics chip on a node row. */
    override val linkSecurity: StateFlow<Map<String, Map<TransportKind, LinkSecurity>>> =
        (transport as? CompositeMeshTransport)?.linkSecurityByKind
            ?: transport.linkSecurity
                .map { links -> links.mapValues { (_, security) -> mapOf(transport.kind to security) } }
                .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Whether [presenceKeys] holds an own key now; the key and its generation stay here (ADR 2026-11.xp6d). */
    override val ownPresenceKeyHeld: StateFlow<Boolean> =
        presenceKeys
            ?.ownKey
            ?.map { it != null }
            ?.distinctUntilChanged()
            ?.stateIn(scope, SharingStarted.Eagerly, false)
            ?: MutableStateFlow(false)

    /** conversationId → the set of peers currently shown as "typing" there, for the chat UI. Ephemeral (TTL'd). */
    override val typing: StateFlow<Map<String, Set<String>>> get() = typingTracker.typing

    /** The links' incoming files and how far each has got, sampled while a chat waits on one (#115). */
    override val arrivals: Flow<Map<String, ArrivingFile>> = arrivalTicker(transport::arrivingFiles)

    private val loraReached = MutableStateFlow<Map<String, LoraRadioReached>>(emptyMap())

    /**
     * Our DMs whose recipient's board acked their compact copy (ADR 040's 2026-10-31 amendment). Never persisted and
     * never pruned on a ✓✓ — pruning would need a database read on the plane's outcome collector, and every reader lets
     * `received` win — only bounded ([LoraRadioReached.MAX_HELD]). Sign-out and a restore both end the process, which
     * takes it with them.
     */
    override val loraRadioReached: StateFlow<Map<String, LoraRadioReached>> = loraReached.asStateFlow()

    /**
     * The LoRa plane's word that our DM [frameId] reached its recipient's radio (`LoraMeshTransport.onRadioReached`,
     * wired in `di/MeshModule`); [late] when the ack came after the send ended. Runs on the outcome collector, or on the
     * pacer for an answer held for its send (ADR 2026-11.gsqu's Stage 5c-2b amendment), so it does exactly one lock-free
     * thing: no database read, no launch, nothing that calls the plane back. [peerId] is the recipient the acked send was
     * addressed to; the ride-only ✓✓ release is [onLoraBoardAcked]'s, which the plane calls for this ack too.
     * Stamped on [clock], the wall clock a row's `sentAt` uses; the first ack wins.
     */
    @Suppress("UNUSED_PARAMETER") // peerId: the plane's contract; the release reads its own edge
    internal fun onLoraRadioReached(
        frameId: String,
        peerId: String,
        late: Boolean,
    ) {
        val reach = LoraRadioReached(atMs = clock(), late = late)
        loraReached.update { held -> LoraRadioReached.record(held, frameId, reach) }
    }

    /**
     * The LoRa plane's word that [peerId]'s own board acked one of our compact frames, a DM, a ✓✓ or a reaction alike
     * (`LoraMeshTransport.onBoardAcked`, ADR 2026-10.x9fa's 2026-11-19 amendment): the link is up, perhaps only briefly, so
     * the ✓✓ waiting in [DmAckCoalescer]'s ride-only hold for them go now, as one compact tick. Runs on the plane's
     * coroutines under [onLoraRadioReached]'s contract, so its one launch is onto the session scope (the default
     * dispatcher, never inline); nothing waiting, no launch.
     *
     * When [frameId] is one of our compact ✓✓ ticks, its ack proves the ids it carried landed — even an ack that comes
     * after the plane gave it up and they were held again — so those leave the hold first, and are never released anew
     * on their own tick's ack (security-reviewer: a late ack, honest or forged, would otherwise loop a release without
     * end). What is left still goes.
     */
    internal fun onLoraBoardAcked(
        frameId: String,
        peerId: String,
    ) {
        loraTicks.take(frameId, clock())?.takeIf { it.authorId == peerId }?.let { dmAcks.dropRiding(peerId, it.ids) }
        if (dmAcks.ridingFor(peerId) == 0) return
        sessionScope?.launch {
            val released = dmAcks.releaseRiding(peerId)
            if (released > 0) metrics.onReceiptsRideReleased(released)
        }
    }

    /**
     * The LoRa plane's word that the compact copy of our ✓✓ [frameId] to [peerId] did not land
     * (`LoraMeshTransport.onDirectUndelivered`, ADR 2026-10.x9fa's 2026-11-19 amendment), wired in `di/LoraWiring`: its ids
     * wait in [DmAckCoalescer]'s ride-only hold, to ride the next DM the user writes to [peerId] or go when their board
     * next acks one. Runs on the plane's coroutines under [onLoraRadioReached]'s contract: lock-free map and hold updates
     * only, no database, no launch, nothing that calls the plane back. A frame [offerLoraTicks] never recorded (or one aged
     * out, or reported twice) is ignored, and so is one whose recorded author is not [peerId].
     */
    internal fun onLoraDirectUndelivered(
        frameId: String,
        peerId: String,
    ) {
        val tick = loraTicks.undelivered(frameId, clock()) ?: return
        if (tick.authorId != peerId) return
        dmAcks.holdRiding(peerId, tick.ids, since = tick.at)
        metrics.onReceiptsRideHeld(tick.ids.size)
    }

    /** The ids each compact ✓✓ we offered carries, by its frame id, for [onLoraDirectUndelivered]. */
    private val loraTicks = LoraTickIds()

    // Demo-screenshot only (DemoSeeder.seedRelays): a pinned spool status that [spoolStatus] answers with
    // instead of the live one. Null in every build that is not `-PseedDemo=true`.
    @Volatile
    private var demoSpools: List<SpoolStatus>? = null

    /**
     * Demo-screenshot only: pin a persistent "now typing" indicator for [conversationId] from [senderId],
     * bypassing the [TypingTracker] TTL so a statically-captured demo screenshot reliably catches it. Called
     * by [app.getknit.knit.demo.DemoSeeder]; deliberately off the [MeshController] interface so the production
     * facade stays clean.
     */
    fun seedDemoTyping(
        conversationId: String,
        senderId: String,
    ) = typingTracker.seedPersistent(conversationId, senderId)

    /**
     * Demo-director only: resolve a typing indicator (bubble → message) the instant a scripted message is
     * about to land, so the trailer's "typing…" cue converts into the message rather than lingering. Mirrors
     * [seedDemoTyping]; kept off the [MeshController] interface so the production facade stays clean.
     */
    fun clearDemoTyping(
        conversationId: String,
        senderId: String,
    ) = typingTracker.onMessageFrom(conversationId, senderId)

    // Off the main thread, like [stop] and [restart]: the app reaches all three through [OffMainMeshController]'s worker.
    @WorkerThread
    override fun start() {
        if (started) return
        started = true
        readBeforeInbound()
        startSweepsDone = false
        profileSeedDone = false
        // A custody answer, a credit owed and a re-offer back-off are a session's, and the memo is in memory only (§6).
        forwardSync.resetSession()
        blobStore.clearTransfers() // drop any plaintext transfer temp files left by a previous session
        partials.purge() // and the cut transfers' kept prefixes: a resume lives within one session (#116)
        // Child of the app Job so app-scope cancellation still propagates; SupervisorJob isolates a
        // single collector's failure from the rest of the session. The shared handler logs any uncaught
        // throw in a top-level session collector instead of letting it vanish silently.
        val session =
            CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + sessionDispatcher + meshExceptionHandler)
        sessionScope = session
        // First, before anything that can seal: a seal may declare a loss, and the flow replays nothing.
        session.launch(start = CoroutineStart.UNDISPATCHED) { pipeline.noteDeclaredLosses() }
        // A holder passed over for a photo past its ceiling stays passed over past the session (ADR 2026-11.4ckq).
        partials.onMarked = { hash, holder -> session.launch { blobs.markOverCeiling(hash, holder) } }
        relayedPresence.start()
        startRouter(session)
        // Ahead of the transport: the LoRa plane's first compact DM finds its pair index built or building, and no MeshCore
        // room post can end before its end is listened for.
        watchLoraPlanes(session)
        watchReads(session)
        // The profile half of who must prove a link (ADR 2026-11.264w), read once per start. A plane may admit an unproven
        // claim before it lands; the seed's notifications close that link as a profile gaining the bit would (R4).
        session.launch {
            runRound({ Log.w(TAG, "link claims seed failed: ${it.message}") }) {
                linkClaims.seed(peers.withCapabilities(Protocol.CAP_LINK_PROOF))
            }
        }
        clearOwnPresenceKey()
        transport.start()
        watchNeighbors(session)
        watchFileStreams(session)
        watchFastLinks(session)
        watchReachable(session)
        watchMetPeers(session)
        openToChatWatch.start(session)
        blockListWatch.start(session)
        val seeded = seedOwnProfileCustody(session)
        watchProfileChanges(session, seeded = seeded)
        watchSealedOnlyChanges(session)
        watchIncomingFiles(session)
        watchIncomingDigests(session)
        resumePendingFetches(session)
        pruneForwardStorePeriodically(session)
        reofferToNeighborsPeriodically(session)
        serveCustodyRoundsPeriodically(session)
        logMetricsPeriodically(session)
        fieldLog?.start(session, transportStatuses)
        session.launch { introSync.prime() }
        watchContactAcceptance(session)
        // The session set's seal effects (contract §8, revisions 142 and 143): a seal's own step applies what it fired.
        session.launch { pipeline.applySealedSetEffects() }
        // Replies held from before quotes were checked, or whose check a crash cut short, are judged against the
        // originals this phone holds (ADR 2026-10.gpa3) — after the own-profile seed, so first contact never waits.
        session.launch {
            seeded.join()
            quotes.settleBacklog(identity.nodeId())
        }
        watchPresenceKeys(session, seeded)
        feedPresenceKeys(session)
        startScopeSync(session)
        ticketRefresher?.start(session)
        badgeRefresher?.start(session)
        homeRefresher?.start(session)
        scopeIssuer?.start(session)
        watchRoute(session)
        watchScopeInputs(session)
    }

    /** What the links say of the files streaming over them, handed to the blob exchange. */
    private fun watchFileStreams(session: CoroutineScope) {
        // A link that ended a file's stream frees its parked asks at once (ADR 2026-10.g24x).
        session.launch { transport.fileFeedsChanged.collect { blobExchange.feedsChanged() } }
        // A file streaming in is reported back to its sender, which times its parked asks by it (ADR 2026-10.nsr7).
        session.launch { transport.fileProgress.collect { blobExchange.onFileProgress(it) } }
    }

    /**
     * What the start reads before anything inbound can run. A lost database key's marks (revision 176), then a restore's
     * state-loss marks and option (d)'s restored record (revision 53): no frame of a peer the loss or the restore wiped may
     * enter the set, or open on §7, ahead of its mark. The lost key's go first: they never replace a mark, and the restore
     * narrows the identity file's record to its wiped peers. Then the held ✓✓ (revision 177), before anything inbound can
     * hold or flush one, or the start's pass of what waits on consent.
     */
    private fun readBeforeInbound() {
        runBlocking { runRound({ Log.w(TAG, "lost database key marks failed: ${it.message}") }) { markLostKeyIfPending() } }
        runBlocking { runRound({ Log.w(TAG, "restore marks failed: ${it.message}") }) { markRestoreIfPending() } }
        runBlocking { runRound({ Log.w(TAG, "restore holds failed: ${it.message}") }) { rebuildRestoreHolds() } }
        runBlocking { loadHeld() }
    }

    /**
     * What a root move answers, and read receipts' session (ADR 2026-11.z6jw). A held reaction's session answered (ADR
     * 2026-10.x9fa): its signed copy goes now. The owed reads are re-batched at start, every root move toward an author
     * re-owes what it told under another root and retries a declined batch, and the setting turning off drops what is
     * owed. Each pass is guarded, so a failed one is logged and the next emission runs.
     */
    private fun watchReads(session: CoroutineScope) {
        session.launch {
            ratchet.rootChanges.collect { peer ->
                runRound({ Log.w(TAG, "held reactions failed: ${it.message}") }) { flushHeldReactions(peer) }
                metrics.onHeldRootPass()
            }
        }
        session.launch { runRound({ Log.w(TAG, "read restore failed: ${it.message}") }) { readSync.restore() } }
        session.launch {
            ratchet.rootChanges.collect { peer ->
                runRound({ Log.w(TAG, "read re-owe failed: ${it.message}") }) {
                    readSync.onRootChanged(peer, ratchet.rootTagFor(peer))
                }
            }
        }
        session.launch {
            settings.readReceiptsEnabled.distinctUntilChanged().collect { on ->
                runRound({ Log.w(TAG, "read setting failed: ${it.message}") }) { readSync.onSettingChanged(on) }
            }
        }
        // A blocked author is told nothing more (review round 1, N2): the reads still owed to them are dropped, every
        // blocked id on each emission (an idempotent delete), so a block made while stopped is acted on at start.
        session.launch {
            settings.blockedNodeIds.distinctUntilChanged().collect { blocked ->
                runRound({ Log.w(TAG, "read block drop failed: ${it.message}") }) { blocked.forEach { readSync.onAuthorGone(it) } }
            }
        }
    }

    /**
     * The presence-key engine's session (ADR 2026-11.xp6d): armed once the own-profile seed — which runs a restore's
     * [finishRestore], whose clamp and link-owed resets must land before the first mint — is done, then re-run whenever
     * the direct contacts the stores hold differ from those its last completed pass acted on (`DirectContacts.sets`
     * against [PresenceKeyEngine.lastRead], re-compared when either moves) and on every session root change (a
     * confirmation, an adopted replacement, the answer to our reset). Link-ups and drops reach it from [neighborPass], a
     * profile's capabilities from the pipeline, and the heal basket runs it as the backstop.
     */
    private fun watchPresenceKeys(
        session: CoroutineScope,
        seeded: Job,
    ) {
        val engine = presenceKeys ?: return
        val contacts = directContacts ?: return
        val failed: (Exception) -> Unit = { Log.w(TAG, "presence keys failed: ${it.message}") }
        // Subscribed before the engine arms, so no change lands between its first pass and the collectors (a trigger
        // before [PresenceKeyEngine.start] is a no-op that the first pass covers).
        // The contacts trigger watches the stores, not a deduplicated value (knit-next #285, step 5b): it compares the
        // latest `DirectContacts.sets` value (recomputed on every input emission) with the set the engine's last completed
        // pass acted on (`lastRead`, moved by every trigger's pass, null after one that threw), and kicks while they
        // differ. Both sides re-compare when either moves, so a pass that ends behind the stores (it read a contact
        // removed while it ran), one that failed, and an emission that raced a read each kick again. `observe()` was the
        // trigger once: its dedup compared with its own last emission, so a contact added and removed while one input's
        // query lagged left the fresh pair waiting for a heal. The kick is conflated and a loop of its own runs the pass,
        // so the collector is never busy and one pass after the last change is all a burst costs.
        val contactKicks = Channel<Unit>(Channel.CONFLATED)
        session.launch {
            combine(contacts.sets(), engine.lastRead) { set, read -> set != read }
                .filter { it }
                .collect { contactKicks.trySend(Unit) }
        }
        session.launch { contactKicks.consumeEach { runRound(failed) { engine.reconcile("contacts") } } }
        session.launch { ratchet.rootChanges.collect { runRound(failed) { engine.reconcile("root") } } }
        session.launch {
            seeded.join()
            runRound(failed) { engine.start() }
        }
    }

    /**
     * The Bluetooth plane's resolver reads the direct contacts' presence keys (ADR 2026-11.xp6d's key feed): the store's
     * listing, re-read on every change of the keys or of the direct contacts, goes whole to the transport, which bounds a
     * contact's churn itself. Never logs a key. This phone's own key and the `TAG_NEXT` block list go too
     * ([feedOwnPresenceKey]).
     */
    private fun feedPresenceKeys(session: CoroutineScope) {
        feedOwnPresenceKey(session)
        val contacts = directContacts ?: return
        val failed: (Exception) -> Unit = { Log.w(TAG, "presence key feed failed: ${it.message}") }
        session.launch {
            combine(contacts.observe(), presenceKeyStore.keyChanges()) { direct, _ -> direct }.collect { direct ->
                runRound(failed) {
                    val listed = presenceKeyStore.presenceKeysFor(direct)
                    transport.onPresenceKeys(listed.mapValues { (_, keys) -> keys.map { it.key } })
                }
            }
        }
    }

    /**
     * Before every [transport] start: the own key and the `TAG_NEXT` predicate start the session unread (ADR 2026-11.xp6d,
     * step 5b). The advertiser holds no key from the last session at its bring-up, so a removal or a block made while the
     * mesh was stopped never airs a tag under the key the leaver holds; the engine's first settle hands it the fresh one
     * ([feedOwnPresenceKey]).
     */
    private fun clearOwnPresenceKey() {
        presenceKeys?.beginSession()
        tagNextBlocked.value = null
        transport.onOwnPresenceKey(null)
        transport.onOwnPresenceKeySource { presenceKeys?.ownKey?.value }
        transport.onTagNextRecipients(::hearsTagNext)
        // The advertiser's stale mark (step 5b): one engine pass on the session, which reads the same persisted mark.
        transport.onPresenceKeyPassRequester {
            sessionScope?.launch {
                runRound({ Log.w(TAG, "presence key pass for a stale mark failed: ${it.javaClass.simpleName}") }) {
                    presenceKeys?.reconcile("mark")
                }
            }
        }
    }

    /**
     * The Bluetooth plane's own key and its `TAG_NEXT` predicate's block list (ADR 2026-11.xp6d, step 5b). The key is the
     * engine's published value ([PresenceKeyEngine.ownKey]), never a Room read: it changes only with the current
     * generation, and is null until the session's first settle. The block list (node ids, and the ids whose pinned device
     * tag is blocked) is kept in memory for [hearsTagNext], which the transport calls at each send from its own worker;
     * the tag half is a `peers` query keyed on the blocked tags (re-keyed when they change, re-run on a `peers` write), so
     * a peer pinned later under a blocked tag is refused from then on. A failed own-key round costs that value alone; a
     * block-list input that fails leaves the list unread, so no one is sent `TAG_NEXT` until the next session. Never logs
     * a key.
     */
    @OptIn(ExperimentalCoroutinesApi::class) // flatMapLatest: the device-tag query re-keyed on each change of the blocked tags
    private fun feedOwnPresenceKey(session: CoroutineScope) {
        presenceKeys?.let { engine ->
            session.launch {
                engine.ownKey.collect { key ->
                    runRound({ Log.w(TAG, "own presence key feed failed: ${it.message}") }) { transport.onOwnPresenceKey(key) }
                }
            }
        }
        session.launch {
            // The ids pinned under a blocked device tag, by a query keyed on those tags alone: re-run on a `peers` write,
            // so a peer pinned later under a blocked tag is refused, and re-keyed when the blocked tags change.
            val tagged = settings.blockedDeviceTags.distinctUntilChanged().flatMapLatest { peers.observeNodeIdsWithDeviceTags(it) }
            combine(settings.blockedNodeIds, tagged) { ids, byTag -> ids + byTag }
                .catch {
                    // An input that fails ends the list: no TAG_NEXT to anyone until the next session reads it again.
                    Log.w(TAG, "tag-next block list failed: ${it.message}")
                    tagNextBlocked.value = null
                }.collect { tagNextBlocked.value = it }
        }
    }

    /**
     * Whether [nodeId] may be sent this phone's next advert tag (`TAG_NEXT`, ADR 2026-11.xp6d, step 5b's W5): neither
     * blocked nor among those who left the own key's audience while a kept generation was live
     * ([PresenceKeyPolicy.hearsTagNext]). In-memory reads only, safe from the transport's worker; false until this session
     * has read the block list and the engine's first pass has run. With no key engine (a rig with no direct-contact
     * source) no one has departed.
     */
    internal fun hearsTagNext(nodeId: String): Boolean {
        val engine = presenceKeys
        val departed = if (engine == null) emptySet() else engine.departed.value
        return PresenceKeyPolicy.hearsTagNext(nodeId, tagNextBlocked.value, departed)
    }

    /**
     * A Wi-Fi Aware link coming up steps the fast-only blob wants at once (ADR 2026-10.js2p): to a neighbour already
     * linked over Bluetooth it changes no neighbour set, so neither the link-up hooks nor `BlobExchange.linked` see it,
     * and an ephemeral data path may be gone by the next tick. Only the gained ids; a lost link is the next step's
     * business. Armed only on the composite, the one transport that can tell its planes apart.
     */
    private fun watchFastLinks(session: CoroutineScope) {
        val fast = (transport as? CompositeMeshTransport)?.fastLinked ?: return
        session.launch {
            var before = emptySet<String>()
            fast.collect { now ->
                val gained = now - before
                before = now
                blobExchange.fastLinkUp(gained)
            }
        }
    }

    /**
     * A confirmed, replaced or forgotten DM session is a scope-table input landing (`RatchetSessions.rootChanges`), and so
     * is a set peer's unit moving (`RatchetSessions.unitMoves`):
     * re-derive the table now rather than on the 60 s poll. The other inputs report through their own doors —
     * `IntroSync.onPairsChanged`, the group-root mint and adoption, a commons join, the relay editor. Armed only
     * with a plane to arm (ADR 2026-09.dcah).
     */
    private fun watchScopeInputs(session: CoroutineScope) {
        // Ahead of the plane's gate: the anchors a backup carries are kept whether or not the plane is wired.
        watchScopeAnchors(session)
        val sync = scopeSync ?: return
        session.launch { ratchet.rootChanges.collect { sync.onScopeTableChanged() } }
        // A set peer's relay unit moving with no root change (the session-set contract §11): only that peer's scopes are
        // re-ranked, and only for a peer the table holds, never a re-derivation.
        session.launch { ratchet.unitMoves.collect { sync.onUnitMoved(it) } }
        // Where a scope lives (ADR 2026-10.8kfx): a config won or deferred into eligibility, a node declaring, the
        // directory moving. The home reports through [homeRefresher]'s own hook.
        val homes = homes ?: return
        session.launch {
            merge(scopeConfigs.observeWinners().map { }, scopeConfigs.observeDeclared().map { }, homes.directory.map { })
                .drop(1)
                .collect { sync.onScopeTableChanged() }
        }
    }

    /**
     * Keeps the DM scope anchors a backup carries (ADR 2026-11.dgj2) current: once on start, and again on every root
     * change (a session confirms or moves), block-list change and acceptance change, since who is a contact decides who
     * keeps one ([anchorTargets]) and neither of the last two moves a root. Runs whether or not the Internet plane is
     * wired, so a backup taken with the plane off still carries the anchors a restore with it on needs.
     */
    private fun watchScopeAnchors(session: CoroutineScope) {
        val failed: (Exception) -> Unit = { Log.w(TAG, "scope anchors failed: ${it.message}") }
        session.launch {
            // Each settings projection re-emits on a write to any key: only a change of the set itself is an input here.
            // Each session flow asks for a pass once it is subscribed, so a move landing before the later of the two
            // subscriptions is read by that pass, whichever the merge subscribes last.
            merge(
                ratchet.rootChanges.onSubscription { emit(START_PASS) }.map { },
                // A set peer's anchor follows its first live session (the session-set contract §11, revision 158), which
                // moves with a root change or on its own ([RatchetSessions.anchorMoves]: our own start confirmed beside the
                // peer's live session). Unfiltered: an anchor move needs a session's state to change, so a stranger's unit
                // flips never reach here, and the scope table, which holds no scope with the relays off, is not asked. The
                // heal basket's pass is the backstop for any move neither reports.
                ratchet.anchorMoves.onSubscription { emit(START_PASS) }.map { },
                settings.blockedNodeIds
                    .distinctUntilChanged()
                    .drop(1)
                    .map { },
                settings.acceptedConversations
                    .distinctUntilChanged()
                    .drop(1)
                    .map { },
            )
                // One pass covers every input that landed while the last ran: a burst of unit moves costs one more pass.
                .conflate()
                .collect { runRound(failed) { reconcileScopeAnchors() } }
        }
    }

    /**
     * One pass of [DmScopeAnchors.reconcile]: the confirmed sessions' live roots ([RatchetSessions.ExportedRoots.restoreAnchorRoot]:
     * a set peer's first live session, its row left as stored while our standing holds), kept only for [anchorTargets]; the row of
     * a peer whose session is our own unanswered reset left as it is, since that peer may still be on the root the row
     * names (round-1 finding C3); every blocked peer's row dropped, armed or not (S2). Skipped while a restore is still to
     * finish: every carried row is unarmed then and no session is confirmed, so a pass would delete the very anchors
     * [finishRestore] is about to arm. It runs one at its end. Serialised by [anchorPass]; `internal` for `MeshManagerTest`.
     */
    internal suspend fun reconcileScopeAnchors() =
        anchorPass.withLock {
            if (settings.restorePending.first()) return@withLock
            reconcileScopeAnchorsLocked()
        }

    /**
     * One anchor pass at a time, reads and writes together (round-4 finding 1): a pass is called from the event collector,
     * the heal basket and [finishRestore]'s close, and one whose session read predated a confirmation could otherwise prune
     * after a fresher pass wrote, deleting the new row through `deleteUnarmed`. [dropScopeAnchor] and the restore's `arm`
     * take it too, so no pass that read a contact as a target writes its row back after the removal. Never re-entered.
     */
    private val anchorPass = Mutex()

    /** [reconcileScopeAnchors]' body, under [anchorPass]. */
    private suspend fun reconcileScopeAnchorsLocked() {
        val me = identity.nodeId()
        val exportedAll = ratchet.exportedRoots()
        val exported = exportedAll.filter { it.confirmed }
        // A set peer's row names the first live session in §5's order, and stays as stored while our standing holds
        // (the session-set contract §11, revisions 158 and 161): no root to write, and kept, with a session confirmed or not.
        val confirmed = exported.mapNotNull { roots -> roots.restoreAnchorRoot?.let { DmScopeAnchors.Confirmed(roots.peerId, it) } }
        val standing = exportedAll.filter { it.restoreAnchorRoot == null }.map { it.peerId }
        // Revision 162: a set peer whose row the rule above doesn't write (a standing, or only our own unconfirmed start) gets
        // one when none is stored, unarmed; a stored row is left as it is, and kept.
        val targets = anchorTargets(me)
        val held = exportedAll.filter { it.seedAnchorRoot != null && (it.restoreAnchorRoot == null || !it.confirmed) }
        val stored = anchorRows.all().mapTo(HashSet()) { it.peerId }
        val seeded =
            held.filter { it.peerId !in stored && it.peerId in targets }.map {
                DmScopeAnchors.Confirmed(it.peerId, checkNotNull(it.seedAnchorRoot))
            }
        // A set peer's standing declaration keeps its anchor too (the session-set contract §11, revision 152).
        val pending =
            ratchet.ownPendingResets().mapTo(HashSet()) { it.peerId } + ratchet.ownPendingDeclarations().map { it.peerId } + standing +
                held.map { it.peerId }
        scopeAnchors.reconcile(me, confirmed + seeded, targets, keep = pending, dropped = settings.blockedNodeIds.first())
    }

    /**
     * Who keeps an anchor (round-1 finding S2, ADR 2026-11.dgj2): the [wipedPeers] a person accepted — a DM by the Message
     * Requests rule ([AcceptanceSnapshot]), a group's other members only for a group that rule accepts — never a blocked
     * one. An unaccepted request or a blocked sender may hold a confirmed session with us (#290), and an anchor would give
     * them a restore's subscription and its re-sends for the whole window: the exposure the backup accepted is the
     * person's contacts'. [finishRestore]'s own resets still go to every wiped peer. `internal` for `mesh/lab`'s
     * diagnostics.
     */
    internal suspend fun anchorTargets(me: String): Set<String> {
        val acceptance = AcceptanceSnapshot.of(settings, peers, messages, me)
        val blocked = settings.blockedNodeIds.first()
        return buildSet {
            messages
                .distinctConversations()
                .filterTo(this) { Conversations.kindFor(it) == ConversationKind.DM && acceptance.isAccepted(it) }
            groups.active().filter { acceptance.isAccepted(it.groupId) }.flatMapTo(this) { GroupMembersStore.decode(it.members) }
            remove(me)
            removeAll(blocked)
        }
    }

    /**
     * The scope table's restore input (spec C-3.1-6): each armed anchor joined with our own unanswered flagged reset to its
     * peer ([RatchetSessions.ownPendingResets]), whatever root that reset replaced, so a reset that supersedes the
     * restore's keeps the anchor (design-pass R1), and each other armed anchor of an [anchorTargets] peer on its own, with
     * nothing to post (the session-set contract §11, revision 156). A restore file is hostile input: a failure here costs the restore's
     * scopes for one derivation, never the ScopeSync round that asked. Nothing while a restore is still to finish: the
     * rows then carry the file's own `armedUntil`, and only the restore that is running decides which anchors it uses
     * ([finishRestore]'s `arm`, round-2 finding 3). `internal` for `MeshManagerTest`.
     */
    internal suspend fun restoredDmRoots(): List<RestoredDmRoots> =
        try {
            if (settings.restorePending.first()) return emptyList()
            val pending =
                ratchet.ownPendingResets().mapNotNull { reset ->
                    reset.pendingResetInit?.let {
                        DmScopeAnchors.Pending(reset.peerId, reset.pairwiseRoot, it, reset.prevPairwiseRoot, reset.prevRootExpiresAt)
                    }
                } +
                    // A set peer's restore declaration rides the anchor as a §7 restore reset does (the session-set contract
                    // §11, revisions 152 to 154): the declared session's root and its init, and only the declaration's own
                    // frame, posted once; nothing re-sends it.
                    ratchet.ownPendingDeclarations().map {
                        DmScopeAnchors.Pending(it.peerId, it.exportRoot, it.initEphPub, anchorFrameIds = setOfNotNull(it.frameId))
                    }
            // Revision 156: every armed anchor with nothing of ours pending is listed on its own from the restore itself, so a
            // restorer that can't declare yet (the peer's post-quantum keys past their life) reads the peer's current ones
            // there. The set's rows don't survive a backup, so set peers can't be told apart here; an armed row is the mark.
            // A peer with a pending reset or declaration keeps its entry above, unchanged.
            scopeAnchors.restored(pending, anchorOnlyPeers = anchorTargets(identity.nodeId()))
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            Log.w(TAG, "restore scope anchors unreadable: ${e.message}")
            emptyList()
        }

    /**
     * A restored phone's reset can only reach a peer on the prekey that peer still holds. The backup pinned the one it
     * had then, and a peer that rotated past its retention since (current plus four, weekly) refuses an init against it as
     * `EPOCH_GONE`, which nothing re-sends (design-pass R2, ADR 2026-11.dgj2). So when a profile pins a prekey for a peer
     * whose anchor this restore armed, and our pending reset's prekey is past that retention behind it — or no reset could
     * be sealed at all — a fresh [RatchetSessions.ResetCause.AFTER_WIPE] reset goes ([RatchetSessions.restoreResetOwed]).
     * `resetPlan` re-roots it (an init against a prekey the peer has left), and the anchor carries it
     * ([restoredDmRoots]). A pin that moved less than that owes nothing: the peer still opens the reset we hold (C1).
     *
     * Bounded ([RatchetSessions.restoreReRoot], round-1 finding S1): one re-root per hour since our last reset to the
     * peer and a handful per process ([restoreReRoots]), each refusal counted as
     * [DropReason.RESTORE_RESET_REFUSED]. A peer signing profiles that each pin a new prekey id otherwise bought one
     * flooded reset per profile for the whole window. The heal basket ([resendRestoreResets]) sends one the floor held.
     *
     * The drain hands us every profile the scope still holds, oldest first, so the reset waits [PREKEY_RESET_SETTLE_MS] for
     * the batch to land and is sealed once against the pin it settles on. The wait lives in memory; past a restart the next
     * pin asks again, and the restore's own hold is rebuilt beside it ([rebuildRestoreHolds]).
     */
    private suspend fun resetOnRestoredPeersPrekey(peerId: String) {
        val verdict = restoreReRootFor(peerId, clock())
        if (verdict == RatchetSessions.RestoreReRoot.FLOORED || verdict == RatchetSessions.RestoreReRoot.CAPPED) {
            metrics.onDropped(DropReason.RESTORE_RESET_REFUSED)
        }
        if (verdict != RatchetSessions.RestoreReRoot.SEND) return
        val session = sessionScope ?: return
        prekeyResets.compute(peerId) { _, running ->
            running?.takeIf { it.isActive } ?: session.launch {
                delay(PREKEY_RESET_SETTLE_MS)
                runRound({ Log.w(TAG, "restore reset on a new prekey failed: ${it.message}") }) { sendPrekeyReset(peerId) }
            }
        }
    }

    /**
     * [RatchetSessions.restoreReRoot] for [peerId]'s armed anchor and its pinned prekey, or null when nothing is armed,
     * nothing is pinned, the peer is us or the restore has not finished.
     *
     * Judged at one reading, [now]: the anchor's window and the re-root's floor at once, as [restoreResendCause] judges
     * its own. Read twice, a clock step between them could pair an armed window with an open floor: a forward step past
     * the window clears the floor on the second reading, and a step back of more than a day reads neither armed nor
     * floored. The seal still stamps its own time. Internal so a lab case can hand it a reading from before a step.
     */
    @VisibleForTesting
    internal suspend fun restoreReRootFor(
        peerId: String,
        now: Long,
    ): RatchetSessions.RestoreReRoot? {
        if (peerId == identity.nodeId() || settings.restorePending.first() || !scopeAnchors.isArmed(peerId, now)) return null
        if (restoreWaitsForPq(peerId)) return null
        val pinned = peers.find(peerId)?.prekeyId ?: return null
        return RatchetSessions.restoreReRoot(
            ratchet.sessionFor(peerId),
            pinned,
            now,
            restoreReRoots[peerId] ?: 0,
            readyKemId = readyKemId(peerId),
        )
    }

    /**
     * Whether a restore's reset toward [peerId] waits for our readiness (the pqxdh contract §8, revision 1): post-quantum is
     * on, its pinned profile carries `CAP_PQ`, and we are not ready toward it yet. Its `pqkeys` pin sends it ([afterPqPin]).
     */
    private suspend fun restoreWaitsForPq(peerId: String): Boolean = pqOn() && carriesPq(peerId) && !pqReady(peerId)

    /** [peerId]'s pinned KEM prekey id while we are ready toward it, else null: [RatchetSessions.restoreResetOwed]'s KEM half. */
    private suspend fun readyKemId(peerId: String): Int? = if (pqReady(peerId)) pqKeys.keys(peerId)?.kemId else null

    /** Waits of [resetOnRestoredPeersPrekey], one per peer while it runs. */
    private val prekeyResets = ConcurrentHashMap<String, Job>()

    /**
     * Restore re-roots sent per peer since this process's restore finished ([RatchetSessions.RESTORE_REROOT_CAP]). In
     * memory: a restart starts the count again, so a peer that never answers costs at most the cap per process and one per
     * [RatchetSessions.RESTORE_REROOT_FLOOR_MS] across them (the floor reads the persisted `lastResetSentAt`).
     */
    private val restoreReRoots = ConcurrentHashMap<String, Int>()

    /** [resetOnRestoredPeersPrekey]'s reset, judged again against the pin that settled. */
    private suspend fun sendPrekeyReset(peerId: String) {
        // A fresh reading after the settle delay, never the one the pin's trigger took.
        if (restoreReRootFor(peerId, clock()) != RatchetSessions.RestoreReRoot.SEND) return
        Log.i(TAG, "re-sending the restore reset to $peerId on its new prekey ${peers.find(peerId)?.prekeyId}")
        sendRestoreReRoot(peerId)?.let { Log.i(TAG, "no restore reset to $peerId on its new prekey: $it") }
        // A reset from no session fires no root change: its before and after views both export nothing.
        scopeSync?.onScopeTableChanged()
    }

    /** A restore's re-rooted reset to [peerId], counted toward [restoreReRoots] when sealed; null when it went. */
    private suspend fun sendRestoreReRoot(peerId: String): String? =
        pipeline.sendSessionReset(peerId, identity.nodeId(), clock(), RatchetSessions.ResetCause.AFTER_WIPE).also {
            if (it == null) restoreReRoots.merge(peerId, 1, Int::plus)
        }

    /**
     * Re-sends each restore reset still unanswered into its armed anchor (ADR 2026-11.dgj2), from the heal basket. Our
     * custody keeps the reset a day and a spool two, so a peer off the relay for longer would find nothing in the scope
     * it reads. Due once the last copy is [DmScopeAnchors.RESEND_FLOOR_MS] old ([RatchetSessions.restoreResendDue]), as
     * the marker under the same init ([RatchetSessions.ResetCause.RESEND_OWN]): a fresh frame id and `sentAt` for
     * custody, never a new root, so a peer that adopted an earlier copy and whose answer is on its way keeps that root.
     * A peer whose pinned prekey moved past the reset's retention gets the re-rooted one instead, under
     * [resetOnRestoredPeersPrekey]'s floor and cap. It stops on the answer (no pending reset), the contact's removal or
     * block (no anchor) or the window's end.
     */
    private suspend fun resendRestoreResets() {
        if (settings.restorePending.first()) return
        val me = identity.nodeId()
        var sent = false
        for (reset in ratchet.ownPendingResets()) {
            val peer = reset.peerId
            val cause = restoreResendCause(peer, clock()) ?: continue
            Log.i(TAG, "re-sending the restore reset to $peer ($cause)")
            val declined =
                if (cause == RatchetSessions.ResetCause.AFTER_WIPE) {
                    sendRestoreReRoot(peer)
                } else {
                    pipeline.sendSessionReset(peer, me, clock(), cause)
                }
            if (declined != null) Log.i(TAG, "no restore reset re-sent to $peer: $declined") else sent = true
        }
        // A re-root moves the anchor's reset init; the marker moves nothing the table keys on, but its frame is new.
        if (sent) scopeSync?.onScopeTableChanged()
    }

    /**
     * What [resendRestoreResets] owes [peer]'s armed anchor now: a re-rooted reset when [RatchetSessions.restoreReRoot]
     * allows one, the marker under the same init once the last copy is [DmScopeAnchors.RESEND_FLOOR_MS] old, or nothing —
     * nothing too while a re-root is owed but floored or capped, since the peer cannot open the init the marker carries.
     *
     * Judged at one reading, [now]: the anchor's window, the re-root's floor and the marker's due time all at once. Read
     * twice, a pass under way when the clock steps past the window could find the anchor armed on the first reading and
     * the copy due on the second, and re-send past the window's end (a lab clock jump showed it; a real clock steps too,
     * when the person changes the time or a restore brings a phone whose clock is far off). Internal so a lab case can
     * hand it a reading from before a step.
     */
    @VisibleForTesting
    internal suspend fun restoreResendCause(
        peer: String,
        now: Long,
    ): RatchetSessions.ResetCause? {
        if (!scopeAnchors.isArmed(peer, now) || restoreWaitsForPq(peer)) return null
        val session = ratchet.sessionFor(peer)
        val readyKem = readyKemId(peer)
        val reRoot =
            peers.find(peer)?.prekeyId?.let {
                RatchetSessions.restoreReRoot(session, it, now, restoreReRoots[peer] ?: 0, readyKemId = readyKem)
            }
        return when {
            reRoot == RatchetSessions.RestoreReRoot.SEND -> RatchetSessions.ResetCause.AFTER_WIPE
            reRoot != null && reRoot != RatchetSessions.RestoreReRoot.NOT_OWED -> null
            RatchetSessions.restoreResendDue(session, now, DmScopeAnchors.RESEND_FLOOR_MS) -> RatchetSessions.ResetCause.RESEND_OWN
            else -> null
        }
    }

    /** The relays every scope's own join ([ScopeSpools.base]): the person's own relays and the home. */
    private suspend fun baseRelays(): List<String> {
        val active = settings.activeSpoolUrls.first()
        val homes = homes ?: return active.toList()
        return ScopeSpools.base(active, homes.home.first()).toList()
    }

    /** One derivation's placement inputs (ADR 2026-10.8kfx), or null without a home store: every scope at every relay. */
    private suspend fun scopePlacement(): ScopePlacement? {
        val homes = homes ?: return null
        return ScopePlacement(
            configs = scopeConfigs.winners(),
            declared = scopeConfigs.declared(),
            home = homes.home.first(),
            active = settings.activeSpoolUrls.first(),
            parked = settings.disabledSpoolUrls.first(),
            directory = homes.directory.first(),
        )
    }

    /**
     * Turns a new validated default network into an early re-dial of every relay the plane is backing off
     * from (`ScopeSync.onRouteChanged`). Armed only while a relay is in use, so a phone with the plane off
     * — or every relay parked — registers no connectivity callback for it; the session's cancellation in
     * [stop] is what unregisters it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watchRoute(session: CoroutineScope) {
        val sync = scopeSync ?: return
        session.launch {
            settings.activeSpoolUrls
                .map { it.isNotEmpty() }
                .distinctUntilChanged()
                .flatMapLatest { armed -> if (armed) routeChanges else emptyFlow() }
                .collect { sync.onRouteChanged() }
        }
    }

    @WorkerThread
    override fun stop() {
        if (!started) return
        started = false
        // The answered-init record's pending answers go into `identity.key` before the process may die (§3).
        answeredInits?.flush()
        scopeSync?.stop()
        ticketRefresher?.stop()
        badgeRefresher?.stop()
        homeRefresher?.stop()
        scopeIssuer?.stop()
        transport.stop()
        // Clear this session's pending relays on the app scope (the session is about to die); capture
        // the instance so a fast restart reassigning `router` can't retarget the wrong one. Then tear
        // the session down — stopping the inbound collector, the metrics loop, and the watch* collectors.
        val session = sessionScope
        val sessionRouter = router
        scope.launch { sessionRouter.stop() }
        // The session's last metrics tick may be a minute away; bank what it credited before it dies.
        scope.launch { ledger.flush() }
        scope.launch { flushSeenStamps() }
        scope.launch { runCatchingUnlessCancelled { held.persist() } }
        fieldLog?.let { log -> scope.launch { log.stop() } }
        session?.cancel()
        sessionScope = null
        // A stopped (or paused) mesh hears nothing, so it stops claiming anyone is reachable through it — and,
        // closed, it ignores a frame the cancelled session was still verifying.
        relayedPresence.stop()
        talkRadioPaths.clear()
        callRadioPaths.clear()
    }

    /** A copy the router's dedup took for one already seen, queued for [InboundPipeline.checkSeenCopy]. */
    private class SeenCopy(
        val wire: WireEnvelope,
        val env: RelayEnvelope,
    )

    /**
     * This session's router, started, and beside it the queue for answering a sealed-again DM (the session-set contract
     * §4, revision 66) off the router's dedup path: [SEEN_COPY_QUEUE] copies and one worker, which checks one copy at a
     * time. A copy that finds the queue full is refused, not silently dropped ([queueSeenCopy] reports it): a channel that
     * drops on overflow answers every offer as taken, and the copy would go untested with nothing to say so.
     */
    private fun startRouter(session: CoroutineScope) {
        router = newRouter(session)
        router.start()
        val copies = Channel<SeenCopy>(SEEN_COPY_QUEUE)
        seenCopies = copies
        seenCopyDepth.set(0)
        session
            .launch {
                seenCopiesOwnId = identity.nodeId()
                loadSetPeers()
                copies.consumeEach { c ->
                    // A snapshot that failed to load is tried again at each copy; until it loads, copies queue by shape.
                    if (ratchet.setPeersNow() == null) loadSetPeers()
                    runRound({ Log.w(TAG, "sealed-again check failed: ${it.message}") }) { pipeline.checkSeenCopy(c.wire, c.env) }
                    seenCopyDepth.decrementAndGet()
                    metrics.onSeenCopyChecked()
                }
            }.invokeOnCompletion {
                // Stopped: the queue goes with the worker, so a copy offered after reads as the start window does, never as a
                // full queue's refusal.
                if (seenCopies === copies) seenCopies = null
            }
    }

    /** Loads the set's peers for [queueSeenCopy]'s filter; a failure is logged, and the worker tries again at its next copy. */
    private suspend fun loadSetPeers() {
        runCatchingUnlessCancelled { ratchet.loadSetPeersNow() }
            .onFailure { Log.w(TAG, "set peers for the seen-copy queue failed to load: ${it.javaClass.simpleName}") }
    }

    // How many copies the seen-copy queue holds now: added at a queued copy, taken at a checked one. What the spool reads for
    // the queue's room ([seenCopyRoom]).
    private val seenCopyDepth =
        java.util.concurrent.atomic
            .AtomicInteger()

    /**
     * How many more copies the seen-copy queue takes before it is half full (none once it is). A copy the spool held back
     * untested waits for room, and a round releases at most this many (the session-set contract §4): back-pressure from
     * the queue's own drain.
     */
    private fun seenCopyRoom(): Int = (SEEN_COPY_QUEUE / 2 - seenCopyDepth.get()).coerceAtLeast(0)

    /** This session's queue of seen copies to check, or null while the mesh is stopped. */
    @Volatile
    private var seenCopies: Channel<SeenCopy>? = null

    // This phone's id, cached by the seen-copy worker at its start so [queueSeenCopy] can filter without waiting.
    @Volatile
    private var seenCopiesOwnId: String? = null

    /**
     * The router's dedup hook: a copy that could be a set peer's DM sealed again (a DM-form chat a peer sent us) is queued,
     * never checked on the router's own path. The queue holds [SEEN_COPY_QUEUE] copies and one worker drains it, one check
     * at a time (a signature, then the ratchet's peek and commit). A copy that finds it full is not queued: counted, and
     * false, so the router tells a source that can bring the copy again (the spool holds it back and pulls it once more;
     * the session-set contract §4, "every route reaches the test"). True for every copy that was queued or is not one to
     * queue.
     *
     * A slot is only for a set sender's copy ([RatchetSessions.setPeersNow], read without waiting): anyone else's is not one
     * to queue, counted as such, so a stranger's duplicates can't fill the queue ahead of a set peer's re-seal. The sender is
     * the copy's claim, checked here before any signature: a forger naming a set peer still takes a slot, and the worker's
     * signature check refuses it. Until the worker has started, and once it has stopped, a spool copy is reported as not
     * handed on (the spool holds it back, as for a full queue) and any other is not queued. A running worker whose
     * snapshot hasn't loaded queues by shape.
     */
    @Suppress("UnusedParameter", "UNUSED_PARAMETER") // the router's hook hands every fact of the copy; the check needs two
    private fun queueSeenCopy(
        wire: WireEnvelope,
        env: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
    ): Boolean {
        // The shape only, nothing that waits: a DM-form chat to us from a set sender, against the id the worker cached at its
        // start. DMs between two others never take a slot. The rest is the worker's.
        val spool = ScopeSync.isSpoolSource(fromNodeId)
        val me = seenCopiesOwnId ?: return !spool
        if (env.type != FrameType.CHAT || env.group != null || env.recipientId != me) return true
        // A snapshot not loaded yet (or failed) queues by shape: over-inclusive, and the worker's own reads decide.
        val setPeers = ratchet.setPeersNow()
        if (setPeers != null && env.senderId !in setPeers) {
            metrics.onSeenCopyNotSet()
            return true
        }
        val copies = seenCopies ?: return !spool
        val queued = copies.trySend(SeenCopy(wire, env)).isSuccess
        if (queued) seenCopyDepth.incrementAndGet()
        metrics.onSeenCopyQueued(queued)
        return queued
    }

    /** The one place the router is built, so both constructions report their relays to the ledger alike. */
    private fun newRouter(routerScope: CoroutineScope) =
        MeshRouter(
            transport,
            routerScope,
            // The dedup window on the same clock as everything else here, so a test that moves the calendar
            // (the mesh-in-a-box lab) sees the window lapse; production's clock is the wall clock either way.
            seen = SeenSet(maxSize = seenMax, clock = clock, reopenedMax = reopenedMax),
            metrics = metrics,
            budget = ingressBudget,
            walkieBudget = IngressBudget.groupWalkie(clock),
            onRelayed = { env, to -> ledger.onHandedOff(env, to.filterTo(HashSet(), ::radioLinked)) },
            verifyReopened = pipeline::signedBySender,
            onDuplicate = ::queueSeenCopy,
            verifyOneHop = pipeline::verifiesOneHop,
            onRadioAfterCast = ::radioAfterCast,
            onDeliver = pipeline::onDeliver,
        ).also { it.onHandled = { frame -> onInboundHandled?.invoke(frame) } }

    override fun spoolStatus(): List<SpoolStatus> = demoSpools ?: scopeSync?.status().orEmpty()

    override fun freeTicketAsking(): Set<String> = ticketRefresher?.asking?.value.orEmpty()

    override fun freeTicketWaiting(host: String): Boolean = ticketRefresher?.isWaiting(host) == true

    override suspend fun moveAnywhereHere(host: String): MoveResult = ticketRefresher?.move(host) ?: MoveResult.Unavailable

    /**
     * Demo-screenshot only: pin a fixed set of spool statuses, so the relay indicators (the chat header's
     * globe, the relay settings rows, the Diagnostics section) render against a plane that never opens a
     * socket. A demo build has no `ScopeSync` session at all, and an empty status list is indistinguishable
     * from "no relays" — which is precisely the state a capture must not be of. Called by [DemoSeeder];
     * deliberately off the [MeshController] interface, like [seedDemoTyping], so the production facade
     * stays clean.
     */
    fun seedDemoSpools(statuses: List<SpoolStatus>) {
        demoSpools = statuses
    }

    override fun refreshRelays() {
        scopeSync?.onScopeTableChanged()
        // The user's refresh means "look now": a scope whose table did not change is otherwise healed on its
        // next event or the 60 s tick — and this is also the lab's one poke past a clock jump.
        scopeSync?.onCustodyChanged()
    }

    /**
     * A node's frame was pulled from a commons this device joined (§7.4): it is a member, and a member of
     * the private instance's room is a contact — accepted, so it sits in Contacts, its DMs skip the
     * requests inbox and its peer row is protected from the sweep — exactly what importing their contact
     * card would do, minus the card. Never for our own frames coming back round.
     *
     * Accepted on the first sighting in the room only, as a card is imported once: a restart re-pulls the
     * whole room, and re-accepting on every frame would undo the user removing the member (ADR 2026-09.adgd).
     * The accept goes before the insert, so a crash between them re-accepts on the next pull. It is marked as the
     * commons' in the same edit ([SettingsStore.acceptFromCommons]), so it never makes a direct contact who gets the
     * presence key (ADR 2026-11.xp6d); a person the user already accepted keeps their unmarked accept.
     */
    internal suspend fun onCommonsMember(
        conversationId: String,
        nodeId: String,
    ) {
        if (nodeId == identity.nodeId()) return
        val store = commons ?: return
        if (!store.isMember(conversationId, nodeId)) settings.acceptFromCommons(nodeId)
        store.recordMember(conversationId, nodeId, clock())
    }

    /**
     * The DM half of a commons membership: a session with every member, so a DM between two of them can
     * ride the spool (a DM scope needs a confirmed session, and before one exists only the §3.5 pair scope
     * carries the first frame). Registered without urgency — eight at a time, the intro driver's own bound —
     * for the members whose prekey is pinned and whose session is not confirmed; a member with no prekey
     * yet has a profile on the way and is picked up next heal.
     */
    private suspend fun bootstrapCommonsSessions() {
        val members =
            commons
                ?.allMembers()
                ?.map { it.nodeId }
                ?.toSet()
                .orEmpty()
        if (members.isEmpty()) return
        val me = identity.nodeId()
        members
            .filter { it != me && ratchet.sessionFor(it)?.confirmed != true }
            .filter { ratchetPrekeyOf(peers.find(it)) != null }
            .forEach { introSync.wantIfRoom(it) }
    }

    /**
     * A DM to a commons member whose session is not confirmed yet: this frame carries the X3DH init and
     * would confirm the session on arrival, but over the Internet only a §3.5 pair scope can carry it
     * before then. Registering the intro is what names the pair scope — with urgency, the way a card
     * import does, because the user just pressed send. A non-member, or a confirmed session, is untouched.
     */
    private suspend fun wantCommonsIntro(recipientId: String) {
        if (commons == null) return
        if (ratchet.sessionFor(recipientId)?.confirmed == true) return
        if (commons.allMembers().none { it.nodeId == recipientId }) return
        introSync.want(recipientId)
    }

    /**
     * The inputs that decide who counts as added here (ADR 2026-11.sc3w): the accepted set, the verified peers and the
     * block list, and the active groups the Message Requests rule accepts ([acceptedGroupsOf], #387).
     * [watchContactAcceptance] diffs one against the next. Only the derived group set is kept, never the group rows,
     * senders or authored conversations it is read from, so a message, a photo or a roster clock that moves no group's
     * acceptance runs no pass.
     */
    private data class AcceptanceInputs(
        val accepted: Set<String>,
        val verified: Set<String>,
        val blocked: Set<String>,
        val acceptedGroups: Set<String>,
    ) {
        /** The DM peers the user has added: accepted or verified, never a group, a room or us. */
        fun added(me: String): Set<String> =
            (accepted + verified).filterTo(HashSet()) {
                it != me &&
                    Conversations.kindFor(it) == ConversationKind.DM
            }
    }

    /** What [AcceptanceInputs.acceptedGroups] is judged on beside the accepted and verified sets: the database's half. */
    private data class GroupAcceptanceReads(
        val active: Set<String>,
        val senders: Map<String, Set<String>>,
        val authored: Set<String>,
    )

    /**
     * Answers someone the moment the user adds them back, by any path (ADR 2026-11.sc3w): Add on their request,
     * accepting a message request, importing their link, a commons sighting, verifying them, all of which write the
     * accepted or verified set. On each change: a request from a newly added or newly blocked sender clears; a newly added
     * peer is handed to [IntroSync.onAccepted] (the owed init answered, or the held session's answer, or an intro of our
     * own after a restore — registered only for a standing request), and
     * the export rule that reads acceptance is told ([RatchetSessions.exportPolicyChanged]); a newly blocked peer's
     * pending intro is withdrawn. The first snapshot clears the requests an accept or a block made while the mesh was
     * stopped and answers those senders, and answers any added peer whose session we hold as a responder with nothing
     * sealed under its root (IntroSync's debts are in memory and did not survive the stop). The first DM we write is
     * [onAuthoredDm]'s, since the authored set is the database's.
     *
     * A group is watched by every way it becomes accepted, not only the accepted set (#387, ADR 2026-12.ajfq's and ADR
     * 2026-11.sc3w's 2026-12-05 amendments): the user's Accept, a known peer's first post in it, our own first write there,
     * and a DM accept of someone who already posted in it. Each moves [AcceptanceInputs.acceptedGroups], read by exactly
     * the answer gate's rule ([acceptedGroupsOf]), and a group newly in it runs [ackSeedsOnGroupAccept], which first
     * answers each member's held init. Before, a group a contact's post accepted ran nothing, and a co-member whose init
     * opened while the group was a request stayed an unconfirmed initiator until a later trigger.
     */
    private fun watchContactAcceptance(session: CoroutineScope) {
        // The rosters' half, for the held bounds: a roster change moves the keep set with no pass here.
        watchGroupRosters(session)
        session.launch {
            val me = identity.nodeId()
            var last: AcceptanceInputs? = null
            // The gate's own reads (`AcceptanceSnapshot.of`): every group row not left (`GroupRepository.active`), each
            // group's kind-0 senders with no block filter (`MessageDao.sendersIn`'s rule), and every conversation we wrote
            // in. Never narrower or wider than the gate: a trigger that accepted a group before the gate did would spend
            // its one firing on a refusal (the crypto design pass of #387).
            val groupReads =
                combine(
                    groups
                        .observeGroups()
                        .map { rows -> rows.filterNot { it.left }.mapTo(HashSet()) { it.groupId } }
                        .distinctUntilChanged()
                        // A group left or deleted takes its seed-ack records with it ([SeedAckLedger]'s bound).
                        .onEach { seedAcks.retainGroups(it) },
                    messages.observeGroupSenders(emptySet()).distinctUntilChanged(),
                    messages
                        .observeConversationsIAuthoredIn(me)
                        .map { it.toSet() }
                        .distinctUntilChanged(),
                ) { active, senders, authored -> GroupAcceptanceReads(active, senders, authored) }
            combine(
                settings.acceptedConversations,
                peers.observeVerifiedNodeIds().map { it.toSet() },
                settings.blockedNodeIds,
                groupReads,
            ) { accepted, verified, blocked, reads ->
                AcceptanceInputs(
                    accepted = accepted,
                    verified = verified,
                    blocked = blocked,
                    acceptedGroups = acceptedGroupsOf(reads.active, accepted, verified, reads.authored, reads.senders),
                )
            }.distinctUntilChanged()
                .collect { now ->
                    val before = last
                    last = now
                    runRound({ Log.w(TAG, "contact acceptance pass failed: ${it.message}") }) { onAcceptanceMoved(before, now) }
                    // The subscription plan's standing reads these same inputs (the session-set contract §11, revision 134):
                    // a peer or group accepted, `blockedNodeIds`, a group left or our first write in one moves who is
                    // subscribed for,
                    // so the table re-derives now rather than on the 60 s round. The first snapshot wakes it too: a change
                    // committed between the sync's first reconcile and this watcher's first read is in it, and costs at most
                    // one coalesced derivation (before the sync starts, the call does nothing).
                    scopeSync?.onScopeTableChanged()
                    metrics.onAcceptancePass()
                }
        }
    }

    /** One [watchContactAcceptance] pass, from [before] (null: the first snapshot) to [now]. */
    private suspend fun onAcceptanceMoved(
        before: AcceptanceInputs?,
        now: AcceptanceInputs,
    ) {
        val me = identity.nodeId()
        val requesters =
            settings.contactRequests.standing
                .first()
                .mapTo(HashSet()) { it.nodeId }
        val added = now.added(me)
        if (before == null) {
            val settled = requesters.filterTo(HashSet()) { it in added || it in now.blocked }
            if (settled.isNotEmpty()) settings.contactRequests.clear(settled)
            for (peer in settled - now.blocked) {
                introSync.onAccepted(peer, mayRegister = true)
                ratchet.exportPolicyChanged(peer)
                pipeline.onPeerAccepted(peer)
            }
            // An accept made while the mesh was stopped, of someone whose init carried no request (an older build's, a
            // commons member's): no debt survived the stop, so answer on the session we hold if nothing of ours went out
            // under its root yet (the crypto review's follow-up).
            for (peer in added - settled - now.blocked) {
                val session = ratchet.sessionFor(peer) ?: continue
                if (!session.weAreInitiator && session.sendChainKey == null) introSync.onAccepted(peer, mayRegister = false)
            }
            answerHeldCoMembersAtStart(now.acceptedGroups, me, skip = added + settled)
            // An accept or a `SettingsStore.unblock` made while the mesh was stopped has no diff to show it (revision
            // 173): what waits toward
            // a peer in the keep set goes now, read from state. The flushes are idempotent, so a peer kept all along costs
            // a read of what it holds.
            runRound({ Log.w(TAG, "start flush of what waited on consent failed: ${it.message}") }) {
                sendWhatWaitedOnConsent(waitingInKeepSet())
            }
            releaseHeldRestoreResetsAtStart()
            return
        }
        val newlyAdded = added - before.added(me) - now.blocked
        val newlyBlocked = now.blocked - before.blocked
        val removed = before.added(me) - added
        val newlyAcceptedGroups = newlyAcceptedGroups(before.acceptedGroups, now.acceptedGroups)
        val explicit = now.accepted - before.accepted
        // Read before anything in this pass seals (#387's follow-up): the DM half's answer to a newly added member who
        // posted in one of these groups, or one group's hook answering a member another group shares, seals on the row,
        // and a read after it would take the ack held while we were quiet as already sent.
        val neverSealed = neverSealedMembersOf(newlyAcceptedGroups - explicit, me)
        settings.contactRequests.clear(requesters.filterTo(HashSet()) { it in newlyAdded || it in newlyBlocked })
        for (peer in newlyBlocked) introSync.cancel(peer)
        for (peer in newlyAdded) {
            // A downgrade reset owed to the peer goes now, forced, and then a restore's reset held past the pin for a peer
            // not kept then (the stage 3 reviews; the pqxdh contract §8, revision 42).
            afterKeptByUser(peer)
            // An intro of our own only for a standing request (a restore holds no session to answer on): with no request
            // and no session there is no init of theirs to answer, an import or a scan registers its own marked intro, and a
            // commons sighting accepts thirty members at once, whose urgent intros would evict the user's own adds.
            introSync.onAccepted(peer, mayRegister = peer in requesters)
            // An accept is an input (the session-set contract §6, revision 143): a declaration owed toward the peer goes now.
            pipeline.onPeerAccepted(peer)
        }
        // `blockedNodeIds` moves a set peer's export (the session-set contract §11, revision 113) as an accept does. A
        // group's
        // acceptance moving shows at the scope plane's next poll.
        for (peer in newlyAdded + removed + newlyBlocked + (before.blocked - now.blocked)) ratchet.exportPolicyChanged(peer)
        outsideKeepSetNow(removed + newlyBlocked, groupsGone = !now.acceptedGroups.containsAll(before.acceptedGroups))
        flushHeldSeedsTo(added - before.added(me))
        // The user's Accept of the group in this pass acks and flushes every member, as ADR 2026-12.ajfq's revisions 6 and 7
        // did; any other way in only the members we were quiet toward ([ackSeedsOnGroupAccept]).
        ackSeedsOnGroupsAccepted(newlyAcceptedGroups, me, explicit = explicit, neverSealed = neverSealed)
        val coMembersAndUnblocked = membersOf(newlyAcceptedGroups, me) + (before.blocked - now.blocked)
        acceptKeptOtherwise(coMembersAndUnblocked, newlyAdded + now.blocked)
        // After every owed declaration this pass minted: what waited on each new member's consent goes now (revision 173).
        val entered = enteredKeepSet(newlyAdded + coMembersAndUnblocked - now.blocked, before, me)
        sendWhatWaitedOnConsent(entered)
        sendWhatWaitedOnTheBlock(before.blocked - now.blocked, entered)
    }

    /**
     * The session-set contract §6: an accept is a trigger for a held restore reset, and the retry pass only its backstop.
     * An accept committed before the first acceptance snapshot (while the mesh was stopped, or ahead of the first pass)
     * shows no diff, so at that snapshot each held reset whose peer is in the keep set now is released, through the same
     * gates ([releaseRestoreReset]). No clock.
     */
    private suspend fun releaseHeldRestoreResetsAtStart() {
        val keepSet = pqKeepSet()
        for (peer in restoreResetsAwaitingPq.toList().filter { keepSet.keeps(it) }) {
            runRound({ Log.w(TAG, "start release of the restore reset to $peer failed: ${it.message}") }) { releaseRestoreReset(peer) }
        }
    }

    /**
     * A blocked peer receives nothing held
     * ([unblocked], [InboundPipeline.runOwedReseal], [IntroSync.onAccepted], the session-set contract §8).
     * A peer that [entered] the keep set took the first with [sendWhatWaitedOnConsent].
     */
    private suspend fun sendWhatWaitedOnTheBlock(
        unblocked: Set<String>,
        entered: Set<String>,
    ) {
        for (peer in unblocked) {
            if (peer !in entered) runRound({ Log.w(TAG, "owed re-seal to $peer failed: ${it.message}") }) { pipeline.runOwedReseal(peer) }
            runRound({ Log.w(TAG, "init answer to $peer failed: ${it.message}") }) { introSync.onAccepted(peer, mayRegister = false) }
        }
    }

    /**
     * Of [candidates] (the session-set contract §8, revision 146's diff), those this pass brought into the keep set
     * ([KeepSetEntry.entered]): kept now ([pqKeepSet]) and not under [before]'s inputs. The previous pass's co-members and
     * the written-to set are read only when a candidate kept now wasn't in [before]'s `blocked`.
     */
    private suspend fun enteredKeepSet(
        candidates: Set<String>,
        before: AcceptanceInputs,
        me: String,
    ): Set<String> {
        if (candidates.isEmpty()) return emptySet()
        val keepSet = pqKeepSet()
        val keptNow = candidates.filterTo(HashSet()) { keepSet.keeps(it) }
        val reads = keptNow.any { it !in before.blocked }
        return KeepSetEntry.entered(
            candidates = candidates,
            keptNow = keptNow,
            blockedBefore = before.blocked,
            addedBefore = before.added(me),
            writtenTo = if (reads) messages.conversationsIAuthoredIn(me).toSet() else emptySet(),
            coMembersBefore = if (reads) membersOf(before.acceptedGroups, me) else emptySet(),
        )
    }

    /**
     * The heal's flush of what is held (the session-set contract §8, revision 177): toward a kept peer everything, the ✓✓
     * held for consent included; toward a peer the set doesn't govern its held answers and reactions, as before the set;
     * toward a set peer outside the keep set only its held answers and reactions, and only when a read that seals nothing
     * ([RatchetSessions.answerSessionOf]) finds a live session to take them, so the heal attempts no seal that could be
     * declined ([healFlushes]). Its first-delivery ✓✓ waits for its entry or the start pass. An open from
     * that author still releases its answers per open ([RatchetSessions.rootChanges]).
     * A blocked peer receives nothing held.
     */
    @VisibleForTesting
    internal suspend fun flushHeldOnHeal() {
        val keepSet = pqKeepSet()
        val blocked = settings.blockedNodeIds.first()
        for (peer in (heldReactions.peers() + held.authors(firstDelivery = false) + withheldKept()).distinct() - blocked) {
            // Each peer guarded alone: one whose read or flush throws doesn't end the walk for the rest.
            runCatchingUnlessCancelled { if (healFlushes(peer, keepSet)) flushHeldReactions(peer) }
                .onFailure { Log.w(TAG, "held answers to $peer failed: ${it.javaClass.simpleName}") }
        }
    }

    /**
     * Whether the heal flushes what is held for [peer] (revision 177): a kept peer always; a peer the set doesn't govern
     * always, as before the set (a classical pair's receipts don't change, and the heal is its held answers' backstop when
     * an open's flush failed); a set peer outside the keep set only when a read that seals nothing finds a live session. A
     * set read that fails counts as the set's, so it waits for a live session.
     */
    private suspend fun healFlushes(
        peer: String,
        keepSet: PqKeepSet,
    ): Boolean {
        if (keepSet.keeps(peer)) return true
        val inSet = runCatchingUnlessCancelled { ratchet.sealsInSet(peer) }.getOrDefault(true)
        return !inSet || ratchet.answerSessionOf(peer) != null
    }

    /** The authors a first delivery's ✓✓ is held for that the keep set keeps: the only ones a heal walks (the security review). */
    private suspend fun withheldKept(): List<String> {
        val authors = held.authors(firstDelivery = true)
        if (authors.isEmpty()) return authors
        val keepSet = pqKeepSet()
        return authors.filter { keepSet.keeps(it) }
    }

    /**
     * The peers in the keep set something waits toward, read from state rather than from a change (the session-set contract
     * §8, revision 173): a DM parked pendingKey, a ✓✓ or reaction held. The first acceptance pass after a start reads it, so
     * an accept or a `SettingsStore.unblock` made while the mesh was stopped sends what it would have. An owed re-seal
     * is not read here:
     * the start's own step ([InboundPipeline.stepSetTimers], `Restarted`) runs every owed one.
     */
    private suspend fun waitingInKeepSet(): Set<String> {
        val waiting = (messages.pendingRecipients() + held.authors() + heldReactions.peers()).toSet()
        if (waiting.isEmpty()) return emptySet()
        val keepSet = pqKeepSet()
        return waiting.filterTo(HashSet()) { keepSet.keeps(it) }
    }

    /**
     * What waited on the consent of each peer in [entered] goes now, as that peer's next `pqkeys` or profile would send it
     * (the session-set contract §8, revision 173; iOS's `setTrigger`): the DMs parked
     * pendingKey ([flushPendingFor]), the held ✓✓ and reactions ([flushHeldReactions], ticks first), and a re-seal still
     * owed ([InboundPipeline.runOwedReseal]), in that order and after the pass minted any owed declaration. Each path takes
     * what it holds once (the pending rows under [pendingFlush], the held sets detached, the run under its in-flight mark),
     * so an item goes at most once, through its own quota and floors. Each step is guarded alone.
     */
    private suspend fun sendWhatWaitedOnConsent(entered: Set<String>) {
        for (peer in entered) {
            Log.i(TAG, "session set: $peer entered the keep set: sending what waited on its consent (contract §8, revision 173)")
            runRound({ Log.w(TAG, "pending DMs to $peer failed: ${it.message}") }) { flushPendingFor(peer) }
            runRound({ Log.w(TAG, "held answers to $peer failed: ${it.message}") }) { flushHeldReactions(peer) }
            runRound({ Log.w(TAG, "owed re-seal to $peer failed: ${it.message}") }) { pipeline.runOwedReseal(peer) }
        }
    }

    /**
     * Every other way an acceptance pass made a peer kept is an accept too (the session-set contract §6, revision 143): a
     * newly accepted group's co-members (revision 140 counts its roster as acceptance) and a peer that left `blocked`,
     * [kept]. A declaration owed toward one goes now. [handled] — the newly added, whose own loop accepted them, and
     * `newlyBlocked` — are left out.
     */
    private suspend fun acceptKeptOtherwise(
        kept: Set<String>,
        handled: Set<String>,
    ) {
        for (peer in kept - handled) pipeline.onPeerAccepted(peer)
    }

    /**
     * The members of [groupIds], us aside, each group read apart: a failed read leaves it out. [GroupEntity.members] is the
     * effective roster, so a member who left is not among them.
     */
    private suspend fun membersOf(
        groupIds: Set<String>,
        me: String,
    ): Set<String> {
        val members = HashSet<String>()
        for (groupId in groupIds) {
            runRound({ Log.w(TAG, "member read of ${groupId.take(GROUP_LOG_CHARS)} failed: ${it.message}") }) {
                groups.find(groupId)?.takeIf { !it.left }?.let { members += GroupMembersStore.decode(it.members) }
            }
        }
        return members - me
    }

    /**
     * The members of [groupIds] (us aside; [GroupEntity.members] is the effective roster, so a member who left is not among
     * them) whose row we hold as a responder and have never sealed on ([RatchetSessions.neverSealed]): the members we were
     * quiet toward while those groups were requests, so the
     * ones whose seed acks were surely held. [onAcceptanceMoved] reads it once, before its own answers seal, and hands it to
     * [ackSeedsOnGroupAccept] (#387's follow-up). A read that fails leaves its group or member out rather than throw: it
     * runs ahead of the pass's DM half, which a throw here would cost, and a member left out is acked at the sender's next
     * re-send, as before. `internal` for `MeshManagerTest`.
     */
    internal suspend fun neverSealedMembersOf(
        groupIds: Set<String>,
        me: String,
    ): Set<String> {
        val members = HashSet<String>()
        for (groupId in groupIds) {
            runRound({ Log.w(TAG, "never-sealed read of ${groupId.take(GROUP_LOG_CHARS)} failed: ${it.message}") }) {
                groups.find(groupId)?.takeIf { !it.left }?.let { members += GroupMembersStore.decode(it.members) }
            }
        }
        val quiet = HashSet<String>()
        for (member in members - me) {
            runRound({ Log.w(TAG, "never-sealed read of a group member failed: ${it.message}") }) {
                if (ratchet.sessionFor(member)?.let(RatchetSessions::neverSealed) == true) quiet += member
            }
        }
        return quiet
    }

    /**
     * The first snapshot's group half (#387, the crypto design pass's revision 2): `start` delivers backlog before the
     * watcher's first emission, and a group accepted while the mesh was stopped is no change either, so a co-member whose
     * init opened while its group was a request would wait for their next seal. Each member of a group [acceptedGroups]
     * names whose session we hold as a responder with nothing sealed under its root is handed to [IntroSync.onAccepted],
     * which re-reads the gate and answers once. Never an ack or a flush here (ADR 2026-12.ajfq: an accept made while
     * stopped is acked by the next re-send). [skip] are the peers the DM half of the snapshot already handled.
     */
    private suspend fun answerHeldCoMembersAtStart(
        acceptedGroups: Set<String>,
        me: String,
        skip: Set<String>,
    ) {
        if (acceptedGroups.isEmpty()) return
        val members =
            groups
                .active()
                .filter { it.groupId in acceptedGroups }
                .flatMapTo(HashSet()) { GroupMembersStore.decode(it.members) }
        for (member in members - skip - me) {
            runRound({ Log.w(TAG, "co-member answer at start failed: ${it.message}") }) {
                val session = ratchet.sessionFor(member)
                if (session != null && !session.weAreInitiator && session.sendChainKey == null) {
                    introSync.onAccepted(member, mayRegister = false)
                }
            }
        }
    }

    /**
     * The seed DMs we held toward [peers] while quiet go now, on their DM's accept (ADR 2026-12.ajfq, revision 7): blocked
     * or not, since seeds go to a blocked member (ADR 010) and a block must not move their timing (review round 1). Only
     * groups shared with each, floored, and only what is owed: a commons sighting's thirty peers mostly share none. Never
     * an ack. The intro answer keeps sc3w's block exclusion; this does not touch it.
     */
    private suspend fun flushHeldSeedsTo(peers: Set<String>) {
        for (peer in peers) flushPendingGroupKeysFor(peer)
    }

    /**
     * Acks, once, the newest seed this phone holds from the members of each group in [groupIds], which has just become
     * accepted (ADR 2026-12.ajfq, contract revision 6): by the user's Accept, a known peer's first post, our own first
     * write, or a DM accept of someone who posted there (#387). While the group was a request we were quiet toward its
     * members, so their seeds were adopted and their acks held ([InboundPipeline.ackGroupSeed]); left to the members'
     * re-sends, the ack would wait behind each sender's back-off, up to 8 h. Through the same builder and gate as every
     * ack, which the accept now opens (the gate does not read `blockedNodeIds`). The user's Accept
     * ([explicit]) acks every member, and any other accept only the members we were quiet toward ([ackSeedsOnGroupAccept]),
     * [neverSealed] as [neverSealedMembersOf] read it before the pass sealed anything. Either way a member whose latest
     * adoption's ack the pipeline sealed at the epoch the pass would ack is left out ([SeedAckLedger], which the pass waits
     * on first): the seed whose own commit accepted the group is acked there, and the pass acking it too sent the sender a
     * second sealed DM (#387's regression). With no record (a restart, an ack that threw), a member whose ack already went
     * gets the same epoch again, which its outbox takes as a no-op and which moves no floor. Run from the acceptance
     * watcher's later passes only, never its first snapshot: an accept made while the mesh was stopped is acked by the
     * next re-send instead. After each member's ack, the seed DMs we held toward them while quiet are flushed
     * ([flushPendingGroupKeysFor], revision 7): floored as ever, and they send only what is owed.
     */
    private suspend fun ackSeedsOnGroupsAccepted(
        groupIds: Set<String>,
        me: String,
        explicit: Set<String>,
        neverSealed: Set<String>,
    ) {
        for (groupId in groupIds) ackSeedsOnGroupAccept(groupId, me, ackEvery = groupId in explicit, neverSealed = neverSealed)
    }

    /**
     * [ackSeedsOnGroupsAccepted] for one group. Each member's init held while the group was a request is answered first
     * ([IntroSync.onAccepted], ADR 2026-11.sc3w's "every accept path", #387), departed members included since the gate's
     * group clause counts them, so the answer goes as the open path would have sent it and a root gossip sealed after it
     * does not leave the debt to be paid a second time. Then the ack and the flush, for members not departed.
     *
     * [ackEvery] is the user's own Accept of the group (contract revisions 6 and 7): every member's newest seed is acked and
     * every member flushed, as before, save the ack [SeedAckLedger] shows the pipeline sealed at that same epoch. Any
     * other accept (a contact's post, our own write, a DM accept of someone who posted there, a row pinned into a group
     * already accepted, #387) acks and flushes only a member in [neverSealed]: the rows we had never sealed on
     * ([RatchetSessions.neverSealed]) when the caller read them ([neverSealedMembersOf]), before its pass sealed anything.
     * Read here instead, after the DM half of
     * the same pass had answered a newly added member who posted in the group, it found the row sealed and left the held
     * ack to the member's re-send, up to 8 h (#387's follow-up); a member two newly accepted groups share was lost the same
     * way to the first group's answer. Only toward such a row were we quiet, so only there was the ack surely held (an ack
     * is a seal) and the flush owed. Toward a row we have sealed on, the ack went at adoption in the common case, a
     * contact's new group, and our seed went with our own write: acking or flushing again cost every member a sealed DM
     * per sender, and a creator a second seed copy per member on its first post. A member whose ack was held before a
     * seal that came ahead of the pass (a DM ✓✓, our own first post) waits for the sender's re-send, as before.
     *
     * Before each ack the pass waits for every seed of that member's in flight in the pipeline ([SeedAckLedger.awaitAndTake])
     * and skips the ack only when the last one's ack sealed at exactly the newest mint's epoch, never at a higher number
     * (the pipeline acks the highest epoch adopted, the pass the newest mint). A held (quiet), unsealable or failed ack, or
     * no record, acks as above; a seed merely in flight never suppresses one. The flush is not gated by the ledger. One
     * member's failure costs that member alone. `internal` for `MeshManagerTest`.
     */
    internal suspend fun ackSeedsOnGroupAccept(
        groupId: String,
        me: String,
        ackEvery: Boolean = true,
        neverSealed: Set<String> = emptySet(),
    ) {
        val group = groups.find(groupId)?.takeIf { !it.left } ?: return
        val departed = GroupMembersStore.decode(group.departed).toSet()
        val now = clock()
        GroupMembersStore.decode(group.members).filter { it != me }.forEach { member ->
            val heldWhileQuiet = ackEvery || member in neverSealed
            // Its own round: a failed answer must not cost the member its ack and flush.
            runRound({ Log.w(TAG, "group accept answer to a member of ${groupId.take(GROUP_LOG_CHARS)} failed: ${it.message}") }) {
                introSync.onAccepted(member, mayRegister = false)
            }
            if (member in departed || !heldWhileQuiet) return@forEach
            runRound({ Log.w(TAG, "group accept pass for a member of ${groupId.take(GROUP_LOG_CHARS)} failed: ${it.message}") }) {
                // The seed whose commit accepted the group may be acked by the pipeline right now: wait for its ack's
                // seal, holding nothing, and leave the ack to it when it sealed this very epoch (#387's regression).
                val record = seedAcks.awaitAndTake(groupId, member)
                groupRatchet.newestAdoptedEpoch(groupId, member)?.let { epoch ->
                    if (SeedAckLedger.sealedAt(record, epoch)) {
                        Log.d(TAG, "group accept: seed ack for ${groupId.take(GROUP_LOG_CHARS)} at epoch $epoch already sealed")
                    } else {
                        pipeline.ackGroupSeed(member, groupId, epoch, me, now)
                    }
                }
                // What we held toward them while quiet (our seed, the root gossip) goes now, not at the next trigger (revision 7).
                flushPendingGroupKeysFor(member)
            }
        }
    }

    /**
     * The first DM we write to someone adds them (ADR 2026-11.sc3w): the DM itself, sealed on the session, is the answer
     * their init waited for, so only their request clears and whatever the intro driver still owes them is settled.
     */
    private suspend fun onAuthoredDm(recipientId: String) {
        // The authored set is no input of [watchContactAcceptance]'s, and the subscription plan's units tier reads it.
        scopeSync?.onDmAuthored(recipientId)
        if (recipientId !in
            settings.contactRequests.standing
                .first()
                .map { it.nodeId }
        ) {
            return
        }
        settings.contactRequests.clear(listOf(recipientId))
        introSync.onAccepted(recipientId, mayRegister = true)
        ratchet.exportPolicyChanged(recipientId)
        // As an accept does: the seed DMs held toward them while quiet go now (ADR 2026-12.ajfq, revision 7).
        flushPendingGroupKeysFor(recipientId)
    }

    override suspend fun importContact(peerId: String) {
        // The user added them, by link or by scan (ADR 2026-11.sc3w): every copy of this intro asks to be added back.
        introSync.want(peerId, IntroPurpose.REQUEST)
        // The radio half of the bootstrap: ask neighbors for the profile (hop-by-hop), so a pair that shares
        // a mesh but never exchanged a profile still gets the prekey without waiting for a re-flood.
        keyExchange.want(peerId)
    }

    override suspend fun cancelIntro(peerId: String) = introSync.cancel(peerId)

    override suspend fun dropScopeAnchor(peerId: String) {
        anchorPass.withLock { scopeAnchors.remove(peerId) }
        // The contact's removal takes its answered inits from the session set's record too (§3).
        answeredInits?.forget(peerId)
    }

    override fun forgetDeclinedRequest(peerId: String) {
        answeredInits?.forget(peerId)
    }

    override fun introState(peerId: String): Flow<IntroState?> = introSync.state(peerId)

    override suspend fun ratchetState(): List<RatchetPeerState> =
        peers.observePeers().first().map { peer ->
            val session = ratchet.sessionFor(peer.nodeId)
            RatchetPeerState(
                peerId = peer.nodeId,
                name = peer.name,
                capRatchet = ((peer.capabilities ?: 0L) and Protocol.CAP_RATCHET) != 0L,
                peerPrekeyId = peer.prekeyId,
                peerPrekeyPinned = peer.prekeyPub != null,
                hasSession = session != null,
                confirmed = session?.confirmed == true,
                sendEpoch = session?.sendEpoch ?: 0,
                lastResetSentAt = session?.lastResetSentAt ?: 0L,
                establishedAt = session?.establishedAt ?: 0L,
                weAreInitiator = session?.weAreInitiator == true,
                highestPeAcked = session?.highestPeAcked ?: 0,
                rootHash = session?.root?.let { r -> sha256Hex(r).take(ROOT_HASH_HEX_CHARS) },
                prevRootExpiresAt = session?.prevRootExpiresAt ?: 0L,
                hasPeerInitAnchor = session?.peerInitEphPub != null,
                prevRootOwnInitAt = session?.prevRootOwnInitAt,
                localEpochs = ratchet.debugLocalEpochs(peer.nodeId),
                sessionSet = ratchet.debugSet(peer.nodeId),
            )
        }

    override suspend fun forceRatchetReset(peerId: String): String? = pipeline.sendOnDemandReset(peerId, identity.nodeId(), clock())

    /**
     * The maintenance basket launched by [heal], or null before the first; a heal that finds it still running pokes
     * the radios and leaves the rest to it (two baskets at once — the pocket's motion trigger a second ahead of the
     * open app's resume — would run the check-then-act steps, a root mint or a prekey rotation, twice). Volatile:
     * the callers are the service's main thread, a ViewModel scope and the app scope.
     */
    @Volatile
    private var healBasket: Job? = null

    /** The heal basket under way, or the last one: `MeshManagerTest` joins it, so a heal never lands on a running one. */
    internal val healBasketJob: Job? get() = healBasket

    /** When [heal] last ran the three retention sweeps, on [clock]; stamped by the start's own sweep. */
    @Volatile
    private var lastRetentionSweepAt = 0L

    /** When [heal] last replayed the group frames in custody, on [clock]; stamped by the start's own replay. */
    @Volatile
    private var lastGroupReplayAt = 0L

    /**
     * Triggers an immediate rescan/reconnect (heartbeat alarm, device motion, an app resume) and runs the maintenance
     * basket. The radio poke is never withheld: a resume is what lifts the location app-op a Wi-Fi Aware plane is
     * waiting on (ADR 2026-09.535d) and buys the lonely discovery loop its one aggressive re-arm (ADR 2026-09.kb68).
     * The basket runs one at a time, and its two heaviest steps — the retention sweeps and the custody replay — only
     * once their hourly floors have passed: they enforce windows measured in hours and days, and the events they back
     * stop (a seed adopted, a roster pinned) have their own instant path (work item #63).
     */
    override fun heal() {
        if (!started) return
        transport.heal()
        if (healBasket?.isActive == true) return
        // Piggyback the forward-store TTL sweep on the 15-min heartbeat so it runs while backgrounded.
        // Also re-ask neighbors for any key we're still missing, in case the holder is reachable now but
        // never arrived as a fresh neighbor (so onNeighborAdded didn't fire) — belt-and-suspenders for the
        // ongoing-drops retry already driven by want()'s cooldown.
        healBasket =
            sessionScope?.launch {
                sweepExpired()
                keyExchange.retryMissing()
                // Guarded: a throw here mustn't skip the rest of the basket.
                runRound({ Log.w(TAG, "held flush at the heal failed: ${it.message}") }) { flushHeldOnHeal() }
                ackSync.retryPending() // re-send broadcast/group ticks we still owe absent authors (+ age out old ones)
                dmAcks.flushDue() // tick the LoRa-held DM receipts whose hold has run out (ADR 054)
                readSync.flushDue() // reads past their deadline, and batches a decline left (ADR 2026-11.z6jw)
                if (clock() - lastRetentionSweepAt >= HealFloors.RETENTION_SWEEP_MS) sweepKeyRetention()
                if (clock() - lastGroupReplayAt >= HealFloors.GROUP_REPLAY_MS) replayUndeliveredGroupCustody()
                rotatePrekeyIfDue()
                republishProfileIfStale() // refresh the publish stamp before custody would refuse the frame
                broadcastSealedProfile() // catch sessions that only confirmed after the edit fired
                bootstrapCommonsSessions() // a session with every commons member, eight intros at a time (§7.4)
                introSync.retry() // re-send stale contact-card intros, settle confirmed ones, expire pair-scope grace
                runRound({ Log.w(TAG, "restore reset re-send failed: ${it.message}") }) { resendRestoreResets() }
                // The anchors' backstop: a pass an event missed (a failed round) or a window that ran out since.
                runRound({ Log.w(TAG, "scope anchors failed: ${it.message}") }) { reconcileScopeAnchors() }
                mintGroupRootsIfDue() // mint a group's spool root when it is our turn (spec §3.2)
                presenceKeys?.reconcile("heal") // the backstop: rotations due by the clock, keys a linked contact lacks
                metrics.onHealCompleted() // the lab's "the basket ran" signal; nothing above may be observed from outside
            }
    }

    /**
     * The three retention sweeps — epoch privs and skipped keys past the DM ratchet's PFS window, group chains and
     * skipped keys past the group window, rotated-away group roots past their drain — nine statements that used to run
     * on every heal. Their windows are 48 h and up, so once an hour ([HealFloors.RETENTION_SWEEP_MS]) keeps every guarantee;
     * the start runs them unconditionally and stamps the floor with everyone else.
     */
    private suspend fun sweepKeyRetention() {
        lastRetentionSweepAt = clock()
        ratchet.sweep(clock())
        groupRatchet.sweep(clock())
        groupRoots.sweep(clock())
        // The compact LoRa marks (ADR 2026-10.x9fa): 48 h on our own clock, past every copy that can still reach us.
        loraSeen.sweep(clock())
        // The edits held and seen (ADR 2026-12.awwd): 48 h on our own clock, the spool's retention, like the marks.
        pendingEdits.sweep(clock())
        editSeen.sweep(clock())
    }

    /**
     * Rotates the ratchet signed prekey on its cadence (checked at start + every heal). A rotation bumps
     * the persisted profileVersion — the same monotonic clock a profile edit uses — so the fresh prekey
     * re-floods and replaces the custodied profile frame on every peer.
     */
    private suspend fun rotatePrekeyIfDue() {
        val rotated = identity.rotatePrekeyIfDue(clock())
        // A KEM mint or rotation (the same write, or the first mint) publishes `pqkeys` and then the profile itself.
        if (publishPqKeysIfOwed()) return
        if (rotated) broadcastProfile()
    }

    /**
     * Publishes our `pqkeys` frame when one is owed (ADR 2026-11.d97g, the pqxdh contract §4 "When a phone publishes"):
     * on the first mint and on each KEM rotation — a restore's included — and at no other time (no 12 h republish),
     * while post-quantum is on. Mints the first KEM prekey if none is held. Builds `PqKeysContent` at `max(now, last +
     * 1)`, signs the ML-DSA bytes ([RatchetCrypto.pqkeysSigningBytes], our own node id and bundle) through the hedged
     * seam, wraps it in a frame with a canonical id, `sentAt = now` and `relay = true` signed with Ed25519 under
     * [profileLock] (the profile's own lock), records it in `identity.key` before it goes out, and floods it now if a
     * neighbour is linked, or else at the session's first link-up ([floodOwnPqKeysIfOwed], revision 9). Never custodied
     * (`pqkeys` is not custodial). Then republishes the profile, which now carries `CAP_PQ` and `pqv`. Returns whether
     * it published.
     *
     * [IdentityKeyStore.pqPublishOwed] reads the file, so a process that died between a mint and this publishes after the
     * restart; a publish that throws (the Keystore refused the write) leaves it owed for the next heal.
     */
    @Suppress("TooGenericExceptionCaught") // a Keystore or signing failure: owed, and the next heal tries again
    private suspend fun publishPqKeysIfOwed(): Boolean {
        if (!pqOn()) return false
        val now = clock()
        try {
            profileLock.withLock {
                val prekey = identity.currentPqPrekey(now) ?: return false
                if (!identity.pqPublishOwed()) return false
                val me = identity.nodeId()
                val bundle = checkNotNull(PublicKeyBundle.decode(identity.publicKeyBundle()))
                val version = identity.nextPqKeysVersion(now)
                val signedBytes =
                    RatchetCrypto.pqkeysSigningBytes(me, bundle.sigPublicKey(), bundle.dhPublicKey(), version, prekey.id, prekey.pub)
                val content =
                    PqKeysContent(
                        version = version,
                        kem = PqPrekey(prekey.id, prekey.pub, prekey.sig),
                        idk = PqIdentity(identity.pqIdentityPublicKey(), identity.pqSign(signedBytes)),
                    )
                val env =
                    RelayEnvelope(
                        type = FrameType.PQKEYS,
                        id = FrameId.new(),
                        senderId = me,
                        sentAt = now,
                        payload = WireCodec.encodePayload(content),
                    )
                val wire = sign(env)
                identity.recordPublishedPqKeys(PublishedPqKeys(version, prekey.id, wire.sig, wire.signed))
                Log.i(TAG, "published post-quantum keys at version $version (kem prekey ${prekey.id})")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "post-quantum keys not published; trying again at the next heal", e)
            return false
        }
        floodOwnPqKeysIfOwed()
        broadcastProfile()
        return true
    }

    /**
     * Floods our recorded `pqkeys` frame if it still owes its one flood and a neighbour is linked (the pqxdh contract §4,
     * revision 9): at the publish, or else at the session's first link-up ([neighborPass]), as the same frame under the
     * same id. A start-up publish with nothing linked would otherwise go nowhere, and `pqkeys` is never custodied, so no
     * digest would carry it either. The flag lives in `identity.key`, so a restart before the link-up floods at the next
     * session's. Never a republish: the bytes are the recorded ones.
     */
    private suspend fun floodOwnPqKeysIfOwed() {
        if (transport.neighbors.value.isEmpty() || !identity.pqFloodOwed()) return
        val own = identity.lastPublishedPqKeys() ?: return
        val id = WireCodec.decodeEnvelope(own.signed)?.id ?: return
        router.originate(WireEnvelope(relay = true, sig = own.sig, signed = own.signed), id)
        identity.markPqKeysFlooded(own.version)
        Log.i(TAG, "flooded post-quantum keys at version ${own.version}")
    }

    /** Whether this build's post-quantum is on now ([PostQuantumSwitch.isOn]). */
    internal fun pqOn(): Boolean = postQuantum.isOn()

    /** Whether [nodeId]'s pinned profile carries [Protocol.CAP_PQ]: who `KeyExchange` may ask and the spool sends `pqkeys` to. */
    private suspend fun carriesPq(nodeId: String): Boolean = (peers.find(nodeId)?.capabilities ?: 0L) and Protocol.CAP_PQ != 0L

    /**
     * The post-quantum keep set over one read of acceptance and the block list ([PqKeepSet]): the predicate the `pqkeys`
     * store's bounds, the want set, and the key answers share.
     */
    internal suspend fun pqKeepSet(): PqKeepSet = PqKeepSet.of(settings.blockedNodeIds.first(), acceptance()) { groups.active() }

    /**
     * The want set ([PqReadiness.wants], the pqxdh contract §5): `KeyExchange`'s `pqWants`, re-read at link-up, heal and the
     * 60 s tick. Each wanted id's dropped `pqkeys` frame is reopened at the router first, so the answer, which reuses its
     * id, is not taken for a duplicate ([InboundPipeline.reopenPqKeysFor]).
     */
    internal suspend fun pqWants(): List<PqWant> {
        if (!pqOn()) return emptyList()
        val wants =
            PqReadiness.wants(
                on = true,
                rows = pqKeys.wantRows(),
                me = identity.nodeId(),
                now = clock(),
                keeps = pqKeepSet()::keeps,
            )
        wants.forEach { pipeline.reopenPqKeysFor(it.n) }
        return wants
    }

    /**
     * A peer's `pqkeys` frame just pinned or moved ([InboundPipeline]'s `onPqKeysPinned`): everything that waited on our
     * readiness toward it goes now. DMs parked pendingKey flush ([flushPendingFor]); then the restore's reset held for it
     * (the set's owed declaration, a lock's refusal's since the session-set contract's revision 57, is minted by the
     * pipeline's own pin step, `InboundPipeline`'s `declarationDue` check); dgj2's prekey trigger is asked again
     * ([resetOnRestoredPeersPrekey], contract §8). Last, the user's on-demand reset held for this readiness
     * goes as a fresh tap ([InboundPipeline.releaseHeldOnDemandReset], the session-set contract §6, revision 38): at the
     * pin rather than at the next pass, so the reset the user asked for doesn't wait up to a minute past the moment it can go.
     */
    private suspend fun afterPqPin(peerId: String) {
        if (!pqReady(peerId)) return
        flushPendingFor(peerId)
        if (takeRestoreResetOwed(peerId)) sendTakenRestoreReset(peerId, "after its post-quantum keys")
        resetOnRestoredPeersPrekey(peerId)
        // Last: the user's held on-demand reset goes as a fresh tap (the session-set contract §6, revision 38), after every
        // reset above, whose declaration, if one went, covers it and drops it.
        pipeline.releaseHeldOnDemandReset(peerId)
    }

    /**
     * Wiped peers whose restore reset waits for our readiness toward them (contract §8, revision 1): their pinned profile
     * carries `CAP_PQ`, so a classical reset could meet their lock. [afterPqPin] sends it. In memory; a restart rebuilds it
     * from the restore's persisted marks ([rebuildRestoreHolds], the session-set contract §6), so the hold after a restart
     * is the hold before it. A contact among them also has its anchor armed (dgj2's persisted restore marker), and its pin
     * reaches [resetOnRestoredPeersPrekey], which finds no session — owed — and sends the reset, v4 now that we are ready.
     */
    internal val restoreResetsAwaitingPq: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Takes [peerId]'s restore reset held for our readiness ([restoreResetsAwaitingPq]), true when it should go now: toward
     * a co-member of a group we are in (blocked or not: seeds go to a blocked member, ADR 010, and this reset is what forces
     * its seed flush past our stale ack — no more than main's immediate flood sent), or a peer in the keep set (the stage 3
     * security review, #329's shape). Any other peer — blocked, or only a message request — keeps its hold: the hold can
     * outlast the restore by days, and is released when the peer enters the keep set ([releaseRestoreReset], from an accept
     * or an unblock), so its DMs since the backup are still re-sealed then, as main's immediate reset re-sealed them. In
     * memory, bounded by the wiped peers. A hold taken here and then declined for a reason that will clear is put back
     * ([sendTakenRestoreReset], the pqxdh contract §8, revision 38), and the periodic pass retries only such a hold.
     */
    internal suspend fun takeRestoreResetOwed(peerId: String): Boolean = restoreResetMayGo(peerId) && restoreResetsAwaitingPq.remove(peerId)

    /** Whether [peerId]'s held restore reset may go now ([takeRestoreResetOwed]'s rule), without taking it. */
    private suspend fun restoreResetMayGo(peerId: String): Boolean {
        if (peerId !in restoreResetsAwaitingPq) return false
        val coMember = groups.active().any { peerId in GroupMembersStore.decode(it.members) }
        return coMember || pqKeepSet().keeps(peerId)
    }

    /**
     * A DM accept or verify ([onAcceptanceMoved]'s newly added peers) or an unblock ([blockListWatch]) of [peerId] (the
     * pqxdh contract §8, revision 42): the held restore reset is released. A lock's refusal owes nothing here since the
     * session-set contract's revision 57: it is the core's, and the accept's own pass mints what the core owes.
     */
    internal suspend fun afterKeptByUser(peerId: String) {
        releaseRestoreReset(peerId)
    }

    /**
     * Sends [peerId]'s held restore reset if it is owed and may go now ([takeRestoreResetOwed]) and we are ready toward it:
     * the release on an accept or an unblock, which the pin found not kept. True when it went to the reset.
     */
    internal suspend fun releaseRestoreReset(peerId: String): Boolean {
        if (!restoreResetMayGo(peerId) || !pqReady(peerId)) return false
        if (!takeRestoreResetOwed(peerId)) return false
        sendTakenRestoreReset(peerId, "on its release")
        return true
    }

    /**
     * A held restore reset whose release was declined for a reason that will clear (the pqxdh contract §8, revision 38):
     * how often, and from when the periodic pass ([retryDeclinedRestoreResets]) may retry it.
     */
    internal class RestoreRetry(
        val declines: Int,
        val notBefore: Long,
    ) {
        companion object {
            /** The first retry after a decline: qerd's minute guard (the receiver's floor). */
            const val FIRST_RETRY_MS = 60_000L

            /** The backoff's ceiling: the 6 h undecryptable floor. */
            const val MAX_RETRY_MS = 6 * 60 * 60_000L

            // 60 s << 9 = 8.5 h > 6 h: a step past it would only overflow the shift.
            private const val MAX_STEP = 9

            /** When a reset declined for the [declines]th time (1 the first) may run again after [now]: 60 s doubling to 6 h. */
            fun declineRetryAt(
                now: Long,
                declines: Int,
            ): Long = now + (FIRST_RETRY_MS shl (declines - 1).coerceIn(0, MAX_STEP)).coerceAtMost(MAX_RETRY_MS)
        }
    }

    /**
     * The declined holds of [restoreResetsAwaitingPq] ([RestoreRetry]), the only ones the periodic pass retries: it is not a
     * fourth trigger, so a hold never declined still waits for a pin, an accept or verify, or an unblock. In memory, as the
     * hold is; an entry whose hold has ended is dropped at the next pass.
     */
    private val restoreResetRetries = ConcurrentHashMap<String, RestoreRetry>()

    /** When the periodic pass may next retry [peerId]'s declined restore reset, or null when none is ([restoreResetRetries]). */
    internal fun restoreResetRetryAt(peerId: String): Long? = restoreResetRetries[peerId]?.notBefore

    /**
     * Whether this phone lost its state toward [peerId] outside the session set (contract §10, revision 4): a restore whose
     * reset is held ([restoreResetsAwaitingPq], in memory), or whose anchor is still armed (dgj2, persisted, so a restart
     * keeps it). The set's entry reads it; a peer answered since has its anchor disarmed by the reconcile.
     */
    internal suspend fun restoreStateLost(peerId: String): Boolean = peerId in restoreResetsAwaitingPq || scopeAnchors.armedUnlocked(peerId)

    /**
     * Sends the restore reset whose hold a trigger just took ([takeRestoreResetOwed]): the pin ([afterPqPin]) or a release
     * ([releaseRestoreReset]). The pqxdh contract §8, revision 38: a decline for a reason that will clear — our own reset
     * still inside its floor, no usable prekey, a failed send — keeps the hold, retried on the next trigger at once and on
     * each periodic pass from its retry-not-before, backing off from 60 s and doubling to 6 h
     * ([RestoreRetry.declineRetryAt]). A decline because a reset already went since
     * the restore ends the hold: that reset did the restore's job, and after revision 34's order it is the usual outcome.
     * Any other decline ends it too, as before (nothing a retry is owed for). Before this, the take dropped the reset for
     * good on any decline. [why] names the trigger in the log.
     */
    private suspend fun sendTakenRestoreReset(
        peerId: String,
        why: String,
    ) {
        val now = clock()
        val result =
            runCatchingUnlessCancelled {
                pipeline.sendSessionResetTyped(peerId, identity.nodeId(), now, RatchetSessions.ResetCause.AFTER_WIPE)
            }
        val holds =
            when (val sent = result.getOrNull()) {
                null -> {
                    Log.w(TAG, "session reset to $peerId $why failed: ${result.exceptionOrNull()?.message}")
                    true
                }

                InboundPipeline.ResetSend.Sent -> {
                    false
                }

                is InboundPipeline.ResetSend.Declined -> {
                    Log.i(TAG, "no session reset to $peerId $why: ${sent.reason}")
                    // A lock's declaration the group-only budget holds back waits on the same back-off as a missing prekey
                    // (the session-set contract's revisions 189 and 190).
                    sent.kind == InboundPipeline.ResetSend.Kind.FLOORED ||
                        sent.kind == InboundPipeline.ResetSend.Kind.NO_PREKEY ||
                        sent.kind == InboundPipeline.ResetSend.Kind.BUDGET_SPENT
                }
            }
        if (!holds) {
            restoreResetRetries.remove(peerId)
            return
        }
        val declines = (restoreResetRetries[peerId]?.declines ?: 0) + 1
        restoreResetRetries[peerId] = RestoreRetry(declines, RestoreRetry.declineRetryAt(now, declines))
        restoreResetsAwaitingPq += peerId
        Log.i(TAG, "session reset to $peerId held again (decline $declines)")
    }

    /**
     * The periodic pass over declined restore holds (the pqxdh contract §8, revision 38), from [pqRetryTick]: each hold whose
     * retry-not-before has come goes through [releaseRestoreReset] again, its gates included. Only a hold that has
     * already declined ([restoreResetRetries]); an entry whose
     * hold ended another way is dropped.
     */
    private suspend fun retryDeclinedRestoreResets() {
        val now = clock()
        restoreResetRetries.forEach { (peerId, retry) ->
            if (peerId !in restoreResetsAwaitingPq) {
                restoreResetRetries.remove(peerId)
                return@forEach
            }
            if (now < retry.notBefore) return@forEach
            runCatchingUnlessCancelled { releaseRestoreReset(peerId) }
                .onFailure { Log.w(TAG, "restore reset retry to $peerId failed: ${it.message}") }
        }
    }

    /**
     * The 60 s retry pass: the restore holds that declined for a reason that will clear ([retryDeclinedRestoreResets],
     * revision 38). The pass once also ran the owed downgrade retries, deleted with the owed downgrade reset (the session-set
     * contract §9, revision 57: a lock's refusal is the core's), and the smaller id's at-once `CTL_PQ_ROOT` re-roots,
     * deleted with the re-root (revision 186); what it still hosts keeps that cadence. Internal for the tests that drive one
     * round.
     */
    internal suspend fun pqRetryTick() {
        if (!pqOn()) return
        retryDeclinedRestoreResets()
    }

    /**
     * Re-seals our unacked DMs to [peerId] authored at or after [since] (our clock): the kind rule took the peer's
     * post-quantum init over our own classical one, under which those DMs went to a peer that refused them as a downgrade
     * (contract §8, revision 1, #83's loss). Same ids, the ordinary re-seal.
     */
    private suspend fun resealSince(
        peerId: String,
        since: Long,
    ) {
        reseal(unackedToReseal(peerId).filter { it.sentAt >= since }, peerId)
        // And our unacked edits made since (ADR 2026-12.awwd): sealed under the init the peer refused, like the DMs.
        resealEdits(unackedEditsToReseal(peerId).filter { (it.editSentAt ?: 0L) >= since })
    }

    /**
     * The `pqkeys` frame this phone answers an ask for [nodeId] with: our own published frame for our own id (the author is
     * the one certain holder, contract §5), else the frame kept for [nodeId]; each with its raw version, wrapped point to
     * point. Served whether post-quantum is on or off (a build may serve what it keeps); off, it keeps nothing.
     */
    internal suspend fun storedPqKeys(nodeId: String): StoredPqKeys? {
        if (nodeId == identity.nodeId()) {
            val own = identity.lastPublishedPqKeys() ?: return null
            return StoredPqKeys(WireEnvelope(relay = false, sig = own.sig, signed = own.signed), own.version)
        }
        val held = pqKeys.keys(nodeId) ?: return null
        return StoredPqKeys(WireEnvelope(relay = false, sig = held.sig, signed = held.signed), held.version)
    }

    /**
     * Whether this phone is ready toward [nodeId] (the pqxdh contract §7): post-quantum on and a verified KEM prekey held
     * from a `pqkeys` frame no older than [PqReadiness.PQ_PREKEY_MAX_AGE_MS]. Stage 3's seal gate.
     */
    internal suspend fun pqReady(nodeId: String): Boolean = PqReadiness.ready(pqOn(), pqKeys.keys(nodeId)?.version, clock())

    /**
     * Whether [nodeId] is locked: its ML-DSA key is pinned and it is in the keep set (contract §8, revision 10: a pinned
     * stranger isn't locked). Stage 3's downgrade gate. **Every send-side lock
     * check reads this (`peer_pq_pins`), never the profile row's bits**: the full-row `peers` writers (`ContactImporter`,
     * `AddContactViewModel`) read and write outside a transaction and can put back a row from before a profile landed,
     * so the row's `CAP_PQ` and ratchet bits are a hint, while the pin table only ever gains a pin (the security review).
     */
    internal suspend fun pqLocked(nodeId: String): Boolean = pqKeys.locked(nodeId) && pqKeepSet().keeps(nodeId)

    /**
     * The first mesh start after a backup restore (`SettingsStore.restorePending`, set into the settings
     * file by the restore itself). The database came back with its ratchet and sender-key tables empty and
     * the identity with the prekeys it had when the backup was made, so three things put this phone back
     * on speaking terms with everyone it knows:
     *
     * - a **fresh signed prekey**, whatever the newest one's age — the phone the backup came from may have
     *   minted ids past these since, and a peer holding one of those against a different public key would
     *   initiate to a key we do not have;
     * - a **profile bump** ([broadcastProfile]), so the fresh prekey and the restored name outrank whatever
     *   version the old phone last published — peers order profiles on that number, never on the frame's
     *   own time;
     * - a **session reset toward every peer whose session the restore wiped** ([wipedPeers],
     *   [InboundPipeline.sendSessionReset]): the receiver adopts the fresh init, re-seals its still-unacked DMs
     *   of the last 24 h under it and force-flushes its group seeds (`docs/FORWARD_SECRECY_RATCHET.md` §7).
     *   Without it a peer notices nothing until three of its frames fail to open and its own heuristic fires,
     *   six hours apart — for a device that just lost *every* session, that is the slow path. Peers we hold no
     *   prekey for decline here as they would anywhere; their next profile bootstraps the session the
     *   ordinary way. The direct contacts [wipedPeers] does not cover (card-, QR- or accept-only, no DM thread,
     *   no shared group) get theirs over the first live link instead, from the presence-key engine
     *   ([PresenceKeyEngine.onRestore], ADR 2026-11.xp6d): a flooded reset would list them to every relay.
     *
     * The resets go as [RatchetSessions.ResetCause.AFTER_WIPE] (ADR 2026-09.qerd). The transport is already up, so a peer's backlog
     * may have tripped the heuristic's own reset by now, or a group post may have opened a session with a
     * plain init; a second root inside the peer's one-minute floor is refused and strands the pair for hours.
     * A session found here was made since the wipe, so it gets only the reset marker under it, or nothing when
     * a reset already went. They go before the profile bump, whose arrival makes the peer flush its seeds
     * under whatever session it holds — ahead of the reset, that is the old one, and the flush floor then
     * holds back the forced flush the reset asks for.
     *
     * Runs once: the flag is cleared at the end, and the group chains re-mint on the next group send by
     * themselves (advance rule 5 in `docs/GROUP_FORWARD_SECRECY.md`).
     */
    private suspend fun finishRestore() {
        if (!settings.restorePending.first()) return
        // The marks went in at start ([markRestoreIfPending]). One that failed there is written now, late but before the
        // resets; one that fails again leaves the restore pending, so the next start tries it all again (revision 53
        // makes the marks law, and clearing the flag below would lose them for good).
        if (!restoreMarksWritten) {
            runRound({ Log.w(TAG, "restore marks failed again, the restore stays pending: ${it.message}") }) { markRestoreIfPending() }
            if (!restoreMarksWritten) return
        }
        val me = identity.nodeId()
        Log.i(TAG, "finishing a backup restore: fresh prekey, session resets, profile bump")
        identity.rotatePrekey(clock())
        val wiped = wipedPeers(me)
        // Before the resets, so the first scope derivation after them already holds each anchor (ADR 2026-11.dgj2), and only
        // for the wiped peers that are the person's contacts ([anchorTargets]). Every other row is disarmed: only this
        // restore decides which anchors it uses, whatever the file said.
        anchorPass.withLock { scopeAnchors.arm(anchorTargets(me) intersect wiped) }
        // The state-loss marks and option (d)'s record went in at start, before the transport ([markRestoreIfPending]).
        restoreReRoots.clear()
        // The direct contacts no flooded reset covers — card-, QR- or accept-only, no DM thread, no shared group — get
        // theirs over the first link instead (ADR 2026-11.xp6d, "Restore"): a flood would list them to every relay.
        presenceKeys?.let { engine -> directContacts?.let { engine.onRestore(it.read() - wiped - me) } }
        for (peer in wiped) {
            // A peer whose pinned profile carries CAP_PQ gets its reset once we are ready toward it, never a classical one
            // its lock may refuse (the pqxdh contract §8, revision 1): its `pqkeys` pin sends it ([afterPqPin]).
            if (restoreWaitsForPq(peer)) {
                restoreResetsAwaitingPq += peer
                Log.i(TAG, "session reset to $peer waits for its post-quantum keys")
                continue
            }
            pipeline.sendSessionReset(peer, me, clock(), RatchetSessions.ResetCause.AFTER_WIPE)?.let {
                Log.i(TAG, "no session reset to $peer: $it")
            }
        }
        // The restore minted a KEM prekey beside the X25519 one, so `pqkeys` is owed (the pqxdh contract §4): it goes
        // first and republishes the profile itself; otherwise the bump below does.
        if (!publishPqKeysIfOwed()) broadcastProfile()
        settings.clearRestorePending()
        // The reconcile the pending restore held back (a peer that answered meanwhile moves its anchor on now).
        runRound({ Log.w(TAG, "scope anchors failed: ${it.message}") }) { reconcileScopeAnchors() }
        // A reset from no session fires no root change (its before and after views both export nothing), so this is the
        // table's cue for the restore's scopes, the anchors among them, rather than the 60 s poll. After the flag clears:
        // [restoredDmRoots] gives nothing while the restore is pending, and a derivation then would find nothing new.
        scopeSync?.onScopeTableChanged()
    }

    /**
     * A restore's marks (the session-set contract §10 revisions 4 and 31, §3's option (d), revision 53), written at start
     * before the router, the planes and the transport run: no inbound frame of a peer the restore wiped can enter the set
     * or open on FSR §7 before its mark. Every wiped peer, contact or not, enters the set carrying the state loss, even
     * after a restart (dgj2 arms only the contacts, and the restore hold is in memory). The restored `identity.key`'s
     * answered inits go with each mark, read now within their 48 h, and only for wiped peers: the rest of the record is
     * dropped from the file too, off this thread through the writer ([AnsweredInitWriter.keepOnly]), so a peer the user
     * removed before the backup leaves nothing behind, nor in a backup taken next. Needs only the restored `knit.db`
     * ([wipedPeers]) and `identity.key`. Sets [restoreMarksWritten] once the marks are in, or when no restore is
     * pending; [finishRestore] redoes it otherwise. Idempotent: a re-mark restamps.
     */
    private suspend fun markRestoreIfPending() {
        restoreMarksWritten = false
        if (!settings.restorePending.first()) {
            restoreMarksWritten = true
            return
        }
        val wiped = wipedPeers(identity.nodeId())
        val now = clock()
        val answered =
            identity
                .answeredInits(now)
                .filter { it.alias.size == SessionId.SIZE && it.peerId in wiped }
                .groupBy({ it.peerId }, { SessionId.of(it.alias) })
        ratchet.markRestored(wiped, now, answered)
        restoreMarksWritten = true
        answeredInits?.keepOnly(wiped)
    }

    /**
     * A lost database key's marks (the session-set contract §3, revisions 176 and 183), written at start before the router, the
     * planes and the transport run, as a restore's are ([markRestoreIfPending]). The loss deleted `knit.db`, contacts and
     * pins included, and kept `identity.key`: its option (d) record, read for the loss's time ([LostDatabaseKey.marks]: 48 h
     * before it), is marked per peer with a state loss (revision 183) and no reset after the wipe: its declaration waits for
     * the peer's accept and `pqkeys`, then goes as v4. The marks wait for each
     * peer's entry, whatever brings it: a peer re-pinned by first use can enter on a re-served frame before any accept.
     * The mark ([DatabaseLossMark]) is cleared only once the marks commit. A start that fails to write them keeps it, so the
     * next start tries again (idempotent: a peer already marked or in the set is left as it is). Unlike a restore, whose
     * pending flag holds its finish until its marks are in, this run's transport then starts unmarked: a re-served answered
     * init can re-add its session until the next start, §13's known cost of a missing record. The database is open by
     * now: this manager's repositories opened it, and the open is what found the key lost and recorded it.
     */
    private suspend fun markLostKeyIfPending() {
        val loss = databaseLoss ?: return
        val lostAt = loss.lostAt() ?: return
        // The record read for the loss's time: 48 h before it, nothing ahead dropped (a clock stepped back since an answer).
        val marks = LostDatabaseKey.marks(identity.answeredInits(lostAt), lostAt)
        ratchet.markAnsweredBeforeLoss(marks, clock())
        loss.clear()
        Log.i(TAG, "lost database key: ${marks.values.sumOf { it.size }} answered init(s) marked toward ${marks.size} peer(s)")
    }

    /**
     * The session-set contract §6 (a restore declares a loss), across a restart: [restoreResetsAwaitingPq] is in memory, and
     * a restart changes nothing, so the start rebuilds it to what it held before. A held restore reset is a wiped peer's
     * whose pinned profile carries `CAP_PQ` and which hasn't entered the set yet: waiting for its `pqkeys`, taken and put
     * back on a decline that will clear, or past its pin and held by [restoreResetMayGo] until the keep set takes the peer
     * ([releaseRestoreReset]). So each peer holding a restore's own state-loss
     * mark ([RatchetSessions.markRestored], never a lost key's) with no set record and a `CAP_PQ` profile is held again,
     * never ourselves, and nothing while a restore is still pending ([finishRestore] holds then). A peer with a set record
     * has entered, and its debt or declaration lives on the record; a classical peer was never held (its reset went at
     * [finishRestore]), so none is held now, nor one whose classical reset went since the restore and which carries
     * `CAP_PQ` only since ([RatchetSessions.restoreMarkedOutsideTheSet] reads its `lastResetSentAt`). One
     * we are ready toward already met its pin, so its hold is also given a
     * retry entry due now: the periodic pass ([retryDeclinedRestoreResets]) releases it through [releaseRestoreReset], whose
     * gates decide as they did before the restart. The take's rule is unchanged: [restoreResetMayGo] (ADR 010's co-member rule,
     * otherwise the keep set), then the seal's readiness and consent. No clock and no timer: the marks'
     * 30-day sweep ends it.
     */
    private suspend fun rebuildRestoreHolds() {
        if (settings.restorePending.first() || !pqOn()) return
        val me = identity.nodeId()
        val now = clock()
        val held = ratchet.restoreMarkedOutsideTheSet(now).filter { peer -> peer != me && carriesPq(peer) }
        restoreResetsAwaitingPq += held
        held.filter { pqReady(it) }.forEach { restoreResetRetries.putIfAbsent(it, RestoreRetry(declines = 0, notBefore = now)) }
        if (held.isNotEmpty()) Log.i(TAG, "restore resets held again after a restart: ${held.size} peer(s)")
    }

    // Whether this start's restore marks are in ([markRestoreIfPending]); [finishRestore] holds the restore pending without.
    @Volatile
    private var restoreMarksWritten = false

    /**
     * Everyone a restore left without a session who could have sealed something to us under the old one: DM
     * peers, and the other members of every group we are in — seeds travel as control DMs over the pairwise
     * sessions, so a contact we share only a group with lost one too (#86).
     */
    private suspend fun wipedPeers(me: String): Set<String> =
        buildSet {
            messages.distinctConversations().filterTo(this) { Conversations.kindFor(it) == ConversationKind.DM }
            groups.active().flatMapTo(this) { GroupMembersStore.decode(it.members) }
            remove(me)
        }

    /** Tears down and re-establishes the transport (e.g. after Bluetooth toggles back on). */
    @WorkerThread
    override fun restart() {
        if (!started) return
        transport.stop()
        transport.start()
    }

    // No `started` gate: the hold is journaled, and the user may release it with the mesh off.
    override fun releaseInitiatorHold() = transport.releaseInitiatorHold()

    override suspend fun refusesRoomText(text: String): Boolean = isTextFlagged(text, "outgoing", isRoom = true)

    /**
     * Composes a chat message (optionally with an already-ingested image [attachment]), stores it
     * locally (unacked), and floods it to the mesh. The sender already holds the blob, so direct
     * neighbors will pull it by hash and it propagates outward from there.
     *
     * [recipientId] null sends to the broadcast room; a node id sends a 1:1 DM addressed to that
     * peer. A non-null [group] sends a group message (recipientId stays null) — the [GroupInfo] rides
     * on the frame so members can (re)build the group from it. All three still flood (no routing table
     * yet); only the addressed recipient(s) deliver/ack, while relays forward the frame untouched.
     *
     * In the Nearby room only, returns false without sending or storing anything if on-device content
     * filtering flags [text] as abusive (block-on-send); true once the message is stored locally and flooded.
     * A DM or a group message is never classified on the way out: its receivers screen it and hide it behind
     * their own Content filtering toggle (ADR 2026-10.9rh6). A room [attachment] was screened at ingest.
     *
     * `@Suppress("LongMethod")`: ktlint's one-arg-per-line wrapping of the room's and the sealed branch's
     * MessageEntity builds inflates the raw line count past detekt's LongMethod=60; the logic is two
     * straight-line branches, not complex. The sealed content is read off the row (`sealedContent`, #131).
     */
    @Suppress("LongMethod")
    override suspend fun sendChat(
        text: String,
        attachment: AttachmentStore.Ingested?,
        mentions: List<Mention>,
        recipientId: String?,
        group: GroupInfo?,
        replyTo: ReplyRef?,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
        frameId: String?,
        album: Album?,
    ): Boolean {
        val isRoom = recipientId == null && group == null
        val place = pictureAlbum(album, attachment)
        // Whoever built it, a frame carries only what the wire does not imply: English by an English reader costs 0.
        val langs = declared.normalized()
        if (isRoom && isTextFlagged(text, "outgoing", isRoom = true)) return false
        // Indexed by the caller against exactly this text (it rebases across its own trim): normalised, never shifted.
        val spans = StyleSpans.normalize(text, styles)
        val me = identity.nodeId()
        val id = mintedOrNew(frameId)
        val sentAt = clock()
        val conversationId = Conversations.idFor(me, recipientId, me, group?.id)

        // Broadcast room: plaintext (no fixed recipient set to encrypt to) — the legacy path, unchanged.
        if (isRoom) {
            // Declared by the sealed path's rule: a room post is never named, so only a large one says its size.
            val roomSize =
                attachment
                    ?.takeIf { BluetoothFetchGate.declaresSize(it.sizeBytes.toLong(), named = false) }
                    ?.sizeBytes
                    ?.toLong()
            val roomThumb = admittedThumb(attachment?.thumb, attachment?.hash, attachment?.mime)
            messages.save(
                MessageEntity(
                    id = id,
                    senderId = me,
                    recipientId = null,
                    conversationId = conversationId,
                    body = text,
                    sentAt = sentAt,
                    received = false,
                    mentions = MentionStore.encode(mentions),
                    attachmentHash = attachment?.hash,
                    attachmentMime = attachment?.mime,
                    // Set for symmetry with the sealed path below. The composer does not offer voice notes
                    // in the room (ADR 034), so in practice this is always null here.
                    voiceDurationMs = attachment?.voice?.durationMs,
                    voicePeaks = attachment?.voice?.peaks,
                    attachmentAnimated = attachment?.animated == true,
                    attachmentSticker = attachment?.sticker == true,
                    // The room's hash already is the plaintext's, so only the picker's own bytes are worth a
                    // column: they are how the same original, picked again, finds this post (ADR 2026-10.mptm).
                    attachmentSourceHash = attachment?.sourceHash,
                    attachmentSize = roomSize,
                    styles = StyleStore.encode(spans),
                    bodyLang = langs.lang,
                    authorReads = langs.reads,
                    // Local only: what the reader's language reads in place of a translated body (ADR 2026-10.t2h6).
                    draftTranslatedFrom = draftTranslatedFrom,
                ).withReply(replyTo)
                    .withVideo(attachment?.video)
                    .withAlbum(place),
            )
            // After the row, as a receiver's is (ADR 2026-11.sv25): our own bubble and nothing else reads it.
            keepOwnThumb(me, id, roomThumb, PreviewThumbs.Partition.PUBLIC)
            val content =
                ChatContent(
                    body = text,
                    mentions = mentions,
                    attachmentHash = attachment?.hash,
                    attachmentMime = attachment?.mime,
                    replyTo = replyTo,
                    // The room's two additive fields (ADR 2026-10.hmfe): the declared size "Ask before large Bluetooth
                    // downloads" judges (ADR 2026-10.js2p), and a video's description for its bubble.
                    attachmentSize = roomSize,
                    video = attachment?.video,
                    // Cleartext in the room like the body (ADR 2026-10.p95v); absent while empty.
                    styles = spans,
                    // Cleartext in the room too (ADR 2026-10.t2h6's 2026-10-29 amendment); absent while implied.
                    lang = langs.langIndex,
                    reads = langs.readsIndex,
                    // Cleartext and signed like the rest of the post (ADR 2026-11.sv25); absent unless it is a picture's.
                    thumb = roomThumb,
                    // Likewise (ADR 2026-12.tpnz); absent on a picture posted alone.
                    al = place?.toWire(),
                )
            originateSigned(chatEnvelope(id, me, sentAt, recipientId = null, group = null, content))
            return true
        }

        // DM or group: end-to-end encrypt. The attachment (if any) is encrypted to its own key and
        // re-addressed by its ciphertext hash; body/mentions/attachment refs go into the sealed content.
        val sealedAttachment = attachment?.let { sealAttachment(it) }
        // Our own plaintext copy, built before the seal because the sealed content is read off it
        // ([sealedContent], the one builder this and [resealAndFlood] share — #131). Saved below regardless, so the
        // sender always sees their message.
        val row =
            MessageEntity(
                id = id,
                senderId = me,
                recipientId = recipientId,
                conversationId = conversationId,
                body = text,
                sentAt = sentAt,
                received = false,
                mentions = MentionStore.encode(mentions),
                attachmentHash = sealedAttachment?.hash,
                attachmentMime = attachment?.mime,
                attachmentKey = sealedAttachment?.key,
                // A voice note's duration/waveform, derived at ingest and written here rather than by the
                // composer: the row records the *ciphertext* hash, so a caller keying off the plaintext one
                // it staged would update nothing. The recipient derives the identical pair from the same
                // bytes when the blob lands (InboundPipeline.onObtained) — neither value is on the wire.
                voiceDurationMs = attachment?.voice?.durationMs,
                voicePeaks = attachment?.voice?.peaks,
                // A file's name and its plaintext length — the two facts a file bubble needs and cannot
                // read off the bytes. Null for an image or a voice note, whose bubbles describe themselves,
                // so an ordinary photo frame is byte-for-byte what it was before ADR 2026-09.qq2r — unless it is
                // large enough for a recipient's "Ask before large Bluetooth downloads" to gate it, which judges
                // the declared size alone (ADR 2026-10.js2p). They come off the sealed content on the receiving
                // side and off the staged ingest here, and are written against the same ciphertext hash for the
                // same reason.
                attachmentName = attachment?.name,
                attachmentSize =
                    attachment
                        ?.takeIf { BluetoothFetchGate.declaresSize(it.sizeBytes.toLong(), named = it.name != null) }
                        ?.sizeBytes
                        ?.toLong(),
                // Read off the frames at ingest, and by the recipient off the same bytes when they land.
                attachmentAnimated = attachment?.animated == true,
                attachmentSticker = attachment?.sticker == true,
                // The plaintext's own name beside the ciphertext's, and the picker's bytes when ingest changed them:
                // what a later forward or repeat of this file finds it by (ADR 2026-10.mptm). A key-less forward of a
                // room picture already names its plaintext, so it records none.
                attachmentPlainHash = attachment?.hash?.takeIf { sealedAttachment?.key != null },
                attachmentSourceHash = attachment?.sourceHash,
                pendingKey = false,
                // Sealed off the row with the rest ([sealedContent]); the shell below never carries them.
                styles = StyleStore.encode(spans),
                bodyLang = langs.lang,
                authorReads = langs.reads,
                // Local only, never framed: the frame reads the declared pair alone (ADR 2026-10.t2h6).
                draftTranslatedFrom = draftTranslatedFrom,
                // Its first copy's stamp; a later copy raises it (`resealAndFlood`, the session-set contract §6, revision 81).
                frameSentAt = sentAt,
            ).withReply(replyTo)
                // A video's duration, size and poster, sealed with the rest (ADR 2026-10.hmfe).
                .withVideo(attachment?.video)
                // The album this picture went in, sealed with the rest off the row (ADR 2026-12.tpnz).
                .withAlbum(place)
        // The piggyback (ADR 054): a DM to a peer that reads inline acks carries the receipts we still owe
        // it for DMs that came over the board, in place of a standalone tick that would cost ~3 s of LoRa
        // air. Attached only in the v2 arm of the seal; a v1 fallback or a parked DM gives them back.
        val inlineAcks =
            inlineAcksFor(recipientId, group, text, spans, langs, replying = replyTo != null, attached = attachment != null)
        val inlineIds = inlineAcks.ids
        // Read receipts (ADR 2026-11.z6jw): owed reads toward this recipient ride the signed copy as more inline acks, the
        // mask over the whole list; the compact copy keeps only the LoRa-held acks, with a mask of its own.
        val inline = inlineReadsFor(recipientId, group, inlineIds)
        // The picture's thumb ingest computed (ADR 2026-11.sv25); the row holds none, so the store below is what every later
        // seal of this DM reads it back from.
        val thumb = admittedThumb(attachment?.thumb, sealedAttachment?.hash, attachment?.mime)
        val userConsents = userConsentsTo(recipientId, group)
        // Read before the row is saved: the DM that brings its peer into the keep set (§6) sends what waited (revision 173).
        val entering = enteringByDm(recipientId, userConsents)
        val sealing =
            sealEnvelopeFor(
                id,
                me,
                sentAt,
                recipientId,
                group,
                row.sealedContent(thumb),
                inline.signedAcks,
                inline.signedMask,
                userConsents = userConsents,
            )
        val seal = (sealing as? ChatSealing.Sealed)?.seal
        releaseUncarriedReads(inline, seal?.envelope)
        if (inlineIds.isNotEmpty() && recipientId != null) {
            val carried = seal != null && EncEnvelope.isDmRatchetVersion(seal.envelope.v)
            if (carried) {
                metrics.onReceiptCoalesced(inlineAcks.dmAll.size)
                onDmAcksInlined?.invoke(recipientId, inlineAcks.dmAll)
                metrics.onReceiptRidden(inlineAcks.room.size)
                ackSync.rode(inlineAcks.room)
            } else {
                // Each part goes back to the hold that owns it. A room ack must never land in [dmAcks]:
                // that hold *originates* what it still holds when the debounce runs out, which is the
                // custody row the ride exists to avoid (ADR 2026-09.aa27); nor a ride-only DM ack in its timed
                // hold, which would tick it again on the timer against a board it already failed to reach.
                dmAcks.giveBack(recipientId, inlineAcks.dm)
                dmAcks.giveBackRiding(recipientId, inlineAcks.dmRiding)
                ackSync.giveBackRiding(recipientId, inlineAcks.room)
            }
        }
        // Persist our own plaintext copy regardless, so the sender always sees their message ([saveUnsealed] for one that
        // did not seal). A DM sealed inside a session its recipient already confirmed says so on its row (#301): that peer
        // answers it sealed. The thumb is kept beside any saved row, a parked one too, so its later seal carries it.
        if (seal == null) {
            val saved = saveUnsealed(row, sealing, group)
            if (saved) keepOwnThumb(me, id, thumb, PreviewThumbs.Partition.PRIVATE)
            return saved
        }
        // The seal's stamp is the DM's written time and its first copy's (the session-set contract §8, revision 147): a set
        // peer's draw, so the first flight carries no `ot`; toward anyone else the [sentAt] it was sealed with.
        val stamped = row.copy(sentAt = seal.sentAt, frameSentAt = seal.sentAt)
        messages.save(stamped.copy(pendingKey = false, sealedConfirmed = seal.confirmed))
        keepOwnThumb(me, id, thumb, PreviewThumbs.Partition.PRIVATE)
        val envelope = seal.envelope
        if (recipientId != null && group == null) {
            wantCommonsIntro(recipientId)
            onAuthoredDm(recipientId)
        }
        // Expose the (ciphertext) attachment hash — and ONLY the hash — in the cleartext frame alongside the
        // sealed content, so a relaying carrier, blind to the encrypted refs, can still custody the blob.
        // The mime stays sealed in MessageContent (ADR 035): custody addresses bytes by hash and never needed
        // the type, so publishing it only told a carrier whether this was a photo or a voice note. The
        // decryption key is sealed there too, and a fresh per-send key means the ciphertext hash never
        // correlates identical images across sends — so this leaks only "this message carries ~N opaque bytes".
        var sent = false
        try {
            originateSigned(
                chatEnvelope(
                    id,
                    me,
                    seal.sentAt,
                    recipientId,
                    group,
                    ChatContent(
                        enc = envelope,
                        attachmentHash = sealedAttachment?.hash,
                    ),
                ),
            )
            sent = true
        } finally {
            tellInlineReads(recipientId, inline, envelope, seal.rootTag, sent)
        }
        offerChatLoraDirect(
            stamped,
            group,
            envelope,
            inlineIds,
            inline.compactRead,
            loraHeld = inlineAcks.dmAll,
            loraRiding = inlineAcks.dmRiding,
        )
        // After the DM's own frame, which carries any declaration its seal minted: what waited goes behind it.
        sendWhatWaitedOnConsent(setOfNotNull(entering))
        return true
    }

    override suspend fun editMessage(
        messageId: String,
        text: String,
        mentions: List<Mention>,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
    ): EditOutcome = sendEdit(messageId, text, mentions, styles, declared, draftTranslatedFrom)

    /**
     * Edits our own message [messageId] to [text] (ADR 2026-12.awwd). Only one [EditRules.canEdit] allows — ours, a DM's
     * or a group's words, inside the 24 h window, edited fewer than ten times — to words [EditRules.editableBody] accepts
     * within [TextLimits.MESSAGE] that differ from what it shows. A DM or group message is never classified on the way out
     * (ADR 2026-10.9rh6), so neither is its edit: its receivers screen the new words as they screen a message.
     *
     * A message that never left ([MessageEntity.pendingKey]) is rewritten in place: nobody saw the old words, so there is
     * no edit, no mark and no frame. Otherwise our row takes the edit first ([MessageRepository.applyOwnEdit], numbered one
     * past the row's, guarded so a racing second edit is a no-op), then the edit frame goes out ([sendEditFrame]) under a
     * fresh id and our clock, the two every re-send of it keeps.
     */
    @Suppress("ReturnCount") // a refusal ladder
    internal suspend fun sendEdit(
        messageId: String,
        text: String,
        mentions: List<Mention>,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
    ): EditOutcome {
        val me = identity.nodeId()
        val now = clock()
        var row = messages.find(messageId) ?: return EditOutcome.Refused
        if (!EditRules.canEdit(row, me, now)) return EditOutcome.Refused
        if (!EditRules.editableBody(text) || text.length > TextLimits.MESSAGE) return EditOutcome.Refused
        val langs = declared.normalized()
        val spans = StyleStore.encode(StyleSpans.normalize(text, styles))
        val tagged = MentionStore.encode(mentions)
        if (text == row.body && spans == row.styles && tagged == row.mentions) return EditOutcome.Unchanged
        if (row.pendingKey) {
            if (messages.rewriteUnsent(row, text, spans, tagged, langs.lang, langs.reads, draftTranslatedFrom)) return EditOutcome.Rewritten
            // It left between the read and the rewrite: an edit like any other.
            row = messages.find(messageId) ?: return EditOutcome.Refused
        }
        val write =
            MessageRepository.EditWrite(
                messageId = row.id,
                senderId = me,
                body = text,
                styles = spans,
                mentions = tagged,
                bodyLang = langs.lang,
                authorReads = langs.reads,
                editSeq = row.editSeq + 1,
                editSentAt = now,
                editedAt = now,
                editId = FrameId.new(),
            )
        if (!messages.applyOwnEdit(write, draftTranslatedFrom, row.conversationId)) return EditOutcome.Refused
        val edited = messages.find(messageId) ?: return EditOutcome.Refused
        // Replies quoting it keep the words they answered, here as on every receiver (ADR 2026-12.awwd's quote amendment).
        sendEditFrame(edited, firstFlight = true, compact = true)
        return EditOutcome.Sent
    }

    /**
     * The edit frame for [row]'s current edit (ADR 2026-12.awwd): an ordinary sealed `chat` under the edit's own id and
     * stamp ([MessageEntity.editId], [MessageEntity.editSentAt]), its content [editContent]. A DM seals through
     * [sealEnvelopeFor] as a message does (v3/v2/v1 per peer; Keyless leaves it for [flushPendingFor]); a group through the
     * group form or its v1 fallback, to the group as held now. With [compact], a DM's compact LoRa copy goes beside it, as a
     * message's does; never on a re-send, which repairs the ratchet and never rode the compact leg. No row is written: the
     * row took the edit before the first send. True when a frame went out.
     */
    private suspend fun sendEditFrame(
        row: MessageEntity,
        // Whether this edit's id has never gone out (the edit's own send, or one that waited for a key): every other send is
        // a re-send, which seals as [resealAndFlood]'s re-seals do (`resend`).
        firstFlight: Boolean,
        compact: Boolean,
    ): Boolean {
        val me = identity.nodeId()
        val editId = row.editId ?: return false
        val sentAt = row.editSentAt ?: return false
        if (row.senderId != me || row.editSeq !in 1..EditRules.MAX_EDITS) return false
        val recipientId = row.recipientId
        val group = if (recipientId == null) heldGroupInfo(row.conversationId) ?: return false else null
        val content = editContent(row)
        val sealing = sealEnvelopeFor(editId, me, sentAt, recipientId, group, content, resend = !firstFlight)
        val seal = (sealing as? ChatSealing.Sealed)?.seal
        if (seal == null) {
            // Left unsent ([MessageEntity.editSent]): [flushPendingFor] sends it once someone it can be sealed to is pinned.
            Log.w(TAG, "edit ${editId.take(GROUP_LOG_CHARS)} of ${row.id.take(GROUP_LOG_CHARS)} not sealed yet")
            return false
        }
        // The stamp the seal went out on: a set peer's seal draws its own and binds its AAD to it (the session-set contract
        // §8, revision 147), as [sendChat] and [resealAndFlood] carry it. The row's `editSentAt`, read before the seal, failed
        // every set peer's AEAD.
        val stamp = seal.sentAt
        originateSigned(chatEnvelope(editId, me, stamp, recipientId, group, ChatContent(enc = seal.envelope)))
        // Marked only once it went, as flushPendingFor's resealAndFlood → clearPending: a crash in between re-sends it, and
        // the reader absorbs that (same edit id and number).
        messages.markEditSent(editId, me)
        if (compact && recipientId != null) offerLoraDirect(recipientId, editId, stamp, content, DirectKind.MESSAGE)
        return true
    }

    /**
     * What the edit frame of [row]'s current edit seals (ADR 2026-12.awwd): its words, styles, mentions and declared
     * languages as the row holds them now, a `replyTo` naming the row with an empty author and snippet (what an older
     * build stores as a reply quoting the message it corrects), and `ed`, the edit's number. Never an attachment, a thumb
     * or a video. The only builder of an `ed` frame: [sealedContent] never sets it.
     */
    private fun editContent(row: MessageEntity): MessageContent {
        val declared = DeclaredLangs.of(row.bodyLang, row.authorReads)
        return MessageContent(
            body = row.body,
            mentions = MentionStore.decode(row.mentions),
            replyTo = ReplyRef(messageId = row.id, authorId = row.senderId, author = "", snippet = ""),
            styles = StyleStore.decode(row.styles),
            lang = declared.langIndex,
            reads = declared.readsIndex,
            ed = row.editSeq.toLong(),
        )
    }

    /** Our DMs to [recipientId] whose current edit no receipt acknowledged, edited inside [RESEAL_WINDOW_MS]; none if blocked. */
    private suspend fun unackedEditsToReseal(recipientId: String): List<MessageEntity> {
        if (recipientId in settings.blockedNodeIds.first()) return emptyList()
        return messages.unackedEditsTo(recipientId, identity.nodeId(), since = clock() - RESEAL_WINDOW_MS)
    }

    /** Re-sends [rows]' current edits to [recipientId] under their own ids and stamps, sealed on the root found now. */
    private suspend fun resealEdits(rows: List<MessageEntity>) {
        rows.forEach { row -> sendEditFrame(row, firstFlight = false, compact = false) }
    }

    /**
     * [album] when [attachment] is a picture (ADR 2026-12.tpnz), as every receiver's door admits a tag; null otherwise, so
     * anything else goes as sent alone.
     */
    private fun pictureAlbum(
        album: Album?,
        attachment: AttachmentStore.Ingested?,
    ): Album? = album?.takeIf { attachment?.mime?.startsWith("image/") == true }

    /**
     * [recipientId] when the DM the user is sending ([userConsents]: a DM to a peer outside `blockedNodeIds`) brings it
     * into the keep set
     * (the session-set contract §6: written to), read before the row is saved; null when it is already in it. The reply to
     * a request is the case: once its DM is out, what waited on the peer's consent goes ([sendWhatWaitedOnConsent],
     * revision 173).
     */
    private suspend fun enteringByDm(
        recipientId: String?,
        userConsents: Boolean,
    ): String? = recipientId?.takeIf { userConsents && !pqKeepSet().keeps(it) }

    /**
     * Whether the DM the user is sending to [recipientId] is its own consent at its seal (the session-set contract §6,
     * revision 170): a DM, toward a peer outside `blockedNodeIds`. The row the keep set would count is saved only after
     * the seal.
     */
    private suspend fun userConsentsTo(
        recipientId: String?,
        group: GroupInfo?,
    ): Boolean = group == null && recipientId != null && recipientId !in settings.blockedNodeIds.first()

    /**
     * Holds our own message's [thumb] under [id] once its row is saved (ADR 2026-11.sv25): what our bubble draws, and what
     * every later seal of a DM reads back (`sealedContent`), since the row holds none. Nothing for a message without one.
     */
    private fun keepOwnThumb(
        me: String,
        id: String,
        thumb: Thumb?,
        partition: PreviewThumbs.Partition,
    ) {
        if (thumb != null) previewThumbs.putIfAbsent(me, id, thumb, partition)
    }

    /**
     * The reads a DM to [recipientId] carries (ADR 2026-11.z6jw): the signed copy's inline acks — the LoRa-held ones
     * ([inlineIds]) then owed reads as riders, only toward a peer that reads inline acks and a read mask — and the mask
     * over them; the compact copy's read set over [inlineIds] alone. Nothing for a group, or an author who reads no mask.
     */
    private suspend fun inlineReadsFor(
        recipientId: String?,
        group: GroupInfo?,
        inlineIds: List<String>,
    ): InlineReads {
        if (recipientId == null || group != null) return InlineReads(inlineIds)
        val caps = peers.find(recipientId)?.capabilities
        if (!ReadRiding.readsMask(caps) || (caps ?: 0L) and Protocol.CAP_INLINE_ACK == 0L) return InlineReads(inlineIds)
        val riders = readSync.takeRiders(recipientId, caps, MAX_READ_RIDERS, exclude = inlineIds)
        val signedAcks = inlineIds + riders
        val read = readSync.readSet(caps, signedAcks).orEmpty()
        return InlineReads(
            signedAcks = signedAcks,
            signedMask = if (signedAcks.isEmpty()) null else ReadMask.encode(signedAcks, read),
            riders = riders,
            read = read,
            compactRead = read.intersect(inlineIds.toSet()),
        )
    }

    /** Whether [envelope] carried [inline]'s signed acks: a DM ratchet seal with any acks to carry. */
    private fun carriesReads(
        inline: InlineReads,
        envelope: EncEnvelope?,
    ): Boolean = envelope != null && EncEnvelope.isDmRatchetVersion(envelope.v) && inline.signedAcks.isNotEmpty()

    /** A seal that fell short of the DM ratchet arm (or none at all) carries no read: its riders go back, still owed. */
    private fun releaseUncarriedReads(
        inline: InlineReads,
        envelope: EncEnvelope?,
    ) {
        if (!carriesReads(inline, envelope)) readSync.giveBack(inline.riders)
    }

    /**
     * After the DM's hand-off (ADR 2026-11.z6jw): originated `relay = true` and sealed under [rootTag], the reads whose bits
     * it carries are told now; anything else gives the riders back, still owed.
     */
    private suspend fun tellInlineReads(
        recipientId: String?,
        inline: InlineReads,
        envelope: EncEnvelope?,
        rootTag: Long?,
        sent: Boolean,
    ) {
        if (!carriesReads(inline, envelope)) return // already given back
        if (!sent || recipientId == null || rootTag == null) {
            readSync.giveBack(inline.riders)
            return
        }
        val told = inline.read.intersect(inline.signedAcks.take(ReadMask.MAX_IDS).toSet())
        readSync.giveBack(inline.riders - told)
        readSync.told(recipientId, told, rootTag, riders = inline.riders.size)
    }

    /** [inlineReadsFor]'s answer; the defaults are a DM with no reads to carry. */
    private class InlineReads(
        val signedAcks: List<String>,
        val signedMask: Long? = null,
        val riders: List<String> = emptyList(),
        val read: Set<String> = emptySet(),
        // Null: the compact copy carries no mask (an author who reads none).
        val compactRead: Set<String>? = null,
    )

    /**
     * The compact copy of a DM [sendChat] just sealed, for the LoRa plane (ADR 2026-10.x9fa): beside the signed one and
     * never instead of it, under the same id and stamp, with the content the signed copy sealed — the inline acks
     * included when its v2/v3 arm carried them, which is the only arm that does. [loraHeld] are the ones the coalescer
     * held for the board: shed to fit, they go back to it ([offerLoraDirect]), the [loraRiding] among them to its ride-only
     * hold.
     */
    @Suppress("LongParameterList")
    private suspend fun offerChatLoraDirect(
        row: MessageEntity,
        group: GroupInfo?,
        envelope: EncEnvelope,
        inlineIds: List<String>,
        // The read marks among [inlineIds] (ADR 2026-11.z6jw), null toward an author who reads no mask.
        read: Set<String>? = null,
        loraHeld: List<String>,
        loraRiding: List<String> = emptyList(),
    ) {
        val recipientId = row.recipientId
        if (recipientId == null || group != null) return
        val carried = EncEnvelope.isDmRatchetVersion(envelope.v) && inlineIds.isNotEmpty()
        val rm = if (carried) read?.let { ReadMask.encode(inlineIds, it) } else null
        val content = row.sealedContent(previewThumbs.get(row.senderId, row.id)).copy(acks = inlineIds.takeIf { carried }, rm = rm)
        offerLoraDirect(
            recipientId,
            row.id,
            row.sentAt,
            content,
            DirectKind.MESSAGE,
            loraHeld = loraHeld.takeIf { carried }.orEmpty(),
            loraRiding = loraRiding.takeIf { carried }.orEmpty(),
        )
    }

    /** Builds a [FrameType.CHAT] routing envelope wrapping the given [content] payload. */
    private fun chatEnvelope(
        id: String,
        senderId: String,
        sentAt: Long,
        recipientId: String?,
        group: GroupInfo?,
        content: ChatContent,
    ): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.CHAT,
            id = id,
            senderId = senderId,
            sentAt = sentAt,
            recipientId = recipientId,
            group = group,
            payload = WireCodec.encodePayload(content),
        )

    /**
     * What [sealEnvelopeFor] sealed, and whether it was a DM sealed inside a ratchet session its recipient had already
     * confirmed ([RatchetSessions.TaggedSeal.confirmed], read under the seal's own lock). False for every other form: a
     * group, a v1 wrap, a first contact or our own unanswered reset.
     */
    private class ChatSeal(
        val envelope: EncEnvelope,
        val confirmed: Boolean,
        // The stamp it went out on: a set peer's seal's draw (the session-set contract §8, revision 147), else the caller's.
        val sentAt: Long,
        // The root a DM ratchet seal committed under (what a read it carries is told under); null for every other form.
        val rootTag: Long? = null,
    )

    /**
     * [sendChat]'s end for [row] when [sealing] sealed nothing. No recipient's key is known yet: the row is saved, a DM
     * flagged pendingKey so handleProfile retransmits it when the recipient's profile (carrying the key) arrives, a group
     * message unsent, and the send counts as taken. A group gone or left by the seal ([ChatSealing.GroupGone], the
     * departure guard) saves nothing — its thread is gone — and the send is refused; a group carries no inline acks or
     * reads to give back.
     */
    private suspend fun saveUnsealed(
        row: MessageEntity,
        sealing: ChatSealing,
        group: GroupInfo?,
    ): Boolean {
        if (sealing == ChatSealing.GroupGone) {
            Log.w(TAG, "group of chat ${row.id} gone or left by its seal; not saved, not sent")
            return false
        }
        messages.save(row.copy(pendingKey = group == null, sealedConfirmed = false))
        Log.w(TAG, "no known keys for recipient(s) of chat ${row.id}; not flooded yet")
        return true
    }

    /** What [sealEnvelopeFor] made of one chat. */
    private sealed interface ChatSealing {
        class Sealed(
            val seal: ChatSeal,
        ) : ChatSealing

        /** Nobody addressable holds a key. */
        data object Keyless : ChatSealing

        /** The group was gone or left by the seal: nothing is saved or sent. */
        data object GroupGone : ChatSealing
    }

    /**
     * The seal chokepoint for every encrypted chat (compose-time [sendChat] and flush-time
     * [flushPendingFor]). A DM to a ratchet-capable peer — pinned profile advertising
     * [Protocol.CAP_RATCHET], both on one signed frame with any prekey — goes **v2** (the epoch-ratchet
     * session, created on first use); a group whose every member is ratchet-eligible goes **v2 group form**
     * (the sender-key chain, minted on first use, its seed distributed pairwise before the frame
     * floods); everything else takes the v1 static per-recipient wrap. An eligible seal can still fall
     * back to v1 (peer downgraded mid-session; a member's seed unsendable), which every build reads.
     * [ChatSealing.Keyless] means nobody addressable holds a key at all — the caller parks the DM pendingKey;
     * [ChatSealing.GroupGone], that the group was gone or left by the seal ([sealGroupRatchet]'s departure guard), and
     * the caller neither saves nor sends.
     */
    private suspend fun sealEnvelopeFor(
        id: String,
        me: String,
        sentAt: Long,
        recipientId: String?,
        group: GroupInfo?,
        content: MessageContent,
        // Receipts to carry inline (ADR 054) — v2 DM arm only; every other form seals [content] as given.
        inlineAcks: List<String> = emptyList(),
        // Their read mask (ADR 2026-11.z6jw), with them and only with them.
        readMask: Long? = null,
        // Whether [id] has gone out before ([resealAndFlood]'s re-seals): its seal never mints a declaration (revision 168).
        resend: Boolean = false,
        // [sendChat]'s DM toward a peer outside `blockedNodeIds`: its own consent at a set peer's seal
        // ([sealDmRatchet], revision 170).
        userConsents: Boolean = false,
    ): ChatSealing {
        val thread = group?.id ?: recipientId.orEmpty()
        val aad = MessageCrypto.header(id, me, sentAt, thread)
        if (group == null && recipientId != null && recipientId != me) {
            val acks = inlineAcks.takeIf { it.isNotEmpty() }
            // Toward a set peer the seal draws the frame's stamp under its lock (the session-set contract §8, revision 147),
            // so the AAD is built from that draw; toward anyone else from [sentAt], as before.
            val dmAad = RatchetSessions.SealAad(sentAt, id) { MessageCrypto.header(id, me, it, thread) }
            val dmContent = content.copy(acks = acks, rm = readMask.takeIf { acks != null })
            sealDmRatchet(recipientId, dmContent, dmAad, resend, userConsents)?.let {
                return ChatSealing.Sealed(it)
            }
        }
        var v1Group = group
        if (group != null && recipientId == null) {
            when (val sealing = sealGroupRatchet(group, me, content, aad)) {
                is GroupSealing.Sealed -> return ChatSealing.Sealed(ChatSeal(sealing.env, confirmed = false, sentAt = sentAt))

                GroupSealing.Gone -> return ChatSealing.GroupGone

                // The v1 wrap goes to the roster the seal read, never to [group] as the caller read it (the departure guard).
                is GroupSealing.Unsealed -> v1Group = group.copy(members = sealing.others)
            }
        }
        val sealed =
            if (v1Barred(
                    recipientId,
                    group,
                    me,
                )
            ) {
                null
            } else {
                messageCrypto.seal(content.encode(), aad, recipientBundles(recipientId, v1Group, me))
            }
        return sealed?.let { ChatSealing.Sealed(ChatSeal(it, confirmed = false, sentAt = sentAt)) } ?: ChatSealing.Keyless
    }

    /**
     * The lock (the pqxdh contract §8, revision 1): never the v1 wrap to a DM peer whose post-quantum key is pinned. Its DM
     * waits pendingKey ([ChatSealing.Keyless]) — a new init needs readiness, which the `pqkeys` want brings — and is flushed
     * on the pin ([afterPqPin]). A group's v1 wrap is still allowed: a group with a pre-ratchet member stays classical.
     */
    private suspend fun v1Barred(
        recipientId: String?,
        group: GroupInfo?,
        me: String,
    ): Boolean {
        val dm = group == null && recipientId != null && recipientId != me
        // A set peer's DM waits too (the session-set contract §1): with no session to seal under, a set phone holds the DM
        // and never sends it outside the set, whatever its pins and keep set read now.
        return dm && (pqLocked(checkNotNull(recipientId)) || ratchet.isInSet(recipientId))
    }

    /**
     * [sealEnvelopeFor]'s DM ratchet arm: v2 (v3 where the peer reads it) under the session with [recipientId], created on
     * first use, with whether that session was already confirmed. Null — the caller takes the v1 wrap — for a peer whose
     * pin lacks a bundle or [Protocol.CAP_RATCHET], or when the seal itself cannot run.
     *
     * [resend]: the frame's id has gone out before (a re-seal, its second pass, a marked id at start). Toward a set peer whose
     * start would then be flagged, the seal mints the declaration first in a ctl-1 frame of its own under a fresh id, floods
     * it, and seals the re-send under it (the session-set contract §6, revision 168, [floodDeclarationFirst]).
     *
     * [userConsents]: the DM the user is sending, toward a peer outside `blockedNodeIds`. Toward a set peer it counts
     * as consent at its own
     * seal (the session-set contract §6, revision 170), so a start the core would flag goes for it even toward a peer
     * outside the keep set: its row, which the keep set reads, is stored only after this seal. A flushed DM's row is
     * stored by then, and every other frame reads the keep set as it stands.
     */
    private suspend fun sealDmRatchet(
        recipientId: String,
        content: MessageContent,
        aad: RatchetSessions.SealAad,
        resend: Boolean = false,
        userConsents: Boolean = false,
    ): ChatSeal? {
        val peer = peers.find(recipientId)
        val bundle = peer?.pubKey?.let { PublicKeyBundle.decode(it) }
        if (bundle == null || (peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L) return null
        val (plaintext, scheme) = content.sealBytes(peer.readsCryptoV3())
        val now = clock()
        val me = identity.nodeId()
        val sealed =
            ratchet.sealDmTagged(
                recipientId,
                bundle.dhPublicKey(),
                ratchetPrekeyOf(peer),
                plaintext,
                aad,
                now,
                scheme,
                named = content::encode,
                declareFirst = if (resend) declarationFrame(recipientId, me, now) else null,
                userConsents = userConsents,
            )
        if (sealed == null) {
            metrics.onDmSealedV1Fallback()
            return null
        }
        metrics.onDmSealedV2()
        if (sealed.envelope.v == EncEnvelope.VERSION_DM_V3) metrics.onDmSealedV3()
        return ChatSeal(sealed.envelope, sealed.confirmed, sealed.sentAt, sealed.rootTag)
    }

    /**
     * A re-send's frame for a declaration of its own ([RatchetSessions.DeclarationFrame], the session-set contract §6,
     * revision 168): a `CTL_SESSION_RESET` under a fresh id, flooded as [InboundPipeline.sendSessionResetTyped] floods a
     * minted declaration, before the re-send behind it. The seal uses it only when the re-send would start a flagged
     * session; its id is the declaration's frame a restore's anchor takes (§11).
     */
    private fun declarationFrame(
        peerId: String,
        me: String,
        now: Long,
    ): RatchetSessions.DeclarationFrame {
        val id = FrameId.new()
        return RatchetSessions.DeclarationFrame(
            aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, peerId) },
            plaintext = MessageContent(body = "", ctl = MessageContent.CTL_SESSION_RESET).encode(),
            flood = { envelope, sentAt -> floodDeclarationFirst(peerId, id, me, sentAt, envelope) },
        )
    }

    /** Floods a re-send's own declaration ([declarationFrame]) under [id], as a reset frame: custodied and spool-eligible. */
    private suspend fun floodDeclarationFirst(
        peerId: String,
        id: String,
        me: String,
        sentAt: Long,
        envelope: EncEnvelope,
    ) {
        Log.i(TAG, "session set: declared a loss to $peerId ahead of a re-send, in frame $id (contract §6)")
        originateSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = sentAt,
                recipientId = peerId,
                payload = WireCodec.encodePayload(ChatContent(enc = envelope)),
            ),
        )
    }

    /** What [sealGroupRatchet] made of one group frame. */
    private sealed interface GroupSealing {
        /** Sealed in the group form; any seed it minted went out first. */
        class Sealed(
            val env: EncEnvelope,
        ) : GroupSealing

        /**
         * Not sealed in the group form: the chat path wraps v1 to [others] (the members other than us, as the group's row
         * held them at the seal, never the caller's stale [GroupInfo]); a ctl sends nothing.
         */
        class Unsealed(
            val others: List<String>,
        ) : GroupSealing

        /** The group was gone or left by the seal: nothing is sent, in no form (the crypto review of 2026-11-26). */
        data object Gone : GroupSealing
    }

    /**
     * The ratchet half of the group seal: all-or-nothing per message. Every other member must be
     * ratchet-eligible ([groupRatchetEligible]) AND a mint's seed must seal to every member
     * ([distributeGroupSeed] — v2-or-nothing, never a v1-wrapped seed); any shortfall is [GroupSealing.Unsealed]
     * and the whole message falls back to v1, which every build reads. Re-evaluated per send, so the group
     * upgrades the instant the last capable profile lands. A minted seed is distributed and its outbox
     * rows recorded BEFORE the group frame floods (first frames may still race their seed — benign:
     * NO_KEY now, the custody re-serve decrypts once the seed lands).
     *
     * **The departure guard** (the crypto design pass and review of 2026-11-26). [group] was read before the seal took
     * the lock, so a departure that committed in between — its forced rekey ([GroupRepository.recordDeparture], ADR
     * 2026-10.xgwj) is exactly what makes this seal mint — is not in it, nor a local leave. So the seal reads the group's
     * row itself, inside [GroupRatchetSessions.sealGroup]'s critical section and the same write transaction as the mint
     * ([heldOthers]): mint and leave, delete or departure are strictly ordered. A row gone or left there mints nothing,
     * seals nothing and persists no chain, and the outcome is [GroupSealing.Gone] — no v1 wrap, no cleartext. Otherwise a
     * mint's seed goes to [group]'s members less the row's departed, and a v1 fallback wraps to the same set. A mint
     * before a departure may still reach the leaver: it seals only this frame, sent while they were a member, and the
     * departure retires its chain. A member who rejoined since [group] was read is not added — eligibility was judged on
     * [group] — and takes the epoch from the seed the rejoin itself sends them (`InboundPipeline.reconcileGroup`).
     */
    private suspend fun sealGroupRatchet(
        group: GroupInfo,
        me: String,
        content: MessageContent,
        aad: ByteArray,
    ): GroupSealing {
        val members = group.members.filter { it != me }
        if (members.isEmpty() || !groupRatchetEligible(members)) {
            // No seal to order against, but a group left meanwhile still takes nothing: its thread is gone with it.
            return heldOthers(group.id, members)?.let { GroupSealing.Unsealed(it) } ?: GroupSealing.Gone
        }
        val sealed =
            when (val outcome = groupRatchet.sealGroup(group.id, me, content.encode(), aad, clock()) { heldOthers(group.id, members) }) {
                is GroupRatchetSessions.GroupSeal.Sealed -> {
                    outcome
                }

                GroupRatchetSessions.GroupSeal.Gone -> {
                    return GroupSealing.Gone
                }

                GroupRatchetSessions.GroupSeal.Failed -> {
                    metrics.onGroupSealedV1Fallback()
                    return heldOthers(group.id, members)?.let { GroupSealing.Unsealed(it) } ?: GroupSealing.Gone
                }
            }
        val minted = sealed.minted
        if (minted != null && !distributeGroupSeed(group.id, sealed.roster, minted, me)) {
            // A member couldn't receive the seed (stale prekey, dead session): stay v1 for the whole
            // message, to the roster the seal read. The mint is already persisted — harmless; the next eligible
            // send reuses it and re-attempts the missing distributions.
            metrics.onGroupSealedV1Fallback()
            return GroupSealing.Unsealed(sealed.roster)
        }
        metrics.onGroupSealedRatchet()
        return GroupSealing.Sealed(sealed.env)
    }

    /**
     * [members] less those the held row of [groupId] has since recorded as departed; null when the row is gone or left
     * ([sealGroupRatchet]'s departure guard). Called inside the seal's critical section, so it reads the database alone.
     */
    private suspend fun heldOthers(
        groupId: String,
        members: List<String>,
    ): List<String>? {
        val row = groups.find(groupId)?.takeIf { !it.left }
        if (row == null) {
            Log.w(TAG, "group ${groupId.take(GROUP_LOG_CHARS)} gone or left under a seal: nothing minted, nothing sent")
            return null
        }
        val departed = GroupMembersStore.decode(row.departed).toSet()
        val roster = members.filter { it !in departed }
        if (roster.size < members.size) {
            Log.i(
                TAG,
                "group ${groupId.take(GROUP_LOG_CHARS)}: ${members.size - roster.size} member(s) departed under a seal; nothing to them",
            )
        }
        return roster
    }

    /** Whether every one of [members] has a pinned profile carrying [Protocol.CAP_RATCHET] and a
     *  valid prekey — the seed rides the DM ratchet, so DM-sealability to every member is the
     *  prerequisite (one bit covers both ratchet forms; they ship together). */
    private suspend fun groupRatchetEligible(members: List<String>): Boolean =
        members.all { nodeId ->
            val peer = peers.find(nodeId) ?: return@all false
            // An identity key X25519 refuses can never take a seed (#172): the group goes v1, as for a member
            // without the bit, rather than minting and retrying a distribution that cannot succeed.
            val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) }
            bundle != null &&
                RatchetCrypto.acceptsPublicKey(bundle.dhPublicKey()) &&
                (peer.capabilities ?: 0L) and Protocol.CAP_RATCHET != 0L &&
                ratchetPrekeyOf(peer) != null
        }

    /**
     * Distributes [seed] to every member as a `CTL_GROUP_KEY` v2 ctl DM (flooded + custodied like any
     * chat, never persisted/notified/acked as a message) and records the outbox rows. **Never v1**: a
     * static-wrapped seed would void the epoch's forward secrecy, so a member whose session can't seal
     * fails the whole distribution (the caller falls back to v1 for the message). Includes blocked
     * members — blocking is local presentation (ADR 010) and must stay invisible. Never called while
     * holding the shared ratchet lock ([RatchetSessions.sealDm] takes it per member). Not gated on quietness ([sendSeedDm],
     * ADR 2026-12.ajfq): a fresh seed rides a seal the user started.
     */
    private suspend fun distributeGroupSeed(
        groupId: String,
        members: List<String>,
        seed: GroupSeed,
        me: String,
    ): Boolean {
        val payload = groupKeyPayload(groupId, listOf(seed))
        // The first send of a fresh seed goes at once, outside the floor (contract revision 5 leaves it unstamped), and
        // outside the quiet gate: it rides the user's own send, whose message row (the group's "written to" acceptance)
        // is stored only after this seal, so the gate would hold the seed of the user's own first post and leave it
        // unreadable to every member until a flush. Every later re-send of it is gated.
        return members.all { memberId -> sendSeedDm(groupId, memberId, payload, seed.epoch, me, gated = false) }
    }

    /**
     * Seals + floods one group-key ctl DM and stamps the outbox; false when the member can't receive v2.
     *
     * [epoch] is null for a **root-only** gossip — a member that holds a shared root but has never sealed
     * a group frame has no seed to distribute. The outbox stamp is skipped there rather than recording a
     * bogus epoch 0, which would read as "we distributed something" and suppress the real first
     * distribution's re-send triggers.
     *
     * **Held toward a member we are quiet toward** (ADR 2026-12.ajfq, contract revision 2 of #377): a responder row we
     * never sealed on, whose member the user has not accepted, nor any active group it is in. A seed or root sealed there
     * would confirm the member's intro and answer it with no act of the user's — the commonest case is the root we just
     * adopted from that member's own seed, echoed back by the flush or the gossip. A held send leaves everything as if
     * nothing went: no outbox stamp, no [lastRootGossipVersion], no `groupSeedsSent`, nothing originated, and the seed floor
     * stamp the caller's [seedSendFloorOpen] wrote ([floor]) is put back as it was, since the floor and its back-off
     * count sends and the member saw none. So the same send goes on the first flush, re-offer or gossip once we stop being
     * quiet, not 15 min later. Counted per attempt (`groupSeedSendsHeld`). It answers **true**, so no caller reads a held
     * seed as a reason to fall back to v1 (only [distributeGroupSeed] reads false that way, and it is never gated).
     */
    private suspend fun sendSeedDm(
        groupId: String,
        memberId: String,
        payload: MessageContent,
        epoch: Int?,
        me: String,
        floor: SeedFloorHold? = null,
        // False for the first send of our own fresh seed ([distributeGroupSeed]): the user's own post, reaction or talk key
        // minted it, a seal the user starts (quiet-ticks §4), so it is never held.
        gated: Boolean = true,
        // The gate to read instead of a fresh one: a flush's pass shares one answer across its groups.
        acceptedPeer: (suspend () -> Boolean)? = null,
    ): Boolean {
        val peer = peers.find(memberId)
        val bundle = peer?.pubKey?.let { PublicKeyBundle.decode(it) } ?: return false
        val id = FrameId.new()
        val now = clock()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, memberId) }
        val sealed =
            when (
                val outcome =
                    ratchet.sealCtl(
                        answer = false,
                        peerId = memberId,
                        peerIkPub = bundle.dhPublicKey(),
                        peerSpk = ratchetPrekeyOf(peer),
                        plaintext = payload.encode(),
                        aad = aad,
                        now = now,
                        scheme = EncEnvelope.VERSION_RATCHET,
                        acceptedPeer = if (gated) acceptedPeer ?: acceptedPeerGate(memberId) else null,
                    )
            ) {
                is RatchetSessions.AnswerSeal.Sealed -> {
                    outcome
                }

                RatchetSessions.AnswerSeal.Quiet -> {
                    metrics.onGroupSeedSendHeld()
                    floor?.let {
                        if (it.previous ==
                            null
                        ) {
                            lastSeedSendAt.remove(it.key, it.written)
                        } else {
                            lastSeedSendAt.replace(it.key, it.written, it.previous)
                        }
                    }
                    return true
                }

                // Declined and NotSent never come back without `answer`; CannotSeal is the old null.
                RatchetSessions.AnswerSeal.Declined, RatchetSessions.AnswerSeal.CannotSeal, RatchetSessions.AnswerSeal.NotSent,
                RatchetSessions.AnswerSeal.Withheld,
                -> {
                    return false
                }
            }
        if (epoch != null) {
            groupRatchet.markKeySent(groupId, memberId, epoch, now)
            metrics.onGroupSeedSent()
        }
        payload.gk?.gr?.let { lastRootGossipVersion[groupId to memberId] = it.version }
        originateSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = sealed.sentAt,
                recipientId = memberId,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed.env)),
            ),
        )
        return true
    }

    // (groupId, memberId) -> last seed (re-)send toward them, bounding every proactive plane (profile
    // arrival, neighbor join, session reset) and the key-request responder to one send per floor window
    // per pairwise root (see [seedSendFloorOpen]).
    private val lastSeedSendAt = ConcurrentHashMap<Pair<String, String>, SeedSendFloor.Stamp>()

    /**
     * A stamp [seedSendFloorOpen] wrote for one send, with the one it replaced: a send held toward a quiet member puts
     * [previous] back ([sendSeedDm]), so the floor and its back-off count only sends the member could see.
     */
    private class SeedFloorHold(
        val key: Pair<String, String>,
        val previous: SeedSendFloor.Stamp?,
        val written: SeedSendFloor.Stamp,
    )

    // (groupId, memberId) -> the group-root version we last gossiped to them. The root has no ack (unlike
    // an epoch seed), so without this a member whose seeds are all acked would still draw a root-only ctl
    // DM on every profile re-arrival and neighbor re-join, forever. In-memory on purpose: losing it costs
    // one redundant, idempotent re-gossip per member per process, which is the cheap side of the trade.
    private val lastRootGossipVersion = ConcurrentHashMap<Pair<String, String>, Int>()

    /**
     * The group analogue of [flushPendingFor], fired when [memberId]'s profile (re)arrives, when they
     * appear as a neighbor, and after their session reset: for every non-left group we share with a
     * live send chain, re-send the current seed if the outbox says this member hasn't acked it — the
     * "member's prekey arrived later" / partition-merge / wipe healing paths, floored per
     * (group, member) so profile re-floods and link flaps can't turn it into chatter.
     *
     * [force] bypasses the acked-epoch short-circuit and is passed ONLY by the session-reset path: a
     * reset means the peer lost their DB, so an outbox row saying they acked our current epoch is
     * exactly the stale state that would otherwise swallow the re-send — the wipe they just recovered
     * from is what invalidated the ack (the ADR 017 "only wipe-side seed plane" contract). The
     * per-(group, member) floor still applies either way, so a reset can't be a re-send amplifier.
     * Internal for the same reason [redistributeGroupKey] is: the guard is unreachable end-to-end from
     * a JVM rig (it needs an inbound reset through a full receive stack), so the test drives it directly.
     */
    internal suspend fun flushPendingGroupKeysFor(
        memberId: String,
        force: Boolean = false,
    ) {
        val me = identity.nodeId()
        // One read of the active groups and at most one of acceptance for the whole pass (ADR 2026-12.ajfq, review round 1):
        // the quiet gate of every group's send below shares the answer, read outside the ratchet lock the first time a
        // never-sealed row asks. A stale answer holds at most one send that could have gone; quietness itself is still
        // decided under each seal's lock from the row it uses.
        val active = groups.active()
        var accepted: Boolean? = null
        val gate: suspend () -> Boolean = { accepted ?: acceptance().acceptsPeer(memberId) { active }.also { accepted = it } }
        active.filter { memberId in GroupMembersStore.decode(it.members) }.forEach { group ->
            val chain = groupRatchet.currentSeeds(group.groupId).firstOrNull()
            val outbox = groupRatchet.keySend(group.groupId, memberId)
            val seedDue = chain != null && (force || outbox == null || outbox.ackedEpoch < chain.epoch)
            // A held root is its own reason to send even when the seed half has nothing to say: this is
            // the trigger set (profile arrival, neighbor join, session reset) that reaches a member who
            // was away when we minted, and without it the root would wait for the group's next natural
            // mint — hours to days. Only until we have gossiped THIS version to them, though: a root
            // carries no ack, so an unconditional "we hold one" would re-send forever. Root-only sends
            // carry no epoch, so they never touch the outbox.
            val heldVersion = groupRoots.find(group.groupId)?.takeIf { it.root != null }?.version
            val rootDue = heldVersion != null && lastRootGossipVersion[group.groupId to memberId] != heldVersion
            if (!seedDue && !rootDue) return@forEach
            val seeds = if (seedDue) listOf(chain) else emptyList()
            val epoch = seeds.firstOrNull()?.epoch
            val floor = seedSendFloorOpen(group.groupId, memberId, epoch, reset = force) ?: return@forEach
            sendSeedDm(group.groupId, memberId, groupKeyPayload(group.groupId, seeds), epoch, me, floor, acceptedPeer = gate)
        }
    }

    /**
     * Answers a member's `CTL_GROUP_KEY_REQ` (the pipeline's redistributeGroupKey lambda): verify the
     * requester is a current member of a non-left group, apply the per-(group, member) floor, and
     * re-seal our **current + draining previous** seeds in one ctl DM. Deliberately NEVER advances the
     * epoch — advance-on-request would hand any member a rekey-fan-out amplifier.
     */
    internal suspend fun redistributeGroupKey(
        groupId: String,
        requesterId: String,
    ) {
        val group = groups.find(groupId) ?: return
        if (group.left || requesterId !in GroupMembersStore.decode(group.members)) return
        val seeds = groupRatchet.currentSeeds(groupId)
        if (seeds.isEmpty()) return
        // Its committed request drops the back-off: the answer waits 15 min at most, whatever the floor had grown to (ADR
        // 2026-12.ajfq, contract revision 5). A request is sealed only once the member is not quiet toward us, so it wants
        // the seed, and its asks are floored at an hour on its side.
        val floor = seedSendFloorOpen(groupId, requesterId, seeds.first().epoch, reset = true) ?: return
        sendSeedDm(groupId, requesterId, groupKeyPayload(groupId, seeds), seeds.first().epoch, identity.nodeId(), floor)
    }

    // ---- the spool plane's shared group root (docs/SPOOL_PROTOCOL.md §3.2) ----

    /**
     * The one builder for every `CTL_GROUP_KEY` we emit, so the four emit sites (seed distribution, the
     * re-send flush, the key-request answer, the root gossip) cannot drift on whether the root rides
     * along. The spec's rule is simply "on **every** seed send and key-request response from any member
     * who holds a root", which is exactly what routing them all through here enforces.
     *
     * The founding roster rides on the same rule (`GroupKeyPayload.group`, spec C-3.2-16): every
     * distribution carries it, so a member holding no row for the group — one reachable only over a
     * relay, whose DM scope carries the seed and whose group scope cannot derive without the root the seed
     * carries — pins the group from the seed itself (`InboundPipeline.pinRosterFromSeed`, work item #47).
     * The roster half only ([GroupEntity.toFoundingInfo]): the photo is a blob and rides the group frames.
     */
    private suspend fun groupKeyPayload(
        groupId: String,
        keys: List<GroupSeed>,
    ): MessageContent {
        val held = groupRoots.find(groupId)?.takeIf { it.root != null }
        return MessageContent(
            body = "",
            ctl = MessageContent.CTL_GROUP_KEY,
            gk =
                GroupKeyPayload(
                    groupId = groupId,
                    keys = keys,
                    gr = held?.let { GroupRootPayload(root = checkNotNull(it.root), version = it.version, minter = it.minter) },
                    group = groups.find(groupId)?.toFoundingInfo(),
                ),
        )
    }

    override fun mintGroupRoots() {
        if (!started) return
        sessionScope?.launch { mintGroupRootsIfDue() }
    }

    /**
     * The mint pass, on the 15-min heal heartbeat and on the [mintGroupRoots] nudge: for every group we
     * hold, become eligible (plane on, fully ratchet-capable — spec §3.3), stamp the grace clock once,
     * and mint when [GroupRootPolicy.mintDue] says it is our turn. One rule covers both mints: version 1
     * when we hold no root, `version + 1` when a processed departure left a re-mint owed.
     *
     * The eligibility stamp is written **before** the first decision on purpose — the grace is measured
     * from it, so a device that never stamps never waits and never mints.
     */
    private suspend fun mintGroupRootsIfDue() {
        if (!settings.spoolEnabled.first()) return
        val me = identity.nodeId()
        val now = clock()
        groups.active().forEach { group ->
            val members = GroupMembersStore.decode(group.members)
            val others = members.filter { it != me }
            // A group we are no longer in, or one everyone else has left, has nothing to carry over the
            // Internet — the same emptiness guard `sealGroupRatchet` applies before minting an epoch.
            if (me !in members || others.isEmpty() || !groupRatchetEligible(others)) return@forEach
            groupRoots.markEligible(group.groupId, now)
            val state = groupRoots.find(group.groupId)
            val version =
                GroupRootPolicy.mintDue(
                    state = state,
                    selfId = me,
                    preferredMinter = GroupRootPolicy.preferredMinter(group.createdBy, members),
                    now = now,
                ) ?: return@forEach
            groupRoots.upsert(
                GroupRootPolicy.rotated(state, group.groupId, GroupRootPolicy.newRoot(), version, me, now),
            )
            metrics.onGroupRootMinted()
            // Our own mint is a root landing like an adopted one: the scope it derives subscribes now.
            scopeSync?.onScopeTableChanged()
            gossipGroupRoot(group.groupId)
        }
    }

    /**
     * Fans our held root to every other member as a `CTL_GROUP_KEY`, carrying whatever seeds we have (an
     * empty list is the normal shape before we have ever sealed a group frame). Floored per
     * (group, member) by the same clock the seed re-sends use — that floor is the ONLY bound on root
     * chatter, deliberately, because bounding adoption instead would strand a device on a dead lineage.
     *
     * [skip] drops the member we just learned this root from: echoing it straight back is inert (their
     * own root is never strictly newer than itself) and doubles the traffic of every convergence round.
     */
    private suspend fun gossipGroupRoot(
        groupId: String,
        skip: String? = null,
    ) {
        val group = groups.find(groupId)?.takeIf { !it.left } ?: return
        if (groupRoots.find(groupId)?.root == null) return
        val me = identity.nodeId()
        val seeds = groupRatchet.currentSeeds(groupId)
        val payload = groupKeyPayload(groupId, seeds)
        val epoch = seeds.firstOrNull()?.epoch
        GroupMembersStore.decode(group.members).filter { it != me && it != skip }.forEach { memberId ->
            seedSendFloorOpen(groupId, memberId, epoch)?.let { floor ->
                sendSeedDm(groupId, memberId, payload, epoch, me, floor)
            }
        }
    }

    /**
     * Adopts a gossiped root, inside the ctl DM's commit so it lands atomically with the chain advance
     * that carried it. Returns whether anything changed.
     *
     * The sender gates mirror the seed path exactly (group held, not left, sender in the effective
     * roster); [GroupRootPolicy.adoptable] adds the spec's two insider-DoS bounds — the minter must be a
     * founding-roster member, and the version must stay inside the ceiling and jump bound.
     */
    private suspend fun adoptGroupRoot(
        senderId: String,
        gk: GroupKeyPayload,
        now: Long,
    ): Boolean {
        val gr = gk.gr ?: return false
        val group = groups.find(gk.groupId) ?: return false
        if (group.left || senderId !in GroupMembersStore.decode(group.members)) return false
        val held = groupRoots.find(gk.groupId)
        if (!GroupRootPolicy.adoptable(gr, foundingRoster(group), held)) return false
        groupRoots.upsert(GroupRootPolicy.rotated(held, gk.groupId, gr.root, gr.version, gr.minter, now))
        metrics.onGroupRootAdopted()
        return true
    }

    /**
     * The post-commit half of every inbound `CTL_GROUP_KEY`, in both directions of the root exchange.
     *
     * **Adopted**: pass the newer root on — the gossip that makes a lineage collapse across the whole
     * roster rather than only the members its minter could reach — and wake the Internet plane so the
     * rotated scope subscribes now instead of at the next reconcile tick.
     *
     * **Not adopted**: if the sender's gossip shows they are *behind* us (an older root, or none at all),
     * send ours back. This is the anti-entropy half, and it is load-bearing rather than belt-and-braces:
     * the root has no ack, so [lastRootGossipVersion] would otherwise suppress a re-send forever after a
     * single lost gossip, and a stale gossip is the only evidence that loss ever happened. Bounded by the
     * ordinary per-(group, member) floor, and self-terminating — once they adopt, their next distribution
     * carries exactly our `(version, minter)` and this branch stops firing.
     */
    private suspend fun onGroupRootCtl(
        senderId: String,
        gk: GroupKeyPayload,
        adopted: Boolean,
    ) {
        if (adopted) {
            // A root just landed, so a group scope may exist that the table does not derive yet: re-derive
            // it now rather than on the 60 s poll (the same reason a pasted invite subscribes at once) — for
            // a member whose only plane is the relay, this is the pull that fetches the founding frame.
            scopeSync?.onScopeTableChanged()
            scopeSync?.onCustodyChanged()
            gossipGroupRoot(gk.groupId, skip = senderId)
            return
        }
        val held = groupRoots.find(gk.groupId)?.takeIf { it.root != null } ?: return
        val theirs = gk.gr
        // They can't be holding anything NEWER — that would have been adopted above — so "not exactly
        // ours" means "behind ours".
        if (theirs != null && theirs.version == held.version && theirs.minter == held.minter) return
        if (groups.find(gk.groupId)?.left != false) return
        val seeds = groupRatchet.currentSeeds(gk.groupId)
        val epoch = seeds.firstOrNull()?.epoch
        val floor = seedSendFloorOpen(gk.groupId, senderId, epoch) ?: return
        sendSeedDm(gk.groupId, senderId, groupKeyPayload(gk.groupId, seeds), epoch, identity.nodeId(), floor)
    }

    /**
     * The Internet plane's view of the local blob store (spec §9.5). Content-addressed and
     * write-once, so `save` is the same ingest the radio path performs — the row's mime over the fetcher's
     * hint, then the receive-side screen, so a group photo or an avatar the spool brought carries a verdict
     * before the obtained hook reads it (#109). A re-arrival is a no-op at the DAO's
     * `OnConflictStrategy.IGNORE`, and GC still bounds it through the ordinary references.
     *
     * `internal` rather than private only so `MeshManagerTest` can pin `save` and `refused` directly;
     * nothing outside this file constructs one.
     */
    internal fun scopeBlobs(): ScopeBlobs =
        object : ScopeBlobs {
            override suspend fun has(aHash: String): Boolean = blobs.exists(aHash)

            override suspend fun bytes(aHash: String): ByteArray? = blobs.bytes(aHash)

            // The row's length, not its bytes: a ticket's `am` check runs before every upload look (C-7.6-32).
            override suspend fun size(aHash: String): Int? = blobs.sizes(listOf(aHash))[aHash]?.toInt()

            // [mime] is only the fetcher's hint (since ADR 035 a sealed frame carries none); `ingest` prefers
            // what our own decrypted row says, and screens the bytes exactly as a radio pull would.
            override suspend fun save(
                aHash: String,
                mime: String,
                bytes: ByteArray,
            ) = blobStore.ingest(aHash, mime, bytes)

            override suspend fun refused(aHash: String): Boolean = refusedImage(aHash)

            // The radios' row fold (#282): a message request's attachment waits for its acceptance on the spool too.
            override suspend fun accepted(conversationId: String): Boolean =
                AcceptanceSnapshot.of(settings, peers, messages, identity.nodeId()).isAccepted(conversationId)

            override suspend fun held(
                aHash: String,
                conversationId: String,
            ): Boolean = requestHeld(aHash, conversationId)
        }

    /**
     * Whether our own pull of attachment [hash] waits for a message request's acceptance (#282, [RequestHold], ADR
     * 2026-11.qu98): every row naming it is somebody else's, untapped, in a conversation not accepted — and no live
     * custody frame naming it is carried for somebody else (a third party's DM, a group naming a third party), whose copy
     * goes by the carrier rules (#282's B3/B4). With no row naming it, it is held when the [conversationId] the caller
     * found it in — a spool scope's DM peer or group — is not accepted, or, with no scope either, when every custody frame
     * naming it is a request's to us alone ([carriedVerdict]). A fresh [AcceptanceSnapshot] each time. What the spool's
     * attachment pass ([scopeBlobs]) and the echo ([echoGate]) ask; the re-arm folds the same rows in one pass
     * ([rewantMissingBlobsLocked]). `internal` only so `MeshManagerTest` can pin the verdict without a link.
     */
    internal suspend fun requestHeld(
        hash: String,
        conversationId: String? = null,
    ): Boolean {
        val me = identity.nodeId()
        val rows = messages.attachmentFetchRows(hash, me)
        if (rows.isEmpty() && conversationId == null) return carriedVerdict(hash, me) ?: false
        if (rows.any { it.own || it.approved }) return false
        val acceptance = AcceptanceSnapshot.of(settings, peers, messages, me)
        if (rows.isEmpty()) return !acceptance.isAccepted(checkNotNull(conversationId))
        if (!RequestHold.held(rows, acceptance.acceptedAmong(rows.map { it.conversationId })::contains)) return false
        return carriedVerdict(hash, me) ?: true
    }

    /**
     * Whether the live custody frames naming [hash] hold it as a message request's (#282, [RequestHold.carriedHeld]):
     * every one is addressed to us alone — a DM to us, or a group naming only us and its sender, us counted by its roster,
     * its departed list or our group row — from a conversation not accepted, its sender counted as one of the group's. Null
     * when no frame names it. One custody read of the one hash; a snapshot only when a frame is ours.
     */
    private suspend fun carriedVerdict(
        hash: String,
        me: String,
    ): Boolean? {
        val named = forwardStore.carriedAttachmentsNaming(hash, clock())
        if (named.isEmpty()) return null
        if (named.any { it.recipientId != me && it.groupId == null }) return false
        val ours = if (named.any { it.groupId != null }) groups.active().mapTo(HashSet()) { it.groupId } else emptySet()
        val frames = named.map { if (it.groupId in ours) it.copy(member = true) else it }
        val acceptance = AcceptanceSnapshot.of(settings, peers, messages, me)
        val accepted = HashSet<Pair<String, String>>()
        frames.forEach { f ->
            val conversation = RequestHold.conversationOf(f, me) ?: return@forEach
            val sender = checkNotNull(f.senderId)
            if (acceptance.isAccepted(conversation, sender)) accepted += conversation to sender
        }
        return RequestHold.carriedHeld(frames, me) { conversation, sender -> (conversation to sender) in accepted }
    }

    /**
     * What a neighbour's ask for [hash], which we lack, may make of it ([BlobExchange.echoGate], #282): HELD for a message
     * request's bytes ([requestHeld]) and for the photo only unaccepted groups decide (#282's B5), PHOTO — wanted under
     * [FileIntake.MAX_AVATAR_BYTES] — for any other photo a group of ours decides, OPEN otherwise. The verdict is kept per
     * hash for [BlobExchange.ROUND_MS] in a bounded memo, for the echo alone: a peer asking for many hashes only churns
     * the memo, and the database re-arm, which never reads it, stays the source of every want. An acceptance clears it.
     */
    internal suspend fun echoGate(hash: String): BlobExchange.EchoGate {
        val now = clock()
        synchronized(echoGates) { echoGates[hash]?.takeIf { now - it.second < BlobExchange.ROUND_MS }?.let { return it.first } }
        val deciding = groups.active().filter { it.photoHash == hash }
        val gate =
            when {
                deciding.isEmpty() -> if (requestHeld(hash)) BlobExchange.EchoGate.HELD else BlobExchange.EchoGate.OPEN
                deciding.any { acceptance().isAccepted(it.groupId) } -> BlobExchange.EchoGate.PHOTO
                else -> BlobExchange.EchoGate.HELD
            }
        synchronized(echoGates) { echoGates[hash] = gate to now }
        return gate
    }

    /**
     * The acceptance gate of a seal we would make on our own toward [peerId] — a delivery tick, a seed DM (ADR
     * 2026-12.ajfq, #377): the intro answer gate's acceptance half ([AcceptanceSnapshot.acceptsPeer]) over one fresh
     * snapshot, read by [RatchetSessions.sealCtl] outside its lock and only when the row is a never-sealed responder's.
     */
    private fun acceptedPeerGate(peerId: String): suspend () -> Boolean = { acceptance().acceptsPeer(peerId) { groups.active() } }

    /** A fresh [AcceptanceSnapshot] for this node. */
    private suspend fun acceptance(): AcceptanceSnapshot = AcceptanceSnapshot.of(settings, peers, messages, identity.nodeId())

    // [echoGate]'s memo: hash → (verdict, when), at most [ECHO_GATE_MEMO] entries, the eldest dropped. Guarded by itself.
    private val echoGates =
        object : LinkedHashMap<String, Pair<BlobExchange.EchoGate, Long>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<BlobExchange.EchoGate, Long>>): Boolean =
                size > ECHO_GATE_MEMO
        }

    /**
     * The bytes held for others, against [carrierBlobBudgetBytes] (ADR 2026-11.qu98): the blobs only carried frames name,
     * and those only a message request's rows name (#282's B1).
     */
    private suspend fun carrierBytes(me: String): Long {
        val acceptance = AcceptanceSnapshot.of(settings, peers, messages, me)
        val requests = messages.distinctConversations().filterNot { acceptance.isAccepted(it) }
        return blobs.carrierOnlyBlobBytes() + blobs.requestOnlyBlobs(requests, me).sumOf { it.size }
    }

    /**
     * Drops the blobs only a message request's rows name once no carried frame pins them (#282's B1): carrier bytes whose
     * frame has gone, as the start's orphan collection drops a carrier's. The rows still name them, so accepting the
     * request fetches them again. The request conversations are read again from a fresh [AcceptanceSnapshot] just before
     * the drop, so a conversation accepted while the blobs were listed keeps its bytes; the drop itself re-checks each
     * hash's rows against that list inside its write ([BlobRepository.dropRequestOnly]). An acceptance landing between
     * that second read and the write is the residue: its own re-arm may run while the bytes are still held and ask for
     * nothing, so the next database re-arm (the 60 s tick, or a link-up) fetches them again. Run beside the local-storage
     * sweep.
     */
    private suspend fun dropRequestOnlyBlobs() {
        val me = identity.nodeId()
        val listed = AcceptanceSnapshot.of(settings, peers, messages, me)
        val requests = messages.distinctConversations().filterNot { listed.isAccepted(it) }
        val gone = blobs.requestOnlyBlobs(requests, me).filterNot { it.carried }.map { it.hash }
        if (gone.isEmpty()) return
        val fresh = AcceptanceSnapshot.of(settings, peers, messages, me)
        blobs.dropRequestOnly(gone, requests.filterNot { fresh.isAccepted(it) }, me)
        Log.i(TAG, "dropped up to ${gone.size} blobs only an unaccepted request named, no frame carrying them")
    }

    /**
     * Whether screening refused [hash] while content filtering is on — a photo whose bytes were dropped and
     * whose verdict was kept so that nothing fetches it again (ADR 2026-09.nxcq). Read by both re-fetch paths:
     * [rewantMissingBlobs] on the radios and the spool's attachment pass through [scopeBlobs].
     */
    private suspend fun refusedImage(hash: String): Boolean =
        settings.contentFilteringEnabled.first() && imageScreening.isImageFlagged(hash)

    /**
     * The scope table's group half: every group we hold that has a root, paired with the founding roster
     * the frame-set rule vets senders against and the rotated-away lineage while it drains.
     */
    private suspend fun groupScopeRoots(): List<GroupScopeRoots> {
        val states = groupRoots.all().filter { it.root != null }.associateBy { it.groupId }
        if (states.isEmpty()) return emptyList()
        return groups.active().mapNotNull { group ->
            val state = states[group.groupId] ?: return@mapNotNull null
            GroupScopeRoots(
                groupId = group.groupId,
                roster = foundingRoster(group),
                members = GroupMembersStore.decode(group.members).toSet(),
                root = checkNotNull(state.root),
                rootVersion = state.version,
                prevRoot = state.prevRoot,
                prevRootVersion = state.prevVersion,
                prevRootExpiresAt = state.prevExpiresAt,
            )
        }
    }

    /**
     * The pair scopes (spec §3.5): one per peer the intro driver names, keyed by the identity pair secret
     * — computable only once the peer's bundle is pinned, which is exactly why a pulled frame from such a
     * scope always passes the carry gate. A malformed pin is skipped rather than thrown on.
     */
    private suspend fun pairScopeRoots(): List<PairScopeRoots> {
        val wanted = introSync.pairPeers()
        if (wanted.isEmpty()) return emptyList()
        val ownPriv = identity.dhIdentityPrivate()
        return wanted.mapNotNull { peerId ->
            val bundle = peers.find(peerId)?.pubKey?.let { PublicKeyBundle.decode(it) } ?: return@mapNotNull null
            runCatching { PairScopeRoots(peerId, ScopeCrypto.pairSecret(ownPriv, bundle.dhPublicKey())) }.getOrNull()
        }
    }

    /**
     * The **founding** roster: the effective members plus everyone who has departed. That is the set the
     * group id was derived from, and the set the scope frame-set rule vets against — a leaver is already
     * departed when its own `groupleave` is evaluated, and a departed member's pre-departure frames stay
     * legitimately re-servable. Safe because the departure re-mint rotates the scope id out from under
     * them (spec §4.4).
     */
    private fun foundingRoster(group: GroupEntity): Set<String> =
        (GroupMembersStore.decode(group.members) + GroupMembersStore.decode(group.departed)).toSet()

    /**
     * Re-enters our OWN custody's undelivered group chat frames through the inbound pipeline. A group
     * frame that arrives before its sender's seed is dropped locally but still custodied by us as a
     * carrier — and once WE hold it, no peer ever re-serves it (our digest already folds its id, so
     * there is no divergence to cue a re-offer). The doc's "custody re-serve decrypts once the seed
     * lands" therefore needs this local half: replay is idempotent (delivered frames stop at the
     * pre-decrypt exists-gate; still-keyless ones re-count a NO_KEY drop, which is exactly what feeds
     * the key-request heuristic that was otherwise starved). Fired on seed adoption for the matching
     * (group, sender) — the instant heal — and from heal()/startup as the backstop. A frame custody refused
     * (pulled off a spool past custody's 24 h TTL, inside the scope's 48 h) is not here to replay: its one
     * way back is the spool's re-pull after a restart, which `InboundPipeline.mayOpenLater` keeps.
     */
    private suspend fun replayCustodiedGroupFrames(
        groupId: String?,
        senderId: String?,
    ) {
        val me = identity.nodeId()
        // The store answers the group-chat-from-others question itself (an indexed read, zero rows on a phone in no
        // group); what is left to filter here is the instant path's (group, sender) narrowing.
        forwardStore
            .liveGroupChatFrames(me, clock())
            .filter { frame ->
                val env = frame.envelope
                (groupId == null || env.group?.id == groupId) &&
                    (senderId == null || env.senderId == senderId)
            }.forEach { frame ->
                if (delivered(frame.envelope)) return@forEach
                // Replay bypasses the router (no second flood), exactly like PendingInbound's replay;
                // onDeliver's verify/custody/ack steps are all idempotent. Each frame runs to completion as a
                // router-admitted one does (ADR 2026-10.f82h): a stop between its commit and its tick would leave
                // the row in place, and this backstop stops at the exists-gate. The loop between frames stays
                // cancellable, so a stop still ends the pass.
                withContext(NonCancellable) {
                    pipeline.onDeliver(
                        WireEnvelope(relay = false, sig = frame.sig, signed = frame.signed),
                        frame.envelope,
                        frame.envelope.senderId,
                    )
                }
            }
    }

    /**
     * The heal/startup backstop: every undelivered group frame in custody, any group, any sender. The start runs it
     * once; a heal only past [HealFloors.GROUP_REPLAY_MS] — it is the net under the instant replays, not their trigger.
     */
    private suspend fun replayUndeliveredGroupCustody() {
        lastGroupReplayAt = clock()
        replayCustodiedGroupFrames(groupId = null, senderId = null)
    }

    /**
     * The DM half of [replayCustodiedGroupFrames], fired on **first sight** of a group: re-enters every
     * custodied chat DM addressed to us from the new roster that never produced a message row. A sender-key
     * seed that outran its roster is parked in memory (`PendingGroupKeys`) and lost with the process — but a
     * seed custody kept was custodied before it was parked, and once we hold it the same three doors are shut
     * as for the group frame: no peer re-serves it (our digest folds its id), the creator's proactive re-send
     * sits behind its [SEED_RESEND_FLOOR_MS], and the key-request heuristic wants three unreadable frames where
     * a new group has one. So the member sat on an unreadable first message for up to the floor (found by the `mesh/lab`
     * restart-with-a-parked-seed case). Replay is idempotent: a delivered DM stops at the exists-gate, a ctl
     * DM the ratchet already consumed drops as a duplicate, and the lost seed opens because a parked frame
     * never advanced the chain. Bounded by the roster and the custody TTL; oldest first so the chain walks
     * forward. A seed custody refused (pulled off a spool past custody's 24 h TTL, inside the scope's 48 h) has
     * no copy here: it rests on the spool's re-pull after the restart (`InboundPipeline.mayOpenLater` keeps its
     * accounted id off disk) and on the sender's outbox ([flushPendingGroupKeysFor]).
     *
     * [except] is the frame whose roster is creating the row right now (a seed carrying `GroupKeyPayload.group`,
     * `InboundPipeline.pinRosterFromSeed`): it is already in custody by the time the pipeline dispatches it, so
     * without the exclusion this replay would re-enter it nested inside its own pin — the nested pass would
     * adopt, ack and gossip from under the pin, and the outer pass's commit would then silently find its chain
     * index consumed. The outer pass is the one that must do the work; the frame is still being processed.
     */
    private suspend fun replayCustodiedSeedDms(
        groupId: String,
        except: String?,
    ) {
        val me = identity.nodeId()
        val group = groups.find(groupId) ?: return
        val senders = GroupMembersStore.decode(group.members).toSet() - GroupMembersStore.decode(group.departed).toSet() - me
        forwardStore
            .liveFrames(clock())
            .filter { frame ->
                val env = frame.envelope
                env.id != except &&
                    env.type == FrameType.CHAT &&
                    env.recipientId == me &&
                    env.group == null &&
                    env.senderId in senders
            }
            // Ratchet-form only: the duplicate drop is what makes re-entering a consumed DM a no-op, and a seed
            // is never anything else. A legacy envelope has no such guard and must not be re-delivered.
            .filter { frame ->
                WireCodec
                    .decodePayload<ChatContent>(frame.envelope.payload)
                    ?.enc
                    ?.v
                    ?.let(EncEnvelope::isDmRatchetVersion) ==
                    true
            }.sortedBy { it.envelope.sentAt }
            .forEach { frame ->
                if (delivered(frame.envelope)) return@forEach
                // As in [replayCustodiedGroupFrames]: one frame runs to completion, the pass stays cancellable.
                withContext(NonCancellable) {
                    pipeline.onDeliver(
                        WireEnvelope(relay = false, sig = frame.sig, signed = frame.signed),
                        frame.envelope,
                        frame.envelope.senderId,
                    )
                }
            }
    }

    /**
     * Checks-and-stamps the per-(group, member) seed re-send floor. The floor counts only sends under the
     * pairwise root we hold with [memberId] now (ADR 2026-09.qerd): a seed sealed under a root the member has
     * since left is one it can never open, so it must not hold back the one that replaces it. That is the
     * restored member's case — our post went out before we adopted its reset, sealed under the session its
     * restore wiped, and the forced flush the reset asks for then met the floor that send had stamped. A root
     * changes only through the ratchet's own rate-limited paths, so this adds at most one send per change; a
     * bare reset marker under an unchanged root stays floored, which keeps the reset from being an amplifier.
     *
     * Re-sends of a seed the member has not acked back off ([SeedSendFloor], ADR 2026-12.ajfq, contract revision 4): 15,
     * 30, 60 … up to 480 min between them, back to 15 on its ack of that seed, its committed key request, a new epoch, a
     * new root or its reset. A root-only send never counts. Returns the stamp written, with the one it replaced, or null
     * while the floor holds.
     */
    private suspend fun seedSendFloorOpen(
        groupId: String,
        memberId: String,
        // The epoch of our chain the send carries (null: root-only), and whether the floor drops back first: the member's
        // reset (its forced flush) or its committed key request.
        epoch: Int?,
        reset: Boolean = false,
    ): SeedFloorHold? {
        val key = groupId to memberId
        val now = clock()
        val root = ratchet.sessionFor(memberId)?.root?.contentHashCode()
        val last = lastSeedSendAt[key]
        val acked = epoch?.let { groupRatchet.keySend(groupId, memberId)?.ackedEpoch }
        val next = SeedSendFloor.next(last, now, root, epoch, acked, reset) ?: return null
        lastSeedSendAt[key] = next
        return SeedFloorHold(key, last, next)
    }

    /** The peer's pinned, already-verified ratchet prekey (base64-decoded), or null when absent/garbled. */
    private fun ratchetPrekeyOf(peer: PeerEntity?): RatchetEngine.PeerPrekey? {
        val prekeyId = peer?.prekeyId ?: return null
        val pub = peer.prekeyPub?.let { runCatching { b64d(it) }.getOrNull() } ?: return null
        return RatchetEngine.PeerPrekey(id = prekeyId, pub = pub)
    }

    /**
     * Builds (does not sign) the sealed broadcast/group delivery tick for [ackIds] as a `CTL_RECEIPT`
     * ctl DM to [authorId], or null when the author can't read one (no pin / no CAP_RATCHET / seal
     * failed) and AckSync falls back to the cleartext receipt. A single id rides the original `ack`
     * field; a batch rides the additive `acks` list (a custody-escalated tick covering every id — one
     * chain key however many messages it acks). Deliberately NO blocked gate: a blocked author's
     * broadcast/group message is still ticked (ADR 010 — blocking is local presentation and must stay
     * invisible; the seed distribution takes the same posture). Sealing consumes a chain key, so
     * AckSync seals each owed tick/batch once and never re-seals it.
     *
     * Null too toward an author we are **quiet** toward (ADR 2026-12.ajfq, #377): we hold their session as responder,
     * have never sealed on it, and have not accepted them (`AcceptanceSnapshot.acceptsPeer`). A sealed tick there
     * would confirm their intro and answer it with no act of the user's, so the tick goes as the cleartext receipt
     * instead. The cost, accepted: an observer sees that tick in the clear where ours to others are sealed, and a group
     * tick toward that author loses its escalation and spool routes and reaches them only point to point. A commons
     * poster is never quiet here: its first sighting accepts it (`acceptFromCommons`).
     * Acceptance has no block clause either, so a block still never shows.
     */
    private suspend fun sealDeliveryTickEnvelope(
        authorId: String,
        ackIds: List<String>,
        readRiderLimit: Int = 0,
        // False for the live-link form, which goes unsigned when it seals v3 ([sealDeliveryTick]).
        carriesInit: Boolean = true,
    ): SealedTick? =
        (sealTick(authorId, ackIds, answer = false, readRiderLimit = readRiderLimit, carriesInit = carriesInit) as? TickSeal.Sealed)?.tick

    /**
     * [sealDeliveryTickEnvelope]'s body. With [answer] — a ✓✓ for DMs a compact LoRa copy delivered (ADR 2026-10.x9fa) —
     * it seals only under a session the author holds ([RatchetSessions.sealAnswer]) and says so when it declines, so the
     * caller sends the board's compact ticks alone rather than a fresh init or a cleartext receipt. Without it — a delivery
     * tick — it is gated on [AcceptanceSnapshot.acceptsPeer]: toward a quiet author ([RatchetSessions.AnswerSeal.Quiet],
     * counted as `receiptsQuiet`) it is [TickSeal.CannotSeal], so every caller takes its existing cleartext route and
     * nothing in the session moves (ADR 2026-12.ajfq, #377).
     */
    private suspend fun sealTick(
        authorId: String,
        ackIds: List<String>,
        answer: Boolean,
        // How many owed reads may ride this tick (ADR 2026-11.z6jw): only a caller that hands it off `relay = true` (or into
        // a spool) passes any, and it tells or gives back [SealedTick.riders]. Taken here, after the one pin read.
        readRiderLimit: Int = 0,
        // Whether a held ✓✓ for these ids counts as answered once sealed. False for a best-effort copy ([quickReads]): one
        // that may be lost must not release the only carrier a declined ✓✓ has (crypto review, 2026-11-16).
        releasesHeld: Boolean = true,
        // Toward a set peer, false for a form that may go out unsigned and so can't carry an init (the session-set contract
        // §5, revisions 49 and 52): it goes only under a live session, or is not sent ([TickSeal.NotSent]).
        carriesInit: Boolean = true,
        // False for a classical first delivery's ✓✓ released after a set-store fault ([releaseOutsideSet]): sealed as the
        // delivery's own ✓✓ is (`InboundPipeline.acknowledge`), with no quiet gate (a DM ✓✓ is sc3w's accepted cost).
        quietGate: Boolean = true,
    ): TickSeal {
        val peer = peers.find(authorId) ?: return TickSeal.CannotSeal
        if ((peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L) return TickSeal.CannotSeal
        val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) } ?: return TickSeal.CannotSeal
        val me = identity.nodeId()
        val id = FrameId.new()
        val now = clock()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, authorId) }
        val riders =
            readSync.takeRiders(authorId, peer.capabilities, minOf(readRiderLimit, ReadMask.MAX_IDS - ackIds.size), exclude = ackIds)
        val listed = ackIds + riders
        var kept = false
        try {
            // The read bits for this frame's own list (ADR 2026-11.z6jw): absent toward an author who reads no mask, else
            // always present and as wide for any read pattern as for none (`ReadMask.encode`), so the tick's length never
            // says whether anything was read, nor what.
            val read = readSync.readSet(peer.capabilities, listed)
            val rm = read?.let { ReadMask.encode(listed, it) }
            val receipt = receiptContent(listed, rm)
            val (plaintext, scheme) = receipt.sealBytes(peer.readsCryptoV3())
            val sealed =
                when (
                    val outcome =
                        ratchet.sealCtl(
                            answer,
                            authorId,
                            bundle.dhPublicKey(),
                            ratchetPrekeyOf(peer),
                            plaintext,
                            aad,
                            now,
                            scheme,
                            acceptedPeer = if (answer || !quietGate) null else acceptedPeerGate(authorId),
                            named = receipt::encode,
                            carriesInit = carriesInit,
                        )
                ) {
                    is RatchetSessions.AnswerSeal.Sealed -> {
                        // Whatever this tick covers is answered now: a held copy of it must not be sealed again (shape 9).
                        if (releasesHeld) releaseHeldTicks(authorId, ackIds)
                        outcome
                    }

                    else -> {
                        return unsealedTick(outcome)
                    }
                }
            kept = true
            return sealedTick(
                sealed,
                id,
                me,
                authorId,
                riders,
                read.orEmpty().intersect(listed.take(ReadMask.MAX_IDS).toSet()),
            )
        } finally {
            if (!kept) readSync.giveBack(riders)
        }
    }

    /** [sealTick]'s answer when nothing sealed, counted. */
    private fun unsealedTick(outcome: RatchetSessions.AnswerSeal): TickSeal =
        when (outcome) {
            RatchetSessions.AnswerSeal.Declined -> {
                TickSeal.Declined
            }

            // Quiet toward the author (ADR 2026-12.ajfq): nothing sealed or answered, and no seal failed. CannotSeal takes
            // every caller's cleartext receipt; Declined would hold the tick.
            RatchetSessions.AnswerSeal.Quiet -> {
                metrics.onReceiptQuiet()
                TickSeal.CannotSeal
            }

            // A set peer with no live session (the session-set contract §5, revision 52): dropped, held nowhere.
            RatchetSessions.AnswerSeal.NotSent -> {
                TickSeal.NotSent
            }

            // Consent withheld a set peer's start (revision 173): nothing sealed and no seal failed. Each caller keeps what it
            // did with CannotSeal: AckSync's group and room ticks their cleartext entries (ADR 010's baseline), and a
            // consent-held DM ✓✓ ([flushWithheldTicks]) goes back to its hold.
            RatchetSessions.AnswerSeal.Withheld -> {
                TickSeal.CannotSeal
            }

            else -> {
                metrics.onReceiptSealedFallback()
                TickSeal.CannotSeal
            }
        }

    /**
     * Whether [authorId] is on a live data path [ReadSync] may count as linked: a neighbour whose id this phone holds as
     * proof-capable ([LinkClaims.isProofCapable]), so the link claiming it proved it (R1, R4). Anything else is absent.
     */
    private fun readLinked(authorId: String): Boolean =
        linkClaims.isProofCapable(authorId) && transport.neighbors.value.any { it.nodeId == authorId }

    /**
     * Whether [ReadSync]'s quick copy can reach [authorId] now: a live link, or a short-range plane that hears them (AckSync's
     * ride escalation reads the same pair). LoRa's `fastSend` airs nothing, so a peer only the board hears is not near.
     */
    private fun readNearby(authorId: String): Boolean {
        if (transport.neighbors.value.any { it.nodeId == authorId }) return true
        val air = (transport as? CompositeMeshTransport)?.shortRangeReachable ?: transport.reachable
        return air.value.any { it.nodeId == authorId }
    }

    /** A `CTL_RECEIPT` for [ids] with read mask [rm]: one id rides `ack`, a batch `acks`. */
    private fun receiptContent(
        ids: List<String>,
        rm: Long?,
    ): MessageContent =
        when (ids.size) {
            1 -> MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = ids.single(), rm = rm)
            else -> MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = ids, rm = rm)
        }

    /** [sealTick]'s result once sealed: the envelope, its scheme, the era it committed under, and its read riders and bits. */
    private fun sealedTick(
        sealed: RatchetSessions.AnswerSeal.Sealed,
        id: String,
        me: String,
        authorId: String,
        riders: List<String>,
        read: Set<String>,
    ): TickSeal {
        metrics.onReceiptSealed()
        // Read off the envelope the seal made, never the scheme asked for: the row picks the version (the pqxdh contract
        // §6). The unsigned live-link form is v3 with no init alone (ADR 059, revision 1): a tick sealed while our own init
        // is unconfirmed — a classical one, or any v4 — rides signed.
        val v3 = sealed.env.v == EncEnvelope.VERSION_DM_V3
        if (v3) metrics.onDmSealedV3()
        return TickSeal.Sealed(
            SealedTick(
                env =
                    RelayEnvelope(
                        type = FrameType.CHAT,
                        id = id,
                        senderId = me,
                        sentAt = sealed.sentAt,
                        recipientId = authorId,
                        payload = WireCodec.encodePayload(ChatContent(enc = sealed.env)),
                    ),
                v3 = v3 && sealed.env.r?.init == null,
                rootTag = sealed.rootTag,
                read = read,
                riders = riders,
            ),
        )
    }

    /** What [sealTick] made of a tick: sealed, declined as an answer with nothing to answer under, or impossible. */
    private sealed interface TickSeal {
        class Sealed(
            val tick: SealedTick,
        ) : TickSeal

        data object Declined : TickSeal

        data object CannotSeal : TickSeal

        /**
         * A set peer's live-link tick with no live session to go under (the session-set contract §5, revisions 49 to 52): not
         * sent, and nothing holds it — no held tick, no cleartext receipt, no compact copy. The DM it answers draws its ✓✓
         * again from its sender's next copy (revision 65 §4).
         */
        data object NotSent : TickSeal
    }

    /**
     * A sealed tick and the scheme it was actually sealed under — the unsigned decision below must follow
     * the seal, not the capability read: a content the compact codec refused fell back to v2 and must stay
     * signed; and [v3] is false for a v3 tick that carries our own unconfirmed init, which goes signed too (this build sends
     * no unsigned frame carrying an init, the pqxdh contract §6). [rootTag] names the root the seal committed under, the era
     * a DM ✓✓ files itself in: read from the seal, since a reset adopted on another plane can commit before anything reads
     * the session again (ADR 2026-10.8hn6).
     * [read] is the ids whose read bit it carries: what a `relay = true` hand-off of it tells (ADR 2026-11.z6jw).
     */
    private class SealedTick(
        val env: RelayEnvelope,
        val v3: Boolean,
        val rootTag: Long,
        val read: Set<String> = emptySet(),
        // Owed reads [sealTick] added past the caller's ids, claimed until told or given back.
        val riders: List<String> = emptyList(),
    )

    /**
     * The live-link form of the tick: `relay = false` (point-to-point like the cleartext tick it replaces —
     * never flooded or custodied), for AckSync to send straight to a linked author. **Unsigned** when it
     * sealed v3 (ADR 059): its AEAD's associated data binds id, sender, sentAt, recipient and the ratchet
     * header, so the frame signature carried nothing the recipient could not already check — and the
     * 64 bytes it cost were the difference between one packet and two on every fast plane. Signed as before
     * toward a peer that seals v2.
     */
    private suspend fun sealDeliveryTick(
        authorId: String,
        ackIds: List<String>,
    ): WireEnvelope? =
        // Never under an init: the v3 form goes unsigned, and an unsigned frame carries none (revision 49, a set peer's).
        sealDeliveryTickEnvelope(authorId, ackIds, carriesInit = false)?.let { tick ->
            if (tick.v3) unsigned(tick.env).also { metrics.onTickUnsigned() } else sign(tick.env, relay = false)
        }

    /**
     * The custody-escalated form: the same sealed tick ORIGINATED (`relay = true` — flooded, custodied,
     * spool-eligible via the DM-scope frame-set rule) so it converges to an author who is out of link
     * range, exactly like the message it acks. Returns false when the seal fails and AckSync should
     * fall back to its per-id cleartext entries.
     *
     * A DM ✓✓ ([answer]) files itself in the pipeline's re-ack ledger here and never in [sealTick], which also serves
     * AckSync's group ticks and whose list holds the riders: [ackIds] alone, once the frame is originated, so a copy
     * landing later reads it as answered (#300, ADR 2026-10.8hn6's 2026-11-06 amendment). A decline files nothing.
     */
    private suspend fun originateDeliveryTick(
        authorId: String,
        ackIds: List<String>,
        riderCap: Int = AckSync.MAX_BATCH_ACKS,
        // The DM ✓✓ for DMs that came over the board ([flushDmAcks]): sealed as an answer only, and offered back over
        // LoRa compact. AckSync's group and commons escalations are neither — a room or group ✓✓ never airs (rp3s).
        fromBoard: Boolean = false,
        // Sealed as an answer without the compact offer: a held ✓✓'s retry ([flushHeldTicks]).
        answer: Boolean = fromBoard,
        // A DM ✓✓, recorded in the 8hn6 ledger: every answer, and a consent-held ✓✓ sealed as a tick ([flushWithheldTicks]).
        dmReceipt: Boolean = answer,
        // [sealTick]'s: false only for a first delivery's ✓✓ released by the classical path ([releaseOutsideSet]).
        quietGate: Boolean = true,
        // What the compact copies cover when that is more than the signed tick seals: a batch's answered ids still air
        // ([flushDmAcks]), in the same offer and under this tick's id.
        compactIds: List<String> = ackIds,
    ): TickSent {
        // The best carrier there is (ADR 2026-09.aa27): this frame is already sealed to that author, already
        // originated and already custodied, so the room ticks waiting for a ride cost it a few bytes and no
        // row of their own. [riderCap] caps the signed tick at `DmAckCoalescer.MAX_LORA_TICK_ACKS` ids in all, riders
        // included (ADR 2026-09.y5f3); it no longer airs, and the compact copies below chunk on their own cap.
        val riding = ackSync.takeRiding(authorId, riderCap - ackIds.size)
        // Owed reads toward this author ride the signed tick (it is originated `relay = true`, ADR 2026-11.z6jw), after the
        // room riders and inside the same cap; never in [ackIds] (the 8hn6 ledger records those) nor [compactIds] (those
        // air: the compact copies carry the bits of their own ids alone, read in [offerLoraTicks]).
        val tick =
            when (
                val sealed =
                    sealTick(
                        authorId,
                        ackIds + riding,
                        answer = answer,
                        readRiderLimit = riderCap - ackIds.size - riding.size,
                        quietGate = quietGate,
                    )
            ) {
                is TickSeal.Sealed -> {
                    sealed.tick
                }

                TickSeal.Declined -> {
                    ackSync.giveBackRiding(authorId, riding)
                    return TickSent.DECLINED
                }

                TickSeal.CannotSeal -> {
                    ackSync.giveBackRiding(authorId, riding)
                    return TickSent.CANNOT_SEAL
                }

                TickSeal.NotSent -> {
                    ackSync.giveBackRiding(authorId, riding)
                    return TickSent.NOT_SENT
                }
            }
        val readRiders = tick.riders
        var handed = false
        try {
            originateSigned(tick.env)
            handed = true
        } finally {
            if (!handed) readSync.giveBack(readRiders)
        }
        if (dmReceipt) {
            metrics.onDmReceiptSealed(if (fromBoard) DmReceiptPath.COALESCER_FLUSH else DmReceiptPath.HELD_FLUSH)
            pipeline.recordDmReceipts(authorId, ackIds, tick.rootTag, tick.env.id, tick.env.sentAt)
        }
        metrics.onReceiptCustodied()
        ackSync.rode(riding)
        metrics.onReceiptRidden(riding.size)
        // Originated, so every id whose bit it carries is told (ADR 2026-11.z6jw) — after the hand-off, never before. Never
        // filed in the 8hn6 ledger: a read rider is not a ✓✓ this path answers.
        readSync.giveBack(readRiders - tick.read)
        readSync.told(authorId, tick.read, tick.rootTag, riders = readRiders.size)
        // A root that moved between the seal and the record (the stage 3 crypto review): held again for the flush, under the
        // caller's claim, after the bookkeeping above since it suspends.
        if (dmReceipt) pipeline.reHoldIfRootMoved(authorId, ackIds, tick.rootTag)
        // Its compact copies for the LoRa plane (ADR 2026-10.x9fa): the same ids, in one-packet ticks — the DM path only.
        // The DM ids alone: the room ticks riding the signed tick never air (ADR 2026-10.rp3s), and one past ten would cost
        // the compact ✓✓ a second packet.
        if (fromBoard) offerLoraTicks(authorId, tick.env.id, tick.env.sentAt, compactIds)
        return TickSent.SENT
    }

    /**
     * [ReadSync]'s standalone form (ADR 2026-11.z6jw): owed reads toward [authorId] as one `CTL_RECEIPT` with every bit set,
     * sealed as an answer (never an X3DH init: a decline leaves them owed for the next root move) and originated
     * `relay = true` — flooded, custodied, spool-eligible, ADR 033's escalated tick. No room rider, no LoRa copy, never
     * the 8hn6 ledger, never re-sent: custody retries it.
     */
    private suspend fun originateReads(
        authorId: String,
        ids: List<String>,
    ): ReadSync.Sent =
        when (val sealed = sealTick(authorId, ids, answer = true)) {
            is TickSeal.Sealed -> {
                originateSigned(sealed.tick.env)
                ReadSync.Sent.Told(sealed.tick.rootTag)
            }

            TickSeal.Declined -> {
                ReadSync.Sent.Declined
            }

            // Not sent toward a set peer with no live session: the reads stay owed in [readSync], the frame isn't kept.
            TickSeal.CannotSeal, TickSeal.NotSent -> {
                ReadSync.Sent.CannotSeal
            }
        }

    /**
     * [ReadSync]'s quick form toward a near author: the same answer-only receipt, `relay = false` — unsigned when it sealed
     * v3 (ADR 059: the receiver's unsigned door admits a `CTL_RECEIPT`), signed toward a v2 peer — handed to
     * [MeshTransport.fastSend], which takes a live link where one is up and the short-range fast plane otherwise. Never
     * flooded, custodied or spooled, never on LoRa, and it tells nothing. False when nothing was sealed.
     */
    private suspend fun quickReads(
        authorId: String,
        ids: List<String>,
    ): Boolean {
        // A block that landed after the wake armed (security review, 2026-11-16): `watchReads`' drop of the owed marks runs
        // on its own collector, so the list is read again here rather than trusted to have won the race.
        if (authorId in settings.blockedNodeIds.first()) return false
        val tick = (sealTick(authorId, ids, answer = true, releasesHeld = false) as? TickSeal.Sealed)?.tick ?: return false
        val wire = if (tick.v3) unsigned(tick.env).also { metrics.onTickUnsigned() } else sign(tick.env, relay = false)
        transport.fastSend(wire, Peer(authorId))
        return true
    }

    /**
     * [ReadSync]'s spool form: the same answer-only receipt, signed `relay = false` and pushed straight into [authorId]'s
     * scope ([ScopeSync.pushDirect], ADR 2026-09.y5f3), no custody row. A seal no spool took tells nothing.
     */
    private suspend fun spoolReads(
        authorId: String,
        ids: List<String>,
    ): ReadSync.Sent {
        // The quick wake pushes here a second after the read, so a block that landed meanwhile is read again, as
        // [quickReads] does: the drop of the owed marks runs on its own collector.
        if (authorId in settings.blockedNodeIds.first()) return ReadSync.Sent.CannotSeal
        // A held ✓✓ for these ids is answered only by a push a spool took: one no spool took carries nothing (crypto review,
        // 2026-11-16, made frequent by the quick wake).
        val sealed = sealTick(authorId, ids, answer = true, releasesHeld = false)
        val tick =
            (sealed as? TickSeal.Sealed)?.tick
                ?: return if (sealed == TickSeal.Declined) ReadSync.Sent.Declined else ReadSync.Sent.CannotSeal
        val pushed = scopeSync?.pushDirect(authorId, tick.env, sign(tick.env, relay = false)) == true
        if (!pushed) return ReadSync.Sent.NotPushed
        releaseHeldTicks(authorId, ids)
        return ReadSync.Sent.Told(tick.rootTag)
    }

    /** What [originateDeliveryTick] did with a tick; `NOT_SENT`: a set peer's with no live session (revision 52), held nowhere. */
    private enum class TickSent { SENT, DECLINED, CANNOT_SEAL, NOT_SENT }

    /**
     * The ride deadline's spool form (ADR 2026-09.y5f3): the same sealed tick, **signed** and `relay = false`
     * — signed because `ScopeCrypto.seal` takes the 64-byte signature, `relay = false` because it is pushed
     * straight into the author's scope(s) through [ScopeSync.pushDirect] and never originated, so no
     * custody row and no frame on the radios. Null when the seal fails; `pushed = false` when no connected
     * spool took it, and AckSync keeps the signed wire as an owed entry that rides every other path.
     */
    private suspend fun spoolDeliveryTick(
        authorId: String,
        ackIds: List<String>,
    ): AckSync.SpoolTick? {
        // The push is a telling form (ADR 2026-11.z6jw): owed reads ride it, and are told only if a spool took it. A push no
        // spool took leaves them owed, though AckSync re-sends the bytes as an owed entry (a duplicate read at most).
        val tick = sealDeliveryTickEnvelope(authorId, ackIds, readRiderLimit = ReadMask.MAX_IDS - ackIds.size) ?: return null
        val readRiders = tick.riders
        val wire = sign(tick.env, relay = false)
        val pushed =
            try {
                scopeSync?.pushDirect(authorId, tick.env, wire) == true
            } finally {
                readSync.giveBack(readRiders - tick.read)
            }
        if (pushed) {
            metrics.onReceiptSpooled()
            readSync.told(authorId, tick.read, tick.rootTag, riders = readRiders.size)
        } else {
            readSync.giveBack(readRiders)
        }
        return AckSync.SpoolTick(wire, pushed)
    }

    /** Whether a connected spool heard from [authorId] within `SPOOL_COVER_MS` — AckSync's first route. */
    private fun isSpoolPresent(authorId: String): Boolean = scopeSync?.presentPeers(clock(), SPOOL_COVER_MS)?.contains(authorId) == true

    @Volatile
    private var spoolPresent: Set<String> = emptySet()

    /**
     * The spool's present set changed (ADR 2026-09.y5f3): the LoRa plane's Internet cover follows it, and a
     * peer that just appeared gets the same treatment as a radio sighting — a parked room tick or a
     * backed-off sealed tick toward it is tried now.
     */
    private fun onSpoolPresenceChanged(present: Set<String>) {
        val newcomers = present - spoolPresent
        spoolPresent = present
        transport.coveredByInternet(present)
        if (newcomers.isEmpty()) return
        sessionScope?.launch { newcomers.forEach { ackSync.onReachable(Peer(it)) } }
    }

    /**
     * The LoRa-held receipts a DM to [recipientId] may carry inline (ADR 054): none for a group or a peer
     * without [Protocol.CAP_INLINE_ACK], and only as many as the composer's one-packet LoRa budget
     * (`LoraSizeHint.DM_BODY_BYTES`) leaves room for. The compact copy sheds them if it still will not fit one packet
     * (`compactCopyOf`), and gives back the ones it held for the board; the signed copy always keeps them.
     * Taken out of the coalescer here; [sendChat] gives them back if the seal falls short of v2.
     */
    private suspend fun inlineAcksFor(
        recipientId: String?,
        group: GroupInfo?,
        text: String,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        replying: Boolean,
        attached: Boolean,
    ): InlineAcks {
        if (recipientId == null || group != null) return InlineAcks()
        val waiting = dmAcks.pending(recipientId).size + dmAcks.ridingFor(recipientId) + ackSync.ridingFor(recipientId)
        if (waiting == 0) return InlineAcks()
        val peer = peers.find(recipientId) ?: return InlineAcks()
        if ((peer.capabilities ?: 0L) and Protocol.CAP_INLINE_ACK == 0L) return InlineAcks()
        // A styled body's ranges ride in the same frame (ADR 2026-10.p95v), and so do its declared languages (ADR
        // 2026-10.t2h6), both counted at the named layout's two-byte key: the larger of the two seal forms, so a fallback
        // to v2 never overflows.
        // The recipient's own compact budget (ADR 2026-11.gsqu, Stage 1a.4): Meshtastic's 168 B, so the 160-B body budget.
        val plaintext = loraDirectSink(recipientId)?.budgetFor(recipientId)?.plaintextBytes ?: LORA_DIRECT_PLAINTEXT_BYTES
        val room =
            LoraSizeHint.budget(plaintext - DM_BODY_MARGIN_BYTES, replying, attached) - LoraSizeHint.utf8Length(text) -
                StyleSpans.wireCost(styles, StyleKey.NAMED) - declared.wireCost(named = true)
        val fit = (room / INLINE_ACK_BYTES).coerceIn(0, MAX_INLINE_ACKS)
        if (fit == 0) return InlineAcks()
        // DM acks take the slots first: someone is waiting on each of those and this ride is the only path
        // they have that costs nothing. A room ack has no single addressee waiting and is content to catch
        // the next carrier, so it fills what is left.
        // Among the DM acks, the ones whose compact tick already failed to land go first: they have waited longest, and
        // a DM the user writes is the ride they were held for (ADR 2026-10.x9fa's 2026-11-19 amendment).
        val dmRiding = dmAcks.takeRiding(recipientId, fit)
        val dm = dmAcks.take(recipientId, fit - dmRiding.size)
        return InlineAcks(dm = dm, dmRiding = dmRiding, room = ackSync.takeRiding(recipientId, fit - dmRiding.size - dm.size))
    }

    /**
     * The receipt ids one outbound DM carries inline, split by the hold each came from — [dmAcks]' timed hold for a DM
     * receipt held off the board (ADR 054), its ride-only hold for one whose compact tick did not land ([dmRiding], ADR
     * 2026-10.x9fa's 2026-11-19 amendment), [AckSync]'s ride hold for a broadcast-room tick waiting for a frame going
     * that way (ADR 2026-09.aa27). The split exists only for the give-back: a seal that falls short of v2 carries none,
     * and putting them back in the wrong hold would lose them, re-tick a failed tick on a timer, or originate a custody
     * row for a room tick.
     */
    private class InlineAcks(
        val dm: List<String> = emptyList(),
        val dmRiding: List<String> = emptyList(),
        val room: List<String> = emptyList(),
    ) {
        /** Every DM ack carried, the ride-only ones first: what the board's compact copy may shed. */
        val dmAll: List<String> get() = dmRiding + dm

        val ids: List<String> get() = dmAll + room
    }

    /**
     * Flushes a coalesced batch of LoRa-held DM receipts (ADR 054): one sealed tick covering every id still unanswered,
     * or — the seal failing (author unpinned meanwhile) — the cleartext receipt per id, AckSync's fallback rule. An id
     * already answered in this era ([InboundPipeline.claimUnansweredDmAcks]: its signed copy took an instant receipt, a
     * held flush got there first) is not sealed again (#300), and still gets its compact tick, so an author who hears
     * only the board keeps a prompt ✓✓; so does one another path is sealing right now, which that call also holds. The
     * compact ticks go in one offer under the signed tick's id; a fresh id only
     * when no signed tick goes at all, never an earlier receipt's. A compact tick is not a receipt in custody, so the
     * ledger never hears of it.
     */
    private suspend fun flushDmAcks(
        authorId: String,
        ackIds: List<String>,
    ) {
        // The best carrier there is (ADR 2026-09.aa27): this frame is already sealed to that author, already
        // originated and already custodied, so the room ticks waiting for a ride cost it a few bytes and no
        // row of their own. Field case: the pocket member that owed two room ticks originated exactly this
        // frame 3 minutes later for an unrelated DM ack, and they would have crossed there instead of
        // waiting 45 minutes for a link.
        val unanswered = pipeline.claimUnansweredDmAcks(authorId, ackIds)
        try {
            // Every id answered: no signed tick. An empty list would seal a tick of riders alone.
            if (unanswered.isEmpty()) {
                offerLoraTicks(authorId, FrameId.new(), clock(), ackIds)
                return
            }
            val sent =
                originateDeliveryTick(
                    authorId,
                    unanswered,
                    riderCap = DmAckCoalescer.MAX_LORA_TICK_ACKS,
                    fromBoard = true,
                    compactIds = ackIds,
                )
            when (sent) {
                TickSent.SENT -> {
                    metrics.onReceiptCoalesced(unanswered.size - 1)
                }

                // No session the author holds yet (ADR 2026-10.x9fa): the board's compact ticks alone, under a fresh id, and
                // never the cleartext receipt — a sealed tick is not downgraded (ADR 018). The signed ✓✓ is the re-ack each
                // DM's signed copy draws once its ratchet-only open lands (`InboundPipeline.loraDirectCopyTaken`).
                // Held before the offer, which suspends: the answer can commit inside it, and a root flush that found
                // nothing would leave these for a heal. Finding them under our claim, it contests, and the release wakes it.
                TickSent.DECLINED -> {
                    holdDeclinedTicks(authorId, unanswered)
                    offerLoraTicks(authorId, FrameId.new(), clock(), ackIds)
                }

                // A set peer with no live session (revision 52): nothing goes and nothing is held.
                TickSent.NOT_SENT -> {}

                TickSent.CANNOT_SEAL -> {
                    flushDmAcksUnsealed(authorId, ackIds, unanswered)
                }
            }
        } finally {
            pipeline.releaseDmAcks(authorId, unanswered)
        }
    }

    /**
     * Whether [authorId] could read a sealed tick right now — AckSync's escalation gate. A stale `true`
     * only costs a failed seal at flush time (which falls back to cleartext entries), so this stays a
     * cheap pin + capability check rather than a dry-run seal.
     */
    private suspend fun canSealTickTo(authorId: String): Boolean {
        val peer = peers.find(authorId) ?: return false
        return (peer.capabilities ?: 0L) and Protocol.CAP_RATCHET != 0L && peer.pubKey != null
    }

    /** Resolves the published key bundles for a DM recipient or a group's members (excluding us). */
    private suspend fun recipientBundles(
        recipientId: String?,
        group: GroupInfo?,
        me: String,
    ): Map<String, PublicKeyBundle> {
        val targets =
            when {
                group != null -> group.members.filter { it != me }
                recipientId != null -> listOf(recipientId)
                else -> emptyList()
            }
        // A bundle whose wrap key X25519 refuses (a low-order point a forged profile published, #172) is skipped as a
        // member whose key we don't know is: nobody could wrap to it, and refusing the whole message for it would
        // leave every other member of the group without the post.
        return targets
            .mapNotNull { nodeId ->
                peers
                    .find(nodeId)
                    ?.pubKey
                    ?.let { PublicKeyBundle.decode(it) }
                    ?.takeIf { RatchetCrypto.acceptsPublicKey(it.dhPublicKey()) }
                    ?.let { nodeId to it }
            }.toMap()
    }

    /**
     * The identity a DM or group attachment goes out under: its content-addressed hash, plus its base64 key — null
     * only for a room picture forwarded under its own public, key-less name (ADR 2026-10.mptm).
     */
    private data class SealedAttachment(
        val hash: String,
        val key: String?,
    )

    /**
     * Encrypts the ingested (plaintext) attachment to a fresh key, stores the ciphertext blob under its
     * ciphertext hash (so the existing content-addressed pull/dedup still works), and drops the now-
     * unreferenced plaintext blob.
     *
     * Unless the file already goes by an identity here ([AttachmentStore.Ingested.reuse], ADR 2026-10.mptm): then
     * that identity is the answer and nothing is sealed, so every phone holding it — carriers included — pulls nothing.
     * A room picture keeps its key-less name and its blob; a sealed one keeps its ciphertext and key. If that blob
     * went between the pick and the send, it is sealed fresh as ever. [requireKey] (a commons post, ADR 2026-10.xhfr)
     * reuses a sealed identity only: a key-less one's address is its plaintext's, which the room must never name.
     */
    private suspend fun sealAttachment(
        attachment: AttachmentStore.Ingested,
        requireKey: Boolean = false,
    ): SealedAttachment? {
        attachment.reuse?.takeIf { blobs.exists(it.hash) && (!requireKey || it.key != null) }?.let { held ->
            if (held.hash != attachment.hash) blobs.deleteIfUnreferenced(attachment.hash)
            return SealedAttachment(held.hash, held.key)
        }
        val plain = blobs.bytes(attachment.hash) ?: return null
        val sealed = AttachmentCrypto.seal(plain)
        val ctHash = sha256Hex(sealed.blob)
        blobs.insert(ctHash, attachment.mime, sealed.blob)
        blobs.deleteIfUnreferenced(attachment.hash)
        return SealedAttachment(ctHash, b64(sealed.key))
    }

    /**
     * Floods a group metadata update (e.g. a rename) immediately, independent of any chat message, so
     * members converge without waiting for the next message. The receiver applies it last-writer-wins on
     * the group-update frame's `sentAt`; the local store has already been updated by the caller.
     */
    override suspend fun sendGroupUpdate(group: GroupInfo) {
        originateSigned(
            RelayEnvelope(
                type = FrameType.GROUP_UPDATE,
                id = FrameId.new(),
                senderId = identity.nodeId(),
                sentAt = clock(),
                group = group,
                payload = EMPTY_PAYLOAD, // the roster rides in `group`; no per-type content
            ),
        )
    }

    /**
     * Floods a signed `groupleave` frame announcing that we've left [groupId], so the remaining members
     * drop us from their roster and show a status notice. Sent on departure (before the local tombstone);
     * the leaver is the signer, so a forged leave can't evict anyone else. Custodied like any group frame
     * (`FrameType.isCustodial`), so it reaches members offline at the moment of leaving — which is what
     * bounds how *eventual* their leave-rekey is (docs/GROUP_FORWARD_SECRECY.md #6.1).
     */
    override suspend fun sendGroupLeave(groupId: String) {
        val me = identity.nodeId()
        // The thread is left: nothing held for it will fold any more (ADR 2026-12.awwd).
        runCatchingUnlessCancelled { pendingEdits.forgetConversation(groupId) }
            .onFailure { Log.w(TAG, "held edits drop failed: ${it.message}") }
        val env =
            RelayEnvelope(
                type = FrameType.GROUP_LEAVE,
                id = FrameId.new(),
                senderId = me,
                sentAt = clock(),
                payload = WireCodec.encodePayload(GroupLeaveContent(groupId)),
            )
        val wire = sign(env)
        originateWire(wire, env)
        // Into the group's scope before the caller marks the group left: the leave purges the root, and a derivation then
        // drops the only scope the leave may ride (`ScopeFrames.eligibleForGroup`), whether or not a push round ran first.
        val pushed = runCatchingUnlessCancelled { scopeSync?.pushGroupLeave(groupId, env, wire) }.getOrNull()
        if (pushed == false) Log.i(TAG, "group leave ${env.id} for $groupId reached no relay before the leave")
    }

    override suspend fun leaveGroup(groupId: String) =
        // Off the caller's thread (the group screen's is Main): signing, custody and the tombstone run on the session's.
        withContext(NonCancellable + sessionDispatcher) {
            // One order, one place: the leave is told (and in the group's scope, bounded) before the tombstone purges it.
            sendGroupLeave(groupId)
            groups.leave(groupId)
        }

    /** The caller's own freshly minted [frameId] (`MeshController.sendChat`), or a new one; never a malformed id. */
    private fun mintedOrNew(frameId: String?): String {
        require(frameId == null || FrameId.toBytesOrNull(frameId) != null) { "not a canonical frame id" }
        return frameId ?: FrameId.new()
    }

    /**
     * Toggles this device's emoji reaction on [messageId] and floods the change. Tapping the emoji you
     * already chose retracts it; tapping a different one replaces it (one reaction per person). The
     * change is stored optimistically, then propagates **sealed** — a `CTL_REACTION` ctl chat frame —
     * when the target conversation can carry one ([recipientId] = a capable DM peer, or [group] with
     * every member ratchet-eligible), else as the legacy cleartext `reaction` frame (a broadcast-room
     * target always: the room is plaintext by design). `sentAt` is the wall clock used for
     * last-writer-wins so concurrent reactors across the mesh converge, whichever form each one rode.
     * An emoji the wire refuses ([isValidReactionEmoji]) is logged and ignored before the optimistic
     * row — the picker can't produce one, but the debug bridge can.
     */
    override suspend fun sendReaction(
        messageId: String,
        emoji: String,
        recipientId: String?,
        group: GroupInfo?,
    ) {
        if (!isValidReactionEmoji(emoji)) {
            Log.w(TAG, "reaction refused: ${emoji.length} units on $messageId")
            return
        }
        // Only a peer is a recipient. A room id (the Meshtastic room, a commons) has no session to seal for, so it
        // would reach the cleartext flood below and name a private room's message to every node in range.
        if (recipientId != null && Conversations.kindFor(recipientId) != ConversationKind.DM) {
            Log.w(TAG, "reaction refused: $recipientId is not a peer")
            return
        }
        // Nor a bridged room's post: its row id is derivable from the air, and a Knit flood naming it would tell every Knit
        // node what we reacted to. The MeshCore room reacts in its own form ([sendMeshcoreReaction]); the Meshtastic room
        // takes none (ADR 2026-10.xhfr).
        if (messages.conversationOf(messageId)?.let(Conversations::isBridgedRoom) == true) {
            Log.w(TAG, "reaction refused: a bridged room's post")
            return
        }
        val me = identity.nodeId()
        val next = if (reactions.currentEmoji(messageId, me) == emoji) null else emoji
        // Above our own row's stamp: a seal toward a set peer stamps the row with its draw (§8, revision 147), which can run
        // up to θ ahead of the clock, and a change made inside that would otherwise lose to the state it replaces.
        val now = maxOf(clock(), (reactions.updatedAt(messageId, me) ?: Long.MIN_VALUE) + 1)
        reactions.apply(ReactionEntity(messageId, me, next, now))
        if (sealReaction(messageId, next, me, now, recipientId, group)) return
        if (recipientId != null || group != null) metrics.onReactionSealedFallback()
        originateSigned(
            RelayEnvelope(
                type = FrameType.REACTION,
                id = FrameId.new(),
                senderId = me,
                sentAt = now,
                payload = WireCodec.encodePayload(ReactionContent(messageId, next)),
            ),
        )
    }

    /**
     * Seals a DM/group-target reaction as a `CTL_REACTION` ctl frame (the sealed replacement for the
     * mesh-wide cleartext `reaction` flood, which leaked who reacted with what to which message — to
     * non-members included). A DM target rides the pairwise ratchet, a group target the sender-key
     * chain via [sealGroupRatchet] (all-or-nothing eligibility, may mint + distribute a seed — exactly
     * like a group chat). Returns false — caller floods the legacy cleartext frame — for a broadcast
     * target (the room is plaintext by design), an incapable peer/group, or a failed seal; true, with nothing sent, for
     * a group gone or left by the seal ([sealGroupRatchet]'s departure guard). **Never
     * v1-wraps a ctl** (a pre-ratchet build would decrypt it, strip the unknown field, and persist an
     * empty bubble); the sealDm/sealGroupRatchet-direct path is the ctl-sender precedent.
     */
    private suspend fun sealReaction(
        messageId: String,
        emoji: String?,
        me: String,
        now: Long,
        recipientId: String?,
        group: GroupInfo?,
    ): Boolean {
        val content = MessageContent(body = "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload(messageId, emoji))
        return when {
            group != null -> sealGroupReaction(group, me, now, content)
            recipientId != null && recipientId != me -> sealDmReaction(recipientId, me, now, content)
            else -> false // broadcast target: the room is plaintext by design
        }
    }

    private suspend fun sealGroupReaction(
        group: GroupInfo,
        me: String,
        now: Long,
        content: MessageContent,
    ): Boolean {
        val id = FrameId.new()
        val sealed =
            when (val sealing = sealGroupRatchet(group, me, content, MessageCrypto.header(id, me, now, group.id))) {
                is GroupSealing.Sealed -> sealing.env

                is GroupSealing.Unsealed -> return false

                // Left by the seal: handled, and nothing goes — never the cleartext flood the caller sends for a false.
                GroupSealing.Gone -> return true
            }
        originateSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = now,
                group = group,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed)),
            ),
        )
        metrics.onReactionSealed()
        return true
    }

    private suspend fun sealDmReaction(
        recipientId: String,
        me: String,
        now: Long,
        content: MessageContent,
        // A held reaction's retry: its compact copy aired when it was first declined, and a second decline re-holds it
        // without airing it again.
        retry: Boolean = false,
    ): Boolean {
        val peer = peers.find(recipientId)
        val bundle = peer?.pubKey?.let { PublicKeyBundle.decode(it) }
        val capable = bundle != null && (peer.capabilities ?: 0L) and Protocol.CAP_RATCHET != 0L
        if (!capable) return false
        val id = FrameId.new()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, recipientId) }
        val (plaintext, scheme) = content.sealBytes(peer.readsCryptoV3())
        // The keep set reads DataStore and Room: read before the unit opens, never inside it (RatchetSessions' `pqKept`).
        val kept = ratchet.keptForSeal(recipientId)
        val sealed =
            when (
                val outcome =
                    writeTx.transact {
                        ratchet
                            .sealAnswer(
                                recipientId,
                                bundle.dhPublicKey(),
                                ratchetPrekeyOf(peer),
                                plaintext,
                                aad,
                                now,
                                scheme,
                                named = content::encode,
                                keptRead = kept,
                            ).also { stampOwnReaction(it, content, me) }
                    }
            ) {
                is RatchetSessions.AnswerSeal.Sealed -> {
                    outcome
                }

                // A reaction answers the peer (ADR 2026-10.x9fa): with no session they hold yet it must not open one, nor
                // fall back to the cleartext flood. Its compact copy airs now; the signed one waits for the session.
                RatchetSessions.AnswerSeal.Declined -> {
                    if (!retry) offerLoraDirect(recipientId, FrameId.new(), now, content, DirectKind.REACTION)
                    holdReaction(recipientId, content, now)
                    return true
                }

                // Exhaustive only: an answer toward a set peer with no live session is held as [Declined] (revision 65 §5).
                RatchetSessions.AnswerSeal.NotSent -> {
                    holdReaction(recipientId, content, now)
                    return true
                }

                // Quiet and Withheld only come from a gated or init-carrying [RatchetSessions.sealCtl], never from sealAnswer:
                // exhaustive only.
                RatchetSessions.AnswerSeal.CannotSeal, RatchetSessions.AnswerSeal.Quiet, RatchetSessions.AnswerSeal.Withheld -> {
                    return false
                }
            }
        if (sealed.env.v == EncEnvelope.VERSION_DM_V3) metrics.onDmSealedV3()
        originateSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = sealed.sentAt,
                recipientId = recipientId,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed.env)),
            ),
        )
        metrics.onReactionSealed()
        // A held reaction's retry: its compact copy aired when it was first declined. Otherwise it shares the signed copy's stamp.
        if (!retry) offerLoraDirect(recipientId, id, sealed.sentAt, content, DirectKind.REACTION)
        return true
    }

    /**
     * Our own reaction row for [content]'s message takes the stamp [outcome] went out on, in the seal's own unit (the
     * session-set contract §8, revision 147), so row and frame keep one clock: our frame echoed back ties and changes
     * nothing, and our next change stamps after it ([sendReaction]). Always applied: last-writer-wins per (message,
     * reactor) refuses a stamp at or below the row's, so a classical seal on the tap's own time is a no-op, and a flush
     * whose draw equals the clock still moves a row that holds the earlier tap time. The emoji is the one sealed, which
     * is our current state.
     *
     * The seal's own critical section ends before this unit commits, and hands its sending effects on then
     * ([RatchetSessions]' `locked`). So if this write throws, the unit rolls back the seal while an effect it fired (a
     * re-seal run) may already have gone; the run's generation check absorbs it.
     */
    private suspend fun stampOwnReaction(
        outcome: RatchetSessions.AnswerSeal,
        content: MessageContent,
        me: String,
    ) {
        val stamp = (outcome as? RatchetSessions.AnswerSeal.Sealed)?.sentAt ?: return
        val rp = content.rp ?: return
        reactions.apply(ReactionEntity(rp.messageId, me, rp.emoji, stamp))
    }

    /**
     * DM reactions whose signed copy [sealDmReaction] declined — no session the peer holds yet (ADR 2026-10.x9fa) — kept
     * until one is: re-sealed when the session's root moves ([RatchetSessions.rootChanges]) and on every heal, the newest
     * per message only (a reaction is last-writer-wins on its stamp). Toward a set peer the flush seals our current state
     * under a fresh stamp ([flushHeldReactions], revision 147); toward anyone else the held copy under its original stamp.
     * In memory: a process that dies first loses the signed copy, while the compact copy already aired; the peer's next
     * frame confirms and a later reaction goes signed as ever.
     */
    private val heldReactions = HeldReactions()

    /** Whether a reaction to [peerId] is held now: read by tests. */
    internal fun holdsReactionFor(peerId: String): Boolean = peerId in heldReactions.peers()

    /**
     * Holds [content] toward [peerId] ([heldReactions]); past the budget of peers outside the keep set (revision 177, its own
     * of the same size as the held ✓✓'s), the peer held longest that the keep set doesn't keep loses its holds.
     */
    private suspend fun holdReaction(
        peerId: String,
        content: MessageContent,
        at: Long,
    ) {
        if (!heldReactions.hold(peerId, content, at)) return
        val evicted = heldReactions.trim(outsideKeepSet(heldReactions.peers()))
        if (evicted.isNotEmpty()) Log.i(TAG, "held reactions: ${evicted.size} peer(s) past the cap evicted, oldest first")
    }

    /**
     * Of [authors], those outside the keep set (revision 177's budget): empty when the keep set can't be read, so the bounds
     * then apply the total alone.
     */
    private suspend fun outsideKeepSet(authors: Collection<String>): Set<String> =
        runCatchingUnlessCancelled {
            val keepSet = pqKeepSet()
            authors.filterTo(HashSet()) { !keepSet.keeps(it) }
        }.getOrElse {
            Log.w(TAG, "held bounds: the keep set can't be read, the total alone applies: ${it.javaClass.simpleName}")
            emptySet()
        }

    /**
     * Sends what is held toward [peerId]: the ✓✓ held for its consent, then the held answers, then the held reactions.
     * A blocked peer receives nothing held (the session-set contract §8, revision 177).
     */
    internal suspend fun flushHeldReactions(peerId: String) {
        if (peerId in settings.blockedNodeIds.first()) return
        // A ✓✓ held for consent first (revision 173): its frame may carry our flagged start, which the answers then follow.
        flushWithheldTicks(peerId)
        flushHeldTicks(peerId)
        if (peerId in settings.blockedNodeIds.first()) return
        val held = heldReactions.take(peerId)
        if (held.isEmpty()) return
        val me = identity.nodeId()
        // Toward a set peer the reactor's current state goes under a fresh stamp (the session-set contract §8, revision 147):
        // what we hold now, never the held copy's emoji or time. Toward anyone else the held copy, under its own stamp.
        val inSet = runCatchingUnlessCancelled { ratchet.sealsInSet(peerId) }.getOrDefault(true)
        held.forEach { (content, at) ->
            val messageId = content.rp?.messageId
            val sealed =
                if (inSet && messageId != null) {
                    val current =
                        MessageContent(
                            body = "",
                            ctl = MessageContent.CTL_REACTION,
                            rp = ReactionPayload(messageId, reactions.currentEmoji(messageId, me)),
                        )
                    sealDmReaction(peerId, me, clock(), current, retry = true)
                } else {
                    sealDmReaction(peerId, me, at, content, retry = true)
                }
            if (!sealed) Log.w(TAG, "held reaction to $peerId could not be sealed")
        }
    }

    /**
     * Every DM ✓✓ held toward its author, a first delivery's and an answer alike, persisted and bounded ([HeldReceipts]; the
     * session-set contract §8, revision 177). An answer's signed tick was declined — no session the author holds yet (ADR
     * 2026-10.x9fa) — or couldn't seal toward a set peer, and is sealed once a session takes it as one answer, with no
     * compact copy (theirs already aired, or was covered). Without this a decline at the coalescer's flush or at the signed
     * copy's re-ack, with the session answered only later, lost the signed ✓✓ for good wherever the compact one could not
     * cross. A first delivery's goes at its author's entry into the keep set ([flushWithheldTicks]).
     */
    private val held = HeldReceipts(heldReceiptStore, clock)

    // Wakes the held store's writer ([writeHeld]): a hold, a release or a mark changed it. Conflated: one write covers many.
    private val heldChanged = Channel<Unit>(Channel.CONFLATED)

    // Wakes the held store's trim ([trimHeld]): a hold that can't read the keep set itself went past a bound. Apart from
    // the writer, so a bound never waits on a write.
    private val heldOver = Channel<Unit>(Channel.CONFLATED)

    // A delete in a one-to-one thread ([MessageRepository.heldReceiptsDropped]): the held ✓✓ of DMs no longer held go.
    private val heldDmsGone = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)

    /**
     * [peers] left the keep set: the held bounds count them outside from now on. [groupsGone]: a group is no longer
     * accepted, which takes co-members the held bounds can't name with it, so every author counts as outside until the
     * next trim ([keepSetMayHaveShrunk]).
     */
    private fun outsideKeepSetNow(
        peers: Set<String>,
        groupsGone: Boolean,
    ) {
        when {
            groupsGone -> {
                keepSetMayHaveShrunk()
            }

            peers.isNotEmpty() -> {
                held.noLongerKept(peers)
                heldMoved()
            }
        }
    }

    /**
     * The keep set may have lost co-members of a group ([pqKeepSet] keeps an accepted group's): the held bounds count every
     * author as outside until the next trim reads the keep set once ([HeldReceipts.forgetKept], revision 177's crypto review).
     */
    private fun keepSetMayHaveShrunk() {
        held.forgetKept()
        heldMoved()
    }

    /**
     * Every roster route out of the keep set: a group left or deleted, or a member's departure from a roster, which the
     * acceptance pass doesn't see (it watches group ids, not rosters). On every emission of the groups' rows, the first
     * included, [keepSetMayHaveShrunk]: no diff and no distinct operator. Room's flow keeps only the latest rows, so a member
     * added and gone between two emissions is in neither, and the second can equal the first (a join and a leave, ry36),
     * while a trim between them may have read him as kept (round 17's trace, the crypto review of round 18). Room re-queries
     * and emits after every invalidation of `groups`, equal rows or not, so a write after such a trim's read always brings
     * an emission, and its forget either bumps the mark past that read or clears what it promoted. Below the budget the
     * forget costs nothing; over it, the trims coalesce through the conflated [heldOver].
     */
    private fun watchGroupRosters(session: CoroutineScope) {
        session.launch {
            groups
                .observeGroups()
                .retryWhen { e, _ ->
                    // Fails closed: every author counts as outside until a trim reads the keep set, and the watch comes
                    // back after a minute rather than ending for the session (revision 177's reviews).
                    Log.w(TAG, "held bounds: the rosters can't be watched, retried: ${e.javaClass.simpleName}")
                    keepSetMayHaveShrunk()
                    delay(ROSTER_WATCH_RETRY_MS)
                    true
                }.collect {
                    keepSetMayHaveShrunk()
                    metrics.onRosterPass()
                }
        }
    }

    /** The held store changed: its writer runs, and its trim if a bound may be past. Never suspends, so any path may call it. */
    private fun heldMoved() {
        if (held.overBound()) heldOver.trySend(Unit)
        heldChanged.trySend(Unit)
    }

    /** The held store's writer: every author changed since. A write that fails stays owed to the next wake and the 60 s pass. */
    private suspend fun writeHeld() {
        val failed = held.persist()
        if (failed.isNotEmpty()) {
            Log.w(TAG, "held ✓✓: ${failed.size} write(s) failed, owed to the next pass: ${failed.first().javaClass.simpleName}")
        }
    }

    /**
     * Applies the held store's bounds past the per-author one, the keep set read once (revision 177) for the authors held
     * before the read: one held during it, or a keep set that moved or couldn't be read, counts as outside until a later trim.
     */
    private suspend fun trimHeld() {
        val moves = held.keepSetMark()
        val read = held.authors()
        val outside =
            runCatchingUnlessCancelled {
                val keepSet = pqKeepSet()
                read.filterTo(HashSet()) { !keepSet.keeps(it) }
            }.getOrElse {
                Log.w(TAG, "held bounds: the keep set can't be read, the total alone applies: ${it.javaClass.simpleName}")
                null
            }
        val evicted = held.trim(read, outside, moves)
        if (evicted.isEmpty()) return
        Log.i(TAG, "held ✓✓: ${evicted.size} past the bounds evicted, oldest first")
        heldChanged.trySend(Unit)
    }

    /**
     * [heldDmsGone]'s handler: [author]'s held ✓✓ whose DM rows from [author] are gone go too. Any delete in the thread may
     * take [author] out of the keep set (a peer kept only because we wrote to them, our messages deleted), so the held
     * bounds count [author] as outside until the next trim reads the keep set ([HeldReceipts.noLongerKept]; revision 177's
     * crypto and security reviews): it can only overstate the outside count.
     */
    private suspend fun dropHeldOfGoneDms(author: String) {
        held.noLongerKept(listOf(author))
        heldMoved()
        // Only the ids whose row from [author] is gone, whole thread or not: a hold that lands after the delete stays.
        val ids = held.ids(author, firstDelivery = true) + held.ids(author, firstDelivery = false)
        if (ids.isEmpty()) return
        val present = messages.idsFrom(author, ids)
        held.release(author, ids - present)
        heldMoved()
    }

    /**
     * Reads the held store into memory before anything inbound can hold or flush (the start's first step). A read that fails
     * leaves the store unwritten until the 60 s pass reads it ([HeldReceipts.persist]).
     */
    private suspend fun loadHeld() {
        runCatchingUnlessCancelled { held.load() }.onFailure {
            Log.w(
                TAG,
                "held ✓✓: the store can't be read yet: ${it.javaClass.simpleName}",
            )
        }
    }

    /**
     * Holds [ids] for [authorId]'s signed ✓✓ until a session they hold exists; the pipeline's re-ack lands here too. Never
     * suspends, so a path inside the DM's claim can hold: the bounds past the per-author one are applied by the writer.
     */
    internal fun holdDeclinedTicks(
        authorId: String,
        ids: Collection<String>,
    ) {
        held.hold(authorId, ids, firstDelivery = false)
        heldMoved()
    }

    /** The ✓✓ held for [authorId] now: read by tests. */
    internal fun heldTicksFor(authorId: String): Set<String> = held.ids(authorId, firstDelivery = false)

    /** Whether the held store counts a bound as past now ([HeldReceipts.overBound]): read by tests. */
    internal fun heldOverBound(): Boolean = held.overBound()

    /** Drops [ids] from [authorId]'s held ✓✓: a tick or a receipt covering them was just sealed and sent. */
    internal fun releaseHeldTicks(
        authorId: String,
        ids: Collection<String>,
    ) {
        held.release(authorId, ids)
        heldMoved()
    }

    /**
     * Holds [ackId]'s ✓✓ for [authorId] until the author enters the keep set. Past the budget of authors outside the keep
     * set the one held longest goes, never a kept one (the security review): its ✓✓ is lost if the user accepts it later.
     */
    @VisibleForTesting
    internal suspend fun holdWithheldTick(
        authorId: String,
        ackId: String,
    ) {
        if (held.hold(authorId, listOf(ackId), firstDelivery = true)) trimHeld()
        heldChanged.trySend(Unit)
    }

    /** The ✓✓ held for [authorId]'s consent now: read by tests. */
    internal fun withheldTicksFor(authorId: String): Set<String> = held.ids(authorId, firstDelivery = true)

    /** The authors a ✓✓ is held for until they enter the keep set: read by tests. */
    internal fun withheldAuthors(): List<String> = held.authors(firstDelivery = true)

    /** How many ✓✓ are held in all, of both kinds: read by tests. */
    internal fun heldTickCount(): Int = held.size()

    /**
     * Of [entries], detached from the hold for a flush, those to seal: one `blocked_frames` names is dropped (revision 180:
     * a recorded frame never has a row, so this guards a state no path makes), and a read that fails holds them all again.
     * Null when nothing is left to seal.
     */
    private suspend fun sealable(
        authorId: String,
        entries: List<HeldReceipts.Held>,
    ): List<HeldReceipts.Held>? {
        if (entries.isEmpty()) return null
        val recorded =
            runCatchingUnlessCancelled { entries.filterTo(HashSet()) { messages.isBlockRecorded(authorId, it.id) } }.getOrElse {
                held.restore(entries)
                heldMoved()
                return null
            }
        if (recorded.isNotEmpty()) {
            Log.i(TAG, "held ✓✓: ${recorded.size} in blocked_frames dropped")
            heldMoved()
        }
        return (entries - recorded).ifEmpty { null }
    }

    /**
     * Seals the ✓✓ held for [authorId]'s consent, the ids nothing answered meanwhile, as delivery ticks that may carry an
     * init: toward a peer now in the keep set its frame may start our flagged session (revision 173). One not sealed (still
     * withheld, no session, a seal that failed) goes back to the hold, never in the clear. Detached first, so only the claim
     * stands between this and another path sealing the same id.
     */
    private suspend fun flushWithheldTicks(authorId: String) {
        // A peer outside the keep set would only be withheld again: a heal or a root move never seals toward one (the
        // security review). Its entry or the start's pass sends them.
        if (!held.holds(authorId, firstDelivery = true) || !pqKeepSet().keeps(authorId)) return
        val entries = sealable(authorId, held.take(authorId, firstDelivery = true)) ?: return
        var settled = 0
        try {
            for (chunk in entries.chunked(DmAckCoalescer.MAX_LORA_TICK_ACKS)) {
                // A blocked peer receives nothing held (revision 177).
                if (authorId in settings.blockedNodeIds.first()) break
                sealWithheldChunk(authorId, chunk.map { it.id })
                settled += chunk.size
            }
        } finally {
            if (settled < entries.size) held.restore(entries.drop(settled))
            heldMoved()
        }
    }

    /**
     * One chunk of first deliveries' ✓✓ held for [authorId] ([flushWithheldTicks], [releaseOutsideSet]), under its claim:
     * sealed as a tick that may carry an init. One that doesn't go is held again toward a set peer; toward a peer the set
     * doesn't govern, which a ✓✓ held on a failed set read can be (revisions 174 and 177), it goes as the cleartext receipt,
     * today's classical fallback, never held again. [quietGate]: false for a release by the classical path, which seals as
     * the delivery's own ✓✓ does.
     */
    private suspend fun sealWithheldChunk(
        authorId: String,
        chunk: List<String>,
        quietGate: Boolean = true,
    ) {
        val unanswered = pipeline.claimUnansweredDmAcks(authorId, chunk)
        try {
            val sent =
                unanswered.isEmpty() ||
                    originateDeliveryTick(authorId, unanswered, riderCap = chunk.size, dmReceipt = true, quietGate = quietGate) ==
                    TickSent.SENT
            when {
                sent -> {}

                pipeline.readsSealedInSet(authorId, holding = unanswered) -> {
                    held.hold(authorId, unanswered, firstDelivery = true)
                    heldMoved()
                }

                else -> {
                    val me = identity.nodeId()
                    unanswered.forEach { pipeline.ackCleartext(it, me) }
                }
            }
        } finally {
            pipeline.releaseDmAcks(authorId, unanswered)
        }
    }

    /**
     * [flushDmAcks]' fallback when the signed ✓✓ couldn't seal. Toward a set peer, which reads a sealed ✓✓ and drops a
     * cleartext answer (the session-set contract, revision 173), the ids are held as a decline's are and the board's
     * compact ticks go. Toward an author who can't read a sealed one, the cleartext receipt, and the answered ids keep
     * their compact ticks, as before.
     */
    private suspend fun flushDmAcksUnsealed(
        authorId: String,
        ackIds: List<String>,
        unanswered: List<String>,
    ) {
        if (pipeline.readsSealedInSet(authorId, holding = unanswered)) {
            holdDeclinedTicks(authorId, unanswered)
            offerLoraTicks(authorId, FrameId.new(), clock(), ackIds)
            return
        }
        val me = identity.nodeId()
        unanswered.forEach { pipeline.ackCleartext(it, me) }
        // The answered ids keep their compact ticks: no signed tick went to carry them.
        val answered = ackIds - unanswered.toSet()
        if (answered.isNotEmpty()) offerLoraTicks(authorId, FrameId.new(), clock(), answered)
    }

    /**
     * Seals the held ✓✓ for [authorId], the ids nothing else answered meanwhile. The answers are detached first, so
     * [releaseHeldTicks] finds nothing from here on and only the claim stands between this and a path sealing the same
     * id: a root change wakes this while the commit that moved it carries on to its own re-ack (#300). What a throw leaves
     * unsettled goes back to the hold, or a detached id would be gone with nothing to ask for it again.
     * A blocked peer receives nothing held (revision 177).
     */
    private suspend fun flushHeldTicks(authorId: String) {
        if (!held.holds(authorId, firstDelivery = false) || authorId in settings.blockedNodeIds.first()) return
        val entries = sealable(authorId, held.take(authorId, firstDelivery = false)) ?: return
        val ids = entries.map { it.id }
        // The same ids a sealed-again answer still owes go with this flush, not again on the pacer's minute. The answered
        // record keeps them: they were answered. Off the disk only as each chunk seals: a kill or a throw before it leaves
        // them owed there (revision 68 §4), and a chunk not sealed gives them back to the pacer.
        pipeline.forgetOwedReAnswers(authorId, ids)
        var settled = 0
        try {
            for (chunk in ids.chunked(DmAckCoalescer.MAX_LORA_TICK_ACKS)) {
                if (authorId in settings.blockedNodeIds.first()) break
                val unanswered = pipeline.claimUnansweredDmAcks(authorId, chunk)
                val sealed =
                    try {
                        // Not sent (a set peer with no live session, at a heal): held again, never dropped (revision 65 §5).
                        unanswered.isEmpty() || flushHeldChunk(authorId, unanswered)
                    } finally {
                        pipeline.releaseDmAcks(authorId, unanswered)
                    }
                if (sealed) pipeline.sealedOwedReAnswers(authorId, chunk) else pipeline.unsettledOwedReAnswers(authorId, chunk)
                settled += chunk.size
            }
        } finally {
            if (settled < ids.size) {
                held.restore(entries.drop(settled))
                withContext(NonCancellable) { pipeline.unsettledOwedReAnswers(authorId, ids.drop(settled)) }
            }
            heldMoved()
        }
    }

    /**
     * A claim ended with a ✓✓ waiting behind it (#300): the hold is asked now, off the releasing path, which may be
     * inside `loraDirectLock`. With the mesh stopped it waits in the hold for the next start's heal.
     */
    private fun flushContestedTicks(authorId: String) {
        sessionScope?.launch {
            runRound({ Log.w(TAG, "contested ticks failed: ${it.message}") }) { flushHeldTicks(authorId) }
        }
    }

    /**
     * The pipeline's sealed-again ✓✓ batch ([InboundPipeline.checkSeenCopy], revision 66): sealed as the held flush's
     * chunk, and its ids leave the hold first, so a held answer and a re-answer never both seal a ✓✓ for one id.
     */
    internal suspend fun answerSealedAgain(
        authorId: String,
        ids: List<String>,
    ) {
        releaseHeldTicks(authorId, ids)
        // Revision 65 §5: an answer is held, never dropped. A re-answer that doesn't seal (no live session: NOT_SENT) goes
        // back to the hold its pre-release took it from.
        flushHeldChunk(authorId, ids)
    }

    /**
     * The 60 s pass's flush of answers held for a set peer that now has a live session to seal them under: the hold
     * otherwise flushes only on a root change or a heal, so an answer held just as a session went live waited for the next
     * root move. Then the release of what a fault held, and the held store's write, so one that failed is retried each
     * minute.
     * A blocked peer receives nothing held (revision 177).
     */
    @VisibleForTesting
    internal suspend fun flushHeldTicksNowLive() {
        // Reactions too (the supervisor's ruling on revision 174): a confirmation moves no root, so without this pass a
        // reaction held while our declaration was pending waited for the next heal. [flushHeldReactions] takes the ✓✓ held
        // for consent (a kept peer's only), then the held ✓✓, then the reactions. Each peer is guarded alone: one whose
        // read or flush throws doesn't end the walk for the rest.
        val blocked = settings.blockedNodeIds.first()
        for (peerId in (held.authors(firstDelivery = false) + heldReactions.peers()).distinct() - blocked) {
            runCatchingUnlessCancelled { if (ratchet.answerSessionOf(peerId) != null) flushHeldReactions(peerId) }
                .onFailure { Log.w(TAG, "held answers to $peerId failed: ${it.javaClass.simpleName}") }
        }
        releaseHeldOnFault(blocked)
        if (held.overBound() || held.keepSetUnread()) trimHeld()
        writeHeld()
    }

    /** [InboundPipeline]'s hook: [authorId]'s set read failed while its ✓✓ [ids] were routed, so they were held. */
    private fun noteHeldOnFault(
        authorId: String,
        ids: Collection<String>,
    ) {
        held.markOnFault(authorId, ids)
        heldMoved()
    }

    /**
     * Each author a ✓✓ was held for on a failed set read, read again: still failing, it waits for the next pass; a set peer
     * keeps its holds, which are its rule, and loses only the marks; one the set doesn't govern has the marked ids released
     * by today's classical path ([releaseOutsideSet]), so none waits for a set session that will never exist. Each author is
     * guarded alone.
     * A blocked peer receives nothing held ([blocked], revision 177).
     */
    private suspend fun releaseHeldOnFault(blocked: Set<String>) {
        for (author in held.faultAuthors() - blocked) {
            runCatchingUnlessCancelled {
                val inSet = runCatchingUnlessCancelled { ratchet.sealsInSet(author) }.getOrNull() ?: return@runCatchingUnlessCancelled
                if (inSet) {
                    held.clearFault(author)
                    heldMoved()
                } else {
                    releaseOutsideSet(author, held.takeFaultFirstDeliveries(author))
                }
            }.onFailure { Log.w(TAG, "release of the ✓✓ held for $author failed: ${it.javaClass.simpleName}") }
        }
    }

    /**
     * Sends what was held for [author], a peer the set doesn't govern, on the failed read as today's classical path would
     * have: the first deliveries' ✓✓ [taken] with their marks ([HeldReceipts.takeFaultFirstDeliveries]) sealed as the
     * delivery's own ✓✓ is, or, failing that, as the cleartext receipt; never a ✓✓ held for its consent (round 6, the
     * security review). A chunk that throws, and every one after it, goes back to the hold still marked, so the next pass
     * retries it (crypto and security, round 6).
     * Then its held answers through the held flush, as the heal flushes a peer the set doesn't govern.
     */
    private suspend fun releaseOutsideSet(
        author: String,
        taken: List<HeldReceipts.Held>,
    ) {
        heldMoved()
        // Still marked, so a record read that fails, or a chunk that throws, holds them back for this path.
        val withheld = sealable(author, taken).orEmpty()
        var settled = 0
        try {
            for (chunk in withheld.chunked(DmAckCoalescer.MAX_LORA_TICK_ACKS)) {
                if (author in settings.blockedNodeIds.first()) break
                sealWithheldChunk(author, chunk.map { it.id }, quietGate = false)
                settled += chunk.size
            }
        } finally {
            if (settled < withheld.size) held.restore(withheld.drop(settled))
            heldMoved()
        }
        flushHeldTicks(author)
    }

    /**
     * Whether [chunk]'s ✓✓ went: sealed, or as the legacy receipt. One declined or not sent goes back to the hold (revision
     * 65 §5: held, never dropped): the flush's chunks were detached from it, and a re-answer's were pre-released.
     */
    private suspend fun flushHeldChunk(
        authorId: String,
        chunk: List<String>,
    ): Boolean =
        when (originateDeliveryTick(authorId, chunk, riderCap = chunk.size, answer = true)) {
            TickSent.SENT -> {
                true
            }

            TickSent.NOT_SENT -> {
                holdDeclinedTicks(authorId, chunk)
                false
            }

            TickSent.DECLINED -> {
                holdDeclinedTicks(authorId, chunk)
                false
            }

            // An author who can no longer read a sealed tick at all (no pin, or the ratchet bit gone) gets the legacy receipt,
            // as `flushDmAcks` sends one: the only ✓✓ such a peer reads. A set peer reads a sealed ✓✓ and drops a cleartext
            // answer (the session-set contract, revision 173): its chunk is held, as a decline's is. FSR §7's pairs as
            // before.
            TickSent.CANNOT_SEAL -> {
                if (pipeline.readsSealedInSet(authorId, holding = chunk)) {
                    holdDeclinedTicks(authorId, chunk)
                    false
                } else {
                    val me = identity.nodeId()
                    chunk.forEach { pipeline.ackCleartext(it, me) }
                    true
                }
            }
        }

    /**
     * The person saw [messageIds] (ADR 2026-11.z6jw). Kept: someone else's conversational message, in a DM or a private
     * group (never the Nearby room, a commons or the Meshtastic room), whose author's pinned profile reads a read mask —
     * and only while the setting is on. Recorded durably on our clock and handed to [readSync], which tells the author
     * by ride or by its own deadline. Never for a blocked author or a conversation still a message request (review round
     * 1, N2): a read is never owed, so withholding one reveals nothing — ADR 010's "withholding reveals the block" is about
     * the ✓✓ and the seeds, which stay as they are.
     */
    override suspend fun forgetReadsFor(nodeId: String) {
        runCatchingUnlessCancelled { readSync.onAuthorGone(nodeId) }.onFailure { Log.w(TAG, "read marks drop failed: ${it.message}") }
        // The contact is removed: an edit of theirs still waiting for its original goes too (ADR 2026-12.awwd).
        runCatchingUnlessCancelled { pendingEdits.forgetSender(nodeId) }
            .onFailure { Log.w(TAG, "held edits drop failed: ${it.message}") }
    }

    override suspend fun onMessagesRead(messageIds: Collection<String>) {
        runCatchingUnlessCancelled {
            if (messageIds.isEmpty() || !settings.readReceiptsEnabled.first()) return@runCatchingUnlessCancelled
            val me = identity.nodeId()
            val now = clock()
            val blocked = settings.blockedNodeIds.first()
            val acceptance = acceptance()
            val marks =
                messageIds.distinct().mapNotNull { id ->
                    val row = messages.find(id) ?: return@mapNotNull null
                    val kind = Conversations.kindFor(row.conversationId)
                    val conversational = row.senderId != me && !row.isStatusNotice
                    if (!conversational || (kind != ConversationKind.DM && kind != ConversationKind.GROUP)) return@mapNotNull null
                    if (row.senderId in blocked || !acceptance.isAccepted(row.conversationId)) return@mapNotNull null
                    if (!ReadRiding.readsMask(peers.find(row.senderId)?.capabilities)) return@mapNotNull null
                    ReadMarkEntity(messageId = id, authorId = row.senderId, conversationId = row.conversationId, readAt = now)
                }
            readSync.onRead(marks)
        }.onFailure { Log.w(TAG, "read marks failed: ${it.message}") }
    }

    /**
     * The user tapped "Tap to download" on attachment [hash] (ADR 2026-10.js2p): the approval goes on every row naming
     * it first — the database is what every later re-arm reads — then the fetch is wanted plain, which lifts the
     * fast-only hold at once and asks over whatever plane reaches a holder. Asked first of the sender the database re-arm
     * would name ([RequestHold.askedFirst], #321): the earliest row of ours or of an accepted conversation, never a held
     * request's row the approval just reached and never a blocked sender's, with the fast plane armed toward that sender
     * alone, as delivery does, and pulled through by those rows' deadline ([RequestHold.judging]). Nothing to do once
     * held, or with no row left that fetches it. With the mesh stopped the want is only recorded — there is no neighbour
     * to ask and no session to time it — and the approval on the rows is what the next start's re-arm reads, plain.
     *
     * Runs on the manager's own scope and returns at once: the chat calls it from its view model, and leaving the screen
     * while a re-arm holds [rewantLock] must not cancel the tap. The approval is written before the lock is taken, so it
     * never waits on a re-arm; the want runs under the lock, so a re-arm that read the rows before the approval cannot
     * apply its stale fast-only verdict after it. The want is also marked approved, so no later want of a stale verdict —
     * a delivery that read its row before the tap — can turn it fast-only again (the review of ADR 2026-10.js2p).
     */
    override suspend fun downloadAttachment(hash: String) {
        scope.launch {
            messages.approveAttachmentFetch(hash)
            rewantLock.withLock {
                val me = identity.nodeId()
                val rows = messages.attachmentFetchRows(hash, me)
                // Acceptance and the block list are read here, under the lock and after the rows, as the re-arm reads them.
                val accepted = AcceptanceSnapshot.of(settings, peers, messages, me).acceptedAmong(rows.map { it.conversationId })
                val judging = RequestHold.judging(rows, accepted::contains)
                if (judging.isEmpty()) return@withLock
                val author = RequestHold.askedFirst(rows, accepted::contains, settings.blockedNodeIds.first())
                // The rows' deadline too (#195): a tap on a DM past its custody window asks nobody to pull it through.
                blobExchange.want(
                    hash,
                    author = author,
                    fastOnly = false,
                    approved = true,
                    until = PullThroughGate.until(judging),
                    untilKnown = true,
                )
                author?.let(transport::expectBulkTransfer)
            }
        }
    }

    /**
     * Broadcasts a best-effort "now typing" cue for [conversationId] to nearby peers — the presence ping behind
     * the chat typing indicator. Deliberately NOT [originateSigned]: it must never flood, be custodied, or be
     * parked, so it is signed with `relay = false` (single-hop, like a blob request) and sent only over the
     * coordination-plane fast path — targeted [MeshTransport.fastSend] to a DM recipient, [MeshTransport.fastFanout]
     * to every neighbor for the broadcast room / a group. A fresh [FrameId] each time so the receiver's SeenSet
     * never dedups the next cue. Fire-and-forget: if it doesn't fit the ~255 B channel or no one is reachable it
     * simply no-ops. Scope rides the frame the same way a chat does — [RelayEnvelope.recipientId] for a DM, a
     * compact [TypingContent.groupId] for a group (not the heavy [RelayEnvelope.group] roster, which could blow
     * the coordination-plane size cap).
     *
     * A DM's or a group's cue also goes up as a sig (docs/SPOOL_PROTOCOL.md §7.8): the same signed frame, beside the
     * radio copy, on every connected relay that carries sigs and holds the conversation's current scope, so a contact
     * reachable only over the Internet sees it too. The receiver keeps the first copy by frame id. Nothing is sent on
     * any plane while the person has turned typing indicators off.
     */
    override suspend fun sendTyping(conversationId: String) {
        if (!settings.typingIndicatorsEnabled.first()) return
        val me = identity.nodeId()
        val kind = Conversations.kindFor(conversationId)
        // The bridged board rooms have no typing cue and must not fall through to one. A `typing` frame
        // carries its scope in `recipientId` or `TypingContent.groupId` and this room is neither, so an
        // unguarded cue from here would arrive on every phone in the pocket as a *Nearby* one. The UI
        // already refuses to raise it; this is the net under that, at the layer that mints the frame.
        // The same net under a commons: its scope carries no typing frame at all (§7.4).
        if (kind.isBridged || kind == ConversationKind.COMMONS) return
        val recipientId = if (kind == ConversationKind.DM) conversationId else null
        val groupId = if (kind == ConversationKind.GROUP) conversationId else null
        val env =
            RelayEnvelope(
                type = FrameType.TYPING,
                id = FrameId.new(),
                senderId = me,
                sentAt = clock(),
                recipientId = recipientId,
                payload = WireCodec.encodePayload(TypingContent(groupId)),
            )
        val wire = sign(env, relay = false)
        if (recipientId != null) transport.fastSend(wire, Peer(recipientId)) else transport.fastFanout(wire)
        if (kind == ConversationKind.DM || kind == ConversationKind.GROUP) scopeSync?.sig(conversationId, env, wire.sig, wire.signed)
    }

    /** On startup, sweep orphaned blobs/reactions/pins/receipts and re-request attachment blobs we're still missing. */
    private fun resumePendingFetches(session: CoroutineScope) {
        session.launch {
            reactions.deleteOrphans(clock(), identity.nodeId()) // reclaim reactions left by deleted messages, or off-roster
            pins.deleteOrphans(settings.blockedNodeIds.first()) // ...pins left by them, or on a since-blocked sender's
            receipts.deleteOrphans() // ...and per-recipient delivery rows left by a deleted thread or a retention trim
            sweepExpired() // carried DMs whose TTL elapsed while we were down (the in-memory sets are usually empty)
            // The serve order's group tier, which the restart emptied: read off the group rows alone, after the sweep has told
            // the carry ledger what custody holds, on its own so a failed read stops nothing behind it. Until then a group
            // frame orders with the rest.
            session.launch { runRound({ roundFailed(MeshRound.CUSTODY, it) }) { forwardSync.readRosters() } }
            sweepLocalStorage() // bound the local messages/peers tables against a Sybil flood (Message Requests hardening)
            // The photos refused over their ceiling in earlier sessions stay refused in this one, and the holders passed over
            // for one stay passed over (ADR 2026-11.4ckq); the rows from before DB v30 learn what photo they advertise from
            // their held profile. All before the first face is re-wanted: [rewantFaces] waits for [startSweepsDone].
            blobs.photoRefusals().forEach(blobExchange::refuseAsPhoto)
            blobs.holderMarks().forEach { (hash, holder) -> partials.seedMark(hash, holder) }
            pipeline.backfillAdvertisedAvatars()
            // Reclaim blobs left by attachments staged but never sent (keeps carried ones) — after the sweeps above, so a
            // blob only an evicted peer's avatar, a swept message or an expired carried frame named goes in the same pass
            // rather than at the next start (#234).
            blobs.deleteOrphans()
            startSweepsDone = true
            // An acceptance re-arms at once (#282, [RequestHold]): Accept, Profile → Message, a contact import and a
            // verification fetch a message request's attachments without waiting for the 60 s tick, which still catches a
            // reply and a known sender joining a group. Its own coroutine, since the collector below never returns, and
            // after the sweeps, as that one. Its first value re-arms too, so an acceptance made while it subscribed is
            // never lost to a skipped first value; the pass is one bounded query when nothing changed.
            session.launch {
                combine(
                    settings.acceptedConversations,
                    peers.observeVerifiedNodeIds(),
                ) { accepted, verified -> accepted to verified.toSet() }
                    .distinctUntilChanged()
                    .collect {
                        synchronized(echoGates) { echoGates.clear() }
                        runRound({ e -> Log.w(TAG, "acceptance re-arm failed: ${e.message}") }) { rewantMissingBlobs() }
                        metrics.onAcceptanceRearm()
                    }
            }
            // The first value is the startup re-arm; every change of the user's Bluetooth download limit re-arms with
            // the new verdict at once, so choosing "Never" fetches what was waiting without the next tick (ADR
            // 2026-10.js2p). Distinct: every settings flow re-emits on a write to any key.
            settings.bluetoothDownloadLimitBytes.distinctUntilChanged().collect { rewantMissingBlobs() }
        }
    }

    /**
     * Ages out what has outlived its TTL: carried DMs, key-wait frames, parked group seeds, stale
     * (unauthenticated) key-wants and blob fetches that never arrived. Startup, the 10-min prune loop and the
     * 15-min heartbeat all run it. `internal` so `mesh/lab` can run the sweep inside a scenario, where a
     * clock jump moves the expiry but the loops that would notice are `delay()`-based and blind to it.
     */
    internal suspend fun sweepExpired() {
        forwardSync.sweepExpired()
        pendingInbound.sweepExpired()
        pendingGroupKeys.sweepExpired()
        keyExchange.sweepExpired()
        lastSweptBlobs = blobExchange.sweepExpiredHashes()
        // A kept prefix past its hour, or whose blob arrived some other way (the spool, a second link) (#116).
        partials.sweep { blobStore.has(it) }
    }

    /**
     * Re-arms a want for every attachment blob the database still names but the store does not hold. The
     * database is the durable truth; `BlobExchange`'s in-memory fetching set is a bounded, TTL-swept memo of
     * it, and the two drift apart in exactly the shape the LoRa field trial hit (ADR 2026-09.ptv8): a frame
     * heard over the board while the phone had no neighbor parks a want that nobody was asked for, the 30-min
     * sweep reclaims it, and the link-up re-ask ([BlobExchange.reask]) then finds nothing to ask
     * for — the row spins forever, until a restart ran this. So it runs at every point a holder may have just
     * appeared: startup, a neighbor joining, and the 60 s re-offer tick. [BlobExchange.wantAll] is idempotent for
     * a hash already in flight and returns at once for one the store has, so the repeat costs one bounded query.
     */
    private suspend fun rewantMissingBlobs() = rewantLock.withLock { rewantMissingBlobsLocked() }

    /**
     * Whether this session's start-up sweeps and orphan collection ([resumePendingFetches]) have run: `mesh/lab` waits on it
     * before a blob may land, since the collection would take bytes that landed before the row naming them was written.
     */
    @Volatile
    internal var startSweepsDone: Boolean = false
        private set

    /**
     * Whether this session's own-profile seeding ([seedOwnProfileCustody]) has run to its end, the capability republish
     * and the stale stamp's refresh included: a test waits on it before it says a start published or bumped nothing.
     */
    @Volatile
    internal var profileSeedDone: Boolean = false
        private set

    /** The blob wants the last [sweepExpired] reclaimed: `mesh/lab` counts a want's generations by them (#195). */
    @Volatile
    internal var lastSweptBlobs: Set<String> = emptySet()
        private set

    /** The blobs this node wants now ([BlobExchange.wantedHashes]): `mesh/lab` asserts a want ended (#195). */
    internal fun wantedBlobs(): Set<String> = blobExchange.wantedHashes()

    /**
     * [rewantMissingBlobs]'s body. Its callers — the tick, a link-up, the limit collector — and the user's tap
     * ([downloadAttachment]) run one at a time: each reads the rows and the limit, then wants by what it read, and one
     * that read before another's write and applied after it would undo it (a tick that read 1 MB re-holding what the
     * switch to Never had just fetched, ADR 2026-10.js2p's review).
     */
    private suspend fun rewantMissingBlobsLocked() {
        // Before every read (#291): a delivery wants its row's hash without this lock, re-deriving the flag and the deadline
        // from every row, and one that lands after this mark keeps both against this pass's apply ([BlobExchange.wantAll]).
        val readMark = blobExchange.rearmMark()
        val me = identity.nodeId()
        val limit = settings.bluetoothDownloadLimitBytes.first()
        // Custody first, the rows after (#141's finding 6): custody's read loads a room post's declared size only while no
        // row names its hash ([ForwardDao.carriedAttachments]), and a delivery writes its row without this lock, so a row
        // landing between a row read and a custody read after it was judged by neither and wanted plain over Bluetooth.
        // Read in this order every row inserted before the last read is judged: by the row read, or by custody's size
        // when it landed after custody's read. A room post's row inserted after the row read is judged by the same
        // declared size. A sealed frame's row inserted after custody's read is judged by its delivery, whose want lands
        // after [readMark] and so keeps its verdict against this pass, which would hold it fast-only by the unopened frame
        // (`unopenedForUs`, #291); the next re-arm reads the row. A row deleted between the reads leaves a row-covered post
        // with no size: it is held until the next re-arm loads it.
        // Carrier-only custody blobs backfill only while under the byte budget (the same pull-time soft cap
        // onCarriedFrame applies), so a restart re-attempts pulls that a live-session over-budget skip left missing.
        val (carried, frames) =
            if (carrierBytes(me) < carrierBlobBudgetBytes) {
                val now = clock()
                // Live frames only (#195): a frame past its TTL is carried by nobody, and a re-arm from it minted a root.
                val carried = forwardStore.attachmentsNeedingFetch(now)
                // One read of custody's per-frame rows for the judgements below: the deferral, the fast-only hold and the
                // deadline a DM's carrier pulls it through by.
                carried to if (carried.isNotEmpty()) carriedFrames(me, now) else emptyList()
            } else {
                emptyMap<String, String>() to emptyList()
            }
        betweenRewantReads?.invoke()
        // Own/received message attachments: always re-pull (uncapped, kept alive by their message row). Each is
        // wanted with its row's sender, so a want re-armed after a restart or the sweep asks the author first.
        // All of it goes to the exchange in one batch, so a link-up's holder queries share one frame per neighbour.
        val needed = messages.attachmentsNeedingFetch(me = me)
        // Every hash a row names, held or not: what the carried half's fast-only hold counts as judged by its rows.
        val ownHashes = needed.mapTo(HashSet()) { it.hash }
        // Whether each conversation is a message request not accepted yet (#282), read here, after custody's read and
        // inside this pass, never kept from the last: an acceptance between two passes is this one's to act on.
        val acceptance = AcceptanceSnapshot.of(settings, peers, messages, me)
        val accepted = acceptance.acceptedAmong(needed.flatMapTo(HashSet()) { m -> m.rows.map { it.conversationId } })
        // The rows that would fetch each hash ([RequestHold]): ours, tapped, or an accepted conversation's. A hash none
        // of whose rows would is a request's, and waits; the rest are judged by their releasing rows alone, so a held
        // stranger's row never moves a contact's fast-only verdict.
        val releasing =
            needed.mapNotNull { m ->
                val rows = RequestHold.releasing(m.rows, accepted::contains)
                if (rows.isEmpty()) null else m.hash to rows
            }
        // Who is asked first, and the deadline below, by the rows of ours or of an accepted conversation among them, and by
        // the tapped ones only with none of those (#321): a tap approves every row naming the hash, so a held stranger's
        // row releases it too, and still is never the author named nor moves a contact's deadline. Never a blocked
        // sender either, whose thread stays accepted.
        val blocked = settings.blockedNodeIds.first()
        val wanted =
            releasing.mapTo(mutableListOf()) { (hash, rows) ->
                hash to RequestHold.askedFirst(rows, accepted::contains, blocked)
            }
        // The hashes a row of ours fetches: the carried half below never wants one of them in its own right. A hash only
        // held rows name is still a carrier's to pull when a frame naming it is carried for somebody else (ADR
        // 2026-11.qu98, #282's B3/B4): a stranger naming a third party's picture never stops our relay work for them.
        val releasingHashes = releasing.mapTo(HashSet()) { it.first }
        // Each want's fast-only flag is derived here from the rows, every time, never kept from the last (ADR
        // 2026-10.js2p): an attachment every row of which declares over the user's limit, untapped, is fetched over
        // Wi-Fi Aware only. One row that would fetch it fetches it for all (a stranger's row cannot hold a contact's).
        val fastOnly = releasing.filter { (_, rows) -> BluetoothFetchGate.fastOnly(rows, limit) }.mapTo(HashSet()) { it.first }
        // And until when its neighbours may be asked to pull it through (#195, ADR 2026-10.2drc): a DM's custody window
        // from its latest row, carried on every ask so nobody echoes it past the window; none for a group's or a room's.
        val until =
            releasing
                .mapNotNull { (hash, rows) -> PullThroughGate.until(RequestHold.judging(rows, accepted::contains))?.let { hash to it } }
                .toMap(HashMap())
        // The carried ones skip those already re-requested above as our own/received attachments, and ones a DM's
        // linked recipient is fetching now ([CarrierPullPolicy], ADR 2026-10.g24x) — this tick re-reads them, so the
        // hold ends by itself when the recipient's link goes or the window passes.
        // Carried photos their own senders advertise, wanted as photos under the photo ceiling (see [sendersOwnPhotos]).
        val carriedPhotos = mutableListOf<Pair<String, String>>()
        if (carried.isNotEmpty()) {
            // The radio set: a recipient a contact's direct link reaches cannot fetch a carrier's copy over it (the link
            // carries an attachment addressed to both ends only), so it holds nobody's pull back (ADR 2026-10.a5yj).
            val linked = radioLinks().mapTo(HashSet()) { it.nodeId }
            val held =
                heldForLinkedRecipients(carried.keys, frames, linked) +
                    heldForRequests(carried.keys - releasingHashes, frames, me, acceptance)
            val carriedUntil = carrierDeadlines(frames)
            val photos = sendersOwnPhotos(frames)
            carried
                .filterKeys { it !in releasingHashes && it !in held }
                .forEach { (hash, author) -> carriedWant(hash, author, photos[hash], carriedUntil[hash], wanted, until, carriedPhotos) }
            if (limit != null) fastOnly += unopenedForUs(carried.keys - ownHashes - photos.keys, frames, me, limit, acceptance)
        }
        // A group's decided photo not shown yet (ADR 2026-09.nxcq): the row is the durable want, so a pull lost
        // to a restart or the fetch TTL comes back here and not only on the group's next frame. A photo
        // screening refused keeps its verdict and is never asked for again while filtering is on.
        val groupPhotos = groupPhotosToFetch(acceptance)
        beforeRewantApplies?.invoke()
        blobExchange.wantAll(wanted, fastOnly, until, readMark)
        // A group's photo is a photo (#282): wanted under the face ceiling, as its delivery wants it.
        groupPhotos.forEach { blobExchange.want(it, ceiling = FileIntake.MAX_AVATAR_BYTES) }
        // Not before the start's sweeps, as [rewantFaces]: an earlier session's refusals and holder marks are seeded then.
        if (startSweepsDone) blobExchange.wantFaces(carriedPhotos, FileIntake.MAX_AVATAR_BYTES)
        // Then the peers' photos, after every attachment's want (ADR 2026-11.4ckq, #258).
        rewantFaces(me)
        // And the faces an unblock still owes (ADR 2026-11.nsbf): the durable want a linked neighbour's photo needs, since
        // it never pushes one twice. Each pass settles the ones whose face shows or whose want no longer stands.
        pipeline.rewantOwedFaces()
    }

    /**
     * Re-wants the photo each peer's newest profile advertises while its bytes are not held (ADR 2026-11.4ckq, #258): the
     * row is the durable want, so a push that did not land, a pull that lapsed with the fetch TTL or a restart, and a face
     * whose bytes the start-up collection took (#256) are asked for again here — at start, at every link-up and on the
     * 60 s tick — and not only by the next profile. A face naming bytes that are gone is cleared first: it draws the
     * monogram already, and the landing is then a row write that redraws it.
     *
     * Bounded, as the want table is (`BlobExchange`'s 256): only the peers this phone has a reason to show — contacts and
     * group co-members ([faceAnchors]), verified peers, peers with a conversation or a request, and anyone heard within
     * [FACE_HEARD_WINDOW_MS] — newest heard first, at most [FACE_REWANT_CAP], and never a blocked peer or a photo refused
     * by screening (while filtering is on) or over its ceiling. A stranger outside that set keeps its once-per-profile
     * pull. Wanted after the attachments, and a face never takes another want's place ([BlobExchange.wantFaces]). Each is
     * asked of its own person alone while a radio links them, since they push it themselves (`BlobExchange.pushedPool`).
     */
    private suspend fun rewantFaces(me: String) {
        // Not before the start's sweeps (ADR 2026-11.4ckq): a link-up re-arm can run ahead of them, and would want faces
        // before the earlier sessions' refusals and holder marks are seeded or the advertised photos are backfilled. The
        // start's own re-arm follows them, and every link-up and tick after.
        if (!startSweepsDone) return
        val cleared = peers.clearDanglingFaces()
        if (cleared > 0) Log.i(TAG, "cleared $cleared faces whose photo is no longer held; asked for again")
        val faces =
            peers.facesNeedingFetch(
                anchors = faceAnchors(me),
                blocked = settings.blockedNodeIds.first(),
                filtering = settings.contentFilteringEnabled.first(),
                heardSince = clock() - FACE_HEARD_WINDOW_MS,
                limit = FACE_REWANT_CAP,
            )
        if (faces.isEmpty()) return
        blobExchange.wantFaces(faces.map { it.hash to it.nodeId }, FileIntake.MAX_AVATAR_BYTES)
    }

    /** The contacts whose photo [rewantFaces] wants whenever they were last heard: accepted DM peers and group co-members. */
    private suspend fun faceAnchors(me: String): Set<String> =
        buildSet {
            settings.acceptedConversations.first().filterTo(this) { Conversations.kindFor(it) == ConversationKind.DM }
            groups.active().flatMapTo(this) { GroupMembersStore.decode(it.members) }
            remove(me)
        }

    /**
     * Custody's carried frames naming an attachment we lack, each marked [CarriedAttachment.member] when it is a group's
     * we are in — by the roster the frame itself carries first (a member whose seed is late holds the frame and no group
     * row yet), then by our group rows. The one read [rewantMissingBlobsLocked] makes of them per re-arm.
     */
    private suspend fun carriedFrames(
        me: String,
        now: Long,
    ): List<CarriedAttachment> {
        val ours = groups.active().mapTo(HashSet()) { it.groupId }
        return forwardStore.carriedAttachments(now).map {
            if (it.groupId in ours || me in it.roster.orEmpty()) it.copy(member = true) else it
        }
    }

    /**
     * Until when a carrier pulls each carried attachment through (#195, ADR 2026-10.2drc): when every frame naming it is a
     * DM's, a custody window past the latest one's `sentAt` — frame-global, the same on every node — and none otherwise,
     * as `PullThroughGate` folds a recipient's rows.
     */
    private fun carrierDeadlines(frames: List<CarriedAttachment>): Map<String, Long> =
        frames
            .groupBy { it.hash }
            .mapNotNull { (hash, named) ->
                val sent = named.mapNotNull { it.sentAt }
                if (named.any { it.recipientId == null } || sent.size < named.size) {
                    null
                } else {
                    hash to sent.max() + ForwardRepository.DEFAULT_TTL_MS
                }
            }.toMap()

    /**
     * The carried attachments among [hashes] — none of which a stored row names — that a message request holds (#282,
     * [RequestHold.carriedHeld]): every carried frame naming one is addressed to us, from a conversation [acceptance]
     * does not accept, the frame's sender counted as one of its group's senders. One frame we carry for somebody else,
     * our own, or an accepted one's leaves the hash to the carrier's rules and budget. A hash no frame names any more is
     * not held here.
     */
    private suspend fun heldForRequests(
        hashes: Set<String>,
        frames: List<CarriedAttachment>,
        me: String,
        acceptance: AcceptanceSnapshot,
    ): Set<String> {
        if (hashes.isEmpty()) return emptySet()
        val named = frames.filter { it.hash in hashes }
        // Each (conversation, sender) a frame of ours names, judged once: the fold below is pure.
        val accepted = HashSet<Pair<String, String>>()
        named.forEach { f ->
            val conversation = RequestHold.conversationOf(f, me) ?: return@forEach
            val sender = checkNotNull(f.senderId)
            if (acceptance.isAccepted(conversation, sender)) accepted += conversation to sender
        }
        return named
            .groupBy { it.hash }
            .filterValues { RequestHold.carriedHeld(it, me) { conversation, sender -> (conversation to sender) in accepted } }
            .keys
    }

    /**
     * The decided group photos to fetch on this re-arm (ADR 2026-09.nxcq): not shown yet, bytes not here, not refused by
     * screening — and decided by at least one group [acceptance] accepts (#282): a stranger's group is a message request,
     * and its photo waits for the acceptance like its attachments. The row does not keep who decided the photo, so a
     * group is judged by the senders it holds messages from; its delivery counts the deciding frame's sender too.
     */
    private suspend fun groupPhotosToFetch(acceptance: AcceptanceSnapshot): List<String> {
        val needed = groups.photoHashesNeedingFetch()
        if (needed.isEmpty()) return emptyList()
        val deciding = groups.active().filter { it.photoHash in needed && it.photoShownHash != it.photoHash }
        return needed.filter { hash ->
            !refusedImage(hash) && deciding.any { it.photoHash == hash && acceptance.isAccepted(it.groupId) }
        }
    }

    /**
     * [rewantMissingBlobsLocked]'s want of one carried attachment [hash]: as the photo its frames' [sender] advertises
     * ([sendersOwnPhotos]) into [photos], unless screening refused it, or as a carried attachment by [author] into
     * [wanted], pulled through until [deadline].
     */
    @Suppress("LongParameterList") // the re-arm's three batches, filled in place
    private suspend fun carriedWant(
        hash: String,
        author: String,
        sender: String?,
        deadline: Long?,
        wanted: MutableList<Pair<String, String?>>,
        until: MutableMap<String, Long>,
        photos: MutableList<Pair<String, String>>,
    ) {
        if (sender != null) {
            if (!refusedImage(hash)) photos += hash to sender
            return
        }
        wanted += hash to author
        deadline?.let { until[hash] = it }
    }

    /**
     * The carried hashes every frame naming which is from a sender whose row advertises it as their own photo, with that
     * sender (ADR 2026-11.4ckq): a sealed `CTL_PROFILE` names its photo, and it is a photo, not an attachment an unopened
     * frame's delivery will size. So it is wanted as a photo ([BlobExchange.wantFaces]: under
     * [FileIntake.MAX_AVATAR_BYTES], plain, asked of its sender alone while linked), never held to Wi-Fi Aware by
     * [unopenedForUs] nor fetched uncapped as a carried attachment: held there, the photo of a contact whose cleartext
     * profile never reached us stranded after a restart (the chaos sweep), and uncapped a sender could push a large file
     * past the user's Bluetooth limit by advertising it as its photo. Only the frame's own sender moves its frame's hash
     * this way: another peer advertising the hash moves nothing.
     */
    private suspend fun sendersOwnPhotos(frames: List<CarriedAttachment>): Map<String, String> =
        frames
            .groupBy { it.hash }
            .mapNotNull { (hash, named) ->
                val sender = named.firstOrNull()?.senderId ?: return@mapNotNull null
                (hash to sender).takeIf { named.all { f -> f.senderId?.let { peers.find(it)?.advertisedAvatar } == hash } }
            }.toMap()

    /**
     * The carried attachments among [hashes] that no stored row names and that *every* carried frame naming them
     * addresses to us — our DM, a group we are in ([carriedFrames]): frames not opened yet (waiting on a key, or never
     * delivered), their declared size still sealed — or a room post, which is every node's, declaring over the user's
     * [limit] (ADR 2026-10.hmfe). While a limit is set they are fetched fast-only, as `InboundPipeline.onCarriedFrame`
     * leaves them, so the tick's carrier re-arm does not lift what custody held (ADR 2026-10.js2p). The room post's half
     * covers the tick that lands between custody's write and the delivery's row, and a post whose row is never written
     * (a blocked sender) or was swept: judged by the size it declares, as its row would be. Folded as the rows are: one
     * frame we carry for somebody else, or a room post declaring nothing or under the limit, keeps the pull plain, so a
     * stranger's frame naming a hash can lift the gate on our side and never impose it. A hash among [hashes] with no
     * frame left in [frames] was trimmed between custody's two reads (#141's finding 6): nothing says what it was, so it
     * is held until the next re-arm, which no longer names it — js2p's "never plain on a guess". A group frame of a
     * message request that names a third member is that member's carrier copy, not ours ([RequestHold.carriedForOthers]
     * on [acceptance], the rule `InboundPipeline.onCarriedFrame` pulls it plain by), so it never holds the hash (#291).
     */
    private suspend fun unopenedForUs(
        hashes: Set<String>,
        frames: List<CarriedAttachment>,
        me: String,
        limit: Long,
        acceptance: AcceptanceSnapshot,
    ): Set<String> {
        if (hashes.isEmpty()) return emptySet()
        val byHash = frames.groupBy { it.hash }
        return hashes.filterTo(HashSet()) { hash ->
            byHash[hash]?.all {
                it.recipientId == me ||
                    (it.member && !RequestHold.carriedForOthers(it, me, acceptance)) ||
                    roomPostWaits(it, me, limit)
            } ?: true
        }
    }

    /**
     * Whether [frame] is a room post whose own declared size holds its fetch to Wi-Fi Aware under [limit] (ADR 2026-10.hmfe).
     * One a row named when custody read it ([CarriedAttachment.rowCovered]) brought no size, and its hash is here only
     * because the rows' read after it found no row (a room cap's sweep in between, #141's finding 6): held until the next
     * re-arm loads the size it declares.
     */
    private fun roomPostWaits(
        frame: CarriedAttachment,
        me: String,
        limit: Long,
    ): Boolean {
        if (frame.recipientId != null || frame.groupId != null) return false
        val own = frame.senderId == me
        if (frame.declaredSize == null && frame.rowCovered) return !own
        return BluetoothFetchGate.fastOnly(frame.declaredSize, limit, approved = false, own = own)
    }

    /** The carried attachments among [hashes] whose pull [CarrierPullPolicy] holds back now, [linked] being who is. */
    private fun heldForLinkedRecipients(
        hashes: Set<String>,
        frames: List<CarriedAttachment>,
        linked: Set<String>,
    ): Set<String> {
        if (hashes.isEmpty() || linked.isEmpty()) return emptySet()
        val now = clock()
        // A member is never held back (g24x) — by the frame's own roster too ([carriedFrames]).
        return frames
            .groupBy { it.hash }
            .filter { (hash, named) -> hash in hashes && CarrierPullPolicy.defers(named, linked, now) }
            .keys
    }

    /** Periodically reclaims expired carried DMs, bounding the forward store between heartbeat sweeps. */
    private fun pruneForwardStorePeriodically(session: CoroutineScope) {
        session.everyRound(FORWARD_SWEEP_INTERVAL_MS, onFailure = { roundFailed(MeshRound.SWEEP, it) }) {
            sweepExpired()
            commons?.sweepOutbox(clock() - ScopeRegistry.COMMONS_DEFAULT_TTL_MS) // the room has long expired them
            sweepLocalStorage()
            readSync.prune() // owed reads past a day, told ones past the spool's two (ADR 2026-11.z6jw)
            messages.pruneResentCopies(clock()) // re-sent copies aged out of every carrier (revision 87)
        }
    }

    /**
     * A session loop's round threw ([everyRound]): logged every time, so a round that always fails says so once per
     * interval, and counted for the field log. The loop itself runs the next round on time (#206).
     */
    private fun roundFailed(
        round: MeshRound,
        e: Exception,
    ) {
        Log.w(TAG, "${round.name} round failed; the next runs on time", e)
        metrics.onRoundFailed(round)
    }

    /**
     * Bounds the local `messages` + `peers` tables so a Sybil DM/profile flood can't exhaust storage. Local-only
     * GC (no wire/convergence effect): the protected set — conversations/peers that are accepted, out-of-band
     * verified, or that the user has authored in, plus any group a known peer has posted in — is exempt from
     * wholesale eviction, matching the notify gate's "not a request" predicate ([Conversations.isAccepted]) so a
     * group that reads as a normal chat keeps its history like one. Runs on the prune loop and at startup,
     * alongside the forward-store sweep. `internal` so `mesh/lab` can run a sweep inside a scenario.
     */
    internal suspend fun sweepLocalStorage() {
        val now = clock()
        val me = identity.nodeId()
        val accepted = settings.acceptedConversations.first()
        val verified = peers.verifiedNodeIds().toSet()
        val authored = messages.conversationsIAuthoredIn(me).toSet()
        // A group inherits protection once a known peer has posted in it (the id lookups alone never match a
        // "g-" group id). sendersIn is suspend, so gather in a loop rather than a filter lambda.
        val protectedGroups = mutableListOf<String>()
        for (group in groups.observeGroups().first()) {
            val senders = messages.sendersIn(group.groupId).toSet()
            if (Conversations.isAccepted(group.groupId, accepted, verified, authored, senders)) {
                protectedGroups += group.groupId
            }
        }
        val protectedIds = accepted + verified + authored + protectedGroups
        // Who stands asking to be added back keeps their peer row (ADR 2026-11.sc3w): the request names them, and Add
        // seals to the key that row pins. Their messages are a request's like any stranger's.
        val requesters =
            settings.contactRequests.standing
                .first()
                .mapTo(HashSet()) { it.nodeId }
        // The room sweep's known senders: a DM's conversation id *is* its peer's node id, so the three DM
        // signals double as the set of people the user talks to — the rule [Conversations.isAccepted] applies
        // to a group's senders. Group and room ids in the set never match a sender and are harmless.
        val dropped = messages.sweepRetention(now, protectedIds, knownSenders = accepted + verified + authored + me)
        // A stranger's request thread swept whole is a request discarded: its answered inits leave the session set's
        // record too, as a decline takes them (§3). A group's id never names a peer.
        val droppedDms = dropped.filterTo(HashSet()) { Conversations.kindFor(it) == ConversationKind.DM }
        if (droppedDms.isNotEmpty()) answeredInits?.forgetAll(droppedDms)
        // So does every ✓✓ held toward that peer (the security review of revision 174, revision 177): only entering the keep
        // set could release them, and nothing is left to accept.
        held.drop(droppedDms)
        heldMoved()
        // A pin evicted takes its cached proof of key with it (#234), or the cache would serve what the store dropped.
        keyExchange.forget(peers.sweepCap(protectedIds + requesters))
        // The post-quantum pins and frames keep their own bounds (ADR 2026-11.d97g): never swept with `peers`, whose eviction
        // would reopen first-pin for a forger. Acceptance moves, so they are re-judged here as well as on each pin.
        // The evicted frames' ids are remembered, so an answer under one of them is not taken for a duplicate.
        pqKeepSet().let { keepSet ->
            // The serve tiers (revision 39): direct contacts never, roster-only peers in their own capped tier, the rest in
            // the pool, strangers before peers on a live link.
            val linked = transport.neighbors.value.mapTo(HashSet()) { it.nodeId }
            pipeline.notePqEvicted(pqKeys.boundPins(keepSet::keeps) + pqKeys.boundPool(linked, keepSet::serveTier))
        }
        // Bytes only an unaccepted request names, no frame carrying them any more: carrier bytes, dropped as such (#282).
        dropRequestOnlyBlobs()
        // A proof of key stored before the profile cap (#234) is still served to every key request; the door would refuse
        // it, so it goes. The pin it proved stays.
        val oversize = peers.deleteOversizeProfileFrames(forwardStore.maxProfileSignedBytes)
        if (oversize > 0) Log.w(TAG, "dropped $oversize stored profiles over the cap of ${forwardStore.maxProfileSignedBytes} signed bytes")
        // A face a build before the photo ceiling adopted (#234) is cleared and its blob released: a profile photo over
        // the ceiling is never shown. Refused for the session too, so a profile still naming it wants nothing.
        val faces = peers.clearAvatarsLongerThan(FileIntake.MAX_AVATAR_BYTES)
        val sizes = blobs.sizes(faces)
        for (hash in faces) {
            blobExchange.refuseAsPhoto(hash)
            // Refused past the session (ADR 2026-11.4ckq): the row still advertises it, and the re-arm would fetch it.
            sizes[hash]?.let { blobs.refuseAsPhoto(hash, it) }
            blobs.deleteIfUnreferenced(hash)
        }
        if (faces.isNotEmpty()) {
            metrics.onAvatarOverCeiling(faces.size)
            Log.w(TAG, "cleared ${faces.size} faces over the photo ceiling")
        }
        // The block list's backstop (ADR 2026-11.nsbf): a blocked person still showing a face loses it, however the block
        // was made — while Knit was down, by a restore, or between a profile's block check and its write. Before the start's
        // orphan collection, so the bytes it frees go in the same pass.
        for (id in settings.blockedNodeIds.first()) {
            if (peers.find(id)?.avatarHash != null) pipeline.onBlocked(id)
        }
    }

    /**
     * Periodically re-runs the neighbor-join re-offer hooks for **currently-linked** neighbors — the timer-driven
     * anti-entropy a persistent link needs. [watchNeighbors] fires these once per newcomer, which suffices for the
     * cue-driven Wi-Fi Aware transport (its ephemeral links re-join on every sync, so the re-offer re-runs for
     * free), but a Bluetooth link stays up continuously — and the composite masks a NAN→BT handoff as one
     * continuous neighbor — so without this a custody divergence that appears (or an offer lost to a race) after
     * link-up would never reconcile: the peer keeps advertising a differing store digest and no sync ever closes
     * it, which also leaves the Wi-Fi Aware plane forever *wanting* a sync it can't complete. Cheap and idempotent:
     * [ForwardSync.onDigest] returns only the set difference, a duplicate is dropped by the receiver's SeenSet, and
     * a peer no longer holding a live link is a no-op (the send routes to no transport).
     */
    private fun reofferToNeighborsPeriodically(session: CoroutineScope) {
        session.everyRound(reofferIntervalMs, onFailure = { roundFailed(MeshRound.REOFFER, it) }) {
            reofferToNeighbors()
        }
    }

    /**
     * Looks at custody's answers as their links drain (the custody-carry-policy contract's §2, §3): cuts each next round
     * once its link holds under one, credits each round's hand-off, and ends answers by age or a lost link, sleeping until
     * a digest arrives, a link custody answers over drains ([MeshTransport.outboundDrained]), or the next look an estimate
     * or a fallback asks for ([ForwardSync.nextDueAt]). No clock paces it. Its own loop, off the digest collector, which
     * cuts only an answer's first round. A failed look (a SQLite error) costs that look: the next runs
     * [ForwardSync.CUSTODY_RETRY_MS] on at the soonest (#206).
     */
    private fun serveCustodyRoundsPeriodically(session: CoroutineScope) {
        // A drain only wakes the loop, and only for a peer custody answers or owes a credit: it never throws.
        session.launch { transport.outboundDrained.collect { forwardSync.onDrained(it) } }
        session.launch {
            var failed = false
            while (true) {
                val due = forwardSync.nextDueAt()?.let { it - clock() } ?: Long.MAX_VALUE
                // After a failed look what it owed is still due: it waits a beat rather than spin on the error.
                forwardSync.awaitWake(if (failed) maxOf(due, ForwardSync.CUSTODY_RETRY_MS) else due)
                failed = false
                runRound({
                    failed = true
                    roundFailed(MeshRound.CUSTODY, it)
                }) { forwardSync.serveDue(clock()) }
            }
        }
    }

    /**
     * One look at custody's answers now ([ForwardSync.serveDue]). `internal` for `mesh/lab`: a lab clock jump never wakes the
     * serve loop's sleep, so a scenario that moves the clock past an answer's age or a credit's runs this.
     */
    internal suspend fun serveCustodyRounds() = forwardSync.serveDue(clock())

    /**
     * One round of the 60 s re-offer ([reofferToNeighborsPeriodically]). `internal` so `mesh/lab` can run the tick
     * inside a scenario, whose `delay()`-based loop a lab clock jump never wakes; [force] offers custody's digest whatever
     * its back-off says (§7), which is what a scenario's "offer now" means.
     */
    internal suspend fun reofferToNeighbors(force: Boolean = false) {
        // A link-set pass that failed part-way runs again now: the link set may never change again to re-run it (#206).
        // On the set the watcher was last handed, never a newer `neighbors.value`: the watcher may hold that one queued
        // on the lock, and would then act on it after the newer one, departing a peer still linked.
        if (neighborPassOwed) neighborPassLock.withLock { neighborPass(neighborsHanded) }
        // First, and outside the link-set guards: a reset's second re-seal is due by the clock, not by a link, and a
        // pass due with nobody linked still takes its long-range and coordination-plane sends (ADR 2026-10.dmgw).
        resealSecondPass()
        // The session set's time-driven rules (contract §8's D4): a deferred re-seal, age and expiry drops, the 48 h retry.
        runRound({ Log.w(TAG, "session set tick failed: ${it.message}") }) { pipeline.stepSetTimers(clock(), restarted = false) }
        runRound({ Log.w(TAG, "held answers flush failed: ${it.message}") }) { flushHeldTicksNowLive() }
        // Clock-driven too, and outside the link-set guards: a held reset re-opens from its own bytes (ADR 2026-11.sfms).
        reopenFlooredResets()
        // And a spool-only copy our incidental floor refused is pulled again once that floor has ended (the relay-reroot
        // contract's rule 4, revision 15).
        repullFloorWaits()
        // The post-quantum asks' own tick (ADR 2026-11.d97g): the want set is re-read and what is due is asked.
        runRound({ Log.w(TAG, "post-quantum asks failed: ${it.message}") }) { keyExchange.onPqTick() }
        runRound({ Log.w(TAG, "post-quantum retries failed: ${it.message}") }) { pqRetryTick() }
        val neighbors = transport.neighbors.value
        // Before the blob re-ask below, so a want the 30-min sweep reclaimed is back in the memo it
        // reads from; skipped with nobody linked, where a want has nowhere to go anyway.
        if (neighbors.isNotEmpty()) rewantMissingBlobs()
        forwardSync.retainOffers(neighbors.mapTo(HashSet()) { it.nodeId })
        // Every held re-seal (#434): sent to a linked peer when due, swept for every other. Each peer's look is caught.
        heldResealsTick(neighbors)
        neighbors.forEach { peer ->
            // Re-advertise our custody digest → pull anything we lack, held back while our offers draw nothing (§7, #64).
            forwardSync.reoffer(peer, force)
            keyExchange.reaskMissing(peer) // re-ask for keys we still need; never a link-up to the post-quantum asks
            ackSync.onNeighborAdded(peer) // re-send any broadcast/group delivery tick we owe it
            flushPendingGroupKeysFor(peer.nodeId) // re-send unacked group epoch seeds it never got
        }
        // Once for everyone: each blob we still need takes its next step of asks (ADR 2026-10.f7gg).
        if (neighbors.isNotEmpty()) blobExchange.reask()
    }

    // --- Profile broadcasting ---

    /**
     * The link set [watchNeighbors] last acted on. `neighbors` is a conflating `StateFlow`, so a link taken
     * down and brought back inside one wake-up of that watcher is a link that never went down to it: no
     * newcomer on the way back, so no profile push, digest exchange or blob re-ask until the 60 s re-offer.
     * No radio flaps that fast; the mesh-in-a-box lab can, and waits on this before it re-links.
     */
    @Volatile
    internal var linksActedOn: Set<String> = emptySet()
        private set

    // One [neighborPass] at a time: the watcher's on each change, and the re-offer round's retry of a failed one.
    private val neighborPassLock = Mutex()

    // The links whose newcomer hooks all ran: what picks a pass's newcomers. A departure leaves it at once, so a peer
    // that comes back is a newcomer whatever became of the pass that saw it go; a newcomer joins it only once every hook
    // ran. Guarded by [neighborPassLock]; emptied when a session starts watching.
    private var knownLinks = emptySet<String>()

    // The link set the last pass saw, whether or not it ran to its end: what picks a pass's departures. A newcomer whose
    // pass failed after `linked` / the re-ask may already hold our ask, so its departure is acted on like any other
    // (#140). Guarded by [neighborPassLock]; emptied when a session starts watching.
    private var lastLinks = emptySet<String>()

    // Departures whose step has not run to its end: carried into the next pass until it does (#206). Guarded by
    // [neighborPassLock].
    private var owedDepartures = emptySet<String>()

    /**
     * Whether a [neighborPass] failed part-way and is owed again: set by the failure, cleared by the next pass that runs
     * to its end. `neighbors` emits only on a change, so a steady link set would never re-run it; the re-offer round
     * reads this and runs the pass itself.
     */
    @Volatile
    private var neighborPassOwed = false

    // The link set the watcher was last handed, written before it queues on [neighborPassLock]: the set a retry of a
    // failed pass acts on, so the two never act out of order (each pass's set is one the watcher has already seen).
    @Volatile
    private var neighborsHanded: Set<Peer> = emptySet()

    // Ids whose unproven link a proof displaced since the last pass ([LinkClaims.onDisplaced]): each one still linked is
    // departed and welcomed again by the next pass, the squatter's per-link state going with the departure.
    private val relinks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun watchNeighbors(session: CoroutineScope) {
        // A proof displaced an unproven link under the same id (R3, ADR 2026-11.264w): the link set keys on the id, so it
        // never showed the swap. The next pass departs the id and re-welcomes it, so the real peer gets its own link-up.
        val relinkDue = Channel<Unit>(Channel.CONFLATED)
        val displaced =
            linkClaims.onDisplaced { id ->
                relinks.add(id)
                relinkDue.trySend(Unit)
            }
        session.launch {
            try {
                relinkDue.receiveAsFlow().collect { neighborPassLock.withLock { neighborPass(neighborsHanded) } }
            } finally {
                displaced.close()
            }
        }
        session.launch {
            neighborPassLock.withLock {
                knownLinks = emptySet()
                lastLinks = emptySet()
                owedDepartures = emptySet()
                neighborPassOwed = false
                neighborsHanded = emptySet()
                relinks.clear()
            }
            // A direct collector, on purpose: `neighbors` conflates, and `mesh/lab` reads this body's return as the
            // link set handled (`LabTransport.awaitNeighborsHandled`).
            transport.neighbors.collect {
                neighborsHanded = it
                neighborPassLock.withLock { neighborPass(it) }
            }
        }
    }

    /**
     * Acts on the link set [current]: the departures' step, then the newcomers' hooks. One pass is one round (#206): a
     * throw out of any step is logged and counted ([MeshRound.NEIGHBORS]), and the watcher lives on for the next change.
     * What failed is owed, not marked done — the departures stay in [owedDepartures] until their step returns, the
     * newcomers stay out of [knownLinks] until all their hooks ran (each hook is idempotent: the re-offer round re-runs
     * most of them every minute) — and the next pass, a change or the re-offer round's retry, runs them again. A
     * departure is read against the set the last pass saw ([lastLinks]), not against [knownLinks]: a newcomer whose pass
     * failed after its asks went out is departed like any other. Under [neighborPassLock].
     */
    private suspend fun neighborPass(current: Set<Peer>) {
        val currentIds = current.map { it.nodeId }.toSet()
        // A displaced id that is still linked is a departure and a newcomer at once; one no longer linked departs anyway.
        val relinked = relinks.toSet().also { relinks.removeAll(it) } intersect currentIds
        knownLinks = knownLinks - relinked
        val newcomers = current.filter { it.nodeId !in knownLinks }
        // No departure cleanup: under the cue-driven transport a data-path link is ephemeral and
        // reconnects on every sync, so we deliberately keep sentAvatarHashes across the flap —
        // clearing it would re-push every avatar on each brief contact. A peer that truly leaves
        // ages out by TTL. (ForwardSync, by contrast, *does* re-offer its whole carried set on each
        // join now: the digest gate makes a fresh link mean the stores differ, so re-pushing is how
        // an offer lost to a torn-down link self-heals — see ForwardSync.onNeighborAdded. A persistent
        // link (Bluetooth) only joins once, so reofferToNeighborsPeriodically re-runs these hooks on a
        // timer for currently-linked neighbors — the anti-entropy a non-flapping link needs.)
        // An owed departure whose peer is back is moot: `linked` below starts that peer's asks over.
        val departed = (lastLinks - currentIds) + (owedDepartures - currentIds) + relinked
        lastLinks = currentIds
        owedDepartures = departed
        knownLinks = knownLinks intersect currentIds
        runRound(onFailure = {
            neighborPassOwed = true
            roundFailed(MeshRound.NEIGHBORS, it)
        }) {
            // The one departure step: a blob whose ask or hold sat on a link that went asks its next holder now,
            // not at the next tick (#140) — an ask stands on a live link until its floor, never on one that is gone.
            // Ahead of [linksActedOn], which `mesh/lab` reads as "the departure has been acted on".
            blobExchange.unlinked(departed)
            // A peer whose last link went is owed its link-owed reset again at its next link-up; its keys only on a change.
            // The link presence moves here, synchronously and lock-free; what is cleared under the engine's lock goes async.
            presenceKeys?.let { engine ->
                engine.onLinkDepart(departed)
                sessionScope?.launch { engine.onLinksDown(departed) }
            }
            owedDepartures = emptySet()
            linksActedOn = currentIds
            // The newcomers' links are registered with the presence-key engine before any newcomer hook (the profile push
            // first among them), synchronously and lock-free: a new link epoch only for a peer not already present (a retried
            // or displaced pass lists the same link again), so a pass sees this link as new whatever the departure's clear
            // reached, and a capability or root trigger the hooks set off finds the link registered.
            presenceKeys?.onLinkUp(newcomers.map { it.nodeId })
            // A newcomer may be the holder of bytes whose want the sweep already reclaimed — re-arm from
            // the database first, so the re-ask below has the full missing set to ask it for.
            // A newcomer holds no ask of ours — one sent before may have died with its old link — so each round
            // may ask it again (ADR 2026-10.f7gg). Ahead of the re-arm, whose wants step at once.
            blobExchange.linked(newcomers.map { it.nodeId })
            // Not `forwardSync.linked`: a direct link's push memo is reset by the link plane as it adopts the link
            // ([onDirectLinkUp]), ahead of the digests the link-up sets off. A second reset here lands after the first
            // of those was answered, and pushed every frame the peer had not kept a second time each link-up (#235).
            if (newcomers.isNotEmpty()) rewantMissingBlobs()
            // Blobs we still need take their next step of asks, which reaches a newcomer at once in a round
            // already widened (ADR 2026-10.f7gg). Ahead of the per-newcomer hooks, so the digest stays the last send
            // after the blob steps — the step `mesh/lab` waits on (an owed `pqkeys` flood may still follow it).
            if (newcomers.isNotEmpty()) blobExchange.reask()
            departed.forEach { linkUps.remove(it) }
            newcomers.forEach {
                pushProfileTo(it)
                // Our held re-seals to it (#434), ahead of custody's digest: the copy it can open crosses before the original.
                sendHeldReseals(it, linkUp = true)
                forwardSync.onNeighborAdded(it) // re-offer carried DMs addressed to / routable via it
                keyExchange.onNeighborAdded(it) // re-ask the new neighbor for keys we're still missing
                ackSync.onNeighborAdded(it) // re-send any broadcast/group delivery tick we owe it, over the link
                if (readLinked(it.nodeId)) readSync.onLinked(it.nodeId) // owed reads go on the linked deadline (ADR 2026-11.z6jw)
                flushPendingGroupKeysFor(it.nodeId) // re-send unacked group epoch seeds (partition merge)
            }
            // A `pqkeys` publish that found nothing linked floods now, once (revision 9): after the newcomers' hooks, so
            // they hold our profile first, and in its own round, so a Keystore refusing the flag's write costs this step
            // alone. The flag then stays set and the next link-up floods the same id again, which a holder dedups.
            if (newcomers.isNotEmpty()) {
                runRound({ Log.w(TAG, "post-quantum keys flood failed: ${it.message}") }) { floodOwnPqKeysIfOwed() }
            }
            if (newcomers.isNotEmpty()) reconcilePresenceKeysAfterLinkUp()
            knownLinks = currentIds
            neighborPassOwed = false
        }
    }

    /**
     * A link came up: the presence keys (and a restore's link-owed reset) go over it after a random wait
     * ([presenceLinkUpDelayMs], 2–20 s), so the ctl never rides a link's first second (ADR 2026-11.xp6d). A link that went
     * in the wait has nothing sent; the next link-up waits again.
     */
    private fun reconcilePresenceKeysAfterLinkUp() {
        val engine = presenceKeys ?: return
        val session = sessionScope ?: return
        metrics.onPresenceLinkPassScheduled()
        session.launch {
            try {
                delay(presenceLinkUpDelayMs())
                runRound({ Log.w(TAG, "presence keys failed: ${it.message}") }) { engine.reconcile("link") }
            } finally {
                metrics.onPresenceLinkPassCompleted()
            }
        }
    }

    /** `mesh/lab`'s oracle: the presence-key generations this node last sealed to [peerId], or null when it never did. */
    internal suspend fun presenceKeysSentTo(peerId: String): List<Long>? = presenceKeys?.sentTo(peerId)

    /**
     * Seed our own profile frame into custody at startup (idempotent: the persisted profileVersion keeps the
     * frame id stable, so a later launch re-seeds the same frame and the store no-ops). Closes the NAN-only
     * cold-start deadlock (`docs/NAN_CONCURRENCY_REAUDIT.md` §3.3): with every custody store empty all
     * digests read 0 ⇒ equal ⇒ no sync is ever wanted, DMs park `pendingKey`, and profiles historically
     * moved only on link-up — which never came. A seeded store gives each node a one-frame set whose id
     * differs per node, so first contact diverges the digests, a link forms, profiles/keys exchange, and
     * parked DMs flush.
     */
    private fun seedOwnProfileCustody(session: CoroutineScope): Job =
        session.launch {
            // Hygiene for a device whose own profile once pinned a `peers` row for itself (the self-addressed
            // seed loop, fixed in InboundPipeline.handleProfile): the row is what made us a sealable "peer",
            // and behind it sit the session the ratchet opened with ourselves and the seed-outbox rows the
            // group flush wrote toward us. The row went with 2.6.0's first start; the rest is invisible from
            // outside (the ratchet dump walks `peers`) and nothing else removes it, so each sweep runs on its
            // own — a no-op once clean.
            val me = identity.nodeId()
            if (peers.forgetSelf(me)) Log.w(TAG, "dropped the peer row this device had pinned for itself")
            if (ratchet.forget(me)) Log.w(TAG, "dropped the ratchet session this device held with itself")
            groups.forgetSelf(me).takeIf { it > 0 }?.let { Log.w(TAG, "dropped $it group seed-outbox rows addressed to ourselves") }
            // The post-quantum switch's one input a plain read can't give it (ADR 2026-11.d97g): whether any pin exists
            // ("can't turn off once pinned"), before the rotation reads it. A debug override is primed by di/AppModule.
            if (pqKeys.anyPinned()) postQuantum.notePinned()
            // Rotation check BEFORE seeding, so a due prekey mints now and the seeded frame (and any
            // first-contact push) already carries it; also the startup ratchet retention sweep.
            rotatePrekeyIfDue()
            finishRestore()
            sweepKeyRetention()
            // The session set's restart step (revision 31): the sweep at this instant, and any re-seal a kill interrupted.
            runRound({ Log.w(TAG, "session set restart step failed: ${it.message}") }) { pipeline.stepSetTimers(clock(), restarted = true) }
            replayUndeliveredGroupCustody()
            // At startup too, not only on the 15-min heartbeat: this is where a device that just enabled
            // the Internet plane (or just finished its mint grace while the app was closed) actually mints.
            mintGroupRootsIfDue()
            // A start whose capabilities differ from the last profile we signed republishes it as an edit, ahead of the
            // stale check, which keeps the version (ADR 2026-11.264w): the first profile carrying a new bit is then strictly
            // newer than every one from before, which a peer's stored capabilities follow.
            republishProfileIfCapabilitiesChanged()
            // Stamp a publish time before building the frame: a device whose profile was last edited days
            // ago would otherwise seed a frame custody refuses as dead on arrival, and this seeding exists
            // precisely so first contact has a frame to diverge on.
            republishProfileIfStale()
            ownProfile() // seeds the row when the stamp is new; reuses it when custody already holds it
            profileSeedDone = true
        }

    /**
     * Flood our profile once per peer-epoch on **first coordination-plane contact** ([MeshTransport.reachable]
     * newcomers) — not only on link-up ([watchNeighbors]) — so the key exchange bootstraps over NAN alone
     * (`docs/NAN_CONCURRENCY_REAUDIT.md` §5.5): `reachable` needs no data path, a small profile rides the
     * fast plane immediately, and a larger one is already in custody (seeded above) where its digest
     * divergence pulls a link up. Coalesced to one origination per [PROFILE_REFLOOD_MIN_MS] no matter how
     * many newcomers arrive (receivers dedupe by the stable frame id + SeenSet, and the custody path covers
     * anyone the flood missed). BLE-driven newcomers trigger it too, harmlessly.
     *
     * A peer's departure from `reachable` and later return re-enters it as a newcomer, but not one worth a
     * flood inside the window it would be dropped in (#73): the frame id is stable, so a copy re-flooded within
     * the receivers' [SeenSet.DEFAULT_TTL_MS] is dropped by every one of them, and a Wi-Fi Aware edge peer
     * flapping across the 150 s linger used to cost the whole mesh a flood every 30 s that nobody kept. The
     * `flooded` memo — keyed on the frame id *and* the peer — lets one flood per (id, peer) through per window,
     * so a profile edit's fresh id makes every peer owed again, a peer that missed the window is served again
     * once it lapses, and a genuinely new peer floods on first sighting as before. A newcomer the 30 s floor
     * skipped is never memoed: it stays owed on its next epoch, exactly as it was.
     */
    private fun watchReachable(session: CoroutineScope) {
        session.launch {
            var known = emptySet<String>()
            var lastFloodAt = 0L
            // One flood per (frame id, peer) per receivers' SeenSet window: every send this suppresses is one
            // the far end's router would have dropped (the same invariant as ADR 2026-09.6nmy's link memo).
            val flooded = SeenSet(ttlMillis = SeenSet.DEFAULT_TTL_MS, clock = clock)
            transport.reachable.collect { current ->
                val ids = current.mapTo(HashSet()) { it.nodeId }
                val newcomers = ids - known
                known = ids
                if (newcomers.isEmpty()) return@collect
                // A sighting is what a parked room tick or a backed-off sealed tick was waiting for
                // (ADR 2026-09.y5f3) — before the reflood throttle, which is about our profile, not theirs.
                newcomers.forEach { ackSync.onReachable(Peer(it)) }
                val now = clock()
                if (now - lastFloodAt < PROFILE_REFLOOD_MIN_MS) return@collect
                val (wire, env) = ownProfile()
                val owed = newcomers.filter { !flooded.contains(refloodKey(env.id, it)) }
                if (owed.isEmpty()) return@collect // every newcomer already holds this id — a linger flap
                lastFloodAt = now
                owed.forEach { flooded.add(refloodKey(env.id, it)) }
                originateWire(wire, env)
            }
        }
    }

    /** The `flooded` memo's key in [watchReachable]: this profile frame, flooded for this peer. */
    private fun refloodKey(
        frameId: String,
        peerId: String,
    ): String = "$frameId|$peerId"

    /**
     * Records every phone that enters the nearby set as met (the Your mesh screen's "people this phone has
     * met"). Reads [nearbyPeers] — the same set the header's count and [neighbors] are — rather than the
     * transport's data-path links, so a phone sighted over BLE presence but never linked still counts as
     * met, and so "nearby" and "met" can never disagree about what proximity means (ADR 2026-09.2ajk).
     * Its own collector, off [watchNeighbors]: that one runs the custody re-offer hooks and a DB write does
     * not belong on it. A StateFlow collector that suspends only conflates, so a burst of joins costs one
     * write.
     */
    private fun watchMetPeers(session: CoroutineScope) {
        session.launch {
            var known = emptySet<String>()
            nearbyPeers.collect { current ->
                // An unresolved Bluetooth form's handle never becomes a met peer (ADR 2026-11.xp6d); the plane publishes
                // none, and this keeps it so.
                val ids = current.mapNotNullTo(HashSet()) { peer -> peer.nodeId.takeIf { !FormKeys.isForm(it) } }
                val newcomers = ids - known
                known = ids
                if (newcomers.isNotEmpty()) metPeers.recordMet(newcomers, clock())
            }
        }
    }

    /**
     * Posts the open-to-chat cue for [peerIds] (arrival order): the collision-aware label per peer (ADR 058,
     * the same resolution `InboundPipeline.notifyIncoming` uses) and, for a lone person, their avatar bytes.
     * A peer whose row is gone by now is simply not named.
     */
    private suspend fun postOpenToChat(peerIds: List<String>) {
        val labels = peers.labelIndex()
        val rows = peerIds.mapNotNull { peers.find(it) }
        if (rows.isEmpty()) return
        val names = rows.map { labels.labelFor(it.nodeId, it.name).text }
        // The face this phone draws for them: the user's own photo first (ADR 2026-12.zffz).
        val avatar = rows.singleOrNull()?.let { peers.faceBytes(it.nodeId, blobs::bytes) }
        notifier.notifyOpenToChat(names, avatar)
    }

    private fun watchProfileChanges(
        session: CoroutineScope,
        seeded: Job,
    ) {
        session.launch {
            var first = true
            // Five flows, each one settings edit: the board's number and key arrive as one value
            // (SettingsStore.loraBoard), so a bind or an unbind is one emission here, never two — folded with the two
            // switches that decide whether the profile names it and claims the compact door ([ownLora]).
            combine(
                settings.displayName,
                settings.status,
                settings.avatarUpdatedAt,
                settings.openToChat,
                combine(settings.loraBoard, settings.loraEnabled, settings.loraDmEnabled, ::ownLora),
            ) { name, status, avatarAt, openToChat, lora ->
                OwnPresentation(name, status, avatarAt, openToChat, lora)
            }
                // No distinctUntilChanged: every value is judged against the frame we published below, which is what
                // tells a change from none. Every one of the five flows is a projection of the one DataStore, which
                // re-emits on a write to ANY key (the seed's own stamp write, the ledger flush, a read-state stamp), and
                // each of those costs one read of the kept frame and publishes nothing — whether or not custody still
                // holds our profile (#335). A distinct here compared values as they
                // were emitted, not as anything was published: an edit and its revert, written while a publish was
                // signing the edit, fold into one value equal to the last, which distinct dropped, leaving custody on
                // the edit and the settings on the revert until the next edit (a bind then an unbind, MeshManagerTest
                // under the throttled stress). Before that, a `drop(1)` ahead of distinct made every launch publish a
                // "changed" profile on the first settings write after start (ADR 2026-09.qztx). Conflated, so the
                // writes that land while a publish runs are judged once, as the settings stand after them.
                .conflate()
                .collect {
                    if (first) {
                        first = false
                        // The stored state, not an edit — unless custody presents something else: an edit made
                        // while the mesh was stopped (a stamp not yet stale reuses the custodied bytes) or one
                        // written before this collector subscribed (its combine's initial value already carries
                        // it). Either is published once, here; the common launch publishes nothing. Judged
                        // against the row the startup seed leaves, never ahead of it: before the seed has
                        // refreshed a stale stamp, the row for the current one is the stale frame or nothing.
                        seeded.join()
                    }
                    // Every value is judged as the settings stand now, never as it was emitted. A burst of edits
                    // queued one value per write, and `broadcastProfile` signs the settings of its own moment, so
                    // each queued value minted the newest frame again: a board bound at start, then a rename, cost
                    // three versions of one profile, each a flood and a sealed update to every contact.
                    val cause = publishedPresentsOtherThan(currentPresentation()) ?: return@collect
                    metrics.onProfileRepublished(cause)
                    broadcastProfile()
                    broadcastSealedProfile()
                }
        }
    }

    /** The own-profile fields as the settings hold them now: what [watchProfileChanges] judges a change by. */
    private suspend fun currentPresentation(): OwnPresentation =
        OwnPresentation(
            name = settings.displayName.first(),
            status = settings.status.first(),
            avatarUpdatedAt = settings.avatarUpdatedAt.first(),
            openToChat = settings.openToChat.first(),
            lora = currentLora(),
        )

    /**
     * Why the profile frame we published under the current stamp presents something other than [live] — the
     * fields the frame carries, compared as the frame carries them (the avatar by its hash, the name and status
     * normalized and capped) — or null when it presents the same. The frame is the one kept in settings
     * ([SettingsStore.ownProfileFrame]), or custody's row before a build that keeps it has signed or seeded one: never
     * custody alone, whose quotas evict our own frames like anyone's, so a settings write to any key after an eviction
     * minted a version and sealed it to every confirmed session (#335). No frame at all is "other": the read never signs
     * one, because a frame signed here from the edited settings would carry the current stamp's id, which peers already
     * hold for the frame before the edit, and they would drop the edit as a duplicate. The cause is for the metrics alone:
     * either one publishes.
     */
    private suspend fun publishedPresentsOtherThan(live: OwnPresentation): ProfileRepublishCause? {
        // Under the lock, so the stamp and its frame are read as one publish left them, never between its writes.
        val published =
            profileLock.withLock {
                val id = FrameId.profileId(identity.nodeId(), settings.profilePublishedAt.first())
                keptOwnProfile(id)?.second ?: forwardStore.frame(id, clock())?.envelope
            } ?: return ProfileRepublishCause.NO_CUSTODY_ROW
        val held = WireCodec.decodePayload<ProfileContent>(published.payload) ?: return ProfileRepublishCause.NO_CUSTODY_ROW
        val differs =
            held.name != normalizeSingleLine(live.name).clampToUtf16(TextLimits.DISPLAY_NAME) ||
                held.status != normalizeSingleLine(live.status).clampToUtf16(TextLimits.STATUS) ||
                held.avatarHash != settings.ownAvatarHash.first() ||
                held.openToChat != live.openToChat ||
                held.loraNode != live.lora.board?.node ||
                held.loraKey != live.lora.board?.key ||
                // A build that gained or lost a capability bit (CAP_CALL) reuses the held frame for the current stamp,
                // so peers would not see the change until an edit or the 12 h republish. So does a switch that moved
                // CAP_LORA_DIRECT while the mesh was stopped.
                held.capabilities != capabilitiesWith(live.lora.direct) ||
                // A `pqkeys` rotation moves the pointer beside the bit (ADR 2026-11.d97g): the profile must follow it.
                held.pqv != pqPublishedVersion()
        return if (differs) ProfileRepublishCause.PRESENTATION_CHANGED else null
    }

    /**
     * What our profile says about LoRa (ADR 2026-10.x9fa): the bound [board] only while the plane is switched on — a
     * profile that names a board the phone is not listening to would have contacts address compact DMs its board acks
     * and nobody reads — and [Protocol.CAP_LORA_DIRECT] only while the DM switch is on too, and only on a build bound to
     * read `0x11` ([bindLoraDirect]). With DMs off our ✓✓ would never ride back compact, and the sender's re-probe would
     * ask that board for ever.
     *
     * The bit is Meshtastic's door and nobody else's (ADR 2026-11.gsqu, Stage 4): it needs a bound Meshtastic [board], the
     * one `loraNode` names. Before, it read only the switches, so after a MeshCore bind cleared the Meshtastic identity
     * ([app.getknit.knit.data.settings.BoardBindPolicy]) the profile dropped `loraNode` / `loraKey` and kept the bit,
     * telling contacts to address a board it no longer had. MeshCore's door is claimed by the sealed `meshcoreKey` alone
     * ([ownMeshcoreKey]).
     */
    private fun ownLora(
        board: LoraBoard?,
        enabled: Boolean,
        dms: Boolean,
    ): OwnLora {
        val named = board.takeIf { enabled }
        return OwnLora(board = named, direct = named != null && dms && loraSeal != null)
    }

    /** [ownLora] as the settings read now: what the next profile we sign carries. */
    private suspend fun currentLora(): OwnLora =
        ownLora(settings.loraBoard.first(), settings.loraEnabled.first(), settings.loraDmEnabled.first())

    /**
     * Our profile's capability bits: the build's, the wired extras, the compact door when [direct], and [Protocol.CAP_PQ]
     * exactly while post-quantum is on and a `pqkeys` frame has been published (the pqxdh contract §5: profile-only, never
     * a HELLO, an advert or an SSI, and never in [Protocol.LOCAL_CAPABILITIES]).
     */
    private fun capabilitiesWith(direct: Boolean): Long {
        val pq = if (pqPublishedVersion() != null) Protocol.CAP_PQ else 0L
        return (Protocol.LOCAL_CAPABILITIES and withheldCapabilities.inv()) or extraCapabilities or
            (if (direct) Protocol.CAP_LORA_DIRECT else 0L) or pq
    }

    /** The version our profile names in `pqv` beside [Protocol.CAP_PQ]: the last `pqkeys` published, while post-quantum is on. */
    private fun pqPublishedVersion(): Long? = if (pqOn()) identity.lastPublishedPqKeys()?.version else null

    private fun watchIncomingFiles(session: CoroutineScope) {
        session.launch {
            transport.incomingFiles.handleEach(
                handle = { file ->
                    when (file.kind) {
                        FileKind.AVATAR -> {
                            pipeline.onAvatarReceived(file.fromNodeId, file.key, file.mime, file.path)
                        }

                        FileKind.ATTACHMENT -> {
                            // Noted before the bytes are stored: this channel is the phone-to-phone paths' (a board
                            // carries no file, the spool is not a transport), and the §9.5 deferral reads the arrival
                            // as the evidence the row's plane only stands in for — a heal round that finds these
                            // bytes in hand must never find them unexplained, whatever order the row lands in. A
                            // contact's direct link too (ADR 2026-10.a5yj): its delivery is proof below, as a
                            // radio's is, so the memo bridges the same gap before that proof is written.
                            attachmentDefer.noteRadioArrival(file.key)
                            val stored = blobExchange.onReceived(file.key, file.mime, file.path, file.resumedFrom, from = file.fromNodeId)
                            // Hash-checked and held now, so the memo above becomes proof that outlives the process: this
                            // phone, the photo's recipient, holds bytes a radio or a direct link gave it, and never
                            // uploads them (ADR 2026-10.vy27, a5yj). After the store, never before — the memo is a
                            // deferral, this is for good. Recorded under the plane that carried them.
                            val plane = if (file.via == TransportKind.DirectLink) DeliveryPlane.DirectLink else DeliveryPlane.Nearby
                            if (stored) blobs.recordHolder(file.key, identity.nodeId(), plane, clock())
                        }
                    }
                },
                // The link counts a file as arriving until it is taken here (#138): stored, refused, or thrown on.
                taken = { transport.fileTaken(it.fromNodeId, it.key) },
                // One file's failure, not the collector's (#139): the next file is handled, and this one is re-asked.
                onFailure = { file, t ->
                    Log.w(TAG, "incoming ${file.kind} ${file.key.take(LOG_KEY_CHARS)}… from ${file.fromNodeId} failed", t)
                },
            )
        }
    }

    private fun watchIncomingDigests(session: CoroutineScope) {
        session.launch {
            // A neighbor advertised the custody ids it holds → push it just the frames it lacks (the id-diff).
            // By the plane it crossed: one off a contact's direct link is answered inside that link's rule (ADR 2026-10.a5yj).
            // Its first round is cut here and goes at once; later rounds are the serve loop's as the link drains, so this
            // collector never waits on a link ([serveCustodyRoundsPeriodically]). One failed answer costs that digest, never
            // the collector.
            transport.incomingDigests.collect {
                runRound({ e -> roundFailed(MeshRound.CUSTODY, e) }) {
                    forwardSync.onDigest(it.fromNodeId, it.ids, it.via, it.proven, it.link)
                }
                onDigestAnswered?.invoke(it)
            }
        }
    }

    private suspend fun pushProfileTo(peer: Peer) {
        // Custody our own profile (ORIGIN_SELF), exactly as a peer that receives it carries it (ORIGIN_RELAY).
        // Without this our store is permanently missing our own profile while every peer holds it, so the
        // store-and-forward digests never converge and the mesh churns NDPs forever. Idempotent while custody holds
        // the current stamp's row; after the quota evicted it, the kept frame goes back byte for byte (#335).
        val (wire, env) = ownProfile()
        router.sendOwn(wire, env.id, peer)
        sendAvatarIfNeeded(peer)
    }

    /**
     * Publishes a **changed** profile: stamps a fresh publish time, floods the frame, and re-ships the
     * avatar to any neighbor that lacks it.
     *
     * The stamp is what makes the change propagate at all. [currentProfileEnvelope] keys the frame id
     * (and its `sentAt`) on [SettingsStore.profilePublishedAt], so re-flooding under the previous stamp
     * re-sends an id the mesh has already seen: the receiver drops it at [MeshRouter]'s `SeenSet` before
     * [InboundPipeline] ever parses it, and [ForwardSync.onSeen] short-circuits on `store.has(id)` — so
     * our own custody keeps the *pre-change* bytes and re-serves them to every late joiner and across the
     * Internet plane. The change then stays invisible until [republishProfileIfStale] mints a new id up
     * to 12 h later. That is exactly how a display name set moments after first contact stayed blank on
     * the peer while the avatar — pushed as a file, not a frame, so no id dedupes it — arrived normally.
     *
     * Bumping [SettingsStore.profileVersion] is not enough on its own: the version is the receiver's LWW
     * key, and a frame that never reaches [InboundPipeline.handleProfile] never gets to present it.
     *
     * Callers that re-send **unchanged** content deliberately do NOT come through here — [watchReachable]'s
     * first-sighting reflood and [pushProfileTo]'s first-contact push both read [ownProfile], because reusing the
     * id is precisely what lets a receiver dedupe a copy it already holds. Only a content change earns a
     * new stamp — and the version bump, the stamp and the signing happen under [profileLock] as one step,
     * so nothing reads the new stamp with the old version (or the old stamp with the new one) and signs that.
     */
    private suspend fun broadcastProfile() {
        val (wire, env) =
            profileLock.withLock {
                // Monotonic bump, persisted: a version that's stable across restarts is what keeps a
                // custodied profile from minting a new frame every launch (see SettingsStore.profileVersion).
                // Past a badge-only version too (ADR 2026-10.r99s): peers hold it as our watermark.
                settings.setProfileVersion(maxOf(clock(), profileVersion() + 1))
                // Ahead of building the envelope: the stamp IS the frame id (and the custody `sentAt`) it reads.
                settings.setProfilePublishedAt(nextPublishStamp())
                signOwnProfileLocked(edited = true)
            }
        originateWire(wire, env)
        transport.neighbors.value.forEach { sendAvatarIfNeeded(it) }
    }

    /**
     * A publish stamp strictly past the last one. The stamp is the frame id, so two edits inside one clock
     * tick would otherwise share an id — the second a `SeenSet` duplicate on every peer and a `store.has`
     * no-op in custody, invisible until the next republish. Caller holds [profileLock].
     */
    private suspend fun nextPublishStamp(): Long = maxOf(clock(), settings.profilePublishedAt.first() + 1)

    /**
     * Sends our avatar file to [peer] only if we haven't already sent them this exact avatar. Profile
     * edits that don't touch the avatar (e.g. a status change) re-broadcast the profile frame but no
     * longer re-ship the (unchanged) avatar JPEG to every neighbor.
     *
     * The push is recorded in the exchange's serve memo as a serve of [peer]'s ask would be ([BlobExchange.claimPush],
     * ADR 2026-11.4ckq): the receiver's database re-arm asks us for a face it lacks, and an ask that crosses the push —
     * still queued, or in the stack buffer where neither end sees it (#121) — is refused and answered SENDING rather than
     * served a second copy, while one after the memo lapses is served: a lost push comes back on the next round. A copy
     * of it already on its way to [peer] (its ask was served first, or our last push is still queued) is not pushed again.
     * A push that found no route stamps nothing, so the next ask is served at once.
     */
    private suspend fun sendAvatarIfNeeded(peer: Peer) {
        val hash = settings.ownAvatarHash.first() ?: return
        if (sentAvatarHashes[peer.nodeId] == hash) return
        if (transport.fileInFlightTo(peer.nodeId, hash) || !blobExchange.claimPush(hash, peer.nodeId)) {
            Log.i(TAG, "avatar ${hash.take(LOG_KEY_CHARS)}… to ${peer.nodeId}: a copy is already on its way, not pushed")
            sentAvatarHashes[peer.nodeId] = hash
            return
        }
        val avatar = blobStore.fileFor(hash)
        if (avatar == null || !transport.sendFile(avatar, peer, avatarMeta(hash))) blobExchange.forgetPush(hash, peer.nodeId)
        if (avatar != null) sentAvatarHashes[peer.nodeId] = hash
    }

    private fun avatarMeta(hash: String): FileMeta = FileMeta(FileKind.AVATAR, key = hash, mime = AVATAR_MIME)

    /**
     * Fans a sealed profile update (`CTL_PROFILE`) to every peer we hold a confirmed v2 session with.
     *
     * This does **not** replace [broadcastProfile]; the two ship together. A cleartext `profile` frame
     * remains the only thing that works at first contact — it is authenticated against the `pubKey`
     * inside its own payload, so it can never be encrypted — and the only thing a pre-ratchet peer can
     * read. What this adds is the copy that reaches an *established* contact with no radio path, since a
     * `profile` frame is deliberately not scope-carried (`docs/SPOOL_PROTOCOL.md` §4.4), and it takes
     * name/status/avatar changes off the cleartext plane for peers that can read it.
     *
     * The target set is confirmed sessions rather than "accepted conversations": for every field the cleartext
     * frame also carries, a sealed profile discloses nothing that frame does not already flood to everyone, so
     * narrowing it would cost propagation and buy no privacy. The sealed-only fields are not that: the MeshCore
     * board's key goes to **direct contacts only** ([MeshcoreAudience], ADR 2026-11.gsqu's Stage 4 amendment), since
     * a stranger gets a confirmed session from one DM (#290) and a blocked person keeps theirs (#249); every other
     * confirmed session gets the same version without it.
     *
     * Deduped per (peer, version) rather than floored on a timer. A profile edit is rare and
     * user-visible, so a time floor would suppress a real second edit — worse than the storm it
     * prevents — and one send per version suffices because custody and the Internet plane both carry the
     * frame to a peer that is offline right now.
     *
     * Re-run from [heal] as well as from [watchProfileChanges], because the target set is *confirmed*
     * sessions and an edit does not wait for one. A session that confirms just after the edit would
     * otherwise never be told: the fan-out already ran, found that peer unconfirmed (or found nothing at
     * all), and nothing re-tried. First contact is where this bites — a name is typically set within
     * seconds of meeting a peer, while an initiator's session stays unconfirmed until the peer answers
     * under it. [sentProfileVersions] makes the repeat free once every session has the current version;
     * being in-memory, the first heartbeat after a restart re-sends it once, which the receiver applies
     * idempotently.
     */
    private suspend fun broadcastSealedProfile() = sealedFanOutLock.withLock { broadcastSealedProfileLocked() }

    /**
     * [broadcastSealedProfile], under [sealedFanOutLock]. An audience-only mint (ADR 2026-11.gsqu, Stage 5b-1) is sealed
     * only to the sessions whose copy changed — a peer that became a direct contact or stopped being one — and to those
     * whose last copy is older than custody keeps it ([SEALED_PROFILE_STALE_MS]) ([MeshcoreFanOutRule.plan]). Every other
     * owed session is marked sent at it unsealed, since the copy it holds already says what this version would, keeping the
     * time that copy was sealed. Any other version, and any session whose last copy is not known, is sealed as before. The
     * accepted cost (the maintainer's decision, 2026-11-13): a carrier sees whose direct-contact status we changed, and when.
     */
    private suspend fun broadcastSealedProfileLocked() {
        publishBadgesIfChanged()
        val audience = currentAudience()
        // Sealed and recorded at the version the audience was read with, never one read after it: a mint in between
        // (a block, an accept) would otherwise seal the newer version for the older set (the Stage 4 review).
        val version = audience.version
        if (version <= 0L) return
        // Who is owed this version comes first: on every heal with nobody owed — the common case — the payload's
        // five settings reads and its build are skipped, not just the sends.
        // Confirmed sessions only: our unanswered reset also exports (ADR 2026-10.j67x), and a profile sealed on it
        // would carry the reset's init unflagged (#90) — the peer's answer confirms it, and the next heal sends.
        val owed =
            ratchet.exportedRoots().filter {
                it.confirmed && (sentProfileVersions[it.peerId]?.version != version || sealedOutsideFanOut.containsKey(it.peerId))
            }
        if (owed.isEmpty()) return
        val me = identity.nodeId()
        val avatarHash = settings.ownAvatarHash.first()
        val payload = currentProfilePayload(version, avatarHash)
        val era = SealedProfileEra(version, audience.claim?.key, audience.direct, visibleFingerprint(payload))
        rememberEra(era)
        val claimMinted = meshcoreClaims?.sealedVersion?.first() == version
        val now = clock()
        // What each owed session holds, as far as this process knows: an intro since, or no record, is nothing known.
        val marks = owed.associate { it.peerId to sealedOutsideFanOut[it.peerId] }
        val judged =
            owed.map { session ->
                val record = sentProfileVersions[session.peerId]?.takeIf { marks[session.peerId] == null }
                OwedSeal(session.peerId, record?.let { sealedEras[it.version] }, record?.sealedAt ?: 0L)
            }
        val plan =
            MeshcoreFanOutRule.plan(judged, era, claimMinted, now, SEALED_PROFILE_STALE_MS)
        // A spare keeps the time its copy was sealed: only a seal makes a copy fresh (the 8e041ba9 re-park lesson).
        judged.filter { it.peerId in plan.spare }.forEach { sentProfileVersions[it.peerId] = SealedRecord(version, it.sealedAt) }
        metrics.onSealedProfilesPlanned(spared = plan.spare.size, stale = plan.stale)
        owed.filter { it.peerId in plan.seal }.forEach { session ->
            // Per recipient: the MeshCore key to a direct contact of the set this version was minted for, to no one else,
            // and every other copy padded to the same length.
            var sealed: SealedProfileSend? = null
            val sent =
                sendCtlDm(
                    session.peerId,
                    payload,
                    avatarHash,
                    me,
                    CtlDmPurpose.PROFILE_FANOUT,
                    onId = { id -> sealed = sealed?.withFrameId(id) },
                ) { v3 ->
                    profileCopy(session.peerId, payload, audience, v3).also {
                        if (onSealedProfile != null) {
                            sealed =
                                SealedProfileSend(
                                    session.peerId,
                                    version,
                                    it,
                                    it.sealBytes(v3).plaintext.size,
                                    mark = marks[session.peerId],
                                )
                        }
                    }
                }
            if (sent) {
                sentProfileVersions[session.peerId] = SealedRecord(version, now)
                // Only the intro this seal supersedes: one sent since keeps its mark.
                marks[session.peerId]?.let { sealedOutsideFanOut.remove(session.peerId, it) }
                sealed?.let { onSealedProfile?.invoke(it) }
            }
        }
    }

    /**
     * Keeps [era] for later fan-outs to judge against, and only the newest [MAX_SEALED_ERAS]. A version two fan-outs built
     * different copies of (a field written in settings before its edit's version bump, read by a heal in between) has no
     * single copy a peer can be said to hold: it is forgotten and never kept again, so a peer recorded at it is sealed.
     * Under [sealedFanOutLock].
     */
    private fun rememberEra(era: SealedProfileEra) {
        if (era.version in ambiguousEras) return
        val kept = sealedEras.putIfAbsent(era.version, era)
        if (kept != null && !kept.sameCopiesAs(era)) {
            sealedEras.remove(era.version)
            ambiguousEras += era.version
        }
        while (sealedEras.size > MAX_SEALED_ERAS) sealedEras.keys.minOrNull()?.let(sealedEras::remove) ?: break
        sealedEras.keys.minOrNull()?.let { oldest -> ambiguousEras.removeAll { it < oldest } }
    }

    /**
     * A local fingerprint of everything a sealed profile [keyless] shows its recipient but the version and the MeshCore
     * claim (the key and its signature): [SealedProfileEra.visible]. Never sent, never logged.
     */
    private fun visibleFingerprint(keyless: MessageContent): String {
        val unversioned = keyless.copy(pr = keyless.pr?.copy(version = 0L, meshcoreKey = null, meshcoreSig = null))
        return hexOf(sha256("knit-sealed-visible".encodeToByteArray() + unversioned.encode()))
    }

    /**
     * [audience]'s copy of [keyless] for [peerId] in the layout [v3] picks: the key **and** its signature for a direct
     * contact of the set the version was minted for, both or neither (ADR 2026-11.gsqu, Stage 5d, crypto B2: the signature
     * alone, beside the board's publicly flooded adverts, would tie our node id to the board); for anyone else, while a
     * key is claimed, the keyless copy padded to the keyed one's length ([MeshcoreProfilePad]), so the copies of one
     * version are one size whoever they go to ([MeshcoreProfileCopy]). A pad that misses is counted
     * (`sealedProfilePadMisses`) and the bare keyless copy sent: never the key to a non-contact, and never a stranded peer
     * holding an older keyed copy.
     */
    private fun profileCopy(
        peerId: String,
        keyless: MessageContent,
        audience: MeshcoreAudience,
        v3: Boolean,
    ): MessageContent {
        val copy = MeshcoreProfileCopy.of(keyless, audience.claim, toContact = audience.keyFor(peerId) != null, v3 = v3)
        if (copy.padMissed) {
            metrics.onSealedProfilePadMissed()
            Log.w(TAG, "sealed profile pad missed: a keyless copy goes unpadded")
        }
        return copy.content
    }

    /**
     * The audience to seal for now: [publishMeshcoreClaimIfChanged]'s, read again once if another version was minted
     * between its read and this one, so the fan-out seals the newest version there is, and always for its own set.
     */
    private suspend fun currentAudience(): MeshcoreAudience {
        val audience = publishMeshcoreClaimIfChanged()
        beforeSealedProfileFanOut?.invoke()
        return if (profileVersion() != audience.version) publishMeshcoreClaimIfChanged() else audience
    }

    /** One sealed profile copy sent, as [onSealedProfile] reports it: never logged, it holds the key when keyed. */
    internal class SealedProfileSend(
        val peerId: String,
        val version: Long,
        val content: MessageContent,
        /** The sealed plaintext's length, in the layout its recipient's seal picked. */
        val plaintextBytes: Int,
        /** The `CHAT` frame's id, which a carrier's custody holds it under. */
        val frameId: String? = null,
        /** The intro mark ([onIntroMarked]'s token) this seal was owed for and supersedes, or null for none. */
        val mark: Long? = null,
    ) {
        fun withFrameId(id: String): SealedProfileSend = SealedProfileSend(peerId, version, content, plaintextBytes, id, mark)

        override fun toString(): String = "SealedProfileSend($peerId, v=$version)"
    }

    /**
     * Test seam: runs in [currentAudience] between the audience read and its re-check — where `mesh/lab` changes the
     * contact set to race a mint against the seal. Null in production.
     */
    @Volatile
    internal var beforeSealedProfileFanOut: (suspend () -> Unit)? = null

    /**
     * Test seam: told of each peer [sendIntroTo] marks owed a fan-out seal ([sealedOutsideFanOut]), with the mark's token,
     * before its own seal. `mesh/lab` counts the fan-out's designed re-seal of a marked session by it, exactly: the fan-out's
     * copy names the token it supersedes ([SealedProfileSend.mark]). Null in production.
     */
    @Volatile
    internal var onIntroMarked: ((peerId: String, token: Long) -> Unit)? = null

    /**
     * Test seam: told of the LoRa-held DM receipts ([dmAcks]) an outbound DM to a peer carried inline (ADR 054), by id, once
     * its seal took them — the ride itself, which `mesh/lab` waits on before it reads the hold. Null in production.
     */
    @Volatile
    internal var onDmAcksInlined: ((recipientId: String, ackIds: List<String>) -> Unit)? = null

    /** Test seam: told of each sealed profile copy the fan-out sent, with the content it sealed. Null in production. */
    @Volatile
    internal var onSealedProfile: ((SealedProfileSend) -> Unit)? = null

    /**
     * The sealed presentation payload (`CTL_PROFILE`) for the current profile at [version]: every recipient's base copy, so
     * it never carries the MeshCore key or its signature (ADR 2026-11.gsqu, Stage 5d, crypto B2). [profileCopy] adds both
     * for a direct contact alone, off [MeshcoreAudience.keyFor].
     */
    private suspend fun currentProfilePayload(
        version: Long,
        avatarHash: String?,
    ): MessageContent {
        val board = currentLora().board
        return MessageContent(
            body = "",
            ctl = MessageContent.CTL_PROFILE,
            pr =
                ProfilePayload(
                    name = normalizeSingleLine(settings.displayName.first()).clampToUtf16(TextLimits.DISPLAY_NAME),
                    status = normalizeSingleLine(settings.status.first()).clampToUtf16(TextLimits.STATUS),
                    avatarHash = avatarHash,
                    version = version,
                    openToChat = settings.openToChat.first(),
                    loraNode = board?.node,
                    loraKey = board?.key,
                    badges = shownBadges().first().ifEmpty { null },
                ),
        )
    }

    /**
     * Our profile version as the sealed path states it: the cleartext profile's, or the later one a badge-only change
     * was published under ([BadgeJournal.sealedVersion]), or a MeshCore claim change ([MeshcoreClaimJournal.sealedVersion]).
     * Every edit mints past all three.
     */
    private suspend fun profileVersion(): Long =
        maxOf(
            settings.profileVersion.first(),
            badgeJournal?.sealedVersion?.first() ?: 0L,
            meshcoreClaims?.sealedVersion?.first() ?: 0L,
        )

    /**
     * Publishes a change in the badges our sealed profile carries (ADR 2026-10.r99s) **without** touching the cleartext
     * profile: a fresh version for the sealed path alone, then the sealed fan-out. A cleartext frame whose version
     * moved with no visible field changed would tell every carrier the holder shows a supporter badge. Judged against
     * the fingerprint published last, persisted, so a change made while the mesh was stopped mints a version of its own
     * too, and one version never carries two badge lists.
     */
    private fun watchBadgeChanges(session: CoroutineScope) {
        badgeJournal ?: return
        session.launch {
            shownBadges().collect { if (publishBadgesIfChanged()) broadcastSealedProfile() }
        }
    }

    /** The sealed-only fields' watchers: each mints a sealed version of its own, never a cleartext one. */
    private fun watchSealedOnlyChanges(session: CoroutineScope) {
        watchBadgeChanges(session)
        watchMeshcoreClaim(session)
    }

    /**
     * Mints a sealed version for the badge list live now if it is not the one published last, and says whether it did.
     * Run before every sealed send as well as by [watchBadgeChanges], so a send never states a published version with a
     * list that version did not carry (a quick off-and-on the watcher's `combine` conflated, a heal or an intro inside
     * it). Under [profileLock], read and write together.
     */
    private suspend fun publishBadgesIfChanged(): Boolean {
        val journal = badgeJournal ?: return false
        return profileLock.withLock {
            val fingerprint = badgeFingerprint(shownBadges().first())
            if (fingerprint == (journal.publishedFingerprint.first() ?: badgeFingerprint(emptyList()))) return@withLock false
            journal.putSealed(maxOf(clock(), profileVersion() + 1), fingerprint)
            true
        }
    }

    /**
     * The badges our sealed profile carries (docs/SUPPORTER_BADGE.md C-5-10, C-6-4): none while "Show my supporter badge"
     * is off, else the held ones, at most [BadgeEntry.MAX_PER_PROFILE], in their held order, to every recipient alike —
     * opt-in is the whole gate (the maintainer's decision, 2026-10-14). Whether each still verifies is each receiver's
     * question at its own clock.
     */
    private fun shownBadges(): Flow<List<BadgeEntry>> {
        val journal = badgeJournal ?: return flowOf(emptyList())
        return combine(journal.show, journal.held) { on, held ->
            if (on) held.take(BadgeEntry.MAX_PER_PROFILE).map { it.entry() } else emptyList()
        }.distinctUntilChanged()
    }

    /**
     * The MeshCore board our sealed profile names, with its proof (ADR 2026-11.gsqu, Stage 4 and 5d) — and, there being no
     * capability bit, the claim of the compact DM door on it: [MeshcoreClaimRule] over the settings as they stand (the key
     * and its signature from one read, [MeshcoreClaimJournal.board]), our node id and the seam ([bindMeshcoreDirect]).
     * Null, which a receiver reads as no claim, in a manager wired with no claim journal. Never what "our own board" is
     * judged by: [meshcoreBoardMap] reads the raw key, so it holds before the signature lands (lora N6).
     */
    private suspend fun ownMeshcoreKey(): MeshcoreBoardClaim? {
        val journal = meshcoreClaims ?: return null
        return MeshcoreClaimRule.claim(
            board = journal.board.first(),
            nodeId = identity.nodeId(),
            enabled = settings.loraEnabled.first(),
            dms = settings.loraDmEnabled.first(),
            readsMeshcoreDms = meshcoreDirectBound.value,
        )
    }

    /**
     * Test seam (ADR 2026-11.gsqu, Stage 5d): a claim the sealed fan-out carries **instead of** our own ([ownMeshcoreKey]),
     * whatever the settings, the switches or the seam say, and unchecked — so `mesh/lab` can make a node seal another
     * node's key and signature (a forger) and watch its contacts refuse it. A change wakes the claim watcher, which mints a
     * version for it as for any claim change. Null in production: nothing outside the tests and the lab sets it.
     */
    internal val meshcoreClaimForTest = MutableStateFlow<MeshcoreBoardClaim?>(null)

    /**
     * Publishes a change in what our sealed profile claims about MeshCore ([ownMeshcoreKey]), or in the direct contacts it
     * is claimed to ([MeshcoreAudience]), **without** touching the cleartext profile, as a badge change is
     * ([watchBadgeChanges]): the key is sealed-only, so a cleartext version that moved with no visible field changed would
     * tell every carrier something sealed did. Judged against the fingerprint published last, persisted, so a change made
     * while the mesh was stopped mints a version of its own too, and one version never carries two claims or two
     * audiences. Collects the inputs only to be woken: each pass reads them afresh.
     */
    private fun watchMeshcoreClaim(session: CoroutineScope) {
        val journal = meshcoreClaims ?: return
        session.launch {
            val me = identity.nodeId()
            // The key and its signature are one flow (Stage 5d): a signature landing alone, for a key already stored, wakes
            // this as a claim change, since the claim was null without it.
            val claim =
                combine(
                    journal.board,
                    settings.loraEnabled,
                    settings.loraDmEnabled,
                    meshcoreDirectBound,
                    meshcoreClaimForTest,
                ) { board, on, dms, bound, forced -> forced ?: MeshcoreClaimRule.claim(board, me, on, dms, bound) }
            combine(claim, directContacts?.observe() ?: flowOf(emptySet())) { claimed, direct ->
                // The contacts matter only while a key is claimed: unclaimed, every recipient gets the same bytes.
                claimed?.let { it to direct }
            }.distinctUntilChanged()
                .conflate()
                .collect { if (publishMeshcoreClaimIfChanged().minted) broadcastSealedProfile() }
        }
    }

    /**
     * Mints a sealed version for the MeshCore claim and its audience as they stand, if they are not the ones published last,
     * and answers that audience ([MeshcoreAudience.minted] says whether it minted). Run before every sealed send as well as
     * by [watchMeshcoreClaim], and the send keys each recipient's copy off the audience it answers, so a version is only
     * ever sealed for the contact set it was minted for. Under [profileLock], read and write together.
     *
     * The audience is in the version on purpose. [sentProfileVersions] dedupes by version and the receiver's gate takes an
     * equal version (`version < updatedAt` is refused, `==` applies), so a peer that becomes a contact — an accept, a
     * verify, an unblock — must get a strictly newer version carrying the key, or the keyless copy it already holds would
     * stand; and one that stops being a contact (a block) gets a newer keyless one, which clears the key it holds.
     */
    private suspend fun publishMeshcoreClaimIfChanged(): MeshcoreAudience =
        profileLock.withLock {
            val journal = meshcoreClaims ?: return@withLock MeshcoreAudience.NONE.at(profileVersion())
            val audience = meshcoreAudience()
            val fingerprint = meshcoreFingerprint(audience)
            if (fingerprint ==
                (journal.publishedFingerprint.first() ?: meshcoreFingerprint(MeshcoreAudience.NONE))
            ) {
                return@withLock audience.at(profileVersion())
            }
            journal.putSealed(maxOf(clock(), profileVersion() + 1), fingerprint)
            audience.at(profileVersion(), minted = true)
        }

    /**
     * Our claim ([ownMeshcoreKey], or the test seam's [meshcoreClaimForTest]) and, only while there is one, the direct
     * contacts it goes to, read afresh.
     */
    private suspend fun meshcoreAudience(): MeshcoreAudience {
        val claim = meshcoreClaimForTest.value ?: ownMeshcoreKey() ?: return MeshcoreAudience.NONE
        return MeshcoreAudience(claim, directContacts?.read().orEmpty())
    }

    /**
     * A local fingerprint of a claim and its audience, the key and its signature by their bytes and the contacts sorted:
     * what [publishMeshcoreClaimIfChanged] compares. Never sent, never logged. The signature is in it (Stage 5d), so a
     * copy is never sealed under a version minted for other bytes; a board's signature is deterministic, so a re-sign
     * mints nothing. Unclaimed, it is the fingerprint it was before 5d, so an unclaimed phone mints nothing on upgrade.
     */
    private fun meshcoreFingerprint(audience: MeshcoreAudience): String {
        val claim = audience.claim
        val key = claim?.key?.let(MeshcoreKey::bytesOrNull) ?: ByteArray(0)
        val sig = claim?.sig?.let(MeshcoreBind::sigBytesOrNull) ?: ByteArray(0)
        val contacts = audience.direct.sorted().fold(ByteArray(0)) { acc, id -> acc + id.encodeToByteArray() + 0.toByte() }
        return hexOf(sha256("knit-meshcore-claim".encodeToByteArray() + key + sig + contacts))
    }

    /** A local fingerprint of a badge list: what [watchBadgeChanges] compares. Never sent anywhere. */
    private fun badgeFingerprint(badges: List<BadgeEntry>): String =
        hexOf(
            sha256(
                badges.fold(ByteArray(0)) { acc, b ->
                    acc +
                        b.w.size
                            .toString()
                            .encodeToByteArray() + b.w + b.r
                },
            ),
        )

    /**
     * The contact-card intro to [peerId] (`IntroSync`): one sealed `CTL_PROFILE` DM, exactly the frame
     * [broadcastSealedProfile] sends to an established contact — here sent to a peer whose session does
     * not exist yet, so `ratchet.sealDm` runs the X3DH initiation off the pinned prekey and the init rides
     * the frame. No new wire: every deployed build reads it, and the receiver's ordinary profile-version
     * gate makes a stale or version-0 payload a harmless no-op while the session still forms. Bypasses
     * [sentProfileVersions] on purpose — the driver owns its own floors. False when nothing could be sealed.
     * An [IntroPurpose.REQUEST] copy carries `contactRequest = true` (ADR 2026-11.sc3w), set before the pad so the
     * keyed and keyless copies still match in length; an answer or a bootstrap never does.
     */
    private suspend fun sendIntroTo(
        peerId: String,
        purpose: IntroPurpose,
    ): Boolean {
        val avatarHash = settings.ownAvatarHash.first()
        val before = profileVersion()
        publishBadgesIfChanged()
        val audience = currentAudience()
        // A mint made here (a badge or claim change the watcher had not reached yet) leaves the watcher's own pass finding
        // nothing to publish, and so no fan-out: the confirmed sessions would wait for the next heal. Fan it out now, off
        // this call, which may be answering an init inside the inbound pipeline. The chaos sweep's 2026-11-13 find.
        if (audience.version != before) sessionScope?.launch { broadcastSealedProfile() }
        val payload =
            currentProfilePayload(audience.version, avatarHash).let { content ->
                if (purpose == IntroPurpose.REQUEST) content.copy(pr = content.pr?.copy(contactRequest = true)) else content
            }
        // Marked before the seal: once it may have gone, what the peer holds is no longer what the fan-out's record says,
        // and a fan-out deciding meanwhile must not spare it. Kept even when nothing went (it may have overwritten an
        // earlier intro's mark): the cost is one seal the fan-out need not have made.
        val token = outsideFanOutTokens.incrementAndGet()
        sealedOutsideFanOut[peerId] = token
        onIntroMarked?.invoke(peerId, token)
        return sendCtlDm(peerId, payload, avatarHash, identity.nodeId(), CtlDmPurpose.INTRO) { v3 ->
            profileCopy(peerId, payload, audience, v3)
        }
    }

    /**
     * [TransferSignals]: one sealed `CTL_TRANSFER` DM to [peerId] — the offer/answer/credentials of a direct
     * Wi-Fi file transfer (`transfer/TransferManager`), never a message. False when nothing could be sealed.
     */
    override suspend fun sendTransferSignal(
        peerId: String,
        payload: TransferPayload,
    ): Boolean =
        sendCtlDm(
            peerId,
            MessageContent(body = "", ctl = MessageContent.CTL_TRANSFER, xf = payload),
            null,
            identity.nodeId(),
            CtlDmPurpose.TRANSFER,
        )

    /**
     * [UpdateSignals]: one `CTL_APP_UPDATE` (ADR 2026-11.29m7) to [peerId], sealed the way a presence key is
     * ([sealPresenceKeys]: under a confirmed session only, signed `relay = false`) and handed to that contact's live link,
     * so the router never floods it, no node custodies it and no spool is pushed it. False when [peerId] is not on a
     * proven link ([readLinked]) or nothing could be sealed.
     */
    override suspend fun sendAppUpdate(
        peerId: String,
        payload: AppUpdatePayload,
    ): Boolean {
        if (!readLinked(peerId)) return false
        val frame = sealPresenceKeys(peerId, MessageContent(body = "", ctl = MessageContent.CTL_APP_UPDATE, au = payload)) ?: return false
        router.sendOwn(frame.wire, frame.id, to = Peer(peerId), live = true)
        return true
    }

    /**
     * `mesh/lab`'s flood seam (`PeerUpdateLabTest`), the sibling of [sendPresenceKeyAsAFork]: seals [payload] as
     * [sendAppUpdate] does, then marks the copy for relay and originates it as every DM goes, custodied and flooded, as a
     * contact running a modified build could: `relay` sits outside the signed bytes, so the signature still holds. The
     * receiver must drop it (`DropReason.APP_UPDATE_NOT_FROM_LINK`).
     */
    internal suspend fun floodAppUpdateForLab(
        peerId: String,
        payload: AppUpdatePayload,
    ): Boolean {
        val frame = sealPresenceKeys(peerId, MessageContent(body = "", ctl = MessageContent.CTL_APP_UPDATE, au = payload)) ?: return false
        val flooded =
            WireEnvelope(ttl = frame.wire.ttl, hops = frame.wire.hops, relay = true, sig = frame.wire.sig, signed = frame.wire.signed)
        val env = WireCodec.decodeEnvelope(flooded.signed) ?: return false
        // The way a modified client floods its own frame: custody first, then the air, as every originated DM goes.
        originateWire(flooded, env)
        return true
    }

    /**
     * Whether [peerId] may be told this phone's build, or be heard about it (ADR 2026-11.29m7): on a proven link now, not
     * blocked, an accepted contact, and one whose pinned profile takes direct transfers and v2 seals, which a build that
     * cannot take the APK lacks. A blocked thread stays accepted, so the block list is read here on its own.
     */
    suspend fun mayAnnounceUpdateTo(peerId: String): Boolean {
        if (!readLinked(peerId) || peerId in settings.blockedNodeIds.first()) return false
        val caps = peers.find(peerId)?.capabilities ?: return false
        val needed = Protocol.CAP_DIRECT_TRANSFER or Protocol.CAP_RATCHET
        return caps and needed == needed && AcceptanceSnapshot.of(settings, peers, messages, identity.nodeId()).isAccepted(peerId)
    }

    /**
     * [CallSignals]: one sealed `CTL_CALL` DM to [peerId] — the offer, answer, late candidates or hang-up of a voice
     * call (`call/CallManager`), never a message. It rides every path a DM rides (C-3.1-3). False when nothing could
     * be sealed.
     */
    override suspend fun sendCallSignal(
        peerId: String,
        payload: CallPayload,
    ): Boolean =
        sendCtlDm(
            peerId,
            MessageContent(body = "", ctl = MessageContent.CTL_CALL, cl = payload),
            null,
            identity.nodeId(),
            CtlDmPurpose.CALL,
        )

    /**
     * Issues [payload] as this phone's scope config for [conversationId] (`CTL_SCOPE_CONFIG`, docs/SPOOL_PROTOCOL.md
     * §5) — a peer's node id with [ScopeConfigPayload.groupId] null, or a group's id with the same id in the payload —
     * and records it as our own row, so this phone reads the winner its peers will. True when it was sealed and
     * flooded. Nothing calls it yet but tests: the next phase issues a config only where a phone's home is not the
     * shared default relay (ADR 2026-10.8kfx).
     *
     * An ordinary custodied sealed ctl, flooded and refilled like any other, and only ever sealed:
     *  - **No v1 and no cleartext form.** A null seal sends nothing. A v1 wrap would land on a pre-ratchet build as an
     *    empty bubble (ADR 018), and a config has no cleartext twin.
     *  - **Never a session opened for it.** A DM seals only under a confirmed session ([RatchetSessions.sealDm]'s
     *    `confirmedOnly`, judged under the ratchet lock): no first-contact init, and not on our own unanswered reset,
     *    whose init an unflagged copy would carry into the peer's hour-long incidental floor (#90, ADR 2026-10.j67x).
     *    The config waits for the answer, as the sealed profile does ([broadcastSealedProfile]).
     *  - **A group rides its sender-key chain** ([sealGroupRatchet]), only while every other member's pairwise
     *    session is already confirmed — so a seed this send mints goes out over sessions that exist, never an X3DH
     *    opened for the config — and never the v1 group form it would otherwise fall back to.
     *  - **Only what a peer would take.** The payload must pass [ScopeConfigPolicy.validate] and be news against our own
     *    held rows; a config every peer would refuse or keep past is not worth a chain key. Pick its version with
     *    [ScopeConfigPolicy.nextVersion] over [ScopeConfigRepository.winning], the eligible winner. The version is
     *    never checked against our clock: a phone whose clock runs slow still sends, at a low version. Our row is
     *    written before the seal ([ScopeConfigRepository.reserve]) and given back if the seal sends nothing.
     */
    suspend fun sendScopeConfig(
        conversationId: String,
        payload: ScopeConfigPayload,
    ): Boolean {
        val me = identity.nodeId()
        val group = Conversations.kindFor(conversationId) == ConversationKind.GROUP
        if (!group && Conversations.kindFor(conversationId) != ConversationKind.DM) return false
        if (conversationId == me) return false
        val now = clock()
        val config =
            when (val result = ScopeConfigPolicy.validate(payload, conversationId, conversationId.takeIf { group }, me)) {
                is ScopeConfigPolicy.Result.Refused -> return false
                is ScopeConfigPolicy.Result.Valid -> result.config
            }
        // Our own row first, in one transaction with the read that says it is news; given back if nothing is sent.
        val reservation = scopeConfigs.reserve(config, now) ?: return false
        val content = MessageContent(body = "", ctl = MessageContent.CTL_SCOPE_CONFIG, sc = payload)
        val sent = if (group) sealScopeConfigGroup(conversationId, content, me) else sealScopeConfigDm(conversationId, content, me)
        if (!sent) scopeConfigs.release(reservation)
        return sent
    }

    /**
     * Seals one `CTL_PRESENCE_KEY` (ADR 2026-11.xp6d) to [peerId] for the key engine: the named v2 layout (the compact
     * one has no label for `pk`), under a confirmed session only — never an X3DH, never over our own unanswered reset —
     * and signed `relay = false`, the shape of the live-link tick: the router never floods it, no node custodies it and no
     * spool is pushed it. Null when it cannot seal; nothing is persisted then. The root tag is the seal's own.
     */
    private suspend fun sealPresenceKeys(
        peerId: String,
        content: MessageContent,
    ): PresenceKeyEngine.Sealed? {
        val peer = peers.find(peerId) ?: return null
        if ((peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L) return null
        val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) } ?: return null
        val me = identity.nodeId()
        val id = FrameId.new()
        val now = clock()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, peerId) }
        val tagged =
            ratchet.sealDmTagged(peerId, bundle.dhPublicKey(), ratchetPrekeyOf(peer), content.encode(), aad, now, confirmedOnly = true)
                ?: return null
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = tagged.sentAt,
                recipientId = peerId,
                payload = WireCodec.encodePayload(ChatContent(enc = tagged.envelope)),
            )
        return PresenceKeyEngine.Sealed(sign(env, relay = false), id, tagged.rootTag)
    }

    /**
     * Seals a restore's `AFTER_WIPE` session reset to [peerId] for the key engine's link-owed resets (ADR 2026-11.xp6d,
     * "Restore"): the reset [InboundPipeline.sendSessionReset] would flood, signed `relay = false` and handed back instead,
     * so it crosses one link and no relay ever sees whom it names. Null when the facade declines it.
     */
    private suspend fun sealLinkReset(
        peerId: String,
        remark: Boolean,
    ): PresenceKeyEngine.Sealed? {
        var sealed: Pair<WireEnvelope, String>? = null
        val cause = if (remark) RatchetSessions.ResetCause.REMARK_OWN else RatchetSessions.ResetCause.AFTER_WIPE
        val why =
            pipeline.sendSessionReset(
                peerId,
                identity.nodeId(),
                clock(),
                cause,
            ) { env -> sealed = sign(env, relay = false) to env.id }
        if (why != null) Log.i(TAG, "no link reset to $peerId: $why")
        val (wire, id) = sealed ?: return null
        // The root the seal committed, read straight after it under the engine's lock (no other reset of ours runs there):
        // a kept frame whose root another reset has since replaced is never resent ([PresenceKeyPolicy.linkReset]).
        val tag = ratchet.rootTagFor(peerId) ?: return null
        return PresenceKeyEngine.Sealed(wire, id, tag)
    }

    /**
     * `mesh/lab`'s fork seam (`MaliciousForkLabTest`): seals [payload] as this node's `CTL_PRESENCE_KEY` to [peerId] and
     * hands it to the live link, exactly as the key engine would — the frame a modified client sends with keys it chose
     * (another contact's, one equal to its peer's own, a churn of generations). False when it could not seal or no link
     * holds the peer. Production never calls it.
     */
    internal suspend fun sendPresenceKeyAsAFork(
        peerId: String,
        payload: PresenceKeyPayload,
    ): Boolean {
        val peer = transport.neighbors.value.firstOrNull { it.nodeId == peerId } ?: return false
        val frame = sealPresenceKeys(peerId, MessageContent(body = "", ctl = MessageContent.CTL_PRESENCE_KEY, pk = payload)) ?: return false
        router.sendOwn(frame.wire, frame.id, to = peer, live = true)
        return true
    }

    /** Our side of the session with [peerId] as a link-owed reset reads it: our own unanswered reset, and on which prekey. */
    private suspend fun pendingResetOf(peerId: String): PresenceKeyEngine.PendingReset {
        val session = ratchet.sessionFor(peerId)
        val pinned = peers.find(peerId)?.prekeyId
        return PresenceKeyEngine.PendingReset(
            ownPendingReset = session != null && session.weAreInitiator && !session.confirmed && session.lastResetSentAt > 0L,
            initOnPinnedPrekey = session != null && pinned != null && session.initPkid == pinned,
        )
    }

    /** A stored profile's capabilities (the pipeline's hook): a linked peer that just gained `CAP_BLIND_ADVERT` is owed its keys. */
    private fun onProfileCapabilities(
        nodeId: String,
        capabilities: Long?,
    ) {
        val engine = presenceKeys ?: return
        if (!engine.asksForKeys(capabilities)) return
        if (transport.neighbors.value.none { it.nodeId == nodeId }) return
        sessionScope?.launch { runRound({ Log.w(TAG, "presence keys failed: ${it.message}") }) { engine.reconcile("capability") } }
    }

    /** [sendScopeConfig]'s DM half: a v2 ctl DM under a confirmed session, or nothing. */
    private suspend fun sealScopeConfigDm(
        peerId: String,
        content: MessageContent,
        me: String,
    ): Boolean {
        val peer = peers.find(peerId) ?: return false
        if ((peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L) return false
        val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) } ?: return false
        val id = FrameId.new()
        val now = clock()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, peerId) }
        // The named v2 layout: the compact one has no label for `sc` (MessageContentV2 refuses it).
        val sealed =
            ratchet.sealDmTagged(peerId, bundle.dhPublicKey(), ratchetPrekeyOf(peer), content.encode(), aad, now, confirmedOnly = true)
                ?: return false
        originateSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = sealed.sentAt,
                recipientId = peerId,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed.envelope)),
            ),
        )
        return true
    }

    /**
     * [sendScopeConfig]'s group half: the sender-key form, with every member's session confirmed, or nothing. That check
     * reads [RatchetSessions.exportedRoots], which holds back a responder row we have never sealed on while its peer's DM
     * isn't accepted, and it is what keeps a seed this send mints ([distributeGroupSeed], ungated) off a member we are
     * quiet toward (ADR 2026-12.ajfq): such a group gets no config until this phone has sealed to that member (the ack its
     * group's accept sends, say) or the user has accepted their DM. `OneSidedAddLabTest` pins it.
     */
    private suspend fun sealScopeConfigGroup(
        groupId: String,
        content: MessageContent,
        me: String,
    ): Boolean {
        val group = groups.find(groupId)?.takeIf { !it.left }?.toGroupInfo() ?: return false
        if (me !in group.members) return false
        val confirmed = ratchet.exportedRoots().filter { it.confirmed }.mapTo(HashSet()) { it.peerId }
        if (!confirmed.containsAll(group.members.filter { it != me })) return false
        val id = FrameId.new()
        val now = clock()
        val sealed =
            (sealGroupRatchet(group, me, content, MessageCrypto.header(id, me, now, group.id)) as? GroupSealing.Sealed)?.env
                ?: return false
        originateSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = now,
                group = group,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed)),
            ),
        )
        return true
    }

    /**
     * One walkie chunk to [peerId] (docs/VOICE_CALLS.md §3.11): [chunk] sealed on the DM ratchet into a [FrameType.TALK]
     * frame, as small as the frame can be made, since a burst sends two a second over links as slow as Coded PHY's:
     *  - its payload is a [TalkSeal], the v3 seal under a binary header ([ChatContent] CBOR only for a header that form
     *    cannot carry);
     *  - it is unsigned, because the seal authenticates it to its addressee (the ADR 059 argument), and a relay never
     *    needs to read it;
     *  - its id is [FrameId.TALK_LENGTH] characters of a fresh one: it is a dedup key for minutes and nothing else.
     * No node custodies it, and it never rides LoRa. A live neighbour takes it alone, over its quickest link
     * ([MeshTransport.sendLive]), and relays it nowhere (ttl 0); anyone further gets a flood of at most [TALK_TTL] relays.
     * A contact's direct link (ADR 2026-10.a5yj) is such a neighbour: the chunk crosses it alone, after any radio link
     * to the peer, and needs no cast — though it is never a radio path ([talkRadioPath]) and the walkie raises one only
     * where the radios have none (docs/VOICE_CALLS.md C-3.11-8).
     *
     * A peer this phone has no path to — not a neighbour, and none of its own frames through a radio link of ours within
     * [TalkRadioPaths.WINDOW_MS] ([talkRadioPath]) — gets the chunk **cast** through the spools too (§2.7, [ScopeSync.cast]),
     * when a connected one would carry it: on an `ent`
     * spool that needs a cast ticket, ours or the peer's ([peerTicketed], from its walkie signal). The cast copy is
     * signed, as every frame the Internet plane carries is; the radio copy stays unsigned for Coded PHY's sake. Both
     * carry the same id, so the peer keeps whichever arrives first. With links but no path to the peer, the blind flood
     * still goes beside the cast. A neighbour whose live link is near its floor ([MeshTransport.liveLinkFading]) gets
     * the cast beside its radio copy too (ADR 2026-10.79yb's ninth amendment): a dying link keeps counting as a path
     * until its supervision timeout, about 20 s in which every chunk over it is lost. And [castToo] casts it beside the
     * radio copy whatever the radios say: the walkie's own verdict that its radio path loses chunks (`TalkRoute`, from
     * the peer's reports of what it heard), which no link here can see.
     *
     * The frame's size (its envelope's bytes), or null when nothing could be sealed, or there is neither a link nor a
     * spool to hand it to (nothing is sealed then, so the ratchet does not move).
     */
    suspend fun sendCallTalk(
        peerId: String,
        chunk: ByteArray,
        peerTicketed: Boolean = false,
        castToo: Boolean = false,
    ): Int? {
        val links = transport.neighbors.value
        val neighbour = links.firstOrNull { it.nodeId == peerId }
        val cast = castsTalk(peerId, links, peerTicketed, castToo)
        if (links.isEmpty() && !cast) return null
        val peer = peers.find(peerId)
        val bundle = peer?.pubKey?.let { PublicKeyBundle.decode(it) } ?: return null
        val me = identity.nodeId()
        val id = FrameId.new().take(FrameId.TALK_LENGTH)
        val now = clock()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, peerId) }
        val scheme = if (peer.readsCryptoV3()) EncEnvelope.VERSION_DM_V3 else EncEnvelope.VERSION_RATCHET
        // Only inside a confirmed session (confirmedOnly): the radio copy goes unsigned, and no unsigned frame may carry an
        // init, classical or post-quantum (the pqxdh contract §6, revision 10). With no session, or while our own init is
        // unanswered, the walkie seals nothing and the row stays as it was; the init's answer confirms it in seconds, and a
        // responder's row is confirmed from its first open. allowV4 false stays as the v4 half of the same rule.
        val sealed =
            ratchet.sealDmTagged(
                peerId,
                bundle.dhPublicKey(),
                ratchetPrekeyOf(peer),
                chunk,
                aad,
                now,
                scheme,
                confirmedOnly = true,
                allowV4 = false,
            ) ?: return null
        val enc = sealed.envelope
        val compact = enc.r?.takeIf { enc.v == EncEnvelope.VERSION_DM_V3 }?.let { TalkSeal.encode(it, enc.ct) }
        val payload = compact ?: WireCodec.encodePayload(ChatContent(enc = enc))
        val env =
            RelayEnvelope(type = FrameType.TALK, id = id, senderId = me, sentAt = sealed.sentAt, recipientId = peerId, payload = payload)
        val wire = WireEnvelope(ttl = if (neighbour != null) 0 else TALK_TTL, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))
        if (links.isNotEmpty()) router.sendOwn(wire, id, neighbour, live = true)
        val castTook = if (cast) castTalk(peerId, peerTicketed, env, wire) else 0
        return wire.signed.size.takeIf { links.isNotEmpty() || castTook > 0 }
    }

    /**
     * One beacon payload sealed for the group walkie ([sendGroupTalkKey], [sendGroupCallLeave]); [payload] null once the
     * seal failed ([sealedAt] then is when). Held in [talkKeySeals] under [talkKeySealLock]. Holds ciphertext only: the key
     * itself rides inside the group seal.
     */
    private class TalkKeySeal(
        val payload: ByteArray?,
        val sealedAt: Long,
    )

    /** What a [TalkKeySeal] is the seal of: one beacon phase of one kid of one session on one group. */
    private data class TalkKeySealKey(
        val groupId: String,
        val sid: String,
        val kid: Int,
        val phase: Int,
    )

    // The beacon seals, keyed by (group, sid, kid, phase) and kept in access order, the [TALK_KEY_SEALS] most recently
    // used: the live here, the leave that ends it and a here of the next key (a rekey or a glare switch) fit together, so
    // a leave never evicts the here still being re-sent and each kid is sealed once (the crypto design pass of
    // 2026-11-26). Under [talkKeySealLock].
    private val talkKeySeals =
        object : LinkedHashMap<TalkKeySealKey, TalkKeySeal>(TALK_KEY_SEALS + 1, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TalkKeySealKey, TalkKeySeal>?): Boolean = size > TALK_KEY_SEALS
        }
    private val talkKeySealLock = Mutex()

    /**
     * Sends this phone's group walkie talk [key] for session [sid] on group [groupId] (experimental, the group mesh call,
     * ADR 2026-11.ry36): a signed, non-custodial [FrameType.GROUP_CALL] here beacon at ttl [GROUP_CALL_TTL]. The call
     * layer calls it on join, on each new key and every 20 s.
     *
     * The payload — a `CTL_GROUP_TALK_KEY` sealed on the group's sender-key ratchet ([sealGroupRatchet]) under
     * [GroupTalkSeal.beaconAad], which binds no frame id and no `sentAt` — is sealed **once per (join, kid, phase)** and
     * every call wraps that same ciphertext in a fresh signed envelope (a new id, a new `sentAt`). A seal per beacon would
     * burn a chain step every 20 s, mint an epoch every ~67 minutes and run each receiver into `MAX_ADOPTIONS_PER_DAY`
     * within hours (the crypto design pass of 2026-11-25). A seal that failed is tried again no sooner than
     * [TALK_KEY_RESEAL_FLOOR_MS], since a failed distribution can still have spent a step.
     *
     * The envelope's [GroupInfo] names the group with no members, so the cleartext roster never rides a beacon. Sent by
     * [MeshRouter.originate]: no custody, no fast fan-out; a direct link refuses a frame addressed to nobody
     * ([app.getknit.knit.mesh.inet.LinkPairFilter]) and LoRa carries no flood. Cast too into the group's scope where [cast]
     * makes it due (ADR 2026-12.f92p, [groupCasts]), so a member online out of range gets the offer. When the group seal is out of
     * reach — eligibility is all-or-nothing, so one member without the ratchet silences the group — nothing is sent, never
     * a v1 seal. False when nothing was sent: no such group, the seal out of reach, or no radio link or cast to take it.
     */
    suspend fun sendGroupTalkKey(
        groupId: String,
        sid: String,
        key: TalkKey,
        cast: GroupCastPolicy.Ask? = null,
    ): Boolean {
        val group = heldGroupInfo(groupId) ?: return false
        val payload = beaconPayload(group, sid, key.kid, GroupTalkKeyPayload.PHASE_HERE, key.k) ?: return false
        val casts = groupCasts(GroupCastPolicy.Frame.HERE, groupId, cast, currentMembers(group))
        if (radioLinks().isEmpty() && !casts) return false
        sendBeacon(groupId, payload, casts, cast?.unlocked == true)
        return true
    }

    /**
     * Sends member [peerId] this phone's group walkie HERE for session [sid] of group [groupId], sealed to them alone (ADR
     * 2026-11.ry36's amendment of 2026-11-27): the heal for a member whose own leave dropped every group chain under which
     * our one group-sealed HERE could open, and which the call's rekey budget no longer re-mints. The call layer decides who
     * is owed one and when (`GroupCallManager.pairwiseDue`, the beacon round); this seals and sends it.
     *
     * The frame is a signed [FrameType.GROUP_CALL] at ttl [GROUP_CALL_TTL] addressed to [peerId] with **no group**: its
     * payload is a [ChatContent] around a v2 DM envelope on the pair's ratchet (the named form, which alone carries `gt`),
     * whose `CTL_GROUP_TALK_KEY` names the group inside the seal ([GroupTalkKeyPayload.g]). Not a DM `chat`: a chat is
     * custodial (a day, the per-sender quota, holes when it evicts real chat, ADR 016) and one that fails to open is reset
     * evidence; a `gcall` is neither, and is relayed one hop by type, as the group HERE reaches the member.
     *
     * - **Only under a confirmed session** (`confirmedOnly`, judged under the seal's lock): never an X3DH init, never on
     *   our own unanswered reset (#290), and with none nothing is sent in any form — no cleartext, no v1. The next round
     *   tries again.
     * - **Re-read under that lock** ([owed], and the group's row in the same transaction): this phone still holds the group
     *   and is in it, [peerId] is a current member, not departed, and the call layer still owes them this key. A rekey, a
     *   departure or a leave between the round and the seal seals nothing.
     * - **Sealed fresh each time**, under a new id and stamp: each copy is one DM chain step, and the call layer bounds
     *   how many (`PairwiseWindows`).
     * - **Radio links only**: to [peerId] alone when a phone radio links it, else to every phone radio neighbour, one of
     *   which relays it. Never custodied (not a custodial type), cast, fanned out, sent over a direct link or LoRa.
     *
     * False when nothing went: no radio link, no pinned key, a blocked member, no confirmed session or the rule moved.
     */
    @Suppress("CyclomaticComplexMethod") // each refusal ahead of the seal, and the lane or the radios after it
    suspend fun sendGroupTalkKeyTo(
        groupId: String,
        sid: String,
        peerId: String,
        key: TalkKey,
        owed: () -> Boolean,
    ): Boolean {
        val me = identity.nodeId()
        val links = radioLinks()
        // A member on our call's lane gets it there (ADR 2026-12.fc65); any other over the radios, as before.
        val lane = groupLane?.takeIf { it.up && peerId in it.onLane }
        if (peerId == me || (links.isEmpty() && lane == null)) return false
        // Hoisted ahead of the seal's transaction: a DataStore read cannot enroll in it.
        if (peerId in settings.blockedNodeIds.first()) return false
        val peer = peers.find(peerId)
        // Only to a member whose pinned profile says its build reads one (`CAP_GROUP_WALKIE`): a build without the group
        // walkie drops it unread, and every seal toward it would cost the pair a DM chain step the receiver holds as a
        // skipped key for nothing (the crypto review of 2026-12-01).
        if ((peer?.capabilities ?: 0L) and Protocol.CAP_GROUP_WALKIE == 0L) return false
        val bundle = peer?.pubKey?.let { PublicKeyBundle.decode(it) } ?: return false
        val id = FrameId.new()
        val now = clock()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, peerId) }
        val gt = GroupTalkKeyPayload(sid = sid, kid = key.kid, k = key.k.copyOf(), g = groupId)
        val plain =
            try {
                MessageContent(body = "", ctl = MessageContent.CTL_GROUP_TALK_KEY, gt = gt).encode()
            } finally {
                gt.k.fill(0)
            }
        val sealed =
            try {
                ratchet.sealDmTagged(
                    peerId,
                    bundle.dhPublicKey(),
                    ratchetPrekeyOf(peer),
                    plain,
                    aad,
                    now,
                    EncEnvelope.VERSION_RATCHET,
                    confirmedOnly = true,
                    guard = { owed() && memberOf(groupId, peerId, me) },
                )
            } finally {
                plain.fill(0)
            }
        if (sealed == null) {
            Log.i(TAG, "group talk key for ${groupId.take(GROUP_LOG_CHARS)} not sealed to ${peerId.take(GROUP_LOG_CHARS)}: sending nothing")
            return false
        }
        val env =
            RelayEnvelope(
                type = FrameType.GROUP_CALL,
                id = id,
                senderId = me,
                sentAt = sealed.sentAt,
                recipientId = peerId,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed.envelope)),
            )
        val wire = signedOneHop(env)
        if (lane != null) {
            router.markOwn(id)
            lane.send(wire)
        } else {
            val direct = links.firstOrNull { it.nodeId == peerId }
            for (link in if (direct != null) listOf(direct) else links) router.sendOwn(wire, id, link)
        }
        metrics.onGroupTalkKeyPairwise()
        Log.i(TAG, "group talk key for ${groupId.take(GROUP_LOG_CHARS)} sent to ${peerId.take(GROUP_LOG_CHARS)} pairwise")
        return true
    }

    // Read inside the pairwise seal's transaction: this phone holds [groupId] and is in it, and [peerId] is a current member.
    private suspend fun memberOf(
        groupId: String,
        peerId: String,
        me: String,
    ): Boolean {
        val group = groups.find(groupId)?.takeIf { !it.left } ?: return false
        val members = GroupMembersStore.decode(group.members)
        return me in members && peerId in members && peerId !in GroupMembersStore.decode(group.departed)
    }

    /**
     * Says this phone left session [sid] of group [groupId] (ADR 2026-11.ry36): a [FrameType.GROUP_CALL] leave beacon
     * naming [kid], the talk key it last beaconed, with no key, sealed and sent as a here is ([sendGroupTalkKey]). Sealed
     * at leave time, never in advance, and only while this phone still holds the group and has not left it: the call
     * layer's `left` flow sends it, and leaving the group sends it before `GroupRepository.leave` (a leave that commits
     * between this check and the seal finds the row left inside the seal's own lock, mints nothing and sends nothing,
     * [sealGroupRatchet]). Nothing is sealed without a radio link or a cast to carry it (ADR 2026-12.f92p), since the
     * leave is sent once and a seal nobody hears only spends a chain step.
     * Members that miss it see this phone quiet within `GroupCallManager.OFFER_MS`. False when nothing was sent.
     */
    suspend fun sendGroupCallLeave(
        groupId: String,
        sid: String,
        kid: Int,
        cast: GroupCastPolicy.Ask? = null,
    ): Boolean {
        val group = heldGroupInfo(groupId) ?: return false
        // Decided before the seal: a LEAVE nothing would carry spends no chain step.
        val casts = groupCasts(GroupCastPolicy.Frame.LEAVE, groupId, cast, currentMembers(group))
        if (radioLinks().isEmpty() && !casts) return false
        val payload = beaconPayload(group, sid, kid, GroupTalkKeyPayload.PHASE_LEAVE, ByteArray(0)) ?: return false
        sendBeacon(groupId, payload, casts, cast?.unlocked == true)
        Log.i(TAG, "group call leave for ${group.id.take(GROUP_LOG_CHARS)} sent")
        return true
    }

    // The group [groupId] as this phone holds it, when it holds it, has not left it and is in it; else null.
    private suspend fun heldGroupInfo(groupId: String): GroupInfo? {
        val group = groups.find(groupId)?.takeIf { !it.left }?.toGroupInfo() ?: return null
        return group.takeIf { identity.nodeId() in it.members }
    }

    // One signed one-hop beacon around [payload], to every radio neighbour, and cast into the group's scope when [cast]
    // (ADR 2026-12.f92p; [unlocked]: a member of the call said it holds a cast ticket, which a beacon's cast does not
    // need: `ScopeSync.castGroup` passes a `gcall` through a ticket gate on its own, #380).
    private suspend fun sendBeacon(
        groupId: String,
        payload: ByteArray,
        cast: Boolean = false,
        unlocked: Boolean = false,
    ) {
        val me = identity.nodeId()
        val env =
            RelayEnvelope(
                type = FrameType.GROUP_CALL,
                id = FrameId.new(),
                senderId = me,
                sentAt = clock(),
                group = GroupInfo(id = groupId, members = emptyList(), createdBy = me),
                payload = payload,
            )
        val wire = signedOneHop(env)
        // Over the radios always, so who is in the session never depends on a lane's host, and down the lane too.
        router.originate(wire, env.id)
        laneSend(wire)
        if (cast) castGroupFrame(groupId, unlocked, env, wire)
    }

    /**
     * Sends a group call's lane [invite] for session [sid] on group [groupId] (experimental, ADR 2026-12.fc65): the Wi-Fi
     * Direct group this phone hosts for the call and its lane's secret, sealed under this phone's own talk [key]
     * ([GroupLaneSeal]) in a signed, non-custodial [FrameType.GROUP_CALL] at ttl [GROUP_CALL_TTL], sent like a beacon
     * ([sendBeacon]: the group named with no members, [MeshRouter.originate] on the radios, relayed one hop).
     *
     * Every call seals afresh under a new frame id and `sentAt`, never a verbatim re-send: the seal's nonce is the frame
     * id's randomness and its AAD binds the stamp, so a receiver takes only an invite newer than the last ([GroupLaneInbox]).
     * It costs no group-ratchet step, so the caller may send one each beacon round. Nothing is sealed for a group this phone
     * does not hold, has left or is not in, an invite that does not validate, a key not [GroupLaneSeal.KEY_BYTES] or a
     * session id [FrameId.new] never minted. The signed frame, for the caller to put on the lane too (one id, so every
     * copy dedups), or null when nothing was sealed; sent on the radios only when there is a radio link.
     */
    suspend fun sendLaneInvite(
        groupId: String,
        sid: String,
        key: TalkKey,
        invite: GroupLaneInvite,
    ): WireEnvelope? {
        heldGroupInfo(groupId) ?: return null
        if (invite.validated() == null) return null
        val me = identity.nodeId()
        val id = FrameId.new()
        val now = clock()
        val payload = GroupLaneSeal.seal(key.k, sid, groupId, id, me, now, key.kid, invite) ?: return null
        val env =
            RelayEnvelope(
                type = FrameType.GROUP_CALL,
                id = id,
                senderId = me,
                sentAt = now,
                group = GroupInfo(id = groupId, members = emptyList(), createdBy = me),
                payload = payload,
            )
        val wire = signedOneHop(env)
        if (radioLinks().isNotEmpty()) router.originate(wire, id) else router.markOwn(id)
        laneSend(wire)
        return wire
    }

    // A beacon's payload for (group, [sid], [kid], [phase]): the cached seal, or a new one; [k] is the here's key (copied
    // into the plaintext, which is zeroed) or empty for a leave. A HERE sealed where group casts are wired carries its cast
    // flag `c` ([GroupTalkKeyPayload.c], ADR 2026-12.f92p), [castTicketed] read as it seals, true or false and never absent
    // so a supporter's HERE is as long as anyone's; a LEAVE and a build without group casts carry none. The flag is not in
    // the cache's key: a ticket that comes or lapses never reseals a HERE, which would cost a chain step and run receivers
    // toward `MAX_ADOPTIONS_PER_DAY`, so the flag holds for the kid's life.
    private suspend fun beaconPayload(
        group: GroupInfo,
        sid: String,
        kid: Int,
        phase: Int,
        k: ByteArray,
    ): ByteArray? =
        talkKeySealLock.withLock {
            val slot = TalkKeySealKey(group.id, sid, kid, phase)
            val held = talkKeySeals[slot]
            if (held?.payload != null) return@withLock held.payload
            val now = clock()
            if (held != null && now - held.sealedAt < TALK_KEY_RESEAL_FLOOR_MS) return@withLock null
            val me = identity.nodeId()
            val cast = if (groupCastsWired && phase == GroupTalkKeyPayload.PHASE_HERE) (hereTicketed ?: ::castTicketed)() else null
            val gt = GroupTalkKeyPayload(sid = sid, kid = kid, k = k.copyOf(), ph = phase, c = cast)
            val sealed =
                try {
                    val content = MessageContent(body = "", ctl = MessageContent.CTL_GROUP_TALK_KEY, gt = gt)
                    (sealGroupRatchet(group, me, content, GroupTalkSeal.beaconAad(me, group.id)) as? GroupSealing.Sealed)?.env
                } finally {
                    gt.k.fill(0)
                }
            if (sealed == null) {
                Log.w(
                    TAG,
                    "group talk key for ${group.id.take(GROUP_LOG_CHARS)} not sealed: a member cannot take the group seal; sending nothing",
                )
            }
            val payload = sealed?.let { WireCodec.encodePayload(ChatContent(enc = it)) }
            talkKeySeals[slot] = TalkKeySeal(payload, now)
            payload
        }

    /**
     * One group walkie chunk (experimental, the group mesh call's Phase 1): [chunk], a `TalkWire` chunk of session [sid],
     * sealed under this phone's talk [key] into a signed [FrameType.GROUP_TALK] frame ([GroupTalkSeal]) addressed to
     * nobody, at ttl [GROUP_CALL_TTL]: one frame for the whole group, sent to every radio neighbour by
     * [MeshRouter.originate], relayed one hop by each and custodied by none. Its nonce is its own fresh id's randomness.
     * Never over a direct link or LoRa; cast too into the group's scope where [cast] makes it due (ADR 2026-12.f92p:
     * group casts wired and a member in the call no radio reaches, [groupCasts]). The frame's size (its envelope's bytes),
     * or null when there is no radio link, lane or cast to hand it to (nothing is sealed then) or [chunk] is not a walkie
     * chunk.
     */
    suspend fun sendGroupTalk(
        sid: String,
        key: TalkKey,
        chunk: ByteArray,
        cast: GroupCastPolicy.Ask? = null,
    ): Int? {
        val lane = groupLane?.takeIf { it.up }
        val casts = cast != null && groupCasts(GroupCastPolicy.Frame.CHUNK, cast.groupId, cast, beaconMembers = null)
        if (radioLinks().isEmpty() && lane == null && !casts) return null
        val (_, numbered) = TalkWire.decode(chunk) ?: return null
        val me = identity.nodeId()
        val id = FrameId.new()
        val now = clock()
        val payload = GroupTalkSeal.seal(key.k, sid, id, me, now, key.kid, numbered.b, numbered.q, chunk) ?: return null
        val env = RelayEnvelope(type = FrameType.GROUP_TALK, id = id, senderId = me, sentAt = now, payload = payload)
        val wire = signedOneHop(env)
        when {
            lane == null -> router.originate(wire, id)

            // On the lane (ADR 2026-12.fc65): there alone, and a bridge's own chunk on the radios too, hop spent.
            lane.bridging && radioLinks().isNotEmpty() -> router.originate(hopSpent(wire), id)

            else -> router.markOwn(id)
        }
        lane?.send(wire)
        if (casts) castGroupFrame(cast.groupId, cast.unlocked, env, wire)
        return wire.signed.size
    }

    /**
     * The group call's Wi-Fi Direct lane, as the call's wiring hands it (ADR 2026-12.fc65); null with none. While it is
     * up, this phone's call frames ride it, the router relays none over the radios, and frames this phone takes off a
     * radio go up it.
     */
    @Volatile
    var groupLane: GroupLanePort? = null
        set(value) {
            field = value
            router.laneMember = { value?.up == true }
        }

    // A bridge's copies of call frames on the radios: under a receiver's per-link walkie meter, so a bridge never empties
    // its own bucket at the members it serves (IngressBudget.GROUP_WALKIE_PER_MINUTE).
    private val bridgeBudget = IngressBudget(BRIDGE_BURST, BRIDGE_PER_MINUTE, clock, IngressBudget::isGroupWalkie)

    private fun laneSend(wire: WireEnvelope) {
        groupLane?.takeIf { it.up }?.send(wire)
    }

    // A copy of [wire] whose hop is spent, so no build relays it (both routers stop at `hops >= min(ttl, 8)`): a group call's
    // lane and bridge copies, and a held re-seal sent to its peer over a link ([sendHeldReseals], #434).
    private fun hopSpent(wire: WireEnvelope) =
        WireEnvelope(ttl = GROUP_CALL_TTL, hops = GROUP_CALL_TTL, relay = wire.relay, sig = wire.sig, signed = wire.signed)

    /**
     * A call frame off the lane whose host is [hostId] (ADR 2026-12.fc65), to the router as any copy: its hop spent, under
     * the lane's own source ([GroupLaneSource]), so it spends no radio link's walkie budget, adds no relay and is never
     * radio evidence. Only `gcall` and `gtalk`; anything else, or bytes that will not decode, is dropped.
     */
    suspend fun laneDeliver(
        wire: WireEnvelope,
        hostId: String,
    ) {
        val env = runCatching { WireCodec.decodeEnvelope(wire.signed) }.getOrNull() ?: return
        if (env.type != FrameType.GROUP_TALK && env.type != FrameType.GROUP_CALL) return
        // The liveness check counts only a frame its sender signed: a host forging a member's id keeps nobody alive.
        val lane = groupLane
        if (lane != null && FrameId.admits(env) && pipeline.verifiesOneHop(wire, env)) lane.onLaneFrame(env.senderId)
        router.handleInbound(hopSpent(wire), env, GroupLaneSource.of(hostId), TransportKind.Other)
    }

    /**
     * Debug builds only (a bridge trial, `…debug.CALL --es op lanedeaf`): radio copies of call frames from link peers
     * whose id starts with one of [prefixes] are dropped, as if out of range; empty clears it.
     */
    internal fun debugDeafTo(prefixes: Set<String>) {
        if (!BuildConfig.DEBUG) return
        router.debugDeaf = if (prefixes.isEmpty()) null else { _, from -> prefixes.any { from.startsWith(it) } }
    }

    /**
     * Debug builds only (a bridge trial, `…debug.FACE --es op ask`): wants [hash] as a tap on an attachment would, naming
     * [holder] as the one we know holds it, so the exchange queries and asks the neighbours it would for a real want.
     * The leak probe of ADR 2026-12.zffz: a hash only another phone's `peer_local_photos` holds must never arrive.
     */
    internal suspend fun debugWantBlob(
        hash: String,
        holder: String,
    ) {
        if (!BuildConfig.DEBUG) return
        blobExchange.want(hash, author = holder, approved = true)
        transport.expectBulkTransfer(holder)
    }

    /** This phone's identity signature over a lane handshake's [transcript] (ADR 2026-12.fc65). */
    fun laneSign(transcript: ByteArray): ByteArray = messageCrypto.signRaw(transcript)

    /**
     * Whether [sig] over a lane handshake's [transcript] is [signer]'s under the key this phone pinned for it (ADR
     * 2026-12.fc65); false with none pinned.
     */
    suspend fun laneVerify(
        signer: String,
        transcript: ByteArray,
        sig: ByteArray,
    ): Boolean {
        val bundle = peers.find(signer)?.pubKey?.let { runCatching { PublicKeyBundle.decode(it) }.getOrNull() }
        return GroupLaneCrypto.verify(transcript, sig, bundle, signer)
    }

    /**
     * A lane host's check of a member's call frame before it forwards or delivers it (ADR 2026-12.fc65): a `gcall` or
     * `gtalk` with a canonical id, fresh, signed under its sender's pinned key (`InboundPipeline.verifiesOneHop`). Its
     * sender, or null when refused; the call layer checks the sender is in the session. No decrypt.
     */
    suspend fun laneCheck(wire: WireEnvelope): String? {
        val env = runCatching { WireCodec.decodeEnvelope(wire.signed) }.getOrNull() ?: return null
        if (env.type != FrameType.GROUP_TALK && env.type != FrameType.GROUP_CALL) return null
        if (!FrameId.admits(env)) return null
        return env.senderId.takeIf { pipeline.verifiesOneHop(wire, env) }
    }

    // A call frame this phone took after every check (the pipeline's verdict): a lane's uplink when it came off a radio,
    // and a bridge's copy on the radios (ADR 2026-12.fc65).
    private suspend fun laneTaken(
        wire: WireEnvelope,
        env: RelayEnvelope,
        fromNodeId: String,
        onLink: Boolean,
    ) {
        val lane = groupLane ?: return
        // A spool's cast (ADR 2026-12.f92p) is no radio's and no lane's: never uplinked, bridged or answered with an
        // invite. Its radio copy, if one comes, is taken here then ([radioAfterCast]).
        if (ScopeSync.isSpoolSource(fromNodeId)) return
        val viaLane = GroupLaneSource.isLaneSource(fromNodeId)
        if (!viaLane && onLink && fromNodeId == env.senderId) lane.onHeardDirect(env.senderId)
        if (!viaLane && env.type == FrameType.GROUP_CALL) lane.onHereHeard(env.senderId)
        if (!lane.up) return
        if (!viaLane) lane.send(wire)
        if (lane.bridging && radioLinks().isNotEmpty() && bridgeBudget.admit(BRIDGE)) router.bridgeSend(hopSpent(wire))
    }

    // The radio copy of a group call frame a spool cast here first (ADR 2026-12.f92p), verified by the router: a first
    // copy's work, which the cast did not do — the walkie's radio-path evidence and the lane's uplink. Without it two
    // members two hops apart on the radios would each cast for the other for the whole call, and lane members with no
    // Internet would lose a speaker off the lane whose cast reached the host first.
    //
    // The pipeline's verdict on the frame is the cast copy's, which may be a refusal (a member who left, still on the
    // founding roster the cast set reads) or still running: the lane takes this copy only from a member of its session
    // ([GroupLanePort.admits]), so a refused sender's frame is never uplinked or bridged, and nothing here waits on that
    // delivery (the security and crypto reviews of 2026-12-03).
    private suspend fun radioAfterCast(
        wire: WireEnvelope,
        env: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean,
    ) {
        noteVerified(wire, env, fromNodeId, kind)
        if (groupLane?.admits(env.senderId) == true) laneTaken(wire, env, fromNodeId, onLink)
    }

    // Whether [frame] of [group]'s is cast too (ADR 2026-12.f92p, [GroupCastPolicy]): group casts wired, a spool that
    // would carry it, and some member it is for — a chunk's the call's ([GroupCastPolicy.Ask.inCall]), a beacon's the
    // group's current members — with no radio path from here and not on the lane; never while this phone owes the group
    // a re-mint of its scope, nor a chunk or a HERE under a key a leaver holds. On a spool that gates casts by ticket, a
    // chunk needs this phone's ticket or a member's flag ([GroupCastPolicy.Ask.unlocked]); a beacon goes without, and the
    // spool carries it while a ticket holder is subscribed there (#380). A LEAVE may go with no [ask].
    //
    // Lock-free checks first: with group casts off, no spool carrying the scope or nobody to cast for, a chunk costs no
    // database read (the crypto review of 2026-12-03); the re-mint is read only for a frame that would otherwise go.
    private suspend fun groupCasts(
        frame: GroupCastPolicy.Frame,
        groupId: String,
        ask: GroupCastPolicy.Ask?,
        beaconMembers: Collection<String>?,
    ): Boolean {
        if (!groupCastsWired || (ask == null && frame != GroupCastPolicy.Frame.LEAVE)) return false
        val sync = scopeSync ?: return false
        if (!sync.canCastGroup(groupId, ask?.unlocked == true, beacon = frame != GroupCastPolicy.Frame.CHUNK)) return false
        val forMembers = if (frame == GroupCastPolicy.Frame.CHUNK) ask?.inCall.orEmpty() else beaconMembers.orEmpty()
        val onLane = groupLane?.takeIf { it.up }?.onLane.orEmpty()
        val me = identity.nodeId()
        val reachable = { member: String -> groupRadioPath(member) || member in onLane }
        val keySafe = ask?.keySafe == true
        // Without the re-mint first: nobody to cast for, or a key a leaver holds, ends it before the read.
        if (!GroupCastPolicy.casts(frame, forMembers, me, reachable, keySafe, remintOwed = false, castable = true)) return false
        return GroupCastPolicy.casts(frame, forMembers, me, reachable, keySafe, groupRemintOwed(groupId), castable = true)
    }

    // A group's current members, those who left it out: whom a beacon is for.
    private fun currentMembers(group: GroupInfo): List<String> {
        val departed = group.departed.orEmpty().toSet()
        return group.members.filter { it !in departed }
    }

    // Whether this phone owes [groupId] a re-mint of its spool scope after a departure (`GroupRootState.remintDueAt`):
    // until it lands the scope still opens for the member who left (ADR 2026-12.f92p).
    private suspend fun groupRemintOwed(groupId: String): Boolean = (groupRoots.find(groupId)?.remintDueAt ?: 0L) > 0L

    // Casts [wire]'s group call frame into [groupId]'s scope (ADR 2026-12.f92p): its own signature, so the cast is the
    // radio copy's bytes and a receiver keeps whichever comes first.
    private suspend fun castGroupFrame(
        groupId: String,
        unlocked: Boolean,
        env: RelayEnvelope,
        wire: WireEnvelope,
    ) {
        scopeSync?.castGroup(groupId, unlocked, env, wire.sig, wire.signed)
    }

    /**
     * Whether group [groupId]'s call frames would be cast now for a member no radio reaches (ADR 2026-12.f92p): what the
     * call screen labels a member's way by. [unlocked] and [keySafe] are the call layer's ([GroupCastPolicy.Ask]).
     */
    suspend fun groupCastsNow(
        groupId: String,
        unlocked: Boolean,
        keySafe: Boolean,
    ): Boolean = groupCastsWired && keySafe && scopeSync?.canCastGroup(groupId, unlocked) == true && !groupRemintOwed(groupId)

    /**
     * Whether the call screen says group [groupId]'s relays are why its members out of range hear nothing, and why
     * (docs/VOICE_CALLS.md C-3.15-21, [GroupCastPolicy.relayGap]): no connected spool hosting the group's scope would carry
     * a chunk ([ScopeSync.groupCastReach] with [unlocked]), one of them for want of a ticket or none carrying casts, while
     * some current member has no radio path and is not on the lane. [unlocked] and [keySafe] are the call layer's
     * ([GroupCastPolicy.Ask]). The spools are asked first, lock-free: the group's row and the re-mint are read only when
     * one of them is the reason.
     */
    suspend fun groupRelayGap(
        groupId: String,
        unlocked: Boolean,
        keySafe: Boolean,
    ): GroupRelayGap? {
        if (!groupCastsWired) return null
        val reach = scopeSync?.groupCastReach(groupId, unlocked) ?: return null
        if (reach == GroupCastReach.CARRIED || reach == GroupCastReach.NONE) return null
        val group = heldGroupInfo(groupId) ?: return null
        val onLane = groupLane?.takeIf { it.up }?.onLane.orEmpty()
        val me = identity.nodeId()
        val unreached = currentMembers(group).any { it != me && !groupRadioPath(it) && it !in onLane }
        // The re-mint is a database read: asked last, only when nothing else has ruled the notice out.
        if (!unreached || !keySafe) return null
        return GroupCastPolicy.relayGap(reach, unreached = true, keySafe = true, remintOwed = groupRemintOwed(groupId))
    }

    // A group walkie frame signed at ttl [GROUP_CALL_TTL]: its sender's neighbours relay it once (the router caps it there too).
    private fun signedOneHop(env: RelayEnvelope): WireEnvelope {
        val signed = WireCodec.encodeEnvelope(env)
        return WireEnvelope(ttl = GROUP_CALL_TTL, sig = messageCrypto.signRaw(signed), signed = signed)
    }

    /**
     * Whether a chunk to [peerId] is cast too: it is not a neighbour over any of [links] (a radio's or a contact's direct
     * link) and the radios have no path to it ([talkRadioPath]), or its own live link is near its floor
     * ([MeshTransport.liveLinkFading]), or the walkie asked ([castToo]); and a connected spool would carry the cast.
     */
    private fun castsTalk(
        peerId: String,
        links: Set<Peer>,
        peerTicketed: Boolean,
        castToo: Boolean,
    ): Boolean {
        val linked = links.any { it.nodeId == peerId }
        val fading = linked && transport.liveLinkFading(peerId)
        val path = linked || radioPathTo(peerId, radioLinks())
        return (castToo || fading || !path) && canCastTalk(peerId, peerTicketed)
    }

    /**
     * Whether a chunk to [peerId] has a radio path from these [links]: the peer is one, or its own frame came through one
     * within [TalkRadioPaths.WINDOW_MS]. Never [relayedPresence]: its linger is a statement to a reader, not a route.
     */
    private fun radioPathTo(
        peerId: String,
        links: Set<Peer>,
    ): Boolean = links.any { it.nodeId == peerId } || talkRadioPaths.pathTo(peerId, links.mapTo(HashSet()) { it.nodeId })

    /**
     * Whether group member [peerId] has a radio path for a group call frame now (ADR 2026-12.f92p): a radio neighbour, or
     * its own call frame came through a radio link of ours within [TalkRadioPaths.WINDOW_MS] ([callRadioPaths]) — never a
     * frame of its a neighbour passed on from a spool.
     */
    fun groupRadioPath(peerId: String): Boolean {
        val links = radioLinks()
        return links.any { it.nodeId == peerId } || callRadioPaths.pathTo(peerId, links.mapTo(HashSet()) { it.nodeId })
    }

    /** Whether a walkie chunk to [peerId] has a radio path now ([radioPathTo]): what the call screen labels its way by. */
    fun talkRadioPath(peerId: String): Boolean = radioPathTo(peerId, radioLinks())

    // The peers a phone radio holds a live link to: never a contact's direct Internet link (ADR 2026-10.a5yj), which is
    // a link to send on but not a radio path, a presence or a hand-off Your mesh credits.
    private fun radioLinks(): Set<Peer> = (transport as? CompositeMeshTransport)?.shortRangeNeighbors?.value ?: transport.neighbors.value

    private fun radioLinked(peerId: String): Boolean = transport.radioLinked(peerId)

    /** §2.7: casts [wire]'s frame to [peerId] through the spools, signed, and returns how many took it. */
    private suspend fun castTalk(
        peerId: String,
        peerTicketed: Boolean,
        env: RelayEnvelope,
        wire: WireEnvelope,
    ): Int = scopeSync?.cast(peerId, peerTicketed, env, messageCrypto.signRaw(wire.signed), wire.signed) ?: 0

    /**
     * Whether a walkie chunk to [peerId] could be cast through a connected spool now (§2.7), with the peer's ticket
     * flag [peerTicketed] — what [sendCallTalk] casts on. False without the plane.
     */
    fun canCastTalk(
        peerId: String,
        peerTicketed: Boolean,
    ): Boolean = scopeSync?.canCast(peerId, peerTicketed) == true

    /**
     * Whether a cast to [peerId] would reach it: [canCastTalk] on a spool the peer was lately seen on
     * ([ScopeSync.castCovers]). The call screen's label for a relay path; [sendCallTalk] casts on [canCastTalk] alone.
     */
    fun castCoversTalk(
        peerId: String,
        peerTicketed: Boolean,
    ): Boolean = scopeSync?.castCovers(peerId, peerTicketed) == true

    /** Whether this phone holds a cast ticket on a connected spool that carries casts — what its walkie signal says. */
    fun castTicketed(): Boolean = scopeSync?.castTicketed() == true

    /** [countKey]'s spool copy count on every relay ([ScopeSync.copyCountOf]), for the lab scenarios. */
    @VisibleForTesting
    internal fun spoolCopyCountOf(countKey: String): List<SpoolCopies.EntryView> = scopeSync?.copyCountOf(countKey).orEmpty()

    /** Whether every relay worker is idle ([ScopeSync.relaysIdle]), for the lab scenarios. */
    @VisibleForTesting
    internal fun spoolRelaysIdle(): Boolean = scopeSync?.relaysIdle() ?: true

    /**
     * Whether a direct link's signal to [peerId] could leave now (`docs/DIRECT_LINKS.md` L-1-3): as a sig through a
     * connected spool that advertises sigs and carries the pair's DM scope ([ScopeSync.canSig], C-7.8-17), or over a phone
     * radio's sealed link to the peer ([radioSignalLane], L-2-8).
     */
    suspend fun canSignalLink(peerId: String): Boolean = scopeSync?.canSig(peerId) == true || radioSignalLane(peerId)

    /**
     * Whether a direct link's signal to [peerId] may go over the radio (L-2-8): links wired here, never ourselves, a phone
     * radio holding a sealed link to the peer now ([MeshTransport.sealedRadioLinked], read off the link the send would
     * take, never the peer's proof capability as its stand-in), and a pinned profile carrying
     * [Protocol.CAP_LINK_SIG_RADIO] — an older build marks a radio copy's id seen before its spool-only door drops it,
     * which would cost the spool copy behind it.
     */
    private suspend fun radioSignalLane(peerId: String): Boolean {
        if (extraCapabilities and Protocol.CAP_LINK_SIG_RADIO == 0L || peerId == identity.nodeId()) return false
        if (!transport.sealedRadioLinked(peerId)) return false
        return (peers.find(peerId)?.capabilities ?: 0L) and Protocol.CAP_LINK_SIG_RADIO != 0L
    }

    /** The bytes a link signal to [peerId] would wait behind on the busiest sig-carrying spool socket ([ScopeSync.sigQueuedAhead]). */
    fun linkSignalQueued(peerId: String): Long? = scopeSync?.sigQueuedAhead(peerId)

    /**
     * Sends one direct-link [signal] (an OFFER, ANSWER or DECLINE, ADR 2026-10.a5yj) to [peerId] on every lane that takes
     * it (`docs/DIRECT_LINKS.md` L-2-2, L-2-8): over a phone radio's sealed link to the peer, point to point
     * ([MeshRouter.sendOwnShortRange], [radioSignalLane]), and as a sig through every connected spool that advertises sigs
     * ([ScopeSync.sig], C-7.8-17), which no ticket gates. One seal under one id on both: the peer takes the first copy and
     * drops the other by its id (C-7.8-15). The lanes that took it, or null when none did. What the signal carries — this
     * phone's addresses and half a lane's key — is for the one contact and the next ten seconds, so it never rides
     * custody, a flood, a hand-on, the coordination plane, a cast or a chat ctl, and no lane that will carry it means no
     * attempt, never a fallback.
     *
     * Nothing is sealed unless it can go, so the ratchet moves only for a signal a lane would take: links wired here,
     * never to ourselves, a lane available now (asked before the seal), and then [linkSignalFrame]'s refusals. The window
     * between the ask and the send (a spool or the radio link dropping in between) spends one chain key on nothing, a
     * hole the peer's chain reads past. Each call is one frame under a fresh id, sealed once and never re-sent: a retry is
     * a new attempt the link layer paces.
     */
    suspend fun sendLinkSignal(
        peerId: String,
        signal: LinkSignal,
    ): LinkSignalLanes? {
        if (peerId == identity.nodeId()) return null
        val sync = scopeSync
        val bySig = sync?.canSig(peerId) == true
        val byRadio = radioSignalLane(peerId)
        if (!bySig && !byRadio) return null
        val (env, wire) = linkSignalFrame(peerId, signal) ?: return null
        // The radio first: it lands in milliseconds, where a spool's lane takes its pull round.
        val radio = byRadio && router.sendOwnShortRange(wire, env.id, Peer(peerId))
        val sigs = bySig && sync.sig(peerId, env, wire.sig, wire.signed) > 0
        return LinkSignalLanes.of(radio = radio, relay = sigs)
    }

    /**
     * The signed `link` frame [sendLinkSignal] sends, or null with nothing sealed. The payload is [signal]'s CBOR
     * ([LinkSignals]) sealed on the DM ratchet, laid out as a walkie chunk's ([TalkSeal] under v3, else a [ChatContent]),
     * the AAD binding the frame id, both ends and the stamp. Refused, before any seal:
     *  - when this build does not wire links ([Protocol.CAP_INET_LINK] absent from [extraCapabilities]), or the
     *    signal is not one the peer's [InboundPipeline] would take ([LinkSignals.encode]);
     *  - an OFFER toward a pinned profile without [Protocol.CAP_INET_LINK]: an older build drops it unanswered. An
     *    ANSWER goes back on the OFFER's word, whatever profile we hold.
     *
     * And by the seal itself, which runs **under a confirmed session only** (`confirmedOnly`, judged under the ratchet
     * lock): never a first-contact X3DH and never our own unanswered reset, whose init an unflagged copy would carry
     * into the peer's hour-long incidental floor (#90, ADR 2026-10.j67x), and which the peer's inbound path refuses
     * unopened anyway. A null seal is no attempt — there is no v1 and no cleartext form of a signal.
     *
     * Signed like every frame the Internet plane carries, `ttl = 0` and `relay = false`: a frame for its addressee alone.
     */
    @Suppress("ReturnCount") // a ladder of refusals ahead of the one seal
    internal suspend fun linkSignalFrame(
        peerId: String,
        signal: LinkSignal,
    ): Pair<RelayEnvelope, WireEnvelope>? {
        if (extraCapabilities and Protocol.CAP_INET_LINK == 0L) return null
        val plaintext = LinkSignals.encode(signal) ?: return null
        val peer = peers.find(peerId) ?: return null
        if (signal.ph == LinkSignal.PHASE_OFFER && (peer.capabilities ?: 0L) and Protocol.CAP_INET_LINK == 0L) return null
        val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) } ?: return null
        val me = identity.nodeId()
        if (peerId == me) return null
        val id = FrameId.new()
        val now = clock()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, peerId) }
        val scheme = if (peer.readsCryptoV3()) EncEnvelope.VERSION_DM_V3 else EncEnvelope.VERSION_RATCHET
        val sealed =
            ratchet.sealDmTagged(peerId, bundle.dhPublicKey(), ratchetPrekeyOf(peer), plaintext, aad, now, scheme, confirmedOnly = true)
                ?: return null
        val enc = sealed.envelope
        val compact = enc.r?.takeIf { enc.v == EncEnvelope.VERSION_DM_V3 }?.let { TalkSeal.encode(it, enc.ct) }
        val payload = compact ?: WireCodec.encodePayload(ChatContent(enc = enc))
        val env =
            RelayEnvelope(type = FrameType.LINK, id = id, senderId = me, sentAt = sealed.sentAt, recipientId = peerId, payload = payload)
        val signed = WireCodec.encodeEnvelope(env)
        return env to WireEnvelope(ttl = 0, relay = false, sig = messageCrypto.signRaw(signed), signed = signed)
    }

    /**
     * Whether our DM attachment [hash] to [peerId] has no spool to go up to and is not provably held by them — a direct
     * link's bulk trigger (`docs/DIRECT_LINKS.md` L-7-7): every connected spool that carries the pair's scope refuses the
     * upload (no files ticket, the day spent, over the ticket's or the spool's limit). False with no spool plane, for
     * bytes not held here, and once the recipient's hold is proved (ADR 2026-10.vy27).
     */
    suspend fun attachmentStuck(
        peerId: String,
        hash: String,
    ): Boolean {
        val sync = scopeSync ?: return false
        if (blobs.heldInPair(hash, identity.nodeId(), peerId)) return false
        val size = blobs.sizes(listOf(hash))[hash]?.toInt() ?: return false
        return sync.refusesUpload(peerId, size)
    }

    /**
     * Since when the receiving end has wanted a contact's DM attachment [hash] in a way a direct link may carry, with
     * nothing bringing it — a direct link's receiving trigger (`docs/DIRECT_LINKS.md` L-7-9): the blob exchange's own
     * want ([BlobExchange.linkableSince]: the person's download limits and taps already said yes, and a fast-only want
     * only from an unmetered network, ADR 2026-10.js2p, a5yj), none of it held here, and no plane streaming it in. Null
     * otherwise. The sender is the one phone sure to hold it; a spool that had it would have brought it by now.
     */
    suspend fun attachmentWantedSince(hash: String): Long? {
        val since = blobExchange.linkableSince(hash) ?: return null
        return since.takeIf { !blobs.exists(hash) && hash !in transport.arrivingFiles() }
    }

    /**
     * Whether our own want of [hash] is held for a fast route ([BlobExchange.fastHeld], the want's `fastHeld`): over the
     * person's download limit, untapped, and its last step found no holder Wi-Fi Aware or a free link reaches. The one
     * receiving-end want whose link demand row may call for a link to a contact a radio links too (`MeshLinkPending`,
     * L-7-11, #236): the radio will not carry it. A plain want rides the radio, and its holder raises a free link for a
     * large copy itself.
     */
    fun attachmentFastHeld(hash: String): Boolean = blobExchange.fastHeld(hash)

    /**
     * Asks each of [linkPeers] that no radio links whether it holds our DM attachments to it that are still
     * [attachmentStuck] (ADR 2026-10.a5yj L-7-7, vy27; [LinkHolderProof]): the sender's proof of a photo the link carried
     * because no spool would take it. Run by the link demand's every round; the yes lands
     * through `onPeerHolds` as a `DirectLink` holder row, which unsticks the photo and settles its upload PROVED at the
     * spool plane's next look. Returns the (peer, hash) pairs queued, each still floored by `BlobExchange.confirmHeld`.
     */
    suspend fun proveStuckOverLinks(linkPeers: Collection<String>): List<Pair<String, String>> = linkProof.round(linkPeers)

    /**
     * Whether this phone may offer [peerId] a direct link now (ADR 2026-10.a5yj, `docs/DIRECT_LINKS.md` L-1-1): links
     * wired here, never ourselves or a blocked contact, a session with the peer that is confirmed (never our own first
     * contact or unanswered reset — the seal would refuse it anyway, `confirmedOnly`), a contact this person wrote to
     * or verified (a member met only through the commons is neither), and a pinned profile carrying
     * [Protocol.CAP_INET_LINK]. The sender's consent rule: the receiver asks only for an accepted contact.
     */
    @Suppress("ReturnCount") // a ladder of refusals
    suspend fun mayOfferLink(peerId: String): Boolean {
        if (extraCapabilities and Protocol.CAP_INET_LINK == 0L) return false
        val me = identity.nodeId()
        if (peerId == me || peerId in settings.blockedNodeIds.first()) return false
        val peer = peers.find(peerId) ?: return false
        if ((peer.capabilities ?: 0L) and Protocol.CAP_INET_LINK == 0L) return false
        if (ratchet.sessionFor(peerId)?.confirmed != true) return false
        return peer.verified || peerId in messages.conversationsIAuthoredIn(me)
    }

    /**
     * [TurnSource]: TURN credentials from the connected spools carrying [peerId]'s DM scope, or holding a ticket of
     * ours (ADR 2026-10.xkp4); empty without the plane.
     */
    override suspend fun turnServers(peerId: String): List<TurnServer> = turnServers(peerId) { null }

    /**
     * [TurnSource]: as [turnServers], each spool that names its TURN servers asked for the one [pick] ranks best
     * (C-7.6-51), and each credential carrying its spool's list and asking order, which the call chooses its one
     * server by (C-7.6-53).
     */
    override suspend fun turnServers(
        peerId: String,
        pick: (List<String>) -> String?,
    ): List<TurnServer> = scopeSync?.turnCredentials(peerId, pick).orEmpty().mapIndexedNotNull { asked, issue -> issue.toServer(asked) }

    /** [TurnSource]: a credential for the TURN server [entry] names, from a spool that lists it (C-7.6-54). */
    override suspend fun turnServerFor(
        peerId: String,
        entry: String,
    ): TurnServer? = scopeSync?.turnCredentialFor(peerId, entry)?.toServer(asked = 0)

    // Null for a credential with no URL libwebrtc would take: [TurnServer.fromSpool].
    private fun TurnIssue.toServer(asked: Int): TurnServer? =
        TurnServer.fromSpool(urls = reply.urls, user = reply.user, pass = reply.pass, spoolHosts = hosts, asked = asked)

    /** [TurnSource]: the STUN URIs every connected spool advertised in its HELLO (C-7.6-20); empty without the plane. */
    override fun stunUrls(): List<String> = scopeSync?.stunUrls().orEmpty()

    /** [TurnSource]: whether a connected spool would issue this phone TURN now (`SpoolStatus.turnForUs`); no without the plane. */
    override fun turnAvailable(): Boolean = scopeSync?.turnAvailable() == true

    /**
     * Seals one ctl DM ([payload], a `CTL_PROFILE` or `CTL_TRANSFER`) to [peerId]. For a profile the avatar hash is
     * repeated in the **cleartext**
     * [ChatContent.attachmentHash] — the DB v19 precedent (`docs/WIRE_COMPAT.md`) reapplied: it is what
     * lets a blind carrier custody the avatar bytes, and what the Internet plane's attachment pass reads
     * to fetch them (`docs/SPOOL_PROTOCOL.md` §9.5). The authoritative copy stays inside the seal.
     *
     * The hash and *only* the hash (ADR 035). `AVATAR_MIME` is a constant and so leaked nothing about the
     * avatar itself — but if this stayed the one sealed frame still carrying a cleartext mime, then
     * mime-presence would itself become a fresh distinguisher, sorting sealed frames into "profile update"
     * and "user message" for any carrier. Nulling it here is what stops the fix creating a new signal.
     *
     * A ctl DM is a v2 seal, so it goes only to a peer whose pinned profile carries [Protocol.CAP_RATCHET], the bit
     * [canSealTickTo] asks for: a v1-only reader (an iPhone today) could open none, and `ratchet.sealDm` would otherwise
     * start an X3DH off whatever prekey it found (the interop audit's IOS-7).
     */
    private suspend fun sendCtlDm(
        peerId: String,
        payload: MessageContent,
        avatarHash: String?,
        me: String,
        purpose: CtlDmPurpose,
        // Told the frame's id once its content is shaped: the sealed profile's test seam reports it.
        onId: (String) -> Unit = {},
        // The content to seal once the recipient's layout is known: a sealed profile's padded copy needs it.
        shape: (v3: Boolean) -> MessageContent = { payload },
    ): Boolean {
        val peer = peers.find(peerId) ?: return false
        if ((peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L) return false
        val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) } ?: return false
        val id = FrameId.new()
        val now = clock()
        val aad = RatchetSessions.SealAad(now, id) { MessageCrypto.header(id, me, it, peerId) }
        val v3 = peer.readsCryptoV3()
        val (plaintext, scheme) = shape(v3).sealBytes(v3)
        // A row sealing v4 takes the named layout, shaped as for a v2 reader (the pqxdh contract §6).
        val sealed =
            ratchet.sealDmTagged(
                peerId,
                bundle.dhPublicKey(),
                ratchetPrekeyOf(peer),
                plaintext,
                aad,
                now,
                scheme,
                named = { shape(false).encode() },
            )
                ?: return false
        if (sealed.envelope.v == EncEnvelope.VERSION_DM_V3) metrics.onDmSealedV3()
        metrics.onCtlDmSealed(purpose)
        onId(id)
        originateSigned(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = sealed.sentAt,
                recipientId = peerId,
                payload =
                    WireCodec.encodePayload(
                        // Hash only, no mime — the ADR 035 rule applied to the avatar hint: a fetcher
                        // addresses the blob by hash, and the mime only told a carrier what class of image
                        // this control frame carries.
                        ChatContent(
                            enc = sealed.envelope,
                            attachmentHash = avatarHash,
                        ),
                    ),
            ),
        )
        return true
    }

    private suspend fun currentProfileEnvelope(): RelayEnvelope {
        val me = identity.nodeId()
        // The LWW key receivers order against. Persisted, so a relaunch is not mistaken for an edit.
        val version = settings.profileVersion.first()
        // …and separately, when we last published. Custody expiry is `sentAt + ttl`, so stamping the frame
        // with the *edit* time (as this did until ADR 022) made a profile older than the custody TTL dead on
        // arrival: it left custody, no late joiner could pull it, and the Internet plane — which seals what
        // custody holds — could not carry it at all. The id keys on the publish stamp too, so a re-publish is
        // a genuinely new custody row rather than a `store.has(id)` no-op in ForwardSync.onSeen.
        val publishedAt = settings.profilePublishedAt.first()
        // The current signed prekey rides every profile (v2 DM bootstrap) — its detached signature lets
        // receivers verify it against the bundle even stored apart from this frame.
        val spk = identity.currentPrekey(clock())
        // One snapshot for both board fields: the number and key of the board this profile names must agree — and only
        // while the plane is on, with the compact door claimed only while its DM switch is too (ADR 2026-10.x9fa).
        val lora = currentLora()
        val board = lora.board
        val content =
            ProfileContent(
                // Normalize/cap defensively: covers legacy values stored before the field gained a cap and
                // the rare process-death-before-the-blur-commit case, so peers never receive an oversized name.
                name = normalizeSingleLine(settings.displayName.first()).clampToUtf16(TextLimits.DISPLAY_NAME),
                status = normalizeSingleLine(settings.status.first()).clampToUtf16(TextLimits.STATUS),
                avatarHash = settings.ownAvatarHash.first(),
                pubKey = identity.publicKeyBundle(),
                deviceTag = identity.deviceTag(),
                protoVersion = Protocol.VERSION,
                capabilities = capabilitiesWith(lora.direct),
                prekey = PrekeyInfo(id = spk.id, pub = spk.pub, sig = spk.sig),
                version = version,
                openToChat = settings.openToChat.first(),
                // The bound board's node number, so a contact's phone can line a heard radio post up with us —
                // and, on a board that signs, the key that lets it verify the post is ours.
                loraNode = board?.node,
                loraKey = board?.key,
                // Exactly when the bits above carry CAP_PQ: the newest `pqkeys` version (the pqxdh contract §5).
                pqv = pqPublishedVersion(),
            )
        return RelayEnvelope(
            type = FrameType.PROFILE,
            id = FrameId.profileId(me, publishedAt),
            senderId = me,
            sentAt = publishedAt,
            payload = WireCodec.encodePayload(content),
        )
    }

    /**
     * Refresh the publish stamp when the current profile frame is old enough that custody would soon refuse
     * it ([PROFILE_REPUBLISH_MS], comfortably inside the custody TTL). Not gated on the Internet plane being
     * enabled: a profile that ages out of custody is equally invisible to a radio late joiner, which is the
     * bug this fixes — the plane only made it load-bearing. Bumps no [SettingsStore.profileVersion], so a
     * re-publish is not an edit and cannot advance any receiver's LWW watermark.
     */
    private suspend fun republishProfileIfStale() = republishProfile(force = false)

    /**
     * Republishes our profile as an edit — a version bump and a fresh stamp, [broadcastProfile]'s path — when the
     * capabilities it would carry differ from those the last one we signed carried, or none are recorded (the first start
     * of a build that records them). Capabilities change with the build or a plane's switch, never through an edit, and a
     * peer writes a stored profile's capabilities only from one no older than its presentation version (ADR 2026-11.264w):
     * at an equal version a custodied frame from before the change could take a bit such as [Protocol.CAP_LINK_PROOF]
     * back. A downgraded build republishes past the version it persisted, without the bit, which peers take as newer.
     */
    private suspend fun republishProfileIfCapabilitiesChanged() {
        val now = capabilitiesWith(currentLora().direct)
        if (settings.ownProfileCapabilities.first() == now) return
        Log.i(TAG, "profile capabilities changed to ${now.toString(HEX_RADIX)}: republishing")
        broadcastProfile()
    }

    /**
     * [republishProfileIfStale]'s body, with [force] for the one caller that knows the current stamp is
     * already useless: a commons that count-evicted our profile tombstones its bytes for the room's TTL, so
     * only a fresh stamp — a fresh frame id — can put us back in front of its members (§7.4).
     */
    private suspend fun republishProfile(force: Boolean) {
        val seeded =
            profileLock.withLock {
                if (!force && clock() - settings.profilePublishedAt.first() < PROFILE_REPUBLISH_MS) return@withLock false
                settings.setProfilePublishedAt(nextPublishStamp())
                // Seed the refreshed frame into custody rather than flooding it: it carries no new information,
                // so the custody digest divergence is enough to move it to neighbors on the next contact. The
                // previous stamp's frame lingers until its own TTL — same version, so a receiver re-applies it
                // idempotently.
                signOwnProfileLocked()
                true
            }
        if (seeded) scopeSync?.onCustodyChanged()
    }

    // --- Signed origination ---

    /**
     * Signs [env] and floods it to the mesh, capturing a carriable DM/group message in the forward store
     * so we re-offer it to neighbors that join later. The single origination choke; non-storable frames
     * are simply not carried.
     */
    private suspend fun originateSigned(env: RelayEnvelope) {
        // The targeted sibling inside: a sealed DM-form frame goes straight to its addressee over the
        // coordination plane, so it does not wait on an NDP that may not exist. Size-gated and no-op'd by the
        // transport when the peer isn't coordination-plane reachable; custody is still the reliable path.
        // Our own sends are the latency-sensitive case, so the Internet plane is nudged instead of waiting
        // for its tick. Relayed frames ride the next heal round — they are already in flight on the radios.
        originateWire(sign(env), env)
    }

    /** [originateSigned] for a wire already signed — the custodied profile, whose bytes must not be re-minted. */
    private suspend fun originateWire(
        wire: WireEnvelope,
        env: RelayEnvelope,
    ) {
        // Custody first, then the air (#141): a link that comes up between the two learns of the frame from one of
        // them — the flood reads the links as they are when it goes out, and the newcomer's digest exchange reads a
        // store that already holds the row. Flooding first left a link raised in that gap with neither until the
        // 60 s re-offer. A relayed frame keeps the same order (`InboundPipeline.onDeliver` custodies pre-flood).
        forwardSync.onSeen(wire, env, ForwardStore.ORIGIN_SELF)
        router.originate(wire, env.id)
        if (shouldFastFanout(env)) transport.fastFanout(wire)
        env.recipientId?.let { if (shouldFastSend(env)) transport.fastSend(wire, Peer(it)) }
        // No long-range fan-out: the signed copy never rides LoRa. Our own DMs, reactions and ✓✓ are offered there compact
        // by the sender of each (`offerLoraDirect`, ADR 2026-10.x9fa); every other DM-form ctl stays off it.
        scopeSync?.onCustodyChanged()
    }

    /**
     * Wraps [env] in a signed [WireEnvelope]: the canonical envelope bytes plus our raw Ed25519 signature
     * over exactly those bytes (so every relay reproduces them verbatim and the signature holds mesh-wide).
     */
    private fun sign(
        env: RelayEnvelope,
        relay: Boolean = true,
    ): WireEnvelope {
        val signed = WireCodec.encodeEnvelope(env)
        return WireEnvelope(relay = relay, sig = messageCrypto.signRaw(signed), signed = signed)
    }

    /**
     * The unsigned point-to-point form (ADR 059): an empty signature, like the blob request. Only ever a
     * `relay = false` v3 sealed tick — the ratchet AEAD, whose associated data binds id, sender, sentAt,
     * recipient and the header, is its authenticator, and the receiver's unsigned door admits exactly that
     * shape (`InboundPipeline.verifyInbound`). Anything flooded or custodied carries [sign]'s signature,
     * because a carrier can verify a signature and cannot open a session.
     */
    private fun unsigned(env: RelayEnvelope): WireEnvelope =
        WireEnvelope(relay = false, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))

    /**
     * Our profile as every plane must put it on air: the custodied row for the current publish stamp when
     * there is one, else a fresh signing that is custodied here and now. One id, one set of bytes
     * (ADR 2026-09.y5f3): the mesh-in-a-box lab caught a LoRa beacon signing `profile-me-<stamp>` while a
     * settings write was still landing, so the peer custodied the beacon's bytes and this device its seed's —
     * two blobs under one id at the spool, and a scope digest that could never converge. Taken under
     * [profileLock], so it can never overlap the edit that writes the stamp it reads.
     */
    private suspend fun ownProfile(): Pair<WireEnvelope, RelayEnvelope> = profileLock.withLock { signOwnProfileLocked() }

    /**
     * [ownProfile]'s body — the one place a profile frame is signed. Caller holds [profileLock]. [edited]: the caller
     * has just bumped the version and the stamp ([broadcastProfile]), so a change of capabilities is already an edit's.
     *
     * The current stamp's frame comes from custody when custody holds it, else from the frame kept in settings
     * ([SettingsStore.ownProfileFrame], #335), and is signed only when neither holds it. Custody's quotas evict our own
     * frames as they evict anyone's (ADR 006, 2026-10.7mqm), and a re-signing after an eviction read the settings as they
     * stand now: an edit still waiting for [watchProfileChanges], or a prekey the envelope reads, made a second set of
     * bytes under an id peers already hold (ADR 2026-09.y5f3). The kept frame is re-custodied byte for byte instead.
     */
    private suspend fun signOwnProfileLocked(edited: Boolean = false): Pair<WireEnvelope, RelayEnvelope> {
        var env = currentProfileEnvelope()
        forwardStore.frame(env.id, clock())?.let { held ->
            val wire = WireEnvelope(sig = held.sig, signed = held.signed)
            // The row is what every plane has been serving: keep it as the frame we published (a build's first start, or
            // a row whose bytes the kept frame does not match).
            keepOwnProfile(wire)
            return wire to held.envelope
        }
        keptOwnProfile(env.id)?.let { (wire, kept) ->
            // Evicted from our own custody, not edited: the same bytes go back, under the same quotas as any re-served
            // frame, and nothing is minted or sealed.
            forwardSync.onSeen(wire, kept, ForwardStore.ORIGIN_SELF)
            return wire to kept
        }
        val caps = WireCodec.decodePayload<ProfileContent>(env.payload)?.capabilities
        // Every fresh signing whose capabilities differ from the last one's is an edit, whoever asks for it first (ADR
        // 2026-11.264w): a link-up's push or the stale republish can outrun the start-time check, and a profile carrying a
        // new bit at the old version would let a pre-upgrade frame at that version take the bit back at a peer.
        if (!edited && caps != settings.ownProfileCapabilities.first()) {
            settings.setProfileVersion(maxOf(clock(), profileVersion() + 1))
            settings.setProfilePublishedAt(nextPublishStamp())
            env = currentProfileEnvelope()
        }
        val wire = sign(env)
        forwardSync.onSeen(wire, env, ForwardStore.ORIGIN_SELF)
        // What this signing carried, for the next comparison.
        caps?.let { settings.setOwnProfileCapabilities(it) }
        settings.setOwnProfileFrame(wire)
        return wire to env
    }

    /** The kept frame ([SettingsStore.ownProfileFrame]) when it is the one under [id], decoded, else null. */
    private suspend fun keptOwnProfile(id: String): Pair<WireEnvelope, RelayEnvelope>? {
        val kept = settings.ownProfileFrame.first() ?: return null
        val env = WireCodec.decodeEnvelope(kept.signed)?.takeIf { it.id == id } ?: return null
        return kept to env
    }

    /** Keeps [wire] as the frame we published, written only when its bytes differ: every settings write re-emits the watcher. */
    private suspend fun keepOwnProfile(wire: WireEnvelope) {
        val kept = settings.ownProfileFrame.first()
        if (kept != null && kept.sig.contentEquals(wire.sig) && kept.signed.contentEquals(wire.signed)) return
        settings.setOwnProfileFrame(wire)
    }

    /**
     * [MeshPostSink]: one post the bound board heard on its primary channel, delivered into the Meshtastic
     * room here and nowhere else — no frame, no signature, no custody, no fan-out. The pipeline owns the
     * delivery so the row is moderated, notified, counted and stored by the same code every other chat
     * delivery runs.
     */
    override suspend fun onPublicPostHeard(post: MeshPost) = pipeline.deliverMeshPost(post)

    /**
     * [MeshPostSink]: one post a bound MeshCore board heard on its Public channel, delivered into the MeshCore room — a
     * stranger's, always, with no frame, signature, custody or fan-out ([InboundPipeline.deliverMeshcorePost]).
     */
    override suspend fun onMeshcorePostHeard(post: MeshcorePost) = pipeline.deliverMeshcorePost(post)

    /**
     * A post a Knit user typed in the Meshtastic room — the only thing in Knit written for an audience outside
     * it, and the one send that never touches Knit's mesh: it goes to this phone's own board ([publicChannel])
     * and, once the board has queued it, into the local room as our own row. A refusal stores nothing, so the
     * composer keeps the draft and can say why.
     *
     * Moderated with `isRoom = true`, which [sendChat] would not do: it infers the scope from the addressing
     * shape, and this post is addressed to nobody. A public radio channel deserves the room moderator —
     * profanity as well as toxicity — at least as much as Nearby does. Once, here: the row is written directly
     * rather than through the inbound path, so nothing screens it a second time.
     *
     * The row is stamped [DeliveryPlane.LoRa] because that is the plane it left on. It never earns a ✓✓ —
     * nothing on the channel acks — so the bubble keeps the single "sent" tick, and the details screen can
     * name the plane.
     */
    override suspend fun sendPublicPost(
        conversationId: String,
        text: String,
        consented: MeshcoreHandle?,
        reply: PublicPostReply?,
    ): PublicPostOutcome {
        // Routed by the room, never by the bound board (security N13): each room posts through its own kind's sink, and the
        // MeshCore sink refuses unless a MeshCore board is the bound one, so neither room's consent ever posts through the
        // other's board.
        if (!Conversations.isBridgedRoom(conversationId)) return PublicPostOutcome.Refused(PublicPostRefusal.NO_BOARD)
        if (isTextFlagged(text, "outgoing", isRoom = true)) return PublicPostOutcome.Blocked
        var tag: String? = null
        val rowId =
            if (conversationId == Conversations.MESHTASTIC) {
                publicChannel(text)?.let { return PublicPostOutcome.Refused(it) }
                FrameId.new()
            } else {
                // MeshCore (ADR 2026-11.gsqu's Stage 6 amendment): the row takes the id the post's receivers key it on —
                // the stamp fixed at enqueue and the board name's own bytes, `": "` and the text (ADR 2026-11.f4d3: the name
                // read at enqueue, never a `String` round trip) — so an echo of it, re-aired after the board's seen ring forgot
                // it, lands here and dedups ([InboundPipeline.deliverMeshcorePost]), never by name. Refused unless [consented]
                // is the board's name now.
                when (val answer = meshcorePublicChannel(text, consented)) {
                    is PublicChannelAnswer.Refused -> return PublicPostOutcome.Refused(answer.reason)

                    // The tag a MeshCore One reaction to this post will name it by (ADR 2026-11.gsqu's 2026-11-21
                    // amendment), computed by the plane over the text and stamp it queued.
                    is PublicChannelAnswer.Queued -> answer.rowId.also { tag = answer.tag }
                }
            }
        // A MeshCore reply (ADR 2026-11.gsqu's 2026-12-05 amendment) aired its prefix with the words; our row keeps the words
        // and the quote, so it draws its card as a Knit reply does. The row id and the tag stay the aired text's.
        val quoted = reply?.takeIf { conversationId == Conversations.MESHCORE_PUBLIC && text.startsWith(it.prefix) }
        messages.save(
            MessageEntity(
                id = rowId,
                senderId = identity.nodeId(),
                conversationId = conversationId,
                body = quoted?.let { text.removePrefix(it.prefix) } ?: text,
                sentAt = clock(),
                received = false,
                receivedVia = DeliveryPlane.LoRa.code,
                meshcoreTag = tag,
            ).withReply(quoted?.ref),
        )
        // An end that outran this save (the pacer can give a post up at the write before the row lands) marks it now.
        synchronized(endsAheadOfRow) { endsAheadOfRow.remove(rowId) }?.let { neverSent ->
            messages.markPublicPostEnded(rowId, identity.nodeId(), neverSent)
        }
        return PublicPostOutcome.Queued
    }

    /**
     * [MeshController.sendMeshcoreReaction] (ADR 2026-11.gsqu's 2026-11-21 amendment, under the design passes' lora and
     * security findings). The target is read off its row, never the caller's addressing: a MeshCore room post carrying a
     * reaction tag, not hidden by the moderator, with a name its token can carry — ours (the board's name the consent was
     * given under) on our own post, the claimed name on a heard one. Toggling the emoji already chosen is a local tombstone
     * and airs nothing (nothing on the air retracts). Otherwise the reaction is applied, then queued through the room's own
     * door ([meshcorePublicChannel]) as a room post, which shares the post's consent, name check and per-phone floor; a
     * refusal puts back what the reactor showed before. Never a Knit frame: a bridged room's row id is derivable from the
     * air, and a flood naming one would tell every Knit node what we reacted to. No message row is written; an end for it
     * is read by [markPublicPostEnded] against [queuedReactions].
     */
    override suspend fun sendMeshcoreReaction(
        messageId: String,
        emoji: String,
        consented: MeshcoreHandle?,
    ): MeshcoreReactionOutcome {
        if (!MeshcoreReactions.isReactionEmoji(emoji)) return MeshcoreReactionOutcome.Unaddressable
        val me = identity.nodeId()
        val row = meshcoreReactionTarget(messageId) ?: return MeshcoreReactionOutcome.Unaddressable
        val prior = reactions.currentEmoji(messageId, me)
        if (prior == emoji) {
            reactions.apply(ReactionEntity(messageId, me, null, clock()))
            return MeshcoreReactionOutcome.RemovedHere
        }
        val name = if (row.writtenBy(me)) consented?.text else row.originName
        val tag = row.meshcoreTag ?: return MeshcoreReactionOutcome.Unaddressable
        val text = MeshcoreReactions.format(name, emoji, tag) ?: return MeshcoreReactionOutcome.Unaddressable
        // Screened as a room post is on the way out (ADR 2026-10.9rh6): the token carries a stranger's chosen name under ours.
        if (isTextFlagged(text, "outgoing", isRoom = true)) return MeshcoreReactionOutcome.Blocked
        val at = clock()
        reactions.apply(ReactionEntity(messageId, me, emoji, at))
        return when (val answer = meshcorePublicChannel(text, consented)) {
            is PublicChannelAnswer.Refused -> {
                restoreReaction(messageId, me, prior, emoji, at)
                MeshcoreReactionOutcome.Refused(answer.reason)
            }

            is PublicChannelAnswer.Queued -> {
                recordQueuedReaction(answer.rowId, QueuedReaction(messageId, prior, emoji, at))
                MeshcoreReactionOutcome.Queued
            }
        }
    }

    /** The MeshCore room post [messageId] names, an ordinary one the moderator didn't flag, or null. */
    private suspend fun meshcoreReactionTarget(messageId: String): MessageEntity? =
        messages.find(messageId)?.takeIf {
            it.conversationId == Conversations.MESHCORE_PUBLIC &&
                it.kind == MessageEntity.KIND_NORMAL &&
                it.moderation == MessageEntity.MODERATION_NONE
        }

    /**
     * Records [reaction], queued under [rowId]: its exact echo, re-aired after the board's seen ring forgot it, is ours
     * whatever the board is named by then (lora and security review), and an end for it puts back what it replaced. An end
     * that outran this record waits in [endsAheadOfRow], as a post's does, and is taken here.
     */
    private suspend fun recordQueuedReaction(
        rowId: String,
        reaction: QueuedReaction,
    ) {
        pipeline.noteOwnMeshcoreReaction(rowId)
        // One lock with [markPublicPostEnded]'s lookup (queuedReactions, then endsAheadOfRow, never the other order): an
        // end is either already held here, or finds the record.
        val endedFirst =
            synchronized(queuedReactions) {
                synchronized(endsAheadOfRow) { endsAheadOfRow.remove(rowId) }.also { held ->
                    if (held == null) {
                        queuedReactions[rowId] = reaction
                        while (queuedReactions.size > QUEUED_REACTIONS_MAX) queuedReactions.remove(queuedReactions.keys.first())
                    }
                }
            }
        if (endedFirst == true) restoreReaction(reaction.messageId, identity.nodeId(), reaction.prior, reaction.sent, reaction.at)
    }

    /** Puts back [prior] as our reaction on [messageId] if what we show there is still [sent], the one written at [at]. */
    private suspend fun restoreReaction(
        messageId: String,
        me: String,
        prior: String?,
        sent: String,
        at: Long,
    ) {
        if (reactions.currentEmoji(messageId, me) != sent) return
        reactions.apply(ReactionEntity(messageId, me, prior, maxOf(clock(), at + 1)))
    }

    /** A MeshCore reaction the board queued, by the key its post would be ended under: what to put back if it never airs. */
    private class QueuedReaction(
        val messageId: String,
        val prior: String?,
        val sent: String,
        val at: Long,
    )

    /**
     * Our queued MeshCore reactions by the row id their post's key maps to ([PublicPostEnd.rowId]), bounded
     * ([QUEUED_REACTIONS_MAX], oldest out): an end found here is a reaction's, never a post's, and never waits in
     * [endsAheadOfRow].
     */
    private val queuedReactions = LinkedHashMap<String, QueuedReaction>()

    /**
     * Ends [markPublicPostEnded] found no row for yet, by row id: the post was queued and given up before
     * [sendPublicPost] saved its row, which then marks it. Bounded ([ENDS_AHEAD_MAX], oldest out); one a deleted row left
     * waits there until pushed out, and marks nothing.
     */
    private val endsAheadOfRow = LinkedHashMap<String, Boolean>()

    /**
     * A MeshCore room post the board queued and then gave up without airing ([meshcorePostsEnded], ADR 2026-11.gsqu's Stage
     * 6 amendment): its own row stops reading as sent. A post that waited past its freshness ([PublicPostEnd.neverSent]) is
     * marked never sent; one given up at the write — refused, or its answer never came, so it may have aired — is marked
     * unconfirmed, and nothing ever resends it. One statement per mark, our own row in that room only; a row the user or
     * the sweep deleted meanwhile stays gone. An end that never reaches here (a restart, a shed queue) leaves the row
     * reading sent, as a Meshtastic room post's always does.
     */
    internal suspend fun markPublicPostEnded(end: PublicPostEnd) {
        // A reaction's post has no row: one that never aired puts back what we showed before; one that may have aired
        // stays (ADR 2026-11.gsqu's 2026-11-21 amendment). Looked up and, failing that, held under the one lock
        // [recordQueuedReaction] records under, so an end racing its reaction's record is never missed by both.
        // Held before the mark and dropped once it lands: a save between the two then finds it held, or its row is there
        // for the mark — either way one of the two marks it (a second mark changes nothing).
        val reaction =
            synchronized(queuedReactions) {
                queuedReactions.remove(end.rowId) ?: run {
                    synchronized(endsAheadOfRow) {
                        endsAheadOfRow[end.rowId] = end.neverSent
                        while (endsAheadOfRow.size > ENDS_AHEAD_MAX) endsAheadOfRow.remove(endsAheadOfRow.keys.first())
                    }
                    null
                }
            }
        if (reaction != null) {
            if (end.neverSent) restoreReaction(reaction.messageId, identity.nodeId(), reaction.prior, reaction.sent, reaction.at)
            return
        }
        if (messages.markPublicPostEnded(end.rowId, identity.nodeId(), end.neverSent)) {
            synchronized(endsAheadOfRow) { endsAheadOfRow.remove(end.rowId) }
        }
    }

    /**
     * The LoRa planes' session watches, launched ahead of the transport's start: the compact DM's pair index (where the
     * build seals one), and [meshcorePostsEnded], each end marking its row ([markPublicPostEnded]) — no MeshCore room post
     * can end before anyone listens, since the flow keeps no replay.
     */
    private fun watchLoraPlanes(session: CoroutineScope) {
        loraSeal?.let { watchLoraPairs(session, it) }
        session.launch {
            meshcorePostsEnded.collect { end ->
                runRound({ Log.w(TAG, "public post end not marked: ${it.javaClass.simpleName}") }) { markPublicPostEnded(end) }
            }
        }
    }

    /**
     * A post in a commons (docs/SPOOL_PROTOCOL.md §7.4). Not moderated on the way out — a commons lives on a
     * private spool, so like a DM or a group its members screen what arrives (ADR 2026-10.9rh6). Signed like every frame,
     * stored as the message row plus the exact signed bytes the plane re-seals on every heal round — and then
     * **not** originated: no radio flood, no custody, no fan-out. The spool that runs the room is its only
     * carrier, and the plane is woken to push it now. Cleartext inside the room's seal, like a Nearby post
     * on the air: every member holds the room key, so there is nobody to seal for.
     */
    @Suppress("LongMethod") // the post's own row and its signed frame, built side by side from one attachment
    override suspend fun sendCommons(
        conversationId: String,
        text: String,
        mentions: List<Mention>,
        replyTo: ReplyRef?,
        attachment: AttachmentStore.Ingested?,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
        frameId: String?,
        album: Album?,
    ): Boolean {
        val room = commons?.find(conversationId) ?: return false
        val place = pictureAlbum(album, attachment)
        val langs = declared.normalized()
        val spans = StyleSpans.normalize(text, styles)
        val me = identity.nodeId()
        val id = mintedOrNew(frameId)
        val sentAt = clock()
        // Sealed to its own key as a group's attachment is, the key riding cleartext inside the room's seal: the
        // blob's address is then the ciphertext's, which nobody outside the room can compute or ask the radios for.
        val sealedAttachment = attachment?.let { sealAttachment(it, requireKey = true) ?: return false }
        // Declared by the sealed path's rule: only a large one says its size, a named file by the lower bar.
        val size =
            attachment
                ?.takeIf { BluetoothFetchGate.declaresSize(it.sizeBytes.toLong(), named = it.name != null) }
                ?.sizeBytes
                ?.toLong()
        // Cleartext inside the room's seal, signed with the post (ADR 2026-11.sv25); absent unless it is a picture's.
        val commonsThumb = admittedThumb(attachment?.thumb, sealedAttachment?.hash, attachment?.mime)
        val env =
            RelayEnvelope(
                type = FrameType.COMMONS,
                id = id,
                senderId = me,
                sentAt = sentAt,
                payload =
                    WireCodec.encodePayload(
                        CommonsPost(
                            scope = ScopeCrypto.commonsScopeId(room.secret),
                            chat =
                                ChatContent(
                                    body = text,
                                    mentions = mentions,
                                    attachmentHash = sealedAttachment?.hash,
                                    attachmentMime = attachment?.mime,
                                    replyTo = replyTo,
                                    attachmentSize = size,
                                    video = attachment?.video,
                                    attachmentName = attachment?.name,
                                    attachmentKey = sealedAttachment?.key,
                                    styles = spans,
                                    lang = langs.langIndex,
                                    reads = langs.readsIndex,
                                    thumb = commonsThumb,
                                    al = place?.toWire(),
                                ),
                        ),
                    ),
            )
        val wire = sign(env)
        commons.post(
            MessageEntity(
                id = id,
                senderId = me,
                conversationId = conversationId,
                body = text,
                sentAt = sentAt,
                received = false,
                receivedVia = DeliveryPlane.Internet.code,
                mentions = MentionStore.encode(mentions),
                attachmentHash = sealedAttachment?.hash,
                attachmentMime = attachment?.mime,
                attachmentKey = sealedAttachment?.key,
                // Derived at ingest; a member derives the same pair from the bytes when they land (onObtained).
                voiceDurationMs = attachment?.voice?.durationMs,
                voicePeaks = attachment?.voice?.peaks,
                attachmentName = attachment?.name,
                attachmentSize = size,
                attachmentAnimated = attachment?.animated == true,
                attachmentSticker = attachment?.sticker == true,
                // What a later forward or repeat of this file finds it by (ADR 2026-10.mptm), as the sealed path keeps.
                attachmentPlainHash = attachment?.hash?.takeIf { sealedAttachment?.key != null },
                attachmentSourceHash = attachment?.sourceHash,
                styles = StyleStore.encode(spans),
                bodyLang = langs.lang,
                authorReads = langs.reads,
                // Local only, never framed: the frame reads the declared pair alone (ADR 2026-10.t2h6).
                draftTranslatedFrom = draftTranslatedFrom,
            ).withReply(replyTo)
                .withVideo(attachment?.video)
                .withAlbum(place),
            sig = wire.sig,
            signed = wire.signed,
        )
        // After the row, as a member's is (ADR 2026-11.sv25).
        keepOwnThumb(me, id, commonsThumb, PreviewThumbs.Partition.PUBLIC)
        scopeSync?.onCustodyChanged()
        return true
    }

    /**
     * A reaction in a commons (C-7.4-13): the toggle [sendReaction] makes, stored optimistically, then posted into the
     * room as a signed `commons` frame every member reads — never the sealed DM or group form (the room has no
     * session to seal for) and never the cleartext flood (a private room's message named on the air). Our earlier
     * reaction to the same post leaves the outbox in the same write ([CommonsStore.postReaction]).
     */
    override suspend fun sendCommonsReaction(
        conversationId: String,
        messageId: String,
        emoji: String,
    ): Boolean {
        if (!isValidReactionEmoji(emoji)) {
            Log.w(TAG, "commons reaction refused: ${emoji.length} units on $messageId")
            return false
        }
        val room = commons?.find(conversationId) ?: return false
        val me = identity.nodeId()
        val next = if (reactions.currentEmoji(messageId, me) == emoji) null else emoji
        val id = FrameId.new()
        val now = clock()
        val env =
            RelayEnvelope(
                type = FrameType.COMMONS,
                id = id,
                senderId = me,
                sentAt = now,
                payload =
                    WireCodec.encodePayload(
                        CommonsPost(scope = ScopeCrypto.commonsScopeId(room.secret), reaction = ReactionContent(messageId, next)),
                    ),
            )
        val wire = sign(env)
        reactions.apply(ReactionEntity(messageId, me, next, now))
        commons.postReaction(conversationId, messageId, id, now, wire.sig, wire.signed)
        scopeSync?.onCustodyChanged()
        return true
    }

    /**
     * The LoRa plane's board map (ADR 2026-10.x9fa): every pinned peer whose profile names a board, by node id, with the
     * board as [BoardAddr], whether that pinned profile carries [Protocol.CAP_LORA_DIRECT] (without it their board would
     * ack a packet their app throws away) and the profile version a refusal is told apart by, ranked by [boardHolders].
     * Late-bound into the transport by `di/MeshModule`, which collects it only while a board is configured.
     */
    internal fun loraBoardMap(): LoraBoardMap =
        flow {
            val me = identity.nodeId()
            emitAll(
                combine(
                    peers.observePeers(),
                    settings.acceptedConversations,
                    messages.observeConversationsIAuthoredIn(me),
                    settings.loraBoard,
                ) { all, accepted, authored, ownBoard ->
                    boardHolders(all, me, accepted + authored, ownBoard?.node)
                },
            )
        }.distinctUntilChanged()

    /**
     * [loraBoardMap]'s rule over one snapshot. A board two profiles claim goes to a **contact** first — verified, an
     * accepted conversation, or a DM we wrote in — and only within a rank to the newer claim (`PeerDao.findByLoraNode`'s
     * rule): a stranger's newer profile naming a contact's board must not take that contact's LoRa leg (ADR 2026-10.x9fa).
     * The winner carries whether it was contested by a rival whose own key binds the board, its rank and its `loraKey`:
     * our board is taught a key only for an uncontested contact's board (ADR 2026-10.aajj).
     * Our own board is nobody's, whoever's stale claim still names it after it changed hands, and so is ourselves, a
     * peer with no pinned key, and a number no board can have. Ties go to the larger node id, so every emission agrees.
     */
    private fun boardHolders(
        all: List<PeerEntity>,
        me: String,
        known: Set<String>,
        ownBoard: Long?,
    ): Map<String, LoraBoardHolder> =
        all
            .filter { peer ->
                val node = peer.loraNode
                peer.nodeId != me && peer.pubKey != null && node != null && isBoardNumber(node) && node != ownBoard
            }.groupBy { it.loraNode }
            .values
            .map { claims ->
                val winner = claims.maxWith(compareBy({ it.verified || it.nodeId in known }, { it.updatedAt }, { it.nodeId }))
                // A rival contests the board only if its own key binds to it (CRC32 of the key is the node, ADR
                // 2026-10.aajj): a bare claim to a number anybody can type cannot block our board being taught a key.
                winner to claims.any { it !== winner && bindsBoard(it) }
            }.associate { (peer, contested) ->
                peer.nodeId to
                    LoraBoardHolder(
                        addr = BoardAddr(checkNotNull(peer.loraNode).toUInt()),
                        direct = (peer.capabilities ?: 0L) and Protocol.CAP_LORA_DIRECT != 0L,
                        profileVersion = peer.updatedAt,
                        // What an `add_contact` for their board is judged on (ADR 2026-10.aajj): the key their profile
                        // binds to it, their rank, and whether another pinned profile names the same board.
                        loraKey = peer.loraKey,
                        contact = peer.verified || peer.nodeId in known,
                        contested = contested,
                    )
            }

    /**
     * The MeshCore board map (ADR 2026-11.gsqu, Stage 4): the direct contacts whose latest sealed profile claims a MeshCore
     * board, by node id, ranked, with each row's latest profile version and whether the claim is contested —
     * [MeshcoreBoardMap]'s rule over the peers, [DirectContacts]' set (which leaves out commons posters' automatic accepts,
     * the blocked, the tag-blocked and us), the accepted conversations less those marks (for the rank) and our own bound
     * board, judged at [clock]. The input Stage 5 teaches our board from; nothing collects it yet. Empty in a manager wired
     * with no contact set. Its entries never reach a log line.
     */
    internal fun meshcoreBoardMap(): Flow<Map<String, MeshcoreBoardHolder>> =
        flow {
            val me = identity.nodeId()
            emitAll(
                combine(
                    peers.observePeers(),
                    directContacts?.observe() ?: flowOf(emptySet()),
                    settings.acceptedConversations,
                    settings.commonsAccepts,
                    meshcoreClaims?.boardKey ?: flowOf(null),
                ) { all, direct, accepted, commonsMarks, ownKey ->
                    MeshcoreBoardMap.of(all, me, direct, accepted - commonsMarks, ownKey, clock())
                },
            )
        }.distinctUntilChanged()

    /** Whether [peer]'s profile key binds its `loraNode`: the CRC32 of the 32-byte key is the number, as on 2.8. */
    private fun bindsBoard(peer: PeerEntity): Boolean {
        val key = peer.loraKey?.let(LoraContactPolicy::profileKey) ?: return false
        return LoraContactPolicy.crc32(key).toLong() == peer.loraNode
    }

    /** A node number a board can hold: not 0 (unset) and not the broadcast address, inside a `u32`. */
    private fun isBoardNumber(node: Long): Boolean = node in 1L until BROADCAST_NODE

    /**
     * Our own DMs still without their ✓✓, as the compact plaintext the LoRa plane re-airs (ADR 2026-10.x9fa) — after a
     * hearing and on the re-probe. Off `unackedDmsTo` and [MessageEntity.sealedContent], the one builder every seal
     * reads, with no inline acks (they rode the first copy, and a ✓✓ we owe now is the coalescer's). Only rows inside
     * [LORA_DIRECT_SEND_WINDOW_MS] (Crypto 6) — a resend the far phone would refuse as stale after its board acked it is
     * air for nothing — and only those whose compact form fits one packet at the MTU floor: a longer DM never rode
     * compact, and asking again with it would only count it too long again. Each call asks the database afresh: the
     * plane re-asks [LoraDirectSource.isUnacked] at send, never behind a timer. [DirectDm.boardTook] is read off
     * [loraReached] (every destination ack, a resend's included), and `untakenOnly` drops those rows before the limit.
     * In memory: after a restart every DM reads untaken, so the first catch-up per peer can re-air up to
     * `RESEND_LIMIT` DMs a board took before the restart; their new acks then mark them and stop it.
     */
    internal fun loraDirectSource(): LoraDirectSource =
        object : LoraDirectSource {
            // The asking plane's own budget, filtered before the limit (ADR 2026-11.gsqu, Stage 1a.4; required since Stage
            // 5c-1): a DM too long for this board must not take the place of one that fits.
            override suspend fun unackedTo(
                peerId: String,
                limit: Int,
                untakenOnly: Boolean,
                maxBytes: Int,
            ): List<DirectDm> {
                if (peerId in settings.blockedNodeIds.first()) return emptyList()
                val since = clock() - LORA_DIRECT_SEND_WINDOW_MS
                val tookBoard = loraReached.value
                return messages
                    .unackedDmsTo(peerId, identity.nodeId(), since = since)
                    .asSequence()
                    .filter { it.sentAt > since && !(untakenOnly && it.id in tookBoard) }
                    .sortedByDescending { it.sentAt }
                    .mapNotNull { row ->
                        compactCopyOf(row.sealedContent(previewThumbs.get(row.senderId, row.id)), maxBytes)
                            ?.plaintext
                            ?.takeIf { it.size <= maxBytes }
                            ?.let { DirectDm(row.id, row.sentAt, it, boardTook = row.id in tookBoard) }
                    }.take(limit)
                    .toList()
            }

            override suspend fun isUnacked(frameId: String): Boolean {
                val row = messages.find(frameId) ?: return false
                return row.senderId == identity.nodeId() &&
                    row.recipientId != null &&
                    !row.received &&
                    !row.pendingKey &&
                    row.sentAt > clock() - LORA_DIRECT_SEND_WINDOW_MS
            }
        }

    /** A compact LoRa DM our board took and the seal opened (`LoraDirectInbox`, ADR 2026-10.x9fa): the pipeline delivers it. */
    internal suspend fun deliverLoraDirect(opened: OpenedDirect) = pipeline.deliverLoraDirect(opened)

    /**
     * Offers the compact copy of something we just sealed for [recipientId] to the LoRa plane (ADR 2026-10.x9fa) — beside
     * the signed copy, which custody, the spool and the links carry as ever, and never instead of it. [content] is what
     * the signed copy sealed, under its id and stamp. Only toward a pinned profile carrying [Protocol.CAP_LORA_DIRECT],
     * and only inside [LORA_DIRECT_SEND_WINDOW_MS]; whether a packet goes on the air is then the plane's own gates (the
     * board map, the covers, its reach marks, one packet). A content the compact layout cannot hold canonically has no
     * compact copy at all. [loraHeld] are the inline acks the coalescer gave [content] to carry: shed to fit the sink's
     * budget, they are given back to it — to its ride-only hold for the ones in [loraRiding], which came from there.
     */
    private suspend fun offerLoraDirect(
        recipientId: String,
        frameId: String,
        sentAt: Long,
        content: MessageContent,
        kind: DirectKind,
        loraHeld: List<String> = emptyList(),
        loraRiding: List<String> = emptyList(),
    ): Boolean {
        val sink = loraDirectSink(recipientId) ?: return false
        return offerLoraDirect(sink, sink.budgetFor(recipientId), recipientId, frameId, sentAt, content, kind, loraHeld, loraRiding)
    }

    /**
     * [offerLoraDirect] to the [sink] resolved once for the whole offer, sized by its [budget] (ADR 2026-11.gsqu, Stage
     * 1a.4): the copy, its shed and the offer all read one board's numbers, so nothing sized for one board goes to
     * another.
     */
    @Suppress("LongParameterList")
    private suspend fun offerLoraDirect(
        sink: LoraDirectSink,
        budget: LoraDirectBudget,
        recipientId: String,
        frameId: String,
        sentAt: Long,
        content: MessageContent,
        kind: DirectKind,
        loraHeld: List<String>,
        loraRiding: List<String> = emptyList(),
    ): Boolean {
        if (clock() - sentAt >= LORA_DIRECT_SEND_WINDOW_MS) return false
        val peer = peers.find(recipientId) ?: return false
        if (!LoraDoorClaim.claims(sink.boardKind, peer)) return false
        val copy = compactCopyOf(content, budget.plaintextBytes, loraHeld) ?: return false
        // A peer pinned a moment ago is in the seal's index before the peer table's flow comes round.
        peer.pubKey?.let { PublicKeyBundle.decode(it) }?.let { loraSeal?.learn(recipientId, it.dhPublicKey()) }
        sink.offer(recipientId, frameId, sentAt, copy.plaintext, kind)
        // The ✓✓s the shed copy cannot carry go back to the hold, so a standalone compact tick takes them to a peer who
        // hears only the board; the signed copy carried them too, and a receipt is idempotent. Their flush also re-seals one
        // signed CTL_RECEIPT, since DmReAckLedger does not record inline acks on purpose: bounded at one per shed DM (the
        // ledger then records that tick, ADR 2026-10.8hn6) and idempotent (ADR 018). Never mark them carried in the ledger.
        // One the ride-only hold lent goes back there, never to the timed hold: its compact tick already failed to land,
        // and a flush would re-seal its signed receipt for a tick the plane would hold again (ADR 2026-10.x9fa's
        // 2026-11-19 amendment).
        if (copy.giveBack.isNotEmpty()) {
            val (riders, held) = copy.giveBack.partition { it in loraRiding }
            if (held.isNotEmpty()) dmAcks.giveBack(recipientId, held)
            dmAcks.giveBackRiding(recipientId, riders)
        }
        return true
    }

    /**
     * The compact copies of a sealed ✓✓ covering [ids] (Crypto 5): one-packet ticks of at most [LORA_DIRECT_TICK_ACKS]
     * ids each, the first under the signed tick's own id ([firstId]) and the rest under fresh ones, all stamped
     * [sentAt]. A receipt keeps no `lora_direct_seen` mark on the far side, so a fresh id costs nothing there.
     *
     * The ✓✓ waiting in [DmAckCoalescer]'s ride-only hold for [authorId] fill the room these packets have anyway, after
     * [ids] and never into a packet of their own (ADR 2026-10.x9fa's 2026-11-19 amendment, the 2026-11-20 field trial): a
     * tick going to them is the cheapest ride there is. They are answered already ([DmReAckLedger]), so they ride the
     * compact ticks alone. One that rides a tick that does not land is held again through [loraTicks]; one whose chunk was
     * never offered goes back with the age it had.
     */
    private suspend fun offerLoraTicks(
        authorId: String,
        firstId: String,
        sentAt: Long,
        ids: List<String>,
    ) {
        // One sink and one budget for every chunk (ADR 2026-11.gsqu, Stage 1a.4): the ticks are cut to that board's count.
        val sink = loraDirectSink(authorId) ?: return
        val budget = sink.budgetFor(authorId)
        val perTick = budget.tickAcks.coerceAtLeast(1)
        val base = ids.distinct()
        if (base.isEmpty()) return
        val room = (base.size + perTick - 1) / perTick * perTick - base.size
        val riders = dmAcks.takeRiding(authorId, room).filterNot { it in base }
        val all = base + riders
        // The read marks among them (ADR 2026-11.z6jw), told or not; null toward an author who reads no mask. Each chunk
        // carries its own mask over its own list as built, as wide as with none of it read: never a packet of its own, never
        // a told read, and the same chunks and bytes as a flush with no read.
        val read = readSync.readSet(peers.find(authorId)?.capabilities, all)
        var rode = 0
        all.chunked(perTick).forEachIndexed { i, chunk ->
            val rm = read?.let { ReadMask.encode(chunk, it) }
            val content = receiptContent(chunk, rm)
            // Counted only for a chunk with a read in it: past four ids a mask is never 0 (its width bit), read or not.
            if (read != null && chunk.any { it in read }) metrics.onReadsLoraOffered()
            val id = if (i == 0) firstId else FrameId.new()
            // Recorded before the offer: a tick the plane holds at once is reported from inside it (onLoraDirectUndelivered).
            loraTicks.record(id, authorId, chunk, clock())
            val itsRiders = chunk.filter { it in riders }
            if (offerLoraDirect(sink, budget, authorId, id, sentAt, content, DirectKind.RECEIPT, loraHeld = emptyList())) {
                // A tick held at the offer (the author's board marked unreachable) is reported from inside it and its
                // riders are held again: they did not go, so they are not counted as released (lora-reviewer).
                if (!loraTicks.wasUndelivered(id)) rode += itsRiders.size
            } else {
                loraTicks.take(id, clock())
                dmAcks.giveBackRiding(authorId, itsRiders)
            }
        }
        if (rode > 0) metrics.onReceiptsRideReleased(rode)
    }

    /**
     * `InboundPipeline.sealDmReceipt`'s compact copy, for a DM that came over the board with no coalescer holding it: the
     * signed tick's own id alone, its read bit read again for its own one-id list (never the signed copy's mask).
     */
    private suspend fun offerLoraReceipt(
        authorId: String,
        frameId: String,
        sentAt: Long,
        content: MessageContent,
    ) = offerLoraTicks(authorId, frameId, sentAt, listOfNotNull(content.ack) + content.acks.orEmpty())

    /**
     * Keeps [seal]'s pair index on the peer table (ADR 2026-10.x9fa): every pinned peer's identity key, ourselves never,
     * re-derived only for a key that changed. Only while the LoRa plane is switched on: off, the index is emptied and no
     * pair is derived, since nothing can arrive compact without a board. Guarded like every session collector: a pass
     * that throws is logged and the next emission tries again.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watchLoraPairs(
        session: CoroutineScope,
        seal: LoraDirectSeal,
    ) {
        session.launch {
            val me = identity.nodeId()
            settings.loraEnabled
                .distinctUntilChanged()
                .flatMapLatest { on ->
                    if (!on) {
                        flowOf(emptyMap())
                    } else {
                        peers.observePeers().map { all ->
                            all.filter { it.nodeId != me }.mapNotNull { p -> p.pubKey?.let { p.nodeId to it } }.toMap()
                        }
                    }
                }.distinctUntilChanged()
                .collect { pinned ->
                    runRound(onFailure = { Log.w(TAG, "lora pair index failed: ${it.javaClass.simpleName}") }) {
                        seal.rebuild(
                            me,
                            pinned
                                .mapNotNull { (id, bundle) ->
                                    PublicKeyBundle.decode(bundle)?.let { id to it.dhPublicKey() }
                                }.toMap(),
                        )
                    }
                }
        }
    }

    /**
     * Whether [text] is non-blank and the on-device moderator flags it as abusive. Not gated by the
     * content-filtering setting, which only governs receive-side hiding. Drives both block-on-send in the
     * two public rooms (Nearby in [sendChat], Meshtastic in [sendPublicPost]; never a DM, group or commons,
     * ADR 2026-10.9rh6) and the stored flag on every inbound message (in [deliverChat]); a flagged inbound
     * message is still stored and merely collapsed
     * in the UI (collapse itself gated at display time by the setting, see [ChatViewModel]), so a false
     * positive never silently drops content. [isRoom] selects the moderation scope: the Nearby
     * broadcast room gets slurs + profanity + toxicity, while DMs and groups get slurs + toxicity (see
     * [ScopedTextModerator]). [direction] (`"outgoing"`/`"incoming"`) only labels the debug log; the
     * verdict score/category/decision is logged under [TEXT_MODERATION_TAG], mirroring the image
     * screen's `ImageModeration` logging — the body itself is never logged (only its length).
     */
    private suspend fun isTextFlagged(
        text: String,
        direction: String,
        isRoom: Boolean,
    ): Boolean {
        // A shared position rides the body as a `geo:` token (location/GeoUri), and it is taken out before
        // either moderator sees the words: the room's lexical pass maps leet digits to letters and splits on
        // the rest, so a run of coordinates can spell a blocked word by accident, and the ML pass was never
        // shown one. Here and nowhere else, since every send path and the inbound classify come through.
        val words = GeoUri.strip(text)
        if (words.isBlank()) return false
        val verdict = textModeration.classify(words, isRoom)
        Log.d(
            TEXT_MODERATION_TAG,
            "$direction text score=${verdict.score} category=${verdict.category} " +
                "label=${verdict.label} flagged=${verdict.flagged} len=${words.length}",
        )
        return verdict.flagged
    }

    /**
     * Retransmits DMs to [recipientId] that were composed before their key was known (saved pendingKey
     * by [sendChat]). Now that [handleProfile] has pinned the key, each is re-sealed and flooded (and
     * captured for carry via [originate]); a still-unresolvable recipient, or one in `blockedNodeIds`, is left pending.
     * Run too when the user's act brings the recipient into the keep set ([sendWhatWaitedOnConsent], revision 173): a
     * DM left pending goes then, not at its next keys.
     */
    internal suspend fun flushPendingFor(recipientId: String) =
        pendingFlush[Math.floorMod(recipientId.hashCode(), PENDING_FLUSH_STRIPES)].withLock {
            if (recipientId in settings.blockedNodeIds.first()) return@withLock
            val me = identity.nodeId()
            messages.pendingForRecipient(recipientId).forEach { row ->
                // This DM never flew, and custody takes these fresh bytes. Its compact copy goes too (ADR 2026-10.x9fa), unless
                // it waited past the window the far phone takes one in.
                val copy = resealAndFlood(row, recipientId, me, firstFlight = true)
                if (copy != null) {
                    messages.clearPending(row.id)
                    // The signed copy's stamp, which the compact copy shares (the session-set contract §8, revision 147).
                    val stamp = copy.frame.envelope.sentAt
                    offerLoraDirect(recipientId, row.id, stamp, row.sealedContent(previewThumbs.get(me, row.id)), DirectKind.MESSAGE)
                }
            }
            // An edit whose seal found no key (ADR 2026-12.awwd) goes now, under its own id and stamp, its compact copy too: a DM
            // to this peer, and a group message in a group this peer is in. Persisted ([MessageEntity.editSent]), so a restart
            // between the edit and the pin loses nothing.
            messages.unsentEditsFor(recipientId, me).forEach { row ->
                val forThisPeer =
                    row.recipientId == recipientId ||
                        (row.recipientId == null && heldGroupInfo(row.conversationId)?.members?.contains(recipientId) == true)
                if (forThisPeer) sendEditFrame(row, firstFlight = row.recipientId != null, compact = true)
            }
        }

    /**
     * [flushPendingFor]'s locks, striped by recipient (the session-set contract §8, revisions 173 and 174): a `pqkeys` pin,
     * an accept or `SettingsStore.unblock`, a reply and a start may flush one peer at once, and each reads the pending
     * rows under its
     * stripe, so a row cleared by one isn't sealed again. Fixed in number, so no stranger's pin grows it, and a long flush
     * holds up only the peers sharing its stripe (the security review).
     */
    private val pendingFlush = Array(PENDING_FLUSH_STRIPES) { Mutex() }

    /**
     * Every re-seal's second pass, owed once the routers' dedup window has run out ([resealSecondPass]; #171, ADR
     * 2026-10.dmgw): a classical reset's replaces that peer's earlier one, and each batch of a set run has its own
     * (revision 75). The second pass never records one, so nothing loops. In memory only: a process that restarts inside
     * the window loses its second pass, and the DMs it would have carried reach a peer behind a relay only on the next
     * reset's re-seal.
     */
    private val secondPasses = SecondPasses()

    /** The session set's re-seal runs (revisions 68 and 71): batches of the newest 50, each released by a ✓✓. */
    private val resealRuns = ResealRuns()

    /**
     * The database transaction the quota hold and the stored passes open before their own locks (transaction outer, mutex
     * inner, as [RatchetSessions] does): Room joins an enclosing one, so a caller already inside a transaction just falls
     * through, and no path can hold one of these locks while it waits for the connection another holds.
     */
    private val writeTx: SessionTransactor =
        object : SessionTransactor {
            override suspend fun <T> transact(block: suspend () -> T): T = db.withWriteTransaction { block() }
        }

    /**
     * The quota hold on re-sent copies toward set peers (revisions 86 and 87): every batch of a run, and of the start pass,
     * waits for room under half a carrier's per-sender quota. Counted in `resent_copies`, so a restart keeps it.
     */
    private val resendQuota = ResendQuota(ResendQuotaStore(messages) { identity.nodeId() }, transact = writeTx)

    /**
     * Our re-seals of DMs kept for the link (#434, ADR 2026-10.dmgw's 2026-12-29 amendment): every re-seal [reseal] floods is
     * held byte for byte, persisted, and sent point to point to its peer while linked ([sendHeldReseals]) until the ✓✓, so a
     * peer both live passes missed still gets it on the radios, where custody serves only the original.
     */
    private val heldReseals = HeldReseals(HeldResealsStore(messages), transact = writeTx)

    /** When each linked peer's current link came up, this phone's clock ([neighborPass]): [HeldReseals.isDue] reads it. */
    private val linkUps = ConcurrentHashMap<String, Long>()

    /** What [heldReseals]' looks read: the block list, the DMs' rows, and the sessions the copies were sealed under. */
    private val heldResealFacts =
        object : HeldReseals.Facts {
            override suspend fun blocked(): Set<String> = settings.blockedNodeIds.first()

            override suspend fun acked(
                peerId: String,
                ids: Collection<String>,
            ): Set<String> = messages.ackedAmong(ids, identity.nodeId(), peerId)

            override suspend fun present(
                peerId: String,
                ids: Collection<String>,
            ): Set<String> = messages.presentAmong(ids, identity.nodeId(), peerId)

            // A set peer's copies keep while their session can still be sent on (never a receive-only one: the design
            // pass's A1), and all go once the peer is out of the set or the keep set; a classical peer's, while its root is
            // the one they were sealed under.
            override suspend fun session(peerId: String): HeldReseals.Session {
                val sendable = ratchet.sendableRootTags(peerId) ?: return HeldReseals.Session.Classical(ratchet.rootTagFor(peerId))
                val gone = ratchet.resendReadiness(peerId, clock()) == RatchetSessions.ResendReadiness.GONE
                return HeldReseals.Session.InSet(sendable, gone)
            }
        }

    /**
     * A user's deletes of DMs, for the quota hold's waits and the stored passes to let go of (revisions 92 and 95). The
     * repository's hook only enqueues here, never takes a lock: it can run inside a caller's write transaction (a group
     * leave deletes its thread in one), and this side's locks are taken transaction first. Drained on [scope] by
     * [onDmsDeleted]. Until it drains, a hold of an id just deleted may write it back to its wait; the drain strips it.
     */
    private val deletedDms = Channel<Pair<String, Collection<String>?>>(Channel.UNLIMITED)

    /**
     * Re-seals our recent unacked DMs to [recipientId] under the CURRENT session state — the recovery
     * half of an inbound ratchet **session reset**: a wiped peer can no longer open frames sealed to
     * its dead session, so each gets a fresh seal under the replacement session, flooded live under
     * its original id. Receiver-side idempotency (the exists-gate + upsert) makes duplicates harmless.
     *
     * Its reach is what the routers it meets let through, not custody. Every custody keeps the first bytes
     * it stored under an id (the reset peer's own included), and a relay drops an id it first saw inside
     * [SeenSet.DEFAULT_TTL_MS] — which, for the DMs whose failures fired the reset, is every relay between
     * us. So the same ids are re-sealed once more after [ResetReseal.SECOND_PASS_MS] (the tick in
     * [reofferToNeighbors]), when any window this pass ran into has lapsed (#171, ADR 2026-10.dmgw). The peer's own
     * router keeps a DM it could not open unmarked until a copy opens (`SeenSet.reopen`'s guard, #347), so a copy of
     * an original that reaches it between the passes no longer costs it the second. A peer reachable live at neither
     * pass is served only the originals by custody, so every re-seal is also held for the link ([reseal] → [holdForLink],
     * #434): kept on disk and sent point to point when that peer next links to us, until its ✓✓ or its session moves on,
     * restarts included. A relay carries each pass's re-seal too ([reseal] → `ScopeSync.onReseal`, spec C-4.4-19). What
     * neither covers: a peer that comes back only behind another phone, never linked to us nor on a relay, and one behind
     * a relay that first saw an original after the reset (a custody pull inside the window), whose own window can cover
     * the second pass too.
     */
    internal suspend fun resealRecentDmsTo(recipientId: String) {
        // Toward a peer whose seal goes through the set (in it, or admitted at this seal) every re-send travels, so it goes
        // as the set's run does, under the quota hold (revisions 86 to 92).
        // A standing that can't be read reads as in the set, never classical (revision 95); should the run's first batch then
        // read the peer out of the set, the classical re-seal still goes ([sealOwedBatch]).
        val inSet = runCatchingUnlessCancelled { ratchet.sealsInSet(recipientId) }
        if (inSet.getOrDefault(true)) {
            resealSetDmsTo(recipientId, fellBack = inSet.isFailure)
            return
        }
        val rows = unackedToReseal(recipientId, RESEAL_WINDOW_MS)
        // Our unacked edits too (ADR 2026-12.awwd): an edit writes no row on the peer, so nothing else re-sends it, and one
        // sealed under the era the reset ended is lost to it for good. Same id and stamp, fresh seal, as the DMs.
        sealPass(recipientId, rows, RESEAL_WINDOW_MS, replaces = true, edits = unackedEditsToReseal(recipientId))
    }

    /**
     * The session set's re-seal (knit-pair contract `session-set` §6, revisions 64, 68, 71 and 75): every DM to the peer
     * still unacked, bounded by the peer's ✓✓ and never by a clock, in batches. This starts a run ([ResealRuns], replacing
     * one still going) and seals its first batch, the newest [ResealRuns.BATCH]; each later batch goes at the first pass
     * after a ✓✓ for a DM of the one before ([releaseResealBatches]). Each batch has its own second pass. Run once per core
     * `Reseal` or `ArmedReseal` effect, each of which the core holds to once a minute, and for a classical ctl-1 reset toward a
     * peer whose seal goes through the set ([resealRecentDmsTo]). Each copy travels on a fresh stamp ([resealAndFlood]).
     * Returns whether the run had a DM to seal ([sealOwedBatch]): an armed run flushes the seeds only then (revision 167).
     */
    internal suspend fun resealSetDmsTo(
        recipientId: String,
        // A classical reset here only because the peer's standing couldn't be read ([resealRecentDmsTo]).
        fellBack: Boolean = false,
    ): Boolean {
        val generation = resealRuns.start(recipientId, fellBack)
        // The run it replaces ends; its waits don't (revision 92). A held batch's place goes to the new run's batch.
        return sealOwedBatch(ResealRuns.Owed(recipientId, generation))
    }

    /**
     * Seals the batch [owed]'s run owes when quota admits it ([ResendQuota], revisions 86 and 87): the newest
     * [ResealRuns.BATCH] unacked DMs it hasn't sealed, with their second pass. A batch quota holds stays owed and is tried
     * again at each pass; a run with nothing left, or toward a peer in `blockedNodeIds` since, ends. Returns whether
     * the run had an unacked
     * DM left to seal, sealed now or waiting for quota (what an armed run's seed flush waits on, the session-set contract §6,
     * revision 167).
     */
    private suspend fun sealOwedBatch(owed: ResealRuns.Owed): Boolean {
        // A peer in `blockedNodeIds`, out of the set or outside the keep set takes its run and its waits with it
        // (revision 92).
        val blocked = owed.peer in settings.blockedNodeIds.first()
        val gone = blocked || ratchet.resendReadiness(owed.peer, clock()) == RatchetSessions.ResendReadiness.GONE
        if (gone) {
            endGonePeer(owed.peer, blocked)
            return false
        }
        val rows = unackedToReseal(owed.peer, NO_RESEAL_WINDOW)
        val batch =
            resealRuns.peek(owed.peer, owed.generation, rows.map { ResealRuns.Candidate(it.id, it.sentAt) }) ?: return rows.isNotEmpty()
        // Nothing left: the run ends, and a batch it held leaves the queue rather than hold it up.
        if (batch.isEmpty()) resendQuota.drop(owed.peer, ResendQuota.WaitKind.BATCH)
        val kind = ResendQuota.WaitKind.BATCH
        if (batch.isNotEmpty() && !resendQuota.admit(owed.peer, kind, identity.nodeId(), batch, clock())) {
            Log.d(TAG, "re-seal run to ${owed.peer}: a batch of ${batch.size} waits for room in carriers' quota")
            return true
        }
        if (!resealRuns.commit(owed.peer, owed.generation, batch)) return batch.isNotEmpty()
        val ids = batch.toSet()
        val unsealed = sealPass(owed.peer, rows.filter { it.id in ids }.sortedBy { it.sentAt }, NO_RESEAL_WINDOW, replaces = false)
        // What went no longer waits as a straggler; what couldn't seal never reached the peer, and waits durably, retried at
        // every pass with no ✓✓ (revisions 90 and 91).
        resendQuota.forget(owed.peer, ResendQuota.WaitKind.RETRY, ids - unsealed)
        if (unsealed.isNotEmpty()) resendQuota.hold(owed.peer, ResendQuota.WaitKind.RETRY, unsealed.toList(), clock())
        return batch.isNotEmpty()
    }

    /**
     * Ends everything toward [peer], read out of the set or outside the keep set (or [blocked]): its run, its waits and its
     * passes (revision 92). A run that was a classical reset on the set's route only because the standing couldn't be read
     * ([ResealRuns.takeFellBack]) first runs FSR §7's re-seal, once, unless [blocked].
     */
    private suspend fun endGonePeer(
        peer: String,
        blocked: Boolean,
    ) {
        val fellBack = resealRuns.takeFellBack(peer)
        resealRuns.end(peer)
        resendQuota.drop(peer)
        dropPassesOf(peer)
        // Its copies held for the link too (#434): a re-seal FSR §7's fallback seals below is held afresh.
        heldReseals.dropPeer(peer)
        if (fellBack && !blocked) sealPass(peer, unackedToReseal(peer, RESEAL_WINDOW_MS), RESEAL_WINDOW_MS, replaces = true)
    }

    /**
     * A run's batch held from before a restart (revision 91): the run itself is in memory and begins again when the core
     * asks, but its held batch keeps its place and goes, still unacked, when quota admits it, with its second pass.
     */
    private suspend fun sealStoredBatch(wait: ResendQuota.Wait) {
        val rows = unackedToReseal(wait.peer, NO_RESEAL_WINDOW).filter { it.id in wait.ids }.sortedBy { it.sentAt }
        if (rows.isEmpty()) {
            resendQuota.drop(wait.peer, wait.kind)
            return
        }
        if (!resendQuota.admit(wait.peer, wait.kind, identity.nodeId(), rows.map { it.id }, clock())) return
        val unsealed = sealPass(wait.peer, rows, NO_RESEAL_WINDOW, replaces = false)
        // What couldn't seal never reached the peer: it waits durably, retried at every pass (revision 90).
        if (unsealed.isNotEmpty()) resendQuota.hold(wait.peer, ResendQuota.WaitKind.RETRY, unsealed.toList(), clock())
    }

    /**
     * Ids a second pass couldn't fit (revisions 88, 90 and 91), still unacked: sealed when quota admits them, at whatever
     * pass, whether or not their run still goes. The wait goes once they have, or once none is still unacked. A retry's ids
     * never sealed before: a sealed id is live through its own second pass, so that pass always fits it, barring a forward
     * clock step past custody's TTL.
     */
    private suspend fun sealRetryWait(wait: ResendQuota.Wait) {
        val rows = unackedToReseal(wait.peer, NO_RESEAL_WINDOW).filter { it.id in wait.ids }.sortedBy { it.sentAt }
        if (rows.isEmpty()) {
            resendQuota.drop(wait.peer, wait.kind)
            return
        }
        if (!resendQuota.admit(wait.peer, wait.kind, identity.nodeId(), rows.map { it.id }, clock(), keep = true)) return
        val went = rows.map { it.id } - reseal(rows, wait.peer)
        // What went leaves the wait and needs no second copy from a run going now; what couldn't seal waits on, in place.
        resendQuota.forget(wait.peer, wait.kind, went + (wait.ids - rows.mapTo(HashSet()) { it.id }))
        resealRuns.noteSealed(wait.peer, went)
        // Their one second pass is the one owed now: a pass pending from the batch whose seal failed leaves them alone.
        forgetPassIds(wait.peer, went)
        owePass(wait.peer, went)
    }

    /**
     * A second pass for [ids] first sealed toward [peer] now, off a run's own batch: a retry, a start chunk, or a held wait
     * that went (revisions 93 and 94). Due 11 min after this seal, never replacing a pending one, and gated by the quota as
     * any set pass is.
     */
    private suspend fun owePass(
        peer: String,
        ids: Collection<String>,
    ) {
        if (ids.isEmpty()) return
        addPass(SecondPasses.Pass(peer, clock() + ResetReseal.SECOND_PASS_MS, ids.toSet(), NO_RESEAL_WINDOW, replaces = false))
    }

    /** Whether the passes stored before this process started are back in [secondPasses] (revision 95). */
    @Volatile private var passesRestored = false

    /**
     * Puts back the set's second passes stored before a restart (revision 95), once per process: each runs at the first
     * pass after it falls due.
     */
    private suspend fun restorePasses() = writeTx.transact { passesMutex.withLock { restorePassesLocked() } }

    /**
     * Guards [restorePasses] and [addPass] together (crypto review): a pass added while the stored ones are still being read
     * would gain its row after the read and be put back a second time under it.
     */
    private val passesMutex = Mutex()

    // After every field the drain reads, so a delete it handles finds them set.
    init {
        // The held ✓✓'s writer and the deletes that drop them (revision 177), off every caller's path and transaction.
        messages.heldReceiptsDropped = { peer, whole -> heldDmsGone.trySend(peer to whole) }
        scope.launch {
            for ((peer, _) in heldDmsGone) {
                runCatchingUnlessCancelled { dropHeldOfGoneDms(peer) }
                    .onFailure { Log.w(TAG, "held ✓✓ after a delete: ${it.javaClass.simpleName}") }
            }
        }
        scope.launch {
            heldOver.receiveAsFlow().collect {
                runCatchingUnlessCancelled { if (held.overBound()) trimHeld() }
                    .onFailure { e -> Log.w(TAG, "held ✓✓ bounds: ${e.javaClass.simpleName}") }
            }
        }
        scope.launch {
            heldChanged.receiveAsFlow().collect {
                runCatchingUnlessCancelled { writeHeld() }.onFailure { e -> Log.w(TAG, "held ✓✓ write: ${e.javaClass.simpleName}") }
            }
        }
        messages.resendWaitsDropped = { peer, ids -> deletedDms.trySend(peer to ids) }
        scope.launch {
            for ((peer, ids) in deletedDms) {
                runCatchingUnlessCancelled {
                    onDmsDeleted(
                        peer,
                        ids,
                    )
                }.onFailure { Log.w(TAG, "re-send waits after a delete: ${it.message}") }
            }
        }
    }

    /** [restorePasses] under [passesMutex]. */
    private suspend fun restorePassesLocked() {
        if (passesRestored) return
        // Each pass keeps only ids still present and unacked: a delete whose drain the last process never ran leaves none
        // behind. A pass with none left loses its row.
        val owed = HashMap<String, Set<String>>()
        val stored =
            messages.resendPasses().mapNotNull { row ->
                val held = owed.getOrPut(row.peerId) { unackedToReseal(row.peerId, NO_RESEAL_WINDOW).mapTo(HashSet()) { it.id } }
                val ids = row.ids.split(',').filterTo(HashSet()) { it.isNotEmpty() && it in held }
                val unsealed = row.unsealed.split(',').filter { it.isNotEmpty() && it in ids }
                if (ids.isEmpty()) {
                    messages.removeResendPass(row.seq)
                    return@mapNotNull null
                }
                if (ids.size < row.ids.split(',').count { it.isNotEmpty() }) messages.updateResendPass(row.seq, ids.toList(), unsealed)
                SecondPasses.Pass(row.peerId, row.dueAt, ids, NO_RESEAL_WINDOW, false).also {
                    it.seq = row.seq
                    it.unsealed += unsealed
                }
            }
        secondPasses.restore(stored)
        passesRestored = true
    }

    /** Owes [pass], and stores a set pass (revision 95) so a restart before it falls due keeps it. */
    private suspend fun addPass(pass: SecondPasses.Pass) =
        writeTx.transact {
            passesMutex.withLock {
                restorePassesLocked()
                if (!pass.replaces) pass.seq = messages.addResendPass(pass.peer, pass.dueAt, pass.ids.toList(), pass.unsealed.toList())
                secondPasses.add(pass)
            }
        }

    /** Writes [pass]'s stored row after its ids or unsealed ids changed; a pass with none left loses its row. */
    private suspend fun storePass(pass: SecondPasses.Pass) {
        if (pass.seq != 0L) messages.updateResendPass(pass.seq, pass.ids.toList(), pass.unsealed.toList())
    }

    /** Takes [ids] out of every pass pending toward [peer], stored rows included (a retry sealed them, or a delete). */
    private suspend fun forgetPassIds(
        peer: String,
        ids: Collection<String>,
    ) {
        // The stored passes first, so one from before a restart is reached too.
        restorePasses()
        secondPasses.forgetIds(peer, ids).forEach { storePass(it) }
    }

    /**
     * A user deleted [peer]'s DMs [ids] (null: the whole thread): the quota hold's waits and the pending second passes let
     * go of them, in memory and in the store together (revisions 92 and 95). [MessageRepository.resendWaitsDropped]'s
     * hook; `internal` so a test can call it as the repository does.
     */
    @VisibleForTesting
    internal suspend fun onDmsDeleted(
        peer: String,
        ids: Collection<String>?,
        quota: ResendQuota = resendQuota,
    ) {
        // The stored passes first: a delete before the first tick still reaches them.
        restorePasses()
        if (ids == null) {
            quota.drop(peer)
            dropPassesOf(peer)
        } else {
            quota.forgetIds(peer, ids)
            forgetPassIds(peer, ids)
        }
    }

    /** Drops every pass pending toward [peer], stored rows included: the peer is gone, in `blockedNodeIds`, or removed. */
    private suspend fun dropPassesOf(peer: String) {
        secondPasses.dropPeer(peer)
        messages.forgetResendPassesOf(peer)
    }

    /**
     * Seals [rows] once and owes them a second pass ([secondPasses]). Recorded before the first copy leaves, so whoever sees
     * one (a scenario's oracle) sees the pass owed too. A row that cannot seal now (no key) is owed the second try with the
     * rest; it is still unacked. The ids that couldn't seal.
     */
    private suspend fun sealPass(
        recipientId: String,
        rows: List<MessageEntity>,
        windowMs: Long,
        replaces: Boolean,
        // A classical reset's unacked edits (ADR 2026-12.awwd), re-sent beside [rows] and owed the same second pass.
        edits: List<MessageEntity> = emptyList(),
    ): Set<String> {
        if (rows.isEmpty() && edits.isEmpty()) return emptySet()
        val ids = rows.mapTo(HashSet()) { it.id }.apply { edits.mapNotNullTo(this) { it.editId } }
        val pass = SecondPasses.Pass(recipientId, clock() + ResetReseal.SECOND_PASS_MS, ids, windowMs, replaces)
        addPass(pass)
        val unsealed = reseal(rows, recipientId)
        resealEdits(edits)
        if (unsealed.isNotEmpty()) {
            pass.unsealed += unsealed
            storePass(pass)
        }
        return unsealed
    }

    /**
     * The second pass of every re-seal now due ([secondPasses]): the ids that pass recorded and that are still unacked —
     * not one acked since, not a DM sent after the reset (that one flew under the new session) — and whose latest copy a
     * carrier may still be serving ([ResealRuns.servable], revision 69; a set pass's only), or which the first pass could not
     * seal. Once per
     * pass; it records nothing, so it never re-arms. Run from the 60 s tick whether or not anyone is linked, since a due
     * entry would otherwise wait for a link to come back. Each re-seal costs one chain key per DM still unacked at ~11 min.
     * Then the set's runs whose last batch drew a ✓✓ seal their next one ([releaseResealBatches]).
     */
    private suspend fun resealSecondPass() {
        restorePasses()
        val now = clock()
        secondPasses.takeDue(now).forEach { pass ->
            // Taken out before it runs, so a failure costs this pass and never repeats it; caught, so it never ends the 60 s
            // loop that runs it. Its stored row goes with it.
            try {
                if (pass.seq != 0L) messages.removeResendPass(pass.seq)
                // A set pass toward a peer gone from the set or outside the keep set ends there (revision 95).
                if (!pass.replaces && ratchet.resendReadiness(pass.peer, now) == RatchetSessions.ResendReadiness.GONE) {
                    endGonePeer(pass.peer, blocked = false)
                    return@forEach
                }
                // The widest window either re-seal uses: the pass's own ids are what select.
                val unacked = unackedToReseal(pass.peer, pass.windowMs)
                val due =
                    unacked.filter {
                        it.id in pass.ids &&
                            // Revision 69's filter is the set's: a classical pass keeps FSR §7's second pass as it was.
                            (pass.replaces || it.id in pass.unsealed || ResealRuns.servable(it.frameSentAt ?: it.sentAt, now))
                    }
                // A set pass seals only ids that are live, or that fit under the quota hold; the rest go back into the run
                // for a later batch (revision 88).
                val rows =
                    if (pass.replaces) {
                        due
                    } else {
                        val fits = resendQuota.fitting(identity.nodeId(), due.map { it.id }, now)
                        val left = due.map { it.id }.filterNot { it in fits }
                        if (left.isNotEmpty()) resendQuota.hold(pass.peer, ResendQuota.WaitKind.RETRY, left, now)
                        due.filter { it.id in fits }
                    }
                // A classical pass's edits (ADR 2026-12.awwd): the ids it recorded, still unacked.
                val edits = if (pass.replaces) unackedEditsToReseal(pass.peer).filter { it.editId in pass.ids } else emptyList()
                Log.d(TAG, "reset re-seal second pass to ${pass.peer}: ${rows.size + edits.size} of ${pass.ids.size} still unacked")
                reseal(rows, pass.peer)
                resealEdits(edits)
            } catch (e: CancellationException) {
                throw e
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Exception, // never ends the re-offer loop
            ) {
                Log.w(TAG, "reset re-seal second pass to ${pass.peer} failed: ${e.message}")
            }
        }
        // [MessageRepository.writePendingBlocked] (revision 180): at every pass until one lands.
        guardedPass("writePendingBlocked") { messages.writePendingBlocked() }
        releaseResealBatches()
    }

    /**
     * Each set run whose last batch drew a ✓✓ since owes its next batch (revision 68: the first pass after the ✓✓; revision
     * 71: only a ✓✓ releases one). A ✓✓ counts when the database ticks a DM of the batch, or when a sealed ✓✓ for one was
     * noted in memory ([ResealRuns.noteTick]), so a batch whose ✓✓'d DMs were deleted since still releases (D8). Then
     * every owed batch, of a run or of the start pass, goes as quota admits ([sealHeldBatches]). Caught per peer, as the
     * second pass is.
     */
    private suspend fun releaseResealBatches() {
        val me = identity.nodeId()
        for (awaiting in resealRuns.awaiting()) {
            try {
                if (awaiting.ticked || messages.ackedAmong(awaiting.ids, me, awaiting.peer).isNotEmpty()) {
                    Log.d(TAG, "re-seal run to ${awaiting.peer}: a ✓✓ released the next batch")
                    resealRuns.markOwed(awaiting.peer, awaiting.generation)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Exception, // never ends the re-offer loop
            ) {
                Log.w(TAG, "re-seal run to ${awaiting.peer} failed: ${e.message}")
            }
        }
        sealHeldBatches()
    }

    /**
     * Every wait of the quota hold, in the order it was held (revision 87: first held, first admitted), whether or not its
     * peer is otherwise due (revision 91), then every run's batch owed since. A wait toward a peer in `blockedNodeIds`
     * or no longer in
     * the set goes with that peer's run. Once no start chunk is left, the start pass ends.
     */
    private suspend fun sealHeldBatches() {
        val owed = resealRuns.owed().associateBy { it.peer }
        val visited = HashSet<String>()
        val stalled = markStalledWaits()
        val waits = resendQuota.waits()
        // A peer whose seal would wait has its run's batch passed over too.
        visited += waits.filter { it.seq in stalled }.map { it.peer }
        for (wait in waits.filterNot { it.seq in stalled }) {
            guardedPass("held re-seal batch toward ${wait.peer}") { visitWait(wait, owed[wait.peer], visited) }
        }
        owed.values.filter { visited.add(it.peer) }.forEach { run ->
            guardedPass("re-seal run to ${run.peer}") { sealOwedBatch(run) }
        }
        endStartPassOnceDone()
    }

    /**
     * Revision 92's "able to go", read for every wait's peer before the pass visits them: a peer in `blockedNodeIds`,
     * out of the set or
     * outside the keep set takes its waits and its run with it; one whose DM seal would wait keeps its waits in place,
     * passed over ([ResendQuota.markStalled]). The waits passed over, by sequence.
     */
    private suspend fun markStalledWaits(): Set<Long> {
        val blocked = settings.blockedNodeIds.first()
        val stalled = HashSet<Long>()
        val readiness = HashMap<String, RatchetSessions.ResendReadiness>()
        for (wait in resendQuota.waits()) {
            val ready =
                if (wait.peer in blocked) {
                    RatchetSessions.ResendReadiness.GONE
                } else {
                    readiness.getOrPut(wait.peer) { ratchet.resendReadiness(wait.peer, clock()) }
                }
            when (ready) {
                RatchetSessions.ResendReadiness.GONE -> {
                    endGonePeer(wait.peer, blocked = wait.peer in blocked)
                }

                RatchetSessions.ResendReadiness.WAITS -> {
                    // Passed over, but it keeps only ids still present and unacked: one whose ids are all gone is released
                    // (revision 92).
                    if (keepsOwedIds(wait)) stalled += wait.seq
                }

                RatchetSessions.ResendReadiness.GOES -> {}
            }
        }
        resendQuota.markStalled(stalled)
        return stalled
    }

    /** Takes out of [wait] its ids no longer present and unacked; false when none is left and the wait went. */
    private suspend fun keepsOwedIds(wait: ResendQuota.Wait): Boolean {
        val owed = unackedToReseal(wait.peer, NO_RESEAL_WINDOW).mapTo(HashSet()) { it.id }
        val gone = wait.ids.filterNot { it in owed }
        if (gone.isEmpty()) return true
        resendQuota.forget(wait.peer, wait.kind, gone)
        return gone.size < wait.ids.size
    }

    /** [sealHeldBatches]' step for one [wait]: [run] is its peer's run owing a batch, if any; [visited] the runs tried. */
    private suspend fun visitWait(
        wait: ResendQuota.Wait,
        run: ResealRuns.Owed?,
        visited: MutableSet<String>,
    ) {
        when (wait.kind) {
            ResendQuota.WaitKind.BATCH -> {
                when {
                    run == null -> sealStoredBatch(wait)
                    visited.add(wait.peer) -> sealOwedBatch(run)
                }
            }

            ResendQuota.WaitKind.START -> {
                sealStartChunks(wait.peer, wait.ids)
            }

            ResendQuota.WaitKind.RETRY -> {
                sealRetryWait(wait)
            }
        }
    }

    /** Runs [block], one step of the 60 s pass, so that a throw is logged as [what] and never ends the re-offer loop. */
    private suspend fun guardedPass(
        what: String,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception, // never ends the re-offer loop
        ) {
            Log.w(TAG, "$what failed: ${e.message}")
        }
    }

    /** Ends the start pass ([StartMarks.endPass]) once no start chunk waits: the marks it never re-sealed go then. */
    private suspend fun endStartPassOnceDone() {
        val marks = startMarks ?: return
        if (resendQuota.waits().any { it.kind == ResendQuota.WaitKind.START }) return
        startMarks = null
        marks.endPass()
    }

    /** A sealed ✓✓ from [peer] for our DM [id] arrived (D8): a run's release reads it, row or none ([ResealRuns.noteTick]). */
    @VisibleForTesting
    internal fun noteSealedTick(
        peer: String,
        id: String,
    ) = resealRuns.noteTick(peer, id)

    /** Whether a set run toward [peerId] is going (the tests' read). */
    @VisibleForTesting
    internal fun resealRunGoing(peerId: String): Boolean = resealRuns.running(peerId)

    /** The second passes still pending toward [peerId], each its ids (the tests' read). */
    @VisibleForTesting
    internal fun secondPassesPending(peerId: String): List<Set<String>> = secondPasses.pendingFor(peerId).map { it.ids }

    /**
     * Re-opens every peer reset our replacement floor refused and held, now that the floor is open (ADR 2026-11.sfms,
     * #251). The frame goes back through [InboundPipeline.onDeliver] whole, as [replayCustodiedSeedDms] re-enters a seed:
     * `relay = false`, so it skips the router's seen set, custody and the flood, and is verified again. Adopted, it runs
     * the reset path every adoption runs — the purge, the re-seal and forced seed flush, `IntroSync`'s answer, which is what
     * confirms the resetter. A re-open that floors again (another adoption from that peer since) holds again inside the
     * failure, so this is at most one re-open per floor. `internal` so `mesh/lab` can drive it without the whole tick.
     *
     * Adopted — the session anchored on the held init's ephemeral — its commit replays the backlog through the one trigger
     * every adoption takes ([replayAnchoredInit], the relay-reroot contract's rule 4), so the re-open scans custody once.
     */
    internal suspend fun reopenFlooredResets() {
        pipeline.dueFlooredResets().forEach { held ->
            val peer = held.frame.env.senderId
            // As [resealSecondPass]: taken out of the hold before it runs, and caught, so a failure never ends the 60 s loop.
            try {
                Log.d(TAG, "re-opening floored reset ${held.frame.env.id} from $peer: our replacement floor ended")
                withContext(NonCancellable) {
                    pipeline.onDeliver(
                        WireEnvelope(relay = false, sig = held.frame.wire.sig, signed = held.frame.wire.signed),
                        held.frame.env,
                        held.frame.fromNodeId,
                        held.frame.kind,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Exception, // never ends the re-offer loop
            ) {
                Log.w(TAG, "re-opening floored reset from $peer failed: ${e.message}")
            }
        }
    }

    /**
     * What an adoption replays ([AnchorReplay], the relay-reroot contract's rule 4): [peer]'s rowless custodied DMs to us
     * carrying the init [initEph] it newly anchored (`InboundPipeline`'s `onInitAnchored`, after its answer), each through
     * [InboundPipeline.onDeliver] (`relay = false`), then the spool's re-pull ([ScopeSync.repullOpenable]). `internal` so
     * `mesh/lab` can run it a second time, the idempotence case.
     */
    internal suspend fun replayAnchoredInit(
        peer: String,
        initEph: ByteArray,
        except: String,
    ) {
        anchorReplay.replay(peer, identity.nodeId(), initEph, except, clock())
    }

    private val anchorReplay =
        AnchorReplay(
            custody = forwardStore,
            rowExists = { id, sender -> delivered(id, sender) },
            deliver = { frame ->
                withContext(NonCancellable) {
                    pipeline.onDeliver(
                        WireEnvelope(relay = false, sig = frame.sig, signed = frame.signed),
                        frame.envelope,
                        frame.envelope.senderId,
                    )
                }
            },
            repull = { scopeSync?.repullOpenable(it) },
            log = { Log.d(TAG, it) },
        )

    /**
     * The 60 s tick's half of rule 4's spool re-pull (the relay-reroot contract, revision 15): each sender whose incidental
     * replacement floor refused an unflagged init, and whose floor has ended since ([InboundPipeline.dueFloorWaits]), has its
     * floor-refused spool copies pulled again at the next connected round. An adoption pulls them sooner ([replayAnchoredInit]).
     */
    private fun repullFloorWaits() {
        val sync = scopeSync ?: return
        pipeline.dueFloorWaits().forEach { sync.repullOpenable(it) }
    }

    /**
     * Whether [env] already reached the conversation it names, for the custody replays' gate: a row under its id, or an
     * edit of its sender's under it that a door applied or held (`edit_seen`, ADR 2026-12.awwd), since an edit writes no
     * row and would otherwise be re-entered on every pass.
     */
    private suspend fun delivered(env: RelayEnvelope): Boolean = delivered(env.id, env.senderId)

    private suspend fun delivered(
        id: String,
        senderId: String,
    ): Boolean = messages.exists(id) || editSeen.seen(id, senderId)

    /**
     * Our unacked DMs of the last [windowMs] ([RESEAL_WINDOW_MS] by default) to [recipientId]; none toward `blockedNodeIds`.
     */
    private suspend fun unackedToReseal(
        recipientId: String,
        windowMs: Long = RESEAL_WINDOW_MS,
    ): List<MessageEntity> {
        if (recipientId in settings.blockedNodeIds.first()) return emptyList()
        val since = if (windowMs == NO_RESEAL_WINDOW) Long.MIN_VALUE else clock() - windowMs
        return messages.unackedDmsTo(recipientId, identity.nodeId(), since = since)
    }

    /** Seals each of [rows] again ([resealAndFlood]) and hands the pass to the spool plane; the ids it could not seal. */
    private suspend fun reseal(
        rows: List<MessageEntity>,
        recipientId: String,
    ): Set<String> {
        val me = identity.nodeId()
        // No compact copy: a reset repairs the ratchet, and the compact leg never rode it (ADR 2026-10.x9fa). The DMs
        // still unacked are the LoRa plane's to re-air from its own source — its re-probe and its resend on hearing.
        // Never a re-root either (the pqxdh contract §9, revision 10): a re-seal seals on the root it finds.
        // Each re-seal also goes to the spool plane (the relay-reroot contract §3, spec C-4.4-19): custody keeps the first
        // bytes under the id (ADR 2026-10.dmgw), so a peer that meets us only through a relay would otherwise never see it.
        // Not [flushPendingFor]'s first flight, whose bytes custody does take.
        // Each is tagged with the DM scope its root derives. Toward a classical peer that is the root read right after the
        // seal, and the re-seal rides that scope alone (spec C-4.4-19), whatever the scope table says while it catches up
        // with the commit that moved the root. Toward a set peer it is the session the seal committed under, and the entry
        // carries that session's tag: it rides every scope of the peer while that session is held (relay-reroot rule 3 by
        // session, the session-set contract §11, revision 100).
        // The pass goes to the hold together, so its restart marks are one write.
        val sync = scopeSync
        val scopeByTag = HashMap<Pair<Boolean, Long?>, String?>()
        val resealed = ArrayList<Resealed>()
        val unsealed = HashSet<String>()
        rows.forEach { row ->
            val copy = resealAndFlood(row, recipientId, me, firstFlight = false)
            if (copy == null) {
                unsealed += row.id
                return@forEach
            }
            // Held for the link whether or not a relay runs (#434): custody keeps the original's bytes under the id, so a peer
            // both live passes miss is sent these again when it next links to us ([sendHeldReseals]).
            holdForLink(recipientId, copy)
            if (sync == null) return@forEach
            // Read per copy, after its seal: the pass's first seal may enter the peer into the set (§10's entry at seal), and
            // every copy after it is then the set's.
            val inSet = runCatchingUnlessCancelled { ratchet.isInSet(recipientId) }.getOrDefault(false)
            resealed +=
                if (inSet) {
                    val tag = copy.rootTag
                    Resealed(
                        copy.frame,
                        scopeByTag.getOrPut(true to tag) { tag?.let { dmScopeOfSession(recipientId, it) } },
                        sessionTag = tag,
                    )
                } else {
                    // Keyed on the root the seal committed under: when the session has moved past it by this read, the copy
                    // is held with no scope rather than tagged with the newer root's. A copy sealed outside the ratchet (a v1
                    // fallback) names no root and takes the current scope, as before.
                    val tag = copy.rootTag
                    val current = ratchet.rootTagFor(recipientId)
                    val scope =
                        if (tag == null || tag == current) scopeByTag.getOrPut(false to current) { currentDmScopeOf(recipientId) } else null
                    Resealed(copy.frame, scope)
                }
        }
        if (sync != null && resealed.isNotEmpty()) sync.onReseal(recipientId, resealed)
        return unsealed
    }

    /**
     * Keeps [copy], a re-seal of a DM to [recipientId] just flooded, for the link ([heldReseals], #434): replaced only by a
     * newer seal of the same DM. A failed write costs this copy's link sends and never the re-seal: the flood went.
     */
    private suspend fun holdForLink(
        recipientId: String,
        copy: ResealedCopy,
    ) {
        val seq = copy.sealSeq ?: return
        // The peer's session, read outside the hold's transaction: a copy under a root that moved never displaces one under
        // the root that holds (the crypto review). A failed read leaves the stamp and seal order to decide.
        val session = runCatchingUnlessCancelled { heldResealFacts.session(recipientId) }.getOrNull()
        runCatchingUnlessCancelled {
            heldReseals.hold(
                HeldResealEntity(
                    peerId = recipientId,
                    messageId = copy.frame.envelope.id,
                    rootTag = copy.rootTag,
                    envelopeSentAt = copy.frame.envelope.sentAt,
                    sealSeq = seq,
                    heldAt = clock(),
                    lastSentAt = null,
                    attempts = 0,
                    sig = copy.frame.sig,
                    signed = copy.frame.signed,
                ),
                session,
            )
        }.onFailure { Log.w(TAG, "held re-seal of ${copy.frame.envelope.id} not kept: ${it.javaClass.simpleName}") }
    }

    /**
     * Sends [peer], linked now, the held re-seals that are due ([HeldReseals.look], #434): each in the form custody serves,
     * `relay` true (a `relay = false` CHAT to its recipient reads as the sealed-tick form, and custody would not take it),
     * its signed bytes verbatim and its hop spent ([hopSpent]), so the peer delivers and custodies it and floods nothing.
     * [linkUp] says its link just came up ([neighborPass]): run ahead of custody's digest, so the re-seal crosses before
     * the original custody would serve. Idempotent, as a link-up hook must be: what went is marked, and is due again only
     * past the routers' dedup window. Caught here, so a failure costs this look and never the link-up's other hooks.
     */
    private suspend fun sendHeldReseals(
        peer: Peer,
        linkUp: Boolean = false,
    ) {
        try {
            val now = clock()
            if (linkUp) linkUps[peer.nodeId] = now
            val due = heldReseals.look(peer.nodeId, now, linked = true, linkUpAt = linkUps[peer.nodeId], facts = heldResealFacts)
            if (due.isEmpty()) return
            due.forEach { row -> transport.send(hopSpent(WireEnvelope(relay = true, sig = row.sig, signed = row.signed)), peer) }
            heldReseals.markSent(due, now)
            metrics.onHeldResealsSent(due.size)
            Log.d(TAG, "held re-seals: ${due.size} sent to ${peer.nodeId} over its link${if (linkUp) " (link-up)" else ""}")
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception, // never fails the link-up pass or the 60 s tick
        ) {
            Log.w(TAG, "held re-seals to ${peer.nodeId} failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The 60 s tick's pass over every held re-seal (#434): a linked peer is sent what is due ([sendHeldReseals]); every other
     * peer's rows are only swept, so a ticked, deleted, expired or session-moved copy, or a blocked peer's, goes whether or not
     * the peer ever links again.
     */
    private suspend fun heldResealsTick(neighbors: Collection<Peer>) {
        val linked = neighbors.associateBy { it.nodeId }
        // A failed read costs this pass alone, never the tick's custody re-offer after it.
        val held =
            runCatchingUnlessCancelled { heldReseals.peers() }.getOrElse {
                Log.w(TAG, "held re-seals unreadable: ${it.javaClass.simpleName}")
                return
            }
        for (peerId in held) {
            val peer = linked[peerId]
            guardedPass("held re-seals toward $peerId") {
                if (peer != null) {
                    sendHeldReseals(peer)
                } else {
                    heldReseals.look(peerId, clock(), linked = false, linkUpAt = null, facts = heldResealFacts)
                }
            }
        }
    }

    /** The held re-seals toward [peerId], oldest seal first (the tests' and the lab's read). */
    @VisibleForTesting
    internal suspend fun heldResealsTo(peerId: String): List<HeldResealEntity> = messages.heldResealsOf(peerId)

    /**
     * Starts the Internet plane, then re-seals once, under the current roots, the DMs its hold was carrying when the last
     * process died ([resealMarkedAtStart], spec C-4.4-19).
     */
    private fun startScopeSync(session: CoroutineScope) {
        val sync = scopeSync ?: return
        sync.start(session)
        session.launch {
            runCatchingUnlessCancelled { resealMarkedAtStart() }.onFailure { Log.w(TAG, "re-seal marks at start failed: ${it.message}") }
        }
    }

    /**
     * The start's re-seal of every DM the spool plane's hold was carrying when the last process died (spec C-4.4-19, the
     * relay-reroot contract §3, revisions 4 and 5): of the ids `ScopeSync.takeStartReseals` hands over — once per process,
     * none it holds, none an earlier start re-sealed — one whose row is still ours, unacked, and inside the scope's TTL is
     * re-sealed once more through [reseal] (new bytes, its id, the root current now), which holds and marks it again. Any
     * other mark goes. A mark is cleared once every relay of the placement took the re-seal, so a restart after the push
     * re-seals nothing, and a pause and resume is no start; a mark costs at most one start re-seal ever.
     */
    internal suspend fun resealMarkedAtStart() {
        try {
            resealMarkedAtStartCounted()
        } finally {
            metrics.onSpoolResealStartPass()
        }
    }

    /** [resealMarkedAtStart]'s pass. */
    private suspend fun resealMarkedAtStartCounted() {
        val sync = scopeSync ?: return
        val marked = sync.takeStartReseals()
        if (marked.isEmpty()) return
        resealStartIds(
            marked,
            object : StartMarks {
                override suspend fun unmark(ids: Collection<String>) = sync.unmarkReseals(ids)

                override suspend fun endPass() = sync.endStartPass()
            },
        )
    }

    /** The spool plane's restart marks as the start pass moves them ([ScopeSync.unmarkReseals], [ScopeSync.endStartPass]). */
    internal interface StartMarks {
        suspend fun unmark(ids: Collection<String>)

        suspend fun endPass()
    }

    /** The marks the start pass now running moves; null outside one. */
    @Volatile private var startMarks: StartMarks? = null

    /**
     * [resealMarkedAtStart]'s pass over [marked], the ids `ScopeSync.takeStartReseals` handed over, moving [marks]: `internal`
     * so a test hands the ids in as the spool plane would.
     */
    @VisibleForTesting
    internal suspend fun resealStartIds(
        marked: Set<String>,
        marks: StartMarks,
    ) {
        startMarks = marks
        val sync = marks
        val me = identity.nodeId()
        val now = clock()
        val blocked = settings.blockedNodeIds.first()
        val stale = ArrayList<String>()
        val due = HashMap<String, MutableList<MessageEntity>>()
        for (id in marked) {
            val row = messages.find(id)?.takeIf { stillOwedAtStart(it, me, now, blocked) }
            val peer = row?.recipientId
            if (row == null || peer == null) {
                stale += id
                continue
            }
            due.getOrPut(peer) { ArrayList() } += row
        }
        sync.unmark(stale)
        Log.d(TAG, "re-seal marks at start: ${due.values.sumOf { it.size }} to re-seal, ${stale.size} cleared")
        val waiting = resendQuota.waits().filter { it.kind == ResendQuota.WaitKind.START }.associate { it.peer to it.ids }
        due.forEach { (peer, rows) ->
            val sorted = rows.sortedBy { it.sentAt }
            // Toward a set peer the pass goes in chunks under the quota hold (revision 87), after a chunk an earlier process
            // left held (revision 91).
            if (ratchet.sealsInSet(peer)) {
                sealStartChunks(peer, (waiting[peer].orEmpty() + sorted.map { it.id }).distinct())
            } else {
                reseal(sorted, peer)
            }
        }
        // What the pass could not re-seal (no key) leaves it, and its mark goes; a chunk quota holds keeps its marks, and
        // the pass ends once a later pass has sealed the last of them ([sealHeldBatches]).
        endStartPassOnceDone()
    }

    /**
     * Seals [ids], [peer]'s start-pass ids, in chunks of [ResealRuns.BATCH], oldest first, while quota admits them (revision
     * 87); what it holds stays as [peer]'s start wait, its marks kept (revision 91). An id no longer owed
     * ([stillOwedAtStart]) loses its mark.
     */
    private suspend fun sealStartChunks(
        peer: String,
        ids: List<String>,
    ) {
        val me = identity.nodeId()
        val blocked = settings.blockedNodeIds.first()
        var left = ids
        while (left.isNotEmpty()) {
            val now = clock()
            val chunk = left.take(ResealRuns.BATCH)
            val rows = chunk.mapNotNull { id -> messages.find(id)?.takeIf { stillOwedAtStart(it, me, now, blocked) } }
            val gone = chunk - rows.mapTo(HashSet()) { it.id }
            if (gone.isNotEmpty()) startMarks?.unmark(gone)
            left = left - gone.toSet()
            val sending = rows.map { it.id }
            if (sending.isNotEmpty() && !resendQuota.admit(peer, ResendQuota.WaitKind.START, me, sending, now, waiting = left)) {
                Log.d(TAG, "re-seal marks at start to $peer: a chunk of ${sending.size} waits for room in carriers' quota")
                return
            }
            left = left - sending.toSet()
            if (rows.isNotEmpty()) {
                // Every first seal gets its second pass (revision 94), and only that one: a pass for the same ids restored from
                // before a restart lets go of them.
                val sent = sending - reseal(rows, peer)
                forgetPassIds(peer, sent)
                owePass(peer, sent)
            }
        }
        resendQuota.drop(peer, ResendQuota.WaitKind.START)
    }

    /**
     * Whether [row], marked at start, is still ours to re-seal: our own sent DM, unacked, its peer outside
     * `blockedNodeIds`, and inside the scope's
     * TTL toward a classical peer. Toward a peer in the session set, or one §1 admits at its seal, there is no TTL gate (the
     * contract §6, revision 68):
     * its re-seal travels on a fresh stamp ([resealAndFlood]), so its age says nothing about whether a relay can carry it.
     */
    private suspend fun stillOwedAtStart(
        row: MessageEntity,
        me: String,
        now: Long,
        blocked: Set<String>,
    ): Boolean {
        val peer = row.recipientId ?: return false
        val owed = row.senderId == me && !row.received && !row.pendingKey
        if (!owed || peer in blocked) return false
        return row.sentAt + ScopeRegistry.DEFAULT_TTL_MS > now || ratchet.sealsInSet(peer)
    }

    /**
     * The id hex of the DM scope [peerId]'s current session root derives (`ScopeRegistry`'s live DM scope, spec §3.1), or
     * null while that session exports none: what a held re-seal rides, and what ends one sealed under an older root.
     */
    private suspend fun currentDmScopeOf(peerId: String): String? {
        val root = ratchet.exportedRoots().firstOrNull { it.peerId == peerId }?.pairwiseRoot ?: return null
        return hex(ScopeCrypto.dmScopeId(root, identity.nodeId(), peerId))
    }

    /**
     * [peerIds]' DM thread activity on this phone's clock ([ThreadActivity], the session-set contract §11, revisions 108 and
     * 117): our own newest message, or the peer's newest arrival in a thread we accepted. A request thread's arrivals count
     * for nothing.
     */
    private suspend fun threadActivity(peerIds: Set<String>): Map<String, Long> {
        val me = identity.nodeId()
        val heads = messages.threadHeads(peerIds, me).map { ThreadHead(it.peerId, it.ownSentAt, it.peerArrivedAt) }
        val acceptance = AcceptanceSnapshot.of(settings, peers, messages, me)
        val accepted = acceptance.acceptedAmong(heads.map { it.peerId }).toSet()
        return ThreadActivity.of(heads) { it in accepted }
    }

    private val rosterKey by lazy { RosterKey(db.spoolRosterKeyDao()) }

    /**
     * [peerIds]' standing for the subscription plan (the session-set contract §11, revisions 117 #2, 119 #3, 121, 132 and 134):
     * the peers accepted on their own DM thread and outside `blockedNodeIds` (the units tier), and the peers present
     * only through the
     * roster of an accepted group we haven't left (the roster tier). Each roster peer carries its groups' newest activity on
     * our clock, the vouchers of those groups (a sender of the group accepted on its own DM, on its current roster and
     * outside `blockedNodeIds`; our own node for a group we accepted or wrote in), and its keyed tie. A key that can't
     * be read throws, so the
     * scope table stays as it was.
     */
    private suspend fun planPeers(peerIds: Set<String>): PlanPeers {
        if (peerIds.isEmpty()) return PlanPeers(accepted = emptySet())
        val me = identity.nodeId()
        val acceptance = AcceptanceSnapshot.of(settings, peers, messages, me)
        val blocked = settings.blockedNodeIds.first()
        val (accepted, others) = peerIds.filterNot { it in blocked }.partition { acceptance.isAccepted(it) }
        if (others.isEmpty()) return PlanPeers(accepted = accepted.toSet())
        val counted = groups.active().filter { acceptance.isAccepted(it.groupId) }
        // Each group's roster decoded once, then turned around: peer → the groups it is on.
        val rosters = counted.associate { it.groupId to GroupMembersStore.decode(it.members).toSet() }
        val groupsOf = HashMap<String, MutableList<String>>()
        rosters.forEach { (groupId, roster) -> roster.forEach { groupsOf.getOrPut(it) { ArrayList() } += groupId } }
        val ownVouch = settings.acceptedConversations.first() + messages.conversationsIAuthoredIn(me)
        val vouchers =
            rosters.mapValues { (groupId, roster) ->
                val own = if (groupId in ownVouch) setOf(me) else emptySet()
                own + messages.sendersIn(groupId).filterTo(HashSet()) { it in roster && it !in blocked && acceptance.isAccepted(it) }
            }
        val heads = messages.threadHeads(rosters.keys, me).associateBy { it.peerId }
        val key = rosterKey.get()
        val roster =
            others
                .mapNotNull { peer ->
                    // Positive: on the roster of an accepted, active group (its one acceptance, since not accepted on its DM).
                    val joined = groupsOf[peer] ?: return@mapNotNull null
                    val activity =
                        joined
                            .mapNotNull { g ->
                                heads[g]?.let { listOfNotNull(it.ownSentAt, it.peerArrivedAt).maxOrNull() }
                            }.maxOrNull()
                    peer to
                        RosterPeer(activity, joined.flatMapTo(HashSet()) { vouchers.getValue(it) }, SubscriptionPlan.rosterTie(key, peer))
                }.toMap()
        return PlanPeers(accepted = accepted.toSet(), roster = roster)
    }

    /**
     * The id hex of the DM scope a set peer's held session [rootTag] derives, or null while it exports none: what a re-seal
     * sealed under that session rides ([reseal]), whichever session the export ranks first.
     */
    private suspend fun dmScopeOfSession(
        peerId: String,
        rootTag: Long,
    ): String? {
        val scope =
            ratchet
                .exportedRoots()
                .firstOrNull { it.peerId == peerId }
                ?.sessions
                ?.firstOrNull { it.rootTag == rootTag } ?: return null
        return hex(ScopeCrypto.dmScopeId(scope.exportRoot, identity.nodeId(), peerId))
    }

    /** One copy [resealAndFlood] flooded: the signed frame, and the root tag its DM ratchet seal committed under, if any. */
    private class ResealedCopy(
        val frame: CarriedFrame,
        val rootTag: Long?,
        // The seal order drawn right after the seal ([HeldReseals.nextSeq]); null for a first flight, which is never held.
        val sealSeq: Long? = null,
    )

    /**
     * Rebuilds one stored DM row's plaintext, seals it through the [sealEnvelopeFor] chokepoint under
     * whatever session state exists NOW (v2 when the peer is ratchet-capable, else v1), and floods it
     * under the ORIGINAL id (so receivers dedup). Its stamp is [ResendStamp]'s, the one rule every send of a DM takes: toward a
     * peer in the session set a re-seal, and a first flight going out more than the skew from the DM's write, takes our clock
     * as its `sentAt`, in the AAD and the envelope alike, and carries the written time in `MessageContent.ot` (the
     * session-set contract §6, revisions 68 and 80); every other copy keeps the written time, as before. A restamped copy
     * writes its stamp to the row's `frameSentAt`, the latest copy's, which the second pass reads ([ResealRuns.servable]), and
     * counts toward the quota hold ([ResendQuota.recordCopy]).
     * Returns the signed frame it flooded, with the root tag the seal committed under ([ChatSeal.rootTag]), which [reseal]
     * hands to the spool plane; null when nobody addressable holds a key yet.
     *
     * The row's [MessageEntity.sealedConfirmed] says every copy under the id was sealed inside a confirmed session, so a
     * copy sealed outside one — under our reset's init, after a restore, or as a v1 fallback — clears it before it
     * floods, and a copy sealed inside one never sets it: the peer may already be answering an earlier copy it opened
     * before it held our bit. A row that never flew (pendingKey) was saved false and stays so: with no key pinned there was
     * no session, so its first copy here carries our init.
     *
     * [firstFlight] is true only for [flushPendingFor]'s DM that waited, whose id has never gone out; every other caller
     * ([reseal]) re-sends an id that has.
     */
    private suspend fun resealAndFlood(
        row: MessageEntity,
        recipientId: String,
        me: String,
        firstFlight: Boolean,
    ): ResealedCopy? {
        // The one builder sendChat seals through too, so a re-seal carries every sealed field the first send did
        // (a file's name and size were dropped here once — #131). A re-seal after a restart finds no thumb (ADR 2026-11.sv25:
        // the store is in memory) and goes without one.
        // A standing that can't be read reads as in the set (revision 95): the copy travels.
        val inSet = runCatchingUnlessCancelled { ratchet.sealsInSet(recipientId) }.getOrDefault(true)
        // Where the seal order starts, read before the seal, so the draw right after it never waits on the store (#434).
        if (!firstFlight) runCatchingUnlessCancelled { heldReseals.primeSeq() }
        val stamp = ResendStamp.of(row.sentAt, clock(), inSet)
        val content = row.sealedContent(previewThumbs.get(me, row.id)).copy(ot = stamp.ot)
        val seal =
            (
                sealEnvelopeFor(
                    row.id,
                    me,
                    stamp.classicalSentAt,
                    recipientId,
                    group = null,
                    content = content,
                    // Every caller but [flushPendingFor]'s first flight re-sends an id that went out (revision 168).
                    resend = !firstFlight,
                ) as? ChatSealing.Sealed
            )?.seal
                ?: return null
        // A re-send's seal order, drawn before anything else can run between: two re-seals of one id are held in the order
        // they sealed (#434, the design pass's A7). Primed above, so it never suspends here. A failed draw holds nothing and
        // never stops the flood.
        val sealSeq = if (firstFlight) null else runCatchingUnlessCancelled { heldReseals.nextSeq() }.getOrNull()
        val envelope = seal.envelope
        if (!seal.confirmed && row.sealedConfirmed) messages.clearSealedConfirmed(row.id)
        // The latest copy's frame stamp (revision 81): toward a set peer every copy goes on its seal's draw (§8, revision 147),
        // so it is raised whether or not this copy counts toward the quota; a classical copy keeps the written time.
        if (stamp.ot != null) messages.raiseFrameSentAt(row.id, me, seal.sentAt)
        val env =
            chatEnvelope(
                row.id,
                me,
                seal.sentAt,
                recipientId,
                group = null,
                // Same cleartext-hash exposure as sendChat — hash only, mime sealed — so a re-sealed DM's
                // image is custodied too.
                ChatContent(
                    enc = envelope,
                    attachmentHash = row.attachmentHash,
                ),
            )
        // A re-sent copy toward a set peer, and a first send more than the skew off its written time, count toward the quota
        // hold (revisions 80, 82, 86 and 87), recorded before it floods. Lateness decides, never whether `ot` rides: under
        // revision 147 a first send that waited a few seconds carries `ot` and is no late first send.
        if (stamp.ot != null && ResendStamp.counts(row.sentAt, seal.sentAt, firstSend = firstFlight)) {
            resendQuota.recordCopy(me, row.id, seal.sentAt)
        }
        // [originateSigned]'s path, keeping the signed wire it floods.
        val wire = sign(env)
        originateWire(wire, env)
        return ResealedCopy(CarriedFrame(env, wire.sig, wire.signed), seal.rootTag, sealSeq)
    }

    private suspend fun flushSeenStamps() {
        runCatching { peers.flushSeen() }.onFailure { Log.w(TAG, "lastSeenAt flush failed: ${it.message}") }
    }

    /** Periodically logs a transmission snapshot so flood-suppression and byte savings are visible. */
    private fun logMetricsPeriodically(session: CoroutineScope) {
        session.everyRound(METRICS_LOG_INTERVAL_MS, onFailure = { roundFailed(MeshRound.METRICS, it) }) {
            val s = metrics.snapshot()
            Log.d(
                TAG,
                "metrics: originated=${s.frames.framesOriginated} delivered=${s.frames.framesDelivered} " +
                    "relayed=${s.frames.framesRelayed} handedOn=${s.frames.framesHandedOn} suppressed=${s.frames.framesSuppressed} " +
                    "deduped=${s.frames.framesDeduped} reopenedDelivered=${s.frames.framesReopenedDelivered} " +
                    "bytesSent=${s.frames.bytesSent} " +
                    "dropped=${s.frames.framesDropped} drops=${s.frames.dropsByReason} " +
                    "keyReq=${s.keys.keyRequestsSent} keyServed=${s.keys.keysServed} keyRecovered=${s.keys.keysRecovered} " +
                    "framesHeld=${s.keys.framesHeld} framesReplayed=${s.keys.framesReplayed} " +
                    "groupSeedsHeld=${s.groups.groupSeedsHeld} groupSeedsReplayed=${s.groups.groupSeedsReplayed} " +
                    "receiptsResent=${s.receipts.receiptsResent} " +
                    "receiptsSealed=${s.receipts.receiptsSealed}/${s.receipts.receiptsSealedFallback} " +
                    "reAcksSkipped=${s.receipts.receiptsReAckSkipped} " +
                    "dmSealedV3=${s.seals.dmSealedV3} ticksUnsigned=${s.receipts.ticksUnsigned} " +
                    "reactionsSealed=${s.seals.reactionsSealed}/${s.seals.reactionsSealedFallback} " +
                    "filesNan=${s.files.filesSentNan} filesBt=${s.files.filesSentBt} bulkTimeouts=${s.nan.nanBulkGraceTimeouts}",
            )
            // The contribution ledger banks its deltas on the same tick: one DataStore write a minute at most.
            ledger.flush()
            // So do the name-clash fade's `lastSeenAt` stamps: one peers write a minute at most (ADR 2026-10.k8ge).
            // A presentation stamp; a failed write waits for the next tick rather than ending this loop.
            flushSeenStamps()
            // Bounds the indirect-reach table; the linger itself is applied at read (indirectPeers).
            relayedPresence.sweep()
        }
    }

    private companion object {
        /**
         * How long a restore's prekey trigger waits for the rest of a drained batch of profiles before it re-roots
         * ([resetOnRestoredPeersPrekey], ADR 2026-11.dgj2): one pull lands its blobs within milliseconds of each other.
         */
        const val PREKEY_RESET_SETTLE_MS = 2_000L

        /** The value [watchScopeAnchors] feeds its own root-change stream for the start's pass; no peer has it. */
        const val START_PASS = ""

        /** Debug-bridge root fingerprint length — enough to compare eras across devices, nothing more. */
        const val ROOT_HASH_HEX_CHARS = 8

        /**
         * MeshCore room ends held for a row not saved yet ([markPublicPostEnded]): one post per 30 s, so a handful is hours of
         * them.
         */
        const val ENDS_AHEAD_MAX = 16

        /** How many queued MeshCore reactions [markPublicPostEnded] can still tell from posts: the queue's own depth and more. */
        const val QUEUED_REACTIONS_MAX = 32

        /** Nanoseconds in a millisecond, for the default monotonic clock. */
        const val NANOS_PER_MS = 1_000_000L

        /** How much of a file's key a log line names. */
        const val LOG_KEY_CHARS = 8

        /** A capability bitfield's radix in a log line. */
        const val HEX_RADIX = 16

        /**
         * How many sealed versions' eras [sealedEras] keeps. A session whose last version has been pushed out is sealed,
         * never spared, so this bounds memory and never correctness; a handful covers a burst of contact changes.
         */
        const val MAX_SEALED_ERAS = 8

        /**
         * How old a sealed profile copy may be before a spare no longer trusts the peer to hold it: custody's TTL
         * ([ForwardRepository.DEFAULT_TTL_MS], 24 h), the earlier of the two bounds a copy outlives (the spool keeps it 48 h,
         * `RatchetSessions.STRANDED_TAIL_MS`). Past it, our own custody has dropped the frame, so a peer dark that long
         * never got it unless the spool carried it; a re-seal then is harmless.
         */
        const val SEALED_PROFILE_STALE_MS = ForwardRepository.DEFAULT_TTL_MS

        const val TAG = "MeshManager"
        const val TEXT_MODERATION_TAG = "TextModeration"

        /** The Internet plane's logcat tag, shared with `OkHttpSpoolDialer`. */
        const val SPOOL_TAG = "ScopeSync"

        /** The field log's spool sampler: one `spool` line per configured relay every 5 min (ADR 2026-10.a239). */
        private const val SPOOL_FIELD_SAMPLER = "spool"

        const val METRICS_LOG_INTERVAL_MS = 60_000L

        // How long the roster watch ([watchGroupRosters]) waits after a failed read before it reads again.
        const val ROSTER_WATCH_RETRY_MS = 60_000L
        const val FORWARD_SWEEP_INTERVAL_MS = 10 * 60_000L

        // Re-run the neighbor re-offer hooks (custody digest + blob/key re-asks) for currently-linked neighbors
        // this often, so a persistent link (Bluetooth) gets the anti-entropy that Wi-Fi Aware's flapping
        // ephemeral links get for free. Short enough to converge a missed message within ~a minute, long enough
        // to stay cheap on battery/bandwidth.
        const val NEIGHBOR_REOFFER_INTERVAL_MS = 60_000L

        // Min spacing between first-contact profile floods (watchReachable): a burst of newcomers costs one
        // origination; custody + the per-link pushProfileTo cover anyone the coalesced flood skipped. Behind
        // it sits the per-(frame, peer) memo that keeps a linger flap from re-flooding inside the SeenSet
        // window at all (#73).
        const val PROFILE_REFLOOD_MIN_MS = 30_000L

        // How often the profile frame is re-stamped and re-seeded (republishProfileIfStale). Must stay
        // comfortably inside ForwardRepository.DEFAULT_TTL_MS (24h) — custody expiry is `sentAt + ttl`, so a
        // frame is refused as dead on arrival once its stamp ages past that, and the profile silently
        // vanishes from custody and from every scope built on it. Half the TTL leaves a full window of slack
        // for a device that is asleep or offline when a heartbeat is due.
        const val PROFILE_REPUBLISH_MS = 12 * 60 * 60_000L

        /** Avatars are always JPEG on this path (`AvatarStore` re-encodes every input). */
        const val AVATAR_MIME = "image/jpeg"

        /**
         * The most peer photos one database re-arm wants ([rewantFaces], ADR 2026-11.4ckq): a quarter of the want table,
         * which a face never fills past three quarters anyway.
         */
        const val FACE_REWANT_CAP = 64

        // [echoGate]'s memo bound: a want table's worth (`BlobExchange.MAX_FETCHING`); more only costs reads (#282).
        const val ECHO_GATE_MEMO = 256

        /** How recently a peer outside the contacts must have been heard for [rewantFaces] to want its photo: a day. */
        const val FACE_HEARD_WINDOW_MS = 24 * 60 * 60_000L

        /** How far back the post-reset DM re-seal reaches — the custody TTL (older frames left the mesh). */

        const val RESEAL_WINDOW_MS = 24 * 60 * 60_000L

        /** How many seen copies wait for [InboundPipeline.checkSeenCopy] at most ([queueSeenCopy]). */
        const val SEEN_COPY_QUEUE = 64

        /** No window: the session set's re-seal takes every unacked DM to the peer (contract §6, revision 64). */
        const val NO_RESEAL_WINDOW = -1L

        /** [pendingFlush]'s stripes. */
        private const val PENDING_FLUSH_STRIPES = 64

        /** Meshtastic's broadcast address (`0xFFFFFFFF`): never a board a profile can name. */
        private const val BROADCAST_NODE = 0xFFFF_FFFFL

        /** Per-(group, member) floor on proactive/responder seed re-sends (docs/GROUP_FORWARD_SECRECY.md #10). */
        const val SEED_RESEND_FLOOR_MS = SeedSendFloor.BASE_MS

        /** Relays a walkie chunk to a peer that is not a neighbour may take: reach of four hops, not the mesh's whole. */
        const val TALK_TTL = 3

        /** The group walkie's beacon and chunk ttl: one relay hop, the router's `ONE_HOP_TTL`. */
        const val GROUP_CALL_TTL = 1

        // A bridge's radio copies at once and a minute: under IngressBudget's per-link walkie meter at every receiver.
        private const val BRIDGE_BURST = 48
        private const val BRIDGE_PER_MINUTE = 480
        private const val BRIDGE = "bridge"

        /** How soon a group walkie beacon whose seal failed is sealed again: a failed distribution may have spent a step. */
        const val TALK_KEY_RESEAL_FLOOR_MS = 5 * 60_000L

        // The beacon seals kept: the live here, its leave and the next key's here.
        private const val TALK_KEY_SEALS = 3
        private const val LOAD_FACTOR = 0.75f

        // How much of a group id a log line names.
        private const val GROUP_LOG_CHARS = 8

        /** Payload for a frame whose content lives entirely in the routing envelope (e.g. a group update). */
        val EMPTY_PAYLOAD = ByteArray(0)
    }
}

/**
 * The heal basket's two hourly floors (work item #63). The retention sweeps enforce windows of 48 h and up, and the
 * custody replay is the net under the instant seed-adoption replays; every 15 min was nine statements and a full
 * custody decode for nothing. Outside the private companion so `MeshManagerTest` and the lab can step a clock past
 * them.
 */
internal object HealFloors {
    const val RETENTION_SWEEP_MS = 60 * 60_000L
    const val GROUP_REPLAY_MS = 60 * 60_000L
}

/**
 * When a reset's re-seal goes out again ([MeshManager.resealRecentDmsTo], #171, ADR 2026-10.dmgw). Beside
 * `RESEAL_WINDOW_MS` in spirit; outside the private companion so `MeshManagerTest` and the lab can step a clock past it.
 */
internal object ResetReseal {
    /**
     * How long after a reset's re-seal its second pass is due: the routers' dedup window plus one 60 s tick, so a
     * relay that dropped the first re-seal as a duplicate of the original has forgotten the id. Tied to
     * [SeenSet.DEFAULT_TTL_MS] so the two move together.
     */
    const val SECOND_PASS_MS = SeenSet.DEFAULT_TTL_MS + 60_000L
}

/**
 * The groups in [now] that [before] did not accept: `MeshManager.ackSeedsOnGroupAccept`'s trigger (ADR 2026-12.ajfq, contract
 * revision 6). Both sets are [acceptedGroupsOf]'s (#387). A DM id is never one; the acceptance watcher's first snapshot has no
 * `before` and is never asked.
 */
internal fun newlyAcceptedGroups(
    before: Set<String>,
    now: Set<String>,
): Set<String> = (now - before).filterTo(HashSet()) { Conversations.kindFor(it) == ConversationKind.GROUP }

/**
 * The groups among [activeGroupIds] (rows held and not left, `GroupRepository.active`) that the Message Requests rule
 * accepts: [Conversations.isAccepted] over the user's [accepted] set, the [verified] peers, the conversations the user
 * [authored] in, and each group's kind-0 [senders], blocked senders included. Exactly the rule the intro answer gate's
 * group clause reads through `AcceptanceSnapshot.isAcceptedGroupMember`, so the acceptance watcher's trigger is equal to
 * the gate, never wider (#387, the crypto design pass): a group the trigger counted first would spend its one firing on a
 * refusal and strand the held answer exactly as before.
 */
internal fun acceptedGroupsOf(
    activeGroupIds: Collection<String>,
    accepted: Set<String>,
    verified: Set<String>,
    authored: Set<String>,
    senders: Map<String, Set<String>>,
): Set<String> = activeGroupIds.filterTo(HashSet()) { Conversations.isAccepted(it, accepted, verified, authored, senders[it].orEmpty()) }

/** A sealed profile version recorded for a peer, and when the copy it holds was sealed, on our wall clock. */
private class SealedRecord(
    val version: Long,
    val sealedAt: Long,
)

/** The own-profile fields whose edit republishes the profile (`watchProfileChanges`). */
private data class OwnPresentation(
    val name: String,
    val status: String,
    val avatarUpdatedAt: Long,
    val openToChat: Boolean,
    val lora: OwnLora,
)

/**
 * One sealed version's MeshCore claim (ADR 2026-11.gsqu, Stage 4 and 5d): the [claim] our profile carries — the key and its
 * signature, together — or none, and the direct contacts it goes to: the only recipients [keyFor] answers it for. [minted]
 * when this version was minted just now. Names none of them when printed.
 */
private class MeshcoreAudience(
    val claim: MeshcoreBoardClaim?,
    val direct: Set<String>,
    val version: Long = 0L,
    val minted: Boolean = false,
) {
    /** The key and its signature [peerId]'s copy carries: both for a direct contact, neither for anyone else. */
    fun keyFor(peerId: String): MeshcoreBoardClaim? = claim?.takeIf { peerId in direct }

    /** This audience as read at [version] under `profileLock`: the version a copy for it is sealed and recorded at. */
    fun at(
        version: Long,
        minted: Boolean = false,
    ): MeshcoreAudience = MeshcoreAudience(claim, direct, version, minted)

    override fun toString(): String = "MeshcoreAudience(claimed=${claim != null}, contacts=${direct.size}, v=$version, minted=$minted)"

    companion object {
        val NONE = MeshcoreAudience(claim = null, direct = emptySet())
    }
}

/** What our profile says about LoRa: the board it names, if any, and whether it claims the compact door (`MeshManager.ownLora`). */
private data class OwnLora(
    val board: LoraBoard?,
    val direct: Boolean,
)

/** `"<peerId>|<millis>"` entries ↔ a peer→stamp map, the intro driver's two settings sets. */
private fun decodeStamped(entries: Set<String>): Map<String, Long> =
    entries
        .mapNotNull { entry ->
            val at = entry.lastIndexOf('|')
            if (at <= 0) return@mapNotNull null
            val stamp = entry.substring(at + 1).toLongOrNull() ?: return@mapNotNull null
            entry.substring(0, at) to stamp
        }.toMap()

private fun encodeStamped(map: Map<String, Long>): Set<String> = map.mapTo(mutableSetOf()) { (peerId, stamp) -> "$peerId|$stamp" }

/**
 * [MeshManager]'s declined DM reactions, per peer and message, the newest stamp only. Bounded (the session-set contract §8,
 * revision 177): [maxPerPeer] per peer, and at most [maxOutsidePeers] peers outside the keep set, a budget of its own the
 * same size as the held ✓✓'s. Past it, [trim] drops the peer held longest. A kept peer never loses anything to an outside
 * one.
 */
internal class HeldReactions(
    private val maxOutsidePeers: Int = HeldReceipts.MAX_OUTSIDE_AUTHORS,
    private val maxPerPeer: Int = MAX_PER_PEER,
) {
    // Peer → message → the newest reaction held; the peer held longest first.
    private val byPeer = LinkedHashMap<String, LinkedHashMap<String, Pair<MessageContent, Long>>>()

    /** Holds [content] toward [peerId]. True when more peers are held than the outside budget, so the caller should [trim]. */
    @Synchronized
    fun hold(
        peerId: String,
        content: MessageContent,
        at: Long,
    ): Boolean {
        val messageId = content.rp?.messageId ?: return false
        val held = byPeer.getOrPut(peerId) { LinkedHashMap() }
        if ((held[messageId]?.second ?: Long.MIN_VALUE) <= at) held[messageId] = content to at
        while (held.size > maxPerPeer) held.remove(held.keys.first())
        return byPeer.size > maxOutsidePeers
    }

    /** Drops the peers held longest among [outside] until at most [maxOutsidePeers] of them remain. The peers dropped. */
    @Synchronized
    fun trim(outside: Set<String>): List<String> {
        val evicted = ArrayList<String>()
        var count = byPeer.keys.count { it in outside }
        val order = byPeer.keys.iterator()
        while (count > maxOutsidePeers && order.hasNext()) {
            val peer = order.next()
            if (peer !in outside) continue
            order.remove()
            evicted += peer
            count--
        }
        return evicted
    }

    @Synchronized
    fun take(peerId: String): List<Pair<MessageContent, Long>> =
        byPeer
            .remove(peerId)
            ?.values
            ?.toList()
            .orEmpty()

    @Synchronized
    fun peers(): List<String> = byPeer.keys.toList()

    private companion object {
        /** A reaction per message; a peer we tap at all day before they answer keeps the newest 64. */
        const val MAX_PER_PEER = 64
    }
}
