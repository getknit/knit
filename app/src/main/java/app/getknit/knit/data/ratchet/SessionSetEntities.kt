package app.getknit.knit.data.ratchet

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

/*
 * The session set's tables (ADR 2026-12.p57z, contract §10 "The schema"; DB v48). A peer in the set has one
 * `ratchet_set_peers` row (its existence is §1's membership, which outlives the predicate, revision 24), one
 * `ratchet_set_sessions` row per held session (at most the cap, 4), its dropped list in `ratchet_set_dropped` (at most
 * 32), and its sessions' local epochs in `ratchet_set_local_epochs`. Receive chains and skipped keys stay in
 * `ratchet_recv_epochs` / `ratchet_skipped_keys`, keyed by root tag as before (gcrd), a session's root tag naming its
 * rows. A classical pair keeps `ratchet_sessions` and `ratchet_local_epochs` and their rules unchanged.
 *
 * Everything the core's `PeerSessions` holds persists (revision 31): a restart clears none of it. All four are ratchet
 * state, `BackupTables.TRANSIENT`: a restore is a state loss the set declares (§6), never a resumption.
 */

/**
 * One peer in the set: the rest of the core's `PeerSessions`, whole. Times are this phone's clock but [declaredSentAt],
 * the peer's (option (b)). Enum columns hold the constant's name. The four bounded lists are JSON text, written and read
 * by `RatchetRepository` (the `GroupEntity.members` pattern: no Room converter): [undecryptable] a JSON array of frame
 * ids, newest last, at most `SessionSetPolicy.undecryptableTracked`; [lockRefusals] of `{"f": frameId, "at": t}`;
 * [lockRefusedIds] and [lockResealedIds] of `{"id": hex, "at": t}`, each at most `SessionSetPolicy.lockListMax`, newest
 * last, as the core bounds them.
 *
 * - [enteredAt]: when §10 moved the peer into the set.
 * - [declared]: the standing declaration's session id (16 bytes), null when none stands; [stateLost] a state loss's
 *   standing, owed until its init is minted (§6, revisions 4 and 11).
 * - [owedDeclaration]: a `LossCause` name, revision 28's debt; null when nothing is owed.
 * - [lossDeclaredAt]: the 6 h floor's stamp; [retryAt] the 48 h retry's; [resealAt] / [resealDueAt] the burst
 *   bound's last loss's re-seal and when the next run falls due (`PeerSessions.resealDueAt`, revision 167). The due time
 *   lives in the column that held the old deferral flag, `resealDeferred`, so the schema doesn't move: 0 is none, and a
 *   pre-167 row's 1 reads as the deferred loss's run, a minute after [resealAt] (`SessionSetRows`).
 * - [resealGeneration]: a re-seal the core asked for whose run hasn't finished (revision 43), 0 when none: bumped in the
 *   step's own commit, cleared once a run that began at that generation finished, re-run at the next start or tick
 *   (under a back-off) if a kill came between.
 * - [pendingRefund] / [pendingRefundTag] / [pendingRefundAt]: `PeerSessions.pendingRefund` (revisions 127, 133 and
 *   163): whether a refund waits to be settled, the root tag of the session it names (a heard loss's new session, or our
 *   own confirmed declaration's), and when it was recorded (this phone's clock, always written beside a pending refund).
 * - [openSeq]: `PeerSessions.openSeq`, this phone's open order toward the peer (revision 118), null before its first open.
 * - [reAnswersOwed]: the sealed-again ✓✓ ids owed to the peer (revision 68 §4), a JSON list oldest first, `[]` when none.
 *   Outside `PeerSessions`: the pacer's, written in the commit that opened the fresh seal and rewritten once a batch is
 *   sent; [app.getknit.knit.data.ratchet.RatchetRepository.storeSet] carries it over unchanged.
 * - [stampLast] / [stampLastClock]: the stamp source's mark toward the peer (revision 147, §8: the last stamp drawn and
 *   the clock reading at that draw), null before the first draw. Outside `PeerSessions`, written in the seal's own unit
 *   and carried over unchanged by [app.getknit.knit.data.ratchet.RatchetRepository.storeSet], as [reAnswersOwed] is.
 * - [declFrameSession] / [declFrameId]: the frame id of our newest declaration's own frame and the session it declared
 *   (the session-set contract §11, revisions 153 and 154). A restore's anchor takes only that frame; nothing re-sends it,
 *   so each declaration has one, and the next declaration replaces it. Outside `PeerSessions`, carried over by
 *   `storeSet` like the mark.
 */
