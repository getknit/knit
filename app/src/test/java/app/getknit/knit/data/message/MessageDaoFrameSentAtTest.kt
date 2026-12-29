package app.getknit.knit.data.message

import app.getknit.knit.data.RoomDbTest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The real [MessageDao] SQL behind a row's latest-copy stamp, `frameSentAt` (the session-set contract §6, revision 81). */
class MessageDaoFrameSentAtTest : RoomDbTest() {
    private val dao get() = db.messageDao()

    private fun dm(
        id: String,
        sentAt: Long,
        attachmentHash: String? = null,
    ) = MessageEntity(
        id = id,
        senderId = "peer",
        recipientId = "me",
        conversationId = "peer",
        body = "",
        sentAt = sentAt,
        attachmentHash = attachmentHash,
    )

    /** Revision 81: a row whose latest copy is later than its written time comes back with the latest copy's stamp. */
    @Test
    fun `attachmentFetchRows carry the latest copy's stamp when it is later than the written time`() =
        runTest {
            dao.upsert(dm("f1", sentAt = 3L, attachmentHash = "H5"))
            assertEquals(1, dao.raiseFrameSentAt("f1", "peer", 90L))
            assertEquals(listOf(90L), dao.attachmentFetchRows(me = "me", commonsGlob = COMMONS_GLOB).map { it.frameSentAt })
            assertEquals(listOf(90L), dao.attachmentFetchRowsFor("H5", me = "me", commonsGlob = COMMONS_GLOB).map { it.frameSentAt })
        }

    /** Revision 81: the latest copy's stamp only rises, and only on the sender's own row. */
    @Test
    fun `raiseFrameSentAt raises a later stamp and leaves an earlier one or another sender's row alone`() =
        runTest {
            dao.upsert(dm("r1", sentAt = 10L))
            assertEquals("a later copy", 1, dao.raiseFrameSentAt("r1", "peer", 20L))
            assertEquals("an earlier copy", 0, dao.raiseFrameSentAt("r1", "peer", 15L))
            assertEquals("another sender under the id", 0, dao.raiseFrameSentAt("r1", "mallory", 30L))
            assertEquals(20L, dao.findById("r1")?.frameSentAt)
        }

    private companion object {
        const val COMMONS_GLOB = Conversations.COMMONS_PREFIX + "*"
    }
}
