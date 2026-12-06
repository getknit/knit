package app.getknit.knit.mesh

/**
 * The ids of the `pqkeys` frames this phone dropped before reading them, or refused for a reason a later answer may not
 * share — its sender unpinned, post-quantum off, a version outside the clock window, or a held frame evicted (ADR
 * 2026-11.d97g). A key answer reuses its flood's id, and the router marked that id seen at the first copy, so for the
 * `SeenSet` window the answer would drop as a duplicate; `InboundPipeline.reopenPqKeysFor` reopens every id held here for
 * a wanted sender. In memory, since the dedup window it bridges is in memory too.
 *
 * Hardened against a forger (the stage 2 reviews): a note is taken only for a frame whose `signed` is at least
 * [MIN_SIGNED_BYTES] (the fixed fields alone are about 8.85 kB, so a cheap small frame claiming P is ignored); each sender
 * keeps its first [PER_SENDER] ids within [ttlMs], so a newer forged note can't push out the real flood's id; and the
 * table never evicts a live entry for a new sender — at [MAX_SENDERS] it only drops entries past [ttlMs], which the dedup
 * window has forgotten anyway, so a crowd of forged senders can't flush an honest one.
 */
internal class PqDropped(
    private val ttlMs: Long = SeenSet.DEFAULT_TTL_MS,
) {
    private class Noted(
        val id: String,
        val at: Long,
    )

    private val bySender = HashMap<String, MutableList<Noted>>()

    @Synchronized
    fun note(
        sender: String,
        id: String,
        signedBytes: Int,
        now: Long,
    ) {
        if (signedBytes < MIN_SIGNED_BYTES) return
        val held = bySender[sender]
        if (held == null) {
            if (bySender.size >= MAX_SENDERS) prune(now)
            if (bySender.size >= MAX_SENDERS) return
            bySender[sender] = mutableListOf(Noted(id, now))
            return
        }
        held.removeAll { now - it.at >= ttlMs }
        if (held.any { it.id == id } || held.size >= PER_SENDER) return
        held += Noted(id, now)
    }

    @Synchronized
    fun forget(
        sender: String,
        id: String,
    ) {
        val held = bySender[sender] ?: return
        held.removeAll { it.id == id }
        if (held.isEmpty()) bySender.remove(sender)
    }

    /** Every id held for [sender], oldest first, and forgets them: each is reopened once. */
    @Synchronized
    fun take(sender: String): List<String> = bySender.remove(sender)?.map { it.id }.orEmpty()

    private fun prune(now: Long) {
        val senders = bySender.values.iterator()
        while (senders.hasNext()) {
            val held = senders.next()
            held.removeAll { now - it.at >= ttlMs }
            if (held.isEmpty()) senders.remove()
        }
    }

    companion object {
        /** The smallest `signed` a real `pqkeys` frame can have: its keys and signatures alone are about 8.85 kB. */
        const val MIN_SIGNED_BYTES = 8_800

        /** Ids kept per sender: the flood's, and a few re-wraps or answers. */
        const val PER_SENDER = 4

        /** Senders held at once. */
        const val MAX_SENDERS = 256
    }
}

/**
 * When each sender last had a newer `pqkeys` frame reach the verifies (the security reviews): a sender outside the keep
 * set gets at most one verify attempt a [floorMs], accepted or refused, so a stranger re-publishing or sending bad
 * signatures can't make this phone run an ML-DSA verify and a 9 kB write per frame. A local refusal only (the router
 * relays regardless). In memory and bounded by [max] (least recently ticked evicted): a restart, or eviction by a
 * crowd, only lets a sender's next frame through early.
 */
internal class PqSenderFloor(
    private val floorMs: Long = FLOOR_MS,
    max: Int = MAX_SENDERS,
) {
    private val accepted =
        object : LinkedHashMap<String, Long>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean = size > max
        }

    /** Whether [sender] had a frame accepted within the floor before [now]. */
    @Synchronized
    fun floored(
        sender: String,
        now: Long,
    ): Boolean = accepted[sender]?.let { now - it < floorMs } == true

    /** [sender]'s frame reached the verifies at [now], whatever they then said: its hour starts. */
    @Synchronized
    fun onVerified(
        sender: String,
        now: Long,
    ) {
        accepted[sender] = now
    }

    companion object {
        const val FLOOR_MS = 60 * 60_000L
        const val MAX_SENDERS = 1_024
    }
}

/**
 * One token bucket shared by every `pqkeys` sender outside the keep set (the pqxdh contract §4, "What a verify costs",
 * revision 42): beside [PqSenderFloor]'s hour per sender, a frame from such a sender also takes a token before the
 * verifies and the store, so a swarm of pinned strangers — each with its own hour — can't buy ML-DSA verifies and 9 kB
 * writes without bound. A kept peer never draws on it. [capacity] tokens, refilled one per [refillMs]; full at the start.
 *
 * The numbers are iOS's (32, one per 10 s): a burst of 32 strangers' first publishes (a crowd after an update) all pin,
 * and a sustained swarm buys at most 360 verifies an hour, a few seconds of one core and a pool that byte-caps itself
 * (`PeerPqRepository.POOL_MAX_BYTES`). The same numbers on both ports keep a crowd's pins alike in the interop run. A
 * local refusal only (the router relays regardless). In memory: a restart refills it. Pure, on the caller's clock.
 */
internal class PqStrangerBucket(
    private val capacity: Int = CAPACITY,
    private val refillMs: Long = REFILL_MS,
) {
    private var tokens = capacity
    private var refilledAt: Long? = null

    /**
     * Takes one token at [now], true when one was left. Refills first by the whole [refillMs] steps since the last refill;
     * a clock stepped back refills nothing and keeps the later stamp.
     */
    @Synchronized
    fun take(now: Long): Boolean {
        val since = refilledAt
        if (since == null) {
            refilledAt = now
        } else if (now > since) {
            val steps = (now - since) / refillMs
            if (steps > 0) {
                tokens = (tokens + minOf(steps, capacity.toLong()).toInt()).coerceAtMost(capacity)
                refilledAt = if (tokens == capacity) now else since + steps * refillMs
            }
        }
        if (tokens == 0) return false
        tokens--
        return true
    }

    companion object {
        /** The burst: as many strangers' frames as reach the verifies back to back. */
        const val CAPACITY = 32

        /** One token back per this many milliseconds. */
        const val REFILL_MS = 10_000L
    }
}
