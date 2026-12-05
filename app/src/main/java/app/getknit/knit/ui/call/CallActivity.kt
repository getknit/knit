package app.getknit.knit.ui.call

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Bundle
import android.text.format.DateUtils
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.outlined.BluetoothAudio
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.ClosedCaptionDisabled
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.SignalCellularAlt1Bar
import androidx.compose.material.icons.outlined.SignalCellularAlt2Bar
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.WifiCalling3
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.getknit.knit.MainActivity
import app.getknit.knit.R
import app.getknit.knit.call.CallAudioPolicy
import app.getknit.knit.call.CallAudioRoute
import app.getknit.knit.call.CallCaptioner
import app.getknit.knit.call.CallControl
import app.getknit.knit.call.CallKind
import app.getknit.knit.call.CallManager
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.CallRouting
import app.getknit.knit.call.CallState
import app.getknit.knit.call.CaptionStatus
import app.getknit.knit.call.Captions
import app.getknit.knit.call.CaptureWatch
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupCallState
import app.getknit.knit.call.GroupRelayGap
import app.getknit.knit.call.SttModelState
import app.getknit.knit.call.SystemCallSync
import app.getknit.knit.call.TalkCue
import app.getknit.knit.call.TalkLink
import app.getknit.knit.call.TranscriptLine
import app.getknit.knit.call.WalkiePolicy
import app.getknit.knit.call.WalkieStats
import app.getknit.knit.call.WalkieTranscriber
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.data.settings.TranscriptStore
import app.getknit.knit.di.GROUP_WALKIE_WIRED
import app.getknit.knit.di.LIVE_CALLS_WIRED
import app.getknit.knit.di.STT_WIRED
import app.getknit.knit.di.WALKIE_WIRED
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.notifications.MessageNotifier
import app.getknit.knit.ui.call.stt.SttModelStore
import app.getknit.knit.ui.chat.messagePreview
import app.getknit.knit.ui.components.Avatar
import app.getknit.knit.ui.followSecureScreens
import app.getknit.knit.ui.preview.KnitPreview
import app.getknit.knit.ui.preview.PREVIEW_NOW
import app.getknit.knit.ui.theme.KnitTheme
import app.getknit.knit.ui.theme.LocalReduceMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * The one call screen (experimental, `CALLS_WIRED`): the peer's face and name, incoming Answer/Decline, then status, the
 * route (direct or relayed), mute, speaker and hang up, with who is calling ([CallerContext]) in the middle — or, once
 * the header's toggle asks for it, a live diagnostics card ([CallDiagnostics]) in its place; a walkie session (§3.11)
 * trades mute and speaker for a hold-to-talk button over [WalkieTalk], and with its diagnostics toggled off shows the
 * transcript of what the peer said instead ([WalkieTranscript], C-3.11-9).
 * [CallScreen] is the stateless half the previews draw.
 * Shows over the lock screen for the full-screen ring. While it is in the foreground it starts [CallService], the
 * microphone's foreground service, once the call is live and RECORD_AUDIO is granted.
 */
