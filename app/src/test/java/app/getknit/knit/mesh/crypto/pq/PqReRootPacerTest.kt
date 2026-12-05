package app.getknit.knit.mesh.crypto.pq

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The at-once re-roots' pace (the pqxdh contract §9, revisions 1 and 7): at most four waiting for their answer and thirty
 * started an hour; a slot frees when its session confirms or its root moves another way, or after fifteen minutes; a
 * reservation that sealed nothing costs nothing.
 */
class PqReRootPacerTest {
    private var now = 1_000_000L
    private val pacer = PqReRootPacer(clock = { now })

    @Test
    fun atMostFourWaitAtOnceAndOnePerPeer() =
        runTest {
            assertTrue(pacer.tryStart("p1"))
            assertFalse("one per peer", pacer.tryStart("p1"))
            assertTrue(pacer.tryStart("p2"))
            assertTrue(pacer.tryStart("p3"))
            assertTrue(pacer.tryStart("p4"))
            assertFalse("four in flight", pacer.tryStart("p5"))

            pacer.started("p1", 11L)
            pacer.settle { peer, tag -> !(peer == "p1" && tag == 11L) }
            assertEquals("a confirmed or moved session frees its slot", setOf("p2", "p3", "p4"), pacer.inFlight().keys)
            assertTrue(pacer.tryStart("p5"))
        }

    @Test
    fun aSlotFreesAfterFifteenMinutesAndACancelCostsNothing() =
        runTest {
            repeat(4) { assertTrue(pacer.tryStart("p$it")) }
            pacer.cancel("p0")
            assertTrue("a cancel hands the slot back", pacer.tryStart("q"))
            now += PqReRootPacer.SLOT_MS
            pacer.settle { _, _ -> true }
            assertTrue("aged out", pacer.inFlight().isEmpty())
        }

    @Test
    fun atMostThirtyStartInAnHour() =
        runTest {
            repeat(PqReRootPacer.MAX_PER_HOUR) {
                assertTrue(pacer.tryStart("p$it"))
                pacer.settle { _, _ -> false }
            }
            assertFalse("the hour's budget is spent", pacer.tryStart("late"))
            now += 60 * 60_000L
            assertTrue("a new hour", pacer.tryStart("late"))
        }

    @Test
    fun aCancelHandsTheHourlyBudgetBackAndASlotHoldsUntilItsFifteenMinutes() =
        runTest {
            repeat(PqReRootPacer.MAX_PER_HOUR) {
                assertTrue(pacer.tryStart("p$it"))
                pacer.cancel("p$it")
            }
            assertTrue("thirty cancels spent nothing of the hour", pacer.tryStart("held"))
            now += PqReRootPacer.SLOT_MS - 1
            pacer.settle { _, _ -> true }
            assertEquals("still held a millisecond short", setOf("held"), pacer.inFlight().keys)
            now += 1
            pacer.settle { _, _ -> true }
            assertTrue(pacer.inFlight().isEmpty())
        }
}
