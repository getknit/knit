package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.mesh.crypto.ratchet.set.LossCause
import app.getknit.knit.mesh.crypto.ratchet.set.PeerSessions
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId

/**
 * One set session's own key state (session-set contract §2: "a session owns its root, its role, its kind, its state,
 * its local epochs, its send chain and its receive chains"): the per-session counterpart of a `ratchet_sessions` row.
 *
 * What the core's [app.getknit.knit.mesh.crypto.ratchet.set.Session] already holds is not repeated here, so the two can
 * never disagree: the role is `Session.ours` (today's `weAreInitiator`), the kind is `Session.kind` (today's
 * `rootIsPq`), and the init stamp is `Session.initAt` (today's `establishedAt`, which §10 maps to it). The root's tag is
 * `Session.rootTag`. The receive chains and skipped keys stay in their root-tagged tables, and the local epochs in
 * `ratchet_set_local_epochs`.
 *
 * [confirmed] is kept apart from `Session.state`: a receive-only session of ours may still be unconfirmed, and only a
 * fresh derivation confirms (pz9g, §4). [initEphPub], [initPkid], [initKpkid] and [initKct] are our own init while it is
 * pending, rebuilt on every seal as today. [peerInitEphPub] is the peer init this session answered. Equality compares
 * the bytes.
 */
class SessionKeys(
    val root: ByteArray,
    val confirmed: Boolean,
    val initEphPub: ByteArray? = null,
    val initPkid: Int = 0,
    val initKpkid: Int? = null,
    val initKct: ByteArray? = null,
    val peerInitEphPub: ByteArray? = null,
    val peerBasePub: ByteArray? = null,
    val peerBaseEpoch: Int = 0,
    val sendEpoch: Int = 0,
    val sendEpochPub: ByteArray? = null,
    val sendChainKey: ByteArray? = null,
    val sendCount: Int = 0,
    val sendEpochStartedAt: Long = 0L,
    val sendEpochBaseEpoch: Int = 0,
    val sendEpochExport: ByteArray? = null,
    val highestPeAcked: Int = 0,
) {
    private fun parts(): List<Any?> =
        listOf(
            root.toList(),
            confirmed,
            initEphPub?.toList(),
            initPkid,
            initKpkid,
            initKct?.toList(),
            peerInitEphPub?.toList(),
            peerBasePub?.toList(),
            peerBaseEpoch,
            sendEpoch,
            sendEpochPub?.toList(),
            sendChainKey?.toList(),
            sendCount,
            sendEpochStartedAt,
            sendEpochBaseEpoch,
            sendEpochExport?.toList(),
            highestPeAcked,
        )

    override fun equals(other: Any?): Boolean = other is SessionKeys && parts() == other.parts()

    override fun hashCode(): Int = parts().hashCode()

    // Key material: never print it.
    override fun toString(): String = "SessionKeys(confirmed=$confirmed, sendEpoch=$sendEpoch, sendCount=$sendCount)"
}

/**
 * Everything this phone keeps for one peer in the set, persisted whole (§10, revision 31): the core's [set] (its
 * sessions, standing, owed declaration, stamps, dropped list, the lock's records and the heuristic's record), each held
 * session's [keys], and [enteredAt], this phone's clock when §10 moved the peer into the set. [resealGeneration]: a
 * re-seal the core asked for (`SessionEffect.Reseal`) is persisted with the step that asked for it, as a generation each
 * such step bumps, and cleared only by a run that began at that generation (revision 43, relay-reroot rule 3's
 * restart-marker pattern), so a kill between the commit and the run can't lose it, and two overlapping runs can't clear a
 * newer ask. It covers the DM re-seal only; the forced seed flush is retried apart.
 *
 * The record's existence is §1's membership: once a peer has one it stays in the set whatever this phone's own
 * post-quantum later reads (revision 24), so "a v4 init from P has opened here" needs no flag of its own beside it.
 * [keys] names exactly the ids of `set.sessions`; [SessionSetStore.storeSet] refuses a record that doesn't.
 */
