package app.getknit.knit.ui.chat

import android.content.ClipData
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.text.format.Formatter
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.then
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WifiCalling3
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.maxTextLength
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.getknit.knit.BuildConfig
import app.getknit.knit.R
import app.getknit.knit.TextLimits
import app.getknit.knit.call.LiveGroupCall
import app.getknit.knit.call.SttModelState
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.draft.Draft
import app.getknit.knit.data.emoji.EmojiCatalogLoader
import app.getknit.knit.data.emoji.RecentReactions
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.PeerRename
import app.getknit.knit.data.message.QuoteLabels
import app.getknit.knit.data.message.groupNameForDisplay
import app.getknit.knit.data.relay.AttachmentRelay
import app.getknit.knit.data.relay.AttachmentWait
import app.getknit.knit.data.relay.FreeUploadOffer
import app.getknit.knit.data.relay.RelayReach
import app.getknit.knit.data.relay.dismissable
import app.getknit.knit.data.relay.marksNotRelayed
import app.getknit.knit.demo.DemoComposeCommand
import app.getknit.knit.demo.DemoComposer
import app.getknit.knit.di.FACE_REDACTION_WIRED
import app.getknit.knit.di.TRANSLATE_WIRED
import app.getknit.knit.identity.PeerLabel
import app.getknit.knit.location.GeoUri
import app.getknit.knit.mesh.ArrivingFile
import app.getknit.knit.mesh.TransportHealth
import app.getknit.knit.mesh.lora.LoraSizeHint
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.BodyStyle
import app.getknit.knit.mesh.protocol.LinkCard
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleKey
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.StyleSpans
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.normalizeSingleLine
import app.getknit.knit.notifications.MuteFor
import app.getknit.knit.ptt.PttOffer
import app.getknit.knit.translate.InputLanguageTally
import app.getknit.knit.translate.TranslateDirection
import app.getknit.knit.translate.TranslateLang
import app.getknit.knit.ui.camera.PhotoCapture
import app.getknit.knit.ui.components.Avatar
import app.getknit.knit.ui.components.ConnectionStatusRow
import app.getknit.knit.ui.components.GroupAvatar
import app.getknit.knit.ui.components.KnitStitchIndicator
import app.getknit.knit.ui.components.MuteChoices
import app.getknit.knit.ui.components.PeerNameText
import app.getknit.knit.ui.components.PermissionDeniedDialog
import app.getknit.knit.ui.components.RoomAvatar
import app.getknit.knit.ui.components.longPressOverTaps
import app.getknit.knit.ui.components.noAutofillMenu
import app.getknit.knit.ui.components.peerBadge
import app.getknit.knit.ui.components.skeletonBlockColor
import app.getknit.knit.ui.components.skeletonPulseAlpha
import app.getknit.knit.ui.components.verticalScrollIndicator
import app.getknit.knit.ui.edit.PhotoEditorScreenContent
import app.getknit.knit.ui.icons.KnitIcons
import app.getknit.knit.ui.image.BlobImage
import app.getknit.knit.ui.image.backdropRequest
import app.getknit.knit.ui.image.thumbBitmap
import app.getknit.knit.ui.image.thumbRatio
import app.getknit.knit.ui.launchOrSay
import app.getknit.knit.ui.openLocation
import app.getknit.knit.ui.openLocationSettings
import app.getknit.knit.ui.openUrl
import app.getknit.knit.ui.preview.KnitPreview
import app.getknit.knit.ui.preview.PREVIEW_NOW
import app.getknit.knit.ui.preview.PreviewMedia
import app.getknit.knit.ui.redact.RedactReviewScreenContent
import app.getknit.knit.ui.share.ShareInbox
import app.getknit.knit.ui.theme.KnitMotion
import app.getknit.knit.ui.theme.LocalChatAppearance
import app.getknit.knit.ui.theme.knitColors
import app.getknit.knit.ui.theme.readableOn
import app.getknit.knit.ui.theme.rememberPressScale
import app.getknit.knit.ui.theme.scaledBy
import app.getknit.knit.ui.translate.DraftTranslateLine
import app.getknit.knit.ui.translate.DraftTranslateUi
import app.getknit.knit.ui.translate.TranslateDraftButton
import app.getknit.knit.ui.translate.TranslateFromDialog
import app.getknit.knit.ui.translate.TranslateMeteredDialog
import app.getknit.knit.ui.translate.TranslateModelOfferDialog
import app.getknit.knit.ui.translate.TranslateToDialog
import app.getknit.knit.ui.translate.TranslationBlock
import app.getknit.knit.ui.translate.TranslationShown
import app.getknit.knit.ui.translate.TranslationToggle
import app.getknit.knit.ui.translate.translationShown
import app.getknit.knit.ui.update.PeerUpdateUi
import app.getknit.knit.ui.update.PeerUpdateViewModel
import app.getknit.knit.ui.update.UpdateConsent
import app.getknit.knit.ui.update.UpdateEvent
import app.getknit.knit.ui.update.UpdateHintLine
import app.getknit.knit.ui.update.UpdateRequestCard
import app.getknit.knit.ui.update.openInstallGrant
import app.getknit.knit.ui.util.countText
import app.getknit.knit.ui.util.rememberCurrentTimeMillis
import app.getknit.knit.ui.voice.MicGate
import app.getknit.knit.ui.voice.SpeechModelOfferDialog
import app.getknit.knit.ui.voice.VoiceNoteBubble
import app.getknit.knit.ui.voice.VoiceNotePreview
import app.getknit.knit.ui.voice.VoicePlayer
import app.getknit.knit.ui.voice.VoiceRecordingBar
import app.getknit.knit.ui.voice.VoiceStopButton
import app.getknit.knit.ui.voice.formatDuration
import app.getknit.knit.ui.voice.rememberMicGate
import app.getknit.knit.ui.voice.voiceTranscriptView
import app.getknit.knit.update.AskState
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import java.time.Instant
import java.time.ZoneId

// Grace period before the send button shows a spinner, so a fast send never flashes one; it surfaces
// only for a genuinely slow send (chiefly the first after a cold start — the one-time model load).
private const val SEND_SPINNER_DELAY_MS = 300L

// How long a message someone else wrote must stay on screen before it counts as read (ADR 2026-11.z6jw): long
// enough that flinging past a thread reads nothing, short enough that glancing at a reply does.
private const val READ_DWELL_MS = 600L

// How long a chat that has just come up, with its draft back, sits out taps that do something (#418). It is drawn over
// the button or row that opened it, so the second tap of a double tap there landed in it: on the round button, which sent
// the waiting draft or opened the photo picker, or on a card's Join or Decline. Longer than the 300 ms the platform allows
// between the taps of a double tap, because people's second taps are often later than that.
private const val CHAT_SETTLE_MS = 500L

/** What the composer's trailing button currently is — the three states it crossfades between. */
private enum class SendAction { Sending, Send, Attach, Save }

// Hold-to-talk gesture slop, in pixels. Generous on purpose: these are one-handed thumb gestures, and an
// accidental cancel loses a recording the user can't get back, so the thresholds sit well past ordinary
// finger jitter. Up locks hands-free; left cancels.
private const val LOCK_SLOP_PX = 120f
private const val CANCEL_SLOP_PX = 160f

// The long-press menu's quick-reaction row geometry (see ReactionPicker): a 48 dp cell + 4 dp gap, the row's
// 8 dp side padding twice, and the fewest recents worth showing beside the "+".
private const val QUICK_CELL_PITCH_DP = 52
private const val QUICK_ROW_PADDING_DP = 16
private const val MIN_QUICK_REACTIONS = 4

@Composable
fun ChatScreen(
    conversationId: String,
    onBack: () -> Unit,
    onOpenProfile: (nodeId: String) -> Unit,
    onOpenGroupDetails: (conversationId: String) -> Unit,
    onOpenMessageDetails: (messageId: String) -> Unit,
    // A commons' room details (its members, its relay, Leave); defaulted for every caller that opens no commons.
    onOpenCommonsDetails: (conversationId: String) -> Unit = {},
    // The message a search hit opened the thread on, or null to open at the newest — see ChatScreenContent.
    jumpToMessageId: String? = null,
    // A hit handed back by this thread's own scoped search (ADR 2026-10.4cyt), and the call that clears it once used.
    handedJumpId: String? = null,
    onHandedJumpConsumed: () -> Unit = {},
    // "Search" in the overflow: the search screen scoped to this thread.
    onSearch: () -> Unit = {},
    // "Media, links and files" in the overflow (ADR 2026-11.dgvf): this thread's attachments and links.
    onOpenMedia: () -> Unit = {},
    viewModel: ChatViewModel = koinViewModel { parametersOf(conversationId) },
    // A DM's peer update (ADR 2026-11.29m7), kept out of ChatViewModel; inert in a build without peer updates.
    updates: PeerUpdateViewModel = koinViewModel { parametersOf(conversationId) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val updateHint by updates.hint.collectAsStateWithLifecycle()
    val updateRequest by updates.request.collectAsStateWithLifecycle()
    val updateOwnSize by updates.ownSize.collectAsStateWithLifecycle()
    val updateStaged by updates.staged.collectAsStateWithLifecycle()
    val updateInstalling by updates.installing.collectAsStateWithLifecycle()
    val updateConsent by updates.consent.collectAsStateWithLifecycle()
    // Before Android's "Install unknown apps" screen, which Knit needs once to install its own update.
    var showUpdateGrant by remember { mutableStateOf(false) }
    val pinned by viewModel.pinned.collectAsStateWithLifecycle()
    val mutedUntil by viewModel.mutedUntil.collectAsStateWithLifecycle()
    val pttOffer by viewModel.pttOffer.collectAsStateWithLifecycle()
    val isSending by viewModel.isSending.collectAsStateWithLifecycle()
    val pendingAttachment by viewModel.pendingAttachment.collectAsStateWithLifecycle()
    val stagedAttachmentRelay by viewModel.stagedAttachmentRelay.collectAsStateWithLifecycle()
    val linkPreviewLoading by viewModel.linkPreviewLoading.collectAsStateWithLifecycle()
    val videoEncoding by viewModel.videoEncoding.collectAsStateWithLifecycle()
    val longVideo by viewModel.longVideo.collectAsStateWithLifecycle()
    val showPublicConsent by viewModel.showPublicConsent.collectAsStateWithLifecycle()
    val stagedLocation by viewModel.stagedLocation.collectAsStateWithLifecycle()
    val meshCallFirst by viewModel.meshCallFirst.collectAsStateWithLifecycle()
    val groupCall by viewModel.groupCall.collectAsStateWithLifecycle()
    val peerOnline by viewModel.peerOnline.collectAsStateWithLifecycle()
    val showLocationConsent by viewModel.showLocationConsent.collectAsStateWithLifecycle()
    val showTransferConsent by viewModel.showTransferConsent.collectAsStateWithLifecycle()
    val directSend by viewModel.directSend.collectAsStateWithLifecycle()
    val freeUploadOffer by viewModel.freeUploadOffer.collectAsStateWithLifecycle()
    val voiceRecording by viewModel.voiceRecording.collectAsStateWithLifecycle()
    val voicePlayback by viewModel.voicePlayback.collectAsStateWithLifecycle()
    val voiceSpeech by viewModel.voiceSpeech.collectAsStateWithLifecycle()
    // The note a Transcribe tap was for while the speech model was not on the phone: the download offer is up.
    var speechOffer by remember { mutableStateOf<Pair<String, String?>?>(null) }
    // The offline translation spike (ADR 2026-10.t2h6): null where it is not wired, by the constant, so R8 drops the
    // screen's translate paths in a build without it (a flow's null is a value R8 cannot see).
    val translateView = if (TRANSLATE_WIRED) viewModel.translateView.collectAsStateWithLifecycle().value else null
    val translateAsk = if (TRANSLATE_WIRED) viewModel.translateAsk.collectAsStateWithLifecycle().value else null
    // A Translate whose model would download over a metered route: the reader is asked first.
    var translateMetered by remember { mutableStateOf<Pair<ChatRow, TranslateDirection>?>(null) }
    val arrivals by viewModel.arrivals.collectAsStateWithLifecycle()
    val recentReactions by viewModel.recentReactions.collectAsStateWithLifecycle()
    // Saved with its formatting: the stock saver keeps the words and drops their styles (ADR 2026-10.p95v).
    val inputState = rememberComposerState()
    val shareInbox = koinInject<ShareInbox>()
    // Warm the emoji catalog (parse + per-glyph font check, once per process, off the main thread) as soon as
    // a chat is open, so the reaction picker's sheet composes its grid on its first frame instead of a skeleton.
    val emojiCatalog = koinInject<EmojiCatalogLoader>()
    LaunchedEffect(emojiCatalog) { emojiCatalog.load() }
    // Mentions the user inserted via autocomplete, draft-local alongside inputState (per the AGENTS.md
    // gotcha, draft state stays in the screen, not the ViewModel/DataStore). Filtered against the final
    // text on send so a mention whose "@name" was deleted doesn't ship. Saved with the field's words.
    val pendingMentions = rememberComposerMentions()
    // Translating the draft before it is sent (ADR 2026-10.t2h6's amendment). The field holds the translation once it
    // is done; [draftOriginal] is what Undo puts back, and [draftTranslatedFrom] what the line above the field names.
    val draftHint = if (TRANSLATE_WIRED) viewModel.draftHint.collectAsStateWithLifecycle().value else null
    val draftTranslation = if (TRANSLATE_WIRED) viewModel.draftTranslation.collectAsStateWithLifecycle().value else null
    var draftTranslatedFrom by remember { mutableStateOf<TranslateLang?>(null) }
    // The language the field's translation is in: what the message declares when it is sent as it stands.
    var draftTranslatedTo by remember { mutableStateOf<TranslateLang?>(null) }
    var draftTranslatedGuessed by remember { mutableStateOf(false) }
    var draftOriginal by remember { mutableStateOf<String?>(null) }
    // The original's formatting, which a translation drops (its words moved) and Undo puts back with the text.
    var draftOriginalSpans by remember { mutableStateOf<List<StyleSpan>>(emptyList()) }
    LaunchedEffect(draftTranslation) {
        val done = draftTranslation as? ChatViewModel.DraftTranslation.Done ?: return@LaunchedEffect
        inputState.setTextAndPlaceCursorAtEnd(done.text)
        draftOriginal = done.original
        draftTranslatedFrom = done.from
        draftTranslatedTo = done.to
        draftTranslatedGuessed = done.guessed
        viewModel.onDraftTranslationApplied()
    }
    // A sent or emptied draft holds no translation.
    LaunchedEffect(inputState) {
        snapshotFlow { inputState.text.isEmpty() }.collect { empty ->
            if (empty) {
                draftTranslatedFrom = null
                draftTranslatedTo = null
                draftOriginal = null
            }
        }
    }
    // The keyboard language each edit was typed with (ADR 2026-10.t2h6's 2026-10-29 amendment): what a sent message
    // declares it was written in, unless it was mostly pasted or shared in. Draft-local, cleared with the field.
    val inputLanguages = remember { InputLanguageTally() }
    val inputMethods = LocalContext.current.getSystemService(InputMethodManager::class.java)
    if (TRANSLATE_WIRED) {
        LaunchedEffect(inputState) {
            var last = inputState.text.length
            snapshotFlow { inputState.text.length }.collect { length ->
                if (length == 0) inputLanguages.clear() else inputLanguages.onEdit(length - last, keyboardLanguage(inputMethods))
                last = length
            }
        }
    }
    // The reply and the edit the field's words are for, saved with them (ComposerSession): a rotation or a screen opened
    // over the chat that lost an edit left its words to be saved as the draft and sent as a new message.
    val composer = rememberComposerSession()
    // The message being replied to (draft-local like inputState/pendingMentions, per the AGENTS.md
    // gotcha), rendered as a quote above the input until the reply is sent or cancelled. Null otherwise.
    // Lives here (not in the content) because the clearInput collector below must reset it atomically
    // with the input text and pending mentions.
    var replyingTo by composer::replyingTo
    // A sent message of ours whose words the field holds for editing (ADR 2026-12.awwd), with the draft it displaced.
    // Screen-local like [replyingTo]: the draft row never sees the edit's words (onDraftChanged is held while it runs).
    val editing by composer::editing
    // Ends an edit, saved or cancelled: the field gets back the draft, mentions, reply and translation it held before. A
    // translation still running is the edit's, and goes. The words put back are no keystroke, so they send no cue.
    val endEdit: () -> Unit = {
        composer.endEdit(inputState, pendingMentions)?.let { held ->
            viewModel.abandonDraftTranslation()
            held.stashTranslation.let { mark ->
                draftOriginal = mark.original
                draftOriginalSpans = mark.originalSpans
                draftTranslatedFrom = mark.from
                draftTranslatedTo = mark.to
                draftTranslatedGuessed = mark.guessed
            }
            viewModel.onDraftPutBack(held.stashText)
        }
    }
    // A ticking clock so each bubble's relative timestamp ("2 min ago") recomposes as time passes;
    // System.currentTimeMillis() alone is not a tracked read and would freeze at first composition.
    val now by rememberCurrentTimeMillis()
    val context = LocalContext.current

    // Modern Android Photo Picker — needs no runtime permission. Photos (GIFs included) and videos, which are
    // re-encoded small before they are staged (ADR 2026-10.hmfe).
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            uri?.let(viewModel::attach)
        }
    // The same picker taking several at once, sent as one album (ADR 2026-12.tpnz). One picked goes the single way.
    val albumPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Album.MAX_PICK)) { uris ->
            if (uris.isNotEmpty()) viewModel.attachMany(uris)
        }
    val pendingAlbum by viewModel.pendingAlbum.collectAsStateWithLifecycle()

    // The storage picker, for everything that is not a photo. Also permission-free: the grant rides the
    // returned Uri, so Knit reads the bytes without ever holding storage access of its own.
    val filePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::attachFile)
        }

    // The same picker for a direct transfer, which goes to the peer over a one-shot Wi-Fi Direct link rather
    // than as an attachment: any size, never the mesh, never the blob store (transfer/TransferManager). It is
    // opened by the ViewModel rather than the tap, so the thread's refusals and the disclosure come first.
    val largeFilePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::offerTransfer)
        }
    LaunchedEffect(Unit) {
        viewModel.transferPickerNeeded.collect { largeFilePicker.launchOrSay(context, arrayOf(ANY_MIME)) }
    }

    // Where a received file goes (ADR 2026-09.7ad3): the shared opener asks before a risky file is saved, and
    // opens anything else from the copy the user saved it to, through the picker the first time.
    val fileOpener =
        rememberFileOpener(
            saveNeeded = viewModel.saveNeeded,
            savedFiles = viewModel.savedFiles,
            onOpen = viewModel::openAttachment,
            onWriteTo = viewModel::saveAttachmentTo,
        )

    // Suppress message notifications while the chat is on screen, and clear any active one. The NavHost
    // back-stack entry is this composable's LifecycleOwner, so navigating away pauses (and popping
    // disposes) the screen — both paths re-enable notifications so messages arriving elsewhere notify.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        viewModel.onChatForeground()
                    }

                    Lifecycle.Event.ON_PAUSE -> {
                        viewModel.onChatBackground()
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            viewModel.onChatBackground()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Surface one-shot results (e.g. image saved) as toasts; a toast shows over the fullscreen Dialog,
    // unlike a Scaffold snackbar which the viewer would cover.
    LaunchedEffect(Unit) {
        viewModel.events.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    LaunchedEffect(Unit) {
        updates.events.collect { event ->
            when (event) {
                is UpdateEvent.Message -> Toast.makeText(context, event.text, Toast.LENGTH_SHORT).show()
                UpdateEvent.OpenInstallGrant -> showUpdateGrant = true
            }
        }
    }

    // "Send location": the ViewModel says when a position may be sought (the disclosure stands accepted), and
    // the grant is a composable's to ask for, so the asking happens here and hands back to `startLocation`.
    // A refusal the system will not ask about again gets the one route left, this app's settings page.
    var locationDeniedForGood by remember { mutableStateOf(false) }
    val locationDeniedMessage = stringResource(R.string.chat_location_denied)
    val locationGate =
        rememberLocationGate(
            onDenied = { permanently ->
                if (permanently) {
                    locationDeniedForGood = true
                } else {
                    Toast.makeText(context, locationDeniedMessage, Toast.LENGTH_LONG).show()
                }
            },
        )
    LaunchedEffect(Unit) {
        viewModel.locationPermissionNeeded.collect { locationGate.runOrRequest(viewModel::startLocation) }
    }
    if (locationDeniedForGood) {
        PermissionDeniedDialog(
            icon = Icons.Filled.LocationOn,
            title = R.string.chat_location_denied_title,
            body = R.string.chat_location_denied_settings,
            onDismiss = { locationDeniedForGood = false },
        )
    }

    // A sticker sent as a reply answered it: the reply goes, and the words typed beside it stay (ADR 2026-11.rk6d).
    LaunchedEffect(Unit) {
        viewModel.stickerSent.collect { replyingTo = null }
    }
    val savedStickerHashes by viewModel.savedStickerHashes.collectAsStateWithLifecycle()
    // The tray and the long-press Save sticker, where the build wires them. A tap sends with the reply being drafted,
    // read as it is sent.
    val stickers =
        if (viewModel.stickersWired) {
            remember(savedStickerHashes) {
                StickerUi(
                    actions = StickerActions(savedStickerHashes, viewModel::saveSticker, viewModel::removeSticker),
                    saved = viewModel.savedStickers,
                    recent = viewModel.recentStickers,
                    onSend = { sticker -> viewModel.sendSticker(sticker, replyingTo) },
                    packs = viewModel.stickerPackTabs,
                    onSendPack = { sticker -> viewModel.sendPackSticker(sticker, replyingTo) },
                )
            }
        } else {
            null
        }

    // A saved edit hands the field back to the draft it displaced; Back ends an edit before it leaves the chat. Keyed on
    // the message, so a save that lands after another edit began never ends that one.
    LaunchedEffect(Unit) {
        viewModel.editDone.collect { messageId -> if (composer.editing?.messageId == messageId) endEdit() }
    }
    // An edit whose message is gone (deleted from its menu, or by a block) or can no longer be edited (restored past the
    // edit window, out of edits) could only be refused: it ends, and the draft comes back. Read from the stored row, so a
    // message merely paged out of the window keeps its edit.
    LaunchedEffect(editing?.messageId) {
        val messageId = editing?.messageId ?: return@LaunchedEffect
        viewModel.canStillEdit(messageId).collect { open ->
            if (!open && composer.editing?.messageId == messageId) endEdit()
        }
    }
    BackHandler(enabled = editing != null) { endEdit() }
    // Clear the input only once a message is accepted and sent (not when it's blocked for abuse).
    LaunchedEffect(Unit) {
        viewModel.clearInput.collect {
            // An edit begun while the send was on its way keeps its words; the sent draft leaves its stash instead.
            composer.onDraftSent(inputState, pendingMentions)
            // Signal the field is now empty so the ViewModel releases its double-submit guard; releasing
            // only after the text is gone closes the last window where a rapid tap could re-send a draft.
            viewModel.onInputCleared()
        }
    }
    // Drain any payload handed in from the system share sheet (see ShareInbox): prefill the text draft
    // and stage the image through attachShared(), the picker's attach() path, so it inherits ingest-time
    // screening and the "send anyway?" / hard-block handling, but says so when the share cannot be read.
    // consume() is single-shot, so only the chat opened right after the share-target picker prefills —
    // normal chat opens see nothing.
    LaunchedEffect(Unit) {
        shareInbox.consume()?.let { shared ->
            shared.text?.let { if (it.isNotEmpty()) inputState.setTextAndPlaceCursorAtEnd(it) }
            shared.imageUri?.let { viewModel.attachShared(it.toUri(), shared.imageType) }
            // A shared *file* lands only where one can be sent — and the refusal is the ViewModel's, not
            // ours: this runs on first composition, before the state combine has read a peer row, so a
            // check against `state.canSendFile` here would refuse every capable peer exactly once.
            shared.fileUri?.let { viewModel.attachFile(it.toUri()) }
            // A log Knit wrote itself, handed over as bytes from Diagnostics (#287); never a URI.
            shared.ownFile?.let { viewModel.attachOwnFile(it) }
        }
    }
    // Put back what was left in this thread's composer and never sent. One-shot (the ViewModel hands the
    // stored text over once), and it defers to anything already in the field, so the share-sheet prefill
    // above wins on the one open that has one. The composer's collectors report this set like a keystroke;
    // the ViewModel knows the text it handed over and treats that report as no edit (no cue, no re-save).
    var draftBack by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val restored = viewModel.consumeRestoredDraft()
        // Text and styles in one edit, so the restore reports as the row it came from (ADR 2026-09.qtg9).
        // Never into an edit restored after process death, whose stash holds this draft and hands it back as it ends.
        composer.putBackStoredDraft(inputState, restored)
        draftBack = true
    }
    // Debug trailer director: on the Nearby room, drive the REAL composer from scripted DemoComposer
    // commands — type char-by-char (which fires the real typing cue via MessageInput's snapshotFlow) then
    // send through the same path as the button. DEMO_DIRECTOR is a compile-time false in release, so R8
    // dead-code-eliminates this whole block; it never ships.
    if (BuildConfig.DEMO_DIRECTOR) {
        val demoComposer = koinInject<DemoComposer>()
        LaunchedEffect(conversationId) {
            if (conversationId != Conversations.NEARBY) return@LaunchedEffect
            demoComposer.commands.collect { cmd ->
                when (cmd) {
                    is DemoComposeCommand.Type -> {
                        val typed = StringBuilder()
                        cmd.text.forEach { ch ->
                            typed.append(ch)
                            inputState.setTextAndPlaceCursorAtEnd(typed.toString())
                            delay(cmd.perCharMs)
                        }
                    }

                    // clearInput (collected above) resets the field once the send is accepted.
                    DemoComposeCommand.Send -> {
                        viewModel.send(inputState.text.toString())
                    }
                }
            }
        }
    }
    // Blocking the peer of a DM hides this whole thread, so leave the now-empty screen.
    LaunchedEffect(Unit) {
        viewModel.closeChat.collect { onBack() }
    }
    val clipboard = LocalClipboard.current
    val copyScope = rememberCoroutineScope()

    // A photo under review takes over the screen the same way, its faces covered before anything is staged (ADR
    // 2026-10.whkk). Back is Cancel: the photo is staged nowhere. Never in a build without face redaction.
    val pendingReview = if (FACE_REDACTION_WIRED) viewModel.pendingReview.collectAsStateWithLifecycle().value else null
    pendingReview?.let { review ->
        BackHandler(onBack = viewModel::cancelReview)
        val photo = remember(review.photo) { review.photo.asImageBitmap() }
        RedactReviewScreenContent(
            photo = photo,
            redaction = review.redaction,
            search = review.search,
            onTap = viewModel::reviewTap,
            onDraw = viewModel::reviewDraw,
            onToggle = viewModel::reviewToggle,
            onDone = viewModel::finishReview,
            onCancel = viewModel::cancelReview,
            sending = review.sending,
        )
        return
    }

    // A staged photo in the editor takes over the screen the same way (GitHub #25); nothing staged changes until Done.
    // Never in a build without the editor.
    val pendingEdit = if (BuildConfig.IMAGE_EDITOR) viewModel.pendingEdit.collectAsStateWithLifecycle().value else null
    pendingEdit?.let { edit ->
        val savingCopy by viewModel.savingEditCopy.collectAsStateWithLifecycle()
        // Keyed by this opening of the editor, not the photo: the editor's saved state (an open dialog, typed text, a
        // crop) belongs to this edit, and an edit is not restored after the process dies, so what was saved for the last
        // one never reaches the next, the same photo picked again included.
        key(edit.session) {
            PhotoEditorScreenContent(
                photo = edit.photo,
                edit = edit.edit,
                canUndo = edit.history.canUndo,
                canRedo = edit.history.canRedo,
                onChange = viewModel::changeEdit,
                onUndo = viewModel::undoEdit,
                onRedo = viewModel::redoEdit,
                onSaveCopy = viewModel::saveEditCopy,
                onDone = viewModel::finishEdit,
                onCancel = viewModel::cancelEdit,
                busy = edit.busy,
                savingCopy = savingCopy,
            )
        }
        return
    }

    // The camera takes over the whole screen rather than launching an Activity — same in-place shape
    // as the QR scanner, see [app.getknit.knit.ui.camera.PhotoCapture] and ADR 015.
    var capturing by remember { mutableStateOf(false) }
    if (capturing) {
        PhotoCapture(
            onCaptured = {
                capturing = false
                viewModel.attachCaptured(it)
            },
            onCancel = { capturing = false },
        )
        return
    }

    // Below the full-screen takeovers, so a second tap on the camera's or an editor's Done is sat out as well.
    val chatSettled = rememberChatSettled(draftBack)
    ChatScreenContent(
        conversationId = conversationId,
        state = state,
        isSending = isSending,
        chatSettled = chatSettled,
        inputState = inputState,
        pendingAttachment = pendingAttachment,
        stagedAttachmentRelay = stagedAttachmentRelay,
        replyingTo = replyingTo,
        now = now,
        onBack = onBack,
        onOpenProfile = onOpenProfile,
        onOpenGroupDetails = onOpenGroupDetails,
        onOpenMessageDetails = onOpenMessageDetails,
        onOpenCommonsDetails = onOpenCommonsDetails,
        onSend = {
            val text = inputState.text.toString()
            val applied = mentionsStillIn(text, pendingMentions)
            val edit = editing
            if (edit != null) {
                // The field holds a sent message's new words: they replace that message's, and no message is sent.
                viewModel.saveEdit(
                    edit.messageId,
                    text,
                    applied,
                    styles = inputState.bodySpans(),
                    translatedInto = draftTranslatedTo,
                    translatedFrom = draftTranslatedFrom?.takeIf { draftTranslatedTo != null },
                    typedIn = if (TRANSLATE_WIRED) inputLanguages.language(text.trim().length) else null,
                )
                return@ChatScreenContent
            }
            // Don't clear here: a message blocked for abuse must keep the draft. The ViewModel
            // emits clearInput only once a message is actually accepted (see the collector above).
            viewModel.send(
                text,
                applied,
                replyingTo,
                styles = inputState.bodySpans(),
                translatedInto = draftTranslatedTo,
                translatedFrom = draftTranslatedFrom?.takeIf { draftTranslatedTo != null },
                typedIn = if (TRANSLATE_WIRED) inputLanguages.language(text.trim().length) else null,
            )
        },
        showPublicConsent = showPublicConsent,
        onAcceptPublicConsent = viewModel::acceptPublicConsent,
        onDismissPublicConsent = viewModel::dismissPublicConsent,
        stagedLocation = stagedLocation,
        showLocationConsent = showLocationConsent,
        onAcceptLocationConsent = viewModel::acceptLocationConsent,
        onDismissLocationConsent = viewModel::dismissLocationConsent,
        onLocationClick = viewModel::attachLocation,
        onClearLocation = viewModel::clearLocation,
        onRefreshLocation = viewModel::refreshLocation,
        onOpenLocationSettings = { openLocationSettings(context) },
        onAttachClick = {
            val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
            if (BuildConfig.PHOTO_ALBUMS) albumPicker.launchOrSay(context, request) else picker.launchOrSay(context, request)
        },
        pendingAlbum = pendingAlbum,
        onRemoveFromAlbum = viewModel::removeFromAlbum,
        canEditStaged = viewModel::canEdit,
        onEditStaged = viewModel::editStaged,
        // More photos for the staged album: images only, since a video never joins one.
        onAddToAlbum = { albumPicker.launchOrSay(context, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onCameraClick = { capturing = true },
        onFileClick = { filePicker.launchOrSay(context, arrayOf(ANY_MIME)) },
        onSaveFile = { hash, key, name, mime -> fileOpener.open(PendingSave(hash, key, name, mime)) },
        onDownloadAttachment = viewModel::downloadAttachment,
        onSendFileDirectly = viewModel::sendFileDirectly,
        onStartCall = viewModel::startCall,
        onStartMeshCall = viewModel::startMeshCall,
        meshCallFirst = meshCallFirst,
        groupCall = groupCall,
        onOpenGroupCall = viewModel::openGroupCall,
        peerOnline = peerOnline,
        // A peer update's first transfer reads the same disclosure: an Ask takes the receiving side's, a Send the sending side's.
        showTransferConsent = showTransferConsent ?: updateConsent?.let { TransferConsent(incoming = it == UpdateConsent.Ask) },
        onAcceptTransferConsent =
            if (showTransferConsent == null &&
                updateConsent != null
            ) {
                updates::acceptConsent
            } else {
                viewModel::acceptTransferConsent
            },
        onDismissTransferConsent = {
            viewModel.dismissTransferConsent()
            updates.dismissConsent()
        },
        peerUpdate =
            PeerUpdateUi(
                hint = updateHint,
                request = updateRequest,
                ownSize = updateOwnSize,
                staged = updateStaged,
                installing = updateInstalling,
                onAsk = updates::ask,
                onDismiss = updates::dismiss,
                onSend = updates::send,
                onNotNow = updates::notNow,
                onInstall = updates::install,
            ),
        directSend = directSend,
        onChooseFileToSend = viewModel::chooseFileToSend,
        onChooseModelsToSend = viewModel::chooseModelsToSend,
        onSendModels = viewModel::offerModels,
        onDismissDirectSend = viewModel::dismissDirectSend,
        onAcceptTransfer = viewModel::acceptTransfer,
        onDeclineTransfer = viewModel::declineTransfer,
        onCancelTransfer = viewModel::cancelTransfer,
        onRetryTransfer = viewModel::retryTransfer,
        onClearAttachment = viewModel::clearAttachment,
        onReceiveImage = { viewModel.attach(it.uri, fromKeyboard = it.fromKeyboard) },
        // An edit is no message being typed and no draft: neither cue nor draft row sees its words.
        onTyping = { if (composer.holdsDraft) viewModel.onUserTyping(it) },
        onDraftChanged = { if (composer.holdsDraft) viewModel.onDraftChanged(it) },
        draftTranslate =
            translateView?.let { view ->
                DraftTranslateUi(
                    hint = draftHint?.direction,
                    hintDeclared = draftHint?.declared == true,
                    hintBy = draftHint?.by,
                    running = draftTranslation == ChatViewModel.DraftTranslation.Running,
                    failedUnusable = (draftTranslation as? ChatViewModel.DraftTranslation.Failed)?.unusable,
                    translatedFrom = draftTranslatedFrom,
                    translatedGuessed = draftTranslatedGuessed,
                    // The download the composer offered is the hint's direction, or the one a translation asked for.
                    downloadingPercent =
                        listOfNotNull(draftHint?.direction, (draftTranslation as? ChatViewModel.DraftTranslation.NeedsModel)?.direction)
                            .firstNotNullOfOrNull { direction ->
                                (view.models[direction] as? SttModelState.Downloading)?.let {
                                    if (it.total > 0) (it.done * 100 / it.total).toInt() else 0
                                }
                            },
                )
            },
        onTranslateDraft = { from, to ->
            draftOriginalSpans = inputState.bodySpans()
            viewModel.translateDraft(
                inputState.text.toString(),
                mentionSpans(inputState.text, pendingMentions).map { it.start until it.end },
                from,
                to,
            )
        },
        onUndoDraftTranslation = {
            draftOriginal?.let { inputState.setTextAndBodySpans(it, draftOriginalSpans) }
            draftOriginal = null
            draftOriginalSpans = emptyList()
            draftTranslatedFrom = null
            draftTranslatedTo = null
        },
        // The guess was wrong: the original, again, from another language.
        onDraftNotThisLanguage = {
            val original = draftOriginal
            val wrong = draftTranslatedFrom
            if (original != null && wrong != null) {
                viewModel.draftNotThisLanguage(original, mentionSpans(original, pendingMentions).map { it.start until it.end }, wrong)
            }
        },
        onTranslateNotLanguage = viewModel::notThisLanguage,
        offersTranslate = viewModel::offersTranslate,
        linkPreviewLoading = linkPreviewLoading,
        videoEncoding = videoEncoding,
        onCancelVideo = viewModel::cancelVideoEncoding,
        longVideoMs = longVideo?.durationMs,
        onSendLongVideo = viewModel::sendLongVideo,
        onDismissLongVideo = viewModel::dismissLongVideo,
        mentions = pendingMentions,
        onMentionAdded = { m -> if (pendingMentions.none { it == m }) pendingMentions.add(m) },
        onMentionsAdded = { added -> pendingMentions.addAll(added.distinct().filter { it !in pendingMentions }) },
        onStartReply = { replyingTo = it },
        onCancelReply = { replyingTo = null },
        editing = editing,
        onStartEdit =
            if (BuildConfig.MESSAGE_EDITS) {
                { row ->
                    // The draft's translation goes aside with the draft, and one still running is the draft's: neither
                    // Undo, the line above the field, a late result nor the edit's declared languages may take it.
                    val translation =
                        DraftTranslationMark(
                            draftOriginal,
                            draftOriginalSpans,
                            draftTranslatedFrom,
                            draftTranslatedTo,
                            draftTranslatedGuessed,
                        )
                    composer.startEdit(row, inputState, pendingMentions, translation)
                    viewModel.abandonDraftTranslation()
                    draftOriginal = null
                    draftOriginalSpans = emptyList()
                    draftTranslatedFrom = null
                    draftTranslatedTo = null
                    draftTranslatedGuessed = false
                }
            } else {
                null
            },
        onCancelEdit = endEdit,
        onReact = viewModel::react,
        quickReactions = recentReactions,
        onDeleteMessage = viewModel::deleteMessage,
        onDeleteMessages = viewModel::deleteMessages,
        pinned = pinned,
        onSetPinned = viewModel::setPinned,
        onBlock = viewModel::block,
        onUnblock = viewModel::unblock,
        mutedUntil = mutedUntil,
        canMute = viewModel.canMute,
        onMute = viewModel::mute,
        onUnmute = viewModel::unmute,
        pttOffer = pttOffer,
        onPttTarget = { on ->
            viewModel.setPttTarget(on)
            Toast.makeText(context, if (on) R.string.ptt_chat_used else R.string.ptt_chat_not_used, Toast.LENGTH_LONG).show()
        },
        onCopy = { text ->
            copyScope.launch {
                clipboard.setClipEntry(
                    ClipData.newPlainText("message", text).toClipEntry(),
                )
                // Android 13+ shows its own copy confirmation; skip the toast there
                // so the user doesn't see a duplicate.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    viewModel.onMessageCopied()
                }
            }
        },
        onSaveAttachment = viewModel::saveAttachment,
        onLoadVideo = viewModel::videoBytes,
        onSaveVideo = viewModel::saveVideo,
        onSaveVoice = viewModel::saveVoice,
        onLoadOlder = viewModel::loadOlder,
        onRowsSeen = viewModel::onRowsSeen,
        onRevealMessage = viewModel::revealMessage,
        jumpToMessageId = jumpToMessageId,
        handedJumpId = handedJumpId,
        onHandedJumpConsumed = onHandedJumpConsumed,
        onSearch = onSearch,
        onOpenMedia = onOpenMedia,
        onDismissRelayNotice = viewModel::dismissRelayNotice,
        voiceRecording = voiceRecording,
        voicePlayback = voicePlayback,
        arrivals = arrivals,
        onStartVoice = { locked -> viewModel.startVoiceRecording(locked) },
        onLockVoice = viewModel::lockVoiceRecording,
        onStopVoice = viewModel::stopVoiceRecordingAndStage,
        onCancelVoice = viewModel::cancelVoiceRecording,
        onVoicePlay = viewModel::playVoice,
        onVoiceSeek = viewModel::seekVoice,
        voiceSpeech = voiceSpeech,
        onTranscribeVoice = { hash, key -> if (!viewModel.transcribeVoice(hash, key)) speechOffer = hash to key },
        translateView = translateView,
        onTranslate = { row -> viewModel.translateMessage(row) },
        onDownloadTranslateModel = { row, direction ->
            if (viewModel.translateDownloadMetered()) {
                translateMetered = row to direction
            } else {
                viewModel.downloadTranslateModel(
                    row,
                    direction,
                )
            }
        },
        onDismissTranslation = viewModel::dismissTranslation,
        stickers = stickers,
    )

    speechOffer?.let { (hash, key) ->
        SpeechModelOfferDialog(
            modelBytes = voiceSpeech?.modelBytes ?: 0L,
            metered = remember(hash) { viewModel.speechDownloadMetered() },
            onDownload = {
                speechOffer = null
                viewModel.downloadSpeechThenTranscribe(hash, key)
            },
            onDismiss = { speechOffer = null },
        )
    }

    translateAsk?.let { ask ->
        TranslateFromDialog(
            choices = ask.choices,
            onPick = { lang -> viewModel.translateMessage(ask.row, lang) },
            onDismiss = viewModel::dismissTranslateAsk,
        )
    }
    translateMetered?.takeIf { TRANSLATE_WIRED }?.let { (row, direction) ->
        TranslateMeteredDialog(
            direction = direction,
            onDownload = {
                translateMetered = null
                viewModel.downloadTranslateModel(row, direction)
            },
            onDismiss = { translateMetered = null },
        )
    }
    when (draftTranslation) {
        is ChatViewModel.DraftTranslation.AskFrom -> {
            TranslateFromDialog(
                choices = draftTranslation.choices,
                onPick = { lang -> viewModel.translateDraft(draftTranslation.draft, draftTranslation.mentions, lang) },
                onDismiss = viewModel::dismissDraftTranslation,
            )
        }

        is ChatViewModel.DraftTranslation.AskTo -> {
            TranslateToDialog(
                choices = draftTranslation.choices,
                onPick = { lang ->
                    viewModel.translateDraft(
                        draftTranslation.draft,
                        draftTranslation.mentions,
                        draftTranslation.from,
                        lang,
                        draftTranslation.guessed,
                    )
                },
                onDismiss = viewModel::dismissDraftTranslation,
            )
        }

        is ChatViewModel.DraftTranslation.NeedsModel -> {
            TranslateModelOfferDialog(
                direction = draftTranslation.direction,
                metered = remember(draftTranslation) { viewModel.translateDownloadMetered() },
                onDownload = { viewModel.downloadDraftModel(draftTranslation.direction) },
                onDismiss = viewModel::dismissDraftTranslation,
            )
        }

        else -> {}
    }

    // Nothing on the device can classify an archive or an executable, so a save of one says so first. This
    // is the honest complement to the fact that Knit never offers to *open* a file it cannot screen: the
    // bytes still leave only where the user sends them, and an app package still meets the platform's own
    // unknown-sources gate afterwards. See docs/CONTENT_MODERATION.md §7.
    if (showUpdateGrant) {
        AlertDialog(
            onDismissRequest = { showUpdateGrant = false },
            title = { Text(stringResource(R.string.update_grant_title)) },
            text = { Text(stringResource(R.string.update_grant_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUpdateGrant = false
                        openInstallGrant(context)
                    },
                ) {
                    Text(stringResource(R.string.update_grant_open))
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateGrant = false }) { Text(stringResource(R.string.update_grant_cancel)) }
            },
        )
    }

    FileOpenerDialog(fileOpener)

    // The free-tickets notice (docs/VOICE_CALLS.md C-7.6-34): once, when this phone first sends through a relay with a
    // free issuer. Free tickets are on by default, so it informs: OK and Turn off are answers and end it; a tap outside
    // answers nothing and only puts it off for this visit.
    var freeOfferPutOff by rememberSaveable { mutableStateOf<String?>(null) }
    freeUploadOffer?.takeIf { it.relayHost != freeOfferPutOff }?.let { offer ->
        FreeUploadsNotice(
            offer = offer,
            onAnswer = { allowed -> viewModel.answerFreeUploads(offer, allowed) },
            onPutOff = { freeOfferPutOff = offer.relayHost },
        )
    }
}

