package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.InitArrived

/**
 * Question 8's answers that gate 1 made law (revision 21, Set A), one function each. Option (d) is a dropped-list entry
 * ([StepHandlers.onRestoredAnswered]) and (w)'s standing is [PeerSessions.stateLost]. Options (e), (f), (k) and (r) were
 * measured switches and left the core at gate 1; the stage-1 commits keep the record. Revision 84 brought back (e)'s
 * unflagged half as (e′), [predatesHeardLoss].
 */
internal object StaleInitRules {
    /**
     * Option (b), §3's law since revision 5 and kept at gate 1: an init whose `at` predates the smallest peer `sentAt`
     * opened under our declared session while it stood. Both stamps are the peer's. It decides the added session's
     * state, never whether it is added (p57z rule 2 as gate 1 amended it).
     */
    fun predatesDeclaredAnswer(
        set: PeerSessions,
        ev: InitArrived,
    ): Boolean {
        val answered = set.declaredSentAt ?: return false
        return ev.at < answered
    }

    /**
     * Option (a), §6's text: while our declaration stands, an add other than a heard loss is receive-only. A standing a
     * state loss started (option (w), revision 4) counts as standing, so the same clause applies before its init is
     * minted.
     */
    fun receiveOnlyWhileStanding(set: PeerSessions): Boolean = set.standing

    /**
     * (e′), §6 (revision 84): an unflagged init whose `at` is older than the `at` of a heard loss from the peer that is
     * still held. Both stamps are the peer's (§8). It decides the added session's state, never whether it is added, as
     * option (b) does: such an init is added receive-only, isn't a loss, and re-seals nothing. Flagged inits keep §6's
     * overtaken rule and the late window.
     *
     * The case (Android's S2): the peer's upgrade init that its own declaration retired arrives after that declaration
     * confirmed, on a late copy of a frame. Added live it can rank first by id (§5), and the two sides then send under
     * different sessions for good, since every frame still opens.
     */
    fun predatesHeardLoss(
        set: PeerSessions,
        ev: InitArrived,
    ): Boolean = !ev.flagged && set.sessions.any { it.heardLoss && !it.ours && it.initAt != null && ev.at < it.initAt }
}
