package app.getknit.knit.mesh.spool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StampDemandsTest {
    private var now = 0L
    private val window = StampDemands.WINDOW_MS
    private val demands = StampDemands({ now })
    private val pow = SpoolReply.Failed(SpoolErrCode.POW, null)

    @Test
    fun `a pow on a request sent with no mark is a first demand, and marks the scope for the hour`() {
        assertEquals(StampDemand.FIRST, demands.of("s", pow, underMark = false, stamped = false))
        assertTrue(demands.live("s"))
        now += window - 1
        assertTrue(demands.live("s"))
        now += 1
        assertFalse(demands.live("s"))
    }

    @Test
    fun `a pow is judged by the mark its request went under, not the one live at its answer`() {
        val under = demands.marked("s")
        assertEquals(StampDemand.FIRST, demands.of("s", pow, under, stamped = false))
        val again = demands.marked("s")
        assertTrue(again)
        assertEquals(StampDemand.REPEAT, demands.of("s", pow, again, stamped = true))
        assertEquals("sent before the mark, answered after it", StampDemand.FIRST, demands.of("s", pow, false, stamped = false))
        assertEquals(StampDemand.STALE, demands.of("t", pow, false, stamped = true))
        assertEquals(StampDemand.NONE, demands.of("u", SpoolReply.Ok(emptyList()), false, stamped = false))
        assertFalse("no pow, no mark", demands.live("u"))
    }

    @Test
    fun `an empty digest is a shed only for a scope digested before, or not the connection's first, and marks nothing`() {
        assertFalse("a new scope, empty", demands.onDigest("s", 0, first = true).shed)
        assertTrue("digested before", demands.onDigest("s", 0, first = true).shed)
        assertFalse("a shed marks nothing", demands.live("s"))
        assertTrue("later on the same connection", demands.onDigest("t", 0, first = false).shed)
        assertFalse("not empty", demands.onDigest("v", 3, first = false).shed)
    }

    @Test
    fun `only a digest once the mark is an hour old ends it`() {
        demands.of("s", pow, underMark = false, stamped = false)
        now += window - 1
        assertTrue(demands.onDigest("s", 2, first = true).marked)
        assertTrue("a shed leaves it too", demands.onDigest("s", 0, first = false).marked)
        now += 1
        assertFalse(demands.onDigest("s", 2, first = false).marked)
        assertFalse(demands.live("s"))
    }

    @Test
    fun `a scope gone from the table loses its mark and its anchor`() {
        demands.onDigest("s", 1, first = true)
        demands.of("s", pow, underMark = false, stamped = false)
        demands.retain(emptySet())
        assertFalse(demands.live("s"))
        assertFalse("no longer anchored", demands.onDigest("s", 0, first = true).shed)
    }
}
