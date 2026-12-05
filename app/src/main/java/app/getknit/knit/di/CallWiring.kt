package app.getknit.knit.di

import android.os.Build
import android.util.Log
import androidx.compose.runtime.Composable
import app.getknit.knit.BuildConfig
import app.getknit.knit.call.ActiveCalls
import app.getknit.knit.call.CallAudioRoute
import app.getknit.knit.call.CallCaptioner
import app.getknit.knit.call.CallControl
import app.getknit.knit.call.CallDirect
import app.getknit.knit.call.CallLog
import app.getknit.knit.call.CallManager
import app.getknit.knit.call.CallMedia
import app.getknit.knit.call.CallMediaSampler
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.CallReach
import app.getknit.knit.call.CallReachRule
import app.getknit.knit.call.CallSignals
import app.getknit.knit.call.CallTimings
import app.getknit.knit.call.CallTone
import app.getknit.knit.call.CallToneSync
import app.getknit.knit.call.CallWalkie
import app.getknit.knit.call.CaptureHealth
import app.getknit.knit.call.CaptureJournal
import app.getknit.knit.call.CustomIce
import app.getknit.knit.call.DirectCallPath
import app.getknit.knit.call.GroupCallLog
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupCallUpkeep
import app.getknit.knit.call.GroupLane
import app.getknit.knit.call.GroupLaneController
import app.getknit.knit.call.GroupLaneMesh
import app.getknit.knit.call.GroupLaneSecurity
import app.getknit.knit.call.GroupLaneTicket
import app.getknit.knit.call.GroupRelayGap
import app.getknit.knit.call.IceProbe
import app.getknit.knit.call.LaneFitness
import app.getknit.knit.call.OverridingTurnSource
import app.getknit.knit.call.SystemCallSync
import app.getknit.knit.call.SystemCalls
import app.getknit.knit.call.TalkCue
import app.getknit.knit.call.TalkLink
import app.getknit.knit.call.TonePlayer
import app.getknit.knit.call.TurnMeasure
import app.getknit.knit.call.TurnProbe
import app.getknit.knit.call.TurnRanking
import app.getknit.knit.call.TurnSource
import app.getknit.knit.call.TurnTargets
import app.getknit.knit.call.VoiceNoteSpeech
import app.getknit.knit.call.VoiceNoteTranscriber
import app.getknit.knit.call.VoxSensitivity
import app.getknit.knit.call.WalkieRoute
import app.getknit.knit.call.WalkieTranscriber
import app.getknit.knit.call.beaconRound
import app.getknit.knit.call.castAsk
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.blob.BlobDao
import app.getknit.knit.data.message.MessageDao
import app.getknit.knit.data.relay.RelayStatusRepository
import app.getknit.knit.data.settings.CallIntake
import app.getknit.knit.data.settings.CallPreferenceStore
import app.getknit.knit.data.settings.CallTombStore
import app.getknit.knit.data.settings.CaptureStore
import app.getknit.knit.data.settings.IncomingCallStore
import app.getknit.knit.data.settings.OwnIceStore
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.data.settings.TranscriptStore
import app.getknit.knit.device.DeviceImage
import app.getknit.knit.fieldlog.FieldLog
import app.getknit.knit.fieldlog.FieldRecorder
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.BulkRoute
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.MeshManager
import app.getknit.knit.mesh.MeshTransport
import app.getknit.knit.mesh.crypto.AttachmentCrypto
import app.getknit.knit.mesh.crypto.b64d
import app.getknit.knit.mesh.indirectPeers
import app.getknit.knit.mesh.power.AppVisibility
import app.getknit.knit.mesh.power.PowerStateSource
import app.getknit.knit.mesh.protocol.GroupLaneInvite
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.spoolPresentPeers
import app.getknit.knit.moderation.ModelLoadGuard
import app.getknit.knit.moderation.modelGuardStamp
import app.getknit.knit.net.AndroidInternetGate
import app.getknit.knit.net.InternetGate
import app.getknit.knit.transfer.DirectWifiLease
import app.getknit.knit.ui.call.CallBarHost
import app.getknit.knit.ui.call.CallController
import app.getknit.knit.ui.call.CallFaces
import app.getknit.knit.ui.call.CallService
import app.getknit.knit.ui.call.GroupCallNotices
import app.getknit.knit.ui.call.GroupWalkieEntry
import app.getknit.knit.ui.call.TalkLinks
import app.getknit.knit.ui.call.TalkPath
import app.getknit.knit.ui.call.TalkPlayer
import app.getknit.knit.ui.call.TalkRecorder
import app.getknit.knit.ui.call.TelecomCalls
import app.getknit.knit.ui.call.ToneGeneratorPlayer
import app.getknit.knit.ui.call.UdpTurnProbe
import app.getknit.knit.ui.call.WalkieTalk
import app.getknit.knit.ui.call.WebRtcCallMedia
import app.getknit.knit.ui.call.groupCallTitle
import app.getknit.knit.ui.call.stt.MoonshineSpeech
import app.getknit.knit.ui.call.stt.SttDownloadService
import app.getknit.knit.ui.call.stt.SttKeytermFeed
import app.getknit.knit.ui.call.stt.SttModelStore
import app.getknit.knit.ui.call.stt.WalkieClipFiles
import app.getknit.knit.ui.callsettings.CallSettingsViewModel
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.scope.Scope
import org.koin.dsl.module

/**
 * Live calls (docs/VOICE_CALLS.md §3.5–3.10, ADR 2026-10.3tee): the one read of `BuildConfig.LIVE_CALLS` — on in every
 * build since 2.10.0-beta.0, `-PliveCalls=` overrides (ADR 2026-10.swvp). Off, [CallManager] gets
 * [CallMedia.None] and declines every live offer, no WebRTC media, Wi-Fi Direct leg, TURN source or capture watch is
 * built and the profile carries no `CAP_CALL`; the build packages no WebRTC either, so every class only the live graph
 * reaches is unreachable and R8 drops it.
 */
