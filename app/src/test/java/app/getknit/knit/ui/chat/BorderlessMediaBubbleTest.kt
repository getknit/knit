package app.getknit.knit.ui.chat

import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.mesh.protocol.LinkCard
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * A picture fills its bubble edge to edge (ADR 2026-12.k5bq): alone, it carries the time and ticks on it; a caption
 * keeps them on their own line under it and wraps to the picture's width; a sender's name keeps its place above.
 * The picture here is the ThumbHash placeholder, which takes the same slot the decoded picture will.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BorderlessMediaBubbleTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private fun photo(
        body: String = "",
        mine: Boolean = true,
    ) = ChatRow(
        id = "p",
        body = body,
        mine = mine,
        senderName = "Ada Lovelace",
        senderNodeId = "node-ada",
        avatarHash = null,
        sentAt = NOW - 3 * 60_000L,
        received = true,
        attachmentHash = "photo",
        attachmentMime = "image/jpeg",
        attachmentReady = false,
        thumb = THUMB,
    )

    private fun render(
        row: ChatRow,
        showSenderName: Boolean = false,
    ) {
        compose.setContent {
            KnitTheme {
                MessageBubble(
                    row = row,
                    now = NOW,
                    showSenderName = showSenderName,
                    onImageClick = {},
                    onOpenProfile = {},
                    onReact = { _, _ -> },
                    onDelete = {},
                    onBlock = {},
                    onCopy = {},
                )
            }
        }
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

    private fun assertNear(
        edge: String,
        expected: Dp,
        actual: Dp,
    ) = assertEquals(edge, expected.value, actual.value, 0.5f)

    @Test
    fun aPictureAloneCarriesItsTimeOnItAtTheBottomEnd() {
        render(photo())

        compose.onNodeWithTag("chat_bubble_meta", useUnmergedTree = true).assertDoesNotExist()
        val picture = bounds("chat_attachment_thumb")
        // The picture is the bubble: it meets every edge.
        val bubble = bounds("chat_bubble")
        assertNear("top", bubble.top, picture.top)
        assertNear("bottom", bubble.bottom, picture.bottom)
        assertNear("left", bubble.left, picture.left)
        assertNear("right", bubble.right, picture.right)
        val meta = bounds("chat_media_meta")
        assertTrue("$meta inside $picture", meta.top >= picture.top && meta.bottom <= picture.bottom)
        assertTrue("$meta at the end of $picture", meta.right <= picture.right && meta.left > (picture.left + picture.right) / 2)
        assertTrue("$meta at the bottom of $picture", meta.top > (picture.top + picture.bottom) / 2)
    }

    @Test
    fun aCaptionKeepsTheTimeUnderItAndWrapsToThePicture() {
        render(photo(body = "The ridge at sunrise, before the cloud came in over the far valley and hid the whole of it"))

        compose.onNodeWithTag("chat_media_meta", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("chat_attachment_thumb", useUnmergedTree = true).assertWidthIsEqualTo(MEDIA_WIDTH)
        val picture = bounds("chat_attachment_thumb")
        val caption = compose.onNodeWithText("The ridge at sunrise", substring = true, useUnmergedTree = true).getBoundsInRoot()
        val meta = bounds("chat_bubble_meta")
        assertTrue("$caption under $picture", caption.top >= picture.bottom)
        assertTrue("$meta under $caption", meta.top >= caption.bottom)
        // The caption sits inside the bubble's padding, within the picture's width: no gap opens beside the picture.
        assertTrue("$caption within $picture", caption.left >= picture.left && caption.right <= picture.right)
        val inset = BUBBLE_PADDING_H - 0.5.dp
        assertTrue(
            "$caption inside the padding of $picture",
            caption.left >= picture.left + inset && caption.right <= picture.right - inset,
        )
    }

    @Test
    fun aSendersNameKeepsItsPlaceAboveThePicture() {
        render(photo(mine = false), showSenderName = true)

        val picture = bounds("chat_attachment_thumb")
        val name = compose.onNodeWithText("Ada Lovelace", useUnmergedTree = true).getBoundsInRoot()
        // The header keeps its padding and a little air: the picture meets the sides, not the top.
        assertTrue("$name above $picture with air", picture.top - name.bottom >= 4.dp - 0.5.dp)
        val bubble = bounds("chat_bubble")
        assertTrue("$picture below the top of $bubble", picture.top - bubble.top >= BUBBLE_PADDING_V)
        assertNear("left", bubble.left, picture.left)
        assertNear("right", bubble.right, picture.right)
        compose.onNodeWithTag("chat_media_meta", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aLinkCardRunsTheBubblesWidthAboveTheBody() {
        render(
            ChatRow(
                id = "l",
                body = "Worth a read: https://example.com/a",
                mine = true,
                senderName = "Me",
                senderNodeId = "me",
                avatarHash = null,
                sentAt = NOW - 60_000L,
                received = true,
                attachmentHash = "card",
                attachmentMime = LinkPreviewBlob.MIME,
                attachmentReady = true,
                linkCard = LinkCard(url = "https://example.com/a", host = "example.com", title = "A", description = null, hasImage = false),
            ),
        )

        compose.onNodeWithTag("chat_link_card", useUnmergedTree = true).assertWidthIsEqualTo(MEDIA_WIDTH)
        val card = bounds("chat_link_card")
        // The long body wraps inside the bubble rather than widening it past the card.
        val bubble = bounds("chat_bubble")
        assertNear("top", bubble.top, card.top)
        assertNear("left", bubble.left, card.left)
        assertNear("right", bubble.right, card.right)
        val body = compose.onNodeWithText("Worth a read", substring = true, useUnmergedTree = true).getBoundsInRoot()
        assertTrue("$body under $card", body.top >= card.bottom)
        // A card's link is in the body, so the time keeps its own line.
        compose.onNodeWithTag("chat_bubble_meta", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("chat_media_meta", useUnmergedTree = true).assertDoesNotExist()
    }

    private companion object {
        const val NOW = 1_700_000_000_000L

        // The demo summit photo's ThumbHash, as the bubble previews carry it.
        val THUMB = Thumb("90d7151d866778787f87878a787888778770730837".chunked(2).map { it.toInt(16).toByte() }.toByteArray())
    }
}
