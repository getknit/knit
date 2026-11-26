package app.getknit.knit.data.spoolledger

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.withWriteTransaction
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.mesh.spool.SpoolUploadLedger

/**
 * One blob this device uploaded into a DM or pair scope that the scope's peer wrote (ADR 2026-11.b9q8, [SpoolUploadLedger]):
 * the scope id and the blob's content address, both hex, and when the row may go ([expiresAt], our clock at the push plus
 * the scope's TTL). Nothing here names the peer or holds any key; it is in the encrypted database because a scope id is
 * still a fact about a relationship. Local only, never in a backup (`BackupTables.TRANSIENT`): a restored phone has
 * uploaded nothing.
 */
@Entity(tableName = "spool_uploads", primaryKeys = ["scopeHex", "blobIdHex"])
data class SpoolUploadEntity(
    val scopeHex: String,
    val blobIdHex: String,
    val expiresAt: Long,
)

/** The rows of [SpoolUploadEntity]; [RoomSpoolUploadLedger] is the one writer. */
@Dao
interface SpoolUploadDao {
    @Query("SELECT * FROM spool_uploads WHERE expiresAt > :now")
    suspend fun live(now: Long): List<SpoolUploadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: SpoolUploadEntity)

    /** Keeps [scopeHex]'s [keep] rows that expire last, deleting the rest. */
    @Query(
        "DELETE FROM spool_uploads WHERE scopeHex = :scopeHex AND blobIdHex NOT IN " +
            "(SELECT blobIdHex FROM spool_uploads WHERE scopeHex = :scopeHex ORDER BY expiresAt DESC LIMIT :keep)",
    )
    suspend fun trim(
        scopeHex: String,
        keep: Int,
    )

    @Query("DELETE FROM spool_uploads WHERE scopeHex = :scopeHex AND blobIdHex = :blobIdHex")
    suspend fun delete(
        scopeHex: String,
        blobIdHex: String,
    )

    @Query("DELETE FROM spool_uploads WHERE expiresAt <= :now")
    suspend fun expire(now: Long)

    @Query("DELETE FROM spool_uploads WHERE scopeHex IN (:scopes)")
    suspend fun forgetScopes(scopes: List<String>)
}

/** [SpoolUploadLedger] over [SpoolUploadDao]. */
class RoomSpoolUploadLedger(
    private val db: KnitDatabase,
    private val dao: SpoolUploadDao = db.spoolUploadDao(),
) : SpoolUploadLedger {
    override suspend fun load(now: Long): Map<String, Map<String, Long>> =
        dao
            .live(now)
            .sortedBy { it.expiresAt }
            .groupBy { it.scopeHex }
            .mapValues { (_, rows) -> rows.associate { it.blobIdHex to it.expiresAt } }

    override suspend fun record(
        scopeHex: String,
        blobIdHex: String,
        expiresAt: Long,
        keep: Int,
    ) = db.withWriteTransaction {
        dao.put(SpoolUploadEntity(scopeHex, blobIdHex, expiresAt))
        dao.trim(scopeHex, keep)
    }

    override suspend fun forget(
        scopeHex: String,
        blobIdHex: String,
    ) = dao.delete(scopeHex, blobIdHex)

    override suspend fun expire(now: Long) = dao.expire(now)

    override suspend fun forgetScopes(scopes: Set<String>) = dao.forgetScopes(scopes.toList())
}
