package app.getknit.knit.mesh

import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.KeyReqContent
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope

/**
 * Demand-driven recovery of a peer's public key (i.e. its profile) over the mesh. The mesh floods a
 * profile once on connect/edit and relays it under a one-shot, [SeenSet]-deduped id, so a node that
 * joined late — or is simply more than one hop from the originator — can permanently miss it and then
 * drop every frame that peer floods with `NO_SENDER_KEY` (see `MeshManager.verifyInbound`). This closes
 * that gap: a node that drops a frame for a missing key asks its neighbors for it ([want]); a neighbor
 * that holds the peer's profile re-serves it, and one that doesn't recurses the request and forwards the
 * profile on once it arrives ([onRequest] / [onProfilePinned]). The profile therefore walks hop-by-hop
 * to any requester using only direct-neighbor sends — deliberately the same point-to-point recursion as
 * [BlobExchange], NOT another flood, so recovery never re-introduces the flood-timing fragility that
 * caused the gap in the first place.
 *
 * The request is **signed** and `relay = false`: signed so a responder authenticates it against the
 * requester's pinned key (always present — direct neighbors exchange profiles on connect) and can ignore
 * unknown askers; point-to-point so it never floods (which would also have a verify-bootstrap
 * problem at relays that lack the requester's key). The *response* needs no signing or new type — the
 * peer's cached, originator-signed [FrameType.PROFILE] frame is replayed verbatim ([signed]/[sig]
 * byte-for-byte), and the existing profile path self-certifies it on pin (the nodeId must derive to the
 * advertised key), exactly as content-addressing secures a [BlobExchange] reply.
 *
 * The bookkeeping is keyed by **unauthenticated** senderIds — [want] is called from the `NO_SENDER_KEY`
 * drop path with a not-yet-pinned (so unverified) sender id — so, like [PendingInbound], it is **bounded**:
 * [missing] and [wanters] are capped (oldest-first eviction) and [missing] is TTL-swept ([sweepExpired]);
 * an outbound batch is chunked ([maxIdsPerReq]) so it can never exceed the link's payload ceiling and crash
 * the writer; and an inbound request's id list is capped ([maxRequestIds]) so it can't drive unbounded
 * recursion/growth. A peer flooding forged sender ids therefore costs bounded memory and work.
 *
 * The cache is the hot layer over [storedProfile], the signed frame each pin came from, kept beside the pin
 * (ADR 2026-09.g64k): a carrier must still prove the key of anyone whose frames it serves after a restart has
 * emptied the cache and custody has lost their profile to the quota or the TTL. [serveKey] is the other door
 * onto it — `ForwardSync.onDigest` hands a newcomer the key ahead of a backlog it could not otherwise read.
 *
 * The cache is bounded too (#234): at most [maxCached] proofs, least recently used out first, and an entry goes when
 * `PeerRepository.sweepCap` evicts its peer ([forget]). A miss costs one read of the pin store. A proof longer than the
 * profile cap ([maxProfileSignedBytes]) is never cached or served, from a pin or from the store: the inbound door
 * refuses such a frame, and a build before the cap may have stored one.
 *
 * **Post-quantum keys** (ADR 2026-11.d97g, the pqxdh contract §5) ride the same `keyreq` in its `pq` list, under other
 * rules. A want is derived, never remembered: [pqWants] is re-read at link-up, at heal and on the caller's 60 s tick
 * ([onPqTick]), and [PqAskPlanner] keeps only when each was seen and asked, apart from [missing] so no post-quantum want
 * evicts a profile want. It asks the author when linked, else one `CAP_PQ` neighbour, widening after the cooldown. A
 * holder answers from [storedPqKeys] only at or above the wanted version, the author for itself, within [PqAnswerGate];
 * it never forwards an ask and keeps no wanters. The post-quantum store never feeds [keyFor] / [serveKey]: the key ahead
 * of a backlog stays the profile.
 *
 * Pure (no Android/Room): the transport, identity, raw signer, clock and pin store are injected, so the
 * recursion is unit-tested with [FakeLoopTransport] (see `KeyExchangeTest`).
 */
