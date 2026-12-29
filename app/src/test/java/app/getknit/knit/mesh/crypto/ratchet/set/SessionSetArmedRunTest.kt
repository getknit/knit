package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.H
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.MIN
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.opened
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.play
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.start
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.stateOf
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.ArmedReseal
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.Confirmed
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.Reseal
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Restarted
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Tick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Revision 167 (§6): a session that becomes live on this phone (an unflagged init added live, or our own start confirmed
 * outside G2) with no §6 run of its own arms one run a minute on, unless one is due sooner. The run is an
 * [SessionEffect.ArmedReseal]: no seed flush in the core, no burst stamp, no refund. It never delays a loss's run, it waits
 * for a loss run's minute, and a loss's deferred run takes the due time from it. Its due time persists; entry arms nothing;
 * a run that went earlier in the same step covers what the step adds or confirms.
 */
class SessionSetArmedRunTest {
    private fun step(
        set: PeerSessions,
        event: SessionEvent,
        afterRun: Boolean = false,
    ) = SessionSet.step(set, event, Fx.CTX, afterRun = afterRun)

    private fun tick(
        set: PeerSessions,
        at: Long,
    ) = step(set, Tick(at))

    /** A peer's unflagged init, added live at [now] onto [from]. */
    private fun holding(
        n: Int,
        now: Long = T,
        from: PeerSessions = PeerSessions.EMPTY,
    ): PeerSessions = step(from, init(sid(n), at = now, now = now)).set

    /** A heard loss at [now]: the peer's flagged init [n], newer than every held one. */
    private fun loss(
        n: Int,
        now: Long,
        at: Long = now,
    ) = init(sid(n), at = at, now = now, flagged = true)

    @Test
    fun `an unflagged live add arms a run a minute on, with no flush, no stamp and no refund`() {
        val set = holding(1)
        assertEquals("the add armed", T + MIN, set.resealDueAt)
        assertTrue(tick(set, T + MIN - 1).effects.isEmpty())
        val ran = tick(set, T + MIN)
        assertEquals("the armed run, not a loss's", listOf<SessionEffect>(ArmedReseal), ran.effects)
        assertNull("it stamps no burst minute", ran.set.resealAt)
        assertNull(ran.set.resealDueAt)
        assertNull("and takes no refund", ran.set.pendingRefund)
    }

    @Test
    fun `a receive-only add arms nothing, and a flagged add draws its own run`() {
        val heard = step(PeerSessions.EMPTY, loss(5, T, at = T)).set
        assertEquals(T, heard.resealAt)
        val older = step(heard, init(sid(2), at = T - 10_000, now = T + 1))
        assertEquals("(e') added it receive-only", SessionState.RECEIVE_ONLY, older.set.stateOf(sid(2)))
        assertNull("a receive-only add arms nothing", older.set.resealDueAt)
        val flagged = step(PeerSessions.EMPTY, loss(3, T))
        assertTrue(Reseal in flagged.effects)
        assertNull("a loss draws its own run, and arms nothing", flagged.set.resealDueAt)
    }

    @Test
    fun `a loss 10 s after an armed run goes at once, with its flush`() {
        val ran = tick(holding(1), T + MIN)
        assertEquals(listOf<SessionEffect>(ArmedReseal), ran.effects)
        val at = T + MIN + 10_000
        val heard = step(ran.set, loss(2, at))
        assertTrue("the loss's run goes at once", Reseal in heard.effects)
        assertEquals(at, heard.set.resealAt)
        assertNull(heard.set.resealDueAt)
    }

    @Test
    fun `an armed run waits for a loss run's minute and stays an armed run, an arm in its millisecond a millisecond later`() {
        val heard = step(PeerSessions.EMPTY, loss(1, T)).set
        val added = step(heard, init(sid(2), at = T, now = T)).set
        assertEquals("an arm in the loss run's millisecond takes the next one", T + MIN + 1, added.resealDueAt)
        assertTrue(tick(added, T + MIN).effects.isEmpty())
        val ran = tick(added, T + MIN + 1)
        assertEquals(listOf<SessionEffect>(ArmedReseal), ran.effects)
        assertEquals("still the loss's minute", T, ran.set.resealAt)
        val later = step(heard, init(sid(4), at = T + 10_000, now = T + 10_000)).set
        assertEquals(T + 10_000 + MIN, later.resealDueAt)
        assertTrue(tick(later, T + MIN + 9_999).effects.isEmpty())
        assertEquals(listOf<SessionEffect>(ArmedReseal), tick(later, T + MIN + 10_000).effects)
    }

