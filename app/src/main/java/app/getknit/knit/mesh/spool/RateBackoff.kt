package app.getknit.knit.mesh.spool

/**
 * A relay's `rate` answers to one id, backed off: after each, the id may go again no sooner than now plus the larger
 * of the relay's `retryMs` (at most [MAX_STEP_MS]) and a step that starts at [FIRST_STEP_MS] and doubles with each `rate`
 * in a row, to [MAX_STEP_MS]. Only a store resets it. Outside the count of what a relay was sent ([UploadMemo]): an honest
 * bucket's `rate` clears in seconds. Bounded at [cap] ids, the oldest first. Pure, over the pacer's monotonic clock.
 */
internal class RateBackoff(
    private val clock: () -> Long,
    private val cap: Int = UploadMemo.CAP,
) {
    private class Step(
        val stepMs: Long,
        val nextAt: Long,
    )

    private val steps = LinkedHashMap<String, Step>()

    /** [idHex] drew `rate`, with the relay's [retryMs]. */
    @Synchronized
    fun rated(
        idHex: String,
        retryMs: Long?,
    ) {
        val now = clock()
        val step = steps.remove(idHex)?.let { (it.stepMs * 2).coerceAtMost(MAX_STEP_MS) } ?: FIRST_STEP_MS
        steps[idHex] = Step(step, now + maxOf((retryMs ?: 0L).coerceIn(0L, MAX_STEP_MS), step))
        while (steps.size > cap) steps.remove(steps.keys.first())
    }

    /** Whether [idHex] must wait out its back-off still. */
    @Synchronized
    fun waiting(idHex: String): Boolean = (steps[idHex]?.nextAt ?: Long.MIN_VALUE) > clock()

    /** [idHex] was stored: its back-off is over. */
    @Synchronized
    fun stored(idHex: String) {
        steps.remove(idHex)
    }

    companion object {
        const val FIRST_STEP_MS = 5_000L
        const val MAX_STEP_MS = 60 * 60_000L
    }
}
