package app.getknit.knit.mesh.crypto.pq

/**
 * The pace of this phone's **at-once** post-quantum re-roots (the pqxdh contract §9, revisions 1 and 7): the smaller node id
 * re-roots a classical session as soon as it is ready toward an accepted peer, and an app update makes that every eligible
 * session at once. Each re-root is a flooded, custodied 1.6 kB init under our id, so at most [maxInFlight] wait for their
 * answer at a time and at most [maxPerHour] start in any hour, or an update (or a Sybil swarm that got itself accepted)
 * would burn this phone's custody quota of 200 frames per sender. The next-seal re-root is never paced: a seal the user
 * starts pays for its own frame.
 *
 * A slot frees on the first of: the session confirms, its root moves another way ([settle]'s `stillPending` answers false
 * for both), or [slotMs] passes. Pure and in memory, with an injected clock: a restart forgets the counters, which costs at
 * most one more window's worth of re-roots, never a stuck one.
 */
class PqReRootPacer(
    private val clock: () -> Long,
    private val maxInFlight: Int = MAX_IN_FLIGHT,
    private val maxPerHour: Int = MAX_PER_HOUR,
    private val slotMs: Long = SLOT_MS,
) {
    /** A re-root waiting for its answer: when it started, and the root tag it left the session on (null until [started]). */
    private class Slot(
        val at: Long,
        var rootTag: Long? = null,
    )

    private val inFlight = LinkedHashMap<String, Slot>()

    /** Start times inside the last hour, oldest first: the hourly budget. */
    private val starts = ArrayDeque<Long>()

    /**
     * Reserves a slot for [peerId] now, or false: one is already in flight for it, [maxInFlight] are, or [maxPerHour] have
     * started in the last hour. A reservation that sealed nothing is handed back with [cancel], uncounted.
     */
    @Synchronized
    fun tryStart(peerId: String): Boolean {
        val now = clock()
        expire(now)
        if (peerId in inFlight || inFlight.size >= maxInFlight || starts.size >= maxPerHour) return false
        inFlight[peerId] = Slot(now)
        starts.addLast(now)
        return true
    }

    /** The reservation's re-root went out, leaving the session on the root [rootTag] names (`RatchetCrypto.rootTag`). */
    @Synchronized
    fun started(
        peerId: String,
        rootTag: Long?,
    ) {
        inFlight[peerId]?.rootTag = rootTag
    }

    /** The reservation sealed nothing: the slot and its hourly count go back. */
    @Synchronized
    fun cancel(peerId: String) {
        val slot = inFlight.remove(peerId) ?: return
        starts.remove(slot.at)
    }

    /** The peers whose re-root is in flight, each with the root tag it left the session on: [settle]'s input. */
    @Synchronized
    fun inFlight(): Map<String, Long?> = inFlight.mapValues { it.value.rootTag }

    /**
     * Frees every slot whose re-root is no longer pending — [stillPending] false: the session confirmed, or its root moved
     * another way since — and every one older than [slotMs].
     */
    suspend fun settle(stillPending: suspend (peerId: String, rootTag: Long?) -> Boolean) {
        val done = inFlight().filter { (peer, tag) -> !stillPending(peer, tag) }.keys
        synchronized(this) {
            done.forEach { inFlight.remove(it) }
            expire(clock())
        }
    }

    private fun expire(now: Long) {
        inFlight.entries.removeAll { now - it.value.at >= slotMs }
        while (starts.isNotEmpty() && now - starts.first() >= HOUR_MS) starts.removeFirst()
    }

    companion object {
        /** At-once re-roots waiting for an answer at one time (contract §9). */
        const val MAX_IN_FLIGHT = 4

        /** At-once re-roots started in any hour (contract §9). */
        const val MAX_PER_HOUR = 30

        /** When a re-root's slot frees without an answer (contract §9, revision 7). */
        const val SLOT_MS = 15 * 60_000L

        private const val HOUR_MS = 60 * 60_000L
    }
}
