package app.getknit.knit.mesh.crypto.pq

import app.getknit.knit.data.peer.PqWantRow
import app.getknit.knit.mesh.crypto.pq.PqReadiness.PQ_PREKEY_MAX_AGE_MS
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.Protocol
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PqReadiness] (ADR 2026-11.d97g, the pqxdh contract §5 and §7): readiness and the want set, by the frame's own version. */
class PqReadinessTest {
    private val now = 100 * 24 * 60 * 60_000L

    @Test
    fun readyNeedsPostQuantumOnAndAPrekeyNoOlderThanTwentyEightDays() {
        assertTrue(PqReadiness.ready(on = true, heldVersion = now - PQ_PREKEY_MAX_AGE_MS, now = now))
        assertFalse(PqReadiness.ready(on = true, heldVersion = now - PQ_PREKEY_MAX_AGE_MS - 1, now = now))
        assertFalse(PqReadiness.ready(on = true, heldVersion = null, now = now))
        assertFalse(PqReadiness.ready(on = false, heldVersion = now, now = now))
    }

    @Test
    fun aWantIsRaisedForNoFrameAnOlderOneOrAnAgedOneAndNeverForAFarFuturePqv() {
        fun want(
            pqv: Long?,
            held: Long?,
        ) = PqReadiness.want(PqWantRow("p", pqv, held), me = "me", now = now)

        assertEquals("nothing held, no pqv: any frame", PqWant("p", 0), want(pqv = null, held = null))
        assertEquals(PqWant("p", now - 10), want(pqv = now - 10, held = null))
        assertEquals("held below pqv", PqWant("p", now - 10), want(pqv = now - 10, held = now - 20))
        assertNull("held at pqv and fresh", want(pqv = now - 10, held = now - 10))
        val aged = now - PQ_PREKEY_MAX_AGE_MS - 5
        assertEquals("aged: above what is held", PqWant("p", aged + 1), want(pqv = aged, held = aged))
        assertNull("a pqv past the skew wants nothing yet", want(pqv = now + Protocol.MAX_FUTURE_SKEW_MS + 1, held = null))
        assertEquals(PqWant("p", now + Protocol.MAX_FUTURE_SKEW_MS), want(pqv = now + Protocol.MAX_FUTURE_SKEW_MS, held = null))
        assertNull("never ourselves", PqReadiness.want(PqWantRow("me", null, null), me = "me", now = now))
    }

    @Test
    fun theWantSetIsTheKeepSetsAloneAndEmptyWhileOff() =
        runTest {
            val rows = listOf(PqWantRow("kept", 5, null), PqWantRow("stranger", 5, null))

            assertEquals(listOf(PqWant("kept", 5)), PqReadiness.wants(true, rows, "me", now) { it == "kept" })
            assertTrue(PqReadiness.wants(false, rows, "me", now) { true }.isEmpty())
        }
}
