package app.getknit.knit.screenshot

import androidx.compose.runtime.Composable
import app.getknit.knit.ui.stickers.StickerPackImportAddingPreview
import app.getknit.knit.ui.stickers.StickerPackImportAskPreview
import app.getknit.knit.ui.stickers.StickerPacksEmptyPreview
import app.getknit.knit.ui.stickers.StickerPacksScreenPreview
import com.android.tools.screenshot.PreviewTest

// Screenshot tests over the previews in `ui.stickers`.

@PreviewTest
@ComponentShots
@Composable
fun StickerPackImportAsk() = StickerPackImportAskPreview()

@PreviewTest
@ComponentShots
@Composable
fun StickerPackImportAdding() = StickerPackImportAddingPreview()

@PreviewTest
@ScreenShots
@Composable
fun StickerPacksScreen() = StickerPacksScreenPreview()

@PreviewTest
@ScreenShots
@Composable
fun StickerPacksEmpty() = StickerPacksEmptyPreview()
