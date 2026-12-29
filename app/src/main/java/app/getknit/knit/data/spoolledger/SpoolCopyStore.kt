package app.getknit.knit.data.spoolledger

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.withWriteTransaction
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.mesh.spool.SpoolCopyLedger

/**
 * One counting key of the spool plane's copy count (`SpoolCopies`, the session-set contract §11): on the relay named by
 * [spoolKey] (a hash of its canonical URL, never the URL), the scope ids [places] that took a frame or attachment of
 * ours, the blob ids [taken] counted there, how many [pushes] it spent, a scope granted beyond the cap ([bonus]), and
 * [expiresAt], past which no scope takes any of its copies. [places] and [taken] are comma-joined hex. In the encrypted
 * database because a scope id is a fact about a relationship; never in a backup (`BackupTables.TRANSIENT`): a restored
 * phone pushed nothing. [pushes] reads 12 at most within a refund floor, after floored runs' pushes past the cap (one per
 * owed session, at most 4); [taken] also carries the floor's granted scopes, marked `fp:` (a place) and `fx:` (a push).
 * A row under [RoomSpoolCopyLedger.DEBT_KEY] is a peer's floor debt, laid out as [RoomSpoolCopyLedger] says.
 */
@Entity(tableName = "spool_copies", primaryKeys = ["spoolKey", "countKey"])
data class SpoolCopyEntity(
    val spoolKey: String,
    val countKey: String,
    val peerId: String,
    val places: String,
    val taken: String,
    val pushes: Int,
    val bonus: String?,
    val expiresAt: Long,
)

/**
 * When the copy count last refunded [peerId]'s frames, the floor's other half across a restart, and [owedTag], the root tag
 * of the session a heard loss still owes one place for (the session-set contract §11, revision 120), null once granted.
 */
@Entity(tableName = "spool_copy_refunds")
data class SpoolCopyRefundEntity(
    @PrimaryKey val peerId: String,
    val refundedAt: Long,
    val owedTag: Long?,
)

/** The rows of [SpoolCopyEntity] and [SpoolCopyRefundEntity]; [RoomSpoolCopyLedger] is the one writer. */
@Dao
interface SpoolCopyDao {
    @Query("SELECT * FROM spool_copies WHERE expiresAt > :now")
    suspend fun live(now: Long): List<SpoolCopyEntity>

    @Query("SELECT * FROM spool_copy_refunds")
    suspend fun refunds(): List<SpoolCopyRefundEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: SpoolCopyEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRefund(row: SpoolCopyRefundEntity)

    @Query("DELETE FROM spool_copies WHERE spoolKey = :spoolKey AND countKey = :countKey")
    suspend fun delete(
        spoolKey: String,
        countKey: String,
    )

    @Query("DELETE FROM spool_copies WHERE expiresAt <= :now")
    suspend fun expire(now: Long)

    @Query("DELETE FROM spool_copy_refunds WHERE refundedAt <= :before")
    suspend fun expireRefunds(before: Long)

    @Query("DELETE FROM spool_copy_refunds WHERE peerId = :peerId")
    suspend fun deleteRefund(peerId: String)
}

/**
 * [SpoolCopyLedger] over [SpoolCopyDao].
 *
 * A peer's floor debt (`SpoolCopyLedger.Debt`, the session-set contract §11, revisions 196 to 198 and 201) is a `spool_copies` row
 * under [DEBT_KEY], which no relay key can be (those are hex): its counting key and peer the peer's id, its places the
 * recorded re-seals, each `countingKey|signatureHex` (neither holds a `|` or a comma), its one taken entry the session's
 * root tag in decimal, its bonus the granted scope, and its end the floor's (its stamp plus the refund floor). So it ends
 * with the floor in the same query as every other row, and the table needs no new column.
 */
