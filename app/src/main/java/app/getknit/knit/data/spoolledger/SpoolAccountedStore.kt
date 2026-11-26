package app.getknit.knit.data.spoolledger

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.withWriteTransaction
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.mesh.spool.SpoolAccountedLedger

/**
 * One id of §9.6's accounted set ([SpoolAccountedLedger]): a DM or pair blob this device took from the spool named by
 * [spoolKey] (a hash of its canonical URL without the token, never the URL) and that custody will not hold, so it is never
 * pulled again. [accountedAt] orders a scope's ids as the in-memory set does; [expiresAt] is our clock at that moment
 * plus the scope's TTL, past which no spool still lists the blob. Nothing here names a peer or holds a key. In the
 * encrypted database because a scope id is still a fact about a relationship; never in a backup
 * (`BackupTables.TRANSIENT`): a restored phone has pulled nothing.
 */
@Entity(tableName = "spool_accounted", primaryKeys = ["spoolKey", "scopeHex", "blobIdHex"])
data class SpoolAccountedEntity(
    val spoolKey: String,
    val scopeHex: String,
    val blobIdHex: String,
    val accountedAt: Long,
    val expiresAt: Long,
)

/** The rows of [SpoolAccountedEntity]; [RoomSpoolAccountedLedger] is the one writer. */
@Dao
interface SpoolAccountedDao {
    @Query("SELECT * FROM spool_accounted WHERE expiresAt > :now ORDER BY accountedAt, rowid")
    suspend fun live(now: Long): List<SpoolAccountedEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: SpoolAccountedEntity)

    @Query("DELETE FROM spool_accounted WHERE spoolKey = :spoolKey AND scopeHex = :scopeHex AND blobIdHex = :blobIdHex")
    suspend fun delete(
        spoolKey: String,
        scopeHex: String,
        blobIdHex: String,
    )

    @Query("DELETE FROM spool_accounted WHERE spoolKey = :spoolKey AND scopeHex IN (:scopes)")
    suspend fun forgetScopes(
        spoolKey: String,
        scopes: List<String>,
    )

    @Query("DELETE FROM spool_accounted WHERE expiresAt <= :now")
    suspend fun expire(now: Long)
}

/** [SpoolAccountedLedger] over [SpoolAccountedDao]. */
class RoomSpoolAccountedLedger(
    private val db: KnitDatabase,
    private val dao: SpoolAccountedDao = db.spoolAccountedDao(),
) : SpoolAccountedLedger {
    override suspend fun load(now: Long): Map<String, Map<String, List<String>>> =
        dao
            .live(now)
            .groupBy { it.spoolKey }
            .mapValues { (_, rows) -> rows.groupBy({ it.scopeHex }, { it.blobIdHex }) }

    override suspend fun apply(
        spoolKey: String,
        ops: List<SpoolAccountedLedger.Op>,
    ) = db.withWriteTransaction {
        for (op in ops) {
            when (op) {
                is SpoolAccountedLedger.Op.Put -> {
                    dao.put(SpoolAccountedEntity(spoolKey, op.scopeHex, op.blobIdHex, op.accountedAt, op.expiresAt))
                }

                is SpoolAccountedLedger.Op.Delete -> {
                    dao.delete(spoolKey, op.scopeHex, op.blobIdHex)
                }

                is SpoolAccountedLedger.Op.ForgetScopes -> {
                    dao.forgetScopes(spoolKey, op.scopes.toList())
                }
            }
        }
    }

    override suspend fun expire(now: Long) = dao.expire(now)
}
