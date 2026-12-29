package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.mesh.ResealRuns
import app.getknit.knit.mesh.ResetReseal
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine.OpenOutcome
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionSetPolicy
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.protocol.EncEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.yield
import kotlin.coroutines.ContinuationInterceptor
import kotlin.random.Random

/**
 * One seeded run of the session set's real-engine soak ([RatchetSoakSetTest]): two [SetSoakSide]s, a seeded router
 * between them, and the oracle. Its shape is iOS's set soak's (`RatchetSoakTests+Set.swift`), its draws its own:
 * [MESSAGES] DMs, each a step of up to two minutes, with loss, reordering, re-serves of a DM's first copy within
 * custody's day, each a first verdict unless the recipient's router (the real [SeenSet], with its reopen guards) absorbs
 * it; a both-start race on half the seeds; one or two on-demand declarations (crossing on half); a two-day gap; a wipe of
 * one phone on half the seeds, of one of Android's three kinds ([WipeKind]); a restart on a quarter; and on half, one
 * phone's KEM prekey rotated past the kept window at once, the peer pinning the newest up to an hour later. Each run adds
 * sessions, confirms them, hears losses, re-seals unacknowledged DMs (revision 167's armed runs among them) and drops
 * sessions by age.
 *
 * The re-seal is thinner than `MeshManager`'s: every unacknowledged DM at once, with no batches of 50 gated on ✓✓s and
 * no quota, then its one second pass ([ResetReseal.SECOND_PASS_MS], `ResealRuns.servable`). ✓✓s ride on the next DM
 * copy that opens, never a frame of their own. One clock, as iOS's soak has: no rule compares the two phones' clocks
 * (§8). No signed-prekey rotation and no relay. A carrier never re-offers a copy whose id its recipient's own custody
 * holds since its last wipe ([reoffers]).
 *
 * Everything runs on one thread, the seed's ([scope]'s dispatcher, which Room's queries share): no open, seal, tick or
 * peek interleaves with another, so a peek and the commit after it never race, and the order of the seeded draws is the
 * seed's alone. Property 5 counts a copy as one that would have opened only when its recipient held its session at the
 * seal and a lock-free peek there opened it (session and epoch, revision 16); judged at the seal alone, the narrower
 * reading revision 20 allows, it excuses fewer.
 */
