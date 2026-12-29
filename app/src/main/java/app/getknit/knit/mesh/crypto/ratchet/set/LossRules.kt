package app.getknit.knit.mesh.crypto.ratchet.set

/**
 * A step under construction: the set so far and the effects in emission order. Local to one pure step. [ranBefore]: a §6
 * run already went in the port's step before this core step began ([SessionSet.step]'s `afterRun`, revision 167).
 */
internal class StepBuilder(
    var set: PeerSessions,
    private val ranBefore: Boolean = false,
) {
    private val effects = mutableListOf<SessionEffect>()

    fun emit(effect: SessionEffect) {
        effects += effect
    }

    /**
     * Whether a §6 run of either kind, a loss's ([SessionEffect.Reseal]) or an armed one ([SessionEffect.ArmedReseal]), has
     * gone in this step so far, or before it in the port's step (revision 167): what the step then adds or confirms, that
     * run covers, since the port seals it only after the step commits. By the step, never by `resealAt == now`.
     */
    val ran: Boolean get() = ranBefore || effects.any { it.isResealRun }

    /**
     * §6 (revision 175 as amended): a standing's declared session is held. A standing starts no init but the ones that
     * replace it, so nothing else would make it a send session; [SendRules.topCandidate] reads the declared session as
     * the send session on this. §7 never drops it (the cap and the age clock spare the send session).
     */
    fun build(): SessionStep {
        val declared = set.declared
        check(declared == null || set.session(declared) != null) { "§6: the declared session $declared is not held" }
        return SessionStep(set, effects.toList())
    }
}

/** §6, a declared loss, heard and declared, one clause per function. */
internal object LossRules {
    /**
     * §6, on a heard loss: every live session with the peer goes receive-only (a pending one of ours stays pending, its
     * init rides every frame), and our standing declaration ends (the heard-loss exception), with option (w)'s and
     * option (b)'s stamp. An owed state loss ([PeerSessions.owesStateLoss]) survives it (revision 11): only minting its
     * init settles it, and the heard loss itself is still added live ([AddRules.decide] puts a loss before (a)'s and
     * (w)'s receive-only clause). The heuristic's count restarts, as on our own declaration: frames counted against the
     * sessions just retired say nothing about the new one.
     *
     * Revision 181 (as amended by 182): a heard loss leaves every owed declaration owed ([PeerSessions.owedDeclaration],
     * revision 28): the heuristic's and the 48 h retry's, including one made while a minted state-loss standing stood,
     * which this heard loss ends; and the lock's, owed until this phone is ready to mint it ([LockRules]). The debt keeps
     * its cause and its stamps (the 6 h floor's and the retry's), and the caller mints it as soon as this phone is
     * ready. Revision 7 cleared it, on the premise that the heard init is the peer's declaration still standing, so
     * confirming it would draw the peer's re-seal. A re-served declaration the peer had already ended draws none, and the
     * cleared debt left its floor holding back the declaration the pair needed (the soak's seed 838, 35 DMs). Keeping it
     * costs a needless declaration when the heard one did stand (the heard-loss measurement: 63 in the soak's 1,000
     * seeds), and abandons nothing.
     */
    fun retireLive(set: PeerSessions): PeerSessions =
        set.copy(
            sessions =
                set.sessions.map { if (it.state == SessionState.LIVE) it.copy(state = SessionState.RECEIVE_ONLY) else it },
            declared = null,
            stateLost = set.owesStateLoss,
            declaredSentAt = null,
            undecryptable = emptyList(),
        )

