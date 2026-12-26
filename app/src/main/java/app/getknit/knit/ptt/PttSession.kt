package app.getknit.knit.ptt

import android.os.SystemClock
import android.util.Log
import app.getknit.knit.data.settings.PttPreferenceStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The walkie as a PTT press sees it: null where this build has no walkie. */
interface PttWalkie {
    fun serving(): Boolean

    suspend fun press(): Boolean

    suspend fun release()

    suspend fun cancel()
}

/** The voice note a press records where no walkie session is up ([PttNoteSender]); null and none is ever recorded. */
interface PttNotes {
    /** Whether the pinned conversation may get a note now, asked afresh; [start] records for the one this answered on. */
    suspend fun targetValid(): Boolean

    suspend fun start(): Boolean

    /** Stops the recording and sends it. Never throws but to be cancelled, and leaves the microphone closed. */
    suspend fun send(): PttNoteResult

    suspend fun cancel()

    /** Why the note being recorded can no longer go out, or null when it can or none is. Asked about once a second. */
    fun mustStop(): PttStop?

    /** Keeps an eye on the pinned conversation while the button is armed. Runs until cancelled, and never throws else. */
    suspend fun watch()
}

/**
 * The armed button (GitHub #71): owns the [PttController], feeds it the [link]'s events in order, ticks its caps and
 * the arming expiry, and tells it when a call starts or a walkie session connects. Process-lifetime (a Koin single);
 * armed only while `PttService` holds the microphone's foreground state, which calls [arm] once that state is held and
 * [serviceStopping] as it goes.
 *
 * Every controller call takes [lock] on [dispatcher] (one thread): the controller suspends inside a press (opening the
 * walkie's microphone), and a tick or a link event arriving meanwhile must wait, not interleave.
 */
