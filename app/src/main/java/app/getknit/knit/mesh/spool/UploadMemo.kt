package app.getknit.knit.mesh.spool

/**
 * What this phone sent one relay, by id: a frame's blob id, or an attachment's id, kept as two `Long`s. One per relay
 * worker, across its connections. Each id may be sent at most twice in [windowMs]: a second time only once its scope reads
 * as shed ([forget]); one already sent twice in the window is not forgotten again, which also makes an honest relay that
 * sheds twice in an hour wait out the rest of it. Holds at most [cap] ids. Past the cap it evicts, in this order, the entry
 * sent longest ago whose window has passed; then one whose frame has left the push set ([markLeft], [markScopesLeft]);
 * then the oldest entry of the share holding the most. An evicted id is no longer free to re-push against the copy count
 * ([wasEvicted]). A re-send moves an id to the newest end. Pure, over the pacer's monotonic clock.
 */
internal class UploadMemo(
    private val clock: () -> Long,
    private val cap: Int = CAP,
    private val windowMs: Long = WINDOW_MS,
) {
    private data class Key(
        val high: Long,
        val low: Long,
    )

    private class Entry(
        val scopeHex: String,
        val share: String,
        var sentAt: Long,
        var forgotten: Boolean = false,
        var again: Boolean = false,
        var left: Boolean = false,
    )

    // In send order, the one sent longest ago first: a re-send moves an id to the end.
    private val entries = LinkedHashMap<Key, Entry>()

    // Ids evicted at the cap, so their next send is no longer free against the copy count.
    private val evicted = LinkedHashSet<Key>()

    /** [idHex] was sent into [scopeHex], whose share is [share], now. One already sent inside the window is sent again. */
    @Synchronized
    fun sent(
        idHex: String,
        scopeHex: String,
        share: String = scopeHex,
    ) {
        val now = clock()
        val key = keyOf(idHex)
        val entry = entries.remove(key)
        entries[key] =
            if (entry != null && now - entry.sentAt < windowMs) {
                entry.also {
                    it.again = true
                    it.sentAt = now
                    it.forgotten = false
                    it.left = false
                }
            } else {
                Entry(scopeHex, share, now)
            }
        evicted -= key
        while (entries.size > cap) evict(now)
    }

    /** Whether [idHex] was sent inside the window and not forgotten since: not worth sending again yet. */
    @Synchronized
    fun holds(idHex: String): Boolean {
        val entry = entries[keyOf(idHex)] ?: return false
        return !entry.forgotten && clock() - entry.sentAt < windowMs
    }

    /** Whether [idHex] was evicted at the cap since it was last sent: its next send is not free against the copy count. */
    @Synchronized
    fun wasEvicted(idHex: String): Boolean = keyOf(idHex) in evicted

    /**
     * [idHex], just [sent], may go once more at once, unless that was its second time in the window: a stamp demand's answer
     * counts, and the request again with the stamp is the id's other send. A second send in the window is not freed by
     * a demand. This memo lives in memory, so after a restart an id's next send is its first; after a shed the window bites
     * only when the stamp held is refused because the relay's UTC day rolled, or when we never held a stamp for that scope
     * (another member created it). Never after a restart.
     */
    @Synchronized
    fun retry(idHex: String) {
        val entry = entries[keyOf(idHex)] ?: return
        if (!entry.again) entry.forgotten = true
    }

    /** [scopeHex] reads as shed: its ids may go once more, except one already sent twice inside the window. */
    @Synchronized
    fun forget(scopeHex: String) {
        val now = clock()
        entries.values
            .filter { it.scopeHex == scopeHex && !(it.again && now - it.sentAt < windowMs) }
            .forEach { it.forgotten = true }
    }

    /** [scopeHex]'s push set now is [live] (id hex): its other entries have left it, and go first at the cap. */
    @Synchronized
    fun markLeft(
        scopeHex: String,
        live: Set<String>,
    ) {
        val keys = live.mapTo(HashSet(), ::keyOf)
        for ((key, entry) in entries) if (entry.scopeHex == scopeHex) entry.left = key !in keys
    }

    /** The scopes this relay still pushes into are [live]: every entry of another has left the push set. */
    @Synchronized
    fun markScopesLeft(live: Set<String>) {
        for (entry in entries.values) if (entry.scopeHex !in live) entry.left = true
    }

    /** How many ids are remembered, for the tests. */
    @Synchronized
    fun size(): Int = entries.size

    // One eviction, in the order the class names.
    private fun evict(now: Long) {
        val victim =
            entries.entries.firstOrNull { now - it.value.sentAt >= windowMs }
                ?: entries.entries.firstOrNull { it.value.left }
                ?: largestShareOldest()
        entries.remove(victim.key)
        evicted += victim.key
        if (evicted.size > cap) evicted.remove(evicted.first())
    }

    private fun largestShareOldest(): Map.Entry<Key, Entry> {
        val largest =
            entries.values
                .groupingBy { it.share }
                .eachCount()
                .maxBy { it.value }
                .key
        return entries.entries.first { it.value.share == largest }
    }

    companion object {
        /** About four places for each of custody's 1,000 frames and the hold's 1,024, plus two per scope for 512 scopes. */
        const val CAP = 9_216

        /** An hour. */
        const val WINDOW_MS = 60 * 60_000L

        private const val HEX_LONG = 16
        private const val RADIX = 16

        // The first 128 bits of a hex id. A shorter or odd one is keyed on its 32-bit hash and its length, a fallback no real
        // id takes: blob and attachment ids are 64-hex-character hashes.
        private fun keyOf(idHex: String): Key {
            val high = idHex.takeIf { it.length >= 2 * HEX_LONG }?.substring(0, HEX_LONG)?.toULongOrNull(RADIX)
            val low = idHex.takeIf { it.length >= 2 * HEX_LONG }?.substring(HEX_LONG, 2 * HEX_LONG)?.toULongOrNull(RADIX)
            return if (high != null &&
                low != null
            ) {
                Key(high.toLong(), low.toLong())
            } else {
                Key(idHex.hashCode().toLong(), idHex.length.toLong())
            }
        }
    }
}
