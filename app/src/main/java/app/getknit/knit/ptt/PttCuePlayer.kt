package app.getknit.knit.ptt

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * The PTT button's cues (GitHub #71): a vibration plus a short tone on the **alarm** stream, which media volume does not
 * mute and Do Not Disturb's priority mode lets through (P9 probe, 2026-12-13: heard and felt with the screen off, in
 * forced deep Doze and under DND priority). The user's phone is in a pocket, so the cue is how they know the
 * microphone opened: [play] of [PttCue.START] is true only when the tone played, and [PttController] records nothing
 * otherwise. Alarm volume at zero, or DND's total silence, therefore leaves the button unable to record.
 *
 * Blocking: [PttCue.START] waits out its own tone, so the microphone opens after it and the tone is never recorded.
 * Call it from the session's one thread, never a binder thread.
 */
class PttCuePlayer(
    private val context: Context,
) {
    private val audio: AudioManager? = context.getSystemService(AudioManager::class.java)

    fun play(cue: PttCue): Boolean {
        val (tone, toneMs, buzz) = shape(cue)
        val vibrated = vibrate(buzz)
        val toned = audible() && tone(tone, toneMs)
        if (cue == PttCue.START) {
            // A vibration that did not throw is no proof it was felt (haptics can be off in Settings with the vibrator
            // still there), so the microphone opens only behind a tone that played.
            if (toned) SystemClock.sleep(toneMs + START_SETTLE_MS) else Log.w(TAG, "start cue: no tone, not opening")
            return toned
        }
        if (!vibrated && !toned) Log.w(TAG, "cue $cue: neither tone nor vibration")
        return vibrated || toned
    }

    // The alarm stream at zero, or DND's total silence, would swallow the tone: only the vibration is left.
    private fun audible(): Boolean {
        val a = audio ?: return false
        return a.getStreamVolume(AudioManager.STREAM_ALARM) > 0 && !a.isStreamMute(AudioManager.STREAM_ALARM)
    }

    private fun tone(
        tone: Int,
        ms: Long,
    ): Boolean {
        val generator = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, VOLUME) }.getOrNull() ?: return false
        val started = generator.startTone(tone, ms.toInt())
        // ToneGenerator plays on its own; releasing it at once would cut the tone. A short-lived release thread keeps
        // the caller from waiting on any cue but START.
        Thread {
            SystemClock.sleep(ms + RELEASE_SLACK_MS)
            generator.release()
        }.start()
        return started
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
            // The alarm class, as the tone's stream: DND's priority mode treats them alike.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                vibrator.vibrate(effect)
            }
        }.isSuccess
    }

    private data class Shape(
        val tone: Int,
        val toneMs: Long,
        val buzz: LongArray,
    )

    // Tone lengths and vibration patterns in ms: each cue's own shape, read once here.
    @Suppress("MagicNumber")
    private fun shape(cue: PttCue): Shape =
        when (cue) {
            PttCue.START -> Shape(ToneGenerator.TONE_PROP_BEEP, 150, longArrayOf(0, 80))
            PttCue.SENT -> Shape(ToneGenerator.TONE_PROP_ACK, 200, longArrayOf(0, 40, 60, 40))
            PttCue.CAPPED -> Shape(ToneGenerator.TONE_PROP_BEEP2, 300, longArrayOf(0, 40, 60, 40, 60, 40))
            PttCue.TOO_SHORT -> Shape(ToneGenerator.TONE_PROP_NACK, 200, longArrayOf(0, 30))
            PttCue.LINK_LOST -> Shape(ToneGenerator.TONE_SUP_RADIO_NOTAVAIL, 400, longArrayOf(0, 200, 100, 200))
            PttCue.CANCELLED -> Shape(ToneGenerator.TONE_PROP_NACK, 200, longArrayOf(0, 150))
            PttCue.NOTHING -> Shape(ToneGenerator.TONE_SUP_ERROR, 300, longArrayOf(0, 60, 60, 60))
            PttCue.FAILED -> Shape(ToneGenerator.TONE_SUP_ERROR, 500, longArrayOf(0, 300))
            PttCue.CONNECTED -> Shape(ToneGenerator.TONE_PROP_PROMPT, 150, longArrayOf(0, 20))
            PttCue.DISARMED -> Shape(ToneGenerator.TONE_SUP_RADIO_NOTAVAIL, 600, longArrayOf(0, 300, 150, 300))
        }

    private companion object {
        const val TAG = "PttCue"
        const val VOLUME = 90
        const val START_SETTLE_MS = 50L
        const val RELEASE_SLACK_MS = 100L
    }
}
