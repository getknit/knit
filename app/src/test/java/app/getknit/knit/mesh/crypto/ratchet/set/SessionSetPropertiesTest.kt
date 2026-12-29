package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.H
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.opened
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.start
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.DowngradeRefused
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.FrameOpened
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.InitArrived
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Restarted
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Sealed
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Started
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Tick
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Undecryptable
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Wiped
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** §8 (one clock per rule) and the core's own contract: total, pure, bounded by the cap, never adding an id twice. */
class SessionSetPropertiesTest {
    /** A schedule touching every peer-stamp rule: overtaken, newer, late, option (b)'s stamp. */
    private fun schedule(
        peer: Long,
        ours: Long,
    ): List<SessionEvent> =
        listOf(
            init(sid(5), at = peer + 100, now = ours + 0),
            start(sid(2), at = ours + H),
            init(sid(6), at = peer + 50, now = ours + 2 * H, flagged = true),
            init(sid(7), at = peer + 150, now = ours + 3 * H, flagged = true),
            opened(sid(7), now = ours + 4 * H, sentAt = peer + 160),
            start(sid(3), at = ours + 5 * H, flagged = true),
            opened(sid(3), now = ours + 6 * H, fresh = true, sentAt = peer + 170),
            init(sid(8), at = peer + 165, now = ours + 7 * H, flagged = true),
            init(sid(9), at = peer + 120, now = ours + 60 * H, flagged = true),
            Tick(ours + 120 * H),
        )

    private fun outcome(events: List<SessionEvent>): List<Pair<List<Pair<SessionId, SessionState>>, List<SessionEffect>>> {
        val policy = SessionSetPolicy()
        var set = PeerSessions.EMPTY
        return events.map { e ->
            val step = SessionSet.step(set, e, Fx.CTX, policy)
            set = step.set
            set.sessions.map { it.id to it.state } to step.effects
        }
    }

    @Test
    fun `no decision moves when the peer's clock is offset from ours`() {
        val base = outcome(schedule(peer = 0, ours = 0))
        for (offset in listOf(-30 * 24 * H, -7 * H, 5 * 60_000L, 90 * 24 * H)) {
            assertEquals("peer offset $offset", base, outcome(schedule(peer = offset, ours = 0)))
            assertEquals("our offset $offset", base, outcome(schedule(peer = 0, ours = offset)))
        }
    }

    @Test
    fun `the step is total, pure, capped, and never adds a held or dropped id`() {
        repeat(SEEDS) { seed ->
            val rnd = Random(seed)
            val policy = SessionSetPolicy(standingRetryMs = if (rnd.nextBoolean()) 48 * H else 12 * H)
            var set = PeerSessions.EMPTY
            var now = 0L
            repeat(STEPS) { _ ->
                now += rnd.nextLong(0, 6 * H)
                val ctx = SendContext(rnd.nextInt(1, 3), rnd.nextInt(1, 3), rnd.nextBoolean())
                val e = randomEvent(rnd, now)
                val step = SessionSet.step(set, e, ctx, policy)
                assertEquals("pure, seed $seed", step, SessionSet.step(set, e, ctx, policy))
                assertTrue("cap, seed $seed", step.set.sessions.size <= policy.cap)
                assertEquals(
                    "unique ids, seed $seed",
                    step.set.sessions.size,
                    step.set.sessions
                        .map { it.id }
                        .toSet()
                        .size,
                )
                assertTrue(step.set.droppedCount <= policy.droppedMax)
                if (e is InitArrived && knows(set, e)) {
                    assertTrue("re-served init added, seed $seed", step.effects.none { it is SessionEffect.Added })
                }
                SessionSet.sendSession(step.set, ctx, policy)
                SessionSet.trialOrder(step.set, ctx, policy)
                set = step.set
            }
        }
    }

    /** Whether [set] already names [e]'s init, by alias or root id, held or in the dropped list (no expiry, revision 25). */
    private fun knows(
        set: PeerSessions,
        e: InitArrived,
    ): Boolean {
        val keys = listOf(e.alias, e.id)
        val held = keys.any { set.named(it) != null }
        return held || set.dropped.any { d -> keys.any(d::names) }
    }

    private fun randomEvent(
        rnd: Random,
        now: Long,
    ): SessionEvent {
        val id = sid(rnd.nextInt(1, ID_POOL))
        return when (rnd.nextInt(11)) {
            0, 1 -> init(id, at = rnd.nextLong(-H, now + H), now = now, flagged = rnd.nextBoolean(), kind = kind(rnd))
            2 -> InitArrived(id, kind(rnd), rnd.nextBoolean(), now, rnd.nextBoolean(), rnd.nextBoolean(), rnd.nextLong(4), now)
            3, 4 -> FrameOpened(id, rnd.nextBoolean(), rnd.nextBoolean(), rnd.nextLong(-H, now + H), now)
            5 -> Sealed(id, now)
            6 -> Undecryptable(rnd.nextLong(8), listOf(TrialOutcome.entries.random(rnd)), id.takeIf { rnd.nextBoolean() }, now)
            7 -> DowngradeRefused(rnd.nextLong(4), now)
            8 -> Started(Fx.alias(id), kind(rnd), rnd.nextBoolean(), Prekeys(rnd.nextInt(1, 3), rnd.nextInt(1, 3)), now, Fx.tag(id))
            9 -> if (rnd.nextInt(10) == 0) Wiped(now) else Restarted(now)
            else -> if (rnd.nextInt(4) == 0) SessionEvent.RestoredAnswered(listOf(Fx.alias(id)), now) else Tick(now)
        }
    }

    private fun kind(rnd: Random) = if (rnd.nextInt(4) == 0) Kind.CLASSICAL else Kind.POST_QUANTUM

    private companion object {
        const val SEEDS = 200
        const val STEPS = 300
        const val ID_POOL = 24
    }
}
