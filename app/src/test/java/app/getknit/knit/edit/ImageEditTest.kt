package app.getknit.knit.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The edit model and its history, on the JVM: what changes a photo, where a crop lands, and how undo and redo walk. */
class ImageEditTest {
    private val photo = ImageEdit(400, 300)
    private val dot = Mark.Stroke(listOf(EditPoint(10f, 10f)), color = 0, width = 4f)

    @Test
    fun aFreshEditChangesNothingAndEachToolDoes() {
        assertFalse(photo.changed)
        assertTrue(photo.withMark(dot).changed)
        assertTrue(photo.rotated().changed)
        assertTrue(photo.croppedTo(EditRect(0f, 0f, 200f, 300f)).changed)
        assertFalse(
            "four quarter turns are none",
            photo
                .rotated()
                .rotated()
                .rotated()
                .rotated()
                .changed,
        )
    }

    @Test
    fun aCropIsCutToThePhotoAndSnappedToWholePixels() {
        val edit = photo.croppedTo(EditRect(-20.4f, 10.6f, 150.2f, 320f))

        assertEquals(EditRect(0f, 11f, 150f, 300f), edit.crop)
        assertEquals(150 to 289, edit.outputWidth to edit.outputHeight)
    }

    @Test
    fun aCropTooSmallToSendIsGrownAboutItsCentre() {
        val edit = photo.croppedTo(EditRect(100f, 100f, 102f, 101f))

        assertEquals(ImageEdit.MIN_CROP.toFloat(), edit.crop.width)
        assertEquals(ImageEdit.MIN_CROP.toFloat(), edit.crop.height)
        assertEquals(101f, (edit.crop.left + edit.crop.right) / 2, 1f)
    }

    @Test
    fun aCropGrownAtTheEdgeStaysInsideThePhoto() {
        val edit = photo.croppedTo(EditRect(398f, 299f, 400f, 300f))

        assertEquals(EditRect(384f, 284f, 400f, 300f), edit.crop)
    }

    @Test
    fun anOddNumberOfQuarterTurnsSwapsTheOutputSides() {
        val cropped = photo.croppedTo(EditRect(0f, 0f, 200f, 100f))

        assertEquals(200 to 100, cropped.outputWidth to cropped.outputHeight)
        assertEquals(100 to 200, cropped.rotated().outputWidth to cropped.rotated().outputHeight)
        assertEquals(200 to 100, cropped.rotated().rotated().outputWidth to cropped.rotated().rotated().outputHeight)
    }

    @Test
    fun theTopmostLabelUnderATouchIsFoundTurnedAsItIsDrawn() {
        // 100 wide, 20 tall about (200, 150), turned a quarter: it stands 20 wide and 100 tall.
        val label =
            Mark.Label(
                "hi",
                Mark.Label.Kind.Text,
                200f,
                150f,
                size = 20f,
                rotation = 90f,
                color = 0,
                widthPerSize = 5f,
                heightPerSize = 1f,
            )
        val over = label.copy(x = 205f)
        val edit = photo.withMark(label).withMark(dot).withMark(over)

        assertEquals("the later label is on top", 2, edit.labelAt(200f, 190f, slop = 0f))
        assertEquals(0, edit.copy(marks = listOf(label, dot)).labelAt(200f, 190f, slop = 0f))
        assertNull("beside the turned label", edit.copy(marks = listOf(label)).labelAt(245f, 150f, slop = 0f))
        assertEquals("within the slop", 0, edit.copy(marks = listOf(label)).labelAt(215f, 150f, slop = 6f))
    }

    @Test
    fun marksAreReplacedAndRemovedByIndexAndAnIndexOutOfRangeChangesNothing() {
        val box = Mark.Box(EditRect(0f, 0f, 10f, 10f), color = 1)
        val edit = photo.withMark(dot).withMark(box)

        assertEquals(listOf(box, box), edit.replacingMark(0, box).marks)
        assertEquals(listOf(box), edit.removingMark(0).marks)
        assertSame(edit, edit.removingMark(5))
        assertSame(edit, edit.replacingMark(-1, box))
    }

    @Test
    fun undoAndRedoWalkTheHistoryAndANewChangeDropsWhatWasUndone() {
        val a = photo.withMark(dot)
        val b = a.rotated()
        val history = EditHistory.of(400, 300).push(a).push(b)

        assertEquals(b, history.current)
        assertEquals(a, history.undo().current)
        assertEquals(photo, history.undo().undo().current)
        assertFalse(history.undo().undo().canUndo)
        assertEquals(b, history.undo().redo().current)
        assertFalse(history.canRedo)

        val c = a.croppedTo(EditRect(0f, 0f, 100f, 100f))
        val branched = history.undo().push(c)
        assertEquals(c, branched.current)
        assertFalse("the undone turn is gone", branched.canRedo)
        assertEquals(listOf(photo, a, c), branched.states)
    }

    @Test
    fun aChangeThatChangesNothingIsNotAStep() {
        val history = EditHistory.of(400, 300)

        assertSame(history, history.push(photo))
    }

    @Test
    fun pastTheLimitTheOldestStatesGo() {
        var history = EditHistory.of(400, 300)
        repeat(EditHistory.MAX_STATES + 5) { i -> history = history.push(photo.withMark(dot.copy(width = i + 1f))) }

        assertEquals(EditHistory.MAX_STATES, history.states.size)
        assertEquals(EditHistory.MAX_STATES + 5f, (history.current.marks.single() as Mark.Stroke).width)
        assertTrue("the photo as opened is out of reach", history.states.none { !it.changed })
    }
}
