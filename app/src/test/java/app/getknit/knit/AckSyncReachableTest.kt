package app.getknit.knit

import app.getknit.knit.mesh.AckSync
import app.getknit.knit.mesh.FakeLoopTransport
import app.getknit.knit.mesh.Peer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AckSync.onReachable] over the ticks we already owe: a sighting of their author gives each sealed one a single attempt
 * its backoff would not have made yet. What a sighting does to a parked ride is [AckSyncRideDeadlineTest]'s. The rig is
 * [AckSyncRig.kt]'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AckSyncReachableTest {
    private var clock = 0L
    private val inner = FakeLoopTransport("recip")
    private val recorder = FastSendRecorder(inner)

    @Test
    fun aSightingResendsABackedOffTickAtOnceAndTheNextWaitIsLonger() =
        runTest {
            val ack = ackSyncOn(recorder, "recip", clock = { clock }) { author, ids -> sealedWire("recip", author, ids) }
            ack.owe("m1", "author")
            clock += MINUTE_MS
            ack.retryPending()
            assertEquals("inside the backoff a heartbeat sends nothing", 1, recorder.fastSent.size)

            ack.onReachable(Peer("author"))
            assertEquals("the sighting does", 2, recorder.fastSent.size)
            assertArrayEquals("the same sealed bytes", recorder.fastSent[0].signed, recorder.fastSent[1].signed)

            // The attempt counts as the second, so the wait doubles, and it runs from the sighting.
            clock += 2 * AckSync.RETRY_BASE_MS - 1
            ack.retryPending()
            assertEquals(2, recorder.fastSent.size)
            clock += 1
            ack.retryPending()
            assertEquals(3, recorder.fastSent.size)
        }

    @Test
    fun aSightingResendsOnlyTheSealedTicksOwedToThatAuthor() =
        runTest {
            val ack =
                ackSyncOn(recorder, "recip", clock = { clock }) { author, ids ->
                    if (author == "legacy") null else sealedWire("recip", author, ids)
                }
            ack.owe("m1", "author")
            ack.owe("m2", "other")
            ack.owe("m3", "legacy")
            recorder.fastSent.clear()

            ack.onReachable(Peer("legacy"))
            assertTrue("a cleartext tick keeps to its schedule", recorder.fastSent.isEmpty())
            ack.onReachable(Peer("author"))

            assertArrayEquals(
                sealedWire("recip", "author", listOf("m1")).signed,
                recorder.fastSent.single().signed,
            )
        }

    @Test
    fun aSightingOfALinkedAuthorSendsTheTickOverTheLinkAndOwesItNoMore() =
        runTest(UnconfinedTestDispatcher()) {
            val author = Author("author")
            author.start(backgroundScope)
            val ack = ackSyncOn(recorder, "recip", clock = { clock }) { id, ids -> sealedWire("recip", id, ids) }
            ack.owe("m1", "author")
            inner.connect(author.transport)

            ack.onReachable(Peer("author"))
            assertEquals(listOf("sealed-m1"), author.received().map { it.envelope.id })

            clock += AckSync.RETRY_BASE_MS
            ack.retryPending()
            assertEquals("nothing is left to retry", 1, author.received().size)
            assertEquals("only the first try went best-effort", 1, recorder.fastSent.size)
        }

    /** The author links while the sighting is still sealing a due ride: the link takes the owed tick, once. */
    @Test
    fun aTickALinkSettledDuringTheSightingIsNotSentAgain() =
        runTest(UnconfinedTestDispatcher()) {
            val author = Author("author")
            author.start(backgroundScope)
            recorder.sighted.value = setOf(Peer("author"))
            var ridesParked = false
            lateinit var ack: AckSync
            ack =
                ackSyncOn(recorder, "recip", clock = { clock }, canSeal = { ridesParked }) { id, ids ->
                    if (ridesParked) {
                        inner.connect(author.transport)
                        ack.onNeighborAdded(Peer("author"))
                    }
                    sealedWire("recip", id, ids)
                }
            ack.owe("m1", "author")
            ridesParked = true
            ack.owe("m2", "author")
            assertEquals("the second waits for a ride", 1, ack.ridingFor("author"))
            clock += AckSync.RIDE_HOLD_MS

            ack.onReachable(Peer("author"))

            assertEquals(listOf("sealed-m1", "sealed-m2"), author.received().map { it.envelope.id })
        }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}
