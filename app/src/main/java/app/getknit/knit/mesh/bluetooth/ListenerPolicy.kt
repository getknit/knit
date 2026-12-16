package app.getknit.knit.mesh.bluetooth

/**
 * Whether this phone's Bluetooth stack may be asked to open and close L2CAP listeners freely (ADR 2026-12.7fay,
 * GitHub #70). The one seam: everything that keeps, parks or budgets a listener reads [keepsListener].
 *
 * Android 10's `btsock_l2cap_free_l` skips `BTA_JvL2capStopServer` for an LE CoC server socket, so each closed listener
 * keeps one of 15 LE channel slots, a GAP handle, a security record and a JV `sec_id` (shared with every app's RFCOMM)
 * until the Bluetooth process restarts. After about a dozen, Knit opens no listener and no app's RFCOMM connects
 * (reproduced on an API 29 image). Android 11 carries the fix in AOSP and in Qualcomm's branch, and a Qualcomm Android 11
 * phone took 289 opens in one Bluetooth process with none refused, so it rotates like every later one. Nothing an app can
 * read tells a fixed stack from a broken one, so the SDK level decides.
 */
internal class ListenerPolicy(
    sdk: Int,
) {
    /** A **no-churn stack**: one listener, kept through rotations and parked (never closed) while the plane is down. */
    val keepsListener: Boolean = sdk <= LAST_KEEPING_SDK

    companion object {
        /** Android 10 (`Build.VERSION_CODES.Q`); 11 and later rotate the PSM and close the old listener. */
        const val LAST_KEEPING_SDK = 29
    }
}

/**
 * How often a no-churn stack may open another listener after the first (ADR 2026-12.7fay): each one the stack killed may
 * have kept its slot, so the successful re-opens come at least [gapMs] after the last open, the gap doubling, and at most
 * [maxReopens] times until the adapter comes on again ([reset]). A listener that lived [longLifeMs] gives one back
 * ([onDied]): the budget bounds a stack that kills them one after another, not one lost now and then over weeks. A failed
 * open leaks nothing and is not counted. Elapsed clock. Not thread-safe: [PsmRotation] calls it under its monitor.
 */
internal class ReopenBudget(
    private val gapMs: Long = GAP_MS,
    private val maxReopens: Int = MAX_REOPENS,
    private val longLifeMs: Long = LONG_LIFE_MS,
) {
    private var openedAt: Long? = null
    private var reopens = 0

    /** When the next open may go (in the past: now), or null once the re-opens are spent. */
    fun opensAt(): Long? {
        val last = openedAt ?: return Long.MIN_VALUE
        return if (reopens >= maxReopens) null else last + (gapMs shl reopens)
    }

    fun onOpened(now: Long) {
        if (openedAt != null) reopens++
        openedAt = now
    }

    /** The listener opened last died at [now]. */
    fun onDied(now: Long) {
        val lived = now - (openedAt ?: return)
        if (lived >= longLifeMs && reopens > 0) reopens--
    }

    /** The stack started again, so what earlier listeners leaked went with it. */
    fun reset() {
        openedAt = null
        reopens = 0
    }

    companion object {
        const val GAP_MS = 60_000L
        const val MAX_REOPENS = 4
        const val LONG_LIFE_MS = 6 * 3_600_000L
    }
}
