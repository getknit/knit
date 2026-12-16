package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.mesh.TransportHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ListenerKeeper] and [ListenerHealth] (ADR 2026-12.7fay): a plane with no listener keeps trying for one, and says so. */
class ListenerKeeperTest {
    private val lines = ArrayList<String>()
    private val keeper = ListenerKeeper { lines += it }

    private fun poll(
        now: Long,
        radioUp: Boolean = true,
        pending: Boolean = false,
        listening: Boolean = false,
        opensAt: Long? = Long.MIN_VALUE,
    ) = keeper.poll(now, radioUp, pending, listening, opensAt)

    @Test
    fun theRetriesDoubleToTheCapAndEachWaitIsLoggedOnce() {
        var now = 0L
        val waits = ArrayList<Long>()
        assertFalse("not at the failure itself", poll(now))
        repeat(8) {
            val wait = keeper.waitMs(now)!!
            waits += wait
            assertFalse(poll(now + wait - 1))
            now += wait
            assertTrue(poll(now))
            assertFalse("booked: not twice for one deadline", poll(now))
        }
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 300_000L, 300_000L, 300_000L), waits)
        assertEquals(listOf(10, 20, 40, 80, 160, 300).map { "bt listener none, retry in ${it}000ms" }, lines)
        assertFalse(poll(now + 5, listening = true))
        assertEquals("bt listener back after ${now + 5}ms", lines.last())
        assertNull(keeper.waitMs(now + 5))
    }

    @Test
    fun aHealMakesAMissingListenerDueNowButNothingElse() {
        keeper.dueNow(0)
        assertFalse("nothing was missing", poll(0))
        keeper.dueNow(1)
        assertTrue(poll(1))
    }

    @Test
    fun aDeadListenerWaitsOutTheSettleInWhichTheAdapterMayGoOff() {
        keeper.onLost(0)
        assertFalse(poll(0))
        assertFalse("off came: nothing is missing any more", poll(10, radioUp = false))
        assertNull(keeper.waitMs(10))
        keeper.onLost(100)
        assertFalse(poll(100 + ListenerKeeper.SETTLE_MS - 1))
        assertTrue(poll(100 + ListenerKeeper.SETTLE_MS))
    }

    @Test
    fun aPendingRotationIsLeftToOpenItsOwn() {
        keeper.onLost(0)
        assertFalse(poll(60_000, pending = true))
        assertNull("its end wakes the loop", keeper.waitMs(60_000))
        assertTrue("and one that failed is made up for", poll(60_001))
    }

    @Test
    fun theBudgetOutranksTheRetryAndAHeal() {
        keeper.onLost(0)
        keeper.dueNow(0)
        assertFalse(poll(0, opensAt = 45_000))
        assertEquals(45_000L, keeper.waitMs(0))
        assertTrue(poll(45_000, opensAt = 45_000))
        keeper.dueNow(50_000)
        assertFalse("spent", poll(50_000, opensAt = null))
        assertNull("and no timer runs for it", keeper.waitMs(50_000))
        lines.clear()
        assertFalse(poll(60_000, opensAt = null))
        assertTrue("said once", lines.isEmpty())
        keeper.start()
        assertFalse(poll(70_000, listening = true))
        assertTrue("a bring-up starts clean", lines.isEmpty())
    }

    @Test
    fun healthFollowsTheAdapterAndTheListener() {
        var listening = false
        val told = ArrayList<TransportHealth>()
        val health = ListenerHealth({ listening }) { told += it }
        health.radio(on = true)
        health.refresh()
        listening = true
        health.refresh()
        health.radio(on = false)
        listening = false
        health.refresh()
        health.radio(on = true)
        assertEquals(
            listOf(
                TransportHealth.Healthy,
                TransportHealth.Degraded,
                TransportHealth.Healthy,
                TransportHealth.Unavailable,
                TransportHealth.Unavailable, // a late worker's word after the off
                TransportHealth.Healthy,
            ),
            told,
        )
    }
}
