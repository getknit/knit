package app.getknit.knit.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenableLaterTest {
    @Test
    fun aNotedIdMayOpenLaterUntilItsOwnSenderOpensIt() {
        val record = OpenableLater()
        assertFalse(record.contains("f1"))

        record.note("f1", "alice")
        assertTrue(record.contains("f1"))
        assertTrue("a read changes nothing", record.contains("f1"))

        record.opened("f1", "mallory")
        assertTrue("another signer's frame under the id opening is not this frame opening", record.contains("f1"))
        record.opened("f1", "alice")
        assertFalse(record.contains("f1"))
        assertEquals(0, record.size())
    }

    @Test
    fun anIdTwoSendersFailedUnderStaysUntilBothOpen() {
        val record = OpenableLater()
        record.note("f1", "alice")
        record.note("f1", "mallory")

        record.opened("f1", "mallory")
        assertTrue(record.contains("f1"))
        record.opened("f1", "alice")
        assertFalse(record.contains("f1"))
    }

    @Test
    fun openingAnIdNeverNotedIsANoOp() {
        val record = OpenableLater()
        record.opened("f1", "alice")
        assertFalse(record.contains("f1"))
        assertEquals(0, record.size())
    }

    @Test
    fun theBoundEvictsTheOldestNotedFirstAndAReNoteRefreshes() {
        val record = OpenableLater(maxIds = 3)
        record.note("a", "s")
        record.note("b", "s")
        record.note("c", "s")
        // Reads never move an id; a fresh note does.
        repeat(5) { record.contains("a") }
        record.note("b", "s")

        record.note("d", "s")
        assertFalse("the oldest goes first", record.contains("a"))
        assertTrue(record.contains("b"))
        assertTrue(record.contains("c"))
        assertTrue(record.contains("d"))
        assertEquals(3, record.size())

        record.note("e", "s")
        assertFalse("b was refreshed after c, so c goes next", record.contains("c"))
        assertTrue(record.contains("b"))
        assertEquals(3, record.size())
    }

    @Test
    fun theDefaultBoundHoldsMaxIds() {
        val record = OpenableLater()
        (0 until OpenableLater.MAX_IDS).forEach { record.note("f$it", "s") }
        assertEquals(OpenableLater.MAX_IDS, record.size())
        assertTrue(record.contains("f0"))

        record.note("one-more", "s")
        assertEquals(OpenableLater.MAX_IDS, record.size())
        assertFalse(record.contains("f0"))
        assertTrue(record.contains("one-more"))
    }

    @Test
    fun sendersUnderOneIdAreCappedOldestFirst() {
        val record = OpenableLater()
        (0..OpenableLater.MAX_SENDERS_PER_ID).forEach { record.note("f1", "s$it") }

        // s0 gave way: the id stands until the senders still remembered open, and theirs alone clear it.
        (1..OpenableLater.MAX_SENDERS_PER_ID).forEach {
            assertTrue(record.contains("f1"))
            record.opened("f1", "s$it")
        }
        assertFalse(record.contains("f1"))
    }
}