class CallActivity :
    ComponentActivity(),
    KoinComponent {
    private val calls: CallManager by inject()

    // What the screen draws and hangs up or mutes: the 1:1 call, or the group walkie's session where it is wired
    // (`ActiveCalls`). Answering, declining and calling back are only ever a 1:1 call's.
    private val active: CallControl by inject()
    private val peers: PeerRepository by inject()
    private val messages: MessageRepository by inject()
    private val groups: GroupRepository by inject()
    private val settings: SettingsStore by inject()
    private val identity: Identity by inject()
    private val system: SystemCallSync by inject()

    // Each kind's and speech's own objects, looked up only where the build wires them (`di/CallWiring`, ADR
    // 2026-10.swvp), so a build without one never reaches its classes. Null in a build without live calls: no call is
    // ever live there.
    private val media: WebRtcCallMedia? by lazy { if (LIVE_CALLS_WIRED) getKoin().get<WebRtcCallMedia>() else null }

    // Null in a build with the walkie off (`di/CallWiring.WALKIE_WIRED`): no call is ever a walkie there.
    private val walkie: WalkieTalk? = if (WALKIE_WIRED) getKoin().get<WalkieTalk>() else null

    // The group walkie's sessions, for who is in the joined one (null where `GROUP_WALKIE_WIRED` is off).
    private val groupCalls: GroupCallManager? = if (GROUP_WALKIE_WIRED) getKoin().get<GroupCallManager>() else null

    // The walkie's transcript (null where the walkie is off) and a live call's captions (null where live calls are),
    // and the speech model both use: all null where speech is off (`STT_WIRED`).
    private val transcriber: WalkieTranscriber? = if (STT_WIRED && WALKIE_WIRED) getKoin().get<WalkieTranscriber>() else null
    private val captioner: CallCaptioner? = if (STT_WIRED && LIVE_CALLS_WIRED) getKoin().get<CallCaptioner>() else null
    private val stt: SttModelStore? = if (STT_WIRED) getKoin().get<SttModelStore>() else null
    private val transcriptStore: TranscriptStore? = if (STT_WIRED) getKoin().get<TranscriptStore>() else null
    private var pendingAnswer: String? = null
    private var serviceStarted = false

    private val micRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val id = pendingAnswer
            pendingAnswer = null
            if (granted && id != null) {
                answer(id)
            } else if (!granted) {
                Toast.makeText(this, R.string.call_mic_needed_to_answer, Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Settings › Block screenshots covers the call screen too: it shows who is calling and the walkie's transcript.
        followSecureScreens(settings.secureScreens)
        enableEdgeToEdge()
        handle(intent)
        lifecycleScope.launch {
            // Latest: a Call back from a dropped call's screen is a new call, and it must cut that screen's linger short.
            active.state.collectLatest { state ->
                // Both kinds play on the call's own stream (§3.13): the walkie's bursts too, on the route Telecom holds.
                volumeControlStream = if (state != null) AudioManager.STREAM_VOICE_CALL else AudioManager.USE_DEFAULT_STREAM_TYPE
                when {
                    state == null -> {
                        finish()
                    }

                    state.phase == CallPhase.Ended -> {
                        // The service stops with the call; a Call back starts it again.
                        serviceStarted = false
                        delay(if (state.dropped) DROPPED_LINGER_MS else ENDED_LINGER_MS)
                        finish()
                    }

                    state.phase != CallPhase.Alerting -> {
                        startService()
                    }
                }
            }
        }
        setContent { KnitTheme { Host() } }
    }

    @Composable
    private fun Host() {
        val state by active.state.collectAsState()
        val peerId = state?.peerId
        // A group walkie session's group (the group mesh call's Phase 1): named and drawn as the group, with no caller card.
        val group = state?.group
        var name by remember { mutableStateOf("") }
        var avatarHash by remember { mutableStateOf<String?>(null) }
        var caller by remember { mutableStateOf<CallerContext?>(null) }
        LaunchedEffect(peerId, group) {
            if (peerId == null) return@LaunchedEffect
            if (group != null) {
                name = groupCallTitle(this@CallActivity, peers, groups, group, identity.nodeId())
                avatarHash = groups.find(group)?.photoShownHash
                caller = null
                return@LaunchedEffect
            }
            name = callerName(peers, peerId)
            avatarHash = peers.find(peerId)?.avatarHash
            caller = runCatching { callerContext(this@CallActivity, peerId, peers, messages, groups, settings, identity) }.getOrNull()
        }
        // Whose burst plays now, by name, in a group session: the talk line says who is talking.
        val speakerId by (walkie?.speaking ?: NO_SPEAKER).collectAsState()
        var speaking by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(speakerId, group) { speaking = speakerId?.takeIf { group != null }?.let { callerName(peers, it) } }
        // Who is in the group session now: this phone and each member whose live HERE names it, or whose chunk it just
        // played (`GroupCallState.connected`).
        val session by (groupCalls?.state ?: NO_GROUP_SESSION).collectAsState()
        val inCall = session?.takeIf { it.groupId == group }?.connected
        var others by remember { mutableStateOf<List<CallParticipant>>(emptyList()) }
        var me by remember { mutableStateOf<CallParticipant?>(null) }
        LaunchedEffect(inCall) {
            if (inCall == null) return@LaunchedEffect
            me = CallParticipant(identity.nodeId(), settings.displayName.first(), settings.ownAvatarHash.first())
            others = inCall.map { CallParticipant(it, callerName(peers, it), peers.find(it)?.avatarHash) }
        }
        // Over the lock screen the last message stays hidden; unlocking with the call up shows it without a restart.
        val keyguard = remember { getSystemService(KeyguardManager::class.java) }
        var locked by remember { mutableStateOf(keyguard?.isKeyguardLocked == true) }
        LaunchedEffect(Unit) {
            while (true) {
                locked = keyguard?.isKeyguardLocked == true
                delay(POLL_MS)
            }
        }
        val hideFlagged by settings.contentFilteringEnabled.collectAsState(initial = true)
        // The selected candidate pair and the media's stats, read while the media is up: the pair can move (a relay
        // pair first, a direct one later), and the stats are the diagnostics card's.
        val mediaUp = state?.walkie != true && state?.phase in MEDIA_UP
        var route by remember { mutableStateOf<String?>(null) }
        var stats by remember { mutableStateOf<CallStats?>(null) }
        var capture by remember { mutableStateOf<CaptureStatus?>(null) }
        // One judge per call: its hysteresis spans the call's readings, never two calls'.
        val judge = remember(state?.id) { QualityJudge() }
        var quality by remember(state?.id) { mutableStateOf<Quality?>(null) }
        LaunchedEffect(mediaUp) {
            while (mediaUp) {
                route = calls.route()
                stats = media?.stats()
                capture = media?.captureStatus()
                quality = judge.next(stats)
                delay(POLL_MS)
            }
        }
        // The walkie's numbers, read as often as the media's while its session is up.
        val walkieUp = state?.walkie == true && state?.phase == CallPhase.Connected
        var walkieStats by remember { mutableStateOf<WalkieStats?>(null) }
        LaunchedEffect(walkieUp) {
            while (walkieUp) {
                walkieStats = walkie?.stats()
                delay(POLL_MS)
            }
        }
        val talk by (walkie?.talk ?: NO_TALK).collectAsState()
        val handsFree by (walkie?.handsFree ?: NO_HANDS_FREE).collectAsState()
        val link by (walkie?.link ?: NO_LINK).collectAsState()
        val relayGap by (walkie?.relayGap ?: NO_RELAY_GAP).collectAsState(initial = null)
        val routing by system.routing.collectAsState()
        val lines by (transcriber?.lines ?: NO_LINES).collectAsState()
        // A group session's transcript names each line's speaker as the chat does (ADR 2026-11.ry36).
        val speakers = remember(lines) { lines.mapNotNullTo(HashSet()) { it.speaker } }
        var speakerNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        LaunchedEffect(speakers, group) {
            speakerNames = if (group == null) emptyMap() else speakers.associateWith { callerName(peers, it) }
        }
        val model by (stt?.state ?: NO_MODEL).collectAsState()
        // Off until read, so the card never flashes up on a phone that switched transcripts off or closed the offer.
        val transcriptsOn by (transcriptStore?.enabled ?: NO_SWITCH).collectAsState(initial = false)
        val offerDismissed by (transcriptStore?.offerDismissed ?: NO_SWITCH).collectAsState(initial = true)
        val captionsOn by (transcriptStore?.liveCaptions ?: NO_SWITCH).collectAsState(initial = false)
        val captions by (captioner?.captions ?: NO_CAPTIONS).collectAsState()
        val earpiece = routing?.current?.kind == CallAudioRoute.Kind.EARPIECE
        // Read again as the model's state moves: a tap on Download is when the route matters.
        val metered = remember(model) { stt?.metered() == true }
        CallScreen(
            state = state,
            name = name,
            avatarHash = avatarHash,
            route = route.takeIf { state?.walkie != true },
            stats = stats.takeIf { state?.walkie != true },
            quality = quality.takeIf { state?.walkie != true },
            capture = capture.takeIf { state?.walkie != true },
            caller = caller,
            locked = locked,
            hideFlagged = hideFlagged,
            onOpenChat = { peerId?.let(::openChat) },
            onAnswer = { state?.id?.let(::answer) },
            onDecline = { state?.id?.let { id -> lifecycleScope.launch { calls.decline(id) } } },
            onHangUp = { lifecycleScope.launch { active.hangUp() } },
            // A live call back where the build takes one, else a mesh call; a group session is joined, never called back.
            onCallBack = {
                peerId?.takeIf { group == null }?.let { peer -> lifecycleScope.launch { calls.start(peer, callBackKind(calls)) } }
            },
            onClose = ::finish,
            onMute = { on -> lifecycleScope.launch { active.setMuted(on) } },
            speaking = speaking,
            participants =
                me?.takeIf { inCall != null }?.let { participantsInCall(it, others, speakerId, talking = talk is Talk.Recording) },
            routing = routing,
            onRoute = { route -> lifecycleScope.launch { system.request(route) } },
            talk = talk,
            link = link,
            relayGap = relayGap,
            onTalk = { lifecycleScope.launch { walkie?.press() } },
            onTalkSend = { lifecycleScope.launch { walkie?.release() } },
            onTalkCancel = { lifecycleScope.launch { walkie?.cancel() } },
            handsFree = handsFree,
            onHandsFree = { on -> lifecycleScope.launch { walkie?.setHandsFree(on, state?.id) } },
            walkieStats = walkieStats.takeIf { walkieUp },
            // No card with transcripts switched off, nor while the model is absent once its offer was closed.
            transcript =
                stt
                    ?.takeIf { transcriptsOn && (model == SttModelState.Ready || !offerDismissed) }
                    ?.let { store -> TranscriptUi(lines, model, store.model.bytes, metered, speakerNames) },
            onSttDownload = { stt?.download() },
            onSttCancel = { stt?.cancel() },
            onSttDismiss = { lifecycleScope.launch { transcriptStore?.dismissOffer() } },
            // The CC button only with transcripts switched on, its choice remembered from call to call (C-3.7-5).
            captions =
                stt
                    ?.takeIf { transcriptsOn && captioner != null }
                    ?.let { store -> CaptionsUi(captions, model, store.model.bytes, metered, earpiece) },
            captionsOn = captionsOn,
            onCaptions = { on -> lifecycleScope.launch { transcriptStore?.setLiveCaptions(on) } },
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        if (intent?.action == ACTION_ANSWER) intent.getStringExtra(EXTRA_ID)?.let(::answer)
    }

    /** The caller's DM thread in the app, as a message notification's tap opens it; the call keeps running. */
    private fun openChat(peerId: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(MessageNotifier.ACTION_OPEN_CHAT)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_ROUTE, "chat/$peerId"),
        )
    }

    private fun micGranted(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun answer(id: String) {
        if (!micGranted()) {
            pendingAnswer = id
            micRequest.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        lifecycleScope.launch { if (calls.answer(id)) startService() }
    }

    private fun startService() {
        if (serviceStarted || !micGranted()) return
        serviceStarted = true
        ContextCompat.startForegroundService(this, Intent(this, CallService::class.java))
    }

    companion object {
        const val ACTION_ANSWER = "app.getknit.knit.call.ANSWER"
        private const val EXTRA_ID = "call_id"
        private const val ENDED_LINGER_MS = 1_500L

        // A dropped call's screen offers Call back, so it stays up long enough to be read and tapped.
        private const val DROPPED_LINGER_MS = 60_000L
        private const val POLL_MS = 1_000L

        fun intent(
            context: Context,
            id: String,
        ): Intent = Intent(context, CallActivity::class.java).putExtra(EXTRA_ID, id)
    }
}

// Red and green as every phone's call screen draws them, whatever the theme: the hang-up must read as one at a glance.
internal val HangUpRed = Color(0xFFD93025)
private val AnswerGreen = Color(0xFF1E8E3E)
private val TalkingGreen = Color(0xFF34A853)
private val AvatarSize = 144.dp

// With the diagnostics card up the face gives it room: smaller on a tall phone, beside the name on a short one.
private val CompactAvatarSize = 104.dp
private val CompactRingReach = 16.dp
private val InlineAvatarSize = 72.dp

// Above a stacked face, the share of the spare height that goes over it rather than around the card below it.
private const val FACE_SPACER_WEIGHT = 0.6f

// A smaller face's gap under the header, and the room kept above and below the card in the slot under the face.
private val CompactFaceGap = 8.dp
private val CardSlotPadding = 16.dp

/** The kind a Call back places: a live call where the build takes one, else a mesh call (ADR 2026-10.swvp). */
private fun callBackKind(calls: CallManager): CallKind = if (calls.liveEnabled) CallKind.LIVE else CallKind.WALKIE

private val StackedMinHeight = 760.dp

// The least room the transcript card says something in: its title, a line or two and the offer's buttons. Under it the
// card is one line that opens it in a sheet (TranscriptOneLine), and the sheet holds it at most this tall.
private val TranscriptMinHeight = 140.dp
private val TranscriptSheetMaxHeight = 480.dp
private val RingReach = 40.dp
private val ActionSize = 72.dp
private val TalkSize = 120.dp
private val NO_TALK = MutableStateFlow<Talk>(Talk.Idle())
private val NO_HANDS_FREE = MutableStateFlow(false)
private val NO_LINK = MutableStateFlow<TalkLink?>(null)
private val NO_RELAY_GAP = MutableStateFlow<GroupRelayGap?>(null)
private val NO_SPEAKER = MutableStateFlow<String?>(null)
private val NO_GROUP_SESSION = MutableStateFlow<GroupCallState?>(null)
private val NO_LINES = MutableStateFlow<List<TranscriptLine>>(emptyList())
private val NO_MODEL = MutableStateFlow<SttModelState>(SttModelState.Absent)
private val NO_SWITCH = emptyFlow<Boolean>()
private val NO_CAPTIONS = MutableStateFlow(Captions())
internal val ToggleSize = 64.dp
private const val RING_MS = 1_800
private const val RING_ALPHA = 0.28f
private const val ENDED_ALPHA = 0.5f
private const val MOVED_NOTE_MS = 4_000L
private const val SECONDS_PER_MINUTE = 60
private val RINGING = setOf(CallPhase.Calling, CallPhase.Ringing, CallPhase.Alerting, CallPhase.Connecting)
private val MEDIA_UP = setOf(CallPhase.Connecting, CallPhase.Connected, CallPhase.Reconnecting)

// Where a live call shows its CC button and captions (C-3.7-5): answered, so never while it still rings.
private val CAPTIONED = setOf(CallPhase.Connected, CallPhase.Reconnecting)

/** A call that connected, then lost its path past the reconnect window (§3.8): the one ended call offered Call back. */
private val CallState.dropped: Boolean
    get() = phase == CallPhase.Ended && reason == CallPayload.REASON_NO_ROUTE && connectedAt != null && !walkie

/**
 * The call screen proper: the peer's face and name, where the call stands, the controls its phase offers and, between
 * them, who is calling ([caller]) — or, while the media is up and the header's toggle is on, the diagnostics card for
 * [stats] instead. The toggle starts off unless [statsShown] (the previews' way to draw the card); in a walkie session,
 * off trades the card for the [transcript].
 */
@Composable
internal fun CallScreen(
    state: CallState?,
    name: String,
    avatarHash: String?,
    route: String?,
    stats: CallStats?,
    onAnswer: () -> Unit,
    onDecline: () -> Unit,
    onHangUp: () -> Unit,
    onMute: (Boolean) -> Unit,
    onRoute: (CallAudioRoute) -> Unit,
    modifier: Modifier = Modifier,
    routing: CallRouting? = null,
    onCallBack: () -> Unit = {},
    onClose: () -> Unit = {},
    clock: () -> Long = System::currentTimeMillis,
    talk: Talk = Talk.Idle(),
    link: TalkLink? = null,
    // Why a group session's relays reach none of its members out of range (C-3.15-21); null when they do.
    relayGap: GroupRelayGap? = null,
    onTalk: () -> Unit = {},
    onTalkSend: () -> Unit = {},
    onTalkCancel: () -> Unit = {},
    // Whether the walkie sends on the voice (C-3.11-11), and its switch.
    handsFree: Boolean = false,
    onHandsFree: (Boolean) -> Unit = {},
    walkieStats: WalkieStats? = null,
    quality: Quality? = null,
    // The microphone's health (C-3.13-13): a dead or silenced one is the note the screen shows first.
    capture: CaptureStatus? = null,
    caller: CallerContext? = null,
    locked: Boolean = false,
    hideFlagged: Boolean = true,
    statsShown: Boolean = false,
    onOpenChat: () -> Unit = {},
    transcript: TranscriptUi? = null,
    onSttDownload: () -> Unit = {},
    onSttCancel: () -> Unit = {},
    onSttDismiss: () -> Unit = {},
    // A live call's captions (C-3.7-5): null draws no CC button; [captionsOn] is the button, [onCaptions] its tap.
    captions: CaptionsUi? = null,
    captionsOn: Boolean = false,
    onCaptions: (Boolean) -> Unit = {},
    // In a group walkie session, who is talking now (the group mesh call's Phase 1); [name] is then the group's.
    speaking: String? = null,
    // In a group walkie session, who is in it now, this phone first (ParticipantStrip); null draws no strip.
    participants: List<CallParticipant>? = null,
) {
    val phase = state?.phase
    var showStats by rememberSaveable { mutableStateOf(statsShown) }
    // A walkie's transcript is the CC button's for this call alone: shown until it is tapped off.
    var showTranscript by rememberSaveable { mutableStateOf(true) }
    // The transcript's sheet, opened from its one line where the screen leaves the card no room (TranscriptOneLine).
    var transcriptOpen by rememberSaveable { mutableStateOf(false) }
    val walkieUp = state?.walkie == true && phase == CallPhase.Connected
    // A walkie session's card in place of the media's: it has no media to read.
    val diagnostics: (@Composable (Modifier) -> Unit)? =
        when {
            !showStats || phase !in MEDIA_UP -> null
            walkieUp -> walkieStats?.let { s -> { m -> WalkieDiagnostics(s, m) } }
            else -> stats?.let { s -> { m -> CallDiagnostics(s, m, capture) } }
        }
    // With the diagnostics off and its CC button on, a walkie session shows what the peer said in the card's place
    // (C-3.11-9), and a live call its captions (C-3.7-5).
    val transcribed = transcript?.takeIf { walkieUp && showTranscript && !showStats }
    // Captions only once the call is answered: while it still rings (Connecting) there is nothing to caption, and the
    // card would take the room the face and the answer buttons need.
    val captioned = captions?.takeIf { captionsOn && state?.walkie != true && phase in CAPTIONED && diagnostics == null }
    val card = diagnostics != null || transcribed != null || captioned != null
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 16.dp)) {
            // With the card up, a phone too short for the stacked face puts it beside the name instead.
            val inline = card && maxHeight < StackedMinHeight
            val view = route?.let { routeView(LocalContext.current, it, stats) }
            val note = callNote(state, name, quality, view, capture)
            val callerShown = phase != null && phase != CallPhase.Ended && !walkieUp
            // The smallest face this call has needed on this screen: a face that shrank stays shrunk while the controls
            // under it grow and shrink back (a burst's talk line on two lines, a link notice coming and going).
            val faceFloor = remember(state?.id, maxHeight) { FaceFloor() }
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Header(
                    stats = if (phase in MEDIA_UP) showStats else null,
                    onStats = { showStats = it },
                    walkie = walkieUp,
                    captionsOn =
                        when {
                            walkieUp -> showTranscript.takeIf { transcript != null }
                            else -> captionsOn.takeIf { captions != null && phase in CAPTIONED && state?.walkie != true }
                        },
                    // Turning captions on puts them in the card's place, so the diagnostics give way.
                    onCaptions = { on ->
                        if (on) showStats = false
                        if (walkieUp) showTranscript = on else onCaptions(on)
                    },
                )
                // Everything between the header and the controls, weighted, so the column measures the controls first and
                // they keep their whole height: on a short phone, or in a language that wraps their lines, the face gives
                // way, never the buttons (a field report on 2.14.0-alpha.0 had them squeezed to slivers).
                Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    // Who this is to you, and what was said last — the why of most calls — until the call ends.
                    val callerCard = caller?.takeIf { !card && callerShown }
                    val strip = participants?.takeIf { walkieUp }
                    if (callerCard != null) {
                        FaceOverCard(
                            face = { fit ->
                                when (fit) {
                                    FaceFit.INLINE -> {
                                        InlineFace(state, name, avatarHash, callerCard.status, view, note, clock)
                                    }

                                    else -> {
                                        StackedFace(
                                            state,
                                            name,
                                            avatarHash,
                                            callerCard.status,
                                            view,
                                            note,
                                            fit == FaceFit.COMPACT,
                                            clock,
                                        )
                                    }
                                }
                            },
                            card = { CallerCard(callerCard, name, locked, hideFlagged, clock, onOpenChat) },
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    } else if (!card) {
                        // Nothing under the face but a group session's participants: the largest face that fits.
                        FittedFace(faceFloor, Modifier.weight(1f).fillMaxWidth()) { fit ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                when (fit) {
                                    FaceFit.INLINE -> InlineFace(state, name, avatarHash, caller?.status, view, note, clock)
                                    else -> StackedFace(state, name, avatarHash, caller?.status, view, note, fit == FaceFit.COMPACT, clock)
                                }
                                if (strip != null) ParticipantStrip(strip, Modifier.padding(top = 8.dp))
                            }
                        }
                    } else {
                        // The smaller face over a card ([beside]: the face beside the name), and a group's strip under it.
                        val top: @Composable (Boolean) -> Unit = { beside ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Spacer(Modifier.height(CompactFaceGap))
                                if (beside) {
                                    InlineFace(state, name, avatarHash, caller?.status, view, note, clock)
                                } else {
                                    StackedFace(state, name, avatarHash, caller?.status, view, note, compact = true, clock)
                                }
                                if (strip != null) ParticipantStrip(strip, Modifier.padding(top = 8.dp))
                            }
                        }
                        if (transcribed != null) {
                            // The transcript scrolls itself, to keep its newest line in view. Where the screen leaves it
                            // less room than a card needs to say anything (a group's strip and a link notice on a short
                            // phone, in a long language), it is one line that opens the card in a sheet, not a sliver.
                            OverTranscript(
                                top = top,
                                besideOnly = inline,
                                card = {
                                    WalkieTranscript(
                                        transcribed,
                                        name,
                                        onSttDownload,
                                        onSttCancel,
                                        Modifier.fillMaxSize(),
                                        onSttDismiss,
                                    )
                                },
                                line = { TranscriptOneLine(transcribed, onOpen = { transcriptOpen = true }) },
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        } else {
                            top(inline)
                        }
                        if (transcribed == null && captioned != null) {
                            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = CardSlotPadding)) {
                                LiveCaptions(
                                    captioned,
                                    name,
                                    onSttDownload,
                                    onSttCancel,
                                    onOff = { onCaptions(false) },
                                    Modifier.fillMaxSize(),
                                )
                            }
                        } else if (transcribed == null && diagnostics != null) {
                            // The room between the face and the controls; a short screen scrolls the card rather than clip it.
                            Box(
                                Modifier.weight(1f).fillMaxWidth().padding(vertical = CardSlotPadding),
                                contentAlignment = Alignment.Center,
                            ) {
                                diagnostics(Modifier.verticalScroll(rememberScrollState()))
                            }
                        }
                    }
                }
                if (walkieUp) {
                    WalkieControls(
                        state,
                        name,
                        speaking,
                        talk,
                        link,
                        relayGap,
                        routing,
                        onHangUp,
                        onRoute,
                        onTalk,
                        onTalkSend,
                        onTalkCancel,
                        handsFree,
                        onHandsFree,
                    )
                } else {
                    Controls(
                        state,
                        routing,
                        onAnswer,
                        onDecline,
                        onHangUp,
                        onMute,
                        onRoute,
                        onCallBack,
                        onClose,
                    )
                }
            }
        }
    }
    // The whole card, from its one line; it closes with the transcript (the CC button, a dismissed offer, the call's end).
    if (transcriptOpen && transcribed != null) {
        TranscriptSheet(onClose = { transcriptOpen = false }) {
            WalkieTranscript(transcribed, name, onSttDownload, onSttCancel, Modifier.heightIn(max = TranscriptSheetMaxHeight), onSttDismiss)
        }
    }
    LaunchedEffect(transcribed == null) { if (transcribed == null) transcriptOpen = false }
}

