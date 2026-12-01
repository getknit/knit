package app.getknit.knit.call

/**
 * One round of a joined session's beacon loop (ADR 2026-11.ry36), as the walkie runs it on joining, on each new key and
 * every 20 s, and as `mesh/lab` drives it: this phone's group HERE for session [sid] of [groupId] ([sendHere], the one
 * cached group seal re-sent), then a fresh pairwise HERE to each member [GroupCallManager.pairwiseDue] names
 * ([sendPairwise], `MeshManager.sendGroupTalkKeyTo`, handed the rule to read again under the seal's lock). A pairwise send
 * that went is booked against the member's budget; one that did not (no confirmed session, no radio link, the rule moved)
 * is tried again next round. Whether the group HERE went.
 */
suspend fun GroupCallManager.beaconRound(
    groupId: String,
    sid: String,
    sendHere: suspend (key: TalkKey) -> Boolean,
    sendPairwise: suspend (member: String, key: TalkKey, owed: () -> Boolean) -> Boolean,
): Boolean {
    val key = ownKey() ?: return false
    val sent = sendHere(key)
    for (member in pairwiseDue(groupId, sid)) {
        if (sendPairwise(member, key) { owesPairwise(groupId, sid, member, key.kid) }) pairwiseSent(groupId, member)
    }
    return sent
}

/**
 * The group walkie's pairwise heal (ADR 2026-11.ry36's amendment of 2026-11-27): the members a joined phone owes its
 * current HERE sealed to them alone, on their DM ratchet, and how often. Pure, clocked by its caller and not thread-safe:
 * [GroupCallManager] holds it under its own lock.
 *
 * Why it exists: past the call's rekey budget a member's talk key, and with it its HERE's one group seal, stays as it is.
 * A member who left the group and came back dropped every group chain it held when it left, so it opens none of those
 * HEREs: it is offered nothing and its Mesh call button starts a second session that glare never merges (the three-phone
 * trial of 2026-11-27). Re-sealing the HERE on the group ratchet would cost every honest sender an epoch, which
 * receivers' four daily adoptions per sender (`GroupRatchetSessions.MAX_ADOPTIONS_PER_DAY`) cannot spare. A pairwise seal
 * spends a DM chain step and no group epoch.
 *
 * A **window** toward a member is opened by a committed rejoin of theirs ([GroupCallManager.onRejoin]) or by a fresh HERE
 * of theirs naming another session of the group (they never opened ours). While open, each beacon round sends them one
 * fresh pairwise HERE, never a re-sent copy: a ttl-1 frame lost in the air is never re-served, an offer lives only
 * `GroupCallManager.OFFER_MS`, and glare needs a session beaconed twice. It closes when they leave the session's members,
 * when this phone's talk key changes, when this phone leaves the session, after [WINDOW_MS], or when the member's hourly
 * budget is spent. Never on the member's HERE for the session: that says it is in the session, not that it holds this
 * phone's key, since it may have entered from an offer this phone's HERE had not reached yet.
 *
 * **Bounded per (group, member)**, by the member alone and never by an id a peer chose, so a stream of fresh session ids
 * cannot flush it: a window starts at most once per [START_FLOOR_MS] and sends at most [SENDS_PER_HOUR] in an hour. A
 * member flipping leave and rejoin therefore costs each joined phone at most [SENDS_PER_HOUR] DM seals an hour, and no
 * group epoch at all.
 */
internal class PairwiseWindows {
    // One open window: the joined session and the own key it hands, whether the rejoin that opened it was inside the
    // group's rejoin-rekey floor (ADR 2026-09.v6fu), and when it opened (our clock).
    private class Window(
        val sid: String,
        val kid: Int,
        val floored: Boolean,
        val openedAt: Long,
    )

    private val open = HashMap<String, Window>()

    // By (group, member): when a window last started, and the pairwise HEREs sent within the hour. Kept across sessions,
    // so leaving and joining again resets nothing; [prune] drops what has aged out.
    private val starts = HashMap<Pair<String, String>, Long>()
    private val sends = HashMap<Pair<String, String>, ArrayDeque<Long>>()

    // By (group, member): whether the member's latest rejoin was inside the rejoin-rekey floor. A property of the rejoin,
    // never of a HERE: a window a HERE of theirs opens later (a session they started on coming back) keeps it. Every way
    // back into a group is a rejoin, which says it again, so it never outlives the return it describes. Bounded by the
    // members who rejoined a group this phone was in a session of.
    private val floored = HashMap<Pair<String, String>, Boolean>()

