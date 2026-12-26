package app.getknit.knit.ui.chat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.getknit.knit.BuildConfig
import app.getknit.knit.R
import app.getknit.knit.TextLimits
import app.getknit.knit.call.CallKind
import app.getknit.knit.call.CallManager
import app.getknit.knit.call.CallRefusal
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.LiveGroupCall
import app.getknit.knit.call.NoteStt
import app.getknit.knit.call.SttModelState
import app.getknit.knit.call.VoiceNoteSpeech
import app.getknit.knit.clampToUtf16
import app.getknit.knit.data.AttachmentIdentities
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.FileTypes
import app.getknit.knit.data.GallerySaver
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.LinkCardStore
import app.getknit.knit.data.LocalMessageDelete
import app.getknit.knit.data.MessageReceiptRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PHOTO_MAX_DIMENSION
import app.getknit.knit.data.PeerDirectory
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.PinOutcome
import app.getknit.knit.data.PinRepository
import app.getknit.knit.data.ReactionRepository
import app.getknit.knit.data.StickerRepository
import app.getknit.knit.data.StickerSaveOutcome
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.commons.CommonsEntity
import app.getknit.knit.data.commons.CommonsRepository
import app.getknit.knit.data.decodeWholeOriented
import app.getknit.knit.data.downscale
import app.getknit.knit.data.draft.Draft
import app.getknit.knit.data.draft.DraftRepository
import app.getknit.knit.data.emoji.RecentReactions
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.group.toGroupInfo
import app.getknit.knit.data.image.PreviewThumbs
import app.getknit.knit.data.message.CallRecord
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.EditRules
import app.getknit.knit.data.message.GroupFace
import app.getknit.knit.data.message.MentionStore
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.MessagePlace
import app.getknit.knit.data.message.PeerRename
import app.getknit.knit.data.message.QuoteLabels
import app.getknit.knit.data.message.StyleStore
import app.getknit.knit.data.message.TransferRecord
import app.getknit.knit.data.message.UpdateRequestRecord
import app.getknit.knit.data.message.album
import app.getknit.knit.data.message.groupFaces
import app.getknit.knit.data.message.groupTitle
import app.getknit.knit.data.message.hiddenByFilter
import app.getknit.knit.data.message.meshRoomChannel
import app.getknit.knit.data.message.newestOriginChannel
import app.getknit.knit.data.message.quoteHasAttachment
import app.getknit.knit.data.message.quoteSnippet
import app.getknit.knit.data.message.receivedPlane
import app.getknit.knit.data.message.writtenBy
import app.getknit.knit.data.reaction.ReactionEntity
import app.getknit.knit.data.relay.AttachmentRelay
import app.getknit.knit.data.relay.AttachmentWait
import app.getknit.knit.data.relay.FreeUploadOffer
import app.getknit.knit.data.relay.FreeUploads
import app.getknit.knit.data.relay.RelayFacts
import app.getknit.knit.data.relay.RelayPlane
import app.getknit.knit.data.relay.RelayReach
import app.getknit.knit.data.relay.attachmentReach
import app.getknit.knit.data.relay.attachmentWait
import app.getknit.knit.data.relay.lacksForwardSecrecy
import app.getknit.knit.data.relay.noticeFor
import app.getknit.knit.data.relay.photoFitBytes
import app.getknit.knit.data.relay.planeFor
import app.getknit.knit.data.relay.reachFor
import app.getknit.knit.data.settings.ChatMutes
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.data.sticker.HeldStickerPack
import app.getknit.knit.data.sticker.PackStickerItem
import app.getknit.knit.data.sticker.Sticker
import app.getknit.knit.data.sticker.StickerPackSource
import app.getknit.knit.data.video.VideoEncodePolicy
import app.getknit.knit.di.FACE_REDACTION_WIRED
import app.getknit.knit.di.TRANSLATE_WIRED
import app.getknit.knit.edit.ImageEdit
import app.getknit.knit.identity.Alias
import app.getknit.knit.identity.Identity
import app.getknit.knit.identity.PeerLabel
import app.getknit.knit.identity.displayNameFor
import app.getknit.knit.linkpreview.LinkPreviewPolicy
import app.getknit.knit.linkpreview.LinkPreviewService
import app.getknit.knit.location.GeoPoint
import app.getknit.knit.location.GeoUri
import app.getknit.knit.location.LocationFix
import app.getknit.knit.location.LocationFixPolicy
import app.getknit.knit.location.LocationPrecision
import app.getknit.knit.location.LocationSource
import app.getknit.knit.mesh.ArrivingFile
import app.getknit.knit.mesh.BluetoothFetchGate
import app.getknit.knit.mesh.EditOutcome
import app.getknit.knit.mesh.LoraRadioReached
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.MeshcoreMentions
import app.getknit.knit.mesh.MeshcoreQuotes
import app.getknit.knit.mesh.MeshcoreReactionOutcome
import app.getknit.knit.mesh.PublicPostOutcome
import app.getknit.knit.mesh.PublicPostRefusal
import app.getknit.knit.mesh.PublicPostReply
import app.getknit.knit.mesh.TransportHealth
import app.getknit.knit.mesh.TransportKind
import app.getknit.knit.mesh.lora.BoardKind
import app.getknit.knit.mesh.lora.LoraDirectBudget
import app.getknit.knit.mesh.lora.LoraFacts
import app.getknit.knit.mesh.lora.LoraPlane
import app.getknit.knit.mesh.lora.LoraSizeHint
import app.getknit.knit.mesh.lora.PublicPostPolicy
import app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle
import app.getknit.knit.mesh.lora.meshcore.MeshcoreTraits
import app.getknit.knit.mesh.meshNodeLabel
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.DeclaredLangs
import app.getknit.knit.mesh.protocol.LinkCard
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.StyleSpans
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.moderation.ImageScreeningService
import app.getknit.knit.notifications.ChatMuteHandle
import app.getknit.knit.notifications.MuteFor
import app.getknit.knit.notifications.Notifier
import app.getknit.knit.ptt.PttOffer
import app.getknit.knit.ptt.PttPins
import app.getknit.knit.redact.CoveredCopies
import app.getknit.knit.redact.FaceDetector
import app.getknit.knit.transfer.OfferOutcome
import app.getknit.knit.transfer.TransferManager
import app.getknit.knit.transfer.TransferRefusal
import app.getknit.knit.transfer.TransferState
import app.getknit.knit.translate.ChatTranslation
import app.getknit.knit.translate.ComposePolicy
import app.getknit.knit.translate.LanguageChoices
import app.getknit.knit.translate.LanguagePick
import app.getknit.knit.translate.MessageTranslation
import app.getknit.knit.translate.Resolution
import app.getknit.knit.translate.StoredTranslation
import app.getknit.knit.translate.TranslateDirection
import app.getknit.knit.translate.TranslateLang
import app.getknit.knit.translate.TranslateOutcome
import app.getknit.knit.translate.TranslateTarget
import app.getknit.knit.ui.call.GroupWalkieEntry
import app.getknit.knit.ui.edit.PhotoEditor
import app.getknit.knit.ui.meshcoreAuthorLine
import app.getknit.knit.ui.meshcoreNameClashes
import app.getknit.knit.ui.meshcoreRoomClashKeys
import app.getknit.knit.ui.radioRoomTitle
import app.getknit.knit.ui.redact.PhotoReview
import app.getknit.knit.ui.share.OutsideUris
import app.getknit.knit.ui.share.OwnFile
import app.getknit.knit.ui.translate.LanguageNames
import app.getknit.knit.ui.voice.VoicePhase
import app.getknit.knit.ui.voice.VoicePlayer
import app.getknit.knit.ui.voice.VoiceRecorder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.util.Locale

/** How far a received quote could be checked against the original it names (ADR 2026-10.gpa3). */
enum class QuoteState {
    /** Rebuilt from the original this phone held, or one of our own replies. */
    Verified,

    /** The original is not on this phone, so the quote is the sender's word for it. */
    Unverified,

    /**
     * The original is here but its author edited it since, and the quote holds the words the reply answered, which it no
     * longer has (ADR 2026-12.awwd's quote amendment): the sender's word for them, shown as quoted before an edit.
     */
    BeforeEdit,

    /** It names a message that is not what the quote claims — another author, another thread — or one of ours we do not hold. */
    Unavailable,
}

/**
 * A quote as the bubble draws it. [author] is the reader's own label for the quoted author's id — "You", a
 * contact's name, an alias — never the name the sender wrote, and blank when [state] is [QuoteState.Unavailable],
 * which shows nothing of the claim. [snippet] names every position by its label and never prints one (see
 * [quoteViewFor]).
 */
data class QuoteView(
    val messageId: String,
    val author: String,
    val snippet: String,
    val hasAttachment: Boolean,
    val state: QuoteState,
    // The quoted message was edited after it was quoted (ADR 2026-12.awwd), as far as the loaded window shows: the card
    // says so, since a reply's quote may now hold words the reply never answered, or ours the words it did.
    val edited: Boolean = false,
)

/**
 * Whether [group]'s thread offers its Mesh call (ADR 2026-11.ry36, docs/VOICE_CALLS.md C-3.15-2): at least one other
 * current member's pinned profile ([caps]) carries `CAP_GROUP_WALKIE`, and every other current member's `CAP_RATCHET`,
 * since a beacon is sealed on the group's sender-key ratchet only when every member can take it. Departed members do
 * not count; a group this phone left offers nothing.
 */
internal fun groupCallable(
    group: GroupEntity,
    me: String,
    caps: (String) -> Long?,
): Boolean {
    if (group.left) return false
    val departed = GroupMembersStore.decode(group.departed).toSet()
    val others = GroupMembersStore.decode(group.members).filter { it != me && it !in departed }

    fun carries(
        id: String,
        bit: Long,
    ) = (caps(id) ?: 0L) and bit != 0L
    return others.isNotEmpty() && others.all { carries(it, Protocol.CAP_RATCHET) } && others.any { carries(it, Protocol.CAP_GROUP_WALKIE) }
}

/**
 * The name the thread puts on a message's author, one rule for the bubbles and the pinned bar. A heard post's author is
 * the Meshtastic speaker ([origin]), never this phone, whose id sits in the sender column by convention: the contact
 * the speaker resolved to, else the name the radio heard, else the board's `!hex` label. Otherwise this phone's own
 * message reads [selfName] and anyone else's reads their directory label ([labelOf]).
 *
 * [selfName] is the caller's: the bubbles use the person's own display name where they set one, and the bar says
 * "You", as a chat list or a quote does.
 */
internal fun senderName(
    origin: MeshOrigin?,
    senderId: String,
    me: String?,
    selfName: String,
    labelOf: (nodeId: String) -> String,
): String =
    when {
        origin != null -> origin.peerId?.let(labelOf) ?: origin.name ?: origin.nodeLabel
        senderId == me -> selfName
        else -> labelOf(senderId)
    }

/**
 * What the bubble shows of [m]'s quote, or null when [m] is not a reply. Our own replies ([mine]) are trusted — we
 * quoted a row we held. Somebody else's is [QuoteState.Verified] only once the original was held and matched
 * ([MessageEntity.replyCheck]); a quote of one of **our** messages that was never matched is
 * [QuoteState.Unavailable] rather than unverified, because this phone holds everything it sent, so an absent
 * original was deleted, swept or never ours. [labelOf] names a node id the way the thread names its senders.
 *
 * The snippet names each `geo:` token by [locationLabel] through [GeoUri.describe], as every other line that names a
 * message does (#373). A verified or own snippet was built by `quoteSnippet`, which already did, so this leaves it as
 * it is.
 *
 * In the MeshCore room [meshcoreAuthor] names a quoted author, and the room's own rule applies ([meshcoreQuoteView]).
 */
internal fun quoteViewFor(
    m: MessageEntity,
    mine: Boolean,
    me: String?,
    selfLabel: String,
    locationLabel: String,
    meshcoreAuthor: ((name: String?) -> String)? = null,
    labelOf: (String) -> String,
): QuoteView? {
    val id = m.replyToId ?: return null
    if (meshcoreAuthor != null) return meshcoreQuoteView(m, id, mine, me, selfLabel, locationLabel, meshcoreAuthor)
    val authorId = m.replyToAuthorId.orEmpty()
    val state =
        when {
            mine -> QuoteState.Verified
            m.replyCheck == MessageEntity.REPLY_VERIFIED -> QuoteState.Verified
            m.replyCheck == MessageEntity.REPLY_MISMATCH -> QuoteState.Unavailable
            m.replyCheck == MessageEntity.REPLY_CLAIMED -> QuoteState.BeforeEdit
            authorId == me || authorId.isBlank() -> QuoteState.Unavailable
            else -> QuoteState.Unverified
        }
    if (state == QuoteState.Unavailable) return QuoteView(id, author = "", snippet = "", hasAttachment = false, state = state)
    return QuoteView(
        messageId = id,
        author = if (authorId == me) selfLabel else labelOf(authorId),
        snippet = GeoUri.describe(m.replyToSnippet.orEmpty(), locationLabel),
        hasAttachment = m.replyToHasAttachment,
        state = state,
    )
}

/**
 * A MeshCore room quote ([quoteViewFor]; ADR 2026-11.gsqu's 2026-12-05 amendment), whose author has no id: one of our own
 * posts reads [selfLabel], anyone else's is named by [author] over the name the row holds (the held post's for a placed
 * quote, the sender's token for one placed nowhere), which marks it as claimed and says "Unnamed" while the row is hidden.
 * Our own reply and a quote placed on a held post ([id] not empty) were rebuilt from a row this phone holds, so they read
 * [QuoteState.Verified]; one placed nowhere is the sender's word for it, [QuoteState.Unverified], and its empty [id]
 * jumps nowhere.
 */
private fun meshcoreQuoteView(
    m: MessageEntity,
    id: String,
    mine: Boolean,
    me: String?,
    selfLabel: String,
    locationLabel: String,
    author: (name: String?) -> String,
): QuoteView =
    QuoteView(
        messageId = id,
        author = if (me != null && m.replyToAuthorId == me) selfLabel else author(m.replyToAuthor),
        snippet = GeoUri.describe(m.replyToSnippet.orEmpty(), locationLabel),
        hasAttachment = m.replyToHasAttachment,
        state = if (mine || id.isNotEmpty()) QuoteState.Verified else QuoteState.Unverified,
    )

/**
 * The label a shared location's pin carries into the maps app the card opens: the author's public name, never the user's
 * nickname for them (ADR 2026-12.ak69), since the intent hands it to another app.
 */
internal fun ChatRow.locationPinLabel(): String = senderPublicName

/**
 * The quote a reply to this row puts on the wire. Its author is [ChatRow.senderPublicName], never the user's nickname for
 * them (ADR 2026-12.ak69). [meshcoreRoom] quotes a MeshCore post past its own leading `@[name]`.
 */
internal fun ChatRow.replyRef(
    meshcoreRoom: Boolean,
    labels: QuoteLabels,
): ReplyRef {
    val quoted = if (meshcoreRoom) MeshcoreQuotes.snippetText(body) else body
    return ReplyRef(
        messageId = id,
        // A heard post sits in our sender column by convention: never quoted as ours. A bridged room's quote never leaves
        // the phone.
        authorId = if (origin != null) "" else senderNodeId,
        author = senderPublicName,
        // The rule a recipient holding the original rebuilds it by.
        snippet =
            quoteSnippet(
                quoted,
                attachmentName,
                attachmentMime,
                attachmentAnimated,
                flagged = moderationFlagged,
                labels = labels,
            ),
        hasAttachment = quoteHasAttachment(attachmentHash, attachmentMime),
    )
}

data class ChatRow(
    val id: String,
    /**
     * In the MeshCore room, whether this post takes a MeshCore One reaction (ADR 2026-11.gsqu's 2026-11-21 amendment): it
     * carries a reaction tag, nothing hides it, and the name its token needs can ride one — ours on our own post, the
     * claimed name as this phone shows it on a heard one. True everywhere else; the screen's own room rules still apply.
     */
    val meshcoreReactable: Boolean = true,
    val body: String,
    val mine: Boolean,
    val senderName: String,
    val senderNodeId: String,
    // The ` (Alias)` suffix already inside [senderName] when another known peer shares the sender's name
    // (ADR 058), which the bubble draws muted — and the plain name for the screen's own words about the author. The
    // one sink that leaves the phone, the author snapshot a reply puts on the wire
    // ([app.getknit.knit.mesh.protocol.ReplyRef.author]), takes [senderPublicName].
    val senderDiscriminator: String? = null,
    val senderPlainName: String = senderName,
    // [senderPlainName] as everyone else knows the author: the public label's name, never the user's nickname for them
    // (ADR 2026-12.ak69). The author snapshot a reply puts on the wire is this one.
    val senderPublicName: String = senderPlainName,
    // True when this row's author is a Knit peer whose pinned key the local user confirmed out of band
    // ([app.getknit.knit.data.peer.PeerEntity.verified]), in a thread where the name above a bubble is the
    // only thing that says who wrote it — a group. A DM says it once in the header instead, and our own
    // rows never say it at all. Never set on a heard Meshtastic post: that shield is [MeshOrigin.verified]'s,
    // and it vouches for a radio rather than for a person.
    val senderVerified: Boolean = false,
    // A non-[MessageEntity.KIND_NORMAL] row is a status notice (e.g. [MessageEntity.KIND_MEMBER_LEFT]),
    // rendered as a centered line using [senderName] instead of a chat bubble.
    val kind: Int = MessageEntity.KIND_NORMAL,
    val avatarHash: String?,
    val sentAt: Long,
    // Someone else's DM filed at the time it was written from a later copy: when it reached this phone, by our clock, a
    // minute or more after [sentAt]. Its time line says both ([LateArrivalStamp]). Null on every other row.
    val arrivedAt: Long? = null,
    val received: Boolean,
    // The plane the receipt that flipped [received] arrived on, or a contact's direct link when one carried the file
    // ([shownPlane]); [DeliveryPlane.Internet] paints a globe beside the tick, a link two arrows. See [MessageEntity].
    val deliveredVia: DeliveryPlane = DeliveryPlane.Unknown,
    // How many of the group's other members have acked this message, out of how many there are. Both 0
    // outside a group send of ours — and [deliveredCount] is 0 for a message acked before this device
    // recorded ackers, which is what makes the tick fall back to a bare "Delivered" (see [deliveryLabel]).
    val deliveredCount: Int = 0,
    val recipientTotal: Int = 0,
    // How many of those members have read it (ADR 2026-11.z6jw); 0 outside a group send of ours, and while the
    // read-receipts setting is off.
    val readCount: Int = 0,
    // Read, for the tick: a DM of ours its recipient has read, or a group send of ours every current member has read.
    // Always false while the read-receipts setting is off (reciprocal: we show none when we send none).
    val read: Boolean = false,
    // Our DM's compact LoRa copy was acked by their own board and no receipt is back yet (ADR 040's 2026-10-31
    // amendment): the tick's middle state. Always false once [received], and outside a DM of ours.
    val radioReached: Boolean = false,
    // One of our MeshCore room posts that ended without (confirmed) airing (ADR 2026-11.gsqu's Stage 6 amendment):
    // [DeliveryStatus.NotSent] or [DeliveryStatus.Unconfirmed], which the tick shows instead of "sent". Null otherwise.
    val postEnded: DeliveryStatus? = null,
    // True when content filtering hides this message — the on-device text moderator flagged its body, or the
    // words it quotes (`MessageEntity.hiddenByFilter`); the bubble collapses it behind a tap-to-reveal instead
    // of showing the text outright.
    val moderationFlagged: Boolean = false,
    val attachmentHash: String? = null,
    val attachmentMime: String? = null,
    // More than one frame (a GIF): a quote of this message says "GIF" rather than "Photo".
    val attachmentAnimated: Boolean = false,
    // A sticker's shape, read off the bytes (ADR 2026-11.rk6d): with nothing beside it, drawn without a bubble
    // ([showsAsSticker]) and offered to the sticker tray.
    val attachmentSticker: Boolean = false,
    // The sticker's own name, the hash of its plaintext, which the tray saves it by: a sealed row's
    // `attachmentPlainHash` once its bytes have opened, a room post's own hash. Null on every other row.
    val stickerPlainHash: String? = null,
    // Base64 key for an end-to-end-encrypted attachment (null for plaintext/broadcast attachments);
    // passed to the image loader to decrypt the ciphertext blob before decoding.
    val attachmentKey: String? = null,
    // True once the attachment blob is present locally; false while it's still being pulled (the bubble
    // shows a loading placeholder). Only meaningful when [attachmentHash] is non-null.
    val attachmentReady: Boolean = false,
    // True when on-device screening flagged the attachment as explicit; the bubble blurs it behind a
    // tap-to-view. Only meaningful when [attachmentHash] is non-null.
    val attachmentFlagged: Boolean = false,
    // An arbitrary-file attachment's name and the byte count its sender declared (ADR 2026-09.qq2r). Both
    // null for an image or a voice note; a non-null [attachmentName] is what selects the file bubble.
    // [attachmentSize] is what the bubble shows until the bytes land — after that [attachmentBytes] is.
    val attachmentName: String? = null,
    val attachmentSize: Long? = null,
    // The stored blob's own length once it is here, which supersedes the sender's declared size.
    val attachmentBytes: Int? = null,
    // A received attachment over the user's "Ask before large Bluetooth downloads" limit, not yet tapped and not
    // held: its fetch rides Wi-Fi Aware only, and the bubble offers "Tap to download" while no bytes are arriving
    // (ADR 2026-10.js2p). [attachmentSize] is then the size the card shows.
    val attachmentAwaitsTap: Boolean = false,
    // Whether this attachment can cross the Internet-relay plane. Anything but [AttachmentRelay.Silent]
    // or [AttachmentRelay.Relayable] marks the bubble "nearby only" — a statement about *reach*, never
    // about delivery, which the ✓/✓✓ tick keeps to itself. Set only for our own sends; see the mapping
    // in [ChatViewModel].
    val attachmentRelay: AttachmentRelay = AttachmentRelay.Silent,
    // While the bytes are missing, whether the Internet plane can still bring them — the placeholder's
    // second line (work item 50). [AttachmentWait.Nearby] once they are here or when there is nothing to add.
    val attachmentWait: AttachmentWait = AttachmentWait.Nearby,
    // The decoded link-preview card when this attachment is one ([attachmentMime] is the card MIME), its blob
    // is here, it decoded, and — the receiver's guard against a card attached to a link it does not describe —
    // its link is one the body actually contains. Null until then: the bubble draws nothing for a card that
    // has not arrived, never a spinner, since the body's own link is already tappable.
    val linkCard: LinkCard? = null,
    // A short video's duration and upright size (the sender's until the bytes land, then the bytes' own) and its
    // poster, base64 as the row stores it (a String keeps this data class's value equality), with the poster's own
    // screening verdict: a flagged poster is drawn blurred like a flagged picture (ADR 2026-10.hmfe). All null for
    // anything but a video.
    val videoDurationMs: Long? = null,
    val videoWidth: Int? = null,
    val videoHeight: Int? = null,
    val videoPoster: String? = null,
    val posterFlagged: Boolean = false,
    // The ThumbHash the picture's message carried (ADR 2026-11.sv25), drawn until its bytes land: set only for a
    // received picture not yet held, under the row's own sender, and never where the picture itself would be hidden.
    val thumb: Thumb? = null,
    // The position this message carries as a `geo:` token in its body ([app.getknit.knit.location.GeoUri]),
    // parsed once here so the bubble draws a card in the token's place and the token itself stays out of
    // the text it shows. Null for every body without one — including a token that fails the grammar, which
    // is then just text.
    val location: GeoPoint? = null,
    // A voice note's playing time and waveform bars, both derived locally from the audio (never carried on
    // the wire — see [app.getknit.knit.data.VoiceAudio]). Null until the blob has arrived and been
    // described, which is why the bubble can render a length-less placeholder in the meantime.
    //
    // The bars stay in their stored Base64 form here rather than a decoded FloatArray: this is a data class,
    // and an array field would give it reference-identity equality, so every re-emission of the message list
    // would recompose every voice bubble on screen. The bubble decodes once, under `remember`.
    val voiceDurationMs: Int? = null,
    val voicePeaks: String? = null,
    // A voice note's words, written out on this phone on the person's tap (ADR 2026-10.am8d); null until then, empty
    // when the model heard no speech. Never on the wire.
    val voiceTranscript: String? = null,
    // The body translated on this phone at the reader's tap and kept on the row (ADR 2026-10.t2h6); null until then.
    val translation: StoredTranslation? = null,
    // The language its author declared the body is in, and the one they read (registry codes off the frame); null when
    // nothing was declared. Labels for the translation's priors and the composer's hint, never trusted beyond that.
    val bodyLang: String? = null,
    val authorReads: String? = null,
    // Every entry the row carries, as received: translation protects each one's span (`mentionRanges`).
    val mentions: List<Mention> = emptyList(),
    // The entries of [mentions] the bubble draws as mentions (`vouchedMentions`, ADR 2026-11.p6dk); the rest draw plain.
    val styledMentions: List<Mention> = emptyList(),
    // The sender's formatting over [body] (ADR 2026-10.p95v), canonical as the receiver stored it; the bubble draws
    // it ([bubbleStyles]), and every other surface reads the plain body.
    val styles: List<StyleSpan> = emptyList(),
    val reactions: List<ReactionSummary> = emptyList(),
    // The message this row quotes (Signal-style reply), or null when it isn't a reply: what the reader may be
    // shown of it, and how far it could be checked against the original (ADR 2026-10.gpa3). See [quoteViewFor].
    val quote: QuoteView? = null,
    // Set only on a post heard on the paired radio's channel, and the flag the bubble reads to render one
    // differently: a muted name, the provenance line, and an avatar that never opens a profile directly —
    // inert for a stranger, and for a resolved contact ([MeshOrigin.peerId]) a tap that opens the caveat
    // about the match first. The one exception is a match the radio's own signature verified
    // ([MeshOrigin.verified]), which is drawn like a Knit author's. Null on every ordinary row, including
    // our own.
    val origin: MeshOrigin? = null,
    // A direct-transfer record ([MessageEntity.KIND_FILE_TRANSFER]) as its card draws it — the row's facts
    // overlaid with live progress. Null on every other row; a row carrying one is a card, never a bubble.
    val transfer: TransferView? = null,
    // A call's record ([MessageEntity.KIND_CALL], §3.12), decoded. Null on every other row; a row carrying one is a
    // call line, never a bubble.
    val call: CallRecord? = null,
    // A group call's card ([call] with `group`): the names of the members seen in it other than this phone, as the
    // thread labels them.
    val callPeople: Map<String, String> = emptyMap(),
    // A contact's ask for this phone's Knit ([MessageEntity.KIND_APP_UPDATE_REQUEST], ADR 2026-11.29m7), decoded. Null
    // on every other row; a row carrying one is the newer phone's card, never a bubble.
    val updateRequest: UpdateRequestRecord? = null,
    // The transfer Send started for [updateRequest], folded into its card (foldAskedTransfers); null until then.
    val askedTransfer: TransferView? = null,
    // When its author last edited it (ADR 2026-12.awwd): the bubble says Edited beside the time; null when never edited.
    // [editId] names that edit, so a reveal given to the words before it does not carry over to new ones.
    val editedAt: Long? = null,
    val editId: String? = null,
    // Our own message that [EditRules.canEdit] allows editing as the window was folded; the send side checks again.
    val editable: Boolean = false,
    // The album this picture was sent in (ADR 2026-12.tpnz): the thread folds a sender's rows naming one id into one grid
    // (`threadItems`). Null for anything sent alone, and for a picture drawn as a sticker, which is never a grid's tile.
    val album: Album? = null,
) {
    /**
     * Drawn as a sticker, without a bubble (ADR 2026-11.rk6d): the attachment has a sticker's shape, its bytes are here
     * and nothing hides it, and the message carries nothing beside it — no words, place, card or file name. A sticker
     * still arriving, hidden or captioned keeps the bubble.
     */
    val showsAsSticker: Boolean
        get() =
            attachmentSticker &&
                attachmentReady &&
                !attachmentFlagged &&
                !moderationFlagged &&
                body.isBlank() &&
                location == null &&
                linkCard == null &&
                attachmentName == null
}

/**
 * Who said a post on the radio channel, and how it reached this board — the render-time shape of
 * [MessageEntity]'s `origin*` columns.
 *
 * Everything here is **unauthenticated unless [signed] says otherwise**. A Meshtastic node number and name
 * are self-asserted on an open channel and are trivially spoofable, so [name] is a claim rather than an
 * identity and the UI must never let it look like a Knit peer — and that includes [peerId]: a contact
 * resolved by node number is a match against a self-asserted profile field, so the bubble wears their name
 * and face but keeps the unverified styling, and their avatar reaches that profile only through the caveat.
 * [MeshSignature.CONTACT] is the one state Knit vouches for: the post carried the radio's XEdDSA signature
 * (Meshtastic 2.8) and it verified under the key that contact's own signed profile names, so the bubble
 * takes a Knit author's styling and a shield. Even then it is the *radio* that is proven, not the hands.
 */
data class MeshOrigin(
    /** The speaker's `!hex` id — the only stable handle a heard author has. */
    val nodeLabel: String,
    /** `User.long_name` if the board's NodeDB knew one, else null and the id stands alone. */
    val name: String?,
    /** The contact whose profile claimed the speaker's board when the post was heard, or null for a stranger. */
    val peerId: String?,
    val hops: Int?,
    /** Signal-to-noise at this board, in tenths of a dB. */
    val snrDeci: Int?,
    /** The post entered the mesh over an MQTT uplink, so it may have come from anywhere. */
    val viaMqtt: Boolean,
    /** What the post's signature proved at ingest; frozen on the row like [peerId]. */
    val signed: MeshSignature = MeshSignature.NONE,
    /**
     * A MeshCore room post (ADR 2026-11.gsqu's Stage 6 amendment): no node, no hops, no signature, never a contact —
     * [nodeLabel] is the name it came under (or "unnamed") and the colour key, never a `!hex` id.
     */
    val meshcore: Boolean = false,
    /**
     * The MeshCore name collides (by `NameKey`) with ours, our own board's or a known peer's (security N2): drawn with a
     * marker that says a name here is never theirs by being the same, and never with their styling or face.
     */
    val nameClash: Boolean = false,
) {
    /** The match is a verified one: the words came from the radio [peerId]'s own profile names. */
    val verified: Boolean get() = signed == MeshSignature.CONTACT
}

/**
 * What a heard post's XEdDSA signature proved — the render-time mirror of `MessageEntity.originSigned`,
 * decided once at ingest and frozen on the row. Only [CONTACT] changes how a post is drawn.
 */
enum class MeshSignature {
    /** No usable signature: unsigned (pre-2.8 firmware, or a post past the signature cliff), or nothing to check it against. */
    NONE,

    /** Our own board verified it against the key its NodeDB holds for the number: the radio that has been using it sent it. */
    BOARD,

    /** Verified on this phone under the key the matched contact's own signed profile advertises. */
    CONTACT,

    /** Signed, but not under the key the contact's profile names — some other radio is on their number. Drawn as a stranger. */
    MISMATCH,
    ;

    companion object {
        /** The row's `originSigned` value; anything a newer build might store reads as [NONE], never as trust. */
        fun fromRow(value: Int): MeshSignature =
            when (value) {
                MessageEntity.ORIGIN_SIGNED_BY_BOARD -> BOARD
                MessageEntity.ORIGIN_SIGNED_BY_CONTACT -> CONTACT
                MessageEntity.ORIGIN_SIGNATURE_MISMATCH -> MISMATCH
                else -> NONE
            }
    }
}

