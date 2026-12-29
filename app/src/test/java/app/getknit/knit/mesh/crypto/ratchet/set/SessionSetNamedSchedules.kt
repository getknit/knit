// The named schedules are one list of scripted orders; splitting it would only scatter the contract's list.
@file:Suppress("LongMethod", "LargeClass")

package app.getknit.knit.mesh.crypto.ratchet.set

/**
 * The contract's named schedules (stage 1), plus the design passes' (revisions 2 and 3). Each is a scripted list of
 * actions over a start; the run then settles and the properties are checked as for a seeded run. A = 0, B = 1.
 * Scripted runs carry no radio of their own: frames move by [Act.Fetch] or the relay, and settling delivers directly
 * where [ModelConfig.settleDirect] says so.
 */
internal class NamedSchedule(
    val name: String,
    val cfg: ModelConfig,
    val actions: List<Act>,
)

internal object SessionSetNamedSchedules {
    private const val A = 0
    private const val B = 1
    private var sub = 1L

    private fun w(side: Int) = Act.Write(side, sub++)

    private fun p(side: Int) = Act.Pull(side, sub++)

    private fun e(ms: Long) = Act.Elapse(ms, sub++)

    private fun reset(side: Int) = Act.Reset(side, sub++)

    private fun wipe(
        side: Int,
        kind: WipeKind,
    ) = Act.Wipe(side, kind, sub++)

    private fun skew(
        side: Int,
        ms: Long,
    ) = Act.Skew(side, ms, sub++)

    private fun rotate(side: Int) = Act.Rotate(side, sub++)

    private fun flush(side: Int) = Act.FlushRecent(side, sub++)

    private fun pin(side: Int) = Act.Pin(side, sub++)

    /**
     * [side]'s clock held across [acts], as iOS's manual clocks stand still between events: a step back by the gaps
     * [SessionSetWorld.run] puts before the step and before each of [acts] (each `1 + Random(sub).nextInt(MAX_ACTION_GAP_MS)`),
     * so [side]'s `now` at the last of [acts] equals its `now` at the action just before the step.
     */
    private fun hold(
        side: Int,
        vararg acts: Act,
    ): List<Act> {
        val stepSub = sub++
        val gap = { s: Long -> 1L + kotlin.random.Random(s).nextInt(SessionSetWorld.MAX_ACTION_GAP_MS) }
        return listOf(Act.Skew(side, -(gap(stepSub) + acts.sumOf { gap(it.sub) }), stepSub)) + acts
    }

    private fun fetch(
        side: Int,
        sel: Sel,
        nth: Int = 0,
        relay: Boolean = false,
    ) = Act.Fetch(side, 1 - side, sel, nth, relay, sub++)

    private val relayOnly = ModelConfig(radio = false, relay = true, wipes = false, clockSteps = false, rotations = false, autoPins = false)
    private val direct = relayOnly.copy(relay = false, settleDirect = true)
    private val both = relayOnly.copy(settleDirect = true)

    /** Two phones in the set meet: each writes, and the relay carries both first frames. */
    private fun converge() = listOf(w(A), p(B), w(B), p(A), p(B), p(A))

    fun all(): List<NamedSchedule> {
        sub = 1L
        val out = ArrayList<NamedSchedule>()
        firstContactsAndUpgrades(out)
        crossingDeclarations(out)
        wipes(out)
        clocksEntriesAndLocks(out)
        lockedCrossings(out)
        lateFlaggedInits(out)
        burstMinuteUnderClockSteps(out)
        floorUnderClockSteps(out)
        reinstalledInitiator(out)
        staleInitAfterConfirmedLoss(out)
        oneStampPerSeal(out)
        // Appended last, so the earlier schedules' action seeds don't move.
        restoreAnchorUnderAClockStep(out)
        restoreDowngradeCrossings(out)
        refusedDeclarationPastTheRetry(out)
        return out
    }

    /** First contacts and upgrades: #392, #395, #396, case F. */
    private fun firstContactsAndUpgrades(out: MutableList<NamedSchedule>) {
        out += NamedSchedule("crossing first contacts over a relay", relayOnly, listOf(w(A), w(B), p(B), p(A), p(B), p(A)))
        for ((label, first, second) in listOf(Triple("A's", B, A), Triple("B's", A, B))) {
            out +=
                NamedSchedule(
                    "#392: card holders' crossing upgrades over a relay, $label landing first",
                    relayOnly.copy(start = StartKind.CARDS),
                    listOf(w(A), p(B), w(B), p(A), p(B), pin(A), pin(B), w(A), w(B), p(first), p(second), p(first), p(second)),
                )
        }
        out +=
            NamedSchedule(
                "#395: the larger id pins between crossing classical intros",
                relayOnly.copy(start = StartKind.CARDS),
                listOf(w(B), w(A), pin(B), p(A), p(B), p(A), p(B), p(A)),
            )
        out +=
            NamedSchedule(
                "#396: the race loser answers nothing for 72 h",
                relayOnly,
                listOf(w(A), w(B), p(A), e(72 * Ms.HOUR), p(B), p(A)),
            )
        out +=
            NamedSchedule(
                "case F: the upgrade's DM arrives first, by radio",
                direct.copy(start = StartKind.MIGRATED, migratedPq = false, migratedPrev = false, migratedConfirmed = true),
                listOf(w(A), fetch(B, Sel.INIT)),
            )
        out +=
            NamedSchedule(
                "crossing upgrades",
                direct.copy(start = StartKind.MIGRATED, migratedPq = false, migratedPrev = false, migratedConfirmed = true),
                listOf(w(A), w(B), fetch(B, Sel.INIT), fetch(A, Sel.INIT)),
            )
    }

