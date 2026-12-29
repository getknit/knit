package app.getknit.knit.mesh.spool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [RateBackoff]: a doubling wait per id after each `rate`, reset only by a store. */
class RateBackoffTest {
    private var now = 0L
    private val backoff = RateBackoff({ now })

    @Test
    fun `each rate in a row doubles the wait, up to an hour`() {
        var step = RateBackoff.FIRST_STEP_MS
        repeat(12) {
            backoff.rated("b", retryMs = 0)
            assertTrue(backoff.waiting("b"))
            now += step - 1
            assertTrue("still waiting $step", backoff.waiting("b"))
            now += 1
            assertFalse(backoff.waiting("b"))
            step = (step * 2).coerceAtMost(RateBackoff.MAX_STEP_MS)
        }
    }

    @Test
    fun `the relay's hint is honoured when longer, and a store ends the back-off`() {
        backoff.rated("b", retryMs = 60_000)
        now += 59_999
        assertTrue(backoff.waiting("b"))
        backoff.stored("b")
        assertFalse(backoff.waiting("b"))
        backoff.rated("b", retryMs = null)
        now += RateBackoff.FIRST_STEP_MS
        assertFalse("a store started the steps over", backoff.waiting("b"))
    }
}
