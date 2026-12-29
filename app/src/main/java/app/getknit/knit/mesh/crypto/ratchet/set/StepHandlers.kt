package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.DowngradeRefused
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.FrameOpened
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.InitArrived
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.RestoredAnswered
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Started
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Undecryptable

/**
 * One handler per event, each the thin flow over the clauses in [AddRules], [LossRules], [LeaveRules] and [SendRules].
 * [SessionSet.step] has already run [LeaveRules.sweep] at the event's instant.
 */
internal object StepHandlers {
    /**
     * §3 then §6. Effects in order: `Refused`, or `Added`, `Replay`, then `LossHeard` and `Reseal` for a loss (or
     * `Reseal` alone for any other flagged init: option (b)'s, or an overtaken one, revision 62), then the cap's `Dropped`.
     */
    fun onInit(
        b: StepBuilder,
        ev: InitArrived,
        ctx: SendContext,
        policy: SessionSetPolicy,
    ) {
        val refusal =
            AddRules.namedBy(b.set, ev)
                ?: refusal(ev, RefusalReason.UNSIGNED) { AddRules.refusesUnsigned(ev) }
                ?: refusal(ev, RefusalReason.LOCK) { AddRules.refusesDowngrade(ev) }
        if (refusal != null) {
            b.emit(refusal)
            if (refusal.reason == RefusalReason.LOCK) LockRules.refusedInit(b, ev, policy)
            return
        }
        val decision = AddRules.decide(b.set, ev, policy)
        if (decision.loss) b.set = LossRules.retireLive(b.set)
        b.set =
            b.set.copy(
                sessions =
                    b.set.sessions + peerSession(ev, decision.state).copy(heardLoss = decision.loss, openUncounted = decision.predatesLoss),
            )
        b.emit(SessionEffect.Added(ev.id, decision.state))
        b.emit(SessionEffect.Replay(ev.id))
        if (decision.loss) b.emit(SessionEffect.LossHeard(ev.id))
        if (decision.loss || decision.reseal) {
            LossRules.requestReseal(b, ev.now, policy, refund = ResealRefund(ev.rootTag, ev.now).takeIf { decision.loss })
        }
        // Revision 167: an unflagged init added live is a session that became live with no §6 run of its own. One added
        // receive-only arms nothing, and a flagged one draws its own run above.
        if (!ev.flagged && decision.state == SessionState.LIVE) LossRules.armReseal(b, ev.now, policy)
        LeaveRules.evictPastCap(b, ev.id, ev.now, ctx, policy)
    }

    private inline fun refusal(
        ev: InitArrived,
        reason: RefusalReason,
        refuses: () -> Boolean,
    ): SessionEffect.Refused? = if (refuses()) SessionEffect.Refused(ev.id, reason) else null

    private fun peerSession(
        ev: InitArrived,
        state: SessionState,
    ) = Session(
        id = ev.id,
        kind = ev.kind,
        ours = false,
        state = state,
        flagged = ev.flagged,
        initAt = ev.at,
        arrivedAt = ev.now,
        addedAt = ev.now,
        lastActivityAt = ev.now,
        agingSince = null,
        prekeys = null,
        rootTag = ev.rootTag,
        migrated = false,
        alias = ev.alias,
    )

    /** Our own init: added pending; a flagged one (or any while a declaration stands) declares (§6). */
    fun onStarted(
        b: StepBuilder,
        ev: Started,
        ctx: SendContext,
        policy: SessionSetPolicy,
    ) {
        val known = listOf(ev.alias, ev.id).any { b.set.named(it) != null || b.set.isDropped(it) }
        if (known) return
        val flagged = LossRules.startsFlagged(b.set, ev.flagged, ctx)
        val session =
            Session(
                id = ev.id,
                kind = ev.kind,
                ours = true,
                state = SessionState.PENDING,
                flagged = flagged,
                initAt = ev.at,
                arrivedAt = ev.at,
                addedAt = ev.at,
                lastActivityAt = ev.at,
                agingSince = null,
                prekeys = ev.prekeys,
                rootTag = ev.rootTag,
                migrated = false,
                alias = ev.alias,
            )
        b.set = b.set.copy(sessions = b.set.sessions + session)
        if (flagged) b.set = LossRules.declare(b.set, ev.id, ev.at)
        b.emit(SessionEffect.Added(ev.id, SessionState.PENDING))
        LeaveRules.evictPastCap(b, ev.id, ev.at, ctx, policy)
    }

