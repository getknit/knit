package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.CarriedFrame

/**
 * Our own re-seals of DMs, held for the spool plane (spec C-4.4-19; the relay-reroot contract §3, #325, #392). A re-seal
 * keeps its DM's id and carries new bytes, and every custody keeps the first bytes under an id (ADR 2026-10.dmgw), so a
 * heal round sourced from custody pushes only the original: a peer that dropped the original and meets us only through a
 * spool would never see the re-seal. This is the re-seal's other route: per peer, frame id → the newest re-seal of it,
 * which [ScopeSync] folds into that peer's live DM scopes as held and pushes whenever a listing lacks it, on every relay
 * of the placement. Never custody and never the mesh digest: a spool-plane input alone.
 *
 * An entry rides only the DM scope derived from the root it was sealed under (toward a set peer, every scope the peer has,
 * for as long as the session it was sealed under is held: [retainSessions]), and lasts until its frame's `sentAt + ttlMs`
 * (C-9.2-1's rule, [live]), a newer re-seal of the same id, the session moving to another root ([retainScope]), the DM's
 * row ticked or deleted ([dropAcked]) or the bounds. Each push is accounted at its spool (§9.6), so an entry that leaves
 * after its push folds there as accounted and is never pulled back; the bounds therefore evict an entry some relay holds
 * before one none does, oldest first. In memory, beside a persisted mark per id ([ResealMarks]) that lasts until every
 * relay of the entry's placement took it or it leaves the hold: the first start of a process re-seals each marked DM still
 * unacked and not held, and never the same mark twice, so a process death between a re-seal and its push costs one extra
 * re-seal, never one per restart. Past the overall count the peer holding the most entries loses one, and past the byte
 * bound the peer holding the most bytes, a pushed one first either way (revisions 130 and 132). Nothing is held, or
 * marked, while no relay runs or for a re-seal whose root exports no scope.
 *
 * Thread-safe: every worker reads it, and `MeshManager` writes it from the re-seal path.
 */
