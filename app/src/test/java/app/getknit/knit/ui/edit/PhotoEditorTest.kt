package app.getknit.knit.ui.edit

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.decodeBoundedFromBytes
import app.getknit.knit.edit.EditRect
import app.getknit.knit.edit.Mark
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.CoroutineContext

/**
 * One staged photo's edit, from [PhotoEditor.open] to [PhotoEditor.finish]: nothing is handed back that the person did not
 * see, nothing at all from an edit that was cancelled, and an edit that changed nothing hands back no new bytes. The encode
 * runs on a dispatcher of the test's scheduler, or one the test holds, so each interleaving below is forced, not raced.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoEditorTest {
    private fun TestScope.editor(work: CoroutineDispatcher = StandardTestDispatcher(testScheduler)) = PhotoEditor(work)

    /** A dispatcher that runs nothing until the test releases it: the test scheduler would run its work at once. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            held += block
        }

        fun release() {
            while (held.isNotEmpty()) held.removeFirst().run()
        }
    }

    @Test
    fun finishingHandsBackThePhotoEditedAsShownAndHoldsTheEditorBusyUntilClosed() =
        runTest {
            val editor = editor()
            editor.open(photo(), "staged")
            editor.change { it.withMark(BOX) }
            editor.change { it.croppedTo(EditRect(0f, 0f, 100f, 150f)) }

            val finished = editor.finish() as PhotoEditor.Finished.Edited

            assertEquals("staged", finished.hash)
            assertEquals("image/jpeg", finished.mime)
            // Still up and busy: the caller has the edit to put in place before the composer shows again.
            assertTrue(editor.pending.value!!.busy)
            editor.change { it.rotated() }
            assertEquals(
                "a change while it is put in place",
                0,
                editor.pending.value!!
                    .edit.quarterTurns,
            )
            editor.close()
            assertNull(editor.pending.value)
            val sent = checkNotNull(decodeBoundedFromBytes(finished.bytes, 4096))
            assertEquals(100 to 150, sent.width to sent.height)
            assertTrue("the box is not black", Color.red(sent.getPixel(40, 60)) < 16)
        }

    /**
     * The screen keys its saved state by the session: the same photo opened again is a new one, while a change, an undo
     * or a redo inside one edit keeps it.
     */
    @Test
    fun eachOpeningIsItsOwnSessionAndEditingKeepsIt() =
        runTest {
            val editor = editor()
            editor.open(photo(), "staged")
            val first = checkNotNull(editor.pending.value).session

            editor.change { it.withMark(BOX) }
            editor.undo()
            editor.redo()
            assertEquals(first, checkNotNull(editor.pending.value).session)

            editor.cancel()
            editor.open(photo(), "staged")
            assertNotEquals("the same photo opened again", first, checkNotNull(editor.pending.value).session)
        }

    @Test
    fun anUndoneChangeIsNotSent() =
        runTest {
            val editor = editor()
            editor.open(photo(), "staged")
            editor.change { it.withMark(BOX) }
            editor.change { it.rotated() }
            editor.undo()

            val finished = editor.finish() as PhotoEditor.Finished.Edited

            val sent = checkNotNull(decodeBoundedFromBytes(finished.bytes, 4096))
            assertEquals("the undone turn", 200 to 150, sent.width to sent.height)
        }

    @Test
    fun anEditThatChangesNothingHandsBackNoBytes() =
        runTest {
            val editor = editor()
            editor.open(photo(), "staged")
            editor.change { it.withMark(BOX) }
            editor.undo()

            assertEquals(PhotoEditor.Finished.Unchanged("staged"), editor.finish())
            assertNull(editor.pending.value)
        }

    @Test
    fun aCancelWhileTheBytesAreMadeIsRefusedAndTheEditIsHandedBack() =
        runTest {
            val work = HeldDispatcher()
            val editor = editor(work)
            editor.open(photo(), "staged")
            editor.change { it.withMark(BOX) }

            // The encode is held on its dispatcher; a cancel comes meanwhile, then the encode runs to its end.
            val finishing = async { editor.finish() }
            runCurrent()
            assertTrue(editor.pending.value!!.busy)
            editor.cancel()
            assertTrue("a cancel closed a busy editor", editor.pending.value!!.busy)
            work.release()
            advanceUntilIdle()

            assertEquals("staged", (finishing.await() as PhotoEditor.Finished.Edited).hash)
            assertTrue(editor.pending.value!!.busy)
        }

    @Test
    fun anEditReplacedWhileItsBytesAreMadeHandsBackNothing() =
        runTest {
            val work = HeldDispatcher()
            val editor = editor(work)
            editor.open(photo(), "first")
            editor.change { it.withMark(BOX) }

            // Another photo is opened while the first's encode is held: the first's bytes go nowhere.
            val finishing = async { editor.finish() }
            runCurrent()
            editor.open(photo(), "second")
            work.release()
            advanceUntilIdle()

            assertNull(finishing.await())
            assertEquals("second", editor.pending.value!!.hash)
        }

    @Test
    fun noChangeLandsWhileTheBytesAreMadeAndASecondFinishIsRefused() =
        runTest {
            val work = HeldDispatcher()
            val editor = editor(work)
            editor.open(photo(), "staged")
            editor.change { it.withMark(BOX) }

            val finishing = async { editor.finish() }
            runCurrent()
            editor.change { it.rotated() }
            editor.undo()
            assertNull("a second finish", editor.finish())
            assertEquals(
                listOf(BOX),
                editor.pending.value!!
                    .edit.marks,
            )
            assertEquals(
                0,
                editor.pending.value!!
                    .edit.quarterTurns,
            )
            work.release()
            advanceUntilIdle()

            assertTrue(finishing.await() is PhotoEditor.Finished.Edited)
        }

    @Test
    fun aPhotoOpenedOverAnotherStartsFreshAndIsHandedBackForItsOwnAttachment() =
        runTest {
            val editor = editor()
            editor.open(photo(), "first")
            editor.change { it.withMark(BOX) }
            editor.open(photo(), "second")

            assertFalse(
                editor.pending.value!!
                    .edit.changed,
            )
            assertFalse(
                editor.pending.value!!
                    .history.canUndo,
            )
            editor.change { it.rotated() }
            assertEquals("second", checkNotNull(editor.finish()).hash)
        }

    @Test
    fun aCopyLeavesTheEditorOpenAsItWas() =
        runTest {
            val editor = editor()
            editor.open(photo(), "staged")
            editor.change { it.withMark(BOX) }
            val before = editor.pending.value

            val (mime, bytes) = checkNotNull(editor.copy())

            assertEquals("image/jpeg", mime)
            assertTrue(bytes.isNotEmpty())
            assertEquals(before, editor.pending.value)
        }

    @Test
    fun nothingIsFinishedOrCopiedWithNoEditOpen() =
        runTest {
            val editor = editor()

            assertNull(editor.finish())
            assertNull(editor.copy())
            editor.change { it.rotated() }
            assertNull(editor.pending.value)
        }

    /** A white 200 x 150 photo. */
    private fun photo(): Bitmap =
        Bitmap.createBitmap(200, 150, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(false)
            eraseColor(Color.WHITE)
        }

    private companion object {
        val BOX = Mark.Box(EditRect(20f, 40f, 80f, 90f), Color.BLACK)
    }
}
