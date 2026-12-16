package app.getknit.knit.mesh.bluetooth

/**
 * Which link the mesh gives up for the push-to-talk button (ADR 2026-12.9f2t, the 2026-12-15 amendment). Nothing tells
 * this phone who else in the mesh reaches a peer, so the choice rests on what it does know: another short-range plane of
 * its own sees the peer ([Held.elsewhere]), else the link's eviction score. Pure.
 */
internal object SlotShedPolicy {
    /**
     * One held link: its eviction [score], its age, whether it is moving a file ([busy]), whether its peer is in a call, a
     * walkie session or the button's pinned conversation ([spared]), whether only a doorbell can bring it back
     * ([doorbell], an iPhone), and whether another short-range plane reaches the peer ([elsewhere]).
     */
    data class Held(
        val nodeId: String,
        val score: Double,
        val ageMs: Long,
        val busy: Boolean,
        val doorbell: Boolean,
        val elsewhere: Boolean,
        val spared: Boolean = false,
    )

    sealed interface Choice {
        data class Shed(
            val link: Held,
        ) : Choice

        /** A link may go once it is old enough, [ms] from now. */
        data class Wait(
            val ms: Long,
        ) : Choice

        /** No link may go now: the last one, or every one spared or busy. */
        data object None : Choice
    }

    /** The link of [links] to give up. A doorbell link goes only when no other link is free to go, now or once older. */
    fun choose(
        links: List<Held>,
        minHoldMs: Long = PromotionConfig().linkMinHoldMs,
    ): Choice {
        if (links.size <= 1) return Choice.None
        val (doorbells, plain) = links.filter { !it.spared && !it.busy }.partition { it.doorbell }
        val from = plain.ifEmpty { doorbells }
        val ripe = from.filter { it.ageMs >= minHoldMs }
        val pick = ripe.filter { it.elsewhere }.minByOrNull { it.score } ?: ripe.minByOrNull { it.score }
        if (pick != null) return Choice.Shed(pick)
        return from.minOfOrNull { minHoldMs - it.ageMs }?.let { Choice.Wait(it) } ?: Choice.None
    }

    /**
     * The whole answer to one ask, in the order its parts cost: nothing while a dial or a GATT read of the mesh's own is
     * [connecting], or its ACL is still to go down (its entry may be the one wanted, and its link is in no list yet); then
     * an orphan ACL, looked for once per ask ([fromOrphans] releases it and says so); then the peers never to give up
     * ([spares], null when unread: then none goes); and only then the [links], read last, for [choose].
     */
    suspend fun answer(
        connecting: Boolean,
        orphansTried: Boolean,
        fromOrphans: () -> Boolean,
        spares: suspend () -> Set<String>?,
        links: () -> List<Held>,
    ): Choice {
        if (connecting || (!orphansTried && fromOrphans())) return Choice.None
        val spared = spares() ?: return Choice.None
        return choose(links().map { it.copy(spared = it.nodeId in spared) })
    }
}