/**
 * Tells the person once that this phone gets free tickets from [offer]'s issuer to send small files through its relay
 * (C-7.6-34): names the host it contacts and how often, offers to turn it off, and says nothing about a product, a
 * price or a way to buy one.
 */
@Composable
internal fun FreeUploadsNotice(
    offer: FreeUploadOffer,
    onAnswer: (Boolean) -> Unit,
    onPutOff: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onPutOff,
        modifier = Modifier.testTag("free_uploads_notice"),
        title = { Text(stringResource(R.string.chat_free_uploads_title)) },
        text = { Text(stringResource(R.string.chat_free_uploads_body, offer.issuerHost)) },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }, modifier = Modifier.testTag("free_uploads_ok")) {
                Text(stringResource(R.string.chat_free_uploads_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }, modifier = Modifier.testTag("free_uploads_turn_off")) {
                Text(stringResource(R.string.chat_free_uploads_turn_off))
            }
        },
    )
}

/**
 * Whether a tap in the chat may count yet: not until [CHAT_SETTLE_MS] after it is on screen with its draft back
 * ([draftBack]). Counted from the draft, because that is what turns the round button from Attach into Send: on a slow
 * phone it can change under a finger already on its way down. The text field, the top bar and scrolling never wait.
 */
@Composable
internal fun rememberChatSettled(draftBack: Boolean): Boolean {
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(draftBack) {
        if (!draftBack) return@LaunchedEffect
        delay(CHAT_SETTLE_MS)
        settled = true
    }
    return settled
}

/**
 * Until the chat has [settled], takes the touch that begins a tap or a long press before anything inside sees it. A drag
 * still scrolls, since a list waits for movement and not for an untouched press; TalkBack's actions never come this way.
 * It stays on once the chat has settled and then lets every touch by: taking a pointer modifier away while a finger is
 * down cancels what that finger is doing inside, and the scroll under way would stop there.
 */
