package app.getknit.knit.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Appearance screen's swatch and pattern rows: as few rows as fit, then as even as the choices divide. */
class BalancedPerRowTest {
    @Test
    fun everyChoiceThatFitsSharesOneRow() {
        assertEquals(6, balancedPerRow(count = 6, fit = 6))
        assertEquals(5, balancedPerRow(count = 5, fit = 9))
    }

    @Test
    fun oneShortOfFittingSplitsEvenlyRatherThanLeavingOneAlone() {
        assertEquals(3, balancedPerRow(count = 6, fit = 5))
        assertEquals(3, balancedPerRow(count = 5, fit = 4))
    }

    @Test
    fun moreRowsStayBalanced() {
        assertEquals(2, balancedPerRow(count = 6, fit = 2))
        assertEquals(3, balancedPerRow(count = 8, fit = 3))
    }

    @Test
    fun noRoomStillLaysOutOneAPerRow() {
        assertEquals(1, balancedPerRow(count = 6, fit = 0))
        assertEquals(1, balancedPerRow(count = 0, fit = 4))
    }
}
