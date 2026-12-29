package app.getknit.knit.mesh

import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.mesh.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ResealRuns] and [SecondPasses]: the session-set contract §6, "How a re-seal runs" (revisions 68, 69, 71 and 75). */
class ResealRunsTest {
    private fun dms(count: Int): List<ResealRuns.Candidate> = (1..count).map { ResealRuns.Candidate("m$it", it.toLong()) }

    private fun ids(range: IntRange): List<String> = range.map { "m$it" }

    @Test
    fun aRunSealsTheNewestBatchFirstOldestFirstWithinIt() {
        val runs = ResealRuns(batchSize = 3)
        assertEquals(ids(5..7), runs.begin("p", dms(7)))
        assertTrue(runs.running("p"))
    }

    @Test
    fun theNextBatchIsTheNewestNotYetSealedAndTheRunEndsWhenNoneIsLeft() {
        val runs = ResealRuns(batchSize = 3)
        val first = runs.begin("p", dms(7))
        val awaiting = runs.awaiting().single()
        assertEquals(first.toSet(), awaiting.ids)
        // m6 was acked: the unacked set the caller reads no longer holds it.
        val unacked = dms(7).filter { it.id != "m6" }
        assertEquals(ids(2..4), runs.release("p", awaiting.generation, unacked))
        assertEquals(ids(1..1), runs.release("p", awaiting.generation, unacked))
        assertEquals(emptyList<String>(), runs.release("p", awaiting.generation, unacked))
        assertFalse("nothing left: the run ended", runs.running("p"))
    }

    /** Revision 68: a new run replaces one still going, and a release for the old run seals nothing. */
    @Test
    fun aNewRunReplacesOneStillGoing() {
        val runs = ResealRuns(batchSize = 2)
        runs.begin("p", dms(5))
        val old = runs.awaiting().single().generation
        assertEquals("the new run starts over: the newest again", ids(4..5), runs.begin("p", dms(5)))
        assertEquals(emptyList<String>(), runs.release("p", old, dms(5)))
        assertEquals(1, runs.awaiting().size)
    }

    @Test
    fun anEmptyRunKeepsNothing() {
        val runs = ResealRuns()
        assertEquals(emptyList<String>(), runs.begin("p", emptyList()))
        assertFalse(runs.running("p"))
        assertTrue(runs.awaiting().isEmpty())
    }

    @Test
    fun eachPeersRunIsItsOwn() {
        val runs = ResealRuns(batchSize = 2)
        runs.begin("p", dms(3))
        runs.begin("q", dms(3))
        runs.end("p")
        assertEquals(listOf("q"), runs.awaiting().map { it.peer })
    }

    /** Revision 68: each release hands out the next batch, and only that batch then awaits a ✓✓. */
    @Test
    fun onlyTheLastBatchAwaitsATick() {
        val runs = ResealRuns(batchSize = 3)
        runs.begin("p", dms(9))
        val generation = runs.awaiting().single().generation
        assertEquals(ids(4..6), runs.release("p", generation, dms(9)))
        assertEquals("the second batch alone", ids(4..6).toSet(), runs.awaiting().single().ids)
        assertEquals(ids(1..3), runs.release("p", generation, dms(9)))
        assertEquals("the third batch alone", ids(1..3).toSet(), runs.awaiting().single().ids)
    }

    /** Revision 87: a batch quota holds stays owed, unrecorded, until a pass commits it; no ✓✓ is needed for it. */
    @Test
    fun aHeldFirstBatchStaysOwedUntilCommitted() {
        val runs = ResealRuns(batchSize = 3)
        val generation = runs.start("p")
        assertEquals(ids(3..5), runs.peek("p", generation, dms(5)))
        assertTrue("held: nothing awaits a ✓✓", runs.awaiting().isEmpty())
        assertEquals(listOf("p"), runs.owed().map { it.peer })
        assertEquals("the next pass offers the same batch", ids(3..5), runs.peek("p", generation, dms(5)))
        assertTrue(runs.commit("p", generation, ids(3..5)))
        assertTrue(runs.owed().isEmpty())
        assertEquals(ids(3..5).toSet(), runs.awaiting().single().ids)
    }