    /** Crossing declarations per id order, #184's answer-first orders, an overtaken declaration. */
    private fun crossingDeclarations(out: MutableList<NamedSchedule>) {
        for (order in IdOrder.entries) {
            val cfg = relayOnly.copy(idOrder = order)
            out +=
                NamedSchedule(
                    "crossing declarations, A's heard first, $order",
                    cfg,
                    converge() + listOf(e(Ms.MIN), reset(A), reset(B), p(B), p(A), p(B), p(A)),
                )
            out +=
                NamedSchedule(
                    "crossing declarations, B's heard first, $order",
                    cfg,
                    converge() + listOf(e(Ms.MIN), reset(A), reset(B), p(A), p(B), p(A), p(B)),
                )
            out +=
                NamedSchedule(
                    "#184 answer-first: B answers A's declaration before A hears B's, $order",
                    cfg,
                    converge() +
                        listOf(
                            e(Ms.MIN),
                            reset(A),
                            reset(B),
                            fetch(B, Sel.FLAGGED, relay = true),
                            w(B),
                            fetch(A, Sel.LAST, relay = true),
                            fetch(A, Sel.FLAGGED, relay = true),
                        ),
                )
            out +=
                NamedSchedule(
                    "#184 answer-first, the second declarer wiped, $order",
                    both.copy(idOrder = order),
                    converge() +
                        listOf(
                            e(Ms.MIN),
                            reset(A),
                            wipe(B, WipeKind.RESTORE),
                            fetch(B, Sel.FLAGGED, relay = true),
                            w(B),
                            fetch(A, Sel.LAST, relay = true),
                            fetch(A, Sel.FLAGGED, relay = true),
                        ),
                )
        }
        out +=
            NamedSchedule(
                "an overtaken declaration",
                relayOnly,
                converge() +
                    listOf(
                        e(Ms.MIN),
                        reset(B),
                        e(Ms.HOUR),
                        reset(B),
                        fetch(A, Sel.FLAGGED, nth = 1, relay = true),
                        fetch(A, Sel.FLAGGED, nth = 0, relay = true),
                    ),
            )
    }

    /** Each side's seeded wipe kinds, with the pre-wipe init re-served. */
    private fun wipes(out: MutableList<NamedSchedule>) {
        for (side in listOf(A, B)) {
            val other = 1 - side
            // The seeded kinds: the scripted reinstall that keeps its pins has its own schedule, appended last.
            for (kind in WipeKind.entries - WipeKind.REINSTALL_PINNED) {
                val crossed = listOf(w(A), w(B), p(A), p(B), p(A), p(B))
                out += NamedSchedule("${"AB"[side]} wipes ($kind)", both, crossed + listOf(wipe(side, kind), e(Ms.HOUR)))
                if (kind == WipeKind.RESTART) continue
                out +=
                    NamedSchedule(
                        "${"AB"[side]} wipes ($kind), the pre-wipe init re-served while its declaration stands",
                        both,
                        crossed +
                            listOf(
                                wipe(side, kind),
                                pin(side),
                                Act.Check("the wiped side's declaration stands", { world ->
                                    "${"ab"[side]} is not standing".takeIf { !world.phone(side).set.standing }
                                }, sub++),
                                fetch(side, Sel.INIT, relay = false),
                            ),
                    )
                // Radio only, so nothing re-serves the pre-wipe init before the script does: post-wipe traffic is flushed
                // both ways until the wiped side's declaration is answered, then the pre-wipe init arrives. The last write
                // and flush are revision 11's extra round: a wiped side that hears the peer's loss before its own
                // state-loss init is minted still mints it, and the peer answers that one.
                val crossedDirect = listOf(w(A), w(B), fetch(B, Sel.INIT), fetch(A, Sel.INIT), fetch(B, Sel.LAST), fetch(A, Sel.LAST))
                out +=
                    NamedSchedule(
                        "${"AB"[side]} wipes ($kind), the pre-wipe init re-served after its declaration is confirmed",
                        direct,
                        crossedDirect +
                            listOf(wipe(side, kind), pin(side), flush(other), w(other), flush(side), flush(other), flush(side)) +
                            listOf(w(other), flush(side)) +
                            listOf(
                                Act.Check("the wiped side's declaration is confirmed", { world ->
                                    "${"ab"[side]} still stands".takeIf { world.phone(side).set.standing }
                                }, sub++),
                                fetch(side, Sel.INIT, relay = false),
                            ),
                    )
            }
        }
    }