@Composable
private fun Modifier.noTapsUntil(settled: Boolean): Modifier {
    val currentSettled by rememberUpdatedState(settled)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (!currentSettled) event.changes.forEach { if (it.changedToDown()) it.consume() }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScreenContent(
    conversationId: String,
    state: ChatUiState,
    isSending: Boolean = false,
    // False for the chat's first moment, when a tap may still be meant for the screen before it (#418,
    // [rememberChatSettled]). No default: no test composes the caller, so the compiler is what notices it left out.
    chatSettled: Boolean,
    inputState: TextFieldState,
    pendingAttachment: AttachmentStore.Ingested?,
    // Reach of the staged photo, so the composer can caption it before the send rather than after.
    stagedAttachmentRelay: AttachmentRelay = AttachmentRelay.Silent,
    // The pictures staged as one album (ADR 2026-12.tpnz); empty for none. Defaulted for previews and content tests.
    pendingAlbum: List<AttachmentStore.Ingested> = emptyList(),
    onRemoveFromAlbum: (hash: String) -> Unit = {},
    onAddToAlbum: () -> Unit = {},
    // Whether a staged picture opens in the photo editor (GitHub #25), and opening it; none does in previews.
    canEditStaged: (AttachmentStore.Ingested) -> Boolean = { false },
    onEditStaged: (hash: String) -> Unit = {},
    replyingTo: ReplyRef?,
    now: Long,
    onBack: () -> Unit,
    onOpenProfile: (nodeId: String) -> Unit,
    onOpenGroupDetails: (conversationId: String) -> Unit,
    // Opens a message's details screen from its long-press menu. Defaulted so previews and the
    // content-level tests can leave it out.
    onOpenMessageDetails: (messageId: String) -> Unit = {},
    // Opens a commons' room details, from its header or its overflow. Defaulted likewise.
    onOpenCommonsDetails: (conversationId: String) -> Unit = {},
    onSend: () -> Unit,
    // The bridged room's first-use disclosure. Raised by the ViewModel when a post is attempted before it
    // has been accepted, so the draft the user already wrote is what gets sent once they accept.
    showPublicConsent: Boolean = false,
    // Whether the MeshCore sheet accepted showed its position line (false for the Meshtastic sheet, which has none).
    onAcceptPublicConsent: (positionShown: Boolean, customNameShown: Boolean) -> Unit = { _, _ -> },
    onDismissPublicConsent: () -> Unit = {},
    // "Send location": the composer's staged position, the first-use disclosure, and the overflow item's
    // and tile's actions. All defaulted so the previews and the content tests need not name them.
    stagedLocation: ChatViewModel.StagedLocation? = null,
    showLocationConsent: Boolean = false,
    onAcceptLocationConsent: () -> Unit = {},
    onDismissLocationConsent: () -> Unit = {},
    onLocationClick: () -> Unit = {},
    onClearLocation: () -> Unit = {},
    onRefreshLocation: () -> Unit = {},
    onOpenLocationSettings: () -> Unit = {},
    onAttachClick: () -> Unit,
    // Long-pressing the attach affordance opens the in-app camera (ADR 029, unchanged); the paperclip in
    // the field opens the file picker. Defaulted so previews and the content tests need no extra wiring.
    onCameraClick: () -> Unit = {},
    onFileClick: () -> Unit = {},
    onSaveFile: (hash: String, key: String?, name: String?, mime: String?) -> Unit = { _, _, _, _ -> },
    // "Tap to download" on a large attachment only Bluetooth could bring (ADR 2026-10.js2p).
    onDownloadAttachment: (hash: String) -> Unit = {},
    // A large file over a direct Wi-Fi link (DM only): the menu item, and the card's answers.
    onSendFileDirectly: () -> Unit = {},
    // A live voice call (experimental; DM only, in a build that takes them — [ChatUiState.canCall]).
    onStartCall: () -> Unit = {},
    // A mesh call — a walkie-talkie over the mesh (§3.11, [ChatUiState.canMeshCall]) — and whether it is the one the top
    // bar shows, the live call going to the overflow; else the other way round.
    onStartMeshCall: () -> Unit = {},
    meshCallFirst: Boolean = false,
    // A group's mesh call while it is on (ADR 2026-11.ry36): its card's row and who is in it, for the card's Join, Open
    // and Rejoin; null when none is.
    groupCall: LiveGroupCall? = null,
    onOpenGroupCall: () -> Unit = {},
    // A DM's peer seen by a radio of ours right now ([ChatViewModel.peerOnline]): the header avatar's dot.
    peerOnline: Boolean = false,
    showTransferConsent: TransferConsent? = null,
    onAcceptTransferConsent: () -> Unit = {},
    onDismissTransferConsent: () -> Unit = {},
    // What to send directly when this phone holds translation models the peer can take (ADR 2026-11.ejn8).
    directSend: DirectSendSheet? = null,
    onChooseFileToSend: () -> Unit = {},
    onChooseModelsToSend: () -> Unit = {},
    onSendModels: (pins: List<Long>) -> Unit = {},
    onDismissDirectSend: () -> Unit = {},
    onAcceptTransfer: (id: String) -> Unit = {},
    onDeclineTransfer: (id: String) -> Unit = {},
    onCancelTransfer: (id: String) -> Unit = {},
    onRetryTransfer: (id: String) -> Unit = {},
    // A DM's peer update (ADR 2026-11.29m7): the hint, the request band and the staged cards; nothing by default.
    peerUpdate: PeerUpdateUi = PeerUpdateUi(),
    onClearAttachment: () -> Unit,
    onReceiveImage: (ReceivedImage) -> Unit,
    onTyping: (String) -> Unit,
    // Every edit of the draft, so a link in it can grow a preview card; defaulted for the @Preview and test call sites.
    onDraftChanged: (Draft) -> Unit = {},
    // Translating the draft before it is sent (ADR 2026-10.t2h6's amendment): null where translation is not wired.
    draftTranslate: DraftTranslateUi? = null,
    onTranslateDraft: (from: TranslateLang?, to: TranslateLang?) -> Unit = { _, _ -> },
    onUndoDraftTranslation: () -> Unit = {},
    onDraftNotThisLanguage: () -> Unit = {},
    // A guessed translation's "Not English?": the message again, from the language the reader names.
    onTranslateNotLanguage: (ChatRow, TranslateLang) -> Unit = { _, _ -> },
    offersTranslate: (suspend (ChatRow) -> Boolean)? = null,
    // True while that card is being fetched; the input bar shows a transient "Loading preview…" line.
    linkPreviewLoading: Boolean = false,
    // While a picked video is re-encoded, how far along (0..1), drawn as a tile with a Cancel (ADR 2026-10.hmfe).
    videoEncoding: Float? = null,
    onCancelVideo: () -> Unit = {},
    // A picked video past 61 s, by its full length, waiting on "Send the first 61 seconds?" before any encode.
    longVideoMs: Long? = null,
    onSendLongVideo: () -> Unit = {},
    onDismissLongVideo: () -> Unit = {},
    // The draft's autocompleted mentions, drawn and edited as chips in the field (see [MentionChips]).
    mentions: List<Mention> = emptyList(),
    onMentionAdded: (Mention) -> Unit,
    // `@everyone` adds one entry per member at once; defaulted so previews and the content tests keep working.
    onMentionsAdded: (List<Mention>) -> Unit = {},
    onStartReply: (ReplyRef) -> Unit,
    onCancelReply: () -> Unit,
    // Editing a sent message (ADR 2026-12.awwd): what the composer holds for editing, and the long-press Edit that
    // starts it. Defaulted so previews and the content tests keep working.
    editing: EditingMessage? = null,
    onStartEdit: ((ChatRow) -> Unit)? = null,
    onCancelEdit: () -> Unit = {},
    onReact: (messageId: String, emoji: String) -> Unit,
    // The quick-reaction row's emoji (most recent picks). Defaulted so previews and the content tests keep working.
    quickReactions: List<String> = RecentReactions.DEFAULTS,
    onDeleteMessage: (messageId: String) -> Unit,
    // Deletes several messages as one: an album's pictures (ADR 2026-12.tpnz), with one word for them all. Defaulted for
    // previews to one delete each.
    onDeleteMessages: (messageIds: List<String>) -> Unit = { ids -> ids.forEach(onDeleteMessage) },
    onBlock: (nodeId: String) -> Unit,
    onUnblock: (nodeId: String) -> Unit,
    // The chat's mute (ADR 2026-11.sp7k): when it ends, null while unmuted. Defaulted (no Mute offered) for previews and
    // the content tests that never mute.
    mutedUntil: Long? = null,
    canMute: Boolean = false,
    onMute: (MuteFor) -> Unit = {},
    onUnmute: () -> Unit = {},
    // Whether the push-to-talk button's voice notes could go here, or do (GitHub #71).
    pttOffer: PttOffer = PttOffer.NONE,
    onPttTarget: (Boolean) -> Unit = {},
    onCopy: (text: String) -> Unit,
    onSaveAttachment: (hash: String, key: String?, mime: String?) -> Unit,
    // A held video's plaintext for the player, and its save (ADR 2026-10.hmfe); defaulted for previews and tests.
    onLoadVideo: suspend (hash: String, key: String?) -> ByteArray? = { _, _ -> null },
    onSaveVideo: (hash: String, key: String?, mime: String?) -> Unit = { _, _, _ -> },
    // A held voice note's save, from its long-press menu (ADR 034's 2026-11-23 amendment); defaulted likewise.
    onSaveVoice: (hash: String, key: String?, mime: String?, sentAt: Long) -> Unit = { _, _, _, _ -> },
    // Closes the room's relay notice for good. Defaulted so previews and the content tests that never
    // render a dismissable notice need not name it.
    onDismissRelayNotice: () -> Unit = {},
    // Voice notes. `voiceRecording` is non-null only from the press on the mic to its end, and replaces the text field
    // while it is; `voicePlayback` is the app-wide "which note is sounding" state each bubble matches its own
    // hash against. All defaulted so the previews and the content-level tests need not name them.
    voiceRecording: ChatViewModel.VoiceRecording? = null,
    voicePlayback: VoicePlayer.Playback? = null,
    // Hash → how far each awaited attachment has got while its bytes stream in (#115). Looked up per row at the
    // bubble, so a moving ring recomposes its own bubble and no other. Defaulted like the voice state above.
    arrivals: Map<String, ArrivingFile> = emptyMap(),
    onStartVoice: (locked: Boolean) -> Unit = {},
    onLockVoice: () -> Unit = {},
    onStopVoice: () -> Unit = {},
    onCancelVoice: () -> Unit = {},
    onVoicePlay: (hash: String, key: String?) -> Unit = { _, _ -> },
    onVoiceSeek: (hash: String, positionMs: Int) -> Unit = { _, _ -> },
    // A voice note's text (ADR 2026-10.am8d): null where speech is off, which draws no control.
    voiceSpeech: VoiceSpeechView? = null,
    onTranscribeVoice: (hash: String, key: String?) -> Unit = { _, _ -> },
    // The offline translation spike (ADR 2026-10.t2h6): null where it is not wired, which offers no Translate.
    translateView: TranslateView? = null,
    onTranslate: (ChatRow) -> Unit = {},
    onDownloadTranslateModel: (ChatRow, TranslateDirection) -> Unit = { _, _ -> },
    onDismissTranslation: (messageId: String) -> Unit = {},
    // History paging. `onLoadOlder` asks for the next page as the reader approaches the oldest loaded
    // message; `onRevealMessage` pulls a specific older message in, for a quote whose original the window
    // has not reached. Defaulted so previews and the content-level tests need not name them.
    onLoadOlder: () -> Unit = {},
    // The messages other people wrote that sat on screen for a moment, at least half shown (ADR 2026-11.z6jw):
    // what this phone counts as read. The view model passes them on only while the chat is in the foreground.
    onRowsSeen: (ids: Set<String>) -> Unit = {},
    onRevealMessage: (messageId: String) -> Unit = {},
    // The message to open the thread on — a search hit — rather than its newest. Consumed once per value:
    // the window is widened to reach it (`onRevealMessage`) and the quote-jump machinery below scrolls and
    // flashes it once the rows hold it. Defaulted so previews and the content-level tests need not name it.
    jumpToMessageId: String? = null,
    // A hit this thread's scoped search handed back (ADR 2026-10.4cyt): jumped to like [jumpToMessageId], then cleared
    // through `onHandedJumpConsumed`, so the same message found again jumps again. Defaulted like the jump above.
    handedJumpId: String? = null,
    onHandedJumpConsumed: () -> Unit = {},
    // The overflow's "Search": this thread's scoped search. Defaulted so previews and the content-level tests need not
    // name it.
    onSearch: () -> Unit = {},
    // The overflow's "Media, links and files" (ADR 2026-11.dgvf); defaulted like [onSearch].
    onOpenMedia: () -> Unit = {},
    // This thread's pinned messages, newest pin first, and the long-press Pin / Unpin and the bar's unpin (#42), each
    // passing the state it wants so a repeated tap is a no-op. Null offers no Pin; both defaulted so previews and the
    // content-level tests need not name them.
    pinned: List<PinnedView> = emptyList(),
    onSetPinned: ((messageId: String, pinned: Boolean) -> Unit)? = null,
    // The sticker tray and the long-press Save sticker (ADR 2026-11.rk6d): null where the tray is not wired, which draws
    // neither. Defaulted so previews and the content-level tests need not name it.
    stickers: StickerUi? = null,
) {
    var fullscreenImage by remember { mutableStateOf<FullscreenImage?>(null) }
    var fullscreenVideo by remember { mutableStateOf<ChatRow?>(null) }
    // The message the full emoji picker is open for (from the long-press menu's "+"), or null. Saveable so a
    // rotation mid-pick keeps the sheet; hosted here, not in the row, so scrolling can't dispose it.
    var emojiSheetFor by rememberSaveable { mutableStateOf<String?>(null) }
    // The sticker tray, hosted here rather than in the composer for the emoji sheet's reason: a sheet composed inside a
    // row that leaves composition dies with it.
    var stickerTrayOpen by rememberSaveable { mutableStateOf(false) }
    // The message a tapped quote scrolled to, briefly highlighted then cleared (see the LaunchedEffect
    // below and MessageBubble). Null when nothing is highlighted.
    var highlightedMessageId by remember { mutableStateOf<String?>(null) }
    var headerMenuOpen by remember { mutableStateOf(false) }
    var muteChoosing by remember { mutableStateOf(false) }
    var showEncryptionInfo by remember { mutableStateOf(false) }
    var showRelayInfo by remember { mutableStateOf(false) }
    var showLoraInfo by remember { mutableStateOf(false) }
    var showMeshInfo by remember { mutableStateOf(false) }
    // The message whose "Not on relays" marker was tapped, so the explanation can name its actual cause
    // (too big vs. relays that carry no photos). Null when no explanation is open.
    var relayMarkerExplained by remember { mutableStateOf<AttachmentRelay?>(null) }
    // The contact a tapped heard-author avatar resolved to, held until the caveat is dismissed or followed
    // through to their profile. Null when no explanation is open.
    var heardAuthorExplained by remember { mutableStateOf<HeardAuthor?>(null) }
    val listState = rememberLazyListState()
    // Aspect ratios of already-decoded image attachments, keyed by content hash, kept above the
    // LazyColumn so they survive item disposal. Coil doesn't memory-cache animated GIFs, so each one
    // re-decodes every time it scrolls back into view; without a reserved height the bubble collapses
    // to zero mid-decode and snaps back, which is what made the list "skip" when flinging past several
    // GIFs. Caching the ratio lets a re-entering bubble reserve the right height before it decodes.
    val imageRatios = remember { HashMap<String, Float>() }
    val scrollScope = rememberCoroutineScope()
    // Hoisted because the reply snippet is built inside a plain (non-composable) lambda; see
    // buildReplySnippet for why a voice note's quote label rides the snippet rather than the wire.
    val quoteLabels =
        QuoteLabels(
            location = stringResource(R.string.chat_list_preview_location),
            voice = stringResource(R.string.chat_reply_voice),
            fileFormat = stringResource(R.string.chat_list_preview_file),
            gif = stringResource(R.string.chat_list_preview_gif),
        )

    // The thread's items, newest first, with a date header above each day's first message (see threadItems). The zone
    // is read on every pass — `now` recomposes this screen every 30 s — so a reader who crosses a time zone sees the
    // days regroup, and the date `now` falls on is what "Today" means in the headers.
    val zone = ZoneId.systemDefault()
    val thread = remember(state.rows, zone) { threadItems(state.rows, zone) }
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

    // Where a loaded message sits in the LazyColumn below, or null when it is outside the window. The rows are not the
    // list's only items: the typing indicator is emitted before them, so a row's index in the reversed rows is one
    // short of its list index while somebody types, and a jump to it rested the next newer row on the bottom edge
    // instead (#53); the date headers between days shift it further. Every item emitted before and among the rows is
    // counted here, the one place every jump and the follow-the-newest effect read.
    fun listIndexOf(messageId: String): Int? {
        // A picture inside an album is found in its grid (ADR 2026-12.tpnz): the grid's key is the album's, not the row's.
        val item = thread.indexOfFirst { it.key == messageId || (it as? AlbumItem)?.holds(messageId) == true }
        if (item < 0) return null
        return item + if (state.typingPeers.isNotEmpty()) 1 else 0
    }

    // The thread is rendered bottom-anchored (the LazyColumn below uses reverseLayout), so it opens
    // already resting on the newest message — no initial scroll, no visible glide through history — and
    // the newest bubble stays glued to the bottom as the soft keyboard slides in and as late-loading
    // images change earlier bubbles' heights. When a new trailing message arrives, follow it to the
    // bottom if it's our own or the user is already parked there; if they've scrolled up to read
    // history, leave their position untouched. After a prepend, reverseLayout shifts the bottom anchor
    // from index 0 to 1 — or further, when the new message opens a new day and its date header lands
    // between the two — so "was at the bottom" is the previous newest's index or less, never below 1.
    val newest = state.rows.lastOrNull()
    var previousNewestId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(newest?.id) {
        val row = newest ?: return@LaunchedEffect
        val previous = previousNewestId
        previousNewestId = row.id
        val bottomSlack = maxOf(1, previous?.let(::listIndexOf) ?: 1)
        if (row.mine || listState.firstVisibleItemIndex <= bottomSlack) listState.animateScrollToItem(0)
    }

    // Read another page of history as the reader approaches the oldest loaded message. Under reverseLayout
    // the LAST visible index is the oldest row — the visual top — and the count comes from layoutInfo rather
    // than state.rows.size because the typing indicator is an item too (see listIndexOf below), and would otherwise
    // shift the threshold by one whenever somebody starts or stops typing. A page appends to the end of the reversed
    // list, so index 0 (the newest bubble, glued to the bottom) never moves and the effect above never fires.
    LaunchedEffect(listState, state.hasOlder) {
        if (!state.hasOlder) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            // Nothing is visible until the list has laid out, and an absent index must read as "not near the
            // top" — treating it as 0 makes the comparison `0 >= -10`, which is true, and every chat would
            // ask for a second page of history before it had drawn its first.
            val oldestVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@snapshotFlow false
            oldestVisible >= info.totalItemsCount - ChatWindow.LOAD_AHEAD
        }.distinctUntilChanged().collect { nearOldest -> if (nearOldest) onLoadOlder() }
    }

    // Read receipts (ADR 2026-11.z6jw): a message someone else wrote counts as read once at least half of its
    // bubble (or half the viewport, for one taller than that) has stayed on screen for READ_DWELL_MS. Only ordinary
    // bubbles count; notices, the typing indicator and our own rows never do. The mesh decides who is told.
    val unreadEligible =
        remember(state.rows) {
            state.rows
                .filter { !it.mine && it.kind == MessageEntity.KIND_NORMAL }
                .mapTo(HashSet()) { it.id }
        }
    // An album's grid stands for every picture in it (ADR 2026-12.tpnz): seen as one, each of its rows is read.
    val albumRowIds =
        remember(thread) { thread.filterIsInstance<AlbumItem>().associate { album -> album.key to album.rows.map { it.id } } }
    LaunchedEffect(listState, unreadEligible, albumRowIds) {
        snapshotFlow {
            val info = listState.layoutInfo
            val start = info.viewportStartOffset
            val end = info.viewportEndOffset
            info.visibleItemsInfo
                .filter { item ->
                    val shown = minOf(item.offset + item.size, end) - maxOf(item.offset, start)
                    shown * 2 >= minOf(item.size, end - start)
                }.flatMap { item -> albumRowIds[item.key] ?: listOfNotNull(item.key as? String) }
                .filterTo(HashSet()) { it in unreadEligible }
        }.distinctUntilChanged().collectLatest { seen ->
            if (seen.isEmpty()) return@collectLatest
            delay(READ_DWELL_MS)
            onRowsSeen(seen)
        }
    }

    // A tapped quote whose original is older than the window: ask for it, then scroll once it lands. Held
    // rather than acted on immediately because the rows arrive an emission later.
    var pendingQuoteTarget by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingQuoteTarget, state.rows.size, state.isLoading) {
        val target = pendingQuoteTarget ?: return@LaunchedEffect
        val idx = listIndexOf(target)
        if (idx != null) {
            pendingQuoteTarget = null
            highlightedMessageId = target
            // On the screen's scope, not this effect's: clearing the target above re-keys this effect, and
            // the relaunch would cancel a scroll animated from inside it before its first frame.
            scrollScope.launch { listState.animateScrollToItem(idx) }
        } else if (!state.isLoading && (!state.hasOlder || state.rows.size >= ChatWindow.MAX)) {
            // The whole thread is loaded — or as much of it as the window may hold — and the message is not
            // in it: retention trimmed it, or it sits deeper than the screen reaches. Stop waiting. The seed
            // state reports no rows and no history, so it must not count as "the end".
            pendingQuoteTarget = null
        }
    }

    // Scroll to a message and flash it: a tapped quote's original, or a pinned message from the bar. One older than the
    // window is asked for and scrolled to once it lands, by the effect above.
    val jumpTo: (String) -> Unit = { targetId ->
        val idx = listIndexOf(targetId)
        if (idx != null) {
            highlightedMessageId = targetId
            scrollScope.launch { listState.animateScrollToItem(idx) }
        } else {
            // Older than the loaded window: grow it far enough to reach the original, and let the effect above
            // scroll once it arrives.
            onRevealMessage(targetId)
            pendingQuoteTarget = targetId
        }
    }

    // A search hit: the thread opens on that message rather than on its newest. Rides the quote machinery
    // above — the window is widened to reach it (a no-op when it is already inside) and the retry effect
    // scrolls and flashes once the rows hold it. Remembered across process death so a restored entry jumps
    // once, and keyed on the value so a later hand-over jumps again.
    var consumedJump by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(jumpToMessageId) {
        val target = jumpToMessageId ?: return@LaunchedEffect
        if (target == consumedJump) return@LaunchedEffect
        consumedJump = target
        onRevealMessage(target)
        pendingQuoteTarget = target
    }

    // A hit from this thread's own scoped search, handed back through the entry's saved state rather than the route
    // (ADR 2026-10.4cyt). Not behind consumedJump: the hand-over is cleared as it is taken, which makes it one-shot by
    // itself — and the guard would refuse the same message found twice. Uncleared, it outlives a process death and
    // jumps on restore, as the route's argument does.
    LaunchedEffect(handedJumpId) {
        val target = handedJumpId ?: return@LaunchedEffect
        onHandedJumpConsumed()
        onRevealMessage(target)
        pendingQuoteTarget = target
    }

    // Reveal the typing indicator when it appears: it's inserted at the visual bottom, where scroll
    // anchoring would otherwise leave it clipped below the viewport (the effect above only fires for a
    // new message). Same parked-at-bottom gate; a user scrolled up into history is never yanked down.
    // A date header never moves this gate: it sits above its day's first message, never beneath the newest.
    val typing = state.typingPeers.isNotEmpty()
    LaunchedEffect(typing) {
        if (typing && listState.firstVisibleItemIndex <= 1) listState.animateScrollToItem(0)
    }

    // Whether the reader is far enough up the thread to be offered a way back down. A latch rather than a
    // derived comparison: it opens past AWAY_FROM_NEWEST rows and closes only at the same `<= 1` gate the
    // typing reveal uses, so scrolling back down does not drop the button with a screenful still to
    // go. snapshotFlow, like the paging effect above, because a latch needs its previous value and a
    // derivedStateOf cannot keep one. Saveable so a rotation restores it beside the list's restored index.
    var showScrollToNewest by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { index ->
            when {
                index > ChatWindow.AWAY_FROM_NEWEST -> showScrollToNewest = true
                index <= 1 -> showScrollToNewest = false
            }
        }
    }

    // A tapped quote scrolls to and briefly highlights its original (see MessageBubble); fade it after a
    // beat so the flash is transient.
    LaunchedEffect(highlightedMessageId) {
        if (highlightedMessageId != null) {
            delay(1200)
            highlightedMessageId = null
        }
    }

    MessageMenuHost {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    },
                    title = {
                        when {
                            state.isRoom -> {
                                // Nearby room: the Knit mesh mark (same glyph as the chat-list row) + title +
                                // live connection status. The avatar is decorative — the visible title names it
                                // and the room has nothing to open — so it carries no separate label or tap.
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RoomAvatar(size = 36.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = stringResource(R.string.nearby_title),
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        ConnectionStatusRow(
                                            neighborCount = state.neighborCount,
                                            health = state.transportHealth,
                                            relay = state.relayPlane,
                                            lora = state.loraPlane,
                                        )
                                    }
                                }
                            }

                            state.isBridged -> {
                                // A radio room (Meshtastic's or MeshCore's): the radio glyph, the network and its channel
                                // as the title, and a subtitle saying whose channel it is. No ConnectionStatusRow — the
                                // composer's gate carries the radio's state, and Knit's own radios say nothing about it.
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RoomAvatar(size = 36.dp, bridged = true)
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            text = state.title,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = stringResource(R.string.chat_mesh_subtitle),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            state.isCommons -> {
                                // A commons: the room glyph, the relay's name for it, and a subtitle saying what it
                                // is. Its members are pinned peers, so every bubble below carries a real name and
                                // avatar — but the header stays a room's: it is nobody's thread in particular. Tapping it
                                // opens the room's details, as a group's avatar does.
                                Row(
                                    modifier =
                                        Modifier
                                            .clickable(
                                                onClickLabel = stringResource(R.string.commons_details_title),
                                                role = Role.Button,
                                            ) { onOpenCommonsDetails(conversationId) }
                                            .testTag("chat_commons_header"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RoomAvatar(size = 36.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            text = state.title,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = stringResource(R.string.chat_commons_subtitle),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            state.isGroup -> {
                                // Group: its photo (or its members' cluster when unset) + name + member count.
                                // Tapping the avatar opens the group details / settings screen.
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    GroupAvatar(
                                        photoHash = state.avatarHash,
                                        groupId = conversationId,
                                        faces = state.groupFaces,
                                        size = 36.dp,
                                        modifier = Modifier.testTag("chat_group_avatar"),
                                        contentDescription = stringResource(R.string.chat_view_group_info),
                                        onClick = { onOpenGroupDetails(conversationId) },
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    // Weight (fill = false) lets a long group name ellipsize while the
                                    // fixed-size badge — measured first as a non-weighted child — always
                                    // keeps its room. Short names stay snug against the icon.
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            text = state.title,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text =
                                                countText(
                                                    R.plurals.chat_group_member_count,
                                                    R.string.chat_group_member_count_zero,
                                                    state.memberCount,
                                                ),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    EncryptionBadge { showEncryptionInfo = true }
                                }
                            }

                            else -> {
                                // 1:1 DM: peer avatar + name, Signal-style.
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Avatar(
                                        avatarHash = state.avatarHash,
                                        name = state.title,
                                        nodeId = conversationId,
                                        size = 36.dp,
                                        contentDescription = stringResource(R.string.chat_view_profile, state.title),
                                        onClick = { onOpenProfile(conversationId) },
                                        online = peerOnline,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    PeerNameText(
                                        text = state.title,
                                        discriminator = state.titleDiscriminator,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        // Weight (fill = false) lets a long name ellipsize while the
                                        // fixed-size badges — measured first as non-weighted children —
                                        // always keep their room. Short names stay snug against the icons.
                                        modifier = Modifier.weight(1f, fill = false),
                                        badge = peerBadge(conversationId),
                                    )
                                    EncryptionBadge { showEncryptionInfo = true }
                                    if (state.verified) {
                                        // No spacer: the badge's 48 dp target already leaves room after the lock.
                                        Icon(
                                            imageVector = Icons.Filled.VerifiedUser,
                                            contentDescription = stringResource(R.string.verify_verified),
                                            tint = MaterialTheme.knitColors.positive,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    },
                    actions = {
                        // The overflow lives on every thread, and every one offers "Search" first: the search screen
                        // scoped to this thread (ADR 2026-10.4cyt). Every thread but the bridged room then offers
                        // "Send location" (ADR 2026-09.tss4) — from here rather than a pin in the message field, so
                        // the field keeps to the mic and the paperclip and a position is a deliberate reach, not a
                        // thumb-slip away from the keyboard. Then a DM offers Block/Unblock; a group offers Settings,
                        // which opens the same group-details screen as tapping the group avatar (the avatar tap
                        // stays too); a commons offers its room details the same way. The bridged room offers Search
                        // alone: it carries no position (a text-only channel), and it has no peer to block — its authors
                        // are not peers, and blocking the gateway would silence a contact over somebody else's post.
                        // The call this chat puts first sits in the bar and the other in the overflow (§3.11): the live one
                        // while a live path looks possible, the mesh one while none does — or always, while the person
                        // prefers mesh calls or in a build that takes mesh calls only.
                        val callGate = if (state.canCall || state.canMeshCall) rememberCallMicGate() else null
                        val meshFirst = state.canMeshCall && (meshCallFirst || !state.canCall)
                        if (callGate != null) {
                            if (meshFirst) {
                                CallButton(callGate, Icons.Filled.WifiCalling3, R.string.chat_mesh_call, "chat_mesh_call", onStartMeshCall)
                            } else {
                                CallButton(callGate, Icons.Filled.Call, R.string.chat_call, "chat_call", onStartCall)
                            }
                        }
                        Box {
                            IconButton(onClick = { headerMenuOpen = true }, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    Icons.Filled.MoreVert,
                                    contentDescription = stringResource(R.string.chat_more_options),
                                )
                            }
                            // Not focusable: a focusable popup takes focus from the message field, so the keyboard
                            // drops while the menu is open and springs back when it closes. A non-focusable popup
                            // gets no Back, so the screen closes the menu itself before Back leaves the chat.
                            BackHandler(enabled = headerMenuOpen) { headerMenuOpen = false }
                            DropdownMenu(
                                expanded = headerMenuOpen,
                                onDismissRequest = { headerMenuOpen = false },
                                properties = PopupProperties(focusable = false),
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.search_title)) },
                                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                    modifier = Modifier.testTag("chat_search"),
                                    onClick = {
                                        headerMenuOpen = false
                                        onSearch()
                                    },
                                )
                                // Everything but a bridged LoRa room, which carries text alone (ADR 2026-11.dgvf).
                                if (!state.isBridged) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.media_title)) },
                                        leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null) },
                                        modifier = Modifier.testTag("chat_media"),
                                        onClick = {
                                            headerMenuOpen = false
                                            onOpenMedia()
                                        },
                                    )
                                }
                                // Gone while a position is staged: the tile above the field already carries
                                // Refresh, and a second entry that restarted the same fix would only look like
                                // it did something else.
                                if (stagedLocation == null && !state.commonsStale && !state.isBridged) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_attach_location)) },
                                        leadingIcon = { Icon(Icons.Filled.LocationOn, contentDescription = null) },
                                        modifier = Modifier.testTag("chat_send_location"),
                                        onClick = {
                                            headerMenuOpen = false
                                            onLocationClick()
                                        },
                                    )
                                }
                                // Every kind of chat, the rooms included: the shade is this phone's own (ADR 2026-11.sp7k).
                                if (canMute) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (mutedUntil ==
                                                        null
                                                    ) {
                                                        R.string.chat_mute
                                                    } else {
                                                        R.string.chat_unmute
                                                    },
                                                ),
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                if (mutedUntil == null) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                                                contentDescription = null,
                                            )
                                        },
                                        modifier = Modifier.testTag(if (mutedUntil == null) "chat_mute" else "chat_unmute"),
                                        onClick = {
                                            headerMenuOpen = false
                                            if (mutedUntil == null) muteChoosing = true else onUnmute()
                                        },
                                    )
                                }
                                // A DM or a group, once a button is chosen (GitHub #71).
                                if (pttOffer != PttOffer.NONE) {
                                    val inUse = pttOffer == PttOffer.IN_USE
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (inUse) R.string.ptt_chat_stop_using else R.string.ptt_chat_use)) },
                                        leadingIcon = { Icon(Icons.Outlined.RadioButtonChecked, contentDescription = null) },
                                        modifier = Modifier.testTag("chat_ptt_target"),
                                        onClick = {
                                            headerMenuOpen = false
                                            onPttTarget(!inUse)
                                        },
                                    )
                                }
                                // The room's menu ends there: nobody to block, nothing to configure.
                                if (state.isCommons) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.commons_details_title)) },
                                        leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                                        modifier = Modifier.testTag("chat_commons_details"),
                                        onClick = {
                                            headerMenuOpen = false
                                            onOpenCommonsDetails(conversationId)
                                        },
                                    )
                                } else if (state.isGroup) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_group_settings)) },
                                        leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                                        modifier = Modifier.testTag("chat_group_settings"),
                                        onClick = {
                                            headerMenuOpen = false
                                            onOpenGroupDetails(conversationId)
                                        },
                                    )
                                } else if (!state.isRoom && !state.isBridged) {
                                    // The call the top bar does not show (§3.11), where the build offers both.
                                    if (callGate?.hasMicrophone == true && state.canCall && state.canMeshCall) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(if (meshFirst) R.string.chat_call else R.string.chat_mesh_call)) },
                                            leadingIcon = {
                                                Icon(
                                                    if (meshFirst) Icons.Filled.Call else Icons.Filled.WifiCalling3,
                                                    contentDescription = null,
                                                )
                                            },
                                            modifier = Modifier.testTag(if (meshFirst) "chat_call_menu" else "chat_mesh_call_menu"),
                                            onClick = {
                                                headerMenuOpen = false
                                                callGate.runOrRequestThen(if (meshFirst) onStartCall else onStartMeshCall)
                                            },
                                        )
                                    }
                                    // A direct transfer rides a one-shot Wi-Fi Direct link, not the mesh, so it is
                                    // a DM affair: one peer, in range, running a build that answers.
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_send_large_file)) },
                                        leadingIcon = { Icon(KnitIcons.DirectTransfer, contentDescription = null) },
                                        modifier = Modifier.testTag("chat_send_large_file"),
                                        onClick = {
                                            headerMenuOpen = false
                                            onSendFileDirectly()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (state.isBlocked) {
                                                        R.string.chat_action_unblock
                                                    } else {
                                                        R.string.chat_action_block
                                                    },
                                                ),
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.Filled.Block, contentDescription = null) },
                                        onClick = {
                                            headerMenuOpen = false
                                            if (state.isBlocked) {
                                                onUnblock(conversationId)
                                            } else {
                                                onBlock(conversationId)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
            },
            bottomBar = {
                // The Meshtastic room posts through this phone's own radio, so with no radio there is nothing to
                // type into: the composer gives way to a line saying so. A radio that is merely down keeps the
                // composer — that state flaps on every Bluetooth reconnect, and unmounting the field would drop
                // the keyboard mid-sentence — and only the hint changes.
                // A commons its relay no longer runs takes nothing more (a rotated invite): its history stays readable,
                // and the field gives way to a line saying so, as the Meshtastic room's does with no radio.
                when {
                    state.commonsStale -> {
                        ComposerFooter(stringResource(R.string.commons_stale_footer), tag = "chat_commons_stale_footer")
                    }

                    state.publicPostGate == PublicPostGate.NoRadio -> {
                        ComposerFooter(
                            stringResource(if (state.isMeshcoreRoom) R.string.chat_meshcore_no_radio else R.string.chat_mesh_no_radio),
                        )
                    }

                    state.publicPostGate == PublicPostGate.ChannelUnusable -> {
                        ComposerFooter(
                            stringResource(
                                if (state.isMeshcoreRoom) R.string.chat_meshcore_channel_unusable else R.string.chat_mesh_channel_unusable,
                            ),
                        )
                    }

                    else -> {
                        val topBar =
                            TopAppBarDefaults.TopAppBarExpandedHeight + WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                        Column(Modifier.belowTopBar(topBar)) {
                            // The name every MeshCore post goes out under (ADR 2026-11.f4d3), standing above the field so a
                            // rename made outside Knit is in front of the user while they write, whatever the consent covered.
                            state.meshcoreBoardName?.takeIf { state.isMeshcoreRoom }?.let { name -> MeshcorePostingAs(name) }
                            MessageInput(
                                state = inputState,
                                isSending = isSending,
                                settled = chatSettled,
                                pendingAttachment = pendingAttachment.takeIf { editing == null },
                                pendingAlbum = pendingAlbum.takeIf { editing == null }.orEmpty(),
                                onRemoveFromAlbum = onRemoveFromAlbum,
                                onAddToAlbum = onAddToAlbum,
                                canEditStaged = canEditStaged,
                                onEditStaged = onEditStaged,
                                stagedAttachmentRelay = stagedAttachmentRelay,
                                relayIsCommons = state.isCommons,
                                candidates = state.mentionCandidates,
                                everyone = state.everyoneMentions,
                                replyingTo = replyingTo,
                                myNodeId = state.myNodeId,
                                onCancelReply = onCancelReply,
                                editing = editing,
                                onCancelEdit = onCancelEdit,
                                mentions = mentions,
                                onMentionAdded = onMentionAdded,
                                onMentionsAdded = onMentionsAdded,
                                onAttachClick = onAttachClick,
                                onCameraClick = onCameraClick,
                                // Files are DM/group only, for the reason voice notes are: nothing on the device can screen
                                // one, and the room floods unencrypted to everyone in range. See docs/CONTENT_MODERATION.md §7.
                                fileEnabled = state.canSendFile,
                                // The staged position's tile. The offer itself lives in the top bar's overflow, which is
                                // absent from the bridged room (a channel of one line of text), so no tile can be staged there.
                                locationScopeIsRoom = state.isRoom,
                                stagedLocation = stagedLocation.takeIf { editing == null },
                                onClearLocation = onClearLocation,
                                onRefreshLocation = onRefreshLocation,
                                onOpenLocationSettings = onOpenLocationSettings,
                                // Naming the author in the hint is the whole of the ADR 049 exception's visible surface:
                                // everywhere else on the radio this user is "Knit abcd", and here they are themselves.
                                hint =
                                    when {
                                        !state.isBridged -> {
                                            null
                                        }

                                        // A link that flaps on every Bluetooth reconnect: keep the field (and the keyboard)
                                        // and let the hint say why a send would be refused.
                                        state.publicPostGate == PublicPostGate.RadioDown -> {
                                            stringResource(R.string.chat_mesh_radio_down)
                                        }

                                        state.publicChannelKeyIsPublic -> {
                                            stringResource(R.string.chat_mesh_hint)
                                        }

                                        else -> {
                                            stringResource(R.string.chat_mesh_hint_keyed)
                                        }
                                    },
                                onFileClick = onFileClick,
                                onClearAttachment = onClearAttachment,
                                onReceiveImage = onReceiveImage,
                                onSend = onSend,
                                onTyping = onTyping,
                                onDraftChanged = onDraftChanged,
                                formatting = !state.isBridged,
                                draftTranslate = draftTranslate,
                                aboveField =
                                    peerUpdate.hint?.takeIf { it.ask !is AskState.Answered }?.let { hint ->
                                        { UpdateHintLine(state.title, hint, onAsk = peerUpdate.onAsk, onDismiss = peerUpdate.onDismiss) }
                                    },
                                onTranslateDraft = onTranslateDraft,
                                onUndoDraftTranslation = onUndoDraftTranslation,
                                onDraftNotThisLanguage = onDraftNotThisLanguage,
                                linkPreviewLoading = linkPreviewLoading,
                                videoEncoding = videoEncoding,
                                onCancelVideo = onCancelVideo,
                                loraBudget =
                                    loraBudgetFor(
                                        state.loraCarry,
                                        replying = replyingTo != null,
                                        attached = pendingAttachment != null || pendingAlbum.isNotEmpty(),
                                        direct = state.loraDirectBudget,
                                        room = state.loraRoomBudget,
                                    )
                                        // A staged position rides the body, so its bytes come off the same budget.
                                        ?.let { if (stagedLocation != null) (it - GeoUri.RESERVE_BYTES).coerceAtLeast(0) else it },
                                loraHint = loraHintFor(state.loraCarry),
                                // A MeshCore room reply's `@[name] ` prefix rides the same post, so it comes off the cap.
                                maxBytes =
                                    state.publicPostBudget?.let { budget ->
                                        val quoted = replyingTo.takeIf { state.isMeshcoreRoom }
                                        val prefix = meshcoreReplyPrefix(quoted, state.rows, state.meshcoreHandle?.text)
                                        (budget - (prefix?.let(LoraSizeHint::utf8Length) ?: 0)).coerceAtLeast(0)
                                    },
                                // Voice notes are DM/group only: the Nearby room floods unencrypted to everyone in range and
                                // no on-device model can screen speech, so it is the one place unscreenable audio is not
                                // offered. See docs/CONTENT_MODERATION.md.
                                attachEnabled = editing == null && !state.isBridged && !state.commonsTextOnly,
                                // The tray sends pictures, so it is offered where the keyboard's are taken.
                                onOpenStickers =
                                    stickers?.takeIf { editing == null && !state.isBridged && !state.commonsTextOnly }?.let {
                                        { stickerTrayOpen = true }
                                    },
                                voiceEnabled = editing == null && !state.isRoom && !state.isBridged && !state.commonsTextOnly,
                                voiceRecording = voiceRecording,
                                voicePlayback = voicePlayback,
                                onStartVoice = onStartVoice,
                                onLockVoice = onLockVoice,
                                onStopVoice = onStopVoice,
                                onCancelVoice = onCancelVoice,
                                onVoicePlay = onVoicePlay,
                                onVoiceSeek = onVoiceSeek,
                            )
                        }
                    }
                }
            },
        ) { padding ->
            // Column rather than a list item so the relay notice stays pinned: it states a standing fact
            // about the whole thread, and one that scrolled away would be found only by accident.
            Column(modifier = Modifier.fillMaxSize().padding(padding).noTapsUntil(chatSettled)) {
                // The two pinned notices come and go with the radios. animateContentSize on the band they share
                // (rather than AnimatedVisibility on each) means the thread below slides down and back rather
                // than jumping a notice's height in one frame — and it needs no retained copy of a notice's text
                // to draw while it collapses, which is the whole reason each notice can keep its early return.
                Column(modifier = Modifier.animateContentSize(KnitMotion.spatial())) {
                    PinnedBar(
                        pinned = pinned,
                        onJump = jumpTo,
                        onUnpin = { id -> onSetPinned?.invoke(id, false) },
                    )
                    RelayNotice(
                        reach = state.relayReach,
                        onClick = { showRelayInfo = true },
                        // Only the room's notice may be closed; a pending thread's clears itself.
                        onDismiss = onDismissRelayNotice.takeIf { dismissable(state.relayReach) },
                    )
                    LoraNotice(reach = state.loraReach, onClick = { showLoraInfo = true })
                    if (state.isBridged) {
                        MeshRoomNotice(
                            keyIsPublic = state.publicChannelKeyIsPublic,
                            meshcore = state.isMeshcoreRoom,
                            onClick = { showMeshInfo = true },
                        )
                    }
                    if (state.commonsStale) CommonsStaleNotice(onClick = { onOpenCommonsDetails(conversationId) })
                }
                // Cold open: the state is a five-way combine, and its Room arm reads the *whole* thread and folds
                // every row before it first emits. On a conversation with a lot of history that gap is long
                // enough to see — and the seed emission carries no rows, so what would show is the "no messages
                // yet" copy on a thread that has hundreds. Show the shape of a thread instead, then cross-fade
                // to the real rows, which land in the same geometry.
                val threadEnter = KnitMotion.enterFade()
                val threadExit = KnitMotion.exitFade()
                // weight(1f), not fillMaxSize(): the notice above is an unweighted sibling, so the thread must
                // take the space that is left rather than ask for the whole column.
                // The chat pattern (GitHub #17) sits under all three states, so it does not pop in when the thread loads.
                AnimatedContent(
                    targetState = state.isLoading,
                    transitionSpec = { threadEnter togetherWith threadExit },
                    label = "chatLoading",
                    modifier = Modifier.fillMaxWidth().weight(1f).chatPattern(LocalChatAppearance.current.pattern),
                ) { loading ->
                    if (loading) {
                        ChatSkeleton(
                            // A DM draws no avatar column (see `showSenderName` below), so neither may its
                            // skeleton, or every bubble shifts sideways as the real rows replace it.
                            withAvatars = state.isRoom || state.isBridged || state.isCommons || state.isGroup,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (state.rows.isEmpty() && state.typingPeers.isEmpty()) {
                        EmptyState(modifier = Modifier.fillMaxSize(), isBridged = state.isBridged)
                    } else {
                        // A Box around the thread alone, not the AnimatedContent: the button belongs to the
                        // loaded thread, cross-fades with it, and can never be composed over the skeleton or the
                        // empty state — listState outlives the list, so its stale index would otherwise show it.
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize().testTag("chat_thread").verticalScrollIndicator(listState),
                                contentPadding = PaddingValues(12.dp),
                                // Bottom-anchored so the thread opens on the newest message with no scroll; the data is
                                // reversed to match, making index 0 the newest row, drawn at the bottom. Arrangement.Bottom
                                // keeps a short thread (fewer rows than fit on screen) resting just above the input rather
                                // than floating at the top with a gap beneath the newest bubble.
                                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
                                reverseLayout = true,
                            ) {
                                // Reverse layout: the first item is drawn at the visual bottom, so the typing indicator sits
                                // directly above the input and below the newest message (Signal-style, scrolls with content).
                                // An item here shifts every row's index: listIndexOf above counts it.
                                if (state.typingPeers.isNotEmpty()) {
                                    item(key = "typing_indicator") {
                                        // Fades with the same spec as a message bubble: the indicator arriving and
                                        // leaving is a state change like any other, and it used to blink.
                                        TypingIndicatorRow(
                                            peers = state.typingPeers,
                                            modifier =
                                                Modifier.animateItem(
                                                    placementSpec = null,
                                                    fadeInSpec = KnitMotion.fastEffects(),
                                                    fadeOutSpec = KnitMotion.fastEffects(),
                                                ),
                                        )
                                    }
                                }
                                // The rows and, above each day's first message, its date header (threadItems).
                                // Every item here shifts the index of those older than it: listIndexOf above counts
                                // them by key.
                                items(
                                    thread,
                                    key = { it.key },
                                    // A centred status notice and a chat bubble are different enough shapes that
                                    // sharing one subcomposition slot costs more than it saves. Keyed on plain
                                    // data — statusNoticeText is @Composable and cannot be called from here.
                                    contentType = { item ->
                                        val row = (item as? MessageItem)?.row
                                        when {
                                            item is AlbumItem -> "album"
                                            row == null -> "day_separator"
                                            row.transfer != null -> "transfer"
                                            row.call?.group == true -> "group_call"
                                            row.call != null -> "call"
                                            row.updateRequest != null -> "update_request"
                                            row.kind == MessageEntity.KIND_NORMAL -> "bubble"
                                            else -> "notice"
                                        }
                                    },
                                ) { item ->
                                    // Fade only, no placement animation (`placementSpec = null`): the three
                                    // LaunchedEffects above already drive animateScrollToItem(0) when a message or a
                                    // typing peer arrives, and a placement animation would be sliding rows in one
                                    // direction while the scroll slides the viewport in the other. A new bubble
                                    // appears; nothing travels.
                                    val itemMotion =
                                        Modifier.animateItem(
                                            placementSpec = null,
                                            fadeInSpec = KnitMotion.fastEffects(),
                                            fadeOutSpec = KnitMotion.fastEffects(),
                                        )
                                    val album = item as? AlbumItem
                                    val row =
                                        when (item) {
                                            is MessageItem -> {
                                                item.row
                                            }

                                            // An album's grid stands on its caption row (ADR 2026-12.tpnz).
                                            is AlbumItem -> {
                                                item.anchor
                                            }

                                            is DaySeparator -> {
                                                DaySeparatorRow(label = dayLabel(item.day, today, zone), modifier = itemMotion)
                                                return@items
                                            }
                                        }
                                    val notice = statusNoticeText(row, state.memberTitle)
                                    // Deleting an album deletes every picture in it, here as on the sender's side (ADR 2026-12.tpnz),
                                    // as one delete with one word.
                                    val deleteRow: (String) -> Unit =
                                        album?.let { a -> { _: String -> onDeleteMessages(a.rows.map { it.id }) } } ?: onDeleteMessage
                                    val albumArrivals =
                                        album
                                            ?.rows
                                            .orEmpty()
                                            .mapNotNull { r ->
                                                r.attachmentHash?.let { h -> arrivals[h]?.let { h to it } }
                                            }.toMap()
                                    val transfer = row.transfer
                                    val call = row.call
                                    val asked = row.updateRequest
                                    if (call?.group == true) {
                                        // A group call's card: Join and Rejoin ask for the microphone as the top bar's call
                                        // button does.
                                        val gate = rememberCallMicGate()
                                        GroupCallCard(
                                            record = call,
                                            sentAt = row.sentAt,
                                            live = groupCall?.takeIf { it.rowId == row.id && state.canMeshCall },
                                            people = row.callPeople,
                                            onJoin = { gate.runOrRequestThen(onStartMeshCall) },
                                            onOpen = onOpenGroupCall,
                                            modifier = itemMotion,
                                            joinEnabled = gate.hasMicrophone,
                                        )
                                    } else if (call != null) {
                                        CallNotice(record = call, sentAt = row.sentAt, modifier = itemMotion)
                                    } else if (asked != null) {
                                        UpdateRequestCard(
                                            record = asked,
                                            peerName = state.title,
                                            live = peerUpdate.request?.requestId == asked.requestId,
                                            size = peerUpdate.ownSize,
                                            onSend = peerUpdate.onSend,
                                            onNotNow = peerUpdate.onNotNow,
                                            modifier = itemMotion,
                                            transfer = row.askedTransfer,
                                            onCancel = { row.askedTransfer?.let { onCancelTransfer(it.id) } },
                                        )
                                    } else if (transfer != null) {
                                        TransferCard(
                                            view = transfer,
                                            mine = row.mine,
                                            onAccept = { onAcceptTransfer(transfer.id) },
                                            onDecline = { onDeclineTransfer(transfer.id) },
                                            onCancel = { onCancelTransfer(transfer.id) },
                                            modifier = itemMotion,
                                            onRetry = { onRetryTransfer(transfer.id) },
                                            installReady = transfer.id in peerUpdate.staged,
                                            installing = transfer.id in peerUpdate.installing,
                                            onInstall = { transfer.app?.let { peerUpdate.onInstall(transfer.id, it) } },
                                        )
                                    } else if (notice != null) {
                                        SystemNotice(text = notice, modifier = itemMotion)
                                    } else {
                                        MessageBubble(
                                            row,
                                            modifier = itemMotion,
                                            now = now,
                                            // In a 1:1 DM the peer's name is in the top bar, so don't repeat it on every
                                            // received bubble; show it only where multiple people can speak.
                                            // Every room and group names its authors; a DM does not (the header already
                                            // does). The bridged room needs it most of all — its posts come from
                                            // strangers, and an unattributed one would read as if Knit knew who sent it.
                                            showSenderName = state.isRoom || state.isBridged || state.isCommons || state.isGroup,
                                            imageRatios = imageRatios,
                                            highlighted =
                                                row.id == highlightedMessageId || album?.holds(highlightedMessageId.orEmpty()) == true,
                                            onImageClick = { fullscreenImage = it },
                                            onVideoClick = { fullscreenVideo = it },
                                            onSaveFile = onSaveFile,
                                            onSaveVoice = onSaveVoice,
                                            onDownloadAttachment = onDownloadAttachment,
                                            onOpenProfile = onOpenProfile,
                                            onReact = onReact,
                                            // The Meshtastic room has no tapback form, so it offers no emoji row and a tap can
                                            // never fall through to the radios' cleartext flood. A stale commons takes no
                                            // reaction or reply either: nothing posted there reaches anyone.
                                            // The MeshCore room reacts in MeshCore One's form, on a post that can be named
                                            // (ADR 2026-11.gsqu's 2026-11-21 amendment).
                                            canReact =
                                                (!state.isBridged || (state.isMeshcoreRoom && row.meshcoreReactable)) &&
                                                    !state.commonsStale,
                                            // Nor during an edit, which carries no reply: its banner stands where the
                                            // reply's would, and ending it would drop the reply unseen.
                                            canReply = !state.commonsStale && editing == null,
                                            relayIsCommons = state.isCommons,
                                            quickReactions = quickReactions,
                                            onMoreReactions = { emojiSheetFor = it },
                                            onReply = { msg -> onStartReply(msg.replyRef(state.isMeshcoreRoom, quoteLabels)) },
                                            onEdit = onStartEdit?.takeIf { row.editable },
                                            onQuoteClick = jumpTo,
                                            pinned = pinned.any { it.messageId == row.id },
                                            onSetPinned = onSetPinned,
                                            onDelete = deleteRow,
                                            onBlock = onBlock,
                                            onCopy = onCopy,
                                            onOpenMessageDetails = onOpenMessageDetails,
                                            onExplainRelay = { relayMarkerExplained = it },
                                            onExplainHeardAuthor = { peerId, name ->
                                                heardAuthorExplained = HeardAuthor(peerId, name)
                                            },
                                            voicePlayback = voicePlayback,
                                            onVoicePlay = onVoicePlay,
                                            onVoiceSeek = onVoiceSeek,
                                            voiceSpeech = voiceSpeech,
                                            onTranscribeVoice = onTranscribeVoice,
                                            // Gated on the constant here, not in the bubble, whose previews show a translation.
                                            translation =
                                                if (TRANSLATE_WIRED) {
                                                    translateView?.let {
                                                        translationShown(
                                                            it.translations[row.id],
                                                            row.translation,
                                                            it.models,
                                                            it.filterOn,
                                                            it.reader,
                                                        )
                                                    }
                                                } else {
                                                    null
                                                },
                                            onTranslate = if (TRANSLATE_WIRED && translateView != null) onTranslate else null,
                                            onDownloadTranslateModel = onDownloadTranslateModel,
                                            onDismissTranslation = onDismissTranslation,
                                            onTranslateNotLanguage = onTranslateNotLanguage,
                                            offersTranslate = offersTranslate,
                                            arrival = row.attachmentHash?.let(arrivals::get),
                                            stickerActions = stickers?.actions,
                                            album = album,
                                            albumArrivals = albumArrivals,
                                        )
                                    }
                                }
                                if (state.hasOlder) {
                                    item(key = "older_loading", contentType = "older_loading") {
                                        OlderHistoryRow()
                                    }
                                }
                            }
                            ScrollToNewestButton(
                                visible = showScrollToNewest,
                                onClick = {
                                    // The reader's newest intent wins over a quote still waiting for its rows.
                                    // A jump, not an animation: animateScrollToItem glides through the last few
                                    // screens of history, composing every bubble it passes, and on a thread of
                                    // hundreds that glide drops frames. Signal jumps for the same reason.
                                    pendingQuoteTarget = null
                                    scrollScope.launch { listState.scrollToItem(0) }
                                },
                                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                            )
                        }
                    }
                }
            }
        }

        fullscreenVideo?.let { video ->
            val hash = checkNotNull(video.attachmentHash)
            FullscreenVideoPlayer(
                load = { onLoadVideo(hash, video.attachmentKey) },
                width = video.videoWidth,
                height = video.videoHeight,
                onDismiss = { fullscreenVideo = null },
                onSave = { onSaveVideo(hash, video.attachmentKey, video.attachmentMime) },
            )
        }

        fullscreenImage?.let { fs ->
            FullscreenImageViewer(
                fullscreen = fs,
                now = now,
                onDismiss = { fullscreenImage = null },
                onSave = { shown -> onSaveAttachment(shown.hash, shown.key, shown.mime) },
            )
        }

        emojiSheetFor?.let { messageId ->
            EmojiPickerSheet(
                onPick = { emoji ->
                    onReact(messageId, emoji)
                    emojiSheetFor = null
                },
                onDismiss = { emojiSheetFor = null },
            )
        }

        if (stickerTrayOpen && stickers != null) {
            StickerTraySheet(stickers = stickers, onDismiss = { stickerTrayOpen = false })
        }

        if (showEncryptionInfo) {
            AlertDialog(
                onDismissRequest = { showEncryptionInfo = false },
                icon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                title = { Text(stringResource(R.string.chat_encryption_info_title)) },
                text = { Text(stringResource(R.string.chat_encryption_info_body)) },
                confirmButton = {
                    TextButton(onClick = { showEncryptionInfo = false }) {
                        Text(stringResource(R.string.action_close))
                    }
                },
            )
        }

        if (showRelayInfo) {
            val (relayTitle, relayBody) =
                when (state.relayReach) {
                    RelayReach.Room -> {
                        stringResource(R.string.chat_relay_room_title) to stringResource(R.string.chat_relay_room_body)
                    }

                    RelayReach.NoForwardSecrecy -> {
                        stringResource(R.string.chat_relay_no_fs_title) to
                            stringResource(R.string.chat_relay_no_fs_body, state.title)
                    }

                    RelayReach.Pending, RelayReach.Silent, RelayReach.Covered -> {
                        stringResource(R.string.chat_relay_pending_title) to stringResource(R.string.chat_relay_pending_body)
                    }
                }
            AlertDialog(
                onDismissRequest = { showRelayInfo = false },
                icon = { Icon(Icons.Filled.CloudOff, contentDescription = null) },
                title = { Text(relayTitle) },
                text = { Text(relayBody) },
                confirmButton = {
                    TextButton(onClick = { showRelayInfo = false }) {
                        Text(stringResource(R.string.action_close))
                    }
                },
            )
        }

        if (showLoraInfo) {
            val (loraTitle, loraBody) =
                when (state.loraReach) {
                    LoraReach.LoraOnlyDmsOff -> R.string.chat_lora_only_dms_off_title to R.string.chat_lora_only_dms_off_body
                    LoraReach.LoraOnlySaturated -> R.string.chat_lora_saturated_title to R.string.chat_lora_saturated_body
                    LoraReach.RoomSaturated -> R.string.chat_lora_room_saturated_title to R.string.chat_lora_room_saturated_body
                    LoraReach.RoomBandBusy -> R.string.chat_lora_room_band_busy_title to R.string.chat_lora_room_band_busy_body
                    LoraReach.GroupUnsupported -> R.string.chat_lora_group_title to R.string.chat_lora_group_body
                    LoraReach.LoraOnly, LoraReach.Silent -> R.string.chat_lora_only_title to R.string.chat_lora_only_body
                }
            // Every DM body names the peer; the room's and the group's are about a set of people and take no
            // argument, so they are resolved without one rather than formatted against a placeholder they do
            // not carry.
            val loraNamesPeer =
                state.loraReach != LoraReach.RoomSaturated &&
                    state.loraReach != LoraReach.RoomBandBusy &&
                    state.loraReach != LoraReach.GroupUnsupported
            AlertDialog(
                onDismissRequest = { showLoraInfo = false },
                icon = { Icon(Icons.Outlined.Sensors, contentDescription = null) },
                title = { Text(stringResource(loraTitle)) },
                text = { Text(if (loraNamesPeer) stringResource(loraBody, state.title) else stringResource(loraBody)) },
                confirmButton = {
                    TextButton(onClick = { showLoraInfo = false }) {
                        Text(stringResource(R.string.action_close))
                    }
                },
            )
        }

        if (muteChoosing) {
            // In the chat's window, so the keyboard stays up (ADR 2026-11.pk9u).
            InWindowAlertDialog(
                paneTitle = stringResource(R.string.chat_mute),
                onDismissRequest = { muteChoosing = false },
                title = { Text(stringResource(R.string.chat_mute)) },
                text = {
                    MuteChoices(
                        onPick = {
                            muteChoosing = false
                            onMute(it)
                        },
                    )
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { muteChoosing = false }) { Text(stringResource(R.string.action_cancel)) }
                },
            )
        }

        if (showMeshInfo) {
            AlertDialog(
                onDismissRequest = { showMeshInfo = false },
                icon = { Icon(Icons.Outlined.Public, contentDescription = null) },
                title = { Text(stringResource(R.string.chat_mesh_room_title)) },
                text = {
                    Text(
                        stringResource(if (state.isMeshcoreRoom) R.string.chat_meshcore_room_body else R.string.chat_mesh_room_body),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showMeshInfo = false }) {
                        Text(stringResource(R.string.action_close))
                    }
                },
            )
        }

        if (showPublicConsent) {
            ModalBottomSheet(
                onDismissRequest = onDismissPublicConsent,
                sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
            ) {
                if (state.isMeshcoreRoom) {
                    MeshcorePostConsentBody(
                        boardName = state.meshcoreBoardName,
                        boardCustom = state.meshcoreBoardCustom,
                        sharesPosition = state.meshcoreSharesPosition,
                        onAccept = onAcceptPublicConsent,
                        onDecline = onDismissPublicConsent,
                    )
                } else {
                    PublicPostConsentBody(onAccept = { onAcceptPublicConsent(false, false) }, onDecline = onDismissPublicConsent)
                }
            }
        }

        if (showLocationConsent) {
            ModalBottomSheet(
                onDismissRequest = onDismissLocationConsent,
                sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
            ) {
                LocationConsentBody(isRoom = state.isRoom, onAccept = onAcceptLocationConsent, onDecline = onDismissLocationConsent)
            }
        }

        directSend?.let { sheet ->
            ModalBottomSheet(
                onDismissRequest = onDismissDirectSend,
                sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
            ) {
                when (sheet) {
                    is DirectSendSheet.Choose -> {
                        DirectSendChooserBody(onFile = onChooseFileToSend, onModels = onChooseModelsToSend)
                    }

                    is DirectSendSheet.PickModels -> {
                        TranslationModelsBody(
                            sheet.models,
                            onSend = onSendModels,
                            onCancel = onDismissDirectSend,
                        )
                    }
                }
            }
        }

        showTransferConsent?.let { request ->
            ModalBottomSheet(
                onDismissRequest = onDismissTransferConsent,
                sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
            ) {
                DirectTransferConsentBody(
                    incoming = request.incoming,
                    models = request.models,
                    onAccept = onAcceptTransferConsent,
                    onDecline = onDismissTransferConsent,
                )
            }
        }

        longVideoMs?.let { durationMs ->
            // Asked before the encode, not said after it (ADR 2026-10.hmfe's 2026-10-31 amendment): a tap outside or
            // Back is a no, and nothing is staged.
            val length = formatDuration(durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            AlertDialog(
                onDismissRequest = onDismissLongVideo,
                icon = { Icon(Icons.Filled.Videocam, contentDescription = null) },
                title = { Text(stringResource(R.string.chat_video_long_title)) },
                text = { Text(stringResource(R.string.chat_video_long_body, length)) },
                confirmButton = {
                    TextButton(onClick = onSendLongVideo) {
                        Text(stringResource(R.string.action_send))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissLongVideo) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )
        }

        relayMarkerExplained?.let { cause ->
            // The peer's name makes the fallback concrete ("arrives when you and Ana are in range") rather
            // than abstract; in the room and in groups the title is already the collective noun.
            val other = state.title
            AlertDialog(
                onDismissRequest = { relayMarkerExplained = null },
                icon = { Icon(Icons.Filled.CloudOff, contentDescription = null) },
                title = {
                    Text(
                        stringResource(
                            when {
                                state.isCommons && cause == AttachmentRelay.Unsupported -> R.string.chat_relay_commons_unsupported_title
                                state.isCommons && cause == AttachmentRelay.Locked -> R.string.chat_relay_commons_locked_title
                                state.isCommons -> R.string.chat_relay_commons_too_large_title
                                cause == AttachmentRelay.Unsupported -> R.string.chat_relay_unsupported_title
                                cause == AttachmentRelay.Locked -> R.string.chat_relay_locked_title
                                else -> R.string.chat_relay_too_large_title
                            },
                        ),
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            stringResource(
                                when {
                                    // No peer to name: in a commons nothing else carries it, so there is no "arrives when".
                                    state.isCommons && cause == AttachmentRelay.Unsupported -> R.string.chat_relay_commons_unsupported_body

                                    state.isCommons && cause == AttachmentRelay.Locked -> R.string.chat_relay_commons_locked_body

                                    state.isCommons -> R.string.chat_relay_commons_too_large_body

                                    cause == AttachmentRelay.Unsupported -> R.string.chat_relay_unsupported_body

                                    cause == AttachmentRelay.Locked -> R.string.chat_relay_locked_body

                                    else -> R.string.chat_relay_too_large_body
                                },
                                other,
                            ),
                        )
                        // A DM whose peer's build takes direct links, while ours is on: a link can carry what no relay takes.
                        if (state.relayDirectLinkNote && !state.isCommons) {
                            Text(stringResource(R.string.chat_relay_direct_link_note, other))
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { relayMarkerExplained = null }) {
                        Text(stringResource(R.string.action_close))
                    }
                },
            )
        }

        heardAuthorExplained?.let { author ->
            // Dismiss is the plain button and "Open profile" the confirm, because the point of the dialog is the
            // caveat, not the errand: someone who taps a face on this channel should be able to read why the name
            // is a guess and stop there. Following through opens the *contact's* profile by peer id — the row's
            // sender is this phone on a heard post, so `senderNodeId` would open our own.
            AlertDialog(
                onDismissRequest = { heardAuthorExplained = null },
                icon = { Icon(Icons.Outlined.Public, contentDescription = null) },
                title = { Text(stringResource(R.string.chat_mesh_match_title, author.name)) },
                text = { Text(stringResource(R.string.chat_mesh_match_body, author.name)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            heardAuthorExplained = null
                            onOpenProfile(author.peerId)
                        },
                    ) {
                        Text(stringResource(R.string.chat_mesh_match_open))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { heardAuthorExplained = null }) {
                        Text(stringResource(R.string.action_close))
                    }
                },
            )
        }
    }
}

