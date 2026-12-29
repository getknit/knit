package app.getknit.knit.mesh.spool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoundStampsTest {
    private val day = 20_000L
    private val now = day * DAY_MS + 1_000L
    private val found = FoundStamps()

    @Test
    fun `a counter found answers its bits and fewer, not more`() {
        found.record("s", day, 42L, meets = 9, now = now)
        assertEquals("the bits it meets", 42L, found.answer("s", day, 9))
        assertEquals("fewer bits", 42L, found.answer("s", day, 4))
        assertNull("more bits than its hash meets", found.answer("s", day, 10))
    }

    @Test
    fun `the counter meeting more is kept`() {
        found.record("s", day, 42L, meets = 9, now = now)
        found.record("s", day, 7L, meets = 5, now = now)
        assertEquals(42L, found.answer("s", day, 9))
        found.record("s", day, 99L, meets = 12, now = now)
        assertEquals(99L, found.answer("s", day, 12))
    }

    @Test
    fun `another day or another scope searches again`() {
        found.record("s", day, 42L, meets = 9, now = now)
        assertNull("the next day", found.answer("s", day + 1, 4))
        assertNull("another scope", found.answer("t", day, 4))
    }

    @Test
    fun `a day whose stamp can no longer be reused is forgotten`() {
        found.record("s", day, 42L, meets = 9, now = now)
        val later = (day + 3) * DAY_MS
        found.record("t", day + 3, 1L, meets = 4, now = later)
        assertEquals("only the live day stays", 1, found.size())
        assertNull(found.answer("s", day, 4))
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
