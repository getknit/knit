package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.crypto.scope.SpoolPow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StampSearchesTest {
    private val root = ByteArray(32) { it.toByte() }
    private val scope = Scope(ScopeCrypto.dmScopeId(root, "a", "b"), ScopeCrypto.dmSealKeys(root, "a", "b"), ScopeRegistry.DEFAULT_BOUNDS)
    private val day = 20_000L
    private val now = day * DAY_MS + 1_000L
    private var mines = 0
    private val searches =
        StampSearches({ id, d, bits, alive ->
            mines++
            mineStamp(id, d, bits, alive)
        })

    private fun search(
        bits: Int,
        on: Long = day,
    ): Long? = searches.search(scope, on, bits, now, { true }) {}

    @Test
    fun `a stamp found answers the bits its hash meets, and a search at more bits mines`() {
        val n = search(4)
        assertNotNull(n)
        assertEquals(1, mines)
        val meets = SpoolPow.leadingZeroBits(SpoolPow.digest(scope.id, day, n!!))
        assertTrue(meets >= 4)
        assertEquals("the same counter, at the bits its hash meets", n, search(meets))
        assertEquals("with no search", 1, mines)
        assertTrue(SpoolPow.verify(scope.id, day, n, meets))
        search(meets + 1)
        assertEquals("more bits than it meets: a search", 2, mines)
    }

    @Test
    fun `another day searches again`() {
        search(4)
        search(4, on = day + 1)
        assertEquals(2, mines)
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
