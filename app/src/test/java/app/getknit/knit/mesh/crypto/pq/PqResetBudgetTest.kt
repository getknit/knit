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

    private companion object {
        const val HOUR = 60 * 60_000L
    }
}