    /**
     * §4 and §7: activity under the session, option (b)'s stamp, a confirmation (which ends a standing declaration on
     * its own session and re-seals our own unacked 48 h under the burst bound, revision 5's G2, refunding by the declared
     * session, revision 163; any other confirmation of our start arms a run a minute on, revision 167),
     * then the age clocks for a frame with no init, unless it opened under a migrated previous root (pz9g: a
     * `prevRoot` drain is no evidence about the current era). The open order (revision 118) counts the same opens, a
     * migrated previous root's drain aside, whether the frame carried an init or not. Never adds or removes a session.
     */
    fun onOpened(
        b: StepBuilder,
        ev: FrameOpened,
        ctx: SendContext,
        policy: SessionSetPolicy,
    ) {
        val session = b.set.session(ev.id) ?: return
        b.set = LeaveRules.touch(b.set, ev.id, ev.now)
        b.set = LeaveRules.notePeerSentAt(b.set, ev.id, ev.sentAt)
        b.set = b.set.copy(declaredSentAt = LossRules.answerStamp(b.set, ev.id, ev.sentAt))
        if (session.expiresAt == null) b.set = LeaveRules.noteOpen(b.set, ev.id)
        if (LossRules.confirms(session, ev.fresh)) {
            val endsDeclaration = b.set.declared == ev.id
            b.set =
                b.set.copy(
                    sessions = b.set.sessions.map { if (it.id == ev.id) it.copy(state = SessionState.LIVE) else it },
                    declared = if (b.set.declared == ev.id) null else b.set.declared,
                    stateLost = b.set.stateLost && b.set.declared != ev.id,
                )
            b.emit(SessionEffect.Confirmed(ev.id))
            if (endsDeclaration) {
                // Revision 163: the refund names the declared session, the one scope of ours the answering peer reads.
                LossRules.requestReseal(
                    b,
                    ev.now,
                    policy,
                    refund = ResealRefund(lossSessionTag = session.rootTag, recordedAt = ev.now),
                )
            } else {
                // Revision 167: our own start confirmed is a session that became live. Outside G2's run (now or at the
                // minute's end) it arms one, a declaration whose standing a heard loss already ended included (D2 drew
                // nothing there).
                LossRules.armReseal(b, ev.now, policy)
            }
        }
        if (!ev.carriedInit && session.expiresAt == null) {
            b.set = LeaveRules.startAgeClocks(b.set, ev.id, ev.sentAt, ev.now, ctx)
        }
    }

    /** §4 and §6: a counted frame joins the heuristic; a duplicate, a bad header or an aged-out id never does. */
    fun onUndecryptable(
        b: StepBuilder,
        ev: Undecryptable,
        policy: SessionSetPolicy,
    ) {
        if (AddRules.droppedNames(b.set, ev.names)) return
        if (LossRules.combine(ev.outcomes) != TrialVerdict.UNDECRYPTABLE) return
        LossRules.countUndecryptable(b, ev.frameId, ev.now, policy)
    }

    /** Revision 77 §1: the port's count of three toward an admitted peer with no rows owes the heuristic's declaration. */
    fun onOweUnreadable(
        b: StepBuilder,
        ev: SessionEvent.OweUnreadable,
        policy: SessionSetPolicy,
    ) = LossRules.oweUnreadable(b, ev.now, policy)

    fun onDowngradeRefused(
        b: StepBuilder,
        ev: DowngradeRefused,
        policy: SessionSetPolicy,
    ) = LockRules.refusedFrame(b, ev, policy)

    /**
     * Option (d), law since revision 5: the restored aliases join the dropped list (each as its own id too, its root
     * being unknown); one a held session carries is skipped.
     */
    fun onRestoredAnswered(
        b: StepBuilder,
        ev: RestoredAnswered,
        policy: SessionSetPolicy,
    ) {
        var dropped = b.set.dropped
        for (alias in ev.ids.filter { b.set.named(it) == null }) {
            dropped = LeaveRules.remember(dropped, DroppedId(alias, ev.now, DropReason.ANSWERED, alias), policy)
        }
        b.set = b.set.copy(dropped = dropped)
    }
}
