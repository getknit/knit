package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.Prekeys
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §10's entry, pure (knit-pair contract `session-set` §10, revisions 2, 5, 11, 24 and 34): [SessionSetEntry] turns a §7
 * row into the set. Step 3 retired step 2's bridge: every seal toward a set peer reads the core (`RatchetSessionsSetTest`).
 */
class SessionSetEntryTest {
    private fun key(b: Int) = ByteArray(32) { b.toByte() }

    private fun row(
        weAreInitiator: Boolean = false,
        confirmed: Boolean = true,
        prevRoot: ByteArray? = null,
        prevRootExpiresAt: Long = 0L,
    ) = RatchetEngine.SessionState(
        peerId = "peer",
        confirmed = confirmed,
        weAreInitiator = weAreInitiator,
        root = key(1),
        prevRoot = prevRoot,
        prevRootExpiresAt = prevRootExpiresAt,
        establishedAt = AT,
        initEphPub = if (weAreInitiator && !confirmed) key(2) else null,
        initPkid = 7,
        initKpkid = if (weAreInitiator && !confirmed) 3 else null,
        peerInitEphPub = if (weAreInitiator) key(9) else key(4),
        peerBasePub = key(5),
        peerBaseEpoch = 6,
        sendEpoch = 4,
        lastResetSentAt = 100L,
        lastUnreadableResetAt = 200L,
        rootIsPq = true,
    )

    /**
     * The current root is live (the peer's), named by its root and aliased by the peer's init it answered; the 6 h floor
     * carries from the newer reset stamp; the `peerBaseEpoch` row takes `peerBasePub` as its fingerprint.
     */
    @Test
    fun aResponderRowBecomesALiveSessionWithItsFloorAndStamp() {
        val entry = SessionSetEntry.of(row(), NOW, stateLost = false)
        val set = entry.record.set
        val s = set.sessions.single()
        assertEquals(SessionId.ofRootTag(RatchetCrypto.rootTag(key(1))), s.id)
        assertEquals(SessionState.LIVE, s.state)
        assertEquals(Kind.POST_QUANTUM, s.kind)
        assertFalse(s.ours)
        assertEquals("the peer's init.at", AT, s.initAt)
        assertEquals(SessionId.ofEphemeral(key(4)), s.alias)
        assertEquals("the newer of the two reset stamps", 200L, set.lossDeclaredAt)
        assertFalse(set.standing)
        assertEquals(listOf(s.id), entry.migratedIds)
        val stamp = checkNotNull(entry.stamp)
        assertEquals(RatchetCrypto.rootTag(key(1)), stamp.rootTag)
        assertEquals(6, stamp.epoch)
        assertArrayEquals(key(5), stamp.fingerprint)
        assertArrayEquals(
            key(1),
            entry.record.keys
                .getValue(s.id)
                .root,
        )
    }

    /** Our own unconfirmed init is pending with the prekeys it names, and aliased by our ephemeral (§5's candidacy). */
    @Test
    fun ourUnconfirmedInitIsPendingWithItsPrekeys() {
        val s =
            SessionSetEntry
                .of(row(weAreInitiator = true, confirmed = false), NOW, stateLost = false)
                .record.set.sessions
                .single()
        assertEquals(SessionState.PENDING, s.state)
        assertTrue(s.ours)
        assertEquals(Prekeys(7, 3), s.prekeys)
        assertEquals(SessionId.ofEphemeral(key(2)), s.alias)
    }

    /**
     * A race winner holds the loser's init as `peerInitEphPub`: never the root's, so the migrated session has no alias, or
     * a re-serve of the loser's init would read as held and add nothing.
     */
    @Test
    fun aRaceWinnersAnchorNamesNothing() {
        val s =
            SessionSetEntry
                .of(row(weAreInitiator = true, confirmed = true), NOW, stateLost = false)
                .record.set.sessions
                .single()
        assertEquals(SessionState.LIVE, s.state)
        assertNull(s.alias)
    }