class KeyExchange(
    private val transport: MeshTransport,
    private val selfId: suspend () -> String,
    // Raw Ed25519 over the canonical RelayEnvelope bytes — the same signer MeshManager.sign uses, injected
    // so the request authenticates like every other frame while this class stays free of the crypto stack.
    private val signRaw: (ByteArray) -> ByteArray,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newRequestId: () -> String = { FrameId.new() },
    private val metrics: MeshMetrics = MeshMetrics(),
    private val requestCooldownMs: Long = REQUEST_COOLDOWN_MS,
    // Bounds (all overridable so tests can exercise eviction with small values, like PendingInbound).
    private val missingTtlMs: Long = MISSING_TTL_MS,
    maxMissing: Int = MAX_MISSING,
    maxWanters: Int = MAX_WANTERS,
    private val maxIdsPerReq: Int = MAX_IDS_PER_REQ,
    private val maxRequestIds: Int = MAX_REQUEST_IDS,
    // The signed profile frame a pinned peer's key came from, as the pin store keeps it (`PeerRepository`), or
    // null when none is held. Read on a cache miss only; the default holds nothing, as before the store.
    private val storedProfile: suspend (nodeId: String) -> WireEnvelope? = { null },
    // The longest `signed` a profile may have (`ForwardStore.maxProfileSignedBytes`, #234): none longer is cached or served.
    private val maxProfileSignedBytes: Int = ForwardRepository.DEFAULT_MAX_PROFILE_SIGNED_BYTES,
    maxCached: Int = MAX_CACHED,
    // Post-quantum keys (ADR 2026-11.d97g, the pqxdh contract §5). Whether this phone's post-quantum is on: when off this
    // class asks for no `pqkeys` frame (it still answers from [storedPqKeys], which holds nothing when off).
    private val pqOn: () -> Boolean = { false },
    // The `pqkeys` frames wanted now, derived by the caller from the database each call (keep set, the pinned profile's
    // `CAP_PQ` and `pqv`, the held frame's version and age); never remembered here, so a restart loses nothing. Each `v` is
    // the lowest version that would end the want: the profile's `pqv` when none is held or the held one is below it, and
    // `max(pqv, held.version + 1)` when the held frame is past the 28-day age — asking `v = held.version` there would be
    // answered with the frame already held, forever, and never pin.
    private val pqWants: suspend () -> List<PqWant> = { emptyList() },
    // Whether [nodeId]'s pinned profile carries `CAP_PQ`: the neighbours a post-quantum want may be asked of.
    private val pqCapable: suspend (nodeId: String) -> Boolean = { false },
    // The newest `pqkeys` frame held for [nodeId] (our own frame for our own id), as received, with its raw version.
    private val storedPqKeys: suspend (nodeId: String) -> StoredPqKeys? = { null },
    // Whether [nodeId] is in our keep set — accepted (`AcceptanceSnapshot.acceptsPeer`) and not blocked. Its post-quantum
    // asks are bounded per asker only; everyone else's also draw on [PqAnswerGate]'s overall bucket, so a crowd of fresh
    // keys can't starve the peers we keep of our answers.
    private val acceptsPeer: suspend (nodeId: String) -> Boolean = { false },
    // Whether [nodeId]'s classical key is pinned (`PeerRepository`'s `pubKey`): a post-quantum want is asked only then, since
    // the answer verifies against that key. The default reads every want's author as pinned, as before the filter.
    private val pinned: suspend (nodeId: String) -> Boolean = { true },
    pqAskGraceMs: Long = PqAskPlanner.GRACE_MS,
    pqMaxCooldownMs: Long = PqAskPlanner.MAX_COOLDOWN_MS,
    maxPqAsks: Int = PqAskPlanner.MAX_ASKS,
    private val pqAnswers: PqAnswerGate = PqAnswerGate(),
) {
    // Guards `cache`, `missing` and `wanters` (all mutated across coroutines). A dedicated monitor, not `this`, and
    // held only for short map ops — never across a suspend send (see the send-outside-the-lock methods below).
    private val lock = Any()

    // nodeId -> the peer's verbatim signed profile frame, so we can re-serve it on request. Populated for every profile
    // we pin (onProfilePinned) and for every [storedProfile] read; in-memory, a hot layer over the pin store, which is
    // what survives a restart. Each entry took a self-certifying pin, but a pin costs a stranger only a fresh key, so the
    // layer is bounded like the rest of this class: [maxCached] entries, least recently used evicted first, a miss
    // refilled from the store, and an entry dropped with its peer's pin ([forget]). Guarded by [lock].
    private val cache =
        object : LinkedHashMap<String, WireEnvelope>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WireEnvelope>): Boolean = size > maxCached
        }

    // nodeId -> last time we broadcast a request for it (so a burst of drops for one peer sends one request,
    // not one per dropped frame). Merges the old `missing` set + `lastAskedAt` map into one structure so the
    // two can't drift and an eviction drops both atomically. Insertion-ordered so eviction is oldest-wanted-
    // first; bounded because the keys are unauthenticated sender ids. Guarded by [lock].
    private val missing =
        object : LinkedHashMap<String, Long>(64, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean = size > maxMissing
        }

    // nodeId -> neighbors awaiting that peer's profile from us (recorded when we couldn't answer and had to
    // recurse; forwarded to once the profile arrives). Mirrors BlobExchange.wanters. Key-capped oldest-first;
    // peers-per-key is naturally bounded by the direct-neighbor count. Guarded by [lock].
    private val wanters =
        object : LinkedHashMap<String, MutableSet<Peer>>(64, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableSet<Peer>>): Boolean = size > maxWanters
        }

    // The post-quantum asks: apart from [missing] and [wanters] so no number of `pqkeys` wants can evict a profile want
    // (the contract §5). Guarded by [lock].
    private val pqAsks =
        PqAskPlanner(
            cooldownMs = requestCooldownMs,
            maxCooldownMs = pqMaxCooldownMs,
            graceMs = pqAskGraceMs,
            maxAsks = maxPqAsks,
            ttlMs = missingTtlMs,
        )

    /**
     * We dropped a frame from [nodeId] because its key isn't pinned: request it from every direct neighbor,
     * unless it's us, already cached, or we've asked within the cooldown. The id is remembered as missing so
     * a later-joining neighbor is re-asked ([onNeighborAdded]) even while the cooldown holds. A blocked
     * peer's key is chased like anyone's: its frames are carried for the mesh (ADR 2026-09.bts9) and carrying
     * needs the key; the request names the peer to our neighbors and never reaches it, so nothing leaks.
     */
    suspend fun want(nodeId: String) {
        val me = selfId()
        if (nodeId == me || cached(nodeId) != null) return
        val targets = transport.neighbors.value
        if (!recordWant(nodeId, now())) return // remembered-as-missing; cooldown says don't broadcast yet
        val req = keyRequest(me, listOf(nodeId))
        targets.forEach { transport.send(req, it) } // outside the lock
        if (targets.isNotEmpty()) metrics.onKeyRequested()
    }

    /**
     * A new neighbor appeared: ask it for every key we're still missing — chunked so a big batch can't overflow — and
     * re-read the post-quantum wants, asking it first of those it may answer ([askPqKeys]).
     */
    suspend fun onNeighborAdded(peer: Peer) {
        reaskMissing(peer)
        askPqKeys(newcomer = peer.nodeId)
    }

    /**
     * The 60 s re-offer's pass over a neighbour that stayed linked: asks [peer] for every key we're still missing, as
     * [onNeighborAdded] does, and asks nothing post-quantum. The round's own [onPqTick] does that: handed a neighbour
     * linked all along, [askPqKeys] would take it for a link-up and waive the cooldown for it, and one round then asked
     * every `CAP_PQ` neighbour not yet asked at once instead of one and then [PqAskPlanner.WIDEN_FANOUT] a cooldown later
     * (the pqkeys lab, `PqKeysLabTest`). Only a link that is new waives, and for itself alone.
     */
    suspend fun reaskMissing(peer: Peer) {
        val wanted = snapshotMissing()
        if (wanted.isEmpty()) return
        val me = selfId()
        wanted.chunked(maxIdsPerReq).forEach { transport.send(keyRequest(me, it), peer) }
        metrics.onKeyRequested()
    }

    /** The 60 s tick the caller drives: re-reads the post-quantum wants and asks what is due ([askPqKeys]). */
    suspend fun onPqTick() = askPqKeys(newcomer = null)

    /**
     * Re-reads [pqWants] and sends each neighbour [PqAskPlanner.plan] picks one `keyreq` per [KeyReqContent.MAX_PQ_WANTS] of its
     * wants, `nodeIds` empty (the contract §5). Called at link-up, at heal and on the tick, never on the profile pin:
     * the planner's grace, timed from its first sight of a want, gives the 9 kB flood that came with the `pqv` its time.
     */
    private suspend fun askPqKeys(newcomer: String?) {
        if (!pqOn()) {
            synchronized(lock) { pqAsks.clear() }
            return
        }
        val me = selfId()
        // Not while the author's classical key is unpinned here: its answer would be dropped `NO_SENDER_KEY`, and the
        // re-serve after the profile lands withheld on that link for the seen window (`FrameKey`, one answer a window).
        // The pin store, never [missing]: a pinned peer lands there too (a card re-imported over a cold cache, a relayed
        // `keyreq`), and its asks would wait out a profile want's TTL. Asked once the profile pins, after a fresh grace.
        val wants = pqWants().filter { pinned(it.n) }
        val neighbours = transport.neighbors.value.map { it.nodeId }
        // A linked author is asked whatever this says; every other holder must carry the bit, or a shipped build that
        // ignores `pq` would be asked and answer nothing.
        val capable = if (wants.isEmpty()) emptySet() else neighbours.filterTo(HashSet()) { pqCapable(it) }
        val plan = synchronized(lock) { pqAsks.plan(me, wants, neighbours, capable, newcomer, now()) }
        if (plan.isEmpty()) return
        plan.forEach { (target, asked) ->
            asked.chunked(KeyReqContent.MAX_PQ_WANTS).forEach { transport.send(keyRequest(me, emptyList(), it), Peer(target)) }
        }
        metrics.onKeyRequested()
    }

    /**
     * A neighbor asked us for [nodeIds] (from [fromNodeId]): for each, serve the peer's cached profile if we
     * hold it, otherwise record the requester as a wanter and recurse the request to our own neighbors — so
     * the profile walks back hop-by-hop once a holder is found. Our own id is skipped (a neighbor asking for
     * us would already hold our profile from the connect-time push). The list is capped ([maxRequestIds]) so a
     * hostile oversized request can't drive unbounded recursion/wanters growth.
     */
    suspend fun onRequest(
        nodeIds: List<String>,
        fromNodeId: String,
    ) = onRequest(nodeIds, null, fromNodeId, proven = false)

    /**
     * A neighbor's `keyreq` with its post-quantum wants ([KeyReqContent.pq], null from a build without them): [nodeIds]
     * exactly as the two-argument form, then [answerPq].
     */
    suspend fun onRequest(
        nodeIds: List<String>,
        pq: List<PqWant>?,
        fromNodeId: String,
        // The link proved [fromNodeId] (the pqxdh contract §5, revision 12): an unproven HELLO id is only a claim (#232), so
        // its asker is a stranger to [answerPq] whatever id it claims.
        proven: Boolean = false,
    ) {
        val me = selfId()
        val peer = Peer(fromNodeId)
        nodeIds.take(maxRequestIds).forEach { nodeId ->
            if (nodeId == me) return@forEach
            val held = profileFor(nodeId)
            if (held != null) {
                serve(held, peer)
            } else {
                recordWanter(nodeId, peer)
                want(nodeId)
            }
        }
        if (!pq.isNullOrEmpty()) answerPq(pq, peer, proven)
    }

    /**
     * Answers the first [KeyReqContent.MAX_PQ_WANTS] of [pq] from [storedPqKeys] (the contract §5): the frame held for
     * `n`, byte for byte in a fresh `relay = false` wrapper, only when its raw version is `v` or more and its `signed` is
     * within [PqKeysContent.MAX_SIGNED_BYTES], and only as far as [pqAnswers] lets [peer] be served. Our own id is
     * answered like any other: the author is the one certain holder. An ask is never forwarded and nothing is
     * recorded for one we can't answer — there are no post-quantum wanters — so a `pq` list buys at most what we hold.
     */
    private suspend fun answerPq(
        pq: List<PqWant>,
        peer: Peer,
        proven: Boolean,
    ) {
        val seen = HashSet<String>()
        val kept = proven && acceptsPeer(peer.nodeId)
        val me = selfId()
        pq.take(KeyReqContent.MAX_PQ_WANTS).forEach { want ->
            if (!seen.add(want.n)) return@forEach
            // The pqxdh contract §5 (revision 10): to an asker outside our keep set we answer for our own id alone. A
            // stranger probing guessed ids would otherwise learn whose frames we keep, which is our keep set.
            if (!kept && want.n != me) return@forEach
            val held = storedPqKeys(want.n) ?: return@forEach
            if (held.version < want.v || held.frame.signed.size > PqKeysContent.MAX_SIGNED_BYTES) return@forEach
            val bytes = held.frame.signed.size + held.frame.sig.size
            // An unproven asker is budgeted and memoed apart from the id it claims (the blobs follow-up): a link claiming a kept
            // id must not drain that peer's bucket or memo its answer, delaying the real one's upgrade.
            val asker = if (proven) peer.nodeId else UNPROVEN_ASKER + peer.nodeId
            if (!synchronized(lock) { pqAnswers.admit(asker, want.n, held.version, bytes, now(), kept) }) return@forEach
            serve(held.frame, peer)
        }
    }

    /**
     * Hands [peer] the key of [nodeId] — its signed profile, point to point — if we hold one; returns whether it
     * went. [keyFor] then [sendKey].
     */
    suspend fun serveKey(
        nodeId: String,
        peer: Peer,
    ): Boolean {
        val key = keyFor(nodeId) ?: return false
        sendKey(key, peer)
        return true
    }

    /**
     * The key of [nodeId] as it would go to a peer — its signed profile in a point-to-point wrapper (`relay = false`) — or
     * null when we hold none. The digest reply's door ([ForwardSync]): a key goes ahead of a backlog its reader has no key
     * for, so nothing in it is refused and nothing waits on a request, and a paced round charges its bytes to the round
     * before it goes (the custody-carry-policy contract's §1), so it reads the key first and sends it with [sendKey].
     */
    suspend fun keyFor(nodeId: String): WireEnvelope? =
        profileFor(nodeId)?.let { WireEnvelope(relay = false, sig = it.sig, signed = it.signed) }

    /** Sends [key], one [keyFor] answered, to [peer], and counts it served. */
    suspend fun sendKey(
        key: WireEnvelope,
        peer: Peer,
    ) {
        transport.send(key, peer)
        metrics.onKeyServed()
    }

    /** [nodeId]'s signed profile: the cache, else the pin store (cached on the way out). One over the profile cap is neither. */
    private suspend fun profileFor(nodeId: String): WireEnvelope? =
        cached(nodeId) ?: storedProfile(nodeId)?.takeIf { withinCap(it) }?.also { cache(nodeId, it) }

    /**
     * Drops what the cache keeps of [nodeIds]: `PeerRepository.sweepCap` evicted their pins and the proofs beside them,
     * and a proof must not outlive its pin here. A peer pinned again is cached again by its next profile.
     */
    fun forget(nodeIds: Collection<String>) {
        if (nodeIds.isEmpty()) return
        synchronized(lock) { nodeIds.forEach { cache.remove(it) } }
    }

    /** How many proofs the cache holds now — for tests of its bound. */
    internal fun cachedCount(): Int = synchronized(lock) { cache.size }

    private fun withinCap(wire: WireEnvelope): Boolean = wire.signed.size <= maxProfileSignedBytes

    private fun cached(nodeId: String): WireEnvelope? = synchronized(lock) { cache[nodeId] }

    private fun cache(
        nodeId: String,
        wire: WireEnvelope,
    ) = synchronized(lock) { cache[nodeId] = wire }

    /**
     * A profile for [nodeId] was pinned (delivered through [wire]): cache its verbatim signed frame for
     * future requests, clear it from the missing/cooldown bookkeeping (counting a recovery if we were
     * waiting on it), and re-serve it to any neighbors that asked us for it while we couldn't answer.
     */
    suspend fun onProfilePinned(
        nodeId: String,
        wire: WireEnvelope,
    ) {
        // The door refuses a profile over the cap before it is pinned (#234); a caller that skipped it caches nothing.
        if (!withinCap(wire)) return
        cache(nodeId, wire)
        if (clearMissing(nodeId)) metrics.onKeyRecovered() // one removal covers the merged missing + lastAskedAt
        val waiting = removeWanters(nodeId) ?: return // detached set — safe to iterate outside the lock
        waiting.forEach { serve(wire, it) }
    }

    /**
     * [nodeId]'s `pqkeys` frame at [version] was pinned: the asks for it at or below [version] end, and a recovery is
     * counted if one had gone out. A want above [version] (a newer `pqv` already pinned) keeps being asked.
     */
    fun onPqKeysPinned(
        nodeId: String,
        version: Long,
    ) {
        if (synchronized(lock) { pqAsks.onPinned(nodeId, version) }) metrics.onKeyRecovered()
    }

    /**
     * Re-ask all neighbors for every profile still missing (a heartbeat/heal hook; cooldown-exempt, chunked), and
     * re-read the post-quantum wants ([askPqKeys], which keeps its own cooldown).
     */
    suspend fun retryMissing() {
        val wanted = snapshotMissing()
        val targets = transport.neighbors.value
        if (wanted.isNotEmpty() && targets.isNotEmpty()) {
            val me = selfId()
            val reqs = wanted.chunked(maxIdsPerReq).map { keyRequest(me, it) }
            targets.forEach { n -> reqs.forEach { transport.send(it, n) } }
            metrics.onKeyRequested()
        }
        askPqKeys(newcomer = null)
    }

    /** Drops missing entries whose last-asked time has aged past the TTL (a heal-hook hygiene sweep; the cap,
     *  not this, is the security bound). An actively-dropping sender refreshes its entry every cooldown and so
     *  is retained; a sender that goes quiet ages out. Post-quantum asks the want set stopped naming go too.
     *  Returns the number reclaimed. */
    fun sweepExpired(): Int =
        synchronized(lock) {
            val nowMs = now()
            val cutoff = nowMs - missingTtlMs
            val iterator = missing.values.iterator()
            var removed = 0
            while (iterator.hasNext()) {
                if (iterator.next() < cutoff) {
                    iterator.remove()
                    removed++
                }
            }
            removed + pqAsks.sweep(nowMs)
        }

    /** How many post-quantum asks are held now — for tests of their bound. */
    internal fun pqAskCount(): Int = synchronized(lock) { pqAsks.size }

    // --- Guarded bookkeeping (short, non-suspend; the suspend methods above send outside these) ---

    /** Records that we want [nodeId] (insert/refresh + oldest-first eviction) and returns whether to broadcast
     *  now: false while a prior ask is still within the cooldown. Atomic check-then-stamp, so two concurrent
     *  wants for one id emit exactly one request. */
    private fun recordWant(
        nodeId: String,
        nowMs: Long,
    ): Boolean =
        synchronized(lock) {
            val last = missing[nodeId]
            if (last != null && nowMs - last < requestCooldownMs) return@synchronized false
            missing[nodeId] = nowMs // put on an existing key updates the value but keeps insertion order
            true
        }

    /** Oldest-wanted-first snapshot of the missing ids, copied under the lock so callers iterate safely. */
    private fun snapshotMissing(): List<String> = synchronized(lock) { missing.keys.toList() }

    /** Removes [nodeId] from the missing/cooldown bookkeeping; true if it was present (i.e. a recovery). */
    private fun clearMissing(nodeId: String): Boolean = synchronized(lock) { missing.remove(nodeId) != null }

    /** Records [peer] as awaiting [nodeId]'s profile (new-key insert fires the oldest-first key-cap eviction). */
    private fun recordWanter(
        nodeId: String,
        peer: Peer,
    ) = synchronized(lock) { wanters.getOrPut(nodeId) { HashSet() }.add(peer) }

    /** Detaches and returns the peers awaiting [nodeId] (a fresh set, so it's safe to iterate unlocked). */
    private fun removeWanters(nodeId: String): Set<Peer>? = synchronized(lock) { wanters.remove(nodeId) }

    /** Replays a cached profile to [peer] in a fresh `relay = false` wrapper (signed bytes pass verbatim). */
    private suspend fun serve(
        profile: WireEnvelope,
        peer: Peer,
    ) {
        transport.send(WireEnvelope(relay = false, sig = profile.sig, signed = profile.signed), peer)
        metrics.onKeyServed()
    }

    /**
     * A signed, point-to-point key request for [nodeIds]: `relay = false` so [MeshRouter] never floods it
     * (it propagates hop-by-hop via [onRequest]), signed over the canonical envelope so a responder can
     * verify it against our pinned key — exactly the path every other signed frame takes.
     */
    private fun keyRequest(
        me: String,
        nodeIds: List<String>,
        pq: List<PqWant>? = null,
    ): WireEnvelope {
        val env =
            RelayEnvelope(
                type = FrameType.KEY_REQ,
                id = newRequestId(),
                senderId = me,
                payload = WireCodec.encodePayload(KeyReqContent(nodeIds, pq)),
            )
        val signed = WireCodec.encodeEnvelope(env)
        return WireEnvelope(relay = false, sig = signRaw(signed), signed = signed)
    }

    private companion object {
        /** The prefix that keys an unproven asker apart in [PqAnswerGate]: never a node id's first character. */
        const val UNPROVEN_ASKER = "?"

        /**
         * Min gap between broadcasts of a request for the same peer, so a flood of drops sends one ask. The post-quantum
         * asks keep it as their first cooldown (the pqxdh contract §5), so it is [PqAskPlanner.FIRST_COOLDOWN_MS].
         */
        const val REQUEST_COOLDOWN_MS = PqAskPlanner.FIRST_COOLDOWN_MS

        /** A stale (never-refreshed) want ages out of [missing] after this — hygiene, not the bound (the cap is).
         *  Long enough not to reclaim an in-progress recovery (re-asked on every re-offer / 15-min heal). */
        const val MISSING_TTL_MS = 30 * 60_000L

        /** Cap on distinct outstanding wants — the security bound on unauthenticated-senderId growth. Profiles
         *  flood on connect, so this only holds the late-join/multi-hop gap; 256 is ~10x a dense neighborhood. */
        const val MAX_MISSING = 256

        /** Cap on distinct nodeIds we're relaying recovery for (same scale/rationale as [MAX_MISSING]). */
        const val MAX_WANTERS = 256

        /** Max ids per outbound keyreq. A nodeId is ~8 chars (~9 B CBOR), so 128 ids ≈ ~1.2 KB — far under the
         *  link's 512 KiB payload ceiling, keeping a batch small even if [MAX_MISSING] is later raised. */
        const val MAX_IDS_PER_REQ = 128

        /** Max ids processed from one inbound request — aligned with [MAX_IDS_PER_REQ] so a well-behaved peer's
         *  full chunk is served, while a hostile oversized list is truncated (bounds recursion + wanters growth). */
        const val MAX_REQUEST_IDS = 128

        /** Cap on cached proofs of key: the peers a busy carrier serves keys for, many times over; a miss reads the store. */
        const val MAX_CACHED = 1_024
    }
}

