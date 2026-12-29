package app.getknit.knit.mesh.crypto.ratchet.set

/**
 * §7, leaving the set, and the time-driven rules every timed step runs first. Every window here reads this phone's
 * clock only (§8); a forward step ends them early, which is question 9's to weigh, not a rule's.
 */
internal object LeaveRules {
    /**
     * The time-driven rules at [now], in a fixed order: forget expired lock dedups, drop migrated previous roots at
     * expiry, drop aged sessions, emit a deferred re-seal whose minute has ended (a stamp ahead of the clock included,
     * revision 63). The dropped list has no expiry (revision 25): an id leaves it only when [remember] evicts it past
     * [SessionSetPolicy.droppedMax], so a clock stepped forward can't forget one early and let a re-served init add its
     * session again. `standingRetryMs` runs after the event instead ([LossRules.retryStanding]).
     */
    fun sweep(
        b: StepBuilder,
        now: Long,
        ctx: SendContext,
        policy: SessionSetPolicy,
    ) {
        b.set =
            b.set.copy(
                lockRefusals = b.set.lockRefusals.filter { now - it.at < policy.lockDedupMs },
                lockRefusedIds = b.set.lockRefusedIds.filter { now - it.at < policy.lockDedupMs },
                lockResealedIds = b.set.lockResealedIds.filter { now - it.at < policy.lockDedupMs },
            )
        b.set.sessions
            .filter { expired(it, now) }
            .sortedBy { it.id }
            .forEach { drop(b, it.id, DropReason.EXPIRED, now, policy) }
        val send = SendRules.topCandidate(b.set, ctx)?.id
        b.set = b.set.copy(sessions = b.set.sessions.map { if (it.id == send) it.copy(agingSince = null) else it })
        b.set.sessions
            .filter { aged(it, now, policy) }
            .sortedBy { it.id }
            .forEach { drop(b, it.id, DropReason.AGE, now, policy) }
        emitDeferredReseal(b, now, policy)
    }

    /** §10: a migrated previous root drops at its `prevRootExpiresAt`. */
    fun expired(
        session: Session,
        now: Long,
    ): Boolean = session.expiresAt != null && now >= session.expiresAt

    /** §7: dropped [SessionSetPolicy.ageMs] after its age clock started. The caller has cleared the send session's. */
    fun aged(
        session: Session,
        now: Long,
        policy: SessionSetPolicy,
    ): Boolean = session.agingSince != null && now - session.agingSince >= policy.ageMs

    /**
     * §6's burst bound, its second half: the run [PeerSessions.resealDueAt] names goes once its due time is reached, or is
     * more than [LossRules.AHEAD_SKEW_MS] ahead of the clock (as §8 reads a stamp ahead, revision 167), and the loss run's
     * minute has ended, a stamp ahead of the clock included ([LossRules.minuteEnded], revision 63). Due exactly
     * [PeerSessions.resealAt] plus the minute, it is a loss's deferred run: [SessionEffect.Reseal], the minute stamped
     * again at [now]. Any other due time is a run a session becoming live armed ([LossRules.armReseal]):
     * [SessionEffect.ArmedReseal], with no stamp. A restart keeps the due time (revision 43, persisted); only a wipe drops
     * it, with the set (revision 63).
     */
    private fun emitDeferredReseal(
        b: StepBuilder,
        now: Long,
        policy: SessionSetPolicy,
    ) {
        val due = b.set.resealDueAt ?: return
        val interval = policy.resealMinIntervalMs
        if (!LossRules.minuteEnded(b.set.resealAt, now, interval)) return
        if (due > now && due - now <= LossRules.AHEAD_SKEW_MS) return
        if (b.set.lossRunDeferred(interval)) {
            b.set = b.set.copy(resealAt = now, resealDueAt = null)
            b.emit(SessionEffect.Reseal)
        } else {
            b.set = b.set.copy(resealDueAt = null)
            b.emit(SessionEffect.ArmedReseal)
        }
    }

    /**
     * §7 (revision 2), the age clock's evidence: a frame with no init opened under [openedId], so every other session
     * whose last activity precedes it starts to age, unless it is already aging (the first such frame counts) or is the
     * send session (it never ages). A quiet crossing, where every frame either side has seen carried an init or
     * opened under a session with later activity, ages nothing. The frame must also be newer (revision 4,
     * [newerThanSession]).
     */
    fun startAgeClocks(
        set: PeerSessions,
        openedId: SessionId,
        sentAt: Long?,
        now: Long,
        ctx: SendContext,
    ): PeerSessions {
        val send = SendRules.topCandidate(set, ctx)?.id
        return set.copy(
            sessions =
                set.sessions.map {
                    if (startsAging(it, openedId, send, sentAt, now)) it.copy(agingSince = now) else it
                },
        )
    }

    private fun startsAging(
        session: Session,
        openedId: SessionId,
        send: SessionId?,
        sentAt: Long?,
        now: Long,
    ): Boolean =
        session.id != openedId &&
            session.id != send &&
            session.agingSince == null &&
            session.lastActivityAt < now &&
            newerThanSession(session, sentAt)

