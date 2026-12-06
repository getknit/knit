package app.getknit.knit.mesh.crypto.pq

/**
 * The threshold-one downgrade resets owed per sender (the pqxdh contract §8, the stage 3 crypto and security reviews): the
 * latest refused frame [T] whose reset was deferred — not ready toward the sender, inside the 6 h floor, or declined —
 * which the pin and the 60 s tick retry without a copy of it. Pure, on the caller's clock.
 *
 * - An entry **expires** [ttlMs] after the refusal of the frame it carries now ([expired]): the peer re-seals 24 h of its
 *   DMs on a reset, so a reset owed for nothing newer than that brings nothing back. Anchored on the newest frame by
 *   signed time, never the first, nor the latest to arrive: a locked peer that keeps writing while we stay not ready for
 *   more than a day is still owed its last 24 h at the pin, and a re-served old frame can neither plant an early anchor
 *   nor, replayed in turn with another, keep a late one alive (the stage 3 reviews). A remnant the caller's gate passed
 *   restarts the day too ([refresh], the pqxdh contract §8, revision 31): F4's remnants are read, not refused, and only
 *   the gate (not the replay-prone refusal) vouches for them. Such a refresh also raises a remnant entry's [Entry.stamp]
 *   to the newer remnant's, never lowering it (revision 37).
 * - A decline **backs off** ([declineRetryAt]): 60 s doubling per decline, capped at the 6 h floor, so a sender whose reset
 *   keeps being declined costs one attempt per backoff step, not one a minute for a day.
 * - **Bounded** at [max] senders. Past it a budgeted (group-only) sender's entry goes first, oldest first, and a direct
 *   contact's only when none is left: a swarm of declining group-only Sybils can't push an honest contact's owed reset out.
 *   So a full table of contacts drops a new roster-only debt itself (the pqxdh contract §8, revision 39).
 *
 * In memory: a restart forgets an owed reset, and the sender's next refused frame starts it afresh. Thread-safe.
 */