const val LIVE_CALLS_WIRED: Boolean = BuildConfig.LIVE_CALLS

/**
 * The walkie-talkie, a "mesh call" on screen (docs/VOICE_CALLS.md §3.11, ADR 2026-10.79yb): a call that streams
 * hold-to-talk bursts over the mesh. The one read of `BuildConfig.MESH_CALLS` — on in every build since 2.10.0-beta.0,
 * `-PmeshCalls=` overrides (ADR 2026-10.swvp). Off, [CallManager] gets [CallWalkie.None], no [WalkieTalk] is built and
 * the profile carries no `CAP_WALKIE`, so every call is a live one. It needs no live calls: its Opus is the platform's.
 */
const val WALKIE_WIRED: Boolean = BuildConfig.MESH_CALLS

/**
 * Voice calls of either kind: the call graph, its surfaces and core-telecom (every call, live or walkie, is a
 * self-managed Telecom call, §3.13). Off, [callModule] is null, nothing starts, no bar is drawn and the build packages
 * neither the call screen's manifest entries nor core-telecom (ADR 2026-10.3tee, the 2026-10-14 amendment).
 */
const val CALLS_WIRED: Boolean = LIVE_CALLS_WIRED || WALKIE_WIRED

/**
 * The capability bits this build's call kinds add to `Protocol.LOCAL_CAPABILITIES`: each kind's bit where that kind is
 * wired (ADR 2026-10.swvp), `CAP_CALL` meaning "takes a live call". `MeshManager` OR-s it into its profile; About shows it.
 */
val CALL_CAPABILITIES: Long
    get() =
        (if (LIVE_CALLS_WIRED) Protocol.CAP_CALL else 0L) or (if (WALKIE_WIRED) Protocol.CAP_WALKIE else 0L) or
            (if (GROUP_WALKIE_WIRED) Protocol.CAP_GROUP_WALKIE else 0L)

/**
 * Speech (docs/VOICE_CALLS.md C-3.11-9, C-3.7-5, ADR 2026-10.nz3g): the walkie's transcripts and a live call's
 * captions, from a model the user downloads. The one read of `BuildConfig.STT`, and only where a call kind is wired — a
 * transcript needs [WALKIE_WIRED], a caption [LIVE_CALLS_WIRED]. Off, no model store, speech runtime or feed is built,
 * the call screen shows no transcript, captions or CC button, and the build packages no Moonshine.
 */
const val STT_WIRED: Boolean = CALLS_WIRED && BuildConfig.STT

/**
 * The walkie transcript's own lines (C-3.11-9, ADR 2026-10.nz3g's amendment of 2026-10-28): each burst this phone speaks
 * transcribed from the microphone before the encoder and shown as a "You" line, beside the other phone's line for the
 * same burst. Debug builds only: it is a lab tool for telling what the codec cost from what the model gets wrong, and
 * it reads the audio before the codec, so it does not show what the peer heard. Off, the recorder has no tap and no
 * spoken burst is transcribed or saved as a clip. Not `const`, as [OWN_ICE_WIRED].
 */
val WALKIE_OWN_LINES: Boolean = STT_WIRED && BuildConfig.DEBUG

/**
 * The person's own STUN and TURN servers (§3.14, ADR 2026-10.mr88): debug builds only for now, and only with live calls.
 * Off, the Calls screen shows no server rows, Test or Save, the Settings row never names an own server, and every call
 * takes the spools' servers whatever [OwnIceStore] holds — [OverridingTurnSource] is not built. Not `const`:
 * `BuildConfig.DEBUG` is a `parseBoolean` AGP emits, which R8 folds but the compiler cannot.
 */
val OWN_ICE_WIRED: Boolean = LIVE_CALLS_WIRED && BuildConfig.DEBUG

/**
 * The group walkie, a "Mesh call" in a group thread (docs/VOICE_CALLS.md §3.15, ADR 2026-11.ry36): a group's open walkie
 * channel, announced by signed `gcall` beacons and carried in signed one-hop `gtalk` chunks. The one read of
 * `BuildConfig.GROUP_MESH_CALLS`, on in every build since 2.14.0-alpha.0 (`-PgroupMeshCalls=` overrides), and never
 * without the walkie. Off, no [GroupCallManager] is built, [CallManager] and [WalkieTalk] serve 1:1 calls alone, the
 * profile carries no `CAP_GROUP_WALKIE`, and the pipeline drops both frame types unread.
 */
const val GROUP_WALKIE_WIRED: Boolean = WALKIE_WIRED && BuildConfig.GROUP_MESH_CALLS

/**
 * A group mesh call's audio over a Wi-Fi Direct group one member hosts, with Bluetooth bridges for the members off it (ADR
 * 2026-12.fc65): debug-first (`BuildConfig.GROUP_LANE`) until its device trial passes. No capability bit of its own: the
 * group walkie's covers it.
 */
const val GROUP_LANE_WIRED: Boolean = GROUP_WALKIE_WIRED && BuildConfig.GROUP_LANE

/**
 * A group mesh call's frames cast through a spool into the group's own scope, for the members no radio reaches (ADR
 * 2026-12.f92p): debug-first (`BuildConfig.GROUP_CASTS`) until its device trial passes. Off, nothing of a group call is
 * cast and the cast set drops a group cast unread. No capability bit: an older build's cast set drops one too.
 */
const val GROUP_CASTS_WIRED: Boolean = GROUP_WALKIE_WIRED && BuildConfig.GROUP_CASTS

/** The Calls screen's route and Settings row: which incoming calls it takes, then its live rows and speech section. */
const val CALL_SETTINGS_WIRED: Boolean = CALLS_WIRED

/** The call graph, or null in a build without calls ([CALLS_WIRED]). */
fun callModule(): Module? = if (CALLS_WIRED) callGraph() else null

