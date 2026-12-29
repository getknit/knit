package app.getknit.knit.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ReceiptRoute]: no ✓✓ toward a set peer goes as the cleartext receipt (the session-set contract §6, revision 174). */
class ReceiptRouteTest {
    @Test
    fun onlyAnAuthorOutsideTheSetGetsTheCleartextReceipt() {
        assertEquals(ReceiptRoute.CLEAR, ReceiptRoute.of(answer = false, inSet = false))
        assertEquals(ReceiptRoute.CLEAR, ReceiptRoute.of(answer = true, inSet = false))
        assertEquals(ReceiptRoute.HOLD_DECLINED, ReceiptRoute.of(answer = true, inSet = true))
        assertEquals(ReceiptRoute.HOLD_WITHHELD, ReceiptRoute.of(answer = false, inSet = true))
    }

    @Test
    fun aStandingThatCantBeReadHoldsTheTick() {
        val inSet = ReceiptRoute.inSet(Result.failure(IllegalStateException("the set store threw")))
        assertTrue("read as in the set", inSet)
        assertEquals("held, never in the clear", ReceiptRoute.HOLD_WITHHELD, ReceiptRoute.of(answer = false, inSet = inSet))
    }
}
