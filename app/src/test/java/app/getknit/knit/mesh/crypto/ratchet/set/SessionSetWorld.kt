// A simulator of two phones, their paths and the oracle: its branching is the mesh's, so the complexity rules don't fit it.
@file:Suppress(
    "LargeClass",
    "CyclomaticComplexMethod",
    "LongMethod",
    "ComplexCondition",
    "ReturnCount",
    "LoopWithTooManyJumpStatements",
)

package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.StampMark
import app.getknit.knit.mesh.crypto.ratchet.StampSource
import java.util.PriorityQueue
import kotlin.random.Random

/**
 * One run of the model: the two phones, the paths between them, the oracle. [run] executes a list of actions and then
 * settles the pair ([settle]); the properties are checked as the contract's stage 1 states them. Deterministic for a
 * given (seed, config, actions).
 *
 * Two approximations of production's restore anchor stand by the supervisor's ruling (model round 2):
 * - **No 20 h classical marker.** A classical restorer's reset rides the anchor once ([intoAnchor]); production also
 *   re-sends it every `DmScopeAnchors.RESEND_FLOOR_MS` while armed. The model is harder on classical pairs, which are
 *   frozen.
 * - **"Confirmed" is `!(ours && PENDING)`** ([trackSetRow]), not the export's own `confirmed`. It errs pessimistic on the
 *   arm, and can go either way on the row, only with no standing and no peer session keyed.
 *
 * And one known limit: a restore's backup is never older than the phone's last reinstall (round 2's F1, a clamp on the
 * drawn age); the backup's other rows (pins, the outbox, the answered record) are not carried from the snapshot.
 */
