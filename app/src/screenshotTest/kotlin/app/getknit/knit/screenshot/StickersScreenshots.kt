package app.getknit.knit.screenshot

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.getknit.knit.ui.stickers.StickerPackImportAddingPreview
import app.getknit.knit.ui.stickers.StickerPackImportAskPreview
import app.getknit.knit.ui.stickers.StickerPackImportCheckingPreview
import app.getknit.knit.ui.stickers.StickerPackImportLandscapePreview
import app.getknit.knit.ui.stickers.StickerPackImportLongestPreview
import app.getknit.knit.ui.stickers.StickerPacksEmptyPreview
import app.getknit.knit.ui.stickers.StickerPacksScreenPreview
import com.android.tools.screenshot.PreviewTest

// Screenshot tests over the previews in `ui.stickers`.

@PreviewTest
@ScreenShots
@Composable
fun StickerPackImportAsk() = StickerPackImportAskPreview()

@PreviewTest
@Preview(name = "Light", showBackground = true, device = "spec:width=411dp,height=891dp", locale = ENGLISH)
@Preview(name = "LongText", showBackground = true, device = "spec:width=411dp,height=891dp", locale = LONG_TEXT)
@Preview(name = "Rtl", showBackground = true, device = "spec:width=411dp,height=891dp", locale = RIGHT_TO_LEFT)
@Preview(name = "Small", showBackground = true, device = "spec:width=360dp,height=640dp", locale = ENGLISH)
@Preview(name = "SmallLongText", showBackground = true, device = "spec:width=360dp,height=640dp", locale = LONG_TEXT)
@Composable
fun StickerPackImportLongest() = StickerPackImportLongestPreview()

@PreviewTest
@Preview(name = "Light", showBackground = true, device = "spec:width=640dp,height=360dp", locale = ENGLISH)
@Preview(name = "LongText", showBackground = true, device = "spec:width=640dp,height=360dp", locale = LONG_TEXT)
@Preview(name = "Rtl", showBackground = true, device = "spec:width=640dp,height=360dp", locale = RIGHT_TO_LEFT)
@Composable
fun StickerPackImportLandscape() = StickerPackImportLandscapePreview()

@PreviewTest
@ScreenShots
@Composable
fun StickerPackImportChecking() = StickerPackImportCheckingPreview()

@PreviewTest
@ScreenShots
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
