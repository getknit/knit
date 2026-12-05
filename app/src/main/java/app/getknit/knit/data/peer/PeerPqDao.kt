package app.getknit.knit.data.peer

import androidx.room3.Dao
import androidx.room3.Query

/**
 * The post-quantum pins and frames (ADR 2026-11.d97g): `peer_pq_pins` and `peer_pq_keys`, each written by its own
 * statement and never through `PeerDao.upsert`'s full replace. A multi-step write runs in the repository's
 * `withWriteTransaction` (`PeerPqRepository`).
 */
@Dao
@Suppress("TooManyFunctions") // two tables, their bounds and the want set's read
interface PeerPqDao {
    @Query("SELECT * FROM peer_pq_pins WHERE nodeId = :nodeId")
    suspend fun pin(nodeId: String): PeerPqPinEntity?

    /** The first pin of [nodeId]; a second is ignored, so a pin never changes once written. */
    @Query(
        "INSERT OR IGNORE INTO peer_pq_pins (nodeId, idkHash, pinnedAt, versionFloor) VALUES (:nodeId, :idkHash, :pinnedAt, :floor)",
    )
    suspend fun insertPin(
        nodeId: String,
        idkHash: ByteArray,
        pinnedAt: Long,
        floor: Long,
    )

    /** Raises [nodeId]'s version floor to [version]; never lowers it. */
    @Query("UPDATE peer_pq_pins SET versionFloor = :version WHERE nodeId = :nodeId AND versionFloor < :version")
    suspend fun raiseFloor(
        nodeId: String,
        version: Long,
    )

    @Query("SELECT EXISTS(SELECT 1 FROM peer_pq_pins)")
    suspend fun anyPin(): Boolean

    @Query("SELECT COUNT(*) FROM peer_pq_pins")
    suspend fun countPins(): Int

    /**
     * Every pinned node id in the order the pin cap walks it: first the pins whose `peers` row is gone (a flood
     * `PeerRepository.sweepCap` already swept), then the rest, oldest pin first within each.
     */
    @Query(
        "SELECT nodeId FROM peer_pq_pins ORDER BY (CASE WHEN nodeId IN (SELECT nodeId FROM peers) THEN 1 ELSE 0 END), " +
            "pinnedAt ASC, nodeId ASC",
    )
    suspend fun pinsInEvictionOrder(): List<String>

    /** The frames held for [nodeIds], as (node id, signed bytes): what an eviction reads the frame ids from. */
    @Query("SELECT nodeId, signed FROM peer_pq_keys WHERE nodeId IN (:nodeIds)")
    suspend fun signedOf(nodeIds: Collection<String>): List<PqEvictedFrame>

    @Query("DELETE FROM peer_pq_pins WHERE nodeId IN (:nodeIds)")
    suspend fun deletePins(nodeIds: Collection<String>)

    @Query("SELECT * FROM peer_pq_keys WHERE nodeId = :nodeId")
    suspend fun keys(nodeId: String): PeerPqKeysEntity?

    /**
     * Keeps [nodeId]'s frame unless the row already holds one at [version] or later: the raw version only climbs, whatever
     * order copies arrive in. `ON CONFLICT DO UPDATE … WHERE`, as `PeerDao.recordProfile`.
     */
    @Suppress("LongParameterList") // one column each
    @Query(
        "INSERT INTO peer_pq_keys (nodeId, version, kemId, kemPub, signed, sig, storedAt) " +
            "VALUES (:nodeId, :version, :kemId, :kemPub, :signed, :sig, :storedAt) " +
            "ON CONFLICT(nodeId) DO UPDATE SET version = excluded.version, kemId = excluded.kemId, kemPub = excluded.kemPub, " +
            "signed = excluded.signed, sig = excluded.sig, storedAt = excluded.storedAt " +
            "WHERE excluded.version > peer_pq_keys.version",
    )
    suspend fun upsertKeys(
        nodeId: String,
        version: Long,
        kemId: Int,
        kemPub: ByteArray,
        signed: ByteArray,
        sig: ByteArray,
        storedAt: Long,
    )

    /** Every held frame's size and age, oldest first: what the pool's bound walks. The lengths are read without the bytes. */
    @Query("SELECT nodeId, length(signed) + length(sig) AS bytes, storedAt FROM peer_pq_keys ORDER BY storedAt ASC, nodeId ASC")
    suspend fun keySizesOldestFirst(): List<PqKeysSize>

    @Query("DELETE FROM peer_pq_keys WHERE nodeId IN (:nodeIds)")
    suspend fun deleteKeys(nodeIds: Collection<String>)

    /**
     * The peers whose stored profile carries [bit] (`CAP_PQ`) **or whose post-quantum key is pinned**, each with its `pqv`
     * and the version of the frame held for it: the want set's rows before its pure filter (`PqWants`). The pin half is the
     * stage 3 security review's: the send-side lock reads `peer_pq_pins`, so a peer row a full-row writer clobbered back to a
     * profile without the bit must still be asked for, or its DMs would park under the lock with no ask behind them.
     */
    @Query(
        "SELECT p.nodeId AS nodeId, p.pqv AS pqv, k.version AS held FROM peers p " +
            "LEFT JOIN peer_pq_keys k ON k.nodeId = p.nodeId " +
            "WHERE (p.capabilities & :bit) = :bit OR p.nodeId IN (SELECT nodeId FROM peer_pq_pins)",
    )
    suspend fun wantRows(bit: Long): List<PqWantRow>
}
