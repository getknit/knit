package app.getknit.knit.mesh.crypto.ratchet.set

/**
 * The pure decision core of the session set (knit-pair contract `session-set`, revision 5, §1 to §8 and §10; ADR
 * 2026-12.p57z, Proposed). A pair in the set holds up to [SessionSetPolicy.cap] DM sessions; any held session opens a
 * frame; the send session is recomputed from the set at each seal and never stored; only the peer's declared loss
 * retires one, and only age, the cap or a migrated root's expiry drops one.
 *
 * Every function is pure and total: no clock but the event's, no store, no throw on any event but one: [StepBuilder.build]
 * checks that a standing's declared session is held (revision 175), which a transition breaks only by a core bug; loaded
 * state is repaired before any rule runs ([LossRules.redeclareUnheld]). A caller may peek a
 * [step], discard it, and re-run it on the committed set at commit time; [SessionEffect.LossHeard],
 * [SessionEffect.Reseal], [SessionEffect.ArmedReseal] and [SessionEffect.Replay] mean "do it" only from the committed
 * run. iOS ports these rules from the contract's text and replays the trace vectors the model writes from this core, so
 * each rule clause is its own small function in [AddRules], [LossRules], [LeaveRules] or [SendRules].
 *
 * §8: no rule compares this phone's clock with the peer's. The peer's stamps ([SessionEvent.InitArrived.at],
 * [SessionEvent.FrameOpened.sentAt]) are compared only with each other (§6, option (b)); every window reads `now`
 * against a stamp of this phone's.
 */
object SessionSet {
    /**
     * Revision 77 §1's one input: [step] with [SessionEvent.OweUnreadable] at [now]. Kept for the port's callers
     * (`RatchetSessions.oweUnreadableOnEntry`); the traces carry the event itself.
     */
    fun oweUnreadable(
        set: PeerSessions,
        now: Long,
        ctx: SendContext,
        policy: SessionSetPolicy = SessionSetPolicy(),
    ): SessionStep = step(set, SessionEvent.OweUnreadable(now), ctx, policy)

    /**
     * Revision 190 (§6): the peer left the keep set, so a lock's owed declaration toward it ([LossCause.LOCK]) is dropped.
     * Its 6 h floor stamp and the lock's records stay, as a minted declaration leaves them; any other debt, and a state
     * loss, stay owed. [set] itself when there is no lock's debt. Pure: the port reads the keep set and persists the result.
     */
    fun dropLockDebt(set: PeerSessions): PeerSessions = if (set.owedDeclaration == LossCause.LOCK) set.copy(owedDeclaration = null) else set

    /**
     * Applies [event] to [set]. Timed events first run the time-driven rules at their instant ([LeaveRules.sweep]).
     * [afterRun]: a §6 run already went earlier in the port's step, which commits this core step with it and seals after
     * (revision 167): a session this step adds live or confirms then arms nothing ([LossRules.armReseal]). The traces step
     * each input alone, so it is false there.
     */
    fun step(
        set: PeerSessions,
        event: SessionEvent,
        ctx: SendContext,
        policy: SessionSetPolicy = SessionSetPolicy(),
        afterRun: Boolean = false,
    ): SessionStep {
        val b = StepBuilder(set, ranBefore = afterRun)
        timeOf(event)?.let { LossRules.redeclareUnheld(b, it) }
        when (event) {
            is SessionEvent.InitArrived -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
                StepHandlers.onInit(b, event, ctx, policy)
            }

            is SessionEvent.FrameOpened -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
                StepHandlers.onOpened(b, event, ctx, policy)
            }

