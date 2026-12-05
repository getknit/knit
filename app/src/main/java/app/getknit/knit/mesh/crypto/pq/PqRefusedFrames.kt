package app.getknit.knit.mesh.crypto.pq

/**
 * The signed frames this phone refused as a downgrade (the pqxdh contract §8 and §10, the stage 3 lab and reviews), each
 * with where its threshold-one reset stands. Two things are kept apart:
 *
 * - **Counted**, once per frame: the refusal re-opens the frame's id at the router so the sender's re-seal under the new
 *   root (same id) is not deduped, and that also lets a second path's copy of the frame through (the spool's beside the
 *   radio's, a custody re-serve). [claim] says [Turn.FIRST] only for the first, which alone counts `pqDowngradeRefused`
 *   and `pqDowngradeResetDeclined`.
 * - **Settled**: a reset sealed, a final verdict (pre-era, or our own post-quantum init meets it), or the hand-off to the
 *   3-frame heuristic. A settled frame's copies run nothing. A **deferred** one — not ready toward the sender, inside the
 *   6 h floor, a reset qerd declined — may run its gates again from its retry-not-before on ([defer]), and copies before
 *   then run nothing, so neither a storm of copies nor a second path's copy inside the same minute takes the budget twice.
 *
 * A run holds its frame ([claim] marks it in flight) until it [settle]s or [defer]s it, so two copies on two delivery
 * paths never run the gates at once. Kept per sender, since the author chose the id: at most [perSender] frames each,
 * oldest out first, so one locked fork's flood evicts only its own; and at most [maxSenders] senders, the least recently
 * refused out first. In memory: a restart may count one re-served copy again, and forgets a deferral, which the sender's
 * next refused frame starts afresh.
 */
class PqRefusedFrames(
    private val maxSenders: Int,
    private val perSender: Int,
) {
    /** What a copy of a refused frame may do: count and run ([FIRST]), run again uncounted ([RETRY]), or nothing ([NONE]). */
    enum class Turn { FIRST, RETRY, NONE }

    // Sender -> frame id -> retry-not-before (our clock; [IN_FLIGHT] while a run holds it, [SETTLED] for good). Frames
    // oldest first, senders in access order. Guarded by `synchronized(this)`.
    private val seen = LinkedHashMap<String, LinkedHashMap<String, Long>>(16, 0.75f, true)

    /**
     * Claims [senderId]'s [frameId] for a run at [now]: [Turn.FIRST] the first time it is refused here, [Turn.RETRY] for a
     * deferred frame whose retry-not-before has passed (or any deferred frame, with [force]: what it waited on just
     * changed), else [Turn.NONE]. A run it grants holds the frame until [settle] or [defer].
     */
    @Synchronized
    fun claim(
        senderId: String,
        frameId: String,
        now: Long,
        force: Boolean = false,
    ): Turn {
        val frames = seen.getOrPut(senderId) { LinkedHashMap() }
        val notBefore = frames[frameId]
        val turn =
            when {
                notBefore == null -> Turn.FIRST
                notBefore != IN_FLIGHT && notBefore != SETTLED && (force || now >= notBefore) -> Turn.RETRY
                else -> Turn.NONE
            }
        if (turn != Turn.NONE) frames[frameId] = IN_FLIGHT
        while (frames.size > perSender) frames.remove(frames.keys.first())
        while (seen.size > maxSenders) seen.remove(seen.keys.first())
        return turn
    }

    /** [senderId]'s [frameId] is done with: its copies run nothing from here on. */
    @Synchronized
    fun settle(
        senderId: String,
        frameId: String,
    ) {
        seen[senderId]?.let { if (frameId in it) it[frameId] = SETTLED }
    }

    /**
     * Settles every frame of [senderId]'s held here, deferred or in flight: a reset to it sealed, which re-seals everything
     * they sent, so none of them may fire another (the stage 3 security review).
     */
    @Synchronized
    fun settleAll(senderId: String) {
        seen[senderId]?.let { frames -> frames.keys.forEach { frames[it] = SETTLED } }
    }

    /**
     * [senderId]'s [frameId] waits: a copy at or after [notBefore] (our clock) runs its gates again, uncounted. False, and
     * nothing changed, when it is settled: a [settleAll] (a reset to the sender sealed) landed while this frame's run was in
     * flight, and the run's deferral must not undo it, or a later copy would fire a second reset. True otherwise, an evicted
     * frame included (nothing is held for it here; the caller's owed entry still retries it).
     */
    @Synchronized
    fun defer(
        senderId: String,
        frameId: String,
        notBefore: Long,
    ): Boolean {
        val frames = seen[senderId] ?: return true
        val current = frames[frameId] ?: return true
        if (current == SETTLED) return false
        frames[frameId] = notBefore.coerceIn(0L, SETTLED - 2)
        return true
    }

    /** Whether [senderId]'s [frameId] is settled for good (an evicted frame reads as not). */
    @Synchronized
    fun settled(
        senderId: String,
        frameId: String,
    ): Boolean = seen[senderId]?.get(frameId) == SETTLED

    private companion object {
        const val SETTLED = Long.MAX_VALUE
        const val IN_FLIGHT = Long.MAX_VALUE - 1
    }
}
