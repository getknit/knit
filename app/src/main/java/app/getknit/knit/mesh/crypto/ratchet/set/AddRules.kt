package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.InitArrived

/**
 * §3 (adding a session) and §6's judgement of a flagged init, one clause per function, so a contract revision changes
 * a clause and not the flow in [StepHandlers.onInit]. Every stamp compared here is the peer's against the peer's, or
 * ours against ours (§8).
 */
internal object AddRules {
    /**
     * How an init that passed §3's gate is added. [loss]: §6's loss transition runs. [reseal]: the re-seal and seed flush
     * a flagged init draws when it is no loss (option (b)'s stale one, or an overtaken one: §6, revision 62). [predatesLoss]:
     * (e′) added it, whose adding open takes no place in the open order (revision 123).
     */
    data class AddDecision(
        val state: SessionState,
        val loss: Boolean,
        val reseal: Boolean = false,
        val predatesLoss: Boolean = false,
    )

    /**
     * §3 (revision 5): an init names a held session or a dropped one, matched first by its alias, then by the id of
     * the root it derives, against both; such an init changes nothing, whatever its flag. Root matching covers a
     * migrated session whose row holds no ephemeral, and a re-served init of one later dropped. The refusal names the
     * session's root id.
     */
    fun namedBy(
        set: PeerSessions,
        ev: InitArrived,
    ): SessionEffect.Refused? =
        refusedFor(set, ev.alias, ev.id)
            ?: refusedFor(set, ev.id, ev.id)

    /** One matching pass of [namedBy] for [key] (the alias or the root id): held first, then dropped. */
    private fun refusedFor(
        set: PeerSessions,
        key: SessionId,
        rootId: SessionId,
    ): SessionEffect.Refused? {
        set.named(key)?.let { return SessionEffect.Refused(it.id, RefusalReason.HELD) }
        return if (set.isDropped(key)) SessionEffect.Refused(rootId, RefusalReason.DROPPED) else null
    }

    /**
     * §3 and §4 (revisions 3 and 4): whether a frame whose init names [id] (alias or root id) may count toward the
     * heuristic. Only an id the age (or a migrated root's expiry) dropped never counts; one the cap dropped counts, as
     * does one option (d) restored ([DropReason.ANSWERED]).
     */
    fun droppedNames(
        set: PeerSessions,
        id: SessionId?,
    ): Boolean {
        val entry = id?.let { named -> set.dropped.firstOrNull { it.names(named) } } ?: return false
        return entry.reason == DropReason.AGE || entry.reason == DropReason.EXPIRED
    }

    /** §3: only a signed frame adds. */
    fun refusesUnsigned(ev: InitArrived): Boolean = !ev.signed

    /** §3, pqxdh §8 kept as a gate: a classical init from a locked peer adds nothing. A stranger's still adds. */
    fun refusesDowngrade(ev: InitArrived): Boolean = ev.kind == Kind.CLASSICAL && ev.peerLocked

    /**
     * §6 (revision 2): the newest held init is the held session the peer started with the largest `at`. Ties go to the
     * one that arrived first, so an overtaken add with an equal `at` never moves it either.
     */
    fun newestHeldInit(set: PeerSessions): Session? =
        set.sessions
            .filter { !it.ours && it.initAt != null }
            .minWithOrNull(compareByDescending<Session> { it.initAt }.thenBy { it.arrivedAt }.thenBy { it.id })

    /** §6: 48 h after the newest held init arrived here (our clock), any unknown flagged init is a loss. */
    fun lateWindowOpen(
        newest: Session?,
        now: Long,
        policy: SessionSetPolicy,
    ): Boolean = newest != null && now - newest.arrivedAt >= policy.lateMs

    /** §6: newer than every held init, both stamps the peer's. With none held it holds vacuously. */
    fun newerThanEveryHeld(
        newest: Session?,
        ev: InitArrived,
    ): Boolean {
        val newestAt = newest?.initAt ?: return true
        return ev.at > newestAt
    }

    /** §6: a flagged unknown init is a loss when it is newer than every held init, or the late window is open. */
    fun isLoss(
        set: PeerSessions,
        ev: InitArrived,
        policy: SessionSetPolicy,
    ): Boolean {
        val newest = newestHeldInit(set)
        return newerThanEveryHeld(newest, ev) || lateWindowOpen(newest, ev.now, policy)
    }

    /**
     * How a gated init is added: option (b) first (receive-only, not a loss; a flagged one still re-seals), then §6
     * for a flagged init (a loss is live; any other is overtaken, an equal `at` included, and added receive-only), then
     * (e′) for an unflagged init older than a held heard loss (receive-only, revision 84), then the standing's receive-only
     * clause (options (a) and (w)) for an unflagged one. Each is law since gate 1 (revision 21).
     *
     * Every new flagged init draws the re-seal and the seed flush, whichever arm adds it (§6, revision 62, which
     * replaces revision 18's "re-seals nothing" for an overtaken one): once per init, since a copy of it is matched as
     * held and adds nothing, and under the burst bound ([LossRules.requestReseal]). "Newer" stays strict. A flagged init
     * can read as overtaken while its sender still waits on what it sealed before it: a peer's declaration at the same
     * `at` as its crossing opener, or one stamped by a clock stepped back. Added receive-only with nothing re-sealed, the
     * frames that declaration answers were never sent again, and the 48 h retry's window ends before them.
     */
    fun decide(
        set: PeerSessions,
        ev: InitArrived,
        policy: SessionSetPolicy,
    ): AddDecision =
        when {
            StaleInitRules.predatesDeclaredAnswer(set, ev) -> {
                AddDecision(SessionState.RECEIVE_ONLY, loss = false, reseal = ev.flagged)
            }

            ev.flagged && isLoss(set, ev, policy) -> {
                AddDecision(SessionState.LIVE, loss = true)
            }

            ev.flagged -> {
                AddDecision(SessionState.RECEIVE_ONLY, loss = false, reseal = true)
            }

            StaleInitRules.predatesHeardLoss(set, ev) -> {
                AddDecision(SessionState.RECEIVE_ONLY, loss = false, predatesLoss = true)
            }

            StaleInitRules.receiveOnlyWhileStanding(set) -> {
                AddDecision(SessionState.RECEIVE_ONLY, loss = false)
            }

            else -> {
                AddDecision(SessionState.LIVE, loss = false)
            }
        }
}
