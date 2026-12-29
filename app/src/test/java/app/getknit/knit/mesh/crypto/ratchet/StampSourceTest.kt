package app.getknit.knit.mesh.crypto.ratchet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session-set contract §8, revision 147: one stamp per seal, from one source per peer. */
class StampSourceTest {
    /** A run of draws, each at [clocks]' reading, from [start]; the stamps drawn. */
    private fun draws(
        start: StampMark?,
        vararg clocks: Long,
    ): List<Long> {
        var mark = start
        return clocks.map { clock ->
            StampSource.draw(mark, clock).also { mark = StampSource.after(it, clock) }
        }
    }

    @Test
    fun theFirstDrawIsTheClock() = assertEquals(T, StampSource.draw(null, T))

    @Test
    fun aBurstInOneMillisecondNeverTies() {
        val stamps = draws(null, T, T, T, T)
        assertEquals(listOf(T, T + 1, T + 2, T + 3), stamps)
    }

    @Test
    fun aClockPastTheLastStampIsTakenAsRead() = assertEquals(listOf(T, T + 5_000), draws(null, T, T + 5_000))

    @Test
    fun aStepBackInsideThetaKeepsTheOrder() {
        val stamps = draws(null, T, T - StampSource.STEP_BACK_MS + 1)
        assertEquals(listOf(T, T + 1), stamps)
    }

    @Test
    fun aStepBackOfExactlyThetaIsStillABurst() {
        val stamps = draws(null, T, T - StampSource.STEP_BACK_MS)
        assertEquals(listOf(T, T + 1), stamps)
    }

    @Test
    fun aStepBackPastThetaTakesTheClockAsRead() {
        val back = T - StampSource.STEP_BACK_MS - 1
        assertEquals(listOf(T, back), draws(null, T, back))
    }

    /** A burst that leads the clock by more than θ is compared with the last draw's clock, so it never reads as a step. */
    @Test
    fun aLongBurstLeadingTheClockIsNoStep() {
        val start = StampMark(last = T + 2 * StampSource.STEP_BACK_MS, lastClock = T)
        val stamps = draws(start, T, T, T)
        assertEquals(
            listOf(T + 2 * StampSource.STEP_BACK_MS + 1, T + 2 * StampSource.STEP_BACK_MS + 2, T + 2 * StampSource.STEP_BACK_MS + 3),
            stamps,
        )
    }

    /**
     * A fast clock corrected back in pieces each under θ, with a seal after every piece: the stamps never lead the clock
     * by more than θ (and the burst's millisecond), so carriers never see them future-dated.
     */
    @Test
    fun aDescentInPiecesUnderThetaStaysWithinThetaOfTheClock() {
        val piece = 1_000L
        val clocks = LongArray(120) { T - it * piece }
        val stamps = draws(null, *clocks)
        for ((clock, stamp) in clocks.zip(stamps)) {
            assertTrue("$stamp leads $clock by more than θ", stamp - clock <= StampSource.STEP_BACK_MS + 1)
        }
    }

    /** A burst at a clock that never goes back never reads as a step, whatever the lead its stamps build. */
    @Test
    fun aBurstNeverReadsAsAStep() {
        val lead = 3 * StampSource.STEP_BACK_MS
        assertFalse(StampSource.isStepBack(clock = T, last = T + lead, lastClock = T))
        assertFalse(StampSource.isStepBack(clock = T + 1, last = T + lead, lastClock = T))
        val stamps = draws(StampMark(T + lead, T), T, T + 1, T + 1)
        assertEquals(listOf(T + lead + 1, T + lead + 2, T + lead + 3), stamps)
    }

    /**
     * A clock an hour fast, corrected back while the process was dead, then sends: the persisted mark's clock reading is
     * the fast one, so the first draw after the restart reads as a step and every draw stays within θ of the clock.
     */
    @Test
    fun aClockCorrectedBackAnHourWhileDeadDrawsWithinThetaAfterTheRestart() {
        val fast = T + 60 * 60_000L
        val before = draws(null, fast, fast)
        val persisted = StampSource.after(before.last(), fast)
        val clocks = longArrayOf(T, T, T + 1, T + 2_000)
        val after = draws(persisted, *clocks)
        for ((clock, stamp) in clocks.zip(after)) {
            assertTrue("$stamp leads $clock by more than θ", stamp - clock <= StampSource.STEP_BACK_MS)
        }
        assertEquals(T, after.first())
    }

    /** A mark whose clock reading is its last stamp (a record without one reads it so): a fall past θ is a step. */
    @Test
    fun aMarkWithNoClockReadingReadsItAsTheLastStamp() {
        val fast = T + 60 * 60_000L
        assertEquals(T, StampSource.draw(StampMark(last = fast, lastClock = fast), T))
    }

    /** A restart reads the persisted mark: the next draw follows the last one drawn before it. */
    @Test
    fun aRestartReadingThePersistedMarkKeepsTheOrder() {
        val before = draws(null, T, T)
        val persisted = StampSource.after(before.last(), T)
        val after = StampSource.draw(persisted, T)
        assertTrue("after the last draw before the restart: $after", after > before.last())
    }

    companion object {
        const val T = 1_700_000_000_000L
    }
}