internal class ResealHold(
    private val perPeer: Int = PER_PEER,
    private val overall: Int = OVERALL,
    private val maxBytes: Long = MAX_BYTES,
) {
    private class Entry(
        val frame: CarriedFrame,
        // The DM scope derived from the root the frame was sealed under, hex: the one scope it may ride. Null when that
        // root exports no scope.
        val scopeHex: String?,
        // Toward a set peer, the root tag of the session it was sealed under (relay-reroot rule 3 by session, the
        // session-set contract §11): it then rides every scope of the peer and lasts while that session is held. Null
        // toward a classical peer.
        val sessionTag: Long?,
        val seq: Long,
    ) {
        // The (relay, scope hex) places that took this exact re-seal, so the bounds evict a pushed entry first.
        val pushedTo = HashSet<Pair<String, String>>()

        // Whether every place it is owed at has taken it: its restart mark is no longer owed.
        var everywhere = false

        val size: Int get() = frame.signed.size + frame.sig.size
    }

    private val byPeer = HashMap<String, LinkedHashMap<String, Entry>>()
    private var seq = 0L
    private var bytes = 0L

    // The ids that left the hold since the last [drainDropped]: expired, acked, past their root, or evicted. A newer
    // re-seal replacing one is not a drop.
    private val dropped = LinkedHashSet<String>()

    /**
     * Holds [frame], our re-seal of a DM to [peerId] sealed under the root [scopeHex]'s DM scope derives from (toward a set
     * peer, under the session [sessionTag] names), replacing any earlier re-seal of the same id. False (and nothing held)
     * for a frame already past [ttlMs] at [now], which no scope may take (C-9.2-1).
     */
    @Synchronized
    fun put(
        peerId: String,
        frame: CarriedFrame,
        scopeHex: String?,
        ttlMs: Long,
        now: Long,
        sessionTag: Long? = null,
    ): Boolean {
        if (ScopeFrames.deadOnArrival(frame.envelope, ttlMs, now)) return false
        val held = byPeer.getOrPut(peerId) { LinkedHashMap() }
        held.remove(frame.envelope.id)?.let { bytes -= it.size }
        val entry = Entry(frame, scopeHex, sessionTag, seq++)
        held[frame.envelope.id] = entry
        bytes += entry.size
        while (held.size > perPeer) evict(listOf(peerId))
        // Past the overall bounds the peer holding the most loses one (the session-set contract §11, revision 130), so a
        // contact that never acks fills only its own share and never another peer's.
        // The byte bound the same way, by the peer holding the most bytes (revision 132 #3).
        while (count() > overall || bytes > maxBytes) {
            val largest =
                if (count() > overall) {
                    byPeer.maxByOrNull { it.value.size }?.key
                } else {
                    byPeer.maxByOrNull { (_, held) -> held.values.sumOf { it.size.toLong() } }?.key
                } ?: break
            evict(listOf(largest))
        }
        return true
    }

    /** The peers with anything held. */
    @Synchronized
    fun peers(): Set<String> = byPeer.keys.toSet()

    /** The frame ids held for [peerId]. */
    @Synchronized
    fun ids(peerId: String): Set<String> = byPeer[peerId]?.keys?.toSet().orEmpty()

    /**
     * [peerId]'s re-seals for the scope [scopeHex], still inside [ttlMs] at [now], oldest first. An expired one is dropped,
     * never folded; one sealed under another root is left for its own scope.
     *
     * A [set] scope (the session-set contract §11, revision 100) takes every entry sealed under a held session, whichever
     * session that is ([retainSessions] keeps only those), and a classical entry whose scope is this one: the seam a §10
     * migration leaves, where the classical root became a set session with the same scope.
     */
    @Synchronized
    fun live(
        peerId: String,
        scopeHex: String,
        ttlMs: Long,
        now: Long,
        set: Boolean = false,
    ): List<CarriedFrame> {
        val held = byPeer[peerId] ?: return emptyList()
        val dead = held.values.filter { ScopeFrames.deadOnArrival(it.frame.envelope, ttlMs, now) }
        dead.forEach { remove(peerId, it.frame.envelope.id) }
        return byPeer[peerId]
            ?.values
            ?.filter { it.scopeHex == scopeHex || (set && it.sessionTag != null) }
            ?.sortedWith(compareBy({ it.frame.envelope.sentAt }, { it.seq }))
            ?.map { it.frame }
            .orEmpty()
    }

    /**
     * Drops [peerId]'s entries sealed under a root other than the one [current]'s scope derives from: the session moved
     * past them, and a stale re-seal pushed into a newer scope could never open there. Null keeps every entry: no root to
     * judge by.
     */
    @Synchronized
    fun retainScope(
        peerId: String,
        current: String?,
    ) {
        if (current == null) return
        val held = byPeer[peerId] ?: return
        held.values
            .filter { it.scopeHex != current }
            .map { it.frame.envelope.id }
            .forEach { remove(peerId, it) }
    }

    /**
     * Drops [peerId]'s set entries sealed under a session it no longer holds: [tags] is the root tag of every held session
     * (`RatchetSessions.heldRootTags`). A session leaving the set takes its re-seals with it (relay-reroot rule 3 by
     * session). Classical entries are left to [live]'s scope match and their TTL.
     */
    @Synchronized
    fun retainSessions(
        peerId: String,
        tags: Set<Long>,
    ) {
        val held = byPeer[peerId] ?: return
        held.values
            .filter { it.sessionTag != null && it.sessionTag !in tags }
            .map { it.frame.envelope.id }
            .forEach { remove(peerId, it) }
    }

    /** Drops [acked] from [peerId]'s entries: their DMs' rows are ticked, or gone (the person deleted the message). */
    @Synchronized
    fun dropAcked(
        peerId: String,
        acked: Set<String>,
    ) {
        acked.forEach { remove(peerId, it) }
    }

    /**
     * One place a held re-seal may be owed at: a relay (worker URL) and one of the peer's scopes there, [set] for a set
     * peer's scope (which takes every re-seal sealed under a held session).
     */
    data class MarkPlace(
        val url: String,
        val scopeHex: String,
        val set: Boolean = false,
    )

    /**
     * [at] took [frame] (pushed it, listed it, or spent its copy count there): recorded only while [frame] is still the held
     * re-seal of its id, byte for byte. True the first time the places that took it cover every place of [owed] the entry
     * rides (the session-set contract §11, revision 137 item 1: each relay's every plan scope of the peer that isn't
     * parked): its restart mark is then owed no more.
     */
    @Synchronized
    fun markPushed(
        peerId: String,
        frame: CarriedFrame,
        at: MarkPlace,
        owed: Set<MarkPlace>,
    ): Boolean {
        val entry = byPeer[peerId]?.get(frame.envelope.id) ?: return false
        if (!entry.frame.sig.contentEquals(frame.sig)) return false
        entry.pushedTo += at.url to at.scopeHex
        if (entry.everywhere || !entry.pushedTo.containsAll(rides(entry, owed))) return false
        entry.everywhere = true
        return true
    }

    /**
     * Settles [peerId]'s entries that some place took and that now cover every place of [owed] they ride: a scope parked or
     * spent since the push leaves the owed set, which can complete an entry no new push will. Returns their ids. An entry
     * no place took stays owed.
     */
    @Synchronized
    fun resettle(
        peerId: String,
        owed: Set<MarkPlace>,
    ): List<String> =
        byPeer[peerId]
            ?.values
            ?.filter { !it.everywhere && it.pushedTo.isNotEmpty() && it.pushedTo.containsAll(rides(it, owed)) }
            ?.onEach { it.everywhere = true }
            ?.map { it.frame.envelope.id }
            .orEmpty()

    // The places of [owed] [entry] rides: its own scope's, or every set scope for a re-seal sealed under a held session.
    private fun rides(
        entry: Entry,
        owed: Set<MarkPlace>,
    ): List<Pair<String, String>> =
        owed.filter { it.scopeHex == entry.scopeHex || (it.set && entry.sessionTag != null) }.map {
            it.url to
                it.scopeHex
        }

    /** Whether [id] is held, for any peer. */
    @Synchronized
    fun holds(id: String): Boolean = byPeer.values.any { id in it }

    /** Whether [id] is held and some relay of its placement has not taken it yet: its restart mark is still owed. */
    @Synchronized
    fun owesPush(id: String): Boolean = byPeer.values.any { held -> held[id]?.everywhere == false }

    /** The ids that left the hold since the last call ([dropped]), oldest first. */
    @Synchronized
    fun drainDropped(): List<String> = dropped.toList().also { dropped.clear() }

    /** How many entries are held, every peer together. */
    @Synchronized
    fun count(): Int = byPeer.values.sumOf { it.size }

    /** Drops one of [peers]' entries: one some relay took before one none did, then the oldest by `sentAt`, then by arrival. */
    private fun evict(peers: List<String>) {
        val victim =
            peers
                .flatMap { peer -> byPeer[peer]?.values.orEmpty().map { peer to it } }
                .minWithOrNull(
                    compareBy<Pair<String, Entry>>(
                        { it.second.pushedTo.isEmpty() },
                        { it.second.frame.envelope.sentAt },
                        { it.second.seq },
                    ),
                ) ?: return
        remove(victim.first, victim.second.frame.envelope.id)
    }

    private fun remove(
        peerId: String,
        id: String,
    ) {
        val held = byPeer[peerId] ?: return
        held.remove(id)?.let {
            bytes -= it.size
            dropped += id
        }
        if (held.isEmpty()) byPeer.remove(peerId)
    }

    companion object {
        /**
         * Per peer: a DM scope's own frame bound ([ScopeRegistry.DEFAULT_MAX_FRAMES]). One re-seal pass covers the unacked DMs
         * of `MeshManager.RESEAL_WINDOW_MS` to one peer, and a scope holds no more than this at its spool anyway.
         */
        const val PER_PEER = ScopeRegistry.DEFAULT_MAX_FRAMES

        /** Every peer together, by count. */
        const val OVERALL = 1_024

        /** Every peer together, by the bytes held (a DM frame is ~1 kB, a thumb's a few more). */
        const val MAX_BYTES = 8L * 1024 * 1024
    }
}