    /**
     * §7 (revision 4): the evidence frame's `sentAt` is later than the newest peer `sentAt` opened under [session], both
     * the peer's, so a re-served old frame arriving late starts nothing. With nothing opened under [session] yet, arrival
     * order alone decides (the `lastActivityAt` test beside it). A frame with no `sentAt` can't show it is newer.
     */
    fun newerThanSession(
        session: Session,
        sentAt: Long?,
    ): Boolean {
        val newest = session.lastPeerSentAt ?: return true
        return sentAt != null && sentAt > newest
    }

    /** Keeps the newest peer `sentAt` opened under [id] (§7, revision 4). */
    fun notePeerSentAt(
        set: PeerSessions,
        id: SessionId,
        sentAt: Long?,
    ): PeerSessions {
        if (sentAt == null) return set
        return set.copy(
            sessions =
                set.sessions.map {
                    if (it.id == id) it.copy(lastPeerSentAt = maxOf(it.lastPeerSentAt ?: sentAt, sentAt)) else it
                },
        )
    }

    /**
     * Revision 118: a first open under [id] takes the next number of this phone's open order toward the peer, which the
     * relay unit's anchor reads. An order, never a clock: a stepped clock can't reorder it. The open of the frame by which
     * (e′) added the session takes no place in it (revision 123, [Session.openUncounted]); every later open does.
     */
    fun noteOpen(
        set: PeerSessions,
        id: SessionId,
    ): PeerSessions {
        if (set.session(id)?.openUncounted == true) {
            return set.copy(sessions = set.sessions.map { if (it.id == id) it.copy(openUncounted = false) else it })
        }
        val next = (set.openSeq ?: 0L) + 1
        return set.copy(
            openSeq = next,
            sessions = set.sessions.map { if (it.id == id) it.copy(lastOpenSeq = next) else it },
        )
    }

    /** §7: activity under [id] (a frame opened here, or our seal) stops its age clock. */
    fun touch(
        set: PeerSessions,
        id: SessionId,
        now: Long,
    ): PeerSessions =
        set.copy(
            sessions =
                set.sessions.map {
                    if (it.id == id) it.copy(lastActivityAt = maxOf(it.lastActivityAt, now), agingSince = null) else it
                },
        )

    /**
     * §7 (revision 2), the cap evicts and never refuses. Past it, drop in order: the receive-only session idle longest,
     * our own pending sessions that are no longer candidates, then the rest idle longest; never [justAdded] or the send
     * session. Ties go by id.
     */
    fun evictPastCap(
        b: StepBuilder,
        justAdded: SessionId,
        now: Long,
        ctx: SendContext,
        policy: SessionSetPolicy,
    ) {
        val send = SendRules.topCandidate(b.set, ctx)?.id
        while (b.set.sessions.size > policy.cap) {
            val victim = evictionOrder(b.set.sessions, ctx).firstOrNull { it.id != justAdded && it.id != send } ?: return
            drop(b, victim.id, DropReason.CAP, now, policy)
        }
    }

    /** §7's eviction order (revision 2), as a sort over the held sessions. */
    fun evictionOrder(
        sessions: List<Session>,
        ctx: SendContext,
    ): List<Session> =
        sessions.sortedWith(
            compareBy<Session> { evictionTier(it, ctx) }.thenBy { it.lastActivityAt }.thenBy { it.id },
        )

    private fun evictionTier(
        session: Session,
        ctx: SendContext,
    ): Int =
        when {
            session.state == SessionState.RECEIVE_ONLY -> 0
            session.ours && session.state == SessionState.PENDING && !SendRules.isCandidate(session, ctx) -> 1
            else -> 2
        }

    /**
     * Removes [id] and leaves it in the dropped list with [reason] and its alias (§7: every drop leaves its id behind;
     * §3 matches a re-served init by its alias first, revision 5). The list
     * holds at most [SessionSetPolicy.droppedMax] entries, the first to join out (revisions 3 and 30), and nothing
     * else removes one (revision 25).
     */
    fun drop(
        b: StepBuilder,
        id: SessionId,
        reason: DropReason,
        now: Long,
        policy: SessionSetPolicy,
    ) {
        b.set =
            b.set.copy(
                sessions = b.set.sessions.filter { it.id != id },
                dropped = remember(b.set.dropped, DroppedId(id, now, reason, b.set.session(id)?.alias), policy),
            )
        b.emit(SessionEffect.Dropped(id, reason))
    }

    /**
     * Adds [entry] to the dropped list, replacing an older entry for its id, and keeps the [SessionSetPolicy.droppedMax]
     * that joined last (revision 30). No clock orders the list: sorted by [DroppedId.droppedAt], a drop after a clock
     * stepped back sorted first and was evicted in the same call, and a re-served init then added its session again.
     */
    fun remember(
        dropped: List<DroppedId>,
        entry: DroppedId,
        policy: SessionSetPolicy,
    ): List<DroppedId> = (dropped.filter { it.id != entry.id } + entry).takeLast(policy.droppedMax)
}
