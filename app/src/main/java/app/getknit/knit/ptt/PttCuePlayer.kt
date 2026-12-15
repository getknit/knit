package app.getknit.knit.ptt

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.annotation.RawRes
import app.getknit.knit.R

/** Where a cue's sound comes out: [AlarmCueSpeaker] on a phone. */
interface PttCueSpeaker {
    /**
     * Starts [pcm] (16-bit mono at [PttCuePlayer.RATE]), cutting off a cue still playing. With [wait], returns once the
     * speaker has taken all of it, and true only if it did; without, true once it started.
     */
    fun play(
        pcm: ByteArray,
        wait: Boolean,
    ): Boolean
}

/**
 * The PTT button's cues (GitHub #71): a vibration plus one of Knit's own short sounds on the **alarm** stream, which
 * media volume does not mute and Do Not Disturb's priority mode lets through (P9 probe, 2026-12-13: heard and felt with
 * the screen off, in forced deep Doze and under DND priority). The user's phone is in a pocket, so the cue is how they
 * know the microphone opened: [play] of [PttCue.START] is true only when the sound played to its end, and
 * [PttController] records nothing otherwise. Alarm volume at zero, or DND's total silence, therefore leaves the button
 * unable to record.
 *
 * The sounds are `res/raw/knit_ptt_*.wav`, rendered by `scripts/gen-notification-sound.py` in the felt of Knit's message
 * sound (ADR 2026-10.xukf).
 *
 * Blocking: [PttCue.START] waits out its own sound, so the microphone opens after it and the sound is never recorded.
 * Call it from the session's one thread, never a binder thread.
 */
class PttCuePlayer(
    private val context: Context,
    private val speaker: PttCueSpeaker = AlarmCueSpeaker(),
) {
    private val audio: AudioManager? = context.getSystemService(AudioManager::class.java)

    // Read once each, on the session's thread: a press must not wait on storage twice.
    private val sounds = mutableMapOf<PttCue, ByteArray>()

    fun play(cue: PttCue): Boolean {
        val shape = shape(cue)
        val vibrated = vibrate(shape.buzz)
        val toned = audible() && speaker.play(sound(cue, shape.sound), wait = cue == PttCue.START)
        if (cue == PttCue.START) {
            // A vibration that did not throw is no proof it was felt (haptics can be off in Settings with the vibrator
            // still there), so the microphone opens only behind a sound that played.
            if (toned) SystemClock.sleep(START_SETTLE_MS) else Log.w(TAG, "start cue: no sound, not opening")
            return toned
        }
        if (!vibrated && !toned) Log.w(TAG, "cue $cue: neither sound nor vibration")
        return vibrated || toned
    }

    // The alarm stream at zero, or DND's total silence, would swallow the sound: only the vibration is left.
    private fun audible(): Boolean {
        val a = audio ?: return false
        return a.getStreamVolume(AudioManager.STREAM_ALARM) > 0 && !a.isStreamMute(AudioManager.STREAM_ALARM)
    }

    private fun sound(
        cue: PttCue,
        @RawRes res: Int,
    ): ByteArray =
        sounds.getOrPut(cue) {
            val wav = context.resources.openRawResource(res).use { it.readBytes() }
            wav.copyOfRange(WAV_HEADER_BYTES, wav.size)
        }

    private fun vibrate(pattern: LongArray): Boolean {
        val vibrator: Vibrator =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                context.getSystemService(Vibrator::class.java)
            } ?: return false
        if (!vibrator.hasVibrator()) return false
        val effect = VibrationEffect.createWaveform(pattern, -1)
        return runCatching {
            // The alarm class, as the sound's stream: DND's priority mode treats them alike.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                vibrator.vibrate(effect)
            }
        }.isSuccess
    }

    private class Shape(
        @param:RawRes val sound: Int,
        val buzz: LongArray,
    )

    // Vibration patterns in ms: each cue's own shape, read once here.
    @Suppress("MagicNumber")
    private fun shape(cue: PttCue): Shape =
        when (cue) {
            PttCue.START -> Shape(R.raw.knit_ptt_start, longArrayOf(0, 80))
            PttCue.SENT -> Shape(R.raw.knit_ptt_sent, longArrayOf(0, 40, 60, 40))
            PttCue.CAPPED -> Shape(R.raw.knit_ptt_capped, longArrayOf(0, 40, 60, 40, 60, 40))
            PttCue.TOO_SHORT -> Shape(R.raw.knit_ptt_too_short, longArrayOf(0, 30))
            PttCue.LINK_LOST -> Shape(R.raw.knit_ptt_link_lost, longArrayOf(0, 200, 100, 200))
            PttCue.CANCELLED -> Shape(R.raw.knit_ptt_cancelled, longArrayOf(0, 150))
            PttCue.NOTHING -> Shape(R.raw.knit_ptt_nothing, longArrayOf(0, 60, 60, 60))
            PttCue.FAILED -> Shape(R.raw.knit_ptt_failed, longArrayOf(0, 300))
            PttCue.CONNECTED -> Shape(R.raw.knit_ptt_connected, longArrayOf(0, 20))
            PttCue.DISARMED -> Shape(R.raw.knit_ptt_disarmed, longArrayOf(0, 300, 150, 300))
        }

    companion object {
        private const val TAG = "PttCue"

        // What the speaker still holds when the track has handed over its last sample.
        private const val START_SETTLE_MS = 50L

        /** The cues' sample rate: 16-bit mono PCM behind a plain 44-byte WAV header, as the generator writes them. */
        const val RATE = 24_000

        /** The canonical WAV header's length; `PttCuePlayerTest` holds every cue file to it. */
        const val WAV_HEADER_BYTES = 44
    }
}