/**
 * A tapped heard-author avatar that resolved to a contact: who to name in the caveat, and whose profile
 * the confirm button opens.
 */
private data class HeardAuthor(
    val peerId: String,
    val name: String,
)

/**
 * The standing statement about a thread's Internet reach, pinned under the header.
 *
 * Renders nothing for [RelayReach.Silent] and [RelayReach.Covered] — coverage is the happy path, and a
 * relay outage is transient and heals itself, so neither earns a permanent line of chrome. Tinted
 * `surfaceVariant` rather than `errorContainer` on purpose: nothing here has failed. The message is
 * delivered by radio exactly as it always was; this only says the Internet shortcut is not available.
 *
 * [onDismiss], when non-null, renders a close button — it is null for every reach but the room's, whose
 * notice is the one that would otherwise never retire itself. See `dismissable`.
 */
@Composable
private fun RelayNotice(
    reach: RelayReach,
    onClick: () -> Unit,
    onDismiss: (() -> Unit)?,
) {
    val label =
        when (reach) {
            RelayReach.Room -> R.string.chat_relay_room
            RelayReach.Pending -> R.string.chat_relay_pending
            RelayReach.NoForwardSecrecy -> R.string.chat_relay_no_fs
            RelayReach.Silent, RelayReach.Covered -> return
        }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().testTag("chat_relay_notice"),
    ) {
        Row(
            // The close button is a sibling of the clickable, not inside it: the row's tap opens the
            // explanation, and a dismiss that also fired it would flash the dialog it just closed.
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .clickable(onClick = onClick, role = Role.Button)
                        .padding(
                            start = 16.dp,
                            top = 8.dp,
                            bottom = 8.dp,
                            end = if (onDismiss != null) 8.dp else 16.dp,
                        ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudOff,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(text = stringResource(label), style = MaterialTheme.typography.bodySmall)
            }
            if (onDismiss != null) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("chat_relay_notice_dismiss"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.chat_relay_notice_dismiss),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/**
 * The pinned messages of this chat (#42), one at a time under the title: the shown pin's author and one-line preview,
 * and "Pinned message 2 of 3" once there is more than one. A tap jumps to the shown message ([onJump], the quote-jump
 * path) and moves the bar on to the next, older pin, wrapping round, as WhatsApp's does; the trailing button unpins
 * the shown one ([onUnpin], which asks for the unpinned state rather than a toggle, so a double tap cannot re-pin it).
 * Renders nothing while nothing is pinned.
 */
@Composable
internal fun PinnedBar(
    pinned: List<PinnedView>,
    onJump: (messageId: String) -> Unit,
    onUnpin: (messageId: String) -> Unit,
) {
    if (pinned.isEmpty()) return
    // Back to the newest pin whenever the set changes, so a pin just made is the one the bar shows.
    var index by rememberSaveable(pinned.map { it.messageId }) { mutableIntStateOf(0) }
    val at = index.mod(pinned.size)
    val shown = pinned[at]
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().testTag("chat_pinned_bar"),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .clickable(role = Role.Button) {
                            onJump(shown.messageId)
                            index = at + 1
                        }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.PushPin,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text =
                            if (pinned.size > 1) {
                                stringResource(R.string.chat_pinned_position, at + 1, pinned.size)
                            } else {
                                stringResource(R.string.chat_pinned_label)
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = shown.author,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            text = shown.preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }
            IconButton(
                onClick = { onUnpin(shown.messageId) },
                modifier = Modifier.testTag("chat_pinned_unpin"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.chat_action_unpin),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * The standing statement that this commons' relay no longer runs it: the operator minted a new invite, so nothing
 * will arrive here again until the user applies the new one. Pinned under the header like [RelayNotice] and in the
 * error container, because unlike every relay state it never clears itself. Tapping it opens the room's details,
 * where Leave is.
 */
@Composable
private fun CommonsStaleNotice(onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth().testTag("chat_commons_stale"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick, role = Role.Button)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(imageVector = Icons.Filled.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(text = stringResource(R.string.commons_stale), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * The standing statement that this DM's peer is reachable over the LoRa board alone — or, in the room,
 * that the board's airtime window is spent or the shared channel is busy while somebody is behind it.
 * Pinned under the header beside the relay notice; renders nothing for [LoraReach.Silent]. The same
 * `surfaceVariant` tint as [RelayNotice], for the same reason: nothing has failed — the message still goes,
 * at SMS pace. No dismiss affordance, unlike [RelayNotice]: every state here clears itself once the radios,
 * the window or the band say so.
 */
@Composable
private fun LoraNotice(
    reach: LoraReach,
    onClick: () -> Unit,
) {
    val label =
        when (reach) {
            LoraReach.LoraOnly -> R.string.chat_lora_only
            LoraReach.LoraOnlyDmsOff -> R.string.chat_lora_only_dms_off
            LoraReach.LoraOnlySaturated -> R.string.chat_lora_saturated
            LoraReach.RoomSaturated -> R.string.chat_lora_room_saturated
            LoraReach.RoomBandBusy -> R.string.chat_lora_room_band_busy
            LoraReach.GroupUnsupported -> R.string.chat_lora_group
            LoraReach.Silent -> return
        }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().testTag("chat_lora_notice"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick, role = Role.Button)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Sensors,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(text = stringResource(label), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * The disclosure shown once, before the first post a user sends to the radio channel.
 *
 * Split can/cannot rather than a paragraph, the way the Internet plane's sheet is (`ui/relay/`), because the
 * two halves are what a person actually has to weigh. The third line is the linkability the first two do not
 * cover: no name rides out with a post any more (ADR 2026-09.9469), but the board's own `Knit abcd` does, and
 * anyone already holding the user's contact card can read that back as them. Burying that mid-sentence would
 * be the kind of technically-true disclosure nobody reads.
 *
 * Decline first, accept second — the destructive-ish choice should not be the one under the thumb.
 */
@Composable
private fun PublicPostConsentBody(
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    // Scrolls, as the sheets below do: on a short screen, at a large font or in a long language its buttons would
    // otherwise be squeezed under the text with no way to reach them.
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.chat_mesh_consent_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.chat_mesh_consent_can_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.chat_mesh_consent_can_body), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.chat_mesh_consent_cannot_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.chat_mesh_consent_cannot_body), style = MaterialTheme.typography.bodyMedium)
        Text(
            text = stringResource(R.string.chat_mesh_consent_scope),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDecline) { Text(stringResource(R.string.chat_mesh_consent_decline)) }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onAccept,
                modifier = Modifier.testTag("chat_mesh_consent_accept"),
            ) { Text(stringResource(R.string.chat_mesh_consent_accept)) }
        }
    }
}

/**
 * The MeshCore room's first-use disclosure (ADR 2026-11.gsqu's Stage 6 amendment, security B3), its own words wherever
 * the Meshtastic sheet's do not fit: a MeshCore board writes its own name in front of every post, so the sheet names it
 * ([boardName]: `Knit xxxx` or the handle its owner chose, ADR 2026-11.f4d3; the generic wording while it is not known
 * yet) and says what that name gives away; the
 * channel key is public, so anyone listening keeps what is posted; a post cannot be taken back; anyone can post under any
 * name; and a MeshCore user's DM to the board gets no answer. What does not go out is the Meshtastic sheet's, word for
 * word. Decline first, accept second, as there.
 */
@Composable
private fun MeshcorePostConsentBody(
    boardName: String?,
    // Whether [boardName] is a name the owner chose rather than Knit's `Knit abcd` default (ADR 2026-11.f4d3).
    boardCustom: Boolean,
    // Whether the board may share where it is (null: not read yet): the position line shows unless it is known not to.
    sharesPosition: Boolean?,
    // Called with whether this rendering showed the position line and a chosen name: what the consent records.
    onAccept: (positionShown: Boolean, customNameShown: Boolean) -> Unit,
    onDecline: () -> Unit,
) {
    // Scrolls: it says more than the Meshtastic sheet, and every line of it must be reachable on a small screen.
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp)
                .testTag("chat_meshcore_consent"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.chat_mesh_consent_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.chat_mesh_consent_can_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.chat_meshcore_consent_can_body), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.chat_meshcore_consent_name_title), style = MaterialTheme.typography.titleSmall)
        Text(
            text =
                if (boardName != null) {
                    stringResource(R.string.chat_meshcore_consent_name_body, boardName)
                } else {
                    stringResource(R.string.chat_meshcore_consent_name_body_unknown)
                },
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(stringResource(R.string.chat_mesh_consent_cannot_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.chat_mesh_consent_cannot_body), style = MaterialTheme.typography.bodyMedium)
        val positionShown = sharesPosition != false
        if (positionShown) {
            Text(
                text = stringResource(R.string.chat_meshcore_consent_position),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("chat_meshcore_consent_position"),
            )
        }
        Text(
            text = stringResource(R.string.chat_meshcore_consent_rules),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // A reaction is a post too (ADR 2026-11.gsqu's 2026-11-21 amendment): it names the post it answers to everyone in range.
        Text(
            text = stringResource(R.string.chat_meshcore_consent_reactions),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDecline) { Text(stringResource(R.string.chat_mesh_consent_decline)) }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { onAccept(positionShown, boardName != null && boardCustom) },
                modifier = Modifier.testTag("chat_mesh_consent_accept"),
            ) { Text(stringResource(R.string.chat_mesh_consent_accept)) }
        }
    }
}

/**
 * The first-use disclosure behind the pin: what goes out, when Knit reads the position, and who receives it
 * in this thread — the room's line is the one that mentions strangers and the day a carried message can sit
 * with them. Shown once, before the system's own permission prompt (which on Android 10–12 the radios already
 * cleared at onboarding, making this the feature's only explicit opt-in there). Decline first, accept second.
 */
@Composable
private fun LocationConsentBody(
    isRoom: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    // Scrolls, as the public-post sheet does: its buttons must stay reachable on a short screen or a long language.
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.chat_location_consent_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.chat_location_consent_can_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.chat_location_consent_can_body), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.chat_location_consent_cannot_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.chat_location_consent_cannot_body), style = MaterialTheme.typography.bodyMedium)
        Text(
            text = stringResource(if (isRoom) R.string.chat_location_consent_scope_room else R.string.chat_location_consent_scope_chat),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDecline) { Text(stringResource(R.string.chat_location_consent_decline)) }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onAccept,
                modifier = Modifier.testTag("chat_location_consent_accept"),
            ) { Text(stringResource(R.string.chat_location_consent_accept)) }
        }
    }
}

/**
 * The first-use disclosure behind a direct file transfer, shown once per device on whichever side reaches it
 * first: how the file travels, what it costs while it does, and the one line that differs by role — what the
 * sender still controls, and where the receiver's copy lands.
 *
 * It exists because a direct transfer breaks the rules the rest of Knit taught the user. Everything else here
 * is small, sealed and carried by the mesh; this leaves the mesh entirely, takes the Wi-Fi radio with it, and
 * ends with a file sitting in shared storage that Knit never looked inside. Decline first, accept second.
 */
@Composable
private fun DirectTransferConsentBody(
    incoming: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    models: Boolean = false,
) {
    Column(
        // Scrollable, unlike the two sheets above: this one has the most to say, and on a short screen or at
        // a large font scale its buttons would otherwise sit below the bottom of the window with no way to
        // reach them. A disclosure whose "Continue" cannot be tapped is worse than no disclosure.
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val title = if (incoming) R.string.chat_transfer_consent_title_receive else R.string.chat_transfer_consent_title_send
        Text(stringResource(title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.chat_transfer_consent_can_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.chat_transfer_consent_can_body), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.chat_transfer_consent_cannot_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.chat_transfer_consent_cannot_body), style = MaterialTheme.typography.bodyMedium)
        val scope =
            when {
                // Models are checked against this build's own pins and installed, never saved to Downloads.
                incoming && models -> R.string.chat_transfer_consent_scope_receive_models

                incoming -> R.string.chat_transfer_consent_scope_receive

                else -> R.string.chat_transfer_consent_scope_send
            }
        Text(
            text = stringResource(scope),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDecline) { Text(stringResource(R.string.chat_transfer_consent_decline)) }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onAccept,
                modifier = Modifier.testTag("chat_transfer_consent_accept"),
            ) { Text(stringResource(R.string.chat_transfer_consent_accept)) }
        }
    }
}

/**
 * The MeshCore room's line above its composer (ADR 2026-11.f4d3): the board's name, cleaned, that the firmware writes in
 * front of every post. It stands while the user types — never the field's placeholder, which goes with the first
 * character — because a rename made in another app is not asked about again once a chosen name was consented to.
 */
@Composable
private fun MeshcorePostingAs(name: String) {
    Text(
        text = stringResource(R.string.chat_meshcore_posting_as, name),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("chat_meshcore_posting_as"),
    )
}

/**
 * What stands in for the composer when the Meshtastic room has nothing to post through: a line saying so, in
 * the slot the input would occupy. Its own footer rather than a disabled [MessageInput] because a greyed-out
 * text field is a puzzle — the user taps it, nothing happens, and nothing explains why.
 */
@Composable
private fun ComposerFooter(
    text: String,
    tag: String = "chat_mesh_footer",
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}

/**
 * The Meshtastic room's standing notice: this is a radio channel Knit's encryption does not cover, and the
 * names on it are unverified — a contact it lines a post up with included, since that match rests on a
 * self-asserted node number. Both facts belong here rather than only in the dialog this opens, because the
 * room is drawn like every other thread in Knit and a person who never taps the strip would take the padlock
 * elsewhere in the app to apply.
 *
 * [keyIsPublic] picks how strongly to say the first one, off the board's own slot 0
 * ([PublicChannelPolicy.primaryKeyIsPublic]). On the channel ADR 045 leaves a Knit board on, the key is
 * Meshtastic's published default and the AES on the air keeps nobody out, so the honest word is
 * *unencrypted*. On a slot 0 the user keyed themselves it is shared with every radio holding that key and
 * with nobody else — better than open, still not end-to-end, and the notice says exactly that instead of
 * calling their own channel open. Unknown reads as public: the room says the worse of the two rather than
 * risk a person believing an open channel is private.
 *
 * Unlike its two neighbours this one is not a *reach* state — nothing about it comes and goes with the
 * radios, and there is no condition under which it stops being true — so it takes no state and never
 * animates away. It is also not dismissable, for the reason the relay room notice is dismissable and this one
 * cannot be: dismissing that one hides a fact about *Knit*, while this hides a warning about strangers.
 */
