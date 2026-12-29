package app.getknit.knit.mesh

import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.mesh.crypto.ratchet.SessionTransactor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.Locale

/**
 * The quota hold on re-sent DM copies (the session-set contract §6, "How a re-seal runs", revisions 86 to 91): a batch of
 * re-sends toward a set peer goes only while this phone's live re-sent copies toward every set peer together, joined with
 * the batch's ids, stay within [LIMIT], half a carrier's per-sender quota. Otherwise it waits until enough copies age out.
 *
 * - **By id.** A carrier keeps the first copy under an id, so the test is on the union of the live tags and the batch's.
 * - **A batch that adds no new id** goes at once only while no batch is held and able to go; while one is, it takes its
 *   turn in the queue (revision 88).
 * - **The head** is the first wait, first held first, that can go now (revision 92): one the pass found [stalled] keeps its
 *   place and is passed over.
 * - **A second pass** seals only its ids that are live, or that fit while no batch is held ([fitting], revision 88).
 * - **Live** is a copy whose stamp is within custody's DM TTL plus the skew before now, and no more than the skew after it
 *   ([Store.live]).
 * - **What counts:** every re-sent copy toward a set peer that seals and floods ([recordCopy]), a late first send included
 *   (counted, never held), and kept after its DM is deleted or its peer removed. A ✓✓ or a re-answer records nothing.
 * - **First held, first admitted:** a batch that must wait becomes a [Wait] at the queue's tail, one per peer and
 *   [WaitKind], and while one is queued no later wait goes ahead of it, so no peer starves by pass order or node id.
 * - **Durable** (revision 91): the waits are the store's, so a restart keeps them and their order; the queue is read back
 * from the store at first use. A wait ends when it goes, or when its peer leaves the set, enters `blockedNodeIds` or
 * falls outside the
 *   keep set (revision 92), never with the peer's run. A start chunk or second-pass ids keep their place while any id is
 *   left; only a run's batch is released whole when admitted.
 *
 * What is admitted counts at once ([reserved]), until its copies are recorded or [RESERVE_MS] passes, so two callers can't
 * both fill the same room.
 */
