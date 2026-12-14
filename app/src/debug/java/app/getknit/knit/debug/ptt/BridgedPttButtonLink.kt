package app.getknit.knit.debug.ptt

import android.os.SystemClock
import app.getknit.knit.ptt.PttButtonEvent
import app.getknit.knit.ptt.PttButtonLink
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Debug builds only (GitHub #71): the real button link, with presses the debug bridge makes merged into its events, so
 * an emulator trial needs no button. Pressing through here is still subject to arming: the session reads these events
 * only while `PttService` holds the microphone's foreground state, which only Knit's UI starts.
 */
class BridgedPttButtonLink(
    private val inner: PttButtonLink,
) : PttButtonLink by inner {
    private val injected = Channel<PttButtonEvent>(Channel.UNLIMITED)

    override val events: Flow<PttButtonEvent> = merge(inner.events, injected.receiveAsFlow())

    /** Sends [op] (down, up, lost, linkup) as if the button had; false for an op it doesn't know. */
    fun inject(op: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        val event =
            when (op) {
                "down" -> PttButtonEvent.Down(now)
                "up" -> PttButtonEvent.Up(now)
                "lost" -> PttButtonEvent.LinkLost(now)
                "linkup" -> PttButtonEvent.LinkUp(now)
                else -> return false
            }
        return injected.trySend(event).isSuccess
    }

    companion object {
        @Volatile
        var current: BridgedPttButtonLink? = null
    }
}
