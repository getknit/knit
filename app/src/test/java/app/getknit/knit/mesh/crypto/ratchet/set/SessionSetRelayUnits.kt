package app.getknit.knit.mesh.crypto.ratchet.set

/**
 * The relay unit read off the model's two phones (session-set contract §11, revision 104): each phone's unit for its peer
 * under a [RelayUnitRule], the sessions each holds, and whether the two units meet. A set phone's unit is the rule's over
 * its set; a classical phone's is its live root, or P9b's pair while its own unanswered reset rides (the replaced root,
 * then the reset's, revisions 99 and 111), and nothing while its own unanswered root is no reset.
 *
 * Each phone is read as of its own clock: its set is stepped on a copy with [SessionEvent.Tick] at its `now`, and a
 * classical previous root past its end reads as gone, so a point between one phone's tick and the other's isn't read as
 * the units coming apart. Nothing here changes the world.
 */
internal object RelayUnits {
    /** Revision 101's single top slot, as a control: the first live session in add order that isn't our own start. */
    val REVISION_101 =
        RelayUnitRule { set, _ ->
            listOfNotNull(set.sessions.firstOrNull { !RelayUnit.ownStart(it, set) && it.state == SessionState.LIVE }?.id)
        }

    /** Which held sessions a rule leaves out of the anchor: [RelayUnit.ownStart], or a variant of it. */
    fun interface OwnStart {
        fun excludes(
            session: Session,
            set: PeerSessions,
        ): Boolean
    }

    /** Revision 104's exclusion, as main has it. */
    val AS_MAIN = OwnStart(RelayUnit::ownStart)

    /**
     * The supervisor's test-only variant: also a receive-only session of ours that never opened a peer frame (no
     * `lastPeerSentAt`), migrated rows apart. A start of ours the peer never answered turns receive-only when we declare,
     * and would otherwise anchor a unit the peer can't share.
     */
    val UNANSWERED_TOO =
        OwnStart { s, set ->
            RelayUnit.ownStart(s, set) ||
                (s.ours && s.state == SessionState.RECEIVE_ONLY && s.lastPeerSentAt == null && !s.migrated)
        }

    /** Revision 104's shape over [own]: the first session in add order [own] doesn't exclude, then the view session. */
    fun oldest(own: OwnStart) =
        RelayUnitRule { set, ctx ->
            distinct(set.sessions.firstOrNull { !own.excludes(it, set) }?.id, SessionSet.viewSession(set, ctx))
        }

    /**
     * iOS's candidate (b) over [own]: the held session [own] doesn't exclude with the newest peer `sentAt` opened under it
     * (the first of equals by add order), else the first such by add order; then the view session.
     */
    fun peerLastSent(own: OwnStart) =
        RelayUnitRule { set, ctx ->
            val held = set.sessions.filterNot { own.excludes(it, set) }
            distinct(lastSent(held) ?: held.firstOrNull()?.id, SessionSet.viewSession(set, ctx))
        }

    /** iOS's candidate (c) over [own]: the oldest, the peer's last-sent over every held session, and the view session. */
    fun three(own: OwnStart) =
        RelayUnitRule { set, ctx ->
            distinct(
                set.sessions.firstOrNull { !own.excludes(it, set) }?.id,
                lastSent(set.sessions),
                SessionSet.viewSession(set, ctx),
            )
        }

    val PEER_LAST_SENT = peerLastSent(AS_MAIN)

    /** Revision 104's rule (a): the oldest by add order that isn't our own start, then the send session. A control now. */
    val REVISION_104 = oldest(AS_MAIN)

    /** Revision 114's unit of three (c). A control now. */
    val THREE = three(AS_MAIN)