/**
 * [CallManager]'s seams are late-bound over [MeshManager], so building the graph builds nothing else — the mesh graph
 * is the service's to build, off the main thread (ADR 2026-09.vztn). The direct leg's radio lease is late-bound the
 * same way: it wraps the Wi-Fi Direct radio, which holds the mesh transport. Each kind's own definitions sit behind its
 * constant ([liveGraph], [walkieGraph], [speechGraph]), so a build without one never reaches its classes.
 */
private fun callGraph(): Module =
    module {
        // §3.13: every call, live or walkie, is a self-managed Telecom call, which owns its audio route. The peers are
        // late-bound, as the faces' are; the sync follows the manager's call from process start (startCallsIfWired).
        single {
            val context = androidContext()
            TelecomCalls(
                context,
                peers = { get() },
                scope = get<CoroutineScope>(),
                log = { line -> Log.i(TAG, line) },
                onAnswered = { CallService.startAnswered(context) },
                groupTitle = { groupId ->
                    if (GROUP_WALKIE_WIRED) groupCallTitle(context, get(), get(), groupId, get<Identity>().nodeId()) else null
                },
            )
        }
        single<SystemCalls> { get<TelecomCalls>() }
        // What the call surfaces follow and drive: the 1:1 call, or the group walkie's session where it is wired.
        single<CallControl> { if (GROUP_WALKIE_WIRED) ActiveCalls(get(), get(), get<CoroutineScope>()) else get<CallManager>() }
        single { SystemCallSync(calls = get(), system = get(), scope = get<CoroutineScope>(), log = { line -> Log.i(TAG, line) }) }
        // C-3.13-12 (ADR 2026-10.kw29): which microphone path a call, live or walkie, records from — the fallback on a
        // generic system image over an older vendor, or once a call here captured only zeros. Read from the store on the
        // app scope; until then, the image's own answer.
        single<CaptureJournal> { CaptureStore(get()) }
        single {
            CaptureHealth(
                journal = get(),
                stamp = modelGuardStamp(BuildConfig.VERSION_CODE, Build.FINGERPRINT.orEmpty()),
                genericImage = get<DeviceImage>().genericOnOlderVendor,
            ).also { health -> get<CoroutineScope>().launch { health.load() } }
        }
        if (LIVE_CALLS_WIRED) liveGraph()
        if (CALL_SETTINGS_WIRED) {
            viewModel {
                CallSettingsViewModel(
                    settings = get(),
                    ownIce = get(),
                    probe = if (OWN_ICE_WIRED) get<IceProbe>() else null,
                    stt = if (STT_WIRED) get<SttModelStore>() else null,
                    transcriptStore = if (STT_WIRED) get<TranscriptStore>() else null,
                    incoming = get(),
                    preference = get(),
                    walkie = WALKIE_WIRED,
                    live = LIVE_CALLS_WIRED,
                    relayTurn = get<RelayStatusRepository>().turnAvailable,
                )
            }
        }
        single { CallTombStore(get()) }
        single { IncomingCalls(get(), get<CoroutineScope>()) }
        single { callManager() }
        if (STT_WIRED) speechGraph()
        if (WALKIE_WIRED) walkieGraph()
        recordGraph()
    }

/**
 * The one [CallManager], over the mesh's sealed DMs and each kind's own seams. A demo build (`-PseedDemo`, debug only)
 * calls scripted peers over loopback instead, with media that moves no audio and no TURN or Wi-Fi Direct leg to raise
 * (di/DemoWiring); every other build gets null from those seams.
 */
private fun Scope.callManager(): CallManager {
    val demo = if (LIVE_CALLS_WIRED) demoCallMediaOrNull() else null
    val direct = if (LIVE_CALLS_WIRED && demo == null) get<DirectCallPath>() else CallDirect.None
    return CallManager(
        signals = demoCallSignalsOrNull() ?: CallSignals { peerId, payload -> get<MeshManager>().sendCallSignal(peerId, payload) },
        turn = if (LIVE_CALLS_WIRED && demo == null) get<TurnSource>() else TurnSource.None,
        media = demo ?: if (LIVE_CALLS_WIRED) get<CallMedia>() else CallMedia.None,
        scope = get<CoroutineScope>(),
        selfId = { get<Identity>().nodeId() },
        log = { Log.i(TAG, it) },
        direct = direct,
        walkie = if (WALKIE_WIRED) walkieRoute(direct) else CallWalkie.None,
        relayAll = if (LIVE_CALLS_WIRED) get<RelayAllCalls>().read else ({ true }),
        tombs = get<CallTombStore>(),
        reach = callReach(),
        takesIncoming = get<IncomingCalls>()::takes,
        networked = { get<AndroidInternetGate>().hasAnyNetwork() },
        field = fieldLog(),
        ranking = if (LIVE_CALLS_WIRED) get<TurnRanking>() else TurnRanking(),
        busyElsewhere = groupBusy(),
        groupAdmit = groupAdmit(),
    )
}

// The group walkie's group frame and key beacon (GROUP_WALKIE_WIRED), under this phone's talk key for the session.
private fun Scope.groupSend(): suspend (String, ByteArray) -> Int? =
    if (GROUP_WALKIE_WIRED) {
        { sid, chunk ->
            val calls = get<GroupCallManager>()
            calls.ownKey()?.let { get<MeshManager>().sendGroupTalk(sid, it, chunk, calls.castAsk()) }
        }
    } else {
        { _, _ -> null }
    }

// A session's LEAVE beacon (`MeshManager.sendGroupCallLeave`), for the session left.
private fun Scope.groupLeave(): suspend (String, String, Int) -> Boolean =
    if (GROUP_WALKIE_WIRED) {
        { groupId, sid, kid -> get<MeshManager>().sendGroupCallLeave(groupId, sid, kid, get<GroupCallManager>().castAsk()) }
    } else {
        { _, _, _ -> false }
    }

