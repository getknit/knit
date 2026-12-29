package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.play
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.start
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.stateOf
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.Added
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.Refused
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.Replay
import org.junit.Assert.assertEquals
import org.junit.Test

/** §3: an init names a held session, a dropped one, or adds one; the gate; root equality. */
class SessionSetAddTest {
    @Test
    fun `an unknown signed init from the peer adds a live session and replays its frames`() {
        val r = play(init(sid(5), at = 100, now = 1_000))
        assertEquals(SessionState.LIVE, r.set.stateOf(sid(5)))
        assertEquals(listOf(Added(sid(5), SessionState.LIVE), Replay(sid(5))), r.effects)
        val s = r.set.session(sid(5))!!
        assertEquals(100L, s.initAt)
        assertEquals(1_000L, s.arrivedAt)
    }

    @Test
    fun `an init whose id is held changes nothing, flagged or not`() {
        val held = play(init(sid(5), at = 100, now = 1_000)).set
        for (flagged in listOf(false, true)) {
            val step = SessionSet.step(held, init(sid(5), at = 999, now = 2_000, flagged = flagged), Fx.CTX)
            assertEquals(held, step.set)
            assertEquals(listOf(Refused(sid(5), RefusalReason.HELD)), step.effects)
        }
    }

    @Test
    fun `an init whose id is in the dropped list changes nothing, flagged or not`() {
        val set = PeerSessions(dropped = listOf(DroppedId(sid(5), 1_000, DropReason.CAP)))
        for (flagged in listOf(false, true)) {
            val step = SessionSet.step(set, init(sid(5), at = 100, now = 2_000, flagged = flagged), Fx.CTX)
            assertEquals(set, step.set)
            assertEquals(listOf(Refused(sid(5), RefusalReason.DROPPED)), step.effects)
        }
    }

    @Test
    fun `an init deriving a held migrated root names that session by root equality`() {
        val migrated = SessionSet.migrate(listOf(MigratedSession(77L, Kind.CLASSICAL, false, false, 10, null)), 1_000)
        val heldId = SessionId.ofRootTag(77L)
        val step = SessionSet.step(migrated, init(sid(9), at = 10, now = 2_000, flagged = true, rootTag = 77L), Fx.CTX)
        assertEquals(migrated, step.set)
        assertEquals(listOf(Refused(heldId, RefusalReason.HELD)), step.effects)
    }

    @Test
    fun `an init deriving a migrated root that was dropped is refused as dropped`() {
        val set = PeerSessions(dropped = listOf(DroppedId(SessionId.ofRootTag(77L), 1_000, DropReason.EXPIRED)))
        val step = SessionSet.step(set, init(sid(9), at = 10, now = 2_000, rootTag = 77L), Fx.CTX)
        assertEquals(listOf(Refused(SessionId.ofRootTag(77L), RefusalReason.DROPPED)), step.effects)
        assertEquals(set, step.set)
    }

    @Test
    fun `an init is matched by alias first, against held sessions and the dropped list`() {
        // A held session carrying 5's alias under another root: the init names it by alias, and the refusal names its id.
        val held = play(init(sid(5), at = 1, now = 0, rootTag = Fx.tag(sid(6)))).set
        assertEquals(sid(6), held.sessions.single().id)
        val again = SessionSet.step(held, init(sid(5), at = 1, now = 1), Fx.CTX)
        assertEquals(listOf(Refused(sid(6), RefusalReason.HELD)), again.effects)
        val dropped = PeerSessions(dropped = listOf(DroppedId(sid(6), 0, DropReason.CAP, alias = Fx.alias(sid(5)))))
        val byAlias = SessionSet.step(dropped, init(sid(5), at = 1, now = 1), Fx.CTX)
        assertEquals(listOf(Refused(sid(5), RefusalReason.DROPPED)), byAlias.effects)
    }

    @Test
    fun `a session's id is its root's and it keeps its alias`() {
        val s = play(init(sid(5), at = 1, now = 0), start(sid(6), at = 1)).set
        assertEquals(SessionId.ofRootTag(Fx.tag(sid(5))), s.sessions[0].id)
        assertEquals(Fx.alias(sid(5)), s.sessions[0].alias)
        assertEquals(Fx.tag(sid(6)), s.sessions[1].rootTag)
        assertEquals(Fx.alias(sid(6)), s.sessions[1].alias)
    }

    @Test
    fun `an unsigned init adds nothing`() {
        val step = SessionSet.step(PeerSessions.EMPTY, init(sid(5), at = 1, now = 1, signed = false), Fx.CTX)
        assertEquals(listOf(Refused(sid(5), RefusalReason.UNSIGNED)), step.effects)
        assertEquals(PeerSessions.EMPTY, step.set)
    }

    @Test
    fun `the lock refuses a classical init from a locked peer and admits a post-quantum one`() {
        val refused = SessionSet.step(PeerSessions.EMPTY, init(sid(5), 1, 1, kind = Kind.CLASSICAL, locked = true), Fx.CTX)
        val declared = SessionEffect.DeclareLoss(LossCause.LOCK)
        assertEquals("the refusal counts in the same step", listOf(Refused(sid(5), RefusalReason.LOCK), declared), refused.effects)
        val pq = play(init(sid(6), 1, 1, locked = true)).set
        assertEquals(SessionState.LIVE, pq.stateOf(sid(6)))
    }

    @Test
    fun `a pinned stranger's classical init still adds, and never outranks a post-quantum candidate`() {
        val r = play(init(sid(1), 1, 1, kind = Kind.CLASSICAL), init(sid(9), 2, 2))
        assertEquals(SessionState.LIVE, r.set.stateOf(sid(1)))
        assertEquals(SendChoice.Seal(sid(9)), SessionSet.sendSession(r.set, Fx.CTX))
    }

    @Test
    fun `adding never changes another session`() {
        val before = play(start(sid(2), at = 10), init(sid(3), at = 5, now = 20)).set
        val after = SessionSet.step(before, init(sid(4), at = 1, now = 30), Fx.CTX).set
        assertEquals(before.sessions, after.sessions.filter { it.id != sid(4) })
    }

    @Test
    fun `no rate limit by default - inits a second apart all add`() {
        val r =
            play(
                init(sid(1), at = 1, now = 1_000),
                init(sid(2), at = 2, now = 1_001),
                init(sid(3), at = 3, now = 1_002, flagged = true),
                init(sid(4), at = 4, now = 1_003, flagged = true),
            )
        assertEquals(4, r.set.sessions.size)
        assertEquals(0, r.effects.count { it is Refused })
    }

    @Test
    fun `a start of our own is added pending with the prekeys it names`() {
        val r = play(start(sid(2), at = 10))
        val s = r.set.session(sid(2))!!
        assertEquals(SessionState.PENDING, s.state)
        assertEquals(Fx.PREKEYS, s.prekeys)
        assertEquals(listOf<SessionEffect>(Added(sid(2), SessionState.PENDING)), r.effects)
    }
}