/**
 * The walkie's transcript in one line, where the call screen leaves its card less than [TranscriptMinHeight]: the
 * card's title and the newest words heard, a tap from the whole card in a sheet. Before the speech model is on the
 * phone there are no words, and the line says what the card would offer.
 */
@Composable
private fun TranscriptOneLine(
    ui: TranscriptUi,
    onOpen: () -> Unit,
) {
    val newest =
        ui.lines.lastOrNull { it.words.isNotBlank() || it.state is TranscriptLine.State.Text }?.let { line ->
            (line.state as? TranscriptLine.State.Text)?.text ?: line.words
        }
    val title = stringResource(R.string.call_transcript_title)
    Surface(
        onClick = onOpen,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("call_transcript_line"),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Outlined.ClosedCaption, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                newest ?: if (ui.model == SttModelState.Ready) title else stringResource(R.string.call_transcript_offer),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = title)
        }
    }
}

/** A sheet over the call screen for a card its slot has no room for; Back, a tap above it or a drag closes it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranscriptSheet(
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) { content() }
    }
}

/** The sizes [FaceOverCard] and [FittedFace] try, largest first. */
private enum class FaceFit { STACKED, COMPACT, INLINE }

private object CardSlot

/**
 * The face over the caller's card, at the largest size that leaves the card whole: the stacked face, then the compact
 * one, then the face beside the name. Fitting by content, not by screen height, because what crowds the card is the
 * content: a name that wraps and a quality note left a 411 dp-wide phone's card clipped at both edges (GitHub #62).
 * The stacked face sits where the screen's weighted spacer put it, the room left over split [FACE_SPACER_WEIGHT] above
 * it to 1 around the card, except that the card always keeps the height it needs; a smaller face sits [CompactFaceGap]
 * under the header, as it does above the diagnostics card. Where not even the face beside the name leaves room, the
 * card scrolls rather than clip.
 */
@Composable
private fun FaceOverCard(
    face: @Composable (FaceFit) -> Unit,
    card: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    SubcomposeLayout(modifier) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = Constraints(maxWidth = width)
        val padding = CardSlotPadding.roundToPx()
        val gap = CompactFaceGap.roundToPx()
        val slot = subcompose(CardSlot) { Box(Modifier.verticalScroll(rememberScrollState())) { card() } }.single()
        val need = slot.maxIntrinsicHeight(width) + 2 * padding
        var fit = FaceFit.INLINE
        var chosen: Placeable? = null
        for (candidate in FaceFit.entries) {
            val measured = subcompose(candidate) { Box { face(candidate) } }.single().measure(loose)
            val top = if (candidate == FaceFit.STACKED) 0 else gap
            if (top + measured.height + need <= height || candidate == FaceFit.INLINE) {
                fit = candidate
                chosen = measured
                break
            }
        }
        val shown = checkNotNull(chosen)
        val left = (height - shown.height).coerceAtLeast(0)
        val top =
            if (fit == FaceFit.STACKED) {
                // The spacer's share, short of what the card needs below the face.
                (left * FACE_SPACER_WEIGHT / (FACE_SPACER_WEIGHT + 1f)).roundToInt().coerceAtMost(left - need)
            } else {
                gap.coerceAtMost(left)
            }
        val room = (left - top - 2 * padding).coerceAtLeast(0)
        val cardShown = slot.measure(Constraints(maxWidth = width, maxHeight = room))
        layout(width, height) {
            shown.placeRelative(centred(width, shown.width), top)
            cardShown.placeRelative(centred(width, cardShown.width), top + shown.height + padding + centred(room, cardShown.height))
        }
    }
}

/** The smallest [FaceFit] a call screen has drawn so far: [FittedFace] starts its search there. Read and written in measure. */
private class FaceFloor {
    var fit: FaceFit = FaceFit.STACKED
}

/**
 * The face (and a group session's participants under it) at the largest size that fits the room the controls left:
 * the stacked face, then the compact one, then the face beside the name, never larger than [floor] (the smallest this
 * call has needed here, so a face doesn't grow and shrink with each burst's talk line). It sits where the screen's
 * weighted spacers put it, the room left over split [FACE_SPACER_WEIGHT] above it to 1 below, rounded as a column
 * rounds weights. Where not even the face beside the name fits, it scrolls in its room rather than clip or run under
 * the controls.
 */