class PttSession(
    private val link: PttButtonLink,
    private val store: PttPreferenceStore,
    private val cues: (PttCue) -> Boolean,
    private val walkie: PttWalkie?,
    private val notes: PttNotes?,
    // Whether a live Knit call, or any phone call, holds the microphone, given whether a walkie session is serving: a
    // walkie's own call explains only MODE_IN_COMMUNICATION, never a phone call ringing or up beside it.
    private val callHoldsMic: (walkieServing: Boolean) -> Boolean,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    limits: PttLimits = PttLimits(),
) {
    private val lock = Mutex()
    private val _armed = MutableStateFlow(false)

    /** Whether the button is armed. False again on a disarm by limit: `PttService` stops when it goes false. */
    val armed: StateFlow<Boolean> = _armed.asStateFlow()

    private val _lastDisarm = MutableStateFlow<PttDisarm?>(null)

    /** Why the button last disarmed on its own, for the settings screen: null again at the next arming. */
    val lastDisarm: StateFlow<PttDisarm?> = _lastDisarm.asStateFlow()

    val linkState: StateFlow<PttLinkState> get() = link.state
    val battery: StateFlow<Int?> get() = link.battery

    /** Counts the armings, so a service that is going away ends only the one it held ([serviceStopping]). */
    @Volatile
    var armings = 0
        private set

    private var mode = PttMode.HOLD
    private val controller = PttController(actions(), mode = { mode }, limits = limits)
    private var running: Job? = null

    /** Whether a capture is open, for the debug bridge. */
    val capturing: Boolean get() = controller.capturing

    /**
     * Arms the paired button. False when none is paired. Called by `PttService` once it holds the microphone's
     * foreground state, never from the background.
     */
    suspend fun arm(): Boolean {
        lock.withLock {
            if (_armed.value) return true
            // Read under the lock, so a button forgotten while this waited is not armed.
            val device = store.device.first() ?: return false
            mode = store.mode.first()
            controller.armed(clock())
            armings++
            _armed.value = true
            _lastDisarm.value = null
            link.arm(device)
            running?.cancel()
            running = scope.launch(dispatcher) { run(device) }
        }
        Log.i(TAG, "armed")
        return true
    }

    private suspend fun run(device: PttDeviceRef) =
        coroutineScope {
            launch { disarmOnceNot(device) }
            launch { link.events.collect { e -> lock.withLock { controller.on(e) } } }
            launch { watch() }
            // Followed while armed: a capture keeps the mode it opened in, and the next press takes the new one.
            launch { store.mode.collect { m -> lock.withLock { mode = m } } }
            launch { notes?.watch() }
        }

    // The button was forgotten or another one chosen, whenever that lands: an arming that read the old one just before must
    // not outlive it, armed for a button the settings screen no longer shows.
    private suspend fun disarmOnceNot(device: PttDeviceRef) {
        store.device.first { it != device }
        lock.withLock {
            controller.stop(PttStop.DISARMED, clock())
            off()
        }
    }

    /** Disarmed from the notification or the settings screen: a capture is cancelled. */
    suspend fun disarm() = end(PttStop.DISARMED)

    /**
     * The armed service is going away, whoever stopped it: a capture is cancelled. [arming] is the [armings] it saw as it
     * went: one made since belongs to the service that follows it, and stays.
     */
    suspend fun serviceStopping(arming: Int) = end(PttStop.SERVICE_STOPPED, arming)

    private suspend fun end(
        why: PttStop,
        only: Int? = null,
    ) {
        // Off inside the lock too: an arming that waited on it must not have its link closed after it.
        scope
            .launch(dispatcher) {
                lock.withLock {
                    if (only != null && only != armings) return@withLock
                    controller.stop(why, clock())
                    off()
                }
            }.join()
    }

    private fun off() {
        _armed.value = false
        running?.cancel()
        running = null
        link.disarm()
        Log.i(TAG, "disarmed")
    }

    // About once a second while armed: the caps and the arming expiry, the edges of a walkie connecting and a call taking
    // the microphone, and a note whose conversation or microphone went, each of which ends a note being recorded.
    private suspend fun watch() {
        var wasWalkie = walkie?.serving() == true
        var wasCall = callHoldsMic(walkie?.serving() == true)
        while (scope.isActive && _armed.value) {
            delay(TICK_MS) // stretches: a tick held over a CPU suspend only checks later; every time read is elapsedRealtime
            val now = clock()
            val isWalkie = walkie?.serving() == true
            val isCall = callHoldsMic(isWalkie)
            lock.withLock {
                if (isCall && !wasCall) controller.stop(PttStop.CALL_STARTING, now)
                notes?.mustStop()?.let { controller.stop(it, now) }
                if (isWalkie && !wasWalkie) controller.stop(PttStop.WALKIE_CONNECTED, now)
                controller.tick(now)
            }
            wasWalkie = isWalkie
            wasCall = isCall
        }
    }

    private fun actions() =
        object : PttActions {
            override fun walkieServing() = walkie?.serving() == true

            override fun callHoldsMic() = this@PttSession.callHoldsMic(walkieServing())

            override suspend fun targetValid() = notes?.targetValid() == true

            override fun cue(cue: PttCue) = cues(cue)

            override suspend fun walkiePress() = walkie?.press() == true

            override suspend fun walkieRelease() {
                walkie?.release()
            }

            override suspend fun walkieCancel() {
                walkie?.cancel()
            }

            override suspend fun noteStart() = notes?.start() == true

            override suspend fun noteSend() = notes?.send() ?: PttNoteResult.FAILED

            override suspend fun noteCancel() {
                notes?.cancel()
            }

            // Called inside the controller, under the lock: only flips state; the service sees [armed] go false.
            override fun disarm(why: PttDisarm) {
                _lastDisarm.value = why
                off()
            }

            override fun log(line: String) {
                Log.i(TAG, line)
            }
        }

    private companion object {
        const val TAG = "PttSession"
        const val TICK_MS = 1_000L
    }
}