class SessionSetRecord(
    val set: PeerSessions,
    val keys: Map<SessionId, SessionKeys>,
    val enteredAt: Long,
    val resealGeneration: Long = 0L,
) {
    /** Whether a re-seal the core asked for hasn't finished yet. */
    val resealOwed: Boolean get() = resealGeneration != 0L

    override fun equals(other: Any?): Boolean =
        other is SessionSetRecord && set == other.set && keys == other.keys && enteredAt == other.enteredAt &&
            resealGeneration == other.resealGeneration

    override fun hashCode(): Int =
        ((set.hashCode() * HASH_PRIME + keys.hashCode()) * HASH_PRIME + enteredAt.hashCode()) * HASH_PRIME + resealGeneration.hashCode()

    override fun toString(): String = "SessionSetRecord(sessions=${set.sessions.size}, enteredAt=$enteredAt)"

    private companion object {
        const val HASH_PRIME = 31
    }
}

/**
 * Persistence seam for the session set (ADR 2026-12.p57z, contract §10 "The schema"), implemented by
 * `data/ratchet/RatchetRepository` beside [RatchetStore]. Like [RatchetStore] it is **transaction-agnostic**: the
 * caller runs each call inside `RatchetSessions`' `locked()` (the write transaction outer, the ratchet mutex inner), so
 * a peer's whole record commits with the event that changed it, or not at all (§10, revision 24).
 *
 * Retention of the set's local epochs (§2, revisions 21 and 23) runs in [RatchetStore.sweep].
 */
@Suppress("TooManyFunctions") // a persistence seam mirrors its tables; splitting it would hide the one-transaction contract
interface SessionSetStore {
    /** Every peer with a record, that is every peer in the set (§1). */
    suspend fun setPeerIds(): List<String>

    /**
     * The set's peers as this store last wrote or loaded them, read without waiting, or null before [loadSetPeersNow] ran:
     * what a path that may not wait reads (the router's seen-copy hook). Over-inclusive at worst: a write whose transaction
     * then rolled back still names its peer, and the reader's own later check decides.
     */
    fun setPeersNow(): Set<String>? = null

    /** Loads [setPeersNow] from the records, once, at the start. */
    suspend fun loadSetPeersNow() {}

    /** Takes [peerId] out of [setPeersNow], once its records' deletion has committed (never before: under-inclusive is unsafe). */
    fun dropSetPeerNow(peerId: String) {}

    /** [peerId]'s record, or null when the peer is not in the set. */
    suspend fun loadSet(peerId: String): SessionSetRecord?

    /**
     * Replaces [peerId]'s record with [record], then inserts [newLocalEpochs] (each list in mint order, as
     * [insertSetLocalEpoch] does one), so a session and the epochs minted with it commit in one write. A session no
     * longer in `record.set` takes everything it owns (revision 34): its keys, its local epochs, and the receive
     * chains and skipped keys under its root's tag, every fingerprint (the tag derived from its stored root). Throws
     * [IllegalArgumentException] when `record.keys` doesn't name exactly the held sessions, or a new epoch names a
     * session not held.
     */
    suspend fun storeSet(
        peerId: String,
        record: SessionSetRecord,
        newLocalEpochs: Map<SessionId, List<RatchetEngine.LocalEpoch>> = emptyMap(),
    )

    /**
     * Persists the receive half of a set open ([RatchetEngine.openSession]'s [delta]): the receive chain, the skipped keys
     * it planted and the one it consumed, then the storage bounds, as [RatchetStore.applyOpen] does, but never the classical
     * session row and never a purge: no open in the set abandons an era (§4: opening a frame never changes which sessions
     * exist), and a session that leaves takes its rows through [storeSet]. Same transaction rule as [storeSet].
     */
    suspend fun applySetOpen(
        peerId: String,
        delta: RatchetEngine.OpenDelta,
        headerSe: Int,
        headerN: Int,
    )

    /**
     * Every classical local epoch held for [peerId] (`ratchet_local_epochs`, with its private key), for §10's copy into the
     * migrated sessions ([insertSetLocalEpochs] sorts them oldest mint first).
     */
    suspend fun classicalLocalEpochs(peerId: String): List<RatchetEngine.LocalEpoch>

    /**
     * Marks [peerIds] restored at [now] (§10, revisions 4 and 31): a backup restore reset them, so each enters the set
     * carrying `stateLost` until the mark goes. A peer of [answered] (option (d)'s restored record) is marked too, with its
     * aliases. Persisted, so a restart before a peer's first event keeps it; the
     * restore's in-memory hold and dgj2's armed anchor (contacts only) cover the rest. A re-mark restamps.
     */
    suspend fun markRestored(
        peerIds: Collection<String>,
        now: Long,
        answered: Map<String, List<SessionId>> = emptyMap(),
    )

