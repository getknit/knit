package app.getknit.knit.mesh

import app.getknit.knit.BuildConfig
import app.getknit.knit.mesh.protocol.DEFAULT_TTL
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.ScopeSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.random.Random

/**
 * Transport-agnostic mesh logic: deduplicates incoming frames, delivers new ones locally, and floods
 * them onward bounded by the frame's TTL.
 *
 * Rather than rebroadcasting immediately (blind flooding, which storms a dense cluster with O(n²)
 * redundant sends), a first-seen frame's relay is scheduled after a small random [jitter] delay. If,
 * during that window, the same frame is overheard from enough neighbors ([suppressThreshold]) — i.e.
 * a neighbor already relayed it — the pending relay is cancelled. This counter-based suppression cuts
 * redundant traffic in dense meshes while still relaying reliably in sparse ones (where no duplicate
 * is overheard). Locally-originated frames bypass this and send immediately. A group walkie frame ([ONE_HOP_TYPES])
 * is never suppressed, only narrowed to the neighbours not yet heard sending it (see [countOverheard]), and is still
 * relayed when a neighbour's relay of it reaches us before the originator's own copy (see [relayLateOneHop]).
 *
 * A point-to-point frame (`relay = false`) is never flooded, but it is not necessarily finished either: if it
 * is addressed to a peer this node holds a live link to, [handOn] takes it that one hop.
 *
 * Kept free of Android/Room/transport dependencies so it can be unit-tested with a fake transport.
 */