    /** Clock steps, entering with a previous root, the cap, the lock, silence, a rotation, a burst. */
    private fun clocksEntriesAndLocks(out: MutableList<NamedSchedule>) {
        out +=
            NamedSchedule(
                "a clock stepped back across a restore",
                both,
                converge() + listOf(reset(A), p(B), w(B), p(A), skew(A, -6 * Ms.HOUR), wipe(A, WipeKind.RESTORE), p(B), p(A)),
            )
        out +=
            NamedSchedule(
                "entering the set with a previous root",
                both.copy(start = StartKind.MIGRATED, migratedPrev = true, migratedConfirmed = true),
                listOf(w(A), p(B), w(B), p(A)),
            )
        out +=
            NamedSchedule(
                "cap eviction",
                relayOnly,
                converge() + (1..5).flatMap { listOf(e(Ms.MIN), reset(B), p(A), w(A), p(B)) } +
                    listOf(
                        Act.Check("a dropped a session by the cap", { world ->
                            val capDrops =
                                world.a.set.dropped
                                    .count { it.reason == DropReason.CAP }
                            "no cap drop at a".takeIf { capDrops == 0 }
                        }, sub++),
                    ),
            )
        out +=
            NamedSchedule(
                "the lock refuses a classical first contact",
                both.copy(start = StartKind.ONE_SIDED),
                listOf(w(B), p(A), p(B), p(A), p(B)),
            )
        out +=
            NamedSchedule(
                "a pinned stranger's classical first contact",
                both.copy(start = StartKind.ONE_SIDED, keepSet = false),
                listOf(w(B), p(A), p(B), p(A), p(B)),
            )
        out += NamedSchedule("a quiet crossing, 72 h of silence", relayOnly, listOf(w(A), w(B), p(A), p(B), e(72 * Ms.HOUR)))
        out +=
            NamedSchedule(
                "a clock 3 days fast declares, steps back and restores",
                both,
                converge() + listOf(skew(B, 3 * Ms.DAY), reset(B), p(A), p(B), skew(B, -3 * Ms.DAY), wipe(B, WipeKind.RESTORE), p(A), p(B)),
            )
        out +=
            NamedSchedule(
                "a prekey rotation during an unanswered declaration",
                relayOnly,
                converge() + listOf(reset(A), rotate(B), pin(A), w(A), p(B), p(A), p(B)),
            )
        out +=
            NamedSchedule(
                "entering as the initiator with an older era's flagged init in flight",
                both.copy(
                    start = StartKind.MIGRATED,
                    migratedStarter = A,
                    migratedConfirmed = true,
                    migratedPrev = false,
                    migratedOldResetFrom = B,
                ),
                listOf(w(A), p(B), w(B), p(A)),
            )
        out +=
            NamedSchedule(
                "a burst of six declarations from one peer",
                relayOnly,
                // A minute apart, since a reset within a minute of B's standing declaration folds into it (revision 175 as
                // amended); A still hears all six in one pull.
                converge() + (1..6).flatMap { listOf(e(Ms.MIN), reset(B)) } + listOf(p(A), p(B), p(A)),
            )
    }

    /** Revision 62: a classical first contact the lock refuses, crossing the locked peer's v4 opener. */
    private fun lockedCrossings(out: MutableList<NamedSchedule>) {
        // Appended last, so the schedules above keep their action numbering.
        for (order in IdOrder.entries) {
            for (refusedFirst in listOf(true, false)) {
                // Revision 62, iOS's order (aCrossingAtOneClockDeliversEveryOtherDmOnce): B pins A, A doesn't pin B. A's
                // classical first contact `m` crosses B's v4 opener P_B; B's lock refuses `m` and mints its declaration D
                // at P_B's `at` (B's clock held across the crossing); A holds P_B before D arrives, so D reads as
                // overtaken. Without the re-seal nothing seals `m` again inside 48 h: the check reads `m` acked after
                // three carried minutes, as iOS does. P5 alone can't see it: with no window (revision 64), the 48 h
                // retry's re-seal carries `m` once the retry is heard, so only the check tells the two cores apart.
                val opening = listOf(pin(B), w(A), w(B))
                val crossing =
                    if (refusedFirst) {
                        // iOS's ready=1: `m` reaches B first; P_B then D reach A in write order.
                        hold(B, p(B)) + listOf(fetch(A, Sel.UNFLAGGED_INIT, relay = true), fetch(A, Sel.FLAGGED, relay = true))
                    } else {
                        // iOS's ready=0: P_B reaches A first and A enters the set; then `m` reaches B, and D goes to A.
                        hold(B, fetch(A, Sel.UNFLAGGED_INIT, relay = true), p(B)) + listOf(fetch(A, Sel.FLAGGED, relay = true))
                    }
                val carried = listOf(w(A), w(B)) + (1..3).flatMap { listOf(e(Ms.MIN), p(B), p(A)) }
                out +=
                    NamedSchedule(
                        "a classical first contact refused by the lock, crossing the locked peer's v4 opener, with its " +
                            "declaration at the opener's at, ${if (refusedFirst) "refused first" else "opener first"}, $order",
                        relayOnly.copy(start = StartKind.CARDS, idOrder = order),
                        opening + crossing + carried +
                            Act.Check("a's first contact is opened and acked inside the crossing's minutes", { world ->
                                val first =
                                    world
                                        .phone(A)
                                        .outbox.values
                                        .minByOrNull { it.msg }
                                "a's first contact (DM ${first?.msg}) is unacked".takeIf { first?.acked != true }
                            }, sub++) +
                            converge(),
                    )
            }
        }
    }

