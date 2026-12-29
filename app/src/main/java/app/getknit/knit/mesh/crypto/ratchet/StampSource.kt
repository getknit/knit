package app.getknit.knit.mesh.crypto.ratchet

/**
 * The last stamp a phone drew toward one peer in the session set, and the clock reading at that draw (the session-set
 * contract §8, "One stamp per seal", revision 147). Persisted on the peer's set record, in the seal's own unit.
 */
data class StampMark(
    val last: Long,
    val lastClock: Long,
)

/**
 * One stamp per seal toward a set peer (the session-set contract §8, revision 147): every frame's `sentAt`, its AAD's
 * and the `at` of any init the seal mints are draws from one counter per peer, so two of one phone's stamps toward a peer
 * neither tie nor invert. §3's option (b) compares exactly such a pair. Pure: the caller reads the clock, under the set's
 * lock, after it has decided to seal and before it seals, and persists the mark that comes back in the same unit.
 *
 * Kept per peer, on the peer's set record: the rule orders one peer's stamps, the mark is written in the unit that
 * already holds the peer's row, and a record that goes takes its mark with it.
 */
object StampSource {
    /** θ (§8): how far a clock reading may fall behind the last stamp before it is taken as a clock step back. */
    const val STEP_BACK_MS = 10_000L

    /**
     * The stamp a seal at [clock] draws after [mark]: the clock as read when nothing was drawn yet or when the clock
     * stepped back ([isStepBack], §13's edge), else `max(clock, last + 1)`.
     */
    fun draw(
        mark: StampMark?,
        clock: Long,
    ): Long =
        when {
            mark == null -> clock
            isStepBack(clock, mark.last, mark.lastClock) -> clock
            else -> maxOf(clock, mark.last + 1)
        }

    /**
     * Whether a reading of [clock] after a draw of [last] at [lastClock] is a clock step back: the clock went back, and the
     * last stamp now leads it by more than θ. A burst (the clock not going back) never is, however far its stamps lead;
     * a fast clock corrected back in pieces each under θ is, once the lead passes θ, so the lead stays within θ of the
     * clock. The rule awaits revision 148.
     */
    fun isStepBack(
        clock: Long,
        last: Long,
        lastClock: Long,
    ): Boolean = clock < lastClock && last - clock > STEP_BACK_MS

    /** The mark a draw of [stamp] at [clock] leaves. */
    fun after(
        stamp: Long,
        clock: Long,
    ): StampMark = StampMark(stamp, clock)
}
