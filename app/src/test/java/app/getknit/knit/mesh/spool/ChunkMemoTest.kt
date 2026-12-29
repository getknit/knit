package app.getknit.knit.mesh.spool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChunkMemoTest {
    private var now = 0L
    private val window = UploadMemo.WINDOW_MS
    private val memo = ChunkMemo({ now }, cap = 2)

    @Test
    fun `a chunk stored once may go again, and one stored twice is spent`() {
        memo.stored("a", 0)
        assertFalse("stored once: may go again", memo.spent("a", 0))
        memo.stored("a", 0)
        assertTrue("stored twice: spent", memo.spent("a", 0))
        assertFalse("another chunk of it is not", memo.spent("a", 1))
        assertFalse("nor another attachment's", memo.spent("b", 0))
    }

    @Test
    fun `the window ends a spent chunk`() {
        memo.stored("a", 0)
        memo.stored("a", 0)
        now += window - 1
        assertTrue(memo.spent("a", 0))
        now += 1
        assertFalse("past its window", memo.spent("a", 0))
        memo.stored("a", 0)
        assertFalse("a store after the window starts afresh", memo.spent("a", 0))
    }

    @Test
    fun `past its cap it forgets the attachment stored to longest ago`() {
        memo.stored("a", 0)
        memo.stored("a", 0)
        memo.stored("b", 0)
        memo.stored("b", 0)
        // A store moves an attachment to the newest end.
        memo.stored("a", 1)
        memo.stored("c", 0)
        memo.stored("c", 0)
        assertTrue("stored to most recently: kept", memo.spent("a", 0))
        assertFalse("the oldest: forgotten", memo.spent("b", 0))
        assertTrue(memo.spent("c", 0))
    }

    @Test
    fun `forgetting only ever lets a chunk go, never holds one back`() {
        val ids = listOf("a", "b", "c", "d")
        for (id in ids) repeat(2) { memo.stored(id, 0) }
        for (id in ids) {
            val before = memo.spent(id, 0)
            memo.stored("e", 0)
            memo.stored("e", 0)
            assertTrue("$id: spent after an eviction only if it was before", !memo.spent(id, 0) || before)
        }
    }
}
