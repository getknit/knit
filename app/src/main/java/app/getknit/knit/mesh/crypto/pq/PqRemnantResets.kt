package app.getknit.knit.mesh.crypto.pq

import java.util.Locale

/**
 * The floor on F4's owed reset (the pqxdh contract §8, revision 28, replacing revision 22's ask): a locked side whose
 * session is post-quantum and confirmed, reading a classical remnant newer than that session, makes its own v4 reset owed
 * at most once per remnant init ephemeral, and at most once per peer per [peerFloorMs]. Pure, on the caller's clock, in
 * memory: a restart may make one more owed, which the owed path's own 6 h reset floor and the peer's replacement floor
 * bound. Bounded at [maxPeers] peers and [maxEphemerals] ephemerals, oldest out. Thread-safe.
 */
class PqRemnantResets(
    private val peerFloorMs: Long = PEER_FLOOR_MS,
    private val maxPeers: Int = MAX_PEERS,
    private val maxEphemerals: Int = MAX_EPHEMERALS,
) {
    // Peer -> when a remnant last made its reset owed; oldest first. Guarded by `synchronized(this)`.
    private val owedAt = LinkedHashMap<String, Long>()

    // The remnant init ephemerals that already made a reset owed (peer, hex of the ephemeral); oldest first.
    private val ephemerals = LinkedHashSet<Pair<String, String>>()

    /**
     * Takes the owed reset toward [peerId] for the remnant whose init ephemeral is [eph], at [now]: true when it may be
     * raised — a new ephemeral, and none raised toward the peer in the last [peerFloorMs]. A clock stepped back reads as
     * inside the floor.
     */
    @Synchronized
    fun take(
        peerId: String,
        eph: ByteArray,
        now: Long,
    ): Boolean {
        val key = peerId to eph.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        if (key in ephemerals) return false
        val last = owedAt[peerId]
        if (last != null && now - last < peerFloorMs) return false
        ephemerals += key
        while (ephemerals.size > maxEphemerals) ephemerals.remove(ephemerals.first())
        owedAt.remove(peerId)
        owedAt[peerId] = now
        while (owedAt.size > maxPeers) owedAt.remove(owedAt.keys.first())
        return true
    }

    companion object {
        /** At most one owed reset per peer per 6 h: the undecryptable floor's span. */
        const val PEER_FLOOR_MS = 6 * 60 * 60_000L
        const val MAX_PEERS = 256
        const val MAX_EPHEMERALS = 1024
    }
}
