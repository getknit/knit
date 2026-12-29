package app.getknit.knit.mesh

import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.mesh.ResendQuota.WaitKind.BATCH
import app.getknit.knit.mesh.ResendQuota.WaitKind.RETRY
import app.getknit.knit.mesh.ResendQuota.WaitKind.START
import app.getknit.knit.mesh.protocol.Protocol
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ResendQuota]: the session-set contract §6's quota hold on re-sent copies (revisions 86 to 91). */
class ResendQuotaTest {
    /** The `resent_copies` and `resend_waits` tables' semantics in memory. */
    private class MemoryStore : ResendQuota.Store {
        val rows = HashMap<String, Long>()
        val waits = ArrayList<ResendQuota.Wait>()
        private var seq = 0L

        override suspend fun record(
            tag: String,
            at: Long,
        ) {
            rows[tag] = maxOf(rows[tag] ?: Long.MIN_VALUE, at)
        }

        override suspend fun live(now: Long): Set<String> =
            rows.filterValues { it >= now - WINDOW && it <= now + Protocol.MAX_FUTURE_SKEW_MS }.keys.toSet()

        override suspend fun waits(): List<ResendQuota.Wait> = waits.toList()

        override suspend fun addWait(
            peer: String,
            kind: ResendQuota.WaitKind,
            ids: List<String>,
            at: Long,
        ): Long = (++seq).also { waits += ResendQuota.Wait(it, peer, kind, ids, at) }

        override suspend fun updateWait(
            seq: Long,
            ids: List<String>,
        ) {
            waits.replaceAll { if (it.seq == seq) it.copy(ids = ids) else it }
        }

        override suspend fun removeWait(seq: Long) {
            waits.removeAll { it.seq == seq }
        }

        override suspend fun removeWaitsOf(peer: String) {
            waits.removeAll { it.peer == peer }
        }

        // Every id a test holds counts as still owed.
        override suspend fun owedTo(peer: String): Set<String> = waits.filter { it.peer == peer }.flatMapTo(HashSet()) { it.ids }
    }

    private val store = MemoryStore()
    private val quota = ResendQuota(store)

    private fun ids(
        prefix: String,
        range: IntRange,
    ) = range.map { "$prefix$it" }

    /** Seals [ids] as a pass would: each copy recorded at [at]. */
    private suspend fun seal(
        ids: List<String>,
        at: Long,
    ) = ids.forEach { quota.recordCopy(ME, it, at) }

    private suspend fun queued() = quota.waits().map { it.peer to it.kind }

    @Test
    fun theLimitIsHalfACarriersPerSenderQuota() {
        assertEquals(ForwardRepository.DEFAULT_MAX_PER_SENDER / 2, ResendQuota.LIMIT)
    }

    @Test
    fun aTagIsOurNodeAndTheIdHashedAndNamesNoPeer() {
        val tag = ResendQuota.tag(ME, "m1")
        assertEquals(64, tag.length)
        assertEquals(tag, ResendQuota.tag(ME, "m1"))
        assertNotEquals(tag, ResendQuota.tag("other", "m1"))
    }

    /**
     * A backlog toward two set peers: their batches fill the hold at 100, the next of either waits, and both go again as
     * the copies age out past custody's DM TTL plus the skew, first held first.
     */
    @Test
    fun aBacklogTowardTwoPeersHoldsAtTheLimitAndGoesAsCopiesAgeOut() =
        runTest {
            assertTrue(quota.admit("b", BATCH, ME, ids("b", 1..50), T0))
            seal(ids("b", 1..50), T0)
            assertTrue(quota.admit("c", BATCH, ME, ids("c", 1..50), T0))
            seal(ids("c", 1..50), T0)
            assertEquals(ResendQuota.LIMIT, quota.liveCount(T0))

            assertFalse("b's next batch waits", quota.admit("b", BATCH, ME, ids("b", 51..60), T0 + 1))
            assertFalse("so does c's, behind it", quota.admit("c", BATCH, ME, ids("c", 51..55), T0 + 1))
            assertEquals(listOf("b" to BATCH, "c" to BATCH), queued())

            val aged = T0 + WINDOW + 1
            assertFalse("c never overtakes b", quota.admit("c", BATCH, ME, ids("c", 51..55), aged))
            assertTrue("b, held first, goes first", quota.admit("b", BATCH, ME, ids("b", 51..60), aged))
            assertTrue("then c", quota.admit("c", BATCH, ME, ids("c", 51..55), aged))
            assertTrue(quota.waits().isEmpty())
        }

