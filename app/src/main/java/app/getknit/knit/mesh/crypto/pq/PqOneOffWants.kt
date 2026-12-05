package app.getknit.knit.mesh.crypto.pq

/**
 * The one-off post-quantum wants (the pqxdh contract §5, revision 8): a locked peer whose classical init this phone
 * refused while not ready toward it, stranger or not, asked for once. Bounded at [max], insertion order; past it a
 * stranger's entry goes first (oldest first) and a keep-set peer's only when no stranger is left (the stage 3 security
 * review), so a swarm of locked strangers can't push a contact's want out. In memory; cleared on the pin.
 */
class PqOneOffWants(
    private val max: Int,
) {
    // Peer id -> whether it was in the keep set when its want was raised.
    private val wants = LinkedHashMap<String, Boolean>()

    /** Raises a want for [peerId] ([kept]: in the keep set); true when it is new. */
    @Synchronized
    fun add(
        peerId: String,
        kept: Boolean,
    ): Boolean {
        val fresh = wants.put(peerId, kept) == null
        while (wants.size > max) {
            val out = wants.entries.firstOrNull { !it.value }?.key ?: wants.keys.first()
            wants.remove(out)
        }
        return fresh && peerId in wants
    }

    /** Ends the want for [peerId]. */
    @Synchronized
    fun remove(peerId: String) {
        wants.remove(peerId)
    }

    /** The peers wanted now, oldest first. */
    @Synchronized
    fun peers(): List<String> = wants.keys.toList()
}
