package app.getknit.knit.mesh

import app.getknit.knit.data.ratchet.HeldReceiptEntity
import app.getknit.knit.data.ratchet.HeldReceiptStore
import kotlinx.coroutines.CancellationException

/**
 * Every DM ✓✓ this phone holds toward the DM's author, one store for both kinds (the session-set contract §8, revisions
 * 169, 173, 174 and 177):
 *
 * - **a first delivery's** ([Held.firstDelivery]): its seal didn't go toward a set peer because consent withheld the
 *   flagged start its frame would carry, or this phone wasn't ready. It goes when the author enters the keep set, sealed as
 *   a delivery tick that may carry the init, never as the cleartext receipt;
 * - **an answer**: declined (no session the author holds yet, ADR 2026-10.x9fa), contested, or unsealable toward a set
 *   peer (a peer that seals drops a cleartext answer). It goes once a session takes it, and never starts one.
 *
 * Either may be [Held.onFault]: held only because the check between the clear receipt and a sealed one couldn't read the
 * set store. Once it can, that id goes by whichever path the author reads as, and never an id held for consent (round 6).
 * The mark is the id's own, so it lives and dies with the id: a restart keeps it, and no bound drops the mark while the id
 * stays.
 *
 * Bounded, since a fork can mint identities (revision 177, both ports' security reviews): [maxPerAuthor] ids per author,
 * the oldest dropped; [maxOutsideAuthors] authors outside the keep set, the one held longest going whole; [maxTotal] in
 * all, the author holding the most losing its oldest, outside authors before any kept one. While the keep set can't be
 * read the total still holds over every author ([HeldReceiptBounds]).
 *
 * Kept in memory, which every path reads and writes under this object's monitor, and written through to [store] per
 * author: [persist] writes each author changed since, its rows read inside the write, so the last write to land carries
 * the newest state whatever order two writes started in. Until [load] has read the store, nothing is written, so a store
 * that failed to load is never overwritten with less. A detached id held again takes a new stamp.
 */
