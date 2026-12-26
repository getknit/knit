package app.getknit.knit.ui.voice

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whose voice note has the microphone: a chat's composer or the hardware PTT button (GitHub #71). The chat's wins, since
 * its user is looking at it. A chat that begins ends the button's recording and drops it, and the button never begins
 * while a chat records.
 *
 * A turn lasts exactly as long as the recording that took it ([hold]), so nothing outside the recording can leave it
 * taken: not a send that throws, nor a button session that died.
 */
internal class MicTurn(
    private val waitMs: Long = WAIT_MS,
) {
    enum class Who { CHAT, BUTTON }

    private class Holder(
        val who: Who,
        val drop: () -> Unit,
    ) {
        val done = CompletableDeferred<Unit>()
    }

    // Guarded by itself; never held across a suspension.
    private val holders = mutableListOf<Holder>()

    /** Whether a chat's recording has the microphone, or is opening or closing it. */
    fun chatHolds(): Boolean = synchronized(holders) { holders.any { it.who == Who.CHAT } }

    /**
     * Runs [recording], from before the microphone opens until it is free again, as [who]'s turn. False, with nothing
     * run, when [who] is the button and a chat holds it. [drop] ends this recording without keeping it, from any thread.
     *
     * The button's recording is told to end at once and waited for, [waitMs] at most: a media process that hangs over
     * closing it must not cost the chat its microphone until Knit restarts, and what it still hears is dropped.
     */
    suspend fun hold(
        who: Who,
        drop: () -> Unit,
        recording: suspend () -> Unit,
    ): Boolean {
        val mine = Holder(who, drop)
        val giving =
            synchronized(holders) {
                if (who == Who.BUTTON && holders.any { it.who == Who.CHAT }) return false
                holders += mine
                if (who == Who.CHAT) holders.filter { it.who == Who.BUTTON } else emptyList()
            }
        try {
            giving.forEach { it.drop() }
            if (withTimeoutOrNull(waitMs) { giving.forEach { it.done.await() } } == null) {
                Log.w(TAG, "the button's recording has not closed in $waitMs ms; opening the chat's beside it")
                // Waited for once: a recording that hangs for good must not cost every later one of the chat's the same wait.
                synchronized(holders) { holders -= giving.toSet() }
            }
            recording()
        } finally {
            synchronized(holders) { holders -= mine }
            mine.done.complete(Unit)
        }
        return true
    }

    companion object {
        /** The process's one microphone: every recorder the app makes takes its turn here. */
        val app = MicTurn()

        // Under half of VoiceRecorder.OPEN_TIMEOUT_MS, so the chat's own microphone still has time to open after it.
        private const val WAIT_MS = 2_000L
        private const val TAG = "MicTurn"
    }
}
