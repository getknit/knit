package app.getknit.knit.mesh

import app.getknit.knit.data.PeerPqRepository
import app.getknit.knit.data.group.GroupEntity

/**
 * The post-quantum keep set (ADR 2026-11.d97g, the pqxdh contract §5, revisions 1 and 4): the peers this phone accepts
 * and has not blocked. Acceptance is read exactly as the quiet test of a tick reads it, [AcceptanceSnapshot.acceptsPeer]
 * (a DM the user accepted, verified or wrote in, or a co-member of a group the user accepted). **Never** `mayAnswer`: its
 * "a session row has ever sealed" clause would let a fork that opens sessions from many identities into the keep set,
 * the want table and the engine's at-once re-roots.
 *
 * One predicate for every reader — the `pqkeys` store's bounds, the want set and the engine's at-once re-root gate — so
 * they never disagree. Built per pass over one [AcceptanceSnapshot] and never kept across passes: acceptance moves.
 */
fun interface PqKeepSet {
    suspend fun keeps(nodeId: String): Boolean

    /**
     * Whether [nodeId] is in the keep set as a **direct contact** — a peer the user accepted, verified or wrote a DM to, not
     * blocked — rather than only through a group roster (the pqxdh contract §8's revision 16 split, which §5's serve tiers
     * read since revision 39). The default, for a keep set built from one predicate, counts every kept peer as direct.
     */
    suspend fun direct(nodeId: String): Boolean = keeps(nodeId)

    /** [nodeId]'s `pqkeys` serve tier ([PeerPqRepository.boundPool]): direct, kept only through a roster, or neither. */
    suspend fun serveTier(nodeId: String): PeerPqRepository.ServeTier =
        when {
            direct(nodeId) -> PeerPqRepository.ServeTier.DIRECT
            keeps(nodeId) -> PeerPqRepository.ServeTier.ROSTERED
            else -> PeerPqRepository.ServeTier.OTHER
        }

    companion object {
        /** Keeps no one: a rig, or a build whose post-quantum is off. */
        val NONE = PqKeepSet { false }

        /**
         * The keep set over one read of [blocked] and [acceptance]; [activeGroups] (`GroupRepository.active`) is read once,
         * on the first peer the DM half does not accept.
         */
        fun of(
            blocked: Set<String>,
            acceptance: AcceptanceSnapshot,
            activeGroups: suspend () -> Collection<GroupEntity>,
        ): PqKeepSet {
            var groups: Collection<GroupEntity>? = null
            val groupsOnce: suspend () -> Collection<GroupEntity> = { groups ?: activeGroups().also { groups = it } }
            return object : PqKeepSet {
                override suspend fun keeps(nodeId: String): Boolean = nodeId !in blocked && acceptance.acceptsPeer(nodeId, groupsOnce)

                // The DM half alone ([AcceptanceSnapshot.isAccepted]): accepted, verified or written to.
                override suspend fun direct(nodeId: String): Boolean = nodeId !in blocked && acceptance.isAccepted(nodeId)
            }
        }
    }
}
