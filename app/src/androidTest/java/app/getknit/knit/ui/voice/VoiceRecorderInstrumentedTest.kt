package app.getknit.knit.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.ui.media.MediaProcess
import app.getknit.knit.ui.media.WatchedPlayer.Companion.assertMainThreadAnswers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * A voice note recorded on the phone's own microphone and AAC encoder through `MediaRecorder` into a pipe, which no JVM
 * test reaches: the encoder's sample-rate query, the `VOICE_RECOGNITION` → `MIC` fallback, and the ADTS stream the
 * pipe drains, judged by the same [VoiceAudio] the bubble draws from.
 *
 * And the hang of #414 made on purpose ([MediaProcess]): the recorder is driven from the main thread, as the composer
 * drives it, and that thread still answers while the media process does not.
 *
 * The emulator's microphone hands silence or the host's input; either way the note is a valid ADTS stream of about the
 * length recorded, and it decodes. The recording's length is the input here, not a wait for something, which is why
 * the test sleeps through it.
 *
 *     ./gradlew :app:pixel7api33DebugAndroidTest \
 *         -Pandroid.testInstrumentationRunnerArguments.class=app.getknit.knit.ui.voice.VoiceRecorderInstrumentedTest
 */
class VoiceRecorderInstrumentedTest {
    @get:Rule
    val microphone: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var main: CoroutineScope

    @Before
    fun setUp() {
        // Every emulator and phone the suites run on has one; a device that reports none fails here, never skips.
        assertTrue("a microphone", context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
        main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    @After
    fun tearDown() {
        main.cancel()
    }

    private fun VoiceRecorder.startOnMain(): Boolean = runBlocking { withContext(Dispatchers.Main.immediate) { start() } }

    private fun VoiceRecorder.stopOnMain(): ByteArray? = runBlocking { withContext(Dispatchers.Main.immediate) { stop() } }

    @Test
    fun aNoteFromTheMicrophoneIsAnAdtsStreamOfAboutItsLengthThatDecodes() {
        val recorder = VoiceRecorder(context)
        assertTrue("the microphone opened", recorder.startOnMain())
        Thread.sleep(RECORD_MS)
        val bytes = recorder.stopOnMain()
        assertNotNull("the recording came back", bytes)

        val durationMs = VoiceAudio.durationMs(bytes!!)
        assertNotNull("the recording is ADTS", durationMs)
        // Bounded loosely on both sides: an emulator's audio clock runs behind the wall's, and the encoder's start
        // and the pipe's tail add a frame or two.
        assertTrue("$durationMs ms recorded in $RECORD_MS", durationMs!!.toLong() in RECORD_MS / 2..RECORD_MS + 2_000)

        val description = runBlocking { VoiceAudio.describe(bytes) }
        assertEquals(durationMs, description.durationMs)
        assertNotNull("the platform decoder reads the recording", description.peaks)
    }

    /**
     * Every exit releases the microphone (the recorder's own contract): after a cancel and after a stop the app holds
     * no recording at all, as the audio service counts them, and the same recorder and a second one open it again.
     * Opening again alone would not show it: since Android 10 a second capture starts beside a leaked one, silenced.
     */
    @Test
    fun theMicrophoneIsReleasedAfterACancelAndAfterAStop() {
        val idle = recordings()
        val recorder = VoiceRecorder(context)
        assertTrue("first start", recorder.startOnMain())
        awaitRecordings("while recording") { it > idle }
        Thread.sleep(SHORT_MS)
        recorder.cancel()
        awaitRecordings("after a cancel") { it == idle }

        assertTrue("start after a cancel", recorder.startOnMain())
        Thread.sleep(SHORT_MS)
        assertNotNull("a stop after a cancel still records", recorder.stopOnMain())
        awaitRecordings("after a stop") { it == idle }

        val second = VoiceRecorder(context)
        assertTrue("another recorder opens it after both", second.startOnMain())
        Thread.sleep(SHORT_MS)
        assertNotNull(second.stopOnMain())
        awaitRecordings("after the second stop") { it == idle }
    }

    /** The press is given up at the recorder's own deadline, and nothing it left behind holds the microphone later. */
    @Test
    fun aStartLeavesTheMainThreadFreeWhileTheMediaProcessHangs() {
        MediaProcess.assumeFreezable()
        val idle = recordings()
        val recorder = VoiceRecorder(context)

        MediaProcess.freeze().use {
            val start = main.async { recorder.start() }
            Thread.sleep(SHORT_MS)
            assertMainThreadAnswers()
            assertTrue("the media process answered, so nothing was stuck", start.isActive)
            assertFalse("a microphone that never opened", runBlocking { withTimeout(HANG_MS) { start.await() } })
            assertMainThreadAnswers()
        }

        // Pressed until it opens: the one that hung has to open and close first, and an emulator may take its time over it.
        val deadline = SystemClock.elapsedRealtime() + HANG_MS
        while (!recorder.startOnMain()) {
            assertTrue("no press opened the microphone in $HANG_MS ms", SystemClock.elapsedRealtime() < deadline)
        }
        Thread.sleep(SHORT_MS)
        assertNotNull(recorder.stopOnMain())
        awaitRecordings("after it all") { it == idle }
    }

    /** The note survives the hang: what reached the pipe before it is played back without the tail. */
    @Test
    fun aStopLeavesTheMainThreadFreeWhileTheMediaProcessHangsAndKeepsTheNote() {
        MediaProcess.assumeFreezable()
        val idle = recordings()
        val recorder = VoiceRecorder(context)
        assertTrue("the microphone opened", recorder.startOnMain())
        Thread.sleep(RECORD_MS)

        MediaProcess.freeze().use {
            val asked = SystemClock.elapsedRealtime()
            val stop = main.async { recorder.stop() }
            Thread.sleep(SHORT_MS)
            assertMainThreadAnswers()
            val bytes = runBlocking { withTimeout(HANG_MS) { stop.await() } }
            val waitedMs = SystemClock.elapsedRealtime() - asked
            assertTrue("answered in $waitedMs ms, so nothing was stuck", waitedMs >= VoiceRecorder.CLOSE_TIMEOUT_MS)
            assertMainThreadAnswers()
            val durationMs = bytes?.let(VoiceAudio::durationMs)
            assertTrue("$durationMs ms kept of $RECORD_MS", durationMs != null && durationMs >= RECORD_MS / 2)
        }

        awaitRecordings("once the media process is back") { it == idle }
    }

    /**
     * How many recordings the audio service reports active. The waits compare it with the count before the first start,
     * so a recording of another app's that it may list cancels out.
     */
    private fun recordings(): Int = context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.size

    /** Polls [recordings] until [settled] holds: a release reaches the audio service a moment after the call returns. */
    private fun awaitRecordings(
        stage: String,
        settled: (Int) -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + AWAIT_MS
        while (!settled(recordings())) {
            assertTrue("$stage: ${recordings()} recording(s) active after $AWAIT_MS ms", System.currentTimeMillis() < deadline)
            Thread.sleep(POLL_MS)
        }
    }

    private companion object {
        const val RECORD_MS = 2_000L
        const val SHORT_MS = 700L
        const val AWAIT_MS = 5_000L

        /** Longer than the recorder's own 5 s deadline: a bound, never reached by a passing run. */
        const val HANG_MS = 30_000L
        const val POLL_MS = 50L
    }
}