/**
 * One emoji's tally on a message: the [emoji], how many people reacted with it ([count]), and whether
 * the local user is one of them ([mine], to highlight the chip). Distinct emoji become distinct chips;
 * the UI shows the count only when it exceeds 1.
 */
data class ReactionSummary(
    val emoji: String,
    val count: Int,
    val mine: Boolean,
)

/**
 * A person who can be "@"-mentioned: a thread sender or group member, resolved to a name. [displayName] is
 * the label the picker inserts after the "@" — `Name (Alias)` when another known peer shares the name
 * (ADR 058), in which case [discriminator] is that suffix; [alias] is always shown beside the name in the
 * picker so the right person can be chosen, and matches the typed query too. [displayName] is always the peer's public
 * label, never the user's [nickname] (ADR 2026-12.ak69): what is inserted goes out in the message, and the nickname never
 * leaves the phone. The picker shows the nickname beside it, and it matches the query too.
 */
data class MentionCandidate(
    val nodeId: String,
    val displayName: String,
    val avatarHash: String?,
    val alias: String = Alias.aliasFor(nodeId),
    val discriminator: String? = null,
    val nickname: String? = null,
)

/** A peer currently shown as "typing" in this thread, resolved to a display [name] + [avatarHash] for the
 *  animated indicator row. */
data class TypingPeer(
    val nodeId: String,
    val name: String,
    val avatarHash: String?,
)

/**
 * A direct-transfer disclosure waiting to be read, and the tap it stands in front of: [transferId] is the
 * offer to accept once it is read, or null when the user was on their way to the file picker. Held rather
 * than re-derived because the sheet outlives the tap that raised it.
 */
data class TransferConsent(
    val incoming: Boolean,
    val transferId: String? = null,
    /** The offer being answered is a bundle of translation models (ADR 2026-11.ejn8), which is installed, not saved. */
    val models: Boolean = false,
)

/** One translation model this phone could send (ADR 2026-11.ejn8): a direction, its wire pin and its size. */
data class ModelChoice(
    val pin: Long,
    val from: TranslateLang,
    val to: TranslateLang,
    val bytes: Long,
)

/**
 * The direct-send sheet after the overflow item, where this phone holds translation models the peer can take (ADR
 * 2026-11.ejn8): first the choice between a file and models, then the model list.
 */
sealed interface DirectSendSheet {
    val models: List<ModelChoice>

    data class Choose(
        override val models: List<ModelChoice>,
    ) : DirectSendSheet

    data class PickModels(
        override val models: List<ModelChoice>,
    ) : DirectSendSheet
}

/**
 * One pinned message as the bar under the chat's title draws it (#42): who wrote it, named as the thread names them
 * ([senderName]), and its one-line [preview] by the chat list's rule ([messagePreview]), so a video reads "Video", a
 * photo "Photo" and words the content filter hides "Message hidden". Tapping it jumps to [messageId] through the
 * quote-jump path.
 */
data class PinnedView(
    val messageId: String,
    val author: String,
    val preview: String,
)

data class ChatUiState(
    val rows: List<ChatRow> = emptyList(),
    val neighborCount: Int = 0,
    // Radio health, so the connection header can distinguish "nobody nearby" from radios off/seized.
    val transportHealth: TransportHealth = TransportHealth.Healthy,
    val myNodeId: String = "",
    val mentionCandidates: List<MentionCandidate> = emptyList(),
    // What the picker's `@everyone` row mentions: the group's roster minus us and the blocked (see
    // [everyoneMentions]). Null in every thread but a group, and in a group with nobody else to mention.
    val everyoneMentions: List<Mention>? = null,
    // Conversation header: the room ([isRoom] true) or a 1:1 DM with [title]/[avatarHash] of the peer.
    val isRoom: Boolean = true,
    val title: String = "",
    // A group's title from its members alone, what a rename notice shows for a name that cleans to display-blank.
    val memberTitle: String = "",
    // The ` (Alias)` suffix already inside a DM's [title] when another known peer shares the name (ADR 058).
    val titleDiscriminator: String? = null,
    val avatarHash: String? = null,
    // True when this DM's peer is blocked, so the header offers "Unblock" instead of "Block".
    val isBlocked: Boolean = false,
    // True when this DM's peer has been key-verified (safety number / QR), to show a verified badge.
    val verified: Boolean = false,
    // True when this thread is a group chat; [memberCount] sizes the header subtitle. The header then
    // offers "Rename group" / "Leave group" instead of Block/Unblock.
    val isGroup: Boolean = false,
    val memberCount: Int = 0,
    // The other members a photo-less group's header avatar draws as a cluster (`groupFaces`, ADR
    // 2026-09.zapp); empty for a DM or a group with fewer than two others.
    val groupFaces: List<GroupFace> = emptyList(),
    // Peers currently typing in this thread, shown as an animated indicator above the input. Ephemeral
    // (TTL'd in the mesh layer) and best-effort; empty most of the time.
    val typingPeers: List<TypingPeer> = emptyList(),
    // Whether the Internet-relay plane covers this thread. Only [RelayReach.Room], [RelayReach.Pending]
    // and [RelayReach.NoForwardSecrecy] render anything — coverage is the happy path, and an outage is transient and
    // stays quiet. A room whose notice the user has dismissed reads [RelayReach.Silent] here, so this is
    // what to *show*, not what is true of the plane. See [noticeFor].
    val relayReach: RelayReach = RelayReach.Silent,
    // The Internet plane's whole-device state, for the connection header. Coarser than [relayReach] and
    // about a different thing: whether the plane is up at all, not whether it covers this thread.
    val relayPlane: RelayPlane = RelayPlane.Off,
    // Whether the dialog behind a file's "Not on relays" marker says a direct link can carry it too (ADR 2026-10.a5yj):
    // a DM whose peer's build takes links ([Protocol.CAP_INET_LINK]) while this phone's switch is on. The peer's own
    // switch can't be seen from here, so the dialog says the link needs it on too. A group's file never takes a link to
    // every member, so a group never says it.
    val relayDirectLinkNote: Boolean = false,
    // The LoRa plane's whole-device state, for the same header (the board glyph beside the cloud).
    val loraPlane: LoraPlane = LoraPlane.Off,
    // Whether the board alone can hear this DM's peer — the pinned notice under the header. See [loraReachFor].
    val loraReach: LoraReach = LoraReach.Silent,
    // Whether (and in which form) a draft here rides LoRa — sizes the composer's length hint. See [loraCarryFor].
    val loraCarry: LoraCarry = LoraCarry.None,
    // The bound board kind's compact-DM budget (`LoraFacts.directBudget`), which sizes the DM half of that hint.
    val loraDirectBudget: LoraDirectBudget = LoraDirectBudget.MESHTASTIC,
    // The bound board kind's one-packet room body (`LoraFacts.roomBodyBytes`), which sizes the room half of that hint.
    val loraRoomBudget: Int = LoraSizeHint.ROOM_BODY_BYTES,
    // Whether the Meshtastic room's composer may post from this device, and if not why ([publicPostGateFor]).
    // [PublicPostGate.Open] everywhere else, and as the seed — a send that beats the first emission is judged
    // by the board's own outcome rather than by a stale gate.
    val publicPostGate: PublicPostGate = PublicPostGate.Open,
    // Whether the composer shows its attach-a-file button (ADR 2026-09.qq2r) — everywhere except the
    // Nearby room, which
    // takes the refusal voice notes take: nothing on the device can screen a file, and the room floods
    // unencrypted to everyone in range.
    //
    // Deliberately NOT also gated on the recipient advertising [Protocol.CAP_FILES]. That bit only arrives
    // in a profile frame from a peer already running a build that has it, so hiding the item until then
    // made the whole feature invisible with no way to tell why — including on a fresh pair of devices where
    // one side has updated. The capability is enforced where it can explain itself instead, in
    // [ChatViewModel.attachFile].
    val canSendFile: Boolean = false,
    // Whether the top bar offers a live voice call (experimental, docs/VOICE_CALLS.md): a 1:1 thread in a build that
    // takes them, toward a peer whose pinned profile carries CAP_CALL (C-3.11-3). Unlike [canSendFile] it is gated on the
    // peer's bit: a build that gains one re-mints its profile at once ([MeshManager]'s custodyPresentsOtherThan), so the
    // bit is rarely stale, and a button that only ever answers "they can't take calls" is worse than none.
    // [ChatViewModel.startCall] still refuses with that line should a press race a profile.
    val canCall: Boolean = false,
    // Whether it offers a mesh call — a walkie-talkie over the mesh (docs/VOICE_CALLS.md §3.11) — in a build that runs
    // one, gated as [canCall] is. Where both are offered, which the top bar shows and which the overflow is
    // [ChatViewModel.meshCallFirst].
    val canMeshCall: Boolean = false,
    // True when this thread is the **Meshtastic room** — the paired radio's primary channel, mirrored into a
    // room on this phone. It is a public room like Nearby, and shares its glyph and its "no attachments"
    // refusal, but its authors are not Knit peers: no verified badge, nothing to tap through to, and a contact
    // it lines a post up with is still an unverified match. Distinct from [isRoom] because almost every rule
    // that reads that flag is really asking "is this Nearby", and answering yes here would put a stranger's
    // unauthenticated name wherever Knit shows a person it vouches for.
    val isBridged: Boolean = false,
    // True when this thread is a **commons** — a relay's private room (§7.4). A room with no typing cue, taking
    // what a group takes; its authors are pinned peers, so every bubble wears a real name and avatar and taps
    // through to a profile.
    val isCommons: Boolean = false,
    // True for a commons whose relay takes no attachments for it (S-7.4-5, [RelayFacts.textOnlyRooms]): the composer
    // offers text alone. False while that relay is down, when what it takes is not known.
    val commonsTextOnly: Boolean = false,
    // True for a commons its relay does not run ([RelayFacts.staleRooms]): the operator rotated the invite, so the
    // room has gone quiet for good, the thread says why, and nothing more can be posted, quoted or reacted there.
    val commonsStale: Boolean = false,
    // The UTF-8 bytes a post's words may occupy here, or null in every thread that is not the Meshtastic
    // room. A hard cap rather than the soft LoRa length hint: a Meshtastic frame carries one short line and
    // the transmit path trims a longer one without asking, so the field refuses the overflow while the
    // author can still choose what to cut. The whole line is the author's, since no name rides in front of
    // it (ADR 2026-09.9469).
    val publicPostBudget: Int? = null,
    // Whether the radio channel this room mirrors is keyed with the stock Meshtastic key everybody holds
    // ([LoraFacts.primaryKeyIsPublic]). It picks the wording of the standing notice and the composer hint —
    // "unencrypted" where the key is public, "not end-to-end encrypted" where the user set their own — so
    // the room never borrows the assurance the padlock gives every other thread. True where there is no
    // board to ask, which is the pessimistic half of the claim rather than the accurate one.
    val publicChannelKeyIsPublic: Boolean = true,
    // Whether a post here still needs the first-use disclosure. Read only by [isBridged] threads.
    val needsPublicConsent: Boolean = false,
    // True when this bridged room is the **MeshCore room** (ADR 2026-11.gsqu's Stage 6 amendment): its own copy wherever
    // the Meshtastic room's words do not fit (no signature, a name never verified, a board set up for Knit, its own sheet).
    val isMeshcoreRoom: Boolean = false,
    // The bound MeshCore board's own name, its owner's handle (ADR 2026-11.f4d3), cleaned for drawing: it goes on the front
    // of every post, so the MeshCore room's consent sheet and the composer's "Posting as" line name it (security B3). Null
    // outside that room, or while the board is away.
    val meshcoreBoardName: String? = null,
    // Whether [meshcoreBoardName] is a name the owner chose rather than Knit's `Knit abcd` default, byte for byte: a consent
    // given on a sheet that showed the default does not cover it, and accepting a sheet that showed it records so.
    val meshcoreBoardCustom: Boolean = false,
    // The board's name as raw bytes, from the same state that decided [needsPublicConsent]: what a post carries down to the
    // plane, which refuses it (`NAME_CHANGED`) if the board's name is no longer this one. Never prints.
    val meshcoreHandle: MeshcoreHandle? = null,
    // Whether that name, written by another app, breaks the postable rules (`MeshcoreNames.check`): a post is refused
    // before the sheet, as the plane would refuse it.
    val meshcoreNameUnpostable: Boolean = false,
    // Whether the bound MeshCore board may put where it is on the air (null: not read yet): the MeshCore room's consent sheet
    // says so unless it is known not to (ADR 2026-11.gsqu's Stage 7 amendment). Null outside that room.
    val meshcoreSharesPosition: Boolean? = null,
    // Whether the thread holds messages older than the loaded window, so the screen can draw a loading row
    // above the oldest bubble and ask for the next page as the reader reaches it. See [ChatWindow].
    val hasOlder: Boolean = false,
    // True only for the initial seed value (see [state]'s stateIn below), before the Room + DataStore +
    // mesh flows have all first-emitted. A long thread takes long enough to read and fold into rows that
    // the seed's empty list would otherwise render as "no messages yet" on a conversation that has
    // hundreds — so the screen shows a bubble skeleton for that gap instead. Defaults false so every real
    // combine emission — and the previews — render content; only the seed passes true.
    val isLoading: Boolean = false,
)

/**
 * The bound MeshCore board's name as the MeshCore room reads it off its plane's face (ADR 2026-11.f4d3): the raw [handle]
 * a post carries down to the plane, whether it is Knit's `Knit abcd` default for the board's key byte for byte
 * ([namedDefault]: a lookalike reads as chosen), and whether another app left it unpostable ([unpostable]). Its
 * [handle] never prints, so neither does this.
 */
data class MeshcoreNaming(
    val handle: MeshcoreHandle,
    val namedDefault: Boolean,
    val unpostable: Boolean,
)

/**
 * The chat thread's state and every action a bubble or the composer can take.
 *
 * `LargeClass` is suppressed because this class *is* one screen's surface: a single 5-way state combine
 * feeds one `ChatUiState`, and every action below mutates state that combine reads. What could leave has —
 * the row/quote labels, the file gate and the ingest-failure mapping are pure top-level functions in
 * `AttachmentLabels.kt`, and the reply snippet lives in `ReplyFormatting.kt`. What is left needs the same
 * repositories, the same `viewModelScope` and the same one-shot event channel; splitting it would mean two
 * owners of one screen's state, which is the shape `MeshtasticSession` avoids for the same reason.
 * `TooManyFunctions` for the same reason: each public function is one action on that one screen, and
 * `LongParameterList`: each constructor parameter is one collaborator Koin hands that screen.
 */