    /** The candidates, each as main excludes and with [UNANSWERED_TOO]: revision 104's first. */
    val CANDIDATES: List<Pair<String, RelayUnitRule>> =
        listOf(
            "revision 118" to RelayUnit.REVISION_118,
            "revision 104" to REVISION_104,
            "revision 104 + unanswered" to oldest(UNANSWERED_TOO),
            "(b) newest peer sentAt" to PEER_LAST_SENT,
            "(b) + unanswered" to peerLastSent(UNANSWERED_TOO),
            "(c) unit of three" to THREE,
            "(c) + unanswered" to three(UNANSWERED_TOO),
        )

    /** The rules the hand sequences run, by name: revision 104's first, the control last. */
    val ALL: List<Pair<String, RelayUnitRule>> = CANDIDATES + ("control: revision 101" to REVISION_101)

    private fun lastSent(sessions: List<Session>): SessionId? =
        sessions.filter { it.lastPeerSentAt != null }.maxByOrNull { checkNotNull(it.lastPeerSentAt) }?.id

    private fun distinct(vararg ids: SessionId?): List<SessionId> = ids.filterNotNull().distinct()

    /** A moment's reading of the two units. */
    enum class Verdict {
        /** The units share a session. */
        MEET,

        /** The units share none, while the phones still hold a session in common: the rule's failure. */
        DISJOINT,

        /** The phones hold no session in common, so no rule could meet. */
        UNREACHABLE,
    }

    /** The two units now, or null while either phone holds no session with the other. */
    fun check(
        world: SessionSetWorld,
        rule: RelayUnitRule,
    ): Verdict? = Moment(world).verdict(rule)

    /** Phone [side]'s unit for its peer under [rule], as of its own clock. */
    fun unit(
        world: SessionSetWorld,
        side: Int,
        rule: RelayUnitRule,
    ): Set<SessionId> = Moment(world).unit(side, rule)

    /** The sessions phone [side] holds with its peer, as of its own clock. */
    fun held(
        world: SessionSetWorld,
        side: Int,
    ): Set<SessionId> = Moment(world).held[side]

    /**
     * Both phones read once, each as of its own clock: a set phone's set stepped on a copy with [SessionEvent.Tick] at its
     * `now` (the sweep its next tick runs), a classical phone's previous root gone once past its end. Every rule is then
     * read off the same copy.
     */
    class Moment(
        world: SessionSetWorld,
    ) {
        private val phones = listOf(world.phone(0), world.phone(1))
        private val swept: List<PeerSessions?> =
            phones.map { p ->
                if (p.inSet) SessionSet.step(p.set, SessionEvent.Tick(p.now), p.context(), world.cfg.policy).set else null
            }

        /** The sessions each phone holds with its peer. */
        val held: List<Set<SessionId>> =
            phones.indices.map { side ->
                val p = phones[side]
                val set = swept[side]
                if (set != null) {
                    set.sessions.mapTo(LinkedHashSet()) { it.id }
                } else {
                    val c = p.classic
                    if (c == null) emptySet() else setOfNotNull(c.cur?.id, c.prev?.takeIf { p.now < c.prevUntil }?.id)
                }
            }

        /**
         * Phone [side]'s unit under [rule], anchor first. A classical phone's is its live root, or P9b's pair while its own
         * unanswered reset rides: the root it replaced, then the reset's.
         */
        fun unit(
            side: Int,
            rule: RelayUnitRule,
        ): Set<SessionId> {
            val p = phones[side]
            swept[side]?.let { return rule.unit(it, p.context()).toSet() }
            val c = p.classic ?: return emptySet()
            val cur = c.cur ?: return emptySet()
            val prev = c.prev?.takeIf { p.now < c.prevUntil }
            // P9b: our own unanswered reset with the root it replaced, the replaced one first. Our own unanswered root that
            // is no reset (a first contact, a migrated unconfirmed root, a race winner) exports nothing.
            return when {
                !c.curOwnPending -> setOf(cur.id)
                c.flaggedNext && prev != null -> linkedSetOf(prev.id, cur.id)
                else -> emptySet()
            }
        }

        /** Whether the two units under [rule] meet; null while either phone holds nothing. */
        fun verdict(rule: RelayUnitRule): Verdict? {
            if (held[0].isEmpty() || held[1].isEmpty()) return null
            val b = unit(1, rule)
            return when {
                unit(0, rule).any { it in b } -> Verdict.MEET
                held[0].none { it in held[1] } -> Verdict.UNREACHABLE
                else -> Verdict.DISJOINT
            }
        }
    }

