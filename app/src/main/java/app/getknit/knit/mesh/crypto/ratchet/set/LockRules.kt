package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.InitArrived

/**
 * §3's downgrade lock as §6 reads it: a refused init declares at most once in 48 h, and a refused flagged init still
 * re-seals once. Revision 26 (iOS's Q-d) keys the declaration by the refused init's id ([PeerSessions.lockRefusedIds],
 * in [StepHandlers.onInit], so the declaration it causes is in the same committed step), and by frame id
 * ([PeerSessions.lockRefusals]) only for a caller's frame that carries no init.
 *
 * A refusal is recorded only once a declaration covers it: it declared, or a declaration of this phone's stood or was
 * owed when it came (revisions 27 and 28). A refusal the 6 h floor alone held back is not recorded, so the next frame
 * carrying that init after the floor declares: the floor delays a lock declaration and never swallows it. Recorded
 * whatever happened (the core before revision 26), a floor-held refusal left the pair dark until the peer started
 * another init; keyed by frame id alone, late copies of an answered init would declare every 6 h for 48 h.
 *
 * The re-seal keeps its own memory ([PeerSessions.lockResealedIds], revision 17's D3): the declaration's record no
 * longer covers a floor-held refusal, so without it every floor-held copy of a flagged init would re-seal.
 *
 * All three lists live 48 h, each bounded at [SessionSetPolicy.lockListMax], newest kept (revision 5), and persist with
 * the per-peer state (revisions 30 and 31, §10): a restart forgets none of them, so a late copy of an answered init
 * can't declare again after one. A burst past the bound may count a copy once more, under the 6 h floor.
 *
 * Every lock declaration takes the 6 h floor and the standing gate, a refused flagged init's included: gate 1 left
 * option (k) off (revision 21), so its floor skip, its persisted skip stamp and its one-minute gap left with it.
 */
internal object LockRules {
    /**
     * §6 with the session-set contract's revisions 189 and 190: whether [set]'s owed declaration may be minted by a seal
     * under [ctx]. A lock's debt ([LossCause.LOCK]) toward a peer kept only through a roster waits while the group-only
     * budget is empty ([SendContext.lockDebtMints] false): that seal goes as it would with no debt, unflagged, and the debt
     * stays owed, its 6 h floor stamp with it. Any other cause mints whatever the budget.
     */
    fun owesMint(
        set: PeerSessions,
        ctx: SendContext,
    ): Boolean {
        val owed = set.owedDeclaration ?: return false
        return owed != LossCause.LOCK || ctx.lockDebtMints
    }

    /**
     * The session-set contract's revisions 189 and 190, as their build's review read them: whether a flagged start on [set]
     * (as the seal's Tick left it) is the mint of the lock's own debt, the one a group-only token pays for. The lock's debt
     * is owed ([LossCause.LOCK]), this seal may mint it ([SendContext.lockDebtMints]), and nothing stands: a standing, a
     * state loss's included, flags the start whatever the budget holds, so its mint covers the lock's debt and spends no
     * token. Pure: the port reserves the token when this holds and the peer draws on the budget.
     */
    fun mintsLockDebt(
        set: PeerSessions,
        ctx: SendContext,
    ): Boolean = set.owedDeclaration == LossCause.LOCK && !set.standing && ctx.lockDebtMints

    /** Whether a declaration already covers the refused init [id] within [SessionSetPolicy.lockDedupMs]. */
    fun counted(
        set: PeerSessions,
        id: SessionId,
    ): Boolean = set.lockRefusedIds.any { it.id == id }

    /** Whether the refused flagged init [id] already ran the receiver's re-seal within [SessionSetPolicy.lockDedupMs]. */
    fun resealed(
        set: PeerSessions,
        id: SessionId,
    ): Boolean = set.lockResealedIds.any { it.id == id }

    /**
     * §3's lock refused the init [ev] in [StepHandlers.onInit]: it declares unless a declaration already covers it
     * (revision 26), and a flagged one runs the receiver's re-seal (revision 4, law with no switch since revision 22)
     * once per id (revision 17, D3), whether or not it declared, so a refused init riding every frame of the peer's
     * pending session can't re-seal per frame.
     */
    fun refusedInit(
        b: StepBuilder,
        ev: InitArrived,
        policy: SessionSetPolicy,
    ) = refused(b, ev.id, ev.flagged, ev.now, policy)

    /** One refusal of the init [id], however it reached the core (revision 30): [refusedInit]'s rule. */
    private fun refused(
        b: StepBuilder,
        id: SessionId,
        flagged: Boolean,
        now: Long,
        policy: SessionSetPolicy,
    ) {
        if (!counted(b.set, id) && covers(b, now, policy)) {
            b.set = b.set.copy(lockRefusedIds = (b.set.lockRefusedIds + IdStamp(id, now)).takeLast(policy.lockListMax))
        }
        if (flagged && !resealed(b.set, id)) {
            b.set = b.set.copy(lockResealedIds = (b.set.lockResealedIds + IdStamp(id, now)).takeLast(policy.lockListMax))
            LossRules.requestReseal(b, now, policy)
        }
    }

    /**
     * A caller's [SessionEvent.DowngradeRefused]. With the init's id it is keyed by that id and runs as [refusedInit]
     * does (revision 30): a no-op for an id a declaration already covers, else recorded once one does (revision 26),
     * and a flagged one re-seals once per id. With no id (a frame that carries no init) it is keyed by its frame id,
     * under the same covering rule, and re-seals nothing.
     */
    fun refusedFrame(
        b: StepBuilder,
        ev: SessionEvent.DowngradeRefused,
        policy: SessionSetPolicy,
    ) {
        val id = ev.id
        if (id != null) {
            refused(b, id, ev.flagged, ev.now, policy)
            return
        }
        if (b.set.lockRefusals.any { it.frameId == ev.frameId }) return
        if (covers(b, ev.now, policy)) {
            b.set = b.set.copy(lockRefusals = (b.set.lockRefusals + FrameStamp(ev.frameId, ev.now)).takeLast(policy.lockListMax))
        }
    }

    /**
     * §6's lock: whether a declaration covers a refusal at [now], declaring if it can. A standing covers it and mints
     * nothing (revision 3: the declared init already rides every frame, and a re-served refused frame would mint a loss
     * each time); a state-loss standing with no declared session yet counts as standing (revision 27), and so does any
     * declaration owed but not yet minted ([PeerSessions.owedDeclaration], revision 28). Otherwise one refusal declares
     * under the 6 h floor (revision 3), and is owed until the caller's flagged start. A closed floor covers nothing
     * (revision 26): the refusal stays unrecorded.
     */
    private fun covers(
        b: StepBuilder,
        now: Long,
        policy: SessionSetPolicy,
    ): Boolean {
        if (b.set.standing || b.set.owedDeclaration != null) return true
        if (!LossRules.floorOpen(b.set, now, policy)) return false
        b.set = b.set.copy(lossDeclaredAt = now, owedDeclaration = LossCause.LOCK)
        b.emit(SessionEffect.DeclareLoss(LossCause.LOCK))
        return true
    }
}
