package app.getknit.knit.data.ratchet

import app.getknit.knit.mesh.crypto.ratchet.SessionKeys
import app.getknit.knit.mesh.crypto.ratchet.SessionSetRecord
import app.getknit.knit.mesh.crypto.ratchet.set.DropReason
import app.getknit.knit.mesh.crypto.ratchet.set.DroppedId
import app.getknit.knit.mesh.crypto.ratchet.set.FrameStamp
import app.getknit.knit.mesh.crypto.ratchet.set.IdStamp
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.LossCause
import app.getknit.knit.mesh.crypto.ratchet.set.PeerSessions
import app.getknit.knit.mesh.crypto.ratchet.set.Prekeys
import app.getknit.knit.mesh.crypto.ratchet.set.ResealRefund
import app.getknit.knit.mesh.crypto.ratchet.set.Session
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionSetPolicy
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Row mapping for the session set's tables (`SessionSetEntities.kt`), field for field, so a [SessionSetRecord] survives
 * a store and a load unchanged (contract §10, revision 31). The bounded lists of `ratchet_set_peers` are JSON text (no
 * Room converter, the `GroupEntity.members` pattern). Only `RatchetRepository` writes these rows, so a decode reads its
 * own writes.
 */
internal object SessionSetRows {
    @Serializable
    private data class FrameStampJson(
        @SerialName("f") val frameId: Long,
        val at: Long,
    )

    @Serializable
    private data class IdStampJson(
        val id: String,
        val at: Long,
    )

    private val json = Json
    private val longs = ListSerializer(Long.serializer())
    private val frameStamps = ListSerializer(FrameStampJson.serializer())
    private val idStamps = ListSerializer(IdStampJson.serializer())

    fun peerRow(
        peerId: String,
        record: SessionSetRecord,
        now: Long,
        reAnswersOwed: String = EMPTY_IDS,
        stamp: SetStampRow? = null,
    ): SessionSetPeerEntity {
        val set = record.set
        return SessionSetPeerEntity(
            peerId = peerId,
            enteredAt = record.enteredAt,
            lossDeclaredAt = set.lossDeclaredAt,
            declared = set.declared?.toByteArray(),
            declaredSentAt = set.declaredSentAt,
            stateLost = set.stateLost,
            owedDeclaration = set.owedDeclaration?.name,
            resealAt = set.resealAt,
            resealDueAt = set.resealDueAt ?: NO_DUE_TIME,
            retryAt = set.retryAt,
            undecryptable = json.encodeToString(longs, set.undecryptable),
            lockRefusals = json.encodeToString(frameStamps, set.lockRefusals.map { FrameStampJson(it.frameId, it.at) }),
            lockRefusedIds = json.encodeToString(idStamps, set.lockRefusedIds.map { IdStampJson(it.id.toString(), it.at) }),
            lockResealedIds = json.encodeToString(idStamps, set.lockResealedIds.map { IdStampJson(it.id.toString(), it.at) }),
            updatedAt = now,
            resealGeneration = record.resealGeneration,
            openSeq = set.openSeq,
            pendingRefund = set.pendingRefund != null,
            pendingRefundTag = set.pendingRefund?.lossSessionTag,
            pendingRefundAt = set.pendingRefund?.recordedAt,
            reAnswersOwed = reAnswersOwed,
            stampLast = stamp?.stampLast,
            stampLastClock = stamp?.stampLastClock,
            declFrameSession = stamp?.declFrameSession,
            declFrameId = stamp?.declFrameId,
        )
    }

    /** The `resealDeferred` column's value for no due time (revision 167: the column holds the re-seal's due time). */
    const val NO_DUE_TIME = 0L

    /**
     * A row written before revision 167 held 1 for "a loss's re-seal waits for its minute's end": that run is due exactly a
     * minute after its stamp. Every other value but [NO_DUE_TIME] is the due time itself (this phone's clock, never 0 or 1).
     */
    private const val LEGACY_DEFERRED = 1L

    private fun dueTimeOf(peer: SessionSetPeerEntity): Long? =
        when (peer.resealDueAt) {
            NO_DUE_TIME -> null
            LEGACY_DEFERRED -> peer.resealAt?.plus(SessionSetPolicy.RESEAL_MIN_INTERVAL_MS)
            else -> peer.resealDueAt
        }

    /** `reAnswersOwed`'s encoding: a JSON list of frame ids. */
    fun encodeIds(ids: List<String>): String = json.encodeToString(strings, ids)

    fun decodeIds(text: String): List<String> = json.decodeFromString(strings, text)

    const val EMPTY_IDS = "[]"
    private val strings = ListSerializer(String.serializer())