/**
 * The persisted half of [ResealHold] (spec C-4.4-19, the relay-reroot contract §3): the message ids whose re-seal is held
 * and not yet taken by every relay of its placement. Ids only, never a peer id; phone-bound and never in a backup
 * (`SettingsKeys.SPOOL_RESEAL_MARKS`). What a start re-seals once more.
 */
interface ResealMarks {
    suspend fun load(): Set<String>

    suspend fun add(ids: Collection<String>)

    /** Unmarks [ids], and forgets that a start re-sealed them ([restarted]). */
    suspend fun remove(ids: Collection<String>)

    /**
     * The marked ids a start has already re-sealed once (a second set beside the marks): a start never re-seals one of
     * them again, so a relay that refuses every push costs one extra re-seal per mark, not one per process start.
     */
    suspend fun restarted(): Set<String>

    suspend fun addRestarted(ids: Collection<String>)

    suspend fun removeRestarted(ids: Collection<String>)

    /** No marks: a restart loses the hold, which every test that does not ask expects. */
    object None : ResealMarks {
        override suspend fun load(): Set<String> = emptySet()

        override suspend fun add(ids: Collection<String>) = Unit

        override suspend fun remove(ids: Collection<String>) = Unit

        override suspend fun restarted(): Set<String> = emptySet()

        override suspend fun addRestarted(ids: Collection<String>) = Unit

        override suspend fun removeRestarted(ids: Collection<String>) = Unit
    }
}

/**
 * One re-seal handed to [ScopeSync.onReseal]: the signed frame, the DM scope the root it was sealed under derives, and,
 * toward a set peer, that session's root tag ([sessionTag], null toward a classical peer).
 */
class Resealed(
    val frame: CarriedFrame,
    val scopeHex: String?,
    val sessionTag: Long? = null,
)
