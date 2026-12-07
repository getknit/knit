package app.getknit.knit.mesh

import app.getknit.knit.mesh.SeedAckLedger.Outcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The seed-ack ledger that keeps the accept pass from repeating the pipeline's ack of one adoption (#387's regression,
 * ADR 2026-12.ajfq's 2026-12-07 amendment). Pure: the pipeline's exits and the pass's read are driven by hand. That the
 * pipeline settles on every exit, and the pass skips its line, is `MeshManagerTest`'s.
 */
@OptIn(ExperimentalCoroutinesApi::class) // runCurrent
class SeedAckLedgerTest {
    @Test
    fun thePassWaitsForATicketInFlightAndTakesWhatItSettledTo() =
        runTest {
            val ledger = SeedAckLedger()
            val ticket = ledger.begin(G, A)

            val pass = async { ledger.awaitAndTake(G, A) }
            runCurrent()
            assertFalse("the pass waits while the seed is in flight", pass.isCompleted)

            ticket.settle(Outcome.Sealed(3))
            assertEquals(Outcome.Sealed(3), pass.await())
            assertNull("the pass took the record", ledger.awaitAndTake(G, A))
        }

    @Test
    fun withNothingInFlightAndNoRecordThePassDoesNotWait() =
        runTest {
            assertNull(SeedAckLedger().awaitAndTake(G, A))
        }

    /** Every exit releases the pass; what each leaves behind differs. */
    @Test
    fun everyExitReleasesThePass() =
        runTest {
            val ledger = SeedAckLedger()
            ledger.begin(G, A).settle(Outcome.Sealed(2))

            // Not committed, or nothing adopted: the earlier record stands.
            ledger.begin(G, A).settle(Outcome.NotAdopted)
            assertEquals(Outcome.Sealed(2), ledger.awaitAndTake(G, A))

            ledger.begin(G, A).settle(Outcome.Sealed(2))
            // A throw or cancellation after an adoption: the ack's fate is unknown, so the record goes.
            ledger.begin(G, A).settle(Outcome.Failed)
            assertNull(ledger.awaitAndTake(G, A))

            ledger.begin(G, A).settle(Outcome.Quiet)
            assertEquals(Outcome.Quiet, ledger.awaitAndTake(G, A))
            ledger.begin(G, A).settle(Outcome.CannotSeal)
            assertEquals(Outcome.CannotSeal, ledger.awaitAndTake(G, A))
        }

    /** The pipeline settles in its `finally` after the ack may already have: the first settle wins. */
    @Test
    fun aTicketSettlesOnce() =
        runTest {
            val ledger = SeedAckLedger()
            val ticket = ledger.begin(G, A)
            ticket.settle(Outcome.Sealed(4))
            ticket.settle(Outcome.Failed)
            assertTrue(ticket.isSettled)
            assertEquals(Outcome.Sealed(4), ledger.awaitAndTake(G, A))
        }

    /** Custody and a link can carry two copies of one seed at once: the pass waits for both, and the last to settle stands. */
    @Test
    fun thePassWaitsForEveryCopyInFlight() =
        runTest {
            val ledger = SeedAckLedger()
            val first = ledger.begin(G, A)
            val second = ledger.begin(G, A)

            val pass = async { ledger.awaitAndTake(G, A) }
            runCurrent()
            first.settle(Outcome.Quiet)
            runCurrent()
            assertFalse("one copy settled is not both", pass.isCompleted)
            second.settle(Outcome.Sealed(5))
            assertEquals("the second copy's settle does not lose to the first's", Outcome.Sealed(5), pass.await())
        }

    @Test
    fun aTicketBegunWhileThePassWaitsIsNotWaitedFor() =
        runTest {
            val ledger = SeedAckLedger()
            val first = ledger.begin(G, A)
            val pass = async { ledger.awaitAndTake(G, A) }
            runCurrent()
            val later = ledger.begin(G, A)
            first.settle(Outcome.Quiet)
            assertEquals(Outcome.Quiet, pass.await())
            assertFalse(later.isSettled)
        }

    @Test
    fun keysAreTheGroupAndTheSender() =
        runTest {
            val ledger = SeedAckLedger()
            ledger.begin(G, A).settle(Outcome.Sealed(1))
            ledger.begin(H, A).settle(Outcome.Quiet)
            ledger.begin(G, B).settle(Outcome.Sealed(7))

            assertEquals(Outcome.Quiet, ledger.awaitAndTake(H, A))
            assertEquals(Outcome.Sealed(7), ledger.awaitAndTake(G, B))
            assertEquals(Outcome.Sealed(1), ledger.awaitAndTake(G, A))
        }

    @Test
    fun aGroupNoLongerHeldTakesItsRecordsWithIt() =
        runTest {
            val ledger = SeedAckLedger()
            ledger.begin(G, A).settle(Outcome.Sealed(1))
            ledger.begin(H, A).settle(Outcome.Sealed(1))
            val inFlight = ledger.begin(G, B)

            ledger.retainGroups(setOf(H))

            assertNull(ledger.awaitAndTake(G, A))
            assertEquals(Outcome.Sealed(1), ledger.awaitAndTake(H, A))
            // A ticket in flight stays until it settles.
            val pass = async { ledger.awaitAndTake(G, B) }
            runCurrent()
            assertFalse(pass.isCompleted)
            inFlight.settle(Outcome.NotAdopted)
            assertNull(pass.await())
        }

    /** Skip only on a sealed ack at the very epoch the pass would ack: never `≥`, never on a held, unsealed or absent one. */
    @Test
    fun thePassSkipsOnlyOnASealedAckAtTheEqualEpoch() {
        assertTrue(SeedAckLedger.sealedAt(Outcome.Sealed(3), 3))
        assertFalse("the pipeline's highest number is not the pass's newest mint", SeedAckLedger.sealedAt(Outcome.Sealed(9), 3))
        assertFalse(SeedAckLedger.sealedAt(Outcome.Sealed(2), 3))
        assertFalse(SeedAckLedger.sealedAt(Outcome.Quiet, 3))
        assertFalse(SeedAckLedger.sealedAt(Outcome.CannotSeal, 3))
        assertFalse(SeedAckLedger.sealedAt(Outcome.Failed, 3))
        assertFalse(SeedAckLedger.sealedAt(null, 3))
    }

    private companion object {
        const val G = "group-g"
        const val H = "group-h"
        const val A = "alice"
        const val B = "bob"
    }
}