internal class SessionSetWorld(
    private val seed: Long,
    val cfg: ModelConfig,
    private val recorder: TraceRecorder? = null,
    /** Keep a step-by-step log (for a shrunk failure's report). */
    private val verbose: Boolean = false,
    /**
     * Reads the world after each action, each delivery, each committed core step and each tick ([WorldPoint]). It must
     * read only: no draw from the run's stream, no record, no change to a phone. A core step inside [tickAll] isn't shown
     * on its own, since the other phone hasn't ticked yet; the tick's own point follows.
     */
    private val observer: WorldObserver? = null,
) {
    /** Whether this world keeps its step log ([log]): a verbose one does, the vector file's worlds don't. */
    val keepsLog: Boolean get() = verbose

    val log = ArrayList<String>()

    /** What happened in this run, for classifying a failure: re-adds of pre-wipe sessions, overtaken adds, clock steps, wipes. */
    val tags = sortedSetOf<String>()

    /** Roots each phone dropped by age: a later frame under one is the age clock's wrong drop (class R3). */
    private val droppedByAge = listOf(HashSet<Root>(), HashSet<Root>())

    /** When each phone's core dropped a session by age or the cap (true time): revision 18's own unheld class. */
    private val droppedAgeOrCapAt = listOf(HashMap<Root, Long>(), HashMap<Root, Long>())

    /** Roots each phone added as a vacuous heard loss from a declaration the peer had already left: §13's edge A (revision 78). */
    private val edgeA = listOf(HashSet<Root>(), HashSet<Root>())

    /** Roots each phone held before its latest wipe. */
    private val heldBeforeWipe = listOf(HashSet<Root>(), HashSet<Root>())

    private fun note(text: () -> String) {
        if (verbose) log += "[${"%.2f".format((t - T0) / Ms.HOUR.toDouble())}h] ${text()}"
    }

    var t: Long = T0
        private set
    val stats = ModelStats()
    val failures = ArrayList<Failure>()
    var longestDroppedList = 0
        private set
    private var actionIndex = -1
    private var rnd: Random = Random(seed)

    /**
     * The restore anchor's read (revisions 156 and 159) draws from its own stream, reseeded with each action from the
     * action's own draw: the frames only the anchor carries are shuffled and kept with it, so the read's own draws don't
     * shift the run's stream (Android's seed 41 moved only because they did). That keeps the read's direct draws apart, not
     * its effects: a frame it hands over is in the receiver's `seen` from then on, which changes which later copies take a
     * draw; one that doesn't open feeds §6's heuristic; and one kept enters custody, whose re-serves draw from the run's
     * stream. A run with the read on can differ from one with it off in frames the anchor never carried.
     */
    private var anchorRnd: Random = Random(seed xor ANCHOR_SALT)

    /** Set while [pull] hands over a frame only the restore anchor carried: its custody draw is [anchorRnd]'s. */
    private var anchorDelivery = false
    private var fidSeq = 0
    private var msgSeq = 0
    private var keySeq = 0
    private var copySeq = 0
    private val radio = PriorityQueue<Copy>(compareBy<Copy>({ it.due }, { it.seq }))
    private val scopes = LinkedHashMap<String, MutableList<Posting>>()
    private val scheduled = PriorityQueue<Scheduled>(compareBy<Scheduled>({ it.due }, { it.seq }))
    val a = Phone(0, "a")
    val b = Phone(1, "b")
    private val phones = listOf(a, b)

    /** A phone by side, for scripted checks. */
    fun phone(side: Int): Phone = phones[side]

    /** When each epoch key was minted (true time): P1 exempts a frame based on a key its receiver lost in a wipe. */
    private val keyMintedAt = HashMap<Int, Long>()

    /** Every DM ever sealed: id → its sender. */
    private val dmSender = HashMap<Int, Int>()

    /** DMs whose sender lost its outbox (a reinstall), with when a re-seal had first covered each (MIN_VALUE: never). */
    private val lostOutbox = HashMap<Int, Long>()

    /**
     * Revision 68's traveling re-sends: DMs opened through a copy only the fresh stamp carried ([Frame.traveled]), and DMs
     * opened through a copy the DM's original time would have carried too (a live link, a scripted delivery, or a carrier
     * inside its TTL by the original time). A DM in the first and not the second was delivered only thanks to traveling.
     */
    private val dmOpenedByTravel = HashSet<Int>()
    private val dmOpenedOldStamp = HashSet<Int>()

    private val frameById = HashMap<Int, Frame>()

    /** When each root was minted (true time): a receiver that wiped after it can't hold it (compound wipes). */
    private val rootMintedAt = HashMap<Root, Long>()

    /** Each phone's backward clock steps (true time). */
    private val skewBacks = listOf(ArrayList<Long>(), ArrayList<Long>())

    /** Each phone's wipes and the losses it heard (true time): per-DM causes read them. */
    private val wipeTimes = listOf(ArrayList<Long>(), ArrayList<Long>())

    /** Each phone's reinstalls, pinned or not (true time): the both-sides reinstall tag reads them. */
    private val reinstallTimes = listOf(ArrayList<Long>(), ArrayList<Long>())
    private val lossHeardTimes = listOf(ArrayList<Long>(), ArrayList<Long>())

    /**
     * DMs a re-seal of which reached a receiver that didn't hold its session: "compound" when the receiver wiped twice or
     * more after that session was minted, "stayed" when once (the sender stayed on a session the peer lost), "stayed-heard"
     * when the sender had heard a loss from the peer since that wipe and still sealed there; with no wipe since, "dropped-lost"
     * when the receiver dropped it by age or the cap after the re-seal's seal, "dropped-stayed" when at or before it (the
     * sender stayed after the drop), and "never" when it neither held nor dropped it (revision 18's Q-c).
     */
    private val resealUnheld = HashMap<Int, String>()

    /** DMs a frame of which was refused for resting on an epoch key its receiver lost in a wipe (P5's first cause). */
    private val staleBaseMsgs = HashSet<Int>()

    /** Each P5 failure's cause, for the gate-1 breakdown. */
    val p5Causes = ArrayList<String>()

    /** The inits a seal has carried: the first frame carrying one minted it ([Frame.mintsInit]). */
    private val mintedInits = HashSet<Root>()

    /**
     * When each phone pulled the relay (true time) and the scopes it subscribed to then: a re-seal no pull reached is the
     * network's loss, and one whose scopes no pull subscribed to is §11's strand (revision 16).
     */
    private val pulls = listOf(ArrayList<Pull>(), ArrayList<Pull>())

    /** One relay pull: its true time, the last frame id sealed before it (a same-instant seal after it isn't covered), its scopes. */
    private class Pull(
        val at: Long,
        val lastFid: Int,
        val subs: Set<String>,
    )

    /** DM frames not yet openable at their receiver while a copy is live ([watchOpenable], revision 20). */
    private val openWatch = ArrayList<Frame>()

    /** The arriving init's own fields for the trace, set just before its [SessionEvent.InitArrived] is stepped. */
    private var initFacts: InitFacts? = null

    /** Every frame that carried each DM, in seal order, and the frames that reached their recipient at least once. */
    private val dmFrames = HashMap<Int, MutableList<Int>>()
    private val framesReached = HashSet<Int>()

    /** DMs a frame carried to its recipient at least once (P5's "delivered"). */
    private val dmDelivered = HashSet<Int>()

    /** DMs a copy of which reached the peer only through the restore anchor under a session it lost, and every other way. */
    private val dmAnchorLostCopy = HashSet<Int>()
    private val dmOtherCopy = HashSet<Int>()

    /** DMs the recipient opened at least once (an open before a wipe counts: P5's exemption). */
    private val dmOpened = HashSet<Int>()

    /** Every frame each side sealed, in order: the scripted [Act.Fetch]'s handle. */
    private val sealedBy = listOf(ArrayList<Frame>(), ArrayList<Frame>())

    /** Adds per (phone, wipe epoch, root): P4's "no re-served init adds a session twice". */
    private val added = HashMap<Triple<Int, Int, Root>, Long>()

    private class Scheduled(
        val due: Long,
        val seq: Int,
        val phone: Int,
        val what: What,
    ) {
        enum class What { PROFILE, PQKEYS }
    }

    inner class Phone(
        val idx: Int,
        val name: String,
    ) {
        val peer: Phone get() = phones[1 - idx]
        var offset = 0L
        val now: Long get() = t + offset

        // Revision 147, §8's stamp source toward the peer: the last stamp drawn and the clock at that draw, persisted (a
        // restart keeps them, a wipe loses them), and a start's draw that the seal carrying its init goes out on.
        var stampLast: Long? = null
        var stampLastClock: Long? = null
        var startStamp: Long? = null

        // Trust and readiness toward the peer (pqxdh §2, §5; contract §1).
        var knowsPeer = true
        var pinnedPq = false
        var ready = false
        var inSet = false
        var set: PeerSessions = PeerSessions.EMPTY
        var classic: Classic? = null

        // Our own prekeys and what we believe is the peer's current pair.
        var spkCurrent = 1

        /** When its newest prekeys were minted, its own clock: [ModelConfig.prekeyPeriodMs] rotates from here. */
        var prekeyAt = 0L
        val spkHeld = sortedSetOf(1)
        var kemCurrent = 1
        val kemHeld = sortedSetOf(1)
        var peerSpkView = 1
        var peerKemView = 1

        // Crypto per held session, by root; the core's ids map to roots.
        val held = LinkedHashMap<Root, SymSession>()
        val roots = HashMap<SessionId, Root>()

        /**
         * Sessions §7's machine moved out of its two slots, kept whole by root until a wipe: production keeps our own
         * epoch keys per peer (`ratchet_local_epochs`) and its receive rows by root tag, so both survive the slot shuffle,
         * and a root adopted again gets them back. Without them, the peer's frames based on our old epochs failed P1.
         */
        val shelved = HashMap<Root, SymSession>()

        // Delivery state.
        var epoch = 0
        var lastWipeAt = Long.MIN_VALUE
        val seen = HashSet<Int>()

        /** Frames opened here since the last wipe: a re-presented copy of one is a true DUPLICATE (P1). */
        val openedFids = HashSet<Int>()
        val custody = LinkedHashMap<Int, Pair<Frame, Long>>()
        val ledger = HashSet<Pair<String, Int>>()
        val parked = ArrayList<Frame>()
        var anchors: Set<String> = emptySet()
        var anchorsUntil = Long.MIN_VALUE

        /**
         * dgj2's anchor row toward the peer (revision 158), as `RatchetSessions.setExport`'s `restoreAnchorRoot` writes it:
         * the first live session in §5's order, else the unit anchor; left as it is while our declaration stands. A restore
         * reads it ([anchors]); a reinstall loses it. Each change is kept in [anchorRows].
         */
        var anchorRow: Root? = null
            set(value) {
                if (value === field) return
                field = value
                anchorRows += t to value
                // A restore's snapshot is at most a day back: keep the last entry at or before that, and every later one.
                while (anchorRows.size >= 2 && anchorRows[1].first <= t - Ms.DAY) anchorRows.removeFirst()
            }

        /**
         * [anchorRow]'s history, (true time, row) per change: the row is a database row, so a restore carries it as of the
         * backup's snapshot, not as of the wipe.
         */
        val anchorRows = ArrayDeque<Pair<Long, Root?>>()
        var pairGraceUntil = Long.MIN_VALUE

        // Messages.
        val outbox = LinkedHashMap<Int, Sent>()
        val waiting = ArrayDeque<Content>()

        /** An owed state-loss declaration (a wipe): only minting it settles it (revision 5). */
        var lossOwed = false

        /** Lost its state while outside the set (a reinstall, or a restore that lost its membership): (w) on entry. */
        var stateLostOutside = false

        /**
         * When a restore marked its loss (`SessionSetStore.markRestored`, this phone's clock), or null: production's mark
         * expires [RESTORED_MARK_TTL_MS] after it, and a reinstall loses it with the database. [enterSet] reads it.
         */
        var restoredMarkAt: Long? = null

        /** When this phone last reinstalled (true time), either kind: a later restore's backup is no older (round 2's F1). */
        var lastReinstallAt = Long.MIN_VALUE

        /** When this phone last sent a §7 reset, its clock: the floor stamp §10's migration carries (revision 11). */
        var lastResetSentAt: Long? = null
        var resealDue = false

        /**
         * Revision 63's P5 accounting: whether the pending re-seal pass runs for a loss (a heard loss, G2, or §7 adopting a
         * peer's reset), whether a loss's re-seal waits on the burst bound's minute, and the DMs a pass run without a loss
         * has yet to seal again (their frames are marked [Frame.resealWithoutLoss]).
         */
        var resealLoss = false
        var deferredLoss = false
        val resealWithoutLoss = HashSet<Int>()

        /** When the core's burst bound deferred the re-seal it still holds (true time), or MIN_VALUE: revision 63's hold count. */
        var deferredSince = Long.MIN_VALUE

        /**
         * §1 admits the peer (its keys pinned) but this phone holds no set rows for it and hasn't entered: only a reinstall
         * that kept its pins leaves this ([WipeKind.REINSTALL_PINNED]). A seal or FSR §7's count of three enters it.
         */
        var admitted = false

        /** FSR §7's count toward an [admitted] peer: distinct signed frames with no init that opened under nothing. */
        val unreadable = LinkedHashSet<Int>()

        /** The re-seal run still going (revision 68), in memory: a restore or a reinstall drops it, a restart begins it again. */
        var run: ResealRun? = null

        /** dmgw's pending second passes, in memory: a new run replaces them, and a restart or a wipe loses them. */
        val secondPasses = ArrayList<SecondPass>()

        /** Revision 69's record of exact copies answered: (DM id, this phone's send session), in memory, as 8hn6's ledger. */
        val reanswered = HashSet<Pair<Int, SessionId?>>()

        /** Peer inits this phone answered (added), by our clock: iOS's Keychain record (wcex), which a reinstall keeps. */
        val answered = ArrayList<Pair<SessionId, Long>>()

        /** When this phone last applied a re-seal (our clock), and when it lost its outbox: P5's known edges. */
        var lastResealAt = Long.MIN_VALUE
        var outboxLostAt = Long.MIN_VALUE

        val locked: Boolean get() = pinnedPq && cfg.keepSet

        fun context(): SendContext = SendContext(peerSpk = peerSpkView, peerKem = if (pinnedPq) peerKemView else null, readyPq = ready)

        override fun toString(): String = name
    }

    class Sent(
        val msg: Int,
        val sentAt: Long,
    ) {
        var acked = false

        /**
         * A re-seal covered it (true time of the first), as property 5 counts one (revision 63): a pass run for a loss, or
         * a pass run without one (an overtaken, stale or lock-refused flagged init's) whose copy could have opened.
         */
        var resealedAt = Long.MIN_VALUE

        /** The `sentAt` of its latest copy, this phone's clock: the original's, then each re-send's (revision 69's record). */
        var lastCopyAt = sentAt
    }

    /**
     * One re-seal run (§6, "How a re-seal runs", revision 68). [dms] are the DMs unacked when the core asked for it, oldest
     * first: a DM written later went under the send session of its own time, and a later loss's run takes it. Each batch
     * seals the newest [RESEAL_BATCH] of them still unacked and not yet sealed in this run; [batchDue] is set by a ✓✓ for
     * any DM of [lastBatch], and the next batch goes at the first pass after it. [loss] is property 5's kind of the run.
     */
    class ResealRun(
        val loss: Boolean,
        val dms: List<Int>,
    ) {
        val sealed = HashSet<Int>()
        var lastBatch: Set<Int> = emptySet()
        var batchDue = false
        var batches = 0

        /** DMs its batches sealed, a restart's second go included. */
        var dmCount = 0
    }

    /** dmgw's second pass of one batch: due at [dueAt] (this phone's clock), over [ids] still unacked then. */
    class SecondPass(
        val dueAt: Long,
        val ids: Set<Int>,
        val loss: Boolean,
    )

    /** The §7 machine of a phone outside the set, as little of it as the mixed window reaches (see the test's notes). */
    class Classic(
        var cur: Root?,
        var curOwnPending: Boolean,
        var prev: Root? = null,
        var prevUntil: Long = 0L,
        var flaggedNext: Boolean = false,
        // The prekeys our own [cur] init named when it was minted (§10 migrates those, not the view at entry).
        var curPrekeys: Prekeys? = null,
    )

    // ---------------------------------------------------------------- setup

    fun begin() {
        rnd = Random(seed)
        // Each phone's prekeys are a random age into the port's period at the start, drawn apart from the run's stream.
        cfg.prekeyPeriodMs?.let { period ->
            phones.forEach { p -> p.prekeyAt = p.now - Random(seed xor PREKEY_SALT xor p.idx.toLong()).nextLong(0, period) }
        }
        when (cfg.start) {
            StartKind.FRESH -> {
                phones.forEach {
                    it.pinnedPq = true
                    it.ready = true
                    it.inSet = true
                }
            }

            StartKind.CARDS -> {
                if (cfg.autoPins) phones.forEach { schedule(it, rnd.nextLong(0, 6 * Ms.HOUR), Scheduled.What.PQKEYS) }
            }

            StartKind.ONE_SIDED -> {
                a.run {
                    pinnedPq = true
                    ready = true
                    inSet = true
                }
            }

            StartKind.MIGRATED -> {
                migratedStart(bothIn = true)
            }

            StartKind.MIXED -> {
                migratedStart(bothIn = false)
            }
        }
    }

    /**
     * A pqxdh-era or classical pair with a §7 row each: a current root R1, sometimes a draining previous root R0 on one
     * or both sides, and frames under R1 still in flight. With [bothIn], both enter the set at once; otherwise A
     * enters now and B pins A's keys at a random time (the mixed window, contract §1).
     */
    private fun migratedStart(bothIn: Boolean) {
        val pqEra = cfg.migratedPq ?: rnd.nextBoolean()
        val starter = cfg.migratedStarter ?: rnd.nextInt(2)
        val r1 = newRoot(starter, if (pqEra) Kind.POST_QUANTUM else Kind.CLASSICAL, MIGRATED_AT)
        val withPrev = cfg.migratedPrev ?: rnd.nextBoolean()
        val r0 = if (withPrev) newRoot(rnd.nextInt(2), Kind.CLASSICAL, MIGRATED_AT - Ms.DAY) else null
        val confirmed = cfg.migratedConfirmed ?: (rnd.nextInt(4) != 0)
        for (p in phones) {
            val ownR1 = p.idx == starter
            p.classic = Classic(cur = r1, curOwnPending = ownR1 && !confirmed, curPrekeys = if (ownR1) mintPrekeys(p, r1.kind) else null)
            p.held[r1] = SymSession(r1, ownR1)
            if (r0 != null && (p.idx == 0 || cfg.migratedPrev == true || rnd.nextBoolean())) {
                p.classic!!.prev = r0
                p.classic!!.prevUntil = p.now + rnd.nextLong(Ms.HOUR, 48 * Ms.HOUR)
                p.held[r0] = SymSession(r0, p.idx == r0.starter)
            }
        }
        // A migrated root this phone answered (its responder) is in iOS's answered record.
        for (p in phones) if (r1.starter != p.idx) p.answered += r1.alias to p.now
        // The roots' epochs as §7 left them: both ways for a confirmed root (and R0), one way for an unanswered one.
        establish(r1, initiatorOnly = !confirmed)
        r0?.let { establish(it, initiatorOnly = false) }
        // Pre-history: frames under R1, sealed in the last day, still in flight.
        val past = t
        t -= Ms.DAY
        cfg.migratedOldResetFrom?.let { side ->
            // An older era: [side]'s flagged init, adopted by the other side and since left, still re-served.
            val old = newRoot(side, if (cfg.migratedOldPq) Kind.POST_QUANTUM else Kind.CLASSICAL, MIGRATED_AT - 2 * Ms.DAY)
            val p = phones[side]
            p.held[old] = SymSession(old, weStarted = true)
            val saved = p.classic
            p.classic = Classic(cur = old, curOwnPending = true, flaggedNext = true, curPrekeys = mintPrekeys(p, old.kind))
            p.lastResetSentAt = p.now
            val msg = newMsg(p)
            p.outbox[msg] = Sent(msg, p.now)
            sealUnder(p, old, Content.Dm(msg, p.now), classicInit(p, old))
            p.classic = saved
            p.held.remove(old)
        }
        repeat(rnd.nextInt(2, 8)) {
            t += rnd.nextLong(Ms.MIN, 3 * Ms.HOUR)
            val p = phones[rnd.nextInt(2)]
            // §7 seals under its current root only: R1 was adopted before this window, so nothing here goes under R0 (a
            // frame under R0 would be from before R1, long out of every re-serve window).
            val r = r1
            val msg = newMsg(p)
            p.outbox[msg] = Sent(msg, p.now)
            sealUnder(p, r, Content.Dm(msg, p.now), classicInit(p, r))
        }
        t = past
        for (p in phones) {
            p.pinnedPq = pqEra || bothIn || p.idx == 0
            p.ready = p.pinnedPq
            if (p.idx == 0 || bothIn) {
                enterSet(p)
            } else if (cfg.autoPins) {
                schedule(p, rnd.nextLong(0, 12 * Ms.HOUR), Scheduled.What.PQKEYS)
            }
        }
    }

    /**
     * Epoch state for a root both sides already hold from §7: each side's epoch 1, and each side's DH base on the other's
     * — or, for an unanswered init, the responder based on the initiator's epoch 1 and the initiator on its prekey.
     */
    private fun establish(
        root: Root,
        initiatorOnly: Boolean,
    ) {
        val init = phones[root.starter]
        val resp = init.peer
        val si = init.held[root] ?: return
        val sr = resp.held[root]
        val ki = ++keySeq
        keyMintedAt[ki] = t - 2 * Ms.DAY
        si.sendSe = 1
        si.sendEk = ki
        si.local[1] = ki
        if (sr == null) return
        val kr = ++keySeq
        keyMintedAt[kr] = t - 2 * Ms.DAY
        sr.sendSe = 1
        sr.sendEk = kr
        sr.local[1] = kr
        sr.peerBaseSe = 1
        sr.peerBaseKey = ki
        sr.sendPe = 1
        sr.sendPeKey = ki
        sr.chains[1 to ki] = SymSession.Chain(ki, 0)
        if (initiatorOnly) return
        si.peerBaseSe = 1
        si.peerBaseKey = kr
        si.sendPe = 1
        si.sendPeKey = kr
        si.chains[1 to kr] = SymSession.Chain(kr, 0)
    }

    // ---------------------------------------------------------------- the run

    fun run(actions: List<Act>): SessionSetWorld {
        begin()
        actions.forEachIndexed { i, act -> perform(i, act) }
        actionIndex = actions.size
        settle()
        return this
    }

    /**
     * Action [i] of a run, [act], as [run] takes it. A scripted driver that chooses each action from the state the last
     * one left ([begin] first) calls it directly, and settles nothing.
     */
    fun perform(
        i: Int,
        act: Act,
    ) {
        actionIndex = i
        rnd = Random(act.sub)
        anchorRnd = Random(act.sub xor ANCHOR_SALT)
        // Time never stands still between two actions: no two inits of one phone share a millisecond.
        elapse(1L + rnd.nextInt(MAX_ACTION_GAP_MS))
        note { "== $act" }
        step(act)
        // A step may have moved a clock: a timer it left due wakes the phones at the next elapse's start.
        tickedAt = Long.MIN_VALUE
        phones.forEach { afterChange(it) }
        checkAlways()
        trackAnchorRows()
        observer?.observe(this, WorldPoint.Acted(act))
    }

    /** Every frame [side] sealed, in seal order: a scripted driver's handle on what is in flight. */
    fun sealed(side: Int): List<Frame> = sealedBy[side]

    private fun step(act: Act) {
        when (act) {
            is Act.Write -> {
                write(phones[act.side])
            }

            is Act.Elapse -> {
                elapse(act.ms)
            }

            is Act.Early -> {
                early(act.k)
            }

            is Act.Pull -> {
                if (cfg.relay) pull(phones[act.side])
            }

            is Act.Wipe -> {
                wipe(phones[act.side], act.kind)
            }

            is Act.Skew -> {
                phones[act.side].offset += act.ms
                if (act.ms < 0) skewBacks[act.side] += t
                tags += if (act.ms < 0) "skew-back" else "skew-forward"
            }

            is Act.Rotate -> {
                // At the port's period (revision 70) the scheduler's own rotations stand down; a script's still rotate.
                if (cfg.prekeyPeriodMs == null) rotate(phones[act.side])
            }

            is Act.Pin -> {
                pinPq(phones[act.side])
            }

            is Act.Reset -> {
                tags += "reset"
                phones[act.side].let { p -> if (p.inSet) recorder?.stateLoss(p.idx, "onDemand", p.now) }
                declare(phones[act.side], stateLoss = true, onDemand = true)
            }

            is Act.Fetch -> {
                fetch(act)
            }

            is Act.FlushRecent -> {
                flushRecent(phones[act.side])
            }

            is Act.Check -> {
                act.assertion(this)?.let { fail("CHECK ${act.label}", it) }
            }
        }
    }

    /**
     * Settling: no more wipes, skews or rotations. Every copy and scheduled event is delivered, both sides pull, each
     * writes, a few rounds; then the quiescent properties (P2, P3, P5).
     */
    private fun settle() {
        sampleSplit()
        settleStartedAt = t
        splitSince?.let { splitsOpenAtSettle += t - it }
        if (cfg.longSettle) settleRounds()
        settleRounds()
        settleToFixpoint()
        checkQuiescent()
    }

    /**
     * Write-free rounds until one seals nothing, then a 25 h drain (longer than any radio delay); again while the drain
     * sealed anything. A pair still sealing after [SETTLE_DRAINS] drains never went quiet: that is its own failure.
     */
    private fun settleToFixpoint() {
        var drains = 0
        var drainFrom = fidSeq
        while (drains < SETTLE_DRAINS) {
            drains++
            drainFrom = fidSeq
            var rounds = 0
            while (rounds < SETTLE_FIXPOINT_ROUNDS) {
                rounds++
                val sealedBefore = fidSeq
                elapse(Ms.HOUR)
                pullBoth()
                if (fidSeq == sealedBefore) break
            }
            val before = fidSeq
            elapse(25 * Ms.HOUR)
            pullBoth()
            if (fidSeq == before && radio.isEmpty()) return
        }
        // Revision 70's §13 edge: a pair with no live path whose last drain sealed only frames every carrier refused for
        // their sender's stamp is dark until the clock is corrected. Counted apart, not failed.
        val last = frameById.values.filter { it.fid > drainFrom }
        if (!cfg.radio && last.isNotEmpty() && last.all { refusedForStamp(it) }) {
            stats.settleClockEdge++
            tags += "settle-clock-edge"
            return
        }
        fail("SETTLE", "still sealing after $SETTLE_DRAINS drains")
    }

    private fun settleRounds() {
        repeat(SETTLE_ROUNDS) {
            elapse(Ms.HOUR)
            pullBoth()
            phones.forEach { p -> write(p) }
            elapse(10 * Ms.MIN)
            pullBoth()
        }
        elapse(25 * Ms.HOUR)
        pullBoth()
        phones.forEach { write(it) }
        elapse(25 * Ms.HOUR)
        pullBoth()
        elapse(Ms.HOUR)
        pullBoth()
    }

    private fun pullBoth() {
        repeat(2) {
            phones.forEach { p -> if (cfg.relay) pull(p) }
            if (cfg.settleDirect) {
                for (f in sealedBy.flatten().sortedBy { frame -> frame.fid }) {
                    if (custodyTakes(f, stampOf(f))) {
                        receive(phones[f.to], f, fromPark = false, traveled = CUSTODY.takeIf { !custodyTakes(f, dmSentAt(f)) })
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- time and delivery

    /**
     * Time passes to `t + ms`: each copy and scheduled event at its time, and a tick after each. The phones also wake at
     * each due time ([nextDue]), as a port's pass runs at least once a minute (§8, revisions 55 and 63): ticking only at
     * events let a deferred re-seal wait out a whole elapse, up to 80 h.
     */
    private fun elapse(ms: Long) {
        val until = t + ms
        while (true) {
            val nextCopy = radio.peek()?.due ?: Long.MAX_VALUE
            val nextEvent = scheduled.peek()?.due ?: Long.MAX_VALUE
            val nextWake = nextDue()
            val next = minOf(nextCopy, nextEvent, nextWake)
            if (next > until) break
            t = maxOf(t, next)
            when {
                // A wake: the tick below runs what fell due.
                nextWake < minOf(nextCopy, nextEvent) -> {}

                nextEvent <= nextCopy -> {
                    fire(checkNotNull(scheduled.poll()))
                }

                else -> {
                    deliver(checkNotNull(radio.poll()).frame)
                }
            }
            tickAll()
        }
        t = until
        tickAll()
    }

    /**
     * When [tickAll] last ran (true time), or MIN_VALUE once a step may have moved a clock: a timer already due wakes the
     * phones once, not again at the same instant.
     */
    private var tickedAt = Long.MIN_VALUE

    /**
     * The earliest true time at which a timer either phone runs falls due, read on its own clock: the core's deferred
     * re-seal (the burst bound's minute, which a stamp ahead of the clock has ended, revision 63), a migrated previous
     * root's expiry, an age drop, the standing declaration's 48 h retry (from where the core reads its wait as begun,
     * [PeerSessions.retryWaitStamp], once the 6 h floor allows it; a restart owed wakes the phones now, revision 178), §7's
     * previous-root expiry, a re-seal run's next batch, and dmgw's second pass. One already due (a clock just stepped, or a
     * deferral the last tick left) wakes the phones now, once. Custody's 24 h is read when a copy arrives, so it needs no wake.
     */
    private fun nextDue(): Long {
        var next = Long.MAX_VALUE
        for (p in phones) {
            val now = p.now

            fun due(at: Long?) {
                val wake =
                    when {
                        at == null -> return
                        at > now -> at - p.offset
                        tickedAt < t -> t
                        else -> return
                    }
                next = minOf(next, wake)
            }
            if (p.inSet) {
                val s = p.set
                val policy = cfg.policy
                if (s.resealDeferred) {
                    val minute = policy.resealMinIntervalMs
                    due(if (LossRules.minuteEnded(s.resealAt, now, minute)) now else s.resealAt?.plus(minute))
                }
                for (session in s.sessions) {
                    due(session.expiresAt)
                    due(session.agingSince?.let { it + policy.ageMs })
                }
                val stamp = s.retryWaitStamp
                if (stamp != null && s.owedDeclaration == null) {
                    // A stamp the core reads as now (revision 178) is restarted at the next step, as the port's 60 s pass
                    // does: wake for it, then wait 48 h from the restart.
                    if (stamp - now > LossRules.AHEAD_SKEW_MS) {
                        due(now)
                    } else {
                        due(
                            maxOf(
                                stamp + policy.standingRetryMs,
                                // Revision 178 as amended: not before the clock has passed the declared stamp.
                                (s.declaredInitAt ?: stamp) + 1,
                                s.lossDeclaredAt
                                    ?.takeUnless { LossRules.minuteEnded(it, now, policy.undecryptableFloorMs) }
                                    ?.let { it + policy.undecryptableFloorMs } ?: Long.MIN_VALUE,
                            ),
                        )
                    }
                }
            }
            p.classic?.let { c -> if (c.prev != null) due(c.prevUntil) }
            // A run's next batch goes at the first pass after a ✓✓ for its last (revision 68); a second pass, at its time.
            if (p.run?.batchDue == true) due(now)
            p.secondPasses.minOfOrNull { it.dueAt }?.let { due(it) }
            cfg.prekeyPeriodMs?.let { due(p.prekeyAt + it) }
        }
        return next
    }

    private fun early(k: Int) {
        if (radio.isEmpty()) return
        val sorted = radio.sortedWith(compareBy<Copy>({ it.due }, { it.seq }))
        val copy = sorted[Math.floorMod(k, sorted.size)]
        radio.remove(copy)
        deliver(copy.frame)
    }

    private fun fetch(act: Act.Fetch) {
        val matching =
            sealedBy[act.from].filter { f ->
                when (act.sel) {
                    Sel.ANY -> true
                    Sel.INIT -> f.init != null
                    Sel.FLAGGED -> f.init?.flagged == true
                    Sel.UNFLAGGED_INIT -> f.init != null && !f.init.flagged
                    Sel.NO_INIT -> f.init == null
                    Sel.DM -> f.content is Content.Dm
                    Sel.ACK -> f.content is Content.Ack
                    Sel.RESET -> f.content == Content.Reset
                    Sel.LAST -> f === sealedBy[act.from].lastOrNull { it.to == act.side }
                }
            }
        val f = matching.getOrNull(act.nth) ?: return fail("SCRIPT", "no ${act.sel} #${act.nth} from ${phones[act.from]}")
        if (t - f.sealedAt > SPOOL_TTL_MS) return fail("SCRIPT", "$f is past every re-serve window")
        val r = phones[act.side]
        if (f.to != r.idx) return
        if (act.relay) {
            val subs = subscriptions(r)
            val inScope =
                scopes.entries.any { (scope, list) ->
                    scope in subs &&
                        list.any { it.frame === f && t - it.postedAt <= SPOOL_TTL_MS }
                }
            if (!inScope) return fail("SCRIPT", "$f is in no scope ${r.name} subscribes to")
            if (f.fid in r.seen || r.custody.containsKey(f.fid)) return fail("SCRIPT", "${r.name} already holds $f")
            receive(r, f, fromPark = false, viaRelay = true, traveled = SPOOL.takeIf { !pushTakes(dmSentAt(f), stampOf(f)) })
        } else {
            if (f.fid in r.seen || r.custody.containsKey(f.fid)) return fail("SCRIPT", "${r.name} already holds $f")
            receive(r, f, fromPark = false)
        }
    }

    private fun flushRecent(r: Phone) {
        val since = maxOf(a.lastWipeAt, b.lastWipeAt)
        sealedBy[r.peer.idx]
            .filter { it.to == r.idx && it.sealedAt >= since }
            .forEach { receive(r, it, fromPark = false) }
    }

    /** Inside [tickAll]: a core step there isn't shown to the [observer] on its own. */
    private var ticking = false

    private fun tickAll() {
        tickedAt = t
        ticking = true
        for (p in phones) {
            if (p.inSet) apply(p, SessionEvent.Tick(p.now))
            p.classic?.let { c -> if (c.prev != null && p.now >= c.prevUntil) dropClassicPrev(p) }
            p.custody.entries.removeIf { !keeps(p, it.value.first) }
            cfg.prekeyPeriodMs?.let { period -> if (p.now - p.prekeyAt >= period) rotate(p) }
            // The pass seals a run's next batch, unless the core just asked for a run that replaces it (revision 68).
            if (!p.resealDue) p.run?.let { if (it.batchDue) resealBatch(p, it) }
            if (!p.resealDue) secondPass(p)
            afterChange(p)
        }
        ticking = false
        trackAnchorRows()
        observer?.observe(this, WorldPoint.Ticked)
    }

    private fun schedule(
        p: Phone,
        delay: Long,
        what: Scheduled.What,
    ) {
        scheduled.add(Scheduled(t + delay, copySeq++, p.idx, what))
    }

    private fun fire(s: Scheduled) {
        val p = phones[s.phone]
        when (s.what) {
            Scheduled.What.PROFILE -> learnProfile(p)
            Scheduled.What.PQKEYS -> pinPq(p)
        }
    }

    private fun learnProfile(p: Phone) {
        p.peerSpkView = p.peer.spkCurrent
        p.peerKemView = p.peer.kemCurrent
        if (!p.knowsPeer) {
            p.knowsPeer = true
            val again = p.parked.toList()
            p.parked.clear()
            again.forEach { receive(p, it, fromPark = true) }
        }
        afterChange(p)
    }

    private fun pinPq(p: Phone) {
        if (!p.knowsPeer) learnProfile(p)
        p.peerKemView = p.peer.kemCurrent
        p.pinnedPq = true
        p.ready = true
        if (!p.inSet) enterSet(p)
        afterChange(p)
    }

    /**
     * A radio copy reaches its recipient. One within [LIVE_LINK_MS] of its seal stands for a live link, which ages nothing
     * (the port's router reads no `sentAt` age). A later one is custody's re-serve ([custodyTakes]), by the carrier's clock,
     * true time here. A copy falls due inside 24 h of its seal, so only a sender's clock behind ages one out, and only one
     * ahead trips the future cap.
     */
    private fun deliver(f: Frame) {
        if (t - f.sealedAt <= LIVE_LINK_MS) return receive(phones[f.to], f, fromPark = false)
        val stamp = stampOf(f)
        if (!custodyTakes(f, stamp)) {
            if (stamp > f.sealedAt + SKEW_MS) stats.custodyFuture++ else stats.custodyAged++
            f.stampRefusedCopies++
            carrierAged(f) { custodyTakes(f, it) }
            note { "custody refused a copy of $f for its stamp" }
            return
        }
        receive(phones[f.to], f, fromPark = false, traveled = CUSTODY.takeIf { !custodyTakes(f, dmSentAt(f)) })
    }

    /**
     * Whether custody serves [f] now under [stamp]: it took the frame when it was sealed, so a stamp more than 5 min ahead of
     * that moment was refused (the future cap), and it holds it to [stamp] plus [CUSTODY_TTL_MS]. The port's
     * `ForwardRepository.store` (`data/forward/ForwardRepository.kt:140` and `:150`, `Protocol.MAX_FUTURE_SKEW_MS`).
     */
    private fun custodyTakes(
        f: Frame,
        stamp: Long,
    ): Boolean = stamp <= f.sealedAt + SKEW_MS && t <= stamp + CUSTODY_TTL_MS

    /**
     * Whether the spool's pusher takes a frame stamped [stamp] when its clock reads [pusherNow]: `ScopeFrames.deadOnArrival`
     * (`mesh/spool/ScopeSync.kt:2877`, `:2921`). Here the sender pushes its own frame, so a fresh stamp always passes; the
     * spool itself keeps a posting [SPOOL_TTL_MS] from its arrival and never reads `sentAt` (knit-spool's
     * `InMemoryScopeStore.expire`). There is no future cap on this path.
     */
    private fun pushTakes(
        stamp: Long,
        pusherNow: Long,
    ): Boolean = stamp + SPOOL_TTL_MS > pusherNow

    /** The stamp a carrier ages [f] by: its `sentAt`, or the true time of its seal under [ModelConfig.carriersOnTrueTime]. */
    private fun stampOf(f: Frame): Long =
        when {
            !cfg.carriersOnTrueTime -> f.sentClock
            f.keptOriginal -> firstSealOf(f)
            else -> f.sealedAt
        }

    /** The true time of the first seal of [f]'s DM, or [f]'s own seal for any other frame. */
    private fun firstSealOf(f: Frame): Long {
        val dm = f.content as? Content.Dm ?: return f.sealedAt
        return dmFrames[dm.msg]?.firstOrNull()?.let { frameById[it]?.sealedAt } ?: f.sealedAt
    }

    /**
     * The stamp a carrier would have aged [f] by without revision 68: a DM's original send time (its first seal's true time
     * under the control), any other frame's own.
     */
    private fun dmSentAt(f: Frame): Long {
        val dm = f.content as? Content.Dm ?: return stampOf(f)
        if (!cfg.carriersOnTrueTime) return dm.sentAt
        return firstSealOf(f)
    }

    /**
     * A carrier aged [f] out sooner than true time since its seal would have. [alive] says whether the DM's original time
     * would have kept it: then only the fresh stamp, older after a clock stepped back, aged it out.
     */
    private fun carrierAged(
        f: Frame,
        alive: (Long) -> Boolean,
    ) {
        f.carrierAged = true
        tags += "carrier-refused-stamp"
        if (f.content is Content.Dm && alive(dmSentAt(f))) {
            f.agedByFreshStamp = true
            stats.agedByFreshStamp++
            tags += "carrier-aged-fresh-stamp"
        }
    }

    /**
     * The recipient's own custody keeps a frame until its `sentAt` plus [CUSTODY_TTL_MS] by the recipient's clock, and
     * refuses one already past it or more than 5 min ahead of it (revisions 68 and 70; the port's `ForwardRepository.store`,
     * which reads its own clock).
     */
    private fun keep(
        r: Phone,
        f: Frame,
    ) {
        if (keeps(r, f)) r.custody[f.fid] = f to t
    }

    private fun keeps(
        r: Phone,
        f: Frame,
    ): Boolean =
        if (cfg.carriersOnTrueTime) {
            t <= f.sealedAt + CUSTODY_TTL_MS
        } else {
            r.now <= f.sentClock + CUSTODY_TTL_MS && f.sentClock <= r.now + SKEW_MS
        }

    private fun post(
        p: Phone,
        f: Frame,
    ) {
        stats.framesSealed++
        sealedBy[p.idx] += f
        frameById[f.fid] = f
        (f.content as? Content.Dm)?.let { dm -> dmFrames.getOrPut(dm.msg) { ArrayList() } += f.fid }
        note { "seal $f" }
        val receiver = p.peer
        f.wouldOpenAtSeal = wouldOpen(receiver, f)
        f.wouldOpenWhileLive = f.wouldOpenAtSeal
        if (!f.wouldOpenWhileLive && f.content is Content.Dm) openWatch += f
        (f.content as? Content.Dm)?.let { dm ->
            if (dmFrames[dm.msg].orEmpty().firstOrNull() != f.fid) {
                if (p.resealWithoutLoss.remove(dm.msg)) f.resealWithoutLoss = true
                if (f.wouldOpenAtSeal) coverOpenable(f)
            }
        }
        // A re-seal the receiver couldn't open when sealed carries its unheld kind even if no copy ever reaches it
        // (revision 16), so a compound-wipe DM whose re-seal expired undelivered is tagged like one delivered.
        (f.content as? Content.Dm)?.let { dm ->
            if (dmFrames[dm.msg].orEmpty().firstOrNull() != f.fid && !f.wouldOpenAtSeal && receiver.held[f.root] == null) {
                noteUnheld(dm.msg, receiver, f)
            }
        }
        if (cfg.relay) {
            f.scopes = scopesFor(p, f)
            f.subscribedAtSeal = subscriptions(receiver).any { it in f.scopes }
        }
        if (cfg.radio) {
            val copies =
                when (rnd.nextInt(20)) {
                    0, 1 -> 0
                    in 2..11 -> 1
                    in 12..16 -> 2
                    else -> 3
                }
            f.radioCopies = copies
            repeat(copies) { radio.add(Copy(f, t + radioDelay(), copySeq++)) }
        }
        if (cfg.relay) {
            // The sender pushes its own frame, so the pusher's guard reads the sender's clock.
            val pusherNow = if (cfg.carriersOnTrueTime) t else p.now
            if (pushTakes(stampOf(f), pusherNow)) {
                f.posted = true
                for (scope in f.scopes) scopes.getOrPut(scope) { ArrayList() }.add(Posting(f, t))
            } else {
                stats.spoolRefused++
                carrierAged(f) { pushTakes(it, pusherNow) }
            }
        }
    }

    private fun radioDelay(): Long =
        when (rnd.nextInt(10)) {
            in 0..5 -> rnd.nextLong(0, 10 * Ms.MIN)
            in 6..8 -> rnd.nextLong(0, 6 * Ms.HOUR)
            else -> rnd.nextLong(0, Ms.DAY)
        }

    /**
     * Contract §11: the frame's own session's scope; an init-bearing frame also every other held session's (revision 3); the
     * pair scope.
     */
    private fun scopesFor(
        p: Phone,
        f: Frame,
    ): List<String> {
        val out = linkedSetOf(scopeOf(f.root))
        if (f.init != null) p.held.keys.forEach { out += scopeOf(it) }
        if (liveRoots(p).isEmpty() || (f.init != null && p.now < p.pairGraceUntil)) out += PAIR_SCOPE
        if (armed(p) && intoAnchor(p, f)) out += p.anchors
        return out.toList()
    }

    /**
     * `DmScopeAnchors.armed`: the arm is open, and no further ahead than a restore sets one plus a day's slack
     * (`ARM_CLOCK_SLACK_MS`). A clock stepped back more than that leaves the row looking armed past any window, which
     * production reads as a hostile restore file's: not armed here, and [trackAnchorRows]' prune deletes it (§13).
     */
    private fun armed(p: Phone): Boolean = p.now < p.anchorsUntil && !armedTooFar(p)

    private fun armedTooFar(p: Phone): Boolean =
        p.anchorsUntil != Long.MIN_VALUE && p.anchorsUntil - p.now > ANCHOR_ARM_MS + ANCHOR_CLOCK_SLACK_MS

    /**
     * Which own frames an armed restore anchor takes, as `ScopeFrames.mayRefill` asks:
     * - **A set anchor** (revisions 153 and 154, `anchorFrameIds`): the declaration's own frame alone, once, whatever frame
     *   minted it (a reset, a DM, a re-seal); never a later DM or receipt under it, though each carries the same flagged init.
     * - **A classical anchor** (§7, the init rule): every own `FLAG_RESET` frame carrying the pending reset's init. Production
     *   flags only the reset and its 20 h marker (#90 leaves a DM under the reset unflagged); this model flags every frame
     *   under a classical reset and has no marker, so its one `FLAG_RESET` frame is the reset itself.
     */
    private fun intoAnchor(
        p: Phone,
        f: Frame,
    ): Boolean {
        val init = f.init ?: return false
        if (!init.flagged) return false
        return if (p.inSet) f.mintsInit else f.content == Content.Reset && classicInit(p, f.root)?.root == init.root
    }

    private fun subscriptions(p: Phone): Set<String> {
        val out = linkedSetOf<String>()
        p.held.keys.forEach { out += scopeOf(it) }
        if (liveRoots(p).isEmpty() || p.now < p.pairGraceUntil) out += PAIR_SCOPE
        // Revisions 156 and 159: the armed restore anchor is read from the restore itself, and every frame in it is opened.
        if (cfg.anchorRead && armed(p)) out += p.anchors
        return out
    }

    private fun liveRoots(p: Phone): List<Root> =
        if (p.inSet) {
            p.set.sessions
                .filter { it.state == SessionState.LIVE }
                .mapNotNull { p.roots[it.id] }
        } else {
            val c = p.classic ?: return emptyList()
            listOfNotNull(c.cur?.takeIf { !c.curOwnPending })
        }

    private fun pull(p: Phone) {
        val subs = subscriptions(p)
        pulls[p.idx] += Pull(t, fidSeq, subs)
        // The restore anchor's scope, read only because it is armed (revisions 156 and 159), goes last, on its own stream.
        val anchorOnly = if (cfg.anchorRead && armed(p)) p.anchors - subscriptionsBesideAnchor(p) else emptySet()
        val batch = ArrayList<Frame>()
        val anchorBatch = ArrayList<Frame>()
        for (scope in subs) {
            val list = scopes[scope] ?: continue
            list.removeIf { t - it.postedAt > SPOOL_TTL_MS }
            for (posting in list) {
                if (posting.frame.to != p.idx) continue
                if (!p.ledger.add(scope to posting.frame.fid)) continue
                if (scope in anchorOnly) anchorBatch += posting.frame else batch += posting.frame
            }
        }
        batch.shuffle(rnd)
        anchorBatch.removeAll(batch.toSet())
        anchorBatch.shuffle(anchorRnd)
        // Only the fresh stamp carried a posting its original time would have had its pusher refuse (revision 68).
        batch.forEach { f ->
            receive(p, f, fromPark = false, viaRelay = true, traveled = SPOOL.takeIf { !pushTakes(dmSentAt(f), stampOf(f)) })
        }
        anchorBatch.forEach { f ->
            anchorDelivery = true
            receive(p, f, fromPark = false, viaRelay = true, traveled = SPOOL.takeIf { !pushTakes(dmSentAt(f), stampOf(f)) })
            anchorDelivery = false
        }
    }

    /** [subscriptions] without the restore anchor's read: what [pull] reads on the run's own stream. */
    private fun subscriptionsBesideAnchor(p: Phone): Set<String> {
        val out = linkedSetOf<String>()
        p.held.keys.forEach { out += scopeOf(it) }
        if (liveRoots(p).isEmpty() || p.now < p.pairGraceUntil) out += PAIR_SCOPE
        return out
    }

    // ---------------------------------------------------------------- receiving

    private fun receive(
        r: Phone,
        f: Frame,
        fromPark: Boolean,
        viaRelay: Boolean = false,
        replay: Boolean = false,
        // The carrier whose age only the frame's fresh stamp passed (revision 68): CUSTODY, SPOOL, or null.
        traveled: String? = null,
    ) {
        receiveOnce(r, f, fromPark, viaRelay, replay, traveled)
        trackAnchorRows()
        observer?.observe(this, WorldPoint.Delivered(f))
    }

    private fun receiveOnce(
        r: Phone,
        f: Frame,
        fromPark: Boolean,
        viaRelay: Boolean,
        replay: Boolean,
        traveled: String?,
    ) {
        if (!replay && !fromPark) {
            if (f.fid in r.seen || r.custody.containsKey(f.fid)) return
            r.seen += f.fid
            if (!viaRelay || (if (anchorDelivery) anchorRnd else rnd).nextBoolean()) keep(r, f)
            f.traveled = traveled != null
            when (traveled) {
                CUSTODY -> stats.traveledCustody++
                SPOOL -> stats.traveledSpool++
            }
            stats.framesDelivered++
            framesReached += f.fid
            (f.content as? Content.Dm)?.let { dm ->
                dmDelivered += dm.msg
                // Revision 159's class apart: a copy only the restore anchor carried, under a session this phone lost.
                val lostHere = r.held[f.root] == null && f.root in heldBeforeWipe[r.idx]
                if (anchorDelivery && lostHere) dmAnchorLostCopy += dm.msg else dmOtherCopy += dm.msg
            }
        }
        note { "deliver $f to $r${if (viaRelay) " (relay)" else ""}${if (replay) " (replay)" else ""}" }
        (f.content as? Content.Dm)?.let { dm ->
            if (dmFrames[dm.msg].orEmpty().firstOrNull() != f.fid && r.held[f.root] == null) noteUnheld(dm.msg, r, f)
        }
        if (f.root in droppedByAge[r.idx] && f.sealedAt > T0 && r.held[f.root] == null) tags += "class:frame-under-age-dropped"
        if (!r.knowsPeer) {
            r.parked += f
            return
        }
        if (!r.inSet) {
            if (f.init?.root?.kind == Kind.POST_QUANTUM) enterSet(r) else return receiveClassic(r, f)
        }
        receiveInSet(r, f)
        afterChange(r)
    }

    private fun receiveInSet(
        r: Phone,
        f: Frame,
    ) {
        val init = f.init
        if (init != null) {
            val heldRoot = r.held[init.root]
            if (heldRoot != null) {
                openUnder(r, f, listOf(heldRoot), trial = false)
                return
            }
            if (!r.spkHeld.contains(init.spk) || (init.kem != null && !r.kemHeld.contains(init.kem))) {
                undecryptable(r, f, listOf(Opened.EPOCH_GONE))
                return
            }
            if (!f.signed) {
                openUnder(r, f, trialSessions(r), trial = true)
                return
            }
            val event =
                SessionEvent.InitArrived(
                    alias = init.root.alias,
                    kind = init.root.kind,
                    flagged = init.flagged,
                    at = init.at,
                    signed = f.signed,
                    peerLocked = r.locked,
                    rootTag = init.root.tag,
                    now = r.now,
                )
            val answeredBefore = r.answered.any { it.first == init.root.alias }
            initFacts = InitFacts(f.fid, derivable = true, peerPinned = r.knowsPeer, answeredBefore = answeredBefore)
            val peek = SessionSet.step(r.set, event, r.context(), cfg.policy)
            val added = peek.effects.filterIsInstance<SessionEffect.Added>().firstOrNull()
            val refused = peek.effects.filterIsInstance<SessionEffect.Refused>().firstOrNull()
            when {
                added != null -> {
                    // A root §7's machine shelved comes back with its own epochs and receive rows (production's survive).
                    val sym = r.shelved[init.root] ?: SymSession(init.root, weStarted = false)
                    val outcome = tryOpen(r, sym, f)
                    if (outcome != Opened.OPENED) {
                        undecryptable(r, f, listOf(outcome))
                        return
                    }
                    noteAdded(r, init.root, added.id)
                    r.shelved.remove(init.root)
                    r.held[init.root] = sym
                    val vacuous = r.set.sessions.none { !it.ours && it.initAt != null }
                    val wipedSince = r.lastWipeAt > (rootMintedAt[init.root] ?: Long.MAX_VALUE)
                    if (init.flagged && vacuous && wipedSince && r.peer.held[init.root] == null) {
                        tags += "class:stale-declaration-after-wipe"
                    }
                    // §13's edge A (revision 78): a heard loss by the vacuous rule, from a declaration the peer had already left.
                    val minted = rootMintedAt[init.root] ?: Long.MAX_VALUE
                    val left = rootMintedAt.any { (root, at) -> root.starter == r.peer.idx && root !== init.root && at > minted }
                    if (init.flagged && vacuous && left && peek.effects.any { it is SessionEffect.LossHeard }) {
                        edgeA[r.idx] += init.root
                        tags += "edge-a-add"
                    }
                    val overtaken = init.flagged && added.state == SessionState.RECEIVE_ONLY && !r.set.standing
                    if (overtaken) tags += "class:flagged-added-receive-only"
                    // §13's S2 (revision 84): an unflagged init its sender started before a loss heard from it and still held.
                    val heardLossAt =
                        r.set.sessions
                            .filter { it.heardLoss && !it.ours }
                            .mapNotNull { it.initAt }
                            .maxOrNull()
                    if (!init.flagged && heardLossAt != null && init.at < heardLossAt) {
                        if (added.state == SessionState.LIVE) {
                            stats.s2AddedLive++
                            tags += "class:s2-pre-loss-init-added-live"
                            note { "S2: $r adds ${init.root} live (at ${init.at} < heard loss at $heardLossAt)" }
                        } else {
                            stats.ePrimeReceiveOnly++
                        }
                    }
                    commit(r, event, peek)
                    r.answered += init.root.alias to r.now
                    r.answered.removeIf { r.now - it.second > 48 * Ms.HOUR }
                    while (r.answered.size > ANSWERED_KEPT) r.answered.removeAt(0)
                    finishOpen(r, sym, f, fresh = true)
                    replayFor(r, init.root)
                }

                refused?.reason == RefusalReason.HELD -> {
                    // Held under a migrated id (the root match, question 3).
                    val root = r.roots[refused.id]
                    val sym = root?.let { r.held[it] }
                    if (sym != null) openUnder(r, f, listOf(sym), trial = false) else undecryptable(r, f, listOf(Opened.AEAD_FAIL))
                }

                refused?.reason == RefusalReason.DROPPED -> {
                    commit(r, event, peek)
                    keep(r, f)
                    apply(r, SessionEvent.Undecryptable(f.fid.toLong(), listOf(TrialOutcome.NO_SESSION), names = refused.id, now = r.now))
                }

                refused?.reason == RefusalReason.LOCK -> {
                    commit(r, event, peek)
                    keep(r, f)
                    apply(r, SessionEvent.DowngradeRefused(f.fid.toLong(), r.now, init.root.id, init.flagged))
                }

                else -> {
                    // UNSIGNED (and anything else refused): the frame sits in our own custody, never offered to us again.
                    commit(r, event, peek)
                    keep(r, f)
                }
            }
            return
        }
        openUnder(r, f, trialSessions(r), trial = true)
    }

    private fun trialSessions(r: Phone): List<SymSession> =
        SessionSet.trialOrder(r.set, r.context(), cfg.policy).mapNotNull { id -> r.roots[id]?.let { r.held[it] } }

    private fun openUnder(
        r: Phone,
        f: Frame,
        candidates: List<SymSession>,
        trial: Boolean,
    ) {
        val outcomes = ArrayList<Opened>()
        var dh = 0
        for ((i, s) in candidates.withIndex()) {
            if (chainFor(s, f) == null) dh++
            val o = tryOpen(r, s, f)
            outcomes += o
            if (o == Opened.OPENED) {
                if (trial) noteTrial(i + 1, dh)
                val fresh = chainFor(s, f) == null
                finishOpen(r, s, f, fresh)
                checkP1(r, f, opened = true)
                return
            }
        }
        if (trial) noteTrial(candidates.size, dh)
        note { "  $r could not open $f: $outcomes" }
        checkP1(r, f, opened = false)
        if (r.inSet) reanswerExact(r, f)
        undecryptable(r, f, outcomes)
    }

    private fun noteTrial(
        aead: Int,
        dh: Int,
    ) {
        stats.trialFrames++
        stats.aeadAttempts += aead
        stats.maxAeadAttempts = maxOf(stats.maxAeadAttempts, aead)
        stats.dhAttempts += dh
        stats.maxDhAttempts = maxOf(stats.maxDhAttempts, dh)
    }

    /** The receive row the ladder reads for [f] under [s]: by epoch number, and by the epoch key too with [ModelConfig.ekRows]. */
    private fun chainFor(
        s: SymSession,
        f: Frame,
    ): SymSession.Chain? =
        if (cfg.ekRows) {
            s.chains[f.se to f.ek]
        } else {
            s.chains.entries
                .firstOrNull { it.key.first == f.se }
                ?.value
        }

    /** The ladder for one session: a stored skipped key, else its live chain for `se`, else a fresh derivation. */
    private fun tryOpen(
        r: Phone,
        s: SymSession,
        f: Frame,
    ): Opened {
        val chain = chainFor(s, f)
        if (chain != null && f.n in chain.skipped) return if (s.root === f.root && chain.ek == f.ek) Opened.OPENED else Opened.AEAD_FAIL
        if (chain != null) {
            if (f.n < chain.next) return Opened.CONSUMED
            return if (s.root === f.root && chain.ek == f.ek) Opened.OPENED else Opened.AEAD_FAIL
        }
        val baseHeld =
            if (f.pe == 0) {
                f.init != null && r.spkHeld.contains(f.init.spk) && (f.init.kem == null || r.kemHeld.contains(f.init.kem))
            } else {
                s.local.containsKey(f.pe)
            }
        if (!baseHeld) return Opened.EPOCH_GONE
        if (f.pe != 0 && s.local[f.pe] != f.peKey) return Opened.AEAD_FAIL
        return if (s.root === f.root) Opened.OPENED else Opened.AEAD_FAIL
    }

    private fun finishOpen(
        r: Phone,
        s: SymSession,
        f: Frame,
        fresh: Boolean,
    ) {
        r.openedFids += f.fid
        s.lastPeerFrameSealedAt = maxOf(s.lastPeerFrameSealedAt, f.sealedAt)
        val chain = chainFor(s, f)
        if (chain == null) {
            // A fresh derivation keeps a key for every index below the frame's, as the engine's ladder does
            // (`RatchetEngine.finishOpen` from index 0; `headerSane` bounds `n` below MAX_EPOCH_MESSAGES).
            val c = SymSession.Chain(f.ek, f.n + 1)
            for (i in 0 until f.n) c.skipped += i
            s.chains[f.se to f.ek] = c
        } else if (f.n in chain.skipped) {
            chain.skipped -= f.n
        } else {
            for (i in chain.next until f.n) chain.skipped += i
            chain.next = f.n + 1
        }
        if (fresh) {
            if (f.se > s.peerBaseSe) {
                s.peerBaseSe = f.se
                s.peerBaseKey = f.ek
            }
        }
        val id =
            r.roots.entries
                .firstOrNull { it.value === s.root }
                ?.key
        if (r.inSet && id != null) {
            var confirms = fresh && s.weStarted && f.pe >= 1 && s.local[f.pe] == f.peKey
            if (confirms) {
                val newestLoss =
                    r.set.sessions
                        .filter { it.heardLoss }
                        .mapNotNull { it.initAt }
                        .maxOrNull()
                if (newestLoss != null && f.sentClock < newestLoss) {
                    tags += "class:late-confirm-after-loss"
                    if (cfg.noLateConfirm) confirms = false
                }
            }
            apply(
                r,
                SessionEvent.FrameOpened(
                    id = id,
                    fresh = confirms || (fresh && !s.weStarted),
                    carriedInit = f.init != null,
                    sentAt = f.sentClock,
                    now = r.now,
                ),
            )
        } else {
            r.classic?.let { c -> if (c.cur === s.root && c.curOwnPending && fresh && f.pe >= 1) c.curOwnPending = false }
        }
        when (val c = f.content) {
            is Content.Dm -> {
                dmOpened += c.msg
                if (f.traveled) dmOpenedByTravel += c.msg else dmOpenedOldStamp += c.msg
                seal(r, Content.Ack(c.msg))
            }

            is Content.Ack -> {
                r.outbox[c.msg]?.acked = true
                r.run?.let { run -> if (c.msg in run.lastBatch) run.batchDue = true }
            }

            Content.Reset -> {}
        }
    }

    private fun undecryptable(
        r: Phone,
        f: Frame,
        outcomes: List<Opened>,
    ) {
        keep(r, f)
        if (!f.signed || !r.inSet) return
        val mapped =
            if (outcomes.isEmpty()) {
                listOf(TrialOutcome.NO_SESSION)
            } else {
                outcomes.map {
                    when (it) {
                        Opened.CONSUMED -> TrialOutcome.CONSUMED
                        Opened.EPOCH_GONE -> TrialOutcome.EPOCH_GONE
                        else -> TrialOutcome.AEAD_FAIL
                    }
                }
            }
        apply(r, SessionEvent.Undecryptable(f.fid.toLong(), mapped, names = null, now = r.now))
    }

    /** Relay-reroot rule 4 by session: frames in our custody carrying the added session's init, oldest first. */
    private fun replayFor(
        r: Phone,
        root: Root,
    ) {
        val frames =
            r.custody.values
                .map { it.first }
                .filter { it.from == r.peer.idx && it.init?.root === root && it.fid !in r.openedFids }
                .sortedBy { it.fid }
        frames.forEach { receive(r, it, fromPark = false, replay = true) }
    }

    // ---------------------------------------------------------------- the core, committed

    private fun apply(
        p: Phone,
        event: SessionEvent,
    ) {
        if (!p.inSet) return
        commit(p, event, SessionSet.step(p.set, event, p.context(), cfg.policy))
    }

    private fun commit(
        p: Phone,
        event: SessionEvent,
        step: SessionStep,
    ) {
        val before = p.set
        if (SessionSet.floorHeldAhead(before, event, p.context(), cfg.policy)) stats.floorHeldAhead++
        p.set = step.set
        noteResealKind(p, before, step)
        val hadLive = before.sessions.any { it.state == SessionState.LIVE }
        if (!hadLive && p.set.sessions.any { it.state == SessionState.LIVE }) p.pairGraceUntil = p.now + 48 * Ms.HOUR
        if (p.set.sessions.size > cfg.policy.cap) fail("P4", "$p holds ${p.set.sessions.size} sessions, cap ${cfg.policy.cap}")
        if (verbose && (event !is SessionEvent.Tick || step.effects.isNotEmpty())) {
            note {
                "$p core ${event::class.simpleName}: ${step.effects} → ${p.set.sessions.joinToString {
                    "${p.roots[it.id] ?: it.id.toString().take(
                        8,
                    )}:${it.state}"
                }}"
            }
        }
        if (event !is SessionEvent.Tick || step.effects.isNotEmpty() || step.set != before) {
            val send = SessionSet.sendSession(step.set, p.context(), cfg.policy)
            recorder?.record(p.idx, event, before, step, p.context(), send, initFacts.takeIf { event is SessionEvent.InitArrived })
        }
        stats.maxSetSize = maxOf(stats.maxSetSize, p.set.sessions.size)
        longestDroppedList = maxOf(longestDroppedList, p.set.dropped.size)
        for (e in step.effects) {
            when (e) {
                is SessionEffect.Dropped -> {
                    stats.drops++
                    p.roots.remove(e.id)?.let { root ->
                        p.held.remove(root)
                        if (e.reason == DropReason.AGE) droppedByAge[p.idx] += root
                        if (e.reason == DropReason.AGE || e.reason == DropReason.CAP) droppedAgeOrCapAt[p.idx][root] = t
                    }
                }

                is SessionEffect.LossHeard -> {
                    stats.lossesHeard++
                    lossHeardTimes[p.idx] += t
                }

                is SessionEffect.Reseal -> {
                    p.resealDue = true
                }

                is SessionEffect.Confirmed -> {
                    val ours = p.set.session(e.id)
                    if (cfg.declarerReseal && ours != null && ours.ours && ours.flagged) {
                        p.resealDue = true
                        p.resealLoss = true
                    }
                }

                else -> {}
            }
        }
        trackAnchorRows()
        if (!ticking) observer?.observe(this, WorldPoint.Stepped(p.idx, event))
    }

    /**
     * Keeps each phone's [Phone.anchorRow] as production's reconcile (`MeshManager.reconcileScopeAnchorsLocked`,
     * `DmScopeAnchors.reconcile`) does. A classical phone's row is its current root once that isn't our own pending reset
     * (its export is then `confirmed`), which otherwise keeps the row. A set phone's is [trackSetRow]'s. Every confirmed
     * write is `writeLive`'s, which rewrites an armed row unarmed: the restore's arm ends there, whichever session it names.
     */
    private fun trackAnchorRows() {
        for (p in phones) {
            if (p.inSet) {
                trackSetRow(p)
            } else {
                p.classic
                    ?.takeIf { !it.curOwnPending }
                    ?.cur
                    ?.let { writeLive(p, it) }
            }
            // `DmScopeAnchors.prune`, after the pass's writes: a row armed past any window a restore sets plus a day's slack
            // is deleted, armed or not (a clock stepped back more than a day after the restore; §13 names the limit).
            if (armedTooFar(p)) {
                p.anchorsUntil = Long.MIN_VALUE
                p.anchorRow = null
            }
        }
    }

    /** `DmScopeAnchors.writeLive`: the row names [root], unarmed. */
    private fun writeLive(
        p: Phone,
        root: Root,
    ) {
        p.anchorRow = root
        p.anchorsUntil = Long.MIN_VALUE
    }

    /**
     * A set peer's row (§11), `RatchetSessions.setExport` and `seedAnchor` read literally:
     * - **No keyed session:** `setExport` exports nothing, and the reconcile's prune deletes the row unless it is armed.
     * - **Revision 158:** outside the standing (`PeerSessions.standing`: a declaration of ours, or a state loss), with a
     *   confirmed session held (production's reconcile reads only `confirmed` exports), the row names the first live session
     *   in §5's order ([SendRules.firstLive]), else the unit anchor (the first unit session keyed, else the first keyed).
     *   That write disarms an armed row.
     * - **Revision 161:** for the whole standing, a stored row stays as it is, armed or not.
     * - **Revision 162:** with no row stored, while the standing holds or the peer holds no confirmed session, one is written
     *   ([ModelConfig.seedRow]): the first live session in §5's order as if no standing held, else the declared session, else
     *   our own first unconfirmed start in that order. A stored row is kept there. Without it a backup taken in a standing
     *   after a reinstall carried no anchor (seed 53).
     * - **Otherwise** (no standing, nothing confirmed, nothing to seed) the prune deletes an unarmed row.
     */
    private fun trackSetRow(p: Phone) {
        val set = p.set
        // `deleteUnarmed`'s test: a row armed too far ahead counts as armed here, and the prune after this pass deletes it.
        val armed = p.now < p.anchorsUntil
        val keyed = set.sessions.filter { p.roots[it.id] != null }
        if (keyed.isEmpty()) {
            if (!armed) p.anchorRow = null
            return
        }
        val confirmed = keyed.any { !(it.ours && it.state == SessionState.PENDING) }
        if (!set.standing && confirmed) {
            val unitAnchor = RelayUnit.REVISION_118.unit(set, p.context()).firstOrNull { p.roots[it] != null } ?: keyed.first().id
            val id = SendRules.firstLive(set)?.id?.takeIf { p.roots[it] != null } ?: unitAnchor
            writeLive(p, checkNotNull(p.roots[id]))
            return
        }
        val seed =
            set.sessions.filter { it.state == SessionState.LIVE }.minWithOrNull(SendRules.candidateOrder)
                ?: set.declared?.let { set.session(it) }
                ?: set.sessions.filter { it.ours && it.state == SessionState.PENDING }.minWithOrNull(SendRules.candidateOrder)
        val seedRoot = seed?.let { p.roots[it.id] }?.takeIf { cfg.seedRow }
        if (seedRoot != null) {
            if (p.anchorRow == null) p.anchorRow = seedRoot
            return
        }
        if (set.standing) return
        if (!armed) p.anchorRow = null
    }

    /**
     * Whether the re-seal a committed [step] emits runs for a loss (revision 63's P5 accounting), and how long the burst
     * bound held a deferred one. A heard loss and G2 (a confirmation that ends our standing declaration) request a re-seal
     * for a loss; an overtaken, stale or lock-refused flagged init requests one without. A deferred request keeps its kind
     * until the minute's re-seal runs, which covers every request deferred in it. When the sweep emits the deferred re-seal
     * and the step's own request then waits on the new minute, the emitted one is the old deferral's.
     */
    private fun noteResealKind(
        p: Phone,
        before: PeerSessions,
        step: SessionStep,
    ) {
        val lossStep =
            step.effects.any { it is SessionEffect.LossHeard || (it is SessionEffect.Confirmed && before.declared == it.id) }
        val deferredNow = step.set.resealDeferred
        if (step.effects.any { it is SessionEffect.Reseal }) {
            if (p.deferredLoss || (lossStep && !deferredNow)) p.resealLoss = true
            p.deferredLoss = lossStep && deferredNow
            endHold(p)
            if (deferredNow) p.deferredSince = t
        } else if (deferredNow) {
            if (lossStep) p.deferredLoss = true
            if (p.deferredSince == Long.MIN_VALUE) p.deferredSince = t
        }
    }

    /** A deferred re-seal ran: its hold, from the deferral (true time). */
    private fun endHold(p: Phone) {
        val since = p.deferredSince
        if (since == Long.MIN_VALUE) return
        p.deferredSince = Long.MIN_VALUE
        val hold = t - since
        stats.deferredReseals++
        stats.deferredHoldMs += hold
        stats.maxDeferredHoldMs = maxOf(stats.maxDeferredHoldMs, hold)
        if (hold > Ms.HOUR) {
            stats.deferredOver1h++
            stats.deferredOver1hMs += hold
        }
    }

    private fun noteAdded(
        p: Phone,
        root: Root,
        id: SessionId,
    ) {
        stats.adds++
        if (root in heldBeforeWipe[p.idx]) tags += "readd-after-wipe"
        p.roots[id] = root
        val key = Triple(p.idx, p.epoch, root)
        val before = added[key]
        // Revision 25: no clock expires a dropped id, so any second add of a root in one wipe epoch is P4 (the window
        // the 48 h expiry allowed, ageMs past it, went with it; this is the old `nottl` row's check).
        if (before != null) {
            fail("P4", "$p added $root twice in one wipe epoch (first at ${before - T0}, again at ${t - T0})")
        }
        added[key] = t
    }

    // ---------------------------------------------------------------- sealing

    private fun write(p: Phone) {
        val msg = newMsg(p)
        p.outbox[msg] = Sent(msg, p.now)
        seal(p, Content.Dm(msg, p.now))
    }

    private fun newMsg(p: Phone): Int {
        val msg = ++msgSeq
        dmSender[msg] = p.idx
        return msg
    }

    private fun seal(
        p: Phone,
        content: Content,
    ) {
        if (!p.knowsPeer) {
            p.waiting += content
            return
        }
        // Revision 42: a seal toward a peer §1 admits enters it.
        if (!p.inSet && p.admitted && p.ready) enterSet(p)
        if (!p.inSet) return sealClassic(p, content)
        when (val choice = SessionSet.sendSession(p.set, p.context(), cfg.policy)) {
            is SendChoice.Seal -> {
                sealUnder(p, checkNotNull(p.roots[choice.id]), content, initOf(p, choice.id))
            }

            SendChoice.Start -> {
                val root = start(p, flagged = false)
                sealUnder(p, root, content, initOf(p, root.id))
            }

            SendChoice.Wait -> {
                p.waiting += content
                if (!p.pinnedPq) schedule(p, rnd.nextLong(Ms.MIN, 2 * Ms.HOUR), Scheduled.What.PQKEYS)
            }

            SendChoice.NotSent -> {
                error("the model only sends frames that carry an init")
            }
        }
    }

    private fun initOf(
        p: Phone,
        id: SessionId,
    ): InitInfo? {
        val s = p.set.sessions.firstOrNull { it.id == id } ?: return null
        if (s.state != SessionState.PENDING || !s.ours) return null
        val root = checkNotNull(p.roots[id])
        return InitInfo(root, s.flagged, root.at, s.prekeys?.spk ?: p.peerSpkView, s.prekeys?.kem)
    }

    private fun start(
        p: Phone,
        flagged: Boolean,
    ): Root {
        // A set phone's init `at` is the draw of the seal that mints it (revision 147).
        val at = if (p.inSet) drawStamp(p).also { p.startStamp = it } else p.now
        val root = newRoot(p.idx, Kind.POST_QUANTUM, at)
        p.roots[root.id] = root
        p.held[root] = SymSession(root, weStarted = true)
        apply(
            p,
            SessionEvent.Started(
                alias = root.alias,
                kind = Kind.POST_QUANTUM,
                flagged = flagged,
                prekeys = Prekeys(p.peerSpkView, p.peerKemView),
                at = at,
                rootTag = root.tag,
            ),
        )
        return root
    }

    private fun sealUnder(
        p: Phone,
        root: Root,
        content: Content,
        init: InitInfo?,
    ) {
        val s = checkNotNull(p.held[root])
        val turnaround = s.peerBaseSe > 0 && s.sendPe != s.peerBaseSe
        // The draw stays where it was, so a run's random sequence only changes once an epoch fills (FSR's 200, as
        // `RatchetEngine.needsNewEpoch` rotates).
        if (s.sendEk == 0 || turnaround || rnd.nextInt(20) == 0 || s.sendN >= MAX_EPOCH_MESSAGES) {
            s.sendSe += 1
            s.sendEk = ++keySeq
            keyMintedAt[s.sendEk] = t
            s.local[s.sendSe] = s.sendEk
            s.sendN = 0
            s.sendPe = s.peerBaseSe
            s.sendPeKey = s.peerBaseKey
        }
        val f =
            Frame(
                fid = ++fidSeq,
                from = p.idx,
                to = p.peer.idx,
                root = root,
                init = init,
                se = s.sendSe,
                ek = s.sendEk,
                pe = s.sendPe,
                peKey = s.sendPeKey,
                n = s.sendN++,
                signed = true,
                content = content,
                sealedAt = t,
                sentClock = if (p.inSet) p.startStamp?.also { p.startStamp = null } ?: drawStamp(p) else stampFor(p, content),
                senderSawPostWipe = s.lastPeerFrameSealedAt > p.peer.lastWipeAt,
            )
        f.mintsInit = init != null && mintedInits.add(init.root)
        (content as? Content.Dm)?.let { dm ->
            f.keptOriginal = f.sentClock == dm.sentAt && p.now != dm.sentAt
            p.outbox[dm.msg]?.lastCopyAt = f.sentClock
        }
        p.roots.entries
            .firstOrNull { it.value === root }
            ?.key
            ?.let { id -> if (p.inSet) apply(p, SessionEvent.Sealed(id, p.now)) }
        post(p, f)
    }

    /**
     * Revision 147, §8: one stamp per seal from the phone's source toward its peer, the port's [StampSource]: the clock as
     * read once it stepped back ([StampSource.isStepBack]), else `max(clock, last + 1)`.
     */
    private fun drawStamp(p: Phone): Long {
        val clock = p.now
        val last = p.stampLast
        val mark = last?.let { StampMark(it, p.stampLastClock ?: it) }
        val stamp = StampSource.draw(mark, clock)
        p.stampLast = stamp
        p.stampLastClock = clock
        return stamp
    }

    /**
     * The frame's `sentAt` (revisions 68 and 80). Between set peers, a DM's re-send and a first send that goes out more than
     * the skew bound after the DM was written take this phone's clock now, the DM's time riding inside; a first send inside
     * the bound keeps the DM's time. Outside the set, every frame of a DM keeps the DM's time, as FSR §7 does today. Every
     * other frame is stamped now.
     */
    private fun stampFor(
        p: Phone,
        content: Content,
    ): Long {
        val dm = content as? Content.Dm ?: return p.now
        if (!p.inSet) return dm.sentAt
        val first = dmFrames[dm.msg].isNullOrEmpty()
        return if (first && p.now - dm.sentAt in 0..SKEW_MS) dm.sentAt else p.now
    }

    private fun afterChange(p: Phone) {
        watchOpenable(p)
        if (p.resealDue) {
            p.resealDue = false
            reseal(p)
        }
        // The core holds every owed declaration but a state loss's outside the set (revisions 28 and 30): its
        // `owedDeclaration` is minted in its own frame as soon as this phone is ready, and the flagged start clears it. A
        // heard loss leaves it owed (revision 181). An owed state loss mints first and is that declaration.
        if (p.lossOwed && p.knowsPeer && (!p.inSet || p.ready)) {
            p.lossOwed = false
            declare(p, stateLoss = true, held = true)
        } else if (p.inSet && p.set.owedDeclaration != null && p.knowsPeer && p.ready) {
            declare(p, stateLoss = false)
        }
        if (p.waiting.isEmpty()) return
        if (!p.knowsPeer) return
        if (p.inSet && SessionSet.sendSession(p.set, p.context(), cfg.policy) == SendChoice.Wait) return
        val queued = p.waiting.toList()
        p.waiting.clear()
        queued.forEach { seal(p, it) }
    }

    // ---------------------------------------------------------------- losses

    private fun declare(
        p: Phone,
        stateLoss: Boolean,
        onDemand: Boolean = false,
        held: Boolean = false,
    ) {
        if (p.knowsPeer && p.inSet && (onDemand || (held && p.set.declared != null)) && foldsOnDemand(p)) return
        if (!p.knowsPeer || (p.inSet && !p.ready)) {
            // Another cause's debt stays in the core's `owedDeclaration`; only a state loss is owed here.
            if (stateLoss) p.lossOwed = true
            return
        }
        stats.lossesDeclared++
        if (!stateLoss && (p.peer.lastWipeAt == Long.MIN_VALUE || t - p.peer.lastWipeAt > 2 * Ms.DAY)) stats.lossesDeclaredFalse++
        if (!p.inSet) return classicReset(p)
        val root = start(p, flagged = true)
        sealUnder(p, root, Content.Reset, initOf(p, root.id))
    }

    /**
     * Revision 175 as amended (§6): the user's on-demand reset toward a set peer, as `RatchetSessions.foldOnDemand` reads it,
     * on the set as a Tick now would leave it. Owed, it folds into the debt and sends nothing; standing for under a minute
     * (a clock stepped back by up to the skew bound included), it folds into the declaration with one ctl-1 frame under the
     * declared session. Either way nothing is minted, and readiness isn't read. True when it folded. A reset the caller held
     * until ready (a [Phone.lossOwed] with a declaration standing, so no wipe's) folds the same way when it fires. The
     * trace's `stateLoss` `onDemand` step names it, with no `Started` after it.
     */
    private fun foldsOnDemand(p: Phone): Boolean {
        val peek = SessionSet.step(p.set, SessionEvent.Tick(p.now), p.context(), cfg.policy).set
        return when (SessionSet.onDemandReset(peek, p.now)) {
            OnDemandReset.MINT -> {
                false
            }

            OnDemandReset.FOLD_INTO_DEBT -> {
                tags += "reset-folded-debt"
                true
            }

            OnDemandReset.FOLD_INTO_STANDING -> {
                tags += "reset-folded"
                seal(p, Content.Reset)
                true
            }
        }
    }

    /**
     * A re-seal the core asked for starts a run over every DM to the peer unacked now, replacing one still going (§6, "How a
     * re-seal runs", revision 68). The peer's ✓✓ bounds it, not a clock (revision 64): its first batch goes now, and each
     * next one at the first pass after a ✓✓ for any DM of the last ([resealBatch]).
     */
    private fun reseal(p: Phone) {
        val loss = p.resealLoss
        p.resealLoss = false
        p.lastResealAt = p.now
        p.run?.let { closeRun(p, it, RunEnd.REPLACED) }
        dropSecondPasses(p)
        val run =
            ResealRun(
                loss,
                p.outbox.values
                    .filter { !it.acked }
                    .map { it.msg },
            )
        p.run = run
        stats.resealRuns++
        if (run.dms.isEmpty()) stats.resealRunsEmpty++
        resealBatch(p, run)
    }

    /**
     * One batch of [run]: the newest [RESEAL_BATCH] of its DMs still unacked and not yet sealed in it, sealed again under the
     * send session on a fresh `sentAt`, each carrying its original time inside. With none left after it, the run ends.
     * Property 5's cover (revision 63): a run for a loss covers each DM its batches seal; a run without one covers a DM only
     * once its copy could have opened ([coverOpenable]). Only the lost-outbox edge reads that cover, since revision 64
     * removed the 48 h edge with the window.
     */
    private fun resealBatch(
        p: Phone,
        run: ResealRun,
    ) {
        run.batchDue = false
        val left = run.dms.filter { msg -> p.outbox[msg]?.acked == false && msg !in run.sealed }
        val batch = left.takeLast(RESEAL_BATCH)
        if (batch.isNotEmpty()) {
            run.batches++
            run.dmCount += batch.size
            run.sealed += batch
            run.lastBatch = batch.toSet()
            stats.resealBatches++
            stats.reseals += batch.size
            stats.maxResealBatch = maxOf(stats.maxResealBatch, batch.size)
            val sent = batch.map { checkNotNull(p.outbox[it]) }
            for (s in sent) {
                if (run.loss) {
                    if (s.resealedAt == Long.MIN_VALUE) s.resealedAt = t
                } else {
                    p.resealWithoutLoss += s.msg
                }
            }
            // dmgw's second pass keeps only ids a carrier can still be serving: the latest copy's `sentAt` inside custody's
            // TTL plus the 5 min skew (revision 69). Read before this batch restamps them.
            val again = sent.filter { p.now - it.lastCopyAt <= CUSTODY_TTL_MS + SKEW_MS }.map { it.msg }
            stats.secondPassSkipped += sent.size - again.size
            sent.forEach { seal(p, Content.Dm(it.msg, it.sentAt)) }
            if (again.isNotEmpty()) p.secondPasses += SecondPass(p.now + SECOND_PASS_MS, again.toSet(), run.loss)
        }
        if (batch.size == left.size) closeRun(p, run, RunEnd.ENDED)
    }

    /** Why a run stopped: none left, a new run, a restore or reinstall, or still waiting on a ✓✓ once settled. */
    private enum class RunEnd { ENDED, REPLACED, WIPED, OPEN }

    private fun closeRun(
        p: Phone,
        run: ResealRun,
        why: RunEnd,
    ) {
        if (p.run === run) p.run = null
        stats.maxBatchesPerRun = maxOf(stats.maxBatchesPerRun, run.batches)
        stats.maxResealRun = maxOf(stats.maxResealRun, run.dmCount)
        when (why) {
            RunEnd.ENDED -> stats.resealRunsEnded++
            RunEnd.REPLACED -> stats.resealRunsReplaced++
            RunEnd.WIPED -> stats.resealRunsWiped++
            RunEnd.OPEN -> stats.resealRunsOpenAtEnd++
        }
        if (why != RunEnd.ENDED && run.dms.any { p.outbox[it]?.acked == false && it !in run.sealed }) stats.resealRunsGated++
    }

    /**
     * dmgw's second pass (ADR 2026-10.dmgw; revision 69's filter at the batch): at its time, on this phone's clock as the
     * port's 60 s tick reads it, each recorded id still unacked is sealed once more under the send session on a fresh
     * stamp. It records nothing, so it can't re-arm.
     */
    private fun secondPass(p: Phone) {
        val due = p.secondPasses.filter { p.now >= it.dueAt }
        if (due.isEmpty()) return
        p.secondPasses.removeAll(due)
        for (pass in due) {
            val left = p.outbox.values.filter { it.msg in pass.ids && !it.acked }
            if (left.isEmpty()) continue
            stats.secondPasses++
            stats.secondPassDms += left.size
            if (!pass.loss) left.forEach { p.resealWithoutLoss += it.msg }
            left.forEach { seal(p, Content.Dm(it.msg, it.sentAt)) }
        }
    }

    private fun dropSecondPasses(p: Phone) {
        stats.secondPassDropped += p.secondPasses.size
        p.secondPasses.clear()
    }

    /**
     * Revision 69: an exact copy of a DM this phone opened (the ratchet's DUPLICATE: the same frame again, after a restart
     * cleared the seen set) draws its ✓✓ again at most once per (id, this phone's send session). The record lives in
     * memory, as 8hn6's ledger may, and the model doesn't bound it.
     */
    private fun reanswerExact(
        r: Phone,
        f: Frame,
    ) {
        val dm = f.content as? Content.Dm ?: return
        if (f.fid !in r.openedFids || dm.msg !in dmOpened) return
        val s = r.held[f.root] ?: return
        if (tryOpen(r, s, f) != Opened.CONSUMED) return
        val send = (SessionSet.sendSession(r.set, r.context(), cfg.policy) as? SendChoice.Seal)?.id
        if (!r.reanswered.add(dm.msg to send)) {
            stats.exactReanswersRefused++
            return
        }
        stats.exactReanswers++
        seal(r, Content.Ack(dm.msg))
    }

    // ---------------------------------------------------------------- wipes, rotation

    private fun wipe(
        p: Phone,
        kind: WipeKind,
    ) {
        if (kind == WipeKind.RESTART) {
            p.seen.clear()
            // The run's progress lives in memory: it begins again at the next pass, and the peer drops the copies it holds.
            p.run?.let { run ->
                run.sealed.clear()
                run.lastBatch = emptySet()
                run.batchDue = true
                stats.resealRunsRestarted++
            }
            // dmgw's pending pass and the exact copies' record live in memory too.
            dropSecondPasses(p)
            p.reanswered.clear()
            if (p.inSet) apply(p, SessionEvent.Restarted(p.now))
            return
        }
        heldBeforeWipe[p.idx] += p.held.keys
        wipeTimes[p.idx] += t
        tags += "wipe-${kind.name.lowercase()}"
        p.epoch++
        p.lastWipeAt = t
        // The stamp source's mark goes with the set's rows (revision 147): the wipe's declaration covers that.
        p.stampLast = null
        p.stampLastClock = null
        p.startStamp = null
        // A restore or a reinstall drops a deferred re-seal with the set (revision 63), and a run still going (revision 68).
        p.run?.let { closeRun(p, it, RunEnd.WIPED) }
        dropSecondPasses(p)
        p.reanswered.clear()
        if (p.deferredSince != Long.MIN_VALUE) stats.deferredLostToWipe++
        p.deferredSince = Long.MIN_VALUE
        p.deferredLoss = false
        p.set = PeerSessions.EMPTY
        p.classic = null
        p.held.clear()
        p.shelved.clear()
        p.resealWithoutLoss.clear()
        p.roots.clear()
        p.seen.clear()
        p.openedFids.clear()
        p.custody.clear()
        p.ledger.clear()
        p.parked.clear()
        p.waiting.clear()
        // A reinstall that kept its pins tells the core of no state loss: its reset is FSR §7's, riding its next frame.
        if (kind != WipeKind.REINSTALL_PINNED) recorder?.stateLoss(p.idx, kind.name.lowercase(), p.now)
        when (kind) {
            WipeKind.RESTORE -> {
                // Android carries its answered-init record in the backup (crypto-reviewer's (d) for Android): entries
                // answered after the snapshot are lost. The snapshot is taken up to a day before the wipe.
                // Drawn as before and clamped after, so the stream doesn't move: a backup is never older than the last
                // reinstall, whose database it would otherwise mix with the pins, the outbox and the record kept since
                // (round 2's F1). Carrying every field from the snapshot is a follow-up.
                val drawn = rnd.nextLong(0, Ms.DAY)
                val back = if (p.lastReinstallAt == Long.MIN_VALUE) drawn else minOf(drawn, t - p.lastReinstallAt)
                val snapshot = p.now - back
                p.answered.removeIf { it.second > snapshot }
                // Membership through an opened v4 init lives in the transient ratchet tables; the pins are backed up.
                p.inSet = p.pinnedPq
                rotate(p)
                // Revision 158: the backup's one anchor row, not every session held at the wipe. The row is in the database,
                // so the restore carries it as of the same snapshot, and it is the restored phone's stored row from here.
                p.anchorRow = p.anchorRows.lastOrNull { it.first <= t - back }?.second
                p.anchors = setOfNotNull(p.anchorRow?.let { scopeOf(it) })
                // dgj2's arm, as production's `DmScopeAnchors.ARM_WINDOW_MS` (revision 152): `arm` arms only a row the backup has.
                p.anchorsUntil = if (p.anchorRow != null) p.now + ANCHOR_ARM_MS else Long.MIN_VALUE
                // `finishRestore`'s `markRestored`, on this phone's clock: §10's entry reads it ([enterSet]).
                p.restoredMarkAt = p.now
                // Report-only: a restore after this phone's own reinstall composes iOS's wcex reinstall with Android's
                // restore, a cross-platform composite neither platform can produce. Never a production strand on its own.
                if (p.lastReinstallAt != Long.MIN_VALUE) tags += "class:reinstall-then-restore"
            }

            WipeKind.REINSTALL -> {
                reinstallTimes[p.idx] += t
                p.lastReinstallAt = t
                // The database goes, the anchor table and the restore mark with it: no row, no arm left from an earlier restore.
                p.anchorRow = null
                p.anchors = emptySet()
                p.anchorsUntil = Long.MIN_VALUE
                p.restoredMarkAt = null
                p.lastResetSentAt = null
                p.inSet = false
                p.pinnedPq = false
                p.ready = false
                p.knowsPeer = false
                p.outbox.values.forEach { lostOutbox[it.msg] = it.resealedAt }
                p.outbox.clear()
                p.outboxLostAt = t
                schedule(p, rnd.nextLong(Ms.MIN, 6 * Ms.HOUR), Scheduled.What.PROFILE)
                schedule(p, rnd.nextLong(Ms.HOUR, 24 * Ms.HOUR), Scheduled.What.PQKEYS)
            }

            WipeKind.RESTART -> {}

            WipeKind.REINSTALL_PINNED -> {
                // Revision 76's order: the database goes (the set, the §7 row, the outbox), the Keychain stays (the pins and
                // prekeys). §1 still admits the peer, so a seal or FSR §7's count of three enters it; nothing is declared
                // until then, as iOS's report has it ("dark until S's user wrote").
                reinstallTimes[p.idx] += t
                p.lastReinstallAt = t
                // The anchor table and the restore mark are database rows too (round 2's F3).
                p.anchorRow = null
                p.anchors = emptySet()
                p.anchorsUntil = Long.MIN_VALUE
                p.restoredMarkAt = null
                p.lastResetSentAt = null
                p.inSet = false
                p.admitted = p.pinnedPq
                p.outbox.values.forEach { lostOutbox[it.msg] = it.resealedAt }
                p.outbox.clear()
                p.outboxLostAt = t
                afterChange(p)
                return
            }
        }
        if (p.inSet) {
            apply(p, SessionEvent.Wiped(p.now))
            if (p.answered.isNotEmpty()) {
                apply(p, SessionEvent.RestoredAnswered(p.answered.map { it.first }, p.now))
            }
        } else {
            p.stateLostOutside = true
        }
        p.lossOwed = true
        afterChange(p)
    }

    private fun rotate(p: Phone) {
        p.prekeyAt = p.now
        stats.prekeyRotations++
        p.spkCurrent += 1
        p.spkHeld += p.spkCurrent
        while (p.spkHeld.size > SPK_KEEP) p.spkHeld.remove(p.spkHeld.first())
        p.kemCurrent += 1
        p.kemHeld += p.kemCurrent
        while (p.kemHeld.size > SPK_KEEP) p.kemHeld.remove(p.kemHeld.first())
        schedule(p.peer, radioDelay(), Scheduled.What.PROFILE)
    }

    // ---------------------------------------------------------------- the set's entry and the §7 machine

    private fun enterSet(p: Phone) {
        if (p.inSet) return
        p.admitted = false
        p.unreadable.clear()
        val c = p.classic
        val lost = stateLostAtEntry(p)
        val rows = ArrayList<MigratedSession>()
        if (c != null) {
            c.cur?.let { r ->
                rows +=
                    MigratedSession(
                        rootTag = r.tag,
                        kind = r.kind,
                        ours = r.starter == p.idx,
                        pending = c.curOwnPending,
                        // A peer-started root, and (revision 53) our own unconfirmed init, take the row's time as `at`.
                        at = if (r.starter != p.idx || c.curOwnPending) r.at else null,
                        expiresAt = null,
                        // Our own unconfirmed init keeps the prekeys it names (§10): a post-quantum init always names a KEM
                        // prekey, a classical one none.
                        prekeys = if (r.starter == p.idx && c.curOwnPending) c.curPrekeys ?: mintPrekeys(p, r.kind) else null,
                        // Revisions 41 and 47: our own unconfirmed init the row marks as a reset (our reset, with a previous
                        // root draining behind it, as `pendingResetInit` reads it; or this phone lost its state outside the
                        // set) enters as the declared session. A migrated or crossing previous root alone is not a reset.
                        flagged = r.starter == p.idx && c.curOwnPending && ((c.flaggedNext && c.prev != null) || lost),
                    )
            }
            c.prev?.let { r ->
                rows += MigratedSession(r.tag, r.kind, ours = r.starter == p.idx, pending = false, at = null, expiresAt = c.prevUntil)
            }
        }
        // §7 here has no heuristic, so its row carries only the reset stamp.
        p.set = SessionSet.migrate(rows, p.now, cfg.policy, stateLost = lost, lastResetSentAt = p.lastResetSentAt)
        recorder?.entered(p.idx, rows, p.set, p.now, lost, p.lastResetSentAt)
        p.lastResetSentAt = null
        p.stateLostOutside = false
        // `clearRestored`: the set carries the loss from here, or it was answered.
        p.restoredMarkAt = null
        p.inSet = true
        p.classic = null
        if (p.answered.isNotEmpty()) {
            apply(p, SessionEvent.RestoredAnswered(p.answered.map { it.first }, p.now))
        }
        // Map the migrated ids to roots by tag.
        for (s in p.set.sessions) {
            val root = p.held.keys.firstOrNull { it.tag == s.rootTag } ?: continue
            p.roots[s.id] = root
        }
        shelveOutside(p, p.roots.values.toSet())
    }

    /**
     * `RatchetSessions.stateLostAt`, read literally (round 2's F4): no state loss once our own initiator row is confirmed (our
     * restore reset was answered); else a restore's loss stands while its mark is younger than [RESTORED_MARK_TTL_MS] on this
     * phone's clock, or its anchor is still [armed]. `restoreResetsAwaitingPq`, the in-memory hold, isn't modelled: the mark
     * covers it but past 30 days without a restart. A [WipeKind.REINSTALL]'s loss (no [Phone.restoredMarkAt]) stands at entry: that wipe is
     * iOS's wcex reinstall, for which §10 marks a loss (the supervisor's ruling after model round 2). Android's only
     * same-identity analogue is a lost database key, which reaches revisions 161 and 162's rows only through a later
     * restore, the only wipe that arms one. That reinstall's loss never expires while the phone
     * stays outside the set: iOS's reinstall mark lapses 48 h after its stamp, and the model keeps it (§10).
     */
    private fun stateLostAtEntry(p: Phone): Boolean {
        if (!p.stateLostOutside) return false
        val c = p.classic
        if (c?.cur?.starter == p.idx && !c.curOwnPending) return false
        val markAt = p.restoredMarkAt ?: return true
        return p.now - markAt <= RESTORED_MARK_TTL_MS || armed(p)
    }

    private fun classicInit(
        p: Phone,
        root: Root,
    ): InitInfo? {
        val c = p.classic ?: return null
        if (c.cur !== root || !c.curOwnPending) return null
        // Every frame of one init names the prekeys the init named when it was minted (as `initOf` does after entry).
        return InitInfo(root, c.flaggedNext, root.at, c.curPrekeys?.spk ?: p.peerSpkView, c.curPrekeys?.kem)
    }

    private fun sealClassic(
        p: Phone,
        content: Content,
    ) {
        val c = p.classic ?: Classic(cur = null, curOwnPending = false).also { p.classic = it }
        if (c.cur == null) {
            val root = newRoot(p.idx, Kind.CLASSICAL, p.now)
            p.held[root] = SymSession(root, weStarted = true)
            c.cur = root
            c.curOwnPending = true
            c.curPrekeys = mintPrekeys(p, root.kind)
        }
        val root = checkNotNull(c.cur)
        sealUnder(p, root, content, classicInit(p, root))
    }

    /** The peer's prekeys our own init names as it is minted: a post-quantum init always names a KEM prekey, a classical one none. */
    private fun mintPrekeys(
        p: Phone,
        kind: Kind,
    ): Prekeys = Prekeys(p.peerSpkView, if (kind == Kind.POST_QUANTUM) p.peerKemView else null)

    /**
     * FSR §7's reset by a phone outside the set: a new own root, with the current one draining as `prev` for 48 h.
     *
     * Known model simplification: a reset over our own still-unanswered reset sets `prev` to that first reset's root, while
     * main keeps the drained original root in the slot (j67x). Changing it here would move the trace.
     */
    private fun classicReset(p: Phone) {
        val c = p.classic ?: Classic(cur = null, curOwnPending = false).also { p.classic = it }
        c.cur?.let { old ->
            c.prev = old
            c.prevUntil = p.now + 48 * Ms.HOUR
        }
        val root = newRoot(p.idx, Kind.CLASSICAL, p.now)
        p.held[root] = SymSession(root, weStarted = true)
        c.cur = root
        c.curOwnPending = true
        c.curPrekeys = mintPrekeys(p, root.kind)
        c.flaggedNext = true
        p.lastResetSentAt = p.now
        sealUnder(p, root, Content.Reset, classicInit(p, root))
    }

    private fun receiveClassic(
        r: Phone,
        f: Frame,
    ) {
        val c = r.classic ?: Classic(cur = null, curOwnPending = false).also { r.classic = it }
        val init = f.init
        if (init != null && r.held[init.root] == null && f.signed && r.spkHeld.contains(init.spk)) {
            val incoming = init.root
            val adopt =
                when {
                    c.cur == null -> true
                    c.curOwnPending -> r.idx > r.peer.idx
                    else -> init.flagged
                }
            if (adopt) {
                c.cur?.let { old ->
                    c.prev = old
                    c.prevUntil = r.now + 48 * Ms.HOUR
                }
                c.cur = incoming
                c.curOwnPending = false
                c.curPrekeys = null
                c.flaggedNext = false
                // §7 answers a peer's reset with dmgw's re-seal, as ctl 1 does today: a loss.
                if (init.flagged) {
                    r.resealDue = true
                    r.resealLoss = true
                }
            } else {
                c.prev = incoming
                c.prevUntil = r.now + 48 * Ms.HOUR
            }
            r.held[incoming] = r.shelved.remove(incoming) ?: SymSession(incoming, weStarted = false)
            shelveOutside(r, listOfNotNull(c.cur, c.prev).toSet())
        }
        val candidates = listOfNotNull(c.cur, c.prev).mapNotNull { r.held[it] }
        for (s in candidates) {
            if (tryOpen(r, s, f) == Opened.OPENED) {
                finishOpen(r, s, f, fresh = chainFor(s, f) == null)
                afterChange(r)
                return
            }
        }
        keep(r, f)
        if (r.admitted && f.signed && f.init == null) countUnreadable(r, f)
    }

    /**
     * Revision 77 §1: FSR §7's count toward a peer §1 admits with no set rows. At three distinct frames the peer enters with
     * none, and the core takes [SessionEvent.OweUnreadable], which owes the heuristic's declaration under its guards and
     * stamps the floor; [afterChange] mints it once this phone is ready. The port's `RatchetSessions.oweUnreadableOnEntry`.
     */
    private fun countUnreadable(
        r: Phone,
        f: Frame,
    ) {
        r.unreadable += f.fid
        if (r.unreadable.size < cfg.policy.undecryptableThreshold) return
        r.unreadable.clear()
        stats.oweUnreadable++
        enterSet(r)
        apply(r, SessionEvent.OweUnreadable(r.now))
        afterChange(r)
    }

    /**
     * Moves every held session outside [keep] to [Phone.shelved], whole: our own epoch keys and its receive chains stay
     * by root until a wipe (§7's machine shuffles roots through its two slots; production keys neither by slot).
     */
    private fun shelveOutside(
        p: Phone,
        keep: Set<Root>,
    ) {
        val out = p.held.entries.filter { it.key !in keep }
        out.forEach { (root, s) ->
            p.held.remove(root)
            p.shelved[root] = s
        }
    }

    private fun dropClassicPrev(p: Phone) {
        val c = p.classic ?: return
        c.prev?.let { p.held.remove(it) }
        c.prev = null
    }

    // ---------------------------------------------------------------- roots

    private fun newRoot(
        starter: Int,
        kind: Kind,
        at: Long,
    ): Root {
        while (true) {
            val root = Root(rnd.nextBytes(32), rnd.nextLong(), starter, kind, at)
            rootMintedAt[root] = t
            val order = cfg.idOrder ?: return root
            val low = root.id.toString()[0] < '8'
            val wantLow = (order == IdOrder.A_SMALLER) == (starter == 0)
            if (low == wantLow) return root
        }
    }

    private fun scopeOf(root: Root): String = "dm:${root.tag}"

    // ---------------------------------------------------------------- the properties

    private fun fail(
        property: String,
        detail: String,
    ) {
        failures += Failure(property, detail, actionIndex)
    }

    /** P1: a frame sealed under a session the receiver holds, sealed after the receiver's last wipe, opens. */
    private fun checkP1(
        r: Phone,
        f: Frame,
        opened: Boolean,
    ) {
        if (opened || f.sealedAt <= r.lastWipeAt || r.held[f.root] == null || !r.inSet) return
        // Based on an epoch the receiver minted before its wipe, sealed before the sender had seen any of the receiver's
        // post-wipe frames under this session: the sender couldn't know. Sealed after it had, it is P1's to judge.
        // Revision 5: a frame sealed against an epoch key the receiver lost in a wipe falls under P5, not P1. Counted, and
        // tagged when the sender had already seen the receiver's post-wipe frames (the stale DH base after a re-add).
        val staleBase = f.pe >= 1 && (keyMintedAt[f.peKey] ?: Long.MIN_VALUE) <= r.lastWipeAt
        if (staleBase) {
            stats.p1StaleBaseExempt++
            (f.content as? Content.Dm)?.let { staleBaseMsgs += it.msg }
            if (f.senderSawPostWipe) tags += "class:stale-base-after-readd"
            return
        }
        val s = checkNotNull(r.held[f.root])
        val outcome = tryOpen(r, s, f)
        if (outcome == Opened.CONSUMED && f.fid in r.openedFids) return
        // Revision 78: a frame under a session its sealer took as edge A's vacuous heard loss is reported apart.
        if (f.root in edgeA[f.from]) {
            stats.p1EdgeA++
            tags += "p1-edge-a"
            note { "P1 edge A: $f did not open at $r: $outcome" }
            return
        }
        fail("P1", "$f did not open at $r, which holds ${f.root}: $outcome")
    }

    /** When the two sides' send sessions last started to differ (true time), or null while they agree. */
    private var splitSince: Long? = null

    /** Lengths of the splits that ended (true ms), and whether one was still open once settled. */
    val splitLengths = ArrayList<Long>()
    var splitOpenAtEnd = false

    /** Splits open when settling began (frozen at that moment), and those that then healed while settling. */
    val splitsOpenAtSettle = ArrayList<Long>()
    var splitsHealedInSettle = 0
    private var settleStartedAt = Long.MIN_VALUE

    private fun sampleSplit() {
        if (!a.inSet || !b.inSet) {
            splitSince = null
            return
        }
        val sa = (SessionSet.sendSession(a.set, a.context(), cfg.policy) as? SendChoice.Seal)?.let { a.roots[it.id] }
        val sb = (SessionSet.sendSession(b.set, b.context(), cfg.policy) as? SendChoice.Seal)?.let { b.roots[it.id] }
        val split = sa != null && sb != null && sa !== sb
        val since = splitSince
        if (split && since == null) splitSince = t
        if (!split && since != null) {
            if (since < settleStartedAt) splitsHealedInSettle++ else splitLengths += t - since
            splitSince = null
        }
    }

    /** P4, after every action. */
    private fun checkAlways() {
        sampleSplit()
        for (p in phones) {
            if (!p.inSet) continue
            val ids =
                p.set.sessions
                    .map { it.id }
                    .toSet()
            if (p.roots.keys != ids) fail("MODEL", "$p maps ${p.roots.keys.size} ids, its set holds ${ids.size}")
            if (p.held.keys != p.roots.values.toSet()) fail("MODEL", "$p holds crypto for roots its set doesn't hold")
        }
    }

    /** P2, P3 and P5 once settled. */
    private fun checkQuiescent() {
        sampleSplit()
        splitOpenAtEnd = splitSince != null
        countRunFacts()
        for ((idA, root) in a.roots) {
            val idB =
                b.roots.entries
                    .firstOrNull { it.value === root }
                    ?.key ?: continue
            if (idA != idB) tags += "class:two-ids"
        }
        if (a.inSet && b.inSet) {
            val sa = SessionSet.sendSession(a.set, a.context(), cfg.policy)
            val sb = SessionSet.sendSession(b.set, b.context(), cfg.policy)
            val ra = (sa as? SendChoice.Seal)?.let { a.roots[it.id] }
            val rb = (sb as? SendChoice.Seal)?.let { b.roots[it.id] }
            if (ra == null || rb == null) {
                fail("P2", "no send session once settled: a=$sa b=$sb")
            } else {
                if (b.held[ra] == null) fail("P2", "a's send session $ra is not held by b (${b.held.keys})")
                if (a.held[rb] == null) fail("P2", "b's send session $rb is not held by a (${a.held.keys})")
                if (ra !== rb) fail("P3", "a sends under $ra, b under $rb")
            }
        } else {
            fail("P2", "a side is outside the set once settled (a in=${a.inSet}, b in=${b.inSet})")
        }
        for (msg in dmDelivered.sorted()) {
            if (msg in dmOpened) continue
            p5(msg)
        }
    }

    /**
     * P5 for one DM delivered and never opened: the known edge, the scheduler's own loss, or a failure, counted as written
     * (revision 65). A re-seal run without a loss voids no exemption unless its copy could have opened (revision 63); the
     * lost-outbox edge stays keyed on the first loss applied (revision 14); revision 64 removed the 48 h edge with the
     * window; and only a copy that would have opened voids the network excuse.
     */
    private fun p5(msg: Int) {
        val sender = phones[checkNotNull(dmSender[msg])]
        val reseals = dmFrames[msg].orEmpty().drop(1).mapNotNull { fid -> frameById[fid] }
        val resealReached = reseals.any { it.fid in framesReached }
        // Revision 2's edge: the sender lost its outbox before a counted re-seal covered the DM.
        if (lostOutbox[msg] == Long.MIN_VALUE && sender.outbox[msg] == null) {
            stats.p5KnownEdge++
            return
        }
        // The network's loss (revision 16): every re-seal that would have opened drew no radio copy and no relay pull inside
        // its posting's 48 h, and there was one. A copy whose scopes the recipient never subscribed to is §11's choice, not
        // the network's: a failure, tagged as a §11 strand.
        val openable = reseals.filter { it.wouldOpenWhileLive }
        if (openable.isNotEmpty() && openable.none { it.fid in framesReached } && openable.all { networkLost(it) }) {
            stats.p5ResealUndelivered++
            return
        }
        // Revision 70's §13 edge, counted apart: every copy of the DM that could have opened was refused by a carrier for its
        // sender's stamp, and no live path carried one. The fresh stamp's cost is counted within it.
        val couldOpen = dmFrames[msg].orEmpty().mapNotNull { frameById[it] }.filter { it.wouldOpenWhileLive }
        if (couldOpen.isNotEmpty() && couldOpen.none { it.fid in framesReached } && couldOpen.all { refusedForStamp(it) }) {
            stats.p5ClockEdge++
            if (couldOpen.any { it.agedByFreshStamp }) stats.p5ClockEdgeFresh++
            tags += "p5-clock-edge"
            return
        }
        if (reseals.any { it.agedByFreshStamp }) stats.p5FreshStamp++
        // Not the edge, counted beside it: custody refused every radio copy for its stamp, and the relay's posting, which the
        // pusher took, was never pulled while it was live (the network's part).
        if (couldOpen.isNotEmpty() && couldOpen.none { it.fid in framesReached } &&
            couldOpen.all { it.carrierAged && it.stampRefusedCopies == it.radioCopies && pullsInWindow(it).isEmpty() }
        ) {
            stats.p5StampThenNetwork++
        }
        val strand11 = !resealReached && reseals.any { strand11(it) }
        if (strand11) stats.p5Strand11++
        val why =
            when {
                reseals.isEmpty() -> "never re-sealed"
                !resealReached -> "re-sealed, never routed to the peer"
                else -> "a re-seal reached the peer and did not open"
            }
        val firstSeal = dmFrames[msg].orEmpty().firstOrNull()?.let { frameById[it]?.sealedAt } ?: Long.MIN_VALUE
        val context =
            listOfNotNull(
                "lost epoch key".takeIf { msg in staleBaseMsgs },
                when (resealUnheld[msg]) {
                    "compound" -> "re-sealed under a session the peer lost in a second wipe (compound wipe)"
                    "stayed-heard" -> "sender stayed on a session the peer lost, after hearing its declaration"
                    "stayed" -> "sender stayed on a session the peer lost (its declaration not yet heard)"
                    "dropped-lost" -> "re-sealed under a session the peer dropped by age or the cap after the seal"
                    "dropped-stayed" -> "sender stayed on a session the peer had dropped by age or the cap"
                    "never" -> "re-sealed under a session the peer never held"
                    else -> null
                },
                "a clock stepped back between the DM and its last re-seal".takeIf {
                    val lastSeal = dmFrames[msg].orEmpty().lastOrNull()?.let { fid -> frameById[fid]?.sealedAt } ?: firstSeal
                    skewBacks.any { list -> list.any { it in firstSeal..lastSeal } }
                },
                "re-seal still queued".takeIf { reseals.any { f -> radio.any { it.frame === f } } },
                when {
                    reseals.any { it.agedByFreshStamp } -> "a carrier refused a re-seal its original time would have passed"
                    reseals.any { it.carrierAged } -> "a carrier refused a re-seal for its sender's stamp"
                    else -> null
                }?.also {
                    // Revision 70's stamp refusal, a written edge (§13, "A clock stepped forward"), as a class: seed 135's.
                    // Only where it is this lost DM's recorded cause, never for a refusal elsewhere in the run.
                    tags += "class:carrier-refused-stamp"
                },
                "a section-11 strand (posted to scopes the recipient never subscribed to)".takeIf { strand11 },
            )
        p5Causes += (listOf(why) + context).joinToString(" + ")
        // Both sides reinstalled: the sender lost the DM from its outbox (a reinstall, pinned or not), and the receiver
        // reinstalled at or after the DM's last seal. A condition seen with the failure, not its cause: P5 has already
        // found that no copy opened, so the tag doesn't ask whether one reached the receiver before its reinstall. The
        // contract's compound wipe (revision 14) is [resealUnheld]'s "compound", a different reading. Counted, never
        // excused.
        val lastSealed = dmFrames[msg].orEmpty().lastOrNull()?.let { fid -> frameById[fid]?.sealedAt } ?: firstSeal
        if (msg in lostOutbox && reinstallTimes[sender.peer.idx].any { it >= lastSealed }) tags += "class:reinstall-both-sides"
        // Revision 159: every copy that reached the peer came only through its restore anchor, under a session it had lost.
        // Counted apart, never excused: without the read the DM is as lost, but never delivered, so outside P5.
        if (msg in dmAnchorLostCopy && msg !in dmOtherCopy) {
            stats.p5AnchorOnly++
            tags += "class:anchor-only-delivery"
        }
        fail("P5", "DM $msg from $sender was delivered to ${sender.peer} and never opened ($why)")
    }

    /**
     * The scheduler as this run went (revision 18's question) and Q-b's DMs that never reached the peer: the run's model
     * time, each state-loss wipe's distance from its own phone's and its peer's previous one, frames that never reached
     * their recipient, and DMs none of whose copies did, with those that had no seal the peer could have opened.
     */
    private fun countRunFacts() {
        stats.runs++
        stats.runMs += t - T0
        stats.actionsMs += settleStartedAt - T0
        stats.framesNeverReached += frameById.keys.count { it !in framesReached }
        stats.deferredOpenAtEnd += phones.count { it.deferredSince != Long.MIN_VALUE }
        phones.forEach { p -> p.run?.let { closeRun(p, it, RunEnd.OPEN) } }
        stats.dmsOnlyByTravel += dmOpenedByTravel.count { it !in dmOpenedOldStamp }
        stats.dmsNeverOpened += dmFrames.keys.count { it !in dmOpened }
        for ((msg, fids) in dmFrames) {
            stats.dmsSealed++
            if (msg in dmDelivered) continue
            stats.dmsNeverDelivered++
            if (fids.none { frameById[it]?.wouldOpenWhileLive == true }) stats.dmsNeverDeliveredUnopenable++
        }
        for (side in 0..1) {
            val own = wipeTimes[side].sorted()
            val peer = wipeTimes[1 - side]
            own.forEachIndexed { i, at ->
                stats.wipes++
                val ownGap = if (i > 0) at - own[i - 1] else null
                val peerGap = peer.filter { it <= at }.maxOrNull()?.let { at - it }
                ownGap?.let { stats.wipeGaps += it }
                val within = { gap: Long?, limit: Long -> gap != null && gap <= limit }
                if (within(ownGap, 6 * Ms.HOUR)) stats.wipesWithin6hOwn++
                if (within(ownGap, Ms.DAY)) stats.wipesWithin24hOwn++
                if (within(peerGap, 6 * Ms.HOUR)) stats.wipesWithin6hPeer++
                if (within(peerGap, Ms.DAY)) stats.wipesWithin24hPeer++
                if (within(ownGap, 6 * Ms.HOUR) || within(peerGap, 6 * Ms.HOUR)) stats.wipesWithin6hEither++
                if (within(ownGap, Ms.DAY) || within(peerGap, Ms.DAY)) stats.wipesWithin24hEither++
            }
        }
    }

    /**
     * The kind of a DM's re-seal [f] under a session its receiver [r] doesn't hold: the receiver wiped twice since the session
     * was minted (compound), once (the sender stayed on it, before or after hearing the loss); with no wipe since, it dropped
     * the session by age or the cap after the re-seal's seal (dropped-lost) or at or before it (dropped-stayed), or never
     * held it. A DM keeps the most telling kind across its re-seals.
     */
    private fun noteUnheld(
        msg: Int,
        r: Phone,
        f: Frame,
    ) {
        val minted = rootMintedAt[f.root] ?: Long.MAX_VALUE
        val wipesSince = wipeTimes[r.idx].filter { it > minted }
        val heardSince = wipesSince.isNotEmpty() && lossHeardTimes[f.from].any { it > wipesSince.last() && it < f.sealedAt }
        val droppedAt = droppedAgeOrCapAt[r.idx][f.root]
        val kind =
            when {
                wipesSince.size >= 2 -> "compound"
                wipesSince.size == 1 && heardSince -> "stayed-heard"
                wipesSince.size == 1 -> "stayed"
                droppedAt != null && droppedAt > f.sealedAt -> "dropped-lost"
                droppedAt != null -> "dropped-stayed"
                else -> "never"
            }
        resealUnheld.merge(msg, kind) { was, now -> maxOf(was, now, compareBy(UNHELD_RANK::indexOf)) }
    }

    /**
     * Whether [r] could open [f] now, without opening it, by the path [receiveInSet] would take: a held session's ladder
     * ([tryOpen] reads only), or, for a signed init of a session it doesn't hold, the core's own answer on a peek (added, or
     * held under a migrated id) and then the ladder. A receiver outside the set, or one that doesn't know the peer yet (the
     * frame would be parked), counts as not opening.
     */
    private fun wouldOpen(
        r: Phone,
        f: Frame,
    ): Boolean {
        val s = r.held[f.root]
        if (s != null) return tryOpen(r, s, f) == Opened.OPENED
        val init = f.init ?: return false
        val derivable = r.spkHeld.contains(init.spk) && (init.kem == null || r.kemHeld.contains(init.kem))
        if (!r.inSet || !r.knowsPeer || !f.signed || !derivable) return false
        val event =
            SessionEvent.InitArrived(
                alias = init.root.alias,
                kind = init.root.kind,
                flagged = init.flagged,
                at = init.at,
                signed = true,
                peerLocked = r.locked,
                rootTag = init.root.tag,
                now = r.now,
            )
        val effects = SessionSet.step(r.set, event, r.context(), cfg.policy).effects
        if (effects.any { it is SessionEffect.Added }) return tryOpen(r, SymSession(init.root, weStarted = false), f) == Opened.OPENED
        val held = effects.filterIsInstance<SessionEffect.Refused>().firstOrNull { it.reason == RefusalReason.HELD }
        val sym = held?.let { r.roots[it.id] }?.let { r.held[it] } ?: return false
        return tryOpen(r, sym, f) == Opened.OPENED
    }

    /**
     * Revision 20: a DM frame its receiver couldn't open at the seal is watched while a copy is live (the relay posting's
     * 48 h; with no relay, only the seal), and marked [Frame.wouldOpenWhileLive] the first time [r]'s state lets it open.
     * Every change of the receiver's state ends in [afterChange], so checking there sees every opening a state change
     * brings; an opening by time alone between two ticks (a floor running out) is not seen, which can only under-excuse.
     */
    private fun watchOpenable(r: Phone) {
        if (openWatch.isEmpty()) return
        openWatch.removeIf { f ->
            // A copy is live while the spool holds a posting of it (48 h from its arrival), else at the seal.
            val live = cfg.relay && f.posted && t - f.sealedAt <= SPOOL_TTL_MS
            when {
                f.fid in framesReached || (!live && t > f.sealedAt) -> {
                    true
                }

                f.to == r.idx && wouldOpen(r, f) -> {
                    f.wouldOpenWhileLive = true
                    (f.content as? Content.Dm)?.let { dm -> if (dmFrames[dm.msg].orEmpty().firstOrNull() != f.fid) coverOpenable(f) }
                    true
                }

                else -> {
                    false
                }
            }
        }
    }

    /**
     * Revision 63: a re-seal run without a loss covers its DM, for property 5's lost-outbox edge, once its copy could have
     * opened at the receiver (at the seal, or while a copy was live). A sender that has since lost its outbox keeps what
     * it recorded then.
     */
    private fun coverOpenable(f: Frame) {
        val dm = f.content as? Content.Dm ?: return
        val sent = phones[f.from].outbox[dm.msg] ?: return
        if (f.resealWithoutLoss && sent.resealedAt == Long.MIN_VALUE) sent.resealedAt = t
    }

    /** Pulls by the recipient while [f]'s postings were live: after its seal, inside the spool's TTL from their arrival. */
    private fun pullsInWindow(f: Frame): List<Pull> =
        if (f.posted) pulls[f.to].filter { it.lastFid >= f.fid && it.at - f.sealedAt <= SPOOL_TTL_MS } else emptyList()

    /** Whether the recipient subscribed to one of [f]'s scopes while its postings were live (at the seal if it never pulled). */
    private fun subscribedWhileLive(f: Frame): Boolean {
        val inWindow = pullsInWindow(f)
        return if (inWindow.isEmpty()) f.subscribedAtSeal else inWindow.any { pull -> pull.subs.any { it in f.scopes } }
    }

    /**
     * Revision 70: every carrier path of [f] refused it for its sender's stamp. Each radio copy was custody's, refused, so
     * none was a live link's; and the relay is off or the pusher refused it.
     */
    private fun refusedForStamp(f: Frame): Boolean = f.carrierAged && f.stampRefusedCopies == f.radioCopies && (!cfg.relay || !f.posted)

    /**
     * No radio copy, and the relay is off or the recipient, subscribed, made no pull while the postings were live. A
     * posting the pusher refused was never live, so it is no network's loss.
     */
    private fun networkLost(f: Frame): Boolean =
        f.radioCopies == 0 && (!cfg.relay || (f.posted && pullsInWindow(f).isEmpty() && subscribedWhileLive(f)))

    /** No radio copy, and the relay's copies sat in scopes the recipient never subscribed to while they were live. */
    private fun strand11(f: Frame): Boolean = cfg.relay && f.radioCopies == 0 && !subscribedWhileLive(f)

    companion object {
        const val T0 = 1_800_000_000_000L
        private const val ANCHOR_SALT = 0x5a_17_c4_0d_e2L
        const val SETTLE_ROUNDS = 4
        const val SETTLE_FIXPOINT_ROUNDS = 12
        const val SETTLE_DRAINS = 6
        const val PAIR_SCOPE = "pair"

        /** Prekeys kept, the current one included: the port's `IdentityKeyStore.SPK_KEEP` (`IdentityKeyStore.kt:799`). */
        const val SPK_KEEP = 5

        /** The port's prekey rotation period, `IdentityKeyStore.SPK_ROTATE_MS` (7 days, `IdentityKeyStore.kt:792`). */
        const val PREKEY_PERIOD_MS = 7 * Ms.DAY
        private const val PREKEY_SALT = 0x7e_6b_e5L

        /**
         * FSR's bound on one epoch's messages, shared law (contract §10): the sender rotates at it, and a fresh derivation
         * keeps a skipped key for every index below the frame's. The model's old 64-key window was below the contract's
         * floor (600 per session) and read an honest epoch's early frames as consumed (seed 2260).
         */
        const val MAX_EPOCH_MESSAGES = 200
        const val ANSWERED_KEPT = 8
        const val MAX_ACTION_GAP_MS = 1_000

        /** dgj2's anchor arm (revision 152): production's `ARM_WINDOW_MS`. Nothing re-sends through it (revision 154). */
        const val ANCHOR_ARM_MS = 30L * 24 * 60 * 60_000L

        /** `DmScopeAnchors.ARM_CLOCK_SLACK_MS`: how far past [ANCHOR_ARM_MS] an arm may sit and still be this phone's own. */
        const val ANCHOR_CLOCK_SLACK_MS = Ms.DAY

        /** A restore mark's life, `RatchetRepository.LOCAL_EPOCH_HARD_TTL_MS` (30 days): `restoredMark` reads none older. */
        const val RESTORED_MARK_TTL_MS = 30L * 24 * 60 * 60_000L

        /** Custody's TTL from a frame's `sentAt`: the port's `ForwardRepository.DEFAULT_TTL_MS` (24 h), `expiresAt = sentAt + ttl`. */
        const val CUSTODY_TTL_MS = 24 * Ms.HOUR

        /** The spool's DM scope TTL from a frame's `sentAt`: the port's `ScopeRegistry.DEFAULT_TTL_MS` (48 h), `deadOnArrival`. */
        const val SPOOL_TTL_MS = 48 * Ms.HOUR

        /** A radio copy that reaches its recipient this soon after its seal stands for a live link, which ages nothing. */
        const val LIVE_LINK_MS = 10 * Ms.MIN

        /** §6's batch (revision 68): a re-seal run seals at most this many DMs at a pass. */
        const val RESEAL_BATCH = 50

        /** dmgw's second pass, after the first: the port's `ResetReseal.SECOND_PASS_MS` (`SeenSet.DEFAULT_TTL_MS` + 60 s). */
        const val SECOND_PASS_MS = 11 * Ms.MIN

        /** The skew allowance revision 69's second-pass filter adds to custody's TTL: the port's `MAX_FUTURE_SKEW_MS`. */
        const val SKEW_MS = 5 * Ms.MIN

        /** The carriers [Frame.traveled] names. */
        const val CUSTODY = "custody"
        const val SPOOL = "spool"

        /** An unheld re-seal's kinds, least telling first: a DM's label is the highest any of its re-seals reached. */
        val UNHELD_RANK = listOf("never", "dropped-lost", "dropped-stayed", "stayed", "stayed-heard", "compound")

        /** A migrated peer-started root's `at`: its `establishedAt`, the peer's clock, before the run. */
        const val MIGRATED_AT = T0 - 2 * Ms.DAY
    }
}
