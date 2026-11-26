package app.getknit.knit.data.spoolledger

import app.getknit.knit.data.RoomDbTest
import app.getknit.knit.mesh.spool.SpoolAccountedLedger
import app.getknit.knit.mesh.spool.SpoolAccountedLedger.Op
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The accounted ledger's real SQL (ADR 2026-11.p76f): the order a load keeps, and that every op is scoped to its spool. */
class RoomSpoolAccountedLedgerTest : RoomDbTest() {
    private val ledger by lazy { RoomSpoolAccountedLedger(db) }

    @Test
    fun loadKeepsEachScopesIdsInTheOrderTheyWereAccounted() =
        runTest {
            ledger.apply("k1", listOf(Op.Put("s1", "late", accountedAt = 30, expiresAt = 100), Op.Put("s1", "early", 10, 100)))
            ledger.apply("k1", listOf(Op.Put("s1", "middle", 20, 100), Op.Put("s2", "other", 5, 100)))

            assertEquals(
                mapOf("k1" to mapOf("s1" to listOf("early", "middle", "late"), "s2" to listOf("other"))),
                ledger.load(now = 0),
            )
        }

    @Test
    fun opsApplyInOrderAndOnlyToTheirOwnSpool() =
        runTest {
            ledger.apply("k1", listOf(Op.Put("s1", "b1", 1, 100), Op.Put("s1", "b2", 2, 100), Op.Put("s2", "b1", 3, 100)))
            ledger.apply("k2", listOf(Op.Put("s1", "b1", 1, 100), Op.Put("s2", "b1", 2, 100)))

            // A put then a delete of the same id in one batch leaves it gone: the order a worker queued them in.
            ledger.apply(
                "k1",
                listOf(Op.Put("s1", "b3", 4, 100), Op.Delete("s1", "b3"), Op.Delete("s1", "b1"), Op.ForgetScopes(setOf("s2"))),
            )

            assertEquals(
                mapOf(
                    "k1" to mapOf("s1" to listOf("b2")),
                    "k2" to mapOf("s1" to listOf("b1"), "s2" to listOf("b1")),
                ),
                ledger.load(now = 0),
            )
        }

    @Test
    fun loadLeavesExpiredRowsOutAndExpireDeletesThem() =
        runTest {
            ledger.apply("k1", listOf(Op.Put("s1", "old", 1, expiresAt = 10), Op.Put("s1", "new", 2, expiresAt = 100)))

            assertEquals(mapOf("k1" to mapOf("s1" to listOf("new"))), ledger.load(now = 10))
            ledger.expire(now = 10)
            assertEquals("the expired row is gone from disk", listOf("new"), db.spoolAccountedDao().live(now = 0).map { it.blobIdHex })
        }

    @Test
    fun theSpoolKeyIgnoresTheTokenAndNamesNoUrl() {
        val key = SpoolAccountedLedger.spoolKey("wss://relay.example/s?k=secret")
        assertEquals(key, SpoolAccountedLedger.spoolKey("wss://relay.example/s?k=other"))
        assertNotEquals(key, SpoolAccountedLedger.spoolKey("wss://other.example/s"))
        assertEquals(32, key.length)
    }
}
