package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.H
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.MIN
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.opened
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.play
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.start
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.stateOf
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.DeclareLoss
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.LossHeard
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.Reseal
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.DowngradeRefused
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Restarted
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Tick
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Undecryptable
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState.LIVE
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState.PENDING
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState.RECEIVE_ONLY
import app.getknit.knit.mesh.crypto.ratchet.set.TrialOutcome.CONSUMED
import app.getknit.knit.mesh.crypto.ratchet.set.TrialOutcome.NO_SESSION
import app.getknit.knit.mesh.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §6: heard losses, the newest held init, the late window, the burst bound, the standing declaration, declaring. */
@Suppress("LargeClass") // one test per §6 clause and per question-8 answer
class SessionSetLossTest {
    private fun undecryptable(
        frameId: Long,
        now: Long,
        names: SessionId? = null,
        outcomes: List<TrialOutcome> = listOf(NO_SESSION),
    ) = Undecryptable(frameId, outcomes, names, now)

    private val held = arrayOf<SessionEvent>(start(sid(2), at = 1), init(sid(5), at = 100, now = 10))

    // --- revision 77 §1: OweUnreadable, the port's FSR §7 count at entry ---

    /**
     * The session-set contract's revision 190: a peer that left the keep set drops the lock's debt alone. Its 6 h floor stamp
     * stays, as an owed state loss beside it does; any other debt is left as it is.
     */
    @Test
    fun `dropping a lock's debt keeps its floor stamp and an owed state loss`() {
        val set = play(init(sid(3), 1, 1)).set.copy(owedDeclaration = LossCause.LOCK, lossDeclaredAt = 5 * MIN, stateLost = true)
        assertTrue(set.owesStateLoss)
        val dropped = SessionSet.dropLockDebt(set)
        assertNull("the lock's debt is gone", dropped.owedDeclaration)
        assertEquals("its floor stamp stays", 5 * MIN, dropped.lossDeclaredAt)
        assertTrue("the owed state loss stays", dropped.owesStateLoss)
        val other = set.copy(owedDeclaration = LossCause.UNDECRYPTABLE)
        assertEquals("another debt stays", other, SessionSet.dropLockDebt(other))
    }

    @Test
    fun `oweUnreadable owes the heuristic's declaration and stamps the floor, nothing else`() {
        val now = 7 * H
        val r = SessionSet.oweUnreadable(PeerSessions.EMPTY, now, Fx.CTX)
        assertEquals(LossCause.UNDECRYPTABLE, r.set.owedDeclaration)
        assertEquals(now, r.set.lossDeclaredAt)
        assertEquals(listOf<SessionEffect>(SessionEffect.DeclareLoss(LossCause.UNDECRYPTABLE)), r.effects)
        assertEquals("no session added", PeerSessions.EMPTY.sessions, r.set.sessions)
    }

    @Test
    fun `oweUnreadable owes nothing while a state loss stands unminted`() {
        val lost = SessionSet.step(PeerSessions.EMPTY, SessionEvent.Wiped(0), Fx.CTX).set
        val r = SessionSet.oweUnreadable(lost, 7 * H, Fx.CTX)
        assertEquals(null, r.set.owedDeclaration)
        assertTrue(r.effects.none { it is SessionEffect.DeclareLoss })
    }

    @Test
    fun `oweUnreadable owes nothing more while a declaration is owed, and keeps its first cause and stamp`() {
        val owed = PeerSessions.EMPTY.copy(owedDeclaration = LossCause.LOCK, lossDeclaredAt = H)
        val r = SessionSet.oweUnreadable(owed, 8 * H, Fx.CTX)
        assertEquals(LossCause.LOCK, r.set.owedDeclaration)
        assertEquals(H, r.set.lossDeclaredAt)
        assertTrue(r.effects.none { it is SessionEffect.DeclareLoss })
    }

    @Test
    fun `oweUnreadable owes nothing while the 6 h floor holds`() {
        val declared = PeerSessions.EMPTY.copy(lossDeclaredAt = 5 * H)
        val r = SessionSet.oweUnreadable(declared, 7 * H, Fx.CTX)
        assertEquals(null, r.set.owedDeclaration)
        assertEquals(5 * H, r.set.lossDeclaredAt)
        assertTrue(r.effects.none { it is SessionEffect.DeclareLoss })
    }

