package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.H
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.MIN
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.opened
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.play
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.start
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The session-set contract §11, revisions 127 and 131: which re-seals leave a refund pending ([PeerSessions.pendingRefund],
 * taken when the port starts a run). A heard loss and this phone's own confirmed declaration do; the lock's re-seal of a
 * refused flagged init and a flagged init that draws a re-seal without a loss don't, and neither does the 48 h retry, which
 * refunds through the declaration it confirms and emits no re-seal of its own.
 */
class SessionSetResealRefundTest {
    private fun step(
        set: PeerSessions,
        event: SessionEvent,
    ) = SessionSet.step(set, event, Fx.CTX)

    @Test
    fun `a heard loss refunds, naming the new session's root tag`() {
        val held = play(init(sid(1), at = 0, now = 0)).set
        val heard = step(held, init(sid(5), at = H, now = H, flagged = true))
        assertTrue(SessionEffect.LossHeard(sid(5)) in heard.effects)
        assertTrue(SessionEffect.Reseal in heard.effects)
        assertEquals("pending until a run starts", ResealRefund(lossSessionTag = tag(sid(5)), recordedAt = H), heard.set.pendingRefund)
    }

    /** Revision 163: the refund names the declared session, whose scope is the one place it frees. */
    @Test
    fun `our own confirmed declaration refunds, naming the declared session`() {
        val standing = play(init(sid(7), at = 0, now = 0), start(sid(2), at = H, flagged = true)).set
        val confirmed = step(standing, opened(sid(2), now = 2 * H, fresh = true, sentAt = 2 * H))
        assertTrue(SessionEffect.Confirmed(sid(2)) in confirmed.effects)
        assertTrue(SessionEffect.Reseal in confirmed.effects)
        assertEquals(ResealRefund(lossSessionTag = tag(sid(2)), recordedAt = 2 * H), confirmed.set.pendingRefund)
    }

    /**
     * Revision 163's shape: the 48 h retry declares a further session, and its confirmation names that one, not the session
     * the first declaration minted nor any other held one.
     */
    @Test
    fun `a retried declaration's confirmation names the retry's session`() {
        val standing = play(init(sid(7), at = 0, now = 0), start(sid(2), at = H, flagged = true)).set
        val due = step(standing, SessionEvent.Tick(50 * H))
        assertTrue(SessionEffect.DeclareLoss(LossCause.RETRY) in due.effects)
        val retried = step(due.set, start(sid(3), at = 50 * H, flagged = true))
        assertEquals("the retry's session stands", sid(3), retried.set.declared)
        val confirmed = step(retried.set, opened(sid(3), now = 51 * H, fresh = true, sentAt = 51 * H))
        assertTrue(SessionEffect.Confirmed(sid(3)) in confirmed.effects)
        assertEquals(ResealRefund(lossSessionTag = tag(sid(3)), recordedAt = 51 * H), confirmed.set.pendingRefund)
    }

    /** A frame under a session of ours that no declaration stands on confirms it and leaves no refund. */
    @Test
    fun `confirming an undeclared session of ours refunds nothing`() {
        val held = play(start(sid(2), at = 0)).set
        val confirmed = step(held, opened(sid(2), now = H, fresh = true, sentAt = H))
        assertTrue(SessionEffect.Confirmed(sid(2)) in confirmed.effects)
        assertNull(confirmed.set.pendingRefund)
    }

    @Test
    fun `the lock's re-seal of a refused flagged init refunds nothing`() {
        val held = play(init(sid(1), at = 0, now = 0, locked = true)).set
        val refused = step(held, init(sid(4), at = H, now = H, flagged = true, kind = Kind.CLASSICAL, locked = true))
        assertTrue(refused.effects.any { it is SessionEffect.Refused && it.reason == RefusalReason.LOCK })
        assertTrue("the lock re-seals", SessionEffect.Reseal in refused.effects)
        assertNull(refused.set.pendingRefund)
    }