@Composable
private fun MeshRoomNotice(
    keyIsPublic: Boolean,
    onClick: () -> Unit,
    // The MeshCore room (ADR 2026-11.gsqu's Stage 6 amendment): no name there is ever verified, so it says "never".
    meshcore: Boolean = false,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().testTag("chat_mesh_notice"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick, role = Role.Button)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Public,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text =
                    stringResource(
                        when {
                            meshcore && keyIsPublic -> R.string.chat_meshcore_room_notice
                            meshcore -> R.string.chat_meshcore_room_notice_keyed
                            keyIsPublic -> R.string.chat_mesh_room_notice
                            else -> R.string.chat_mesh_room_notice_keyed
                        },
                    ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * Lock badge shown in the header of encrypted threads (1:1 DMs and groups, never the plaintext Nearby
 * room). Tapping it explains that the conversation is end-to-end encrypted. Neutral-tinted so it reads
 * distinctly from the green verified shield it sits to the left of.
 *
 * It lays out its own 48 dp target around the 24 dp circle it draws, which also spaces it from the name. A target
 * borrowed from its neighbours is cut wherever the top bar's actions cover it: beside a name that fills the title
 * slot, on a 360 dp phone, it measured 41 dp wide (GitLab #354).
 */
@Composable
private fun EncryptionBadge(onClick: () -> Unit) {
    Icon(
        imageVector = Icons.Filled.Lock,
        contentDescription = stringResource(R.string.chat_encrypted_desc),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            Modifier
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .clickable(onClick = onClick)
                .padding(3.dp)
                .size(18.dp),
    )
}

/**
 * The in-bubble "Not on relays" marker: no relay will carry this attachment. It names the relays, not "nearby": a
 * contact's direct link (ADR 2026-10.a5yj) can still carry it over the Internet.
 *
 * Deliberately unalarming — `onSurfaceVariant`, not `error`. Nothing has gone wrong: the message is
 * being delivered by radio exactly as it would be with relays switched off. Only *permanent* causes
 * reach this marker (too large for every relay, or relays that carry no photos at all), so it never
 * appears and then quietly disappears once a retry succeeds; see `attachmentReach`. It goes for good once
 * the DM's peer proves it holds the file (ADR 2026-10.vy27): delivered, the file needs no relay.
 */
@Composable
private fun ColumnScope.NotRelayedMarker(
    // In a commons nothing else carries the attachment, so the marker says it was not uploaded at all.
    commons: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .align(Alignment.End)
                .clip(RoundedCornerShape(4.dp))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick, role = Role.Button)
                .padding(horizontal = 2.dp, vertical = 1.dp)
                .testTag("chat_relay_marker"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.CloudOff,
            contentDescription =
                stringResource(if (commons) R.string.chat_relay_commons_not_uploaded_desc else R.string.chat_relay_not_relayed_desc),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = stringResource(if (commons) R.string.chat_relay_commons_not_uploaded else R.string.chat_relay_not_relayed),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// The bubble draws a translation it is handed in a translating build and in every debug one, whose previews and
// screenshot tests hand it one. A release without translation folds this to false, so R8 drops the bubble's
// translate UI (a parameter's null is a value R8 cannot see through Compose).
private val BUBBLE_TRANSLATES = TRANSLATE_WIRED || BuildConfig.DEBUG

// Internal for MessageBubbleMenuTest, which opens its long-press menu without a whole screen.
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageBubble(
    row: ChatRow,
    now: Long,
    showSenderName: Boolean,
    modifier: Modifier = Modifier,
    // Hash-keyed aspect-ratio cache shared across the list so a re-entering image reserves its height
    // before decode (see [ChatScreen]). Defaulted so the @Preview call sites need no extra wiring.
    imageRatios: MutableMap<String, Float> = HashMap(),
    // True to briefly highlight this bubble after a quote-tap scrolled to it; defaulted for previews.
    highlighted: Boolean = false,
    onImageClick: (FullscreenImage) -> Unit,
    onVideoClick: (ChatRow) -> Unit = {},
    // Saving a file attachment through the storage picker; defaulted so the @Preview call sites and the
    // content tests need no extra wiring.
    onSaveFile: (hash: String, key: String?, name: String?, mime: String?) -> Unit = { _, _, _, _ -> },
    // The long-press Save on a voice note whose bytes are here; defaulted likewise.
    onSaveVoice: (hash: String, key: String?, mime: String?, sentAt: Long) -> Unit = { _, _, _, _ -> },
    // "Tap to download" on a large attachment only Bluetooth could bring (ADR 2026-10.js2p); defaulted likewise.
    onDownloadAttachment: (hash: String) -> Unit = {},
    onOpenProfile: (nodeId: String) -> Unit,
    onReact: (messageId: String, emoji: String) -> Unit,
    // False where the thread carries no reaction (the long-press menu keeps its actions, minus the emoji row);
    // defaulted for previews.
    canReact: Boolean = true,
    // False where nothing can be posted (a stale commons), so the long-press menu offers no Reply.
    canReply: Boolean = true,
    // A commons, where an attachment its relay will not take reaches nobody: the marker says so, not "Not on relays".
    relayIsCommons: Boolean = false,
    // The long-press menu's quick-reaction row and its "+" (opens the full picker); defaulted for previews.
    quickReactions: List<String> = RecentReactions.DEFAULTS,
    onMoreReactions: (messageId: String) -> Unit = {},
    // Reply to this message / tap its quote to jump to the original; defaulted no-ops for previews.
    onReply: (ChatRow) -> Unit = {},
    // The long-press Edit on our own message (ADR 2026-12.awwd): null where it is not offered. Defaulted for previews.
    onEdit: ((ChatRow) -> Unit)? = null,
    onQuoteClick: (messageId: String) -> Unit = {},
    // Whether this message is pinned, and the long-press Pin / Unpin (#42); null offers neither. Defaulted for previews.
    pinned: Boolean = false,
    onSetPinned: ((messageId: String, pinned: Boolean) -> Unit)? = null,
    onDelete: (messageId: String) -> Unit,
    onBlock: (nodeId: String) -> Unit,
    onCopy: (text: String) -> Unit,
    // Opens this message's details screen ("Message info"); defaulted no-op for previews.
    onOpenMessageDetails: (messageId: String) -> Unit = {},
    // Tapping the "Not on relays" marker; defaulted no-op for previews and for bubbles that never show it.
    onExplainRelay: (AttachmentRelay) -> Unit = {},
    // Tapping the avatar of a heard author who resolved to a contact: the caveat, then the way through to
    // that contact's profile. Defaulted no-op for previews and for every bubble outside the bridged room.
    onExplainHeardAuthor: (peerId: String, name: String) -> Unit = { _, _ -> },
    // App-wide voice playback state, and this bubble's play/seek actions. The state is app-wide because only
    // one voice note may sound at a time; a bubble compares its own hash against it to know whether the
    // controls it draws are the live ones. Defaulted for the @Preview call sites.
    voicePlayback: VoicePlayer.Playback? = null,
    onVoicePlay: (hash: String, key: String?) -> Unit = { _, _ -> },
    onVoiceSeek: (hash: String, positionMs: Int) -> Unit = { _, _ -> },
    // The voice note's text slot and its Transcribe (ADR 2026-10.am8d); null where speech is off.
    voiceSpeech: VoiceSpeechView? = null,
    onTranscribeVoice: (hash: String, key: String?) -> Unit = { _, _ -> },
    // This message's translation and the long-press Translate (ADR 2026-10.t2h6): null where translation is not wired.
    translation: TranslationShown? = null,
    onTranslate: ((ChatRow) -> Unit)? = null,
    onDownloadTranslateModel: (ChatRow, TranslateDirection) -> Unit = { _, _ -> },
    onDismissTranslation: (messageId: String) -> Unit = {},
    // "Not English?": the reader says the language was not the one guessed.
    onTranslateNotLanguage: (ChatRow, TranslateLang) -> Unit = { _, _ -> },
    // Whether the menu offers Translate on this row: not on one already in the reader's language. Null offers it.
    offersTranslate: (suspend (ChatRow) -> Boolean)? = null,
    // How far this row's attachment has got while its bytes stream in over a nearby link (#115). Defaulted for
    // the @Preview call sites and for every row whose attachment is held or not on its way.
    arrival: ArrivingFile? = null,
    // The long-press Save sticker / Remove from stickers (ADR 2026-11.rk6d): null where the tray is not wired. Defaulted
    // for previews.
    stickerActions: StickerActions? = null,
    // The album [row] anchors (ADR 2026-12.tpnz): its pictures drawn as one grid in place of [row]'s own; [row] is its
    // caption, reply, reactions, menu and time. Null for every bubble but an album's.
    album: AlbumItem? = null,
    // How far each of the album's pictures has got while its bytes stream in, by hash (#115); empty elsewhere.
    albumArrivals: Map<String, ArrivingFile> = emptyMap(),
) {
    // A sticker with nothing beside it is drawn without a bubble (ADR 2026-11.rk6d): the same layout, transparent.
    val sticker = row.showsAsSticker && album == null
    val maxBubbleWidth =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.width
                .toDp()
        } * 0.8f
    val bubbleShape =
        if (row.mine) {
            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 4.dp, bottomStart = 16.dp)
        } else {
            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 4.dp)
        }
    var showPicker by remember { mutableStateOf(false) }
    // Where the bubble is, for the long-press menu's anchor and cut-out (MessageMenuOverlay). Written on every
    // layout; nothing reads it unless the menu is open.
    val bubbleBounds = remember { mutableStateOf(Rect.Zero) }
    // The bubble's drawing, recorded only while its menu is open, which the menu's layer draws lifted over the scrim.
    val bubbleLayer = rememberGraphicsLayer()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // A message flagged by the on-device text moderator is collapsed until the user taps to reveal it. Keyed on the edit
    // too (ADR 2026-12.awwd): a reveal was given to the words it showed, and an edit's new words ask again.
    var revealed by remember(row.id, row.editId) { mutableStateOf(false) }
    // The same for a translation the filter hides, on its own: the original's reveal is not the translation's.
    var translationRevealed by remember(row.id, row.editId) { mutableStateOf(false) }
    // A translated message shows its translation; this is the reader's tap back to the original.
    var showingOriginal by remember(row.id) { mutableStateOf(false) }
    // Whether the reader can see words in this bubble to translate: a body, not collapsed by the filter.
    val readableBody = row.body.isNotBlank() && (!row.moderationFlagged || revealed)
    val context = LocalContext.current
    // The body without its position token, which the card below draws in its place. The raw body stays what
    // "Copy" copies: a pasted `geo:` line is the one form every maps app reads.
    val shownBody = remember(row.body, row.location) { if (row.location != null) GeoUri.strip(row.body) else row.body }
    // Which arm draws the attachment, and whether it runs edge to edge (ADR 2026-12.k5bq): flush at the top with nothing
    // above it, and at the bottom, carrying the time and ticks, with nothing below it.
    val arm = bubbleArmOf(row, sticker, arriving = arrival != null, album = album != null)
    // A picture's shape: a tall one (a portrait screenshot) narrows its slot, and the bubble with it, so it is drawn whole
    // (ADR 2026-12.k5bq's 2026-12-11 amendment). Seeded from the list's cache or the ThumbHash, and set again when the
    // picture decodes, so a first view narrows too.
    var pictureRatio by remember(row.id, row.attachmentHash) {
        mutableStateOf(
            row.attachmentHash?.let { imageRatios[it] }
                ?: imageRatios[thumbSeedKey(row.id)]
                ?: row.thumb?.let(::thumbRatio),
        )
    }
    // A caption that a narrow slot would run down the screen widens it back, the picture still whole over a blur of itself
    // (the 2026-12-30 amendment). Decided on the message's own words, never the translation or the filter's notice shown
    // in their place, so a tap that swaps those does not resize the picture.
    val emojiCount = emojiOnlyCount(shownBody)
    val bodyStyle = bubbleBodyStyle(emojiCount)
    val narrowCaption = if (arm == BubbleArm.Photo && shownBody.isNotBlank()) narrowCaptionWidth(pictureRatio) else null
    val widened = narrowCaption != null && captionWidens(shownBody, bodyStyle, narrowCaption)
    val mediaWidth = if (arm == BubbleArm.Photo && !widened) pictureSlot(pictureRatio)?.width ?: MEDIA_WIDTH else MEDIA_WIDTH
    val media =
        bubbleMediaLayout(
            arm = arm,
            headerAbove = (!row.mine && showSenderName) || row.origin != null || row.quote != null,
            contentBelow =
                shownBody.isNotBlank() ||
                    (row.location != null && !(row.moderationFlagged && !revealed)) ||
                    row.attachmentRelay.marksNotRelayed(),
        )
    // Fast light-up then slow fade when a tapped quote scrolls to this bubble (see ChatScreen).
    val highlight by animateFloatAsState(
        targetValue = if (highlighted) 1f else 0f,
        animationSpec = tween(durationMillis = if (highlighted) 120 else 600),
        label = "quoteHighlight",
    )
    val bubbleColor =
        lerp(
            if (row.mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.primary,
            0.22f * highlight,
        )
    // The coral that names a person, a mention or a link, as dark as this bubble needs it: light `primary`
    // makes 4.1:1 on either fill, under the 4.5:1 small text needs (the FTL accessibility pass). A sticker's name sits
    // on the chat's own background.
    val accentText = MaterialTheme.colorScheme.primary.readableOn(if (sticker) MaterialTheme.colorScheme.background else bubbleColor)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = if (row.mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (!row.mine && showSenderName) {
            // Four cases, because the name beside a heard Meshtastic author is an unauthenticated claim off
            // an open channel. A Knit author's avatar opens their profile, as everywhere. A heard *stranger*
            // has no profile to open, so the avatar stays inert. A heard author whose node number matched a
            // contact's profile wears that contact's face and does take a tap — but it opens the caveat
            // first, never `profileDetails` directly, because the match is a self-asserted profile field
            // rather than a signature, and a straight-through tap would offer to message somebody who may
            // never have said any of it. The exception is a match the radio's own signature verified
            // (`MeshOrigin.verified`): the words provably came from the radio that contact's profile names,
            // so the avatar opens their profile as a Knit author's does — by peer id, since the row's sender
            // is this phone on a heard post.
            val matchedPeer = row.origin?.peerId
            val verifiedPeer = row.origin?.takeIf { it.verified }?.peerId
            Avatar(
                avatarHash = row.avatarHash,
                name = row.senderName,
                // The colour keys on whoever the face stands for: the matched contact, else the heard
                // radio's own `!hex` label (the sender column is this phone on a heard post), else the
                // Knit author.
                nodeId = row.origin?.let { it.peerId ?: it.nodeLabel } ?: row.senderNodeId,
                size = 40.dp,
                contentDescription =
                    when {
                        verifiedPeer != null -> stringResource(R.string.chat_mesh_author_verified, row.senderName)
                        matchedPeer != null -> stringResource(R.string.chat_mesh_author_contact, row.senderName)
                        row.origin?.meshcore == true -> stringResource(R.string.chat_meshcore_author, row.senderName)
                        row.origin != null -> stringResource(R.string.chat_mesh_author, row.senderName)
                        else -> stringResource(R.string.chat_view_profile, row.senderName)
                    },
                onClick =
                    when {
                        verifiedPeer != null -> ({ onOpenProfile(verifiedPeer) })
                        matchedPeer != null -> ({ onExplainHeardAuthor(matchedPeer, row.senderPlainName) })
                        row.origin != null -> null
                        else -> ({ onOpenProfile(row.senderNodeId) })
                    },
                onClickLabel = if (matchedPeer != null && verifiedPeer == null) stringResource(R.string.chat_mesh_author_action) else null,
            )
            Spacer(Modifier.width(8.dp))
        }
        // Bubble + its reaction chips stack vertically, aligned to the message's side. The Box anchors
        // the long-press menu directly above the bubble.
        Column(horizontalAlignment = if (row.mine) Alignment.End else Alignment.Start) {
            Box(
                Modifier
                    .onGloballyPositioned { bubbleBounds.value = it.anchorBounds() }
                    .then(
                        if (showPicker) {
                            Modifier.drawWithContent {
                                bubbleLayer.record { this@drawWithContent.drawContent() }
                                drawLayer(bubbleLayer)
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Surface(
                    color = if (sticker) Color.Transparent else bubbleColor,
                    contentColor =
                        if (row.mine) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    shape = bubbleShape,
                    modifier =
                        Modifier
                            // A bubble with flush media is as wide as the picture, so a caption wraps to it rather than
                            // leaving a gap beside it.
                            .widthIn(max = if (media.bleeds) minOf(mediaWidth, maxBubbleWidth) else maxBubbleWidth)
                            .testTag("chat_bubble")
                            .combinedClickable(
                                // Tap only reveals a moderation-collapsed message; otherwise no tap action
                                // (and no ripple). Long-press opens the reaction picker.
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { if (row.moderationFlagged && !revealed) revealed = true },
                                onLongClick = { showPicker = true },
                            ),
                ) {
                    Column(
                        modifier =
                            if (sticker) {
                                Modifier.padding(vertical = 2.dp).testTag("chat_sticker")
                            } else {
                                // Flush media meets the bubble's top or bottom edge with no padding between (ADR 2026-12.k5bq).
                                Modifier.padding(
                                    start = BUBBLE_PADDING_H,
                                    end = BUBBLE_PADDING_H,
                                    top = if (media.flushTop) 0.dp else BUBBLE_PADDING_V,
                                    bottom = if (media.flushBottom) 0.dp else BUBBLE_PADDING_V,
                                )
                            },
                    ) {
                        if (!row.mine && showSenderName) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PeerNameText(
                                    text = row.senderName,
                                    discriminator = row.senderDiscriminator,
                                    style = MaterialTheme.typography.labelMedium,
                                    // Not the primary colour a Knit author's name takes: that colour is what
                                    // the eye reads as "a person this app knows", and a heard author — a
                                    // resolved contact included — is the one case where it would be a lie.
                                    // Unless the radio's signature verified the match, which is the one
                                    // case where it is true, and the shield beside the name says why.
                                    color =
                                        if (row.origin != null && !row.origin.verified) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            accentText
                                        },
                                    // As in the header: weight (fill = false) lets a long name ellipsize
                                    // rather than push the shield beside it out of the bubble, while a short
                                    // one still sits snug against it.
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (row.origin?.verified == true) {
                                    Spacer(Modifier.width(4.dp))
                                    // The DM header's verified shield at label size: Meshtastic's own apps
                                    // draw a shield on a signed broadcast, so a reader who knows one knows this.
                                    Icon(
                                        imageVector = Icons.Filled.VerifiedUser,
                                        contentDescription = stringResource(R.string.chat_mesh_signed_by_radio, row.senderPlainName),
                                        tint = MaterialTheme.knitColors.positive,
                                        modifier = Modifier.size(14.dp).testTag("chat_mesh_shield"),
                                    )
                                } else if (row.senderVerified) {
                                    Spacer(Modifier.width(4.dp))
                                    // The same shield the DM header gives a key-verified peer, at label size,
                                    // because a group is where that fact is otherwise invisible: the header
                                    // names the group, not the person, so each bubble has to carry it. It says
                                    // the local user checked this author's safety number — nothing about the
                                    // message, which every group bubble is encrypted and signed alike.
                                    Icon(
                                        imageVector = Icons.Filled.VerifiedUser,
                                        contentDescription = stringResource(R.string.chat_sender_verified, row.senderPlainName),
                                        tint = MaterialTheme.knitColors.positive,
                                        modifier = Modifier.size(14.dp).testTag("chat_verified_shield"),
                                    )
                                }
                            }
                        }
                        row.origin?.let { MeshOriginLine(it, row.senderName) }
                        row.quote?.let { quote ->
                            // Collapsed with the bubble: the quoted words are what got it hidden, or ride along
                            // with a hidden body. A tap on a collapsed quote reveals, rather than jumping away.
                            val collapsed = row.moderationFlagged && !revealed
                            // A sticker has no bubble to hold its quote, so the quote brings a piece of one.
                            Box(
                                if (sticker) {
                                    Modifier
                                        .widthIn(max = STICKER_SIZE * 1.5f)
                                        .background(bubbleColor, RoundedCornerShape(12.dp))
                                        .padding(6.dp)
                                } else {
                                    Modifier
                                }.longPressOverTaps { showPicker = true },
                            ) {
                                QuotedMessage(
                                    quote = quote,
                                    mine = row.mine,
                                    bubbleColor = bubbleColor,
                                    collapsed = collapsed,
                                    bodyShown = shownBody.isNotBlank(),
                                    onClick =
                                        when {
                                            collapsed -> {
                                                { revealed = true }
                                            }

                                            // A MeshCore quote placed on no held post names no message to jump to
                                            // (ADR 2026-11.gsqu's 2026-12-05 amendment).
                                            quote.state == QuoteState.Unavailable || quote.messageId.isBlank() -> {
                                                null
                                            }

                                            else -> {
                                                { onQuoteClick(quote.messageId) }
                                            }
                                        },
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        if (arm != BubbleArm.None && row.attachmentHash != null) {
                            // Flush media under a name or the heard-author line keeps a little air; a quote brings its own.
                            if (media.bleeds && !media.flushTop && row.quote == null) Spacer(Modifier.height(4.dp))
                            // Flush media runs past the bubble's side padding to its edges, and the bubble's shape
                            // rounds it (ADR 2026-12.k5bq).
                            Box(if (media.bleeds) Modifier.bleedHorizontal(BUBBLE_PADDING_H) else Modifier) {
                                when (arm) {
                                    BubbleArm.Video -> {
                                        // A short video (ADR 2026-10.hmfe): its poster stands in from the first moment, with
                                        // js2p's tap, the arrival ring or the play button over it. Ahead of the tap card and
                                        // the name arm: a video is named only so an older build can show it as a file.
                                        VideoBubble(
                                            hash = row.attachmentHash,
                                            poster = row.videoPoster,
                                            durationMs = row.videoDurationMs,
                                            width = row.videoWidth,
                                            height = row.videoHeight,
                                            ready = row.attachmentReady,
                                            flagged = row.attachmentFlagged || row.posterFlagged,
                                            awaitsTap = row.attachmentAwaitsTap,
                                            declaredSize = row.attachmentSize,
                                            wait = row.attachmentWait,
                                            arrival = arrival,
                                            onPlay = { onVideoClick(row) },
                                            onDownload = { onDownloadAttachment(row.attachmentHash) },
                                            onLongClick = { showPicker = true },
                                        )
                                    }

                                    BubbleArm.TapToDownload -> {
                                        // Over the user's limit and only Bluetooth could bring it: nothing is fetched until
                                        // the tap (ADR 2026-10.js2p). Bytes arriving — Wi-Fi Aware needs no tap — put the
                                        // kind's own placeholder and its progress ring back.
                                        TapToDownloadCard(
                                            label =
                                                row.attachmentName
                                                    ?: stringResource(
                                                        if (VoiceAudio.isVoice(row.attachmentMime)) {
                                                            R.string.chat_attachment_voice
                                                        } else {
                                                            R.string.chat_attachment_photo
                                                        },
                                                    ),
                                            // The arm is chosen only with a declared size (bubbleArmOf).
                                            declaredSize = row.attachmentSize ?: 0L,
                                            onDownload = { onDownloadAttachment(row.attachmentHash) },
                                            onLongClick = { showPicker = true },
                                        )
                                    }

                                    BubbleArm.Voice -> {
                                        // Decoded here, under remember, rather than in ChatRow: the row is a data
                                        // class, so holding the bars as an array would give it identity equality and
                                        // recompose every voice bubble on every emission of the message list.
                                        val bars = remember(row.voicePeaks) { VoiceAudio.decodePeaks(row.voicePeaks) }
                                        val live = voicePlayback?.takeIf { it.hash == row.attachmentHash }
                                        VoiceNoteBubble(
                                            ready = row.attachmentReady,
                                            wait = row.attachmentWait,
                                            hash = row.attachmentHash,
                                            durationMs = row.voiceDurationMs,
                                            peaks = bars,
                                            positionMs = live?.positionMs,
                                            playing = live?.playing == true,
                                            // Coral on both sides: both bubble fills are warm (primaryContainer /
                                            // surfaceVariant), and `secondary` is Knit's slate, which reads as a
                                            // foreign accent inside one.
                                            accent = MaterialTheme.colorScheme.primary,
                                            onToggle = { onVoicePlay(row.attachmentHash, row.attachmentKey) },
                                            onSeek = { fraction ->
                                                val total = row.voiceDurationMs ?: 0
                                                if (total > 0) onVoiceSeek(row.attachmentHash, (fraction * total).toInt())
                                            },
                                            onLongClick = { showPicker = true },
                                            arrival = arrival,
                                            transcript =
                                                voiceTranscriptView(
                                                    stored = row.voiceTranscript,
                                                    hash = row.attachmentHash,
                                                    ready = row.attachmentReady,
                                                    speech = voiceSpeech,
                                                ),
                                            onTranscribe = { onTranscribeVoice(row.attachmentHash, row.attachmentKey) },
                                        )
                                    }

                                    BubbleArm.File -> {
                                        // A named attachment is a file: nothing here decodes, so the bubble names it
                                        // and opens it through a saved copy (ADR 2026-09.qq2r, 2026-09.7ad3). The name is what selects this
                                        // arm, not the mime — an image sent under a wrong type still belongs in the
                                        // image arm, where it is screened and blurred.
                                        FileAttachmentBubble(
                                            name = row.attachmentName,
                                            mime = row.attachmentMime,
                                            declaredSize = row.attachmentSize,
                                            heldBytes = row.attachmentBytes,
                                            ready = row.attachmentReady,
                                            wait = row.attachmentWait,
                                            hash = row.attachmentHash,
                                            flagged = row.attachmentFlagged,
                                            arrival = arrival,
                                            onOpen = {
                                                onSaveFile(
                                                    row.attachmentHash,
                                                    row.attachmentKey,
                                                    row.attachmentName,
                                                    row.attachmentMime,
                                                )
                                            },
                                            onLongClick = { showPicker = true },
                                        )
                                    }

                                    BubbleArm.LinkCard -> {
                                        // A link-preview card the sender fetched (ADR: link previews). Keyed on the
                                        // MIME, before the image arm, since a card is a nameless non-image by design.
                                        // Nothing draws until the container has decoded and its link was found in the
                                        // body — never a spinner: the body's own link is tappable meanwhile.
                                        row.linkCard?.let { card ->
                                            LinkPreviewCard(
                                                card = card,
                                                hash = row.attachmentHash,
                                                key = row.attachmentKey,
                                                flagged = row.attachmentFlagged,
                                                onOpen = { openUrl(context, card.url) },
                                                onLongClick = { showPicker = true },
                                                // The bubble's own fill lifted halfway to the surface: the card's words
                                                // read apart from the body under them, in the bubble's colour family.
                                                bandColor = lerp(bubbleColor, MaterialTheme.colorScheme.surface, LINK_BAND_LIFT),
                                            )
                                        }
                                    }

                                    BubbleArm.Sticker -> {
                                        // No tap: a sticker opens no viewer. The long-press is the bubble's own.
                                        StickerImage(row.attachmentHash, row.attachmentMime, row.attachmentKey, mine = row.mine)
                                    }

                                    BubbleArm.Photo -> {
                                        AttachmentImage(
                                            row.attachmentHash,
                                            row.attachmentMime,
                                            row.attachmentKey,
                                            row.attachmentReady,
                                            row.attachmentFlagged,
                                            row.attachmentWait,
                                            arrival = arrival,
                                            imageRatios = imageRatios,
                                            ratio = pictureRatio,
                                            widened = widened,
                                            onRatio = { pictureRatio = it },
                                            onImageClick = {
                                                onImageClick(
                                                    FullscreenImage(it, row.mine, row.senderName, row.sentAt),
                                                )
                                            },
                                            onLongClick = { showPicker = true },
                                            thumb = row.thumb,
                                            rowId = row.id,
                                        )
                                    }

                                    BubbleArm.Album -> {
                                        AlbumGrid(
                                            rows = checkNotNull(album).rows,
                                            count = album.count,
                                            arrivals = albumArrivals,
                                            onOpen = { tapped, pages ->
                                                val images =
                                                    pages.map {
                                                        BlobImage(
                                                            checkNotNull(it.attachmentHash),
                                                            it.attachmentMime,
                                                            it.attachmentKey,
                                                        )
                                                    }
                                                val start =
                                                    BlobImage(
                                                        checkNotNull(tapped.attachmentHash),
                                                        tapped.attachmentMime,
                                                        tapped.attachmentKey,
                                                    )
                                                onImageClick(FullscreenImage(start, row.mine, row.senderName, row.sentAt, pages = images))
                                            },
                                            onDownload = onDownloadAttachment,
                                            onLongClick = { showPicker = true },
                                        )
                                    }

                                    BubbleArm.None -> {}
                                }
                                if (media.metaOnMedia) {
                                    BubbleMeta(
                                        row = row,
                                        now = now,
                                        style = BubbleMetaStyle.OnMedia,
                                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                                    )
                                }
                            }
                            when {
                                media.bleeds && !media.flushBottom -> Spacer(Modifier.height(6.dp))
                                shownBody.isNotBlank() || row.location != null -> Spacer(Modifier.height(4.dp))
                            }
                        }
                        // The position the body carried as a `geo:` line, drawn as a card in its place — and hidden
                        // with the text when the content filter collapsed the message: one verdict, one reveal.
                        row.location?.takeIf { !(row.moderationFlagged && !revealed) }?.let { point ->
                            val noMapsMessage = stringResource(R.string.chat_location_no_maps_app)
                            LocationCard(
                                point = point,
                                onOpen = {
                                    // The pin is labelled with who was there, by their public name: the label goes to
                                    // another app, so never the user's nickname (ADR 2026-12.ak69). No maps app at all is
                                    // answered with the coordinates on the clipboard and a line saying so, never a dead tap.
                                    if (!openLocation(context, point, row.locationPinLabel())) {
                                        onCopy(GeoUri.coordinates(point))
                                        Toast.makeText(context, noMapsMessage, Toast.LENGTH_LONG).show()
                                    }
                                },
                                onCopy = { onCopy(GeoUri.coordinates(point)) },
                                onLongClick = { showPicker = true },
                            )
                            if (shownBody.isNotBlank()) Spacer(Modifier.height(4.dp))
                        }
                        if (shownBody.isNotBlank()) {
                            if (row.moderationFlagged && !revealed) {
                                Text(
                                    text = stringResource(R.string.moderation_text_hidden),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                val mentionStyle =
                                    SpanStyle(
                                        color = accentText,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                val linkStyle =
                                    SpanStyle(
                                        color = accentText,
                                        textDecoration = TextDecoration.Underline,
                                    )
                                // A translation in hand takes the original's place (ADR 2026-10.t2h6); the toggle under it
                                // brings the original back.
                                val translated = translation?.takeIf { BUBBLE_TRANSLATES } as? TranslationShown.Text
                                if (translated != null && !showingOriginal) {
                                    if (translated.hidden && !translationRevealed) {
                                        Text(
                                            text = stringResource(R.string.translate_hidden),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier =
                                                Modifier.longPressOverTaps { showPicker = true }.clickable {
                                                    translationRevealed =
                                                        true
                                                },
                                        )
                                    } else {
                                        // The card above draws the position, as it does for the original: not the token too.
                                        val words = if (row.location != null) GeoUri.strip(translated.text) else translated.text
                                        Text(
                                            text =
                                                annotateMessageBody(
                                                    words,
                                                    row.styledMentions,
                                                    mentionStyle,
                                                    linkStyle,
                                                    onLinkClick = { url -> openUrl(context, url) },
                                                ),
                                            style = bubbleBodyStyle(emojiCount = 0),
                                            modifier = Modifier.longPressOverTaps { showPicker = true },
                                        )
                                    }
                                } else {
                                    // The sender's formatting (ADR 2026-10.p95v); a translation above is drawn plain, since the
                                    // ranges index the original's words.
                                    val shownStyles =
                                        remember(row.body, shownBody, row.styles, emojiCount) {
                                            bubbleStyles(row.body, shownBody, row.styles, emojiOnly = emojiCount > 0)
                                        }
                                    Text(
                                        text =
                                            annotateMessageBody(
                                                shownBody,
                                                row.styledMentions,
                                                mentionStyle,
                                                linkStyle,
                                                onLinkClick = { url -> openUrl(context, url) },
                                                styles = shownStyles,
                                                codeBackground = LocalContentColor.current.copy(alpha = CODE_WASH_ALPHA),
                                            ),
                                        style = bodyStyle,
                                        // A link takes the press for itself, and a long one can fill the bubble.
                                        modifier = Modifier.longPressOverTaps { showPicker = true },
                                    )
                                }
                                when {
                                    translated != null -> {
                                        TranslationToggle(
                                            from = translated.from,
                                            showingOriginal = showingOriginal,
                                            onToggle = { showingOriginal = !showingOriginal },
                                            modifier = Modifier.longPressOverTaps { showPicker = true },
                                            onNotThisLanguage =
                                                if (translated.guessed) {
                                                    { onTranslateNotLanguage(row, translated.from) }
                                                } else {
                                                    null
                                                },
                                        )
                                    }

                                    BUBBLE_TRANSLATES && translation != null -> {
                                        TranslationBlock(
                                            shown = translation,
                                            onDownload = { direction -> onDownloadTranslateModel(row, direction) },
                                            onDismiss = { onDismissTranslation(row.id) },
                                            modifier = Modifier.longPressOverTaps { showPicker = true },
                                        )
                                    }
                                }
                            }
                        }
                        // Reach, not delivery — kept on its own line above the tick so the two facts stay
                        // visually separate. This says the photo will not take the Internet shortcut; the
                        // tick below still reports whether the message itself got there.
                        if (row.attachmentRelay.marksNotRelayed()) {
                            NotRelayedMarker(
                                commons = relayIsCommons,
                                onClick = { onExplainRelay(row.attachmentRelay) },
                                onLongClick = { showPicker = true },
                            )
                        }
                        // Under a picture that meets the bubble's bottom edge the time and tick ride on it instead (ADR 2026-12.k5bq).
                        if (!media.metaOnMedia) {
                            BubbleMeta(
                                row = row,
                                now = now,
                                style = if (sticker) BubbleMetaStyle.StickerPill else BubbleMetaStyle.Footer,
                                modifier = Modifier.align(Alignment.End),
                            )
                        }
                    }
                }
                if (showPicker) {
                    // Resolved as the menu opens, in milliseconds: Translate appears once the row's language is known.
                    // Held as a State and read inside the menu, never here ([ReactionPicker]'s translateOffered).
                    val translateOffered =
                        produceState(initialValue = offersTranslate == null, row.id) {
                            if (offersTranslate != null) value = offersTranslate(row)
                        }
                    // Text the reader can see: a body the filter hides is translated only once revealed.
                    val translatable = BUBBLE_TRANSLATES && readableBody
                    ReactionPicker(
                        anchor = bubbleBounds,
                        bubble = bubbleLayer,
                        quickReactions = quickReactions,
                        canReact = canReact,
                        onPick = { emoji ->
                            onReact(row.id, emoji)
                            showPicker = false
                        },
                        onMore = {
                            showPicker = false
                            onMoreReactions(row.id)
                        },
                        onReply =
                            if (canReply) {
                                {
                                    onReply(row)
                                    showPicker = false
                                }
                            } else {
                                null
                            },
                        onEdit =
                            onEdit?.let { edit ->
                                {
                                    edit(row)
                                    showPicker = false
                                }
                            },
                        // Image-only messages have no text to copy, so omit the action; a voice note with none copies
                        // its transcript, where it has one (ADR 2026-10.am8d).
                        onCopy =
                            (row.body.takeIf { it.isNotBlank() } ?: row.voiceTranscript?.takeIf { it.isNotBlank() })?.let { text ->
                                {
                                    onCopy(text)
                                    showPicker = false
                                }
                            },
                        onTranslate =
                            if (translatable && onTranslate != null) {
                                {
                                    onTranslate(row)
                                    showPicker = false
                                }
                            } else {
                                null
                            },
                        translateOffered = { translateOffered.value },
                        // A voice note whose bytes are here leaves as its own file (ADR 034's 2026-11-23 amendment).
                        onSave =
                            row.attachmentHash
                                ?.takeIf { row.attachmentReady && VoiceAudio.isVoice(row.attachmentMime) }
                                ?.let { hash ->
                                    {
                                        showPicker = false
                                        onSaveVoice(hash, row.attachmentKey, row.attachmentMime, row.sentAt)
                                    }
                                },
                        // Save a sticker to the tray, or take it out (ADR 2026-11.rk6d): only on a sticker this phone can name.
                        stickerSaved = stickerActions?.isSaved(row) == true,
                        onStickerAction =
                            stickerActions?.let { actions ->
                                row.asSticker()?.let { kept ->
                                    {
                                        showPicker = false
                                        if (actions.isSaved(row)) actions.onRemove(kept.plainHash) else actions.onSave(kept)
                                    }
                                }
                            },
                        pinned = pinned,
                        // The opposite of what this bubble shows now: if that is already stale, the write is a no-op.
                        onPinAction =
                            onSetPinned?.let { setPinned ->
                                {
                                    showPicker = false
                                    setPinned(row.id, !pinned)
                                }
                            },
                        onDetails = {
                            showPicker = false
                            onOpenMessageDetails(row.id)
                        },
                        onDelete = {
                            showPicker = false
                            showDeleteConfirm = true
                        },
                        // You can only block other people, not yourself.
                        onBlock =
                            if (!row.mine) {
                                {
                                    onBlock(row.senderNodeId)
                                    showPicker = false
                                }
                            } else {
                                null
                            },
                        onDismiss = { showPicker = false },
                    )
                }
                if (showDeleteConfirm) {
                    // In the chat's window, so the keyboard the long-press left up stays up (MessageMenuOverlay).
                    InWindowAlertDialog(
                        paneTitle = stringResource(R.string.chat_delete_confirm_title),
                        onDismissRequest = { showDeleteConfirm = false },
                        title = { Text(stringResource(R.string.chat_delete_confirm_title)) },
                        text = { Text(stringResource(R.string.chat_delete_confirm_body)) },
                        confirmButton = {
                            TextButton(onClick = {
                                onDelete(row.id)
                                showDeleteConfirm = false
                            }) {
                                Text(
                                    text = stringResource(R.string.chat_delete_confirm_action),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showDeleteConfirm = false }) {
                                Text(stringResource(android.R.string.cancel))
                            }
                        },
                    )
                }
            }
            if (row.reactions.isNotEmpty()) {
                // Signal-style: lift the chips so their top third tucks under the bubble's bottom edge
                // instead of floating below it. [overlapTop] both shifts the row up and reclaims that
                // height, so the next message moves up too (no dead gap left behind).
                ReactionRow(
                    reactions = row.reactions,
                    onToggle = { emoji -> if (canReact) onReact(row.id, emoji) },
                    modifier = Modifier.overlapTop(REACTION_OVERLAP),
                )
            }
        }
    }
}

/**
 * How a bubble's body is set. A short emoji-only message ([emojiCount] over 0) renders enlarged (Signal-style), scaling
 * down as the count grows; annotateMessageBody is a no-op on it (an all-emoji body has no mentions/URLs), so the call
 * stays shared. The Appearance screen's text size scales the body only (GitHub #17), enlarged emoji with it; names, times
 * and the composer keep theirs.
 */
@Composable
private fun bubbleBodyStyle(emojiCount: Int): TextStyle {
    val body = MaterialTheme.typography.bodyLarge
    return when (emojiCount) {
        0 -> body
        1 -> body.copy(fontSize = 44.sp, lineHeight = 52.sp)
        in 2..3 -> body.copy(fontSize = 34.sp, lineHeight = 42.sp)
        else -> body.copy(fontSize = 26.sp, lineHeight = 34.sp)
    }.scaledBy(LocalChatAppearance.current.textSize.scale)
}

/**
 * A quoted-reply block rendered inside a bubble above its body (Signal-style): an accent bar, the quoted
 * author as this reader names them, and a snippet — or a "photo" placeholder when the quoted original was an
 * attachment with no text. Tapping it jumps to the original ([onClick]; null for a quote that names nothing
 * this phone can show).
 *
 * What it may show follows [QuoteView.state] (ADR 2026-10.gpa3): an unverified quote says so under its words, an
 * unavailable one shows none of the claim, and a [collapsed] one — content filtering hides the bubble — shows a
 * stand-in, which carries the tap-to-reveal hint itself when the bubble has no body text to carry it
 * ([bodyShown]).
 */
@Composable
private fun QuotedMessage(
    quote: QuoteView,
    mine: Boolean,
    bubbleColor: Color,
    collapsed: Boolean,
    bodyShown: Boolean,
    onClick: (() -> Unit)?,
) {
    // The block's own tint over the bubble is what the author's name is read against.
    val tint = LocalContentColor.current.copy(alpha = 0.10f)
    val accent =
        (if (mine) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary)
            .readableOn(tint.compositeOver(bubbleColor))
    val photoLabel = stringResource(R.string.chat_reply_photo)
    Row(
        modifier =
            Modifier
                .testTag("chat_quote")
                .clip(RoundedCornerShape(6.dp))
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .background(tint)
                .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(accent),
        )
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            val muted = LocalContentColor.current.copy(alpha = 0.75f)
            if (quote.state == QuoteState.Unavailable) {
                Text(
                    text = stringResource(R.string.chat_quote_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    fontStyle = FontStyle.Italic,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                return@Column
            }
            Text(
                text = quote.author,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val snippet =
                when {
                    collapsed && bodyShown -> stringResource(R.string.chat_quote_hidden)
                    collapsed -> stringResource(R.string.chat_quote_hidden_reveal)
                    else -> quote.snippet.ifBlank { if (quote.hasAttachment) photoLabel else "" }
                }
            if (snippet.isNotEmpty()) {
                Text(
                    text = snippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (quote.state == QuoteState.BeforeEdit) {
                Text(
                    text = stringResource(R.string.chat_quote_before_edit),
                    style = MaterialTheme.typography.labelSmall,
                    fontStyle = FontStyle.Italic,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("chat_quote_before_edit"),
                )
            } else if (quote.edited) {
                Text(
                    text = stringResource(R.string.chat_edited),
                    style = MaterialTheme.typography.labelSmall,
                    fontStyle = FontStyle.Italic,
                    color = muted,
                    maxLines = 1,
                    modifier = Modifier.testTag("chat_quote_edited"),
                )
            }
            if (quote.state == QuoteState.Unverified) {
                Text(
                    text = stringResource(R.string.chat_quote_unverified),
                    style = MaterialTheme.typography.labelSmall,
                    fontStyle = FontStyle.Italic,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Floating menu shown just above a long-pressed bubble: a "Reply" action, a row of quick-reaction emoji,
 * an optional "Copy text" action ([onCopy] is null for messages with no copyable text), an optional "Translate"
 * ([onTranslate]), an optional "Save voice message" ([onSave]), an optional "Pin message" / "Unpin message"
 * ([onPinAction]), a "Message info" action ([onDetails]) opening the per-message details screen, an optional "Block
 * user" action ([onBlock] is null for your own messages), and an always-present "Delete message" action that removes
 * the message from this device only. Up to eight rows, so the menu is kept inside the window ([pickerPosition]).
 */
@Composable
private fun ReactionPicker(
    // The bubble's bounds and recorded drawing: the in-window menu is placed by them and draws the bubble over the scrim.
    // Null (a preview) shows the menu in a Popup over its caller.
    anchor: MutableState<Rect>?,
    bubble: GraphicsLayer?,
    // The quick row: the user's most recent picks (RecentReactions.DEFAULTS until the first), newest first.
    quickReactions: List<String>,
    onPick: (String) -> Unit,
    // The trailing "+": opens the full emoji picker for this message.
    onMore: () -> Unit,
    // Null where nothing can be posted (a stale commons): no Reply action.
    onReply: (() -> Unit)?,
    // Edit our own message's words (ADR 2026-12.awwd): null where it is not offered. Defaulted for previews.
    onEdit: (() -> Unit)? = null,
    onCopy: (() -> Unit)?,
    onDetails: () -> Unit,
    onDelete: () -> Unit,
    onBlock: (() -> Unit)?,
    onDismiss: () -> Unit,
    // False drops the emoji row (and its divider), leaving the actions: a thread that carries no reaction.
    canReact: Boolean = true,
    // Translate this message (ADR 2026-10.t2h6): null where translation is not wired or there is no text to read.
    onTranslate: (() -> Unit)? = null,
    // Whether [onTranslate] is offered on this row, read inside the menu. The answer lands milliseconds after the menu
    // opens, often in the frame its in-window layer first composes, and a value passed down to this picker that changes
    // in that frame never reaches what the layer drew ([MessageMenu]): Translate stayed hidden on every phone.
    translateOffered: () -> Boolean = { true },
    // Save this voice note to the phone: null for anything else, and for a note whose bytes are not here yet.
    onSave: (() -> Unit)? = null,
    // Save this sticker to the tray, or remove it when [stickerSaved] (ADR 2026-11.rk6d): null on anything else.
    stickerSaved: Boolean = false,
    onStickerAction: (() -> Unit)? = null,
    // Pin this message, or unpin it when [pinned] (#42), which also picks the label: null where pins are not wired.
    pinned: Boolean = false,
    onPinAction: (() -> Unit)? = null,
) {
    val spacingPx = with(LocalDensity.current) { 8.dp.roundToPx() }
    // 48 dp cells with 4 dp gaps inside 8 dp side padding, plus the "+" cell: six recents need 376 dp, past
    // a 360 dp phone, and the popup can only clamp to the window edge, not shrink. Show as many recents as
    // the window fits (never fewer than MIN_QUICK_REACTIONS) so the row never clips.
    val windowWidthDp =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.width
                .toDp()
        }.value.toInt()
    val shown = ((windowWidthDp - QUICK_ROW_PADDING_DP) / QUICK_CELL_PITCH_DP - 1).coerceIn(MIN_QUICK_REACTIONS, RecentReactions.SHOWN)
    // Center the bar horizontally over the bubble and place it above; drop below only if it would clip
    // the top of the window, and never past its bottom ([pickerPosition]).
    val positionProvider =
        remember(spacingPx) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset = pickerPosition(anchorBounds, windowSize, popupContentSize, spacingPx)
            }
        }
    val menu: @Composable () -> Unit = {
        Surface(
            modifier = Modifier.testTag("chat_message_menu"),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
        ) {
            // Size the menu to the emoji row's width so the divider/copy row span it, not the screen.
            Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                if (canReact) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        quickReactions.take(shown).forEach { emoji ->
                            val reactWith = stringResource(R.string.chat_react_with, emoji)
                            Text(
                                text = emoji,
                                style = MaterialTheme.typography.headlineSmall,
                                modifier =
                                    Modifier
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button, onClick = { onPick(emoji) })
                                        .minimumInteractiveComponentSize()
                                        .semantics { contentDescription = reactWith }
                                        .padding(8.dp),
                            )
                        }
                        IconButton(onClick = onMore, modifier = Modifier.testTag("chat_react_more")) {
                            Icon(Icons.Outlined.AddReaction, contentDescription = stringResource(R.string.chat_react_more))
                        }
                    }
                    // Delete is always offered, so an emoji row always has actions below it to divide from.
                    HorizontalDivider()
                }
                // Reply leads the action list (Signal-style: it's the primary action).
                if (onReply != null) {
                    PickerAction(
                        icon = Icons.AutoMirrored.Filled.Reply,
                        label = stringResource(R.string.chat_action_reply),
                        onClick = onReply,
                    )
                }
                if (onEdit != null) {
                    PickerAction(
                        icon = Icons.Filled.Edit,
                        label = stringResource(R.string.chat_action_edit),
                        onClick = onEdit,
                    )
                }
                if (onCopy != null) {
                    PickerAction(
                        icon = Icons.Filled.ContentCopy,
                        label = stringResource(R.string.chat_action_copy),
                        onClick = onCopy,
                    )
                }
                if (onTranslate != null && translateOffered()) {
                    PickerAction(
                        icon = Icons.Filled.Translate,
                        label = stringResource(R.string.chat_action_translate),
                        onClick = onTranslate,
                    )
                }
                if (onSave != null) {
                    PickerAction(
                        icon = Icons.Filled.Download,
                        label = stringResource(R.string.chat_action_save_voice),
                        onClick = onSave,
                    )
                }
                if (onStickerAction != null) {
                    PickerAction(
                        icon = if (stickerSaved) Icons.Outlined.BookmarkRemove else Icons.Outlined.BookmarkAdd,
                        label =
                            stringResource(
                                if (stickerSaved) R.string.chat_action_remove_sticker else R.string.chat_action_save_sticker,
                            ),
                        onClick = onStickerAction,
                    )
                }
                if (onPinAction != null) {
                    PickerAction(
                        icon = Icons.Outlined.PushPin,
                        label = stringResource(if (pinned) R.string.chat_action_unpin else R.string.chat_action_pin),
                        onClick = onPinAction,
                    )
                }
                PickerAction(
                    icon = Icons.Outlined.Info,
                    label = stringResource(R.string.chat_action_details),
                    onClick = onDetails,
                )
                if (onBlock != null) {
                    PickerAction(
                        icon = Icons.Filled.Block,
                        label = stringResource(R.string.chat_action_block),
                        onClick = onBlock,
                    )
                }
                PickerAction(
                    icon = Icons.Filled.Delete,
                    label = stringResource(R.string.chat_action_delete),
                    onClick = onDelete,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
    // In the chat's own window when a MessageMenuHost is above (the screen): the keyboard stays up. A Popup is the
    // fallback outside one (a preview), focusable so Back and a tap off it close it.
    if (anchor != null && bubble != null && LocalMessageMenuHost.current != null) {
        MessageMenu(anchor = anchor, bubble = bubble, onDismiss = onDismiss, content = menu)
    } else {
        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = onDismiss,
            properties = PopupProperties(focusable = true),
            content = menu,
        )
    }
}

/**
 * Where the long-press menu goes: centred over the bubble and above it, or below it when it would clip the top of the
 * window, and in both cases moved back inside the window's edges. A tall menu (up to eight rows) under a tall bubble
 * near the top of a small phone would otherwise run off the bottom and hide Block and Delete. A menu taller than the
 * window keeps its top on screen.
 */
internal fun pickerPosition(
    anchorBounds: IntRect,
    windowSize: IntSize,
    popupContentSize: IntSize,
    spacingPx: Int,
): IntOffset {
    val x = anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
    val clampedX = x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
    val above = anchorBounds.top - popupContentSize.height - spacingPx
    val y = if (above >= 0) above else anchorBounds.bottom + spacingPx
    val clampedY = y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
    return IntOffset(clampedX, clampedY)
}

/**
 * One full-width row of the long-press menu: leading icon + label. Extracted because the menu holds up to eight
 * of these and the only differences are the icon, the label and whether it is destructive ([tint]).
 */
@Composable
private fun PickerAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = LocalContentColor.current,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable { onClick() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            // Decorative: the label beside it already names the action.
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = tint,
        )
    }
}

/**
 * How far the reaction row is pulled up into the bubble's bottom edge so the chips' top edge tucks
 * under it (Signal-style) instead of floating below. The chips are now sized to their visible pill (no
 * 48.dp min-touch-target margin), so this is the real visible overlap — a few dp of the pill's top.
 * Tune by a few dp on-device if the overlap looks off.
 */
private val REACTION_OVERLAP = 6.dp

/**
 * Pull a composable up by [amount] *and* shrink the height it reports to its parent by the same amount,
 * so it overlaps whatever sits above it while letting following content move up to meet it (a plain
 * `offset` would leave a dead gap below). Used to tuck reaction chips under the message bubble.
 */
private fun Modifier.overlapTop(amount: Dp) =
    this.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val dy = amount.roundToPx()
        layout(placeable.width, (placeable.height - dy).coerceAtLeast(0)) {
            placeable.place(0, -dy)
        }
    }

/** Aggregated reaction chips shown below a bubble; tapping a chip toggles the local user's reaction. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReactionRow(
    reactions: List<ReactionSummary>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        // Chips arriving and leaving change the bubble's footprint; reflow rather than snap.
        modifier = modifier.animateContentSize(KnitMotion.spatial()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        reactions.forEach { reaction ->
            ReactionChip(reaction, onClick = { onToggle(reaction.emoji) })
        }
    }
}

@Composable
private fun ReactionChip(
    reaction: ReactionSummary,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val chipDescription =
        pluralStringResource(
            R.plurals.chat_reaction_count,
            reaction.count,
            reaction.count,
            reaction.emoji,
        )
    // Toggling my own reaction repaints the pill; ease it so the tap reads as the same chip changing state
    // rather than as one chip being swapped for another.
    val container by animateColorAsState(
        targetValue =
            if (reaction.mine) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        animationSpec = KnitMotion.effects(),
        label = "reactionContainer",
    )
    val onContainer by animateColorAsState(
        targetValue =
            if (reaction.mine) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        animationSpec = KnitMotion.effects(),
        label = "reactionOnContainer",
    )
    val haptics = LocalHapticFeedback.current
    Surface(
        shape = shape,
        color = container,
        contentColor = onContainer,
        border = if (reaction.mine) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier =
            Modifier
                .clip(shape)
                .clickable(
                    role = Role.Button,
                    // A tap gets no haptic for free the way a long-press does, and this chip is small
                    // enough that a fingertip can cover the state change it just caused.
                    onClick = {
                        haptics.performHapticFeedback(
                            if (reaction.mine) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                        )
                        onClick()
                    },
                )
                // Deliberately no minimumInteractiveComponentSize(): the 48.dp min-touch box padded each
                // pill out with invisible margin, spreading the chips far apart. Sizing to the visible pill
                // packs them tightly like Signal. Toggling an existing reaction is a secondary action (the
                // long-press picker is the primary path), so the smaller target is an acceptable trade.
                .semantics { contentDescription = chipDescription },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(text = reaction.emoji, style = MaterialTheme.typography.labelLarge)
            // A lone reaction shows just the emoji (Signal-style); the count appears once it's shared.
            if (reaction.count > 1) {
                Text(
                    text = reaction.count.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

/**
 * The image inside a bubble, edge to edge ([pictureSlot], ADR 2026-12.k5bq): the photo/GIF once fetched (tap to open
 * fullscreen), or a loading placeholder. A picked GIF can be tiny in pixel terms, so the slot is a fixed width that
 * scales it up; the bubble's shape rounds it. Every picture is drawn whole, never cropped: a screenshot's bars and a
 * GIF's words sit at its edges. A tall one narrows the slot, and the bubble reads the same [ratio] to narrow with it,
 * unless a long caption has [widened] the bubble: then the picture stands in the middle of a full-width slot, over a
 * blurred copy of itself.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AttachmentImage(
    hash: String?,
    mime: String?,
    key: String?,
    ready: Boolean,
    flagged: Boolean,
    wait: AttachmentWait,
    arrival: ArrivingFile?,
    imageRatios: MutableMap<String, Float>,
    onImageClick: (BlobImage) -> Unit,
    onLongClick: () -> Unit,
    // The picture's shape as the bubble knows it (decoded, cached or from the ThumbHash); null while nothing gives it.
    ratio: Float? = null,
    // Whether the bubble keeps its full width for the caption under a tall picture ([captionWidens]).
    widened: Boolean = false,
    // The shape the decoded picture measures, so the bubble narrows to it on a first view.
    onRatio: (Float) -> Unit = {},
    // The ThumbHash the message carried (ADR 2026-11.sv25), drawn while the bytes are on their way.
    thumb: Thumb? = null,
    // The row's id: the thumb's shape seeds the ready slot under it, never under the hash another row may also name.
    rowId: String? = null,
) {
    // A flagged image stays hidden behind a placeholder until the user taps to view it.
    var revealed by remember(hash) { mutableStateOf(false) }
    val hidden = flagged && !revealed
    // Bytes Coil could not decode: a wrong key, a corrupt blob, or an attachment kind this build does not
    // know (a newer peer's). Say so instead of spinning forever over the slot.
    var failed by remember(hash) { mutableStateOf(false) }
    val image = if (ready && hash != null && !failed) BlobImage(hash, mime, key) else null
    // Decoded once per thumb, at most 32 px a side; null (and the arriving card) when it will not decode.
    val placeholder = remember(thumb) { thumb?.let(::thumbBitmap) }
    val slot = pictureSlot(ratio)?.let { if (widened) widenedSlot(it) else it }
    // The flagged, failed and arriving boxes take the picture's width, so the bubble does not change width when it lands.
    val boxWidth = slot?.width ?: MEDIA_WIDTH
    Box(
        modifier =
            Modifier
                .then(
                    // The image consumes taps itself (reveal / open fullscreen), so a long-press would never
                    // reach the bubble's combinedClickable — wire it here too so it opens the reaction picker.
                    when {
                        hidden -> {
                            Modifier.combinedClickable(
                                onClick = { revealed = true },
                                onLongClick = onLongClick,
                            )
                        }

                        image != null -> {
                            Modifier.combinedClickable(
                                onClickLabel = stringResource(R.string.chat_view_photo),
                                onClick = { onImageClick(image) },
                                onLongClick = onLongClick,
                            )
                        }

                        else -> {
                            Modifier
                        }
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        when {
            hidden -> {
                Column(
                    modifier =
                        Modifier
                            .size(boxWidth, MEDIA_PLACEHOLDER_HEIGHT)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Filled.VisibilityOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.moderation_image_hidden),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }

            image != null -> {
                // Reserve the bubble at the image's true aspect ratio once we've measured it (cached by
                // hash above the list). Coil doesn't memory-cache animated GIFs, so each re-decodes as it
                // scrolls back into view; without a reserved height the slot collapses to zero mid-decode
                // and snaps back, making the list "skip" when flinging past several GIFs. First view (ratio
                // unknown) falls back to the width-anchored slot — floored at MEDIA_MIN_HEIGHT so it can't
                // collapse to a sliver during the decode window — and records the ratio on load for next time.
                val sizeModifier =
                    slot?.let { Modifier.size(it) }
                        ?: Modifier
                            .width(MEDIA_WIDTH)
                            .heightIn(min = PICTURE_MIN_HEIGHT, max = PICTURE_MAX_HEIGHT)
                // `ready` only means the blob bytes are in the DB; Coil still runs an off-thread read → decrypt →
                // (animated) decode before the first frame paints, and repeats it on every scroll-in since
                // animated WebP isn't memory-cached. Hold the spinner over the reserved slot until that decode
                // lands, so the bubble never flashes an empty box or pops in late. Re-arms per hash on scroll-in.
                // A preview's picture comes from its handler in the same frame, with no recomposition after it: drawn settled.
                val inspecting = LocalInspectionMode.current
                var decoded by remember(hash) { mutableStateOf(inspecting) }
                Box(contentAlignment = Alignment.Center) {
                    if (widened && slot != null) {
                        val context = LocalContext.current
                        AsyncImage(
                            model = remember(context, image) { backdropRequest(context, image) },
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(slot).testTag("chat_attachment_backdrop"),
                        )
                    }
                    AsyncImage(
                        model = image,
                        contentDescription = stringResource(R.string.chat_attachment_image_desc),
                        // Drawn whole: a shape past even the slot's clamp is letterboxed in the bubble's fill, never cut.
                        contentScale = ContentScale.Fit,
                        onSuccess = { state ->
                            val measured = state.result.image
                            if (hash != null && measured.width > 0 && measured.height > 0) {
                                val measuredRatio = measured.width.toFloat() / measured.height.toFloat()
                                imageRatios[hash] = measuredRatio
                                onRatio(measuredRatio)
                            }
                            decoded = true
                        },
                        onError = { failed = true },
                        modifier = sizeModifier,
                    )
                    if (!decoded) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
            }

            failed -> {
                Column(
                    modifier =
                        Modifier
                            .size(boxWidth, MEDIA_PLACEHOLDER_HEIGHT)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .testTag("chat_attachment_unavailable"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Filled.BrokenImage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.chat_attachment_unavailable),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }

            placeholder != null -> {
                ThumbPlaceholder(placeholder, ratio = thumb?.let(::thumbRatio), rowId, hash, arrival, wait, imageRatios, slot)
            }

            else -> {
                Column(
                    modifier =
                        Modifier
                            .size(boxWidth, MEDIA_PLACEHOLDER_HEIGHT)
                            .background(MaterialTheme.colorScheme.surface),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    ArrivalIndicator(key = hash, arrival = arrival, size = 24.dp, stopped = wait.stopped)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        arrival?.let { arrivalText(it) } ?: attachmentWaitTitle(wait) ?: stringResource(R.string.chat_loading_photo),
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    attachmentWaitHint(wait, arrival)?.let { hint ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            hint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp).testTag("chat_attachment_wait"),
                        )
                    }
                }
            }
        }
    }
}

/** Where a row's thumb seeds its picture's shape in the ratio cache: under the row, never the hash (ADR 2026-11.sv25). */
private fun thumbSeedKey(rowId: String): String = "thumb:$rowId"

/**
 * A picture still on its way, drawn from the ThumbHash its message carried (ADR 2026-11.sv25): the blur at the
 * picture's approximate shape, sized as the picture will be so the bubble does not jump when the bytes land, with the
 * arriving pill over it. The thumb's shape seeds [imageRatios] under the row's own id ([thumbSeedKey]), so a row naming
 * another's hash never shapes that one, until the decoded picture measures its own under its hash.
 */
@Composable
private fun ThumbPlaceholder(
    placeholder: ImageBitmap,
    ratio: Float?,
    rowId: String?,
    hash: String?,
    arrival: ArrivingFile?,
    wait: AttachmentWait,
    imageRatios: MutableMap<String, Float>,
    // The slot the picture will take, as the bubble sizes it.
    slot: DpSize?,
) {
    if (rowId != null && ratio != null) SideEffect { imageRatios.putIfAbsent(thumbSeedKey(rowId), ratio) }
    // The slot the picture will take (a square while nothing gives a shape), so nothing jumps when it lands.
    Box(
        modifier = Modifier.size(slot ?: DpSize(MEDIA_WIDTH, MEDIA_WIDTH)).testTag("chat_attachment_thumb"),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = placeholder,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.Low,
            modifier = Modifier.fillMaxSize(),
        )
        Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.6f)) {
            Column(
                modifier = Modifier.padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ArrivalIndicator(key = hash, arrival = arrival, size = 24.dp, color = Color.White, stopped = wait.stopped)
                Spacer(Modifier.height(6.dp))
                Text(
                    arrival?.let { arrivalText(it) } ?: attachmentWaitTitle(wait) ?: stringResource(R.string.chat_loading_photo),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                attachmentWaitHint(wait, arrival)?.let { hint ->
                    Text(
                        hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.8f),
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chat_attachment_wait"),
                    )
                }
            }
        }
    }
}

/**
 * The row above the oldest loaded bubble while there is more history behind it. Under the thread's
 * `reverseLayout` this is emitted after the messages and drawn at the visual top, so scrolling into it is
 * what asks for the next page.
 *
 * A finite indicator on purpose: a `rememberInfiniteTransition` here would keep Compose from ever going
 * idle on a settled screen, and every `waitForIdle` in the seeded and Robolectric suites would time out.
 */
@Composable
private fun OlderHistoryRow() {
    val label = stringResource(R.string.chat_loading_older)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The way back to the newest message for a reader scrolled up into history: a small disc floated over the
 * thread's bottom-end corner. `secondaryContainer` on purpose — both bubble fills are warm (primaryContainer
 * / surfaceVariant) and the send button is `primary`, so slate is the one tone nothing beneath or beside it
 * uses. A small FAB rather than a tonal icon button for its shadow; a flat disc over scrolling bubbles has
 * no edge. Sized to 48dp outright so the ATF audit's touch target is the container itself.
 * `KeyboardArrowDown` is not auto-mirrored: down has no direction, and `BottomEnd` already swaps corners
 * under RTL.
 */
@Composable
private fun ScrollToNewestButton(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = KnitMotion.enterPop(),
        exit = KnitMotion.exitPop(),
        modifier = modifier,
    ) {
        SmallFloatingActionButton(
            onClick = onClick,
            shape = CircleShape,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(48.dp).testTag("chat_scroll_to_bottom"),
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(R.string.chat_scroll_to_bottom),
            )
        }
    }
}

@Composable
private fun EmptyState(
    modifier: Modifier = Modifier,
    isBridged: Boolean = false,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // Fade in rather than paint on arrival. [ChatUiState.isLoading] now keeps this off screen until
        // Room has answered — a hard flash of "no messages yet" on a conversation that has hundreds used to
        // be the worst thing this screen does, and the skeleton owns that gap instead. What is left is the
        // arrival itself: a thread that turns out to be empty gets one rather than a snap. A preview (and so a
        // screenshot test) renders one frame, before the effect runs, so it starts shown there.
        val inspecting = LocalInspectionMode.current
        var shown by remember { mutableStateOf(inspecting) }
        LaunchedEffect(Unit) { shown = true }
        AnimatedVisibility(visible = shown, enter = KnitMotion.enterFade(), exit = KnitMotion.exitFade()) {
            Text(
                // The radio room's emptiness is about a channel, not about nearby devices.
                text = stringResource(if (isBridged) R.string.chat_mesh_empty else R.string.chat_empty),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Placeholder bubbles for a thread that is still loading (see [ChatUiState.isLoading]). The geometry mirrors
 * the real list exactly — same 12.dp content padding, same 6.dp gaps, same bottom-anchored reverse layout,
 * same 40.dp avatar and bubble corners as [MessageBubble] — so the arriving rows replace it without a jump.
 *
 * The pattern of widths is fixed rather than random: a skeleton that reshuffled between recompositions would
 * read as content changing rather than as content loading. It is also not scrollable and carries no
 * semantics — there is nothing here to read or reach, and the real thread takes the space back as soon as
 * Room answers.
 */
@Composable
private fun ChatSkeleton(
    withAvatars: Boolean,
    modifier: Modifier = Modifier,
) {
    // Hoisted to the list, so every placeholder on screen breathes on one transition rather than its own.
    val blockColor = skeletonBlockColor(skeletonPulseAlpha(label = "chatSkeleton"))
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
        reverseLayout = true,
        userScrollEnabled = false,
    ) {
        items(SKELETON_BUBBLES) { bubble ->
            BubbleSkeleton(bubble = bubble, withAvatars = withAvatars, blockColor = blockColor)
        }
    }
}

/** One placeholder bubble: [SkeletonBubble.mine] picks the side, the tail corner and whether an avatar leads. */
@Composable
private fun BubbleSkeleton(
    bubble: SkeletonBubble,
    withAvatars: Boolean,
    blockColor: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (bubble.mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (!bubble.mine && withAvatars) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(blockColor))
            Spacer(Modifier.width(8.dp))
        }
        Box(
            Modifier
                .fillMaxWidth(bubble.widthFraction)
                .height(bubble.height)
                .clip(
                    if (bubble.mine) {
                        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 4.dp, bottomStart = 16.dp)
                    } else {
                        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 4.dp)
                    },
                ).background(blockColor),
        )
    }
}

/** A placeholder bubble's side, its width as a fraction of the row, and its height (one line, or two). */
private data class SkeletonBubble(
    val mine: Boolean,
    val widthFraction: Float,
    val height: Dp,
)

// The placeholder thread, newest first to match the reversed data the real list is fed. Both sides speak and
// the lengths vary, because a column of identical blocks reads as a broken layout rather than as a
// conversation. Six covers a small phone's thread area; a taller screen keeps its top empty, which is what
// the top of a thread looks like anyway, and the list clips rather than overflows if one is shorter still.
private val SKELETON_BUBBLES =
    listOf(
        SkeletonBubble(mine = false, widthFraction = 0.52f, height = 40.dp),
        SkeletonBubble(mine = true, widthFraction = 0.38f, height = 40.dp),
        SkeletonBubble(mine = true, widthFraction = 0.60f, height = 58.dp),
        SkeletonBubble(mine = false, widthFraction = 0.70f, height = 58.dp),
        SkeletonBubble(mine = false, widthFraction = 0.44f, height = 40.dp),
        SkeletonBubble(mine = true, widthFraction = 0.55f, height = 40.dp),
    )

/**
 * The "now typing" row: the typing peers' avatars (up to three, slightly overlapped for a group/room) beside
 * a received-style bubble carrying the animated [KnitStitchIndicator]. Mirrors a received [MessageBubble]'s
 * avatar + bubble layout so it reads as an incoming message forming. Best-effort presence — the ViewModel
 * feeds it a TTL'd, ephemeral list, so this simply disappears when the list empties.
 */
@Composable
private fun TypingIndicatorRow(
    peers: List<TypingPeer>,
    modifier: Modifier = Modifier,
) {
    if (peers.isEmpty()) return
    val description =
        if (peers.size == 1) {
            stringResource(R.string.chat_typing, peers.first().name)
        } else {
            stringResource(R.string.chat_typing_multiple, peers.first().name)
        }
    Row(
        modifier = modifier.fillMaxWidth().semantics { contentDescription = description },
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        // Overlap avatars when more than one person is typing (a group/room), like a small stack.
        Row(horizontalArrangement = Arrangement.spacedBy((-10).dp)) {
            peers.take(3).forEach { peer ->
                Avatar(avatarHash = peer.avatarHash, name = peer.name, nodeId = peer.nodeId, size = 30.dp)
            }
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 4.dp),
        ) {
            KnitStitchIndicator(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp))
        }
    }
}

