package app.getknit.knit.mesh

import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.room3.withWriteTransaction
import app.getknit.knit.TextLimits
import app.getknit.knit.badge.Badges
import app.getknit.knit.call.GroupBeacon
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.LaneKeyLookup
import app.getknit.knit.call.SessionKey
import app.getknit.knit.call.TalkWire
import app.getknit.knit.clampToUtf16
import app.getknit.knit.data.AnimatedImage
import app.getknit.knit.data.AttachmentIdentities
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.MeshBlobStore
import app.getknit.knit.data.MessageReceiptRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerPqRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.QuoteVerifier
import app.getknit.knit.data.ReactionRepository
import app.getknit.knit.data.StickerShape
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.image.PreviewThumbs
import app.getknit.knit.data.message.AttachmentFetchRow
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.EditRules
import app.getknit.knit.data.message.EditSeenRepository
import app.getknit.knit.data.message.MentionStore
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.PendingEditEntity
import app.getknit.knit.data.message.PendingEditRepository
import app.getknit.knit.data.message.REPLY_SNIPPET_MAX
import app.getknit.knit.data.message.StatusNotices
import app.getknit.knit.data.message.StyleStore
import app.getknit.knit.data.message.hiddenByFilter
import app.getknit.knit.data.message.reactionSnippet
import app.getknit.knit.data.message.videoInfo
import app.getknit.knit.data.message.withAlbum
import app.getknit.knit.data.message.withReply
import app.getknit.knit.data.message.withVideo
import app.getknit.knit.data.message.writtenBy
import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.data.peer.PqEvictedFrame
import app.getknit.knit.data.presencekey.PresenceKeyRepository
import app.getknit.knit.data.ratchet.LoraDirectSeenRepository
import app.getknit.knit.data.reaction.ReactionEntity
import app.getknit.knit.data.scopeconfig.ScopeConfigRepository
import app.getknit.knit.data.settings.BlockListState
import app.getknit.knit.data.settings.ContactRequestBook
import app.getknit.knit.data.settings.ContactRequests
import app.getknit.knit.data.settings.InboundSettings
import app.getknit.knit.data.video.VideoAttachment
import app.getknit.knit.data.video.VideoFrames
import app.getknit.knit.data.video.isPlausible
import app.getknit.knit.identity.IdentitySource
import app.getknit.knit.identity.NameKey
import app.getknit.knit.identity.NodeId
import app.getknit.knit.isValidReactionEmoji
import app.getknit.knit.location.GeoUri
import app.getknit.knit.mesh.crypto.AesGcm
import app.getknit.knit.mesh.crypto.AttachmentCrypto
import app.getknit.knit.mesh.crypto.GroupLaneInbox
import app.getknit.knit.mesh.crypto.GroupLaneSeal
import app.getknit.knit.mesh.crypto.GroupTalkSeal
import app.getknit.knit.mesh.crypto.LinkSignals
import app.getknit.knit.mesh.crypto.MeshcoreBind
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.PresenceKeyPolicy
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.ReadMask
import app.getknit.knit.mesh.crypto.XeddsaVerify
import app.getknit.knit.mesh.crypto.admittedAlbum
import app.getknit.knit.mesh.crypto.admittedThumb
import app.getknit.knit.mesh.crypto.b64
import app.getknit.knit.mesh.crypto.b64d
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.PqOwedResets
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.crypto.pq.PqRefusedFrames
import app.getknit.knit.mesh.crypto.pq.PqRemnantResets
import app.getknit.knit.mesh.crypto.pq.PqResetBudget
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.GroupRatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.readsCryptoV3
import app.getknit.knit.mesh.crypto.sealBytes
import app.getknit.knit.mesh.link.FileIntake
import app.getknit.knit.mesh.link.LinkClaims
import app.getknit.knit.mesh.lora.MeshtasticProto
import app.getknit.knit.mesh.lora.OpenedDirect
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.AppUpdatePayload
import app.getknit.knit.mesh.protocol.BadgeEntry
import app.getknit.knit.mesh.protocol.BlobCancelContent
import app.getknit.knit.mesh.protocol.BlobHasContent
import app.getknit.knit.mesh.protocol.BlobHaveContent
import app.getknit.knit.mesh.protocol.BlobProgressContent
import app.getknit.knit.mesh.protocol.BlobReqContent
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
import app.getknit.knit.mesh.protocol.GroupTalkKeyPayload
import app.getknit.knit.mesh.protocol.KeyReqContent
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.mesh.protocol.LinkSignal
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.PresenceKeyPayload
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.ProfilePayload
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.ReactionContent
import app.getknit.knit.mesh.protocol.ReactionPayload
import app.getknit.knit.mesh.protocol.ReceiptContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.ScopeConfigPayload
import app.getknit.knit.mesh.protocol.StyleSpans
import app.getknit.knit.mesh.protocol.TalkSeal
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.mesh.protocol.TransferPayload
import app.getknit.knit.mesh.protocol.TypingContent
import app.getknit.knit.mesh.protocol.VideoInfo
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.protocol.isStorable
import app.getknit.knit.mesh.protocol.mention
import app.getknit.knit.mesh.spool.ScopeConfigPolicy
import app.getknit.knit.mesh.spool.ScopeSync
import app.getknit.knit.mesh.spool.SpoolUrl
import app.getknit.knit.moderation.ImageScreeningService
import app.getknit.knit.normalizeSingleLine
import app.getknit.knit.notifications.ChatMute
import app.getknit.knit.notifications.ConversationFaces
import app.getknit.knit.notifications.Notifier
import app.getknit.knit.notifications.incomingNotification
import app.getknit.knit.notifications.mentionNotification
import app.getknit.knit.notifications.meshcoreReactionKey
import app.getknit.knit.notifications.messageNotificationKey
import app.getknit.knit.notifications.reactionNotificationKey
import app.getknit.knit.transfer.TransferNotice
import app.getknit.knit.update.UpdateRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * The inbound half of the mesh, extracted from [MeshManager]: it owns delivery of every frame the router
 * hands up — authenticate ([verifyInbound]), custody ([onDeliver]'s pre-relay [ForwardSync.onSeen]),
 * dispatch by type, decrypt, persist, notify, ack — plus the store-and-forward carry gate ([canCarry]) and
 * the avatar/group-photo/attachment screening. Pulled out so the security gate and its three load-bearing
 * ordering contracts are a focused, JVM-testable unit ([onDeliver] is directly drivable — see
 * `InboundPipelineTest`):
 *
 *  - **custody-before-relay** — [onDeliver] carries a floodable frame ([ForwardSync.onSeen], `ORIGIN_RELAY`)
 *    before dispatch returns and before the router schedules the relay, so the copy is durable pre-flood.
 *  - **replay-runs-last** — [handleProfile] pins the sender's key, then replays any frames parked in
 *    [PendingInbound] by re-entering [onDeliver] as its **last** step, so the key + any deviceTag block are
 *    applied first. The group analogue: [reconcileGroup] commits the roster, then replays any seed ctl DM
 *    parked in [PendingGroupKeys] because it arrived for a group we did not hold yet.
 *  - **no-throw-out-of-onDeliver** — [verifyInbound]/[decrypt] are [runCatchingUnlessCancelled]-wrapped so a
 *    failure drops the frame locally but never throws, letting the router still relay it (it runs after onDeliver
 *    returns). The one throw they let out is the caller's own cancellation, never counted as a drop. No caller
 *    today sees it: the router runs an admitted delivery under `NonCancellable`, and so do `MeshManager`'s custody
 *    replays for each frame. It is the rule for a caller added later (ADR 2026-10.f82h).
 *
 * [MeshManager] still **owns** the six DTN services and the outbound origination choke; this pipeline
 * receives the services by reference and reaches origination through the [originate]/[flushPending] lambdas
 * (and moderation through [classifyText]) — the same lambda-mediation the DTN services already use. It holds
 * no coroutine/session state, so it needs no start/stop hooks.
 */
@Suppress("TooManyFunctions", "LargeClass", "LongParameterList")
class InboundPipeline(
    private val transport: MeshTransport,
    private val messages: MessageRepository,
    private val receipts: MessageReceiptRepository,
    private val groups: GroupRepository,
    private val reactions: ReactionRepository,
    private val peers: PeerRepository,
    private val blobs: BlobRepository,
    private val imageScreening: ImageScreeningService,
    private val blobStore: MeshBlobStore,
    // Learns the plaintext name of each sealed attachment as its bytes arrive, and shows a room post of one this
    // phone holds sealed from its own copy (ADR 2026-10.mptm). Stateless over [messages] and [blobs]; the default
    // is what every test wants.
    private val identities: AttachmentIdentities = AttachmentIdentities(messages, blobs),
    // Judges an inbound reply's quote against the original it names (ADR 2026-10.gpa3). The default labels a
    // rebuilt quote in English; the app hands MeshManager one that reads the reader's own strings.
    private val quotes: QuoteVerifier = QuoteVerifier(messages),
    // What a notification says in place of a body it cannot show, read per notification so a language change
    // lands at once. The default is English, which every test wants; the app reads the reader's own strings.
    private val notificationLabels: () -> NotificationLabels = { NotificationLabels.ENGLISH },
    private val db: KnitDatabase,
    private val identity: IdentitySource,
    private val settings: InboundSettings,
    // The faces an unblock still owes, kept outside Room (ADR 2026-11.nsbf): `SettingsStore.blockList` in the app.
    private val blockList: BlockListState,
    private val messageCrypto: MessageCrypto,
    private val notifier: Notifier,
    private val metrics: MeshMetrics,
    private val forwardSync: ForwardSync,
    // The profile cap the door reads (#234): custody's own value (`ForwardStore.maxProfileSignedBytes`), so a rig that
    // lowers one lowers both.
    private val maxProfileSignedBytes: Int = ForwardRepository.DEFAULT_MAX_PROFILE_SIGNED_BYTES,
    private val blobExchange: BlobExchange,
    private val keyExchange: KeyExchange,
    private val ackSync: AckSync,
    private val pendingInbound: PendingInbound,
    // Seeds that outran their group's first frame, parked before the ratchet commit and replayed by
    // [reconcileGroup] once the roster lands. Defaults for the rigs that never see a group-key ctl.
    private val pendingGroupKeys: PendingGroupKeys = PendingGroupKeys(metrics = metrics),
    private val typingTracker: TypingTracker,
    private val ratchet: RatchetSessions,
    private val groupRatchet: GroupRatchetSessions,
    // Injectable wall clock for the receipt we originate (its sentAt is the frame-global custody expiry
    // anchor). Defaults to the real clock; mirrors the house convention — MeshManager, ForwardSync, AckSync.
    private val clock: () -> Long = { System.currentTimeMillis() },
    // The wall clock the downgrade lock's v1 refusals and its owed retries read (the ratchet's floors are stamped on it, as
    // the v2 open path takes it). Separate from [clock], which rigs pin small; a rig moves this one to stage a refusal a
    // day later.
    private val downgradeClock: () -> Long = { System.currentTimeMillis() },
    private val originate: suspend (RelayEnvelope) -> Unit,
    // The same choke for a frame that is our own delivery receipt. One door of its own so a rig can tell a tick from
    // content; MeshManager hands it [originate] itself since ADR 2026-10.x9fa took the long-range ranking off frames.
    private val originateTick: suspend (RelayEnvelope) -> Unit = originate,
    // The compact LoRa copy of a sealed ✓✓ we just originated toward an author whose DM came over the board (ADR
    // 2026-10.x9fa) — MeshManager.offerLoraDirectReceipt, which asks the board map and the plane's own gates. The
    // content is the signed tick's own; nothing in the rigs' default goes anywhere.
    private val offerLoraReceipt: suspend (authorId: String, frameId: String, sentAt: Long, content: MessageContent) -> Unit =
        { _, _, _, _ -> },
    // A ✓✓ declined as an answer (no session the author holds yet, ADR 2026-10.x9fa): MeshManager holds the id and seals
    // it once the session is answered. Nothing in the rigs' default.
    private val holdDeclinedTick: (authorId: String, ackId: String) -> Unit = { _, _ -> },
    // A ✓✓ sealed and sent for these ids: MeshManager lets go of any held copy, so none is sealed twice.
    private val releaseHeldTicks: (authorId: String, ackIds: List<String>) -> Unit = { _, _ -> },
    // A ✓✓ that gave way to another path's claim waits in that hold, and the claim has ended: MeshManager flushes it now
    // rather than at the next root move or heal. Nothing in the rigs' default.
    private val flushContestedTicks: (authorId: String) -> Unit = {},
    // The DMs a compact LoRa copy delivered (ADR 2026-10.x9fa): what lets the signed copy still run its ratchet step
    // without rewriting the row, and what keeps a deleted one deleted. Over [db] by default, which every rig wants.
    private val loraSeen: LoraDirectSeenRepository = LoraDirectSeenRepository(db),
    // Holds the ✓✓ for a DM that arrived over the LoRa board so a burst becomes one tick and a reply can
    // carry the acks (ADR 054) — MeshManager's [DmAckCoalescer]; null (the rigs' default) acks instantly.
    private val dmAcks: DmAckCoalescer? = null,
    // The sealed receipts we minted for DMs to us, so a re-delivery in the same era mints no other (#176, ADR
    // 2026-10.8hn6); [holdsLive] answers whether one is still live in our own custody (`ForwardStore.frame`, never `has`).
    // The rigs' default holds nothing, so every re-delivery re-acks there as it always did.
    private val dmReAcks: DmReAckLedger = DmReAckLedger(),
    // What became of the ack of each seed we adopted (`SeedAckLedger`), which MeshManager's ack on a group's accept reads
    // so it does not seal the epoch this pipeline's own ack sealed. The rigs' default is a ledger nothing else reads.
    private val seedAcks: SeedAckLedger = SeedAckLedger(),
    private val holdsLive: suspend (frameId: String, me: String, now: Long) -> Boolean = { _, _, _ -> false },
    private val flushPending: suspend (String) -> Unit,
    private val classifyText: suspend (String, String, Boolean) -> Boolean,
    // Re-seals our recent unacked DMs to a peer whose ratchet session was just replaced (the recovery
    // half of an inbound reset) — MeshManager.resealRecentDmsTo, lambda-mediated like originate.
    private val resealUnacked: suspend (String) -> Unit = {},
    // Lets the sender's re-seal of an unopenable DM (same id, fresh seal) past the router's dedup, under a guard naming
    // the sender (frame id, sender) — see `MeshRouter.reopen`. Default no-op for tests that build the pipeline without a
    // router.
    private val reopenFrame: (String, String) -> Unit = { _, _ -> },
    // A DM under this id from this sender opened or was taken (frame id, sender; `MeshRouter.settle`): ends a reopen
    // guard on it that names that sender, and no other (#347). Called on every commit of a DM's step, on the exists-gate's
    // true answers and on a row another sender holds; never on a DUPLICATE, which can be an old era's row meeting a new
    // era's frame (#135). Default no-op, like [reopenFrame].
    private val settleReopened: (String, String) -> Unit = { _, _ -> },
    // Answers a member's CTL_GROUP_KEY_REQ by re-sealing our current group seeds to them —
    // MeshManager.redistributeGroupKey (lands with the hardening phase), lambda-mediated like originate.
    private val redistributeGroupKey: suspend (String, String) -> Unit = { _, _ -> },
    // Re-sends unacked group seeds to a member whose profile/prekey just (re)arrived — the group
    // analogue of flushPending (MeshManager.flushPendingGroupKeysFor), lambda-mediated like originate.
    // force = true bypasses the acked-epoch guard — reset-path only (the peer's pre-wipe ack is stale).
    private val flushGroupKeys: suspend (memberId: String, force: Boolean) -> Unit = { _, _ -> },
    // Replays our own custody's undelivered group frames for a (group, sender) whose seed just
    // arrived (MeshManager.replayCustodiedGroupFrames) — the local half of the re-serve heal; a frame
    // WE custodied before its seed is never re-served by a peer (no digest divergence to cue it).
    private val replayGroupCustody: suspend (String?, String?) -> Unit = { _, _ -> },
    // The DM half of the same heal (MeshManager.replayCustodiedSeedDms): on first sight of a group, re-enters
    // our own custody's undelivered chat DMs from its roster, so a seed that was parked in memory and lost
    // with the process is adopted from the copy custody kept. The second argument is the frame id to skip —
    // the seed whose own roster is creating the row (pinRosterFromSeed), already custodied and still mid-flight.
    private val replaySeedCustody: suspend (groupId: String, except: String?) -> Unit = { _, _ -> },
    // Peer resets our replacement floor refused for an era we never held, held whole until it ends (ADR 2026-11.sfms):
    // [onRatchetFailure] holds, MeshManager's 60 s tick re-opens ([dueFlooredResets]). The rigs' default holds for no one.
    private val flooredResets: FlooredResets = FlooredResets(),
    // The frame ids whose last open failed in a way later state may cure, read by the spool through [mayOpenLater]. In
    // memory and bounded; the rigs' default is their own.
    private val openableLater: OpenableLater = OpenableLater(),
    // Adopts a gossiped shared group root (MeshManager.adoptGroupRoot, docs/SPOOL_PROTOCOL.md §3.2).
    // Called INSIDE the ctl commit so the root lands atomically with the DM chain advance that carried
    // it; returns whether anything was adopted. Lambda-mediated like redistributeGroupKey, so this
    // pipeline stays free of the spool plane's store.
    private val adoptGroupRoot: suspend (senderId: String, gk: GroupKeyPayload, now: Long) -> Boolean = { _, _, _ -> false },
    // Post-commit half of the root exchange (MeshManager.onGroupRootCtl): pass an adopted root onward,
    // or correct a sender whose gossip proves it is behind ours. Fired for every CTL_GROUP_KEY, not only
    // adoptions — a stale gossip is the ONLY evidence that an earlier one to that member was lost.
    private val onGroupRootCtl: suspend (senderId: String, gk: GroupKeyPayload, adopted: Boolean) -> Unit = { _, _, _ -> },
    // A cleartext profile just pinned (or refreshed) this sender's key/prekey — the intro driver's cue to
    // seal a pending contact-card intro (MeshManager → IntroSync.onProfilePinned), lambda-mediated like
    // the rest so the pipeline stays free of the driver. Fires for every plane the profile arrives on.
    private val onProfilePinned: suspend (senderId: String) -> Unit = {},
    // A verified `profile` under OUR OWN node id arrived, with its publish stamp (`sentAt`) — the clone
    // watch's one input (mesh/CloneWatch, ADR 2026-09.ypcc): a stamp this phone never minted proves the
    // identity is running elsewhere. Lambda-mediated like the rest; the pipeline itself keeps dropping the frame.
    private val onSelfProfile: suspend (sentAt: Long) -> Unit = {},
    // A v2 DM from this sender opened and committed; `initEph` is the X3DH init its ratchet header still
    // carried, i.e. the sender has not yet seen a frame of ours (IntroSync.onPeerFrameOpened), or null, and
    // `resetFlagged` whether that header carried FLAG_RESET. Runs post-commit, outside the ratchet lock, since
    // the answer it may trigger seals a frame of its own.
    private val onPeerFrameOpened: suspend (senderId: String, initEph: ByteArray?, resetFlagged: Boolean) -> Unit = { _, _, _ -> },
    // A sealed CTL_TRANSFER landed (transfer/TransferManager.onSignal): direct-transfer signaling, handed on
    // post-commit like the rest. True when it admitted a live incoming OFFER, which is what earns a notification.
    private val onTransferCtl: suspend (senderId: String, payload: TransferPayload, sentAt: Long) -> TransferNotice? = { _, _, _ -> null },
    // A sealed CTL_APP_UPDATE landed from an accepted contact (update/PeerUpdates.onSignal, ADR 2026-11.29m7), handed on
    // post-commit; `fromOwnLink` says its sender's own link carried it, unflooded. Non-null for a contact's ask of this
    // phone's build that was admitted, which is what earns a notification.
    private val onAppUpdateCtl: suspend (senderId: String, payload: AppUpdatePayload, fromOwnLink: Boolean) -> UpdateRequest? =
        { _, _, _ -> null },
    // A sealed CTL_CALL landed (call/CallManager.onSignal; experimental, docs/VOICE_CALLS.md): voice-call signaling,
    // handed on post-commit from an accepted thread only. The call layer owns ringing and every notification, and the
    // hook must return without waiting — it runs on this frame's inbound path.
    private val onCallCtl: suspend (senderId: String, payload: CallPayload, sentAt: Long) -> Unit = { _, _, _ -> },
    // A walkie chunk's plaintext ([handleTalk], docs/VOICE_CALLS.md §3.11), from an accepted contact once its seal
    // opened. The call layer decides whether it belongs to a session; the hook returns without waiting, like the above.
    // The hop is the radio link the chunk came over, null for a spool's cast; kind is that link's transport.
    private val onCallTalk: suspend (
        senderId: String,
        chunk: ByteArray,
        sentAt: Long,
        frameBytes: Int,
        hop: String?,
        kind: TransportKind,
    ) -> Unit =
        { _, _, _, _, _, _ -> },
    // Whether this build runs the group walkie (`GROUP_WALKIE_WIRED`): without it a `gcall` or `gtalk`
    // is dropped before anything reads it, so a release build never peeks a beacon. False by default, so every rig chooses.
    private val groupWalkieWired: Boolean = false,
    // A group walkie beacon, opened from its `gcall` frame ([handleGroupCall]) once every gate passed and its shape held,
    // with the envelope's signed `sentAt` (the sender's clock) as its stamp: handed for every session of a group this phone
    // holds, joined or not (ADR 2026-11.ry36), so the call layer makes an offer of one it is not in, takes a here's key for
    // the one it is in, and orders each member's beacons by the stamp (`GroupCallManager.onBeacon`, true when it gave the
    // joined session a key). A here's key is zeroed once the call returns; the call layer copies what it keeps. It returns
    // at once, like the hooks above. `cast` is a group-form HERE's sealed cast flag (`GroupTalkKeyPayload.c`, ADR
    // 2026-12.f92p), absent read as false; a LEAVE and a pairwise HERE hand false. The default takes nothing: every rig,
    // and every build without the walkie.
    private val onGroupBeacon: suspend (senderId: String, groupId: String, beacon: GroupBeacon, stamp: Long, cast: Boolean) -> Boolean =
        { _, _, _, _, _ -> false },
    // A member's own signed rejoin of a group committed ([reconcileGroup]), with whether it was inside the rejoin-rekey
    // floor: the group walkie's cue to hand them its HERE pairwise (`GroupCallManager.onRejoin`, ADR 2026-11.ry36's
    // amendment of 2026-11-27). Post-commit, and never for a third party's roster, which re-adds nobody. Returns at once.
    private val onGroupRejoin: (groupId: String, memberId: String, floored: Boolean) -> Unit = { _, _, _ -> },
    // The talk key [senderId]'s `gtalk` chunks under `kid` open with and the joined session it is for ([handleGroupTalk]):
    // a copy, which the pipeline zeroes once used, or null when the call layer holds none (`GroupCallManager.talkKey`).
    private val groupTalkKey: (senderId: String, kid: Int) -> SessionKey? = { _, _ -> null },
    // The key a group call's lane invite from [senderId] under `kid` opens with ([handleLaneInvite], ADR 2026-12.fc65): the
    // sender's newest key in the joined session, with that session's group, or why there is none
    // (`GroupCallManager.laneKey`). A `Newest` key is a copy the pipeline zeroes once used. The default holds none.
    private val groupLaneKey: (senderId: String, kid: Int) -> LaneKeyLookup = { _, _ -> LaneKeyLookup.NotJoined },
    // A lane invite opened under the sender's newest talk key `kid` of joined session `sid` on `groupId`, validated, and
    // newer than the last taken from that sender ([handleLaneInvite]). Its `k` is zeroed once the hook returns; the call
    // layer copies what it keeps. Returns at once. The default takes nothing: the lane is wired later.
    private val onGroupLaneInvite: suspend (
        senderId: String,
        groupId: String,
        sid: String,
        kid: Int,
        invite: GroupLaneInvite,
    ) -> Unit = { _, _, _, _, _ -> },
    // A group call frame this phone took, after every check: a chunk opened and handed on, a beacon the call took, a lane
    // invite opened (ADR 2026-12.fc65). With how it came: for the lane's uplink and bridges, which carry only such frames.
    // Once per frame (the router's dedup is ahead of it). Returns at once. The default does nothing: the lane is wired later.
    private val onGroupFrameTaken: suspend (
        wire: WireEnvelope,
        env: RelayEnvelope,
        fromNodeId: String,
        onLink: Boolean,
    ) -> Unit = { _, _, _, _ -> },
    // A group walkie chunk's plaintext ([handleGroupTalk]), opened under its speaker's talk key `kid`. The hop is the radio
    // link it came over, null off a long-range plane; kind is that link's transport. The call layer applies its session,
    // member and replay rules (`CallManager.onGroupTalk`) and returns at once.
    private val onGroupCallTalk: suspend (
        senderId: String,
        kid: Int,
        chunk: ByteArray,
        sentAt: Long,
        frameBytes: Int,
        hop: String?,
        kind: TransportKind,
    ) -> Unit =
        { _, _, _, _, _, _, _ -> },
    // Whether this build takes direct links (ADR 2026-10.a5yj; `di/DirectLinkWiring`, `BuildConfig.DIRECT_LINKS`):
    // without it a `link` frame is dropped before it is opened. False by default, so every rig chooses.
    private val linksWired: Boolean = false,
    // A direct link's OFFER or ANSWER ([handleLink]) from an accepted contact over a confirmed session, once its seal
    // opened and its shape and clock passed. The link layer decides what to do with it; the hook returns without
    // waiting, since it runs on this frame's inbound path.
    private val onLinkSignal: (senderId: String, signal: LinkSignal, sentAt: Long, viaRadio: Boolean) -> Unit = { _, _, _, _ -> },
    // A commons' advertised name for its notification title (`CommonsStore.find`), null when the operator
    // set none — the notifier then uses the generic room title.
    commonsTitle: suspend (conversationId: String) -> String? = { null },
    // Every frame that passed verifyInbound, with the hop that handed it to us and its plane — the radio mesh's
    // indirect-reach tracker (MeshManager → RelayedPresence.note, ADR 2026-10.fw8g), which applies its own rule.
    // Presentation only: it sees the frame after the gate and decides nothing about it.
    private val noteVerified: suspend (WireEnvelope, RelayEnvelope, fromNodeId: String, TransportKind) -> Unit =
        { _, _, _, _ -> },
    // The scope configs a sealed CTL_SCOPE_CONFIG writes (docs/SPOOL_PROTOCOL.md §5), inside the ratchet commit that
    // carried it. Over [db] by default, which is what MeshManager and every rig want.
    private val scopeConfigs: ScopeConfigRepository = ScopeConfigRepository(db),
    // Who must prove the node id its link HELLO claims (ADR 2026-11.264w): told each stored profile's capabilities once
    // its commit landed, so a gain of the bit closes every unproven link claiming the id (R4). Null in a rig.
    private val linkClaims: LinkClaims? = null,
    // The presence keys a sealed CTL_PRESENCE_KEY stores (ADR 2026-11.xp6d), inside the ratchet commit that opened it.
    // Over [db] by default, which is what MeshManager and every rig want.
    private val presenceKeys: PresenceKeyRepository = PresenceKeyRepository(db),
    // Each stored profile's capabilities, after its commit: the presence-key engine re-reconciles a linked peer whose
    // profile just gained `CAP_BLIND_ADVERT` (MeshManager → PresenceKeyEngine.onCapabilities). The default ignores them.
    private val onProfileCapabilities: (nodeId: String, capabilities: Long?) -> Unit = { _, _ -> },
    // The carrier budget ([CARRIER_BLOB_BUDGET_BYTES]); `mesh/lab` shrinks it to fill it with a few pictures.
    private val carrierBlobBudgetBytes: Long = CARRIER_BLOB_BUDGET_BYTES,
    // Read receipts (ADR 2026-11.z6jw): the read bits and owed riders the instant DM receipt carries — MeshManager's
    // `ReadSync`. The rigs' default reads nothing, so their receipts are byte-identical to before.
    private val reads: ReadRiding = ReadRiding.NONE,
    // The requests to add someone back (ADR 2026-11.sc3w): a marked intro from a sender whose DM is not accepted records
    // one, post-commit. Null in a rig that keeps none, which records nothing.
    private val contactRequests: ContactRequests? = null,
    // The ThumbHashes delivered messages carried (ADR 2026-11.sv25), keyed by sender and id, written only after the row
    // they decorate is committed as that sender's ([keepThumb]). MeshManager hands the app's one store; a rig's own.
    private val previewThumbs: PreviewThumbs = PreviewThumbs(),
    // Post-quantum (ADR 2026-11.d97g, the pqxdh contract §4 and §8): the pins and frames a `pqkeys` frame writes, over [db]
    // by default like [scopeConfigs]; whether this build's post-quantum is on (`PostQuantumSwitch.isOn`, false in every
    // rig, which then keeps and pins nothing); the keep set (contract §5, revision 4: accepted and not blocked, never
    // `mayAnswer`); and a hook told each pin after its commit (the switch's "can't turn off" rule).
    private val pqKeys: PeerPqRepository = PeerPqRepository(db),
    private val pqOn: () -> Boolean = { false },
    private val pqKeepSet: suspend () -> PqKeepSet = { PqKeepSet.NONE },
    private val onPqKeysPinned: (nodeId: String, version: Long, firstPin: Boolean) -> Unit = { _, _, _ -> },
    // A classical init (or v1 DM) refused from a locked peer this phone is not ready toward (the pqxdh contract §5, revision
    // 8): raise one post-quantum want for that peer (MeshManager's one-off want set, asked only while it is kept, revision
    // 37; cleared on pin). Raised again by each not-ready retry, and ended by [onDowngradeWantEnded] once nothing is owed
    // to the peer (revision 42: the want lives with its debt).
    private val onDowngradeWant: (nodeId: String) -> Unit = {},
    // No downgrade reset is owed to the peer any more ([owedDowngrades]: settled, expired, evicted or forgotten): its
    // one-off want ends (the pqxdh contract §5, revision 42).
    private val onDowngradeWantEnded: (nodeId: String) -> Unit = {},
    // Our reset's ask went again under an adopted post-quantum root ([askResetAgain], contract §8, revision 42): the peer
    // runs the same reset arm a held restore reset would start, so MeshManager ends that hold.
    private val onResetAskedAgain: (nodeId: String) -> Unit = {},
    // The kind rule took a peer's post-quantum init over our own classical one (contract §8, revision 1): re-seal our
    // unacked DMs to it authored at or after [since] (our clock, the abandoned init's), which the locked peer refused.
    private val resealSince: suspend (peerId: String, since: Long) -> Unit = { _, _ -> },
    // Message edits (ADR 2026-12.awwd): an edit that landed before its original, held until the original's row is written,
    // and every edit frame opened, per sender, which the pre-decrypt gate reads in place of a row. Over [db] by default,
    // which is what MeshManager and every rig want.
    private val pendingEdits: PendingEditRepository = PendingEditRepository(db),
    private val editSeen: EditSeenRepository = EditSeenRepository(db),
) {
    // The title and avatar a notification wears, resolved from the conversation alone — the resolver the
    // conversation shortcuts share, so a refreshed shortcut and the next notification agree (ADR 2026-10.jbsa).
    private val conversationFaces = ConversationFaces(groups, peers, blobs, commonsTitle)

    // The lane invites taken and held per sender ([handleLaneInvite]); in memory, as the call session is.
    private val laneInbox = GroupLaneInbox()

    // The threshold-one resets to peers kept only through a group (the pqxdh contract §8, revision 16): one budget for all.
    private val groupOnlyResets = PqResetBudget(GROUP_ONLY_RESETS_PER_HOUR)

    // The floor on F4's owed reset ([oweResetOnRemnant]): once per remnant init ephemeral, once per peer per 6 h, in memory.
    private val remnantResets = PqRemnantResets()

    // The signed frames refused as a downgrade: counted once each (F5), and each settled or deferred ([onDowngradeRefused]).
    private val refusedFrames = PqRefusedFrames(REFUSED_FRAME_SENDERS, REFUSED_FRAMES_PER_SENDER)

    // Per sender, the latest refused frame whose reset is owed (deferred, [onDowngradeRefused]): what the pin and the tick
    // retry without a copy. In memory, bounded (group-only senders out first), a day at most.
    // The refused frame, or F4's remnant with its init stamp as the entry's [PqOwedResets.Entry.stamp] (oweResetOnRemnant).
    private val owedDowngrades = PqOwedResets<RelayEnvelope>(MAX_OWED_DOWNGRADES)

    /**
     * A pulled blob just landed (the [BlobExchange] `onObtained` hook): attribute it to whoever advertised
     * it — a peer's avatar, a group's photo — and, if a stored message names it, run [describeHeldAttachment]
     * with the key and MIME that row gives it. The three are order-independent and each is a no-op when the hash
     * isn't theirs. This is the wrapper [MeshManager] wires as `blobExchange`'s onObtained callback.
     */
    suspend fun onObtained(hash: String) {
        adoptAdvertisedAvatar(hash)
        settleArrivedGroupPhoto(hash)
        describeHeldAttachment(hash, messages.attachmentKeyForHash(hash), messages.attachmentMimeForHash(hash))
    }

    /**
     * Delivers one first-seen frame. [kind] is the radio it arrived over (stamped by the composite transport;
     * [TransportKind.Other] for a replay with no radio, e.g. `MeshManager.replayCustodiedGroupFrames`), read
     * only to record the delivery plane — see [planeOf].
     */
    suspend fun onDeliver(
        wire: WireEnvelope,
        env: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind = TransportKind.Other,
        // It came in on a link, so [fromNodeId] is that link's peer ([InboundFrame.onLink]). Only the router's link
        // deliveries say so; a replay, a spool pull and every off-link plane leave it false.
        onLink: Boolean = false,
        // That link proved [fromNodeId] ([InboundFrame.proven]): custody then counts it as the frame's source.
        proven: Boolean = false,
    ) {
        // Strict authentication gate: a flooded frame that isn't signed by the key its senderId binds
        // to is dropped (not delivered locally). We still return normally so MeshRouter relays it
        // onward — other peers verify independently, and we don't become a propagation black hole.
        if (!verifyInbound(env, wire, fromNodeId, kind, onLink)) return
        noteVerified(wire, env, fromNodeId, kind)
        // Carry every floodable frame we see — store-and-forward, so we can re-offer it to a neighbor
        // that joins later. That includes a DM addressed to US: with sealed receipts nobody vaccine-
        // purges (a carrier can't read them), so the delivered DM stays live in every carrier's digest
        // for its full TTL — if the recipient didn't hold it too, every digest exchange would re-cue a
        // re-serve of a frame we already delivered, and each copy past a SeenSet lapse would reach the
        // exists-gate. Holding our own copy is what makes digests converge; a cleartext ack still
        // purges it right back out (see acknowledge's self-vaccinate). Group messages are carried for
        // members who may be offline whether or not we're a member; broadcast + cleartext metadata
        // frames back-fill ambient state. Runs before handleChat returns early and before the router
        // schedules the relay, so the copy is durable pre-flood. A point-to-point frame (relay = false) is
        // otherwise delivered to its addressee and stops — it is *addressed*, so nobody else is meant to hold
        // it (a broadcast/group delivery tick, a sealed ctl DM). A `profile` is the one custodial type that
        // arrives in that wrapper without being addressed to anyone: it names no recipient and no group, it
        // is ambient state every node is meant to hold, and it self-certifies on its own in-band key — so it
        // is custodied wherever it is delivered from. Today that means `KeyExchange.serve`, which answers a
        // keyreq point-to-point by design; without this the requester pinned the key but stored nothing, its
        // router had marked the id seen, and the holder's custody re-serve was deduped for the rest of the
        // SeenSet window — the three digests disagreed for up to eleven minutes after every key request, and
        // the cue plane raised a reconcile with nothing to transfer (ADR 2026-09.7bu7, issue #49).
        if (env.isStorable() && (wire.relay || env.type == FrameType.PROFILE)) {
            forwardSync.onSeen(wire, env, ForwardStore.ORIGIN_RELAY, from = fromNodeId, fromProven = proven && onLink, fromLink = onLink)
        }
        // Multi-hop coordination-plane fan-out: re-fan a small flood frame to our own neighbors so it spreads
        // across the mesh at message-plane speed (no data path), not just one hop from the originator. onDeliver
        // runs once per first-seen frame (MeshRouter gates on its SeenSet), so each node re-fans it exactly once
        // and the echo dies out — no storm; fastFanout size-gates, so anything too big just no-ops. Only flood
        // frames re-fan; a point-to-point frame (relay = false, e.g. a broadcast receipt) reaches its addressee
        // and goes no further.
        if (wire.relay && shouldFastFanout(env)) transport.fastFanout(wire)
        // The targeted sibling ([shouldFastSend]): a bridge node hands a sealed DM-form frame straight to its
        // addressee over the coordination plane, so a pair joined only through us converges at message-plane
        // speed instead of waiting on our own NDP. Same once-per-first-seen discipline as the fan-out above,
        // so the echo dies out; the `!= fromNodeId` guard is the split horizon — never bounce a frame back at
        // the hop that just handed it to us.
        if (wire.relay) {
            env.recipientId?.let { if (shouldFastSend(env) && it != fromNodeId) transport.fastSend(wire, Peer(it)) }
        }
        // No long-range sibling: the LoRa plane airs only its own user's frames (ADR 2026-10.rp3s), and since ADR
        // 2026-10.x9fa our own DMs leave it as compact pair-sealed unicasts offered by MeshManager, never as this frame.
        // Completes the no-throw contract: a per-type handler must NEVER throw out of onDeliver. The router
        // schedules the relay only *after* this returns, so an escape would silently stop this node forwarding
        // the frame (a propagation black hole). verifyInbound/decrypt are already guarded individually; this
        // backstops every remaining handler — notably deliverChat's on-device moderation classify(), the runtime
        // sibling of the model-load gap fixed in e18b1f4 (a corrupt/failed classify would otherwise crash both
        // delivery and the shared block-on-send path). A swallowed error is logged (it's a should-never-happen bug
        // path). It is not healed by a re-serve: the custody capture above already ran, so our digest folds the
        // frame and no peer offers it again. A caller's cancellation is rethrown rather than logged here, and the
        // router's own deliveries never see one (ADR 2026-10.f82h).
        runCatchingUnlessCancelled { dispatchByType(env, wire, fromNodeId, kind, onLink, proven) }
            .onFailure { Log.w(TAG, "handler error on ${env.type} ${env.id} from ${env.senderId}: ${it.message}") }
    }

    /**
     * The unsigned blob traffic, all point-to-point on the link it came in on: a neighbour's ask, the holder query and its
     * answer (ADR 2026-10.6e5t), the receiver's progress report and the asker's cancel (ADR 2026-10.nsr7). [verifyInbound]
     * let it through only from a link whose peer is its sender (ADR 2026-11.264w), so [fromNodeId] is the party.
     */
    private suspend fun handleBlobFrame(
        env: RelayEnvelope,
        fromNodeId: String,
        plane: DeliveryPlane,
    ) {
        when (env.type) {
            FrameType.BLOB_REQ -> {
                decodeCounted<BlobReqContent>(env.payload)?.let { req ->
                    blobExchange.onRequest(
                        req.hash,
                        fromNodeId,
                        req.offset,
                        fastOnly = req.fastOnly == true,
                        pull = req.pull,
                        until = req.until,
                    )
                }
                metrics.onBlobAskHandled()
            }

            FrameType.BLOB_HAVE -> {
                decodeCounted<BlobHaveContent>(env.payload)?.let { blobExchange.onHaveQuery(it.hashes, fromNodeId, env.id) }
            }

            FrameType.BLOB_PROGRESS -> {
                decodeCounted<BlobProgressContent>(env.payload)?.let { blobExchange.onProgressReport(it, fromNodeId) }
            }

            FrameType.BLOB_CANCEL -> {
                decodeCounted<BlobCancelContent>(env.payload)?.let { blobExchange.onCancel(it.hash, fromNodeId) }
            }

            else -> {
                // Only an answer that came in on a phone radio or a contact's direct link proves a hold (ADR 2026-10.vy27,
                // a5yj): the exchange reads the plane's `provesHold` and records the proof under it.
                decodeCounted<BlobHasContent>(env.payload)?.let { blobExchange.onHaveAnswer(it, fromNodeId, plane) }
            }
        }
    }

    /**
     * [WireCodec.decodeChecked], counting a payload that won't decode, or holds text that isn't UTF-8, as
     * [DropReason.PAYLOAD_DECODE_FAILED] — once per frame, where its handler reads it after [verifyInbound] (and a
     * profile's in-band key, which the verify itself needs). A re-read of a payload already counted, and the carry gate,
     * which runs before any signature check, use the uncounted [WireCodec.decodeChecked], so carried traffic and
     * unsigned junk don't swamp the count a port's regressed encoder should show in Diagnostics (AND-12).
     */
    private inline fun <reified T> decodeCounted(payload: ByteArray): T? =
        WireCodec.decodeChecked<T>(payload).also { if (it == null) metrics.onDropped(DropReason.PAYLOAD_DECODE_FAILED) }

    /**
     * Routes a verified inbound frame to its type handler. A plain `when` over the type string: an unknown
     * future type that decoded (the discriminator is a string, so it doesn't throw) hits `else` — not
     * delivered locally, but the router still relays it verbatim, so an old build is never a black hole for
     * a frame type it doesn't understand.
     */
    private suspend fun dispatchByType(
        env: RelayEnvelope,
        wire: WireEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean = false,
        // The link that delivered it proved [fromNodeId] ([InboundFrame.proven]): read by a direct link's signal and by the
        // key exchange's post-quantum answer (only a proven asker may be answered as kept).
        proven: Boolean = false,
    ) {
        // What the source's *plane* is read for: a delivery receipt records which plane it reached us on, so the
        // ✓✓ can say how the message got there (MessageEntity.receivedVia), and a holder's answer to a proof query
        // proves a hold only over a short-range link (ADR 2026-10.vy27). Carry, relay and convergence stay
        // plane-blind, as ADR 019 requires.
        val plane = planeOf(fromNodeId, kind)
        when (env.type) {
            FrameType.CHAT -> {
                handleChat(env, plane, signed = wire.sig.isNotEmpty(), source = InboundFrame(wire, env, fromNodeId, kind, onLink))
            }

            FrameType.GROUP_UPDATE -> {
                handleGroupUpdate(env)
            }

            FrameType.GROUP_LEAVE -> {
                handleGroupLeave(env)
            }

            FrameType.PROFILE -> {
                handleProfile(env, wire)
            }

            FrameType.RECEIPT -> {
                handleReceipt(env, plane)
            }

            FrameType.REACTION -> {
                handleReaction(env)
            }

            FrameType.BLOB_REQ, FrameType.BLOB_HAVE, FrameType.BLOB_HAS, FrameType.BLOB_PROGRESS, FrameType.BLOB_CANCEL -> {
                handleBlobFrame(env, fromNodeId, plane)
            }

            FrameType.KEY_REQ, FrameType.PQKEYS -> {
                handleKeyFrame(env, wire, fromNodeId, proven)
            }

            FrameType.TYPING -> {
                handleTyping(env)
            }

            // A commons post reaches this device through the spool plane's own door ([deliverCommonsPost]),
            // never a radio: a copy met on a link is a stray (a member re-flooding by hand) and is relayed
            // like any unknown type by the router and delivered by nobody. Named so the `else` below stays
            // for types nobody has minted yet.
            FrameType.COMMONS -> {}

            FrameType.TALK, FrameType.LINK, FrameType.GROUP_CALL, FrameType.GROUP_TALK -> {
                handleRawSealed(env, wire, fromNodeId, plane, kind, onLink, proven)
            }

            else -> {}
        }
    }

    /**
     * The key exchange's two frames: a neighbour's `keyreq`, whose post-quantum wants (the pqxdh contract §5) are read up to
     * [KeyReqContent.MAX_PQ_WANTS] whatever was written, and a `pqkeys` frame ([handlePqKeys]).
     */
    private suspend fun handleKeyFrame(
        env: RelayEnvelope,
        wire: WireEnvelope,
        fromNodeId: String,
        // The link proved [fromNodeId] ([InboundFrame.proven]): only then may its post-quantum asks be answered as a kept
        // peer's (the pqxdh contract §5, revision 12; an unproven HELLO id is a claim, #232).
        proven: Boolean,
    ) {
        if (env.type == FrameType.PQKEYS) return handlePqKeys(env, wire)
        decodeCounted<KeyReqContent>(env.payload)?.let {
            keyExchange.onRequest(it.nodeIds, it.pq?.take(KeyReqContent.MAX_PQ_WANTS), fromNodeId, proven)
        }
    }

    /**
     * The types sealed raw and never custodied: a walkie chunk ([handleTalk]) and a direct link's signal ([handleLink]), on
     * the DM ratchet, and the group walkie's key beacon ([handleGroupCall]) and chunk ([handleGroupTalk]).
     */
    @Suppress("LongParameterList") // the frame and each fact about how it arrived
    private suspend fun handleRawSealed(
        env: RelayEnvelope,
        wire: WireEnvelope,
        fromNodeId: String,
        plane: DeliveryPlane,
        kind: TransportKind,
        onLink: Boolean,
        proven: Boolean,
    ) {
        val hop = fromNodeId.takeIf { plane.shortRange }
        when (env.type) {
            FrameType.LINK -> {
                handleLink(env, LinkSignalLane.of(wire, env, fromNodeId, kind, onLink, sealed = proven))
            }

            // A beacon addressed to one member is the pairwise form; one addressed to nobody, the group's.
            FrameType.GROUP_CALL -> {
                when {
                    !groupWalkieWired -> Unit
                    env.recipientId != null -> handlePairwiseBeacon(env, wire, plane)
                    else -> if (handleGroupCall(env, wire, plane)) onGroupFrameTaken(wire, env, fromNodeId, onLink)
                }
            }

            FrameType.GROUP_TALK -> {
                if (groupWalkieWired && handleGroupTalk(env, wire, hop, kind)) onGroupFrameTaken(wire, env, fromNodeId, onLink)
            }

            else -> {
                handleTalk(env, frameBytes = wire.signed.size, hop = hop, kind = kind)
            }
        }
    }

    /**
     * One walkie chunk (docs/VOICE_CALLS.md §3.11): a [FrameType.TALK] frame addressed to us, its payload a [TalkSeal]
     * (or a [ChatContent], for a header that form cannot carry). Unsigned over the radios by design, so the ratchet's
     * AEAD is what authenticates it: nothing acts on it before it opens. The copy a spool casts (§2.7) is signed, and the
     * signed door has verified it by now, but a failed open is never a reset trigger either way: a chunk is live or lost,
     * a raced or duplicated one fails to open as a matter of course, and that must not cost the pair its session. Opened
     * and committed like any DM, from an accepted contact only, and its plaintext handed to the call layer. Never
     * custodied ([onDeliver] carries custodial types alone), never acked, and never a message.
     */
    @Suppress("ReturnCount") // a ladder of refusals ahead of the one hand-off
    private suspend fun handleTalk(
        env: RelayEnvelope,
        frameBytes: Int,
        hop: String?,
        kind: TransportKind,
    ) {
        val me = identity.nodeId()
        if (env.group != null || env.recipientId != me || env.senderId == me) return
        if (env.senderId in settings.blockedNodeIds.first() || !isAccepted(env.senderId, me)) return
        val sealed = talkSealOf(env.payload)
        if (sealed == null) {
            metrics.onDropped(DropReason.RATCHET_BAD_HEADER)
            return
        }
        val peerIkPub = pinnedDhKey(env.senderId) ?: return
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, me)
        val now = System.currentTimeMillis()
        val peek = ratchet.peekOpen(me, env.senderId, peerIkPub, sealed.header, sealed.nonce, sealed.ct, aad, now)
        if (peek !is RatchetEngine.OpenOutcome.Opened) return onRatchetFailure(env, peek, me, now, authenticated = false, source = null)
        val committed =
            db.withWriteTransaction { ratchet.commitOpen(me, env.senderId, peerIkPub, sealed.header, sealed.nonce, sealed.ct, aad, now) {} }
        if (!committed) return
        onPeerFrameOpened(env.senderId, sealed.header.init?.eph, sealed.header.flags and RatchetHeader.FLAG_RESET != 0)
        onCallTalk(env.senderId, peek.plaintext, env.sentAt, frameBytes, hop, kind)
    }

    /** A talk frame's seal: the ratchet header, the nonce (v2 only; v3 derives it) and the ciphertext. */
    private class TalkSealed(
        val header: RatchetHeader,
        val nonce: ByteArray?,
        val ct: ByteArray,
    )

    private fun talkSealOf(payload: ByteArray): TalkSealed? {
        TalkSeal.decode(payload)?.let { (r, ct) -> return TalkSealed(r, null, ct).takeIf { r.init?.pq == null } }
        val enc =
            WireCodec
                .decodePayload<ChatContent>(payload)
                ?.enc
                // Never v4: a talk chunk rides unsigned over the radio, and no unsigned frame may carry an init (the pqxdh
                // contract §6); the sender seals none while its post-quantum init is unconfirmed.
                ?.takeIf {
                    EncEnvelope.isDmRatchetVersion(
                        it.v,
                    ) && it.v != EncEnvelope.VERSION_DM_PQ && it.g == null && nonceShapeValid(it)
                }
        val r = enc?.r ?: return null
        if (!pqShapeValid(enc)) return null
        return TalkSealed(r, carriedNonce(enc), enc.ct)
    }

    /**
     * A group walkie speaker's key beacon (`gcall`, the group mesh call's Phase 1): its own path, never
     * [decryptAndDeliverGroup]'s, so no failure here feeds [onGroupRatchetFailure], a key request or a reset (#218), and no
     * row, roster, request or seed is ever written. Acted on only when this phone holds the group (a row not left), the
     * sender is one of its current members — never a departed one — not blocked, accepted and not us. The envelope's
     * [GroupInfo] names the group alone (its members are empty by design) and is never read as a roster. A beacon whose
     * signed `sentAt` is more than [GroupCallManager.FRESH_MS] (a minute) from this phone's clock, either way, is refused
     * before the peek ([groupWalkieFresh]): the stamp orders the speaker's keys in the call layer and sets the first stamp
     * its replay floor counts from, so a re-aired beacon older than a minute must never reach it.
     *
     * The seal is the group's sender-key ratchet under [GroupTalkSeal.beaconAad], sealed once per (join, kid, phase) and
     * re-sent verbatim, so the same ciphertext arrives every 20 s under fresh envelopes. A `CTL_GROUP_TALK_KEY` is decided
     * on the lock-free peek and **never committed**: the call layer takes a key only for the session this phone has joined,
     * and a beacon that opened and committed while it had not (or before it left and joined again) would read as
     * `DUPLICATE` for the rest of the speaker's join, so the phone would never hear them. Left uncommitted, every copy
     * opens; the call layer keeps a key once (idempotent by kid) and orders each member's beacons by their stamp. Every
     * well-shaped beacon, here or leave, for a session this phone is in or not, goes to [onGroupBeacon] (ADR 2026-11.ry36:
     * a session it is not in is an offer); one that breaks the shape ([beaconOf]) is counted as
     * [DropReason.GROUP_CALL_MALFORMED] and goes nowhere. Anything else sealed in a beacon commits its chain step inside
     * the transaction (transaction outer, ratchet mutex inner) and delivers nothing. Every failure is a bare drop, counted
     * only for a group this phone holds.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod") // a ladder of refusals ahead of the one hand-off, and the invite's branch
    private suspend fun handleGroupCall(
        env: RelayEnvelope,
        wire: WireEnvelope,
        plane: DeliveryPlane,
    ): Boolean {
        val groupId = beaconGroupOf(env, wire) ?: return false
        val now = clock()
        if (!groupWalkieFresh(env, now)) return false
        // A lane invite (ADR 2026-12.fc65) is its own form, told by its first byte before the beacon's decode.
        if (GroupLaneSeal.claims(env.payload)) return handleLaneInvite(env, groupId, plane)
        val enc = WireCodec.decodeChecked<ChatContent>(env.payload)?.enc
        val header = enc?.g
        if (enc == null || header == null || enc.v != EncEnvelope.VERSION_RATCHET) {
            metrics.onDropped(DropReason.GROUP_CALL_UNOPENED)
            return false
        }
        val aad = GroupTalkSeal.beaconAad(env.senderId, groupId)
        val peek = groupRatchet.peekOpen(groupId, env.senderId, header, enc.nonce, enc.ct, aad, now)
        // The plaintext holds the key: zeroed once decoded, the decoded copy in the finally below.
        val plain =
            (peek as? GroupRatchetEngine.OpenOutcome.Opened)?.let { o ->
                MessageContent.decode(o.plaintext).also { o.plaintext.fill(0) }
            }
        if (plain == null || !plain.isSupported()) {
            metrics.onDropped(DropReason.GROUP_CALL_UNOPENED)
            Log.w(TAG, "drop group call ${env.id.take(ID_CHARS)}: ${if (plain == null) peek else "unsupported content"}")
            return false
        }
        val key = plain.gt
        if (plain.ctl != MessageContent.CTL_GROUP_TALK_KEY || key == null) {
            // Not the beacon's one content: the chain step commits, nothing is delivered and no row is written.
            db.withWriteTransaction { groupRatchet.commitOpen(groupId, env.senderId, header, enc.nonce, enc.ct, aad, now) {} }
            return false
        }
        val took =
            try {
                // One meaning per form: a group-sealed beacon names its group in the envelope, never inside the seal.
                val beacon = beaconOf(key).takeIf { key.g == null }
                if (beacon == null) {
                    metrics.onDropped(DropReason.GROUP_CALL_MALFORMED)
                    Log.w(TAG, "drop group call ${env.id.take(ID_CHARS)}: malformed beacon (phase ${key.ph}, ${key.k.size} key bytes)")
                    return false
                }
                // A HERE's cast flag (ADR 2026-12.f92p): absent, as on every earlier build's HERE, reads as false.
                onGroupBeacon(env.senderId, groupId, beacon, env.sentAt, beacon.phase == GroupBeacon.HERE && key.c == true)
            } finally {
                key.k.fill(0)
            }
        if (took) retryHeldLaneInvite(env.senderId, groupId)
        return took
    }

    /**
     * A group walkie HERE sealed to this phone alone (ADR 2026-11.ry36's amendment of 2026-11-27): a signed `gcall`
     * addressed to us with no group, its payload a v2 DM envelope on the pair's ratchet whose `CTL_GROUP_TALK_KEY` names
     * the group inside the seal ([GroupTalkKeyPayload.g]). A member sends one to a member who came back past the call's
     * rekey budget, who opens none of its group-sealed HEREs (`MeshManager.sendGroupTalkKeyTo`). Taken as [handleTalk]
     * takes a chunk, in this order:
     *  - **Before any open:** addressed to us by someone else, signed (the unsigned door never admits this type), off a
     *    phone radio (a sender sends one on its radios alone, so a direct link's or a spool's copy is a stray), within
     *    [GroupCallManager.FRESH_MS] of our clock ([groupWalkieFresh]), the named v2 DM form, and a plain header — no init,
     *    no reset flag — since a sender seals one only under its confirmed session.
     *  - **The open:** the lock-free peek, then the commit (transaction outer, ratchet mutex inner). A failed open is a bare
     *    drop counted [DropReason.GROUP_CALL_UNOPENED]: never [onRatchetFailure], so never reset evidence, a held reset or
     *    a key request (#218), and nothing is written. A re-aired copy reads as a consumed index and drops the same way.
     *  - **After the commit:** a talk key naming a group, in canonical form, that this phone holds and has not left (else
     *    dropped uncounted: no group of ours, and nothing is ever created from it, #281); the beacon's shape, a HERE alone
     *    ([DropReason.GROUP_CALL_MALFORMED]); and the group beacon's own gate, by this phone's roster — the sender a current,
     *    accepted, unblocked member, the thread accepted ([DropReason.GROUP_CALL_REFUSED]). Never `vetRoster`'s founding
     *    rule: nothing here is a roster (#364).
     *
     * Then [onGroupBeacon], attributed to the frame's signed sender alone and stamped with its signed `sentAt`, exactly as
     * a group HERE: an offer, or the sender's key for the joined session. The key is zeroed once it returns. No message row,
     * no custody, no ack.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod") // a ladder of refusals ahead of the one hand-off
    private suspend fun handlePairwiseBeacon(
        env: RelayEnvelope,
        wire: WireEnvelope,
        plane: DeliveryPlane,
    ) {
        val me = identity.nodeId()
        if (!pairwiseBeaconForUs(env, wire, plane, me)) return
        val now = clock()
        if (!groupWalkieFresh(env, now)) return
        // Blocked or not accepted: refused before the open, as a DM chunk is (handleTalk), so nobody the user blocked moves
        // this phone's ratchet with it. The group's own gate ([beaconSenderAdmitted]) needs `g`, so it follows the commit.
        if (env.senderId in settings.blockedNodeIds.first() || !isAccepted(env.senderId, me)) {
            metrics.onDropped(DropReason.GROUP_CALL_REFUSED)
            return
        }
        val enc = pairwiseSealOf(env.payload)
        val header = enc?.r
        if (enc == null || header == null) {
            metrics.onDropped(DropReason.GROUP_CALL_UNOPENED)
            return
        }
        val peerIkPub = pinnedDhKey(env.senderId) ?: return
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, me)
        val peek = ratchet.peekOpen(me, env.senderId, peerIkPub, header, enc.nonce, enc.ct, aad, now)
        if (peek !is RatchetEngine.OpenOutcome.Opened) {
            metrics.onDropped(DropReason.GROUP_CALL_UNOPENED)
            Log.w(TAG, "drop pairwise group call ${env.id.take(ID_CHARS)}: $peek")
            return
        }
        val committed = db.withWriteTransaction { ratchet.commitOpen(me, env.senderId, peerIkPub, header, enc.nonce, enc.ct, aad, now) {} }
        if (!committed) {
            peek.plaintext.fill(0)
            return
        }
        onPeerFrameOpened(env.senderId, null, false)
        val key =
            MessageContent
                .decode(peek.plaintext)
                .also { peek.plaintext.fill(0) }
                ?.takeIf {
                    it.ctl ==
                        MessageContent.CTL_GROUP_TALK_KEY
                }?.gt
        if (key == null) return
        try {
            val groupId = key.g?.takeIf { Conversations.isGroupId(it) } ?: return
            if (groups.find(groupId)?.takeIf { !it.left } == null) return
            val beacon = beaconOf(key)?.takeIf { it.phase == GroupBeacon.HERE }
            if (beacon == null) {
                metrics.onDropped(DropReason.GROUP_CALL_MALFORMED)
                Log.w(TAG, "drop pairwise group call ${env.id.take(ID_CHARS)}: malformed (phase ${key.ph}, ${key.k.size} key bytes)")
                return
            }
            if (!beaconSenderAdmitted(env.senderId, groupId, me)) return
            // Never a cast flag: the pairwise form carries none, and a copy that sets one is read as false.
            if (onGroupBeacon(env.senderId, groupId, beacon, env.sentAt, false)) retryHeldLaneInvite(env.senderId, groupId)
        } finally {
            key.k.fill(0)
        }
    }

    /**
     * A group call's lane invite (experimental, ADR 2026-12.fc65): a `gcall` that names its group, whose payload is
     * [GroupLaneSeal]'s form rather than a beacon's. Reached from [handleGroupCall] alone, once the beacon's own gate
     * ([beaconGroupOf]: a group this phone holds and has not left, accepted, the signed sender a current, accepted,
     * unblocked member and not us) and freshness ([groupWalkieFresh]) passed; never from the pairwise branch, and never
     * near a ratchet, so nothing here is reset evidence, a key request or a row. Then:
     *  - **The key** is the sender's newest talk key this phone holds for the session it joined ([groupLaneKey]), by the
     *    clear kid. Joined to no session, or the kid an older one of the sender's: dropped uncounted (a member not in the
     *    call hears every invite). A kid not held yet: held, one per sender, and tried again when that sender's key
     *    arrives ([retryHeldLaneInvite]).
     *  - **The open** ([openLaneInvite]): the key's session must be of the group the frame names, the invite newer than
     *    the last taken from the sender in that session ([GroupLaneInbox]), the seal must open and the invite validate.
     *
     * Then [onGroupLaneInvite]. Its failures count [DropReason.GROUP_LANE_UNOPENED] and [DropReason.GROUP_LANE_MALFORMED],
     * never a beacon's reasons, which an older build counts for every invite.
     *
     * First of all, an invite that came off a spool ([plane] [DeliveryPlane.Internet], a cast) is dropped, counted
     * [DropReason.GROUP_LANE_FROM_SPOOL], before the kid is read, held or tried and before [GroupLaneInbox] records its
     * stamp (ADR 2026-12.f92p): a phone the radios cannot reach cannot join the Wi-Fi Direct group it names, no sender
     * casts one, and a cast copy taken first would spend the sender's `sentAt` in the inbox ahead of the radio copy.
     */
    private suspend fun handleLaneInvite(
        env: RelayEnvelope,
        groupId: String,
        plane: DeliveryPlane,
    ): Boolean {
        if (plane == DeliveryPlane.Internet) {
            metrics.onDropped(DropReason.GROUP_LANE_FROM_SPOOL)
            return false
        }
        val kid = GroupLaneSeal.header(env.payload)
        if (kid == null) {
            metrics.onDropped(DropReason.GROUP_LANE_MALFORMED)
            return false
        }
        return when (val key = groupLaneKey(env.senderId, kid)) {
            is LaneKeyLookup.Newest -> {
                openLaneInvite(env.id, env.senderId, env.sentAt, groupId, kid, env.payload, key)
            }

            LaneKeyLookup.Unknown -> {
                laneInbox.hold(env.senderId, GroupLaneInbox.Held(env.id, env.sentAt, groupId, kid, env.payload))
                false
            }

            // Not in the call, or an invite under a key the sender has replaced: nothing to take, nothing to count.
            LaneKeyLookup.Outlived, LaneKeyLookup.NotJoined -> {
                false
            }
        }
    }

    /**
     * The lane invite held from [senderId] ([handleLaneInvite]), tried once more now that a beacon gave the joined session
     * one of its keys: only for the [groupId] that beacon passed the gate for, while its signed stamp is still within
     * [GroupCallManager.FRESH_MS] of our clock, and only under the sender's newest key. Taken out either way: a held invite
     * is tried once, and the next beacon round brings a fresh one.
     */
    private suspend fun retryHeldLaneInvite(
        senderId: String,
        groupId: String,
    ) {
        val held = laneInbox.release(senderId) ?: return
        val now = clock()
        if (held.groupId != groupId || held.sentAt !in now - GroupCallManager.FRESH_MS..now + GroupCallManager.FRESH_MS) return
        val key = groupLaneKey(senderId, held.kid) as? LaneKeyLookup.Newest ?: return
        openLaneInvite(held.frameId, senderId, held.sentAt, groupId, held.kid, held.payload, key)
    }

    // [handleLaneInvite]'s open under [key], the sender's newest; the key and the invite's secret are zeroed before it returns.
    @Suppress("LongParameterList", "ReturnCount") // the frame's bound fields; a ladder of refusals ahead of the one hand-off
    private suspend fun openLaneInvite(
        frameId: String,
        senderId: String,
        sentAt: Long,
        groupId: String,
        kid: Int,
        payload: ByteArray,
        key: LaneKeyLookup.Newest,
    ): Boolean {
        try {
            if (key.groupId != groupId) {
                metrics.onDropped(DropReason.GROUP_LANE_UNOPENED)
                return false
            }
            if (!laneInbox.admits(senderId, key.sid, sentAt)) return false
            val invite = GroupLaneSeal.open(key.k, key.sid, groupId, frameId, senderId, sentAt, payload)
            if (invite == null) {
                metrics.onDropped(DropReason.GROUP_LANE_UNOPENED)
                Log.w(TAG, "drop group lane invite ${frameId.take(ID_CHARS)}: did not open")
                return false
            }
            try {
                if (invite.validated() == null) {
                    metrics.onDropped(DropReason.GROUP_LANE_MALFORMED)
                    Log.w(TAG, "drop group lane invite ${frameId.take(ID_CHARS)}: malformed")
                    return false
                }
                laneInbox.take(senderId, key.sid, sentAt)
                onGroupLaneInvite(senderId, groupId, key.sid, kid, invite)
                return true
            } finally {
                invite.k.fill(0)
            }
        } finally {
            key.k.fill(0)
        }
    }

    /**
     * The call layer's [GroupBeacon] for an opened [key], or null for one that breaks the beacon's shape (ADR 2026-11.ry36):
     * a session id [FrameId.toBytesOrNull] refuses (the chunk's nonce and the call surfaces key on a canonical id), a here
     * whose key is not [GroupTalkKeyPayload.KEY_BYTES], a leave that carries any key, or a phase this build does not know.
     * A here's beacon shares [key]'s bytes, which the caller zeroes once the call layer has returned.
     */
    private fun beaconOf(key: GroupTalkKeyPayload): GroupBeacon? {
        if (FrameId.toBytesOrNull(key.sid) == null) return null
        return when {
            key.ph == GroupTalkKeyPayload.PHASE_HERE && key.k.size == GroupTalkKeyPayload.KEY_BYTES -> {
                GroupBeacon(
                    key.sid,
                    GroupBeacon.HERE,
                    key.kid,
                    key.k,
                )
            }

            key.ph == GroupTalkKeyPayload.PHASE_LEAVE && key.k.isEmpty() -> {
                GroupBeacon(key.sid, GroupBeacon.LEAVE, key.kid, null)
            }

            else -> {
                null
            }
        }
    }

    /**
     * [handleGroupCall]'s gate: the group [env] names, when it is one this phone holds (a row, not left) and accepted (not
     * in message requests), and the beacon's signed sender is someone else, a current member (never a departed one), not
     * blocked and accepted; else null. A beacon for a group this phone does not hold is carrier traffic and goes
     * uncounted; a refusal for one it holds is counted.
     */
    @Suppress("ReturnCount") // a ladder of refusals
    private suspend fun beaconGroupOf(
        env: RelayEnvelope,
        wire: WireEnvelope,
    ): String? {
        val me = identity.nodeId()
        val groupId = env.group?.id ?: return null
        if (env.senderId == me || env.recipientId != null || wire.sig.isEmpty()) return null
        if (groups.find(groupId)?.takeIf { !it.left } == null) return null
        return groupId.takeIf { beaconSenderAdmitted(env.senderId, groupId, me) }
    }

    // [handlePairwiseBeacon]'s first gate: addressed to us by someone else, signed, no group in the clear, off a phone radio.
    private fun pairwiseBeaconForUs(
        env: RelayEnvelope,
        wire: WireEnvelope,
        plane: DeliveryPlane,
        me: String,
    ): Boolean {
        val addressed = env.recipientId == me && env.senderId != me && env.group == null
        return addressed && wire.sig.isNotEmpty() && plane.shortRange
    }

    // The pairwise beacon's seal: the named v2 DM form with a plain header (no init, no reset flag), or null.
    private fun pairwiseSealOf(payload: ByteArray): EncEnvelope? {
        val enc = WireCodec.decodeChecked<ChatContent>(payload)?.enc ?: return null
        val header = enc.r ?: return null
        val form = enc.v == EncEnvelope.VERSION_RATCHET && enc.g == null && nonceShapeValid(enc)
        return enc.takeIf { form && header.init == null && header.flags and RatchetHeader.FLAG_RESET == 0 }
    }

    /**
     * The beacon's gate for [senderId] on [groupId], a group this phone holds and has not left, by its own roster: a
     * current member (never a departed one), not blocked, accepted, in a thread that is accepted too. Counted
     * [DropReason.GROUP_CALL_REFUSED] when it fails. One gate for the group form ([beaconGroupOf]) and the pairwise one
     * ([handlePairwiseBeacon]), so a beacon is taken from the same members whichever ratchet sealed it.
     */
    private suspend fun beaconSenderAdmitted(
        senderId: String,
        groupId: String,
        me: String,
    ): Boolean {
        val group = groups.find(groupId)?.takeIf { !it.left }
        val current =
            group != null &&
                senderId in GroupMembersStore.decode(group.members) &&
                senderId !in GroupMembersStore.decode(group.departed)
        // The group thread itself must be accepted too, not only the sender's DM (the security design pass of 2026-11-26): a
        // beacon makes an offer, and a group still in message requests is not one the user agreed to be called in.
        val accepted = isAccepted(senderId, me) && isAccepted(groupId, me)
        val admitted = current && senderId !in settings.blockedNodeIds.first() && accepted
        if (!admitted) metrics.onDropped(DropReason.GROUP_CALL_REFUSED)
        return admitted
    }

    /**
     * Whether a group walkie frame's signed `sentAt` (the sender's clock) is within [GroupCallManager.FRESH_MS] of this
     * phone's clock, either way: one window for beacons and chunks alike, and for a kid already held as for a first take,
     * since a beacon re-sends every 20 s and a refused late copy costs nothing. A frame outside it is counted as
     * [DropReason.GROUP_WALKIE_STALE] and dropped before any open. The window is the whole of what a recording is good
     * for: an attacker who flushes a listener's seen set (#233) and so chooses which beacon it takes a key from first can
     * replay at most a minute of chunks to a phone that joined late, was away or restarted (the security follow-ups of
     * 2026-11-25; the maintainer chose this bound over a Phase 2 redesign). Residuals, accepted for the debug spike and
     * gated in Phase 2: a speaker whose clock is more than a minute off is not heard (the count shows it), and one whose
     * clock runs far ahead cannot be heard live, yet its frames, recorded and re-aired once our clock catches up with
     * their stamps, pass.
     */
    private fun groupWalkieFresh(
        env: RelayEnvelope,
        now: Long,
    ): Boolean {
        val fresh = env.sentAt in now - GroupCallManager.FRESH_MS..now + GroupCallManager.FRESH_MS
        if (!fresh) metrics.onDropped(DropReason.GROUP_WALKIE_STALE)
        return fresh
    }

    /**
     * One group walkie chunk (`gtalk`, the group mesh call's Phase 1): a signed frame addressed to nobody, its payload a
     * [GroupTalkSeal] under the speaker's talk key. Taken only from someone else, signed (the unsigned door never admits
     * this type), with no group and no recipient, and not from a blocked sender; opened under the key the call layer
     * holds for (sender, kid), in the joined session it names, its clear burst and chunk numbers equal to
     * the plaintext's, and handed to the call layer, which applies the session, member and replay rules. A chunk with no
     * key here (a relay that is not a member, a member not in the session, a chunk ahead of its beacon) is dropped
     * quietly: it asks for no key and is never reset evidence, as no ratchet is touched. Never custodied, never a message.
     */
    @Suppress("ReturnCount") // a ladder of refusals ahead of the one hand-off
    private suspend fun handleGroupTalk(
        env: RelayEnvelope,
        wire: WireEnvelope,
        hop: String?,
        kind: TransportKind,
    ): Boolean {
        if (env.senderId == identity.nodeId() || wire.sig.isEmpty()) return false
        if (env.group != null || env.recipientId != null) return false
        if (env.senderId in settings.blockedNodeIds.first()) return false
        val header = GroupTalkSeal.header(env.payload) ?: return false
        val key = groupTalkKey(env.senderId, header.kid) ?: return false
        val opened =
            try {
                // Counted only now that a key of ours names it: a relay that is not a member sees every chunk.
                if (!groupWalkieFresh(env, clock())) return false
                GroupTalkSeal.open(key.k, key.sid, env.id, env.senderId, env.sentAt, env.payload)
            } finally {
                key.k.fill(0)
            }
        // The plaintext's own numbers must be the clear ones the call layer's replay floor reads.
        val chunk = opened?.let { o -> TalkWire.decode(o.plain)?.second?.takeIf { it.b == o.b && it.q == o.q } }
        if (opened == null || chunk == null) {
            metrics.onDropped(DropReason.GROUP_TALK_UNOPENED)
            return false
        }
        onGroupCallTalk(env.senderId, opened.kid, opened.plain, env.sentAt, wire.signed.size, hop, kind)
        return true
    }

    /**
     * A direct link's OFFER or ANSWER (ADR 2026-10.a5yj, experimental): a signed [FrameType.LINK] frame cast to us
     * as a spool's sig or over its sender's own sealed radio link, its payload a [LinkSignal] sealed on the DM ratchet in a
     * [TalkSeal] (or a [ChatContent]). What it carries is the sender's network addresses and half of a lane's key
     * material, for this phone and the next ten seconds, so it is taken only from where it can come from and only from
     * whom it may:
     *  - **A lane** ([LinkSignalLane], `docs/DIRECT_LINKS.md` L-2-8): a spool's sig, or its author's own sealed Bluetooth
     *    or Wi-Fi Aware link to us, point to point. The router has already dropped a copy by any other way before it
     *    marked the id ([MeshRouter.handleInbound]), so [lane] is null here only for a caller that is not the router; the
     *    link's proof stands for its seal (a sealed link is always proven), so this check is never the stricter one. The
     *    router never relays one. Unsigned, [verifyInbound] has refused it already (`UNSIGNED_REFUSED`): the unsigned door
     *    is `talk`'s alone, and the ratchet's AAD does not bind the type.
     *  - **Before opening:** addressed to us by someone else, not blocked, an accepted thread ([isAccepted]), a session
     *    with the sender that is confirmed — what `ExportedRoots.confirmed` reports, so never our own first contact or
     *    our own unanswered reset — and a build that wires links. A sender seals one only under its own confirmed
     *    session (`MeshManager.sendLinkSignal`), so a frame refused here moved no chain worth keeping: the next frame
     *    of the sender's chain reads past the hole as any lost walkie chunk does. Whether this person *authored* in
     *    the thread or verified the contact is the sender's consent rule, the link layer's, and is not asked here: a
     *    gate on it at receipt would make the rule differ between the two ends.
     *  - **The header:** a plain one — no init, no reset flag — since a signal is sealed only under a confirmed session and
     *    never opens, adopts or resets one (`RATCHET_BAD_HEADER` otherwise, unopened).
     *  - **After opening:** the plaintext is a well-formed signal ([LinkSignals.decode], else
     *    `PAYLOAD_DECODE_FAILED`), and an OFFER's `sentAt` — authenticated by the AEAD, on the sender's clock — is within
     *    [Protocol.MAX_FUTURE_SKEW_MS] of ours either way: an OFFER older than that names a punch the sender gave up
     *    long ago, and the skew bound is all two clocks may disagree by (ADR 026). An ANSWER is judged by its link id
     *    alone, by the offerer's own attempt table. A refused signal is still committed, so its chain step is spent as
     *    the sender's was.
     *
     * A failed open is never reset evidence, though the signature has authenticated the frame: a signal is live or
     * lost, cast at most once, and one sealed under an era we no longer hold (a reset racing the OFFER) must not buy the
     * pair a second reset. Never custodied, parked, acked, relayed, and never a message.
     */
    @Suppress("ReturnCount") // a ladder of refusals ahead of the one hand-off
    private suspend fun handleLink(
        env: RelayEnvelope,
        lane: LinkSignalLane.Lane?,
    ) {
        val me = identity.nodeId()
        if (lane == null || !mayOpenLink(env, me)) return
        val sealed = talkSealOf(env.payload)
        // A sender seals a signal under its confirmed session alone (`confirmedOnly`), so a header that carries an init or
        // the reset flag is not one of ours: a signal never opens, adopts or resets a session.
        if (sealed == null || sealed.header.init != null || sealed.header.flags and RatchetHeader.FLAG_RESET != 0) {
            metrics.onDropped(DropReason.RATCHET_BAD_HEADER)
            return
        }
        val peerIkPub = pinnedDhKey(env.senderId) ?: return
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, me)
        val now = clock()
        val peek = ratchet.peekOpen(me, env.senderId, peerIkPub, sealed.header, sealed.nonce, sealed.ct, aad, now)
        if (peek !is RatchetEngine.OpenOutcome.Opened) return onRatchetFailure(env, peek, me, now, authenticated = false, source = null)
        val committed =
            db.withWriteTransaction { ratchet.commitOpen(me, env.senderId, peerIkPub, sealed.header, sealed.nonce, sealed.ct, aad, now) {} }
        if (!committed) return
        onPeerFrameOpened(env.senderId, sealed.header.init?.eph, sealed.header.flags and RatchetHeader.FLAG_RESET != 0)
        val signal = LinkSignals.decode(peek.plaintext)
        if (signal == null) {
            metrics.onDropped(DropReason.PAYLOAD_DECODE_FAILED)
            Log.w(TAG, "drop link ${env.id} from ${env.senderId}: not a link signal")
            return
        }
        // An OFFER names a punch its sender starts now; an ANSWER is judged by its link id against the offerer's own
        // pending attempt (docs/DIRECT_LINKS.md L-2-4), so a stamp near the bound never splits the two ends.
        if (signal.ph == LinkSignal.PHASE_OFFER && abs(now - env.sentAt) > Protocol.MAX_FUTURE_SKEW_MS) {
            metrics.onDropped(DropReason.LINK_STALE)
            Log.w(TAG, "drop link ${env.id} from ${env.senderId}: sent ${now - env.sentAt} ms from our clock")
            return
        }
        onLinkSignal(env.senderId, signal, env.sentAt, lane == LinkSignalLane.Lane.RADIO)
    }

    /** [handleLink]'s gate ahead of the open, after its lane: who may send this phone a link signal. */
    private suspend fun mayOpenLink(
        env: RelayEnvelope,
        me: String,
    ): Boolean =
        linksWired &&
            env.group == null &&
            env.recipientId == me &&
            env.senderId != me &&
            env.senderId !in settings.blockedNodeIds.first() &&
            isAccepted(env.senderId, me) &&
            ratchet.sessionFor(env.senderId)?.confirmed == true

    /**
     * The commons door's dispatch (spec §7.4): a [CommonsPost] carries exactly one content (`ScopeFrames` refused
     * any other shape), a chat for the room's thread or a member's reaction to one of its posts.
     */
    internal suspend fun deliverCommons(
        env: RelayEnvelope,
        post: CommonsPost,
        conversationId: String,
    ) {
        post.chat?.let { return deliverCommonsPost(env, it, conversationId) }
        post.reaction?.let { applyCommonsReaction(env, it, conversationId) }
    }

    /**
     * A member's reaction pulled from a commons (C-7.4-13): applied latest-stamp-wins exactly as every other
     * reaction ([ReactionRepository.apply]), so the room's unordered listing and a restart's re-pull converge. It
     * reaches this room's posts only: a target held in another thread is someone naming an id from elsewhere, and
     * is dropped. A target not held yet is kept, as on every reaction path — the post may be later in the listing.
     */
    internal suspend fun applyCommonsReaction(
        env: RelayEnvelope,
        reaction: ReactionContent,
        conversationId: String,
    ) {
        // The block gate, as on the post's own door: the carry gate never reads the block list (ADR 010).
        if (env.senderId in settings.blockedNodeIds.first()) return
        if (reaction.emoji != null && !isValidReactionEmoji(reaction.emoji)) {
            metrics.onDropped(DropReason.REACTION_REFUSED)
            return
        }
        val target = messages.find(reaction.messageId)
        if (target != null && target.conversationId != conversationId) return
        val row = ReactionEntity(reaction.messageId, env.senderId, reaction.emoji, clampFuture(env.sentAt))
        if (reactions.apply(row)) noticeReaction(env, row)
    }

    /**
     * The commons door (spec §7.4): a post the spool plane pulled from a room this device joined, already
     * opened under the room's key and authenticated by [canCarry] against the author's pinned key. It is
     * delivered as the room post it is — the ordinary chat shell, the conversation the room's id names,
     * the Internet as its plane, room moderation — and **never** custodied or relayed: the spool is the
     * room's store. It *is* acknowledged, the group way ([acknowledge]): a delay-tolerant tick that
     * batches and escalates into one sealed receipt DM to the author, riding that pair's own scope —
     * never a receipt frame in the room, where N of them per post would evict the posts.
     */
    internal suspend fun deliverCommonsPost(
        env: RelayEnvelope,
        chat: ChatContent,
        conversationId: String,
    ) {
        // The one block gate on this door: the carry gate never reads the block list (ADR 010 — blocking is a
        // delivery-path decision, so the same post is accounted for the scope like any member's), and a
        // blocked member's post is dropped here, exactly as [handleChat] drops their radio-borne chat.
        if (env.senderId in settings.blockedNodeIds.first()) return
        deliverChat(
            env = env,
            content = chat,
            me = identity.nodeId(),
            conversationId = conversationId,
            plane = DeliveryPlane.Internet,
        )
    }

    /**
     * The plane an inbound frame arrived on — the single place that maps a delivery source onto a
     * [DeliveryPlane], and the only reader of [InboundFrame.kind] that decides anything (the indirect-reach
     * tracker reads it too, for presentation only — ADR 2026-10.fw8g).
     *
     * A spool-tagged source names the Internet plane (it is never a neighbour, so the tag lives in the
     * source id); a frame off the LoRa board names [DeliveryPlane.LoRa] (ADR 040 — kilometre-range, slow,
     * photo-less: worth saying); each phone radio names itself, [DeliveryPlane.Bluetooth] or
     * [DeliveryPlane.WifiAware] (ADR 2026-10.e42d: the developer view and the field log's latency lines tell
     * them apart, the chat reads both as nearby). A kind that names no radio ([TransportKind.Other]: fakes,
     * the demo transport, the lab) stays [DeliveryPlane.Nearby]. A reader that means "a short-range radio"
     * asks [DeliveryPlane.shortRange], never `== Nearby`. Keep this map in the pipeline — `data/` must not
     * learn `mesh/`'s [TransportKind].
     */
    private fun planeOf(
        fromNodeId: String,
        kind: TransportKind,
    ): DeliveryPlane =
        when {
            ScopeSync.isSpoolSource(fromNodeId) -> DeliveryPlane.Internet
            kind == TransportKind.LoRa -> DeliveryPlane.LoRa
            kind == TransportKind.Bluetooth -> DeliveryPlane.Bluetooth
            kind == TransportKind.WifiAware -> DeliveryPlane.WifiAware
            kind == TransportKind.DirectLink -> DeliveryPlane.DirectLink
            else -> DeliveryPlane.Nearby
        }

    /**
     * Records a best-effort "now typing" cue in [typingTracker] so the chat UI can show it. The conversation is
     * derived the same way [deliverChat] scopes a message: a group by the compact [TypingContent.groupId] (a group
     * we don't know locally is ignored — nothing to show it in), a DM addressed to us keyed by the other party, and
     * the broadcast room otherwise. A DM not addressed to us and our own cue looping back are dropped. Auto-expires
     * in the tracker; a real message from the same sender clears it early ([deliverChat] → [TypingTracker.onMessageFrom]).
     *
     * One rule for every plane, a radio link or a relay's signal lane (docs/SPOOL_PROTOCOL.md §7.8): nothing is shown
     * while the person has typing indicators off, from a blocked sender, or in a conversation that is still a message
     * request. A cue is never presence, so none of this touches the peer's reach.
     */
    private suspend fun handleTyping(env: RelayEnvelope) {
        val me = identity.nodeId()
        if (env.senderId == me) return
        if (!settings.typingIndicatorsEnabled.first() || env.senderId in settings.blockedNodeIds.first()) return
        // Every port encodes a DM or room cue as `{}`, so a payload that won't decode is malformed, never a DM or
        // room cue: counted and dropped rather than read as one (a group cue whose groupId broke would light the room).
        val groupId = (decodeCounted<TypingContent>(env.payload) ?: return).groupId
        val conversationId =
            when {
                groupId != null -> if (groups.find(groupId) == null) return else groupId
                env.recipientId == null -> Conversations.NEARBY
                !Conversations.isForMe(env.recipientId, me) -> return
                else -> env.senderId
            }
        if (!isAccepted(conversationId, me)) return
        typingTracker.onTyping(conversationId, env.senderId)
    }

    /**
     * Applies a delivery receipt. [verifyInbound] has already proven it is signed by the receipt's senderId;
     * we additionally require that sender to be the acked message's DM recipient before flipping the tick
     * or purging the carried copy — otherwise any node could forge a receipt to spoof delivery or evict an
     * undelivered DM. A broadcast/group message (recipientId null) keeps the legacy best-effort tick, and a
     * message we don't hold makes [MessageRepository.markReceived] a harmless no-op. [plane] is the plane
     * this receipt arrived on, recorded with the tick it flips, alongside the acker [ackerFor] attributes
     * it to (null = tick only, no per-recipient row).
     *
     * A DM of ours its recipient answers sealed ([answersSealed]) takes no tick from this cleartext form (#301), counted
     * as [DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER]; the sealed receipt ([applySealedReceipt]) still ticks it. The
     * carrier half, [ForwardSync.onAck], runs either way: every carrier applies that rule alike and none of them can read
     * the row's bit (ADR 006).
     */
    private suspend fun handleReceipt(
        env: RelayEnvelope,
        plane: DeliveryPlane,
    ) {
        val ackId = decodeCounted<ReceiptContent>(env.payload)?.ackId ?: return
        val recipientOfAcked = messages.recipientOf(ackId)
        // No row's own id: it may name the current edit of a message of ours, a group edit's tick (ADR 2026-12.awwd).
        if (recipientOfAcked == null) noteEditAcked(env, ackId)
        if (recipientOfAcked != null && recipientOfAcked == env.senderId && answersSealed(ackId, recipientOfAcked)) {
            metrics.onDropped(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER)
        } else if (recipientOfAcked == null || recipientOfAcked == env.senderId) {
            receipts.record(ackId, ackerFor(env, ackId, recipientOfAcked), plane, clock())
        }
        forwardSync.onAck(ackId, env.senderId)
    }

    /**
     * Whether [recipientId] answers our DM [dmId] only in its sealed form (#301): the DM was sealed, every copy of it, inside
     * a session [recipientId] had already confirmed ([MessageEntity.sealedConfirmed], which only our own DMs carry), and
     * our pin of them still carries `CAP_RATCHET`. A peer that sealed to us in that session held our `CAP_RATCHET` and keys
     * when it did, and seals its receipts and reactions to a peer that advertises the bit
     * (`sealDmReceipt`, `MeshManager.sealDmReaction`), so its cleartext answer to this DM is not one. The pin read is what
     * turns the rule off for a peer that stops sealing: one whose ratchet is switched off, or an older build. Read on the
     * delivery path, outside any transaction, and never the session: the bit was recorded by the seal itself.
     *
     * Its honest misses, each a ✓✓ or a reaction lost and never a false one: the peer's own seal failing under the session
     * (an X25519 refusal, or a new epoch due with no base); a session of ours confirmed by a seed ack (`ackGroupSeed`)
     * from a peer that knows us from a contact card alone, which seals without reading `CAP_RATCHET` and answers our later
     * DMs in the cleartext form — since ADR 2026-12.ajfq only once that member has accepted us or the group, as a quiet
     * member's ack is held; and pin lag, a peer that drops `CAP_RATCHET` whose cleartext answer lands before its new
     * profile. A first contact made from a contact card is no miss: our first DMs to it carry our init, so their bit is
     * false and its cleartext receipt still ticks them.
     */
    private suspend fun answersSealed(
        dmId: String,
        recipientId: String,
    ): Boolean {
        if (messages.sealedConfirmedOf(dmId) != true) return false
        val peer = peers.find(recipientId) ?: return false
        return (peer.capabilities ?: 0L) and Protocol.CAP_RATCHET != 0L
    }

    /**
     * The node a receipt for [ackId] is attributable to, or null when it must not be stored as a
     * per-recipient row. Shared by the cleartext and sealed apply paths.
     *
     * This deliberately does **not** decide whether the tick flips — that rule is unchanged and lives at
     * each call site. The tick is a wire semantic ("≥1 recipient received it") whose group form rests on
     * the forged-ack guard's null arm accepting *any* signed sender; storing the sender turns that same
     * null arm into a roster-spoofing surface, so the row — and only the row — takes a membership gate:
     *
     * - **DM** — the addressed recipient, which the caller's guard has already established.
     * - **Group** — an acker in the group's *effective* roster (a departed member's late tick still ticks,
     *   but names nobody the roster screen would show; a non-member's names nobody at all).
     * - **Broadcast room** — any signed peer: the room is public and has no roster to check against, so
     *   "received by" is an open list by construction.
     *
     * Null for a message we don't hold, so a receipt can never plant an orphan row (unlike a reaction, a
     * receipt for a message that hasn't arrived is meaningless — we only ever ack what we authored).
     */
    private suspend fun ackerFor(
        env: RelayEnvelope,
        ackId: String,
        recipientOfAcked: String?,
    ): String? {
        val conversationId = messages.conversationOf(ackId) ?: return null
        return when {
            recipientOfAcked != null -> {
                env.senderId.takeIf { it == recipientOfAcked }
            }

            conversationId == Conversations.NEARBY -> {
                env.senderId
            }

            else -> {
                val roster = groups.find(conversationId)?.let { GroupMembersStore.decode(it.members) }.orEmpty()
                env.senderId.takeIf { it in roster }
            }
        }
    }

    /**
     * Resolves the public-key bundle a flooded frame's signature must verify against: a [FrameType.PROFILE]
     * carries its bundle in-band (first contact arrives before any pin), every other type uses the sender's
     * pinned key. Shared by [verifyInbound] (the delivery gate) and [canCarry] (the custody gate) so both
     * authenticate a profile the same way — via its own key — instead of a pin it may not have yet. Null when
     * there is no key to verify with (an unpinned non-profile sender, or a malformed in-band key). [countDecode] is
     * true only from [verifyInbound], so a profile whose payload won't decode counts once, not again at the carry gate.
     */
    private suspend fun verifierBundle(
        env: RelayEnvelope,
        countDecode: Boolean,
    ): PublicKeyBundle? =
        when {
            // Our own frame looping back (a neighbor carried it and re-served it): verify against our identity's
            // own bundle, which we always have. We never pin our own key in `peers`, so without this branch a
            // re-served self frame fails the pinned-key lookup below and is dropped — and after a custody wipe
            // (a DB wipe) we can then never re-carry our own sends, so the content digest never
            // reconverges with peers who still hold them. Checked first: it out-ranks the PROFILE in-band path.
            env.senderId == identity.nodeId() -> {
                PublicKeyBundle.decode(identity.publicKeyBundle())
            }

            env.type == FrameType.PROFILE -> {
                val profile =
                    if (countDecode) {
                        decodeCounted<ProfileContent>(env.payload)
                    } else {
                        WireCodec.decodeChecked<ProfileContent>(env.payload)
                    }
                profile?.pubKey?.let { PublicKeyBundle.decode(it) }
            }

            else -> {
                peers.find(env.senderId)?.pubKey?.let { PublicKeyBundle.decode(it) }
            }
        }

    /**
     * The other shape that may arrive unsigned: a walkie chunk addressed to us by someone else (§3.11), flooded or not.
     * The [isUnsignedTickShape] argument again: its AEAD binds the id, sender, sentAt and recipient, so [handleTalk]'s
     * open is the whole check, and nothing acts on it before that.
     */
    private suspend fun isTalkShape(env: RelayEnvelope): Boolean {
        val me = identity.nodeId()
        return env.type == FrameType.TALK && env.group == null && env.recipientId == me && env.senderId != me
    }

    /**
     * The one chat shape that may arrive unsigned (ADR 059): `relay = false` DM-form chat addressed to us
     * by someone else — the live-link delivery tick. Everything a flooded frame's signature protects is
     * either fixed by this shape (`type`, `group`, `relay`) or bound into the tick's AEAD (id, sender,
     * sentAt, recipient, the ratchet header), so the shape plus a successful open is the whole check.
     */
    private suspend fun isUnsignedTickShape(
        env: RelayEnvelope,
        wire: WireEnvelope,
    ): Boolean {
        val me = identity.nodeId()
        return env.type == FrameType.CHAT && !wire.relay && env.group == null && env.recipientId == me && env.senderId != me
    }

    /**
     * [verifyInbound]'s door for the unsigned blob control ([FrameType.isUnsignedPointToPoint]): true when it may be acted
     * on. Never throws (only counts, logs and compares).
     */
    private fun admitsBlobControl(
        env: RelayEnvelope,
        wire: WireEnvelope,
        fromNodeId: String,
        onLink: Boolean,
    ): Boolean {
        // The blob traffic is unsigned and point-to-point only: the ask, the holder query and its answer (ADR
        // 2026-10.6e5t), the receiver's progress report and the asker's cancel (ADR 2026-10.nsr7). No build marks one
        // for relay, so a flooded copy is nobody's: an ask honoured at every hop it reached would have each holder
        // serve the blob to the neighbour that handed it on, and each other node pull it through. Ahead of the key
        // path, so none ever spends a key request; the router never floods one either (MeshRouter.scheduleRelay).
        if (wire.relay) {
            metrics.onDropped(DropReason.POINT_TO_POINT_FLOODED)
            return false
        }
        // Nothing signs them, so only the link they came in on says who sent one (ADR 2026-11.264w). A side-channel
        // page, a hop-less fast frame, a LoRa packet or a spool pull names its sender in bytes anyone can write: a
        // stranger's `blobcancel` or `blobprog` claiming a real asker would withdraw its ask or end its feed, and a
        // `blobreq` would have us serve or pull on its behalf. Every build sends them on links under its own id, so
        // either miss is a crafted frame. The iOS port's `isFromItsLink` is the same gate.
        if (!onLink || env.senderId != fromNodeId) {
            metrics.onDropped(DropReason.BLOB_CONTROL_NOT_FROM_LINK)
            Log.w(
                TAG,
                "drop ${env.type} ${env.id.take(ID_CHARS)} from ${env.senderId.take(ID_CHARS)}: " +
                    if (onLink) "not the link's peer ${fromNodeId.take(ID_CHARS)}" else "not from a link",
            )
            return false
        }
        return true
    }

    /**
     * Authenticates a flooded frame: the frame [WireEnvelope.sig] must verify (byte-exact, over the
     * received [WireEnvelope.signed]) against a public-key bundle that derives back to the
     * [RelayEnvelope.senderId]. A profile carries that bundle in-band (first contact arrives before any
     * pin); every other type uses the sender's pinned key, so a frame from a peer whose profile we
     * haven't received yet is dropped. The blob traffic is unsigned by design and taken point-to-point only
     * ([FrameType.isUnsignedPointToPoint]), and so is the v3 live-link delivery tick (ADR 059) — for that one
     * only its *shape* is judged here ([isUnsignedTickShape]); its ratchet AEAD is the authenticator, enforced
     * in [decryptAndDeliver]. An unknown
     * future type falls through to the pinned-key path: if it verifies we still don't deliver it (the
     * [onDeliver] dispatch has no handler) but the router relays it onward.
     *
     * Wrapped in [runCatchingUnlessCancelled] so it NEVER throws out of [onDeliver]: any failure returns false =
     * "drop locally", and the router still schedules the relay (it runs after onDeliver returns). Only the
     * caller's own cancellation is rethrown (ADR 2026-10.f82h).
     */
    private suspend fun verifyInbound(
        env: RelayEnvelope,
        wire: WireEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean,
    ): Boolean =
        runCatchingUnlessCancelled {
            // The profile cap (#234), ahead of everything that reads the payload: a profile whose `signed` is longer than
            // [maxProfileSignedBytes] is never decoded, verified, custodied, pinned, cached or applied, wherever it came
            // from (a link, a key answer, the spool). No honest build comes near it, so it wants no key and parks
            // nothing, and it is not a missing key. The router still relays it, as it does any frame refused here.
            if (oversize(env, wire)) return false
            if (FrameType.isUnsignedPointToPoint(env.type)) return admitsBlobControl(env, wire, fromNodeId, onLink)
            // A self frame — one of OUR own frames looping back, after a neighbor carried it and (once our SeenSet
            // window lapsed) re-served it — is authenticated like any other via [verifierBundle], which resolves
            // our identity's own bundle for it. It USED to be dropped here as a silent no-op ("we already have
            // it"), but that assumption breaks after a DB wipe empties custody: peers still hold
            // our sends and re-serve them, yet the drop stopped [onDeliver]'s carry from re-custodying them, so
            // the content digest never reconverged. Letting it through re-carries it; delivery is idempotent
            // ([deliverChat]'s isNew gate, own-message notifications already skipped), so a duplicate is harmless.
            val bundle = verifierBundle(env, countDecode = true)
            if (bundle == null) {
                metrics.onDropped(DropReason.NO_SENDER_KEY)
                // Try to recover the sender's key so future frames from it verify (the inbound key-request
                // path). Excludes a key request itself (don't request keys for key-requesters — no recursion),
                // a profile (its key rides in-band, so a null bundle there means a malformed key, not an absent
                // pin that a request could fill), and a typing cue (ephemeral best-effort presence — with no
                // pinned key we can't render the peer's avatar anyway, so drop it silently rather than spend a
                // key request / park slot on a frame that's worthless a moment later). Safe inside
                // verifyInbound's guard — never throws.
                // … and a commons post: it never arrives here on purpose (the spool door verifies and
                // delivers it), so one on a radio is a stray copy that no key request should be spent on.
                if (env.type !in NO_KEY_REQUEST_TYPES) {
                    keyExchange.want(env.senderId)
                    // Park a deliverable frame so it's replayed once the key arrives (handleProfile), instead of
                    // being lost — the inbound complement of the outbound pendingKey/flushPendingFor retransmit.
                    if (FrameType.isReplayable(env.type)) pendingInbound.hold(wire, env, fromNodeId, kind)
                }
                // An unpinned sender's `pqkeys` asks for no key (contract §4 step 1) and is never parked, but its id is
                // remembered: the answer to a later ask reuses it ([reopenPqKeysFor]).
                if (env.type == FrameType.PQKEYS) pqDropped.note(env.senderId, env.id, wire.signed.size, clock())
                Log.w(TAG, "drop ${env.type} ${env.id} from ${env.senderId}: no key to verify it")
                return false
            }
            // The verifying key must provably belong to the claimed senderId (a nodeId IS the hash of the
            // bundle). Mirrors the pin check in handleProfile; also rejects stale device-derived pins.
            if (NodeId.fromPublicKeyBundle(bundle.encoded) != env.senderId) {
                metrics.onDropped(DropReason.KEY_NODEID_MISMATCH)
                Log.w(TAG, "drop ${env.type} ${env.id} from ${env.senderId}: key does not match nodeId")
                return false
            }
            if (wire.sig.isEmpty()) {
                // The unsigned door: exactly one shape — a point-to-point v3 sealed tick addressed to us — and
                // only its shape is judged here. The pinned bundle above is still required: the session it
                // names is what will open the frame, and nothing downstream may act on it before that opens.
                if (isUnsignedTickShape(env, wire) || isTalkShape(env)) return true
                metrics.onDropped(DropReason.UNSIGNED_REFUSED)
                return false
            }
            if (!MessageCrypto.verify(bundle, wire.sig, wire.signed)) {
                metrics.onDropped(DropReason.SIG_INVALID)
                Log.w(TAG, "drop ${env.type} ${env.id} from ${env.senderId}: bad/missing signature")
                return false
            }
            true
        }.getOrElse {
            metrics.onDropped(DropReason.VERIFY_ERROR)
            Log.w(TAG, "drop frame ${env.id} from ${env.senderId}: verification error ${it.message}")
            false
        }

    /**
     * The size caps ahead of everything that reads a payload, counted. A profile over [maxProfileSignedBytes] (#234), and a
     * `pqkeys` frame over [PqKeysContent.MAX_SIGNED_BYTES] (ADR 2026-11.d97g, the pqxdh contract §4, the profile's rule for
     * the same reason): never decoded, verified or kept past it. No honest build comes near either.
     */
    private fun oversize(
        env: RelayEnvelope,
        wire: WireEnvelope,
    ): Boolean {
        if (env.type == FrameType.PROFILE && wire.signed.size > maxProfileSignedBytes) {
            metrics.onProfileOversizeRefused()
            Log.w(TAG, "drop profile ${env.id.take(ID_CHARS)}: ${wire.signed.size} signed bytes over the cap of $maxProfileSignedBytes")
            return true
        }
        if (env.type == FrameType.PQKEYS && wire.signed.size > PqKeysContent.MAX_SIGNED_BYTES) {
            metrics.onDropped(DropReason.PQKEYS_OVERSIZE)
            return true
        }
        return false
    }

    /**
     * Whether [wire] is a DM to us, or a `pqkeys` frame ([reopenPqKeysFor]), signed by its [RelayEnvelope.senderId]: the
     * router's check on a copy of an id under a reopen guard (`MeshRouter.handleGuarded`, #347), run before the copy is
     * delivered. [verifyInbound]'s signature check
     * without its side effects: it counts no metric, asks for no key and parks nothing, so a copy it refuses costs one
     * verify and nothing else. Never throws; only the caller's cancellation is rethrown.
     */
    internal suspend fun signedBySender(
        wire: WireEnvelope,
        env: RelayEnvelope,
    ): Boolean =
        runCatchingUnlessCancelled {
            // A `pqkeys` frame is the other reopened shape ([reopenPqKeysFor]): signed by its sender, addressed to nobody.
            val addressee =
                when (env.type) {
                    FrameType.CHAT -> identity.nodeId()
                    FrameType.PQKEYS -> null
                    else -> return false
                }
            if (env.group != null || env.recipientId != addressee) return false
            if (wire.sig.isEmpty()) return false
            val bundle = verifierBundle(env, countDecode = false) ?: return false
            NodeId.fromPublicKeyBundle(bundle.encoded) == env.senderId && MessageCrypto.verify(bundle, wire.sig, wire.signed)
        }.getOrDefault(false)

    /**
     * Whether [wire], a one-hop frame (`MeshRouter.ONE_HOP_TYPES`: a group walkie beacon or chunk), is signed by its
     * [RelayEnvelope.senderId] under a key this phone holds for it: the router's check before it schedules such a frame
     * for relay (`MeshRouter.verifyOneHop`, the security design pass of 2026-11-26). [signedBySender]'s check, for these
     * types: it counts no metric, asks for no key and parks nothing, so a copy it refuses costs one verify and nothing
     * else, and the copy is still judged for delivery by [onDeliver]. A sender with no pinned key fails it: a relay hands
     * on only what it can authenticate. So does a copy whose signed `sentAt` is more than [GroupCallManager.FRESH_MS] from
     * our clock, either way, checked first: no member takes it ([groupWalkieFresh]), so a recording re-aired later must not
     * spend this relay's walkie bucket on every one of its links (the security design pass of 2026-11-27). Never throws;
     * only the caller's cancellation is rethrown.
     */
    internal suspend fun verifiesOneHop(
        wire: WireEnvelope,
        env: RelayEnvelope,
    ): Boolean =
        runCatchingUnlessCancelled {
            if ((env.type != FrameType.GROUP_CALL && env.type != FrameType.GROUP_TALK) || wire.sig.isEmpty()) return false
            // A copy stamped more than the walkie's freshness minute from our clock is one no member takes: relayed, a
            // recording re-aired later would still spend this relay's walkie bucket on every one of its links.
            val now = clock()
            if (env.sentAt !in now - GroupCallManager.FRESH_MS..now + GroupCallManager.FRESH_MS) return false
            val bundle = verifierBundle(env, countDecode = false) ?: return false
            NodeId.fromPublicKeyBundle(bundle.encoded) == env.senderId && MessageCrypto.verify(bundle, wire.sig, wire.signed)
        }.getOrDefault(false)

    /**
     * Bounds a sender-supplied clock before it becomes a local last-writer-wins watermark. Every such
     * clock — a profile version, a reaction's stamp, a group's name/photo clock, a member's leave/rejoin —
     * is the sender's self-attested, unverifiable number, and stored raw it is a permanent wedge: one
     * `Long.MAX_VALUE` outranks every honest update after it, including the sender's own. Pulled back to
     * [Protocol.MAX_FUTURE_SKEW_MS] past our own clock, the worst a far-future stamp can do is win for
     * that window; honest skew inside it is kept as-is, so honest peers never see the clamp. The
     * local-ordering complement of [app.getknit.knit.data.forward.ForwardRepository.store]'s refusing
     * half — delivery runs regardless of custody, so that guard alone protects nothing here. Past the
     * window this turns sender order into arrival order for that one sender (a re-served older frame from
     * a peer whose clock runs far ahead can briefly win until their next update) — bounded and
     * self-healing, which the wedge is not. Never applied to the envelope itself: the era gate, ack ids and
     * signatures need the raw value.
     */
    private fun clampFuture(stamp: Long): Long = minOf(stamp, clock() + Protocol.MAX_FUTURE_SKEW_MS)

    /**
     * Applies an inbound reaction. [ReactionRepository.apply] is last-writer-wins, so duplicates and
     * out-of-order add/retract/replace frames are idempotent. The target message may not exist yet
     * (reactions can outrun the message over the mesh) — the row persists regardless and the UI joins.
     * An emoji the wire refuses ([isValidReactionEmoji]) applies nothing and counts
     * [DropReason.REACTION_REFUSED]; never truncated (that splits a sequence into tofu) and never read as
     * a retraction (garbage would erase a valid reaction). Custody and relay already happened upstream. A write
     * that changed what the reactor shows notifies, after it, when the message is ours ([noticeReaction]).
     *
     * A held target takes it only from someone in its thread ([reactsIn], else [DropReason.REACTION_OUTSIDE_THREAD]), and
     * our own DM whose recipient answers it
     * sealed ([answersSealed]) never takes this cleartext form (#301), counted as
     * [DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER]. Neither writes or notifies.
     */
    private suspend fun handleReaction(env: RelayEnvelope) {
        // Blocked sender: drop the reaction (the router still relays it onward to other peers).
        if (env.senderId in settings.blockedNodeIds.first()) return
        val content = decodeCounted<ReactionContent>(env.payload) ?: return
        if (content.emoji != null && !isValidReactionEmoji(content.emoji)) {
            metrics.onDropped(DropReason.REACTION_REFUSED)
            return
        }
        val target = messages.find(content.messageId)
        if (target != null) {
            if (!reactsIn(env.senderId, target.conversationId)) {
                metrics.onDropped(DropReason.REACTION_OUTSIDE_THREAD)
                return
            }
            if (target.recipientId == env.senderId && answersSealed(target.id, env.senderId)) {
                metrics.onDropped(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER)
                return
            }
        }
        val row =
            ReactionEntity(
                messageId = content.messageId,
                reactorNodeId = env.senderId,
                emoji = content.emoji,
                updatedAt = clampFuture(env.sentAt),
            )
        if (reactions.apply(row)) noticeReaction(env, row)
    }

    // [plane] is carried purely for the sealed delivery receipt a v2 ctl DM may turn out to be
    // ([applySealedReceipt]) — nothing on the ordinary message path reads it.
    private suspend fun handleChat(
        env: RelayEnvelope,
        plane: DeliveryPlane,
        // False for the one frame shape verifyInbound admits without a signature (ADR 059); the decrypt
        // path is what authenticates it, so it must know.
        signed: Boolean = true,
        // The verified inbound unit this frame arrived as, so a seed ctl DM for a group we do not hold yet
        // can be parked verbatim ([PendingGroupKeys]) and replayed later. Null for the carriers that have no
        // wire frame to park (a board post); those never carry a group key.
        source: InboundFrame? = null,
    ) {
        val me = identity.nodeId()
        // Blocked sender: never persist, notify, or reconcile their group/roster state — we surface nothing
        // from them. But a broadcast- or group-room message still gets its best-effort delivery tick
        // ([ackBlockedRoomChat]): blocking is a purely local presentation choice and must stay invisible to
        // the blocked party. Concretely, that broadcast/group tick is a fragile unicast `relay = false`
        // receipt (unlike a DM's flooded, custodied one), so when we're the sender's *only* reachable acker,
        // dropping it strands their Nearby/group message with no ✓✓ forever — the reported bug. A DM is
        // deliberately left un-acked: its receipt floods and is custodied (real delay-tolerance, no single-hop
        // trap), and acking one would also vaccine-purge it from mesh-wide custody — a heavier, separate
        // change. The router still relays the frame onward regardless, so a blocked user stays a working peer.
        if (env.senderId in settings.blockedNodeIds.first()) {
            ackBlockedRoomChat(env)
            return
        }
        val content = decodeCounted<ChatContent>(env.payload) ?: return
        // Group messages take the membership-gated path; they carry recipientId null, so they must be
        // handled before the DM check below (which would otherwise treat them as broadcast).
        val group = env.group
        if (group != null) {
            if (reconcileGroup(group, env.senderId, clampFuture(env.sentAt), me)) {
                // The source too: it names the hop the picture's first blind ask ranks next (ADR 2026-10.f7gg).
                decryptAndDeliver(env, content, me, group.id, plane, signed, source)
            }
            return
        }
        // A DM addressed to someone else: we're only relaying it (the router floods it onward). It
        // isn't ours, so don't persist, notify, or ack it.
        if (!Conversations.isForMe(env.recipientId, me)) return
        // A DM from us to us is nothing this app ever sends on purpose: no thread has that shape, and every
        // sealed ctl DM is addressed to some *other* member or contact. The ones in the field are the residue
        // of the self-pin `handleProfile` now refuses — still in custody for a day, re-served by every peer —
        // and opening one fails (there is no receive side of a session with ourselves), which is exactly what
        // feeds the reset heuristic and re-seals more of them. Dropped ahead of the decrypt, so the residue
        // ages out quietly. Our own broadcast posts and group frames are untouched: they carry no recipient.
        if (env.senderId == me && env.recipientId == me) return
        decryptAndDeliver(env, content, me, Conversations.idFor(env.senderId, env.recipientId, me), plane, signed, source)
    }

    /**
     * One post the bound board heard on its primary (slot 0) channel — [MeshPostSink.onPublicPostHeard] —
     * delivered into [Conversations.MESHTASTIC] here and nowhere else. There is no frame: nothing about a
     * heard post is signed, originated, custodied or fanned out, so the [RelayEnvelope] built below is a local
     * carrier for [deliverChat]'s four envelope reads (id, sender, recipient, sentAt) and must never reach
     * [originate]. Its id is derived from the packet ([FrameId.forMeshPost]), so the board replaying a queued
     * packet on reconnect lands on the row it already wrote and notifies nobody twice.
     *
     * Three things this deliberately does, each for a reason that is easy to lose:
     *
     * - **No receipt.** [deliverChat] runs with `ack = false`. There is nobody to tick: the speaker has no
     *   Knit identity, and the row's `senderId` is this phone by convention — a heard post is "ours" in the
     *   sender column and somebody else's in the origin, and `originNode` is what tells the two apart
     *   everywhere a row is read.
     * - **A contact, resolved once.** The speaker's node number is looked up against the profiles that claim
     *   it ([PeerRepository.findByLoraNode], newest wins) at ingest, and the answer is frozen on the row as
     *   [MeshPostOrigin.peerId]. Boards change hands; resolving at render time would re-attribute history to
     *   whoever holds the board now. Still an attribution, not an identity: a node number is self-asserted
     *   and unsigned, so the UI keeps the unverified styling. No peer row is ever created here — nothing
     *   touches `peers`, presence, `reachable`, open-to-chat or the contacts picker.
     * - **The blocklist is read on the resolved contact only.** Blocking is keyed on Knit node ids; a
     *   Meshtastic node number is not one and is trivially spoofable, so a per-speaker block would be a promise
     *   the radio cannot keep — but a post from a blocked contact's own board is dropped like their chat is.
     */
    internal suspend fun deliverMeshPost(post: MeshPost) {
        heardPostLock.withLock { deliverMeshPostLocked(post) }
    }

    /**
     * Serialises the two bridged rooms' deliveries ([deliverMeshPost], [deliverMeshcorePost]; ADR 2026-11.gsqu's Stage 6
     * amendment, security N9). Each board hands its posts up on a coroutine of their own, and at connect a board's
     * offline-queue replay can race a live copy of the same post: both would read no row under its id in
     * [deliverChat], both moderate, and both notify. Under this lock the second finds the first's row and is a no-op. One
     * lock for both rooms — a board's rate makes a per-id map buy nothing — and never taken inside a transaction or the
     * ratchet mutex: nothing here reaches either but through [deliverChat]'s own writes.
     */
    private val heardPostLock = Mutex()

    /**
     * The last stamp a heard post took ([heardStamp]), under [heardPostLock]. The room orders by `sentAt` and then by
     * id, and a heard post's id is a hash: two posts of one drain stamped in the same millisecond would be drawn in hash
     * order. Each heard post is therefore stamped past the last (ADR 2026-11.gsqu's Stage 6 amendment, part 6c), so the
     * room shows them in the order the plane handed them over. In memory: the first after a restart takes the clock.
     * Not seeded from the room's newest row: every row in every thread is stamped on this clock, so a clock stepped back
     * reorders them all alike, and a seed would carry one row stamped while the clock ran ahead onto every later post.
     */
    private var lastHeardAt = Long.MIN_VALUE

    /** A heard post's arrival stamp: this phone's clock, strictly after the last one's. Call under [heardPostLock]. */
    private fun heardStamp(): Long = maxOf(clock(), lastHeardAt + 1).also { lastHeardAt = it }

    private suspend fun deliverMeshPostLocked(post: MeshPost) {
        val me = identity.nodeId()
        val claimant = peers.findByLoraNode(post.node)
        val signed = judgeMeshPostSignature(post, claimant)
        // A mismatch is some other radio on the contact's number: their name must not go on the words, and
        // their blocklist entry has nothing to say about a stranger either.
        val contact = claimant.takeIf { signed != MessageEntity.ORIGIN_SIGNATURE_MISMATCH }
        if (contact != null) {
            // A DataStore read, hoisted ahead of the write like every other blocklist check here.
            if (contact.nodeId in settings.blockedNodeIds.first()) {
                metrics.onMeshPostRefused(MESH_POST_BLOCKED_CONTACT)
                return
            }
            metrics.onMeshPostMatched()
        }
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = FrameId.forMeshPost(post.node, post.packetId),
                senderId = me,
                sentAt = heardStamp(),
                payload = ByteArray(0),
            )
        deliverChat(
            env = env,
            // The room's own content shape is a plain body: a post here carries no attachment, no mention,
            // no reply and no encryption, so the chat shell it is delivered through is exactly that much.
            content = ChatContent(body = post.body),
            me = me,
            conversationId = Conversations.MESHTASTIC,
            plane = DeliveryPlane.LoRa,
            origin =
                MeshPostOrigin(
                    node = post.node,
                    name = post.name,
                    channel = post.channel,
                    hops = post.hops,
                    snrDeci = post.snrDeci,
                    viaMqtt = post.viaMqtt,
                    peerId = contact?.nodeId,
                    signed = signed,
                ),
            ack = false,
        )
    }

    /**
     * One post a bound MeshCore board heard on its Public channel (slot 0) — [MeshPostSink.onMeshcorePostHeard], judged by
     * the plane — delivered into [Conversations.MESHCORE_PUBLIC] here and nowhere else (ADR 2026-11.gsqu's Stage 6
     * amendment). Like [deliverMeshPost] there is no frame: the [RelayEnvelope] below is a local carrier for
     * [deliverChat]'s reads, never originated, custodied or relayed. Unlike it, nothing is resolved:
     *
     * - **Always a stranger** (security B1). A channel text names no sender: [MeshcorePost.name] is whatever the sending
     *   board put in front of its text, and any radio on the key can write any name, ours included. So there is no
     *   [PeerRepository.findByLoraNode], no signature to judge, no contact and no blocklist entry to read — and the row
     *   carries the fixed [MeshPostOrigin.MESHCORE_NODE] as its `originNode`, the one mark every reader takes for "these
     *   words are somebody else's" (the sender column is this phone by convention, as in the Meshtastic room).
     * - **The id, from what every drain carries** ([FrameId.forMeshcorePost]: the sender's stamp and the raw text), so an
     *   offline-queue replay lands on the row it wrote, and our own post re-aired after the board's seen ring forgot it
     *   lands on the own row `MeshManager.sendPublicPost` wrote under the same id. Serialised with the Meshtastic room's
     *   deliveries ([heardPostLock]), so a replay racing a live copy at connect notifies once.
     * - **Ordered and aged by its arrival** (security N4): `sentAt` is this phone's clock ([heardStamp]: strictly after the
     *   last heard post's, so one drain keeps its order); the sender's stamp is read inside the id and nowhere else, so a
     *   stranger's far-past or far-future stamp moves nothing.
     * - **The name is moderated with the words** (security N2): the room moderator reads `"<name>: <body>"`, the line as
     *   the channel carried it, so an abusive name hides the post (and the name with it) as an abusive body would.
     *
     * No receipt (`ack = false`), never relayed or in custody ([RelayReach.Silent] by the room). Nothing about it is
     * logged. Never throws.
     */
    internal suspend fun deliverMeshcorePost(post: MeshcorePost) {
        runCatchingUnlessCancelled { heardPostLock.withLock { deliverMeshcorePostLocked(post) } }
            .onFailure { Log.w(TAG, "meshcore public post dropped: ${it.javaClass.simpleName}") }
    }

    private suspend fun deliverMeshcorePostLocked(post: MeshcorePost) {
        // A MeshCore One reaction (ADR 2026-11.gsqu's 2026-11-21 amendment) is never a row: it lands on the post it names,
        // or nowhere.
        MeshcoreReactions.parse(post.body)?.let { reaction ->
            deliverMeshcoreReaction(post, reaction)
            return
        }
        val me = identity.nodeId()
        // A quoted reply (ADR 2026-11.gsqu's 2026-12-05 amendment) keeps its own words as the row's body and its quote in
        // the reply columns, placed on a held post only when exactly one fits. Read before the row is stamped, so the posts
        // it is placed among are the ones heard before it; a replay of a post already held, which writes nothing, is not
        // placed or screened again.
        val id = FrameId.forMeshcorePost(post.timestampSecs, post.raw)
        val quote = MeshcoreQuotes.parse(post.body)
        val quoted = quote?.takeUnless { messages.exists(id) }?.let { meshcoreQuote(post, it, me) }
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = heardStamp(),
                payload = ByteArray(0),
            )
        deliverChat(
            env = env,
            // A `@[name]` token naming our own board (ADR 2026-11.gsqu's 2026-11-19 amendment) is a mention of us, bound to
            // our id here, so the bubble draws it and the Mentions channel takes it. Anyone can type one: it is a claim, as
            // the name is, and buys only that channel. A quoted reply's token is read off the whole post, so a reply
            // addressed to our board still mentions us, though its body keeps only the words.
            content =
                ChatContent(
                    body = quote?.words ?: post.body,
                    mentions = listOfNotNull(post.mentionedAs?.let { Mention(me, "[$it]") }),
                ),
            me = me,
            conversationId = Conversations.MESHCORE_PUBLIC,
            plane = DeliveryPlane.LoRa,
            origin =
                MeshPostOrigin(
                    node = MeshPostOrigin.MESHCORE_NODE,
                    name = post.name,
                    channel = null,
                    // The reception the plane read off the drain (the first copy's: the row is inserted only if absent).
                    hops = post.hops,
                    snrDeci = post.snrDeci,
                    viaMqtt = false,
                ),
            ack = false,
            // The whole post as aired, its quote included, so a quote is screened with the words it came with.
            moderationText = post.name?.let { "$it: ${post.body}" } ?: post.body,
            // The tag a MeshCore One reaction will name this post by, computed by the plane over what aired.
            persist = { saveIfAbsentFromItsSender(it.copy(meshcoreTag = post.tag)) },
            // Past [admitReply], which reads a Knit frame's quote and refuses one with no author id.
            meshcoreQuoted = quoted,
        )
    }

    /**
     * What a MeshCore quoted reply's columns hold (ADR 2026-11.gsqu's 2026-12-05 amendment, under the security design
     * pass). Placed ([MeshcoreQuotes.place]) among the room's newest [MeshcoreQuotes.PLACE_WINDOW] rows by local stamp —
     * people's words, and of ours only those that may have aired (a post marked never sent was seen by no one) — the
     * quote is rebuilt from the held post, under the name that post was heard under (never the token's spelling) or as
     * ours, and takes the post's own moderation verdict. Unplaced, it keeps the sender's quote as written and their
     * token's name, both cleaned, under an empty id that jumps nowhere, and the quote is screened on its own as a Knit
     * sender's snippet is ([quoteOnArrival]). Runs before the persist and outside any transaction.
     */
    private suspend fun meshcoreQuote(
        post: MeshcorePost,
        quote: MeshcoreQuotes.Parsed,
        me: String,
    ): MeshcoreQuoted {
        val addressedToUs = post.mentionedAs?.let { NameKey.of(it) == NameKey.of(quote.name) } == true
        val rows =
            messages
                .newestIn(Conversations.MESHCORE_PUBLIC, MeshcoreQuotes.PLACE_WINDOW)
                .filter { it.kind == MessageEntity.KIND_NORMAL && !it.pendingKey }
        val ours = { row: MessageEntity -> row.originNode == null && row.senderId == me }
        val candidates = rows.map { MeshcoreQuotes.Candidate(it.id, name = it.originName, ours = ours(it), text = it.body) }
        val target = MeshcoreQuotes.place(quote, candidates, addressedToUs)?.let { id -> rows.first { it.id == id } }
        if (target == null) {
            val ref = ReplyRef(messageId = "", authorId = "", author = quote.shownName, snippet = quote.shownQuote)
            return MeshcoreQuoted(ref, check = MessageEntity.REPLY_UNCHECKED, flagged = classifyText(quote.quote, "incoming quote", true))
        }
        // Rebuilt from the post's words past its own leading token, as the card reads it.
        val held = quotes.rebuilt(target.copy(body = MeshcoreQuotes.snippetText(target.body)))
        val ref =
            ReplyRef(
                messageId = target.id,
                authorId = if (ours(target)) me else "",
                author = if (ours(target)) quote.shownName else target.originName.orEmpty(),
                snippet = held.snippet,
                hasAttachment = held.hasAttachment,
            )
        return MeshcoreQuoted(ref, check = held.check, flagged = held.flagged)
    }

    /** A MeshCore quoted reply's columns, as [meshcoreQuote] settled them. */
    private class MeshcoreQuoted(
        val ref: ReplyRef,
        val check: Int,
        val flagged: Boolean,
    )

    private fun MessageEntity.withMeshcoreQuote(quoted: MeshcoreQuoted?): MessageEntity =
        if (quoted == null) this else withReply(quoted.ref).copy(replyCheck = quoted.check, replyToFlagged = quoted.flagged)

    /**
     * A MeshCore One reaction heard on the MeshCore room's channel (ADR 2026-11.gsqu's 2026-11-21 amendment, under the
     * design passes' lora and security findings). Under [heardPostLock], so a replayed target drained ahead of it has
     * landed. Every refusal is counted and draws nothing; nothing about it is logged.
     *
     * - **Who.** The claimed name, never resolved: the reactor is `mc:` + the name as cleaned
     *   ([ReactionRepository.MESHCORE_REACTOR_PREFIX]), drawn only in this room and only beside us. No name, or our own
     *   board's ([MeshcorePost.underOwnName]: our own echo, re-aired after the board's seen ring forgot it, or a namesake,
     *   whose lost tapback is the cheaper error), is refused, as is a name or emoji the room moderator flags.
     * - **What.** The one room row the tag names ([ReactionRepository.meshcoreTagged]); none, or two (a tag is 40 bits over
     *   public inputs), places nothing. The name inside the reaction's token is the reactor's claim about the target's
     *   author and is read for nothing.
     * - **Bounds** (a free name is no bound): [ReactionRepository.applyMeshcore] holds the claimed names per post and on
     *   the phone, evicting the oldest. Stamped on arrival ([heardStamp]), so a sender's later emoji replaces their earlier
     *   one, and a replay of the same emoji changes nothing and notifies nothing.
     * - **Notified** only on a post we wrote, one line per post ([meshcoreReactionKey]) that the newest reactor replaces.
     */
    private suspend fun deliverMeshcoreReaction(
        post: MeshcorePost,
        reaction: MeshcoreReactions.Parsed,
    ) {
        val name = post.name?.takeIf { NameKey.of(it).isNotEmpty() }
        val ourOwn = synchronized(ownMeshcoreReactions) { FrameId.forMeshcorePost(post.timestampSecs, post.raw) in ownMeshcoreReactions }
        if (name == null || post.underOwnName || ourOwn) {
            metrics.onDropped(DropReason.MESHCORE_REACTION_REFUSED)
            return
        }
        val targets = reactions.meshcoreTagged(reaction.tag)
        val target = targets.singleOrNull()
        if (target == null) {
            metrics.onDropped(DropReason.MESHCORE_REACTION_UNPLACED)
            return
        }
        if (classifyText("$name: ${reaction.emoji}", "incoming", true)) {
            metrics.onDropped(DropReason.MESHCORE_REACTION_REFUSED)
            return
        }
        val entity =
            ReactionEntity(
                messageId = target.id,
                reactorNodeId = ReactionRepository.MESHCORE_REACTOR_PREFIX + name.clampToUtf16(MeshcoreMentions.NAME_MAX_BYTES),
                emoji = reaction.emoji,
                updatedAt = heardStamp(),
            )
        val applied = reactions.applyMeshcore(entity)
        repeat(applied.evicted) { metrics.onDropped(DropReason.MESHCORE_REACTION_EVICTED) }
        if (applied.changed) noticeMeshcoreReaction(target, name, reaction.emoji, entity.updatedAt)
    }

    /**
     * The row-id keys ([FrameId.forMeshcorePost]) of the MeshCore One reactions this phone queued, newest last, bounded
     * ([OWN_MESHCORE_REACTIONS_MAX]): an exact echo of one is ours whatever our board is named when it comes back. In memory
     * only; past a restart, [MeshcorePost.underOwnName] is the guard.
     */
    private val ownMeshcoreReactions = LinkedHashSet<String>()

    /** Records [rowId], the key our queued MeshCore reaction's post will be read under, so its echo is never a stranger's. */
    internal fun noteOwnMeshcoreReaction(rowId: String) {
        synchronized(ownMeshcoreReactions) {
            ownMeshcoreReactions.remove(rowId)
            ownMeshcoreReactions += rowId
            while (ownMeshcoreReactions.size > OWN_MESHCORE_REACTIONS_MAX) ownMeshcoreReactions.remove(ownMeshcoreReactions.first())
        }
    }

    /**
     * [noticeReaction]'s MeshCore room twin: "Reacted 👍 to “…”" on a post we wrote, from a claimed name worn as the room's
     * posts wear theirs ([heardSpeaker]: quoted and marked, keyed on the name's hash, no face), on one line per post
     * ([meshcoreReactionKey]) that the newest reactor replaces — a flood of fresh names is one line, never one each.
     */
    private suspend fun noticeMeshcoreReaction(
        target: MessageEntity,
        name: String,
        emoji: String,
        at: Long,
    ) {
        val me = identity.nodeId()
        if (!target.writtenBy(me)) return
        if (!isAccepted(target.conversationId, me)) return
        val labels = notificationLabels()
        val snippet =
            if (target.hiddenByFilter(settings.contentFilteringEnabled.first())) {
                labels.hidden
            } else {
                reactionSnippet(GeoUri.describe(target.body, labels.location), attachmentLabel = null)
            }
        val env =
            RelayEnvelope(type = FrameType.CHAT, id = target.id, senderId = me, sentAt = at, payload = ByteArray(0))
        val origin =
            MeshPostOrigin(
                node = MeshPostOrigin.MESHCORE_NODE,
                name = name,
                channel = null,
                hops = null,
                snrDeci = null,
                viaMqtt = false,
            )
        notifyWithBody(
            env,
            target.conversationId,
            labels.reaction.format(Locale.getDefault(), emoji, snippet),
            origin = origin,
            key = meshcoreReactionKey(target.id),
        )
    }

    /**
     * One compact LoRa DM our board took and [app.getknit.knit.mesh.crypto.LoraDirectSeal] opened (ADR 2026-10.x9fa) —
     * the `LoraDirectInbox` door. The **trust boundary** is the seal's: the packet authenticated under the pair key of
     * [OpenedDirect.peerId], whom the pairTag index named and never the packet, inside the replay window. Nothing here
     * is a `WireEnvelope`: the [RelayEnvelope] built below carries [deliverChat]'s four reads (id, sender, recipient,
     * sentAt) with the sender from the index and the recipient us, and is never originated, custodied or relayed.
     * Nothing here feeds the reset heuristic, and no ratchet is touched: the signed copy still opens through
     * `lora_direct_seen`'s branch of [decryptAndDeliver] when it arrives.
     *
     * Exactly three shapes are taken, decoded with the v3 compact schema (Crypto 3); anything else — a reset, a seed, a
     * profile, a scope config, a transfer, a call, a plaintext that will not decode — is dropped as
     * [DropReason.LORA_DIRECT_REFUSED]:
     * - **a message** (`ctl` null): refused and acked if `lora_direct_seen` holds its id (delivered, or delivered and
     *   deleted — a replay inside the window must not bring a row back) or the row exists (its signed copy came first:
     *   this re-ack is how a lost compact ✓✓ is retried), from this sender: the row's sender decides when there is a
     *   row, the mark's when there is none, and another sender's is not this frame's (no row, no mark, no ✓✓; the
     *   inline acks still apply). Otherwise [deliverChat] — moderation, the quote judge, the
     *   notification, the attachment's pull — with a persist that writes the row, its mark and its inline acks in one
     *   transaction, then the ✓✓ through [acknowledge] on [DeliveryPlane.LoRa] (the coalescer, ADR 054).
     * - **a `CTL_RECEIPT`**: [applySealedReceipt] per id, whose `recipientOf(ackId) == sender` guard is the pair's own.
     * - **a `CTL_REACTION`**: [applySealedReaction], last-writer-wins on the sender's stamp; [noticeReaction] after
     *   the commit. Receipts and reactions keep no mark: both are idempotent.
     *
     * A blocked sender gets nothing, not even a ✓✓, as on the signed path's DM arm. Serialised per process
     * ([loraDirectLock]): the plane delivers each packet on its own coroutine, and two copies of one id must not both
     * pass the gates and notify twice. Never throws.
     */
    internal suspend fun deliverLoraDirect(opened: OpenedDirect) {
        runCatchingUnlessCancelled { loraDirectLock.withLock { deliverLoraDirectLocked(opened) } }
            .onFailure { Log.w(TAG, "lora direct ${opened.frameId} from ${opened.peerId}: ${it.message}") }
    }

    /**
     * Serialises [deliverLoraDirect]: never taken inside a transaction. A held batch that fills flushes under it
     * ([DmAckCoalescer.hold] into `MeshManager.flushDmAcks`), so a seal, and with it a transaction and the ratchet mutex,
     * can sit inside this lock, in that order only. Nothing that holds either may come back for it.
     */
    private val loraDirectLock = Mutex()

    @Suppress("ReturnCount") // a refusal ladder, as decryptAndDeliverV2's
    private suspend fun deliverLoraDirectLocked(opened: OpenedDirect) {
        val me = identity.nodeId()
        val sender = opened.peerId
        if (sender == me) return // the index never holds us (45763fb6); belt and braces
        val plain = MessageContentV2.decode(opened.plaintext)
        if (plain == null || !plain.isSupported() || !admitsLoraDirect(plain)) {
            metrics.onDropped(DropReason.LORA_DIRECT_REFUSED)
            return
        }
        if (sender in settings.blockedNodeIds.first()) return
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = opened.frameId,
                senderId = sender,
                sentAt = opened.sentAtMs,
                recipientId = me,
                payload = ByteArray(0),
            )
        val plane = DeliveryPlane.LoRa
        when (plain.ctl) {
            MessageContent.CTL_RECEIPT -> {
                db.withWriteTransaction { applyReceiptIds(env, plain, plane) }
            }

            MessageContent.CTL_REACTION -> {
                db.withWriteTransaction { applySealedReaction(env, plain.rp) }?.let { noticeReaction(env, it) }
            }

            else -> {
                deliverLoraDirectChat(env, plain, me, plane)
            }
        }
    }

    /**
     * The compact door's shapes (Crypto 3): a message, a receipt or a reaction, and none of the payloads only a ctl carries
     * — a seed, a scope config, a profile, a transfer, a call, a presence key (ADR 2026-11.xp6d: a key that rode the
     * compact door would have reached us off a link, which its sender never does).
     */
    private fun admitsLoraDirect(plain: MessageContent): Boolean =
        (plain.ctl == null || plain.ctl == MessageContent.CTL_RECEIPT || plain.ctl == MessageContent.CTL_REACTION) &&
            plain.gk == null &&
            plain.sc == null &&
            plain.pr == null &&
            plain.xf == null &&
            plain.cl == null &&
            plain.pk == null

    private suspend fun deliverLoraDirectChat(
        env: RelayEnvelope,
        plain: MessageContent,
        me: String,
        plane: DeliveryPlane,
    ) {
        // Which sender holds this id: the row's when there is one (read first, as `alreadyDelivered` reads it), the
        // mark's only when there is none (a mark with no row is a deleted message, and stays deleted). Only this
        // sender's own row or mark draws the re-ack (the compact ✓✓'s retry); another sender's is not this frame's.
        // An edit writes no row: an edit some door already opened under this id answers from `edit_seen` (ADR 2026-12.awwd).
        val holder = messages.senderOf(env.id) ?: loraSeen.find(env.id)?.peerId ?: editSeenHolder(env.id, env.senderId)
        if (holder == env.senderId) {
            // A second copy — a MeshCore retry after a lost board ack is new ciphertext (ADR 2026-11.gsqu §2) — absorbed.
            metrics.onLoraDirectDuplicate()
            acknowledge(env, me, plane)
            return
        }
        if (holder != null) {
            // The inline acks are this sender's, authenticated by the pair seal and idempotent: they still apply.
            metrics.onDropped(DropReason.ROW_HELD_BY_OTHER_SENDER)
            db.withWriteTransaction { applyInlineAcks(env, plain, plane) }
            return
        }
        // An edit (ADR 2026-12.awwd), in this door's one transaction: marked with its step still owed (the signed copy runs
        // it through loraDirectCopyTaken and marks it done), unless a copy committed since the gate took the id first.
        plain.ed?.let { seq ->
            deliverEdit(env, plain, seq, me, plane) { inTxn ->
                db.withWriteTransaction {
                    if (loraSeen.find(env.id) == null && inTxn() !is EditStep.Refused) {
                        loraSeen.recordIfAbsent(env.id, env.senderId, clock(), ratchetDone = false)
                    }
                    applyInlineAcks(env, plain, plane)
                }
                true
            }
            return
        }
        deliverChat(
            env,
            plaintextContent(ChatContent(body = ""), plain),
            me,
            Conversations.idFor(env.senderId, me, me),
            plane,
            plain,
            persist = { row ->
                db.withWriteTransaction {
                    // Asked again inside the write: a signed copy may have committed since the gate. The same rule
                    // decides; another sender's row or mark takes neither a row nor a mark from this copy.
                    val inside = messages.senderOf(env.id) ?: loraSeen.find(env.id)?.peerId
                    val ours = inside == null || inside == env.senderId
                    if (ours && loraSeen.recordIfAbsent(env.id, env.senderId, clock(), ratchetDone = false)) {
                        // An edit that landed before this original folds in now, with its verdict (ADR 2026-12.awwd).
                        if (messages.saveIfAbsent(row)) foldHeldEdit(row)
                    }
                    // The pair seal authenticated these whatever the id names, and they are idempotent: applied here,
                    // since no other copy of this frame will bring them.
                    applyInlineAcks(env, plain, plane)
                    ours
                }
            },
            persistDecides = true,
        )
    }

    /**
     * What a heard post's XEdDSA signature proves, decided here and nowhere else (`MessageEntity.ORIGIN_*`).
     *
     * The strong answer needs two things a contact's own signed profile supplied: the claim that they hold
     * this node number, and the Curve25519 key that board signs under (`peers.loraKey`). With both, the
     * signature is checked on this phone over the bytes as heard and the exact input firmware 2.8.1 signs — the
     * whole `Data` envelope (`XeddsaVerify.verify`; 2.8.0's layout is dropped, ADR 2026-09.ggq4's 2026-10-29
     * amendment) — a pass binds the words to *their* radio, and a failure means some other radio is using their
     * number (or a withdrawn 2.8.0 board), which is worse than a stranger and is recorded as such. Without a
     * key to check against, the most a post can be is what our own board vouched for
     * (`MeshPacket.xeddsa_signed`: the radio that has been using the number signed it), and an unsigned post
     * proves nothing either way — pre-2.8 radios never sign, and a post past the signature cliff cannot.
     */
    private fun judgeMeshPostSignature(
        post: MeshPost,
        contact: PeerEntity?,
    ): Int {
        val key = contact?.loraKey?.let { runCatching { b64d(it) }.getOrNull() }
        val signature = post.signature
        // Without the envelope 2.8.1 signs there is nothing to check the signature over: no verdict, never a
        // mismatch — a real contact must not be recorded as spoofed because a path dropped the fields.
        val fields = post.signedFields
        return when {
            key != null && signature != null && fields != null -> {
                val ok =
                    XeddsaVerify.verify(
                        curvePub = key,
                        from = post.node.toUInt(),
                        id = post.packetId.toUInt(),
                        portnum = MeshtasticProto.PORT_TEXT_MESSAGE,
                        payload = post.payload,
                        signature = signature,
                        fields = fields,
                    )
                if (ok) {
                    metrics.onMeshPostVerified()
                    MessageEntity.ORIGIN_SIGNED_BY_CONTACT
                } else {
                    // Once per post, after both 2.8.1 candidates failed.
                    metrics.onMeshPostSignatureMismatch()
                    Log.w(TAG, "mesh post from ${meshNodeLabel(post.node)}: signature does not match ${contact.nodeId}'s board key")
                    MessageEntity.ORIGIN_SIGNATURE_MISMATCH
                }
            }

            post.boardVerified -> {
                metrics.onMeshPostBoardVerified()
                MessageEntity.ORIGIN_SIGNED_BY_BOARD
            }

            else -> {
                MessageEntity.ORIGIN_UNSIGNED
            }
        }
    }

    /**
     * The one thing [handleChat] still does for a *blocked* sender: send the best-effort broadcast/group
     * delivery tick, so their ✓✓ isn't stranded when we're their only reachable acker (see the block-branch
     * comment for why that tick is fragile and why blocking must stay invisible). A group message ticks only
     * when we're actually a member locally (not merely relaying it, and not a group we've left) — the same
     * recipient gate [reconcileGroup] applies on the delivery path, minus the state mutation. A DM is never
     * acked here. [AckSync.owe] sends now and retries until it lands or ages out, and no-ops for our own
     * frame looping back — so this is convergence-neutral (a new receipt origination, never a custody/relay
     * decision) and matches the "block is read only on the local delivery path" rule.
     */
    private suspend fun ackBlockedRoomChat(env: RelayEnvelope) {
        val group = env.group
        if (group != null) {
            // Group message: tick only when we're actually a member locally (not merely relaying it, and not
            // a group we've left) — the recipient gate reconcileGroup applies on the deliver path, minus the mutation.
            val local = groups.find(group.id)
            if (local != null && !local.left) ackSync.owe(env.id, env.senderId, escalatable = true)
        } else if (env.recipientId == null) {
            // Broadcast room: no addressee, so everyone is a recipient — always tick.
            ackSync.owe(env.id, env.senderId)
        }
        // A DM (recipientId set) is deliberately not acked for a blocked sender — see handleChat's block comment.
    }

    /**
     * For an encrypted DM/group frame, decrypts it (dropping it on any failure) and delivers the
     * plaintext; a plaintext (broadcast) frame is delivered as-is. The sender's signature was already
     * verified over the whole frame in [verifyInbound]. Decryption is wrapped so a failure NEVER throws
     * out of the inbound handler — the router schedules the relay *after* onDeliver returns, so an
     * exception here would silently stop us forwarding the frame to other peers.
     */
    private suspend fun decryptAndDeliver(
        env: RelayEnvelope,
        content: ChatContent,
        me: String,
        conversationId: String,
        plane: DeliveryPlane,
        signed: Boolean = true,
        source: InboundFrame? = null,
    ) {
        val enc = content.enc
        // The unsigned door (ADR 059) admits one envelope shape — v3, DM form — and it is judged before any
        // other branch can act on the frame: its AEAD is the authenticator, so nothing may run ahead of a
        // successful open. Not the plaintext branch, and not the exists-gate below, which would otherwise
        // let anyone who overheard a DM id on the air make us seal and flood a receipt for it.
        if (refusedAtTheDoor(env, enc, signed)) return
        if (enc == null) {
            // The room's composer offers no mic and no paperclip, but that is the sender's choice: a voice note or a
            // file named in a room post would land unscreened, so the receiver drops it (RoomAttachments). A post that
            // was only that attachment keeps no row, as a blocked sender's does not, and is acked the same way.
            if (RoomAttachments.dropsWhole(env, content)) {
                acknowledge(env, me, plane)
                return
            }
            deliverChat(env, RoomAttachments.admitted(env, content), me, conversationId, plane, via = source?.fromNodeId)
            return
        }
        // The already-have-it gate: custody re-serves the same ciphertext routinely (the 60s re-offer
        // loop; the SeenSet is in-memory, 10 min, per mesh session), and decrypt used to run on every
        // copy. Skipping it once the row exists is what lets the v2 ratchet actually DELETE used
        // message keys (forward secrecy), and spares v1 an HPKE unwrap per re-serve. A re-delivery is
        // rare now that we custody our own inbound DMs, but not gone: a carrier whose quota kept a DM ours
        // evicted re-serves it every exchange, and a back-fill fed by two holders relays one holder's copy
        // to us past our seen window (#176). Each gets acknowledge's answer, which for a DM to us off the
        // board is bounded: one sealed receipt per session root, re-sealed only once ours has left our
        // custody or its re-arm floor has passed (DmReAckLedger, ADR 2026-10.8hn6), and sealed only as an
        // answer under a session the author holds (ADR 2026-10.x9fa). For an author who reads only the
        // cleartext form, every copy is still answered.
        if (signed && alreadyDelivered(env, enc, me, plane)) return
        when {
            // v2's two forms share the version and split on addressing (see EncEnvelope's kdoc):
            // group-addressed carries the sender-key header `g`, a DM the epoch-ratchet header `r`. The
            // group form is v2 only; v3 (ADR 059) is the DM form's compact sibling and takes the same arm.
            enc.v == EncEnvelope.VERSION_RATCHET && env.group != null -> {
                runCatchingUnlessCancelled {
                    decryptAndDeliverGroup(
                        env,
                        content,
                        enc,
                        me,
                        conversationId,
                        plane,
                        source?.fromNodeId,
                    )
                }.getOrElse {
                    Log.w(TAG, "drop group ratchet chat ${env.id}: ${it.message}")
                    metrics.onDropped(DropReason.DECRYPT_FAILED)
                }
            }

            EncEnvelope.isDmRatchetVersion(enc.v) -> {
                runCatchingUnlessCancelled { decryptAndDeliverV2(env, content, enc, me, conversationId, plane, signed, source) }.getOrElse {
                    Log.w(TAG, "drop v2 chat ${env.id}: ${it.message}")
                    metrics.onDropped(DropReason.DECRYPT_FAILED)
                }
            }

            else -> {
                decryptAndDeliverV1(env, content, enc, me, conversationId, plane, signed, source)
            }
        }
    }

    /**
     * [decryptAndDeliver]'s v1 arm (and any version past [EncEnvelope.MAX_SUPPORTED_VERSION], which [decrypt] drops): a v1 DM
     * from a locked peer is refused first ([refusesV1Dm], the pqxdh contract §8), then the static wrap opens and delivers.
     */
    @Suppress("LongParameterList") // decryptAndDeliver's own inputs, handed through
    private suspend fun decryptAndDeliverV1(
        env: RelayEnvelope,
        content: ChatContent,
        enc: EncEnvelope,
        me: String,
        conversationId: String,
        plane: DeliveryPlane,
        signed: Boolean,
        source: InboundFrame?,
    ) {
        if (refusesV1Dm(env, enc, me, signed)) return
        val plain =
            runCatchingUnlessCancelled { decrypt(env, enc, me) }.getOrElse {
                Log.w(TAG, "drop encrypted chat ${env.id}: ${it.message}")
                null
            } ?: return
        // An edit (ADR 2026-12.awwd): no ratchet step to commit with, so its write is one transaction of its own.
        val seq = plain.ed
        if (plain.ctl == null && seq != null) {
            deliverEdit(env, plain, seq, me, plane) { inTxn ->
                db.withWriteTransaction { inTxn() }
                true
            }
            return
        }
        deliverChat(
            env,
            plaintextContent(content, plain),
            me,
            conversationId,
            plane,
            plain,
            via = source?.fromNodeId,
            // The default's insert-if-absent, in one transaction with the fold of an edit held for this row.
            persist = { row ->
                db.withWriteTransaction {
                    val saved = messages.saveIfAbsent(row)
                    if (saved) foldHeldEdit(row)
                    saved || !heldByAnother(messages.senderOf(row.id), row.senderId)
                }
            },
        )
    }

    /**
     * The two gates a signed frame meets before any decrypt, true when one took it. A DM a compact LoRa copy already
     * delivered (ADR 2026-10.x9fa) is judged first: past the exists-gate its signed copy would be acked unopened, its
     * message key left a skipped key and an X3DH init it carries never processed. The exists-gate's re-ack is also the
     * ✓✓'s one retry over LoRa: a compact copy landing after its signed copy comes through `deliverLoraDirect`'s twin
     * of this gate and is acked again, which re-sends a compact ✓✓ that was lost.
     *
     * The row is read **before** the mark, and its answer kept for after it (#261). The two copies run on two coroutines
     * and this gate takes no lock; the compact copy writes mark and row in one transaction. Mark first, a compact commit
     * landing between the reads gave no mark and a row, and the signed copy was acked unopened as an unmarked
     * re-delivery: a first contact's init never processed. Row first, a row the compact copy wrote means its mark is
     * visible to the read after it (a v1 row, one from before the marks, or a non-pinned peer's has none and takes the
     * exists-gate), and a row not seen still decides nothing until the mark is read — a mark without a row is a deleted
     * message (it stays deleted, Q2), or a compact copy's or a sibling signed copy's commit that landed in between, and
     * each takes [loraDirectCopyTaken].
     * Nothing seen leaves the decrypt path, whose persist checks for the compact row inside its commit.
     *
     * The row read is of its sender, and a row another sender holds is decided on it before the mark can take the copy
     * ([heldByOtherSender]): that row is not this frame's, whatever a mark beside it says.
     */
    private suspend fun alreadyDelivered(
        env: RelayEnvelope,
        enc: EncEnvelope,
        me: String,
        plane: DeliveryPlane,
    ): Boolean {
        val holder = messages.senderOf(env.id)
        if (holder != null && holder != env.senderId) return heldByOtherSender(env, enc, me, plane)
        val held = holder != null
        if (env.group == null && loraDirectCopyTaken(env, enc, me, plane)) {
            settleOpened(env)
            return true
        }
        if (!held) {
            // An edit writes no row, so `edit_seen` stands in for one (ADR 2026-12.awwd): an edit this sender's frame under
            // this id already applied or held is delivered, and re-acked as a held row is; another sender's frame under an
            // honest edit's id takes the held-by-another step and writes nothing.
            val editHolder = editSeenHolder(env.id, env.senderId) ?: return false
            if (editHolder != env.senderId) return heldByOtherSender(env, enc, me, plane)
        }
        // No mark: a v1 copy, or a row from before the marks. Its receipt's own first seal may have minted our init (a
        // v1 first contact), and a re-seal past the floor rides that init rather than wait on an answer (NB1).
        acknowledge(env, me, plane, reDelivery = true, rideOwnFirstContact = true)
        // The DM is held: a reopen guard on its id has nothing left to wait for (#347).
        settleOpened(env)
        return true
    }

    /**
     * A signed frame whose id names a row another sender holds ([alreadyDelivered]): true when it was taken here. That row
     * is not this frame's, so nothing is written, shown or acknowledged for it, and no mark is recorded. A v2/v3 DM to us
     * still takes its ratchet step ([ratchetOnly] with `heldId`, leaving any mark alone): left unopened, its key would sit
     * as a skipped key and an X3DH init it carries would go unprocessed. A step that fails is counted here alone and never
     * reaches [onRatchetFailure]: the refusal is about the id, not the session.
     *
     * A control frame never writes a row, so a row does not decide it: a header carrying `FLAG_RESET`, and a frame whose
     * peeked plaintext is a ctl, answer false and take the ordinary decrypt path, where a reset is opened or held at its
     * floor (ADR 2026-09.qerd, ADR 2026-11.sfms), a seed is parked or adopted, and a re-serve ends as a duplicate. A reset
     * is never stepped here: past this gate unopened, it would leave the incidental floor to stand in for it (#85/#86).
     */
    private suspend fun heldByOtherSender(
        env: RelayEnvelope,
        enc: EncEnvelope,
        me: String,
        plane: DeliveryPlane,
    ): Boolean {
        if (env.group == null && env.recipientId == me && EncEnvelope.isDmRatchetVersion(enc.v)) {
            if (enc.r?.let { it.flags and RatchetHeader.FLAG_RESET != 0 } == true) return false
            val taken =
                runCatchingUnlessCancelled { ratchetOnly(env, enc, me, plane, heldId = true) }.getOrElse {
                    Log.w(TAG, "held-id step ${env.id.take(ID_CHARS)}: ${it.javaClass.simpleName}")
                    true
                }
            if (!taken) return false
        }
        metrics.onDropped(DropReason.ROW_HELD_BY_OTHER_SENDER)
        // The id is taken, by the row's own sender: nothing under it can open here any more (#347).
        settleOpened(env)
        return true
    }

    /**
     * The signed copy of a DM whose row a compact LoRa copy wrote (`lora_direct_seen`, ADR 2026-10.x9fa), or that one
     * could still bring back: true when it was taken here, and the caller stops. A marked v2/v3 copy whose ratchet step
     * has not run opens through the ratchet alone ([ratchetOnly]); a copy whose step already ran, and a v1 copy, have
     * nothing left to do. Either way it is acked exactly as the exists-gate acks a re-served DM. Only a mark from the
     * same authenticated sender counts: a frame id is cleartext on the air, and another peer's frame under it is not this
     * DM's copy.
     */
    private suspend fun loraDirectCopyTaken(
        env: RelayEnvelope,
        enc: EncEnvelope,
        me: String,
        plane: DeliveryPlane,
    ): Boolean {
        if (env.recipientId != me) return false
        val mark = loraSeen.find(env.id) ?: return false
        if (mark.peerId != env.senderId) return false
        if (!mark.ratchetDone && EncEnvelope.isDmRatchetVersion(enc.v)) {
            runCatchingUnlessCancelled { ratchetOnly(env, enc, me, plane) }.onFailure {
                metrics.onDropped(DropReason.LORA_DIRECT_RATCHET_MISSED)
                Log.w(TAG, "lora direct ratchet-only ${env.id}: ${it.message}")
            }
        }
        // An answer: sealed only under a session the author holds (`RatchetSessions.sealAnswer`). After a ratchet-only
        // open that took their init it is ours as responder; after one that failed (a restore's old era) it is declined,
        // and nothing cleartext goes in its place — the compact ✓✓ already answered over the board. And a re-delivery:
        // every signed-first DM from a pinned peer is marked, so a re-served signed copy lands here, not at the
        // exists-gate, and the once-per-era bound (ADR 2026-10.8hn6) must hold here too or #176's loop is back for
        // every pinned author. The ledger only skips where a receipt sealed in the root held now is still live.
        acknowledge(env, me, plane, reDelivery = true)
        return true
    }

    /**
     * The ratchet step of a signed DM whose message a compact LoRa copy already delivered (ADR 2026-10.x9fa, Crypto 1):
     * the same lock-free peek and committed re-open [decryptAndDeliverV2] runs, so the session advances, an X3DH init is
     * processed and the key is consumed exactly as it would be with no LoRa leg — and the commit writes nothing but the
     * mark's `ratchetDone` and the inline acks the compact copy may have shed to fit one packet (idempotent; they ride
     * this copy). No row, no moderation, no notification. A failed open is its own count and **never** feeds
     * [onRatchetFailure]: the message itself already landed, and a peer whose session we cannot follow shows it again on
     * the next ordinary frame, where the heuristic's evidence rules apply. [IntroSync.onPeerFrameOpened] still runs after
     * the commit (ADR 2026-09.pz9g): an init answered here is answered once.
     *
     * With [heldId] it is [heldByOtherSender]'s step: the mark under this id, if any, is not this frame's to touch, a miss
     * is that gate's count and not [DropReason.LORA_DIRECT_RATCHET_MISSED] (a compact copy's), and a plaintext that is a
     * ctl is not stepped at all — false, so the caller sends it down the ordinary decrypt path. True otherwise.
     */
    @Suppress("ReturnCount") // the same gate ladder as decryptAndDeliverV2
    private suspend fun ratchetOnly(
        env: RelayEnvelope,
        enc: EncEnvelope,
        me: String,
        plane: DeliveryPlane,
        heldId: Boolean = false,
    ): Boolean {
        val missed: (Any?) -> Unit = { why -> ratchetOnlyMissed(env.id, heldId, why) }
        val wireHeader = enc.r
        val peerIkPub = pinnedDhKey(env.senderId)
        if (wireHeader == null || !dmShapeValid(enc) || peerIkPub == null) {
            missed(null)
            return true
        }
        val nonce = carriedNonce(enc)
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, env.recipientId.orEmpty())
        val now = System.currentTimeMillis()
        val peek = ratchet.peekOpen(me, env.senderId, peerIkPub, wireHeader, nonce, enc.ct, aad, now, env.sentAt)
        if (peek !is RatchetEngine.OpenOutcome.Opened) {
            missed(peek)
            return true
        }
        val plain = decodePlaintext(enc, peek.plaintext)
        if (heldId && plain?.ctl != null) return false
        var opened: RatchetSessions.OpenedUnder? = null
        val committed =
            db.withWriteTransaction {
                ratchet.commitOpen(me, env.senderId, peerIkPub, wireHeader, nonce, enc.ct, aad, now, env.sentAt) { under ->
                    opened = under
                    if (!heldId) loraSeen.markRatchetDone(env.id)
                    if (plain != null && plain.ctl == null) applyInlineAcks(env, plain, plane)
                }
            }
        // The peek opened and the re-open under the lock did not: the session moved in between. Counted and logged
        // like any other missed ratchet-only step, never fed to the reset heuristic; it used to pass in silence, the
        // one exit of this step that left no trace (a KNIT_LAB_BOARDS restore pair ended with no session and none).
        if (!committed) missed("the commit refused what the peek opened")
        if (committed) {
            settleOpened(env)
            afterKindRule(env, me, opened, reSeals = true, signed = true)
            onPeerFrameOpened(env.senderId, wireHeader.init?.eph, wireHeader.flags and RatchetHeader.FLAG_RESET != 0)
            if (!heldId) backFillThumb(env, me, plain)
        }
        return true
    }

    /**
     * A [ratchetOnly] step that did not run: a compact copy's miss is [DropReason.LORA_DIRECT_RATCHET_MISSED]; a held id's
     * is [heldByOtherSender]'s own count. Logged with [why] when there is one, the id cut to [ID_CHARS].
     */
    private fun ratchetOnlyMissed(
        frameId: String,
        heldId: Boolean,
        why: Any?,
    ) {
        if (!heldId) metrics.onDropped(DropReason.LORA_DIRECT_RATCHET_MISSED)
        val step = if (heldId) "held-id step" else "lora direct ratchet-only"
        if (why != null) Log.w(TAG, "$step ${frameId.take(ID_CHARS)}: $why")
    }

    /** The decrypted [MessageContent] substituted into the cleartext [ChatContent] shell for delivery. */
    private fun plaintextContent(
        content: ChatContent,
        plain: MessageContent,
    ): ChatContent =
        content.copy(
            body = plain.body,
            mentions = plain.mentions,
            attachmentHash = plain.attachmentHash,
            attachmentMime = plain.attachmentMime,
            enc = null,
            replyTo = plain.replyTo,
            // The room's own fields, never read off an encrypted frame's shell: a DM's size and video ride sealed.
            attachmentSize = null,
            video = null,
            // Only the plaintext's styles: a shell's cleartext "s" is the carrier-visible half and never formats a
            // sealed message (ADR 2026-10.p95v).
            styles = plain.styles,
            // Nor a shell's declared languages (ADR 2026-10.t2h6's 2026-10-29 amendment): a sealed message's ride in its
            // plaintext, or not at all.
            lang = plain.lang,
            reads = plain.reads,
            // Nor a shell's thumb (ADR 2026-11.sv25): a sealed message's rides in its plaintext ([deliverChat] reads
            // `sealed.thumb`), and the cleartext half is a carrier's to write.
            thumb = null,
            // Nor a shell's album tag (ADR 2026-12.tpnz): only the plaintext's, which its decoder already admitted.
            al = plain.al,
        )

    /**
     * The v2 (epoch-ratchet) decrypt-and-deliver. Two-phase against [RatchetSessions]' concurrency
     * contract: a lock-free peek yields the plaintext for moderation/row-building, then the persist
     * hook handed to [deliverChat] re-opens on fresh state and commits the ratchet delta atomically
     * with the message row (`db.withWriteTransaction` outer, session lock inner). Typed engine failures map
     * to drop reasons — all delivery-local; the frame already custodied and will still relay.
     */
    @Suppress("ReturnCount") // a drop-reason gate ladder; early returns ARE the readable form (cf. decrypt)
    private suspend fun decryptAndDeliverV2(
        env: RelayEnvelope,
        content: ChatContent,
        enc: EncEnvelope,
        me: String,
        conversationId: String,
        plane: DeliveryPlane,
        signed: Boolean = true,
        source: InboundFrame? = null,
    ) {
        val wireHeader = enc.r
        // v2/v3/v4 are DM-only; a group-addressed or header-less envelope is malformed by construction, and so is a v4
        // without its post-quantum init or a v2/v3 carrying one ([pqShapeValid]) — refused before any key work, never
        // reset evidence (the pqxdh contract §6).
        if (wireHeader == null || env.group != null || !dmShapeValid(enc)) {
            metrics.onDropped(DropReason.RATCHET_BAD_HEADER)
            return
        }
        val nonce = carriedNonce(enc)
        val peerIkPub = pinnedDhKey(env.senderId)
        if (peerIkPub == null) {
            // Unreachable in practice: verifyInbound already required the pinned bundle.
            metrics.onDropped(DropReason.NO_SENDER_KEY)
            return
        }
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, env.recipientId.orEmpty())
        val now = System.currentTimeMillis()
        val generation = ratchet.rootGeneration(env.senderId)
        val peek = ratchet.peekOpen(me, env.senderId, peerIkPub, wireHeader, nonce, enc.ct, aad, now, env.sentAt)
        if (peek !is RatchetEngine.OpenOutcome.Opened) {
            onRatchetFailure(env, peek, me, now, authenticated = signed, source = source, generation = generation)
            return
        }
        val plain = decodePlaintext(enc, peek.plaintext)
        if (plain == null) {
            metrics.onDropped(DropReason.DECRYPT_FAILED)
            return
        }
        if (!plain.isSupported()) {
            metrics.onDropped(DropReason.UNKNOWN_CONTENT_VERSION)
            Log.w(TAG, "drop chat ${env.id}: unsupported content v=${plain.v}")
            return
        }
        if (unsignedButNotATick(signed, plain)) return
        // A reset re-seals everything unacked itself (handleCtlDm): the kind rule's re-seal would only send it twice.
        val reSealsAbandoned = plain.ctl != MessageContent.CTL_SESSION_RESET
        val commit = v2Commit(env, me, peerIkPub, wireHeader, nonce, enc.ct, aad, now, reSealsAbandoned, signed)
        // Before the roster pin and the commit, settled on every exit (#387's regression).
        val seedAck = seedAckTicket(env, plain)
        try {
            // Decided on the peek, before anything commits: a seed for a group we do not hold yet pins the
            // roster it carries (so the commit below adopts it), or — carrying none — is parked whole with the
            // chain left where it was, so the replay after the roster lands opens it again.
            if (source != null && holdGroupKeyForUnknownGroup(source, plain, me)) {
                seedAck?.settle(SeedAckLedger.Outcome.NotAdopted)
                return
            }
            if (plain.ctl != null) {
                handleCtlDm(env, plain, me, now, plane, commit, source, wireHeader.init?.eph, seedAck)
                return
            }
        } finally {
            // A no-op once settled; otherwise the frame threw or was cancelled past its ticket, the ack's fate unknown.
            seedAck?.settle(SeedAckLedger.Outcome.Failed)
        }
        // An edit (ADR 2026-12.awwd), beside the ctl arm and through the same commit ([dmEditCommit]).
        if (plain.ed != null) return deliverEdit(env, plain, plain.ed, me, plane, dmEditCommit(env, plain, plane, commit))
        deliverChat(
            env,
            plaintextContent(content, plain),
            me,
            conversationId,
            plane,
            plain,
            via = source?.fromNodeId,
            persist = persistWithInlineAcks(env, plain, plane, commit, markSeen = true),
            persistDecides = true,
        )
    }

    /**
     * A seed's ack ticket ([SeedAckLedger]), null for any other frame. Taken before the seed can pin its group's roster or
     * commit: either write can accept the group and wake the acceptance watcher, whose ack on accept waits on the ticket
     * so it does not repeat the ack the pipeline seals (#387's regression). Never inside the commit, and the caller
     * settles it on every exit.
     */
    private fun seedAckTicket(
        env: RelayEnvelope,
        plain: MessageContent,
    ): SeedAckLedger.Ticket? =
        plain.gk
            ?.takeIf { plain.ctl == MessageContent.CTL_GROUP_KEY }
            ?.let { seedAcks.begin(it.groupId, env.senderId) }

    /**
     * What a commit that took the peer's post-quantum init over our own classical one owes (the pqxdh contract §8), read
     * from [opened]: the re-seal of our DMs since its `abandonedOwnInitAt` (unless [reSeals] is off: the peer's reset
     * re-seals them itself), the ✓✓ that rode the abandoned init ([reAckAbandonedEra], always: nothing of the peer's
     * re-sends our ticks), when that init was our own reset (`abandonedOwnReset`), the reset's ask again
     * ([askResetAgain]), and on a [signed] frame read under a classical remnant, F4's owed reset ([oweResetOnRemnant]).
     */
    private suspend fun afterKindRule(
        env: RelayEnvelope,
        me: String,
        opened: RatchetSessions.OpenedUnder?,
        reSeals: Boolean,
        signed: Boolean,
    ) {
        if (opened == null) return
        val peerId = env.senderId
        val abandonedAt = opened.abandonedOwnInitAt
        if (reSeals && abandonedAt != null) resealAbandonedInit(peerId, abandonedAt)
        opened.abandonedOwnRootTag?.let { reAckAbandonedEra(peerId, me, it) }
        // No reset goes to a stranger (revision 10): only a kept peer is asked again.
        if (opened.abandonedOwnReset && pqKeepSet().keeps(peerId)) askResetAgain(peerId, me)
        // A classical remnant only (revision 28), and only a signed frame's: an unsigned tick is anyone's bytes on the air.
        val remnantEph = opened.remnantInitEph?.takeIf { signed && opened.remnantInitClassical }
        val remnantAt = opened.remnantInitAt
        if (remnantEph != null && remnantAt != null) oweResetOnRemnant(env, me, remnantEph, remnantAt)
    }

    /**
     * F4's owed reset (the pqxdh contract §8, revision 28, replacing revision 22's ask): a signed frame of a locked peer's
     * just opened read-only under a classical remnant — F4's read of a refused reset's follow-up, or the race remnant (#83)
     * — whose init is [eph] at [at]. If the flagged opener never reached us (or reached us and was settled), nothing else
     * starts our v4 reset, since the remnant read refuses and counts nothing; a peer that wiped its state can open nothing
     * under our post-quantum root, and its own classical reset arm only re-seals what F4 reads again, uncounted. So a side
     * whose session is post-quantum and confirmed, on a remnant newer than that session ([remnantPostdates], Q4's clock
     * rule), makes its own v4 `UNREADABLE` reset owed through the downgrade path, uncounted ([onDowngradeRefused] with
     * `counts = false` and the remnant's `at`): the lock re-check, the 6 h reset floor, the group-only budget and qerd's
     * decline, retried at the pin and on the tick. The peer adopts that reset over its own pending classical init by the
     * kind rule, and its `CTL_SESSION_RESET` arm re-seals the peer's 24 h under the post-quantum root.
     *
     * The stamp (revisions 30 and 31, the maintainer's choice) is compared raw ([remnantPostdates]: as responder both sides
     * of the comparison are the peer's own stamps, so a peer whose clock runs ahead is still newer) and stored clamped to
     * `max(now, establishedAt) + MAX_FUTURE_SKEW_MS`, so a forged far-future stamp cannot outlive a session move: the
     * retries re-read it against the session held then: the entry settles by that clock rule alone, with no root tag
     * (revision 33, withdrawing revision 32's tag, the maintainer's choice). A tag settled the debt wrongly when the root
     * moved to the peer's own older v4 reset, delivered late after its wipe, and left our direction dark; the clock rule
     * keeps that debt, at the accepted cost of at most one redundant v4 reset (after another reset of ours while the peer's
     * clock runs ahead, or the peer's own v4 reset stamped within the skew of the stored stamp), as ADR 026 accepts for the
     * heuristic. Every remnant that passes the gate refreshes the sender's owed entry's day ([PqOwedResets.refresh],
     * revision 31), raised or floored, and raises its stored stamp to this remnant's clamped one, never lowering it
     * (revision 37): a re-raise needs a new ephemeral past the 6 h floor, and a still-stuck peer's debt
     * must not expire in between. A re-raise keeps the entry's declines and is not deferred to the previous
     * retry-not-before: it runs the gates at once, and the back-off resumes after it (revision 32).
     *
     * At most once per remnant ephemeral and once per peer per 6 h ([PqRemnantResets], in memory). The frame is claimed in
     * [refusedFrames] only so the settle and defer bookkeeping holds; it is no refusal, so `pqDowngradeRefused`, the declined
     * counter and the refusal log line never move for it. A frame another run already holds ([PqRefusedFrames.Turn.NONE])
     * is left to that run.
     */
    private suspend fun oweResetOnRemnant(
        env: RelayEnvelope,
        me: String,
        eph: ByteArray,
        at: Long,
    ) {
        val peerId = env.senderId
        if (!pqLocked(peerId)) return
        val session = ratchet.sessionFor(peerId) ?: return
        // Compared raw (revision 31): clamped to our clock first, a responder's peer running more than the skew ahead would
        // fall at or below its own `establishedAt`, and its direction would stay dark.
        if (!remnantPostdates(session, at)) return
        val now = downgradeClock()
        // Stored clamped past the session held now (revision 31): a far-future `at` cannot keep the entry passing the gate on
        // each retry once the root has moved past it.
        val storedAt = minOf(at, maxOf(now, session.establishedAt) + Protocol.MAX_FUTURE_SKEW_MS)
        // The refresh raises the entry's stamp to this remnant's too, each clamped at its own read (revision 37): a root
        // established between the two stamps must not settle a debt this newer remnant shows is still owed.
        owedDowngrades.refresh(peerId, now, storedAt)
        if (!remnantResets.take(peerId, eph, now)) return
        if (refusedFrames.claim(peerId, env.id, now) == PqRefusedFrames.Turn.NONE) return
        Log.i(TAG, "a classical remnant from $peerId is newer than our post-quantum session: our reset is owed")
        onDowngradeRefused(env, me, now, counts = false, remnantAt = storedAt)
    }

    /**
     * Whether a classical remnant whose init is stamped [at] (the peer's clock) is newer than [session], which must be
     * post-quantum and confirmed (the pqxdh contract §8, Q4's clock rule): as that root's responder `establishedAt` is the
     * peer's own `init.at`, compared as-is against the raw stamp (revision 31); as its initiator it is our clock, so the peer's stamp gets
     * [Protocol.MAX_FUTURE_SKEW_MS]. Judged on the remnant's init, never the frame's `sentAt`: a DM that waited for a key
     * is flushed under the init with its older stamp, and [isLiveEvidence]'s `sentAt` read would settle it as pre-era.
     */
    private fun remnantPostdates(
        session: RatchetEngine.SessionState,
        at: Long,
    ): Boolean {
        if (!session.rootIsPq || !session.confirmed) return false
        return if (session.weAreInitiator) at + Protocol.MAX_FUTURE_SKEW_MS > session.establishedAt else at > session.establishedAt
    }

    /**
     * The kind rule took [peerId]'s post-quantum init over our own pending classical **reset** (the pqxdh contract §8,
     * revision 10): the peer refused that reset unread — a lock, or a qerd decline — so its recovery half (the 24 h re-seal,
     * the forced seed flush) never ran there. Ask again: a `CTL_SESSION_RESET` sealed under the root we just adopted, as
     * its responder (confirmed only, no init and no flag, so it is no reset of ours and starts no floor), whose arrival runs
     * the peer's ordinary ctl arm. Post-commit and outside the lock; a failure is logged, never thrown. Once sealed and
     * sent, MeshManager's restore hold for the peer ends ([onResetAskedAgain], revision 42): the peer runs the same reset
     * arm, and the hold's own reset would only floor ours. One that fails to seal keeps the hold.
     */
    private suspend fun askResetAgain(
        peerId: String,
        me: String,
    ) {
        runCatchingUnlessCancelled {
            val bundle = pinnedDhKey(peerId) ?: return@runCatchingUnlessCancelled
            val id = FrameId.new()
            val now = clock()
            val aad = MessageCrypto.header(id, me, now, peerId)
            val plaintext = MessageContent(body = "", ctl = MessageContent.CTL_SESSION_RESET).encode()
            val sealed =
                ratchet.sealDm(peerId, bundle, null, plaintext, aad, now, EncEnvelope.VERSION_RATCHET, confirmedOnly = true)
                    ?: return@runCatchingUnlessCancelled
            Log.i(TAG, "asking $peerId again for our reset's recovery, under its post-quantum root")
            originate(
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = id,
                    senderId = me,
                    sentAt = now,
                    recipientId = peerId,
                    payload = WireCodec.encodePayload(ChatContent(enc = sealed)),
                ),
            )
            // The peer's reset arm runs on this ask as on a restore's reset: a hold for one ends (revision 42). Only once it
            // sealed and went; an ask that failed to seal, or threw, keeps the hold for its next trigger.
            onResetAskedAgain(peerId)
        }.onFailure { Log.w(TAG, "reset ask to $peerId failed: ${it.message}") }
    }

    /**
     * The ✓✓ an abandoned init of ours carried to [peerId] — sealed under [abandonedRootTag], the root of that init — held
     * again and flushed now (the stage 3 lab, F2): a tick for a DM we read while our own classical init was pending rides
     * that init (`sealCtl`'s first contact), a locked peer refuses it unread as a downgrade, and once the kind rule (or our
     * own re-root, or a lost crossing) abandons the init nothing else re-sends it — the peer's DM stays unacked for good.
     * The ordinary flush claims each id, reads the ledger (`ROOT_CHANGED`) and seals under the root we hold now, batched, or
     * holds it again until the peer answers ours. Beside [resealAbandonedInit], which re-seals our DMs. Nothing when the
     * init still stands (ours won). Selected by root and within the ledger's TTL ([DmReAckLedger.sealedUnder]).
     *
     * Toward a peer we are quiet toward — the row ours as responder, never sealed on ([RatchetSessions.neverSealed]), and the
     * peer one the acceptance half refuses (ADR 2026-12.ajfq, #377) — the ids are dropped: a sealed ✓✓ would answer the
     * peer's init and end [RatchetSessions.neverSealed] with no act of the user's, a held one would go out sealed, ungated,
     * at the next root move or heal, and the legacy cleartext receipt floods and is custodied, which ajfq keeps off a DM ✓✓.
     * Unreachable today (a side whose own init was abandoned has sealed, and `sendEpoch` never falls); the guard stays.
     */
    internal suspend fun reAckAbandonedEra(
        peerId: String,
        me: String,
        abandonedRootTag: Long,
    ) {
        val current = ratchet.rootTagFor(peerId) ?: return
        if (current == abandonedRootTag) return
        val ids = dmReAcks.sealedUnder(peerId, abandonedRootTag, clock())
        if (ids.isEmpty()) return
        val session = ratchet.sessionFor(peerId)
        if (session != null && RatchetSessions.neverSealed(session) && !acceptance(me).acceptsPeer(peerId) { groups.active() }) {
            Log.i(TAG, "not re-acking ${ids.size} DM(s) of $peerId: quiet toward it, and the user has not accepted it")
            return
        }
        Log.i(TAG, "re-acking ${ids.size} DM(s) of $peerId whose ticks rode an init of ours now abandoned")
        ids.forEach { holdDeclinedTick(peerId, it) }
        flushContestedTicks(peerId)
    }

    /** [resealSince] for [peerId] after a commit that abandoned our classical init from [since] ([RatchetSessions.OpenedUnder]). */
    private suspend fun resealAbandonedInit(
        peerId: String,
        since: Long,
    ) {
        Log.i(TAG, "took $peerId's post-quantum init over our classical one: re-sealing our unacked DMs since $since")
        runCatchingUnlessCancelled { resealSince(peerId, since) }.onFailure { Log.w(TAG, "re-seal to $peerId failed: ${it.message}") }
    }

    /**
     * [decryptAndDeliverV2]'s commit: the re-open under the lock inside a write transaction with the caller's row write
     * ([RatchetSessions.commitOpen]), then — after the transaction and outside the session lock, since the hook may seal an
     * answer of its own — the follow-ups of a committed open. The id opened, so a reopen guard on it ends first (#347): a
     * copy waiting on the router's turn then dedups. An open that took a post-quantum init over our own classical one
     * re-seals what we sent under ours (the pqxdh contract §8).
     */
    @Suppress("LongParameterList") // the open's own inputs, handed through
    private fun v2Commit(
        env: RelayEnvelope,
        me: String,
        peerIkPub: ByteArray,
        wireHeader: RatchetHeader,
        nonce: ByteArray?,
        ct: ByteArray,
        aad: ByteArray,
        now: Long,
        reSealsAbandoned: Boolean,
        // False for a tick the unsigned door admitted (ADR 059): it never makes a reset owed ([oweResetOnRemnant]).
        signed: Boolean,
    ): suspend (suspend (RatchetSessions.OpenedUnder) -> Unit) -> Boolean =
        { onOpened ->
            var opened: RatchetSessions.OpenedUnder? = null
            val committed =
                db.withWriteTransaction {
                    ratchet.commitOpen(me, env.senderId, peerIkPub, wireHeader, nonce, ct, aad, now, env.sentAt) { under ->
                        opened = under
                        onOpened(under)
                    }
                }
            if (committed) {
                settleOpened(env)
                afterKindRule(env, me, opened, reSealsAbandoned, signed)
                onPeerFrameOpened(env.senderId, wireHeader.init?.eph, wireHeader.flags and RatchetHeader.FLAG_RESET != 0)
            }
            committed
        }

    /**
     * A DM's ratchet step committed, or its id is settled by a row already held: a reopen guard naming its sender ends
     * (#347), and the frame no longer waits on later state ([mayOpenLater]).
     */
    private fun settleOpened(env: RelayEnvelope) {
        settleReopened(env.id, env.senderId)
        openableLater.opened(env.id, env.senderId)
    }

    /**
     * The v2 persist hook: the message row and the receipts the reply carries inline (ADR 054's piggyback)
     * land in one commit — the same per-id guard as a sealed tick, txn outer and session lock inner. A compact LoRa
     * copy that wrote the row while this copy was being opened (ADR 2026-10.x9fa) keeps it: the commit then only marks
     * the ratchet step done, as [ratchetOnly] would have. With [markSeen], a first arrival is marked done at once — every
     * signed DM from a pinned peer, whatever the capability we hold for them says: a stale profile must not let a compact
     * copy their board re-airs later bring back a row deleted since (one row for 48 h each).
     *
     * A row another sender holds under this id, found inside the commit (it landed after the gate), is not this frame's:
     * the ratchet step and the inline acks still commit, and neither the row (`save` is an upsert, and would replace
     * it) nor a mark is written. The hook then answers false, and [deliverChat] stops short of everything that follows a
     * persist. A row its own sender holds that a sibling signed copy wrote (its mark already says the step ran, or no
     * mark at all) is met the same way: two re-seals of one DM can open at once under a reopen guard (#347), and the
     * second must not save, notify or acknowledge it again. A compact LoRa copy's row is not that case: its mark says
     * the step is still owed, and this copy takes it as before.
     */
    private fun persistWithInlineAcks(
        env: RelayEnvelope,
        plain: MessageContent,
        plane: DeliveryPlane,
        commit: suspend (suspend (RatchetSessions.OpenedUnder) -> Unit) -> Boolean,
        markSeen: Boolean = false,
    ): suspend (MessageEntity) -> Boolean =
        { row ->
            var ours = true
            val _ =
                commit {
                    val holder = messages.senderOf(env.id)
                    ours = holder == null || holder == env.senderId
                    if (ours) {
                        val mark = loraSeen.find(env.id)?.takeIf { seen -> seen.peerId == env.senderId }
                        when {
                            // A sibling signed copy committed first: its row and its step stand.
                            holder != null && (mark == null || mark.ratchetDone) -> {
                                ours = false
                            }

                            // A compact copy's row (or a deleted one's mark): the step only. Its thumb, if the compact copy shed
                            // it, is back-filled by deliverChat after this commit, from this copy's plaintext.
                            mark != null -> {
                                loraSeen.markRatchetDone(env.id)
                            }

                            else -> {
                                messages.save(row)
                                // An edit that landed before this original folds in now, with its verdict (ADR 2026-12.awwd).
                                foldHeldEdit(row)
                                if (markSeen) loraSeen.recordIfAbsent(env.id, env.senderId, clock(), ratchetDone = true)
                            }
                        }
                    }
                    applyInlineAcks(env, plain, plane)
                }
            ours
        }

    /**
     * Applies the acks a **plain** sealed DM carries inline (`MessageContent.acks` outside a ctl frame — the
     * `CAP_INLINE_ACK` form, ADR 054), bounded and guarded exactly like a `CTL_RECEIPT` batch. Runs once per
     * frame: a re-delivery never reaches the decrypt (the exists-gate), so nothing re-applies.
     */
    private suspend fun applyInlineAcks(
        env: RelayEnvelope,
        plain: MessageContent,
        plane: DeliveryPlane,
    ) {
        // The read mask indexes `acks` alone here: a plain DM never sets `ack` (ADR 2026-11.z6jw).
        val ids = plain.acks.orEmpty()
        val read = ReadMask.readIn(ids, plain.rm)
        ids
            .distinct()
            .take(MAX_RECEIPT_ACKS)
            .forEach { applySealedReceipt(env, it, plane, read = it in read) }
    }

    /**
     * A `CTL_RECEIPT`'s ids (signed or compact): the read set first, off the list exactly as sent and before the dedupe
     * ([ReadMask.readIn] over `listOfNotNull(ack) + acks`), then each id bounded and applied as ever. A receipt from a
     * build without read receipts carries no mask and reads nothing.
     */
    private suspend fun applyReceiptIds(
        env: RelayEnvelope,
        plain: MessageContent,
        plane: DeliveryPlane,
    ) {
        val ids = listOfNotNull(plain.ack) + plain.acks.orEmpty()
        val read = ReadMask.readIn(ids, plain.rm)
        ids
            .distinct()
            .take(MAX_RECEIPT_ACKS)
            .forEach { applySealedReceipt(env, it, plane, read = it in read) }
    }

    /**
     * Dispatches a decrypted v2 control DM. A control frame is machinery, not conversation:
     * advance/commit the session state but never persist it as a message and never ack it; the one
     * notification a ctl earns is a reaction to a message we wrote, posted post-commit like every other
     * follow-up here (ADR 2026-10.59fu). Group-key
     * payloads commit their group state inside the SAME transaction/lock as the DM advance
     * (adoptSeeds/onKeyAck are deliberately lock-free — the shared ratchet mutex is already held
     * there); sealed receipts/reactions (CTL_RECEIPT/CTL_REACTION) commit their row updates there
     * too, so a crash never splits the chain advance from the tick/reaction it carried. Post-commit
     * actions (reset recovery, the adoption ack, a key-request answer, a reaction's notification) run
     * strictly after, outside the transaction — a commit that refused the frame notifies nothing.
     *
     * A seed (`CTL_GROUP_KEY`) carries [seedAck], the [SeedAckLedger] ticket its caller took before the seed could pin its
     * group or commit; this settles it when the ack's seal returns, or with nothing adopted.
     */
    @Suppress("CyclomaticComplexMethod", "LongParameterList") // one arm per ctl value; splitting the dispatch would scatter the registry
    private suspend fun handleCtlDm(
        env: RelayEnvelope,
        plain: MessageContent,
        me: String,
        now: Long,
        plane: DeliveryPlane,
        commit: suspend (suspend (RatchetSessions.OpenedUnder) -> Unit) -> Boolean,
        // The frame as it arrived, for the one ctl that must have come over its sender's own link (CTL_APP_UPDATE).
        source: InboundFrame? = null,
        // The X3DH init ephemeral the frame's ratchet header carried, if any: what a request to add us back is keyed by.
        initEph: ByteArray? = null,
        seedAck: SeedAckLedger.Ticket? = null,
    ) {
        var outcome = CtlOutcome()
        // Read before the transaction (DataStore cannot enrol in it): a sealed profile from a sender whose DM we have not
        // accepted keeps the row's photo as it stands (ADR 2026-11.sc3w), see [applySealedProfile].
        val holdPhoto = plain.ctl == MessageContent.CTL_PROFILE && env.senderId != me && !isAccepted(env.senderId, me)
        val committed = commit { under -> outcome = applyCtlInTxn(env, plain, me, now, plane, under, holdPhoto) }
        if (!committed) {
            seedAck?.settle(SeedAckLedger.Outcome.NotAdopted)
            return
        }
        when (plain.ctl) {
            MessageContent.CTL_SESSION_RESET -> {
                // The recovery half: re-seal our recent unacked DMs under the fresh session, and re-send
                // our group epoch seeds — ctl frames are never persisted, so the DM re-seal alone would
                // leave the wiped peer without our seeds forever (the only wipe-side seed plane).
                resealUnacked(env.senderId)
                // Forced: their outbox row may say they acked our current epoch, but the reset means
                // that ack predates the wipe — without the bypass the flush silently no-ops and the
                // peer black-holes group frames until our next natural mint (hours to days).
                flushGroupKeys(env.senderId, true)
            }

            MessageContent.CTL_GROUP_KEY -> {
                if (outcome.adoptedEpoch == null) seedAck?.settle(SeedAckLedger.Outcome.NotAdopted)
                outcome.adoptedEpoch?.let {
                    // Never suppressed by the ledger: every re-sent copy of an unacked seed is answered here (lost-ack
                    // recovery). The ledger only keeps the accept pass from repeating this ack.
                    ackGroupSeed(env.senderId, plain.gk?.groupId, it, me, now) { acked -> seedAck?.settle(acked) }
                    // The seed (or its idempotent re-distribution) may unlock frames we already carry.
                    plain.gk?.let { gk -> replayGroupCustody(gk.groupId, env.senderId) }
                }
                // Independent of the seeds: a root-only distribution carries none, and a distribution can
                // carry a stale epoch alongside a newer root (or the reverse). Fired whether or not
                // anything was adopted — the not-adopted case is where we correct a lagging sender.
                plain.gk?.let { onGroupRootCtl(env.senderId, it, outcome.adoptedRoot) }
            }

            MessageContent.CTL_GROUP_KEY_REQ -> {
                plain.gk?.let { redistributeGroupKey(it.groupId, env.senderId) }
            }

            MessageContent.CTL_PROFILE -> {
                // Post-commit: originating a pull is outbound work, and the peer row must already be
                // written so the bytes have somewhere to be adopted into when they land.
                outcome.released.forEach { blobs.deleteIfUnreferenced(it) }
                outcome.avatarToPull?.let { pullRelayAvatarIfNeeded(env.senderId, it, haveAvatar = false) }
                // [handleChat] read the block list once, at entry, and the block-list watch may have cleared the face
                // before this commit wrote it again (#271, ADR 2026-11.nsbf): re-read it now, as the cleartext path's
                // [settleBlockMovedMidProfile] does. A block landing after this read is the watch's own to act on.
                if (env.senderId in settings.blockedNodeIds.first()) onBlocked(env.senderId)
                if (plain.pr?.contactRequest == true && outcome.openedActive) noteContactRequest(env, initEph, me)
            }

            MessageContent.CTL_REACTION -> {
                // Post-commit: the row is written and the chain advanced, so a crash between the two can only
                // lose a notification, never post one for a reaction that did not land.
                outcome.reaction?.let { noticeReaction(env, it) }
            }

            MessageContent.CTL_TRANSFER -> {
                plain.xf?.let { onTransferSignal(env, it, me) }
            }

            MessageContent.CTL_CALL -> {
                plain.cl?.let { onCallSignal(env, it, me) }
            }

            MessageContent.CTL_PRESENCE_KEY -> {
                // Counted after the commit, so a rolled-back write is never counted as stored.
                notePresenceKey(env, outcome.presenceKey)
            }

            MessageContent.CTL_APP_UPDATE -> {
                plain.au?.let { onAppUpdateSignal(env, it, me, source) }
            }

            // The post-quantum re-root (the pqxdh contract §9): the commit above replaced the session through the ordinary
            // path and the old root drains. Nothing else: unlike CTL_SESSION_RESET it re-seals nothing, forces no seed
            // flush, writes no row and notifies nobody, and it is never echoed — the answer every opened init gets
            // (IntroSync.onPeerFrameOpened, held until the user accepts the sender) is what confirms the initiator.
            MessageContent.CTL_PQ_ROOT -> {}

            else -> {}
        }
    }

    /**
     * A sealed profile marked `contactRequest` opened and committed (ADR 2026-11.sc3w): its sender added us. From a sender
     * that is not us, not blocked and whose DM we have not accepted, it records a request to add them back, keyed by the
     * init it rode under, and refreshes the coalesced requests heads-up when one was raised where none stood: a re-send of
     * the same pending intro (same init) changes nothing, a new init replaces the standing request in silence (a modified
     * client can mint one per frame), and an init the user dismissed raises nothing. A marked
     * frame with no init is not an intro (an honest sender marks only while its session is unconfirmed, so every copy
     * carries one) and records nothing, and so does one that opened under a drained root or as a stale init's remnant
     * (the caller checks): a custodied copy of an intro from before the sender's reinstall carries the dead init, and
     * standing it in for the live one would notify again and key a later Dismiss on an init nobody sends any more.
     * Post-commit and outside the ratchet lock: the store is DataStore. Never a row,
     * never an ack, never a custody or relay input — the frame was carried before this ran, whatever it decides.
     */
    private suspend fun noteContactRequest(
        env: RelayEnvelope,
        initEph: ByteArray?,
        me: String,
    ) {
        val store = contactRequests ?: return
        if (initEph == null || env.senderId == me) return
        if (env.senderId in settings.blockedNodeIds.first() || isAccepted(env.senderId, me)) return
        if (store.record(env.senderId, initEph, clock()) == ContactRequestBook.Recorded.RAISED) {
            metrics.onContactRequestRaised()
            notifyPendingRequests(me)
        }
    }

    /** What a ctl DM's in-transaction half changed, for the post-commit actions that answer it. */
    private class CtlOutcome(
        /** The highest seed epoch worth acknowledging (`CTL_GROUP_KEY` only), else null. */
        val adoptedEpoch: Int? = null,
        /** Whether a strictly-newer shared group root landed — gossip it onward, wake the spool plane. */
        val adoptedRoot: Boolean = false,
        /** An avatar a sealed profile advertised whose bytes we still lack (`CTL_PROFILE` only). */
        val avatarToPull: String? = null,
        /**
         * The blobs a sealed profile let go of (`CTL_PROFILE` only): released after the commit, since the release reads
         * DataStore and the commit holds the ratchet's lock (ADR 2026-11.4ckq).
         */
        val released: List<String> = emptyList(),
        /** A sealed reaction whose write changed what its reactor shows (`CTL_REACTION` only), else null. */
        val reaction: ReactionEntity? = null,
        /** What a presence key did to the keys held for its sender (`CTL_PRESENCE_KEY` only), else null. */
        val presenceKey: PresenceKeyPolicy.Verdict? = null,
        /** Whether the frame opened under the active root rather than a drain or a stale init's remnant (`CTL_PROFILE` only). */
        val openedActive: Boolean = false,
    )

    /**
     * The in-transaction half of a ctl DM — runs inside the ratchet commit (shared lock held, outer
     * Room transaction open) so state the ctl carries lands atomically with the session advance. An
     * unknown code does nothing here — the commit still advances the chain, which is the additive-ctl
     * contract.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount") // one arm per ctl value, each returning what its post-commit half needs
    private suspend fun applyCtlInTxn(
        env: RelayEnvelope,
        plain: MessageContent,
        me: String,
        now: Long,
        plane: DeliveryPlane,
        under: RatchetSessions.OpenedUnder,
        holdPhoto: Boolean = false,
    ): CtlOutcome {
        when (plain.ctl) {
            MessageContent.CTL_GROUP_KEY -> {
                // Seeds and root are adopted independently: `gk.keys` is empty on a root-only gossip, and
                // adoptGroupSeeds short-circuits on that, so nesting the root inside it would drop exactly
                // the distributions a member sends before it has ever sealed a group frame.
                val epoch = adoptGroupSeeds(env, plain, now)
                val root = plain.gk?.let { adoptGroupRoot(env.senderId, it, now) } == true
                return CtlOutcome(adoptedEpoch = epoch, adoptedRoot = root)
            }

            MessageContent.CTL_GROUP_KEY_ACK -> {
                plain.gk?.let { gk ->
                    gk.ackEpoch?.let { groupRatchet.onKeyAck(gk.groupId, env.senderId, it, now) }
                }
            }

            MessageContent.CTL_RECEIPT -> {
                // Single-ack tick and/or the custody-escalated batch (`acks`): the forged-ack guard runs
                // per id inside applySealedReceipt. Bounded against a hostile frame — 2× the send-side
                // batch cap (AckSync.MAX_BATCH_ACKS), and dedup'd so a malformed sender can't loop us.
                applyReceiptIds(env, plain, plane)
            }

            MessageContent.CTL_REACTION -> {
                return CtlOutcome(reaction = applySealedReaction(env, plain.rp))
            }

            MessageContent.CTL_PROFILE -> {
                // Whether it opened under the active root: only the live era's init may stand as a request (ADR 2026-11.sc3w).
                return applySealedProfile(env, plain.pr, holdPhoto)
                    ?.let { CtlOutcome(avatarToPull = it.pull, released = it.release, openedActive = under.active) }
                    ?: CtlOutcome(openedActive = under.active)
            }

            MessageContent.CTL_SCOPE_CONFIG -> {
                // A DM config is the pair's: keyed by the peer, carrying no group (C-5-3).
                applyScopeConfig(env, plain.sc, conversationId = env.senderId, groupId = null, now = now)
            }

            MessageContent.CTL_PRESENCE_KEY -> {
                return CtlOutcome(presenceKey = applyPresenceKey(env, plain.pk, me, now, under))
            }

            else -> {}
        }
        return CtlOutcome()
    }

    /**
     * Applies a sealed `CTL_PRESENCE_KEY` (ADR 2026-11.xp6d) inside the ratchet commit that opened it: Room alone (no
     * DataStore, never the key engine's lock — the transaction is outer and the ratchet mutex inner here). Taken only from
     * a sender with a peer row who is not us, with a well-formed payload ([PresenceKeyPolicy.keysIn]); then ordered by
     * generation against the keys held for the sender within the root era the frame opened under ([under], the pz9g
     * predicate: only an active-root open starts a new era, a drain never does — [PresenceKeyPolicy.receive]). Null for a
     * ctl 11 that carries no `pk`. A refusal changes nothing and the chain still advances; it is counted after the commit
     * ([notePresenceKey]), never fed to the reset heuristic.
     */
    private suspend fun applyPresenceKey(
        env: RelayEnvelope,
        pk: PresenceKeyPayload?,
        me: String,
        now: Long,
        under: RatchetSessions.OpenedUnder,
    ): PresenceKeyPolicy.Verdict? {
        pk ?: return null
        val keys = PresenceKeyPolicy.keysIn(pk) ?: return PresenceKeyPolicy.Verdict.Refused(PresenceKeyPolicy.Refusal.MALFORMED)
        if (env.senderId == me || peers.find(env.senderId) == null) {
            return PresenceKeyPolicy.Verdict.Refused(PresenceKeyPolicy.Refusal.UNKNOWN_SENDER)
        }
        val verdict = PresenceKeyPolicy.receive(presenceKeys.heldBy(env.senderId), keys, under.rootTag, under.active)
        if (verdict is PresenceKeyPolicy.Verdict.Store) presenceKeys.applyHeld(env.senderId, verdict.rows, now)
        return verdict
    }

    /** Counts what [applyPresenceKey] decided, once its commit landed. Generations and counts only, never a key or a tag. */
    private fun notePresenceKey(
        env: RelayEnvelope,
        verdict: PresenceKeyPolicy.Verdict?,
    ) {
        when (verdict) {
            is PresenceKeyPolicy.Verdict.Store -> {
                if (verdict.replaced) metrics.onPresenceKeyReplaced() else metrics.onPresenceKeyStored()
                val era = if (verdict.replaced) " (a new era)" else ""
                Log.i(TAG, "presence key from ${env.senderId}: ${verdict.added} stored$era, ${verdict.rows.size} held")
            }

            is PresenceKeyPolicy.Verdict.Refused -> {
                metrics.onDropped(DropReason.PRESENCE_KEY_REFUSED)
                Log.w(TAG, "presence key ${env.id} from ${env.senderId} refused: ${verdict.why}")
            }

            PresenceKeyPolicy.Verdict.NoOp, null -> {}
        }
    }

    /**
     * Applies a sealed `CTL_SCOPE_CONFIG` (docs/SPOOL_PROTOCOL.md §5) inside the ratchet commit that opened it — DM form
     * from [applyCtlInTxn], group form from [decryptAndDeliverGroup]'s commit — so the row lands atomically with the
     * chain advance, through Room alone (no DataStore read, no lock of its own: the transaction is already outer and
     * the ratchet mutex inner). The issuer is the frame's authenticated sender, never a payload field (C-5-2).
     *
     * The sender is recorded as declared whatever becomes of its config: a frame that opened proves its build speaks
     * the ctl. The config itself goes through [ScopeConfigPolicy] — [groupId] is the group the frame was sealed to and
     * must be the payload's own, a group issuer must be a current member who sealed it after their last leave, and the
     * store holds every version, reading it once this phone's clock reaches it (C-5-4) — a version is never a reason to
     * refuse, since a refusal is final and clocks differ between phones. A refusal counts
     * [DropReason.SCOPE_CONFIG_REFUSED] and changes nothing else: the chain still advances, so a re-served copy is the
     * ordinary `DUPLICATE` and never reaches here again.
     */
    private suspend fun applyScopeConfig(
        env: RelayEnvelope,
        sc: ScopeConfigPayload?,
        conversationId: String,
        groupId: String?,
        now: Long,
    ) {
        sc ?: return
        scopeConfigs.noteDeclared(env.senderId, now)
        val config =
            when (val result = ScopeConfigPolicy.validate(sc, conversationId, groupId, env.senderId)) {
                is ScopeConfigPolicy.Result.Refused -> return refuseScopeConfig(env, result.why)
                is ScopeConfigPolicy.Result.Valid -> result.config
            }
        if (groupId != null && !groupIssuerAdmitted(groupId, env)) return refuseScopeConfig(env, ScopeConfigPolicy.Refusal.NOT_A_MEMBER)
        if (scopeConfigs.offer(config, now) == ScopeConfigPolicy.Decision.STORE) {
            Log.i(TAG, "scope config v${config.version} for $conversationId from ${env.senderId}: ${config.spools.map(SpoolUrl::redact)}")
        }
    }

    /** Whether [env]'s sender may configure [groupId]'s scope: [ScopeConfigPolicy.groupIssuerAdmitted] on the held row. */
    private suspend fun groupIssuerAdmitted(
        groupId: String,
        env: RelayEnvelope,
    ): Boolean {
        val group = groups.find(groupId)?.takeIf { !it.left } ?: return false
        return ScopeConfigPolicy.groupIssuerAdmitted(
            issuer = env.senderId,
            members = GroupMembersStore.decode(group.members),
            sentAt = clampFuture(env.sentAt),
            leftAt = groups.leftAt(groupId, env.senderId),
        )
    }

    private fun refuseScopeConfig(
        env: RelayEnvelope,
        why: ScopeConfigPolicy.Refusal,
    ) {
        metrics.onDropped(DropReason.SCOPE_CONFIG_REFUSED)
        Log.w(TAG, "scope config ${env.id} from ${env.senderId} refused: $why")
    }

    /**
     * The presentation half's follow-ups to a stored profile: the status notices it earns, the orphan
     * avatar blob it may free, and the fetch of an avatar it advertised but whose bytes we lack.
     *
     * All three are gated on [presentationHeld] together, and that is the point of grouping them. A
     * profile frame is admitted for two independent reasons on two independent watermarks — its
     * presentation and its ratchet prekey — so a frame that lost the presentation race still reaches here
     * for its prekey, carrying a name and an avatar hash *older* than the ones already on screen. Acting
     * on those would announce a change that never happened, reclaim a live avatar, or re-fetch a
     * superseded one. Only the prekey columns may move on such a frame.
     *
     * A blocked person's profile is held the same way (ADR 2026-11.nsbf): [handleProfile] decides the block —
     * the sender's node id, or a device tag continuity catches — before the row is written, so a re-keyed phone
     * continuity catches earns no notice, no reclaim and no pull, not even on its first profile. That decision is
     * the guard, not the order these run in. [pullRelayAvatarIfNeeded] checks the block again itself, for a block
     * made between the decision and the pull.
     */
    private suspend fun applyPresentationFollowUps(
        peerId: String,
        previous: PeerEntity?,
        newName: String,
        advertisedAvatar: String?,
        haveAvatar: Boolean,
        version: Long,
        presentationHeld: Boolean,
    ) {
        if (presentationHeld) return
        peerPresentationNotices(peerId, previous, newName, advertisedAvatar, version)
        releasedByProfile(previous, advertisedAvatar).forEach { blobs.deleteIfUnreferenced(it) }
        pullRelayAvatarIfNeeded(peerId, advertisedAvatar, haveAvatar)
    }

    /**
     * The blobs a profile advertising [advertised] lets go of, against the row as it stood before ([previous]), for the
     * caller to release ([BlobRepository.deleteIfUnreferenced]) once the row is written — after the commit, never inside
     * it: the release reads DataStore (the own avatar), which no transaction may, and on the sealed path the ratchet's lock
     * is held there too. Two kinds:
     *  - the face a profile advertising no photo cleared: an explicit removal, so the old bytes go (a pull that lands later
     *    adopts nothing, the row no longer advertising a photo);
     *  - a photo the row advertised and never showed, which the profile moved off: its kept verdict or refusal, and any
     *    bytes a push brought that no profile adopted, were kept only because the row advertised it (ADR 2026-11.4ckq).
     * The replaced face of an adoption is the adopting writer's.
     */
    private fun releasedByProfile(
        previous: PeerEntity?,
        advertised: String?,
    ): List<String> =
        buildList {
            val face = previous?.avatarHash
            if (advertised == null && face != null) add(face)
            val was = previous?.advertisedAvatar
            if (was != null && was != advertised && was != face) add(was)
        }

    /**
     * Writes the status notices a profile update earns: a rename (carrying both the previous name and the
     * new one, so the line stays a record of that step after a later rename) and an avatar change. Shared by both
     * profile writers — the cleartext frame and the sealed `CTL_PROFILE` — because two writers with two
     * conventions is exactly how these would start disagreeing about what counts as a change.
     *
     * [previous] is the row as it stood **before** the upsert, or null on first contact. Neither a first
     * sighting nor a first name (an empty stored one) is a rename, and both get no line: there was no old
     * name to have changed from, and pinning a stranger's key must not conjure a thread out of nothing.
     *
     * The avatar comparison is against the *advertised* hash rather than the adopted one, so it stays
     * true for every profile that lands while the blob is still in flight; the notice absorbs that by
     * keying its row on the hash and writing it once (see [StatusNotices.peerAvatarChanged]), which is
     * what collapses the repeat to one line per photo rather than one per profile version. The
     * blob-arrival writers ([adoptAdvertisedAvatar], [onAvatarReceived]) deliberately post nothing —
     * by then this has already said it.
     */
    private suspend fun peerPresentationNotices(
        peerId: String,
        previous: PeerEntity?,
        newName: String,
        advertisedAvatar: String?,
        version: Long,
    ) {
        if (previous == null) return
        // A row stored before names were cleaned on receipt is compared cleaned, so the upgrade is not a rename.
        if (previous.name.isNotEmpty() && TextLimits.cleanReceived(previous.name, TextLimits.DISPLAY_NAME) != newName) {
            savePeerNotice(peerId, StatusNotices.peerRenamed(peerId, previous.name, newName, version))
        }
        // A cleared avatar is a change too, but there is no "removed their photo" line to draw and the
        // reclaim path already handles the bytes, so only an actual new avatar is announced.
        if (advertisedAvatar != null && advertisedAvatar != previous.avatarHash) {
            savePeerNotice(peerId, StatusNotices.peerAvatarChanged(peerId, newName, advertisedAvatar, version), once = true)
        }
    }

    /**
     * Writes a peer status notice into the DM thread with [peerId] — but only if that thread already
     * holds an ordinary message.
     *
     * The gate is the whole reason this is a helper rather than an inline save. A `profile` frame is
     * flooded to the entire mesh and re-published every 12 h, so every device eventually holds a row for
     * every peer it has ever heard; without the gate a stranger's rename would conjure a thread into the
     * chat list and the list would slowly become a directory feed. Requiring an ordinary message means
     * the notice appears exactly where that peer's name is already on screen. Status rows deliberately
     * don't satisfy the gate, or one notice would license the next.
     *
     * Idempotent by construction: every [StatusNotices] row has a deterministic id, so a re-served or
     * republished profile upserts the same row rather than stacking a second identical line. [once]
     * keeps the *first* write instead — for a row whose id is keyed on the change rather than on the
     * profile version, so that a later version re-asserting the same change neither duplicates the line
     * nor drags its `sentAt` (and with it its place in the thread) forward to the re-assertion.
     */
    private suspend fun savePeerNotice(
        peerId: String,
        notice: MessageEntity,
        once: Boolean = false,
    ) {
        if (!messages.hasMessagesIn(peerId)) return
        if (once) messages.saveIfAbsent(notice) else messages.save(notice)
    }

    /**
     * Applies a sealed `CTL_PROFILE` — the presentation half of a profile update from a contact whose
     * key is already pinned, since a v2 session is the precondition for this frame existing at all.
     * Returns the avatar hash still needing a fetch and the blobs the profile let go of, for the post-commit pull and
     * release (null when nothing applied).
     *
     * Deliberately far narrower than [handleProfile]: it never touches the pinned key, the prekey, the
     * device tag, or the advertised capabilities. Identity moves only on the authenticated cleartext
     * frame, which is self-certifying (the nodeId IS the key bundle's hash) in a way a sealed payload
     * cannot be — the session it arrives under proves *who sent it*, not what their key is.
     *
     * Two rules are shared verbatim with the cleartext path rather than re-derived, because having two
     * profile writers with two conventions is exactly how a name silently reverts: last-writer-wins on
     * the sender's profile **version** (the same number a cleartext profile frame carries as its
     * `sentAt`, which is why the two paths order against each other and a custody re-serve of a stale
     * ctl cannot undo a newer update), and [resolveAvatarHash]'s rule that a stored avatar hash means
     * "the bytes are present locally and screening let them through" ([avatarAdoptable]), so a hash is never
     * adopted before its blob lands, nor ever while content filtering refuses it.
     */
    private suspend fun applySealedProfile(
        env: RelayEnvelope,
        pr: ProfilePayload?,
        holdPhoto: Boolean = false,
    ): SealedProfile? {
        val payload = pr ?: return null
        // No pinned peer row means we have never seen their cleartext profile, which cannot happen for a
        // frame we just decrypted under their session — but a missing row is a no-op, never an insert:
        // this path must not be able to mint a peer that skipped the key pin.
        val existing = peers.find(env.senderId) ?: return null
        // The version is the peer's own number and becomes our watermark, so it is bounded first — the
        // same clamp the cleartext writer applies, or a far-future one would freeze this peer's row.
        val version = clampFuture(payload.version)
        // A payload predating this build's version field reads 0 and is ignored rather than treated as
        // ancient-but-valid — an unversioned update cannot be ordered, so it must not be applied.
        if (version <= 0L || version < existing.updatedAt) return null
        // From a sender whose DM we have not accepted (an intro asking to be added back, a stranger's fan-out), the photo
        // stays as the row has it (ADR 2026-11.sc3w): the sealed copy alone may name a hash, and a want for it would tell
        // its sender this intro opened here — the one thing a held answer keeps from them. The cleartext profile's photo,
        // which every carrier sees anyway, still lands by its own path; the sealed one comes with the first sealed
        // profile after the user adds them back.
        val advertised = if (holdPhoto) existing.advertisedAvatar else payload.avatarHash
        // Held decides the pull (a held blob is never asked for again); adoptable decides the row.
        val haveAvatar = advertised != null && blobStore.has(advertised)
        val name = TextLimits.cleanReceived(payload.name, TextLimits.DISPLAY_NAME)
        // Stage 5d: the key only with the board's signature over this sender's bind, the sender being the one the frame's
        // signature was verified against before it was decrypted (`handleCtlDm`). The signature itself is never stored.
        val meshcoreKey = MeshcoreBind.provenKey(env.senderId, payload.meshcoreKey, payload.meshcoreSig)
        if (payload.meshcoreKey != null && meshcoreKey == null) metrics.onMeshcoreBindUnproven()
        peers.upsert(
            existing.copy(
                // Clean inbound, as the cleartext path does: our own cap and line rules bound only what we originate.
                name = name,
                status = TextLimits.cleanReceived(payload.status, TextLimits.STATUS),
                avatarHash =
                    if (holdPhoto) {
                        existing.avatarHash
                    } else {
                        resolveAvatarHash(
                            advertised,
                            avatarAdoptable(advertised),
                            existing.avatarHash,
                        )
                    },
                // Decided at once, as the cleartext writer does (ADR 2026-11.4ckq): the durable want of a sealed photo.
                advertisedAvatar = advertised,
                advertisedKnown = existing.advertisedKnown || !holdPhoto,
                updatedAt = version,
                // The whole presentation set moves together (see ProfilePayload): a field this path did not
                // copy would be reverted by every sealed update after the cleartext frame that set it.
                openToChat = payload.openToChat,
                loraNode = payload.loraNode,
                loraKey = payload.loraKey,
                // This path's alone (ADR 2026-11.gsqu, Stage 4): the MeshCore board the sender claims the compact door on.
                // The cleartext writer never names it, so only a newer sealed profile moves it, and absent clears. A key that
                // is not a canonical, full-order Ed25519 key, or whose bind signature does not verify over the sender (Stage
                // 5d), drops the field alone, and so clears it too: the profile is the sender's own signed and newer word that
                // it names no board it has proven, so none we could teach.
                meshcoreKey = meshcoreKey,
            ),
        )
        // The supporter badges are this path's alone (docs/SUPPORTER_BADGE.md C-6-2, ADR 2026-10.r99s): stored apart,
        // replaced whole by a sealed profile that passed the gate above (absent clears), never touched by the
        // cleartext writer, and verified only when drawn. Stored unverified on purpose: a badge whose key this build
        // does not pin yet, or whose window has not opened, shows once it can.
        // Bounded at intake by the verifier's own limits, so a peer cannot park junk the display check would refuse anyway.
        peers.replaceBadges(
            env.senderId,
            payload.badges
                .orEmpty()
                .filter(Badges::entryFits)
                .take(BadgeEntry.MAX_PER_PROFILE),
        )
        // Status notices for what actually moved. Compared against the pre-write row, and written here
        // rather than in a writer of their own because this is the point where both the old and the new
        // presentation exist at once — a moment nothing else in the profile paths preserves. Free of the
        // wire: the change is a pure function of two values both ends already hold.
        peerPresentationNotices(env.senderId, existing, name, advertised, version)
        // Released after the commit, in [handleCtlDm]'s CTL_PROFILE branch: never from inside it (the ratchet lock is held).
        if (holdPhoto) return SealedProfile(pull = null, release = emptyList())
        return SealedProfile(pull = advertised?.takeIf { !haveAvatar }, release = releasedByProfile(existing, advertised))
    }

    /** What a sealed `CTL_PROFILE`'s in-transaction half leaves for after the commit: the photo to pull and the blobs to release. */
    private class SealedProfile(
        val pull: String?,
        val release: List<String>,
    )

    /**
     * Applies a sealed `CTL_RECEIPT`: flip the tick with the cleartext path's forged-ack guard (null
     * recipient = a group/broadcast message keeps the best-effort tick — that IS the sealed group
     * tick's shape) and store the acker [ackerFor] attributes it to, which is where a group's
     * per-recipient list comes from. Deliberately NO [ForwardSync.onAck]: a carrier can't read a sealed
     * receipt, so nobody vaccine-purges — the delivered message ages out of custody on the frame-global
     * TTL uniformly on every node (docs/ENCRYPTED_RECEIPTS_REACTIONS.md). Runs inside the ctl commit.
     *
     * [plane] is the plane the sealed receipt arrived on, stored with the tick: [DeliveryPlane.Internet]
     * means the peer answered us across a spool rather than from radio range. This is the DM path, so it is
     * the one that usually paints the globe — a DM's receipt is sealed, and only the cleartext
     * broadcast/group tick takes [handleReceipt].
     */
    private suspend fun applySealedReceipt(
        env: RelayEnvelope,
        ackId: String?,
        plane: DeliveryPlane,
        read: Boolean = false,
    ) {
        ackId ?: return
        val recipientOfAcked = messages.recipientOf(ackId)
        // No row's own id: it may name the current edit of a message of ours (ADR 2026-12.awwd).
        if (recipientOfAcked == null) noteEditAcked(env, ackId)
        if (recipientOfAcked == null || recipientOfAcked == env.senderId) {
            val acker = ackerFor(env, ackId, recipientOfAcked)
            val recordsRead = read && acker != null && readable(ackId)
            receipts.record(ackId, acker, plane, clock(), read = recordsRead)
            if (recordsRead) metrics.onReadsRecorded()
        }
    }

    /**
     * Whether a read of [ackId] may be recorded (ADR 2026-11.z6jw): our own message, in a DM or a private group. Never the
     * Nearby room, a commons or the Meshtastic room — [ackerFor]'s room arm names any signed peer, so a read there would let
     * anyone write `readAt` — and never someone else's message, whose receipt is no business of ours. Delivery is
     * unaffected: the tick and the acker row follow their own rules whatever this says.
     */
    private suspend fun readable(ackId: String): Boolean {
        if (messages.senderOf(ackId) != identity.nodeId()) return false
        val kind = Conversations.kindFor(messages.conversationOf(ackId) ?: return false)
        return kind == ConversationKind.DM || kind == ConversationKind.GROUP
    }

    /**
     * Applies a sealed `CTL_REACTION` (DM or group form): same LWW convergence as the cleartext frame
     * (reactor = authenticated sender, clock = the frame's signed sentAt, bounded by [clampFuture]),
     * committed atomically with the ratchet/chain advance. Orphan-permissive like the cleartext path — the
     * target may not have arrived yet; the 24 h orphan reaper bounds junk. Returns the row when its write
     * changed what the reactor shows — the caller's post-commit [noticeReaction] — else null (refused, absent,
     * stale, or the same emoji again), so a re-served frame never notifies twice.
     */
    private suspend fun applySealedReaction(
        env: RelayEnvelope,
        rp: ReactionPayload?,
    ): ReactionEntity? {
        rp ?: return null
        // Same refusal as the cleartext path; the chain/ratchet advance that carried it is unaffected.
        if (rp.emoji != null && !isValidReactionEmoji(rp.emoji)) {
            metrics.onDropped(DropReason.REACTION_REFUSED)
            return null
        }
        // It reaches the posts of the conversation it was sealed in only, as a commons reaction reaches its room's
        // ([applyCommonsReaction]): a group-form reaction that group's, a DM one the thread with its sender. A target held
        // in another thread is an id from elsewhere and is dropped; one not held yet is kept, as on every reaction path.
        val sealedIn = Conversations.idFor(env.senderId, env.recipientId, selfId = env.recipientId.orEmpty(), groupId = env.group?.id)
        val target = messages.conversationOf(rp.messageId)
        if (target != null && target != sealedIn) return null
        if (target != null && !reactsIn(env.senderId, target)) {
            metrics.onDropped(DropReason.REACTION_OUTSIDE_THREAD)
            return null
        }
        val row = ReactionEntity(rp.messageId, env.senderId, rp.emoji, clampFuture(env.sentAt))
        return row.takeIf { reactions.apply(it) }
    }

    /** What one edit frame did inside its door's commit (ADR 2026-12.awwd); read after the commit by [afterEdit]. */
    private sealed interface EditStep {
        /** Written to its original's row; [row] is that row as stored afterwards. */
        class Applied(
            val row: MessageEntity,
        ) : EditStep

        /** Held for an original not here yet ([PendingEditRepository.hold]); [evicted] entries gave way to the caps. */
        class Held(
            val evicted: Int,
        ) : EditStep

        /** Admitted, but the row or the held entry already shows an edit that wins over it: nothing changed. */
        data object Superseded : EditStep

        /** Refused: nothing written, held, recorded or acknowledged. [why] null when the refusal was already counted. */
        class Refused(
            val why: String?,
        ) : EditStep
    }

    /**
     * What [planEdit] settled before the commit: the edit as it would be written, and this phone's verdict on its words
     * when a read of the row or the held entry said it could win — null when it could not, and then nothing is written.
     */
    private class EditPlan(
        val sealedIn: String,
        val write: MessageRepository.EditWrite,
        val moderation: Int?,
        val accepted: Boolean,
    )

    /**
     * The edit arm of every sealed door (ADR 2026-12.awwd, the crypto design pass's finding 1): a frame whose plaintext
     * opened with `ctl == null` and an `ed` of [seq]. Decided on the plaintext before the commit ([planEdit], where the
     * moderator runs, outside any transaction), applied or held inside the door's own commit ([commit], which runs the
     * step and whatever else that door's commit lands — the ratchet or chain step, the inline acks, the LoRa mark — around
     * [commitEdit]), then answered after it ([afterEdit]). Never a row under the edit's own id, never a new notification,
     * and the edit's target is read off its `replyTo`, never off a row under the frame's id.
     */
    private suspend fun deliverEdit(
        env: RelayEnvelope,
        plain: MessageContent,
        seq: Long,
        me: String,
        plane: DeliveryPlane,
        commit: suspend (inTxn: suspend () -> EditStep) -> Boolean,
    ) {
        val plan = planEdit(env, plain, seq, me)
        var step: EditStep = EditStep.Refused(null)
        val committed = commit { (plan?.let { commitEdit(env, it) } ?: EditStep.Refused(null)).also { step = it } }
        if (committed) afterEdit(env, step, me, plane)
    }

    /**
     * [decryptAndDeliverV2]'s edit commit: the ratchet's own ([v2Commit]), so its follow-ups (the reopen settle, the kind
     * rule's re-seal, IntroSync's answer) and the inline acks run as for any DM; marked as a signed DM's first arrival is,
     * so a compact copy of it is a duplicate and a re-served signed copy meets [loraDirectCopyTaken].
     */
    private fun dmEditCommit(
        env: RelayEnvelope,
        plain: MessageContent,
        plane: DeliveryPlane,
        commit: suspend (suspend (RatchetSessions.OpenedUnder) -> Unit) -> Boolean,
    ): suspend (suspend () -> EditStep) -> Boolean =
        { inTxn ->
            commit {
                // A compact copy of this edit committed while this copy was being opened (ADR 2026-10.x9fa): it applied the
                // edit and acked it, so this commit only marks the ratchet step done, as [persistWithInlineAcks] does.
                if (loraSeen.find(env.id)?.peerId == env.senderId) {
                    loraSeen.markRatchetDone(env.id)
                } else if (inTxn() !is EditStep.Refused) {
                    loraSeen.recordIfAbsent(env.id, env.senderId, clock(), ratchetDone = true)
                }
                applyInlineAcks(env, plain, plane)
            }
        }

    /** Whether [plain] carries anything but words: an edit changes words only (ADR 2026-12.awwd). */
    private fun carriesAttachment(plain: MessageContent): Boolean =
        with(plain) { listOf(attachmentHash, attachmentMime, attachmentKey, attachmentName, attachmentSize, video, thumb, al) }
            .any { it != null }

    /**
     * Whether an edit `(seq, sentAt, id)` from [senderId] can still win against [original] as held, or the entry held for
     * [target] when [original] is not here: what decides whether the moderator runs for it.
     */
    private suspend fun editMayWin(
        env: RelayEnvelope,
        seq: Int,
        target: String,
        original: MessageEntity?,
    ): Boolean {
        if (original != null) return EditRules.wins(seq, env.sentAt, env.id, original)
        val held = pendingEdits.find(target, env.senderId)
        return held == null || EditRules.wins(seq, env.sentAt, env.id, held.editSeq, held.editSentAt, held.editId)
    }

    /**
     * [deliverEdit]'s read before the commit: the frame's own refusals ([EditRules.frameRefusal]: `ed` out of range, no
     * target, words that cannot be an edit, attachment fields riding along), a thread that takes no edits, a group sender
     * off the founding roster ([reactsIn], which a departed member's late edit passes), and, when the original is held,
     * [EditRules.refusal] against it. The words are clamped and their styles normalised as a delivered message's are, and
     * classified only when the edit can still win against what this phone shows or holds. Null when refused, counted
     * here; and for our own edit looping back, uncounted (it was applied when we made it).
     */
    @Suppress("ReturnCount") // a refusal ladder, as decryptAndDeliverV2's
    private suspend fun planEdit(
        env: RelayEnvelope,
        plain: MessageContent,
        wideSeq: Long,
        me: String,
    ): EditPlan? {
        if (env.senderId == me) return null
        // Read wide, judged whole: never narrowed into range first ([MessageContent.ed]).
        val seq =
            wideSeq.takeIf { it in 1L..EditRules.MAX_EDITS.toLong() }?.toInt()
                ?: return refuseEdit(env, EditRules.Refusal.SEQUENCE.name)
        val target = plain.replyTo?.messageId
        EditRules.frameRefusal(seq, target, plain.body, carriesAttachment(plain))?.let { return refuseEdit(env, it.name) }
        if (target == null) return null
        val sealedIn = Conversations.idFor(env.senderId, env.recipientId, selfId = env.recipientId.orEmpty(), groupId = env.group?.id)
        if (!EditRules.takesEdits(sealedIn)) return refuseEdit(env, EditRules.Refusal.SHAPE.name)
        if (env.group != null && !reactsIn(env.senderId, sealedIn)) return refuseEdit(env, "ROSTER")
        val body = plain.body.clampToUtf16(TextLimits.MESSAGE)
        val declared = DeclaredLangs.fromWire(plain.lang, plain.reads)
        val write =
            MessageRepository.EditWrite(
                messageId = target,
                senderId = env.senderId,
                body = body,
                styles = StyleStore.encode(StyleSpans.normalize(body, plain.styles)),
                mentions = MentionStore.encode(boundedEditMentions(plain.mentions)),
                bodyLang = declared.lang,
                authorReads = declared.reads,
                editSeq = seq,
                // Raw: the order compares the author's own stamps (the ADR's exception to ADR 2026-09.gdhp).
                editSentAt = env.sentAt,
                // Clamped: only the time the details screen shows.
                editedAt = clampFuture(env.sentAt),
                editId = env.id,
            )
        val original = messages.find(target)
        original?.let { EditRules.refusal(it, env.senderId, sealedIn, clock()) }?.let { return refuseEdit(env, it.name) }
        val mayWin = editMayWin(env, seq, target, original)
        // A row's or a held entry's edit only ever rises, so one that cannot win here cannot win inside the commit either.
        val moderation = if (mayWin) inboundModeration(isNew = true, body = body, conversationId = sealedIn) else null
        // Read before the transaction (DataStore cannot enrol in it): a stranger's held edit is evicted first.
        return EditPlan(sealedIn, write, moderation, accepted = isAccepted(sealedIn, me))
    }

    /**
     * The mentions an edit stores, bounded (ADR 2026-12.awwd, the security review): the first [MAX_EDIT_MENTIONS] distinct
     * well-formed node ids, each name clamped to [TextLimits.DISPLAY_NAME]. An edit can be held for two days before its
     * original lands, so what a stranger writes into `pending_edits` must have a size; and the bubble vouches for no more
     * than that many ids anyway (`MAX_VOUCHED_IDS`). Ordinary delivery stores a message's mentions as sent, unbounded: a
     * follow-up for the maintainer, not changed here.
     */
    private fun boundedEditMentions(mentions: List<Mention>): List<Mention> =
        mentions
            .asSequence()
            .filter { it.nodeId.isNotBlank() && it.nodeId.length <= MAX_QUOTED_ID }
            .distinctBy { it.nodeId }
            .take(MAX_EDIT_MENTIONS)
            .map { it.copy(name = normalizeSingleLine(it.name).clampToUtf16(TextLimits.DISPLAY_NAME)) }
            .toList()

    /** Counts and logs a refused edit (ids and the reason only, never words); null for [planEdit]. */
    private fun refuseEdit(
        env: RelayEnvelope,
        why: String,
    ): EditPlan? {
        metrics.onDropped(DropReason.EDIT_REFUSED)
        Log.i(TAG, "edit ${env.id.take(ID_CHARS)} from ${env.senderId}: refused ($why)")
        return null
    }

    /**
     * [deliverEdit]'s write, inside the door's commit: the original read again and [EditRules.refusal] re-checked on it;
     * held, the edit is applied through [MessageRepository.applyEdit], whose SQL re-checks last-writer-wins; not held, it
     * is held ([PendingEditRepository.hold]) with its verdict. Every edit admitted is recorded in `edit_seen` for its
     * sender, which is what the pre-decrypt gate reads ([alreadyDelivered]) in place of a row.
     */
    private suspend fun commitEdit(
        env: RelayEnvelope,
        plan: EditPlan,
    ): EditStep {
        val now = clock()
        val write = plan.write
        val moderation = plan.moderation
        val original = messages.find(write.messageId)
        val step =
            when {
                original != null -> {
                    EditRules.refusal(original, env.senderId, plan.sealedIn, now)?.let { return EditStep.Refused(it.name) }
                    // The shown time is never before the message it edits (display only; the order stays raw).
                    val shown = write.copy(editedAt = maxOf(write.editedAt, original.sentAt))
                    if (moderation != null && messages.applyEdit(shown, moderation, plan.sealedIn)) {
                        EditStep.Applied(messages.find(write.messageId) ?: original)
                    } else {
                        EditStep.Superseded
                    }
                }

                moderation == null -> {
                    EditStep.Superseded
                }

                else -> {
                    val held = pendingEdits.hold(heldEntry(write, plan.sealedIn, moderation, plan.accepted, now))
                    if (held.kept || held.evicted > 0) EditStep.Held(held.evicted) else EditStep.Superseded
                }
            }
        editSeen.record(env.id, env.senderId, now)
        return step
    }

    private fun heldEntry(
        write: MessageRepository.EditWrite,
        conversationId: String,
        moderation: Int,
        accepted: Boolean,
        now: Long,
    ): PendingEditEntity =
        PendingEditEntity(
            messageId = write.messageId,
            senderId = write.senderId,
            conversationId = conversationId,
            editId = write.editId,
            editSeq = write.editSeq,
            editSentAt = write.editSentAt,
            editedAt = write.editedAt,
            body = write.body,
            styles = write.styles,
            mentions = write.mentions,
            bodyLang = write.bodyLang,
            authorReads = write.authorReads,
            moderation = moderation,
            accepted = accepted,
            receivedAt = now,
        )

    /**
     * After an edit's commit: an applied one rewrites its notification line if one is showing ([reviseEditedLine]), and
     * leaves every reply's quote of it as it was, the words that reply answered (ADR 2026-12.awwd's quote amendment); every
     * admitted one, applied, held or superseded, is acknowledged under its own id as a message would be (a sealed receipt
     * for a DM, the group tick for a group), which is what stops its author's re-sends. A refused one is only counted.
     */
    private suspend fun afterEdit(
        env: RelayEnvelope,
        step: EditStep,
        me: String,
        plane: DeliveryPlane,
    ) {
        when (step) {
            is EditStep.Refused -> {
                step.why?.let { refuseEdit(env, it) }
                return
            }

            is EditStep.Applied -> {
                reviseEditedLine(step.row)
            }

            is EditStep.Held -> {
                repeat(step.evicted) { metrics.onDropped(DropReason.EDIT_EVICTED) }
            }

            EditStep.Superseded -> {}
        }
        acknowledge(env, me, plane)
    }

    /**
     * Rewrites the notification line of [row], just edited, where one is still showing (ADR 2026-12.awwd): its words as
     * [notificationBody] would show them, or the line withdrawn when content filtering hides the edited message. Never
     * adds a line (a request thread, a muted chat, a dismissed line stay as they are) and never moves one to Mentions.
     */
    private suspend fun reviseEditedLine(row: MessageEntity) {
        val labels = notificationLabels()
        val text =
            if (row.hiddenByFilter(settings.contentFilteringEnabled.first())) {
                null
            } else {
                GeoUri.describe(row.body, labels.location).ifBlank {
                    attachmentLabel(row.attachmentHash, row.attachmentMime, row.attachmentName, video = row.videoDurationMs != null, labels)
                        ?: row.body
                }
            }
        notifier.reviseMessage(row.conversationId, messageNotificationKey(row.id), text)
    }

    /**
     * Inside the commit that just wrote [row], an original (ADR 2026-12.awwd): the edit held for it from its own sender in
     * its own conversation ([PendingEditRepository.fold], which drops every other entry naming it), applied with the
     * verdict it was held with, after [EditRules.refusal] against the row as written. So the row's first notification and
     * its `hidden` test read the edited words and their verdict, never the frame's.
     */
    private suspend fun foldHeldEdit(row: MessageEntity) {
        if (!EditRules.takesEdits(row.conversationId)) return
        val held = pendingEdits.fold(row.id, row.senderId, row.conversationId) ?: return
        val fresh = messages.find(row.id) ?: return
        if (EditRules.refusal(fresh, held.senderId, held.conversationId, clock()) != null) return
        val _ =
            messages.applyEdit(
                MessageRepository.EditWrite(
                    messageId = held.messageId,
                    senderId = held.senderId,
                    body = held.body,
                    styles = held.styles,
                    mentions = held.mentions,
                    bodyLang = held.bodyLang,
                    authorReads = held.authorReads,
                    editSeq = held.editSeq,
                    editSentAt = held.editSentAt,
                    // The shown time is never before the message it edits, floored against the row as written.
                    editedAt = maxOf(held.editedAt, fresh.sentAt),
                    editId = held.editId,
                ),
                held.moderation,
                row.conversationId,
            )
    }

    /**
     * The sender of the edit `edit_seen` holds under [id] (ADR 2026-12.awwd): [senderId] when that sender's is among them,
     * else another's, else null. An edit writes no row, so this is what stands in for the row's sender at the gates.
     */
    private suspend fun editSeenHolder(
        id: String,
        senderId: String,
    ): String? {
        val senders = editSeen.sendersOf(id)
        return if (senderId in senders) senderId else senders.firstOrNull()
    }

    /**
     * A receipt naming [ackId], which no row holds as its own id: if it is the current edit of a message of ours, and the
     * receipt's sender is that message's recipient (a DM) or on its group's roster ([ackerFor]), the edit is acknowledged
     * and its author's re-send paths stop re-sending it (ADR 2026-12.awwd). Anyone else's receipt changes nothing.
     */
    private suspend fun noteEditAcked(
        env: RelayEnvelope,
        ackId: String,
    ) {
        val me = identity.nodeId()
        val row = messages.findOwnByEditId(ackId, me) ?: return
        if (ackerFor(env, row.id, row.recipientId) == null) return
        val _ = messages.markEditAcked(ackId, me)
    }

    /**
     * The seed-before-roster race ([PendingGroupKeys]): a `CTL_GROUP_KEY` naming a group we hold no row
     * for — the creator distributes the seed *before* the first group frame carries the roster, and custody
     * serves the two in either order. A seed that carries its founding roster (`GroupKeyPayload.group`) pins
     * the group from the seed itself first ([pinRosterFromSeed]), so the ordinary commit that follows adopts
     * it on this pass; one that carries none — an older build's — or whose roster is refused is parked
     * verbatim and reported held (true), so the caller skips the ratchet commit that would otherwise consume
     * the frame with its seeds unadopted. The same race in its second shape: a sender we hold as *departed*
     * ([rejoinBy]), whose seed for the re-created group floods ahead of the frame that rejoins them — a
     * roster-carrying seed is that member's own signed frame listing them and rejoins them itself; a
     * roster-less one is released by the rejoin frame alone, never by another member's
     * ([replayHeldGroupKeys]). [adoptGroupSeeds]'s other gates (left, a non-member) are not pre-judged here —
     * the frame takes the ordinary path. A group with a full hold (the per-group cap) also takes the ordinary
     * path — the pre-existing behaviour — rather than being refused outright.
     */
    private suspend fun holdGroupKeyForUnknownGroup(
        source: InboundFrame,
        plain: MessageContent,
        me: String,
    ): Boolean {
        if (plain.ctl != MessageContent.CTL_GROUP_KEY) return false
        val gk = plain.gk ?: return false
        val groupId = gk.groupId
        val senderId = source.envelope.senderId
        val departed = { row: GroupEntity -> senderId in GroupMembersStore.decode(row.departed) }
        val before = groups.find(groupId)
        if (before == null || departed(before)) pinRosterFromSeed(source, gk, me)
        val group = groups.find(groupId)
        val why =
            when {
                group == null -> "not held yet"
                departed(group) -> "sender departed"
                else -> return false
            }
        if (!pendingGroupKeys.hold(groupId, source)) return false
        // The park is in memory, and a seed custody refused dead on arrival has no copy for the first-sight replay to read.
        openableLater.note(source.envelope.id, senderId)
        Log.i(TAG, "holding group key ${source.envelope.id} from $senderId: group $groupId $why")
        return true
    }

    /**
     * Pins the group a seed carries the founding roster of (`GroupKeyPayload.group`, work item #47), through
     * the one door every roster goes through — [reconcileGroup], so [vetRoster]'s derivation check (the id
     * *is* the hash of the founding set, we and the sender are in it, at most [GroupInfo.MAX_MEMBERS]) and
     * [rejoinBy]'s `sentAt > leftAt` guard apply exactly as they do to a group frame. Called only for the two
     * shapes that would otherwise park: no row, or the sender held as departed. For a departed sender whose
     * seed is a re-served *pre-leave* one the row is still reconciled (within the pin, no rejoin — what that
     * member's pre-leave chat frame already does through [handleChat]) and the caller then parks the seed as
     * before. A roster naming another group, or an over-cap one, is malformed and ignored (the seed parks).
     *
     * The seed is already in custody when this runs (`onDeliver` custodies before it dispatches), so the
     * first-sight custody replay inside [reconcileGroup] is told to skip it: the adopt, the ack and the root
     * gossip must come from this pass's own commit, not from a nested re-entry under the pin.
     */
    private suspend fun pinRosterFromSeed(
        source: InboundFrame,
        gk: GroupKeyPayload,
        me: String,
    ) {
        val roster = gk.group ?: return
        if (roster.id != gk.groupId || roster.members.size > GroupInfo.MAX_MEMBERS) return
        val env = source.envelope
        if (reconcileGroup(roster, env.senderId, clampFuture(env.sentAt), me, replayExcept = env.id)) {
            Log.i(TAG, "pinned group ${gk.groupId} from the seed ${env.id} of ${env.senderId}")
        }
    }

    /**
     * The release half: every seed parked for [groupId] whose sender the reconciled row can now adopt
     * re-enters [onDeliver], so the same open that was skipped commits and adopts — and the post-commit
     * `replayGroupCustody` then decrypts the group frame that just carried the roster (already custodied by
     * the time this runs). Runs **after** [reconcileGroup]'s transaction has committed: the adoption reads
     * the row. Like the custody replay, the frame re-enters with `relay = false` — no second flood, no
     * second fan-out; verify, custody and the exists-gate are all idempotent.
     *
     * [departed] is the row's tombstones as that transaction left them. A seed parked because its sender
     * is departed waits on that sender's own rejoin — the frame that lifts their tombstone, in the same
     * transaction that produced this set — so it stays parked, clock untouched, through every other
     * member's frame; replaying it would only park it again, stamped afresh, and the hold would never
     * age out.
     */
    private suspend fun replayHeldGroupKeys(
        groupId: String,
        departed: Set<String>,
    ) {
        pendingGroupKeys.release(groupId) { it.env.senderId !in departed }.forEach {
            metrics.onGroupSeedReplayed()
            onDeliver(WireEnvelope(relay = false, sig = it.wire.sig, signed = it.wire.signed), it.env, it.fromNodeId, it.kind)
        }
    }

    /**
     * Adopts a `CTL_GROUP_KEY` distribution's seeds, gated on actually holding the group, not having
     * left it, and the sender being in the effective roster (a departed member's stale distribution or
     * a non-member's noise adopts nothing). Runs inside the v2 ctl commit — same transaction, shared
     * lock already held. Returns the highest epoch worth acknowledging, or null.
     */
    private suspend fun adoptGroupSeeds(
        env: RelayEnvelope,
        plain: MessageContent,
        now: Long,
    ): Int? {
        val gk = plain.gk ?: return null
        if (gk.keys.isEmpty()) return null
        val group = groups.find(gk.groupId) ?: return null
        if (group.left || env.senderId !in GroupMembersStore.decode(group.members)) return null
        val result = groupRatchet.adoptSeeds(gk.groupId, env.senderId, gk.keys, now)
        repeat(result.freshChains) { metrics.onGroupSeedAdopted() }
        return result.ackEpoch
    }

    /**
     * Acknowledges an adopted seed distribution back to its sender (`CTL_GROUP_KEY_ACK` as an ordinary
     * v2 ctl DM) so their outbox stops re-sending. Post-commit and best-effort: a lost ack just means a
     * redundant, idempotent re-distribution later. The session that carried the distribution exists by
     * construction, so the seal needs no prekey here.
     *
     * Held toward a sender we are quiet toward (ADR 2026-12.ajfq, #377): a responder row we never sealed on, whose
     * sender the user has not accepted, nor any active group it is in ([AcceptanceSnapshot.acceptsPeer]). An ack sealed
     * there would confirm the sender's intro and answer it with no act of the user's. Nothing is queued: the adoption
     * and the custody replay have already run, and the sender's outbox re-sends the unacked seed, whose re-adoption is
     * idempotent and answers with the epoch to ack — so the first copy that lands once we accept the group or the
     * sender, or have sealed to them, is acked. The cost, accepted: the sender re-sends the seed until then, at its
     * flush cadence (link-up, the re-offer pass), behind its back-off. When the user accepts the group itself,
     * `MeshManager.ackSeedsOnGroupAccept` calls this at once for each member's newest adopted seed (contract revision 6):
     * `internal` for that one caller, so there is one builder of the ack.
     *
     * Answers what became of the ack, and hands the same to [onSettled] as soon as the seal returns, before the ack is
     * originated: the post-commit caller settles its [SeedAckLedger] ticket there, so an accept pass waiting on it is
     * not held behind the send.
     */
    internal suspend fun ackGroupSeed(
        senderId: String,
        groupId: String?,
        epoch: Int,
        me: String,
        now: Long,
        onSettled: (SeedAckLedger.Outcome) -> Unit = {},
    ): SeedAckLedger.Outcome {
        val bundle = groupId?.let { peers.find(senderId)?.pubKey }?.let { key -> PublicKeyBundle.decode(key) }
        if (groupId == null || bundle == null) return SeedAckLedger.Outcome.CannotSeal.also(onSettled)
        val id = FrameId.new()
        val aad = MessageCrypto.header(id, me, now, senderId)
        val plaintext =
            MessageContent(
                body = "",
                ctl = MessageContent.CTL_GROUP_KEY_ACK,
                gk = GroupKeyPayload(groupId = groupId, ackEpoch = epoch),
            ).encode()
        val sealed =
            when (
                val outcome =
                    ratchet.sealCtl(
                        answer = false,
                        peerId = senderId,
                        peerIkPub = bundle.dhPublicKey(),
                        peerSpk = null,
                        plaintext = plaintext,
                        aad = aad,
                        now = now,
                        scheme = EncEnvelope.VERSION_RATCHET,
                        acceptedPeer = { acceptance(me).acceptsPeer(senderId) { groups.active() } },
                    )
            ) {
                is RatchetSessions.AnswerSeal.Sealed -> {
                    outcome.env
                }

                RatchetSessions.AnswerSeal.Quiet -> {
                    metrics.onGroupSeedAckHeld()
                    return SeedAckLedger.Outcome.Quiet.also(onSettled)
                }

                // Declined never comes back without `answer`; CannotSeal is the old null.
                RatchetSessions.AnswerSeal.Declined, RatchetSessions.AnswerSeal.CannotSeal -> {
                    return SeedAckLedger.Outcome.CannotSeal.also(onSettled)
                }
            }
        val acked = SeedAckLedger.Outcome.Sealed(epoch).also(onSettled)
        originate(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = now,
                recipientId = senderId,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed)),
            ),
        )
        return acked
    }

    /**
     * The group-form (sender-key) decrypt-and-deliver — [decryptAndDeliverV2]'s shape re-applied: a
     * lock-free peek yields the plaintext for moderation/row-building, then the persist hook re-opens
     * on fresh state and commits the chain delta atomically with the message row (`db.withWriteTransaction`
     * outer, the shared ratchet lock inner). Typed engine failures map to drop reasons — all
     * delivery-local; the frame already custodied and will still relay. [reconcileGroup] already
     * vetted the roster and membership before this runs.
     */
    @Suppress("ReturnCount") // a drop-reason gate ladder; early returns ARE the readable form (cf. decrypt)
    private suspend fun decryptAndDeliverGroup(
        env: RelayEnvelope,
        content: ChatContent,
        enc: EncEnvelope,
        me: String,
        conversationId: String,
        plane: DeliveryPlane,
        via: String? = null,
    ) {
        val wireHeader = enc.g
        val groupId = env.group?.id
        // The group form is group-only and header-required; anything else is malformed by construction.
        if (wireHeader == null || groupId == null) {
            metrics.onDropped(DropReason.GROUP_RATCHET_BAD_HEADER)
            return
        }
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, groupId)
        val now = System.currentTimeMillis()
        val peek = groupRatchet.peekOpen(groupId, env.senderId, wireHeader, enc.nonce, enc.ct, aad, now)
        if (peek !is GroupRatchetEngine.OpenOutcome.Opened) {
            onGroupRatchetFailure(env, peek, groupId, me, now)
            return
        }
        val plain = MessageContent.decode(peek.plaintext)
        if (plain == null) {
            metrics.onDropped(DropReason.DECRYPT_FAILED)
            return
        }
        if (!plain.isSupported()) {
            metrics.onDropped(DropReason.UNKNOWN_CONTENT_VERSION)
            Log.w(TAG, "drop chat ${env.id}: unsupported content v=${plain.v}")
            return
        }
        val commit: suspend (suspend () -> Unit) -> Boolean = { onOpened ->
            db
                .withWriteTransaction {
                    groupRatchet.commitOpen(groupId, env.senderId, wireHeader, enc.nonce, enc.ct, aad, now, onOpened)
                }.also { committed -> if (committed) openableLater.opened(env.id, env.senderId) }
        }
        if (plain.ctl != null) {
            commitGroupCtl(env, plain, groupId, now, commit)
            return
        }
        // An edit (ADR 2026-12.awwd), beside the ctl arm: applied or held inside the chain step's own commit.
        if (plain.ed != null) return deliverEdit(env, plain, plain.ed, me, plane) { inTxn -> commit { val _ = inTxn() } }
        deliverChat(
            env,
            plaintextContent(content, plain),
            me,
            conversationId,
            plane,
            plain,
            via = via,
            // The same refusal as the DM commit's ([persistWithInlineAcks]): `save` is an upsert, so a row another sender
            // holds under this id, landed since the gate, keeps it; the chain step still commits.
            persist = { row ->
                var ours = true
                val _ =
                    commit {
                        val holder = messages.senderOf(row.id)
                        ours = holder == null || holder == env.senderId
                        // Only a row not held yet is written: a sibling copy's row may show its author's edit since
                        // (ADR 2026-12.awwd), and a whole-row save of the frame's words would take it back.
                        if (holder == null) {
                            messages.save(row)
                            foldHeldEdit(row)
                        }
                    }
                ours
            },
            persistDecides = true,
        )
    }

    /**
     * A group-form ctl keeps its contract regardless of the envelope it arrived in: advance the chain, persist nothing
     * as a message, ack nothing. Two ctls legitimately ride the group form, each applied atomically with the chain
     * delta inside [commit]: `CTL_REACTION` (a sealed group reaction, and the one that may notify — a reaction to a
     * message we wrote, only once the commit has landed, ADR 2026-10.59fu) and `CTL_SCOPE_CONFIG` (the group's relays,
     * docs/SPOOL_PROTOCOL.md §5, through [applyScopeConfig]). Everything else here — group-key machinery on pairwise
     * DMs, an unknown future value — commits the advance and does nothing. That includes `CTL_GROUP_TALK_KEY`: a talk key
     * is taken from a `gcall` beacon alone ([handleGroupCall]), so one sealed into a custodied `chat` does nothing.
     */
    private suspend fun commitGroupCtl(
        env: RelayEnvelope,
        plain: MessageContent,
        groupId: String,
        now: Long,
        commit: suspend (suspend () -> Unit) -> Boolean,
    ) {
        var reaction: ReactionEntity? = null
        val committed =
            commit {
                when (plain.ctl) {
                    MessageContent.CTL_REACTION -> {
                        reaction = applySealedReaction(env, plain.rp)
                    }

                    MessageContent.CTL_SCOPE_CONFIG -> {
                        applyScopeConfig(env, plain.sc, conversationId = groupId, groupId = groupId, now = now)
                    }
                }
            }
        if (committed) reaction?.let { noticeReaction(env, it) }
    }

    /**
     * Maps a typed group-form open failure to its drop reason, and — for the two shapes that mean "the seed
     * this frame needs isn't here" (never arrived / lost, or a stale-era chain after the sender wiped)
     * — feeds the key-request heuristic, sending a rate-limited `CTL_GROUP_KEY_REQ` when it fires.
     */
    private suspend fun onGroupRatchetFailure(
        env: RelayEnvelope,
        outcome: GroupRatchetEngine.OpenOutcome,
        groupId: String,
        me: String,
        now: Long,
    ) {
        val reason =
            when (outcome) {
                GroupRatchetEngine.OpenOutcome.Failed.NO_KEY -> DropReason.GROUP_RATCHET_NO_KEY
                GroupRatchetEngine.OpenOutcome.Failed.DUPLICATE -> DropReason.GROUP_RATCHET_DUPLICATE
                GroupRatchetEngine.OpenOutcome.Failed.BAD_HEADER -> DropReason.GROUP_RATCHET_BAD_HEADER
                GroupRatchetEngine.OpenOutcome.Failed.AEAD_FAIL -> DropReason.GROUP_RATCHET_AEAD_FAIL
                else -> DropReason.DECRYPT_FAILED
            }
        metrics.onDropped(reason)
        Log.w(TAG, "drop group ratchet chat ${env.id}: $outcome")
        if (reason == DropReason.GROUP_RATCHET_NO_KEY || reason == DropReason.GROUP_RATCHET_AEAD_FAIL) {
            // A seed adopted later opens it, but the adoption replays only our custody's copy (replayCustodiedGroupFrames).
            openableLater.note(env.id, env.senderId)
            maybeRequestGroupKey(env, groupId, me, now)
        }
    }

    /**
     * Sends a key request to [env]'s sender when the heuristic fires (≥3 distinct undecryptable
     * frames within the age window, ≥1 h since the last request to them for this group). An ordinary
     * v2 ctl DM (`CTL_GROUP_KEY_REQ`) — custodied by every relay, reaches an offline sender — answered
     * by the responder's re-seal of their current seeds. Never triggers an epoch advance.
     *
     * Held toward a sender we are quiet toward (ADR 2026-12.ajfq, #377), as [ackGroupSeed] is: nothing is sent, logged or
     * marked, so the request budget is not spent ([GroupRatchetSessions.noteUndecryptable] only reads it) and the first
     * undecryptable frame after we accept the group or the sender, or seal to them, may still ask. The cost, accepted:
     * a seed we missed keeps that sender's frames unreadable here until then, or until their seed re-send lands.
     */
    private suspend fun maybeRequestGroupKey(
        env: RelayEnvelope,
        groupId: String,
        me: String,
        now: Long,
    ) {
        // Age-gate (the custody dead-on-arrival guard, applied to the heuristic): a replayed ancient
        // frame — whose epoch is legitimately swept everywhere — must not burn the request budget.
        if (now - env.sentAt > GroupRatchetSessions.REQUEST_MAX_FRAME_AGE_MS) return
        if (!groupRatchet.noteUndecryptable(groupId, env.senderId, env.id, now)) return
        val peer = peers.find(env.senderId) ?: return
        if ((peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L) return
        val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) } ?: return
        val prekey =
            peer.prekeyId?.let { pid ->
                peer.prekeyPub
                    ?.let { runCatching { b64d(it) }.getOrNull() }
                    ?.let { RatchetEngine.PeerPrekey(id = pid, pub = it) }
            }
        val id = FrameId.new()
        val aad = MessageCrypto.header(id, me, now, env.senderId)
        val plaintext = MessageContent(body = "", ctl = MessageContent.CTL_GROUP_KEY_REQ, gk = GroupKeyPayload(groupId)).encode()
        val sealed =
            when (
                val outcome =
                    ratchet.sealCtl(
                        answer = false,
                        peerId = env.senderId,
                        peerIkPub = bundle.dhPublicKey(),
                        peerSpk = prekey,
                        plaintext = plaintext,
                        aad = aad,
                        now = now,
                        scheme = EncEnvelope.VERSION_RATCHET,
                        acceptedPeer = { acceptance(me).acceptsPeer(env.senderId) { groups.active() } },
                    )
            ) {
                is RatchetSessions.AnswerSeal.Sealed -> {
                    outcome.env
                }

                // Before the log, the count and the mark: a held request spends nothing of the budget.
                RatchetSessions.AnswerSeal.Quiet -> {
                    metrics.onGroupKeyRequestHeld()
                    return
                }

                // Declined never comes back without `answer`; CannotSeal is the old null.
                RatchetSessions.AnswerSeal.Declined, RatchetSessions.AnswerSeal.CannotSeal -> {
                    return
                }
            }
        Log.w(TAG, "requesting group key for $groupId from ${env.senderId}")
        metrics.onGroupKeyRequested()
        groupRatchet.markKeyRequested(groupId, env.senderId, now)
        originate(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = now,
                recipientId = env.senderId,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed)),
            ),
        )
    }

    /** The pinned peer's raw X25519 identity key — the ratchet's DH base — or null when it is not pinned. */
    private suspend fun pinnedDhKey(nodeId: String): ByteArray? =
        peers
            .find(nodeId)
            ?.pubKey
            ?.let { PublicKeyBundle.decode(it) }
            ?.dhPublicKey()

    /**
     * [decryptAndDeliver]'s door, true when it refused (and counted) the frame: an unsigned one outside [admitsUnsigned]'s
     * shape (`UNSIGNED_REFUSED`), and a v4 while post-quantum is off, which this build reads as a shipped build does —
     * dropped here (`UNKNOWN_ENVELOPE_VERSION`), carried all the same, since the carry gate never reads `v` (the pqxdh
     * contract §2).
     */
    private fun refusedAtTheDoor(
        env: RelayEnvelope,
        enc: EncEnvelope?,
        signed: Boolean,
    ): Boolean {
        if (!signed && !admitsUnsigned(enc)) {
            metrics.onDropped(DropReason.UNSIGNED_REFUSED)
            return true
        }
        if (enc?.v != EncEnvelope.VERSION_DM_PQ || pqOn()) return false
        metrics.onDropped(DropReason.UNKNOWN_ENVELOPE_VERSION)
        Log.w(TAG, "drop encrypted chat ${env.id}: v4 with post-quantum off")
        return true
    }

    /**
     * The one envelope shape the unsigned door admits (ADR 059): v3, the DM form, and nothing group-shaped. Any unsigned v4
     * is refused here (the pqxdh contract §6, revision 1), and an unsigned v3 carrying a post-quantum init is a bad header
     * ([pqShapeValid]); neither is ever counted as evidence. A classical init on an unsigned v3 tick is still admitted, as
     * `vectors/ratchet-v1.json`'s `ctlPlane` step 17 pins it: the contract's "any init" would move that frozen vector, so
     * this build refuses none it reads today and sends none ([MeshManager]'s `sealedTick` signs a tick that rides an init).
     */
    private fun admitsUnsigned(enc: EncEnvelope?): Boolean =
        enc != null && enc.v == EncEnvelope.VERSION_DM_V3 && enc.r != null && enc.g == null

    /**
     * v2 carries its 12-byte nonce; v3 and v4 carry the field empty and derive it (ADR 059, the pqxdh contract §6). Anything
     * else is structurally malformed — its own drop, and like every BAD_HEADER never a reset trigger.
     */
    private fun nonceShapeValid(enc: EncEnvelope): Boolean =
        if (enc.v == EncEnvelope.VERSION_RATCHET) enc.nonce.size == AesGcm.IV_BYTES else enc.nonce.isEmpty()

    /**
     * The post-quantum half of a DM header's shape (the pqxdh contract §6, the bad headers): a v4 envelope carries `r`, its
     * init, and that init's KEM half, and no wrapped keys; a v2 or v3 init never carries one. The KEM half's own bounds
     * (`kct` 1,568 bytes, `kpkid` 1 or more) are the engine's `headerSane`. False is `RATCHET_BAD_HEADER`, before any key
     * work.
     */
    private fun pqShapeValid(enc: EncEnvelope): Boolean {
        val pq = enc.r?.init?.pq
        return if (enc.v == EncEnvelope.VERSION_DM_PQ) pq != null && enc.keys.isEmpty() else pq == null
    }

    /** A DM envelope's whole shape before any key work: its nonce field ([nonceShapeValid]) and its KEM half ([pqShapeValid]). */
    private fun dmShapeValid(enc: EncEnvelope): Boolean = nonceShapeValid(enc) && pqShapeValid(enc)

    /** The nonce a DM envelope carries: v2's own 12 bytes, or null for the derived-nonce forms (v3, v4). */
    private fun carriedNonce(enc: EncEnvelope): ByteArray? = enc.nonce.takeIf { enc.v == EncEnvelope.VERSION_RATCHET }

    /** The plaintext schema follows the envelope version: v3 carries the labeled compact layout, v2 and v4 the named one. */
    private fun decodePlaintext(
        enc: EncEnvelope,
        plaintext: ByteArray,
    ): MessageContent? = if (enc.v == EncEnvelope.VERSION_DM_V3) MessageContentV2.decode(plaintext) else MessageContent.decode(plaintext)

    /**
     * An unsigned frame is a tick or nothing. It opened, so it is the session peer's — but a signature
     * stripped off a captured plain DM and re-injected point-to-point would open just as well, and it must
     * not deliver through this door (it would dodge custody and dedup the flooded copy away). Refused
     * before commit, so the chain index is untouched and the signed copy still opens later.
     */
    private fun unsignedButNotATick(
        signed: Boolean,
        plain: MessageContent,
    ): Boolean {
        if (signed || plain.ctl == MessageContent.CTL_RECEIPT) return false
        metrics.onDropped(DropReason.UNSIGNED_REFUSED)
        return true
    }

    /**
     * Maps a typed v2 open failure to its drop reason, and — for the two shapes that mean "the peer
     * assumes session state we don't have" (our DB wiped, or their epochs based on privs we retired) —
     * feeds the reset heuristic, sending a rate-limited session reset request when it fires.
     */
    private suspend fun onRatchetFailure(
        env: RelayEnvelope,
        outcome: RatchetEngine.OpenOutcome,
        me: String,
        now: Long,
        // False for a frame the unsigned door admitted (ADR 059): counted, never a reset trigger.
        authenticated: Boolean = true,
        // The frame as it arrived, for the floored reset's hold; null on a path with nothing to hold. Named by every
        // caller, never defaulted: the authenticated path's hold must not be lost to a call that forgot it.
        source: InboundFrame?,
        // The peer's [RatchetSessions.rootGeneration], read BEFORE the open that failed: a root change committed between
        // the two can then only make a floored reset's hold stale, never let it outlive its era (ADR 2026-11.sfms).
        generation: Long = ratchet.rootGeneration(env.senderId),
    ) {
        val reason = dropReasonOf(outcome)
        // On [downgradeClock]: the open path's wall clock in production, a rig's staged day in tests.
        if (reason == DropReason.RATCHET_DOWNGRADE_REFUSED) return onDowngradeDrop(env, me, downgradeClock(), authenticated)
        metrics.onDropped(reason)
        // The header fields are the whole diagnosis for these: EPOCH_GONE says only "we could not find a
        // base key", and which one — our local epoch `pe`, or the signed prekey when `pe` is 0 — is what
        // separates two peers sitting in different eras from a swept retention window. Cheap, and drops are
        // already rate-limited by being drops.
        val r = WireCodec.decodeChecked<ChatContent>(env.payload)?.enc?.r
        Log.w(TAG, "drop v2 chat ${env.id}: $outcome se=${r?.se} pe=${r?.pe} n=${r?.n} init=${r?.init != null}")
        if (authenticated && opensOnceTheFloorEnds(env, reason, r?.init?.eph, generation)) openableLater.note(env.id, env.senderId)
        if (reason == DropReason.RATCHET_RESET_FLOORED) {
            holdFlooredReset(env, r?.init?.eph, source, generation, authenticated, now)
            return
        }
        // AEAD_FAIL joins the two missing-state cases as a reset trigger. It is the *split-brain* failure —
        // both sides hold a session and the roots disagree — and it is the only one that cannot resolve
        // itself: NO_SESSION and EPOCH_GONE each say "we lack something", and the peer's own traffic
        // eventually supplies it, whereas two disagreeing roots re-serve undecryptable custody at each
        // other indefinitely. Safe to act on because the frame is already authenticated: `verifyInbound`
        // checks the Ed25519 signature against the pinned bundle BEFORE any decrypt, so a signature-valid
        // frame that fails the AEAD is a real peer whose era diverged, not a tampered one. Corruption in
        // transit cannot reach here either — it would fail the signature first. The heuristic's own bounds
        // (≥3 distinct frame ids, a 6 h per-peer floor, a pinned ratchet-capable peer) still apply. The
        // group path above already recovers from its own AEAD_FAIL (GROUP_RATCHET_AEAD_FAIL →
        // maybeRequestGroupKey); the DM path was the outlier, not this the novelty.
        // DUPLICATE used to count too, on the theory that several DISTINCT frames landing on consumed chain
        // indices meant the sender had restarted its chain while we kept ours. ADR 024 removed it: the
        // distinct-id rule does not separate that from the benign case, because a re-served *backlog* is
        // many distinct ids, not one id repeating. And a consumed index is proof we already decrypted that
        // frame, so the re-serve is our own delivered history — the one shape that can never mean divergence.
        // The desync it was proxying for is fixed at the source now, at all three sites that change a root.
        // The unsigned tick (ADR 059) is the one frame that reaches here WITHOUT that signature check, and
        // it is exactly why it may never feed the heuristic: three forged frames with distinct ids would
        // otherwise buy an attacker a session reset per pair — a purge, a re-root, a day of re-seals.
        if (authenticated && reason in RESET_TRIGGERING_DROPS) {
            // The frame is addressed to us and we could not open it. If a reset is on its way (ours, sent
            // already or about to be), the sender answers with a fresh seal of this very frame under the
            // same id — which the router would otherwise dedup for ten minutes, since the copy custody just
            // served us is what put the id in its set. Reopen it under a guard naming the sender: the id then
            // stays unmarked until a copy opens (settleReopened), and only the sender's own signed copies are
            // delivered meanwhile, so a stale original cannot spend the reopen (#347).
            // This opens our gate only: a relay between us that saw the id in its window drops that seal, which
            // is why the sender seals it once more after the window (MeshManager.resealRecentDmsTo, ADR 2026-10.dmgw).
            reopenFrame(env.id, env.senderId)
            maybeRequestReset(
                env,
                me,
                now,
                epochGoneBase = r?.pe?.takeIf { reason == DropReason.RATCHET_EPOCH_GONE },
                initEph = r?.init?.eph,
                generation = generation,
            )
        }
    }

    /**
     * [onRatchetFailure]'s downgrade refusal. Only a signed frame counts (`RATCHET_DOWNGRADE_REFUSED`, `pqDowngradeRefused`,
     * the log line) and may reach [onDowngradeRefused]: an unsigned v3 tick carrying a classical init is anyone's bytes on the
     * air, so it is counted as `UNSIGNED_REFUSED` and nothing else (the stage 3 reviews).
     */
    private suspend fun onDowngradeDrop(
        env: RelayEnvelope,
        me: String,
        now: Long,
        authenticated: Boolean,
    ) {
        if (!authenticated) {
            metrics.onDropped(DropReason.UNSIGNED_REFUSED)
            return
        }
        // The lock binds only the keep set (revision 10): a pinned stranger's classical init that would replace a
        // post-quantum root is dropped with no count and no reset.
        if (!pqLocked(env.senderId)) {
            metrics.onDropped(DropReason.RATCHET_CLASSICAL_REFUSED)
            return
        }
        metrics.onDropped(DropReason.RATCHET_DOWNGRADE_REFUSED)
        val turn = refusedFrames.claim(env.senderId, env.id, now)
        if (turn == PqRefusedFrames.Turn.FIRST) {
            metrics.onPqDowngradeRefused()
            Log.w(TAG, "refused a classical init from ${env.senderId} (${env.id.take(ID_CHARS)}): its post-quantum key is pinned")
        }
        if (turn != PqRefusedFrames.Turn.NONE) onDowngradeRefused(env, me, now, counts = turn == PqRefusedFrames.Turn.FIRST)
    }

    /** Whether [nodeId] is locked (the pqxdh contract §8, revision 10): its post-quantum key pinned and it in the keep set. */
    private suspend fun pqLocked(nodeId: String): Boolean = pqKeys.locked(nodeId) && pqKeepSet().keeps(nodeId)

    /**
     * Whether [session] is an **unconfirmed** post-quantum init of our own (the pqxdh contract §8, revisions 11 and 30): that
     * init is already what a locked peer must take, and it takes it by the kind rule, so a reset of ours on top would only
     * re-root past it. Not one the peer confirmed (revision 30): a peer that confirmed our root and then lost its state can
     * no longer adopt anything of it, and its flagged classical reset — with no follow-up for F4 to read — is the only
     * evidence we get; a confirmed root is judged by [isLiveEvidence] like any other, which still settles a re-served init
     * from before it. Not our own classical init either: the locked peer refuses that one too, and our reset (v4 toward a
     * ready peer) is what ends the wait.
     */
    private fun meetsOwnInit(session: RatchetEngine.SessionState): Boolean =
        session.weAreInitiator && session.rootIsPq && !session.confirmed

    /** The drop reason a typed DM open failure is counted under ([onRatchetFailure]). */
    private fun dropReasonOf(outcome: RatchetEngine.OpenOutcome): DropReason =
        when (outcome) {
            RatchetEngine.OpenOutcome.Failed.NO_SESSION -> DropReason.RATCHET_NO_SESSION
            RatchetEngine.OpenOutcome.Failed.EPOCH_GONE -> DropReason.RATCHET_EPOCH_GONE
            RatchetEngine.OpenOutcome.Failed.DUPLICATE -> DropReason.RATCHET_DUPLICATE
            RatchetEngine.OpenOutcome.Failed.BAD_HEADER -> DropReason.RATCHET_BAD_HEADER
            RatchetEngine.OpenOutcome.Failed.AEAD_FAIL -> DropReason.RATCHET_AEAD_FAIL
            RatchetEngine.OpenOutcome.Failed.RESET_FLOORED -> DropReason.RATCHET_RESET_FLOORED
            RatchetEngine.OpenOutcome.Failed.DOWNGRADE_REFUSED -> DropReason.RATCHET_DOWNGRADE_REFUSED
            else -> DropReason.DECRYPT_FAILED
        }

    /**
     * The lock's v1 half (the pqxdh contract §8, revisions 1 and 10): a v1 DM addressed to us from a peer whose
     * post-quantum key is pinned and that is in our keep set is refused, counted (`RATCHET_DOWNGRADE_REFUSED`,
     * `pqDowngradeRefused`), and true; a group v1 frame is still accepted, since a group with a pre-ratchet member
     * stays classical. A refusal feeds [onDowngradeRefused] only when its `sentAt` (the sender's clock) is at or after
     * the pin (our clock) less [Protocol.MAX_FUTURE_SKEW_MS]: a v1 DM older than the pin is the peer's past, re-served,
     * never evidence it still downgrades. An unsigned copy is refused too, but counted `UNSIGNED_REFUSED` only, with no
     * log; a signed one counts once per frame id ([PqRefusedFrames]).
     */
    private suspend fun refusesV1Dm(
        env: RelayEnvelope,
        enc: EncEnvelope,
        me: String,
        signed: Boolean,
    ): Boolean {
        val dmToUs = env.group == null && env.recipientId == me
        if (enc.v > EncEnvelope.MAX_SUPPORTED_VERSION || !dmToUs) return false
        val pin = pqKeys.pin(env.senderId) ?: return false
        // A pinned stranger isn't locked (revision 10): its v1 DM opens as before.
        if (!pqKeepSet().keeps(env.senderId)) return false
        // An unsigned copy is anyone's bytes on the air: refused, counted as such and nothing else, as [onDowngradeDrop]
        // counts an unsigned init (the stage 3 security review), so a replay never moves the downgrade oracle.
        if (!signed) {
            metrics.onDropped(DropReason.UNSIGNED_REFUSED)
            return true
        }
        metrics.onDropped(DropReason.RATCHET_DOWNGRADE_REFUSED)
        // Each frame counts once (F5).
        // The wall clock the ratchet's floors are stamped on, as the v2 open path takes it.
        val now = downgradeClock()
        val turn = refusedFrames.claim(env.senderId, env.id, now)
        if (turn == PqRefusedFrames.Turn.FIRST) {
            metrics.onPqDowngradeRefused()
            Log.w(TAG, "refused a v1 DM from ${env.senderId} (${env.id.take(ID_CHARS)}): its post-quantum key is pinned")
        }
        when {
            turn == PqRefusedFrames.Turn.NONE -> {}

            env.sentAt >= pin.pinnedAt - Protocol.MAX_FUTURE_SKEW_MS -> {
                onDowngradeRefused(env, me, now, counts = turn == PqRefusedFrames.Turn.FIRST)
            }

            // Older than the pin: the peer's past, re-served, never evidence. A final verdict.
            else -> {
                refusedFrames.settle(env.senderId, env.id)
            }
        }
        return true
    }

    /**
     * A downgrade refusal from [env]'s sender (the pqxdh contract §8, revision 1, the maintainer's decision): the threshold-one
     * post-quantum reset. Signed frames only (the caller's), claimed per frame ([PqRefusedFrames]): [counts] on the first
     * copy only, which alone counts a decline; a later copy runs here only while the frame is deferred and past its
     * retry-not-before. The gates ([downgradeGates]) end the frame one of two ways:
     *
     * - **Settled**, for good: a reset sealed; a final verdict (out of era — [isLiveEvidence]'s pz9g/gcrd gate, so a
     *   re-served classical frame from before our own reset never fires another — or our own unconfirmed post-quantum init
     *   meets it, [meetsOwnInit]); or the hand-off to the 3-frame heuristic past the group-only budget.
     * - **Deferred**, owed ([owedDowngrades]): not ready toward the sender (one want for its `pqkeys` is raised, revision 8),
     *   inside our 6 h undecryptable floor ([RatchetSessions.downgradeResetDue]), or a reset [sendSessionReset] declined
     *   (qerd's minute guard after the peer adopted an init of ours, a race we won, a reclaim, or no prekey). None of
     *   those re-seals this frame's message, so the reset stays owed: a copy at or after the retry-not-before runs the
     *   gates again, uncounted; `MeshManager.afterPqPin` retries the owed frame as soon as we are ready, whichever id is
     *   smaller and whether or not a copy ever comes; and its 60 s re-root tick retries what has come due. Through the
     *   same gates each time, so a retry takes the budget only on a run about to seal, and hands it back on a decline.
     *
     * The reset is v4, so the peer re-seals what it sent us under the new root and the refused frame's message comes back.
     *
     * With [remnantAt], [env] is no refusal but a classical remnant we read (F4's owed reset, [oweResetOnRemnant]), whose
     * init is stamped [remnantAt]: always uncounted, and remembered with the owed entry so every retry runs the remnant's
     * gates ([downgradeGates]).
     */
    private suspend fun onDowngradeRefused(
        env: RelayEnvelope,
        me: String,
        now: Long,
        counts: Boolean,
        remnantAt: Long? = null,
    ) {
        // A run that threw retries a minute on rather than holding its frame for good.
        var verdict: DowngradeVerdict = DowngradeVerdict.Deferred(now + DOWNGRADE_RETRY_MS, declined = false)
        try {
            verdict = downgradeGates(env, me, now, counts, remnantAt)
        } finally {
            val sender = env.senderId
            when (val v = verdict) {
                DowngradeVerdict.Settled -> {
                    refusedFrames.settle(sender, env.id)
                    endOwed(sender, env.id)
                }

                is DowngradeVerdict.Deferred -> {
                    // A reset that sealed on another run while this one was in flight settled the frame ([PqRefusedFrames
                    // .settleAll]): it stays settled, and nothing is owed for it.
                    if (refusedFrames.defer(sender, env.id, v.notBefore)) {
                        // Its signed time, clamped to our clock plus the skew, so a stamp far ahead can't hold the entry.
                        val signedAt = minOf(env.sentAt, now + Protocol.MAX_FUTURE_SKEW_MS)
                        // A remnant takes the sender's entry over whatever its signed time (revision 30): its copies read
                        // DUPLICATE, so the entry is its only way back, while a refusal's copies are refused, and retried, again.
                        // Its stamp rides as the entry's own ([PqOwedResets.Entry.stamp]), which a refresh may raise.
                        val evicted =
                            owedDowngrades.owe(
                                sender,
                                env,
                                env.id,
                                signedAt,
                                now,
                                budgeted = v.budgeted,
                                declined = v.declined,
                                takeOver = remnantAt != null,
                                stamp = remnantAt,
                            )
                        // A debt a full table gave up ends its want too (revision 42), the new one's included.
                        evicted.forEach { onDowngradeWantEnded(it) }
                        // Not ready: one want for its `pqkeys`, raised only now the debt it lives with is written, so the
                        // ask it starts (`MeshManager.downgradeWants`' owed check) never reads the want before its debt.
                        if (v.wantsKeys && owedDowngrades.entry(sender) != null) onDowngradeWant(sender)
                    } else {
                        endOwed(sender, env.id)
                    }
                }
            }
        }
    }

    /** What [downgradeGates] made of a refused frame: done with for good, or owed a retry from [Deferred.notBefore] on. */
    private sealed interface DowngradeVerdict {
        data object Settled : DowngradeVerdict

        /**
         * [declined]: a reset sealed nothing, which backs the next retry off; [budgeted]: the sender is group-only;
         * [wantsKeys]: deferred because we are not ready toward the sender, so its one-off want is raised once the debt is
         * written ([onDowngradeRefused]).
         */
        data class Deferred(
            val notBefore: Long,
            val declined: Boolean,
            val budgeted: Boolean = false,
            val wantsKeys: Boolean = false,
        ) : DowngradeVerdict
    }

    /**
     * [onDowngradeRefused]'s gates for [env]; see there for which verdict is which. An uncounted run (a retry: a copy past
     * its retry-not-before, the pin, the tick) reads the lock again first and settles a frame from a sender no longer
     * locked — blocked, out of every shared group, its request ended (the stage 3 security review, the #329 shape) — and one
     * past its [PqOwedResets.DEFAULT_TTL_MS], whose message no reset brings back.
     *
     * A remnant's run ([remnantAt], F4's owed reset, the pqxdh contract §8, revisions 28, 29 and 33) swaps three gates, since
     * its frame opened and is no refusal:
     * - **The era:** [remnantPostdates] on the remnant's stored init stamp (clamped past the session it was read under) in
     *   place of [isLiveEvidence] on the frame's `sentAt` (the contract's Q4 rule; the two disagree on a follow-up flushed
     *   with an older stamp than its init). The session must still be post-quantum and confirmed — so [meetsOwnInit], an
     *   unconfirmed init's gate, never holds. That clock rule alone settles the entry (revision 33: no root tag), so a
     *   root moved to the peer's own older v4 reset, delivered late after its wipe, keeps the debt; the accepted cost is at
     *   most one redundant reset ([oweResetOnRemnant]).
     * - **No reopen** of its id at the router: the frame opened, and its re-served copies read `DUPLICATE`, so a guard
     *   would never clear.
     * - **Past the group-only budget**, it is deferred as a decline (backed off), never handed to the 3-frame heuristic,
     *   which counts frames we could not open.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod") // one exit per gate, as the ladder reads
    private suspend fun downgradeGates(
        env: RelayEnvelope,
        me: String,
        now: Long,
        counts: Boolean,
        remnantAt: Long? = null,
    ): DowngradeVerdict {
        val sender = env.senderId
        if (!counts) {
            if (!pqLocked(sender)) {
                Log.d(TAG, "downgrade gate: ${env.id} from $sender, no longer locked: nothing owed")
                return DowngradeVerdict.Settled
            }
            if (owedDowngrades.entry(sender)?.let { owedDowngrades.expired(it, now) } == true) {
                Log.d(TAG, "downgrade gate: ${env.id} from $sender owed past a day: dropped")
                return DowngradeVerdict.Settled
            }
        }
        val session = ratchet.sessionFor(sender)
        if (remnantAt != null) {
            if (session == null || !remnantPostdates(session, remnantAt)) {
                Log.d(TAG, "downgrade gate: remnant ${env.id} from $sender no longer newer than a confirmed post-quantum session")
                return DowngradeVerdict.Settled
            }
        } else if (session != null && !isLiveEvidence(env, session, now)) {
            Log.d(TAG, "downgrade gate: ${env.id} from $sender pre-era sentAt=${env.sentAt} establishedAt=${session.establishedAt}")
            return DowngradeVerdict.Settled
        }
        // Our own unconfirmed post-quantum init is what the peer must take (revisions 11 and 30, [meetsOwnInit]): a reset of
        // ours on top would only re-root past it. A remnant's run never meets it: its session is confirmed.
        if (session != null && meetsOwnInit(session)) {
            Log.d(TAG, "downgrade gate: ${env.id} from $sender meets our own init, which the peer adopts")
            return DowngradeVerdict.Settled
        }
        val budgeted = !isAccepted(sender, me)
        if (!PqReadiness.ready(pqOn(), pqKeys.keys(sender)?.version, clock())) {
            Log.d(TAG, "downgrade gate: not ready toward $sender, asking for its pqkeys")
            return DowngradeVerdict.Deferred(now + DOWNGRADE_RETRY_MS, declined = false, budgeted = budgeted, wantsKeys = true)
        }
        if (!ratchet.downgradeResetDue(sender, now)) {
            return DowngradeVerdict.Deferred(ratchet.downgradeResetDueAt(sender), declined = false, budgeted = budgeted)
        }
        // As for the heuristic's reset: the sender's re-seal of this very frame keeps its id, which the router would
        // otherwise dedup for ten minutes (#347's guard). Whichever path answers below, the 3-frame fallback included. Not
        // a remnant's frame, which opened.
        if (remnantAt == null) reopenFrame(env.id, sender)
        // The pqxdh contract §8, revision 16: a direct contact (accepted, verified, or a DM the user wrote) gets the at-once
        // reset uncapped; a peer kept only through a group draws on one budget shared by all of them, taken only by a run
        // about to seal. Past it, the 3-frame heuristic decides, and the decline is counted.
        if (budgeted && !groupOnlyResets.take(now)) {
            if (remnantAt != null) {
                val declines = (owedDowngrades.entry(sender)?.declines ?: 0) + 1
                Log.d(TAG, "downgrade gate: remnant from $sender, kept only through a group, waits on the hour's resets")
                return DowngradeVerdict.Deferred(PqOwedResets.declineRetryAt(now, declines), declined = true, budgeted = true)
            }
            if (counts) metrics.onPqDowngradeResetDeclined()
            Log.d(TAG, "downgrade gate: $sender is kept only through a group and the hour's resets are spent")
            maybeRequestReset(env, me, now)
            return DowngradeVerdict.Settled
        }
        var declined: String? = "the reset threw"
        try {
            declined = sendSessionReset(sender, me, now, RatchetSessions.ResetCause.UNREADABLE)
        } finally {
            // A reset that sealed nothing — declined, or thrown — spends nothing of the shared budget (the stage 3 reviews).
            // Counted per frame, like the decline: only a first sight's refund is.
            if (budgeted && declined != null) {
                groupOnlyResets.refund(now)
                if (counts) metrics.onPqGroupOnlyResetRefunded()
            }
        }
        if (declined == null) {
            // One reset re-seals everything the sender sent us: nothing more is owed toward it, and no frame of theirs
            // deferred before it may fire another — a replay of one past STRANDED_TAIL_MS reads as live evidence again.
            endOwed(sender)
            refusedFrames.settleAll(sender)
            return DowngradeVerdict.Settled
        }
        val declines = (owedDowngrades.entry(sender)?.declines ?: 0) + 1
        Log.d(TAG, "no post-quantum reset to $sender yet (decline $declines): $declined")
        return DowngradeVerdict.Deferred(PqOwedResets.declineRetryAt(now, declines), declined = true, budgeted = budgeted)
    }

    /**
     * Retries the owed downgrade resets ([onDowngradeRefused]): toward [only] when given, else toward every sender owed one,
     * each through the same gates, uncounted (which re-read the lock first). [force] (our readiness toward [only] just
     * began: `MeshManager.afterPqPin`) runs it whatever its retry-not-before; else only what has come due (`MeshManager`'s
     * 60 s re-root tick). A frame another run holds right now is left to it; one another path settled is dropped. One
     * sender's failure is logged and skips only that sender. [now] is the wall clock the ratchet's floors are stamped on,
     * as the open path takes it.
     */
    internal suspend fun retryOwedDowngrades(
        only: String? = null,
        force: Boolean = false,
        now: Long = downgradeClock(),
    ) {
        val owed = owedDowngrades.entries(only)
        if (owed.isEmpty()) return
        val me = identity.nodeId()
        owed.forEach { (sender, entry) ->
            runCatchingUnlessCancelled {
                when (refusedFrames.claim(sender, entry.frameId, now, force)) {
                    PqRefusedFrames.Turn.NONE -> {
                        if (refusedFrames.settled(sender, entry.frameId)) endOwed(sender, entry.frameId)
                    }

                    else -> {
                        // The entry's stamp, which a later remnant's refresh may have raised (revision 37).
                        onDowngradeRefused(entry.frame, me, now, counts = false, remnantAt = entry.stamp)
                    }
                }
            }.onFailure { Log.w(TAG, "owed downgrade reset to $sender failed: ${it.message}") }
        }
    }

    /** Whether [senderId]'s refused [frameId] is settled for good ([PqRefusedFrames.settled]): a test's view of the settle. */
    @VisibleForTesting
    internal fun refusedFrameSettled(
        senderId: String,
        frameId: String,
    ): Boolean = refusedFrames.settled(senderId, frameId)

    /**
     * Whether a downgrade reset is still owed to [senderId] ([owedDowngrades]), an entry past its day reading as none though
     * no retry has settled it yet: what keeps the sender's one-off want alive (`MeshManager.downgradeWants`, the pqxdh
     * contract §5, revision 42), and a test's view of the entry.
     */
    internal fun owesDowngradeReset(senderId: String): Boolean =
        owedDowngrades.entry(senderId)?.let { !owedDowngrades.expired(it, downgradeClock()) } == true

    /**
     * Drops [sender]'s owed entry (only while it is [frameId]'s, when given) and, once nothing is owed to it, ends its
     * one-off want ([onDowngradeWantEnded], the pqxdh contract §5, revision 42): settled by a reset, by a final verdict or
     * by its day's expiry, or forgotten. Every removal goes through here, so a want never outlives its debt.
     */
    private fun endOwed(
        sender: String,
        frameId: String? = null,
    ) {
        val had = owedDowngrades.entry(sender) != null
        owedDowngrades.remove(sender, frameId)
        // Once per debt: a settle that ends the entry and its frame's own settle after it tell the hook once.
        if (had && owedDowngrades.entry(sender) == null) onDowngradeWantEnded(sender)
    }

    /** [nodeId] was blocked or removed: nothing is owed to it any more, and its refused frames are done with. */
    internal fun forgetOwedDowngrades(nodeId: String) {
        owedDowngrades.entry(nodeId)?.let { refusedFrames.settle(nodeId, it.frameId) }
        endOwed(nodeId)
    }

    /**
     * Whether a signed DM that failed to open may still open here once a floor ends (ADR 2026-11.sfms): the reset the floor
     * refused, and a follow-up the reset we hold floored explains (its init, unflagged, under a root we adopt only at the
     * re-open). The re-open replays only custody's copies of those follow-ups, so [mayOpenLater] must keep a band frame's
     * re-pull. Never DUPLICATE or BAD_HEADER, whose retry lands nowhere. Reads only.
     */
    private fun opensOnceTheFloorEnds(
        env: RelayEnvelope,
        reason: DropReason,
        initEph: ByteArray?,
        generation: Long,
    ): Boolean =
        when (reason) {
            DropReason.RATCHET_RESET_FLOORED -> true
            DropReason.RATCHET_DUPLICATE, DropReason.RATCHET_BAD_HEADER -> false
            else -> flooredResets.explains(env.senderId, initEph, generation)
        }

    /**
     * Whether the frame under [envelopeId] last failed to open in a way later state here may cure, and has not opened
     * since: a group frame ahead of its seed, a peer's reset our floor refused and the follow-ups it explains, a seed
     * parked for a group we do not hold yet ([OpenableLater]). The spool client asks it right after its own delivery
     * returns, to decide whether a §9.6 accounted id may be persisted (docs/SPOOL_PROTOCOL.md, ADR 062): a true keeps the
     * band frame's re-pull after a restart, its only way back once custody refused it. Keyed by id, so a radio copy that
     * failed first answers for the spool's copy the router deduped. The decrypt runs inline under the router's
     * `NonCancellable` delivery, so the answer is final when `MeshRouter.handleInbound` returns. In memory, no side effect.
     */
    fun mayOpenLater(envelopeId: String): Boolean = openableLater.contains(envelopeId)

    /**
     * Holds a peer's reset our floor refused (`RESET_FLOORED`, ADR 2026-11.sfms) until [MeshManager]'s tick re-opens it.
     * Synchronously, inside the failure that refused it, so a replayed reset that floors again holds before its follow-ups
     * replay. Only a signed frame: the flag rides outside a v2 frame's AEAD, so the signature is what makes it the peer's.
     */
    @Suppress("LongParameterList") // the failure's own inputs, handed through
    private fun holdFlooredReset(
        env: RelayEnvelope,
        initEph: ByteArray?,
        source: InboundFrame?,
        generation: Long,
        authenticated: Boolean,
        now: Long,
    ) {
        if (!authenticated || source == null || initEph == null) return
        val held = FlooredResets.Held(HeldFrame(source.wire, env, source.fromNodeId, now, source.kind), initEph, generation)
        if (flooredResets.hold(env.senderId, held)) {
            Log.d(TAG, "holding floored reset ${env.id} from ${env.senderId} until our replacement floor ends")
        }
    }

    /**
     * The held floored resets whose peer's floor is open now, each taken out of the hold (ADR 2026-11.sfms). The floor is
     * judged on the open path's own clock — the one [decryptAndDeliverV2] stamps the floor with — never the manager's. A
     * hold whose era moved since is dropped, never returned. The caller re-delivers each; one that floors again holds
     * again, after another adoption, so this runs at most once per floor.
     */
    fun dueFlooredResets(): List<FlooredResets.Held> {
        val now = System.currentTimeMillis()
        return flooredResets.peers().mapNotNull { peer ->
            val held = flooredResets.valid(peer, ratchet.rootGeneration(peer)) ?: return@mapNotNull null
            held.takeIf { ratchet.resetFloorOpen(peer, now) && flooredResets.take(peer, it) }
        }
    }

    /**
     * Sends a session reset request to [env]'s sender when the heuristic fires (≥3 distinct
     * undecryptable frames, ≥6 h since the last request). The request is an ordinary v2 DM — fresh
     * X3DH init in the header, `ctl = CTL_SESSION_RESET` inside the ciphertext — deliberately NOT a
     * new frame type, so pre-ratchet relays custody it like any chat and it reaches an offline peer.
     *
     * [epochGoneBase] is the header's `pe` when the frame failed as `EPOCH_GONE`, else null. A frame sealed against
     * one of our epochs that retention already retired, behind an epoch the peer has since sealed against, is
     * doomed the way a pre-era frame is ([RatchetSessions.isRetiredBase], ADR 2026-10.9wvr) and is gated in the same
     * place, ahead of the distinct-id LRU. The field case (2026-10-16): after a restart a neighbour re-served its
     * custody, and three peers' in-era frames sealed against epochs the 16-row cap had long retired passed the 48 h
     * escape of [isLiveEvidence] and re-rooted three healthy sessions in nine seconds — the one whose peer was out of
     * range stayed unconfirmed, and with it off the relay's scope table.
     */
    private suspend fun maybeRequestReset(
        env: RelayEnvelope,
        me: String,
        now: Long,
        epochGoneBase: Int? = null,
        initEph: ByteArray? = null,
        generation: Long = ratchet.rootGeneration(env.senderId),
    ) {
        val session = ratchet.sessionFor(env.senderId)
        if (session != null && !isLiveEvidence(env, session, now)) {
            // Never silent: a pair wedged in the field otherwise presents exactly like one whose
            // heuristic simply has not reached three distinct failures yet. Rate-limited by sitting on
            // the drop path — this only runs for frames already counted as an undecryptable drop.
            Log.d(
                TAG,
                "reset gate: ${env.id} from ${env.senderId} pre-era " +
                    "sentAt=${env.sentAt} establishedAt=${session.establishedAt} " +
                    "weAreInitiator=${session.weAreInitiator}",
            )
            return
        }
        val retired = epochGoneBase?.let { ratchet.retiredBase(env.senderId, it) }
        if (retired != null) {
            Log.d(
                TAG,
                "reset gate: ${env.id} from ${env.senderId} retired epoch " +
                    "pe=${retired.pe} lowestRetained=${retired.lowestRetained} highestPeAcked=${retired.highestPeAcked}",
            )
            return
        }
        // The resetter's own follow-up, sealed under the reset we hold floored (ADR 2026-11.sfms): it carries that reset's
        // init, unflagged, and fails only because we have not adopted it yet. The re-open replays it; counted, it would fire
        // our own reset in the meantime.
        if (flooredResets.explains(env.senderId, initEph, generation)) {
            Log.d(TAG, "reset gate: ${env.id} from ${env.senderId} rides the reset we hold floored")
            return
        }
        if (!ratchet.noteUndecryptable(env.senderId, env.id, now)) return
        sendSessionReset(env.senderId, me, now, RatchetSessions.ResetCause.UNREADABLE)?.let {
            Log.d(TAG, "no session reset to ${env.senderId}: $it")
        }
    }

    /**
     * Whether an undecryptable frame is evidence that the session we hold *now* is broken, rather than
     * ciphertext that was already doomed before it arrived. Gates the heuristic ahead of
     * [RatchetSessions.noteUndecryptable] so doomed frames never enter the distinct-id LRU either — eight
     * slots is small enough that a re-served backlog would otherwise evict the real failures.
     *
     * Re-rooting is exactly what discards the keys the previous era was sealed under, so every frame
     * authored before [RatchetEngine.SessionState.establishedAt] is permanently unreadable by
     * construction — arriving late says nothing about the session we hold now. Without that gate the
     * heuristic is self-sustaining, which is what ADR 024 was opened for: each reset strands a custody
     * TTL's worth of ciphertext, the re-serves of it trip the peer's heuristic, its reset strands ours,
     * and the pair re-roots past each other indefinitely — a six-hour blackout per cycle in the field.
     *
     * **The comparison is only single-clock in one direction** (ADR 026; ADR 024's claim that it "reads
     * identically on both ends" was wrong). [RelayEnvelope.sentAt] is always the *sender's* clock, while
     * `establishedAt` follows [RatchetEngine.SessionState.weAreInitiator] exactly:
     *
     * - `weAreInitiator == false` — we adopted the peer's `InitPayload.at` (establish, replacement, or
     *   race-loser), so `establishedAt` is that same peer's clock. Exact; compared as-is.
     * - `weAreInitiator == true` — `RatchetEngine.initiate` wrote OUR clock. Comparing it against the
     *   peer's `sentAt` spans two devices, and a peer whose clock lags ours has every frame classified
     *   pre-era until the skew is worked off — the heuristic silently disabled in that direction, on a
     *   population that often runs for weeks without network time.
     *
     * For that half: [Protocol.MAX_FUTURE_SKEW_MS] absorbs ordinary disagreement, and
     * [RatchetSessions.STRANDED_TAIL_MS] bounds the rest. The second is the part skew cannot defeat — it
     * compares our own clock against our own stamp, and once the era has outlived every retention window
     * there is no stranded tail left anywhere to protect, so continued undecryptable traffic is real
     * divergence whatever the peer thinks the time is.
     *
     * No session means no era to compare against, and nothing to protect: a reset is the correct and only
     * response to a peer we cannot read at all, so those frames pass (the caller's null check).
     */
    private fun isLiveEvidence(
        env: RelayEnvelope,
        session: RatchetEngine.SessionState,
        now: Long,
    ): Boolean {
        if (!session.weAreInitiator) return env.sentAt >= session.establishedAt
        if (now - session.establishedAt >= RatchetSessions.STRANDED_TAIL_MS) return true
        return env.sentAt >= session.establishedAt - Protocol.MAX_FUTURE_SKEW_MS
    }

    /**
     * Seals and floods a `CTL_SESSION_RESET` to [peerId], with no heuristic in front of it. Split out of
     * [maybeRequestReset] so the debug bridge can drive it directly: every gate below returns silently, so
     * a wedged pair in the field is otherwise indistinguishable from one whose heuristic simply has not
     * fired yet. Returns why it declined, or null on success.
     *
     * The gates are the peer material an X3DH initiation needs, and any of them can be the real reason a
     * stuck session never recovers — a peer we hold no prekey for can never be re-established from this
     * side at all, however many undecryptable frames it sends us. Past them the ratchet may still decline,
     * or seal the reset under the session we hold rather than a new root: it never sends a reset the peer
     * would refuse ([RatchetSessions.sealResetDm], ADR 2026-09.qerd), which is why it is told the [cause].
     */
    suspend fun sendSessionReset(
        peerId: String,
        me: String,
        now: Long,
        cause: RatchetSessions.ResetCause = RatchetSessions.ResetCause.ON_DEMAND,
        // Where the sealed reset goes instead of the flood: a restore's link-owed reset (ADR 2026-11.xp6d), which the key
        // engine signs `relay = false` and sends over one link. Null floods it, as every other reset.
        deliver: (suspend (RelayEnvelope) -> Unit)? = null,
    ): String? = (sendSessionResetTyped(peerId, me, now, cause, deliver) as? ResetSend.Declined)?.reason

    /**
     * What [sendSessionResetTyped] did: sent, or declined with why and of which [kind] — the typed answer a caller holding a
     * reset needs (the pqxdh contract §8, revision 38: `MeshManager`'s restore hold keeps a reset declined for a reason
     * that will clear, and ends one declined because a reset already went).
     */
    sealed interface ResetSend {
        data object Sent : ResetSend

        class Declined(
            val reason: String,
            val kind: Kind,
        ) : ResetSend

        enum class Kind {
            /** Nothing a retry is owed for: no peer row, no ratchet bit, no key, or the ratchet's other declines. */
            OTHER,

            /** Our own reset is still inside its floor ([RatchetSessions.DeclineKind.FLOORED]): it clears by itself. */
            FLOORED,

            /** No usable prekey pinned: a later profile brings one. */
            NO_PREKEY,

            /** A reset already went since the restore ([RatchetSessions.DeclineKind.ALREADY_WENT]). */
            ALREADY_WENT,
        }
    }

    /** [sendSessionReset] with a typed answer ([ResetSend]); see there. A failed send throws, as before. */
    suspend fun sendSessionResetTyped(
        peerId: String,
        me: String,
        now: Long,
        cause: RatchetSessions.ResetCause = RatchetSessions.ResetCause.ON_DEMAND,
        deliver: (suspend (RelayEnvelope) -> Unit)? = null,
    ): ResetSend {
        val other = ResetSend.Kind.OTHER
        val noPrekey = ResetSend.Kind.NO_PREKEY
        val peer = peers.find(peerId) ?: return ResetSend.Declined("no peer row", other)
        if (!peer.carries(Protocol.CAP_RATCHET)) return ResetSend.Declined("peer is not ratchet-capable", other)
        val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) } ?: return ResetSend.Declined("no pinned pubKey", other)
        val prekeyId = peer.prekeyId ?: return ResetSend.Declined("no pinned prekey id", noPrekey)
        val prekeyPub =
            peer.prekeyPub?.let { runCatching { b64d(it) }.getOrNull() } ?: return ResetSend.Declined("no pinned prekey pub", noPrekey)
        val id = FrameId.new()
        val aad = MessageCrypto.header(id, me, now, peerId)
        val plaintext = MessageContent(body = "", ctl = MessageContent.CTL_SESSION_RESET).encode()
        val sealed =
            when (
                val seal =
                    ratchet.sealResetDm(
                        peerId = peerId,
                        peerIkPub = bundle.dhPublicKey(),
                        peerSpk = RatchetEngine.PeerPrekey(id = prekeyId, pub = prekeyPub),
                        plaintext = plaintext,
                        aad = aad,
                        now = now,
                        cause = cause,
                        pqCapable = peer.carries(Protocol.CAP_PQ),
                    )
            ) {
                is RatchetSessions.ResetSeal.Sealed -> {
                    seal
                }

                is RatchetSessions.ResetSeal.Declined -> {
                    return ResetSend.Declined(seal.reason, seal.kind.asSendKind())
                }

                RatchetSessions.ResetSeal.NoPrekey -> {
                    return ResetSend.Declined("sealResetDm refused (unusable prekey)", noPrekey)
                }
            }
        if (sealed.reRooted) {
            Log.w(TAG, "requesting ratchet session reset with $peerId")
        } else {
            Log.w(TAG, "requesting ratchet session reset with $peerId under the session we hold")
        }
        val frame =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = now,
                recipientId = peerId,
                payload = WireCodec.encodePayload(ChatContent(enc = sealed.envelope)),
            )
        if (deliver != null) deliver(frame) else originate(frame)
        return ResetSend.Sent
    }

    /** The [ResetSend.Kind] of a ratchet decline of this kind. */
    private fun RatchetSessions.DeclineKind.asSendKind(): ResetSend.Kind =
        when (this) {
            RatchetSessions.DeclineKind.FLOORED -> ResetSend.Kind.FLOORED
            RatchetSessions.DeclineKind.ALREADY_WENT -> ResetSend.Kind.ALREADY_WENT
            RatchetSessions.DeclineKind.OTHER -> ResetSend.Kind.OTHER
        }

    /** Whether this stored profile carries the capability [bit] (an absent set carries none). */
    private fun PeerEntity.carries(bit: Long): Boolean = (capabilities ?: 0L) and bit != 0L

    /**
     * Unwraps + decrypts an [enc] envelope, gating the crypto-scheme and content-schema versions.
     * Returns null (drop) on an unsupported version or decryption failure. Authentication already
     * happened in [verifyInbound] (the frame signature covers the whole envelope), so this only needs
     * our own hybrid private key.
     */
    private fun decrypt(
        env: RelayEnvelope,
        enc: EncEnvelope,
        me: String,
    ): MessageContent? {
        if (enc.v > EncEnvelope.MAX_SUPPORTED_VERSION) {
            metrics.onDropped(DropReason.UNKNOWN_ENVELOPE_VERSION)
            Log.w(TAG, "drop encrypted chat ${env.id}: unsupported envelope v=${enc.v}")
            return null
        }
        val thread = env.group?.id ?: env.recipientId.orEmpty()
        val header = MessageCrypto.header(env.id, env.senderId, env.sentAt, thread)
        val content = messageCrypto.open(enc, header, me)
        if (content == null) {
            metrics.onDropped(DropReason.DECRYPT_FAILED)
            return null
        }
        if (!content.isSupported()) {
            metrics.onDropped(DropReason.UNKNOWN_CONTENT_VERSION)
            Log.w(TAG, "drop chat ${env.id}: unsupported content v=${content.v}")
            return null
        }
        return content
    }

    /**
     * Whether we should carry a relayed frame for store-and-forward (the [ForwardSync] authenticate hook for
     * ORIGIN_RELAY). The frame signature must verify byte-exact over the received signed bytes against the
     * key that derives to its senderId (via [verifierBundle], so a profile authenticates on its in-band key
     * and every other type on the sender's pinned key) — a node never stores unauthenticated junk, only
     * frames an identified sender actually authored. A DM/group *chat* frame is carried only in its encrypted
     * form (a carrier holds it without reading); the broadcast room and the cleartext metadata frames
     * (reaction/receipt/group-update/group-leave/profile) carry no enc envelope and are held on their
     * signature alone. Without carrying these, only a frame's author would hold it (via ORIGIN_SELF), so
     * custody / cue-plane anti-entropy would never converge between peers. Our own sends bypass this check.
     *
     * The block list is deliberately **not** consulted here (ADR 010, ADR 2026-09.bts9, work item #45): the
     * content digest is folded over what this gate admits, so anything it refuses on a per-node input diverges
     * this node's live set from every peer's for as long as that input holds — a blocker would be re-served
     * the blocked sender's frames every exchange and refuse them every time. A blocked sender's frames are
     * carried and relayed like anyone else's and dropped on the *delivery* path ([handleChat]), which is the
     * only place blocking is read; the per-sender custody quota bounds what they can cost.
     */
    suspend fun canCarry(
        wire: WireEnvelope,
        env: RelayEnvelope,
    ): Boolean {
        if (env.type == FrameType.CHAT) {
            // Uncounted: the carry gate runs before the signature is checked, and the delivery path counts the frame.
            val content = WireCodec.decodeChecked<ChatContent>(env.payload) ?: return false
            val isBroadcast = env.recipientId == null && env.group == null
            if (!isBroadcast && content.enc == null) return false // DM/group must be carried encrypted
        }
        val bundle = verifierBundle(env, countDecode = false)
        if (bundle == null || NodeId.fromPublicKeyBundle(bundle.encoded) != env.senderId) {
            metrics.onDropped(DropReason.CARRY_REFUSED)
            return false
        }
        if (!MessageCrypto.verify(bundle, wire.sig, wire.signed)) {
            metrics.onDropped(DropReason.CARRY_REFUSED)
            return false
        }
        return true
    }

    /**
     * Custody the image blob a just-carried chat frame references (the [ForwardSync] onCarried hook), so a late
     * joiner can pull it from us long after the sender left. Eager-pulls the content-addressed blob into the
     * encrypted store, where the forward_store reference (see [BlobDao.orphanHashes]) keeps it durable for the
     * frame's carried lifetime — upgrading today's transient relay-cache into real custody. A pull-time byte
     * budget ([CARRIER_BLOB_BUDGET_BYTES]) bounds this altruistic footprint: over budget we skip the pull (the
     * frame stays carried, only the image is absent) and the [resumePendingFetches]/neighbor-join retry backfills
     * as older custody frames expire. The carrier holds ciphertext it can't decrypt or screen (a fresh key never
     * arrives for it, so [describeHeldAttachment] is a no-op); the addressed recipient screens on decrypt.
     * A no-op for our own sends and delivered messages — [blobStore] already holds the blob. A room post (or a
     * key-less forward) of a picture we hold sealed from a conversation with its author is copied from our own store
     * instead, exactly as [deliverChat] would (ADR 2026-10.mptm) — a carried room frame can be custodied before it
     * is delivered here. A DM whose recipient is linked to us waits ([CarrierPullPolicy], ADR 2026-10.g24x), and so
     * does a group's picture whose author is: the recipient or the members are fetching it from the author now, and
     * our copy would only split the author's feed; the database re-arm pulls it later.
     *
     * A frame addressed to us — our DM, a group we are in — is custodied before it is opened, so its attachment's
     * declared size is still sealed: while the user has a Bluetooth download limit it is left to [deliverChat], right
     * behind, which wants it by the real verdict ([carriedFastOnly], ADR 2026-10.js2p). A room post is every node's and
     * declares its size in the clear (ADR 2026-10.hmfe), so it is judged here as its row will be: this runs ahead of
     * [deliverChat], and a plain want here would ask a Bluetooth holder for a large room video before the delivery's
     * fast-only want could hold it (an outstanding ask is left to run). A carrier's pull of somebody else's DM or group
     * frame is not the user's download, and is never held to the limit.
     */
    suspend fun onCarriedFrame(
        env: RelayEnvelope,
        // The neighbour the frame came from: the first ask ranks it after the author and the fast plane (ADR 2026-10.f7gg).
        via: String? = null,
    ) {
        if (env.type != FrameType.CHAT) return
        val content = WireCodec.decodeChecked<ChatContent>(env.payload) ?: return
        val hash = content.attachmentHash ?: return
        // A room post's attachment the room does not take is dropped from its row (RoomAttachments), so no row will
        // ever want it; carrying it would spend the carrier budget on bytes no Knit draws.
        if (RoomAttachments.refuses(env, content)) return
        if (blobStore.has(hash)) return
        if (copyFromOwnStore(hash, env.senderId)) return
        val me = identity.nodeId()
        if (carrierBytes(me) >= carrierBlobBudgetBytes) {
            metrics.onCarrierPullOverBudget()
            return
        }
        // The radio set (ADR 2026-10.a5yj): a recipient only a contact's direct link reaches cannot fetch a carrier's
        // copy over it, which carries an attachment addressed to both ends alone, so it holds no pull back.
        val linked = transport.neighbors.value.mapNotNullTo(HashSet()) { n -> n.nodeId.takeIf(transport::radioLinked) }
        val member = env.group?.members?.contains(me) == true
        val carried =
            CarriedAttachment(
                hash,
                env.recipientId,
                clock(),
                env.senderId,
                env.group?.id,
                member,
                roster = env.group?.members?.toSet(),
                departed = env.group?.departed?.toSet(),
            )
        val request = carriedRequest(hash, carried, me)
        if (request == CarriedRequest.Held) return
        if (CarrierPullPolicy.defers(listOf(carried), linked, clock())) {
            metrics.onCarrierPullDeferred()
            return
        }
        // A request group's frame naming a third party is carried for them (#282's B3): a carrier's pull, never the user's
        // download, so never left to a delivery that holds our own row of it. The re-arm's fast-only hold reads the same
        // rule (`MeshManager.unopenedForUs`, #291), so it never re-holds this pull.
        val fastOnly =
            !RequestHold.carriedForOthers(carried, me, acceptance(me)) && (carriedFastOnly(env, content, hash, member) ?: return)
        // A request's frame to us that another row fetches (#321): asked of that row's sender and pulled through by that
        // row's window, never the stranger's who sent this frame, as the delivery right behind will judge it. Nor is the
        // stranger the hop it came from, when they handed it over themselves.
        if (request is CarriedRequest.Released) {
            val hop = via.takeUnless { it == env.senderId }
            blobExchange.want(hash, author = request.author, via = hop, fastOnly = fastOnly, until = request.until)
            return
        }
        // A DM's carrier pulls it through for its custody window and no longer: frame-global, the same on every node (#195).
        val until = env.recipientId?.let { clampFuture(env.sentAt) + ForwardRepository.DEFAULT_TTL_MS }
        blobExchange.want(hash, author = env.senderId, via = via, fastOnly = fastOnly, until = until)
    }

    /**
     * Whether [onCarriedFrame] leaves the attachment [hash] of a custodied [frame] addressed to us alone — our DM, or a
     * group naming nobody but us and its sender — because its conversation is a message request not accepted yet (#282,
     * [RequestHold]), the frame's own sender counted as one of a group's senders. We count as a member by the frame's
     * roster, its departed list or our group row, so a stranger cannot skip the hold by leaving us out of `members`. A row
     * naming the hash that would fetch it (ours, tapped, an accepted conversation's) still does, and then that row says
     * who is asked first and until when ([CarriedRequest.Released], #321), never the request's own frame. A frame we
     * carry for somebody else — a third party's DM, a group naming a third party — or our own, is never held here: it
     * goes by the carrier rules, under the carrier budget ([carrierBytes]).
     */
    private suspend fun carriedRequest(
        hash: String,
        frame: CarriedAttachment,
        me: String,
    ): CarriedRequest {
        val group = frame.groupId
        val ours = frame.member || (group != null && groups.find(group)?.left == false)
        val conversation = RequestHold.conversationOf(frame.copy(member = ours), me) ?: return CarriedRequest.No
        val acceptance = acceptance(me)
        if (acceptance.isAccepted(conversation, frame.senderId)) return CarriedRequest.No
        val rows = messages.attachmentFetchRows(hash, me)
        val accepted = acceptance.acceptedAmong(rows.map { it.conversationId })
        val judging = RequestHold.judging(rows, accepted::contains)
        if (judging.isEmpty()) {
            noteRequestHeld(hash, frame.senderId)
            return CarriedRequest.Held
        }
        val author = RequestHold.askedFirst(rows, accepted::contains, settings.blockedNodeIds.first())
        return CarriedRequest.Released(author, PullThroughGate.until(judging))
    }

    /** [carriedRequest]'s verdict on a custodied frame's attachment. */
    private sealed interface CarriedRequest {
        /** Not a message request's frame to us alone: wanted by the carrier rules, of the frame's own sender. */
        data object No : CarriedRequest

        /** A request's frame to us that no row fetches: not wanted until the request is accepted (#282). */
        data object Held : CarriedRequest

        /**
         * A request's frame to us whose attachment another row fetches: wanted of that row's sender ([author], null when
         * only a blocked sender's row fetches it) and by that row's deadline ([until]), never the frame's own (#321).
         */
        data class Released(
            val author: String?,
            val until: Long?,
        ) : CarriedRequest
    }

    /**
     * The bytes held for others, against the carrier budget (ADR 2026-11.qu98): the blobs only carried frames name, and
     * those only a message request's rows name — a stranger's request is not ours until it is accepted, so its bytes
     * cannot sit outside the budget behind a row of its own (#282's B1).
     */
    private suspend fun carrierBytes(me: String): Long {
        val acceptance = acceptance(me)
        val requests = messages.distinctConversations().filterNot { acceptance.isAccepted(it) }
        return blobs.carrierOnlyBlobBytes() + blobs.requestOnlyBlobs(requests, me).sumOf { it.size }
    }

    /** Counts and logs a fetch left to the acceptance of its message request (#282). */
    private fun noteRequestHeld(
        hash: String,
        sender: String?,
    ) {
        metrics.onRequestHeld()
        Log.i(TAG, "blob request-hold ${hash.take(ID_CHARS)}… from ${sender?.take(ID_CHARS)}: not accepted yet")
    }

    /**
     * How [deliverChat] fetches its attachment [hash] (ADR 2026-10.js2p): whether the new row comes in tapped, and whether
     * the want is fast-only. A row that is not gated itself — no declared size, under the limit, no limit, our own —
     * fetches the attachment for every row naming it, so it is plain with no read at all: the room post and the ordinary
     * photo pay nothing. Only a gated row reads the rows naming the hash, once (by index): it comes in tapped when the user
     * already tapped the hash — it would show the card again otherwise — and it is fast-only when every row, this one
     * included, is gated ([BluetoothFetchGate.fastOnly]); one free row fetches it for all.
     *
     * A DM's row reads the rows too, for the deadline its want pulls it through by (`PullThroughGate.until`, #195): a DM
     * delivered past its custody window must not ask anyone to pull it, from its first step. A group's or a room's row has
     * none, so it still pays nothing.
     *
     * A row in a conversation not accepted yet (a stranger's message request, #282) fetches nothing by itself, so it reads
     * the rows too: the attachment is held ([RequestHold]) unless another row naming it would fetch it — ours, tapped, or
     * an accepted conversation's — and then those rows alone say who is asked first, until when it is pulled through, and
     * whether it is fast-only. One [AcceptanceSnapshot] judges the conversations; the new row's sender counts as one of
     * its group's senders, as the notify gate's read after the persist counts it.
     *
     * A commons row is fetched by the room's own pass, never the radios (spec §7.4), so there is no rule to judge it by.
     */
    @Suppress("LongParameterList") // the delivery's facts, threaded once from deliverChat
    private suspend fun deliveredFetch(
        hash: String?,
        declaredSize: Long?,
        isNew: Boolean,
        env: RelayEnvelope,
        me: String,
        conversationId: String,
    ): DeliveredFetch {
        if (hash == null || Conversations.kindFor(conversationId) == ConversationKind.COMMONS) return DeliveredFetch.PLAIN
        val acceptance = acceptance(me)
        val limit = settings.bluetoothDownloadLimitBytes.first()
        val senderId = env.senderId
        val own = senderId == me
        val gated = BluetoothFetchGate.fastOnly(declaredSize, limit, approved = false, own = own)
        val accepted = acceptance.isAccepted(conversationId, senderId)
        val releases = own || accepted
        if (!gated && env.recipientId == null && releases) return DeliveredFetch.PLAIN
        val stored = messages.attachmentFetchRows(hash, me)
        val tapped = stored.any { it.approved }
        val rows = if (isNew) stored + newRow(hash, env, declaredSize, tapped, own, conversationId) else stored
        return foldFetch(rows, conversationId, accepted, own, gated && isNew && tapped, gated, limit, acceptance)
    }

    /**
     * [deliveredFetch]'s fold over the [rows] naming the hash, the new one included, once they are read: judged by the
     * rows that would fetch it alone ([RequestHold.releasing]) — the pull-through deadline and the fast-only verdict under
     * the user's [limit] — so a held request's row naming the same hash moves neither. A row of a message request not
     * accepted yet (#282) fetches nothing by itself: held unless another row releases it, and then asked first of that
     * row's sender. Our own row, or one in an [accepted] [conversationId], is asked of its frame's sender as before.
     * The deadline and that sender come from [RequestHold.judging] and [RequestHold.askedFirst] (#321): a tapped request's
     * row releases the fetch and decides neither while a row of ours or a contact's does, and a blocked sender is never
     * the one asked.
     */
    @Suppress("LongParameterList") // the delivery's verdicts, threaded once from deliveredFetch
    private suspend fun foldFetch(
        rows: List<AttachmentFetchRow>,
        conversationId: String,
        accepted: Boolean,
        own: Boolean,
        inheritsTap: Boolean,
        gated: Boolean,
        limit: Long?,
        acceptance: AcceptanceSnapshot,
    ): DeliveredFetch {
        val acceptedIds = acceptance.acceptedAmong(rows.map { it.conversationId } - conversationId)
        val accepts = { id: String -> id in acceptedIds || (accepted && id == conversationId) }
        val releasing = RequestHold.releasing(rows, accepts)
        // The deadline, and who is asked first below, by the rows of ours or of an accepted conversation, and by the tapped
        // ones only with none of those (#321): a tap approves a held request's row too, and it still moves neither.
        val judging = RequestHold.judging(releasing, accepts)
        if (own || accepted) {
            // Our own row, or an accepted one, is among them; with it unstored as well (a re-serve of a deleted row), all.
            val judged = releasing.ifEmpty { rows }
            return DeliveredFetch(
                inheritsTap = inheritsTap,
                fastOnly = gated && BluetoothFetchGate.fastOnly(judged, limit),
                until = PullThroughGate.until(judging.ifEmpty { judged }),
            )
        }
        if (releasing.isEmpty()) return DeliveredFetch.HELD
        return DeliveredFetch(
            inheritsTap = inheritsTap,
            fastOnly = BluetoothFetchGate.fastOnly(releasing, limit),
            until = PullThroughGate.until(judging),
            author = RequestHold.askedFirst(releasing, accepts, settings.blockedNodeIds.first()),
            asksSender = false,
        )
    }

    /** The fetch row [env] will store for its attachment [hash] in [conversationId], before it is stored: what the gates fold. */
    @Suppress("LongParameterList") // the row's columns, one each
    private fun newRow(
        hash: String,
        env: RelayEnvelope,
        declaredSize: Long?,
        approved: Boolean,
        own: Boolean,
        conversationId: String,
    ) = AttachmentFetchRow(
        hash,
        env.senderId,
        declaredSize,
        approved,
        own,
        sentAt = clampFuture(env.sentAt),
        dm = env.recipientId != null,
        conversationId = conversationId,
    )

    /**
     * Starts pulling a delivered row's [hash] unless we already hold it (the UI observes the blobs table and flips the
     * attachment from "loading" to shown once the bytes land, and onObtained describes it). If we already hold it
     * (carried while its frame was parked for a key, fetched off a spool first, or a forward of a file we have), no
     * onObtained is coming, so the row is described here, now that it and the key are in hand — the same hooks through
     * the same helper, so neither order can miss one (#132). Off the [radio] (a commons attachment, which the room's
     * relay alone brings, ADR 2026-10.xhfr) nothing is asked of a neighbour, and nothing is asked for a message
     * request's attachment no other row fetches ([DeliveredFetch.held], #282): bytes already here are still described,
     * and a copy of our own is still made, since neither fetches anything.
     */
    @Suppress("LongParameterList") // the delivery's attachment facts, threaded once from deliverChat
    private suspend fun pullOrDescribe(
        hash: String,
        key: String?,
        mime: String?,
        env: RelayEnvelope,
        via: String?,
        fetch: DeliveredFetch,
        radio: Boolean,
    ) {
        when {
            blobStore.has(hash) -> {
                describeHeldAttachment(hash, key, mime)
            }

            // A key-less copy of a plaintext we hold sealed, made from our own store (ADR 2026-10.mptm): nothing to fetch.
            key == null && copyFromOwnStore(hash, env.senderId) -> {}

            fetch.held -> {
                noteRequestHeld(hash, env.senderId)
            }

            radio -> {
                // The author of a row that fetches it: this frame's sender, unless its own row is held and another fetches
                // it — then that row's sender, or nobody when only a blocked sender's row does (#321).
                val author = if (fetch.asksSender) env.senderId else fetch.author
                // A held row's sender is not the hop to rank either, when the frame came straight from them.
                val hop = if (fetch.asksSender) via else via.takeUnless { it == env.senderId }
                // The delivery read every row naming the hash, or its own is no DM's: its deadline, none included, is known.
                blobExchange.want(hash, author = author, via = hop, fastOnly = fetch.fastOnly, until = fetch.until, untilKnown = true)
                // Arm the fast plane toward the author — the guaranteed holder — so the pull can ride a NAN
                // NDP instead of crawling over BLE (the serve side arms its own half in the composite; only
                // the larger nodeId of a pair ever initiates, so an inert mark here is harmless). Freshness/
                // cooldown gating lives in the transport; a multi-hop author simply isn't fresh and no-ops.
                author?.let(transport::expectBulkTransfer)
            }
        }
    }

    /**
     * [deliveredFetch]'s verdict: whether the new row comes in tapped, whether its want is fast-only, and whether there is
     * one at all ([held]).
     */
    private class DeliveredFetch(
        val inheritsTap: Boolean,
        val fastOnly: Boolean,
        // The deadline the want pulls it through by: a DM's custody window, null for anything else (#195).
        val until: Long? = null,
        // The holder asked first when the new row is a held request's and another row fetches it (#282): that row's sender
        // ([RequestHold.askedFirst]), null when only a blocked sender's row does. Read only while [asksSender] is false.
        val author: String? = null,
        // Whether the frame's own sender is asked first: its row is ours or an accepted conversation's, so it fetches it.
        val asksSender: Boolean = true,
        // No row naming it fetches it: a message request's attachment waits for its acceptance (#282, [RequestHold]).
        val held: Boolean = false,
    ) {
        companion object {
            val PLAIN = DeliveredFetch(inheritsTap = false, fastOnly = false)
            val HELD = DeliveredFetch(inheritsTap = false, fastOnly = false, held = true)
        }
    }

    /**
     * How [onCarriedFrame] wants [env]'s attachment [hash] (ADR 2026-10.js2p): plain unless the frame is addressed to us
     * ([member] of its group, or its DM's recipient) or is a room post, and a limit is set. A room post's own declared
     * size ([content], cleartext, ADR 2026-10.hmfe) is folded with the rows naming the hash, exactly as [deliveredFetch]
     * will fold its row: no read when the post is not gated itself. For a DM or a group frame the rows naming it judge
     * it, as the database re-arm does — a re-served DM we already stored, which no delivery follows — and with none it is
     * not wanted here at all (null): its size is sealed inside, and [deliverChat], right behind, wants it by its verdict.
     * One that never opens is the tick's (`MeshManager.rewantMissingBlobs`, fast-only); a want here would only query the
     * Wi-Fi Aware neighbours once more per incoming picture.
     */
    private suspend fun carriedFastOnly(
        env: RelayEnvelope,
        content: ChatContent,
        hash: String,
        member: Boolean,
    ): Boolean? {
        val me = identity.nodeId()
        val room = env.recipientId == null && env.group == null && content.enc == null
        if (!room && env.recipientId != me && !member) return false
        val limit = settings.bluetoothDownloadLimitBytes.first() ?: return false
        if (room) {
            val declared = content.attachmentSize?.takeIf { it > 0 }
            val own = env.senderId == me
            if (!BluetoothFetchGate.fastOnly(declared, limit, approved = false, own = own)) return false
            val stored = messages.attachmentFetchRows(hash, me)
            val post = newRow(hash, env, declared, approved = stored.any { it.approved }, own = own, conversationId = Conversations.NEARBY)
            return BluetoothFetchGate.fastOnly(stored + post, limit)
        }
        val rows = messages.attachmentFetchRows(hash, me).takeIf { it.isNotEmpty() } ?: return null
        return BluetoothFetchGate.fastOnly(rows, limit)
    }

    /**
     * Handles a standalone group-metadata update (e.g. a rename): reconciles the stored group, with no
     * message to persist or ack. A member who didn't yet know the group creates it from the roster.
     */
    private suspend fun handleGroupUpdate(env: RelayEnvelope) {
        val group = env.group ?: return
        reconcileGroup(group, env.senderId, clampFuture(env.sentAt), identity.nodeId())
    }

    /**
     * Handles a member's departure. [verifyInbound] has already proven the frame is signed by the key
     * that derives to the [RelayEnvelope.senderId], so the leaver is authenticated and can only remove
     * itself. [GroupRepository.recordDeparture] shrinks the roster (the count drops reactively), records
     * the tombstone, and inserts the status notice — atomically, and as a no-op (returns false) for a
     * blocked sender's frame, a replay, a non-member, or a group we've left. We additionally skip a
     * blocked sender up front so neither the notice nor the roster change is applied for them.
     */
    private suspend fun handleGroupLeave(env: RelayEnvelope) {
        if (env.senderId in settings.blockedNodeIds.first()) return
        val groupId = decodeCounted<GroupLeaveContent>(env.payload)?.groupId ?: return
        // The leave clock is what the member's own rejoin must beat ([rejoinBy]); bounded, or a far-future
        // leave locks them out of their own group for good.
        groups.recordDeparture(groupId, env.senderId, clampFuture(env.sentAt))
    }

    /**
     * Brings the locally-stored group in line with a self-describing [group] roster carried on a frame
     * from [senderId] (stamped [sentAt] — the frame's clock already bounded by [clampFuture] at both call
     * sites, since it becomes the name, creation, rename-notice and rejoin clocks below and none of those
     * may hold a sender's far-future number). Returns true when the group is active for us (so a chat frame
     * should be delivered), false when the frame must be ignored: blocked sender, a group we've left
     * (never re-upserted, so a frame can't resurrect it), a roster [vetRoster] refuses, or a *new* group
     * whose creator we've blocked (covers the proxy case where a non-blocked member relays the first
     * frame carrying a blocked createdBy). The name is last-writer-wins on [sentAt] so concurrent renames
     * across the mesh converge.
     *
     * The roster itself is **pinned, never overwritten**: a frame can only establish a group whose id
     * verifiably derives from its founding roster ([vetRoster]'s Adopt), and thereafter membership only
     * shrinks, via signed `groupleave` frames ([GroupRepository.recordDeparture]) — with one mirror-image
     * exception, a founding member who left re-adding *themselves* by their own signed frame
     * ([rejoinBy]) — group key state (docs/GROUP_FORWARD_SECRECY.md) distributes epoch seeds to exactly
     * this roster, so its integrity is a security input, not presentation.
     *
     * The name and the photo follow the sender's **standing** on that roster (ADR 2026-11.zpdc, #363): a sender
     * who is not among the members this frame leaves us with — in our tombstones, and not rejoined by this frame —
     * changes neither, and the frame is reconciled as if it carried no name and no photo. Everything else about it
     * is unchanged: it is still accepted, and its chat, reaction or seed is handled as before. It runs here, the
     * one door every roster passes (a `groupupdate`, a chat frame, a seed's roster), so no entry path skips it.
     */
    private suspend fun reconcileGroup(
        group: GroupInfo,
        senderId: String,
        sentAt: Long,
        me: String,
        replayExcept: String? = null,
    ): Boolean {
        // DataStore read hoisted out of the transaction: it can't enroll in a Room transaction, and holding the
        // exclusive DB lock across a DataStore suspend would stall every other writer.
        val blocked = settings.blockedNodeIds.first()
        val filtering = settings.contentFilteringEnabled.first()
        // find → refuse-check → upsert run in one transaction, re-reading `existing` inside, so the left-tombstone
        // check and the upsert can't tear apart from a concurrent transactional GroupRepository.leave()/
        // delete(): otherwise a find that read left=false just before leave() commits would blind-upsert left=false
        // and resurrect the group. Returns the PhotoDecision on adoption (its bytes may still need pulling) with
        // the tombstones the row now holds, or null when the frame is refused.
        val reconciled =
            // Explicit type argument: withWriteTransaction's block is a TransactionScope<R> receiver, and R is
            // invariant, so inference latches onto the first `return@` (null) instead of unifying with the
            // Reconciled returned at the end.
            db.withWriteTransaction<Reconciled?> {
                val existing = groups.find(group.id)
                if (groupFrameRefused(group, senderId, existing, blocked)) return@withWriteTransaction null
                val rejoining = existing != null && rejoinBy(group, senderId, existing, sentAt)
                val roster = acceptedRoster(group, senderId, existing, me, rejoining) ?: return@withWriteTransaction null
                // Whether the sender is a member on the roster this frame leaves us with: no row (a first sight has
                // heard no leave), not in our tombstones, or rejoined by this very frame. A sender who is not changes
                // neither the name nor the photo: the frame is read as if it carried neither (#363).
                val senderCurrent = senderId in roster

                // The name is shared only when explicitly set; an unnamed (blank/null) frame never clears a name
                // someone else set. Adopt an incoming name only if it's newer (last-writer-wins on sentAt).
                val incomingName =
                    group.name
                        ?.takeIf { senderCurrent && it.isNotBlank() }
                        ?.clampToUtf16(TextLimits.GROUP_NAME)
                val keepName = existing?.name.orEmpty()
                val keepClock = existing?.nameUpdatedAt ?: 0L
                val takeIncoming = incomingName != null && sentAt >= keepClock
                val decision = groupPhotoDecision(existing, group, filtering, senderCurrent)
                val createdAt = existing?.createdAt ?: sentAt
                val (_, departed) = storedRoster(existing, senderId, rejoining)
                groups.upsert(
                    GroupEntity(
                        groupId = group.id,
                        name = if (takeIncoming) incomingName else keepName,
                        members = GroupMembersStore.encode(roster),
                        createdBy = group.createdBy,
                        createdAt = createdAt,
                        nameUpdatedAt = if (takeIncoming) sentAt else keepClock,
                        left = false,
                        // The tombstones are ours alone (never the frame's `departed`, see vetRoster); the one
                        // way out of them is the member's own signed rejoin, already lifted in `departed`.
                        departed = GroupMembersStore.encode(departed),
                        photoHash = decision.hash,
                        photoUpdatedAt = decision.clock,
                        photoShownHash = decision.shown,
                    ),
                )
                groupNotices(group, senderId, me, sentAt, existing, incomingName, keepName, takeIncoming, decision, createdAt)
                val seedRejoiner = rejoining && recordRejoinFloored(group.id, senderId, sentAt)
                Reconciled(decision, departed.toSet(), firstSight = existing == null, seedRejoiner = seedRejoiner, rejoined = rejoining)
            } ?: return false
        val (photo, departed, firstSight) = reconciled
        // A decided photo whose bytes we don't hold yet: pull it hop-by-hop (after the upsert stored it, so
        // settleArrivedGroupPhoto finds the row waiting on it). Outside the transaction — a network-bound blob
        // fetch, and the reclaims below are their own transactions.
        settleGroupPhotoBlobs(photo, group.id, senderId, me)
        // The row exists now: any seed that arrived ahead of it can be adopted. Cheap when nothing is parked
        // (the usual case), and it must run before a chat frame's own decrypt so the first message of a new
        // group opens on its first pass rather than on the custody replay.
        replayHeldGroupKeys(group.id, departed)
        // The park is in memory: a seed that arrived, was parked, and was lost to a process death before this
        // row existed is still in our custody store unless custody refused it dead on arrival (a spool's 24-48 h
        // band; that one rests on the spool's re-pull and the sender's outbox), and nothing else will hand it to
        // us again (see MeshManager.replayCustodiedSeedDms). First sight only — the park can only have held a seed for a
        // group we did not hold — so a group's ordinary frames never pay for it. [replayExcept] is the seed
        // whose own roster this sight came from (pinRosterFromSeed): custodied already, still mid-flight.
        if (firstSight) replaySeedCustody(group.id, replayExcept)
        seedRejoiner(group.id, senderId, owed = reconciled.seedRejoiner)
        if (reconciled.rejoined) onGroupRejoin(group.id, senderId, reconciled.seedRejoiner)
        return true
    }

    /**
     * Records [memberId]'s rejoin of [groupId] at [rejoinedAt] inside [reconcileGroup]'s transaction, rekeying when the
     * per-(group, member) floor allows ([rejoinRekeyDue]); true when the floor held the rekey back, and the rejoiner is
     * owed our current seed once the transaction commits ([seedRejoiner]).
     */
    private suspend fun recordRejoinFloored(
        groupId: String,
        memberId: String,
        rejoinedAt: Long,
    ): Boolean {
        val rekey = rejoinRekeyDue(groupId, memberId)
        groups.recordRejoin(groupId, memberId, rejoinedAt, rekey = rekey)
        return !rekey
    }

    /**
     * When [owed] — after a rejoin inside the rekey floor has committed: our send chain is where it was, and the rejoiner's own leave
     * dropped every chain it held, so nothing it is sent opens, and nothing else sends it the epoch (a group beacon it
     * cannot open asks for no key, and our outbox row for it went with its departure). The flush re-sends our current
     * seed, unforced and bounded by the root-keyed seed floor (the crypto review of 2026-11-26). With our chain retired by
     * the departure and nothing minted since there is no seed to send: the next seal mints, and that seed goes to the
     * roster this rejoin restored, if one comes. In a group walkie call past its rekey budget none does (the call's HERE is
     * one cached seal, under the epoch the departure retired), so the call hands the rejoiner its HERE pairwise instead
     * ([onGroupRejoin], ADR 2026-11.ry36's amendment of 2026-11-27).
     */
    private suspend fun seedRejoiner(
        groupId: String,
        memberId: String,
        owed: Boolean,
    ) {
        if (!owed) return
        Log.i(TAG, "rejoin of $memberId to group $groupId inside the rekey floor: sending our current seed")
        flushGroupKeys(memberId, false)
    }

    /**
     * What [reconcileGroup]'s transaction hands its post-commit half: the photo verdict, the row's tombstones,
     * and whether the row was created just now.
     */
    private data class Reconciled(
        val photo: PhotoDecision,
        val departed: Set<String>,
        val firstSight: Boolean,
        // The sender rejoined inside the rejoin-rekey floor: our current seed goes to them once this commits.
        val seedRejoiner: Boolean = false,
        // The sender rejoined by this frame, rekeyed or floored: the group walkie's pairwise cue ([onGroupRejoin]).
        val rejoined: Boolean = false,
    )

    /**
     * Writes the status notices a reconciled group frame earns, inside [reconcileGroup]'s transaction so
     * a notice can never survive a roster change that didn't commit (and vice versa) — the rule
     * [GroupRepository.recordDeparture] already follows for departures.
     *
     * The distinction that matters throughout is **adopted** versus **changed**. `GroupInfo` is
     * self-describing and rides on every chat frame, so the name and photo we already hold are
     * re-asserted constantly; [takeIncoming] and [PhotoDecision] answer "does this frame win the
     * last-writer-wins race", which is true for a frame that merely repeats what we have. Only a value
     * that actually differs is an event a reader should see.
     *
     * First sight ([existing] null) is the other half of that: a group arriving with a name and a photo
     * has not been renamed or re-photographed, it has been *created*, and it gets exactly one line
     * saying so. That is also the only join-shaped notice there is — a group's id is the hash of its
     * founding roster and membership only ever shrinks, so nobody ever joins one.
     *
     * That line's subject is the one notice subject a frame gets to *claim*: [GroupInfo.createdBy] is the
     * sender's word, and our node id is on every advert. A notice keeps its subject as its sender, and
     * [MessageRepository.conversationsIAuthoredIn] counts notices, so a line naming us makes the thread one
     * we wrote in and lets a stranger's group past the Message Requests gate (#107). Only our own frame may
     * name us; any other names its verified sender. The cost: a group we created, met again after a
     * reinstall with no backup, names another member as its creator. The row's `createdBy` keeps the
     * frame's word — every member reads the preferred root minter from it, so it must match theirs.
     */
    private suspend fun groupNotices(
        group: GroupInfo,
        senderId: String,
        me: String,
        sentAt: Long,
        existing: GroupEntity?,
        incomingName: String?,
        keepName: String,
        takeIncoming: Boolean,
        photo: PhotoDecision,
        createdAt: Long,
    ) {
        if (existing == null) {
            val creator = group.createdBy.takeIf { it != me || senderId == me } ?: senderId
            messages.save(StatusNotices.groupCreated(group.id, creator, createdAt))
            return
        }
        if (takeIncoming && incomingName != null && incomingName != keepName) {
            messages.save(StatusNotices.groupRenamed(group.id, senderId, incomingName, sentAt))
        }
        photo.changedTo?.let { messages.save(StatusNotices.groupPhotoChanged(group.id, senderId, it, sentAt)) }
    }

    /** [vetRoster]'s verdict as the roster to store, or null for either refusal (the counted one counted). */
    private fun acceptedRoster(
        group: GroupInfo,
        senderId: String,
        existing: GroupEntity?,
        me: String,
        rejoining: Boolean,
    ): List<String>? =
        when (val verdict = vetRoster(group, senderId, existing, me, rejoining)) {
            is RosterVerdict.Accept -> {
                verdict.members
            }

            RosterVerdict.NotOurs -> {
                null
            }

            RosterVerdict.Refused -> {
                metrics.onDropped(DropReason.GROUP_ROSTER_REFUSED)
                null
            }
        }

    /**
     * The pinned roster as `(members, departed)`, with [senderId]'s tombstone already lifted when
     * [rejoining] — so [vetRoster] and the upsert read one consistent view. Empty pair for a first sight.
     */
    private fun storedRoster(
        existing: GroupEntity?,
        senderId: String,
        rejoining: Boolean,
    ): Pair<List<String>, List<String>> {
        if (existing == null) return emptyList<String>() to emptyList()
        val members = GroupMembersStore.decode(existing.members)
        val departed = GroupMembersStore.decode(existing.departed)
        return if (rejoining) (members + senderId) to (departed - senderId) else members to departed
    }

    /**
     * Whether this frame re-adds its sender to a group they had left: the sender is in our tombstones,
     * lists *itself* in the frame's roster, and the frame is newer than the recorded leave. The mirror of
     * the signed `groupleave` — [verifyInbound] has proven the frame is the sender's own, so this is the
     * one roster growth that needs no coordination: nobody can re-add anyone else (the tombstone is keyed
     * on the signer), and nobody can be re-added against their will. The `sentAt` guard is what keeps a
     * custody re-serve of a *pre-leave* frame (in which they were, of course, a member) from undoing the
     * leave; its clock is the member's leave clock on the group ([GroupRepository.leftAt]), written atomically
     * with the tombstone by [GroupRepository.recordDeparture], and a missing one reads as "left at 0" — lenient,
     * never a lock-out. Why it exists at all: a group's id is the hash of its member set, so "create a group with
     * the same people" after leaving resolves to the *same* group everywhere, and without this the
     * creator's `createGroup` "re-creating rejoins it" was only ever true on their own phone.
     */
    private suspend fun rejoinBy(
        group: GroupInfo,
        senderId: String,
        existing: GroupEntity,
        sentAt: Long,
    ): Boolean {
        if (senderId !in GroupMembersStore.decode(existing.departed)) return false
        if (senderId !in group.members) return false
        return sentAt > groups.leftAt(group.id, senderId)
    }

    // (groupId, memberId) -> when we last rekeyed for their rejoin. A rejoin always restores membership;
    // this only bounds the *rekey* it triggers, so a member flipping leave/rejoin cannot make every other
    // member re-mint and fan seeds out on each turn (the rekey-fan-out amplifier §6.1 guards against).
    private val lastRejoinRekeyAt = ConcurrentHashMap<Pair<String, String>, Long>()

    /** Checks-and-stamps the per-(group, member) rejoin-rekey floor. */
    private fun rejoinRekeyDue(
        groupId: String,
        memberId: String,
    ): Boolean {
        val key = groupId to memberId
        val now = clock()
        val last = lastRejoinRekeyAt[key]
        if (last != null && now - last < REJOIN_REKEY_FLOOR_MS) return false
        lastRejoinRekeyAt[key] = now
        return true
    }

    /**
     * Whether an inbound group frame must be ignored on grounds other than its roster (that's
     * [vetRoster]): a blocked sender, a group we've left (never re-upserted so a frame can't resurrect
     * it), or a *new* group whose creator we've blocked (covers the proxy case where a non-blocked
     * member relays the first frame carrying a blocked createdBy).
     */
    private fun groupFrameRefused(
        group: GroupInfo,
        senderId: String,
        existing: GroupEntity?,
        blocked: Set<String>,
    ): Boolean =
        senderId in blocked ||
            existing?.left == true ||
            (existing == null && group.createdBy in blocked)

    /** [vetRoster]'s verdict: the roster to store, a **silent** not-ours refusal (we are merely a
     *  carrier for someone else's group — the overwhelmingly common case on a relay path), or a
     *  counted integrity refusal (a frame claiming us that fails the pin/derivation/sender rules). */
    private sealed interface RosterVerdict {
        data class Accept(
            val members: List<String>,
        ) : RosterVerdict

        object NotOurs : RosterVerdict

        object Refused : RosterVerdict
    }

    /**
     * Vets an inbound self-describing roster against the pinned row and returns the **effective member
     * list to store** — or a refusing [RosterVerdict]. The invariant: the stored founding set
     * (members ∪ departed) only ever comes from a roster whose [GroupInfo.id] *is* the hash of that set
     * ([Conversations.groupIdFor]), so no member can smuggle an extra id in (they cannot forge a set
     * that derives to the pinned id) and none can hide one (a shrunk roster is accepted as a frame but
     * never mutates the pin — departures happen only via signed `groupleave`).
     *
     * Three accepted shapes:
     *  1. First sight (`existing == null`): the frame's founding roster (members ∪ [GroupInfo.departed])
     *     must derive to the id, contain us and the sender, and respect [GroupInfo.MAX_MEMBERS]. A
     *     first sight through a pre-`departed`-field build's frame *after* a departure is refused as
     *     unverifiable — the narrow trade for making id forgery impossible; any current build's frame
     *     (or any pre-departure frame) pins it.
     *  2. Within the pin: the frame's founding roster ⊆ stored founding set. Stored members unchanged.
     *  3. Verified superset: a self-verifying founding roster that *extends* the stored set repairs a
     *     pin first made from a truncated frame (case 1's refusal healing itself once a full roster
     *     arrives). Adopts the verified set minus our recorded departures.
     *
     * The incoming [GroupInfo.departed] list is arithmetic only (it completes the founding set for
     * derivation); it is never merged into the stored tombstones — trusting it would let a member
     * "kick" another by asserting they left. Cost: a departure we never saw the signed leave for keeps
     * the leaver in our effective roster (leave-rekey is *eventual*, bounded by leave-frame
     * convergence — docs/GROUP_FORWARD_SECRECY.md §security claim).
     *
     * [rejoining] ([rejoinBy], decided by the caller) is the one growth: the sender's own tombstone is
     * lifted and they return to the members ([storedRoster]) — in both accepted shapes, since the founding
     * set is unchanged.
     */
    private fun vetRoster(
        group: GroupInfo,
        senderId: String,
        existing: GroupEntity?,
        me: String,
        rejoining: Boolean = false,
    ): RosterVerdict {
        val incomingFounding = (group.members + group.departed.orEmpty()).distinct()
        val (storedMembers, storedDeparted) = storedRoster(existing, senderId, rejoining)
        val storedFounding = (storedMembers + storedDeparted).toSet()
        // Not our group: nothing to vet and nothing to count — we relay and custody it regardless
        // (delivery-side gating only). Checked against the pin when we hold one, else the frame.
        val claimedFounding = if (existing != null) storedFounding else incomingFounding.toSet()
        if (me !in claimedFounding) return RosterVerdict.NotOurs
        val withinPin = existing != null && storedFounding.containsAll(incomingFounding)
        val founding: Collection<String>
        val members: List<String>
        if (withinPin) {
            founding = storedFounding
            members = storedMembers
        } else {
            // First sight, or a strict superset of our pin: acceptable only when the full founding set
            // self-verifies — the id IS its hash, so only the true founding roster can pass.
            val verifiedSuperset =
                incomingFounding.containsAll(storedFounding.toList()) &&
                    incomingFounding.size <= GroupInfo.MAX_MEMBERS &&
                    Conversations.groupIdFor(incomingFounding) == group.id
            if (!verifiedSuperset) return RosterVerdict.Refused
            founding = incomingFounding
            members = incomingFounding.filter { it !in storedDeparted }
        }
        // Us and the sender must both be founding members. Checked against the founding set, not the
        // frame's effective roster: a frame omitting us can't starve us out of our own group, and a
        // departed member's frames still deliver — though, unless the frame rejoins them, they change
        // neither the name nor the photo (reconcileGroup, ADR 2026-11.zpdc).
        if (me !in founding || senderId !in founding) return RosterVerdict.Refused
        return RosterVerdict.Accept(members)
    }

    /**
     * Resolves a group's photo last-writer-wins on its own clock ([GroupInfo.photoUpdatedAt]), independent
     * of the name's sentAt clock so a stale chat message re-asserting an old photo can't revert a newer one
     * (ADR 2026-09.nxcq). Two answers, because the row holds two photos:
     *
     * - **Decided** ([PhotoDecision.hash], the row's `photoHash`): a newer photo is taken the moment it is
     *   heard, bytes or no bytes, because every frame this device sends re-asserts it — keeping the old hash
     *   at the new clock until the bytes landed made a member still pulling them switch everyone who already
     *   showed the new photo back (#108). A tie keeps the photo held: an equal clock with another hash is that
     *   same stale pair from an older build, or two members setting a photo in one millisecond, and only the
     *   first of those ever happens. With no photo held a tie still takes, so a hash with no clock is adopted.
     * - **Shown** ([PhotoDecision.shown], `photoShownHash`): follows the decided photo once its blob is local
     *   and, with content filtering on, not flagged explicit; until then the previous photo keeps showing and
     *   [PhotoDecision.pull] names the hash to fetch. A frame re-asserting the decided photo re-arms that pull,
     *   so a want lost to a restart or the fetch TTL comes back with the group's next frame.
     *
     * A photo screening refused (filtering on, verdict flagged) is still the decided one — the group goes on
     * advertising it — but is never shown and never fetched again: its kept verdict says so
     * ([BlobRepository.dropRefusedGroupPhoto]).
     *
     * [senderCurrent] is the sender's standing on the roster the frame leaves us with ([reconcileGroup]). Without
     * it, the frame's photo and its clock are read as absent (ADR 2026-11.zpdc, #363): the decided photo stays, no
     * change is reported, and the held decided photo's pull re-arms exactly as for a frame that names no photo.
     */
    private suspend fun groupPhotoDecision(
        existing: GroupEntity?,
        group: GroupInfo,
        filtering: Boolean,
        senderCurrent: Boolean,
    ): PhotoDecision {
        // A sender who is not a current member names no photo (#363): read as a frame that carries none.
        val incomingPhoto = group.photoHash.takeIf { senderCurrent }
        // A payload field every member re-asserts in every frame, so a far-future one would circulate as
        // the group's photo clock forever; bounded here.
        val incomingPhotoClock = if (senderCurrent) clampFuture(group.photoUpdatedAt ?: 0L) else 0L
        val keepPhoto = existing?.photoHash
        val keepPhotoClock = existing?.photoUpdatedAt ?: 0L
        val shownPhoto = existing?.photoShownHash
        val takePhoto = photoWins(incomingPhoto, incomingPhotoClock, keepPhoto, keepPhotoClock)
        val decided = if (takePhoto) incomingPhoto else keepPhoto
        val clock = if (takePhoto) incomingPhotoClock else keepPhotoClock
        val pending = decided?.takeIf { it != shownPhoto }
        // Held first, then the verdict: the store screens before it inserts, so bytes seen held always have
        // their verdict by now — the opposite order could read "no verdict" just before both land (#109).
        val held = pending != null && blobStore.has(pending)
        val refused = pending != null && filtering && imageScreening.isImageFlagged(pending)
        val haveBytes = held && !refused
        val shown = if (haveBytes) pending else shownPhoto
        return PhotoDecision(
            hash = decided,
            clock = clock,
            shown = shown,
            pull = pending.takeIf { !refused && !haveBytes },
            refused = pending.takeIf { refused },
            replaced = listOfNotNull(keepPhoto.takeIf { it != decided }, shownPhoto.takeIf { it != shown }).distinct(),
            changedTo = incomingPhoto.takeIf { takePhoto },
        )
    }

    /**
     * Whether [incoming] at [incomingClock] replaces the decided photo [held] at [heldClock]: a different photo
     * on a later clock, or on an equal clock only while nothing is held. A tie never moves a held photo — the
     * one rule under which a stale pair (the photo a member still shows, at the new clock) cannot win.
     */
    private fun photoWins(
        incoming: String?,
        incomingClock: Long,
        held: String?,
        heldClock: Long,
    ): Boolean =
        incoming != null &&
            incoming != held &&
            (incomingClock > heldClock || (held == null && incomingClock >= heldClock))

    /** A reconciled group photo: what the row stores, and the blob work its commit leaves behind. */
    private data class PhotoDecision(
        /** The decided photo, advertised on every frame we send. */
        val hash: String?,
        val clock: Long,
        /** The photo that renders: [hash] once its bytes are local and screened, else the previous one. */
        val shown: String?,
        /** The decided photo's hash to fetch, when its bytes aren't local and screening hasn't refused it. */
        val pull: String?,
        /** The decided photo screening refused, whose bytes (if any) go and whose verdict stays. */
        val refused: String?,
        /** Hashes the row stopped naming — reclaimed once nothing else references them. */
        val replaced: List<String>,
        /**
         * The newly-decided photo when this frame actually changed it, else null — which is **not** the
         * same question as [hash], [shown] or [pull]: those also answer for a frame that merely re-asserts
         * what we hold, and only this distinguishes a real change from the same photo being re-asserted by
         * every chat frame that carries the group.
         */
        val changedTo: String?,
    )

    /**
     * The blob half of a committed [PhotoDecision]: pulls the decided photo over the same content-addressed
     * [BlobExchange] that carries avatars and attachments (group photos are pull-only — no direct push like
     * avatars — so this runs for direct neighbors too, and the holder serves the blob when the want reaches
     * it; [settleArrivedGroupPhoto] shows it on arrival), drops a refused photo's bytes, and reclaims the
     * hashes the row stopped naming.
     *
     * The pull is a photo's (#282): at most [FileIntake.MAX_AVATAR_BYTES], as a face is, and only once the group is
     * accepted ([AcceptanceSnapshot], the deciding frame's sender counted as one of its senders) — a stranger's group
     * is a message request, whose photo the request inbox does not show. The database re-arm wants it on acceptance.
     */
    private suspend fun settleGroupPhotoBlobs(
        photo: PhotoDecision,
        groupId: String,
        // The member whose frame named the photo: the likeliest holder, so the round asks it first (ADR 2026-10.f7gg).
        senderId: String,
        me: String,
    ) {
        photo.pull?.let { hash ->
            if (acceptance(me).isAccepted(groupId, senderId)) {
                blobExchange.want(hash, author = senderId, ceiling = FileIntake.MAX_AVATAR_BYTES)
            } else {
                noteRequestHeld(hash, senderId)
            }
        }
        photo.refused?.let { blobs.dropRefusedGroupPhoto(it) }
        photo.replaced.forEach { blobs.deleteIfUnreferenced(it) }
    }

    /**
     * A pulled blob just landed: every group that decided on it as its photo and does not show it yet shows
     * it now — the rows say which ([GroupRepository.awaitingPhoto]), so a pull re-armed after a restart lands
     * as well as one this process asked for — unless, with content filtering on, the screen in
     * [MeshBlobStore.ingest] (which a group photo, naming no message row, can never skip, whether a radio pull or
     * a spool fetch brought it) flagged it explicit: then its bytes go and its verdict stays, and the previous
     * photo keeps showing. Each row is re-read in its own transaction and shown only while it still decides on
     * [hash], so a newer photo decided meanwhile wins. A no-op for blobs no group wants.
     */
    private suspend fun settleArrivedGroupPhoto(hash: String) {
        val waiting = groups.awaitingPhoto(hash)
        if (waiting.isEmpty()) return
        // Mirror the avatar gate: the setting gates receive-side hiding, so off -> show it anyway.
        if (refusedImage(hash)) {
            blobs.dropRefusedGroupPhoto(hash)
            return
        }
        waiting.forEach { row ->
            val replaced =
                db.withWriteTransaction {
                    val group = groups.find(row.groupId) ?: return@withWriteTransaction null
                    if (group.left || group.photoHash != hash || group.photoShownHash == hash) return@withWriteTransaction null
                    groups.upsert(group.copy(photoShownHash = hash))
                    group.photoShownHash
                }
            blobs.deleteIfUnreferenced(replaced)
        }
    }

    /**
     * Whether [conversationId] should surface a notification / be treated as a known chat rather than a
     * stranger's **message request**. Delegates to the shared, pure [Conversations.isAccepted] so the notify
     * gate here, the retention sweep in [MeshManager], and the Message Requests UI all apply one identical
     * rule. Convergence-safe: read only on the local delivery path (never in [canCarry]/relay); a stranger's
     * first DM/group is silent until accepted — see the Message Requests design.
     */
    private suspend fun isAccepted(
        conversationId: String,
        me: String,
    ): Boolean = acceptance(me).isAccepted(conversationId)

    /**
     * A fresh [AcceptanceSnapshot] for [me]: what [Conversations.isAccepted] reads, read as it is asked. A group's senders
     * are read when it is first judged, so a read on the delivery path *after* the inbound message is saved includes the
     * current sender — a group first spoken in by a known peer is accepted on that very message.
     */
    private fun acceptance(me: String): AcceptanceSnapshot = AcceptanceSnapshot.of(settings, peers, messages, me)

    /**
     * Refreshes the single coalesced "message request received" heads-up with the current count of
     * pending (unaccepted) request threads. Reuses the shared [Conversations.isAccepted] predicate, through one
     * [AcceptanceSnapshot], so the count matches the per-message gate — a group a known peer has posted in counts
     * as a chat, as in the Message Requests inbox; excludes Nearby and blocked senders. Local / notify only, so
     * mesh convergence is untouched (custody + relay run outside this dispatch path).
     */
    private suspend fun notifyPendingRequests(me: String) {
        val acceptance = acceptance(me)
        val blocked = settings.blockedNodeIds.first()
        // A standing request to add someone back is a request too, one per sender: with a thread from that sender it is
        // that thread's row, so the union counts each once (a DM's conversation id is its peer's node id).
        val requesters =
            contactRequests
                ?.standing
                ?.first()
                .orEmpty()
                .map { it.nodeId }
        val count =
            (messages.distinctConversations() + requesters).toSet().count { id ->
                id != Conversations.NEARBY && id !in blocked && !acceptance.isAccepted(id)
            }
        notifier.notifyMessageRequests(count)
    }

    /**
     * The moderation column for an inbound chat row — classified only on a first delivery. The verdict lands
     * on the row, and `deliverChat`'s exists-gated persist discards the row for a re-served frame, so a
     * duplicate (the second radio, a custody re-serve, a restart that emptied the SeenSet) used to buy a full
     * ML inference for nothing, serialized behind every real one on the moderator's mutex.
     */
    private suspend fun inboundModeration(
        isNew: Boolean,
        body: String,
        conversationId: String,
    ): Int {
        if (!isNew) return MessageEntity.MODERATION_NONE
        // Both public rooms take the room moderator (the lexical profanity pass on top of the ML one), and
        // for one reason: a room is read by strangers. The bridged room needs it at least as much — its
        // authors are strangers by definition, and nothing screens them before they reach the air.
        val flagged = classifyText(body, "incoming", Conversations.isPublicRoom(conversationId))
        return if (flagged) MessageEntity.MODERATION_TEXT_FLAGGED else MessageEntity.MODERATION_NONE
    }

    /**
     * The quote an inbound frame carries, bounded the way its body is, or null when it cannot name an original —
     * a blank or overlong id. The author string is kept only as a record (the reader's own label for the author's
     * id is what renders), and the snippet is cut to what a sender's composer ever writes.
     */
    private fun admitReply(ref: ReplyRef?): ReplyRef? {
        if (ref == null) return null
        if (ref.messageId.isBlank() || ref.messageId.length > MAX_QUOTED_ID) return null
        if (ref.authorId.isBlank() || ref.authorId.length > MAX_QUOTED_ID) return null
        return ref.copy(
            author = normalizeSingleLine(ref.author).clampToUtf16(TextLimits.DISPLAY_NAME),
            snippet = normalizeSingleLine(ref.snippet).clampToUtf16(REPLY_SNIPPET_MAX),
        )
    }

    /**
     * Persists [built] with its quote judged, and returns the row as it now reads (ADR 2026-10.gpa3). Somebody else's
     * quote is a claim until it is checked against the original it names: judged before the insert when the original
     * is held, else its words are screened, since they show in the bubble. After the insert, whichever of a reply and
     * its original commits second settles the quote — this row's own, if its original raced in since the check, and
     * those of the replies that were waiting on it. Read back, so the caller's notification hides a reply whose
     * quoted words are flagged on this phone. Null when [persist] found the id held by another sender: nothing was
     * written for this frame, so nothing is settled for it.
     */
    private suspend fun persistQuoted(
        built: MessageEntity,
        isNew: Boolean,
        me: String,
        conversationId: String,
        persist: suspend (MessageEntity) -> Boolean,
    ): MessageEntity? {
        val row = if (isNew && built.senderId != me && built.replyToId != null) quoteOnArrival(built, conversationId) else built
        if (!persist(row)) return null
        return (if (isNew) quotes.settleAfterInsert(row.id, me) else null) ?: row
    }

    /**
     * [row]'s quote on a first delivery (ADR 2026-10.gpa3): judged against its original when this phone holds it;
     * otherwise the sender's snippet is all the bubble can show, so it is screened like a body — by the same
     * moderator, in the same scope — and a flagged one hides the reply. Runs before the persist and outside any
     * transaction, like [inboundModeration].
     */
    private suspend fun quoteOnArrival(
        row: MessageEntity,
        conversationId: String,
    ): MessageEntity {
        quotes.judge(row)?.let { return it }
        val snippet = row.replyToSnippet.orEmpty()
        val flagged =
            snippet.isNotBlank() && classifyText(snippet, "incoming quote", Conversations.isPublicRoom(conversationId))
        return row.copy(replyToFlagged = flagged)
    }

    /**
     * Persists an inbound chat into [conversationId], starts pulling any attachment blob we don't hold,
     * fires the appropriate notification, and acks. Shared by the DM/broadcast and group delivery paths.
     */

    private suspend fun deliverChat(
        env: RelayEnvelope,
        content: ChatContent,
        me: String,
        conversationId: String,
        // The plane this frame reached us on, stored on the row: an inbound message needs no receipt to
        // know how it travelled — it IS the evidence. (Our own sends learn their plane later, from the
        // receipt that flips their tick.) The broadcast path reaches here on every re-serve rather than
        // early-returning on the exists-gate, and a re-serve can cross a different plane (a room post heard
        // over LoRa, then re-served over Bluetooth custody) — which is why the default persist below is
        // first-write-wins: the row keeps the plane it first arrived on, like markReceived keeps the first
        // receipt's.
        plane: DeliveryPlane,
        // The decrypted content this delivery came from, or null for a cleartext room post. Three facts on a
        // sealed attachment live only in here and have no cleartext counterpart: its decryption key, and — for
        // an arbitrary file — its name and byte count (ADR 2026-09.qq2r). Passed whole rather than unpacked
        // into a row of loose nullable parameters, and read only for those three: [content] stays the shape
        // the row is built from, so the plaintext and cleartext paths keep one body.
        sealed: MessageContent? = null,
        // The neighbour this frame reached us from, when it came off a link: the attachment's first ask ranks it
        // after the author and the fast plane (ADR 2026-10.f7gg). Null for a replay with no hop worth naming.
        via: String? = null,
        // How the built row is persisted. The default inserts only if the row is absent: a re-served frame is
        // the same signed bytes, so it can never carry anything new, while a blind upsert would rewrite the
        // arrival plane, wipe the voice-note metadata setVoiceMeta added after the insert, and — for one of
        // OUR room posts looping back after the SeenSet lapsed — reset its ✓✓ to ✓. The v2 ratchet path
        // substitutes a hook that commits the ratchet delta + the row in one transaction (exists-gated first). Every
        // hook answers whether the id is this sender's after it ran: false when another sender's row holds it.
        persist: suspend (MessageEntity) -> Boolean = { saveIfAbsentFromItsSender(it) },
        // Who said it on the radio channel, when this is a heard Meshtastic post — carried straight onto the
        // row. Null on every ordinary delivery, and the discriminator the whole heard shape hangs off.
        origin: MeshPostOrigin? = null,
        // Whether a delivery receipt is owed. False for exactly one caller: a heard post has no author to
        // send one to — its Meshtastic speaker has no Knit identity, and the row's senderId is this phone by
        // convention. Never widen this; a Knit message always earns its ✓✓.
        ack: Boolean = true,
        // True for a [persist] hook that must run even when another sender holds the id, because it commits what this
        // frame still owes — the DM ratchet step and its inline acks, or a compact copy's inline acks. Such a hook
        // refuses the row itself, inside its write; every other door stops at the check before the row is built.
        persistDecides: Boolean = false,
        // What the moderator reads for this row, when it is more than [content]'s body: a MeshCore room post's name with
        // its words ([deliverMeshcorePost]), so a name the room would flag hides the post. The body otherwise.
        moderationText: String = content.body,
        // A MeshCore quoted reply's columns ([meshcoreQuote]), set on the row before it is persisted, so the row written,
        // the row read back and the notification's hidden test are one. Null on every other delivery.
        meshcoreQuoted: MeshcoreQuoted? = null,
    ) {
        // Which sender holds this id. A row another sender holds is not this frame's: nothing is built, written, shown,
        // pulled or acknowledged for it. A re-serve of a row its own sender holds goes on as before.
        val holder = messages.senderOf(env.id)
        if (!persistDecides && heldByAnother(holder, env.senderId)) {
            metrics.onDropped(DropReason.ROW_HELD_BY_OTHER_SENDER)
            return
        }
        // A real message from this sender supersedes any "typing" indicator for them in this thread — clear it
        // now (idempotent, and a no-op if they weren't shown as typing). Runs on re-delivery too, harmlessly.
        typingTracker.onMessageFrom(conversationId, env.senderId)
        // First-ever delivery? Store-and-forward can re-serve a DM we already hold (after the 10-min
        // SeenSet window, or after a restart that empties it); notifying again would replay old messages.
        // The save below leaves an existing row untouched, so only the notification needs gating.
        val isNew = holder == null
        val hash = content.attachmentHash
        // A commons post's attachment lives on the room's relay alone (spec §7.4): its key and name ride cleartext
        // inside the room's seal, and the room's own pass fetches its bytes — never the radios.
        val commons = Conversations.kindFor(conversationId) == ConversationKind.COMMONS
        val attachmentKey = sealed?.attachmentKey ?: content.attachmentKey?.takeIf { commons }
        val moderation = inboundModeration(isNew, moderationText, conversationId)
        val (declaredSize, video) = deliveredDescription(content, sealed)
        val fetch = deliveredFetch(hash, declaredSize, isNew, env, me, conversationId)
        // Clamp the inbound body: our sender-side TextLimits.MESSAGE only bounds what we originate, not what a peer
        // floods (otherwise bounded only by the 512 KiB record cap → unbounded local growth). Mirrors the profile
        // name/status clamp in handleProfile.
        val body = content.body.clampToUtf16(TextLimits.MESSAGE)
        val built =
            MessageEntity(
                id = env.id,
                senderId = env.senderId,
                recipientId = env.recipientId,
                conversationId = conversationId,
                body = body,
                // Clamp a future-dated sentAt for local ordering so a bogus far-future frame can't pin itself to
                // the top of the conversation forever (the local-display complement of ForwardRepository's custody
                // guard). Honest clock skew within the window is kept as-is.
                sentAt = clampFuture(env.sentAt),
                // Our own clock, unlike the sender's sentAt just above: the one honest answer to "when did
                // this get here", and the gap between the two is the store-and-forward latency. Null when the
                // frame is one of OUR room posts looping back after the SeenSet lapsed — we did not receive
                // that, we sent it. A heard Meshtastic post sits in our sender column by convention yet did
                // arrive, off the board, so the origin overrides the sender test. Stamped once: the default
                // persist below is exists-gated, so a re-serve keeps the first crossing, exactly like
                // receivedVia's plane.
                arrivedAt = if (env.senderId != me || origin != null) clock() else null,
                received = false,
                receivedVia = plane.code,
                mentions = MentionStore.encode(content.mentions),
                attachmentHash = hash,
                attachmentMime = content.attachmentMime,
                attachmentKey = attachmentKey,
                attachmentName = sealed?.attachmentName ?: content.attachmentName?.takeIf { commons },
                attachmentSize = declaredSize,
                attachmentFetchApproved = fetch.inheritsTap,
                moderation = moderation,
                originNode = origin?.node,
                originName = origin?.name,
                originChannel = origin?.channel,
                originHops = origin?.hops,
                originSnrDeci = origin?.snrDeci,
                originViaMqtt = origin?.viaMqtt == true,
                originPeerId = origin?.peerId,
                originSigned = origin?.signed ?: MessageEntity.ORIGIN_UNSIGNED,
                // The one normalisation of every door's styles (room, commons, each sealed form), against the body as
                // stored, so the clamp clips them and the sender's ranges are never trusted as sent (ADR 2026-10.p95v).
                // A heard Meshtastic post builds a content with none.
                styles = StyleStore.encode(StyleSpans.normalize(body, content.styles)),
                // What its author declared (ADR 2026-10.t2h6's 2026-10-29 amendment), as codes; an index this phone
                // does not know is dropped. A label for translation and the composer's hint, never trusted beyond that.
                bodyLang = DeclaredLangs.fromWire(content.lang, content.reads).lang,
                authorReads = DeclaredLangs.fromWire(content.lang, content.reads).reads,
            ).withReply(admitReply(content.replyTo))
                .withMeshcoreQuote(meshcoreQuoted)
        // Null when another sender's row landed between the read above and the persist: the same refusal, after it. The
        // album a picture went in rides the row ([albumOf]).
        val stored = persistQuoted(built.withVideo(video).withAlbum(albumOf(content)), isNew, me, conversationId, persist)
        if (stored == null) {
            // Or a sibling copy from the same sender committed first (persistWithInlineAcks): it saved, showed and acked.
            if (heldByAnother(messages.senderOf(env.id), env.senderId)) metrics.onDropped(DropReason.ROW_HELD_BY_OTHER_SENDER)
            return
        }
        screenPoster(stored, fresh = isNew, own = env.senderId == me)
        // After the commit, as this sender's row: a sealed message's thumb from its plaintext alone, a room post's from the
        // post (ADR 2026-11.sv25). A compact LoRa copy reaches here with its v3 plaintext as [sealed]; a signed copy that
        // lost the commit race to one (persistWithInlineAcks' marked branch) back-fills a thumb that copy shed.
        val thumb = if (sealed != null) sealed.thumb else content.thumb
        keepThumb(env, conversationId, me, thumb, content.attachmentHash, content.attachmentMime)
        val hidden = stored.hiddenByFilter(settings.contentFilteringEnabled.first())
        if (hash != null) pullOrDescribe(hash, attachmentKey, content.attachmentMime, env, via, fetch, radio = !commons)
        // A message that @-mentions us notifies on the dedicated Mentions channel only; everything else
        // takes the per-context channel (Nearby / Group messages / Direct messages), keyed off conversationId.
        // Only on first delivery — a re-served carried DM must not re-notify.
        // Suppress notifications for a stranger's request (an unaccepted DM/group): the message still persists
        // above and still acks below — only the interruption is withheld (the Message Requests gate). Custody
        // and relay run outside this dispatch path (before it / after it returns), so mesh convergence is
        // untouched; this is a purely local presentation decision.
        if (isNew) notifyDelivered(env, foldedContent(content, stored), sealed, video, me, conversationId, hidden, origin)
        // Ack every delivery this far, a concurrent copy that lost the commit race included (the pre-decrypt
        // exists-gate answers the later re-deliveries, bounded per era). A cleartext receipt doubles as the
        // vaccine that purges this DM from any carrier that missed the first ack; a sealed one purges nothing
        // (ADR 018), and sealDmReceipt files it in the re-ack ledger for the exists-gate to read.
        if (ack) acknowledge(env, me, plane)
    }

    /**
     * Holds [thumb] for [env]'s sender under its id (ADR 2026-11.sv25), when a picture's bubble can draw it
     * ([admittedThumb]) and the row under that id is that sender's as committed: read back here, after every persist,
     * so a hook that answered "ours" without writing (a mark beside a deleted row) holds nothing, and a frame under
     * another sender's id never reaches that sender's entry. A DM or group thumb is kept only in an accepted
     * conversation, by the rule the notification reads: a stranger's request thread draws none. Never inside a
     * transaction, never a null, and first-write-wins like the row ([PreviewThumbs.putIfAbsent]).
     */
    private suspend fun keepThumb(
        env: RelayEnvelope,
        conversationId: String,
        me: String,
        thumb: Thumb?,
        attachmentHash: String?,
        attachmentMime: String?,
    ) {
        val kept = admittedThumb(thumb, attachmentHash, attachmentMime) ?: return
        val public = Conversations.isPublicRoom(conversationId)
        if (!public && !isAccepted(conversationId, me)) return
        if (messages.senderOf(env.id) != env.senderId) return
        val partition = if (public) PreviewThumbs.Partition.PUBLIC else PreviewThumbs.Partition.PRIVATE
        previewThumbs.putIfAbsent(env.senderId, env.id, kept, partition)
    }

    /**
     * [ratchetOnly]'s back-fill (ADR 2026-11.sv25): the thumb a compact copy shed to fit one packet rides the signed copy,
     * and is kept once its step committed. Never called for a held id: the row under it is another sender's, and that
     * frame writes nothing for it. A ctl carries none.
     */
    private suspend fun backFillThumb(
        env: RelayEnvelope,
        me: String,
        plain: MessageContent?,
    ) {
        if (plain == null || plain.ctl != null) return
        keepThumb(env, Conversations.idFor(env.senderId, me, me), me, plain.thumb, plain.attachmentHash, plain.attachmentMime)
    }

    /**
     * [content] as its row was stored: an edit held for the message folded in at the persist (ADR 2026-12.awwd), so its
     * first notification shows the edited words, never the frame's.
     */
    private fun foldedContent(
        content: ChatContent,
        stored: MessageEntity,
    ): ChatContent = if (stored.editSeq > 0) content.copy(body = stored.body, mentions = MentionStore.decode(stored.mentions)) else content

    /** Whether [holder], the sender of the row under a frame's id, is somebody other than the frame's [senderId]. */
    private fun heldByAnother(
        holder: String?,
        senderId: String,
    ): Boolean = holder != null && holder != senderId

    /**
     * [deliverChat]'s default persist: inserts [row] only if no row holds its id, and answers whether the id is its
     * sender's afterwards — true for an insert and for the same sender's row (a lost race, still acked), false for
     * another sender's.
     */
    private suspend fun saveIfAbsentFromItsSender(row: MessageEntity): Boolean =
        messages.saveIfAbsent(row) || !heldByAnother(messages.senderOf(row.id), row.senderId)

    /**
     * [deliverChat]'s notification for a first delivery: the Mentions channel for a message that @-mentions us, the
     * per-context channel otherwise, and for a stranger's request only the coalesced "message request received" heads-up.
     */
    @Suppress("LongParameterList") // the delivery's facts, threaded once from deliverChat
    private suspend fun notifyDelivered(
        env: RelayEnvelope,
        content: ChatContent,
        sealed: MessageContent?,
        video: VideoInfo?,
        me: String,
        conversationId: String,
        hidden: Boolean,
        origin: MeshPostOrigin?,
    ) {
        val (shown, fileName) = notificationSubject(content, sealed, video)
        // One line per album (ADR 2026-12.tpnz): its first picture to land says how many it holds, and a later one notifies
        // only for its caption. Keyed under the sender, so another sender's id never silences this one's album.
        val album = albumOf(content)
        if (album != null && !firstOfAlbum(env.senderId, album) && content.body.isBlank()) return
        if (isAccepted(conversationId, me)) {
            // A heard post sits in our sender column by convention: its origin, not the sender test, says it is not ours.
            val othersWords = env.senderId != me || origin != null
            if (othersWords && content.mentions.mention(me)) {
                notifyMention(env, shown, conversationId, fileName, hidden, origin)
            } else {
                notifyIncoming(env, shown, conversationId, fileName, hidden, origin)
            }
        } else if (env.senderId != me) {
            // A stranger's first DM/group: no per-message alert — just refresh the coalesced
            // "message request received" heads-up. A purely local presentation decision, like the accepted path.
            notifyPendingRequests(me)
        }
    }

    /**
     * The album [content]'s picture went in, only when its tag is well formed beside a picture (ADR 2026-12.tpnz): a sealed
     * message's from its plaintext ([plaintextContent]), a room or commons post's from the post. A drawing hint keyed under
     * its sender alone, so it never joins another sender's album.
     */
    private fun albumOf(content: ChatContent): Album? =
        Album.ofWire(admittedAlbum(content.al, content.attachmentHash, content.attachmentMime))

    // The albums a notification already named, by sender and id (ADR 2026-12.tpnz): memory only, so a restart costs at
    // most one more line for an album still landing. Bounded, oldest out.
    private val albumsNotified =
        object : LinkedHashMap<String, Unit>(ALBUMS_NOTIFIED_MAX, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > ALBUMS_NOTIFIED_MAX
        }

    /** Whether [album] from [senderId] has not been notified yet, marking it so. */
    private fun firstOfAlbum(
        senderId: String,
        album: Album,
    ): Boolean = synchronized(albumsNotified) { albumsNotified.put("$senderId/${album.id}", Unit) == null }

    /**
     * The declared size and video description a delivered message carries (ADR 2026-10.hmfe): a sealed frame's from
     * inside it, a room post's from the post. Labels, both: a size that is not positive declares nothing, and a video
     * description is kept only on a video and only when it is one a bubble can draw ([isPlausible]).
     */
    private fun deliveredDescription(
        content: ChatContent,
        sealed: MessageContent?,
    ): Pair<Long?, VideoInfo?> {
        val size = (sealed?.attachmentSize ?: content.attachmentSize)?.takeIf { it > 0 }
        val video = (sealed?.video ?: content.video)?.takeIf { VideoAttachment.isVideo(content.attachmentMime) && it.isPlausible() }
        return size to video
    }

    /**
     * A video's poster is a picture this phone shows before the video lands, so it is screened at once (9rh6): on a
     * [fresh] delivery of someone else's message, never our own ([own]) and never a re-serve.
     */
    private suspend fun screenPoster(
        row: MessageEntity,
        fresh: Boolean,
        own: Boolean,
    ) {
        if (!fresh || own) return
        val poster = row.videoInfo()?.poster?.takeIf { it.isNotEmpty() } ?: return
        // After the row's commit and before its receipt: a failure here must never cost the ✓✓ or count a drop.
        runCatching { if (imageScreening.isPosterExplicit(poster)) messages.markPosterFlagged(row.id) }
            .onFailure { Log.w(TAG, "poster screen failed: ${it.javaClass.simpleName}") }
    }

    /**
     * What a notification describes: a video is named only for an older build's sake, so its line says "Video",
     * not "video.mp4" (ADR 2026-10.hmfe) — the content carries its description and no file name.
     */
    private fun notificationSubject(
        content: ChatContent,
        sealed: MessageContent?,
        video: VideoInfo?,
    ): Pair<ChatContent, String?> = if (video != null) content.copy(video = video) to null else content to sealed?.attachmentName

    /**
     * Sends a delivery receipt for [env]. A DM addressed to us answers with a **sealed** receipt when the
     * author can read one (pinned bundle + CAP_RATCHET; an ordinary v2 ctl chat frame — flooded, custodied,
     * indistinguishable from conversation on the wire), else the legacy cleartext receipt frame. The two
     * forms deliberately diverge on custody (docs/ENCRYPTED_RECEIPTS_REACTIONS.md): a **cleartext** receipt
     * vaccine-purges the delivered DM at every carrier that parses it — including us, via the self-vaccinate
     * below, since we now custody our own inbound DMs; a **sealed** receipt purges nowhere (carriers can't
     * read it), so the DM ages out of custody on the frame-global TTL uniformly on every node. Broadcast and
     * group messages have no single recipient, so the tick is best-effort: a **point-to-point** receipt
     * (relay = false) straight back to the author, remembered by AckSync and re-sent until it lands (or ages
     * out) — the message itself converges via custody, but the tick otherwise had no delay-tolerance.
     *
     * [reDelivery] is a signed copy of a DM whose row we already hold — the exists-gate's call, or a marked copy's
     * ([loraDirectCopyTaken]). It always seals as an [answer]. Every copy off LoRa asks [answeredInEra], a first delivery
     * too: a copy that lost the commit race comes through here unmarked, and `isNew` was read before either persist. A
     * copy over LoRa is not asked here, since that plane's re-offer heals a lost tick by its re-ack (ADR 039 §3, §7): its
     * compact re-ack always goes, and the signed one is bounded at the flush instead (`MeshManager.flushDmAcks`, #300).
     */
    private suspend fun acknowledge(
        env: RelayEnvelope,
        me: String,
        plane: DeliveryPlane,
        reDelivery: Boolean = false,
        // A ✓✓ for a DM a compact LoRa copy delivered, and every re-seal of a ✓✓ for a DM we already hold: sealed only
        // as an answer ([RatchetSessions.sealAnswer]), never as a fresh init nor on our own unanswered init or reset, and
        // never downgraded to cleartext when declined. Every LoRa-plane ack is one, and so is every re-delivery's.
        answer: Boolean = reDelivery || plane == DeliveryPlane.LoRa,
        // The exists-gate's unmarked re-delivery only: the answer may ride our own unanswered first-contact init
        // ([RatchetSessions.sealAnswer]), never our reset. A marked copy's re-ack never does: there our init would be a
        // race's winner, whose answers re-served to a restored loser are #189.
        rideOwnFirstContact: Boolean = false,
    ) {
        if (env.recipientId == me) {
            // A DM off the board holds its ✓✓ (ADR 054): a burst from one author becomes one sealed tick and a
            // reply we send meanwhile carries the acks for free — over LoRa the tick costs as much air as the
            // message. Every other plane keeps the instant receipt, and an author who could not read a sealed
            // one keeps the cleartext form (there is nothing to coalesce there).
            val coalescer = dmAcks
            if (plane == DeliveryPlane.LoRa && coalescer != null && canSealDmReceipt(env.senderId)) {
                coalescer.hold(env.senderId, env.id)
                metrics.onLoraTickDeferred()
                return
            }
            val bounded = plane != DeliveryPlane.LoRa
            if (sealDmReceipt(env, me, plane, answer, rideOwnFirstContact, bounded, reDelivery) != ReceiptSeal.CANNOT_SEAL) return
            ackCleartext(env.id, me)
        } else {
            // Broadcast/group: a unicast, point-to-point (relay = false) tick straight to the author when
            // it has a path — no NDP required (a fast-fanned message gets its receipt too). A GROUP tick
            // toward an absent sealed-capable author additionally escalates (escalatable): AckSync batches
            // the acks and originates ONE sealed ctl frame into custody/flood/spool, so the tick converges
            // exactly like the message it acks. Broadcast-room ticks stay best-effort-only by design. A
            // COMMONS post escalates like a group's: its author is reachable through the relay far more
            // often than through a radio, and the sealed tick rides the pair's DM scope, not the room's.
            ackSync.owe(env.id, env.senderId, escalatable = env.group != null || env.type == FrameType.COMMONS)
        }
    }

    /**
     * The legacy cleartext receipt for [ackId] — what an author who cannot read a sealed one gets, and the
     * coalescer's per-id fallback when a held batch fails to seal (`MeshManager.flushDmAcks`). sentAt is
     * load-bearing for its custody: every store derives the frame-global expiry from it (sentAt + TTL, ADR
     * 006), so an unset 0 computes a 1970 expiry and is refused dead-on-arrival at every node — the receipt
     * would flood live but never be carried (work item #16).
     */
    internal suspend fun ackCleartext(
        ackId: String,
        me: String,
    ) {
        val ack =
            RelayEnvelope(
                type = FrameType.RECEIPT,
                id = FrameId.new(),
                senderId = me,
                sentAt = clock(),
                payload = WireCodec.encodePayload(ReceiptContent(ackId)),
            )
        originate(ack)
        // Self-vaccinate: this cleartext receipt purges the delivered DM from every carrier that sees
        // it, and our own custody copy must follow the identical rule (ADR 006 — a liveness rule that
        // differs per node churns digests forever). onAck's recipient guard passes by construction
        // (our row's recipientId is us) and tombstones the id against re-plants.
        forwardSync.onAck(ackId, me)
    }

    /**
     * Whether [authorId]'s DM [dmId] to us is already answered by a sealed receipt of ours in the session's current era
     * (#176, ADR 2026-10.8hn6): one the ledger holds under the root we hold now, sealed less than its re-arm floor ago,
     * and still live in our own custody, so every carrier that meets the author re-serves it. Any one of those failing
     * re-seals: a new root after a reset (the old receipt was sealed into an era the author may have dropped), a
     * receipt our quota or the TTL evicted (nobody re-serves it), or the floor passed (the author may hold our receipt
     * in custody without ever having applied it). Never keyed on the copy's ratchet header or its signature: a
     * verbatim re-serve after a reset carries the old era's header. Never for an author who reads only the cleartext
     * receipt, which purges the DM and ends the loop itself: a pinned author that lost the ratchet bit keeps it here, so
     * a flush keeps its cleartext branch. Asked by id, with no copy and no plane, so a flush can ask it too (#300). Ask
     * it holding the DM's [DmReAckLedger.claim], or a seal in flight reads as unanswered. A DM with no entry, every true
     * first delivery, stops at the first line and pays no locked root read.
     */
    private suspend fun answeredInEra(
        authorId: String,
        dmId: String,
        // Told the branch that let an unanswered copy through, for the metrics only (the custody-pressure sweep's
        // question). The reads and their order are the rule's own, so naming the branch never moves the decision.
        onReSeal: (DmReSealCause) -> Unit = {},
    ): Boolean {
        if (dmReAcks.entry(authorId, dmId) == null) return false.also { onReSeal(DmReSealCause.NO_ENTRY) }
        if (!canSealDmReceipt(authorId)) return false.also { onReSeal(DmReSealCause.AUTHOR_CANNOT_SEAL) }
        val now = clock()
        val receiptId =
            when (val read = dmReAcks.read(authorId, dmId, ratchet.rootTagFor(authorId), now)) {
                is DmReAckLedger.Read.Reseal -> return false.also { onReSeal(read.cause) }
                is DmReAckLedger.Read.Held -> read.receiptId
            }
        return holdsLive(receiptId, identity.nodeId(), now).also { if (!it) onReSeal(DmReSealCause.NOT_LIVE) }
    }

    // A claimed id's re-seal cause, from [claimUnansweredDmAcks]'s read to [recordDmReceipts]' count (measurement only).
    // Only ids the ledger already held: a flush cannot tell a re-delivery from a first one. Written and taken under the
    // DM's claim, and dropped by [releaseDmAcks], so it holds only DMs in flight.
    private val claimedReSealCauses = ConcurrentHashMap<Pair<String, String>, DmReSealCause>()

    /**
     * A DM ✓✓ another path is sealing right now. It goes to the hold rather than away: that path may be sealing under
     * an era a reset has since replaced, or may throw, so the next flush or heal asks the ledger and settles it. When the
     * winner recorded, that costs no frame. The flush follows the claim's end, on whichever side sees it: the winner's
     * [releaseDmAcks], or here when the winner has already let go. Otherwise a winner that declined just before the
     * session was answered leaves both ids waiting for a heal, though the loser could have sealed.
     */
    private fun holdContestedDmAck(
        authorId: String,
        ackId: String,
    ) {
        holdDeclinedTick(authorId, ackId)
        metrics.onReceiptHeld()
        if (!dmReAcks.contest(authorId, ackId)) flushContestedTicks(authorId)
    }

    /**
     * Of [ackIds], the ones a signed ✓✓ must still answer, each claimed for this caller (#300). An id [answeredInEra]
     * finds answered is left out and counted as a skipped re-ack; one another path is sealing right now is left out and
     * held ([holdContestedDmAck]). The caller seals what comes back, records it ([recordDmReceipts]) and always
     * [releaseDmAcks]s it, in a `finally`. Called by
     * `MeshManager`'s flushes, which reach the ledger only through here: it is this pipeline's own.
     */
    internal suspend fun claimUnansweredDmAcks(
        authorId: String,
        ackIds: List<String>,
    ): List<String> {
        val claimed = ArrayList<String>(ackIds.size)
        var done = false
        try {
            for (id in ackIds) {
                if (!dmReAcks.claim(authorId, id)) {
                    holdContestedDmAck(authorId, id)
                    continue
                }
                claimed += id
                var cause: DmReSealCause? = null
                if (answeredInEra(authorId, id) { cause = it }) {
                    claimed -= id
                    releaseDmAcks(authorId, listOf(id))
                    metrics.onReAckSkipped()
                } else {
                    cause?.takeIf { it != DmReSealCause.NO_ENTRY }?.let { claimedReSealCauses[authorId to id] = it }
                }
            }
            done = true
        } finally {
            // A read that threw or was cancelled: the caller never sees these ids, so it could never let them go.
            if (!done) releaseDmAcks(authorId, claimed)
        }
        return claimed
    }

    /** Lets go of ids [claimUnansweredDmAcks] returned, once they are recorded or the seal gave up. */
    internal fun releaseDmAcks(
        authorId: String,
        ackIds: List<String>,
    ) {
        ackIds.forEach { claimedReSealCauses.remove(authorId to it) }
        if (dmReAcks.release(authorId, ackIds)) flushContestedTicks(authorId)
    }

    /**
     * Files the signed tick [receiptId] for each of [ackIds], sealed under the root [rootTag] names at [now]: the DM ids
     * it answers and no room rider, with the tag the seal itself returned (ADR 2026-10.8hn6, #300). The caller then asks
     * [reHoldIfRootMoved], last and still under its claim.
     */
    internal fun recordDmReceipts(
        authorId: String,
        ackIds: List<String>,
        rootTag: Long,
        receiptId: String,
        now: Long,
    ) = ackIds.forEach {
        claimedReSealCauses.remove(authorId to it)?.let(metrics::onDmReSealed)
        dmReAcks.record(authorId, it, rootTag, receiptId, now)
    }

    /**
     * A ✓✓ just recorded under [rootTag] while the root moved under it: held again for the flush (the stage 3 crypto
     * review). A tick sealed under our own init leaves the lock before its record lands; if the peer's post-quantum init
     * commits in between and the kind rule abandons that init, [reAckAbandonedEra] reads the ledger before this record and
     * misses it, and the locked peer refuses the tick unread. Read after the record and under the claim, so one side
     * always sees the other: the record before the re-ack's read, or the moved root after it. The id waits as a contested
     * one does ([holdContestedDmAck]): our own release asks for the flush, which seals it under the root held then. Any
     * root move re-holds — a reset adopted in the gap too — and costs one re-sealed tick at most. Called last on each seal
     * path, after the ride and read bookkeeping, since its root read suspends.
     *
     * Toward a quiet, unaccepted responder row the flush that follows seals the ✓✓ as an answer (`answer = true`): sc3w's
     * and ajfq's accepted cost of a DM ✓✓, since this re-answers a DM whose ✓✓ already went to that peer once. That is why
     * it differs from [reAckAbandonedEra]'s quiet drop, whose ids rode an init of ours the peer never adopted. Neither path
     * should be "fixed" toward the other.
     */
    internal suspend fun reHoldIfRootMoved(
        authorId: String,
        ackIds: Collection<String>,
        rootTag: Long,
    ) {
        if (ackIds.isEmpty() || ratchet.rootTagFor(authorId) == rootTag) return
        Log.i(TAG, "root with $authorId moved while ${ackIds.size} tick(s) were sealed under the old one: holding them again")
        ackIds.forEach { holdContestedDmAck(authorId, it) }
    }

    /** Whether [authorId] could read a sealed receipt: a pinned bundle carrying `CAP_RATCHET` (the seal itself may still fail). */
    private suspend fun canSealDmReceipt(authorId: String): Boolean {
        val peer = peers.find(authorId) ?: return false
        return (peer.capabilities ?: 0L) and Protocol.CAP_RATCHET != 0L && peer.pubKey?.let { PublicKeyBundle.decode(it) } != null
    }

    /**
     * Seals a `CTL_RECEIPT` ctl DM for [env]'s author and floods it, or returns false when the author
     * can't read one (no pinned bundle / no CAP_RATCHET — the caller falls back to the cleartext frame)
     * or the seal itself fails (no session and no usable prekey). Never routes through the v1 wrap: a
     * pre-ratchet build would decrypt a v1 ctl, strip the unknown field, and persist an empty bubble —
     * ctl payloads are v2-only by construction (the sealDm-direct precedent of every other ctl sender).
     * The session usually exists (we just opened the author's v2 DM); the prekey path covers a capable
     * author whose DM arrived v1 (e.g. sent before our profile landed on their side).
     *
     * The DM is claimed before anything is read or sealed ([DmReAckLedger.claim], #300): with a second path sealing it
     * now this one seals nothing and holds the id ([holdContestedDmAck]). With [bounded], a receipt [answeredInEra] finds
     * is a skip. An author who cannot read a sealed receipt returns before the claim, so a claim never costs them the
     * cleartext form. The claim goes in the `finally`, after the record and after a decline's hold.
     *
     * A sealed receipt is filed in [dmReAcks] under [env]'s id alone (the room ids riding with it are AckSync's), with
     * the root tag the seal itself committed under ([RatchetSessions.AnswerSeal.Sealed.rootTag]) — never a session read
     * after it, since a reset adopted on the other delivery plane can commit in between and file the receipt in an era
     * it was not sealed in. A declined answer files nothing: only a receipt that was sealed and sent can answer a later
     * copy, so a ✓✓ held for later is never skipped by the ledger (ADR 2026-10.8hn6, x9fa's answer gate).
     *
     * A DM that came over the board ([plane] LoRa — only where no coalescer holds its ✓✓, since MeshManager's batches
     * through `originateDeliveryTick`) also offers the tick's compact copy back over LoRa (ADR 2026-10.x9fa): the same
     * content, id and stamp as the signed tick, which still floods, custodies and rides the spool.
     */
    private suspend fun sealDmReceipt(
        env: RelayEnvelope,
        me: String,
        plane: DeliveryPlane,
        answer: Boolean,
        rideOwnFirstContact: Boolean,
        bounded: Boolean,
        reDelivery: Boolean,
    ): ReceiptSeal {
        val peer = peers.find(env.senderId) ?: return ReceiptSeal.CANNOT_SEAL
        if ((peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L) return ReceiptSeal.CANNOT_SEAL
        val bundle = peer.pubKey?.let { PublicKeyBundle.decode(it) } ?: return ReceiptSeal.CANNOT_SEAL
        if (!dmReAcks.claim(env.senderId, env.id)) {
            holdContestedDmAck(env.senderId, env.id)
            return ReceiptSeal.ANSWERED
        }
        try {
            // What let this copy through, named by the rule's own read (measurement only).
            var cause: DmReSealCause? = null
            if (bounded && answeredInEra(env.senderId, env.id) { cause = it }) {
                metrics.onReAckSkipped()
                return ReceiptSeal.ANSWERED
            }
            if (!bounded && (reDelivery || dmReAcks.entry(env.senderId, env.id) != null)) cause = DmReSealCause.UNBOUNDED
            // A re-seal is a re-delivery's seal, or one for a DM the ledger already held (a copy that lost the commit race).
            val reSeal = cause?.takeIf { reDelivery || it != DmReSealCause.NO_ENTRY }
            val path = if (reDelivery) DmReceiptPath.RE_DELIVERY else DmReceiptPath.FIRST_DELIVERY
            return sealClaimedDmReceipt(env, me, plane, answer, rideOwnFirstContact, peer, bundle, path, reSeal)
        } finally {
            releaseDmAcks(env.senderId, listOf(env.id))
        }
    }

    /** [sealDmReceipt]'s seal, for an id this path has claimed and an author who can read the result. */
    private suspend fun sealClaimedDmReceipt(
        env: RelayEnvelope,
        me: String,
        plane: DeliveryPlane,
        answer: Boolean,
        rideOwnFirstContact: Boolean,
        peer: PeerEntity,
        bundle: PublicKeyBundle,
        path: DmReceiptPath,
        reSeal: DmReSealCause?,
    ): ReceiptSeal {
        val now = clock()
        val id = FrameId.new()
        // A frame already sealed to this author is a ride for the room ticks waiting on one (ADR 2026-09.y5f3
        // — the field case aa27's two carriers missed: the DM came off the spool, not the board). Capped at the
        // coalescer's signed-tick figure, `ack` included; the riders never air (the compact copy below drops them).
        // Given back — never to the DM coalescer — if the seal falls through, since that hold originates what it
        // still holds and a room tick must never cost a row.
        val riding = ackSync.takeRiding(env.senderId, DmAckCoalescer.MAX_LORA_TICK_ACKS - 1)
        val withReads = receiptReads(env, peer, riding)
        // Read riders are claimed until here: told ones are released by the tell, every other one goes back still owed.
        try {
            return sealAndSendReceipt(env, me, plane, answer, rideOwnFirstContact, peer, bundle, id, now, riding, withReads, path, reSeal)
        } finally {
            reads.giveBack(withReads.riders)
        }
    }

    /** [sealClaimedDmReceipt]'s seal and hand-off, under the read riders [withReads] claimed. */
    @Suppress("LongParameterList") // the claim's context, passed whole rather than re-read
    private suspend fun sealAndSendReceipt(
        env: RelayEnvelope,
        me: String,
        plane: DeliveryPlane,
        answer: Boolean,
        rideOwnFirstContact: Boolean,
        peer: PeerEntity,
        bundle: PublicKeyBundle,
        id: String,
        now: Long,
        riding: List<String>,
        withReads: ReceiptReads,
        path: DmReceiptPath,
        reSeal: DmReSealCause?,
    ): ReceiptSeal {
        val aad = MessageCrypto.header(id, me, now, env.senderId)
        val (plaintext, scheme) = withReads.content.sealBytes(peer.readsCryptoV3())
        val outcome =
            ratchet.sealCtl(
                answer,
                env.senderId,
                bundle.dhPublicKey(),
                pinnedPrekey(peer),
                plaintext,
                aad,
                now,
                scheme,
                rideOwnFirstContact,
                named = withReads.content::encode,
            )
        val tagged =
            when (outcome) {
                is RatchetSessions.AnswerSeal.Sealed -> {
                    releaseHeldTicks(env.senderId, listOf(env.id))
                    outcome
                }

                RatchetSessions.AnswerSeal.Declined -> {
                    // Nothing to answer under yet: the board's compact tick alone, under a fresh id, and the signed ✓✓
                    // left to the re-ack once the signed copy opens (ADR 2026-10.x9fa). The room riders wait for another.
                    // Held before the offer, which suspends: a root flush inside it then finds the id, under our claim.
                    holdDeclinedTick(env.senderId, env.id)
                    metrics.onReceiptHeld()
                    ackSync.giveBackRiding(env.senderId, riding)
                    if (plane == DeliveryPlane.LoRa) offerLoraReceipt(env.senderId, FrameId.new(), now, withReads.compact)
                    return ReceiptSeal.DECLINED
                }

                // Quiet never comes back here: a DM ✓✓ passes no acceptance gate and stays sc3w's accepted cost (ADR
                // 2026-12.ajfq). Grouped with CannotSeal only so the `when` stays exhaustive.
                RatchetSessions.AnswerSeal.CannotSeal, RatchetSessions.AnswerSeal.Quiet -> {
                    ackSync.giveBackRiding(env.senderId, riding)
                    metrics.onReceiptSealedFallback()
                    return ReceiptSeal.CANNOT_SEAL
                }
            }
        if (tagged.env.v == EncEnvelope.VERSION_DM_V3) metrics.onDmSealedV3()
        originateTick(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me,
                sentAt = now,
                recipientId = env.senderId,
                payload = WireCodec.encodePayload(ChatContent(enc = tagged.env)),
            ),
        )
        // The DM's own id alone over the board: the room riders ride the signed tick and never air (ADR 2026-10.rp3s).
        if (plane == DeliveryPlane.LoRa) offerLoraReceipt(env.senderId, id, now, withReads.compact)
        metrics.onReceiptSealed()
        metrics.onDmReceiptSealed(path)
        reSeal?.let(metrics::onDmReSealed)
        // The 8hn6 ledger files the DM's own id alone: a read rider is never a ✓✓ this receipt answers.
        dmReAcks.record(env.senderId, env.id, tagged.rootTag, id, now)
        ackSync.rode(riding)
        metrics.onReceiptRidden(riding.size)
        // Originated `relay = true`: every id whose bit it carries is told now, after the hand-off.
        reads.told(env.senderId, withReads.told, tagged.rootTag, riders = withReads.riders.size)
        // Last, after the ride and read bookkeeping: its root read suspends, and a throw there must skip nothing. The claim
        // it needs is still ours until [sealDmReceipt]'s `finally`.
        reHoldIfRootMoved(env.senderId, listOf(env.id), tagged.rootTag)
        return ReceiptSeal.SENT
    }

    /**
     * The instant DM receipt's read half (ADR 2026-11.z6jw): owed reads toward this author ride in `acks` after the room
     * [riding], inside the same cap — never in `ack` — so the read of DM n rides the receipt for DM n+1. The mask is over
     * the list as sent; absent toward an author who reads none, else always present and as wide for any read pattern as for
     * none (`ReadMask.encode`). Read before
     * the seal, outside the ratchet lock. The compact copy is the DM's own id alone; its mask is set where it is offered.
     */
    private suspend fun receiptReads(
        env: RelayEnvelope,
        peer: PeerEntity,
        riding: List<String>,
    ): ReceiptReads {
        val riders =
            reads.takeRiders(
                env.senderId,
                peer.capabilities,
                DmAckCoalescer.MAX_LORA_TICK_ACKS - 1 - riding.size,
                exclude = riding + env.id,
            )
        val extra = riding + riders
        val listed = listOf(env.id) + extra
        val read = reads.readSet(peer.capabilities, listed)
        val content =
            MessageContent(
                body = "",
                ctl = MessageContent.CTL_RECEIPT,
                ack = env.id,
                acks = extra.takeIf { it.isNotEmpty() },
                rm = read?.let { ReadMask.encode(listed, it) },
            )
        return ReceiptReads(
            content = content,
            compact = MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = env.id),
            riders = riders,
            told = read.orEmpty().intersect(listed.take(ReadMask.MAX_IDS).toSet()),
        )
    }

    /**
     * [receiptReads]'s answer: the signed content, the compact copy's one-id list (its mask is set where it is offered,
     * `MeshManager.offerLoraTicks`, never the signed copy's with rider bits), the riders claimed, and the ids a hand-off
     * tells.
     */
    private class ReceiptReads(
        val content: MessageContent,
        val compact: MessageContent,
        val riders: List<String>,
        val told: Set<String>,
    )

    /** [peer]'s pinned signed prekey as the ratchet takes it, or null when none is pinned or it will not decode. */
    private fun pinnedPrekey(peer: PeerEntity): RatchetEngine.PeerPrekey? {
        val pkid = peer.prekeyId ?: return null
        val pub = peer.prekeyPub?.let { runCatching { b64d(it) }.getOrNull() } ?: return null
        return RatchetEngine.PeerPrekey(id = pkid, pub = pub)
    }

    /**
     * What [sealDmReceipt] did: sealed and sent, declined as an answer with no session to answer under, skipped as
     * answered already or held behind another path sealing it, or impossible.
     */
    private enum class ReceiptSeal { SENT, DECLINED, ANSWERED, CANNOT_SEAL }

    /**
     * Voice-call signaling (experimental), handed to the call layer post-commit — and, like a transfer offer, only
     * from an accepted DM thread: a stranger's call is dropped as silently as their file. The call layer rings.
     */
    private suspend fun onCallSignal(
        env: RelayEnvelope,
        payload: CallPayload,
        me: String,
    ) {
        if (isAccepted(env.senderId, me)) onCallCtl(env.senderId, payload, env.sentAt)
    }

    /**
     * Direct-transfer signaling, handed to the transfer manager post-commit — and only from an accepted DM
     * thread, so a stranger's offer is dropped as silently as a stranger's message lands in Requests. An
     * admitted OFFER is the one phase worth a notification, on the DM channel exactly as a message would be.
     */
    private suspend fun onTransferSignal(
        env: RelayEnvelope,
        payload: TransferPayload,
        me: String,
    ) {
        if (!isAccepted(env.senderId, me)) return
        val admitted = onTransferCtl(env.senderId, payload, env.sentAt)
        if (admitted != null && payload.phase == TransferPayload.PHASE_OFFER) {
            // Its own notification rather than a line in the thread's, so it can wear the transfer mark
            // instead of an emoji standing in for one — see Notifier.notifyTransferOffer. The name and size are
            // the manager's reading of the offer: a models offer's are this phone's own words (ADR 2026-11.ejn8).
            val peer = peers.find(env.senderId)
            notifier.notifyTransferOffer(
                peerId = env.senderId,
                peerName = peers.labelIndex().labelFor(env.senderId, peer?.name).text,
                // The face this phone draws for them: the user's own photo first (ADR 2026-12.zffz).
                peerAvatarBytes = peers.faceBytes(env.senderId, blobs::bytes),
                fileName = admitted.name,
                sizeBytes = admitted.size,
            )
        }
    }

    /**
     * A sealed `CTL_APP_UPDATE` (ADR 2026-11.29m7): from an accepted thread only, like the transfer it leads to, and only
     * the copy its sender's own link carried, unflooded. `relay` sits outside the signed bytes, so a flooded copy is one
     * somebody re-marked, and it would pass the coordinator's "the sender is near" check whenever the contact happened to
     * be: the `BLOB_CONTROL_NOT_FROM_LINK` gate, applied to a sealed frame. A contact's admitted ask earns a notification.
     */
    private suspend fun onAppUpdateSignal(
        env: RelayEnvelope,
        payload: AppUpdatePayload,
        me: String,
        source: InboundFrame?,
    ) {
        if (!isAccepted(env.senderId, me)) return
        val fromOwnLink = source != null && source.onLink && source.fromNodeId == env.senderId && !source.wire.relay
        if (!fromOwnLink) {
            metrics.onDropped(DropReason.APP_UPDATE_NOT_FROM_LINK)
            return
        }
        val asked = onAppUpdateCtl(env.senderId, payload, true) ?: return
        val peer = peers.find(env.senderId)
        notifier.notifyUpdateRequest(
            peerId = asked.peerId,
            peerName = peers.labelIndex().labelFor(env.senderId, peer?.name).text,
            peerAvatarBytes = peers.faceBytes(env.senderId, blobs::bytes),
        )
    }

    /** Fires a "new message" notification for an inbound chat in [conversationId] (skips our own and empty messages). */
    private suspend fun notifyIncoming(
        env: RelayEnvelope,
        content: ChatContent,
        conversationId: String,
        fileName: String?,
        hidden: Boolean,
        origin: MeshPostOrigin? = null,
    ) {
        notifyWithBody(
            env,
            conversationId,
            notificationBody(content, fileName, hidden),
            shownOrigin(origin, hidden),
            // The message's own line, which its author's edit rewrites in place (ADR 2026-12.awwd).
            key = messageNotificationKey(env.id),
        )
    }

    /**
     * [origin] as a notification may name it: a MeshCore room post the filter hides was flagged on its name as much as its
     * words ([deliverMeshcorePost]), so the hidden line names nobody either.
     */
    private fun shownOrigin(
        origin: MeshPostOrigin?,
        hidden: Boolean,
    ): MeshPostOrigin? = if (hidden && origin != null && MeshPostOrigin.isMeshcoreOrigin(origin.node)) origin.copy(name = null) else origin

    /**
     * What a notification says of [content]. A message content filtering hides ([hidden] — its body flagged, or the
     * words it quotes, `MessageEntity.hiddenByFilter`) says only that it is hidden — the thread collapses it behind
     * a tap, and a notification has no tap to reveal. Since only the public rooms screen on the way out (ADR
     * 2026-10.9rh6), this is where a DM's or a group's flagged text would otherwise land in the shade.
     * Attachment-only messages have a blank body, so a placeholder names the attachment and they still notify.
     */
    private fun notificationBody(
        content: ChatContent,
        fileName: String?,
        hidden: Boolean,
    ): String {
        val labels = notificationLabels()
        if (hidden) return labels.hidden
        return GeoUri.describe(content.body, labels.location).ifBlank { attachmentPreview(content, fileName, labels) }
    }

    /** Posts [body] as a message from [env]'s sender in [conversationId] — the shared tail of every inbound notification. */
    private suspend fun notifyWithBody(
        env: RelayEnvelope,
        conversationId: String,
        body: String,
        origin: MeshPostOrigin? = null,
        // A reaction's line key ([reactionNotificationKey]): a later change replaces the line in place.
        key: String? = null,
    ) {
        // A muted chat stores and counts the post as ever; only the shade is spared (ADR 2026-11.sp7k).
        if (muted(conversationId, personalMention = false)) return
        val me = identity.nodeId()
        val peer = peers.find(env.senderId)
        // Collision-aware (ADR 058): "Alice (JoyfulFerret)" when another known peer is also an Alice.
        val labels = peers.labelIndex()
        val senderLabel = labels.labelFor(env.senderId, peer?.name)
        // The face this phone draws for them: the user's own photo first, as the label carries the nickname (ADR 2026-12.zffz).
        val peerAvatar = peers.faceBytes(env.senderId, blobs::bytes)
        // A heard Meshtastic post is authored by its speaker, not by this phone, whose id sits in the row's
        // sender column by convention. Two things follow, and both are wrong without this. The notification
        // must name the speaker — the contact their board resolved to, else the board's NodeDB name, else the
        // `!hex` id — and the sender id it is keyed on must not be ours, or the one device that hears the
        // channel is the one device that never notifies, because `incomingNotification` suppresses our own
        // messages. A resolved contact keys and wears exactly what their DM notification would, so Android
        // groups the two; a stranger wears no face at all.
        val speaker = origin?.let { heardSpeaker(it, labels::shown) { id, name -> labels.labelFor(id, name).text } }
        val incoming =
            incomingNotification(
                senderId = speaker?.id ?: env.senderId,
                body = body,
                sentAt = env.sentAt,
                selfId = me,
                peerName = speaker?.name ?: senderLabel.text,
                peerAvatarBytes = if (speaker != null) speaker.avatar else peerAvatar,
                conversationId = conversationId,
                key = key,
            ) ?: return
        val conversation = conversationFaces.resolve(conversationId, me, labels)
        val selfAvatar = settings.ownAvatarHash.first()?.let { blobs.bytes(it) }
        notifier.notify(incoming, conversation, me, settings.displayName.first(), selfAvatar)
    }

    /** Who a heard Meshtastic post's notification is keyed on, named after and wears — see [notifyIncoming]. */
    private class HeardSpeaker(
        val id: String,
        val name: String,
        val avatar: ByteArray?,
    )

    /**
     * The speaker of a heard post as a notification shows them: the contact their board resolved to (keyed,
     * named and pictured exactly as that contact's DM notification would be, so Android groups the two), else
     * the board's NodeDB name over the `!hex` id, with no face at all — a stranger wears none.
     */
    private suspend fun heardSpeaker(
        origin: MeshPostOrigin,
        // The board's long name as this phone shows names (ADR 2026-11.y4pc): blank while filtering hides it.
        shown: (String) -> String = { it },
        label: (id: String, name: String?) -> String,
    ): HeardSpeaker {
        // A MeshCore room post (security B1, N2, N3): keyed on a hash of the name it came under ([meshcoreSpeakerKey]), never
        // the raw name and never `!ffffffff`, and never a face — no contact is ever resolved. The person it names is always
        // the claimed name quoted and marked, whatever it matches (the maintainer's call, 2026-11-15), or "Unnamed" —
        // as it is when the name screen hides it ([shown], ADR 2026-11.y4pc).
        if (MeshPostOrigin.isMeshcoreOrigin(origin.node)) {
            val name = origin.name?.let(shown)?.takeIf(String::isNotBlank)
            val texts = notificationLabels()
            val line = name?.let { texts.claimedName.format(Locale.getDefault(), it) } ?: texts.unnamed
            return HeardSpeaker(meshcoreSpeakerKey(name), line, null)
        }
        val contact = origin.peerId?.let { peers.find(it) }
        val id = origin.peerId ?: meshNodeLabel(origin.node)
        val name =
            origin.peerId?.let { label(it, contact?.name) }
                ?: origin.name?.let(shown)?.takeIf(String::isNotBlank)
                ?: meshNodeLabel(origin.node)
        return HeardSpeaker(id, name, origin.peerId?.let { peers.faceBytes(it, blobs::bytes) })
    }

    /**
     * Notification stand-in for a message whose only content is an attachment, so it still says something
     * useful on the lock screen. This layer holds no `Context` (it is deliberately Android-light,
     * `rules/mesh.md`), so the words come in as [NotificationLabels], read from the same strings the chat list's
     * preview uses.
     *
     * A shared position in the body is named the same way, by [GeoUri.describe] at both call sites — a
     * lock-screen line should say "📍 Location", not print coordinates — mirroring `messagePreview` in
     * `ui/chat/AttachmentLabels.kt`, the `Context`-holding twin this is changed together with.
     *
     * A [fileName] wins over the mime because it is the more specific fact and the only one a *file* has:
     * an arbitrary file's mime is whatever its sender's provider called it, and "📎 application/zip" would be
     * a worse lock-screen line than the name the sender actually chose. Already normalized on decode
     * ([app.getknit.knit.mesh.protocol.AttachmentName]), so it is safe to draw.
     *
     * Only the MIME can speak for a GIF here: the notification fires before the blob is pulled, so the frames
     * that make an animated WebP a GIF ([deriveImageShape]) are not in hand yet, and it reads as a photo.
     */
    private fun attachmentPreview(
        content: ChatContent,
        fileName: String?,
        labels: NotificationLabels,
    ): String =
        // A picture sent in an album is named by its album (ADR 2026-12.tpnz), as the chat list names it.
        albumOf(content)?.let { labels.album(it.count) }
            ?: attachmentLabel(content.attachmentHash, content.attachmentMime, fileName, video = content.video != null, labels)
            ?: content.body

    /**
     * [attachmentPreview]'s rule over the bare fields, so an inbound frame and a stored row ([noticeReaction]'s
     * target) name an attachment the same way. Null when there is no attachment ([hash] null).
     */
    private fun attachmentLabel(
        hash: String?,
        mime: String?,
        fileName: String?,
        video: Boolean,
        labels: NotificationLabels,
    ): String? =
        when {
            hash == null -> null
            video -> labels.video
            fileName != null -> labels.file.format(Locale.getDefault(), fileName)
            VoiceAudio.isVoice(mime) -> labels.voice
            mime == LinkPreviewBlob.MIME -> labels.link
            mime == "image/gif" -> labels.gif
            else -> labels.photo
        }

    /**
     * Notifies that someone reacted to a message we wrote (ADR 2026-10.59fu): "Reacted 👍 to “see you at 6”",
     * one line per reactor per message ([reactionNotificationKey]) that a changed emoji replaces and a
     * retraction withdraws. Called only after [reaction]'s write landed and changed what the reactor shows
     * ([ReactionRepository.apply]'s answer) — on the cleartext path after the write, on both sealed paths after
     * the ratchet commit — so a custody re-serve, a spool copy or a replay never notifies twice.
     *
     * Read on the local delivery path only, never in custody or relay. The target must be ours and stored (an
     * orphan cannot be: our own sends are saved before they leave), and the reactor must be someone who reads
     * that thread — the DM's peer, a member on the group's roster, anyone in a room — because a message id is
     * visible to every carrier, and a carrier's reaction to it is not a conversation we are in. A blocked reactor
     * never notifies (the cleartext path already dropped them; the sealed ones did not ask). The thread must
     * pass the same [isAccepted] gate a message does.
     */
    private suspend fun noticeReaction(
        env: RelayEnvelope,
        reaction: ReactionEntity,
    ) {
        val me = identity.nodeId()
        val reactor = reaction.reactorNodeId
        if (reactor == me || reactor in settings.blockedNodeIds.first()) return
        val target = messages.find(reaction.messageId) ?: return
        if (!target.writtenBy(me) || !readsThread(reactor, target.conversationId)) return
        if (!isAccepted(target.conversationId, me)) return
        val key = reactionNotificationKey(reaction.messageId, reactor)
        val emoji = reaction.emoji
        if (emoji == null) {
            notifier.retractReaction(target.conversationId, key)
            return
        }
        val labels = notificationLabels()
        val snippet =
            if (target.hiddenByFilter(settings.contentFilteringEnabled.first())) {
                labels.hidden
            } else {
                reactionSnippet(
                    GeoUri.describe(target.body, labels.location),
                    attachmentLabel =
                        attachmentLabel(
                            target.attachmentHash,
                            target.attachmentMime,
                            target.attachmentName,
                            video = target.videoDurationMs != null,
                            labels,
                        ),
                )
            }
        notifyWithBody(env, target.conversationId, labels.reaction.format(Locale.getDefault(), emoji, snippet), key = key)
    }

    /**
     * Whether a reaction from [reactor] may land on a post held in [conversationId] (#301): ours, the DM's peer, anyone on
     * the group's founding roster (members and departed: a reaction a member made before leaving, delivered after the
     * leave, is still theirs), anyone in a room — but nobody else in a bridged board room, which takes no tapback (ADR
     * 2026-10.xhfr) and whose rows' ids anyone can derive from the air (`FrameId.forMeshcorePost`, our own post's
     * included): a Knit identity's reaction there would notify on a thread the UI says takes none (ADR 2026-11.gsqu's
     * Stage 6 amendment). `ReactionDao.observeForConversation` and `observeForMessage` draw by the same rule, so an orphan
     * that lands before its target shows only when this would have let it in. Wider than [readsThread] by the departed
     * alone.
     */
    private suspend fun reactsIn(
        reactor: String,
        conversationId: String,
    ): Boolean {
        if (reactor == identity.nodeId()) return true
        val kind = Conversations.kindFor(conversationId)
        if (kind.isBridged) return false
        return when (kind) {
            ConversationKind.DM -> {
                reactor == conversationId
            }

            ConversationKind.GROUP -> {
                val group = groups.find(conversationId) ?: return false
                reactor in GroupMembersStore.decode(group.members) || reactor in GroupMembersStore.decode(group.departed)
            }

            else -> {
                true
            }
        }
    }

    /**
     * Whether [nodeId] reads [conversationId]: the DM's peer, a member on the group's roster, anyone in a room — no Knit
     * identity in a bridged board room ([reactsIn]: it takes no tapback).
     */
    private suspend fun readsThread(
        nodeId: String,
        conversationId: String,
    ): Boolean =
        when (Conversations.kindFor(conversationId)) {
            ConversationKind.MESHTASTIC, ConversationKind.MESHCORE -> false
            ConversationKind.DM -> nodeId == conversationId
            ConversationKind.GROUP -> groups.find(conversationId)?.let { nodeId in GroupMembersStore.decode(it.members) } == true
            else -> true
        }

    /**
     * Fires a "you were mentioned" notification on the Mentions channel for an inbound chat in [conversationId]. A heard
     * post's ([origin]: the MeshCore room's, ADR 2026-11.gsqu's 2026-11-19 amendment) is keyed on, named after and wears its
     * speaker exactly as its room notification would ([notifyWithBody]), never this phone, whose id sits in its sender column.
     */
    private suspend fun notifyMention(
        env: RelayEnvelope,
        content: ChatContent,
        conversationId: String,
        fileName: String?,
        hidden: Boolean,
        origin: MeshPostOrigin? = null,
    ) {
        val me = identity.nodeId()
        // A mention of this person by name gets through a muted group or commons; `@everyone` does not (ADR 2026-11.sp7k).
        if (muted(conversationId, ChatMute.personalMention(content.mentions, me))) return
        val peer = peers.find(env.senderId)
        // Collision-aware (ADR 058): "Alice (JoyfulFerret)" when another known peer is also an Alice.
        val labels = peers.labelIndex()
        val senderLabel = labels.labelFor(env.senderId, peer?.name)
        val peerAvatar = peers.faceBytes(env.senderId, blobs::bytes) // the user's own photo first (ADR 2026-12.zffz)
        val body = notificationBody(content, fileName, hidden)
        val speaker = shownOrigin(origin, hidden)?.let { heardSpeaker(it, labels::shown) { id, name -> labels.labelFor(id, name).text } }
        val incoming =
            mentionNotification(
                senderId = speaker?.id ?: env.senderId,
                body = body,
                sentAt = env.sentAt,
                selfId = me,
                peerName = speaker?.name ?: senderLabel.text,
                peerAvatarBytes = if (speaker != null) speaker.avatar else peerAvatar,
                conversationId = conversationId,
                // The message's own line, which its author's edit rewrites in place (ADR 2026-12.awwd).
                key = messageNotificationKey(env.id),
            ) ?: return
        val conversation = conversationFaces.resolve(conversationId, me, labels)
        val selfAvatar = settings.ownAvatarHash.first()?.let { blobs.bytes(it) }
        notifier.notifyMention(incoming, conversation, me, settings.displayName.first(), selfAvatar)
    }

    /** Whether the user's mute of [conversationId] keeps this notification off the shade now ([ChatMute.silences]). */
    private suspend fun muted(
        conversationId: String,
        personalMention: Boolean,
    ): Boolean =
        ChatMute.silences(
            until = settings.chatMutedUntil.first()[conversationId],
            now = clock(),
            personalMention = personalMention,
            kind = Conversations.kindFor(conversationId),
        )

    /**
     * Pins an inbound peer's profile (self-cert check → last-writer-wins → immutable-pin guard → upsert),
     * then flushes/replays anything that was waiting on the sender's key.
     */
    private suspend fun handleProfile(
        env: RelayEnvelope,
        wire: WireEnvelope,
    ) {
        // Our own profile looping back — a peer re-served it, or the LoRa plane echoed it — is not a peer to
        // pin. `verifyInbound` admits self frames so a wiped custody re-carries them (and custody has already
        // taken this one, upstream of the type dispatch); everything below is for OTHER people's profiles.
        // Without this guard the row `peers[me]` appears, with our own key, capabilities and prekey, and
        // every path that treats a pinned row as a sealable peer takes us for one: `flushGroupKeys(me)` seals
        // every group's seed to ourselves, the ratchet opens a session with ourselves, the echo cannot be
        // opened and trips the reset heuristic, the reset re-flushes the seeds — a self-sustaining loop of
        // sealed self-addressed frames, one every hour or two on every phone, each flooded, custodied and
        // carried over LoRa airtime (found via the Your mesh screen's custody count, 2026-09-13).
        // Still dropped, but first noted: the stamp is the one thing a re-served self profile can tell us —
        // whether this phone ever minted it (mesh/CloneWatch, ADR 2026-09.ypcc).
        if (env.senderId == identity.nodeId()) {
            onSelfProfile(env.sentAt)
            return
        }
        val content = decodeCounted<ProfileContent>(env.payload) ?: return
        // Self-certifying identity: a peer's nodeId IS the hash of its public-key bundle, so a profile
        // is only trustworthy if the advertised key actually derives back to the claimed senderId.
        // This makes the key pin race-proof — a peer cannot pin a key for a nodeId it doesn't hold the
        // keypair for (impersonating one would require a hash collision), so there is no first-speaker
        // TOFU window. A null or mismatched key is dropped outright.
        val pubKey = content.pubKey
        if (pubKey == null || NodeId.fromPublicKeyBundle(pubKey) != env.senderId) {
            Log.w(TAG, "drop profile from ${env.senderId}: key does not derive to its nodeId")
            return
        }
        // The LWW key is the sender's profile *version*, not the frame's `sentAt` — `sentAt` is now a publish
        // stamp the sender refreshes on a cadence to keep the frame inside custody's `sentAt + ttl` window
        // (ADR 022), so it moves without the profile having changed. A peer predating the field sends no
        // `version`, and for those `sentAt` is exactly what it used to mean, which makes the fallback exact.
        // Bounded before it becomes either watermark below: the peer picks this number, and stored raw a
        // far-future one would outrank every later profile of theirs, on both paths, for good.
        val version = clampFuture(content.version ?: env.sentAt)
        val prekey = verifiedPrekey(content, pubKey, env.senderId)
        // Whether this profile is a blocked person's, decided before any presentation field is written (ADR
        // 2026-11.nsbf): a re-keyed phone that device-tag continuity catches presents nothing, not even on its first
        // profile. Read here, outside the row's transaction, which may not read DataStore.
        val blockedIds = settings.blockedNodeIds.first()
        val caughtByTag = caughtByDeviceTag(env.senderId, content.deviceTag, blockedIds)
        val blocked = env.senderId in blockedIds || caughtByTag
        // Whether the lock may bind this sender at all (the pqxdh contract §8, revision 10): it binds only the keep set, and
        // the keep set reads DataStore, so it is read here, before the transaction, and only for a pinned sender (the batch
        // security review: four reads per profile from anyone otherwise; [pqLocked] reads the pin first). The pin is read
        // again inside, and decides.
        val kept = pqLocked(env.senderId)
        // The read, the blob check and the write share one write transaction (#98): the avatar writers run on
        // another collector and copy the same row, so without it either write can put back the row the other
        // one read — reverting this profile, or the pushed avatar that landed while we checked for its blob.
        // The verbatim signed profile is kept beside the pin in the same commit, newest publish stamp winning (clamped:
        // the peer picks it), so this phone can prove their key to a newcomer for as long as it carries their frames —
        // after a restart, and after custody has lost the profile to the quota or the TTL (ADR 2026-09.g64k). In the
        // same commit because an unblock re-applies that frame against this row (ADR 2026-11.nsbf): a row moved past
        // the frame it holds would make the unblock apply an older one.
        val stored =
            db.withWriteTransaction {
                storeProfileRow(env.senderId, content, pubKey, version, prekey, heardAt(env, clock()), blocked = blocked, kept = kept)
                    .also { if (it is StoredProfile.Applied) peers.recordProfileFrame(env.senderId, wire, clampFuture(env.sentAt)) }
            }
        val applied =
            when (stored) {
                StoredProfile.Stale -> {
                    return
                }

                StoredProfile.PinRefused -> {
                    Log.w(TAG, "drop profile from ${env.senderId}: pinned key change refused (collision/impersonation?)")
                    metrics.onDropped(DropReason.PIN_CHANGE_REFUSED)
                    // Surfaced in the thread as well as counted: this is the one profile event a user could act
                    // on, and a metric only a maintainer reads is the wrong place for it. Effectively unreachable
                    // by design — a key that doesn't derive back to the sender's nodeId was already dropped
                    // above, so arriving here needs a 128-bit collision or a corrupted pin — which is exactly why
                    // it should be visible if it ever does happen rather than silent.
                    savePeerNotice(env.senderId, StatusNotices.keyPinRefused(env.senderId, clampFuture(env.sentAt)))
                    return
                }

                is StoredProfile.Applied -> {
                    stored
                }
            }
        // After the commit, so a rolled-back write never reaches the in-memory set: a gain of the link-proof bit closes
        // every unproven link claiming the sender on every plane (R4, ADR 2026-11.264w).
        linkClaims?.profileCapabilities(env.senderId, applied.capabilities)
        onProfileCapabilities(env.senderId, applied.capabilities)
        val name = TextLimits.cleanReceived(content.name, TextLimits.DISPLAY_NAME)
        applyPresentationFollowUps(
            env.senderId,
            applied.previous,
            name,
            content.avatarHash,
            applied.haveAvatar,
            version,
            applied.presentationHeld,
        )
        // Continuity records the block under its conditions of old (an applied profile whose tag is blocked); the
        // presentation it would have earned was already held above.
        if (caughtByTag) applyDeviceTagBlockContinuity(env.senderId, content.deviceTag)
        settleBlockMovedMidProfile(env.senderId, blocked)
        // The sender's key is now pinned: retransmit any DMs to them that were stuck awaiting it, and
        // re-send any group epoch seeds their outbox still shows unacked (their prekey may be new).
        flushPending(env.senderId)
        flushGroupKeys(env.senderId, false)
        // Cache the frame kept beside the pin above for the same re-serve, and resolve any key request we (or a node
        // we're relaying for) had outstanding for it.
        keyExchange.onProfilePinned(env.senderId, wire)
        // A pending contact-card intro to this sender can be sealed now that its prekey is pinned.
        onProfilePinned(env.senderId)
        // Replay any frames we parked from this sender while we couldn't verify them. Must run last: the
        // key is now pinned (so the replayed verifyInbound passes instead of re-parking) and any deviceTag
        // block has been applied (so a blocked sender is dropped on replay, not delivered). Replay bypasses
        // the router — no second flood, no SeenSet hit — and onDeliver's isNew/idempotent-save gates make a
        // later store-and-forward re-serve of the same frame a no-op.
        pendingInbound.release(env.senderId).forEach {
            metrics.onFrameReplayed()
            onDeliver(it.wire, it.env, it.fromNodeId, it.kind)
        }
    }

    /**
     * A `pqkeys` frame (ADR 2026-11.d97g): the pqxdh contract §4's steps, in revision 1's order, cheap checks first, so a
     * replay never reaches an ML-DSA verify. Runs only with post-quantum on; off, nothing is kept or pinned (the router
     * still relayed it), and its id is remembered for [reopenPqKeysFor]. Every refusal is a named [DropReason], none
     * reset-triggering and none asking for a key. A peer's bad bytes answer false or null in [PqCrypto], never a throw.
     *
     * 1. The sender is pinned ([verifyInbound] found its key, or this never ran: an unpinned sender's frame was dropped
     *    there, asking for no key) and isn't us: our own frame looping back is skipped and never pinned.
     * 2. The Ed25519 frame signature: [verifyInbound]'s, not run again; an unsigned frame never got here, checked anyway.
     * 3. Lengths, and `kem.id` of 1 or more. 4. A `version` past our clock's skew window, or older than
     *    `PqReadiness.PQ_PREKEY_MAX_AGE_MS` (revision 8), is refused, never clamped or stored; one at or below the pin's
     *    version floor or the frame held is ignored. Then a sender other than a direct contact whose last frame reached the
     *    verifies within the hour is refused locally ([PqSenderFloor], the security review; a roster-only peer too since
     *    revision 42), and a sender outside the keep set takes a token from the bucket all such senders share
     *    ([PqStrangerBucket], revision 42) or is refused the same way, before any verify.
     * 5. `kem.sig` under the pinned Ed25519 key. 6. FIPS 203 §7.2's check of `kem.pub`. 7. The pin: another ML-DSA key
     *    than the pinned one is refused (`pqPinRefused`). 8. `idk.sig` over the
     *    signed bytes rebuilt from the **pinned** bundle and node id, never the frame's. 9. Pin, prekey, version and frame
     *    in one write ([PeerPqRepository.store]); a first pin counts `pqKeysPinned`.
     *
     * Kept for a direct contact, and in a bounded tier for anyone else ([PeerPqRepository.boundPool]). Every pin, flood,
     * answer or spool alike, then ends the matching asks ([KeyExchange.onPqKeysPinned]). No line here logs a key.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod") // the contract's nine steps, one refusal each
    private suspend fun handlePqKeys(
        env: RelayEnvelope,
        wire: WireEnvelope,
    ) {
        val sender = env.senderId
        if (sender == identity.nodeId()) return
        val now = clock()
        if (!pqOn()) {
            pqDropped.note(sender, env.id, wire.signed.size, now)
            return
        }
        if (wire.sig.isEmpty()) return
        // Settled from here whatever the verdict: a reopened id ([reopenPqKeysFor]) is answered once, and its later copies dedup.
        settleReopened(env.id, sender)
        pqDropped.forget(sender, env.id)
        val content = decodeCounted<PqKeysContent>(env.payload) ?: return
        val bundle = peers.find(sender)?.pubKey?.let { PublicKeyBundle.decode(it) } ?: return
        val kem = content.kem
        val idk = content.idk
        if (!pqKeysWellFormed(content)) return refusePqKeys(env, DropReason.PQKEYS_MALFORMED, "bad lengths or kem id")
        // Step 4's clock window (revisions 1 and 8): refused, never clamped and never stored, and the id kept so a later
        // answer under it is not taken for a duplicate.
        val clockRefusal =
            when {
                content.version > now + Protocol.MAX_FUTURE_SKEW_MS -> DropReason.PQKEYS_FUTURE
                PqReadiness.aged(content.version, now) -> DropReason.PQKEYS_AGED
                else -> null
            }
        if (clockRefusal != null) {
            pqDropped.note(sender, env.id, wire.signed.size, now)
            return refusePqKeys(env, clockRefusal, "version ${content.version} is outside our clock's window")
        }
        // Step 4's order: the pin's version floor, which outlives an evicted frame, or the frame held. With no frame held, the
        // floor's own version is the evicted frame re-served, and it re-pins (`PeerPqRepository.staleFor`).
        val pinned = pqKeys.pin(sender)
        if (pqKeys.staleFor(content.version, pinned?.versionFloor, pqKeys.keys(sender)?.version)) {
            metrics.onDropped(DropReason.PQKEYS_STALE)
            return
        }
        // Only a direct contact skips the hour (revision 42): any other sender, a roster-only peer included, gets one verify
        // attempt an hour (the security reviews), checked before the verifies, since one hostile contact can roster many
        // identities, each buying a verify and a 9 kB write per version. The keep set is built once per frame. The id is
        // noted, so an answer under it after the user accepts the sender is not deduped.
        var keepSet: PqKeepSet? = null
        val keepSetOnce: suspend () -> PqKeepSet = { keepSet ?: pqKeepSet().also { keepSet = it } }
        if (pqSenderFloor.floored(sender, now) && !keepSetOnce().direct(sender)) {
            pqDropped.note(sender, env.id, wire.signed.size, now)
            return refusePqKeys(env, DropReason.PQKEYS_SENDER_FLOOR, "a newer frame inside the hour from beyond our direct contacts")
        }
        // A sender outside the keep set also draws on the one bucket every such sender shares (revision 42), so a swarm
        // of pinned strangers, each inside its own hour, can't buy verifies without bound. Refused as the floor is, the id
        // noted the same way, and the sender's hour not started: its frame reached no verify.
        if (!keepSetOnce().keeps(sender) && !pqStrangerBucket.take(now)) {
            pqDropped.note(sender, env.id, wire.signed.size, now)
            return refusePqKeys(env, DropReason.PQKEYS_SENDER_FLOOR, "the strangers' shared verify budget is spent")
        }
        // Ticked before the verifies, whatever their verdict: a bad `kem.sig`, a bad key, another ML-DSA key or a bad
        // `idk.sig` spends the hour as an accept does, so a pinned stranger can't buy one ML-DSA verify per frame. Only the
        // sender's own signed frames reach here (step 2), and replays of its old ones stopped at the floor above. A direct
        // contact is ticked too and never floored.
        pqSenderFloor.onVerified(sender, now)
        if (!MessageCrypto.verify(bundle, kem.sig, RatchetCrypto.pqspkSigningBytes(kem.id, kem.pub))) {
            return refusePqKeys(env, DropReason.PQKEYS_KEM_SIG_INVALID, "kem signature does not verify")
        }
        if (!PqCrypto.acceptsEncapsulationKey(kem.pub)) {
            return refusePqKeys(env, DropReason.PQKEYS_KEM_INVALID, "kem key fails the modulus check")
        }
        if (pinned != null && !MessageDigest.isEqual(pinned.idkHash, PeerPqRepository.idkHash(idk.pub))) {
            metrics.onPqPinRefused()
            return refusePqKeys(env, DropReason.PQKEYS_PIN_REFUSED, "another identity key than the one pinned")
        }
        // Rebuilt from the pin: [verifyInbound] proved the node id is this bundle's hash, so the widths hold; a throw here
        // would be a bug, and a refusal is all it may cost.
        val signedBytes =
            runCatching {
                RatchetCrypto.pqkeysSigningBytes(sender, bundle.sigPublicKey(), bundle.dhPublicKey(), content.version, kem.id, kem.pub)
            }.getOrNull()
        if (signedBytes == null || !PqCrypto.mlDsaVerify(idk.pub, signedBytes, idk.sig)) {
            return refusePqKeys(env, DropReason.PQKEYS_IDK_SIG_INVALID, "identity signature does not verify")
        }
        val stored = pqKeys.store(sender, idk.pub, content.version, kem.id, kem.pub, wire.signed, wire.sig, now)
        when (stored) {
            PeerPqRepository.Stored.PIN_REFUSED -> {
                metrics.onPqPinRefused()
                return refusePqKeys(env, DropReason.PQKEYS_PIN_REFUSED, "another identity key was pinned meanwhile")
            }

            PeerPqRepository.Stored.STALE -> {
                metrics.onDropped(DropReason.PQKEYS_STALE)
                return
            }

            PeerPqRepository.Stored.FIRST_PIN -> {
                metrics.onPqKeysPinned()
                Log.i(TAG, "pinned post-quantum keys of $sender at version ${content.version}")
            }

            PeerPqRepository.Stored.UPDATED -> {
                Log.i(TAG, "post-quantum keys of $sender now at version ${content.version}")
            }
        }
        val first = stored == PeerPqRepository.Stored.FIRST_PIN
        val keeps: suspend (String) -> Boolean = { keepSetOnce().keeps(it) }
        val bytes = (wire.signed.size + wire.sig.size).toLong()
        // The serve tiers (revision 39): a direct contact's frame is never bounded, a roster-only peer's is in its own capped
        // tier, anyone else's in the pool, where a peer on a live link of ours goes after the strangers.
        val tier: suspend (String) -> PeerPqRepository.ServeTier = { keepSetOnce().serveTier(it) }
        notePqEvicted(pqKeys.boundPoolIfOver(bytes, tier(sender), linkedNow(), tier), now)
        if (first) notePqEvicted(pqKeys.boundPins(keeps), now)
        keyExchange.onPqKeysPinned(sender, content.version)
        onPqKeysPinned(sender, content.version, first)
    }

    /**
     * Remembers the ids of `pqkeys` frames a bound just evicted (the blobs review): a later answer under one of them is
     * then reopened rather than taken for a duplicate. `MeshManager`'s storage sweep hands its evictions here too.
     */
    internal fun notePqEvicted(
        evicted: List<PqEvictedFrame>,
        now: Long = clock(),
    ) {
        for (frame in evicted) {
            val id = WireCodec.decodeEnvelope(frame.signed)?.id ?: continue
            pqDropped.note(frame.nodeId, id, frame.signed.size, now)
        }
    }

    /** Step 3 of contract §4: every key and signature at its exact length, and a `kem.id` of 1 or more. */
    private fun pqKeysWellFormed(content: PqKeysContent): Boolean =
        content.kem.id >= 1 &&
            listOf(
                content.kem.pub.size to PqCrypto.MLKEM_EK_BYTES,
                content.kem.sig.size to ED25519_SIG_BYTES,
                content.idk.pub.size to PqCrypto.MLDSA_PK_BYTES,
                content.idk.sig.size to PqCrypto.MLDSA_SIG_BYTES,
            ).all { (size, want) -> size == want }

    /** Counts [reason] for a `pqkeys` frame refused at one of the contract's steps, and logs [why]: never a key. */
    private fun refusePqKeys(
        env: RelayEnvelope,
        reason: DropReason,
        why: String,
    ) {
        metrics.onDropped(reason)
        Log.w(TAG, "drop pqkeys ${env.id.take(ID_CHARS)} from ${env.senderId}: $why")
    }

    /**
     * Reopens, at the router, the id of a `pqkeys` frame of [nodeId]'s this phone dropped before reading it — its sender
     * unpinned then, or post-quantum off — so the answer to an ask for [nodeId] gets through (the blobs review's wiring
     * finding). An answer reuses the flood's id ([KeyExchange]'s serve), and the router marked it seen at the first copy,
     * so for the `SeenSet` window it would drop as a duplicate. The reopen guard (#347) delivers only the sender's own
     * signed copy ([signedBySender]) and [handlePqKeys] settles it. Called with each want ([MeshManager]'s `pqWants`);
     * a no-op for an id nothing remembers, or one already out of the dedup window.
     */
    fun reopenPqKeysFor(nodeId: String) {
        pqDropped.take(nodeId).forEach { reopenFrame(it, nodeId) }
    }

    private val pqDropped = PqDropped()

    private val pqSenderFloor = PqSenderFloor()

    /** The verify budget every `pqkeys` sender outside the keep set shares ([PqStrangerBucket], contract §4, revision 42). */
    private val pqStrangerBucket = PqStrangerBucket()

    /** The peers on a live link of ours now: the `pqkeys` pool's linked tier ([PeerPqRepository.boundPool]). */
    private fun linkedNow(): Set<String> = transport.neighbors.value.mapTo(HashSet()) { it.nodeId }

    /** What [storeProfileRow] did with a cleartext profile, for the follow-ups [handleProfile] runs after commit. */
    private sealed interface StoredProfile {
        /** Older than the row on both watermarks: nothing moved. */
        data object Stale : StoredProfile

        /** A different key for a pinned node id: refused, nothing moved. */
        data object PinRefused : StoredProfile

        /**
         * The row was written; [previous] is how it stood before (null on first contact). [presentationHeld]: the
         * profile's name, status, flag and photo were not applied — older than the row's presentation, or a blocked
         * person's (ADR 2026-11.nsbf) — so none of their follow-ups run.
         */
        class Applied(
            val previous: PeerEntity?,
            val haveAvatar: Boolean,
            val presentationHeld: Boolean,
            // The capabilities the row holds now: the link claims' profile half reads them after commit.
            val capabilities: Long?,
        ) : StoredProfile
    }

    /**
     * The peer-row half of [handleProfile]: read, gate and write the row. Runs inside the caller's write
     * transaction, so it must stay free of DataStore reads, the ratchet lock and anything that sends.
     *
     * [blocked] is the caller's verdict that this is a blocked person's profile (their node id, or a device tag
     * continuity catches), read before the transaction. Their name, status, flag and photo then stay as the row
     * showed them, as for a stale presentation, while everything that is not presentation moves as for anyone
     * (ADR 2026-11.nsbf): the pin, the prekey, capabilities, device tag, the LoRa fields, `updatedAt`, `lastSeenAt`.
     *
     * [kept] is the caller's read of the post-quantum keep set, also taken before the transaction: the lock's profile half
     * binds only a pinned peer in it (the pqxdh contract §8, revision 10), so a pinned stranger's profile still clears its
     * ratchet bits and prekey pin as FSR §2.1 says. `CAP_PQ` stays sticky for anyone.
     *
     * `@Suppress("CyclomaticComplexMethod")`: the body is a straight-line sequence of null-coalesced field
     * resolutions and guards — not genuinely complex — and every guard is load-bearing (the #14 immutable-pin
     * guard among them), so suppress rather than reshuffle it.
     */
    @Suppress("CyclomaticComplexMethod")
    private suspend fun storeProfileRow(
        senderId: String,
        content: ProfileContent,
        pubKey: String,
        version: Long,
        prekey: app.getknit.knit.mesh.protocol.PrekeyInfo?,
        seenAt: Long,
        blocked: Boolean,
        kept: Boolean,
    ): StoredProfile {
        val existing = peers.find(senderId)
        // Last-writer-wins, split across two watermarks. The key is immutable per nodeId (a different key
        // would be a hash collision, excluded by the caller's derivation check), so an out-of-order or
        // re-served copy can never change the pinned key — it could only revert name/status. A first profile
        // (existing == null) is always accepted, so this never blocks recovering a missing key.
        //
        // Presentation and prekey are gated SEPARATELY because a sealed CTL_PROFILE advances `updatedAt`
        // while deliberately carrying no prekey (ADR 020). Gating both on that one watermark let a sealed
        // presentation update suppress the cleartext frame that carries the prekey — and since a live spool
        // EVENT can outrun a heal-round pull, that race lands exactly when the prekey matters most.
        val stalePresentation = existing != null && version < existing.updatedAt
        val stalePrekey = existing != null && version < (existing.prekeyProfileAt ?: 0L)
        if (stalePresentation && stalePrekey) return StoredProfile.Stale
        // Immutable pin: a peer's key is bound to its nodeId, so once pinned it can only "change" via a
        // hash collision — an impersonation attempt. Refuse it: keep the first-pinned key and its verified
        // badge rather than let a swapped-in key inherit a verified contact (finding #14). A first profile
        // (existing?.pubKey == null) still pins normally; a same-key re-profile still updates name/status.
        val pinned = existing?.pubKey
        if (pinned != null && pinned != pubKey) return StoredProfile.PinRefused
        val advertised = content.avatarHash
        // The stored avatarHash means "bytes are present locally" (and screened through — [avatarAdoptable]):
        // adopt the advertised hash only then, otherwise keep the current avatar (if any) until the new one is
        // fetched. [haveAvatar] — held at all — is what decides the pull.
        val haveAvatar = advertised != null && blobStore.has(advertised)
        // The pinned key is guaranteed unchanged here (a differing key was refused above), so carrying
        // the prior [verified] state through the upsert is safe.
        val base = existing ?: PeerEntity(senderId)
        // The post-quantum lock (ADR 2026-11.d97g, the pqxdh contract §8): a peer whose ML-DSA key is pinned and that is in
        // the keep set (revision 10: a pinned stranger isn't locked). The pin is read inside this transaction, so a pin
        // landing beside it is seen by one of the two; [kept] was read before it.
        val locked = kept && pqKeys.locked(senderId)
        val announced = if (stalePresentation) base.capabilities else content.capabilities ?: existing?.capabilities
        val capabilities = lockedCapabilities(announced, existing?.capabilities, locked)
        // A locked peer's prekey pin is never cleared: this reverses FSR §2.1's "a null prekey clears the pin" for it
        // (contract §8), so no profile can strand our DMs to it on v1, which the lock refuses. A new prekey still replaces.
        val keepPrekey = stalePrekey || (locked && prekey == null)
        val name = TextLimits.cleanReceived(content.name, TextLimits.DISPLAY_NAME)
        // A blocked person's presentation is held like a stale one (ADR 2026-11.nsbf): nothing of their advertised photo
        // is adopted, screened or released here, and a row this profile creates starts as any first row does.
        val held = stalePresentation || blocked
        peers.upsert(
            base.copy(
                // Clean inbound too: our own cap and line rules only bound what we originate, not what a peer sends
                // (controls, bidi overrides and line breaks out, ADR 2026-10.2kfr). The signed frame stays verbatim.
                name = if (held) base.name else name,
                status = if (held) base.status else TextLimits.cleanReceived(content.status, TextLimits.STATUS),
                pubKey = pubKey,
                verified = existing?.verified ?: false,
                deviceTag = content.deviceTag ?: existing?.deviceTag,
                avatarHash =
                    if (held) {
                        base.avatarHash
                    } else {
                        resolveAvatarHash(advertised, avatarAdoptable(advertised), existing?.avatarHash)
                    },
                protoVersion = content.protoVersion ?: existing?.protoVersion,
                // Capabilities follow the presentation version, never the prekey watermark (ADR 2026-11.264w): they say
                // what the build that signed this profile does, so a frame older than the row's presentation — a
                // custodied or replayed profile from before an upgrade — must not take a bit back. The build republishes
                // its profile as an edit when its capabilities change, so every profile from before is strictly older.
                capabilities = capabilities,
                // Never regress: a stale-presentation frame still reaches here for its prekey, and must not
                // drag the presentation watermark backwards on its way through.
                updatedAt = maxOf(base.updatedAt, version),
                // The ratchet prekey rides its OWN watermark: adopt a verified one, and CLEAR the pin when
                // this (prekey-newer) profile carries none — the peer downgraded, and keeping a stale prekey
                // would black-hole v2 sends they can no longer open. Never for a locked peer ([keepPrekey]).
                prekeyId = if (keepPrekey) base.prekeyId else prekey?.id,
                prekeyPub = if (keepPrekey) base.prekeyPub else prekey?.let { b64(it.pub) },
                prekeySig = if (keepPrekey) base.prekeySig else prekey?.let { b64(it.sig) },
                // Advances even when this profile carried NO prekey — the downgrade case this column was
                // always documented to cover. Leaving it null there would reopen the ordering hole the split
                // exposed: a re-served older profile would look prekey-newer than the clear and re-pin a key
                // the peer has stopped serving, black-holing v2 sends exactly as a stale pin does.
                prekeyProfileAt = if (stalePrekey) base.prekeyProfileAt else version,
                // A presentation field: gated with name/status, never with the prekey. Absent on the wire
                // reads false, which is how a flip back to off arrives.
                openToChat = if (held) base.openToChat else content.openToChat,
                // The bound LoRa board: absent means unbound (or handed on), and clears. Ordered with the presentation but
                // not held by a block: it is attribution, and the block on a blocked contact's board post reads it.
                loraNode = if (stalePresentation) base.loraNode else content.loraNode,
                loraKey = if (stalePresentation) base.loraKey else content.loraKey,
                // Heard from now, stale presentation or not: a row this profile pins is never born quiet, which
                // would let the name-clash fade judge it before the metrics tick banks its stamp (ADR 2026-10.k8ge).
                lastSeenAt = maxOf(base.lastSeenAt, seenAt),
                // The photo this profile decided on, recorded at once under the presentation watermark, bytes or no bytes,
                // and whether or not its sender is blocked: it is not presentation, and the want and adoption sites read
                // the block (ADR 2026-11.4ckq). No photo advertised clears it.
                advertisedAvatar = if (stalePresentation) base.advertisedAvatar else advertised,
                advertisedKnown = if (stalePresentation) base.advertisedKnown else true,
                // The newest `pqkeys` version the peer names (contract §5), beside the bit it rides with, under the
                // presentation watermark; only climbs, as the bit is sticky.
                pqv = if (stalePresentation) base.pqv else newestPqv(base.pqv, content),
            ),
        )
        return StoredProfile.Applied(existing, haveAvatar, held, capabilities)
    }

    /**
     * The capabilities a profile row keeps (ADR 2026-11.d97g, the pqxdh contract §8): [announced] (the profile's, or the
     * row's when the profile is stale), with `CAP_PQ` kept once the row held it, and, for a [locked] peer, [LOCKED_BITS]
     * (the ratchet bits and, since revision 42, inline acks) kept too. No later profile clears them: a peer that published
     * post-quantum keys stays post-quantum here, and one this phone has locked can never be downgraded to v1 by a profile
     * without the bits.
     */
    private fun lockedCapabilities(
        announced: Long?,
        held: Long?,
        locked: Boolean,
    ): Long? {
        val heldBits = held ?: 0L
        val sticky = (heldBits and Protocol.CAP_PQ) or if (locked) heldBits and LOCKED_BITS else 0L
        return if (sticky == 0L) announced else (announced ?: 0L) or sticky
    }

    /** [content]'s `pqv` when it carries `CAP_PQ`, never below the row's [held] one; null while neither names one. */
    private fun newestPqv(
        held: Long?,
        content: ProfileContent,
    ): Long? {
        val named = content.pqv?.takeIf { (content.capabilities ?: 0L) and Protocol.CAP_PQ != 0L }
        return if (held == null || named == null) held ?: named else maxOf(held, named)
    }

    /**
     * Verifies a profile's ratchet [app.getknit.knit.mesh.protocol.PrekeyInfo] against the sender's
     * (already self-certified) bundle: the detached Ed25519 signature must cover
     * [RatchetCrypto.spkSigningBytes]. Returns null — treat as "no prekey" — on absence or any
     * verification failure; a bad signature must not block the rest of the profile.
     */
    private fun verifiedPrekey(
        content: ProfileContent,
        pubKey: String,
        senderId: String,
    ): app.getknit.knit.mesh.protocol.PrekeyInfo? {
        val prekey = content.prekey ?: return null
        val bundle = PublicKeyBundle.decode(pubKey) ?: return null
        val valid =
            MessageCrypto.verify(bundle, prekey.sig, RatchetCrypto.spkSigningBytes(prekey.id, prekey.pub)) &&
                prekey.pub.size == RatchetCrypto.KEY_BYTES
        if (!valid) {
            Log.w(TAG, "ignore prekey from $senderId: bad signature or shape")
            return null
        }
        // A signature proves the peer chose it, not that it is a key: a low-order point verifies, and every seal
        // against it throws (#172). Such a peer reads as having no prekey and gets v1.
        if (!RatchetCrypto.acceptsPublicKey(prekey.pub)) {
            Log.w(TAG, "ignore prekey from $senderId: X25519 refuses it")
            return null
        }
        return prekey
    }

    /**
     * Block-list continuity's condition: a nodeId is the hash of a keypair, so a blocked peer that regenerates its key
     * returns under a new nodeId. True when this peer's (key-independent) [deviceTag] is already blocked and [senderId]
     * is not yet — every other block check stays plain nodeId-based. [blockedIds] is the caller's read of the list.
     * Reads DataStore, so never inside a transaction.
     */
    private suspend fun caughtByDeviceTag(
        senderId: String,
        deviceTag: String?,
        blockedIds: Set<String>,
    ): Boolean = deviceTag != null && senderId !in blockedIds && deviceTag in settings.blockedDeviceTags.first()

    /** Block-list continuity's record: blocks the new [senderId] that [caughtByDeviceTag] caught under [deviceTag]. */
    private suspend fun applyDeviceTagBlockContinuity(
        senderId: String,
        deviceTag: String?,
    ) {
        settings.block(senderId, deviceTag)
    }

    /**
     * The block list moved while a profile was being written (ADR 2026-11.nsbf): [handleProfile] read it once, before the
     * row, and the block-list watch may have acted on the change before the row and its frame committed. A profile held as
     * a blocked one whose sender is unblocked now is re-applied, from the frame just kept; one applied for a sender blocked
     * now loses the face it may have just adopted. Both are idempotent beside the watch's own act.
     */
    private suspend fun settleBlockMovedMidProfile(
        senderId: String,
        heldAsBlocked: Boolean,
    ) {
        val blockedNow = senderId in settings.blockedNodeIds.first()
        when {
            heldAsBlocked && !blockedNow -> reapplyHeldProfile(senderId)
            !heldAsBlocked && blockedNow -> onBlocked(senderId)
        }
    }

    /**
     * A direct neighbor pushes its avatar to us (sendAvatarIfNeeded); a peer we only reach through a
     * relay won't, so pull its [advertised] avatar hop-by-hop over the same content-addressed exchange
     * that carries attachments. Attributed back to this peer in [adoptAdvertisedAvatar] on arrival.
     *
     * The fetch carries the photo ceiling ([FileIntake.MAX_AVATAR_BYTES], #234): the link that receives it keeps no
     * byte past it, and a hash refused over it is not asked for again, by this profile or the next.
     * A blocked person's photo is never wanted (ADR 2026-11.nsbf), whichever path asks, nor one screening refused while
     * filtering is on: its verdict is kept while the row advertises it (ADR 2026-11.4ckq).
     *
     * The owner is the row: [storeProfileRow] and [applySealedProfile] recorded the advertised hash before this runs, and
     * [adoptAdvertisedAvatar] reads it when the bytes land. A neighbour is still left to its push here; the database
     * re-arm asks it, alone, when the push did not land (`MeshManager.rewantMissingBlobs`).
     */
    private suspend fun pullRelayAvatarIfNeeded(
        senderId: String,
        advertised: String?,
        haveAvatar: Boolean,
    ) {
        if (advertised == null || blobExchange.refusedAsPhoto(advertised)) return
        if (senderId in settings.blockedNodeIds.first()) return
        if (!haveAvatar && transport.neighbors.value.none { it.nodeId == senderId } && !refusedImage(advertised)) {
            blobExchange.want(advertised, author = senderId, ceiling = FileIntake.MAX_AVATAR_BYTES, pushedBy = senderId)
        }
    }

    /**
     * The avatar hash to store for a peer from an inbound profile. [advertised] is what the profile
     * carries (null = the peer has no avatar):
     *  - adopt [advertised] once its blob is local and screening let it through ([adoptable], from
     *    [avatarAdoptable]);
     *  - null when the peer advertises no avatar — an explicit removal, since a set avatar always rides as
     *    a non-null hash and [handleProfile]'s last-writer-wins gate guarantees this profile is the newest
     *    state, so the clear propagates instead of clinging to the old photo;
     *  - otherwise keep [current] until the advertised (but not-yet-fetched) blob arrives, or for good while
     *    content filtering refuses it.
     */
    private fun resolveAvatarHash(
        advertised: String?,
        adoptable: Boolean,
        current: String?,
    ): String? =
        when {
            adoptable -> advertised
            advertised == null -> null
            else -> current
        }

    /**
     * Whether a profile may point its peer at the advertised avatar [hash] now: the bytes are held and, with
     * content filtering on, screening has not refused them — the avatar half of [groupPhotoDecision]'s rule.
     * Held alone is not enough (#109). A refused avatar's bytes can stay, pinned in custody by the sealed
     * profile whose cleartext names them, so [adoptAdvertisedAvatar]'s refusal does not delete them; and the
     * spool fetches from custody, so the bytes can land, screened, before any profile is applied and with no
     * owner for [adoptAdvertisedAvatar] to refuse. Either way the next profile carrying the hash finds it held.
     */
    private suspend fun avatarAdoptable(hash: String?): Boolean =
        hash != null && blobStore.has(hash) && !refusedImage(hash) && !releasedOverCeiling(hash)

    /**
     * Whether the held blob [hash] is longer than a profile photo may be ([FileIntake.MAX_AVATAR_BYTES], #234) — and
     * then it is released ([BlobRepository.deleteIfUnreferenced]; a message or a carried frame naming it keeps it) and
     * refused as a photo, for the session and in the database, so no profile and no re-arm wants it again. The fetch
     * made for a photo is capped already; this is the backstop for bytes that arrived any other way (an attachment's
     * fetch, a neighbour's pull, the spool).
     */
    private suspend fun releasedOverCeiling(hash: String): Boolean {
        val size = blobs.sizes(listOf(hash))[hash] ?: return false
        if (size <= FileIntake.MAX_AVATAR_BYTES) return false
        Log.w(TAG, "avatar ${hash.take(ID_CHARS)} held at ${size}B, over the photo ceiling; not adopted")
        metrics.onAvatarOverCeiling()
        blobExchange.refuseAsPhoto(hash)
        // Kept past the session too (ADR 2026-11.4ckq): the database re-arm asks for every advertised photo whose bytes
        // are not held, and would fetch it again after every restart.
        blobs.refuseAsPhoto(hash, size)
        blobs.deleteIfUnreferenced(hash)
        return true
    }

    /**
     * Whether screening refused [hash] while content filtering is on. The setting gates receive-side hiding
     * only — the scan runs and caches its verdict regardless — so with it off a flagged image is shown.
     */
    private suspend fun refusedImage(hash: String): Boolean =
        settings.contentFilteringEnabled.first() && imageScreening.isImageFlagged(hash)

    /**
     * A pulled blob just landed: point every peer whose newest profile advertises it, and who does not show it yet, at it
     * now that the bytes are local, and drop the face it replaced. The want is the row (ADR 2026-11.4ckq, as ADR
     * 2026-09.nxcq for a group): [PeerDao.awaitingAvatar] reads the advertised column, so a pull lost to a restart is
     * attributed as surely as one made this session, and a late arrival of a photo the row moved on from points nobody
     * back at it. A no-op for an attachment blob, which no peer advertises.
     *
     * A blocked owner is never pointed at it (ADR 2026-11.nsbf): a pull made before the block may land after it. When
     * every owner is blocked the bytes go unless something else names them. The block list is read here, outside the
     * transaction; [pointPeerAtAvatar] checks the column again inside it (#98).
     */
    private suspend fun adoptAdvertisedAvatar(hash: String) {
        val advertisedBy = peers.awaitingAvatar(hash).map { it.nodeId }
        if (advertisedBy.isEmpty()) return
        val blocked = settings.blockedNodeIds.first()
        val owners = advertisedBy.filter { it !in blocked }
        if (owners.isEmpty()) {
            blobs.deleteIfUnreferenced(hash)
            return
        }
        // Over the photo ceiling (#234): it came by a fetch that was not a photo's, or before the cap. Never a face.
        if (releasedOverCeiling(hash)) return
        // A pulled avatar is screened in MeshBlobStore.ingest, on either plane — it holds no message row, so
        // nothing local can claim it is audio and the screen always runs (knit/knit-next#30 closed the
        // header-mime skip that let a serving peer suppress it; #109 the spool's bare insert). With content
        // filtering on, don't adopt it if flagged explicit (the setting gates receive-side hiding, so off →
        // adopt anyway). The bytes go and the verdict stays ([BlobRepository.dropRefusedFace]), so no re-arm fetches it
        // again while the row advertises it; the bytes may stay if the sealed profile that named them pins them in
        // custody, which is why the profile writers ask [avatarAdoptable], not only whether the blob is held.
        if (refusedImage(hash)) {
            blobs.dropRefusedFace(hash)
            return
        }
        owners.forEach { nodeId ->
            pointPeerAtAvatar(nodeId, hash, FaceGate.Advertised)?.let { blobs.deleteIfUnreferenced(it) }
        }
    }

    /** Which rows [pointPeerAtAvatar] may point at a hash, read inside its transaction (ADR 2026-11.4ckq). */
    private enum class FaceGate {
        /** Only a row whose advertised photo is the hash: a pulled photo, adopted by the rows that decided on it. */
        Advertised,

        /**
         * A neighbour's push: a missing row is created, and a row is pointed at the hash when it advertises it or its
         * advertised photo is not known yet. A row that advertises another photo, or none, keeps its face, and the bytes
         * stay for the profile naming them to find held (#253).
         */
        Pushed,

        /** Whatever the row advertises: the owed face of an unblock (ADR 2026-11.nsbf), which the held frame decided. */
        Any,
    }

    /**
     * Points [nodeId]'s row at the now-local avatar [hash] and returns the hash it replaced, for the caller to
     * reclaim after the commit (null when nothing was replaced). [gate] says which rows may take it, checked against
     * the row as it stands inside the transaction ([FaceGate]); only [FaceGate.Pushed] creates a missing row (a pushed
     * avatar can outrun the profile that pins its sender).
     *
     * The read and the write share one write transaction (#98). The profile writers run on the router's
     * collector while these run on the files path, and a photo change sends both at once: a row read outside
     * the lock and written back whole reverts a profile that landed in between — name, version, prekey pin — and a
     * gate read outside it could point a face at a photo the row has just moved on from.
     *
     * The block list is not in that transaction (DataStore cannot join it): each caller read it before, and a block whose
     * clear ran between that read and this write would be undone for good (#289). So a write is settled after its commit,
     * as the profile writers settle theirs ([settleBlockMovedMidProfile]): the list is read again and a person blocked
     * by now is cleared. A block landing after that read is the block-list watch's own to clear, after this write.
     */
    private suspend fun pointPeerAtAvatar(
        nodeId: String,
        hash: String,
        gate: FaceGate,
    ): String? {
        var wrote = false
        val replaced =
            db.withWriteTransaction {
                val found = peers.find(nodeId)
                val peer = found ?: if (gate == FaceGate.Pushed) PeerEntity(nodeId) else return@withWriteTransaction null
                val takes =
                    when (gate) {
                        FaceGate.Advertised -> peer.advertisedAvatar == hash
                        FaceGate.Pushed -> found == null || !peer.advertisedKnown || peer.advertisedAvatar == hash
                        FaceGate.Any -> true
                    }
                if (!takes || peer.avatarHash == hash) return@withWriteTransaction null
                // Every caller means the bytes are here, and they may have gone since it looked (#269): a second adoption of
                // one landing after the first released it over the photo ceiling, or the start's orphan collection (#256). A
                // face is written only with its bytes held, read in the same transaction as the write.
                if (!blobStore.has(hash)) return@withWriteTransaction null
                peers.upsert(peer.copy(avatarHash = hash))
                wrote = true
                peer.avatarHash
            }
        if (wrote) {
            Log.i(TAG, "face ${hash.take(ID_CHARS)}… of ${nodeId.take(ID_CHARS)} ($gate)")
            if (nodeId in settings.blockedNodeIds.first()) onBlocked(nodeId)
        }
        return replaced
    }

    /**
     * Ingests a direct neighbor's pushed avatar into the encrypted blob store, points the peer row at
     * it by [hash] when the row may take it ([FaceGate.Pushed]), deletes the decrypted staging copy, and
     * garbage-collects the peer's previous blob. A push whose hash the row does not advertise keeps its bytes and moves
     * no face: it is either older than the profile the row holds or newer than it, and in the second case the profile
     * naming it finds it held ([avatarAdoptable]) — the #253 order (a push, then an older rename's profile that clears
     * the face, then the photo's) settles without a second transfer.
     */
    suspend fun onAvatarReceived(
        nodeId: String,
        hash: String,
        mime: String,
        srcPath: String,
    ) {
        // A blocked person's push is refused before anything of it is kept (ADR 2026-11.nsbf): no bytes, no row.
        if (nodeId in settings.blockedNodeIds.first()) {
            Log.i(TAG, "Dropping avatar from ${nodeId.take(ID_CHARS)}: blocked")
            File(srcPath).delete()
            return
        }
        // The link already kept no more than the photo ceiling (#234); checked again before the whole file is read.
        if (File(srcPath).length() > FileIntake.MAX_AVATAR_BYTES) {
            Log.w(TAG, "Dropping avatar from $nodeId: over the photo ceiling")
            metrics.onAvatarOverCeiling()
            File(srcPath).delete()
            return
        }
        val bytes = runCatching { File(srcPath).readBytes() }.getOrNull() ?: return
        // [hash] is the peer's claimed content address. Verify the bytes hash to it before storing, so a
        // neighbor can't push arbitrary bytes under another avatar's address (content-address spoofing).
        if (!isValidBlobHash(hash) || sha256Hex(bytes) != hash) {
            Log.w(TAG, "Dropping avatar from $nodeId: bytes do not match claimed hash")
            File(srcPath).delete()
            return
        }
        // Screened before it is stored, as MeshBlobStore.ingest does: a profile writer that finds the bytes
        // held must find their verdict too, or it adopts an avatar this push is about to refuse.
        imageScreening.screenImage(hash, bytes)
        blobs.insertArrived(hash, mime, bytes)
        File(srcPath).delete()
        // With content filtering on, don't adopt an explicit avatar: leave the peer on its monogram fallback and drop
        // the bytes, keeping the verdict so the re-arm never fetches it again while the row advertises it (the setting
        // gates receive-side hiding, so off → adopt anyway).
        if (refusedImage(hash)) {
            blobs.dropRefusedFace(hash)
            return
        }
        val replaced = pointPeerAtAvatar(nodeId, hash, FaceGate.Pushed)
        replaced?.let { blobs.deleteIfUnreferenced(it) }
        // Any other row that advertises this photo and lacks it — another peer showing the same picture — takes it too,
        // as from a pull: the bytes are here either way.
        adoptAdvertisedAvatar(hash)
    }

    /**
     * [nodeId] is blocked (ADR 2026-11.nsbf): their face draws as the monogram from now on, a landing transfer of their
     * photo is never adopted ([adoptAdvertisedAvatar] reads the block, the database re-arm skips them, and a landing that
     * read it before the block is cleared again after its write, [pointPeerAtAvatar], #289), and the bytes go
     * unless a message, a group photo, another row or a carried frame names them ([BlobRepository.deleteIfUnreferenced];
     * an outbound serve streams from its own temp copy, so one in flight is not cut). Idempotent: `MeshManager`'s
     * block-list watch runs it on each block and its storage sweep on every blocked id still showing a face, whatever
     * path made the block. BlobExchange has no unwant, so a want already made stays until it lands or expires; the
     * adoption gate is what refuses it.
     */
    internal suspend fun onBlocked(nodeId: String) {
        // A blocked peer is no longer locked: no owed downgrade reset goes to it (the stage 3 security review, #329's shape).
        forgetOwedDowngrades(nodeId)
        // Nothing of theirs is delivered while blocked, so an edit of theirs waiting for its original goes (ADR 2026-12.awwd).
        val _ = pendingEdits.forgetSender(nodeId)
        val previous: String =
            db.withWriteTransaction {
                val peer = peers.find(nodeId) ?: return@withWriteTransaction null
                val face = peer.avatarHash ?: return@withWriteTransaction null
                peers.upsert(peer.copy(avatarHash = null))
                face
            } ?: return
        Log.i(TAG, "block cleared face ${previous.take(ID_CHARS)}… of ${nodeId.take(ID_CHARS)}")
        blobs.deleteIfUnreferenced(previous)
    }

    /**
     * [nodeId] was unblocked (ADR 2026-11.nsbf): the profile frame this phone holds for them (`peer_profiles`) is
     * applied again for its presentation alone — name, status and flag — in the profile's own order, so an equal
     * version applies and an older one applies nothing. Nothing else of a delivery runs: no custody, fan-out, cache,
     * count, flush or parked release, and no notice for what changed during the block.
     *
     * The face follows the frame's advertised photo whether or not its presentation applied: the block cleared it, and
     * this frame is the only durable record of the photo they last advertised (the pull map is in memory, the row
     * holds only the adopted face). Bytes held and adoptable are the face at once — a block undone before they were
     * collected; otherwise the photo is wanted from any holder, the person too when they are a linked neighbour, whose
     * push memo already holds the hash and so will not push it again. A hash refused as a photo stays refused. With no
     * frame held it does nothing, and their next profile brings the rest.
     */
    internal suspend fun reapplyHeldProfile(nodeId: String) {
        if (nodeId in settings.blockedNodeIds.first()) return
        val (content, version) = heldProfile(nodeId) ?: return
        val advertised = content.avatarHash
        // Asked before the transaction: the screening verdict and the ceiling's release read DataStore.
        val adoptable = avatarAdoptable(advertised)
        val pinned = db.withWriteTransaction { reapplyRow(nodeId, content, version, adoptable) }
        if (!pinned || advertised == null || adoptable) return
        if (blobStore.has(advertised) || blobExchange.refusedAsPhoto(advertised)) return
        wantFace(nodeId, advertised)
        // Owed until it shows: this want lapses with the fetch TTL and a restart, and a linked neighbour never pushes it again.
        blockList.oweFace(nodeId, advertised)
    }

    /**
     * Wants [hash] as [nodeId]'s face, from any holder — the person alone while linked, since they push it ([BlobExchange.want]'s
     * `pushedBy`) — under the photo ceiling.
     */
    private suspend fun wantFace(
        nodeId: String,
        hash: String,
    ) {
        blobExchange.want(hash, author = nodeId, ceiling = FileIntake.MAX_AVATAR_BYTES, pushedBy = nodeId)
    }

    /**
     * Re-wants every face an unblock still owes ([BlockListState.owedFaces], ADR 2026-11.nsbf), and settles each that no
     * longer stands: the person is blocked again or gone, their face shows (this hash, or another a newer profile brought),
     * the profile they hold now advertises a different photo, or the hash is refused as a photo. Held bytes are adopted
     * here (a landing whose row's advertised photo was not this one, or not known yet). Run on every database re-arm —
     * the tick, a link-up, the start — so the restore outlives the fetch TTL, a restart and a mesh stopped at the unblock.
     */
    internal suspend fun rewantOwedFaces() {
        val owed = blockList.owedFaces.first()
        if (owed.isEmpty()) return
        val blocked = settings.blockedNodeIds.first()
        for (entry in owed) {
            val nodeId = entry.substringBefore(' ')
            val hash = entry.substringAfter(' ')
            val row = peers.find(nodeId)
            // A face naming the owed hash whose bytes are gone is not shown either (#256: the start-up collection took them
            // between the insert and the adoption, and the face draws the monogram): still owed. Any other face is a
            // newer profile's, and settles it.
            val shown = row?.avatarHash?.let { it != hash || blobStore.has(hash) } == true
            val stands =
                nodeId !in blocked && row != null && !shown &&
                    heldProfile(nodeId)?.first?.avatarHash == hash && !blobExchange.refusedAsPhoto(hash)
            when {
                !stands -> {
                    blockList.settleFace(entry)
                }

                blobStore.has(hash) -> {
                    if (avatarAdoptable(hash)) pointPeerAtAvatar(nodeId, hash, FaceGate.Any)
                    blockList.settleFace(entry)
                }

                else -> {
                    wantFace(nodeId, hash)
                }
            }
        }
    }

    /**
     * Fills the advertised photo of every row that does not know it yet from the profile frame held for it (ADR
     * 2026-11.4ckq): the rows from before DB v30, once. A frame as new as the row's presentation is what the row applied,
     * so its photo is the decided one; a row a newer sealed profile moved past keeps it unknown until its next profile.
     * Never from the shown face, which would mark exactly the stranded faces as settled. Read before the transaction,
     * checked again inside it. Run at each mesh start, before the database re-arm.
     */
    internal suspend fun backfillAdvertisedAvatars() {
        var filled = 0
        for (nodeId in peers.advertisedUnknown()) {
            val (content, version) = heldProfile(nodeId) ?: continue
            val wrote =
                db.withWriteTransaction {
                    val row = peers.find(nodeId) ?: return@withWriteTransaction false
                    if (row.advertisedKnown || row.pubKey != content.pubKey || version < row.updatedAt) return@withWriteTransaction false
                    peers.upsert(row.copy(advertisedAvatar = content.avatarHash, advertisedKnown = true))
                    true
                }
            if (wrote) filled++
        }
        if (filled > 0) Log.i(TAG, "advertised photo read from the held profile for $filled peers")
    }

    /** The profile held for [nodeId] (`peer_profiles`) with its version, or null when none is held or it is not theirs. */
    private suspend fun heldProfile(nodeId: String): Pair<ProfileContent, Long>? {
        val wire = peers.profileFrame(nodeId) ?: return null
        val env = WireCodec.decodeEnvelope(wire.signed)?.takeIf { it.type == FrameType.PROFILE && it.senderId == nodeId }
        val content = env?.let { WireCodec.decodeChecked<ProfileContent>(it.payload) } ?: return null
        val pubKey = content.pubKey ?: return null
        if (NodeId.fromPublicKeyBundle(pubKey) != nodeId) return null
        return content to clampFuture(content.version ?: env.sentAt)
    }

    /**
     * [reapplyHeldProfile]'s row write, inside its transaction: the presentation and the advertised photo when [version]
     * is not older than the row's, and the face from [content]'s photo either way. False when no row pins the frame's key.
     */
    private suspend fun reapplyRow(
        nodeId: String,
        content: ProfileContent,
        version: Long,
        adoptable: Boolean,
    ): Boolean {
        val row = peers.find(nodeId) ?: return false
        if (row.pubKey != content.pubKey) return false
        val advertised = content.avatarHash
        val applies = version >= row.updatedAt
        val face =
            when {
                applies -> resolveAvatarHash(advertised, adoptable, row.avatarHash)
                adoptable -> advertised
                else -> row.avatarHash
            }
        peers.upsert(
            if (applies) {
                row.copy(
                    name = TextLimits.cleanReceived(content.name, TextLimits.DISPLAY_NAME),
                    status = TextLimits.cleanReceived(content.status, TextLimits.STATUS),
                    avatarHash = face,
                    openToChat = content.openToChat,
                    updatedAt = maxOf(row.updatedAt, version),
                    // The frame's decided photo, under the same watermark as the cleartext writer (ADR 2026-11.4ckq).
                    advertisedAvatar = advertised,
                    advertisedKnown = true,
                )
            } else {
                row.copy(avatarHash = face)
            },
        )
        return true
    }

    /**
     * A held attachment and a message row naming it have just met, in whichever order they arrived: the bytes
     * after the row ([onObtained]) or the row after the bytes (`deliverChat`'s already-held branch). Everything
     * this phone derives from an attachment's bytes for its row runs here, so a hook added for one order cannot
     * be missed by the other (#132 was the voice note's, missing from the second). [key] and [mime] are the
     * row's — the frame's own on delivery, any stored row's on arrival.
     *
     * Screening is here because [MeshBlobStore.ingest] only ever sees the stored ciphertext of an encrypted
     * attachment, so this is where receive-side image moderation actually runs for DM/group attachments. The key
     * is also what tells [MeshBlobStore.ingest] a voice note is genuinely sealed and so worth skipping; a key-less
     * blob is plaintext and is screened there whatever mime claims it is. Each hook is a no-op for a hash that is
     * not its kind, and for a blob no row claims (a relayed attachment, an avatar): [mime] is then null.
     */
    private suspend fun describeHeldAttachment(
        hash: String,
        key: String?,
        mime: String?,
    ) {
        screenHeldAttachment(hash, key, mime)
        deriveVoiceMeta(hash, key, mime)
        deriveVideoMeta(hash, key, mime)
        deriveImageShape(hash, key, mime)
        identities.notePlain(hash)
    }

    /**
     * Shows a key-less attachment — a room post, or a forward of one — from a sealed copy this phone already holds,
     * when the frame's [author] was party to the conversation it came through (ADR 2026-10.mptm, and
     * [AttachmentIdentities.localCopy] for why only then). The copy enters through [MeshBlobStore.ingest] like any
     * arrival, so it is screened before it is held (#109), and the obtained hook runs as it would after a pull.
     * False — pull it — when there is no such copy.
     */
    private suspend fun copyFromOwnStore(
        hash: String,
        author: String,
    ): Boolean {
        if (blobStore.storing(hash)) return true // the other door (delivery or custody) is copying it right now
        val (bytes, mime) = identities.localCopy(hash, author) ?: return false
        blobStore.ingest(hash, mime, bytes)
        onObtained(hash)
        return true
    }

    /**
     * Screens a held attachment whose row we now have, caching the verdict under the stored [hash] — the same
     * key the chat UI's flagged set uses, so a flagged attachment hides behind a tap-to-reveal. With a base64
     * [key] the stored blob is ciphertext: it is decrypted here and the plaintext screened by [mime] (a picture
     * as an image; a link-preview card as a card, picture and text). Without a key only one shape needs this
     * path: a **room card** whose blob was relayed before its row arrived, which [MeshBlobStore.ingest]
     * could only screen as an image (a no-op on a container) — a plaintext image was screened there on arrival
     * and is left alone. A no-op when the blob isn't stored yet or decryption fails; the screening service is
     * idempotent per hash, so a repeat call is harmless, and it always caches a verdict (the content-filtering
     * setting gates only the receive-side hiding at display time, not the scan).
     */
    private suspend fun screenHeldAttachment(
        hash: String?,
        key: String?,
        mime: String?,
    ) {
        if (hash == null) return
        val stored = blobs.bytes(hash) ?: return
        val plain =
            when {
                key != null -> AttachmentCrypto.open(stored, b64d(key)) ?: return

                mime == LinkPreviewBlob.MIME -> stored

                // A room video whose bytes landed before any row named it was tried as a picture there and got no
                // verdict; now the row says what it is (ADR 2026-10.hmfe). Idempotent per hash, like the others.
                VideoAttachment.isVideo(mime) -> stored

                else -> return
            }
        imageScreening.screenAttachment(hash, plain, mime, isRoom = key == null)
    }

    /**
     * If the row names a held blob as a **voice note** ([mime]), derive its playing time and waveform from the
     * audio and record them on every row that references it. This is the receiving half of a deliberate
     * symmetry — the sender derives the same two values from the same bytes at ingest, using the same
     * [VoiceAudio] implementation, so the two ends agree by construction and neither value ever has to ride the
     * wire (see `docs/WIRE_COMPAT.md`).
     *
     * Decrypts with [key] exactly as [screenHeldAttachment] does when the attachment is E2E; a plaintext blob is
     * described as-is. A no-op for anything that isn't audio, and once every row naming it has its duration —
     * a re-served frame brings its held blob back here each time, and the description is a full decode. Never
     * throws — a waveform we couldn't compute is a flat bubble, not a dropped delivery, and `rules/mesh.md`
     * requires inbound handlers to stay silent on failure.
     */
    private suspend fun deriveVoiceMeta(
        hash: String,
        key: String?,
        mime: String?,
    ) {
        runCatching {
            if (!VoiceAudio.isVoice(mime) || !messages.voiceMetaWanted(hash)) return
            val stored = blobs.bytes(hash) ?: return
            val audio = if (key == null) stored else AttachmentCrypto.open(stored, b64d(key)) ?: return
            val described = VoiceAudio.describe(audio)
            if (described.isEmpty) return
            messages.setVoiceMeta(hash, described.durationMs, described.peaks)
        }.onFailure { Log.w(TAG, "voice metadata derivation failed: ${it.javaClass.simpleName}") }
    }

    /**
     * If the row names a held blob as a video ([mime]), read its duration and upright size off the bytes and record
     * them over the sender's claim on every row naming it (ADR 2026-10.hmfe) — "derive, don't carry" once the bytes
     * are here, as for a voice note. Decrypts with [key] as [deriveVoiceMeta] does. Never throws.
     */
    private suspend fun deriveVideoMeta(
        hash: String,
        key: String?,
        mime: String?,
    ) {
        runCatching {
            if (!VideoAttachment.isVideo(mime)) return
            val stored = blobs.bytes(hash) ?: return
            val video = if (key == null) stored else AttachmentCrypto.open(stored, b64d(key)) ?: return
            val meta = VideoFrames.meta(video) ?: return
            messages.setVideoMeta(hash, meta.durationMs, meta.width, meta.height)
        }.onFailure { Log.w(TAG, "video metadata derivation failed: ${it.javaClass.simpleName}") }
    }

    /**
     * If the row names a held blob as an image whose container can animate ([mime]), count its frames and read its
     * header, and mark every row that references it — the recipient's half of the "GIF" label ([AnimatedImage]) and
     * of a sticker's bubble-less look ([StickerShape], ADR 2026-11.rk6d), read off the same bytes the sender read at
     * ingest, so neither costs a wire field. Decrypts with [key] as [deriveVoiceMeta] does, once for both; a no-op for
     * anything else and a blob no row claims. Never throws: a GIF or a sticker we could not read is drawn as a photo,
     * not a dropped delivery.
     */
    private suspend fun deriveImageShape(
        hash: String,
        key: String?,
        mime: String?,
    ) {
        runCatching {
            if (mime !in AnimatedImage.ANIMATABLE_MIMES) return
            val stored = blobs.bytes(hash) ?: return
            val image = if (key == null) stored else AttachmentCrypto.open(stored, b64d(key)) ?: return
            if (AnimatedImage.isAnimated(image)) messages.markAttachmentAnimated(hash)
            if (StickerShape.isSticker(image)) messages.markAttachmentSticker(hash)
        }.onFailure { Log.w(TAG, "image shape check failed: ${it.javaClass.simpleName}") }
    }

    internal companion object {
        /** How many of our own queued MeshCore reactions' keys [noteOwnMeshcoreReaction] keeps: hours of the 30 s floor. */
        private const val OWN_MESHCORE_REACTIONS_MAX = 64

        /** How many albums' first notification [firstOfAlbum] remembers: far more than land at once. */
        private const val ALBUMS_NOTIFIED_MAX = 256

        private const val LOAD_FACTOR = 0.75f

        /** An Ed25519 signature's length: a `pqkeys` frame's `kem.sig` (the pqxdh contract §4, step 3). */
        private const val ED25519_SIG_BYTES = 64

        /**
         * The bits a locked peer's row keeps whatever a later profile says: the ratchet's and inline acks' (the pqxdh
         * contract §8, revision 42). Every build that can hold a post-quantum pin reads inline acks, so a profile without
         * the bit is a downgrade or a forgery, and clearing it would only move the delivered tick onto an extra sealed frame.
         */
        private const val LOCKED_BITS = Protocol.CAP_RATCHET or Protocol.CAP_CRYPTO_V3 or Protocol.CAP_INLINE_ACK

        /** Types a missing sender key never spends a key request on — see the comment in `verifyInbound`. */

        private val NO_KEY_REQUEST_TYPES =
            setOf(
                FrameType.KEY_REQ,
                // An unpinned sender's `pqkeys` asks for no key (ADR 2026-11.d97g, the pqxdh contract §4 step 1): strangers
                // get the flood alone, and a 9 kB frame must not buy a key request.
                FrameType.PQKEYS,
                FrameType.PROFILE,
                FrameType.TYPING,
                FrameType.COMMONS,
                FrameType.TALK,
                FrameType.LINK,
                FrameType.GROUP_CALL,
                FrameType.GROUP_TALK,
                FrameType.BLOB_HAVE,
                FrameType.BLOB_HAS,
                FrameType.BLOB_PROGRESS,
                FrameType.BLOB_CANCEL,
            )

        // Same tag as MeshManager on purpose: these inbound verify/drop log lines are grepped in field
        // diagnostics, so the extraction must not change them.
        private const val TAG = "MeshManager"

        /** Longest message or node id a quote may name; every id this protocol mints is far shorter. */
        private const val MAX_QUOTED_ID = 64

        /** Mentions an edit stores ([boundedEditMentions]): the bubble's own vouching bound. */
        private const val MAX_EDIT_MENTIONS = 16

        // How much of a frame id a log line names: enough to find it in a dump, no more.
        private const val ID_CHARS = 8

        /** Most acked ids applied from one sealed CTL_RECEIPT — 2× AckSync's send-side batch cap. */
        private const val MAX_RECEIPT_ACKS = 2 * AckSync.MAX_BATCH_ACKS

        /**
         * How often one member's rejoin may force our rekey ([rejoinRekeyDue]). Membership itself is never
         * floored — the rejoiner is back the moment their frame lands — only the epoch re-mint it triggers,
         * so the worst a leave/rejoin loop costs the roster is one mint and one seed fan-out an hour. A rejoin inside
         * it is sent our current seed instead, under the seed floor ([reconcileGroup]).
         */
        private const val REJOIN_REKEY_FLOOR_MS = 60 * 60_000L

        /** Threshold-one resets an hour toward peers kept only through a group, all of them together (§8, revision 16). */
        internal const val GROUP_ONLY_RESETS_PER_HOUR = 4

        // The downgrade refusals remembered to count once (F5): a refused frame's other copies come within custody's day.
        // Per sender, so one locked fork's flood evicts only its own (the stage 3 security review).
        private const val REFUSED_FRAME_SENDERS = 64
        private const val REFUSED_FRAMES_PER_SENDER = 32

        // The owed downgrade resets held at once, one per sender ([onDowngradeRefused]).
        private const val MAX_OWED_DOWNGRADES = 64

        // When a deferred downgrade reset may run again after a decline or while not ready: qerd's minute guard (the
        // receiver's floor) and the want's first ask both settle within it.
        internal const val DOWNGRADE_RETRY_MS = 60_000L

        /**
         * The v2 DM failures that feed the session-reset heuristic (ADR 023) — the ratchet outcomes that
         * can mean "this pair's state has diverged".
         *
         * BAD_HEADER is out because a malformed frame says nothing about our session. DUPLICATE is out as
         * of ADR 024: a consumed chain index is proof we *did* decrypt that index, so the frame is a
         * re-serve of our own delivered history, and a whole re-served backlog carries distinct ids that
         * walk straight past the distinct-frame rule. It was added as a proxy for the peer-restarted-its-
         * chain desync, which the three purge sites now fix at the source. RESET_FLOORED is out (ADR 2026-11.sfms): the peer
         * asked to re-root inside our floor, which says nothing is diverged; the frame is held and re-opened instead.
         */

        @VisibleForTesting
        internal val RESET_TRIGGERING_DROPS =
            setOf(
                DropReason.RATCHET_NO_SESSION,
                DropReason.RATCHET_EPOCH_GONE,
                DropReason.RATCHET_AEAD_FAIL,
            )
    }
}

/**
 * `meshPostRefusedByReason` key for a heard radio post whose resolved contact is blocked — the pipeline's own
 * reason, beside the transport's `PublicChannelPolicy.Refusal` names.
 */
internal const val MESH_POST_BLOCKED_CONTACT = "BLOCKED_CONTACT"
