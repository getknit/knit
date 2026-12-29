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
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect.Reseal
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Tick
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Undecryptable
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Wiped
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState.LIVE
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState.RECEIVE_ONLY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Revision 4: (w) and the lock re-seal (law, no switch since revision 22), the age clock's newer-frame rule, a heard
 * loss clearing the heuristic and (b)'s stamp, (b)'s minimum stamp; the lock's standing gate and 6 h floor (revision 3,
 * every refusal again since gate 1 left option (k) off), which delays a declaration and never swallows it (revision
 * 26); and `standingRetryMs` (§6's retry, revision 5, always on since revision 22).
 */
class SessionSetCandidatesTest {
    @Test
    fun `option w (law) - a wipe stands with no declared session and adds re-served inits receive-only`() {
        val r = play(Wiped(0), init(sid(5), at = 1, now = 10))
        assertTrue(r.set.standing)
        assertNull(r.set.declared)
        assertEquals(RECEIVE_ONLY, r.set.stateOf(sid(5)))
    }

    @Test
    fun `option w (law) - the next flagged start joins the standing, and a fresh open under it ends it`() {
        val joined = play(Wiped(0), start(sid(9), at = 5, flagged = true))
        assertEquals(sid(9), joined.set.declared)
        assertTrue(joined.set.stateLost)
        val stillRo = SessionSet.step(joined.set, init(sid(5), at = 1, now = 6), Fx.CTX)
        assertEquals(RECEIVE_ONLY, stillRo.set.stateOf(sid(5)))
        val ended = SessionSet.step(joined.set, opened(sid(9), now = 7, fresh = true), Fx.CTX)
        assertFalse(ended.set.standing)
        assertEquals(LIVE, SessionSet.step(ended.set, init(sid(5), at = 1, now = 8), Fx.CTX).set.stateOf(sid(5)))
    }

    @Test
    fun `option w (law) - a start while it stands is flagged even unasked`() {
        val r = play(Wiped(0), start(sid(9), at = 5, flagged = false))
        assertEquals(sid(9), r.set.declared)
        assertTrue(r.set.session(sid(9))!!.flagged)
    }

    @Test
    fun `option w (law) - an owed state loss survives a heard loss, which is still added live, and sends start the owed init or wait`() {
        val r = play(Wiped(0), init(sid(8), at = 1, now = 10, flagged = true))
        assertEquals(LIVE, r.set.stateOf(sid(8)))
        assertTrue("revision 11: the owed state loss is the standing itself", r.set.owesStateLoss)
        // Sends: the heard loss's live session isn't used; a seal that can carry an init mints the owed init, else waits.
        assertEquals(SendChoice.Start, SessionSet.sendSession(r.set, Fx.CTX))
        assertEquals(SendChoice.NotSent, SessionSet.sendSession(r.set, Fx.CTX, carriesInit = false))
        assertEquals(SendChoice.Wait, SessionSet.sendSession(r.set, Fx.CTX.copy(readyPq = false)))
        // A second heard loss is added live too, not receive-only by the surviving standing; an ordinary add still is.
        val second = SessionSet.step(r.set, init(sid(9), at = 2, now = 20, flagged = true), Fx.CTX)
        assertEquals(LIVE, second.set.stateOf(sid(9)))
        assertEquals(RECEIVE_ONLY, second.set.stateOf(sid(8)))
        assertTrue(second.set.owesStateLoss)
        assertEquals(RECEIVE_ONLY, SessionSet.step(second.set, init(sid(7), at = 3, now = 30), Fx.CTX).set.stateOf(sid(7)))
        // Nothing else declares meanwhile: the heuristic, with the floor a wipe left open, counts nothing.
        val frames = (1L..5L).map { Undecryptable(it, listOf(TrialOutcome.NO_SESSION), null, 40 + it) }
        val counted = play(*frames.toTypedArray(), from = second.set)
        assertFalse(counted.effects.any { it is DeclareLoss })
        assertTrue(counted.set.undecryptable.isEmpty())
        // Minting the owed init joins the standing.
        val minted = SessionSet.step(counted.set, start(sid(10), at = 50, flagged = true), Fx.CTX).set
        assertEquals(sid(10), minted.declared)
        assertTrue(minted.stateLost)
        assertFalse(minted.owesStateLoss)
    }

    @Test
    fun `option w (law) - once the owed init is minted, a heard loss ends the standing`() {
        val r = play(Wiped(0), start(sid(9), at = 5, flagged = true), init(sid(8), at = 6, now = 10, flagged = true))
        assertEquals(LIVE, r.set.stateOf(sid(8)))
        assertFalse(r.set.standing)
        assertFalse(r.set.stateLost)
    }

    @Test
    fun `option w (law) - migrate with stateLost starts the same standing, and only with it`() {
        val rows = listOf(MigratedSession(11, Kind.POST_QUANTUM, false, false, 5, null))
        assertTrue(SessionSet.migrate(rows, now = 0, stateLost = true).standing)
        assertFalse(SessionSet.migrate(rows, now = 0).standing)
    }

    @Test
    fun `lock re-seal - a flagged classical init the lock refuses still re-seals, retiring and adding nothing`() {
        val p = SessionSetPolicy()
        val held = play(init(sid(5), at = 1, now = 0), policy = p).set
        val flagged = init(sid(8), at = 2, now = 10, flagged = true, kind = Kind.CLASSICAL, locked = true)
        val on = SessionSet.step(held, flagged, Fx.CTX, p)
        val refusedAndCounted = listOf(SessionEffect.Refused(sid(8), RefusalReason.LOCK), DeclareLoss(LossCause.LOCK))
        assertEquals(refusedAndCounted + Reseal, on.effects)
        assertEquals(held.sessions, on.set.sessions)
        val second = SessionSet.step(on.set, flagged.copy(alias = Fx.alias(sid(9)), rootTag = Fx.tag(sid(9)), now = 20), Fx.CTX, p)
        assertFalse("the burst bound holds", Reseal in second.effects)
        assertTrue(second.set.resealDeferred)
        val unflagged = SessionSet.step(held, flagged.copy(flagged = false), Fx.CTX, p)
        assertFalse(Reseal in unflagged.effects)
    }

    @Test
    fun `the age clock starts only on a frame newer than any the peer sent under the session`() {
        // 3 and 7 live; the peer's frame under 7 was sent at 500. We send under 3.
        val base =
            play(
                init(sid(3), at = 1, now = 0),
                init(sid(7), at = 2, now = 0),
                opened(sid(7), now = 1, sentAt = 500),
            ).set
        val reServed = SessionSet.step(base, opened(sid(3), now = H, sentAt = 400), Fx.CTX).set
        assertNull("an old frame arriving late starts nothing", reServed.session(sid(7))!!.agingSince)
        val noStamp = SessionSet.step(base, opened(sid(3), now = H), Fx.CTX).set
        assertNull("a frame with no sentAt can't show it is newer", noStamp.session(sid(7))!!.agingSince)
        val newer = SessionSet.step(base, opened(sid(3), now = H, sentAt = 600), Fx.CTX).set
        assertEquals(H, newer.session(sid(7))!!.agingSince)
        assertEquals(500L, newer.session(sid(7))!!.lastPeerSentAt)
        assertEquals(600L, newer.session(sid(3))!!.lastPeerSentAt)
    }

    @Test
    fun `with nothing opened under a session yet, arrival order alone starts its clock`() {
        val base = play(init(sid(3), at = 1, now = 0), init(sid(7), at = 2, now = 0)).set
        val r = SessionSet.step(base, opened(sid(3), now = H, sentAt = -999), Fx.CTX).set
        assertEquals(H, r.session(sid(7))!!.agingSince)
    }

    @Test
    fun `the newest peer sentAt never moves back`() {
        val r = play(init(sid(3), at = 1, now = 0), opened(sid(3), now = 1, sentAt = 500), opened(sid(3), now = 2, sentAt = 100))
        assertEquals(500L, r.set.session(sid(3))!!.lastPeerSentAt)
    }

    @Test
    fun `lock re-seal - re-seals and counts once per refused init id, and a caller's DowngradeRefused for it is a no-op`() {
        val held = play(init(sid(5), at = 1, now = 0)).set
        val refused = init(sid(8), at = 2, now = 10, flagged = true, kind = Kind.CLASSICAL, locked = true)
        val first = SessionSet.step(held, refused, Fx.CTX)
        assertTrue(Reseal in first.effects)
        // The same init on a frame two minutes later: past the burst bound, but already counted.
        val again = SessionSet.step(first.set, refused.copy(now = 2 * MIN), Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.LOCK)), again.effects)
        assertFalse(again.set.resealDeferred)
        val byCaller = SessionSet.step(first.set, SessionEvent.DowngradeRefused(5, now = 11, id = sid(8)), Fx.CTX)
        assertEquals(first.set, byCaller.set)
        assertTrue(byCaller.effects.isEmpty())
        // Revision 30: the caller's event carries the flag, and the re-seal already ran for this id.
        val flaggedByCaller = SessionSet.step(first.set, SessionEvent.DowngradeRefused(5, now = 11, id = sid(8), flagged = true), Fx.CTX)
        assertEquals(first.set, flaggedByCaller.set)
        // Revision 31: a restart keeps the lock's records, so a copy after it neither declares nor re-seals.
        val restarted = SessionSet.step(first.set, SessionEvent.Restarted(12), Fx.CTX).set
        assertEquals(first.set, restarted)
        val afterRestart = SessionSet.step(restarted, refused.copy(now = 7 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.LOCK)), afterRestart.effects)
    }

    @Test
    fun `lock re-seal - a caller's flagged DowngradeRefused re-seals once per init id, shared with the init path`() {
        val held = play(init(sid(5), at = 1, now = 0)).set
        val byCaller = SessionSet.step(held, SessionEvent.DowngradeRefused(5, now = 10, id = sid(8), flagged = true), Fx.CTX)
        assertEquals(listOf(DeclareLoss(LossCause.LOCK), Reseal), byCaller.effects)
        assertEquals(listOf(sid(8)), byCaller.set.lockResealedIds.map { it.id })
        // The init itself on a frame after the burst bound: recorded and re-sealed already, so only the refusal.
        val init = init(sid(8), at = 2, now = 2 * MIN, flagged = true, kind = Kind.CLASSICAL, locked = true)
        val viaInit = SessionSet.step(byCaller.set, init, Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.LOCK)), viaInit.effects)
        // Unflagged, the caller's event declares and re-seals nothing; a frame with no init never re-seals.
        val plain = SessionSet.step(held, SessionEvent.DowngradeRefused(5, now = 10, id = sid(8)), Fx.CTX)
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.LOCK)), plain.effects)
        val noInit = SessionSet.step(held, SessionEvent.DowngradeRefused(5, now = 10, flagged = true), Fx.CTX)
        assertFalse(Reseal in noInit.effects)
    }

    @Test
    fun `an owed declaration - a start while it is owed is that declaration, flagged, and clears the debt`() {
        val owed = PeerSessions(lossDeclaredAt = 0, owedDeclaration = LossCause.LOCK)
        val started = SessionSet.step(owed, start(sid(9), at = H), Fx.CTX)
        assertTrue("revision 30: flagged though started unflagged", started.set.session(sid(9))!!.flagged)
        assertEquals(sid(9), started.set.declared)
        assertNull(started.set.owedDeclaration)
        assertEquals("revision 29: the mint stamps the floor again", H, started.set.lossDeclaredAt)
    }

    @Test
    fun `an owed declaration - a ready phone starts it whatever is live, and an unready one seals as before`() {
        val live = play(init(sid(5), at = 1, now = 0)).set
        val owed = live.copy(lossDeclaredAt = 0, owedDeclaration = LossCause.UNDECRYPTABLE)
        assertEquals(SendChoice.Seal(sid(5)), SessionSet.sendSession(live, Fx.CTX))
        assertEquals(SendChoice.Start, SessionSet.sendSession(owed, Fx.CTX))
        assertEquals("a frame that can't carry an init", SendChoice.Seal(sid(5)), SessionSet.sendSession(owed, Fx.CTX, carriesInit = false))
        val unready = Fx.CTX.copy(readyPq = false)
        assertEquals(SendChoice.Seal(sid(5)), SessionSet.sendSession(owed, unready))
        assertEquals(SendChoice.Wait, SessionSet.sendSession(PeerSessions(owedDeclaration = LossCause.LOCK), unready))
        assertEquals("§4's order is unchanged", SessionSet.trialOrder(live, Fx.CTX), SessionSet.trialOrder(owed, Fx.CTX))
    }

    @Test
    fun `a state-loss standing with no declared session seals under nothing - it starts when ready, else waits`() {
        val rows = listOf(MigratedSession(11, Kind.POST_QUANTUM, ours = false, pending = false, at = 5, expiresAt = null))
        val set = SessionSet.migrate(rows, now = 0, stateLost = true)
        assertEquals(SessionState.LIVE, set.stateOf(SessionId.ofRootTag(11)))
        assertEquals(SendChoice.Wait, SessionSet.sendSession(set, Fx.CTX.copy(readyPq = false)))
        assertEquals(SendChoice.Start, SessionSet.sendSession(set, Fx.CTX))
        val joined = SessionSet.step(set, start(sid(9), at = 1), Fx.CTX).set
        assertEquals(sid(9), joined.declared)
        assertEquals(SendChoice.Seal(sid(9)), SessionSet.sendSession(joined, Fx.CTX))
    }

    @Test
    fun `a frame under a migrated previous root starts no age clock`() {
        val rows =
            listOf(
                MigratedSession(11, Kind.POST_QUANTUM, ours = false, pending = false, at = 5, expiresAt = null),
                MigratedSession(12, Kind.POST_QUANTUM, ours = false, pending = false, at = null, expiresAt = 40 * H),
            )
        // sid(5) is live and the send session (its bytes sort first); root 11 is live beside it.
        val set = SessionSet.step(SessionSet.migrate(rows, now = 0), init(sid(5), at = 6, now = 0), Fx.CTX).set
        val root11 = SessionId.ofRootTag(11)
        val drain = SessionSet.step(set, opened(SessionId.ofRootTag(12), now = H), Fx.CTX).set
        assertNull(drain.session(root11)!!.agingSince)
        val current = SessionSet.step(set, opened(sid(5), now = H), Fx.CTX).set
        assertEquals(H, current.session(root11)!!.agingSince)
    }

    @Test
    fun `standingRetryMs never retries in the step that confirms or ends the declaration`() {
        val p = SessionSetPolicy(standingRetryMs = 8 * H)
        val standing = play(start(sid(9), at = 0, flagged = true), policy = p).set
        val confirming = SessionSet.step(standing, opened(sid(9), now = 9 * H, fresh = true), Fx.CTX, p)
        assertFalse(confirming.effects.any { it is DeclareLoss })
        val heard = SessionSet.step(standing, init(sid(8), at = 1, now = 9 * H, flagged = true), Fx.CTX, p)
        assertFalse(heard.effects.any { it is DeclareLoss })
        assertTrue(SessionSet.step(standing, Tick(9 * H), Fx.CTX, p).effects.any { it is DeclareLoss })
    }

    @Test
    fun `a dropped session keeps its alias, so a re-served init matches it by alias`() {
        val set = play(init(sid(3), at = 1, now = 0), init(sid(7), at = 2, now = 0), opened(sid(3), now = H)).set
        val aged = SessionSet.step(set, Tick(49 * H), Fx.CTX).set
        assertEquals(DroppedId(sid(7), 49 * H, DropReason.AGE, Fx.alias(sid(7))), aged.dropped.single())
        // The same ephemeral on a re-served frame whose root the engine didn't derive the same way.
        val again = SessionSet.step(aged, init(sid(7), at = 2, now = 50 * H, rootTag = Fx.tag(sid(9))), Fx.CTX)
        assertEquals(listOf(SessionEffect.Refused(sid(9), RefusalReason.DROPPED)), again.effects)
    }

    @Test
    fun `a flagged refused classical init inside the 6 h floor declares nothing and isn't recorded, but re-seals once`() {
        // Our last declaration was an hour ago, so the 6 h floor is closed; peer 5 is held. The run its live add armed
        // (revision 167) is let go: this case is about the lock's own run.
        val floored = play(init(sid(5), at = 1, now = 0)).set.copy(lossDeclaredAt = 0, resealDueAt = null)
        val refused = lockRefused(8, now = H)
        val held = SessionSet.step(floored, refused, Fx.CTX)
        assertEquals(listOf(SessionEffect.Refused(sid(8), RefusalReason.LOCK), Reseal), held.effects)
        assertEquals("the floor keeps its stamp", 0L, held.set.lossDeclaredAt)
        assertTrue("revision 26: no declaration covers it, so it isn't recorded", held.set.lockRefusedIds.isEmpty())
        // Revision 17's D3: a later copy past the burst bound, still inside the floor, neither declares nor re-seals.
        val copy = SessionSet.step(held.set, refused.copy(now = 2 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.LOCK)), copy.effects)
        // Revision 26: the same init on a frame after the floor declares; the floor delayed it and didn't swallow it.
        val reopened = SessionSet.step(copy.set, refused.copy(now = 6 * H), Fx.CTX)
        assertEquals(listOf(SessionEffect.Refused(sid(8), RefusalReason.LOCK), DeclareLoss(LossCause.LOCK)), reopened.effects)
        assertEquals(6 * H, reopened.set.lossDeclaredAt)
        assertEquals(listOf(sid(8)), reopened.set.lockRefusedIds.map { it.id })
        // A late copy after that declaration is a no-op, with no second re-seal, even once the floor is open again.
        val late = SessionSet.step(reopened.set, refused.copy(now = 13 * H), Fx.CTX)
        assertEquals(listOf<SessionEffect>(SessionEffect.Refused(sid(8), RefusalReason.LOCK)), late.effects)
        assertFalse(late.set.resealDeferred)
        // A caller's DowngradeRefused naming it is a no-op too; one naming a floor-held init records nothing.
        val byCaller = SessionSet.step(reopened.set, SessionEvent.DowngradeRefused(4, now = 13 * H, id = sid(8)), Fx.CTX)
        assertEquals(reopened.set, byCaller.set)
        assertTrue(byCaller.effects.isEmpty())
        val callerFloored = SessionSet.step(held.set, SessionEvent.DowngradeRefused(4, now = 2 * H, id = sid(8)), Fx.CTX)
        assertTrue(callerFloored.effects.isEmpty())
        assertTrue(callerFloored.set.lockRefusedIds.isEmpty())
        // Once the floor reopens, a newly refused init declares too.
        val other = SessionSet.step(held.set, lockRefused(9, now = 6 * H), Fx.CTX)
        assertTrue(other.effects.contains(DeclareLoss(LossCause.LOCK)))
    }

    /** A peer flagged classical init the lock refuses. */
    private fun lockRefused(
        n: Int,
        now: Long,
        flagged: Boolean = true,
    ) = init(sid(n), at = 2, now = now, flagged = flagged, kind = Kind.CLASSICAL, locked = true)

    @Test
    fun `while our declaration stands, no lock refusal declares, flagged or not, even with the floor open`() {
        val standing = play(init(sid(5), at = 1, now = 0), start(sid(6), at = 0, flagged = true)).set
        val unflagged = SessionSet.step(standing, lockRefused(8, now = 7 * H, flagged = false), Fx.CTX)
        assertFalse(unflagged.effects.any { it is DeclareLoss })
        val frame = SessionSet.step(standing, SessionEvent.DowngradeRefused(frameId = 3, now = 7 * H), Fx.CTX)
        assertFalse(frame.effects.any { it is DeclareLoss })
        // Revision 3's gate holds for a flagged refusal too: gate 1 left option (k) off. It still re-seals.
        val flagged = SessionSet.step(standing, lockRefused(8, now = 7 * H), Fx.CTX)
        assertFalse(flagged.effects.any { it is DeclareLoss })
        assertTrue(Reseal in flagged.effects)
        // Revision 26: the standing covers it, so it is recorded, and declares nothing after the standing ends.
        assertEquals(listOf(sid(8)), flagged.set.lockRefusedIds.map { it.id })
        val confirmed = SessionSet.step(flagged.set, opened(sid(6), now = 7 * H + 1, fresh = true), Fx.CTX)
        assertFalse(confirmed.set.standing)
        // (The confirmation's G2 re-seal fell inside the lock re-seal's minute, so the sweep emits it first.)
        val after = SessionSet.step(confirmed.set, lockRefused(8, now = 8 * H), Fx.CTX)
        assertEquals(listOf(Reseal, SessionEffect.Refused(sid(8), RefusalReason.LOCK)), after.effects)
    }

    @Test
    fun `a heard loss restarts the heuristic's count`() {
        val counted =
            play(
                init(sid(5), at = 1, now = 0),
                Undecryptable(1, listOf(TrialOutcome.NO_SESSION), null, 1),
                Undecryptable(2, listOf(TrialOutcome.NO_SESSION), null, 2),
            )
        assertEquals(2, counted.set.undecryptable.size)
        val heard = SessionSet.step(counted.set, init(sid(8), at = 2, now = 3, flagged = true), Fx.CTX)
        assertTrue(heard.set.undecryptable.isEmpty())
    }

    @Test
    fun `option b's stamp is the smallest sentAt opened while the declaration stands, cleared by a heard loss`() {
        val r =
            play(
                start(sid(9), at = 0, flagged = true),
                opened(sid(9), now = 1, sentAt = 500),
                opened(sid(9), now = 2, sentAt = 300),
                opened(sid(9), now = 3, sentAt = 400),
            )
        assertEquals(300L, r.set.declaredSentAt)
        val confirmed = SessionSet.step(r.set, opened(sid(9), now = 4, fresh = true, sentAt = 100), Fx.CTX).set
        assertEquals(100L, confirmed.declaredSentAt)
        val after = SessionSet.step(confirmed, opened(sid(9), now = 5, sentAt = 50), Fx.CTX).set
        assertEquals("no longer standing, no longer recorded", 100L, after.declaredSentAt)
        // A loss newer than the stamp, so (b) doesn't hold it back.
        val heard = SessionSet.step(r.set, init(sid(8), at = 1_000, now = 6, flagged = true), Fx.CTX).set
        assertNull(heard.declaredSentAt)
    }

    @Test
    fun `standingRetryMs - an unconfirmed declaration declares again, under the floor, once per interval and never while owed`() {
        val p = SessionSetPolicy(standingRetryMs = 8 * H)
        val standing = play(start(sid(9), at = 0, flagged = true), policy = p).set
        assertFalse(SessionSet.step(standing, Tick(8 * H - 1), Fx.CTX, p).effects.any { it is DeclareLoss })
        val due = SessionSet.step(standing, Tick(8 * H), Fx.CTX, p)
        assertEquals(listOf<SessionEffect>(DeclareLoss(LossCause.RETRY)), due.effects)
        assertEquals(8 * H, due.set.lossDeclaredAt)
        // The caller couldn't mint: the retry is owed, and revision 32 emits nothing again while it is, past the interval too.
        assertFalse(SessionSet.step(due.set, Tick(16 * H), Fx.CTX, p).effects.any { it is DeclareLoss })
        // Minted at 10 h, the new declaration retries an interval after its own start.
        val minted = SessionSet.step(due.set, start(sid(10), at = 10 * H), Fx.CTX, p).set
        assertEquals(sid(10), minted.declared)
        assertFalse(SessionSet.step(minted, Tick(18 * H - 1), Fx.CTX, p).effects.any { it is DeclareLoss })
        assertTrue(SessionSet.step(minted, Tick(18 * H), Fx.CTX, p).effects.contains(DeclareLoss(LossCause.RETRY)))
        // Any timed event runs it, and a confirmed declaration never retries.
        assertTrue(SessionSet.step(standing, init(sid(5), 1, now = 9 * H), Fx.CTX, p).effects.any { it is DeclareLoss })
        val confirmed = SessionSet.step(standing, opened(sid(9), now = 1, fresh = true), Fx.CTX, p).set
        assertFalse(SessionSet.step(confirmed, Tick(30 * H), Fx.CTX, p).effects.any { it is DeclareLoss })
        // At 48 h by default, and always on (revision 22).
        assertFalse(SessionSet.step(standing, Tick(48 * H - 1), Fx.CTX).effects.any { it is DeclareLoss })
        assertTrue(SessionSet.step(standing, Tick(48 * H), Fx.CTX).effects.contains(DeclareLoss(LossCause.RETRY)))
    }

    @Test
    fun `a confirmed declaration re-seals our own 48 h under the burst bound`() {
        val standing = play(start(sid(9), at = 0, flagged = true)).set
        val confirmed = SessionSet.step(standing, opened(sid(9), now = 10, fresh = true), Fx.CTX)
        assertEquals(listOf(SessionEffect.Confirmed(sid(9)), Reseal), confirmed.effects)
        val bounded = SessionSet.step(standing.copy(resealAt = 0), opened(sid(9), now = 10, fresh = true), Fx.CTX)
        assertFalse(Reseal in bounded.effects)
        assertTrue(bounded.set.resealDeferred)
        // Confirming a pending session that isn't the declared one re-seals nothing.
        val plain = play(start(sid(2), at = 0), opened(sid(2), now = 10, fresh = true))
        assertFalse(Reseal in plain.effects)
    }

    @Test
    fun `an owed state-loss declaration is still declared after a heard loss, which leaves it standing`() {
        val owed = play(Wiped(0), init(sid(8), at = 1, now = 10, flagged = true)).set
        assertTrue("revision 11: the heard loss doesn't end an owed state loss", owed.owesStateLoss)
        val declared = SessionSet.step(owed, start(sid(9), at = 20, flagged = true), Fx.CTX)
        assertEquals(sid(9), declared.set.declared)
        assertEquals(20L, declared.set.lossDeclaredAt)
        assertEquals(RECEIVE_ONLY, declared.set.stateOf(sid(8)))
        assertEquals(SendChoice.Seal(sid(9)), SessionSet.sendSession(declared.set, Fx.CTX))
    }

    @Test
    fun `the in-memory lock lists keep the newest 32 each`() {
        var set = PeerSessions.EMPTY.copy(declared = sid(1))
        for (n in 0 until 40) {
            set = SessionSet.step(set, SessionEvent.DowngradeRefused(n.toLong(), now = n.toLong()), Fx.CTX).set
            set = SessionSet.step(set, init(sid(100 + n), 1, n.toLong(), kind = Kind.CLASSICAL, locked = true), Fx.CTX).set
        }
        assertEquals(32, set.lockRefusals.size)
        assertEquals(8L, set.lockRefusals.first().frameId)
        assertEquals(32, set.lockRefusedIds.size)
        assertEquals(sid(108), set.lockRefusedIds.first().id)
    }

    @Test
    fun `standingRetryMs - the 6 h floor holds a shorter interval back`() {
        val p = SessionSetPolicy(standingRetryMs = H)
        val standing = play(start(sid(9), at = 0, flagged = true), policy = p).set
        assertFalse(SessionSet.step(standing, Tick(6 * H - 1), Fx.CTX, p).effects.any { it is DeclareLoss })
        assertTrue(SessionSet.step(standing, Tick(6 * H), Fx.CTX, p).effects.any { it is DeclareLoss })
    }
}