    /**
     * §6 (revision 2), the burst bound: the re-seal and the seed flush run at most once per [SessionSetPolicy.
     * resealMinIntervalMs]. Inside the minute the loss still applies at once and the re-seal waits for the minute's end
     * ([LeaveRules.sweep] emits it). Whether the minute has ended is [minuteEnded]'s to say.
     *
     * [refund] is the request's cause when it refunds (revision 127: a heard loss, our own confirmed declaration), else
     * null. Either way it becomes [PeerSessions.pendingRefund] (a newer cause replacing an older one, a refund-less request
     * leaving it), which stays until the port has acted on it in a run (`RatchetSessions.settleResealRefund`).
     */
    fun requestReseal(
        b: StepBuilder,
        now: Long,
        policy: SessionSetPolicy,
        refund: ResealRefund? = null,
    ) {
        val stamp = b.set.resealAt
        if (stamp == null || minuteEnded(stamp, now, policy.resealMinIntervalMs)) {
            // Revision 167: a loss's run that goes at once clears an armed run's due time; it covers that run.
            b.set = b.set.copy(resealAt = now, resealDueAt = null, pendingRefund = refund ?: b.set.pendingRefund)
            b.emit(SessionEffect.Reseal)
        } else {
            // Deferred to the minute's end: an assignment, never the sooner of the two (revision 167). It replaces an armed
            // run's due time, even a sooner one, which this run covers; a sooner armed time kept after a clock step back
            // would run the loss as an armed run, with no seed flush and no stamp.
            b.set = b.set.copy(resealDueAt = stamp + policy.resealMinIntervalMs, pendingRefund = refund ?: b.set.pendingRefund)
        }
    }

    /**
     * Revision 167 (§6): a session with the peer became live on this phone (an unflagged init added live, or our own start
     * confirmed outside G2's run) with no §6 run of its own, so one run falls due [SessionSetPolicy.resealMinIntervalMs] on,
     * unless one is due sooner. It is an ordinary run over every unacked DM, refunds nothing, and stamps no burst minute
     * ([LeaveRules.sweep] emits it as [SessionEffect.ArmedReseal], which flushes the seeds only with a DM to seal).
     *
     * - Nothing is armed once a run of either kind went in the step ([StepBuilder.ran]): the port seals that run after the
     *   step commits, under the send session the step leaves, so it covers the new session.
     * - A loss's deferred run (due exactly [PeerSessions.resealAt] plus the minute) covers the arm, which leaves its due time
     *   alone. An arm from a later step in the very millisecond a loss's run stamped would land on that due time and read as
     *   the loss's, so it takes the next millisecond; it waits for that minute anyway.
     * - The due time persists ([PeerSessions.resealDueAt]), so a restart keeps it. Entry ([SessionSet.migrate]) arms nothing.
     */
    fun armReseal(
        b: StepBuilder,
        now: Long,
        policy: SessionSetPolicy,
    ) {
        if (b.ran) return
        val interval = policy.resealMinIntervalMs
        val stamp = b.set.resealAt
        if (b.set.lossRunDeferred(interval)) return
        val at = now + interval + if (stamp == now) 1 else 0
        b.set = b.set.copy(resealDueAt = minOf(b.set.resealDueAt ?: Long.MAX_VALUE, at))
    }

    /**
     * §6's burst bound, its minute: whether the minute stamped at [stamp] (this phone's clock) has ended at [now]. Every
     * reader of [PeerSessions.resealAt] goes through here: the deferral in [requestReseal] and the deferred re-seal in
     * [LeaveRules.sweep]. With no stamp there is no minute.
     *
     * A stamp ahead of this phone's clock by more than [AHEAD_SKEW_MS] means the minute has ended (revisions 63 and 67).
     * After the clock steps back that far, the deferred re-seal runs at the next pass and the minute is stamped again at
     * the new time. Read as plain elapsed time, a step back would hold every later re-seal until the clock passed the
     * stamp again, for as long as the step (the model held one for 228 h). A stamp ahead by [AHEAD_SKEW_MS] or less is a
     * small step back, which keeps the minute in force at most that much longer (revision 67). An equal stamp is a minute
     * just begun.
     *
     * The 6 h floor ([floorOpen]) reads a stamp ahead the same way (revisions 65 §8 and 67).
     *
     * TODO(session-set step 3c): the answer bound (§6, revision 54) sits in the port, at `IntroSync`'s
     *  `IntroPurpose.ANSWER`, with a minute of its own, kept apart from this one. Under revision 63 it reads that minute
     *  the same way: call this with its own stamp and 60 s, so a stamp ahead of the clock ends it too.
     */
    fun minuteEnded(
        stamp: Long?,
        now: Long,
        intervalMs: Long,
    ): Boolean = stamp == null || stamp - now > AHEAD_SKEW_MS || now - stamp >= intervalMs

