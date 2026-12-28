@file:OptIn(ExperimentalCoroutinesApi::class) // currentTime / runCurrent / advanceTimeBy are experimental kotlinx APIs

package app.getknit.knit.badge

import app.getknit.knit.badge.BadgeFixtures.HOLDER
import app.getknit.knit.badge.BadgeFixtures.NBF
import app.getknit.knit.badge.BadgeRefresherTest.FakeIssuer
import app.getknit.knit.badge.BadgeRefresherTest.MemoryBadgeJournal
import app.getknit.knit.mesh.spool.DeviceSigner
import app.getknit.knit.mesh.spool.HeldKey
import app.getknit.knit.mesh.spool.TicketRefresherTest.MemoryKeyJournal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When [BadgeRefresher]'s loop wakes: at once for the toggle, a key or a route, and otherwise after its sleep. What one
 * pass does is [BadgeRefresherTest]'s. Wholly on virtual time, the clock included.
 */
class BadgeRefresherLoopTest {
    private val journal = MemoryBadgeJournal()
    private val keys = MemoryKeyJournal()
    private val routes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val script = FakeIssuer()
    private var online = true

    /** The virtual time of every ask. */
    private val asks = mutableListOf<Long>()

    private fun TestScope.refresher() =
        BadgeRefresher(
            journal = journal,
            keys = keys,
            issuer =
                object : BadgeIssuer {
                    override suspend fun issueBadge(
                        origin: String,
                        key: String,
                        sub: ByteArray,
                        device: DeviceSigner?,
                    ): BadgeAnswer {
                        asks += currentTime
                        return script.issueBadge(origin, key, sub, device)
                    }
                },
            selfId = { HOLDER },
            pins = listOf(BadgeKeys.RFC8032_TEST1),
            online = { online },
            routeChanges = routes,
            clock = { START + currentTime },
            random = { n -> ByteArray(n) },
        )

    private suspend fun holdKey() = keys.putKey("relay.example", HeldKey("https://anywhere.example", "kak1_" + "A".repeat(43)))

    @Test
    fun turningTheBadgeOnAsksAtOnce() =
        runTest {
            holdKey()
            refresher().start(backgroundScope)
            advanceTimeBy(MINUTE_MS)
            assertEquals("off: nothing is asked", emptyList<Long>(), asks)

            journal.on.value = true
            runCurrent()
            assertEquals(listOf(MINUTE_MS), asks)
        }

    @Test
    fun aKeyThatArrivesIsAskedAboutAtOnce() =
        runTest {
            journal.on.value = true
            refresher().start(backgroundScope)
            advanceTimeBy(MINUTE_MS)
            assertEquals("no key: nobody to ask", emptyList<Long>(), asks)

            holdKey()
            runCurrent()
            assertEquals(listOf(MINUTE_MS), asks)
        }

    @Test
    fun aRouteSendsTheAskThatWaitedOffline() =
        runTest {
            journal.on.value = true
            holdKey()
            online = false
            refresher().start(backgroundScope)
            advanceTimeBy(MINUTE_MS)
            assertEquals(emptyList<Long>(), asks)

            online = true
            routes.emit(Unit)
            runCurrent()
            assertEquals(listOf(MINUTE_MS), asks)
        }

    @Test
    fun leftAloneItLooksEachQuarterHourAndAsksAgainOnceTheFloorIsOver() =
        runTest {
            journal.on.value = true
            holdKey()
            online = false
            script.script = FakeIssuer.Fixed(BadgeAnswer.NoVerdict("timeout"))
            refresher().start(backgroundScope)
            runCurrent()
            // Back online with no route event: the next look finds it.
            online = true
            advanceTimeBy(BadgeRefresher.MAX_SLEEP_MS)
            assertEquals("still asleep", emptyList<Long>(), asks)
            runCurrent()
            assertEquals(listOf(BadgeRefresher.MAX_SLEEP_MS), asks)

            advanceTimeBy(BadgeRefreshPolicy.FLOOR_MS)
            assertEquals("under an hour since the last ask", 1, asks.size)
            runCurrent()
            assertEquals(listOf(BadgeRefresher.MAX_SLEEP_MS, BadgeRefresher.MAX_SLEEP_MS + BadgeRefreshPolicy.FLOOR_MS), asks)
        }

    @Test
    fun aSecondStartRunsNoSecondLoopAndAStoppedOneCanStartAgain() =
        runTest {
            holdKey()
            val refresher = refresher()
            refresher.start(backgroundScope)
            refresher.start(backgroundScope)
            runCurrent()
            assertEquals("one loop listens for routes", 1, routes.subscriptionCount.value)

            refresher.stop()
            runCurrent()
            assertEquals(0, routes.subscriptionCount.value)
            journal.on.value = true
            advanceTimeBy(2 * BadgeRefresher.MAX_SLEEP_MS)
            assertEquals("stopped", emptyList<Long>(), asks)

            refresher.start(backgroundScope)
            runCurrent()
            assertEquals(listOf(2 * BadgeRefresher.MAX_SLEEP_MS), asks)
        }

    private companion object {
        const val START = (NBF + 3_600) * 1_000
        const val MINUTE_MS = 60_000L
    }
}