// One round of a session's beacon loop (`beaconRound`): the group HERE, then the pairwise HEREs the call layer owes
// members who came back past its rekey budget (ADR 2026-11.ry36's amendment of 2026-11-27).
private fun Scope.groupBeacon(): suspend (String, String) -> Boolean =
    if (GROUP_WALKIE_WIRED) {
        { groupId, sid ->
            val mesh = get<MeshManager>()
            val calls = get<GroupCallManager>()
            calls
                .beaconRound(
                    groupId,
                    sid,
                    sendHere = { key -> mesh.sendGroupTalkKey(groupId, sid, key, calls.castAsk()) },
                    sendPairwise = { member, key, owed -> mesh.sendGroupTalkKeyTo(groupId, sid, member, key, owed) },
                ).also { if (GROUP_LANE_WIRED) getOrNull<GroupLaneController>()?.onHereSent() }
        }
    } else {
        { _, _ -> false }
    }

// The group walkie's seams into CallManager (GROUP_WALKIE_WIRED): a session holds the phone, and a member's group frames
// reach it. Each a no-op in a build without it, so R8 drops the group walkie.
private fun Scope.groupBusy(): () -> Boolean = if (GROUP_WALKIE_WIRED) ({ get<GroupCallManager>().state.value != null }) else ({ false })

private fun Scope.groupAdmit(): (String, Int, Int, Int, Int, Long) -> String? =
    if (GROUP_WALKIE_WIRED) {
        { sender, kid, tag, b, q, sentAt -> get<GroupCallManager>().admit(sender, kid, tag, b, q, sentAt) }
    } else {
        { _, _, _, _, _, _ -> null }
    }

/** What every call leaves behind and rings with, of either kind: its line in the thread, its faces, its alerting. */
private fun Module.recordGraph() {
    // §3.12: each call's line in its thread. The repository is resolved at the first record, not here.
    single {
        CallLog(
            calls = get(),
            messages = { get<MessageRepository>() },
            selfId = { get<Identity>().nodeId() },
            scope = get<CoroutineScope>(),
            log = { line -> Log.i(TAG, line) },
        )
    }
    single {
        CallFaces(
            androidContext(),
            peers = { get() },
            blobs = { get() },
            theme = { get() },
            groups = if (GROUP_WALKIE_WIRED) ({ get() }) else null,
            identity = { get() },
        )
    }
    single {
        val calls = get<CallManager>()
        CallController(
            context = androidContext(),
            calls = calls.state,
            missedCalls = calls.missed,
            scope = get<CoroutineScope>(),
            faceOf = get<CallFaces>()::of,
            alertMs = CallTimings().alertMs,
        )
    }
}

/**
 * C-3.3-7's two switches, held as a state on the app scope for [CallManager] to read as an offer lands. Until the
 * store's first read they read as on, the default: a wanted call is never refused for a read still in flight.
 */
private class IncomingCalls(
    store: IncomingCallStore,
    scope: CoroutineScope,
) {
    private val intake = store.intake.stateIn(scope, SharingStarted.Eagerly, CallIntake())

    fun takes(walkie: Boolean): Boolean = intake.value.takes(walkie)
}

/** C-3.7-3's "Relay all calls", held as a state on the app scope for [CallManager] to read as each call opens its media. */
private class RelayAllCalls(
    val read: () -> Boolean,
)

/** A live call's media and paths (§3.5–3.10): WebRTC, the Wi-Fi Direct leg, the capture watch and the ICE servers. */
@Suppress("LongMethod") // the live call's whole graph in one place, a definition per seam, as the other wiring files keep theirs
private fun Module.liveGraph() {
    // C-3.13-14: the caller's ringback, busy and end tones, which the system plays none of for a self-managed call.
    single {
        val scope = get<CoroutineScope>()
        CallToneSync(calls = get(), player = ToneGeneratorPlayer(scope, log = { line -> Log.w(TAG, line) }), scope = scope)
    }
    // §3.10 (ADR 2026-10.kxnw): a call between neighbours rides a Wi-Fi Direct group, on the radio the transfer
    // shares through one lease. "Directly linked" is the transfer's own gate, a mesh neighbour now.
    single {
        // Read synchronously by `canJoin`, so held as a state on the app scope from the first call on.
        val directOff = get<SettingsStore>().debugDirectCallsOff.stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, false)
        DirectCallPath(
            leaseOf = { get<DirectWifiLease>() },
            scope = get<CoroutineScope>(),
            nearby = { id -> get<MeshController>().neighbors.value.any { it.nodeId == id } },
            capable = { id -> (get<PeerRepository>().find(id)?.capabilities ?: 0L) and Protocol.CAP_DIRECT_TRANSFER != 0L },
            // API 29-32 refuses Wi-Fi Direct to an app off screen; 33+ gates it on NEARBY_WIFI_DEVICES alone.
            mayJoinWhileRinging = { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || get<AppVisibility>().visible.value },
            enabled = { !directOff.value },
            log = { line -> Log.i(TAG, line) },
            field = fieldLog(),
        )
    }
    single {
        WebRtcCallMedia(
            androidContext(),
            get<CoroutineScope>(),
            link = get<DirectCallPath>().link,
            capture = get(),
            log = { line -> Log.i(TAG, line) },
            // C-3.7-5: a live call's captions, where speech is wired.
            captions = if (STT_WIRED) get<CallCaptioner>() else null,
            field = fieldLog(),
        )
    }
    // The call screen reads the media's stats itself (its diagnostics card); the manager sees only the seam.
    single<CallMedia> { get<WebRtcCallMedia>() }
    // The field log's readings of a live call's media (ADR 2026-10.a239's amendment), on the media's second reader.
    single {
        CallMediaSampler(
            calls = get<CallManager>().state,
            read = { reconnecting -> get<WebRtcCallMedia>().fieldSample(reconnecting) },
            field = fieldLog(),
            scope = get<CoroutineScope>(),
            log = { line -> Log.i(TAG, line) },
        )
    }
    // C-7.6-51 to C-7.6-54: the ranking of the TURN servers the spools name, measured by STUN Binding on every network
    // change and every new name a hello brings, and never while a call is being set up.
    single { TurnRanking() }
    single { TurnTargets() }
    single<TurnProbe> { UdpTurnProbe(get<AndroidInternetGate>()) }
    single {
        val scope = get<CoroutineScope>()
        val settingUp =
            get<CallManager>()
                .state
                .map { call -> call?.phase in SETTING_UP }
                .stateIn(scope, SharingStarted.Eagerly, false)
        TurnMeasure(
            ranking = get(),
            probe = get(),
            targets = get<TurnTargets>().hosts,
            routeChanges = get<InternetGate>().routeChanges,
            callWaiting = settingUp,
            scope = scope,
            log = { line -> Log.i(TAG, line) },
        )
    }
    // The Calls screen's Test (C-3.14-5): the same factory, and refused while a call holds it.
    if (OWN_ICE_WIRED) single<IceProbe> { get<WebRtcCallMedia>() }
    single {
        // C-3.7-3's "Relay all calls", read as each call opens its media. Until the store's first read lands it
        // reads as on: a call in that instant goes through TURN rather than showing the peer an address it hides.
        val relayAll =
            get<SettingsStore>()
                .callsRelayAll
                .map<Boolean, Boolean?> { on -> on }
                .stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, null)
        RelayAllCalls { relayAll.value ?: true }
    }
    single<TurnSource> {
        val spool =
            object : TurnSource {
                override suspend fun turnServers(peerId: String) = get<MeshManager>().turnServers(peerId)

                override suspend fun turnServers(
                    peerId: String,
                    pick: (List<String>) -> String?,
                ) = get<MeshManager>().turnServers(peerId, pick)

                override suspend fun turnServerFor(
                    peerId: String,
                    entry: String,
                ) = get<MeshManager>().turnServerFor(peerId, entry)

                override fun stunUrls() = get<MeshManager>().stunUrls()

                override fun turnAvailable() = get<MeshManager>().turnAvailable()
            }
        if (!OWN_ICE_WIRED) return@single spool
        // §3.14 (ADR 2026-10.mr88): the person's own servers, each kind replacing the spools'. Until the store's
        // first read lands they read as none, so that instant's call asks the spools as it always did.
        val ownIce =
            get<OwnIceStore>()
                .ownIce
                .map { ice -> ice.effective() }
                .stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, CustomIce.NONE)
        OverridingTurnSource(custom = { ownIce.value }, spool = spool)
    }
}

