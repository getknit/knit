package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.opened
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §10: a §7 row becomes sessions named by their root tags; and the wipe that empties a set. */
class SessionSetMigrateTest {
    private fun row(
        tag: Long,
        ours: Boolean = false,
        pending: Boolean = false,
        at: Long? = 5,
        expiresAt: Long? = null,
    ) = MigratedSession(tag, Kind.POST_QUANTUM, ours, pending, at, expiresAt)

    @Test
    fun `a peer-started root is live, takes its establishedAt as its at, and arrives at the migration`() {
        val set = SessionSet.migrate(listOf(row(11, at = 500)), now = 9_000)
        val s = set.sessions.single()
        assertEquals(SessionId.ofRootTag(11), s.id)
        assertEquals(SessionState.LIVE, s.state)
        assertEquals(500L, s.initAt)
        assertEquals(9_000L, s.arrivedAt)
        assertEquals(11L, s.rootTag)
        assertTrue(s.migrated)
    }

    @Test
    fun `the newer of the row's two reset stamps carries the 6 h floor over`() {
        val now = 10 * Fx.H
        val sent = SessionSet.migrate(listOf(row(11)), now, lastUnreadableResetAt = Fx.H, lastResetSentAt = now - 30_000)
        assertEquals(now - 30_000, sent.lossDeclaredAt)
        val unreadable = SessionSet.migrate(listOf(row(11)), now, lastUnreadableResetAt = 9 * Fx.H, lastResetSentAt = Fx.H)
        assertEquals(9 * Fx.H, unreadable.lossDeclaredAt)
        assertNull(SessionSet.migrate(listOf(row(11)), now).lossDeclaredAt)
        // The carried floor holds a lock refusal, flagged or not (gate 1 left option (k) off), until 6 h after the reset.
        val refused = init(sid(8), at = 2, now = now + 2 * Fx.MIN, flagged = true, kind = Kind.CLASSICAL, locked = true)
        assertTrue(SessionSet.step(sent, refused, Fx.CTX).effects.none { it is SessionEffect.DeclareLoss })
        val unflagged = SessionSet.step(sent, refused.copy(flagged = false), Fx.CTX)
        assertTrue(unflagged.effects.none { it is SessionEffect.DeclareLoss })
        val reopened = SessionSet.step(sent, refused.copy(now = now - 30_000 + 6 * Fx.H), Fx.CTX)
        assertTrue(reopened.effects.contains(SessionEffect.DeclareLoss(LossCause.LOCK)))
    }

    /**
     * Revision 41: our own unconfirmed flagged §7 reset is the declared session, flagged and standing. The peer's plain
     * init then adds receive-only (§6's standing), and a fresh open under the declared session ends the standing as any
     * other does, with G2's re-seal. A plain pending init, or a flagged row that isn't ours and pending, declares nothing.
     */
    @Test
    fun `our pending flagged reset migrates as the declared session and its standing ends as any other`() {
        val reset = MigratedSession(Fx.tag(sid(2)), Kind.POST_QUANTUM, true, true, 5, null, Fx.PREKEYS, flagged = true)
        val set = SessionSet.migrate(listOf(reset), now = 9_000)
        val s = set.sessions.single()
        assertEquals(sid(2), set.declared)
        assertTrue(s.flagged)
        assertTrue(set.standing)
        assertTrue("no state loss unless the restore hold marks one", !set.stateLost)
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(set, Fx.CTX))

        val plain = SessionSet.step(set, init(sid(1), at = 6, now = 9_100), Fx.CTX)
        assertTrue(plain.effects.contains(SessionEffect.Added(sid(1), SessionState.RECEIVE_ONLY)))
        val confirmed = SessionSet.step(plain.set, opened(sid(2), now = 9_200, fresh = true), Fx.CTX)
        assertNull(confirmed.set.declared)
        assertTrue(confirmed.effects.contains(SessionEffect.Reseal))

