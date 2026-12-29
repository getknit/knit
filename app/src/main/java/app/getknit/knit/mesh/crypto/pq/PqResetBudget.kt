package app.getknit.knit.mesh.crypto.pq

/**
 * The shared budget of threshold-one downgrade resets toward peers kept only through a group (the pqxdh contract §8,
 * revision 16): at most [perHour] in any [windowMs], all such peers together, so a group of forks refusing our classical
 * frames can't make us mint a flooded v4 reset each. A direct contact never draws on it. In memory: a restart refills it,
 * which costs at most one more window's worth. In the session set it is drawn when a lock's declaration is minted, never
 * when the lock steps (the session-set contract's revisions 189 and 190): the mint [reserve]s its token inside its unit,
 * under the facade's mutex, once [available] allowed it; the unit's commit makes it a spend ([commit]) and a rollback
 * gives it back ([release]: nothing was sent). [available] counts the reservations, so the budget is exact: two units
 * racing the last token mint once.
 */
class PqResetBudget(
    private val perHour: Int,
    private val windowMs: Long = HOUR_MS,
) {
    private val taken = ArrayDeque<Long>()

    // Tokens reserved by units not yet committed or rolled back.
    private var reserved = 0

    /** Takes one reset at [now] when the window has room; false (nothing taken) once [perHour] went inside it. */
    @Synchronized
    fun take(now: Long): Boolean {
        if (!available(now)) return false
        taken.addLast(now)
        return true
    }

    /**
     * Whether the window has room at [now], reserving nothing: the slots taken inside it and every reservation still
     * pending, a unit's own earlier ones included, are counted. The session set's check inside a seal's unit.
     */
    @Synchronized
    fun available(now: Long): Boolean {
        prune(now)
        return taken.size + reserved < perHour
    }

    /**
     * Reserves one token for a mint [available] allowed, inside the same unit and under the facade's mutex (every
     * reservation is made under it, and a commit or release only keeps or frees room, so the room it saw is still there).
     * The unit then [commit]s it or [release]s it, exactly once.
     */
    @Synchronized
    fun reserve() {
        reserved++
    }

    /**
     * A reservation's unit committed: its token is taken, stamped [at] (the mint's time). Inserted in order: units commit
     * in any order, and [prune] reads only the front, so an out-of-order slot would outlive its window behind a later one.
     */
    @Synchronized
    fun commit(at: Long) {
        if (reserved > 0) reserved--
        var i = taken.size
        while (i > 0 && taken[i - 1] > at) i--
        taken.add(i, at)
    }

    /** A reservation's unit rolled back: its token is free again. Not a refund: nothing was sent. */
    @Synchronized
    fun release() {
        if (reserved > 0) reserved--
    }

    private fun prune(now: Long) {
        while (taken.isNotEmpty() && now - taken.first() >= windowMs) taken.removeFirst()
    }

    /** Hands back the newest slot taken by [take]: the reset it was taken for sealed nothing. A no-op with none taken. */
    @Synchronized
    fun refund(now: Long) {
        prune(now)
        taken.removeLastOrNull()
    }

    private companion object {
        const val HOUR_MS = 60 * 60_000L
    }
}
