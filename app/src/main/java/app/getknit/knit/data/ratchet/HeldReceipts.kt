package app.getknit.knit.data.ratchet

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Query
import androidx.room3.withWriteTransaction
import app.getknit.knit.data.KnitDatabase

/**
 * One DM ✓✓ this phone holds toward the DM's author (the session-set contract §8, revision 177; DB v48): consent can hold
 * one for days, and a later copy of the DM is dropped as seen, so a hold lost at a restart is a ✓✓ lost. Keys only.
 *
 * - [peerId]: the DM's author, the ✓✓'s peer.
 * - [messageId]: the DM it answers, by its id.
 * - [firstDelivery]: a first delivery's ✓✓, which may carry an init and goes at the author's entry into the keep set,
 *   rather than an answer, which never starts a session. A later hold of the same id keeps the mark once given.
 * - [onFault]: held only because the check between the clear receipt and a sealed one couldn't read the set store, so
 *   once it can, it goes by whichever path the author reads as (revisions 174 and 177).
 * - [heldAt]: when it was held, this phone's clock. It orders the bounds' evictions, oldest first.
 *
 * `mesh/HeldReceipts` keeps these in memory and writes each author's rows whole. A row whose DM row is gone, or whose id
 * `blocked_frames` names, is never read back. Not in a backup (`BackupTables.TRANSIENT`): a restore declares every
 * session lost, and the peer's re-seal of each unacked DM draws its ✓✓ again (§4).
 */
@Entity(tableName = "held_receipts", primaryKeys = ["peerId", "messageId"])
data class HeldReceiptEntity(
    val peerId: String,
    val messageId: String,
    val firstDelivery: Boolean,
    val onFault: Boolean,
    val heldAt: Long,
)

@Dao
interface HeldReceiptDao {
    /** Every row whose DM this phone still holds from its author and `blocked_frames` doesn't name, oldest first. */
    @Query(
        "SELECT h.* FROM held_receipts h WHERE EXISTS (SELECT 1 FROM messages m WHERE m.id = h.messageId AND " +
            "m.senderId = h.peerId) AND NOT EXISTS (SELECT 1 FROM blocked_frames b WHERE b.peerId = h.peerId AND " +
            "b.frameId = h.messageId) ORDER BY h.heldAt, h.messageId, h.peerId",
    )
    suspend fun readable(): List<HeldReceiptEntity>

    /** Drops every row [readable] leaves out. */
    @Query(
        "DELETE FROM held_receipts WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.id = held_receipts.messageId AND " +
            "m.senderId = held_receipts.peerId) OR EXISTS (SELECT 1 FROM blocked_frames b WHERE " +
            "b.peerId = held_receipts.peerId AND b.frameId = held_receipts.messageId)",
    )
    suspend fun deleteUnreadable(): Int

    @Query("DELETE FROM held_receipts WHERE peerId = :peerId")
    suspend fun deleteFor(peerId: String)

    /**
     * Holds one row while its DM row from that author stands and `blocked_frames` doesn't name its id: a deleted DM's id is
     * never written back, and a recorded frame never has a row, nor a ✓✓ held for it.
     */
    @Query(
        "INSERT OR REPLACE INTO held_receipts (peerId, messageId, firstDelivery, onFault, heldAt) " +
            "SELECT :peerId, :messageId, :firstDelivery, :onFault, :heldAt WHERE NOT EXISTS " +
            "(SELECT 1 FROM blocked_frames WHERE peerId = :peerId AND frameId = :messageId) AND EXISTS " +
            "(SELECT 1 FROM messages m WHERE m.id = :messageId AND m.senderId = :peerId)",
    )
    suspend fun insertUnlessRecorded(
        peerId: String,
        messageId: String,
        firstDelivery: Boolean,
        onFault: Boolean,
        heldAt: Long,
    )

    /** Drops [peerId]'s rows whose DM row from that author is gone: a delete or a retention trim took it. */
    @Query(
        "DELETE FROM held_receipts WHERE peerId = :peerId AND NOT EXISTS (SELECT 1 FROM messages m WHERE " +
            "m.id = held_receipts.messageId AND m.senderId = :peerId)",
    )
    suspend fun deleteGone(peerId: String): Int
}

/** The held ✓✓'s store, as `mesh/HeldReceipts` reads and writes it. */
interface HeldReceiptStore {
    /** Every held ✓✓ still readable, oldest first, after dropping the rows a delete or `blocked_frames` left behind. */
    suspend fun load(): List<HeldReceiptEntity>

    /** Replaces [peerId]'s rows with [rows], read inside the write, so the last write lands the newest snapshot. */
    suspend fun replace(
        peerId: String,
        rows: () -> List<HeldReceiptEntity>,
    )
}

/** The `held_receipts` table's one door ([HeldReceiptStore]). */
class HeldReceiptRepository(
    private val db: KnitDatabase,
) : HeldReceiptStore {
    private val dao: HeldReceiptDao get() = db.heldReceiptDao()

    override suspend fun load(): List<HeldReceiptEntity> =
        db.withWriteTransaction {
            dao.deleteUnreadable()
            dao.readable()
        }

    override suspend fun replace(
        peerId: String,
        rows: () -> List<HeldReceiptEntity>,
    ) = db.withWriteTransaction {
        dao.deleteFor(peerId)
        rows().forEach { dao.insertUnlessRecorded(it.peerId, it.messageId, it.firstDelivery, it.onFault, it.heldAt) }
    }
}
