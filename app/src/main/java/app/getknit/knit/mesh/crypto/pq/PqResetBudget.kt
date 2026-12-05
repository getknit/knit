package app.getknit.knit.mesh.crypto.pq

/**
 * The shared budget of threshold-one downgrade resets toward peers kept only through a group (the pqxdh contract §8,
 * revision 16): at most [perHour] in any [windowMs], all such peers together, so a group of forks refusing our classical
 * frames can't make us mint a flooded v4 reset each. A direct contact never draws on it. In memory: a restart refills it,
 * which costs at most one more window's worth.
 */
class PqResetBudget(
    private val perHour: Int,
    private val windowMs: Long = HOUR_MS,
) {
    private val taken = ArrayDeque<Long>()

    /** Takes one reset at [now] when the window has room; false (nothing taken) once [perHour] went inside it. */
    @Synchronized
    fun take(now: Long): Boolean {
        while (taken.isNotEmpty() && now - taken.first() >= windowMs) taken.removeFirst()
        if (taken.size >= perHour) return false
        taken.addLast(now)
        return true
    }

    /** Hands back the newest slot taken by [take]: the reset it was taken for sealed nothing. A no-op with none taken. */
    @Synchronized
    fun refund(now: Long) {
        while (taken.isNotEmpty() && now - taken.first() >= windowMs) taken.removeFirst()
        taken.removeLastOrNull()
    }

    private companion object {
        const val HOUR_MS = 60 * 60_000L
    }
}
