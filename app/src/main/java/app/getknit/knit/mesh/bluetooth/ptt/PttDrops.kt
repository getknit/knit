package app.getknit.knit.mesh.bluetooth.ptt

/**
 * The connections the stack dropped in a row ([PttDialEnd.DroppedByStack]): the run ends with a link, a freed slot, a
 * stack restart, or [PttLinkPolicy.DROP_RUN_GAP_MS] with no drop. It paces the registrations alone: the mesh is asked for a
 * slot at every drop, since presses come minutes apart.
 */
internal class PttDropRun {
    private var count = 0
    private var lastAt = 0L

    /** Notes a drop at [now] and returns how many its run holds. */
    fun onDrop(now: Long): Int {
        if (now - lastAt >= PttLinkPolicy.DROP_RUN_GAP_MS) count = 0
        lastAt = now
        return ++count
    }

    fun reset() {
        count = 0
    }
}

/**
 * Whether an ACL edge may take the wake lock that carries a drop through suspend: once per run of edges. Every wait between
 * an edge and the next registration is seconds long, as is the mesh's answer, and a phone with its screen off would otherwise
 * sleep through them and meet the next press with the table still full. Thread-safe: edges come on the main thread.
 */
internal class PttWakeOnce {
    private var spent = false
    private var lastAt = 0L

    /** Whether the edge at [now] takes the lock. */
    @Synchronized
    fun take(now: Long): Boolean {
        if (now - lastAt >= PttLinkPolicy.DROP_RUN_GAP_MS) spent = false
        lastAt = now
        return !spent.also { spent = true }
    }

    /** The run is over: the next edge may take it again. */
    @Synchronized
    fun over() {
        spent = false
    }
}