    /** D8: a sealed ✓✓ noted for a DM of the last batch marks it ticked; one for another id doesn't. */
    @Test
    fun aNotedTickOnTheLastBatchMarksItTicked() {
        val runs = ResealRuns(batchSize = 3)
        runs.begin("p", dms(5))
        runs.noteTick("p", "m1")
        assertFalse("not in the last batch", runs.awaiting().single().ticked)
        runs.noteTick("p", "m4")
        assertTrue(runs.awaiting().single().ticked)
    }

    /** Revision 69: a carrier may serve a copy within custody's DM TTL plus the skew from its stamp, and no longer. */
    @Test
    fun aCopyIsServableWithinTheCustodyTtlPlusTheSkew() {
        val window = ForwardRepository.DEFAULT_TTL_MS + Protocol.MAX_FUTURE_SKEW_MS
        assertTrue(ResealRuns.servable(frameSentAt = 0L, now = window - 1))
        assertFalse(ResealRuns.servable(frameSentAt = 0L, now = window))
    }

    /**
     * Revision 93: a retry's ids leave a pending pass in place, so a first pass still sealing, which writes its unsealed ids
     * to the pass it holds afterwards, writes them to the one pending.
     */
    @Test
    fun forgetIdsEditsAPendingPassInPlace() {
        val passes = SecondPasses()
        val held = SecondPasses.Pass("p", dueAt = 100L, ids = setOf("a", "b"), windowMs = -1L, replaces = false)
        passes.add(held)
        passes.forgetIds("p", listOf("a"))
        held.unsealed += "b"
        val pending = passes.pendingFor("p").single()
        assertEquals(setOf("b"), pending.ids)
        assertEquals(setOf("b"), pending.unsealed)
    }

    /** Revision 75: each batch's pass is its own, and a later one never replaces one still pending. */
    @Test
    fun aSetBatchsSecondPassIsNeverReplacedByALaterOne() {
        val passes = SecondPasses()
        passes.add(SecondPasses.Pass("p", dueAt = 100L, ids = setOf("a"), windowMs = -1L, replaces = false))
        passes.add(SecondPasses.Pass("p", dueAt = 200L, ids = setOf("b"), windowMs = -1L, replaces = false))
        assertEquals(listOf(setOf("a"), setOf("b")), passes.pendingFor("p").map { it.ids })
        assertEquals(listOf(setOf("a")), passes.takeDue(150L).map { it.ids })
        assertEquals("taken once", emptyList<Set<String>>(), passes.takeDue(150L).map { it.ids })
        assertEquals(listOf(setOf("b")), passes.takeDue(200L).map { it.ids })
    }

    /** FSR §7, unchanged: a classical reset's pass replaces that peer's earlier classical one, and only that. */
    @Test
    fun aClassicalPassReplacesOnlyThePeersEarlierClassicalPass() {
        val passes = SecondPasses()
        passes.add(SecondPasses.Pass("p", dueAt = 100L, ids = setOf("set"), windowMs = -1L, replaces = false))
        passes.add(SecondPasses.Pass("p", dueAt = 100L, ids = setOf("old"), windowMs = 1L, replaces = true))
        passes.add(SecondPasses.Pass("q", dueAt = 100L, ids = setOf("q"), windowMs = 1L, replaces = true))
        passes.add(SecondPasses.Pass("p", dueAt = 200L, ids = setOf("new"), windowMs = 1L, replaces = true))
        assertEquals(listOf(setOf("set"), setOf("new")), passes.pendingFor("p").map { it.ids })
        assertEquals(listOf(setOf("q")), passes.pendingFor("q").map { it.ids })
    }
}
