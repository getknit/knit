package app.getknit.knit.data.peer

import androidx.room3.Dao
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/** The user's nicknames for peers (`peer_nicknames`, ADR 2026-12.ak69); written only by `PeerNicknames`. */
@Dao
interface PeerNicknameDao {
    @Query("SELECT * FROM peer_nicknames")
    fun observeAll(): Flow<List<PeerNicknameEntity>>

    @Query("SELECT * FROM peer_nicknames")
    suspend fun all(): List<PeerNicknameEntity>

    @Query("SELECT nickname FROM peer_nicknames WHERE nodeId = :nodeId")
    suspend fun nicknameOf(nodeId: String): String?

    /** Sets [nodeId]'s nickname. `ON CONFLICT DO UPDATE`, not `@Upsert`, for `DraftDao.upsert`'s reason. */
    @Query(
        "INSERT INTO peer_nicknames (nodeId, nickname, setAt) VALUES (:nodeId, :nickname, :setAt) " +
            "ON CONFLICT(nodeId) DO UPDATE SET nickname = excluded.nickname, setAt = excluded.setAt",
    )
    suspend fun upsert(
        nodeId: String,
        nickname: String,
        setAt: Long,
    )

    @Query("DELETE FROM peer_nicknames WHERE nodeId = :nodeId")
    suspend fun delete(nodeId: String)
}
