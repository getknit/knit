package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.H
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.play
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.start
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.stateOf
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * §11's relay unit under main's rule, revisions 116 to 118 ([RelayUnit.REVISION_118]), on hand-built sets; and the
 * test-only controls it was weighed against ([RelayUnits]).
 */
class RelayUnitTest {
    private fun unit(set: PeerSessions) = RelayUnit.REVISION_118.unit(set, Fx.CTX)

    @Test
    fun `the unit is the oldest session that isn't our own start, then the view session`() {
        val set = play(init(sid(7), at = 0, now = 0, kind = Kind.CLASSICAL), start(sid(2), at = H)).set
        assertEquals("our pending post-quantum start is the view session", sid(2), SessionSet.viewSession(set, Fx.CTX))
        assertEquals(listOf(sid(7), sid(2)), unit(set))
    }

    /** Our pending start added first, a peer's session behind it: the anchor skips our start, whatever its add order. */
    @Test
    fun `our pending start added first never anchors the unit`() {
        val set = play(start(sid(2), at = 0), init(sid(7), at = H, now = H)).set
        assertEquals(listOf(sid(2), sid(7)), set.sessions.map { it.id })
        assertEquals(SessionState.PENDING, set.stateOf(sid(2)))
        assertEquals(SessionState.LIVE, set.stateOf(sid(7)))
        assertEquals(null, set.declared)
        assertEquals(listOf(sid(7)), unit(set))
    }

    /** Our declared session added first while the declaration stands, a peer's session behind it. */
    @Test
    fun `our standing declaration added first never anchors the unit`() {
        val set = play(start(sid(2), at = 0, flagged = true), init(sid(7), at = H, now = H)).set
        assertEquals(listOf(sid(2), sid(7)), set.sessions.map { it.id })
        assertEquals(sid(2), set.declared)
        assertEquals("the declared session is the view session", sid(2), SessionSet.viewSession(set, Fx.CTX))
        assertEquals(listOf(sid(7), sid(2)), unit(set))
    }

    /**
     * The declared clause on its own. A standing declaration's session is our own pending one in every state the core
     * reaches (its confirmation ends the standing), so the pending clause covers it there; this set holds a declared
     * session read as live, which the core never makes, to pin that §11 excludes the declared session by being declared.
     */
    @Test
    fun `the declared session is left out of the anchor by being declared`() {
        val standing = play(start(sid(2), at = 0, flagged = true), init(sid(7), at = H, now = H)).set
        val set =
            standing.copy(
                sessions = standing.sessions.map { if (it.id == sid(2)) it.copy(state = SessionState.LIVE) else it },
            )
        assertEquals(sid(2), set.declared)
        assertEquals(listOf(sid(7), sid(2)), unit(set))
    }

    @Test
    fun `a unit whose anchor is the view session has one member`() {
        val set = play(init(sid(7), at = 0, now = 0)).set
        assertEquals(listOf(sid(7)), unit(set))
    }

    @Test
    fun `our own pending start alone is the whole unit`() {
        val set = play(start(sid(2), at = 0)).set
        assertEquals(listOf(sid(2)), unit(set))
    }

    @Test
    fun `after a migration the current root anchors the unit, not the previous root`() {
        val migrated =
            SessionSet.migrate(
                listOf(
                    MigratedSession(rootTag = 9, kind = Kind.CLASSICAL, ours = false, pending = false, at = 0, expiresAt = null),
                    MigratedSession(rootTag = 8, kind = Kind.CLASSICAL, ours = true, pending = false, at = null, expiresAt = 40 * H),
                ),
                now = H,
            )
        val current = SessionId.ofRootTag(9)
        assertEquals(SessionState.RECEIVE_ONLY, migrated.stateOf(SessionId.ofRootTag(8)))
        assertEquals(listOf(current), unit(migrated))
        val upgraded = play(start(sid(2), at = 2 * H), from = migrated).set
        assertEquals("the upgrade's pending start joins as the view session", listOf(current, sid(2)), unit(upgraded))
    }

