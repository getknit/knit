package app.getknit.knit.screenshot

import androidx.compose.runtime.Composable
import app.getknit.knit.ui.edit.PhotoEditorBusyPreview
import app.getknit.knit.ui.edit.PhotoEditorCropPreview
import app.getknit.knit.ui.edit.PhotoEditorDiscardDialogPreview
import app.getknit.knit.ui.edit.PhotoEditorLabelChosenPreview
import app.getknit.knit.ui.edit.PhotoEditorPreview
import app.getknit.knit.ui.edit.PhotoEditorTextDialogPreview
import com.android.tools.screenshot.PreviewTest

// Screenshot tests over the previews in `ui.edit`.

@PreviewTest
@ComponentShots
@Composable
fun PhotoEditor() = PhotoEditorPreview()

@PreviewTest
@ScreenShots
@Composable
fun PhotoEditorLabelChosen() = PhotoEditorLabelChosenPreview()

@PreviewTest
@ComponentShots
@Composable
fun PhotoEditorTextDialog() = PhotoEditorTextDialogPreview()

@PreviewTest
@ComponentShots
@Composable
fun PhotoEditorDiscardDialog() = PhotoEditorDiscardDialogPreview()

@PreviewTest
@ScreenShots
@Composable
fun PhotoEditorCrop() = PhotoEditorCropPreview()

@PreviewTest
@ScreenShots
@Composable
fun PhotoEditorBusy() = PhotoEditorBusyPreview()