    /** iOS's Loss A: a stale flagged init read as a loss with no peer-started session held. */
    private fun lateFlaggedInits(out: MutableList<NamedSchedule>) {
        // Appended after revision 62's, so every schedule above keeps its numbering.
        for (order in IdOrder.entries) {
            // iOS's Loss A: A enters holding only its own confirmed root, so no session B started is held, and B's flagged
            // v4 init from an era B has left (and dropped) arrives late. "Newer than every held init" holds vacuously: A
            // hears a loss and moves to a session B no longer holds. A's next DM goes there; then A is quiet 49 h; its next
            // two DMs make B's heuristic declare on the third frame. A 48 h re-seal window left the first DM out; with none
            // (revision 64), that loss's re-seal carries it. Radio by script only, so nothing else reaches B. The check
            // reads it as iOS does: every DM A wrote in the run is acked once the pair has answered.
            out +=
                NamedSchedule(
                    "a stale flagged init read as a loss with no peer-started session held, then a 48 h stall, $order",
                    direct.copy(
                        start = StartKind.MIGRATED,
                        migratedPq = true,
                        migratedStarter = A,
                        migratedConfirmed = true,
                        migratedPrev = false,
                        migratedOldResetFrom = B,
                        migratedOldPq = true,
                        idOrder = order,
                    ),
                    listOf(fetch(A, Sel.FLAGGED), w(A), fetch(B, Sel.LAST), e(49 * Ms.HOUR)) +
                        listOf(w(A), fetch(B, Sel.LAST), w(A), fetch(B, Sel.LAST), fetch(A, Sel.LAST)) +
                        listOf(flush(B), flush(A), flush(B), flush(A)) +
                        Act.Check("every DM a wrote in the run is opened and acked", { world ->
                            val unacked =
                                world
                                    .phone(A)
                                    .outbox.values
                                    .filter { it.sentAt >= SessionSetWorld.T0 && !it.acked }
                                    .map { it.msg }
                            "a's DMs $unacked are unacked".takeIf { unacked.isNotEmpty() }
                        }, sub++) +
                        converge(),
                )
        }
    }

    /** Revision 67: a clock stepped back inside a deferred re-seal's burst minute. */
    private fun burstMinuteUnderClockSteps(out: MutableList<NamedSchedule>) {
        // Appended after Loss A's, so every schedule above keeps its numbering. Revision 67 (§8): a stamp ahead of this
        // phone's clock ends a bound only when it is ahead by more than 5 min; by 5 min or less it still holds. A step back of
        // 6 min leaves the stamp ahead by 6 min less the few seconds since it; one of 5 min, by 5 min less those seconds.
        for ((label, back, ends) in listOf(Triple("more than 5 min", 6 * Ms.MIN, true), Triple("5 min or less", 5 * Ms.MIN, false))) {
            // A hears two of B's declarations in one pull: the first re-seals and stamps the burst minute, the second's
            // re-seal waits for the minute's end. Then A's clock steps back inside that minute. B's second reset comes a minute
            // after the first, since one within the minute folds into the standing declaration (revision 175 as amended).
            out +=
                NamedSchedule(
                    "a clock stepped back $label inside a deferred re-seal's burst minute",
                    relayOnly,
                    converge() +
                        listOf(
                            e(Ms.MIN),
                            reset(B),
                            e(Ms.MIN),
                            reset(B),
                            p(A),
                            Act.Check("a's second re-seal waits on the burst minute", { world ->
                                "a holds no deferred re-seal".takeIf { !world.phone(A).set.resealDeferred }
                            }, sub++),
                            skew(A, -back),
                            Act.Check(
                                if (ends) "the step ends the minute: the deferred re-seal runs at the next pass" else "the minute holds",
                                { world ->
                                    val deferred = world.phone(A).set.resealDeferred
                                    if (ends) {
                                        "a stamp ahead by more than 5 min held the burst minute".takeIf { deferred }
                                    } else {
                                        "a stamp ahead by 5 min or less ended the burst minute".takeIf { !deferred }
                                    }
                                },
                                sub++,
                            ),
                        ) + converge(),
                )
        }
    }

