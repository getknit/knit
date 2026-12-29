package app.getknit.knit.data.ratchet

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query

/**
 * Ratchet-state queries. Unlike the carry store there is no convergence constraint here — this state is
 * strictly per-device — so retention sweeps are plain local GC. All quantities are tiny (sessions = DM
 * peers; epochs/skipped keys bounded by `RatchetRepository`'s caps). The session set's four tables (DB v48,
 * `SessionSetEntities.kt`) share this DAO, since a set session's receive rows are the root-tagged ones below.
 */
@Dao
@Suppress("TooManyFunctions") // small focused queries over the DM ratchet's tables; splitting would obscure
interface RatchetDao {
    // --- sessions ---

    @Query("SELECT * FROM ratchet_sessions WHERE peerId = :peerId")
    suspend fun session(peerId: String): RatchetSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(row: RatchetSessionEntity)

    @Query("SELECT peerId FROM ratchet_sessions")
    suspend fun sessionPeerIds(): List<String>

    @Query("DELETE FROM ratchet_sessions WHERE peerId = :peerId")
    suspend fun deleteSession(peerId: String)

    // --- our epoch keypairs ---

    @Query("SELECT priv FROM ratchet_local_epochs WHERE peerId = :peerId AND epoch = :epoch")
    suspend fun localEpochPriv(
        peerId: String,
        epoch: Int,
    ): ByteArray?

    // REPLACE, not IGNORE: epoch numbering restarts at 1 when a session reset re-initiates, so a
    // re-minted number can collide with a surviving dead-era row. The live era must win — keeping the
    // dead key makes every peer frame based on the fresh epoch fail its AEAD with nothing to see in the
    // header. The frames the old key could still have served are pre-reset ciphertext, already stranded
    // by the reset itself. A reset toward a post-quantum peer never collides (F1): it numbers past every
    // epoch held ([highestLocalEpoch]), since the root it replaces keeps draining.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLocalEpoch(row: RatchetLocalEpochEntity)

    // Newest = most recently MINTED, never the highest number. Epoch numbers restart on a session
    // reset, so a long-lived session banks high-numbered dead-era rows that outrank every live-era row
    // forever under numeric order — the sweep then keeps 16 dead keys and deletes each fresh epoch
    // within one cycle of minting it, wedging the pair in a reset-relapse loop (ADR 027). The epoch
    // tiebreak only orders rows minted in the same millisecond.
    @Query("SELECT * FROM ratchet_local_epochs WHERE peerId = :peerId ORDER BY createdAt DESC, epoch DESC")
    suspend fun localEpochsNewestFirst(peerId: String): List<RatchetLocalEpochEntity>

    // The lowest NUMBER held, deliberately not the oldest by mint time: a dead era's surviving rows (ADR 027)
    // only pull it down, which keeps the retired-base gate on the side of counting (ADR 2026-10.9wvr).
    @Query("SELECT MIN(epoch) FROM ratchet_local_epochs WHERE peerId = :peerId")
    suspend fun lowestLocalEpoch(peerId: String): Int?

    // The highest NUMBER held, whatever era minted it: a reset toward a post-quantum peer numbers its epochs past it (F1), so it
    // never re-mints a key some era's frames in flight are still sealed against (the pqxdh stage 3 crypto review).
    @Query("SELECT MAX(epoch) FROM ratchet_local_epochs WHERE peerId = :peerId")
    suspend fun highestLocalEpoch(peerId: String): Int?

    @Query("DELETE FROM ratchet_local_epochs WHERE peerId = :peerId AND epoch IN (:epochs)")
    suspend fun deleteLocalEpochs(
        peerId: String,
        epochs: List<Int>,
    )

    @Query("DELETE FROM ratchet_local_epochs WHERE peerId = :peerId")
    suspend fun deleteLocalEpochsFor(peerId: String)

    // --- inbound epoch chains ---

    // Every era's chain for the number: a reset restarts the peer's numbering, and each root reads only its own
    // (`rootTag`, ADR 2026-10.gcrd). At most a live root, a draining one and a late race loser's.
    @Query("SELECT * FROM ratchet_recv_epochs WHERE peerId = :peerId AND epoch = :epoch")
    suspend fun recvEpochs(
        peerId: String,
        epoch: Int,
    ): List<RatchetRecvEpochEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecvEpoch(row: RatchetRecvEpochEntity)