        val lost = SessionSet.migrate(listOf(reset), now = 9_000, stateLost = true)
        assertTrue("a marked state loss joins its declared session", lost.stateLost && lost.declared == sid(2))
        assertNull(SessionSet.migrate(listOf(reset.copy(flagged = false)), now = 9_000).declared)
        assertNull(SessionSet.migrate(listOf(reset.copy(ours = false, pending = false)), now = 9_000).declared)
    }

    /**
     * Revision 53: our migrated own unconfirmed init takes the row's `at`, or the entry's time when it has none, so the
     * declaration a migrated flagged reset stands as is declared again (§6's 48 h retry) once 48 h pass from that `at`.
     */
    @Test
    fun `a migrated declaration retries 48 h after its at`() {
        val reset = MigratedSession(Fx.tag(sid(2)), Kind.POST_QUANTUM, true, true, null, null, Fx.PREKEYS, flagged = true)
        val set = SessionSet.migrate(listOf(reset), now = 9_000)
        assertEquals("the entry's time", 9_000L, set.sessions.single().initAt)
        val policy = SessionSetPolicy()
        val early = SessionSet.step(set, SessionEvent.Tick(9_000 + policy.standingRetryMs - 1), Fx.CTX)
        assertTrue(early.effects.none { it is SessionEffect.DeclareLoss })
        val due = SessionSet.step(set, SessionEvent.Tick(9_000 + policy.standingRetryMs), Fx.CTX)
        assertEquals(listOf(SessionEffect.DeclareLoss(LossCause.RETRY)), due.effects.filterIsInstance<SessionEffect.DeclareLoss>())
        assertEquals(
            "with an at, the row's",
            5L,
            SessionSet
                .migrate(listOf(reset.copy(at = 5)), now = 9_000)
                .sessions
                .single()
                .initAt,
        )
    }

    @Test
    fun `our confirmed root is live and our unconfirmed init is pending`() {
        val confirmed = SessionSet.migrate(listOf(row(11, ours = true, pending = false)), now = 0)
        assertEquals(SessionState.LIVE, confirmed.sessions.single().state)
        val pending = SessionSet.migrate(listOf(row(11, ours = true, pending = true)), now = 0)
        assertEquals(SessionState.PENDING, pending.sessions.single().state)
    }

    @Test
    fun `a pending migrated row without its prekeys is never a send candidate`() {
        val pending = SessionSet.migrate(listOf(row(11, ours = true, pending = true)), now = 0)
        assertEquals(SendChoice.Start, SessionSet.sendSession(pending, Fx.CTX))
        val named = SessionSet.migrate(listOf(row(11, ours = true, pending = true).copy(prekeys = Fx.PREKEYS)), now = 0)
        assertEquals(SendChoice.Seal(SessionId.ofRootTag(11)), SessionSet.sendSession(named, Fx.CTX))
    }

    @Test
    fun `the previous root is receive-only with no at, and one already expired isn't migrated`() {
        val set = SessionSet.migrate(listOf(row(11), row(12, at = null, expiresAt = 100)), now = 50)
        val prev = set.session(SessionId.ofRootTag(12))!!
        assertEquals(SessionState.RECEIVE_ONLY, prev.state)
        assertNull(prev.initAt)
        assertEquals(100L, prev.expiresAt)
        assertEquals(1, SessionSet.migrate(listOf(row(11), row(12, at = null, expiresAt = 50)), now = 50).sessions.size)
    }

    @Test
    fun `a migrated row keeps its alias where it still holds the ephemeral, and an init matches by it`() {
        val alias = Fx.alias(sid(4))
        val set = SessionSet.migrate(listOf(row(11).copy(alias = alias)), now = 0)
        assertEquals(alias, set.sessions.single().alias)
        val step = SessionSet.step(set, init(sid(4), at = 5, now = 1), Fx.CTX)
        assertEquals(listOf(SessionEffect.Refused(SessionId.ofRootTag(11), RefusalReason.HELD)), step.effects)
    }

    @Test
    fun `both sides of a migrated pair compute the same ids`() {
        val a = SessionSet.migrate(listOf(row(11, ours = true), row(12, at = null, expiresAt = 100)), now = 1)
        val b = SessionSet.migrate(listOf(row(11, ours = false), row(12, at = null, expiresAt = 100)), now = 7)
        assertEquals(a.sessions.map { it.id }.toSet(), b.sessions.map { it.id }.toSet())
    }

    @Test
    fun `a migrated peer root's at is the newest held init for section 6`() {
        val set = SessionSet.migrate(listOf(row(11, at = 500)), now = 0)
        val older = SessionSet.step(set, init(sid(8), at = 400, now = 10, flagged = true), Fx.CTX)
        assertEquals(SessionState.RECEIVE_ONLY, older.set.session(sid(8))!!.state)
        val newer = SessionSet.step(set, init(sid(8), at = 600, now = 10, flagged = true), Fx.CTX)
        assertEquals(SessionState.LIVE, newer.set.session(sid(8))!!.state)
    }

    @Test
    fun `what opened before entering keeps opening`() {
        val set = SessionSet.migrate(listOf(row(11), row(12, at = null, expiresAt = 100)), now = 0)
        val order = SessionSet.trialOrder(set, Fx.CTX)
        assertEquals(listOf(SessionId.ofRootTag(11), SessionId.ofRootTag(12)), order)
        val after = SessionSet.step(set, opened(SessionId.ofRootTag(12), now = 50), Fx.CTX).set
        assertEquals(2, after.sessions.size)
    }

    @Test
    fun `a wipe empties the set and its lists and stands (option w, law)`() {
        val full = SessionSet.migrate(listOf(row(11)), now = 0).copy(dropped = listOf(DroppedId(sid(1), 0)))
        val wiped = SessionSet.step(full, SessionEvent.Wiped(77), Fx.CTX).set
        assertEquals(PeerSessions.EMPTY.copy(stateLost = true), wiped)
    }
}
