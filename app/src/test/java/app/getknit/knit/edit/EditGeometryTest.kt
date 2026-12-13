package app.getknit.knit.edit

import org.junit.Assert.assertEquals
import org.junit.Test

/** The photo ↔ edited picture mapping a gesture goes through, for every number of quarter turns. */
class EditGeometryTest {
    private val crop = EditRect(50f, 20f, 250f, 120f) // 200 x 100

    @Test
    fun theCropsCornersLandOnTheEditedPicturesCornersTurnedClockwise() {
        // The crop's top-left corner goes to the top-right after a quarter turn clockwise, the bottom-right after a half,
        // the bottom-left after three quarters.
        assertEquals(EditPoint(0f, 0f), EditGeometry.toOutput(50f, 20f, crop, 0))
        assertEquals(EditPoint(100f, 0f), EditGeometry.toOutput(50f, 20f, crop, 1))
        assertEquals(EditPoint(200f, 100f), EditGeometry.toOutput(50f, 20f, crop, 2))
        assertEquals(EditPoint(0f, 200f), EditGeometry.toOutput(50f, 20f, crop, 3))
    }

    @Test
    fun toSourceUndoesToOutputForEveryTurn() {
        for (turns in 0..3) {
            for ((x, y) in listOf(50f to 20f, 250f to 120f, 80f to 110f, 199.5f to 33.25f)) {
                val out = EditGeometry.toOutput(x, y, crop, turns)
                val back = EditGeometry.toSource(out.x, out.y, crop, turns)
                assertEquals("x after $turns turns", x, back.x, 1e-3f)
                assertEquals("y after $turns turns", y, back.y, 1e-3f)
            }
        }
    }

    @Test
    fun aRectangleMapsBothWaysAsARectangle() {
        val rect = EditRect(60f, 30f, 100f, 90f)
        for (turns in 0..3) {
            val shown = EditGeometry.rectToOutput(rect, crop, turns)
            val back = EditGeometry.rectToSource(shown.left, shown.top, shown.right, shown.bottom, crop, turns)
            assertEquals("after $turns turns", rect, back)
        }
        assertEquals(EditRect(30f, 10f, 90f, 50f), EditGeometry.rectToOutput(rect, crop, 1))
    }

    @Test
    fun theOutputSizeIsTheCropsSwappedByAnOddTurn() {
        assertEquals(200 to 100, EditGeometry.outputWidth(crop, 0) to EditGeometry.outputHeight(crop, 0))
        assertEquals(100 to 200, EditGeometry.outputWidth(crop, 3) to EditGeometry.outputHeight(crop, 3))
    }
}
