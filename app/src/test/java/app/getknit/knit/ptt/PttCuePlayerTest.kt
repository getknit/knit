package app.getknit.knit.ptt

import android.app.Application
import android.media.AudioManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The PTT button's cues (ADR 2026-12.9f2t): each plays its own sound, and the microphone opens only behind one that ran. */
@RunWith(AndroidJUnit4::class)
class PttCuePlayerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val audio = app.getSystemService(AudioManager::class.java)

    private class Speaker(
        var answer: Boolean = true,
    ) : PttCueSpeaker {
        val played = mutableListOf<Pair<ByteArray, Boolean>>()

        override fun play(
            pcm: ByteArray,
            wait: Boolean,
        ): Boolean {
            played += pcm to wait
            return answer
        }
    }

    private val speaker = Speaker()
    private val player = PttCuePlayer(app, speaker)

    @Before
    fun alarmsAreAudible() {
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 3, 0)
    }

    // The cue's file by the name the generator gives it, not through the player's own table.
    private fun file(cue: PttCue): ByteArray {
        val id = app.resources.getIdentifier("knit_ptt_${cue.name.lowercase()}", "raw", app.packageName)
        assertNotEquals("no sound for $cue", 0, id)
        return app.resources.openRawResource(id).use { it.readBytes() }
    }

    @Test
    fun everyCuePlaysItsOwnFileWithoutTheHeader() {
        for (cue in PttCue.entries) {
            player.play(cue)
            val file = file(cue)
            assertArrayEquals("$cue", file.copyOfRange(PttCuePlayer.WAV_HEADER_BYTES, file.size), speaker.played.last().first)
        }
        assertEquals(PttCue.entries.size, speaker.played.size)
    }

    /** The player skips a fixed header and plays at a fixed rate, so a file in any other shape would be noise. */
    @Test
    fun everyFileIsPlainPcmAtThePlayersRate() {
        for (cue in PttCue.entries) {
            val file = file(cue)
            val header = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("$cue", "RIFF", String(file, 0, 4, Charsets.US_ASCII))
            assertEquals("$cue format", 1, header.getShort(20).toInt())
            assertEquals("$cue channels", 1, header.getShort(22).toInt())
            assertEquals("$cue rate", PttCuePlayer.RATE, header.getInt(24))
            assertEquals("$cue bits", 16, header.getShort(34).toInt())
            assertEquals("$cue data chunk", "data", String(file, 36, 4, Charsets.US_ASCII))
            assertEquals("$cue data size", file.size - PttCuePlayer.WAV_HEADER_BYTES, header.getInt(40))
        }
    }

    /** The microphone waits for it, so every millisecond here is speech the user loses. */
    @Test
    fun theStartCueIsAtMostTwoHundredMilliseconds() {
        val frames = (file(PttCue.START).size - PttCuePlayer.WAV_HEADER_BYTES) / 2
        assertTrue("$frames frames", frames <= PttCuePlayer.RATE / 5)
    }

    @Test
    fun onlyTheStartCueIsWaitedOut() {
        for (cue in PttCue.entries) {
            player.play(cue)
            assertEquals("$cue", cue == PttCue.START, speaker.played.last().second)
        }
    }

    @Test
    fun theStartCueIsTrueOnlyWhenItsSoundRan() {
        assertTrue(player.play(PttCue.START))
        speaker.answer = false
        assertFalse(player.play(PttCue.START))
    }

    /** The control: the sound would have run, and only the alarm volume is down. */
    @Test
    fun theStartCueIsFalseWhereAlarmsAreSilent() {
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 0, 0)
        assertFalse(player.play(PttCue.START))
        assertTrue(speaker.played.isEmpty())
    }

    /** Do Not Disturb's total silence mutes the stream and leaves its volume where it was. */
    @Test
    fun theStartCueIsFalseWhereAlarmsAreMuted() {
        shadowOf(audio).setIsStreamMute(AudioManager.STREAM_ALARM, true)
        assertFalse(player.play(PttCue.START))
        assertTrue(speaker.played.isEmpty())
    }

    /** The output still holds the cue's last samples when the track has handed them over; the microphone waits them out. */
    @Test
    fun theStartCueSettlesBeforeTheMicrophoneOpens() {
        val from = SystemClock.uptimeMillis() // Robolectric's clock: only a sleep moves it
        player.play(PttCue.START)
        assertTrue(SystemClock.uptimeMillis() - from >= 50)
    }

    @Test
    fun aCueRanOutOnceThePositionReachesItsEnd() {
        var at = 0
        assertTrue(AlarmCueSpeaker.ranOut(frames = 4_800, withinMs = 500) { at.also { at += 480 } })
    }

    /** A track that was made and started but never moved, or stopped short, opens no microphone. */
    @Test
    fun aCueThatStallsDidNotRunOut() {
        assertFalse(AlarmCueSpeaker.ranOut(frames = 4_800, withinMs = 500) { 0 })
        assertFalse(AlarmCueSpeaker.ranOut(frames = 4_800, withinMs = 500) { 4_799 })
    }
}
