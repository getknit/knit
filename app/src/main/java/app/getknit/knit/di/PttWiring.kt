package app.getknit.knit.di

import android.media.AudioManager
import android.os.Build
import app.getknit.knit.BuildConfig
import app.getknit.knit.call.CallControl
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.WalkiePolicy
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.mesh.bluetooth.BleConnectArbiter
import app.getknit.knit.mesh.bluetooth.ptt.pttButtonLink
import app.getknit.knit.ptt.PttButtonLink
import app.getknit.knit.ptt.PttCuePlayer
import app.getknit.knit.ptt.PttLimits
import app.getknit.knit.ptt.PttSession
import app.getknit.knit.ptt.PttWalkie
import app.getknit.knit.ui.call.WalkieTalk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.scope.Scope
import org.koin.dsl.module
import java.util.concurrent.Executors

/** Whether this build wires the hardware PTT button (GitHub #71, `-PpttButton`): off, nothing below is built. */
const val PTT_WIRED: Boolean = BuildConfig.PTT_BUTTON

fun pttModule(): Module? = if (PTT_WIRED) pttGraph() else null

private fun pttGraph(): Module =
    module {
        single { PttPreferenceStore(get()) }
        // The button's link (the Bluetooth plane's, one per process: its BoardGatt holds an adapter receiver for life),
        // which a debug build wraps so the bridge can press a button nobody holds (src/debug only).
        single<PttButtonLink> {
            pttLinkForBuild(pttButtonLink(androidContext(), get<BleConnectArbiter>(), get<CoroutineScope>()))
        }
        single {
            val cues = PttCuePlayer(androidContext())
            PttSession(
                link = get(),
                store = get(),
                cues = cues::play,
                walkie = walkie(),
                // Phase 2 wires the voice note; until then a press with no walkie session cues "nothing to talk to".
                notes = null,
                callHoldsMic = callHoldsMic(),
                scope = get<CoroutineScope>(),
                // One thread: the cue's tone is waited out on it before the microphone opens.
                dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "ptt") }.asCoroutineDispatcher(),
                // A held burst that reaches the walkie's own cap counts toward the run that disarms.
                limits = PttLimits(walkieCapMs = WalkiePolicy.MAX_BURST_MS),
            )
        }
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
