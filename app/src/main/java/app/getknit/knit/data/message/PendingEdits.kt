package app.getknit.knit.data.message

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Upsert
import androidx.room3.withWriteTransaction
import app.getknit.knit.data.KnitDatabase

/**
 * An edit that reached this phone before the message it edits (ADR 2026-12.awwd), held until that message's row is
 * written. Custody back-fills newest first, so this is the ordinary order, not a race: the edit's message key is spent
 * the moment its step commits, so the edit lives here or nowhere.
 *
 * One row per `(messageId, senderId)`, the winner of [EditRules.wins] among the edits held for it, written inside the
 * commit that opened it. The body is clamped and its styles normalised before it lands, and [moderation] is the verdict
 * on that body, so the fold writes the text and the verdict the row will show together ([MessageDao.applyEdit]). The
 * fold reads only an entry whose sender and conversation are the original's, so an entry from anyone else under the
 * same id folds into nothing. Bounded by [PendingEditRepository]'s caps and swept after [EditSeenRepository.RETENTION_MS].
 * Never in a backup (`BackupTables.TRANSIENT`): like the ratchet state it came out of.
 */
@Entity(
    tableName = "pending_edits",
    primaryKeys = ["messageId", "senderId"],
    indices = [Index(value = ["senderId", "receivedAt"]), Index(value = ["receivedAt"])],
)
data class PendingEditEntity(
    val messageId: String,
    val senderId: String,
    /** The conversation the edit was sealed in; the original must sit in it. */
    val conversationId: String,
    val editId: String,
    val editSeq: Int,
    /** The edit frame's raw `sentAt`, the author's clock: ordering only. */
    val editSentAt: Long,
    /** The edit's `sentAt` clamped to our clock's skew window on arrival: what the details screen will show. */
    val editedAt: Long,
    val body: String,
    val styles: String?,
    val mentions: String,
    val bodyLang: String?,
    val authorReads: String?,
    val moderation: Int,
    /** Whether the edit's conversation was accepted when it arrived: a stranger's entry is evicted first. */
    val accepted: Boolean,
    /** Our clock. */
    val receivedAt: Long,
)

@Dao
interface PendingEditDao {
    @Query("SELECT * FROM pending_edits WHERE messageId = :messageId AND senderId = :senderId")
    suspend fun find(
        messageId: String,
        senderId: String,
    ): PendingEditEntity?

    @Upsert
    suspend fun upsert(entry: PendingEditEntity)

    @Query("SELECT COUNT(*) FROM pending_edits WHERE senderId = :senderId")
    suspend fun countFrom(senderId: String): Int

    @Query("SELECT COUNT(*) FROM pending_edits")
    suspend fun count(): Int

    @Query(
        "DELETE FROM pending_edits WHERE rowid IN " +
            "(SELECT rowid FROM pending_edits WHERE senderId = :senderId ORDER BY receivedAt ASC LIMIT :n)",
    )
    suspend fun deleteOldestFrom(
        senderId: String,
        n: Int,
    ): Int

    /**
     * The one entry the global cap gives up: the oldest from a conversation nobody accepted, else the oldest from the
     * sender holding the most entries (a flood empties its own bucket before anyone else's).
     */
    @Query(
        "DELETE FROM pending_edits WHERE rowid = COALESCE(" +
            "(SELECT rowid FROM pending_edits WHERE accepted = 0 ORDER BY receivedAt ASC LIMIT 1), " +
            "(SELECT p.rowid FROM pending_edits p WHERE p.senderId = " +
            "(SELECT senderId FROM pending_edits GROUP BY senderId ORDER BY COUNT(*) DESC, MIN(receivedAt) ASC LIMIT 1) " +
            "ORDER BY p.receivedAt ASC LIMIT 1))",
    )
    suspend fun evictOne(): Int

    @Query("DELETE FROM pending_edits WHERE messageId = :messageId")
    suspend fun deleteFor(messageId: String): Int

    @Query("DELETE FROM pending_edits WHERE senderId = :senderId")
    suspend fun deleteFrom(senderId: String): Int

    @Query("DELETE FROM pending_edits WHERE conversationId = :conversationId")
    suspend fun deleteIn(conversationId: String): Int

    @Query("DELETE FROM pending_edits WHERE receivedAt < :before")
    suspend fun deleteReceivedBefore(before: Long): Int
}

/**
 * The `pending_edits` table's one door. [hold] and [fold] run inside the caller's commit (the door that opened the edit,
 * or the one writing its original's row), so the held edit and the step that spent its key land together.
 */
