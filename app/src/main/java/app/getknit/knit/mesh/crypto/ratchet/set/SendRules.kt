package app.getknit.knit.mesh.crypto.ratchet.set

/**
 * §5, the send session, and §4's trial order, one clause per function. Nothing here stores a choice: every caller
 * recomputes from the set and the [SendContext] of the moment (p57z rule 5).
 */
internal object SendRules {
    /**
     * §5's candidates: a live session, or a pending one of ours whose init names the peer's current prekeys (its
     * X25519 prekey, and its KEM prekey when the session is post-quantum). A pending row whose prekeys aren't known
     * (a migrated one) is never a candidate.
     */
    fun isCandidate(
        session: Session,
        ctx: SendContext,
    ): Boolean =
        when (session.state) {
            SessionState.LIVE -> true
            SessionState.RECEIVE_ONLY -> false
            SessionState.PENDING -> session.ours && namesCurrentPrekeys(session, ctx)
        }

    private fun namesCurrentPrekeys(
        session: Session,
        ctx: SendContext,
    ): Boolean {
        val named = session.prekeys ?: return false
        if (ctx.peerSpk == null || named.spk != ctx.peerSpk) return false
        return session.kind == Kind.CLASSICAL || (named.kem != null && named.kem == ctx.peerKem)
    }

    /** §5's order: post-quantum before classical, then live before pending, then the smallest id. */
    val candidateOrder: Comparator<Session> =
        compareBy<Session> { if (it.kind == Kind.POST_QUANTUM) 0 else 1 }
            .thenBy { if (it.state == SessionState.LIVE) 0 else 1 }
            .thenBy { it.id }

    /**
     * The session a seal would use if it started nothing: §5's first candidate, or, while our declaration stands, the
     * declared session alone, whatever the peer's prekeys are now (§6, revisions 2 and 175: a standing starts no init, so
     * a prekey move mints nothing). The declared session is always held ([StepBuilder.build] asserts it): §7's age clock
     * and the cap never drop the send session, and only a migrated previous root expires, which is never declared. A
     * state-loss standing with no declared session yet (option (w)) has none: the restored roots restart their chains,
     * and the peer would read our frames under them as consumed (qerd's #85/#86 shape), so the seal starts the
     * declaration or waits.
     */
    fun topCandidate(
        set: PeerSessions,
        ctx: SendContext,
    ): Session? {
        if (set.owesStateLoss) return null
        set.declared?.let { declared -> return set.session(declared) }
        return set.sessions.filter { isCandidate(it, ctx) }.minWithOrNull(candidateOrder)
    }

    /**
     * Revision 1's upgrade: ready toward the peer with no post-quantum candidate, a seal that can carry an init starts a
     * v4 session, whatever classical sessions are held. [top] already applies the standing declaration, so during a
     * standing the upgrade is due only when the declared session is classical: it then replaces that declaration (§6,
     * revision 175 as amended), flagged, as the only start a standing makes but an owed declaration's. A post-quantum
     * session outranks every classical one in §5's order, so the two can't split on ids, and a peer that pinned our ML-DSA
     * key refuses the classical one (§3's lock; the model's seed 52). Consent gates it as the mint it is
     * ([upgradeReplacesDeclaration]).
     */
    fun upgradeDue(
        top: Session?,
        ctx: SendContext,
        carriesInit: Boolean,
    ): Boolean = carriesInit && ctx.readyPq && top?.kind != Kind.POST_QUANTUM

    /**
     * §6 (revision 175 as amended): whether this seal's start would be the upgrade replacing our standing classical
     * declaration, a mint that consent gates (revision 169): toward a peer outside the keep set the classical declared
     * session takes the seal instead.
     */
    fun upgradeReplacesDeclaration(
        set: PeerSessions,
        ctx: SendContext,
        carriesInit: Boolean,
    ): Boolean = set.declared != null && upgradeDue(topCandidate(set, ctx), ctx, carriesInit)

