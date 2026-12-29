package app.getknit.knit.mesh.spool

/**
 * The peer-written blobs this device uploaded (ADR 2026-11.b9q8), in memory over [ledger]: scope id hex → blob id hex →
 * expiry. A blob we pull back is never the peer's presence. Shared by every worker, since an id we pushed to one spool says
 * nothing about the peer when another serves it. Guarded by itself.
 *
 * An entry is noted and written at the send itself, inside the send's guard ([SpoolConnection.push]), before the push goes
 * out; a push withheld there takes it back exactly ([Pending.undo]), and the bound is applied after the send
 * ([Pending.settle]).
 */
internal class OwnUploads(
    private val ledger: SpoolUploadLedger,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
) {
    private val uploaded = HashMap<String, LinkedHashMap<String, Long>>()

    // The scope ids of the last table this process derived, for [prune]: only a scope that leaves one is forgotten.
    @Volatile
    private var lastTable: Set<String> = emptySet()

    // Whether [uploaded] has been read from [ledger] this process; the first `reconcile` loads it, under its lock.
    @Volatile
    private var loaded = false

    /**
     * Reads [ledger] once per process, from the first `reconcile`, before any worker exists to accept a blob. A store that
     * fails reads as empty.
     */
    suspend fun load() {
        if (loaded) return
        val _ = runCatching { ledger.expire(clock()) }
        val stored =
            runCatching { ledger.load(clock()) }.getOrElse { e ->
                log("uploads ledger unreadable: ${e.javaClass.simpleName}")
                emptyMap()
            }
        synchronized(uploaded) {
            stored.forEach { (scopeHex, ids) -> uploaded.getOrPut(scopeHex) { LinkedHashMap() }.putAll(ids) }
        }
        loaded = true
    }

    /** Whether this device uploaded [blobIdHex] into [scopeHex] itself. */
    fun byUs(
        scopeHex: String,
        blobIdHex: String,
    ): Boolean = synchronized(uploaded) { uploaded[scopeHex]?.containsKey(blobIdHex) == true }

    /**
     * One push's record (ADR 2026-11.b9q8: written before the push goes out, so a process killed between the send and its
     * answer still holds it). [take] notes [blobIdHex] and writes its ledger row, untrimmed, from inside the send's guard
     * when [record] says the frame is the peer's own; [undo] takes exactly that back when the guard then withholds the push;
     * [settle] trims to the bound after the send, or forgets the entry on a definite refusal.
     */
    fun pending(
        scopeHex: String,
        blobIdHex: String,
        expiresAt: Long,
        record: Boolean,
    ): Pending = Pending(scopeHex, blobIdHex, expiresAt, record)

    inner class Pending(
        private val scopeHex: String,
        private val blobIdHex: String,
        private val expiresAt: Long,
        private val record: Boolean,
    ) {
        // Whether [take] added the entry (it wasn't there): what [undo] removes and [settle] trims for.
        private var fresh = false

        /** Notes the upload and writes its row, untrimmed, so nothing older is evicted yet. */
        suspend fun take() {
            if (!record) return
            fresh =
                synchronized(uploaded) {
                    uploaded.getOrPut(scopeHex) { LinkedHashMap() }.put(blobIdHex, expiresAt) == null
                }
            if (fresh) {
                runCatching { ledger.record(scopeHex, blobIdHex, expiresAt, UNTRIMMED) }
                    .onFailure { log("uploads ledger write failed: ${it.javaClass.simpleName}") }
            }
        }

        /** The push was withheld after [take]: removes exactly what it added, which trimmed nothing. */
        suspend fun undo() {
            if (!fresh) return
            fresh = false
            forget(scopeHex, blobIdHex)
        }

        /** After the send: the scope's entries trimmed to the bound; a definite refusal takes this one back. */
        suspend fun settle(reply: SpoolReply) {
            if (!fresh) return
            synchronized(uploaded) {
                val ids = uploaded[scopeHex] ?: return@synchronized
                while (ids.size > BOUND) ids.remove(ids.keys.first())
            }
            val _ = runCatching { ledger.record(scopeHex, blobIdHex, expiresAt, BOUND) }
            if (reply is SpoolReply.Failed) forget(scopeHex, blobIdHex)
        }
    }

    private suspend fun forget(
        scopeHex: String,
        blobIdHex: String,
    ) {
        synchronized(uploaded) { uploaded[scopeHex]?.remove(blobIdHex) }
        val _ = runCatching { ledger.forget(scopeHex, blobIdHex) }
    }

    /** Drops every expired entry, in memory and on disk. */
    suspend fun expire() {
        val now = clock()
        synchronized(uploaded) { uploaded.values.forEach { ids -> ids.values.removeAll { it <= now } } }
        val _ = runCatching { ledger.expire(now) }
    }

    /** Drops the entries of every scope that was in the last table this process derived and is not in [live]. */
    suspend fun prune(live: Set<String>) {
        val left = lastTable - live
        lastTable = live
        if (left.isEmpty()) return
        synchronized(uploaded) { uploaded.keys.removeAll(left) }
        val _ = runCatching { ledger.forgetScopes(left) }
    }

    /** How many entries [scopeHex] holds, for the debug bridge. */
    fun count(scopeHex: String): Int = synchronized(uploaded) { uploaded[scopeHex]?.size ?: 0 }

    private companion object {
        // The per-scope bound: a full DM scope (`maxFrames` = 400) with room to spare.
        const val BOUND = 512

        // The bound [Pending.take]'s write passes: none, so a withheld push's [Pending.undo] is exact.
        const val UNTRIMMED = Int.MAX_VALUE
    }
}
