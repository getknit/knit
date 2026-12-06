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