    /** Revision 67: a clock stepped back inside the 6 h floor after a declaration. */
    private fun floorUnderClockSteps(out: MutableList<NamedSchedule>) {
        for ((label, back, ends) in listOf(Triple("more than 5 min", 6 * Ms.MIN, true), Triple("5 min or less", 5 * Ms.MIN, false))) {
            // A restores: its state loss mints at once and stamps the 6 h floor. A's clock then steps back, and three of B's
            // DMs from before the restore reach A under a session it lost: three distinct ids that open under no held
            // session, so the heuristic declares only if the floor has ended.
            var declared: SessionId? = null
            out +=
                NamedSchedule(
                    "a clock stepped back $label inside the 6 h floor after a declaration",
                    both,
                    converge() +
                        listOf(
                            w(B),
                            w(B),
                            w(B),
                            wipe(A, WipeKind.RESTORE),
                            Act.Check("a's state loss is minted and stamps the floor", { world ->
                                declared = world.phone(A).set.declared
                                "a has no declared session".takeIf { declared == null }
                            }, sub++),
                            skew(A, -back),
                            fetch(A, Sel.DM, nth = 1),
                            fetch(A, Sel.DM, nth = 2),
                            fetch(A, Sel.DM, nth = 3),
                            Act.Check(
                                if (ends) "the step ends the floor: the heuristic declares" else "the floor holds the heuristic",
                                { world ->
                                    val again = world.phone(A).set.declared != declared
                                    if (ends) {
                                        "a stamp ahead by more than 5 min held the 6 h floor".takeIf { !again }
                                    } else {
                                        "a stamp ahead by 5 min or less ended the 6 h floor".takeIf { again }
                                    }
                                },
                                sub++,
                            ),
                        ),
                )
        }
    }

    /** Revisions 76 and 77: a reinstalled initiator toward a peer that pins again (#50). */
    private fun reinstalledInitiator(out: MutableList<NamedSchedule>) {
        // Appended last (revisions 76 and 77): A started the pair, then reinstalls keeping its pins, so §1 still admits B but A
        // holds no set rows. B pins again and writes three DMs with no init under the session A lost. They fail at A, FSR
        // §7's count reaches three, and A enters B and takes OweUnreadable: the core owes the heuristic's declaration, and A,
        // ready, mints it. B hears the loss and re-seals, so B→A converges with no DM lost.
        out +=
            NamedSchedule(
                "a reinstalled initiator toward a peer that pins again",
                direct,
                listOf(w(A), fetch(B, Sel.INIT), w(B), fetch(A, Sel.LAST), fetch(B, Sel.LAST)) +
                    listOf(wipe(A, WipeKind.REINSTALL_PINNED), pin(B), w(B), w(B), w(B)) +
                    listOf(fetch(A, Sel.DM, nth = 1), fetch(A, Sel.DM, nth = 2), fetch(A, Sel.DM, nth = 3)) +
                    Act.Check("a owes and mints the heuristic's declaration toward b", { world ->
                        val a = world.phone(A)
                        when {
                            world.stats.oweUnreadable == 0 -> "FSR section 7's count gave the core no OweUnreadable"
                            !a.inSet || a.set.declared == null -> "a declared nothing toward b"
                            else -> null
                        }
                    }, sub++) +
                    listOf(fetch(B, Sel.FLAGGED), flush(A), flush(B), flush(A), flush(B)) +
                    Act.Check("every DM b wrote is opened and acked", { world ->
                        val unacked =
                            world
                                .phone(B)
                                .outbox.values
                                .filter { !it.acked }
                                .map { it.msg }
                        "b's DMs $unacked are unacked".takeIf { unacked.isNotEmpty() }
                    }, sub++),
            )
    }

    /** Revision 84: §13's S2. */
    private fun staleInitAfterConfirmedLoss(out: MutableList<NamedSchedule>) {
        // Appended after #50 (revision 84, §13's S2): A writes first, so its unflagged init U rides that DM, which B doesn't get
        // yet. A declares D, B hears D as a loss and writes under it, and A confirms D on that DM. Then U's frame reaches B.
        // Under (e′) B adds U receive-only, since U's `at` is older than the heard loss D's, so §5's smallest id never picks
        // U at B alone. The leading elapses shift the subs, so U's id falls on both sides of D's across the variants; the last
        // variant checks that both orders ran.
        val uBelowD = HashSet<Boolean>()
        val variants = IdOrder.entries.flatMap { order -> (0 until S2_SHIFTS).map { order to it } }
        for ((i, variant) in variants.withIndex()) {
            val (order, shift) = variant
            out +=
                NamedSchedule(
                    "S2: a pre-declaration init reaches the hearer after the declaration is confirmed, $order, shift $shift",
                    direct.copy(idOrder = order),
                    List(shift) { e(Ms.MIN) } +
                        listOf(w(A), reset(A), fetch(B, Sel.FLAGGED), w(B), fetch(A, Sel.DM)) +
                        Act.Check("a's declaration is confirmed", { world ->
                            "a's declaration still stands".takeIf { world.phone(A).set.standing }
                        }, sub++) +
                        listOf(fetch(B, Sel.UNFLAGGED_INIT)) +
                        Act.Check("b adds u receive-only and keeps sending under d", { world ->
                            s2Verdict(world, uBelowD, last = i == variants.lastIndex)
                        }, sub++),
                )
        }
    }

    /**
     * S2's check after U's frame reaches B: B holds U receive-only and seals under D. [uBelowD] collects on which side of
     * D's id U's fell in each variant; the [last] variant fails unless both ran.
     */
    private fun s2Verdict(
        world: SessionSetWorld,
        uBelowD: MutableSet<Boolean>,
        last: Boolean,
    ): String? {
        val (u, d) = s2Roots(world) ?: return "a holds no u or no d"
        val b = world.phone(B)
        val atB = b.set.session(u.id) ?: return "u didn't reach b"
        uBelowD += u.id < d.id
        val bSends = SessionSet.sendSession(b.set, b.context(), world.cfg.policy)
        return when {
            atB.state != SessionState.RECEIVE_ONLY -> "b added u ${atB.state}"
            bSends != SendChoice.Seal(d.id) -> "b sends $bSends, not under d"
            last && uBelowD.size < 2 -> "u's id fell on one side of d's only: $uBelowD"
            else -> null
        }
    }