@Entity(tableName = "ratchet_set_peers")
data class SessionSetPeerEntity(
    @PrimaryKey val peerId: String,
    val enteredAt: Long,
    val lossDeclaredAt: Long?,
    val declared: ByteArray?,
    val declaredSentAt: Long?,
    val stateLost: Boolean,
    val owedDeclaration: String?,
    val resealAt: Long?,
    @ColumnInfo(name = "resealDeferred") val resealDueAt: Long,
    val retryAt: Long?,
    val undecryptable: String,
    val lockRefusals: String,
    val lockRefusedIds: String,
    val lockResealedIds: String,
    val updatedAt: Long,
    val resealGeneration: Long,
    val openSeq: Long? = null,
    @ColumnInfo(defaultValue = "0") val pendingRefund: Boolean = false,
    val pendingRefundTag: Long? = null,
    val pendingRefundAt: Long? = null,
    @ColumnInfo(defaultValue = "[]") val reAnswersOwed: String = "[]",
    val stampLast: Long? = null,
    val stampLastClock: Long? = null,
    val declFrameSession: ByteArray? = null,
    val declFrameId: String? = null,
)

/**
 * One held session of [peerId] (§2), keyed by its root-derived [sessionId] (16 bytes). The first group of columns is
 * the core's
 * `Session`, field for field; [position] keeps the order of `PeerSessions.sessions`. [kind] and [state] hold the enum
 * names; [prekeySpk] / [prekeyKem] are `Session.prekeys` (null [prekeySpk] means none). [ours] is also the session's
 * role (today's `weAreInitiator`), [kind] its `rootIsPq`, and [initAt] its `establishedAt` (§10).
 *
 * The second group is the session's own keys, today's per-peer `ratchet_sessions` columns moved per session
 * (`SessionKeys`): the root, our pending init, the peer's DH base, the send chain and the acked mark. What stays per
 * peer (the 6 h floor, now `lossDeclaredAt`) is on [SessionSetPeerEntity]; the previous-root columns have no
 * counterpart, a draining previous root being a receive-only session of its own (§10).
 */
@Entity(tableName = "ratchet_set_sessions", primaryKeys = ["peerId", "sessionId"])
data class SessionSetSessionEntity(
    val peerId: String,
    val sessionId: ByteArray,
    val position: Int,
    val alias: ByteArray?,
    val kind: String,
    val ours: Boolean,
    val state: String,
    val flagged: Boolean,
    val initAt: Long?,
    val arrivedAt: Long,
    val addedAt: Long,
    val lastActivityAt: Long,
    val agingSince: Long?,
    val prekeySpk: Int?,
    val prekeyKem: Int?,
    val rootTag: Long?,
    val migrated: Boolean,
    val expiresAt: Long?,
    val lastPeerSentAt: Long?,
    val heardLoss: Boolean,
    val lastOpenSeq: Long?,
    val root: ByteArray,
    val confirmed: Boolean,
    val initEphPub: ByteArray?,
    val initPkid: Int,
    val initKpkid: Int?,
    val initKct: ByteArray?,
    val peerInitEphPub: ByteArray?,
    val peerBasePub: ByteArray?,
    val peerBaseEpoch: Int,
    val sendEpoch: Int,
    val sendEpochPub: ByteArray?,
    val sendChainKey: ByteArray?,
    val sendCount: Int,
    val sendEpochStartedAt: Long,
    val sendEpochBaseEpoch: Int,
    val sendEpochExport: ByteArray?,
    val highestPeAcked: Int,
    val updatedAt: Long,
)