    /** Short ids for a report line. */
    fun show(ids: Set<SessionId>): String = ids.map { it.toString().take(SHORT_ID) }.sorted().joinToString(",", "{", "}")

    private const val SHORT_ID = 6
}

/**
 * The seeded model's unit tally (stage 3a), report only until the anchor is ruled: at every [WorldPoint], whether the two
 * phones' units meet ([RelayUnits.Moment]) under each of [rules], each rule tallied apart ([UnitTally]).
 *
 * A stretch of consecutive readings that don't meet takes its cause from the point it began at (the delivery, action or
 * tick, with the core steps inside it): a clock step there (a phone's offset moved), else a wipe (its `lastWipeAt` moved;
 * a restart isn't one), else a late re-serve (a copy delivered more than [SessionSetWorld.LIVE_LINK_MS] after its seal that
 * changed its receiver's set), else "add order" when the two anchors differ while each phone holds both, else "other".
 * Disjoint readings are also tagged the loose way, for comparison: the newest clock step, wipe or "old-copy (loose)" (any
 * copy more than [SessionSetWorld.LIVE_LINK_MS] after its seal) within [LOOSE_WINDOW_MS] before the stretch began.
 *
 * Readings at a core step are held until the point around it ends, so its cause is noted first; [finish] tallies what a
 * run's last point left held. Its own state is keyed by cause name, rule name and phone index, never by a world object.
 */