    /**
     * Marks [answered]'s peers after a lost database key (§3, revisions 176 and 183): option (d)'s aliases, kept as a restore
     * keeps them ([restoredAnswered]), and a state loss ([restoredMark]) of the lost key's kind ([lostKeyMark]). A peer
     * already marked keeps its mark, so a restore's is never replaced. Persisted, so both reach the peer's entry whenever
     * it comes.
     */
    suspend fun markAnswered(
        answered: Map<String, List<SessionId>>,
        now: Long,
    )

    /**
     * Option (d)'s aliases kept with [peerId]'s mark ([markRestored]'s `answered`, or [markAnswered]'s): the inits answered
     * before the restore or the lost database key, as the identity file held them. Empty with no mark, or none recorded.
     */
    suspend fun restoredAnswered(
        peerId: String,
        now: Long,
    ): List<SessionId>

    /**
     * Whether [peerId] holds a state-loss mark younger than the 30-day hard TTL at [now] (the sweep deletes older ones): a
     * restore's ([markRestored]) or a lost database key's ([markAnswered]).
     */
    suspend fun restoredMark(
        peerId: String,
        now: Long,
    ): Boolean

    /** The peers holding a restore's state-loss mark ([markRestored], never a lost key's) younger than the 30-day TTL at [now]. */
    suspend fun restoreMarkedPeers(now: Long): List<String> = emptyList()

    /**
     * Whether [peerId]'s mark at [now] ([restoredMark]) is a lost database key's (revision 183): under it the entry keeps
     * this phone's own unconfirmed classical session from becoming the declared one.
     */
    suspend fun lostKeyMark(
        peerId: String,
        now: Long,
    ): Boolean

    /** Drops [peerId]'s restore mark: it entered the set, whose `PeerSessions` carries `stateLost` from then on. */
    suspend fun clearRestored(peerId: String)

    /**
     * Clears [peerId]'s [SessionSetRecord.resealGeneration] if it is still [generation] (revision 43): a run that began at
     * that generation finished. A step that asked again meanwhile bumped it, so its re-seal stays owed. A peer not in the
     * set, or another generation, is a no-op.
     */
    suspend fun clearResealGeneration(
        peerId: String,
        generation: Long,
    )

    /**
     * [peerId]'s owed declaration ([PeerSessions.owedDeclaration]) as stored, or null with none or outside the set: one
     * row's read, for a hint a caller takes before the lock (the group-only budget's draw, `RatchetSessions.drawsOnBudget`).
     */
    suspend fun owedDeclaration(peerId: String): LossCause? = loadSet(peerId)?.set?.owedDeclaration

    /** [peerId]'s stamp source mark (revision 147, §8), or null before its first draw or outside the set. */
    suspend fun stampMark(peerId: String): StampMark?

    /**
     * Records [mark] as [peerId]'s stamp source mark, in the caller's unit, so it moves only when that unit commits. Kept
     * outside [SessionSetRecord]: [storeSet] leaves it as it is. A peer not in the set is a no-op.
     */
    suspend fun storeStampMark(
        peerId: String,
        mark: StampMark,
    )

    /**
     * The frame id of our declaration of session [id] toward [peerId] (the session-set contract §11, revisions 153 and 154),
     * or null when none was recorded or the one recorded declared another session (a declaration since replaced). Kept
     * outside [SessionSetRecord], as the stamp mark is.
     */
    suspend fun declarationFrame(
        peerId: String,
        id: SessionId,
    ): String?

    /**
     * Records [frameId] as declared session [id]'s own frame toward [peerId], in the caller's unit. Nothing re-sends a
     * declaration (revision 154), so one per declaration: it replaces whatever an earlier one recorded.
     */
    suspend fun storeDeclarationFrame(
        peerId: String,
        id: SessionId,
        frameId: String,
    )

    /** The sealed-again ✓✓ ids owed to each set peer that owes any (revision 68 §4), oldest first. */
    suspend fun reAnswersOwed(): Map<String, List<String>>

    /**
     * Replaces [peerId]'s owed sealed-again ✓✓ ids with [ids] (revision 68 §4); a peer not in the set is a no-op. Kept
     * outside [SessionSetRecord]: [storeSet] leaves them as they are.
     */
    suspend fun storeReAnswersOwed(
        peerId: String,
        ids: List<String>,
    )

