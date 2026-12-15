package app.getknit.knit.ptt

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log

/**
 * A cue on the alarm stream, from a static [AudioTrack] that holds the whole sound. The track's own playback position
 * says the sound was taken by the output, which is what "no tone, no recording" (ADR 2026-12.9f2t) rests on: a track
 * that was created and started but never ran does not open the microphone.
 */
internal class AlarmCueSpeaker : PttCueSpeaker {
    private val lock = Any()
    private var playing: AudioTrack? = null

    override fun play(
        pcm: ByteArray,
        wait: Boolean,
    ): Boolean {
        // The press that wakes the button lands inside the "connected" cue: what still rings would be recorded.
        synchronized(lock) { playing }?.let(::end)
        val frames = pcm.size / FRAME_BYTES
        val ms = frames * MS_PER_S / PttCuePlayer.RATE
        val track = runCatching { start(pcm) }.onFailure { Log.w(TAG, "cue not played: $it") }.getOrNull() ?: return false
        synchronized(lock) { playing = track }
        if (wait) {
            val ran = ranOut(frames, ms + START_SLACK_MS) { track.playbackHeadPosition }
            end(track)
            return ran
        }
        // A short-lived thread keeps the caller from waiting on any cue but the start.
        Thread {
            SystemClock.sleep(ms + START_SLACK_MS)
            end(track)
        }.start()
        return true
    }

    // Null when the audio server would not take the track or its samples.
    private fun start(pcm: ByteArray): AudioTrack? {
        val track =
            AudioTrack
                .Builder()
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                ).setAudioFormat(
                    AudioFormat
                        .Builder()
                        .setSampleRate(PttCuePlayer.RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                ).setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size)
                .build()
        val started =
            runCatching {
                // A static track is ready only once it holds its samples.
                track.write(pcm, 0, pcm.size) == pcm.size && track.state == AudioTrack.STATE_INITIALIZED &&
                    track.run {
                        play()
                        playState == AudioTrack.PLAYSTATE_PLAYING
                    }
            }
        if (started.getOrDefault(false)) return track
        Log.w(TAG, "cue refused: ${started.exceptionOrNull() ?: "state ${track.state}"}")
        track.release()
        return null
    }

    // Idempotent: the cue that cuts this one off and the thread that would have ended it can both come here.
    private fun end(track: AudioTrack) {
        synchronized(lock) {
            if (playing !== track) return
            playing = null
            val _ = runCatching { track.pause() } // fades out; stop() would let a static track's tail click
            track.release()
        }
    }

    internal companion object {
        private const val TAG = "PttCue"
        private const val FRAME_BYTES = 2
        private const val MS_PER_S = 1_000L
        private const val POLL_MS = 5L

        // How much longer than its own length a cue may take: the output waking up.
        private const val START_SLACK_MS = 300L

        /** Waits for [position] to reach [frames]; false when it has not [withinMs] from now: the sound never ran out. */
        fun ranOut(
            frames: Int,
            withinMs: Long,
            position: () -> Int,
        ): Boolean {
            val until = SystemClock.elapsedRealtime() + withinMs
            while (true) {
                val at = position()
                if (at >= frames) return true
                if (SystemClock.elapsedRealtime() >= until) {
                    Log.w(TAG, "cue stuck at $at of $frames frames")
                    return false
                }
                SystemClock.sleep(POLL_MS)
            }
        }
    }
}