internal class RelayUnitObserver(
    rules: List<Pair<String, RelayUnitRule>> = SEEDED_RULES,
) : WorldObserver {
    /** Each rule's tally, in [rules]' order. */
    val tallies: Map<String, UnitTally> = rules.associateTo(LinkedHashMap()) { it.first to UnitTally() }

    private val offsets = longArrayOf(0L, 0L)
    private val wipedAt = longArrayOf(Long.MIN_VALUE, Long.MIN_VALUE)

    /** Each phone's sessions at the last settled point (a value, compared by content). */
    private val states = arrayOfNulls<List<Any?>>(2)

    // Events since the last settled point, and the loose tags' times (true time).
    private var stepped = false
    private var wiped = false
    private var lateChanged = false
    private var clockStepAt = Long.MIN_VALUE
    private var wipeAt = Long.MIN_VALUE
    private var oldCopyAt = Long.MIN_VALUE
    private val tracks = rules.map { Track(it.second, tallies.getValue(it.first)) }

    private class Reading(
        val verdict: RelayUnits.Verdict?,
        val addOrder: Boolean,
    )

    /** One rule's running state: its held readings and its stretch. */
    private class Track(
        val rule: RelayUnitRule,
        val tally: UnitTally,
    ) {
        val held = ArrayList<Reading>()
        var stretch: RelayUnits.Verdict? = null
        var cause = OTHER
        var looseCause = OTHER
    }

    override fun observe(
        world: SessionSetWorld,
        point: WorldPoint,
    ) {
        for (side in 0..1) {
            val p = world.phone(side)
            if (p.offset != offsets[side]) {
                offsets[side] = p.offset
                stepped = true
                clockStepAt = world.t
            }
            if (p.lastWipeAt != wipedAt[side]) {
                wipedAt[side] = p.lastWipeAt
                wiped = true
                wipeAt = world.t
            }
        }
        if (point is WorldPoint.Delivered && world.t - point.frame.sealedAt > SessionSetWorld.LIVE_LINK_MS) {
            oldCopyAt = world.t
            val to = point.frame.to
            // Before the first settled point there is nothing to compare with: a pre-history copy isn't read as a change.
            val before = states[to]
            if (before != null && stateOf(world, to) != before) lateChanged = true
        }
        val moment = RelayUnits.Moment(world)
        for (track in tracks) {
            val verdict = moment.verdict(track.rule)
            track.held += Reading(verdict, verdict == RelayUnits.Verdict.DISJOINT && addOrder(moment, track.rule))
        }
        if (point is WorldPoint.Stepped) return
        flush(world.t)
        for (side in 0..1) states[side] = stateOf(world, side)
    }

    /** Tallies what the run's last point left held (a core step after the last settled point). */
    fun finish(world: SessionSetWorld) = flush(world.t)

    private fun flush(now: Long) {
        val pointCause =
            when {
                stepped -> CLOCK_STEP
                wiped -> WIPE
                lateChanged -> LATE_RESERVE
                else -> null
            }
        for (track in tracks) {
            track.held.forEach { tally(track, it, pointCause, now) }
            track.held.clear()
        }
        stepped = false
        wiped = false
        lateChanged = false
    }

    private fun tally(
        track: Track,
        reading: Reading,
        pointCause: String?,
        now: Long,
    ) {
        val verdict = reading.verdict
        val t = track.tally
        if (verdict != null) t.checks++
        if (verdict == null || verdict == RelayUnits.Verdict.MEET) {
            track.stretch = null
            return
        }
        val disjoint = verdict == RelayUnits.Verdict.DISJOINT
        if (track.stretch != verdict) {
            track.stretch = verdict
            track.cause = pointCause ?: if (reading.addOrder) ADD_ORDER else OTHER
            track.looseCause =
                listOf(CLOCK_STEP to clockStepAt, WIPE to wipeAt, OLD_COPY to oldCopyAt)
                    .filter { it.second != Long.MIN_VALUE && now - it.second <= LOOSE_WINDOW_MS }
                    .maxByOrNull { it.second }
                    ?.first ?: OTHER
            if (disjoint) t.disjointStretches++ else t.unreachableStretches++
        }
        if (disjoint) {
            t.disjoint++
            if (reading.addOrder) t.disjointAddOrder++
            t.disjointBy.merge(track.cause, 1, Int::plus)
            t.disjointByLoose.merge(track.looseCause, 1, Int::plus)
        } else {
            t.unreachable++
            t.unreachableBy.merge(track.cause, 1, Int::plus)
        }
    }

    /** Whether the two anchors differ while each phone holds both: the two phones' add orders disagree. */
    private fun addOrder(
        moment: RelayUnits.Moment,
        rule: RelayUnitRule,
    ): Boolean {
        val a = moment.unit(0, rule).firstOrNull() ?: return false
        val b = moment.unit(1, rule).firstOrNull() ?: return false
        return a != b && moment.held.all { a in it && b in it }
    }

    /** Phone [side]'s sessions as a value: its set, or its classical roots. */
    private fun stateOf(
        world: SessionSetWorld,
        side: Int,
    ): List<Any?> {
        val p = world.phone(side)
        val c = p.classic
        return listOf(p.inSet, p.set, c?.cur?.id, c?.prev?.id, c?.curOwnPending, c?.flaggedNext)
    }

    /** Adds this run's tallies to [stats]. */
    fun into(stats: ModelStats) {
        tallies.forEach { (name, tally) -> stats.units.getOrPut(name) { UnitTally() }.merge(tally) }
    }

    companion object {
        const val CLOCK_STEP = "clock step"
        const val WIPE = "wipe"
        const val LATE_RESERVE = "late re-serve"
        const val ADD_ORDER = "add order"
        const val OLD_COPY = "old-copy (loose)"
        const val OTHER = "other"

        /** The loose tags read a cause up to the spool's keep before the stretch began. */
        const val LOOSE_WINDOW_MS = SessionSetWorld.SPOOL_TTL_MS

        /** Revision 104's rule and iOS's (b) and (c), each with and without the variant exclusion, tallied apart. */
        val SEEDED_RULES: List<Pair<String, RelayUnitRule>> = RelayUnits.CANDIDATES
    }
}