    @Test
    fun `a flagged init newer than every held init is a loss - live ones retire, our pending stays`() {
        val r = play(*held, init(sid(8), at = 101, now = 20, flagged = true))
        assertEquals(LIVE, r.set.stateOf(sid(8)))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(5)))
        assertEquals(PENDING, r.set.stateOf(sid(2)))
        assertTrue(LossHeard(sid(8)) in r.last)
        assertTrue(Reseal in r.last)
    }

    @Test
    fun `a flagged init older than one held is overtaken, added receive-only, and re-seals`() {
        val r = play(*held, init(sid(8), at = 99, now = 20, flagged = true))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(8)))
        assertEquals(LIVE, r.set.stateOf(sid(5)))
        assertFalse(r.last.any { it is LossHeard })
        // Revision 62: every new flagged init draws the re-seal.
        assertEquals(1, r.last.count { it == Reseal })
    }

    @Test
    fun `a flagged init with an equal at is not newer`() {
        val r = play(*held, init(sid(8), at = 100, now = 20, flagged = true))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(8)))
    }

    /**
     * Revision 62: a peer's declaration at the same `at` as its opener that crossed ours reads as overtaken. It is added
     * receive-only and still re-seals once, so what the declaration answers goes again; a second copy of that init is
     * held and adds and re-seals nothing.
     */
    @Test
    fun `an overtaken flagged init at an equal at re-seals once, and its copy nothing more`() {
        val r = play(*held, init(sid(8), at = 100, now = 20, flagged = true))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(8)))
        assertFalse(r.last.any { it is LossHeard })
        assertEquals(listOf(Reseal), r.last.filter { it == Reseal })
        val again = SessionSet.step(r.set, init(sid(8), at = 100, now = 2 * MIN, flagged = true), Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.HELD)), again.effects)
        assertFalse(again.set.resealDeferred)
    }

    /** Revision 62 under the burst bound: two distinct overtaken flagged inits inside a minute get one re-seal at once. */
    @Test
    fun `two overtaken flagged inits inside a minute draw one re-seal and defer the next to the minute's end`() {
        val r = play(*held, init(sid(8), at = 99, now = 0, flagged = true), init(sid(9), at = 98, now = 30_000, flagged = true))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(8)))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(9)))
        assertEquals(1, r.effects.count { it == Reseal })
        assertTrue(r.set.resealDeferred)
        assertEquals(listOf<SessionEffect>(Reseal), SessionSet.step(r.set, Tick(MIN), Fx.CTX).effects)
    }

    @Test
    fun `the newest held init is the largest at, not the latest arrival`() {
        // 5 (at 200) arrived first, 6 (at 100, unflagged) after: a flagged at 150 is still overtaken.
        val r = play(init(sid(5), at = 200, now = 10), init(sid(6), at = 100, now = 20), init(sid(8), 150, 30, flagged = true))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(8)))
    }

    @Test
    fun `an overtaken add never moves the late window, which runs from the newest init's arrival`() {
        val r =
            play(
                init(sid(5), at = 100, now = 0),
                init(sid(6), at = 50, now = 47 * H, flagged = true),
                init(sid(8), at = 60, now = 48 * H, flagged = true),
            )
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(6)))
        assertEquals(LIVE, r.set.stateOf(sid(8)))
        assertTrue(LossHeard(sid(8)) in r.last)
    }

    @Test
    fun `inside the late window an old flagged init is overtaken, from its end any is a loss`() {
        val base = play(init(sid(5), at = 100, now = 0)).set
        val inside = SessionSet.step(base, init(sid(8), at = 1, now = 48 * H - 1, flagged = true), Fx.CTX)
        assertEquals(RECEIVE_ONLY, inside.set.stateOf(sid(8)))
        val late = SessionSet.step(base, init(sid(8), at = 1, now = 48 * H, flagged = true), Fx.CTX)
        assertEquals(LIVE, late.set.stateOf(sid(8)))
    }

    @Test
    fun `with no peer-started session held a flagged init is a loss vacuously`() {
        val r = play(start(sid(2), at = 1), init(sid(8), at = -5, now = 10, flagged = true))
        assertEquals(LIVE, r.set.stateOf(sid(8)))
        assertTrue(LossHeard(sid(8)) in r.last)
    }

    @Test
    fun `the burst bound runs one re-seal a minute and defers the next to the minute's end`() {
        val r = play(*held, init(sid(8), 101, now = 0, flagged = true), init(sid(9), 102, now = 30_000, flagged = true))
        assertEquals(1, r.effects.count { it == Reseal })
        assertEquals(LIVE, r.set.stateOf(sid(9)))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(8)))
        assertTrue(r.set.resealDeferred)
        val early = SessionSet.step(r.set, Tick(MIN - 1), Fx.CTX)
        assertFalse(Reseal in early.effects)
        val due = SessionSet.step(r.set, Tick(MIN), Fx.CTX)
        assertEquals(listOf<SessionEffect>(Reseal), due.effects)
        assertFalse(due.set.resealDeferred)
    }

    @Test
    fun `a deferred re-seal survives a restart`() {
        val r = play(*held, init(sid(8), 101, now = 0, flagged = true), init(sid(9), 102, now = 1_000, flagged = true))
        val restarted = SessionSet.step(r.set, Restarted(2_000), Fx.CTX)
        assertTrue(restarted.set.resealDeferred)
        assertEquals(listOf<SessionEffect>(Reseal), SessionSet.step(restarted.set, Tick(MIN), Fx.CTX).effects)
    }

    /** Two losses at [base] and a second later: the first re-seals and stamps the minute at [base], the second defers. */
    private fun deferredAt(base: Long): Fx.Run {
        val r = play(*held, init(sid(8), 101, now = base, flagged = true), init(sid(9), 102, now = base + 1_000, flagged = true))
        assertEquals(base, r.set.resealAt)
        assertTrue(r.set.resealDeferred)
        return r
    }

    /**
     * Revisions 63 and 67: a burst stamp ahead of this phone's clock by more than the skew allowance means the minute has
     * ended. After such a step back the deferred re-seal runs at the next pass instead of waiting for the clock to pass the
     * stamp, and the minute is stamped again at the new time, so the bound still holds from there.
     */
    @Test
    fun `a burst stamp ahead of the clock by more than the skew ends the minute - the next tick re-seals and stamps again`() {
        val r = deferredAt(10 * H)
        val back = SessionSet.step(r.set, Tick(2 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(Reseal), back.effects)
        assertFalse(back.set.resealDeferred)
        assertEquals("re-stamped at the new time", 2 * H, back.set.resealAt)
        // The new minute bounds the next loss as any minute does.
        val next = SessionSet.step(back.set, init(sid(10), 103, now = 2 * H + 1_000, flagged = true), Fx.CTX)
        assertFalse(Reseal in next.effects)
        assertTrue(next.set.resealDeferred)
        assertEquals(listOf<SessionEffect>(Reseal), SessionSet.step(next.set, Tick(2 * H + MIN), Fx.CTX).effects)
    }

    /**
     * Revision 67: a burst stamp ahead of the clock by the skew allowance or less is a small step back, and the minute still
     * holds: the deferred re-seal waits, at the allowance exactly and a second short of it, and runs a moment past it.
     */
    @Test
    fun `a burst stamp ahead of the clock by the skew or less still defers the re-seal`() {
        val r = deferredAt(10 * H)
        assertTrue(SessionSet.step(r.set, Tick(10 * H - LossRules.AHEAD_SKEW_MS), Fx.CTX).effects.isEmpty())
        assertTrue(SessionSet.step(r.set, Tick(10 * H - 1_000), Fx.CTX).effects.isEmpty())
        assertEquals(listOf<SessionEffect>(Reseal), SessionSet.step(r.set, Tick(10 * H - LossRules.AHEAD_SKEW_MS - 1), Fx.CTX).effects)
    }

    /** The core's skew allowance is the wire's (revision 67): the two constants agree. */
    @Test
    fun `the core's skew allowance is the protocol's future skew`() {
        assertEquals(Protocol.MAX_FUTURE_SKEW_MS, LossRules.AHEAD_SKEW_MS)
    }

    /**
     * Revisions 63 and 67, the deferral's side: a loss heard while the stamp is ahead by more than the skew re-seals at once
     * and stamps the minute; one ahead by the skew or less defers.
     */
    @Test
    fun `a loss heard while the burst stamp is ahead of the clock by more than the skew re-seals at once`() {
        val near =
            play(*held, init(sid(8), 101, now = 0, flagged = true), from = PeerSessions.EMPTY.copy(resealAt = LossRules.AHEAD_SKEW_MS))
        assertEquals("ahead by the skew: the minute holds", 0, near.effects.count { it == Reseal })
        assertTrue(near.set.resealDeferred)
        val r = play(*held, init(sid(8), 101, now = 0, flagged = true), from = PeerSessions.EMPTY.copy(resealAt = 10 * H))
        assertEquals(1, r.effects.count { it == Reseal })
        assertEquals(0L, r.set.resealAt)
        assertFalse(r.set.resealDeferred)
    }

    /** Revision 63 changes nothing for a stamp behind the clock: inside the minute a re-seal defers, an equal stamp too. */
    @Test
    fun `a burst stamp behind the clock still defers inside the minute, an equal one too`() {
        val r = deferredAt(10 * H)
        assertTrue(SessionSet.step(r.set, Tick(10 * H), Fx.CTX).effects.isEmpty())
        assertTrue(SessionSet.step(r.set, Tick(10 * H + MIN - 1), Fx.CTX).effects.isEmpty())
        assertEquals(listOf<SessionEffect>(Reseal), SessionSet.step(r.set, Tick(10 * H + MIN), Fx.CTX).effects)
        val loss = init(sid(10), 103, now = 10 * H, flagged = true)
        val equal = SessionSet.step(r.set.copy(resealDueAt = null), loss, Fx.CTX)
        assertFalse(Reseal in equal.effects)
        assertTrue(equal.set.resealDeferred)
    }

    /**
     * Revision 43 with revisions 63 and 67: a restart keeps the deferral (it persists with the set; only a wipe drops it), a
     * restart whose clock came back behind the stamp by more than the skew is itself the pass that runs it, and one stepped
     * back a second doesn't.
     */
    @Test
    fun `a restart keeps a deferred re-seal, one stepped back past the skew runs it, one stepped back a second doesn't`() {
        val r = deferredAt(10 * H)
        val inside = SessionSet.step(r.set, Restarted(10 * H + 2_000), Fx.CTX)
        assertTrue(inside.effects.isEmpty())
        assertTrue(inside.set.resealDeferred)
        assertEquals(listOf<SessionEffect>(Reseal), SessionSet.step(inside.set, Tick(10 * H + MIN), Fx.CTX).effects)
        val back = SessionSet.step(r.set, Restarted(2 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(Reseal), back.effects)
        assertEquals(2 * H, back.set.resealAt)
        val second = SessionSet.step(r.set, Restarted(10 * H - 1_000), Fx.CTX)
        assertTrue("stepped back a second: the minute holds", second.effects.isEmpty())
        assertTrue(second.set.resealDeferred)
        assertFalse(SessionSet.step(r.set, SessionEvent.Wiped(10 * H + 2_000), Fx.CTX).set.resealDeferred)
    }

    /**
     * Revisions 65 §8 and 67: a floor stamp ahead of the clock by more than the skew means the 6 h floor has ended, as for
     * the minutes; the next event that declares goes through. One ahead by the skew or less still holds, and
     * [SessionSet.floorHeldAhead] counts that hold. A stamp behind the clock still holds, uncounted.
     */
    @Test
    fun `a floor stamp ahead of the clock by more than the skew ends the 6 h floor, by the skew or less holds it`() {
        val two = play(undecryptable(1, 2 * H), undecryptable(2, 2 * H + 1))
        val third = undecryptable(3, 2 * H + 2)
        val ahead = two.set.copy(lossDeclaredAt = 10 * H)
        val through = SessionSet.step(ahead, third, Fx.CTX)
        assertTrue("the heuristic declares", through.effects.any { it is DeclareLoss })
        assertEquals("and stamps the floor at the event", 2 * H + 2, through.set.lossDeclaredAt)
        assertFalse(SessionSet.floorHeldAhead(ahead, third, Fx.CTX))
        // Ahead by the skew exactly: the floor holds, and the hold is counted.
        val near = two.set.copy(lossDeclaredAt = 2 * H + 2 + LossRules.AHEAD_SKEW_MS)
        assertFalse(SessionSet.step(near, third, Fx.CTX).effects.any { it is DeclareLoss })
        assertTrue(SessionSet.floorHeldAhead(near, third, Fx.CTX))
        // A stamp behind the clock, inside the 6 h: the floor holds.
        val behind = two.set.copy(lossDeclaredAt = 2 * H - 1)
        assertFalse(SessionSet.step(behind, third, Fx.CTX).effects.any { it is DeclareLoss })
        assertFalse(SessionSet.floorHeldAhead(behind, third, Fx.CTX))
        // Past the floor from a stamp behind, it declares.
        val open = two.set.copy(lossDeclaredAt = -4 * H)
        assertTrue(SessionSet.step(open, third, Fx.CTX).effects.any { it is DeclareLoss })
    }

    @Test
    fun `a flagged start declares - every other session goes receive-only and the declared one is sent under`() {
        val r = play(*held, start(sid(9), at = 50, flagged = true))
        assertEquals(sid(9), r.set.declared)
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(2)))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(5)))
        assertEquals(50L, r.set.lossDeclaredAt)
        assertEquals(SendChoice.Seal(sid(9)), SessionSet.sendSession(r.set, Fx.CTX))
        assertEquals(listOf(sid(9)), SessionSet.trialOrder(r.set, Fx.CTX).take(1))
    }

    @Test
    fun `a start while the declaration stands is flagged, replaces it, and the old one goes receive-only`() {
        val r = play(*held, start(sid(9), at = 50, flagged = true), start(sid(3), at = 60, flagged = false))
        assertEquals(sid(3), r.set.declared)
        assertTrue(r.set.session(sid(3))!!.flagged)
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(9)))
        assertEquals(SendChoice.Seal(sid(3)), SessionSet.sendSession(r.set, Fx.CTX))
    }

    @Test
    fun `a declared session the peer's prekeys left behind still takes the seal`() {
        // Revision 175: while our declaration stands, its session is the only candidate whatever the peer's prekeys are now.
        val r = play(*held, start(sid(9), at = 50, flagged = true))
        assertEquals(SendChoice.Seal(sid(9)), SessionSet.sendSession(r.set, Fx.CTX.copy(peerKem = 2)))
        assertEquals(SendChoice.Seal(sid(9)), SessionSet.sendSession(r.set, Fx.CTX.copy(peerKem = 2, readyPq = false)))
    }

    @Test
    fun `a fresh open under the declared session confirms it and ends the standing`() {
        val r = play(*held, start(sid(9), at = 50, flagged = true), opened(sid(9), 60, fresh = true))
        assertNull(r.set.declared)
        assertEquals(LIVE, r.set.stateOf(sid(9)))
    }

    @Test
    fun `a heard loss is added live while our declaration stands, and ends it`() {
        val r = play(*held, start(sid(9), at = 50, flagged = true), init(sid(8), at = 101, now = 60, flagged = true))
        assertEquals(LIVE, r.set.stateOf(sid(8)))
        assertNull(r.set.declared)
        assertEquals(PENDING, r.set.stateOf(sid(9)))
        assertEquals(SendChoice.Seal(sid(8)), SessionSet.sendSession(r.set, Fx.CTX))
    }

    @Test
    fun `crossing declarations converge on the smaller id`() {
        val a = play(start(sid(2), 1, flagged = true), init(sid(7), 1, 2, flagged = true), opened(sid(2), 3, fresh = true))
        val b = play(start(sid(7), 1, flagged = true), init(sid(2), 1, 2, flagged = true), opened(sid(7), 3, fresh = true))
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(a.set, Fx.CTX))
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(b.set, Fx.CTX))
    }

    @Test
    fun `option a - an unflagged add while the declaration stands is receive-only`() {
        val r = play(start(sid(9), at = 50, flagged = true), init(sid(4), at = 1, now = 60))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(4)))
    }

    @Test
    fun `option b - an init older than the peer's answer to our declaration is receive-only and no loss`() {
        val answered = play(start(sid(9), at = 50, flagged = true), opened(sid(9), now = 60, fresh = true, sentAt = 1_000))
        assertEquals(1_000L, answered.set.declaredSentAt)
        // Two minutes on: past the burst bound the confirmation's own re-seal (G2) started.
        val stale = SessionSet.step(answered.set, init(sid(8), at = 999, now = 2 * MIN, flagged = true), Fx.CTX)
        assertEquals(RECEIVE_ONLY, stale.set.stateOf(sid(8)))
        assertEquals(LIVE, stale.set.stateOf(sid(9)))
        assertFalse(stale.effects.any { it is LossHeard })
        assertTrue("a flagged stale init still re-seals", Reseal in stale.effects)
        val newer = SessionSet.step(answered.set, init(sid(8), at = 1_001, now = 70, flagged = true), Fx.CTX)
        assertEquals(LIVE, newer.set.stateOf(sid(8)))
        assertTrue(LossHeard(sid(8)) in newer.effects)
    }

    @Test
    fun `option b - an unflagged stale init is receive-only and re-seals nothing`() {
        val answered = play(start(sid(9), 50, flagged = true), opened(sid(9), 60, fresh = true, sentAt = 1_000))
        val stale = SessionSet.step(answered.set, init(sid(8), at = 10, now = 70), Fx.CTX)
        assertEquals(RECEIVE_ONLY, stale.set.stateOf(sid(8)))
        assertFalse(Reseal in stale.effects)
    }

    // --- revision 84 §6: (e′), an unflagged init older than a held heard loss ---

    /**
     * The hearer's side of S2: the peer's declaration [heardId] was heard as a loss and its frames opened here; then the peer's
     * upgrade init from before that declaration arrives, with a smaller id than [heardId].
     */
    private val heardId = sid(7)
    private val heardD =
        arrayOf<SessionEvent>(
            init(sid(5), at = 100, now = 10),
            start(sid(9), at = 120),
            init(heardId, at = 200, now = 20, flagged = true),
            opened(heardId, now = 30, sentAt = 210),
        )

    @Test
    fun `e prime - an unflagged init older than a held heard loss is receive-only, no loss and no re-seal`() {
        val heard = play(*heardD)
        assertTrue(heard.set.session(heardId)!!.heardLoss)
        assertEquals(SendChoice.Seal(heardId), SessionSet.sendSession(heard.set, Fx.CTX))
        val u = SessionSet.step(heard.set, init(sid(1), at = 150, now = 2 * MIN), Fx.CTX)
        assertEquals(RECEIVE_ONLY, u.set.stateOf(sid(1)))
        assertEquals(LIVE, u.set.stateOf(heardId))
        assertFalse(u.effects.any { it is LossHeard })
        assertFalse(u.effects.any { it is DeclareLoss })
        assertFalse(Reseal in u.effects)
        assertFalse(u.set.resealDeferred)
        assertEquals("the smaller id doesn't take the send session", SendChoice.Seal(heardId), SessionSet.sendSession(u.set, Fx.CTX))
    }

    @Test
    fun `e prime - an unflagged init newer than the heard loss is still live`() {
        val heard = play(*heardD)
        val newer = SessionSet.step(heard.set, init(sid(1), at = 201, now = 2 * MIN), Fx.CTX)
        assertEquals(LIVE, newer.set.stateOf(sid(1)))
        assertFalse(newer.effects.any { it is LossHeard })
        // An equal `at` isn't older.
        val equal = SessionSet.step(heard.set, init(sid(1), at = 200, now = 2 * MIN), Fx.CTX)
        assertEquals(LIVE, equal.set.stateOf(sid(1)))
    }

    @Test
    fun `e prime - reads only a heard loss that is still held`() {
        val heard = play(*heardD).set
        val gone = heard.copy(sessions = heard.sessions.filter { it.id != heardId })
        val u = SessionSet.step(gone, init(sid(1), at = 150, now = 2 * MIN), Fx.CTX)
        assertEquals(LIVE, u.set.stateOf(sid(1)))
        // A peer session added without a heard loss doesn't count, however new its `at`.
        val plain = play(init(sid(5), at = 300, now = 10), init(sid(1), at = 150, now = 20))
        assertEquals(LIVE, plain.set.stateOf(sid(1)))
    }

    @Test
    fun `e prime - a flagged init keeps overtaken and the late window`() {
        val heard = play(*heardD)
        val overtaken = SessionSet.step(heard.set, init(sid(1), at = 150, now = 2 * MIN, flagged = true), Fx.CTX)
        assertEquals(RECEIVE_ONLY, overtaken.set.stateOf(sid(1)))
        assertFalse(overtaken.effects.any { it is LossHeard })
        assertEquals("an overtaken flagged init still re-seals", 1, overtaken.effects.count { it == Reseal })
        val late = SessionSet.step(heard.set, init(sid(1), at = 150, now = 20 + 48 * H, flagged = true), Fx.CTX)
        assertEquals(LIVE, late.set.stateOf(sid(1)))
        assertTrue(LossHeard(sid(1)) in late.effects)
        val newer = SessionSet.step(heard.set, init(sid(1), at = 201, now = 2 * MIN, flagged = true), Fx.CTX)
        assertEquals(LIVE, newer.set.stateOf(sid(1)))
        assertTrue(LossHeard(sid(1)) in newer.effects)
    }

    @Test
    fun `option d - restored answered aliases act as dropped ids`() {
        val restored = SessionEvent.RestoredAnswered(listOf(Fx.alias(sid(8))), now = 0)
        val on = play(SessionEvent.Wiped(0), restored, init(sid(8), at = 5, now = 10, flagged = true))
        assertNull(on.set.session(sid(8)))
        assertEquals("the refusal names the root id", listOf(SessionEffect.Refused(sid(8), RefusalReason.DROPPED)), on.last)
    }

    @Test
    fun `a session a loss retired leaves only by the age clock or the cap, not 48 h after the loss`() {
        // Gate 1 left option (r) off (revision 21): §7's "nothing else drops a session" holds for a retired one too.
        val r = play(*held, init(sid(8), at = 101, now = 20, flagged = true))
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(5)))
        val later = SessionSet.step(r.set, Tick(20 + 48 * H), Fx.CTX)
        assertNotNull(later.set.session(sid(5)))
        assertFalse(later.effects.any { it is SessionEffect.Dropped })
    }

    @Test
    fun `three distinct undecryptable ids declare a loss, the same id thrice does not`() {
        val same = play(undecryptable(1, 10), undecryptable(1, 11), undecryptable(1, 12))
        assertFalse(same.effects.any { it is DeclareLoss })
        val distinct = play(undecryptable(1, 10), undecryptable(2, 11), undecryptable(3, 12))
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.UNDECRYPTABLE)), distinct.effects)
        assertEquals(12L, distinct.set.lossDeclaredAt)
    }

    @Test
    fun `a duplicate never counts, nor a frame naming an id the age dropped, but one the cap dropped does`() {
        val dup = play(*(1L..3L).map { undecryptable(it, it, outcomes = listOf(NO_SESSION, CONSUMED)) }.toTypedArray())
        assertTrue(dup.set.undecryptable.isEmpty())
        val aged = PeerSessions(dropped = listOf(DroppedId(sid(4), 0, DropReason.AGE)))
        val agedRun = play(*(1L..3L).map { undecryptable(it, it, names = sid(4)) }.toTypedArray(), from = aged)
        assertFalse(agedRun.effects.any { it is DeclareLoss })
        val capped = PeerSessions(dropped = listOf(DroppedId(sid(4), 0, DropReason.CAP)))
        val capRun = play(*(1L..3L).map { undecryptable(it, it, names = sid(4)) }.toTypedArray(), from = capped)
        assertTrue(capRun.effects.any { it is DeclareLoss })
    }

    @Test
    fun `the heuristic declares at most once per 6 h, and a state loss stamps that floor without being held by it`() {
        // The caller mints the first declaration at once (revision 32: an unminted one would bar the next outright).
        val first = play(undecryptable(1, 0), undecryptable(2, 1), undecryptable(3, 2), start(sid(8), at = 2, flagged = true))
        val inside = play(undecryptable(4, H), undecryptable(5, H), undecryptable(6, H), from = first.set)
        assertFalse(inside.effects.any { it is DeclareLoss })
        val after = SessionSet.step(inside.set, undecryptable(7, 2 + 6 * H), Fx.CTX)
        assertTrue(after.effects.any { it is DeclareLoss })
        val restored = play(start(sid(9), at = 3 * H, flagged = true), from = after.set)
        assertEquals(3 * H, restored.set.lossDeclaredAt)
    }

    @Test
    fun `a lock refusal declares at once, once per frame id, under the 6 h floor`() {
        val first = play(DowngradeRefused(7, 0))
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.LOCK)), first.effects)
        // Fresh declaration but no start yet: the dedup and the floor both hold the next refusals back.
        val again = play(DowngradeRefused(7, 7 * H), DowngradeRefused(8, H), from = first.set.copy(lossDeclaredAt = 0))
        assertFalse(again.effects.any { it is DeclareLoss })
        val floored = play(DowngradeRefused(9, H), from = first.set)
        assertFalse(floored.effects.any { it is DeclareLoss })
        // Revision 28: the first declaration is owed until our flagged start, and covers frame 9, which is recorded.
        assertEquals(LossCause.LOCK, first.set.owedDeclaration)
        assertEquals(listOf(7L, 9L), floored.set.lockRefusals.map { it.frameId })
        assertFalse(SessionSet.step(floored.set, DowngradeRefused(9, 6 * H), Fx.CTX).effects.any { it is DeclareLoss })
    }

    @Test
    fun `a lock refusal the floor alone holds isn't recorded, and declares once the floor reopens`() {
        // Our last declaration was minted and has since ended: the floor is closed, and nothing stands or is owed.
        val closed = PeerSessions(lossDeclaredAt = 0)
        val held = SessionSet.step(closed, DowngradeRefused(9, H), Fx.CTX)
        assertTrue(held.effects.isEmpty())
        assertTrue("revision 26: no declaration covers it", held.set.lockRefusals.isEmpty())
        val reopened = SessionSet.step(held.set, DowngradeRefused(9, 6 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.LOCK)), reopened.effects)
    }

    @Test
    fun `an owed heuristic declaration bars every other declaration and keeps its first cause and stamps`() {
        val owed = play(undecryptable(1, 0), undecryptable(2, 0), undecryptable(3, 0)).set
        assertEquals(LossCause.UNDECRYPTABLE, owed.owedDeclaration)
        assertEquals(0L, owed.lossDeclaredAt)
        // Revision 32: a lock refusal past the floor is covered by the debt: recorded, minting nothing.
        val refused = SessionSet.step(owed, init(sid(8), at = 2, now = 7 * H, kind = Kind.CLASSICAL, locked = true), Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.LOCK)), refused.effects)
        assertEquals(listOf(sid(8)), refused.set.lockRefusedIds.map { it.id })
        assertEquals(LossCause.UNDECRYPTABLE, refused.set.owedDeclaration)
        assertEquals(0L, refused.set.lossDeclaredAt)
        // Three more undecryptable ids past 6 h while still owed: nothing counted, nothing emitted, nothing restamped.
        val more = play(undecryptable(4, 7 * H), undecryptable(5, 7 * H), undecryptable(6, 7 * H), from = refused.set)
        assertTrue(more.effects.isEmpty())
        assertEquals(0L, more.set.lossDeclaredAt)
        assertEquals(LossCause.UNDECRYPTABLE, more.set.owedDeclaration)
        assertTrue(more.set.undecryptable.isEmpty())
    }

    @Test
    fun `an owed retry isn't emitted again after another interval`() {
        val standing = play(start(sid(9), at = 0, flagged = true)).set
        val due = SessionSet.step(standing, Tick(48 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)), due.effects)
        assertEquals(LossCause.RETRY, due.set.owedDeclaration)
        // The caller stays unready: 48 h on, revision 32 holds the retry back while the first is owed.
        val later = SessionSet.step(due.set, Tick(96 * H), Fx.CTX)
        assertFalse(later.effects.any { it is DeclareLoss })
        assertEquals(48 * H, later.set.lossDeclaredAt)
        assertEquals(48 * H, later.set.retryAt)
    }

    @Test
    fun `an owed declaration covers a refusal until our flagged start mints it, and a heard loss leaves it owed`() {
        // The heuristic declares at 0; the caller isn't ready, so the declaration is owed (revision 28).
        val owed = play(undecryptable(1, 0), undecryptable(2, 0), undecryptable(3, 0)).set
        assertEquals(LossCause.UNDECRYPTABLE, owed.owedDeclaration)
        assertFalse(owed.standing)
        // A refused init between the DeclareLoss and the Started is recorded, so its copy after the floor declares nothing.
        val refused = init(sid(8), at = 2, now = H, kind = Kind.CLASSICAL, locked = true)
        val covered = SessionSet.step(owed, refused, Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.LOCK)), covered.effects)
        assertEquals(listOf(sid(8)), covered.set.lockRefusedIds.map { it.id })
        val copy = SessionSet.step(covered.set, refused.copy(now = 7 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.LOCK)), copy.effects)
        // It survives a restart (persisted with the standing, §10); our flagged start mints it.
        assertEquals(LossCause.UNDECRYPTABLE, SessionSet.step(owed, Restarted(H), Fx.CTX).set.owedDeclaration)
        assertNull(SessionSet.step(owed, start(sid(9), at = H, flagged = true), Fx.CTX).set.owedDeclaration)
        // A heard loss leaves it owed (revision 181); the refusals it covered stay recorded.
        val heard = SessionSet.step(covered.set, init(sid(7), at = 5, now = 2 * H, flagged = true), Fx.CTX).set
        assertEquals(LossCause.UNDECRYPTABLE, heard.owedDeclaration)
        assertEquals(listOf(sid(8)), heard.lockRefusedIds.map { it.id })
    }

    // --- revision 181 (as amended by 182): a heard loss leaves every owed declaration owed ---

    /** The peer's flagged init [id] at [at], heard at [now] as a loss; the step's effects must name it. */
    private fun heardLoss(
        from: PeerSessions,
        id: SessionId,
        at: Long,
        now: Long,
    ): PeerSessions {
        val step = SessionSet.step(from, init(id, at = at, now = now, flagged = true), Fx.CTX)
        assertTrue("a heard loss: ${step.effects}", LossHeard(id) in step.effects)
        return step.set
    }

    /**
     * The debt is minted once ready: a ready phone's next send starts the owed init (revision 30), an unready one starts
     * nothing; that start, our flagged [id] at [at], is the declaration, which stands, and nothing is owed.
     */
    private fun assertStartedOnceReady(
        owed: PeerSessions,
        id: SessionId,
        at: Long,
    ) {
        assertEquals("ready: the next send starts the owed init", SendChoice.Start, SessionSet.sendSession(owed, Fx.CTX))
        val unready = SessionSet.sendSession(owed, Fx.CTX.copy(readyPq = false))
        assertTrue("not ready: no start ($unready)", unready != SendChoice.Start)
        val minted = SessionSet.step(owed, start(id, at = at, flagged = true), Fx.CTX).set
        assertEquals(id, minted.declared)
        assertNull(minted.owedDeclaration)
        assertEquals(at, minted.lossDeclaredAt)
    }

    @Test
    fun `revision 181 - an owed heuristic debt outlives a heard loss with its cause and stamps, and a ready phone starts it`() {
        val owed = play(undecryptable(1, H), undecryptable(2, H), undecryptable(3, H)).set
        assertEquals(LossCause.UNDECRYPTABLE, owed.owedDeclaration)
        val heard = heardLoss(owed, sid(7), at = 5, now = 2 * H)
        assertEquals(LossCause.UNDECRYPTABLE, heard.owedDeclaration)
        assertEquals("the 6 h floor's stamp stays", H, heard.lossDeclaredAt)
        assertEquals("the rest of the heard loss applies: the count restarts", emptyList<Long>(), heard.undecryptable)
        assertEquals(LIVE, heard.stateOf(sid(7)))
        // Still owed after a restart, and through the floor: nothing declares again meanwhile (revision 32).
        val later = play(Restarted(3 * H), undecryptable(4, 8 * H), undecryptable(5, 8 * H), undecryptable(6, 8 * H), from = heard)
        assertFalse(later.effects.any { it is DeclareLoss })
        assertEquals(LossCause.UNDECRYPTABLE, later.set.owedDeclaration)
        assertStartedOnceReady(later.set, sid(9), at = 9 * H)
    }

    @Test
    fun `revision 181 - an owed retry outlives a heard loss with its stamps, and a ready phone starts it`() {
        val standing = play(start(sid(9), at = 0, flagged = true)).set
        val owed = SessionSet.step(standing, Tick(48 * H), Fx.CTX).set
        assertEquals(LossCause.RETRY, owed.owedDeclaration)
        val heard = heardLoss(owed, sid(7), at = 48 * H + 5, now = 49 * H)
        assertEquals(LossCause.RETRY, heard.owedDeclaration)
        assertEquals(48 * H, heard.lossDeclaredAt)
        assertEquals(48 * H, heard.retryAt)
        assertNull("the heard loss ends the standing", heard.declared)
        assertStartedOnceReady(heard, sid(10), at = 50 * H)
    }

    @Test
    fun `revision 182 - a lock declaration owed because this phone isn't ready outlives a heard loss, and a ready phone starts it`() {
        val owed = play(DowngradeRefused(7, H)).set
        assertEquals(LossCause.LOCK, owed.owedDeclaration)
        val heard = heardLoss(owed, sid(7), at = 5, now = 2 * H)
        assertEquals(LossCause.LOCK, heard.owedDeclaration)
        assertEquals(H, heard.lossDeclaredAt)
        assertEquals("its refusal stays recorded", listOf(7L), heard.lockRefusals.map { it.frameId })
        assertStartedOnceReady(heard, sid(9), at = 3 * H)
    }

    @Test
    fun `revision 181 - a debt made in a minted state-loss standing survives the heard loss ending it, and a ready phone starts it`() {
        val standing = play(SessionEvent.Wiped(0), start(sid(9), at = 0, flagged = true)).set
        assertTrue(standing.stateLost && standing.declared == sid(9))
        val heuristic = play(undecryptable(1, 7 * H), undecryptable(2, 7 * H), undecryptable(3, 7 * H), from = standing).set
        val retry = SessionSet.step(standing, Tick(48 * H), Fx.CTX).set
        for ((owed, cause) in listOf(heuristic to LossCause.UNDECRYPTABLE, retry to LossCause.RETRY)) {
            assertEquals(cause, owed.owedDeclaration)
            val heard = heardLoss(owed, sid(7), at = 1, now = 49 * H)
            assertFalse("$cause: the standing ends", heard.standing)
            assertFalse(heard.stateLost)
            assertEquals("$cause: the debt stays", cause, heard.owedDeclaration)
            assertStartedOnceReady(heard, sid(10), at = 50 * H)
        }
    }

    @Test
    fun `revision 181 - an owed state loss still survives a heard loss`() {
        val heard = heardLoss(play(SessionEvent.Wiped(0)).set, sid(8), at = 1, now = 10)
        assertTrue(heard.owesStateLoss)
        assertNull(heard.owedDeclaration)
    }

    @Test
    fun `revision 181 - 838's shape - a re-served stale declaration over an entry debt leaves it, and a ready phone starts it`() {
        // The restored phone holds no rows for the peer: FSR §7's count enters it and owes the heuristic (revision 77).
        val owed = SessionSet.oweUnreadable(PeerSessions.EMPTY, 2 * H, Fx.CTX).set
        // A pre-wipe declaration the peer has long since ended, re-served by custody, is a loss vacuously.
        val heard = heardLoss(owed, sid(7), at = 1, now = 2 * H + 10 * MIN)
        assertEquals(LossCause.UNDECRYPTABLE, heard.owedDeclaration)
        assertEquals("the floor stays with its debt", 2 * H, heard.lossDeclaredAt)
        // The accept makes this phone ready inside the floor: the debt is minted then, not after the floor.
        assertStartedOnceReady(heard, sid(9), at = 3 * H)
    }

    @Test
    fun `a lock refusal mints nothing while our declaration stands`() {
        val standing = play(start(sid(9), at = -7 * H, flagged = true)).set
        val r = SessionSet.step(standing, DowngradeRefused(7, 0), Fx.CTX)
        assertFalse(r.effects.any { it is DeclareLoss })
        assertEquals("the standing covers it (revision 26)", listOf(7L), r.set.lockRefusals.map { it.frameId })
    }

    @Test
    fun `a restart clears nothing - the lock's records and the heuristic's survive it`() {
        val first =
            play(
                start(sid(9), at = -7 * H, flagged = true),
                init(sid(5), 1, 0),
                DowngradeRefused(7, 0),
                init(sid(8), 2, now = 0, flagged = true, kind = Kind.CLASSICAL, locked = true),
                undecryptable(1, 0),
            )
        assertTrue(first.set.lockRefusals.isNotEmpty() && first.set.lockRefusedIds.isNotEmpty())
        assertTrue(first.set.lockResealedIds.isNotEmpty() && first.set.undecryptable.isNotEmpty())
        // Revision 31: the restart step only sweeps, so at the same instant it changes nothing.
        val restarted = SessionSet.step(first.set, Restarted(0), Fx.CTX)
        assertEquals(first.set, restarted.set)
        assertTrue(restarted.effects.isEmpty())
    }

    // --- revisions 159 and 160 §6: the heuristic's record across a confirmation of our declaration (pins) ---

    /** Our declaration minted at 0, three unreadable frames counted at 1 h while it stands, inside the 6 h floor. */
    private fun countedWhileStanding(): Fx.Run {
        val r =
            play(
                init(sid(5), at = -H, now = -H),
                start(sid(9), at = 0, flagged = true),
                undecryptable(1, H),
                undecryptable(2, H + 1),
                undecryptable(3, H + 2),
            )
        assertEquals(sid(9), r.set.declared)
        assertTrue("the floor holds them: nothing declares", r.effects.none { it is DeclareLoss })
        assertEquals(listOf(1L, 2L, 3L), r.set.undecryptable)
        return r
    }

    /**
     * Revision 160's pin: the heuristic runs while our declaration stands (§6), and with no confirmation the three frames
     * counted inside the floor and one past it declare.
     */
    @Test
    fun `with no confirmation three unreadable frames inside the floor and one past it declare`() {
        val next = SessionSet.step(countedWhileStanding().set, undecryptable(4, 7 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.UNDECRYPTABLE)), next.effects)
    }

    /**
     * Revision 160's pin: a confirmation of our declaration in between keeps the heuristic's record (revision 159's clear
     * was withdrawn: iOS's model lost more DMs with it, the extra declaration's re-seal being what delivered them), so the
     * frames counted during the standing and one past the floor declare too.
     */
    @Test
    fun `with a confirmation in between three unreadable frames inside the floor and one past it declare too`() {
        val confirmed = SessionSet.step(countedWhileStanding().set, opened(sid(9), now = 2 * H, fresh = true), Fx.CTX)
        assertTrue(confirmed.effects.any { it is SessionEffect.Confirmed })
        assertNull(confirmed.set.declared)
        val next = SessionSet.step(confirmed.set, undecryptable(4, 7 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.UNDECRYPTABLE)), next.effects)
    }

    /**
     * §6 (revision 175 as amended): the user's on-demand reset folds into the standing declaration for a minute after its
     * mint, by the declared session's `initAt` and this phone's clock, and mints from the minute on. A stamp ahead of the
     * clock by the skew or less is within the minute; further ahead, the minute has ended. A declaration owed takes the
     * reset whatever stands, and with nothing standing it mints.
     */
    @Test
    fun `an on-demand reset folds for a minute after the standing declaration's mint and mints from it`() {
        val at = 2 * H
        val standing = play(*held, start(sid(9), at = at, flagged = true)).set
        val fold = OnDemandReset.FOLD_INTO_STANDING
        assertEquals(fold, SessionSet.onDemandReset(standing, at))
        assertEquals(fold, SessionSet.onDemandReset(standing, at + MIN - 1))
        assertEquals(OnDemandReset.MINT, SessionSet.onDemandReset(standing, at + MIN))
        assertEquals("a clock stepped back 30 s", fold, SessionSet.onDemandReset(standing, at - 30_000))
        assertEquals("stepped back by the skew exactly", fold, SessionSet.onDemandReset(standing, at - LossRules.AHEAD_SKEW_MS))
        assertEquals(OnDemandReset.MINT, SessionSet.onDemandReset(standing, at - LossRules.AHEAD_SKEW_MS - 1))
        assertEquals("a clock stepped back 6 min", OnDemandReset.MINT, SessionSet.onDemandReset(standing, at - 6 * MIN))
        assertEquals(OnDemandReset.MINT, SessionSet.onDemandReset(play(*held).set, at))
        val owed = standing.copy(owedDeclaration = LossCause.RETRY)
        assertEquals(OnDemandReset.FOLD_INTO_DEBT, SessionSet.onDemandReset(owed, at + 49 * H))
        assertEquals("the debt before the minute", OnDemandReset.FOLD_INTO_DEBT, SessionSet.onDemandReset(owed, at))
        val wiped = SessionSet.step(play(*held).set, SessionEvent.Wiped(at), Fx.CTX).set
        assertTrue(wiped.owesStateLoss)
        assertEquals("a state loss owed", OnDemandReset.FOLD_INTO_DEBT, SessionSet.onDemandReset(wiped, at))
    }

    /**
     * §8 (revision 178): a standing declaration whose `initAt` is more than the skew ahead of this phone's clock is read as
     * minted now. The step writes the restart to `retryAt`, nothing falls due at it, and the retry falls due 48 h on, by
     * this phone's clock. Ahead by the skew exactly, nothing is restamped and the retry waits for `initAt`'s 48 h.
     */
    @Test
    fun `a declared init stamped more than the skew ahead restarts the 48 h wait from the clock`() {
        val at = 10 * H
        val standing = play(start(sid(9), at = at, flagged = true)).set
        assertNull(standing.retryAt)

        val stepped = at - LossRules.AHEAD_SKEW_MS - 1
        val restamped = SessionSet.step(standing, Tick(stepped), Fx.CTX)
        assertTrue("nothing falls due at the step", restamped.effects.isEmpty())
        assertEquals("the wait restarts from the clock", stepped, restamped.set.retryAt)
        assertEquals("the stamp is kept as minted", at, restamped.set.session(sid(9))?.initAt)
        assertFalse(SessionSet.step(restamped.set, Tick(stepped + 48 * H - 1), Fx.CTX).effects.any { it is DeclareLoss })
        val due = SessionSet.step(restamped.set, Tick(stepped + 48 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)), due.effects)

        val near = at - LossRules.AHEAD_SKEW_MS
        val kept = SessionSet.step(standing, Tick(near), Fx.CTX)
        assertTrue(kept.effects.isEmpty())
        assertNull("ahead by the skew exactly: no restart", kept.set.retryAt)
        assertFalse(SessionSet.step(kept.set, Tick(near + 48 * H), Fx.CTX).effects.any { it is DeclareLoss })
        assertEquals(
            listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)),
            SessionSet.step(kept.set, Tick(at + 48 * H), Fx.CTX).effects,
        )
    }

    /**
     * §8 (revision 178 as amended): after a step back longer than 48 h the restarted wait also waits for this phone's clock
     * to pass the declared session's `initAt`, strictly. The 6 h floor, stamped with the declaration, then holds it 6 h more;
     * with the floor out of the way the edge is `initAt` itself.
     */
    @Test
    fun `a restarted wait also waits for the clock to pass the declared stamp`() {
        val at = 100 * H
        val restarted = SessionSet.step(play(start(sid(9), at = at, flagged = true)).set, Tick(28 * H), Fx.CTX).set
        assertEquals(28 * H, restarted.retryAt)
        assertFalse("48 h after the step", SessionSet.step(restarted, Tick(76 * H), Fx.CTX).effects.any { it is DeclareLoss })
        assertFalse(SessionSet.step(restarted, Tick(at + 1), Fx.CTX).effects.any { it is DeclareLoss })
        assertFalse("the floor holds", SessionSet.step(restarted, Tick(at + 6 * H - 1), Fx.CTX).effects.any { it is DeclareLoss })
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)), SessionSet.step(restarted, Tick(at + 6 * H), Fx.CTX).effects)

        val floorOpen = restarted.copy(lossDeclaredAt = 0)
        assertFalse("at the stamp", SessionSet.step(floorOpen, Tick(at), Fx.CTX).effects.any { it is DeclareLoss })
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)), SessionSet.step(floorOpen, Tick(at + 1), Fx.CTX).effects)
    }

    /** §8 (revision 178): a restart stamp more than the skew ahead is restamped again; one ahead by the skew exactly is kept. */
    @Test
    fun `a retry stamp more than the skew ahead is restamped, one ahead by the skew exactly is kept`() {
        val restarted = play(start(sid(9), at = 10 * H, flagged = true)).set.copy(retryAt = 9 * H)
        val now = 9 * H - LossRules.AHEAD_SKEW_MS - 1
        val again = SessionSet.step(restarted, Tick(now), Fx.CTX)
        assertTrue(again.effects.isEmpty())
        assertEquals(now, again.set.retryAt)
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)), SessionSet.step(again.set, Tick(now + 48 * H), Fx.CTX).effects)

        val near = 9 * H - LossRules.AHEAD_SKEW_MS
        val kept = SessionSet.step(restarted, Tick(near), Fx.CTX)
        assertTrue(kept.effects.isEmpty())
        assertEquals(9 * H, kept.set.retryAt)
        assertFalse(SessionSet.step(kept.set, Tick(57 * H - 1), Fx.CTX).effects.any { it is DeclareLoss })
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)), SessionSet.step(kept.set, Tick(57 * H), Fx.CTX).effects)
    }

    /**
     * §8 (revision 178): each mint clears `retryAt`, so a new declaration waits its own 48 h from its `initAt`, whatever
     * stamp the one it replaces left.
     */
    @Test
    fun `a flagged start clears the retry stamp and the new declaration waits its own 48 h`() {
        val restarted = play(start(sid(9), at = 10 * H, flagged = true)).set.copy(retryAt = 2 * H)
        val replaced = SessionSet.step(restarted, start(sid(3), at = 3 * H, flagged = true), Fx.CTX)
        assertEquals(sid(3), replaced.set.declared)
        assertNull(replaced.set.retryAt)
        assertFalse(SessionSet.step(replaced.set, Tick(51 * H - 1), Fx.CTX).effects.any { it is DeclareLoss })
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)), SessionSet.step(replaced.set, Tick(51 * H), Fx.CTX).effects)

        // A retry's own mint clears the stamp the retry left.
        val owed = SessionSet.step(play(start(sid(9), at = 0, flagged = true)).set, Tick(48 * H), Fx.CTX).set
        assertEquals(48 * H, owed.retryAt)
        assertNull(SessionSet.step(owed, start(sid(4), at = 48 * H, flagged = true), Fx.CTX).set.retryAt)
    }
}
