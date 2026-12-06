package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.PqInit
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.GeneralSecurityException

/**
 * The session service for the DM epoch ratchet (crypto scheme v2): composes the pure [RatchetEngine]
 * with the persistent [RatchetStore] and the identity material, and owns the concurrency contract.
 * Android-free — identity access is lambda-mediated (the `KeyExchange`/`ForwardSync` style), so the
 * whole service drives under plain-JVM tests.
 *
 * **Concurrency contract.** All session mutations serialize on one [mutex], and every critical section
 * takes the Room transaction FIRST via [transact] (transaction-outer, mutex-inner — one global order,
 * no inversion). That order is enforced *here* rather than asked of callers: every locked block below
 * touches the store, Room serves this app through a single connection, and a caller that took the lock
 * without a transaction would deadlock against the decrypt path that takes them the other way round
 * (see [SessionTransactor] for the full account). Because the engine is pure,
 * decrypt is two-phase: [peekOpen] runs lock-free against a snapshot (its plaintext feeds moderation
 * and row-building, which must not sit under the lock — the text classifier can cold-load for
 * seconds), then [commitOpen] re-runs the engine on FRESH state under the lock and persists the delta
 * atomically with the caller's row write. A state change between the phases (a concurrent send, a
 * duplicate delivery on another link) simply makes the commit re-derive or report false — never a
 * lost update, never a double-spent chain step.
 */