    /** §6's on-demand fold window (revision 175 as amended, [SessionSet.onDemandReset]): the minute after the declaration's mint. */
    const val ON_DEMAND_FOLD_MS = 60_000L

    /**
     * How far ahead of this phone's clock a bound's stamp may sit and still hold it (revision 67): `Protocol.MAX_FUTURE_SKEW_MS`,
     * 5 min, kept here so the pure core imports no wire constant (`SessionSetLossTest` pins the two equal).
     */
    const val AHEAD_SKEW_MS = 5 * 60_000L

    /**
     * §6, a declaration stands from our flagged start: every other session, pending ones included, goes receive-only
     * (an earlier declared session too, which this one replaces); the 6 h floor is stamped; the heuristic's count
     * restarts; option (b)'s stamp belongs to the old one. Revision 29: every mint of a flagged init stamps the floor
     * here, at [at]. A heuristic, lock or retry declaration has already stamped it when it was made
     * ([countUndecryptable], [LockRules], [retryStanding]), so an owed one held the floor while it waited, and its mint
     * stamps it again. A state loss skips the floor (revision 2) and stamps it only here, at its mint, not at the wipe.
     * Option (w)'s standing after a state loss is joined, not ended: [PeerSessions.stateLost] stays set until the
     * standing ends. The flagged start is the mint of any owed declaration, so [PeerSessions.owedDeclaration] clears
     * (revision 28). [PeerSessions.retryAt] clears (revision 178): each declaration's 48 h wait runs from its own `initAt`
     * until [retryStanding] restarts it, so a restart stamp the replaced one left never shortens the new one's.
     */
    fun declare(
        set: PeerSessions,
        id: SessionId,
        at: Long,
    ): PeerSessions =
        set.copy(
            sessions = set.sessions.map { if (it.id == id) it else it.copy(state = SessionState.RECEIVE_ONLY) },
            declared = id,
            lossDeclaredAt = at,
            undecryptable = emptyList(),
            declaredSentAt = null,
            owedDeclaration = null,
            retryAt = null,
        )

    /**
     * §6: an init this phone starts while a declaration stands, or while one is owed and may be minted ([LockRules.owesMint]), is
     * flagged (revision 30): it is that declaration, and [declare] clears the debt. A lock's debt the group-only budget
     * holds back flags nothing (revisions 189 and 190).
     */
    fun startsFlagged(
        set: PeerSessions,
        flagged: Boolean,
        ctx: SendContext,
    ): Boolean = flagged || set.standing || LockRules.owesMint(set, ctx)

    /** pz9g within a session: only a fresh open confirms, and only our own pending session. */
    fun confirms(
        session: Session,
        fresh: Boolean,
    ): Boolean = fresh && session.ours && session.state == SessionState.PENDING

    /**
     * Option (b)'s stamp (law, §3): the smallest peer `sentAt` opened under our declared session while it stands. The
     * minimum, not the first seen: custody delivers out of order, and the earliest answer is the one every older init
     * predates. Returns the stamp to keep.
     */
    fun answerStamp(
        set: PeerSessions,
        id: SessionId,
        sentAt: Long?,
    ): Long? {
        if (sentAt == null || set.declared != id) return set.declaredSentAt
        return set.declaredSentAt?.let { minOf(it, sentAt) } ?: sentAt
    }