internal class HeldReceipts(
    private val store: HeldReceiptStore?,
    private val clock: () -> Long,
    private val maxPerAuthor: Int = MAX_PER_AUTHOR,
    private val maxOutsideAuthors: Int = MAX_OUTSIDE_AUTHORS,
    private val maxTotal: Int = MAX_TOTAL,
) {
    /** One held ✓✓: [author]'s DM [id], and its marks. */
    data class Held(
        val author: String,
        val id: String,
        val firstDelivery: Boolean,
        val onFault: Boolean,
        val heldAt: Long,
    )

    // Author → id → its hold.
    private val byAuthor = HashMap<String, LinkedHashMap<String, Held>>()
    private var total = 0

    // A fault noted before its ids are held again ([markOnFault]): the hold that follows takes the mark. Oldest out.
    private val faultPending = LinkedHashSet<Pair<String, String>>()

    // Authors changed since their last write.
    private val dirty = LinkedHashSet<String>()

    @Volatile
    private var loaded = store == null

    // The authors the last trim read as kept. Every other author counts as outside until a trim reads it, so the outside
    // count can only be overstated: an author held during the trim's read, one that left the keep set since ([noLongerKept],
    // or [forgetKept] at every roster the manager's watch sees, with no diff, since it can miss a member that came and went
    // between two) and every one while the keep set can't be read count as outside, so no more than the budget of outside
    // authors stands without a trim, and a full store still doesn't read the keep set at every hold.
    private val keptAtTrim = HashSet<String>()

    // Bumped by every [noLongerKept] and [forgetKept]: a trim whose read began before a bump promotes no one.
    private var keepSetMoves = 0L

    // The last trim promoted no one (the keep set unreadable, or moved during the read): the 60 s pass trims once more.
    private var keepSetUnread = false

    /**
     * Holds [ids] for [author] as [firstDelivery] ✓✓ (or answers), keeping an id already held's stamp and marks. True when
     * a bound past the per-author one may be exceeded, so the caller should read the keep set and [trim].
     */
    @Synchronized
    fun hold(
        author: String,
        ids: Collection<String>,
        firstDelivery: Boolean,
    ): Boolean {
        if (ids.isEmpty()) return overBound()
        val now = clock()
        val held = byAuthor.getOrPut(author) { LinkedHashMap() }
        for (id in ids) {
            val was = held[id]
            val fault = faultPending.remove(author to id) || was?.onFault == true
            put(held, Held(author, id, firstDelivery || was?.firstDelivery == true, fault, was?.heldAt ?: now))
        }
        capAuthor(author, held)
        dirty += author
        return overBound()
    }

    /** Holds [entries] again, as they were detached ([take]): their stamps and marks kept, merged with any hold since. */
    @Synchronized
    fun restore(entries: Collection<Held>): Boolean {
        for (entry in entries) {
            val held = byAuthor.getOrPut(entry.author) { LinkedHashMap() }
            val was = held[entry.id]
            put(
                held,
                entry.copy(
                    firstDelivery = entry.firstDelivery || was?.firstDelivery == true,
                    onFault = entry.onFault || was?.onFault == true,
                    heldAt = minOf(entry.heldAt, was?.heldAt ?: entry.heldAt),
                ),
            )
            capAuthor(entry.author, held)
            dirty += entry.author
        }
        return overBound()
    }

    /** Detaches and returns [author]'s holds of one kind ([firstDelivery] or answers), oldest first; none: empty. */
    @Synchronized
    fun take(
        author: String,
        firstDelivery: Boolean,
    ): List<Held> {
        val held = byAuthor[author] ?: return emptyList()
        val taken = held.values.filter { it.firstDelivery == firstDelivery }.sortedWith(ORDER)
        taken.forEach { held.remove(it.id) }
        total -= taken.size
        if (held.isEmpty()) byAuthor.remove(author)
        if (taken.isNotEmpty()) dirty += author
        return taken
    }

    /** Detaches and returns those of [ids] [author] holds of one kind, leaving the rest held. */
    @Synchronized
    fun takeIds(
        author: String,
        ids: Collection<String>,
        firstDelivery: Boolean,
    ): List<Held> {
        val held = byAuthor[author] ?: return emptyList()
        val taken = ids.mapNotNull { held[it] }.filter { it.firstDelivery == firstDelivery }.distinct()
        taken.forEach { held.remove(it.id) }
        total -= taken.size
        if (held.isEmpty()) byAuthor.remove(author)
        if (taken.isNotEmpty()) dirty += author
        return taken
    }

    /** Drops [ids] from [author]'s holds: a ✓✓ covering them was sealed, or their DMs went. */
    @Synchronized
    fun release(
        author: String,
        ids: Collection<String>,
    ) {
        val held = byAuthor[author] ?: return
        var dropped = 0
        ids.forEach { if (held.remove(it) != null) dropped++ }
        total -= dropped
        if (held.isEmpty()) byAuthor.remove(author)
        if (dropped > 0) dirty += author
    }

    /** Drops everything held for [authors]: their request threads went, or their DMs all did. */
    @Synchronized
    fun drop(authors: Collection<String>) {
        for (author in authors) {
            val held = byAuthor.remove(author) ?: continue
            total -= held.size
            dirty += author
        }
    }

    /** Marks [ids] of [author] as held on a failed set read: those held now, and those the next hold takes. */
    @Synchronized
    fun markOnFault(
        author: String,
        ids: Collection<String>,
    ) {
        val held = byAuthor[author]
        for (id in ids) {
            val was = held?.get(id)
            if (was != null) {
                held[id] = was.copy(onFault = true)
                dirty += author
            } else {
                faultPending += author to id
                if (faultPending.size > FAULT_PENDING_MAX) faultPending.remove(faultPending.first())
            }
        }
    }

    /** The authors with an id held on a fault, oldest-held first. */
    @Synchronized
    fun faultAuthors(): List<String> = authorsWhere { it.onFault }

    /** Clears [author]'s fault marks; the ids that had one. */
    @Synchronized
    fun clearFault(author: String): List<String> {
        val held = byAuthor[author] ?: return emptyList()
        val marked = held.values.filter { it.onFault }
        marked.forEach { held[it.id] = it.copy(onFault = false) }
        if (marked.isNotEmpty()) dirty += author
        return marked.map { it.id }
    }

    /**
     * The release of [author]'s fault marks toward the classical path, in one step: detaches the marked first deliveries,
     * each still marked, and clears the mark on the rest. No state between leaves a first delivery held unmarked.
     */
    @Synchronized
    fun takeFaultFirstDeliveries(author: String): List<Held> {
        val held = byAuthor[author] ?: return emptyList()
        val marked = held.values.filter { it.onFault }
        if (marked.isEmpty()) return emptyList()
        val taken = marked.filter { it.firstDelivery }.sortedWith(ORDER)
        taken.forEach { held.remove(it.id) }
        total -= taken.size
        marked.filterNot { it.firstDelivery }.forEach { held[it.id] = it.copy(onFault = false) }
        if (held.isEmpty()) byAuthor.remove(author)
        dirty += author
        return taken
    }

    /** Whether [author] holds an id of one kind. */
    @Synchronized
    fun holds(
        author: String,
        firstDelivery: Boolean,
    ): Boolean = byAuthor[author]?.values?.any { it.firstDelivery == firstDelivery } == true

    /** [author]'s ids of one kind. */
    @Synchronized
    fun ids(
        author: String,
        firstDelivery: Boolean,
    ): Set<String> =
        byAuthor[author]
            ?.values
            ?.filter { it.firstDelivery == firstDelivery }
            ?.mapTo(LinkedHashSet()) { it.id }
            .orEmpty()

    /** The authors holding an id of one kind, oldest-held first; [firstDelivery] null: of either kind. */
    @Synchronized
    fun authors(firstDelivery: Boolean? = null): List<String> = authorsWhere { firstDelivery == null || it.firstDelivery == firstDelivery }

    /** How many ids are held in all. */
    @Synchronized
    fun size(): Int = total

    /**
     * Whether a bound past the per-author one may be exceeded: more authors outside the keep set than its budget, counting
     * every author the last trim didn't read as kept, or more ids than the total.
     */
    @Synchronized
    fun overBound(): Boolean = byAuthor.keys.count { it !in keptAtTrim } > maxOutsideAuthors || total > maxTotal

    /** [authors] left the keep set: they count as outside from now on, and a trim may be due. */
    @Synchronized
    fun noLongerKept(authors: Collection<String>) {
        keptAtTrim.removeAll(authors.toSet())
        keepSetMoves++
    }

    /**
     * The keep set may have lost authors this store can't name (a group left or deleted, a member's departure, a group no
     * longer accepted): every author counts as outside until the next trim reads the keep set once.
     */
    @Synchronized
    fun forgetKept() {
        keptAtTrim.clear()
        keepSetMoves++
    }

    /** Where the keep set stands before a trim's read ([trim]'s `moves`). */
    @Synchronized
    fun keepSetMark(): Long = keepSetMoves

    /** Whether the last trim promoted no one, so the 60 s pass should trim once more ([trim]). */
    @Synchronized
    fun keepSetUnread(): Boolean = keepSetUnread

    /**
     * Applies the outside-author budget and the total ([HeldReceiptBounds.evicted]). [read] names the authors the caller
     * read the keep set for, [outside] those of them outside it, null when the keep set couldn't be read (the total alone
     * applies), and [moves] is [keepSetMark] from before the read. The evicted holds.
     *
     * Only an author in [read] and not in [outside] counts as kept from now on: one first held during the read was never
     * checked (the security review of round 6). A trim that couldn't read the keep set, or whose read a [noLongerKept] or
     * [forgetKept] overtook, promotes no one and keeps the authors kept before that are still held (the crypto review):
     * counting every held author as kept would let up to the whole store stand as kept once reads succeed again.
     */
    @Synchronized
    fun trim(
        read: Collection<String>,
        outside: Set<String>?,
        moves: Long,
    ): List<Held> {
        val evicted =
            HeldReceiptBounds.evicted(byAuthor.values.flatMap { it.values }, outside.orEmpty(), maxOutsideAuthors, maxTotal)
        for (gone in evicted) {
            val held = byAuthor[gone.author] ?: continue
            if (held.remove(gone.id) != null) total--
            if (held.isEmpty()) byAuthor.remove(gone.author)
            dirty += gone.author
        }
        keepSetUnread = outside == null || moves != keepSetMoves
        if (keepSetUnread) {
            keptAtTrim.retainAll(byAuthor.keys)
        } else {
            keptAtTrim.clear()
            read.filterTo(keptAtTrim) { it !in outside.orEmpty() && it in byAuthor }
        }
        return evicted
    }

    /**
     * Reads the store into memory once, merging what was held before it ran. False when the read failed: nothing is written
     * until a later call succeeds.
     */
    suspend fun load(): Boolean {
        if (loaded) return true
        val rows = checkNotNull(store).load()
        synchronized(this) {
            if (loaded) return true
            restore(rows.map { Held(it.peerId, it.messageId, it.firstDelivery, it.onFault, it.heldAt) })
            // Every author in memory now: a hold made before the read is written beside the rows it merged with.
            dirty += byAuthor.keys
            loaded = true
        }
        return true
    }

    /**
     * Writes each author changed since its last write. One that fails stays owed to the next call. Returns what failed, for
     * the caller to log (this class has no log); a store not loaded yet is read first, and while it can't be, nothing is
     * written.
     */
    suspend fun persist(): List<Throwable> {
        val store = store ?: return emptyList()
        if (!loaded) runCatching { load() }.exceptionOrNull()?.let { if (it is CancellationException) throw it else return listOf(it) }
        val authors = synchronized(this) { dirty.toList().also { dirty.clear() } }
        val failed = ArrayList<Throwable>()
        for (author in authors) {
            val written = runCatching { store.replace(author) { rowsOf(author) } }
            val cause = written.exceptionOrNull() ?: continue
            // Any store failure leaves the author owed; a cancellation too, and it goes on.
            synchronized(this) { dirty += author }
            if (cause is CancellationException) throw cause
            failed += cause
        }
        return failed
    }

    @Synchronized
    private fun rowsOf(author: String): List<HeldReceiptEntity> =
        byAuthor[author]?.values?.map { HeldReceiptEntity(it.author, it.id, it.firstDelivery, it.onFault, it.heldAt) }.orEmpty()

    private fun put(
        held: LinkedHashMap<String, Held>,
        entry: Held,
    ) {
        if (held.put(entry.id, entry) == null) total++
    }

    // The per-author bound: the oldest go.
    private fun capAuthor(
        author: String,
        held: LinkedHashMap<String, Held>,
    ) {
        if (held.size <= maxPerAuthor) return
        val oldest = held.values.sortedWith(ORDER).take(held.size - maxPerAuthor)
        oldest.forEach { held.remove(it.id) }
        total -= oldest.size
        dirty += author
    }

    private fun authorsWhere(test: (Held) -> Boolean): List<String> =
        byAuthor.values
            .mapNotNull { held -> held.values.filter(test).minWithOrNull(ORDER) }
            .sortedWith(ORDER)
            .map { it.author }

    companion object {
        /** Ids held per author (revision 177): the newest stay. */
        const val MAX_PER_AUTHOR = 64

        /**
         * Authors outside the keep set held for at most (revision 177): Message Requests' live-thread cap (100,
         * `MessageRepository`) and a margin. A fresh identity rarely reaches a hold; the bound is the backstop.
         */
        const val MAX_OUTSIDE_AUTHORS = 128

        /** Ids held in all (revision 177). */
        const val MAX_TOTAL = 4_096

        // Fault marks noted ahead of their holds; each is taken by the hold right after it, so a few suffice.
        private const val FAULT_PENDING_MAX = 256

        /** Oldest first: by stamp, then by the id's text, then the author's, as the store reads its rows back. */
        val ORDER: Comparator<Held> = compareBy<Held>({ it.heldAt }, { it.id }, { it.author })
    }
}