    @Test
    fun `an arm while a loss's run is deferred leaves its due time, after a clock step back too`() {
        val first = step(PeerSessions.EMPTY, loss(1, T)).set
        val back = T - 20_000
        val second = step(first, loss(2, back, at = T + 10_000))
        assertTrue(second.effects.contains(SessionEffect.LossHeard(sid(2))))
        assertFalse(Reseal in second.effects)
        assertEquals("deferred to the minute's end", T + MIN, second.set.resealDueAt)
        val added = step(second.set, init(sid(3), at = T + 30_000, now = back + 1_000))
        assertEquals(SessionState.LIVE, added.set.stateOf(sid(3)))
        assertEquals("the arm leaves the loss's due time", T + MIN, added.set.resealDueAt)
        val runs = runsBetween(added.set, back + 2_000, T + MIN)
        assertEquals("one run: $runs", 1, runs.size)
        assertEquals(T + MIN to listOf<SessionEffect>(Reseal), runs.single())
    }

    @Test
    fun `a deferred loss replaces a sooner arm's due time, and a loss whose run goes at once clears it`() {
        val first = step(PeerSessions.EMPTY, loss(1, T)).set
        val armedAt = T - 30_000
        val armed = step(first, init(sid(2), at = T + 10_000, now = armedAt)).set
        assertEquals("the arm stands, due before the loss's minute ends", armedAt + MIN, armed.resealDueAt)
        val heardAt = armedAt - 10_000
        val heard = step(armed, loss(3, heardAt, at = T + 20_000))
        assertFalse("the loss is deferred", Reseal in heard.effects)
        assertEquals("the deferral replaced the sooner arm's due time", T + MIN, heard.set.resealDueAt)
        val runs = runsBetween(heard.set, heardAt + 1_000, T + MIN)
        assertEquals("no armed run before the loss's: $runs", listOf(T + MIN to listOf<SessionEffect>(Reseal)), runs)

        val atOnce = holding(1)
        val now = T + 10_000
        val ran = step(atOnce, loss(2, now))
        assertTrue("the loss's run at once", Reseal in ran.effects)
        assertNull("it cleared the arm's due time", ran.set.resealDueAt)
        assertTrue("no armed run after it", tick(ran.set, T + MIN).effects.isEmpty())
    }

    @Test
    fun `a restart before the due time keeps it, with or without a loss's minute behind it`() {
        val fresh = step(holding(1), Restarted(T + 1))
        assertEquals(T + MIN, fresh.set.resealDueAt)
        assertTrue(tick(fresh.set, T + MIN - 1).effects.isEmpty())
        assertEquals(listOf<SessionEffect>(ArmedReseal), tick(fresh.set, T + MIN).effects)
        val heard = step(PeerSessions.EMPTY, loss(1, T)).set
        val behind = step(step(heard, init(sid(2), at = T + 10_000, now = T + 10_000)).set, Restarted(T + 20_000)).set
        assertEquals(T + 10_000 + MIN, behind.resealDueAt)
        assertTrue(tick(behind, T + MIN + 9_999).effects.isEmpty())
        val ran = tick(behind, T + MIN + 10_000)
        assertEquals(listOf<SessionEffect>(ArmedReseal), ran.effects)
        assertEquals("the loss's minute, not the arm's", T, ran.set.resealAt)
    }

    @Test
    fun `entry arms nothing, and an add in the entering step does`() {
        for (ours in listOf(true, false)) {
            val entered =
                SessionSet.migrate(
                    listOf(
                        MigratedSession(rootTag = 11, kind = Kind.CLASSICAL, ours = ours, pending = false, at = T - H, expiresAt = null),
                    ),
                    now = T,
                )
            assertNull("entry arms nothing", entered.resealDueAt)
            assertTrue(tick(entered, T + 2 * MIN).effects.isEmpty())
            val added = step(entered, init(sid(5), at = T, now = T)).set
            assertEquals("the add armed", T + MIN, added.resealDueAt)
            assertEquals(listOf<SessionEffect>(ArmedReseal), tick(added, T + MIN).effects)
        }
    }