    /** Revision 87: the test is on the union of live ids and the batch's: an id already live takes no new slot. */
    @Test
    fun aBatchCountsOnlyItsIdsNotLiveAlready() =
        runTest {
            seal(ids("m", 1..99), T0)
            assertTrue("one new id fits: 100", quota.admit("b", BATCH, ME, ids("m", 90..100), T0))
            assertFalse("a second new id doesn't", quota.admit("c", BATCH, ME, listOf("x"), T0))
        }

    /** Revision 88: with a batch held, a batch whose ids are all live already waits its turn behind it. */
    @Test
    fun aBatchOfLiveIdsWaitsItsTurnBehindAHeldBatch() =
        runTest {
            seal(ids("m", 1..100), T0)
            assertTrue("with none held it goes at once", quota.admit("c", BATCH, ME, ids("m", 1..10), T0))
            assertFalse(quota.admit("b", BATCH, ME, listOf("new"), T0))
            assertFalse("held behind b", quota.admit("c", BATCH, ME, ids("m", 1..10), T0))
            assertEquals(listOf("b" to BATCH, "c" to BATCH), queued())
        }

    /** Revision 91: the queue is read back from the store after a restart, and a batch of live ids still waits behind it. */
    @Test
    fun afterARestartABatchOfLiveIdsStillWaitsBehindAHeldBatch() =
        runTest {
            seal(ids("m", 1..100), T0)
            assertFalse(quota.admit("b", BATCH, ME, listOf("new"), T0))
            val restarted = ResendQuota(store)
            assertEquals(listOf("b" to BATCH), restarted.waits().map { it.peer to it.kind })
            assertFalse("held behind b", restarted.admit("c", BATCH, ME, ids("m", 1..10), T0 + 1))
            assertEquals(listOf("b", "c"), store.waits.map { it.peer })
        }

    /** Revision 92: the head is the first wait that can go now; one stalled keeps its place and is passed over. */
    @Test
    fun aStalledHeadIsPassedOverAndKeepsItsPlace() =
        runTest {
            seal(ids("m", 1..100), T0)
            assertFalse(quota.admit("b", BATCH, ME, listOf("new"), T0))
            quota.markStalled(setOf(quota.waits().single().seq))
            assertTrue("no wait able to go: a batch of live ids goes", quota.admit("c", BATCH, ME, ids("m", 1..10), T0))
            assertEquals("a second pass's live id goes too", setOf("m1"), quota.fitting(ME, listOf("m1"), T0))
            quota.markStalled(emptySet())
            assertFalse("able again: it heads the queue", quota.admit("c", BATCH, ME, ids("m", 1..10), T0))
            assertEquals(listOf("b" to BATCH, "c" to BATCH), queued())
        }

    /** Revision 92: ids that went by another path leave their wait, which keeps its place while any is left. */
    @Test
    fun idsThatWentLeaveTheirWaitInPlace() =
        runTest {
            quota.hold("b", RETRY, listOf("r1", "r2"), T0)
            quota.hold("c", RETRY, listOf("q1"), T0)
            quota.forget("b", RETRY, listOf("r1"))
            assertEquals(listOf("b" to RETRY, "c" to RETRY), queued())
            quota.forget("b", RETRY, listOf("r2"))
            assertEquals(listOf("c" to RETRY), queued())
        }

    /**
     * Revisions 87 and 88: a batch whose ids are all live takes no slot, so with no batch held it goes even while the count
     * is past the limit (here by a late first send, which is never held).
     */
    @Test
    fun aBatchOfLiveIdsGoesPastTheLimitWhileNoneIsHeld() =
        runTest {
            seal(ids("m", 1..ResendQuota.LIMIT + 1), T0)
            assertEquals(ResendQuota.LIMIT + 1, quota.liveCount(T0))
            assertTrue(quota.admit("c", BATCH, ME, ids("m", 1..10), T0))
            assertFalse("a new id still waits", quota.admit("c", BATCH, ME, listOf("new"), T0))
        }