    /**
     * ADR 023's 6 h floor on our own declarations, our clock. A lock declaration takes it too (revision 3). A stamp ahead of
     * this phone's clock by more than [AHEAD_SKEW_MS] means the floor has ended (revisions 65 §8 and 67), as it does for the
     * minutes ([minuteEnded]): after such a step back the next event may declare, rather than every declaration waiting for
     * the clock to pass the stamp again for as long as the step. A stamp ahead by less still holds it;
     * [SessionSet.floorHeldAhead] counts those holds.
     */
    fun floorOpen(
        set: PeerSessions,
        now: Long,
        policy: SessionSetPolicy,
    ): Boolean = minuteEnded(set.lossDeclaredAt, now, policy.undecryptableFloorMs)

    /**
     * §6's retry (revision 5, always on since revision 22): our declared session has stood unconfirmed for
     * [SessionSetPolicy.standingRetryMs] since its wait began ([PeerSessions.retryWaitStamp]: the declared session's
     * `initAt`, its flagged start, until [retryStanding] restarts the wait, then `retryAt` alone, which [declare] clears at
     * each mint), and the 6 h floor is open. Our clock only. Never while a declaration is owed (revision 32): an owed
     * retry isn't emitted again, and the debt keeps its first cause and stamps.
     *
     * §8 (revision 178): a stamp more than [AHEAD_SKEW_MS] ahead of this phone's clock is read as now, so after the clock
     * steps back that far the wait restarts from the corrected clock, and is never due at the step. Read as
     * plain elapsed time, the step would hold the retry for as long as the step; read as ended, the retry would be minted
     * at the step with a stamp older than the declaration it replaces. [retryStanding] writes the restart to `retryAt`;
     * `initAt` is never rewritten, so the fold's minute ([SessionSet.onDemandReset]) and the overtaken test read it as
     * minted. A stamp ahead by the bound or less still counts from itself.
     *
     * Amended the same day: the retry also waits until this phone's clock has passed the declared stamp (`now > initAt`),
     * since one minted earlier would carry an older stamp than the declaration the peer holds, and read as overtaken. The
     * 6 h floor, stamped with the declaration, holds it until 6 h past that stamp. So after a step back the wait is 48 h,
     * or the step's length (since the declaration) plus the 6 h floor if that's longer: the retry falls due at the later
     * of the restart plus 48 h and `initAt` plus 6 h.
     */
    fun retryDue(
        set: PeerSessions,
        now: Long,
        policy: SessionSetPolicy,
    ): Boolean {
        if (set.owedDeclaration != null) return false
        val stamp = set.retryWaitStamp ?: return false
        val since = set.declaredInitAt ?: return false
        val from = if (stamp - now > AHEAD_SKEW_MS) now else stamp
        return now - from >= policy.standingRetryMs && now > since && floorOpen(set, now, policy)
    }

    /**
     * §6 (revision 175 as amended): a stored standing whose declared session isn't held, which only
     * a build before 175 can leave (its cap or age could drop a declared session whose prekeys had moved), re-declares at
     * once, as the 48 h retry does: the standing ends, and the retry is owed with its stamps, whatever the 6 h floor says.
     * Run on loaded state before any rule, so [StepBuilder.build]'s check holds for every transition and never meets it.
     */
    fun redeclareUnheld(
        b: StepBuilder,
        now: Long,
    ) {
        val declared = b.set.declared ?: return
        if (b.set.session(declared) != null) return
        if (b.set.owedDeclaration != null) {
            b.set = b.set.copy(declared = null, declaredSentAt = null)
            return
        }
        b.set = b.set.copy(declared = null, declaredSentAt = null, lossDeclaredAt = now, retryAt = now, owedDeclaration = LossCause.RETRY)
        b.emit(SessionEffect.DeclareLoss(LossCause.RETRY))
    }