    /**
     * §5 with §1: seal under [topCandidate]; start a v4 session when the upgrade is due or nothing is a candidate and
     * this phone is ready; otherwise wait (a set phone never starts a classical session). A frame that can't carry an
     * init goes under [firstLive] (revision 49): never our own pending session, whose init it can't carry, so the peer
     * couldn't open it; with no session live it is [SendChoice.NotSent], dropped and not held (revision 52).
     *
     * An owed declaration ([PeerSessions.owedDeclaration], revision 30) starts as soon as this phone is ready and the
     * frame can carry an init, whatever candidate is live: the start is that declaration, flagged
     * ([LossRules.startsFlagged]). A lock's debt the group-only budget holds back ([LockRules.owesMint], revisions 189 and
     * 190) starts nothing here: the seal goes as it would with no debt. Not ready, or on a frame that can't carry an init, the seal goes under [topCandidate]
     * as before: unlike an owed state loss, which [topCandidate] gives no session, an owed declaration begins no standing
     * until its mint.
     */
    fun choose(
        set: PeerSessions,
        ctx: SendContext,
        carriesInit: Boolean,
    ): SendChoice {
        if (!carriesInit) return firstLive(set)?.let { SendChoice.Seal(it.id) } ?: SendChoice.NotSent
        val top = topCandidate(set, ctx)
        return when {
            LockRules.owesMint(set, ctx) && carriesInit && ctx.readyPq -> SendChoice.Start
            upgradeDue(top, ctx, carriesInit) -> SendChoice.Start
            top != null -> SendChoice.Seal(top.id)
            else -> SendChoice.Wait
        }
    }

    /**
     * Revision 168 (§6): a re-send — a re-seal, a re-seal's second pass, a marked id at start — whose §5 choice ([choose])
     * is a start the core would flag ([LossRules.startsFlagged]: a declaration owed, a state loss's, or the upgrade replacing
     * our standing classical declaration, revision 175 as amended) declares first: the caller mints the declaration in a ctl-1 frame of its
     * own, then seals the re-send under it. A re-send keeps its DM's id, carriers keep the first copy under an id, and the
     * peer's ✓✓ for that copy drops the re-send from the hold, so an init minted on it could reach nobody (seeds 1087 and
     * 2196 of the capped restore case). An unflagged start on a re-send stands: nothing waits on the peer hearing it.
     */
    fun declaresFirst(
        set: PeerSessions,
        ctx: SendContext,
        carriesInit: Boolean,
    ): Boolean = choose(set, ctx, carriesInit) == SendChoice.Start && LossRules.startsFlagged(set, flagged = false, ctx)

    /**
     * Revision 49: the first live session in §5's order, for a frame that can't carry an init. While this phone's
     * declaration stands the declared session is §5's only candidate, so it is that session if it is live, else none:
     * our declared init is unconfirmed while it stands, so such a frame is not sent (iOS's `liveSession` alike). None while a
     * state loss is owed, for [topCandidate]'s reason: the restored roots restart their chains.
     */
    fun firstLive(set: PeerSessions): Session? {
        if (set.owesStateLoss) return null
        set.declared?.let { declared -> return set.session(declared)?.takeIf { it.state == SessionState.LIVE } }
        return set.sessions.filter { it.state == SessionState.LIVE }.minWithOrNull(candidateOrder)
    }

    /** §4's rank after the send session: live, then pending, then receive-only. */
    private fun stateRank(state: SessionState): Int =
        when (state) {
            SessionState.LIVE -> 0
            SessionState.PENDING -> 1
            SessionState.RECEIVE_ONLY -> 2
        }

    /** §4: the send session first, then live, pending and receive-only, each by id, at most the cap. */
    fun trialOrder(
        set: PeerSessions,
        ctx: SendContext,
        policy: SessionSetPolicy,
    ): List<SessionId> {
        val first = topCandidate(set, ctx)
        val rest =
            set.sessions
                .filter { it.id != first?.id }
                .sortedWith(compareBy<Session> { stateRank(it.state) }.thenBy { it.id })
        return (listOfNotNull(first) + rest).take(policy.cap).map { it.id }
    }
}
