package app.getknit.knit.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.sticker.HeldStickerPack
import app.getknit.knit.data.sticker.PackStickerItem
import app.getknit.knit.data.sticker.Sticker
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The sticker tray's first frames (ADR 2026-11.rk6d, ADR 2026-12.xhy9): its three lists land one by one, and nothing is
 * drawn, no tab chosen, until all three have.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StickerTrayTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val pack =
        HeldStickerPack(
            packKey = "com.example/garden",
            callerPackage = "com.example",
            callerLabel = "Example Stickers",
            packId = "garden",
            version = 1,
            title = "Garden friends",
            publisher = "Example Studio",
            stickers = listOf(PackStickerItem("com.example/garden", "s", "S", "image/webp", animated = false)),
        )

    @Test
    fun emptySavedAndRecentLandingBeforeThePacksDrawNothingUntilThePacksDo() {
        var packs by mutableStateOf<List<HeldStickerPack>?>(null)
        compose.setContent {
            KnitTheme {
                StickerTraySheetContent(
                    saved = emptyList<Sticker>(),
                    recent = emptyList(),
                    savedHashes = emptySet(),
                    onSend = {},
                    onSave = {},
                    onRemove = {},
                    packs = packs,
                )
            }
        }

        // Drawn now, Saved would say "no saved stickers" and then jump to the pack under a different tab row.
        compose.onNodeWithTag("sticker_empty").assertDoesNotExist()
        compose.onNodeWithTag("sticker_tab_saved").assertDoesNotExist()

        packs = listOf(pack)
        compose.onNodeWithTag("sticker_tab_pack").assertIsSelected()
        compose.onNodeWithTag("sticker_pack_grid").assertExists()
        compose.onNodeWithTag("sticker_empty").assertDoesNotExist()
    }

    @Test
    fun withNoPacksTheEmptySavedTabShowsOnceAllThreeAreRead() {
        var recent by mutableStateOf<List<Sticker>?>(null)
        compose.setContent {
            KnitTheme {
                StickerTraySheetContent(
                    saved = emptyList(),
                    recent = recent,
                    savedHashes = emptySet(),
                    onSend = {},
                    onSave = {},
                    onRemove = {},
                    packs = emptyList(),
                )
            }
        }
        compose.onNodeWithTag("sticker_empty").assertDoesNotExist()

        recent = emptyList()
        compose.onNodeWithTag("sticker_tab_saved").assertIsSelected()
        compose.onNodeWithTag("sticker_empty").assertExists()
    }
}