            is SessionEvent.Sealed -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
                b.set = LeaveRules.touch(b.set, event.id, event.now)
            }

            is SessionEvent.Undecryptable -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
                StepHandlers.onUndecryptable(b, event, policy)
            }

            is SessionEvent.DowngradeRefused -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
                StepHandlers.onDowngradeRefused(b, event, policy)
            }

            is SessionEvent.Started -> {
                LeaveRules.sweep(b, event.at, ctx, policy)
                StepHandlers.onStarted(b, event, ctx, policy)
            }

            is SessionEvent.RestoredAnswered -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
                StepHandlers.onRestoredAnswered(b, event, policy)
            }

            is SessionEvent.Wiped -> {
                b.set = PeerSessions.EMPTY.copy(stateLost = true)
            }

            is SessionEvent.Restarted -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
            }

            is SessionEvent.Tick -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
            }

            is SessionEvent.OweUnreadable -> {
                LeaveRules.sweep(b, event.now, ctx, policy)
                StepHandlers.onOweUnreadable(b, event, policy)
            }
        }
        timeOf(event)?.let { LossRules.retryStanding(b, it, policy) }
        return b.build()
    }

    /**
     * Revision 67's count of the 6 h floor held by a stamp ahead of this phone's clock by [LossRules.AHEAD_SKEW_MS] or less
     * (one further ahead ends the floor, [LossRules.floorOpen]): whether [event] would have declared a loss
     * ([SessionEffect.DeclareLoss]: the heuristic, the lock or the retry) but the floor held it, with
     * [PeerSessions.lossDeclaredAt] ahead of the event's instant. The model's count seam. Pure and diagnostic only: it runs
     * [step] twice, the second time with the floor's stamp cleared (nothing but [LossRules.floorOpen] reads it), and
     * neither result is kept. A state loss's mint skips the floor and is no [SessionEffect.DeclareLoss], so it never counts.
     */
    internal fun floorHeldAhead(
        set: PeerSessions,
        event: SessionEvent,
        ctx: SendContext,
        policy: SessionSetPolicy = SessionSetPolicy(),
    ): Boolean {
        val now = timeOf(event) ?: return false
        val stamp = set.lossDeclaredAt ?: return false
        if (now >= stamp) return false

        fun declares(s: PeerSessions) = step(s, event, ctx, policy).effects.any { it is SessionEffect.DeclareLoss }
        return !declares(set) && declares(set.copy(lossDeclaredAt = null))
    }

    /**
     * The instant of a timed event, for the after-event rules: `standingRetryMs` runs after the handler, so a frame
     * that confirms the declaration or a heard loss that ends it never also retries. A wipe has none.
     */
    private fun timeOf(event: SessionEvent): Long? =
        when (event) {
            is SessionEvent.InitArrived -> event.now
            is SessionEvent.FrameOpened -> event.now
            is SessionEvent.Sealed -> event.now
            is SessionEvent.Undecryptable -> event.now
            is SessionEvent.DowngradeRefused -> event.now
            is SessionEvent.Started -> event.at
            is SessionEvent.RestoredAnswered -> event.now
            is SessionEvent.Restarted -> event.now
            is SessionEvent.Tick -> event.now
            is SessionEvent.OweUnreadable -> event.now
            is SessionEvent.Wiped -> null
        }

    /**
     * §5 for the next seal toward the peer, with §1 (never start classical) and revision 1's upgrade. [carriesInit] is
     * false for a frame that can't carry an init (an unsigned tick, a walkie chunk, pqxdh §6): it never starts one, and it
     * goes under the first live session in §5's order, never our own pending one, which the peer can't open without its
     * init; with none live it is [SendChoice.NotSent], not sent and not held (revisions 49 and 52). A [SendChoice.Start]
     * while [PeerSessions.standing], or while a declaration is owed, is a flagged start; [SessionEvent.Started] records it
     * so.
     */
    @Suppress("UNUSED_PARAMETER", "UnusedParameter") // [policy] holds no send rule yet; kept so a revision can add one
    fun sendSession(
        set: PeerSessions,
        ctx: SendContext,
        policy: SessionSetPolicy = SessionSetPolicy(),
        carriesInit: Boolean = true,
    ): SendChoice = SendRules.choose(set, ctx, carriesInit)

    /**
     * §6 (revision 175 as amended, the maintainer, 2026-12-18): what the user's on-demand reset toward the peer does, read
     * on [set] as the seal's Tick leaves it at [now]. A query, not an input: the core still sees only the flagged start a
     * mint makes, or the seal a fold makes (revision 38).
     *
     * A declaration owed folds it into the debt ([OnDemandReset.FOLD_INTO_DEBT]), whatever stands. A standing declared
     * session minted less than [LossRules.ON_DEMAND_FOLD_MS] ago, by its `initAt` and this phone's clock, folds it into
     * that declaration ([OnDemandReset.FOLD_INTO_STANDING]): Android's set soak, seed 810, where a second declaration
     * minted in the restore's own step met the peer's crossing one and the pair split when the restore's id sorted first.
     * Read as [LossRules.minuteEnded] reads the burst minute: a stamp ahead of the clock by up to
     * [LossRules.AHEAD_SKEW_MS] is still within the minute, and one further ahead has ended it (a clock stepped back past
     * the skew bound would otherwise fold every reset until it caught up, as §8 reads a stamp ahead). From the minute on,
     * or with nothing standing, it mints ([OnDemandReset.MINT]), and a fresh declaration replaces the standing one: a
     * user still stuck then gets a new session, which can move the pair out of §13's stuck shapes (iOS's model: folding
     * always cost DMs there).
     */
    fun onDemandReset(
        set: PeerSessions,
        now: Long,
    ): OnDemandReset {
        if (set.owedDeclaration != null || set.owesStateLoss) return OnDemandReset.FOLD_INTO_DEBT
        val declared = set.declared?.let(set::session) ?: return OnDemandReset.MINT
        val ended = LossRules.minuteEnded(declared.initAt, now, LossRules.ON_DEMAND_FOLD_MS)
        return if (ended) OnDemandReset.MINT else OnDemandReset.FOLD_INTO_STANDING
    }

    /** Revision 168 (§6): whether a re-send toward the peer must have its declaration minted first ([SendRules.declaresFirst]). */
    fun declaresFirst(
        set: PeerSessions,
        ctx: SendContext,
        carriesInit: Boolean = true,
    ): Boolean = SendRules.declaresFirst(set, ctx, carriesInit)

    /**
     * The session a seal that can carry an init would go under if it started nothing: §5's first candidate, the declared
     * session alone while it stands, none while a state loss is owed. Never a [SendChoice.Start]: what a reader of the
     * send session's view (`RatchetSessions.setView`, the scope export, the debug dump) means, whatever the next frame's kind.
     */
    fun viewSession(
        set: PeerSessions,
        ctx: SendContext,
    ): SessionId? = SendRules.topCandidate(set, ctx)?.id

    /** §4: the order a frame with no init is tried in, at most the cap. */
    fun trialOrder(
        set: PeerSessions,
        ctx: SendContext,
        policy: SessionSetPolicy = SessionSetPolicy(),
    ): List<SessionId> = SendRules.trialOrder(set, ctx, policy)

    /** §4 (revision 2): how a frame's per-session outcomes combine when no session opened it. */
    fun combine(outcomes: List<TrialOutcome>): TrialVerdict = LossRules.combine(outcomes)

    /**
     * §10: a §7 row's root and previous root become sessions, each named by [SessionId.ofRootTag]. The root is live if
     * the peer started it or it is confirmed, pending if it is our unconfirmed init; a peer-started root takes its
     * `establishedAt` as its `at`. The previous root is receive-only, has no `at`, and drops at its expiry; one already
     * past it at [now] isn't migrated. Arrival and activity are the migration's instant. Each keeps its row's alias
     * where the row still holds the ephemeral (revision 5). [stateLost]: this phone lost its state outside the set (an
     * iPhone reinstall, a restore that lost its membership); the migrated set starts that standing (§6, revision 4).
     *
     * The peer's §7 row also carries its reset stamps, both this phone's clock: [lastUnreadableResetAt] (ADR 023's 6 h
     * floor) and [lastResetSentAt] (our last reset sent). The newer becomes [PeerSessions.lossDeclaredAt], so the 6 h
     * floor carries over (revision 11): a pair that entered the set just after a §7 reset can't declare again inside
     * ADR 023's 6 h.
     *
     * A pending row marked [MigratedSession.flagged], our own unconfirmed flagged reset, becomes the declared session,
     * flagged and standing (revision 41): migrated as plain pending, the peer's next plain init would be added live and
     * win §5's order, so the peer would never hear the loss. Its standing ends as any other does.
     */
    fun migrate(
        rows: List<MigratedSession>,
        now: Long,
        policy: SessionSetPolicy = SessionSetPolicy(),
        stateLost: Boolean = false,
        lastUnreadableResetAt: Long? = null,
        lastResetSentAt: Long? = null,
    ): PeerSessions {
        val sessions =
            rows
                .filter { it.expiresAt == null || it.expiresAt > now }
                .distinctBy { it.rootTag }
                .map { migrated(it, now) }
                .take(policy.cap)
        // Revision 41: our own unconfirmed flagged reset is the declared session, standing. A state loss's standing only
        // when [stateLost] says so; then the reset joins it as its declared session.
        val declared = sessions.firstOrNull { it.flagged && it.ours && it.state == SessionState.PENDING }?.id
        return PeerSessions(
            sessions = sessions,
            stateLost = stateLost,
            declared = declared,
            lossDeclaredAt = listOfNotNull(lastUnreadableResetAt, lastResetSentAt).maxOrNull(),
        )
    }

    private fun migrated(
        row: MigratedSession,
        now: Long,
    ): Session {
        val previous = row.expiresAt != null
        return Session(
            id = SessionId.ofRootTag(row.rootTag),
            kind = row.kind,
            ours = row.ours,
            state =
                when {
                    previous -> SessionState.RECEIVE_ONLY
                    row.ours && row.pending -> SessionState.PENDING
                    else -> SessionState.LIVE
                },
            flagged = !previous && row.ours && row.pending && row.flagged,
            // Revision 53: our own unconfirmed init takes the row's `establishedAt` as its `at`, or the entry's time when
            // the row has none, so §6's 48 h retry of a declaration that entered by migration has a stamp to run from.
            initAt = if (previous) null else row.at ?: now.takeIf { row.ours && row.pending },
            arrivedAt = now,
            addedAt = now,
            lastActivityAt = now,
            agingSince = null,
            prekeys = row.prekeys,
            rootTag = row.rootTag,
            migrated = true,
            expiresAt = row.expiresAt,
            alias = row.alias,
        )
    }
}
