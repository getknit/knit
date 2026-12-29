package app.getknit.knit.data.spoolledger

import app.getknit.knit.data.RoomDbTest
import app.getknit.knit.mesh.spool.SpoolCopyLedger
import app.getknit.knit.mesh.spool.SpoolCopyLedger.Changes
import app.getknit.knit.mesh.spool.SpoolCopyLedger.Debt
import app.getknit.knit.mesh.spool.SpoolCopyLedger.Refund
import app.getknit.knit.mesh.spool.SpoolCopyLedger.Row
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The copy count's real SQL (the session-set contract §11): what a write keeps, what a delete drops, and each life's end. */
class RoomSpoolCopyLedgerTest : RoomDbTest() {
    private val floor = 6 * 60 * 60_000L
    private val ledger by lazy { RoomSpoolCopyLedger(db, refundFloorMs = floor) }

    private fun SpoolCopyLedger.Stored.byKey() = rows.associateBy { it.spoolKey to it.countKey }

    @Test
    fun aWriteRoundTripsRowsDeletesAndRefunds() =
        runTest {
            ledger.write(
                Changes(
                    rows =
                        listOf(
                            Row(
                                "k1",
                                "f:a",
                                "bob",
                                listOf("s1", "s2"),
                                listOf("b1", "b2", "b3"),
                                pushes = 3,
                                bonus = "s9",
                                expiresAt = 100,
                            ),
                            // A listing that held the blob before any place counted, and a key with nothing yet.
                            Row("k1", "f:b", "bob", emptyList(), listOf("b4"), pushes = 0, bonus = null, expiresAt = 100),
                            Row("k2", "f:a", "carol", listOf("s3"), emptyList(), pushes = 1, bonus = null, expiresAt = 100),
                        ),
                    deletes = emptyList(),
                    refunds = mapOf("bob" to Refund(at = 50, owedTag = 7L), "carol" to Refund(at = 50)),
                    refundDeletes = emptyList(),
                ),
            )
            val stored = ledger.load(now = 60)
            val rows = stored.byKey()
            val a = rows.getValue("k1" to "f:a")
            assertEquals(listOf("s1", "s2"), a.places)
            assertEquals(listOf("b1", "b2", "b3"), a.taken)
            assertEquals(3, a.pushes)
            assertEquals("s9", a.bonus)
            val b = rows.getValue("k1" to "f:b")
            assertEquals("an empty places list stays empty", emptyList<String>(), b.places)
            assertEquals(listOf("b4"), b.taken)
            assertEquals(emptyList<String>(), rows.getValue("k2" to "f:a").taken)
            assertEquals(mapOf("bob" to Refund(50, 7L), "carol" to Refund(50, null)), stored.refunds)

            ledger.write(
                Changes(
                    emptyList(),
                    deletes = listOf("k1" to "f:b"),
                    refunds = mapOf("bob" to Refund(50)),
                    refundDeletes = listOf("carol"),
                ),
            )
            val after = ledger.load(now = 60)
            assertEquals(setOf("k1" to "f:a", "k2" to "f:a"), after.byKey().keys)
            assertEquals("the owed place granted, the other floor deleted", mapOf("bob" to Refund(50, null)), after.refunds)
        }

    @Test
    fun aRowEndsWithItsLifeAndARefundWithItsFloor() =
        runTest {
            ledger.write(
                Changes(
                    rows = listOf(Row("k1", "f:a", "bob", listOf("s1"), listOf("b1"), 1, null, expiresAt = 1_000)),
                    deletes = emptyList(),
                    refunds = mapOf("bob" to Refund(at = 500, owedTag = 3L)),
                    refundDeletes = emptyList(),
                ),
            )
            assertEquals("alive one before its end", 1, ledger.load(now = 999).rows.size)
            assertEquals("the floor holds one before it ends", mapOf("bob" to Refund(500, 3L)), ledger.load(now = 500 + floor - 1).refunds)
            val atTheEnd = ledger.load(now = 500 + floor)
            assertEquals("gone at its end", emptyList<Row>(), atTheEnd.rows)
            assertEquals("the floor ended, the owed place with it", emptyMap<String, Refund>(), atTheEnd.refunds)
        }

    @Test
    fun aFloorDebtRoundTripsBesideTheRowsAndEndsWithItsFloor() =
        runTest {
            val debt = Debt(at = 500, tag = -7L, resealed = mapOf("f:a" to setOf("a1", "a2"), "f:b" to setOf("b1")), grantedScope = "s9")
            ledger.write(
                Changes(
                    rows =
                        listOf(
                            Row(
                                "k1",
                                "f:a",
                                "bob",
                                listOf("s1"),
                                listOf("b1"),
                                10,
                                "s9",
                                expiresAt = 100_000_000,
                                floorPlaces = listOf("s9", "s8"),
                                floorPushes = listOf("s8"),
                            ),
                        ),
                    deletes = emptyList(),
                    refunds = mapOf("bob" to Refund(at = 500, owedTag = 3L)),
                    refundDeletes = emptyList(),
                    debts = mapOf("bob" to debt),
                ),
            )
            val stored = ledger.load(now = 600)
            assertEquals("the debt is no counted row", setOf("k1" to "f:a"), stored.byKey().keys)
            val row = stored.byKey().getValue("k1" to "f:a")
            assertEquals(10, row.pushes)
            assertEquals("the floor's grants ride beside the taken blobs", listOf("b1"), row.taken)
            assertEquals(listOf("s9", "s8"), row.floorPlaces)
            assertEquals(listOf("s8"), row.floorPushes)
            assertEquals(mapOf("bob" to debt), stored.debts)
            assertEquals("gone with its floor", emptyMap<String, Debt>(), ledger.load(now = 500 + floor).debts)

            ledger.write(Changes(emptyList(), emptyList(), emptyMap(), emptyList(), mapOf("bob" to debt)))
            ledger.write(Changes(emptyList(), emptyList(), emptyMap(), emptyList(), debtDeletes = listOf("bob")))
            assertEquals("deleted", emptyMap<String, Debt>(), ledger.load(now = 600).debts)
        }

    @Test
    fun aBacklogsFloorDebtOfFiftyDmsTwiceSealedRoundTripsInOneRow() =
        runTest {
            val resealed = (1..50).associate { "f:dm-$it" to linkedSetOf("5ea$it", "5eb$it") }
            ledger.write(Changes(emptyList(), emptyList(), emptyMap(), emptyList(), mapOf("bob" to Debt(500, 2L, resealed, null))))
            val back = ledger.load(now = 600).debts.getValue("bob")
            assertEquals(resealed, back.resealed)
            assertEquals("the signatures keep their order", listOf("5ea9", "5eb9"), back.resealed.getValue("f:dm-9").toList())
        }
}
