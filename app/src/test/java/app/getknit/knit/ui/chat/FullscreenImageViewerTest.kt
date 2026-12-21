package app.getknit.knit.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ui.image.BlobImage
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The viewer's album pager (ADR 2026-12.tpnz): a swipe at a page's own size turns the page rather than panning the picture
 * (`ZoomablePicture`'s `canPan`). The pages repeat one hash, as a forked sender's album can, which the pager must survive.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FullscreenImageViewerTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun anAlbumsPagesSwipeAtTheirOwnSize() {
        val same = BlobImage(hash = "aa".repeat(32), mime = "image/jpeg")
        compose.setContent {
            KnitTheme {
                FullscreenImageViewer(
                    fullscreen = FullscreenImage(same, mine = false, senderName = "Eve", sentAt = 0L, pages = listOf(same, same)),
                    now = 0L,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        compose.onNodeWithText("1 of 2").assertExists()
        compose.onNodeWithTag("viewer_pager").performTouchInput {
            down(center)
            moveBy(Offset(-width / 2f, 0f))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("viewer_pager").performTouchInput {
            moveBy(Offset(-width / 4f, 0f))
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithText("2 of 2").assertExists()
        compose.onNodeWithText("1 of 2").assertDoesNotExist()
    }

    /**
     * An album opened with no pages it may show draws nothing and closes. It used to fall back to the picture it was
     * opened on, which for "+N" over a hidden picture drew that picture past the content filter.
     */
    @Test
    fun noPagesDrawsNothingAndCloses() {
        val hidden = BlobImage(hash = "bb".repeat(32), mime = "image/jpeg")
        var dismissed = 0
        compose.setContent {
            KnitTheme {
                FullscreenImageViewer(
                    fullscreen = FullscreenImage(hidden, mine = false, senderName = "Eve", sentAt = 0L, pages = emptyList()),
                    now = 0L,
                    onDismiss = { dismissed++ },
                    onSave = {},
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("viewer_pager").assertDoesNotExist()
        assertEquals(1, dismissed)
    }
}