@Suppress("LargeClass", "TooManyFunctions") // one run's driver, router and oracle over one shared book, as iOS's SetSoakRun
internal class SetSoakRun(
    val seed: Int,
    scope: CoroutineScope,
) {
    private val random = Random(seed)
    var now = START
        private set
    private var step = -1

    // The smaller node id wins a race: which phone holds it is the seed's draw.
    private val aliceSmaller = random.nextBoolean()
    private val queries = checkNotNull(scope.coroutineContext[ContinuationInterceptor]) { "the seed's own dispatcher" }
    val alice = SetSoakSide("alice", if (aliceSmaller) "aaaaaaaa" else "bbbbbbbb", { now }, scope, queries)
    val bob = SetSoakSide("bob", if (aliceSmaller) "bbbbbbbb" else "aaaaaaaa", { now }, scope, queries)
    private val books = mapOf(alice to Book(), bob to Book())
    val tally = Tally()
    val failures = mutableListOf<String>()
    val events = ArrayList<String>()

    init {
        alice.peer = bob
        bob.peer = alice
    }

    /** Android's unmarked losses (revision 167) and the marked one, and how each maps iOS's reinstall. */
    enum class WipeKind {
        /**
         * The database key lost: `DatabaseKey`'s Lost branch deletes the whole `knit.db`, so every ratchet and set row, the
         * contacts, the DH pin (`peers`) and the post-quantum pins (`PeerPq*`) go; `identity.key` (identity, prekeys, the
         * answered record) stays. The peer is unknown until its pin comes back by first use and the user accepts it again,
         * as [RESTORE_NEWER_CONTACT]. No reset; the next start marks the answered record's ids, with a state loss toward each
         * peer the record names, by the production rule (revisions 176 and 183: [LostDatabaseKey.marks],
         * [RatchetSessions.markAnsweredBeforeLoss]). The outbox goes with the database.
         */
        DATABASE_KEY,

        /**
         * A restore of a backup older than the contact: the rows gone as above, and the peer unknown (no pin, outside the
         * keep set) until the user accepts it again. No mark: the restore's reset set never names it.
         */
        RESTORE_NEWER_CONTACT,

        /**
         * A restore of a backup that knew the peer: the ratchet rows gone (a backup leaves them out), the restore mark written
         * with the backup's answered record, `finishRestore`'s reset, and the backup's unacknowledged DMs back in the outbox.
         */
        RESTORE_MARKED,
    }

    /** One copy on the way: a DM ([body]) or a declaration (none), the ✓✓s it carries, and what the oracle reads of its seal. */
    inner class Copy(
        val id: String,
        val copy: Int,
        val envelope: EncEnvelope,
        val sentAt: Long,
        val body: String?,
        val acks: Set<String>,
        val from: SetSoakSide,
        val to: SetSoakSide,
        /** The root tag of the session it was sealed under (a DM's; null for a declaration). */
        val rootTag: Long?,
        val sealedAt: Long,
        /** Whether the recipient held [rootTag] at the seal, and its wipe count then (property 1). */
        val heldAtSeal: Boolean,
        val recipientWipes: Int,
    ) {
        val key: String get() = "$id#$copy"
    }

    /** A copy a router absorbed, and when; [original] when it stands for a re-seal custody never kept. */
    private class Absorbed(
        val copy: Copy,
        val at: Long,
        val original: Boolean,
    )

    /** A re-seal run's one second pass: when it falls due, and the DMs the run sealed. */
    private class SecondPass(
        val dueAt: Long,
        val ids: Set<String>,
        val run: Int,
    )

    /** What one phone's pipeline and outbox hold, and what the oracle records of it. Wipes reset the first group only. */
    private class Book {
        // The outbox and the pipeline: lost with the database.
        val unacked = LinkedHashMap<String, String>()
        val toAck = LinkedHashSet<String>()
        val waiting = LinkedHashMap<String, String>()

        /** DMs a restore put back in the outbox (the backup's messages). */
        val restored = HashSet<String>()
        val carried = HashSet<String>()
        val refused = ArrayList<SetSoakRun.Copy>()
        val secondPasses = ArrayList<SecondPass>()
        val offeredSinceWipe = HashSet<String>()
        val openedSinceWipe = HashSet<String>()
        val seenSessions = HashSet<String>()
        val droppedSessions = HashSet<String>()
        val liveOurs = HashSet<String>()
        var lastSweep = START
        var reacceptAt: Long? = null

        /** When this phone pins the peer again by trust on first use, after losing its pin. */
        var tofuAt: Long? = null

        /** When this phone pins the peer's newest KEM prekey, after the peer rotated. */
        var pinAt: Long? = null

        // The oracle's record: kept across wipes.
        val delivered = HashSet<String>()
        val offeredEver = HashSet<String>()
        val openedCopies = HashSet<String>()
        val reachedMember = HashSet<String>()
        val epochGone = HashSet<String>()
        var wipes = 0
        var wipedAt: Long? = null

        /** The root tags this phone held at any time before its last wipe. */
        val heldBeforeWipe = HashSet<Long>()
        val heldSinceWipe = HashSet<Long>()
        val wipeTimes = ArrayList<Long>()
        val lossesApplied = ArrayList<Long>()

        /** Per wipe of the peer: the DMs this phone owed it, by when that list was read. */
        val owedTo = ArrayList<Pair<Long, MutableSet<String>>>()
        var runsSincePeerWipe = 0

        fun wipe(at: Long) {
            unacked.clear()
            toAck.clear()
            waiting.clear()
            restored.clear()
            carried.clear()
            refused.clear()
            secondPasses.clear()
            offeredSinceWipe.clear()
            openedSinceWipe.clear()
            heldBeforeWipe += heldSinceWipe
            heldSinceWipe.clear()
            seenSessions.clear()
            droppedSessions.clear()
            liveOurs.clear()
            wipes++
            wipedAt = at
            wipeTimes += at
        }
    }

    private val inFlight = ArrayList<Copy>()
    private val graveyard = ArrayList<Copy>()
    private val absorbed = ArrayList<Absorbed>()
    private val originals = HashMap<String, Copy>()
    private val copies = HashMap<String, Int>()
    private val composed = HashMap<String, Long>()
    private val lastStamp = HashMap<String, Long>()
    private val sender = HashMap<String, SetSoakSide>()
    private val copySessions = HashMap<String, LinkedHashSet<Long>>()
    private val absorbedKeys = HashSet<String>()

    /** Copies that reached a phone that didn't know its sender (a restore older than the contact): offered, not lost. */
    private val unknownDoorKeys = HashSet<String>()

    /** The session each phone's newest DM copy went under: properties 2 and 3 read them once the pair has talked. */
    private val lastSealTag = HashMap<SetSoakSide, Long>()

    /** Per DM, its re-seals sealed under a session the recipient held then (property 5's network excuse). */
    private val resealsWouldOpen = HashMap<String, MutableSet<String>>()

    /** Per DM, every re-seal: its copy, its pass and its run. */
    private val resealsOf = HashMap<String, MutableList<Reseal>>()

    private class Reseal(
        val key: String,
        val pass: SetSoakOracle.PassKind,
        val run: Int?,
        val sealedAt: Long,
    )

    private var runs = 0
    private val history = HashMap<String, MutableList<String>>()
    private var declarations = 0

    private val SetSoakSide.book: Book get() = checkNotNull(books[this])
    private val SetSoakSide.other: SetSoakSide get() = peer

    private fun ev(line: String) {
        if (events.size < MAX_EVENTS) events += "s$step t${now - START} $line"
    }

    private fun hist(
        id: String,
        line: String,
    ) {
        history.getOrPut(id) { ArrayList() } += "s$step t${now - START} $line"
    }

    private fun fail(line: String) {
        failures += "seed $seed s$step: $line"
        ev("FAIL $line")
    }

    // MARK: the schedule

    @Suppress("CyclomaticComplexMethod", "LongMethod") // one deliberate schedule, as RatchetSoakTest's
    suspend fun run() {
        if (random.nextBoolean()) {
            // A both-start race: each seals its first DM before either hears the other.
            send(alice, -2)
            send(bob, -1)
            tally.races++
        }
        val declareAt = random.nextInt(MESSAGES / 4, MESSAGES / 2)
        val crossing = random.nextBoolean()
        val declarer = if (random.nextBoolean()) alice else bob
        val gapAt = random.nextInt(MESSAGES / 2, 3 * MESSAGES / 4)
        val wipeAt = if (random.nextBoolean()) random.nextInt(MESSAGES / 8, 3 * MESSAGES / 4) else null
        val wiped = if (random.nextBoolean()) alice else bob
        val wipeKind = WipeKind.entries[random.nextInt(WipeKind.entries.size)]
        val restartAt = if (random.nextInt(4) == 0) random.nextInt(MESSAGES) else null
        val restarted = if (random.nextBoolean()) alice else bob
        // Half the seeds rotate one phone's KEM prekey past the kept window at once, so its frames' inits under the
        // pruned ones meet a receiver that no longer holds them; the peer pins the newest a while later (its `pqkeys`).
        val rotateAt = if (random.nextBoolean()) random.nextInt(MESSAGES / 8, 7 * MESSAGES / 8) else null
        val rotator = if (random.nextBoolean()) alice else bob
        val pinDelay = random.nextLong(MINUTE, HOUR)
        ev(
            "PLAN race? declareAt=$declareAt crossing=$crossing declarer=${declarer.name} gapAt=$gapAt wipeAt=$wipeAt " +
                "wiped=${wiped.name} kind=$wipeKind restartAt=$restartAt restarted=${restarted.name} rotateAt=$rotateAt " +
                "rotator=${rotator.name} alice=${alice.nodeId}",
        )
        for (s in 0 until MESSAGES) {
            step = s
            advance(if (s == gapAt) GAP_MS else random.nextLong(1L, 120_000L))
            if (s == wipeAt) wipe(wiped, wipeKind)
            if (s == restartAt) restart(restarted)
            if (s == rotateAt) rotate(rotator, pinDelay)
            if (s == declareAt) {
                declare(declarer)
                if (crossing) declare(declarer.other)
            }
            send(if (random.nextBoolean()) alice else bob, s)
            shuffle()
            if (graveyard.isNotEmpty() && random.nextInt(6) == 0) {
                // Custody keeps only a DM's first copy, so what a carrier serves again is #0, never a re-seal.
                val replay = served(graveyard[random.nextInt(graveyard.size)])
                if (held(replay) && reoffers(replay)) deliver(replay)
            }
            housekeeping()
        }
        step = MESSAGES
        drain()
    }

    /** Moves the clock by [ms], an hour at a time past an hour, each slice running what time drives on both phones. */
    private suspend fun advance(ms: Long) {
        var left = ms
        while (left > 0) {
            // A slice ends at the next second pass due, as the 60 s tick runs it whether or not anyone is linked.
            val nextPass =
                listOf(alice, bob)
                    .flatMap { it.book.secondPasses }
                    .minOfOrNull { it.dueAt }
                    ?.minus(now)
                    ?.takeIf { it > 0 }
            // So does the earliest re-seal run due on either phone (an armed run's or a deferred loss's), as the tick runs it.
            val nextRun =
                listOf(alice, bob)
                    .mapNotNull { it.record()?.set?.resealDueAt }
                    .minOrNull()
                    ?.minus(now)
                    ?.takeIf { it > 0 }
            val slice = minOf(left, HOUR, nextPass ?: HOUR, nextRun ?: HOUR)
            left -= slice
            now += slice
            val due = absorbed.filter { now - it.at >= SeenSet.DEFAULT_TTL_MS }
            absorbed.removeAll(due.toSet())
            inFlight += due.filter { reoffers(it.copy) }.map { it.copy }
            for (side in listOf(alice, bob)) {
                side.book.tofuAt
                    ?.takeIf { it <= now }
                    ?.let { tofu(side) }
                side.book.reacceptAt
                    ?.takeIf { it <= now }
                    ?.let { reaccept(side) }
                side.book.pinAt
                    ?.takeIf { it <= now }
                    ?.let { pin(side) }
                timers(side)
            }
            // The 60 s tick's second passes and held re-sends (`resealSecondPass`, the quota's retries).
            housekeeping()
            observe()
        }
    }

    /** The 60 s pass (`InboundPipeline.stepSetTimers`) and the hourly sweep (`MeshManager.sweepKeyRetention`). */
    private suspend fun timers(side: SetSoakSide) {
        if (now - side.book.lastSweep >= HOUR) {
            side.book.lastSweep = now
            side.sessions.sweep(now)
        }
        side.sessions.stepSetTimers(now, restarted = false).forEach { (_, effects) -> apply(side, effects, "tick") }
        side.sessions.declarationsDue().forEach { _ -> mint(side, RatchetSessions.ResetCause.OWED_DECLARATION, "due") }
    }

    private suspend fun wipe(
        side: SetSoakSide,
        kind: WipeKind,
    ) {
        ev("WIPE ${side.name} $kind ${state(side)}")
        tally.wipes++
        tally.wipesBy.merge(kind.name, 1, Int::plus)
        // What the other phone owes the wiped one now: every DM it hasn't seen acknowledged.
        side.other.book.owedTo += now to
            side.other.book.unacked.keys
                .toMutableSet()
        side.other.book.runsSincePeerWipe = 0
        val unacked = side.book.unacked.toMap()
        side.book.wipe(now)
        side.loseDatabase()
        when (kind) {
            // Both lose the peer with the database (crypto review B1): no pin, no KEM pin, outside the keep set, until the
            // user accepts it again. Nothing sent. A lost key alone keeps `identity.key` with the record of what was answered
            // up to the loss, and the next start marks its ids and a state loss as the phone does (revisions 176 and 183),
            // before any frame reaches it. A restore older than the contact carries no record of it, and no mark.
            // The pin comes back by trust on first use a few minutes on, with the peer's profile and `pqkeys`; the user's accept
            // is a later event (crypto review, round 3).
            WipeKind.DATABASE_KEY, WipeKind.RESTORE_NEWER_CONTACT -> {
                if (kind == WipeKind.DATABASE_KEY) markAnsweredAfterLoss(side)
                side.pinsPeer = false
                side.acceptsPeer = false
                val pinAt = now + random.nextLong(MINUTE, 10 * MINUTE)
                side.book.tofuAt = pinAt
                side.book.reacceptAt = pinAt + random.nextLong(5 * MINUTE, 3 * HOUR)
            }

            WipeKind.RESTORE_MARKED -> {
                // The backup was taken some time before the wipe: its `identity.key` carries the inits answered by then,
                // read within their 48 h as `markRestoreIfPending` reads them.
                val backupAt =
                    random.nextLong(
                        side.book.wipeTimes
                            .dropLast(1)
                            .lastOrNull() ?: START,
                        now + 1,
                    )
                val answered = answeredAt(side, backupAt)
                // Only the ratchet tables stay out of a backup: its messages come back, so the DMs written by then and
                // still unacknowledged are this phone's outbox again.
                unacked.filterKeys { (composed[it] ?: Long.MAX_VALUE) <= backupAt }.forEach { (id, body) ->
                    side.book.unacked[id] = body
                    side.book.restored += id
                }
                ev(
                    "RESTORE ${side.name} backup at ${backupAt - START}, ${answered.size} answered init(s), " +
                        "${side.book.restored.size} DM(s)",
                )
                side.sessions.markRestored(listOf(side.other.nodeId), now, mapOf(side.other.nodeId to answered))
                // `finishRestore`'s reset toward each wiped peer: toward a set peer, the owed state loss's declaration.
                mint(side, RatchetSessions.ResetCause.AFTER_WIPE, "restore")
            }
        }
        observe()
    }

    /**
     * A lost key's marks at the next start (revision 176), by the production rule: the record as `identity.key` holds it at
     * the loss (bounded as `IdentityKeyStore.boundAnswered` keeps it, 8 a peer), read for the loss's time by
     * [LostDatabaseKey.marks] and written by [RatchetSessions.markAnsweredBeforeLoss] on the facade the loss left.
     */
    private suspend fun markAnsweredAfterLoss(side: SetSoakSide) {
        val peer = side.other.nodeId
        val record = IdentityKeyStore.boundAnswered(side.answered.map { (alias, at) -> AnsweredInit(peer, alias.toByteArray(), at) }, now)
        val marks = LostDatabaseKey.marks(record, now)
        side.sessions.markAnsweredBeforeLoss(marks, now)
        val marked = marks.values.sumOf { it.size }
        tally.lostKeyMarks += marked
        ev("LOST-KEY ${side.name} $marked answered init(s) marked")
    }

    /**
     * The answered record a backup taken at [backupAt] carries toward the peer, read at the restore within its 48 h: bounded
     * as `IdentityKeyStore.boundAnswered` keeps it (8 a peer), so a long run doesn't hand entry more than the store keeps.
     */
    private fun answeredAt(
        side: SetSoakSide,
        backupAt: Long,
    ): List<SessionId> {
        val peer = side.other.nodeId
        val written = side.answered.filter { (_, at) -> at <= backupAt }.map { (alias, at) -> AnsweredInit(peer, alias.toByteArray(), at) }
        return IdentityKeyStore.boundAnswered(written, now).map { SessionId.of(it.alias) }
    }

    /** Trust on first use: the peer's profile and `pqkeys` pin it again as they are now; it is a stranger until accepted. */
    private fun tofu(side: SetSoakSide) {
        side.book.tofuAt = null
        side.pinsPeer = true
        side.pinnedPeerKem = side.other.kemId
        ev("TOFU ${side.name} pins ${side.other.name} again (KEM ${side.pinnedPeerKem}), a stranger until accepted")
    }

    private suspend fun reaccept(side: SetSoakSide) {
        side.book.reacceptAt = null
        side.acceptsPeer = true
        ev("REACCEPT ${side.name}")
        // The pin and the accept are inputs: a declaration owed toward the peer goes now (`onPeerAccepted`).
        if (side.sessions.declarationDue(side.other.nodeId)) mint(side, RatchetSessions.ResetCause.OWED_DECLARATION, "accept")
    }

    private fun rotate(
        side: SetSoakSide,
        pinDelay: Long,
    ) {
        repeat(SetSoakSide.KEM_KEPT + 1) { side.rotateKem() }
        tally.kemRotations++
        side.other.book.pinAt = now + pinDelay
        ev("ROTATE ${side.name} KEM prekeys to ${side.kemId}; ${side.other.name} pins it in ${pinDelay / MINUTE} min")
    }

    private suspend fun pin(side: SetSoakSide) {
        side.book.pinAt = null
        side.pinnedPeerKem = side.other.kemId
        ev("PIN ${side.name} pins ${side.other.name}'s KEM prekey ${side.pinnedPeerKem}")
        // A pin is an input: a declaration owed and waiting on the peer's keys goes now (`afterPqPin`).
        if (side.sessions.declarationDue(side.other.nodeId)) mint(side, RatchetSessions.ResetCause.OWED_DECLARATION, "pin")
    }

    private suspend fun restart(side: SetSoakSide) {
        ev("RESTART ${side.name}")
        tally.restarts++
        side.restart()
        side.sessions.stepSetTimers(now, restarted = true).forEach { (_, effects) -> apply(side, effects, "start") }
        side.sessions.declarationsDue().forEach { _ -> mint(side, RatchetSessions.ResetCause.OWED_DECLARATION, "start") }
    }

    private suspend fun declare(side: SetSoakSide) {
        if (!side.acceptsPeer) return
        if (mint(side, RatchetSessions.ResetCause.ON_DEMAND, "on demand")) tally.onDemand++
    }

    /** Mints a declaration of [cause] (`sendSessionResetTyped`), in a frame of its own; true when it went. */
    private suspend fun mint(
        side: SetSoakSide,
        cause: RatchetSessions.ResetCause,
        why: String,
    ): Boolean {
        val id = "d$seed-${declarations++}-${side.name}"
        val sealed = side.reset(id, now, cause) as? RatchetSessions.ResetSeal.Sealed
        ev("DECLARE ${side.name} $id $cause ($why) ${if (sealed != null) "sealed" else "declined"} ${state(side)}")
        drainFired(side)
        sealed ?: return false
        tally.declarations++
        enqueue(declarationCopy(side, id, sealed.envelope, sealed.sentAt))
        return true
    }

    private fun declarationCopy(
        side: SetSoakSide,
        id: String,
        envelope: EncEnvelope,
        sentAt: Long,
    ) = Copy(id, 0, envelope, sentAt, null, emptySet(), side, side.other, null, now, false, side.other.book.wipes)

    private suspend fun send(
        side: SetSoakSide,
        at: Int,
    ) {
        // After a lost database or a restore that predates the contact, the user doesn't write to it until they accept it.
        if (!side.acceptsPeer) return
        val id = "m$seed-$at-${side.name}"
        val body = "$id from ${side.name}"
        composed[id] = now
        sender[id] = side
        side.book.unacked[id] = body
        if (!seal(side, id, body, resend = false)) side.book.waiting[id] = body
    }

    /** Seals DM [id] from [side]; true when a copy went. */
    private suspend fun seal(
        side: SetSoakSide,
        id: String,
        body: String,
        resend: Boolean,
        // Which pass sealed it, and the run whose batch it belongs to (revision 172's second-pass rule).
        pass: SetSoakOracle.PassKind = SetSoakOracle.PassKind.RESEAL,
        run: Int? = null,
    ): Boolean {
        val declared = ArrayList<Copy>()
        val declarationId = "d$seed-${declarations++}-${side.name}"
        val heldBefore = side.other.held()
        val tagged =
            side.seal(id, body, now, resend, declarationId) { envelope, sentAt ->
                declared += declarationCopy(side, declarationId, envelope, sentAt)
            }
        declared.forEach {
            tally.declarations++
            tally.declaredFirst++
            ev("DECLARE-FIRST ${side.name} ${it.id} ahead of $id")
            enqueue(it)
        }
        if (tagged == null) {
            ev("WAIT ${side.name} $id resend=$resend ${state(side)}")
            hist(id, "${side.name} waits (resend=$resend)")
            drainFired(side)
            return false
        }
        val n = copies.getOrDefault(id, 0)
        copies[id] = n + 1
        val acks = side.book.toAck.toSet()
        side.book.toAck.clear()
        val copy =
            Copy(
                id,
                n,
                tagged.envelope,
                tagged.sentAt,
                body,
                acks,
                side,
                side.other,
                tagged.rootTag,
                now,
                tagged.rootTag in heldBefore,
                side.other.book.wipes,
            )
        if (n == 0) originals[id] = copy
        lastStamp[id] = tagged.sentAt
        copySessions.getOrPut(id) { LinkedHashSet() } += tagged.rootTag
        lastSealTag[side] = tagged.rootTag
        if (n > 0) {
            val fate = Reseal(copy.key, pass, run, now)
            resealsOf.getOrPut(id) { ArrayList() } += fate
            // Would-open is session and epoch (crypto review B2, rev 16): the recipient holds the session and its lock-free
            // peek opens the copy now. The peek writes nothing and draws nothing, so the schedule doesn't move.
            if (copy.heldAtSeal && side.other.knowsPeer && side.other.peeks(copy.envelope, id, tagged.sentAt, now)) {
                resealsWouldOpen.getOrPut(id) { HashSet() } += copy.key
            } else if (copy.heldAtSeal) {
                tally.heldButWouldNotOpen++
            }
        }
        hist(id, "${side.name} seals #$n under ${tag(tagged.rootTag)} (peer holds it: ${copy.heldAtSeal}) resend=$resend")
        ev("SEAL ${copy.key} under ${tag(tagged.rootTag)} ${state(side)}")
        enqueue(copy)
        drainFired(side)
        return true
    }

    private fun enqueue(copy: Copy) {
        inFlight += copy
    }

    /** A few in-flight copies delivered now, delayed or lost, in a shuffled order; more while a backlog stands. */
    @Suppress("LoopWithTooManyJumpStatements") // the draw's order is the seed's: one loop keeps it as it ran
    private suspend fun shuffle() {
        val few = random.nextInt(4)
        var backlog = minOf(inFlight.size / 4, BACKLOG_ROUND)
        var taken = 0
        while (inFlight.isNotEmpty()) {
            if (taken >= few) {
                if (backlog <= 0) break
                backlog--
            }
            taken++
            val candidate = inFlight.removeAt(random.nextInt(inFlight.size))
            if (!held(candidate)) {
                graveyard += candidate
                continue
            }
            when (random.nextInt(10)) {
                in 0..6 -> {
                    deliver(candidate)
                    graveyard += candidate
                }

                in 7..8 -> {
                    inFlight += candidate
                }

                else -> {
                    graveyard += candidate
                }
            }
        }
    }

    /** Whether custody still holds [copy]: it keeps a frame a day from its stamp. */
    private fun held(copy: Copy): Boolean = now - copy.sentAt < FORWARD_TTL_MS

    /**
     * Whether a carrier offers [copy] again: never once its recipient's own custody holds the id since its last wipe (the
     * contract's stage 1 scheduler, revision 2), so a re-offer comes only after a wipe.
     */
    private fun reoffers(copy: Copy): Boolean = copy.id !in copy.to.book.carried

    /** What custody serves for [copy]: a DM's first copy, the only one it keeps, for any of its re-seals. */
    private fun served(copy: Copy): Copy = if (copy.copy > 0) originals[copy.id] ?: copy else copy

    // MARK: the router and the open

    private enum class Door { NEW, GUARDED, DROPPED }

    /** `MeshRouter`'s door for [copy] at its recipient: a live reopen guard first (`handleGuarded`), then the seen set. */
    private fun admit(copy: Copy): Door {
        val seen = copy.to.seen
        val guard = seen.guardFor(copy.id)
        if (guard != null) {
            if (guard.sender == copy.from.nodeId && seen.spendTry(copy.id, copy.key)) {
                copy.to.book.carried += copy.id
                hist(copy.id, "#${copy.copy} guarded, delivered to ${copy.to.name}")
                return Door.GUARDED
            }
            hist(copy.id, "#${copy.copy} guarded, dropped at ${copy.to.name}")
            absorb(copy)
            return Door.DROPPED
        }
        if (!seen.add(copy.id)) {
            hist(copy.id, "#${copy.copy} absorbed at ${copy.to.name}")
            absorb(copy)
            return Door.DROPPED
        }
        copy.to.book.carried += copy.id
        return Door.NEW
    }

    private fun absorb(copy: Copy) {
        absorbedKeys += copy.key
        if (copy.copy == 0) {
            absorbed += Absorbed(copy, now, original = false)
        } else {
            originals[copy.id]?.let { absorbed += Absorbed(it, now, original = true) }
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod") // the open's oracle in one place: properties 1 and 4, the guards
    private suspend fun deliver(
        copy: Copy,
        replayed: Boolean = false,
    ) {
        val to = copy.to
        val book = to.book
        // Unpinned (a lost database, a restore that predates the contact), nothing of the peer's opens until its pin comes
        // back; its own custody keeps the frame for a later serve.
        if (!to.knowsPeer) {
            unknownDoorKeys += copy.key
            if (copy.body != null) tally.unknownDoor++
            return
        }
        val door = if (replayed) Door.NEW else admit(copy)
        if (door == Door.DROPPED) return
        val first = book.offeredSinceWipe.add(copy.key)
        book.offeredEver += copy.key
        val heldNow = to.held()
        val sinceWipe = copy.sealedAt > (book.wipedAt ?: Long.MIN_VALUE)
        val opening = to.open(copy.envelope, copy.id, copy.sentAt, now)
        // Membership read after the open (review): a copy whose own init entered the recipient reached it in the set.
        if (copy.body != null && to.record() != null && sinceWipe) book.reachedMember += copy.id
        val outcome = opening.plaintext?.let { "opened" } ?: if (opening.missed) "missed" else "${opening.failure} (${opening.path})"
        hist(copy.id, "#${copy.copy} at ${to.name}${if (replayed) " (replay)" else ""}: $outcome; holds ${heldNow.map(::tag)}")
        ev("OPEN ${copy.key} at ${to.name} $outcome effects=${opening.effects} ${state(to)}")
        if (opening.plaintext != null) {
            tally.opened++
            book.openedCopies += copy.key
            // Once per copy between wipes: a pre-wipe init re-served after a wipe may add its session again (§13).
            if (!book.openedSinceWipe.add(copy.key)) fail("${copy.key} opened twice at ${to.name}")
            to.seen.settle(copy.id, copy.from.nodeId)
            if (copy.body != null) {
                if (String(opening.plaintext) != copy.body) fail("${copy.key} opened at ${to.name} to another DM")
                book.delivered += copy.id
                book.toAck += copy.id
                if (copy.copy > 0) tally.resealedOpened++
            } else if (!opening.plaintext.contentEquals(SetSoakSide.RESET_PLAINTEXT)) {
                fail("declaration ${copy.key} opened at ${to.name} to something else")
            }
            if (door == Door.GUARDED) tally.guardedOpened++
            copy.acks.forEach { book.unacked -= it }
        } else if (!opening.missed) {
            val failure = opening.failure
            // Property 1: a frame sealed under a session its recipient held at the seal, and has held since with no wipe,
            // opens on its first offer. Past its epoch (§2's retention) is counted apart.
            val heldThrough = copy.heldAtSeal && book.wipes == copy.recipientWipes
            if (first && heldThrough && copy.rootTag in heldNow) {
                // Only an epoch lost in a wipe moves to property 5 (revision 5): the recipient held the session before its
                // last wipe, which a session re-added since holds none of the epochs of. A session first held after the wipe
                // has no epoch older than it, so that is the whole test. Retention's loss stays a P1 failure, tagged apart.
                val readded = copy.rootTag in book.heldBeforeWipe || copy.rootTag in copy.from.book.heldBeforeWipe
                val verdict = SetSoakOracle.pastEpoch(failure == OpenOutcome.Failed.EPOCH_GONE, copy.rootTag in book.heldBeforeWipe)
                if (verdict == SetSoakOracle.PastEpoch.LOST_IN_A_WIPE) {
                    tally.p1EpochGone++
                } else {
                    val label =
                        when {
                            verdict == SetSoakOracle.PastEpoch.BY_RETENTION && readded -> {
                                "P1 (past its epoch) [a session the sender re-added after a wipe]"
                            }

                            verdict == SetSoakOracle.PastEpoch.BY_RETENTION -> {
                                "P1 (past its epoch by retention)"
                            }

                            copy.rootTag in book.heldBeforeWipe -> {
                                "P1 [a session the recipient re-added after a wipe]"
                            }

                            readded -> {
                                "P1 [a session the sender re-added after a wipe]"
                            }

                            else -> {
                                "P1"
                            }
                        }
                    fail(
                        "$label: ${copy.key} from ${copy.from.name}, sealed under ${copy.rootTag?.let(
                            ::tag,
                        )} that ${to.name} held at the seal and holds, refused $failure",
                    )
                }
            }
            if (failure == OpenOutcome.Failed.EPOCH_GONE && copy.body != null && book.epochGone.add(copy.id)) tally.epochGone++
            if (first) book.refused += copy
            if (!replayed && (failure in SetSoakSide.TRIGGERING || failure == OpenOutcome.Failed.DOWNGRADE_REFUSED)) {
                if (to.seen.reopen(copy.id, copy.from.nodeId)) {
                    tally.guardsArmed++
                    hist(copy.id, "#${copy.copy} reopened at ${to.name}")
                }
            }
        } else {
            tally.missed++
        }
        apply(to, opening.effects, "open ${copy.key}")
        observe()
        opening.anchoredInitEph?.let { replay(to, it) }
    }

    /** Rule 4's replay (`replayOnAnchor`): each refused copy whose init carries [eph], opened again from own custody. */
    private suspend fun replay(
        side: SetSoakSide,
        eph: ByteArray,
    ) {
        val matching =
            side.book.refused.filter {
                it.envelope.r
                    ?.init
                    ?.eph
                    ?.contentEquals(eph) == true
            }
        side.book.refused.removeAll(matching.toSet())
        for (copy in matching) {
            if (copy.key in side.book.openedCopies) continue
            tally.replays++
            deliver(copy, replayed = true)
        }
    }

    // MARK: effects, re-seals and passes

    /** `InboundPipeline.applySetEffects`, then whatever the seals it made fired. */
    private suspend fun apply(
        side: SetSoakSide,
        effects: List<SessionEffect>,
        why: String,
    ) {
        for (effect in effects) {
            when (effect) {
                SessionEffect.Reseal, SessionEffect.ArmedReseal -> {
                    if (effect == SessionEffect.ArmedReseal) tally.armed++
                    runReseal(side, "$effect from $why")
                }

                is SessionEffect.DeclareLoss -> {
                    mint(side, RatchetSessions.ResetCause.OWED_DECLARATION, "${effect.cause} from $why")
                }

                is SessionEffect.LossHeard -> {
                    tally.lossesHeard++
                    side.book.lossesApplied += now
                    ev("LOSS-HEARD ${side.name} ${effect.id.toString().take(SHORT)}")
                }

                else -> {}
            }
        }
        drainFired(side)
    }

    /** Applies the effects [side]'s seals fired since the last take (`applySealedSetEffects`), until none is left. */
    private suspend fun drainFired(side: SetSoakSide) {
        yield()
        val fired = side.takeFired()
        if (fired.isNotEmpty()) apply(side, fired, "a seal")
    }

    /** `InboundPipeline.runSetReseal`: one run, and once more when a step asked again while it ran (revision 171). */
    private suspend fun runReseal(
        side: SetSoakSide,
        why: String,
    ) {
        if (runResealOnce(side, why)) runResealOnce(side, "follow-on")
    }

    private suspend fun runResealOnce(
        side: SetSoakSide,
        why: String,
    ): Boolean {
        val run = side.sessions.beginResealRun(side.other.nodeId) ?: return false
        tally.reseals++
        val book = side.book
        if (book.owedTo.isNotEmpty() && book.runsSincePeerWipe++ == 0) {
            // The DMs this phone owes the wiped peer, read again at its first run since the wipe.
            book.owedTo.last().second += book.unacked.keys
        }
        var askedAgain = false
        val sealed = LinkedHashSet<String>()
        val runId = runs++
        try {
            // The run reads the cause at its judge and settles it (revision 207), final here: the soak has no spool plane.
            side.sessions.pendingRefundOf(side.other.nodeId)?.let { side.sessions.settleResealRefund(side.other.nodeId, it) }
            for ((id, body) in book.unacked.entries.sortedBy { composed[it.key] }) {
                if (seal(side, id, body, resend = true, run = runId)) sealed += id else book.waiting[id] = body
            }
            if (sealed.isNotEmpty()) book.secondPasses += SecondPass(now + ResetReseal.SECOND_PASS_MS, sealed, runId)
        } finally {
            askedAgain = side.sessions.endReseal(side.other.nodeId, run.generation, true, now)
        }
        ev("RESEAL-RUN ${side.name} ($why) armedOnly=${run.armedOnly} sealed=${sealed.size} of ${book.unacked.size} askedAgain=$askedAgain")
        return askedAgain
    }

    /** Each phone's due second passes, then its waiting DMs sealed again. */
    private suspend fun housekeeping() {
        for (side in listOf(alice, bob)) {
            secondPasses(side)
            if (side.acceptsPeer) retryWaiting(side)
        }
    }

    /** [side]'s due second passes: each DM still unacknowledged whose latest copy a carrier may still serve, sealed again. */
    private suspend fun secondPasses(side: SetSoakSide) {
        val book = side.book
        val due = book.secondPasses.filter { it.dueAt <= now }
        book.secondPasses.removeAll(due.toSet())
        for (pass in due) {
            tally.secondPasses++
            for (id in pass.ids.sortedBy { composed[it] }) {
                val body = book.unacked[id]
                val stamp = lastStamp[id]
                if (body == null || stamp == null || !ResealRuns.servable(stamp, now)) continue
                tally.secondPassSeals++
                if (!seal(side, id, body, resend = true, pass = SetSoakOracle.PassKind.SECOND_PASS, run = pass.run)) {
                    book.waiting[id] = body
                }
            }
        }
    }

    /** [side]'s held DMs, still unacknowledged, sealed again. */
    private suspend fun retryWaiting(side: SetSoakSide) {
        val book = side.book
        val waiting = book.waiting.entries.toList()
        book.waiting.clear()
        for ((id, body) in waiting) {
            if (id in book.unacked && !seal(side, id, body, resend = copies.getOrDefault(id, 0) > 0)) book.waiting[id] = body
        }
    }

    /** Counts the sessions each phone added, confirmed and dropped since the last look, and property 4. */
    private suspend fun observe() {
        for (side in listOf(alice, bob)) {
            val sessions =
                side
                    .record()
                    ?.set
                    ?.sessions
                    .orEmpty()
            side.book.heldSinceWipe += sessions.mapNotNull { it.rootTag }
            if (sessions.size > SessionSetPolicy().cap) fail("P4: ${side.name} holds ${sessions.size} sessions")
            val ids = sessions.map { it.id.toString() }.toSet()
            if (ids.size != sessions.size) fail("P4: ${side.name} holds one session twice")
            val book = side.book
            for (id in ids - book.seenSessions) {
                tally.adds++
                if (id in book.droppedSessions) fail("P4: ${side.name} added ${id.take(SHORT)} again since its last wipe")
            }
            for (id in book.seenSessions - ids) {
                tally.drops++
                book.droppedSessions += id
            }
            book.seenSessions.clear()
            book.seenSessions += ids
            val live = sessions.filter { it.ours && it.state == SessionState.LIVE }.map { it.id.toString() }
            tally.confirms += (live - book.liveOurs).size
            book.liveOurs += live
        }
    }

    // MARK: settling and the oracle

    /** The mesh delivers what custody still holds, then the pair talks until nothing is owed, as iOS's drain does. */
    private suspend fun drain() {
        deliverAll(spaced = true)
        advance(SeenSet.DEFAULT_TTL_MS + MINUTE)
        reserveGraveyard()
        talk(8, 0)
        advance(SeenSet.DEFAULT_TTL_MS + MINUTE)
        reserveGraveyard()
        deliverAll(spaced = false)
        // Two days of the pair's quiet, an hour at a time: what each side left ages out (§7).
        repeat(QUIET_HOURS) { advance(HOUR) }
        talk(4, 8)
        advance(SeenSet.DEFAULT_TTL_MS + MINUTE)
        deliverAll(spaced = false)
    }

    private suspend fun deliverAll(spaced: Boolean) {
        while (inFlight.isNotEmpty()) {
            if (spaced) advance(SECOND)
            val copy = inFlight.removeAt(0)
            if (held(copy)) deliver(copy)
            graveyard += copy
            housekeeping()
        }
    }

    private suspend fun reserveGraveyard() {
        for (copy in graveyard.map(::served).distinctBy { it.key }) if (held(copy) && reoffers(copy)) deliver(copy)
    }

    /** [count] rounds a minute apart, a DM each way in each, every copy delivered at once. */
    private suspend fun talk(
        count: Int,
        first: Int,
    ) {
        for (round in first until first + count) {
            advance(MINUTE)
            step = MESSAGES + 2 * round
            send(alice, step)
            step = MESSAGES + 2 * round + 1
            send(bob, step)
            housekeeping()
            deliverAll(spaced = false)
        }
    }

    /** Properties 2, 3 and 5 once the pair has settled, and the DMs owed a wiped phone. */
    @Suppress("CyclomaticComplexMethod", "LongMethod") // the settled oracle, direction by direction
    suspend fun settle() {
        for ((from, to) in listOf(alice to bob, bob to alice)) {
            val reached = to.book.reachedMember.filter { sender[it] == from }
            val unopened = reached.filter { it !in to.book.delivered }
            for (id in unopened.sorted()) {
                when {
                    lostWithOutbox(id, from) -> {
                        tally.lostOutbox++
                    }

                    excused(id, to) -> {}

                    id in to.book.epochGone -> {
                        tally.p5EpochGone++
                        fail("P5 (past its epoch): $id from ${from.name} reached ${to.name} and never opened: ${trace(id)}")
                    }

                    else -> {
                        fail("P5: $id from ${from.name} reached ${to.name} and never opened: ${trace(id)}")
                    }
                }
            }
            tally.neverDelivered += composed.keys.count { sender[it] == from && it !in to.book.delivered && it !in reached }
            for ((since, owed) in from.book.owedTo) {
                tally.owedAtLoss += owed.size
                for (id in owed.sorted().filter { it !in to.book.delivered }) {
                    // The sender lost its own outbox since (the lost-outbox edge), or the network failed it, as property 5
                    // has it: only re-seals that would have opened count (revision 16).
                    val lostOutbox = from.book.wipeTimes.any { it > since } && id !in from.book.restored
                    if (lostOutbox) tally.owedLostOutbox++
                    if (lostOutbox || excused(id, to, owed = true, since = since)) continue
                    val sessions = copySessions[id].orEmpty()
                    val shape = if (sessions.size >= 3) " [seals under ${sessions.size} sessions]" else ""
                    if (sessions.size >= 3) tally.owedThreeSessions++
                    fail("P5 owed: $id ${from.name} owed the wiped ${to.name} never reached it$shape: ${trace(id)}")
                }
            }
        }
        val a = lastSealTag[alice]
        val b = lastSealTag[bob]
        val aHeldByBob = a != null && a in bob.held()
        val bHeldByAlice = b != null && b in alice.held()
        if (!aHeldByBob || !bHeldByAlice) {
            fail(
                "P2: a send session isn't held by the peer: alice sent under ${a?.let(
                    ::tag,
                )}, bob under ${b?.let(::tag)}; ${state(alice)} ${state(bob)}",
            )
        } else if (a != b) {
            fail("P3: the send sessions differ: alice ${tag(checkNotNull(a))}, bob ${tag(checkNotNull(b))}; ${state(alice)} ${state(bob)}")
        }
    }

    /**
     * The lost-outbox edge (the contract's property 5, revisions 2 and 14): DM [id]'s sender lost its database after
     * writing it and before the first loss it applied after writing it, so no re-seal can carry it.
     */
    private fun lostWithOutbox(
        id: String,
        from: SetSoakSide,
    ): Boolean {
        val written = composed[id] ?: return false
        // A restore that brought the DM back lost nothing of it.
        if (id in from.book.restored) return false
        val wiped = from.book.wipeTimes.firstOrNull { it > written } ?: return false
        return from.book.lossesApplied.none { it in (written + 1) until wiped }
    }

    /**
     * Property 5's excuses for DM [id] at [to] that never opened ([SetSoakOracle.judge], revisions 16, 20 and 172), counted
     * apart by kind: every re-seal that would have opened was lost on the way, or one was dropped as seen at [to] with its
     * batch's second pass sealed after it, and that pass lost too.
     */
    private fun excused(
        id: String,
        to: SetSoakSide,
        owed: Boolean = false,
        // For a DM owed a wiped phone: only copies sealed since that wipe count.
        since: Long = Long.MIN_VALUE,
    ): Boolean {
        // Revision 16's limit, for every cause: only copies under a session the recipient held, which would have opened.
        val wouldOpen = resealsWouldOpen[id].orEmpty()
        val fates =
            resealsOf[id].orEmpty().filter { it.key in wouldOpen && it.sealedAt >= since }.map {
                val fate =
                    when (it.key) {
                        in to.book.offeredEver, in unknownDoorKeys -> SetSoakOracle.Fate.OFFERED
                        in absorbedKeys -> SetSoakOracle.Fate.ABSORBED
                        else -> SetSoakOracle.Fate.LOST
                    }
                SetSoakOracle.ResealFate(it.pass, it.run, it.sealedAt, fate)
            }
        return when (SetSoakOracle.judge(fates)) {
            SetSoakOracle.Delivery.LOST_ON_THE_WAY -> {
                if (owed) tally.owedUnreached++ else tally.p5Network++
                true
            }

            SetSoakOracle.Delivery.SEEN_BEFORE_ITS_SECOND_PASS -> {
                if (owed) tally.owedSeenBeforePass++ else tally.p5SeenBeforePass++
                true
            }

            SetSoakOracle.Delivery.DELIVERED, SetSoakOracle.Delivery.NO_RESEAL -> {
                false
            }
        }
    }

    private fun trace(id: String): String = history[id].orEmpty().joinToString(" | ")

    private suspend fun state(side: SetSoakSide): String {
        val record = side.record() ?: return "${side.name}{none}"
        val sessions =
            record.set.sessions.joinToString(", ") {
                "${it.id.toString().take(SHORT)}/${it.rootTag?.let(::tag) ?: "-"} ${if (it.ours) "ours" else "theirs"} ${it.state}"
            }
        val set = record.set
        return "${side.name}{[$sessions] declared=${set.declared?.toString()?.take(SHORT)} stateLost=${set.stateLost} " +
            "owed=${set.owedDeclaration} due=${set.resealDueAt?.minus(START)} gen=${record.resealGeneration}}"
    }

    fun close() {
        alice.close()
        bob.close()
    }

    /** What a run did, summed over the seeds. */
    class Tally {
        var races = 0
        var adds = 0
        var confirms = 0
        var drops = 0
        var declarations = 0
        var declaredFirst = 0
        var onDemand = 0
        var lossesHeard = 0
        var reseals = 0
        var armed = 0
        var resealedOpened = 0
        var opened = 0
        var missed = 0
        var guardsArmed = 0
        var guardedOpened = 0
        var replays = 0
        var secondPasses = 0
        var secondPassSeals = 0
        var epochGone = 0
        var p1EpochGone = 0
        var p5EpochGone = 0
        var p5Network = 0
        var unknownDoor = 0
        var heldButWouldNotOpen = 0
        var p5SeenBeforePass = 0
        var owedSeenBeforePass = 0
        var wipes = 0
        val wipesBy = sortedMapOf<String, Int>()
        var restarts = 0
        var kemRotations = 0
        var lostOutbox = 0
        var neverDelivered = 0
        var owedAtLoss = 0
        var owedLostOutbox = 0
        var owedUnreached = 0
        var owedThreeSessions = 0
        var lostKeyMarks = 0

        fun add(o: Tally) {
            races += o.races
            adds += o.adds
            confirms += o.confirms
            drops += o.drops
            declarations += o.declarations
            declaredFirst += o.declaredFirst
            onDemand += o.onDemand
            lossesHeard += o.lossesHeard
            reseals += o.reseals
            armed += o.armed
            resealedOpened += o.resealedOpened
            opened += o.opened
            missed += o.missed
            guardsArmed += o.guardsArmed
            guardedOpened += o.guardedOpened
            replays += o.replays
            secondPasses += o.secondPasses
            secondPassSeals += o.secondPassSeals
            epochGone += o.epochGone
            p1EpochGone += o.p1EpochGone
            p5EpochGone += o.p5EpochGone
            p5Network += o.p5Network
            unknownDoor += o.unknownDoor
            heldButWouldNotOpen += o.heldButWouldNotOpen
            p5SeenBeforePass += o.p5SeenBeforePass
            owedSeenBeforePass += o.owedSeenBeforePass
            wipes += o.wipes
            o.wipesBy.forEach { (k, v) -> wipesBy.merge(k, v, Int::plus) }
            restarts += o.restarts
            kemRotations += o.kemRotations
            lostOutbox += o.lostOutbox
            neverDelivered += o.neverDelivered
            owedAtLoss += o.owedAtLoss
            owedLostOutbox += o.owedLostOutbox
            owedUnreached += o.owedUnreached
            owedThreeSessions += o.owedThreeSessions
            lostKeyMarks += o.lostKeyMarks
        }

        override fun toString(): String =
            "races $races, adds $adds, confirms $confirms, drops $drops, declarations $declarations " +
                "(on demand $onDemand, ahead of a re-send $declaredFirst), losses heard $lossesHeard, re-seal runs $reseals " +
                "(armed effects $armed), re-sealed opens $resealedOpened, opens $opened, missed commits $missed, " +
                "guards armed $guardsArmed, guarded opens $guardedOpened, replays $replays, second passes $secondPasses " +
                "sealing $secondPassSeals, DMs past their epoch $epochGone (P1 $p1EpochGone, P5 $p5EpochGone), wipes $wipes " +
                "$wipesBy (answered inits a lost key marked $lostKeyMarks), restarts $restarts, " +
                "DM copies at a phone that didn't know the peer $unknownDoor, " +
                "re-seals under a held session whose peek failed $heldButWouldNotOpen, " +
                "KEM rotations past the window $kemRotations; beside P5: lost with the outbox " +
                "$lostOutbox, every would-open re-seal lost on the way $p5Network, " +
                "a re-seal dropped as seen and its second pass lost $p5SeenBeforePass (owed $owedSeenBeforePass), " +
                "never delivered $neverDelivered; " +
                "owed a wiped phone $owedAtLoss (sender wiped since $owedLostOutbox, every copy lost on the way $owedUnreached, " +
                "failed with seals under 3+ sessions $owedThreeSessions)"
    }

    companion object {
        const val MESSAGES = 240
        const val START = 1_800_000_000_000L
        const val SECOND = 1_000L
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val GAP_MS = 49 * HOUR
        const val QUIET_HOURS = 49
        const val BACKLOG_ROUND = 16
        const val SHORT = 6
        const val MAX_EVENTS = 20_000

        /** Custody's day ([app.getknit.knit.data.forward.ForwardRepository.DEFAULT_TTL_MS]). */
        const val FORWARD_TTL_MS = 24 * HOUR

        fun tag(rootTag: Long): String = "%016x".format(rootTag).take(SHORT)
    }
}