    @Test
    fun `while our declaration stands the unit keeps the old session beside the declared one`() {
        val set = play(init(sid(7), at = 0, now = 0), start(sid(2), at = H, flagged = true)).set
        assertEquals(sid(2), set.declared)
        assertEquals(listOf(sid(7), sid(2)), unit(set))
    }

    @Test
    fun `a declaration that has confirmed is an ordinary session`() {
        val standing = play(start(sid(2), at = 0, flagged = true)).set
        val confirmed = play(Fx.opened(sid(2), now = H, fresh = true, sentAt = H), from = standing).set
        assertEquals(null, confirmed.declared)
        assertEquals(SessionState.LIVE, confirmed.stateOf(sid(2)))
        assertEquals(listOf(sid(2)), unit(confirmed))
    }

    @Test
    fun `a receive-only add after the anchor never displaces it, and a receive-only anchor stays`() {
        // S live; the peer's declaration D is heard as a loss (S goes receive-only); U, an unflagged init older than D,
        // is added receive-only by (e′).
        val set =
            play(
                init(sid(1), at = 0, now = 0),
                init(sid(5), at = 10 * H, now = 10 * H, flagged = true),
                init(sid(3), at = 5 * H, now = 11 * H),
            ).set
        assertEquals(SessionState.RECEIVE_ONLY, set.stateOf(sid(1)))
        assertEquals(SessionState.LIVE, set.stateOf(sid(5)))
        assertEquals(SessionState.RECEIVE_ONLY, set.stateOf(sid(3)))
        assertEquals(listOf(sid(1), sid(5)), unit(set))
    }

    @Test
    fun `an owed state loss leaves a unit of one`() {
        val wiped = SessionSet.step(PeerSessions.EMPTY, SessionEvent.Wiped(0), Fx.CTX).set
        assertEquals(emptyList<SessionId>(), unit(wiped))
        val set = play(init(sid(7), at = H, now = H), from = wiped).set
        assertEquals("the state loss is still owed", true, set.owesStateLoss)
        assertEquals(null, SessionSet.viewSession(set, Fx.CTX))
        assertEquals(listOf(sid(7)), unit(set))
    }

    /** Revision 114's unit of three, a test-only control: the anchor, the peer's last-sent session, the send session. */
    @Test
    fun `the unit of three is the anchor, the peer's last-sent session and the send session`() {
        val set =
            play(
                init(sid(1), at = 0, now = 0, kind = Kind.CLASSICAL),
                init(sid(5), at = H, now = H, kind = Kind.CLASSICAL),
                Fx.opened(sid(1), now = 2 * H, sentAt = 2 * H),
                Fx.opened(sid(5), now = 3 * H, sentAt = 3 * H),
                start(sid(2), at = 4 * H),
            ).set
        assertEquals(listOf(sid(1), sid(5), sid(2)), set.sessions.map { it.id })
        assertEquals(sid(2), SessionSet.viewSession(set, Fx.CTX))
        assertEquals(listOf(sid(1), sid(5), sid(2)), RelayUnits.THREE.unit(set, Fx.CTX))
        assertEquals("revision 104 has no middle member", listOf(sid(1), sid(2)), RelayUnits.REVISION_104.unit(set, Fx.CTX))
        assertEquals("revision 118 anchors on the last open", listOf(sid(5), sid(2)), unit(set))
    }

    @Test
    fun `the unit of three keeps each session once`() {
        val one = play(init(sid(7), at = 0, now = 0), Fx.opened(sid(7), now = H, sentAt = H)).set
        assertEquals(listOf(sid(7)), RelayUnits.THREE.unit(one, Fx.CTX))
        val noneSent = play(init(sid(7), at = 0, now = 0, kind = Kind.CLASSICAL), start(sid(2), at = H)).set
        assertEquals(
            "with no peer sentAt it is revision 104's",
            RelayUnits.REVISION_104.unit(noneSent, Fx.CTX),
            RelayUnits.THREE.unit(noneSent, Fx.CTX),
        )
    }

