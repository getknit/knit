package app.getknit.knit.data

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.io.File

/**
 * Migration-testing harness. **v1 is the frozen launch baseline:** there is no destructive fallback, and from
 * v1 forward every schema bump ships a tested [KnitMigrations] entry validated here — one per bump, plus the
 * current-schema smoke test that exercises the schema-export pipeline end-to-end: `createDatabase(version)`
 * rebuilds the DB from the checked-in `app/schemas/app.getknit.knit.data.KnitDatabase/<version>.json`, proving
 * `exportSchema`, the Room Gradle plugin's `schemaDirectory` export, the unit-test asset wiring (Robolectric
 * serves `sourceSets["test"]` assets), and the `MigrationTestHelper` harness all line up. The version is read from the
 * `@Database` annotation, so this always targets the current schema and fails loudly if its exported JSON is
 * missing.
 *
 * It uses the driver-based [MigrationTestHelper] constructor with [AndroidSQLiteDriver] — the connection API
 * (`createDatabase`/`runMigrationsAndValidate` returning a `SQLiteConnection`) requires a `SQLiteDriver`, and
 * the framework driver runs on Robolectric's shadowed SQLite (the same engine the DAO tests use;
 * `BundledSQLiteDriver` can't load its Android native lib on the host JVM). When the first post-v1 schema
 * change lands, add a [KnitMigrations] entry and fill in the template below — `runMigrationsAndValidate` then
 * validates both the migrated schema and the carried data.
 */
@RunWith(AndroidJUnit4::class)
@Suppress("LargeClass") // one case per schema bump over one MigrationTestHelper: it grows by a test a version, by design
class KnitDatabaseMigrationTest {
    private val dbFile = File.createTempFile("knit-migration", ".db").apply { delete() } // path must be free

    // The database and its side files go once the test ends, failed or not: left behind, they had gathered in /tmp by
    // the thousand. The outer rule, so the helper has closed what it opened first.
    @get:Rule(order = 0)
    val deleteDbFiles =
        object : ExternalResource() {
            override fun after() {
                listOf("", "-wal", "-shm", "-journal", ".lck").forEach { File(dbFile.path + it).delete() }
            }
        }

    @get:Rule(order = 1)
    val helper =
        MigrationTestHelper(
            instrumentation = InstrumentationRegistry.getInstrumentation(),
            file = dbFile,
            driver = AndroidSQLiteDriver(),
            databaseClass = KnitDatabase::class,
        )

    @Test
    fun `the current schema (v32) creates and opens from the exported JSON`() =
        runTest {
            helper.createDatabase(CURRENT_VERSION).close()
        }

