package app.getknit.knit

import app.getknit.knit.mesh.AckSync
import app.getknit.knit.mesh.FakeLoopTransport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AckSync.PENDING_CAP], across many absent authors at once: a group batch over it escalates early, never dropped, and
 * a room ride over it is dropped, never originated. The rig is [AckSyncRig.kt]'s.
 */
class AckSyncCapTest {
    private var clock = 0L
    private val originated = mutableListOf<Pair<String, List<String>>>()

    private val ack =
        ackSyncOn(
            FakeLoopTransport("recip"),
            "recip",
            clock = { clock },
            canSeal = { true },
            originateTick = { author, ids ->
                originated += author to ids
                true
            },
        )

    /** Owes [count] ticks to [author], a millisecond apart, so every id has its own age. */
    private suspend fun oweMany(
        author: String,
        count: Int,
        escalatable: Boolean,
    ) = repeat(count) {
        clock++
        ack.owe("$author-$it", author, escalatable)
    }

    @Test
    fun theCapEscalatesTheOldestBatchEarlyAndDropsNothing() =
        runTest {
            // Fifty each, under a single batch's own limit, so only the total can flush one.
            assertTrue(PER_AUTHOR < AckSync.MAX_BATCH_ACKS)
            assertEquals("whole batches must add up to the cap", 0, AckSync.PENDING_CAP % PER_AUTHOR)
            val authors = List(AckSync.PENDING_CAP / PER_AUTHOR) { "author-$it" }
            authors.dropLast(1).forEach { oweMany(it, PER_AUTHOR, escalatable = true) }
            oweMany(authors.last(), PER_AUTHOR - 1, escalatable = true)
            assertEquals("one under the cap: every batch waits", emptyList<Any>(), originated)

            ack.owe("last", authors.last(), escalatable = true)

            assertEquals("only the batch waiting longest goes", listOf(authors.first()), originated.map { it.first })
            assertEquals(List(PER_AUTHOR) { "${authors.first()}-$it" }, originated.single().second)

            clock += AckSync.TICK_BATCH_DEBOUNCE_MS
            ack.retryPending()
            assertEquals("every id went, once", AckSync.PENDING_CAP, originated.flatMap { it.second }.toSet().size)
            assertEquals(AckSync.PENDING_CAP, originated.sumOf { it.second.size })
        }

    @Test
    fun aRideOverTheCapDropsTheOldestIdAndOriginatesNothing() =
        runTest {
            oweMany("early", 2, escalatable = false)
            oweMany("late", AckSync.PENDING_CAP - 2, escalatable = false)
            assertEquals("at the cap: all are held", 2, ack.ridingFor("early"))
            assertEquals(AckSync.PENDING_CAP - 2, ack.ridingFor("late"))

            oweMany("newest", 1, escalatable = false)
            assertEquals("the oldest id makes room", 1, ack.ridingFor("early"))
            assertEquals("the newcomer is held", 1, ack.ridingFor("newest"))

            clock++
            ack.owe("newest-again", "newest")
            assertEquals("an author's last id goes with its batch", 0, ack.ridingFor("early"))
            assertEquals(AckSync.PENDING_CAP - 2, ack.ridingFor("late"))
            assertEquals(2, ack.ridingFor("newest"))
            assertTrue("a ride is never originated", originated.isEmpty())
        }

    private companion object {
        const val PER_AUTHOR = 50
    }
}