/**
 * The speech model (C-3.11-9, C-3.7-5): one the user downloads, writing out the walkie's bursts ([WALKIE_WIRED]) and a
 * live call's peer ([LIVE_CALLS_WIRED]) as they play.
 */
@Suppress("LongMethod") // the speech graph in one place, a definition per seam, as the other wiring files keep theirs
private fun Module.speechGraph() {
    single { TranscriptStore(get()) }
    single {
        SttModelStore(
            androidContext(),
            get<AndroidInternetGate>(),
            get<CoroutineScope>(),
            keepAlive = { SttDownloadService.start(androidContext()) },
            log = { line -> Log.i(TAG, line) },
        )
    }
    single { MoonshineSpeech(get<SttModelStore>(), get<ModelLoadGuard>(), get<CoroutineScope>(), log = { line -> Log.i(TAG, line) }) }
    // The names a call is likely to carry, for the model to listen for: read as a call begins, never logged.
    single {
        SttKeytermFeed(
            calls = get<CallManager>().state,
            speech = get(),
            peers = get(),
            groups = get(),
            messages = get(),
            settings = get(),
            scope = get<CoroutineScope>(),
            log = { line -> Log.i(TAG, line) },
        )
    }
    if (LIVE_CALLS_WIRED) {
        single {
            // A live call's captions (C-3.7-5): the Calls screen's switch and the call screen's CC button, both on.
            val store = get<TranscriptStore>()
            val on =
                combine(store.enabled, store.liveCaptions) { enabled, live -> enabled && live }
                    .stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, false)
            CallCaptioner(
                speech = get<MoonshineSpeech>(),
                ready = { get<SttModelStore>().paths() != null },
                scope = get<CoroutineScope>(),
                enabled = { on.value },
                // One model call at a time, in the order the audio came, off the media's audio thread.
                dispatcher = Dispatchers.Default.limitedParallelism(1),
                log = { line -> Log.i(TAG, line) },
            )
        }
    }
    // A chat voice note's text, on the person's tap (ADR 2026-10.am8d): the walkie's model over the note's held bytes,
    // decoded to 16 kHz mono, the text kept on every row naming the note. A call comes first.
    single {
        val blobs = get<BlobDao>()
        val messages = get<MessageDao>()
        val calls = get<CallManager>()
        VoiceNoteTranscriber(
            speech = get<MoonshineSpeech>(),
            pcm = { hash, key ->
                val raw = blobs.bytes(hash)
                val audio = if (raw == null || key == null) raw else AttachmentCrypto.open(raw, b64d(key))
                audio?.let { VoiceAudio.speechPcm(it) }
            },
            save = messages::setVoiceTranscript,
            callActive = { calls.state.value?.let { it.phase != CallPhase.Ended } == true },
            scope = get<CoroutineScope>(),
            dispatcher = Dispatchers.Default.limitedParallelism(1),
            log = { line -> Log.i(TAG, line) },
        )
    }
    single<VoiceNoteSpeech> {
        val store = get<SttModelStore>()
        val transcriber = get<VoiceNoteTranscriber>()
        val switch = get<TranscriptStore>().enabled
        object : VoiceNoteSpeech {
            override val enabled = switch
            override val model = store.state
            override val notes = transcriber.state
            override val modelBytes = store.model.bytes

            override fun metered() = store.metered()

            override fun transcribe(
                hash: String,
                key: String?,
            ) = transcriber.transcribe(hash, key)

            override fun download() = store.download()
        }
    }
    if (WALKIE_WIRED) {
        // A debug build's lab switch, off by default (`SettingsStore.debugWalkieClips`): each burst's audio and line.
        single {
            WalkieClipFiles(
                androidContext(),
                get<CoroutineScope>(),
                switch = get<SettingsStore>().debugWalkieClips.stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, false),
                about = { line ->
                    mapOf(
                        "model" to get<SttModelStore>().model.id,
                        "lines" to get<MoonshineSpeech>().lines.name.lowercase(),
                        "call" to get<CallManager>().state.value?.id,
                        "suppressor" to if (line.mine) get<TalkRecorder>().suppressor else null,
                        "source" to if (line.mine) get<TalkRecorder>().lastSource else null,
                        "gain" to if (line.mine) get<TalkRecorder>().applyGain else null,
                    )
                },
                log = { line -> Log.i(TAG, line) },
            )
        }
        single {
            // The Calls screen's "Walkie transcripts" switch, on by default, read as each burst begins.
            val on = get<TranscriptStore>().enabled.stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, true)
            WalkieTranscriber(
                speech = get<MoonshineSpeech>(),
                ready = { get<SttModelStore>().paths() != null },
                scope = get<CoroutineScope>(),
                enabled = { on.value },
                // One model call at a time, in the order the audio came, off the player's and the recorder's threads.
                dispatcher = Dispatchers.Default.limitedParallelism(1),
                log = { line -> Log.i(TAG, line) },
                clips = get<WalkieClipFiles>(),
            )
        }
    }
}

