package app.getknit.knit.mesh.wifiaware

/**
 * Pure "is a NAN sync owed?" decisions, extracted from `WifiAwareTransport`'s family of near-duplicate
 * `cueTarget.keys.any { … }` folds. The transport reduces each cue-target candidate to an immutable
 * [PeerFacts] under its own locks and clock reads (see `WifiAwareTransport.snapshotPeerFacts`), so every
 * method here is a pure boolean fold — JVM-tested ([NanSyncPolicy]'s test), zero Android deps.
 *
 * The load-bearing invariant this object makes structural (and testable): the **recovery/watchdog** sites
 * read the **digest-pure** gate ([PeerFacts.digestWanted] / [PeerFacts.reachableSyncOwed]), while the
 * **admission/teardown** sites read the **bulk-aware** [PeerFacts.syncWanted]. A pending bulk (attachment)
 * transfer — whose bytes the BLE fallback still carries — must raise an *initiate* but must never run the
 * wedge clock or churn subscribe re-arm. [digestWanted] and [bulkWanted] are carried as sibling fields so
 * that split can't silently collapse. One bounded exception reaches the subscribe re-arm: a peer a live call holds
 * ([heldRediscovery]), which needs the call's hold, a fresh sighting and the transport's per-episode cap, and still
 * stays out of the watchdog, the ICM relight and the fast tick.
 */
object NanSyncPolicy {
    /**
     * Fully-reduced facts for one cue-target candidate. Every field is computed by the transport as the exact
     * sub-expression of the original inline predicate, so equivalence holds by construction.
     */
    data class PeerFacts(
        /** `localNodeId > nodeId` — we're the initiator (tie-break). `!initiator` ⇒ pure responder (self excluded). */
        val initiator: Boolean,
        /** `nodeId in peers.keys` — a live data-path link exists. */
        val linked: Boolean,
        /** `nodeId in discovered.keys` — we hold a subscribe handle. Only meaningful when built with discovered. */
        val discovered: Boolean,
        /** Digest-pure gate: `nodeId !in suppressed && digestTracker.reconcileWanted(nodeId, v)`. */
        val digestWanted: Boolean,
        /** A pending bulk (attachment) transfer to this peer (`bulkWanted.isWanted(nodeId)`). */
        val bulkWanted: Boolean,
        /** Live link, or heard on the coordination plane within `REACHABLE_LINGER_MS`. */
        val lingerReachable: Boolean,
        /** Corroborated genuinely-present enough for the Tier-2 self-kill ([NanSyncPolicy.corroborated]). */
        val corroborated: Boolean,
        /** The peer's node id: names the peers a held re-arm is for ([heldRediscovery]), so the transport charges them. */
        val nodeId: String = "",
        /**
         * A live call holds a link to this peer (`NanLinkHolds.isHeld`) and its hold episode has re-arms left
         * (`NanLinkHolds.mayRearm`). Never a sync gate: read by [heldRediscovery] alone.
         */
        val held: Boolean = false,
        /**
         * Heard within `BULK_FRESH_MS`: a cue, a discovery or a read off its proven link (`lastSeenAt`), or its link to us
         * ended that recently. The held re-arm's proof the peer is still here, as the bulk arm's.
         */
        val fresh: Boolean = false,
    ) {
        /** Bulk-aware gate for the admission/teardown sites. */
        val syncWanted: Boolean get() = bulkWanted || digestWanted

        /** Digest-pure "owed to a reachable peer" — the watchdog's owed signal. */
        val reachableSyncOwed: Boolean get() = digestWanted && lingerReachable
    }

    // --- recovery / watchdog sites: DIGEST-PURE ---

    /** Tier-2 owed signal: a reachable peer's digest differs AND it's corroborated present. */
    fun anySyncOwed(facts: List<PeerFacts>): Boolean = facts.any { it.reachableSyncOwed && it.corroborated }

    /**
     * [PeerFacts.corroborated] for one owed peer: whether it is genuinely present enough to justify the Tier-2 self-kill.
     * With a corroborating plane ([hasForeignPlane]: the composite wired Bluetooth's hooks), only [evidence] counts; a
     * NAN-only device has no corroborator and falls back to yes, the behaviour before corroboration existed.
     */
    fun corroborated(
        hasForeignPlane: Boolean,
        linked: Boolean,
        near: Boolean,
    ): Boolean = !hasForeignPlane || evidence(linked, near)

