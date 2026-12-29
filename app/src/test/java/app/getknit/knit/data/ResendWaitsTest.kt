package app.getknit.knit.data

import androidx.room3.withWriteTransaction
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.mesh.ResendQuota
import app.getknit.knit.mesh.ResendQuota.WaitKind.BATCH
import app.getknit.knit.mesh.ResendQuota.WaitKind.RETRY
import app.getknit.knit.mesh.ResendQuotaStore
import app.getknit.knit.mesh.crypto.ratchet.SessionTransactor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The quota hold's waits over the real SQL (the session-set contract §6, revisions 91 and 92): a user's delete edits them
 * through the hold, so its queue and `resend_waits` never part.
 */
class ResendWaitsTest : RoomDbTest() {
    private suspend fun dmTo(id: String) =
        db.messageDao().upsert(MessageEntity(id = id, senderId = ME, recipientId = PEER, conversationId = PEER, body = "", sentAt = T0))

    private fun wired(): Pair<MessageRepository, ResendQuota> {
        val repo = MessageRepository(db.messageDao())
        val quota = ResendQuota(ResendQuotaStore(repo) { ME })
        repo.resendWaitsDropped = { peer, ids -> if (ids == null) quota.drop(peer) else quota.forgetIds(peer, ids) }
        return repo to quota
    }

    @Test
    fun aDeletedIdLeavesTheWaitAndALaterHoldNeverWritesItBack() =
        runTest {
            val (repo, quota) = wired()
            dmTo("m1")
            dmTo("m2")
            dmTo("m3")
            quota.hold(PEER, RETRY, listOf("m1", "m2"), T0)
            repo.delete("m1")
            // A later second pass holds another id for the peer.
            quota.hold(PEER, RETRY, listOf("m3"), T0 + 1)
            assertEquals(listOf("m2,m3"), db.messageDao().resendWaits().map { it.ids })
            quota.reload()
            assertEquals(listOf("m2", "m3"), quota.waits().single().ids)
        }

    @Test
    fun aWholeThreadDeleteDropsThePeersWaitsInQueueAndStore() =
        runTest {
            val (repo, quota) = wired()
            dmTo("m1")
            quota.hold(PEER, RETRY, listOf("m1"), T0)
            repo.deleteByConversation(PEER)
            assertTrue(quota.waits().isEmpty())
            assertTrue(db.messageDao().resendWaits().isEmpty())
        }

    /** With no hook set, a contact removal's whole-thread delete drops the peer's waits in its own transaction. */
    @Test
    fun withNoHookAWholeThreadDeleteDropsThePeersWaitsItself() =
        runTest {
            val repo = MessageRepository(db.messageDao())
            val quota = ResendQuota(ResendQuotaStore(repo) { ME })
            dmTo("m1")
            quota.hold(PEER, RETRY, listOf("m1"), T0)
            repo.deleteByConversation(PEER, remember = false)
            assertTrue(db.messageDao().resendWaits().isEmpty())
        }

    @Test
    fun aRetentionDropOfAWholeThreadDropsThePeersWaits() =
        runTest {
            val repo = MessageRepository(db.messageDao(), pendingThreadMaxAgeMs = 1_000L)
            val quota = ResendQuota(ResendQuotaStore(repo) { ME })
            repo.resendWaitsDropped = { peer, ids -> if (ids == null) quota.drop(peer) else quota.forgetIds(peer, ids) }
            dmTo("m1")
            quota.hold(PEER, RETRY, listOf("m1"), T0)
            repo.sweepRetention(now = T0 + 10_000L, protected = emptySet())
            assertTrue(quota.waits().isEmpty())
            assertTrue(db.messageDao().resendWaits().isEmpty())
        }

    /**
     * The quota hold takes the transaction before its lock: a delete inside a caller's write transaction that reaches the
     * hold, and a hold already waiting on the store, both finish.
     */
    @Test
    fun aDropInsideAWriteTransactionAndAnAdmitOnTheStoreBothFinish() =
        runBlocking {
            val repo = MessageRepository(db.messageDao())
            val base = ResendQuotaStore(repo) { ME }
            val inLock = CompletableDeferred<Unit>()
            val store =
                object : ResendQuota.Store by base {
                    override suspend fun live(now: Long): Set<String> {
                        inLock.complete(Unit)
                        return base.live(now)
                    }
                }
            val tx =
                object : SessionTransactor {
                    override suspend fun <T> transact(block: suspend () -> T): T = db.withWriteTransaction { block() }
                }
            val quota = ResendQuota(store, transact = tx)
            dmTo("m1")
            quota.hold(PEER, RETRY, listOf("m1"), T0)
            val inTx = CompletableDeferred<Unit>()
            withTimeout(DEADLOCK_MS) {
                val delete =
                    launch(Dispatchers.IO) {
                        db.withWriteTransaction {
                            inTx.complete(Unit)
                            // Gives the admit below every chance to hold the lock first, as the old order allowed.
                            withTimeoutOrNull(GRACE_MS) { inLock.await() }
                            quota.drop(PEER)
                        }
                    }
                val admit =
                    launch(Dispatchers.IO) {
                        inTx.await()
                        quota.admit("other", BATCH, ME, listOf("x"), T0)
                    }
                joinAll(delete, admit)
            }
            assertTrue(quota.waits().none { it.peer == PEER })
        }

    /** Only a one-to-one thread's deletes reach the hold: a group's or a room's ids never sit in its waits. */
    @Test
    fun onlyAOneToOneThreadsDeleteReachesTheHold() =
        runTest {
            val repo = MessageRepository(db.messageDao())
            val told = mutableListOf<String>()
            repo.resendWaitsDropped = { peer, _ -> told += peer }
            repo.deleteByConversation("g-group")
            repo.deleteByConversation(Conversations.NEARBY)
            repo.deleteByConversation(PEER)
            assertEquals(listOf(PEER), told)
        }

    private companion object {
        const val DEADLOCK_MS = 20_000L
        const val GRACE_MS = 500L
        const val ME = "me"
        const val PEER = "peer"
        const val T0 = 1_800_000_000_000L
    }
}