/**
 * Revision 177's bounds past the per-author one, a pure rule both ports apply alike (iOS's
 * `SessionSetRetention.evictedHeldAcks`): past [maxOutsideAuthors] authors outside the keep set, the one whose oldest id
 * was held longest goes whole, again until within it; then, past [maxTotal] ids in all, the author holding the most loses
 * its oldest, ties going to the one whose newest is newest, an author outside the keep set before any in it, so a kept
 * peer never loses an id to an outside one. [outside] empty (the keep set couldn't be read): the total takes from every
 * author alike.
 */
internal object HeldReceiptBounds {
    fun evicted(
        held: List<HeldReceipts.Held>,
        outside: Set<String>,
        maxOutsideAuthors: Int = HeldReceipts.MAX_OUTSIDE_AUTHORS,
        maxTotal: Int = HeldReceipts.MAX_TOTAL,
    ): List<HeldReceipts.Held> {
        val byAuthor = HashMap<String, ArrayDeque<HeldReceipts.Held>>()
        held.sortedWith(HeldReceipts.ORDER).forEach { byAuthor.getOrPut(it.author) { ArrayDeque() }.addLast(it) }
        val evicted = ArrayList<HeldReceipts.Held>()
        val outsiders =
            byAuthor
                .filterKeys { it in outside }
                .values
                .map { it.first() }
                .sortedWith(HeldReceipts.ORDER)
        for (oldest in outsiders.dropLast(maxOutsideAuthors)) {
            byAuthor.remove(oldest.author)?.let { evicted += it }
        }
        var total = byAuthor.values.sumOf { it.size }
        while (total > maxTotal) {
            val outsideHolders = byAuthor.filterKeys { it in outside }
            val holders = outsideHolders.ifEmpty { byAuthor }
            val victim = holders.entries.maxWithOrNull(LARGER_LAST) ?: break
            evicted += victim.value.removeFirst()
            if (victim.value.isEmpty()) byAuthor.remove(victim.key)
            total--
        }
        return evicted
    }

    // By count, then by the newest id's place: the largest holder last.
    private val LARGER_LAST =
        Comparator<Map.Entry<String, ArrayDeque<HeldReceipts.Held>>> { a, b ->
            if (a.value.size !=
                b.value.size
            ) {
                a.value.size.compareTo(b.value.size)
            } else {
                HeldReceipts.ORDER.compare(a.value.last(), b.value.last())
            }
        }
}