/** A `pqkeys` frame as held to serve: the [frame] as received (its original `sig` and `signed`) and its raw [version]. */
class StoredPqKeys(
    val frame: WireEnvelope,
    val version: Long,
)

/**
 * Who a post-quantum want is asked of, and when (ADR 2026-11.d97g, the pqxdh contract §5). Pure and unsynchronized:
 * [KeyExchange] holds its lock around every call and sends outside it.
 *
 * The want set is the caller's, re-read each pass; this keeps only what the database can't say — when a want was first
 * seen, when it was last asked and of whom — one entry per node id and wanted version, bounded by [maxAsks], and drops an
 * entry the want set stops naming. Nothing here is an input from a peer: the wants come from our own pins.
 *
 * - **Grace.** A want is first asked [graceMs] after this planner first saw it, never on the pass that found it: the
 *   `pqv` that raised it was pinned from a profile that flooded beside a 9 kB `pqkeys` frame, which usually lands.
 * - **Who.** The author alone when it is a direct neighbour, the one certain holder, for its first [AUTHOR_ALONE_ASKS]
 *   asks. The author may still not answer — it hasn't accepted us and a crowd drained its overall answer bucket, or it
 *   is busy — so after those the `CAP_PQ` neighbours join it, widening as below. Unlinked, one neighbour whose pinned
 *   profile carries `CAP_PQ` — chosen by a hash of (us, the author, the neighbour), so the askers around one holder
 *   don't all pick the same one — and from the second ask on, [WIDEN_FANOUT] neighbours not yet asked this round. A
 *   `keyreq` has no negative answer, so the cooldown is the grace that widens: a holder answers at once or not at all.
 *   With every candidate asked, the round starts over (one may have pinned the frame from the flood since). The asked
 *   set is pruned only then (and capped at [MAX_ASKED]), so a neighbour asked this round stays asked across a link that
 *   drops and returns.
 * - **When.** [cooldownMs] after the first ask, doubling to [maxCooldownMs], so a want no neighbour can answer costs
 *   one small `keyreq` per heal period. A link-up waives the cooldown for the newcomer alone, when it is a candidate
 *   not yet asked this round: a link replaced or flapping under the same node id was asked and waives nothing.
 * - **The cap.** Past [maxAsks] distinct wants, the ones already held keep their places ahead of new ones, so a want set
 *   whose order moves between passes can't churn the table or restart a grace.
 */
