package app.getknit.knit.mesh

/**
 * The per-(group, member, pairwise root) floor on our seed DMs to a member, with its back-off (ADR 2026-12.ajfq, contract
 * revision 4 of #377). Pure: `MeshManager.seedSendFloorOpen` keeps the stamps in memory and asks [next].
 *
 * The floor counts sends under the pairwise root we hold with the member now (ADR 2026-09.qerd): a stamp under another root
 * holds nothing back. Under the same root a send waits [BASE_MS] after the last one, as before, except a re-send of a seed
 * the member has not acked: each such send doubles the wait before the next — 15, 30, 60, 120, 240, then 480 min, the cap,
 * which is AckSync's cleartext retry curve. We cannot tell a member who is quiet toward us (it holds the ack until its user
 * accepts us or the group) from a slow one, and every re-send is a custodied frame counted against our own 200-row
 * per-sender quota for a day: undoubled, a few quiet members pushed our own frames out of every carrier. The cap sits
 * under custody's 24 h, so a live copy always waits in custody for a member who comes back.
 *
 * The count starts again, and the wait drops back to [BASE_MS] (contract revision 5), only when the member acks the seed
 * the floor was stamped with (an acked epoch at least that seed's: a stale ack changes nothing, or a member could hold us
 * at the old rate), when its key request for the group commits, when the send carries another epoch of our chain, when
 * the pairwise root changes, and on the member's reset (the forced flush). A root-only send never counts, since root
 * gossip goes once per version anyway. In memory, so a restart starts again at [BASE_MS].
 */
internal object SeedSendFloor {
    /** The floor between two sends to one member under one root (GFS §10); `MeshManager.SEED_RESEND_FLOOR_MS` reads it. */
    const val BASE_MS = 15 * 60_000L

    /** The back-off's cap: 8 h, under custody's 24 h. */
    const val CAP_MS = 8 * 60 * 60_000L

    /**
     * When a seed DM last went to a member: at [at], under the pairwise root fingerprinted [root] (null: none yet), carrying
     * [epoch] of our chain (null: root-only, or none counted yet), which made [unacked] sends of that epoch the member has
     * not acked.
     */
    class Stamp(
        val at: Long,
        val root: Int?,
        val epoch: Int?,
        val unacked: Int,
    )

    /** The wait after [unacked] sends of one seed the member has not acked: [BASE_MS] doubled per send past the first, capped. */
    fun waitAfter(unacked: Int): Long {
        if (unacked <= 1) return BASE_MS
        // 15 × 2^(n-1) min reaches the cap at n = 6; past it the shift is not taken at all.
        val doublings = unacked - 1
        return if (doublings >= MAX_DOUBLINGS) CAP_MS else minOf(BASE_MS shl doublings, CAP_MS)
    }

    /**
     * The stamp a send to the member writes if it may go now, or null while [last] floors it. [epoch] is the epoch of our
     * chain the send carries (null: root-only), [ackedEpoch] the member's acked epoch from our outbox (null: none), and
     * [reset] whether the floor drops back first: the member's reset's forced flush, or the answer to its committed key
     * request. Never a bypass: the drop-back still waits [BASE_MS] after the last send.
     */
    @Suppress("LongParameterList") // the floor's inputs, each read by the caller from its own store
    fun next(
        last: Stamp?,
        now: Long,
        root: Int?,
        epoch: Int?,
        ackedEpoch: Int?,
        reset: Boolean = false,
    ): Stamp? {
        // A stamp under another pairwise root holds nothing back (ADR 2026-09.qerd).
        val held = last?.takeIf { it.root == root }
        val acked = epoch != null && (ackedEpoch ?: 0) >= epoch
        val before = if (reset || acked) 0 else unackedSendsOf(held, epoch)
        if (held != null && now - held.at < waitAfter(before)) return null
        return when {
            // Root-only: it counts nothing, and leaves the seed's count where it stood.
            epoch == null -> Stamp(now, root, held?.epoch, held?.unacked ?: 0)

            acked -> Stamp(now, root, epoch, 0)

            else -> Stamp(now, root, epoch, before + 1)
        }
    }

    /** The sends of [epoch] already made and unacked under [held]'s root: the count the back-off reads. */
    private fun unackedSendsOf(
        held: Stamp?,
        epoch: Int?,
    ): Int = epoch?.let { e -> held?.takeIf { it.epoch == e }?.unacked } ?: 0

    private const val MAX_DOUBLINGS = 5
}
