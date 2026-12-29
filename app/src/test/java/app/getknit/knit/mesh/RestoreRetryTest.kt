package app.getknit.knit.mesh

import org.junit.Assert.assertEquals
import org.junit.Test

/** A held restore reset's retry schedule ([MeshManager.RestoreRetry], the pqxdh contract §8, revision 38). */
class RestoreRetryTest {
    /** A decline backs off from a minute, doubling, up to the 6 h floor (the stage 3 crypto review). */
    @Test
    fun aDeclineBacksOffFromAMinuteToTheFloor() {
        assertEquals(T + MIN, MeshManager.RestoreRetry.declineRetryAt(T, 1))
        assertEquals(T + 2 * MIN, MeshManager.RestoreRetry.declineRetryAt(T, 2))
        assertEquals(T + 4 * MIN, MeshManager.RestoreRetry.declineRetryAt(T, 3))
        assertEquals(T + MeshManager.RestoreRetry.MAX_RETRY_MS, MeshManager.RestoreRetry.declineRetryAt(T, 10))
        assertEquals(T + MeshManager.RestoreRetry.MAX_RETRY_MS, MeshManager.RestoreRetry.declineRetryAt(T, 400))
    }

    private companion object {
        const val T = 1_000_000L
        const val MIN = 60_000L
    }
}