    @Test
    fun `our start confirmed arms, and a standing declaration's confirmation draws its own run instead`() {
        val confirmed = play(start(sid(9), at = T), opened(sid(9), now = T + 1, fresh = true))
        assertEquals(listOf<SessionEffect>(Confirmed(sid(9))), confirmed.last)
        assertEquals("the confirmation armed", T + 1 + MIN, confirmed.set.resealDueAt)
        assertEquals(listOf<SessionEffect>(ArmedReseal), tick(confirmed.set, T + 1 + MIN).effects)
        val wiped = step(PeerSessions.EMPTY, SessionEvent.Wiped(T)).set
        val standing = play(start(sid(9), at = T + 1, flagged = true), opened(sid(9), now = T + 2, fresh = true), from = wiped)
        assertTrue("the declaration's own run", Reseal in standing.last)
        assertNull("and nothing armed", standing.set.resealDueAt)
    }

    @Test
    fun `our declaration whose standing a heard loss ended arms at its confirmation`() {
        val wiped = step(PeerSessions.EMPTY, SessionEvent.Wiped(T)).set
        val heard = play(start(sid(9), at = T + 1, flagged = true), loss(2, T + 2), from = wiped)
        assertTrue(SessionEffect.LossHeard(sid(2)) in heard.last)
        assertNull("the heard loss ended the standing", heard.set.declared)
        val at = T + 10 * MIN
        val confirmed = step(heard.set, opened(sid(9), now = at, fresh = true))
        assertEquals("no run at the confirmation (D2)", listOf<SessionEffect>(Confirmed(sid(9))), confirmed.effects)
        assertEquals("it arms one", at + MIN, confirmed.set.resealDueAt)
        assertEquals(listOf<SessionEffect>(ArmedReseal), tick(confirmed.set, at + MIN).effects)
    }

    @Test
    fun `a due time more than the skew bound ahead counts as due, one ahead by the bound waits`() {
        val set = holding(1)
        val farBack = T + MIN - LossRules.AHEAD_SKEW_MS - 1
        assertEquals(listOf<SessionEffect>(ArmedReseal), tick(set, farBack).effects)
        assertTrue(tick(set, T + MIN - LossRules.AHEAD_SKEW_MS).effects.isEmpty())
    }

    // --- the same step (the supervisor's ruling): a run that already went covers what the step adds or confirms ---

    @Test
    fun `a deferred loss's run and a confirmation in one step arm nothing`() {
        val started = step(PeerSessions.EMPTY, start(sid(9), at = T)).set
        val first = step(started, loss(1, T + 1)).set
        val second = step(first, loss(2, T + 10_000))
        assertEquals("the second loss deferred", T + 1 + MIN, second.set.resealDueAt)
        val at = T + 1 + MIN
        val confirmed = step(second.set, opened(sid(9), now = at, fresh = true))
        assertEquals("the loss's run, then the confirmation", listOf(Reseal, Confirmed(sid(9))), confirmed.effects)
        assertEquals(at, confirmed.set.resealAt)
        assertNull("nothing armed after the run", confirmed.set.resealDueAt)
    }

    @Test
    fun `an armed run and a confirmation in one step arm nothing`() {
        val armed = play(start(sid(9), at = T), init(sid(1), at = T, now = T)).set
        assertEquals("the live add armed", T + MIN, armed.resealDueAt)
        val at = T + MIN
        val confirmed = step(armed, opened(sid(9), now = at, fresh = true))
        assertEquals("the armed run, then the confirmation", listOf(ArmedReseal, Confirmed(sid(9))), confirmed.effects)
        assertNull(confirmed.set.resealAt)
        assertNull("nothing armed after the run", confirmed.set.resealDueAt)
    }