    @Test
    fun `a v1 database walks the whole chain through ALL and carries its rows to the current schema`() =
        runTest {
            // The per-step cases each hand the helper one migration by name; this is the array the app hands
            // Room. A step left out of ALL, or two steps in the wrong order, passes every case above and
            // throws on the first device that opens an old database — which is what this pins on the host.
            assertEquals("one migration per bump since the frozen v1", CURRENT_VERSION - 1, KnitMigrations.ALL.size)
            KnitMigrations.ALL.forEachIndexed { i, m ->
                assertEquals("ALL[$i] starts where the one before it ended", i + 1, m.startVersion)
                assertEquals("ALL[$i] is one step", i + 2, m.endVersion)
            }
            helper.createDatabase(1).use { c ->
                c.execSQL("INSERT INTO peers (nodeId, name, status, verified, updatedAt) VALUES ('n1','Ann','around',1,7)")
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, mentions, " +
                        "replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m1','n1','c1','hello from v1',1,1,'[]',0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(CURRENT_VERSION, KnitMigrations.ALL.toList()).use { c ->
                c.prepare("SELECT name FROM peers WHERE nodeId = 'n1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                }
                c.prepare("SELECT body FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("hello from v1", s.getText(0))
                }
                // The v1 row reached the FTS index the v12 step built over the existing table.
                assertEquals(listOf("m1"), c.matches("hello*"))
                c.prepare("PRAGMA user_version").use { s ->
                    assertTrue(s.step())
                    assertEquals(CURRENT_VERSION.toLong(), s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 1 to 2 preserves existing rows and adds the ratchet and group-ratchet schemas`() =
        runTest {
            // Seed a v1 database with the rows a real device would carry into the upgrade: a pinned peer and
            // a message. runMigrationsAndValidate then applies MIGRATION_1_2 and validates the result against
            // the exported v2 schema JSON (so the hand-written SQL can't drift from what Room generates).
            helper.createDatabase(1).use { c ->
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, verified, updatedAt) VALUES ('n1','Ann','around',1,7)",
                )
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, mentions, " +
                        "replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m1','n1','c1','hello',1,1,'[]',0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(2, listOf(KnitMigrations.MIGRATION_1_2)).use { c ->
                c.prepare("SELECT name, verified FROM peers WHERE nodeId = 'n1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                    assertEquals(1L, s.getLong(1))
                }
                c.prepare("SELECT body FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("hello", s.getText(0))
                }
                // The new prekey columns exist and default to null for a pre-upgrade peer.
                c.prepare("SELECT prekeyId, prekeyPub FROM peers WHERE nodeId = 'n1'").use { s ->
                    assertTrue(s.step())
                    assertTrue(s.isNull(0))
                    assertTrue(s.isNull(1))
                }
                // The ratchet + group-ratchet tables are present and empty (one never-released bump holds both).
                for (table in listOf(
                    "ratchet_sessions",
                    "ratchet_skipped_keys",
                    "group_send_chains",
                    "group_recv_chains",
                    "group_skipped_keys",
                    "group_key_sends",
                )) {
                    c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                        assertTrue(s.step())
                        assertEquals(0L, s.getLong(0))
                    }
                }
            }
        }

    @Test
    fun `migrate 2 to 3 preserves existing rows and adds the group-roots schema`() =
        runTest {
            // Seed a v2 database carrying group-ratchet state, since group roots ride beside it and a real
            // upgrade happens on a device that already has groups.
            helper.createDatabase(2).use { c ->
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, verified, updatedAt) VALUES ('n1','Ann','around',1,7)",
                )
                c.execSQL(
                    "INSERT INTO group_key_sends (groupId, memberId, sentEpoch, sentAt, ackedEpoch, ackedAt) " +
                        "VALUES ('g-1','n1',3,10,3,11)",
                )
            }
            helper.runMigrationsAndValidate(3, listOf(KnitMigrations.MIGRATION_2_3)).use { c ->
                c.prepare("SELECT sentEpoch FROM group_key_sends WHERE groupId = 'g-1' AND memberId = 'n1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(3L, s.getLong(0))
                }
                c.prepare("SELECT COUNT(*) FROM group_roots").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                // The nullable root/prevRoot columns are what let a row exist purely to hold the mint-grace
                // stamp, so pin that a partially-populated row is actually insertable.
                c.execSQL(
                    "INSERT INTO group_roots (groupId, root, version, minter, prevRoot, prevVersion, prevExpiresAt, " +
                        "firstEligibleAt, remintDueAt) VALUES ('g-1', NULL, 0, '', NULL, 0, 0, 42, 0)",
                )
                c.prepare("SELECT root, firstEligibleAt FROM group_roots WHERE groupId = 'g-1'").use { s ->
                    assertTrue(s.step())
                    assertTrue(s.isNull(0))
                    assertEquals(42L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 3 to 4 keeps messages and leaves their delivery plane unknown`() =
        runTest {
            // The upgrade case that matters: a message already ticked ✓✓ on an older build has no record of
            // which plane acked it, so it reads as DeliveryPlane.Unknown (code 0) — not a globe, not a lie.
            helper.createDatabase(3).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, mentions, " +
                        "replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m1','me','bob','hello',1,1,'[]',0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(4, listOf(KnitMigrations.MIGRATION_3_4)).use { c ->
                c.prepare("SELECT body, received, receivedVia FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("hello", s.getText(0))
                    assertEquals(1L, s.getLong(1))
                    assertEquals(0L, s.getLong(2))
                }
            }
        }

    @Test
    fun `migrate 4 to 5 keeps messages and leaves their voice columns null`() =
        runTest {
            // Voice-note duration and waveform are derived locally from the audio, never carried on the wire, so
            // there is nothing to backfill: an existing row has no voice attachment and both columns read null.
            // The row seeded here carries an image attachment precisely to pin that — an attachment alone does
            // not make a message a voice note, and the migration must not invent metadata for one.
            helper.createDatabase(4).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                        "mentions, attachmentHash, attachmentMime, replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m1','me','bob','hello',1,1,0,'[]','abcd','image/jpeg',0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(5, listOf(KnitMigrations.MIGRATION_4_5)).use { c ->
                c.prepare("SELECT body, attachmentMime, voiceDurationMs, voicePeaks FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("hello", s.getText(0))
                    assertEquals("image/jpeg", s.getText(1))
                    assertTrue(s.isNull(2))
                    assertTrue(s.isNull(3))
                }
            }
        }

    @Test
    fun `migrate 5 to 6 adds an empty message_receipts table and keeps an already-ticked message`() =
        runTest {
            // There is nothing to backfill and backfilling would be a lie: an already-received message was
            // acked before this device recorded ackers, so we know somebody got it and cannot say who. The
            // message-details screen reads exactly that — ticked with no rows means "predates the table", and
            // it shows no roster rather than accusing every member of missing it.
            helper.createDatabase(5).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                        "mentions, replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m1','me','g-1','hello',1,1,1,'[]',0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(6, listOf(KnitMigrations.MIGRATION_5_6)).use { c ->
                c.prepare("SELECT body, received FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("hello", s.getText(0))
                    assertEquals(1L, s.getLong(1))
                }
                c.prepare("SELECT COUNT(*) FROM message_receipts").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                // The table is usable straight away, and its composite key absorbs a duplicate receipt.
                c.execSQL("INSERT INTO message_receipts (messageId, ackerNodeId, notedAt, via) VALUES ('m1','sam',9,1)")
                c.execSQL("INSERT OR IGNORE INTO message_receipts (messageId, ackerNodeId, notedAt, via) VALUES ('m1','sam',99,2)")
                c.prepare("SELECT notedAt, via FROM message_receipts WHERE messageId = 'm1' AND ackerNodeId = 'sam'").use { s ->
                    assertTrue(s.step())
                    assertEquals(9L, s.getLong(0))
                    assertEquals(1L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 6 to 7 keeps messages and leaves their arrival time null`() =
        runTest {
            // Arrival time is an observation, and we never made it for a row already on disk: the frame that
            // carried it was persisted before the column existed, and sentAt is the *author's* clock, so there
            // is nothing here to derive it from. Null is the honest value, and the details screen renders the
            // absence rather than a zero. Two rows to pin that it stays null on both directions — one we
            // received and one we sent, whose arrival time is meaningless by construction.
            helper.createDatabase(6).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, recipientId, conversationId, body, sentAt, received, " +
                        "receivedVia, mentions, replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m1','bob','me','bob','hello',1,0,1,'[]',0,0,0,0)",
                )
                c.execSQL(
                    "INSERT INTO messages (id, senderId, recipientId, conversationId, body, sentAt, received, " +
                        "receivedVia, mentions, replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m2','me','bob','bob','hi back',2,1,1,'[]',0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(7, listOf(KnitMigrations.MIGRATION_6_7)).use { c ->
                c.prepare("SELECT id, body, arrivedAt FROM messages ORDER BY sentAt ASC").use { s ->
                    assertTrue(s.step())
                    assertEquals("m1", s.getText(0))
                    assertEquals("hello", s.getText(1))
                    assertTrue(s.isNull(2))
                    assertTrue(s.step())
                    assertEquals("m2", s.getText(0))
                    assertEquals("hi back", s.getText(1))
                    assertTrue(s.isNull(2))
                }
                // The column is writable straight away, so the next inbound message can be stamped.
                c.execSQL("UPDATE messages SET arrivedAt = 42 WHERE id = 'm1'")
                c.prepare("SELECT arrivedAt FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(42L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 7 to 8 keeps messages and leaves their file columns null`() =
        runTest {
            // Every attachment that predates v8 is an image or a voice note, and both describe themselves —
            // so null is not a gap here, it is the correct answer, and it is what selects the image bubble
            // for those rows. Two rows to pin it: one plain message and one with an image attachment.
            helper.createDatabase(7).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, recipientId, conversationId, body, sentAt, received, " +
                        "receivedVia, mentions, replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m1','bob','me','bob','hello',1,0,1,'[]',0,0,0,0)",
                )
                c.execSQL(
                    "INSERT INTO messages (id, senderId, recipientId, conversationId, body, sentAt, received, " +
                        "receivedVia, mentions, attachmentHash, attachmentMime, replyToHasAttachment, moderation, " +
                        "pendingKey, kind) " +
                        "VALUES ('m2','bob','me','bob','',2,0,1,'[]','abc','image/jpeg',0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(8, listOf(KnitMigrations.MIGRATION_7_8)).use { c ->
                c.prepare("SELECT id, attachmentName, attachmentSize FROM messages ORDER BY sentAt ASC").use { s ->
                    assertTrue(s.step())
                    assertEquals("m1", s.getText(0))
                    assertTrue(s.isNull(1))
                    assertTrue(s.isNull(2))
                    assertTrue(s.step())
                    assertEquals("m2", s.getText(0))
                    assertTrue(s.isNull(1))
                    assertTrue(s.isNull(2))
                }
                c.execSQL("UPDATE messages SET attachmentName = 'report.pdf', attachmentSize = 1400 WHERE id = 'm1'")
                c.prepare("SELECT attachmentName, attachmentSize FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("report.pdf", s.getText(0))
                    assertEquals(1400L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 8 to 9 keeps peers and reads their open-to-chat flag as off`() =
        runTest {
            // Nobody has asserted the flag on a pre-v9 row, and the wire elides it while off, so 0 is the
            // correct value for every existing peer — no backfill, and the next profile frame sets it.
            helper.createDatabase(8).use { c ->
                c.execSQL("INSERT INTO peers (nodeId, name, status, verified, updatedAt) VALUES ('n1','Ann','around',1,7)")
            }
            helper.runMigrationsAndValidate(9, listOf(KnitMigrations.MIGRATION_8_9)).use { c ->
                c.prepare("SELECT name, openToChat FROM peers WHERE nodeId = 'n1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                    assertEquals(0L, s.getLong(1))
                }
                c.execSQL("UPDATE peers SET openToChat = 1 WHERE nodeId = 'n1'")
                c.prepare("SELECT openToChat FROM peers WHERE nodeId = 'n1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                }
            }
        }

    @Test
    @Suppress("LongMethod") // one case per bump, and this bump carries four things — splitting re-runs the same migration
    fun `migrate 9 to 10 adds the bridge's attribution columns empty and re-indexes the thread`() =
        runTest {
            // One bump carrying four things, so this case checks all four against rows a real device would
            // hold at v9: the six bridged-post columns, the board claim and its match, the board key and its
            // verdict, and the index swap. Empty is the one honest value for every new column — no message
            // written before v10 can be a bridged post and no profile had claimed a board or carried a key,
            // so there is nothing to backfill and no ambiguity about what a null means here.
            helper.createDatabase(9).use { c ->
                c.execSQL("INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat) VALUES ('n1','Ann','around',1,7,0)")
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                        "mentions, replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m1','n1','m-public','hello',1,1,0,'[]',0,0,0,0)",
                )
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                        "mentions, replyToHasAttachment, moderation, pendingKey, kind) " +
                        "VALUES ('m2','n2','m-public','later',9,1,0,'[]',0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(10, listOf(KnitMigrations.MIGRATION_9_10)).use { c ->
                c.prepare("SELECT name, loraNode, loraKey FROM peers WHERE nodeId = 'n1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                    assertTrue("nobody had claimed a board", s.isNull(1))
                    assertTrue("and no profile had carried a key", s.isNull(2))
                }
                c
                    .prepare(
                        "SELECT body, originNode, originName, originViaMqtt, originPeerId, originSigned " +
                            "FROM messages WHERE id = 'm1'",
                    ).use { s ->
                        assertTrue(s.step())
                        assertEquals("hello", s.getText(0))
                        assertTrue("an existing message is not a bridged post", s.isNull(1))
                        assertTrue(s.isNull(2))
                        assertEquals("the flag defaults off, never null", 0L, s.getLong(3))
                        assertTrue("and no post had been matched", s.isNull(4))
                        assertEquals("or checked", 0L, s.getLong(5))
                    }

                // The re-index moves no rows, and this is the half runMigrationsAndValidate cannot see: that a
                // real device's thread comes through the rebuild intact and still reads newest-first.
                c.prepare("SELECT id FROM messages WHERE conversationId = 'm-public' ORDER BY sentAt DESC, id DESC").use { s ->
                    assertTrue(s.step())
                    assertEquals("the newest message still leads the thread", "m2", s.getText(0))
                    assertTrue(s.step())
                    assertEquals("and nothing was lost to the index rebuild", "m1", s.getText(0))
                }

                val indices = mutableListOf<String>()
                c.prepare("PRAGMA index_list(messages)").use { s ->
                    while (s.step()) indices += s.getText(1)
                }
                assertTrue("the thread-ordering index: $indices", "index_messages_conversationId_sentAt_id" in indices)
                assertTrue("the sender-covering index: $indices", "index_messages_conversationId_kind_senderId" in indices)
                assertFalse("the single-column index it replaces is gone: $indices", "index_messages_conversationId" in indices)

                // Column order, not just existence: (conversationId, sentAt, id) is what lets an equality on
                // the thread leave `sentAt` as the scanned suffix, so the window needs no sort. Reordered, the
                // index would still exist and every other test would still pass — slowly.
                val columns = mutableListOf<String>()
                c.prepare("PRAGMA index_info(index_messages_conversationId_sentAt_id)").use { s ->
                    while (s.step()) columns += s.getText(2)
                }
                assertEquals(listOf("conversationId", "sentAt", "id"), columns)

                // And the new columns take what the bridge writes into them: a fully attributed heard post,
                // resolved to a contact and signature-checked.
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                        "mentions, replyToHasAttachment, moderation, pendingKey, kind, " +
                        "originNode, originName, originChannel, originHops, originSnrDeci, originViaMqtt, " +
                        "originPeerId, originSigned) " +
                        "VALUES ('m3','gw','m-public','hi',2,0,5,'[]',0,0,0,0, 305441741,'Bob','LongFast',2,-73,1, 'n1',2)",
                )
                c.execSQL(
                    "UPDATE peers SET loraNode = 3735928559, loraKey = 'oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=' WHERE nodeId = 'n1'",
                )
                c
                    .prepare(
                        "SELECT originNode, originName, originChannel, originHops, originSnrDeci, originViaMqtt, " +
                            "originPeerId, originSigned FROM messages WHERE id = 'm3'",
                    ).use { s ->
                        assertTrue(s.step())
                        assertEquals(305441741L, s.getLong(0))
                        assertEquals("Bob", s.getText(1))
                        assertEquals("LongFast", s.getText(2))
                        assertEquals(2L, s.getLong(3))
                        assertEquals(-73L, s.getLong(4))
                        assertEquals(1L, s.getLong(5))
                        assertEquals("n1", s.getText(6))
                        assertEquals(2L, s.getLong(7))
                    }
                c.prepare("SELECT loraNode, loraKey FROM peers WHERE nodeId = 'n1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("a full 32-bit node number fits", 3735928559L, s.getLong(0))
                    assertEquals("oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=", s.getText(1))
                }
            }
        }

    @Test
    fun `migrate 10 to 11 preserves existing rows and adds the empty drafts table`() =
        runTest {
            // A device upgrading has threads but, by definition, no drafts: the table is new, so an empty one
            // is the whole correct state and there is nothing to backfill.
            helper.createDatabase(10).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                        "mentions, replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned) " +
                        "VALUES ('m1','n1','peer-1','hello',1,1,0,'[]',0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(11, listOf(KnitMigrations.MIGRATION_10_11)).use { c ->
                c.prepare("SELECT body FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("hello", s.getText(0))
                }
                c.prepare("SELECT COUNT(*) FROM drafts").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                // One row per thread, replaced in place — a second draft for the same chat is not a second row.
                c.execSQL("INSERT INTO drafts (conversationId, text, updatedAt) VALUES ('peer-1','half a sen',1)")
                c.execSQL(
                    "INSERT OR REPLACE INTO drafts (conversationId, text, updatedAt) VALUES ('peer-1','half a sentence',2)",
                )
                c.prepare("SELECT COUNT(*), MAX(text) FROM drafts").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                    assertEquals("half a sentence", s.getText(1))
                }
            }
        }

    @Test
    fun `migrate 12 to 13 preserves existing rows and adds the three empty commons tables`() =
        runTest {
            // A room exists only once an invite is pasted, so an upgrading device has none: three empty tables
            // are the whole correct state, and every thread it already holds is untouched.
            helper.createDatabase(12).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                        "mentions, replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned) " +
                        "VALUES ('m1','n1','peer-1','hello',1,1,0,'[]',0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(13, listOf(KnitMigrations.MIGRATION_12_13)).use { c ->
                c.prepare("SELECT body FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("hello", s.getText(0))
                }
                for (table in listOf("commons", "commons_outbox", "commons_members")) {
                    c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                        assertTrue(s.step())
                        assertEquals(0L, s.getLong(0))
                    }
                }
                // A member is one row per (room, node): a second sighting replaces, never duplicates.
                c.execSQL("INSERT INTO commons_members (conversationId, nodeId, seenAt) VALUES ('c-1','n1',1)")
                c.execSQL("INSERT OR REPLACE INTO commons_members (conversationId, nodeId, seenAt) VALUES ('c-1','n1',2)")
                c.prepare("SELECT COUNT(*), MAX(seenAt) FROM commons_members").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                    assertEquals(2L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 13 to 14 preserves existing rows and adds the empty met_peers table`() =
        runTest {
            // "Met" is a live radio signal, so nothing in the older tables can backfill it: the table arrives
            // empty and every upgrader's count starts at zero, while every thread they hold is untouched.
            helper.createDatabase(13).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                        "mentions, replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned) " +
                        "VALUES ('m1','n1','peer-1','hello',1,1,0,'[]',0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(14, listOf(KnitMigrations.MIGRATION_13_14)).use { c ->
                c.prepare("SELECT body FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("hello", s.getText(0))
                }
                c.prepare("SELECT COUNT(*) FROM met_peers").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                // One row per phone: a second sighting is ignored by the insert and touched by the update.
                c.execSQL("INSERT OR IGNORE INTO met_peers (nodeId, firstMetAt, lastMetAt) VALUES ('n1',1,1)")
                c.execSQL("INSERT OR IGNORE INTO met_peers (nodeId, firstMetAt, lastMetAt) VALUES ('n1',2,2)")
                c.prepare("SELECT COUNT(*), MAX(firstMetAt) FROM met_peers").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                    assertEquals(1L, s.getLong(1))
                }
                val indexes = mutableListOf<String>()
                c.prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'met_peers'").use { s ->
                    while (s.step()) indexes += s.getText(0)
                }
                assertTrue("index_met_peers_lastMetAt" in indexes)
            }
        }

    @Test
    fun `migrate 14 to 15 preserves existing rows and adds the empty saved_files table`() =
        runTest {
            helper.createDatabase(14).use { c ->
                c.execSQL("INSERT INTO blobs (hash, mime, bytes) VALUES ('h1','application/pdf',X'01')")
            }
            helper.runMigrationsAndValidate(15, listOf(KnitMigrations.MIGRATION_14_15)).use { c ->
                c.prepare("SELECT COUNT(*) FROM blobs").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                }
                c.prepare("SELECT COUNT(*) FROM saved_files").use { s ->
                    assertTrue(s.step())
                    assertEquals("nothing saved before this build is remembered", 0L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 15 to 16 preserves existing peers and adds the empty peer_profiles table`() =
        runTest {
            helper.createDatabase(15).use { c ->
                c.execSQL("INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat) VALUES ('p1','Pat','',0,1,0)")
            }
            helper.runMigrationsAndValidate(16, listOf(KnitMigrations.MIGRATION_15_16)).use { c ->
                c.prepare("SELECT COUNT(*) FROM peers").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                }
                c.prepare("SELECT COUNT(*) FROM peer_profiles").use { s ->
                    assertTrue(s.step())
                    assertEquals("a proof of key is kept from the next profile pinned", 0L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 16 to 17 marks a stored GIF animated and leaves every other attachment still`() =
        runTest {
            helper.createDatabase(16).use { c ->
                c.execSQL(INSERT_V16 + "VALUES ('gif','n1','peer-1','',1,1,0,'[]',0,0,0,0,0,0,'h1','image/gif')")
                // A GIF re-encoded to animated WebP is indistinguishable from a still sticker without its bytes.
                c.execSQL(INSERT_V16 + "VALUES ('webp','n1','peer-1','',2,1,0,'[]',0,0,0,0,0,0,'h2','image/webp')")
                c.execSQL(INSERT_V16 + "VALUES ('jpeg','n1','peer-1','',3,1,0,'[]',0,0,0,0,0,0,'h3','image/jpeg')")
                c.execSQL(INSERT_V16 + "VALUES ('text','n1','peer-1','hi',4,1,0,'[]',0,0,0,0,0,0,NULL,NULL)")
            }
            helper.runMigrationsAndValidate(17, listOf(KnitMigrations.MIGRATION_16_17)).use { c ->
                val animated = mutableMapOf<String, Long>()
                c.prepare("SELECT id, attachmentAnimated FROM messages").use { s ->
                    while (s.step()) animated[s.getText(0)] = s.getLong(1)
                }
                assertEquals(mapOf("gif" to 1L, "webp" to 0L, "jpeg" to 0L, "text" to 0L), animated)
                // The FTS triggers fired on the backfill's UPDATE and the index still agrees with its table.
                c.execSQL("INSERT INTO messages_fts(messages_fts) VALUES('integrity-check')")
            }
        }

    @Test
    fun `migrate 17 to 18 shows every stored group photo and leaves a photo-less group without one`() =
        runTest {
            // Before v18 a group's photoHash was stored only once its bytes were local and screened, so each
            // one is a photo that renders: the shown column starts as a copy of it (ADR 2026-09.nxcq).
            helper.createDatabase(17).use { c ->
                c.execSQL(
                    "INSERT INTO groups (groupId, name, members, createdBy, createdAt, nameUpdatedAt, left, departed, " +
                        "photoHash, photoUpdatedAt) VALUES ('g-photo','Trail','[\"a\",\"b\"]','a',1,1,0,'[]','ph1',5)",
                )
                c.execSQL(
                    "INSERT INTO groups (groupId, name, members, createdBy, createdAt, nameUpdatedAt, left, departed, " +
                        "photoHash, photoUpdatedAt) VALUES ('g-bare','','[\"a\",\"c\"]','a',2,0,0,'[]',NULL,0)",
                )
            }
            helper.runMigrationsAndValidate(18, listOf(KnitMigrations.MIGRATION_17_18)).use { c ->
                val shown = mutableMapOf<String, String?>()
                c.prepare("SELECT groupId, photoHash, photoShownHash FROM groups").use { s ->
                    while (s.step()) {
                        shown[s.getText(0)] = if (s.isNull(2)) null else s.getText(2)
                        if (!s.isNull(1)) assertEquals("the decided photo is untouched", "ph1", s.getText(1))
                    }
                }
                assertEquals(mapOf("g-photo" to "ph1", "g-bare" to null), shown)
            }
        }

    @Test
    fun `migrate 18 to 19 seeds lastSeenAt from the later of the profile version and the kept proof's stamp`() =
        runTest {
            // The kept proof of key is republished every 12 h while its peer is live, so it outdates the version
            // (the last edit) for anyone still around; a row with no proof falls back to the version (ADR 2026-10.k8ge).
            helper.createDatabase(18).use { c ->
                c.execSQL("INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat) VALUES ('live','Ann','',0,10,0)")
                c.execSQL("INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat) VALUES ('edited','Bo','',0,50,0)")
                c.execSQL("INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat) VALUES ('bare','Cy','',0,7,0)")
                c.execSQL("INSERT INTO peer_profiles (nodeId, signed, sig, sentAt) VALUES ('live',X'01',X'02',40)")
                c.execSQL("INSERT INTO peer_profiles (nodeId, signed, sig, sentAt) VALUES ('edited',X'01',X'02',20)")
            }
            helper.runMigrationsAndValidate(19, listOf(KnitMigrations.MIGRATION_18_19)).use { c ->
                val seen = mutableMapOf<String, Long>()
                c.prepare("SELECT nodeId, lastSeenAt FROM peers").use { s ->
                    while (s.step()) seen[s.getText(0)] = s.getLong(1)
                }
                assertEquals(mapOf("live" to 40L, "edited" to 50L, "bare" to 7L), seen)
            }
        }

    @Test
    fun `migrate 19 to 20 adds the two identity columns empty and indexes the plaintext one`() =
        runTest {
            // Filling the plaintext name would mean decrypting blobs on the open path, so an existing attachment
            // starts without one and learns it on its next save (ADR 2026-10.mptm).
            helper.createDatabase(19).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, mentions, " +
                        "replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned, attachmentHash, " +
                        "attachmentMime, attachmentKey, attachmentAnimated) " +
                        "VALUES ('m1','n1','peer-1','',1,1,0,'[]',0,0,0,0,0,0,'cafe','image/jpeg','a2V5',0)",
                )
            }
            helper.runMigrationsAndValidate(20, listOf(KnitMigrations.MIGRATION_19_20)).use { c ->
                c.prepare("SELECT attachmentPlainHash, attachmentSourceHash FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertTrue(s.isNull(0))
                    assertTrue(s.isNull(1))
                }
                c
                    .prepare(
                        "SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_messages_attachmentPlainHash'",
                    ).use { s -> assertTrue("the want path's lookup is indexed", s.step()) }
            }
        }

    @Test
    fun `migrate 11 to 12 indexes every existing message and keeps the index in step from then on`() =
        runTest {
            // A device upgrading holds history; 'rebuild' must index all of it, and the sync triggers must
            // carry every write after that. The seeded bodies also pin the tokenizer: unicode61 folds case
            // and drops the acute, so `cafe` finds `Café`.
            helper.createDatabase(11).use { c ->
                c.execSQL(INSERT_V11 + "VALUES ('m1','n1','peer-1','Trailhead at dawn',1,1,0,'[]',0,0,0,0,0,0)")
                c.execSQL(INSERT_V11 + "VALUES ('m2','n1','peer-1','Café closes early',2,1,0,'[]',0,0,0,0,0,0)")
            }
            helper.runMigrationsAndValidate(12, listOf(KnitMigrations.MIGRATION_11_12)).use { c ->
                assertEquals("pre-upgrade rows are indexed", listOf("m1"), c.matches("trail*"))
                assertEquals("case and diacritics fold", listOf("m2"), c.matches("cafe"))
                val triggers = mutableListOf<String>()
                c.prepare("SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'messages'").use { s ->
                    while (s.step()) triggers += s.getText(0)
                }
                assertEquals(
                    setOf(
                        "room_fts_content_sync_messages_fts_BEFORE_UPDATE",
                        "room_fts_content_sync_messages_fts_BEFORE_DELETE",
                        "room_fts_content_sync_messages_fts_AFTER_UPDATE",
                        "room_fts_content_sync_messages_fts_AFTER_INSERT",
                    ),
                    triggers.toSet(),
                )
                // An insert is searchable, an update re-indexes, a delete drops out — via the triggers alone.
                c.execSQL(INSERT_V11 + "VALUES ('m3','n1','peer-1','Summit photos',3,1,0,'[]',0,0,0,0,0,0)")
                assertEquals(listOf("m3"), c.matches("summit*"))
                c.execSQL("UPDATE messages SET body = 'Ridge photos' WHERE id = 'm3'")
                assertEquals(emptyList<String>(), c.matches("summit*"))
                assertEquals(listOf("m3"), c.matches("ridge*"))
                c.execSQL("DELETE FROM messages WHERE id = 'm1'")
                assertEquals(emptyList<String>(), c.matches("trail*"))
                // Throws if the index and its content table disagree.
                c.execSQL("INSERT INTO messages_fts(messages_fts) VALUES('integrity-check')")
            }
        }

    private fun SQLiteConnection.matches(match: String): List<String> =
        buildList {
            prepare(
                "SELECT id FROM messages WHERE rowid IN (SELECT rowid FROM messages_fts WHERE messages_fts MATCH ?) " +
                    "ORDER BY id",
            ).use { s ->
                s.bindText(1, match)
                while (s.step()) add(s.getText(0))
            }
        }

    @Test
    fun `migrate 20 to 21 recreates the ratchet receive tables empty, keyed by root tag`() =
        runTest {
            // A tag is an HKDF of the session root, which SQL cannot compute, and a stale row's root is the one thing
            // #135 says is unknowable: the receive state starts over, while the session and our epoch privs stay so
            // every frame still opens by deriving its epoch afresh (ADR 2026-10.gcrd).
            helper.createDatabase(20).use { c ->
                c.execSQL(
                    "INSERT INTO ratchet_sessions (peerId, confirmed, weAreInitiator, root, prevRootWeAreInitiator, prevRootExpiresAt, " +
                        "establishedAt, initPkid, peerBaseEpoch, sendEpoch, sendCount, sendEpochStartedAt, sendEpochBaseEpoch, " +
                        "highestPeAcked, lastResetSentAt, updatedAt) VALUES ('p1',1,0,x'01',0,0,5,0,4,3,0,5,4,3,0,5)",
                )
                c.execSQL("INSERT INTO ratchet_local_epochs (peerId, epoch, priv, pub, createdAt) VALUES ('p1',3,x'02',x'03',5)")
                c.execSQL("INSERT INTO ratchet_recv_epochs (peerId, epoch, chainKey, next, lastUsedAt) VALUES ('p1',4,x'04',1,5)")
                c.execSQL("INSERT INTO ratchet_skipped_keys (peerId, epoch, idx, msgKey, createdAt) VALUES ('p1',4,0,x'05',5)")
            }
            helper.runMigrationsAndValidate(21, listOf(KnitMigrations.MIGRATION_20_21)).use { c ->
                for ((table, kept) in listOf(
                    "ratchet_sessions" to 1L,
                    "ratchet_local_epochs" to 1L,
                    "ratchet_recv_epochs" to 0L,
                    "ratchet_skipped_keys" to 0L,
                )) {
                    c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                        assertTrue(s.step())
                        assertEquals(table, kept, s.getLong(0))
                    }
                }
                // Two roots' chains for one epoch number, and their keys for one index, now sit side by side.
                c.execSQL(
                    "INSERT INTO ratchet_recv_epochs (peerId, epoch, rootTag, chainKey, next, lastUsedAt) VALUES ('p1',4,1,x'04',1,5)",
                )
                c.execSQL(
                    "INSERT INTO ratchet_recv_epochs (peerId, epoch, rootTag, chainKey, next, lastUsedAt) VALUES ('p1',4,2,x'06',3,6)",
                )
                c.execSQL(
                    "INSERT INTO ratchet_skipped_keys (peerId, epoch, idx, rootTag, msgKey, createdAt) VALUES ('p1',4,0,1,x'05',5)",
                )
                c.execSQL(
                    "INSERT INTO ratchet_skipped_keys (peerId, epoch, idx, rootTag, msgKey, createdAt) VALUES ('p1',4,0,2,x'07',6)",
                )
                c.prepare("SELECT COUNT(*) FROM ratchet_recv_epochs WHERE peerId = 'p1' AND epoch = 4").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                }
                c.prepare("SELECT COUNT(*) FROM ratchet_skipped_keys WHERE peerId = 'p1' AND epoch = 4 AND idx = 0").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 21 to 22 fills each member's clocks from the leave and rejoin lines of the groups still held`() =
        runTest {
            // The lines' `sentAt`s were the clocks until now (ADR 2026-09.v6fu); a line the sweep already took is a
            // clock already lost and stays 0, the reading it had. A line in a thread whose group is gone fills nothing.
            helper.createDatabase(21).use { c ->
                c.execSQL(
                    "INSERT INTO groups (groupId, name, members, createdBy, createdAt, nameUpdatedAt, left, departed, " +
                        "photoHash, photoUpdatedAt, photoShownHash) VALUES ('g-1','','[\"me\",\"bo\"]','me',1,0,0,'[\"cy\"]',NULL,0,NULL)",
                )
                // Alice left and came back, Cy left, Bo only spoke; and a line in a thread with no group row.
                c.execSQL(INSERT_V21 + "VALUES ('leave:g-1:al','al','g-1','',10,1,0,'[]',0,0,0,1,0,0,0)")
                c.execSQL(INSERT_V21 + "VALUES ('rejoin:g-1:al','al','g-1','',20,1,0,'[]',0,0,0,9,0,0,0)")
                c.execSQL(INSERT_V21 + "VALUES ('leave:g-1:cy','cy','g-1','',30,1,0,'[]',0,0,0,1,0,0,0)")
                c.execSQL(INSERT_V21 + "VALUES ('m-1','bo','g-1','leave:g-1:bo',40,1,0,'[]',0,0,0,0,0,0,0)")
                c.execSQL(INSERT_V21 + "VALUES ('leave:g-gone:al','al','g-gone','',50,1,0,'[]',0,0,0,1,0,0,0)")
            }
            helper.runMigrationsAndValidate(22, listOf(KnitMigrations.MIGRATION_21_22)).use { c ->
                val clocks = mutableMapOf<Pair<String, String>, Pair<Long, Long>>()
                c.prepare("SELECT groupId, memberId, leftAt, rejoinedAt FROM group_member_clocks").use { s ->
                    while (s.step()) clocks[s.getText(0) to s.getText(1)] = s.getLong(2) to s.getLong(3)
                }
                assertEquals(mapOf(("g-1" to "al") to (10L to 20L), ("g-1" to "cy") to (30L to 0L)), clocks)
                c.prepare("SELECT COUNT(*) FROM messages WHERE kind IN (1, 9)").use { s ->
                    assertTrue(s.step())
                    assertEquals("the lines stay, as lines", 4L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 21 to 22 leaves every message's new columns at their upgrade values and every table it adds empty`() =
        runTest {
            helper.createDatabase(21).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, mentions, " +
                        "replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned, attachmentAnimated, " +
                        "replyToId, replyToAuthorId, replyToSnippet, attachmentHash, attachmentMime, attachmentSize) " +
                        "VALUES ('r1','n1','peer-1','sure',2,1,0,'[]',0,0,0,0,0,0,0,'o1','n2','old words','H1','video/mp4',2000000)",
                )
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat, lastSeenAt) VALUES ('p1','Pat','',0,1,0,0)",
                )
                c.execSQL("INSERT INTO blobs (hash, mime, bytes) VALUES ('h1', 'image/jpeg', x'01')")
            }
            helper.runMigrationsAndValidate(22, listOf(KnitMigrations.MIGRATION_21_22)).use { c ->
                c
                    .prepare(
                        "SELECT replyCheck, replyToFlagged, replyToSnippet, attachmentFetchApproved, attachmentSize, " +
                            "videoDurationMs, videoWidth, videoHeight, videoPoster, videoPosterFlagged, attachmentMime " +
                            "FROM messages WHERE id = 'r1'",
                    ).use { s ->
                        assertTrue(s.step())
                        // A verified quote is rebuilt with localized labels SQL cannot produce, so nothing is judged
                        // here; the mesh start's backlog pass does it (ADR 2026-10.gpa3).
                        assertEquals(0L, s.getLong(0))
                        assertEquals(0L, s.getLong(1))
                        assertEquals("old words", s.getText(2))
                        // ADR 2026-10.js2p: the tap is the user's, never inferred at upgrade.
                        assertEquals(0L, s.getLong(3))
                        assertEquals(2_000_000L, s.getLong(4))
                        // ADR 2026-10.hmfe: nothing before this build sent a video, so no row describes one.
                        (5..8).forEach { assertTrue("column $it is null", s.isNull(it)) }
                        assertEquals("no poster is flagged at upgrade", 0L, s.getLong(9))
                        assertEquals("video/mp4", s.getText(10))
                    }
                listOf("index_messages_replyToId_replyCheck", "index_messages_attachmentHash").forEach { index ->
                    c.prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND name = '$index'").use { s ->
                        assertTrue("$index exists", s.step())
                    }
                }
                c.prepare("SELECT (SELECT COUNT(*) FROM peers), (SELECT COUNT(*) FROM blobs)").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                    assertEquals(1L, s.getLong(1))
                }
                // A badge is kept from the next sealed profile; a photo proves itself on its next round.
                c.prepare("SELECT (SELECT COUNT(*) FROM peer_badges), (SELECT COUNT(*) FROM attachment_holders)").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                    assertEquals(0L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 22 to 23 keeps a voice note and leaves its transcript null`() =
        runTest {
            helper.createDatabase(22).use { c ->
                c.execSQL(
                    INSERT_V21.replace(
                        ") ",
                        ", replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, attachmentHash, " +
                            "attachmentMime, voiceDurationMs) ",
                    ) + "VALUES ('v1','n1','peer-1','',1,1,0,'[]',0,0,0,0,0,0,0,0,0,0,0,'H1','audio/aac',7400)",
                )
            }
            helper.runMigrationsAndValidate(23, listOf(KnitMigrations.MIGRATION_22_23)).use { c ->
                c.prepare("SELECT voiceDurationMs, voiceTranscript FROM messages WHERE id = 'v1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(7_400L, s.getLong(0))
                    // ADR 2026-10.am8d: a note is written out only on the person's tap, never at upgrade.
                    assertTrue(s.isNull(1))
                }
            }
        }

    @Test
    fun `migrate 23 to 24 keeps every row and adds the two empty scope-config tables`() =
        runTest {
            helper.createDatabase(23).use { c ->
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat, lastSeenAt) VALUES ('p1','Pat','',0,1,0,1)",
                )
            }
            helper.runMigrationsAndValidate(24, listOf(KnitMigrations.MIGRATION_23_24)).use { c ->
                c
                    .prepare(
                        "SELECT (SELECT COUNT(*) FROM peers), (SELECT COUNT(*) FROM scope_configs), (SELECT COUNT(*) FROM spool_declared)",
                    ).use { s ->
                        assertTrue(s.step())
                        assertEquals(1L, s.getLong(0))
                        // docs/SPOOL_PROTOCOL.md §5: nothing before this build received a config, and nobody has declared one.
                        assertEquals(0L, s.getLong(1))
                        assertEquals(0L, s.getLong(2))
                    }
                // Keyed by (conversation, issuer): two issuers of one conversation are two rows.
                c.execSQL(
                    "INSERT INTO scope_configs (conversationId, issuer, groupId, spools, maxFrames, ttlMs, maxBlob, version, receivedAt) " +
                        "VALUES ('g1','a','g1','[]',1,1,1,1,1), ('g1','b','g1','[]',1,1,1,2,1)",
                )
                c.prepare("SELECT COUNT(*) FROM scope_configs WHERE conversationId = 'g1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 24 to 25 keeps every message and draft and leaves their styles null`() =
        runTest {
            helper.createDatabase(24).use { c ->
                c.execSQL(
                    INSERT_V21.replace(") ", ", replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged) ") +
                        "VALUES ('m1','n1','peer-1','plain words',1,1,0,'[]',0,0,0,0,0,0,0,0,0,0,0)",
                )
                c.execSQL("INSERT INTO drafts (conversationId, text, updatedAt) VALUES ('peer-1', 'half a thought', 9)")
            }
            helper.runMigrationsAndValidate(25, listOf(KnitMigrations.MIGRATION_24_25)).use { c ->
                c.prepare("SELECT body, styles FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("plain words", s.getText(0))
                    // ADR 2026-10.p95v: nothing before this build sent a style, so every row is unformatted.
                    assertTrue(s.isNull(1))
                }
                c.prepare("SELECT text, updatedAt, styles FROM drafts WHERE conversationId = 'peer-1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("half a thought", s.getText(0))
                    assertEquals(9L, s.getLong(1))
                    assertTrue(s.isNull(2))
                }
            }
        }

    @Test
    fun `migrate 25 to 26 keeps every message and adds the empty pins table`() =
        runTest {
            helper.createDatabase(25).use { c ->
                c.execSQL(
                    INSERT_V21.replace(") ", ", replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged) ") +
                        "VALUES ('m1','n1','peer-1','meet at the gate',1,1,0,'[]',0,0,0,0,0,0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(26, listOf(KnitMigrations.MIGRATION_25_26)).use { c ->
                c.prepare("SELECT (SELECT COUNT(*) FROM messages), (SELECT COUNT(*) FROM pins)").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                    // #42: nothing before this build pinned anything.
                    assertEquals(0L, s.getLong(1))
                }
                // Keyed by message id alone, with no FK to messages, so a pin naming a message this phone does not
                // hold is a legal row (the startup sweep reclaims it), and pinning one message twice keeps one row.
                c.execSQL("INSERT INTO pins (messageId, pinnedAt) VALUES ('m1',5), ('not-here',6)")
                c.execSQL("INSERT OR REPLACE INTO pins (messageId, pinnedAt) VALUES ('m1',7)")
                c.prepare("SELECT COUNT(*), MAX(pinnedAt) FROM pins").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                    assertEquals(7L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 26 to 27 keeps every message and leaves its translation and declared languages empty`() =
        runTest {
            helper.createDatabase(26).use { c ->
                c.execSQL(
                    INSERT_V21.replace(") ", ", replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged) ") +
                        "VALUES ('m1','n1','peer-1','¿vienes?',1,1,0,'[]',0,0,0,0,0,0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(27, listOf(KnitMigrations.MIGRATION_26_27)).use { c ->
                c
                    .prepare(
                        "SELECT body, translation, translationFrom, translationTo, translationFlagged, translationGuessed, " +
                            "bodyLang, authorReads FROM messages WHERE id = 'm1'",
                    ).use { s ->
                        assertTrue(s.step())
                        assertEquals("¿vienes?", s.getText(0))
                        // ADR 2026-10.t2h6's 2026-10-29 amendment: nothing was kept or declared before this build.
                        assertTrue(s.isNull(1))
                        assertTrue(s.isNull(2))
                        assertTrue(s.isNull(3))
                        assertEquals(0L, s.getLong(4))
                        assertEquals(0L, s.getLong(5))
                        assertTrue(s.isNull(6))
                        assertTrue(s.isNull(7))
                    }
            }
        }

    @Test
    fun `migrate 27 to 28 keeps every message and adds the empty lora_direct_seen table`() =
        runTest {
            helper.createDatabase(27).use { c ->
                c.execSQL(
                    INSERT_V21.replace(
                        ") ",
                        ", replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, translationFlagged, " +
                            "translationGuessed) ",
                    ) +
                        "VALUES ('m1','n1','peer-1','meet at the gate',1,1,0,'[]',0,0,0,0,0,0,0,0,0,0,0,0,0)",
                )
                c.execSQL("INSERT INTO pins (messageId, pinnedAt) VALUES ('m1',5)")
            }
            helper.runMigrationsAndValidate(28, listOf(KnitMigrations.MIGRATION_27_28)).use { c ->
                val counts = "SELECT (SELECT COUNT(*) FROM messages), (SELECT COUNT(*) FROM pins), (SELECT COUNT(*) FROM lora_direct_seen)"
                c.prepare(counts).use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                    assertEquals(1L, s.getLong(1))
                    // ADR 2026-10.x9fa: no build before this took a compact copy.
                    assertEquals(0L, s.getLong(2))
                }
                // Keyed by frame id alone, with no FK to messages: a row outlives a deleted message on purpose (it is what
                // keeps the deletion), and a second copy of one frame keeps the first row.
                c.execSQL("INSERT INTO lora_direct_seen (frameId, peerId, arrivedAt, ratchetDone) VALUES ('gone','peer-1',10,0)")
                c.execSQL("INSERT OR IGNORE INTO lora_direct_seen (frameId, peerId, arrivedAt, ratchetDone) VALUES ('gone','peer-2',11,1)")
                c.prepare("SELECT COUNT(*), MAX(peerId), MAX(ratchetDone) FROM lora_direct_seen").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                    assertEquals("peer-1", s.getText(1))
                    assertEquals(0L, s.getLong(2))
                }
            }
        }

    @Test
    fun `migrate 28 to 29 keeps every ratchet session and leaves its own-init stamp null`() =
        runTest {
            helper.createDatabase(28).use { c ->
                c.execSQL(
                    "INSERT INTO ratchet_sessions (peerId, confirmed, weAreInitiator, root, prevRoot, prevRootWeAreInitiator, " +
                        "prevRootExpiresAt, establishedAt, initEphPub, initPkid, peerInitEphPub, peerBasePub, peerBaseEpoch, " +
                        "sendEpoch, sendEpochPub, sendChainKey, sendCount, sendEpochStartedAt, sendEpochBaseEpoch, sendEpochExport, " +
                        "highestPeAcked, lastResetSentAt, updatedAt) " +
                        "VALUES ('peer-1',1,0,x'01',x'02',1,500,100,NULL,1,x'03',NULL,0,2,NULL,NULL,0,0,0,NULL,0,0,7)",
                )
            }
            helper.runMigrationsAndValidate(29, listOf(KnitMigrations.MIGRATION_28_29)).use { c ->
                c
                    .prepare(
                        "SELECT confirmed, prevRootWeAreInitiator, establishedAt, sendEpoch, prevRootOwnInitAt FROM ratchet_sessions",
                    ).use { s ->
                        assertTrue(s.step())
                        assertEquals(1L, s.getLong(0))
                        assertEquals(1L, s.getLong(1))
                        assertEquals(100L, s.getLong(2))
                        assertEquals(2L, s.getLong(3))
                        // ADR 2026-10.4mjm: no build before this recorded a lost race's own init, so no session reclaims one.
                        assertTrue(s.isNull(4))
                        assertFalse(s.step())
                    }
                // The race-loser branch's write: the stamp is an ordinary nullable integer.
                c.execSQL("UPDATE ratchet_sessions SET prevRootOwnInitAt = 90 WHERE peerId = 'peer-1'")
                c.prepare("SELECT prevRootOwnInitAt FROM ratchet_sessions").use { s ->
                    assertTrue(s.step())
                    assertEquals(90L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 29 to 30 keeps every peer, leaves its advertised photo unknown and adds the empty refusals`() =
        runTest {
            helper.createDatabase(29).use { c ->
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, avatarHash, verified, updatedAt, openToChat, lastSeenAt) " +
                        "VALUES ('peer-1','Ann','',  'face',0,7,0,9)",
                )
            }
            helper.runMigrationsAndValidate(30, listOf(KnitMigrations.MIGRATION_29_30)).use { c ->
                c.prepare("SELECT name, avatarHash, advertisedAvatar, advertisedKnown FROM peers").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                    assertEquals("face", s.getText(1))
                    // ADR 2026-11.4ckq: never backfilled from the shown face, which would mark a stranded face as settled.
                    assertTrue(s.isNull(2))
                    assertEquals(0L, s.getLong(3))
                    assertFalse(s.step())
                }
                c.prepare("SELECT COUNT(*) FROM photo_refusals").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                // The writers' shape: the decided photo beside the shown one, and a refusal keyed by hash.
                c.execSQL("UPDATE peers SET advertisedAvatar = 'next', advertisedKnown = 1 WHERE nodeId = 'peer-1'")
                c.execSQL("INSERT INTO photo_refusals (hash, holder, size) VALUES ('big', '', 2000000)")
                // A holder mark beside the hash's own refusal: one row per (hash, holder).
                c.execSQL("INSERT INTO photo_refusals (hash, holder, size) VALUES ('big', 'liar', 0)")
                c.prepare("SELECT nodeId FROM peers WHERE advertisedAvatar = 'next'").use { s ->
                    assertTrue(s.step())
                    assertEquals("peer-1", s.getText(0))
                }
            }
        }

    @Test
    fun `migrate 30 to 31 keeps every message and leaves its draft language empty`() =
        runTest {
            helper.createDatabase(30).use { c ->
                c.execSQL(
                    INSERT_V21.replace(
                        ") ",
                        ", replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, translationFlagged, " +
                            "translationGuessed) ",
                    ) +
                        "VALUES ('m1','me','peer-1','are you coming?',1,1,0,'[]',0,0,0,0,0,0,0,0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(31, listOf(KnitMigrations.MIGRATION_30_31)).use { c ->
                c.prepare("SELECT body, draftTranslatedFrom FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("are you coming?", s.getText(0))
                    // ADR 2026-10.t2h6's 2026-11-02 amendment: no build before this recorded a translated draft's language,
                    // so an existing row is read by its body, as before.
                    assertTrue(s.isNull(1))
                    assertFalse(s.step())
                }
            }
        }

    @Test
    fun `migrate 31 to 32 keeps every peer and adds the empty presence-key and link-owed reset tables`() =
        runTest {
            helper.createDatabase(31).use { c ->
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, avatarHash, verified, updatedAt, openToChat, lastSeenAt, advertisedKnown) " +
                        "VALUES ('peer-1','Ann','',NULL,1,7,0,9,0)",
                )
            }
            helper.runMigrationsAndValidate(32, listOf(KnitMigrations.MIGRATION_31_32)).use { c ->
                c.prepare("SELECT name FROM peers").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                    assertFalse(s.step())
                }
                for (table in listOf("own_presence_keys", "peer_presence_keys", "link_owed_resets")) {
                    c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                        assertTrue(s.step())
                        assertEquals(table, 0L, s.getLong(0))
                    }
                }
                // The writers' shapes (ADR 2026-11.xp6d): a next key (no activation, no mark yet) beside the current one,
                // and a contact's key under the root its frame opened in, one row per (peer, generation).
                c.execSQL(
                    "INSERT INTO own_presence_keys (generation, key, mintedAt, activatedAt, audience, markSlot, markRestart) " +
                        "VALUES (5, x'00', 1, 2, 'peer-1', 3, 0), (6, x'01', 2, NULL, 'peer-1', NULL, NULL)",
                )
                c.execSQL(
                    "INSERT INTO peer_presence_keys (nodeId, generation, key, receivedAt, rootTag) " +
                        "VALUES ('peer-1', 5, x'02', 4, -9), ('peer-1', 6, x'03', 4, -9)",
                )
                c.prepare("SELECT generation FROM own_presence_keys WHERE activatedAt IS NULL").use { s ->
                    assertTrue(s.step())
                    assertEquals(6L, s.getLong(0))
                }
                c.prepare("SELECT COUNT(*) FROM peer_presence_keys WHERE nodeId = 'peer-1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                }
                // A restore's link-owed reset: owed before it is sealed (no wire, no tag), then kept with its root.
                c.execSQL("INSERT INTO link_owed_resets (nodeId, wire, rootTag, owedSince) VALUES ('peer-1', NULL, NULL, 8)")
                c.execSQL("UPDATE link_owed_resets SET wire = x'04', rootTag = -3 WHERE nodeId = 'peer-1'")
                c.prepare("SELECT rootTag FROM link_owed_resets WHERE nodeId = 'peer-1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(-3L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 32 to 33 keeps every message and records none as sealed inside a confirmed session`() =
        runTest {
            helper.createDatabase(32).use { c ->
                c.execSQL(
                    INSERT_V21.replace(
                        ") ",
                        ", replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, translationFlagged, " +
                            "translationGuessed) ",
                    ) +
                        "VALUES ('m1','me','peer-1','are you coming?',1,1,0,'[]',0,0,0,0,0,0,0,0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(33, listOf(KnitMigrations.MIGRATION_32_33)).use { c ->
                c.prepare("SELECT body, sealedConfirmed FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("are you coming?", s.getText(0))
                    // #301: no build before this recorded the session a DM was sealed in, so an existing row keeps every
                    // answer it took before.
                    assertEquals(0L, s.getLong(1))
                    assertFalse(s.step())
                }
            }
        }

    @Test
    fun `migrate 33 to 34 keeps every peer and adds the empty DM scope anchor table`() =
        runTest {
            helper.createDatabase(33).use { c ->
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, avatarHash, verified, updatedAt, openToChat, lastSeenAt, advertisedKnown) " +
                        "VALUES ('peer-1','Ann','',NULL,1,7,0,9,0)",
                )
            }
            helper.runMigrationsAndValidate(34, listOf(KnitMigrations.MIGRATION_33_34)).use { c ->
                c.prepare("SELECT name FROM peers").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                    assertFalse(s.step())
                }
                c.prepare("SELECT COUNT(*) FROM dm_scope_anchors").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                // The writer's shape (ADR 2026-11.dgj2): an unarmed anchor, then the restore arms it.
                c.execSQL(
                    "INSERT INTO dm_scope_anchors (peerId, scopeId, sealKey, nonceKey, armedUntil, updatedAt) " +
                        "VALUES ('peer-1', x'01', x'02', x'03', 0, 5)",
                )
                c.execSQL("UPDATE dm_scope_anchors SET armedUntil = 9 WHERE peerId = 'peer-1'")
                c.prepare("SELECT armedUntil FROM dm_scope_anchors WHERE peerId = 'peer-1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(9L, s.getLong(0))
                }
            }
        }

    @Test
    fun `migrate 34 to 35 keeps every receipt unread and adds the empty read_marks table`() =
        runTest {
            // A read was never observed before this version, so every existing receipt row stays unread: inventing a read
            // is the thing ADR 036's "predates the table" rule forbids for deliveries, and it holds for reads too.
            helper.createDatabase(34).use { c ->
                c.execSQL("INSERT INTO message_receipts (messageId, ackerNodeId, notedAt, via) VALUES ('m1','sam',9,1)")
            }
            helper.runMigrationsAndValidate(35, listOf(KnitMigrations.MIGRATION_34_35)).use { c ->
                c.prepare("SELECT notedAt, via, readAt FROM message_receipts WHERE messageId = 'm1' AND ackerNodeId = 'sam'").use { s ->
                    assertTrue(s.step())
                    assertEquals(9L, s.getLong(0))
                    assertEquals(1L, s.getLong(1))
                    assertTrue(s.isNull(2))
                    assertFalse(s.step())
                }
                c.prepare("SELECT COUNT(*) FROM read_marks").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                // The writers' shapes: a read stamped on the receipt row, and an owed read mark later told under a root.
                c.execSQL("UPDATE message_receipts SET readAt = 12 WHERE messageId = 'm1' AND ackerNodeId = 'sam'")
                c.execSQL(
                    "INSERT INTO read_marks (messageId, authorId, conversationId, readAt, toldAt, toldRoot) " +
                        "VALUES ('m2', 'ann', 'ann', 5, NULL, NULL)",
                )
                c.execSQL("UPDATE read_marks SET toldAt = 6, toldRoot = -3 WHERE messageId = 'm2'")
                c.prepare("SELECT readAt FROM message_receipts WHERE messageId = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(12L, s.getLong(0))
                }
                c.prepare("SELECT toldAt, toldRoot FROM read_marks WHERE messageId = 'm2'").use { s ->
                    assertTrue(s.step())
                    assertEquals(6L, s.getLong(0))
                    assertEquals(-3L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 35 to 36 keeps every peer and records no MeshCore board for any`() =
        runTest {
            helper.createDatabase(35).use { c ->
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat, loraNode, loraKey, lastSeenAt, " +
                        "advertisedKnown) VALUES ('peer-1','Ann','',1,7,0,3735928559,'lora-key',9,1)",
                )
            }
            helper.runMigrationsAndValidate(36, listOf(KnitMigrations.MIGRATION_35_36)).use { c ->
                c.prepare("SELECT name, verified, loraNode, loraKey, meshcoreKey FROM peers WHERE nodeId = 'peer-1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                    assertEquals(1L, s.getLong(1))
                    assertEquals(3735928559L, s.getLong(2))
                    assertEquals("lora-key", s.getText(3))
                    // ADR 2026-11.gsqu, Stage 4: no profile before this carried one; the next sealed profile fills it.
                    assertTrue(s.isNull(4))
                    assertFalse(s.step())
                }
                // The sealed writer's shape: the column takes a key and gives it back.
                c.execSQL("UPDATE peers SET meshcoreKey = '11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=' WHERE nodeId = 'peer-1'")
                c.prepare("SELECT meshcoreKey FROM peers WHERE nodeId = 'peer-1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=", s.getText(0))
                }
            }
        }

    @Test
    fun `migrate 36 to 37 keeps every peer and adds an empty MeshCore setup table`() =
        runTest {
            helper.createDatabase(36).use { c ->
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat, lastSeenAt, advertisedKnown) " +
                        "VALUES ('peer-1','Ann','',1,7,0,9,1)",
                )
            }
            helper.runMigrationsAndValidate(37, listOf(KnitMigrations.MIGRATION_36_37)).use { c ->
                c.prepare("SELECT name FROM peers").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                }
                c.prepare("SELECT COUNT(*) FROM meshcore_setup").use { s ->
                    assertTrue(s.step())
                    assertEquals("no build before this persisted one", 0L, s.getLong(0))
                }
                // The writer's shape (ADR 2026-11.gsqu's Stage 5b-2 amendment): a setup's record, then an unbind's pending mark.
                c.execSQL(
                    "INSERT INTO meshcore_setup (address, boardDigest, slot, slotWritten, priorName, priorManualAdd, priorAutoadd, " +
                        "pendingCleanup) VALUES ('AA:BB', '0123456789abcdef', 1, 1, x'416e6e', 0, NULL, 0)",
                )
                c.execSQL("UPDATE meshcore_setup SET pendingCleanup = 1 WHERE address = 'AA:BB'")
                c.prepare("SELECT slot, pendingCleanup, priorAutoadd FROM meshcore_setup WHERE address = 'AA:BB'").use { s ->
                    assertTrue(s.step())
                    assertEquals(1L, s.getLong(0))
                    assertEquals(1L, s.getLong(1))
                    assertTrue(s.isNull(2))
                }
            }
        }

    @Test
    fun `migrate 37 to 38 keeps every message and tags none of them`() =
        runTest {
            helper.createDatabase(37).use { c ->
                c.execSQL(
                    INSERT_V21.replace(
                        ") ",
                        ", originNode, replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, " +
                            "translationFlagged, translationGuessed, sealedConfirmed) ",
                    ) +
                        "VALUES ('m1','me','m-meshcore','see you at the trailhead',1,1,0,'[]',0,0,0,0,0,0,0,-1,0,0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(38, listOf(KnitMigrations.MIGRATION_37_38)).use { c ->
                c.prepare("SELECT body, meshcoreTag FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("see you at the trailhead", s.getText(0))
                    // ADR 2026-11.gsqu's 2026-11-21 amendment: the stamp an older post's tag needs was never kept.
                    assertTrue(s.isNull(1))
                    assertFalse(s.step())
                }
                // The writer's shape: a tag with the row, found again by the index.
                c.execSQL("UPDATE messages SET meshcoreTag = 'b45pc4ek' WHERE id = 'm1'")
                c.prepare("SELECT id FROM messages WHERE meshcoreTag = 'b45pc4ek'").use { s ->
                    assertTrue(s.step())
                    assertEquals("m1", s.getText(0))
                }
            }
        }

    @Test
    fun `migrate 38 to 39 keeps every message, calls none a sticker and adds an empty stickers table`() =
        runTest {
            helper.createDatabase(38).use { c ->
                c.execSQL(
                    INSERT_V21.replace(
                        ") ",
                        ", originNode, replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, " +
                            "translationFlagged, translationGuessed, sealedConfirmed, attachmentHash, attachmentMime) ",
                    ) +
                        "VALUES ('m1','me','peer-1','',1,1,0,'[]',0,0,0,0,0,0,0,-1,0,0,0,0,0,0,0,'h-sticker','image/webp')",
                )
            }
            helper.runMigrationsAndValidate(39, listOf(KnitMigrations.MIGRATION_38_39)).use { c ->
                c.prepare("SELECT attachmentHash, attachmentSticker FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("h-sticker", s.getText(0))
                    // ADR 2026-11.rk6d: the flag is read off the bytes, which SQL cannot, so nothing is backfilled.
                    assertEquals(0L, s.getLong(1))
                    assertFalse(s.step())
                }
                c.prepare("SELECT COUNT(*) FROM stickers").use { s ->
                    assertTrue(s.step())
                    assertEquals("no build before this saved one", 0L, s.getLong(0))
                }
                // The writers' shapes: a landed sticker marked on its row, then saved to the tray under its plaintext.
                c.execSQL("UPDATE messages SET attachmentSticker = 1 WHERE attachmentHash = 'h-sticker'")
                c.execSQL(
                    "INSERT INTO stickers (plainHash, blobHash, blobKey, mime, animated, savedAt) " +
                        "VALUES ('p-sticker', 'h-sticker', 'a2V5', 'image/webp', 0, 5)",
                )
                c.prepare("SELECT id FROM messages WHERE attachmentSticker = 1 ORDER BY sentAt DESC").use { s ->
                    assertTrue(s.step())
                    assertEquals("m1", s.getText(0))
                }
                c.prepare("SELECT blobHash, blobKey FROM stickers WHERE plainHash = 'p-sticker'").use { s ->
                    assertTrue(s.step())
                    assertEquals("h-sticker", s.getText(0))
                    assertEquals("a2V5", s.getText(1))
                }
            }
        }

    @Test
    fun `migrate 39 to 40 adds an empty uploads ledger`() =
        runTest {
            helper.createDatabase(39).use { }
            helper.runMigrationsAndValidate(40, listOf(KnitMigrations.MIGRATION_39_40)).use { c ->
                c.prepare("SELECT COUNT(*) FROM spool_uploads").use { s ->
                    assertTrue(s.step())
                    assertEquals("no build before this kept one", 0L, s.getLong(0))
                }
                // A row of the writer's shape (ADR 2026-11.b9q8); `RoomSpoolUploadLedgerTest` runs the writer's own SQL.
                c.execSQL("INSERT INTO spool_uploads (scopeHex, blobIdHex, expiresAt) VALUES ('s1', 'b1', 10)")
                c.prepare("SELECT scopeHex, blobIdHex, expiresAt FROM spool_uploads").use { s ->
                    assertTrue(s.step())
                    assertEquals("s1", s.getText(0))
                    assertEquals(10L, s.getLong(2))
                }
            }
        }

    @Test
    fun `migrate 40 to 41 adds an empty accounted ledger`() =
        runTest {
            helper.createDatabase(40).use { }
            helper.runMigrationsAndValidate(41, listOf(KnitMigrations.MIGRATION_40_41)).use { c ->
                c.prepare("SELECT COUNT(*) FROM spool_accounted").use { s ->
                    assertTrue(s.step())
                    assertEquals("no build before this kept one", 0L, s.getLong(0))
                }
                // A row of the writer's shape (ADR 2026-11.p76f); `RoomSpoolAccountedLedgerTest` runs the writer's own SQL.
                c.execSQL(
                    "INSERT INTO spool_accounted (spoolKey, scopeHex, blobIdHex, accountedAt, expiresAt) VALUES ('k1', 's1', 'b1', 5, 10)",
                )
                c.prepare("SELECT spoolKey, scopeHex, blobIdHex, accountedAt, expiresAt FROM spool_accounted").use { s ->
                    assertTrue(s.step())
                    assertEquals("k1", s.getText(0))
                    assertEquals(10L, s.getLong(4))
                }
            }
        }

    @Test
    fun `migrate 41 to 42 keeps every session with its floor carried over and adds the empty post-quantum tables`() =
        runTest {
            helper.createDatabase(41).use { c ->
                c.execSQL(
                    "INSERT INTO ratchet_sessions (peerId, confirmed, weAreInitiator, root, prevRoot, prevRootWeAreInitiator, " +
                        "prevRootExpiresAt, establishedAt, initEphPub, initPkid, peerInitEphPub, peerBasePub, peerBaseEpoch, " +
                        "sendEpoch, sendEpochPub, sendChainKey, sendCount, sendEpochStartedAt, sendEpochBaseEpoch, sendEpochExport, " +
                        "highestPeAcked, lastResetSentAt, updatedAt) " +
                        "VALUES ('peer-1',1,0,x'01',x'02',1,500,100,NULL,1,x'03',NULL,0,2,NULL,NULL,0,0,0,NULL,0,4242,7), " +
                        "('peer-2',0,1,x'04',NULL,0,0,100,x'05',2,NULL,NULL,0,0,NULL,NULL,0,0,0,NULL,0,0,7)",
                )
                c.execSQL(
                    "INSERT INTO peers (nodeId, name, status, verified, updatedAt, openToChat, lastSeenAt, advertisedKnown) " +
                        "VALUES ('peer-1','Ann','',0,7,0,9,0)",
                )
            }
            helper.runMigrationsAndValidate(42, listOf(KnitMigrations.MIGRATION_41_42)).use { c ->
                c
                    .prepare(
                        "SELECT peerId, lastResetSentAt, lastUnreadableResetAt, rootIsPq, prevRootIsPq, initKpkid, initKct " +
                            "FROM ratchet_sessions ORDER BY peerId",
                    ).use { s ->
                        // The pqxdh contract §9, revision 3: before this every reset was a real one, so the floor carries over.
                        assertTrue(s.step())
                        assertEquals("peer-1", s.getText(0))
                        assertEquals(4242L, s.getLong(1))
                        assertEquals(4242L, s.getLong(2))
                        assertEquals("no root before this was post-quantum", 0L, s.getLong(3))
                        assertEquals(0L, s.getLong(4))
                        assertTrue(s.isNull(5))
                        assertTrue(s.isNull(6))
                        assertTrue(s.step())
                        assertEquals("peer-2", s.getText(0))
                        assertEquals(0L, s.getLong(2))
                        assertFalse(s.step())
                    }
                c.prepare("SELECT name, pqv FROM peers").use { s ->
                    assertTrue(s.step())
                    assertEquals("Ann", s.getText(0))
                    assertTrue("no profile before this carried a pqv", s.isNull(1))
                }
                for (table in listOf("peer_pq_pins", "peer_pq_keys")) {
                    c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                        assertTrue(s.step())
                        assertEquals("no build before this kept one", 0L, s.getLong(0))
                    }
                }
                // Rows of the writers' shape (ADR 2026-11.d97g); `PeerPqRepositoryTest` runs the writers' own SQL.
                c.execSQL("INSERT INTO peer_pq_pins (nodeId, idkHash, pinnedAt, versionFloor) VALUES ('peer-1', x'aa', 5, 9)")
                c.execSQL(
                    "INSERT INTO peer_pq_keys (nodeId, version, kemId, kemPub, signed, sig, storedAt) " +
                        "VALUES ('peer-1', 9, 1, x'bb', x'cc', x'dd', 6)",
                )
                c.prepare("SELECT k.version, p.pinnedAt FROM peer_pq_keys k JOIN peer_pq_pins p USING (nodeId)").use { s ->
                    assertTrue(s.step())
                    assertEquals(9L, s.getLong(0))
                    assertEquals(5L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 42 to 43 keeps every message unedited and adds the empty edit tables`() =
        runTest {
            helper.createDatabase(42).use { c ->
                c.execSQL(
                    INSERT_V21.replace(
                        ") ",
                        ", originNode, replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, " +
                            "translationFlagged, translationGuessed, sealedConfirmed, attachmentSticker) ",
                    ) +
                        "VALUES ('m1','peer-1','peer-1','see you at five',1,1,0,'[]',0,0,0,0,0,0,0,-1,0,0,0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(43, listOf(KnitMigrations.MIGRATION_42_43)).use { c ->
                val edited = "SELECT body, editSeq, editSentAt, editedAt, editId, editAcked, editSent FROM messages WHERE id = 'm1'"
                c.prepare(edited).use { s ->
                    assertTrue(s.step())
                    assertEquals("see you at five", s.getText(0))
                    // ADR 2026-12.awwd: nothing before this build was ever edited.
                    assertEquals(0L, s.getLong(1))
                    assertTrue(s.isNull(2))
                    assertTrue(s.isNull(3))
                    assertTrue(s.isNull(4))
                    assertEquals(0L, s.getLong(5))
                    // Unsent: only our own edit's row reads it, and it is written whenever we edit.
                    assertEquals(0L, s.getLong(6))
                    assertFalse(s.step())
                }
                for (table in listOf("pending_edits", "edit_seen")) {
                    c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                        assertTrue(s.step())
                        assertEquals("no build before this held one", 0L, s.getLong(0))
                    }
                }
                // The writers' shapes: an applied edit found again by its id, a held edit and a seen id.
                c.execSQL(
                    "UPDATE messages SET body = 'see you at six', editSeq = 1, editSentAt = 9, editedAt = 9, editId = 'e1' " +
                        "WHERE id = 'm1'",
                )
                c.prepare("SELECT id, body FROM messages WHERE editId = 'e1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("m1", s.getText(0))
                    assertEquals("see you at six", s.getText(1))
                }
                c.execSQL(
                    "INSERT INTO pending_edits (messageId, senderId, conversationId, editId, editSeq, editSentAt, editedAt, body, " +
                        "styles, mentions, bodyLang, authorReads, moderation, accepted, receivedAt) " +
                        "VALUES ('m2','peer-1','peer-1','e2',1,10,10,'later',NULL,'[]',NULL,NULL,0,1,11)",
                )
                c.execSQL("INSERT INTO edit_seen (editId, senderId, seenAt) VALUES ('e1','peer-1',9)")
                c.prepare("SELECT p.body, e.seenAt FROM pending_edits p, edit_seen e WHERE p.senderId = e.senderId").use { s ->
                    assertTrue(s.step())
                    assertEquals("later", s.getText(0))
                    assertEquals(9L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 43 to 44 adds empty sticker pack tables`() =
        runTest {
            helper.createDatabase(43).use { }
            helper.runMigrationsAndValidate(44, listOf(KnitMigrations.MIGRATION_43_44)).use { c ->
                for (table in listOf("sticker_packs", "sticker_pack_items")) {
                    c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                        assertTrue(s.step())
                        assertEquals("no build before this kept one", 0L, s.getLong(0))
                    }
                }
                // Rows of the repository's shape (ADR 2026-12.xhy9); `StickerPackRepositoryTest` runs its own SQL.
                c.execSQL(
                    "INSERT INTO sticker_packs (packKey, callerPackage, callerCertSha256, callerLabel, packId, version, title, " +
                        "publisher, addedAt, updatedAt) VALUES ('a/p', 'a', 'cc', 'A', 'p', 1, 'T', 'P', 5, 5)",
                )
                c.execSQL(
                    "INSERT INTO sticker_pack_items (packKey, stickerId, ord, label, mime, animated, bytes) " +
                        "VALUES ('a/p', 's', 0, 'L', 'image/webp', 0, x'52494646')",
                )
                c.prepare("SELECT bytes FROM sticker_pack_items WHERE packKey = 'a/p'").use { s ->
                    assertTrue(s.step())
                    assertEquals(4, s.getBlob(0).size)
                }
            }
        }

    @Test
    fun `migrate 44 to 45 keeps every message out of an album`() =
        runTest {
            helper.createDatabase(44).use { c ->
                c.execSQL(
                    INSERT_V21.replace(
                        ") ",
                        ", originNode, replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, " +
                            "translationFlagged, translationGuessed, sealedConfirmed, attachmentSticker, editSeq, editAcked, " +
                            "editSent) ",
                    ) +
                        "VALUES ('m1','peer-1','peer-1','',1,1,0,'[]',0,0,0,0,0,0,0,-1,0,0,0,0,0,0,0,0,0,0,0)",
                )
            }
            helper.runMigrationsAndValidate(45, listOf(KnitMigrations.MIGRATION_44_45)).use { c ->
                c.prepare("SELECT albumId, albumIndex, albumCount FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    // Nothing before this build was sent in an album (ADR 2026-12.tpnz).
                    assertTrue(s.isNull(0))
                    assertTrue(s.isNull(1))
                    assertTrue(s.isNull(2))
                }
                // The writer's shape: a picture's place, found again by its sender and album.
                c.execSQL("UPDATE messages SET albumId = -7, albumIndex = 2, albumCount = 4 WHERE id = 'm1'")
                c.prepare("SELECT albumIndex, albumCount FROM messages WHERE senderId = 'peer-1' AND albumId = -7").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                    assertEquals(4L, s.getLong(1))
                }
            }
        }

    @Test
    fun `migrate 45 to 46 adds an empty nickname table`() =
        runTest {
            helper.createDatabase(45).use { }
            helper.runMigrationsAndValidate(46, listOf(KnitMigrations.MIGRATION_45_46)).use { c ->
                c.prepare("SELECT COUNT(*) FROM peer_nicknames").use { s ->
                    assertTrue(s.step())
                    assertEquals("no build before this kept one", 0L, s.getLong(0))
                }
                // The writer's shape (ADR 2026-12.ak69): set, then set again in place.
                c.execSQL("INSERT INTO peer_nicknames (nodeId, nickname, setAt) VALUES ('peer-1', 'Mom', 5)")
                c.execSQL(
                    "INSERT INTO peer_nicknames (nodeId, nickname, setAt) VALUES ('peer-1', 'Mum', 6) " +
                        "ON CONFLICT(nodeId) DO UPDATE SET nickname = excluded.nickname, setAt = excluded.setAt",
                )
                c.prepare("SELECT nickname, setAt FROM peer_nicknames WHERE nodeId = 'peer-1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("Mum", s.getText(0))
                    assertEquals(6L, s.getLong(1))
                    assertFalse(s.step())
                }
            }
        }

    @Test
    fun `migrate 46 to 47 adds an empty local photo table`() =
        runTest {
            helper.createDatabase(46).use { }
            helper.runMigrationsAndValidate(47, listOf(KnitMigrations.MIGRATION_46_47)).use { c ->
                c.prepare("SELECT COUNT(*) FROM peer_local_photos").use { s ->
                    assertTrue(s.step())
                    assertEquals("no build before this kept one", 0L, s.getLong(0))
                }
                // The writer's shape (ADR 2026-12.zffz): set, then set again in place.
                c.execSQL("INSERT INTO peer_local_photos (nodeId, hash, bytes, setAt) VALUES ('peer-1', 'h1', x'ffd8', 5)")
                c.execSQL(
                    "INSERT INTO peer_local_photos (nodeId, hash, bytes, setAt) VALUES ('peer-1', 'h2', x'ffd9', 6) " +
                        "ON CONFLICT(nodeId) DO UPDATE SET hash = excluded.hash, bytes = excluded.bytes, setAt = excluded.setAt",
                )
                c.prepare("SELECT hash, length(bytes), setAt FROM peer_local_photos WHERE nodeId = 'peer-1'").use { s ->
                    assertTrue(s.step())
                    assertEquals("h2", s.getText(0))
                    assertEquals(2L, s.getLong(1))
                    assertEquals(6L, s.getLong(2))
                    assertFalse(s.step())
                }
            }
        }

    @Test
    fun `migrate 47 to 48 keeps every receive row under the any-key fingerprint and adds the empty session set`() =
        runTest {
            helper.createDatabase(47).use { c -> seedRatchetRows(c, v42 = true) }
            helper.runMigrationsAndValidate(48, listOf(KnitMigrations.MIGRATION_47_48)).use { c -> assertSessionSetArrival(c) }
        }

    /** An earlier released schema (v2.14.0-alpha.1 shipped v41) through every migration since, to v48. */
    @Test
    fun `migrate 41 to 48 keeps every receive row under the any-key fingerprint and adds the empty session set`() =
        runTest {
            helper.createDatabase(41).use { c -> seedRatchetRows(c, v42 = false) }
            helper
                .runMigrationsAndValidate(
                    48,
                    listOf(
                        KnitMigrations.MIGRATION_41_42,
                        KnitMigrations.MIGRATION_42_43,
                        KnitMigrations.MIGRATION_43_44,
                        KnitMigrations.MIGRATION_44_45,
                        KnitMigrations.MIGRATION_45_46,
                        KnitMigrations.MIGRATION_46_47,
                        KnitMigrations.MIGRATION_47_48,
                    ),
                ).use { c -> assertSessionSetArrival(c) }
        }

    /**
     * The session-set contract §6 (revision 81) and §4 (revision 80), folded into the same v48: every message's latest-copy
     * stamp is its `sentAt` (it had one copy, its own), and the deleted record arrives empty and takes rows of its writers'
     * shape, keyed by (sender, id).
     */
    @Test
    fun `migrate 47 to 48 takes each message's frame stamp from its sentAt and adds an empty deleted record`() =
        runTest {
            helper.createDatabase(47).use { c ->
                c.execSQL(
                    "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, mentions, " +
                        "replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned, attachmentAnimated, " +
                        "attachmentSticker, replyCheck, replyToFlagged, attachmentFetchApproved, videoPosterFlagged, " +
                        "translationFlagged, translationGuessed, sealedConfirmed, editSeq, editAcked, editSent) " +
                        "VALUES ('m1', 'alice', 'alice', 'hi', 1234, 0, 0, '[]', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)",
                )
            }
            helper.runMigrationsAndValidate(48, listOf(KnitMigrations.MIGRATION_47_48)).use { c ->
                c.prepare("SELECT sentAt, frameSentAt FROM messages WHERE id = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(1234L, s.getLong(0))
                    assertEquals("its one copy's stamp", 1234L, s.getLong(1))
                }
                c.prepare("SELECT COUNT(*) FROM deleted_dms").use { s ->
                    assertTrue(s.step())
                    assertEquals("no build before this kept one", 0L, s.getLong(0))
                }
                // Ids and the delete's time alone: nothing records when a deleted message was written.
                c.prepare("SELECT name FROM pragma_table_info('deleted_dms') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("peerId", "messageId", "deletedAt"), columns)
                }
                c.execSQL("INSERT INTO deleted_dms (peerId, messageId, deletedAt) VALUES ('alice', 'm1', 9)")
                // The same id from another sender is another entry: the key is (sender, id).
                c.execSQL("INSERT INTO deleted_dms (peerId, messageId, deletedAt) VALUES ('bob', 'm1', 9)")
                c.prepare("SELECT COUNT(*) FROM deleted_dms WHERE messageId = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                }
            }
        }

    /**
     * The session-set contract §6 (revisions 86 to 91), folded into the same v48: the quota hold's ledger, a tag and a stamp
     * with no peer, and its waits, in queue order by their sequence, both arriving empty.
     */
    @Test
    fun `migrate 47 to 48 adds the quota hold's empty tables`() =
        runTest {
            helper.createDatabase(47).close()
            helper.runMigrationsAndValidate(48, listOf(KnitMigrations.MIGRATION_47_48)).use { c ->
                // The quota hold's ledger (revisions 86 and 87): created empty, a tag and a stamp, no peer.
                c.prepare("SELECT name FROM pragma_table_info('resent_copies') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("tag", "stampedAt"), columns)
                }
                c.prepare("SELECT COUNT(*) FROM resent_copies").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                // The hold's waits (revision 91): created empty, in queue order by their sequence.
                c.prepare("SELECT name FROM pragma_table_info('resend_waits') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("seq", "peerId", "kind", "ids", "heldAt"), columns)
                }
                c.execSQL("INSERT INTO resend_waits (peerId, kind, ids, heldAt) VALUES ('alice', 0, 'm1,m2', 9)")
                c.execSQL("INSERT INTO resend_waits (peerId, kind, ids, heldAt) VALUES ('bob', 1, 'm3', 9)")
                c.prepare("SELECT peerId FROM resend_waits ORDER BY seq").use { s ->
                    val order = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("alice", "bob"), order)
                }
                // Its pending second passes (revision 95), empty on arrival.
                c.prepare("SELECT name FROM pragma_table_info('resend_passes') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("seq", "peerId", "dueAt", "ids", "unsealed"), columns)
                }
                c.prepare("SELECT COUNT(*) FROM resend_passes").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
            }
        }

    /**
     * The session-set contract §11 (revisions 112 to 120), folded into the same v48: the spool plane's copy count per relay
     * and its refund floor per peer, both arriving empty.
     */
    @Test
    fun `migrate 47 to 48 adds the copy count's empty tables`() =
        runTest {
            helper.createDatabase(47).close()
            helper.runMigrationsAndValidate(48, listOf(KnitMigrations.MIGRATION_47_48)).use { c ->
                c.prepare("SELECT name FROM pragma_table_info('spool_copies') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("spoolKey", "countKey", "peerId", "places", "taken", "pushes", "bonus", "expiresAt"), columns)
                }
                c.prepare("SELECT name FROM pragma_table_info('spool_copy_refunds') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("peerId", "refundedAt", "owedTag"), columns)
                }
                c.prepare("SELECT name FROM pragma_table_info('spool_roster_key') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("id", "key"), columns)
                }
                listOf("spool_copies", "spool_copy_refunds", "spool_roster_key").forEach { table ->
                    c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                        assertTrue(s.step())
                        assertEquals(0L, s.getLong(0))
                    }
                }
            }
        }

    /**
     * The session-set contract §4 (revision 180), folded into the same v48: `blocked_frames`, arriving empty, keyed by
     * sender and id together.
     */
    @Test
    fun `migrate 47 to 48 adds an empty blocked_frames`() =
        runTest {
            helper.createDatabase(47).close()
            helper.runMigrationsAndValidate(48, listOf(KnitMigrations.MIGRATION_47_48)).use { c ->
                c.prepare("SELECT name FROM pragma_table_info('blocked_frames') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("peerId", "frameId", "bucket", "kind", "seq"), columns)
                }
                c.prepare("SELECT COUNT(*) FROM blocked_frames").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                c.execSQL("INSERT INTO blocked_frames (peerId, frameId, bucket, kind, seq) VALUES ('alice', 'f1', 'alice', 0, 1)")
                // Another sender under the same id is its own entry.
                c.execSQL("INSERT INTO blocked_frames (peerId, frameId, bucket, kind, seq) VALUES ('bob', 'f1', 'bob', 0, 2)")
                c.prepare("SELECT COUNT(*) FROM blocked_frames WHERE frameId = 'f1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                }
            }
        }

    /**
     * The session-set contract §8 (revision 177), folded into the same v48: the held DM ✓✓, arriving empty, keyed by author
     * and id together, each with its two marks and the time it was held.
     */
    @Test
    fun `migrate 47 to 48 adds an empty held receipts table`() =
        runTest {
            helper.createDatabase(47).close()
            helper.runMigrationsAndValidate(48, listOf(KnitMigrations.MIGRATION_47_48)).use { c ->
                c.prepare("SELECT name FROM pragma_table_info('held_receipts') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(listOf("peerId", "messageId", "firstDelivery", "onFault", "heldAt"), columns)
                }
                c.prepare("SELECT COUNT(*) FROM held_receipts").use { s ->
                    assertTrue(s.step())
                    assertEquals(0L, s.getLong(0))
                }
                c.execSQL(
                    "INSERT INTO held_receipts (peerId, messageId, firstDelivery, onFault, heldAt) VALUES ('alice', 'm1', 1, 0, 1)",
                )
                // Another author under the same id is its own entry.
                c.execSQL(
                    "INSERT INTO held_receipts (peerId, messageId, firstDelivery, onFault, heldAt) VALUES ('bob', 'm1', 0, 1, 2)",
                )
                c.prepare("SELECT COUNT(*) FROM held_receipts WHERE messageId = 'm1'").use { s ->
                    assertTrue(s.step())
                    assertEquals(2L, s.getLong(0))
                }
            }
        }

    /**
     * #434 (ADR 2026-10.dmgw's 2026-12-29 amendment): our re-seals held for the link, one row per (peer, DM), arriving
     * empty; a second write of the same (peer, DM) replaces the first, and the two nullable columns take null.
     */
    @Test
    fun `migrate 48 to 49 adds the empty held re-seals`() =
        runTest {
            helper.createDatabase(48).close()
            helper.runMigrationsAndValidate(49, listOf(KnitMigrations.MIGRATION_48_49)).use { c ->
                c.prepare("SELECT name FROM pragma_table_info('held_reseals') ORDER BY cid").use { s ->
                    val columns = buildList { while (s.step()) add(s.getText(0)) }
                    assertEquals(
                        listOf(
                            "peerId",
                            "messageId",
                            "rootTag",
                            "envelopeSentAt",
                            "sealSeq",
                            "heldAt",
                            "lastSentAt",
                            "attempts",
                            "sig",
                            "signed",
                        ),
                        columns,
                    )
                }
                c.prepare("SELECT COUNT(*) FROM held_reseals").use { s ->
                    assertTrue(s.step())
                    assertEquals("nothing was held before it", 0L, s.getLong(0))
                }
                c.execSQL(
                    "INSERT INTO held_reseals (peerId, messageId, rootTag, envelopeSentAt, sealSeq, heldAt, lastSentAt, attempts, " +
                        "sig, signed) VALUES ('bob', 'm1', NULL, 5, 1, 6, NULL, 0, x'01', x'02')",
                )
                c.execSQL(
                    "INSERT OR REPLACE INTO held_reseals (peerId, messageId, rootTag, envelopeSentAt, sealSeq, heldAt, lastSentAt, " +
                        "attempts, sig, signed) VALUES ('bob', 'm1', 77, 9, 2, 9, NULL, 0, x'03', x'04')",
                )
                c.prepare("SELECT COUNT(*), MAX(sealSeq), MAX(rootTag) FROM held_reseals WHERE peerId = 'bob'").use { s ->
                    assertTrue(s.step())
                    assertEquals("one row per (peer, DM)", 1L, s.getLong(0))
                    assertEquals(2L, s.getLong(1))
                    assertEquals(77L, s.getLong(2))
                }
            }
        }

    /** A classical session ([v42]: with the post-quantum columns), its local epoch, a receive chain and a skipped key. */
    private fun seedRatchetRows(
        c: SQLiteConnection,
        v42: Boolean,
    ) {
        val pqColumns = if (v42) ", rootIsPq, prevRootIsPq, lastUnreadableResetAt" else ""
        val pqValues = if (v42) ",0,0,4242" else ""
        c.execSQL(
            "INSERT INTO ratchet_sessions (peerId, confirmed, weAreInitiator, root, prevRoot, prevRootWeAreInitiator, " +
                "prevRootExpiresAt, establishedAt, initEphPub, initPkid, peerInitEphPub, peerBasePub, peerBaseEpoch, " +
                "sendEpoch, sendEpochPub, sendChainKey, sendCount, sendEpochStartedAt, sendEpochBaseEpoch, sendEpochExport, " +
                "highestPeAcked, lastResetSentAt, updatedAt$pqColumns) " +
                "VALUES ('peer-1',1,0,x'01',NULL,0,0,100,NULL,1,x'03',x'06',2,2,NULL,NULL,0,0,0,NULL,0,4242,7$pqValues)",
        )
        c.execSQL("INSERT INTO ratchet_local_epochs (peerId, epoch, priv, pub, createdAt) VALUES ('peer-1', 2, x'0a', x'0b', 50)")
        c.execSQL(
            "INSERT INTO ratchet_recv_epochs (peerId, epoch, rootTag, chainKey, next, lastUsedAt) VALUES ('peer-1', 2, 77, x'0c', 5, 60)",
        )
        c.execSQL(
            "INSERT INTO ratchet_skipped_keys (peerId, epoch, idx, rootTag, msgKey, createdAt) VALUES ('peer-1', 2, 3, 77, x'0d', 61)",
        )
    }

    private fun assertSessionSetArrival(c: SQLiteConnection) {
        // The classical row and its epochs are untouched: a peer enters the set at runtime (contract §10), never here.
        c.prepare("SELECT peerId, sendEpoch, lastResetSentAt FROM ratchet_sessions").use { s ->
            assertTrue(s.step())
            assertEquals("peer-1", s.getText(0))
            assertEquals(2L, s.getLong(1))
            assertEquals(4242L, s.getLong(2))
            assertFalse(s.step())
        }
        c.prepare("SELECT createdAt FROM ratchet_local_epochs WHERE peerId = 'peer-1' AND epoch = 2").use { s ->
            assertTrue(s.step())
            assertEquals(50L, s.getLong(0))
        }
        // §4, revisions 4 and 34: every row survives the rebuild with the empty "any key" sentinel in its key.
        c.prepare("SELECT next, chainKey, lastUsedAt, ekFingerprint FROM ratchet_recv_epochs WHERE peerId = 'peer-1'").use { s ->
            assertTrue(s.step())
            assertEquals(5L, s.getLong(0))
            assertArrayEquals(byteArrayOf(0x0c), s.getBlob(1))
            assertEquals(60L, s.getLong(2))
            assertArrayEquals(ByteArray(0), s.getBlob(3))
            assertFalse(s.step())
        }
        c.prepare("SELECT msgKey, createdAt, ekFingerprint FROM ratchet_skipped_keys WHERE peerId = 'peer-1' AND idx = 3").use { s ->
            assertTrue(s.step())
            assertArrayEquals(byteArrayOf(0x0d), s.getBlob(0))
            assertEquals(61L, s.getLong(1))
            assertArrayEquals(ByteArray(0), s.getBlob(2))
        }
        // Another era's row for the same (epoch, rootTag) now sits beside it instead of conflicting.
        c.execSQL(
            "INSERT INTO ratchet_recv_epochs (peerId, epoch, rootTag, chainKey, next, lastUsedAt, ekFingerprint) " +
                "VALUES ('peer-1', 2, 77, x'0e', 0, 62, x'22')",
        )
        c.prepare("SELECT COUNT(*) FROM ratchet_recv_epochs WHERE peerId = 'peer-1' AND epoch = 2 AND rootTag = 77").use { s ->
            assertTrue(s.step())
            assertEquals(2L, s.getLong(0))
        }
        for (table in listOf("ratchet_set_peers", "ratchet_set_sessions", "ratchet_set_dropped", "ratchet_set_local_epochs")) {
            c.prepare("SELECT COUNT(*) FROM $table").use { s ->
                assertTrue(s.step())
                assertEquals("no build before this kept one", 0L, s.getLong(0))
            }
        }
        // Revision 68 §4: a peer row written without the owed sealed-again ✓✓ ids owes none.
        c.execSQL(
            "INSERT INTO ratchet_set_peers (peerId, enteredAt, stateLost, resealDeferred, undecryptable, lockRefusals, " +
                "lockRefusedIds, lockResealedIds, updatedAt, resealGeneration) VALUES ('peer-1', 1, 0, 0, '[]', '[]', '[]', '[]', 1, 0)",
        )
        c.prepare("SELECT reAnswersOwed FROM ratchet_set_peers WHERE peerId = 'peer-1'").use { s ->
            assertTrue(s.step())
            assertEquals("[]", s.getText(0))
        }
        assertStampMarkColumns(c)
        // A local epoch of the writer's shape; `SessionSetRepositoryTest` runs the writer's own SQL.
        c.execSQL(
            "INSERT INTO ratchet_set_local_epochs (peerId, sessionId, epoch, priv, pub, createdAt, mintSeq, supersededAt) " +
                "VALUES ('peer-1', x'00112233445566778899aabbccddeeff', 1, x'0a', x'0b', 70, 1, NULL)",
        )
        c.prepare("SELECT mintSeq, supersededAt FROM ratchet_set_local_epochs").use { s ->
            assertTrue(s.step())
            assertEquals(1L, s.getLong(0))
            assertTrue(s.isNull(1))
        }
    }

    /**
     * Revision 147 §8 on [c], holding set peer `peer-1`: a row written without the stamp source's mark has none (the first
     * seal's draw is the clock), and the mark's two columns take what is written.
     */
    private fun assertStampMarkColumns(c: SQLiteConnection) {
        c.prepare("SELECT stampLast, stampLastClock FROM ratchet_set_peers WHERE peerId = 'peer-1'").use { s ->
            assertTrue(s.step())
            assertTrue(s.isNull(0))
            assertTrue(s.isNull(1))
        }
        c.execSQL("UPDATE ratchet_set_peers SET stampLast = 81, stampLastClock = 80 WHERE peerId = 'peer-1'")
        c.prepare("SELECT stampLast, stampLastClock FROM ratchet_set_peers WHERE peerId = 'peer-1'").use { s ->
            assertTrue(s.step())
            assertEquals(81L, s.getLong(0))
            assertEquals(80L, s.getLong(1))
        }
    }

    private companion object {
        /**
         * KnitDatabase `@Database(version = …)` — bump alongside the DB (its retention is CLASS, so the version
         * can't be read reflectively). A missing schemas/<db>/<version>.json fails the smoke test.
         */
        const val CURRENT_VERSION = 49

        /** The v16 column list with an attachment — MIGRATION_16_17's test seeds rows through it. */
        const val INSERT_V16 =
            "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                "mentions, replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned, " +
                "attachmentHash, attachmentMime) "

        /** The v21 column list without an attachment — MIGRATION_21_22's test seeds rows through it. */
        const val INSERT_V21 =
            "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                "mentions, replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned, attachmentAnimated) "

        /** The v11 column list, as MIGRATION_10_11's test seeds it. */
        const val INSERT_V11 =
            "INSERT INTO messages (id, senderId, conversationId, body, sentAt, received, receivedVia, " +
                "mentions, replyToHasAttachment, moderation, pendingKey, kind, originViaMqtt, originSigned) "
    }
}
