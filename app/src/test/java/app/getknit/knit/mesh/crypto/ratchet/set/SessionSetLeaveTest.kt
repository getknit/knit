package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.H
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.opened
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.play
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.start
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.Dropped
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Sealed
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Tick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §7: the age clock, the cap's eviction order, the dropped list and its only bound (revision 25); §10's previous root expiry. */
class SessionSetLeaveTest {
    /** Peer sessions 3 and 7, both live; we seal under 3 (the smaller id). */
    private val two = arrayOf<SessionEvent>(init(sid(3), at = 1, now = 0), init(sid(7), at = 2, now = 0))

    @Test
    fun `a no-init frame under another session starts the age clock, and 48 h later the session drops`() {
        // The peer's frame opens under 3 at 1 h: 7, idle since 0, starts to age.
        val r = play(*two, opened(sid(3), now = H))
        assertEquals(H, r.set.session(sid(7))!!.agingSince)
        assertNull(r.set.session(sid(3))!!.agingSince)
        val inside = SessionSet.step(r.set, Tick(49 * H - 1), Fx.CTX)
        assertNotNull(inside.set.session(sid(7)))
        val after = SessionSet.step(r.set, Tick(49 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(Dropped(sid(7), DropReason.AGE)), after.effects)
        assertEquals(
            DropReason.AGE,
            after.set.dropped
                .single()
                .reason,
        )
    }

    @Test
    fun `later activity, an open or our own seal, stops the clock`() {
        val aging = play(*two, opened(sid(3), now = H)).set
        val byOpen = SessionSet.step(aging, opened(sid(7), now = 2 * H, carriedInit = true), Fx.CTX).set
        assertNull(byOpen.session(sid(7))!!.agingSince)
        val bySeal = SessionSet.step(aging, Sealed(sid(7), 2 * H), Fx.CTX).set
        assertNull(bySeal.session(sid(7))!!.agingSince)
        assertTrue(SessionSet.step(bySeal, Tick(60 * H), Fx.CTX).effects.none { it is Dropped })
    }

    @Test
    fun `frames that carry an init age nothing - a quiet crossing keeps both sessions`() {
        val r = play(start(sid(2), 0), init(sid(7), 1, now = 0), opened(sid(7), H, carriedInit = true), Tick(100 * H))
        assertEquals(2, r.set.sessions.size)
    }

    @Test
    fun `the send session never ages`() {
        // A frame under 7 would age 3, but 3 is the send session.
        val r = play(*two, opened(sid(7), now = H), Tick(100 * H))
        assertNotNull(r.set.session(sid(3)))
        assertNull(r.set.session(sid(3))!!.agingSince)
    }

    @Test
    fun `only a session idle since before the frame starts to age`() {
        val r = play(*two, Sealed(sid(7), H), opened(sid(3), now = H))
        assertNull(r.set.session(sid(7))!!.agingSince)
    }

    @Test
    fun `the first evidence frame sets the clock and a later one doesn't restart it`() {
        val r = play(*two, opened(sid(3), now = H), opened(sid(3), now = 5 * H))
        assertEquals(H, r.set.session(sid(7))!!.agingSince)
    }

    @Test
    fun `a migrated previous root drops at its expiry`() {
        val set =
            SessionSet.migrate(
                listOf(
                    MigratedSession(1L, Kind.CLASSICAL, ours = false, pending = false, at = 5, expiresAt = null),
                    MigratedSession(2L, Kind.CLASSICAL, ours = false, pending = false, at = null, expiresAt = 10 * H),
                ),
                now = 0,
            )
        val before = SessionSet.step(set, Tick(10 * H - 1), Fx.CTX)
        assertTrue(before.effects.isEmpty())
        val at = SessionSet.step(set, Tick(10 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(Dropped(SessionId.ofRootTag(2L), DropReason.EXPIRED)), at.effects)
    }

    @Test
    fun `the cap drops the receive-only session idle longest first`() {
        val set =
            PeerSessions(
                sessions =
                    listOf(
                        s(sid(1), SessionState.LIVE, activity = 0),
                        s(sid(2), SessionState.RECEIVE_ONLY, activity = 5),
                        s(sid(3), SessionState.RECEIVE_ONLY, activity = 3),
                        s(sid(4), SessionState.LIVE, activity = 1),
                    ),
            )
        val r = SessionSet.step(set, init(sid(9), 1, now = 10), Fx.CTX)
        assertTrue(Dropped(sid(3), DropReason.CAP) in r.effects)
        assertEquals(4, r.set.sessions.size)
        assertEquals(
            DropReason.CAP,
            r.set.dropped
                .single { it.id == sid(3) }
                .reason,
        )
    }

    @Test
    fun `then our own pending sessions that are no longer candidates, then the rest by activity`() {
        val stale = Prekeys(spk = 0, kem = 0)
        val set =
            PeerSessions(
                sessions =
                    listOf(
                        s(sid(1), SessionState.LIVE, activity = 0),
                        s(sid(2), SessionState.PENDING, activity = 9, ours = true, prekeys = stale),
                        s(sid(3), SessionState.LIVE, activity = 2),
                        s(sid(4), SessionState.LIVE, activity = 1),
                    ),
            )
        val first = SessionSet.step(set, init(sid(9), 1, now = 10), Fx.CTX)
        assertTrue(Dropped(sid(2), DropReason.CAP) in first.effects)
        val second = SessionSet.step(first.set, init(sid(10), 1, now = 11), Fx.CTX)
        // 1 is the send session (smallest live id); 4 is the next idle longest.
        assertTrue(Dropped(sid(4), DropReason.CAP) in second.effects)
        assertNotNull(second.set.session(sid(1)))
    }

    @Test
    fun `the cap never drops the session just added nor the send session`() {
        val set =
            PeerSessions(
                sessions =
                    listOf(
                        s(sid(1), SessionState.LIVE, activity = 0),
                        s(sid(5), SessionState.LIVE, activity = 1),
                        s(sid(6), SessionState.LIVE, activity = 2),
                        s(sid(7), SessionState.LIVE, activity = 3),
                    ),
            )
        // The new session (activity -5) and the send session (1, activity 0) are idle longest; both are kept.
        val r = SessionSet.step(set, init(sid(9), at = 1, now = -5), Fx.CTX)
        assertNotNull(r.set.session(sid(9)))
        assertNotNull(r.set.session(sid(1)))
        assertTrue(Dropped(sid(5), DropReason.CAP) in r.effects)
        assertFalse(r.effects.any { it is SessionEffect.Refused })
    }

    @Test
    fun `the dropped list holds at most 32 ids, oldest out`() {
        var set = PeerSessions.EMPTY
        for (n in 1..40) {
            val entry = DroppedId(sid(n), n.toLong(), DropReason.CAP)
            set = set.copy(dropped = LeaveRules.remember(set.dropped, entry, SessionSetPolicy()))
        }
        assertEquals(32, set.droppedCount)
        assertFalse(set.isDropped(sid(8)))
        assertTrue(set.isDropped(sid(9)))
        assertTrue(set.isDropped(sid(40)))
    }

    @Test
    fun `the dropped list evicts in insertion order, so a drop stamped before every held entry is kept`() {
        var set = PeerSessions.EMPTY
        for (n in 1..32) {
            set = set.copy(dropped = LeaveRules.remember(set.dropped, DroppedId(sid(n), 100L + n, DropReason.CAP), SessionSetPolicy()))
        }
        // Revision 30: the clock stepped back, so the new drop is stamped earlier than every entry held.
        val stepped = LeaveRules.remember(set.dropped, DroppedId(sid(40), 0, DropReason.CAP), SessionSetPolicy())
        assertEquals(32, stepped.size)
        assertTrue("the new id is kept", stepped.any { it.id == sid(40) })
        assertFalse("the first to join is evicted", stepped.any { it.id == sid(1) })
        assertEquals(sid(40), stepped.last().id)
    }

    @Test
    fun `a dropped id more than 48 h old still refuses its init until 32 newer drops evict it`() {
        // Revision 25: no clock expires a dropped id. Dropped by the cap at 0; a month later its init still changes
        // nothing.
        val old = PeerSessions(dropped = listOf(DroppedId(sid(5), 0, DropReason.CAP)))
        val month = 30 * 24 * H
        val later = SessionSet.step(old, Tick(month), Fx.CTX).set
        assertTrue("a sweep keeps it", later.isDropped(sid(5)))
        val refused = SessionSet.step(later, init(sid(5), at = 1, now = month), Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(5), RefusalReason.DROPPED)), refused.effects)
        // 31 newer drops fill the list to 32 and keep it; the 32nd newer one evicts it, oldest first.
        val newer = (100 until 132).map { Fx.alias(sid(it)) }
        val full = SessionSet.step(later, SessionEvent.RestoredAnswered(newer.take(31), month + 1), Fx.CTX).set
        assertEquals(32, full.droppedCount)
        assertTrue(full.isDropped(sid(5)))
        assertEquals(
            listOf<SessionEffect>(SessionEffect.Refused(sid(5), RefusalReason.DROPPED)),
            SessionSet.step(full, init(sid(5), at = 1, now = month + 2), Fx.CTX).effects,
        )
        val evicted = SessionSet.step(full, SessionEvent.RestoredAnswered(newer.drop(31), month + 3), Fx.CTX).set
        assertEquals(32, evicted.droppedCount)
        assertFalse(evicted.isDropped(sid(5)))
        val added = SessionSet.step(evicted, init(sid(5), at = 1, now = month + 4), Fx.CTX)
        assertEquals(SessionState.LIVE, added.set.session(sid(5))!!.state)
    }

    private fun s(
        id: SessionId,
        state: SessionState,
        activity: Long,
        ours: Boolean = false,
        prekeys: Prekeys? = null,
    ) = Session(id, Kind.POST_QUANTUM, ours, state, false, 1, 0, 0, activity, null, prekeys, null, false)
}
