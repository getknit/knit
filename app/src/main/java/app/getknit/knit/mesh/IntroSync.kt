package app.getknit.knit.mesh

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Where a contact-card intro stands with one peer, for the profile/chat status line. */
enum class IntroState {
    /** The peer is pinned but its prekey has not arrived yet, so nothing can be sealed to it. */
    AWAITING_PREKEY,

    /** Our intro is out (flooded, custodied, pushed to the pair scope); the peer's reply hasn't confirmed us. */
    SENT,

    /** The ratchet session confirmed — the ordinary DM scope exists and the pair scope is in its grace window. */
    CONNECTED,
}

/**
 * Why one intro goes out — what [IntroSync] tells its send seam, and the only thing that decides whether the copy
 * carries the contact-request mark (`ProfilePayload.contactRequest`, ADR 2026-11.sc3w).
 */
enum class IntroPurpose {
    /** The user added the peer (a link imported, a code scanned): the first copy and every re-send carry the mark. */
    REQUEST,

    /** An answer to the peer's init — on open, owed until a pin, or from [IntroSync.onAccepted]. Never marked. */
    ANSWER,

    /** An intro no user add registered — the commons sweep, a DM to a commons member, an accept's own. Never marked. */
    BOOTSTRAP,
}

/**
 * The intro driver's durable state — a handful of peer ids, kept in the settings store beside the accepted
 * set rather than in Room (the ADR 028/037 posture for state that is ids, not rows). [pending] maps a peer
 * to when its intro was registered (oldest evicted at the cap); [grace] maps a confirmed peer to when its
 * pair scope may be dropped; [requests] is the pending peers registered as [IntroPurpose.REQUEST], always a
 * subset of [pending]'s keys (ADR 2026-11.sc3w). It survives a restart, so a re-send after one still asks.
 */
interface IntroStore {
    suspend fun pending(): Map<String, Long>

    suspend fun grace(): Map<String, Long>

    suspend fun requests(): Set<String>

    /** Replaces all three in one write, so a transition can never leave them disagreeing. */
    suspend fun write(
        pending: Map<String, Long>,
        grace: Map<String, Long>,
        requests: Set<String>,
    )
}

/**
 * Drives the **contact-card intro**: the handshake that turns a peer pinned from an out-of-band card into
 * a confirmed DM ratchet session — which is the moment the ordinary spool DM scope exists on both sides
 * (`RatchetSessions.exportedRoots`) and the moment `IntroState.CONNECTED` means anything. No new frame:
 * the intro is a sealed `CTL_PROFILE` DM (`MeshManager.sendIntroTo`), whose X3DH init rides every copy
 * until the peer answers, exactly like a first message would. Plane-agnostic by construction — the frame
 * floods, custodies, rides LoRa (DM-form) and the pair scope (spec §3.5); the driver only decides *when*.
 *
 * Three rules, each closing a way the handshake can otherwise stall:
 *
 * - **Send as soon as sealing is possible, then re-send on a floor while unconfirmed.** The peer's prekey
 *   may land from any plane at any time ([onProfilePinned]); once it has, one intro goes out, and while
 *   the session stays unconfirmed a fresh copy goes out every [resendFloorMs] (shorter than the 24 h custody
 *   TTL and the 48 h spool TTL, so a copy always exists somewhere the peer can pull it from). A re-send
 *   carries the same init, which the peer's engine treats as already resolved — idempotent.
 * - **Answer an unconfirmed peer.** A frame whose ratchet header still carries the X3DH init is proof its
 *   sender has not seen a frame of ours yet (an initiator attaches the init until confirmed). Answering with
 *   one sealed frame ([onPeerFrameOpened]) — once per init, and again only after [answerFloorMs] — is what
 *   confirms *their* side, whether the intro came from a card, a beacon, a wipe-and-reinstall or a session
 *   reset. `broadcastSealedProfile` would also do it, but only once per profile version, which is the "wiped
 *   initiator stays unconfirmed" gap.
 * - **Grace after confirmation.** The pair scope is what carries our confirming frame to a peer that has
 *   no DM scope yet, so it stays subscribed for [graceMs] after *our* session confirms, then goes away
 *   ([pairPeers] is what `ScopeRegistry` derives pair scopes from).
 *
 * **One-sided adds (ADR 2026-11.sc3w).** Before it, an intro's receiver answered by itself, so whoever imported a
 * link showed Connected though the other person did nothing. Now an answer goes only to a peer the user has not
 * blocked and who is someone to us ([mayAnswer]): its DM accepted, a co-member of a group the user accepted, or a peer
 * our session row has already sealed to; an init from anyone else is owed, and [onAccepted] pays it the moment the
 * user accepts. Owed answers are bounded ([maxOwed]): an evicted one is recovered after the accept from the session
 * row. An intro the user asked for ([IntroPurpose.REQUEST]) carries the mark that lets the receiver show the
 * request; nothing else does. A blocked peer is never registered and never re-sent to ([blocked]).
 *
 * Pure and Android-free: the store, the seal/send/confirm probes, the metrics and the clock are injected,
 * so the whole state machine drives under plain-JVM tests (`IntroSyncTest`). Every send happens outside
 * [lock] — a send takes the ratchet mutex and the DB, and this class must never hold its own lock across
 * either (`rules/mesh.md`, the transaction-outer/mutex-inner order).
 */