internal class PqAskPlanner(
    private val cooldownMs: Long,
    private val maxCooldownMs: Long,
    private val graceMs: Long,
    private val maxAsks: Int,
    private val ttlMs: Long,
) {
    private class Ask(
        val version: Long,
        val firstSeenAt: Long,
    ) {
        var seenAt = firstSeenAt
        var lastAskedAt = NEVER
        var asks = 0
        var cooldown = 0L
        var authorAsks = 0

        // The candidates asked this round, oldest first: cleared when the round restarts, at most [MAX_ASKED].
        val asked = LinkedHashSet<String>()
    }

    // node id -> its ask. Only ids the latest want set named, at most [maxAsks] of them.
    private val asks = LinkedHashMap<String, Ask>()

    val size: Int get() = asks.size

    fun clear() = asks.clear()

    /**
     * The `keyreq`s due now, as neighbour -> the wants to ask it. [wants] is the whole current want set (our own id is
     * never wanted); [neighbours] our direct neighbours; [capable] those whose pinned profile carries `CAP_PQ`;
     * [newcomer] the neighbour whose link-up called this, if one did.
     */
    fun plan(
        me: String,
        wants: List<PqWant>,
        neighbours: List<String>,
        capable: Set<String>,
        newcomer: String?,
        nowMs: Long,
    ): Map<String, List<PqWant>> {
        val current = distinctWants(me, wants)
        asks.keys.retainAll(current.keys)
        val linked = neighbours.toSet()
        val out = LinkedHashMap<String, MutableList<PqWant>>()
        current.forEach { (n, v) ->
            val ask = asks[n]?.takeIf { it.version == v } ?: Ask(v, nowMs).also { asks[n] = it }
            ask.seenAt = nowMs
            if (nowMs - ask.firstSeenAt < graceMs) return@forEach
            val targets = targetsOf(me, n, ask, n in linked, capable, newcomer, nowMs)
            if (targets.isEmpty()) return@forEach
            ask.lastAskedAt = nowMs
            ask.asks++
            ask.cooldown = if (ask.asks == 1) cooldownMs else minOf(ask.cooldown * 2, maxCooldownMs)
            if (n in targets) ask.authorAsks++
            ask.asked += targets
            while (ask.asked.size > MAX_ASKED) ask.asked.remove(ask.asked.first())
            targets.forEach { out.getOrPut(it) { ArrayList() } += PqWant(n, v) }
        }
        return out
    }

    /**
     * [wants] by node id, the highest version of each, our own id left out, at most [maxAsks] ids: past the cap the ids
     * already held come first, then new ones in the caller's order.
     */
    private fun distinctWants(
        me: String,
        wants: List<PqWant>,
    ): Map<String, Long> {
        val all = LinkedHashMap<String, Long>()
        wants.forEach { want ->
            if (want.n != me) all[want.n] = maxOf(all[want.n] ?: want.v, want.v)
        }
        if (all.size <= maxAsks) return all
        val kept = all.keys.filter { it in asks } + all.keys.filter { it !in asks }
        return kept.take(maxAsks).associateWithTo(LinkedHashMap()) { all.getValue(it) }
    }

    @Suppress("LongParameterList") // one pass's inputs, read once by plan
    private fun targetsOf(
        me: String,
        n: String,
        ask: Ask,
        authorLinked: Boolean,
        capable: Set<String>,
        newcomer: String?,
        nowMs: Long,
    ): List<String> {
        val authorAlone = authorLinked && ask.authorAsks < AUTHOR_ALONE_ASKS
        val holders = if (authorAlone) emptyList() else capable.filter { it != n }.sortedBy { "$me/$n/$it".hashCode() }
        val pool = if (authorLinked) listOf(n) + holders else holders
        if (pool.isEmpty()) return emptyList()
        val fresh = pool.filter { it !in ask.asked }
        val due = ask.lastAskedAt == NEVER || nowMs - ask.lastAskedAt >= ask.cooldown
        if (!due) return if (newcomer != null && newcomer in fresh) listOf(newcomer) else emptyList()
        val round =
            fresh.ifEmpty {
                ask.asked.clear()
                pool
            }
        val ordered = if (newcomer != null && newcomer in round) listOf(newcomer) + (round - newcomer) else round
        return ordered.take(if (ask.asks == 0 || authorAlone) 1 else WIDEN_FANOUT)
    }

    /** [n]'s frame at [version] was pinned: its ask ends if it wanted no more; true when one had gone out. */
    fun onPinned(
        n: String,
        version: Long,
    ): Boolean {
        val ask = asks[n] ?: return false
        if (ask.version > version) return false
        asks.remove(n)
        return ask.asks > 0
    }

    /** Drops the asks no pass has seen in [ttlMs] (post-quantum off, or the passes stopped); returns how many. */
    fun sweep(nowMs: Long): Int {
        val before = asks.size
        asks.values.removeAll { nowMs - it.seenAt > ttlMs }
        return before - asks.size
    }

    internal companion object {
        private const val NEVER = Long.MIN_VALUE

        /** From first sight of a want to its first ask: one tick, time for the `pqkeys` flood beside the `pqv`. */
        const val GRACE_MS = 60_000L

        /**
         * A want's first cooldown, doubling from its second ask: the profile want's own (`KeyExchange`'s request cooldown, the
         * pqxdh contract §5's "existing cooldown"). The planner takes it as `cooldownMs`; this names the default.
         */
        const val FIRST_COOLDOWN_MS = 30_000L

        /** The cooldown's ceiling: an unanswerable want is asked once per heal period (`MeshManager`'s 15 min). */
        const val MAX_COOLDOWN_MS = 15 * 60_000L

        /** The most wants held: a keep set's `CAP_PQ` peers, many times over. Apart from the profile's 256. */
        const val MAX_ASKS = 256

        /** Neighbours asked at once from a want's second ask on. */
        const val WIDEN_FANOUT = 2

        /** Asks a linked author gets alone before the `CAP_PQ` neighbours join it. */
        const val AUTHOR_ALONE_ASKS = 2

        /** Candidates remembered as asked this round, per want: a neighbourhood many times over. */
        const val MAX_ASKED = 32
    }
}

