package app.getknit.knit.mesh.crypto.ratchet.set

/** A session's key agreement (session-set contract §2): a v4 init (ML-KEM beside X25519) or a classical one. */
enum class Kind { POST_QUANTUM, CLASSICAL }

/**
 * §2's three states (p57z rule 4). [PENDING]: this phone started it and no fresh derivation has opened a frame under
 * it, so its frames carry its init. [LIVE]: the peer started it, or it is ours and confirmed. [RECEIVE_ONLY]: it opens
 * frames and seals none.
 */
enum class SessionState { PENDING, LIVE, RECEIVE_ONLY }

/** The peer's prekey ids an init of ours names: its signed X25519 prekey, and its KEM prekey for a v4 init. */
data class Prekeys(
    val spk: Int,
    val kem: Int?,
)

/**
 * One session a pair holds (§2). The core holds only what its rules read: no root, no chain, no key.
 *
 * - [initAt]: the starter's clock stamp on the init. §6 compares only the peer's stamps with each other, so it is read
 *   only where [ours] is false. Null for a migrated previous root (§10).
 * - [arrivedAt], [addedAt]: this phone's clock when the init arrived / the session was added (the same instant for an
 *   init, the migration's time for a migrated row). §6's late window runs from [arrivedAt].
 * - [lastActivityAt]: the last frame that opened under it here, or this phone's last seal under it (§7).
 * - [agingSince]: when §7's age clock started (this phone's clock), null while it isn't aging.
 * - [prekeys]: what our own init named, for §5's pending candidacy; null for the peer's sessions and for a migrated
 *   row that didn't record them (never a candidate while pending).
 * - [rootTag]: the tag of its root; [id] is [SessionId.ofRootTag] of it (§2, revision 5).
 * - [alias]: [SessionId.ofEphemeral] of its init's ephemeral, where this phone knows it (§2, revision 5): §3 matches an
 *   arriving init by it first. A migrated row may hold none.
 * - [expiresAt]: a migrated previous root's `prevRootExpiresAt` (§10), when it drops as [DropReason.EXPIRED].
 * - [lastPeerSentAt]: the newest peer `sentAt` opened under it here; §7's age clock needs a newer frame (revision 4).
 * - [heardLoss]: it was added as a heard loss (§6). (e′) reads it (revision 84,
 *   [StaleInitRules.predatesHeardLoss]): an unflagged init older than a held one is added receive-only.
 * - [lastOpenSeq]: [PeerSessions.openSeq] at the newest first open under it here (revision 118), null until one; the relay
 *   unit's anchor reads it ([RelayUnit.REVISION_118]). An order of opens on this phone, never a clock.
 * - [openUncounted]: (e′) just added it (revision 123), so the open of the frame that added it takes no place in the open
 *   order; that open clears it, and every later one counts. Set and cleared within one frame's commit, so never stored.
 */
data class Session(
    val id: SessionId,
    val kind: Kind,
    val ours: Boolean,
    val state: SessionState,
    val flagged: Boolean,
    val initAt: Long?,
    val arrivedAt: Long,
    val addedAt: Long,
    val lastActivityAt: Long,
    val agingSince: Long?,
    val prekeys: Prekeys?,
    val rootTag: Long?,
    val migrated: Boolean,
    val expiresAt: Long? = null,
    val lastPeerSentAt: Long? = null,
    val heardLoss: Boolean = false,
    val alias: SessionId? = null,
    val lastOpenSeq: Long? = null,
    val openUncounted: Boolean = false,
)

/** Why a session left the set (§7, §10), and why an id sits in the dropped list. */
enum class DropReason {
    /** §7's age clock ran out. A frame naming it never counts toward §6's heuristic. */
    AGE,

    /** §7's cap evicted it. A frame naming it counts (revision 3): the peer may still seal under it. */
    CAP,

    /** A migrated previous root reached `prevRootExpiresAt` (§10). Counts as [AGE] does: nothing re-serves it later. */
    EXPIRED,