    /**
     * The evidence that corroborates a Tier-2 kill: a live NAN link here ([linked]), or another short-range plane hears
     * the peer *near* ([near]: `MeshTransport.near`, Bluetooth's links and fresh ≥ −90 dBm sightings, never Coded-only).
     * Merely *reachable* on Bluetooth is never evidence and is not an input: a Coded-PHY advert at −101 dBm held a
     * walk-away peer reachable and corroborated a kill on a lit screen (P9, 2026-10-20; ADR 2026-09.9dnk's 2026-10-20
     * amendment). Also the filter of the kill's `corroborated=` log line, so that line names what the kill rested on.
     */
    fun evidence(
        linked: Boolean,
        near: Boolean,
    ): Boolean = linked || near

    /** Tier-1 / episode owed signal: a reachable peer's digest differs (uncorroborated). */
    fun anyReachableSyncOwed(facts: List<PeerFacts>): Boolean = facts.any { it.reachableSyncOwed }

    /** Why discovery should re-fire ([rediscovery]): the re-arm log line's `why=`. */
    enum class Rediscover { BLIND, DIGEST, HELD }

    /**
     * Re-fire discovery: blind (no candidates), an initiator peer digest-owed but not yet discovered, or a peer a live
     * call holds whose handle we lost ([heldRediscovery]). Null when nothing calls for it. The digest reasons win: a
     * re-arm they drive serves a held peer too, and costs its hold episode nothing.
     */
    fun rediscovery(facts: List<PeerFacts>): Rediscover? =
        when {
            facts.isEmpty() -> Rediscover.BLIND
            facts.any { it.initiator && !it.linked && !it.discovered && it.digestWanted } -> Rediscover.DIGEST
            heldRediscovery(facts).isNotEmpty() -> Rediscover.HELD
            else -> null
        }

    /** [rediscovery] as a yes or no. */
    fun needsRediscovery(facts: List<PeerFacts>): Boolean = rediscovery(facts) != null

    /**
     * The peers a held re-arm is for (#362, docs/VOICE_CALLS.md C-3.11-8): ones a live call holds ([PeerFacts.held]), that
     * we initiate to, with no link and no subscribe handle, heard lately ([PeerFacts.fresh]) and wanted at admission
     * ([PeerFacts.syncWanted], so a dial follows the handle: never under the initiator hold or a refused claim; a held
     * peer gets no bulk fail-cooldown, so after a fast fail drops its handle this re-arm finds it again, paced by the
     * connect backoff, the re-arm cooldown and the episode cap). The handle goes on `onServiceLost`, the firmware's match
     * expiry, and subscribe never re-fires `onServiceDiscovered` for a peer whose SSI digest did not move, so with digests
     * converged only a re-arm finds it again. Kept apart from every digest-pure site (the watchdog's owed clock, the ICM
     * relight, the fast tick): a held call's link is no outage to heal. The transport bounds it with the re-arm cooldown,
     * the off-screen latch and a per-hold-episode cap ([PeerFacts.held]).
     */
    fun heldRediscovery(facts: List<PeerFacts>): List<String> =
        facts
            .filter { it.initiator && !it.linked && !it.discovered && it.held && it.fresh && it.syncWanted }
            .map { it.nodeId }

    /** Re-arm subscribe to relight ICM as a responder: a smaller-side (responder) peer is digest-owed. */
    fun needsIcmRelight(facts: List<PeerFacts>): Boolean = facts.any { !it.initiator && !it.linked && it.digestWanted }

    /** Fast-tick cadence gate (`rediscoverDelayMs`): any initiator peer is digest-owed (no `!linked` gate — faithful). */
    fun anyInitiatorDigestOwed(facts: List<PeerFacts>): Boolean = facts.any { it.initiator && it.digestWanted }

    // --- admission / teardown sites: BULK-AWARE ---

    /** An NDP is worth bringing up: an unlinked initiator peer is sync-wanted (bulk or digest). */
    fun initiateOwed(facts: List<PeerFacts>): Boolean = facts.any { it.initiator && !it.linked && it.syncWanted }

    /** [initiateOwed] restricted to coordination-plane-reachable peers — the gate for the expensive session cycle. */
    fun initiateOwedToReachable(facts: List<PeerFacts>): Boolean =
        facts.any { it.initiator && !it.linked && it.syncWanted && it.lingerReachable }
}
