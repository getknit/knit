package app.getknit.knit.ui.edit

import android.graphics.Bitmap
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.edit.EditGeometry
import app.getknit.knit.edit.EditRect
import app.getknit.knit.edit.EditRender
import app.getknit.knit.edit.ImageEdit
import app.getknit.knit.edit.Mark
import app.getknit.knit.ui.preview.RequestedWindowSize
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

    /** The Text dialog holds a field: sized as a phone sizes it, or it is measured anew on every pass and never idles. */
    @get:Rule
    val windows = RequestedWindowSize()

    private val photo = Bitmap.createBitmap(PHOTO_WIDTH, PHOTO_HEIGHT, Bitmap.Config.ARGB_8888)
    private var edit by mutableStateOf(ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT))
    private var steps = 0
    private var cancelled = 0

    private var savesAsked = 0

    /** Backs the editor let through to what is under it: the chat, which leaves on Back. */
    private var backsToTheChat = 0
    private var back: OnBackPressedDispatcher? = null

    private fun render(
        start: ImageEdit = ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT),
        busy: Boolean = false,
        tool: EditTool = EditTool.Move,
        savingCopy: Boolean = false,
        modifier: Modifier = Modifier,
        direction: LayoutDirection = LayoutDirection.Ltr,
        setContent: (@Composable () -> Unit) -> Unit = compose::setContent,
    ) {
        edit = start
        setContent {
            KnitTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                    // Registered before the editor's, as the chat's own handlers are, so it hears only a Back the editor
                    // lets through.
                    BackHandler { backsToTheChat++ }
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
                        onSaveCopy = { savesAsked++ },
                        onDone = {},
                        onCancel = { cancelled++ },
                        modifier = modifier,
                        busy = busy,
                        savingCopy = savingCopy,
                        initialTool = tool,
                    )
                }
            }
        }
    }

    private fun pressBack() {
        compose.runOnUiThread { checkNotNull(back).onBackPressed() }
        compose.waitForIdle()
    }

    private fun typeLabel(text: String) {
        compose.onNodeWithTag("edit_tool_text").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("edit_text_field").performTextInput(text)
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

    /** The canvas draws from the left in either direction; a label's node sits where the label is drawn, RTL included. */
    @Test
    fun aLabelsNodeSitsOverTheLabelRightToLeft() {
        val (w, h) = EditRender.measure("Hi", Mark.Label.Kind.Text)
        render(
            ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT).withMark(Mark.Label("Hi", Mark.Label.Kind.Text, 150f, 120f, 60f, 0f, 0, w, h)),
            direction = LayoutDirection.Rtl,
        )

        val canvas = compose.onNodeWithTag("edit_photo").fetchSemanticsNode().boundsInRoot
        val node = compose.onNodeWithTag("edit_label_0").fetchSemanticsNode().boundsInRoot
        val drawn = viewOf(150f, 120f)

        assertEquals(drawn.x, node.center.x - canvas.left, NEAR)
        assertEquals(drawn.y, node.center.y - canvas.top, NEAR)
    }

    /** A Discard question with nothing left to lose (all undone, or saved state from an earlier edit) is not drawn. */
    @Test
    fun theDiscardQuestionIsOnlyAskedWhileThereAreChanges() {
        render(ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT).rotated())
        compose.onNodeWithTag("edit_cancel").performClick()
        compose.onNodeWithTag("edit_discard").assertExists()

        edit = ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT)
        compose.waitForIdle()

        compose.onNodeWithTag("edit_discard").assertDoesNotExist()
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

    @Test
    fun backWhileTheEditIsBeingMadeStaysInTheEditor() {
        // Done pressed: the edit is encoded and put in the staged photo's place, on the chat's scope.
        render(ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT).rotated(), busy = true)

        pressBack()

        assertEquals("Back left the chat, and the edit with it", 0, backsToTheChat)
        assertEquals(0, cancelled)
    }

    @Test
    fun backWithNoChangesLeavesTheEditorAndNotTheChat() {
        render()

        pressBack()

        assertEquals(1, cancelled)
        assertEquals(0, backsToTheChat)
    }

    /**
     * In landscape, the bars and a keyboard can leave the photo no room at all. A label placed then goes to the middle of
     * the photo: placed where a 0 px view's middle maps to, it was NaN everywhere, and its node threw.
     */
    @Test
    fun aLabelAddedWhileThePhotoHasNoRoomGoesToThePhotosMiddle() {
        render(modifier = Modifier.height(SQUEEZED))
        assertEquals(
            "the photo still had room",
            0,
            compose
                .onNodeWithTag("edit_photo")
                .fetchSemanticsNode()
                .size.height,
        )

        typeLabel("Meet here")
        compose.onNodeWithTag("edit_text_add").performClick()
        compose.waitForIdle()

        val label = edit.marks.single() as Mark.Label
        assertEquals(PHOTO_WIDTH / 2f, label.x)
        assertEquals(PHOTO_HEIGHT / 2f, label.y)
        assertTrue("size ${label.size}", label.size.isFinite() && label.size > 0f)
        compose.onNodeWithTag("edit_label_0").assertExists()
    }

    @Test
    fun theTextBeingTypedOutlivesATurnOfThePhone() {
        val restoration = StateRestorationTester(compose)
        render(setContent = restoration::setContent)
        typeLabel("Meet here")

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithTag("edit_text_field").assertTextContains("Meet here")
        compose.onNodeWithTag("edit_text_add").performClick()
        compose.waitForIdle()
        assertEquals("Meet here", (edit.marks.single() as Mark.Label).text)
    }

    @Test
    fun theKeyboardsDoneKeyAddsTheText() {
        render()
        typeLabel("Meet here")

        compose.onNodeWithTag("edit_text_field").performImeAction()
        compose.waitForIdle()

        assertEquals("Meet here", (edit.marks.single() as Mark.Label).text)
        compose.onNodeWithTag("edit_text_field").assertDoesNotExist()
    }

    @Test
    fun theTextFieldTakesTheKeyboardWhenTheDialogOpens() {
        render()

        compose.onNodeWithTag("edit_tool_text").performClick()

        compose.onNodeWithTag("edit_text_field").assertIsFocused()
    }

    /**
     * An undo with the crop tool open makes a new draft; a drag after it moves the crop drawn, not one gone. The gesture
     * loop starts at the first touch, so the photo is touched before the undo, as a person would have.
     */
    @Test
    fun aCropDraggedAfterAnUndoIsTheCropApplied() {
        render(ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT).croppedTo(EditRect(200f, 100f, 600f, 400f)), tool = EditTool.Crop)
        compose.onNodeWithTag("edit_photo").performTouchInput { click(viewOf(400f, 250f, cropping = true)) }
        compose.waitForIdle()
        // The crop undone, as EditHistory would hand it back.
        edit = ImageEdit(PHOTO_WIDTH, PHOTO_HEIGHT)
        compose.waitForIdle()

        compose.onNodeWithTag("edit_photo").performTouchInput {
            swipe(viewOf(0f, 0f, cropping = true), viewOf(160f, 120f, cropping = true), durationMillis = 300)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("edit_crop_apply").performClick()

        assertNear(160f, edit.crop.left)
        assertNear(120f, edit.crop.top)
        assertEquals(PHOTO_WIDTH.toFloat(), edit.crop.right)
        assertEquals(PHOTO_HEIGHT.toFloat(), edit.crop.bottom)
    }

    @Test
    fun saveACopyTakesNoSecondTapWhileACopyIsWritten() {
        render(savingCopy = true)

        compose.onNodeWithTag("edit_save_copy").assertIsNotEnabled().assertContentDescriptionContains("Save a copy")
        compose.onNodeWithTag("edit_save_copy").performClick()

        assertEquals(0, savesAsked)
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

        /** Shorter than the two bars together: the photo between them gets no height at all. */
        val SQUEEZED = 100.dp
    }
}