    /**
     * Option (d), law since revision 5: an init this phone answered before a wipe (iOS's Keychain record, Android's
     * `identity.key` field). Never emitted as a [SessionEffect.Dropped]; only an entry of the dropped list, known by its
     * alias alone. Counts toward the heuristic, as [CAP] does (revision 4).
     */
    ANSWERED,
}

/**
 * An entry of §7's dropped list: [id] dropped at [droppedAt] (this phone's clock) for [reason], with its [alias] where
 * known (§3 matches by alias, then by id, revision 5). An [DropReason.ANSWERED] entry knows only the alias, which it
 * also carries as [id]. [droppedAt] is for diagnostics only: no clock expires an entry (revision 25), and the cap
 * evicts in the order entries joined the list, not by [droppedAt] (revision 30, [LeaveRules.remember]).
 */
data class DroppedId(
    val id: SessionId,
    val droppedAt: Long,
    val reason: DropReason = DropReason.AGE,
    val alias: SessionId? = null,
) {
    /** Whether this entry names [named], by id or by alias. */
    fun names(named: SessionId): Boolean = id == named || alias == named
}

/** A session id stamped with this phone's clock: the lock's 48 h memory per refused init, of its declaration or re-seal. */
data class IdStamp(
    val id: SessionId,
    val at: Long,
)

/** A frame id stamped with this phone's clock: the lock's 48 h memory per refused frame that carries no init (§3). */
data class FrameStamp(
    val frameId: Long,
    val at: Long,
)

/**
 * Everything the core keeps for one peer. All of it persists across a restart, the lock's records ([lockRefusals],
 * [lockRefusedIds], [lockResealedIds], each bounded at [SessionSetPolicy.lockListMax], revision 5) and the heuristic's
 * [undecryptable] included (revisions 30 and 31, §10). Only §12's per-frame refusal count, an engine metric outside the
 * core, may stay in memory. A wipe loses all of it.
 *
 * - [undecryptable]: §6's distinct frame ids counted toward the heuristic, newest last, at most
 *   [SessionSetPolicy.undecryptableTracked].
 * - [lossDeclaredAt]: the 6 h floor's stamp (ADR 023's `lastUnreadableResetAt`), this phone's clock.
 * - [declared]: the standing declaration's session (§6), null when none stands.
 * - [resealAt] / [resealDueAt]: §6's burst bound: when the last loss's re-seal ran (an armed run stamps nothing), and when
 *   the next run falls due, null when none waits. One due time serves both kinds (revision 167): a loss's run deferred to
 *   its minute's end is due exactly [resealAt] plus the minute, and any other due time is a run a session becoming live
 *   armed ([LossRules.armReseal]). [resealDeferred] reads the first kind.
 * - [declaredSentAt]: option (b)'s stamp (§3, law), the smallest peer `sentAt` opened under our declared session while
 *   it stood; cleared by our next declaration and by a heard loss.
 * - [stateLost]: option (w), law (§6, revision 4): a standing a state loss started ([SessionEvent.Wiped], or
 *   [SessionSet.migrate] with `stateLost`). It stands with no declared session until our next flagged start joins it
 *   ([owesStateLoss]); a heard loss doesn't end it then (revision 11: the owed state loss is the standing itself). Once
 *   joined it ends as any standing does: a fresh open under the declared session, or a heard loss.
 * - [retryAt]: §6's retry stamp (revision 5), when the last [LossCause.RETRY] was emitted (our clock), or when a step back
 *   past the skew bound restarted the standing declaration's 48 h wait (revision 178, [LossRules.retryStanding]). Each
 *   mint clears it ([LossRules.declare]).
 * - [owedDeclaration]: §6's owed declaration (revision 28), the cause of a [SessionEffect.DeclareLoss] whose flagged
 *   init the caller hasn't minted yet (it waits until this phone is ready toward the peer). Its stamps were taken when
 *   it was made. While it is owed nothing else declares toward the peer (revision 32): it keeps its first cause and
 *   stamps, a lock refusal is covered by it (recorded, minting nothing, §3 revision 26), and neither the heuristic
 *   nor the retry fires. It persists with the standing's state (§10), so a restart neither loses it nor mints it
 *   twice. Only our flagged start (the mint) clears it: a heard loss leaves it owed (revision 181). An owed state loss is
 *   [stateLost].
 */
