package app.getknit.knit.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PqDropped] and [PqSenderFloor] (ADR 2026-11.d97g; the stage 2 reviews): bounds a forger can't turn on the honest. */
class PqKeysInboundTest {
    private val real = 9_000

    @Test
    fun aSmallForgedFrameIsNeverNotedAndALaterForgeryCannotDisplaceTheFloodsId() {
        val dropped = PqDropped(ttlMs = 600_000)
        dropped.note("p", "forged-small", signedBytes = 200, now = 0)
        dropped.note("p", "flood", signedBytes = real, now = 1)
        repeat(10) { dropped.note("p", "forged-$it", signedBytes = real, now = 2L + it) }

        val ids = dropped.take("p")
        assertEquals("the first ones win", listOf("flood", "forged-0", "forged-1", "forged-2"), ids)
        assertTrue(dropped.take("p").isEmpty())
    }

    @Test
    fun aCrowdOfForgedSendersNeverFlushesAnHonestEntryInsideTheWindow() {
        val dropped = PqDropped(ttlMs = 600_000)
        dropped.note("honest", "flood", signedBytes = real, now = 0)
        repeat(300) { dropped.note("forger-$it", "id-$it", signedBytes = real, now = 1) }

        // The table is full of live entries: a new sender is refused rather than flushing one.
        dropped.note("refused", "y", signedBytes = real, now = 2)
        assertTrue(dropped.take("refused").isEmpty())
        assertEquals(listOf("flood"), dropped.take("honest"))
    }

    @Test
    fun aFullTableMakesRoomOnlyFromEntriesPastTheWindow() {
        val dropped = PqDropped(ttlMs = 600_000)
        repeat(PqDropped.MAX_SENDERS) { dropped.note("s-$it", "id-$it", signedBytes = real, now = 1) }
        dropped.note("early", "e", signedBytes = real, now = 2)
        assertTrue("full of live entries", dropped.take("early").isEmpty())

        // Past the window the full table prunes: the dedup it bridges has forgotten those ids too.
        dropped.note("late", "x", signedBytes = real, now = 700_000)
        assertEquals(listOf("x"), dropped.take("late"))
        assertTrue(dropped.take("s-0").isEmpty())
    }

    @Test
    fun aSenderIsFlooredForAnHourAfterAnAcceptedFrame() {
        val floor = PqSenderFloor(floorMs = 3_600_000)
        assertFalse(floor.floored("s", 0))
        floor.onVerified("s", 10)
        assertTrue(floor.floored("s", 3_600_009))
        assertFalse(floor.floored("s", 3_600_010))
    }
}
