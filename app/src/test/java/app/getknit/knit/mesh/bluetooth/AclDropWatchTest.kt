package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.mesh.bluetooth.AclDropWatch.Edge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AclDropWatch]: which ACL edges mean the stack dropped a connection with its GATT table full (ADR 2026-12.9f2t's
 * 2026-12-15 amendment). The orders are the Pixel 9's of that day: for three of five refusals only the disconnect came,
 * and a link's own disconnect came 535 ms into the registration made after it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AclDropWatchTest {
    // How long the phone has been suspended: the elapsed clock counts it, the awake one does not.
    private var suspended = 0L

    private fun TestScope.watch() = AclDropWatch({ testScheduler.currentTime + suspended }, awake = { testScheduler.currentTime })

    private fun TestScope.dropsAt(watch: AclDropWatch): () -> Long? {
        var at: Long? = null
        val wait =
            backgroundScope.async {
                watch.awaitDrop()
                at = testScheduler.currentTime
            }
        runCurrent()
        assertTrue("still waiting for an edge", wait.isActive)
        return { at }
    }

    @Test
    fun aLoneDisconnectIsADropOnceTheConnectIsOverdue() =
        runTest {
            val watch = watch()
            watch.dialStarted()
            val dropped = dropsAt(watch)
            advanceTimeBy(60_000)
            assertEquals(Edge.EVIDENCE, watch.edge(up = false))
            advanceTimeBy(AclDropWatch.GRACE_MS)
            assertEquals("not before the grace is out", null, dropped())
            runCurrent()
            assertEquals(60_000 + AclDropWatch.GRACE_MS, dropped())
        }

    @Test
    fun anUpWithNoConnectIsADropCountedFromTheFirstEdge() =
        runTest {
            val watch = watch()
            watch.dialStarted()
            val dropped = dropsAt(watch)
            assertEquals(Edge.EVIDENCE, watch.edge(up = true))
            advanceTimeBy(200)
            assertEquals(Edge.EVIDENCE, watch.edge(up = false))
            advanceTimeBy(AclDropWatch.GRACE_MS - 200)
            runCurrent()
            assertEquals(AclDropWatch.GRACE_MS, dropped())
        }

    @Test
    fun theGraceIsWholeHoweverLongThePhoneHasSlept() =
        runTest {
            val watch = watch()
            suspended = 600_000 // the elapsed clock is ahead of the awake one for good: the grace must not mix them
            watch.dialStarted()
            val dropped = dropsAt(watch)
            assertEquals(Edge.EVIDENCE, watch.edge(up = true))
            advanceTimeBy(AclDropWatch.GRACE_MS)
            assertEquals("a connect may still come", null, dropped())
            runCurrent()
            assertEquals(AclDropWatch.GRACE_MS, dropped())
        }

    @Test
    fun aSuspendCountsTowardsTheGrace() =
        runTest {
            val watch = watch()
            watch.dialStarted()
            assertEquals(Edge.EVIDENCE, watch.edge(up = true))
            suspended = AclDropWatch.GRACE_MS
            val wait = backgroundScope.async { watch.awaitDrop() }
            runCurrent()
            assertTrue("the connect was due while the phone slept", wait.isCompleted)
        }

    @Test
    fun aConnectTakesTheEdgeBack() =
        runTest {
            val watch = watch()
            val dial = watch.dialStarted()
            assertEquals(Edge.EVIDENCE, watch.edge(up = true))
            watch.connected(dial)
            assertFalse("no edge stands against a link that is up", watch.trailingEdge())
            assertEquals("the live link's own end", Edge.IDLE, watch.edge(up = false))
        }

    @Test
    fun aLinksTrailingDisconnectIsSwallowedOnceAndOnlyOnce() =
        runTest {
            val watch = watch()
            val link = watch.dialStarted()
            watch.connected(link)
            watch.ended(link)
            watch.dialStarted() // the background registration, 0 ms after the link
            advanceTimeBy(535)
            assertEquals(Edge.SWALLOWED, watch.edge(up = false))
            assertEquals("the next one is this dial's", Edge.EVIDENCE, watch.edge(up = false))
        }

    @Test
    fun aDisconnectFiveSecondsAfterOurCloseIsStillTheOldClients() =
        runTest {
            // The P9's: closed at 14:31:29.473, heard at 14:31:34.613, just inside the registration a failed setup waits 5 s for.
            val watch = watch()
            val link = watch.dialStarted()
            watch.connected(link)
            watch.ended(link)
            advanceTimeBy(5_000)
            watch.dialStarted()
            advanceTimeBy(140)
            assertEquals(Edge.SWALLOWED, watch.edge(up = false))
        }

    @Test
    fun aDisconnectHeldThroughASuspendIsStillTheOldClients() =
        runTest {
            val watch = watch()
            val link = watch.dialStarted()
            watch.connected(link)
            watch.ended(link)
            watch.dialStarted()
            advanceTimeBy(100)
            suspended = 600_000 // the puck slept, the phone with it, and the broadcast waited for the next wake
            advanceTimeBy(400)
            assertEquals(Edge.SWALLOWED, watch.edge(up = false))
        }

    @Test
    fun aClientThatEndsInSilenceLeavesTheOneBeforeItsDebt() =
        runTest {
            val watch = watch()
            val link = watch.dialStarted()
            watch.connected(link)
            watch.ended(link)
            watch.ended(watch.dialStarted()) // cut short at once, as by a disarm
            watch.dialStarted()
            assertEquals(Edge.SWALLOWED, watch.edge(up = false))
        }

    @Test
    fun aDisconnectPastWhatIsOwedIsTheNewDials() =
        runTest {
            val watch = watch()
            val link = watch.dialStarted()
            watch.connected(link)
            watch.ended(link)
            watch.dialStarted()
            advanceTimeBy(AclDropWatch.OWED_MS + 1)
            assertEquals(Edge.EVIDENCE, watch.edge(up = false))
        }

    @Test
    fun aClientWhoseDisconnectAlreadyCameOwesNone() =
        runTest {
            val watch = watch()
            val dropped = watch.dialStarted()
            watch.edge(up = false)
            watch.ended(dropped)
            advanceTimeBy(1_000)
            watch.dialStarted() // the first re-registration, inside the grace
            assertEquals("a second lone disconnect is a second drop", Edge.EVIDENCE, watch.edge(up = false))
        }

    @Test
    fun aClientThatNeverHadAnAclOwesNoDisconnect() =
        runTest {
            // The direct dial after arming runs out with no edge, and the puck is pressed a second later.
            val watch = watch()
            watch.ended(watch.dialStarted())
            watch.dialStarted()
            advanceTimeBy(1_000)
            assertEquals(Edge.EVIDENCE, watch.edge(up = false))
        }

    @Test
    fun aClientClosedWithItsAclUpOwesItsDisconnect() =
        runTest {
            val watch = watch()
            val old = watch.dialStarted()
            watch.edge(up = true)
            watch.ended(old)
            watch.dialStarted()
            assertEquals(Edge.SWALLOWED, watch.edge(up = false))
        }

    @Test
    fun anAclThatComesUpClearsWhatTheOldOneOwed() =
        runTest {
            val watch = watch()
            val old = watch.dialStarted()
            watch.connected(old)
            watch.ended(old)
            watch.dialStarted()
            assertEquals(Edge.EVIDENCE, watch.edge(up = true))
            assertEquals(Edge.EVIDENCE, watch.edge(up = false))
        }

    @Test
    fun aClientClosedTwiceLeavesTheDialMadeSinceAlone() =
        runTest {
            val watch = watch()
            val old = watch.dialStarted()
            watch.ended(old)
            watch.dialStarted()
            watch.ended(old) // closeAll, then the channel's own close
            watch.connected(old)
            assertEquals(Edge.EVIDENCE, watch.edge(up = true))
        }

    @Test
    fun aRefusalWaitsASecondForItsEdge() =
        runTest {
            val watch = watch()
            watch.dialStarted()
            val trailing = async { watch.trailingEdge() }
            runCurrent()
            advanceTimeBy(27)
            watch.edge(up = false)
            assertTrue(trailing.await())
            assertEquals(27L, testScheduler.currentTime)
            watch.dialStarted().let(watch::ended)
            watch.dialStarted()
            assertFalse("none came", watch.trailingEdge())
            assertEquals(27L + AclDropWatch.TRAIL_MS, testScheduler.currentTime)
        }
}