    fun record(
        peer: SessionSetPeerEntity,
        sessions: List<SessionSetSessionEntity>,
        dropped: List<SessionSetDroppedEntity>,
    ): SessionSetRecord =
        SessionSetRecord(
            set =
                PeerSessions(
                    sessions = sessions.map { it.toSession() },
                    dropped = dropped.map { it.toDropped() },
                    undecryptable = json.decodeFromString(longs, peer.undecryptable),
                    lossDeclaredAt = peer.lossDeclaredAt,
                    declared = peer.declared?.let(SessionId::of),
                    lockRefusals = json.decodeFromString(frameStamps, peer.lockRefusals).map { FrameStamp(it.frameId, it.at) },
                    lockRefusedIds = json.decodeFromString(idStamps, peer.lockRefusedIds).map { IdStamp(SessionId.fromHex(it.id), it.at) },
                    lockResealedIds =
                        json
                            .decodeFromString(
                                idStamps,
                                peer.lockResealedIds,
                            ).map { IdStamp(SessionId.fromHex(it.id), it.at) },
                    resealAt = peer.resealAt,
                    resealDueAt = dueTimeOf(peer),
                    declaredSentAt = peer.declaredSentAt,
                    stateLost = peer.stateLost,
                    retryAt = peer.retryAt,
                    owedDeclaration = peer.owedDeclaration?.let(LossCause::valueOf),
                    openSeq = peer.openSeq,
                    pendingRefund =
                        if (peer.pendingRefund) ResealRefund(peer.pendingRefundTag, peer.pendingRefundAt ?: peer.updatedAt) else null,
                ),
            keys = sessions.associate { SessionId.of(it.sessionId) to it.toKeys() },
            enteredAt = peer.enteredAt,
            resealGeneration = peer.resealGeneration,
        )

    fun sessionRow(
        peerId: String,
        position: Int,
        s: Session,
        k: SessionKeys,
        now: Long,
    ): SessionSetSessionEntity =
        SessionSetSessionEntity(
            peerId = peerId,
            sessionId = s.id.toByteArray(),
            position = position,
            alias = s.alias?.toByteArray(),
            kind = s.kind.name,
            ours = s.ours,
            state = s.state.name,
            flagged = s.flagged,
            initAt = s.initAt,
            arrivedAt = s.arrivedAt,
            addedAt = s.addedAt,
            lastActivityAt = s.lastActivityAt,
            agingSince = s.agingSince,
            prekeySpk = s.prekeys?.spk,
            prekeyKem = s.prekeys?.kem,
            rootTag = s.rootTag,
            migrated = s.migrated,
            expiresAt = s.expiresAt,
            lastPeerSentAt = s.lastPeerSentAt,
            heardLoss = s.heardLoss,
            lastOpenSeq = s.lastOpenSeq,
            root = k.root,
            confirmed = k.confirmed,
            initEphPub = k.initEphPub,
            initPkid = k.initPkid,
            initKpkid = k.initKpkid,
            initKct = k.initKct,
            peerInitEphPub = k.peerInitEphPub,
            peerBasePub = k.peerBasePub,
            peerBaseEpoch = k.peerBaseEpoch,
            sendEpoch = k.sendEpoch,
            sendEpochPub = k.sendEpochPub,
            sendChainKey = k.sendChainKey,
            sendCount = k.sendCount,
            sendEpochStartedAt = k.sendEpochStartedAt,
            sendEpochBaseEpoch = k.sendEpochBaseEpoch,
            sendEpochExport = k.sendEpochExport,
            highestPeAcked = k.highestPeAcked,
            updatedAt = now,
        )

    /** [seq] is the entry's place in the list, first joined first: the order the cap evicts by (revision 30). */
    fun droppedRow(
        peerId: String,
        seq: Int,
        d: DroppedId,
    ): SessionSetDroppedEntity =
        SessionSetDroppedEntity(
            peerId = peerId,
            sessionId = d.id.toByteArray(),
            seq = seq,
            reason = d.reason.name,
            droppedAt = d.droppedAt,
            alias = d.alias?.toByteArray(),
        )

    fun SessionSetDroppedEntity.toDropped(): DroppedId =
        DroppedId(
            id = SessionId.of(sessionId),
            droppedAt = droppedAt,
            reason = DropReason.valueOf(reason),
            alias = alias?.let(SessionId::of),
        )

    private fun SessionSetSessionEntity.toSession(): Session =
        Session(
            id = SessionId.of(sessionId),
            kind = Kind.valueOf(kind),
            ours = ours,
            state = SessionState.valueOf(state),
            flagged = flagged,
            initAt = initAt,
            arrivedAt = arrivedAt,
            addedAt = addedAt,
            lastActivityAt = lastActivityAt,
            agingSince = agingSince,
            prekeys = prekeySpk?.let { Prekeys(spk = it, kem = prekeyKem) },
            rootTag = rootTag,
            migrated = migrated,
            expiresAt = expiresAt,
            lastPeerSentAt = lastPeerSentAt,
            heardLoss = heardLoss,
            alias = alias?.let(SessionId::of),
            lastOpenSeq = lastOpenSeq,
        )

    private fun SessionSetSessionEntity.toKeys(): SessionKeys =
        SessionKeys(
            root = root,
            confirmed = confirmed,
            initEphPub = initEphPub,
            initPkid = initPkid,
            initKpkid = initKpkid,
            initKct = initKct,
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
        )
}
