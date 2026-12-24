package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.mesh.TransportHealth

/**
 * When a plane that is up with no L2CAP listener tries for one again (ADR 2026-12.7fay). A bring-up whose open failed
 * used to air nothing for the rest of the session: no listener means no advert, and nothing woke the plane to ask again.
 * Read on the transport's advert loop ([poll]): the first retry [baseMs] after the failure, doubling to [capMs]; a
 * listener that died ([onLost]) is replaced after [settleMs], since the loop of a stack that went down ends some 10 ms
 * before the adapter's off broadcast; a heal makes it due now. On a no-churn stack never before [PsmRotation.opensAt].
 *
 * Elapsed clock. Pure and thread-safe; it calls out only to [log], one line per change.
 */
internal class ListenerKeeper(
    private val baseMs: Long = BASE_MS,
    private val capMs: Long = CAP_MS,
    private val settleMs: Long = SETTLE_MS,
    private val log: (String) -> Unit = {},
) {
    private var missingSince: Long? = null
    private var dueAt = 0L
    private var tries = 0

    // When the next open goes as the last [poll] saw it; null while there is nothing to wait for.
    private var nextAt: Long? = null

    // The deadline last logged, or [NEVER] for the spent line.
    private var said: Long? = null

    /** A bring-up: what the last session or stack was missing is over. */
    @Synchronized
    fun start() = reset()

    /** The listener died at [now], with the plane up. */
    @Synchronized
    fun onLost(now: Long) {
        reset()
        missingSince = now
        dueAt = now + settleMs
    }

    /** A heal: a listener known to be missing is due now (still within [PsmRotation.opensAt]). */
    @Synchronized
    fun dueNow(now: Long) {
        if (missingSince != null) dueAt = now
    }

    /**
     * Whether to open one now; a true answer books the next try. With the radio down or a listener there, nothing is
     * missing; while a rotation is [pending] it is that rotation's to open one, and its end wakes the loop.
     */
    @Synchronized
    fun poll(
        now: Long,
        radioUp: Boolean,
        pending: Boolean,
        listening: Boolean,
        opensAt: Long?,
    ): Boolean {
        nextAt = null
        if (!radioUp || listening) {
            if (listening) missingSince?.let { log("bt listener back after ${now - it}ms") }
            reset()
            return false
        }
        return !pending && missing(now, opensAt)
    }

    /** [poll] with the radio up, nothing pending and no listener. */
    private fun missing(
        now: Long,
        opensAt: Long?,
    ): Boolean {
        if (missingSince == null) {
            missingSince = now
            dueAt = now + baseMs
        }
        if (opensAt == null) {
            if (said != NEVER) log("bt listener none, no more opens until the adapter comes on")
            said = NEVER
            return false
        }
        val at = maxOf(dueAt, opensAt)
        if (now < at) {
            nextAt = at
            sayRetry(now, at)
            return false
        }
        tries++
        dueAt = now + backoff(tries)
        nextAt = dueAt
        return true
    }

    /** How long the loop may sleep for this, at least a second; null when nothing is due. */
    @Synchronized
    fun waitMs(now: Long): Long? = nextAt?.let { (it - now).coerceAtLeast(MIN_WAIT_MS) }

    // Once per deadline, and not again for each one at the cap.
    private fun sayRetry(
        now: Long,
        at: Long,
    ) {
        if (said == at) return
        said = at
        if (tries == 0 || backoff(tries - 1) < capMs) log("bt listener none, retry in ${at - now}ms")
    }

    private fun backoff(n: Int): Long = minOf(baseMs shl minOf(n, MAX_DOUBLINGS), capMs)

    private fun reset() {
        missingSince = null
        tries = 0
        nextAt = null
        said = null
    }

    companion object {
        const val BASE_MS = 10_000L
        const val CAP_MS = 300_000L
        const val SETTLE_MS = 2_500L
        private const val MIN_WAIT_MS = 1_000L
        private const val MAX_DOUBLINGS = 16
        private const val NEVER = Long.MAX_VALUE
    }
}

/**
 * The Bluetooth plane's health, from whether the adapter is on, whether Android 10/11 lets its scan hear anything, and
 * whether a listener is there to advertise: the one writer of it, one step at a time, so a worker's failure is never
 * overwritten by the bring-up it raced. [radio] is called before a bring-up opens anything and assumes it will; [refresh]
 * after each attempt, with what [listening] says then; [scanBlock] with each block [ScanAccess] publishes (GitHub #72).
 *
 * The order, first that holds: the radio off is Unavailable; the Location switch off is LocationOff (the user's to flip,
 * so it outranks the rest); the app-op refused off screen is ForegroundOnly (opening Knit lifts it); no listener is
 * Degraded; else Healthy. The radio going off forgets the block, and the bring-up after it reads it again.
 */
internal class ListenerHealth(
    private val listening: () -> Boolean,
    private val publish: (TransportHealth) -> Unit,
) {
    private var on = false
    private var missing = false
    private var block: ScanBlock? = null

    @Synchronized
    fun radio(on: Boolean) {
        this.on = on
        missing = false
        if (!on) block = null
        tell()
    }

    @Synchronized
    fun refresh() {
        missing = !listening()
        tell()
    }

    @Synchronized
    fun scanBlock(block: ScanBlock?) {
        this.block = block
        tell()
    }

    private fun tell() =
        publish(
            when {
                !on -> TransportHealth.Unavailable
                block == ScanBlock.LOCATION_OFF -> TransportHealth.LocationOff
                block == ScanBlock.OFF_SCREEN -> TransportHealth.ForegroundOnly
                missing -> TransportHealth.Degraded
                else -> TransportHealth.Healthy
            },
        )
}
