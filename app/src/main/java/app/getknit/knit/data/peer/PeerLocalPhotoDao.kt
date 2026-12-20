package app.getknit.knit.data.peer

import androidx.room3.Dao
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/** The node id and hash of a local photo, without its bytes: what the directory and the shortcut watch read. */
data class PeerLocalFace(
    val nodeId: String,
    val hash: String,
)

/** The user's photos for peers (`peer_local_photos`, ADR 2026-12.zffz); written only by `PeerRepository`. */
@Dao
interface PeerLocalPhotoDao {
    @Query("SELECT nodeId, hash FROM peer_local_photos")
    fun observeFaces(): Flow<List<PeerLocalFace>>

    @Query("SELECT nodeId, hash FROM peer_local_photos")
    suspend fun faces(): List<PeerLocalFace>

    @Query("SELECT * FROM peer_local_photos")
    suspend fun all(): List<PeerLocalPhotoEntity>

    @Query("SELECT hash FROM peer_local_photos WHERE nodeId = :nodeId")
    suspend fun hashOf(nodeId: String): String?

    /** The bytes stored under [hash], or null. Two peers given the same picture hold the same bytes, so any row will do. */
    @Query("SELECT bytes FROM peer_local_photos WHERE hash = :hash LIMIT 1")
    suspend fun bytes(hash: String): ByteArray?

    /** Sets [nodeId]'s photo. `ON CONFLICT DO UPDATE`, not `@Upsert`, for `DraftDao.upsert`'s reason. */
    @Query(
        "INSERT INTO peer_local_photos (nodeId, hash, bytes, setAt) VALUES (:nodeId, :hash, :bytes, :setAt) " +
            "ON CONFLICT(nodeId) DO UPDATE SET hash = excluded.hash, bytes = excluded.bytes, setAt = excluded.setAt",
    )
    suspend fun upsert(
        nodeId: String,
        hash: String,
        bytes: ByteArray,
        setAt: Long,
    )

    @Query("DELETE FROM peer_local_photos WHERE nodeId = :nodeId")
    suspend fun delete(nodeId: String)
}
