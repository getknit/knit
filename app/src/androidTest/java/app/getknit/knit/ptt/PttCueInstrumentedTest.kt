package app.getknit.knit.ptt

import android.media.AudioAttributes
import android.media.AudioManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The button's cues on the platform's own `AudioTrack` and alarm stream (GitHub #71). The microphone opens only once the
 * start cue has played to its end, which [AlarmCueSpeaker] reads from the track's playback position: on a device where that
 * never moved, every press would be refused, and no JVM test has a position to read.
 */
@RunWith(AndroidJUnit4::class)
class PttCueInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val audio = context.getSystemService(AudioManager::class.java)

    @Before
    fun anAlarmThatCanBeHeard() = letCuesBeHeard(context)

    @Test
    fun theStartCuePlays() = assertTrue("the start cue played", PttCuePlayer(context).play(PttCue.START))

    /** Far longer than any cue: how long a track takes to start would hide a wait as short as the start cue's 200 ms. */
    @Test
    fun aSoundWaitedForPlaysOutBeforeItAnswers() {
        val from = SystemClock.elapsedRealtime()
        assertTrue("the sound played to its end", AlarmCueSpeaker().play(silence(WAITED_MS), wait = true))
        val tookMs = SystemClock.elapsedRealtime() - from
        // Loose: the track's position runs ahead of the speaker by the mixer's buffer.
        assertTrue("answered after $tookMs ms of a $WAITED_MS ms sound", tookMs >= WAITED_MS / 2)
    }

    /** A cue still ringing when the next one plays would be in the recording that follows it. */
    @Test
    fun aNewCueCutsOffTheOneStillPlaying() {
        val idle = alarms()
        val speaker = AlarmCueSpeaker()
        val from = SystemClock.elapsedRealtime()
        assertTrue("the long cue started", speaker.play(silence(LONG_MS), wait = false))
        await("the long cue playing") { alarms() > idle }

        assertTrue("the short cue played to its end", speaker.play(silence(SHORT_MS), wait = true))
        await("neither cue playing") { alarms() == idle }
        val tookMs = SystemClock.elapsedRealtime() - from
        assertTrue("$tookMs ms, by when the long cue had ended by itself", tookMs < LONG_MS)
    }

    private fun silence(ms: Long) = ByteArray((PttCuePlayer.RATE * ms / MS_PER_S).toInt() * FRAME_BYTES)

    /** Sounds the audio service lists as playing on the alarm stream. */
    private fun alarms(): Int = audio.activePlaybackConfigurations.count { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val until = SystemClock.elapsedRealtime() + AWAIT_MS
        while (!condition()) {
            assertTrue("$what: not in $AWAIT_MS ms, ${alarms()} alarm sound(s)", SystemClock.elapsedRealtime() < until)
            Thread.sleep(POLL_MS)
        }
    }

    private companion object {
        const val FRAME_BYTES = 2
        const val MS_PER_S = 1_000L
        const val SHORT_MS = 200L
        const val WAITED_MS = 2_000L

        /** Far longer than the rest of its test takes on a slow emulator. */
        const val LONG_MS = 20_000L
        const val AWAIT_MS = 10_000L
        const val POLL_MS = 50L
    }
}
