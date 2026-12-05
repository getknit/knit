package app.getknit.knit.call

import app.getknit.knit.data.message.CallRecord

/**
 * A group's mesh call while it is on, as the thread's card draws it (ADR 2026-11.ry36's amendment of 2026-12-01): the
 * card's row [rowId], who is in the call now ([inIt], this phone among them when [joined]).
 */
data class LiveGroupCall(
    val groupId: String,
    val rowId: String,
    val inIt: Set<String>,
    val joined: Boolean,
)

/**
 * One card per call in a group's thread (ADR 2026-11.ry36's amendment of 2026-12-01), decided from what this phone
 * sees of the group's sessions: its offers ([GroupCallManager.offers]) and the session it is in
 * ([GroupCallManager.latest]). Pure and clocked by the caller (`GroupCallEpisodesTest`); not thread-safe.
 *
 * A call, an episode here, runs from the first moment a session of the group is offered or joined until none has been
 * for [graceMs]: a glare move, a leave and rejoin or a call started again soon after fold into the one card. Its row is
 * keyed by an id this phone mints ([newId]), never a session id a peer chose. A group opens at most [perHour] new
 * episodes an hour; past that, a call folds into the group's last card, so a member starting call after call cannot
 * fill the thread.
 *
 * [update] answers the rows to write: the first sight of a call, a change in who was in it or whether this phone was,
 * its end, and every [seenStepMs] while it is on, so a row a process death left open reads as ended near when it did
 * (`CallRecord.lastSeenAt`).
 */
