package app.getknit.knit.mesh.crypto.ratchet.set

/**
 * Which of a peer's held sessions form its relay unit (session-set contract §11): the scopes a phone subscribes to for
 * that peer before any peer's other scopes when a relay caps how many a phone may hold, kept member by member, anchor first
 * (revision 111). The anchor comes first in the list. Pure: it reads the set and the [SendContext] of the moment, keeps
 * nothing, and reads no clock.
 *
 * A rule, not a function: the export takes whichever rule it is given (`RatchetSessions`' `relayUnit`), so a later ruling
 * swaps the binding in one place. Main holds only [RelayUnit.REVISION_118]; the candidates it was
 * measured against live in the tests (`SessionSetRelayUnits`).
 */
fun interface RelayUnitRule {
    fun unit(
        set: PeerSessions,
        ctx: SendContext,
    ): List<SessionId>
}

object RelayUnit {
    /**
     * Revisions 116 to 118, kept member by member, anchor first. The anchor is the session, not [ownStart], under which a
     * frame opened here most recently: the highest [Session.lastOpenSeq], this phone's own open order, never a clock. With
     * none opened yet, the first such session in add order ([PeerSessions.sessions], persisted as its `position`; after a
     * §10 migration the current root before the previous, revision 108). Then [SessionSet.viewSession], when it differs.
     * Any state counts: a declarer's old session is receive-only, and keeping it is what lets the peer's answers reach it.
     *
     * §13: a late first open under an old session (a re-served frame) moves the anchor back to it. While a state loss is
     * owed there is no view session ([SendRules.topCandidate]), so the unit has one member at most; right after a wipe
     * it has none.
     */
    val REVISION_118: RelayUnitRule =
        RelayUnitRule { set, ctx ->
            val held = set.sessions.filterNot { ownStart(it, set) }
            val anchor = (held.filter { it.lastOpenSeq != null }.maxByOrNull { checkNotNull(it.lastOpenSeq) } ?: held.firstOrNull())?.id
            val view = SessionSet.viewSession(set, ctx)
            listOfNotNull(anchor, view?.takeIf { it != anchor })
        }

    /**
     * A session the peer may not hold yet: our own pending one (its init may not have arrived), or the declared one while
     * our declaration stands ([PeerSessions.declared] is null once it ends). A declaration that has since confirmed is an
     * ordinary session.
     */
    fun ownStart(
        session: Session,
        set: PeerSessions,
    ): Boolean = (session.ours && session.state == SessionState.PENDING) || session.id == set.declared
}