class IntroSync(
    private val store: IntroStore,
    // Whether a sealed DM to the peer can be built right now: pinned bundle + CAP_RATCHET + a prekey.
    private val canSeal: suspend (String) -> Boolean,
    // Seals and originates one intro (a CTL_PROFILE DM) to the peer, marked as a contact request for
    // IntroPurpose.REQUEST only; false when the seal was refused.
    private val sendIntro: suspend (String, IntroPurpose) -> Boolean,
    // Whether our ratchet session with the peer is confirmed — the "connected" fact this driver reports.
    private val sessionConfirmed: suspend (String) -> Boolean,
    // Whether the peer's pinned profile is known and lacks CAP_RATCHET: a v1-only peer (an iPhone today),
    // whom no intro can ever reach. False while only a card's bundle is pinned and the profile is unknown.
    private val ratchetless: suspend (String) -> Boolean = { false },
    // Whether an init from the peer may be answered (ADR 2026-11.sc3w): it is not blocked, and its DM is accepted
    // (`Conversations.isAccepted`), or it is a member of a group the user accepted, or our session row with it has
    // ever sealed (`RatchetSessions.neverSealed` false). An answer is what confirms the sender, so a stranger's intro is
    // owed until this holds. The last two clauses keep the gate from stranding a session the user never had a say in:
    // a race loser that adopted the winner's root (it exports that root, the winner would stay unconfirmed for good)
    // and a group co-member whose first contact was a root-only distribution (no seed adopted, so no ack seals).
    private val mayAnswer: suspend (String) -> Boolean = { true },
    // The init ephemeral of the peer's session when we hold it as responder and have sealed nothing under its current
    // root (`!weAreInitiator && sendChainKey == null`), else null: an init we opened whose in-memory debt a restart or
    // the [maxOwed] cap dropped, or one a re-root replaced. Per root, not per row — it asks whether *this* init is
    // answered.
    private val unansweredResponder: suspend (String) -> ByteArray? = { null },
    // Whether the user blocked the peer: nothing is registered for, re-sent to, or answered to a blocked peer.
    private val blocked: suspend (String) -> Boolean = { false },
    // The pair-scope inputs moved: the set [pairPeers] names differs from the last publish, or a pending
    // peer's bundle was just pinned (the one pair input this driver does not hold — `ScopeRegistry` derives
    // a pair scope only once the peer's key is known). The spool plane re-derives its table on it instead
    // of on its poll. May fire under [lock], so the callback must not block or call back into this driver.
    private val onPairsChanged: () -> Unit = {},
    private val metrics: MeshMetrics = MeshMetrics(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val resendFloorMs: Long = RESEND_FLOOR_MS,
    private val answerFloorMs: Long = ANSWER_FLOOR_MS,
    private val graceMs: Long = GRACE_MS,
    private val maxPending: Int = MAX_PENDING,
    private val maxOwed: Int = MAX_OWED,
) {
    /** Serializes the read-modify-write on the store; never held across a send. */
    private val lock = Mutex()

    // In-memory floors: a restart re-sends once, which the receiver absorbs idempotently.
    private val lastSentAt = ConcurrentHashMap<String, Long>()
    private val lastAnswered = ConcurrentHashMap<String, Answered>()

    // Inits that opened before we could seal to their sender, or before the user accepted them: answered when
    // [onProfilePinned] says we can seal, or when [onAccepted] says we may. Bounded by [maxOwed] ([owe]): a held answer
    // stays here until an accept or a restart, and a fork minting identities would otherwise grow it without limit.
    private val owed = ConcurrentHashMap<String, Owed>()

    // Peers an answer is being sealed to right now. A try-lock, never waited on (a send takes the ratchet mutex and
    // the DB, and the open path may run inside a commit): the open path and [onAccepted] each answer only while
    // holding it, so a racing open and accept never both send (the design pass's double-answer finding).
    private val answering: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The init we last answered for a peer (its X3DH ephemeral) and when. */
    private class Answered(
        val initEph: ByteArray,
        val at: Long,
        val resetFlagged: Boolean,
    )

    /**
     * An init we opened but could not answer yet: the sender's prekey or `CAP_RATCHET` was not pinned, or the sender is
     * not someone we may answer. [at] is when it was owed, the order the cap evicts in.
     */
    private class Owed(
        val initEph: ByteArray,
        val resetFlagged: Boolean,
        val at: Long,
    )

    /**
     * Publishes [debt] for [peerId] — replacing any, or only when none is owed with [ifAbsent] — then, past [maxOwed],
     * evicts the oldest other debt. Losing one costs no answer for good: [onAccepted]'s case 2 reads the init off the
     * session row. The scan runs only past the cap.
     */
    private fun owe(
        peerId: String,
        debt: Owed,
        ifAbsent: Boolean = false,
    ) {
        if (ifAbsent) owed.putIfAbsent(peerId, debt) else owed[peerId] = debt
        while (owed.size > maxOwed) {
            val oldest = owed.entries.filter { it.key != peerId }.minByOrNull { it.value.at } ?: break
            owed.remove(oldest.key, oldest.value)
        }
    }

    /** The UI's view — re-published after every transition so `state(peer)` reacts without polling the store. */
    private val states = MutableStateFlow<Map<String, IntroState>>(emptyMap())

    /** The [pairPeers] set as of the last publish; null until [prime] seeds it, so a restart fires nothing. */
    @Volatile
    private var lastPairs: Set<String>? = null

    /**
     * Registers an intro with [peerId] (the import seam). Idempotent; a peer whose session is already
     * confirmed needs no intro and is ignored. Beyond [maxPending] the oldest registration is dropped.
     * Sends immediately when the peer's prekey is already pinned (a LoRa beacon or a radio flood may
     * have delivered it long before the card arrived). A peer whose pinned profile lacks `CAP_RATCHET` is
     * never registered, and an intro already pending to one is withdrawn: nothing can seal to it, so the
     * intro could only ever say "Waiting to reach…" (ADR 042's 2026-10 amendment). A blocked peer is refused
     * the same way: before ADR 2026-11.sc3w a scan of a blocked person's code registered a marked intro, and a
     * block after an add left one re-sent with our sealed profile every [resendFloorMs] for ever.
     *
     * [purpose] is [IntroPurpose.REQUEST] for the user's own add (every copy then carries the contact-request mark)
     * and [IntroPurpose.BOOTSTRAP] otherwise. A peer already pending as a bootstrap that the user now adds is
     * upgraded, and its resend floor cleared so the first marked copy goes now; a request is never downgraded.
     */
    suspend fun want(
        peerId: String,
        purpose: IntroPurpose = IntroPurpose.BOOTSTRAP,
    ) {
        if (sessionConfirmed(peerId)) return
        if (ratchetless(peerId) || blocked(peerId)) return cancel(peerId)
        val request = purpose == IntroPurpose.REQUEST
        val now = clock()
        lock.withLock {
            val pending = store.pending().toMutableMap()
            val grace = store.grace().toMutableMap()
            val requests = store.requests().toMutableSet()
            if (peerId in pending) {
                if (!request || peerId in requests) return
                requests += peerId
                lastSentAt.remove(peerId)
                store.write(pending, grace, requests.intersect(pending.keys))
                publish(pending, grace)
                return@withLock
            }
            grace.remove(peerId)
            pending[peerId] = now
            if (request) requests += peerId
            while (pending.size > maxPending) {
                val oldest = pending.minByOrNull { it.value }?.key ?: break
                pending.remove(oldest)
                lastSentAt.remove(oldest)
            }
            store.write(pending, grace, requests.intersect(pending.keys))
            publish(pending, grace)
        }
        trySend(peerId, now)
    }

    /**
     * [want], for a caller with no urgency behind it: registers the intro only while there is room under
     * [maxPending], and never evicts one the user asked for. The commons' member sweep uses it — a room of
     * thirty connects its pairs eight at a time as sessions confirm, rather than churning the set. Always a
     * [IntroPurpose.BOOTSTRAP], which never downgrades a request already pending.
     */
    suspend fun wantIfRoom(peerId: String) {
        if (sessionConfirmed(peerId)) return
        val room = lock.withLock { store.pending().let { peerId in it || it.size < maxPending } }
        if (room) want(peerId)
    }

    /**
     * Withdraws a pending intro with [peerId] — the user removed the contact (ADR 2026-09.adgd). The re-sends
     * stop and the pair scope goes with the next derivation; a peer with nothing pending is left alone, so
     * nothing is written and the pair-set hook stays quiet (ADR 2026-09.dcah). A confirmed peer's grace is
     * kept: it is session plumbing (our confirming reply may still be on its way), and it lapses by itself.
     */
    suspend fun cancel(peerId: String) =
        lock.withLock {
            val pending = store.pending().toMutableMap()
            if (pending.remove(peerId) == null) return@withLock
            val grace = store.grace()
            store.write(pending, grace, store.requests().intersect(pending.keys))
            lastSentAt.remove(peerId)
            publish(pending, grace)
        }

    /**
     * A profile for [peerId] was pinned on some plane: if an intro to it is pending, it can be sealed now, and
     * so can the answer to an init of theirs that opened before the pin ([onPeerFrameOpened]). A profile
     * without `CAP_RATCHET` settles a pending intro instead: it is withdrawn, since none can be sealed to it.
     */
    suspend fun onProfilePinned(peerId: String) {
        if (ratchetless(peerId)) {
            owed.remove(peerId)
            return cancel(peerId)
        }
        if (peerId in lock.withLock { store.pending() }) {
            // A pair scope needs the bundle the pipeline just pinned; the table can derive it now.
            onPairsChanged()
            if (!settle(peerId)) trySend(peerId, clock())
        }
        owed.remove(peerId)?.let { onPeerFrameOpened(peerId, it.initEph, it.resetFlagged) }
    }

    /**
     * A v2 frame from [peerId] opened. A non-null [initEph] is the X3DH init its header still carried — the
     * peer is unconfirmed — so answer it: at once for an init we have not answered, and for the same init
     * again only after [answerFloorMs] (a peer re-floods its init on every frame until it confirms). Either
     * way, check whether *our* session with a pending peer just confirmed and move it into grace.
     *
     * The floor is per init, not per peer, because a session reset is a new init that needs its own answer:
     * the resetter confirms only on a frame the peer seals under the new root, and after a reset the peer
     * often has nothing else to send — its re-seals reuse ids we already hold, so they never reach the
     * ratchet. A per-peer floor left the resetter unconfirmed, with no spool scope for the pair, for up to an
     * hour after any earlier answer (#87). A new init only gets here by opening, and every way one opens is
     * rate-limited by the ratchet's replacement floors or is one answer per frame the peer sent.
     *
     * [resetFlagged] earns the same init one more answer. A peer marks the init it is waiting on as a reset by
     * sealing the reset under it (ADR 2026-09.qerd); if we first read that init read-only, as a race remnant,
     * our answer went out under the old session and the marked frame is the one we actually adopt. Only one
     * marked frame reaches here per mark — its re-serves end as duplicates in the ratchet.
     *
     * An init that opens before we can seal to its sender is owed, not dropped. Opening needs only the pinned
     * bundle, a card's, but sealing needs the prekey and `CAP_RATCHET` that only the sender's cleartext profile
     * pins, and a spool listing is unordered: a card holder's intro can overtake that profile. Its re-serves
     * end as duplicates and the sender re-sends only every [resendFloorMs], so [onProfilePinned] answers it.
     *
     * An init from a peer we may not answer ([mayAnswer]: a stranger to us, or blocked) is owed the same way,
     * marked or not (ADR 2026-11.sc3w): the answer is what shows the sender Connected, so it waits for the user.
     * [onAccepted] pays it. The debt is published before the [mayAnswer] read and the accept hook runs after the
     * accept is visible, so whichever of the two comes second finds the other's half and one of them answers.
     */
    @Suppress("ReturnCount") // each floor, gate and lost claim is its own early return, as the claim order reads
    suspend fun onPeerFrameOpened(
        peerId: String,
        initEph: ByteArray?,
        resetFlagged: Boolean = false,
    ) {
        settle(peerId)
        if (initEph == null) return
        val now = clock()
        val answered = lastAnswered[peerId]?.takeIf { it.initEph.contentEquals(initEph) && (it.resetFlagged || !resetFlagged) }
        if (answered != null && now - answered.at < answerFloorMs) return
        // The debt is published before the check, not after it: a spool event and a pull deliver on separate
        // coroutines, so the pin can land between a stale `canSeal` read and the write, and find nothing to answer.
        val debt = Owed(initEph, resetFlagged, now)
        owe(peerId, debt)
        if (!canSeal(peerId)) return
        if (!mayAnswer(peerId)) {
            // Held, not dropped: the user has not accepted this peer (or blocked it). [onAccepted] answers it.
            metrics.onIntroAnswerHeld()
            return
        }
        // An accept is sealing its answer to this peer right now; the debt stays published, so a later pin, open or
        // accept still finds it if that answer was sealed under an older root than this init's.
        if (!answering.add(peerId)) return
        try {
            // A pin that landed while we checked has claimed the debt and answers it itself.
            if (!owed.remove(peerId, debt)) return
            lastAnswered[peerId] = Answered(initEph, now, resetFlagged)
            if (sendIntro(peerId, IntroPurpose.ANSWER)) metrics.onIntroAnswered() else lastAnswered.remove(peerId)
        } finally {
            answering.remove(peerId)
        }
    }

    /**
     * The user accepted [peerId]'s DM — an accept, a verify, an import or scan of their code, their first authored DM,
     * or a commons accept — and the accept is visible to [mayAnswer] (ADR 2026-11.sc3w). Answers at once rather than on
     * the peer's next re-send, which may be [resendFloorMs] away:
     *
     * 1. **An owed init** is claimed (the same claim the open path makes) and answered, stamped as answered so its
     *    re-serves stay floored; left owed when nothing can be sealed yet, for [onProfilePinned].
     * 2. **Else an unanswered responder session** ([unansweredResponder]): an init we opened whose debt a restart or
     *    the [maxOwed] cap dropped, or one a re-root replaced; owed under its init when nothing can be sealed yet.
     *    [want] cannot reach it — the session is confirmed on our side — so this is the only way a user who adds
     *    someone after opening their intro answers it.
     * 3. **Else, with [mayRegister]**, an intro of our own as [IntroPurpose.BOOTSTRAP] (the peer has us accepted
     *    already, so it needs no mark); [want] ignores a peer whose session is confirmed. [mayRegister] is false for a
     *    commons accept, which accepts a room's members at once and must not register intros that evict the user's own.
     *
     * Cases 1 and 2 run under the [answering] try-lock, so a racing open never answers beside them.
     */
    suspend fun onAccepted(
        peerId: String,
        mayRegister: Boolean,
    ) {
        if (!mayAnswer(peerId)) return
        when (answerOnAccept(peerId)) {
            AcceptAnswer.NONE -> if (mayRegister) want(peerId, IntroPurpose.BOOTSTRAP)
            AcceptAnswer.DONE -> Unit
        }
    }

    private enum class AcceptAnswer { NONE, DONE }

    /** [onAccepted]'s cases 1 and 2: DONE when an answer went, is going, or waits on a pin; NONE when none is owed. */
    @Suppress("ReturnCount") // each case and each refusal is its own early return, as in the open path
    private suspend fun answerOnAccept(peerId: String): AcceptAnswer {
        // An open is answering this peer right now: that answer is this accept's.
        if (!answering.add(peerId)) return AcceptAnswer.DONE
        try {
            val debt = claimOwed(peerId)
            if (debt != null) {
                if (!canSeal(peerId)) {
                    // Put back for the pin, unless a newer init was owed meanwhile.
                    owe(peerId, debt, ifAbsent = true)
                    return AcceptAnswer.DONE
                }
                val now = clock()
                lastAnswered[peerId] = Answered(debt.initEph, now, debt.resetFlagged)
                if (sendIntro(peerId, IntroPurpose.ANSWER)) metrics.onIntroAnswered() else lastAnswered.remove(peerId)
                return AcceptAnswer.DONE
            }
            val initEph = unansweredResponder(peerId) ?: return AcceptAnswer.NONE
            val now = clock()
            if (!canSeal(peerId)) {
                // No prekey yet: owe it, so the pin that brings one answers it rather than nobody.
                owe(peerId, Owed(initEph, resetFlagged = false, at = now), ifAbsent = true)
                return AcceptAnswer.DONE
            }
            // Stamped like any answer, so a re-serve of the same init that opens next is floored.
            lastAnswered[peerId] = Answered(initEph, now, resetFlagged = false)
            if (sendIntro(peerId, IntroPurpose.ANSWER)) metrics.onIntroAnswered() else lastAnswered.remove(peerId)
            return AcceptAnswer.DONE
        } finally {
            answering.remove(peerId)
        }
    }

    /** Takes whichever init is owed to [peerId] now, against a pin that may swap it under us. */
    private fun claimOwed(peerId: String): Owed? {
        while (true) {
            val debt = owed[peerId] ?: return null
            if (owed.remove(peerId, debt)) return debt
        }
    }

    /**
     * The heal hook: settle confirmed peers, withdraw intros to peers now known to lack `CAP_RATCHET` (one an
     * older build registered) and to peers the user has blocked since, re-send stale pending intros, and expire
     * finished grace windows.
     */
    suspend fun retry() {
        val now = clock()
        val pending = lock.withLock { store.pending() }
        for (peerId in pending.keys) {
            if (ratchetless(peerId) || blocked(peerId)) {
                cancel(peerId)
                continue
            }
            if (!settle(peerId)) trySend(peerId, now)
        }
        lock.withLock {
            val grace = store.grace()
            val live = grace.filterValues { it > now }
            if (live.size != grace.size) {
                val current = store.pending()
                store.write(current, live, store.requests().intersect(current.keys))
                publish(current, live)
            }
        }
    }

    /** The peers a pair scope exists for: every pending intro plus every confirmed one still in grace. */
    suspend fun pairPeers(): Set<String> = lock.withLock { pairKeys(store.pending(), store.grace()) }

    /** Where the intro with [peerId] stands, or null when none is pending or recently confirmed. */
    fun state(peerId: String): Flow<IntroState?> = states.map { it[peerId] }.distinctUntilChanged()

    /**
     * Loads the store into the published view — call once after construction so the UI sees restarts. Seeds
     * the pair set silently: the plane's own start derives the table, so the first publish is not a change.
     */
    suspend fun prime() =
        lock.withLock {
            val pending = store.pending()
            val grace = store.grace()
            lastPairs = pairKeys(pending, grace)
            publish(pending, grace)
        }

    /**
     * Moves [peerId] from pending into grace when our session with it has confirmed. Returns true when
     * the peer is (now) settled, i.e. no intro needs sending.
     */
    private suspend fun settle(peerId: String): Boolean {
        if (!sessionConfirmed(peerId)) return false
        lock.withLock {
            val pending = store.pending().toMutableMap()
            if (pending.remove(peerId) == null) return true
            val grace = store.grace().toMutableMap()
            grace[peerId] = clock() + graceMs
            store.write(pending, grace, store.requests().intersect(pending.keys))
            publish(pending, grace)
        }
        lastSentAt.remove(peerId)
        return true
    }

    /**
     * One intro to a pending peer, outside the lock: the first send goes out as soon as sealing is
     * possible, a repeat only once [resendFloorMs] has elapsed; the floor is recorded on success only, so
     * a refused seal is retried on the next cue. A peer registered by the user's add goes out as
     * [IntroPurpose.REQUEST], every re-send included; any other as [IntroPurpose.BOOTSTRAP].
     */
    private suspend fun trySend(
        peerId: String,
        now: Long,
    ) {
        val last = lastSentAt[peerId]
        if (last != null && now - last < resendFloorMs) return
        if (!canSeal(peerId)) return
        val purpose = if (peerId in lock.withLock { store.requests() }) IntroPurpose.REQUEST else IntroPurpose.BOOTSTRAP
        if (!sendIntro(peerId, purpose)) return
        lastSentAt[peerId] = now
        metrics.onIntroSent()
        publish(lock.withLock { store.pending() }, lock.withLock { store.grace() })
    }

    private fun publish(
        pending: Map<String, Long>,
        grace: Map<String, Long>,
    ) {
        val now = clock()
        val view = HashMap<String, IntroState>()
        for (peerId in pending.keys) view[peerId] = if (lastSentAt.containsKey(peerId)) IntroState.SENT else IntroState.AWAITING_PREKEY
        for ((peerId, until) in grace) if (until > now) view[peerId] = IntroState.CONNECTED
        states.value = view
        // A registration, an eviction or a lapsed grace moves the pair set; a settle (pending → grace) and a
        // send do not, and neither is a reason to re-derive the table.
        val pairs = pairKeys(pending, grace)
        val last = lastPairs
        if (last != null && pairs != last) onPairsChanged()
        if (last != null) lastPairs = pairs
    }

    /** The [pairPeers] rule over one snapshot of the two maps. */
    private fun pairKeys(
        pending: Map<String, Long>,
        grace: Map<String, Long>,
    ): Set<String> {
        val now = clock()
        return pending.keys + grace.filterValues { it > now }.keys
    }

    companion object {
        /** Re-send an unconfirmed intro this often — under the 24 h custody TTL, so a copy is always live. */
        const val RESEND_FLOOR_MS = 20 * 60 * 60_000L

        /** Answer one init at most this often — bounds a peer that keeps re-flooding its init. */
        const val ANSWER_FLOOR_MS = 60 * 60_000L

        /** How long the pair scope outlives our own confirmation, so the peer can still pull our reply from it. */
        const val GRACE_MS = 48 * 60 * 60_000L

        /** Pending intros at once — headroom under a spool's suggested `maxScopes` of 64 (spec §12). */
        const val MAX_PENDING = 8

        /** Owed answers held at once; past it the oldest is dropped, and recovered from the session row on accept. */
        const val MAX_OWED = 256

        /**
         * The [mayAnswer] rule (ADR 2026-11.sc3w), its reads injected and taken cheapest first, each only when the
         * earlier ones did not decide: never a [blocked] peer; then one our session row has already sealed to
         * ([sealedBefore], a race loser's adopted root among them), one whose DM is accepted ([dmAccepted]), or a member
         * of a group the user accepted ([acceptedGroupMember]).
         */
        suspend fun answerGate(
            blocked: Boolean,
            sealedBefore: suspend () -> Boolean,
            dmAccepted: suspend () -> Boolean,
            acceptedGroupMember: suspend () -> Boolean,
        ): Boolean = !blocked && (sealedBefore() || dmAccepted() || acceptedGroupMember())
    }
}
