package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [ReAnswerPacer], pure: the session-set contract §4's minute (revisions 66, 67 and 69). */
class ReAnswerPacerTest {
    private val pacer = ReAnswerPacer(MINUTE, MAX_IDS)

    @Test
    fun `a stamp ahead by the skew allowance holds the minute, one millisecond more ends it`() {
        val at = 10 * MINUTE
        assertEquals(listOf("a"), pacer.owe("p", "a", at))
        // The clock stepped back: the stamp is now ahead of it by exactly the allowance.
        assertNull("ahead by the allowance: the minute holds", pacer.owe("p", "b", at - Protocol.MAX_FUTURE_SKEW_MS))
        assertEquals("ahead by more: it ended", listOf("b"), pacer.due(at - Protocol.MAX_FUTURE_SKEW_MS - 1)["p"])
    }

    @Test
    fun `thirteen owed ids go as twelve at the minute's end and one the minute after`() {
        assertEquals(listOf("id0"), pacer.owe("p", "id0", 0))
        (1..13).forEach { assertNull(pacer.owe("p", "id$it", 1)) }
        assertEquals((1..12).map { "id$it" }, pacer.due(MINUTE)["p"])
        assertEquals("nothing more inside that minute", null, pacer.due(MINUTE + 1)["p"])
        assertEquals(listOf("id13"), pacer.due(2 * MINUTE)["p"])
    }

    @Test
    fun `giveBack puts a batch back first, in its order`() {
        assertEquals(listOf("a"), pacer.owe("p", "a", 0))
        assertNull(pacer.owe("p", "c", 1))
        pacer.giveBack("p", listOf("a", "b"))
        assertEquals(listOf("a", "b", "c"), pacer.due(MINUTE)["p"])
    }

    private companion object {
        const val MINUTE = 60_000L
        const val MAX_IDS = 12
    }
}