@Composable
private fun FittedFace(
    floor: FaceFloor,
    modifier: Modifier = Modifier,
    face: @Composable (FaceFit) -> Unit,
) {
    SubcomposeLayout(modifier.clipToBounds()) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = Constraints(maxWidth = width)
        var fit = FaceFit.INLINE
        var chosen: Placeable? = null
        for (candidate in FaceFit.entries.filter { it >= floor.fit }) {
            // The last resort is held to the room and scrolls in it; the larger faces are measured whole, to see if they fit.
            val measured =
                if (candidate == FaceFit.INLINE) {
                    subcompose(candidate) { Box(Modifier.verticalScroll(rememberScrollState())) { face(candidate) } }
                        .single()
                        .measure(Constraints(maxWidth = width, maxHeight = height))
                } else {
                    subcompose(candidate) { Box { face(candidate) } }.single().measure(loose)
                }
            if (measured.height <= height || candidate == FaceFit.INLINE) {
                fit = candidate
                chosen = measured
                break
            }
        }
        floor.fit = fit
        val shown = checkNotNull(chosen)
        val left = (height - shown.height).coerceAtLeast(0)
        // Column's weight arithmetic for a spacer of FACE_SPACER_WEIGHT over the face and one of 1 under it.
        val unit = left / (FACE_SPACER_WEIGHT + 1f)
        val above = (unit * FACE_SPACER_WEIGHT).roundToInt()
        val top = (above + (left - above - unit.roundToInt()).sign).coerceIn(0, left)
        layout(width, height) { shown.placeRelative(centred(width, shown.width), top) }
    }
}

private object TopSlot

private object LineSlot

/**
 * The face (and a group's strip, [top]) over the transcript's [card], the card in the room left under it, which it
 * fills: under the compact face if that leaves the card [TranscriptMinHeight], else under the face beside the name
 * ([besideOnly]: only that one). Where neither does, the card has nothing it can say there, so its one [line] goes under
 * the face beside the name instead, kept in view while the face and strip above it scroll on a phone too short even
 * for that.
 */
@Composable
private fun OverTranscript(
    top: @Composable (beside: Boolean) -> Unit,
    besideOnly: Boolean,
    card: @Composable () -> Unit,
    line: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    SubcomposeLayout(modifier) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val padding = CardSlotPadding.roundToPx()
        for (beside in if (besideOnly) listOf(true) else listOf(false, true)) {
            val above = subcompose(TopSlot to beside) { top(beside) }.single().measure(Constraints(maxWidth = width))
            val room = height - above.height - 2 * padding
            if (room >= TranscriptMinHeight.roundToPx()) {
                val shown =
                    subcompose(
                        CardSlot,
                    ) { card() }.single().measure(Constraints(maxWidth = width, minHeight = room, maxHeight = room))
                return@SubcomposeLayout layout(width, height) {
                    above.placeRelative(centred(width, above.width), 0)
                    shown.placeRelative(centred(width, shown.width), above.height + padding)
                }
            }
        }
        val tight =
            subcompose(LineSlot) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { top(true) }
                    Spacer(Modifier.height(CardSlotPadding))
                    line()
                }
            }.single().measure(Constraints(maxWidth = width, maxHeight = height))
        layout(width, height) { tight.placeRelative(centred(width, tight.width), 0) }
    }
}

/** Where [size] starts to sit centred in [space], rounded as `Alignment.Center` rounds it. */
private fun centred(
    space: Int,
    size: Int,
): Int = ((space - size) / 2f).roundToInt()

/** The face as every call screen draws it: the avatar centred over the name, the status and the route. */
@Composable
private fun StackedFace(
    state: CallState?,
    name: String,
    avatarHash: String?,
    status: String?,
    route: RouteView?,
    note: CallNote?,
    compact: Boolean,
    clock: () -> Long,
) {
    val phase = state?.phase
    val size = if (compact) CompactAvatarSize else AvatarSize
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        RingingAvatar(
            size = size,
            reach = if (compact) CompactRingReach else RingReach,
            // A call nothing reaches is not ringing anywhere (C-3.3-5), so the face doesn't pulse as if it were.
            pulsing = phase in RINGING && state?.unreachable != true,
            dimmed = phase == CallPhase.Ended,
        ) {
            Avatar(
                avatarHash = avatarHash,
                name = name,
                nodeId = state?.peerId,
                size = size,
                textStyle = if (compact) MaterialTheme.typography.displayMedium else MaterialTheme.typography.displayLarge,
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(
            name,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        if (!status.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                status,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            statusOf(state, clock),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        // One slot for the reason or the route, held empty otherwise so the face doesn't jump as the call moves on.
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            when (phase) {
                CallPhase.Calling if (state.unreachable || state.unproven) -> {
                    Text(
                        callingNote(state, name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }

                CallPhase.Ended -> {
                    (if (state.dropped) stringResource(R.string.call_ended_connection_lost) else endedNote(state, name))?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                CallPhase.Connected if state.walkie -> {
                    WalkiePill()
                }

                CallPhase.Connected if route != null -> {
                    RoutePill(route)
                }

                else -> {}
            }
        }
        // The note's own line under the pill, held while connected so a warning coming and going moves nothing.
        if (phase == CallPhase.Connected && !state.walkie) {
            Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.Center) { note?.let { NoteLine(it) } }
        }
    }
}

/** The face beside the name, status and route: what a short phone shows above the diagnostics card. */
@Composable
private fun InlineFace(
    state: CallState?,
    name: String,
    avatarHash: String?,
    status: String?,
    route: RouteView?,
    note: CallNote?,
    clock: () -> Long,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Avatar(
            avatarHash = avatarHash,
            name = name,
            nodeId = state?.peerId,
            size = InlineAvatarSize,
            textStyle = MaterialTheme.typography.headlineLarge,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!status.isNullOrBlank()) {
                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                statusOf(state, clock),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when (state?.phase) {
                CallPhase.Calling if (state.unreachable || state.unproven) -> {
                    Text(
                        callingNote(state, name),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                CallPhase.Connected if state.walkie -> {
                    WalkiePill()
                }

                CallPhase.Connected if route != null -> {
                    RoutePill(route)
                }

                else -> {}
            }
            note?.let { NoteLine(it) }
        }
    }
}

/**
 * The top row: the diagnostics card's toggle at its end while there is a card to show ([stats]). The CC button
 * ([captionsOn]: a live call's captions, C-3.7-5, or a [walkie]'s transcript, C-3.11-9) sits just before it, so the
 * controls below keep their three buttons. It holds its height when empty, so the face doesn't jump as the call connects.
 */
@Composable
private fun Header(
    stats: Boolean?,
    onStats: (Boolean) -> Unit,
    walkie: Boolean = false,
    captionsOn: Boolean? = null,
    onCaptions: (Boolean) -> Unit = {},
) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Row(Modifier.align(Alignment.CenterEnd)) {
            if (captionsOn != null) {
                IconToggleButton(checked = captionsOn, onCheckedChange = onCaptions) {
                    Icon(
                        if (captionsOn) Icons.Filled.ClosedCaption else Icons.Outlined.ClosedCaptionDisabled,
                        contentDescription = stringResource(if (captionsOn) R.string.call_captions_hide else R.string.call_captions_show),
                    )
                }
            }
            if (stats != null) StatsToggle(stats, onStats, walkie)
        }
    }
}

@Composable
private fun StatsToggle(
    stats: Boolean,
    onStats: (Boolean) -> Unit,
    walkie: Boolean,
) {
    IconToggleButton(checked = stats, onCheckedChange = onStats) {
        val description =
            when {
                walkie && stats -> R.string.call_walkie_diagnostics_hide
                walkie -> R.string.call_walkie_diagnostics_show
                stats -> R.string.call_diagnostics_hide
                else -> R.string.call_diagnostics_show
            }
        Icon(Icons.Outlined.Insights, contentDescription = stringResource(description))
    }
}

/** The avatar, with rings rippling out of it while the call is still being set up. */
@Composable
private fun RingingAvatar(
    size: Dp,
    reach: Dp,
    pulsing: Boolean,
    dimmed: Boolean,
    avatar: @Composable () -> Unit,
) {
    val ring = MaterialTheme.colorScheme.primary
    Box(Modifier.size(size + reach * 2), contentAlignment = Alignment.Center) {
        if (pulsing) {
            // Reduced motion keeps one still ring: the call is still ringing, it just doesn't move.
            val wave =
                if (LocalReduceMotion.current) {
                    0.5f
                } else {
                    val transition = rememberInfiniteTransition(label = "ring")
                    val animated by transition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(tween(RING_MS, easing = LinearEasing)),
                        label = "wave",
                    )
                    animated
                }
            Canvas(Modifier.matchParentSize()) {
                val inner = size.toPx() / 2
                val spread = this.size.minDimension / 2 - inner
                listOf(wave, (wave + 0.5f) % 1f).forEach { t ->
                    drawCircle(ring.copy(alpha = RING_ALPHA * (1f - t)), radius = inner + spread * t)
                }
            }
        }
        Box(Modifier.alpha(if (dimmed) ENDED_ALPHA else 1f)) { avatar() }
    }
}

@Composable
private fun Controls(
    state: CallState?,
    routing: CallRouting?,
    onAnswer: () -> Unit,
    onDecline: () -> Unit,
    onHangUp: () -> Unit,
    onMute: (Boolean) -> Unit,
    onRoute: (CallAudioRoute) -> Unit,
    onCallBack: () -> Unit,
    onClose: () -> Unit,
) {
    // A fixed band, so the face and name above don't jump when the controls change or go.
    Box(Modifier.fillMaxWidth().heightIn(min = 112.dp), contentAlignment = Alignment.BottomCenter) {
        if (state?.dropped == true) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                CallAction(stringResource(R.string.call_action_close), Icons.Filled.Close, MaterialTheme.colorScheme.secondary, onClose)
                CallAction(stringResource(R.string.call_action_call_back), Icons.Filled.Call, AnswerGreen, onCallBack)
            }
            return@Box
        }
        if (state == null || state.phase == CallPhase.Ended) return@Box
        if (state.phase == CallPhase.Alerting) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                CallAction(stringResource(R.string.call_action_decline), Icons.Filled.CallEnd, HangUpRed, onDecline)
                CallAction(stringResource(R.string.call_action_answer), Icons.Filled.Call, AnswerGreen, onAnswer)
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.Bottom,
            ) {
                CallToggle(
                    stringResource(R.string.call_action_mute),
                    if (state.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                    state.muted,
                    onMute,
                )
                CallAction(stringResource(R.string.call_action_end), Icons.Filled.CallEnd, HangUpRed, onHangUp)
                AudioRouteButton(routing, onRoute)
            }
        }
    }
}

/**
 * A connected walkie session's controls (§3.11): whether a burst can reach the peer, where the last one stands, why
 * this is a walkie when a live call dropped to one, the Hands-free switch (C-3.11-11), and the hold-to-talk button
 * between the hang-up and where its audio goes (§3.13).
 */