/**
 * One entry of [peerId]'s dropped list (§7): [sessionId] dropped for [reason] (a `DropReason` name) at [droppedAt],
 * this phone's clock, for diagnostics only, with its [alias] where known. [seq] is the order the entry joined the list,
 * which the cap of 32 evicts by, first in first out (revisions 25 and 30): no clock orders it, so a clock stepped back
 * can't sort a fresh drop first. An `ANSWERED` entry knows only its alias, which it also carries as [sessionId].
 */
@Entity(tableName = "ratchet_set_dropped", primaryKeys = ["peerId", "sessionId"])
data class SessionSetDroppedEntity(
    val peerId: String,
    val sessionId: ByteArray,
    val seq: Int,
    val reason: String,
    val droppedAt: Long,
    val alias: ByteArray?,
)

/**
 * One of OUR epoch keypairs for [peerId]'s set session [sessionId] (§2). Deleting these rows is the forward-secrecy
 * guarantee, as for `ratchet_local_epochs`. [createdAt] is the mint, this phone's clock, which the 30-day hard TTL runs
 * from (revision 23). [mintSeq] is this phone's mint order, the next number at each insert: it ranks a session's epochs
 * for the newest three and the cap, and decides which epochs a frame supersedes, so neither a clock stepped back nor
 * an epoch number decides it (ADR 027). [supersededAt] is when a frame sealed against a newer epoch of the same
 * session first opened here (this phone's clock), null until then; an epoch outside the newest three retires 48 h
 * after it (revision 21).
 */
@Entity(tableName = "ratchet_set_local_epochs", primaryKeys = ["peerId", "sessionId", "epoch"])
data class SessionSetLocalEpochEntity(
    val peerId: String,
    val sessionId: ByteArray,
    val epoch: Int,
    val priv: ByteArray,
    val pub: ByteArray,
    val createdAt: Long,
    val mintSeq: Long,
    val supersededAt: Long?,
)

/**
 * A backup restore's persisted state-loss mark toward [peerId] (the session-set contract §10, revisions 4 and 31): the
 * restore reset [peerId], and the peer hasn't entered the set since. §10's entry reads it whenever the in-memory restore
 * hold is gone (a restart), so a restored non-contact co-member, which dgj2 never arms, still enters with `stateLost`.
 * Written by the restore, after the ratchet tables emptied ([restoredAt], this phone's clock); deleted when the peer
 * enters (its `PeerSessions` then carries `stateLost` itself), and swept 30 days after [restoredAt] (the local-epoch
 * hard TTL: past it nothing of the pre-restore era can still matter). Never in a backup (`BackupTables.TRANSIENT`).
 *
 * [answered] is option (d)'s record for the peer as the restored `identity.key` held it at the restore (the contract §3:
 * the aliases of its v4 inits this phone answered within 48 h before the restore), 16 bytes each, concatenated; null for
 * none. Kept here so the entry reads it whatever the identity file has pruned since; at the entry they join the dropped
 * list as `ANSWERED` (revision 37), and the row goes.
 *
 * [lostKey] marks a lost database key's mark (revisions 176 and 183): the same record, kept the same way, from the
 * `identity.key` the loss kept and read within 48 h of the loss, and the same state loss. Under it, the entry never makes
 * this phone's own unconfirmed classical session the declared one (§3): the loss stays owed and is minted as v4. A
 * restore's mark replaces it. [restoredAt] is then when the mark was written.
 */
@Entity(tableName = "ratchet_set_restored")
data class SessionSetRestoredEntity(
    @PrimaryKey val peerId: String,
    val restoredAt: Long,
    val answered: ByteArray? = null,
    @ColumnInfo(defaultValue = "0") val lostKey: Boolean = false,
)