/**
 * What a post-quantum answer may cost us (the pqxdh contract §5's budget; iOS's `KeyAnswerBudget` is the counterpart, with
 * its own numbers). A `keyreq`'s 32 wants could otherwise buy ~300 kB of `pqkeys` frames, as often as the asker likes.
 * Unsynchronized: [KeyExchange] holds its lock around [admit].
 *
 * - **Per asker,** a bucket of [burstBytes] refilled over [refillWindowMs]: an honest peer gets eight ~9 kB frames at
 *   once after an upgrade burst, and one about every 75 s after (the authors answer for themselves too).
 * - **Overall,** a bucket of [globalBurstBytes] on the same refill for askers outside our keep set, because an asker is
 *   authenticated but a fresh key is free: a crowd of identities buys no more than four honest askers' worth. A peer we
 *   keep never draws on it, so the crowd can't starve it of our answers; its own bucket bounds it.
 * - **A serve memo** of (asker, author, version) for [memoMs], shorter than an asker's first cooldown: it only folds a
 *   burst of duplicate asks into one answer. A written answer is not a received one, so the asker's re-ask after its
 *   cooldown is served again, within its bucket.
 *
 * The buckets and the memo are bounded ([maxPeers], [maxMemo]); the least recently active asker's bucket goes first, which
 * only refills it.
 */