/**
 * The group walkie (ADR 2026-11.ry36, `GROUP_WALKIE_WIRED`): its session manager, the way a group joins it, the upkeep
 * of each session left and of time passing, and the heads-up for a call this phone is not in.
 */
private fun Module.groupWalkieGraph() {
    single {
        GroupCallManager(
            enabled = true,
            // One call at a time: a 1:1 call that has not ended holds the phone.
            busyElsewhere = {
                get<CallManager>()
                    .state.value
                    ?.phase
                    ?.let { it != CallPhase.Ended } == true
            },
            log = { line -> Log.i(TAG, line) },
        )
    }
    // The group chat's Mesh call button, its band and the debug bridge join a group's call through it.
    single {
        GroupWalkieEntry(
            androidContext(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get<CoroutineScope>(),
            sendLeave = groupLeave(),
            log = get(),
        )
    }
    // Each session left: its LEAVE; and time passing for the offers.
    single {
        GroupCallUpkeep(
            calls = get(),
            sendLeave = groupLeave(),
            scope = get<CoroutineScope>(),
            log = { line -> Log.i(TAG, line) },
        )
    }
    // Each call's card in its group's thread, from its first sight to its end (ADR 2026-11.ry36's amendment of 2026-12-01).
    single {
        GroupCallLog(
            calls = get(),
            // Inserted once, then rewritten in place, so a card the person deleted, or a thread they left or deleted, is
            // never brought back; and only into a group this phone holds and has not left.
            save = { row ->
                val entity = row.record.toEntity(row.groupId, get<Identity>().nodeId(), startedAt = row.startedAt)
                if (row.first) get<MessageRepository>().saveIfAbsent(entity) else get<MessageRepository>().updateBody(entity)
            },
            held = { groupId -> get<GroupRepository>().find(groupId)?.takeIf { !it.left } != null },
            selfId = { get<Identity>().nodeId() },
            scope = get<CoroutineScope>(),
            log = { line -> Log.i(TAG, line) },
        )
    }
    if (GROUP_LANE_WIRED) groupLaneGraph()
    // The heads-up for a group's call this phone is not in: notify, never ring.
    single {
        GroupCallNotices(androidContext(), get(), get(), get(), get(), { get() }, get(), get(), get<CoroutineScope>())
    }
}

/** The walkie's audio and its streaming over the mesh (§3.11); each tap feeds the transcript where speech is wired. */
private fun Module.walkieGraph() {
    if (GROUP_WALKIE_WIRED) groupWalkieGraph()
    single { TalkPlayer(tap = if (STT_WIRED) get<WalkieTranscriber>() else null) }
    single {
        TalkRecorder(
            get<CoroutineScope>(),
            tap = if (WALKIE_OWN_LINES) get<WalkieTranscriber>().mic else null,
            // The phone's microphone follows the live call's profile, and a dead call path teaches it (C-3.11-5).
            capture = get(),
            muted = { get<CallControl>().state.value?.muted == true },
        )
    }
    single {
        // The Calls screen's "Hands-free sensitivity" (C-3.11-11), read at every frame the armed microphone hears.
        val voxSensitivity =
            get<CallPreferenceStore>().voxSensitivity.stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, VoxSensitivity.DEFAULT)
        WalkieTalk(
            calls = get(),
            recorder = get(),
            player = get(),
            send =
                demoTalkSendOrNull()
                    ?: { peerId, chunk, peerTicketed, castToo -> get<MeshManager>().sendCallTalk(peerId, chunk, peerTicketed, castToo) },
            links = talkLinks(),
            scope = get<CoroutineScope>(),
            log = { line -> Log.i(TAG, line) },
            // A burst is spoken into the headset that has the call (§3.13), else the phone's own microphone.
            headset = {
                get<SystemCallSync>()
                    .routing.value
                    ?.current
                    ?.headset == true
            },
            transcript = if (STT_WIRED) get<WalkieTranscriber>() else null,
            field = fieldLog(),
            cue = walkieCue(ToneGeneratorPlayer(get<CoroutineScope>(), log = { line -> Log.w(TAG, line) })),
            sensitivity = voxSensitivity.let { flow -> { flow.value } },
            groups = if (GROUP_WALKIE_WIRED) get<GroupCallManager>() else null,
            groupSend = groupSend(),
            beacon = groupBeacon(),
        )
    }
}

/**
 * The tone a spoken burst ends with (C-3.11-5): none when the user lets go or the voice ends it (C-3.11-11), two beeps
 * when it ran to its limit.
 */
private fun walkieCue(tones: TonePlayer): (TalkCue) -> Unit = { how -> if (how == TalkCue.CAPPED) tones.play(CallTone.TALK_CAPPED) }