    @Test
    fun `a deferred loss's run and an unflagged live add in one step arm nothing`() {
        val first = step(PeerSessions.EMPTY, loss(1, T)).set
        val second = step(first, loss(2, T + 10_000)).set
        assertEquals(T + MIN, second.resealDueAt)
        val added = step(second, init(sid(3), at = T + MIN, now = T + MIN))
        assertTrue("the loss's run", Reseal in added.effects)
        assertTrue("then the add", SessionEffect.Added(sid(3), SessionState.LIVE) in added.effects)
        assertEquals(T + MIN, added.set.resealAt)
        assertNull("nothing armed after the run", added.set.resealDueAt)
    }

    @Test
    fun `an armed run and an unflagged live add in one step arm nothing`() {
        val added = step(holding(1), init(sid(2), at = T + MIN, now = T + MIN))
        assertTrue("the armed run", ArmedReseal in added.effects)
        assertTrue("then the add", SessionEffect.Added(sid(2), SessionState.LIVE) in added.effects)
        assertNull("nothing armed after the run", added.set.resealDueAt)
    }

    @Test
    fun `a loss's run and an add in the next step at the same millisecond arm past the minute`() {
        val heard = step(PeerSessions.EMPTY, loss(1, T)).set
        val added = step(heard, init(sid(2), at = T, now = T))
        assertFalse(added.effects.any { it.isResealRun })
        assertEquals(T + MIN + 1, added.set.resealDueAt)
        assertTrue(tick(added.set, T + MIN).effects.isEmpty())
        assertEquals(listOf<SessionEffect>(ArmedReseal), tick(added.set, T + MIN + 1).effects)
    }

    /**
     * "A tick before an input changes nothing", with its one exception: a loss's deferred run that a tick runs doesn't cover
     * an add in the next input, which arms; the input alone runs the loss inside its own step, and arms nothing.
     */
    @Test
    fun `a tick that runs a deferred loss leaves the next add to arm, the add alone runs it and arms nothing`() {
        val first = step(PeerSessions.EMPTY, loss(1, T)).set
        val deferred = step(first, loss(2, T + 10_000)).set
        val at = T + MIN
        val ticked = tick(deferred, at)
        assertEquals(listOf<SessionEffect>(Reseal), ticked.effects)
        val afterTick = step(ticked.set, init(sid(3), at = at, now = at)).set
        assertEquals("the tick's run sealed before this add", at + MIN + 1, afterTick.resealDueAt)
        val alone = step(deferred, init(sid(3), at = at, now = at)).set
        assertNull("the add's own step ran the loss's run", alone.resealDueAt)
        assertEquals("otherwise the same set", afterTick.copy(resealDueAt = null), alone)
    }

    @Test
    fun `a run earlier in the port's step covers a confirmation in the next core step`() {
        val started = step(PeerSessions.EMPTY, start(sid(9), at = T)).set
        val alone = step(started, opened(sid(9), now = T + 1, fresh = true))
        assertEquals(T + 1 + MIN, alone.set.resealDueAt)
        val after = step(started, opened(sid(9), now = T + 1, fresh = true), afterRun = true)
        assertEquals(listOf<SessionEffect>(Confirmed(sid(9))), after.effects)
        assertNull("the earlier run covers it", after.set.resealDueAt)
    }

    /**
     * A wipe takes what was due with the set it empties (revision 63; the supervisor's ruling on revision 170): a loss's
     * deferred run or an armed run due in the very step a wipe arrives gives no re-seal, then or later.
     */
    @Test
    fun `a wipe in the step a run falls due gives no re-seal, for a loss's deferred run and for an armed one`() {
        val first = step(PeerSessions.EMPTY, loss(1, T)).set
        val deferred = step(first, loss(2, T + 10_000)).set
        assertTrue("a loss's run deferred to the minute's end", deferred.resealDeferred)
        val armed = holding(1)
        assertEquals(T + MIN, armed.resealDueAt)
        for ((label, due) in listOf("a loss's deferred run" to deferred, "an armed run" to armed)) {
            for (at in listOf(T + MIN, T + 2 * MIN)) {
                val wiped = step(due, SessionEvent.Wiped(at))
                assertFalse("$label due at the wipe ($at): ${wiped.effects}", wiped.effects.any { it.isResealRun })
                assertNull("$label: no due time survives the wipe", wiped.set.resealDueAt)
                assertTrue("$label: the wipe marks the loss", wiped.set.stateLost)
                assertTrue("$label: nothing runs after it", tick(wiped.set, at + 2 * MIN).effects.none { it.isResealRun })
            }
        }
    }