@Composable
private fun WalkieControls(
    state: CallState,
    name: String,
    speaking: String?,
    talk: Talk,
    link: TalkLink?,
    relayGap: GroupRelayGap?,
    routing: CallRouting?,
    onHangUp: () -> Unit,
    onRoute: (CallAudioRoute) -> Unit,
    onTalk: () -> Unit,
    onTalkSend: () -> Unit,
    onTalkCancel: () -> Unit,
    handsFree: Boolean,
    onHandsFree: (Boolean) -> Unit,
) {
    TalkEndHaptic(talk)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        // A group session whose relays reach nobody out of range says why (C-3.15-21); with nobody in range either, that
        // notice stands in for "no radio link yet", which would promise a link the relays will not make.
        val gap = relayGap.takeIf { state.group != null }
        val nobodyInRange = link == null || link == TalkLink.NONE
        val gapStandsIn = gap != null && nobodyInRange
        if (link != null && link != TalkLink.DIRECT && !gapStandsIn) {
            LinkNotice(link, name, group = state.group != null)
            Spacer(Modifier.height(12.dp))
        }
        if (gap != null) {
            RelayGapNotice(gap, state.id, nobodyInRange)
            Spacer(Modifier.height(12.dp))
        }
        // Dismissed for the rest of this session: a headset kept after the note is the user's choice (#362).
        val speakerOffer = CallAudioPolicy.walkieSpeakerOffer(routing)
        var headsetNoted by rememberSaveable(state.id) { mutableStateOf(false) }
        if (speakerOffer != null && !headsetNoted) {
            HeadsetNotice(onSpeaker = { onRoute(speakerOffer) }, onDismiss = { headsetNoted = true })
            Spacer(Modifier.height(12.dp))
        }
        if (state.degraded) {
            Text(
                stringResource(R.string.call_walkie_degraded),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
        }
        Text(talkLine(talk, speaking ?: name), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        HandsFreeChip(handsFree, onHandsFree)
        Spacer(Modifier.height(12.dp))
        // The talk button takes the centre a call screen gives its red hang-up; the hang-up steps aside to the start.
        // Each label's first line on one baseline, so a label that wraps (a translation of "Hold to talk") grows
        // downwards and the buttons above stay level at their bottoms.
        Row(Modifier.fillMaxWidth()) {
            Box(Modifier.weight(1f).alignByBaseline(), contentAlignment = Alignment.BottomCenter) {
                CallAction(stringResource(R.string.call_action_end), Icons.Filled.CallEnd, HangUpRed, onHangUp)
            }
            Box(Modifier.weight(1f).alignByBaseline(), contentAlignment = Alignment.BottomCenter) {
                TalkButton(recording = talk is Talk.Recording, handsFree, onTalk, onTalkSend, onTalkCancel)
            }
            Box(Modifier.weight(1f).alignByBaseline(), contentAlignment = Alignment.BottomCenter) {
                AudioRouteButton(routing, onRoute)
            }
        }
    }
}

/**
 * Hands-free (C-3.11-11): on, the walkie sends whenever the user speaks, with no button held; off at the start of every
 * call. A filter chip, so it reads as a mode of the button below and TalkBack announces it on and off.
 */
@Composable
private fun HandsFreeChip(
    on: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    FilterChip(
        selected = on,
        onClick = { onToggle(!on) },
        label = { Text(stringResource(R.string.call_talk_hands_free)) },
        leadingIcon = {
            Icon(
                if (on) Icons.Filled.RecordVoiceOver else Icons.Outlined.RecordVoiceOver,
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
        },
        modifier = Modifier.heightIn(min = 48.dp).testTag("call_hands_free"),
    )
}

/**
 * How a burst spoken ended, felt as it stops recording (C-3.11-5): a light tick as the button is let go, and a firmer
 * buzz when the burst ran to its limit with the button still held — the speaker may still be talking. Only the step
 * from recording to sending counts, so a screen drawn again mid-send does not buzz twice.
 */
@Composable
private fun TalkEndHaptic(talk: Talk) {
    val haptics = LocalHapticFeedback.current
    var before by remember { mutableStateOf(talk) }
    LaunchedEffect(talk) {
        if (before is Talk.Recording && talk is Talk.Sending) {
            when (talk.cue) {
                TalkCue.RELEASED -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)

                TalkCue.CAPPED -> haptics.performHapticFeedback(HapticFeedbackType.Reject)

                // Hands-free (C-3.11-11): the voice ended it, with the phone perhaps on a table; nothing to feel.
                TalkCue.VOX -> Unit
            }
        }
        before = talk
    }
}

/**
 * Why a burst may not reach the peer (§3.11): no link this phone can see — the radios are asked for one meanwhile — or
 * only a path through other phones, which works but is slower and less sure, or no radio path at all but a relay that
 * carries the bursts (§2.7), which works while both phones stay online, or the contact's direct link (ADR 2026-10.a5yj),
 * which works while both stay online and needs no relay — drawn with the chat's own face for a link (its delivery
 * glyph's two arrows), never the relay's cloud. A [group] session's notice speaks of the group's members, not of its
 * title as if it were one person, and never of a direct link, which carries no group chunk (C-3.15-15).
 */
@Composable
private fun LinkNotice(
    link: TalkLink,
    name: String,
    group: Boolean = false,
) {
    // A group session's best link is never a direct link (`groupLink` maps one to none or the relay); were one to come,
    // it would carry nothing, so it reads as none.
    val shown = if (group && link == TalkLink.DIRECT_LINK) TalkLink.NONE else link
    val none = shown == TalkLink.NONE
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (none) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (none) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val icon =
                when (shown) {
                    TalkLink.NONE -> Icons.Outlined.LinkOff
                    TalkLink.SPOOL -> Icons.Outlined.Cloud
                    TalkLink.DIRECT_LINK -> Icons.Outlined.SwapVert
                    else -> Icons.Outlined.Hub
                }
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                if (group) {
                    stringResource(
                        when (shown) {
                            TalkLink.SPOOL -> R.string.call_walkie_group_link_spool
                            TalkLink.MESH -> R.string.call_walkie_group_link_mesh
                            else -> R.string.call_walkie_group_link_none
                        },
                    )
                } else {
                    stringResource(
                        when (shown) {
                            TalkLink.NONE -> R.string.call_walkie_link_none
                            TalkLink.SPOOL -> R.string.call_walkie_link_spool
                            TalkLink.DIRECT_LINK -> R.string.call_walkie_link_direct_link
                            else -> R.string.call_walkie_link_mesh
                        },
                        name,
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * A group session's note that its relays reach none of its members out of range, and why (docs/VOICE_CALLS.md
 * C-3.15-21): the relays carry calls only for ticket holders and nobody in the call holds one, or they carry no calls.
 * A tap opens the reason, as a photo the relays will not take does in the chat. In the error colours when [nobodyInRange],
 * since then nobody hears the call at all. The dialog stays open across a rotation, for this [session] only.
 */
@Composable
private fun RelayGapNotice(
    gap: GroupRelayGap,
    session: String,
    nobodyInRange: Boolean,
) {
    var explained by rememberSaveable(session) { mutableStateOf(false) }
    Surface(
        onClick = { explained = true },
        shape = MaterialTheme.shapes.medium,
        color = if (nobodyInRange) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (nobodyInRange) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.testTag("call_relay_gap"),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Outlined.CloudOff, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                stringResource(R.string.call_walkie_group_relay_gap),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
    if (explained) {
        AlertDialog(
            onDismissRequest = { explained = false },
            icon = { Icon(Icons.Outlined.CloudOff, contentDescription = null) },
            title = {
                Text(
                    stringResource(
                        when (gap) {
                            GroupRelayGap.LOCKED -> R.string.call_walkie_group_relay_locked_title
                            GroupRelayGap.NO_CASTS -> R.string.call_walkie_group_relay_no_casts_title
                        },
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        when (gap) {
                            GroupRelayGap.LOCKED -> R.string.call_walkie_group_relay_locked_body
                            GroupRelayGap.NO_CASTS -> R.string.call_walkie_group_relay_no_casts_body
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { explained = false }) { Text(stringResource(R.string.action_close)) }
            },
        )
    }
}

/**
 * While a walkie's audio runs over a Bluetooth headset, the headset's call link shares the airtime this phone's Bluetooth
 * mesh links need, so bursts to and from it can arrive late and break up (#362): a note that says so, the loudspeaker
 * one tap away, and a dismissal for the rest of the session.
 */
@Composable
private fun HeadsetNotice(
    onSpeaker: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp)) {
            Row(
                Modifier.padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Outlined.BluetoothAudio, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.call_walkie_headset_note), style = MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_dismiss)) }
                TextButton(onClick = onSpeaker) { Text(stringResource(R.string.call_walkie_headset_speaker)) }
            }
        }
    }
}

@Composable
private fun talkLine(
    talk: Talk,
    name: String,
): String =
    when (talk) {
        is Talk.Recording -> {
            val seconds = talk.elapsedMs / 1_000
            stringResource(R.string.call_talk_recording, seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE)
        }

        is Talk.Sending -> {
            stringResource(R.string.call_talk_sending)
        }

        Talk.Hearing -> {
            stringResource(R.string.call_talk_hearing, name)
        }

        // Hands-free and quiet: what the last burst came to when it did not go, else that the next will.
        is Talk.Listening -> {
            stringResource(
                when (talk.note) {
                    Talk.Note.NO_MIC -> R.string.call_talk_no_mic
                    Talk.Note.NOT_SENT -> R.string.call_talk_not_sent
                    Talk.Note.NO_LINK -> R.string.call_talk_no_link
                    else -> R.string.call_talk_listening
                },
            )
        }

        is Talk.Idle if talk.note == Talk.Note.CAPPED -> {
            stringResource(R.string.call_talk_capped, (WalkiePolicy.MAX_BURST_MS / 1_000).toInt())
        }

        is Talk.Idle -> {
            stringResource(
                when (talk.note) {
                    // CAPPED takes its limit above.
                    Talk.Note.SENT, Talk.Note.CAPPED -> R.string.call_talk_sent

                    Talk.Note.NO_MIC -> R.string.call_talk_no_mic

                    Talk.Note.NOT_SENT -> R.string.call_talk_not_sent

                    Talk.Note.NO_LINK -> R.string.call_talk_no_link

                    Talk.Note.TOO_SHORT, null -> R.string.call_talk_hold
                },
            )
        }
    }

/**
 * Held, it records; let go, it sends, wherever the finger has wandered meanwhile; a gesture the system cancels drops
 * the burst. TalkBack gets both as actions. Hands-free (C-3.11-11), the voice ends a burst, so its label never says to
 * let go: a hold still talks.
 */
@Composable
private fun TalkButton(
    recording: Boolean,
    handsFree: Boolean,
    onTalk: () -> Unit,
    onTalkSend: () -> Unit,
    onTalkCancel: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val talk by rememberUpdatedState(onTalk)
    val send by rememberUpdatedState(onTalkSend)
    val cancel by rememberUpdatedState(onTalkCancel)
    val hold = stringResource(R.string.call_talk_hold)
    val start = stringResource(R.string.call_talk_action_start)
    val stop = stringResource(R.string.call_talk_action_send)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            shape = CircleShape,
            // Never the hang-up's red: green as the answer button, brighter while it records.
            color = if (recording) TalkingGreen else AnswerGreen,
            contentColor = Color.White,
            modifier =
                Modifier
                    .size(TalkSize)
                    .semantics {
                        contentDescription = hold
                        customActions =
                            listOf(
                                CustomAccessibilityAction(start) { true.also { talk() } },
                                CustomAccessibilityAction(stop) { true.also { send() } },
                            )
                    }.pointerInput(Unit) {
                        // Not detectTapGestures: its press ends when the finger leaves the button, and a thumb drifts
                        // off it over a long burst while the user is still talking.
                        awaitEachGesture {
                            awaitFirstDown().consume()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            talk()
                            if (awaitLift()) send() else cancel()
                        }
                    },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(48.dp))
            }
        }
        ButtonLabel(if (recording && !handsFree) stringResource(R.string.call_talk_release) else hold)
    }
}