    /**
     * Opens a window toward [member] of [groupId] for session [sid] under own key [kid], at [now]; false when the member's
     * start floor or hourly budget holds it back. [rejoinFloored] is the member's committed rejoin and whether it was inside
     * the floor, which every later window toward them keeps; null for a HERE of theirs, which keeps what their latest
     * rejoin said. A window already open for the same session and key is not restarted, only told of a new rejoin.
     */
    @Suppress("LongParameterList") // the window's key, the rejoin's floor and the clock
    fun open(
        groupId: String,
        member: String,
        sid: String,
        kid: Int,
        rejoinFloored: Boolean?,
        now: Long,
    ): Boolean {
        prune(now)
        val key = groupId to member
        if (rejoinFloored != null) floored[key] = rejoinFloored
        val inFloor = floored[key] == true
        val held = open[member]
        if (held != null && held.sid == sid && held.kid == kid) {
            if (held.floored != inFloor) open[member] = Window(sid, kid, inFloor, held.openedAt)
            return true
        }
        val last = starts[key]
        if (last != null && now - last < START_FLOOR_MS) return false
        if (spent(key)) return false
        starts[key] = now
        open[member] = Window(sid, kid, inFloor, now)
        return true
    }

    /** [member]'s window, closed. */
    fun close(member: String) {
        open.remove(member)
    }

    /** Every window, closed: this phone left the session, or its key changed. */
    fun closeAll() = open.clear()

    /**
     * The members of [groupId] owed a pairwise HERE for session [sid] under own key [kid] now: their window is open for
     * that session and key and not aged out, their budget holds, and [entitled] says they may have the key. A window whose
     * session, key or age is past is closed here; one whose budget is spent too.
     */
    fun due(
        groupId: String,
        sid: String,
        kid: Int,
        now: Long,
        entitled: (member: String, floored: Boolean) -> Boolean,
    ): List<String> {
        prune(now)
        val stale = open.filter { (member, w) -> w.sid != sid || w.kid != kid || now - w.openedAt > WINDOW_MS || spent(groupId to member) }
        stale.keys.forEach(open::remove)
        return open.filter { (member, w) -> entitled(member, w.floored) }.keys.toList()
    }

    /** Whether [member] is still owed a pairwise HERE for [sid] under [kid]: [due]'s rule for one member, at the seal. */
    fun owes(
        groupId: String,
        sid: String,
        member: String,
        kid: Int,
        now: Long,
        entitled: (member: String, floored: Boolean) -> Boolean,
    ): Boolean {
        val w = open[member] ?: return false
        return w.sid == sid && w.kid == kid && now - w.openedAt <= WINDOW_MS && !spent(groupId to member) && entitled(member, w.floored)
    }

    /** One pairwise HERE went to [member] of [groupId] at [now]: booked against their hourly budget. */
    fun sent(
        groupId: String,
        member: String,
        now: Long,
    ) {
        sends.getOrPut(groupId to member) { ArrayDeque() }.addLast(now)
    }

    /** Whether a window toward [member] is open (for the tests and the bridge). */
    fun isOpen(member: String): Boolean = member in open

    private fun spent(key: Pair<String, String>): Boolean = (sends[key]?.size ?: 0) >= SENDS_PER_HOUR

    // The books' entries an hour old, gone; a (group, member) with none left forgotten, so the books hold only members
    // that triggered a window within the hour.
    private fun prune(now: Long) {
        for (book in sends.values) while (book.isNotEmpty() && now - book.first() > HOUR_MS) book.removeFirst()
        sends.values.removeAll { it.isEmpty() }
        starts.values.removeAll { now - it > HOUR_MS }
    }

    companion object {
        /** The least time between two windows' starts toward one member of a group: an offer's life. */
        const val START_FLOOR_MS = GroupCallManager.OFFER_MS

        /** The most pairwise HEREs to one member of a group in an hour: ten minutes of the beacon's 20 s loop. */
        const val SENDS_PER_HOUR = 30

        /** How long a window stays open with no other reason to close: past it, a member who never joined is let be. */
        const val WINDOW_MS = 10 * 60_000L

        private const val HOUR_MS = 3_600_000L
    }
}
