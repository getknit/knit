package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.runCatchingUnlessCancelled
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The copy count (the session-set contract §11, revisions 112, 113, 117, 119 and 120): how many of a peer's DM scopes on
 * one relay a frame or an attachment of ours goes into, counted per relay and never by a clock.
 *
 * A pair in the set holds a scope per session, and every own frame goes into every one of them (revision 100), so a peer
 * that adds a session each minute would otherwise buy a full refill per add: our frames, its own frames we custody, and
 * every attachment again. Counted instead, a frame's cost on a relay is bounded however fast the scopes churn.
 *
 * Per **counting key** on one relay ([key], [attachmentKey]):
 * - **Places** are the distinct scope ids that took it: at most [MAX_PLACES] for our own frames and attachments, and
 *   [PEER_FRAME_PLACES] for a frame of the scope's peer, which goes into the peer's unit anchor alone ([peerFrame]).
 * - **Pushes** count the blobs we put there: a new scope, or a new signature (a re-seal) into a counted one, spends one;
 *   at most [MAX_PUSHES]. A re-push of a blob already counted ([Entry.taken]) is free, so a spool that evicted it is
 *   refilled without spending anything; but for one the memo of what the relay was sent evicted at its cap, which
 *   spends a push ([mayPush]'s `free`, [onPushed]'s `spend`).
 * - Only an `ok` ([onPushed]) or a listing that holds the blob ([onListed]) spends; a refused push spends nothing.
 * - **Refunds** ([refund]): a §6 re-seal run toward the peer that a heard loss, our own confirmed declaration or the 48 h
 *   retry started (revision 127) zeroes the pushes of every entry kept for that peer, at most once per peer per
 *   [REFUND_FLOOR_MS]. A heard loss (revision 120) and our own confirmed declaration (revision 163) also owe one place
 *   beyond the cap, for the named session's scope only — the loss's new session, or the declared session the peer
 *   adopted, the one scope of ours it reads — granted once that scope exists ([owedPlace], [grantPlace]) and dropped with
 *   the floor. The run names that session's root tag; one floor covers both causes, so a peer buys no more than one
 *   place per floor whichever cause took it.
 * - **A run inside the floor** (revisions 196 to 198 and 201): it takes no refund, but it opens a floor debt ([openDebt])
 *   naming its owed session. While that floor runs, every re-seal toward the peer sealed under the owed session is
 *   recorded at seal time, its id and signature, whatever path sealed it: the run, a quota-held or re-stamped batch, a
 *   second pass, the start pass after a restart ([recordReseals]). Only the recorded ids' entries take the owed session's
 *   scope as their freed place ([grantOwed]), and a recorded copy, held or carried by custody, may take one push past
 *   [MAX_PUSHES] into it, once per owed session (revision 204, [mayPush]'s `sigHex`). Each floored run that reaches an
 *   entry counts one of its [MAX_FLOOR_GRANTS] grants per floor, whether its scope was new to the entry or already an
 *   ordinary place, and past them a floored run grants neither a place nor a push, so `pushes` reads 12 at most within a
 *   floor (revisions 205 and 208). An original never matches. Two
 *   losses within 6 h otherwise left the second run's re-seal no place and no push on a relay where the first spent them,
 *   and the DM stranded there; a DM past custody's day, whose re-seal custody carries, needs the push as well as the
 *   place. While the floor runs the place is kept for a recorded copy, so the original, which custody serves into every
 *   scope, can't take it first.
 * - **Bounds**: per-peer buckets, as custody keeps them (ADR 2026-10.7mqm). Past [maxEntries] the soonest-ending entry of
 *   the peer holding the most goes, and no peer holds more than an eighth of it, so one contact's flood never evicts
 *   another's counts.
 *
 * An entry lasts as long as the frame may be pushed again, re-seals included: until the latest counted copy's
 * `sentAt` plus its scope's TTL, past which no scope takes that signature (C-9.2-1). Kept across a restart in
 * [SpoolCopyLedger], so a process death doesn't reset a frame's count; the refund floor too.
 *
 * The keys: a DM, a ✓✓ or an init counts per (relay, frame id), across signatures (revision 113). A frame that names no
 * recipient, our profile or our `pqkeys` wrapper, is one id sent into every peer's scopes, so it counts per (relay, frame
 * id, scope's peer) (revision 119). An attachment counts per (relay, peer, hash). Only DM-form scopes are counted: a group
 * scope and a commons are one scope each and never fan out.
 *
 * Thread-safe: every worker reads and writes it.
 */
class SpoolCopies(
    private val ledger: SpoolCopyLedger = SpoolCopyLedger.None,
    private val log: (String) -> Unit = {},
    private val maxEntries: Int = MAX_ENTRIES,
) {
    /** One counting key on one relay. Mutable, guarded by [SpoolCopies]' monitor. */
    private class Entry(
        val peerId: String,
        val places: LinkedHashSet<String>,
        // The blob ids (hex) counted here, ours pushed or listed: a re-push of one is free. Bounded oldest first.
        val taken: LinkedHashSet<String>,
        var pushes: Int,
        // A scope granted one place beyond the cap by a heard loss ([grantPlace]), until it is spent.
        var bonus: String?,
        var expiresAt: Long,
        // This floor's floored-run grants (revisions 204, 205 and 208): the owed scopes a floor debt's grant reached
        // ([grantDebt]), one per floored run whether the scope was new to the entry or an ordinary place, and those of them
        // that spent their push past the cap ([pastCapFor]), at most [MAX_FLOOR_GRANTS]; a refund clears both.
        val floorPlaces: LinkedHashSet<String> = LinkedHashSet(),
        val floorPushes: LinkedHashSet<String> = LinkedHashSet(),
    )

    private val entries = HashMap<Pair<String, String>, Entry>()

    // The same keys by peer: the buckets the bound evicts from.
    private val byPeer = HashMap<String, LinkedHashSet<Pair<String, String>>>()
    private val refunded = HashMap<String, SpoolCopyLedger.Refund>()

    // Each peer's floor debt from a run inside its refund floor ([openDebt]): the session it names and the DMs it re-sealed.
    private val debts = HashMap<String, SpoolCopyLedger.Debt>()
    private val debtsDirty = LinkedHashSet<String>()
    private val debtsGone = LinkedHashSet<String>()
    private val dirty = LinkedHashSet<Pair<String, String>>()
    private val gone = LinkedHashSet<Pair<String, String>>()
    private val refundsDirty = LinkedHashSet<String>()
    private val refundsGone = LinkedHashSet<String>()
    private val perPeer = maxOf(1, maxEntries / PEER_SHARE)

    private val loadLock = Mutex()

    @Volatile
    private var loaded = false

    /** Reads [ledger] once per process, before the first round counts anything. A store that fails reads as empty. */
    suspend fun load(now: Long) {
        if (loaded) return
        loadLock.withLock {
            if (loaded) return
            val stored = runCatchingUnlessCancelled { ledger.load(now) }.getOrElse { SpoolCopyLedger.Stored(emptyList(), emptyMap()) }
            synchronized(this) {
                for (row in stored.rows) {
                    val key = row.spoolKey to row.countKey
                    if (key in entries) continue
                    put(
                        key,
                        Entry(
                            row.peerId,
                            LinkedHashSet(row.places),
                            LinkedHashSet(row.taken),
                            row.pushes,
                            row.bonus,
                            row.expiresAt,
                            // Clamped at the floor's grants (revision 206), whatever a store held.
                            LinkedHashSet(row.floorPlaces.take(MAX_FLOOR_GRANTS)),
                            LinkedHashSet(row.floorPushes.take(MAX_FLOOR_GRANTS)),
                        ),
                    )
                }
                stored.refunds.forEach { (peer, refund) -> refunded.merge(peer, refund) { a, b -> if (a.at >= b.at) a else b } }
                stored.debts.forEach { (peer, debt) -> debts.merge(peer, debt) { a, b -> if (a.at >= b.at) a else b } }
            }
            loaded = true
        }
    }

    /**
     * Whether [blobHex], a copy of the frame counted under [countKey], may be pushed into [scopeHex] on [spoolKey]: counted
     * there already (free), or both a place and a push are left. [peerFrame] counts it as the scope's peer's own frame,
     * whose one place goes to the peer's unit anchor (the caller checks the anchor).
     */
    @Synchronized
    fun mayPush(
        spoolKey: String,
        countKey: String,
        scopeHex: String,
        blobHex: String,
        peerFrame: Boolean = false,
        countPushes: Boolean = true,
        // Whether a re-push of a blob already counted is free: false once the memo of what the relay was sent evicted it at
        // its cap, when it spends a push like any other.
        free: Boolean = true,
        // A copy that spends no place ([ScopeCopyCount]'s pair-scope copy, revision 166, or restore-anchor declaration, revision
        // 155): pushes still count.
        placeFree: Boolean = false,
        // The copy's frame signature, hex: one the floor debt recorded for [countKey], held or carried by custody, takes the
        // debt's place and its one push past the cap ([pastCapFor], revision 201). An original's never matches.
        sigHex: String? = null,
    ): Boolean {
        val entry = entries[spoolKey to countKey] ?: return true
        // The hard bound (revision 208): nothing that spends a push once the entry reads [MAX_PUSHES] plus the floor's grants,
        // whatever else holds. A push admitted below the cap but counted after another took the 8th lands past it outside
        // the floor's grants, unmarked, and the floor's pushes would then read 13. A free re-push spends nothing, so it stays.
        val spends = countPushes && !(blobHex in entry.taken && free)
        if (spends && entry.pushes >= MAX_PUSHES + MAX_FLOOR_GRANTS) return false
        if (blobHex in entry.taken) return free || !countPushes || entry.pushes < MAX_PUSHES
        if (countPushes && entry.pushes >= MAX_PUSHES) return !placeFree && pastCapFor(entry, countKey, scopeHex, sigHex)
        if (placeFree) return true
        // A standing floor debt's place is kept for a recorded copy.
        if (keptForRecorded(entry, countKey, scopeHex)) return recorded(entry, countKey, sigHex)
        return placeFor(entry, scopeHex, peerFrame)
    }

    /** Whether [sigHex] is a re-seal of [countKey] the peer's floor debt recorded (revision 201). An original's never is. */
    private fun recorded(
        entry: Entry,
        countKey: String,
        sigHex: String?,
    ): Boolean = sigHex != null && debts[entry.peerId]?.resealed?.get(countKey)?.contains(sigHex) == true

    /**
     * Whether [entry]'s unspent freed place in [scopeHex] is a standing floor debt's, kept for a recorded copy until the floor
     * ends: the original, which custody still serves into every scope (revision 101) and which the peer can't open after its
     * loss, would otherwise take it first and leave the re-seal a counted scope at 8 pushes, refused (`ResealCopyCountLabTest`).
     * Only a bonus a floor grant set ([grantDebt], [Entry.floorPlaces]) is kept, never a refund's place, even when the debt
     * names the refund's session (revision 206): a refund grants every entry, a profile's and a `pqkeys` wrapper's included,
     * and keyed on the debt alone those could be held back for up to 6 h.
     */
    private fun keptForRecorded(
        entry: Entry,
        countKey: String,
        scopeHex: String,
    ): Boolean {
        if (scopeHex != entry.bonus || scopeHex in entry.places || scopeHex !in entry.floorPlaces) return false
        val debt = debts[entry.peerId] ?: return false
        return debt.grantedScope == scopeHex && countKey in debt.resealed
    }

    /**
     * Whether [entry] may take a push past [MAX_PUSHES] into [scopeHex] (revisions 196 to 198, 201 to 205 and 208): at or past
     * the cap, while a floor debt's floor runs, for a copy whose [sigHex] the debt recorded for [countKey], held or carried
     * by custody, into the debt's granted scope once that grant reached the entry ([Entry.floorPlaces]), however the entry
     * holds it: its unspent bonus ([keptForRecorded]), or an ordinary place a copy took first (fewer than [MAX_PLACES]
     * scopes, the usual case; an unrecorded copy, an older re-seal under a session the peer lost, took the owed scope before
     * the run was judged, revision 203). Once per owed session (revision 204): an earlier floored run's re-seal spent the
     * one push in its own session's scope and left the newest session's, the one the peer reads, refused. A floored run past
     * the floor's [MAX_FLOOR_GRANTS] grants reached no entry (revision 208), so its scope takes no push past the count even
     * as an ordinary place, `pushes` reads 12 at most within a floor, and the DM waits for the floor's end. It spends no
     * extra place, lapses with the floor, and the place stays; a refund clears the count ([refund]).
     */
    private fun pastCapFor(
        entry: Entry,
        countKey: String,
        scopeHex: String,
        sigHex: String?,
    ): Boolean {
        if (entry.pushes < MAX_PUSHES || !recorded(entry, countKey, sigHex)) return false
        if (scopeHex in entry.floorPushes || entry.floorPushes.size >= MAX_FLOOR_GRANTS) return false
        // Only a scope a floored run's grant reached this floor: past the floor's grants, none did (revision 208).
        if (debts[entry.peerId]?.grantedScope != scopeHex || scopeHex !in entry.floorPlaces) return false
        // However the entry holds it (revision 203): an ordinary place, or its bonus, a floor grant's or a refund's.
        return scopeHex in entry.places || scopeHex == entry.bonus
    }

    /**
     * Whether [blobHex] is already counted under [countKey] on [spoolKey], in any scope: its re-push is free (a blob id names
     * one scope).
     */
    @Synchronized
    fun isCounted(
        spoolKey: String,
        countKey: String,
        blobHex: String,
    ): Boolean = entries[spoolKey to countKey]?.taken?.contains(blobHex) == true

    /**
     * [spoolKey] answered `ok` to our push of [blobHex] into [scopeHex]: a new scope spends a place, a new blob a push.
     * [expiresAt] is the copy's start (`ScopeCopyCount.startOf`) plus the scope's TTL. Nothing for a blob already counted.
     */
    @Suppress("LongParameterList") // the count's key, the copy and its life: one call per push
    @Synchronized
    fun onPushed(
        spoolKey: String,
        countKey: String,
        peerId: String,
        scopeHex: String,
        blobHex: String,
        expiresAt: Long,
        countPushes: Boolean = true,
        // A re-push of a counted blob that wasn't free ([mayPush]'s `free`): it spends a push.
        spend: Boolean = false,
        // As [mayPush]'s: the copy takes no place, though it spends its push.
        placeFree: Boolean = false,
    ) {
        val key = spoolKey to countKey
        val entry = entries[key] ?: Entry(peerId, LinkedHashSet(), LinkedHashSet(), 0, null, expiresAt).also { put(key, it) }
        if (blobHex in entry.taken) {
            if (spend && countPushes) {
                entry.pushes = minOf(entry.pushes + 1, MAX_PUSHES + MAX_FLOOR_GRANTS)
                touched(key)
            }
            return
        }
        take(entry, scopeHex.takeUnless { placeFree }, blobHex, expiresAt)
        // A counted push past the cap is the owed scope's one for this floor ([pastCapFor], revision 204), clamped at the
        // floor's grants (revision 206), and only in a scope a floor grant reached, so the spent never outnumber the granted.
        val pastCap = countPushes && !placeFree && entry.pushes >= MAX_PUSHES
        if (pastCap && scopeHex in entry.floorPlaces && entry.floorPushes.size < MAX_FLOOR_GRANTS) entry.floorPushes += scopeHex
        // Saturated where it is counted too, so two pushes admitted together can't count past the hard bound ([mayPush]).
        if (countPushes) entry.pushes = minOf(entry.pushes + 1, MAX_PUSHES + MAX_FLOOR_GRANTS)
        if (entry.pushes > MAX_PUSHES) log("copy count: ${peerId.take(LOG_PEER_CHARS)} took its one push past the cap (revision 196)")
        touched(key)
    }

    /**
     * A listing on [spoolKey] holds [blobHex], a copy of ours under [countKey], in [scopeHex]: counted there if it is
     * already, or a place is left for a new scope (a listing spends a place, never a push). True when it is counted now;
     * false when the scope has no place, so the copy stays outside this scope's count (the caller accounts it).
     */
    @Suppress("LongParameterList") // as [onPushed]
    @Synchronized
    fun onListed(
        spoolKey: String,
        countKey: String,
        peerId: String,
        scopeHex: String,
        blobHex: String,
        expiresAt: Long,
        peerFrame: Boolean = false,
        // As [mayPush]'s: the copy takes no place.
        placeFree: Boolean = false,
    ): Boolean {
        val key = spoolKey to countKey
        val existing = entries[key]
        if (existing != null && blobHex in existing.taken) return true
        if (existing != null && !placeFree && !placeFor(existing, scopeHex, peerFrame)) return false
        // A listed copy we can't tell for a recorded re-seal doesn't take a standing floor debt's place.
        if (existing != null && !placeFree && keptForRecorded(existing, countKey, scopeHex)) return false
        val entry = existing ?: Entry(peerId, LinkedHashSet(), LinkedHashSet(), 0, null, expiresAt).also { put(key, it) }
        take(entry, scopeHex.takeUnless { placeFree }, blobHex, expiresAt)
        touched(key)
        return true
    }

    /**
     * A §6 re-seal run toward [peerId] began at [now], started by one of revision 127's causes: every entry kept for that
     * peer, on every relay, has its pushes refunded, so the run's new copies have somewhere to go. At most once per peer
     * per [REFUND_FLOOR_MS], or a contact forcing a loss a minute would reset the count with each. A heard loss names its
     * new session's root tag ([lossSessionTag]), and our own confirmed declaration the declared session's (revision 163):
     * one place beyond the cap is owed to that session's scope ([owedPlace]).
     * True when it refunded.
     */
    @Synchronized
    fun refund(
        peerId: String,
        now: Long,
        lossSessionTag: Long? = null,
    ): Boolean {
        val last = refunded[peerId]
        if (last != null && !floorEnded(last.at, now)) return false
        refunded[peerId] = SpoolCopyLedger.Refund(now, lossSessionTag)
        refundsDirty += peerId
        refundsGone -= peerId
        // A new floor: the last one's debt ended with it.
        dropDebt(peerId)
        for (key in byPeer[peerId].orEmpty()) {
            val entry = entries[key] ?: continue
            // A new floor: its floored-run grants start again (revision 205).
            if (entry.pushes > 0 || entry.floorPlaces.isNotEmpty() || entry.floorPushes.isNotEmpty()) {
                entry.pushes = 0
                entry.floorPlaces.clear()
                entry.floorPushes.clear()
                dirty += key
            }
        }
        return true
    }

    /**
     * Whether [peerId]'s last refund's floor has ended by [now], or none stands (an ended floor's stamp is dropped by
     * [expire]): a pending refund cause would refund now (revision 207).
     */
    @Synchronized
    fun refundFloorEnded(
        peerId: String,
        now: Long,
    ): Boolean = refunded[peerId]?.let { floorEnded(it.at, now) } ?: true

    /** The root tag of the session a heard loss's refund still owes [peerId] a place for, or null. */
    @Synchronized
    fun owedPlace(peerId: String): Long? = refunded[peerId]?.owedTag

    /**
     * The owed place (revision 120) is granted: every entry kept for [peerId] may take [scopeHex], the new session's scope
     * the caller found for [owedPlace]'s tag, as one place beyond the cap. A wiped peer reads only that scope. Clears the
     * debt, persisted with the floor.
     */
    @Synchronized
    fun grantPlace(
        peerId: String,
        scopeHex: String,
    ) {
        val refund = refunded[peerId]
        if (refund?.owedTag != null) {
            refunded[peerId] = refund.copy(owedTag = null)
            refundsDirty += peerId
        }
        // Only an entry whose bonus a floor grant set this floor keeps it (revisions 206 and 208): its session is the newer
        // one, the one the peer reads, and a late refund scope neither overwrites it nor costs a second of the floor's grants.
        // An entry the debt recorded that no floor grant has reached yet (its session's scope not in the table) takes the
        // refund's place as any entry does.
        for (key in byPeer[peerId].orEmpty()) {
            val entry = entries[key] ?: continue
            if (entry.bonus?.let { it in entry.floorPlaces } != true && scopeHex !in entry.places) {
                entry.bonus = scopeHex
                dirty += key
            }
        }
    }

    /**
     * A §6 run toward [peerId] whose cause names [sessionTag] began inside the peer's refund floor (revisions 196 to 198 and
     * 201): it takes no refund, and opens the floor's debt instead, naming that owed session and keeping the last refund's
     * `at`, and no run stamp. Every re-seal sealed under the owed session while the floor runs is recorded at seal time
     * ([recordReseals]), and only those entries take that session's scope as their freed place ([grantOwed]). A newer
     * run owing another session replaces the debt, its records with it, and one owing the same session keeps both; the debt
     * ends with the floor ([expire]).
     * Nothing without a running floor, nor for a run that names no session (the 48 h retry, which re-seals nothing here).
     * True when it opened one.
     */
    @Synchronized
    fun openDebt(
        peerId: String,
        sessionTag: Long?,
        now: Long,
    ): Boolean {
        val floor = refunded[peerId] ?: return false
        if (sessionTag == null || floorEnded(floor.at, now)) return false
        // A later floored run owing the same session keeps the debt and what it recorded; only another session replaces it.
        if (debts[peerId]?.let { it.tag == sessionTag && it.at == floor.at } == true) return true
        debts[peerId] = SpoolCopyLedger.Debt(floor.at, sessionTag, emptyMap(), null)
        debtsDirty += peerId
        debtsGone -= peerId
        return true
    }

    /**
     * Records [resealed], re-seals of DMs to [peerId] just sealed, in the peer's floor debt at seal time (revision 201):
     * each one sealed under the debt's owed session, whatever path sealed it (the run, a quota-held or re-stamped batch, a
     * second pass, a straggler, the start pass after a restart); a v1 fallback or another session's seal never is. Their
     * entries take the debt's place, and a copy whose signature is recorded, held or carried by custody (a DM past
     * custody's day), may take the push past the cap. Nothing while no debt stands, or once its floor has ended. The cap
     * counts distinct DMs, never (DM, signature) pairs, so a backlog's run and its second pass take one slot per DM: at most
     * [MAX_DEBT_IDS] per peer. Once that many are recorded a new DM is refused and nothing is evicted (revision 208), so a
     * DM past the cap doesn't qualify (revision 206) and those recorded keep their place and push; a DM already recorded
     * still takes each new signature, keeping its newest [MAX_DEBT_SIGS], the oldest evicted.
     */
    @Synchronized
    fun recordReseals(
        peerId: String,
        resealed: Collection<Record>,
        now: Long,
    ) {
        val debt = debts[peerId] ?: return
        val under = resealed.filter { it.sessionTag == debt.tag }
        if (floorEnded(debt.at, now) || under.isEmpty()) return
        val next = LinkedHashMap<String, Set<String>>(debt.resealed)
        var refused = 0
        for ((countKey, sigHex) in under) {
            val held = next[countKey]
            if (held == null && next.size >= MAX_DEBT_IDS) {
                refused++
                continue
            }
            val sigs = LinkedHashSet(held.orEmpty()).apply { add(sigHex) }
            while (sigs.size > MAX_DEBT_SIGS) sigs.remove(sigs.first())
            next[countKey] = sigs
        }
        if (refused > 0) log("copy count: ${peerId.take(LOG_PEER_CHARS)}'s floor debt is full, $refused new DMs unrecorded (revision 208)")
        if (next == debt.resealed) return
        debts[peerId] = debt.copy(resealed = next)
        debtsDirty += peerId
    }

    /** The re-seals [peerId]'s floor debt records, signatures (hex) by counting key, oldest recorded first; for the tests. */
    @Synchronized
    fun debtRecords(peerId: String): Map<String, Set<String>> = debts[peerId]?.resealed.orEmpty()

    /** The session [peerId]'s floor debt names, or null; for the tests. */
    @Synchronized
    fun debtTag(peerId: String): Long? = debts[peerId]?.tag

    /**
     * The floor debt's place (revision 198) is granted: each entry of an id [debt] recorded may take [scopeHex], the debt's
     * session's scope, as its freed place, replacing one not yet taken (revision 165). No other entry gains one. Recorded
     * as the debt's granted scope, which the push past the cap reads ([pastCapFor]). One grant per owed session, at most
     * [MAX_FLOOR_GRANTS] per entry per floor (revisions 205 and 208), counted whether the scope was new to the entry or
     * already an ordinary place, so a floor's places read 4 beyond the refund's at most; an entry past them gains neither a
     * place nor a push, and its DM waits for the floor's end. The grant names the scope as the entry's bonus even when the
     * entry holds it, as a newer grant replaces one not yet taken (revision 165).
     */
    private fun grantDebt(
        peerId: String,
        debt: SpoolCopyLedger.Debt,
        scopeHex: String,
    ) {
        if (debt.grantedScope != scopeHex) {
            debts[peerId] = debt.copy(grantedScope = scopeHex)
            debtsDirty += peerId
        }
        for (key in byPeer[peerId].orEmpty().filter { it.second in debt.resealed }) {
            val entry = entries[key]
            if (entry != null && floorPlaceFor(entry, scopeHex)) {
                entry.bonus = scopeHex
                entry.floorPlaces += scopeHex
                dirty += key
            }
        }
    }

    /**
     * Whether any entry kept for [peerId] has taken the floor's [MAX_FLOOR_GRANTS] grants (revisions 205 and 208): a floored
     * run then grants it neither a place nor a push, and its cause stays pending until the floor ends (revision 206). Its
     * pushes past the count are among its grants ([onPushed]), so the grants alone tell.
     */
    @Synchronized
    fun floorCapped(peerId: String): Boolean =
        byPeer[peerId].orEmpty().any { key -> entries[key]?.let { it.floorPlaces.size >= MAX_FLOOR_GRANTS } == true }

    /**
     * Whether a floored run's debt may grant [entry] [scopeHex] (revisions 205 and 208): one grant per owed session and at
     * most [MAX_FLOOR_GRANTS] this floor, whether the entry holds the scope as an ordinary place or not. Not a scope that is
     * already the entry's unspent bonus from a refund's grant: that place is the refund's, kept ordinary (revision 206).
     */
    private fun floorPlaceFor(
        entry: Entry,
        scopeHex: String,
    ): Boolean {
        if (entry.bonus == scopeHex && scopeHex !in entry.places) return false
        return scopeHex !in entry.floorPlaces && entry.floorPlaces.size < MAX_FLOOR_GRANTS
    }

    private fun dropDebt(peerId: String) {
        if (debts.remove(peerId) == null) return
        debtsDirty -= peerId
        debtsGone += peerId
    }

    /**
     * Whether a refund stamped [at] has ended its floor by [now]: 6 h have passed since the stamp, or the stamp lies more than
     * `MAX_FUTURE_SKEW_MS` ahead, stamped by a clock since stepped back (§11, under revision 164), as revision 134 reads a
     * stamp ahead. The one test for both a new [refund] and an owed place's end ([expire]); a stamp inside the skew bound
     * ahead still holds the floor, so a small clock correction lets no refund through early.
     */
    private fun floorEnded(
        at: Long,
        now: Long,
    ): Boolean = now - at >= REFUND_FLOOR_MS || at - now > Protocol.MAX_FUTURE_SKEW_MS

    /** [load], then [expire]: the start of each table derivation. */
    suspend fun loadAndExpire(now: Long) {
        load(now)
        expire(now)
    }

    /** One re-seal for [recordReseals]: its counting key, its frame signature (hex) and the root tag it was sealed under. */
    data class Record(
        val countKey: String,
        val sigHex: String,
        val sessionTag: Long,
    )

    /** How a re-seal run's refund came out ([judgeRun]): still pending, final with nothing refunded, or refunded. */
    enum class RunOutcome { PENDING, FINAL, REFUNDED }

    /**
     * A re-seal run's refund for [peerId] judged against the derived [table] ([ScopeSync.onResealRun]): lapsed
     * (revision 133, [lapsed]) is final; a peer the table holds no DM scope for is final for a stranger or a peer in
     * `blockedNodeIds`, and pending for a set peer ([held] non-null), which may be missing for now; inside the floor is
     * final, but pending once an entry took the floor's grants ([floorCapped], revisions 206 and 208), so the floor's end
     * refunds it; else [refundRun] refunded it. Nothing here clears a pending cause: the caller settles it only on a final outcome.
     */
    suspend fun judgeRun(
        peerId: String,
        lossSessionTag: Long?,
        recordedAt: Long?,
        now: Long,
        table: List<Scope>,
        held: suspend () -> Set<Long>?,
    ): RunOutcome {
        val peer = peerId.take(LOG_PEER_CHARS)
        return when {
            lapsed(now, recordedAt, lossSessionTag, held) -> {
                RunOutcome.FINAL.also { log("copy count: refund for $peer lapsed") }
            }

            table.none { it.peerId == peerId && !it.pair && it.commonsId == null } -> {
                if (runCatchingUnlessCancelled { held() }.getOrElse { emptySet() } == null) RunOutcome.FINAL else RunOutcome.PENDING
            }

            !refundRun(peerId, now, lossSessionTag, table) -> {
                log("copy count: no refund for $peer, inside its floor")
                if (openDebt(
                        peerId,
                        lossSessionTag,
                        now,
                    )
                ) {
                    log("copy count: $peer's run inside its floor owes its re-seals a place (revision 198)")
                }
                grantOwedAndFlush(table)
                // Revision 206: a run past the floor's grants stays pending, so the floor's end refunds it as any cause.
                if (floorCapped(peerId)) {
                    log("copy count: $peer's run inside its floor is past the floor's grants: its refund stays pending (revision 206)")
                    RunOutcome.PENDING
                } else {
                    RunOutcome.FINAL
                }
            }

            else -> {
                RunOutcome.REFUNDED
            }
        }
    }

    /**
     * A refunding run's whole step for [peerId] ([ScopeSync.onResealRun]): [refund], then each owed place [table] can grant,
     * written at once. False, with nothing changed, inside the peer's floor.
     */
    suspend fun refundRun(
        peerId: String,
        now: Long,
        lossSessionTag: Long?,
        table: List<Scope>,
    ): Boolean {
        load(now)
        if (!refund(peerId, now, lossSessionTag)) return false
        grantOwedAndFlush(table)
        return true
    }

    /** [grantOwed] over [table], then [flush]. */
    suspend fun grantOwedAndFlush(table: List<Scope>) {
        grantOwed(table)
        flush()
    }

    /**
     * Grants each place a heard loss's refund owes (revision 120) whose session's scope [table] now holds: only that scope,
     * and only once it exists. One still waiting stays owed until its floor ends ([expire]). A floor debt's place
     * (revision 198) the same way, to its recorded entries alone, again at each derivation for an entry made since.
     */
    @Synchronized
    fun grantOwed(table: List<Scope>) {
        for (scope in table) {
            val peer = scope.peerId
            val tag = scope.sessionTag
            if (peer == null || tag == null) continue
            if (owedPlace(peer) == tag) grantPlace(peer, scope.idHex)
            // A floor debt's place (revision 198): only to the entries of the DMs its run re-sealed.
            debts[peer]?.takeIf { it.tag == tag && ScopeCopyCount.peerOf(scope) != null }?.let { grantDebt(peer, it, scope.idHex) }
        }
    }

    /**
     * Drops every entry whose life ended by [now], and every refund past its floor, its owed place with it. An entry whose end
     * lies further ahead of [now] than a copy's life can reach ([ENTRY_LIFE_BOUND_MS]) goes too (revision 164): its copies
     * were stamped by a clock since stepped back, so it gives its count no age, as revision 134 reads a stamp that is ahead.
     * Kept, it would refuse a re-seal new scopes for days on copies the relay already dropped; dropped, a step back costs at
     * most one fresh count.
     */
    @Synchronized
    fun expire(now: Long) {
        entries.filterValues { it.expiresAt <= now || it.expiresAt - now > ENTRY_LIFE_BOUND_MS }.keys.forEach(::drop)
        val lapsed = refunded.filterValues { floorEnded(it.at, now) }.keys
        lapsed.forEach {
            refunded.remove(it)
            refundsDirty -= it
            refundsGone += it
        }
        // A floor debt lapses with its floor (revision 141's reading): the push past the cap with it, never the place granted.
        debts.filterValues { floorEnded(it.at, now) }.keys.forEach(::dropDebt)
    }

    /** The places [countKey] has spent on [spoolKey]; for the tests. */
    @Synchronized
    fun places(
        spoolKey: String,
        countKey: String,
    ): Set<String> = entries[spoolKey to countKey]?.places?.toSet().orEmpty()

    /** How many pushes [countKey] has spent on [spoolKey]; for the tests. */
    @Synchronized
    fun pushes(
        spoolKey: String,
        countKey: String,
    ): Int = entries[spoolKey to countKey]?.pushes ?: 0

    /** One relay's count of a key as [countOf] reads it: its pushes, its places, its bonus and this floor's grants. */
    data class EntryView(
        val spoolKey: String,
        val pushes: Int,
        val places: Set<String>,
        val bonus: String?,
        val floorPlaces: Set<String>,
        val floorPushes: Set<String>,
    )

    /** [countKey]'s count on every relay; for the lab scenarios. */
    @Synchronized
    fun countOf(countKey: String): List<EntryView> =
        entries
            .filterKeys { it.second == countKey }
            .map { (key, e) -> EntryView(key.first, e.pushes, e.places.toSet(), e.bonus, e.floorPlaces.toSet(), e.floorPushes.toSet()) }

    /** How many entries are kept for [peerId], every relay together; for the tests. */
    @Synchronized
    fun entriesOf(peerId: String): Int = byPeer[peerId]?.size ?: 0

    /** Writes what changed since the last flush, in one ledger call. A failed write keeps nothing for the next. */
    suspend fun flush() {
        val write =
            synchronized(this) {
                if (nothingToWrite()) return
                val rows =
                    dirty.mapNotNull { key ->
                        entries[key]?.let { e ->
                            SpoolCopyLedger.Row(
                                key.first,
                                key.second,
                                e.peerId,
                                e.places.toList(),
                                e.taken.toList(),
                                e.pushes,
                                e.bonus,
                                e.expiresAt,
                                e.floorPlaces.toList(),
                                e.floorPushes.toList(),
                            )
                        }
                    }
                val refunds = refundsDirty.mapNotNull { peer -> refunded[peer]?.let { peer to it } }.toMap()
                val debtRows = debtsDirty.mapNotNull { peer -> debts[peer]?.let { peer to it } }.toMap()
                SpoolCopyLedger.Changes(rows, gone.toList(), refunds, refundsGone.toList(), debtRows, debtsGone.toList()).also {
                    dirty.clear()
                    gone.clear()
                    refundsDirty.clear()
                    refundsGone.clear()
                    debtsDirty.clear()
                    debtsGone.clear()
                }
            }
        runCatchingUnlessCancelled { ledger.write(write) }
            .onFailure { log("copy count write failed: ${it.javaClass.simpleName}") }
    }

    private fun nothingToWrite(): Boolean =
        dirty.isEmpty() && gone.isEmpty() && refundsDirty.isEmpty() && refundsGone.isEmpty() && debtsDirty.isEmpty() && debtsGone.isEmpty()

    private fun placeFor(
        entry: Entry,
        scopeHex: String,
        peerFrame: Boolean,
    ): Boolean {
        if (scopeHex in entry.places) return true
        if (scopeHex == entry.bonus) return true
        return entry.places.size < if (peerFrame) PEER_FRAME_PLACES else MAX_PLACES
    }

    // [scopeHex] null: a copy that takes no place (revision 155), counted by its blob alone.
    private fun take(
        entry: Entry,
        scopeHex: String?,
        blobHex: String,
        expiresAt: Long,
    ) {
        if (scopeHex != null && entry.places.add(scopeHex) && entry.bonus == scopeHex) entry.bonus = null
        entry.taken.add(blobHex)
        while (entry.taken.size > MAX_TAKEN) entry.taken.remove(entry.taken.first())
        entry.expiresAt = maxOf(entry.expiresAt, expiresAt)
    }

    private fun put(
        key: Pair<String, String>,
        entry: Entry,
    ) {
        entries[key] = entry
        byPeer.getOrPut(entry.peerId) { LinkedHashSet() }.add(key)
        // A peer past its share loses its own soonest-ending entry; past the bound, the peer holding the most does.
        val bucket = byPeer.getValue(entry.peerId)
        if (bucket.size > perPeer) evictFrom(bucket, keep = key)
        if (entries.size > maxEntries) byPeer.values.maxByOrNull { it.size }?.let { evictFrom(it, keep = key) }
    }

    private fun evictFrom(
        bucket: Set<Pair<String, String>>,
        keep: Pair<String, String>,
    ) {
        val victim = bucket.filter { it != keep }.minByOrNull { entries[it]?.expiresAt ?: Long.MIN_VALUE } ?: return
        drop(victim)
    }

    private fun touched(key: Pair<String, String>) {
        dirty += key
        gone -= key
    }

    private fun drop(key: Pair<String, String>) {
        val entry = entries.remove(key) ?: return
        byPeer[entry.peerId]?.let { bucket ->
            bucket.remove(key)
            if (bucket.isEmpty()) byPeer.remove(entry.peerId)
        }
        dirty -= key
        gone += key
    }

    companion object {
        /** Distinct scopes per relay for our own frame or an attachment: every session §3's cap lets a pair hold at once. */
        const val MAX_PLACES = 4

        /** A frame of the scope's peer: one copy per relay, into its unit anchor (revision 112). */
        const val PEER_FRAME_PLACES = 1

        /** Blobs per relay for one counting key: 4 places × 2 signatures (revision 117). */
        const val MAX_PUSHES = 8

        /** Re-seal signatures a floor debt keeps per DM: a batch, its second pass, and two more re-seals under the session. */
        const val MAX_DEBT_SIGS = 4

        /**
         * The grants floored runs make one entry per refund floor, one per owed session, each a place and one push past
         * [MAX_PUSHES], counted whether the scope was new to the entry or an ordinary place (revisions 204, 205 and 208):
         * within a floor, pushes read [MAX_PUSHES] plus this at most.
         */
        const val MAX_FLOOR_GRANTS = 4

        /** DMs a floor debt records per peer (revision 201's unchanged cap). */
        const val MAX_DEBT_IDS = 100

        /** The refund floor, per peer: the declaration floor's period (revision 119). */
        const val REFUND_FLOOR_MS = 6 * 60 * 60_000L

        // Counted blob ids kept per entry for the free re-push: twice the pushes, so a listed copy beside every pushed one fits.
        private const val MAX_TAKEN = 2 * MAX_PUSHES

        /**
         * The furthest an entry's end may lie ahead of this phone's clock (revision 164): the longest life a counted copy may
         * have, the TTL cap a scope's config is held to ([ScopeConfigPolicy.MAX_TTL_MS]), plus the stamp skew a frame may
         * carry ([Protocol.MAX_FUTURE_SKEW_MS]). Built from the cap, so raising it can't put every new entry past the bound.
         */
        const val ENTRY_LIFE_BOUND_MS = ScopeConfigPolicy.MAX_TTL_MS + Protocol.MAX_FUTURE_SKEW_MS

        /** Entries across every relay: a few relays' worth of a full custody. */
        const val MAX_ENTRIES = 32_768

        // The characters of a peer id a log line names.
        private const val LOG_PEER_CHARS = 8

        // No peer keeps more than this share of [MAX_ENTRIES] (the security review's per-peer ceiling).
        private const val PEER_SHARE = 8

        /**
         * [env]'s counting key in a DM-form scope of [peerId]: the frame id, or, for a frame that names no recipient (our
         * profile, our `pqkeys` wrapper), the frame id and the scope's peer (revision 119).
         */
        fun key(
            env: RelayEnvelope,
            peerId: String,
        ): String = if (env.recipientId == null) "f:${env.id}:$peerId" else "f:${env.id}"

        /** A pending refund older than this lapses (revision 133). */
        const val REFUND_LAPSE_MS = 48 * 60 * 60_000L

        /**
         * Whether a pending refund lapses at [now] (the session-set contract §11, revision 133): recorded ([recordedAt]) more
         * than [REFUND_LAPSE_MS] ago or ahead of [now] past the skew bound, or the session it names [lossSessionTag] (a heard
         * loss's new session, or our own confirmed declaration's, revision 163) no longer among the peer's [held] tags. A
         * failed read of [held] lapses nothing.
         */
        suspend fun lapsed(
            now: Long,
            recordedAt: Long?,
            lossSessionTag: Long?,
            held: suspend () -> Set<Long>?,
        ): Boolean {
            // A stamp ahead of the clock (our wall clock stepped back since) can't be aged: it lapses (ADR 026's rule).
            if (recordedAt != null && (now - recordedAt > REFUND_LAPSE_MS || recordedAt > now + Protocol.MAX_FUTURE_SKEW_MS)) return true
            if (lossSessionTag == null) return false
            return runCatchingUnlessCancelled { held() }.getOrNull()?.let { lossSessionTag !in it } == true
        }

        /** An attachment's counting key: (peer, hash), per relay. */
        fun attachmentKey(
            peerId: String,
            aHash: String,
        ): String = "a:$peerId:$aHash"
    }
}

/**
 * [SpoolCopies] across a restart: one row per (relay, counting key), and the refund floor per peer with the place a heard
 * loss still owes. The seam is an interface because `mesh/spool/` is Android-free; the app's is the `spool_copies` and
 * `spool_copy_refunds` tables, never in a backup (a restored phone pushed nothing).
 */
interface SpoolCopyLedger {
    suspend fun load(now: Long): Stored

    /** Applies [changes] in one write. */
    suspend fun write(changes: Changes)

    class Stored(
        val rows: List<Row>,
        val refunds: Map<String, Refund>,
        val debts: Map<String, Debt> = emptyMap(),
    )

    /**
     * Rows to upsert, (relay key, counting key) pairs to delete, refunds to upsert by peer, refunds to delete, and floor
     * debts to upsert and to delete by peer.
     */
    @Suppress("LongParameterList") // one write's six parts
    class Changes(
        val rows: List<Row>,
        val deletes: List<Pair<String, String>>,
        val refunds: Map<String, Refund>,
        val refundDeletes: List<String>,
        val debts: Map<String, Debt> = emptyMap(),
        val debtDeletes: List<String> = emptyList(),
    )

    /**
     * A peer's floor debt (revisions 196 to 198 and 201): a run inside the refund floor stamped [at] named the owed
     * session [tag], and [resealed] names the re-seals since sealed under it, each counting key with its re-seals'
     * signatures (hex); [grantedScope] is that session's scope once the table held it. No run stamp. It lasts until the
     * floor ends.
     */
    data class Debt(
        val at: Long,
        val tag: Long,
        val resealed: Map<String, Set<String>>,
        val grantedScope: String?,
    )

    /** A peer's last refund: when, and the root tag of the session a heard loss still owes a place for. */
    data class Refund(
        val at: Long,
        val owedTag: Long? = null,
    )

    @Suppress("LongParameterList") // one row's columns
    class Row(
        val spoolKey: String,
        val countKey: String,
        val peerId: String,
        val places: List<String>,
        val taken: List<String>,
        val pushes: Int,
        val bonus: String?,
        val expiresAt: Long,
        // The floor's floored-run grants ([SpoolCopies]' revisions 204 and 205): the owed scopes granted a place, and those that
        // spent their push past the cap.
        val floorPlaces: List<String> = emptyList(),
        val floorPushes: List<String> = emptyList(),
    )

    /** Remembers nothing: what every test that does not ask runs against. */
    object None : SpoolCopyLedger {
        override suspend fun load(now: Long) = Stored(emptyList(), emptyMap())

        override suspend fun write(changes: Changes) = Unit
    }
}