    /**
     * A sealed id is live through its own second pass, so that pass always fits it, with the count at the limit and a
     * batch held: only ids that never sealed can be left over for a retry.
     */
    @Test
    fun aSealedIdAlwaysFitsItsSecondPassEvenAtTheLimit() =
        runTest {
            seal(ids("s", 1..ResendQuota.LIMIT), T0)
            assertFalse(quota.admit("b", BATCH, ME, listOf("new"), T0))
            val secondPass = T0 + 11 * 60_000L
            assertEquals(setOf("s1", "s2"), quota.fitting(ME, listOf("s1", "s2", "never-sealed"), secondPass))
        }

    /** Revision 87: a copy stamped more than the skew ahead of our clock isn't live, one within it is. */
    @Test
    fun aCopyStampedAheadByMoreThanTheSkewIsNotLive() =
        runTest {
            quota.recordCopy(ME, "ahead", T0 + Protocol.MAX_FUTURE_SKEW_MS + 1)
            quota.recordCopy(ME, "near", T0 + Protocol.MAX_FUTURE_SKEW_MS)
            assertEquals(1, quota.liveCount(T0))
        }

    /** Revision 87: a copy ages out at custody's DM TTL plus the skew. */
    @Test
    fun aCopyAgesOutAtTheTtlPlusTheSkew() =
        runTest {
            quota.recordCopy(ME, "m", T0)
            assertEquals(1, quota.liveCount(T0 + WINDOW))
            assertEquals(0, quota.liveCount(T0 + WINDOW + 1))
        }

    /** What's admitted counts at once, before its copies are recorded, and only for one pass if they never are. */
    @Test
    fun anAdmittedBatchCountsUntilItsCopiesAreRecorded() =
        runTest {
            assertTrue(quota.admit("b", BATCH, ME, ids("b", 1..60), T0))
            assertFalse("the admitted 60 count", quota.admit("c", BATCH, ME, ids("c", 1..50), T0))
            assertTrue("a pass on, unsealed ids count no more", quota.admit("c", BATCH, ME, ids("c", 1..50), T0 + ResendQuota.RESERVE_MS))
        }

    /**
     * Revisions 88 and 90: a second pass seals its ids already live, and new ones while they fit with no batch held; the
     * rest are for a wait.
     */
    @Test
    fun aSecondPassSealsLiveIdsAndNewOnesOnlyWhileTheyFitWithNoneHeld() =
        runTest {
            seal(ids("m", 1..98), T0)
            assertEquals(setOf("m1", "n1", "n2"), quota.fitting(ME, listOf("m1", "n1", "n2", "n3"), T0))

            assertFalse(quota.admit("b", BATCH, ME, listOf("x"), T0))
            assertEquals("a batch held: live ids only", setOf("m2"), quota.fitting(ME, listOf("m2", "n4"), T0))
        }

    /** Revision 91: held ids merge into one wait per peer and kind, keeping its place; a peer's waits go together. */
    @Test
    fun heldIdsMergeIntoTheirWaitAndAPeersWaitsGoTogether() =
        runTest {
            seal(ids("m", 1..100), T0)
            quota.hold("b", RETRY, listOf("r1"), T0)
            assertFalse(quota.admit("c", START, ME, listOf("s1"), T0))
            quota.hold("b", RETRY, listOf("r2", "r1"), T0)
            assertEquals(listOf("b" to RETRY, "c" to START), queued())
            assertEquals(listOf("r1", "r2"), quota.waits().first().ids)
            quota.drop("b")
            assertEquals(listOf("c" to START), queued())
        }

    /** A wait admitted with ids left keeps its place and owes only those; with none left it goes. */
    @Test
    fun anAdmittedWaitKeepsOwingWhatItHasLeftInItsPlace() =
        runTest {
            seal(ids("m", 1..60), T0)
            assertFalse(quota.admit("b", START, ME, ids("s", 1..50), T0, waiting = ids("s", 1..60)))
            assertFalse(quota.admit("c", BATCH, ME, listOf("x"), T0))
            val later = T0 + WINDOW + 1
            assertTrue(quota.admit("b", START, ME, ids("s", 1..50), later, waiting = ids("s", 1..60)))
            assertEquals(listOf("b" to START, "c" to BATCH), queued())
            assertEquals(ids("s", 51..60), quota.waits().first().ids)
        }

    private companion object {
        const val ME = "me"
        const val T0 = 1_800_000_000_000L
        const val WINDOW = ForwardRepository.DEFAULT_TTL_MS + Protocol.MAX_FUTURE_SKEW_MS
    }
}
