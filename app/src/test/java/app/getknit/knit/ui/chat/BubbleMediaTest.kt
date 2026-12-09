package app.getknit.knit.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.mesh.protocol.LinkCard
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.ui.theme.CoralPrimaryDark
import app.getknit.knit.ui.theme.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How flush media sits in a bubble (ADR 2026-12.k5bq): its slot, the arm that draws it, and which edges it meets. */
class BubbleMediaTest {
    private fun row(
        hash: String? = "h",
        mime: String? = "image/jpeg",
        name: String? = null,
        videoMs: Long? = null,
        awaitsTap: Boolean = false,
        size: Long? = null,
        card: LinkCard? = null,
    ) = ChatRow(
        id = "r",
        body = "",
        mine = false,
        senderName = "Ada",
        senderNodeId = "node-ada",
        avatarHash = null,
        sentAt = 0L,
        received = true,
        attachmentHash = hash,
        attachmentMime = mime,
        attachmentName = name,
        videoDurationMs = videoMs,
        attachmentAwaitsTap = awaitsTap,
        attachmentSize = size,
        linkCard = card,
    )

    private val card = LinkCard(url = "https://example.com", host = "example.com", title = "t", description = null, hasImage = true)

    @Test
    fun aSlotIsTheFixedWidthAndAsTallAsTheRatioMakesItWithinTheClamp() {
        val landscape = mediaSlot(4f / 3f)!!
        assertEquals(MEDIA_WIDTH, landscape.width)
        assertEquals(165f, landscape.height.value, 0.01f)
        // A portrait picture stops at the cap and is cropped; a panorama stops at the floor.
        assertEquals(MEDIA_MAX_HEIGHT, mediaSlot(3f / 4f)!!.height)
        assertEquals(MEDIA_MIN_HEIGHT, mediaSlot(3f)!!.height)
        // A video passes its own, taller cap.
        assertEquals(300.dp, mediaSlot(9f / 16f, maxHeight = 300.dp)!!.height)
        assertEquals(MEDIA_WIDTH, mediaSlot(9f / 16f, maxHeight = 300.dp)!!.width)
    }

    @Test
    fun anAnimatedPictureTakesItsWholeShapeWhereAPhotoWouldBeCropped() {
        // A keyboard's 220 × 334 birthday GIF: a photo's slot stops at its cap and would cut the words at both edges.
        val gif = 220f / 334f
        assertEquals(MEDIA_MAX_HEIGHT, mediaSlot(gif)!!.height)
        val whole = animatedSlot(gif)!!
        assertEquals(MEDIA_WIDTH, whole.width)
        assertEquals(334f, whole.height.value, 0.01f)
        // A wide reaction GIF keeps its shape below a photo's floor; past the wider clamp it is letterboxed, not cut.
        assertEquals(88f, animatedSlot(2.5f)!!.height.value, 0.01f)
        assertEquals(ANIMATED_MAX_HEIGHT, animatedSlot(9f / 16f)!!.height)
        assertEquals(ANIMATED_MIN_HEIGHT, animatedSlot(4f)!!.height)
        assertNull(animatedSlot(null))
    }

    @Test
    fun aRatioThatSaysNothingLeavesTheSlotToTheFallback() {
        assertNull(mediaSlot(null))
        assertNull(mediaSlot(0f))
        assertNull(mediaSlot(-1f))
        assertNull(mediaSlot(Float.NaN))
        assertNull(mediaSlot(Float.POSITIVE_INFINITY))
    }