    /** Our epoch priv [epoch] of [peerId]'s session [sessionId], or null once retired. */
    suspend fun setLocalEpochPriv(
        peerId: String,
        sessionId: SessionId,
        epoch: Int,
    ): ByteArray?

    /**
     * Records a **fresh mint**, our new epoch keypair for [sessionId]. A number the session already holds is replaced
     * (ADR 027: the live key wins). Each insert takes the session's next mint sequence, so the order of inserts *is*
     * the order retention and supersession read (revision 34): never use it to copy epochs minted earlier.
     *
     * The session must already be held in the committed record, or be added by a [storeSet] in the **same
     * transaction** (better: pass the epoch to that [storeSet]). The sweep deletes the epochs of a session not held
     * (`deleteOrphanSetLocalEpochs`), so a priv written in one `locked()` section and its session in another could be
     * deleted between them. Throws [IllegalArgumentException] when the session isn't held.
     */
    suspend fun insertSetLocalEpoch(
        peerId: String,
        sessionId: SessionId,
        epoch: RatchetEngine.LocalEpoch,
    )

    /**
     * §10's copy of epochs minted earlier (from `ratchet_local_epochs`) into the migrated session [sessionId]: sorted by
     * their `createdAt`, oldest first (then by number), before each takes the session's next mint sequence, so the
     * copies rank as their mints did. Each migrated session gets its own copy, which ages, retires and counts toward
     * that session's cap alone (revision 34). The same transaction rule as [insertSetLocalEpoch].
     */
    suspend fun insertSetLocalEpochs(
        peerId: String,
        sessionId: SessionId,
        epochs: List<RatchetEngine.LocalEpoch>,
    )

    /**
     * The receive chain for the peer's [epoch] under a session's root [rootTag] whose fingerprint is [ek] or the
     * "any key" sentinel [RatchetEngine.ANY_EK] (§4, revision 34): at most two rows, the exact one first. A row of
     * another fingerprint is another era's and counts as absent.
     */
    suspend fun recvEpochsMatching(
        peerId: String,
        epoch: Int,
        rootTag: Long,
        ek: ByteArray,
    ): List<RatchetEngine.RecvEpoch>

    /** As [recvEpochsMatching], for a stored key at `(epoch, idx)`. */
    suspend fun skippedKeysMatching(
        peerId: String,
        epoch: Int,
        idx: Int,
        rootTag: Long,
        ek: ByteArray,
    ): List<RatchetEngine.SkippedKey>

    /**
     * §2's supersession stamp, the hook the open path calls once a frame of [peerId] has opened under [sessionId]: the
     * frame was sealed against our epoch [sealedAgainst] (its header's `pe`), so every epoch of that session minted
     * before it is superseded at [now], this phone's clock. The first stamp stands: a later frame, or a clock stepped
     * back, never moves it. A [sealedAgainst] the session no longer holds stamps nothing.
     */
    suspend fun markSetLocalEpochsSuperseded(
        peerId: String,
        sessionId: SessionId,
        sealedAgainst: Int,
        now: Long,
    )

    /**
     * Re-keys the receive chain of [peerId]'s [epoch] under [rootTag] from the sentinel to the epoch-key fingerprint
     * [fingerprint] (§4, revisions 4 and 34): §10's entry calls it for the row at `peerBaseEpoch` under the current
     * root, with `peerBasePub` (revision 24). Every other receive row and skipped key from before the entry keeps the
     * sentinel [RatchetEngine.ANY_EK]. A row already keyed by [fingerprint] is left as it is, and so is the sentinel
     * row beside it. On
     * Android the fingerprint is the peer's 32-byte epoch public key itself (`ek` as the header carries it), local
     * storage only, so no hash or label is involved.
     */
    suspend fun stampRecvFingerprint(
        peerId: String,
        rootTag: Long,
        epoch: Int,
        fingerprint: ByteArray,
    )

    /** (sessionId, epoch, createdAt, supersededAt) of each local epoch held for [peerId], newest mint first. */
    suspend fun debugSetLocalEpochs(peerId: String): List<SetLocalEpochInfo> = emptyList()
}

/** A local epoch of a set session as [SessionSetStore.debugSetLocalEpochs] reports it. No key material. */
data class SetLocalEpochInfo(
    val sessionId: SessionId,
    val epoch: Int,
    val createdAt: Long,
    val supersededAt: Long?,
)
