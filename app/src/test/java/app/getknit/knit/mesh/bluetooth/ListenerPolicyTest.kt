package app.getknit.knit.mesh.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ListenerPolicy] and [ReopenBudget] (ADR 2026-12.7fay): which stacks keep one listener, and what a dead one may cost. */
class ListenerPolicyTest {
    @Test
    fun androidTenKeepsItsListenerAndElevenRotatesIt() {
        assertTrue(ListenerPolicy(29).keepsListener)
        assertFalse(ListenerPolicy(30).keepsListener)
        assertFalse(ListenerPolicy(31).keepsListener)
        assertFalse(ListenerPolicy(37).keepsListener)
    }

    @Test
    fun reopensAreADoublingGapApartAndAtMostFour() {
        val budget = ReopenBudget()
        assertTrue("the first open waits for nothing", budget.opensAt()!! <= 0L)
        var now = 1_000L
        budget.onOpened(now)
        for (gap in listOf(60_000L, 120_000L, 240_000L, 480_000L)) {
            assertEquals(now + gap, budget.opensAt())
            now += gap
            budget.onOpened(now)
        }
        assertNull("spent until the adapter comes on", budget.opensAt())
        budget.reset()
        assertTrue(budget.opensAt()!! <= 0L)
    }

    @Test
    fun aLongLivedListenerGivesOneReopenBackAndAShortLivedOneNone() {
        val budget = ReopenBudget()
        var now = 0L
        repeat(1 + ReopenBudget.MAX_REOPENS) {
            budget.onDied(now)
            now = maxOf(now, budget.opensAt()!!)
            budget.onOpened(now)
        }
        budget.onDied(now + ReopenBudget.LONG_LIFE_MS - 1)
        assertNull("too short a life", budget.opensAt())
        now += ReopenBudget.LONG_LIFE_MS
        budget.onDied(now)
        assertTrue("one back, its gap long over", budget.opensAt()!! <= now)
        budget.onOpened(now)
        assertNull("one, not the four", budget.opensAt())
    }
}
