package app.getknit.knit.data.spoolledger

import app.getknit.knit.data.RoomDbTest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The uploads ledger's real SQL (ADR 2026-11.b9q8): the trim, the prunes and the load filter `ScopeSync` relies on. */
class RoomSpoolUploadLedgerTest : RoomDbTest() {
    private val ledger by lazy { RoomSpoolUploadLedger(db) }

    @Test
    fun aScopePastItsBoundKeepsTheEntriesThatExpireLast() =
        runTest {
            ledger.record("s1", "b1", expiresAt = 10, keep = 2)
            ledger.record("s1", "b2", expiresAt = 30, keep = 2)
            ledger.record("s1", "b3", expiresAt = 20, keep = 2)
            ledger.record("s2", "b1", expiresAt = 5, keep = 2)

            assertEquals(
                mapOf("s1" to mapOf("b3" to 20L, "b2" to 30L), "s2" to mapOf("b1" to 5L)),
                ledger.load(now = 0),
            )
        }

    @Test
    fun loadLeavesExpiredEntriesOutAndExpireDeletesThem() =
        runTest {
            ledger.record("s1", "old", expiresAt = 10, keep = 8)
            ledger.record("s1", "new", expiresAt = 100, keep = 8)

            assertEquals(mapOf("s1" to mapOf("new" to 100L)), ledger.load(now = 10))
            ledger.expire(now = 10)
            assertEquals("the expired row is gone from disk", listOf("new"), db.spoolUploadDao().live(now = 0).map { it.blobIdHex })
        }

    @Test
    fun forgetScopesDropsOnlyTheScopesNamed() =
        runTest {
            ledger.record("kept", "b1", expiresAt = 100, keep = 8)
            ledger.record("removed", "b1", expiresAt = 100, keep = 8)
            ledger.record("removed", "b2", expiresAt = 100, keep = 8)

            ledger.forgetScopes(setOf("removed"))

            assertEquals(mapOf("kept" to mapOf("b1" to 100L)), ledger.load(now = 0))
        }

    @Test
    fun forgetRemovesOneEntry() =
        runTest {
            ledger.record("s1", "b1", expiresAt = 100, keep = 8)
            ledger.record("s1", "b2", expiresAt = 100, keep = 8)

            ledger.forget("s1", "b1")

            assertEquals(mapOf("s1" to mapOf("b2" to 100L)), ledger.load(now = 0))
        }
}
