package app.getknit.knit.di

import android.media.AudioManager
import android.os.Build
import app.getknit.knit.BuildConfig
import app.getknit.knit.call.CallControl
import app.getknit.knit.call.CallManager
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.WalkiePolicy
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTargetKind
import app.getknit.knit.identity.Identity
import app.getknit.knit.location.AndroidScanLocationGate
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.bluetooth.BleConnectArbiter
import app.getknit.knit.mesh.bluetooth.BleSlotReserve
import app.getknit.knit.mesh.bluetooth.ptt.PttCompanionChooser
import app.getknit.knit.mesh.bluetooth.ptt.pttButtonLink
import app.getknit.knit.ptt.PttButtonChooser
import app.getknit.knit.ptt.PttButtonLink
import app.getknit.knit.ptt.PttCuePlayer
import app.getknit.knit.ptt.PttLimits
import app.getknit.knit.ptt.PttNoteSender
import app.getknit.knit.ptt.PttNotes
import app.getknit.knit.ptt.PttPinGate
import app.getknit.knit.ptt.PttPins
import app.getknit.knit.ptt.PttService
import app.getknit.knit.ptt.PttSession
import app.getknit.knit.ptt.PttWakeLock
import app.getknit.knit.ptt.PttWalkie
import app.getknit.knit.ui.OfferedConversations
import app.getknit.knit.ui.call.WalkieTalk
import app.getknit.knit.ui.ptt.PttSettingsViewModel
import app.getknit.knit.ui.ptt.PttTargetNames
import app.getknit.knit.ui.voice.MicTurn
import app.getknit.knit.ui.voice.VoiceRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.scope.Scope
import org.koin.dsl.module
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Whether this build wires the hardware PTT button (GitHub #71, `-PpttButton`): off, nothing below is built. */
const val PTT_WIRED: Boolean = BuildConfig.PTT_BUTTON

fun pttModule(): Module? = if (PTT_WIRED) pttGraph() else null

// Two short calls into the system server; the wipe that follows goes on without them.
private const val GIVE_BACK_MS = 1_000L

/** Has Android forget the button before the app's data is cleared (SignOut). On a thread of its own, waited for briefly. */
fun givePttButtonBack() {
    if (!PTT_WIRED) return
    val chooser = GlobalContext.getOrNull()?.getOrNull<PttButtonChooser>() ?: return
    thread(name = "ptt-give-back") { runBlocking { chooser.release(keep = null) } }.join(GIVE_BACK_MS)
}

private fun pttGraph(): Module =
    module {
        single { PttPreferenceStore(get()) }
        // The button's link (the Bluetooth plane's, one per process: its BoardGatt holds an adapter receiver for life),
        // which a debug build wraps so the bridge can press a button nobody holds (src/debug only).
        single<PttButtonLink> {
            pttLinkForBuild(pttButtonLink(androidContext(), get<BleConnectArbiter>(), get<CoroutineScope>(), get<BleSlotReserve>()))
        }
        // Android's own device list, for choosing the button (the Bluetooth plane's). It reads the Location switch first.
        single<PttButtonChooser> { PttCompanionChooser(androidContext(), AndroidScanLocationGate(androidContext())) }
        // Shared by the note sender, which refuses by it, and the settings screen, which says when a chat is gone. Its
        // database is opened by the first question, not by building it.
        single {
            val koin = getKoin()
            PttPinGate(
                offered = lazy { koin.get<OfferedConversations>() },
                groups = lazy { koin.get<GroupRepository>() },
                me = { koin.get<Identity>().nodeId() },
            )
        }
        single { PttPins(get(), get(), get<CoroutineScope>()) }
        viewModel {
            val koin = getKoin()
            val context = androidContext()
            val names = PttTargetNames(context, get(), get(), get(), me = { koin.get<Identity>().nodeId() })
            PttSettingsViewModel(
                store = get(),
                session = get(),
                pins = get(),
                describe = names::of,
                armButton = { PttService.arm(context) },
                chooser = get(),
                appScope = get<CoroutineScope>(),
            )
        }
        single {
            val cues = PttCuePlayer(androidContext())
            PttSession(
                link = get(),
                store = get(),
                cues = cues::play,
                walkie = walkie(),
                notes = noteSender(),
                callHoldsMic = callHoldsMic(),
                scope = get<CoroutineScope>(),
                // One thread: the cue's tone is waited out on it before the microphone opens.
                dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "ptt") }.asCoroutineDispatcher(),
                // A held burst that reaches the walkie's own cap counts toward the run that disarms.
                limits = PttLimits(walkieCapMs = WalkiePolicy.MAX_BURST_MS),
            )
        }
    }

/**
 * The peers whose Bluetooth link is never given up for the button ([BleSlotReserve]): whoever is in a call or a walkie
 * session with this phone, and the conversation its notes go to. Late-bound, as the calls hold the mesh transport.
 */
fun Scope.pttSlotSpares(): suspend () -> Set<String> {
    if (!PTT_WIRED) return { emptySet() }
    val koin = getKoin()
    return {
        val call =
            if (CALLS_WIRED) {
                koin
                    .getOrNull<CallManager>()
                    ?.state
                    ?.value
                    ?.takeIf { it.phase != CallPhase.Ended }
                    ?.peerId
            } else {
                null
            }
        val session =
            if (GROUP_WALKIE_WIRED) {
                koin
                    .getOrNull<GroupCallManager>()
                    ?.state
                    ?.value
                    ?.connected
            } else {
                null
            }
        val target = koin.get<PttPreferenceStore>().target.first()
        val pinned =
            when (target?.kind) {
                PttTargetKind.DM -> setOf(target.id)
                PttTargetKind.GROUP -> koin.get<GroupRepository>().find(target.id)?.let { GroupMembersStore.decode(it.members) }
                null -> null
            }
        setOfNotNull(call) + session.orEmpty() + pinned.orEmpty()
    }
}

// The voice note a press records.
private fun Scope.noteSender(): PttNotes {
    val koin = getKoin()
    val context = androidContext()
    return PttNoteSender(
        store = get(),
        gate = get(),
        recorder = VoiceRecorder(context, MicTurn.Who.BUTTON),
        attachments = lazy { koin.get<AttachmentStore>() },
        blobs = lazy { koin.get<BlobRepository>() },
        mesh = lazy { koin.get<MeshController>() },
        awake = PttWakeLock(context),
    )
}

// The walkie a press talks in, where this build has one.
private fun Scope.walkie(): PttWalkie? {
    if (!WALKIE_WIRED) return null
    val talk = getOrNull<WalkieTalk>() ?: return null
    return object : PttWalkie {
        override fun serving() = talk.serving()

        override suspend fun press() = talk.press()

        override suspend fun release() {
            talk.release()
        }

        override suspend fun cancel() {
            talk.cancel()
        }
    }
}

// A phone call (in call, ringing, screening) always holds the microphone; MODE_IN_COMMUNICATION does unless it is the
// walkie's own call; and a live Knit call holds it from its first ring, before the audio mode follows.
private fun Scope.callHoldsMic(): (Boolean) -> Boolean {
    val audio = androidContext().getSystemService(AudioManager::class.java)
    val calls = if (CALLS_WIRED) getOrNull<CallControl>() else null
    return { walkieServing ->
        val mode = audio?.mode
        val phoneCall =
            mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_RINGTONE ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING)
        val communication = mode == AudioManager.MODE_IN_COMMUNICATION && !walkieServing
        val knitCall = calls?.state?.value?.let { !it.walkie && it.phase != CallPhase.Ended } == true
        phoneCall || communication || knitCall
    }
}
