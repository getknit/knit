package app.getknit.knit.mesh

import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.mesh.protocol.Protocol

/**
 * Answering a sealed-again DM (knit-pair contract `session-set` §4, revision 66): when a peer in the set seals again a DM
 * this phone already holds, its ✓✓ goes again — at most one such frame per peer per [intervalMs]. The first goes at once;
 * ids that fall due later in the minute are owed and ride one frame when the minute ends, at most [maxIds] a frame, the
 * rest the minute after. Owed ids are never dropped: a batch whose send threw comes back ([giveBack]), and the caller
 * persists them beside the peer's set record (revision 68 §4), written in the commit that opened the fresh seal and
 * given back here at a start. Nothing else would draw them again: once the open committed, a custody re-serve of the
 * same seal is DUPLICATE. In memory only, the minute's stamp, so the first batch after a start goes at once. A stamp
 * ahead of this phone's clock by more than `Protocol.MAX_FUTURE_SKEW_MS` (a step back) reads as an ended minute, as the
 * set's other minutes do (revision 67); by less, the minute still holds.
 * Pure: the caller seals and sends.
 */
internal class ReAnswerPacer(
    private val intervalMs: Long,
    private val maxIds: Int,
) {
    private val lastSent = HashMap<String, Long>()
    private val owed = HashMap<String, LinkedHashSet<String>>()

    /**
     * [id] of [peerId]'s, sealed again, is due a ✓✓ at [now]. The ids to answer now (the owed ids oldest first, this one
     * among them, at most [maxIds]) when the peer's minute has ended, the minute then stamped; else null, and [id] is owed.
     */
    @Synchronized
    fun owe(
        peerId: String,
        id: String,
        now: Long,
    ): List<String>? {
        owed.getOrPut(peerId) { LinkedHashSet() } += id
        return if (ended(peerId, now)) take(peerId, now) else null
    }

    /** The ids due at [now], by peer: each peer with ids owed whose minute has ended, at most [maxIds] each, stamped. */
    @Synchronized
    fun due(now: Long): Map<String, List<String>> =
        owed.keys
            .filter { ended(it, now) }
            .associateWith { take(it, now) }
            .filterValues { it.isNotEmpty() }

    /** [ids] handed out for [peerId] but not sent (the send threw): owed again, ahead of anything owed since. */
    @Synchronized
    fun giveBack(
        peerId: String,
        ids: List<String>,
    ) {
        val rest = owed[peerId].orEmpty()
        owed[peerId] = LinkedHashSet(ids).apply { addAll(rest) }
    }

    /** Drops [ids] owed to [peerId]: their messages are gone (revision 72). */
    @Synchronized
    fun forget(
        peerId: String,
        ids: Collection<String>,
    ) {
        val owedIds = owed[peerId] ?: return
        owedIds.removeAll(ids.toSet())
        if (owedIds.isEmpty()) owed.remove(peerId)
    }

    /** Drops everything owed to [peerId]: in `blockedNodeIds`, deleted, or out of the set (revision 72). */
    @Synchronized
    fun forgetPeer(peerId: String) {
        owed.remove(peerId)
        lastSent.remove(peerId)
    }

    /** The peers anything is owed to. */
    @Synchronized
    fun peers(): Set<String> = owed.keys.toSet()

    /** What [peerId] owes now, for the tests and the debug bridge. */
    @Synchronized
    fun owedTo(peerId: String): Set<String> = owed[peerId].orEmpty().toSet()

    private fun ended(
        peerId: String,
        now: Long,
    ): Boolean {
        val at = lastSent[peerId] ?: return true
        return at - now > Protocol.MAX_FUTURE_SKEW_MS || now - at >= intervalMs
    }

    private fun take(
        peerId: String,
        now: Long,
    ): List<String> {
        val ids = owed[peerId] ?: return emptyList()
        val batch = ids.take(maxIds)
        ids.removeAll(batch.toSet())
        if (ids.isEmpty()) owed.remove(peerId)
        if (batch.isNotEmpty()) lastSent[peerId] = now
        return batch
    }
}

/**
 * Revision 69 §4's answered record, per peer (revision 72): the ids an exact copy's ✓✓ was owed for under the peer's
 * current send session, so an exact copy draws it at most once per id per send session (8hn6's per-era bound). A new
 * send session clears the peer's ids; a deleted message's id goes with it ([forget]); a peer that leaves goes whole
 * ([forgetPeer]). In memory, as 8hn6's ledger is: a restart may answer once more. Bounded at [capPerPeer] ids a peer and,
 * full, it refuses that peer alone rather than evict: an eviction would let a flood of distinct copies buy a second ✓✓
 * for an id already answered in this session.
 */
internal class AnsweredCopies(
    private val capPerPeer: Int,
    // How long an entry is kept: past it no copy of the DM can still arrive (custody's TTL, the spool's within it).
    private val ttlMs: Long = ForwardRepository.DEFAULT_TTL_MS,
) {
    private class Answered(
        val session: String,
        // Each answered id, with when it was answered.
        val ids: LinkedHashMap<String, Long> = LinkedHashMap(),
    )

    private val byPeer = HashMap<String, Answered>()

    /**
     * Records [id] of [peerId]'s answered under [session] at [now]: true when new and kept, false when held already or
     * full. Entries past [ttlMs] leave first (revision 79), so a peer's record fills only with what could still come.
     */
    @Synchronized
    fun record(
        peerId: String,
        id: String,
        session: String,
        now: Long,
    ): Boolean {
        val answered = byPeer[peerId]?.takeIf { it.session == session } ?: Answered(session).also { byPeer[peerId] = it }
        answered.ids.values.removeIf { now - it >= ttlMs }
        if (id in answered.ids || answered.ids.size >= capPerPeer) return false
        answered.ids[id] = now
        return true
    }

    /** Whether [id] of [peerId]'s is answered under [session] (the tests' read). */
    @Synchronized
    fun holds(
        peerId: String,
        id: String,
        session: String,
    ): Boolean = byPeer[peerId]?.takeIf { it.session == session }?.ids?.containsKey(id) == true

    /** Drops [ids] of [peerId]'s: their messages are gone. */
    @Synchronized
    fun forget(
        peerId: String,
        ids: Collection<String>,
    ) {
        val answered = byPeer[peerId] ?: return
        ids.forEach { answered.ids.remove(it) }
    }

    /** Drops everything of [peerId]'s: in `blockedNodeIds`, deleted, or out of the set. */
    @Synchronized
    fun forgetPeer(peerId: String) {
        byPeer.remove(peerId)
    }
}
