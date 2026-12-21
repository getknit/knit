package app.getknit.knit.ui.call

import android.Manifest
import android.media.AudioManager
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.getknit.knit.call.BurstPcm
import app.getknit.knit.call.CallSession
import app.getknit.knit.call.CaptureHealth
import app.getknit.knit.call.DirectLink
import app.getknit.knit.call.MediaEvent
import app.getknit.knit.call.SttPolicy
import app.getknit.knit.call.TalkPcmTap
import app.getknit.knit.data.AudioFixtures
import app.getknit.knit.di.LIVE_CALLS_WIRED
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A live call's media end to end on one device: two [WebRtcCallMedia], each with its own audio module, joined by
 * handing each other's SDP across in the test (no mesh, no spool), through libwebrtc as the app packages it — ICE,
 * DTLS-SRTP, Opus, the jitter buffer and the playout. The JVM tests see only a fake [CallSession], so a WebRTC bump that
 * breaks the media (an SDP it no longer takes, a handshake that never completes, audio that never plays) lands here.
 *
 * Each side's microphone is a [MicFeed] (the bridge's `CALL --es op capture --es pcm`): a stepped melody on frequencies
 * of its own, so what each side hears ([WebRtcCallMedia]'s ear) says which way it came. Two media, not two sessions on
 * one: on the fallback profile WebRTC's own echo canceller runs on every buffer, and on one shared module each side's
 * playout would be the echo of its own microphone, cancelled. The melodies step, and never between the same notes, so
 * neither the noise suppressor (a steady tone reads as noise) nor the canceller of either side takes them for its own.
 *
 * Not covered: which key exchange DTLS chose (libwebrtc's stats report the cipher, not the group, so post-quantum
 * against classical needs a capture), a peer on another WebRTC version, and TURN.
 *
 *     ./gradlew :app:pixel7api33DebugAndroidTest -PseedDemo=true \
 *         -Pandroid.testInstrumentationRunnerArguments.class=app.getknit.knit.ui.call.WebRtcLoopbackInstrumentedTest
 */
class WebRtcLoopbackInstrumentedTest {
    @get:Rule
    val microphone: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var scope: CoroutineScope
    private lateinit var caller: Side
    private lateinit var callee: Side

    @Before
    fun setUp() {
        // A build without live calls packages no libwebrtc: fail, never skip (I5), since this suite is the one that
        // covers it.
        assertTrue("this build wires live calls", LIVE_CALLS_WIRED)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // The app's own capture verdict (I1: settled through its graph), so each module opens the profile a call here would.
        val capture = GlobalContext.get().get<CaptureHealth>()
        caller = Side("caller", capture, CALLER_HZ, CALLER_STEP_MS)
        callee = Side("callee", capture, CALLEE_HZ, CALLEE_STEP_MS)
    }

    @After
    fun tearDown() {
        // A failed case still frees both modules, so the next one (or the next package) finds the microphone free.
        val sides =
            buildList {
                if (::caller.isInitialized) add(caller)
                if (::callee.isInitialized) add(callee)
            }
        sides.forEach { it.close() }
        // Each media frees its module on [scope] after the close (releaseLater): cancelled at once, it never would. A
        // bounded wait that never fails, so it cannot hide what the case itself failed on.
        val deadline = System.currentTimeMillis() + TEARDOWN_MS
        while (sides.any { !it.released() } && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
        if (::scope.isInitialized) scope.cancel()
    }

    @Test
    fun eachSideHearsTheOthersAudioOverDtlsSrtpAndTheMicrophoneClosesAfter() {
        connect()

        hearsTheOther(callee, from = caller)
        hearsTheOther(caller, from = callee)

        for (side in listOf(caller, callee)) {
            val stats = checkNotNull(runBlocking { side.media.stats() }) { "${side.name}: no stats report" }
            Log.i(TAG, "${side.name}: $stats")
            assertNotNull("${side.name}: DTLS cipher", stats.dtlsCipher)
            assertNotNull("${side.name}: SRTP cipher", stats.srtpCipher)
            assertNotNull("${side.name}: DTLS version", stats.dtlsVersion)
            assertEquals("${side.name}: codec", "opus", stats.codec?.lowercase())
            assertTrue("${side.name}: packets received ${stats.packetsReceived}", (stats.packetsReceived ?: 0) > 0)
            // This phone's own address; the peer's may be learned from its checks first (prflx), as on loopback.
            val route = runBlocking { side.session?.route() }
            assertTrue("${side.name}: route $route", route?.startsWith("host/") == true)
        }

        // ADR 2026-10.kw29's 2026-12-05 amendment: no call means no microphone, so both modules are released. Both
        // recorders are listed first, so the empty list after the close has something to clear.
        val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
        val recording = audio.activeRecordingConfigurations.size
        assertTrue("$recording recordings listed during the call", recording >= 2)
        caller.close()
        callee.close()
        awaitCondition("the microphone closed after both sessions") { audio.activeRecordingConfigurations.isEmpty() }
        awaitCondition("both media released their audio module") { caller.released() && callee.released() }
    }

    @Test
    fun muteSilencesOneWayOnlyAndAnIceRestartKeepsTheCallTalking() {
        val offer = connect()

        caller.session?.setMuted(true)
        // What the callee's jitter buffer held before the mute plays out first: wait for a quiet block, then measure.
        awaitCondition("a quiet ${QUIET_BLOCK_MS} ms from the muted caller") {
            callee.ear.open()
            awaitCondition("$QUIET_BLOCK_MS ms of audio") { callee.ear.heardMs() >= QUIET_BLOCK_MS }
            AudioFixtures.rms(callee.ear.take(), RATE, fromMs = 0, toMs = QUIET_BLOCK_MS.toInt()) < SILENT_RMS
        }
        val muted = listen(callee.ear)
        val rms = AudioFixtures.rms(muted, RATE, fromMs = 0, toMs = WINDOW_MS)
        Log.i(TAG, "callee heard RMS $rms from the muted caller")
        assertTrue("callee heard RMS $rms from a muted caller", rms < SILENT_RMS)
        // The caller still hears the callee: the ear is on the peer's track, not on the caller's own audio.
        hearsTheOther(caller, from = callee)

        caller.session?.setMuted(false)
        hearsTheOther(callee, from = caller)

        // §3.8: the caller restarts ICE on fresh credentials, the callee answers it, and both keep talking. The old pair
        // carries the audio until a new one is selected, so hearing alone proves no restart: the caller must also select
        // a pair on its new credentials. Only the caller: on one device the old pair never goes away, and libwebrtc
        // (2026-12-20, 150.7871.10) leaves the controlled side on the pair it was nominated, its transport "connecting",
        // until the call ends. A restart after a real network change, where the old pair is gone, needs two devices.
        val routesBefore = caller.routes()
        val restart = checkNotNull(runBlocking { caller.session?.restart(emptyList()) }) { "no restart offer" }
        assertTrue("the restart offer's credentials are fresh", ufragOf(restart) != ufragOf(offer))
        val reanswer = checkNotNull(runBlocking { callee.session?.reanswer(restart, emptyList()) }) { "no restart answer" }
        assertTrue("the restart's answer applied", runBlocking { caller.session?.accept(reanswer) } == true)
        awaitCondition("the caller selected a pair on its new credentials") { caller.routes() > routesBefore }
        hearsTheOther(callee, from = caller)
        hearsTheOther(caller, from = callee)
    }

    /**
     * Opens both sessions, hands the offer and the answer across, and waits until both report the connection up; the
     * caller's offer.
     */
    private fun connect(): String {
        caller.open(peer = { callee })
        callee.open(peer = { caller })
        val offer = checkNotNull(runBlocking { caller.session?.offer() }) { "no offer" }
        val answer = checkNotNull(runBlocking { callee.session?.answer(offer) }) { "no answer" }
        caller.peerReady()
        assertTrue("the answer applied", runBlocking { caller.session?.accept(answer) } == true)
        callee.peerReady()
        runBlocking {
            withTimeout(CONNECT_MS) {
                caller.connected.await()
                callee.connected.await()
            }
        }
        return offer
    }

    /** A description's ICE username fragment: an ICE restart's offer carries a new one. */
    private fun ufragOf(sdp: String): String? =
        sdp
            .lineSequence()
            .firstOrNull { it.startsWith("a=ice-ufrag:") }
            ?.substringAfter(':')
            ?.trim()

    /** [side] hears [from]'s melody: loud enough, on [from]'s notes and not on its own. */
    private fun hearsTheOther(
        side: Side,
        from: Side,
    ) {
        val heard = listen(side.ear)
        val rms = AudioFixtures.rms(heard, RATE, fromMs = 0, toMs = WINDOW_MS)
        val theirs = from.notes.sumOf { power(heard, it) }
        val own = side.notes.sumOf { power(heard, it) }
        Log.i(TAG, "${side.name} heard RMS $rms, ${from.name}'s notes $theirs, its own $own")
        assertTrue("${side.name} heard RMS $rms from ${from.name}", rms > HEARD_RMS)
        assertTrue("${side.name}: ${from.name}'s notes $theirs against its own $own", theirs > own * NOTE_RATIO)
    }

    /**
     * [WINDOW_MS] of what [ear] hears, after [SETTLE_MS] for what was already in the jitter buffer and the processing's
     * gain to settle; timed by the audio that came, not the clock, since an emulator plays out late.
     */
    private fun listen(ear: Ear): FloatArray {
        ear.open()
        awaitCondition("$SETTLE_MS ms of audio to settle on") { ear.heardMs() >= SETTLE_MS }
        ear.open()
        awaitCondition("$WINDOW_MS ms of audio") { ear.heardMs() >= WINDOW_MS }
        return ear.take()
    }

    private fun awaitCondition(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + AWAIT_MS
        while (!condition()) {
            assertTrue("$what, after $AWAIT_MS ms", System.currentTimeMillis() < deadline)
            Thread.sleep(POLL_MS)
        }
    }

    /** One end of the call: its own media, module and microphone, and the ear on what it receives. */
    private inner class Side(
        val name: String,
        capture: CaptureHealth,
        // What its microphone plays: these notes in turn, stepMs each.
        val notes: DoubleArray,
        stepMs: Int,
    ) {
        val ear = Ear()
        val connected = CompletableDeferred<Unit>()

        // What its media logged: the pairs it selected and the release of its module are read from here.
        private val lines = CopyOnWriteArrayList<String>()
        val media =
            WebRtcCallMedia(
                context,
                scope,
                link = MutableStateFlow<DirectLink?>(null),
                capture = capture,
                log = { line ->
                    Log.i(TAG, "$name $line")
                    lines += line
                },
                ear = { ear },
            ).apply { micFeed = MicFeed(melody(notes, stepMs), RATE) }
        var session: CallSession? = null
            private set

        // The late candidates this side gathered after its description (C-3.6-2): what one CANDS carries, held until
        // the peer has applied a description of ours, as the call layer holds a CANDS. A rig for an image that gathers
        // late: on the managed emulator every candidate rides the description and none comes late.
        private val lock = Any()
        private val held = mutableListOf<String>()
        private var peerReady = false
        private lateinit var peer: () -> Side

        fun open(peer: () -> Side) {
            this.peer = peer
            session =
                media.open(servers = emptyList(), relayOnly = false, direct = false) { event ->
                    when (event) {
                        MediaEvent.Connected -> connected.complete(Unit)
                        is MediaEvent.LateCandidates -> deliver(event.lines)
                        else -> Unit
                    }
                }
        }

        /** The peer has applied this side's description: what was held goes now, the rest as it comes. */
        fun peerReady() {
            val lines =
                synchronized(lock) {
                    peerReady = true
                    held.toList().also { held.clear() }
                }
            if (lines.isNotEmpty()) peer().session?.addCandidates(lines)
        }

        private fun deliver(lines: List<String>) {
            synchronized(lock) {
                if (!peerReady) {
                    held += lines
                    return
                }
            }
            peer().session?.addCandidates(lines)
        }

        fun close() {
            session?.close()
            session = null
        }

        /** How many pairs its media has selected so far. */
        fun routes(): Int = lines.count { it.startsWith("webrtc: route ") }

        /** Whether its media has freed its audio module and factory (releaseIdle) since the last session closed. */
        fun released(): Boolean = lines.lastOrNull { it.startsWith("webrtc: audio module ") } == "webrtc: audio module released"
    }

    /**
     * The peer's decoded audio as it plays, into a window that [open] starts afresh: [BurstPcm] caps everything it is
     * ever given, not what it holds, so a window of its own each time. Called on the audio thread every 10 ms.
     */
    private class Ear : TalkPcmTap {
        private val lock = Any()
        private var window = BurstPcm(capMs = WINDOW_CAP_MS)

        override fun pcm(
            pcm: ByteBuffer,
            rate: Int,
            channels: Int,
        ) = synchronized(lock) { window.add(pcm, rate, channels) }

        fun open() = synchronized(lock) { window = BurstPcm(capMs = WINDOW_CAP_MS) }

        fun heardMs(): Long = synchronized(lock) { window.audioMs }

        fun take(): FloatArray = synchronized(lock) { window.drain() }
    }

    private companion object {
        const val TAG = "WebRtcLoopbackTest"

        // The ear's rate (BurstPcm's) and the melodies'.
        const val RATE = SttPolicy.SAMPLE_RATE

        // Each side's notes, never the same pitch and over 100 Hz apart, so a window's notes say who sent them; the steps
        // differ too, so the two melodies never move together.
        val CALLER_HZ = doubleArrayOf(440.0, 700.0, 1_000.0)
        val CALLEE_HZ = doubleArrayOf(560.0, 860.0, 1_250.0)
        const val CALLER_STEP_MS = 160
        const val CALLEE_STEP_MS = 220

        // Long enough for every case to hear out its windows on a slow emulator; silence after.
        const val MELODY_MS = 120_000
        const val LEVEL = 0.3

        const val SETTLE_MS = 1_000L
        const val QUIET_BLOCK_MS = 100L
        const val TEARDOWN_MS = 5_000L
        const val WINDOW_MS = 2_000
        const val WINDOW_CAP_MS = 10_000L

        // A 0.3-level sine is 0.21 RMS; the processing's gain moves it by a few dB at most. Opus codes a disabled track's
        // zeros as silence, so a muted side's window is all but zero.
        const val HEARD_RMS = 0.03
        const val SILENT_RMS = 0.01

        // The sender's notes against the listener's own in its window: 10 dB, where a crossed or looped stream gives
        // well under 0 dB.
        const val NOTE_RATIO = 10.0

        // Goertzel blocks of 40 ms (25 Hz bins), Hann-windowed so a note 120 Hz off leaks under -40 dB into another's.
        const val BLOCK = RATE * 40 / 1_000
        val HANN = DoubleArray(BLOCK) { 0.5 - 0.5 * cos(2 * PI * it / (BLOCK - 1)) }

        // Sized for a software-rendered emulator on a shared runner (I4): a description waits up to 6.5 s for its
        // candidates, and the playout starts late.
        const val CONNECT_MS = 30_000L
        const val AWAIT_MS = 30_000L
        const val POLL_MS = 50L

        /** [MELODY_MS] at [RATE]: [hz] in turn, [stepMs] each, phase-continuous so a step makes no click. */
        fun melody(
            hz: DoubleArray,
            stepMs: Int,
        ): ShortArray {
            val out = ShortArray(RATE / 1_000 * MELODY_MS)
            val step = RATE / 1_000 * stepMs
            var phase = 0.0
            for (i in out.indices) {
                phase += 2 * PI * hz[i / step % hz.size] / RATE
                if (phase > 2 * PI) phase -= 2 * PI
                out[i] = (LEVEL * Short.MAX_VALUE * sin(phase)).toInt().toShort()
            }
            return out
        }

        /** The energy at [hz] in [samples] at [RATE], summed over Hann-windowed Goertzel blocks. */
        fun power(
            samples: FloatArray,
            hz: Double,
        ): Double {
            val coeff = 2 * cos(2 * PI * hz / RATE)
            var total = 0.0
            var start = 0
            while (start + BLOCK <= samples.size) {
                var s1 = 0.0
                var s2 = 0.0
                for (n in 0 until BLOCK) {
                    val s0 = samples[start + n] * HANN[n] + coeff * s1 - s2
                    s2 = s1
                    s1 = s0
                }
                total += s1 * s1 + s2 * s2 - coeff * s1 * s2
                start += BLOCK
            }
            return total
        }
    }
}
