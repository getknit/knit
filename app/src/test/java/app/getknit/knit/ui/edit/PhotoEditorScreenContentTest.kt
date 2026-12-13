package app.getknit.knit.ui.edit

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.edit.EditGeometry
import app.getknit.knit.edit.EditRect
import app.getknit.knit.edit.EditRender
import app.getknit.knit.edit.ImageEdit
import app.getknit.knit.edit.Mark
import app.getknit.knit.ui.redact.ViewTransform
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The editor turns touches into edits in the photo's own pixels, through whatever crop and turn the edit has: a marker
 * line, a box, a crop's corner, a label chosen and removed through accessibility. Each gesture is one step. Leaving with
 * changes asks first. The edits themselves are [ImageEdit]'s (`ImageEditTest`); this pins the mapping from the view.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp")
class PhotoEditorScreenContentTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val photo = Bitmap.createBitmap(PHOTO_WIDTH, PHOTO_HEIGHT, Bitmap.Config.ARGB_8888)
    private var edit by mutableStateOf(ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT))
    private var steps = 0
    private var cancelled = 0

    private fun render(
        start: ImageEdit = ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT),
        busy: Boolean = false,
        tool: EditTool = EditTool.Move,
    ) {
        edit = start
        compose.setContent {
            KnitTheme {
                PhotoEditorScreenContent(
                    photo = photo,
                    edit = edit,
                    canUndo = false,
                    canRedo = false,
                    onChange = { change ->
                        steps++
                        edit = change(edit)
                    },
                    onUndo = {},
                    onRedo = {},
                    onSaveCopy = {},
                    onDone = {},
                    onCancel = { cancelled++ },
                    busy = busy,
                    initialTool = tool,
                )
            }
        }
    }

    /** The edited picture fitted to the node it is drawn in, as the screen fits it; the whole photo while cropping. */
    private fun fitted(cropping: Boolean = false): ViewTransform {
        val size = compose.onNodeWithTag("edit_photo").fetchSemanticsNode().size
        val frame = if (cropping) edit.whole else edit.crop
        return ViewTransform.fit(
            EditGeometry.outputWidth(frame, edit.quarterTurns),
            EditGeometry.outputHeight(frame, edit.quarterTurns),
            size.width.toFloat(),
            size.height.toFloat(),
        )
    }

    /** The view point showing the photo pixel ([x], [y]). */
    private fun viewOf(
        x: Float,
        y: Float,
        cropping: Boolean = false,
    ): Offset {
        val t = fitted(cropping)
        val out = EditGeometry.toOutput(x, y, if (cropping) edit.whole else edit.crop, edit.quarterTurns)
        return Offset(t.toViewX(out.x), t.toViewY(out.y))
    }

    @Test
    fun aDragWithTheMarkerIsOneLineFromWhereTheFingerWentDownToWhereItLifted() {
        render()
        compose.onNodeWithTag("edit_tool_draw").performClick()

        compose.onNodeWithTag("edit_photo").performTouchInput { swipe(viewOf(100f, 100f), viewOf(500f, 300f), durationMillis = 300) }
        compose.waitForIdle()

        assertEquals(1, steps)
        val line = edit.marks.single() as Mark.Stroke
        assertNear(100f, line.points.first().x)
        assertNear(100f, line.points.first().y)
        assertNear(500f, line.points.last().x)
        assertNear(300f, line.points.last().y)
    }

    @Test
    fun aBoxDrawnOnATurnedPhotoCoversThePhotoPixelsTheFingerSwept() {
        render(ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT).rotated())
        compose.onNodeWithTag("edit_tool_box").performClick()

        compose.onNodeWithTag("edit_photo").performTouchInput { swipe(viewOf(200f, 150f), viewOf(400f, 350f), durationMillis = 300) }
        compose.waitForIdle()

        val box = (edit.marks.single() as Mark.Box).rect
        assertNear(200f, box.left)
        assertNear(150f, box.top)
        assertNear(400f, box.right)
        assertNear(350f, box.bottom)
    }

    @Test
    fun theRotateButtonTurnsThePhotoAQuarterAsOneStep() {
        render()

        compose.onNodeWithTag("edit_rotate").performClick()

        assertEquals(1, edit.quarterTurns)
        assertEquals(1, steps)
    }

    @Test
    fun aCropCornerDraggedInIsTheCropOnceApplied() {
        render()
        compose.onNodeWithTag("edit_tool_crop").performClick()

        compose.onNodeWithTag("edit_photo").performTouchInput {
            swipe(viewOf(0f, 0f, cropping = true), viewOf(160f, 120f, cropping = true), durationMillis = 300)
        }
        compose.waitForIdle()
        assertEquals("nothing is cropped until it is applied", 0, steps)
        compose.onNodeWithTag("edit_crop_apply").performClick()

        assertEquals(1, steps)
        assertNear(160f, edit.crop.left)
        assertNear(120f, edit.crop.top)
        assertEquals(PHOTO_WIDTH.toFloat(), edit.crop.right)
        assertEquals(PHOTO_HEIGHT.toFloat(), edit.crop.bottom)
    }

    @Test
    fun aLabelIsAnnouncedAndItsRemoveActionTakesItAway() {
        val (w, h) = EditRender.measure("Hi", Mark.Label.Kind.Text)
        render(ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT).withMark(Mark.Label("Hi", Mark.Label.Kind.Text, 300f, 200f, 60f, 0f, 0, w, h)))

        val node = compose.onNodeWithTag("edit_label_0").fetchSemanticsNode()
        assertTrue(node.config[SemanticsProperties.ContentDescription].single().contains("Hi"))
        assertTrue(node.config[SemanticsActions.CustomActions].single().action())
        compose.waitForIdle()

        assertTrue(edit.marks.isEmpty())
        assertEquals(1, steps)
    }

    @Test
    fun leavingWithNoChangesLeavesAtOnce() {
        render()

        compose.onNodeWithTag("edit_cancel").performClick()

        assertEquals(1, cancelled)
    }

    @Test
    fun leavingWithChangesAsksFirst() {
        render(ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT).rotated())

        compose.onNodeWithTag("edit_cancel").performClick()
        assertEquals("left without asking", 0, cancelled)
        compose.onNodeWithTag("edit_discard").performClick()

        assertEquals(1, cancelled)
    }

    @Test
    fun nothingIsChangedWhileTheEditIsBeingMade() {
        // With the marker chosen, a drag would draw a line were the busy screen not refusing it.
        render(busy = true, tool = EditTool.Draw)

        compose.onNodeWithTag("edit_done").assertIsNotEnabled()
        compose.onNodeWithTag("edit_rotate").assertIsNotEnabled()
        compose.onNodeWithTag("edit_photo").performTouchInput { swipe(viewOf(100f, 100f), viewOf(500f, 300f), durationMillis = 300) }
        compose.waitForIdle()

        assertEquals(0, steps)
        assertEquals(EditRect(0f, 0f, PHOTO_WIDTH.toFloat(), PHOTO_HEIGHT.toFloat()), edit.crop)
    }

    private fun assertNear(
        expected: Float,
        actual: Float,
    ) = assertEquals(expected, actual, NEAR)

    private companion object {
        const val PHOTO_WIDTH = 640
        const val PHOTO_HEIGHT = 480

        /** A view pixel is about two photo pixels here, and a swipe's ends land within a pixel of where they were asked. */
        const val NEAR = 4f
    }
}
