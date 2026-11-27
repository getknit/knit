package app.getknit.knit.call

/**
 * Which group calls this phone announces, and when the announcement may make a sound (ADR 2026-11.ry36, docs/VOICE_CALLS.md
 * C-3.15-8): notify, never ring.
 *
 * - **One heads-up per group**, for its [GroupCallOffer]: posted when the call is first offered, replaced in place when the
 *   group's offered session changes, cleared when the offer ends.
 * - **Never for a session this phone joined or left**, nor while the group is silenced (the per-chat mute): joining a
 *   call, or hanging up and hearing it go on, is no news. A glare switch's session counts as joined.
 * - **One audible alert per group per [alertFloorMs]**, whatever the session id: a member who starts call after call, or
 *   grinds a fresh id for each beacon, replaces a silent heads-up at most (the security design pass of 2026-11-26).
 *
 * Every table is one entry per group, never a shared FIFO a stream of fresh ids could flush. Pure and not thread-safe:
 * its one caller is `GroupCallNotices`' collector (`GroupCallAlertsTest`).
 */
class GroupCallAlerts(
    private val alertFloorMs: Long = ALERT_FLOOR_MS,
) {
    /** What the heads-up of a group should do. */
    sealed interface Notice {
        /** Post (or replace) the heads-up for [offer], with a sound when [alert]. */
        data class Post(
            val offer: GroupCallOffer,
            val alert: Boolean,
        ) : Notice

        /** Take the heads-up of [groupId] down. */
        data class Clear(
            val groupId: String,
        ) : Notice
    }

    // The session each group's heads-up shows, when each group last alerted, and the sessions this phone was in.
    private val posted = HashMap<String, String>()
    private val alertedAt = HashMap<String, Long>()
    private val joined = HashMap<String, ArrayDeque<String>>()

    /**
     * The notices due as [offers] stand at [now], with this phone in [session] (null when in none); [silenced] says
     * whether a group's mute holds now.
     */
    fun update(
        offers: Map<String, GroupCallOffer>,
        session: GroupCallState?,
        silenced: (groupId: String) -> Boolean,
        now: Long,
    ): List<Notice> {
        session?.let { remember(it.groupId, it.id) }
        val due = offers.filter { (group, offer) -> !silenced(group) && offer.sid !in joined[group].orEmpty() }
        val out = mutableListOf<Notice>()
        for (group in posted.keys.toList()) {
            if (group !in due) {
                posted.remove(group)
                out += Notice.Clear(group)
            }
        }
        for ((group, offer) in due) {
            if (posted[group] == offer.sid) continue
            val last = alertedAt[group]
            val alert = last == null || now - last >= alertFloorMs
            if (alert) alertedAt[group] = now
            posted[group] = offer.sid
            out += Notice.Post(offer, alert)
        }
        return out
    }

    // A session this phone is in: never announced to it, now or once it has left.
    private fun remember(
        groupId: String,
        sid: String,
    ) {
        val sids = joined.getOrPut(groupId) { ArrayDeque() }
        if (sids.lastOrNull() == sid) return
        sids.remove(sid)
        sids.addLast(sid)
        while (sids.size > JOINED_KEPT) sids.removeFirst()
    }

    companion object {
        /** The least time between two heads-ups of one group that make a sound. */
        const val ALERT_FLOOR_MS = 10 * 60_000L

        // The sessions of a group remembered as joined: the call and a glare switch or two.
        private const val JOINED_KEPT = 4
    }
}
