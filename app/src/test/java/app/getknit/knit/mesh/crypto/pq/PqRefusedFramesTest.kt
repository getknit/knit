package app.getknit.knit.mesh.crypto.pq

import app.getknit.knit.mesh.crypto.pq.PqRefusedFrames.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PqRefusedFramesTest {
    /** A second copy of one refused frame is no first sight; another sender's frame of the same id is (F5). */
    @Test
    fun eachFrameCountsOncePerSender() {
        val frames = PqRefusedFrames(maxSenders = 4, perSender = 4)
        assertEquals(Turn.FIRST, frames.claim("alice", "f1", T))
        frames.settle("alice", "f1")
        assertEquals(Turn.NONE, frames.claim("alice", "f1", T))
        assertEquals(Turn.FIRST, frames.claim("bob", "f1", T))
    }

    /**
     * Settled versus deferred (the stage 3 crypto review): a settled frame's copies run nothing; a deferred one's run again,
     * uncounted, from its retry-not-before on — never before it, unless forced — and a run in flight holds it.
     */
    @Test
    fun aDeferredFrameRunsAgainFromItsRetryNotBeforeAndASettledOneNever() {
        val frames = PqRefusedFrames(maxSenders = 4, perSender = 4)
        assertEquals(Turn.FIRST, frames.claim("alice", "f1", T))
        assertEquals("in flight", Turn.NONE, frames.claim("alice", "f1", T))
        frames.defer("alice", "f1", T + MIN)
        assertEquals("inside the minute", Turn.NONE, frames.claim("alice", "f1", T + MIN - 1))
        assertEquals(Turn.RETRY, frames.claim("alice", "f1", T + MIN))
        frames.defer("alice", "f1", T + 2 * MIN)
        assertEquals("forced: what it waited on changed", Turn.RETRY, frames.claim("alice", "f1", T, force = true))
        frames.settle("alice", "f1")
        assertEquals(Turn.NONE, frames.claim("alice", "f1", T + DAY, force = true))
    }

    /**
     * A `settleAll` (a reset to the sender sealed on another run) landing while a frame's run is in flight wins over that
     * run's deferral: the frame stays settled, its copies and a forced retry run nothing, and the defer says so, so the
     * caller owes nothing for it. A frame not settled still defers.
     */
    @Test
    fun aDeferAfterSettleAllLeavesTheFrameSettled() {
        val frames = PqRefusedFrames(maxSenders = 4, perSender = 4)
        assertEquals(Turn.FIRST, frames.claim("alice", "f1", T))
        frames.settleAll("alice")
        assertFalse("settled: not deferred", frames.defer("alice", "f1", T + MIN))
        assertTrue(frames.settled("alice", "f1"))
        assertEquals(Turn.NONE, frames.claim("alice", "f1", T + DAY))
        assertEquals(Turn.NONE, frames.claim("alice", "f1", T + DAY, force = true))

        assertEquals(Turn.FIRST, frames.claim("alice", "f2", T))
        assertTrue("in flight, not settled: deferred", frames.defer("alice", "f2", T + MIN))
        assertEquals(Turn.RETRY, frames.claim("alice", "f2", T + MIN))
    }

    /** Past a sender's bound its own oldest goes first, so a copy of it counts again, and the newest stays. */
    @Test
    fun aSendersOldestGoesPastItsBound() {
        val frames = PqRefusedFrames(maxSenders = 4, perSender = 2)
        listOf("f1", "f2", "f3").forEach { assertEquals(Turn.FIRST, frames.claim("alice", it, T)) }
        assertEquals(Turn.FIRST, frames.claim("alice", "f1", T))
        assertEquals(Turn.NONE, frames.claim("alice", "f3", T))
    }

    /** One fork's flood of fresh ids evicts only its own entries: another peer's refused frame still counts once. */
    @Test
    fun oneSendersFloodNeverEvictsAnothers() {
        val frames = PqRefusedFrames(maxSenders = 4, perSender = 2)
        assertEquals(Turn.FIRST, frames.claim("carol", "c1", T))
        repeat(100) { assertEquals(Turn.FIRST, frames.claim("mallory", "m$it", T)) }
        assertEquals("carol's entry survives", Turn.NONE, frames.claim("carol", "c1", T))
    }

    /** Past the sender bound the least recently refused sender goes: its id counts again, a recent one's not. */
    @Test
    fun theLeastRecentlyRefusedSenderGoesPastTheSenderBound() {
        val frames = PqRefusedFrames(maxSenders = 2, perSender = 4)
        assertEquals(Turn.FIRST, frames.claim("a", "a1", T))
        assertEquals(Turn.FIRST, frames.claim("b", "b1", T))
        assertEquals(Turn.NONE, frames.claim("a", "a1", T))
        assertEquals(Turn.FIRST, frames.claim("c", "c1", T))
        assertEquals("a was refused since b", Turn.NONE, frames.claim("a", "a1", T))
        assertEquals("b went first", Turn.FIRST, frames.claim("b", "b1", T))
    }

    private companion object {
        const val T = 1_000_000L
        const val MIN = 60_000L
        const val DAY = 24 * 60 * MIN
    }
}