internal class ResendQuota(
    private val store: Store,
    private val limit: Int = LIMIT,
    // The database transaction every locked section opens before [mutex] (transaction outer, mutex inner), as the ratchet
    // facades do ([SessionTransactor]): a path holding the transaction that then reaches this lock, and one holding this
    // lock that then reaches the database, can't wait on each other.
    private val transact: SessionTransactor = SessionTransactor.None,
) {
    /** What a wait holds back. */
    enum class WaitKind(
        val code: Int,
    ) {
        /** A run's next batch. */
        BATCH(0),

        /** A chunk of the start pass's marked ids. */
        START(1),

        /** Ids a second pass couldn't fit, or a batch's ids still to go. */
        RETRY(2),
        ;

        companion object {
            fun of(code: Int): WaitKind? = entries.firstOrNull { it.code == code }
        }
    }

    /** One wait in the queue: [ids] still owed to [peer], held since [heldAt], its place [seq]. */
    data class Wait(
        val seq: Long,
        val peer: String,
        val kind: WaitKind,
        val ids: List<String>,
        val heldAt: Long,
    )

    /** Where the live copies and the waits are kept: `resent_copies` by [tag], and `resend_waits`. */
    interface Store {
        /** Writes or raises the copy [tag]'s stamp to [at]. */
        suspend fun record(
            tag: String,
            at: Long,
        )

        /** The tags live at [now]: stamped within custody's DM TTL plus the skew before it, and the skew after it. */
        suspend fun live(now: Long): Set<String>

        /** Every wait, first held first. */
        suspend fun waits(): List<Wait>

        /** Adds a wait at the tail: its [Wait.seq]. */
        suspend fun addWait(
            peer: String,
            kind: WaitKind,
            ids: List<String>,
            at: Long,
        ): Long

        /** Rewrites the ids wait [seq] still owes. */
        suspend fun updateWait(
            seq: Long,
            ids: List<String>,
        )

        /** Drops wait [seq]. */
        suspend fun removeWait(seq: Long)

        /** Drops every wait toward [peer]. */
        suspend fun removeWaitsOf(peer: String)

        /** The ids of our DMs to [peer] still present and unacked: what a wait read back at a restart may still owe. */
        suspend fun owedTo(peer: String): Set<String>
    }

    private val mutex = Mutex()

    /** [block] under the transaction, then [mutex]: the one order every section here takes. */
    private suspend fun <T> locked(block: suspend () -> T): T = transact.transact { mutex.withLock { block() } }

    private val queue = ArrayList<Wait>()
    private var loaded = false
    private var stalled: Set<Long> = emptySet()
    private val reserved = HashMap<String, Long>()

    /** Records our re-sent copy of DM [id], stamped [at]. */
    suspend fun recordCopy(
        me: String,
        id: String,
        at: Long,
    ) {
        val t = tag(me, id)
        store.record(t, at)
        locked { reserved.remove(t) }
    }

    /**
     * Whether the batch [ids] toward [peer] may go now (and is counted at once if so). [waiting] is every id the wait
     * ([peer], [kind]) owes, [ids] among them: false holds it, queued as that wait until it is admitted or dropped; true
     * leaves the wait owing what [waiting] has beyond [ids], in its place, or drops it when nothing is left. [keep] leaves
     * the wait as it is when admitted, for the caller to [forget] what went once it has.
     */
    suspend fun admit(
        peer: String,
        kind: WaitKind,
        me: String,
        ids: List<String>,
        now: Long,
        waiting: List<String> = ids,
        keep: Boolean = false,
    ): Boolean =
        locked {
            val q = load()
            val live = liveNow(now)
            val adds = ids.map { tag(me, it) }.filterNot { it in live }.toSet()
            val own = q.firstOrNull { it.peer == peer && it.kind == kind }
            val ahead = q.firstOrNull { it.seq !in stalled }
            // A batch adding no new id takes no slot: only the queue holds it (revisions 87 and 88).
            val admitted = (ahead == null || ahead === own) && (adds.isEmpty() || live.size + adds.size <= limit)
            if (admitted) {
                adds.forEach { reserved[it] = now }
                if (!keep) own?.let { settle(q, it, waiting - ids.toSet()) }
            } else {
                hold(q, own, peer, kind, waiting, now)
            }
            admitted
        }

    /** Queues [ids] toward [peer] as a [kind] wait without trying it, merged into one already held there. */
    suspend fun hold(
        peer: String,
        kind: WaitKind,
        ids: List<String>,
        now: Long,
    ) = locked {
        val q = load()
        val own = q.firstOrNull { it.peer == peer && it.kind == kind }
        hold(q, own, peer, kind, (own?.ids.orEmpty() + ids).distinct(), now)
    }

    /**
     * Of a second pass's [ids], those it may seal now (revision 88): every id already live, and the others in order while
     * they fit and no batch is held, counted at once. The rest are for the caller to [hold].
     */
    suspend fun fitting(
        me: String,
        ids: List<String>,
        now: Long,
    ): Set<String> =
        locked {
            val live = liveNow(now).toMutableSet()
            val open = load().none { it.seq !in stalled }
            ids.filterTo(LinkedHashSet()) { id ->
                val t = tag(me, id)
                when {
                    t in live -> {
                        true
                    }

                    open && live.size < limit -> {
                        live += t
                        reserved[t] = now
                        true
                    }

                    else -> {
                        false
                    }
                }
            }
        }

    /**
     * The waits the pass found unable to go now (revision 92): each keeps its place, and the head is the first wait not
     * among them.
     */
    suspend fun markStalled(seqs: Set<Long>) = locked { stalled = seqs }

    /** Takes [ids] out of [peer]'s [kind] wait, which goes once none is left: they went by another path. */
    suspend fun forget(
        peer: String,
        kind: WaitKind,
        ids: Collection<String>,
    ) = locked {
        val q = load()
        val own = q.firstOrNull { it.peer == peer && it.kind == kind } ?: return@locked
        settle(q, own, own.ids - ids.toSet())
    }

    /** Takes [ids] out of every wait toward [peer], each going once none is left: a user deleted their DMs. */
    suspend fun forgetIds(
        peer: String,
        ids: Collection<String>,
    ) = locked {
        val q = load()
        val gone = ids.toSet()
        q.filter { it.peer == peer && it.ids.any { id -> id in gone } }.forEach { settle(q, it, it.ids - gone) }
    }

    /** Every wait, first held first: what each pass visits. */
    suspend fun waits(): List<Wait> = locked { load().toList() }

    /** Drops [peer]'s [kind] wait, or every wait of [peer]'s when [kind] is null: its run ended, or it is gone. */
    suspend fun drop(
        peer: String,
        kind: WaitKind? = null,
    ) = locked {
        val q = load()
        if (kind == null) {
            q.removeAll { it.peer == peer }
            store.removeWaitsOf(peer)
        } else {
            q.firstOrNull { it.peer == peer && it.kind == kind }?.let {
                q.remove(it)
                store.removeWait(it.seq)
            }
        }
    }

    /** Forgets the queue read from the store, as a restart does: the next use reads it back (the tests' seam). */
    suspend fun reload() =
        locked {
            queue.clear()
            loaded = false
        }

    /** How many copies count at [now], admitted ones included (the tests' read). */
    suspend fun liveCount(now: Long): Int = locked { liveNow(now).size }

    private suspend fun load(): MutableList<Wait> {
        if (!loaded) {
            // Read back at a restart, each wait keeps only ids still present and unacked: a delete whose drain the last
            // process never ran ([forgetIds]) leaves none behind. A wait with none left goes.
            val owed = HashMap<String, Set<String>>()
            for (wait in store.waits()) {
                val keep = wait.ids.filter { it in owed.getOrPut(wait.peer) { store.owedTo(wait.peer) } }
                when {
                    keep.isEmpty() -> store.removeWait(wait.seq)
                    keep.size < wait.ids.size -> queue += wait.copy(ids = keep).also { store.updateWait(it.seq, keep) }
                    else -> queue += wait
                }
            }
            loaded = true
        }
        return queue
    }

    private suspend fun liveNow(now: Long): Set<String> {
        reserved.values.removeIf { now - it >= RESERVE_MS || it - now >= RESERVE_MS }
        return store.live(now) + reserved.keys
    }

    private suspend fun settle(
        q: MutableList<Wait>,
        wait: Wait,
        left: List<String>,
    ) {
        if (left.isEmpty()) {
            q.remove(wait)
            store.removeWait(wait.seq)
        } else {
            q[q.indexOf(wait)] = wait.copy(ids = left)
            store.updateWait(wait.seq, left)
        }
    }

    private suspend fun hold(
        q: MutableList<Wait>,
        own: Wait?,
        peer: String,
        kind: WaitKind,
        ids: List<String>,
        now: Long,
    ) {
        if (own == null) {
            q += Wait(store.addWait(peer, kind, ids, now), peer, kind, ids, now)
        } else if (own.ids != ids) {
            q[q.indexOf(own)] = own.copy(ids = ids)
            store.updateWait(own.seq, ids)
        }
    }

    companion object {
        /** Half a carrier's per-sender quota ([ForwardRepository.DEFAULT_MAX_PER_SENDER]): the most live re-sent copies. */
        const val LIMIT = ForwardRepository.DEFAULT_MAX_PER_SENDER / 2

        /** How long an admitted batch counts before its copies are recorded: one pass. */
        const val RESERVE_MS = 60_000L

        /** A copy's tag: SHA-256 of our own node id followed by the DM's id, hex. Unkeyed. */
        fun tag(
            me: String,
            id: String,
        ): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest((me + id).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
