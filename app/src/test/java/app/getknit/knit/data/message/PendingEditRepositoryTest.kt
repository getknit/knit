package app.getknit.knit.data.message

import app.getknit.knit.data.RoomDbTest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PendingEditRepository] and [EditSeenRepository] over the real Room SQL (ADR 2026-12.awwd): a held edit keeps the
 * winner of [EditRules.wins], folds only into its own author's original in its own thread, and a flood of strangers'
 * edits gives way before a contact's.
 */
class PendingEditRepositoryTest : RoomDbTest() {
    private val pending by lazy { PendingEditRepository(db) }
    private val seen by lazy { EditSeenRepository(db) }

    private fun held(
        messageId: String = "m1",
        senderId: String = "peer",
        conversationId: String = "peer",
        editId: String = "e1",
        editSeq: Int = 1,
        editSentAt: Long = 100,
        accepted: Boolean = true,
        receivedAt: Long = 1_000,
        body: String = "six",
    ) = PendingEditEntity(
        messageId = messageId,
        senderId = senderId,
        conversationId = conversationId,
        editId = editId,
        editSeq = editSeq,
        editSentAt = editSentAt,
        editedAt = editSentAt,
        body = body,
        styles = null,
        mentions = "[]",
        bodyLang = null,
        authorReads = null,
        moderation = MessageEntity.MODERATION_NONE,
        accepted = accepted,
        receivedAt = receivedAt,
    )

    @Test
    fun aLaterEditReplacesTheHeldOneAndAnEarlierOneLeavesItStanding() =
        runTest {
            assertTrue(pending.hold(held(editSeq = 2, editId = "e2", body = "seven")).kept)
            assertFalse("the first edit lands after the second", pending.hold(held(editSeq = 1, editId = "e1", body = "six")).kept)
            assertEquals("seven", pending.fold("m1", "peer", "peer")?.body)
        }

    @Test
    fun aFoldTakesOnlyTheOriginalsAuthorInItsThreadAndEmptiesTheMessagesEntries() =
        runTest {
            pending.hold(held(senderId = "mallory", conversationId = "mallory", editId = "f1", body = "forged"))
            pending.hold(held(senderId = "peer", conversationId = "g-other", editId = "e1", body = "wrong thread"))
            assertNull("the author's entry was sealed in another thread", pending.fold("m1", "peer", "peer"))
            assertNull("nothing for the message is left to fold later", db.pendingEditDao().find("m1", "mallory"))

            pending.hold(held(editId = "e2", body = "six"))
            assertEquals("six", pending.fold("m1", "peer", "peer")?.body)
            assertNull(pending.fold("m1", "peer", "peer"))
        }

    @Test
    fun oneSendersEntriesStopAtTheirCapOldestFirst() =
        runTest {
            repeat(PendingEditRepository.PER_SENDER_CAP + 1) { i ->
                pending.hold(held(messageId = "m$i", editId = "e$i", receivedAt = 1_000L + i))
            }
            assertEquals(PendingEditRepository.PER_SENDER_CAP, db.pendingEditDao().countFrom("peer"))
            assertNull("the oldest went", db.pendingEditDao().find("m0", "peer"))
            assertNotNull(db.pendingEditDao().find("m${PendingEditRepository.PER_SENDER_CAP}", "peer"))
        }

    @Test
    fun theGlobalCapEvictsStrangersBeforeAContactsHeldEdit() =
        runTest {
            // A contact's edit, the oldest of all, then a flood of strangers' edits past the global cap.
            pending.hold(held(messageId = "contact-m", senderId = "contact", conversationId = "contact", receivedAt = 1))
            var evicted = 0
            for (i in 0 until PendingEditRepository.GLOBAL_CAP) {
                val stranger = "stranger-${i / PendingEditRepository.PER_SENDER_CAP}"
                evicted +=
                    pending
                        .hold(
                            held(
                                messageId = "s$i",
                                senderId = stranger,
                                conversationId = stranger,
                                editId = "s$i",
                                accepted = false,
                                receivedAt = 2L + i,
                            ),
                        ).evicted
            }
            assertEquals(PendingEditRepository.GLOBAL_CAP, db.pendingEditDao().count())
            assertEquals("one stranger's entry made room", 1, evicted)
            assertNotNull("the contact's edit still folds", pending.fold("contact-m", "contact", "contact"))
        }

    @Test
    fun theSweepKeepsTheRetentionEdgeAndDropsOneMillisecondOlder() =
        runTest {
            val now = 10 * EditSeenRepository.RETENTION_MS
            pending.hold(held(messageId = "edge", receivedAt = now - EditSeenRepository.RETENTION_MS))
            pending.hold(held(messageId = "older", receivedAt = now - EditSeenRepository.RETENTION_MS - 1))
            assertEquals(1, pending.sweep(now))
            assertNotNull(db.pendingEditDao().find("edge", "peer"))

            seen.record("edge", "peer", now - EditSeenRepository.RETENTION_MS)
            seen.record("older", "peer", now - EditSeenRepository.RETENTION_MS - 1)
            assertEquals(1, seen.sweep(now))
            assertTrue(seen.seen("edge", "peer"))
        }

    @Test
    fun aSeenEditIdIsItsAuthorsAlone() =
        runTest {
            assertTrue(seen.record("e1", "peer", 5))
            assertFalse("recorded once", seen.record("e1", "peer", 6))
            assertTrue(seen.seen("e1", "peer"))
            assertFalse("the same id from anyone else is not seen", seen.seen("e1", "mallory"))
        }
}
