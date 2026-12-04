package app.getknit.knit.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [SeedSendFloor]'s back-off (ADR 2026-12.ajfq, contract revision 4 of #377): each re-send of a seed the member has not
 * acked doubles the wait before the next, 15, 30, 60, 120, 240, then 480 min, and the wait drops back to 15 min on the
 * member's ack of that seed, its committed key request, a new epoch, a new pairwise root or its reset (contract revision
 * 5); a stale ack changes nothing. Root-only sends never count.
 */
class SeedSendFloorTest {
    private val min = 60_000L
    private val root = 7

    /** Sends epoch 1 unacked as often as the floor lets it, from [start], and returns the gaps it had to wait. */
    private fun gaps(
        sends: Int,
        start: SeedSendFloor.Stamp? = null,
    ): List<Long> {
        var last = start
        var now = last?.at ?: 0L
        val waited = mutableListOf<Long>()
        repeat(sends) {
            var next = SeedSendFloor.next(last, now, root, epoch = 1, ackedEpoch = 0)
            var waitedFor = 0L
            while (next == null) {
                now += min
                waitedFor += min
                next = SeedSendFloor.next(last, now, root, epoch = 1, ackedEpoch = 0)
            }
            waited += waitedFor
            last = next
        }
        return waited
    }

    @Test
    fun theFirstSendGoesAtOnceAndEachUnackedResendDoublesTheWaitUpToTheCap() {
        assertEquals(
            listOf(0L, 15 * min, 30 * min, 60 * min, 120 * min, 240 * min, 480 * min, 480 * min, 480 * min),
            gaps(9),
        )
    }

    @Test
    fun theWaitCurveIsAckSyncsAndCapsAtEightHours() {
        assertEquals(SeedSendFloor.BASE_MS, SeedSendFloor.waitAfter(0))
        assertEquals(15 * min, SeedSendFloor.waitAfter(1))
        assertEquals(30 * min, SeedSendFloor.waitAfter(2))
        assertEquals(240 * min, SeedSendFloor.waitAfter(5))
        assertEquals(480 * min, SeedSendFloor.waitAfter(6))
        assertEquals(SeedSendFloor.CAP_MS, SeedSendFloor.waitAfter(Int.MAX_VALUE))
    }

    /** Four unacked sends of epoch 1 made: the next waits 120 min. */
    private val grown = SeedSendFloor.Stamp(at = 0L, root = root, epoch = 1, unacked = 4)

    @Test
    fun theMembersAckDropsTheWaitBackTo15Min() {
        assertNull(SeedSendFloor.next(grown, 15 * min, root, epoch = 1, ackedEpoch = 0))
        val acked = assertOpen(SeedSendFloor.next(grown, 15 * min, root, epoch = 1, ackedEpoch = 1))
        assertEquals("an acked seed counts nothing", 0, acked.unacked)
    }

    @Test
    fun aNewEpochOfOurChainDropsTheWaitBackTo15MinAndCountsAfresh() {
        assertNull(SeedSendFloor.next(grown, 14 * min, root, epoch = 2, ackedEpoch = 1))
        val fresh = assertOpen(SeedSendFloor.next(grown, 15 * min, root, epoch = 2, ackedEpoch = 1))
        assertEquals(1, fresh.unacked)
    }

    @Test
    fun aNewPairwiseRootIsNotHeldBackAtAll() {
        val other = assertOpen(SeedSendFloor.next(grown, 1L, root + 1, epoch = 1, ackedEpoch = 0))
        assertEquals(1, other.unacked)
    }

    @Test
    fun theMembersResetDropsTheWaitBackTo15MinUnderAnUnchangedRoot() {
        assertNull("a reset is never a bypass", SeedSendFloor.next(grown, 14 * min, root, epoch = 1, ackedEpoch = 0, reset = true))
        val forced = assertOpen(SeedSendFloor.next(grown, 15 * min, root, epoch = 1, ackedEpoch = 0, reset = true))
        assertEquals(1, forced.unacked)
    }

    @Test
    fun aRootOnlySendWaits15MinAndCountsNothing() {
        val rootOnly = assertOpen(SeedSendFloor.next(grown, 15 * min, root, epoch = null, ackedEpoch = null))
        assertEquals("the seed's count stands", 4, rootOnly.unacked)
        assertEquals(1, rootOnly.epoch)
        assertNull(SeedSendFloor.next(grown, 14 * min, root, epoch = null, ackedEpoch = null))
    }

    /** The answer to the member's committed key request drops the floor back: it waits 15 min at most (revision 5). */
    @Test
    fun aKeyRequestsAnswerWaitsAtMost15Min() {
        val answer = assertOpen(SeedSendFloor.next(grown, 15 * min, root, epoch = 1, ackedEpoch = 0, reset = true))
        assertEquals(1, answer.unacked)
    }

    /** An ack of an older epoch, or none, leaves the grown floor where it stood: only the stamped seed's ack drops it. */
    @Test
    fun aStaleAckChangesNothing() {
        val stamped = SeedSendFloor.Stamp(at = 0L, root = root, epoch = 3, unacked = 4)
        assertNull(SeedSendFloor.next(stamped, 119 * min, root, epoch = 3, ackedEpoch = 2))
        assertNull(SeedSendFloor.next(stamped, 119 * min, root, epoch = 3, ackedEpoch = 0))
        assertNull(SeedSendFloor.next(stamped, 119 * min, root, epoch = 3, ackedEpoch = null))
        assertEquals(5, assertOpen(SeedSendFloor.next(stamped, 120 * min, root, epoch = 3, ackedEpoch = 2)).unacked)
    }

    private fun assertOpen(stamp: SeedSendFloor.Stamp?): SeedSendFloor.Stamp = checkNotNull(stamp) { "the floor held the send" }
}
