package app.getknit.knit.mesh.spool

import kotlinx.coroutines.delay

/**
 * How fast one connection sends `push` and `aput` records (spec S-6.4-4; the session-set contract's stage 3e). knit-spool
 * charges both to one bucket per connection (`SPOOL_RATE_PUSHES`: 10 a second, a burst of four times that) and strikes a
 * connection once per record it refuses `rate`; eight strikes in ten seconds close it. The rate isn't in HELLO, so this
 * paces to the reference daemon's: an estimate that starts full on each connection, refills at [RATE_PER_SECOND] up to
 * [BURST], and is drained by every `rate` the spool answers, since the spool's bucket is then empty. Before, a fan-out drain
 * pushed back to back and struck about every second push past the burst. Pure, over an injected monotonic clock; one per
 * connection, guarded by its own monitor.
 */
internal class PushPacer(
    private val clock: () -> Long,
) {
    private var tokens = BURST
    private var refilledAt = Long.MIN_VALUE

    /** Whether a record may go now; if so it is charged. 0 when it may, else how long until it might (at least 1 ms). */
    @Synchronized
    fun take(): Long {
        val now = clock()
        if (refilledAt !=
            Long.MIN_VALUE
        ) {
            tokens = (tokens + (now - refilledAt).coerceAtLeast(0) * RATE_PER_SECOND / MS_PER_SECOND).coerceAtMost(BURST)
        }
        refilledAt = now
        if (tokens >= 1.0) {
            tokens -= 1.0
            return 0L
        }
        return ((1.0 - tokens) * MS_PER_SECOND / RATE_PER_SECOND).toLong() + 1
    }

    /** The spool refused a record `rate`: its bucket is empty, so ours is too. */
    @Synchronized
    fun onRate() {
        tokens = 0.0
        refilledAt = clock()
    }

    companion object {
        /** The reference daemon's push rate per second (`SPOOL_RATE_PUSHES`). */
        const val RATE_PER_SECOND = 10.0

        /** The reference daemon's push burst: four times its rate. */
        const val BURST = 4 * RATE_PER_SECOND

        private const val MS_PER_SECOND = 1_000.0
    }
}

/** Waits for a token, then [block]; a `rate` answer drains the estimate, since the spool's bucket is then empty. */
internal suspend fun PushPacer.paced(block: suspend () -> SpoolReply): SpoolReply {
    while (true) {
        val wait = take()
        if (wait == 0L) break
        delay(wait)
    }
    return block().also { if (it is SpoolReply.Failed && it.code == SpoolErrCode.RATE) onRate() }
}