    @Test
    fun `a flagged init that draws a re-seal without a loss refunds nothing`() {
        val held = play(init(sid(1), at = 10 * H, now = 10 * H)).set
        // Older than the held init, before the late window opens: overtaken, added receive-only, re-sealed, no loss.
        val overtaken = step(held, init(sid(5), at = 5 * H, now = 11 * H, flagged = true))
        assertFalse(overtaken.effects.any { it is SessionEffect.LossHeard })
        assertTrue(SessionEffect.Reseal in overtaken.effects)
        assertNull(overtaken.set.pendingRefund)
    }

    @Test
    fun `the 48 h retry declares and emits no re-seal of its own`() {
        val standing = play(init(sid(7), at = 0, now = 0), start(sid(2), at = H, flagged = true)).set
        val due = step(standing, SessionEvent.Tick(H + 49 * H))
        assertTrue(SessionEffect.DeclareLoss(LossCause.RETRY) in due.effects)
        assertFalse(SessionEffect.Reseal in due.effects)
        assertNull(due.set.pendingRefund)
    }

    @Test
    fun `a deferred loss's refund stays pending through the minute's end`() {
        val held = play(init(sid(1), at = 0, now = 0)).set
        val first = step(held, init(sid(5), at = H, now = H, flagged = true))
        assertEquals(ResealRefund(tag(sid(5)), H), first.set.pendingRefund)
        // A second loss inside the burst minute: applied, its re-seal deferred with its cause.
        val second = step(first.set, init(sid(8), at = 2 * H, now = H + 10_000, flagged = true))
        assertFalse(SessionEffect.Reseal in second.effects)
        // Revision 133: the replacement takes its own step's time.
        assertEquals(
            "the newer loss's cause replaces the older, stamped at its own step",
            ResealRefund(tag(sid(8)), H + 10_000),
            second.set.pendingRefund,
        )
        val due = step(second.set, SessionEvent.Tick(H + MIN + 10_001))
        assertTrue(SessionEffect.Reseal in due.effects)
        assertEquals("still pending: only a run's start takes it", ResealRefund(tag(sid(8)), H + 10_000), due.set.pendingRefund)
    }

    @Test
    fun `a deferred refund survives a re-seal that refunds nothing in the same minute`() {
        val held = play(init(sid(1), at = 0, now = 0, locked = true)).set
        val loss = step(held, init(sid(5), at = H, now = H, flagged = true, locked = true))
        val loss2 = step(loss.set, init(sid(9), at = 2 * H, now = H + 1_000, flagged = true, locked = true))
        val lock = step(loss2.set, init(sid(4), at = 3 * H, now = H + 2_000, flagged = true, kind = Kind.CLASSICAL, locked = true))
        assertEquals("the lock's request leaves the loss's cause", ResealRefund(tag(sid(9)), H + 1_000), lock.set.pendingRefund)
    }

    @Test
    fun `a refund-less re-seal emitted now leaves a pending refund in place`() {
        val held = play(init(sid(1), at = 0, now = 0, locked = true)).set
        val loss = step(held, init(sid(5), at = H, now = H, flagged = true, locked = true))
        // A minute later the lock's re-seal is emitted at once; the loss's refund still waits for its run.
        val lock = step(loss.set, init(sid(4), at = 3 * H, now = H + 2 * MIN, flagged = true, kind = Kind.CLASSICAL, locked = true))
        assertTrue(SessionEffect.Reseal in lock.effects)
        assertEquals(ResealRefund(tag(sid(5)), H), lock.set.pendingRefund)
    }

    @Test
    fun `a wipe drops a pending refund`() {
        val heard = step(play(init(sid(1), at = 0, now = 0)).set, init(sid(5), at = H, now = H, flagged = true)).set
        assertEquals(ResealRefund(tag(sid(5)), H), heard.pendingRefund)
        assertNull(step(heard, SessionEvent.Wiped(2 * H)).set.pendingRefund)
    }
}
