package app.getknit.knit.data.backup

import app.getknit.knit.data.KnitDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins [BackupTables] to the exported Room schema: every table is carried, transient, device-local or derived, and no
 * name is listed twice or invented. A new entity fails here until someone decides what a backup does
 * with it — the whole point of listing them by hand.
 */
class BackupTablesTest {
    @Test
    fun everyTableInTheCurrentSchemaIsClassifiedExactlyOnce() {
        val schema = File("schemas/app.getknit.knit.data.KnitDatabase/${KnitDatabase.SCHEMA_VERSION}.json")
        assertTrue("schema export missing at ${schema.absolutePath}", schema.exists())
        val entities =
            Json
                .parseToJsonElement(schema.readText())
                .jsonObject
                .getValue("database")
                .jsonObject
                .getValue("entities")
                .jsonArray
        val inSchema =
            entities
                .map {
                    it.jsonObject
                        .getValue("tableName")
                        .jsonPrimitive.content
                }.toSet()
        val listed = BackupTables.CARRIED + BackupTables.TRANSIENT + BackupTables.DEVICE_LOCAL + BackupTables.DERIVED
        assertEquals("a table is listed twice", listed.size, listed.toSet().size)
        assertEquals(inSchema, listed.toSet())
    }

    @Test
    fun theMeshcoreSetupRecordNeverRidesABackup() {
        // The user's board's prior name and this phone's consent to touch it (ADR 2026-11.gsqu's Stage 5b-2 amendment).
        assertTrue("meshcore_setup" in BackupTables.DEVICE_LOCAL)
        assertFalse("meshcore_setup" in BackupTables.CARRIED)
    }

    @Test
    fun theResentCopiesLedgerNeverRidesABackup() {
        // This phone's own live re-sent copies (the session-set contract §6, revisions 86 and 87).
        assertTrue("resent_copies" in BackupTables.DEVICE_LOCAL)
        assertFalse("resent_copies" in BackupTables.CARRIED)
        // And the hold's waits (revision 91).
        assertTrue("resend_waits" in BackupTables.DEVICE_LOCAL)
        assertFalse("resend_waits" in BackupTables.CARRIED)
        // And its pending second passes (revision 95).
        assertTrue("resend_passes" in BackupTables.DEVICE_LOCAL)
        assertFalse("resend_passes" in BackupTables.CARRIED)
    }

    @Test
    fun theHeldResealsNeverRideABackup() {
        // Our re-seals kept for the link (#434): sealed under sessions a restore re-roots, so a restored phone holds none.
        assertTrue("held_reseals" in BackupTables.DEVICE_LOCAL)
        assertFalse("held_reseals" in BackupTables.CARRIED)
    }

    @Test
    fun theCopyCountNeverRidesABackup() {
        // The spool plane's copy count and its refund floor (the session-set contract §11): a restored phone pushed nothing.
        listOf("spool_copies", "spool_copy_refunds", "spool_roster_key").forEach {
            assertTrue(it in BackupTables.TRANSIENT)
            assertFalse(it in BackupTables.CARRIED)
        }
    }

    @Test
    fun noRatchetTableRidesABackupTheSessionSetsIncluded() {
        // A carried chain re-seals indices the peer already consumed, and a restore is a state loss the set declares
        // (ADR 2026-12.p57z, the session-set contract §6 and §10).
        val ratchet =
            listOf("ratchet_sessions", "ratchet_local_epochs", "ratchet_recv_epochs", "ratchet_skipped_keys") +
                listOf("ratchet_set_peers", "ratchet_set_sessions", "ratchet_set_dropped", "ratchet_set_local_epochs")
        ratchet.forEach { assertTrue("$it is transient", it in BackupTables.TRANSIENT) }
    }

    @Test
    fun theDeletedRecordRidesABackupWithTheMessages() {
        // The session-set contract §4 (revision 68): a restored phone keeps the user's deleted DMs deleted.
        val carried = BackupTables.CARRIED
        assertTrue("deleted_dms" in carried)
        assertTrue(carried.indexOf("messages") < carried.indexOf("deleted_dms"))
    }

    @Test
    fun thePostQuantumPinsAndFramesRideABackupAfterThePeersTheyBelongTo() {
        // The pqxdh contract §8: pins and locks are backed up with the peer data, so a restore never reopens first-pin.
        val carried = BackupTables.CARRIED
        assertTrue("peer_pq_pins" in carried && "peer_pq_keys" in carried)
        assertTrue(carried.indexOf("peers") < carried.indexOf("peer_pq_pins"))
    }
}
