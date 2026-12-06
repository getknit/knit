package app.getknit.knit.mesh.crypto.pq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PqOwedResetsTest {
    /** A decline backs off from a minute, doubling, up to the 6 h floor (the stage 3 crypto review). */
    @Test
    fun aDeclineBacksOffFromAMinuteToTheFloor() {
        assertEquals(T + MIN, PqOwedResets.declineRetryAt(T, 1))
        assertEquals(T + 2 * MIN, PqOwedResets.declineRetryAt(T, 2))
        assertEquals(T + 4 * MIN, PqOwedResets.declineRetryAt(T, 3))
        assertEquals(T + PqOwedResets.MAX_RETRY_MS, PqOwedResets.declineRetryAt(T, 10))
        assertEquals(T + PqOwedResets.MAX_RETRY_MS, PqOwedResets.declineRetryAt(T, 400))
    }

    /**
     * The pqxdh contract §5, revision 42: `owe` names the senders a full table gave up, so their one-off wants end with
     * their debts — an older roster-only debt for a new one, or the new roster-only debt itself over a table of contacts.
     */
    @Test
    fun aFullTableNamesTheDebtsItGaveUp() {
        val owed = PqOwedResets<String>(max = 2)
        assertTrue(owed.owe("rostered", "f", "f1", signedAt = T, now = T, budgeted = true, declined = false).isEmpty())
        assertTrue(owed.owe("alice", "f", "f2", signedAt = T, now = T, budgeted = false, declined = false).isEmpty())
        assertEquals("a contact's debt gives the roster-only one up", listOf("rostered"), owed.owe("bob", "f", "f3", T, T, false, false))
        assertEquals("a new roster-only debt over contacts drops itself", listOf("ivy"), owed.owe("ivy", "f", "f4", T, T, true, false))
        assertEquals(listOf("alice", "bob"), owed.entries().map { it.first })
    }

    /**
     * `refresh` (the pqxdh contract §8, revision 31): a gated remnant restarts the entry's day and moves nothing else; a
     * clock stepped back keeps the later anchor; a sender with no entry gets none.
     */
    @Test
    fun aRefreshRestartsTheDayAndNothingElse() {
        val owed = PqOwedResets<String>(max = 4)
        // The frame, its id and its signed time all distinct from each other and from the refresh's time.
        owed.owe("alice", "frame-1", "f1", signedAt = T - HOUR, now = T, budgeted = true, declined = true)
        owed.refresh("alice", T + 20 * HOUR)
        val entry = checkNotNull(owed.entry("alice"))
        assertEquals(T + 20 * HOUR, entry.refusedAt)
        assertEquals("frame-1", entry.frame)
        assertEquals("f1", entry.frameId)
        assertEquals(T - HOUR, entry.signedAt)
        assertEquals(1, entry.declines)
        assertTrue(entry.budgeted)
        assertFalse("still owed past the first day", owed.expired(entry, T + 30 * HOUR))
        owed.refresh("alice", T)
        assertEquals("a clock stepped back keeps the later anchor", T + 20 * HOUR, checkNotNull(owed.entry("alice")).refusedAt)
        owed.refresh("bob", T)
        assertNull(owed.entry("bob"))
    }

    /**
     * The batch crypto review: a refusal signed later that takes over a remnant's entry carries no stamp, so its retries
     * are judged as a refusal's, never as the remnant's it replaced.
     */
    @Test
    fun aRefusalTakingOverARemnantEntryCarriesNoStamp() {
        val owed = PqOwedResets<String>(max = 4)
        owed.owe("alice", "remnant", "r1", signedAt = T, now = T, budgeted = false, declined = false, takeOver = true, stamp = T + MIN)
        owed.owe("alice", "refused", "f1", signedAt = T + HOUR, now = T + HOUR, budgeted = false, declined = false)
        val entry = checkNotNull(owed.entry("alice"))
        assertEquals("taken over", "f1", entry.frameId)
        assertNull(entry.stamp)
    }

    /**
     * The bounded owed table (the pqxdh contract §8, revision 39): a full table gives a roster-only debt (`budgeted`) up to
     * a direct contact's. A contact's debt arriving at a table full of roster-only debts evicts the oldest of those; a
     * roster-only debt arriving at a table full of contacts' drops itself and evicts no contact.
     */
    @Test
    fun aFullTableGivesARosterOnlyDebtUpToAContactsAndNeverTheReverse() {
        val rosters = PqOwedResets<String>(max = 2)
        rosters.owe("r1", "f", "r1", signedAt = T, now = T, budgeted = true, declined = false)
        rosters.owe("r2", "f", "r2", signedAt = T, now = T, budgeted = true, declined = false)
        rosters.owe("contact", "f", "c", signedAt = T, now = T, budgeted = false, declined = false)
        assertEquals(listOf("r2", "contact"), rosters.entries().map { it.first })

        val contacts = PqOwedResets<String>(max = 2)
        contacts.owe("c1", "f", "c1", signedAt = T, now = T, budgeted = false, declined = false)
        contacts.owe("c2", "f", "c2", signedAt = T, now = T, budgeted = false, declined = false)
        contacts.owe("roster", "f", "r", signedAt = T, now = T, budgeted = true, declined = false)
        assertEquals("the roster debt dropped itself", listOf("c1", "c2"), contacts.entries().map { it.first })
    }

    /**
     * `refresh`'s stamp (the pqxdh contract §8, revision 37): a newer remnant's clamped stamp raises a remnant entry's, an
     * older one never lowers it, and nothing else of the entry moves; a refusal's entry, which has no stamp, gets none.
     */
    @Test
    fun aRefreshRaisesTheStampAndNeverLowersIt() {
        val owed = PqOwedResets<String>(max = 4)
        owed.owe(
            "alice",
            "remnant",
            "r1",
            signedAt = T - HOUR,
            now = T,
            budgeted = false,
            declined = true,
            takeOver = true,
            stamp = T + MIN,
        )
        owed.refresh("alice", T + HOUR, stamp = T + 5 * MIN)
        val raised = checkNotNull(owed.entry("alice"))
        assertEquals(T + 5 * MIN, raised.stamp)
        assertEquals(T + HOUR, raised.refusedAt)
        assertEquals("remnant", raised.frame)
        assertEquals("r1", raised.frameId)
        assertEquals(T - HOUR, raised.signedAt)
        assertEquals(1, raised.declines)

        // A refresh read at or before the anchor still raises the stamp, and leaves the anchor where it was.
        owed.refresh("alice", T, stamp = T + 10 * MIN)
        val early = checkNotNull(owed.entry("alice"))
        assertEquals("raised at an earlier read", T + 10 * MIN, early.stamp)
        assertEquals("anchor kept", T + HOUR, early.refusedAt)

        owed.refresh("alice", T + 2 * HOUR, stamp = T)
        assertEquals("never lowered", T + 10 * MIN, checkNotNull(owed.entry("alice")).stamp)
        owed.refresh("alice", T + 3 * HOUR)
        assertEquals("no stamp handed: kept", T + 10 * MIN, checkNotNull(owed.entry("alice")).stamp)
        // A retry of the same frame keeps the raised stamp; a remnant taking the entry over keeps the larger one.
        owed.owe(
            "alice",
            "remnant",
            "r1",
            signedAt = T - HOUR,
            now = T + 3 * HOUR,
            budgeted = false,
            declined = true,
            takeOver = true,
            stamp = T,
        )
        assertEquals(T + 10 * MIN, checkNotNull(owed.entry("alice")).stamp)
        owed.owe(
            "alice",
            "next",
            "r2",
            signedAt = T,
            now = T + 4 * HOUR,
            budgeted = false,
            declined = false,
            takeOver = true,
            stamp =
                T + 2 * MIN,
        )
        assertEquals(T + 10 * MIN, checkNotNull(owed.entry("alice")).stamp)

        owed.owe("bob", "refused", "f1", signedAt = T, now = T, budgeted = false, declined = false)
        owed.refresh("bob", T + HOUR, stamp = T + 5 * MIN)
        assertNull("a refusal's entry gets no stamp", checkNotNull(owed.entry("bob")).stamp)
    }

    /**
     * `takeOver` (the pqxdh contract §8, revision 30, F4's remnant): a frame signed earlier takes the entry over anyway and
     * re-anchors its expiry, keeping the declines; without it, the earlier-signed frame leaves the entry as it was.
     */
    @Test
    fun aTakeOverReplacesTheEntryWhateverItsSignedTime() {
        val owed = PqOwedResets<String>(max = 4)
        owed.owe("alice", "refused", "refused", signedAt = T + HOUR, now = T, budgeted = false, declined = true)
        owed.owe("alice", "older", "older", signedAt = T, now = T + 23 * HOUR, budgeted = false, declined = false)
        assertEquals("no takeOver: the newer-signed frame stays", "refused", checkNotNull(owed.entry("alice")).frameId)

        owed.owe("alice", "remnant", "remnant", signedAt = T, now = T + 23 * HOUR, budgeted = false, declined = false, takeOver = true)
        val entry = checkNotNull(owed.entry("alice"))
        assertEquals("remnant", entry.frameId)
        assertEquals(T + 23 * HOUR, entry.refusedAt)
        assertEquals("declines carry over", 1, entry.declines)
        assertFalse("still owed a day after the refusal", owed.expired(entry, T + 25 * HOUR))
    }

    /**
     * A frame signed later takes a sender's entry over and re-anchors its expiry, keeping its declines (the stage 3 reviews):
     * one taken over at 23 h is still owed at 25 h. A retry of the same frame keeps its anchor, so it expires a day after it.
     */
    @Test
    fun aNewerFrameReAnchorsTheExpiryAndARetryDoesNot() {
        val owed = PqOwedResets<String>(max = 4)
        owed.owe("alice", "f1", "f1", signedAt = T, now = T, budgeted = false, declined = true)
        owed.owe("alice", "f2", "f2", signedAt = T + 23 * HOUR, now = T + 23 * HOUR, budgeted = false, declined = true)
        val entry = checkNotNull(owed.entry("alice"))
        assertEquals("f2", entry.frameId)
        assertEquals(T + 23 * HOUR, entry.refusedAt)
        assertEquals("a fresh frame id keeps the backoff", 2, entry.declines)
        assertFalse("still owed at 25 h", owed.expired(entry, T + 25 * HOUR))

        owed.owe("alice", "f2", "f2", signedAt = T + 23 * HOUR, now = T + 30 * HOUR, budgeted = false, declined = true)
        val retried = checkNotNull(owed.entry("alice"))
        assertEquals("a retry keeps its anchor", T + 23 * HOUR, retried.refusedAt)
        assertFalse(owed.expired(retried, T + 23 * HOUR + PqOwedResets.DEFAULT_TTL_MS - 1))
        assertTrue(owed.expired(retried, T + 23 * HOUR + PqOwedResets.DEFAULT_TTL_MS))
        owed.remove("alice", "f1")
        assertEquals("only while it is that frame's", "f2", owed.entry("alice")?.frameId)
        owed.remove("alice", "f2")
        assertNull(owed.entry("alice"))
    }

    /**
     * The security review (shape 19): takeover is by signed time, not arrival. A fork replaying a sender's older signed frame
     * A after the newer B moves neither the frame nor the anchor, so alternating the two can't keep the entry past its day.
     */
    @Test
    fun anOlderSignedFrameReplayedLaterTakesNothingOver() {
        val owed = PqOwedResets<String>(max = 4)
        owed.owe("alice", "A", "A", signedAt = T, now = T, budgeted = false, declined = false)
        owed.owe("alice", "B", "B", signedAt = T + HOUR, now = T + HOUR, budgeted = false, declined = false)
        owed.owe("alice", "A", "A", signedAt = T, now = T + 20 * HOUR, budgeted = false, declined = false)
        val entry = checkNotNull(owed.entry("alice"))
        assertEquals("B", entry.frameId)
        assertEquals("the anchor stays", T + HOUR, entry.refusedAt)
        assertTrue(owed.expired(entry, T + HOUR + PqOwedResets.DEFAULT_TTL_MS))
    }

    /** Past the bound a group-only sender goes first, oldest first; a direct contact only when none is left (the security review). */
    @Test
    fun groupOnlySendersGoBeforeAContact() {
        val owed = PqOwedResets<String>(max = 2)
        owed.owe("contact", "c", "c", signedAt = T, now = T, budgeted = false, declined = false)
        repeat(10) { owed.owe("sybil$it", "s", "s$it", signedAt = T + it, now = T + it, budgeted = true, declined = true) }
        assertTrue("the contact survives a swarm", owed.entry("contact") != null)
        assertEquals(2, owed.size)
        owed.owe("contact2", "d", "d", signedAt = T + 20, now = T + 20, budgeted = false, declined = false)
        assertEquals(setOf("contact", "contact2"), owed.entries().map { it.first }.toSet())
    }

    private companion object {
        const val T = 1_000_000L
        const val MIN = 60_000L
        const val HOUR = 60 * MIN
    }
}
