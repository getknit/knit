package app.getknit.knit.data

import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.mesh.ResendQuota
import app.getknit.knit.mesh.protocol.Protocol
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `resent_copies` (the session-set contract §6, revisions 86 and 87) over the real SQL: a copy counts while its stamp is
 * within custody's DM TTL plus the skew before now and the skew after it, outlives its message row, and is pruned past it.
 */
class ResentCopiesTest : RoomDbTest() {
    private fun repo() = MessageRepository(db.messageDao())

    private val tag = ResendQuota.tag(ME, "m1")

    @Test
    fun aCopyStaysCountedAfterItsDmIsDeleted() =
        runTest {
            val repo = repo()
            db.messageDao().upsert(
                MessageEntity(id = "m1", senderId = ME, recipientId = PEER, conversationId = PEER, body = "", sentAt = T0),
            )
            repo.recordResentCopy(tag, T0)
            repo.delete("m1")
            repo.deleteByConversation(PEER, remember = false)
            assertEquals(setOf(tag), repo.liveResentCopies(T0))
        }

    @Test
    fun aCopyAgesOutAtTheTtlPlusTheSkewAndIsPruned() =
        runTest {
            val repo = repo()
            repo.recordResentCopy(tag, T0)
            assertEquals(setOf(tag), repo.liveResentCopies(T0 + WINDOW))
            assertTrue(repo.liveResentCopies(T0 + WINDOW + 1).isEmpty())
            assertTrue("pruned on the read", db.messageDao().resentCopiesIn(Long.MIN_VALUE, Long.MAX_VALUE).isEmpty())
        }

    @Test
    fun aCopyStampedMoreThanTheSkewAheadIsNotLive() =
        runTest {
            val repo = repo()
            repo.recordResentCopy(tag, T0 + Protocol.MAX_FUTURE_SKEW_MS + 1)
            assertTrue(repo.liveResentCopies(T0).isEmpty())
            assertEquals(setOf(tag), repo.liveResentCopies(T0 + 1))
        }

    @Test
    fun aLaterCopyRaisesTheStampAndAnEarlierOneDoesNot() =
        runTest {
            val repo = repo()
            repo.recordResentCopy(tag, T0)
            repo.recordResentCopy(tag, T0 + 10)
            repo.recordResentCopy(tag, T0 + 5)
            assertTrue(repo.liveResentCopies(T0 + 10 + WINDOW).isNotEmpty())
            assertTrue(repo.liveResentCopies(T0 + 11 + WINDOW).isEmpty())
        }

    @Test
    fun theSweepPrunesWhatAgedOut() =
        runTest {
            val repo = repo()
            repo.recordResentCopy(tag, T0)
            repo.recordResentCopy(ResendQuota.tag(ME, "m2"), T0 + WINDOW)
            repo.pruneResentCopies(T0 + WINDOW + 1)
            assertEquals(1, db.messageDao().resentCopiesIn(Long.MIN_VALUE, Long.MAX_VALUE).size)
        }

    private companion object {
        const val ME = "me"
        const val PEER = "peer"
        const val T0 = 1_800_000_000_000L
        const val WINDOW = ForwardRepository.DEFAULT_TTL_MS + Protocol.MAX_FUTURE_SKEW_MS
    }
}
