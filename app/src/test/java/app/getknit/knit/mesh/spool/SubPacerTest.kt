package app.getknit.knit.mesh.spool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [SubPacer]: the bucket estimate, the record window, and how a `rate` moves the estimate. */
class SubPacerTest {
    private var now = 0L
    private val pacer = SubPacer { now }.also { it.onConnected() }

    @Test
    fun `at most seven records in any ten seconds`() {
        repeat(7) { assertNull(pacer.take(1)) }
        val wait = checkNotNull(pacer.take(1))
        assertEquals("counted inclusively: past ten seconds, not at them", SubPacer.WINDOW_MS + 1, wait)
        now += SubPacer.WINDOW_MS
        assertNotNull("at exactly ten seconds the window still holds seven", pacer.take(1))
        now += 1
        assertNull(pacer.take(1))
    }

    @Test
    fun `a record costs one token and one per entry after the first, refilled at fifty a second`() {
        assertNull(pacer.take(150))
        assertEquals("fifty short: a second and a millisecond", 1_001L, pacer.take(100))
        now += 1_000
        assertNull(pacer.take(100))
    }

    @Test
    fun `a scoped rate drains but keeps the size, a refused record halves it, a clean pass doubles it back`() {
        pacer.onRate(record = false)
        assertEquals(200.0, pacer.size(), 0.0)
        assertNotNull("drained", pacer.take(1))
        pacer.onRate(record = true)
        assertEquals(100.0, pacer.size(), 0.0)
        pacer.endPass()
        assertEquals("a pass that met a rate keeps it", 100.0, pacer.size(), 0.0)
        pacer.endPass()
        assertEquals(200.0, pacer.size(), 0.0)
    }

    @Test
    fun `a new connection fills the estimate`() {
        assertNull(pacer.take(200))
        assertNotNull(pacer.take(2))
        pacer.onConnected()
        assertNull(pacer.take(2))
    }

    @Test
    fun `a sooner deadline replaces a later one, and a later one never replaces a sooner one`() {
        val deadline = EarliestDeadline()
        val first = kotlinx.coroutines.Job()
        assertTrue(deadline.schedule(1_000) { first })
        assertFalse("later: waits behind", deadline.schedule(2_000) { kotlinx.coroutines.Job() })
        assertTrue(first.isActive)
        val sooner = kotlinx.coroutines.Job()
        assertTrue("sooner: replaces", deadline.schedule(500) { sooner })
        assertTrue("the later job was cancelled", first.isCancelled)
        sooner.cancel()
        assertTrue("an ended job leaves room", deadline.schedule(9_000) { kotlinx.coroutines.Job() })
    }
}