class RoomSpoolCopyLedger(
    private val db: KnitDatabase,
    private val dao: SpoolCopyDao = db.spoolCopyDao(),
    private val refundFloorMs: Long,
) : SpoolCopyLedger {
    override suspend fun load(now: Long): SpoolCopyLedger.Stored {
        dao.expire(now)
        dao.expireRefunds(now - refundFloorMs)
        val (debtRows, live) = dao.live(now).partition { it.spoolKey == DEBT_KEY }
        val debts =
            debtRows
                .mapNotNull { row ->
                    split(row.taken).singleOrNull()?.toLongOrNull()?.let { tag ->
                        row.peerId to SpoolCopyLedger.Debt(row.expiresAt - refundFloorMs, tag, resealedOf(row.places), row.bonus)
                    }
                }.toMap()
        val rows =
            live.map {
                val taken = split(it.taken)
                SpoolCopyLedger.Row(
                    it.spoolKey,
                    it.countKey,
                    it.peerId,
                    split(it.places),
                    taken.filterNot { t -> t.startsWith(FLOOR_PLACE) || t.startsWith(FLOOR_PUSH) },
                    it.pushes,
                    it.bonus,
                    it.expiresAt,
                    taken.filter { t -> t.startsWith(FLOOR_PLACE) }.map { t -> t.removePrefix(FLOOR_PLACE) },
                    taken.filter { t -> t.startsWith(FLOOR_PUSH) }.map { t -> t.removePrefix(FLOOR_PUSH) },
                )
            }
        return SpoolCopyLedger.Stored(
            rows,
            dao.refunds().associate { it.peerId to SpoolCopyLedger.Refund(it.refundedAt, it.owedTag) },
            debts,
        )
    }

    override suspend fun write(changes: SpoolCopyLedger.Changes) =
        db.withWriteTransaction {
            for ((spoolKey, countKey) in changes.deletes) dao.delete(spoolKey, countKey)
            for (row in changes.rows) {
                dao.put(
                    SpoolCopyEntity(
                        row.spoolKey,
                        row.countKey,
                        row.peerId,
                        row.places.joinToString(","),
                        (row.taken + row.floorPlaces.map { FLOOR_PLACE + it } + row.floorPushes.map { FLOOR_PUSH + it }).joinToString(","),
                        row.pushes,
                        row.bonus,
                        row.expiresAt,
                    ),
                )
            }
            for (peer in changes.refundDeletes) dao.deleteRefund(peer)
            for ((peer, refund) in changes.refunds) dao.putRefund(SpoolCopyRefundEntity(peer, refund.at, refund.owedTag))
            for (peer in changes.debtDeletes) dao.delete(DEBT_KEY, peer)
            for ((peer, debt) in changes.debts) {
                dao.put(
                    SpoolCopyEntity(
                        DEBT_KEY,
                        peer,
                        peer,
                        debt.resealed.flatMap { (key, sigs) -> sigs.map { "$key|$it" } }.joinToString(","),
                        debt.tag.toString(),
                        0,
                        debt.grantedScope,
                        debt.at + refundFloorMs,
                    ),
                )
            }
        }

    private fun split(joined: String): List<String> = if (joined.isEmpty()) emptyList() else joined.split(',')

    // A debt row's places: each `countingKey|signatureHex`, grouped back by counting key in their order.
    private fun resealedOf(places: String): Map<String, Set<String>> =
        split(places)
            .mapNotNull { pair -> pair.split('|').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, sigs) -> LinkedHashSet(sigs) }

    companion object {
        /** The relay key of a floor debt's row: not hex, so never a relay's (`SpoolAccountedLedger.spoolKey`). */
        const val DEBT_KEY = "floor-debt"

        // A counted row's floored-run grants (revisions 204 and 205) ride in its taken list, marked so no blob id (hex) is one.
        private const val FLOOR_PLACE = "fp:"
        private const val FLOOR_PUSH = "fx:"
    }
}

/**
 * This phone's roster-tier key (the session-set contract §11, revision 119 #3): one random row, the HMAC key a roster-only
 * peer's tie is hashed under (`SubscriptionPlan.rosterTie`), so no identity can be ground to lead the tier. Never in a
 * backup (`BackupTables.TRANSIENT`): a restored phone draws a new one.
 */
@Entity(tableName = "spool_roster_key")
data class SpoolRosterKeyEntity(
    @PrimaryKey val id: Int = 0,
    val key: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is SpoolRosterKeyEntity && id == other.id && key.contentEquals(other.key)

    override fun hashCode(): Int = 31 * id + key.contentHashCode()
}

/** The one row of [SpoolRosterKeyEntity]. */
@Dao
interface SpoolRosterKeyDao {
    @Query("SELECT * FROM spool_roster_key WHERE id = 0")
    suspend fun get(): SpoolRosterKeyEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: SpoolRosterKeyEntity)
}

/** The roster key, drawn once and kept: the first read writes it, and a race keeps whichever row landed first. */
class RosterKey(
    private val dao: SpoolRosterKeyDao,
    private val random: java.security.SecureRandom = java.security.SecureRandom(),
) {
    suspend fun get(): ByteArray {
        dao.get()?.let { return it.key }
        dao.insert(SpoolRosterKeyEntity(key = ByteArray(KEY_BYTES).also(random::nextBytes)))
        return checkNotNull(dao.get()).key
    }

    private companion object {
        const val KEY_BYTES = 32
    }
}
