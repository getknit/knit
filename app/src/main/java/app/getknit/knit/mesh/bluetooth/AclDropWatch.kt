package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.mesh.power.ElapsedWait
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * Tells a connection the stack dropped without a word from one that is still to come, for one address dialed through
 * [BoardGatt] (ADR 2026-12.9f2t, the 2026-12-15 amendment). With the 8-entry GATT table full, the stack takes the ACL,
 * finds no entry for it and lets it go: the client gets no callback and its background registration is dead. What is left
 * is the ACL edges, and they do not come as a pair: for three of five refusals on the Pixel 9 (Android 17) only the
 * disconnect was broadcast.
 *
 * So any edge since the dial began, with no connect within [GRACE_MS] of it, is a drop ([awaitDrop]). A direct dial is
 * told (status 133, about 27 ms before the edge), so its refusal is held [TRAIL_MS] for that edge ([trailingEdge]).
 * An edge can also belong to the client before: a background registration is made 0 ms after a link ends, whose disconnect
 * was seen 535 ms late, and one closed by us 5.14 s late, just past a failed setup's 5 s backoff. One disconnect is
 * therefore swallowed within [OWED_MS] of the end of a client that had an ACL (an edge up, or a connect), unless its
 * disconnect had already come. A client that never had one owes none, and settles nobody else's: the direct dial after
 * arming runs out in silence, and the puck may be pressed, and dropped, in the very next second.
 *
 * Android-free and thread-safe: [edge] is called on the main thread, the rest from a dial or the binder thread. [clock] is
 * `elapsedRealtime`, and [awake] `uptimeMillis`, for the owed disconnect alone: Android holds a broadcast to an app in the
 * background for a moment of awake time, so on a phone that suspends as the puck's link drops it comes at the next wake.
 */
internal class AclDropWatch(
    private val clock: () -> Long,
    private val awake: () -> Long,
) {
    /** What [edge] made of a broadcast. */
    enum class Edge {
        /** It counts against the dial in progress. */
        EVIDENCE,

        /** It belongs to the client before. */
        SWALLOWED,

        /** No dial is waiting: between dials, or a link that is up. */
        IDLE,
    }

    private val elapsedWait = ElapsedWait(clock)
    private val lock = Any()
    private val evidenceAt = MutableStateFlow<Long?>(null)
    private var dial = 0L
    private var waiting = false
    private var open = false
    private var hadAcl = false
    private var lastDown = false
    private var owedUntil: Long? = null // on [awake]

    /** A dial is about to reach the stack; its token names it to [connected] and [ended]. */
    fun dialStarted(): Long =
        synchronized(lock) {
            waiting = true
            open = true
            hadAcl = false
            lastDown = false
            evidenceAt.value = null
            ++dial
        }

    /** The client of [token] connected. */
    fun connected(token: Long) {
        synchronized(lock) {
            if (token != dial || !open) return
            waiting = false
            hadAcl = true
            lastDown = false
            evidenceAt.value = null
        }
    }

    /** The client of [token] is being closed. Idempotent, and nothing to a dial made since. */
    fun ended(token: Long) {
        synchronized(lock) {
            if (token != dial || !open) return
            open = false
            waiting = false
            if (hadAcl && !lastDown) owedUntil = awake() + OWED_MS
        }
    }

    /** An LE ACL to the address came [up], or went down. */
    fun edge(up: Boolean): Edge =
        synchronized(lock) {
            val owed = owedUntil?.let { awake() <= it } == true
            owedUntil = null // an ACL that comes up leaves nothing of the old one to come down
            if (!up && owed) return Edge.SWALLOWED
            if (up && open) hadAcl = true
            lastDown = !up
            if (!waiting) return Edge.IDLE
            if (evidenceAt.value == null) evidenceAt.value = clock()
            Edge.EVIDENCE
        }

    /** Returns once the dial has had an edge and no connect for [GRACE_MS]; the caller races it against the connect. */
    suspend fun awaitDrop() {
        val at = evidenceAt.filterNotNull().first()
        elapsedWait.sleep(at + GRACE_MS - clock())
    }

    /** Whether the dial the stack just refused has had an edge, or has one within [TRAIL_MS]. */
    suspend fun trailingEdge(): Boolean = elapsedWait.runWithin(TRAIL_MS) { evidenceAt.filterNotNull().first() } != null

    companion object {
        /** How long an edge waits for its connect. */
        const val GRACE_MS = 2_000L

        /** How long, awake, a closed client's own disconnect may trail it: twice the latest seen (5.14 s, P9). */
        const val OWED_MS = 10_000L

        /** How long a refused dial waits for the edge that says the table was full. */
        const val TRAIL_MS = 1_000L
    }
}