@Suppress("LargeClass") // the one facade every locked block of the DM ratchet goes through: its lock order is kept here
class RatchetSessions(
    private val store: RatchetStore,
    private val dhIdentityPriv: () -> ByteArray,
    private val spkPrivFor: (Int) -> ByteArray?,
    private val engine: RatchetEngine = RatchetEngine(),
    // THE ratchet lock — shared with GroupRatchetSessions (seed adoption runs inside a DM commit, so
    // two locks would nest DM→group; one instance makes the order question vanish by construction).
    private val mutex: Mutex = Mutex(),
    // Opens the DB transaction that must enclose the lock. Shared with GroupRatchetSessions for the
    // same reason the mutex is.
    private val transact: SessionTransactor = SessionTransactor.None,
    // Diagnostics for a seal X25519 refused (#172); the facade stays Android-free, the DI wires Log.
    private val log: (String) -> Unit = {},
    // A committed open that moved a session back to our own abandoned init (rule C, ADR 2026-10.4mjm): the DI counts it
    // (`MeshMetrics.onRatchetReclaimed`, the STATE dump's `ratchetSwappedBack`), the lab's oracle that the swap ran.
    private val onReclaimed: (String) -> Unit = {},
    // The one-minute floor on a flagged reset ([RESET_REPLACEMENT_MIN_INTERVAL_MS]), both as we apply it to a peer's reset
    // and as we model the peer's when we send ours: one number, so the two halves agree. Production takes the constant;
    // `mesh/lab` shortens it for a scenario that must outwait it, since the open path stamps it on the wall clock. Read on
    // every use, so a unit test can hold the full minute while a reset is refused and then open it without waiting.
    private val resetFloorMs: () -> Long = { RESET_REPLACEMENT_MIN_INTERVAL_MS },
    // Of the peers given, those whose never-sealed sessions ([neverSealed]) may still export (ADR 2026-11.sc3w, #290):
    // production keeps the ones whose DM is accepted, over one acceptance snapshot per call. Batched so N quiet
    // sessions cost one read of the acceptance inputs, not N; asked only when a quiet candidate exists. Read outside
    // the lock — acceptance reads DataStore and Room, and nothing that slow (or that takes the DB) runs under the mutex.
    private val exportsQuiet: suspend (peerIds: Set<String>) -> Set<String> = { it },
    // Post-quantum (ADR 2026-11.d97g, the pqxdh contract §6–§9). The private seed (`d‖z`) of our KEM prekey `kpkid`
    // (`IdentityKeyStore.pqPrekeySeedFor`, a copy this facade zeroes), or null when pruned or never held.
    private val kemSeedFor: (Int) -> ByteArray? = { null },
    // Where we stand toward a peer post-quantum ([PqPeer]): its lock and, while we are ready toward it, its KEM prekey.
    // Read inside [locked] by every seal that may mint an init (a Room read joins the transaction; nothing here takes the
    // mutex), and by every open for the lock. The default is a classical build's: nothing locked, never ready.
    private val pqPeer: suspend (peerId: String) -> PqPeer = { PqPeer.CLASSICAL },
    // A session established or replaced under a v4 init, on either side (`MeshMetrics.onPqRoot`, `pqRoots`, contract §10).
    private val onPqRoot: () -> Unit = {},
    // Whether a pinned peer is in the keep set (contract §8, revision 10: the lock binds only the keep set). Read outside
    // [locked], like [exportsQuiet] — acceptance reads DataStore and Room — and only for a peer [pqPeer] says is pinned.
    private val pqKept: suspend (peerId: String) -> Boolean = { true },
) {
    /**
     * Where this phone stands toward one peer post-quantum, read under the seal's lock (the pqxdh contract §7, §8): [locked]
     * when the peer's ML-DSA key is pinned here (`peer_pq_pins`, never the profile row's bits), and [kem] the peer's KEM
     * prekey exactly while we are **ready** toward it (post-quantum on, a verified prekey no older than 28 days). Ready
     * implies locked: the prekey and the pin come from one `pqkeys` frame.
     */
    class PqPeer(
        val locked: Boolean,
        val kem: RatchetEngine.PeerKemPrekey?,
    ) {
        companion object {
            /** A peer we hold no post-quantum pin for: everything classical, as before the change. */
            val CLASSICAL = PqPeer(locked = false, kem = null)
        }
    }

    /**
     * One critical section, in the one global order: transaction OUTER, [mutex] INNER. Every locked
     * block in this class goes through here — including the ones whose caller already opened a
     * transaction, since Room's is reentrant per coroutine and uniformity is what keeps the rule
     * un-forgettable.
     */
    private suspend fun <T> locked(block: suspend () -> T): T = transact.transact { mutex.withLock { block() } }

    private val rootChangesFlow =
        MutableSharedFlow<String>(extraBufferCapacity = ROOT_CHANGES_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * A peer whose [exportedRoots] entry just appeared, changed or vanished — the spool plane's cue to
     * re-derive its scope table now rather than on its poll. Emitted after the critical section that made
     * the change, never under [mutex]; the collector runs on its own coroutine and reads through [locked],
     * so what it sees is the state the enclosing write transaction committed. Every writer of the session
     * row reports here except [sweep] (a drain window lapsing is the calendar's, which the poll covers). A seal
     * ([sealDmTagged], [sealAnswer]) never moves the root — an initiation from nothing exports nothing, and the
     * initiator confirms in [commitOpen] — but the first seal a responder ever makes ends [neverSealed], which brings
     * a session [exportsQuiet] held back onto the table (ADR 2026-11.sc3w): reported then, once per row, and only when
     * it was held back. Our own reset is a writer: it
     * moves a confirmed peer to the reset's view ([pendingResetInit]), and the answer moves it back to the
     * ordinary one. [exportPolicyChanged] reports a peer whose [exportsQuiet] answer moved, which no session write
     * shows. The emitted value is the peer id; a collector that only wants "something moved" may ignore it.
     */
    val rootChanges: SharedFlow<String> = rootChangesFlow.asSharedFlow()

    /**
     * What [exportedRoots] would report for one session: null when it exports nothing ([exports]), else the
     * roots the scope table keys on and, while our own reset waits for its answer, that reset's init. Comparing
     * before and after a commit is what keeps [rootChanges] honest — a re-delivered frame, a chain step or a
     * presentation update leaves it equal; a confirmation, a replacement, a race and our own reset move it.
     */
    private class ScopeView(
        val root: ByteArray,
        val prevRoot: ByteArray?,
        val prevRootExpiresAt: Long,
        val pendingResetInit: ByteArray?,
        // [neverSealed]: whether the export waits on [exportsQuiet], which the first seal ends.
        val quiet: Boolean,
    ) {
        fun sameAs(other: ScopeView?): Boolean = sameRoots(other) && quiet == other?.quiet

        /** The same scope roots, whatever [quiet] says: only the export rule could tell the two apart. */
        fun sameRoots(other: ScopeView?): Boolean =
            other != null &&
                root.contentEquals(other.root) &&
                sameBytes(prevRoot, other.prevRoot) &&
                prevRootExpiresAt == other.prevRootExpiresAt &&
                sameBytes(pendingResetInit, other.pendingResetInit)

        private fun sameBytes(
            a: ByteArray?,
            b: ByteArray?,
        ): Boolean = a?.contentEquals(b) ?: (b == null)
    }

    private fun scopeView(state: RatchetEngine.SessionState?): ScopeView? =
        state?.takeIf { exports(it) }?.let { ScopeView(it.root, it.prevRoot, it.prevRootExpiresAt, pendingResetInit(it), neverSealed(it)) }

    /**
     * Reports [peerId] on [rootChanges] because whether a [neverSealed] session with it may export ([exportsQuiet])
     * changed — the user accepted the peer's DM, say. Not a session write, so no before/after compare can see it; the
     * caller that moved the acceptance calls this, after the move is visible, and every collector re-derives. Emitted
     * outside [mutex], like every report.
     */
    fun exportPolicyChanged(peerId: String) {
        rootChangesFlow.tryEmit(peerId)
    }

    /**
     * [reportRootChange] for a seal. A seal moves the view only by ending [neverSealed] (a responder's first frame), and
     * that changes what [exportedRoots] hands out only when [exportsQuiet] was holding the session back — so then, and
     * only then, it is reported: a first receipt to an accepted contact moved nothing a collector can see. Read after the
     * lock, like [exportedRoots]' own read of it.
     */
    private suspend fun reportSealChange(
        peerId: String,
        before: ScopeView?,
        after: ScopeView?,
    ) {
        val onlyQuietEnded = before != null && before.quiet && after != null && !after.quiet && before.sameRoots(after)
        if (!onlyQuietEnded) {
            reportRootChange(peerId, before, after)
        } else if (peerId !in exportsQuiet(setOf(peerId))) {
            rootChangesFlow.tryEmit(peerId)
        }
    }

    /** Reports [peerId] on [rootChanges] when its scope view moved between [before] and [after]. */
    private fun reportRootChange(
        peerId: String,
        before: ScopeView?,
        after: ScopeView?,
    ) {
        val same = before?.sameAs(after) ?: (after == null)
        if (!same) rootChangesFlow.tryEmit(peerId)
    }

    /** Per-peer reset heuristic state: the distinct undecryptable frame ids seen (bounded LRU). */
    private val undecryptable = HashMap<String, LinkedHashSet<String>>()

    /** In-memory outbound rate-limit fallback for peers with no session row yet (NO_SESSION resets). */
    private val lastResetSentAt = HashMap<String, Long>()

    /** Inbound session-replacement rate limit (per peer): last accepted replacement/adoption. */
    private val lastReplacementAt = HashMap<String, Long>()

    /**
     * When a session we initiated confirmed (per peer, in memory): the peer adopted that init no later than it
     * sealed the frame that confirmed it, so its replacement floor runs until at least a minute past this.
     * [sealResetDm] reads it; a restart forgets it, which only costs the floor we had before it existed.
     */
    private val confirmedAt = HashMap<String, Long>()

    /**
     * When the peer took an init of ours **as a replacement** (per peer, in memory; amendment 2026-11-01 to ADR
     * 2026-09.qerd, #251): stamped beside [confirmedAt] when the answered init was a reset or a marker, a rule-C reclaim,
     * or the winner of a race whose losing init we had resolved. Each of those replaced a session the peer held, and its
     * adoption started the peer's one-minute floor no later than it sealed the answer. [sealResetDm] declines every cause
     * but [ResetCause.AFTER_WIPE] inside it, whatever our role is now. A first contact the peer *established* stamps
     * nothing: that starts no floor (qerd's `ON_DEMAND` exemption). A restart forgets it, which costs only the floor we had
     * before it existed; a reset that still lands inside the peer's floor is the receiver's to re-open (ADR 2026-11.sfms).
     */
    private val replacedAt = HashMap<String, Long>()

    /**
     * Per peer, a count of the root changes this facade committed (in memory): a replacement or race adopted, a rule-C
     * reclaim, our own re-root, a forget. The pipeline stamps a floored reset it holds with the value it read before the
     * open (ADR 2026-11.sfms) and drops the hold once it moves — an era changed under it, and the held init may name a
     * root the peer has since left. A clock-free "has anything moved".
     */
    private val rootGenerations = HashMap<String, Long>()

    private fun bumpRootGeneration(peerId: String) {
        synchronized(rootGenerations) { rootGenerations[peerId] = (rootGenerations[peerId] ?: 0L) + 1 }
    }

    /** [rootGenerations] for [peerId]: 0 until its first root change in this process. Lock-free; never touches the store. */
    fun rootGeneration(peerId: String): Long = synchronized(rootGenerations) { rootGenerations[peerId] ?: 0L }

    /**
     * Whether a `FLAG_RESET` init from [peerId] would be adopted at [now] as far as our floor goes — [now] on the clock the
     * open path stamps it with ([commitOpen]'s, `InboundPipeline`'s wall clock), never another. The re-open of a floored
     * reset asks this before it re-delivers the frame (ADR 2026-11.sfms).
     */
    fun resetFloorOpen(
        peerId: String,
        now: Long,
    ): Boolean = synchronized(lastReplacementAt) { now - (lastReplacementAt[peerId] ?: 0L) >= resetFloorMs() }

    /** Maps the wire header DTO to the engine's wire-agnostic mirror. */
    private fun headerOf(r: RatchetHeader): RatchetEngine.FrameHeader =
        RatchetEngine.FrameHeader(
            se = r.se,
            ek = r.ek,
            pe = r.pe,
            n = r.n,
            init =
                r.init?.let {
                    RatchetEngine.InitPayload(
                        eph = it.eph,
                        pkid = it.pkid,
                        at = it.at,
                        // Mapped, never dropped: the pipeline refuses `pq` on a v2 or v3 frame by its version, and the engine
                        // refuses one beside a carried nonce, so a KEM half here is always a v4 init's.
                        pq = it.pq?.let { pq -> RatchetEngine.PqInitPayload(kpkid = pq.kpkid, kct = pq.kct) },
                    )
                },
            flags = r.flags,
        )

    /** The wire init of an engine header: X3DH's half, and the KEM half while the init is post-quantum. */
    private fun wireInitOf(init: RatchetEngine.InitPayload?): RatchetInit? =
        init?.let { RatchetInit(eph = it.eph, pkid = it.pkid, at = it.at, pq = it.pq?.let { pq -> PqInit(pq.kpkid, pq.kct) }) }

    /**
     * The ML-KEM-1024 secret of [header]'s init, decapsulated once per open (the crypto design pass's N1) under our KEM
     * prekey `kpkid`, or null: a classical init, a `kpkid` we no longer (or never) held, or a `kct` of the wrong length. The
     * seed is zeroed here; the secret by the caller once the engine is done with it ([openWith]).
     */
    private fun kemSecretFor(header: RatchetEngine.FrameHeader): ByteArray? {
        val pq = header.init?.pq ?: return null
        val seed = kemSeedFor(pq.kpkid) ?: return null
        return try {
            PqCrypto.mlKemDecapsulate(seed, pq.kct)
        } finally {
            seed.fill(0)
        }
    }

    /**
     * Whether a pinned [peerId] is in the keep set, read before the lock ([pqKept]); true for a peer with no pin, whose
     * answer nothing reads. Handed to [pqFor] inside it.
     */
    private suspend fun keptIfPinned(peerId: String): Boolean = !pqPeer(peerId).locked || pqKept(peerId)

    /**
     * [pqPeer] with the lock bound to the keep set (the pqxdh contract §8, revision 10): a pinned stranger is not locked —
     * its classical init and its v1 DM open as before, and a DM to it may still start classical — while readiness, which
     * is only about the frame we hold, stands.
     */
    private suspend fun pqFor(
        peerId: String,
        kept: Boolean,
    ): PqPeer {
        val pq = pqPeer(peerId)
        return if (pq.locked && !kept) PqPeer(locked = false, kem = pq.kem) else pq
    }

    /** [RatchetEngine.open] over [ctx], zeroing the KEM secret [contextFor] decapsulated into it, whatever the outcome. */
    @Suppress("LongParameterList") // the engine's own inputs
    private fun openWith(
        ctx: RatchetEngine.OpenContext,
        header: RatchetEngine.FrameHeader,
        nonce: ByteArray?,
        ct: ByteArray,
        aad: ByteArray,
        now: Long,
    ): RatchetEngine.OpenOutcome =
        try {
            engine.open(ctx, header, nonce, ct, aad, now)
        } finally {
            ctx.kemSecretForInit?.fill(0)
        }

    private suspend fun contextFor(
        selfNodeId: String,
        peerId: String,
        peerIkPub: ByteArray,
        header: RatchetEngine.FrameHeader,
        now: Long,
        frameSentAt: Long?,
        kept: Boolean,
    ): RatchetEngine.OpenContext {
        val session = store.session(peerId)
        val kemSecret = kemSecretFor(header)
        return RatchetEngine.OpenContext(
            selfNodeId = selfNodeId,
            peerId = peerId,
            session = session,
            recvEpochs = store.recvEpochs(peerId, header.se),
            skippedMsgKeys = store.skippedKeys(peerId, header.se, header.n),
            ownBasePriv = if (header.pe >= 1) store.localEpochPriv(peerId, header.pe) else null,
            ownIkPriv = dhIdentityPriv(),
            peerIkPub = peerIkPub,
            // One init secret (N1): a post-quantum init with no KEM secret reads as a missing prekey, so the engine's
            // missing-prekey path covers an unknown `kpkid` exactly as an unknown `pkid` (contract §6). Except the anchored
            // init — the one we already resolved, whose root we hold: its later `pe = 0` frames need only the X25519 base,
            // and the engine returns at the anchor before anything derives from the KEM half, so a KEM prekey rotated out
            // since must not turn them into EPOCH_GONE (the stage 3 rule shared with iOS).
            spkPrivForInit =
                header.init
                    ?.takeIf { it.pq == null || kemSecret != null || session?.peerInitEphPub?.contentEquals(it.eph) == true }
                    ?.let { spkPrivFor(it.pkid) },
            kemSecretForInit = kemSecret,
            peerLocked = pqFor(peerId, kept).locked,
            resetRequested = header.flags and RatchetHeader.FLAG_RESET != 0,
            predatesSession = predates(session, frameSentAt),
            sealedSinceLostRace = sealedSinceLostRace(session, frameSentAt),
            // An explicit reset request gets a far shorter floor than an incidental init. `FLAG_RESET` was
            // minted for this and, until ADR 023, was written on the wire and never read — so a peer that
            // had waited out its own 6 h reset floor could still be refused here for another 60 minutes,
            // silently, and the pair stayed wedged. The sender's floor is the real rate limit and is 6×
            // stricter; a peer ignoring it is buggy or hostile, and since it is a pinned contact the only
            // conversation it can churn is the one it is already party to. The short floor remains so that
            // even then the cost is bounded.
            allowReplacement =
                synchronized(lastReplacementAt) {
                    val floor =
                        if (header.flags and RatchetHeader.FLAG_RESET != 0) {
                            resetFloorMs()
                        } else {
                            REPLACEMENT_MIN_INTERVAL_MS
                        }
                    now - (lastReplacementAt[peerId] ?: 0L) >= floor
                },
        )
    }

    /**
     * Phase one of a v2 decrypt: opens the frame against a state snapshot WITHOUT persisting anything.
     * The plaintext (on [RatchetEngine.OpenOutcome.Opened]) is safe to hand to moderation/row-building;
     * the delta inside the outcome must be ignored — [commitOpen] re-derives it.
     */
    suspend fun peekOpen(
        selfNodeId: String,
        peerId: String,
        peerIkPub: ByteArray,
        wireHeader: RatchetHeader,
        nonce: ByteArray?,
        ct: ByteArray,
        aad: ByteArray,
        now: Long,
        // The envelope's `sentAt` (the sender's clock), for the era judgement in [predates]; null when unknown.
        frameSentAt: Long? = null,
    ): RatchetEngine.OpenOutcome {
        val header = headerOf(wireHeader)
        val kept = keptIfPinned(peerId)
        return openWith(contextFor(selfNodeId, peerId, peerIkPub, header, now, frameSentAt, kept), header, nonce, ct, aad, now)
    }

    /**
     * Which root a committed frame opened under, handed to [commitOpen]'s hook: the [RatchetCrypto.rootTag] of the root
     * candidate that opened it, and whether that is the root the session holds once this open committed — the active
     * root (a fresh session, an adopted replacement or race, a reclaim) — rather than a draining `prevRoot` or a late
     * race loser's read-only root. The pz9g predicate, for a ctl that files what it carries by era (the presence key,
     * ADR 2026-11.xp6d): only an active-root open may start a new era. The root itself never leaves the facade.
     */
    class OpenedUnder(
        val rootTag: Long,
        val active: Boolean,
        /**
         * [RatchetEngine.OpenDelta.abandonedOwnInitAt]: this open took the peer's post-quantum init over our own classical
         * one (the kind rule, contract §8), which a locked peer refused; the caller re-seals our unacked DMs sealed since
         * then, once the commit is done. Null otherwise.
         */
        val abandonedOwnInitAt: Long? = null,
        /** [RatchetEngine.OpenDelta.abandonedOwnReset]: the init abandoned was our own reset; the caller asks again. */
        val abandonedOwnReset: Boolean = false,
        /**
         * With [abandonedOwnInitAt], the root tag of the session this open found — our own init, when the open abandoned it
         * (equal to [rootTag]'s active root when ours won and stands). The ✓✓ sealed under it are what the caller re-acks
         * (`InboundPipeline.reAckAbandonedEra`): selected by root, never by a stamp a seal read before its lock.
         */
        val abandonedOwnRootTag: Long? = null,
        /**
         * The init of the read-only remnant this frame opened under ([RatchetEngine.OpenDelta.remnantInit]): its ephemeral
         * and `at`, and whether it is classical — the race remnant may be a v4 loser — which the caller weighs for F4's owed
         * reset (the pqxdh contract §8, revision 28: a classical remnant only). Null (and false) for every other open.
         */
        val remnantInitEph: ByteArray? = null,
        val remnantInitAt: Long? = null,
        val remnantInitClassical: Boolean = false,
    )

    /**
     * Phase two: re-opens on fresh state under the session lock and, on success, persists the ratchet
     * delta and runs [onOpened] (the caller's row write) in the same enclosing Room transaction —
     * callers MUST wrap this call in `db.withWriteTransaction { }` when they persist anything alongside it.
     * [onOpened] is told which root the frame opened under ([OpenedUnder]), read from this very open.
     * Returns false when the frame no longer opens (a concurrent delivery already consumed it, or
     * state moved on) — benign; the caller's exists/isNew gates make the visible outcome idempotent.
     */
    @Suppress("LongParameterList") // peekOpen's frame inputs, which this re-opens under the lock, and the row write
    suspend fun commitOpen(
        selfNodeId: String,
        peerId: String,
        peerIkPub: ByteArray,
        wireHeader: RatchetHeader,
        nonce: ByteArray?,
        ct: ByteArray,
        aad: ByteArray,
        now: Long,
        frameSentAt: Long? = null,
        onOpened: suspend (OpenedUnder) -> Unit,
    ): Boolean {
        var before: ScopeView? = null
        var after: ScopeView? = null
        val kept = keptIfPinned(peerId)
        val committed =
            locked {
                val header = headerOf(wireHeader)
                val ctx = contextFor(selfNodeId, peerId, peerIkPub, header, now, frameSentAt, kept)
                val outcome = openWith(ctx, header, nonce, ct, aad, now)
                if (outcome !is RatchetEngine.OpenOutcome.Opened) return@locked false
                store.applyOpen(peerId, outcome.delta, headerSe = header.se, headerN = header.n)
                // The caller's row write first, the in-memory stamps after it: a write that throws rolls the
                // transaction back, and a stamp set ahead of it would outlive the session row it describes — a
                // replacement floor started, or an answer recorded, for a frame that still opens as new (#141
                // finding 11). Still under the lock, so no other open reads the session without its stamps.
                val activeTag = RatchetCrypto.rootTag(outcome.delta.session.root)
                val openedTag = outcome.delta.openedRootTag ?: activeTag
                onOpened(
                    OpenedUnder(
                        rootTag = openedTag,
                        active = openedTag == activeTag,
                        abandonedOwnInitAt = outcome.delta.abandonedOwnInitAt,
                        abandonedOwnReset = outcome.delta.abandonedOwnReset,
                        // Only a classical init of ours (revision 26, F2): a lost crossing over our own v4 re-root re-sends
                        // nothing, since the peer reads that init's frames through the v4 remnant read.
                        abandonedOwnRootTag =
                            ctx.session
                                ?.takeIf { outcome.delta.abandonedOwnInitAt != null && !it.rootIsPq }
                                ?.let { RatchetCrypto.rootTag(it.root) },
                        remnantInitEph = outcome.delta.remnantInit?.eph,
                        remnantInitAt = outcome.delta.remnantInit?.at,
                        remnantInitClassical = outcome.delta.remnantInit?.let { it.pq == null } == true,
                    ),
                )
                // The responder's `pqRoots` (contract §10, revision 7): an establish or a replacement under a v4 init, never a
                // reclaim or an init already resolved (the engine sets it only where it adopts).
                if (outcome.delta.adoptedPqRoot) onPqRoot()
                if (outcome.delta.purgePeerRecvState) {
                    // A replacement was adopted: start its rate-limit window and clear the reset heuristic —
                    // the session is fresh, old failures are moot.
                    synchronized(lastReplacementAt) { lastReplacementAt[peerId] = now }
                    synchronized(undecryptable) { undecryptable.remove(peerId) }
                    bumpRootGeneration(peerId)
                }
                // A reclaim (rule C) is our init answered too: the peer adopted it, as a replacement of the root we lost
                // to, no later than it sealed this frame, so its floor runs as after any answer.
                if (answeredOurInit(ctx.session, outcome.delta.session) || outcome.delta.reclaimed) {
                    synchronized(confirmedAt) { confirmedAt[peerId] = now }
                    if (outcome.delta.reclaimed || peerReplacedWith(checkNotNull(ctx.session))) {
                        synchronized(replacedAt) { replacedAt[peerId] = now }
                    }
                }
                if (outcome.delta.reclaimed) {
                    log("reclaimed our own init with $peerId: the peer sealed under it as responder (ADR 2026-10.4mjm)")
                    onReclaimed(peerId)
                }
                before = scopeView(ctx.session)
                after = scopeView(outcome.delta.session)
                true
            }
        if (committed) reportRootChange(peerId, before, after)
        return committed
    }

    /**
     * Seals one outbound DM under the peer's session, creating it (X3DH against [peerSpk]) on first
     * use and advancing epochs per the engine's rules. Runs read → seal → persist atomically under the
     * session lock and returns the finished [EncEnvelope] — v2, or v3 when [scheme] says the peer reads it
     * (the caller decides that from the pinned profile, and [plaintext] must already be laid out for the
     * scheme it names — `MessageContent.sealBytes`); the caller floods it and saves its own
     * plaintext row afterwards (a crash between this commit and the flood is just a chain hole the
     * receiver's skipped-key path absorbs — nothing received can be lost, unlike the open side).
     *
     * Returns null — nothing persisted — when it cannot seal: a first send with [peerSpk] null; a session we
     * initiated before the init's prekey was recorded as its base, at an epoch boundary after the peer's pinned
     * prekey moved on ([RatchetEngine.prekeyBase], #174); or a key X25519 refuses — a low-order point the peer
     * signed as its prekey, or one in its identity bundle (#172). Tink throws there, and a throw used to crash
     * the chat screen and end the mesh's neighbour watcher. Callers treat null as "fall back": a chat to v1,
     * which the peer can always read, a ctl to its cleartext form, a seed to the v1 group message.
     *
     * [confirmedOnly] seals only under a session that is already confirmed, and returns null otherwise — no session,
     * our own first-contact init, or our own reset still unanswered — so the frame never carries an init. Read under
     * the same lock as the seal, so a session forgotten or re-rooted between a caller's check and the seal cannot turn
     * it into an initiation. For a frame that must never open a session or ride one the peer may not hold yet (a scope
     * config, docs/SPOOL_PROTOCOL.md §5): an unflagged copy of a reset's init meets the peer's hour-long incidental
     * floor (#90, ADR 2026-10.j67x).
     *
     * [guard] runs first inside the same critical section (transaction outer, mutex inner), and false seals nothing and
     * persists nothing: for a seal whose right to go out rests on state another writer can change between the caller's
     * check and the lock — the group walkie's pairwise here, which re-reads the member's standing in the group and this
     * phone's current talk key there (ADR 2026-11.ry36's amendment of 2026-11-27), as `GroupRatchetSessions.sealGroup`'s
     * roster read does for the group seal. It may read the store's database, which joins the transaction, and must not
     * take the mutex or seal.
     *
     * **The version is the row's, not the caller's** (the pqxdh contract §6, revision 1). [scheme] and [plaintext] are the
     * caller's classical choice — v2, or v3 where the peer reads it — and the seal keeps it only while the session's own
     * init is classical or confirmed. While our post-quantum init is unconfirmed ([RatchetEngine.sealsV4]) every frame is
     * v4, whose plaintext is the named `MessageContent`: [plaintext] itself when [scheme] is v2 (the named layout), else
     * [named]'s. A compact plaintext with no [named] layout is never sealed v4: null, nothing persisted. Decided under the
     * same lock as the seal, so a session re-rooted between a caller's read and the seal can't take the compact form.
     * [allowV4] false seals nothing at all where the row needs v4 (the walkie's unsigned talk chunk, which no v4 may be).
     *
     * **The lock** (contract §8): toward a peer whose post-quantum key is pinned this never mints a classical init —
     * a peer we are not ready toward gets null with no session (the caller's DM waits while `KeyExchange` asks), never a
     * v1 frame either (the caller's gate). Sealing on a classical root we already hold goes on until our re-root goes out.
     */
    @Suppress("LongParameterList") // the seal's inputs, its scheme, and the two refusals judged under its lock
    suspend fun sealDm(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
        scheme: Int = EncEnvelope.VERSION_RATCHET,
        confirmedOnly: Boolean = false,
        named: (() -> ByteArray)? = null,
        allowV4: Boolean = true,
        guard: (suspend () -> Boolean)? = null,
    ): EncEnvelope? =
        sealDmTagged(
            peerId,
            peerIkPub,
            peerSpk,
            plaintext,
            aad,
            now,
            scheme,
            confirmedOnly,
            named = named,
            allowV4 = allowV4,
            guard = guard,
        )?.envelope

    /**
     * A sealed DM and the [RatchetCrypto.rootTag] of the session root it was sealed under — the root of the session
     * this very seal committed, read inside the same critical section, so the first-contact seal that initiates the
     * session names that session's root. The tag is the era a caller files the frame under (the sealed receipt's
     * re-ack ledger, ADR 2026-10.8hn6); the root itself never leaves the facade. Compare it with [rootTagFor], never with
     * a [sessionFor] read after the seal: a reset adopted on the other delivery plane can commit in between.
     *
     * [confirmed] is whether the session this seal ran under was already confirmed — one the peer started, or ours once
     * it answered — so the frame carries no init. Read in the same critical section for the same reason: the sender
     * records it on its own DM's row (`MessageEntity.sealedConfirmed`, #301), and a later read can see another era.
     */
    class TaggedSeal(
        val envelope: EncEnvelope,
        val rootTag: Long,
        val confirmed: Boolean,
        /**
         * The post-quantum re-root this seal sent first (contract §9: a phone sends the re-root and then seals its frame on
         * the new session), sealed in the same critical section; the caller floods it before [envelope], under the id the
         * [PqReRootFrame] it handed in names. Null when no re-root went.
         */
        val reRoot: EncEnvelope? = null,
    )

    /**
     * What a seal that may re-root needs for the re-root's own frame (contract §9): the AAD of a fresh frame id and the
     * plaintext of a `CTL_PQ_ROOT` with no other field (the named layout, which v4 seals). Handed in by the one caller that
     * floods a frame of its own ahead of the sealed DM ([sealDmTagged]); every other seal re-roots never. [flood] is handed
     * the committed re-root after the lock, before the seal returns, whether or not the frame behind it sealed: a re-root
     * that went into the row must reach the peer (the stage 3 crypto review).
     */
    class PqReRootFrame(
        val aad: ByteArray,
        val plaintext: ByteArray,
        // The re-root and, when it abandoned our own pending classical init, that init's root tag
        // ([ResetSeal.Sealed.abandonedRootTag]): the caller then owes the unacked window's re-seal and the ticks' re-ack.
        val flood: suspend (reRoot: EncEnvelope, abandonedRootTag: Long?) -> Unit = { _, _ -> },
    )

    /**
     * [sealDm], returning the root tag of the session the seal committed alongside the envelope ([TaggedSeal]).
     *
     * With [pqReRoot], the next-seal re-root (contract §9, revision 1): toward a peer we are ready toward, over a classical
     * root, the seal first re-roots (a v4 init, `FLAG_RESET`, `CTL_PQ_ROOT`, [ResetCause.PQ_ROOT]'s plan and floors) and then
     * seals [plaintext] on the new session, both in this one critical section — the mutex is not re-entrant, so the two can
     * never be two calls. A re-root the plan declines leaves the seal on the classical root, as before. Never with
     * [confirmedOnly], whose frame must not ride an init.
     */
    @Suppress("LongParameterList") // as [sealDm]
    suspend fun sealDmTagged(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
        scheme: Int = EncEnvelope.VERSION_RATCHET,
        confirmedOnly: Boolean = false,
        named: (() -> ByteArray)? = null,
        allowV4: Boolean = true,
        pqReRoot: PqReRootFrame? = null,
        guard: (suspend () -> Boolean)? = null,
    ): TaggedSeal? {
        require(pqReRoot == null || !confirmedOnly) { "a confirmed-only seal never re-roots" }
        val kept = keptIfPinned(peerId)
        var before: ScopeView? = null
        var after: ScopeView? = null
        var reRooted: ResetSeal.Sealed? = null
        val sealed =
            locked {
                if (guard != null && !guard()) return@locked null
                val existing = store.session(peerId)
                if (confirmedOnly && existing?.confirmed != true) return@locked null
                before = scopeView(existing)
                val plain = Plain(scheme, plaintext, named)
                // Only when the frame behind it can go v4: a re-root whose frame then could not seal would leave the
                // peer to learn the new root from our next frame's init alone, under its hour-long incidental floor.
                val reRoot = pqReRoot?.takeIf { allowV4 }?.let { reRootAtSeal(existing, peerId, peerIkPub, peerSpk, it, plain, now) }
                reRooted = reRoot
                val current = if (reRoot != null) store.session(peerId) else existing
                val committed = sealUnderLock(current, peerId, peerIkPub, peerSpk, plain, aad, now, kept, allowV4)
                if (committed == null && reRoot != null) log("re-rooted toward $peerId and its frame did not seal: the init rides the next")
                after = scopeView(committed?.session ?: current)
                committed?.let {
                    Committed(
                        TaggedSeal(it.tagged.envelope, it.tagged.rootTag, it.tagged.confirmed, reRoot?.envelope),
                        it.session,
                    )
                }
            }
        // A responder's first ever seal ends [neverSealed]: the one way a seal moves the view; a re-root moves the root.
        if (sealed != null) reportSealChange(peerId, before, after) else reportRootChange(peerId, before, after)
        // After the lock, before the frame behind it can go: the re-root floods first, and floods even when that frame failed.
        reRooted?.let { pqReRoot?.flood?.invoke(it.envelope, it.abandonedRootTag) }
        return sealed?.tagged
    }

    /**
     * The next-seal re-root ([sealDmTagged]'s [PqReRootFrame]), under the caller's lock with [existing] read: the sealed
     * re-root, or null when none is owed (no session, not ready, a root already post-quantum) or its plan declined.
     */
    @Suppress("LongParameterList", "ReturnCount") // the seal's inputs; each reason none is owed is its own early return
    private suspend fun reRootAtSeal(
        existing: RatchetEngine.SessionState?,
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        frame: PqReRootFrame,
        plain: Plain,
        now: Long,
    ): ResetSeal.Sealed? {
        if (existing == null || existing.rootIsPq || peerSpk == null) return null
        if (plain.forVersion(EncEnvelope.VERSION_DM_PQ) == null) return null
        val kem = pqPeer(peerId).kem ?: return null
        return pqReRootUnderLock(existing, peerId, peerIkPub, peerSpk, kem, frame.plaintext, frame.aad, now) as? ResetSeal.Sealed
    }

    /**
     * Seals the post-quantum **re-root** toward [peerId] at once (contract §9, the smaller id's paced re-root; `MeshManager`
     * paces it): a v4 init with `FLAG_RESET` carrying [plaintext], a `CTL_PQ_ROOT` with no other field. Owed only while we
     * are ready toward the peer and hold a session with it whose root is classical, judged here under the lock; else
     * [ResetSeal.Declined]. [ResetCause.PQ_ROOT]'s plan keeps the receiver's minute floor and qerd's declines, and the seal
     * stamps `lastResetSentAt` as any re-root does — never `lastUnreadableResetAt`: a re-root is not a reset for our own
     * 6 h undecryptable floor (contract §9, revision 1).
     */
    suspend fun sealPqReRoot(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
    ): ResetSeal {
        var before: ScopeView? = null
        var after: ScopeView? = null
        val result =
            locked {
                peerSpk ?: return@locked ResetSeal.NoPrekey
                val old = store.session(peerId)
                if (old == null || old.rootIsPq) return@locked ResetSeal.Declined("no classical session to re-root")
                val kem = pqPeer(peerId).kem ?: return@locked ResetSeal.Declined("not ready toward the peer")
                before = scopeView(old)
                pqReRootUnderLock(
                    old,
                    peerId,
                    peerIkPub,
                    peerSpk,
                    kem,
                    plaintext,
                    aad,
                    now,
                ).also { after = scopeView(store.session(peerId)) }
            }
        if (result is ResetSeal.Sealed) reportRootChange(peerId, before, after)
        return result
    }

    /**
     * [ResetCause.PQ_ROOT]'s plan: [resetPlan]'s, but never inside the reset floor over our own classical reset still
     * unanswered ([replacesOwnClassicalReset], §9's pending classical reset: a restore's marked first contact and a reset
     * from no session included, whatever the previous-root slot holds). A re-root is never urgent, and one now would drop
     * the root that reset's answer and the peer's re-seal ride under (the stage 3 crypto review); the peer may also have
     * adopted the marked init, and a re-root inside its replacement floor would meet that floor and be held there only in
     * memory. This floor runs before [resetPlan]'s superseded-prekey rule (the pqxdh contract §7, revision 42: a re-root
     * takes the floor rule first); past the floor a superseded prekey re-roots, carrying `CTL_SESSION_RESET` over the
     * pending reset ([pqReRootUnderLock]). Before revision 42 the check read [pendingResetInit], which needs a replaced
     * root and an unmarked stamp, so a restore's marked first contact under a superseded `pkid` re-rooted at once, inside
     * the peer's floor. The next seal or the 60 s tick tries again once the floor ends. And,
     * holding the classical root as its responder, never until our own clock passes its `establishedAt` (the peer's clock)
     * by [Protocol.MAX_FUTURE_SKEW_MS] (revision 11): before that the peer may read our init's `at` as stale and keep S0.
     */
    private fun pqReRootPlan(
        peerId: String,
        old: RatchetEngine.SessionState,
        peerSpk: RatchetEngine.PeerPrekey,
        now: Long,
        kem: RatchetEngine.PeerKemPrekey,
    ): ResetPlan =
        if (replacesOwnClassicalReset(old) && now - old.lastResetSentAt < resetFloorMs()) {
            ResetPlan.Decline("our reset is still on its way", DeclineKind.FLOORED)
        } else if (!old.weAreInitiator && now <= old.establishedAt + Protocol.MAX_FUTURE_SKEW_MS) {
            // The responder waits out the skew (the pqxdh contract §9, revision 11): its `establishedAt` is the peer's clock,
            // which judges our re-root's `at` stale (`init.at <= establishedAt`) while ours runs behind it.
            ResetPlan.Decline("the classical root's stamp is still ahead of our clock")
        } else {
            resetPlan(peerId, old, peerSpk, now, ResetCause.PQ_ROOT, kem)
        }

    /** [sealPqReRoot]'s body under the lock: [ResetCause.PQ_ROOT]'s plan, then the v4 re-root or the decline. */
    @Suppress("LongParameterList") // the re-root's inputs, as [reRoot]'s
    private suspend fun pqReRootUnderLock(
        old: RatchetEngine.SessionState,
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey,
        kem: RatchetEngine.PeerKemPrekey,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
    ): ResetSeal =
        when (val plan = pqReRootPlan(peerId, old, peerSpk, now, kem)) {
            is ResetPlan.Decline -> {
                ResetSeal.Declined(plan.reason, plan.kind)
            }

            // A marker is never a re-root: the plan's own KEM rule re-roots a classical pending init toward a ready peer.
            ResetPlan.Mark -> {
                ResetSeal.Declined("a marker is not a re-root")
            }

            // The pqxdh contract §8 (A), the coordinator's ruling: a re-root over our own pending classical reset carries
            // that reset's ask (`CTL_SESSION_RESET`, so the peer runs its reset arm) in place of `CTL_PQ_ROOT`; and over any
            // pending classical init of ours, the caller re-seals our unacked window under the new root.
            ResetPlan.ReRoot -> {
                val content = if (replacesOwnClassicalReset(old)) RESET_ASK else plaintext
                when (val sealed = reRoot(peerId, old, peerIkPub, peerSpk, content, aad, now, kem, ResetCause.PQ_ROOT)) {
                    is ResetSeal.Sealed -> {
                        val abandoned = old.takeIf { replacesOwnClassicalInit(it) }?.let { RatchetCrypto.rootTag(it.root) }
                        ResetSeal.Sealed(sealed.envelope, sealed.reRooted, reSealsWindow = abandoned != null, abandonedRootTag = abandoned)
                    }

                    else -> {
                        sealed
                    }
                }
            }
        }

    /** Whether [old] is our own classical init still unanswered — a first contact or a reset: a re-root abandons it. */
    private fun replacesOwnClassicalInit(old: RatchetEngine.SessionState): Boolean =
        old.weAreInitiator && !old.confirmed && old.initKct == null

    /** [replacesOwnClassicalInit] for our own classical **reset** (or its marker): its stamp is at or past its init's. */
    private fun replacesOwnClassicalReset(old: RatchetEngine.SessionState): Boolean =
        replacesOwnClassicalInit(old) && old.lastResetSentAt > 0L && old.lastResetSentAt >= old.establishedAt

    /** What [sealAnswer] made of one ctl: sealed, declined (nothing to answer under yet), or impossible as [sealDm]'s null. */
    sealed interface AnswerSeal {
        /** Sealed, with the [RatchetCrypto.rootTag] of the root the seal committed under — [TaggedSeal.rootTag]'s era. */
        class Sealed(
            val env: EncEnvelope,
            val rootTag: Long,
        ) : AnswerSeal

        /**
         * No session with the peer, or only our own init still unanswered: a frame sealed now would carry an init — a
         * fresh X3DH, or an unflagged copy of our first contact or our reset (#90). Nothing is persisted, and the caller
         * must neither fall back to a cleartext or v1 form (a sealed tick is never downgraded, ADR 018) nor drop what it
         * owes for good: it waits for the session to be answered.
         */
        data object Declined : AnswerSeal

        /**
         * Under a session the peer holds, the seal still failed: a key X25519 refuses. With no session it is never this —
         * every caller has already checked the peer reads the ratchet, and a missing or undecodable prekey is [Declined],
         * so a compact-first DM never draws a cleartext receipt that purges its signed copy from every carrier.
         */
        data object CannotSeal : AnswerSeal

        /**
         * A tick with a gate ([sealCtl]'s `acceptedPeer`) toward a peer we are **quiet** toward: we hold its session as
         * responder and have never sealed on it ([neverSealed]), and the user has not accepted it (ADR 2026-12.ajfq, #377).
         * Nothing is persisted and the ratchet does not step, so the row stays never-sealed and the peer's init stays
         * unanswered, as the intro answer gate holds it (ADR 2026-11.sc3w). A seal here would confirm the peer and end
         * [neverSealed], which opens that gate's sealed-before clause with no act of the user's. The caller sends what it
         * would have sent in the clear where one exists (a delivery tick's cleartext receipt) or nothing at all (a seed
         * ack, a key request): never a decline that holds it.
         */
        data object Quiet : AnswerSeal
    }

    /**
     * Seals a ctl that **answers** the peer — a ✓✓ or a reaction to a DM a compact LoRa copy delivered (ADR 2026-10.x9fa)
     * — only under a session the peer already holds: one we hold as responder, or ours once they answered it. Decided
     * here, under the lock, never by a caller's pre-check. A compact copy carries no init, so the first frame we answer
     * with must not start one: every LoRa first contact would be a both-initiate race, and a race leaves frames carrying
     * the loser's init in custody for a day — which, re-served to a node that has since restored and sent its flagged
     * reset, wins `resolveRace` against that reset and splits the pair (`RestoreLabTest` with boards, seed 2000).
     */
    suspend fun sealAnswer(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
        scheme: Int = EncEnvelope.VERSION_RATCHET,
        rideOwnFirstContact: Boolean = false,
        named: (() -> ByteArray)? = null,
    ): AnswerSeal {
        val kept = keptIfPinned(peerId)
        var before: ScopeView? = null
        var after: ScopeView? = null
        val answer =
            locked {
                val existing = store.session(peerId)
                if (existing == null || declinesOwnInit(existing, rideOwnFirstContact)) return@locked AnswerSeal.Declined
                val sealed =
                    sealUnderLock(existing, peerId, peerIkPub, peerSpk, Plain(scheme, plaintext, named), aad, now, kept)
                        ?: return@locked AnswerSeal.CannotSeal
                before = scopeView(existing)
                after = scopeView(sealed.session)
                AnswerSeal.Sealed(sealed.tagged.envelope, sealed.tagged.rootTag)
            }
        // A receipt is usually a responder's first seal (ADR 2026-11.sc3w): it ends [neverSealed] and moves the view.
        if (answer is AnswerSeal.Sealed) reportSealChange(peerId, before, after)
        return answer
    }

    /**
     * Whether [sealAnswer] declines under [existing], a session we hold: only while our own init is unanswered. With
     * [rideOwnFirstContact] a first-contact init (no reset stamp: a plain `sealDm` init leaves `lastResetSentAt` 0) is
     * ridden — the re-seal of a receipt whose own first seal minted that init (ADR 2026-10.8hn6 rule 5 after a v1 first
     * contact, x9fa's 2026-10-29 amendment). It carries an init the peer already has in custody, so it starts no race;
     * our reset, re-rooted, marked or a restore's, is declined whatever the flag (#90's incidental floor). The flag rides
     * any unconfirmed init of ours with no reset stamp, a race-kept winner's included: nothing on the row tells that one
     * from a first contact's, and declining both would turn rule 5 off again. Re-served to a restored race loser, that
     * receipt is #189's second door, closed at the loser by rule C (ADR 2026-10.4mjm), not here.
     */
    private fun declinesOwnInit(
        existing: RatchetEngine.SessionState,
        rideOwnFirstContact: Boolean,
    ): Boolean = existing.weAreInitiator && !existing.confirmed && (!rideOwnFirstContact || existing.lastResetSentAt > 0L)

    /**
     * [sealAnswer] when [answer], else [sealDm] read as an [AnswerSeal]: the one call a ctl sender that may be either makes.
     *
     * [acceptedPeer] gates a seal that is not an answer on our standing toward the peer (ADR 2026-12.ajfq, #377): a delivery
     * tick for the peer's room, group or commons post, an ack of its group seed, a group key request. Each of those sealed
     * under a responder row we have never sealed on would confirm the peer's intro and end [neverSealed] on our own, so
     * toward a peer the gate does not accept, while the row is never-sealed, the seal is refused as [AnswerSeal.Quiet].
     * The gate is the acceptance half of the intro answer gate (`AcceptanceSnapshot.acceptsPeer`), read outside the lock
     * and only when such a row exists. Null — every other caller — seals exactly as [sealDm] does. Never with [answer]: an
     * answer already seals only under a session the peer holds, and the DM ✓✓ stays sc3w's accepted cost.
     */
    @Suppress("LongParameterList") // the seal's inputs, its scheme, and the two ways a ctl may be held back
    suspend fun sealCtl(
        answer: Boolean,
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
        scheme: Int,
        rideOwnFirstContact: Boolean = false,
        // The named `MessageContent` layout of [plaintext], for a row that seals v4 ([sealDm]'s version rule); null when
        // [plaintext] already is it (a v2 [scheme]).
        named: (() -> ByteArray)? = null,
        acceptedPeer: (suspend () -> Boolean)? = null,
    ): AnswerSeal {
        require(acceptedPeer == null || !answer) { "an answer is never gated on acceptance" }
        return when {
            answer -> {
                sealAnswer(peerId, peerIkPub, peerSpk, plaintext, aad, now, scheme, rideOwnFirstContact, named)
            }

            acceptedPeer != null -> {
                sealUnlessQuiet(peerId, peerIkPub, peerSpk, Plain(scheme, plaintext, named), aad, now, acceptedPeer)
            }

            else -> {
                sealDmTagged(peerId, peerIkPub, peerSpk, plaintext, aad, now, scheme, named = named)
                    ?.let { AnswerSeal.Sealed(it.envelope, it.rootTag) }
                    ?: AnswerSeal.CannotSeal
            }
        }
    }

    /**
     * [sealCtl] with its gate. Quietness is decided under the lock from the row the seal would use; acceptance is read
     * outside it ([exportsQuiet]'s precedent: a DataStore read cannot join the transaction, and nothing that may re-take
     * [mutex] runs under it), only once a never-sealed row was seen, and the lock is then taken once more. A row that
     * stopped being never-sealed in between seals; one that vanished seals as [sealDm] does from nothing (an X3DH init: a
     * tick with no session is unchanged). A stale acceptance read costs one frame at most: a tick sent in the clear that
     * could have sealed, or one first seal the user had just allowed. `sendEpoch` only rises, so it never goes the other
     * way.
     */
    @Suppress("LongParameterList") // as [sealCtl]
    private suspend fun sealUnlessQuiet(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: Plain,
        aad: ByteArray,
        now: Long,
        acceptedPeer: suspend () -> Boolean,
    ): AnswerSeal {
        val kept = keptIfPinned(peerId)

        // One pass under the lock with acceptance as known so far ([accepted] null: not read yet). Null back: a
        // never-sealed row with acceptance unknown, so read it outside the lock and pass once more.
        suspend fun pass(accepted: Boolean?): AnswerSeal? {
            var before: ScopeView? = null
            var after: ScopeView? = null
            val outcome: AnswerSeal? =
                locked {
                    val existing = store.session(peerId)
                    if (existing != null && neverSealed(existing) && accepted != true) {
                        return@locked if (accepted == false) AnswerSeal.Quiet else null
                    }
                    val sealed =
                        sealUnderLock(existing, peerId, peerIkPub, peerSpk, plaintext, aad, now, kept)
                            ?: return@locked AnswerSeal.CannotSeal
                    // From this pass's row, the one the seal committed over.
                    before = scopeView(existing)
                    after = scopeView(sealed.session)
                    AnswerSeal.Sealed(sealed.tagged.envelope, sealed.tagged.rootTag)
                }
            // As [sealDmTagged]: a responder's first ever seal ends [neverSealed], the one way a seal moves the view.
            if (outcome is AnswerSeal.Sealed) reportSealChange(peerId, before, after)
            return outcome
        }
        return pass(accepted = null) ?: checkNotNull(pass(accepted = acceptedPeer())) { "a pass with acceptance known decides" }
    }

    /** What [sealUnderLock] committed: the caller's [TaggedSeal] and the session row as it now stands, for the view compare. */
    private class Committed(
        val tagged: TaggedSeal,
        val session: RatchetEngine.SessionState,
    )

    /**
     * One seal's plaintext as the caller laid it out ([bytes] for [scheme], v2 or v3) and, where that is the compact
     * layout, the named one [named] gives: the version is picked under the lock ([sealUnderLock]), so the caller hands both
     * and never the version (the pqxdh contract §6, revision 1). The named layout is built once, on demand.
     */
    private class Plain(
        val scheme: Int,
        val bytes: ByteArray,
        named: (() -> ByteArray)?,
    ) {
        init {
            require(scheme == EncEnvelope.VERSION_RATCHET || scheme == EncEnvelope.VERSION_DM_V3) { "not a classical DM scheme: $scheme" }
        }

        private val namedBytes: ByteArray? by lazy { if (scheme == EncEnvelope.VERSION_RATCHET) bytes else named?.invoke() }

        /** The plaintext laid out for [version]: the caller's own for its [scheme], the named layout for v4, else null. */
        fun forVersion(version: Int): ByteArray? =
            when (version) {
                scheme -> bytes
                EncEnvelope.VERSION_DM_PQ -> namedBytes
                else -> null
            }
    }

    /**
     * [sealDmTagged]'s body, the caller holding [locked] and having read [existing]: the envelope and the root it committed
     * under. The version comes from the row here ([RatchetEngine.sealsV4]), never the caller (see [sealDm]); and toward a
     * locked peer ([PqPeer.locked]) no classical init is minted — no session and not ready seals nothing (contract §8).
     */
    @Suppress("ReturnCount", "LongParameterList") // each refusal is its own early return; the seal's inputs
    private suspend fun sealUnderLock(
        existing: RatchetEngine.SessionState?,
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: Plain,
        aad: ByteArray,
        now: Long,
        // [keptIfPinned]'s answer, read before the lock.
        kept: Boolean,
        allowV4: Boolean = true,
    ): Committed? {
        val initiation =
            if (existing == null) initiateUnderLock(peerId, peerIkPub, peerSpk, plaintext, kept, allowV4, now) ?: return null else null
        val session = initiation?.session ?: existing ?: return null
        val v4 = RatchetEngine.sealsV4(session)
        if (v4 && !allowV4) return null
        val version = if (v4) EncEnvelope.VERSION_DM_PQ else plaintext.scheme
        val bytes = plaintext.forVersion(version)
        if (bytes == null) {
            log("no seal to $peerId: its session seals v4 and the caller gave no named layout")
            return null
        }
        val base = engine.prekeyBase(session, peerSpk)
        val sealed =
            refusedAsNull(peerId) { engine.seal(session, bytes, aad, base, now, v3 = version == EncEnvelope.VERSION_DM_V3) }
                ?: return null
        store.commitSend(sealed.session, initiation?.epoch ?: sealed.newLocalEpoch)
        // The initiator's `pqRoots` (contract §10, revision 7): counted in the commit of the seal that minted the v4 session.
        if (initiation != null && initiation.session.rootIsPq) onPqRoot()
        val envelope = envelopeOf(sealed, version)
        // Read from the seal itself, inside the lock that committed it (ADR 2026-10.8hn6): never from a later sessionFor.
        return Committed(TaggedSeal(envelope, RatchetCrypto.rootTag(sealed.session.root), confirmed = session.confirmed), sealed.session)
    }

    /**
     * [sealUnderLock]'s first-contact init, under its lock, or null — nothing persisted — when none may be minted: no prekey;
     * toward a locked peer we are not ready toward, any (the lock, contract §8: the DM waits while we ask); toward a ready
     * peer, one whose frame could not go v4 ([allowV4] false, or no named layout); or a key X25519 or the KEM refuses.
     * Post-quantum exactly while we are ready toward the peer (contract §7).
     */
    @Suppress("LongParameterList", "ReturnCount") // the seal's inputs; each refusal is its own early return
    private suspend fun initiateUnderLock(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: Plain,
        kept: Boolean,
        allowV4: Boolean,
        now: Long,
    ): RatchetEngine.Initiation? {
        peerSpk ?: return null
        val pq = pqFor(peerId, kept)
        if (pq.locked && pq.kem == null) {
            log("no init to $peerId: its post-quantum key is pinned and we are not ready toward it (asking)")
            return null
        }
        if (pq.kem != null && (!allowV4 || plaintext.forVersion(EncEnvelope.VERSION_DM_PQ) == null)) return null
        // Read outside the catch: only X25519's refusal of a peer key is "cannot seal", never our own key store.
        val ownIk = dhIdentityPriv()
        return refusedAsNull(peerId) { engine.initiate(peerId, ownIk, peerIkPub, peerSpk, now, pq.kem) }
    }

    /**
     * The envelope of one [sealed] frame at [version], the one place a DM ratchet envelope is built: the header as sealed
     * (its flags already bound where the form binds them), the init with its KEM half when it has one, and `nonce` and
     * `keys` empty on the derived-nonce forms (v3, v4), never left out, so every shipped build decodes and carries it.
     */
    private fun envelopeOf(
        sealed: RatchetEngine.SealResult,
        version: Int,
    ): EncEnvelope {
        val h = sealed.header
        check((version == EncEnvelope.VERSION_DM_PQ) == (h.init?.pq != null)) { "v4 is exactly the form of a post-quantum init" }
        return EncEnvelope(
            v = version,
            nonce = sealed.nonce ?: ByteArray(0),
            ct = sealed.ct,
            keys = emptyList(),
            r = RatchetHeader(se = h.se, ek = h.ek, pe = h.pe, n = h.n, init = wireInitOf(h.init), flags = h.flags),
        )
    }

    /**
     * The [RatchetCrypto.rootTag] of the session root held for [peerId] now, or null with no session — one locked read,
     * the era a [TaggedSeal]'s tag is compared against (ADR 2026-10.8hn6). The root itself never leaves the facade.
     */
    suspend fun rootTagFor(peerId: String): Long? = locked { store.session(peerId)?.root?.let(RatchetCrypto::rootTag) }

    /**
     * Records an undecryptable v2 frame ([RatchetEngine.OpenOutcome.Failed.NO_SESSION] /
     * [RatchetEngine.OpenOutcome.Failed.EPOCH_GONE] / [RatchetEngine.OpenOutcome.Failed.AEAD_FAIL]) from a
     * pinned peer and decides whether a session reset is due: at least [RESET_DISTINCT_FRAMES] **distinct**
     * frame ids (custody re-serves the same frame endlessly — one stuck frame must not trigger anything),
     * and not more often than [RESET_MIN_INTERVAL_MS] per peer (persisted on the session row where one
     * exists, so restarts don't bypass it; the in-memory fallback covers the no-session case).
     *
     * `AEAD_FAIL` is the split-brain case — both sides hold a session and the roots disagree — and unlike
     * the other two it never resolves on its own, so it must be able to trigger a reset like they do.
     *
     * The distinct-id rule bounds one stuck frame, not a stuck *era*: a re-served backlog is many distinct
     * ids and walks straight through it. Callers must therefore gate on liveness first — see
     * `InboundPipeline.isLiveEvidence`, and [retiredBase] for an `EPOCH_GONE` — so frames that were
     * unreadable before they arrived never reach this counter at all.
     */
    suspend fun noteUndecryptable(
        peerId: String,
        frameId: String,
        now: Long,
    ): Boolean {
        val distinct =
            synchronized(undecryptable) {
                val ids = undecryptable.getOrPut(peerId) { LinkedHashSet() }
                ids.add(frameId)
                while (ids.size > RESET_TRACKED_FRAMES) ids.remove(ids.first())
                ids.size
            }
        if (distinct < RESET_DISTINCT_FRAMES) return false
        return unreadableFloorOpen(peerId, now)
    }

    /**
     * Whether our own 6 h undecryptable floor toward [peerId] is open at [now] ([RESET_MIN_INTERVAL_MS]): since the last
     * reset that starts it — `lastUnreadableResetAt` on the row, which every reset cause but the post-quantum re-root
     * writes (contract §9, revision 1), or the in-memory stamp for a peer with no row.
     */
    private suspend fun unreadableFloorOpen(
        peerId: String,
        now: Long,
    ): Boolean {
        val persisted = store.session(peerId)?.lastUnreadableResetAt ?: 0L
        val inMemory = synchronized(lastResetSentAt) { lastResetSentAt[peerId] ?: 0L }
        return now - maxOf(persisted, inMemory) >= RESET_MIN_INTERVAL_MS
    }

    /**
     * Whether a counted downgrade refusal from [peerId] may send our reset now (the pqxdh contract §8, revision 1: a
     * threshold of one, not three): the same 6 h floor [noteUndecryptable] keeps, with no distinct-id count in front. The
     * caller has already judged the frame signed, live and in the current era (`InboundPipeline.isLiveEvidence`); qerd's
     * declines and the receiver's minute are [sealResetDm]'s.
     */
    suspend fun downgradeResetDue(
        peerId: String,
        now: Long,
    ): Boolean = unreadableFloorOpen(peerId, now)

    /** When [downgradeResetDue] opens for [peerId] (our clock): the end of the 6 h floor, what a deferred refusal waits for. */
    suspend fun downgradeResetDueAt(peerId: String): Long {
        val persisted = store.session(peerId)?.lastUnreadableResetAt ?: 0L
        val inMemory = synchronized(lastResetSentAt) { lastResetSentAt[peerId] ?: 0L }
        return maxOf(persisted, inMemory) + RESET_MIN_INTERVAL_MS
    }

    /**
     * Seals a session **reset request** toward [peerId]: the `ctl` reset marker in [plaintext], which makes the
     * peer re-seal its recent unacked DMs to us and re-send its group seeds. Stamps the outbound rate limit
     * whenever it seals. Usually that is a fresh X3DH initiation replacing any local session, carrying
     * [RatchetHeader.FLAG_RESET] (the old root drains via prevRoot; our epoch numbering restarts, and the peer's
     * replacement handling purges its stale rows).
     *
     * **A reset the peer would refuse is never sealed** (ADR 2026-09.qerd). The peer adopts a `FLAG_RESET`
     * init only a minute after the last replacement it adopted from us (`RESET_REPLACEMENT_MIN_INTERVAL_MS`),
     * and one it refuses is worse than none: we have purged the root it is still on, it drops ours as a
     * duplicate, and our own heuristic is floored for six hours. So, against the session we hold:
     *
     * - **our own init, not yet answered, against the peer's current prekey:** a plain one (a first `sealDm`)
     *   is *marked*, whatever its age — the peer may be adopting it from custody right now, and a second root
     *   would land inside the floor that adoption starts. The marker is sealed under it with its header
     *   flagged, so the peer resolves the same init idempotently or adopts it under the short floor. One that
     *   already is a reset (or was marked) is declined for a minute, then re-rooted as usual: only a fresh
     *   init outlives a peer that judges this one's `at` stale.
     * - **our own init, answered under a minute ago, on the heuristic's word ([ResetCause.UNREADABLE]):**
     *   declined. The frames that failed to open prove the peer held another session with us, so taking our
     *   init was a replacement and started its floor — no later than it sealed the answer. The heuristic fires
     *   again on the next failure. An on-demand reset has no such evidence (on first contact the peer
     *   *established*, which starts no floor) and goes out.
     * - **our own init, answered under a minute ago, which the peer took as a replacement** ([replacedAt]: a reset, a
     *   marker, a rule-C reclaim, or a race we won): declined for every cause but [ResetCause.AFTER_WIPE], whatever our
     *   role is now (amendment 2026-11-01 to ADR 2026-09.qerd, #251). The peer replaced its session to take it, and that
     *   started its floor: a second root now would drop there as `DUPLICATE` on the first one's consumed `se = 1 n = 0`
     *   row, while we sat unconfirmed with every confirmed-only path shut.
     * - **[ResetCause.AFTER_WIPE]** (the first start after a backup restore, whose ratchet tables came back
     *   empty): any session present was made since the wipe, so it only needs the marker — declined when a
     *   reset already went on it, marked otherwise, re-rooted only past a pending init against a prekey the
     *   peer has left.
     *
     * A marker seals v2 like every reset: the flag is not bound into a v2 frame's AEAD, and it goes on the
     * header only while an init rides there (the only place a receiver reads it).
     *
     * A reset's re-root purges **our own** receive state too ([RatchetStore.purgePeerRecvState]). Abandoning a root era
     * is symmetric: the peer drops its stale rows when it adopts this init, and we drop ours. Since ADR 2026-10.gcrd
     * that is hygiene: every stored chain is tagged with the root that derived it, so a dead era's row never decides
     * a frame of another. The post-quantum re-root ([sealPqReRoot]) abandons no era: it keeps our receive state and
     * numbers past every epoch we hold. So does a reset of any cause when [pqCapable] (the peer's stored profile carries
     * `CAP_PQ`) or the peer's key is pinned here: such a peer may be locked against us and refuse a classical reset as a
     * downgrade, and then it keeps sealing on the root we replaced, against the epochs we minted there. A classical peer
     * keeps ADR 027's restart at 1 and the purge, so no vector moves.
     */
    suspend fun sealResetDm(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
        cause: ResetCause = ResetCause.ON_DEMAND,
        pqCapable: Boolean = false,
    ): ResetSeal {
        var before: ScopeView? = null
        var after: ScopeView? = null
        require(cause != ResetCause.PQ_ROOT) { "a post-quantum re-root goes through sealPqReRoot" }
        val kept = keptIfPinned(peerId)
        val result =
            locked {
                peerSpk ?: return@locked ResetSeal.NoPrekey
                val old = store.session(peerId)
                before = scopeView(old)
                val pq = pqFor(peerId, kept)
                val seal =
                    when (val plan = resetPlan(peerId, old, peerSpk, now, cause, pq.kem)) {
                        is ResetPlan.Decline -> {
                            ResetSeal.Declined(plan.reason, plan.kind)
                        }

                        ResetPlan.Mark -> {
                            markReset(checkNotNull(old), peerSpk, plaintext, aad, now)
                        }

                        // The lock (contract §8): never a new classical root toward a locked peer we are not ready toward.
                        // The caller's want for its `pqkeys` is what ends the wait.
                        ResetPlan.ReRoot -> {
                            if (pq.locked && pq.kem == null) {
                                ResetSeal.Declined("the peer's post-quantum key is pinned and we are not ready toward it")
                            } else {
                                // The raw pin, not [pq]'s keep-set-bound lock (the pqxdh contract §9, F1): a pinned peer we
                                // don't keep may still have locked us, and refuse this reset as a downgrade.
                                val keepsEras = pqCapable || pqPeer(peerId).locked
                                reRoot(peerId, old, peerIkPub, peerSpk, plaintext, aad, now, pq.kem, cause, keepsEras)
                            }
                        }
                    }
                after = scopeView(store.session(peerId))
                seal
            }
        // A re-root over a session the table held moves the peer's view to the reset's pair of scopes — the new
        // root and the one it replaced, carrying the reset (ADR 2026-10.j67x) — and one from nothing exports
        // nothing; a marker or a decline leaves the view where it was. Compared, like every other writer.
        if (result is ResetSeal.Sealed) reportRootChange(peerId, before, after)
        return result
    }

    /**
     * Whether the peer, answering our init [was] held, took it as a **replacement** of a session of its own — so its reset
     * floor started (amendment to ADR 2026-09.qerd, #251). Judged on our own row as the answer lands, our clock and our
     * session: the init was a reset or a marker (`resetPlan`'s own test: a stamp at or past `establishedAt`; a plain
     * `sealDm` init leaves it 0), or we had resolved the peer's own init and won the race, which the peer resolves by
     * adopting ours and purging. A first contact the peer established is neither.
     */
    private fun peerReplacedWith(was: RatchetEngine.SessionState): Boolean =
        (was.lastResetSentAt > 0L && was.lastResetSentAt >= was.establishedAt) || was.peerInitEphPub != null

    /** Our own init answered — not a race lost to the peer's, which also confirms us but as responder. */
    private fun answeredOurInit(
        was: RatchetEngine.SessionState?,
        next: RatchetEngine.SessionState,
    ): Boolean = was?.weAreInitiator == true && !was.confirmed && next.confirmed && next.weAreInitiator

    /**
     * What [sealResetDm] should do against [old]; see its KDoc for the rules. Runs under the lock. [kem] is the peer's KEM
     * prekey while we are ready toward it (contract §7). A pending init of our own is judged in the order the pqxdh contract
     * §7 sets (revisions 1 and 37), all before the after-wipe rule, so a restore's mark is never sealed under a classical
     * init toward a ready peer:
     * 1. a superseded prekey re-roots it ([prekeySuperseded]): a marker under it may be one the peer can no longer open;
     * 2. over our own pending classical reset still inside the reset floor, toward a ready peer, any cause is declined until
     *    the floor passes: a v4 root now would meet the peer's floor and be held there only in memory, and §8's owed retry
     *    carries a counted refusal's debt;
     * 3. a classical init toward a ready peer is re-rooted, never marked: a classical marker is the form the peer's lock
     *    refuses.
     */
    @Suppress("ReturnCount") // a decision ladder, as before the KEM half
    private fun resetPlan(
        peerId: String,
        old: RatchetEngine.SessionState?,
        peerSpk: RatchetEngine.PeerPrekey,
        now: Long,
        cause: ResetCause,
        kem: RatchetEngine.PeerKemPrekey?,
    ): ResetPlan {
        if (cause == ResetCause.REMARK_OWN) return remarkPlan(old, peerSpk.id, kem, now)
        if (cause == ResetCause.RESEND_OWN) return remarkPlan(old, pinnedPkid = null, kem = kem, now = now)
        if (old == null) return ResetPlan.ReRoot
        val pendingInit = old.weAreInitiator && !old.confirmed
        if (pendingInit) ownInitFirst(old, peerSpk, now, kem)?.let { return it }
        if (cause == ResetCause.AFTER_WIPE) {
            return if (old.lastResetSentAt >
                0L
            ) {
                ResetPlan.Decline("a reset already went since the restore", DeclineKind.ALREADY_WENT)
            } else {
                ResetPlan.Mark
            }
        }
        if (pendingInit) {
            // initiate() stamps establishedAt with the same `now` a reset stamps; a plain sealDm init leaves 0.
            if (old.lastResetSentAt < old.establishedAt) return ResetPlan.Mark
            return if (now - old.lastResetSentAt < resetFloorMs()) {
                ResetPlan.Decline("our reset is still on its way", DeclineKind.FLOORED)
            } else {
                ResetPlan.ReRoot
            }
        }
        return answeredPlan(peerId, old, now, cause)
    }

    /**
     * [resetPlan]'s first three rules over our own pending init [old], in the pqxdh contract §7's order (revision 37); null
     * when none decides, and the after-wipe rule and the rest of the ladder run.
     */
    private fun ownInitFirst(
        old: RatchetEngine.SessionState,
        peerSpk: RatchetEngine.PeerPrekey,
        now: Long,
        kem: RatchetEngine.PeerKemPrekey?,
    ): ResetPlan? =
        when {
            // An init against a prekey the peer has since replaced may never be adoptable: only a fresh one heals it.
            prekeySuperseded(old, peerSpk, kem) -> {
                ResetPlan.ReRoot
            }

            // Toward a ready peer: our own pending classical reset waits out its floor, which a v4 root now would meet.
            kem == null -> {
                null
            }

            replacesOwnClassicalReset(old) && now - old.lastResetSentAt < resetFloorMs() -> {
                ResetPlan.Decline("our reset is still on its way", DeclineKind.FLOORED)
            }

            // A classical init toward a ready peer is re-rooted, never marked.
            old.initKct == null -> {
                ResetPlan.ReRoot
            }

            else -> {
                null
            }
        }

    /**
     * Whether our pending init [old] names a prekey the peer has superseded, so only a fresh init heals it ([resetPlan]'s
     * first rule): an X25519 prekey other than the pinned one, or — while we are ready toward the peer ([kem]) — a
     * post-quantum init's KEM prekey other than the pinned one (contract §7, revisions 1 and 37). A classical init toward a
     * ready peer is not superseded: it is re-rooted too, but only after the floor of our own pending reset (rule 2).
     */
    private fun prekeySuperseded(
        old: RatchetEngine.SessionState,
        peerSpk: RatchetEngine.PeerPrekey,
        kem: RatchetEngine.PeerKemPrekey?,
    ): Boolean {
        if (old.initPkid != peerSpk.id) return true
        return kem != null && old.initKct != null && old.initKpkid != kem.id
    }

    /**
     * [ResetCause.REMARK_OWN]'s and [ResetCause.RESEND_OWN]'s plan: the marker under our own unanswered reset init — still
     * against the peer's pinned prekey [pinnedPkid], unless null (a restore's re-send) — or nothing, and a new root only
     * when that init is classical and we are ready toward the peer ([kem], the pqxdh contract §7, revision 1). In
     * [resetPlan]'s order (revisions 37 and 40), except rule 1: a superseded prekey here waits for `restoreReRoot`'s own
     * floor and cap (ADR 2026-11.dgj2; revision 40), so a REMARK_OWN whose init names a superseded X25519 prekey declines
     * as before and a RESEND_OWN never checks it. Then, over our own pending classical reset still inside the reset floor
     * toward a ready peer, it declines until the floor passes; then a classical init re-roots. Runs under the lock.
     */
    private fun remarkPlan(
        old: RatchetEngine.SessionState?,
        pinnedPkid: Int?,
        kem: RatchetEngine.PeerKemPrekey?,
        now: Long,
    ): ResetPlan {
        val ownReset =
            old != null && old.weAreInitiator && !old.confirmed && old.lastResetSentAt > 0L &&
                (pinnedPkid == null || old.initPkid == pinnedPkid)
        return when {
            !ownReset -> {
                ResetPlan.Decline("no pending reset of ours to mark")
            }

            // Rule 2 (the pqxdh contract §7, revision 37): a v4 root inside our own reset's floor would meet the peer's.
            kem != null && replacesOwnClassicalReset(old) && now - old.lastResetSentAt < resetFloorMs() -> {
                ResetPlan.Decline("our reset is still on its way", DeclineKind.FLOORED)
            }

            // The pqxdh contract §7, revision 1: a pending classical init of ours toward a peer we are ready toward is
            // re-rooted (v4), never marked — a classical marker meets the lock of a peer that has pinned us.
            kem != null && old.initKct == null -> {
                ResetPlan.ReRoot
            }

            else -> {
                ResetPlan.Mark
            }
        }
    }

    /** [resetPlan] past our own pending init: the floors our init's answer started at the peer. Runs under the lock. */
    private fun answeredPlan(
        peerId: String,
        old: RatchetEngine.SessionState,
        now: Long,
        cause: ResetCause,
    ): ResetPlan =
        when {
            cause == ResetCause.UNREADABLE && old.weAreInitiator && insideFloorOf(confirmedAt, peerId, now) -> {
                ResetPlan.Decline("the peer adopted our init under a minute ago")
            }

            // The peer replaced its session with an init of ours under a minute ago: its floor refuses any new root,
            // whatever cause asks and whatever our role is now (#251); the on-demand exemption is a first contact's alone.
            // After the rule above, so a case it already decides keeps its reason (the ratchet vectors pin it).
            insideFloorOf(replacedAt, peerId, now) -> {
                ResetPlan.Decline("the peer adopted our reset under a minute ago")
            }

            else -> {
                ResetPlan.ReRoot
            }
        }

    /** Whether [stamps] (one of the in-memory answer stamps) holds one for [peerId] inside the reset floor at [now]. */
    private fun insideFloorOf(
        stamps: HashMap<String, Long>,
        peerId: String,
        now: Long,
    ): Boolean {
        val at = synchronized(stamps) { stamps[peerId] } ?: return false
        return now - at < resetFloorMs()
    }

    /**
     * The reset marker under [old], its root untouched: stamped like any reset, never purged. Runs under the lock. Under a
     * post-quantum init the marker is v4 (contract §7, revision 1), its flag bound into the AEAD, so it is sealed with it.
     */
    private suspend fun markReset(
        old: RatchetEngine.SessionState,
        peerSpk: RatchetEngine.PeerPrekey,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
    ): ResetSeal {
        val base = engine.prekeyBase(old, peerSpk)
        // The flag goes on the header only while an init rides there (the only place a receiver reads it).
        val flags = if (old.confirmed) 0 else RatchetHeader.FLAG_RESET
        val sealed = refusedAsNull(old.peerId) { engine.seal(old, plaintext, aad, base, now, flags = flags) } ?: return ResetSeal.NoPrekey
        store.commitSend(sealed.session.copy(lastResetSentAt = now, lastUnreadableResetAt = now), sealed.newLocalEpoch)
        synchronized(lastResetSentAt) { lastResetSentAt[old.peerId] = now }
        synchronized(undecryptable) { undecryptable.remove(old.peerId) }
        return ResetSeal.Sealed(resetEnvelope(sealed), reRooted = false)
    }

    /**
     * A fresh initiation replacing [old]: the reset as it always was. Runs under the lock. Post-quantum (v4, contract §7)
     * whenever we are ready toward the peer ([kem]). [cause] [ResetCause.PQ_ROOT] is the re-root (contract §9): stamped in
     * `lastResetSentAt` as every re-root is — its `FLAG_RESET` starts the peer's floor, and everything that reads the stamp
     * reads it as before — and **not** in `lastUnreadableResetAt` or the in-memory floor, so it never starts our own 6 h
     * undecryptable floor (revision 1). Every other cause writes both.
     */
    @Suppress("LongParameterList") // the reset's inputs, the KEM prekey, the cause and whether the reset keeps eras
    private suspend fun reRoot(
        peerId: String,
        old: RatchetEngine.SessionState?,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
        kem: RatchetEngine.PeerKemPrekey?,
        cause: ResetCause,
        keepsEras: Boolean = cause == ResetCause.PQ_ROOT,
    ): ResetSeal {
        val ownIk = dhIdentityPriv() // outside the catch, as in sealDm
        val afterEpoch = reRootEpochFloor(peerId, old, keepsEras)
        val initiation =
            refusedAsNull(peerId) { engine.initiate(peerId, ownIk, peerIkPub, peerSpk, now, kem, afterEpoch) } ?: return ResetSeal.NoPrekey
        val unreadable = cause != ResetCause.PQ_ROOT
        val session = reRootSession(initiation.session, old, now, unreadable)
        val sealed =
            refusedAsNull(peerId) { engine.seal(session, plaintext, aad, peerSpk.pub, now, flags = RatchetHeader.FLAG_RESET) }
                ?: return ResetSeal.NoPrekey
        // Abandon our receive side along with the root. Before the root tag (ADR 2026-10.gcrd) a dead era's recv
        // epoch that survived here judged the peer's post-replacement frames of its number against a stale chain
        // index and dropped them as DUPLICATE, which drives no reset; now the tag keeps eras apart and this is
        // hygiene. A post-quantum re-root keeps them, and so does any reset toward a post-quantum peer ([keepsEras]): the old
        // root drains, and the peer's frames in flight on it still read on their stored chains under its tag.
        if (!keepsEras) store.purgePeerRecvState(peerId)
        store.commitSend(sealed.session, initiation.epoch)
        afterReRoot(peerId, now, unreadable, pq = initiation.session.rootIsPq)
        return ResetSeal.Sealed(resetEnvelope(sealed), reRooted = true)
    }

    /**
     * The send epoch [reRoot] numbers past: 0 for a reset toward a classical peer, which restarts at 1 and abandons its era
     * (ADR 027); when [keepsEras] — a post-quantum re-root, or a reset of any cause toward a peer whose profile carries
     * `CAP_PQ` or whose key is pinned (the stage 3 lab, F1) — the highest of the row's own and **every epoch we still hold**
     * for the peer. Such a reset keeps a draining root — the one it replaces, or the root our own unanswered reset drained
     * ([reRootSession]'s slot) — and a number re-minted under it would replace a key the peer's frames on that root are
     * sealed against (`insertLocalEpoch` replaces), failing them for good (the PqKeysLab finding, the stage 3 crypto
     * review's drained case). A locked peer refuses our classical reset and keeps sealing on the root it replaced, against
     * our old epoch 1: a reset that re-minted 1 failed every one of those frames (`AEAD_FAIL se=2 pe=1`).
     */
    private suspend fun reRootEpochFloor(
        peerId: String,
        old: RatchetEngine.SessionState?,
        keepsEras: Boolean,
    ): Int = if (keepsEras) maxOf(old?.sendEpoch ?: 0, store.highestLocalEpoch(peerId) ?: 0) else 0

    /**
     * [reRoot]'s new row over [old]. Over our own reset, still unanswered and still draining the root it replaced, the slot
     * keeps that root: the one the peer is provably on (it sealed under it), and the one whose scope it still subscribes
     * even if it did adopt the first reset (its drain). The first reset's root goes — the peer may never have derived it,
     * and an answer under it is lost; the re-sealed reset is then adopted under the one-minute floor (ADR 2026-10.j67x).
     * [unreadable]: every reset cause but the post-quantum re-root starts our own 6 h undecryptable floor.
     */
    private fun reRootSession(
        initiated: RatchetEngine.SessionState,
        old: RatchetEngine.SessionState?,
        now: Long,
        unreadable: Boolean,
    ): RatchetEngine.SessionState {
        val drained = old?.takeIf { pendingResetInit(it) != null && it.prevRootExpiresAt > now }
        return initiated.copy(
            prevRoot = drained?.prevRoot ?: old?.root,
            prevRootWeAreInitiator = drained?.prevRootWeAreInitiator ?: old?.weAreInitiator ?: false,
            prevRootExpiresAt = if (old != null) now + RatchetEngine.PREV_ROOT_TTL_MS else 0L,
            // Our reset is no race lost: whatever the slot holds now is never ours to reclaim (rule C, ADR 2026-10.4mjm),
            // the drained root included — a reset over our own first contact's lost race abandons that init for good.
            prevRootOwnInitAt = null,
            prevRootIsPq = drained?.prevRootIsPq ?: old?.rootIsPq ?: false,
            lastResetSentAt = now,
            lastUnreadableResetAt = if (unreadable) now else old?.lastUnreadableResetAt ?: 0L,
        )
    }

    /** [reRoot]'s in-memory bookkeeping once committed; [pq] counts the initiator's `pqRoots` (contract §10). */
    private fun afterReRoot(
        peerId: String,
        now: Long,
        unreadable: Boolean,
        pq: Boolean,
    ) {
        if (unreadable) synchronized(lastResetSentAt) { lastResetSentAt[peerId] = now }
        synchronized(undecryptable) { undecryptable.remove(peerId) }
        synchronized(confirmedAt) { confirmedAt.remove(peerId) }
        bumpRootGeneration(peerId)
        if (pq) onPqRoot()
    }

    /**
     * [block]'s result, or null when X25519 refused a key it was handed (#172): a peer can sign a low-order point
     * as its prekey, or publish one as its identity key, and Tink throws on either. Every seal runs its key work
     * before it writes, so null here has persisted nothing; the callers' null is "cannot seal". Only Tink's
     * refusal is caught — anything else is a bug and still throws.
     */
    private inline fun <T> refusedAsNull(
        peerId: String,
        block: () -> T?,
    ): T? =
        try {
            block()
        } catch (e: GeneralSecurityException) {
            log("cannot seal to $peerId: X25519 refused a key (${e.message})")
            null
        }

    /**
     * A reset's envelope: v2 — the most compatible form toward a peer that may have reinstalled — unless its init is
     * post-quantum, when it is v4 like every frame of that init (contract §7, revision 1: a reset toward a ready peer is
     * v4 with `FLAG_RESET`). The flags were sealed into the header ([RatchetEngine.seal]); v2 binds none, v4 binds them.
     */
    private fun resetEnvelope(sealed: RatchetEngine.SealResult): EncEnvelope =
        envelopeOf(sealed, if (sealed.header.init?.pq != null) EncEnvelope.VERSION_DM_PQ else EncEnvelope.VERSION_RATCHET)

    private sealed interface ResetPlan {
        data object ReRoot : ResetPlan

        data object Mark : ResetPlan

        class Decline(
            val reason: String,
            val kind: DeclineKind = DeclineKind.OTHER,
        ) : ResetPlan
    }

    /**
     * What kind of decline a [ResetSeal.Declined] is, for a caller that holds a reset and must know whether to keep holding
     * it (the pqxdh contract §8, revision 38: a restore's reset held for our readiness).
     */
    enum class DeclineKind {
        /** Any other reason: nothing a retry is owed for. */
        OTHER,

        /** Our own reset is still inside its floor: it clears by itself, so a held reset is retried. */
        FLOORED,

        /** A reset already went since the restore: it did the restore's job, so a held one ends. */
        ALREADY_WENT,
    }

    /** Why [sealResetDm] is asked for a reset: what the caller knows about the session it would replace. */
    enum class ResetCause {
        /** Asked for directly (the debug bridge): nothing is known about the peer's state. */
        ON_DEMAND,

        /** The heuristic: the peer's frames failed to open, so it held a session with us other than ours. */
        UNREADABLE,

        /** The first start after a backup restore: every session present was made since the ratchet tables emptied. */
        AFTER_WIPE,

        /**
         * A restore's link-owed reset whose sealed frame was lost before it was kept (a crash between the seal and the
         * write, ADR 2026-11.xp6d): the marker under our own pending reset init, still against the pinned prekey, and
         * nothing else — no new root (the peer may already be adopting the lost one), declined when no such init is held;
         * but a classical init toward a peer we are now ready toward is re-rooted v4 (the pqxdh contract §7, revision 1).
         */
        REMARK_OWN,

        /**
         * A restore's re-send of its own pending reset into an armed anchor (ADR 2026-11.dgj2): the marker under that init,
         * nothing else — no new root (save a classical init toward a peer we are now ready toward, re-rooted v4 as for
         * [REMARK_OWN]), declined when no such init is held. Unlike [REMARK_OWN] it does not need the pinned
         * prekey to be the init's: a peer that rotated since keeps the old one for four more weeks and still opens it
         * (`restoreResetOwed` re-roots only past that), and the marker's seal is based on what the init recorded.
         */
        RESEND_OWN,

        /**
         * The post-quantum re-root (the pqxdh contract §9): ready toward the peer over a classical root, a v4 init carrying
         * `CTL_PQ_ROOT`. Planned with every other cause's floors (the receiver's minute, qerd's declines), and booked apart:
         * it never starts our own 6 h undecryptable floor. Only [sealPqReRoot] and a seal's re-root use it.
         */
        PQ_ROOT,
    }

    /** What [RatchetSessions.restoreReRoot] decided. */
    enum class RestoreReRoot {
        /** Owed and allowed: re-root now. */
        SEND,

        /** Nothing is owed ([RatchetSessions.restoreResetOwed]). */
        NOT_OWED,

        /** Owed, but our last reset to the peer is under [RatchetSessions.RESTORE_REROOT_FLOOR_MS] old. */
        FLOORED,

        /** Owed, but this restore has re-rooted toward the peer [RatchetSessions.RESTORE_REROOT_CAP] times already. */
        CAPPED,
    }

    /** What [sealResetDm] did. */
    sealed interface ResetSeal {
        /** A reset to flood: a fresh root when [reRooted], else the marker under the session we already hold. */
        class Sealed(
            val envelope: EncEnvelope,
            val reRooted: Boolean,
            /**
             * A post-quantum re-root that abandoned our own pending classical init (the pqxdh contract §8 (A)): the caller
             * re-seals our whole unacked 24 h window to the peer under the new root, after this commit.
             */
            val reSealsWindow: Boolean = false,
            /**
             * With [reSealsWindow], the root tag of the init it abandoned: the ✓✓ we sealed under that init rode it to a
             * peer that may have refused them, and the caller re-acks exactly those (`InboundPipeline.reAckAbandonedEra`).
             */
            val abandonedRootTag: Long? = null,
        ) : ResetSeal

        /** Nothing sealed: the peer would refuse a new root now, or already has the reset it needs ([kind]: which). */
        class Declined(
            val reason: String,
            val kind: DeclineKind = DeclineKind.OTHER,
        ) : ResetSeal

        /** The peer has no usable prekey, or X25519 refuses its prekey or identity key (#172). */
        data object NoPrekey : ResetSeal
    }

    /**
     * Read-only snapshot of one peer's session row (no mutation). Drives the bridge's ratchet
     * diagnostics and, since ADR 024, the inbound path's `InboundPipeline.isLiveEvidence` gate — so it
     * is on the decrypt-failure hot path, not debug-only.
     */
    suspend fun sessionFor(peerId: String): RatchetEngine.SessionState? = locked { store.session(peerId) }

    /**
     * Whether a frame from [peerId] that failed as [RatchetEngine.OpenOutcome.Failed.EPOCH_GONE] was sealed against
     * a local epoch [pe] this phone retired *behind the peer's own progress* — null when it may still be evidence.
     * One locked read of the session and the surviving epoch numbers, judged by [isRetiredBase]; the caller gates the
     * reset heuristic on it ahead of [noteUndecryptable], the way it gates a pre-era frame (ADR 2026-10.9wvr). No
     * session is never retired: there is nothing to protect, and a reset is the only answer to a peer we cannot read.
     */
    suspend fun retiredBase(
        peerId: String,
        pe: Int,
    ): RetiredBase? =
        locked {
            val session = store.session(peerId) ?: return@locked null
            val lowest = store.lowestLocalEpoch(peerId) ?: return@locked null
            if (isRetiredBase(pe, session.highestPeAcked, lowest)) RetiredBase(pe, lowest, session.highestPeAcked) else null
        }

    /** What [retiredBase] judged on, for the gate's log line: the frame's base, our lowest surviving epoch, the peer's newest. */
    class RetiredBase(
        val pe: Int,
        val lowestRetained: Int,
        val highestPeAcked: Int,
    )

    /**
     * The peers we hold a session with whose root is classical: the session half of the re-root's trigger (the pqxdh
     * contract §9), which `MeshManager`'s paced at-once re-root filters by readiness and the keep set. One locked read.
     */
    suspend fun classicalSessionPeers(): List<String> = locked { store.sessionPeerIds().filter { store.session(it)?.rootIsPq == false } }

    /** Debug-bridge ground truth for `EPOCH_GONE`: which of our epoch privs for [peerId] actually survive. */
    suspend fun debugLocalEpochs(peerId: String): List<Pair<Int, Long>> = locked { store.debugLocalEpochs(peerId) }

    /** Retention GC passthrough (wired into the existing sweep loops). */
    suspend fun sweep(now: Long) = locked { store.sweep(now) }

    /**
     * Drops every ratchet row held for [peerId] — the session and our epoch privs, their recv epochs and
     * skipped keys — and says whether there was a session to drop. Not a reset: nothing is sent, and the
     * next frame either way starts from nothing. Exists for the one peer id that can never be a peer, our
     * own: builds before 2026-09-13 opened a session with themselves off a self-pinned `peers` row, and
     * `PeerRepository.forgetSelf` takes the row but not the session behind it.
     */
    suspend fun forget(peerId: String): Boolean {
        var before: ScopeView? = null
        val had =
            locked {
                val state = store.session(peerId)
                before = scopeView(state)
                if (state != null) store.deletePeer(peerId)
                synchronized(confirmedAt) { confirmedAt.remove(peerId) }
                synchronized(replacedAt) { replacedAt.remove(peerId) }
                bumpRootGeneration(peerId)
                state != null
            }
        if (had) reportRootChange(peerId, before, after = null)
        return had
    }

    /**
     * The spool plane's key material for every session that [exports]: `pairwiseRoot` exports, never raw
     * session roots. Deliberately exported here rather than letting the plane read [RatchetStore], so
     * session secrets stay behind this facade and its mutex — the plane only ever sees the one-way
     * derivation `docs/SPOOL_PROTOCOL.md` §3.1 names.
     *
     * Confirmed sessions export, and one unconfirmed kind: our own reset waiting for its answer over a root it
     * replaced ([pendingResetInit], ADR 2026-10.j67x). Every other unconfirmed session — our first-contact init,
     * which the pair scope (§3.5) carries — is skipped: the two sides may still be resolving a race, and a scope
     * derived from a root that may be discarded is churn with no continuity value. A caller that wants the
     * confirmed peers alone reads [ExportedRoots.confirmed].
     *
     * And one confirmed kind is held back: a session the peer started that we have **never sealed anything on**
     * ([neverSealed]), whose peer [exportsQuiet] refuses — a stranger whose DM the user has not accepted (ADR
     * 2026-11.sc3w, #290's option 2 narrowed by acceptance). Its scope would tell every relay we hold the session,
     * and the sealed-profile fan-out reading this list would seal our presentation to someone the user never
     * answered. The initiator is unconfirmed until we seal, so it exports nothing for the pair either: the two ends
     * stay symmetric (ADR 032). Per row, never per root: a peer we have sealed to under any root keeps its scope
     * through a reset of theirs, or a relay-only pair deadlocks with the answer held (the design pass's finding 2).
     * The state is read under the lock; [exportsQuiet] runs after it, outside.
     */
    suspend fun exportedRoots(): List<ExportedRoots> {
        val candidates =
            locked {
                store.sessionPeerIds().mapNotNull { peerId ->
                    val state = store.session(peerId)?.takeIf { exports(it) } ?: return@mapNotNull null
                    val roots =
                        ExportedRoots(
                            peerId = peerId,
                            pairwiseRoot = RatchetCrypto.exportRoot(state.root),
                            prevPairwiseRoot = state.prevRoot?.let { RatchetCrypto.exportRoot(it) },
                            prevRootExpiresAt = state.prevRootExpiresAt,
                            pendingResetInit = pendingResetInit(state),
                        )
                    roots to neverSealed(state)
                }
            }
        val quiet = candidates.filter { it.second }.mapTo(HashSet()) { it.first.peerId }
        val allowed = if (quiet.isEmpty()) emptySet() else exportsQuiet(quiet)
        return candidates.mapNotNull { (roots, isQuiet) -> roots.takeIf { !isQuiet || it.peerId in allowed } }
    }

    /**
     * Our own **unanswered flagged reset** to each peer, whatever root it replaced: the read a restore's anchors join
     * (spec C-3.1-6, ADR 2026-11.dgj2, #324). [exportedRoots] reaches only a reset that replaced a root it held
     * ([pendingResetInit]); a restore holds none, so its resets — a re-root from no session, or the marker over an
     * init made since the wipe — export nothing there, and a reset that supersedes one ([reRoot] puts the restore
     * reset's never-derived root in the slot) exports a retiring scope the peer never read. This reads the state
     * alone ([ownPendingReset]): `pairwiseRoot` is the reset's root, `pendingResetInit` its init's ephemeral, and the
     * slot (`prevPairwiseRoot`, until `prevRootExpiresAt`) whatever it holds: null for a reset from no session, the
     * restore's own root once a second reset re-rooted over it. That root the peer may be on (it adopted the first reset),
     * and a re-send of the second ([ResetCause.REMARK_OWN]) moves its stamp past `establishedAt`, which ends
     * [pendingResetInit] and with it [exportedRoots]' copy of the slot; this read keeps it (round-1 finding C2). The
     * anchor stands in for the root a restore does not hold, and only while armed (`DmScopeAnchors.restored`).
     *
     * A read beside [exportedRoots], never through it: every other consumer of the scope view (presence, `RelayReach`,
     * [rootChanges]) keeps the C-3.1-4 rule, and a first-contact init or a stranger's reset is joined with nothing here
     * unless a restore armed that peer's anchor. Exported through [RatchetCrypto.exportRoot] under the lock, like
     * [exportedRoots]; a raw root never leaves.
     */
    suspend fun ownPendingResets(): List<ExportedRoots> =
        locked {
            store.sessionPeerIds().mapNotNull { peerId ->
                val state = store.session(peerId) ?: return@mapNotNull null
                val init = ownPendingReset(state) ?: return@mapNotNull null
                ExportedRoots(
                    peerId = peerId,
                    pairwiseRoot = RatchetCrypto.exportRoot(state.root),
                    prevPairwiseRoot = state.prevRoot?.let { RatchetCrypto.exportRoot(it) },
                    prevRootExpiresAt = state.prevRootExpiresAt,
                    pendingResetInit = init,
                )
            }
        }

    /**
     * One peer's exported scope roots: the active one plus, until [prevRootExpiresAt], the retiring
     * session's — the drain window that keeps a replaced session's blobs reachable.
     *
     * [pendingResetInit] is non-null exactly while the active root is our own unanswered reset (see
     * [RatchetSessions.pendingResetInit]): it is the public ephemeral of that reset's X3DH init, which rides the
     * wire in every frame of the session, and it names the one frame the retiring scope may still take — the
     * reset itself, toward the peer that is still on the replaced root.
     */
    class ExportedRoots(
        val peerId: String,
        val pairwiseRoot: ByteArray,
        val prevPairwiseRoot: ByteArray?,
        val prevRootExpiresAt: Long,
        val pendingResetInit: ByteArray? = null,
    ) {
        /**
         * Whether the session behind this export is confirmed — every one is, but our unanswered reset. Read over
         * [exportedRoots]' list, `confirmed` is not "every confirmed session": a never-sealed responder of a peer not
         * accepted is left out of the list (ADR 2026-11.sc3w), so a consumer that means "a seal to this peer carries no
         * init" sees fewer peers than hold one. Every consumer today wants that (the fan-out, the anchors, the scope
         * config's DM peers); one that needs every confirmed session reads `sessionFor(peer).confirmed`.
         */
        val confirmed: Boolean get() = pendingResetInit == null
    }

    companion object {
        /** Distinct undecryptable frames from one peer before a reset request fires. */
        const val RESET_DISTINCT_FRAMES = 3

        /** Bound on the per-peer undecryptable-id LRU. */
        const val RESET_TRACKED_FRAMES = 8

        /** Outbound reset floor per peer (persisted on the session row). */
        const val RESET_MIN_INTERVAL_MS = 6 * 60 * 60_000L

        /**
         * How long a tail sealed under an era we have left can still be re-served at us: the mesh
         * custody TTL (`ForwardRepository.DEFAULT_TTL_MS`, 24 h) doubled — which is also the spool's own
         * default scope retention (`ScopeRegistry.DEFAULT_TTL_MS`) and the margin behind
         * `RatchetRepository.SKIPPED_TTL_MS` / `RECV_EPOCH_TTL_MS`. Past it nothing from the old era
         * survives anywhere to be re-served, so an unreadable frame cannot be a remnant of it.
         *
         * `InboundPipeline.isLiveEvidence` uses this as the escape hatch that keeps clock skew from
         * disabling the heuristic outright — see ADR 026.
         */
        const val STRANDED_TAIL_MS = 48 * 60 * 60_000L

        /**
         * The retired-base rule (ADR 2026-10.9wvr): an `EPOCH_GONE` whose header names our local epoch [pe] is doomed
         * ciphertext, never evidence that the session is broken, when both hold:
         *
         * - **[pe] is below [lowestRetained]**, the lowest epoch number we still hold for the peer. The key is gone by
         *   retention and nothing brings it back; a reset strands the frame just the same. A [pe] at or above it that
         *   is missing (a hole), or past our newest, is not ours to explain away — the split-era case the heuristic
         *   exists for — and still counts. The lowest *number*, not the oldest mint: after our own reset restarts the
         *   numbering, a dead era's surviving high rows sit beside the live era's low ones, and the minimum only drops,
         *   which narrows this rule rather than widening it.
         * - **[pe] is below [highestPeAcked]**, the newest of our epochs the peer has sealed a frame against that we
         *   opened under the active root (recorded only on a fresh derivation, ADR 2026-09.pz9g). The peer's DH base
         *   for us only moves forward within our numbering, so a frame on an older one was sealed before the peer had
         *   moved on — its past, not its present — and the channel has demonstrably worked since. This is what keeps a
         *   peer still *based* on an epoch the 16-row cap evicted (one that never heard our newer ones) counting: there
         *   [pe] equals its newest seal against us, never less. Our own reset zeroes the ack with the fresh
         *   initiation, so the rule stays shut until the peer seals under the new root.
         *
         * `pe = 0` is never retired here. It names our signed prekey (the init's `pkid`), whose retention is time-based
         * — current plus four weekly — not acked, so a missing one may be a peer still pinned to a rotated prekey that
         * will keep sealing inits we cannot open: a live failure only a reset or our profile cures. Both numbers are
         * this phone's own (our epoch counter, echoed back), so no clock and no other device's counter enters.
         */
        fun isRetiredBase(
            pe: Int,
            highestPeAcked: Int,
            lowestRetained: Int,
        ): Boolean = pe in 1..<lowestRetained && pe < highestPeAcked

        /**
         * Whether the spool plane may derive scopes from [state]: a confirmed session, or our own reset waiting for
         * its answer over a root it replaced ([pendingResetInit]). See [exportedRoots].
         */
        fun exports(state: RatchetEngine.SessionState): Boolean = state.confirmed || pendingResetInit(state) != null

        /**
         * Whether we hold [state] as responder and have **never** sealed a frame on the row, under any root (ADR
         * 2026-11.sc3w): [exportedRoots] exports it only while `exportsQuiet` allows. `sendEpoch` only rises — a
         * replacement or a lost race nulls the send chain, never the count — so the test is per row, not per root.
         * A per-root test (`sendChainKey == null`) made a peer we had revealed ourselves to quiet again the moment we
         * adopted its reset, dropping the scope its post-reset DMs, and the acks that would end the wait, ride on.
         */
        fun neverSealed(state: RatchetEngine.SessionState): Boolean = !state.weAreInitiator && state.sendEpoch == 0

        /**
         * The init ephemeral of **our own reset, still unanswered, over a root it replaced** — null for every other
         * session (ADR 2026-10.j67x, #182). Until the peer answers under the new root it is still on the old one: it
         * seals its DMs into the old root's scope and can only learn the new root by receiving the reset. Dropping
         * both scopes for the wait — the rule before this — left a pair the relay was the only path between with no
         * scope at all, the reset stuck on the radios and the peer's new DMs undelivered.
         *
         * The state, read off the row alone (no clock, no column): we initiated ([RatchetEngine.SessionState.weAreInitiator]),
         * nobody has answered ([RatchetEngine.SessionState.confirmed] false, so the init still rides), the init was
         * minted by [sealResetDm]'s re-root (`lastResetSentAt == establishedAt`: [RatchetEngine.initiate] stamps the
         * one and the re-root the other with the same `now`, a plain `sealDm` init leaves the stamp 0, and a marker
         * stamps it past the init), and the re-root kept a root to drain ([RatchetEngine.SessionState.prevRoot]).
         * A reset from no session — a restore's, or one toward a stranger whose frames we cannot open — has no
         * prevRoot and exports nothing here, exactly as before; a restore's reaches its peer through the anchor its
         * backup carried instead, joined with [ownPendingResets] (spec C-3.1-6, ADR 2026-11.dgj2). Race-keep (we
         * won against the peer's own init) leaves the state standing with the peer's losing root in the slot, which
         * is the root that peer is on until it adopts ours; losing the race confirms us on the peer's root and ends it.
         *
         * The row cannot tell whether the replaced root had confirmed. A reset re-rooted over our own unanswered
         * reset keeps the first reset's slot ([reRoot]), so the slot stays the root the peer was on; one rare path
         * still puts an unconfirmed root there — a reset that re-rooted a first-contact init past a prekey rotation —
         * and there the peer holds it only if it adopted that init and its answer is still on the way.
         */
        fun pendingResetInit(state: RatchetEngine.SessionState): ByteArray? =
            state.initEphPub?.takeIf {
                state.weAreInitiator &&
                    !state.confirmed &&
                    state.prevRoot != null &&
                    state.lastResetSentAt > 0L &&
                    state.lastResetSentAt == state.establishedAt
            }

        /**
         * The init ephemeral of our own flagged reset, still unanswered, **whatever its slot holds** — [ownPendingResets]'
         * rule (ADR 2026-11.dgj2). Wider than [pendingResetInit] on two counts, both a restore's: no replaced root (a
         * re-root from no session, or a reset re-rooted over one, whose slot holds a root the peer never derived), and
         * a marker (`lastResetSentAt` past `establishedAt`: the AFTER_WIPE marker over an init made since the wipe).
         * A plain `sealDm` init leaves the stamp 0 and is not one; the peer's init, or an answered one, neither.
         */
        fun ownPendingReset(state: RatchetEngine.SessionState): ByteArray? =
            state.initEphPub?.takeIf { state.weAreInitiator && !state.confirmed && state.lastResetSentAt > 0L }

        /**
         * Whether a restore owes the peer a fresh reset now that a profile pinned prekey [pinnedPkid] for it (ADR
         * 2026-11.dgj2's prekey trigger, design-pass R2): no session at all — the restore's reset could not be sealed —
         * or our own unanswered flagged reset ([ownPendingReset]) sealed against a prekey the peer no longer keeps. A
         * peer keeps its newest [PEER_PREKEYS_KEPT] and mints ids one above its newest, so a reset whose prekey is fewer
         * ids behind the pin still opens there and is owed nothing: a second root then would land inside the floor the
         * first one's adoption starts and drop as `RESET_FLOORED` (round-1 finding C1, ADR 2026-09.qerd). One that far
         * behind can only be refused as `EPOCH_GONE`. Never for a confirmed session, the peer's own init or a plain one,
         * and never once the pending reset is near the pin, so a re-served profile owes nothing twice. The caller gates
         * it on the peer's armed anchor and on [restoreReRoot]'s floor and cap; the row decides the rest, no clock.
         *
         * The KEM half (the pqxdh contract §7 and §8, revision 1), with [readyKemId] the peer's pinned KEM prekey id while
         * we are ready toward it (null otherwise): the pending reset is classical — a pending classical init of ours toward
         * a ready peer is re-rooted, never marked — or its `kpkid` is [PEER_PREKEYS_KEPT] ids or more behind the pin, the
         * X25519 half's rule for the KEM prekeys the peer keeps.
         */
        fun restoreResetOwed(
            state: RatchetEngine.SessionState?,
            pinnedPkid: Int,
            readyKemId: Int? = null,
        ): Boolean {
            if (state == null) return true
            if (ownPendingReset(state) == null) return false
            if (pinnedPkid - state.initPkid >= PEER_PREKEYS_KEPT) return true
            val kpkid = state.initKpkid
            return readyKemId != null && (state.initKct == null || kpkid == null || readyKemId - kpkid >= PEER_PREKEYS_KEPT)
        }

        /**
         * Whether a restore re-roots its reset toward a peer now ([restoreResetOwed] owed it), bounded so a peer cannot
         * make us flood (round-1 finding S1, ADR 2026-11.dgj2). Each profile a peer signs can pin a new prekey id, and
         * each re-root is a flooded, custodied, anchor-pushed frame under our id and a purge of our receive state, so
         * without a bound one never-answering armed peer bought one per profile for the whole window. A re-root goes at
         * most once per [floorMs] since our last re-root to the peer (`establishedAt`: our own init's stamp, our clock,
         * persisted, set by every re-root and never by a marker) and at most [cap] times per process ([reRootsSoFar], the
         * caller's count since the restore). Not `lastResetSentAt`, which a re-send of the same init also stamps: a marker
         * just before a pin past retention would hold back the re-root the pin owes for an hour (round-2 finding 1). A
         * peer rotates weekly and keeps five, so an hour loses nothing. No stamp, or a clock moved back past it, is not
         * floored; across a restart, which clears [reRootsSoFar], the floor still holds.
         */
        fun restoreReRoot(
            state: RatchetEngine.SessionState?,
            pinnedPkid: Int,
            now: Long,
            reRootsSoFar: Int,
            floorMs: Long = RESTORE_REROOT_FLOOR_MS,
            cap: Int = RESTORE_REROOT_CAP,
            // [restoreResetOwed]'s KEM half: the peer's pinned KEM prekey id while we are ready toward it.
            readyKemId: Int? = null,
        ): RestoreReRoot {
            if (!restoreResetOwed(state, pinnedPkid, readyKemId)) return RestoreReRoot.NOT_OWED
            val last = state?.establishedAt ?: 0L
            if (last > 0L && last in (now - floorMs + 1)..now) return RestoreReRoot.FLOORED
            if (reRootsSoFar >= cap) return RestoreReRoot.CAPPED
            return RestoreReRoot.SEND
        }

        /** A peer's prekey retention, as [restoreResetOwed] reads it: this build's own (`IdentityKeyStore.SPK_KEEP`). */
        const val PEER_PREKEYS_KEPT = IdentityKeyStore.SPK_KEEP

        /** [restoreReRoot]'s floor between two restore re-roots toward one peer. */
        const val RESTORE_REROOT_FLOOR_MS = 60 * 60_000L

        /** [restoreReRoot]'s cap on restore re-roots toward one peer in one process. */
        const val RESTORE_REROOT_CAP = 3

        /**
         * Whether a restore's pending reset is due its re-send (ADR 2026-11.dgj2): our own unanswered flagged reset
         * ([ownPendingReset]) whose last copy went [floorMs] or more ago, on our clock (`lastResetSentAt` is stamped by
         * every seal of it, the re-send included). Custody keeps a copy a day and a spool two, so past that nothing
         * re-pushes the reset into the anchor, and a peer off the relay for longer would never meet it. A clock that
         * moved back past the stamp is due once, and the re-send restamps it. The re-send is the marker under the
         * same init ([ResetCause.REMARK_OWN]), never a new root: a peer that adopted an earlier copy resolves it by
         * the init's ephemeral (`RatchetEngine.resolveSession`), and one that did not adopts it.
         */
        fun restoreResendDue(
            state: RatchetEngine.SessionState?,
            now: Long,
            floorMs: Long,
        ): Boolean {
            val at = state?.takeIf { ownPendingReset(it) != null }?.lastResetSentAt ?: return false
            return now - at >= floorMs || now < at
        }

        /**
         * Whether a frame stamped [frameSentAt] (the sender's clock) was sealed before the session we initiated
         * began: more than [Protocol.MAX_FUTURE_SKEW_MS] before our own `establishedAt` — `InboundPipeline`'s era
         * gate for the initiator half (ADR 026). Only a session we initiated is judged (its stamp is our clock);
         * an unknown stamp is never "before". Feeds the engine's replaced-era check (ADR 2026-10.j67x).
         */
        fun predates(
            session: RatchetEngine.SessionState?,
            frameSentAt: Long?,
        ): Boolean =
            session != null && frameSentAt != null && session.weAreInitiator &&
                frameSentAt < session.establishedAt - Protocol.MAX_FUTURE_SKEW_MS

        /**
         * Whether a frame stamped [frameSentAt] (the sender's clock) was sealed after the init we lost a race to — rule C's
         * freshness half (ADR 2026-10.4mjm), handed to the engine as `OpenContext.sealedSinceLostRace`. Only a session
         * holding our own abandoned init in its `prevRoot` is judged ([RatchetEngine.SessionState.prevRootOwnInitAt]);
         * there `establishedAt` is the winning init's `at`, which the race-loser branch copied from the init, so both
         * stamps are the peer's clock. Strictly more than [Protocol.MAX_FUTURE_SKEW_MS] past it: a frame the peer sealed
         * under our init before it moved on to the root we lost to is never fresh. An unknown stamp is never fresh.
         */
        fun sealedSinceLostRace(
            session: RatchetEngine.SessionState?,
            frameSentAt: Long?,
        ): Boolean =
            session?.prevRootOwnInitAt != null && frameSentAt != null &&
                frameSentAt > session.establishedAt + Protocol.MAX_FUTURE_SKEW_MS

        /** Inbound session-replacement floor per peer (in-memory). */
        const val REPLACEMENT_MIN_INTERVAL_MS = 60 * 60_000L

        /**
         * The same floor for an init carrying [RatchetHeader.FLAG_RESET] — a peer explicitly asking to
         * re-establish, not an incidental init. Short enough that genuine recovery is never refused (the
         * sender's own 6 h floor already rate-limits it), long enough to bound the churn a peer ignoring
         * that floor can cost us.
         *
         * The sender models it before it mints a root ([sealResetDm], ADR 2026-09.qerd and its 2026-11-01 amendment), and a
         * flagged init it refuses for an era we never held is held and re-opened once it ends, never dropped as a
         * duplicate (`RatchetEngine.OpenOutcome.Failed.RESET_FLOORED`, ADR 2026-11.sfms). The floor itself is unchanged.
         */
        const val RESET_REPLACEMENT_MIN_INTERVAL_MS = 60_000L

        /** Pending [rootChanges] a slow collector may lag by before the oldest is dropped; it only needs the newest. */
        private const val ROOT_CHANGES_BUFFER = 64

        /** The reset's ask a re-root over our own pending classical reset carries instead of `CTL_PQ_ROOT` (§8 (A)). */
        private val RESET_ASK: ByteArray get() = MessageContent(body = "", ctl = MessageContent.CTL_SESSION_RESET).encode()
    }
}
