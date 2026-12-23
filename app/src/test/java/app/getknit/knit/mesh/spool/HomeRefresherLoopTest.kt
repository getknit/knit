@file:OptIn(ExperimentalCoroutinesApi::class) // currentTime / runCurrent / advanceTimeBy are experimental kotlinx APIs

package app.getknit.knit.mesh.spool

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When [HomeRefresher]'s loop wakes: at once for the plane, for a route change only while the plane is on, and otherwise
 * after its sleep. What one pass does is [HomeRefresherTest]'s. Wholly on virtual time, the clock included, over a journal
 * in memory: each pass settles the home once, so [Journal.settles] counts the passes.
 */
class HomeRefresherLoopTest {
    private class Journal : HomeJournal {
        var settles = 0
        private var readAt = 0L

        override val home: Flow<String?> = flowOf(PublicSpools.LEGACY_HOST)
        override val directory: Flow<List<PublicSpool>> = flowOf(PublicSpools.BAKED)

        override suspend fun owed(): Set<String> = emptySet()

        override suspend fun owe(conversationId: String) = Unit

        override suspend fun paid(conversationId: String) = Unit

        override suspend fun directoryReadAt(): Long = readAt

        override suspend fun settle(nodeId: String): Pair<String?, String>? {
            settles++
            return null
        }

        override suspend fun putDirectory(
            entries: List<PublicSpool>,
            at: Long,
        ) {
            readAt = at
        }

        override suspend fun markDirectoryRead(at: Long) {
            readAt = at
        }
    }

    private val journal = Journal()
    private val planeOn = MutableStateFlow(true)
    private val routes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var online = true

    /** The virtual time of every read asked for; each one fails, so the next is due [HomeRefresher.RETRY_MS] later. */
    private val reads = mutableListOf<Long>()

    private fun TestScope.refresher() =
        HomeRefresher(
            journal = journal,
            source =
                PublicSpoolSource {
                    reads += currentTime
                    DirectoryRead.Failed("http 503")
                },
            selfId = { "aaaaaaaaaaaaaaaaaaaaaaaaaa" },
            planeOn = planeOn,
            online = { online },
            routeChanges = routes,
            clock = { START + currentTime },
        )

    @Test
    fun thePlaneComingOnWakesItAndARouteChangeWhileOffDoesNot() =
        runTest {
            planeOn.value = false
            refresher().start(backgroundScope)
            runCurrent()
            assertEquals(1, journal.settles)
            assertEquals("nobody listens for routes while off", 0, routes.subscriptionCount.value)
            routes.emit(Unit)
            runCurrent()
            assertEquals(1, journal.settles)

            planeOn.value = true
            runCurrent()
            assertEquals(2, journal.settles)
            assertEquals(listOf(0L), reads)
            assertEquals(1, routes.subscriptionCount.value)
        }

    @Test
    fun aRouteChangeRetriesTheReadThatWaitedOffline() =
        runTest {
            online = false
            refresher().start(backgroundScope)
            runCurrent()
            assertEquals(emptyList<Long>(), reads)
            advanceTimeBy(MINUTE_MS)
            online = true
            routes.emit(Unit)
            runCurrent()
            assertEquals(listOf(MINUTE_MS), reads)

            // It wakes the loop again, but a read that failed is not due for an hour.
            routes.emit(Unit)
            runCurrent()
            assertEquals(3, journal.settles)
            assertEquals(listOf(MINUTE_MS), reads)
        }

    @Test
    fun leftAloneItSleepsAtMostAQuarterHourAndRetriesAFailedReadAfterAnHour() =
        runTest {
            refresher().start(backgroundScope)
            runCurrent()
            assertEquals(1, journal.settles)
            advanceTimeBy(HomeRefresher.MAX_SLEEP_MS)
            assertEquals("still asleep", 1, journal.settles)
            runCurrent()
            assertEquals(2, journal.settles)
            advanceTimeBy(HomeRefresher.RETRY_MS - HomeRefresher.MAX_SLEEP_MS)
            assertEquals(listOf(0L), reads)
            runCurrent()
            assertEquals(listOf(0L, HomeRefresher.RETRY_MS), reads)
        }

    @Test
    fun aSecondStartRunsNoSecondLoopAndAStoppedOneCanStartAgain() =
        runTest {
            val refresher = refresher()
            refresher.start(backgroundScope)
            refresher.start(backgroundScope)
            runCurrent()
            assertEquals(1, journal.settles)

            refresher.stop()
            runCurrent()
            planeOn.value = false
            advanceTimeBy(2 * HomeRefresher.MAX_SLEEP_MS)
            assertEquals("stopped", 1, journal.settles)

            refresher.start(backgroundScope)
            runCurrent()
            assertEquals(2, journal.settles)
        }

    private companion object {
        const val START = 1_800_000_000_000L
        const val MINUTE_MS = 60_000L
    }
}