class PendingEditRepository(
    private val db: KnitDatabase,
) {
    private val dao: PendingEditDao get() = db.pendingEditDao()

    /** What [hold] did: whether [entry] is now the held edit, and how many entries the caps evicted to make room. */
    data class Held(
        val kept: Boolean,
        val evicted: Int,
    )

    /**
     * Holds [entry] unless the edit held for the same message and sender beats it ([EditRules.wins]), then applies the
     * per-sender and global caps. Call inside the commit that opened the edit.
     */
    suspend fun hold(entry: PendingEditEntity): Held {
        val current = dao.find(entry.messageId, entry.senderId)
        if (current != null &&
            !EditRules.wins(entry.editSeq, entry.editSentAt, entry.editId, current.editSeq, current.editSentAt, current.editId)
        ) {
            return Held(kept = false, evicted = 0)
        }
        dao.upsert(entry)
        var evicted = 0
        val over = dao.countFrom(entry.senderId) - PER_SENDER_CAP
        if (over > 0) evicted += dao.deleteOldestFrom(entry.senderId, over)
        while (dao.count() > GLOBAL_CAP) {
            if (dao.evictOne() == 0) break
            evicted++
        }
        val kept = dao.find(entry.messageId, entry.senderId)?.editId == entry.editId
        return Held(kept = kept, evicted = evicted)
    }

    /**
     * The edit held for [messageId] from [senderId] in [conversationId], taken out: every entry naming [messageId] is
     * deleted, whoever sent it, because the original has now landed and no later entry can fold. Null when none matched.
     * Call inside the commit that writes the original's row.
     */
    suspend fun fold(
        messageId: String,
        senderId: String,
        conversationId: String,
    ): PendingEditEntity? {
        val entry = dao.find(messageId, senderId)?.takeIf { it.conversationId == conversationId }
        dao.deleteFor(messageId)
        return entry
    }

    /**
     * The edit held for [messageId] from [senderId], or null: what the pre-commit read compares an arriving edit against,
     * so the moderator runs only for one that can still win (`InboundPipeline.planEdit`).
     */
    suspend fun find(
        messageId: String,
        senderId: String,
    ): PendingEditEntity? = dao.find(messageId, senderId)

    /** Forgets what [senderId] held: they were blocked or removed. */
    suspend fun forgetSender(senderId: String) = dao.deleteFrom(senderId)

    /** Forgets what was held in [conversationId]: the thread was deleted or left. */
    suspend fun forgetConversation(conversationId: String) = dao.deleteIn(conversationId)

    /** Forgets what was held for [messageId]: the person deleted it before it landed. */
    suspend fun forgetMessage(messageId: String) = dao.deleteFor(messageId)

    /** Drops what arrived more than [EditSeenRepository.RETENTION_MS] before [now]; returns the rows removed. */
    suspend fun sweep(now: Long): Int = db.withWriteTransaction { dao.deleteReceivedBefore(now - EditSeenRepository.RETENTION_MS) }

    companion object {
        /** Edits one sender may have waiting at once: more than one person edits in two days of a partition. */
        const val PER_SENDER_CAP = 32

        /** Edits waiting in all: the cap a flood of strangers' edits meets before anyone's real one. */
        const val GLOBAL_CAP = 1024
    }
}

/**
 * Every edit frame this phone opened, by frame id and author, for [EditSeenRepository.RETENTION_MS] (ADR 2026-12.awwd).
 * An edit writes no row under its own id, so without this a custody or spool re-serve of it would be opened again on
 * every pass; the pre-decrypt gate reads it, per sender, the way it reads a message row ([EditSeenRepository.seen]).
 * Never in a backup (`BackupTables.TRANSIENT`).
 */
@Entity(tableName = "edit_seen", primaryKeys = ["editId", "senderId"], indices = [Index(value = ["seenAt"])])
data class EditSeenEntity(
    val editId: String,
    val senderId: String,
    /** Our clock. */
    val seenAt: Long,
)

@Dao
interface EditSeenDao {
    @Query("SELECT EXISTS(SELECT 1 FROM edit_seen WHERE editId = :editId AND senderId = :senderId)")
    suspend fun seen(
        editId: String,
        senderId: String,
    ): Boolean

    @Query("SELECT senderId FROM edit_seen WHERE editId = :editId")
    suspend fun sendersOf(editId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(row: EditSeenEntity): Long

    @Query("SELECT COUNT(*) FROM edit_seen")
    suspend fun count(): Int

    @Query("DELETE FROM edit_seen WHERE rowid IN (SELECT rowid FROM edit_seen ORDER BY seenAt ASC LIMIT :n)")
    suspend fun deleteOldest(n: Int): Int

    @Query("DELETE FROM edit_seen WHERE seenAt < :before")
    suspend fun deleteSeenBefore(before: Long): Int
}

/** The `edit_seen` table's one door; [record] runs inside the commit that opened the edit. */
class EditSeenRepository(
    private val db: KnitDatabase,
) {
    private val dao: EditSeenDao get() = db.editSeenDao()

    /** Whether [editId] from [senderId] was opened here; never true for the same id from anyone else. */
    suspend fun seen(
        editId: String,
        senderId: String,
    ): Boolean = dao.seen(editId, senderId)

    /**
     * Every sender an edit under [editId] was opened from: the gates read it as they read a row's sender, so a frame from
     * anyone else under an honest edit's id takes the held-by-another step (`InboundPipeline.alreadyDelivered`).
     */
    suspend fun sendersOf(editId: String): List<String> = dao.sendersOf(editId)

    /** Records [editId] from [senderId] at [now]; false when it was already held. Trims the oldest past [CAP]. */
    suspend fun record(
        editId: String,
        senderId: String,
        now: Long,
    ): Boolean {
        val added = dao.insertIfAbsent(EditSeenEntity(editId, senderId, now)) != -1L
        if (added) {
            val over = dao.count() - CAP
            if (over > 0) dao.deleteOldest(over)
        }
        return added
    }

    /** Drops what was seen more than [RETENTION_MS] before [now]; returns the rows removed. */
    suspend fun sweep(now: Long): Int = db.withWriteTransaction { dao.deleteSeenBefore(now - RETENTION_MS) }

    companion object {
        /**
         * How long an edit id is remembered, on our clock: the spool keeps a sealed frame 48 h and custody 24 h, so two
         * days covers every copy that can still reach us. [PendingEditRepository] sweeps on the same clock.
         */
        const val RETENTION_MS = 48 * 60 * 60_000L

        /** Ids remembered at once. An evicted id costs one more open of a re-served copy, never a divergence. */
        const val CAP = 4096
    }
}