    /**
     * Revision 41: our own unanswered reset over a root it replaced (`pendingResetInit`) migrates as the declared session,
     * flagged and standing; a first-contact init (no replaced root, no reset stamp) stays a plain pending session.
     */
    @Test
    fun ourPendingResetMigratesAsTheDeclaredSession() {
        val reset =
            row(weAreInitiator = true, confirmed = false, prevRoot = key(8), prevRootExpiresAt = NOW + 10)
                .copy(lastResetSentAt = AT)
        val set = SessionSetEntry.of(reset, NOW, stateLost = false).record.set
        val ours = set.sessions.single { it.ours && it.expiresAt == null }
        assertEquals(ours.id, set.declared)
        assertTrue(ours.flagged)
        assertTrue(set.standing)
        assertFalse(set.stateLost)

        // The neighbour row: a previous root drains behind our pending init, but its stamp says it is no reset.
        val notReset =
            row(weAreInitiator = true, confirmed = false, prevRoot = key(8), prevRootExpiresAt = NOW + 10)
                .copy(lastResetSentAt = AT - 1)
        val neighbour = SessionSetEntry.of(notReset, NOW, stateLost = false).record.set
        assertNull(neighbour.declared)
        assertFalse(neighbour.sessions.single { it.ours && it.expiresAt == null }.flagged)

        val firstContact = row(weAreInitiator = true, confirmed = false).copy(lastResetSentAt = 0L)
        val plain = SessionSetEntry.of(firstContact, NOW, stateLost = false).record.set
        assertNull(plain.declared)
        assertFalse(plain.sessions.single().flagged)
    }

    /**
     * Revision 47: after a restore (`stateLost`) our own unconfirmed init, with no previous root, is the state loss's
     * declared session: flagged and standing, and nothing more is owed (no second state-loss declaration).
     */
    @Test
    fun aRestoredPhonesFirstInitIsItsDeclaration() {
        val restored = row(weAreInitiator = true, confirmed = false).copy(lastResetSentAt = 0L)
        val set = SessionSetEntry.of(restored, NOW, stateLost = true).record.set
        val ours = set.sessions.single()
        assertEquals(ours.id, set.declared)
        assertTrue(ours.flagged)
        assertTrue(set.stateLost)
        assertFalse("nothing more owed", set.owesStateLoss)
        assertNull(set.owedDeclaration)
    }

    /** A draining previous root is a receive-only session that drops at its expiry; one already expired isn't migrated. */
    @Test
    fun aDrainingPreviousRootIsReceiveOnly() {
        val entry = SessionSetEntry.of(row(prevRoot = key(8), prevRootExpiresAt = NOW + 10), NOW, stateLost = false)
        val prev =
            entry.record.set.sessions
                .single { it.rootTag == RatchetCrypto.rootTag(key(8)) }
        assertEquals(SessionState.RECEIVE_ONLY, prev.state)
        assertEquals(NOW + 10, prev.expiresAt)
        assertNull(prev.initAt)
        assertEquals("each migrated session gets its own copy of the epochs", 2, entry.migratedIds.size)
        assertTrue(
            entry.record.keys
                .getValue(prev.id)
                .confirmed,
        )

        val expired = SessionSetEntry.of(row(prevRoot = key(8), prevRootExpiresAt = NOW), NOW, stateLost = false)
        assertEquals(1, expired.record.set.sessions.size)
    }

    /** No §7 row: an empty set; a restore's held reset starts the state-loss standing (revision 4). */
    @Test
    fun noRowEntersEmptyAndAStateLossStands() {
        val entry = SessionSetEntry.of(null, NOW, stateLost = true)
        assertTrue(
            entry.record.set.sessions
                .isEmpty(),
        )
        assertTrue(entry.record.set.owesStateLoss)
        assertNull(entry.stamp)
    }

    private companion object {
        const val AT = 1_000L
        const val NOW = 50_000L
    }
}
