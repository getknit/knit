package app.getknit.knit.data

import androidx.room3.withWriteTransaction
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.MessageEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The deleted record (`deleted_dms`, the session-set contract §4, revisions 68, 80, 82 and 85) over the real SQL: what adds to it,
 * what doesn't, how it matches, how far it reaches and what drops it.
 */
class DeletedDmRecordTest : RoomDbTest() {
    private var now = 1_000L

    private fun repo() =
        MessageRepository(
            db.messageDao(),
            maxPerPendingThread = 1,
            pendingThreadMaxAgeMs = 1_000L,
            writeTransaction = { block -> db.withWriteTransaction { block() } },
            clock = { now },
            recordsDeletesOf = { it in setPeers },
        )

    /** The peers the session set holds (revisions 82 and 85): only their threads' deletes are recorded. */
    private val setPeers = setOf(PEER, OTHER)

    /** [sender]'s DM to us in our one-to-one thread with them. */
    private suspend fun dmFrom(
        sender: String,
        id: String,
        sentAt: Long = 1L,
    ) = db.messageDao().upsert(
        MessageEntity(id = id, senderId = sender, recipientId = ME, conversationId = sender, body = "", sentAt = sentAt),
    )

    @Test
    fun aUsersDeleteOfOneDmAddsItBySenderAndId() =
        runTest {
            val repo = repo()
            dmFrom(PEER, "m1")
            repo.delete("m1")
            assertTrue(repo.isDeleted(PEER, "m1"))
            assertFalse("another sender under the same id gets nothing from it", repo.isDeleted(OTHER, "m1"))
        }

    @Test
    fun onlyAPeersDmToUsInItsThreadIsKept() =
        runTest {
            val repo = repo()
            // Our own DM to the peer, and a room post: neither can come back as the peer's re-sent copy.
            db.messageDao().upsert(
                MessageEntity(id = "ours", senderId = ME, recipientId = PEER, conversationId = PEER, body = "", sentAt = 1L),
            )
            db.messageDao().upsert(
                MessageEntity(id = "room", senderId = PEER, conversationId = Conversations.NEARBY, body = "", sentAt = 1L),
            )
            repo.delete("ours")
            repo.delete("room")
            assertFalse(repo.isDeleted(ME, "ours"))
            assertFalse(repo.isDeleted(PEER, "room"))
        }

    @Test
    fun aWholeConversationDeleteAddsEachOfThePeersDms() =
        runTest {
            val repo = repo()
            dmFrom(PEER, "a")
            dmFrom(PEER, "b", sentAt = 2L)
            db.messageDao().upsert(
                MessageEntity(id = "ours", senderId = ME, recipientId = PEER, conversationId = PEER, body = "", sentAt = 3L),
            )
            repo.deleteByConversation(PEER)
            assertTrue(repo.isDeleted(PEER, "a") && repo.isDeleted(PEER, "b"))
            assertFalse(repo.isDeleted(ME, "ours"))
        }

    @Test
    fun retentionsTrimsAddNothing() =
        runTest {
            val repo = repo()
            dmFrom(PEER, "old", sentAt = 9_500L)
            dmFrom(PEER, "new", sentAt = 9_600L)
            dmFrom(OTHER, "stale", sentAt = 1L)
            // A request thread over its cap of 1 loses its oldest, and one idle past its age goes whole.
            repo.sweepRetention(now = 10_000L, protected = emptySet())
            assertTrue("the cap trimmed the oldest", db.messageDao().conversationOf("old") == null)
            assertTrue("and kept the newest", db.messageDao().conversationOf("new") == PEER)
            assertTrue("the idle thread went whole", db.messageDao().conversationOf("stale") == null)
            assertFalse(repo.isDeleted(PEER, "old"))
            assertFalse(repo.isDeleted(OTHER, "stale"))
        }

    /**
     * Revisions 82 and 85: a delete in the thread of a peer outside the set, a classical peer's or a declined stranger's,
     * records nothing (§13's known edge: such a DM can file once more after its sender enters the set).
     */
    @Test
    fun aDeleteInAStrangersThreadRecordsNothing() =
        runTest {
            val repo = repo()
            dmFrom(STRANGER, "s1")
            dmFrom(STRANGER, "s2")
            repo.delete("s1")
            repo.deleteByConversation(STRANGER)
            assertFalse(repo.isDeleted(STRANGER, "s1"))
            assertFalse(repo.isDeleted(STRANGER, "s2"))
        }

    /** At least 1,000 per peer, the oldest deleted forgotten first; another peer's record is its own. */
    @Test
    fun theRecordKeepsTheNewestThousandPerPeerForgettingTheOldestFirst() =
        runTest {
            val repo = repo()
            dmFrom(OTHER, "theirs")
            repo.delete("theirs")
            repeat(MessageRepository.DELETED_KEPT_PER_PEER + 1) { i ->
                now = 1_000L + i
                dmFrom(PEER, "m$i", sentAt = i.toLong())
                repo.delete("m$i")
            }
            assertFalse("the oldest deleted went first", repo.isDeleted(PEER, "m0"))
            assertTrue(repo.isDeleted(PEER, "m1"))
            assertTrue(repo.isDeleted(PEER, "m${MessageRepository.DELETED_KEPT_PER_PEER}"))
            assertTrue("another peer's record is untouched", repo.isDeleted(OTHER, "theirs"))
        }

    /** Removing the contact drops the peer's record (`ContactRemover`'s two calls); another peer's stays. */
    @Test
    fun removingTheContactDropsThePeersRecord() =
        runTest {
            val repo = repo()
            dmFrom(PEER, "kept-before")
            dmFrom(OTHER, "theirs")
            repo.delete("kept-before")
            repo.delete("theirs")
            dmFrom(PEER, "in-thread")
            repo.deleteByConversation(PEER, remember = false)
            assertFalse("the removal's own delete added nothing", repo.isDeleted(PEER, "in-thread"))
            repo.forgetDeletedFrom(PEER)
            assertFalse(repo.isDeleted(PEER, "kept-before"))
            assertFalse("the removal's own delete added nothing", repo.isDeleted(PEER, "in-thread"))
            assertTrue(repo.isDeleted(OTHER, "theirs"))
        }

    private companion object {
        const val ME = "me"
        const val PEER = "peer"
        const val OTHER = "other"
        const val STRANGER = "stranger"
    }
}