class MeshRouter(
    private val transport: MeshTransport,
    private val scope: CoroutineScope,
    private val seen: SeenSet = SeenSet(),
    private val metrics: MeshMetrics = MeshMetrics(),
    private val jitterWindowMs: Long = DEFAULT_JITTER_WINDOW_MS,
    private val suppressThreshold: Int = DEFAULT_SUPPRESS_THRESHOLD,
    private val jitter: () -> Long = { Random.nextLong(jitterWindowMs) },
    private val budget: IngressBudget = IngressBudget(),
    // The group walkie's frames, metered per link apart from room posts (ADR 2026-11.ry36): a flood of one never spends
    // the other's tokens.
    private val walkieBudget: IngressBudget = IngressBudget.groupWalkie(),
    // The same types cast through a spool (ADR 2026-12.f92p), metered per (spool, sender) in a meter of their own: a
    // cast's signature is checked before the spool delivers it, so its sender is no claim, and spool keys never push a
    // radio link's bucket out of [walkieBudget].
    private val castWalkieBudget: IngressBudget = IngressBudget.groupWalkie(),
    // A send on someone else's behalf that actually went somewhere: the frame and the peers it was sent to —
    // the flood's relay fan-out, and [handOn]'s last hop to a point-to-point frame's addressee. The router
    // reports the fact and nothing else — whether it counts as this phone helping anyone is `ContributionLedger`'s
    // call. Not invoked for a relay that fired with no neighbor to send to. Defaulted to a no-op so the tests
    // that bind `onDeliver` as a trailing lambda are untouched; keep it before `onDeliver` for that reason.
    private val onRelayed: suspend (envelope: RelayEnvelope, to: Set<String>) -> Unit = { _, _ -> },
    // Whether a copy of an id under a reopen guard ([SeenSet.guardFor], #347) is signed by its sender, checked with no
    // side effect (`InboundPipeline.signedBySender`): only such a copy is delivered while the guard stands. Fails closed,
    // so a rig with no pipeline drops every guarded copy. Before `onDeliver`, like `onRelayed`.
    private val verifyReopened: suspend (wire: WireEnvelope, envelope: RelayEnvelope) -> Boolean = { _, _ -> false },
    // A copy the dedup took for one already seen, handed on without waiting (`MeshManager.queueSeenCopy`, then
    // `InboundPipeline.checkSeenCopy`): answering a sealed-again DM (the session-set contract §4, revision 66) needs the
    // ratchet's word on it. Never re-delivered or relayed here, and nothing is awaited on this path. Must not throw. False
    // when the copy was one to hand on and the hand-off failed (the queue full): [handleInbound] tells its caller, so a
    // source that can bring the copy again does (§4: every route reaches the test).
    private val onDuplicate: (wire: WireEnvelope, envelope: RelayEnvelope, fromNodeId: String, kind: TransportKind) -> Boolean =
        { _, _, _, _ -> true },
    // Whether a [ONE_HOP_TYPES] frame (a group walkie beacon or chunk) is signed by its sender under a key this phone has
    // pinned, checked with no side effect (`InboundPipeline.verifiesOneHop`) before it is scheduled for relay: one that is
    // not is still delivered (the pipeline judges it) and never relayed, so a stranger minting ids cannot spend an honest
    // relay's walkie budget at every phone downstream (the security design pass of 2026-11-26). Fails closed, so a rig
    // with no pipeline relays no one-hop frame. Before `onDeliver`, like `onRelayed`.
    private val verifyOneHop: suspend (wire: WireEnvelope, envelope: RelayEnvelope) -> Boolean = { _, _ -> false },
    // A [ONE_HOP_TYPES] frame whose first copy here was a spool's cast (ADR 2026-12.f92p): the first copy of it to come
    // off a radio and verify, handed over as a first copy would have been to what reads the radios' first copies alone —
    // the walkie's radio-path evidence and the call's Wi-Fi Direct lane uplink. Its relay is this router's own
    // ([relayLateOneHop]). Before `onDeliver`, like `onRelayed`.
    private val onRadioAfterCast: suspend (
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean,
    ) -> Unit = { _, _, _, _, _ -> },
    // [onLink]: the frame came in on a link, so [fromNodeId] is that link's peer ([InboundFrame.onLink], ADR 2026-11.264w).
    // [proven]: that link proved it ([InboundFrame.proven]), which custody's carry ledger alone reads.
    private val onDeliver: suspend (
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean,
        proven: Boolean,
    ) -> Unit,
) {
    /**
     * A relay scheduled but not yet fired. [relayed] is the hop-incremented wrapper (its signed blob +
     * signature are forwarded verbatim); [heardFrom] is every neighbor we've heard this frame id from
     * (all excluded from the eventual relay — split horizon across every source, not just the first) and
     * its size is the overhear count the suppression threshold is judged on; [job] is the delay-then-send
     * coroutine. A spool never enters [heardFrom], as the first copy or a duplicate: it is not a radio
     * neighbor, and counting it let the radio copy that followed a relay's delivery cancel the relay (#84).
     */
    private class PendingRelay(
        val relayed: WireEnvelope,
        // The decoded envelope, held by reference for the `onRelayed` report — nothing is re-encoded from it.
        val envelope: RelayEnvelope,
        val heardFrom: MutableSet<String>,
        var job: Job? = null,
    )

    // Relays awaiting their jitter window, keyed by frame id. Guarded by [pendingLock] so count/fire/
    // cancel stay race-free under the multi-threaded production dispatcher.
    private val pending = mutableMapOf<String, PendingRelay>()
    private val pendingLock = Mutex()

    // [ONE_HOP_TYPES] ids whose first copy here had spent its hop, so no relay was scheduled, with every neighbour heard
    // sending one since: the originator's own copy, if it comes after, is relayed then ([relayLateOneHop]). The newest
    // [ONE_HOP_SPENT_MAX], in arrival order. Guarded by [pendingLock].
    private val spentOneHop =
        object : LinkedHashMap<String, SpentOneHop>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SpentOneHop>?): Boolean = size > ONE_HOP_SPENT_MAX
        }

    // [ONE_HOP_TYPES] ids a spool cast here first (ADR 2026-12.f92p), whose radio copy is owed the relay and a first copy's
    // work ([noteCastFirst]): a memo of their own, the newest [ONE_HOP_CAST_MAX], so a member's casts never push a
    // link-spent entry out of [spentOneHop] (the security review of 2026-12-03). Guarded by [pendingLock].
    private val castFirstOneHop =
        object : LinkedHashMap<String, SpentOneHop>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SpentOneHop>?): Boolean = size > ONE_HOP_CAST_MAX
        }

    // Under [pendingLock]: [id]'s late-relay entry, a link-spent one or a cast-first one.
    private fun lateEntry(id: String): SpentOneHop? = spentOneHop[id] ?: castFirstOneHop[id]

    // Under [pendingLock]: takes [id]'s late-relay entry out of whichever memo holds it.
    private fun takeLateEntry(id: String): SpentOneHop? = spentOneHop.remove(id) ?: castFirstOneHop.remove(id)

    // One [spentOneHop] entry: the link peers heard sending the frame, and how many copies with a hop left failed to verify.
    // [byCast]: its first copy was a spool's cast, so a radio copy is owed a first copy's work ([onRadioAfterCast]) until
    // [radioTaken]; [failedVerifies] then counts every radio copy that failed, spent or not.
    private class SpentOneHop(
        val heard: MutableSet<String>,
        var failedVerifies: Int = 0,
        val byCast: Boolean = false,
        var radioTaken: Boolean = false,
    )

    /**
     * Test seam: told of each transport frame once [handleInbound] has returned for it. `mesh/lab` counts a frame handled
     * here on a node whose planes a composite merges, where the plane's own `emit` returns at the merge's channel, long
     * before the frame is handled. Null in production.
     */
    @Volatile
    internal var onHandled: ((InboundFrame) -> Unit)? = null

    /** Begins consuming inbound frames from the transport. */
    fun start() {
        scope.launch {
            // Deliberately not destructured: a positional destructuring silently drops any component past
            // the ones named, and the frame's kind (the plane it arrived on) would read as Other for every frame.
            transport.inbound.collect { frame ->
                handleInbound(frame.wire, frame.envelope, frame.fromNodeId, frame.kind, frame.onLink, frame.proven, frame.link)
                onHandled?.invoke(frame)
            }
        }
    }

    /**
     * Processes one inbound frame: deliver+schedule if new, else count it toward overhear suppression.
     * [kind] is the radio the frame arrived over, handed to [onDeliver] for the delivery-plane record and the
     * indirect-reach tracker only — dedup, relay scheduling and split horizon never read it. Defaulted so a source with no radio (the
     * Internet plane's `ScopeSync` bridge) calls the three-argument form. [onLink] is [InboundFrame.onLink], handed on to
     * [onDeliver] alone (the unsigned blob control is acted on only from its sender's own link, ADR 2026-11.264w); false
     * for every source that is not a link. [proven] is [InboundFrame.proven], handed on to [onDeliver] alone. [link] is
     * [InboundFrame.link], the delivering link's token, read only for a direct link's signal ([LinkSignalLane]).
     *
     * Returns true only when this copy was admitted and [onDeliver] ran it to the end; false for a duplicate, a refusal,
     * or a copy under a reopen guard (delivered or not, it is not this call's to vouch for). The spool reads it (ADR
     * 2026-11.p76f): a copy the dedup dropped says nothing about whether the frame under its id was ever opened, since the
     * copy that won may have been another sender's junk under the same cleartext id, or may still be decrypting.
     */
    @Suppress("LongParameterList", "CyclomaticComplexMethod") // the frame and each fact about how it arrived
    suspend fun handleInbound(
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind = TransportKind.Other,
        onLink: Boolean = false,
        proven: Boolean = false,
        link: Any? = null,
        // Called when this copy was a duplicate whose hand-off to the sealed-again test failed ([onDuplicate] false): the
        // spool holds such a copy back and pulls it again rather than accounting it (the session-set contract §4, "every
        // route reaches the test"). Null for the radios: custody folds the id, so no neighbour re-serves the copy, and only
        // the sender's own re-seal schedule (dmgw's second pass) brings another.
        onUntested: (() -> Unit)? = null,
    ): Boolean {
        // Before the dedup, the meter and the verify: Android's database drops a leading U+FEFF from every id it binds,
        // so a twin under "\uFEFF" + X would pass the in-memory SeenSet and then take X's custody and message rows
        // (#178). Not marked seen, never relayed.
        if (!FrameId.admits(envelope)) {
            metrics.onDropped(DropReason.NONCANONICAL_ID)
            return false
        }
        // Debug builds only (a bridge trial): a call frame from a link peer this phone plays out of range of.
        if (deafTo(envelope, fromNodeId)) return false
        // A direct link's signal comes by a spool's sig or its author's own sealed radio link, and by nothing else
        // (docs/DIRECT_LINKS.md L-2-8). A copy by any other way is dropped here, ahead of the reopen guard, the meter and the
        // mark: both lanes carry one seal under one id, so a stray that marked it would cost the honest copy behind it.
        if (envelope.type == FrameType.LINK &&
            LinkSignalLane.of(wire, envelope, fromNodeId, kind, onLink, sealed = transport.radioLinkSealed(link)) == null
        ) {
            metrics.onDropped(DropReason.LINK_NOT_FROM_LINK)
            return false
        }
        // A reopened id stays unmarked until a copy of it opens (#347): ahead of the meter and the mark, a guarded copy is
        // delivered or dropped here and never marked, relayed or counted as an overhear. False when the guard ended while
        // this copy waited for its turn: it then takes the path below like any other.
        if (seen.guardFor(envelope.id) != null && handleGuarded(wire, envelope, fromNodeId, kind, onLink, proven)) return false
        // The ingress meter sits between the dedup *check* and the dedup *add*: a duplicate is never metered
        // (it is evidence of propagation, not a cost — see countOverheard), and a refused frame is never
        // marked seen, so the custody re-serve can bring it through later. The gap between the two lets the
        // same first-seen frame arriving over two links at once spend two tokens; harmless.
        if (!seen.contains(envelope.id) && (refuses(budget, envelope, fromNodeId) || refusesWalkie(envelope, fromNodeId))) {
            metrics.onDropped(DropReason.INGRESS_REFUSED)
            return false
        }
        if (!seen.add(envelope.id)) {
            // Duplicate: never re-deliver or start a second relay, but it IS evidence the frame is
            // already propagating — count it against any relay we still have pending. A copy off a spool
            // is not that evidence: it says a relay holds the frame, not that any radio neighbour of ours
            // heard it, and it is routinely our own push echoed back. Once the DM scope derived on the
            // session's confirmation (ADR 2026-09.dcah) that echo landed inside the jitter window and
            // cancelled the one radio hop a carrier behind us depended on. The same holds when the spool's
            // copy came first — see scheduleRelay's seed.
            metrics.onDeduped()
            if (!onDuplicate(wire, envelope, fromNodeId, kind)) onUntested?.invoke()
            // A lane copy (ADR 2026-12.fc65) says nothing about any radio neighbour of ours, as a spool's doesn't.
            if (fromRadio(fromNodeId) && !relayLateOneHop(wire, envelope, fromNodeId, kind, onLink)) {
                countOverheard(envelope.id, fromNodeId, onLink)
            }
            return false
        }
        metrics.onDelivered()
        // A group call frame a spool cast here first (ADR 2026-12.f92p): its radio copy is owed the relay and a first copy's
        // work ([relayLateOneHop]). Armed before the delivery, which decrypts and may take a while: a radio copy that came
        // meanwhile found nothing armed and was lost to every member past this phone (the lab, 2026-12-03).
        if (envelope.type in ONE_HOP_TYPES && ScopeSync.isSpoolSource(fromNodeId)) noteCastFirst(envelope.id)
        // Admitted means delivered to the end, whoever handed the frame in. The id is seen from here on, and
        // `onDeliver` custodies the frame before it dispatches, so a copy cut short now is one no peer re-serves and
        // no later copy gets past the dedup: our digest already folds it. The caller is not ours to trust with that:
        // a spool worker delivers its pulls on its own coroutine and a reconcile that drops the relay cancels it, and
        // `MeshManager.stop` (a pause too) cancels the radio collector. A cut inside the decrypt lost the message, or,
        // past the ratchet+row commit, its one-shot sealed receipt (ADR 018) for good (#141 finding 11, ADR
        // 2026-10.f82h). Nothing a delivery awaits blocks without bound: every send is an enqueue
        // (`FramedLink.send`) or a launch. Process death is outside this (#56).
        withContext(NonCancellable) {
            onDeliver(wire, envelope, fromNodeId, kind, onLink, proven)
            scheduleRelay(wire, envelope, fromNodeId, onLink = onLink)
        }
        return true
    }

    /**
     * A copy of an id under a reopen guard ([SeenSet.guardFor]): true when it was delivered or dropped here, false when
     * the guard ended while it waited, so the caller's dedup decides it.
     *
     * Only the guarded sender's own signature on a DM to us is delivered ([verifyReopened]); anything else under the id is
     * dropped unmarked (#347). A verified
     * copy is delivered whatever its signature bytes, since the same bytes that failed can open later (a follow-up ahead of
     * its reset, ADR 2026-11.sfms), up to [SeenSet.REOPEN_TRIES] per signature per window ([SeenSet.spendTry]). Never
     * marked and never relayed: the id is marked when a copy opens ([settle]), and no neighbour needs our copy of a DM to
     * us. Copies of one id take turns on a per-id lock, so two re-seals never open at once, and one that waited past the
     * settle finds the id marked and dedups.
     */
    private suspend fun handleGuarded(
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean,
        proven: Boolean,
    ): Boolean {
        val id = envelope.id
        val guard = seen.guardFor(id) ?: return false
        if (envelope.senderId != guard.sender || !verifyReopened(wire, envelope)) {
            metrics.onDropped(DropReason.REOPENED_UNVERIFIED)
            return true
        }
        val lock = guardLock(id)
        return lock.withLock {
            if (seen.guardFor(id) == null) {
                dropGuardLock(id, lock)
                return@withLock false
            }
            if (!seen.spendTry(id, sigKey(wire))) {
                // Settled or lapsed between the two reads: the dedup below decides it.
                if (seen.guardFor(id) == null) return@withLock false
                metrics.onDropped(DropReason.REOPENED_SPENT)
                return@withLock true
            }
            metrics.onReopenedDelivered()
            // Under NonCancellable for the reason a first-seen frame's delivery is (see handleInbound).
            withContext(NonCancellable) { onDeliver(wire, envelope, fromNodeId, kind, onLink, proven) }
            true
        }
    }

    /** The turn-taking lock for guarded copies of [id]; pruned of ids no longer guarded as each new one is added. */
    private fun guardLock(id: String): Mutex =
        synchronized(guardLocks) {
            guardLocks[id] ?: Mutex().also { lock ->
                guardLocks.entries.removeAll { (other, held) -> !held.isLocked && seen.guardFor(other) == null }
                guardLocks[id] = lock
            }
        }

    private fun dropGuardLock(
        id: String,
        lock: Mutex,
    ) {
        synchronized(guardLocks) { guardLocks.remove(id, lock) }
    }

    // Guarded ids only (see [guardLock]); every entry is removed once its id settles or its guard has lapsed.
    private val guardLocks = HashMap<String, Mutex>()

    /**
     * Lets the sender's re-seal of [id] through the dedup gate — for a sealed DM from [sender] addressed to us that we
     * could not open, whose sender will answer our session reset with a fresh seal under the same id
     * (`MeshManager.resealRecentDmsTo`). The id stays unmarked until a copy opens ([settle]); see [SeenSet.reopen] for
     * the bound and [handleGuarded] for what a copy meets meanwhile.
     */
    fun reopen(
        id: String,
        sender: String,
    ): Boolean = seen.reopen(id, sender)

    /**
     * A copy of [id] from [sender] opened (`InboundPipeline`'s settle sites): the id is marked, and its reopen guard ends
     * if [sender] is the one it guards ([SeenSet.settle]).
     */
    fun settle(
        id: String,
        sender: String,
    ) {
        seen.settle(id, sender)
        if (seen.guardFor(id) == null) synchronized(guardLocks) { guardLocks.remove(id) }
    }

    /**
     * Whether this phone is on a group call's Wi-Fi Direct lane now (ADR 2026-12.fc65): while it is, no call frame is
     * relayed over the radios. Set once by the call's wiring; false with no group lane.
     */
    @Volatile
    internal var laneMember: () -> Boolean = { false }

    /**
     * Debug builds only: a link peer whose radio copies of a group call frame are dropped as if out of range, for a
     * bridge trial (`…debug.CALL --es op lanedeaf`). Never read in a release build.
     */
    @Volatile
    internal var debugDeaf: ((RelayEnvelope, String) -> Boolean)? = null

    /**
     * A bridge's copy of a call frame (ADR 2026-12.fc65) to every radio neighbour, as it is: its hop already spent, so no
     * build relays it further.
     */
    suspend fun bridgeSend(wire: WireEnvelope) {
        transport.send(wire, null)
        metrics.onRelayed()
    }

    // Whether a copy from [fromNodeId] came over a radio link: not a spool's pull and not a group call's lane.
    private fun fromRadio(fromNodeId: String): Boolean = !ScopeSync.isSpoolSource(fromNodeId) && !GroupLaneSource.isLaneSource(fromNodeId)

    // Debug builds only (a bridge trial): a call frame from a link peer this phone plays out of range of.
    private fun deafTo(
        envelope: RelayEnvelope,
        fromNodeId: String,
    ): Boolean = BuildConfig.DEBUG && envelope.type in ONE_HOP_TYPES && debugDeaf?.invoke(envelope, fromNodeId) == true

    /** Marks this phone's own frame [id] seen without sending it on any radio: the group call's lane carried it. */
    fun markOwn(id: String) {
        seen.add(id)
        metrics.onOriginated()
    }

    /** Sends a locally-originated frame ([id] = its dedup key) to the whole mesh, immediately. */
    suspend fun originate(
        wire: WireEnvelope,
        id: String,
    ) = sendOwn(wire, id, to = null)

    /**
     * Sends a locally-originated frame to [to] (or the whole mesh when null), marking [id] seen so an
     * echo arriving back from the mesh isn't re-delivered or re-relayed. [live] sends to [to] over its quickest link
     * ([MeshTransport.sendLive]).
     */
    suspend fun sendOwn(
        wire: WireEnvelope,
        id: String,
        to: Peer? = null,
        live: Boolean = false,
    ) {
        seen.add(id)
        metrics.onOriginated()
        if (live && to != null) transport.sendLive(wire, to) else transport.send(wire, to)
    }

    /**
     * Sends a locally-originated direct link signal to [to] over a phone radio's sealed link to it, and nothing else
     * ([MeshTransport.sendShortRange], L-2-8), marking [id] seen as [sendOwn] does. True when such a link took it; false,
     * with nothing sent, marked or counted, when none holds [to].
     */
    suspend fun sendOwnShortRange(
        wire: WireEnvelope,
        id: String,
        to: Peer,
    ): Boolean {
        if (!transport.sealedRadioLinked(to.nodeId)) return false
        seen.add(id)
        val sent = transport.sendShortRange(wire, to)
        if (sent) metrics.onOriginated()
        return sent
    }

    /** Cancels all pending relays and clears bookkeeping. Call from [MeshManager.stop]. */
    suspend fun stop() {
        val jobs =
            pendingLock.withLock {
                val snapshot = pending.values.mapNotNull { it.job }
                pending.clear()
                spentOneHop.clear()
                castFirstOneHop.clear()
                snapshot
            }
        jobs.forEach { it.cancel() }
    }

    /**
     * Schedules a first-seen relayable frame to be forwarded after a jitter delay. Non-relayable and
     * TTL-exhausted frames are dropped synchronously, exactly as before (so blob requests and dead
     * frames behave identically to immediate flooding).
     */
    private suspend fun scheduleRelay(
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
        alsoHeard: Set<String> = emptySet(),
        onLink: Boolean = false,
    ) {
        val id = envelope.id
        // The blob traffic is point-to-point by type, whatever its wrapper says: no build marks one for relay, and a
        // flooded ask would have every node it reached serve or pull the blob for the neighbour that handed it on
        // (`InboundPipeline.verifyInbound` refuses that copy). The iOS port's router does the same.
        if (FrameType.isUnsignedPointToPoint(envelope.type)) return
        // A direct link's signal is for its addressee alone (ADR 2026-10.a5yj, L-2-2): it carries its sender's addresses for
        // one contact, so a copy met anywhere is delivered or dropped here and never handed on, whatever its wrapper says.
        if (envelope.type == FrameType.LINK) return
        // Point-to-point control frames are never flooded; they propagate hop-by-hop, and [handOn] is the
        // one hop this node can take on their behalf. A spool's cast is one too ([notFlooded]).
        if (!wire.relay) return notFlooded(wire, envelope, fromNodeId)
        // [ttl] is attacker-controlled; cap it to the local default so a forged oversized value can't
        // keep a frame alive past the dedup window and flood the mesh. Every relayer caps independently,
        // so the hop count alone bounds propagation regardless of what ttl a peer claims.
        // A group walkie's beacon and chunks go one relay hop at most, by type (the group mesh call's Phase 1): the ttl is
        // unsigned, so a relay that rewrote it to 8 would otherwise carry live audio across the whole mesh.
        val oneHop = envelope.type in ONE_HOP_TYPES
        // A member on its call's Wi-Fi Direct lane relays no call frame over the radios (ADR 2026-12.fc65): the lane
        // carries them, and a bridge sends its own hop-spent copy ([bridgeSend]). This covers the late relay too. A beacon
        // addressed to one member keeps its one hop: its addressee may be off the lane and past the bridges.
        if (oneHop && envelope.recipientId == null && laneMember()) return
        val effectiveTtl = minOf(wire.ttl, if (oneHop) ONE_HOP_TTL else DEFAULT_TTL)
        if (wire.hops >= effectiveTtl) return noteSpentOneHop(oneHop, wire, id, fromNodeId, onLink)
        // The router relays before the pipeline verifies anything else (#280), and these types are metered per link
        // downstream (`walkieBudget`), so an unverified copy handed on spends the walkie tokens of every phone past us: a
        // one-hop frame is relayed only once its signature has verified under its sender's pinned key.
        if (oneHop && !verifyOneHop(wire, envelope)) {
            metrics.onDropped(DropReason.ONE_HOP_UNVERIFIED)
            return
        }
        val entry =
            PendingRelay(
                relayed = wire.relayed(), // only ttl/hops mutate; signed + sig pass through verbatim
                envelope = envelope,
                heardFrom = firstHeard(fromNodeId, alsoHeard, oneHop, onLink),
            )
        pendingLock.withLock { pending[id] = entry }
        entry.job =
            scope.launch {
                delay(jitter())
                // Re-check under lock: an overhear may have removed us during the delay.
                val live = pendingLock.withLock { pending.remove(id) } ?: return@launch
                val excluded = live.heardFrom.toSet()
                val targets = transport.neighbors.value.filter { it.nodeId !in excluded }
                targets.forEach { neighbor -> transport.send(live.relayed, neighbor) }
                metrics.onRelayed() // the diagnostic counts the relay decision, targets or not
                if (targets.isNotEmpty()) onRelayed(live.envelope, targets.mapTo(HashSet()) { it.nodeId })
            }
    }

    // Who a new relay leaves out from the start: [alsoHeard], and the copy's sender. A spool source seeds nothing: the radio
    // copy that follows it is the first overhear, not the second. A one-hop frame leaves out only a sender that came on a
    // link: off one, [fromNodeId] is a claim (#283), and a claim must not keep a member out of the call's one relay.
    private fun firstHeard(
        fromNodeId: String,
        alsoHeard: Set<String>,
        oneHop: Boolean,
        onLink: Boolean,
    ): MutableSet<String> =
        mutableSetOf<String>().apply {
            addAll(alsoHeard)
            if (fromRadio(fromNodeId) && (onLink || !oneHop)) add(fromNodeId)
        }

    /**
     * Hands a **point-to-point** frame (`relay = false`) the last hop: if it is addressed to a peer we hold a
     * live link to, send it over that link, once. The flood's counterpart for a frame the flood never carries.
     *
     * The case it exists for (issue #48): a far pocket's room tick leaves its acker as LoRa's targeted
     * `send:chat` (ADR 2026-09.y5f3's second route), the near pocket's gateway hears it off the air, and it is
     * addressed to a phone with no board sitting one link behind that gateway. Nothing else could carry it —
     * the router does not flood a `relay = false` frame, `InboundPipeline.onDeliver` drops one that is not
     * ours, and a room tick never escalates into custody (ADR 2026-09.aa27). So the gateway does for the tick
     * exactly what it already does for the post that earned it.
     *
     * Five things bound it, and each is the same rule the flood path already follows:
     *  - **DM-form chat only** ([shouldFastSend]): the sealed `CTL_RECEIPT` tick and any future sealed ctl DM.
     *    A `typing` cue is worthless a moment later, and `blobreq`/`keyreq` name no recipient at all — they
     *    propagate through their own handlers.
     *  - **Split horizon**: never back at the hop that just handed it to us.
     *  - **The hop count**, capped to the local [DEFAULT_TTL] exactly as [scheduleRelay] caps it, so an
     *    attacker-controlled `ttl` cannot keep a frame alive past the dedup window.
     *  - **A live link, never a sighting** — `neighbors`, not `reachable` (ADR 044: a sighting is not a data
     *    path, and [app.getknit.knit.mesh.lora.LoraMeshTransport.fastSend] reads the link set for the same
     *    reason).
     *  - **Once per frame**, from the [SeenSet] gate in [handleInbound] that got us here.
     *
     * A frame addressed to *us* is never handed on, and that needs no identity here: our own node id is never
     * in our own neighbor set. Sent immediately rather than jittered — overhear suppression says nothing about
     * a unicast to one named peer.
     *
     * The frame may be one this node cannot verify (ADR 059's unsigned tick authenticates at its addressee and
     * nowhere else). That is the flood path's position too: an unverifiable frame is relayed, never delivered,
     * because a relay that drops what it cannot read is a propagation black hole.
     */
    private suspend fun handOn(
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
    ) {
        if (!shouldFastSend(envelope)) return
        val to = envelope.recipientId ?: return
        if (to == fromNodeId) return
        if (wire.hops >= minOf(wire.ttl, DEFAULT_TTL)) return
        val peer = transport.neighbors.value.firstOrNull { it.nodeId == to } ?: return
        transport.send(wire.relayed(), peer) // only ttl/hops mutate; relay stays false, so it goes no further
        metrics.onHandedOn()
        onRelayed(envelope, setOf(to))
    }

    // A one-hop copy that took its hop already, here first: a neighbour's relay beat the originator's own copy to us.
    // Remembered in [spentOneHop], so that copy is still relayed when it comes. Its sender is left out of that relay only
    // when it came [onLink], where [fromNodeId] is the link's own peer: off a link (the side channel, a hop-less fast
    // frame, LoRa) it is whatever the copy claims (#283), and a claim must not keep a member out.
    private suspend fun noteSpentOneHop(
        oneHop: Boolean,
        wire: WireEnvelope,
        id: String,
        fromNodeId: String,
        onLink: Boolean,
    ) {
        // Only from a link: an entry written off one, under a claimed sender the walkie meter cannot hold to a rate, could
        // flush an honest entry out of the FIFO (#280).
        if (!oneHop || wire.hops < ONE_HOP_TTL || !onLink) return
        pendingLock.withLock { spentOneHop[id] = SpentOneHop(mutableSetOf(fromNodeId)) }
    }

    // A frame marked not for relay: a group call frame a spool cast here first (ADR 2026-12.f92p) goes no further itself
    // (its radio copy was armed as it was admitted, [noteCastFirst]); any other takes its one [handOn] hop.
    private suspend fun notFlooded(
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
    ) {
        if (envelope.type in ONE_HOP_TYPES && ScopeSync.isSpoolSource(fromNodeId)) return
        handOn(wire, envelope, fromNodeId)
    }

    // A one-hop frame whose first copy here was a spool's cast (ADR 2026-12.f92p): the spool is often faster than
    // Bluetooth, and without this its radio copy, a duplicate, would neither be relayed nor do a first copy's work
    // ([onRadioAfterCast]). The cast's signature was checked before it was delivered, and the walkie meter held its
    // sender to a rate, so an entry here costs no claimed sender anything; it names no neighbour.
    private suspend fun noteCastFirst(id: String) {
        pendingLock.withLock { castFirstOneHop[id] = SpentOneHop(mutableSetOf(), byCast = true) }
    }

    /**
     * A duplicate of a [ONE_HOP_TYPES] frame whose first copy here had already spent its hop ([spentOneHop]): this copy is
     * recorded against it, and when it has a hop left (the originator's own, come after a neighbour's relay of it) it is
     * scheduled for relay now, every neighbour heard sending it left out. True when the copy was taken here, so it is not
     * also counted as an overhear. Without it, a neighbour faster than the originator's own link (or an echoer, on purpose)
     * stopped this phone relaying the frame at all, and a member only this phone reaches never had it.
     *
     * Duplicates are never metered, so what one adds is bounded here: only a copy that came [onLink] adds its sender (a
     * claimed sender off a link could otherwise flood the set, or name a member to keep it out of the relay), and a set
     * holds [ONE_HOP_SPENT_HEARD_MAX] at most. The entry is spent only once a copy with a hop left has verified, so a
     * forged one cannot use up the late relay ahead of the originator's; and after [ONE_HOP_SPENT_FAILS_MAX] failed
     * verifies it verifies no more, since a duplicate is never metered and each verify is a signature check nobody pays
     * for. An honest originator sends one such copy per id.
     */
    private suspend fun relayLateOneHop(
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean,
    ): Boolean {
        if (envelope.type !in ONE_HOP_TYPES) return false
        val id = envelope.id
        // A cast came first (ADR 2026-12.f92p): the first radio copy that verifies, spent or not, does a first copy's work.
        val castOwed = pendingLock.withLock { lateEntry(id)?.let { it.byCast && !it.radioTaken } } ?: return false
        if (castOwed && !takeRadioAfterCast(wire, envelope, fromNodeId, kind, onLink)) return true
        if (wire.hops >= ONE_HOP_TTL) return noteSpentHeard(id, fromNodeId, onLink)
        val verified = castOwed || (verifiesLate(id, wire, envelope) ?: return false)
        if (!verified) return true
        // Another verified copy may have taken the entry meanwhile: that one relays.
        val heard = pendingLock.withLock { takeLateEntry(id)?.heard?.toSet() } ?: return true
        scheduleRelay(wire, envelope, fromNodeId, alsoHeard = heard, onLink = onLink)
        return true
    }

    // A spent copy of [id]'s, its first copy here spent too: its sender is left out of the late relay when it came [onLink],
    // within the set's cap. False when nothing waits on [id].
    private suspend fun noteSpentHeard(
        id: String,
        fromNodeId: String,
        onLink: Boolean,
    ): Boolean {
        pendingLock.withLock {
            val spent = lateEntry(id)?.heard ?: return false
            if (onLink && spent.size < ONE_HOP_SPENT_HEARD_MAX) spent += fromNodeId
        }
        return true
    }

    // A radio copy of a frame a spool cast here first (ADR 2026-12.f92p): once it verifies, the first such copy is handed
    // to [onRadioAfterCast]. Whether this copy verified.
    private suspend fun takeRadioAfterCast(
        wire: WireEnvelope,
        envelope: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean,
    ): Boolean {
        if (verifiesLate(envelope.id, wire, envelope) != true) return false
        val first = pendingLock.withLock { lateEntry(envelope.id)?.takeIf { !it.radioTaken }?.also { it.radioTaken = true } != null }
        if (first) onRadioAfterCast(wire, envelope, fromNodeId, kind, onLink)
        return true
    }

    // Whether a late copy of [id]'s verifies, a failure counted against its [spentOneHop] entry: false once the entry has
    // refused [ONE_HOP_SPENT_FAILS_MAX] copies (it verifies no more), null when the entry is gone.
    private suspend fun verifiesLate(
        id: String,
        wire: WireEnvelope,
        envelope: RelayEnvelope,
    ): Boolean? {
        val fails = pendingLock.withLock { lateEntry(id)?.failedVerifies } ?: return null
        if (fails >= ONE_HOP_SPENT_FAILS_MAX) return false
        if (verifyOneHop(wire, envelope)) return true
        metrics.onDropped(DropReason.ONE_HOP_UNVERIFIED)
        pendingLock.withLock { lateEntry(id)?.let { it.failedVerifies++ } }
        return false
    }

    /**
     * A duplicate of [frameId] arrived from [fromNodeId]. Record the source (so we never relay back to
     * it) and, once the frame has been heard from [suppressThreshold] **distinct** neighbors, cancel the
     * pending relay. A second copy from the same neighbor is not an overhear: it says nothing about whether
     * anyone else has relayed the frame, and it is routine — a link-up pushes a peer's profile live and the
     * custody digest exchange that follows re-serves the very same frame from the same peer moments later.
     * Counting that copy cancelled the relay of a newcomer's profile past the first hop, so a node two hops
     * away learned of it only on the 60 s custody re-offer (found by the `mesh/lab` line-topology case).
     *
     * A [ONE_HOP_TYPES] frame (a group walkie beacon or chunk) is never cancelled, only narrowed: its overhearer joins
     * [PendingRelay.heardFrom] and is left out when the relay fires, and a relay left with no neighbour sends nothing. An
     * overhear says the overhearer's neighbours have the frame, not ours, and a call frame has no second chance: it is
     * never custodied, and its ttl ends at this hop. On three phones of 2026-11-27, a speaker's second neighbour relaying
     * first cancelled the one relay that reached a member past this phone, and that member lost 3 to 8 of a burst's 13
     * chunks. The cost stays bounded: a copy relayed here goes no further, so a frame costs at most one send per link in
     * each direction.
     */
    private suspend fun countOverheard(
        frameId: String,
        fromNodeId: String,
        onLink: Boolean,
    ) {
        val jobToCancel =
            pendingLock.withLock {
                val entry = pending[frameId] ?: return // already fired, or never relayable
                // A one-hop frame's relay is never cancelled, only narrowed: the overhearer is left out of it, when it came
                // on a link and the set has room, as in [relayLateOneHop]. Off a link [fromNodeId] is a claim (#283): an
                // unmetered forged copy would otherwise name a member and keep it out of the relay.
                if (entry.envelope.type in ONE_HOP_TYPES) {
                    if (onLink && entry.heardFrom.size < ONE_HOP_SPENT_HEARD_MAX) entry.heardFrom += fromNodeId
                    return
                }
                entry.heardFrom += fromNodeId
                if (entry.heardFrom.size >= suppressThreshold) {
                    pending.remove(frameId)
                    entry.job
                } else {
                    null
                }
            }
        if (jobToCancel != null) {
            jobToCancel.cancel() // cancel OUTSIDE the lock to avoid blocking other inbound frames
            metrics.onSuppressed()
        }
    }

    // The walkie meter for [envelope] off [fromNodeId]: a spool's cast in its own meter, per (spool, sender) — the key is
    // built from a spool source alone, never a radio's, whose sender off a link is a claim (#283) — else per link.
    private fun refusesWalkie(
        envelope: RelayEnvelope,
        fromNodeId: String,
    ): Boolean =
        if (ScopeSync.isSpoolSource(fromNodeId)) {
            refuses(castWalkieBudget, envelope, "$fromNodeId|${envelope.senderId}")
        } else {
            refuses(walkieBudget, envelope, fromNodeId)
        }

    // Whether [meter] meters [envelope] and [link]'s bucket in it is empty.
    private fun refuses(
        meter: IngressBudget,
        envelope: RelayEnvelope,
        link: String,
    ): Boolean = meter.meters(envelope) && !meter.admit(link)

    private companion object {
        /** A copy's signature, the key [SeenSet.spendTry] counts tries under. */
        fun sigKey(wire: WireEnvelope): String = wire.sig.joinToString("") { "%02x".format(Locale.ROOT, it) }

        /** The types a relay hands on one hop at most, whatever ttl their wrapper claims: the group walkie's. */
        val ONE_HOP_TYPES = setOf(FrameType.GROUP_CALL, FrameType.GROUP_TALK)

        /** The ttl [ONE_HOP_TYPES] are capped to: the originator's neighbours relay once, their neighbours never. */
        const val ONE_HOP_TTL = 1

        /** How many one-hop ids first met spent [spentOneHop] remembers: a burst's chunks and beacons, many times over. */
        const val ONE_HOP_SPENT_MAX = 256

        /** How many cast-first ids [castFirstOneHop] remembers: several far members' bursts, many times over. */
        const val ONE_HOP_CAST_MAX = 256

        /** How many link peers one [spentOneHop] entry leaves out of its late relay: more neighbours than a phone links. */
        const val ONE_HOP_SPENT_HEARD_MAX = 8

        /** How many copies with a hop left one [spentOneHop] entry verifies and refuses before it stops verifying. */
        const val ONE_HOP_SPENT_FAILS_MAX = 3

        /** Max jitter before a first-seen relayable frame is forwarded. */
        const val DEFAULT_JITTER_WINDOW_MS = 150L

        /** Overhear count (including our own pending copy) at which we cancel our relay. */
        const val DEFAULT_SUPPRESS_THRESHOLD = 2
    }
}