    /**
     * Emits [LossCause.RETRY] when [retryDue], stamping the floor and the retry stamp as any declaration does. With nothing
     * owed, a wait [retryDue] restarts from a stamp ahead (revision 178) is first written to [PeerSessions.retryAt], so
     * the restart persists with the step and the wait never moves with the clock again.
     */
    fun retryStanding(
        b: StepBuilder,
        now: Long,
        policy: SessionSetPolicy,
    ) {
        val stamp = b.set.retryWaitStamp
        if (b.set.owedDeclaration == null && stamp != null && stamp - now > AHEAD_SKEW_MS) b.set = b.set.copy(retryAt = now)
        if (!retryDue(b.set, now, policy)) return
        b.set = b.set.copy(lossDeclaredAt = now, retryAt = now, owedDeclaration = LossCause.RETRY)
        b.emit(SessionEffect.DeclareLoss(LossCause.RETRY))
    }

    /** §4 (revision 2): how the per-session outcomes of a frame no session opened combine. */
    fun combine(outcomes: List<TrialOutcome>): TrialVerdict =
        when {
            TrialOutcome.CONSUMED in outcomes -> TrialVerdict.DUPLICATE
            outcomes.isNotEmpty() && outcomes.all { it == TrialOutcome.BAD_HEADER } -> TrialVerdict.BAD_HEADER
            outcomes.all { it in COUNTED } -> TrialVerdict.UNDECRYPTABLE
            else -> TrialVerdict.MIXED
        }

    private val COUNTED = setOf(TrialOutcome.NO_SESSION, TrialOutcome.EPOCH_GONE, TrialOutcome.AEAD_FAIL)

    /**
     * Revision 77 §1 (iOS's `oweUnreadable(now:)`): the port's FSR §7 count of three, toward a peer §1 admits that held no
     * set rows, hands the core this one input, which owes the heuristic's declaration. The member heuristic's guards:
     * nothing while a state loss stands unminted, while a declaration is already owed (the debt keeps its first cause and
     * stamps), or while the 6 h floor holds. Owed, the floor is stamped here; nothing else changes.
     */
    fun oweUnreadable(
        b: StepBuilder,
        now: Long,
        policy: SessionSetPolicy,
    ) {
        if (b.set.owesStateLoss || b.set.owedDeclaration != null || !floorOpen(b.set, now, policy)) return
        b.set = b.set.copy(lossDeclaredAt = now, undecryptable = emptyList(), owedDeclaration = LossCause.UNDECRYPTABLE)
        b.emit(SessionEffect.DeclareLoss(LossCause.UNDECRYPTABLE))
    }

    /**
     * §6's heuristic: [frameId] joins the distinct ids (bounded, oldest out). At the threshold with the floor open, this
     * phone declares: the floor is stamped here, so a peek that is re-run can't declare twice before the caller's
     * flagged start lands. While a state loss is owed nothing counts (revision 11: nothing else is declared toward the
     * peer, and a wipe leaves the floor open), and nor while any other declaration is owed (revision 32: the debt keeps
     * its first cause and stamps). The owed mint clears the count anyway.
     */
    fun countUndecryptable(
        b: StepBuilder,
        frameId: Long,
        now: Long,
        policy: SessionSetPolicy,
    ) {
        if (b.set.owesStateLoss || b.set.owedDeclaration != null) return
        val ids = (b.set.undecryptable - frameId + frameId).takeLast(policy.undecryptableTracked)
        b.set = b.set.copy(undecryptable = ids)
        if (ids.size >= policy.undecryptableThreshold && floorOpen(b.set, now, policy)) {
            b.set = b.set.copy(lossDeclaredAt = now, undecryptable = emptyList(), owedDeclaration = LossCause.UNDECRYPTABLE)
            b.emit(SessionEffect.DeclareLoss(LossCause.UNDECRYPTABLE))
        }
    }
}
