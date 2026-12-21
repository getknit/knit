package app.getknit.knit.ui.chat

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * An album's grid (ADR 2026-12.tpnz) past four pictures: the last tile's "+N" stands for the pictures without a tile of
 * their own. Its tap downloads the ones that wait for a tap (ADR 2026-10.js2p), since nothing else reaches them, and opens
 * the viewer only on pictures the content filter lets it show, never on the one it hid under the scrim.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlbumGridTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private fun picture(
        index: Int,
        count: Int,
        ready: Boolean = false,
        flagged: Boolean = false,
        awaitsTap: Boolean = false,
    ) = ChatRow(
        id = "p$index",
        body = "",
        mine = false,
        senderName = "Ada Lovelace",
        senderNodeId = "node-ada",
        avatarHash = null,
        sentAt = NOW - (count - index) * 1_000L,
        received = true,
        attachmentHash = "h$index",
        attachmentMime = "image/jpeg",
        attachmentReady = ready,
        attachmentFlagged = flagged,
        attachmentAwaitsTap = awaitsTap,
        attachmentSize = if (awaitsTap) 2_400_000L else null,
        album = Album.of(ALBUM_ID, index, count),
    )

    private val opened = mutableListOf<FullscreenImage>()
    private val downloaded = mutableListOf<String>()

    private fun render(rows: List<ChatRow>) {
        val album = AlbumItem(rows)
        compose.setContent {
            KnitTheme {
                MessageBubble(
                    row = album.anchor,
                    now = NOW,
                    showSenderName = false,
                    album = album,
                    onImageClick = { opened += it },
                    onDownloadAttachment = { downloaded += it },
                    onOpenProfile = {},
                    onReact = { _, _ -> },
                    onDelete = {},
                    onBlock = {},
                    onCopy = {},
                )
            }
        }
    }

    /**
     * The privacy bypass: the fourth picture is held but hidden by the filter, and no picture the viewer may show is held.
     * "+N" used to open the viewer with no pages, which fell back to its start and drew the hidden picture unrevealed.
     */
    @Test
    fun plusNNeverOpensAPictureTheFilterHid() {
        render(listOf(picture(0, 5), picture(1, 5), picture(2, 5), picture(3, 5, ready = true, flagged = true), picture(4, 5)))

        compose.onNodeWithTag("chat_album_more", useUnmergedTree = true).performClick()
        compose.waitForIdle()

        assertTrue("nothing the viewer may show is held, so nothing opens: $opened", opened.isEmpty())
    }

    /** Pictures past the fourth tile, waiting for a tap, are downloaded from "+N": nothing else reaches them. */
    @Test
    fun plusNDownloadsThePicturesWithoutATileThatWaitForATap() {
        render(List(6) { picture(it, 6, awaitsTap = it >= 3) })

        compose.onNodeWithTag("chat_album_more_tile").assertHasClickAction()
        compose.onNodeWithTag("chat_album_more", useUnmergedTree = true).performClick()
        compose.waitForIdle()

        assertEquals(listOf("h3", "h4", "h5"), downloaded)
        assertTrue(opened.isEmpty())
    }

    /** Once they are held, "+N" opens the viewer on the first of them, swiping through every picture it may show. */
    @Test
    fun plusNOpensTheFirstPictureItStandsForAmongTheShowable() {
        render(
            listOf(
                picture(0, 6, ready = true),
                picture(1, 6),
                picture(2, 6, ready = true, flagged = true),
                picture(3, 6, ready = true, flagged = true),
                picture(4, 6, ready = true),
                picture(5, 6, ready = true),
            ),
        )

        compose.onNodeWithTag("chat_album_more", useUnmergedTree = true).performClick()
        compose.waitForIdle()

        val shown = opened.single()
        assertEquals("h4", shown.image.hash)
        assertEquals(listOf("h0", "h4", "h5"), shown.pages.map { it.hash })
    }

    /** A picture not yet here is no button: TalkBack is not offered a tap that does nothing. */
    @Test
    fun aTileStillOnItsWayTakesNoTap() {
        render(listOf(picture(0, 3), picture(2, 3)))

        val tiles = compose.onAllNodesWithTag("chat_album_tile", useUnmergedTree = true)
        // The tile for index 1 has no row yet; the other two are on their way with nothing to tap.
        for (i in 0 until 3) tiles[i].assertHasNoClickAction()
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val ALBUM_ID = 0x5EED
    }
}