data class PeerSessions(
    val sessions: List<Session> = emptyList(),
    val dropped: List<DroppedId> = emptyList(),
    val undecryptable: List<Long> = emptyList(),
    val lossDeclaredAt: Long? = null,
    val declared: SessionId? = null,
    val lockRefusals: List<FrameStamp> = emptyList(),
    val lockRefusedIds: List<IdStamp> = emptyList(),
    val lockResealedIds: List<IdStamp> = emptyList(),
    val resealAt: Long? = null,
    val resealDueAt: Long? = null,
    val declaredSentAt: Long? = null,
    val stateLost: Boolean = false,
    val retryAt: Long? = null,
    val owedDeclaration: LossCause? = null,
    /**
     * Revision 118: how many first opens under a held session (a migrated previous root's drain aside) this phone has
     * counted toward the peer, null before the first. Each stamps its session's [Session.lastOpenSeq]. Starts null at §10's
     * entry and after a wipe; never seeded from a clock.
     */
    val openSeq: Long? = null,
    /**
     * Revision 127: the refund a re-seal run still owes ([ResealRefund]), from the newest heard loss or own confirmed
     * declaration whose re-seal no run has started yet. A refunding request sets it, a later one replaces it, and a
     * request that refunds nothing leaves it. A run that starts reads it (`RatchetSessions.beginResealRun`), and it is cleared
     * only once the port has acted on it (`RatchetSessions.settleResealRefund`, and only while it still holds that value), so
     * a run already in flight, a burst-minute deferral, a re-seal first emitted by a seal's step, a restart or a kill before
     * the hand-off all keep it for the run that serves them. Persisted; a wipe drops it.
     */
    val pendingRefund: ResealRefund? = null,
) {
    /** The held session named [id], or null. */
    fun session(id: SessionId): Session? = sessions.firstOrNull { it.id == id }

    /** The held session whose alias or id is [id], alias first (§3, revision 5). */
    fun named(id: SessionId): Session? = sessions.firstOrNull { it.alias == id } ?: session(id)

    /** Whether [id] is in the dropped list, by id or alias. */
    fun isDropped(id: SessionId): Boolean = dropped.any { it.names(id) }

    /** The dropped list's length, which the model reports at its longest (revision 3). */
    val droppedCount: Int get() = dropped.size

    /**
     * Whether a loss's re-seal waits for its burst minute's end (§6, revision 2): [resealDueAt] is exactly [resealAt] plus
     * [intervalMs]. An armed run's due time never is (revision 167, [LossRules.armReseal]).
     */
    fun lossRunDeferred(intervalMs: Long): Boolean = resealDueAt != null && resealDueAt == resealAt?.plus(intervalMs)

    /** [lossRunDeferred] on the contract's minute ([SessionSetPolicy.RESEAL_MIN_INTERVAL_MS]), the one every port runs. */
    val resealDeferred: Boolean get() = lossRunDeferred(SessionSetPolicy.RESEAL_MIN_INTERVAL_MS)

    /** Whether this phone's declaration stands (§6), or a state loss's standing waits for one (revision 4). */
    val standing: Boolean get() = declared != null || stateLost

    /**
     * §6's owed state loss (revision 11): the standing a state loss started, its flagged init not yet minted.
     * Nothing else declares toward the peer meanwhile, a heard loss doesn't end it, and a seal starts that init or waits.
     */
    val owesStateLoss: Boolean get() = stateLost && declared == null

    /** The declared session's `initAt` (its flagged start, our clock), or null with no declared session held. */
    val declaredInitAt: Long? get() = declared?.let(::session)?.initAt

    /**
     * The stamp the standing declaration's 48 h retry waits from (§6, revision 5), as stored: [retryAt] once a step back
     * restarted the wait (revision 178), else [declaredInitAt]; null with no declared session held. [LossRules.retryDue]
     * reads it, a stamp ahead of the clock included.
     */
    val retryWaitStamp: Long? get() = declaredInitAt?.let { retryAt ?: it }

    companion object {
        val EMPTY = PeerSessions()
    }
}

