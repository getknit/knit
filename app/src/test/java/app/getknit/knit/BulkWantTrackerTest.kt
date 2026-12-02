package app.getknit.knit

import app.getknit.knit.mesh.wifiaware.BulkWantTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkWantTrackerTest {
    private var now = 0L
    private val tracker =
        BulkWantTracker(
            clock = { now },
            ttlMs = 25_000L,
            failCooldownMs = 120_000L,
            maxEntries = 3,
        )

    @Test
    fun notedPeerIsWantedUntilTheTtlExpires() {
        assertTrue(tracker.note("p"))
        assertTrue(tracker.isWanted("p"))
        now = 24_999
        assertTrue(tracker.isWanted("p"))
        now = 25_000
        assertFalse("expires exactly at TTL", tracker.isWanted("p"))
        assertFalse("expired entry stays gone", tracker.isWanted("p"))
    }

    @Test
    fun anyWantedFollowsTheLiveMarksAndExpiresWithThem() {
        // Wi-Fi Aware dormancy's reason to stay attached (NanDormancyPolicy): a mark that expired holds nothing.
        assertFalse(tracker.anyWanted())
        tracker.note("p")
        assertTrue(tracker.anyWanted())
        now = 25_000
        assertFalse(tracker.anyWanted())
        tracker.note("q")
        tracker.noteFailed("q")
        assertFalse("a failed mark is dropped, its cooldown is no want", tracker.anyWanted())
    }

    @Test
    fun reNotingSlidesTheTtl() {
        tracker.note("p")
        now = 20_000
        tracker.note("p")
        now = 40_000 // 20s after the re-note, 40s after the first
        assertTrue(tracker.isWanted("p"))
        now = 45_000
        assertFalse(tracker.isWanted("p"))
    }

    @Test
    fun capEvictsTheOldestExpiryFirst() {
        tracker.note("a")
        now = 1_000
        tracker.note("b")
        now = 2_000
        tracker.note("c")
        now = 3_000
        tracker.note("d") // over the cap of 3 → "a" (oldest expiry) evicted
        assertFalse(tracker.isWanted("a"))
        assertTrue(tracker.isWanted("b") && tracker.isWanted("c") && tracker.isWanted("d"))
    }

    @Test
    fun failedInitiateDropsTheMarkAndCoolsReMarking() {
        tracker.note("p")
        tracker.noteFailed("p")
        assertFalse("failure drops the live mark", tracker.isWanted("p"))
        now = 119_999
        assertFalse("re-mark refused during the cooldown", tracker.note("p"))
        assertFalse(tracker.isWanted("p"))
        now = 120_000
        assertTrue("cooldown elapsed → marking resumes", tracker.note("p"))
        assertTrue(tracker.isWanted("p"))
    }

    @Test
    fun aPeerACallHoldsKeepsItsMarkAndGetsNoCooldown() {
        // #362: a walkie's first dial after its held link's window can fast-fail; 120 s off Wi-Fi Aware is most of a call.
        tracker.note("p", held = true)
        assertFalse("no cooldown set for a held peer", tracker.noteFailed("p", held = true))
        assertTrue("its mark stays", tracker.isWanted("p"))
        now = 1_000
        assertTrue(tracker.note("p", held = true))
        // A cooldown from before the call held it refuses an unheld re-mark, never the call's.
        assertTrue(tracker.noteFailed("q"))
        assertFalse(tracker.note("q"))
        assertTrue(tracker.note("q", held = true))
        assertTrue(tracker.isWanted("q"))
    }

    @Test
    fun linkUpClearLiftsBothTheMarkAndTheCooldown() {
        tracker.noteFailed("p")
        tracker.clear("p") // link formed after all — the failure evidence is stale
        assertTrue(tracker.note("p"))
    }

    @Test
    fun clearAllEmptiesEverything() {
        tracker.note("a")
        tracker.noteFailed("b")
        tracker.clearAll()
        assertTrue(tracker.note("b"))
        assertTrue(tracker.isWanted("b"))
        assertFalse(tracker.isWanted("a"))
    }

    @Test
    fun debugListsLiveMarks() {
        tracker.note("p")
        assertTrue(tracker.debug().contains("p(+25000ms)"))
        assertEquals("", BulkWantTracker(clock = { 0L }).debug())
    }
}