    @Query("DELETE FROM ratchet_recv_epochs WHERE lastUsedAt < :cutoff")
    suspend fun deleteRecvEpochsBefore(cutoff: Long): Int

    @Query("SELECT COUNT(*) FROM ratchet_recv_epochs WHERE peerId = :peerId AND rootTag = :rootTag")
    suspend fun countRecvEpochsOf(
        peerId: String,
        rootTag: Long,
    ): Int

    /** Drops the [n] least recently used chains under [peerId]'s root [rootTag]: the per-session bound (revision 33). */
    @Query(
        "DELETE FROM ratchet_recv_epochs WHERE (peerId, epoch, rootTag, ekFingerprint) IN " +
            "(SELECT peerId, epoch, rootTag, ekFingerprint FROM ratchet_recv_epochs WHERE peerId = :peerId " +
            "AND rootTag = :rootTag ORDER BY lastUsedAt ASC, epoch ASC LIMIT :n)",
    )
    suspend fun evictLeastUsedRecvEpochsOf(
        peerId: String,
        rootTag: Long,
        n: Int,
    )

    /**
     * A set session's chain for [epoch] under its root [rootTag] whose fingerprint is [ek] or the "any key" sentinel
     * (the session-set contract §4, revision 34), the exact match first.
     */
    @Query(
        "SELECT * FROM ratchet_recv_epochs WHERE peerId = :peerId AND epoch = :epoch AND rootTag = :rootTag " +
            "AND ekFingerprint IN (:ek, X'') ORDER BY ekFingerprint = X''",
    )
    suspend fun recvEpochsMatching(
        peerId: String,
        epoch: Int,
        rootTag: Long,
        ek: ByteArray,
    ): List<RatchetRecvEpochEntity>

    @Query("DELETE FROM ratchet_recv_epochs WHERE peerId = :peerId")
    suspend fun deleteRecvEpochsFor(peerId: String)

    /** [deleteRecvEpochsFor] but the chains of the one root [keepTag] names — a reclaim's purge (ADR 2026-10.4mjm). */
    @Query("DELETE FROM ratchet_recv_epochs WHERE peerId = :peerId AND rootTag != :keepTag")
    suspend fun deleteRecvEpochsForExcept(
        peerId: String,
        keepTag: Long,
    )

    // --- skipped message keys ---

    /** Every era's stored key for `(epoch, idx)`, as [recvEpochs]. */
    @Query("SELECT * FROM ratchet_skipped_keys WHERE peerId = :peerId AND epoch = :epoch AND idx = :idx")
    suspend fun skippedKeys(
        peerId: String,
        epoch: Int,
        idx: Int,
    ): List<RatchetSkippedKeyEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSkippedKeys(rows: List<RatchetSkippedKeyEntity>)

    /** As [recvEpochsMatching], for a stored key at `(epoch, idx)`: the exact fingerprint first, then the sentinel. */
    @Query(
        "SELECT * FROM ratchet_skipped_keys WHERE peerId = :peerId AND epoch = :epoch AND idx = :idx AND rootTag = :rootTag " +
            "AND ekFingerprint IN (:ek, X'') ORDER BY ekFingerprint = X''",
    )
    suspend fun skippedKeysMatching(
        peerId: String,
        epoch: Int,
        idx: Int,
        rootTag: Long,
        ek: ByteArray,
    ): List<RatchetSkippedKeyEntity>

    // One root's and one era's key only: another tag's key at the same (epoch, idx) belongs to another era's frame, and so
    // does another fingerprint's under the same tag (the session-set contract §4, revision 34). Classical keys all carry
    // the sentinel, so a classical open deletes exactly what it did before v48.
    @Query(
        "DELETE FROM ratchet_skipped_keys WHERE peerId = :peerId AND epoch = :epoch AND idx = :idx AND rootTag = :rootTag " +
            "AND ekFingerprint = :fingerprint",
    )
    suspend fun deleteSkippedKey(
        peerId: String,
        epoch: Int,
        idx: Int,
        rootTag: Long,
        fingerprint: ByteArray,
    )