/**
 * The core's constants. Defaults are the contract's; the model varies [cap]. The shipped core has one behaviour
 * (revision 22): these are numbers a test may vary, never a switch between rules.
 * Gate 1 (revision 21) made Set A the law: options (a), (b), (d) and (w) run unconditionally and (e), (f), (k) and
 * (r) left the core. Revision 22 took out the rest: the lock re-seal always runs (§6, revision 4: a flagged classical
 * init the lock refuses re-seals once per refused init, under the burst bound, retiring and adding nothing), the retry
 * always runs, and today's floors on adding left with their refusal (§3: no rate limit).
 * [standingRetryMs] is §6's retry (revision 5): a declaration that has stood that long unconfirmed, by our clock since
 * its flagged start, declares again ([LossCause.RETRY]) under the 6 h floor, at most once per that interval. A peer
 * that read our declaration as overtaken (our clock stepped back) holds it receive-only and both sides keep opening
 * each other's frames, so no heuristic fires and nothing else would re-declare.
 * [droppedMax] is §7's dropped list's only bound (revision 25): an id leaves it when newer drops evict it, oldest
 * first, and no clock expires it. [lockListMax] bounds each in-memory lock list, newest kept (revision 5).
 * [cap] is at least 2, since an eviction never drops the session just added nor the send session.
 */
data class SessionSetPolicy(
    val cap: Int = 4,
    val ageMs: Long = HOURS_48,
    val droppedMax: Int = 32,
    val lateMs: Long = HOURS_48,
    val undecryptableThreshold: Int = 3,
    val undecryptableTracked: Int = 8,
    val undecryptableFloorMs: Long = HOURS_6,
    val lockDedupMs: Long = HOURS_48,
    val resealMinIntervalMs: Long = RESEAL_MIN_INTERVAL_MS,
    val standingRetryMs: Long = HOURS_48,
    val lockListMax: Int = 32,
) {
    init {
        require(cap >= 2) { "cap $cap: an eviction protects two sessions" }
        require(droppedMax >= 1 && undecryptableTracked >= undecryptableThreshold)
        require(standingRetryMs > 0) { "standingRetryMs $standingRetryMs: the retry always runs (revision 22)" }
    }

    companion object {
        /** §6's burst bound, the contract's minute, and [resealMinIntervalMs]'s default. */
        const val RESEAL_MIN_INTERVAL_MS = 60_000L

        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        private const val HOURS_6 = 6 * HOUR
        private const val HOURS_48 = 48 * HOUR
    }
}

/**
 * What §5 needs to know about the peer at this instant: its pinned prekey ids, and whether this phone is ready to start
 * a v4 session toward it (pqxdh §7). Passed to every step, so §7's send-session exemption is computed from the same
 * inputs a seal would use.
 *
 * [lockDebtMints]: whether an owed declaration of the lock's ([LossCause.LOCK]) may be minted by this seal — false only
 * toward a peer kept through a group's roster alone while pqxdh revision 16's group-only budget is empty (the session-set
 * contract's revisions 189 and 190: the token is drawn at the mint, never at the lock's step). The seal then chooses and
 * flags as it would with no debt, and the debt stays owed ([LockRules.owesMint]). Every other debt mints as before.
 */
data class SendContext(
    val peerSpk: Int?,
    val peerKem: Int?,
    val readyPq: Boolean,
    val lockDebtMints: Boolean = true,
)

/** A §7 row's root or previous root, as [SessionSet.migrate] turns it into a session (§10, revision 41 for [flagged]). */
data class MigratedSession(
    val rootTag: Long,
    val kind: Kind,
    val ours: Boolean,
    val pending: Boolean,
    val at: Long?,
    val expiresAt: Long?,
    val prekeys: Prekeys? = null,
    val alias: SessionId? = null,
    /**
     * Our own unconfirmed init the §7 row marks as a reset (revisions 41 and 47: a previous root drains behind it, or the
     * restore hold marks a state loss): migrated as the declared session, flagged and standing, its standing ending as any
     * other does. Read only where [ours] and [pending] hold; a plain first-contact init is never it.
     */
    val flagged: Boolean = false,
)
