package app.getknit.knit.mesh.spool

import java.util.concurrent.ConcurrentHashMap

/**
 * Each scope's stamp demand at one relay, per relay worker, across its connections, on the pacer's monotonic clock.
 *
 * A `pow` on a push or an `aput` that went out with no mark live marks the scope for [windowMs]: every push and `aput` into it
 * then carries a stamp or waits ([live]), and a `pow` on one that went out while the mark was live is a repeat. Only a digest
 * that comes once the mark is over [windowMs] old ends it; a park, its end or a reconnect leaves it. A shed ([onDigest]: an
 * empty digest for a scope this relay digested before, on this connection or an earlier one) marks nothing. Each request is judged by
 * the mark it went out under ([marked]), never by the one live when its answer lands: a shed that lands while an unstamped
 * push is on its way makes that push's `pow` a first demand, not a repeat.
 */
internal class StampDemands(
    private val clock: () -> Long,
    private val windowMs: Long = WINDOW_MS,
) {
    // Scope hex → when its mark was set.
    private val markedAt = ConcurrentHashMap<String, Long>()

    // The scopes this relay has digested, on any connection: an empty digest for one of them reads as a shed.
    private val anchored: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whether [scopeHex]'s mark is live: a push or an `aput` into it carries a stamp, or waits for one. */
    fun live(scopeHex: String): Boolean = markedAt[scopeHex]?.let { clock() - it < windowMs } == true

    /** The mark a request into [scopeHex] goes out under: read just before it is sent, and handed to [of] with its answer. */
    fun marked(scopeHex: String): Boolean = live(scopeHex)

    /**
     * What [reply] says of a stamp, for a request into [scopeHex] that went out [underMark] and [stamped]. A `pow` on one sent
     * with no mark live is a first demand (or a stale stamp, when one went), and marks the scope unless a mark is live by now;
     * on one sent while the mark was live, a repeat.
     */
    fun of(
        scopeHex: String,
        reply: SpoolReply,
        underMark: Boolean,
        stamped: Boolean,
    ): StampDemand {
        if (reply !is SpoolReply.Failed || reply.code != SpoolErrCode.POW) return StampDemand.NONE
        if (underMark) return StampDemand.REPEAT
        if (!live(scopeHex)) markedAt[scopeHex] = clock()
        return if (stamped) StampDemand.STALE else StampDemand.FIRST
    }

    /**
     * A digest of [count] blobs for [scopeHex], the [first] on its connection. An empty one that isn't the connection's first,
     * or for a scope this relay digested before, is a shed: it marks nothing (a scope expiry empties is one too), and only says
     * a stamp already held may ride the next push. Any digest ends the mark once it is over [windowMs] old.
     */
    fun onDigest(
        scopeHex: String,
        count: Int,
        first: Boolean,
    ): Digested {
        val shed = count == 0 && (!first || scopeHex in anchored)
        anchored += scopeHex
        val marked = live(scopeHex)
        if (!marked) markedAt.remove(scopeHex)
        return Digested(shed, marked)
    }

    /** Keeps only [kept]'s marks and anchors: a scope gone from the table. */
    fun retain(kept: Set<String>) {
        markedAt.keys.retainAll(kept)
        anchored.retainAll(kept)
    }

    /** What a digest said: whether it read as a [shed], and whether the scope's mark is still live ([marked]). */
    data class Digested(
        val shed: Boolean,
        val marked: Boolean,
    )

    companion object {
        /** How long a demand, or a shed, marks a scope. */
        const val WINDOW_MS = 60 * 60_000L
    }
}