@Suppress("LargeClass", "LongParameterList", "TooManyFunctions")
class ChatViewModel(
    private val conversationId: String,
    private val messages: MessageRepository,
    private val groups: GroupRepository,
    private val peers: PeerRepository,
    private val reactions: ReactionRepository,
    private val receipts: MessageReceiptRepository,
    // Unsent composer text. App-scoped, not a field of this ViewModel: the write that keeps a draft is the
    // one started as the user leaves, which is exactly when this scope is being cancelled.
    private val drafts: DraftRepository,
    private val meshManager: MeshController,
    private val identity: Identity,
    private val settings: SettingsStore,
    private val notifier: Notifier,
    private val attachments: AttachmentStore,
    private val blobs: BlobRepository,
    imageScreening: ImageScreeningService,
    gallerySaver: GallerySaver,
    // App-scoped on purpose: any number of voice-note bubbles can be on screen and only one may sound, so
    // arbitration can't live in a per-screen ViewModel.
    private val voicePlayer: VoicePlayer,
    // The decoded link-preview cards, app-scoped like the blobs they come from: a card decoded for one thread
    // is the same card in another, and the image loader reads the same store for its picture.
    private val linkCards: LinkCardStore,
    // Fetches the card for a link in this composer's draft — the sender-side half of link previews, the only
    // half that ever touches the Internet, gated on the setting, the validated-Internet route and the audience.
    private val linkPreviews: LinkPreviewService,
    // Where "Send location" reads the device's position. Collected by the staged tile alone, between the pin
    // tap and the send — see [startLocation] — and by nothing else in the app.
    private val locationSource: LocationSource,
    // The facts flow, not the repository that produces it. Narrow on purpose: this ViewModel needs a
    // Flow<RelayFacts> and nothing else, and the production flow is an infinite poller — under a test's
    // virtual clock its `delay` is instant, so a test that drives this VM with `advanceUntilIdle()` could
    // never reach idle. Taking the flow lets a test supply a finite one.
    relayFacts: Flow<RelayFacts>,
    // The LoRa plane's facts, the same way (a pushed flow in production, but a test still supplies its own).
    loraFacts: Flow<LoraFacts>,
    // StaticFieldLeak: Koin hands every ViewModel the application context (`androidContext()`), never an Activity.
    @field:SuppressLint("StaticFieldLeak") private val context: Context,
    // Direct Wi-Fi transfers: the app-wide state machine whose live states overlay this thread's records.
    private val transfers: TransferManager,
    // The joined commons (docs/SPOOL_PROTOCOL.md §7.4): a room's name and members, for a commons thread.
    // Nullable and last so every existing test rig that builds this ViewModel positionally still compiles;
    // a plain parameter, because only the [publicIdentity] initializer reads it.
    commons: CommonsRepository? = null,
    // A save opens a sealed attachment, which is when an older one learns its plaintext name, so a forward of the
    // saved copy reuses the identity it came under (ADR 2026-10.mptm). Stateless; defaulted for every test rig.
    identities: AttachmentIdentities = AttachmentIdentities(messages, blobs),
    // Voice calls (experimental, di/CallWiring): null in a build that wires none, which hides the call button.
    private val calls: CallManager? = null,
    // Free accounts' notice (docs/VOICE_CALLS.md C-7.6-34): null where tickets are not wired, which shows none.
    private val freeUploads: FreeUploads? = null,
    // The Calls screen's "Prefer mesh calls" (C-3.11-3): on, [meshCallFirst] holds whatever the route says and a DM
    // offers only the calls its peer takes. A plain parameter, read by the initializers alone.
    preferMeshCalls: Flow<Boolean> = flowOf(false),
    // This phone's "Connect directly to contacts" switch, in a build that wires direct links (ADR 2026-10.a5yj): the
    // relay marker's dialog then says a link can carry what no relay takes ([ChatUiState.relayDirectLinkNote]). A plain
    // parameter, read by the initializers alone.
    directLinksOn: Flow<Boolean> = flowOf(false),
    // A voice note's text on tap (ADR 2026-10.am8d): null where speech is not wired, which draws no control.
    private val noteSpeech: VoiceNoteSpeech? = null,
    // The offline translation spike (ADR 2026-10.t2h6): null where it is not wired, which offers no Translate. A plain
    // parameter: the property below gates it on the constant.
    translation: ChatTranslation? = null,
    // Pinned messages (#42), local to this phone: null in a rig that wires none, which offers no Pin and draws no bar.
    private val pins: PinRepository? = null,
    // Delete-for-me, shared with the debug bridge's PURGE so the two cannot drift. Stateless; defaulted for every rig.
    private val localDelete: LocalMessageDelete = LocalMessageDelete(messages, reactions, receipts, blobs, pins),
    // Which URIs from another app (a share, a paste, a keyboard insert, a picker) may be read at all (#284, ADR
    // 2026-11.vdx4). No default: every rig names the rule it runs under, and an admit-all default would fail open.
    private val outsideUris: OutsideUris,
    // Each board kind's own facts (`LoraStatusRepository.perKind`): a bridged room is titled, gated and budgeted by its own
    // kind's, never the bound kind's aggregate (ADR 2026-11.gsqu's Stage 6 amendment, lora N5). Null, as in the test rigs,
    // reads [loraFacts] as its own kind's alone. A plain parameter, read by the initializers alone.
    loraRooms: Flow<Map<BoardKind, LoraFacts>>? = null,
    // Knit's default name for the claimed MeshCore board, `Knit xxxx` (`MeshcoreNames.forKey` over the claimed key), or null
    // with none known: the name-clash marker compares it beside the live handle (security N2), as the board carried it.
    meshcoreBoardName: Flow<String?> = flowOf(null),
    // The bound MeshCore board's live name off its plane's face (ADR 2026-11.f4d3), null while it is away: what the consent
    // sheet and the composer line show, what decides whether a consent still counts, and what a post carries.
    meshcoreNaming: Flow<MeshcoreNaming?> = flowOf(null),
    // Whether the bound MeshCore board may share where it is (`MeshcoreBoardFace.sharesPosition`), null while not read: the
    // MeshCore room's consent sheet says so, and asks again when a board that does was consented without that line.
    meshcoreSharesPosition: Flow<Boolean?> = flowOf(null),
    // Finds the faces a photo's review covers (ADR 2026-10.whkk): null in a rig that wires none, which still reviews
    // with every face the person's to cover, and in a build without face redaction (FACE_REDACTION_WIRED), which never
    // reviews at all.
    faces: FaceDetector? = null,
    // The chats the user muted (ADR 2026-11.sp7k): null in a rig that wires none, which offers no Mute.
    mutes: ChatMutes? = null,
    // Whether the push-to-talk button's voice notes go here (GitHub #71): null in a build or a rig without the button.
    private val pttPins: PttPins? = null,
    // The composer's sticker tray (ADR 2026-11.rk6d), local to this phone: null in a rig that wires none, which draws no
    // tray and offers no Save sticker.
    private val stickers: StickerRepository? = null,
    // The sticker packs other apps handed Knit (ADR 2026-12.xhy9): null in a rig that wires none, which shows no pack tab.
    private val stickerPacks: StickerPackSource? = null,
    // A group's Mesh call button and band (ADR 2026-11.ry36, `GROUP_WALKIE_WIRED`): it joins the
    // group's call. Null everywhere else, which offers a group no call.
    private val groupWalkie: GroupWalkieEntry? = null,
    // Builds the voice-note recorder, on first use. A plain parameter, read by [recorder]'s initializer alone; a test
    // hands in its own, since the real one opens the microphone.
    newRecorder: () -> VoiceRecorder = { VoiceRecorder(context) },
    // The thumbs messages carried, in memory (ADR 2026-11.sv25); null shows every arriving picture as before.
    previewThumbs: PreviewThumbs? = null,
    // The application's scope, for work the user has been told is done and that Back must not cut short: an album's
    // pictures on their way (ADR 2026-12.tpnz), a delete (#415's shape), an edited photo's copy on its way to the gallery.
    // Null in a rig that hands none, which runs it on this screen's scope.
    private val appScope: CoroutineScope? = null,
    // Where the photo editor renders and encodes an edit (`PhotoEditor.work`); a test hands in its scheduler's, so an
    // encode cannot still be running, off its clock, when it reads what the encode led to.
    editorWork: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    /** Where work that must outlive this screen runs: [appScope], else this screen's own scope in a rig. */
    private val outliving: CoroutineScope get() = appScope ?: viewModelScope

    /**
     * Set by every draft report, and cleared as an album's send begins ([routeAlbum]): whether the field was touched
     * since, so a refusal never puts the caption back over what the user typed or cleared. Main-thread-confined.
     */
    private var draftTouched = false

    /**
     * The draft an album's send took from the field, while its pictures go ([routeAlbum]), else null. The field still
     * holds it until the send ends, so a report of it then is the field re-reporting itself, never the user's edit.
     * Main-thread-confined.
     */
    private var inFlightCaption: Draft? = null

    /** Set once this screen's ViewModel is cleared, on the main thread: work still running for it has no screen to tell. */
    private var screenGone = false

    // Null by a constant in a build without translation (TRANSLATE_WIRED), so R8 drops every path that reads it.
    private val translation: ChatTranslation? = if (TRANSLATE_WIRED) translation else null

    /** This thread is the broadcast room (vs a 1:1 DM keyed by the peer's node id). */
    private val isRoom = conversationId == Conversations.NEARBY

    /**
     * This thread is a bridged board room — the Meshtastic room or the MeshCore room, a paired radio's public channel;
     * its authors are not peers ([Conversations.isBridgedRoom]).
     */
    private val isBridged = Conversations.isBridgedRoom(conversationId)

    /** The board kind whose channel this room mirrors ([bridgedBoardOf]); null in every other thread. */
    private val bridgedBoard = bridgedBoardOf(conversationId)

    /** This thread is the MeshCore room (ADR 2026-11.gsqu's Stage 6 amendment): every author a stranger, every name a claim. */
    private val isMeshcoreRoom = bridgedBoard == BoardKind.MESHCORE

    /**
     * This thread is a commons — a relay's private room (§7.4). A room like Nearby (addressed to nobody,
     * names on every bubble, text only) whose authors are pinned peers like a group's, so their names,
     * avatars and profiles are real; it has no roster to gate on, and its ticks take the group's route.
     */
    private val isCommons = Conversations.kindFor(conversationId) == ConversationKind.COMMONS

    private val myNodeId = MutableStateFlow<String?>(null)

    /** True while the chat is on screen; drives the read watermark below. */
    private val chatForeground = MutableStateFlow(false)

    /** Image staged in the input bar, ready to send with the next message (null when none). */
    private val _pendingAttachment = MutableStateFlow<AttachmentStore.Ingested?>(null)
    val pendingAttachment: StateFlow<AttachmentStore.Ingested?> = _pendingAttachment.asStateFlow()

    /**
     * The pictures staged as one album (ADR 2026-12.tpnz), in the order they will go: two or more, and empty otherwise.
     * While it holds any, [pendingAttachment] holds none: a picture already staged joins the album, and an album that
     * drops to one picture goes back to being that one picture.
     */
    private val _pendingAlbum = MutableStateFlow<List<AttachmentStore.Ingested>>(emptyList())
    val pendingAlbum: StateFlow<List<AttachmentStore.Ingested>> = _pendingAlbum.asStateFlow()

    // The picks still waiting on the Cover faces review, opened one at a time; each joins the album once it is covered.
    private val albumReviews = ArrayDeque<Uri>()

    // Where a sent album's id comes from: unpredictable, so the id a room post carries in the clear says nothing about the
    // sender's other albums or this phone (ADR 2026-12.tpnz).
    private val albumIds = SecureRandom()

    /** The composer's text as typed, fed by the screen so a link in it can grow a card. */
    private val draft = MutableStateFlow("")

    /**
     * What this thread's composer was left with last time, read once at construction. Held as a [Deferred]
     * because the screen has to *wait* for it: the composer reports its empty field the moment it composes,
     * and persisting that report before this read lands would erase the very draft it is fetching.
     */
    private val storedDraft: Deferred<Draft> = viewModelScope.async { drafts.load(conversationId) }

    /**
     * The text this thread's drafts row holds — or is scheduled to hold, since writes are debounced — and
     * null until the screen has taken [storedDraft] (see [consumeRestoredDraft]). Until then no draft report
     * is persisted, so a chat opened and left again before the read lands keeps what was in it.
     *
     * A report equal to it is not an edit. The composer's collectors cannot tell a keystroke from a
     * programmatic set, so the restore itself comes back through [onDraftChanged] — on whichever side of the
     * collector's start the read lands — and so does the fresh initial snapshot after a recomposition (a
     * rotation, a profile screen popped off the chat). Persisting either would re-stamp the row's `updatedAt`
     * and float `Draft: …` back over a message that landed after it. Main-thread-confined, like [dismissedUrl].
     */
    private var persisted: Draft? = null

    /**
     * The text [consumeRestoredDraft] handed to the composer, or [onDraftPutBack] put back in it, until the user types
     * past it. Read and cleared only by [onUserTyping], so the draft collector racing the typing one cannot change its
     * answer.
     */
    private var restored: String? = null

    /** Bumped when the draft is sent or a card dismissed, so a fetch still in flight cannot stage into the next draft. */
    private val draftEpoch = MutableStateFlow(0)

    /** Per-draft memory, main-thread-confined: the link whose card the user removed, and links that yielded none. */
    private var dismissedUrl: String? = null
    private val failedUrls = HashSet<String>()

    private val _linkPreviewLoading = MutableStateFlow(false)

    /** True while a card is being fetched for the draft; the composer shows a transient "Loading preview…" line. */
    val linkPreviewLoading: StateFlow<Boolean> = _linkPreviewLoading.asStateFlow()

    /**
     * Live state of an in-progress recording, or null when the mic is idle. [elapsedMs] drives the counter,
     * [amplitude] the level meter, and [locked] distinguishes hands-free recording (the user slid up) from
     * hold-to-talk, where letting go ends it. How long [phase] stays either side of recording is the media process's to
     * decide, and nothing said then is kept, so the composer must not say it is. While a note is finishing the composer
     * stays taken: a second recording, or anything attached, would otherwise replace it as it was staged.
     */
    data class VoiceRecording(
        val elapsedMs: Long,
        val amplitude: Float,
        val locked: Boolean,
        val phase: VoicePhase,
    ) {
        /** A finger may be on the mic, so its button must stay where it is. */
        val holdable: Boolean get() = !locked && phase != VoicePhase.Finishing

        /** Hands-free, so it takes a button to end it. */
        val stoppable: Boolean get() = locked && phase != VoicePhase.Finishing
    }

    private val _voiceRecording = MutableStateFlow<VoiceRecording?>(null)
    val voiceRecording: StateFlow<VoiceRecording?> = _voiceRecording.asStateFlow()

    /** Playback state of whichever voice note is loaded app-wide; a bubble matches it against its own hash. */
    val voicePlayback: StateFlow<VoicePlayer.Playback?> = voicePlayer.nowPlaying

    /**
     * What the voice bubbles may offer for their text (ADR 2026-10.am8d): null where speech is not wired or the Calls
     * screen's switch is off, which draws no control at all.
     */
    val voiceSpeech: StateFlow<VoiceSpeechView?> =
        noteSpeech
            ?.let { speech ->
                combine(speech.enabled, speech.model, speech.notes) { on, model, notes ->
                    if (on) VoiceSpeechView(model, notes, speech.modelBytes) else null
                }
            }?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
            ?: MutableStateFlow(null)

    // The note a download was started for: transcribed once the model is in, if this chat is still open.
    private var awaitingModel: Pair<String, String?>? = null

    init {
        noteSpeech?.let { speech ->
            viewModelScope.launch {
                speech.model.collect { state ->
                    if (state !is SttModelState.Ready) return@collect
                    val (hash, key) = awaitingModel ?: return@collect
                    awaitingModel = null
                    speech.transcribe(hash, key)
                }
            }
        }
    }

    /**
     * Transcribes the voice note under [hash] (opened with [key] when sealed). False when the model is not on the
     * phone, so the bubble offers its download instead.
     */
    fun transcribeVoice(
        hash: String,
        key: String?,
    ): Boolean {
        val speech = noteSpeech ?: return false
        if (speech.model.value !is SttModelState.Ready) return false
        speech.transcribe(hash, key)
        return true
    }

    /** Whether the model's download would ride a metered route now, for the offer to say so. */
    fun speechDownloadMetered(): Boolean = noteSpeech?.metered() == true

    /** Starts the speech model's download, then transcribes the note under [hash] once it is in. */
    fun downloadSpeechThenTranscribe(
        hash: String,
        key: String?,
    ) {
        val speech = noteSpeech ?: return
        awaitingModel = hash to key
        if (speech.model.value is SttModelState.Ready) {
            awaitingModel = null
            speech.transcribe(hash, key)
        } else if (speech.model.value !is SttModelState.Downloading) {
            speech.download()
        }
    }

    /**
     * The language this phone's reader wants translations in (ADR 2026-10.t2h6's 2026-10-29 and 2026-11-02
     * amendments, [ReaderLanguages]): the choice in Settings, else the system's list unless it is English, else what
     * they write. Read again each time a chat opens.
     */
    private val readerLanguage: StateFlow<TranslateLang?> =
        translation?.reader?.stateIn(viewModelScope, SharingStarted.Eagerly, null) ?: MutableStateFlow(null)

    /** Settings › Chats › Translation: off, no bubble, menu or composer offers translation and nothing is declared. */
    private val translationOn: StateFlow<Boolean> =
        translation?.let { settings.translationEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, false) }
            ?: MutableStateFlow(false)

    /**
     * What the bubbles show of translations (ADR 2026-10.t2h6), with Content filtering's switch for a flagged one: null
     * where translation is not wired, which offers no Translate.
     */
    val translateView: StateFlow<TranslateView?> =
        translation
            ?.let { t ->
                combine(t.translations, t.models, settings.contentFilteringEnabled, readerLanguage, translationOn) {
                    done,
                    models,
                    filterOn,
                    reader,
                    on,
                    ->
                    // Off in Settings: null, as in a build without translation, so nothing is drawn or offered.
                    if (on) TranslateView(done, models, filterOn, reader) else null
                }
            }?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
            ?: MutableStateFlow(null)

    /** A message whose language the reader is asked for, and the languages offered, likeliest first. */
    data class TranslateAsk(
        val row: ChatRow,
        val choices: List<TranslateLang>,
    )

    private val _translateAsk = MutableStateFlow<TranslateAsk?>(null)

    /** The message whose language the reader is asked for: the identifier could not tell, or guessed wrong. */
    val translateAsk: StateFlow<TranslateAsk?> = _translateAsk.asStateFlow()

    // What each message's language was resolved to on this chat's screen, by message id: the Translate offer resolves
    // it when the menu opens, and the tap that follows reuses it.
    private val resolutions = mutableMapOf<String, Resolution>()

    // Translations a download was started for, by direction: run once that model is in, if this chat is still open.
    private val awaitingTranslation = mutableMapOf<TranslateDirection, MutableList<ChatRow>>()

    // Which rows' language a prior guessed rather than the words read, kept across a model's download.
    private val guessedRows = mutableMapOf<String, Boolean>()

    init {
        translation?.let { t ->
            viewModelScope.launch {
                t.models.collect { models ->
                    models
                        .filterValues { it is SttModelState.Ready }
                        .keys
                        .forEach { direction ->
                            awaitingTranslation
                                .remove(
                                    direction,
                                )?.forEach { translateRow(t, it, direction.from, direction.to, guessedRows[it.id] == true) }
                        }
                }
            }
        }
    }

    /**
     * Translates [row]'s body into the reader's language ([TranslateTarget]), from [from] or, without it, from what the
     * identifier and the priors read. An unsure read asks the reader ([translateAsk]); a missing model shows its
     * download in the bubble, and a language with nowhere to go says so there.
     */
    fun translateMessage(
        row: ChatRow,
        from: TranslateLang? = null,
    ) {
        val t = translation ?: return
        if (row.body.isBlank()) return
        _translateAsk.value = null
        viewModelScope.launch {
            val reader = readerLanguage.value
            if (from != null) {
                // The reader said which language it is: no guess to offer a way out of.
                translateRow(t, row, from, TranslateTarget.of(from, reader), guessed = false)
                return@launch
            }
            // Sure words and the sender's declaration can disagree: the reading with somewhere to go (ADR 2026-11.tj49).
            val resolution = TranslateTarget.forReader(resolve(t, row), reader)
            when (val pick = resolution.pick) {
                is LanguagePick.Picked -> {
                    translateRow(t, row, pick.lang, TranslateTarget.of(pick.lang, reader), guessed = resolution.guessed)
                }

                LanguagePick.Unsure -> {
                    _translateAsk.value = TranslateAsk(row, choices(resolution, row, exclude = null))
                }

                // A language no model here translates from: the menu offers nothing, and a stale tap does nothing.
                is LanguagePick.Other -> {}
            }
        }
    }

    /**
     * Whether [row]'s menu offers Translate (ADR 2026-10.t2h6's 2026-10-29 amendment): not on a message already in the
     * reader's language by its words or its author's declaration, nor on one already translated into it. A language
     * only a prior settled keeps the offer, as does one nobody can tell: the reader may know better.
     */
    suspend fun offersTranslate(row: ChatRow): Boolean {
        val t = translation ?: return false
        if (row.body.isBlank() || !translationOn.value) return false
        val reader = readerLanguage.value
        row.translation?.let { kept -> return TranslateTarget.offersAgain(kept, reader) }
        return TranslateTarget.offers(resolve(t, row), reader)
    }

    /** "Not English?": [row] is not in [wrong]. One language left translates at once; more ask which. */
    fun notThisLanguage(
        row: ChatRow,
        wrong: TranslateLang,
    ) {
        val t = translation ?: return
        viewModelScope.launch {
            val left = choices(resolve(t, row), row, exclude = wrong)
            left.singleOrNull()?.let { translateMessage(row, it) } ?: run { _translateAsk.value = TranslateAsk(row, left) }
        }
    }

    // The row's language, resolved once per screen: the menu's offer and the tap read the same answer.
    private suspend fun resolve(
        t: ChatTranslation,
        row: ChatRow,
    ): Resolution =
        resolutions[row.id] ?: t
            .resolve(
                row.body,
                mentionRanges(row),
                conversationId,
                row.senderNodeId,
                threadLanguage.value,
                row.bodyLang,
            ).also { resolutions[row.id] = it }

    // Every language a model translates from, the likeliest for [row] first.
    private fun choices(
        resolution: Resolution,
        row: ChatRow,
        exclude: TranslateLang?,
    ): List<TranslateLang> {
        val locale = Locale.getDefault()
        val likely = resolution.ranked + listOfNotNull(row.bodyLang?.let(TranslateLang::ofCode), threadLanguage.value)
        return LanguageChoices.order(likely, TranslateDirection.sources, { LanguageNames.name(it, locale) }, exclude)
    }

    /** The reader closed the "Which language is this?" question. */
    fun dismissTranslateAsk() {
        _translateAsk.value = null
    }

    /** Whether a model's download would ride a metered route now, for the bubble to ask first. */
    fun translateDownloadMetered(): Boolean = translation?.metered() == true

    /** Starts [direction]'s download, then translates [row] once the model is in. */
    fun downloadTranslateModel(
        row: ChatRow,
        direction: TranslateDirection,
    ) {
        val t = translation ?: return
        awaitingTranslation.getOrPut(direction) { mutableListOf() }.apply { removeAll { it.id == row.id } }.add(row)
        if (t.models.value[direction] !is SttModelState.Downloading) t.download(direction)
    }

    /** "Show original only": the bubble drops [messageId]'s translation. */
    fun dismissTranslation(messageId: String) {
        translation?.dismiss(messageId)
    }

    private fun translateRow(
        t: ChatTranslation,
        row: ChatRow,
        from: TranslateLang,
        to: TranslateLang?,
        guessed: Boolean,
    ) {
        guessedRows[row.id] = guessed
        t.translate(row.id, row.body, from, to, Conversations.isPublicRoom(conversationId), mentionRanges(row), guessed)
    }

    // Where the row's mentions sit in its body, for the translation to hand back untouched.
    private fun mentionRanges(row: ChatRow): List<IntRange> = mentionSpans(row.body, row.mentions).map { it.start until it.end }

    // Built lazily so a chat that never records never opens a recorder, and torn down in onCleared: the
    // microphone is exclusive, and leaking it would block every other app until this process died.
    private val recorder by lazy(newRecorder)

    // Opens the microphone, then ticks the recording UI. Cancelled by every path that ends a recording.
    private var recordingJob: Job? = null

    // When the mic was pressed, on the clock that only runs forward; see [stopVoiceRecordingAndStage].
    private var recordingAskedAt = 0L

    /** One-shot UI messages (a string res id), surfaced as toasts — e.g. the result of saving an image. */
    private val autoMeshFirst = MutableStateFlow(false)

    /**
     * True while a mesh call is the one to offer first (§3.11): always, while the person prefers mesh calls (the state
     * offers it only toward a peer carrying the walkie), else while the peer runs the walkie and no live path
     * looks possible. The top bar shows that call and the overflow the other.
     * The route is re-read while the chat is on screen, since the Internet route and the neighbours it rests on come
     * and go.
     */
    val meshCallFirst: StateFlow<Boolean> =
        combine(autoMeshFirst, preferMeshCalls) { auto, preferred -> preferred || auto }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * This group's mesh call while it is on (ADR 2026-11.ry36's amendment of 2026-12-01): its card's row, who is in it and
     * whether this phone is, for the card's Join, Open and Rejoin; null otherwise, and in every thread but a group where
     * the group walkie is wired.
     */
    val groupCall: StateFlow<LiveGroupCall?> =
        groupWalkie
            ?.takeIf { Conversations.kindFor(conversationId) == ConversationKind.GROUP }
            ?.live(conversationId)
            ?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
            ?: MutableStateFlow(null)

    /**
     * Whether a short-range radio of ours sees this DM's peer right now ([MeshController.neighbors], `Reach.Direct`,
     * the Contacts dot's evidence): the header avatar's presence dot. Always false for a room or a group, whose id is
     * no node's.
     */
    val peerOnline: StateFlow<Boolean> =
        meshManager.neighbors
            .map { peers -> peers.any { it.nodeId == conversationId } }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _events = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val events: SharedFlow<Int> = _events.asSharedFlow()

    /** A received file just saved where the user chose, for the screen to open in whatever app claims it. */
    private val _savedFiles = MutableSharedFlow<SavedFile>(extraBufferCapacity = 1)
    val savedFiles: SharedFlow<SavedFile> = _savedFiles.asSharedFlow()

    /** A tapped file that has no saved copy to open, for the screen to send through the storage picker. */
    private val _saveNeeded = MutableSharedFlow<PendingSave>(extraBufferCapacity = 1)
    val saveNeeded: SharedFlow<PendingSave> = _saveNeeded.asSharedFlow()

    // Every door a held attachment leaves by — the player, the gallery, a picked document (ADR 2026-11.dgvf).
    private val export = AttachmentExport(blobs, identities, gallerySaver, context)

    /** Emitted once the DM's peer is blocked, so the screen can close (the thread is now hidden). */
    private val _closeChat = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val closeChat: SharedFlow<Unit> = _closeChat.asSharedFlow()

    /**
     * Emitted after a message is accepted and sent, so the screen clears its input field/mentions. The
     * screen no longer clears optimistically: if [send] blocks the text for abuse, nothing is emitted and
     * the user keeps their draft to edit. Buffered until the screen takes it: a send accepted while the screen was being
     * recreated (a rotation, a screen opened over the chat) found no collector, the field kept the sent words, and the
     * double-submit guard, released only by [onInputCleared], held Send dead for the rest of the chat.
     */
    private val _clearInput = Channel<Unit>(Channel.BUFFERED)
    val clearInput: Flow<Unit> = _clearInput.receiveAsFlow()

    // A sticker sent as a reply was accepted ([sendSticker]): the screen drops the reply it was drafting, and keeps the
    // draft's words, which the sticker did not take.
    private val _stickerSent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val stickerSent: SharedFlow<Unit> = _stickerSent.asSharedFlow()

    // An edit the composer held was saved, or turned out to change nothing (ADR 2026-12.awwd): the screen ends the edit of
    // that message and puts back the draft it held before. A refused edit emits nothing and keeps the words in the field.
    // Buffered until the screen takes it: a rotation during the save's write leaves no collector for a moment, and a
    // dropped event left the restored banner over words already saved.
    private val _editDone = Channel<String>(Channel.BUFFERED)
    val editDone: Flow<String> = _editDone.receiveAsFlow()

    /**
     * Whether our message [messageId] can still be edited (ADR 2026-12.awwd), read from its stored row, never the loaded
     * window, so a row merely paged out still counts: false once it is deleted, past the edit window or out of edits.
     * The screen ends an edit of it then, since its Save could only be refused.
     */
    fun canStillEdit(messageId: String): Flow<Boolean> =
        combine(messages.observeMessage(messageId), myNodeId.filterNotNull()) { row, me ->
            row != null && row.conversationId == conversationId && EditRules.canEdit(row, me, System.currentTimeMillis())
        }.distinctUntilChanged()

    /** Whether this build wires the sticker tray at all; the screen still hides it where the thread takes no images. */
    val stickersWired: Boolean = stickers != null

    /** The saved stickers' plain hashes, for the message menu's Save sticker / Remove from stickers choice (ADR 2026-11.rk6d). */
    val savedStickerHashes: StateFlow<Set<String>> =
        stickers?.observeSavedHashes()?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
            ?: MutableStateFlow(emptySet())

    /** The tray's Saved tab, newest saved first; collected only while the tray is open. */
    val savedStickers: Flow<List<Sticker>> = stickers?.observeSaved() ?: flowOf(emptyList())

    /** The tray's Recent tab: the stickers this phone sent lately, one per picture; collected only while the tray is open. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val recentStickers: Flow<List<Sticker>> =
        stickers?.let { repo -> myNodeId.filterNotNull().flatMapLatest { repo.observeRecent(it) } } ?: flowOf(emptyList())

    /** The tray's pack tabs (ADR 2026-12.xhy9): one per pack held, in the order added; none shows no tab. */
    val stickerPackTabs: Flow<List<HeldStickerPack>> = stickerPacks?.observePacks() ?: flowOf(emptyList())

    /**
     * The rows the window returned, paired with the limit that produced them. The pairing is load-bearing:
     * [ChatUiState.hasOlder] compares the two, and reading [windowLimit] on its own would measure the *next*
     * limit against the *previous* rows for the moment between a page being asked for and arriving — long
     * enough to blink the "loading older" row out from under the user mid-page.
     */
    private data class Window(
        val limit: Int,
        val messages: List<MessageEntity>,
    )

    // How far back into the thread the screen currently reads. Grown a page at a time by [loadOlder] as the
    // user scrolls into history, or jumped straight to a depth by [revealMessage] for a tapped reply quote.
    private val windowLimit = MutableStateFlow(ChatWindow.INITIAL)

    /**
     * This thread's window: the newest [windowLimit] messages, oldest first. **The screen's only subscription
     * to the messages table** — the link-preview walk, the read watermark and the row fold all read this one.
     * Three separate collectors meant Room re-ran the query and rebuilt the whole list three times over for
     * every write to `messages` anywhere in the app, since invalidation is per-table, not per-query.
     *
     * A `StateFlow` rather than a `shareIn` so [loadOlder] can see the window that actually rendered; null
     * until the first emission, which every consumer drops with `filterNotNull()`.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val windowed: StateFlow<Window?> =
        windowLimit
            // No distinctUntilChanged: a StateFlow already conflates equal values, so re-collecting the same
            // limit is impossible and the operator is a deprecated no-op on this receiver.
            .flatMapLatest { limit ->
                messages.observeNewestMessages(conversationId, limit).map { Window(limit, it) }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // The hashes this screen can show a size for: every attachment in the window plus the one staged in the
    // composer. The raw window rather than the blocked-filtered rows — a superset costs nothing and keeps the
    // derivation off the block list. Distinct, so a message write that leaves the set alone (most of them)
    // never re-subscribes the blob read below.
    private val heldHashes: Flow<Set<String>> =
        combine(
            windowed.filterNotNull().map { window -> window.messages.mapNotNull { it.attachmentHash }.toSet() },
            _pendingAttachment.map { it?.hash },
            // An album's staged pictures, as the one staged picture is (ADR 2026-12.tpnz).
            _pendingAlbum.map { album -> album.map { it.hash } },
        ) { window, staged, album -> window + listOfNotNull(staged) + album }.distinctUntilChanged()

    /**
     * Hash → held byte length for [heldHashes]. **The screen's only subscription to the blobs table** — the
     * row fold, the link-card walk and the staged attachment's reach all read this one. Two collectors of
     * the old whole-table `observeSizes()` meant Room decrypted every leaf page of the largest table in the
     * database twice per blob write anywhere in the app (an attachment or avatar landing, a send) for as
     * long as any chat was open; bounded to the window it is one primary-key seek per shown attachment, and
     * a thread with nothing to size holds no subscription at all. Shaped like [windowed]: null until the
     * first emission, which every consumer drops with `filterNotNull()`.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val heldSizes: StateFlow<Map<String, Int>?> =
        heldHashes
            .flatMapLatest { blobs.observeSizes(it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // Hash → holder → the plane its proof of holding came over, for the same hashes: the link mark ([shownPlane]) and the
    // sender's relay marker both read it. The holders table, not the blobs table, so [heldSizes] stays the screen's only
    // read of the blobs.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val holders: Flow<Map<String, Map<String, Int>>> = heldHashes.flatMapLatest { blobs.observeHolders(it) }

    // The window's attachments still on their way: shown, not held, and not a link card (a card never draws
    // progress). Read off the one shared [heldSizes] — never a second blob query (ADR 2026-09.fjcw) — and only
    // once it has answered, so a thread does not count every attachment as missing for its first frame.
    private val awaitedHashes: Flow<Set<String>> =
        combine(windowed.filterNotNull(), heldSizes.filterNotNull()) { window, held ->
            window.messages
                .filter { it.attachmentMime != LinkPreviewBlob.MIME }
                .mapNotNullTo(HashSet()) { m -> m.attachmentHash?.takeUnless { it in held } }
        }.distinctUntilChanged()

    /**
     * Hash → how far each awaited attachment in the window has got, for the bubbles' progress ring (#115). Polls
     * the links ([MeshController.arrivals]) only while something in the window is awaited: a settled thread holds
     * no subscription at all. A side value like [voicePlayback], out of [state] on purpose — a ring moving twice a
     * second must not rebuild every row.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val arrivals: StateFlow<Map<String, ArrivingFile>> =
        awaitedHashes
            .flatMapLatest { wanted ->
                if (wanted.isEmpty()) flowOf(emptyMap()) else meshManager.arrivals.map { all -> all.filterKeys(wanted::contains) }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * Transfer id → whether the file that row's Retry would send can still be read. Each sender's row that could
     * offer Retry is checked once, off the main thread (`watchRetrySources`), and a Retry that finds its file gone
     * after all is recorded false. A moved or deleted file, or a lost grant, then hides the button instead of
     * failing on the tap. A row nobody has checked draws no Retry.
     */
    private val retrySources = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    // Held blob sizes + moderation-flagged hashes plus the content-filtering setting, and the decoded
    // link-preview cards, combined upstream so the main bundle stays at the typed 5-flow combine overload.
    // The setting only gates receive-side *hiding* (the chat blur + toxic-text collapse below), so toggling
    // it reactively reveals/hides already-received content without re-screening; what you can send is
    // enforced elsewhere regardless.
    private val blobState =
        combine(
            combine(heldSizes.filterNotNull(), holders, ::Pair),
            imageScreening.observeFlaggedHashes(),
            // The download limit rides with the filter: both are settings that change how a received attachment shows.
            combine(settings.contentFilteringEnabled, settings.bluetoothDownloadLimitBytes) { hide, limit -> hide to limit },
            combine(linkCards.cards, previewThumbs?.thumbs ?: flowOf(emptyMap())) { cards, thumbs -> cards to thumbs },
            combine(transfers.states, retrySources) { live, readable -> live to readable },
        ) { (sizes, held), flagged, (hideSensitive, limit), (cards, thumbs), (live, readable) ->
            val link =
                held
                    .mapValues { (_, by) -> by.filterValues { it == DeliveryPlane.DirectLink.code }.keys }
                    .filterValues { it.isNotEmpty() }
            val proven = held.mapValues { (_, by) -> by.keys }
            BlobState(sizes, link, proven, flagged.toSet(), hideSensitive, limit, cards, live, readable, thumbs)
        }

    init {
        viewModelScope.launch { myNodeId.value = identity.nodeId() }
        calls?.takeIf { it.walkieEnabled }?.let { walkie ->
            viewModelScope.launch {
                chatForeground.collectLatest { foreground ->
                    while (foreground) {
                        autoMeshFirst.value = walkie.prefersWalkie(conversationId)
                        delay(MESH_CALL_RECHECK_MS)
                    }
                }
            }
        }
        watchDraftForLinks()
        watchRetrySources()
        // Decode every link-preview card in this thread whose blob has landed, once; the store dedups and the
        // rows pick the result up through blobState. The pair list is distinct so a size change elsewhere in
        // the table does not re-walk the thread.
        viewModelScope.launch {
            combine(windowed.filterNotNull(), blobState) { window, blob ->
                window.messages.mapNotNull { m ->
                    val hash = m.attachmentHash
                    if (m.attachmentMime == LinkPreviewBlob.MIME && hash != null && hash in blob.sizes) hash to m.attachmentKey else null
                }
            }.distinctUntilChanged().collect { held ->
                held.forEach { (hash, key) -> linkCards.ensure(hash, key) }
            }
        }
        // Advance this conversation's read watermark while the chat is on screen: on every stream
        // emission (so messages arriving while you read don't reappear as unread), stamp newest sentAt.
        viewModelScope.launch {
            combine(chatForeground, windowed.filterNotNull()) { foreground, window ->
                // The window is anchored at the newest end and handed over oldest-first, so its last row is
                // the thread's newest message — no scan. Deliberately the *raw* window rather than the
                // blocked-filtered rows: if a blocked peer sent the newest message, skipping it here would
                // leave the thread showing unread forever.
                if (foreground) window.messages.lastOrNull()?.sentAt else null
            }.distinctUntilChanged().collect { watermark ->
                if (watermark != null) settings.setLastReadAt(conversationId, watermark)
            }
        }
    }

    // Bundles the four message-related streams so the outer combine below stays at the 5-flow typed
    // overload (a 6th flow falls back to unchecked Array<*> casts). Blocked senders' messages are
    // filtered out here, so they also drop out of rows and mention candidates. Carrying the window's
    // blob sizes here is what flips an attachment from "loading" to shown when its bytes arrive — and,
    // since the same rows carry the byte length, what tells the UI whether those bytes can cross a relay.
    private data class MessagesBundle(
        val messages: List<MessageEntity>,
        // Everyone who has ever posted here, straight from the table rather than from [messages] — the
        // window only reaches back so far, and who you can @-mention must not depend on how far you scrolled.
        val senders: List<String>,
        // Whether the thread holds anything older than the window. Computed on the *raw* window, before the
        // blocked filter below: a window made entirely of blocked senders folds to zero rows, and measuring
        // that would report an empty thread with all its history still sitting behind it.
        val hasOlder: Boolean,
        val reactions: List<ReactionEntity>,
        val blocked: Set<String>,
        val blobSizes: Map<String, Int>,
        // blob hash -> who a contact's direct link proved holds it ([shownPlane]).
        val linkHolders: Map<String, Set<String>>,
        // blob hash -> who a radio or a contact's direct link proved holds it (ADR 2026-10.vy27): the relay marker's end.
        val provenHolders: Map<String, Set<String>>,
        val flaggedHashes: Set<String>,
        val hideSensitiveContent: Boolean,
        // "Ask before large Bluetooth downloads" in bytes, null for never (ADR 2026-10.js2p).
        val downloadLimit: Long?,
        // blob hash -> the decoded link-preview card, for every card this process has opened so far.
        val linkCards: Map<String, LinkCard>,
        // transfer id -> its live state, for the direct-transfer cards in this thread.
        val transfers: Map<String, TransferState>,
        // transfer id -> whether the file its Retry would send can still be read ([retrySources]).
        val retrySources: Map<String, Boolean>,
        // (sender, message id) -> the ThumbHash that message carried ([PreviewThumbs], ADR 2026-11.sv25).
        val thumbs: Map<PreviewThumbs.Key, Thumb>,
        val group: GroupEntity?,
        // messageId -> how many current roster members have acked it. Empty outside a group.
        val deliveredCounts: Map<String, Int>,
        // messageId -> how many current roster members (a DM: its one peer) have read it. Empty outside a DM or a group,
        // and while the read-receipts setting is off.
        val readCounts: Map<String, Int>,
        // messageId -> their LoRa radio acked our DM (MeshController.loraRadioReached). Empty outside a DM thread.
        val radioReached: Map<String, LoraRadioReached>,
        // Where the thread's mention window starts ([mentionWindowEdge]); null while every row is inside.
        val mentionEdge: MessagePlace?,
    )

    // What the blob table and the moderation cache say about every attachment, folded into one arm of the
    // message bundle so it stays at the typed 5-flow combine overload.
    private data class BlobState(
        val sizes: Map<String, Int>,
        val linkHolders: Map<String, Set<String>>,
        val provenHolders: Map<String, Set<String>>,
        val flagged: Set<String>,
        val hideSensitive: Boolean,
        val downloadLimit: Long?,
        val linkCards: Map<String, LinkCard>,
        val transfers: Map<String, TransferState>,
        val retrySources: Map<String, Boolean>,
        val thumbs: Map<PreviewThumbs.Key, Thumb>,
    )

    // The group row with "how many members have acked / read each message".
    private data class ThreadReceipts(
        val group: GroupEntity?,
        val delivered: Map<String, Int>,
        val read: Map<String, Int>,
    )

    // The group row paired with "how many members have acked each message", re-subscribed whenever the
    // roster changes (a departure changes the denominator AND which receipts count). Not a group ⇒ no
    // roster ⇒ no counts, and the tick keeps its plain wording. Read counts ride beside them (ADR 2026-11.z6jw):
    // a group's roster, or a DM's one peer, and none at all while the setting is off — reciprocal, so the
    // reads other people sent stay in the table, unshown, until it is turned back on.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val groupDelivery: Flow<ThreadReceipts> =
        combine(
            groups.observeGroup(conversationId).distinctUntilChanged(),
            settings.readReceiptsEnabled.distinctUntilChanged(),
        ) { group, readsShown -> group to readsShown }
            .flatMapLatest { (group, readsShown) ->
                val roster = group?.let { GroupMembersStore.decode(it.members) }.orEmpty()
                val dm = group == null && Conversations.kindFor(conversationId) == ConversationKind.DM
                when {
                    roster.isNotEmpty() -> {
                        combine(
                            receipts.observeDeliveredCounts(conversationId, roster),
                            if (readsShown) receipts.observeReadCounts(conversationId, roster) else flowOf(emptyMap()),
                        ) { delivered, read -> ThreadReceipts(group, delivered, read) }
                    }

                    dm && readsShown -> {
                        receipts
                            .observeReadCounts(conversationId, listOf(conversationId))
                            .map { ThreadReceipts(group, emptyMap(), it) }
                    }

                    else -> {
                        flowOf(ThreadReceipts(group, emptyMap(), emptyMap()))
                    }
                }
            }

    // Which of our DMs here their LoRa radio has acked, in memory (ADR 040's 2026-10-31 amendment). A DM thread only: a
    // group, a room or a commons never takes a compact copy, so they never subscribe.
    private val radioReached: Flow<Map<String, LoraRadioReached>> =
        if (Conversations.kindFor(conversationId) == ConversationKind.DM) meshManager.loraRadioReached else flowOf(emptyMap())

    // The window paired with this thread's full sender list, the radio-reached evidence and the mention window's edge.
    private data class WindowInputs(
        val window: Window,
        val senders: List<String>,
        val reached: Map<String, LoraRadioReached>,
        // Where the thread's mention window starts (ADR 2026-11.p6dk), over every stored row, not the loaded page.
        val mentionEdge: MessagePlace?,
    )

    // Folded first so the bundle below stays at the typed 5-flow combine overload.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val windowWithSenders =
        combine(
            windowed.filterNotNull(),
            messages.observeSendersIn(conversationId),
            radioReached,
            // Re-asked as the block list changes, the same list the picker and the rows read (revision 5).
            combine(myNodeId.filterNotNull(), settings.blockedNodeIds) { me, blocked -> me to blocked }
                .distinctUntilChanged()
                .flatMapLatest { (me, blocked) ->
                    messages.observeMentionWindowEdge(conversationId, me, blocked, MENTION_WINDOW).distinctUntilChanged()
                },
        ) { window, senders, reached, edge -> WindowInputs(window, senders, reached, edge) }

    // Only reactors in the thread are drawn, so the query needs our own id (#301).
    @OptIn(ExperimentalCoroutinesApi::class)
    private val messagesWithReactions =
        combine(
            windowWithSenders,
            myNodeId.filterNotNull().flatMapLatest { me -> reactions.observeReactionsIn(conversationId, me) },
            settings.blockedNodeIds,
            blobState,
            groupDelivery,
        ) { inputs, reacts, blocked, blob, (group, delivered, read) ->
            val window = inputs.window
            MessagesBundle(
                window.messages.filter { it.senderId !in blocked },
                inputs.senders.filter { it !in blocked },
                window.messages.size >= window.limit,
                reacts,
                blocked,
                blob.sizes,
                blob.linkHolders,
                blob.provenHolders,
                blob.flagged,
                blob.hideSensitive,
                blob.downloadLimit,
                blob.linkCards,
                blob.transfers,
                blob.retrySources,
                blob.thumbs,
                group,
                delivered,
                read,
                inputs.reached,
                inputs.mentionEdge,
            )
        }

    // The LoRa plane's facts + whoever this thread's notice is about, folded first so the LoRa notice costs
    // the mesh-status combine one arm, not two.
    private data class LoraThread(
        val facts: LoraFacts,
        val audience: LoraAudience,
        // The facts a bridged room is titled, gated and budgeted by: its own kind's ([roomFactsFor]). [facts] elsewhere.
        val room: LoraFacts = facts,
    )

    // Which peers the notice reasons over — one shape per conversation kind, decided by the thread's id at
    // construction, so a thread only ever computes the one it can use. The transport map is reduced to that
    // shape before `distinctUntilChanged`, so another peer's sighting never rebuilds the screen.
    private sealed interface LoraAudience {
        /** A DM: the radios that currently reach this thread's peer; null when none do. */
        data class Peer(
            val kinds: Set<TransportKind>?,
        ) : LoraAudience

        /** The room, addressed to nobody: whether *anyone* at all sits behind the board. */
        data class Room(
            val loraOnly: Boolean,
        ) : LoraAudience

        /** A group: every id behind the board, narrowed to this group's roster where the state is built. */
        data class Group(
            val loraOnly: Set<String>,
        ) : LoraAudience

        /**
         * The Meshtastic room, which has no LoRa audience to speak of: a post leaves through this phone's own
         * board and a spent window is answered per send (a refusal the composer shows), so no standing
         * congestion notice about delayed delivery applies. Its own object rather than reusing [Room]: that
         * notice is about Knit's queue toward LoRa-only peers, and this room has no peers.
         */
        data object Bridged : LoraAudience
    }

    private val loraAudience: Flow<LoraAudience> =
        meshManager.peerTransports
            .map { transports ->
                when (Conversations.kindFor(conversationId)) {
                    ConversationKind.NEARBY -> LoraAudience.Room(transports.values.any(::isLoraOnly))

                    ConversationKind.GROUP -> LoraAudience.Group(transports.filterValues(::isLoraOnly).keys)

                    ConversationKind.DM -> LoraAudience.Peer(transports[conversationId])

                    // A commons post never leaves by a radio at all, so it has no LoRa audience either.
                    ConversationKind.MESHTASTIC, ConversationKind.MESHCORE, ConversationKind.COMMONS -> LoraAudience.Bridged
                }
            }.distinctUntilChanged()

    private val loraThread =
        combine(
            loraFacts,
            loraAudience,
            loraRooms ?: loraFacts.map { mapOf(it.board to it) },
        ) { facts, audience, perKind ->
            LoraThread(facts, audience, bridgedBoard?.let { roomFactsFor(it, perKind) } ?: facts)
        }.distinctUntilChanged()

    // The relay plane's facts + whether the user has dismissed the room's notice, folded the same way and
    // for the same reason as [LoraThread]: the dismissal only ever changes what the notice says, so it
    // belongs beside the facts that notice reads rather than as another arm of the status combine.
    private data class RelayThread(
        val facts: RelayFacts,
        val roomNoticeDismissed: Boolean,
    )

    private val relayThread =
        combine(
            relayFacts,
            settings.relayRoomNoticeDismissed,
        ) { facts, dismissed -> RelayThread(facts, dismissed) }.distinctUntilChanged()

    // Neighbor count + radio health + the "who's typing" map + Internet-relay reach + the LoRa thread folded
    // into one source so the main state combine stays within its five-flow arity.
    private data class MeshStatus(
        val neighborCount: Int,
        val transportHealth: TransportHealth,
        val typing: Map<String, Set<String>>,
        val relay: RelayThread,
        val lora: LoraThread,
    )

    // Typing indicators off hides at once a cue already showing, which the pipeline then stops recording.
    private val typingShown = combine(meshManager.typing, settings.typingIndicatorsEnabled) { typing, on -> if (on) typing else emptyMap() }

    private val meshStatus =
        combine(
            meshManager.neighborCount,
            meshManager.transportHealth,
            typingShown,
            relayThread,
            loraThread,
        ) { count, health, typing, relay, lora -> MeshStatus(count, health, typing, relay, lora) }

    // Folded ahead of the state combine, whose typed arity stops at five: who this device posts to a room
    // as, whether it may post to the foreign public channel, and — for a commons thread — the room's row and
    // its members. The two commons flows are empty everywhere else (`flowOf`), so they cost nothing there.
    // Rides with them: whether this phone's direct links switch is on.
    private class PublicInputs(
        val myName: String,
        val publicConsented: Boolean,
        val commonsRoom: CommonsEntity?,
        val commonsMembers: List<String>,
        val directLinksOn: Boolean,
        // The MeshCore board's live name and its default, in the MeshCore room alone (null elsewhere).
        val naming: MeshcoreNaming? = null,
        val defaultName: String? = null,
        // Whether that board may share where it is, in the MeshCore room alone (null elsewhere or not read yet).
        val sharesPosition: Boolean? = null,
    ) {
        /** The board's live name cleaned for drawing, null while it is away or cleans to nothing. */
        val boardName: String? =
            naming
                ?.handle
                ?.text
                ?.let { TextLimits.cleanReceived(it, TextLimits.DISPLAY_NAME) }
                ?.takeIf { it.isNotEmpty() }
    }

    /** A room's post consent as its sheet needs it: given or not, and the MeshCore board's name and position policy. */
    private data class RoomConsent(
        val consented: Boolean,
        val naming: MeshcoreNaming? = null,
        val defaultName: String? = null,
        val sharesPosition: Boolean? = null,
    )

    // The room's own kind's consent, never the other's (security N13): the Meshtastic sheet never posts through a MeshCore
    // board. Ridden with the board's name, which only the MeshCore room reads. A MeshCore consent given without the position
    // line counts only while the board is known not to share where it is: unknown asks again, as the sheet shows the line for
    // it (ADR 2026-11.gsqu's Stage 7b amendment, security-reviewer). Likewise a consent given on a sheet that showed Knit's
    // `Knit abcd` default counts only while the board still carries it: a name the owner chose asks again, under that name,
    // until a sheet or Knit's rename dialog showed one (ADR 2026-11.f4d3). Away (null), it counts: no post leaves then.
    private val publicConsent: Flow<RoomConsent> =
        if (isMeshcoreRoom) {
            combine(
                combine(
                    settings.meshcorePostConsented,
                    settings.meshcorePostConsentPosition,
                    settings.meshcorePostConsentCustomName,
                    ::Triple,
                ),
                meshcoreNaming,
                meshcoreBoardName,
                meshcoreSharesPosition,
            ) { (consented, withPosition, withCustomName), naming, defaultName, shares ->
                val named = naming == null || naming.namedDefault || withCustomName
                RoomConsent(consented && (shares == false || withPosition) && named, naming, defaultName, shares)
            }
        } else {
            settings.meshtasticPostConsented.map { RoomConsent(it) }
        }

    private val publicIdentity: Flow<PublicInputs> =
        combine(
            settings.displayName,
            publicConsent,
            if (isCommons) commons?.observe(conversationId) ?: flowOf(null) else flowOf(null),
            if (isCommons) commons?.observeMemberIds(conversationId) ?: flowOf(emptyList()) else flowOf(emptyList()),
            directLinksOn,
        ) { name, consent, room, roster, linksOn ->
            PublicInputs(name, consent.consented, room, roster, linksOn, consent.naming, consent.defaultName, consent.sharesPosition)
        }

    // The peer directory, read once for this screen: the thread state and the pinned bar both name senders from it, and
    // each change to the peer table reads the whole table and rebuilds its label index, so it is shared, not collected
    // twice. Replayed so the second collector starts from the current directory.
    private val peerDirectory =
        peers.observeDirectory().shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    val state: StateFlow<ChatUiState> =
        combine(
            messagesWithReactions,
            peerDirectory,
            meshStatus,
            myNodeId,
            publicIdentity,
        ) { bundle, directory, mesh, me, publicId ->
            val myName = publicId.myName
            val publicConsented = publicId.publicConsented
            val count = mesh.neighborCount
            val health = mesh.transportHealth
            val typingMap = mesh.typing
            val relay = mesh.relay.facts
            val msgs = bundle.messages
            val reacts = bundle.reactions
            val blocked = bundle.blocked
            val blobSizes = bundle.blobSizes
            val linkHolders = bundle.linkHolders
            val provenHolders = bundle.provenHolders
            val flaggedHashes = bundle.flaggedHashes
            val hideSensitive = bundle.hideSensitiveContent
            val downloadLimit = bundle.downloadLimit
            val cards = bundle.linkCards
            val liveTransfers = bundle.transfers
            val retrySources = bundle.retrySources
            val group = bundle.group
            val deliveredCounts = bundle.deliveredCounts
            val readCounts = bundle.readCounts
            val isGroup = group != null
            val isDm = !isGroup && Conversations.kindFor(conversationId) == ConversationKind.DM
            // A thread with one peer behind it — the only shape that can be blocked or verified.
            val isPeerThread = !isRoom && !isBridged && !isCommons && !isGroup
            // A group's pinned roster, or a commons' seen members: both feed the @-mention candidates.
            val members = group?.let { GroupMembersStore.decode(it.members) } ?: publicId.commonsMembers
            val peersByNode = directory.byNode
            // A DM peer on a Knit without forward secrecy: the relay notice says so instead of "not covered yet".
            val peerLacksFs = isPeerThread && lacksForwardSecrecy(peersByNode[conversationId])
            // Each call kind is offered only toward a peer whose pinned profile carries its bit (C-3.11-3), as on the
            // profile screen: no button that can only answer "they can't take calls".
            val peerCaps = peersByNode[conversationId]?.capabilities ?: 0L
            val callable = isPeerThread && conversationId !in blocked

            fun offers(bit: Long) = peerCaps and bit != 0L

            // Whether this DM's peer proved it holds [hash] (ADR 2026-10.vy27), which ends a file's relay marker. A group
            // sender asks no member for proof, and one member's holding says nothing of the others'.
            fun proven(hash: String?) = isPeerThread && hash != null && conversationId in provenHolders[hash].orEmpty()

            // Whether a row of ours may carry the relay marker at all: an attachment, not a link card, not yet proven held.
            fun marksRelay(
                m: MessageEntity,
                mine: Boolean,
            ) = mine && m.attachmentMime != LinkPreviewBlob.MIME && !proven(m.attachmentHash)
            // Group once, then tally per emoji within each message's bucket. Orphan reactions (no matching
            // message yet) simply never produce a row until their message arrives.
            val reactionsByMessage = reacts.groupBy { it.messageId }
            // Resolve each node id's label once for the whole fold. For an id absent from the peer table —
            // every speaker in the Nearby and bridged rooms — PeerLabels has nothing cached and re-derives
            // the alias tokens and runs its collision loop, and the rows below ask up to twice per message
            // before the candidates and typing peers ask again.
            val labels = HashMap<String, PeerLabel>()

            fun label(nodeId: String) = labels.getOrPut(nodeId) { directory.label(nodeId) }

            // The texts a received mention of an id is drawn under (ADR 2026-11.p6dk), resolved once per id like [label].
            val accepted = HashMap<String, List<String>>()

            fun mentionTexts(nodeId: String) = accepted.getOrPut(nodeId) { directory.mentionTexts(nodeId) }

            // `@everyone` is drawn only against a group's own roster, never a commons' seen members.
            val roster = if (isGroup) members else null
            val selfLabel = context.getString(R.string.chat_self_name)
            val locationLabel = context.getString(R.string.chat_list_preview_location)
            // The names a MeshCore room post's claimed name gets the bubble's clash line for (security N2): "You", ours, our own
            // board's live name and its `Knit xxxx` default (ADR 2026-11.f4d3), and every person's name as stored and as the
            // screens render it. Empty elsewhere.
            val clashKeys =
                if (isMeshcoreRoom) {
                    meshcoreRoomClashKeys(context, listOf(myName, publicId.boardName, publicId.defaultName), directory, me)
                } else {
                    emptySet()
                }
            // Quoted messages in the window that their authors edited: their quote cards say so (ADR 2026-12.awwd).
            val editedIds = msgs.filter { it.editSeq > 0 }.mapTo(HashSet()) { it.id }
            val mapped =
                msgs.map { m ->
                    // A heard post's author is the Meshtastic speaker, NOT the row's sender — that is this
                    // phone, by convention. Resolve the origin first so the name, avatar and tap target below
                    // all follow from the same answer. A speaker whose board a contact's profile claimed
                    // wears that contact's name and face; an unverified match unless the radio's signature
                    // checked out (`MeshOrigin.verified`), so the bubble keeps the muted name and the
                    // caveat-first avatar until it did.
                    val origin = m.originNode?.let { node -> meshOriginFor(m, node, directory, m.hiddenByFilter(hideSensitive), clashKeys) }
                    val mine = m.senderId == me && origin == null
                    val contact = origin?.peerId?.let { label(it) }
                    val senderLabel = if (mine || origin != null) null else label(m.senderId)
                    // Our own name above our own bubble where we set one; the pinned bar says "You" instead.
                    val name = senderName(origin, m.senderId, me, selfName = myName.ifBlank { selfLabel }) { label(it).text }
                    val call = if (m.kind == MessageEntity.KIND_CALL) CallRecord.decode(m.body) else null
                    val tallies =
                        reactionsByMessage[m.id]
                            .orEmpty()
                            .groupBy { it.emoji }
                            .mapNotNull { (emoji, group) ->
                                // emoji is non-null in the stream (tombstones are filtered in the DAO); guard anyway.
                                if (emoji == null) {
                                    null
                                } else {
                                    ReactionSummary(emoji, group.size, group.any { it.reactorNodeId == me })
                                }
                            }
                    val heldBytes = m.attachmentHash?.let { blobSizes[it] }
                    val received = MentionStore.decode(m.mentions)
                    ChatRow(
                        id = m.id,
                        meshcoreReactable =
                            !isMeshcoreRoom ||
                                (
                                    m.meshcoreTag != null &&
                                        m.kind == MessageEntity.KIND_NORMAL &&
                                        !m.hiddenByFilter(hideSensitive) &&
                                        MeshcoreMentions.replyPrefix(
                                            if (m.writtenBy(me)) publicId.boardName else m.originName?.let(directory::shown),
                                        ) != null
                                ),
                        body = shownNoticeBody(m, directory),
                        mine = mine,
                        senderName = name,
                        senderNodeId = m.senderId,
                        senderDiscriminator = contact?.discriminator ?: senderLabel?.discriminator,
                        senderPlainName = contact?.name ?: senderLabel?.name ?: name,
                        senderPublicName =
                            origin?.peerId?.let { directory.publicLabel(it).name }
                                ?: senderLabel?.let { directory.publicLabel(m.senderId).name }
                                ?: name,
                        // Groups only: the room's speakers are whoever is in range, the bridged room's are
                        // not Knit peers at all, and a DM's header already carries the badge.
                        senderVerified = isGroup && !mine && origin == null && peersByNode[m.senderId]?.verified == true,
                        kind = m.kind,
                        // Never our own avatar on a heard post (the sender column is ours by convention):
                        // the resolved contact's face where there is one, else the letter avatar.
                        avatarHash =
                            when {
                                origin != null -> origin.peerId?.let { directory.faceHash(it) }
                                else -> directory.faceHash(m.senderId)
                            },
                        sentAt = m.sentAt,
                        editedAt = m.editedAt,
                        editId = m.editId,
                        editable = mine && EditRules.canEdit(m, me, System.currentTimeMillis()),
                        arrivedAt = LateArrivalStamp.arrival(mine, m.sentAt, m.frameSentAt, m.arrivedAt),
                        received = m.received,
                        deliveredVia = shownPlane(m.receivedPlane, mine, me, conversationId, m.attachmentHash?.let(linkHolders::get)),
                        // Only our own group sends have a "who has it" answer; the roster excludes us,
                        // since we never ack ourselves (the details screen's rule, kept identical here).
                        deliveredCount = if (mine && isGroup) deliveredCounts[m.id] ?: 0 else 0,
                        recipientTotal = if (mine && isGroup) members.count { it != me } else 0,
                        readCount = if (mine && isGroup) readCounts[m.id] ?: 0 else 0,
                        // A group reads as read once every current member has (the maintainer's rule); a DM once its peer has.
                        read =
                            mine &&
                                when {
                                    isGroup -> members.count { it != me }.let { total -> total > 0 && (readCounts[m.id] ?: 0) >= total }
                                    isDm -> (readCounts[m.id] ?: 0) > 0
                                    else -> false
                                },
                        // The shared fold: a receipt wins, and only a DM of ours lifts.
                        radioReached = mine && DeliveryStatus.of(m, bundle.radioReached[m.id]) == DeliveryStatus.RadioReached,
                        // A MeshCore room post of ours that ended without (confirmed) airing: the tick says which.
                        postEnded = DeliveryStatus.of(m).takeIf { mine && it.ended },
                        moderationFlagged = m.hiddenByFilter(hideSensitive),
                        attachmentHash = m.attachmentHash,
                        attachmentMime = m.attachmentMime,
                        attachmentAnimated = m.attachmentAnimated,
                        attachmentSticker = m.attachmentSticker,
                        stickerPlainHash =
                            if (m.attachmentSticker) m.attachmentPlainHash ?: m.attachmentHash.takeIf { m.attachmentKey == null } else null,
                        attachmentKey = m.attachmentKey,
                        voiceDurationMs = m.voiceDurationMs,
                        voicePeaks = m.voicePeaks,
                        voiceTranscript = m.voiceTranscript,
                        translation = m.storedTranslation(),
                        bodyLang = m.bodyLang,
                        authorReads = m.authorReads,
                        attachmentReady = heldBytes != null,
                        attachmentName = m.attachmentName,
                        attachmentSize = m.attachmentSize,
                        attachmentBytes = heldBytes,
                        // The rule the fetch asks too, so the card shows exactly while the fetch waits on it (ADR
                        // 2026-10.js2p). A link card is never gated: it never draws a placeholder. Nor is a commons
                        // attachment: the room's relay brings it whatever Bluetooth would take, and a tap asks no radio.
                        attachmentAwaitsTap =
                            !isCommons &&
                                heldBytes == null &&
                                m.attachmentHash != null &&
                                m.attachmentMime != LinkPreviewBlob.MIME &&
                                BluetoothFetchGate.fastOnly(m.attachmentSize, downloadLimit, m.attachmentFetchApproved, own = mine),
                        attachmentFlagged = hideSensitive && m.attachmentHash != null && m.attachmentHash in flaggedHashes,
                        videoDurationMs = m.videoDurationMs,
                        videoWidth = m.videoWidth,
                        videoHeight = m.videoHeight,
                        videoPoster = m.videoPoster,
                        posterFlagged = hideSensitive && m.videoPosterFlagged,
                        // Only while the picture is on its way, and never over a row the filter hides. A room's or commons'
                        // thumb is drawn whatever the filter says: a blur of at most 7 x 7 terms reveals nothing, and the
                        // picture itself is screened when it lands (ADR 2026-11.sv25's 2026-11-25 amendment). Read under the
                        // row's own sender, so a frame under another author's id never paints this one.
                        thumb =
                            bundle.thumbs[PreviewThumbs.Key(m.senderId, m.id)]?.takeIf {
                                !mine && heldBytes == null && !m.hiddenByFilter(hideSensitive)
                            },
                        // Outbound reach only: a received attachment has already arrived, so telling its
                        // reader no relay carries it would describe a journey that is over. Unknown size
                        // (bytes reclaimed by retention) falls through to Silent rather than guessing. A
                        // link-preview card stays Silent too: a card that does not make the Internet
                        // shortcut is no loss worth a marker. So does a DM file its peer proved it holds
                        // (ADR 2026-10.vy27): delivered, it needs no relay, whatever plane carried it.
                        attachmentRelay =
                            if (heldBytes != null && marksRelay(m, mine)) {
                                attachmentReach(conversationId, heldBytes, relay)
                            } else {
                                AttachmentRelay.Silent
                            },
                        // The mirror image: only while the bytes are missing, and only for a bubble that
                        // draws a placeholder — a link card never spins, so it has nothing to wait on.
                        attachmentWait =
                            if (m.attachmentHash != null && heldBytes == null && m.attachmentMime != LinkPreviewBlob.MIME) {
                                attachmentWait(conversationId, relay)
                            } else {
                                AttachmentWait.Nearby
                            },
                        linkCard = linkCardFor(m, cards),
                        album = m.album()?.takeIf { !m.attachmentSticker && m.kind == MessageEntity.KIND_NORMAL },
                        location = GeoUri.find(m.body),
                        mentions = received,
                        styledMentions =
                            vouchedMentions(
                                mentions = received,
                                senderId = m.senderId,
                                me = me,
                                meshcoreRoom = isMeshcoreRoom,
                                roster = roster,
                                inWindow = inMentionWindow(MessagePlace(m.sentAt, m.id), bundle.mentionEdge),
                                mentionTexts = ::mentionTexts,
                            ),
                        styles = StyleStore.decode(m.styles),
                        reactions = tallies,
                        quote =
                            quoteViewFor(
                                m,
                                mine,
                                me,
                                selfLabel = selfLabel,
                                locationLabel = locationLabel,
                                // A MeshCore author is a stranger's claim: marked, and never named while the row is hidden
                                // (2026-12-05 amendment's security design pass, B1).
                                meshcoreAuthor =
                                    if (isMeshcoreRoom) {
                                        { name ->
                                            val shown = name?.let(directory::shown)?.takeUnless { m.hiddenByFilter(hideSensitive) }
                                            meshcoreAuthorLine(context, shown)
                                        }
                                    } else {
                                        null
                                    },
                            ) { label(it).text }?.let { q -> if (q.messageId in editedIds) q.copy(edited = true) else q },
                        origin = origin,
                        transfer =
                            if (m.kind ==
                                MessageEntity.KIND_FILE_TRANSFER
                            ) {
                                transferViewFor(m, liveTransfers, { retrySources[it] == true }, ::modelStanding)
                            } else {
                                null
                            },
                        call = call,
                        callPeople =
                            call
                                ?.takeIf { it.group }
                                ?.participants
                                .orEmpty()
                                .filter { it != me }
                                .associateWith { label(it).text },
                        updateRequest =
                            if (m.kind == MessageEntity.KIND_APP_UPDATE_REQUEST) {
                                UpdateRequestRecord.decode(
                                    m.body,
                                )
                            } else {
                                null
                            },
                    )
                }
            val rows = foldAskedTransfers(mapped)
            // Autocomplete candidates: everyone we've received a message from, plus a group's roster (so
            // @-mentions work in a fresh group before anyone has spoken), resolved to a display name.
            val candidates =
                (bundle.senders + members)
                    .asSequence()
                    .filter { it != me && it !in blocked }
                    .distinct()
                    .map { id ->
                        // What the picker inserts leaves the phone: the public label, never the nickname (ADR 2026-12.ak69).
                        val resolved = directory.publicLabel(id)
                        MentionCandidate(
                            nodeId = id,
                            displayName = resolved.text,
                            avatarHash = directory.faceHash(id),
                            alias = resolved.alias,
                            discriminator = resolved.discriminator,
                            nickname = directory.nickname(id),
                        )
                    }.sortedBy { (it.nickname ?: it.displayName).lowercase() }
                    .toList()
            // The header's cluster: the roster minus us, by node id. Up to four directory lookups, so the
            // memoised label() above is not worth threading through.
            val faces = if (isGroup) groupFaces(members, me, directory) else emptyList()
            // Peers typing in THIS thread, resolved for the indicator row. Skip ourselves (defensive — our
            // own cue never lands here) and blocked senders (as their messages are already filtered out).
            val typingPeers =
                typingMap[conversationId]
                    .orEmpty()
                    .asSequence()
                    .filter { it != me && it !in blocked }
                    .map { id -> TypingPeer(id, label(id).text, directory.faceHash(id)) }
                    .sortedBy { it.name.lowercase() }
                    .toList()
            ChatUiState(
                rows = rows,
                hasOlder = bundle.hasOlder,
                neighborCount = count,
                transportHealth = health,
                myNodeId = me.orEmpty(),
                mentionCandidates = candidates,
                everyoneMentions = if (isGroup) everyoneMentions(members, me, blocked) else null,
                isRoom = isRoom,
                memberTitle =
                    group
                        ?.let {
                            groupTitle(
                                storedName = "",
                                memberIds = members,
                                selfId = me,
                                fallback = context.getString(R.string.group_unnamed),
                            ) { id -> label(id).text }
                        }.orEmpty(),
                title =
                    when {
                        group != null -> {
                            groupTitle(
                                storedName = directory.shownGroup(group.name),
                                memberIds = members,
                                selfId = me,
                                fallback = context.getString(R.string.group_unnamed),
                            ) { id -> label(id).text }
                        }

                        isRoom -> {
                            context.getString(R.string.nearby_title)
                        }

                        // The MeshCore room's: the network, then slot 0's name as the board holds it now (a post names
                        // no channel) — the chat list's rule (`radioRoomTitle`).
                        isMeshcoreRoom -> {
                            radioRoomTitle(context, R.string.meshcore_title, mesh.lora.room.primaryChannel)
                        }

                        // The network, then the live board's primary channel (`LongFast`, `MediumFast`, or a name the
                        // user gave it), else the newest post's — one rule with the chat list (`meshRoomChannel`,
                        // `radioRoomTitle`), so the two agree.
                        isBridged -> {
                            radioRoomTitle(
                                context,
                                R.string.meshtastic_title,
                                meshRoomChannel(mesh.lora.room.primaryChannel, newestOriginChannel(msgs)),
                            )
                        }

                        // The relay's advertised name, one rule with the chat list (`conversationTitle`).
                        isCommons -> {
                            publicId.commonsRoom?.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.commons_title)
                        }

                        else -> {
                            label(conversationId).text
                        }
                    },
                titleDiscriminator = if (isPeerThread) label(conversationId).discriminator else null,
                // A room uses a glyph; a group shows its photo (or the glyph when unset); a DM the peer avatar.
                avatarHash =
                    when {
                        isRoom || isBridged || isCommons -> null
                        else -> group?.photoShownHash ?: directory.faceHash(conversationId)
                    },
                canSendFile = !isRoom && !isBridged && !(isCommons && conversationId in relay.textOnlyRooms),
                isBridged = isBridged,
                isCommons = isCommons,
                commonsTextOnly = isCommons && conversationId in relay.textOnlyRooms,
                commonsStale = isCommons && conversationId in relay.staleRooms,
                // The board's slot-0 signature cliff where it signs (so every post leaves signed), else the 200-byte
                // client convention.
                publicPostBudget =
                    when {
                        // MeshCore's own budget (Stage 6): what the board's name leaves of the firmware's 160 B (ADR
                        // 2026-11.f4d3), less where the band's flood ceiling can never carry that much — never Meshtastic's
                        // signing cliff. Unknown (no ledger yet) takes the floor, the cap under the longest name.
                        isMeshcoreRoom -> mesh.lora.room.publicPostBytes ?: MeshcoreTraits.PUBLIC_TEXT_CAP

                        isBridged -> PublicPostPolicy.onAirBudget(mesh.lora.room.roomSignedUpTo)

                        else -> null
                    },
                publicChannelKeyIsPublic = mesh.lora.room.primaryKeyIsPublic,
                needsPublicConsent = isBridged && !publicConsented,
                isMeshcoreRoom = isMeshcoreRoom,
                meshcoreBoardName = publicId.boardName.takeIf { isMeshcoreRoom },
                meshcoreBoardCustom = isMeshcoreRoom && publicId.naming?.namedDefault == false,
                meshcoreHandle = publicId.naming?.handle.takeIf { isMeshcoreRoom },
                meshcoreNameUnpostable = isMeshcoreRoom && publicId.naming?.unpostable == true,
                meshcoreSharesPosition = publicId.sharesPosition.takeIf { isMeshcoreRoom },
                isBlocked = isPeerThread && conversationId in blocked,
                canCall = calls?.liveEnabled == true && callable && offers(Protocol.CAP_CALL),
                canMeshCall =
                    (calls?.walkieEnabled == true && callable && offers(Protocol.CAP_WALKIE)) ||
                        (groupWalkie != null && group != null && me != null && groupCallable(group, me) { peersByNode[it]?.capabilities }),
                verified = isPeerThread && peersByNode[conversationId]?.verified == true,
                isGroup = isGroup,
                memberCount = members.size,
                groupFaces = faces,
                typingPeers = typingPeers,
                relayReach =
                    noticeFor(
                        conversationId,
                        relay,
                        mesh.relay.roomNoticeDismissed,
                        peerLacksForwardSecrecy = peerLacksFs,
                    ),
                relayPlane = planeFor(relay),
                relayDirectLinkNote = isPeerThread && publicId.directLinksOn && peerCaps and Protocol.CAP_INET_LINK != 0L,
                loraPlane = mesh.lora.facts.plane,
                loraReach =
                    when (val audience = mesh.lora.audience) {
                        is LoraAudience.Room -> {
                            loraRoomReachFor(mesh.lora.facts, audience.loraOnly)
                        }

                        is LoraAudience.Group -> {
                            loraGroupReachFor(
                                mesh.lora.facts,
                                // The roster, never the whole directory: a LoRa-only stranger is not in
                                // this group, and our own id is not somebody we fail to deliver to.
                                loraOnlyMember = members.any { it != me && it in audience.loraOnly },
                                relayReach = reachFor(conversationId, relay),
                            )
                        }

                        is LoraAudience.Peer -> {
                            loraReachFor(
                                conversationId,
                                mesh.lora.facts,
                                audience.kinds,
                                reachFor(conversationId, relay),
                            )
                        }

                        // A post here leaves through this phone's own board, and a spent window is answered
                        // per send; what the room says about itself is a static strip, not a reach state.
                        LoraAudience.Bridged -> {
                            LoraReach.Silent
                        }
                    },
                loraCarry = loraCarryFor(conversationId, isGroup, mesh.lora.facts),
                loraDirectBudget = mesh.lora.facts.directBudget,
                loraRoomBudget = mesh.lora.facts.roomBodyBytes,
                // The room's own kind's facts (Stage 6): a room whose board is not the bound one reads no radio.
                publicPostGate = publicPostGateFor(conversationId, mesh.lora.room),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState(isRoom = isRoom, isLoading = true))

    /**
     * A peer notice's body with any name it froze shown as names are shown now (ADR 2026-11.y4pc): a hidden earlier
     * name reads as the person's alias, and a hidden new one or photo-notice name falls back to the live label, which
     * is the alias too. Every other row's body is its own, screened as a message.
     */
    private fun shownNoticeBody(
        m: MessageEntity,
        directory: PeerDirectory,
    ): String =
        when (m.kind) {
            MessageEntity.KIND_PEER_RENAMED -> {
                val rename = PeerRename.decode(m.body)
                val from = directory.shown(rename.from).ifBlank { Alias.aliasFor(m.senderId) }
                val to = rename.to?.let(directory::shown).orEmpty()
                if (from == rename.from && to == rename.to.orEmpty()) m.body else PeerRename.encode(from, to)
            }

            MessageEntity.KIND_PEER_AVATAR -> {
                directory.shown(m.body)
            }

            // A hidden new group name reads as the title the members make, as a blank one does.
            MessageEntity.KIND_GROUP_RENAMED -> {
                directory.shownGroup(m.body)
            }

            else -> {
                m.body
            }
        }

    /**
     * The render shape of a heard post's attribution — the row's `origin*` columns, the `!hex` id derived. A MeshCore room
     * post (ADR 2026-11.gsqu's Stage 6 amendment, security B1) has no node to derive one from (its `originNode` is the
     * fixed sentinel): it is named by the name it came under, else "unnamed", never a contact, never signed; a name the
     * filter hides ([hidden], screened with the words) or the name screen hides (`directory.shown`, ADR 2026-11.y4pc)
     * shows as unnamed; and one that collides with ours, our board's or a known peer's ([clashKeys], by `NameKey`)
     * carries the marker.
     */
    private fun meshOriginFor(
        m: MessageEntity,
        node: Long,
        directory: PeerDirectory,
        hidden: Boolean = false,
        clashKeys: Set<String> = emptySet(),
    ): MeshOrigin {
        if (m.conversationId == Conversations.MESHCORE_PUBLIC) {
            val name = m.originName?.let(directory::shown)?.takeIf { it.isNotBlank() && !hidden }
            return MeshOrigin(
                nodeLabel = name ?: context.getString(R.string.chat_meshcore_unnamed),
                name = name,
                peerId = null,
                hops = null,
                snrDeci = null,
                viaMqtt = false,
                meshcore = true,
                nameClash = meshcoreNameClashes(name, clashKeys),
            )
        }
        return MeshOrigin(
            nodeLabel = meshNodeLabel(node),
            // The board's long name as names are shown (ADR 2026-11.y4pc): a hidden one falls back to the node label.
            name = m.originName?.let(directory::shown)?.takeIf { it.isNotBlank() },
            peerId = m.originPeerId,
            hops = m.originHops,
            snrDeci = m.originSnrDeci,
            viaMqtt = m.originViaMqtt,
            signed = MeshSignature.fromRow(m.originSigned),
        )
    }

    /**
     * This thread's pinned messages, newest pin first — the bar under the title (#42). A pin on a blocked sender's
     * message is left out, as their bubbles are (blocking also unpins it, [block]); the author is named by the thread's
     * own rule ([senderName]), with "You" for this phone.
     */
    val pinned: StateFlow<List<PinnedView>> =
        combine(
            pins?.observePinnedIn(conversationId) ?: flowOf(emptyList()),
            peerDirectory,
            myNodeId,
            settings.blockedNodeIds,
            settings.contentFilteringEnabled,
        ) { rows, directory, me, blocked, hideFlagged ->
            val selfLabel = context.getString(R.string.chat_self_name)
            rows
                .filter { it.message.senderId !in blocked }
                .map { pin ->
                    val m = pin.message
                    val origin = m.originNode?.let { node -> meshOriginFor(m, node, directory, m.hiddenByFilter(hideFlagged)) }
                    PinnedView(
                        messageId = m.id,
                        // A MeshCore room author on this one line is always marked, or "Unnamed" (`meshcoreAuthorLine`).
                        author =
                            if (origin?.meshcore == true) {
                                meshcoreAuthorLine(context, origin.name)
                            } else {
                                senderName(origin, m.senderId, me, selfName = selfLabel) { directory.label(it).text }
                            },
                        preview = messagePreview(context, m, hideFlagged),
                    )
                }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The long-press quick-reaction row: the [RecentReactions.SHOWN] most recent picks, newest first. */
    val recentReactions: StateFlow<List<String>> =
        settings.recentReactions
            .map { it.take(RecentReactions.SHOWN) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecentReactions.DEFAULTS)

    /**
     * Reach for the image staged in the composer, so the user learns a photo is nearby-only *before*
     * sending rather than after. Its own flow rather than a [ChatUiState] field: the staged attachment is
     * not part of the main combine (which is already at the typed five-flow limit), and the composer is
     * the only consumer.
     *
     * The size comes from the blob table, not from [AttachmentStore.Ingested] — ingestion has already
     * stored the bytes by the time an image is staged, so the row is there to be read, through the same
     * [heldSizes] the rows use ([heldHashes] folds the staged hash in).
     */
    val stagedAttachmentRelay: StateFlow<AttachmentRelay> =
        combine(
            _pendingAttachment,
            heldSizes.filterNotNull(),
            relayFacts,
        ) { staged, sizes, relay ->
            if (staged?.link != null) return@combine AttachmentRelay.Silent // a card's reach is never a marker
            val bytes = staged?.hash?.let { sizes[it] } ?: return@combine AttachmentRelay.Silent
            attachmentReach(conversationId, bytes, relay)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AttachmentRelay.Silent)

    /**
     * The free-tickets notice for this thread (C-7.6-34), or null. Free tickets are on by default, so the notice informs
     * rather than asks: it shows once something sent here is held back for want of a files ticket — the staged
     * attachment, or one of ours already in the thread, reads [AttachmentRelay.Locked] — on a relay whose notice the
     * person has not acknowledged, and stays up once the free key is held (the upload then goes through, and the notice
     * must not vanish unread). OK or Turn off removes the offer, so it shows once.
     */
    val freeUploadOffer: StateFlow<FreeUploadOffer?> =
        if (freeUploads == null) {
            MutableStateFlow(null)
        } else {
            combine(freeUploads.offers, stagedAttachmentRelay, state) { offers, staged, ui ->
                val held = staged == AttachmentRelay.Locked || ui.rows.any { it.attachmentRelay == AttachmentRelay.Locked }
                offers.firstOrNull { it.freeKeyHeld || held }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
        }

    /**
     * The most a photo staged here may be to go up through this conversation's relays under their tickets' `am`
     * (C-7.6-32), or null to leave it as it is: the broadcast room and the Meshtastic room never ride a relay, and a
     * build without tickets holds none.
     */
    private suspend fun photoFit(): Int? {
        if (isRoom || isBridged) return null
        return freeUploads?.photoChunks?.first()?.let(::photoFitBytes)
    }

    /**
     * The person's answer to [offer]'s notice — true for OK, false for Turn off. Written past the screen's life: a Back
     * must not lose it.
     */
    fun answerFreeUploads(
        offer: FreeUploadOffer,
        allowed: Boolean,
    ) {
        val uploads = freeUploads ?: return
        viewModelScope.launch { withContext(NonCancellable) { uploads.answer(offer.relayHost, allowed) } }
    }

    /**
     * The composer's translation of the person's own draft (ADR 2026-10.t2h6's amendment): running, done (for the screen
     * to put in the field, once), or what it needs first — the draft's language, or a model.
     */
    sealed interface DraftTranslation {
        data object Running : DraftTranslation

        /**
         * For the screen to put in the field, then [onDraftTranslationApplied]; [original] is what Undo restores, and
         * [guessed] says [from] was what this person usually writes here, not what the words read.
         */
        data class Done(
            val original: String,
            val text: String,
            val from: TranslateLang,
            val guessed: Boolean = false,
            val to: TranslateLang? = null,
        ) : DraftTranslation

        /** The identifier could not tell which language the draft is in, or guessed wrong: the person is asked. */
        data class AskFrom(
            val draft: String,
            val mentions: List<IntRange>,
            val choices: List<TranslateLang>,
        ) : DraftTranslation

        /** The draft, in [from], could go into more than one language and the chat does not say which: asked too. */
        data class AskTo(
            val draft: String,
            val mentions: List<IntRange>,
            val from: TranslateLang,
            val guessed: Boolean,
            val choices: List<TranslateLang>,
        ) : DraftTranslation

        data class NeedsModel(
            val direction: TranslateDirection,
        ) : DraftTranslation

        data class Failed(
            val unusable: Boolean,
        ) : DraftTranslation
    }

    private val _draftTranslation = MutableStateFlow<DraftTranslation?>(null)

    /** Where translating the draft stands; null when nothing was asked or its result was taken. */
    val draftTranslation: StateFlow<DraftTranslation?> = _draftTranslation.asStateFlow()

    // The draft translation running, so [abandonDraftTranslation] can stop it before it lands. Main-thread-confined.
    private var draftTranslationJob: Job? = null

    /**
     * The chat's own language (ADR 2026-10.t2h6), read by the words alone from other people's newest messages: the
     * composer's hint compares the draft with it, and a short message the words and its author cannot settle takes it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val threadLanguage: StateFlow<TranslateLang?> =
        translation
            ?.let { t ->
                state
                    .map { s -> s.rows.filter { !it.mine && it.body.isNotBlank() }.takeLast(ComposePolicy.THREAD_SAMPLE) }
                    .distinctUntilChangedBy { rows -> rows.map { it.id } }
                    .combine(translationOn) { rows, on -> rows.takeIf { on } }
                    // Off in Settings, nothing is read: no identifier runs for a chat that offers no translation.
                    .mapLatest { rows -> rows?.let { r -> ComposePolicy.threadLanguage(r.map { t.pick(it.body, mentionRanges(it)) }) } }
                    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
            } ?: MutableStateFlow(null)

    /**
     * What the chat's other people read by their own declarations on the frame (ADR 2026-10.t2h6's 2026-10-29
     * amendment), with the peer's name in a one-to-one chat; null when they do not say.
     */
    private val declaredReaders: StateFlow<DeclaredReaders?> =
        translation
            ?.let {
                state
                    .map { s ->
                        val others =
                            s.rows
                                .filter { !it.mine && it.body.isNotBlank() }
                                .takeLast(ComposePolicy.THREAD_SAMPLE)
                                .asReversed()
                        val oneToOne = !s.isRoom && !s.isGroup && others.distinctBy { it.senderNodeId }.size == 1
                        val declared = others.map { ComposePolicy.Declared(it.senderNodeId, it.bodyLang, it.authorReads) }
                        ComposePolicy.declaredReaders(declared, oneToOne)?.let { lang ->
                            DeclaredReaders(lang, others.firstOrNull()?.senderPlainName?.takeIf { oneToOne })
                        }
                    }.distinctUntilChanged()
                    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
            } ?: MutableStateFlow(null)

    /** The language a draft goes into here: what the chat's people declared reading, else what they write. */
    private fun chatReads(): TranslateLang? = declaredReaders.value?.lang ?: threadLanguage.value

    /**
     * The composer's suggestion (ADR 2026-10.t2h6's amendment): the direction from the draft's language into the one
     * the chat reads — what its people declared, else what they write — when the draft is confidently in another. Null
     * where translation is not wired, the draft is too short to read, or the two agree.
     */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val draftHint: StateFlow<DraftHint?> =
        translation
            ?.let { t ->
                val draftLanguage =
                    draft
                        .debounce(DRAFT_READ_MS)
                        .mapLatest { text ->
                            if (translationOn.value && ComposePolicy.readable(text)) t.pick(text, emptyList()) else LanguagePick.Unsure
                        }
                combine(draftLanguage, threadLanguage, declaredReaders, translationOn) { pick, thread, declared, on ->
                    ComposePolicy.suggest(pick, declared?.lang ?: thread)?.takeIf { on }?.let { direction ->
                        DraftHint(direction, declared = declared != null, by = declared?.name)
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
            } ?: MutableStateFlow(null)

    /**
     * Translates [draft] (with the mentions at [mentions]) from [from] or, without it, from what the identifier reads,
     * into [to] or, without it, the chat's language ([TranslateTarget.forDraft]). The result lands in [draftTranslation]
     * for the screen to put in the field; the person reads it there, and may edit it, before sending. [fromGuessed] when
     * a given [from] was itself a prior's guess (the person picked only the target), so "Not English?" stays offered.
     */
    fun translateDraft(
        draft: String,
        mentions: List<IntRange>,
        from: TranslateLang? = null,
        to: TranslateLang? = null,
        fromGuessed: Boolean = false,
    ) {
        val t = translation ?: return
        if (draft.isBlank() || _draftTranslation.value == DraftTranslation.Running) return
        _draftTranslation.value = DraftTranslation.Running
        draftTranslationJob =
            viewModelScope.launch {
                // A draft is the person's own: when its words cannot tell, what they write in this chat does.
                val resolution = if (from == null) t.resolve(draft, mentions, conversationId, myNodeId.value, null, null) else null
                // Abandoned while it read: the field holds other words now (abandonDraftTranslation).
                ensureActive()
                val lang =
                    from ?: when (val pick = resolution?.pick) {
                        is LanguagePick.Picked -> {
                            pick.lang
                        }

                        else -> {
                            val choices = draftSources(resolution, exclude = null)
                            _draftTranslation.value = DraftTranslation.AskFrom(draft, mentions, choices)
                            return@launch
                        }
                    }
                val guessed = resolution?.guessed ?: fromGuessed
                val target = to ?: TranslateTarget.forDraft(lang, chatReads())
                val outcome =
                    if (target == null) {
                        askDraftTarget(draft, mentions, lang, guessed)
                    } else {
                        draftOutcome(draft, guessed, t.translateDraft(draft, lang, target, mentions))
                    }
                // The model runs on a thread of its own and may finish after an abandon: its words are not the field's.
                ensureActive()
                _draftTranslation.value = outcome
            }
    }

    /**
     * The field's words changed owner, an edit begun or ended (ADR 2026-12.awwd): what translating the draft stands at,
     * a question or a result still running included, is about words the field no longer holds. Stops it and clears it.
     */
    fun abandonDraftTranslation() {
        draftTranslationJob?.cancel()
        draftTranslationJob = null
        _draftTranslation.value = null
    }

    // The draft could go into more than one language and the chat says nothing of which: the person picks.
    private fun askDraftTarget(
        draft: String,
        mentions: List<IntRange>,
        from: TranslateLang,
        guessed: Boolean,
    ): DraftTranslation {
        val choices = TranslateTarget.draftChoices(from).sortedBy { LanguageNames.name(it, Locale.getDefault()) }
        return if (choices.isEmpty()) {
            DraftTranslation.Failed(
                unusable = false,
            )
        } else {
            DraftTranslation.AskTo(draft, mentions, from, guessed, choices)
        }
    }

    private fun draftOutcome(
        draft: String,
        guessed: Boolean,
        outcome: TranslateOutcome,
    ): DraftTranslation =
        when (outcome) {
            is TranslateOutcome.Text -> DraftTranslation.Done(draft, outcome.text, outcome.from, guessed, outcome.to)
            is TranslateOutcome.NeedsModel -> DraftTranslation.NeedsModel(outcome.direction)
            is TranslateOutcome.Failed -> DraftTranslation.Failed(outcome.reason == MessageTranslation.Failed.Reason.UNUSABLE)
        }

    /** The draft's translation guessed [wrong] for the original's language: one left translates at once, more ask. */
    fun draftNotThisLanguage(
        original: String,
        mentions: List<IntRange>,
        wrong: TranslateLang,
    ) {
        val left = draftSources(null, exclude = wrong)
        left.singleOrNull()?.let { translateDraft(original, mentions, it) }
            ?: run { _draftTranslation.value = DraftTranslation.AskFrom(original, mentions, left) }
    }

    // Every language a draft can be read as, the identifier's own reads first.
    private fun draftSources(
        resolution: Resolution?,
        exclude: TranslateLang?,
    ): List<TranslateLang> {
        val locale = Locale.getDefault()
        return LanguageChoices.order(resolution?.ranked.orEmpty(), TranslateDirection.sources, { LanguageNames.name(it, locale) }, exclude)
    }

    /** The screen put the translation in the field. */
    fun onDraftTranslationApplied() {
        _draftTranslation.update { if (it is DraftTranslation.Done) null else it }
    }

    /** The person closed the language question or the download offer. */
    fun dismissDraftTranslation() {
        _draftTranslation.value = null
    }

    /** Starts [direction]'s download from the composer; the person translates again once it is in. */
    fun downloadDraftModel(direction: TranslateDirection) {
        _draftTranslation.value = null
        translation?.download(direction)
    }

    /** The screen reports every edit of the draft here, text and formatting; a blank draft resets the per-draft memory. */
    fun onDraftChanged(report: Draft) {
        // The album's own caption reported back while it goes, by a field nobody has edited since (it re-reports itself
        // after a rotation), is the app's doing, not an edit: it neither touches the field nor saves the draft the album
        // just took. Once the user has edited, the same words are theirs, and save as any edit does.
        val echo = !draftTouched && inFlightCaption != null && report == inFlightCaption
        if (!echo) draftTouched = true
        val text = report.text
        draft.value = text
        // A failure says nothing about the next edit.
        if (_draftTranslation.value is DraftTranslation.Failed) _draftTranslation.value = null
        if (text.isBlank()) {
            dismissedUrl = null
            failedUrls.clear()
        }
        // Keep it for next time (debounced, on the application scope). Blank text drops the row, so emptying
        // the field is how a draft is thrown away deliberately. Text the row already holds is not an edit —
        // see [persisted] for the two ways it comes back. Formatting alone changing is an edit (ADR 2026-09.qtg9).
        val held = persisted ?: return
        if (report == held || echo) return
        persisted = report
        drafts.save(conversationId, report)
    }

    /**
     * Hands the screen the text this thread was left with, once, and returns empty on every later call — a
     * rotation re-runs the screen's restore effect, and a draft the user has since cleared must not come
     * back with it. Taking it is also what starts persisting edits: see [onDraftChanged].
     */
    suspend fun consumeRestoredDraft(): Draft {
        if (persisted != null) return Draft.EMPTY
        val stored = storedDraft.await()
        persisted = stored
        restored = stored.text.ifEmpty { null }
        return stored
    }

    /**
     * The screen put [text] back in the field itself: the draft an edit had put aside, returned as the edit ended (ADR
     * 2026-12.awwd). Like a restore, it is not a keystroke, and [onUserTyping] sends no cue for it.
     */
    fun onDraftPutBack(text: String) {
        restored = text.ifEmpty { null }
    }

    /**
     * Whether every recipient of this thread can render a card, or null when the room is the audience: a DM or
     * group message carries a card only toward pinned profiles carrying [Protocol.CAP_LINK_PREVIEW], since a
     * build without it shows a spinner where the card should be. Silent, unlike [refusalForFile] — an implicit
     * action has no affordance to explain itself through, and the message goes as plain text either way.
     */
    private suspend fun audienceCannotRenderCards(): Boolean {
        if (isRoom) return false
        val members = groups.find(conversationId)?.let { GroupMembersStore.decode(it.members) }.orEmpty()
        val me = identity.nodeId()
        val audience = if (members.isEmpty()) listOf(conversationId) else members.filter { it != me }
        return audience.isEmpty() || audience.any { (peers.find(it)?.capabilities ?: 0L) and Protocol.CAP_LINK_PREVIEW == 0L }
    }

    /**
     * The composer's link-preview loop: the first eligible link in the draft, debounced, becomes a staged card
     * when every gate agrees — the setting is on, a validated route exists, nothing else is staged, the link
     * was not dismissed or found empty in this draft, and the audience can render one. `collectLatest` cancels a
     * fetch the moment the link or the epoch changes, so a card can only ever land on the draft it was
     * fetched for.
     */
    @OptIn(FlowPreview::class)
    private fun watchDraftForLinks() {
        viewModelScope.launch {
            combine(
                draft.map(LinkPreviewPolicy::firstEligible),
                draftEpoch,
                linkPreviews.online,
                // Whether the one attachment slot is free: clearing a staged photo or album re-arms the link under it.
                combine(_pendingAttachment, _pendingAlbum) { single, album -> single == null && album.isEmpty() },
            ) { url, epoch, online, free -> DraftKey(url, epoch, online, free) }
                .distinctUntilChanged()
                .debounce(PREVIEW_DEBOUNCE_MS)
                .collectLatest { key -> considerCard(key.url, key.online) }
        }
    }

    /** Everything the link loop reacts to; a change in any field re-runs [considerCard] after the debounce. */
    private data class DraftKey(
        val url: String?,
        val epoch: Int,
        val online: Boolean,
        val free: Boolean,
    )

    private suspend fun considerCard(
        url: String?,
        online: Boolean,
    ) {
        val staged = _pendingAttachment.value
        if (url == null) {
            if (staged?.link != null) clearAttachment()
            return
        }
        if (!cardWanted(url, staged, online)) return
        stageCard(url)
    }

    /**
     * What [send] attaches: whatever is staged, else the card for the draft's first link when the composer
     * would fetch one — waited for, up to [SEND_CARD_HOLD_MS]. A link handed in from the share sheet arrives
     * whole, and Send is the next tap, well inside the debounce and the fetch (the page, the picture, and on a
     * cold start the classifier's model load); without the hold a shared link never carried its card. The send
     * button's spinner covers the wait, and past the bound the text goes alone as it always did. Joins a fetch
     * the loop already has in flight rather than starting a second; [cardWanted] keeps the loop out of one
     * started here.
     */
    private suspend fun attachmentForSend(body: String): AttachmentStore.Ingested? {
        _pendingAttachment.value?.let { return it }
        // An album's pictures carry no card: the link stays a link in the caption.
        if (_pendingAlbum.value.isNotEmpty()) return null
        val url = LinkPreviewPolicy.firstEligible(body) ?: return null
        withTimeoutOrNull(SEND_CARD_HOLD_MS) {
            if (_linkPreviewLoading.value) {
                _linkPreviewLoading.first { !it }
            } else if (cardWanted(url, staged = null, online = linkPreviews.online.value)) {
                stageCard(url)
            }
        }
        return _pendingAttachment.value
    }

    /** Every gate a fetch for [url] has to pass, cheapest first; the audience read comes last because it hits the DB. */
    private suspend fun cardWanted(
        url: String,
        staged: AttachmentStore.Ingested?,
        online: Boolean,
    ): Boolean =
        staged == null &&
            _pendingAlbum.value.isEmpty() &&
            !_linkPreviewLoading.value &&
            url != dismissedUrl &&
            url !in failedUrls &&
            online &&
            settings.linkPreviewsEnabled.first() &&
            // A card is an attachment, and the bridged room takes none — see [stage]. Read from the id rather
            // than from `loraCarry`, which is None here precisely because the room's length rule is its own.
            // Nor does a commons whose relay takes none. A thread that rides LoRa takes a card exactly as
            // it takes a photo (ADR 2026-09.7x8k): the frame carries its reference under the same body reserve
            // and a board-only reader sees the bare link, which is what the bubble draws for a card it lacks.
            !isBridged &&
            !state.value.commonsTextOnly &&
            !audienceCannotRenderCards()

    /** One fetch for [url], flagged for the composer's "Loading preview…" line while it runs; stages what it yields. */
    private suspend fun stageCard(url: String) {
        _linkPreviewLoading.value = true
        try {
            when (val result = linkPreviews.fetchCard(url, isRoom)) {
                is LinkPreviewService.CardResult.Card -> {
                    // Re-check: a photo may have been staged, or the draft edited or sent, while the fetch ran.
                    if (_pendingAttachment.value == null && LinkPreviewPolicy.firstEligible(draft.value) == url) {
                        stage(attachments.ingestLinkPreview(result.blob), notifyFailure = false)
                    }
                }

                LinkPreviewService.CardResult.NoCard -> {
                    failedUrls += url
                }

                LinkPreviewService.CardResult.Offline, LinkPreviewService.CardResult.Restricted -> {
                    // Not an answer about the link: retried when the route returns.
                }
            }
        } finally {
            _linkPreviewLoading.value = false
        }
    }

    /**
     * Double-submit guard: true from the moment a send is accepted until its input is cleared (success)
     * or it's rejected (blocked). [send] is a suspending round-trip (seal-to-recipients + DB write +
     * enqueue), and the input isn't cleared until it returns, so without this a rapid burst of taps on
     * the always-enabled send button would each read the same still-present draft and flood duplicates.
     * Main-thread-confined: touched only from [send] and [onInputCleared], both on the main dispatcher.
     *
     * Exposed as [isSending] so the chat screen can show a "working…" spinner in the send button while a
     * send is in flight — on a cold start the first send blocks on the one-time toxicity-model load
     * (~16 MB TFLite + tokenizer + Interpreter), which otherwise looks like a frozen app. Backing the
     * guard and the UI signal with the same value keeps them from ever diverging.
     */
    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    private val _showPublicConsent = MutableStateFlow(false)

    /** Whether the bridged room's first-use disclosure is on screen. See [acceptPublicConsent]. */
    val showPublicConsent: StateFlow<Boolean> = _showPublicConsent.asStateFlow()

    /**
     * A post to the Meshtastic room, which leaves through this phone's own board and nowhere else.
     *
     * The gate comes first — asking for the disclosure with no radio to post through would be a question
     * about nothing — then the first-use disclosure (raised here rather than on opening the room, because a
     * person who only ever reads it should never be asked to decide anything; the draft is kept, so accepting
     * sends what they already wrote), then the board. Every refusal keeps the draft and says why, so a post
     * never silently goes nowhere — the failure the whole room is designed around.
     */
    private fun postPublic(
        typed: String,
        replyTo: ReplyRef? = null,
    ) {
        // One state for every check below and for the name the post carries: the consent decision and the handle it was
        // made under must be the same reading (ADR 2026-11.f4d3).
        val now = state.value
        // A reply in the MeshCore room is MeshCore's own `@[name] ` ahead of the words (ADR 2026-11.gsqu's 2026-11-19
        // amendment), counted, screened and posted with them; the Meshtastic room's posts carry no reply. Our row keeps the
        // quote for its card only when the prefix airs (2026-12-05 amendment): a reply that goes as a plain post shows none.
        val prefix = meshcoreReplyPrefix(replyTo.takeIf { isMeshcoreRoom }, now.rows, now.meshcoreHandle?.text)
        val text = prefix.orEmpty() + typed
        val reply = if (prefix != null && replyTo != null) PublicPostReply(prefix, replyTo) else null
        if (now.publicPostGate != PublicPostGate.Open) {
            _events.tryEmit(R.string.chat_mesh_post_not_connected)
            return
        }
        // A name the plane would refuse to post under: asking consent for it would be a question about nothing.
        if (now.meshcoreNameUnpostable) {
            _events.tryEmit(R.string.chat_meshcore_post_name_unpostable)
            return
        }
        if (now.needsPublicConsent) {
            _showPublicConsent.value = true
            return
        }
        // Shared text skips the composer's cap. Queued as it stands, the board would air only what fits while the
        // user's own row showed all of it, so the draft stays and the counter says how much has to go.
        if (now.publicPostBudget?.let { LoraSizeHint.utf8Length(text) > it } == true) {
            _events.tryEmit(R.string.chat_mesh_post_too_large)
            return
        }
        if (_isSending.value) return
        _isSending.value = true
        // The MeshCore board's name this consent counted under, which the plane holds the board to at enqueue and at the
        // write (`NAME_CHANGED`); null outside the MeshCore room, where the Meshtastic board signs as Knit.
        val consented = now.meshcoreHandle.takeIf { isMeshcoreRoom }
        viewModelScope.launch {
            var accepted = false
            try {
                when (val outcome = meshManager.sendPublicPost(conversationId, text, consented, reply)) {
                    PublicPostOutcome.Queued -> {
                        accepted = true
                        // The same clean slate an accepted chat send leaves: nothing is ever staged here,
                        // but a card fetch still in flight for this draft must not stage into the next.
                        _pendingAttachment.value = null
                        dismissedUrl = null
                        failedUrls.clear()
                        draftEpoch.value++
                        // The post is away; what is about to be cleared from the field is not a draft any more.
                        drafts.clear(conversationId)
                        if (persisted != null) persisted = Draft.EMPTY
                        _clearInput.trySend(Unit)
                    }

                    PublicPostOutcome.Blocked -> {
                        _events.tryEmit(R.string.moderation_text_blocked)
                    }

                    is PublicPostOutcome.Refused -> {
                        _events.tryEmit(refusalMessage(outcome.reason))
                    }
                }
            } finally {
                if (!accepted) _isSending.value = false
            }
        }
    }

    /**
     * What the composer says for a board's refusal — exhaustive, so a new reason cannot go unsaid. The MeshCore room takes
     * its own words where the Meshtastic room's name the wrong board or the wrong fix (ADR 2026-11.gsqu's Stage 6 amendment).
     */
    private fun refusalMessage(reason: PublicPostRefusal): Int =
        when (reason) {
            PublicPostRefusal.NO_BOARD, PublicPostRefusal.NOT_READY -> {
                R.string.chat_mesh_post_not_connected
            }

            PublicPostRefusal.KNIT_ON_PRIMARY -> {
                R.string.chat_mesh_post_channel_unusable
            }

            // A MeshCore board not named for Knit or not consented on this phone: it would post under its own name.
            PublicPostRefusal.NOT_SET_UP -> {
                R.string.chat_meshcore_post_not_set_up
            }

            // The MeshCore board's name moved since the consent decision (ADR 2026-11.f4d3): the sheet asks again under it.
            PublicPostRefusal.NAME_CHANGED -> {
                R.string.chat_meshcore_post_name_changed
            }

            // The MeshCore board's name, written by another app, cannot lead a post (ADR 2026-11.f4d3).
            PublicPostRefusal.NAME_UNPOSTABLE -> {
                R.string.chat_meshcore_post_name_unpostable
            }

            // A MeshCore board whose slot 0 holds no channel: a post would air under the all-zero key and reach nobody.
            PublicPostRefusal.NO_CHANNEL -> {
                R.string.chat_meshcore_post_no_channel
            }

            PublicPostRefusal.TOO_SOON -> {
                R.string.chat_mesh_post_too_soon
            }

            PublicPostRefusal.TOO_LARGE -> {
                R.string.chat_mesh_post_too_large
            }

            PublicPostRefusal.NO_AIR -> {
                R.string.chat_mesh_post_no_air
            }

            PublicPostRefusal.NAK -> {
                R.string.chat_mesh_post_refused
            }

            // Only reachable on a screen that outlived its own row (the switch flipped while the thread was
            // open); the row and its composer both go with the setting.
            PublicPostRefusal.ROOM_OFF -> {
                if (isMeshcoreRoom) R.string.chat_meshcore_post_room_off else R.string.chat_mesh_post_room_off
            }

            PublicPostRefusal.DEDICATED -> {
                R.string.chat_mesh_post_dedicated
            }
        }

    /**
     * Records the disclosure as accepted and lowers it. Deliberately does **not** send: the user pressed a
     * button that said "Post" on a sheet, not on their message, and making one tap do both would mean the
     * words went out in the same motion as the decision to allow them to.
     */
    fun acceptPublicConsent(
        positionShown: Boolean = false,
        customNameShown: Boolean = false,
    ) {
        viewModelScope.launch {
            // The room's own kind's answer, never the other's (security N13). [positionShown] is whether the MeshCore sheet the
            // user accepted showed its position line, as that sheet rendered it: never read back from the state at the tap,
            // which may have moved since (security-reviewer, Stage 7b). [customNameShown] is the same for the board's name:
            // whether the sheet named a name the owner chose rather than the `Knit abcd` default (ADR 2026-11.f4d3).
            if (isMeshcoreRoom) {
                settings.acceptMeshcorePostConsent(withPosition = positionShown, withCustomName = customNameShown)
            } else {
                settings.acceptMeshtasticPostConsent()
            }
            _showPublicConsent.value = false
        }
    }

    /** Lowers the disclosure without recording anything, so the next attempt asks again. */
    fun dismissPublicConsent() {
        _showPublicConsent.value = false
    }

    // ---- Location sharing: the composer's pin ----

    /**
     * What the composer holds while a position is staged. [fix] is the best reading so far, null while the
     * first is still sought; [status] is the tile's state; [precision] says whether the grant is fine or only
     * approximate, so the tile can say a two-kilometre radius is by design rather than bad luck.
     */
    data class StagedLocation(
        val fix: LocationFix?,
        val status: Status,
        val precision: LocationPrecision,
    ) {
        enum class Status {
            /** Listening, nothing yet — the one state with a spinner, and the window bounds it. */
            Acquiring,

            /** Listening, with a reading the tile shows and keeps tightening. */
            Refining,

            /** The window closed, or the reading was good enough: the source is off and what is shown is what goes. */
            Ready,

            /** The window closed with no reading at all — indoors, no provider — and the tile offers a retry. */
            Failed,

            /** The system location toggle is off; nothing can answer until the user turns it on. */
            ServicesOff,
        }

        /** The body token this position rides as, or null while there is none. */
        val token: String? get() = fix?.let { GeoUri.format(it.toPoint()) }
    }

    private val _stagedLocation = MutableStateFlow<StagedLocation?>(null)

    /** The position staged in the composer, or null. Its own flow, like [stagedAttachmentRelay]: the composer is the one reader. */
    val stagedLocation: StateFlow<StagedLocation?> = _stagedLocation.asStateFlow()

    private val _showLocationConsent = MutableStateFlow(false)

    /** Whether the pin's first-use disclosure is on screen. See [attachLocation]. */
    val showLocationConsent: StateFlow<Boolean> = _showLocationConsent.asStateFlow()

    /**
     * Fires once the disclosure stands accepted and a position may be sought. The screen answers it by
     * clearing the runtime permission — a composable's job — and then calling [startLocation]. One-shot, like
     * [events], so a screen that is not there to hear it asks nothing.
     */
    private val _locationPermissionNeeded = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val locationPermissionNeeded: SharedFlow<Unit> = _locationPermissionNeeded.asSharedFlow()

    private var locationJob: Job? = null

    /** True when the screen leaving cut a window short, so coming back re-arms it. */
    private var locationPaused = false

    /**
     * The pin was tapped. The bridged room refuses (its channel carries one line of text); the first use
     * reads the disclosure; after that the screen is asked to clear the grant and start.
     */
    fun attachLocation() {
        if (isBridged) {
            _events.tryEmit(R.string.chat_mesh_text_only)
            return
        }
        viewModelScope.launch {
            if (settings.locationShareConsented.first()) {
                _locationPermissionNeeded.tryEmit(Unit)
            } else {
                _showLocationConsent.value = true
            }
        }
    }

    /**
     * Records the disclosure as accepted, lowers it and carries on to the grant. One tap does both here,
     * unlike [acceptPublicConsent]: the sheet's button says what the pin said, and nothing leaves the phone
     * until the send that follows.
     */
    fun acceptLocationConsent() {
        viewModelScope.launch {
            settings.acceptLocationShareConsent()
            _showLocationConsent.value = false
            _locationPermissionNeeded.tryEmit(Unit)
        }
    }

    /** Lowers the disclosure without recording anything, so the next tap asks again. */
    fun dismissLocationConsent() {
        _showLocationConsent.value = false
    }

    /**
     * The grant is held: seed the tile from the platform's cached reading, then listen for at most
     * [LocationFixPolicy.REFINE_WINDOW_MS] or until a reading is good enough, and freeze. **This is the only
     * place in the app that collects [LocationSource.fixes]** — the invariant "Knit reads your position only
     * when you ask it to" rests on, so a second collector anywhere is a bug.
     */
    fun startLocation() {
        locationJob?.cancel()
        locationPaused = false
        val precision = locationSource.precision()
        if (precision == LocationPrecision.None) {
            _events.tryEmit(R.string.chat_location_denied)
            return
        }
        if (!locationSource.isEnabled()) {
            _stagedLocation.value = StagedLocation(fix = null, status = StagedLocation.Status.ServicesOff, precision = precision)
            return
        }
        _stagedLocation.value = StagedLocation(fix = null, status = StagedLocation.Status.Acquiring, precision = precision)
        locationJob =
            viewModelScope.launch {
                locationSource.lastKnown()?.let { seed ->
                    _stagedLocation.value = StagedLocation(seed, StagedLocation.Status.Refining, precision)
                }
                withTimeoutOrNull(LocationFixPolicy.REFINE_WINDOW_MS) {
                    locationSource
                        .fixes()
                        .map { fix -> LocationFixPolicy.better(_stagedLocation.value?.fix, fix) }
                        .onEach { best -> _stagedLocation.value = StagedLocation(best, StagedLocation.Status.Refining, precision) }
                        .firstOrNull { LocationFixPolicy.isGoodEnough(it) }
                }
                freezeLocation()
            }
    }

    /** Listens again: the tile's retry after a failure, and its refresh once a frozen reading has aged. */
    fun refreshLocation() {
        if (_stagedLocation.value != null) startLocation()
    }

    /** Drops the staged position and stops listening. */
    fun clearLocation() {
        locationJob?.cancel()
        locationJob = null
        locationPaused = false
        _stagedLocation.value = null
    }

    /** The chat left the screen: a tile still listening freezes, so a backgrounded chat never keeps the radio on. */
    private fun pauseLocation() {
        val job = locationJob?.takeIf { it.isActive } ?: return
        job.cancel()
        locationJob = null
        locationPaused = true
        freezeLocation()
    }

    /** Back on screen with a tile the pause froze: a fresh window, since the phone may well have moved. */
    private fun resumeLocation() {
        if (locationPaused && _stagedLocation.value != null) startLocation()
    }

    private fun freezeLocation() {
        _stagedLocation.update { staged ->
            staged?.copy(status = if (staged.fix != null) StagedLocation.Status.Ready else StagedLocation.Status.Failed)
        }
    }

    /**
     * [bodyWithLocation] for a draft within [TextLimits.MESSAGE], or null for one past it. Only a draft set from
     * outside the field gets that far, because the composer's cap stops typing and pasting. Sending it would lose its
     * end unseen, so the draft stays and the composer's counter says how much has to go.
     */
    private fun bodyUnderCap(
        text: String,
        staged: StagedLocation?,
    ): String? {
        if (text.length > TextLimits.MESSAGE) {
            _events.tryEmit(R.string.chat_message_too_long_to_send)
            return null
        }
        return bodyWithLocation(text, staged)
    }

    /**
     * [text] with the staged position folded in, or null when the send must wait: a position still being
     * sought is not sent as nothing — the tile is visibly looking, the send says so, and the draft stays the
     * user's, the rule every refusal here follows.
     *
     * The token goes on its own last line, the text cut first so the token always fits under
     * [TextLimits.MESSAGE]: the receiver clamps the body there (`InboundPipeline`), so a token past the cap
     * would be the part that vanished. Text first, so a build that predates the card reads
     * "See you at the gate / geo:…" in that order.
     */
    private fun bodyWithLocation(
        text: String,
        staged: StagedLocation?,
    ): String? {
        if (staged == null) return text
        val token = staged.token
        if (token == null) {
            _events.tryEmit(R.string.chat_location_not_ready)
            return null
        }
        return listOf(textBeforeLocation(text, token), token).filter { it.isNotEmpty() }.joinToString("\n")
    }

    /**
     * The composer's [styles], which index the untrimmed [draft], as `sendChat` takes them: against the body it is
     * handed (ADR 2026-10.p95v). They move left by the whitespace `trim()` took and stop where the words do, short of a
     * position's own line, so a span never covers the `geo:` token.
     */
    private fun spansForBody(
        draft: String,
        trimmed: String,
        staged: StagedLocation?,
        styles: List<StyleSpan>,
    ): List<StyleSpan> {
        if (styles.isEmpty()) return emptyList()
        val kept = staged?.token?.let { textBeforeLocation(trimmed, it).length } ?: trimmed.length
        return StyleSpans.rebase(styles, dropLeading = draft.length - draft.trimStart().length, length = kept)
    }

    /** What of [text] [bodyWithLocation] keeps ahead of [token]'s line: cut so the token fits under the cap. */
    private fun textBeforeLocation(
        text: String,
        token: String,
    ): String = text.clampToUtf16(TextLimits.MESSAGE - token.length - 1)

    /**
     * Whether a send takes nothing now. A room its relay no longer runs: a post would sit in the outbox of a scope we
     * stopped subscribing; the screen draws no composer there, and this covers a send already in flight past it. An
     * open photo editor: it covers the composer, and the photo staged may be the one an edit is about to replace, so
     * nothing goes until the edit is in place (ADR 2026-12.aubq).
     */
    private fun takesNothing(): Boolean = state.value.commonsStale || pendingEdit.value != null

    /**
     * Sends the draft. [translatedInto] is the language the composer translated it into, while the field holds that
     * translation, and [typedIn] the keyboard language it was typed in ([InputLanguageTally]): the first, else the
     * second, is the language the message declares (ADR 2026-10.t2h6's 2026-10-29 amendment). [translatedFrom] is the
     * language that translation's draft was in, kept on our own row alone (the 2026-11-02 amendment): the reader's
     * language reads it, never the translated body.
     */
    fun send(
        text: String,
        mentions: List<Mention> = emptyList(),
        replyTo: ReplyRef? = null,
        styles: List<StyleSpan> = emptyList(),
        translatedInto: TranslateLang? = null,
        typedIn: String? = null,
        translatedFrom: TranslateLang? = null,
    ) {
        val whole = text.trim()
        val trimmed = whole.clampToUtf16(TextLimits.MESSAGE)
        val staged = _stagedLocation.value
        if (trimmed.isEmpty() && nothingStaged() && staged == null) return
        if (takesNothing()) return
        // The Meshtastic room is not addressed to anybody: no recipient, no group, no attachment, no reply.
        // `sendChat` would read that shape as the Nearby room and put the post there, so it has its own path
        // to the board, with its own gate, disclosure and refusals. The MeshCore room's reply goes in its own text form.
        if (isBridged) {
            postPublic(trimmed, replyTo)
            return
        }
        val body = bodyUnderCap(whole, staged) ?: return
        // The bridged room above sends no formatting: its line goes to other clients as plain text.
        val spans = spansForBody(text, trimmed, staged, styles)
        // Ignore re-entrant taps while a send is in flight, and — on success — until the field is
        // actually cleared, so a tap landing in the gap between sendChat returning and clearText running
        // can't re-send the same draft. Released in the blocked branch and in onInputCleared().
        if (_isSending.value) return
        _isSending.value = true
        viewModelScope.launch {
            // Deferred release: an accepted send keeps the guard held until the field is actually
            // cleared (onInputCleared); the finally frees it on a block or an unexpected send-path throw
            // so the guard can never stick and freeze the input.
            var accepted = false
            try {
                // Normalize a self-quote's snapshotted author before it goes on the wire (see the helper).
                val outgoingReply = normalizeSelfAuthor(replyTo)
                // A group thread whose row is gone — deleted from the list, opened by a stale route — is never sent
                // as a DM: `route` would read the missing row as a peer thread and file the text under the group id
                // as a pending-key DM to a node that does not exist (ADR 2026-10.jbsa).
                if (Conversations.kindFor(conversationId) == ConversationKind.GROUP && groups.find(conversationId) == null) {
                    _events.tryEmit(R.string.chat_gone)
                    return@launch
                }
                val declared = declaredFor(translatedInto, typedIn)
                val draftFrom = draftFromFor(translatedInto, translatedFrom)
                val sent = routeDraft(body, mentions, outgoingReply, spans, declared, draftFrom)
                // MeshManager applies block-on-send. Clear the input/attachment only once a message is
                // accepted; a blocked message keeps the draft and surfaces a toast so the user can edit.
                if (sent) {
                    accepted = true
                    // The voice description is deliberately NOT written here. It rides on the staged
                    // [AttachmentStore.Ingested] and is written by `MeshManager.sendChat` against the hash
                    // the row actually holds — for a DM or group that is the attachment's *ciphertext*
                    // hash, so writing it here against the plaintext hash staged above would silently
                    // update no rows at all.
                    _pendingAttachment.value = null
                    _pendingAlbum.value = emptyList()
                    // The position went with the message; nothing is listening any more.
                    clearLocation()
                    // The next draft starts clean: no dismissed link, no failed ones, and a card fetch still in
                    // flight for this one can no longer stage into it.
                    dismissedUrl = null
                    failedUrls.clear()
                    draftEpoch.value++
                    // The message is away; what is about to be cleared from the field is not a draft any more.
                    // Dropped here rather than left to the field's own empty report, which a user who sends
                    // and immediately leaves never gives us — and which, when it does come, now matches the row.
                    drafts.clear(conversationId)
                    if (persisted != null) persisted = Draft.EMPTY
                    // Guard stays held until the screen reports the field cleared (onInputCleared), so no
                    // duplicate can slip through the tryEmit -> collect -> clearText hop.
                    _clearInput.trySend(Unit)
                } else {
                    // Only the Nearby room screens what is sent (ADR 2026-10.9rh6); a commons refuses a post
                    // only when this phone is no longer in it.
                    _events.tryEmit(if (isCommons) R.string.chat_commons_not_joined else R.string.moderation_text_blocked)
                }
            } finally {
                if (!accepted) _isSending.value = false
            }
        }
    }

    /**
     * Saves the composer's [text] as the new words of our own message [messageId] (ADR 2026-12.awwd). [styles] index the
     * untrimmed [text], as [send]'s do; [translatedInto], [typedIn] and [translatedFrom] declare its languages as they
     * would a send's. The mesh applies it to our row and sends the edit; a message that has not left yet is rewritten in
     * place. Refused (past the window or the count, or words the filter blocks) says so and keeps the words in the field.
     */
    fun saveEdit(
        messageId: String,
        text: String,
        mentions: List<Mention> = emptyList(),
        styles: List<StyleSpan> = emptyList(),
        translatedInto: TranslateLang? = null,
        typedIn: String? = null,
        translatedFrom: TranslateLang? = null,
    ) {
        val trimmed = text.trim().clampToUtf16(TextLimits.MESSAGE)
        if (trimmed.isEmpty()) return
        if (_isSending.value) return
        _isSending.value = true
        viewModelScope.launch {
            try {
                val spans = spansForBody(text, trimmed, staged = null, styles = styles)
                val outcome =
                    meshManager.editMessage(
                        messageId = messageId,
                        text = trimmed,
                        mentions = mentions,
                        styles = spans,
                        declared = declaredFor(translatedInto, typedIn),
                        draftTranslatedFrom = draftFromFor(translatedInto, translatedFrom),
                    )
                when (outcome) {
                    EditOutcome.Sent, EditOutcome.Rewritten, EditOutcome.Unchanged -> _editDone.trySend(messageId)
                    EditOutcome.Refused -> _events.tryEmit(R.string.chat_edit_refused)
                }
            } finally {
                _isSending.value = false
            }
        }
    }

    /**
     * Hands one send to the path its thread kind takes. A commons post has its own (spool only, never the
     * radios): `sendChat` would read a no-recipient, no-group shape as the Nearby room. The group is re-read at
     * send time so it is never misrouted as a DM in a startup race, and so a pending rename rides this message
     * (its GroupInfo.name converges last-writer-wins).
     */
    private suspend fun route(
        body: String,
        attachment: AttachmentStore.Ingested?,
        mentions: List<Mention>,
        replyTo: ReplyRef?,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
        album: Album? = null,
    ): Boolean {
        if (isCommons) {
            return meshManager.sendCommons(
                conversationId,
                body,
                mentions,
                replyTo,
                attachment,
                styles = styles,
                declared = declared,
                draftTranslatedFrom = draftTranslatedFrom,
                album = album,
            )
        }
        val group = if (isRoom) null else groups.find(conversationId)
        if (group != null) {
            return meshManager.sendChat(
                body,
                attachment,
                mentions,
                recipientId = null,
                group = group.toGroupInfo(),
                replyTo = replyTo,
                styles = styles,
                declared = declared,
                draftTranslatedFrom = draftTranslatedFrom,
                album = album,
            )
        }
        // Broadcast room -> no recipient; a DM thread is keyed by the peer's node id.
        val recipientId = if (isRoom) null else conversationId
        return meshManager.sendChat(
            body,
            attachment,
            mentions,
            recipientId,
            replyTo = replyTo,
            styles = styles,
            declared = declared,
            draftTranslatedFrom = draftTranslatedFrom,
            album = album,
        )
    }

    /** Whether the composer holds no attachment: no single one staged and no album (ADR 2026-12.tpnz). */
    private fun nothingStaged(): Boolean = _pendingAttachment.value == null && _pendingAlbum.value.isEmpty()

    /** Sends the draft: a staged album as its pictures ([routeAlbum]), else the one message [route] sends. */
    private suspend fun routeDraft(
        body: String,
        mentions: List<Mention>,
        replyTo: ReplyRef?,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
    ): Boolean {
        val album = _pendingAlbum.value
        if (album.isNotEmpty()) return routeAlbum(album, body, mentions, replyTo, styles, declared, draftTranslatedFrom)
        return route(body, attachmentForSend(body), mentions, replyTo, styles, declared, draftTranslatedFrom)
    }

    /**
     * Sends [pictures] as one album (ADR 2026-12.tpnz): each its own message, in order, under one fresh album id, so the
     * mesh carries, screens, fetches and acknowledges each picture as it does one sent alone. The caption, its mentions,
     * formatting and languages and the reply ride on the last picture, where every receiver's grid reads them. True once
     * every picture is away.
     *
     * The Nearby room's filter reads the caption before the first picture goes, so a caption it refuses keeps the whole
     * album staged and sends nothing. The draft then goes as the pictures start, as a single send's goes once it is
     * accepted: a chat reopened while they go starts empty, and nothing that finishes later can clear a draft typed since.
     * The pictures go on the application scope, awaited here: Back while they go cancels only this wait, so the receiver
     * still gets every picture and the caption on the last. A refusal part way (a commons left) keeps the pictures not
     * yet sent staged and the caption the draft again, as a refused send keeps its draft, and so does a throw. The caption
     * comes back only into a field nobody touched since the send began ([draftTouched]). With the screen gone by then, a
     * refusal lets the unsent pictures' staged copies go, and drops the caption with them: there is no field to give it
     * back to.
     */
    private suspend fun routeAlbum(
        pictures: List<AttachmentStore.Ingested>,
        body: String,
        mentions: List<Mention>,
        replyTo: ReplyRef?,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
    ): Boolean {
        if (isRoom && meshManager.refusesRoomText(body)) return false
        val draft = persisted
        drafts.clear(conversationId)
        if (draft != null) persisted = Draft.EMPTY
        draftTouched = false
        inFlightCaption = draft
        var sent = false
        try {
            // On the main thread, as on this screen's scope: [screenGone] is written there.
            sent =
                outliving
                    .async(Dispatchers.Main.immediate) {
                        sendAlbumPictures(pictures, albumIds.nextInt(), body, mentions, replyTo, styles, declared, draftTranslatedFrom)
                    }.await()
            return sent
        } finally {
            // Refused or thrown part way with the screen still here (Back cancels this wait, and gives nothing back): the
            // caption is still in the field, so it is the draft again, unless the field was touched since.
            inFlightCaption = null
            if (!sent && currentCoroutineContext().isActive) giveCaptionBack(draft)
        }
    }

    /** Makes [draft] the stored draft again after an album that did not all go, unless the field was touched since. */
    private fun giveCaptionBack(draft: Draft?) {
        if (draft == null || draftTouched) return
        persisted = draft
        drafts.save(conversationId, draft)
    }

    /**
     * [routeAlbum]'s sends: [pictures] in order under the album [id], the caption and what rides with it on the last.
     * False at the first refusal, with the pictures not yet sent staged again, or let go when the screen is gone.
     */
    @Suppress("LongParameterList") // the caption's parts, as [route] takes them
    private suspend fun sendAlbumPictures(
        pictures: List<AttachmentStore.Ingested>,
        id: Int,
        body: String,
        mentions: List<Mention>,
        replyTo: ReplyRef?,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
    ): Boolean {
        for ((index, picture) in pictures.withIndex()) {
            val last = index == pictures.lastIndex
            val away =
                route(
                    body = if (last) body else "",
                    attachment = picture,
                    mentions = if (last) mentions else emptyList(),
                    replyTo = if (last) replyTo else null,
                    styles = if (last) styles else emptyList(),
                    declared = if (last) declared else DeclaredLangs.NONE,
                    draftTranslatedFrom = if (last) draftTranslatedFrom else null,
                    album = Album.of(id, index, pictures.size),
                )
            if (!away) {
                val unsent = pictures.drop(index)
                if (screenGone) unsent.forEach { blobs.deleteIfUnreferenced(it.hash) } else settleAlbum(unsent)
                return false
            }
        }
        return true
    }

    /**
     * What a message declares (ADR 2026-10.t2h6's 2026-10-29 amendment): the language the composer translated it into,
     * else the one it was typed in ([TranslateTarget.declaration]; the receiver reads the words itself), and the language
     * this reader says they read, each only when not implied. Nothing where translation is not wired or is off in
     * Settings, read at the send so a switch just flipped is obeyed.
     */
    private suspend fun declaredFor(
        translatedInto: TranslateLang?,
        typedIn: String?,
    ): DeclaredLangs {
        val t = translation ?: return DeclaredLangs.NONE
        if (!settings.translationEnabled.first()) return DeclaredLangs.NONE
        val (lang, reads) = TranslateTarget.declaration(translatedInto, typedIn, t.declaredReads())
        return DeclaredLangs.of(lang, reads)
    }

    /**
     * The language a translated draft was in, for our own row ([TranslateTarget.draftFrom], ADR 2026-10.t2h6's
     * 2026-11-02 amendment), only where translation is wired and on, as [declaredFor] reads it. Never framed.
     */
    private suspend fun draftFromFor(
        translatedInto: TranslateLang?,
        translatedFrom: TranslateLang?,
    ): String? {
        val from = TranslateTarget.draftFrom(translatedInto, translatedFrom) ?: return null
        if (translation == null || !settings.translationEnabled.first()) return null
        return from
    }

    /**
     * Normalizes a quoted-reply's author snapshot before it goes on the wire: a reply quoting *our own*
     * message must carry the display name a peer resolves for us — never the local "You" self-label — so
     * every recipient shows our real name and only swaps in "You" when they are themselves the quoted
     * author. A reply to anyone else is returned unchanged (its snapshot is already a peer-resolved name).
     */
    private suspend fun normalizeSelfAuthor(replyTo: ReplyRef?): ReplyRef? {
        val me = identity.nodeId()
        return replyTo
            ?.takeIf { it.authorId == me }
            ?.copy(author = displayNameFor(settings.displayName.first(), me))
            ?: replyTo
    }

    /**
     * The screen finished clearing the input after an accepted send; release the double-submit guard.
     * Deferred to here (rather than the success branch above) so the guard covers the window between
     * [send] returning and the field visually clearing — see [isSending].
     */
    fun onInputCleared() {
        _isSending.value = false
    }

    /**
     * Toggles the local user's [emoji] reaction on [messageId] (add / replace / remove) and floods it.
     * Passes the thread context along, resolved the same way [send] does (re-read at send time), so a
     * DM/group reaction rides sealed where the conversation supports it — the manager never re-derives
     * the context from the message row.
     */
    fun react(
        messageId: String,
        emoji: String,
    ) {
        // The MeshCore room reacts in MeshCore One's form, as a room post (ADR 2026-11.gsqu's 2026-11-21 amendment).
        if (isMeshcoreRoom) {
            reactMeshcore(messageId, emoji)
            return
        }
        // The Meshtastic room has no tapback form: a reaction there would fall through to the manager's cleartext
        // flood over the radios. A commons posts its own into the room (C-7.4-13), never by that path.
        if (isBridged) return
        // Nor does a room its relay no longer runs: the frame would go nowhere.
        if (state.value.commonsStale) return
        // Tapping the chip you already own retracts — undoing a choice, not making one — so only an add or a
        // replace fronts the recents. Judged from the highlighted chip the user is looking at, after the send.
        val retracting =
            state.value.rows
                .firstOrNull { it.id == messageId }
                ?.reactions
                ?.any { it.mine && it.emoji == emoji } == true
        viewModelScope.launch {
            if (isCommons) {
                if (!meshManager.sendCommonsReaction(conversationId, messageId, emoji)) return@launch
            } else {
                val group = if (isRoom) null else groups.find(conversationId)?.toGroupInfo()
                val recipientId = if (isRoom || group != null) null else conversationId
                meshManager.sendReaction(messageId, emoji, recipientId, group)
            }
            if (!retracting) settings.recordReaction(emoji)
        }
    }

    /**
     * A reaction in the MeshCore room (ADR 2026-11.gsqu's 2026-11-21 amendment): a public post under the board's name, so it
     * takes the composer's gates in its order — connected, a name the plane will post under, the room's consent (asked
     * here, then the tap is made again) — and its refusals' words. Removing one's own says it stays on everyone else's.
     */
    private fun reactMeshcore(
        messageId: String,
        emoji: String,
    ) {
        val now = state.value
        val retracting =
            now.rows
                .firstOrNull { it.id == messageId }
                ?.reactions
                ?.any { it.mine && it.emoji == emoji } == true
        if (!retracting) {
            if (now.publicPostGate != PublicPostGate.Open) {
                _events.tryEmit(R.string.chat_mesh_post_not_connected)
                return
            }
            if (now.meshcoreNameUnpostable) {
                _events.tryEmit(R.string.chat_meshcore_post_name_unpostable)
                return
            }
            if (now.needsPublicConsent) {
                _showPublicConsent.value = true
                return
            }
        }
        viewModelScope.launch {
            when (val outcome = meshManager.sendMeshcoreReaction(messageId, emoji, now.meshcoreHandle)) {
                MeshcoreReactionOutcome.Queued -> {
                    settings.recordReaction(emoji)
                }

                MeshcoreReactionOutcome.RemovedHere -> {
                    _events.tryEmit(R.string.chat_meshcore_reaction_removed_here)
                }

                MeshcoreReactionOutcome.Unaddressable -> {
                    _events.tryEmit(R.string.chat_meshcore_reaction_unaddressable)
                }

                MeshcoreReactionOutcome.Blocked -> {
                    _events.tryEmit(R.string.moderation_text_blocked)
                }

                // A reaction counts as a post for the 30 s floor, and says so; every other refusal is the composer's.
                is MeshcoreReactionOutcome.Refused -> {
                    val words =
                        if (outcome.reason == PublicPostRefusal.TOO_SOON) {
                            R.string.chat_meshcore_reaction_too_soon
                        } else {
                            refusalMessage(outcome.reason)
                        }
                    _events.tryEmit(words)
                }
            }
        }
    }

    /**
     * Pins [messageId] to the top of this chat, or unpins it, as [pinned] says (#42). The caller passes the state it
     * wants rather than asking for a toggle, so a second tap that lands before the bar has caught up does nothing
     * instead of undoing the first. On this phone only: nothing is sent, so nobody else in the chat sees it. A pin past
     * [PinRepository.MAX_PER_CHAT] unpins the thread's oldest, and the screen says so.
     */
    fun setPinned(
        messageId: String,
        pinned: Boolean,
    ) {
        val repo = pins ?: return
        viewModelScope.launch {
            if (repo.setPinned(messageId, pinned, System.currentTimeMillis()) == PinOutcome.PinnedReplacingOldest) {
                _events.tryEmit(R.string.chat_pin_replaced_oldest)
            }
        }
    }

    /**
     * Saves [sticker] to the composer's tray (ADR 2026-11.rk6d) — a bubble's ([asSticker]) or a recent one's — and says
     * so, or that the tray is full. A second tap that lands before the menu has caught up changes nothing.
     */
    fun saveSticker(sticker: Sticker) {
        val repo = stickers ?: return
        viewModelScope.launch {
            when (repo.save(sticker, System.currentTimeMillis())) {
                StickerSaveOutcome.Saved -> _events.tryEmit(R.string.sticker_saved)
                StickerSaveOutcome.Full -> _events.tryEmit(R.string.sticker_tray_full)
                StickerSaveOutcome.AlreadySaved -> Unit
            }
        }
    }

    /** Removes the saved sticker [plainHash] from the tray; its bytes go too unless a message still names them. */
    fun removeSticker(plainHash: String) {
        val repo = stickers ?: return
        viewModelScope.launch { repo.remove(plainHash) }
    }

    /**
     * Sends [sticker] from the tray at once, as a message of its own with no words (ADR 2026-11.rk6d), and leaves the
     * composer's draft and anything staged in it alone. The plaintext is opened from the blob the sticker names and goes
     * through [AttachmentStore.ingestPicked], so it goes out under the identity this phone already holds it by (ADR
     * 2026-10.mptm) and is screened in the Nearby room as a pick is, and [refusalOf] refuses it where the composer would.
     * It takes no Cover faces review: a tray sticker is a picture this phone already sent or received.
     *
     * [replyTo] is the reply the composer is drafting, which the sticker answers; [stickerSent] tells the screen to drop
     * it once the send is accepted. The send guard is the composer's, released when this send ends, accepted or not.
     */
    fun sendSticker(
        sticker: Sticker,
        replyTo: ReplyRef?,
    ) {
        if (stickers == null) return
        sendStickerBytes(sticker.mime, replyTo) { export.plaintext(sticker.blobHash, sticker.blobKey) }
    }

    /**
     * Sends [sticker], one of a pack another app handed Knit (ADR 2026-12.xhy9), from the tray at once, as [sendSticker]
     * sends a saved one: its bytes are read from the pack's rows and take the same ingest, refusal, route and send guard,
     * with no Cover faces review (a sticker, as the keyboard's are). The import kept the bytes Knit's sticker door makes,
     * so the ingest passes them through unchanged: a sticker sent twice goes out under the identity its first send made,
     * and lands in Recent like any sticker this phone sent.
     */
    fun sendPackSticker(
        sticker: PackStickerItem,
        replyTo: ReplyRef?,
    ) {
        val packs = stickerPacks ?: return
        sendStickerBytes(sticker.mime, replyTo) { packs.bytes(sticker.packKey, sticker.stickerId) }
    }

    /**
     * The tray's send: [plaintext] read under the composer's send guard, then through [AttachmentStore.ingestPicked],
     * [refusalOf] and [route] as a message with no words that answers [replyTo]. Refused where the composer is: the
     * bridged room and a commons not joined. A send refused or failed keeps nothing it staged.
     */
    private fun sendStickerBytes(
        mime: String,
        replyTo: ReplyRef?,
        plaintext: suspend () -> ByteArray?,
    ) {
        if (isBridged || state.value.commonsStale) return
        if (_isSending.value) return
        _isSending.value = true
        viewModelScope.launch {
            try {
                // As [send]: a group thread whose row is gone is never sent as a DM (ADR 2026-10.jbsa).
                if (Conversations.kindFor(conversationId) == ConversationKind.GROUP && groups.find(conversationId) == null) {
                    _events.tryEmit(R.string.chat_gone)
                    return@launch
                }
                val plain = plaintext()
                val result = plain?.let { attachments.ingestPicked(it, mime, screen = isRoom, fitBytes = photoFit()) }
                if (result !is AttachmentStore.IngestResult.Success) {
                    _events.tryEmit(R.string.sticker_unavailable)
                    return@launch
                }
                val refusal = refusalOf(result)
                val sent =
                    refusal == null &&
                        route(
                            body = "",
                            attachment = result.ingested,
                            mentions = emptyList(),
                            replyTo = normalizeSelfAuthor(replyTo),
                            styles = emptyList(),
                            declared = DeclaredLangs.NONE,
                            draftTranslatedFrom = null,
                        )
                if (sent) {
                    if (replyTo != null) _stickerSent.tryEmit(Unit)
                } else {
                    // Nothing unsent is kept, as a refused pick keeps nothing.
                    blobs.deleteIfUnreferenced(result.ingested.hash)
                    _events.tryEmit(refusal ?: if (isCommons) R.string.chat_commons_not_joined else R.string.sticker_unavailable)
                }
            } finally {
                _isSending.value = false
            }
        }
    }

    /**
     * Removes [messageId] from this device only, through [LocalMessageDelete]: its row, its reactions, its pin, its
     * per-recipient delivery rows, and (if no other message still references it) its content-addressed attachment
     * blob. Sends nothing over the mesh.
     */
    fun deleteMessage(messageId: String) = deleteMessages(listOf(messageId))

    /**
     * Removes [messageIds] from this device only, as [deleteMessage] removes one, and says so once: an album's Delete
     * removes every picture in it (ADR 2026-12.tpnz). On the application scope, so leaving the chat at once cannot leave
     * some of them behind.
     */
    fun deleteMessages(messageIds: List<String>) {
        if (messageIds.isEmpty()) return
        val rows = state.value.rows
        val doomed = messageIds.distinct().map { id -> id to rows.firstOrNull { it.id == id }?.attachmentHash }
        outliving.launch(Dispatchers.Main.immediate) {
            for ((id, hash) in doomed) localDelete.delete(id, hash)
            _events.tryEmit(R.string.chat_message_deleted)
        }
    }

    /**
     * Blocks [nodeId] locally: their messages/reactions stop being stored, shown, and notified, and their pinned
     * messages are unpinned, so a pin nobody can see no longer takes one of the chat's places.
     */
    fun block(nodeId: String) {
        viewModelScope.launch {
            settings.block(nodeId, peers.find(nodeId)?.deviceTag)
            pins?.unpinFrom(nodeId)
            _events.tryEmit(R.string.chat_user_blocked)
            // Blocking the peer of a DM empties this thread (and hides it from the list), so close the
            // now-confusing screen. Emitted only after the block persists, so navigating away can't
            // cancel the write. Blocking from the Nearby room leaves the room open.
            if (!isRoom) _closeChat.tryEmit(Unit)
        }
    }

    /**
     * Dismisses the room's "never sent over the Internet" notice, for good. Reachable only from that notice's
     * close button — the room is the one thread whose notice offers one (see `dismissable`) — and it stays
     * dismissed across restarts, because the fact it stated is permanent and repeating it is a nag.
     */
    fun dismissRelayNotice() {
        viewModelScope.launch { settings.dismissRelayRoomNotice() }
    }

    /** Unblocks [nodeId], restoring their (never-deleted) message history. */
    fun unblock(nodeId: String) {
        viewModelScope.launch {
            // `SettingsStore.unblock` answers false (revision 180): no toast then.
            if (settings.unblock(nodeId, peers.find(nodeId)?.deviceTag)) _events.tryEmit(R.string.chat_user_unblocked)
        }
    }

    // This chat's mute (ADR 2026-11.sp7k), null in a rig that wires none.
    private val muteHandle = mutes?.let { ChatMuteHandle(it, conversationId, viewModelScope) }

    /** Whether the overflow offers Mute at all: false in a rig that wires no mutes. */
    val canMute: Boolean = muteHandle != null

    /** When this chat's mute ends, null while it is not muted ([ChatMuteHandle.mutedUntil]). */
    val mutedUntil: StateFlow<Long?> = muteHandle?.mutedUntil ?: MutableStateFlow(null)

    /** Mutes this chat's notifications for [span]. */
    fun mute(span: MuteFor) {
        muteHandle?.mute(span)
    }

    /** Ends this chat's mute. */
    fun unmute() {
        muteHandle?.unmute()
    }

    /** What the menu offers for the push-to-talk button: nothing unless one is chosen and a note may go to this chat. */
    val pttOffer: StateFlow<PttOffer> =
        (pttPins?.offer(conversationId) ?: flowOf(PttOffer.NONE))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PttOffer.NONE)

    /** Sends the push-to-talk button's voice notes to this chat, or stops. It never arms the button. */
    fun setPttTarget(on: Boolean) {
        if (on) pttPins?.use(conversationId) else pttPins?.stop(conversationId)
    }

    /**
     * Ingests a picked or keyboard-inserted image and stages it in the input bar. A decode failure is
     * silently ignored, as before — the picture is still sitting in the picker, so there is nothing to
     * explain. A URI [outsideUris] refuses (one naming Knit's own files, from a paste or a keyboard) is never
     * read, and is dropped as quietly. [fromKeyboard] says the keyboard inserted it, which spares a sticker the Cover
     * faces review ([attachPicture]).
     */
    fun attach(
        uri: Uri,
        fromKeyboard: Boolean = false,
    ) {
        if (!outsideUris.admits(uri)) return
        viewModelScope.launch { attachPicture(uri, shared = false, sharedType = null, fromKeyboard = fromKeyboard) }
    }

    /**
     * [attach] for a picture or video another app shared ([app.getknit.knit.ui.share.ShareInbox]), [type] being the
     * type the share declared. Unlike a pick, a failure speaks: the sender left the other app for this composer, and
     * a share that stages nothing reads as Knit ignoring it (#268). A share Knit cannot read at all goes the image
     * way, because without a grant the provider will not say it is a video either; [type] still calls it one.
     *
     * A share [outsideUris] refuses is never read and says what an unreadable one says, so the sender learns
     * nothing about why (#284).
     */
    fun attachShared(
        uri: Uri,
        type: String?,
    ) {
        if (!outsideUris.admits(uri)) {
            val unreadable = AttachmentStore.IngestResult.Reason.Unreadable
            _events.tryEmit(if (type?.startsWith("video/") == true) R.string.chat_video_unreadable else ingestFailureMessage(unreadable))
            return
        }
        viewModelScope.launch { attachPicture(uri, shared = true, sharedType = type) }
    }

    /**
     * Stages the pictures a multiple pick returned as one album (ADR 2026-12.tpnz), each through the still door a single
     * pick takes ([attachPicture]'s ingest and refusals), in the order picked. One URI is a single pick ([attach]). A URI
     * [outsideUris] refuses is dropped as quietly as [attach] drops it. A video in the pick goes nowhere, with a word: a
     * video is sent on its own ([attach]), never as a tile. Past [Album.MAX_PICK] staged pictures the rest are left out, with
     * a word. With Cover faces on, each still opens the review in turn, and joins the album once it is covered.
     */
    fun attachMany(uris: List<Uri>) {
        val admitted = uris.filter(outsideUris::admits)
        if (admitted.size <= 1) {
            admitted.firstOrNull()?.let(::attach)
            return
        }
        viewModelScope.launch {
            photoRefusal()?.let {
                _events.tryEmit(it)
                return@launch
            }
            val videos = admitted.filter { attachments.isVideo(it) }
            if (videos.isNotEmpty()) _events.tryEmit(R.string.chat_album_videos_left_out)
            val stills = admitted - videos.toSet()
            if (FACE_REDACTION_WIRED && settings.coverFacesEnabled.first()) {
                albumReviews.addAll(stills)
                if (pendingReview.value == null) reviewNextInAlbum()
                return@launch
            }
            for (uri in stills) stageInAlbum(attachments.ingest(uri, screen = isRoom, fitBytes = photoFit()))
        }
    }

    /**
     * Opens the Cover faces review on the album pick's next photo (ADR 2026-12.tpnz), skipping one that will not decode,
     * as a single pick drops it; nothing once the pick is through. A moving picture is covered by nothing, as at the
     * single door, and goes straight in.
     */
    private suspend fun reviewNextInAlbum() {
        while (true) {
            val uri = albumReviews.removeFirstOrNull() ?: return
            if (attachments.pictureOf(uri) == AttachmentStore.Picture.MOVING) {
                _events.tryEmit(R.string.redact_motion_not_covered)
                stageInAlbum(attachments.ingest(uri, screen = isRoom, fitBytes = photoFit()))
                continue
            }
            review(PhotoReview.Purpose.AlbumAttach) { decodeWholeOriented(context, uri, PHOTO_MAX_DIMENSION) }
            if (pendingReview.value != null) return
        }
    }

    /**
     * Adds one picture to the album being staged (ADR 2026-12.tpnz), through [stage]'s refusals. A picture already staged
     * on its own joins first; a card, a voice note or a file staged on its own gives way, as one slot does to a new pick.
     * Past [Album.MAX_PICK] the picture is let go, with a word. Anything but a still picture is staged as [stage] would.
     */
    private suspend fun stageInAlbum(result: AttachmentStore.IngestResult) {
        if (result !is AttachmentStore.IngestResult.Success || !result.ingested.joinsAlbum()) {
            stage(result, notifyFailure = true)
            return
        }
        refusalOf(result)?.let { refusal ->
            blobs.deleteIfUnreferenced(result.ingested.hash)
            _events.tryEmit(refusal)
            return
        }
        val single = _pendingAttachment.value
        val album = _pendingAlbum.value.ifEmpty { listOfNotNull(single?.takeIf { it.joinsAlbum() }) }
        if (single != null) {
            _pendingAttachment.value = null
            if (!single.joinsAlbum()) blobs.deleteIfUnreferenced(single.hash)
        }
        if (album.size >= Album.MAX_PICK || album.any { it.hash == result.ingested.hash }) {
            if (album.none { it.hash == result.ingested.hash }) {
                blobs.deleteIfUnreferenced(result.ingested.hash)
                _events.tryEmit(R.string.chat_album_full)
            }
            settleAlbum(album)
            return
        }
        settleAlbum(album + result.ingested)
    }

    /** Stages [album]: two or more pictures as the album, one as a single picture, none as nothing. */
    private fun settleAlbum(album: List<AttachmentStore.Ingested>) {
        if (album.size == 1) {
            _pendingAlbum.value = emptyList()
            _pendingAttachment.value = album.single()
        } else {
            _pendingAlbum.value = album
        }
    }

    /** Takes the picture [hash] out of the album being staged (ADR 2026-12.tpnz); its blob goes unless a message holds it. */
    fun removeFromAlbum(hash: String) {
        val album = _pendingAlbum.value
        val gone = album.firstOrNull { it.hash == hash } ?: return
        settleAlbum(album - gone)
        viewModelScope.launch { blobs.deleteIfUnreferenced(gone.hash) }
    }

    /** Drops the whole album being staged, and any photo still waiting on its review. */
    fun clearAlbum() {
        val album = _pendingAlbum.value
        _pendingAlbum.value = emptyList()
        albumReviews.clear()
        viewModelScope.launch { album.forEach { blobs.deleteIfUnreferenced(it.hash) } }
    }

    /** Whether this staged attachment can be one of an album's pictures: a still or moving picture, never a card, a sticker or a video. */
    private fun AttachmentStore.Ingested.joinsAlbum(): Boolean =
        mime.startsWith("image/") && link == null && video == null && voice == null && name == null && !sticker

    /**
     * [attach]'s and [attachShared]'s door: the video encode for a video, else the image ingest. With Cover faces on,
     * a still photo opens the review first (ADR 2026-10.whkk), except a sticker the keyboard inserted (ADR 2026-11.rk6d).
     */
    private suspend fun attachPicture(
        uri: Uri,
        shared: Boolean,
        sharedType: String?,
        fromKeyboard: Boolean = false,
    ) {
        val video = attachments.isVideo(uri)
        val gate = faceGate(uri, video, fromKeyboard)
        if (gate == FaceGate.Reviewed) return
        if (video) {
            attachVideo(uri)
            return
        }
        val result = attachments.ingest(uri, screen = isRoom, fitBytes = photoFit())
        // The source's header said sticker; the bytes the still door wrote must say so too, or the picture is reviewed
        // after all: an alpha the header claims and the decoder drops, an opaque picture in an RGBA file, or a provider
        // that served other bytes the second time it was opened.
        if (gate == FaceGate.Spared && result is AttachmentStore.IngestResult.Success && !result.ingested.sticker) {
            blobs.deleteIfUnreferenced(result.ingested.hash)
            review { decodeWholeOriented(context, uri, PHOTO_MAX_DIMENSION) }
            return
        }
        val unreadable = (result as? AttachmentStore.IngestResult.Failed)?.reason == AttachmentStore.IngestResult.Reason.Unreadable
        if (shared && unreadable && sharedType?.startsWith("video/") == true) {
            _events.tryEmit(R.string.chat_video_unreadable)
        } else {
            stage(result, notifyFailure = shared)
        }
    }

    /** What Cover faces makes of a picture at [attachPicture]'s door. */
    private enum class FaceGate {
        /** Sent as it is: Cover faces is off, or the picture moves (with the notice). */
        Open,

        /** The review is open; nothing more is done here. */
        Reviewed,

        /** A sticker the keyboard inserted, sent with no review if the ingest writes a sticker too. */
        Spared,
    }

    /**
     * Opens the review for a still picture while Cover faces is on (ADR 2026-10.whkk). This is the photo door: anything
     * here that is neither a video nor an animation is reviewed, even a pick that could not be told apart, so a picture
     * can never slip past uncovered. One that will not decode is dropped by [review], never sent. The one exception is a
     * sticker the keyboard inserted (ADR 2026-11.rk6d): a drawing from its library goes as it is, as a tray send does.
     * Both are asked, the keyboard and the bytes: the keyboard alone also pastes screenshots, and a sticker-shaped pick
     * or paste from elsewhere can be a person cut out of a photo.
     */
    private suspend fun faceGate(
        uri: Uri,
        video: Boolean,
        fromKeyboard: Boolean,
    ): FaceGate {
        if (!FACE_REDACTION_WIRED || !settings.coverFacesEnabled.first()) return FaceGate.Open
        return when {
            video || attachments.pictureOf(uri) == AttachmentStore.Picture.MOVING -> {
                _events.tryEmit(R.string.redact_motion_not_covered)
                FaceGate.Open
            }

            fromKeyboard && attachments.isStickerSource(uri) -> {
                FaceGate.Spared
            }

            else -> {
                review { decodeWholeOriented(context, uri, PHOTO_MAX_DIMENSION) }
                FaceGate.Reviewed
            }
        }
    }

    // Null by a constant in a build without face redaction (FACE_REDACTION_WIRED), so R8 drops the review and the copies.
    private val photoReview: PhotoReview? = if (FACE_REDACTION_WIRED) PhotoReview(viewModelScope, faces) else null

    /**
     * The photo on the review screen before it is staged, with its faces covered (ADR 2026-10.whkk), or null. Opened by
     * every door a still photo comes through while Cover faces is on; nothing is staged until [finishReview].
     */
    val pendingReview: StateFlow<PhotoReview.Pending?> = photoReview?.pending ?: MutableStateFlow(null)

    init {
        // A covered photo's copy for a transfer is kept no longer than a week, even if no photo has been sent since.
        if (FACE_REDACTION_WIRED) viewModelScope.launch(Dispatchers.IO) { val _ = runCatching { CoveredCopies.prune(context.cacheDir) } }
    }

    /**
     * Opens the review over [decode]'s photo, bounded and upright, for [purpose]. A thread that takes no photo refuses
     * one for the composer first, as [stage] would after the review (a transfer's refusals are [offerTransfer]'s); a
     * photo that cannot be decoded is dropped with a word, never sent uncovered.
     */
    private suspend fun review(
        purpose: PhotoReview.Purpose = PhotoReview.Purpose.Attach,
        decode: () -> Bitmap?,
    ) {
        // Every door asks FACE_REDACTION_WIRED first; asked here too, R8 can tell no review is ever opened without it.
        if (!FACE_REDACTION_WIRED) return
        if (purpose == PhotoReview.Purpose.Attach || purpose == PhotoReview.Purpose.AlbumAttach) {
            photoRefusal()?.let {
                _events.tryEmit(it)
                return
            }
        }
        // A provider that throws (a Uri gone since the pick) is a photo that will not decode, not a crash.
        val photo = withContext(Dispatchers.IO) { runCatching(decode).getOrNull()?.let { downscale(it, PHOTO_MAX_DIMENSION) } }
        if (photo == null) {
            _events.tryEmit(R.string.redact_unreadable)
            return
        }
        photoReview?.open(photo, purpose)
    }

    /** Why this thread takes no photo, the refusal [stage] gives one; null where photos go. */
    private fun photoRefusal(): Int? =
        when {
            isBridged -> R.string.chat_mesh_text_only
            state.value.commonsTextOnly -> R.string.chat_commons_text_only
            else -> null
        }

    fun reviewTap(
        x: Float,
        y: Float,
        slop: Float,
    ) {
        photoReview?.tap(x, y, slop)
    }

    fun reviewDraw(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
    ) {
        photoReview?.draw(x0, y0, x1, y1)
    }

    fun reviewToggle(id: Int) {
        photoReview?.toggle(id)
    }

    /** Closes the review; the photo is staged nowhere. An album pick goes on to its next photo (ADR 2026-12.tpnz). */
    fun cancelReview() {
        val album = pendingReview.value?.purpose == PhotoReview.Purpose.AlbumAttach
        photoReview?.cancel()
        if (album) viewModelScope.launch { reviewNextInAlbum() }
    }

    /**
     * Sends the reviewed photo on, covered as the screen showed it: staged through the camera's in-memory door, or
     * offered over the direct transfer it was picked for.
     */
    fun finishReview() {
        // A constant, so R8 drops the purposes along with the rest of the review in a build without face redaction.
        if (!FACE_REDACTION_WIRED) return
        viewModelScope.launch {
            val finished = photoReview?.finish() ?: return@launch
            when (val purpose = finished.purpose) {
                PhotoReview.Purpose.Attach -> {
                    stage(attachments.ingest(finished.bytes, finished.mime, screen = isRoom, fitBytes = photoFit()), notifyFailure = true)
                }

                PhotoReview.Purpose.AlbumAttach -> {
                    stageInAlbum(attachments.ingest(finished.bytes, finished.mime, screen = isRoom, fitBytes = photoFit()))
                    reviewNextInAlbum()
                }

                is PhotoReview.Purpose.Transfer -> {
                    offerCovered(purpose.name, finished.mime, finished.bytes)
                }
            }
        }
    }

    // Null by a constant in a build without the photo editor (BuildConfig.IMAGE_EDITOR), so R8 drops the editor and its
    // renderer.
    private val photoEditor: PhotoEditor? = if (BuildConfig.IMAGE_EDITOR) PhotoEditor(editorWork) else null

    /** The staged photo in the editor (GitHub #25), or null. Nothing staged changes until [finishEdit]. */
    val pendingEdit: StateFlow<PhotoEditor.Pending?> = photoEditor?.pending ?: MutableStateFlow(null)

    /**
     * Opens the staged photo [hash], on its own or one of the album's, in the editor. It is the staged bytes that are
     * edited, never the picked source: with Cover faces on they are already covered, so nothing an edit does can show a
     * face the review hid. Only a still picture is edited ([editable]); one that will not decode is left staged as it
     * is, with a word.
     */
    fun editStaged(hash: String) {
        // Asked here too, so R8 can tell no edit is ever opened without the editor.
        if (!BuildConfig.IMAGE_EDITOR) return
        val staged = stagedPicture(hash)?.takeIf { it.editable() } ?: return
        viewModelScope.launch {
            val photo =
                withContext(Dispatchers.IO) {
                    blobs.bytes(staged.hash)?.let { bytes ->
                        runCatching {
                            decodeWholeOriented(
                                bytes,
                                PHOTO_MAX_DIMENSION,
                            )
                        }.getOrNull()?.let { downscale(it, PHOTO_MAX_DIMENSION) }
                    }
                }
            if (photo == null) {
                _events.tryEmit(R.string.edit_unreadable)
                return@launch
            }
            // Only over the photo still staged: one removed while it decoded is not opened.
            if (stagedPicture(staged.hash) != null) photoEditor?.open(photo, staged.hash)
        }
    }

    /** The staged attachment [hash], on its own or in the album, or null when nothing staged is. */
    private fun stagedPicture(hash: String): AttachmentStore.Ingested? =
        _pendingAttachment.value?.takeIf { it.hash == hash } ?: _pendingAlbum.value.firstOrNull { it.hash == hash }

    /**
     * Whether the editor takes this staged attachment: a still picture, never a moving one, a sticker, a card, a voice
     * note, a video or a file.
     */
    private fun AttachmentStore.Ingested.editable(): Boolean = joinsAlbum() && !animated

    /** Whether the staged attachment [hash] is one the editor takes, for the composer's edit badge. */
    fun canEdit(attachment: AttachmentStore.Ingested): Boolean = BuildConfig.IMAGE_EDITOR && attachment.editable()

    /** Applies one change to the edit on screen, a step undo takes back. */
    fun changeEdit(change: (ImageEdit) -> ImageEdit) {
        photoEditor?.change(change)
    }

    fun undoEdit() {
        photoEditor?.undo()
    }

    fun redoEdit() {
        photoEditor?.redo()
    }

    /** Closes the editor; the staged photo stays as it was. */
    fun cancelEdit() {
        photoEditor?.cancel()
    }

    /**
     * Stages the edited photo in the place of the one it was made from, in the album at the same place, through the
     * same ingest and refusals as any photo; the one it replaces goes unless a message holds it. The editor stays open
     * and busy until then, so the unedited photo is never on screen to send while the edit is ingested. An edit that
     * changed nothing, or whose photo was taken out of the composer meanwhile, stages nothing.
     */
    fun finishEdit() {
        if (!BuildConfig.IMAGE_EDITOR) return
        viewModelScope.launch {
            val edited = photoEditor?.finish() as? PhotoEditor.Finished.Edited ?: return@launch
            try {
                replaceStaged(edited.hash, attachments.ingest(edited.bytes, edited.mime, screen = isRoom, fitBytes = photoFit()))
            } finally {
                photoEditor.close()
            }
        }
    }

    private val _savingEditCopy = MutableStateFlow(false)

    /** Whether [saveEditCopy] is writing a copy, for the editor's spinner. */
    val savingEditCopy: StateFlow<Boolean> = _savingEditCopy.asStateFlow()

    /**
     * Writes the edit on screen to the gallery, leaving the editor open. One copy at a time: a second tap while the first
     * is encoded and written makes no second copy. On the application scope, so leaving the chat while the copy is
     * encoded and written still writes it; only its word is lost with the screen.
     */
    fun saveEditCopy() {
        if (!BuildConfig.IMAGE_EDITOR) return
        if (!_savingEditCopy.compareAndSet(expect = false, update = true)) return
        // On the completion of the job, not in a finally inside it: a job on a scope already cancelled (this screen's,
        // in a rig without the application's) never runs its body, and the spinner would stay up.
        outliving
            .launch(Dispatchers.Main.immediate) {
                val (mime, bytes) = photoEditor?.copy() ?: return@launch
                _events.tryEmit(export.saveEditedPicture(bytes, mime))
            }.invokeOnCompletion { _savingEditCopy.value = false }
    }

    /**
     * Puts [result] where the staged picture [old] is: the single slot, or the same place in the album. A failed ingest,
     * a refusal, or an edit the ingest no longer calls an editable picture (a sticker, by its shape) leaves [old] staged,
     * with a word that the edit was not applied. A picture the album already holds takes no second place: [old] just
     * leaves. When [old] is no longer staged, [result] is let go.
     */
    private suspend fun replaceStaged(
        old: String,
        result: AttachmentStore.IngestResult,
    ) {
        if (result !is AttachmentStore.IngestResult.Success) {
            _events.tryEmit(R.string.edit_not_applied)
            return
        }
        val edited = result.ingested
        val refusal = refusalOf(result) ?: R.string.edit_not_applied.takeUnless { edited.editable() }
        val album = _pendingAlbum.value
        val index = album.indexOfFirst { it.hash == old }
        val single = _pendingAttachment.value?.hash == old
        if (refusal != null || (!single && index < 0)) {
            if (edited.hash != old && album.none { it.hash == edited.hash }) blobs.deleteIfUnreferenced(edited.hash)
            refusal?.let { _events.tryEmit(it) }
            return
        }
        if (edited.hash == old) return
        if (single) {
            _pendingAttachment.value = edited
        } else if (album.any { it.hash == edited.hash }) {
            settleAlbum(album.filterIndexed { i, _ -> i != index })
        } else {
            settleAlbum(album.toMutableList().also { it[index] = edited })
        }
        blobs.deleteIfUnreferenced(old)
    }

    private val _videoEncoding = MutableStateFlow<Float?>(null)

    /** While a picked video is being re-encoded, how far along (0..1); null otherwise. ADR 2026-10.hmfe. */
    val videoEncoding: StateFlow<Float?> = _videoEncoding.asStateFlow()

    private var videoJob: Job? = null

    /**
     * A picked video longer than 61 s, waiting on the sender's "Send the first 61 seconds?" before it is encoded
     * ([durationMs] is its full length, for the question); [orAsFile] is the pick's button, as [attachVideo] takes it.
     */
    data class LongVideo(
        val uri: Uri,
        val durationMs: Long,
        val orAsFile: Boolean,
    )

    private val _longVideo = MutableStateFlow<LongVideo?>(null)

    /** The long video the composer is asking about, or null. ADR 2026-10.hmfe's 2026-10-31 amendment. */
    val longVideo: StateFlow<LongVideo?> = _longVideo.asStateFlow()

    /**
     * Re-encodes a picked video small (ADR 2026-10.hmfe) and stages it, the composer showing the encode's progress
     * meanwhile. Refused up front where a video can never go — the Meshtastic room, and a commons whose relay takes
     * text only — rather than after a half-minute encode. A new pick cancels one still encoding, as does [cancelVideoEncoding] and
     * leaving the chat (the job is the screen's). Every failure speaks: unlike a photo, the user waited for it.
     *
     * A video past 61 s is not encoded until the sender says yes to sending its first 61 ([longVideo], then
     * [sendLongVideo]): its length is read off the container first, so the question comes before the wait rather
     * than a notice after it.
     *
     * [orAsFile] is the file button's pick: a video the encoder cannot read or encode is still a file, so it goes out
     * as-is through [attachAsFile] rather than being refused. One that stays too big after shrinking does not: past
     * the ceiling it is past the 8 MB file cap too, and the message names Direct file send.
     */
    private fun attachVideo(
        uri: Uri,
        orAsFile: Boolean = false,
    ) {
        if (isBridged || state.value.commonsTextOnly) {
            _events.tryEmit(R.string.chat_video_text_only)
            return
        }
        videoJob?.cancel()
        _longVideo.value = null
        videoJob =
            viewModelScope.launch {
                // A length the container does not give (null) falls to the encode, which reads the video itself and
                // says what it makes of it.
                val durationMs = attachments.videoDurationMs(uri)
                if (durationMs != null && VideoEncodePolicy.cuts(durationMs)) {
                    _longVideo.value = LongVideo(uri, durationMs, orAsFile)
                } else {
                    encodeVideo(uri, orAsFile)
                }
            }
    }

    /** "Send the first 61 seconds?" answered yes: the video the question was about is encoded, cut, and staged. */
    fun sendLongVideo() {
        val ask = _longVideo.value ?: return
        _longVideo.value = null
        videoJob?.cancel()
        videoJob = viewModelScope.launch { encodeVideo(ask.uri, ask.orAsFile) }
    }

    /** "Send the first 61 seconds?" answered no: nothing is encoded or staged. */
    fun dismissLongVideo() {
        _longVideo.value = null
    }

    /** [attachVideo]'s encode and stage, once the video is one Knit sends as it is or the sender agreed to the cut. */
    private suspend fun encodeVideo(
        uri: Uri,
        orAsFile: Boolean,
    ) {
        _videoEncoding.value = 0f
        try {
            when (val result = attachments.ingestVideo(uri, screen = isRoom) { _videoEncoding.value = it }) {
                is AttachmentStore.IngestResult.Failed -> {
                    val tooLarge = result.reason == AttachmentStore.IngestResult.Reason.TooLarge
                    when {
                        tooLarge -> _events.tryEmit(R.string.chat_video_too_large)
                        orAsFile -> attachAsFile(uri)
                        else -> _events.tryEmit(R.string.chat_video_unreadable)
                    }
                }

                is AttachmentStore.IngestResult.Success -> {
                    stage(result, notifyFailure = true)
                }
            }
        } finally {
            _videoEncoding.value = null
        }
    }

    /** Stops a video encode the composer is showing; nothing is staged. */
    fun cancelVideoEncoding() {
        videoJob?.cancel()
        videoJob = null
    }

    /**
     * Ingests a picked **file** of any type and stages it. Unlike [attach] every failure speaks up: a file
     * refused for its size cannot be shrunk the way a photo is, and one refused for being an app package is
     * a decision rather than an accident, so silence would read as the app doing nothing. A URI [outsideUris]
     * refuses is never read, not even to ask whether it is a video, and is unreadable as far as the sender is told.
     */
    fun attachFile(uri: Uri) {
        if (!outsideUris.admits(uri)) {
            _events.tryEmit(R.string.chat_transfer_unreadable)
            return
        }
        viewModelScope.launch {
            val coverFaces = FACE_REDACTION_WIRED && settings.coverFacesEnabled.first()
            // A video is a video whichever button picked it (ADR 2026-10.hmfe's amendment): sent as-is it would be
            // refused past 8 MB, and under it would go out with no poster, as a file bubble on our side.
            if (attachments.isVideo(uri)) {
                if (coverFaces) _events.tryEmit(R.string.redact_motion_not_covered)
                attachVideo(uri, orAsFile = true)
                return@launch
            }
            // A photo picked as a file goes out as a photo (the file door hands an image back to the image door), so
            // with Cover faces on it is reviewed like one, after the same refusal the file door gives.
            val picture = if (coverFaces) attachments.pictureOf(uri) else AttachmentStore.Picture.NONE
            if (picture == AttachmentStore.Picture.STILL) {
                refusalForFile()?.let {
                    _events.tryEmit(it)
                    return@launch
                }
                review { decodeWholeOriented(context, uri, PHOTO_MAX_DIMENSION) }
                return@launch
            }
            if (picture == AttachmentStore.Picture.MOVING) _events.tryEmit(R.string.redact_motion_not_covered)
            attachAsFile(uri)
        }
    }

    /**
     * Stages a file Knit wrote itself (a field log or a crash report from Diagnostics, #287), handed over as bytes.
     * There is no URI to ask [outsideUris] about: Knit's own provider is refused on a URI's word because another app
     * could name it (ADR 2026-11.vdx4), and these bytes never left the process. The rest is [attachFile]'s: the same
     * refusals, every one of them spoken, and the same ingest.
     */
    fun attachOwnFile(file: OwnFile) {
        viewModelScope.launch {
            refusalForFile()?.let {
                _events.tryEmit(it)
                return@launch
            }
            stage(attachments.ingestFileBytes(file.bytes, file.name, file.mime, screen = isRoom), notifyFailure = true)
        }
    }

    /** [attachFile]'s refusals and ingest, the bytes sent as they are. */
    private suspend fun attachAsFile(uri: Uri) {
        refusalForFile()?.let {
            _events.tryEmit(it)
            return
        }
        stage(attachments.ingestFile(uri, screen = isRoom), notifyFailure = true)
    }

    // --- direct file transfer (transfer/TransferManager) ---

    private val _showTransferConsent = MutableStateFlow<TransferConsent?>(null)

    /** The direct-transfer disclosure on screen, and what it is standing in front of, or null. See [sendFileDirectly]. */
    val showTransferConsent: StateFlow<TransferConsent?> = _showTransferConsent.asStateFlow()

    private val _transferPickerNeeded = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * Fires once the disclosure stands accepted and a file may be picked. The screen answers it by opening the
     * document picker, which is a composable's job — the same hand-off [locationPermissionNeeded] makes.
     */
    val transferPickerNeeded: SharedFlow<Unit> = _transferPickerNeeded.asSharedFlow()

    private val _directSend = MutableStateFlow<DirectSendSheet?>(null)

    /** The file-or-models sheet on screen (ADR 2026-11.ejn8), or null. Never shown where no model could go. */
    val directSend: StateFlow<DirectSendSheet?> = _directSend.asStateFlow()

    /**
     * The overflow item was tapped. Refuse here rather than after the picker: somebody who hunts down a 2 GB
     * video and is only then told this thread cannot take one has been made to work for nothing. Then the
     * disclosure, once per device, and then the picker.
     */
    fun sendFileDirectly() {
        viewModelScope.launch {
            refusalForTransfer()?.let {
                _events.tryEmit(it)
                return@launch
            }
            if (settings.directTransferConsented.first()) {
                chooseWhatToSend()
            } else {
                _showTransferConsent.value = TransferConsent(incoming = false)
            }
        }
    }

    /**
     * The picker, unless this phone holds translation models the peer can take: then the sheet asks which first
     * (ADR 2026-11.ejn8). Read at the tap, so a model downloaded a moment ago is offered.
     */
    private fun chooseWhatToSend() {
        val models = sendableModels()
        if (models.isEmpty()) _transferPickerNeeded.tryEmit(Unit) else _directSend.value = DirectSendSheet.Choose(models)
    }

    /**
     * The models this phone may offer: none unless translation is packaged and switched on. Every peer that takes a
     * direct transfer can be offered them, since a build that cannot install them takes the archive as a file.
     */
    private fun sendableModels(): List<ModelChoice> {
        val translation = translation ?: return emptyList()
        if (!translationOn.value) return emptyList()
        return translation.models.value
            .filterValues { it == SttModelState.Ready }
            .keys
            .sortedWith(compareBy({ it.from.code }, { it.to.code }))
            .map { ModelChoice(it.pin, it.from, it.to, it.bytes) }
    }

    // Where one pin of a models offer stands on this phone, for its card (ADR 2026-11.ejn8): a direction already here
    // or downloading is held; one this build's table does not pin is another version's.
    private fun modelStanding(pin: Long): ModelStanding {
        val direction = TranslateDirection.ofPin(pin) ?: return ModelStanding.Unknown
        val state = translation?.models?.value?.get(direction)
        return if (state == SttModelState.Ready || state is SttModelState.Downloading) ModelStanding.Held else ModelStanding.New
    }

    /** The sheet's "A file": on to the document picker. */
    fun chooseFileToSend() {
        _directSend.value = null
        _transferPickerNeeded.tryEmit(Unit)
    }

    /** The sheet's "Translation models": on to the list. */
    fun chooseModelsToSend() {
        _directSend.update { sheet -> sheet?.let { DirectSendSheet.PickModels(it.models) } }
    }

    fun dismissDirectSend() {
        _directSend.value = null
    }

    /** Offers the translation models [pins] to this DM's peer as one bundle over a direct link (ADR 2026-11.ejn8). */
    fun offerModels(pins: List<Long>) {
        _directSend.value = null
        if (pins.isEmpty()) return
        viewModelScope.launch {
            refusalForTransfer()?.let {
                _events.tryEmit(it)
                return@launch
            }
            val outcome = transfers.offerModels(conversationId, pins)
            if (outcome is OfferOutcome.Refused) _events.tryEmit(transferRefusalMessage(outcome.refusal))
        }
    }

    /**
     * Records the disclosure, lowers it and carries on to whatever raised it — the picker on this side, the
     * offer being answered on the other. One tap does both, as [acceptLocationConsent] does: the sheet's
     * button says what the tap behind it said.
     */
    fun acceptTransferConsent() {
        val request = _showTransferConsent.value ?: return
        viewModelScope.launch {
            settings.acceptDirectTransferConsent()
            _showTransferConsent.value = null
            val id = request.transferId
            if (id == null) chooseWhatToSend() else startAccept(id)
        }
    }

    /** Lowers the disclosure without recording anything, so the next attempt asks again. */
    fun dismissTransferConsent() {
        _showTransferConsent.value = null
    }

    /**
     * Offers the file at [uri] to this DM's peer over a one-shot Wi-Fi Direct link; the bytes never ride the mesh.
     * With Cover faces on, a still photo opens the review first and goes as its covered copy, at the size a photo is
     * sent in the chat ([PHOTO_MAX_DIMENSION]), the only size the faces are looked for at; a video or an animation
     * goes as it is, with the notice, as a file of any other type does (ADR 2026-10.whkk).
     */
    fun offerTransfer(uri: Uri) {
        // The transfer reads [uri] minutes from now, as Knit; one naming Knit's own files is never offered (#284).
        if (!outsideUris.admits(uri)) {
            _events.tryEmit(R.string.chat_transfer_unreadable)
            return
        }
        viewModelScope.launch {
            refusalForTransfer()?.let {
                _events.tryEmit(it)
                return@launch
            }
            if (FACE_REDACTION_WIRED && settings.coverFacesEnabled.first()) {
                val picture = attachments.pictureOf(uri)
                if (picture == AttachmentStore.Picture.STILL) {
                    val original = withContext(Dispatchers.IO) { attachments.displayName(uri) }
                    // The name's extension is the covered copy's, set once it is encoded ([CoveredCopies.nameFor]).
                    review(PhotoReview.Purpose.Transfer(original.orEmpty())) {
                        decodeWholeOriented(context, uri, PHOTO_MAX_DIMENSION)
                    }
                    return@launch
                }
                if (picture == AttachmentStore.Picture.MOVING || attachments.isVideo(uri)) {
                    _events.tryEmit(R.string.redact_motion_not_covered)
                }
            }
            val outcome = transfers.offer(conversationId, uri.toString())
            if (outcome is OfferOutcome.Refused) _events.tryEmit(transferRefusalMessage(outcome.refusal))
        }
    }

    /**
     * Offers a reviewed photo's covered bytes over the direct transfer it was picked for, from a copy in the cache
     * ([CoveredCopies]): the transfer reads its source when the link is up, and again on a Retry. The thread is asked
     * again first, since the review may have taken a while.
     */
    private suspend fun offerCovered(
        original: String,
        mime: String,
        bytes: ByteArray,
    ) {
        refusalForTransfer()?.let {
            _events.tryEmit(it)
            return
        }
        val name = CoveredCopies.nameFor(original, mime)
        val copy =
            withContext(Dispatchers.IO) { runCatching { CoveredCopies.write(context.cacheDir, name, bytes) }.getOrNull() }
        if (copy == null) {
            _events.tryEmit(R.string.chat_transfer_unreadable)
            return
        }
        val outcome = transfers.offer(conversationId, Uri.fromFile(copy).toString())
        if (outcome is OfferOutcome.Refused) _events.tryEmit(transferRefusalMessage(outcome.refusal))
    }

    /** Calls this thread's peer (experimental). The call screen opens from the call layer; a refusal is a toast. */
    fun startCall() = placeCall(CallKind.LIVE)

    /**
     * Calls this thread's peer as a walkie-talkie over the mesh (§3.11); a peer without one is a toast. In a group, joins
     * the group's mesh call instead (ADR 2026-11.ry36): the session its members' beacons offer, or a new one; the call
     * screen opens on the join. The thread's band's Join comes here too.
     */
    fun startMeshCall() {
        val entry = groupWalkie?.takeIf { Conversations.kindFor(conversationId) == ConversationKind.GROUP }
        if (entry == null) {
            placeCall(CallKind.WALKIE)
            return
        }
        // A group joins its call: the offered session, or a new one its HERE beacons then offer to the rest.
        viewModelScope.launch {
            val joined = entry.join(conversationId) ?: return@launch
            if (joined.join == GroupJoin.BUSY) _events.tryEmit(R.string.chat_call_busy)
        }
    }

    /** The call screen, for the card of the group call this phone is in. */
    fun openGroupCall() {
        groupWalkie?.open()
    }

    private fun placeCall(kind: CallKind) {
        val calls = calls ?: return
        viewModelScope.launch {
            val refusal =
                refusalForCall(kind) ?: refusalForMeshCall(kind) ?: when (calls.start(conversationId, kind)) {
                    null -> null
                    CallRefusal.BUSY -> R.string.chat_call_busy
                    CallRefusal.SELF -> R.string.chat_call_needs_dm
                    CallRefusal.NO_LIVE -> R.string.chat_mesh_call_peer_too_old
                    CallRefusal.NO_RELAY -> R.string.chat_call_no_relay
                }
            refusal?.let { _events.tryEmit(it) }
        }
    }

    /** A mesh call goes only toward a pinned profile carrying [Protocol.CAP_WALKIE] (C-3.11-1). */
    private suspend fun refusalForMeshCall(kind: CallKind): Int? =
        R.string.chat_mesh_call_peer_too_old.takeIf {
            kind == CallKind.WALKIE && (peers.find(conversationId)?.capabilities ?: 0L) and Protocol.CAP_WALKIE == 0L
        }

    /**
     * Why this thread cannot be called, or null when it can: a DM only, and a live call toward a pinned profile carrying
     * [Protocol.CAP_CALL] (C-3.1-2) — a build without it would swallow the offer and the call would ring out unheard. A
     * mesh call needs [Protocol.CAP_WALKIE] alone ([refusalForMeshCall]): a build may take that kind only. No nearness
     * test: a call rides the Internet plane as readily as the radios.
     */
    private suspend fun refusalForCall(kind: CallKind): Int? {
        val members = groups.find(conversationId)?.let { GroupMembersStore.decode(it.members) }.orEmpty()
        if (isRoom || isBridged || members.isNotEmpty()) return R.string.chat_call_needs_dm
        if (kind == CallKind.LIVE && (peers.find(conversationId)?.capabilities ?: 0L) and Protocol.CAP_CALL == 0L) {
            return R.string.chat_call_peer_too_old
        }
        return null
    }

    /**
     * Why this thread cannot take a large file, or null when it can: a DM only, toward a pinned profile
     * carrying [Protocol.CAP_DIRECT_TRANSFER] (the [refusalForFile] rule — gate the send on a fact the peer
     * told us, never the affordance), and a peer this phone can see right now, since the offer has to be
     * answered while both are still in range. This phone must be one that may host the group (ADR 2026-10.w3dw).
     */
    private suspend fun refusalForTransfer(): Int? {
        // A group is a roster, not a row: the group repository answers for every id (a relaxed double included),
        // so the same members test refusalForFile uses is the honest one here.
        val members = groups.find(conversationId)?.let { GroupMembersStore.decode(it.members) }.orEmpty()
        if (isRoom || isBridged || members.isNotEmpty()) return R.string.chat_transfer_needs_dm
        if (!transfers.mayOffer()) return R.string.chat_transfer_cannot_host
        if ((peers.find(conversationId)?.capabilities ?: 0L) and Protocol.CAP_DIRECT_TRANSFER == 0L) {
            return R.string.chat_transfer_peer_too_old
        }
        if (meshManager.neighbors.value.none { it.nodeId == conversationId }) return R.string.chat_transfer_peer_not_nearby
        return null
    }

    /**
     * Answers an incoming offer. Accepting is the moment this phone's radio changes hands and a file starts
     * arriving in shared storage, so on the first direct transfer it reads the disclosure first.
     */
    fun acceptTransfer(id: String) {
        viewModelScope.launch {
            if (settings.directTransferConsented.first()) {
                startAccept(id)
            } else {
                val models = transfers.states.value[id]?.models != null
                _showTransferConsent.value = TransferConsent(incoming = true, transferId = id, models = models)
            }
        }
    }

    private suspend fun startAccept(id: String) {
        transfers.accept(id)?.let { _events.tryEmit(transferRefusalMessage(it)) }
    }

    fun declineTransfer(id: String) {
        viewModelScope.launch { transfers.decline(id) }
    }

    fun cancelTransfer(id: String) {
        viewModelScope.launch { transfers.cancel(id) }
    }

    /**
     * Offers the file of a transfer that ended short again, from its card. The thread's refusals come first,
     * as they do for the overflow item. The disclosure does not, because this phone has sent the file before.
     */
    fun retryTransfer(id: String) {
        viewModelScope.launch {
            refusalForTransfer()?.let {
                _events.tryEmit(it)
                return@launch
            }
            val outcome = transfers.retry(id)
            if (outcome !is OfferOutcome.Refused) return@launch
            _events.tryEmit(transferRefusalMessage(outcome.refusal))
            if (outcome.refusal == TransferRefusal.Unreadable) retrySources.update { it + (id to false) }
        }
    }

    /**
     * Checks, once per row, whether the file a sender's Retry would send can still be read ([retrySources]). Rows
     * are taken from the window as they become eligible, so a transfer that fails while the chat is open is
     * checked then.
     */
    private fun watchRetrySources() {
        viewModelScope.launch {
            windowed
                .filterNotNull()
                .map { window ->
                    window.messages
                        .filter { it.kind == MessageEntity.KIND_FILE_TRANSFER }
                        .mapNotNull { row -> TransferRecord.decode(row.body)?.takeIf { it.retryable(live = false) } }
                        .associateBy { it.id }
                }.distinctUntilChanged()
                .collect { candidates ->
                    candidates.forEach { (id, record) ->
                        if (id !in retrySources.value) {
                            // The file still readable, or every model still installed (ADR 2026-11.ejn8).
                            val readable = transfers.retryReadable(record)
                            retrySources.update { it + (id to readable) }
                        }
                    }
                }
        }
    }

    /**
     * Why this thread cannot take a file, or null when it can.
     *
     * The composer already hides the "File" item where [ChatUiState.canSendFile] is false, so for a picked
     * file this only re-states a decision the UI made. The share sheet is why it exists: a file arriving
     * from another app is drained on the chat's first composition, before the state combine has read a
     * single peer row, so a check against the rendered state would refuse every capable peer exactly once —
     * and refuse it with the wrong reason. Reading the repositories directly has no such window, and
     * [isRoom] is settled at construction.
     *
     * Returns a string resource, or null. Not `@StringRes`-annotated: a nullable `Int?` boxes, and the
     * annotation only applies to a primitive.
     */
    private suspend fun refusalForFile(): Int? {
        if (isRoom) return R.string.chat_share_needs_chat
        val members = groups.find(conversationId)?.let { GroupMembersStore.decode(it.members) }.orEmpty()
        val me = identity.nodeId()
        val audience = if (members.isEmpty()) listOf(conversationId) else members.filter { it != me }
        val capable =
            audience.isNotEmpty() &&
                audience.all { (peers.find(it)?.capabilities ?: 0L) and Protocol.CAP_FILES != 0L }
        return if (capable) null else R.string.chat_file_peer_too_old
    }

    /**
     * Ingests a photo just taken with the in-app camera ([app.getknit.knit.ui.camera.PhotoCapture]) and
     * stages it exactly like a picked one. The bytes arrive in memory and are never written to disk.
     *
     * Unlike [attach] this **does** surface a failure: the shot exists nowhere else, so silently
     * dropping it would look like the camera simply did nothing.
     */
    fun attachCaptured(jpeg: ByteArray) {
        viewModelScope.launch {
            // Cover faces on: the shot is reviewed before it is stored at all, so its uncovered pixels never reach the
            // blob store and are gone with this array (ADR 2026-10.whkk).
            if (FACE_REDACTION_WIRED && settings.coverFacesEnabled.first()) {
                review { decodeWholeOriented(jpeg, PHOTO_MAX_DIMENSION) }
                return@launch
            }
            stage(
                attachments.ingest(jpeg, "image/jpeg", screen = isRoom, fitBytes = photoFit()),
                notifyFailure = true,
            )
        }
    }

    /**
     * Stages an ingested image, or handles its verdict. Only the public Nearby room screens a picture on
     * the way out, and it **blocks** one flagged as explicit outright; a DM or a group never screens, so its
     * ingest is never flagged — its receivers screen what arrives and hide it behind their own Content
     * filtering toggle (ADR 2026-10.9rh6).
     */
    private suspend fun stage(
        result: AttachmentStore.IngestResult,
        notifyFailure: Boolean,
    ) {
        when (result) {
            is AttachmentStore.IngestResult.Success -> {
                val refusal = refusalOf(result)
                if (refusal != null) {
                    // Nothing unsent is kept: the staged blob goes with the refusal.
                    blobs.deleteIfUnreferenced(result.ingested.hash)
                    _events.tryEmit(refusal)
                } else if (_pendingAlbum.value.isNotEmpty() && result.ingested.joinsAlbum()) {
                    // A picture attached while an album is staged (a paste, the keyboard, a share) joins it (ADR 2026-12.tpnz).
                    stageInAlbum(result)
                } else {
                    // A staged card gives way to whatever the user attached on purpose (one slot), and so does an album.
                    _pendingAttachment.value?.takeIf { it.link != null && result.ingested.link == null }?.let { card ->
                        blobs.deleteIfUnreferenced(card.hash)
                    }
                    if (_pendingAlbum.value.isNotEmpty()) clearAlbum()
                    _pendingAttachment.value = result.ingested
                }
            }

            is AttachmentStore.IngestResult.Failed -> {
                if (notifyFailure) _events.tryEmit(ingestFailureMessage(result.reason))
            }
        }
    }

    /**
     * Why this thread takes no [result], as the message to show, or null when it may be sent. Shared by the composer's
     * staging ([stage]) and the sticker tray's send ([sendSticker]), so neither door skips a refusal.
     */
    @StringRes
    private fun refusalOf(result: AttachmentStore.IngestResult.Success): Int? =
        when {
            // The Meshtastic room carries one line of text and nothing beside it: `sendPublicPost` takes a string, so
            // anything staged here would sit in the composer and then vanish at send. The composer already offers no
            // picker and tells the keyboard it takes no images, so what reaches this is the share sheet — which lists the
            // room, because sharing *text* into it is a fair thing to want. One refusal at the funnel covers every route.
            isBridged -> {
                R.string.chat_mesh_text_only
            }

            // A commons whose relay takes no attachments for it (S-7.4-5): the bytes would have no way there.
            state.value.commonsTextOnly -> {
                R.string.chat_commons_text_only
            }

            // Hard block in the broadcast room, the one scope that screens.
            isRoom && result.flagged -> {
                if (result.ingested.video != null) R.string.moderation_video_blocked else R.string.moderation_image_blocked
            }

            else -> {
                null
            }
        }

    /**
     * Starts recording a voice note. The recording shows at once, as [VoicePhase.Starting], and the microphone opens
     * behind it without the main thread waiting (#414). A release, a slide to cancel or leaving the chat ends it all the
     * same while it is still opening. When the microphone can't be opened — held by a call or another app — the
     * recording goes again and the composer says so, rather than showing a recorder that captures silence. The caller
     * has already cleared the `RECORD_AUDIO` gate.
     *
     * [locked] starts a hands-free recording directly (the accessibility tap path); hold-to-talk starts
     * unlocked and flips via [lockVoiceRecording] when the user slides up.
     */
    fun startVoiceRecording(locked: Boolean = false) {
        if (_voiceRecording.value != null) return
        _voiceRecording.value = VoiceRecording(elapsedMs = 0L, amplitude = 0f, locked = locked, phase = VoicePhase.Starting)
        recordingAskedAt = SystemClock.elapsedRealtime()
        recordingJob =
            viewModelScope.launch {
                if (!recorder.start()) {
                    _voiceRecording.value = null
                    _events.tryEmit(R.string.chat_voice_record_failed)
                    return@launch
                }
                while (true) {
                    val elapsed = recorder.elapsedMs()
                    // Stop cleanly at the cap rather than letting the recorder run on: the note is still
                    // staged, so a user who talks past five minutes keeps what they said instead of losing it.
                    if (elapsed >= VoiceRecorder.MAX_DURATION_MS) {
                        stopVoiceRecordingAndStage()
                        return@launch
                    }
                    _voiceRecording.value =
                        _voiceRecording.value?.copy(
                            elapsedMs = elapsed,
                            amplitude = recorder.amplitude(),
                            phase = VoicePhase.Recording,
                        )
                    delay(VOICE_TICK_MS)
                }
            }
    }

    /** Switches an in-progress hold-to-talk recording to hands-free; the user slid up off the button. */
    fun lockVoiceRecording() {
        _voiceRecording.value = _voiceRecording.value?.copy(locked = true)
    }

    /**
     * Ends the recording and stages it for review, exactly as a picked photo is staged — so the user hears
     * it back before sending, and can still add text or a reply quote to it.
     *
     * A recording too short to have said anything is discarded rather than staged: releasing the button by
     * accident is common, and an unsendable 0.2 s blip in the composer is worse than nothing happening.
     */
    fun stopVoiceRecordingAndStage() {
        val ended = _voiceRecording.value?.takeIf { it.phase != VoicePhase.Finishing } ?: return
        recordingJob?.cancel()
        recordingJob = null
        // Decide on the *elapsed time* before touching the recorder. A press too short to have encoded a
        // frame is the common fumble, and taking it through stop() is what made it look like a hardware
        // failure: MediaRecorder.stop() throws a bare RuntimeException when the encoder produced nothing,
        // so a tap logged a scary warning and toasted "couldn't record". Cancelling instead resets the
        // recorder cleanly and says the one useful thing — hold the button.
        val tooShort = recorder.elapsedMs() < VoiceRecorder.MIN_DURATION_MS
        if (tooShort) {
            recorder.cancel()
            _voiceRecording.value = null
            // Held long enough, and the microphone still had not opened: the phone's fault, not the finger's.
            val heldMs = SystemClock.elapsedRealtime() - recordingAskedAt
            val neverOpened = ended.phase == VoicePhase.Starting && heldMs >= VoiceRecorder.MIN_DURATION_MS
            _events.tryEmit(if (neverOpened) R.string.chat_voice_record_failed else R.string.chat_voice_too_short)
            return
        }
        _voiceRecording.value = ended.copy(amplitude = 0f, phase = VoicePhase.Finishing)
        viewModelScope.launch {
            try {
                stageRecording(recorder.stop())
            } finally {
                _voiceRecording.value = null
            }
        }
    }

    /** Stages the note in [bytes], or says why there is none; null is a recording that came to nothing. */
    private suspend fun stageRecording(bytes: ByteArray?) {
        if (bytes == null) {
            _events.tryEmit(R.string.chat_voice_record_failed)
            return
        }
        // Second gate, on the bytes rather than the clock: the encoder can lag the button, so a press
        // held just past the threshold may still have produced less audio than it looked like.
        // durationMs is pure header arithmetic, so this costs nothing.
        if ((VoiceAudio.durationMs(bytes) ?: 0) < VoiceRecorder.MIN_DURATION_MS) {
            _events.tryEmit(R.string.chat_voice_too_short)
            return
        }
        when (val result = attachments.ingestVoice(bytes)) {
            // The description rides on the staged attachment itself: the review row reads it from
            // there, and MeshManager writes it onto the row it creates, against the (possibly
            // ciphertext) hash that row will actually hold.
            is AttachmentStore.IngestResult.Success -> stage(result, notifyFailure = false)

            is AttachmentStore.IngestResult.Failed -> _events.tryEmit(R.string.chat_voice_record_failed)
        }
    }

    /** Abandons an in-progress recording — the user slid to cancel. Nothing is ingested, so there's no GC. */
    fun cancelVoiceRecording() {
        if (_voiceRecording.value?.phase == VoicePhase.Finishing) return
        recordingJob?.cancel()
        recordingJob = null
        _voiceRecording.value = null
        recorder.cancel()
    }

    /** Plays (or pauses, when it's already the loaded note) the voice note stored under [hash]. */
    fun playVoice(
        hash: String,
        key: String?,
    ) = voicePlayer.play(hash, key)

    /** Scrubs the loaded voice note to [positionMs]; ignored unless [hash] is the note that is loaded. */
    fun seekVoice(
        hash: String,
        positionMs: Int,
    ) = voicePlayer.seek(hash, positionMs)

    /**
     * Discards the staged attachment; its blob (ingested on pick or on finishing a recording) is GC'd unless
     * a sent message references it. A staged voice note's description rides on the attachment itself, so it
     * goes with it — nothing separate to clear.
     */
    fun clearAttachment() {
        val pending = _pendingAttachment.value ?: return
        _pendingAttachment.value = null
        // Removing a card is a decision about this draft: the same link is not fetched again until the draft
        // is emptied or sent, and a fetch still running for it is cancelled by the epoch bump.
        pending.link?.let { card ->
            dismissedUrl = card.url
            draftEpoch.value++
        }
        viewModelScope.launch { blobs.deleteIfUnreferenced(pending.hash) }
    }

    /** A held video's plaintext, for the player: [AttachmentExport.plaintext]. */
    suspend fun videoBytes(
        hash: String,
        key: String?,
    ): ByteArray? = export.plaintext(hash, key)

    /** Saves a held video to `Movies/Knit` (ADR 2026-10.hmfe), the video half of [saveAttachment]. */
    fun saveVideo(
        hash: String,
        key: String?,
        mime: String?,
    ) {
        viewModelScope.launch { _events.tryEmit(export.saveVideo(hash, key, mime)) }
    }

    /**
     * Saves a held voice note to `Recordings/Knit` (`Music/Knit` before Android 12) and toasts the result:
     * [AttachmentExport.saveVoice]. [sentAt] is the row's, which names the file.
     */
    fun saveVoice(
        hash: String,
        key: String?,
        mime: String?,
        sentAt: Long,
    ) {
        viewModelScope.launch { _events.tryEmit(export.saveVoice(hash, key, mime, sentAt)) }
    }

    /**
     * Exports the attachment blob [hash] to the public `Pictures/Knit` folder and toasts the result:
     * [AttachmentExport.savePicture], which says why [key] and [mime] are the tapped row's.
     */
    fun saveAttachment(
        hash: String,
        key: String?,
        mime: String?,
    ) {
        viewModelScope.launch { _events.tryEmit(export.savePicture(hash, key, mime)) }
    }

    /**
     * The user's "Tap to download" on a large attachment only Bluetooth could bring (ADR 2026-10.js2p): recorded on
     * the message rows by the mesh, which then fetches it over any plane. The card gives way to the progress ring
     * once bytes arrive, and to the bubble once they land.
     */
    fun downloadAttachment(hash: String) {
        viewModelScope.launch { meshManager.downloadAttachment(hash) }
    }

    /**
     * A tap on a received file's bubble. A file saved before opens straight from that copy; one never saved,
     * or whose copy has since been moved or deleted, goes to the storage picker through [saveNeeded], and
     * [saveAttachmentTo] opens it once written (ADR 2026-09.7ad3, [AttachmentExport.savedCopy]). A risky file
     * ([FileTypes.isRisky]) never comes here — the screen asks first and saves it, and nothing opens it.
     */
    fun openAttachment(pending: PendingSave) {
        viewModelScope.launch {
            val copy = export.savedCopy(pending)
            if (copy != null) _savedFiles.tryEmit(copy) else _saveNeeded.tryEmit(pending)
        }
    }

    /**
     * Writes a received **file** attachment to the document [dest] the user just picked and opens it unless it is
     * risky: [AttachmentExport.writeTo], which says why a file only ever opens from the user's own copy.
     */
    fun saveAttachmentTo(
        pending: PendingSave,
        dest: Uri,
    ) {
        viewModelScope.launch {
            val written = export.writeTo(pending, dest)
            _events.tryEmit(written.message)
            written.opened?.let { _savedFiles.tryEmit(it) }
        }
    }

    /** A message's text was copied to the clipboard; surface the confirmation toast. */
    fun onMessageCopied() {
        _events.tryEmit(R.string.chat_message_copied)
    }

    /**
     * Reads one more page of history, for a reader who has scrolled to the oldest loaded message.
     *
     * Grows from the limit the *rendered* window was fetched with, not from [windowLimit], so the window
     * advances exactly one page per call and calls arriving while a page is still in flight are absorbed
     * rather than stacking — the screen drives this from a `snapshotFlow` over the visible range, and Room
     * answers asynchronously. (The screen's own latch is what keeps one fling to one page; this keeps the
     * two from compounding.)
     */
    fun loadOlder() {
        val window = windowed.value ?: return
        if (window.messages.size < window.limit) return // the whole thread is already loaded
        windowLimit.compareAndSet(window.limit, (window.limit + ChatWindow.PAGE).coerceAtMost(ChatWindow.MAX))
    }

    /**
     * Grows the window until [messageId] is inside it, for a tapped reply quote whose original is older than
     * anything loaded. One query rather than paging blindly toward it: [MessageRepository.depthOf] answers
     * how deep the message sits from the newest end, which is exactly the window that reaches it.
     *
     * A message that is no longer stored — retention trimmed it — reports depth 0 and is left alone, which
     * keeps the screen's existing behaviour of quietly ignoring a quote it cannot follow.
     */
    fun revealMessage(messageId: String) {
        viewModelScope.launch {
            val depth = messages.depthOf(conversationId, messageId)
            if (depth <= 0) return@launch
            windowLimit.update { current -> maxOf(current, depth.coerceAtMost(ChatWindow.MAX)) }
        }
    }

    /** Chat is on screen: suppress this conversation's notifications and clear any active one (the user is reading). */
    fun onChatForeground() {
        chatForeground.value = true
        notifier.setVisibleConversation(conversationId)
        resumeLocation()
    }

    // The rows already handed to the mesh as read this session, so a row that stays on screen is reported once.
    private val reportedRead = HashSet<String>()

    /**
     * [ids] — messages other people wrote — sat on screen long enough to count as read (ADR 2026-11.z6jw). Passed
     * to the mesh only while the chat is in the foreground and only for a DM or a group; the mesh drops what it must not
     * tell (the setting off, an author whose build cannot read it). Main-thread-confined, like the screen's collector.
     */
    fun onRowsSeen(ids: Set<String>) {
        if (!chatForeground.value) return
        val kind = Conversations.kindFor(conversationId)
        if (kind != ConversationKind.DM && kind != ConversationKind.GROUP) return
        val fresh = ids.filter { reportedRead.add(it) }
        if (fresh.isEmpty()) return
        viewModelScope.launch { meshManager.onMessagesRead(fresh) }
    }

    /**
     * Chat left the screen: resume notifying for this conversation's incoming messages. A voice note being recorded
     * stops and is staged, as at the cap: its recorder would otherwise run on behind another screen, Home or the lock
     * screen, recording live audio wherever a call holds the microphone in the background (security shape 18).
     */
    fun onChatBackground() {
        chatForeground.value = false
        notifier.setVisibleConversation(null)
        pauseLocation()
        stopVoiceRecordingAndStage()
    }

    // Wall clock of the last typing cue we sent, so we throttle to at most one per TYPING_SEND_INTERVAL_MS
    // while the user edits (see onUserTyping). Main-thread-confined (the screen's snapshotFlow collector).
    private var lastTypingSentAt = 0L

    /**
     * The user changed the (non-empty) draft: emit a best-effort "now typing" cue, throttled to at most one per
     * [TYPING_SEND_INTERVAL_MS] and only while the chat is foregrounded. Fires immediately on the first keystroke
     * after an idle gap (the throttle window has elapsed), so the indicator appears promptly on the other side.
     * Cheap and fire-and-forget — the screen may call this on every keystroke, with the field's [text].
     */
    fun onUserTyping(text: String) {
        // Never in the bridged room: there is nobody on the far side to show a cue to, and the frame it would
        // mint carries no room of its own, so `MeshManager.sendTyping` would publish it as a *Nearby* cue.
        // Nor in a commons: its scope carries no typing frame (§7.4), and the same Nearby misroute would follow.
        if (isBridged || isCommons) return
        // The restore is not a keystroke: the screen's collector reports the stored draft being put back the
        // same way it reports a typed character, and a cue for it shows the peer "typing…" with nothing to
        // follow. The first report past it is the user, and from then on every one is.
        if (text == restored) return
        restored = null
        val now = System.currentTimeMillis()
        if (!chatForeground.value || now - lastTypingSentAt < TYPING_SEND_INTERVAL_MS) return
        lastTypingSentAt = now
        viewModelScope.launch { meshManager.sendTyping(conversationId) }
    }

    /**
     * Releases the microphone and silences playback when the chat goes away. The recorder holds an exclusive
     * system resource that no other app can take back, so an abandoned recording must not outlive the screen
     * that started it; playback stops because a voice note continuing to sound from a thread the user has
     * navigated away from reads as a bug, not a feature.
     */
    override fun onCleared() {
        screenGone = true
        recordingJob?.cancel()
        recorder.cancel()
        voicePlayer.stop()
        locationJob?.cancel()
    }

    private companion object {
        /** How long the draft must rest on a link before its card is fetched. */
        const val PREVIEW_DEBOUNCE_MS = 600L

        /** How long the draft must rest before its language is read for the translate hint (ADR 2026-10.t2h6). */
        const val DRAFT_READ_MS = 600L

        /** The most a send waits for its link's card ([attachmentForSend]); a slower site sends the text alone. */
        const val SEND_CARD_HOLD_MS = 5_000L

        /** Send a typing cue at most this often while actively editing (< the receiver's ~12 s hold, so a peer
         *  who keeps typing re-cues before their indicator would expire). */
        const val TYPING_SEND_INTERVAL_MS = 8_000L

        /** Recording UI refresh — fast enough for a level meter to look live, slow enough to stay cheap. */
        const val VOICE_TICK_MS = 60L

        /** How often an open chat re-asks which call to put first: a route or a neighbour can come or go meanwhile. */
        const val MESH_CALL_RECHECK_MS = 5_000L
    }
}

/** What a chat's other people declared reading (ADR 2026-10.t2h6): [name] is the peer's, in a one-to-one chat. */
data class DeclaredReaders(
    val lang: TranslateLang,
    val name: String?,
)

/**
 * The composer's suggestion: [direction] from the draft's language into the chat's, [declared] when the chat's people
 * said what they read (by [by], the peer's name, in a one-to-one chat) rather than the words said what they write.
 */
data class DraftHint(
    val direction: TranslateDirection,
    val declared: Boolean = false,
    val by: String? = null,
)

/**
 * Every translation this process holds, every model's state, Content filtering's switch and the reader's language
 * (ADR 2026-10.t2h6).
 */
data class TranslateView(
    val translations: Map<String, MessageTranslation>,
    val models: Map<TranslateDirection, SttModelState>,
    val filterOn: Boolean,
    val reader: TranslateLang? = null,
)

// The translation kept on [this] row, or null when there is none (or a half-written one, which nothing writes).
private fun MessageEntity.storedTranslation(): StoredTranslation? {
    val text = translation ?: return null
    val from = translationFrom ?: return null
    val to = translationTo ?: return null
    return StoredTranslation(text, TranslateLang(from), TranslateLang(to), translationFlagged, translationGuessed)
}

/**
 * The voice bubbles' speech offer (ADR 2026-10.am8d): where the shared model stands, each note asked for in this
 * process by its attachment hash, and what the model's download costs.
 */
data class VoiceSpeechView(
    val model: SttModelState,
    val notes: Map<String, NoteStt>,
    val modelBytes: Long,
)
