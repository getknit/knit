package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.Fx.init
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.opened
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.play
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.sid
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.start
import app.getknit.knit.mesh.crypto.ratchet.set.Fx.stateOf
import app.getknit.knit.mesh.crypto.ratchet.set.TrialOutcome.AEAD_FAIL
import app.getknit.knit.mesh.crypto.ratchet.set.TrialOutcome.BAD_HEADER
import app.getknit.knit.mesh.crypto.ratchet.set.TrialOutcome.CONSUMED
import app.getknit.knit.mesh.crypto.ratchet.set.TrialOutcome.EPOCH_GONE
import app.getknit.knit.mesh.crypto.ratchet.set.TrialOutcome.NO_SESSION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §4 (opening, the trial order and its combination) and §5 (the send session, the upgrade, §1's wait). */
class SessionSetSendTest {
    private val notReady = Fx.CTX.copy(readyPq = false)

    @Test
    fun `post-quantum before classical, then live before pending, then the smallest id`() {
        val pqPendingVsClassicalLive = play(init(sid(1), 1, 1, kind = Kind.CLASSICAL), start(sid(9), 2)).set
        assertEquals(SendChoice.Seal(sid(9)), SessionSet.sendSession(pqPendingVsClassicalLive, Fx.CTX))
        val liveVsPending = play(start(sid(1), 1), init(sid(9), 2, 2)).set
        assertEquals(SendChoice.Seal(sid(9)), SessionSet.sendSession(liveVsPending, Fx.CTX))
        val twoLive = play(init(sid(7), 1, 1), init(sid(3), 2, 2)).set
        assertEquals(SendChoice.Seal(sid(3)), SessionSet.sendSession(twoLive, Fx.CTX))
    }

    @Test
    fun `a pending session is a candidate only while its init names the peer's current prekeys`() {
        val set = play(start(sid(2), 1)).set
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(set, Fx.CTX))
        val spkRotated = Fx.CTX.copy(peerSpk = 2)
        assertEquals(SendChoice.Start, SessionSet.sendSession(set, spkRotated))
        val kemRotated = Fx.CTX.copy(peerKem = 2)
        assertEquals(SendChoice.Start, SessionSet.sendSession(set, kemRotated))
    }

    /**
     * Revision 168 (§6): a re-send declares first exactly when its choice is a start the core would flag — our declaration
     * standing with no candidate left (the peer's prekeys moved), or one owed — never for an unflagged start, a seal under
     * a candidate, a wait, or a frame that can't carry an init.
     */
    @Test
    fun `a re-send declares first exactly when its start would be flagged`() {
        val standing = play(start(sid(2), 1, flagged = true)).set
        assertTrue(standing.standing)
        assertEquals("the declared session is still a candidate", false, SessionSet.declaresFirst(standing, Fx.CTX))
        val moved = Fx.CTX.copy(peerSpk = 2)
        // Revision 175: the peer's new prekeys leave the standing's session the candidate, so nothing starts.
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(standing, moved))
        assertEquals("a standing's session stays the candidate", false, SessionSet.declaresFirst(standing, moved))
        // Revision 175 as amended: the upgrade replacing a classical declaration is a flagged start.
        val classical = play(start(sid(4), 1, flagged = true, kind = Kind.CLASSICAL, prekeys = Prekeys(1, null))).set
        assertEquals(SendChoice.Start, SessionSet.sendSession(classical, Fx.CTX))
        assertEquals("the upgrade replacing a classical declaration", true, SessionSet.declaresFirst(classical, Fx.CTX))
        assertEquals("no init on this frame", false, SessionSet.declaresFirst(classical, Fx.CTX, carriesInit = false))
        assertEquals("not ready: it seals under the classical declaration", false, SessionSet.declaresFirst(classical, notReady))

        val owed = play(init(sid(3), 1, 1)).set.copy(owedDeclaration = LossCause.UNDECRYPTABLE)
        assertEquals("an owed declaration", true, SessionSet.declaresFirst(owed, Fx.CTX))
        assertEquals("not ready: it seals under the live session", false, SessionSet.declaresFirst(owed, notReady))

        val unflagged = play(start(sid(2), 1)).set
        assertEquals(SendChoice.Start, SessionSet.sendSession(unflagged, moved))
        assertEquals("an unflagged start stands", false, SessionSet.declaresFirst(unflagged, moved))
        val upgrade = play(init(sid(1), 1, 1, kind = Kind.CLASSICAL)).set
        assertEquals("the upgrade is unflagged", false, SessionSet.declaresFirst(upgrade, Fx.CTX))
    }

    /**
     * The session-set contract's revisions 189 and 190: a lock's debt the group-only budget holds back
     * ([SendContext.lockDebtMints] false) starts nothing and flags nothing: no flagged start, no declare-first, and the
     * upgrade's own start (only a classical session held) still goes, unflagged, with the debt left owed. Any other debt
     * mints whatever the budget.
     */
    @Test
    fun `a lock's debt the budget holds back starts and flags nothing`() {
        val held = Fx.CTX.copy(lockDebtMints = false)
        val live = play(init(sid(3), 1, 1)).set.copy(owedDeclaration = LossCause.LOCK)
        assertEquals("a free token: the debt starts", SendChoice.Start, SessionSet.sendSession(live, Fx.CTX))
        assertTrue(LossRules.startsFlagged(live, flagged = false, Fx.CTX))
        assertTrue(SessionSet.declaresFirst(live, Fx.CTX))
        assertEquals("held: it seals under the live session", SendChoice.Seal(sid(3)), SessionSet.sendSession(live, held))
        assertFalse("no flagged start", LossRules.startsFlagged(live, flagged = false, held))
        assertFalse("no declare-first", SessionSet.declaresFirst(live, held))

        val classical = play(init(sid(1), 1, 1, kind = Kind.CLASSICAL)).set.copy(owedDeclaration = LossCause.LOCK)
        assertEquals("the upgrade still starts", SendChoice.Start, SessionSet.sendSession(classical, held))
        assertFalse("unflagged", LossRules.startsFlagged(classical, flagged = false, held))
        assertFalse(SessionSet.declaresFirst(classical, held))
        val upgraded = play(start(sid(9), 2), from = classical, ctx = held).set
        assertEquals("the upgrade's session is unflagged", false, upgraded.session(sid(9))?.flagged)
        assertEquals("and the debt stays owed", LossCause.LOCK, upgraded.owedDeclaration)

        val other = live.copy(owedDeclaration = LossCause.UNDECRYPTABLE)
        assertEquals("another debt starts whatever the budget", SendChoice.Start, SessionSet.sendSession(other, held))
        assertTrue(SessionSet.declaresFirst(other, held))
    }

    /**
     * The review of revision 189's build: only a flagged start on a set that owes the lock's debt, with nothing standing,
     * under a free token, is the lock's own mint ([LockRules.mintsLockDebt]), the one a group-only token pays for. A
     * standing — a state loss's or a declared session's — covers the debt for free; a held debt isn't minted; another debt
     * draws nothing.
     */
    @Test
    fun `only the lock's own debt under a free token is the lock's mint`() {
        val owed = play(init(sid(3), 1, 1)).set.copy(owedDeclaration = LossCause.LOCK)
        assertTrue(LockRules.mintsLockDebt(owed, Fx.CTX))
        assertFalse("the budget holds it", LockRules.mintsLockDebt(owed, Fx.CTX.copy(lockDebtMints = false)))
        assertFalse("a state loss's standing covers it", LockRules.mintsLockDebt(owed.copy(stateLost = true), Fx.CTX))
        assertFalse("a standing declaration covers it", LockRules.mintsLockDebt(owed.copy(declared = sid(3)), Fx.CTX))
        assertFalse("another debt", LockRules.mintsLockDebt(owed.copy(owedDeclaration = LossCause.UNDECRYPTABLE), Fx.CTX))
    }

    @Test
    fun `a classical pending session ignores the KEM prekey`() {
        val set = play(start(sid(2), 1, kind = Kind.CLASSICAL, prekeys = Prekeys(1, null))).set
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(set, notReady.copy(peerKem = 5)))
    }

    @Test
    fun `the upgrade starts a v4 session at the next seal while only classical sessions are candidates`() {
        val set = play(init(sid(1), 1, 1, kind = Kind.CLASSICAL)).set
        assertEquals(SendChoice.Start, SessionSet.sendSession(set, Fx.CTX))
        assertEquals(SendChoice.Seal(sid(1)), SessionSet.sendSession(set, Fx.CTX, carriesInit = false))
        assertEquals(SendChoice.Seal(sid(1)), SessionSet.sendSession(set, notReady))
    }

    /**
     * Revision 49: a frame that can't carry an init goes under the first live session in §5's order, never our own pending
     * one, which the peer can't open without its init; with none live it waits. A frame that can carry one still seals
     * under the pending session, and [SessionSet.viewSession] (the bridge's and the export's send session) is unchanged.
     */
    @Test
    fun `a frame without an init goes under the first live session, never our own pending one`() {
        val set = play(init(sid(5), 1, 1, kind = Kind.CLASSICAL), start(sid(2), 2)).set
        assertEquals("our pending post-quantum session is the send session", SendChoice.Seal(sid(2)), SessionSet.sendSession(set, Fx.CTX))
        assertEquals(sid(2), SessionSet.viewSession(set, Fx.CTX))
        assertEquals(SendChoice.Seal(sid(5)), SessionSet.sendSession(set, Fx.CTX, carriesInit = false))

        val pendingOnly = play(start(sid(2), 2)).set
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(pendingOnly, Fx.CTX))
        assertEquals("no live session: it isn't sent", SendChoice.NotSent, SessionSet.sendSession(pendingOnly, Fx.CTX, carriesInit = false))
    }

    /**
     * Revision 49 with §5's standing clause: while our declaration stands the declared session is the only candidate, and
     * it is our unconfirmed init, never live, so a frame that can't carry an init is not sent (revision 52), whatever live
     * session is held.
     */
    @Test
    fun `a frame without an init is not sent while our declaration stands`() {
        val live = play(init(sid(5), 1, 1, kind = Kind.CLASSICAL), start(sid(2), 2)).set
        val standing = live.copy(declared = sid(2))
        assertEquals("a live classical session is held", SessionState.LIVE, standing.session(sid(5))?.state)
        assertEquals(SendChoice.NotSent, SessionSet.sendSession(standing, Fx.CTX, carriesInit = false))
        assertEquals(
            "a frame that can carry an init seals under the declared one",
            SendChoice.Seal(sid(2)),
            SessionSet.sendSession(standing, Fx.CTX),
        )
    }

    @Test
    fun `with no candidate a ready phone starts and an unready one waits, and a frame without an init is not sent`() {
        assertEquals(SendChoice.Start, SessionSet.sendSession(PeerSessions.EMPTY, Fx.CTX))
        assertEquals(SendChoice.Wait, SessionSet.sendSession(PeerSessions.EMPTY, notReady))
        assertEquals(SendChoice.NotSent, SessionSet.sendSession(PeerSessions.EMPTY, Fx.CTX, carriesInit = false))
    }

    @Test
    fun `the send choice is a function of the set and the context, never stored`() {
        val set = play(start(sid(2), 1), init(sid(5), 1, 1, kind = Kind.CLASSICAL)).set
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(set, Fx.CTX))
        assertEquals(SendChoice.Start, SessionSet.sendSession(set, Fx.CTX.copy(peerKem = 9)))
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(set, Fx.CTX))
    }

    @Test
    fun `trial order is the send session first, then live, pending and receive-only, each by id`() {
        val set =
            PeerSessions(
                sessions =
                    listOf(
                        session(sid(1), SessionState.RECEIVE_ONLY),
                        session(sid(2), SessionState.PENDING, ours = true),
                        session(sid(6), SessionState.LIVE),
                        session(sid(4), SessionState.LIVE),
                    ),
            )
        assertEquals(listOf(sid(4), sid(6), sid(2), sid(1)), SessionSet.trialOrder(set, Fx.CTX))
        val declared = set.copy(declared = sid(2))
        assertEquals(listOf(sid(2), sid(4), sid(6), sid(1)), SessionSet.trialOrder(declared, Fx.CTX))
        assertEquals(2, SessionSet.trialOrder(set, Fx.CTX, SessionSetPolicy(cap = 2)).size)
    }

    @Test
    fun `trials combine - consumed anywhere is a duplicate, bad header only when every session says so`() {
        assertEquals(TrialVerdict.DUPLICATE, SessionSet.combine(listOf(NO_SESSION, CONSUMED, BAD_HEADER)))
        assertEquals(TrialVerdict.BAD_HEADER, SessionSet.combine(listOf(BAD_HEADER, BAD_HEADER)))
        assertEquals(TrialVerdict.MIXED, SessionSet.combine(listOf(BAD_HEADER, NO_SESSION)))
        assertEquals(TrialVerdict.UNDECRYPTABLE, SessionSet.combine(listOf(NO_SESSION, EPOCH_GONE, AEAD_FAIL)))
        assertEquals(TrialVerdict.UNDECRYPTABLE, SessionSet.combine(emptyList()))
    }

    @Test
    fun `opening a frame never changes which sessions exist`() {
        val set = play(start(sid(2), 1), init(sid(3), 1, 2)).set
        for (e in listOf(opened(sid(3), 10), opened(sid(2), 11, fresh = true), opened(sid(8), 12, fresh = true))) {
            val after = SessionSet.step(set, e, Fx.CTX).set
            assertEquals(set.sessions.map { it.id }, after.sessions.map { it.id })
        }
    }

    @Test
    fun `only a fresh open confirms our pending session`() {
        val set = play(start(sid(2), 1)).set
        val stale = SessionSet.step(set, opened(sid(2), 10, fresh = false), Fx.CTX)
        assertEquals(SessionState.PENDING, stale.set.stateOf(sid(2)))
        val fresh = SessionSet.step(set, opened(sid(2), 10, fresh = true), Fx.CTX)
        assertEquals(SessionState.LIVE, fresh.set.stateOf(sid(2)))
        assertTrue(SessionEffect.Confirmed(sid(2)) in fresh.effects)
    }

    @Test
    fun `a crossing settles on the smaller id once both sides confirm`() {
        // A starts 2, B starts 7. Each adds the other's live and seals under it; each answer confirms.
        val a = play(start(sid(2), 1), init(sid(7), 1, 2), opened(sid(2), 3, fresh = true)).set
        val b = play(start(sid(7), 1), init(sid(2), 1, 2), opened(sid(7), 3, fresh = true)).set
        assertEquals(SessionSet.sendSession(a, Fx.CTX), SessionSet.sendSession(b, Fx.CTX))
        assertEquals(SendChoice.Seal(sid(2)), SessionSet.sendSession(a, Fx.CTX))
    }

    private fun session(
        id: SessionId,
        state: SessionState,
        ours: Boolean = false,
    ) = Session(id, Kind.POST_QUANTUM, ours, state, false, 1, 1, 1, 1, null, if (ours) Fx.PREKEYS else null, null, false)
}
