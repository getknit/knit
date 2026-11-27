package app.getknit.knit.mesh.lab

import java.util.concurrent.ConcurrentHashMap

/**
 * One calendar for the whole lab: the wall clock plus a jump every node shares, so the nodes always agree
 * with each other — the property `spaced {}` and ADR 2026-09.gdhp rely on ("the wall clock every peer
 * shares") — while a scenario can move the date past a floor the field waits minutes or days for (the
 * router's 10-min seen window, the 15-min seed floor, the 24 h custody TTL, the 48 h intro grace).
 *
 * A jump moves *decisions* — expiry, floors, last-writer-wins, tombstones, presence, the pipes' crossing memo —
 * never *schedulers*: every periodic loop is `delay()`-based and blind to it, so a scenario that jumped pokes the
 * work itself (`LabNode.heal()`, `sweepLocalStorage()`, a re-link or `reoffer()` for the digest exchange, a fresh
 * send). Forward only:
 * `SeenSet`, the LoRa plane's restored state and the profile reflood floor all assume time never runs back.
 *
 * [skew] is the one seam to a *disagreeing* clock, for a scenario that originates a far-future frame: a
 * skew past `Protocol.MAX_FUTURE_SKEW_MS` is exactly what trips the custody refusal and `clampFuture`.
 */
class LabClock {
    // The jump and the [pace] in force, as one snapshot, so a reader never pairs a new offset with an old pace (which
    // would read the calendar back). Written under the class's lock, read without it.
    @Volatile
    private var state = State(offsetMs = 0L, pace = null)
    private val skews = ConcurrentHashMap<String, Long>()

    private class State(
        val offsetMs: Long,
        val pace: Pace?,
    )

    // A pace: the reading it began at and how far it runs at the wall's own rate.
    private class Pace(
        val from: Long,
        val withinMs: Long,
    )

    /** The shared reading. */
    fun now(): Long {
        val s = state
        return paced(System.currentTimeMillis() + s.offsetMs, s.pace)
    }

    // The wall reading [raw] under the pace [p]: the wall's rate for its first withinMs, a tenth of it after.
    private fun paced(
        raw: Long,
        p: Pace?,
    ): Long {
        if (p == null) return raw
        val ran = raw - p.from
        return if (ran <= p.withinMs) raw else p.from + p.withinMs + (ran - p.withinMs) / SLOWDOWN
    }

    /**
     * Keeps the calendar within about [withinMs] of now through a span of wall time a slow runner may stretch: the clock
     * runs at the wall's rate for [withinMs], then at a tenth of it, until [endPace]. Never stops (a stopped clock would
     * hang `spaced {}` and tie stamps) and never runs back. For a scenario whose honest frames must stay inside a
     * window on the calendar — the group walkie's `FRESH_MS` minute — however long the machine takes to carry them.
     */
    @Synchronized
    fun pace(withinMs: Long) {
        require(withinMs >= 0)
        val s = state
        check(s.pace == null) { "a pace is already in force" }
        state = State(s.offsetMs, Pace(System.currentTimeMillis() + s.offsetMs, withinMs))
    }

    /** Ends [pace]: the calendar runs on at the wall's rate from where it stands, never back. */
    @Synchronized
    fun endPace() {
        val s = state
        val raw = System.currentTimeMillis() + s.offsetMs
        state = State(s.offsetMs - (raw - paced(raw, s.pace)), pace = null)
    }

    /** Moves the calendar forward for every node at once. */
    @Synchronized
    fun advance(ms: Long) {
        require(ms >= 0) { "the lab calendar only moves forward" }
        val s = state
        state = State(s.offsetMs + ms, s.pace?.let { Pace(it.from + ms, it.withinMs) })
    }

    private companion object {
        // How much slower than the wall a paced calendar runs past its span.
        const val SLOWDOWN = 10
    }

    /** A node's own reading: [now] plus whatever [skew] gave it (nothing, for every node by default). */
    fun forNode(name: String): () -> Long = { now() + (skews[name] ?: 0L) }

    /**
     * Puts one node's clock [ms] ahead of everyone else's. A skew changed while the node's links are up moves its
     * pipes' crossing memo apart from the far routers' seen windows: re-link it before a jump that relies on the two
     * lapsing together.
     */
    fun skew(
        name: String,
        ms: Long,
    ) {
        skews[name] = ms
    }
}