    /** A's U (its unflagged init) and D (its declaration), as A holds them. */
    private fun s2Roots(world: SessionSetWorld): Pair<Session, Session>? {
        val sessions = world.phone(A).set.sessions
        val u = sessions.firstOrNull { it.ours && !it.flagged } ?: return null
        val d = sessions.firstOrNull { it.ours && it.flagged } ?: return null
        return u to d
    }

    /** Leading elapses per id order in S2's schedule: enough that U's id falls on both sides of D's. */
    private const val S2_SHIFTS = 4

    /**
     * Revision 147, §8's "One stamp per seal", per id order. A's answer to B's declaration and A's own declaration in one
     * millisecond: A's clock is held from its declaration to its answer, which without the source gave the answer's `sentAt`
     * the init's `at`, the tie B's option (b) saw (iOS's seed 38); with it the answer draws past the init. And A's answer
     * after its declaration with A's clock stepped back inside θ between the two, as a seal that read its clock before the
     * lock and waited behind the declaration's mint: without the source its `sentAt` fell under the init's `at`; with it
     * the draw still follows the init's.
     */
    private fun oneStampPerSeal(out: MutableList<NamedSchedule>) {
        for (order in IdOrder.entries) {
            val cfg = relayOnly.copy(idOrder = order)
            out +=
                NamedSchedule(
                    "revision 147: both declarations in one millisecond, A answering B's first, $order",
                    cfg,
                    converge() +
                        listOf(e(Ms.MIN), reset(A)) +
                        hold(A, reset(B), fetch(A, Sel.FLAGGED, relay = true), w(A)) +
                        listOf(fetch(B, Sel.LAST, relay = true), fetch(B, Sel.FLAGGED, relay = true)),
                )
            out +=
                NamedSchedule(
                    "revision 147: A's answer stamped before its own declaration and sealed after it, $order",
                    cfg,
                    converge() +
                        listOf(
                            e(Ms.MIN),
                            reset(A),
                            reset(B),
                            fetch(A, Sel.FLAGGED, relay = true),
                            skew(A, -DELAYED_SEAL_MS),
                            w(A),
                            fetch(B, Sel.LAST, relay = true),
                            fetch(B, Sel.FLAGGED, relay = true),
                        ),
                )
        }
    }

    /**
     * Model round 2's F2 (§13's limit): a relay-only restore, then A's clock steps back two days. The arm now sits past
     * `DmScopeAnchors`' window plus its day of slack, so production reads it as a restore file's, not armed, and its next
     * reconcile deletes the row: the model drops both. Revision 162's pass then writes a row again, unarmed, naming A's
     * declared session (production's next reconcile does the same), so the check after the step asks for no arm and no
     * row naming the restore's: any row left must name a session A holds. The restore's declaration rode the anchor
     * before the step, so the pair still converges.
     */
    private fun restoreAnchorUnderAClockStep(out: MutableList<NamedSchedule>) {
        // The restore's armed row, read by the first check of each run for the second.
        var restored: Root? = null
        out +=
            NamedSchedule(
                "a relay-only restore, then the restorer's clock steps back two days",
                relayOnly,
                converge() +
                    listOf(
                        w(A),
                        p(B),
                        // Past the backup's oldest draw (a day), so the backup holds the pair's row.
                        e(Ms.DAY + Ms.HOUR),
                        wipe(A, WipeKind.RESTORE),
                        Act.Check("a armed its restore anchor", { world ->
                            restored = world.a.anchorRow
                            "a's anchor isn't armed".takeIf { world.a.anchorsUntil == Long.MIN_VALUE || restored == null }
                        }, sub++),
                        skew(A, -2 * Ms.DAY),
                        Act.Check("the step back leaves a no arm and no row naming the restore's, only a held session's", { world ->
                            val row = world.a.anchorRow
                            when {
                                world.a.anchorsUntil != Long.MIN_VALUE -> "a's arm survived the step back"
                                row != null && row == restored -> "a's restored row $row survived the step back"
                                row != null && row !in world.a.roots.values -> "a's row $row names no session a holds"
                                else -> null
                            }
                        }, sub++),
                        p(B),
                        p(A),
                        w(B),
                        p(A),
                        w(A),
                        p(B),
                        p(A),
                    ),
            )
    }

