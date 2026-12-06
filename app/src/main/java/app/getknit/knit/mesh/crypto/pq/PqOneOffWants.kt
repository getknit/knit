package app.getknit.knit.mesh.crypto.pq

/**
 * The one-off post-quantum wants (the pqxdh contract §5, revisions 8 and 37): a locked peer whose classical init this
 * phone refused while not ready toward it, asked for once. A want is asked only while its peer is in the keep set
 * (revision 37: asking names the peer to neighbours, and a peer outside it isn't locked, so no reset is owed to it); the
 * entry stays, and asking resumes if the peer comes back into the keep set (`MeshManager.downgradeWants` filters). Bounded
 * at [max], insertion order; past it an entry raised outside the keep set goes first (oldest first) and a keep-set peer's
 * only when none is left (the stage 3 security review), so a swarm can't push a contact's want out. In memory, and with
 * no expiry of its own: a want lives while a downgrade reset is owed to its peer (revision 42). Each not-ready retry
 * raises it again, and it is removed when the debt settles or expires (`InboundPipeline`'s `onDowngradeWantEnded`,
 * `MeshManager.downgradeWants`' owed check), at the pin, or at readiness.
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
