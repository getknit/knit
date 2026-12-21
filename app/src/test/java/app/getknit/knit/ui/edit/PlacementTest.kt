package app.getknit.knit.ui.edit

import app.getknit.knit.edit.EditRect
import app.getknit.knit.edit.ImageEdit
import app.getknit.knit.ui.redact.ViewTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where a new label goes. A view squeezed to no room (the bars and a keyboard in landscape) fits the photo at a scale of
 * 0, and every point it maps is NaN: no place is made from it, and a label is never placed at one.
 */
class PlacementTest {
    private val whole = EditRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat())

    @Test
    fun aViewWithNoHeightMakesNoPlace() {
        val fit = ViewTransform.fit(WIDTH, HEIGHT, VIEW_WIDTH, 0f)

        assertEquals("the fit a 0 px view gives", 0f, fit.scale)
        assertNull(Placement.inView(VIEW_WIDTH, 0f, fit, whole, 0))
        assertNull(Placement.inView(0f, VIEW_WIDTH, ViewTransform.fit(WIDTH, HEIGHT, 0f, VIEW_WIDTH), whole, 0))
    }

    @Test
    fun aViewWithRoomPlacesAtItsMiddleAFifthOfItsShortSideTall() {
        val fit = ViewTransform.fit(WIDTH, HEIGHT, VIEW_WIDTH, VIEW_WIDTH)

        val at = checkNotNull(Placement.inView(VIEW_WIDTH, VIEW_WIDTH, fit, whole, 0))

        assertEquals(WIDTH / 2f, at.x, NEAR)
        assertEquals(HEIGHT / 2f, at.y, NEAR)
        assertEquals(VIEW_WIDTH / 5 / fit.scale, at.size, NEAR)
        assertEquals(0f, at.rotation, NEAR)
    }

    @Test
    fun aPlaceThatIsNotANumberIsNotAPlace() {
        assertTrue(Placement.middleOf(ImageEdit(WIDTH, HEIGHT)).isFinite())
        assertFalse(Placement(Float.NaN, 1f, 1f, 0f).isFinite())
        assertFalse(Placement(1f, 1f, Float.POSITIVE_INFINITY, 0f).isFinite())
        assertFalse(Placement(1f, 1f, 0f, 0f).isFinite())
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 480
        const val VIEW_WIDTH = 1080f
        const val NEAR = 0.001f
    }
}
