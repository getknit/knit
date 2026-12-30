package app.getknit.knit.mesh.crypto.ratchet

import androidx.annotation.VisibleForTesting
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.PqResetBudget
import app.getknit.knit.mesh.crypto.ratchet.set.DropReason
import app.getknit.knit.mesh.crypto.ratchet.set.LossCause
import app.getknit.knit.mesh.crypto.ratchet.set.OnDemandReset
import app.getknit.knit.mesh.crypto.ratchet.set.PeerSessions
import app.getknit.knit.mesh.crypto.ratchet.set.RelayUnit
import app.getknit.knit.mesh.crypto.ratchet.set.RelayUnitRule
import app.getknit.knit.mesh.crypto.ratchet.set.ResealRefund
import app.getknit.knit.mesh.crypto.ratchet.set.SendChoice
import app.getknit.knit.mesh.crypto.ratchet.set.SendContext
import app.getknit.knit.mesh.crypto.ratchet.set.SendRules
import app.getknit.knit.mesh.crypto.ratchet.set.Session
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionSet
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.crypto.ratchet.set.SessionStep
import app.getknit.knit.mesh.crypto.ratchet.set.isResealRun
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.PqInit
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import app.getknit.knit.mesh.runCatchingUnlessCancelled
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.GeneralSecurityException
import java.util.concurrent.ConcurrentHashMap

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
@Suppress("LargeClass", "TooManyFunctions") // the one facade every locked step of the DM ratchet goes through: its lock order is kept here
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
    // The session set (knit-pair contract `session-set`, ADR 2026-12.p57z): its store, the Room repository beside
    // [store] in production. A peer with a record here is in the set (§1) and every frame of it opens through the core.
    // Null keeps every peer on FSR §7 (a test fake that holds no set).
    private val setStore: SessionSetStore? = store as? SessionSetStore,
    // The peer's pinned signed-prekey id (`PeerEntity.prekeyId`), for §5's candidacy of our own pending sessions in the
    // core's steps. Read inside [locked] (a Room read joins the transaction). Null: our pending sessions are no candidate.
    private val peerSpkId: suspend (peerId: String) -> Int? = { null },
    // The peer's pinned signed prekey (`PeerEntity.prekeyId` and `prekeyPub`), read inside [locked] by a set seal (the
    // session-set contract §5, revision 175): the pin as it stands when the seal decides, never the caller's copy of the
    // row read before the lock, which a pin landing meanwhile leaves stale. Null: the caller's prekey stands.
    private val pinnedPrekey: suspend (peerId: String) -> RatchetEngine.PeerPrekey? = { null },
    // Whether this phone lost its state toward the peer outside the set — a restore whose reset still waits
    // (`MeshManager.restoreResetsAwaitingPq`): §10's entry then starts §6's standing (revision 4). Read inside [locked];
    // nothing slow.
    private val stateLostToward: suspend (peerId: String) -> Boolean = { false },
    // A test seam beside option (d)'s restored record (contract §3, revision 37): more aliases of [peerId]'s inits this
    // phone answered before a wipe. Production leaves it empty: the record reaches the entry through a restore's mark or a
    // lost database key's (`SessionSetStore.restoredAnswered`, revision 176). At entry both join the dropped list as
    // `ANSWERED`, and a re-served one whose frame passes its AEAD on a scratch state counts as opened for entry (revision
    // 48). Read inside [locked].
    private val answeredBeforeWipe: suspend (peerId: String) -> List<SessionId> = { emptyList() },
    // Option (d)'s writer (§3): a peer's v4 init answered in the set, called after its commit, never under the lock
    // (`AnsweredInitWriter`, which coalesces the `identity.key` rewrites). Never called outside the set, so a release
    // build, where no pair is in it, writes nothing.
    private val onAnswered: suspend (peerId: String, alias: SessionId) -> Unit = { _, _ -> },
    // Whether this phone's own post-quantum is on (pqxdh §2, `PostQuantumSwitch.isOn`), for §1's seal-side entry: a seal
    // toward a peer whose ML-DSA key is pinned, or whose §7 row holds a v4 root it started, moves it into the set (§10).
    // Read inside [locked]; nothing slow. Off by default: a facade with no switch never enters a peer at a seal.
    private val pqOn: suspend () -> Boolean = { false },
    // The clock a seal toward a set peer reads for its stamp, itself and under the lock (the session-set contract §8,
    // revisions 147 and 148): never a `now` the caller read earlier, which would read as a fall. The lab wires its node's.
    private val stampClock: () -> Long = System::currentTimeMillis,
    // §12's counters for a committed set step (`MeshMetrics`' `dmSessionsAdded` / `dmSessionsDropped` / `dmLossesDeclared`
    // / `dmLossesHeard`), counted in the step's own transaction, as `pqRoots` is.
    private val onSetCounted: (SetCounter) -> Unit = {},
    // Of the set peers given, those whose scopes may export (the session-set contract §11, revision 113): the DM is
    // accepted, verified or authored, or the peer is on the roster of an active accepted group, and it isn't in
    // `blockedNodeIds`. Production wires `AcceptanceSnapshot.acceptsPeer` and `blockedNodeIds`; a read that fails
    // exports nothing. Batched,
    // and read outside the lock, like [exportsQuiet]. With none wired, no set peer exports.
    private val exportsSet: suspend (peerIds: Set<String>) -> Set<String> = { emptySet() },
    // Which held sessions form a set peer's relay unit (§11), the anchor first: the export marks each scope's place in it.
    // Revisions 116 to 118's rule; a test may pass another.
    private val relayUnit: RelayUnitRule = RelayUnit.REVISION_118,
    // pqxdh revision 16's group-only budget, drawn when a seal mints a lock's owed declaration toward a peer kept only
    // through a group's roster (the session-set contract's revisions 189 and 190): reserved inside the seal's unit under
    // the mutex, a spend once the unit commits and released if it rolls back ([locked]), never drawn at the lock's step.
    // In memory, as before: a restart refills it. Null: no peer draws (a facade with no keep set).
    private val groupOnlyBudget: PqResetBudget? = null,
    // Whether a pinned [peerId] draws on [groupOnlyBudget]: kept only through a roster, not accepted (the pqxdh contract's
    // revision 16; a direct contact never draws). Read outside [locked], like [pqKept]: acceptance reads DataStore and Room.
    private val drawsOnGroupBudget: suspend (peerId: String) -> Boolean = { false },
) {
    /** §12's four counters of the session set, one per committed event. */
    enum class SetCounter {
        /** A session added on either side: the peer's init, or one this phone started. */
        SESSION_ADDED,

        /** A session that left the set: by age, by the cap, or a migrated root at its expiry. */
        SESSION_DROPPED,

        /** A loss this phone declared: its flagged start minted. */
        LOSS_DECLARED,

        /** A loss of the peer's that §6 applied. */
        LOSS_HEARD,

        /**
         * A seal's sending effects [setEffects] could not take: its buffer was full. The persisted debt runs on the 60 s pass
         * instead (contract §8, revision 143).
         */
        SET_EFFECTS_DROPPED,
    }

    /**
     * Counts [peerId]'s committed step's [effects] on §12's counters, and our declaration when [declared]; a loss heard from
     * the peer, owed toward it or declared toward it also moves its [lossMark].
     */
    private fun countSet(
        peerId: String,
        effects: List<SessionEffect>,
        declared: Boolean = false,
    ) {
        for (effect in effects) {
            when (effect) {
                is SessionEffect.Added -> onSetCounted(SetCounter.SESSION_ADDED)
                is SessionEffect.Dropped -> onSetCounted(SetCounter.SESSION_DROPPED)
                is SessionEffect.LossHeard -> onSetCounted(SetCounter.LOSS_HEARD)
                else -> Unit
            }
        }
        if (declared) onSetCounted(SetCounter.LOSS_DECLARED)
        if (declared ||
            effects.any { it is SessionEffect.LossHeard || it is SessionEffect.DeclareLoss }
        ) {
            lossMarks.merge(peerId, 1L, Long::plus)
        }
    }

    // Per set peer, how many losses this run heard from it or declared toward it ([lossMark]). In memory.
    private val lossMarks = ConcurrentHashMap<String, Long>()

    /**
     * How many losses this run of the facade has heard from set peer [peerId], or declared toward it (owed or minted),
     * whatever the cause: a count that only grows, so a caller that read it earlier sees whether a loss came since (the
     * session-set contract §6, revision 179: such a loss drops the user's held on-demand reset, which it covers). In
     * memory: a restart starts every count at 0, and drops the hold that reads it as well. A step whose transaction rolls
     * back after counting moves it too, which only ever drops a hold.
     */
    fun lossMark(peerId: String): Long = lossMarks[peerId] ?: 0L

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
    private suspend fun <T> locked(block: suspend () -> T): T {
        // Where this call's own seal effects start in [sealedEffects]: what a step queued that its transaction then rolled
        // back never leaves (the crypto review), since the debt it names was rolled back with it.
        var mark = -1
        var committed = false
        var moves: List<ViewMove> = emptyList()
        var declared: List<DeclaredLoss> = emptyList()
        var reservations: List<Long> = emptyList()
        try {
            return transact
                .transact {
                    mutex.withLock {
                        mark = synchronized(sealedEffects) { sealedEffects.size }
                        budgetReservations.clear()
                        try {
                            block()
                        } finally {
                            moves = takeViewMoves()
                            declared = takeDeclaredLosses()
                            reservations = budgetReservations.toList().also { budgetReservations.clear() }
                        }
                    }
                }.also { committed = true }
        } finally {
            if (!committed && mark >= 0) {
                synchronized(sealedEffects) { while (sealedEffects.size > mark) sealedEffects.removeAt(sealedEffects.lastIndex) }
            }
            // After the critical section, never under [mutex]: a collector's own run takes the lock. A set write's view move
            // is reported only once its transaction committed; a rolled-back one moved nothing.
            if (committed) moves.forEach { reportRootChange(it.peerId, it.before, it.after) }
            // As a view move: a declaration whose unit rolled back was never minted, so it reports nothing.
            if (committed) declared.forEach { declaredLossesFlow.tryEmit(it) }
            // Revision 190: a group-only token reserved inside this unit is spent once the unit committed, and released when it
            // rolled back (nothing was sent). The reservation counted from the mint on, so no other unit could mint on it.
            reservations.forEach { if (committed) groupOnlyBudget?.commit(it) else groupOnlyBudget?.release() }
            flushSealedEffects()
        }
    }

    // The group-only tokens this unit's seals reserved when they minted ([noteSealed]), each the mint's time: spent once the
    // unit commits, released if it rolls back ([locked]). Written and read under [mutex] only.
    private val budgetReservations = ArrayList<Long>()

    /** §3 and §4 for a set peer's frame, reading and never writing ([SetOpener]). */
    private val setOpener: SetOpener? = setStore?.let { SetOpener(engine, store, it, dhIdentityPriv) }

    /** §5's seal for a set peer, reading and never writing ([SetSealer]); the facade persists what it returns. */
    private val setSealer = SetSealer(engine, dhIdentityPriv, log)

    /**
     * Where a frame of one peer opens (contract §1, §10): [Member] — the peer has set rows, and membership outlives every
     * predicate (revision 24) — or [Entering]: not yet, but the frame carries a v4 init, and §10's migrated record waits to
     * commit with the frame if, and only if, it opens; or §1 admits the peer by durable evidence and the frame is signed and
     * carries an init ([Entering.byEvidence], revision 57), and the record commits with the frame's verdict, whatever it is
     * but a duplicate.
     */
    private sealed interface SetPath {
        val record: SessionSetRecord
        val stamp: SessionSetEntry.FingerprintStamp?
    }

    private class Member(
        override val record: SessionSetRecord,
    ) : SetPath {
        override val stamp: SessionSetEntry.FingerprintStamp? get() = null
    }

    private class Entering(
        val entry: SessionSetEntry.Entry,
        /**
         * §1's entry by durable evidence (revision 57): the peer is [admitted] and the frame is signed and carries an init of
         * any kind. Entry then happens in the frame's own unit before §3 judges it, and commits on a failure too
         * ([commitSetFailure]: the core's failure step with it), unless the trial is a duplicate (the frame's first verdict
         * only, revision 58).
         */
        val byEvidence: Boolean = false,
    ) : SetPath {
        override val record: SessionSetRecord get() = entry.record
        override val stamp: SessionSetEntry.FingerprintStamp? get() = entry.stamp
    }

    /**
     * [SetPath] for [peerId]'s frame [header] at [now]. Entry needs §1's event and this phone's set store. A v4 init enters
     * (it must still open: the caller commits the record only with the frame); it doesn't wait for consent (revision 46, the
     * maintainer's decision): any v4 init that opens enters it, a stranger's included, so no v4 init meets FSR §7. Consent
     * gates what this phone sends instead — sealing, answering, a declaration's mint, DM scope exports — each as sc3w and
     * ajfq have it, read for the set. And a peer §1 admits by durable evidence ([admitted]) enters at its first [signed]
     * frame that carries an init of any kind ([Entering.byEvidence], revision 57), so no classical init from it meets FSR
     * §7, where only the kind rule once kept it from replacing the v4 root that was §1's only record. An unsigned frame never
     * enters; it opens on FSR §7 under the roots held alone ([contextFor]'s `heldRootsOnly`, revision 58). A locked peer's
     * classical init enters whatever its date (revision 191). Never reads `pqOn()` (revisions 24 and 57: an undecided
     * post-quantum counts as on for entry).
     */
    @Suppress("ReturnCount") // member, no init, v4, by evidence: each its own early return
    private suspend fun setPathFor(
        peerId: String,
        header: RatchetEngine.FrameHeader,
        now: Long,
        signed: Boolean,
    ): SetPath? {
        val sets = setStore ?: return null
        sets.loadSet(peerId)?.let { return Member(it) }
        val init = header.init ?: return null
        val classical = store.session(peerId)
        val byEvidence = signed && admitted(peerId, classical)
        if (init.pq == null && !byEvidence) return null
        return Entering(entryFor(peerId, classical, now), byEvidence)
    }

    /**
     * §10's entry for [peerId] from its §7 row [classical] at [now], not yet stored: the migrated record with `stateLost`
     * when this phone lost its state toward the peer ([stateLostAt]). Option (d) (revision 37): once restored, the inits
     * answered before the wipe join the dropped list, whether or not the entry carries a state loss (our restore reset
     * answered clears that, never the record), as the model's `enterSet` steps it. Only revision 48's answered entry needs
     * the state loss ([answeredAtEntry]). A lost database key's mark is a state loss too (revision 183), under which our own
     * unconfirmed classical session never becomes the declared one: the loss stays owed and is minted as v4 once the peer
     * is kept and its `pqkeys` are held. Under the caller's lock.
     */
    private suspend fun entryFor(
        peerId: String,
        classical: RatchetEngine.SessionState?,
        now: Long,
    ): SessionSetEntry.Entry {
        val sets = checkNotNull(setStore)
        val stateLost = stateLostAt(peerId, classical, now)
        // Revision 183: a lost key's state loss, with no restore's hold beside it, keeps our own unconfirmed classical
        // session (a §7 reset the peer's lock refused, sent while the peer was a stranger) from becoming the declared one.
        val lostKeyOnly = stateLost && !stateLostToward(peerId) && sets.lostKeyMark(peerId, now)
        val entry = SessionSetEntry.of(classical, now, stateLost, ownResetDeclares = !lostKeyOnly)
        val answered =
            (answeredBeforeWipe(peerId) + sets.restoredAnswered(peerId, now)).distinct().takeIf { it.isNotEmpty() }
                ?: return entry
        val step = SessionSet.step(entry.record.set, SessionEvent.RestoredAnswered(answered, now), sendContext(peerId))
        val record = SessionSetRecord(step.set, entry.record.keys, entry.record.enteredAt)
        return SessionSetEntry.Entry(record, entry.migratedIds, entry.stamp)
    }

    /**
     * The set record a seal toward [peerId] goes through at [now], under the caller's lock (contract §1, §10): the peer's
     * own when it has set rows; else, when §1 holds — this phone's post-quantum is on ([pqOn]) and the peer's ML-DSA key is
     * pinned here, or the §7 row [classical] holds a v4 root the peer started (the record that a v4 init from it opened) —
     * the §10 entry, stored and entered in the seal's own unit before the seal reads it (revision 42: a seal enters). Null:
     * the peer stays on FSR §7 (no set store, post-quantum off, or §1 doesn't hold).
     */
    private suspend fun setForSeal(
        peerId: String,
        classical: RatchetEngine.SessionState?,
        now: Long,
    ): SessionSetRecord? {
        val found = setOrEntryForSeal(peerId, classical, now) ?: return null
        found.entry?.let { enterAtSeal(peerId, it) }
        return found.record
    }

    /**
     * Revision 77 §1: the port's FSR §7 count of three toward [peerId], a peer §1 admits that holds no set rows. Enters it
     * ([setForSeal]'s entry) and steps the core's one input that owes the heuristic's declaration
     * ([SessionSet.oweUnreadable]: guarded, the 6 h floor stamped), committed together; the caller mints the owed
     * declaration at once when ready ([SessionEffect.DeclareLoss]), or the 60 s pass does. Null when the peer is a member
     * already (the core's own heuristic counts there) or not admitted (FSR §7's reset runs).
     */
    suspend fun oweUnreadableOnEntry(
        peerId: String,
        now: Long,
    ): List<SessionEffect>? =
        locked {
            val sets = setStore ?: return@locked null
            if (sets.loadSet(peerId) != null) return@locked null
            val record = setForSeal(peerId, store.session(peerId), now) ?: return@locked null
            val step = SessionSet.oweUnreadable(record.set, now, sendContext(peerId))
            val owed = record.after(step.set, step.effects)
            if (owed != record) sets.storeSet(peerId, owed)
            countSet(peerId, step.effects, declared = false)
            if (step.effects.isNotEmpty()) log("owed a declaration to $peerId on FSR §7's count at entry (contract §1, revision 77)")
            step.effects
        }

    /** A seal's set record ([setForSeal]), and the §10 entry it would commit, not yet stored, when the peer isn't in yet. */
    private class SealEntry(
        val record: SessionSetRecord,
        val entry: SessionSetEntry.Entry?,
    )

    /**
     * [setForSeal] without the write: the peer's record, or the entry §1 admits it by, unstored, so a seal that then sends
     * nothing (sc3w's quiet gate) leaves no set rows, no cleared send chain and no root move behind (security review, 3a).
     */
    private suspend fun setOrEntryForSeal(
        peerId: String,
        classical: RatchetEngine.SessionState?,
        now: Long,
    ): SealEntry? {
        val sets = setStore ?: return null
        sets.loadSet(peerId)?.let { return SealEntry(it, entry = null) }
        if (!admitsAtSeal(peerId, classical)) return null
        val entry = entryFor(peerId, classical, now)
        return SealEntry(entry.record, entry)
    }

    /**
     * §1 at a seal toward a peer with no set rows yet: this phone's post-quantum is on and §1 admits the peer ([admitted]).
     * Under the caller's lock.
     */
    private suspend fun admitsAtSeal(
        peerId: String,
        classical: RatchetEngine.SessionState?,
    ): Boolean = admitted(peerId, classical) && pqOn()

    /**
     * §1's durable evidence for [peerId], which holds no set rows (revision 57): its ML-DSA key is pinned here (the raw pin,
     * kept or not: a pinned stranger is admitted too), or its §7 row [classical] holds a v4 root **the peer started** — the
     * record that a v4 init from it opened here. Our own v4 root never counts, nor a draining previous root of either kind.
     * Never reads `pqOn()`: an undecided post-quantum counts as on for entry; a seal adds it ([admitsAtSeal]). Under the
     * caller's lock.
     */
    private suspend fun admitted(
        peerId: String,
        classical: RatchetEngine.SessionState?,
    ): Boolean {
        val peerStartedV4 = classical != null && classical.rootIsPq && !classical.weAreInitiator
        return peerStartedV4 || pqPeer(peerId).locked
    }

    /**
     * Whether a failed frame of [peerId] goes to the set's failure path ([commitSetFailure], which decides again under the
     * lock): the peer has set rows, or §1 admits it and the frame is [signed] and carries an init ([setPathFor]'s entry by
     * durable evidence, revision 57), whatever its date (revision 191). False: FSR §7's failure path.
     */
    suspend fun goesToSet(
        peerId: String,
        wireHeader: RatchetHeader,
        signed: Boolean,
    ): Boolean {
        val mayEnter = signed && wireHeader.init != null
        return locked {
            val sets = setStore ?: return@locked false
            sets.loadSet(peerId) != null || (mayEnter && admitted(peerId, store.session(peerId)))
        }
    }

    /** Commits [entry] at a seal, under the caller's lock (§10, revision 42). */
    private suspend fun enterAtSeal(
        peerId: String,
        entry: SessionSetEntry.Entry,
    ) {
        checkNotNull(setStore).storeSet(peerId, entry.record)
        enter(peerId, entry, entry.record)
        bumpRootGeneration(peerId)
        log("entered the session set with $peerId at a seal (contract §1, revision 42)")
    }

    /**
     * Whether this phone lost its state toward [peerId] outside the set, at entry (§10, revisions 4 and 31): the restore's
     * in-memory hold or dgj2's armed anchor ([stateLostToward]), or the persisted mark ([SessionSetStore.restoredMark]) that
     * outlives a restart for every peer the restore reset, a non-contact co-member included, or that a lost database key's
     * record names (revision 183). Not once our own initiator row is confirmed: our restore reset was answered, as dgj2
     * disarms an anchor then, or, after a lost key, a classical session we started since the loss was confirmed. A
     * confirmed responder row doesn't count: adoption confirms it, a re-served pre-wipe init's included.
     */
    private suspend fun stateLostAt(
        peerId: String,
        classical: RatchetEngine.SessionState?,
        now: Long,
    ): Boolean {
        // Our own restore reset answered: an initiator row confirmed. A responder row is confirmed at adoption, so a
        // re-served init from before the wipe adopted since says nothing about our loss.
        if (classical?.confirmed == true && classical.weAreInitiator) return false
        return stateLostToward(peerId) || checkNotNull(setStore).restoredMark(peerId, now)
    }

    /**
     * Marks [peerIds] restored at [now] ([SessionSetStore.markRestored]): the backup restore's reset set, so each enters
     * the set carrying `stateLost` even after a restart. One locked write.
     */
    suspend fun markRestored(
        peerIds: Collection<String>,
        now: Long,
        // Option (d)'s record as the restored `identity.key` holds it (§3), by peer: kept with each mark for the entry.
        answered: Map<String, List<SessionId>> = emptyMap(),
    ) {
        if (peerIds.isEmpty() && answered.isEmpty()) return
        locked { setStore?.markRestored(peerIds, now, answered) }
    }

    /**
     * The peers a restore marked ([markRestored], not a lost key's marks) whose restore reset hasn't gone yet at [now]: no
     * set record (its entry, and the state loss it owes, is still to come) and no §7 reset sealed to it (`lastResetSentAt`
     * on its classical row, the test [resetPlan]'s after-wipe branch reads: the restore's reset went the classical way, to
     * a peer without `CAP_PQ` then, and gaining it later owes nothing more). No clock is compared: the classical rows and
     * the marks are both left out of a backup, so a classical row standing beside a live mark was written after the
     * restore, and a row projected from the set appears only once the peer entered, which ends the mark. A §7 reset that
     * was declined (no prekey, say) stamps nothing, so that peer's reset is still owed. One locked read.
     */
    suspend fun restoreMarkedOutsideTheSet(now: Long): List<String> =
        locked {
            val sets = setStore ?: return@locked emptyList()
            sets.restoreMarkedPeers(now).filter { peer -> sets.loadSet(peer) == null && (store.session(peer)?.lastResetSentAt ?: 0L) == 0L }
        }

    /**
     * A lost database key's marks at [now] (the session-set contract §3, revision 176): option (d)'s [answered] ids by peer,
     * as `identity.key` held them at the loss ([LostDatabaseKey.marks]), each kept as a restore keeps its record
     * ([SessionSetStore.markAnswered]) with a state loss of the lost key's kind (revision 183). They join the dropped list as
     * `ANSWERED` when the peer enters the set, whatever brings it there ([entryFor]): a re-served copy of an init this phone
     * answered before the loss then adds nothing, and enters the peer if it passes its AEAD (revision 48). The entry owes
     * the state loss's declaration, minted as v4 after the accept. A peer already in the set is left out: its
     * entry is past, and a mark would only wait for the next. One locked write.
     */
    suspend fun markAnsweredBeforeLoss(
        answered: Map<String, List<SessionId>>,
        now: Long,
    ) {
        if (answered.isEmpty()) return
        locked {
            val sets = setStore ?: return@locked
            sets.markAnswered(answered.filterKeys { sets.loadSet(it) == null }, now)
        }
    }

    /**
     * Peers whose owed re-seal a caller is running now ([beginResealRun] to [endReseal], in memory): the timer pass
     * ([stepSetTimers]) and a second effect leave them to that run. Entered only by the caller, just before the run, and
     * left in its `finally`, so a step whose transaction rolled back, or whose effects never reached the caller, leaves no
     * peer stuck here. A restart empties it, so a persisted [SessionSetRecord.resealGeneration] runs again then.
     */
    private val resealsInFlight = HashSet<String>()

    /** A failed run's back-off: the owed [generation] it failed at, when the pass may retry it, and the failures in a row. */
    private class ResealRetry(
        val generation: Long,
        val until: Long,
        val fails: Int,
    )

    /**
     * When the timer pass may next re-run each peer's owed re-seal, and how many runs in a row failed (in memory). A re-run
     * the core's burst bound never sees must not repeat every 60 s: each re-seals the same ids under fresh chain indices,
     * and toward an away peer the gap would pass custody's 200 and leave the epoch `EPOCH_GONE` (crypto review). A failure
     * backs off from [RESEAL_RETRY_MS] doubling to [RESEAL_RETRY_MAX_MS]; a start runs it once at once.
     *
     * Keyed by the owed generation the run failed at (revision 143, §8): a back-off holds only the retry of that very debt.
     * A step that fires a fresh re-seal bumps the persisted generation, which voids the back-off by itself ([backedOff]),
     * whatever a rollback, a nested transaction or a cancellation after the commit does: a rolled-back bump leaves the
     * generation, and the back-off, as they were. A failing run whose generation is no longer current leaves a back-off at
     * that stale generation, which holds nothing back ([endReseal]).
     */
    private val resealRetries = HashMap<String, ResealRetry>()

    /** Whether [peerId]'s owed run at [generation] is held off at [now] by a failed run of that same generation. */
    private fun backedOff(
        peerId: String,
        generation: Long,
        now: Long,
    ): Boolean =
        synchronized(resealsInFlight) {
            val retry = resealRetries[peerId]
            retry != null && retry.generation == generation && now < retry.until
        }

    /**
     * The [SessionSetRecord.resealGeneration] after a step's [effects]: bumped when the step asks for a re-seal (revision
     * 43). The bump is also what voids a failed run's back-off ([resealRetries]): a fresh re-seal owes none (revision 143).
     */
    private fun resealGenerationAfter(
        prior: Long,
        effects: List<SessionEffect>,
    ): Long = if (effects.any { it.isResealRun }) prior + 1 else prior

    /**
     * The re-seal request (its [SessionSetRecord.resealGeneration]) that only an armed run made, by peer (the session-set
     * contract §6, revision 167): its run flushes the seeds only with a DM to seal. Tied to the request, never kept per peer,
     * so a run owed for any other cause still flushes (iOS's crypto-reviewer): a request a loss's run made, or one written
     * over an unmarked request that stood, is not marked. In memory: a restart forgets it, and the run flushes then.
     * Guarded by [resealsInFlight].
     */
    private val armedRequests = HashMap<String, Long>()

    /**
     * Notes the request a committed step wrote toward [peerId] ([prior] to [next]): marked as an armed run's when the step's
     * only runs were armed ones ([SessionEffect.ArmedReseal]) and the request it replaces was none or marked itself; else
     * the mark goes, and the run flushes.
     */
    private fun noteResealRequest(
        peerId: String,
        prior: Long,
        next: Long,
        effects: List<SessionEffect>,
    ) {
        if (next == prior) return
        val armedOnly = SessionEffect.ArmedReseal in effects && SessionEffect.Reseal !in effects
        synchronized(resealsInFlight) {
            if (armedOnly && (prior == 0L || armedRequests[peerId] == prior)) armedRequests[peerId] = next else armedRequests -= peerId
        }
    }

    /**
     * What §5 needs in the core's steps toward [peerId]: its pinned prekey ids and our readiness, read under the lock. The
     * KEM prekey is [pqPeer]'s raw readiness: on the open path readiness decides nothing but a start, which no open makes.
     */
    private suspend fun sendContext(peerId: String): SendContext {
        val kem = pqPeer(peerId).kem
        return SendContext(peerSpk = peerSpkId(peerId), peerKem = kem?.id, readyPq = kem != null)
    }

    /** Whether [peerId] is in the set (§1): it has set rows. One locked read; membership never reads `pqOn()`. */
    suspend fun isInSet(peerId: String): Boolean = locked { setStore?.loadSet(peerId) != null }

    /**
     * The set's peers, read without the lock or the database ([SessionSetStore.setPeersNow]): null before
     * [loadSetPeersNow] ran, or with no set store. For a path that may not wait (the router's seen-copy hook, which
     * queues only a set sender's copy for the sealed-again test, the session-set contract §4). Over-inclusive at worst.
     */
    fun setPeersNow(): Set<String>? = setStore?.setPeersNow()

    /** Loads [setPeersNow], once, at the mesh's start. */
    suspend fun loadSetPeersNow() {
        setStore?.loadSetPeersNow()
    }

    /**
     * Whether a seal toward [peerId] now goes through the set: the peer is in it, or §1 admits it at this seal
     * ([admitsAtSeal]), whose unit enters it. What the re-send stamp reads (`ResendStamp`, contract §6, revision 80), so a
     * late first send that enters the peer travels like a re-seal to a member. One locked read; nothing is written.
     */
    suspend fun sealsInSet(peerId: String): Boolean =
        locked {
            val sets = setStore ?: return@locked false
            sets.loadSet(peerId) != null || admitsAtSeal(peerId, store.session(peerId))
        }

    /** Whether the quota hold's re-sends toward a peer can go now ([resendReadiness], the session-set contract §6, revision 92). */
    enum class ResendReadiness {
        /** In the set (or admitted at the seal), not held back by the keep set, and a DM seal would go now. */
        GOES,

        /** Still a set peer, but a DM seal would wait now (§5's `Wait`: its init waits on the peer's prekeys). */
        WAITS,

        /** Out of the set, or outside the keep set: its re-sends' waits end. */
        GONE,
    }

    /**
     * Whether a re-send toward [peerId] can go at [now] (revision 92's "able to go"): the peer seals in the set
     * ([sealsInSet]), is in the keep set where pinned, and §5 would seal or start, not wait. Read as the seal reads it
     * ([SetSealer.seal]): the set stepped to [now] by a `Tick` in memory first. A standing that can't be read (no set store,
     * a failed read) is WAITS (revision 95). `blockedNodeIds` is the caller's to read. One locked read; nothing is
     * written.
     */
    suspend fun resendReadiness(
        peerId: String,
        now: Long,
    ): ResendReadiness {
        if (!keptIfPinned(peerId)) return ResendReadiness.GONE
        val ctx = sendContext(peerId)
        // A standing that can't be read reads as in the set, never classical (revision 95): the waits keep their place.
        return runCatchingUnlessCancelled {
            locked {
                val sets = setStore ?: return@locked ResendReadiness.WAITS
                val record = sets.loadSet(peerId)
                when {
                    record == null && !admitsAtSeal(peerId, store.session(peerId)) -> ResendReadiness.GONE

                    record != null && SessionSet.sendSession(SessionSet.step(record.set, SessionEvent.Tick(now), ctx).set, ctx) ==
                        SendChoice.Wait -> ResendReadiness.WAITS

                    else -> ResendReadiness.GOES
                }
            }
        }.getOrElse {
            log("re-send readiness toward $peerId unreadable: ${it.javaClass.simpleName}")
            ResendReadiness.WAITS
        }
    }

    /**
     * The session a ✓✓ to set peer [peerId] is sealed under now (§5's first live session, the one a frame that carries no
     * init goes under), as text: revision 69's "this phone's send session" for the answered record. Null when the peer is
     * not in the set or no session is live.
     */
    suspend fun answerSessionOf(peerId: String): String? =
        locked { setStore?.loadSet(peerId)?.set?.let { SendRules.firstLive(it)?.id?.toString() } }

    /**
     * The set sessions held toward [peerId] now, each `id:STATE`, ids and states only; empty outside the set. A lab aid's
     * read (`InboundPipeline.sealedAgainNotes`): one locked read, nothing written, never a decision.
     */
    suspend fun setSessionsOf(peerId: String): List<String> =
        locked {
            setStore
                ?.loadSet(peerId)
                ?.set
                ?.sessions
                .orEmpty()
                .map { "${it.id}:${it.state}" }
        }

    /** The sealed-again ✓✓ ids owed to each set peer that owes any (revision 68 §4): read once at a start. */
    suspend fun reAnswersOwed(): Map<String, List<String>> = locked { setStore?.reAnswersOwed().orEmpty() }

    /**
     * Persists [peerId]'s owed sealed-again ✓✓ ids (revision 68 §4): inside the commit that opened a fresh seal, and again
     * once a batch is sent. A peer not in the set keeps nothing. [ids] is read under the lock, so the writes land in the
     * order their snapshots were taken: a snapshot read before the lock could land after a newer one and put an answered
     * id back on disk (crypto review of step 3a).
     */
    suspend fun storeReAnswersOwed(
        peerId: String,
        ids: () -> Collection<String>,
    ) {
        locked { setStore?.storeReAnswersOwed(peerId, ids().toList()) }
    }

    /** [isInSet] for a caller already inside [locked]. */
    private suspend fun inSetUnderLock(peerId: String): Boolean = setStore?.loadSet(peerId) != null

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

    private val unitMovesFlow =
        MutableSharedFlow<String>(extraBufferCapacity = ROOT_CHANGES_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * A set peer whose relay unit moved while its exported scopes stayed the same (the session-set contract §11): only an
     * [ExportedRoots.sessions] entry's [SessionScope.unitIndex] changed, as when a frame opens under another held session
     * and the anchor follows it (revision 118). Apart from [rootChanges], whose readers re-derive and re-issue on every
     * report: the subscription plan is the one reader a unit move concerns. Emitted after the critical section, never under
     * [mutex], like [rootChanges]; the value is the peer id.
     */
    val unitMoves: SharedFlow<String> = unitMovesFlow.asSharedFlow()

    private val anchorMovesFlow =
        MutableSharedFlow<String>(extraBufferCapacity = ROOT_CHANGES_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * A set peer whose dgj2 restore anchor ([ExportedRoots.restoreAnchorRoot]) moved while its exported scopes stayed the
     * same (the session-set contract §11, revision 158): the first live session in §5's order changed, as when our own start
     * is confirmed beside the peer's live session. The anchor keeper's own input, taken unfiltered: the anchor moves when a
     * session's state does (an add, a confirm, a drop, a standing's end), so a stranger's unit flips never reach the keeper.
     * One exception is left out: with no session live and no standing, the anchor is the unit's anchor (revision 158's
     * fallback), which a frame opening under another held session moves (revision 118); a move between two fallbacks is
     * reported as a unit move only, and the row follows it at the next heal. Entering the fallback (a standing ending with
     * none live) is reported here. Not [unitMoves], whose reader asks the scope table, which
     * holds no scope with the relays off and none of a peer's before its derivation lands: a move heard only there left the
     * row on a session the peer may age out, until the next heal. Emitted after the critical section, never under [mutex],
     * like [rootChanges]; the value is the peer id.
     */
    val anchorMoves: SharedFlow<String> = anchorMovesFlow.asSharedFlow()

    /** A set peer's sending effects a seal's own step fired ([setEffects]). */
    class SetEffects(
        val peerId: String,
        val effects: List<SessionEffect>,
    )

    // Suspending on overflow, so a full buffer shows: [flushSealedEffects]' `tryEmit` then answers false, and it is counted.
    private val setEffectsFlow =
        MutableSharedFlow<SetEffects>(extraBufferCapacity = SET_EFFECTS_BUFFER, onBufferOverflow = BufferOverflow.SUSPEND)

    // What [sealSetUnderLock] fired, held until its critical section ends ([flushSealedEffects]).
    private val sealedEffects = ArrayList<SetEffects>()

    /** A set write's scope view before and after, held for [locked] to report once its transaction commits. */
    private class ViewMove(
        val peerId: String,
        val before: ScopeView?,
        val after: ScopeView?,
    )

    /**
     * The view moves of the critical section now running, under [mutex]: [stepSet] and every other set writer that doesn't
     * report on its own queue here ([queueViewMove]), and [locked] reports them after the commit, so a session dropped by
     * a frame-driven event (an undecryptable frame past a session's age, a downgrade refusal) moves the scope table at
     * once, as a tick's drop does, never at the scope plane's 60 s poll.
     */
    private val viewMoves = ArrayList<ViewMove>()

    /** Queues [peerId]'s view move for [locked] to report after the commit. Under the lock. */
    private fun queueViewMove(
        peerId: String,
        before: ScopeView?,
        after: ScopeView?,
    ) {
        viewMoves += ViewMove(peerId, before, after)
    }

    /** The current critical section's queued view moves, taken. Under the lock. */
    private fun takeViewMoves(): List<ViewMove> =
        if (viewMoves.isEmpty()) {
            emptyList()
        } else {
            viewMoves.toList().also { viewMoves.clear() }
        }

    /**
     * The sending effects a seal's step fired toward a set peer — a due deferred [SessionEffect.Reseal] its sweep released, a
     * [SessionEffect.DeclareLoss] (the 48 h retry its Tick ran) — for the caller to apply as every other input's are (the
     * session-set contract §8, revisions 142 and 143: whichever input fires an effect applies it). A seal is called from many
     * places, some inside a write transaction of their own, so its effects leave by this flow rather than its return value.
     *
     * Emitted after the critical section, never under [mutex]. The step that fired each persisted it first (the re-seal as
     * owed, [SessionSetRecord.resealGeneration]; the declaration as [PeerSessions.owedDeclaration]), so a collector reads
     * committed state: its own run takes the lock, and with the DI's transactor a write transaction, which waits for the
     * caller's to end. A seal whose own transaction throws emits nothing. Buffered [SET_EFFECTS_BUFFER] deep: one that
     * finds the buffer full is dropped, counted ([SetCounter.SET_EFFECTS_DROPPED]) and logged, and with no collector
     * (stopped, or not yet subscribed: there is no replay) it is dropped unseen. Either way the step persisted the debt,
     * whose bumped generation voids any back-off a failed run left ([resealRetries]), so the next 60 s pass
     * ([stepSetTimers], [declarationsDue]) runs it, a minute late at most.
     */
    val setEffects: SharedFlow<SetEffects> = setEffectsFlow.asSharedFlow()

    /** Emits what [sealSetUnderLock] fired since the last flush; the caller holds no lock. */
    private fun flushSealedEffects() {
        val due =
            synchronized(sealedEffects) {
                if (sealedEffects.isEmpty()) return
                sealedEffects.toList().also { sealedEffects.clear() }
            }
        for (fired in due) {
            if (!setEffectsFlow.tryEmit(fired)) {
                onSetCounted(SetCounter.SET_EFFECTS_DROPPED)
                log("session set: a seal's effects toward ${fired.peerId} were dropped (buffer full): the 60 s pass runs them")
            }
        }
    }

    /** Why this phone declared a loss toward a set peer ([DeclaredLoss]), as the seal that minted it reads it. */
    enum class DeclaredCause {
        /** Our state loss (a restore, a lost database key, a wipe): [PeerSessions.owesStateLoss], or a restore's reset. */
        STATE_LOSS,

        /** §6's heuristic ([LossCause.UNDECRYPTABLE]), or FSR §7's own count (`ResetCause.UNREADABLE`) entering the peer. */
        UNDECRYPTABLE,

        /** §3's lock: the peer's downgrade refused ([LossCause.LOCK]). */
        LOCK,

        /** §6's 48 h retry of a standing declaration left unconfirmed ([LossCause.RETRY]). */
        RETRY,

        /** Revision 175 as amended: our v4 start replacing a standing classical declaration ([SendRules.upgradeReplacesDeclaration]). */
        UPGRADE,

        /** The user's on-demand reset (`ResetCause.ON_DEMAND`). */
        REQUESTED,
    }

    /**
     * One declaration this phone minted toward [peerId] (§6: a flagged v4 start), [sessionId] the declared session, [at]
     * the seal's `now` on this phone's clock (never its stamp, which may lead by up to θ). Local only: a debug build's chat
     * notice reads it, and nothing of it goes on the wire or into the set's vectors (it is no [SessionEffect]).
     */
    class DeclaredLoss(
        val peerId: String,
        val sessionId: SessionId,
        val cause: DeclaredCause,
        val at: Long,
    )

    private val declaredLossesFlow =
        MutableSharedFlow<DeclaredLoss>(extraBufferCapacity = DECLARED_LOSSES_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Every declaration this phone minted toward a set peer ([DeclaredLoss]), once the unit that minted it committed: queued
     * by [sealSetUnderLock] when its seal's start was flagged ([SetSealer.Outcome.Sealed.declared]), taken in [locked]'s
     * critical section with the view moves and emitted after it, never under [mutex], and never for a unit that rolled back.
     * A fold into a fresh standing mints nothing, so it emits nothing. FSR §7's classical resets emit nothing here. No
     * replay: a collector that subscribes late misses what went before, and a slow one loses the oldest past
     * [DECLARED_LOSSES_BUFFER]. A signal for the user's eyes only, never the debt (that is persisted in the core): nothing
     * reads it to decide what to send. `tryEmit` only, so a seal never suspends on it.
     */
    val declaredLosses: SharedFlow<DeclaredLoss> = declaredLossesFlow.asSharedFlow()

    // The declarations [sealSetUnderLock] minted in the critical section now running, under [mutex]; [locked] takes them.
    private val declaredQueue = ArrayList<DeclaredLoss>()

    /** The current critical section's queued declarations, taken. Under the lock. */
    private fun takeDeclaredLosses(): List<DeclaredLoss> =
        if (declaredQueue.isEmpty()) {
            emptyList()
        } else {
            declaredQueue.toList().also { declaredQueue.clear() }
        }

    /**
     * Why the declaration a seal toward [before]'s peer just minted was made, read in this order: the state loss owed before
     * the seal; a [SessionEffect.DeclareLoss] in the seal's own [effects] (its Tick's 48 h retry); the declaration owed
     * before the seal; the caller's [hint] (an entry at a reset, whose record owes nothing for FSR §7's causes); and the
     * upgrade [upgrade] detected before the seal. The record checks come first: they name the debt the mint paid.
     */
    private fun declaredCause(
        before: PeerSessions,
        effects: List<SessionEffect>,
        hint: DeclaredCause?,
        upgrade: Boolean,
    ): DeclaredCause? =
        DeclaredCause.STATE_LOSS.takeIf { before.owesStateLoss }
            ?: effects.firstNotNullOfOrNull { (it as? SessionEffect.DeclareLoss)?.cause }?.let(::declaredOf)
            ?: before.owedDeclaration?.let(::declaredOf)
            ?: hint
            ?: DeclaredCause.UPGRADE.takeIf { upgrade }

    private fun declaredOf(cause: LossCause): DeclaredCause =
        when (cause) {
            LossCause.UNDECRYPTABLE -> DeclaredCause.UNDECRYPTABLE
            LossCause.LOCK -> DeclaredCause.LOCK
            LossCause.RETRY -> DeclaredCause.RETRY
        }

    /**
     * What [declaredCause] reads from a reset's own cause when the reset itself mints ([mintDeclaration]): an entry at a
     * reset whose §7 cause the entered record doesn't carry. A restore's marker re-sends ([ResetCause.REMARK_OWN],
     * [ResetCause.RESEND_OWN]) are a state loss's; an owed declaration names its cause in the record, so it hints nothing.
     */
    private fun declaredHint(cause: ResetCause): DeclaredCause? =
        when (cause) {
            ResetCause.ON_DEMAND -> DeclaredCause.REQUESTED
            ResetCause.UNREADABLE -> DeclaredCause.UNDECRYPTABLE
            ResetCause.AFTER_WIPE, ResetCause.REMARK_OWN, ResetCause.RESEND_OWN -> DeclaredCause.STATE_LOSS
            ResetCause.OWED_DECLARATION -> null
        }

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
        // [neverSealed]: whether the export waits on [exportsQuiet], which the first seal ends. Always false for a set
        // peer, whose export reads [exportsSet] instead.
        val quiet: Boolean,
        // A set peer's scopes, in add order, with each one's place in the unit ([ExportedRoots.sessions]); empty for a
        // classical peer.
        val sessions: List<SessionScope> = emptyList(),
        val confirmed: Boolean = pendingResetInit == null,
        // A set peer's dgj2 restore anchor ([ExportedRoots.restoreAnchorRoot], revision 158); null for a classical peer.
        val restoreAnchor: ByteArray? = null,
        // Whether [restoreAnchor] is revision 158's fallback, the unit's anchor: no standing and no session live. A first
        // open moves it (revision 118), so a move between two fallbacks is the unit's alone ([viewMove]).
        val anchorFallback: Boolean = false,
    ) {
        fun sameAs(other: ScopeView?): Boolean = sameRoots(other) && quiet == other?.quiet

        /**
         * The same scope roots, whatever [quiet] says: only the export rule could tell the two apart. A set peer's [root]
         * is its unit anchor's ([setExport]), so it is compared with the unit ([sameUnit]), not here.
         */
        fun sameRoots(other: ScopeView?): Boolean =
            other != null &&
                (isSet(other) || root.contentEquals(other.root)) &&
                sameBytes(prevRoot, other.prevRoot) &&
                prevRootExpiresAt == other.prevRootExpiresAt &&
                sameBytes(pendingResetInit, other.pendingResetInit) &&
                confirmed == other.confirmed &&
                sessions.map { it.exportRoot.toList() to it.rootTag } == other.sessions.map { it.exportRoot.toList() to it.rootTag }

        /**
         * The same place in the unit for every scope and the same anchor: a move that changes only these is [unitMoves]', not
         * [rootChanges]'.
         */
        fun sameUnit(other: ScopeView): Boolean =
            sessions.map { it.unitIndex } == other.sessions.map { it.unitIndex } && root.contentEquals(other.root)

        /**
         * The same restore anchor: it follows the first live session (revision 158), which can move with the scopes and the
         * unit unchanged, and a move of it is [anchorMoves]', which the dgj2 keeper rewrites its row on.
         */
        fun sameRestoreAnchor(other: ScopeView): Boolean = sameBytes(restoreAnchor, other.restoreAnchor)

        /** Both views are a set peer's: their scopes are [sessions]. */
        private fun isSet(other: ScopeView): Boolean = sessions.isNotEmpty() && other.sessions.isNotEmpty()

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
        when (viewMove(before, after)) {
            ViewMoveKind.ROOTS -> {
                rootChangesFlow.tryEmit(peerId)
            }

            ViewMoveKind.ANCHOR -> {
                anchorMovesFlow.tryEmit(peerId)
                // The unit often moves with it (our own start confirmed takes the unit too): its one reader hears that apart.
                if (before != null && after != null && !before.sameUnit(after)) unitMovesFlow.tryEmit(peerId)
            }

            ViewMoveKind.UNIT -> {
                unitMovesFlow.tryEmit(peerId)
            }

            ViewMoveKind.NONE -> {}
        }
    }

    /**
     * What a scope view's move reports: [rootChanges] for [ROOTS]; [anchorMoves] for [ANCHOR], and [unitMoves] too when the
     * unit moved with it; [unitMoves] for [UNIT]; nothing for [NONE].
     */
    enum class ViewMoveKind { ROOTS, ANCHOR, UNIT, NONE }

    private fun viewMove(
        before: ScopeView?,
        after: ScopeView?,
    ): ViewMoveKind {
        val same = before?.sameAs(after) ?: (after == null)
        return when {
            !same -> {
                ViewMoveKind.ROOTS
            }

            // Not between two fallbacks: every counted first open moves that anchor, and the keeper hears it at the heal.
            before != null && after != null && !before.sameRestoreAnchor(after) && !(before.anchorFallback && after.anchorFallback) -> {
                ViewMoveKind.ANCHOR
            }

            before != null && after != null && !before.sameUnit(after) -> {
                ViewMoveKind.UNIT
            }

            else -> {
                ViewMoveKind.NONE
            }
        }
    }

    /** What a set commit from [before] to [after] toward [peerId] would report ([reportRootChange]); for tests. */
    internal suspend fun debugSetViewMove(
        peerId: String,
        before: SessionSetRecord,
        after: SessionSetRecord,
    ): ViewMoveKind =
        locked {
            val ctx = sendContext(peerId)
            viewMove(setScopeView(peerId, before, ctx), setScopeView(peerId, after, ctx))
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
     * Whether [peerId]'s seal binds to the keep set ([pqKept], for a pinned peer only): what [sealAnswer] reads first, for a
     * caller that seals inside a transaction of its own and so reads it before opening that transaction.
     */
    suspend fun keptForSeal(peerId: String): Boolean = keptIfPinned(peerId)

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
        // [opensPastReplacementFloor]'s read-only judgement: the replacement floor taken as open. Never on a commit.
        floorLifted: Boolean = false,
    ): RatchetEngine.OpenContext {
        val session = store.session(peerId)
        val kemSecret = kemSecretFor(header)
        // Revisions 58 and 60: an init from a peer §1 admits with no set rows reaches FSR §7 only unsigned, or signed when its
        // entry failed ([setPathFor]); it opens under the roots §7 holds and never races or replaces one. Classical pairs
        // (nothing pinned, no v4 root the peer started) keep §7's path as it is.
        val heldRootsOnly = setStore != null && header.init != null && admitted(peerId, session)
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
            heldRootsOnly = heldRootsOnly,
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
                floorLifted ||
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
        // False for a frame the unsigned door admitted (ADR 059): in the set its init adds nothing (§3).
        signed: Boolean = true,
    ): RatchetEngine.OpenOutcome {
        val header = headerOf(wireHeader)
        val kept = keptIfPinned(peerId)
        setPathFor(peerId, header, now, signed)?.let { path ->
            val frame = setFrame(selfNodeId, peerId, peerIkPub, header, nonce, ct, aad, now, frameSentAt, null, signed, kept)
            return try {
                checkNotNull(setOpener).attempt(path.record, path.stamp, frame).outcome
            } finally {
                frame.kemSecret?.fill(0)
            }
        }
        return openWith(contextFor(selfNodeId, peerId, peerIkPub, header, now, frameSentAt), header, nonce, ct, aad, now)
    }

    /** One set trial's inputs ([SetOpener.Frame]); the caller zeroes its KEM secret once the trial is done. */
    @Suppress("LongParameterList") // the open's own inputs
    private suspend fun setFrame(
        selfNodeId: String,
        peerId: String,
        peerIkPub: ByteArray,
        header: RatchetEngine.FrameHeader,
        nonce: ByteArray?,
        ct: ByteArray,
        aad: ByteArray,
        now: Long,
        frameSentAt: Long?,
        frameId: String?,
        signed: Boolean,
        kept: Boolean,
    ): SetOpener.Frame =
        SetOpener.Frame(
            selfNodeId = selfNodeId,
            peerId = peerId,
            peerIkPub = peerIkPub,
            header = header,
            nonce = nonce,
            ct = ct,
            aad = aad,
            now = now,
            sentAt = frameSentAt,
            frameId = frameId,
            signed = signed,
            peerLocked = pqFor(peerId, kept).locked,
            ctx = sendContext(peerId),
            spkPrivFor = spkPrivFor,
            kemSecret = kemSecretFor(header),
        )

    /**
     * Whether a frame that just failed to open would open were the replacement floor open — so its only refusal was the
     * floor ([RatchetEngine.OpenContext.allowReplacement] false), and it opens once the floor ends or its init is adopted
     * (the relay-reroot contract, rule 4: a spool-only copy refused that way keeps its re-pull). A peek with the floor taken
     * as open: nothing persisted, no stamp moved, and the floor itself never lifted for an open that commits. Only for an
     * unflagged init's frame, and only while the incidental floor runs: a flagged one the floor alone refuses is judged by
     * `RESET_FLOORED`'s own rule (ADR 2026-11.sfms), which also keeps out an init deriving a root we hold. A true that turns
     * out stale costs the caller one re-pull of the frame, never an open.
     */
    @Suppress("LongParameterList") // peekOpen's frame inputs
    suspend fun opensPastReplacementFloor(
        selfNodeId: String,
        peerId: String,
        peerIkPub: ByteArray,
        wireHeader: RatchetHeader,
        nonce: ByteArray?,
        ct: ByteArray,
        aad: ByteArray,
        now: Long,
        frameSentAt: Long? = null,
    ): Boolean {
        if (wireHeader.init == null || wireHeader.flags and RatchetHeader.FLAG_RESET != 0) return false
        if (synchronized(lastReplacementAt) { now - (lastReplacementAt[peerId] ?: 0L) >= REPLACEMENT_MIN_INTERVAL_MS }) return false
        val header = headerOf(wireHeader)
        val ctx = contextFor(selfNodeId, peerId, peerIkPub, header, now, frameSentAt, floorLifted = true)
        return openWith(ctx, header, nonce, ct, aad, now) is RatchetEngine.OpenOutcome.Opened
    }

    /**
     * When [peerId]'s incidental replacement floor ends ([REPLACEMENT_MIN_INTERVAL_MS] past the last replacement we adopted
     * from it), on the open path's wall clock: 0 when none was adopted in this process. In memory, as the floor is.
     */
    fun replacementFloorEndsAt(peerId: String): Long =
        synchronized(lastReplacementAt) { lastReplacementAt[peerId]?.let { it + REPLACEMENT_MIN_INTERVAL_MS } ?: 0L }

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
         * [RatchetEngine.OpenDelta.abandonedOwnInitAt]: a race this open resolved over our own pending reset; the caller
         * re-seals our unacked DMs, once the commit is done. Null otherwise.
         */
        val abandonedOwnInitAt: Long? = null,
        /**
         * With [abandonedOwnInitAt], the root tag of the session this open found — our own init, when the open abandoned it
         * (equal to [rootTag]'s active root when ours won and stands). The ✓✓ sealed under it are what the caller re-acks
         * (`InboundPipeline.reAckAbandonedEra`): selected by root, never by a stamp a seal read before its lock.
         */
        val abandonedOwnRootTag: Long? = null,
        /**
         * The peer init this open newly anchored ([RatchetEngine.SessionState.peerInitEphPub] moved to it): an establish, a
         * replacement, a race lost or won (a won race anchors the loser's init), a re-root, a reset. Null for every other
         * open, a reclaim included (rule C keeps the anchor it found). The caller replays, from its own custody, the peer's
         * rowless frames to us that carry this init (the relay-reroot contract, rule 4).
         */
        val anchoredInitEph: ByteArray? = null,
        /**
         * A set peer's open (contract §3, §4, §6): the session it opened under, and the core's effects of the committed
         * step, which the caller carries out after the transaction (the re-seal and seed flush, the replay, the owed
         * declaration's log). Null for a classical open.
         */
        val set: SetStep? = null,
    )

    /** The session a set open committed under and the core's effects of that step ([OpenedUnder.set]). */
    class SetStep(
        val sessionId: SessionId,
        val effects: List<SessionEffect>,
    )

    /**
     * Phase two: re-opens on fresh state under the session lock and, on success, persists the ratchet
     * delta and runs [onOpened] (the caller's row write) in the same enclosing Room transaction —
     * callers MUST wrap this call in `db.withWriteTransaction { }` when they persist anything alongside it.
     * [onOpened] is told which root the frame opened under ([OpenedUnder]), read from this very open.
     * Returns false when the frame no longer opens (a concurrent delivery already consumed it, or
     * state moved on) — benign; the caller's exists/isNew gates make the visible outcome idempotent.
     */
    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod") // the frame inputs; §7's ordered stamps, the set's hand-off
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
        // [peekOpen]'s `signed`.
        signed: Boolean = true,
        onOpened: suspend (OpenedUnder) -> Unit,
    ): Boolean {
        var before: ScopeView? = null
        var after: ScopeView? = null
        var answered: SessionId? = null
        val kept = keptIfPinned(peerId)
        val committed =
            locked {
                val header = headerOf(wireHeader)
                val path = setPathFor(peerId, header, now, signed)
                if (path != null) {
                    val frame = setFrame(selfNodeId, peerId, peerIkPub, header, nonce, ct, aad, now, frameSentAt, null, signed, kept)
                    return@locked commitSet(path, frame, onOpened, { answered = it }) { b, a ->
                        before = b
                        after = a
                    }
                }
                val ctx = contextFor(selfNodeId, peerId, peerIkPub, header, now, frameSentAt)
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
                        // F2 (revision 26): the ✓✓ that rode our own init the open abandoned.
                        abandonedOwnRootTag =
                            ctx.session
                                ?.takeIf { outcome.delta.abandonedOwnInitAt != null }
                                ?.let { RatchetCrypto.rootTag(it.root) },
                        anchoredInitEph = newlyAnchored(ctx.session, outcome.delta),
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
        // After the transaction committed, never inside it: a rolled-back open answered nothing.
        if (committed) answered?.let { onAnswered(peerId, it) }
        return committed
    }

    /**
     * The peer init [delta] anchors that [before] did not ([OpenedUnder.anchoredInitEph]); never a reclaim's, which keeps the
     * anchor it found (rule C).
     */
    private fun newlyAnchored(
        before: RatchetEngine.SessionState?,
        delta: RatchetEngine.OpenDelta,
    ): ByteArray? {
        val anchor = delta.session.peerInitEphPub ?: return null
        if (delta.reclaimed || before?.peerInitEphPub?.contentEquals(anchor) == true) return null
        return anchor.copyOf()
    }

    /**
     * [commitOpen] for a set peer, under the lock: §3's gate and §4's trial run again on the committed record, and only an
     * open commits anything. Then, in this one transaction and in this order: the core's step and every session's keys
     * ([SessionSetStore.storeSet], which also purges what a dropped session owned); at §10's entry the classical local
     * epochs copied into each migrated session, oldest mint first, and the `peerBaseEpoch` row's fingerprint; the receive
     * rows the open wrote; the caller's row write ([onOpened]); §2's supersession stamp. The classical row is never
     * written for a set peer (step 3 retired step 2's bridge: every seal reads the core). A
     * v4 init that does not open leaves the §7 row exactly as it was (revision 24): nothing above runs.
     *
     * The supersession stamp runs only here, after the authenticated open committed — never on a peek, never for a
     * duplicate (a duplicate opens nothing) — with the header's `pe` for the session the frame opened under, and only when
     * the frame's `ek` is that session's era ([SetAttempt.Opened.supersededBy]). True when it committed, after handing the
     * scope views before and after to [views].
     */
    private suspend fun commitSet(
        path: SetPath,
        frame: SetOpener.Frame,
        onOpened: suspend (OpenedUnder) -> Unit,
        // Option (d) (§3): the v4 init this commit answered, for the caller to record once the transaction committed.
        answered: (SessionId) -> Unit,
        views: (ScopeView?, ScopeView?) -> Unit,
    ): Boolean {
        val sets = checkNotNull(setStore)
        val peerId = frame.peerId
        val attempt =
            try {
                checkNotNull(setOpener).attempt(path.record, path.stamp, frame) as? SetAttempt.Opened
            } finally {
                frame.kemSecret?.fill(0)
            } ?: return false
        val before = if (path is Member) setScopeView(peerId, path.record, frame.ctx) else scopeView(store.session(peerId))
        val reseal = resealGenerationAfter(path.record.resealGeneration, attempt.step.effects)
        val record = SessionSetRecord(attempt.step.set, attempt.keys, path.record.enteredAt, reseal)
        sets.storeSet(peerId, record)
        noteResealRequest(peerId, path.record.resealGeneration, reseal, attempt.step.effects)
        if (path is Entering) enter(peerId, path.entry, record)
        val held = record.set.session(attempt.sessionId) != null
        // A session the step's own sweep dropped (a migrated root at its expiry) took its rows with it: nothing to add.
        if (held) sets.applySetOpen(peerId, attempt.outcome.delta, frame.header.se, frame.header.n)
        val send = SessionSet.viewSession(record.set, frame.ctx)
        val replays = attempt.step.effects.any { it is SessionEffect.Replay }
        onOpened(
            OpenedUnder(
                rootTag = RatchetCrypto.rootTag(attempt.outcome.delta.session.root),
                active = send == attempt.sessionId,
                // relay-reroot rule 4 by session (§11): an added session replays custody's row-less frames carrying its init.
                anchoredInitEph =
                    frame.header.init
                        ?.eph
                        ?.copyOf()
                        ?.takeIf { replays },
                set = SetStep(attempt.sessionId, attempt.step.effects),
            ),
        )
        if (attempt.addedPq) onPqRoot()
        answeredBy(frame, attempt, path)?.let(answered)
        val pe = attempt.supersededBy
        if (held && pe != null) sets.markSetLocalEpochsSuperseded(peerId, attempt.sessionId, pe, frame.now)
        countSet(peerId, attempt.step.effects)
        if (attempt.step.effects.any { it is SessionEffect.Added || it is SessionEffect.Dropped || it is SessionEffect.LossHeard }) {
            bumpRootGeneration(peerId)
        }
        synchronized(undecryptable) { undecryptable.remove(peerId) }
        views(before, setScopeView(peerId, record, frame.ctx))
        return true
    }

    /**
     * Option (d)'s record (§3, "the inits it answered", of either kind, as the model records them): the alias of the peer's
     * init [frame] answered in the set — one [attempt] added a session from, or the one that entered the peer ([path]).
     * Our own inits never; nor a frame of a session already held (it was answered before). Null otherwise.
     */
    private fun answeredBy(
        frame: SetOpener.Frame,
        attempt: SetAttempt.Opened,
        path: SetPath,
    ): SessionId? {
        val init = frame.header.init ?: return null
        val added = attempt.step.effects.any { it is SessionEffect.Added && it.id == attempt.sessionId }
        return if (added || path is Entering) aliasOf(init.eph) else null
    }

    /**
     * §10's entry, in the transaction of the frame that made §1 hold, after [record] (the migrated record with that frame's
     * step applied) is stored: each migrated session still held gets its own copy of the classical local epochs, oldest
     * mint first ([SessionSetStore.insertSetLocalEpochs], revision 34), and the receive row at `peerBaseEpoch` under the
     * current root takes `peerBasePub` as its fingerprint (revision 24) — before the open's own rows are written, so a
     * frame that opened on that row writes it under the same key.
     */
    private suspend fun enter(
        peerId: String,
        entry: SessionSetEntry.Entry,
        record: SessionSetRecord,
    ) {
        val sets = checkNotNull(setStore)
        // An entry moves what the scope plane exports for the peer, from its §7 row to the set's view, and the entry's own
        // step may drop a session: reported after the commit, whichever path entered (a seal, an open, an answered init).
        queueViewMove(peerId, scopeView(store.session(peerId)), setScopeView(peerId, record, sendContext(peerId)))
        val epochs = sets.classicalLocalEpochs(peerId)
        entry.migratedIds.filter { record.set.session(it) != null }.forEach { sets.insertSetLocalEpochs(peerId, it, epochs) }
        entry.stamp
            ?.takeIf { st -> record.set.sessions.any { it.rootTag == st.rootTag } }
            ?.let { sets.stampRecvFingerprint(peerId, it.rootTag, it.epoch, it.fingerprint) }
        // The peer's `PeerSessions` carries `stateLost` from here on: the restore mark has done its job.
        sets.clearRestored(peerId)
        // The migrated session took the row's send chain (§10, [SessionSetEntry]); the row keeps none, so the one chain can
        // never advance in two places and reuse an index the peer has consumed (crypto review, step 2). The row stays only
        // as §10's record and its stamps: nothing seals on it again.
        store.session(peerId)?.takeIf { it.sendChainKey != null }?.let { store.upsertSession(it.copy(sendChainKey = null, sendCount = 0)) }
        log("entered the session set with $peerId: ${record.set.sessions.size} session(s) migrated (contract §10)")
    }

    /**
     * A set peer's frame that opened under nothing, fed to the core under the lock (contract §4 and §6): the trial runs
     * again on the committed record and its failure event — the heuristic's undecryptable frame, or the lock's refusal —
     * is stepped and persisted. Returns the effects for the caller to carry out after the transaction, or null when nothing
     * was stepped: the peer is not in the set (a v4 init that failed to open never enters it, §10 revision 24, and its
     * failure is FSR §7's), the frame opens now (state moved; the caller's next copy delivers it), or it feeds nothing
     * (unsigned, a bad header). One exception for a peer outside the set (revision 48): a v4 init answered before a wipe
     * whose frame passes its AEAD on a scratch state enters it ([enterOnAnsweredInit]), and the effects are returned.
     * [frameId] is the frame's id, keyed for the core by [frameKey].
     */
    @Suppress("LongParameterList", "CyclomaticComplexMethod") // the open's own inputs, re-run under the lock; one arm per entry path
    suspend fun commitSetFailure(
        selfNodeId: String,
        peerId: String,
        peerIkPub: ByteArray,
        wireHeader: RatchetHeader,
        nonce: ByteArray?,
        ct: ByteArray,
        aad: ByteArray,
        now: Long,
        frameSentAt: Long?,
        frameId: String,
        signed: Boolean,
        // Revision 48's entry alone ([commitAnsweredEntry]): a member's failure is left to the caller's member path.
        entryOnly: Boolean = false,
    ): List<SessionEffect>? {
        val opener = setOpener ?: return null
        val kept = keptIfPinned(peerId)
        return locked {
            val header = headerOf(wireHeader)
            val path = setPathFor(peerId, header, now, signed) ?: return@locked null
            if (path is Member && entryOnly) return@locked null
            // A peer outside the set enters on a failed frame through an answered init (revision 48), or by durable evidence
            // (revision 57, never for [entryOnly]'s caller): return before any key work (a KEM decapsulation, a key
            // agreement) unless one of them can apply.
            val byEvidence = path is Entering && path.byEvidence && !entryOnly
            if (path is Entering && !byEvidence && !answeredAtEntry(path, header)) return@locked null
            val frame = setFrame(selfNodeId, peerId, peerIkPub, header, nonce, ct, aad, now, frameSentAt, frameId, signed, kept)
            val failed =
                try {
                    opener.attempt(path.record, path.stamp, frame, entering = path is Entering) as? SetAttempt.Failed
                } finally {
                    frame.kemSecret?.fill(0)
                } ?: return@locked null
            when {
                path is Member -> {
                    stepSet(peerId, path.record, failed.failure ?: return@locked null, frame.ctx)
                }

                path is Entering && failed.answeredEntry -> {
                    enterOnAnsweredInit(peerId, path, failed, frame.ctx)
                }

                // Revision 57 (ruling 3): only a duplicate blocks entry by evidence, since the frame must be judged for the
                // first time; a bad header steps nothing and still enters.
                byEvidence && failed.outcome != RatchetEngine.OpenOutcome.Failed.DUPLICATE -> {
                    log("entered the session set with $peerId at a signed frame that opened under nothing (contract §1, revision 57)")
                    enterOnFailure(peerId, path, failed.failure, frame.ctx)
                }

                // Any other failed v4 init leaves the §7 row as it was and enters nothing (§10, revision 24).
                else -> {
                    null
                }
            }
        }
    }

    /**
     * Revision 48's entry for a peer outside the set ([commitSetFailure] with `entryOnly`): the effects when the frame's
     * answered init entered its peer, else null — also when the peer is in the set by the time the lock is held, so the
     * caller runs its member path then, never a false entry.
     */
    @Suppress("LongParameterList") // the open's own inputs
    suspend fun commitAnsweredEntry(
        selfNodeId: String,
        peerId: String,
        peerIkPub: ByteArray,
        wireHeader: RatchetHeader,
        nonce: ByteArray?,
        ct: ByteArray,
        aad: ByteArray,
        now: Long,
        frameSentAt: Long?,
        frameId: String,
    ): List<SessionEffect>? =
        commitSetFailure(selfNodeId, peerId, peerIkPub, wireHeader, nonce, ct, aad, now, frameSentAt, frameId, true, entryOnly = true)

    /** Whether [path]'s migrated set drops [header]'s init as answered before a wipe (revision 48's only entry on a failure). */
    private fun answeredAtEntry(
        path: Entering,
        header: RatchetEngine.FrameHeader,
    ): Boolean {
        // Revision 48, read literally: an answered init counts as opened for entry whether or not a state loss is marked;
        // the entry carries `stateLost` only when one is. Keyed on the dropped `ANSWERED` alias, before any key work.
        val alias = aliasOf(header.init?.eph) ?: return false
        return path.record.set.dropped
            .any { it.names(alias) && it.reason == DropReason.ANSWERED }
    }

    /**
     * Revision 48, under the caller's lock: an answered init that passed its AEAD on a scratch state enters its peer, as if
     * it had opened. The migrated record (with (d)'s dropped ids and the marked state loss) commits with the core's step
     * of this frame's failure; (d) adds nothing and the frame isn't delivered. Returns the step's effects.
     */
    private suspend fun enterOnAnsweredInit(
        peerId: String,
        path: Entering,
        failed: SetAttempt.Failed,
        ctx: SendContext,
    ): List<SessionEffect> =
        enterOnFailure(peerId, path, failed.failure, ctx).also {
            log("entered the session set with $peerId on an init answered before a wipe (revision 48)")
        }

    /**
     * §10's entry committed with a frame that opened under nothing, under the caller's lock: revision 48's answered init,
     * or revision 57's entry by durable evidence. The migrated record is stored with the core's step of the frame's
     * [failure] (a lock refusal, or the heuristic's undecryptable frame), entered and its root generation bumped. A lock's
     * declaration the step owes is recorded with its 6 h floor stamp and draws no group-only token here: the mint draws it
     * (the session-set contract's revisions 189 and 190). Returns the step's effects.
     */
    private suspend fun enterOnFailure(
        peerId: String,
        path: Entering,
        failure: SessionEvent?,
        ctx: SendContext,
    ): List<SessionEffect> = enterWith(peerId, path, failure?.let { SessionSet.step(path.record.set, it, ctx) })

    /** [enterOnFailure]'s commit of [path]'s record with [step] applied (none: the record as migrated), under the caller's lock. */
    private suspend fun enterWith(
        peerId: String,
        path: Entering,
        step: SessionStep?,
    ): List<SessionEffect> {
        val sets = checkNotNull(setStore)
        val start = path.record
        val effects = step?.effects.orEmpty()
        val set = step?.set ?: start.set
        val reseal = resealGenerationAfter(start.resealGeneration, effects)
        val record = SessionSetRecord(set, start.keys.filterKeys { set.session(it) != null }, start.enteredAt, reseal)
        sets.storeSet(peerId, record)
        noteResealRequest(peerId, start.resealGeneration, reseal, effects)
        enter(peerId, path.entry, record)
        countSet(peerId, effects)
        bumpRootGeneration(peerId)
        return effects
    }

    /**
     * A signed v1 DM to us from [peerId], dated at or after the pin (the caller's bound, §4, revision 60), in one unit under
     * the lock (§1, revision 57): a member steps the lock's refusal when [refused], keyed by its frame id (revision 26); a
     * peer §1 admits with no set rows enters first ([entryFor], with its marks), with the refusal stepped when [refused]
     * ([enterOnFailure]). A pinned stranger's v1 DM opens
     * and is delivered (pqxdh revision 10), so it enters with nothing stepped ([refused] false). The effects for the
     * caller, or null when nothing happened: no set store, or a peer neither in the set nor admitted.
     */
    suspend fun enterOnV1Dm(
        peerId: String,
        frameId: String,
        now: Long,
        refused: Boolean,
    ): List<SessionEffect>? =
        locked {
            val sets = setStore ?: return@locked null
            val refusal = SessionEvent.DowngradeRefused(frameKey(frameId), now).takeIf { refused }
            sets.loadSet(peerId)?.let { record ->
                return@locked refusal?.let { stepSet(peerId, record, it, sendContext(peerId)) }.orEmpty()
            }
            val classical = store.session(peerId)
            if (!admitted(peerId, classical)) return@locked null
            val path = Entering(entryFor(peerId, classical, now), byEvidence = true)
            enterOnFailure(peerId, path, refusal, sendContext(peerId)).also {
                log("entered the session set with $peerId at its signed v1 DM (contract §1, revision 57)")
            }
        }

    /**
     * The time-driven rules for every set peer (contract §8's D4, revision 31): a [SessionEvent.Tick] from the 60 s loop,
     * or [SessionEvent.Restarted] at start ([restarted]), so a deferred burst re-seal, the age and expiry drops and the
     * 48 h retry fire without waiting for the peer's next frame. Each peer is stepped in its own critical section and
     * persisted when it moved. A re-seal persisted as owed ([SessionSetRecord.resealGeneration]), not running now and past
     * its back-off ([resealRetries]) joins the effects, which is how one a kill interrupted, or a failed run, runs again.
     * Returns each peer's effects for the caller to carry out.
     */
    suspend fun stepSetTimers(
        now: Long,
        restarted: Boolean,
    ): Map<String, List<SessionEffect>> {
        val sets = setStore ?: return emptyMap()
        val peers = locked { sets.setPeerIds() }
        val out = LinkedHashMap<String, List<SessionEffect>>()
        for (peerId in peers) {
            // A tick that drops a session (age, expiry) moves the exported scopes: [stepSet] queues the move and [locked]
            // reports it after the commit, as the frame path does, so `ScopeSync` needn't wait for its 60 s reconcile.
            val effects =
                locked {
                    val record = sets.loadSet(peerId) ?: return@locked emptyList()
                    val ctx = sendContext(peerId)
                    val event = if (restarted) SessionEvent.Restarted(now) else SessionEvent.Tick(now)
                    val stepped = stepSet(peerId, record, event, ctx)
                    val owed = record.resealOwed && stepped.none { it.isResealRun }
                    val due =
                        synchronized(resealsInFlight) { peerId !in resealsInFlight } &&
                            !backedOff(peerId, record.resealGeneration, now)
                    if (owed && due) stepped + SessionEffect.Reseal else stepped
                }
            if (effects.isNotEmpty()) out[peerId] = effects
        }
        return out
    }

    /**
     * A re-seal run [beginResealRun] started: its owed [generation] for [endReseal]. [armedOnly]: only an armed run made its
     * request ([armedRequests], revision 167), so it flushes the seeds only with a DM to seal. It carries no snapshot of the
     * pending refund: the run reads the cause at its judge ([pendingRefundOf]), as the 60 s pass does (revision 207's take).
     */
    class ResealRun(
        val generation: Long,
        val armedOnly: Boolean = false,
    )

    /**
     * The caller is about to run the re-seal a set step asked for: [peerId] enters [resealsInFlight], and the run's owed
     * generation is returned for [endReseal]. Null when another run holds the peer (that run, or the timer after it, covers
     * this ask), or when nothing is owed any more (a run since cleared it).
     *
     * The pending refund (the session-set contract §11, revision 127) is neither read nor cleared here: the run reads it at
     * its judge ([pendingRefundOf]) and settles it once final ([settleResealRefund]), so a kill before the settle leaves it
     * pending for the next judge. If the transaction throws, the peer leaves [resealsInFlight] again, so the timer isn't
     * held off until a restart.
     *
     * [respectBackOffAt]: also null while a failed run's back-off ([resealRetries]) holds the owed generation at that time,
     * read under the same monitor that marks the run, so a run the 60 s pass failed just before can't be re-run inside its
     * back-off. An accept's or [BlockListWatch]'s owed re-seal asks it (the session-set contract §8, revisions 143 and
     * 173); a run
     * the core fires fresh doesn't.
     */
    suspend fun beginResealRun(
        peerId: String,
        respectBackOffAt: Long? = null,
    ): ResealRun? {
        var added = false
        var finished = false
        try {
            val run =
                locked {
                    val record = setStore?.loadSet(peerId) ?: return@locked null
                    val generation = record.resealGeneration
                    if (generation == 0L) return@locked null
                    var armedOnly = false
                    added =
                        synchronized(resealsInFlight) {
                            armedOnly = armedRequests[peerId] == generation
                            val held = respectBackOffAt != null && backedOff(peerId, generation, respectBackOffAt)
                            !held && resealsInFlight.add(peerId)
                        }
                    if (!added) return@locked null
                    ResealRun(generation, armedOnly)
                }
            finished = true
            return run
        } finally {
            if (added && !finished) synchronized(resealsInFlight) { resealsInFlight -= peerId }
        }
    }

    /**
     * Each set peer's pending refund cause ([PeerSessions.pendingRefund]), for the floor's-end pass (revision 207). A peer
     * whose record can't be read is left out, never armed; a stored cause always decodes (a missing tag is a cause that
     * names no session, a missing stamp reads as the row's last write and lapses by it).
     */
    suspend fun pendingRefunds(): Map<String, ResealRefund> {
        val sets = setStore ?: return emptyMap()
        val peers = locked { sets.setPeerIds() }
        return peers
            .mapNotNull { peer ->
                runCatchingUnlessCancelled { locked { sets.loadSet(peer)?.set?.pendingRefund } }.getOrNull()?.let { peer to it }
            }.toMap()
    }

    /** Whether a re-seal run toward [peerId] is in flight ([beginResealRun] to [endReseal]); for the lab scenarios. */
    @VisibleForTesting
    fun resealInFlight(peerId: String): Boolean = synchronized(resealsInFlight) { peerId in resealsInFlight }

    /** [peerId]'s pending refund cause ([PeerSessions.pendingRefund]), or null; read only. */
    suspend fun pendingRefundOf(peerId: String): ResealRefund? = locked { setStore?.loadSet(peerId)?.set?.pendingRefund }

    /**
     * The caller acted on [refund], a cause it read: [PeerSessions.pendingRefund] is cleared, under the
     * lock, only if it still equals [refund], so a newer refund recorded meanwhile survives for the next run. The value
     * carries its record time ([ResealRefund.recordedAt]), so a second declaration confirmed during the run (which names no
     * session either) is a different value and survives; only two refunds recorded in the same millisecond with the same tag
     * can't be told apart.
     */
    suspend fun settleResealRefund(
        peerId: String,
        refund: ResealRefund,
    ) {
        locked {
            val sets = setStore ?: return@locked
            val record = sets.loadSet(peerId) ?: return@locked
            if (record.set.pendingRefund != refund) return@locked
            val cleared = record.set.copy(pendingRefund = null)
            sets.storeSet(peerId, SessionSetRecord(cleared, record.keys, record.enteredAt, record.resealGeneration))
        }
    }

    /**
     * The run [beginResealRun] started ended at [now], [ok] when the DM re-seal finished. A finished run clears the owed mark
     * only if it is still [generation] (a step that asked again meanwhile keeps its own ask owed) and forgets the back-off; a
     * failed one keeps the mark and backs off ([resealRetries]) at [generation], doubling a back-off it already had there. If
     * a step bumped the generation while it ran, that back-off is stale and harmless: [backedOff] honours one only at the
     * generation now owed, so the fresh debt owes none (revision 143). Either way the peer leaves [resealsInFlight]; the
     * caller calls this from a `finally`.
     *
     * Returns true when the run finished and a step asked again while it ran: the owed generation moved past [generation].
     * That step's own run found the peer in flight and went nowhere ([beginResealRun]), so the caller runs it once more now,
     * rather than leave it to the next timer pass up to a minute later (§8, revision 171): a loss heard while the run sealed
     * (an armed run stamps no minute since revision 167, so that loss goes at once), or the run a seal inside it fired. A
     * failed run returns false: the fresh request owes no back-off, and the next pass runs it.
     *
     * A finished run leaves [resealsInFlight] inside the same critical section as that read (crypto review on revision
     * 171), never after it: a step that bumps the generation before the read is seen by it, and one after it finds the peer
     * free and its own run goes on its collector. Left until the `finally`, a bump landing after the commit but before the
     * peer left would find it held while the read had already answered false, and wait up to a minute for the pass. No
     * [beginResealRun] gets in before the commit: it opens a write transaction first, and Room's one write connection
     * serialises it behind this one. The `finally` still releases the peer on a throw or a failed run, once.
     */
    suspend fun endReseal(
        peerId: String,
        generation: Long,
        ok: Boolean,
        now: Long,
    ): Boolean {
        var askedAgain = false
        // Whether the finished run already left [resealsInFlight] under the lock: then the `finally` must not touch the peer,
        // whose next run may have begun since.
        var released = false
        try {
            if (ok) {
                locked {
                    val sets = setStore ?: return@locked
                    sets.clearResealGeneration(peerId, generation)
                    askedAgain = (sets.loadSet(peerId)?.resealGeneration ?: 0L) > generation
                    synchronized(resealsInFlight) { settleFinishedRun(peerId, generation) }
                    released = true
                }
            }
        } finally {
            if (!released) {
                synchronized(resealsInFlight) {
                    if (ok) settleFinishedRun(peerId, generation) else backOffFailedRun(peerId, generation, now)
                }
            }
        }
        return askedAgain
    }

    /** [peerId]'s finished run at [generation] leaves [resealsInFlight] and forgets its back-off. Guarded by [resealsInFlight]. */
    private fun settleFinishedRun(
        peerId: String,
        generation: Long,
    ) {
        resealsInFlight -= peerId
        resealRetries -= peerId
        // The request this run settled takes its mark with it; a newer one keeps its own.
        if (armedRequests[peerId] == generation) armedRequests -= peerId
    }

    /**
     * [peerId]'s failed run at [generation] leaves [resealsInFlight] and backs off ([resealRetries]), doubling a back-off it
     * already had at that generation. Guarded by [resealsInFlight].
     */
    private fun backOffFailedRun(
        peerId: String,
        generation: Long,
        now: Long,
    ) {
        resealsInFlight -= peerId
        val fails = (resealRetries[peerId]?.takeIf { it.generation == generation }?.fails ?: 0) + 1
        val wait = minOf(RESEAL_RETRY_MS shl minOf(fails - 1, RESEAL_RETRY_SHIFT_MAX), RESEAL_RETRY_MAX_MS)
        resealRetries[peerId] = ResealRetry(generation, now + wait, fails)
    }

    /**
     * Steps [event] on [record] and persists what moved, under the caller's lock, counting the step on §12's counters. A
     * lock's declaration the step owes is recorded with its 6 h floor stamp whatever pqxdh revision 16's group-only budget
     * holds: the token is drawn when the declaration is minted (the session-set contract's revisions 189 and 190,
     * [sealSetUnderLock]), so a refusal from a peer this phone can't mint toward yet spends nothing.
     */
    private suspend fun stepSet(
        peerId: String,
        record: SessionSetRecord,
        event: SessionEvent,
        ctx: SendContext,
    ): List<SessionEffect> {
        val step = SessionSet.step(record.set, event, ctx)
        val reseal = resealGenerationAfter(record.resealGeneration, step.effects)
        val next = SessionSetRecord(step.set, record.keys.filterKeys { step.set.session(it) != null }, record.enteredAt, reseal)
        if (next != record) {
            checkNotNull(setStore).storeSet(peerId, next)
            noteResealRequest(peerId, record.resealGeneration, reseal, step.effects)
            queueViewMove(peerId, setScopeView(peerId, record, ctx), setScopeView(peerId, next, ctx))
        }
        countSet(peerId, step.effects)
        return step.effects
    }

    /**
     * The view of a set peer that every reader of the session row reads (contract §10, revisions 35 and 36): [setView] of
     * its record under the lock, never the §7 row, which is frozen at entry. Under the caller's lock.
     */
    private suspend fun setViewUnderLock(
        peerId: String,
        record: SessionSetRecord,
    ): RatchetEngine.SessionState? = setView(peerId, record, sendContext(peerId), store.session(peerId))

    /**
     * A set peer read as one session row (contract §10, revisions 35 and 36), for the readers that ask "the session with
     * the peer" — the quiet gates, `confirmed`, the seed floor's root, the RATCHET dump: the send session's key state
     * (§5's first candidate, [SessionSet.viewSession]), else, while none is a candidate (a state loss owed, our pending
     * session's prekey superseded), the most recently active session held. Null with no session held.
     *
     * Its send count is the row's, never a session's (ADR 2026-11.sc3w, [neverSealed]: per row, never per root): `sendEpoch`
     * is the most any held session or the frozen §7 row [classical] ever reached, so a session the peer adds after we
     * sealed under another never reads as one we never sealed on. `lastUnreadableResetAt` is the core's 6 h floor stamp
     * ([PeerSessions.lossDeclaredAt]); `lastResetSentAt` is set only on our own flagged session, its init's stamp, as a
     * §7 re-root stamps both alike. Nothing seals on it: a seal reads the core ([SetSealer]).
     */
    private fun setView(
        peerId: String,
        record: SessionSetRecord,
        ctx: SendContext,
        classical: RatchetEngine.SessionState?,
    ): RatchetEngine.SessionState? {
        val set = record.set
        val id = SessionSet.viewSession(set, ctx) ?: set.sessions.maxByOrNull { it.lastActivityAt }?.id ?: return null
        val session = set.session(id) ?: return null
        val keys = record.keys[id] ?: return null
        val sealedUpTo = maxOf(record.keys.values.maxOfOrNull { it.sendEpoch } ?: 0, classical?.sendEpoch ?: 0)
        val declaredAt = set.lossDeclaredAt ?: 0L
        return stateOf(peerId, session, keys).copy(
            sendEpoch = maxOf(keys.sendEpoch, sealedUpTo),
            // Our own flagged session reads as our reset, sealed at its init: as FSR §7's row stamps a re-root.
            lastResetSentAt = if (session.ours && session.flagged) session.initAt ?: declaredAt else 0L,
            lastUnreadableResetAt = declaredAt,
        )
    }

    /**
     * A set peer's export (the session-set contract §11, revisions 100, 104, 108 and 114): one [SessionScope] per held
     * session that has keys, in add order, each marked with its place in the relay unit ([relayUnit] over [ctx]) or null
     * outside it. Every held session is its own scope, in any state, so nothing drains through a second slot:
     * `prevPairwiseRoot` is null and `prevRootExpiresAt` 0.
     *
     * The per-peer fields stay for the readers that ask about the peer, not a session (the profile fan-out, the scope
     * config's issuer, the scope config's DM peers):
     * - [ExportedRoots.pairwiseRoot] is the unit anchor's root (revision 108 #7; the set has no primary), else the first
     *   keyed session's;
     * - [ExportedRoots.restoreAnchorRoot] is the dgj2 restore anchor's (revision 158): the first live session in §5's order
     *   ([SendRules.firstLive]), null while our standing holds (a declaration, or a state loss owed), else
     *   [ExportedRoots.pairwiseRoot];
     * - [ExportedRoots.confirmed] says a confirmed session is held: false while we hold only our own pending start, so
     *   those readers, which want "a seal to this peer carries no init", leave it out;
     * - [ExportedRoots.pendingResetInit] is null: a set scope has no reset init (revision 108), and the declared session
     *   is a scope of its own, so its init needs no retiring scope to ride.
     *
     * Null with no session keyed. Whether the peer may export at all is [exportsSet]'s, read outside the lock.
     */
    private fun setExport(
        peerId: String,
        record: SessionSetRecord,
        ctx: SendContext,
    ): ExportedRoots? {
        val set = record.set
        val keyed = set.sessions.mapNotNull { session -> record.keys[session.id]?.let { session to it } }
        if (keyed.isEmpty()) return null
        val unit = relayUnit.unit(set, ctx)
        val sessions =
            keyed.map { (session, keys) ->
                SessionScope(
                    exportRoot = RatchetCrypto.exportRoot(keys.root),
                    rootTag = RatchetCrypto.rootTag(keys.root),
                    unitIndex = unit.indexOf(session.id).takeIf { it >= 0 },
                )
            }
        val anchor = unit.firstNotNullOfOrNull { record.keys[it] } ?: keyed.first().second
        // Revision 158: the session a frame with no init goes under. The peer ages a session only after such a frame of
        // ours opens under another, so a backup's row names one the peer still holds; the unit anchor can be a superseded
        // session a late frame moved it back to (§13). Null while our standing holds, a state loss owed with nothing
        // declared yet included: the stored row stays, so a restore's armed row isn't disarmed by the peer's session
        // confirmed at adoption before our declaration is answered (§11's arm).
        val restoreAnchor =
            if (set.standing || standingDeclaration(record) != null) {
                null
            } else {
                SendRules.firstLive(set)?.let { record.keys[it.id] } ?: anchor
            }
        return ExportedRoots(
            peerId = peerId,
            pairwiseRoot = RatchetCrypto.exportRoot(anchor.root),
            prevPairwiseRoot = null,
            prevRootExpiresAt = 0L,
            pendingResetInit = null,
            sessions = sessions,
            confirmed = keyed.any { (_, keys) -> keys.confirmed },
            restoreAnchorRoot = restoreAnchor?.let { RatchetCrypto.exportRoot(it.root) },
            seedAnchorRoot = seedAnchor(record)?.let { RatchetCrypto.exportRoot(it.root) },
        )
    }

    /** [ExportedRoots.seedAnchorRoot]'s session keys (revision 162), or null with none of the three keyed. */
    private fun seedAnchor(record: SessionSetRecord): SessionKeys? {
        val set = record.set
        val session =
            set.sessions.filter { it.state == SessionState.LIVE }.minWithOrNull(SendRules.candidateOrder)
                ?: set.declared?.let { set.session(it) }
                ?: set.sessions.filter { it.ours && it.state == SessionState.PENDING }.minWithOrNull(SendRules.candidateOrder)
        return session?.let { record.keys[it.id] }
    }

    /**
     * [scopeView] for a set peer, from [setExport]: what [rootChanges] compares across a set commit, so an add, a drop, a
     * confirm and a unit move each report the peer. Under the lock. A unit move with no set commit (the peer's prekey
     * rotated, so our pending session stopped being a §5 candidate) shows only at the scope plane's next poll, 60 s at most.
     */
    private fun setScopeView(
        peerId: String,
        record: SessionSetRecord,
        ctx: SendContext,
    ): ScopeView? {
        val roots = setExport(peerId, record, ctx) ?: return null
        return ScopeView(
            roots.pairwiseRoot,
            roots.prevPairwiseRoot,
            roots.prevRootExpiresAt,
            roots.pendingResetInit,
            quiet = false,
            sessions = roots.sessions,
            confirmed = roots.confirmed,
            restoreAnchor = roots.restoreAnchorRoot,
            anchorFallback = !record.set.standing && standingDeclaration(record) == null && SendRules.firstLive(record.set) == null,
        )
    }

    /**
     * The [RatchetCrypto.rootTag] of every session held with [peerId], or null while the peer isn't in the set (its §7 row
     * has one root, [rootTagFor]'s): what a re-seal held for the spool plane is kept against (relay-reroot rule 3 by
     * session, §11). Under the lock.
     */
    suspend fun heldRootTags(peerId: String): Set<Long>? =
        locked {
            val record = setStore?.loadSet(peerId) ?: return@locked null
            record.set.sessions.mapNotNullTo(LinkedHashSet()) { session ->
                record.keys[session.id]?.let { RatchetCrypto.rootTag(it.root) } ?: session.rootTag
            }
        }

    /**
     * The [RatchetCrypto.rootTag] of every session held with [peerId] that this side can still send on: a live one, or our
     * own pending one. Null while the peer isn't in the set ([rootTagFor] is the §7 row's). Narrower than [heldRootTags],
     * which lists receive-only sessions too: what a re-seal held for the link is kept against (#434, ADR 2026-10.dmgw's
     * 2026-12-29 amendment). A copy sealed under a session that went receive-only after we heard the peer's loss can't
     * open at the peer, and each such copy it meets counts toward another declared loss there (`LossRules`' undecryptable
     * count). Under the lock.
     */
    suspend fun sendableRootTags(peerId: String): Set<Long>? =
        locked {
            val record = setStore?.loadSet(peerId) ?: return@locked null
            record.set.sessions
                .filter { it.state == SessionState.LIVE || (it.ours && it.state == SessionState.PENDING) }
                .mapNotNullTo(LinkedHashSet()) { session ->
                    record.keys[session.id]?.let { RatchetCrypto.rootTag(it.root) }
                        ?: session.rootTag
                }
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
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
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
         * The stamp this seal went out on: its AAD's `sentAt` and the frame's (the session-set contract §8, revision 147).
         * Toward a set peer a draw from the peer's stamp source, taken under the lock; toward anyone else the caller's `now`.
         */
        val sentAt: Long,
    )

    /**
     * A seal's AAD, built from the stamp the seal goes out on (the session-set contract §8, revision 147). Toward a set peer
     * that stamp is drawn under the lock, after the seal decided to seal, so the caller can't build the AAD ahead of it.
     * Toward any other peer it is [classical], the stamp the caller chose, as before the set (FSR §7 is frozen). [frameId] is
     * the id the caller floods the frame under: a seal that mints our declaration toward a set peer records it, as the one
     * frame a restore's anchor takes for that declaration (the session-set contract §11, revisions 153 and 154).
     */
    class SealAad(
        val classical: Long,
        val frameId: String? = null,
        private val build: (sentAt: Long) -> ByteArray,
    ) {
        fun at(sentAt: Long): ByteArray = build(sentAt)
    }

    /**
     * What a re-send toward a set peer needs for a declaration of its own (the session-set contract §6, revision 168): the
     * AAD of a fresh frame id, the id with it ([SealAad.frameId], which a restore's anchor takes for the declaration), and the
     * plaintext of a `CTL_SESSION_RESET`. Handed in by every re-send ([sealDmTagged]'s `declareFirst`, which marks the seal as
     * one): a re-seal, its second pass, a marked id at start. Used only when the re-send's start would be flagged; then the
     * declaration is minted in this frame, in the same critical section, and the re-send is sealed under it. [flood] gets the
     * sealed declaration after the lock, before the seal returns and whether or not the re-send behind it sealed: a
     * declaration that went into the record must reach the peer.
     */
    class DeclarationFrame(
        val aad: SealAad,
        val plaintext: ByteArray,
        val flood: suspend (envelope: EncEnvelope, sentAt: Long) -> Unit,
    )

    /** [sealDm], returning the root tag of the session the seal committed alongside the envelope ([TaggedSeal]). */
    @Suppress("LongParameterList") // as [sealDm]
    suspend fun sealDmTagged(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: SealAad,
        now: Long,
        scheme: Int = EncEnvelope.VERSION_RATCHET,
        confirmedOnly: Boolean = false,
        named: (() -> ByteArray)? = null,
        allowV4: Boolean = true,
        guard: (suspend () -> Boolean)? = null,
        // Toward a set peer, false for a frame that may go out unsigned and so can't carry an init (contract §5, revision
        // 49): it goes only under a live session, or isn't sent. A confirmed-only frame and a walkie chunk are such frames
        // anyway. FSR §7's peers don't read it.
        carriesInit: Boolean = true,
        // A re-send's frame for a declaration of its own (revision 168): non-null exactly for a re-send.
        declareFirst: DeclarationFrame? = null,
        // The DM the user is sending, toward a peer outside `blockedNodeIds` (the session-set contract §6, revision
        // 170): its own consent
        // at this seal, since the keep set counts a DM only once its row is stored, after the seal. Toward a set peer only;
        // every other frame reads the keep set as it stands.
        userConsents: Boolean = false,
    ): TaggedSeal? =
        sealTagged(
            peerId,
            peerIkPub,
            peerSpk,
            plaintext,
            aad,
            now,
            scheme,
            confirmedOnly,
            named,
            allowV4,
            guard,
            carriesInit,
            declareFirst,
            userConsents,
        ).tagged

    /** [sealDmTagged] with an AAD that doesn't depend on the stamp: the unit tests' fixed one. */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    @Suppress("LongParameterList") // as [sealDmTagged]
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
        guard: (suspend () -> Boolean)? = null,
        carriesInit: Boolean = true,
    ): TaggedSeal? =
        sealDmTagged(
            peerId,
            peerIkPub,
            peerSpk,
            plaintext,
            SealAad(now) {
                aad
            },
            now,
            scheme,
            confirmedOnly,
            named,
            allowV4,
            guard,
            carriesInit,
        )

    /** [sealDmTagged]'s answer, with whether a set peer's frame was not sent (revision 52) rather than not sealable. */
    private class TaggedOutcome(
        val tagged: TaggedSeal?,
        val notSent: Boolean,
    )

    /** [sealDmTagged]'s body, keeping [SetSealer.Outcome.NotSent] apart for [sealCtl]. */
    @Suppress("LongParameterList", "CyclomaticComplexMethod") // as [sealDmTagged]; the set's branch beside FSR §7's
    private suspend fun sealTagged(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: SealAad,
        now: Long,
        scheme: Int,
        confirmedOnly: Boolean,
        named: (() -> ByteArray)?,
        allowV4: Boolean,
        guard: (suspend () -> Boolean)?,
        carriesInit: Boolean,
        declareFirst: DeclarationFrame? = null,
        userConsents: Boolean = false,
    ): TaggedOutcome {
        require(!userConsents || declareFirst == null) { "the DM the user is sending is never a re-send" }
        var notSent = false
        val kept = keptIfPinned(peerId)
        val draws = drawsOnBudget(peerId)
        // A set peer's seal counts the user's own DM as consent too (revision 170); FSR §7's lock reads the keep set alone.
        val setKept = kept || userConsents
        var before: ScopeView? = null
        var after: ScopeView? = null
        var declared: TaggedSeal? = null
        val sealed =
            locked {
                if (guard != null && !guard()) return@locked null
                val existing = store.session(peerId)
                // A set peer's seal reads the core (contract §5): a confirmed-only frame and a walkie chunk carry no init.
                setForSeal(peerId, existing, now)?.let { record ->
                    val plain = Plain(scheme, plaintext, named)
                    val mayCarry = carriesInit && !confirmedOnly && allowV4
                    // The view before the first seal of the unit, after its last (a re-send may seal its declaration first).
                    var viewed = false
                    val send =
                        sealSetSend(peerId, record, peerIkPub, peerSpk, plain, aad, now, setKept, mayCarry, declareFirst, draws) { b, a ->
                            if (!viewed) before = b
                            viewed = true
                            after = a
                        }
                    declared = send.declared
                    val sealed = send.sealed ?: return@locked null
                    notSent = sealed.outcome is SetSealer.Outcome.NotSent
                    return@locked sealed.tagged?.let { Committed(it, session = null) }
                }
                if (confirmedOnly && existing?.confirmed != true) return@locked null
                before = scopeView(existing)
                val plain = Plain(scheme, plaintext, named)
                val committed = sealUnderLock(existing, peerId, peerIkPub, peerSpk, plain, aad, now, kept, allowV4)
                after = scopeView(committed?.session ?: existing)
                committed
            }
        // A responder's first ever seal ends [neverSealed]: the one way a seal moves the view; a set seal may move the root.
        if (sealed != null) reportSealChange(peerId, before, after) else reportRootChange(peerId, before, after)
        // After the lock, before the frame behind it can go: a re-send's own declaration floods first (revision 168), under
        // its fresh id, and floods even when that frame failed.
        declared?.let { declareFirst?.flood?.invoke(it.envelope, it.sentAt) }
        return TaggedOutcome(sealed?.tagged, notSent)
    }

    /** [sealSetSend]'s answer: the seal, null when a re-send waits on a declaration that couldn't be minted, and that declaration. */
    private class SetSend(
        val sealed: SetSealed?,
        val declared: TaggedSeal?,
    )

    /**
     * [sealTagged]'s seal toward a set peer, under its lock. Revision 168 (§6): a re-send ([declareFirst] non-null) whose start
     * the core would flag mints the declaration in [declareFirst]'s frame of its own first, then seals under it. A
     * declaration that can't be minted (not ready, outside the keep set) leaves the re-send unsealed: the core keeps the debt,
     * and the re-send's next pass tries again. [views] gets each seal's views in turn.
     */
    @Suppress("LongParameterList") // the seal's inputs and the re-send's declaration frame
    private suspend fun sealSetSend(
        peerId: String,
        record: SessionSetRecord,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plain: Plain,
        aad: SealAad,
        now: Long,
        kept: Boolean,
        carriesInit: Boolean,
        declareFirst: DeclarationFrame?,
        // [drawsOnBudget], read before the lock.
        draws: Draw,
        views: (ScopeView?, ScopeView?) -> Unit,
    ): SetSend {
        val sealed =
            sealSetUnderLock(
                peerId,
                record,
                peerIkPub,
                peerSpk,
                plain,
                aad,
                now,
                kept,
                carriesInit,
                resend = declareFirst != null,
                draws = draws,
                views = views,
            )
        val first = sealed.outcome as? SetSealer.Outcome.DeclareFirst
        if (first == null || declareFirst == null) return SetSend(sealed, declared = null)
        val declaration =
            sealSetUnderLock(
                peerId,
                first.record,
                peerIkPub,
                peerSpk,
                Plain(EncEnvelope.VERSION_RATCHET, declareFirst.plaintext, named = null),
                declareFirst.aad,
                now,
                kept,
                carriesInit = true,
                declaration = true,
                draws = draws,
                views = views,
            )
        val declared = declaration.tagged
        if (declared == null) {
            log("no declaration to $peerId ahead of a re-send: the re-send waits")
            return SetSend(sealed = null, declared = null)
        }
        val resent =
            sealSetUnderLock(
                peerId,
                declaration.outcome.record,
                peerIkPub,
                peerSpk,
                plain,
                aad,
                now,
                kept,
                carriesInit,
                resend = true,
                draws = draws,
                views = views,
            )
        return SetSend(resent, declared)
    }

    /** Our own classical **reset** (or its marker), still unanswered: a pending classical init stamped at or past its own. */
    private fun replacesOwnClassicalReset(old: RatchetEngine.SessionState): Boolean =
        old.weAreInitiator && !old.confirmed && old.initKct == null && old.lastResetSentAt > 0L &&
            old.lastResetSentAt >= old.establishedAt

    /** What [sealAnswer] made of one ctl: sealed, declined (nothing to answer under yet), or impossible as [sealDm]'s null. */
    sealed interface AnswerSeal {
        /** Sealed, with the [RatchetCrypto.rootTag] of the root the seal committed under — [TaggedSeal.rootTag]'s era. */
        class Sealed(
            val env: EncEnvelope,
            val rootTag: Long,
            /** The stamp it went out on ([TaggedSeal.sentAt]): the caller's envelope takes it as its `sentAt`. */
            val sentAt: Long,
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
         * Toward a set peer outside the keep set, a frame that can carry an init would have started a flagged session, and
         * consent withheld it (the session-set contract §6, revisions 169 and 173): nothing is persisted, and the caller
         * holds what it owes for the peer's entry into the keep set, sealed then with an init allowed. Never a cleartext or
         * v1 fallback: the peer reads sealed frames. Never for an answer, which never starts.
         */
        data object Withheld : AnswerSeal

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

        /**
         * A set peer's real-time frame that can't carry an init (the live-link tick, which may go unsigned) found no live
         * session: while our declaration stands, or while the peer holds only our own pending session (contract §5,
         * revisions 49, 51 and 52). Nothing is persisted, and the caller holds nothing for it: no hold, no fallback form,
         * nothing sealed later under the session that goes live. The DM it would have answered draws its ✓✓ again from its
         * sender's next copy (revision 65 §4). An answer is never this: it is held ([Declined], revision 65 §5).
         */
        data object NotSent : AnswerSeal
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
        aad: SealAad,
        now: Long,
        scheme: Int = EncEnvelope.VERSION_RATCHET,
        rideOwnFirstContact: Boolean = false,
        named: (() -> ByteArray)? = null,
        // [keptForSeal], read by a caller that seals inside a transaction of its own: the keep set reads DataStore and Room,
        // so it is read before that transaction opens, never inside it. Null reads it here.
        keptRead: Boolean? = null,
    ): AnswerSeal {
        val kept = keptRead ?: keptIfPinned(peerId)
        var before: ScopeView? = null
        var after: ScopeView? = null
        val answer =
            locked {
                val existing = store.session(peerId)
                // A set peer's answer goes under a session the peer holds, the first live one (§5, revision 49): it carries
                // no init. With none live it is held, not dropped (revision 65 §5): [AnswerSeal.Declined], which the caller
                // holds and seals once a session is a candidate, as before the set.
                setForSeal(peerId, existing, now)?.let { record ->
                    val plain = Plain(scheme, plaintext, named)
                    val sealed =
                        sealSetUnderLock(peerId, record, peerIkPub, peerSpk, plain, aad, now, kept, carriesInit = false) { b, a ->
                            before = b
                            after = a
                        }
                    return@locked sealed.answer().let { if (it == AnswerSeal.NotSent) AnswerSeal.Declined else it }
                }
                if (existing == null || declinesOwnInit(existing, rideOwnFirstContact)) return@locked AnswerSeal.Declined
                val sealed =
                    sealUnderLock(existing, peerId, peerIkPub, peerSpk, Plain(scheme, plaintext, named), aad, now, kept)
                        ?: return@locked AnswerSeal.CannotSeal
                before = scopeView(existing)
                after = scopeView(sealed.session)
                AnswerSeal.Sealed(sealed.tagged.envelope, sealed.tagged.rootTag, sealed.tagged.sentAt)
            }
        // A receipt is usually a responder's first seal (ADR 2026-11.sc3w): it ends [neverSealed] and moves the view.
        if (answer is AnswerSeal.Sealed) reportSealChange(peerId, before, after)
        return answer
    }

    /** [sealAnswer] with an AAD that doesn't depend on the stamp: the unit tests' fixed one. */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    @Suppress("LongParameterList") // as [sealAnswer]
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
    ): AnswerSeal = sealAnswer(peerId, peerIkPub, peerSpk, plaintext, SealAad(now) { aad }, now, scheme, rideOwnFirstContact, named)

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
        aad: SealAad,
        now: Long,
        scheme: Int,
        rideOwnFirstContact: Boolean = false,
        // The named `MessageContent` layout of [plaintext], for a row that seals v4 ([sealDm]'s version rule); null when
        // [plaintext] already is it (a v2 [scheme]).
        named: (() -> ByteArray)? = null,
        // [sealDmTagged]'s: false for a frame that may go out unsigned (a live-link tick), toward a set peer.
        carriesInit: Boolean = true,
        acceptedPeer: (suspend () -> Boolean)? = null,
    ): AnswerSeal {
        require(acceptedPeer == null || !answer) { "an answer is never gated on acceptance" }
        return when {
            answer -> {
                sealAnswer(peerId, peerIkPub, peerSpk, plaintext, aad, now, scheme, rideOwnFirstContact, named)
            }

            acceptedPeer != null -> {
                sealUnlessQuiet(peerId, peerIkPub, peerSpk, Plain(scheme, plaintext, named), aad, now, acceptedPeer, carriesInit)
            }

            // Through [sealDmTagged], which tests observe. A set peer's start consent withheld is CannotSeal here: the
            // caller, which knows it sealed a non-answer toward a set peer, holds it for the peer's entry (revision 174).
            carriesInit -> {
                sealDmTagged(peerId, peerIkPub, peerSpk, plaintext, aad, now, scheme, named = named)
                    ?.let { AnswerSeal.Sealed(it.envelope, it.rootTag, it.sentAt) }
                    ?: AnswerSeal.CannotSeal
            }

            // A frame that may go out unsigned: a set peer with no live session is [AnswerSeal.NotSent] (revision 52).
            else -> {
                val outcome =
                    sealTagged(peerId, peerIkPub, peerSpk, plaintext, aad, now, scheme, false, named, true, null, carriesInit = false)
                outcome.tagged?.let { AnswerSeal.Sealed(it.envelope, it.rootTag, it.sentAt) }
                    ?: if (outcome.notSent) AnswerSeal.NotSent else AnswerSeal.CannotSeal
            }
        }
    }

    /** [sealCtl] with an AAD that doesn't depend on the stamp: the unit tests' fixed one. */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    @Suppress("LongParameterList") // as [sealCtl]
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
        named: (() -> ByteArray)? = null,
        carriesInit: Boolean = true,
        acceptedPeer: (suspend () -> Boolean)? = null,
    ): AnswerSeal =
        sealCtl(
            answer,
            peerId,
            peerIkPub,
            peerSpk,
            plaintext,
            SealAad(now) {
                aad
            },
            now,
            scheme,
            rideOwnFirstContact,
            named,
            carriesInit,
            acceptedPeer,
        )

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
        aad: SealAad,
        now: Long,
        acceptedPeer: suspend () -> Boolean,
        carriesInit: Boolean = true,
    ): AnswerSeal {
        val kept = keptIfPinned(peerId)
        val draws = drawsOnBudget(peerId)

        // One pass under the lock with acceptance as known so far ([accepted] null: not read yet). Null back: a
        // never-sealed row with acceptance unknown, so read it outside the lock and pass once more.
        suspend fun pass(accepted: Boolean?): AnswerSeal? {
            var before: ScopeView? = null
            var after: ScopeView? = null
            val outcome: AnswerSeal? =
                locked {
                    val existing = store.session(peerId)
                    setOrEntryForSeal(peerId, existing, now)?.let { found ->
                        val record = found.record
                        // Quiet read from the set's view, per row (sc3w): a session added after we sealed under another
                        // never reads as one we never sealed on ([setView]). Read off the would-be entry: a quiet seal
                        // sends nothing, so it enters nothing either.
                        val view = setView(peerId, record, sendContext(peerId), existing)
                        if (holdsQuiet(view, accepted)) return@locked quietAnswer(accepted)
                        found.entry?.let { enterAtSeal(peerId, it) }
                        val sealed =
                            sealSetUnderLock(
                                peerId,
                                record,
                                peerIkPub,
                                peerSpk,
                                plaintext,
                                aad,
                                now,
                                kept,
                                carriesInit,
                                draws = draws,
                            ) { b, a ->
                                before = b
                                after = a
                            }
                        return@locked sealed.answer()
                    }
                    if (holdsQuiet(existing, accepted)) return@locked quietAnswer(accepted)
                    val sealed =
                        sealUnderLock(existing, peerId, peerIkPub, peerSpk, plaintext, aad, now, kept)
                            ?: return@locked AnswerSeal.CannotSeal
                    // From this pass's row, the one the seal committed over.
                    before = scopeView(existing)
                    after = scopeView(sealed.session)
                    AnswerSeal.Sealed(sealed.tagged.envelope, sealed.tagged.rootTag, sealed.tagged.sentAt)
                }
            // As [sealDmTagged]: a responder's first ever seal ends [neverSealed], the one way a seal moves the view.
            if (outcome is AnswerSeal.Sealed) reportSealChange(peerId, before, after)
            return outcome
        }
        return pass(accepted = null) ?: checkNotNull(pass(accepted = acceptedPeer())) { "a pass with acceptance known decides" }
    }

    /** [sealUnlessQuiet]'s gate: a never-sealed [row] (sc3w) with acceptance not known true holds the seal back. */
    private fun holdsQuiet(
        row: RatchetEngine.SessionState?,
        accepted: Boolean?,
    ): Boolean = row != null && neverSealed(row) && accepted != true

    /** What a held-back seal answers: [AnswerSeal.Quiet] once acceptance is known false, null while it isn't read yet. */
    private fun quietAnswer(accepted: Boolean?): AnswerSeal? = if (accepted == false) AnswerSeal.Quiet else null

    /** What [sealUnderLock] committed: the caller's [TaggedSeal] and the session row as it now stands, for the view compare. */
    private class Committed(
        val tagged: TaggedSeal,
        // Null for a set peer's seal, whose scope views the set path computed itself.
        val session: RatchetEngine.SessionState?,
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
     * under. The version comes from the row here ([RatchetEngine.sealsV4]), never the caller (see [sealDm]). A pinned peer
     * never gets here with post-quantum on: §1 admits it, and its seal is the set's.
     */
    @Suppress("ReturnCount", "LongParameterList") // each refusal is its own early return; the seal's inputs
    private suspend fun sealUnderLock(
        existing: RatchetEngine.SessionState?,
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: Plain,
        aad: SealAad,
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
            refusedAsNull(peerId) {
                engine.seal(
                    session,
                    bytes,
                    aad.at(aad.classical),
                    base,
                    now,
                    v3 = version == EncEnvelope.VERSION_DM_V3,
                )
            }
                ?: return null
        store.commitSend(sealed.session, initiation?.epoch ?: sealed.newLocalEpoch)
        // The initiator's `pqRoots` (contract §10, revision 7): counted in the commit of the seal that minted the v4 session.
        if (initiation != null && initiation.session.rootIsPq) onPqRoot()
        val envelope = envelopeOf(sealed, version)
        // Read from the seal itself, inside the lock that committed it (ADR 2026-10.8hn6): never from a later sessionFor.
        return Committed(
            TaggedSeal(envelope, RatchetCrypto.rootTag(sealed.session.root), confirmed = session.confirmed, sentAt = aad.classical),
            sealed.session,
        )
    }

    /** What a set peer's seal did ([sealSetUnderLock]): the core's outcome, and the finished seal when it sealed. */
    private class SetSealed(
        val outcome: SetSealer.Outcome,
        val tagged: TaggedSeal?,
    ) {
        /** As an [AnswerSeal]: sealed, not sent (revision 52), or the old null. */
        fun answer(): AnswerSeal =
            when (outcome) {
                is SetSealer.Outcome.Sealed -> checkNotNull(tagged).let { AnswerSeal.Sealed(it.envelope, it.rootTag, it.sentAt) }
                is SetSealer.Outcome.NotSent -> AnswerSeal.NotSent
                is SetSealer.Outcome.Waits -> if (outcome.byConsent) AnswerSeal.Withheld else AnswerSeal.CannotSeal
                is SetSealer.Outcome.CannotSeal, is SetSealer.Outcome.DeclareFirst -> AnswerSeal.CannotSeal
            }
    }

    /**
     * Whichever seal minted our declaration toward [peerId] (a reset's ctl 1, a re-send's own ctl 1, or a DM's first send
     * whose start the core flagged as an owed one, §6's retry among them): its frame, [aad]'s id, is the one a restore's
     * anchor takes for it (the session-set contract §11, revisions 153 and 154). Always an id that has never gone out
     * (revision 168: a re-send never mints, [SetSealer.Outcome.DeclareFirst]). In the seal's unit, under the caller's lock.
     */
    private suspend fun recordDeclarationFrame(
        peerId: String,
        sealed: SetSealer.Outcome.Sealed,
        aad: SealAad,
    ) {
        if (!sealed.declared) return
        val declaredId = sealed.record.set.declared ?: return
        val frameId = aad.frameId ?: return
        checkNotNull(setStore).storeDeclarationFrame(peerId, declaredId, frameId)
    }

    /**
     * A seal toward set peer [record]'s peer, under the caller's lock (contract §5 and §6, ADR 2026-12.p57z): [SetSealer]'s
     * choice, then what it returns persisted in this unit — the record, the session's fresh local epochs in the set's own
     * table (`ratchet_set_local_epochs`, §2: never `ratchet_local_epochs`), the `Sealed` step that touches its age clock —
     * and counted (§12; `pqRoots` for a v4 init minted here, the initiator's count). Consent folds into readiness (revision
     * 46): toward a pinned peer outside the keep set ([kept] false) nothing is started, an owed declaration included. The
     * scope views before and after go to [views]. [declaration]: our own flagged start, its frame [plain]. [resend]: a frame
     * whose id has gone out before, which never mints a declaration ([SetSealer.Outcome.DeclareFirst], revision 168).
     */
    @Suppress("LongParameterList") // the seal's inputs, the frame's kind and the views
    private suspend fun sealSetUnderLock(
        peerId: String,
        record: SessionSetRecord,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plain: Plain,
        aad: SealAad,
        now: Long,
        kept: Boolean,
        carriesInit: Boolean,
        declaration: Boolean = false,
        resend: Boolean = false,
        // [drawsOnBudget], read before the lock: a lock's debt this seal mints reserves a group-only token in this unit.
        draws: Draw = Draw.NO,
        // [declaredHint]: the reset's own cause, for a declaration the record before the seal doesn't name ([declaredCause]).
        declaredHint: DeclaredCause? = null,
        views: (ScopeView?, ScopeView?) -> Unit,
    ): SetSealed {
        val sets = checkNotNull(setStore)
        val spk = pinnedSpk(peerId, peerSpk)
        val ctx = sealContext(peerId, spk, draws, now)
        val before = setScopeView(peerId, record, ctx.ctx)
        // One stamp per seal (the session-set contract §8, revision 147): drawn here, under the lock and in the seal's unit,
        // as the frame's `sentAt`, its AAD's and any minted init's `at`; the mark moves only if this seal goes.
        val clock = stampClock()
        val stamp = StampSource.draw(sets.stampMark(peerId), clock)
        val request =
            SetSealer.Request(
                peerId = peerId,
                peerIkPub = peerIkPub,
                peerSpk = spk,
                kem = ctx.kem,
                ctx = ctx.ctx,
                aad = aad.at(stamp),
                now = now,
                stamp = stamp,
                carriesInit = carriesInit,
                scheme = plain.scheme,
                layout = plain::forVersion,
                declaration = declaration,
                consented = kept,
                resend = resend,
                epochFloor = store.highestLocalEpoch(peerId) ?: 0,
            )
        // Read before the seal, on the record and the context the sealer reads: its start replaces our classical declaration.
        val upgrade = SendRules.upgradeReplacesDeclaration(record.set, ctx.ctx, carriesInit)
        val outcome = setSealer.seal(record, request)
        val sealed = outcome as? SetSealer.Outcome.Sealed
        val epochs = sealed?.newEpochs.orEmpty()
        if (outcome.record != record || epochs.values.any { it.isNotEmpty() }) sets.storeSet(peerId, outcome.record, epochs)
        noteResealRequest(peerId, record.resealGeneration, outcome.record.resealGeneration, outcome.effects)
        sealed?.let { noteSealed(peerId, it, aad, StampSource.after(stamp, clock), draws, now) }
        countSet(peerId, outcome.effects, declared = sealed?.declared == true)
        // A fresh re-seal owes no back-off (revision 143): the sealer bumped the generation in its own record
        // ([SessionSetRecord.after]), which voids a failed run's ([resealRetries]), so a lost emission runs at the next pass.
        outcome.effects
            .filter { it.isResealRun || it is SessionEffect.DeclareLoss }
            .takeIf { it.isNotEmpty() }
            ?.let { sending -> synchronized(sealedEffects) { sealedEffects += SetEffects(peerId, sending) } }
        if (sealed?.minted == true) onPqRoot()
        if (sealed?.declared == true) log("declared a loss to $peerId: a flagged v4 init (contract §6)")
        if (sealed?.declared == true) queueDeclaredLoss(peerId, sealed, record.set, declaredHint, upgrade, now)
        if (outcome.effects.any { it is SessionEffect.Added || it is SessionEffect.Dropped || it is SessionEffect.LossHeard }) {
            bumpRootGeneration(peerId)
        }
        views(before, setScopeView(peerId, outcome.record, ctx.ctx))
        val tagged =
            sealed?.let {
                val root =
                    outcome.record.keys
                        .getValue(it.sessionId)
                        .root
                TaggedSeal(
                    envelopeOf(it.sealed, it.version),
                    RatchetCrypto.rootTag(root),
                    confirmed = it.sealed.header.init == null,
                    sentAt = stamp,
                )
            }
        return SetSealed(outcome, tagged)
    }

    /**
     * Queues [sealed]'s declaration toward [peerId] for [locked] to emit once its unit commits ([declaredLosses]), its cause
     * read from [before] (the record the seal started from), the seal's own effects, [hint] and [upgrade] ([declaredCause]).
     * Under the caller's lock. A declaration whose cause reads as none (no flagged start is known to be one) is logged and
     * reported as [DeclaredCause.REQUESTED]: the notice still shows, and the line names the gap.
     */
    @Suppress("LongParameterList") // the seal's outcome, the record before it, the two cause inputs and the clock
    private fun queueDeclaredLoss(
        peerId: String,
        sealed: SetSealer.Outcome.Sealed,
        before: PeerSessions,
        hint: DeclaredCause?,
        upgrade: Boolean,
        now: Long,
    ) {
        val id = sealed.record.set.declared ?: return
        val cause =
            declaredCause(before, sealed.effects, hint, upgrade) ?: DeclaredCause.REQUESTED.also {
                log("declared a loss to $peerId with no cause read: reported as requested")
            }
        declaredQueue += DeclaredLoss(peerId, id, cause, now)
    }

    /**
     * What a set seal that went writes in its own unit, under the caller's lock: the stamp mark past its stamp ([mark],
     * revision 147), the frame its declaration rode ([recordDeclarationFrame]), and, when that declaration minted the lock's
     * own debt ([SetSealer.Outcome.Sealed.lockDebtMinted]: a standing's mint covers the debt and draws nothing) toward a
     * peer that [draws] on the group-only budget, the token reserved here, inside the unit and under the mutex: a spend once
     * the unit commits, released if it rolls back ([locked], the session-set contract's revision 190).
     */
    @Suppress("LongParameterList") // the seal's own outcome and stamps
    private suspend fun noteSealed(
        peerId: String,
        sealed: SetSealer.Outcome.Sealed,
        aad: SealAad,
        mark: StampMark,
        draws: Draw,
        now: Long,
    ) {
        checkNotNull(setStore).storeStampMark(peerId, mark)
        recordDeclarationFrame(peerId, sealed, aad)
        if (sealed.lockDebtMinted && draws == Draw.YES) {
            groupOnlyBudget?.reserve()
            budgetReservations += now
        }
    }

    /**
     * §5 (revision 175): the peer's signed prekey a set seal decides on, read under the caller's lock ([pinnedPrekey]). A
     * caller's [fromCaller], read from the peer's row before the lock, loses to the pin: a seal that queued behind the pin
     * of a new signed prekey compared the old one, found our pending session no candidate, and minted on (old signed
     * prekey, new KEM prekey) (Android's trace, revision 175). §13's edge is what's left: a seal between the peer's
     * `pqkeys` pin and its profile's, outside a standing, still mints once more, and the peer opens it. The `STALE-SPK`
     * line names each seal whose caller's copy differed from the pin; with this read, none decides on that copy.
     */
    private suspend fun pinnedSpk(
        peerId: String,
        fromCaller: RatchetEngine.PeerPrekey?,
    ): RatchetEngine.PeerPrekey? {
        val pinned = pinnedPrekey(peerId) ?: return fromCaller
        if (fromCaller != null && fromCaller.id != pinned.id) {
            log("STALE-SPK toward $peerId: the caller read signed prekey ${fromCaller.id}, the pin is ${pinned.id}; sealing on the pin")
        }
        return pinned
    }

    /** A set seal's [SendContext] and the KEM prekey it may start under, read under the caller's lock. */
    private class SealContext(
        val ctx: SendContext,
        val kem: RatchetEngine.PeerKemPrekey?,
    )

    /**
     * [sendContext] for a seal: the peer's prekey ids as pinned, and ready as [pqPeer] reads it. Consent's fold into
     * readiness for a declaration (revision 46) is [SetSealer]'s, after the seal's Tick, which can make one owed.
     */
    private suspend fun sealContext(
        peerId: String,
        peerSpk: RatchetEngine.PeerPrekey?,
        draws: Draw,
        now: Long,
    ): SealContext {
        val raw = pqPeer(peerId).kem
        // Revisions 189 and 190: a lock's debt toward a peer that draws on the group-only budget mints only while it has room,
        // this unit's own reservations counted. Unread, it is held for this seal ([Draw.UNREAD]).
        val lockDebtMints =
            when (draws) {
                Draw.NO -> true
                Draw.YES -> groupOnlyBudget?.available(now) != false
                Draw.UNREAD -> false
            }
        val ctx = SendContext(peerSpk = peerSpk?.id ?: peerSpkId(peerId), peerKem = raw?.id, readyPq = raw != null, lockDebtMints)
        return SealContext(ctx, raw)
    }

    /** Whether a seal toward a peer draws on the group-only budget when it mints the lock's debt ([drawsOnBudget]). */
    private enum class Draw {
        /** Never: no budget, the peer isn't pinned, or it is accepted (a direct contact never draws). */
        NO,

        /** The peer is kept only through a roster: a mint of the lock's debt reserves a token. */
        YES,

        /**
         * Not read: no lock's debt was owed when the seal looked, so acceptance wasn't read. A lock's debt the seal then
         * finds under the lock (one a step recorded in between) is held for this seal, as an empty budget holds it, so no
         * mint goes untaken: the next seal toward the peer, or the 60 s pass, reads acceptance and mints it.
         */
        UNREAD,
    }

    /**
     * Whether a seal toward [peerId] draws on the group-only budget when it mints the lock's debt (the session-set contract's
     * revisions 189 and 190): the budget is wired, the peer is pinned, and it is kept only through a roster
     * ([drawsOnGroupBudget]). Acceptance (DataStore and two Room reads) is read only while the peer owes the lock's
     * declaration, by one row's read ([SessionSetStore.owedDeclaration]), not on every seal toward a pinned peer (the
     * review of revision 189's build); else [Draw.UNREAD]. Read before the lock, as [keptIfPinned] is.
     */
    private suspend fun drawsOnBudget(peerId: String): Draw {
        if (groupOnlyBudget == null || !pqPeer(peerId).locked) return Draw.NO
        if (setStore?.owedDeclaration(peerId) != LossCause.LOCK) return Draw.UNREAD
        return if (drawsOnGroupBudget(peerId)) Draw.YES else Draw.NO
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
        // §1: in the set a phone never starts a classical session; a v4 start is the set's own ([sealSetUnderLock]), which
        // every seal toward a set peer takes before it gets here. Kept as the guard of that rule.
        if (inSetUnderLock(peerId)) {
            log("no init to $peerId: it is in the session set, which starts its own sessions")
            return null
        }
        val pq = pqFor(peerId, kept)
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
     * the era a [TaggedSeal]'s tag is compared against (ADR 2026-10.8hn6). The root itself never leaves the facade. A set
     * peer's is its send session's ([viewUnderLock]), the root a seal goes under now ([setView]).
     */
    suspend fun rootTagFor(peerId: String): Long? = locked { viewUnderLock(peerId)?.root?.let(RatchetCrypto::rootTag) }

    /**
     * Revision 79 §4's answer era toward [peerId], in one locked read. For a set peer: [lastTag] (the root our last ✓✓ to it
     * was sealed under) while it names our own PENDING session that is still a send candidate (rev 79's case, revision 143's
     * rule: a first-delivery ✓✓ during our own upgrade rides that session), else the session an answer-form ✓✓ seals under
     * now ([SendRules.firstLive], §4: "§5's first live session for a frame that can't carry an init"), never the view. Null
     * with none live or during our own standing: no era, so nothing is owed (iOS's `answerSessionTag`). Outside the set,
     * the §7 row's root.
     */
    suspend fun answerEra(
        peerId: String,
        lastTag: Long?,
    ): Long? =
        locked {
            val record = setStore?.loadSet(peerId) ?: return@locked store.session(peerId)?.root?.let(RatchetCrypto::rootTag)
            val ctx = sendContext(peerId)
            lastTag?.takeIf { namesOwnPending(record, it, ctx) } ?: answerSessionTag(record)
        }

    /**
     * Whether a DM ✓✓ just sealed toward [peerId] under [rootTag] still goes under the session it would go under now, read
     * after its ledger record (the re-hold of [rootTag]'s caller). For a set peer: an answer-form ✓✓ against the session
     * that form seals under ([SendRules.firstLive]), one that rode our pending init against that pending session, still
     * ours, pending and a send candidate; never the view, which mid-upgrade is our pending session while an answer goes
     * under the live one.
     * Outside the set, the §7 row's root ([rootTagFor]).
     */
    suspend fun answerSealCurrent(
        peerId: String,
        rootTag: Long,
    ): Boolean =
        locked {
            val record = setStore?.loadSet(peerId) ?: return@locked store.session(peerId)?.root?.let(RatchetCrypto::rootTag) == rootTag
            // A session can't be both: firstLive is LIVE, and a ✓✓ under our own PENDING session rode its init.
            namesOwnPending(record, rootTag, sendContext(peerId)) || answerSessionTag(record) == rootTag
        }

    /**
     * Whether [tag] names a session [record] holds that is our own, PENDING and still a send candidate under [ctx] (§5,
     * revision 143): one whose init names a prekey the peer has since replaced is no longer what a ✓✓ rides, unless it is
     * our standing declaration's, which stays the send session whatever the peer's prekeys are (revision 175).
     */
    private fun namesOwnPending(
        record: SessionSetRecord,
        tag: Long,
        ctx: SendContext,
    ): Boolean =
        record.set.sessions.any { session ->
            session.ours &&
                session.state == SessionState.PENDING &&
                (SendRules.isCandidate(session, ctx) || record.set.declared == session.id) &&
                record.keys[session.id]?.root?.let(RatchetCrypto::rootTag) == tag
        }

    /** The root tag of the session an answer-form ✓✓ seals under ([SendRules.firstLive]), or null with none. */
    private fun answerSessionTag(record: SessionSetRecord): Long? =
        SendRules.firstLive(record.set)?.let { live -> record.keys[live.id]?.root?.let(RatchetCrypto::rootTag) }

    /**
     * The row every reader of the classical session reads: a set peer's view ([setViewUnderLock], the send session's), else
     * the §7 row. Under the caller's lock.
     */
    private suspend fun viewUnderLock(peerId: String): RatchetEngine.SessionState? {
        val record = setStore?.loadSet(peerId) ?: return store.session(peerId)
        return setViewUnderLock(peerId, record)
    }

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

    /** The distinct undecryptable frame ids FSR §7's count holds toward [peerId] now: a copy, read-only, for diagnostics. */
    @VisibleForTesting
    internal fun undecryptableIds(peerId: String): List<String> = synchronized(undecryptable) { undecryptable[peerId]?.toList().orEmpty() }

    /**
     * Whether our own 6 h undecryptable floor toward [peerId] is open at [now] ([RESET_MIN_INTERVAL_MS]): since the last
     * reset that starts it — `lastUnreadableResetAt` on the row, which every reset writes (the `CTL_PQ_ROOT` re-root,
     * which didn't, is deleted), or the in-memory stamp for a peer with no row.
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
     * a frame of another. A reset of any cause abandons no era, keeping our receive state and numbering past every epoch we
     * hold, when [pqCapable] (the peer's stored profile carries `CAP_PQ`; F1, kept for classical pairs by the session-set
     * contract's revisions 57 and 61, whose pin term went with revision 57: a pinned peer's reset is the set's): such a peer
     * may be locked against us and refuse a classical reset as a downgrade, and then it keeps sealing on the root we
     * replaced, against the epochs we minted there. A classical peer
     * keeps ADR 027's restart at 1 and the purge, so no vector moves.
     */
    suspend fun sealResetDm(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: SealAad,
        now: Long,
        cause: ResetCause = ResetCause.ON_DEMAND,
        pqCapable: Boolean = false,
    ): ResetSeal {
        var before: ScopeView? = null
        var after: ScopeView? = null
        val kept = keptIfPinned(peerId)
        // The user's on-demand reset never meets the lock's debt (it folds into any debt owed), so it never draws.
        val draws = if (cause == ResetCause.ON_DEMAND) Draw.NO else drawsOnBudget(peerId)
        // The keep set itself, whatever the peer's pins (revision 179): only the user's on-demand reset reads it.
        val inKeepSet = cause != ResetCause.ON_DEMAND || pqKept(peerId)
        val result =
            locked {
                // §6 replaces FSR §7's reset for a pair in the set (a reset is a seal, so §1 may enter the peer here): its
                // declaration is the core's flagged v4 start. A peer it enters takes the reset FSR §7 decided as that
                // declaration, whatever its cause: entered, the lock and the heuristic are the core's (revision 57).
                setOrEntryForSeal(peerId, store.session(peerId), now)?.let { found ->
                    val reset = SetReset(peerIkPub, peerSpk, plaintext, aad, now, kept, inKeepSet, cause, draws)
                    return@locked declareInSet(peerId, found, reset) { b, a ->
                        before = b
                        after = a
                    }
                }
                peerSpk ?: return@locked ResetSeal.NoPrekey
                if (cause == ResetCause.OWED_DECLARATION) return@locked ResetSeal.Declined("the peer is not in the session set")
                val old = store.session(peerId)
                before = scopeView(old)
                val pq = pqFor(peerId, kept)
                val seal =
                    when (val plan = resetPlan(peerId, old, peerSpk, now, cause, pq.kem)) {
                        is ResetPlan.Decline -> {
                            ResetSeal.Declined(plan.reason, plan.kind)
                        }

                        ResetPlan.Mark -> {
                            markReset(checkNotNull(old), peerSpk, plaintext, aad.at(aad.classical), aad.classical)
                        }

                        // F1, kept for classical pairs (the session-set contract §9, revisions 57 and 61): a reset toward a peer
                        // whose profile shows `CAP_PQ` keeps the eras, since that peer may hold a lock. A pinned peer never gets
                        // here: §1 admits it, and its reset is the set's declaration.
                        ResetPlan.ReRoot -> {
                            reRoot(
                                peerId,
                                old,
                                peerIkPub,
                                peerSpk,
                                plaintext,
                                aad.at(aad.classical),
                                aad.classical,
                                pq.kem,
                                pqCapable,
                            )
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

    /** [sealResetDm] with an AAD that doesn't depend on the stamp: the unit tests' fixed one. */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    @Suppress("LongParameterList") // as [sealResetDm]
    suspend fun sealResetDm(
        peerId: String,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey?,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
        cause: ResetCause = ResetCause.ON_DEMAND,
        pqCapable: Boolean = false,
    ): ResetSeal = sealResetDm(peerId, peerIkPub, peerSpk, plaintext, SealAad(now) { aad }, now, cause, pqCapable)

    /** [sealResetDm]'s inputs toward a set peer, handed to [declareInSet] whole. */
    private class SetReset(
        val peerIkPub: ByteArray,
        /** The caller's copy of the peer's signed prekey; [declareInSet] reads the pin under the lock ([pinnedSpk]). */
        val peerSpk: RatchetEngine.PeerPrekey?,
        val plaintext: ByteArray,
        val aad: SealAad,
        val now: Long,
        /** [keptIfPinned], read before the lock: what every seal's consent reads. */
        val kept: Boolean,
        /** [pqKept] itself, read before the lock for an on-demand reset (revision 179); true for every other cause. */
        val inKeepSet: Boolean,
        val cause: ResetCause,
        /** [drawsOnBudget], read before the lock: a lock's debt minted here reserves a group-only token (revision 190). */
        val draws: Draw,
    )

    /**
     * [sealResetDm] toward a set peer (contract §6), under its lock: our declaration, a flagged v4 start whose frame is the
     * ctl-1 plaintext, when one is owed ([PeerSessions.owedDeclaration], or a state loss's: revision 30, minted once ready
     * in a frame of its own), when asked on demand ([ResetCause.ON_DEMAND]: the caller's own flagged start, revision 37,
     * unless it folds into a declaration owed or one standing for under a minute, [foldOnDemand], revision 175 as
     * amended), or when this very reset entered the peer ([found]'s entry: §1 held at it, so the reset FSR §7 decided
     * becomes the set's declaration, as the frame that drew it would have declared in the core once entered, revision 57).
     * Any other cause toward a member declines: the set's heuristic and lock declare in the core, never through FSR §7's
     * reset. Not ready toward the peer (consent folded in, revision 46), the debt stays persisted in the core and the 60 s
     * pass mints it once ready ([declarationsDue]), so the decline says it went: nothing the caller must hold.
     *
     * The user's on-demand reset is judged first (revision 179), before any entry, fold or mint
     * ([declinesOnDemand]): toward a peer outside the keep set, or one whose signed prekey isn't pinned here, it is declined,
     * and nothing is entered, folded, minted or owed. Past that, a mint this phone isn't ready for declines as
     * [DeclineKind.NOT_READY], the one decline the caller holds (revision 38): the core has no on-demand input.
     */
    private suspend fun declareInSet(
        peerId: String,
        found: SealEntry,
        r: SetReset,
        views: (ScopeView?, ScopeView?) -> Unit,
    ): ResetSeal {
        val onDemand = r.cause == ResetCause.ON_DEMAND
        val declined = if (onDemand) declinesOnDemand(peerId, r) else null
        val peerSpk = r.peerSpk
        if (declined != null || peerSpk == null) return declined ?: ResetSeal.NoPrekey
        found.entry?.let { enterAtSeal(peerId, it) }
        // The fold comes before the readiness check (revision 175 as amended): it mints nothing, so it needs no readiness.
        val folded =
            if (onDemand) {
                foldOnDemand(
                    peerId,
                    found.record,
                    r.peerIkPub,
                    peerSpk,
                    r.plaintext,
                    r.aad,
                    r.now,
                    r.kept,
                    views,
                )
            } else {
                null
            }
        return folded ?: mintDeclaration(peerId, found.record, entered = found.entry != null, r, peerSpk, views)
    }

    /**
     * Revisions 189 and 190: whether [set]'s only debt is the lock's ([LossCause.LOCK], no state loss beside it) toward a peer
     * that [draws] on the group-only budget, and the budget has no room at [now] (or [Draw.UNREAD]: not read, so held as
     * a seal holds it). Such a debt stays owed and mints nothing.
     */
    private fun lockDebtHeld(
        set: PeerSessions,
        draws: Draw,
        now: Long,
    ): Boolean {
        if (set.owedDeclaration != LossCause.LOCK || set.owesStateLoss) return false
        return when (draws) {
            Draw.NO -> false
            Draw.YES -> groupOnlyBudget?.available(now) == false
            Draw.UNREAD -> true
        }
    }

    /** [declareInSet]'s mint, past the decline and the fold, under the caller's lock. */
    @Suppress("LongParameterList") // the reset's inputs and the views
    private suspend fun mintDeclaration(
        peerId: String,
        record: SessionSetRecord,
        entered: Boolean,
        r: SetReset,
        peerSpk: RatchetEngine.PeerPrekey,
        views: (ScopeView?, ScopeView?) -> Unit,
    ): ResetSeal {
        val onDemand = r.cause == ResetCause.ON_DEMAND
        val owed = record.set.owedDeclaration != null || record.set.owesStateLoss
        if (!owed && !entered && !onDemand) {
            val kind = if (record.set.standing) DeclineKind.ALREADY_WENT else DeclineKind.OTHER
            return ResetSeal.Declined("the peer is in the session set: a loss is declared there", kind)
        }
        // Revisions 189 and 190: a lock's debt alone toward a group-only peer while the budget is empty stays owed. Nothing
        // is sealed; the next pass retries it, and any seal that carries an init mints it once a token is free.
        if (!entered && !onDemand && lockDebtHeld(record.set, r.draws, r.now)) {
            log("the lock's declaration to $peerId waits: the group-only budget is spent (contract §6, revision 189)")
            return ResetSeal.Declined("the group-only budget is spent: the lock's declaration stays owed", DeclineKind.BUDGET_SPENT)
        }
        val plain = Plain(EncEnvelope.VERSION_RATCHET, r.plaintext, named = null)
        val sealed =
            sealSetUnderLock(
                peerId,
                record,
                r.peerIkPub,
                peerSpk,
                plain,
                r.aad,
                r.now,
                r.kept,
                carriesInit = true,
                declaration = true,
                draws = r.draws,
                declaredHint = declaredHint(r.cause),
                views = views,
            )
        return when (sealed.outcome) {
            is SetSealer.Outcome.Sealed -> {
                checkNotNull(sealed.tagged).let { ResetSeal.Sealed(it.envelope, reRooted = true, sentAt = it.sentAt) }
            }

            is SetSealer.Outcome.Waits -> {
                if (onDemand) {
                    // Kept and pinned, so only readiness holds an on-demand mint back: the caller holds it (revision 38).
                    log("on-demand reset to $peerId waits: not post-quantum ready toward the peer; the caller holds it (contract §6)")
                    ResetSeal.Declined("not ready toward the peer: held until this phone is", DeclineKind.NOT_READY)
                } else {
                    ResetSeal.Declined(
                        "not ready toward the peer: the session set mints the declaration once it is",
                        DeclineKind.ALREADY_WENT,
                    )
                }
            }

            // A declaration is never a re-send, so it never meets [SetSealer.Outcome.DeclareFirst].
            is SetSealer.Outcome.NotSent, is SetSealer.Outcome.CannotSeal, is SetSealer.Outcome.DeclareFirst -> {
                ResetSeal.NoPrekey
            }
        }
    }

    /**
     * §6 (revision 179): whether the user's on-demand reset toward set peer [peerId] is declined before anything else, and
     * why: the peer is outside the keep set ([SetReset.inKeepSet]: contacts and accepted groups' members, less
     * `blockedNodeIds`, whatever the peer's pins), or no signed prekey of the peer's is pinned here ([pinnedSpk], kept
     * or not). It
     * never folds or mints, nothing is entered or owed, nothing waits, and the trace names it. If the user keeps the peer
     * later, a new reset is a new act. Under the caller's lock. Null: the reset goes on.
     *
     * In production the no-prekey case shows up as the pipeline's `no pinned prekey id` (`ResetSend.Kind.NO_PREKEY`):
     * [pinnedSpk] falls back to the caller's copy, and the only caller, `InboundPipeline.sendSessionResetTyped`, declines
     * before it gets here when the row has none. This arm's line fires only for a direct facade caller with no copy.
     */
    private suspend fun declinesOnDemand(
        peerId: String,
        r: SetReset,
    ): ResetSeal.Declined? {
        val why =
            when {
                !r.inKeepSet -> "outside the keep set"
                pinnedSpk(peerId, r.peerSpk) == null -> "no signed prekey pinned"
                else -> return null
            }
        log("on-demand reset to $peerId declined: $why (contract §6, revision 179)")
        return ResetSeal.Declined("on-demand reset declined: $why (contract §6, revision 179)")
    }

    /**
     * §6 (revision 175 as amended): the user's on-demand reset toward set peer [peerId], when it folds; null when it mints,
     * and [declareInSet] declares as before. Decided by [SessionSet.onDemandReset] on the set as this seal's own Tick leaves
     * it at [now] (a pure peek: [sealSetUnderLock] steps that Tick again and persists it), so a 48 h retry falling due at
     * this very reset counts as owed.
     * - **Owed** (a state loss's, the retry, the heuristic's): it folds into the debt and sends nothing. The owed
     *   declaration goes in a ctl-1 frame of its own at the next 60 s pass once this phone is ready ([declarationsDue]).
     * - **Standing, under a minute old** (a clock stepped back by up to the skew bound reads as within it): one ctl-1
     *   [plaintext] frame under the declared session, in the caller's fresh frame id, with no mint. The declared session's
     *   init and `FLAG_RESET` ride it as they ride every frame under it, so a peer whose copies of the earlier frames were
     *   lost still hears the declaration. Android's set soak, seed 810: a restore's declaration and the user's reset in
     *   the same step made two declarations, which split the pair against the peer's crossing one when the restore's id
     *   sorted first. It is an ordinary seal under §5's choice, so it never meets readiness: the standing's declared
     *   session is the only candidate. That choice can be the upgrade, when the declared session is classical and the
     *   peer is kept and we're ready toward it: then the seal mints for the upgrade's own reason, replaces the folded
     *   declaration, and is reported as a re-root.
     *
     * Each fold logs a line naming it (the trace names the reset, §6).
     */
    @Suppress("LongParameterList") // the reset's inputs and the views
    private suspend fun foldOnDemand(
        peerId: String,
        record: SessionSetRecord,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey,
        plaintext: ByteArray,
        aad: SealAad,
        now: Long,
        kept: Boolean,
        views: (ScopeView?, ScopeView?) -> Unit,
    ): ResetSeal? {
        val swept = SessionSet.step(record.set, SessionEvent.Tick(now), sendContext(peerId)).set
        return when (SessionSet.onDemandReset(swept, now)) {
            OnDemandReset.MINT -> {
                null
            }

            OnDemandReset.FOLD_INTO_DEBT -> {
                log("on-demand reset to $peerId folds into the owed declaration: nothing sent (contract §6)")
                ResetSeal.Declined("a declaration is owed: the on-demand reset folds into it", DeclineKind.ALREADY_WENT)
            }

            OnDemandReset.FOLD_INTO_STANDING -> {
                val declared = swept.declared
                val plain = Plain(EncEnvelope.VERSION_RATCHET, plaintext, named = null)
                val sealed = sealSetUnderLock(peerId, record, peerIkPub, peerSpk, plain, aad, now, kept, carriesInit = true, views = views)
                // §5's choice may be the upgrade (a classical declared session toward a kept peer we're ready toward): then
                // the seal is a declaration of its own, which replaces the folded one, and the trace says so.
                val upgraded = (sealed.outcome as? SetSealer.Outcome.Sealed)?.declared == true
                if (upgraded) {
                    log("on-demand reset to $peerId: the fold's seal started the upgrade (§5), which replaces $declared (contract §6)")
                } else {
                    log("on-demand reset to $peerId folds into the standing declaration $declared: one ctl-1 frame under it (contract §6)")
                }
                when (sealed.outcome) {
                    is SetSealer.Outcome.Sealed -> {
                        checkNotNull(sealed.tagged).let { ResetSeal.Sealed(it.envelope, reRooted = upgraded, sentAt = it.sentAt) }
                    }

                    is SetSealer.Outcome.Waits -> {
                        ResetSeal.Declined("the standing declaration took no seal: its init rides its next frame", DeclineKind.ALREADY_WENT)
                    }

                    is SetSealer.Outcome.NotSent, is SetSealer.Outcome.CannotSeal, is SetSealer.Outcome.DeclareFirst -> {
                        ResetSeal.NoPrekey
                    }
                }
            }
        }
    }

    /**
     * Our own declaration toward a set peer while it stands unanswered (§6): the declared session, ours and pending. Null
     * once the peer answered it (it confirms and the declaration ends) or none was made.
     */
    private fun standingDeclaration(record: SessionSetRecord): Session? {
        val id = record.set.declared ?: return null
        return record.set.sessions.firstOrNull { it.id == id && it.ours && it.state == SessionState.PENDING }
    }

    /**
     * The set peers' counterpart of [ownPendingResets] (the session-set contract §11, revision 152): each set peer whose
     * declaration of ours stands, with the declared session's export root and its init ephemeral, which every frame under
     * it carries with `FLAG_RESET`, and the declaration's own frame id, which alone a restore's armed dgj2 anchor takes
     * (revisions 153 and 154), as it takes a §7 restore reset.
     */
    suspend fun ownPendingDeclarations(): List<PendingDeclaration> =
        locked {
            val sets = setStore ?: return@locked emptyList()
            sets.setPeerIds().mapNotNull { peerId ->
                val record = sets.loadSet(peerId) ?: return@mapNotNull null
                // Listed while another declaration is owed too (§6's retry, a heard loss's): the standing one is still ours and
                // unanswered, and its anchor stays on the table until the owed one is minted and replaces it (revision 154).
                // A restored record owes its state loss with nothing declared, so it lists nothing until that is minted.
                val declared = standingDeclaration(record) ?: return@mapNotNull null
                val keys = record.keys[declared.id] ?: return@mapNotNull null
                val init = keys.initEphPub ?: return@mapNotNull null
                PendingDeclaration(peerId, RatchetCrypto.exportRoot(keys.root), init, sets.declarationFrame(peerId, declared.id))
            }
        }

    /** One standing declaration of ours toward a set peer ([ownPendingDeclarations]). */
    class PendingDeclaration(
        val peerId: String,
        /** The declared session's export root: the root a restore's anchor entry names. */
        val exportRoot: ByteArray,
        /** The declared session's init ephemeral, which the anchor's scope admits frames by. */
        val initEphPub: ByteArray,
        /**
         * The declaration's own frame id (revisions 153 and 154): the one frame a restore's anchor takes for it. Null when
         * none was recorded for this declaration.
         */
        val frameId: String? = null,
    )

    /**
     * The set peers whose declaration is owed and that this phone could mint now (contract §6, revision 30): owed in the
     * core ([PeerSessions.owedDeclaration], or a state loss's), ready toward the peer and the peer in the keep set (revision
     * 46; revision 55: an owed declaration toward a peer outside it isn't walked). The caller's 60 s pass mints each in a
     * ctl-1 frame of its own ([ResetCause.OWED_DECLARATION]), so a debt made while not ready goes as soon as this phone is,
     * without waiting for a DM. One locked read per peer; the keep set is read outside the lock. A lock's debt the
     * group-only budget holds back ([lockDebtHeld], revisions 189 and 190) isn't walked while the budget is empty, so the
     * pass declines nothing for it each minute; it is walked again once a token is free.
     *
     * Walked oldest debt first, by each debt's floor stamp ([PeerSessions.lossDeclaredAt], stamped when it became owed),
     * then by peer id; a debt with no stamp yet (a state loss's) first. The caller mints in this order until the budget is
     * spent, so a fork's new lock debt queues behind an older legitimate one rather than ahead of it by its id (the review
     * of revision 189's build: `setPeerIds` has no order).
     */
    suspend fun declarationsDue(): List<String> {
        val sets = setStore ?: return emptyList()
        val owing =
            locked {
                sets.setPeerIds().mapNotNull { peerId -> owedReadySet(peerId)?.let { peerId to it.lossDeclaredAt } }
            }.sortedWith(compareBy<Pair<String, Long?>>({ it.second ?: Long.MIN_VALUE }, { it.first })).map { it.first }
        val now = stampClock()
        return owing.filter { keptIfPinned(it) }.filterNot { peerId ->
            val draws = drawsOnBudget(peerId)
            draws != Draw.NO && locked { sets.loadSet(peerId)?.set?.let { lockDebtHeld(it, draws, now) } == true }
        }
    }

    /**
     * The session-set contract's revision 190: a lock's owed declaration toward a peer that has left the keep set is dropped
     * ([SessionSet.dropLockDebt]), so a swarm's debts don't outlive its keep. Its 6 h floor stamp and the lock's records
     * stay. The 60 s pass and the start run it (`InboundPipeline.stepSetTimers`). One locked read for the set, the keep set
     * read outside the lock, and one locked write per peer dropped. Returns the peers whose debt went.
     */
    suspend fun dropLockDebtsOutsideKeepSet(): List<String> {
        val sets = setStore ?: return emptyList()
        val owing = locked { sets.setPeerIds().filter { sets.loadSet(it)?.set?.owedDeclaration == LossCause.LOCK } }
        val gone = owing.filterNot { keptIfPinned(it) }
        return gone.filter { peerId ->
            locked {
                val record = sets.loadSet(peerId) ?: return@locked false
                val next = SessionSet.dropLockDebt(record.set)
                if (next == record.set) return@locked false
                sets.storeSet(peerId, SessionSetRecord(next, record.keys, record.enteredAt, record.resealGeneration))
                log("dropped the lock's owed declaration to $peerId: the peer left the keep set (contract §6, revision 190)")
                true
            }
        }
    }

    /** [declarationsDue] for one peer: whether [peerId]'s owed declaration could be minted now. */
    suspend fun declarationDue(peerId: String): Boolean = setStore != null && locked { owesAndReady(peerId) } && keptIfPinned(peerId)

    /**
     * Whether this phone is post-quantum ready toward [peerId] as a seal reads it ([pqPeer]'s KEM prekey): what a held
     * on-demand reset waits for (the session-set contract §6, revision 38). One locked read.
     */
    suspend fun readyToward(peerId: String): Boolean = locked { pqPeer(peerId).kem != null }

    /** Whether set peer [peerId] owes a declaration and this phone is ready toward it, under the caller's lock. */
    private suspend fun owesAndReady(peerId: String): Boolean = owedReadySet(peerId) != null

    /** [owesAndReady]'s set: [peerId]'s, when it owes a declaration and this phone is ready toward it; else null. */
    private suspend fun owedReadySet(peerId: String): PeerSessions? {
        val set = setStore?.loadSet(peerId)?.set ?: return null
        return set.takeIf { (it.owedDeclaration != null || it.owesStateLoss) && pqPeer(peerId).kem != null }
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
        return ResetSeal.Sealed(resetEnvelope(sealed), reRooted = false, sentAt = now)
    }

    /**
     * A fresh initiation replacing [old]: the reset as it always was. Runs under the lock. Post-quantum (v4, contract §7)
     * whenever we are ready toward the peer ([kem]). Stamped in both `lastResetSentAt` and `lastUnreadableResetAt`, so every
     * reset starts our own 6 h undecryptable floor (the `CTL_PQ_ROOT` re-root, the one cause that didn't, is deleted: the
     * session-set contract §9).
     */
    @Suppress("LongParameterList") // the reset's inputs, the KEM prekey and whether the reset keeps eras
    private suspend fun reRoot(
        peerId: String,
        old: RatchetEngine.SessionState?,
        peerIkPub: ByteArray,
        peerSpk: RatchetEngine.PeerPrekey,
        plaintext: ByteArray,
        aad: ByteArray,
        now: Long,
        kem: RatchetEngine.PeerKemPrekey?,
        keepsEras: Boolean = false,
    ): ResetSeal {
        val ownIk = dhIdentityPriv() // outside the catch, as in sealDm
        val afterEpoch = reRootEpochFloor(peerId, old, keepsEras)
        val initiation =
            refusedAsNull(peerId) { engine.initiate(peerId, ownIk, peerIkPub, peerSpk, now, kem, afterEpoch) } ?: return ResetSeal.NoPrekey
        val session = reRootSession(initiation.session, old, now)
        val sealed =
            refusedAsNull(peerId) { engine.seal(session, plaintext, aad, peerSpk.pub, now, flags = RatchetHeader.FLAG_RESET) }
                ?: return ResetSeal.NoPrekey
        // Abandon our receive side along with the root. Before the root tag (ADR 2026-10.gcrd) a dead era's recv
        // epoch that survived here judged the peer's post-replacement frames of its number against a stale chain
        // index and dropped them as DUPLICATE, which drives no reset; now the tag keeps eras apart and this is
        // hygiene. A reset toward a post-quantum peer keeps them ([keepsEras], F1): the old root drains, and the peer's
        // frames in flight on it still read on their stored chains under its tag.
        if (!keepsEras) store.purgePeerRecvState(peerId)
        store.commitSend(sealed.session, initiation.epoch)
        afterReRoot(peerId, now, pq = initiation.session.rootIsPq)
        return ResetSeal.Sealed(resetEnvelope(sealed), reRooted = true, sentAt = now)
    }

    /**
     * The send epoch [reRoot] numbers past: 0 for a reset toward a classical peer, which restarts at 1 and abandons its era
     * (ADR 027); when [keepsEras] — a reset of any cause toward a peer whose profile carries `CAP_PQ` or whose key is pinned
     * (the stage 3 lab, F1) — the highest of the row's own and **every epoch we still hold**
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
     * Every reset starts our own 6 h undecryptable floor (`lastUnreadableResetAt`).
     */
    private fun reRootSession(
        initiated: RatchetEngine.SessionState,
        old: RatchetEngine.SessionState?,
        now: Long,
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
            lastUnreadableResetAt = now,
        )
    }

    /** [reRoot]'s in-memory bookkeeping once committed; [pq] counts the initiator's `pqRoots` (contract §10). */
    private fun afterReRoot(
        peerId: String,
        now: Long,
        pq: Boolean,
    ) {
        synchronized(lastResetSentAt) { lastResetSentAt[peerId] = now }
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

        /**
         * The user's on-demand reset toward a set peer in the keep set whose signed prekey is pinned, while this phone isn't
         * post-quantum ready toward it (the session-set contract §6, revision 38 as revision 179 reads it): the core got
         * nothing and owes nothing, and the caller holds the reset until it is (`InboundPipeline`'s held on-demand reset).
         */
        NOT_READY,

        /**
         * A lock's owed declaration toward a peer kept only through a roster, while the group-only budget is empty (the
         * session-set contract's revisions 189 and 190): it stays owed in the core. A caller holding a reset retries it on
         * the same bounded back-off a missing prekey's decline takes; the 60 s pass and any seal carrying an init mint it
         * once a token is free.
         */
        BUDGET_SPENT,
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
         * The session set's owed declaration (contract §6, revision 30): minted toward a set peer once this phone is ready
         * toward it, in a ctl-1 frame of its own, as our flagged v4 start. Declined toward a peer outside the set, and when
         * nothing is owed.
         */
        OWED_DECLARATION,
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
            /** The stamp it went out on ([TaggedSeal.sentAt]): the caller's envelope takes it as its `sentAt`. */
            val sentAt: Long,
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
     * is on the decrypt-failure hot path, not debug-only. For a peer in the session set it is the set's send-session view
     * ([viewUnderLock], contract §10 revisions 35 and 36), so every reader of the row (the quiet gates, the seed floor's
     * root, `confirmed`) reads the set.
     */
    suspend fun sessionFor(peerId: String): RatchetEngine.SessionState? = locked { viewUnderLock(peerId) }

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
            // §4: the era gates don't run for a pair in the set, 9wvr's retired base among them.
            if (inSetUnderLock(peerId)) return@locked null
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

    /** Debug-bridge ground truth for a set peer's own epochs, per session, with their supersession ([SessionSetStore]). */
    suspend fun debugSetLocalEpochs(peerId: String): List<SetLocalEpochInfo> = locked { setStore?.debugSetLocalEpochs(peerId).orEmpty() }

    /**
     * A set peer's sessions for the debug bridge's `RATCHET` dump (contract §12's view, no key material): each id (its first
     * 8 hex digits), kind, state and whether this phone started it, the send session first, then the standing and owed
     * declaration. Null for a peer outside the set.
     */
    suspend fun debugSet(peerId: String): String? =
        locked {
            val record = setStore?.loadSet(peerId) ?: return@locked null
            val set = record.set
            val send = SessionSet.viewSession(set, sendContext(peerId))
            val sessions =
                set.sessions.sortedBy { if (it.id == send) 0 else 1 }.joinToString(",") {
                    "${it.id.toString().take(DEBUG_ID_CHARS)}:${it.kind.name.first()}${it.state.name.first()}${if (it.ours) "o" else "p"}"
                }
            "sessions=[$sessions] dropped=${set.dropped.size} standing=${set.standing} owed=${set.owedDeclaration ?: "-"}"
        }

    /** Debug-bridge ground truth for `EPOCH_GONE`: which of our epoch privs for [peerId] actually survive. */
    suspend fun debugLocalEpochs(peerId: String): List<Pair<Int, Long>> =
        locked {
            // A set peer's epochs live per session ([debugSetLocalEpochs]); the classical table holds none of them after entry.
            if (inSetUnderLock(peerId)) {
                checkNotNull(setStore).debugSetLocalEpochs(peerId).map { it.epoch to it.createdAt }
            } else {
                store.debugLocalEpochs(peerId)
            }
        }

    /** Retention GC passthrough (wired into the existing sweep loops). */
    suspend fun sweep(now: Long) = locked { store.sweep(now) }

    /**
     * Drops every ratchet row held for [peerId] — the session and our epoch privs, their recv epochs and
     * skipped keys — and says whether there was a session to drop. Not a reset: nothing is sent, and the
     * next frame either way starts from nothing. Exists for the one peer id that can never be a peer, our
     * own: builds before 2026-09-13 opened a session with themselves off a self-pinned `peers` row, and
     * `PeerRepository.forgetSelf` takes the row but not the session behind it.
     *
     * The set snapshot ([setPeersNow]) drops the peer only after the commit, so a rollback never leaves it under-inclusive.
     * A `storeSet` for the same peer between that commit and the drop would take a live set peer out of the snapshot. That
     * is unreachable today: the only caller forgets our own id, and no set ever holds a session with ourselves. If a caller
     * ever forgets a real peer, drop it only when a per-peer counter that `storeSet` bumps is unchanged since the commit.
     */
    suspend fun forget(peerId: String): Boolean {
        var before: ScopeView? = null
        val had =
            locked {
                val state = store.session(peerId)
                // A set-only peer (no classical row) is cleared too: `deletePeer` takes the set's rows with the rest.
                val inSet = inSetUnderLock(peerId)
                before = scopeView(state)
                if (state != null || inSet) store.deletePeer(peerId)
                synchronized(confirmedAt) { confirmedAt.remove(peerId) }
                synchronized(replacedAt) { replacedAt.remove(peerId) }
                bumpRootGeneration(peerId)
                state != null || inSet
            }
        if (had) reportRootChange(peerId, before, after = null)
        // Out of the non-waiting snapshot only now, its deletion committed: a rollback must never leave it under-inclusive.
        if (had) setStore?.dropSetPeerNow(peerId)
        // A set peer's scopes came from its sessions ([setExport]), which the row's own view above can't show.
        if (had && before == null) rootChangesFlow.tryEmit(peerId)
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
     *
     * Everything above is the §7 row's. A set peer exports every held session with keys ([setExport]), in any state, and
     * only while [exportsSet] admits the peer (the session-set contract §11, revision 113): neither confirmation nor a
     * seal of ours decides it.
     */
    suspend fun exportedRoots(): List<ExportedRoots> {
        val (setRoots, candidates) =
            locked {
                // A set peer's scopes come from its sessions ([setExport]); every other peer's from its §7 row.
                val inSet = setStore?.setPeerIds().orEmpty().toSet()
                val setRoots =
                    inSet.mapNotNull { peerId ->
                        val record = checkNotNull(setStore).loadSet(peerId) ?: return@mapNotNull null
                        setExport(peerId, record, sendContext(peerId))
                    }
                val classicalRoots = store.sessionPeerIds().filter { it !in inSet }.mapNotNull { classicalExport(it) }
                setRoots to classicalRoots
            }
        val admitted = admittedSetPeers(setRoots.mapTo(HashSet()) { it.peerId })
        val quiet = candidates.filter { it.second }.mapTo(HashSet()) { it.first.peerId }
        val allowed = if (quiet.isEmpty()) emptySet() else exportsQuiet(quiet)
        return setRoots.filter { it.peerId in admitted } +
            candidates.mapNotNull { (roots, isQuiet) -> roots.takeIf { !isQuiet || it.peerId in allowed } }
    }

    /**
     * [exportedRoots]' entry for [peerId] alone, or null when it exports nothing: the same reads and the same gates
     * ([exportsSet] for a set peer, [exportsQuiet] for a never-sealed classical one), read after the lock and failing
     * closed as there. For a reader that asks about one peer, such as a unit move ([unitMoves]).
     */
    suspend fun exportOf(peerId: String): ExportedRoots? {
        val read =
            locked {
                val record = setStore?.loadSet(peerId)
                if (record != null) {
                    setExport(peerId, record, sendContext(peerId))?.let { it to ExportGate.SET }
                } else {
                    classicalExport(peerId)?.let { (roots, quiet) -> roots to if (quiet) ExportGate.QUIET else ExportGate.OPEN }
                }
            } ?: return null
        val (roots, gate) = read
        return when (gate) {
            ExportGate.SET -> roots.takeIf { peerId in admittedSetPeers(setOf(peerId)) }
            ExportGate.QUIET -> roots.takeIf { peerId in exportsQuiet(setOf(peerId)) }
            ExportGate.OPEN -> roots
        }
    }

    /** Which gate a peer's export answers to after the lock ([exportOf]). */
    private enum class ExportGate { SET, QUIET, OPEN }

    /** A classical peer's export off its §7 row, with whether it waits on [exportsQuiet] ([neverSealed]); under the lock. */
    private suspend fun classicalExport(peerId: String): Pair<ExportedRoots, Boolean>? {
        val state = store.session(peerId)?.takeIf { exports(it) } ?: return null
        val roots =
            ExportedRoots(
                peerId = peerId,
                pairwiseRoot = RatchetCrypto.exportRoot(state.root),
                prevPairwiseRoot = state.prevRoot?.let { RatchetCrypto.exportRoot(it) },
                prevRootExpiresAt = state.prevRootExpiresAt,
                pendingResetInit = pendingResetInit(state),
            )
        return roots to neverSealed(state)
    }

    /** Of [peerIds], the set peers [exportsSet] admits (revision 113); a read that fails admits none. Outside the lock. */
    private suspend fun admittedSetPeers(peerIds: Set<String>): Set<String> =
        if (peerIds.isEmpty()) emptySet() else runCatchingUnlessCancelled { exportsSet(peerIds) }.getOrDefault(emptySet())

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
            // Never a set peer's frozen §7 row: its declarations export through [setExport] (contract §10, revision 35).
            val inSet = setStore?.setPeerIds().orEmpty().toSet()
            store.sessionPeerIds().filter { it !in inSet }.mapNotNull { peerId ->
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
        /**
         * A set peer's scopes, one per held session with keys, in add order ([setExport]); empty for a classical peer,
         * whose scopes are [pairwiseRoot] and the drain slot.
         */
        val sessions: List<SessionScope> = emptyList(),
        /**
         * Whether a confirmed session is behind this export. A classical peer's is, but for our unanswered reset; a set
         * peer's when any held session is confirmed, so not while we hold only our own pending start. Read over
         * [exportedRoots]' list, `confirmed` is not "every confirmed session": a peer the export gate leaves out
         * ([exportsQuiet], [exportsSet]) is missing from the list, so a consumer that means "a seal to this peer carries
         * no init" sees fewer peers than hold one. Every consumer today wants that (the fan-out, the anchors, the scope
         * config's DM peers); one that needs every confirmed session reads `sessionFor(peer).confirmed`.
         */
        val confirmed: Boolean = pendingResetInit == null,
        /**
         * The root this peer's dgj2 restore anchor names (ADR 2026-11.dgj2): [pairwiseRoot] for a classical peer. A set
         * peer's is [setExport]'s: null while our standing holds, which leaves the stored row as it is.
         */
        val restoreAnchorRoot: ByteArray? = pairwiseRoot,
        /**
         * A set peer's dgj2 row for when none is stored (revision 162), written unarmed and never over a stored row: the
         * first live session as if no standing held, else the declared session, else our own unconfirmed start. Null for a
         * classical peer.
         */
        val seedAnchorRoot: ByteArray? = null,
    )

    /**
     * One held session's scope ([ExportedRoots.sessions]): its [RatchetCrypto.exportRoot], its [RatchetCrypto.rootTag]
     * (what a held re-seal is tagged with), and its place in the peer's relay unit ([RelayUnitRule], the anchor 0), null
     * outside it. Equal by content.
     */
    class SessionScope(
        val exportRoot: ByteArray,
        val rootTag: Long,
        val unitIndex: Int?,
    ) {
        override fun equals(other: Any?): Boolean =
            other is SessionScope && exportRoot.contentEquals(other.exportRoot) && rootTag == other.rootTag && unitIndex == other.unitIndex

        override fun hashCode(): Int = (exportRoot.contentHashCode() * HASH_PRIME + rootTag.hashCode()) * HASH_PRIME + (unitIndex ?: -1)

        private companion object {
            const val HASH_PRIME = 31
        }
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

        /** Pending [setEffects] a slow collector may lag by: a newer one is then dropped and counted, and the 60 s pass runs it. */
        private const val SET_EFFECTS_BUFFER = 64

        /** Pending [declaredLosses] a slow collector may lag by before the oldest is dropped: a declaration is rare. */
        private const val DECLARED_LOSSES_BUFFER = 16

        /**
         * pqxdh revision 16's group-only budget ([groupOnlyBudget]): lock declarations minted in an hour toward peers kept
         * only through a group, all of them together.
         */
        const val GROUP_ONLY_RESETS_PER_HOUR = 4

        /** [resealRetries]' first back-off after a failed re-seal run, doubling per failure up to [RESEAL_RETRY_MAX_MS]. */
        const val RESEAL_RETRY_MS = 60_000L

        /** [resealRetries]' longest back-off: the 6 h floor's length. */
        const val RESEAL_RETRY_MAX_MS = 6 * 60 * 60_000L

        /** Doublings past which the shift would overshoot [RESEAL_RETRY_MAX_MS] anyway. */
        const val RESEAL_RETRY_SHIFT_MAX = 10

        /** Hex digits of a set session id in [debugSet]'s line: enough to tell a peer's four apart. */
        private const val DEBUG_ID_CHARS = 8
    }
}
