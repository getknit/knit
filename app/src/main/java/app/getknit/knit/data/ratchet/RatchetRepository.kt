package app.getknit.knit.data.ratchet

import app.getknit.knit.data.ratchet.SessionSetRows.toDropped
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetStore
import app.getknit.knit.mesh.crypto.ratchet.SessionSetRecord
import app.getknit.knit.mesh.crypto.ratchet.SessionSetStore
import app.getknit.knit.mesh.crypto.ratchet.SetLocalEpochInfo
import app.getknit.knit.mesh.crypto.ratchet.StampMark
import app.getknit.knit.mesh.crypto.ratchet.set.LossCause
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId

/**
 * Room-backed [RatchetStore] and [SessionSetStore]. Pure row mapping plus the retention sweep; **no transactions
 * here** — the callers (via `RatchetSessions`) wrap `applyOpen`/`commitSend`/`storeSet` in the same
 * `db.withWriteTransaction` as the message row (the interface contract).
 *
 * The sweep is the forward-secrecy enforcement point (docs/FORWARD_SECRECY_RATCHET.md §"retention"):
 * what it deletes is what a later device compromise can no longer decrypt.
 */
@Suppress("TooManyFunctions") // the two seams' row operations over one DAO
class RatchetRepository(
    private val dao: RatchetDao,
    private val clock: () -> Long = System::currentTimeMillis,
) : RatchetStore,
    SessionSetStore {
    // The set's peers as last written or loaded ([setPeersNow]): added at [storeSet] (inside its transaction: a rollback leaves
    // it over-inclusive, the safe direction), removed by [dropSetPeerNow] only after a deletion committed, loaded once.
    private val setPeers: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet()

    @Volatile
    private var setPeersLoaded = false

    override fun setPeersNow(): Set<String>? = setPeers.takeIf { setPeersLoaded }

    override suspend fun loadSetPeersNow() {
        setPeers.addAll(dao.setPeerIds())
        setPeersLoaded = true
    }

    override fun dropSetPeerNow(peerId: String) {
        setPeers.remove(peerId)
    }

    override suspend fun session(peerId: String): RatchetEngine.SessionState? = dao.session(peerId)?.toState()

    override suspend fun sessionPeerIds(): List<String> = dao.sessionPeerIds()

    override suspend fun upsertSession(state: RatchetEngine.SessionState) {
        dao.upsertSession(state.toEntity(clock()))
    }

    override suspend fun localEpochPriv(
        peerId: String,
        epoch: Int,
    ): ByteArray? = dao.localEpochPriv(peerId, epoch)

    override suspend fun lowestLocalEpoch(peerId: String): Int? = dao.lowestLocalEpoch(peerId)

    override suspend fun highestLocalEpoch(peerId: String): Int? = dao.highestLocalEpoch(peerId)

    override suspend fun recvEpochs(
        peerId: String,
        epoch: Int,
    ): List<RatchetEngine.RecvEpoch> =
        dao.recvEpochs(peerId, epoch).map {
            RatchetEngine.RecvEpoch(
                epoch = it.epoch,
                rootTag = it.rootTag,
                chainKey = it.chainKey,
                next = it.next,
                lastUsedAt = it.lastUsedAt,
                ekFingerprint = it.ekFingerprint,
            )
        }

    override suspend fun skippedKeys(
        peerId: String,
        epoch: Int,
        idx: Int,
    ): List<RatchetEngine.SkippedKey> =
        dao.skippedKeys(peerId, epoch, idx).map {
            RatchetEngine.SkippedKey(
                epoch = it.epoch,
                rootTag = it.rootTag,
                idx = it.idx,
                msgKey = it.msgKey,
                createdAt = it.createdAt,
                ekFingerprint = it.ekFingerprint,
            )
        }

    override suspend fun applyOpen(
        peerId: String,
        delta: RatchetEngine.OpenDelta,
        headerSe: Int,
        headerN: Int,
    ) {
        if (delta.purgePeerRecvState) {
            val keep = delta.keepRecvTag
            if (keep == null) {
                dao.deleteRecvEpochsFor(peerId)
                dao.deleteSkippedKeysFor(peerId)
            } else {
                dao.deleteRecvEpochsForExcept(peerId, keep)
                dao.deleteSkippedKeysForExcept(peerId, keep)
            }
        }
        dao.upsertSession(delta.session.toEntity(clock()))
        writeReceiveState(peerId, delta, headerSe, headerN)
    }

    /**
     * The receive half of an open, shared by [applyOpen] and [applySetOpen]: the receive-chain upsert, the skipped-key
     * inserts, the consumed key's delete (its root tag and fingerprint, revision 34), then the storage bounds.
     */
    private suspend fun writeReceiveState(
        peerId: String,
        delta: RatchetEngine.OpenDelta,
        headerSe: Int,
        headerN: Int,
    ) {
        delta.recvEpoch?.let {
            dao.upsertRecvEpoch(
                RatchetRecvEpochEntity(
                    peerId = peerId,
                    epoch = it.epoch,
                    rootTag = it.rootTag,
                    chainKey = it.chainKey,
                    next = it.next,
                    lastUsedAt = it.lastUsedAt,
                    ekFingerprint = it.ekFingerprint,
                ),
            )
        }
        if (delta.skippedInserts.isNotEmpty()) {
            dao.insertSkippedKeys(
                delta.skippedInserts.map {
                    RatchetSkippedKeyEntity(
                        peerId = peerId,
                        epoch = it.epoch,
                        idx = it.idx,
                        rootTag = it.rootTag,
                        msgKey = it.msgKey,
                        createdAt = it.createdAt,
                        ekFingerprint = it.ekFingerprint,
                    )
                },
            )
        }
        delta.consumedSkippedTag?.let {
            dao.deleteSkippedKey(peerId, headerSe, headerN, rootTag = it, fingerprint = delta.consumedSkippedFingerprint)
        }
        val touched = listOfNotNull(delta.recvEpoch?.rootTag) + delta.skippedInserts.map { it.rootTag }
        if (touched.isNotEmpty()) boundReceiveState(peerId, touched.toSet())
    }

    /**
     * The storage bounds as rows are stored (session-set contract §2, revisions 33 and 35), for set and classical rows
     * alike since they share the tables. A "session" here is a root tag: per tag, at most [MAX_SKIPPED_KEYS_PER_SESSION]
     * skipped keys (oldest first) and [MAX_RECV_EPOCHS_PER_SESSION] receive chains (least recently used first); per peer
     * at most [MAX_SKIPPED_KEYS_PER_PEER] skipped keys (oldest first). Each is at or above the shared floor, so an honest
     * session never loses a key or chain to them; they act only on a peer that sends more than an honest one can.
     */
    private suspend fun boundReceiveState(
        peerId: String,
        tags: Set<Long>,
    ) {
        for (tag in tags) {
            val keys = dao.countSkippedKeysOf(peerId, tag) - MAX_SKIPPED_KEYS_PER_SESSION
            if (keys > 0) dao.evictOldestSkippedKeysOf(peerId, tag, keys)
            val chains = dao.countRecvEpochsOf(peerId, tag) - MAX_RECV_EPOCHS_PER_SESSION
            if (chains > 0) dao.evictLeastUsedRecvEpochsOf(peerId, tag, chains)
        }
        val keys = dao.countSkippedKeysOf(peerId) - MAX_SKIPPED_KEYS_PER_PEER
        if (keys > 0) dao.evictOldestSkippedKeysOf(peerId, keys)
    }

    /**
     * The table's bound at the sweep (revision 33): past [MAX_SKIPPED_KEYS], the largest peers are levelled down, each
     * losing its oldest keys, so a flooding peer pays first and a peer within the per-peer bound loses keys only while
     * it is among the largest. The level is computed once from the counts (it may take a few keys more than the excess).
     */
    private suspend fun boundSkippedKeysTable() {
        val excess = dao.countSkippedKeys() - MAX_SKIPPED_KEYS
        if (excess <= 0) return
        val counts = dao.skippedKeyCountsByPeer()
        var k = 1
        var sum = counts[0].n
        while (k < counts.size && sum - k * counts[k].n < excess) {
            sum += counts[k].n
            k++
        }
        val level = maxOf(0, (sum - excess) / k)
        counts.take(k).forEach { if (it.n > level) dao.evictOldestSkippedKeysOf(it.peerId, it.n - level) }
    }

    override suspend fun commitSend(
        state: RatchetEngine.SessionState,
        newLocalEpoch: RatchetEngine.LocalEpoch?,
    ) {
        dao.upsertSession(state.toEntity(clock()))
        newLocalEpoch?.let {
            dao.insertLocalEpoch(
                RatchetLocalEpochEntity(peerId = state.peerId, epoch = it.epoch, priv = it.priv, pub = it.pub, createdAt = it.createdAt),
            )
        }
    }

    override suspend fun purgePeerRecvState(peerId: String) {
        dao.deleteRecvEpochsFor(peerId)
        dao.deleteSkippedKeysFor(peerId)
    }

    override suspend fun debugLocalEpochs(peerId: String): List<Pair<Int, Long>> =
        dao.localEpochsNewestFirst(peerId).map { it.epoch to it.createdAt } // most recently minted first

    override suspend fun deletePeer(peerId: String) {
        dao.deleteSession(peerId)
        dao.deleteLocalEpochsFor(peerId)
        dao.deleteRecvEpochsFor(peerId)
        dao.deleteSkippedKeysFor(peerId)
        dao.deleteSetPeer(peerId)
        dao.deleteSetSessionsFor(peerId)
        dao.deleteSetDroppedFor(peerId)
        dao.deleteSetLocalEpochsFor(peerId)
        dao.deleteSetRestored(peerId)
    }

    override suspend fun sweep(now: Long) {
        dao.deleteSkippedKeysBefore(now - SKIPPED_TTL_MS)
        boundSkippedKeysTable()
        dao.deleteRecvEpochsBefore(now - RECV_EPOCH_TTL_MS)
        dao.sessionPeerIds().forEach { peerId -> sweepLocalEpochs(peerId, now) }
        sweepSetLocalEpochs(now)
        dao.deleteSetRestoredBefore(now - LOCAL_EPOCH_HARD_TTL_MS)
    }

    // --- the session set (SessionSetStore; ADR 2026-12.p57z, contract §10) ---

    override suspend fun setPeerIds(): List<String> = dao.setPeerIds()

    override suspend fun loadSet(peerId: String): SessionSetRecord? {
        val peer = dao.setPeer(peerId) ?: return null
        return SessionSetRows.record(peer, dao.setSessions(peerId), dao.setDropped(peerId))
    }

    override suspend fun owedDeclaration(peerId: String): LossCause? = dao.setPeer(peerId)?.owedDeclaration?.let(LossCause::valueOf)

    override suspend fun storeSet(
        peerId: String,
        record: SessionSetRecord,
        newLocalEpochs: Map<SessionId, List<RatchetEngine.LocalEpoch>>,
    ) {
        val sessions = record.set.sessions
        val held = sessions.map { it.id }.toSet()
        require(held.size == sessions.size && held == record.keys.keys) { "the keys must name exactly the held sessions" }
        require(newLocalEpochs.keys.all { it in held }) { "a new local epoch must name a held session" }
        val now = clock()
        // Tags from the stored roots, never the nullable `Session.rootTag`: the rows a session owns are its root's.
        val keptTags =
            record.keys.values
                .map { RatchetCrypto.rootTag(it.root) }
                .toSet()
        for (gone in dao.setSessions(peerId).filter { SessionId.of(it.sessionId) !in held }) {
            // A dropped session takes everything it owns (revision 34): its keys, its local epochs, and its root's
            // receive chains and skipped keys under every fingerprint. Only its id stays, in the dropped list.
            dao.deleteSetSession(peerId, gone.sessionId)
            dao.deleteSetLocalEpochsOf(peerId, gone.sessionId)
            val tag = RatchetCrypto.rootTag(gone.root)
            if (tag !in keptTags) {
                dao.deleteRecvEpochsForTag(peerId, tag)
                dao.deleteSkippedKeysForTag(peerId, tag)
            }
        }
        dao.upsertSetSessions(
            sessions.mapIndexed { i, s -> SessionSetRows.sessionRow(peerId, i, s, record.keys.getValue(s.id), now) },
        )
        // The dropped list changes far less often than the rest; rewrite it, in its order, only when it did.
        if (dao.setDropped(peerId).map { it.toDropped() } != record.set.dropped) {
            dao.deleteSetDroppedFor(peerId)
            dao.insertSetDropped(record.set.dropped.mapIndexed { i, d -> SessionSetRows.droppedRow(peerId, i, d) })
        }
        // The owed sealed-again ✓✓ ids are the pacer's, not the record's: carried over as they are (revision 68 §4).
        val owed = dao.setReAnswersOwed(peerId) ?: SessionSetRows.EMPTY_IDS
        // So is the stamp source's mark (revision 147): written by the seal's own unit ([storeStampMark]), never here.
        val stamp = dao.setStamp(peerId)
        dao.upsertSetPeer(SessionSetRows.peerRow(peerId, record, now, owed, stamp))
        setPeers.add(peerId)
        newLocalEpochs.forEach { (sessionId, epochs) -> insertEpochs(peerId, sessionId, epochs) }
    }

    override suspend fun applySetOpen(
        peerId: String,
        delta: RatchetEngine.OpenDelta,
        headerSe: Int,
        headerN: Int,
    ) = writeReceiveState(peerId, delta, headerSe, headerN)

    override suspend fun classicalLocalEpochs(peerId: String): List<RatchetEngine.LocalEpoch> =
        dao.localEpochsNewestFirst(peerId).map { RatchetEngine.LocalEpoch(it.epoch, it.priv, it.pub, it.createdAt) }

    override suspend fun markRestored(
        peerIds: Collection<String>,
        now: Long,
        answered: Map<String, List<SessionId>>,
    ) = dao.insertSetRestored(
        (peerIds + answered.keys).distinct().map { peer ->
            SessionSetRestoredEntity(peer, now, packed(answered[peer]))
        },
    )

    override suspend fun markAnswered(
        answered: Map<String, List<SessionId>>,
        now: Long,
    ) = dao.insertSetRestoredIfAbsent(
        answered.filterValues { it.isNotEmpty() }.map { (peer, ids) ->
            SessionSetRestoredEntity(peer, now, packed(ids), lostKey = true)
        },
    )

    /** [aliases] concatenated, 16 bytes each, as `ratchet_set_restored.answered` keeps them; null for none. */
    private fun packed(aliases: List<SessionId>?): ByteArray? =
        aliases?.takeIf { it.isNotEmpty() }?.fold(ByteArray(0)) { acc, id -> acc + id.toByteArray() }

    override suspend fun restoredAnswered(
        peerId: String,
        now: Long,
    ): List<SessionId> {
        val packed = dao.setRestored(peerId, now - LOCAL_EPOCH_HARD_TTL_MS)?.answered ?: return emptyList()
        if (packed.size % SessionId.SIZE != 0) return emptyList()
        return (0 until packed.size / SessionId.SIZE).map {
            SessionId.of(
                packed.copyOfRange(it * SessionId.SIZE, (it + 1) * SessionId.SIZE),
            )
        }
    }

    override suspend fun restoredMark(
        peerId: String,
        now: Long,
    ): Boolean = dao.countSetRestored(peerId, now - LOCAL_EPOCH_HARD_TTL_MS) > 0

    override suspend fun restoreMarkedPeers(now: Long): List<String> = dao.restoreMarks(now - LOCAL_EPOCH_HARD_TTL_MS).map { it.peerId }

    override suspend fun lostKeyMark(
        peerId: String,
        now: Long,
    ): Boolean = dao.setRestored(peerId, now - LOCAL_EPOCH_HARD_TTL_MS)?.lostKey == true

    override suspend fun clearRestored(peerId: String) = dao.deleteSetRestored(peerId)

    override suspend fun clearResealGeneration(
        peerId: String,
        generation: Long,
    ) = dao.clearResealGeneration(peerId, generation)

    override suspend fun stampMark(peerId: String): StampMark? {
        val row = dao.setStamp(peerId) ?: return null
        val last = row.stampLast ?: return null
        return StampMark(last, row.stampLastClock ?: last)
    }

    override suspend fun storeStampMark(
        peerId: String,
        mark: StampMark,
    ) = dao.updateSetStamp(peerId, mark.last, mark.lastClock)

    override suspend fun declarationFrame(
        peerId: String,
        id: SessionId,
    ): String? {
        val row = dao.setStamp(peerId) ?: return null
        return row.declFrameId?.takeIf { row.declFrameSession?.contentEquals(id.toByteArray()) == true }
    }

    override suspend fun storeDeclarationFrame(
        peerId: String,
        id: SessionId,
        frameId: String,
    ) = dao.updateDeclarationFrame(peerId, id.toByteArray(), frameId)

    override suspend fun reAnswersOwed(): Map<String, List<String>> =
        dao.setPeersOwingReAnswers().associate { it.peerId to SessionSetRows.decodeIds(it.reAnswersOwed) }

    override suspend fun storeReAnswersOwed(
        peerId: String,
        ids: List<String>,
    ) = dao.updateSetReAnswersOwed(peerId, SessionSetRows.encodeIds(ids))

    override suspend fun setLocalEpochPriv(
        peerId: String,
        sessionId: SessionId,
        epoch: Int,
    ): ByteArray? = dao.setLocalEpochPriv(peerId, sessionId.toByteArray(), epoch)

    override suspend fun insertSetLocalEpoch(
        peerId: String,
        sessionId: SessionId,
        epoch: RatchetEngine.LocalEpoch,
    ) = insertEpochs(peerId, sessionId, listOf(epoch))

    override suspend fun insertSetLocalEpochs(
        peerId: String,
        sessionId: SessionId,
        epochs: List<RatchetEngine.LocalEpoch>,
    ) = insertEpochs(peerId, sessionId, epochs.sortedWith(compareBy({ it.createdAt }, { it.epoch })))

    /** Inserts [epochs] in the given order, each taking the session's next mint sequence (revision 34). */
    private suspend fun insertEpochs(
        peerId: String,
        sessionId: SessionId,
        epochs: List<RatchetEngine.LocalEpoch>,
    ) {
        if (epochs.isEmpty()) return
        val sid = sessionId.toByteArray()
        require(dao.countSetSession(peerId, sid) == 1) { "a local epoch must name a held session" }
        var seq = dao.maxSetLocalEpochSeq(peerId, sid) ?: 0L
        for (e in epochs) {
            seq++
            dao.insertSetLocalEpoch(
                SessionSetLocalEpochEntity(
                    peerId = peerId,
                    sessionId = sid,
                    epoch = e.epoch,
                    priv = e.priv,
                    pub = e.pub,
                    createdAt = e.createdAt,
                    mintSeq = seq,
                    supersededAt = null,
                ),
            )
        }
    }

    override suspend fun recvEpochsMatching(
        peerId: String,
        epoch: Int,
        rootTag: Long,
        ek: ByteArray,
    ): List<RatchetEngine.RecvEpoch> =
        dao.recvEpochsMatching(peerId, epoch, rootTag, ek).map {
            RatchetEngine.RecvEpoch(it.epoch, it.rootTag, it.chainKey, it.next, it.lastUsedAt, it.ekFingerprint)
        }

    override suspend fun skippedKeysMatching(
        peerId: String,
        epoch: Int,
        idx: Int,
        rootTag: Long,
        ek: ByteArray,
    ): List<RatchetEngine.SkippedKey> =
        dao.skippedKeysMatching(peerId, epoch, idx, rootTag, ek).map {
            RatchetEngine.SkippedKey(it.epoch, it.rootTag, it.idx, it.msgKey, it.createdAt, it.ekFingerprint)
        }

    override suspend fun markSetLocalEpochsSuperseded(
        peerId: String,
        sessionId: SessionId,
        sealedAgainst: Int,
        now: Long,
    ) = dao.markSetLocalEpochsSuperseded(peerId, sessionId.toByteArray(), sealedAgainst, now)

    override suspend fun stampRecvFingerprint(
        peerId: String,
        rootTag: Long,
        epoch: Int,
        fingerprint: ByteArray,
    ) = dao.stampRecvFingerprint(peerId, rootTag, epoch, fingerprint)

    override suspend fun debugSetLocalEpochs(peerId: String): List<SetLocalEpochInfo> =
        dao.setLocalEpochsNewestFirst(peerId).map { SetLocalEpochInfo(SessionId.of(it.sessionId), it.epoch, it.createdAt, it.supersededAt) }

    /**
     * Retires our own epoch privs of every set session (contract §2, revisions 21 and 23) — the set's PFS window. Per
     * session, ranked by this phone's mint order ([SessionSetLocalEpochEntity.mintSeq]), the newest
     * [KEEP_NEWEST_LOCAL_EPOCHS] always survive. Any other epoch retires when:
     *
     * - it is past the session's cap of [MAX_LOCAL_EPOCHS], or
     * - [LOCAL_EPOCH_HARD_TTL_MS] has passed since its mint (the forward-secrecy bound, revision 23), or
     * - [LOCAL_EPOCH_RETIRE_MS] has passed since its supersession: the first frame opened here that was sealed against
     *   a newer epoch of the same session ([markSetLocalEpochsSuperseded]). The peer seals against an epoch only until
     *   it moves to a newer one, so every frame sealed against it predates that, and the 48 h re-serve window ends
     *   before it goes. Counted from the mint, as the classical rule still does (#397), a frame sealed after a silence
     *   longer than 48 h and delivered late found its epoch gone (iOS's seed 196).
     *
     * There is no counterpart to the classical acked-past rule or to F3's pause while a previous root drains: each
     * session ages its own epochs. The epochs of a session no longer held go first, whatever their age.
     */
    private suspend fun sweepSetLocalEpochs(now: Long) {
        dao.deleteOrphanSetLocalEpochs()
        for (peerId in dao.setPeerIds()) {
            dao
                .setLocalEpochsNewestFirst(peerId)
                .groupBy { SessionId.of(it.sessionId) }
                .forEach { (sessionId, newestFirst) ->
                    val retire =
                        newestFirst
                            .drop(KEEP_NEWEST_LOCAL_EPOCHS)
                            .filterIndexed { droppedIndex, row ->
                                val overCap = KEEP_NEWEST_LOCAL_EPOCHS + droppedIndex >= MAX_LOCAL_EPOCHS
                                val hardExpired = now - row.createdAt >= LOCAL_EPOCH_HARD_TTL_MS
                                val superseded = row.supersededAt?.let { now - it >= LOCAL_EPOCH_RETIRE_MS } == true
                                overCap || hardExpired || superseded
                            }.map { it.epoch }
                    if (retire.isNotEmpty()) dao.deleteSetLocalEpochs(peerId, sessionId.toByteArray(), retire)
                }
        }
    }

    /**
     * Retires our own epoch privs for [peerId] — **the PFS window**. An epoch is deletable once it is
     * superseded and the peer has sealed against a newer one ([RatchetEngine.SessionState.highestPeAcked])
     * and 48 h have passed (late custody re-serves based on it are done), or unconditionally past the
     * 30-day hard TTL / the 16-per-peer cap. The newest [KEEP_NEWEST_LOCAL_EPOCHS] always survive so an
     * in-flight peer epoch based on a recent one keeps decrypting.
     *
     * "Newest" is by **mint time**, not epoch number (the DAO orders by `createdAt`): a session reset
     * restarts numbering at 1, and ranking numerically let a long-lived session's dead-era rows outrank
     * every live-era row — the cap then deleted each fresh epoch within one sweep cycle and the pair
     * relapsed into undecryptability on the reset floor's cadence, forever (ADR 027).
     *
     * While a replaced root drains (`prevRoot`, `prevRootExpiresAt` past [now]) the acked-past rule retires nothing. The
     * peer's acks are on the new root and say nothing of the old one, whose frames custody and the spool still re-serve:
     * a quiet pair's one epoch, minted two days before the re-root, met "48 h old and acked past" an hour after it and
     * took the peer's last frame on the old root with it (the stage 3 lab, F3). The pause costs the live root nothing:
     * every epoch it minted is younger than the drain (both stamps are this phone's clock), so none of its own could
     * meet the 48 h rule yet. The 16-row cap and the 30-day TTL still apply.
     */
    private suspend fun sweepLocalEpochs(
        peerId: String,
        now: Long,
    ) {
        val session = dao.session(peerId)
        val draining = session?.prevRoot != null && session.prevRootExpiresAt > now
        val acked = session?.highestPeAcked ?: 0
        val epochs = dao.localEpochsNewestFirst(peerId)
        val retire =
            epochs
                .drop(KEEP_NEWEST_LOCAL_EPOCHS)
                .filterIndexed { droppedIndex, row ->
                    val overCap = KEEP_NEWEST_LOCAL_EPOCHS + droppedIndex >= MAX_LOCAL_EPOCHS
                    val hardExpired = now - row.createdAt >= LOCAL_EPOCH_HARD_TTL_MS
                    val retired = !draining && row.epoch < acked && now - row.createdAt >= LOCAL_EPOCH_RETIRE_MS
                    overCap || hardExpired || retired
                }.map { it.epoch }
        if (retire.isNotEmpty()) dao.deleteLocalEpochs(peerId, retire)
    }

    private fun RatchetSessionEntity.toState(): RatchetEngine.SessionState =
        RatchetEngine.SessionState(
            peerId = peerId,
            confirmed = confirmed,
            weAreInitiator = weAreInitiator,
            root = root,
            prevRoot = prevRoot,
            prevRootWeAreInitiator = prevRootWeAreInitiator,
            prevRootExpiresAt = prevRootExpiresAt,
            prevRootOwnInitAt = prevRootOwnInitAt,
            establishedAt = establishedAt,
            initEphPub = initEphPub,
            initPkid = initPkid,
            peerInitEphPub = peerInitEphPub,
            peerBasePub = peerBasePub,
            peerBaseEpoch = peerBaseEpoch,
            sendEpoch = sendEpoch,
            sendEpochPub = sendEpochPub,
            sendChainKey = sendChainKey,
            sendCount = sendCount,
            sendEpochStartedAt = sendEpochStartedAt,
            sendEpochBaseEpoch = sendEpochBaseEpoch,
            sendEpochExport = sendEpochExport,
            highestPeAcked = highestPeAcked,
            lastResetSentAt = lastResetSentAt,
            rootIsPq = rootIsPq,
            prevRootIsPq = prevRootIsPq,
            initKpkid = initKpkid,
            initKct = initKct,
            lastUnreadableResetAt = lastUnreadableResetAt,
        )

    private fun RatchetEngine.SessionState.toEntity(now: Long): RatchetSessionEntity =
        RatchetSessionEntity(
            peerId = peerId,
            confirmed = confirmed,
            weAreInitiator = weAreInitiator,
            root = root,
            prevRoot = prevRoot,
            prevRootWeAreInitiator = prevRootWeAreInitiator,
            prevRootExpiresAt = prevRootExpiresAt,
            prevRootOwnInitAt = prevRootOwnInitAt,
            establishedAt = establishedAt,
            initEphPub = initEphPub,
            initPkid = initPkid,
            peerInitEphPub = peerInitEphPub,
            peerBasePub = peerBasePub,
            peerBaseEpoch = peerBaseEpoch,
            sendEpoch = sendEpoch,
            sendEpochPub = sendEpochPub,
            sendChainKey = sendChainKey,
            sendCount = sendCount,
            sendEpochStartedAt = sendEpochStartedAt,
            sendEpochBaseEpoch = sendEpochBaseEpoch,
            sendEpochExport = sendEpochExport,
            highestPeAcked = highestPeAcked,
            lastResetSentAt = lastResetSentAt,
            updatedAt = now,
            rootIsPq = rootIsPq,
            prevRootIsPq = prevRootIsPq,
            initKpkid = initKpkid,
            initKct = initKct,
            lastUnreadableResetAt = lastUnreadableResetAt,
        )

    companion object {
        /** Skipped-key + recv-epoch retention: 2x the 24 h custody TTL (late re-serves + skew margin). */
        const val SKIPPED_TTL_MS = 48 * 60 * 60_000L
        const val RECV_EPOCH_TTL_MS = 48 * 60 * 60_000L

        /**
         * The skipped-key and receive-chain bounds (session-set contract §2, revisions 33 and 35), a DoS bound, never a
         * correctness one: no honest session leaves more than 600 skipped keys or 1,024 receive chains within 48 h
         * (a relay scope's 400 frames plus custody's 200 more, each able to arrive after a later frame; `MAX_EPOCH_JUMP`).
         * Per peer, the cap of 4 sessions at 600 each. The table bound sits above one peer's so a single peer with four
         * full honest sessions keeps them all, with room for the rest; past it the largest peer pays first.
         */
        const val MAX_SKIPPED_KEYS_PER_SESSION = 600
        const val MAX_SKIPPED_KEYS_PER_PEER = 2_400
        const val MAX_SKIPPED_KEYS = 4_000
        const val MAX_RECV_EPOCHS_PER_SESSION = 1_024

        /**
         * Local-epoch retention (docs/FORWARD_SECRECY_RATCHET.md §10). For a classical pair the cap is per peer and the
         * 48 h runs from the mint; for a set session the cap is per session and the 48 h runs from its supersession
         * (session-set contract §2). The hard TTL runs from the mint for both.
         */
        const val KEEP_NEWEST_LOCAL_EPOCHS = 3
        const val MAX_LOCAL_EPOCHS = 16
        const val LOCAL_EPOCH_RETIRE_MS = 48 * 60 * 60_000L
        const val LOCAL_EPOCH_HARD_TTL_MS = 30L * 24 * 60 * 60_000L
    }
}