    @Query("DELETE FROM ratchet_skipped_keys WHERE createdAt < :cutoff")
    suspend fun deleteSkippedKeysBefore(cutoff: Long): Int

    @Query("SELECT COUNT(*) FROM ratchet_skipped_keys")
    suspend fun countSkippedKeys(): Int

    @Query("SELECT COUNT(*) FROM ratchet_skipped_keys WHERE peerId = :peerId")
    suspend fun countSkippedKeysOf(peerId: String): Int

    @Query("SELECT COUNT(*) FROM ratchet_skipped_keys WHERE peerId = :peerId AND rootTag = :rootTag")
    suspend fun countSkippedKeysOf(
        peerId: String,
        rootTag: Long,
    ): Int

    /** Each peer's stored skipped keys, the most first: the table bound evicts from the largest peer (revision 33). */
    @Query("SELECT peerId, COUNT(*) AS n FROM ratchet_skipped_keys GROUP BY peerId ORDER BY n DESC, peerId")
    suspend fun skippedKeyCountsByPeer(): List<PeerKeyCount>

    /** Drops [peerId]'s [n] oldest skipped keys, by the whole key: the per-peer and table bounds' valve. */
    @Query(
        "DELETE FROM ratchet_skipped_keys WHERE (peerId, epoch, idx, rootTag, ekFingerprint) IN " +
            "(SELECT peerId, epoch, idx, rootTag, ekFingerprint FROM ratchet_skipped_keys WHERE peerId = :peerId " +
            "ORDER BY createdAt ASC, epoch ASC, idx ASC LIMIT :n)",
    )
    suspend fun evictOldestSkippedKeysOf(
        peerId: String,
        n: Int,
    )

    /** Drops the [n] oldest skipped keys under [peerId]'s root [rootTag]: the per-session bound's valve. */
    @Query(
        "DELETE FROM ratchet_skipped_keys WHERE (peerId, epoch, idx, rootTag, ekFingerprint) IN " +
            "(SELECT peerId, epoch, idx, rootTag, ekFingerprint FROM ratchet_skipped_keys WHERE peerId = :peerId " +
            "AND rootTag = :rootTag ORDER BY createdAt ASC, epoch ASC, idx ASC LIMIT :n)",
    )
    suspend fun evictOldestSkippedKeysOf(
        peerId: String,
        rootTag: Long,
        n: Int,
    )

    @Query("DELETE FROM ratchet_skipped_keys WHERE peerId = :peerId")
    suspend fun deleteSkippedKeysFor(peerId: String)

    /** [deleteSkippedKeysFor] but the keys of the one root [keepTag] names — a reclaim's purge (ADR 2026-10.4mjm). */
    @Query("DELETE FROM ratchet_skipped_keys WHERE peerId = :peerId AND rootTag != :keepTag")
    suspend fun deleteSkippedKeysForExcept(
        peerId: String,
        keepTag: Long,
    )

    // --- the session set (ADR 2026-12.p57z, contract §10; DB v48) ---

    @Query("SELECT * FROM ratchet_set_peers WHERE peerId = :peerId")
    suspend fun setPeer(peerId: String): SessionSetPeerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSetPeer(row: SessionSetPeerEntity)

