package app.getknit.knit.mesh.spool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PushPacer]: the reference daemon's push bucket, estimated (S-6.4-4). */
class PushPacerTest {
    private var now = 0L
    private val pacer = PushPacer { now }

    @Test
    fun `a full burst goes at once, then one every tenth of a second`() {
        repeat(PushPacer.BURST.toInt()) { assertEquals("burst push $it", 0L, pacer.take()) }
        val wait = pacer.take()
        assertTrue("dry: wait about 100 ms, got $wait", wait in 1L..101L)
        now += wait
        assertEquals(0L, pacer.take())
    }

    @Test
    fun `a rate answer drains the estimate`() {
        assertEquals(0L, pacer.take())
        pacer.onRate()
        assertTrue("drained", pacer.take() > 0)
        now += 1_000
        repeat(PushPacer.RATE_PER_SECOND.toInt()) { assertEquals(0L, pacer.take()) }
        assertTrue(pacer.take() > 0)
    }
}