class PqOwedResets<T>(
    private val max: Int,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    /**
     * One owed reset: the [frame] that deferred it, its signed time [signedAt] (the sender's clock, clamped), when that frame
     * was refused here, how often declined, and who it is for. [stamp] is set only for F4's remnant (the pqxdh contract §8,
     * revisions 30, 31 and 37): the remnant's init stamp, clamped at its read, which the caller's retries judge the debt by.
     */
    class Entry<T>(
        val frame: T,
        val frameId: String,
        val signedAt: Long,
        val refusedAt: Long,
        val declines: Int,
        val budgeted: Boolean,
        val stamp: Long? = null,
    )

    // Sender -> entry, oldest first; guarded by `synchronized(this)`.
    private val entries = LinkedHashMap<String, Entry<T>>()

    /**
     * Owes [senderId] a reset for [frame] ([frameId], signed at [signedAt]), deferred at [now]. A frame **signed later** than
     * the entry's takes the entry over and re-anchors its expiry at [now]; one signed no later keeps the entry and its
     * anchor, so a fork alternating a sender's old signed frames can't hold an entry past its day (the stage 3 security
     * review); the same frame deferred again (a retry) keeps its anchor too, or a retry would never let it expire. The
     * declines carry over either way, so a fresh frame id can't reset the backoff; [declined] counts one more.
     * [budgeted]: the sender is kept only through a group. [takeOver]: another frame takes the entry over whatever its
     * signed time — F4's remnant (the pqxdh contract §8, revision 30), whose copies never come back to retry it, bounded
     * by its own gate and floor. Such a re-raise keeps the declines too (revision 31); its first run is the caller's, at
     * once, never deferred to the previous entry's retry-not-before, and the back-off resumes from the kept count after it
     * (revision 32). [stamp] (a remnant's, [Entry.stamp]) follows the frame; a take-over by a remnant over a remnant keeps
     * the larger of the two, as [refresh] does (revision 37), and a refusal taking over carries none, so its retries are a
     * refusal's. Answers the senders a full table gave up, [senderId] itself included when its own debt was the one dropped,
     * so the caller ends their one-off wants (the pqxdh contract §5, revision 42: a want lives with its debt).
     */
    @Synchronized
    @Suppress("LongParameterList") // the frame, its two times, and how it was deferred
    fun owe(
        senderId: String,
        frame: T,
        frameId: String,
        signedAt: Long,
        now: Long,
        budgeted: Boolean,
        declined: Boolean,
        takeOver: Boolean = false,
        stamp: Long? = null,
    ): List<String> {
        val previous = entries.remove(senderId)
        val takesOver = previous == null || (previous.frameId != frameId && (takeOver || signedAt > previous.signedAt))
        val kept = previous?.stamp
        entries[senderId] =
            Entry(
                frame = if (takesOver) frame else checkNotNull(previous).frame,
                frameId = if (takesOver) frameId else checkNotNull(previous).frameId,
                signedAt = if (takesOver) signedAt else checkNotNull(previous).signedAt,
                refusedAt = if (takesOver) now else checkNotNull(previous).refusedAt,
                declines = (previous?.declines ?: 0) + if (declined) 1 else 0,
                budgeted = budgeted,
                // Only a remnant taking over a remnant keeps the larger stamp; a refusal taking over carries none, so its
                // retries judge it as a refusal (the batch crypto review).
                stamp =
                    if (!takesOver) {
                        kept
                    } else if (stamp != null) {
                        larger(stamp, kept)
                    } else {
                        null
                    },
            )
        val evicted = mutableListOf<String>()
        while (entries.size > max) {
            val out = entries.entries.firstOrNull { it.value.budgeted }?.key ?: entries.keys.first()
            entries.remove(out)
            evicted += out
        }
        return evicted
    }

    /**
     * Restarts [senderId]'s entry's day at [now], whatever frame it carries (the pqxdh contract §8, revision 31): a gated
     * remnant from a still-stuck peer keeps its debt owed, though only a new ephemeral past the floor may raise it again.
     * The new remnant's [stamp], clamped at its own read, raises a remnant entry's [Entry.stamp] to the larger of the two
     * (revision 37), so a root established between the two stamps doesn't settle a debt the newer remnant shows is still
     * owed; it never lowers it, and an entry with no stamp (a refusal's) gets none. Nothing else of the entry moves —
     * [Entry.frame], [Entry.frameId], [Entry.signedAt] and [Entry.declines] stay — and a clock stepped back keeps the later
     * anchor. No entry, nothing.
     */
    @Synchronized
    fun refresh(
        senderId: String,
        now: Long,
        stamp: Long? = null,
    ) {
        val e = entries[senderId] ?: return
        val raised = e.stamp?.let { larger(stamp, it) }
        entries[senderId] = Entry(e.frame, e.frameId, e.signedAt, maxOf(e.refusedAt, now), e.declines, e.budgeted, raised)
    }

    /** The larger of two remnant stamps, either absent (revision 37: a stamp is raised, never lowered). */
    private fun larger(
        a: Long?,
        b: Long?,
    ): Long? = if (a == null || b == null) a ?: b else maxOf(a, b)

    /** The entry for [senderId], or null. */
    @Synchronized
    fun entry(senderId: String): Entry<T>? = entries[senderId]

    /** Every entry, or only [senderId]'s, oldest first, as (sender, entry). */
    @Synchronized
    fun entries(senderId: String? = null): List<Pair<String, Entry<T>>> =
        if (senderId != null) listOfNotNull(entries[senderId]?.let { senderId to it }) else entries.map { it.key to it.value }

    /** Drops [senderId]'s entry; with [frameId], only while it is that frame's. */
    @Synchronized
    fun remove(
        senderId: String,
        frameId: String? = null,
    ) {
        if (frameId == null || entries[senderId]?.frameId == frameId) entries.remove(senderId)
    }

    /** Whether [entry] is past its [ttlMs] at [now] (a clock stepped back reads as not expired). */
    fun expired(
        entry: Entry<*>,
        now: Long,
    ): Boolean = now - entry.refusedAt >= ttlMs

    /** How many senders are owed a reset. */
    val size: Int get() = synchronized(this) { entries.size }

    companion object {
        /** The peer's reset re-seals its last 24 h; an owed reset older than that brings nothing back. */
        const val DEFAULT_TTL_MS = 24 * 60 * 60_000L

        /** The first retry after a decline: qerd's minute guard (the receiver's floor). */
        const val FIRST_RETRY_MS = 60_000L

        /** The backoff's ceiling: the 6 h undecryptable floor. */
        const val MAX_RETRY_MS = 6 * 60 * 60_000L

        // 60 s << 9 = 8.5 h > 6 h: a step past it would only overflow the shift.
        private const val MAX_STEP = 9

        /** When a reset declined for the [declines]th time (1 the first) may run again after [now]. */
        fun declineRetryAt(
            now: Long,
            declines: Int,
        ): Long = now + (FIRST_RETRY_MS shl (declines - 1).coerceIn(0, MAX_STEP)).coerceAtMost(MAX_RETRY_MS)
    }
}
