package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.mesh.crypto.ratchet.HeldOnDemandResets.Take
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** The user's held on-demand resets (the session-set contract §6, revision 38 as revision 179 reads it). */
class HeldOnDemandResetsTest {
    @Test
    fun oneHeldPerPeerAndASecondTapAtTheSameMarkAddsNothing() {
        val held = HeldOnDemandResets()
        assertTrue(held.hold("p", mark = 3))
        assertFalse("a second tap at the same mark adds nothing", held.hold("p", mark = 3))
        assertEquals(setOf("p"), held.peers())
        assertEquals(Take.GO, held.take("p", kept = true, markNow = 3, ready = true))
        assertEquals("one caller takes it", Take.NONE, held.take("p", kept = true, markNow = 3, ready = true))
    }

    @Test
    fun aTapAfterALossReplacesTheHoldTheLossCovers() {
        val held = HeldOnDemandResets()
        held.hold("p", mark = 3)
        // A loss moves the mark to 4 before any pass drops the first hold; the user taps again.
        assertTrue("the later tap is held", held.hold("p", mark = 4))
        assertEquals("one hold per peer", setOf("p"), held.peers())
        assertEquals("the later tap's mark stands", Take.GO, held.take("p", kept = true, markNow = 4, ready = true))
        assertEquals(Take.NONE, held.take("p", kept = true, markNow = 4, ready = true))
    }

    @Test
    fun aTapReadAtAnEarlierMarkLeavesTheLaterHold() {
        val held = HeldOnDemandResets()
        held.hold("p", mark = 4)
        assertFalse("a tap the held mark's loss covers adds nothing", held.hold("p", mark = 3))
        assertEquals(Take.GO, held.take("p", kept = true, markNow = 4, ready = true))
    }

    @Test
    fun notReadyItWaitsAndStaysHeld() {
        val held = HeldOnDemandResets()
        held.hold("p", mark = 0)
        assertEquals(Take.WAITS, held.take("p", kept = true, markNow = 0, ready = false))
        assertTrue("still held", "p" in held)
        assertEquals(Take.GO, held.take("p", kept = true, markNow = 0, ready = true))
        assertFalse("taken", "p" in held)
    }

    @Test
    fun aLossSinceTheTapDropsItReadyOrNot() {
        val held = HeldOnDemandResets()
        held.hold("p", mark = 1)
        assertEquals(Take.DROPPED, held.take("p", kept = true, markNow = 2, ready = false))
        assertFalse("dropped", "p" in held)
        held.hold("q", mark = 1)
        assertEquals(Take.DROPPED, held.take("q", kept = true, markNow = 2, ready = true))
    }

    @Test
    fun outsideTheKeepSetItIsDropped() {
        val held = HeldOnDemandResets()
        held.hold("p", mark = 0)
        assertEquals(Take.DROPPED, held.take("p", kept = false, markNow = 0, ready = false))
        assertEquals(Take.NONE, held.take("p", kept = true, markNow = 0, ready = true))
    }

    @Test
    fun aTapBetweenATakesReadAndItsDropSurvivesIt() {
        val map = SteppedMap()
        val held = HeldOnDemandResets(map)
        held.hold("p", mark = 3)
        // A loss moved the mark to 4 and the user tapped again, after this take read the held 3.
        map.between = { held.hold("p", mark = 4) }
        assertEquals("the stale hold's drop finds it replaced", Take.NONE, held.take("p", kept = true, markNow = 4, ready = true))
        assertTrue("the later tap stays held", "p" in held)
        assertEquals(Take.GO, held.take("p", kept = true, markNow = 4, ready = true))
    }

    @Test
    fun oneCallerAloneTakesAHold() {
        val map = SteppedMap()
        val held = HeldOnDemandResets(map)
        held.hold("p", mark = 3)
        var inner: Take? = null
        // Another caller takes the hold after this one read it; a later tap at the next mark is held again.
        map.between = {
            inner = held.take("p", kept = true, markNow = 3, ready = true)
            held.hold("p", mark = 4)
        }
        assertEquals("the first reader loses", Take.NONE, held.take("p", kept = true, markNow = 3, ready = true))
        assertEquals("the other caller took it", Take.GO, inner)
        assertEquals("the later tap is untouched", Take.GO, held.take("p", kept = true, markNow = 4, ready = true))
    }

    /** A map whose next [get] runs [between] once, after it has read the value it returns. */
    private class SteppedMap : ConcurrentHashMap<String, Long>() {
        var between: (() -> Unit)? = null

        override fun get(key: String): Long? {
            val read = super.get(key)
            between?.let {
                between = null
                it()
            }
            return read
        }
    }

    @Test
    fun aDropRemovesIt() {
        val held = HeldOnDemandResets()
        assertFalse(held.drop("p"))
        held.hold("p", mark = 0)
        assertTrue(held.drop("p"))
        assertTrue(held.peers().isEmpty())
    }
}
