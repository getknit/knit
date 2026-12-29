package app.getknit.knit.mesh.crypto.ratchet.set

/**
 * The core's input (session-set contract, "Android's model"). Every timed event first runs the time-driven rules at its
 * own instant ([LeaveRules.sweep]): lock dedups forgotten, age and expiry drops, a deferred re-seal. So a result
 * depends on the events and their times, never on how often a [Tick] came.
 */
sealed interface SessionEvent {
    /**
     * An init from the peer arrived on a frame (§3). [alias]: [SessionId.ofEphemeral] of its ephemeral. [rootTag]: the
     * tag of the root it derives, so the session's [id] is [SessionId.ofRootTag] of it (§2, revision 5). §3 matches the
     * init by [alias] first, then by [id], against the held sessions and the dropped list. [at] is the peer's clock
     * stamp on the init; [now] is ours. [peerLocked]: the peer is in the keep set and its ML-DSA key is pinned (pqxdh
     * §8's lock).
     */
    data class InitArrived(
        val alias: SessionId,
        val kind: Kind,
        val flagged: Boolean,
        val at: Long,
        val signed: Boolean,
        val peerLocked: Boolean,
        val rootTag: Long,
        val now: Long,
    ) : SessionEvent {
        /** The session's id: derived from its root (§2). */
        val id: SessionId get() = SessionId.ofRootTag(rootTag)
    }

    /**
     * A frame from the peer opened under the held session [id] (§4). [fresh]: by a fresh derivation that may confirm
     * (the caller judges pz9g: under our own pending session only when the peer sealed against our epoch).
     * [carriedInit]: the frame carried an init; a frame with none is §7's evidence the peer seals under [id].
     * [sentAt]: the peer's clock, read only by option (b).
     */
    data class FrameOpened(
        val id: SessionId,
        val fresh: Boolean,
        val carriedInit: Boolean,
        val sentAt: Long?,
        val now: Long,
    ) : SessionEvent

    /** This phone sealed a frame under [id] (§7's last activity). */
    data class Sealed(
        val id: SessionId,
        val now: Long,
    ) : SessionEvent

    /**
     * A signed frame from a pinned peer opened under no held session (§4, §6). [outcomes] has one entry per session
     * tried. [names] is the alias or the id the frame's init names, if it carries one: an id the age dropped never
     * counts, one the cap dropped does (revision 3), and so does one (d) restored (revision 4).
     */
    data class Undecryptable(
        val frameId: Long,
        val outcomes: List<TrialOutcome>,
        val names: SessionId?,
        val now: Long,
    ) : SessionEvent

    /**
     * §3's lock refused a classical init on frame [frameId]; §6's threshold of one. Keyed by the init's [id] where given,
     * as [SessionEvent.InitArrived] keys it, so a no-op for an init a declaration already covers; by [frameId] only for a
     * frame that carries no init (revision 26). Recorded only once a declaration covers it. [flagged] is the init's
     * flag (revision 30), so D3's re-seal runs for a refused flagged init by this path too, once per [id]; a frame with
     * no init is never flagged.
     */
    data class DowngradeRefused(
        val frameId: Long,
        val now: Long,
        val id: SessionId? = null,
        val flagged: Boolean = false,
    ) : SessionEvent

    /**
     * This phone minted an init whose ephemeral gives [alias] and whose root gives [rootTag] (the session's [id]),
     * naming [prekeys], at [at] by its own clock. A flagged start is our declaration: it stands (§6) and stamps the
     * 6 h floor without being held by it. A start while a declaration stands is flagged whatever [flagged] says (§6:
     * "an init it starts meanwhile is flagged"). An owed state-loss declaration survives a heard loss (revision 11:
     * the owed state loss is the standing itself) and is minted after it: a flagged start always declares.
     */
    data class Started(
        val alias: SessionId,
        val kind: Kind,
        val flagged: Boolean,
        val prekeys: Prekeys,
        val at: Long,
        val rootTag: Long,
    ) : SessionEvent {
        /** The session's id: derived from its root (§2). */
        val id: SessionId get() = SessionId.ofRootTag(rootTag)
    }

    /**
     * This phone lost its state (a restore, a reinstall): the set is empty, and a standing starts with no declared
     * session ([PeerSessions.stateLost]; §6, revision 4).
     */
    data class Wiped(
        val now: Long,
    ) : SessionEvent

    /**
     * Option (d), law since revision 5: after a wipe, the record of answered inits (iOS's Keychain, Android's
     * `identity.key`) names their aliases [ids]; each joins the dropped list as [DropReason.ANSWERED]. A no-op with
     * the switch off.
     */
    data class RestoredAnswered(
        val ids: List<SessionId>,
        val now: Long,
    ) : SessionEvent

    /**
     * The process restarted. The core's per-peer state persists whole (revision 31, §10), the lock's records and the
     * heuristic's included, so this only runs the sweep at [now]: a restart never changes what the next frame does.
     */
    data class Restarted(
        val now: Long,
    ) : SessionEvent

    /** Time passed. */
    data class Tick(
        val now: Long,
    ) : SessionEvent

    /**
     * Revision 77 §1: the port's FSR §7 count reached three toward a peer §1 admits that held no set rows, so the peer has
     * just entered with none. The core owes the heuristic's declaration under the member heuristic's guards and stamps the
     * 6 h floor ([LossRules.oweUnreadable]). The port counts here, since revision 57 keeps such a peer's no-init frames out
     * of the core.
     */
    data class OweUnreadable(
        val now: Long,
    ) : SessionEvent
}

/** One held session's result for a frame with no init (§4). */
enum class TrialOutcome { NO_SESSION, EPOCH_GONE, AEAD_FAIL, CONSUMED, BAD_HEADER }