    @Query("SELECT peerId FROM ratchet_set_peers")
    suspend fun setPeerIds(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSetRestored(rows: List<SessionSetRestoredEntity>)

    // A lost database key's marks (revision 176) never replace a mark already held: a restore's carries its state loss.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSetRestoredIfAbsent(rows: List<SessionSetRestoredEntity>)

    @Query("SELECT COUNT(*) FROM ratchet_set_restored WHERE peerId = :peerId AND restoredAt >= :since")
    suspend fun countSetRestored(
        peerId: String,
        since: Long,
    ): Int

    @Query("SELECT * FROM ratchet_set_restored WHERE peerId = :peerId AND restoredAt >= :since")
    suspend fun setRestored(
        peerId: String,
        since: Long,
    ): SessionSetRestoredEntity?

    // A restore's own marks alone (never a lost key's): the peers a restore's hold for `pqkeys` is rebuilt for at start.
    @Query("SELECT * FROM ratchet_set_restored WHERE restoredAt >= :since AND lostKey = 0")
    suspend fun restoreMarks(since: Long): List<SessionSetRestoredEntity>

    @Query("DELETE FROM ratchet_set_restored WHERE peerId = :peerId")
    suspend fun deleteSetRestored(peerId: String)

    @Query("DELETE FROM ratchet_set_restored WHERE restoredAt < :cutoff")
    suspend fun deleteSetRestoredBefore(cutoff: Long)

    @Query("UPDATE ratchet_set_peers SET resealGeneration = 0 WHERE peerId = :peerId AND resealGeneration = :generation")
    suspend fun clearResealGeneration(
        peerId: String,
        generation: Long,
    )

    @Query("DELETE FROM ratchet_set_peers WHERE peerId = :peerId")
    suspend fun deleteSetPeer(peerId: String)

    @Query("SELECT reAnswersOwed FROM ratchet_set_peers WHERE peerId = :peerId")
    suspend fun setReAnswersOwed(peerId: String): String?

    @Query("SELECT * FROM ratchet_set_peers WHERE reAnswersOwed != '[]'")
    suspend fun setPeersOwingReAnswers(): List<SessionSetPeerEntity>

    @Query("SELECT stampLast, stampLastClock, declFrameSession, declFrameId FROM ratchet_set_peers WHERE peerId = :peerId")
    suspend fun setStamp(peerId: String): SetStampRow?

    @Query("UPDATE ratchet_set_peers SET stampLast = :stampLast, stampLastClock = :stampLastClock WHERE peerId = :peerId")
    suspend fun updateSetStamp(
        peerId: String,
        stampLast: Long,
        stampLastClock: Long,
    )

    @Query("UPDATE ratchet_set_peers SET declFrameSession = :id, declFrameId = :frameId WHERE peerId = :peerId")
    suspend fun updateDeclarationFrame(
        peerId: String,
        id: ByteArray,
        frameId: String,
    )

    @Query("UPDATE ratchet_set_peers SET reAnswersOwed = :owed WHERE peerId = :peerId")
    suspend fun updateSetReAnswersOwed(
        peerId: String,
        owed: String,
    )

    @Query("SELECT * FROM ratchet_set_sessions WHERE peerId = :peerId ORDER BY position")
    suspend fun setSessions(peerId: String): List<SessionSetSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSetSessions(rows: List<SessionSetSessionEntity>)

    @Query("DELETE FROM ratchet_set_sessions WHERE peerId = :peerId AND sessionId = :sessionId")
    suspend fun deleteSetSession(
        peerId: String,
        sessionId: ByteArray,
    )

    @Query("DELETE FROM ratchet_set_sessions WHERE peerId = :peerId")
    suspend fun deleteSetSessionsFor(peerId: String)

    // In the order entries joined the list: the cap evicts the first (§7, revision 30).
    @Query("SELECT * FROM ratchet_set_dropped WHERE peerId = :peerId ORDER BY seq")
    suspend fun setDropped(peerId: String): List<SessionSetDroppedEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSetDropped(rows: List<SessionSetDroppedEntity>)

    @Query("DELETE FROM ratchet_set_dropped WHERE peerId = :peerId")
    suspend fun deleteSetDroppedFor(peerId: String)

    @Query("SELECT priv FROM ratchet_set_local_epochs WHERE peerId = :peerId AND sessionId = :sessionId AND epoch = :epoch")
    suspend fun setLocalEpochPriv(
        peerId: String,
        sessionId: ByteArray,
        epoch: Int,
    ): ByteArray?

    /** The session's last mint sequence (the order is per session, revision 34): the next insert takes one more. */
    @Query("SELECT MAX(mintSeq) FROM ratchet_set_local_epochs WHERE peerId = :peerId AND sessionId = :sessionId")
    suspend fun maxSetLocalEpochSeq(
        peerId: String,
        sessionId: ByteArray,
    ): Long?

    @Query("SELECT COUNT(*) FROM ratchet_set_sessions WHERE peerId = :peerId AND sessionId = :sessionId")
    suspend fun countSetSession(
        peerId: String,
        sessionId: ByteArray,
    ): Int

    // REPLACE, as [insertLocalEpoch]: a re-minted number's live key wins (ADR 027), with a fresh mint sequence and no
    // supersession stamp.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSetLocalEpoch(row: SessionSetLocalEpochEntity)

    // Newest = most recently minted on this phone, by the mint sequence (never the number, never the clock).
    @Query("SELECT * FROM ratchet_set_local_epochs WHERE peerId = :peerId ORDER BY mintSeq DESC")
    suspend fun setLocalEpochsNewestFirst(peerId: String): List<SessionSetLocalEpochEntity>

    /**
     * §2's supersession: every epoch of the session minted before [sealedAgainst] and not yet stamped takes [now]. A
     * [sealedAgainst] the session no longer holds makes the subquery null and stamps nothing.
     */
    @Query(
        "UPDATE ratchet_set_local_epochs SET supersededAt = :now " +
            "WHERE peerId = :peerId AND sessionId = :sessionId AND supersededAt IS NULL AND mintSeq < " +
            "(SELECT mintSeq FROM ratchet_set_local_epochs WHERE peerId = :peerId AND sessionId = :sessionId AND epoch = :sealedAgainst)",
    )
    suspend fun markSetLocalEpochsSuperseded(
        peerId: String,
        sessionId: ByteArray,
        sealedAgainst: Int,
        now: Long,
    )

    @Query("DELETE FROM ratchet_set_local_epochs WHERE peerId = :peerId AND sessionId = :sessionId AND epoch IN (:epochs)")
    suspend fun deleteSetLocalEpochs(
        peerId: String,
        sessionId: ByteArray,
        epochs: List<Int>,
    )

    @Query("DELETE FROM ratchet_set_local_epochs WHERE peerId = :peerId AND sessionId = :sessionId")
    suspend fun deleteSetLocalEpochsOf(
        peerId: String,
        sessionId: ByteArray,
    )

    @Query("DELETE FROM ratchet_set_local_epochs WHERE peerId = :peerId")
    suspend fun deleteSetLocalEpochsFor(peerId: String)

    /** Local epochs of a session no longer held: the session left the set, and its epochs go with it. */
    @Query(
        "DELETE FROM ratchet_set_local_epochs WHERE NOT EXISTS (SELECT 1 FROM ratchet_set_sessions s " +
            "WHERE s.peerId = ratchet_set_local_epochs.peerId AND s.sessionId = ratchet_set_local_epochs.sessionId)",
    )
    suspend fun deleteOrphanSetLocalEpochs(): Int

    /**
     * §10's entry: the receive chain at `peerBaseEpoch` under the current root is re-keyed from the sentinel to
     * `peerBasePub` (revision 24). A row already keyed by [fingerprint] wins (OR IGNORE): the sentinel row then stays and
     * ages out, and a lookup reads the exact one first.
     */
    @Query(
        "UPDATE OR IGNORE ratchet_recv_epochs SET ekFingerprint = :fingerprint " +
            "WHERE peerId = :peerId AND epoch = :epoch AND rootTag = :rootTag AND ekFingerprint = X''",
    )
    suspend fun stampRecvFingerprint(
        peerId: String,
        rootTag: Long,
        epoch: Int,
        fingerprint: ByteArray,
    )

    /** One root's receive chains, every epoch and fingerprint: a set session that left takes its own (revision 34). */
    @Query("DELETE FROM ratchet_recv_epochs WHERE peerId = :peerId AND rootTag = :rootTag")
    suspend fun deleteRecvEpochsForTag(
        peerId: String,
        rootTag: Long,
    )

    /** One root's skipped keys, every fingerprint, as [deleteRecvEpochsForTag]. */
    @Query("DELETE FROM ratchet_skipped_keys WHERE peerId = :peerId AND rootTag = :rootTag")
    suspend fun deleteSkippedKeysForTag(
        peerId: String,
        rootTag: Long,
    )
}

/** A peer and how many skipped keys it holds ([RatchetDao.skippedKeyCountsByPeer]). */
data class PeerKeyCount(
    val peerId: String,
    val n: Int,
)

/**
 * [RatchetDao.setStamp]'s row, what `storeSet` carries over: the stamp source's mark toward one set peer (revision 147),
 * each null before a draw, and our standing declaration's frame id (revisions 153 and 154), null before one.
 */
class SetStampRow(
    val stampLast: Long?,
    val stampLastClock: Long?,
    val declFrameSession: ByteArray? = null,
    val declFrameId: String? = null,
)
