package app.getknit.knit.mesh.spool

import kotlinx.coroutines.Job

/**
 * How fast this phone sends `sub` records to one spool (the session-set contract §11, revisions 124, 125 and 128; iOS's
 * D1b notes). A spool takes records from a bucket and strikes a connection once per record it refuses `rate`; eight
 * strikes in ten seconds close it. The rate isn't in HELLO, so this paces to the reference daemon's: an estimate of the
 * bucket that starts at [BURST] tokens, refills at [RATE_PER_SECOND], and is full on each connection. A record costs one
 * token, and one more per entry after the first. Besides that, at most [MAX_RECORDS] records in any [WINDOW_MS].
 *
 * Every `rate` drains the estimate. A whole record refused also halves its size, since the spool's bucket is smaller than
 * assumed; a `rate` on one entry never does, because a spool's new-scope bucket answers that way and a first join with
 * many scopes would otherwise starve. A pass that met no `rate` doubles the size back, up to [BURST]. Pure, over an
 * injected clock; one per worker, guarded by its own monitor.
 */
internal class SubPacer(
    private val clock: () -> Long,
) {
    private var size = BURST.toDouble()
    private var tokens = size
    private var refilledAt = Long.MIN_VALUE
    private val sentAt = ArrayDeque<Long>()
    private var rated = false

    /** A new connection: the estimate is full again, its size kept. */
    @Synchronized
    fun onConnected() {
        tokens = size
        refilledAt = clock()
    }

    /**
     * Whether a record of [entries] entries may go now; if so it is charged. Null when it may, else how long until it
     * might (at least one millisecond).
     */
    @Synchronized
    fun take(entries: Int): Long? {
        val now = clock()
        refill(now)
        // The window counts inclusively, as the reference daemon's does: a record leaves it only past [WINDOW_MS]. A record
        // stamped ahead of [now] (a clock that stepped back) leaves with the ones it outlived.
        while (sentAt.isNotEmpty() && (now - sentAt.first() > WINDOW_MS || sentAt.first() > now)) sentAt.removeFirst()
        // A record larger than the estimate (after halvings) goes once the estimate is full, or it never would.
        val cost = entries.coerceAtLeast(1).toDouble().coerceAtMost(size)
        val windowWait = if (sentAt.size >= MAX_RECORDS) sentAt.first() + WINDOW_MS + 1 - now else 0L
        val tokenWait = if (tokens >= cost) 0L else ((cost - tokens) * MS_PER_SECOND / RATE_PER_SECOND).toLong() + 1
        val wait = maxOf(windowWait, tokenWait)
        return if (wait > 0) wait else charge(now, cost)
    }

    /** The spool refused `rate`: the estimate is drained, and halved if it was a whole [record]. */
    @Synchronized
    fun onRate(record: Boolean) {
        tokens = 0.0
        refilledAt = clock()
        rated = true
        if (record) size = (size / 2).coerceAtLeast(1.0)
    }

    /** A pass ended having sent at least one record: with no `rate` since the last, the size doubles back toward [BURST]. */
    @Synchronized
    fun endPass() {
        if (!rated) size = (size * 2).coerceAtMost(BURST.toDouble())
        rated = false
    }

    /** The estimate's size now, for the tests. */
    @Synchronized
    fun size(): Double = size

    private fun charge(
        now: Long,
        cost: Double,
    ): Long? {
        tokens -= cost
        sentAt.addLast(now)
        return null
    }

    private fun refill(now: Long) {
        if (refilledAt != Long.MIN_VALUE) {
            tokens = (tokens + (now - refilledAt).coerceAtLeast(0) * RATE_PER_SECOND / MS_PER_SECOND).coerceAtMost(size)
        }
        refilledAt = now
    }

    companion object {
        /** The reference daemon's record burst: 4 × its rate (`SPOOL_RATE_RECORDS`). */
        const val BURST = 200

        /** The reference daemon's record rate per second. */
        const val RATE_PER_SECOND = 50.0

        /** `sub` records at most in any [WINDOW_MS]: one under the reference daemon's eight strikes. */
        const val MAX_RECORDS = 7

        const val WINDOW_MS = 10_000L

        /** The `rate` hold on a `sub` entry when the spool gave no `retryMs`, and its floor and cap (revision 125). */
        const val RATE_HOLD_MIN_MS = 5_000L
        const val RATE_HOLD_MAX_MS = 60_000L

        private const val MS_PER_SECOND = 1_000.0
    }
}

/**
 * One pending wake with the earliest deadline wins ([ScopeSync]'s next `sub` pass): a later deadline waits behind the one
 * already set, and a sooner one cancels and replaces it. A deadline whose job has ended leaves room for any new one.
 */
internal class EarliestDeadline {
    private var due = Long.MAX_VALUE
    private var job: Job? = null

    /** Sets [at] as the deadline if it is the earliest live one, launching its job with [launch]; true when it did. */
    @Synchronized
    fun schedule(
        at: Long,
        launch: () -> Job,
    ): Boolean {
        if (job?.isActive == true && due <= at) return false
        job?.cancel()
        due = at
        job = launch()
        return true
    }
}