    /**
     * A step can hold both kinds of run: an armed run fallen due in the sweep, then a loss's that goes at once (14 steps of
     * the trace file). The step is a loss's run for the port: its seed flush goes whatever the run seals
     * (`RatchetSessions.noteResealRequest`, pinned at the port by `InboundPipelineTest`).
     */
    @Test
    fun `an armed run due when a loss's run goes at once gives both runs in one step`() {
        val armed = holding(1)
        val heard = step(armed, loss(2, T + MIN))
        assertTrue("the armed run fell due: ${heard.effects}", ArmedReseal in heard.effects)
        assertTrue("the loss's run went at once: ${heard.effects}", Reseal in heard.effects)
        assertEquals("the loss's run stamped its minute", T + MIN, heard.set.resealAt)
        assertNull(heard.set.resealDueAt)
    }

    // --- the bound: at most one armed run and one loss run a minute, clock steps back included ---

    @Test
    fun `two armed runs or two loss runs are never less than 60 s apart, with clock steps back`() {
        val random = Random(167)
        var seen = Triple(0, 0, 0)
        repeat(TRIALS) { trial ->
            var set = PeerSessions.EMPTY
            var wall = T
            var real = 0L
            var n = 1
            val armed = mutableListOf<Pair<Long, Boolean>>()
            val losses = mutableListOf<Pair<Long, Boolean>>()
            repeat(STEPS) {
                if (random.nextInt(10) == 0) {
                    wall -= if (random.nextBoolean()) random.nextLong(1, LossRules.AHEAD_SKEW_MS + 1) else random.nextLong(1, 360_001)
                    seen = seen.copy(third = seen.third + 1)
                }
                val forward = random.nextLong(1, 20_001)
                wall += forward
                real += forward
                val draw = random.nextInt(6)
                val (last, due) = set.resealAt to set.resealDueAt
                val lossDeferred = set.resealDeferred
                val event =
                    if (draw >= 4) {
                        Tick(wall)
                    } else {
                        n = if (n == MAX_ID) 1 else n + 1
                        init(sid(n), at = T + real, now = wall, flagged = draw == 3)
                    }
                val r = step(set, event)
                set = r.set
                when {
                    Reseal in r.effects -> {
                        losses += real to ahead(last, wall)
                    }

                    ArmedReseal in r.effects -> {
                        assertFalse("trial $trial: a deferred loss ran as an armed run", lossDeferred)
                        armed += real to (ahead(due, wall) || ahead(last, wall))
                    }
                }
            }
            for ((label, runs) in listOf("armed" to armed, "loss" to losses)) {
                runs.zipWithNext().filter { !it.second.second }.forEach { (a, b) ->
                    assertTrue("trial $trial: two $label runs ${b.first - a.first} ms apart", b.first - a.first >= MIN)
                }
            }
            seen = seen.copy(first = seen.first + armed.size, second = seen.second + losses.size)
        }
        assertTrue("both kinds ran, and the clock stepped back: $seen", seen.first > 0 && seen.second > 0 && seen.third > 0)
    }

    private fun ahead(
        stamp: Long?,
        now: Long,
    ) = stamp != null && stamp - now > LossRules.AHEAD_SKEW_MS

    /** Each run a tick each second from [from] through [until] gives, with its time. */
    private fun runsBetween(
        from: PeerSessions,
        start: Long,
        until: Long,
    ): List<Pair<Long, List<SessionEffect>>> {
        var set = from
        val runs = mutableListOf<Pair<Long, List<SessionEffect>>>()
        var at = start
        while (at <= until) {
            val r = tick(set, at)
            set = r.set
            if (r.effects.any { it.isResealRun }) runs += at to r.effects
            at += 1_000
        }
        return runs
    }

    private companion object {
        const val T = 100 * H
        const val TRIALS = 60
        const val STEPS = 160
        const val MAX_ID = 250
    }
}