/**
 * The field log (ADR 2026-10.a239), resolved at each record and never as the call graph builds, like every mesh seam
 * here: it is the mesh graph's, which the service builds off the main thread, and that graph is up before a call is
 * dialled or rings.
 */
private fun Scope.fieldLog(): FieldRecorder = FieldRecorder { event -> get<FieldLog>().record(event) }

/** §3.11's [WalkieRoute] over the pinned profiles, the Internet gate and [direct], the call's own leg. */
private fun Scope.walkieRoute(direct: CallDirect): CallWalkie =
    WalkieRoute(
        capabilities = { id -> get<PeerRepository>().find(id)?.capabilities ?: 0L },
        online = { get<InternetGate>().isOnline() },
        direct = direct,
        ticketed = { get<MeshManager>().castTicketed() },
    )

/**
 * C-3.3-5's evidence that a call's signals can reach a peer, read off the mesh's own sets by [CallReachRule]: a live
 * link, the peer heard through one, a Wi-Fi Aware sighting ([MeshTransport.bulkRouteTo]), or a spool we share a scope on
 * that the peer's own traffic reached (`spoolPresentPeers`, the presence dot's window). All in memory.
 */
private fun Scope.callReach(): CallReach =
    CallReach { peerId ->
        val mesh = get<MeshController>()
        val now = System.currentTimeMillis()
        CallReachRule.reachable(
            peerId,
            neighbours = mesh.neighbors.value.mapTo(HashSet()) { it.nodeId },
            heardIndirectly = indirectPeers(mesh.heardIndirectly.value, now).keys,
            sighted = get<MeshTransport>().bulkRouteTo(peerId) != BulkRoute.None,
            spoolPresent = spoolPresentPeers(mesh.spoolStatus(), now),
        )
    }

/**
 * The walkie's view of the mesh (§3.11): a chunk's link to a peer, from the live links (a contact's direct link among
 * them, ADR 2026-10.a5yj), the peers heard through them and whether a relay would cast to it (§2.7), and the call's hold
 * on a Wi-Fi Aware link to it, or a direct link (`MeshTransport.holdLink`, C-3.11-8).
 */
private fun Scope.talkLinks(): TalkLinks =
    object : TalkLinks {
        override fun linkTo(
            peerId: String,
            peerTicketed: () -> Boolean,
        ): Flow<TalkLink> {
            val mesh = get<MeshController>()
            val manager = get<MeshManager>()
            val transport = get<MeshTransport>()
            // A relay's hello, its SUB's answer, a ticket's verdict and the peer's traffic arrive on no flow the walkie can
            // watch, and the radio path lapses on the clock alone (`TalkRadioPaths.WINDOW_MS`), so both are looked at again
            // every few seconds; the links move the moment they do. A relay counts only where the peer was lately seen: one
            // it never was on fans the cast out to nobody.
            val looked =
                flow {
                    while (true) {
                        emit(manager.talkRadioPath(peerId) to manager.castCoversTalk(peerId, peerTicketed()))
                        delay(CAST_LOOK_MS)
                    }
                }
            // The composite's own set holds the direct links beside the radios' (`mesh.neighbors` is the radios' alone).
            return combine(mesh.neighbors, transport.neighbors, looked) { radio, linked, (radioPath, cast) ->
                val direct = linked.any { it.nodeId == peerId } && !transport.radioLinked(peerId)
                TalkLink.of(peerId, radio.mapTo(HashSet()) { it.nodeId }, radioPath, cast, directLink = direct)
            }.distinctUntilChanged()
        }

        override fun raise(peerId: String): Boolean = get<MeshTransport>().holdLink(peerId)

        // sendCallTalk's order: the peer's own link, a Wi-Fi Aware one first (sendLive), then the direct link, else a
        // flood over any link, and a cast through a relay for a peer nothing here has a path to, or beside the copy over
        // its link when that fades or the session's reports say the chunks are lost.
        override fun pathTo(
            peerId: String,
            peerTicketed: Boolean,
            castToo: Boolean,
        ): TalkPath {
            val transport = get<MeshTransport>()
            val linked = transport.neighbors.value
            val manager = get<MeshManager>()
            val directLink = linked.any { it.nodeId == peerId } && !transport.radioLinked(peerId)
            val cast = !directLink && !manager.talkRadioPath(peerId) && manager.canCastTalk(peerId, peerTicketed)
            return when {
                cast && manager.castCoversTalk(peerId, peerTicketed) -> TalkPath.SPOOL
                cast -> TalkPath.CAST_UNSEEN
                linked.isEmpty() -> TalkPath.NONE
                castToo && manager.canCastTalk(peerId, peerTicketed) -> TalkPath.LOSSY
                directLink -> TalkPath.DIRECT_LINK
                transport.bulkRouteTo(peerId) == BulkRoute.Linked -> TalkPath.WIFI_AWARE
                linked.none { it.nodeId == peerId } -> TalkPath.FLOODED
                transport.liveLinkFading(peerId) && manager.canCastTalk(peerId, peerTicketed) -> TalkPath.FADING
                transport.slowLinkTo(peerId) -> TalkPath.BLUETOOTH_CODED
                else -> TalkPath.BLUETOOTH
            }
        }

        // ADR 2026-12.f92p: a member no call frame of which came over a radio lately has no radio way for a group frame.
        override fun groupPathTo(peerId: String): TalkPath =
            if (get<MeshManager>().groupRadioPath(peerId)) pathTo(peerId, peerTicketed = false) else TalkPath.NONE

        // ADR 2026-12.f92p: what the group sends cast on, read for the call screen's label.
        override suspend fun groupCasts(groupId: String): Boolean {
            if (!GROUP_CASTS_WIRED) return false
            val calls = getOrNull<GroupCallManager>() ?: return false
            return get<MeshManager>().groupCastsNow(groupId, calls.castUnlocked(), calls.castKeySafe())
        }

        override suspend fun groupRelayGap(groupId: String): GroupRelayGap? {
            if (!GROUP_CASTS_WIRED) return null
            val calls = getOrNull<GroupCallManager>() ?: return null
            return get<MeshManager>().groupRelayGap(groupId, calls.castUnlocked(), calls.castKeySafe())
        }
    }