/**
 * The status line [row] should render as, or null when it is an ordinary message that belongs in a
 * bubble (see [MessageEntity.kind]).
 *
 * The text is composed here rather than stored, so a notice is localized per device, costs no wire
 * bytes, and re-renders against live state. [ChatRow.senderName] is the resolved peer label, so a
 * colliding name arrives already disambiguated as "Alice (JoyfulFerret)" with no work here. A peer rename
 * and a peer's photo change are the lines that prefer their own snapshot: a rename stores both names
 * ([PeerRename]) so a second rename reads as a progression ("Old is now Mid", then "Mid is now New") instead
 * of two lines that both end in the newest name, and a photo line stores the name the peer had then, so it
 * agrees with the rename lines around it; only a row from before the snapshot was stored uses the live label.
 * [memberTitle] is the group's member-derived title, for a group rename to a name that cleans to nothing.
 *
 * A kind this build doesn't know falls through to null and draws as a bubble. That is the deliberate
 * degradation: a row written by a newer build shows up looking odd rather than disappearing, which is
 * also why [MessageEntity.isStatusNotice] — the predicate that keeps notices out of unread counts and
 * previews — is written as "not KIND_NORMAL" rather than as a list of the kinds below.
 */
@Composable
private fun statusNoticeText(
    row: ChatRow,
    memberTitle: String,
): String? =
    when (row.kind) {
        MessageEntity.KIND_MEMBER_LEFT -> {
            stringResource(R.string.chat_notice_member_left, row.senderName)
        }

        MessageEntity.KIND_MEMBER_REJOINED -> {
            stringResource(R.string.chat_notice_member_rejoined, row.senderName)
        }

        // body is the rename pair (PeerRename); the live label stands in for a new name the row lacks —
        // a row written before the new name was stored, or a peer who cleared theirs.
        MessageEntity.KIND_PEER_RENAMED -> {
            val rename = remember(row.body) { PeerRename.decode(row.body) }
            stringResource(R.string.chat_notice_peer_renamed, rename.from, rename.to ?: row.senderName)
        }

        // body is the name the peer went by when they changed it, so the line agrees with the rename lines
        // around it; an older row (or a blank name) falls back to the live label.
        MessageEntity.KIND_PEER_AVATAR -> {
            stringResource(R.string.chat_notice_peer_avatar, row.body.ifBlank { row.senderName })
        }

        // body is the NEW group name — the old one is gone from live state by the time this renders. Stored raw,
        // as received, and cleaned here as the title is; a name that cleans to display-blank reads as the title the
        // members make (ADR 2026-10.2kfr).
        MessageEntity.KIND_GROUP_RENAMED -> {
            stringResource(R.string.chat_notice_group_renamed, row.senderName, groupNameForDisplay(row.body) ?: memberTitle)
        }

        MessageEntity.KIND_GROUP_PHOTO -> {
            stringResource(R.string.chat_notice_group_photo, row.senderName)
        }

        MessageEntity.KIND_GROUP_CREATED -> {
            if (row.mine) {
                stringResource(R.string.chat_notice_group_created_you)
            } else {
                stringResource(R.string.chat_notice_group_created, row.senderName)
            }
        }

        MessageEntity.KIND_KEY_PIN_REFUSED -> {
            stringResource(R.string.chat_notice_key_pin_refused, row.senderName)
        }

        MessageEntity.KIND_SESSION_RESET -> {
            sessionResetNoticeText(row.body, peerName = row.senderName, at = row.sentAt)
        }

        else -> {
            null
        }
    }

/**
 * The date above the first message of a day ([DaySeparator]), Signal-style: centred in a quiet pill so it reads apart
 * from a [SystemNotice], which is bare centred text. A heading to accessibility services, so TalkBack's heading
 * navigation steps through the thread a day at a time.
 */