@Suppress("LongParameterList") // each a bound tests shrink
class PqAnswerGate(
    private val burstBytes: Long = BURST_BYTES,
    private val globalBurstBytes: Long = GLOBAL_BURST_BYTES,
    private val refillWindowMs: Long = REFILL_WINDOW_MS,
    private val memoMs: Long = MEMO_MS,
    maxPeers: Int = MAX_PEERS,
    maxMemo: Int = MAX_MEMO,
) {
    private class Bucket(
        var balance: Long,
        var at: Long,
    )

    private val buckets =
        object : LinkedHashMap<String, Bucket>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bucket>): Boolean = size > maxPeers
        }

    private var global: Bucket? = null

    private val memo =
        object : LinkedHashMap<String, Long>(64, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean = size > maxMemo
        }

    /**
     * Whether [asker] may be sent [author]'s frame at [version], [bytes] long, at [nowMs]; charges and memos it if so. A
     * [kept] asker, one in our keep set, is charged its own bucket alone.
     */
    @Suppress("LongParameterList") // one answer's facts
    fun admit(
        asker: String,
        author: String,
        version: Long,
        bytes: Int,
        nowMs: Long,
        kept: Boolean = false,
    ): Boolean {
        val key = "$asker\u0000$author\u0000$version"
        memo[key]?.let { if (nowMs - it < memoMs) return false }
        val own = buckets.getOrPut(asker) { Bucket(burstBytes, nowMs) }.also { refill(it, burstBytes, nowMs) }
        val all = (global ?: Bucket(globalBurstBytes, nowMs).also { global = it }).also { refill(it, globalBurstBytes, nowMs) }
        if (own.balance < bytes || (!kept && all.balance < bytes)) return false
        own.balance -= bytes
        if (!kept) all.balance -= bytes
        memo.remove(key)
        memo[key] = nowMs
        return true
    }

    private fun refill(
        bucket: Bucket,
        burst: Long,
        nowMs: Long,
    ) {
        val elapsed = (nowMs - bucket.at).coerceIn(0L, refillWindowMs)
        bucket.balance = minOf(burst, bucket.balance + elapsed * burst / refillWindowMs)
        bucket.at = nowMs
    }

    internal companion object {
        /** Eight ~9 kB `pqkeys` frames to one asker at once. */
        const val BURST_BYTES = 73_728L

        /** Thirty-two frames overall at once: four askers' bursts. */
        const val GLOBAL_BURST_BYTES = 294_912L

        /** An empty bucket is full again after this. */
        const val REFILL_WINDOW_MS = 10 * 60_000L

        /** One frame is not re-sent to one asker inside this: under the asker's first cooldown (`REQUEST_COOLDOWN_MS`, 30 s). */
        const val MEMO_MS = 25_000L

        /** Askers whose buckets are remembered. */
        const val MAX_PEERS = 256

        /** (asker, frame) pairs remembered. */
        const val MAX_MEMO = 1_024
    }
}