/** Starts the call surfaces' collectors at process start, on a background thread — never on main. */
fun startCallsIfWired(koin: Koin) {
    if (!CALLS_WIRED) return
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
        // First: a call that rings before the system holds it has no route but the one the phone was left in.
        runCatching { koin.get<SystemCallSync>().start() }.onFailure { Log.w(TAG, "system calls not started", it) }
        if (LIVE_CALLS_WIRED) runCatching { koin.get<CallToneSync>().start() }.onFailure { Log.w(TAG, "call tones not started", it) }
        if (LIVE_CALLS_WIRED) {
            runCatching { koin.get<CallMediaSampler>().start() }.onFailure { Log.w(TAG, "call media sampling not started", it) }
            runCatching { koin.get<TurnMeasure>().start() }.onFailure { Log.w(TAG, "TURN measuring not started", it) }
        }
        runCatching { koin.get<CallController>().start() }.onFailure { Log.w(TAG, "calls not started", it) }
        runCatching { koin.get<CallLog>().start() }.onFailure { Log.w(TAG, "call records not started", it) }
        if (WALKIE_WIRED) runCatching { koin.get<WalkieTalk>().start() }.onFailure { Log.w(TAG, "walkie not started", it) }
        if (GROUP_WALKIE_WIRED) {
            runCatching { koin.get<GroupCallUpkeep>().start() }.onFailure { Log.w(TAG, "group calls' upkeep not started", it) }
            runCatching { koin.get<GroupCallLog>().start() }.onFailure { Log.w(TAG, "group calls' cards not started", it) }
            runCatching { koin.get<GroupCallNotices>().start() }.onFailure { Log.w(TAG, "group call notices not started", it) }
        }
        if (GROUP_LANE_WIRED) {
            runCatching {
                val lane = koin.get<GroupLaneController>()
                lane.start(koin.get<GroupCallManager>().state)
                koin.get<MeshManager>().groupLane = lane
            }.onFailure { Log.w(TAG, "group call lane not started", it) }
        }
        if (STT_WIRED) {
            runCatching { koin.get<SttModelStore>().start() }.onFailure { Log.w(TAG, "speech model not started", it) }
            runCatching { koin.get<SttKeytermFeed>().start() }.onFailure { Log.w(TAG, "speech key terms not started", it) }
        }
    }
}

/** The app's screens, under a bar that leads back to a live call ([CallBarHost]) — or as they are, with no calls. */
@Composable
fun WithCallBar(content: @Composable () -> Unit) {
    if (CALLS_WIRED) CallBarHost(content) else content()
}

private const val TAG = "KnitCall"

/** The phases a call is being set up in: a TURN measurement waits them out (C-7.6-52). */
private val SETTING_UP = setOf(CallPhase.Calling, CallPhase.Ringing, CallPhase.Alerting, CallPhase.Connecting)

/** How often the walkie's link looks again at whether a relay would cast to its peer. */
private const val CAST_LOOK_MS = 3_000L

// A group call's Wi-Fi Direct lane (ADR 2026-12.fc65): the controller, each raise or join a lane of its own under an owner
// unique to it, through the shared radio lease (so Wi-Fi Aware pauses and the hosting guard sees it).
private fun Module.groupLaneGraph() {
    single {
        val mesh = get<MeshManager>()
        val calls = get<GroupCallManager>()
        val lease = get<DirectWifiLease>()
        val power = get<PowerStateSource>()
        val system = get<SystemCallSync>()
        val identity = get<Identity>()
        val security =
            object : GroupLaneSecurity {
                override fun sign(transcript: ByteArray) = mesh.laneSign(transcript)

                override suspend fun verify(
                    signer: String,
                    transcript: ByteArray,
                    sig: ByteArray,
                ) = mesh.laneVerify(signer, transcript, sig)
            }
        val probe = lease.leasedTo(LANE_PROBE)
        GroupLaneController(
            self = { identity.nodeId() },
            laneOf = { owner, self, hooks ->
                val handler = CoroutineExceptionHandler { _, e -> Log.w(TAG, "group lane: ${e.javaClass.simpleName}") }
                GroupLane(
                    lease.leasedTo(owner),
                    self,
                    security,
                    hooks,
                    CoroutineScope(SupervisorJob() + Dispatchers.IO + handler),
                    log = { line -> Log.i(TAG, line) },
                )
            },
            mesh =
                object : GroupLaneMesh {
                    override fun canHost() = probe.hostRefusal() == null

                    override fun canJoin() = probe.refusal() == null

                    override suspend fun sendInvite(
                        groupId: String,
                        sid: String,
                        ticket: GroupLaneTicket,
                    ) {
                        // Only under the key the lane's secret was minted for; a rotation in flight sends the next round's.
                        val key = calls.ownKey()?.takeIf { own -> own.kid == ticket.kid } ?: return
                        val c = ticket.credentials
                        val invite = GroupLaneInvite(c.ssid, c.passphrase, ticket.port, ticket.secret.copyOf())
                        try {
                            mesh.sendLaneInvite(groupId, sid, key, invite)
                        } finally {
                            invite.k.fill(0)
                        }
                    }

                    override suspend fun check(wire: WireEnvelope) = mesh.laneCheck(wire)

                    override suspend fun deliver(
                        wire: WireEnvelope,
                        hostId: String,
                    ) = mesh.laneDeliver(wire, hostId)
                },
            fitness = {
                val p = power.state.value
                LaneFitness(
                    sco =
                        system.routing.value
                            ?.current
                            ?.kind == CallAudioRoute.Kind.BLUETOOTH,
                    charging = p.charging,
                    batteryLow = p.batteryLow,
                )
            },
            scope = get<CoroutineScope>(),
        )
    }
}

// The lease view a lane's "may I host or join now" is read through; it never takes the radio.
private const val LANE_PROBE = "gcall-probe"
