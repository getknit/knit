package app.getknit.knit.mesh

import androidx.room3.withWriteTransaction
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.RoomDbTest
import app.getknit.knit.data.message.HeldResealEntity
import app.getknit.knit.mesh.crypto.ratchet.SessionTransactor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HeldResealsStore] and [HeldReseals] over the real `held_reseals` SQL (#434): what `HeldResealsTest`'s fake stands in
 * for. A removal and a mark name the seal they judged, the seal order starts from the table, and the bounds read the real
 * grouped count and byte sum.
 */
class HeldResealsStoreTest : RoomDbTest() {
    private fun store() = HeldResealsStore(MessageRepository(db.messageDao()))

    private val writeTx =
        object : SessionTransactor {
            override suspend fun <T> transact(block: suspend () -> T): T = db.withWriteTransaction { block() }
        }

    private fun row(
        id: String,
        seq: Long,
        peer: String = BOB,
        rootTag: Long? = ROOT,
        bytes: Int = 10,
    ) = HeldResealEntity(
        peerId = peer,
        messageId = id,
        rootTag = rootTag,
        envelopeSentAt = T0,
        sealSeq = seq,
        heldAt = T0,
        lastSentAt = null,
        attempts = 0,
        sig = ByteArray(0),
        signed = ByteArray(bytes),
    )

    /** Every row its DM's, present and unticked; the session [session]. */
    private class Facts(
        var session: suspend () -> HeldReseals.Session = { HeldReseals.Session.Classical(ROOT) },
    ) : HeldReseals.Facts {
        override suspend fun blocked(): Set<String> = emptySet()

        override suspend fun acked(
            peerId: String,
            ids: Collection<String>,
        ): Set<String> = emptySet()

        override suspend fun present(
            peerId: String,
            ids: Collection<String>,
        ): Set<String> = ids.toSet()

        override suspend fun session(peerId: String): HeldReseals.Session = session.invoke()
    }

    @Test
    fun theSealOrderHasNoStartInAnEmptyTable() =
        runTest {
            assertNull(store().maxSeq())
            store().put(row("m1", seq = 5))
            assertEquals(5L, store().maxSeq())
        }

    @Test
    fun aStaleSealsMarkOrRemovalLeavesTheNewerRowAlone() =
        runTest {
            val store = store()
            store.put(row("m1", seq = 1))
            store.put(row("m1", seq = 2))
            store.markSent(BOB, "m1", sealSeq = 1, at = T0)
            store.remove(BOB, "m1", sealSeq = 1)
            val held = store.rowsOf(BOB).single()
            assertEquals(2L, held.sealSeq)
            assertNull("the newer seal is still unsent", held.lastSentAt)
            store.markSent(BOB, "m1", sealSeq = 2, at = T0)
            assertEquals(1, store.rowsOf(BOB).single().attempts)
            store.remove(BOB, "m1", sealSeq = 2)
            assertTrue(store.rowsOf(BOB).isEmpty())
        }

    /**
     * The look reads its facts outside any transaction: a newer seal held during that read survives the removal the look
     * decided for the older one.
     */
    @Test
    fun aNewerSealHeldDuringTheLooksReadSurvivesItsRemoval() =
        runTest {
            val held = HeldReseals(store(), transact = writeTx)
            held.hold(row("m1", seq = 1, rootTag = ROOT))
            val facts =
                Facts {
                    // A reset's re-seal under the new root lands while the look reads the session.
                    held.hold(row("m1", seq = 2, rootTag = ROOT + 1))
                    HeldReseals.Session.Classical(ROOT + 1)
                }
            held.look(BOB, T0, linked = true, linkUpAt = null, facts = facts)
            val kept = store().rowsOf(BOB).single()
            assertEquals(2L, kept.sealSeq)
            assertEquals(ROOT + 1, kept.rootTag)
        }

    @Test
    fun thePerPeerBoundDropsThatPeersOldestSealOnTheRealCount() =
        runTest {
            val held = HeldReseals(store(), transact = writeTx, perPeer = 2)
            held.hold(row("m1", 1))
            held.hold(row("c1", 2, peer = CAROL))
            held.hold(row("m2", 3))
            held.hold(row("m3", 4))
            assertEquals(listOf("m2", "m3"), store().rowsOf(BOB).map { it.messageId })
            assertEquals(listOf("c1"), store().rowsOf(CAROL).map { it.messageId })
        }

    /** The count bound takes from the largest holder, even when another peer holds the oldest seal overall. */
    @Test
    fun theCountBoundTakesTheLargestHoldersOldestNotTheOldestOverall() =
        runTest {
            val held = HeldReseals(store(), transact = writeTx, overall = 3)
            held.hold(row("c1", 1, peer = CAROL))
            held.hold(row("m1", 2))
            held.hold(row("m2", 3))
            held.hold(row("m3", 4))
            assertEquals("carol's older seal stays", listOf("c1"), store().rowsOf(CAROL).map { it.messageId })
            assertEquals(listOf("m2", "m3"), store().rowsOf(BOB).map { it.messageId })
        }

    @Test
    fun theByteBoundTakesTheHolderOfMostBytesOnTheRealSum() =
        runTest {
            val held = HeldReseals(store(), transact = writeTx, maxBytes = 100)
            held.hold(row("m1", 1, bytes = 30))
            held.hold(row("m2", 2, bytes = 30))
            held.hold(row("c1", 3, peer = CAROL, bytes = 50))
            // 110 bytes: Bob holds 60 against Carol's 50, so Bob loses his oldest though Carol's write tipped it.
            assertEquals(listOf("m2"), store().rowsOf(BOB).map { it.messageId })
            assertEquals(listOf("c1"), store().rowsOf(CAROL).map { it.messageId })
        }

    private companion object {
        const val BOB = "bob"
        const val CAROL = "carol"
        const val ROOT = 77L
        const val T0 = 1_000_000_000L
    }
}
