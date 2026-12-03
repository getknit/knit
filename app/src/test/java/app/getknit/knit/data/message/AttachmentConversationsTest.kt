package app.getknit.knit.data.message

import app.getknit.knit.data.RoomDbTest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MessageDao.conversationsOfAttachment] against the real SQL: a picture forwarded under its sealed identity (ADR
 * 2026-10.mptm) — sent to a group first, then into a DM — is named by both conversations, and a contact's direct link
 * reads them all (ADR 2026-10.a5yj), never the first row alone.
 */
class AttachmentConversationsTest : RoomDbTest() {
    private val dao get() = db.messageDao()

    private fun row(
        id: String,
        conversationId: String,
        hash: String,
        sentAt: Long = 1L,
        senderId: String = "me",
        arrivedAt: Long? = null,
    ) = MessageEntity(
        id = id,
        senderId = senderId,
        conversationId = conversationId,
        body = "",
        sentAt = sentAt,
        attachmentHash = hash,
        arrivedAt = arrivedAt,
    )

    @Test
    fun `every conversation a forwarded picture is in is named, once each`() =
        runTest {
            dao.upsert(row("g1", "group-1", "H1", sentAt = 1L))
            dao.upsert(row("d1", "peer", "H1", sentAt = 2L))
            dao.upsert(row("d2", "peer", "H1", sentAt = 3L))
            dao.upsert(row("x", "other", "H2"))

            val named = dao.conversationsOfAttachment("H1")
            assertEquals(setOf("group-1", "peer"), named.toSet())
            assertEquals("once each", 2, named.size)
            assertTrue(dao.conversationsOfAttachment("H3").isEmpty())
        }

    /**
     * [MessageDao.attachmentNamedAt]: per conversation, when its newest message naming the picture reached us on our own
     * clock — ours by its send, anyone else's by its arrival, never the author's stamp — and null where no row says.
     */
    @Test
    fun `each conversation naming a picture says when its newest row reached us, on our clock`() =
        runTest {
            dao.upsert(row("d1", "peer", "H1", sentAt = 10L))
            dao.upsert(row("d2", "peer", "H1", sentAt = 30L))
            // Their stamp is far ahead of ours: the arrival is what counts.
            dao.upsert(row("g1", "group-1", "H1", sentAt = 900L, senderId = "carol", arrivedAt = 20L))
            dao.upsert(row("g2", "group-1", "H1", sentAt = 5L, senderId = "dave", arrivedAt = 25L))
            // A row older than the arrival stamp says nothing.
            dao.upsert(row("g3", "group-2", "H1", sentAt = 50L, senderId = "carol"))
            dao.upsert(row("x", "peer", "H2", sentAt = 99L))

            val named = dao.attachmentNamedAt("H1", "me").associate { it.conversationId to it.at }
            assertEquals(mapOf("peer" to 30L, "group-1" to 25L, "group-2" to null), named)
            assertTrue(dao.attachmentNamedAt("H3", "me").isEmpty())
        }
}