    /**
     * A downgrade refusal's owed v4 reset crossing a restorer's owed declaration minted after a restart (the lab's
     * classical restore case, seed 175021559). B pins A and A never pins B, so B's lock stands and A is classical toward
     * B; B's v4 opener enters A, and the pair converges. A restores outside the set (no pin to carry), so its loss goes as
     * §7's classical flagged reset; B's lock refuses it, and B's owed reset for that refusal is minted as its v4
     * declaration, with B's DM behind it. A restarts, then pins B: its entry carries the restore's loss (§10), the
     * declaration owed at entry. Each id order, and B's declaration reaching A before or after A's pin.
     */
    private fun restoreDowngradeCrossings(out: MutableList<NamedSchedule>) {
        for (order in IdOrder.entries) {
            for (pinFirst in listOf(true, false)) {
                val opening = listOf(pin(B), w(B), p(A), w(A), p(B), p(A), p(B))
                val refusal =
                    listOf(
                        wipe(A, WipeKind.RESTORE),
                        p(B),
                        loggedCheck("b's lock refused a's restore reset") { world ->
                            val restoreAt = world.log.indexOfFirst { "Wipe(side=0, kind=RESTORE" in it }
                            "no downgrade refusal at b".takeIf {
                                world.log.drop(restoreAt).none { line ->
                                    "b core DowngradeRefused" in line
                                }
                            }
                        },
                        w(B),
                        wipe(A, WipeKind.RESTART),
                    )
                val crossing = if (pinFirst) listOf(pin(A), p(A), p(B), p(A)) else listOf(p(A), pin(A), p(B), p(A))
                val entered =
                    Act.Check("a entered the set and its restore's loss stands or was answered", { world ->
                        val a = world.phone(A)
                        when {
                            !a.inSet -> "a never entered the set"
                            a.set.sessions.none { it.ours && it.flagged } && a.set.declared == null -> "a carries no declaration"
                            else -> null
                        }
                    }, sub++)
                val carried = listOf(w(A), w(B)) + (1..3).flatMap { listOf(e(Ms.MIN), p(B), p(A)) }
                out +=
                    NamedSchedule(
                        "a downgrade refusal's owed v4 reset crossing a restorer's declaration owed after a restart, " +
                            "${if (pinFirst) "pin first" else "reset first"}, $order",
                        relayOnly.copy(start = StartKind.CARDS, idOrder = order),
                        opening + refusal + crossing + entered + carried + converge(),
                    )
            }
        }
    }

    /**
     * A restorer's migrated classical declared session under B's refusing lock, 60 h on, two orders per id order.
     * Heard: [restoreDowngradeCrossings]'s pin-first order, then three 20 h stretches with a DM each way; A hears B's v4
     * declaration first, so its classical one folds into that loss: A sends no reset again, B's declarations stay within
     * A's refused copies, and A's last DM rides B's declaration. Unheard: A pins B and pulls nothing for 60 h while B pulls
     * A's DMs; A's first seal mints the v4 upgrade that replaces the classical declaration (revision 169 as amended by 175),
     * read by [upgradeChecks].
     */
    private fun refusedDeclarationPastTheRetry(out: MutableList<NamedSchedule>) {
        val dmSeal = Regex("""seal f\d+ a→b (\S+) .* Dm\(""")
        for (order in IdOrder.entries) {
            val opening = listOf(pin(B), w(B), p(A), w(A), p(B), p(A), p(B))
            val refusal = listOf(wipe(A, WipeKind.RESTORE), p(B), w(B), wipe(A, WipeKind.RESTART))
            val crossing = listOf(pin(A), p(A), p(B), p(A))
            val stretches = (1..3).flatMap { listOf(e(20 * Ms.HOUR), w(A), w(B), p(B), p(A), p(B), p(A)) }

            fun checks() =
                loggedCheck("a sends no reset again and mints nothing more, b's declarations stay within a's copies, b's wins") { world ->
                    val flagged =
                        world.log.mapNotNull {
                            flaggedSeal.find(it)?.destructured?.let { (side, alias, what) ->
                                Triple(side, alias, what)
                            }
                        }
                    val aV4 = flagged.filter { it.first == "a" && it.second.endsWith("q") }.map { it.second }.distinct()
                    val aCopies = flagged.count { it.first == "a" && it.third == "Reset" }
                    val bDeclared = flagged.filter { it.first == "b" && it.third == "Reset" }.map { it.second }.distinct()
                    val lastDm = world.log.mapNotNull { dmSeal.find(it)?.groupValues?.get(1) }.lastOrNull()
                    noRetry(flagged) ?: when {
                        aV4.isNotEmpty() -> "a minted a v4 declaration: $aV4"
                        bDeclared.size > aCopies -> "b declared ${bDeclared.size} sessions against $aCopies refused copies"
                        lastDm == null || lastDm !in bDeclared -> "a's last DM rides $lastDm, not one of b's declarations $bDeclared"
                        else -> null
                    }
                }
            out +=
                NamedSchedule(
                    "a restorer's migrated classical declaration under a refusing lock, b's declaration heard, 60 h on, $order",
                    relayOnly.copy(start = StartKind.CARDS, idOrder = order),
                    opening + refusal + crossing + converge() + stretches + checks() + converge(),
                )
            // A pulls nothing for 60 h, so b's declaration doesn't reach it; b pulls each of a's DMs. Then a pulls, and the
            // pair meets. The upgrade (revision 169 as amended by 175, §6's standing clause): toward a keep-set peer whose lock
            // refuses classical, a's first seal after the pin mints the v4 declaration that replaces the classical one.
            val standing = listOf(pin(A)) + (1..3).flatMap { listOf(e(20 * Ms.HOUR), w(A), p(B)) }
            out +=
                NamedSchedule(
                    "a restorer's migrated classical declaration upgraded unheard under a refusing lock, 60 h on, $order",
                    relayOnly.copy(start = StartKind.CARDS, idOrder = order),
                    opening + refusal + standing + listOf(p(A), p(B), p(A), p(B)) + converge() + upgradeChecks() + converge(),
                )
        }
    }