class GroupCallEpisodes(
    private val newId: () -> String,
    private val graceMs: Long = GRACE_MS,
    private val perHour: Int = PER_HOUR,
    private val seenStepMs: Long = SEEN_STEP_MS,
) {
    /**
     * A row to write: the card of [groupId]'s call, placed at [startedAt]; [first] for its first write, the only one that
     * may insert it. Every later one rewrites it in place, so a card the person deleted stays gone ([retire]).
     */
    data class Row(
        val groupId: String,
        val startedAt: Long,
        val record: CallRecord,
        val first: Boolean,
    )

    private class Episode(
        val groupId: String,
        val id: String,
        val startedAt: Long,
    ) {
        val participants = LinkedHashSet<String>()
        var joinedMs = 0L
        var joinedSince: Long? = null
        var everJoined = false
        var lastOnAt = startedAt
        var ended = false
        var written: CallRecord? = null
        var writtenAt = 0L
        var writtenJoined = false

        // Its row is gone (deleted, or its thread left or deleted): nothing of this call is written again.
        var gone = false
    }

    private val open = HashMap<String, Episode>()

    // Each group's newest card that ended, which a call past the hourly cap folds into.
    private val last = HashMap<String, Episode>()

    // When each group's cards opened in the last hour.
    private val starts = HashMap<String, ArrayDeque<Long>>()

    /** Whether a call is on or inside its grace in any group: the caller keeps asking while it is. */
    val anyOpen: Boolean get() = open.isNotEmpty()

    /**
     * Brings the cards up to [offers] and [session] at [now], [selfId] being this phone; the rows that changed.
     * [session] is the latest session joined, with its `endedAt` once left.
     */
    fun update(
        offers: Map<String, GroupCallOffer>,
        session: GroupCallState?,
        selfId: String,
        now: Long,
    ): List<Row> {
        val joinedIn = session?.takeIf { it.endedAt == null }?.groupId
        val on = offers.keys + listOfNotNull(joinedIn)
        val rows = mutableListOf<Row>()
        for (groupId in on) {
            val ep = open[groupId] ?: begin(groupId, now)
            val joined = joinedIn == groupId
            ep.participants += offers[groupId]?.members.orEmpty()
            if (joined) {
                ep.participants += checkNotNull(session).connected
                ep.participants += selfId
                if (ep.joinedSince == null) ep.joinedSince = now
                ep.everJoined = true
            } else {
                closeJoin(ep, leftAt(session, groupId, now))
            }
            ep.lastOnAt = now
            ep.ended = false
            write(ep, now, on = true)?.let(rows::add)
        }
        for (ep in open.values.filter { it.groupId !in on }) {
            closeJoin(ep, leftAt(session, ep.groupId, now))
            if (now - ep.lastOnAt >= graceMs) {
                ep.ended = true
                open.remove(ep.groupId)
                last[ep.groupId] = ep
            }
            write(ep, now, on = false)?.let(rows::add)
        }
        return rows
    }

    /**
     * The card [id] of [groupId] is gone from the store: the person deleted it, or left or deleted the group. Nothing of
     * that call is written again, nor of a later call that folds into it past the hourly cap, so the card never comes back.
     */
    fun retire(
        groupId: String,
        id: String,
    ) {
        open[groupId]?.takeIf { it.id == id }?.gone = true
        last[groupId]?.takeIf { it.id == id }?.gone = true
    }

    /** The calls on now, by group, for the cards' live state; [update] first. */
    fun live(
        offers: Map<String, GroupCallOffer>,
        session: GroupCallState?,
        selfId: String,
    ): Map<String, LiveGroupCall> {
        val joinedIn = session?.takeIf { it.endedAt == null }
        return (offers.keys + listOfNotNull(joinedIn?.groupId))
            .mapNotNull { groupId ->
                val ep = open[groupId]?.takeIf { !it.gone } ?: return@mapNotNull null
                val joined = joinedIn?.groupId == groupId
                val inIt = if (joined) checkNotNull(joinedIn).connected + selfId else offers[groupId]?.members.orEmpty()
                groupId to LiveGroupCall(groupId, CallRecord.rowId(ep.id), inIt, joined)
            }.toMap()
    }

    // A new card for [groupId], or its last one again past the hourly cap.
    private fun begin(
        groupId: String,
        now: Long,
    ): Episode {
        val opened = starts.getOrPut(groupId) { ArrayDeque() }
        while (opened.isNotEmpty() && now - opened.first() >= HOUR_MS) opened.removeFirst()
        val folded = last[groupId]?.takeIf { opened.size >= perHour }
        val ep = folded ?: Episode(groupId, newId(), now).also { opened.addLast(now) }
        if (folded != null) last.remove(groupId)
        open[groupId] = ep
        return ep
    }

    // When this phone left [groupId]'s session: the session's own end where it is that group's, else [now].
    private fun leftAt(
        session: GroupCallState?,
        groupId: String,
        now: Long,
    ): Long = session?.takeIf { it.groupId == groupId }?.endedAt ?: now

    private fun closeJoin(
        ep: Episode,
        at: Long,
    ) {
        val since = ep.joinedSince ?: return
        ep.joinedMs += (at - since).coerceAtLeast(0L)
        ep.joinedSince = null
    }

    // The card's row when it changed in what it shows, or while the call is [on] when it was last written [seenStepMs] ago
    // (in the grace its last sight does not move, so there is nothing to refresh).
    private fun write(
        ep: Episode,
        now: Long,
        on: Boolean,
    ): Row? {
        if (ep.gone) return null
        val joinedMs = if (ep.everJoined) ep.joinedMs + (ep.joinedSince?.let { now - it } ?: 0L) else null
        val record =
            CallRecord(
                id = ep.id,
                outgoing = true,
                walkie = true,
                group = true,
                connectedAt = ep.startedAt,
                endedAt = ep.lastOnAt.takeIf { ep.ended },
                participants = ep.participants.toList(),
                joinedMs = joinedMs,
                lastSeenAt = ep.lastOnAt,
            )
        val before = ep.written
        val joinedNow = ep.joinedSince != null
        // A join's time grows while it lasts: what the card shows changes only as this phone comes or goes.
        val shown =
            before == null ||
                before.participants != record.participants ||
                before.endedAt != record.endedAt ||
                ep.writtenJoined != joinedNow
        if (!shown && (!on || now - ep.writtenAt < seenStepMs)) return null
        ep.written = record
        ep.writtenAt = now
        ep.writtenJoined = joinedNow
        return Row(ep.groupId, ep.startedAt, record, first = before == null)
    }

    companion object {
        /** How long a group goes without a call before its card ends: a restart inside it is the same call. */
        const val GRACE_MS = 2 * 60_000L

        /** The most cards a group opens in an hour; past it a call folds into the last one. */
        const val PER_HOUR = 6

        /** How often an open card's row is written while nothing it shows changes, for its end after a process death. */
        const val SEEN_STEP_MS = 60_000L

        private const val HOUR_MS = 60 * 60_000L
    }
}