@Composable
private fun DaySeparatorRow(
    label: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxWidth().padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = label,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A centered, muted status line in the thread (e.g. "Alice left the chat"); not a sender bubble. */
@Composable
private fun SystemNotice(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 16.dp),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The provenance line under a heard Meshtastic author's name: their `!hex` id, the board's NodeDB name for
 * them when the line above shows a contact instead, how this board heard them, and — when the post came off
 * somebody's MQTT uplink — that it may not be from anywhere nearby.
 *
 * It is deliberately plain text rather than a badge or a chip. A badge is a mark of standing, and the whole
 * point of this line is the opposite: nothing here is verified, and the name above it is a claim — the one
 * mark of standing, the shield on a signature-verified match, sits beside the name, not here. Always
 * shown while it has something to say, never dismissable — an author whose provenance the reader has scrolled
 * past is exactly the one they would misread.
 *
 * The hop count and SNR are the reader's only handle on *how far away* an unverifiable speaker is, which is
 * why they earn a place on a line that is otherwise about doubt: a direct, strong signal is somebody in the
 * next valley, and twelve hops off an Internet uplink is nobody in particular. They describe the LoRa leg to
 * this board and nothing before it — so [MeshOrigin.viaMqtt] comes last, where the caveat it puts on
 * everything to its left is read after them rather than instead of them.
 */
@Composable
private fun MeshOriginLine(
    origin: MeshOrigin,
    senderName: String,
) {
    // A MeshCore room post has no node, hops, signal or signature to tell (ADR 2026-11.gsqu's Stage 6 amendment): its line
    // says only, where its claimed name reads as ours, our board's or someone we know, that the match proves nothing.
    if (origin.meshcore) {
        if (origin.nameClash) {
            Text(
                text = stringResource(R.string.chat_meshcore_name_clash),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("chat_meshcore_name_clash"),
            )
        }
        return
    }
    val parts =
        buildList {
            // The `!hex` id appears exactly once in the bubble. When the name line already *is* the id — the
            // ordinary case for a stranger's first post — repeating it here would say the same nothing twice.
            if (senderName != origin.nodeLabel) add(origin.nodeLabel)
            // The board's own name for the speaker, when the name line shows a contact instead.
            origin.name?.takeIf { it != senderName }?.let(::add)
            // Zero hops is the firmware's "I heard this myself", not a missing value (that is null, when the
            // sender's build never set hop_start) — so it reads as the plain fact it is, not as "0 hops away".
            origin.hops?.let { hops ->
                add(
                    if (hops == 0) {
                        stringResource(R.string.chat_mesh_direct)
                    } else {
                        pluralStringResource(R.plurals.chat_mesh_hops, hops, hops)
                    },
                )
            }
            origin.snrDeci?.let { add(stringResource(R.string.chat_mesh_snr, it / 10f)) }
            if (origin.viaMqtt) add(stringResource(R.string.chat_mesh_mqtt))
            // What the radio's signature proved, when it proved something short of a verified contact: our
            // board vouched for the number, or a contact's number was signed by some other radio. A verified
            // match wears the shield beside the name instead, and an unsigned post says nothing — unsigned is
            // not evidence (pre-2.8 radios never sign, and a long post cannot be).
            when (origin.signed) {
                MeshSignature.BOARD -> add(stringResource(R.string.chat_mesh_signed))
                MeshSignature.MISMATCH -> add(stringResource(R.string.chat_mesh_signature_mismatch))
                MeshSignature.NONE, MeshSignature.CONTACT -> Unit
            }
        }
    if (parts.isEmpty()) return
    Text(
        text = parts.joinToString(" · "),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("chat_mesh_origin"),
    )
}

/**
 * A picture the composer's field took in: from the keyboard ([fromKeyboard]: Gboard's stickers, GIFs and clipboard
 * chips), a paste, or a drag. The keyboard spares a sticker the Cover faces review (ADR 2026-11.rk6d).
 */
class ReceivedImage(
    val uri: Uri,
    val fromKeyboard: Boolean,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageInput(
    state: TextFieldState,
    isSending: Boolean = false,
    // Whether the buttons beside the field take taps yet ([rememberChatSettled]).
    settled: Boolean,
    pendingAttachment: AttachmentStore.Ingested?,
    stagedAttachmentRelay: AttachmentRelay = AttachmentRelay.Silent,
    // A commons: the staged caption says the room won't get an attachment its relay refuses, not the relays' own cause.
    relayIsCommons: Boolean = false,
    candidates: List<MentionCandidate>,
    // What the `@everyone` row would mention, or null where the row is not offered (see [everyoneMentions]).
    everyone: List<Mention>? = null,
    replyingTo: ReplyRef? = null,
    myNodeId: String = "",
    onCancelReply: () -> Unit = {},
    // A sent message whose words the field holds for editing (ADR 2026-12.awwd): its banner stands where a reply's
    // would, and the send button saves the edit.
    editing: EditingMessage? = null,
    onCancelEdit: () -> Unit = {},
    mentions: List<Mention> = emptyList(),
    onMentionAdded: (Mention) -> Unit,
    onMentionsAdded: (List<Mention>) -> Unit = {},
    onAttachClick: () -> Unit,
    onCameraClick: () -> Unit = {},
    // Whether the long-press menu offers "Send a file" (ADR 2026-09.qq2r). Off in the room only, where the
    // long press stays the direct route to the camera it has always been. A recipient whose build predates
    // files is refused at the pick instead, by ChatViewModel.attachFile, so the refusal can say so.
    fileEnabled: Boolean = false,
    onFileClick: () -> Unit = {},
    // "Send location" (offered from the top bar's overflow, not the field): `stagedLocation` is the
    // composer's staged position, drawn as a tile above the field until it is sent or cleared.
    locationScopeIsRoom: Boolean = false,
    stagedLocation: ChatViewModel.StagedLocation? = null,
    onClearLocation: () -> Unit = {},
    onRefreshLocation: () -> Unit = {},
    onOpenLocationSettings: () -> Unit = {},
    onClearAttachment: () -> Unit,
    onReceiveImage: (ReceivedImage) -> Unit,
    onSend: () -> Unit,
    // The pictures staged as one album (ADR 2026-12.tpnz), each removable, and "+" to pick more; empty for none.
    pendingAlbum: List<AttachmentStore.Ingested> = emptyList(),
    onRemoveFromAlbum: (hash: String) -> Unit = {},
    onAddToAlbum: () -> Unit = {},
    // A staged picture the photo editor takes (GitHub #25) opens in it when its thumbnail is tapped.
    canEditStaged: (AttachmentStore.Ingested) -> Boolean = { false },
    onEditStaged: (hash: String) -> Unit = {},
    onTyping: (String) -> Unit = {},
    onDraftChanged: (Draft) -> Unit = {},
    // Whether the text toolbar offers Bold, Italic, Strikethrough and Monospace (ADR 2026-10.p95v). Off in the
    // Meshtastic room, whose line goes to other clients as plain text.
    formatting: Boolean = false,
    // Translating the draft before it is sent (ADR 2026-10.t2h6's amendment): null where translation is not wired.
    draftTranslate: DraftTranslateUi? = null,
    // A line of its own above the field, under the translation line: a DM's peer-update hint (ADR 2026-11.29m7).
    aboveField: (@Composable () -> Unit)? = null,
    onTranslateDraft: (from: TranslateLang?, to: TranslateLang?) -> Unit = { _, _ -> },
    onUndoDraftTranslation: () -> Unit = {},
    onDraftNotThisLanguage: () -> Unit = {},
    linkPreviewLoading: Boolean = false,
    videoEncoding: Float? = null,
    onCancelVideo: () -> Unit = {},
    // The LoRa body budget for this draft ([loraBudgetFor]), or null when it would not ride the board. Above
    // it the composer shows the "long message" hint — a hedge, since the true ceiling is a little higher.
    loraBudget: Int? = null,
    // What the hint says once the draft is past [loraBudget] ([loraHintFor]): the room's "not carried", a DM's hedge.
    @StringRes loraHint: Int = R.string.chat_lora_long_message,
    // A hard UTF-8 byte cap on the draft ([ChatUiState.publicPostBudget]), or null where the ordinary
    // character cap is the only limit. Set only by the Meshtastic room, whose line has to fit one Meshtastic
    // frame — the opposite kind of limit from [loraBudget]: that one hedges about a frame the message might
    // still reach people without, this one is the frame, so the field refuses the byte that would not fit.
    maxBytes: Int? = null,
    // Replaces the field's "Knit Message" hint. The Meshtastic room passes the destination and how it
    // travels, so a field that sends somewhere other than Knit — and without Knit's encryption — says both
    // before a word is typed rather than after.
    hint: String? = null,
    // Whether the trailing button falls back to Attach on an empty draft, and whether its long-press opens
    // the camera. Off in the bridged room: a photo has no way onto a foreign mesh's text channel, so it
    // would flood inside Knit and silently never leave — an affordance that lies about what it does.
    attachEnabled: Boolean = true,
    // Voice notes. Off in the broadcast room (see the call site). While `voiceRecording` is non-null the
    // text field is replaced by the recording bar — there is nothing useful to type mid-recording, and
    // leaving the field live would put the keyboard over the cancel affordance.
    voiceEnabled: Boolean = false,
    voiceRecording: ChatViewModel.VoiceRecording? = null,
    voicePlayback: VoicePlayer.Playback? = null,
    onStartVoice: (locked: Boolean) -> Unit = {},
    onLockVoice: () -> Unit = {},
    onStopVoice: () -> Unit = {},
    onCancelVoice: () -> Unit = {},
    onVoicePlay: (hash: String, key: String?) -> Unit = { _, _ -> },
    onVoiceSeek: (hash: String, positionMs: Int) -> Unit = { _, _ -> },
    // Opens the sticker tray (ADR 2026-11.rk6d) from a button at the start of the field: null where the tray is not
    // wired or the thread takes no images, which draws no button.
    onOpenStickers: (() -> Unit)? = null,
) {
    // Capture images committed by the keyboard (Gboard GIFs), drag-and-drop, or paste. The state-based
    // BasicTextField is required here: it advertises the accepted content MIME types to the IME, so the
    // keyboard offers GIFs instead of "images not supported here".
    //
    // Null where [attachEnabled] is false, and the modifier is then left off entirely rather than given a
    // listener that refuses: what the IME reads is the *presence* of a content receiver, so a field that
    // accepts nothing has to say so by having none. That is what turns Gboard's GIF and sticker tabs into
    // "images not supported here" in the bridged room, where a picture has no way onto a text-only channel
    // and a silently-dropped one would look like Knit had sent it.
    val receiveContentListener =
        if (!attachEnabled) {
            null
        } else {
            remember(onReceiveImage) {
                ReceiveContentListener { transferableContent ->
                    if (!transferableContent.hasMediaType(MediaType.Image)) {
                        transferableContent
                    } else {
                        transferableContent.consume { item ->
                            val uri = item.uri
                            if (uri != null) {
                                onReceiveImage(
                                    ReceivedImage(
                                        uri,
                                        fromKeyboard =
                                            transferableContent.source == TransferableContent.Source.Keyboard,
                                    ),
                                )
                                true
                            } else {
                                false
                            }
                        }
                    }
                }
            }
        }
    // The trailing button doubles as Attach when there's nothing to send, and Send once there is.
    val canSend = state.text.isNotBlank() || pendingAttachment != null || pendingAlbum.isNotEmpty() || stagedLocation != null

    // Show a spinner in the send button only once a send has been in flight past a short grace period.
    // Most sends complete in well under a frame, so gating on the delay keeps them from flashing a
    // spinner; it surfaces only for a genuinely slow send — chiefly the first send after a cold start,
    // which blocks on the one-time toxicity-model load (see ChatViewModel.isSending). When isSending
    // flips false before the delay elapses the effect restarts and cancels the pending delay, so the
    // flag never trips.
    var showSending by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(isSending) {
        if (isSending) {
            delay(SEND_SPINNER_DELAY_MS)
            showSending = true
        } else {
            showSending = false
        }
    }

    // Track the "@token" the cursor is inside to drive the autocomplete dropdown. snapshotFlow observes
    // the field reactively; the LaunchedEffect ties the collector to composition (cancels on dispose).
    // Read once at once, so a draft that opens with its cursor in an "@token" shows its suggestions on the first frame.
    var activeQuery by remember {
        mutableStateOf(state.selection.takeIf { it.collapsed }?.let { activeMentionQuery(state.text.toString(), it.end) })
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() to state.selection }
            .collect { (text, sel) ->
                activeQuery = if (sel.collapsed) activeMentionQuery(text, sel.end) else null
            }
    }
    // Fire a best-effort "now typing" cue on each edit of a non-empty draft; the ViewModel throttles to at
    // most one per interval. drop(1) skips the initial snapshot so opening a thread doesn't announce typing —
    // that covers an empty field and a share-sheet prefill, which lands before this starts. A restored draft
    // can land on either side of it, so the text goes along and the ViewModel, which handed it over, tells
    // the restore from a keystroke.
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }
            .drop(1)
            .collect { text -> if (text.isNotBlank()) onTyping(text) }
    }
    // The draft itself, for the link-preview loop and for keeping — including the initial snapshot, so a draft
    // that already holds a link when the input composes can grow its card. The ViewModel ignores a report
    // that matches what it already keeps, so the restore and a recomposition's re-report stay unpersisted.
    LaunchedEffect(state) {
        snapshotFlow { Draft(state.text.toString(), state.bodySpans()) }.collect(onDraftChanged)
    }
    val formattingLabels = formattingLabels()
    val filtered =
        remember(activeQuery, candidates) {
            activeQuery?.let { filterCandidates(candidates, it.query) }.orEmpty()
        }
    // Outside the five-candidate cap, so offering it never pushes a person off the list.
    val everyoneRow = everyone?.takeIf { activeQuery?.let { q -> matchesEveryone(q.query) } == true }
    val showSuggestions = activeQuery != null && (everyoneRow != null || filtered.isNotEmpty())
    // Read by the field's transformations on every edit and draw, so a mention picked a moment ago is a chip at once.
    val currentMentions by rememberUpdatedState(mentions)
    val chipStyle =
        SpanStyle(
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            background = MaterialTheme.colorScheme.secondaryContainer,
            fontWeight = FontWeight.SemiBold,
        )

    val onCapRefused = rememberCapRefusal(maxBytes)

    fun insertMention(
        query: MentionQuery,
        candidate: MentionCandidate,
    ) {
        val replacement = "@${candidate.displayName} "
        state.edit {
            replace(query.start, query.end, replacement)
            placeCursorBeforeCharAt(query.start + replacement.length)
        }
        onMentionAdded(Mention(nodeId = candidate.nodeId, name = candidate.displayName))
        activeQuery = null
    }

    fun insertEveryone(
        query: MentionQuery,
        mentioned: List<Mention>,
    ) {
        val replacement = "@$EVERYONE_NAME "
        state.edit {
            replace(query.start, query.end, replacement)
            placeCursorBeforeCharAt(query.start + replacement.length)
        }
        onMentionsAdded(mentioned)
        activeQuery = null
    }

    Surface(
        tonalElevation = 2.dp,
        // Edge-to-edge: lift the input bar above the IME and the navigation bar.
        modifier = Modifier.imePadding().navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            // Everything above the input row gives way and scrolls, never the field and its buttons: with the keyboard
            // up on a short phone, the mention suggestions, a reply, an attachment and the hint lines outgrow the room
            // the composer has under the top bar (belowTopBar).
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (showSuggestions) {
                    // Sits above the input row (and so above the keyboard, since the whole Surface is
                    // imePadding-lifted). A plain Column grows upward; a DropdownMenu would open downward.
                    Surface(
                        tonalElevation = 3.dp,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    ) {
                        Column {
                            if (everyoneRow != null) {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .testTag("mention_everyone")
                                            .clickable { activeQuery?.let { insertEveryone(it, everyoneRow) } }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Filled.Groups,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = "@$EVERYONE_NAME",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = stringResource(R.string.chat_mention_everyone_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            filtered.take(5).forEach { candidate ->
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable { activeQuery?.let { insertMention(it, candidate) } }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Avatar(
                                        avatarHash = candidate.avatarHash,
                                        name = candidate.nickname ?: candidate.displayName,
                                        nodeId = candidate.nodeId,
                                        size = 32.dp,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    // The alias is always shown here — this is where the right Alice gets picked —
                                    // muted like a discriminator; a collided label already carries its own. A nicknamed
                                    // person reads as the nickname with the label the mention will carry muted beside it,
                                    // since that label, not the nickname, is what the others see (ADR 2026-12.ak69).
                                    val nickname = candidate.nickname
                                    val shown =
                                        when {
                                            nickname != null -> PeerLabel.text(nickname, candidate.displayName)
                                            candidate.discriminator == null -> PeerLabel.text(candidate.displayName, candidate.alias)
                                            else -> candidate.displayName
                                        }
                                    PeerNameText(
                                        text = shown,
                                        discriminator =
                                            if (nickname != null) {
                                                candidate.displayName
                                            } else {
                                                candidate.discriminator ?: candidate.alias
                                            },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
                if (videoEncoding != null) {
                    VideoEncodingTile(progress = videoEncoding, onCancel = onCancelVideo)
                    Spacer(Modifier.height(8.dp))
                }
                if (pendingAlbum.isNotEmpty()) {
                    StagedAlbumStrip(
                        album = pendingAlbum,
                        onRemove = onRemoveFromAlbum,
                        onAdd = onAddToAlbum,
                        canEdit = canEditStaged,
                        onEdit = onEditStaged,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (pendingAttachment != null) {
                    if (VoiceAudio.isVoice(pendingAttachment.mime)) {
                        // Audition before sending: the same play/waveform/duration row the bubble will draw, so
                        // what the user hears here is visibly the thing that goes out.
                        val live = voicePlayback?.takeIf { it.hash == pendingAttachment.hash }
                        // The description travels on the staged attachment itself, so there is no second
                        // piece of state to keep in step with it.
                        val staged = pendingAttachment.voice
                        val stagedBars = remember(staged) { VoiceAudio.decodePeaks(staged?.peaks) }
                        val stagedTotal = staged?.durationMs ?: 0
                        VoiceNotePreview(
                            durationMs = staged?.durationMs,
                            peaks = stagedBars,
                            positionMs = live?.positionMs,
                            playing = live?.playing == true,
                            // Staged bytes are still plaintext in the blob table — sealing happens on send — so
                            // there is no per-attachment key to hand the player yet.
                            onToggle = { onVoicePlay(pendingAttachment.hash, null) },
                            onSeek = { fraction ->
                                if (stagedTotal > 0) onVoiceSeek(pendingAttachment.hash, (fraction * stagedTotal).toInt())
                            },
                            onClear = onClearAttachment,
                        )
                    } else {
                        AttachmentPreview(
                            attachment = pendingAttachment,
                            relay = stagedAttachmentRelay,
                            commons = relayIsCommons,
                            onClear = onClearAttachment,
                            onEdit = pendingAttachment.takeIf(canEditStaged)?.let { staged -> { onEditStaged(staged.hash) } },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (stagedLocation != null) {
                    StagedLocationTile(
                        staged = stagedLocation,
                        scope =
                            stringResource(
                                if (locationScopeIsRoom) R.string.chat_location_scope_room else R.string.chat_location_scope_chat,
                            ),
                        onClear = onClearLocation,
                        onRefresh = onRefreshLocation,
                        onTurnOn = onOpenLocationSettings,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (linkPreviewLoading && pendingAttachment == null && pendingAlbum.isEmpty()) {
                    LinkPreviewLoadingRow()
                }
                if (editing != null) {
                    EditPreview(editing = editing, onCancel = onCancelEdit)
                    Spacer(Modifier.height(8.dp))
                } else if (replyingTo != null) {
                    ReplyPreview(replyTo = replyingTo, myNodeId = myNodeId, onCancel = onCancelReply)
                    Spacer(Modifier.height(8.dp))
                }
                if (loraBudget != null) {
                    // Derived so the row recomposes only when the draft crosses the budget, not per keystroke.
                    // The formatting rides the frame beside the body, so its bytes count too (named key: the larger).
                    // A zero budget is a draft shape LoRa never carries (a room reply or attachment), empty or not.
                    val overLora by remember(loraBudget) {
                        derivedStateOf {
                            loraBudget == 0 ||
                                LoraSizeHint.utf8Length(state.text) + StyleSpans.wireCost(state.bodySpans(), StyleKey.NAMED) > loraBudget
                        }
                    }
                    if (overLora) {
                        Text(
                            text = stringResource(loraHint),
                            style = MaterialTheme.typography.bodySmall,
                            // Not an error: the message still goes, over the phone radios — only the board is out.
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .testTag("chat_lora_size_hint")
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                }
                if (TRANSLATE_WIRED && draftTranslate != null && voiceRecording == null) {
                    DraftTranslateLine(
                        ui = draftTranslate,
                        canSend = state.text.isNotBlank(),
                        onTranslate = { from, to -> onTranslateDraft(from, to) },
                        onUndo = onUndoDraftTranslation,
                        onNotThisLanguage = onDraftNotThisLanguage,
                    )
                }
                if (voiceRecording == null) aboveField?.invoke()
            }
            // The mic is offered when the composer is otherwise idle, and *kept* for as long as a recording
            // it started is running — until it locks, at which point the stop button takes over the trailing
            // slot and an inline mic beside a running bar would be a second, inert control. The same goes for a
            // note that is finishing: the finger has lifted, and a press would start nothing until it is staged.
            val showMic =
                voiceEnabled &&
                    if (voiceRecording != null) voiceRecording.holdable else !canSend && !showSending
            // The paperclip keeps the mic's rule: offered while the composer is idle, gone once there is
            // something to send. That matches how attaching already works here — the trailing button is
            // Attach only until you type — so a file is picked first and captioned after, like a photo.
            val showFile = fileEnabled && voiceRecording == null && !canSend && !showSending
            // Translate takes their place once there are words: a draft that already holds a translation goes back
            // with Undo, not a second translation the other way.
            val showTranslate =
                TRANSLATE_WIRED && draftTranslate != null && voiceRecording == null && state.text.isNotBlank() &&
                    draftTranslate.translatedFrom == null
            Row(verticalAlignment = Alignment.Bottom) {
                // The field container holds the text field *and* the mic, the way Signal does: sharing the
                // field's background makes the mic read as part of it rather than as a third button
                // competing with send. It stays a control of its own rather than another gesture on the
                // trailing button — that one already spends its tap on send-or-attach and its long-press on
                // the camera (ADR 029), so hold-to-talk would collide head-on.
                //
                // While recording, only the *left half* of this container is replaced — never the container.
                // The mic owns the hold gesture, and a composable that leaves composition has its
                // `pointerInput` coroutine cancelled: taking the whole thing away the instant recording began
                // deleted the very node the finger was resting on, so the release never arrived and every
                // recording ended one frame after it started. The button has to stay under the finger for
                // the whole press.
                //
                // `heightIn` pins the resting height. The hint goes on the first keystroke and the mic on the
                // first non-blank draft, and both measure taller than the bare line of text left behind, so
                // without a floor the field would visibly shrink under the caret as it lost them. It is a
                // floor and not a fixed height: the field still grows as the draft wraps, and with the font
                // scale.
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (voiceRecording != null) {
                        VoiceRecordingBar(
                            elapsedMs = voiceRecording.elapsedMs,
                            amplitude = voiceRecording.amplitude,
                            locked = voiceRecording.locked,
                            phase = voiceRecording.phase,
                            onCancel = onCancelVoice,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        if (onOpenStickers != null) StickerTrayButton(onClick = onOpenStickers)
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .padding(
                                        // The sticker button carries 12dp of inset of its own, as the trailing ones do.
                                        start = if (onOpenStickers != null) 0.dp else 16.dp,
                                        // The inline buttons carry 12dp of their own inset around the icon,
                                        // so the text only has to clear them rather than keep the full margin.
                                        end = if (showMic || showFile || showTranslate) 4.dp else 16.dp,
                                        top = 12.dp,
                                        bottom = 12.dp,
                                    ),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            // The hint is a sibling overlay, so wire it onto the field as its accessibility
                            // label (the field would otherwise be an unnamed edit box); the visible hint is
                            // then marked decorative to avoid TalkBack reading it twice.
                            val messageHint = hint ?: stringResource(R.string.chat_message_hint)
                            if (state.text.isEmpty()) {
                                Text(
                                    messageHint,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                            BasicTextField(
                                state = state,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .then(
                                            receiveContentListener?.let { Modifier.contentReceiver(it) } ?: Modifier,
                                        ).testTag("chat_input")
                                        .semantics { contentDescription = messageHint }
                                        .noAutofillMenu()
                                        .then(if (formatting) Modifier.formattingMenu(state, formattingLabels) else Modifier)
                                        // Ctrl+Enter sends from a hardware keyboard, the one place a
                                        // keyboard-only send is expected. Preview, so the field's own Enter
                                        // handling never sees it and puts a newline in the draft first.
                                        .onPreviewKeyEvent { event ->
                                            val sendChord =
                                                event.type == KeyEventType.KeyDown &&
                                                    event.key == Key.Enter &&
                                                    event.isCtrlPressed
                                            if (sendChord) onSend()
                                            sendChord
                                        },
                                // The byte cap replaces the character one rather than chaining after it: a
                                // Meshtastic line is a fifth of [TextLimits.MESSAGE] at its most generous, so
                                // the character cap could never be the one that bit.
                                // The chips go first: a deletion they widen only shortens the draft, so the
                                // cap after them still judges the edit that actually lands.
                                inputTransformation =
                                    remember(maxBytes, onCapRefused) {
                                        MentionChips { currentMentions }.then(
                                            if (maxBytes != null) {
                                                MaxUtf8Bytes(maxBytes, onCapRefused)
                                            } else {
                                                MaxUtf16Units(TextLimits.MESSAGE, onCapRefused)
                                            },
                                        )
                                    },
                                outputTransformation = remember(chipStyle) { MentionChipStyle({ currentMentions }, chipStyle) },
                                textStyle =
                                    MaterialTheme.typography.bodyLarge.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                                // Enter starts a new line; the send button (or Ctrl+Enter, above) sends. With
                                // `ImeAction.Send` the soft keyboard replaced its Enter key with Send, so there
                                // was no way to break a line on a phone at all. `Default` on a multi-line field
                                // asks the IME for a plain Enter (`IME_FLAG_NO_ENTER_ACTION`), and no
                                // `onKeyboardAction` so an IME that still reports an action can't send either.
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                    if (showMic) {
                        MicButton(
                            onStart = onStartVoice,
                            onLock = onLockVoice,
                            onStop = onStopVoice,
                            onCancel = onCancelVoice,
                            settled = settled,
                            recording = voiceRecording != null,
                        )
                    }
                    // Outboard of the mic, so the paperclip sits next to the send button it feeds rather
                    // than next to the text. It also keeps the mic where it has always been relative to the
                    // field, which matters more than it sounds: the mic owns a hold gesture, and muscle
                    // memory for a press-and-hold is positional.
                    if (showFile) {
                        AttachFileButton(enabled = settled, onClick = onFileClick)
                    }
                    if (showTranslate) {
                        TranslateDraftButton(
                            lit = draftTranslate.hint != null,
                            running = draftTranslate.running,
                            enabled = settled,
                            onClick = { onTranslateDraft(draftTranslate.hint?.from, draftTranslate.hint?.to) },
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (voiceRecording != null) {
                    // No send button mid-recording: there is nothing to send yet, and the note stages for
                    // review when the finger lifts. Once the recording is *locked* the finger has already
                    // lifted and the gesture has ended, so this slot becomes the stop button — the control
                    // lands where the thumb already is. Otherwise it holds an empty slot of the same width,
                    // because collapsing it would widen the field and slide the mic out from under the
                    // finger still holding it.
                    if (voiceRecording.stoppable) {
                        VoiceStopButton(
                            onClick = onStopVoice,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    } else {
                        Spacer(Modifier.size(48.dp))
                    }
                    return@Row
                }
                // Deliberately a Surface + combinedClickable rather than a FilledIconButton: the
                // latter wraps Surface(onClick = ...), whose own `clickable` sits inside whatever
                // modifier we pass and consumes the gesture, so an outer long-press never fires.
                // The colours and shape below are FilledIconButton's own defaults, so it looks the same.
                val takePhotoLabel = stringResource(R.string.action_take_photo)
                // The long press opens the camera only in attach mode, never while an edit holds the field.
                val cameraOnLongPress = attachEnabled && editing == null && !canSend && !showSending
                // The button dips under the finger. graphicsLayer scales the *drawing* only, so the 48.dp
                // touch target the ATF audit checks for is unaffected.
                val sendInteraction = remember { MutableInteractionSource() }
                val sendScale = rememberPressScale(sendInteraction)
                val action =
                    when {
                        showSending -> SendAction.Sending
                        editing != null -> SendAction.Save
                        canSend || !attachEnabled -> SendAction.Send
                        else -> SendAction.Attach
                    }
                val actionDescription =
                    when (action) {
                        SendAction.Sending -> stringResource(R.string.chat_sending)
                        SendAction.Send -> stringResource(R.string.action_send)
                        SendAction.Attach -> stringResource(R.string.action_attach_media)
                        SendAction.Save -> stringResource(R.string.chat_edit_save)
                    }
                // The byte counter belongs to the button it constrains, not to the thread: it says what the
                // *send* will carry, so it rides directly over the send button rather than across the width of
                // the composer where the LoRa hint (about the message's chances, not its size) already lives.
                // The column takes the button's own `CenterVertically` so a thread with no counter — any thread
                // but the bridged room, until a draft runs over its cap — lays out byte for byte as it did before.
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.align(Alignment.CenterVertically),
                ) {
                    if (maxBytes != null) {
                        PostLengthCounter(state = state, maxBytes = maxBytes)
                    } else {
                        MessageLengthCounter(state = state)
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .graphicsLayer {
                                    scaleX = sendScale.value
                                    scaleY = sendScale.value
                                }.testTag("chat_send")
                                .combinedClickable(
                                    enabled = settled,
                                    role = Role.Button,
                                    interactionSource = sendInteraction,
                                    // Swallow taps while a send is in flight (the ViewModel guard also drops
                                    // re-entrant sends, but suppressing the click keeps the button from
                                    // feeling dead-but-pressable).
                                    onClick = {
                                        if (!showSending) {
                                            if (editing != null) {
                                                // Blank words are no edit: the button holds until there are some.
                                                if (state.text.isNotBlank()) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                                    onSend()
                                                }
                                            } else if (canSend || !attachEnabled) {
                                                // The send itself is the only confirmation the composer gives:
                                                // the field clears and the bubble is already at the bottom of a
                                                // list the user may not be looking at.
                                                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                                onSend()
                                            } else {
                                                onAttachClick()
                                            }
                                        }
                                    },
                                    // Only in attach mode: long-pressing *Send* to open a camera would be
                                    // surprising, and could interrupt the send it looks like it triggers.
                                    onLongClickLabel = takePhotoLabel.takeIf { cameraOnLongPress },
                                    onLongClick =
                                        if (cameraOnLongPress) {
                                            { onCameraClick() }
                                        } else {
                                            null
                                        },
                                ),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            // Send / attach / spinner used to hard-swap. As with the delivery tick, the single
                            // description rides on the AnimatedContent: `combinedClickable` merges descendants
                            // into the button node, so two labelled children mid-transition would have the
                            // button announce both.
                            val actionEnter = KnitMotion.enterPop()
                            val actionExit = KnitMotion.exitPop()
                            AnimatedContent(
                                targetState = action,
                                transitionSpec = { actionEnter togetherWith actionExit },
                                label = "sendAction",
                                modifier = Modifier.semantics { contentDescription = actionDescription },
                            ) { current ->
                                when (current) {
                                    SendAction.Sending -> {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(24.dp),
                                            strokeWidth = 2.dp,
                                            // LocalContentColor is the Surface's onPrimary content colour, so
                                            // the spinner reads against the filled container.
                                            color = LocalContentColor.current,
                                        )
                                    }

                                    SendAction.Send -> {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Send,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }

                                    SendAction.Save -> {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }

                                    SendAction.Attach -> {
                                        // The gallery, not "add a photo": the picker behind it offers videos too.
                                        Icon(
                                            imageVector = Icons.Filled.PhotoLibrary,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * How close to a hard byte cap the composer starts showing the count. Roughly the last line of a Meshtastic
 * post, so the number appears while there is still a sentence to finish rather than after the field has
 * already begun refusing keystrokes.
 */
private const val COUNTER_FROM_BYTES = 40

/**
 * `183/193` over the send button, for a draft under a hard byte cap ([MaxUtf8Bytes]).
 *
 * Both halves are shown rather than a remainder: the cap here is short and surprising — a Meshtastic line,
 * not a Knit message — so a bare "10 left" would say how much room is left without ever saying what the room
 * was. Appears only in the last [COUNTER_FROM_BYTES] bytes: a permanent counter over a field almost nobody
 * fills would be chrome, while a field that simply stops accepting input with no warning reads as a bug.
 *
 * The visible text is `183/193`, which TalkBack would read as a fraction, so the node carries a spoken label
 * of its own and the number is marked decorative — the same split the composer's hint already uses.
 */
@Composable
private fun PostLengthCounter(
    state: TextFieldState,
    maxBytes: Int,
) {
    // Derived, so this recomposes on the byte count rather than on every keystroke.
    val used by remember(state, maxBytes) {
        derivedStateOf {
            LoraSizeHint.utf8Length(state.text).takeIf { maxBytes - it <= COUNTER_FROM_BYTES }
        }
    }
    used?.let { bytes ->
        LengthCounter(
            used = bytes,
            max = maxBytes,
            spoken = stringResource(R.string.chat_mesh_post_length_a11y, bytes, maxBytes),
            tag = "chat_public_post_length",
        )
    }
}

/**
 * `2500/2000` over the send button, for a draft past [TextLimits.MESSAGE]. Typing and pasting stop at the cap, so
 * only a draft set from outside the field gets here: shared text, or a translation longer than its original. The
 * send refuses it, and this says how much has to go. Measured as the send measures it, without the outer whitespace.
 */
@Composable
private fun MessageLengthCounter(state: TextFieldState) {
    val over by remember(state) {
        derivedStateOf {
            val length = state.text.trim().length
            length.takeIf { it > TextLimits.MESSAGE }
        }
    }
    over?.let { length ->
        LengthCounter(
            used = length,
            max = TextLimits.MESSAGE,
            spoken = stringResource(R.string.chat_message_length_a11y, length, TextLimits.MESSAGE),
            tag = "chat_message_length",
        )
    }
}

/** The counter both caps draw. [spoken] replaces the visible `183/193`, which TalkBack would read as a fraction. */
@Composable
private fun LengthCounter(
    used: Int,
    max: Int,
    spoken: String,
    tag: String,
) {
    Text(
        text = stringResource(R.string.chat_mesh_post_length, used, max),
        style = MaterialTheme.typography.labelSmall,
        // Red only once the budget is spent: up to then it is information, not a problem.
        color =
            if (used >= max) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        maxLines = 1,
        // Never wrapped or ellipsised: at a large font scale it may out-measure the 48dp button and take
        // a few dp off the field, which is cheaper than a counter that cannot be read.
        softWrap = false,
        modifier =
            Modifier
                .padding(bottom = 2.dp)
                .testTag(tag)
                .semantics {
                    contentDescription = spoken
                    liveRegion = LiveRegionMode.Polite
                },
    )
}

/**
 * The composer's cap. Refuses, whole, an edit that leaves the draft past [limit] and longer than it was, and tells
 * [onRefused]. A draft already over the cap (shared text, a translation, a budget that shrank under it) stays
 * editable: a deletion or a cursor move gets through, or the only way out would be clearing the field.
 */
private abstract class DraftCap(
    private val limit: Int,
    private val onRefused: () -> Unit,
) : InputTransformation {
    abstract fun measure(text: CharSequence): Int

    override fun TextFieldBuffer.transformInput() {
        val size = measure(asCharSequence())
        if (size > limit && size > measure(originalText)) {
            revertAllChanges()
            onRefused()
        }
    }
}

/** The cap in UTF-16 units, the unit [TextLimits.MESSAGE] is enforced in. */
private class MaxUtf16Units(
    private val maxUnits: Int,
    onRefused: () -> Unit,
) : DraftCap(maxUnits, onRefused) {
    override fun measure(text: CharSequence): Int = text.length

    override fun SemanticsPropertyReceiver.applySemantics() {
        maxTextLength = maxUnits
    }
}

/**
 * A [DraftCap] of [maxBytes] of **UTF-8** — the unit a
 * Meshtastic frame is measured in, where `InputTransformation.maxLength` counts UTF-16 units and would let
 * fifty emoji through a two-hundred-byte line.
 *
 * Rejects the whole edit rather than trimming it, exactly as the built-in length filter does: a paste
 * silently cut to fit is the failure this cap exists to remove, so it must not be reintroduced by the cap
 * itself. Deliberately no `applySemantics`: `maxTextLength` is a count of characters, and announcing a byte
 * budget as one would over-promise on every draft that is not plain ASCII. [PostLengthCounter] is a polite
 * live region instead, which stays true whatever the draft is made of.
 */
private class MaxUtf8Bytes(
    maxBytes: Int,
    onRefused: () -> Unit,
) : DraftCap(maxBytes, onRefused) {
    override fun measure(text: CharSequence): Int = LoraSizeHint.utf8Length(text)
}

/** A `Toast.LENGTH_LONG`: a key held at the cap waits out the toast on screen rather than queueing more behind it. */
private const val CAP_TOAST_GAP_MS = 3_500L

/** What the composer does when its cap refuses an edit: a toast saying what the limit is, at most one per [CAP_TOAST_GAP_MS]. */
@Composable
private fun rememberCapRefusal(maxBytes: Int?): () -> Unit {
    val context = LocalContext.current
    val message =
        if (maxBytes != null) {
            stringResource(R.string.chat_mesh_post_too_long)
        } else {
            pluralStringResource(R.plurals.chat_message_too_long, TextLimits.MESSAGE, TextLimits.MESSAGE)
        }
    return remember(context, message) {
        var shownAt: Long? = null
        val onRefused: () -> Unit = {
            val now = SystemClock.elapsedRealtime()
            if (shownAt.let { it == null || now - it >= CAP_TOAST_GAP_MS }) {
                shownAt = now
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
        onRefused
    }
}

/**
 * The attach-a-file button, inline in the composer field beside the mic (ADR 2026-09.qq2r).
 *
 * A control of its own rather than another gesture: the trailing button already spends its tap on
 * send-or-attach and its long-press on the camera (ADR 029), and a menu hung off that long press hid the
 * whole feature behind a gesture with no visible affordance. Styled exactly like [MicButton] at rest — a
 * transparent disc inset inside a full 48dp touch target — so the two read as a pair belonging to the
 * field rather than as buttons competing with send.
 */
@Composable
private fun AttachFileButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(48.dp)
                .testTag("chat_attach_file")
                .clip(CircleShape)
                // The label rides the icon's contentDescription, not an onClickLabel: with both, TalkBack
                // reads the name and then the same words again as the action.
                .clickable(enabled = enabled, onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.AttachFile,
            contentDescription = stringResource(R.string.chat_attach_file),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
    }
}

/** The microphone gate both calls go through; a refusal says why the press did nothing. */
@Composable
private fun rememberCallMicGate(): MicGate {
    val context = LocalContext.current
    val denied = stringResource(R.string.chat_call_mic_denied)
    return rememberMicGate(onDenied = { Toast.makeText(context, denied, Toast.LENGTH_LONG).show() })
}

/**
 * The top bar's call button (experimental): a live voice call or a mesh call (§3.11). The microphone is asked for on
 * the press that finds it missing and, unlike the voice-note mic, the call starts on the grant: a tap is not timed to a
 * finger, so the call placed then is the one the person asked for.
 */
@Composable
private fun CallButton(
    gate: MicGate,
    icon: ImageVector,
    @StringRes label: Int,
    tag: String,
    onStart: () -> Unit,
) {
    if (!gate.hasMicrophone) return
    IconButton(
        onClick = { gate.runOrRequestThen(onStart) },
        modifier = Modifier.size(48.dp).testTag(tag),
    ) {
        Icon(icon, contentDescription = stringResource(label))
    }
}

/**
 * The record-a-voice-note button: hold to talk, slide up to lock hands-free, slide away to cancel.
 *
 * A press-and-hold gesture is unreachable under TalkBack — an accessibility service consumes the raw touch
 * stream, so the pointer events this relies on never arrive. The button therefore carries a **tap** path as
 * well (`onClick` starts a locked recording, and the recording bar's own stop button ends it), which is what
 * the ATF/a11y suite exercises. That is not a lesser fallback: tap-to-toggle is the better interaction for
 * anyone who can't hold a button steady, and it costs one extra state.
 *
 * Recording only begins once `RECORD_AUDIO` is granted. The permission request is fired on the press that
 * finds it missing, and deliberately does **not** auto-start when the grant lands: the user's finger left
 * the button seconds ago, and recording then would capture the wrong moment. They press again.
 *
 * (The gesture loop is suppressed for multiple jumps deliberately: press, lock, cancel and release are four
 * distinct outcomes of one gesture, and collapsing them into a single exit would make which one actually
 * happened impossible to read.)
 */
@Composable
@Suppress("LoopWithTooManyJumpStatements")
private fun MicButton(
    onStart: (locked: Boolean) -> Unit,
    onLock: () -> Unit,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    // False while a press may still be meant for the screen before the chat ([rememberChatSettled]).
    settled: Boolean,
    modifier: Modifier = Modifier,
    // True from the press until the recording it started ends. It stays composed throughout (that is what keeps
    // the gesture's pointer stream alive), so it fills in to show the press is being held.
    recording: Boolean = false,
) {
    val context = LocalContext.current
    val micDeniedMessage = stringResource(R.string.chat_voice_mic_denied)
    // A refusal Android will still ask about again is a toast; one it won't gets the settings dialog, the
    // same split as the location pin above.
    var micDeniedForGood by remember { mutableStateOf(false) }
    val gate =
        rememberMicGate(
            onDenied = { permanently ->
                if (permanently) {
                    micDeniedForGood = true
                } else {
                    Toast.makeText(context, micDeniedMessage, Toast.LENGTH_LONG).show()
                }
            },
        )
    if (micDeniedForGood) {
        PermissionDeniedDialog(
            icon = Icons.Filled.Mic,
            title = R.string.chat_voice_mic_denied_title,
            body = R.string.chat_voice_mic_denied_settings,
            onDismiss = { micDeniedForGood = false },
        )
    }
    if (!gate.hasMicrophone) return

    val holdLabel = stringResource(R.string.chat_voice_record)
    val tapLabel = stringResource(R.string.chat_voice_record_start)
    // Read in the gesture and never one of its keys: a key that changes cuts a hold short.
    val currentSettled by rememberUpdatedState(settled)
    // Lock and cancel are crossed by sliding, with the finger over the very control that changed — the two
    // moments in the app a user is least able to *see* the state they just entered. `combinedClickable`'s
    // free long-press haptic never applies here: this is a raw pointerInput, not a click.
    val haptics = LocalHapticFeedback.current
    // Cancel is a slide away from the field's end, where the mic sits, and the way the "‹ Slide to cancel"
    // label points (its ‹ is a mirrored glyph): leftward in a left-to-right layout, rightward in a right-to-left one.
    val towardStart = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    Box(
        modifier =
            modifier
                .size(48.dp)
                .testTag("chat_voice_record")
                // The accessible path is a semantics *action*, not a `clickable`. A `clickable` would install
                // a second pointer handler on the same node, and both would fire on one press: the gesture
                // below starts an unlocked recording on DOWN, the click starts a locked one on UP, and the
                // second would run with nothing left to stop it. TalkBack's double-tap invokes this action
                // directly rather than replaying pointer events, so the two paths stay disjoint by
                // construction. It starts a *locked* recording — nobody is holding anything — which the
                // recording bar's own stop button ends.
                .semantics(mergeDescendants = true) {
                    contentDescription = holdLabel
                    role = Role.Button
                    onClick(label = tapLabel) {
                        gate.runOrRequest { onStart(true) }
                        true
                    }
                }.pointerInput(gate, towardStart) {
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // Ask (or refuse) before any recording state exists, so a denied press simply
                            // does nothing rather than leaving a half-armed recorder behind.
                            if (!currentSettled || !gate.runOrRequest { onStart(false) }) {
                                waitForUpOrCancellation()
                                continue
                            }
                            var locked = false
                            var cancelled = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    val dx = change.position.x - down.position.x
                                    val dy = change.position.y - down.position.y
                                    if (!locked && dy < -LOCK_SLOP_PX) {
                                        locked = true
                                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                        onLock()
                                    }
                                    if (!locked && dx * towardStart > CANCEL_SLOP_PX) {
                                        cancelled = true
                                        haptics.performHapticFeedback(HapticFeedbackType.Reject)
                                        onCancel()
                                        break
                                    }
                                    if (!change.pressed) break
                                }
                            } catch (e: CancellationException) {
                                // The button left the screen mid-hold, or its keys changed: no lift will reach it, so the
                                // hold ends here as a lift would rather than record on with nothing left to stop it. A
                                // locked recording keeps its bar's stop button.
                                if (!locked) onStop()
                                throw e
                            }
                            // Three ways out, and only one of them still has a finger on the glass:
                            //  - cancelled: the slide crossed the threshold while still pressed, so the
                            //    release has to be swallowed or it would open the next cycle immediately;
                            //  - unlocked release: the loop broke *because* the finger lifted, so waiting
                            //    for an up here would swallow the NEXT press instead;
                            //  - locked: the finger has lifted too, and the recording deliberately outlives
                            //    it — the recording bar's stop button ends it.
                            if (cancelled) {
                                waitForUpOrCancellation()
                            } else if (!locked) {
                                haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                onStop()
                            }
                        }
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        // The disc is inset inside the touch target rather than filling it: the target stays a full 48dp
        // (it is a gesture surface as much as a button), but a 48dp disc in a 48dp-tall field would meet
        // the field's own rounded edge with no gap and read as a button wedged into it.
        Surface(
            shape = CircleShape,
            // Nothing at rest — inline in the field the mic is *part of* it, and a container of its own
            // would make it a third button competing with send. While recording it fills to solid coral
            // (the tint the user's own bubbles and the send button already use), so the held button reads
            // as active rather than idle.
            color = if (recording) MaterialTheme.colorScheme.primary else Color.Transparent,
            contentColor =
                if (recording) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

/**
 * The banner above the input while it holds a sent message's words for editing (ADR 2026-12.awwd): what is being
 * edited, the words it replaces, and an ✕ that ends the edit and puts the earlier draft back. [ReplyPreview]'s shape.
 */
@Composable
private fun EditPreview(
    editing: EditingMessage,
    onCancel: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("edit_preview")
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary),
        )
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(start = 10.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_edit_banner),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = normalizeSingleLine(editing.original),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onCancel,
            modifier = Modifier.testTag("edit_cancel"),
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.chat_edit_cancel),
            )
        }
    }
}

/**
 * The quoted-reply banner shown above the input while composing a reply (see [MessageInput]): an accent
 * bar, the quoted author (with the viewer-relative "You" swap) and a snippet, plus an ✕ to cancel.
 */
@Composable
private fun ReplyPreview(
    replyTo: ReplyRef,
    myNodeId: String,
    onCancel: () -> Unit,
) {
    val photoLabel = stringResource(R.string.chat_reply_photo)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("reply_preview")
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary),
        )
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(start = 10.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Text(
                text = quoteAuthorLabel(replyTo, myNodeId, stringResource(R.string.chat_self_name)),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val snippet = replyTo.snippet.ifBlank { if (replyTo.hasAttachment) photoLabel else "" }
            if (snippet.isNotEmpty()) {
                Text(
                    text = snippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onCancel,
            modifier = Modifier.testTag("reply_cancel"),
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.chat_reply_cancel),
            )
        }
    }
}

/**
 * One staged picture: its thumbnail, named [description] (which picture of an album it is), a ✕ that removes it, and,
 * where the photo editor takes it, a tap on the thumbnail that opens it there (GitHub #25), marked by a pencil.
 *
 * The ✕'s 48 dp target reaches [STAGED_REMOVE_REACH] past the thumbnail's top and end, so it covers only that corner of
 * the picture. Laid wholly over a 72 dp thumbnail it took about two thirds of it, and with the editor off (release) a tap
 * meant for the picture removed it. The pencil is a mark, not a button: the thumbnail is the edit target, so a screen
 * reader hears one Edit per picture, on the node that says which picture it is. It used to be a second target of its
 * own, both saying only "Edit" (found on the Pixel 9, 2026-12-12).
 */
@Composable
private fun StagedPicture(
    picture: AttachmentStore.Ingested,
    description: String,
    removeLabel: String,
    onRemove: () -> Unit,
    onEdit: (() -> Unit)?,
    removeTag: String,
) {
    Box(Modifier.size(STAGED_THUMB + STAGED_REMOVE_REACH)) {
        val editLabel = stringResource(R.string.edit_action)
        Box(
            modifier =
                Modifier
                    .align(Alignment.BottomStart)
                    .size(STAGED_THUMB)
                    .clip(RoundedCornerShape(12.dp))
                    .then(
                        onEdit?.let {
                            Modifier.clickable(onClickLabel = editLabel, role = Role.Button, onClick = it).testTag("chat_staged_edit")
                        } ?: Modifier,
                    ),
        ) {
            AsyncImage(
                model = BlobImage(picture.hash, picture.mime),
                contentDescription = description,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (onEdit != null) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).testTag("chat_staged_edit_badge"),
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.padding(4.dp).size(14.dp))
                }
            }
        }
        // Its badge sits in the thumbnail's corner, as it always has; the target around it reaches past the corner.
        Box(
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = -STAGED_BADGE_INSET, y = STAGED_BADGE_INSET)
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove, role = Role.Button)
                    .testTag(removeTag),
            contentAlignment = Alignment.Center,
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = removeLabel,
                    modifier = Modifier.padding(4.dp).size(16.dp),
                )
            }
        }
    }
}

/** A staged picture's thumbnail. */
private val STAGED_THUMB = 72.dp

/** How far a staged picture's ✕ target reaches past the thumbnail's top and end ([StagedPicture]). */
private val STAGED_REMOVE_REACH = 12.dp

/** How far the ✕'s badge sits inside the thumbnail's corner. */
private val STAGED_BADGE_INSET = 2.dp

/**
 * Thumbnail of the staged attachment with a button to remove it before sending, plus — when the photo
 * cannot cross the Internet plane — a caption saying so.
 *
 * The caption is informational and never blocks the send. Refusing to send would be the wrong trade: the
 * mesh carries this photo regardless, so the only thing at stake is whether it *also* takes the Internet
 * shortcut. Telling the user before they tap send is simply kinder than telling them after.
 */
@Composable
private fun AttachmentPreview(
    attachment: AttachmentStore.Ingested,
    relay: AttachmentRelay,
    commons: Boolean = false,
    onClear: () -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    val caption =
        when (relay) {
            AttachmentRelay.TooLarge if commons -> R.string.chat_relay_commons_staged_too_large

            AttachmentRelay.Unsupported if commons -> R.string.chat_relay_commons_staged_unsupported

            AttachmentRelay.Locked if commons -> R.string.chat_relay_commons_staged_locked

            // The cause alone, as the marker's dialog titles it: the file still goes by radio, or a direct link.
            AttachmentRelay.TooLarge -> R.string.chat_relay_too_large_title

            AttachmentRelay.Unsupported -> R.string.chat_relay_unsupported_title

            AttachmentRelay.Locked -> R.string.chat_relay_locked_title

            else -> null
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (attachment.video == null && attachment.name == null && attachment.link == null) {
            StagedPicture(
                picture = attachment,
                description = stringResource(R.string.chat_attachment_preview_desc),
                removeLabel = stringResource(R.string.chat_remove_attachment),
                onRemove = onClear,
                onEdit = onEdit,
                removeTag = "chat_staged_remove",
            )
        } else {
            Box {
                // A named attachment is a file, and there is nothing to thumbnail: handing its bytes to the
                // image loader drew a blank 72dp square with only the ✕ on it, which read as a broken attachment
                // rather than a staged one. It gets the same icon/name/size tile the sent bubble will draw.
                if (attachment.video != null) {
                    StagedVideoTile(video = attachment.video)
                } else if (attachment.name != null) {
                    StagedFileTile(attachment)
                } else {
                    // A link-preview card: the title and host the bubble will draw, beside the same ✕.
                    StagedLinkTile(card = checkNotNull(attachment.link), hash = attachment.hash)
                }
                // 48dp touch target (a11y) with the small visible badge kept flush in the corner.
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onClear, role = Role.Button),
                    contentAlignment = Alignment.TopEnd,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.padding(2.dp),
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.chat_remove_attachment),
                            modifier = Modifier.padding(4.dp).size(16.dp),
                        )
                    }
                }
            }
        }
        if (caption != null) {
            Text(
                text = stringResource(caption),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("chat_relay_staged_caption"),
            )
        }
    }
}

/**
 * The pictures staged as one album (ADR 2026-12.tpnz), in the order they will go: a row of thumbnails, each with its own
 * ✕, and a "+" that picks more while the album holds fewer than [Album.MAX_PICK]. Scrolls sideways when they do not fit.
 */
@Composable
private fun StagedAlbumStrip(
    album: List<AttachmentStore.Ingested>,
    onRemove: (hash: String) -> Unit,
    onAdd: () -> Unit,
    canEdit: (AttachmentStore.Ingested) -> Boolean = { false },
    onEdit: (hash: String) -> Unit = {},
) {
    // No gap between the cells: each ✕'s reach past its thumbnail is the gap.
    LazyRow(modifier = Modifier.testTag("chat_staged_album")) {
        itemsIndexed(album, key = { _, picture -> picture.hash }) { index, picture ->
            // Which picture of the album each is, so the ✕ and the edit say which one they act on.
            StagedPicture(
                picture = picture,
                description = stringResource(R.string.chat_album_photo_position, index + 1, album.size),
                removeLabel = stringResource(R.string.chat_album_remove_photo_at, index + 1, album.size),
                onRemove = { onRemove(picture.hash) },
                onEdit = picture.takeIf(canEdit)?.let { { onEdit(it.hash) } },
                removeTag = "chat_staged_album_remove",
            )
        }
        if (album.size < Album.MAX_PICK) {
            item(key = "add") {
                Box(
                    modifier =
                        Modifier
                            // Level with the thumbnails, under their ✕s' reach.
                            .padding(top = STAGED_REMOVE_REACH)
                            .size(STAGED_THUMB)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(onClick = onAdd, role = Role.Button)
                            .testTag("chat_staged_album_add"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.chat_album_add_photos),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * The staged tile for a file: the icon, name and size the bubble will show once it is sent, so what is on
 * screen before the send matches what lands after it. Sized to leave the clear badge its corner.
 */
@Composable
private fun StagedFileTile(attachment: AttachmentStore.Ingested) {
    val context = LocalContext.current
    val size = Formatter.formatShortFileSize(context, attachment.sizeBytes.toLong())
    val name = attachment.name.orEmpty().ifBlank { stringResource(R.string.chat_file_unnamed) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .heightIn(min = 72.dp)
                .widthIn(max = 260.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                // The trailing inset is the clear badge's: it floats in this tile's top-right corner, and
                // without the room it would sit on top of a long filename.
                .padding(start = 12.dp, end = 44.dp, top = 12.dp, bottom = 12.dp)
                .clearAndSetSemantics { contentDescription = "$name, $size" },
    ) {
        Icon(
            fileIconFor(attachment.mime, attachment.name),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(modifier = Modifier.padding(start = 10.dp)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = size,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// Previews exercise the text/no-attachment branches; attachment-bearing rows render only a loading
// placeholder in a preview (Coil/BlobImage has no DB-backed bytes), so sample rows leave attachments null —
// all but the arriving photo's, whose placeholder is the point.
@Preview(showBackground = true)
@Composable
fun MessageBubbleTheirsPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m1",
                    body = "Hey! Are you coming to the trailhead at 8?",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 5 * 60_000L,
                    received = false,
                    reactions = listOf(ReactionSummary("👍", 2, false), ReactionSummary("❤️", 1, true)),
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

// A translated message (ADR 2026-10.t2h6): the translation in the original's place, and the toggle back.
@Preview(showBackground = true)
@Composable
fun MessageBubbleTranslatedPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-es",
                    body = "¿Vienes al parque más tarde? Estamos junto al árbol grande.",
                    mine = false,
                    senderName = "Lucía",
                    senderNodeId = "node-lucia",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 3 * 60_000L,
                    received = false,
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
            translation =
                TranslationShown.Text(
                    "Are you coming to the park later? We're by the big tree.",
                    TranslateLang("es"),
                    TranslateLang.EN,
                    hidden = false,
                ),
        )
    }

// A translation Content filtering hides: collapsed in the original's place until the reader taps it.
@Preview(showBackground = true)
@Composable
fun MessageBubbleTranslationHiddenPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-es-hidden",
                    body = "Mensaje de ejemplo",
                    mine = false,
                    senderName = "Lucía",
                    senderNodeId = "node-lucia",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 3 * 60_000L,
                    received = false,
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
            translation = TranslationShown.Text("hidden", TranslateLang("es"), TranslateLang.EN, hidden = true),
        )
    }

@Preview(showBackground = true)
@Composable
fun MessageBubbleMinePreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m2",
                    body = "On my way — see you in 10 minutes.",
                    mine = true,
                    senderName = "You",
                    senderNodeId = "node-self",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/**
 * Our own message, edited and its edit not yet confirmed (ADR 2026-12.awwd): "Edited", the time and one tick share the
 * footer, which the large-font render checks for room.
 */
@Preview(showBackground = true)
@Composable
fun MessageBubbleMineEditedPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m2",
                    body = "On my way, see you at the north gate in ten minutes.",
                    mine = true,
                    senderName = "You",
                    senderNodeId = "node-self",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = false,
                    editedAt = PREVIEW_NOW - 60_000L,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A sent file no relay takes from this phone (C-7.6-24): the "Not on relays" marker above the tick. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleNotRelayedLockedPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m3",
                    body = "The map for Saturday",
                    mine = true,
                    senderName = "You",
                    senderNodeId = "node-self",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 60_000L,
                    received = false,
                    attachmentRelay = AttachmentRelay.Locked,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** An incoming message that came in off a relay: same globe, no tick — delivery isn't ours to report. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleTheirsViaInternetPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m4",
                    body = "Made it to the cabin. No bars up here, so this took the long way round.",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 5 * 60_000L,
                    received = false,
                    deliveredVia = DeliveryPlane.Internet,
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** The same delivered send, acked from out of radio range — the globe says it crossed the Internet. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleMineViaInternetPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m3",
                    body = "Landed. Signal here is terrible, but this got through.",
                    mine = true,
                    senderName = "You",
                    senderNodeId = "node-self",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = true,
                    deliveredVia = DeliveryPlane.Internet,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** The same send once read (ADR 2026-11.z6jw): the ✓✓ knocked out of a disc in the primary colour, behind the globe. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleMineReadPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m3r",
                    body = "Landed. Signal here is terrible, but this got through.",
                    mine = true,
                    senderName = "You",
                    senderNodeId = "node-self",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = true,
                    deliveredVia = DeliveryPlane.Internet,
                    read = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/**
 * A DM that rode LoRa: their board acked it, their phone has not — the LoRa mark ahead of one check, until the ✓✓
 * (ADR 040's 2026-10-31 amendment).
 */
@Preview(showBackground = true)
@Composable
fun MessageBubbleMineLoraReachedPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m5",
                    body = "At the ridge hut. Meet you at the lake at 3?",
                    mine = true,
                    senderName = "You",
                    senderNodeId = "node-self",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 60_000L,
                    received = false,
                    radioReached = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun MessageBubbleWithMentionPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m3",
                    body = "Thanks @Grace! See you both there.",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 60 * 60_000L,
                    received = false,
                    mentions = listOf(Mention(nodeId = "node-grace", name = "Grace")),
                    styledMentions = listOf(Mention(nodeId = "node-grace", name = "Grace")),
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/**
 * A MeshCore quoted reply (ADR 2026-11.gsqu's 2026-12-05 amendment) whose quote names no post this phone holds: the
 * sender's words under their claimed, marked name, unverified, and only the reply's own words in the bubble.
 */
@Preview(showBackground = true)
@Composable
fun MessageBubbleMeshcoreQuotePreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "mc1",
                    body = "Nice! Save me a spot.",
                    mine = false,
                    senderName = "Bob",
                    senderNodeId = "node-me",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 5 * 60_000L,
                    received = false,
                    origin =
                        MeshOrigin(
                            nodeLabel = "Bob",
                            name = "Bob",
                            peerId = null,
                            hops = null,
                            snrDeci = null,
                            viaMqtt = false,
                            meshcore = true,
                        ),
                    quote =
                        QuoteView(
                            messageId = "",
                            author = stringResource(R.string.chat_meshcore_name_claimed, "Alice"),
                            snippet = "Heading to…",
                            hasAttachment = false,
                            state = QuoteState.Unverified,
                        ),
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A photo with nothing beside it (ADR 2026-12.k5bq): the picture is the bubble, the time and read ticks on it. */
@Preview(showBackground = true)
@Composable
fun MessageBubblePhotoPreview() =
    PreviewMedia {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-photo",
                    body = "",
                    mine = true,
                    senderName = "Me",
                    senderNodeId = "node-me",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 3 * 60_000L,
                    received = true,
                    read = true,
                    attachmentHash = "preview-photo",
                    attachmentMime = "image/jpeg",
                    attachmentReady = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            imageRatios = hashMapOf("preview-photo" to 4f / 3f),
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A tall photo with a caption: drawn whole, flush at the top, the caption wrapping to its width. */
@Preview(showBackground = true)
@Composable
fun MessageBubblePhotoCaptionPreview() =
    PreviewMedia {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-photo-caption",
                    body = "The ridge at sunrise, before the cloud came in over the far valley",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 5 * 60_000L,
                    received = true,
                    attachmentHash = "preview-photo@300x400",
                    attachmentMime = "image/jpeg",
                    attachmentReady = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            imageRatios = hashMapOf("preview-photo@300x400" to 3f / 4f),
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A phone screenshot shared with a tracking link for its caption: the link is shortened to a few lines ([shortenLinks]). */
@Preview(showBackground = true)
@Composable
fun MessageBubblePhotoLongLinkPreview() =
    PreviewMedia {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-photo-long-link",
                    body =
                        "https://www.example.org/maps/@/data=!4m2!21m1!1s%2Fg%2F11_2rf_519?devloc=0&hl=en-US&ram_mb=7573" +
                            "&aos=24&ampcct=8154&cs=0&agsai=qMVWYAtbV6I&padt=117&gs_lp=Eg1nc2EtZ29vZ2xlYXBwGgIYACIkIyMjIyMjIyMj",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 5 * 60_000L,
                    received = true,
                    attachmentHash = "preview-shot@216x485",
                    attachmentMime = "image/png",
                    attachmentReady = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            imageRatios = hashMapOf("preview-shot@216x485" to 216f / 485f),
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A phone screenshot with a long caption: the bubble keeps its full width for the words, the picture whole over a blur. */
@Preview(showBackground = true)
@Composable
fun MessageBubblePhotoLongCaptionPreview() =
    PreviewMedia {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-photo-long-caption",
                    body =
                        "This is the trail I was telling you about. We leave from the north lot at seven, so the ridge is " +
                            "still in the shade when we climb it, and we can be back down before the wind picks up.",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 5 * 60_000L,
                    received = true,
                    attachmentHash = "preview-shot@216x485",
                    attachmentMime = "image/png",
                    attachmentReady = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            imageRatios = hashMapOf("preview-shot@216x485" to 216f / 485f),
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A portrait phone screenshot with nothing beside it: drawn whole in a narrower bubble, its top and bottom bars kept. */
@Preview(showBackground = true)
@Composable
fun MessageBubblePhotoScreenshotPreview() =
    PreviewMedia {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-photo-screenshot",
                    body = "",
                    mine = true,
                    senderName = "Me",
                    senderNodeId = "node-me",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = true,
                    attachmentHash = "preview-shot@216x485",
                    attachmentMime = "image/png",
                    attachmentReady = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            imageRatios = hashMapOf("preview-shot@216x485" to 216f / 485f),
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A group photo replying to a message: the name and quote keep their padded header, the picture runs side to side. */
@Preview(showBackground = true)
@Composable
fun MessageBubblePhotoGroupPreview() =
    PreviewMedia {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-photo-group",
                    body = "",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 8 * 60_000L,
                    received = true,
                    attachmentHash = "preview-photo",
                    attachmentMime = "image/jpeg",
                    attachmentReady = true,
                    quote =
                        QuoteView(
                            messageId = "m-q",
                            author = "Grace",
                            snippet = "Anyone at the summit yet?",
                            hasAttachment = false,
                            state = QuoteState.Verified,
                        ),
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            imageRatios = hashMapOf("preview-photo" to 4f / 3f),
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A short video with nothing beside it: the poster is the bubble, its duration at one corner and the time at the other. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleVideoPreview() =
    PreviewMedia {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-video",
                    body = "",
                    mine = true,
                    senderName = "Me",
                    senderNodeId = "node-me",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 4 * 60_000L,
                    received = true,
                    attachmentHash = "preview-video",
                    attachmentMime = "video/mp4",
                    attachmentReady = true,
                    videoDurationMs = 42_000L,
                    videoWidth = 1280,
                    videoHeight = 720,
                    videoPoster = "AAAA",
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A link with its card: the card's picture flush across the top, its words on a band, the message under it. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleLinkCardPreview() =
    PreviewMedia {
        MessageBubble(
            row =
                ChatRow(
                    id = "m-link-card",
                    body = "Worth a read: https://example.com/articles/mesh",
                    mine = true,
                    senderName = "Me",
                    senderNodeId = "node-me",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 6 * 60_000L,
                    received = true,
                    attachmentHash = "preview-card",
                    attachmentMime = LinkPreviewBlob.MIME,
                    attachmentReady = true,
                    linkCard =
                        LinkCard(
                            url = "https://example.com/articles/mesh",
                            host = "example.com",
                            title = "Mesh networking in the field",
                            description = "How a few phones with no signal still find each other, and what that costs in batteries.",
                            hasImage = true,
                        ),
                ),
            now = PREVIEW_NOW,
            showSenderName = false,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

/** A photo whose bytes are streaming in over a nearby link: the ring and how much has crossed (#115). */
@Preview(showBackground = true)
@Composable
fun MessageBubblePhotoArrivingPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m5",
                    body = "From the summit",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = false,
                    attachmentHash = "preview",
                    attachmentMime = "image/jpeg",
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
            arrival = ArrivingFile("preview", bytes = 84_000, total = 204_028),
        )
    }

/**
 * A photo on its way that carried its ThumbHash (ADR 2026-11.sv25): the blur at the photo's shape, the ring over it. The
 * thumb is the demo summit photo's.
 */
@Preview(showBackground = true)
@Composable
fun MessageBubblePhotoArrivingThumbPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m5",
                    body = "From the summit",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = false,
                    attachmentHash = "preview",
                    attachmentMime = "image/jpeg",
                    thumb = PREVIEW_PHOTO_THUMB,
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
            arrival = ArrivingFile("preview", bytes = 84_000, total = 204_028),
        )
    }

/** A sticker on its way: its thumb keeps the transparency, so the bubble shows through around the blur. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleStickerArrivingThumbPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m6",
                    body = "",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = false,
                    attachmentHash = "h-sticker",
                    attachmentMime = "image/webp",
                    thumb = PREVIEW_STICKER_THUMB,
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

// ThumbHashes for the previews above, computed by the reference encoder: the demo summit photo at 100 x 67, and a
// pizza-slice sticker at 100 x 100 with transparency.
private val PREVIEW_PHOTO_THUMB = previewThumb("90d7151d866778787f87878a787888778770730837")

private val PREVIEW_STICKER_THUMB = previewThumb("e8ab820d023750ce9538d94969af7b7c0908044b9976637976")

@Suppress("MagicNumber") // hex digits
private fun previewThumb(hex: String): Thumb = Thumb(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())

/** A large voice note only Bluetooth could bring, waiting for the user's tap (ADR 2026-10.js2p). */
@Preview(showBackground = true)
@Composable
fun MessageBubbleVoiceTapToDownloadPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m6",
                    body = "",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = false,
                    attachmentHash = "preview",
                    attachmentMime = VoiceAudio.MIME,
                    attachmentSize = 2_400_000,
                    attachmentAwaitsTap = true,
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun MessageBubbleEmojiPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m4",
                    body = "😀",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 3 * 60_000L,
                    received = false,
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

// A sticker without its bubble (ADR 2026-11.rk6d): a preview has no blob bytes, so the square is empty, and the preview
// shows the frame around it — the name above, the time's pill below and the reaction tucked under.
@Preview(showBackground = true)
@Composable
fun MessageBubbleStickerPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m5",
                    body = "",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = false,
                    attachmentHash = "h-sticker",
                    attachmentMime = "image/webp",
                    attachmentReady = true,
                    attachmentSticker = true,
                    stickerPlainHash = "h-sticker",
                    reactions = listOf(ReactionSummary("😂", 2, mine = false)),
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun ReactionRowPreview() =
    KnitPreview {
        ReactionRow(
            reactions =
                listOf(
                    ReactionSummary("👍", 3, true),
                    ReactionSummary("❤️", 1, false),
                    ReactionSummary("😂", 5, false),
                ),
            onToggle = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun ReactionPickerPreview() =
    KnitPreview {
        ReactionPicker(
            anchor = null,
            bubble = null,
            quickReactions = RecentReactions.DEFAULTS,
            onPick = {},
            onMore = {},
            onReply = {},
            onCopy = {},
            onDetails = {},
            onDelete = {},
            onBlock = {},
            onDismiss = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun MessageInputPreview() =
    KnitPreview {
        MessageInput(
            settled = true,
            state = rememberTextFieldState("See you at 8"),
            pendingAttachment = null,
            candidates = emptyList(),
            onMentionAdded = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onSend = {},
        )
    }

/** A file staged while no relay takes this phone's uploads (C-7.6-24): the composer's caption naming why. */
@Preview(showBackground = true)
@Composable
fun MessageInputStagedLockedPreview() =
    KnitPreview {
        MessageInput(
            settled = true,
            state = rememberTextFieldState("The map for Saturday"),
            pendingAttachment =
                AttachmentStore.Ingested(hash = "h-map", mime = "application/pdf", name = "trail-map.pdf", sizeBytes = 2_400_000),
            stagedAttachmentRelay = AttachmentRelay.Locked,
            candidates = emptyList(),
            onMentionAdded = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onSend = {},
        )
    }

/**
 * One photo staged on its own, too large for the relays: its ✕ reaching past the thumbnail's corner, and the line under it
 * saying the photo still goes by radio.
 */
@Preview(showBackground = true)
@Composable
fun MessageInputStagedPhotoPreview() =
    PreviewMedia {
        MessageInput(
            settled = true,
            state = rememberTextFieldState("From the summit"),
            pendingAttachment = AttachmentStore.Ingested(hash = "preview-staged-photo", mime = "image/jpeg"),
            stagedAttachmentRelay = AttachmentRelay.TooLarge,
            candidates = emptyList(),
            onMentionAdded = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onSend = {},
        )
    }

/**
 * Ten photos staged as one album (ADR 2026-12.tpnz), the most one send takes, so no "+": the strip scrolls sideways, each
 * ✕ reaching past its thumbnail's corner.
 */
@Preview(showBackground = true)
@Composable
fun MessageInputAlbumPreview() =
    PreviewMedia {
        MessageInput(
            settled = true,
            state = rememberTextFieldState("The ridge, the hut and the long way down"),
            pendingAttachment = null,
            pendingAlbum = List(Album.MAX_PICK) { AttachmentStore.Ingested(hash = "preview-staged-$it", mime = "image/jpeg") },
            candidates = emptyList(),
            onMentionAdded = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onSend = {},
        )
    }

/** Three photos staged as one album with the photo editor on (GitHub #25): each marked with its pencil, and "+" for more. */
@Preview(showBackground = true)
@Composable
fun MessageInputAlbumEditablePreview() =
    PreviewMedia {
        MessageInput(
            settled = true,
            state = rememberTextFieldState(""),
            pendingAttachment = null,
            pendingAlbum = List(3) { AttachmentStore.Ingested(hash = "preview-staged-$it", mime = "image/jpeg") },
            canEditStaged = { true },
            candidates = emptyList(),
            onMentionAdded = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onSend = {},
        )
    }

@Preview(showBackground = true)
@Composable
fun EmptyStatePreview() =
    KnitPreview {
        EmptyState()
    }

// The cold-open placeholder, in its room form (avatars) — a DM's drops the leading circle.
@Preview(showBackground = true, heightDp = 420)
@Composable
fun ChatSkeletonPreview() =
    KnitPreview {
        ChatSkeleton(withAvatars = true, modifier = Modifier.fillMaxSize())
    }

@Preview(showBackground = true)
@Composable
fun LoraNoticePreview() =
    KnitPreview {
        Column {
            LoraNotice(reach = LoraReach.LoraOnly, onClick = {})
            LoraNotice(reach = LoraReach.LoraOnlyDmsOff, onClick = {})
            LoraNotice(reach = LoraReach.LoraOnlySaturated, onClick = {})
            LoraNotice(reach = LoraReach.RoomSaturated, onClick = {})
            LoraNotice(reach = LoraReach.RoomBandBusy, onClick = {})
            LoraNotice(reach = LoraReach.GroupUnsupported, onClick = {})
        }
    }

@Preview(showBackground = true)
@Composable
fun SystemNoticePreview() =
    KnitPreview {
        Column {
            SystemNotice(text = "Ada left the chat")
            SystemNotice(text = "Ada is now Ada Lovelace")
            SystemNotice(text = "Ada Lovelace changed their photo")
            SystemNotice(text = "Ada renamed the group to Analytical Engine")
            SystemNotice(text = "Ada changed the group photo")
            SystemNotice(text = "You created this group")
        }
    }

@Preview(showBackground = true)
@Composable
fun MessageBubbleLinkPreview() =
    KnitPreview {
        MessageBubble(
            row =
                ChatRow(
                    id = "m5",
                    body = "Map here: https://osm.org/go/xyz — see you!",
                    mine = false,
                    senderName = "Ada Lovelace",
                    senderNodeId = "node-ada",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 10 * 60_000L,
                    received = false,
                ),
            now = PREVIEW_NOW,
            showSenderName = true,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }

// The four styles (ADR 2026-10.p95v), on both bubble fills: monospace on its wash, and a link half struck keeping its
// underline under the line through.
@Preview(showBackground = true)
@Composable
fun MessageBubbleFormattingPreview() =
    KnitPreview {
        val theirs = "Bring the charger, not the cable. The gate code is 4821.\nOld plan: https://osm.org/go/xyz"
        val mine = "On my way, running late"
        Column {
            MessageBubble(
                row =
                    ChatRow(
                        id = "f1",
                        body = theirs,
                        mine = false,
                        senderName = "Ada Lovelace",
                        senderNodeId = "node-ada",
                        avatarHash = null,
                        sentAt = PREVIEW_NOW - 12 * 60_000L,
                        received = false,
                        styles =
                            listOf(
                                previewSpan(theirs, "charger", BodyStyle.BOLD),
                                previewSpan(theirs, "not", BodyStyle.ITALIC),
                                previewSpan(theirs, "4821", BodyStyle.MONOSPACE),
                                previewSpan(theirs, "Old plan: https://osm.org", BodyStyle.STRIKETHROUGH),
                            ),
                    ),
                now = PREVIEW_NOW,
                showSenderName = true,
                onImageClick = {},
                onOpenProfile = {},
                onReact = { _, _ -> },
                onDelete = {},
                onBlock = {},
                onCopy = {},
            )
            MessageBubble(
                row =
                    ChatRow(
                        id = "f2",
                        body = mine,
                        mine = true,
                        senderName = "You",
                        senderNodeId = "me",
                        avatarHash = null,
                        sentAt = PREVIEW_NOW - 10 * 60_000L,
                        received = true,
                        styles =
                            listOf(
                                previewSpan(mine, "running late", BodyStyle.BOLD),
                                previewSpan(mine, "running late", BodyStyle.ITALIC),
                            ),
                    ),
                now = PREVIEW_NOW,
                showSenderName = false,
                onImageClick = {},
                onOpenProfile = {},
                onReact = { _, _ -> },
                onDelete = {},
                onBlock = {},
                onCopy = {},
            )
        }
    }

private fun previewSpan(
    body: String,
    words: String,
    style: BodyStyle,
): StyleSpan = body.indexOf(words).let { StyleSpan(it, it + words.length, style) }

// The image itself stays blank (Coil/BlobImage has no DB-backed bytes in a preview); this shows the
// black scrim + sender/time/overflow top bar.
@Preview(showBackground = true)
@Composable
fun ChatFullscreenImageViewerPreview() =
    KnitPreview {
        FullscreenImageViewer(
            fullscreen =
                FullscreenImage(
                    image = BlobImage(hash = "preview-hash"),
                    mine = false,
                    senderName = "Ada Lovelace",
                    sentAt = PREVIEW_NOW - 5 * 60_000L,
                ),
            now = PREVIEW_NOW,
            onDismiss = {},
            onSave = {},
        )
    }

// Shared fixture rows for the full-screen previews: a received message, our own delivered reply, and a
// received reply-with-reactions quoting the first.
private fun previewDmRows(): List<ChatRow> =
    listOf(
        ChatRow(
            id = "m1",
            body = "Hey! Are you coming to the trailhead at 8?",
            mine = false,
            senderName = "Ada Lovelace",
            senderNodeId = "node-ada",
            avatarHash = null,
            sentAt = PREVIEW_NOW - 15 * 60_000L,
            received = false,
        ),
        ChatRow(
            id = "m2",
            body = "On my way — see you in 10 minutes.",
            mine = true,
            senderName = "You",
            senderNodeId = "node-self",
            avatarHash = null,
            sentAt = PREVIEW_NOW - 12 * 60_000L,
            received = true,
        ),
        ChatRow(
            id = "m3",
            body = "Great, bringing the map 🗺️",
            mine = false,
            senderName = "Ada Lovelace",
            senderNodeId = "node-ada",
            avatarHash = null,
            sentAt = PREVIEW_NOW - 5 * 60_000L,
            received = false,
            reactions = listOf(ReactionSummary("👍", 1, true)),
            quote =
                QuoteView(
                    messageId = "m2",
                    author = "You",
                    snippet = "On my way — see you in 10 minutes.",
                    hasAttachment = false,
                    state = QuoteState.Verified,
                ),
        ),
    )

// The date headers the thread draws above each day's first message, one of each kind: today, yesterday, a weekday,
// earlier this year, and a year ago.
@Preview(showBackground = true)
@Composable
fun ChatDaySeparatorsPreview() =
    KnitPreview {
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(PREVIEW_NOW).atZone(zone).toLocalDate()
        Column {
            listOf(0L, 1L, 3L, 40L, 400L).forEach { daysAgo ->
                DaySeparatorRow(label = dayLabel(today.minusDays(daysAgo), today, zone))
            }
        }
    }

@Preview(showBackground = true)
@Composable
fun ChatScreenDmPreview() =
    KnitPreview {
        ChatScreenContent(
            chatSettled = true,
            conversationId = "node-ada",
            state =
                ChatUiState(
                    rows = previewDmRows(),
                    myNodeId = "node-self",
                    isRoom = false,
                    title = "Ada Lovelace",
                    avatarHash = null,
                    verified = true,
                ),
            inputState = rememberTextFieldState(),
            pendingAttachment = null,
            replyingTo = null,
            now = PREVIEW_NOW,
            onBack = {},
            onOpenProfile = {},
            onOpenGroupDetails = {},
            onSend = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onTyping = {},
            onMentionAdded = {},
            onStartReply = {},
            onCancelReply = {},
            onReact = { _, _ -> },
            onDeleteMessage = {},
            onBlock = {},
            onUnblock = {},
            onCopy = {},
            onSaveAttachment = { _, _, _ -> },
        )
    }

@Preview(showBackground = true)
@Composable
fun ChatScreenGroupTypingPreview() =
    KnitPreview {
        ChatScreenContent(
            chatSettled = true,
            conversationId = "g-hiking",
            state =
                ChatUiState(
                    // Ada's key was verified out of band, so her bubble wears the shield a group carries
                    // per author (the header names the group, not the person).
                    rows = previewDmRows().take(2).map { row -> row.copy(senderVerified = !row.mine) },
                    myNodeId = "node-self",
                    isRoom = false,
                    isGroup = true,
                    memberCount = 3,
                    title = "Hiking Crew",
                    avatarHash = null,
                    typingPeers = listOf(TypingPeer(nodeId = "node-grace", name = "Grace Hopper", avatarHash = null)),
                ),
            inputState = rememberTextFieldState(),
            pendingAttachment = null,
            replyingTo = null,
            now = PREVIEW_NOW,
            onBack = {},
            onOpenProfile = {},
            onOpenGroupDetails = {},
            onSend = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onTyping = {},
            onMentionAdded = {},
            onStartReply = {},
            onCancelReply = {},
            onReact = { _, _ -> },
            onDeleteMessage = {},
            onBlock = {},
            onUnblock = {},
            onCopy = {},
            onSaveAttachment = { _, _, _ -> },
        )
    }

// The Nearby room with nobody around: EmptyState body + degraded connection header.
@Preview(showBackground = true)
@Composable
fun ChatScreenRoomEmptyPreview() =
    KnitPreview {
        ChatScreenContent(
            chatSettled = true,
            conversationId = "nearby",
            state =
                ChatUiState(
                    rows = emptyList(),
                    myNodeId = "node-self",
                    isRoom = true,
                    neighborCount = 0,
                    transportHealth = TransportHealth.Degraded,
                ),
            inputState = rememberTextFieldState(),
            pendingAttachment = null,
            replyingTo = null,
            now = PREVIEW_NOW,
            onBack = {},
            onOpenProfile = {},
            onOpenGroupDetails = {},
            onSend = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onTyping = {},
            onMentionAdded = {},
            onStartReply = {},
            onCancelReply = {},
            onReact = { _, _ -> },
            onDeleteMessage = {},
            onBlock = {},
            onUnblock = {},
            onCopy = {},
            onSaveAttachment = { _, _, _ -> },
        )
    }

// The composer at its tallest with the keyboard up, for the layout audit (`WORST_CASE`): a group's mention suggestions
// open with `@everyone`, a reply and a link preview loading, over the room a keyboard takes from a phone, drawn as a band
// under it (a preview has no keyboard; the composer's `imePadding` would take that room on a phone).
@Preview(showBackground = true)
@Composable
fun ChatScreenComposerCrowdedPreview() =
    KnitPreview {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                ChatScreenContent(
                    chatSettled = true,
                    conversationId = "g-hiking",
                    state =
                        ChatUiState(
                            rows = previewDmRows().take(2),
                            myNodeId = "node-self",
                            isRoom = false,
                            isGroup = true,
                            memberCount = 7,
                            title = "Hiking Crew",
                            avatarHash = null,
                            mentionCandidates =
                                listOf("Ada Lovelace", "Alan Turing", "Annie Easley", "Ada Yonath", "Alice Ball", "Anita Borg")
                                    .mapIndexed { i, name -> MentionCandidate(nodeId = "node-$i", displayName = name, avatarHash = null) },
                            everyoneMentions = List(6) { i -> Mention(nodeId = "node-$i", name = "member $i") },
                        ),
                    inputState = rememberTextFieldState("Who's bringing the map? @"),
                    pendingAttachment = null,
                    replyingTo =
                        ReplyRef(
                            messageId = "m3",
                            authorId = "node-ada",
                            author = "Ada Lovelace",
                            snippet = "Great, bringing the map 🗺️ and the spare headlamp, see you at the north gate",
                        ),
                    linkPreviewLoading = true,
                    now = PREVIEW_NOW,
                    onBack = {},
                    onOpenProfile = {},
                    onOpenGroupDetails = {},
                    onSend = {},
                    onAttachClick = {},
                    onClearAttachment = {},
                    onReceiveImage = {},
                    onTyping = {},
                    onMentionAdded = {},
                    onStartReply = {},
                    onCancelReply = {},
                    onReact = { _, _ -> },
                    onDeleteMessage = {},
                    onBlock = {},
                    onUnblock = {},
                    onCopy = {},
                    onSaveAttachment = { _, _, _ -> },
                )
            }
            Box(Modifier.fillMaxWidth().height(PREVIEW_KEYBOARD).background(MaterialTheme.colorScheme.surfaceContainerHighest))
        }
    }

// An edit of a long message with the keyboard up, for the layout audit (`WORST_CASE`): the edit's banner over the words
// being edited, which fill the field to its line cap, over the room a keyboard takes; Save keeps its place beside them.
@Preview(showBackground = true)
@Composable
fun ChatScreenComposerEditingPreview() =
    KnitPreview {
        val words =
            "Change of plan: we meet at the north gate at half past seven, not eight, because the ranger closes the " +
                "car park early on Sundays. Bring the spare headlamp, the map and something warm for the summit."
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                ChatScreenContent(
                    chatSettled = true,
                    conversationId = "g-hiking",
                    state =
                        ChatUiState(
                            rows = previewDmRows().take(2),
                            myNodeId = "node-self",
                            isRoom = false,
                            isGroup = true,
                            memberCount = 7,
                            title = "Hiking Crew",
                            avatarHash = null,
                        ),
                    inputState = rememberTextFieldState(words.replace("half past seven", "seven sharp")),
                    pendingAttachment = null,
                    replyingTo = null,
                    editing =
                        EditingMessage(
                            messageId = "m3",
                            original = words,
                            stashText = "",
                            stashSpans = emptyList(),
                            stashMentions = emptyList(),
                            stashReply = null,
                        ),
                    now = PREVIEW_NOW,
                    onBack = {},
                    onOpenProfile = {},
                    onOpenGroupDetails = {},
                    onSend = {},
                    onAttachClick = {},
                    onClearAttachment = {},
                    onReceiveImage = {},
                    onTyping = {},
                    onMentionAdded = {},
                    onStartReply = {},
                    onCancelReply = {},
                    onReact = { _, _ -> },
                    onDeleteMessage = {},
                    onBlock = {},
                    onUnblock = {},
                    onCopy = {},
                    onSaveAttachment = { _, _, _ -> },
                )
            }
            Box(Modifier.fillMaxWidth().height(PREVIEW_KEYBOARD).background(MaterialTheme.colorScheme.surfaceContainerHighest))
        }
    }

/**
 * Holds the composer short of the top bar ([topBar] tall). The Scaffold hands its bottom bar the whole screen's height,
 * so with the keyboard up a crowded composer would take all of it and draw over the chat's header; held under it, the
 * composer's rows above the field give way and scroll instead (MessageInput).
 */
private fun Modifier.belowTopBar(topBar: Dp): Modifier =
    layout { measurable, constraints ->
        val cap =
            if (constraints.hasBoundedHeight) {
                (constraints.maxHeight - topBar.roundToPx()).coerceAtLeast(constraints.minHeight)
            } else {
                constraints.maxHeight
            }
        val placeable = measurable.measure(constraints.copy(maxHeight = cap))
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

// About the height a phone's keyboard takes, with its suggestion strip.
private val PREVIEW_KEYBOARD = 280.dp

// A reply draft in flight: the quoted message banner above a prefilled input.
@Preview(showBackground = true)
@Composable
fun ChatScreenReplyDraftPreview() =
    KnitPreview {
        ChatScreenContent(
            chatSettled = true,
            conversationId = "node-ada",
            state =
                ChatUiState(
                    rows = previewDmRows(),
                    myNodeId = "node-self",
                    isRoom = false,
                    title = "Ada Lovelace",
                    avatarHash = null,
                ),
            inputState = rememberTextFieldState("Sounds good"),
            pendingAttachment = null,
            replyingTo =
                ReplyRef(
                    messageId = "m3",
                    authorId = "node-ada",
                    author = "Ada Lovelace",
                    snippet = "Great, bringing the map 🗺️",
                ),
            now = PREVIEW_NOW,
            onBack = {},
            onOpenProfile = {},
            onOpenGroupDetails = {},
            onSend = {},
            onAttachClick = {},
            onClearAttachment = {},
            onReceiveImage = {},
            onTyping = {},
            onMentionAdded = {},
            onStartReply = {},
            onCancelReply = {},
            onReact = { _, _ -> },
            onDeleteMessage = {},
            onBlock = {},
            onUnblock = {},
            onCopy = {},
            onSaveAttachment = { _, _, _ -> },
        )
    }

// The current keyboard's language as a BCP-47 tag, or null when it names none (a hardware keyboard, an input method
// with no language): no permission, read as the person types.
private fun keyboardLanguage(inputMethods: InputMethodManager?): String? =
    inputMethods?.currentInputMethodSubtype?.languageTag?.takeIf { it.isNotBlank() }
