package app.getknit.knit.mesh.spool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [UploadMemo]: what a relay was sent, at most twice a window per id, bounded, evicted in its order. */
class UploadMemoTest {
    private var now = 0L
    private val memo = UploadMemo({ now })
    private val window = UploadMemo.WINDOW_MS

    // A full 64-hex-character id, a hash as the plane's blob and attachment ids are.
    private fun id(n: Int) = hex(sha256("id-$n".toByteArray()))

    @Test
    fun `an id sent is not due again inside the window, and is after it`() {
        memo.sent(id(1), "s1")
        assertTrue(memo.holds(id(1)))
        now += window - 1
        assertTrue(memo.holds(id(1)))
        now += 1
        assertFalse(memo.holds(id(1)))
    }

    @Test
    fun `a shed scope frees its ids once, and an id sent twice in the window not again`() {
        memo.sent(id(1), "s1")
        memo.sent(id(2), "s2")
        memo.forget("s1")
        assertFalse("shed: due once more", memo.holds(id(1)))
        assertTrue("another scope's id is kept", memo.holds(id(2)))
        memo.sent(id(1), "s1")
        memo.forget("s1")
        assertTrue("sent twice this window: not freed again", memo.holds(id(1)))
        now += window
        memo.forget("s1")
        assertFalse(memo.holds(id(1)))
    }

    @Test
    fun `a retried id goes once more at once, and a retry of its second send frees nothing`() {
        memo.sent(id(1), "s1")
        memo.retry(id(1))
        assertFalse("its first send, retried: due again", memo.holds(id(1)))
        memo.sent(id(1), "s1")
        memo.retry(id(1))
        assertTrue("its second send in the window: held", memo.holds(id(1)))
        memo.forget("s1")
        assertTrue("and not freed by a shed either", memo.holds(id(1)))
    }

    @Test
    fun `an id sent again after its window is a first send, freed by the next shed`() {
        memo.sent(id(1), "s1")
        now += window
        memo.sent(id(1), "s1")
        memo.forget("s1")
        assertFalse("again applies only inside the window", memo.holds(id(1)))
    }

    @Test
    fun `past its cap it evicts, and an evicted id is no longer free until it is sent again`() {
        repeat(UploadMemo.CAP) { memo.sent(id(it), "s") }
        memo.sent(id(UploadMemo.CAP), "s")
        assertEquals(UploadMemo.CAP, memo.size())
        assertTrue(memo.wasEvicted(id(0)))
        assertFalse(memo.wasEvicted(id(1)))
        assertFalse("an id this memo never saw is not evicted", memo.wasEvicted(id(-1)))
        memo.sent(id(0), "s")
        assertFalse("sent again: free again", memo.wasEvicted(id(0)))
    }

    @Test
    fun `an entry past its window goes before one that left the push set`() {
        val small = UploadMemo({ now }, cap = 2)
        small.sent(id(1), "a", share = "x")
        now += window / 2
        small.sent(id(2), "b", share = "y")
        small.markLeft("b", emptySet())
        now += window / 2
        small.sent(id(3), "c", share = "z")
        assertTrue("past its window", small.wasEvicted(id(1)))
        assertFalse(small.wasEvicted(id(2)))
    }

    @Test
    fun `an entry that left the push set goes before the largest share's oldest`() {
        val small = UploadMemo({ now }, cap = 3)
        small.sent(id(1), "x", share = "x")
        small.sent(id(2), "x", share = "x")
        small.sent(id(3), "y", share = "y")
        small.markLeft("y", emptySet())
        small.sent(id(4), "z", share = "z")
        assertTrue("left the push set", small.wasEvicted(id(3)))
        assertFalse(small.wasEvicted(id(1)))
    }

    @Test
    fun `with nothing past its window or left, the largest share loses its oldest`() {
        val small = UploadMemo({ now }, cap = 3)
        small.sent(id(1), "y", share = "y")
        small.sent(id(2), "x", share = "x")
        small.sent(id(3), "x", share = "x")
        small.sent(id(4), "z", share = "z")
        assertTrue("the largest share's oldest", small.wasEvicted(id(2)))
        assertFalse("not the oldest overall", small.wasEvicted(id(1)))
    }

    @Test
    fun `a re-send makes an id the newest of its share`() {
        val small = UploadMemo({ now }, cap = 3)
        small.sent(id(1), "x", share = "x")
        small.sent(id(2), "x", share = "x")
        small.sent(id(3), "x", share = "x")
        small.sent(id(1), "x", share = "x")
        small.sent(id(4), "x", share = "x")
        assertFalse("the re-sent id stays", small.wasEvicted(id(1)))
        assertTrue("the next oldest went", small.wasEvicted(id(2)))
    }

    @Test
    fun `a scope that leaves the table leaves the push set, and one in it can come back`() {
        val small = UploadMemo({ now }, cap = 2)
        small.sent(id(1), "kept", share = "x")
        small.sent(id(2), "gone", share = "x")
        small.markScopesLeft(setOf("kept"))
        small.sent(id(3), "kept", share = "x")
        assertTrue(small.wasEvicted(id(2)))
        assertFalse(small.wasEvicted(id(1)))
    }
}