    /**
     * A check that reads the run's step log, which only a world that keeps one has ([SessionSetWorld.keepsLog]: the
     * named-schedule test's). Only the vector builder's worlds, which keep no log, skip it, and the traces they record are
     * the same either way; a world that keeps a log and finds it empty fails.
     */
    private fun loggedCheck(
        label: String,
        read: (SessionSetWorld) -> String?,
    ) = Act.Check(label, { world ->
        when {
            !world.keepsLog -> null
            world.log.isEmpty() -> "a world that keeps a log kept none"
            else -> read(world)
        }
    }, sub++)

    /** A flagged init's seal: the sender, the session's alias (its kind's letter last) and the content. */
    private val flaggedSeal = Regex("""seal f\d+ ([ab])→[ab] (\S+) se=\S+ n=\S+ pe=\S+ init! (\w+)""")

    /** A DM's seal: the sender, the session's alias and the DM. */
    private val dmSealAny = Regex("""seal f\d+ ([ab])→[ab] (\S+) .* Dm\(msg=(\d+)""")

    /**
     * The unheard order's checks, to the contract: a's v4 upgrade replaces its migrated classical declaration (one v4 mint
     * for the one standing); b hears it as a loss, its `at` newer than every init of a's that b holds; a sends no reset
     * again, so the 48 h retry never fires once the loss is heard; and every DM either side wrote since the restore is
     * acked, its last seal under the upgrade. P1-P5 are the run's own.
     */
    private fun upgradeChecks() =
        loggedCheck("a's v4 upgrade replaces its classical declaration, b hears it as a loss, every DM re-sealed under it") { world ->
            val flagged =
                world.log.mapNotNull {
                    flaggedSeal.find(it)?.destructured?.let { (side, alias, what) ->
                        Triple(side, alias, what)
                    }
                }
            val aV4 = flagged.filter { it.first == "a" && it.second.endsWith("q") }.map { it.second }.distinct()
            val upgrade = aV4.singleOrNull()
            when {
                upgrade == null -> "a minted ${aV4.size} v4 declarations: $aV4"
                else -> upgradeHeard(world, upgrade) ?: noRetry(flagged) ?: everyDmUnder(world, upgrade)
            }
        }

    /** [upgrade] replaced a's classical declaration, and b holds it heard as a loss, newer than every init of a's it holds. */
    private fun upgradeHeard(
        world: SessionSetWorld,
        upgrade: String,
    ): String? {
        val b = world.phone(B).set
        val heard = b.sessions.firstOrNull { !it.ours && it.id.toString().startsWith(upgrade.dropLast(1)) }
        val otherInits = b.sessions.filter { !it.ours && it !== heard }.mapNotNull { it.initAt }
        val declared =
            world
                .phone(A)
                .set.declared
                ?.let { world.phone(A).roots[it] }
        return when {
            declared != null && declared.kind != Kind.POST_QUANTUM -> "a's declared session is still ${declared.kind}"
            heard == null -> "b holds no session $upgrade from a"
            !heard.heardLoss -> "b added a's upgrade $upgrade without hearing a loss"
            otherInits.any { at -> (heard.initAt ?: Long.MIN_VALUE) <= at } -> "a's upgrade at=${heard.initAt} isn't newer than $otherInits"
            else -> null
        }
    }

    /** a sealed its reset once (the restore's classical one): the 48 h retry never fired. */
    private fun noRetry(flagged: List<Triple<String, String, String>>): String? {
        val resets = flagged.count { it.first == "a" && it.third == "Reset" }
        return "a sent $resets reset copies: the retry fired".takeIf { resets != 1 }
    }

    /** Every DM either side wrote is acked, and each sealed since the restore was last sealed under [upgrade]. */
    private fun everyDmUnder(
        world: SessionSetWorld,
        upgrade: String,
    ): String? {
        val unacked =
            listOf(A, B).flatMap { side ->
                world
                    .phone(side)
                    .outbox.values
                    .filter { !it.acked }
                    .map { "${"ab"[side]}:${it.msg}" }
            }
        val seals = world.log.mapNotNull { dmSealAny.find(it)?.destructured }
        val restoreAt = world.log.indexOfFirst { "Wipe(side=0, kind=RESTORE" in it }
        val since =
            world.log
                .drop(restoreAt)
                .mapNotNull { dmSealAny.find(it)?.destructured?.component3() }
                .toSet()
        val notUnder = since.filter { msg -> seals.last { it.component3() == msg }.component2() != upgrade }
        return when {
            unacked.isNotEmpty() -> "unacked DMs $unacked"
            notUnder.isNotEmpty() -> "DMs $notUnder last sealed outside the upgrade $upgrade"
            else -> null
        }
    }

    /** How long the delayed seal's stamp trails its declaration: inside θ, so it reads as a burst, never a clock step. */
    private const val DELAYED_SEAL_MS = 5_000L
}
