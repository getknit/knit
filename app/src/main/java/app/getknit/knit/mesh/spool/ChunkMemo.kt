package app.getknit.knit.mesh.spool

import java.util.BitSet

/**
 * The chunks of each attachment one relay answered `ok` to in the last [windowMs], per relay worker, across its
 * connections: a bitmap and a time per attachment. A chunk it took may go again on an `ahave` that lacks it once in the
 * window, then waits the window out. That one prompt put again follows only a forget of the whole scope ([UploadMemo.forget]:
 * a reconnect's first digest, an empty digest, a park); an attachment the relay drops alone, under its quota, waits out its
 * hour. An honest relay's bitmap lists what it stored, so this asks nothing of it. Bounded at [cap] attachments, the one
 * stored to longest ago first; forgetting one only lets its chunks go again. Pure, over the pacer's monotonic clock.
 */
internal class ChunkMemo(
    private val clock: () -> Long,
    private val cap: Int = CAP,
    private val windowMs: Long = UploadMemo.WINDOW_MS,
) {
    private class Entry(
        val since: Long,
    ) {
        val stored = BitSet()
        val again = BitSet()
    }

    private val entries = LinkedHashMap<String, Entry>()

    /** The relay answered `ok` to chunk [index] of [aidHex]. */
    @Synchronized
    fun stored(
        aidHex: String,
        index: Int,
    ) {
        val entry = live(aidHex) ?: Entry(clock())
        entries.remove(aidHex)
        entries[aidHex] = entry
        if (entry.stored[index]) entry.again.set(index) else entry.stored.set(index)
        while (entries.size > cap) entries.remove(entries.keys.first())
    }

    /** Whether chunk [index] of [aidHex] went twice in the window already: not to be put again on an `ahave` that lacks it. */
    @Synchronized
    fun spent(
        aidHex: String,
        index: Int,
    ): Boolean = live(aidHex)?.again?.get(index) == true

    // [aidHex]'s entry while its window lasts.
    private fun live(aidHex: String): Entry? {
        val entry = entries[aidHex] ?: return null
        if (clock() - entry.since < windowMs) return entry
        entries.remove(aidHex)
        return null
    }

    companion object {
        /** Attachments remembered per relay. */
        const val CAP = 1_024
    }
}