    @Test
    fun theArmFollowsTheBubblesOrder() {
        assertEquals(BubbleArm.None, bubbleArmOf(row(hash = null), sticker = false, arriving = false))
        assertEquals(BubbleArm.Photo, bubbleArmOf(row(), sticker = false, arriving = false))
        assertEquals(BubbleArm.Sticker, bubbleArmOf(row(mime = "image/webp"), sticker = true, arriving = false))
        assertEquals(BubbleArm.Voice, bubbleArmOf(row(mime = VoiceAudio.MIME), sticker = false, arriving = false))
        assertEquals(BubbleArm.File, bubbleArmOf(row(mime = "application/pdf", name = "a.pdf"), sticker = false, arriving = false))
        // A video is named only so an older build can show it as a file: its duration wins over the name.
        assertEquals(
            BubbleArm.Video,
            bubbleArmOf(row(mime = "video/mp4", name = "v.mp4", videoMs = 4_000L), sticker = false, arriving = false),
        )
        // The tap card while nothing arrives; bytes arriving put the kind's own placeholder back.
        assertEquals(BubbleArm.TapToDownload, bubbleArmOf(row(awaitsTap = true, size = 9_000_000L), sticker = false, arriving = false))
        assertEquals(BubbleArm.Photo, bubbleArmOf(row(awaitsTap = true, size = 9_000_000L), sticker = false, arriving = true))
        assertEquals(BubbleArm.Photo, bubbleArmOf(row(awaitsTap = true, size = null), sticker = false, arriving = false))
    }

    @Test
    fun aLinkCardIsAnArmOnlyOnceItHasDecoded() {
        assertEquals(BubbleArm.None, bubbleArmOf(row(mime = LinkPreviewBlob.MIME), sticker = false, arriving = false))
        assertEquals(BubbleArm.LinkCard, bubbleArmOf(row(mime = LinkPreviewBlob.MIME, card = card), sticker = false, arriving = false))
    }

    @Test
    fun aPictureAloneIsTheWholeBubbleAndCarriesItsTime() {
        val alone = bubbleMediaLayout(BubbleArm.Photo, headerAbove = false, contentBelow = false)
        assertTrue(alone.bleeds)
        assertTrue(alone.flushTop)
        assertTrue(alone.flushBottom)
        assertTrue(alone.metaOnMedia)
        assertEquals(alone, bubbleMediaLayout(BubbleArm.Video, headerAbove = false, contentBelow = false))
    }

    @Test
    fun aHeaderOrACaptionKeepsThatEdgePadded() {
        val underName = bubbleMediaLayout(BubbleArm.Photo, headerAbove = true, contentBelow = false)
        assertFalse(underName.flushTop)
        assertTrue(underName.flushBottom)
        assertTrue(underName.metaOnMedia)

        val captioned = bubbleMediaLayout(BubbleArm.Photo, headerAbove = false, contentBelow = true)
        assertTrue(captioned.flushTop)
        assertFalse(captioned.flushBottom)
        assertFalse(captioned.metaOnMedia)
        assertTrue(captioned.bleeds)
    }

    @Test
    fun aLinkCardMeetsTheTopButNeverTheBottom() {
        val card = bubbleMediaLayout(BubbleArm.LinkCard, headerAbove = false, contentBelow = false)
        assertTrue(card.bleeds)
        assertTrue(card.flushTop)
        assertFalse(card.flushBottom)
        assertFalse(card.metaOnMedia)
    }

    @Test
    fun everyOtherArmKeepsTheBubblesPadding() {
        for (arm in listOf(BubbleArm.None, BubbleArm.Voice, BubbleArm.File, BubbleArm.TapToDownload, BubbleArm.Sticker)) {
            val layout = bubbleMediaLayout(arm, headerAbove = false, contentBelow = false)
            assertEquals(arm.name, BubbleMediaLayout(bleeds = false, flushTop = false, flushBottom = false), layout)
        }
    }

    @Test
    fun theReadTickReadsOnThePillOverAnyPicture() {
        val tint = onMediaReadTint(CoralPrimaryDark)
        // The pill at its lightest (over white) and its darkest (over black); WCAG 1.4.11 asks 3:1 of a graphic.
        assertTrue(contrastRatio(tint, MEDIA_PILL.compositeOver(Color.White)) >= 3f)
        assertTrue(contrastRatio(tint, MEDIA_PILL.compositeOver(Color.Black)) >= 3f)
        // And it stays told apart from the white of an unread tick beside it.
        assertTrue(tint != Color.White)
    }
}
