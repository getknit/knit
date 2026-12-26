package app.getknit.knit.ptt

import android.content.Context
import android.os.PowerManager

/**
 * [PttAwake] over a partial wake lock. It lets go by itself soon after the longest note could have been sent. Not
 * reference-counted: letting go of a counted one that has already lapsed throws.
 */
internal class PttWakeLock(
    context: Context,
    private val timeoutMs: Long = PttLimits().noteCapMs + SEND_MS,
) : PttAwake {
    private val lock =
        context
            .getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
            ?.apply { setReferenceCounted(false) }

    override fun hold() {
        val _ = runCatching { lock?.acquire(timeoutMs) }
    }

    override fun release() {
        val _ = runCatching { lock?.takeIf { it.isHeld }?.release() }
    }

    private companion object {
        const val TAG = "knit:ptt-note"

        /** Closing the recorder, sealing the note and handing it to the mesh. */
        const val SEND_MS = 15_000L
    }
}