/**
 * Waits for every finger of the press to lift, in or out of the button; false when the system cancelled the gesture
 * instead, which Compose hands on as an up that comes already consumed.
 */
private suspend fun AwaitPointerEventScope.awaitLift(): Boolean {
    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.none { it.pressed }) return event.changes.none { it.isConsumed }
    }
}

/** Where a walkie session's audio goes: over the mesh in chunks as it is spoken, never a live media path. */
@Composable
private fun WalkiePill() {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Outlined.WifiCalling3, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.call_walkie_pill), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun CallAction(
    label: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(ActionSize),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White),
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(32.dp))
        }
        ButtonLabel(label)
    }
}

@Composable
internal fun CallToggle(
    label: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledTonalIconToggleButton(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.size(ToggleSize),
            enabled = enabled,
            shape = CircleShape,
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(28.dp))
        }
        ButtonLabel(label)
    }
}

/** The word under a button: the button already carries it as its description, so it is not read twice. */
@Composable
internal fun ButtonLabel(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 8.dp).clearAndSetSemantics {},
    )
}

/**
 * Who is calling: where they stand with you, then the newest message in your thread — held back over
 * the lock screen, where anyone holding the phone would read it, as are the shared groups' names (the line counts them
 * there instead). Tapping the message opens the thread.
 */
