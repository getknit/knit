package app.getknit.knit.mesh.crypto.pq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared threshold-one reset budget for group-only peers (the pqxdh contract §8, revision 16). */
class PqResetBudgetTest {
    @Test
    fun fourAnHourThenNoneUntilTheWindowRefills() {
        val budget = PqResetBudget(perHour = 4)
        repeat(4) { assertTrue(budget.take(it.toLong())) }
        assertFalse(budget.take(10))
        assertFalse("a millisecond short of the hour", budget.take(HOUR - 1))
        assertTrue("the first slot is back", budget.take(HOUR))
    }

    @Test
    fun aRefundHandsTheSlotBack() {
        val budget = PqResetBudget(perHour = 1)
        assertTrue(budget.take(0))
        budget.refund(1)
        assertTrue("a declined reset spent nothing", budget.take(2))
        assertFalse(budget.take(3))
    }

    /**
     * The session set's draw (the session-set contract's revisions 189 and 190): a reservation counts against the window
     * while its unit is open, a commit makes it a slot stamped at the mint, and a release frees it.
     */
    @Test
    fun aReservationCountsUntilItsUnitCommitsOrRollsBack() {
        val budget = PqResetBudget(perHour = 2)
        assertTrue(budget.available(0))
        budget.reserve()
        assertTrue("one of two reserved", budget.available(0))
        budget.reserve()
        assertFalse("both reserved: none left inside the unit", budget.available(0))
        budget.release()
        assertTrue("a rolled-back unit's token is free again", budget.available(0))
        budget.commit(5)
        budget.reserve()
        budget.commit(6)
        assertFalse("two committed", budget.available(HOUR + 4))
        assertTrue("the first commit's slot is back at its own stamp's hour", budget.available(HOUR + 5))
    }

    /** Units commit in any order: a slot stamped earlier but committed later still leaves the window at its own hour. */
    @Test
    fun aLateCommitOfAnEarlierMintKeepsTheWindowInOrder() {
        val budget = PqResetBudget(perHour = 2)
        budget.reserve()
        budget.reserve()
        budget.commit(20)
        budget.commit(10)
        assertFalse("both slots held a millisecond short", budget.available(HOUR + 9))
        assertTrue("the earlier slot left at its own hour", budget.available(HOUR + 10))
    }

    private companion object {
        const val HOUR = 60 * 60_000L
    }
}
