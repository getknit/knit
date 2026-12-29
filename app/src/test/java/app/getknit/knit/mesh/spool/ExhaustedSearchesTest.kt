package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.crypto.scope.SpoolPow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExhaustedSearchesTest {
    private val day = 20_000L
    private val now = day * DAY_MS + 1_000L
    private val searches = ExhaustedSearches()

    @Test
    fun `an empty search answers its bits and more, not fewer`() {
        searches.record("s", day, 20, now)
        assertTrue("the same bits", searches.exhausted("s", day, 20))
        assertTrue("more bits", searches.exhausted("s", day, 24))
        assertFalse("fewer bits may still find one", searches.exhausted("s", day, 16))
        searches.record("s", day, 16, now)
        assertTrue("the fewest bits that came up empty", searches.exhausted("s", day, 16))
        searches.record("s", day, 24, now)
        assertTrue("never raised again", searches.exhausted("s", day, 16))
    }

    @Test
    fun `another day or another scope searches again`() {
        searches.record("s", day, 20, now)
        assertFalse("the next day", searches.exhausted("s", day + 1, 20))
        assertFalse("another scope", searches.exhausted("t", day, 20))
    }

    @Test
    fun `a day whose stamp can no longer be reused is forgotten`() {
        searches.record("s", day, 20, now)
        val later = (day + 3) * DAY_MS
        assertFalse(SpoolPow.reusable(day, later))
        searches.record("t", day + 3, 20, later)
        assertEquals("only the live day stays", 1, searches.size())
        assertFalse(searches.exhausted("s", day, 20))
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