@Composable
private fun CallerCard(
    caller: CallerContext,
    name: String,
    locked: Boolean,
    hideFlagged: Boolean,
    clock: () -> Long,
    onOpenChat: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        caller.relationshipShown(locked)?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        val last = caller.lastMessage ?: return@Column
        if (locked) {
            Text(
                stringResource(R.string.call_caller_locked),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            return@Column
        }
        val preview = messagePreview(LocalContext.current, last.message, hideFlagged)
        if (preview.isBlank()) return@Column
        val who = if (last.fromMe) stringResource(R.string.call_caller_you) else name
        val ago = DateUtils.getRelativeTimeSpanString(last.sentAt, clock(), DateUtils.MINUTE_IN_MILLIS).toString()
        Surface(
            onClick = onOpenChat,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.call_caller_last_message, who, ago),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(preview, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The route pill's content: which way the audio goes, and over which of this phone's networks. */
internal data class RouteView(
    val label: String,
    val kind: RouteKind,
)

internal enum class RouteKind { WIFI_DIRECT, RELAYED, DIRECT }

/**
 * Which way the audio goes, from the selected pair's candidate types ("relay/srflx") — through TURN or not, or over the
 * call's own Wi-Fi Direct group, which the media marks with a trailing "/wifi-direct" (§3.10) — and the network this
 * phone sends it over, from [stats]: "Relayed · Cellular", "Direct · Wi-Fi".
 */
internal fun routeView(
    context: Context,
    route: String,
    stats: CallStats?,
): RouteView {
    val parts = route.split('/')
    val types = parts - ROUTE_DIRECT
    val network = stats?.let { networkLabel(context, it) }

    fun over(way: Int) = context.getString(way).let { w -> network?.let { context.getString(R.string.joined_with_dot, w, it) } ?: w }
    return when {
        ROUTE_DIRECT in parts -> RouteView(context.getString(R.string.call_route_wifi_direct), RouteKind.WIFI_DIRECT)
        "relay" in types -> RouteView(over(R.string.call_route_relayed), RouteKind.RELAYED)
        types.all { it == "host" } -> RouteView(context.getString(R.string.call_route_same_network), RouteKind.DIRECT)
        else -> RouteView(over(R.string.call_route_direct), RouteKind.DIRECT)
    }
}

/** The selected pair's network on this phone, in the reader's words: "Wi-Fi", "Cellular"; null when unknown. */
internal fun networkLabel(
    context: Context,
    stats: CallStats,
): String? {
    val words =
        when {
            stats.wifiDirect -> R.string.call_route_wifi_direct
            stats.networkType == "wifi" -> R.string.call_network_wifi
            stats.networkType == "cellular" -> R.string.call_network_cellular
            stats.networkType == "ethernet" -> R.string.call_network_ethernet
            stats.networkType == "vpn" -> R.string.call_network_vpn
            else -> return stats.networkType
        }
    return context.getString(words)
}

@Composable
private fun RoutePill(route: RouteView) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                when (route.kind) {
                    RouteKind.WIFI_DIRECT -> Icons.Outlined.WifiTethering
                    RouteKind.RELAYED -> Icons.Outlined.Cloud
                    RouteKind.DIRECT -> Icons.Outlined.Sensors
                },
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(route.label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** The line under the route: a quality warning, or for a few seconds after the route moves, where it moved to. */
internal data class CallNote(
    val text: String,
    val level: QualityLevel,
)

/**
 * The note for now: a microphone that hands the call no sound wins (C-3.13-13), then a [quality] warning; else, for
 * [MOVED_NOTE_MS] after the route's label changes mid-call, the new route ("Switched to Relayed · Cellular"). The first
 * route a call settles on is not a move.
 */
@Composable
private fun callNote(
    state: CallState?,
    name: String,
    quality: Quality?,
    route: RouteView?,
    capture: CaptureStatus? = null,
): CallNote? {
    var settled by remember(state?.id) { mutableStateOf<String?>(null) }
    var moved by remember(state?.id) { mutableStateOf<String?>(null) }
    val label = route?.label
    LaunchedEffect(state?.id, label) {
        if (label == null) return@LaunchedEffect
        val before = settled
        settled = label
        if (before != null && before != label) {
            moved = label
            delay(MOVED_NOTE_MS)
            moved = null
        }
    }
    if (state?.phase != CallPhase.Connected || state.walkie) return null
    val context = LocalContext.current
    captureText(context, capture, name)?.let { return CallNote(it, QualityLevel.POOR) }
    quality?.issue?.takeIf { quality.level != QualityLevel.GOOD }?.let {
        return CallNote(issueText(context, it, name), quality.level)
    }
    return moved?.let { CallNote(stringResource(R.string.call_route_switched, it), QualityLevel.GOOD) }
}

/** What the screen says of a microphone that gives the call no sound, or null while it does. */
internal fun captureText(
    context: Context,
    capture: CaptureStatus?,
    name: String,
): String? =
    when (capture?.health) {
        CaptureWatch.Health.DEAD -> context.getString(R.string.call_capture_dead, name)
        CaptureWatch.Health.SILENCED -> context.getString(R.string.call_capture_silenced, name)
        else -> null
    }

/** How the screen words an issue: a direction ("breaking up for Ada"), never whose network is to blame. */
internal fun issueText(
    context: Context,
    issue: QualityIssue,
    name: String,
): String =
    when (issue) {
        QualityIssue.NOT_HEARING -> context.getString(R.string.call_quality_not_hearing, name)
        QualityIssue.HEARING_BREAKS -> context.getString(R.string.call_quality_hearing_breaks, name)
        QualityIssue.HEARD_BREAKS -> context.getString(R.string.call_quality_heard_breaks, name)
        QualityIssue.BOTH_BREAK -> context.getString(R.string.call_quality_both_break)
        QualityIssue.DELAY -> context.getString(R.string.call_quality_delay)
    }

/** The note, with bars for a warning; read out by TalkBack as it changes. */
@Composable
private fun NoteLine(note: CallNote) {
    val color =
        if (note.level == QualityLevel.POOR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (note.level) {
            QualityLevel.GOOD -> null
            QualityLevel.FAIR -> Icons.Outlined.SignalCellularAlt2Bar
            QualityLevel.POOR -> Icons.Outlined.SignalCellularAlt1Bar
        }?.let { Icon(it, contentDescription = null, tint = color, modifier = Modifier.size(16.dp)) }
        Text(note.text, style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun statusOf(
    state: CallState?,
    clock: () -> Long,
): String {
    val connectedAt = state?.connectedAt
    if (state?.phase == CallPhase.Connected && connectedAt != null) {
        var now by remember { mutableLongStateOf(clock()) }
        LaunchedEffect(connectedAt) {
            while (true) {
                now = clock()
                delay(1_000)
            }
        }
        val seconds = ((now - connectedAt) / 1_000).coerceAtLeast(0)
        return stringResource(R.string.call_elapsed, seconds / 60, seconds % 60)
    }
    val words =
        when (state?.phase) {
            null -> return ""
            CallPhase.Calling -> R.string.call_status_calling
            CallPhase.Ringing -> R.string.call_status_ringing
            CallPhase.Alerting -> if (state.walkie) R.string.call_status_incoming_walkie else R.string.call_status_incoming_voice
            CallPhase.Connecting -> R.string.call_status_connecting
            CallPhase.Connected -> R.string.call_status_connected
            CallPhase.Reconnecting -> R.string.call_status_reconnecting
            CallPhase.Ended -> if (state.dropped) R.string.call_status_dropped else R.string.call_status_ended
        }
    return stringResource(words)
}

/**
 * An outgoing call with no RINGING back: nothing this phone can see reaches [name] (C-3.3-5), or something does and
 * still no RINGING came back (C-3.3-6).
 */
@Composable
private fun callingNote(
    state: CallState,
    name: String,
): String = stringResource(if (state.unreachable) R.string.call_calling_unreachable else R.string.call_calling_unproven, name)

/** Why [state] ended, when it is anything but somebody hanging up: [reasonOf], or that it never reached [name]. */
@Composable
private fun endedNote(
    state: CallState,
    name: String,
): String? =
    when {
        state.reason != CallPayload.REASON_NO_ROUTE || state.connectedAt != null -> reasonOf(state.reason)?.let { stringResource(it) }
        state.unreachable -> stringResource(R.string.call_ended_unreachable, name)
        state.unproven -> stringResource(R.string.call_ended_unproven, name)
        else -> reasonOf(state.reason)?.let { stringResource(it) }
    }

/** Why it ended, when it is anything but somebody hanging up. */
@StringRes
private fun reasonOf(reason: Int?): Int? =
    when (reason) {
        CallPayload.REASON_USER -> null
        CallPayload.REASON_BUSY -> R.string.call_ended_busy
        CallPayload.REASON_TIMEOUT -> R.string.call_ended_no_answer
        CallPayload.REASON_NO_ROUTE -> R.string.call_ended_no_route
        CallPayload.REASON_MEDIA -> R.string.call_ended_media
        else -> R.string.call_ended_error
    }

private const val PREVIEW_PEER = "hzwyqdbj74hu6gkurmcyxomaca"
private const val PREVIEW_GROUP = "g-6f2c1d9e"
private val PREVIEW_PARTICIPANTS =
    listOf(
        CallParticipant("ijeeg44piugnvpxwvrf7sfd3b4", "Ada", null, me = true),
        CallParticipant("24sd5jd4cptmcs6ltzati2bbsq", "Grace", null, speaking = true),
        CallParticipant("rs6wwtorsfhmrkentpwfcvltyy", "Linus", null),
    )
private val PREVIEW_EARPIECE = CallAudioRoute(CallAudioRoute.Kind.EARPIECE, "Earpiece", "earpiece")
private val PREVIEW_SPEAKER = CallAudioRoute(CallAudioRoute.Kind.SPEAKER, "Speaker", "speaker")
private val PREVIEW_BUDS = CallAudioRoute(CallAudioRoute.Kind.BLUETOOTH, "Pixel Buds Pro", "buds")
private val PREVIEW_ON_EARPIECE = CallRouting(PREVIEW_EARPIECE, listOf(PREVIEW_EARPIECE, PREVIEW_SPEAKER))
private val PREVIEW_ON_SPEAKER = CallRouting(PREVIEW_SPEAKER, listOf(PREVIEW_EARPIECE, PREVIEW_SPEAKER))
private val PREVIEW_ON_BUDS = CallRouting(PREVIEW_BUDS, listOf(PREVIEW_EARPIECE, PREVIEW_SPEAKER, PREVIEW_BUDS))

@Composable
private fun PreviewCall(
    phase: CallPhase,
    outgoing: Boolean = true,
    name: String = "Ada Lovelace",
    route: String? = null,
    stats: CallStats? = null,
    muted: Boolean = false,
    reason: Int? = null,
    walkie: Boolean = false,
    routing: CallRouting? = if (walkie) PREVIEW_ON_SPEAKER else PREVIEW_ON_EARPIECE,
    degraded: Boolean = false,
    talk: Talk = Talk.Idle(),
    link: TalkLink? = null,
    relayGap: GroupRelayGap? = null,
    handsFree: Boolean = false,
    walkieStats: WalkieStats? = null,
    quality: Quality? = null,
    caller: CallerContext? = null,
    locked: Boolean = false,
    transcript: TranscriptUi? = null,
    statsShown: Boolean = transcript == null && (stats != null || walkieStats != null),
    connected: Boolean = phase == CallPhase.Connected || phase == CallPhase.Reconnecting,
    unreachable: Boolean = false,
    captions: CaptionsUi? = null,
    captionsOn: Boolean = captions != null,
    // A group session (the group mesh call): the group's id in place of the peer's, its members, who is talking.
    group: String? = null,
    participants: List<CallParticipant>? = null,
    speaking: String? = null,
) = KnitPreview {
    CallScreen(
        state =
            CallState(
                id = "preview",
                peerId = group ?: PREVIEW_PEER,
                outgoing = outgoing,
                phase = phase,
                startedAt = PREVIEW_NOW - 90_000,
                connectedAt = (PREVIEW_NOW - 83_000).takeIf { connected },
                muted = muted,
                reason = reason,
                walkie = walkie,
                degraded = degraded,
                unreachable = unreachable,
                group = group,
            ),
        name = name,
        avatarHash = null,
        route = route,
        stats = stats,
        onAnswer = {},
        onDecline = {},
        onHangUp = {},
        onMute = {},
        onRoute = {},
        routing = routing,
        clock = { PREVIEW_NOW },
        talk = talk,
        link = link,
        relayGap = relayGap,
        handsFree = handsFree,
        walkieStats = walkieStats,
        quality = quality,
        caller = caller,
        locked = locked,
        statsShown = statsShown,
        transcript = transcript,
        captions = captions,
        captionsOn = captionsOn,
        speaking = speaking,
        participants = participants,
    )
}

@Preview(name = "Incoming", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenIncomingPreview() = PreviewCall(CallPhase.Alerting, outgoing = false)

@Preview(name = "Incoming, long name", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenLongNamePreview() = PreviewCall(CallPhase.Alerting, outgoing = false, name = "IMABETHENEXTTRILLIONARE🔥🔥🔥🔥")

// The relationship lines come from the screen's own builder, so the previews show its strings in each locale.
@Composable
private fun previewCaller(): CallerContext {
    val context = LocalContext.current
    val standing = Relationship(contact = true, verified = true, blocked = false, groupsTogether = 2, anyMessages = true)
    return PREVIEW_CALLER.copy(
        relationship = relationshipText(context, standing),
        namedRelationship = relationshipText(context, standing, listOf("Climbing", "Lab")),
    )
}

private val PREVIEW_CALLER =
    CallerContext(
        status = "At the crag till 6",
        lastMessage =
            LastMessage(
                fromMe = false,
                sentAt = PREVIEW_NOW - 2 * 60 * 60_000,
                message =
                    MessageEntity(
                        id = "m1",
                        conversationId = PREVIEW_PEER,
                        senderId = PREVIEW_PEER,
                        body = "Are you near the lab? The P7 needs a hand",
                        sentAt = PREVIEW_NOW - 2 * 60 * 60_000,
                    ),
            ),
    )

@Preview(name = "Incoming, caller context", widthDp = 411, heightDp = 891)
@Preview(name = "Incoming, caller context, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Incoming, caller context, small", widthDp = 360, heightDp = 640)
@Composable
fun CallScreenCallerContextPreview() = PreviewCall(CallPhase.Alerting, outgoing = false, caller = previewCaller())

@Preview(name = "Incoming, caller context, locked", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenCallerLockedPreview() = PreviewCall(CallPhase.Alerting, outgoing = false, caller = previewCaller(), locked = true)

@Preview(name = "Incoming, stranger", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenStrangerPreview() =
    PreviewCall(
        CallPhase.Alerting,
        outgoing = false,
        caller =
            CallerContext(
                relationship =
                    relationshipText(
                        LocalContext.current,
                        Relationship(contact = false, verified = false, blocked = false, groupsTogether = 0, anyMessages = false),
                    ),
            ),
    )

@Preview(name = "Ringing", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenRingingPreview() = PreviewCall(CallPhase.Ringing)

@Preview(name = "Connected", widthDp = 411, heightDp = 891)
@Preview(name = "Connected, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenConnectedPreview() = PreviewCall(CallPhase.Connected, route = "relay/srflx", muted = true, caller = previewCaller())

@Preview(name = "Connected, on a headset", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenHeadsetPreview() =
    PreviewCall(CallPhase.Connected, route = "host/host/wifi-direct", routing = PREVIEW_ON_BUDS, caller = previewCaller())

@Preview(name = "Connected, breaking up", widthDp = 411, heightDp = 891)
@Preview(name = "Connected, breaking up, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenPoorPreview() =
    PreviewCall(
        CallPhase.Connected,
        route = "srflx/srflx",
        stats = CallStats(localType = "srflx", remoteType = "srflx", networkType = "cellular"),
        quality = Quality(QualityLevel.POOR, QualityIssue.HEARING_BREAKS),
        caller = previewCaller(),
        statsShown = false,
    )

// GitHub #62: a name that wraps, the quality note and the caller's card, on a Galaxy Note20's height under its bars.
@Preview(name = "Connected, long name, caller context", widthDp = 411, heightDp = 810)
@Composable
fun CallScreenLongNameCallerPreview() =
    PreviewCall(
        CallPhase.Connected,
        name = "Norbert (KindlyAbleSummit)",
        route = "host/host/wifi-direct",
        quality = Quality(QualityLevel.POOR, QualityIssue.NOT_HEARING),
        caller = previewCaller(),
        statsShown = false,
    )

@Preview(name = "Connected, relayed, diagnostics", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenRelayDiagnosticsPreview() =
    PreviewCall(
        CallPhase.Connected,
        route = "relay/srflx",
        quality = Quality(QualityLevel.FAIR, QualityIssue.HEARD_BREAKS),
        stats =
            CallStats(
                localType = "relay",
                remoteType = "srflx",
                protocol = "udp",
                relayProtocol = "udp",
                networkType = "wifi",
                codec = "opus",
                clockRate = 48_000,
                channels = 2,
                fec = true,
                rttMs = 81.0,
                jitterMs = 6.4,
                lossPercent = 0.8,
                recentLossPercent = 0.0,
                sentLossPercent = 4.3,
                sendKbps = 33.1,
                receiveKbps = 32.4,
                jitterBufferMs = 62.0,
                relayHost = "stun.lab.lax.spool.getknit.app",
                relays = "tcp 4, tls 2, udp 5",
                prefer = "wifi",
                localCandidates = 14,
                remoteCandidates = 6,
                pairs =
                    listOf(
                        PairInfo(true, "relay", "srflx", "udp", "udp", "wifi", 81.0),
                        PairInfo(false, "srflx", "srflx", "udp", null, "wifi", 96.0),
                        PairInfo(false, "srflx", "srflx", "udp", null, "cellular", 171.0),
                    ),
                pendingPairs = 9,
            ),
    )

@Preview(name = "Connected, diagnostics", widthDp = 411, heightDp = 891)
@Preview(name = "Connected, diagnostics, small", widthDp = 360, heightDp = 640)
@Preview(name = "Connected, diagnostics, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenDiagnosticsPreview() =
    PreviewCall(
        CallPhase.Connected,
        route = "host/host/wifi-direct",
        stats =
            CallStats(
                localType = "host",
                remoteType = "host",
                protocol = "udp",
                networkType = "ethernet",
                wifiDirect = true,
                codec = "opus",
                clockRate = 48_000,
                channels = 2,
                fec = true,
                rttMs = 4.2,
                jitterMs = 1.8,
                lossPercent = 0.0,
                sendKbps = 33.6,
                receiveKbps = 32.9,
                jitterBufferMs = 41.0,
                dtlsVersion = "1.2",
                dtlsCipher = "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
                srtpCipher = "AEAD_AES_256_GCM",
                localCandidates = 5,
                remoteCandidates = 4,
            ),
    )

@Preview(name = "Calling, unreachable", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenUnreachablePreview() = PreviewCall(CallPhase.Calling, unreachable = true)

@Preview(name = "Ended", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenEndedPreview() = PreviewCall(CallPhase.Ended, reason = CallPayload.REASON_TIMEOUT)

@Preview(name = "Reconnecting", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenReconnectingPreview() = PreviewCall(CallPhase.Reconnecting, route = "relay/srflx", caller = previewCaller())

@Preview(name = "Dropped", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenDroppedPreview() = PreviewCall(CallPhase.Ended, reason = CallPayload.REASON_NO_ROUTE, connected = true)

@Preview(name = "Walkie, degraded", widthDp = 411, heightDp = 891)
@Preview(name = "Walkie, degraded, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenWalkiePreview() = PreviewCall(CallPhase.Connected, walkie = true, degraded = true, talk = Talk.Recording(4_200, 0.6f))

// Hands-free armed (C-3.11-11), nothing being said: the next voice opens a burst.
@Preview(name = "Walkie, hands-free listening", widthDp = 411, heightDp = 891)
@Preview(name = "Walkie, hands-free listening, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenWalkieHandsFreePreview() = PreviewCall(CallPhase.Connected, walkie = true, handsFree = true, talk = Talk.Listening())

// Hands-free, the voice sending a burst.
@Preview(name = "Walkie, hands-free talking", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenWalkieHandsFreeTalkingPreview() =
    PreviewCall(CallPhase.Connected, walkie = true, handsFree = true, talk = Talk.Recording(2_400, 0.5f))

// The walkie's audio on a Bluetooth headset (#362): the note offers the loudspeaker.
@Preview(name = "Walkie, on a Bluetooth headset", widthDp = 411, heightDp = 891)
@Preview(name = "Walkie, on a Bluetooth headset, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenWalkieHeadsetPreview() = PreviewCall(CallPhase.Connected, walkie = true, routing = PREVIEW_ON_BUDS)

@Preview(name = "Walkie, not linked", widthDp = 411, heightDp = 891)
@Preview(name = "Walkie, not linked, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenWalkieUnlinkedPreview() = PreviewCall(CallPhase.Connected, walkie = true, link = TalkLink.NONE)

@Preview(name = "Walkie, through the mesh", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenWalkieMeshPreview() = PreviewCall(CallPhase.Connected, walkie = true, link = TalkLink.MESH)

@Preview(name = "Walkie, over a direct link", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenWalkieDirectLinkPreview() = PreviewCall(CallPhase.Connected, walkie = true, link = TalkLink.DIRECT_LINK)

// A field report on 2.14.0-alpha.0 (a 360 dp phone, a long language): a long name, the link notice and a burst coming in wrap
// to two and three lines each, and the controls must still keep their whole height; the face is what gives way.
@Preview(name = "Walkie, long name, hearing, small", widthDp = 360, heightDp = 640)
@Composable
fun CallScreenWalkieCrowdedPreview() =
    PreviewCall(
        CallPhase.Connected,
        name = "Maximiliano Fernández Castellanos",
        walkie = true,
        link = TalkLink.DIRECT_LINK,
        talk = Talk.Hearing,
    )

// A group mesh call: the group's name over who is in it, one of them talking.
@Preview(name = "Walkie, group", widthDp = 411, heightDp = 891)
@Preview(name = "Walkie, group, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenWalkieGroupPreview() =
    PreviewCall(
        CallPhase.Connected,
        name = "Trail crew",
        walkie = true,
        link = TalkLink.DIRECT,
        talk = Talk.Hearing,
        group = PREVIEW_GROUP,
        participants = PREVIEW_PARTICIPANTS,
        speaking = "Grace",
    )

// A group mesh call with no member in radio range, on a small phone: the notice speaks of the group, not of its title.
@Preview(name = "Walkie, group, not linked, small", widthDp = 360, heightDp = 640)
@Composable
fun CallScreenWalkieGroupUnlinkedPreview() =
    PreviewCall(
        CallPhase.Connected,
        name = "Lucía & Maximiliano Fernández Castellanos",
        walkie = true,
        link = TalkLink.NONE,
        group = PREVIEW_GROUP,
        participants = PREVIEW_PARTICIPANTS.take(1),
    )

// A group mesh call with the transcript's offer up, no member in radio range, on a small phone: the strip, the notice
// and the controls leave the card no room, so it is one line that opens it in a sheet.
@Preview(name = "Walkie, group, transcript, small", widthDp = 360, heightDp = 640)
@Composable
fun CallScreenWalkieGroupTranscriptPreview() =
    PreviewCall(
        CallPhase.Connected,
        name = "Trail crew",
        walkie = true,
        link = TalkLink.NONE,
        group = PREVIEW_GROUP,
        participants = PREVIEW_PARTICIPANTS,
        transcript =
            TranscriptUi(
                lines = listOf(TranscriptLine(0, PREVIEW_NOW - 12_000, TranscriptLine.State.NoModel)),
                model = SttModelState.Absent,
                modelBytes = PREVIEW_MODEL_BYTES,
                metered = false,
            ),
    )

// A group mesh call reaching its members through other phones.
@Preview(name = "Walkie, group, through the mesh", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenWalkieGroupMeshPreview() =
    PreviewCall(
        CallPhase.Connected,
        name = "Trail crew",
        walkie = true,
        link = TalkLink.MESH,
        group = PREVIEW_GROUP,
        participants = PREVIEW_PARTICIPANTS,
    )

// A group mesh call on relays that carry calls only for ticket holders, with nobody in it holding one and no member in
// radio range, on a small phone: the relay notice stands in for "no radio link yet" (C-3.15-21).
@Preview(name = "Walkie, group, relay gap, nobody in range, small", widthDp = 360, heightDp = 640)
@Composable
fun CallScreenWalkieGroupRelayLockedPreview() =
    PreviewCall(
        CallPhase.Connected,
        name = "Lucía & Maximiliano Fernández Castellanos",
        walkie = true,
        link = TalkLink.NONE,
        relayGap = GroupRelayGap.LOCKED,
        group = PREVIEW_GROUP,
        participants = PREVIEW_PARTICIPANTS.take(1),
    )

// The same relays with some members in radio range: the call reaches them, and the notice says the rest hear nothing.
@Preview(name = "Walkie, group, relay gap, some in range", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenWalkieGroupRelayGapInRangePreview() =
    PreviewCall(
        CallPhase.Connected,
        name = "Trail crew",
        walkie = true,
        link = TalkLink.DIRECT,
        relayGap = GroupRelayGap.LOCKED,
        group = PREVIEW_GROUP,
        participants = PREVIEW_PARTICIPANTS.take(3),
    )

@Preview(name = "Walkie, diagnostics", widthDp = 411, heightDp = 891)
@Preview(name = "Walkie, diagnostics, small", widthDp = 360, heightDp = 640)
@Preview(name = "Walkie, diagnostics, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenWalkieDiagnosticsPreview() =
    PreviewCall(
        CallPhase.Connected,
        walkie = true,
        link = TalkLink.DIRECT,
        walkieStats =
            WalkieStats(
                transitMs = 148.0,
                jitterMs = 22.4,
                lossPercent = 2.4,
                sentLossPercent = 4.8,
                sendKbps = 11.9,
                receiveKbps = 11.8,
                bufferMs = 412.0,
                handMs = 9.0,
                frameOut = 712,
                frameIn = 708,
                chunksOut = 42,
                chunksIn = 81,
                chunksLost = 1,
                chunksUnheard = 2,
                burstsOut = 3,
                burstsIn = 6,
                burstsCutShort = 1,
                gaps = 2,
                gapMs = 1_640,
                path = "Bluetooth Coded · direct",
            ),
    )

@Preview(name = "Walkie, transcript", widthDp = 411, heightDp = 891)
@Preview(name = "Walkie, transcript, small", widthDp = 360, heightDp = 640)
@Preview(name = "Walkie, transcript, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenWalkieTranscriptPreview() =
    PreviewCall(
        CallPhase.Connected,
        walkie = true,
        link = TalkLink.DIRECT,
        talk = Talk.Hearing,
        transcript =
            TranscriptUi(
                lines =
                    listOf(
                        TranscriptLine(0, PREVIEW_NOW - 64_000, TranscriptLine.State.Text("Are you at the north gate yet?")),
                        TranscriptLine(0, PREVIEW_NOW - 52_000, TranscriptLine.State.Text("Almost, I'm by the food trucks."), mine = true),
                        TranscriptLine(1, PREVIEW_NOW - 41_000, TranscriptLine.State.NoSpeech),
                        TranscriptLine(
                            2,
                            PREVIEW_NOW - 22_000,
                            TranscriptLine.State.Text("Okay. I'll wait by the food trucks, the blue one with the long line."),
                        ),
                        TranscriptLine(3, PREVIEW_NOW - 4_000, TranscriptLine.State.Listening),
                    ),
                model = SttModelState.Ready,
                modelBytes = PREVIEW_MODEL_BYTES,
                metered = false,
            ),
    )

@Preview(name = "Walkie, transcript, no model", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenWalkieTranscriptNoModelPreview() =
    PreviewCall(
        CallPhase.Connected,
        walkie = true,
        link = TalkLink.MESH,
        transcript =
            TranscriptUi(
                lines = listOf(TranscriptLine(0, PREVIEW_NOW - 12_000, TranscriptLine.State.NoModel)),
                model = SttModelState.Absent,
                modelBytes = PREVIEW_MODEL_BYTES,
                metered = true,
            ),
    )

@Preview(name = "Walkie, transcript, downloading", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenWalkieTranscriptDownloadingPreview() =
    PreviewCall(
        CallPhase.Connected,
        walkie = true,
        link = TalkLink.DIRECT,
        transcript =
            TranscriptUi(
                lines = emptyList(),
                model = SttModelState.Downloading(17_400_000, PREVIEW_MODEL_BYTES),
                modelBytes = PREVIEW_MODEL_BYTES,
                metered = false,
            ),
    )

@Preview(name = "Live, captions", widthDp = 411, heightDp = 891)
@Preview(name = "Live, captions, small", widthDp = 360, heightDp = 640)
@Preview(name = "Live, captions, dark", widthDp = 411, heightDp = 891, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun CallScreenCaptionsPreview() =
    PreviewCall(
        CallPhase.Connected,
        route = "srflx/srflx",
        routing = PREVIEW_ON_SPEAKER,
        captions =
            CaptionsUi(
                Captions(
                    listOf(
                        TranscriptLine(0, PREVIEW_NOW - 40_000, TranscriptLine.State.Text("Hey, can you hear me now?")),
                        TranscriptLine(1, PREVIEW_NOW - 31_000, TranscriptLine.State.Text("I'm at the north gate, by the food trucks.")),
                        TranscriptLine(
                            2,
                            PREVIEW_NOW - 6_000,
                            TranscriptLine.State.Listening,
                            settled = "The blue one with the long line.",
                            live = "I'll wait here until",
                        ),
                    ),
                ),
                SttModelState.Ready,
                PREVIEW_MODEL_BYTES,
                metered = false,
            ),
    )

@Preview(name = "Live, captions off", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenCaptionsOffPreview() =
    PreviewCall(
        CallPhase.Connected,
        route = "relay/srflx",
        caller = previewCaller(),
        captions = CaptionsUi(Captions(), SttModelState.Ready, PREVIEW_MODEL_BYTES, metered = false),
        captionsOn = false,
    )

@Preview(name = "Live, captions, earpiece", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenCaptionsEarpiecePreview() =
    PreviewCall(
        CallPhase.Connected,
        route = "relay/srflx",
        captions = CaptionsUi(Captions(), SttModelState.Ready, PREVIEW_MODEL_BYTES, metered = false, earpiece = true),
    )

@Preview(name = "Live, captions, no model", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenCaptionsNoModelPreview() =
    PreviewCall(
        CallPhase.Connected,
        route = "relay/srflx",
        captions = CaptionsUi(Captions(), SttModelState.Absent, PREVIEW_MODEL_BYTES, metered = true, earpiece = true),
    )

@Preview(name = "Live, captions, behind", widthDp = 411, heightDp = 891)
@Composable
fun CallScreenCaptionsBehindPreview() =
    PreviewCall(
        CallPhase.Connected,
        route = "srflx/srflx",
        routing = PREVIEW_ON_SPEAKER,
        captions =
            CaptionsUi(
                Captions(
                    listOf(TranscriptLine(0, PREVIEW_NOW - 20_000, TranscriptLine.State.Text("So the plan is still on for Saturday?"))),
                    CaptionStatus.BEHIND,
                ),
                SttModelState.Ready,
                PREVIEW_MODEL_BYTES,
                metered = false,
            ),
    )

private const val PREVIEW_MODEL_BYTES = 142_315_154L
