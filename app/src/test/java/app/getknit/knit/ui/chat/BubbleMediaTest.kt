package app.getknit.knit.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.DpSize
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
    fun aVideoPosterSlotIsTheFixedWidthAndAsTallAsTheRatioMakesItWithinTheClamp() {
        val landscape = mediaSlot(4f / 3f)!!
        assertEquals(MEDIA_WIDTH, landscape.width)
        assertEquals(165f, landscape.height.value, 0.01f)
        assertEquals(MEDIA_MAX_HEIGHT, mediaSlot(3f / 4f)!!.height)
        assertEquals(MEDIA_MIN_HEIGHT, mediaSlot(3f)!!.height)
        // A video passes its own, taller cap.
        assertEquals(300.dp, mediaSlot(9f / 16f, maxHeight = 300.dp)!!.height)
        assertEquals(MEDIA_WIDTH, mediaSlot(9f / 16f, maxHeight = 300.dp)!!.width)
    }

    @Test
    fun aPictureTakesItsWholeShapeAtTheFixedWidthWhileItFitsUnderTheCap() {
        val landscape = pictureSlot(4f / 3f)!!
        assertEquals(MEDIA_WIDTH, landscape.width)
        assertEquals(165f, landscape.height.value, 0.01f)
        // A 3:4 photo and a keyboard's 220 × 334 birthday GIF: whole, at the full width.
        val portrait = pictureSlot(3f / 4f)!!
        assertEquals(MEDIA_WIDTH, portrait.width)
        assertEquals(220f * 4f / 3f, portrait.height.value, 0.01f)
        val gif = pictureSlot(220f / 334f)!!
        assertEquals(MEDIA_WIDTH, gif.width)
        assertEquals(334f, gif.height.value, 0.01f)
        // A wide reaction GIF keeps its shape below a video's floor.
        assertEquals(88f, pictureSlot(2.5f)!!.height.value, 0.01f)
    }

    @Test
    fun aPortraitScreenshotNarrowsTheSlotRatherThanLosingItsTopAndBottom() {
        // A 1080 × 2424 phone screenshot: at the full width it would stand 494 dp tall.
        val shot = pictureSlot(1080f / 2424f)!!
        assertEquals(PICTURE_MAX_HEIGHT, shot.height)
        assertEquals(360f * 1080f / 2424f, shot.width.value, 0.01f)
        assertEquals(1080f / 2424f, shot.width.value / shot.height.value, 0.001f)
    }

    @Test
    fun aShapePastEveryClampStopsAtTheFloorsAndIsLetterboxed() {
        // Narrower than the width floor allows: the floor, at the height cap.
        assertEquals(DpSize(PICTURE_MIN_WIDTH, PICTURE_MAX_HEIGHT), pictureSlot(1f / 5f))
        // Wider than the height floor allows: the full width, at the floor.
        assertEquals(DpSize(MEDIA_WIDTH, PICTURE_MIN_HEIGHT), pictureSlot(4f))
    }

    @Test
    fun onlyAPictureNarrowEnoughToSqueezeItsCaptionCanBeWidened() {
        // The 1080 × 2424 screenshot leaves its caption 160 dp less the bubble's padding.
        assertEquals(360f * 1080f / 2424f - 24f, narrowCaptionWidth(1080f / 2424f)!!.value, 0.01f)
        // A 9:16 photo (203 dp) would trade 17 dp of caption for two thin strips; a 3:4 one is full width already.
        assertNull(narrowCaptionWidth(9f / 16f))
        assertNull(narrowCaptionWidth(3f / 4f))
        assertNull(narrowCaptionWidth(null))
    }

    @Test
    fun aWidenedSlotKeepsTheHeightThatDrawsThePictureWhole() {
        val narrow = pictureSlot(1080f / 2424f)!!
        assertEquals(DpSize(MEDIA_WIDTH, PICTURE_MAX_HEIGHT), widenedSlot(narrow))
    }

    @Test
    fun aRatioThatSaysNothingLeavesTheSlotToTheFallback() {
        for (slot in listOf(::mediaSlotOf, ::pictureSlot)) {
            assertNull(slot(null))
            assertNull(slot(0f))
            assertNull(slot(-1f))
            assertNull(slot(Float.NaN))
            assertNull(slot(Float.POSITIVE_INFINITY))
        }
    }

    private fun mediaSlotOf(ratio: Float?) = mediaSlot(ratio)

    @Test
    fun theArmFollowsTheBubblesOrder() {
        assertEquals(BubbleArm.None, bubbleArmOf(row(hash = null), sticker = false, arriving = false))
        // An album's grid comes first (ADR 2026-12.tpnz): each tile draws its own picture's tap card, sticker shape or arrival.
        assertEquals(BubbleArm.Album, bubbleArmOf(row(awaitsTap = true, size = 9_000_000L), sticker = true, arriving = false, album = true))
        assertTrue(BubbleArm.Album.bleeds)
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