    /**
     * Revision 118: the anchor is the session a frame last opened under here, by this phone's open order. §13: a late first
     * open under an older session moves the anchor back to it.
     */
    @Test
    fun `the anchor follows the open order, and a late open under an older session moves it back`() {
        val both = play(init(sid(1), at = 0, now = 0, kind = Kind.CLASSICAL), init(sid(5), at = H, now = H, kind = Kind.CLASSICAL)).set
        assertEquals("no open yet: the oldest by add order", sid(1), unit(both).first())
        val newer = play(Fx.opened(sid(5), now = 2 * H), from = both).set
        assertEquals(1L, newer.openSeq)
        assertEquals(1L, newer.session(sid(5))?.lastOpenSeq)
        assertEquals(sid(5), unit(newer).first())
        val late = play(Fx.opened(sid(1), now = 3 * H), from = newer).set
        assertEquals(2L, late.session(sid(1))?.lastOpenSeq)
        assertEquals("the late open moves the anchor back", sid(1), unit(late).first())
    }

    /** Revision 118: a migrated previous root's drain takes no place in the open order, and the order starts null at entry. */
    @Test
    fun `a migrated previous roots drain is not counted in the open order`() {
        val migrated =
            SessionSet.migrate(
                listOf(
                    MigratedSession(rootTag = 9, kind = Kind.CLASSICAL, ours = false, pending = false, at = 0, expiresAt = null),
                    MigratedSession(rootTag = 8, kind = Kind.CLASSICAL, ours = true, pending = false, at = null, expiresAt = 40 * H),
                ),
                now = H,
            )
        assertEquals(null, migrated.openSeq)
        val drained = play(Fx.opened(SessionId.ofRootTag(8), now = 2 * H), from = migrated).set
        assertEquals(null, drained.openSeq)
        assertEquals(null, drained.session(SessionId.ofRootTag(8))?.lastOpenSeq)
        assertEquals(SessionId.ofRootTag(9), unit(drained).first())
    }

    /** A wipe takes the open order with the rest: it starts null again. */
    @Test
    fun `a wipe clears the open order`() {
        val opened = play(init(sid(7), at = 0, now = 0), Fx.opened(sid(7), now = H)).set
        assertEquals(1L, opened.openSeq)
        assertEquals(null, SessionSet.step(opened, SessionEvent.Wiped(2 * H), Fx.CTX).set.openSeq)
    }

    /**
     * Revision 123: the open of the frame by which (e′) added a session takes no place in the open order, so that session
     * doesn't take the anchor; the next open under it does.
     */
    @Test
    fun `an (e′) add's own open doesn't take the anchor, the next open under it does`() {
        val heard =
            play(
                init(sid(1), at = 0, now = 0),
                init(sid(5), at = 10 * H, now = 10 * H, flagged = true),
                Fx.opened(sid(5), now = 10 * H, carriedInit = true),
            ).set
        assertEquals(sid(5), unit(heard).first())
        val added = play(init(sid(3), at = 5 * H, now = 11 * H), Fx.opened(sid(3), now = 11 * H, carriedInit = true), from = heard).set
        assertEquals("(e′) added it receive-only", SessionState.RECEIVE_ONLY, added.stateOf(sid(3)))
        assertEquals("its adding open isn't counted", null, added.session(sid(3))?.lastOpenSeq)
        assertEquals(sid(5), unit(added).first())
        val next = play(Fx.opened(sid(3), now = 12 * H, carriedInit = true), from = added).set
        assertEquals(2L, next.session(sid(3))?.lastOpenSeq)
        assertEquals("the next open takes the anchor", sid(3), unit(next).first())
    }
}