/** §4's combination of the per-session [TrialOutcome]s of a frame no session opened. */
enum class TrialVerdict {
    /** Some session reported a consumed index. Never counts. */
    DUPLICATE,

    /** Every session reported a bad header. Never counts. */
    BAD_HEADER,

    /** Every session failed with NO_SESSION, EPOCH_GONE or AEAD_FAIL: counts toward §6's heuristic. */
    UNDECRYPTABLE,

    /** Any other mix (some BAD_HEADER beside the others). Fails, and never counts. */
    MIXED,
}

/** Why an init added nothing (§3). No rate limit refuses one (§3, revision 2), so no reason names a floor. */
enum class RefusalReason { HELD, DROPPED, LOCK, UNSIGNED }

/** What made this phone declare a loss (§6). A state loss is the caller's own flagged [SessionEvent.Started]. */
enum class LossCause {
    UNDECRYPTABLE,
    LOCK,

    /** §6's retry (revision 5): our declaration stood [SessionSetPolicy.standingRetryMs] unconfirmed. */
    RETRY,
}

/**
 * The core's output beside the new set. [LossHeard], [Reseal], [ArmedReseal] and [Replay] mean "do it" only from a
 * committed step: a caller may peek, discard and re-run the step on the committed set.
 */
sealed interface SessionEffect {
    data class Added(
        val id: SessionId,
        val state: SessionState,
    ) : SessionEffect

    data class Dropped(
        val id: SessionId,
        val reason: DropReason,
    ) : SessionEffect

    /** Our pending session [id] went live on a fresh open. */
    data class Confirmed(
        val id: SessionId,
    ) : SessionEffect

    /** An init added nothing; for a root-tag match, [id] is the held session's. */
    data class Refused(
        val id: SessionId,
        val reason: RefusalReason,
    ) : SessionEffect

    /** §6 applied the peer's loss: [id] is the new live session. */
    data class LossHeard(
        val id: SessionId,
    ) : SessionEffect

    /** Run §6's 48 h re-seal and the seed flush now (at most once per 60 s per peer). */
    data object Reseal : SessionEffect

    /**
     * Run §6's re-seal now, the run a session becoming live armed a minute before (revision 167, [LossRules.armReseal]):
     * an ordinary run over every unacked DM that refunds nothing and stamped no burst minute. The core gives it with no seed
     * flush: the port flushes the seeds only when the run has a DM to seal. At most once per 60 s per peer, apart from
     * [Reseal]'s minute. The trace file writes it as a `Reseal` with no `SeedFlush`.
     */
    data object ArmedReseal : SessionEffect

    /** Mint a flagged v4 init and feed it back as a flagged [SessionEvent.Started] (§6). */
    data class DeclareLoss(
        val cause: LossCause,
    ) : SessionEffect

    /** relay-reroot rule 4: replay from custody the peer's row-less frames carrying [id]'s init. */
    data class Replay(
        val id: SessionId,
    ) : SessionEffect
}

/** Whether this effect is a §6 re-seal run of either kind: a loss's ([SessionEffect.Reseal]) or an armed one (revision 167). */
val SessionEffect.isResealRun: Boolean get() = this == SessionEffect.Reseal || this == SessionEffect.ArmedReseal

/**
 * The cause a [SessionEffect.Reseal] refunds by (the session-set contract §11, revisions 119, 120 and 127): only a heard
 * loss and this phone's own confirmed declaration do. Every other re-seal (the lock's re-seal of a refused flagged init,
 * a flagged init that draws a re-seal without a loss, the port's owed retry of an unfinished run) refunds nothing and
 * spends no floor. [lossSessionTag] names the one session whose scope the refund frees an extra place in: the heard
 * loss's new session (revision 120), or the declared session our own confirmed declaration ends (revision 163). Both
 * causes take the same refund under the same 6 h floor. It is null only for a session with no known root tag. [recordedAt]
 * is this phone's clock when the refund was recorded (the step's `now`); a pending refund lapses 48 h after it, or once
 * its named session is no longer held (revisions 133 and 163, the port's check).
 */
data class ResealRefund(
    val lossSessionTag: Long?,
    val recordedAt: Long,
)

/**
 * The set after an event, and what to do about it. A refunding re-seal's cause waits in the set
 * ([PeerSessions.pendingRefund]): a run that starts reads it (`RatchetSessions.beginResealRun`), and it is cleared only
 * once the spool plane has acted on it (`RatchetSessions.settleResealRefund`).
 */
data class SessionStep(
    val set: PeerSessions,
    val effects: List<SessionEffect>,
)

/** §5's answer for the next seal toward the peer. Never stored. */
sealed interface SendChoice {
    data class Seal(
        val id: SessionId,
    ) : SendChoice

    /** Start a v4 session and seal under it (flagged while a declaration stands). */
    data object Start : SendChoice

    /** Nothing to seal under and nothing may start: ask for `pqkeys` and hold the frame (§1). Init-carrying frames only. */
    data object Wait : SendChoice

    /** A frame that can't carry an init found no live session; it is not sent, and nothing is held for it (revision 52). */
    data object NotSent : SendChoice
}

/**
 * What the user's on-demand reset does toward a set peer (§6, revision 175 as amended): [SessionSet.onDemandReset]'s answer.
 * The core has no on-demand input (revision 38): the port reads this, then makes its own seal. Never stored.
 */
enum class OnDemandReset {
    /** A declaration is owed: the reset folds into the debt and sends nothing. The owed one goes in its own frame. */
    FOLD_INTO_DEBT,

    /** The standing declaration is under a minute old: one ctl-1 frame under the declared session, nothing minted. */
    FOLD_INTO_STANDING,

    /** Nothing stands, or the standing declaration's minute has ended: a fresh declaration, which replaces any standing. */
    MINT,
}
