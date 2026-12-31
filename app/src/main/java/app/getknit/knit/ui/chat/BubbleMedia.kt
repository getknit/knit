package app.getknit.knit.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.video.VideoAttachment
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.ui.image.PictureBackdrop
import app.getknit.knit.ui.theme.readableOn

// A picture, a video or a link card's picture fills its bubble edge to edge (ADR 2026-12.k5bq): one fixed width, so a
// thread of them lines up and a caption wraps to the picture rather than leaving a gap beside it. A video's poster is
// cropped into the slot; a tap opens the whole of it.
internal val MEDIA_WIDTH = 220.dp
internal val MEDIA_MIN_HEIGHT = 120.dp
internal val MEDIA_MAX_HEIGHT = 260.dp

// A picture (a photo, a screenshot, a keyboard's GIF) is drawn whole, never cropped: a screenshot's status bar and
// buttons, and a GIF's words, sit at its top and bottom edges (the 2026-12-09 and 2026-12-11 amendments). Its slot is
// [MEDIA_WIDTH] wide and follows its ratio up to [PICTURE_MAX_HEIGHT]; a taller one narrows the slot, and the bubble with
// it, down to [PICTURE_MIN_WIDTH]. A shape past even that is letterboxed in the bubble's fill rather than cut.
internal val PICTURE_MIN_HEIGHT = 80.dp
internal val PICTURE_MAX_HEIGHT = 360.dp
internal val PICTURE_MIN_WIDTH = 120.dp

// A caption widens a picture's slot back to [MEDIA_WIDTH] only when the picture is narrower than this (the 2026-12-30
// amendment). A 9:16 photo (203 dp) is not: its caption would gain 17 dp for two thin strips of blur.
internal val PICTURE_WIDEN_BELOW = 200.dp

// The lines a caption may take under a narrow picture before the slot widens for it.
internal const val CAPTION_NARROW_LINES = 2

// As much of a caption as the choice of width reads: many lines at any width, and a bound on what is measured.
private const val CAPTION_MEASURED_CHARS = 400

// The flagged, failed and still-arriving boxes, which have no picture to take a shape from.
internal val MEDIA_PLACEHOLDER_HEIGHT = 160.dp

// The bubble's own inset around everything that is not flush media.
internal val BUBBLE_PADDING_H = 12.dp
internal val BUBBLE_PADDING_V = 8.dp

// The pill the time and ticks sit in on a picture, as the video's duration badge and the arriving pill are drawn.
internal val MEDIA_PILL = Color.Black.copy(alpha = 0.6f)

/** Where a bubble's time and ticks sit: their own line, a pill under a sticker, or a pill on a picture. */
internal enum class BubbleMetaStyle {
    Footer,
    StickerPill,
    OnMedia,
}

/**
 * The slot a video's poster of [ratio] (width over height) is cropped into: [MEDIA_WIDTH] wide and as tall as the ratio
 * makes it, between [MEDIA_MIN_HEIGHT] and [maxHeight]. Null while the ratio is not known, when the caller reserves the
 * width-anchored fallback instead.
 */
internal fun mediaSlot(
    ratio: Float?,
    maxHeight: Dp = MEDIA_MAX_HEIGHT,
    minHeight: Dp = MEDIA_MIN_HEIGHT,
): DpSize? {
    if (ratio == null || !(ratio > 0f) || ratio.isInfinite()) return null
    return DpSize(MEDIA_WIDTH, (MEDIA_WIDTH / ratio).coerceIn(minHeight, maxHeight))
}

/**
 * The slot a picture of [ratio] (width over height) takes, drawn whole in it: [MEDIA_WIDTH] wide while that leaves it no
 * taller than [PICTURE_MAX_HEIGHT], else narrowed to keep that height (a portrait screenshot), but never below
 * [PICTURE_MIN_WIDTH]; its height follows, between [PICTURE_MIN_HEIGHT] and [PICTURE_MAX_HEIGHT]. Null while the ratio is
 * not known.
 */
internal fun pictureSlot(ratio: Float?): DpSize? {
    if (ratio == null || !(ratio > 0f) || ratio.isInfinite()) return null
    val width = minOf(MEDIA_WIDTH, PICTURE_MAX_HEIGHT * ratio).coerceAtLeast(PICTURE_MIN_WIDTH)
    return DpSize(width, (width / ratio).coerceIn(PICTURE_MIN_HEIGHT, PICTURE_MAX_HEIGHT))
}

/**
 * The width a picture of [ratio] would leave a caption it shares its bubble with, or null when the slot is wide enough
 * as it is (or the ratio is not known) and no caption widens it.
 */
internal fun narrowCaptionWidth(ratio: Float?): Dp? =
    pictureSlot(ratio)?.width?.takeIf { it < PICTURE_WIDEN_BELOW }?.let { it - BUBBLE_PADDING_H * 2 }

/** [narrow], a tall picture's slot, at the full [MEDIA_WIDTH]: as tall as it was, with a [PictureBackdrop] at its sides. */
internal fun widenedSlot(narrow: DpSize): DpSize = DpSize(MEDIA_WIDTH, narrow.height)

/**
 * Whether [caption] is worth widening a tall picture's bubble for: it takes more than [CAPTION_NARROW_LINES] lines in
 * [narrow] and fewer at the full width. Three short lines of the author's own stay narrow, since width saves them nothing.
 */
@Composable
internal fun captionWidens(
    caption: String,
    style: TextStyle,
    narrow: Dp,
): Boolean {
    // Kept by the remember below, so the measurer needs no cache of its own.
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    return remember(measurer, caption, style, narrow, density) {
        val words = caption.take(CAPTION_MEASURED_CHARS)

        fun lines(width: Dp) =
            measurer.measure(words, style, constraints = Constraints(maxWidth = with(density) { width.roundToPx() })).lineCount
        val narrowLines = lines(narrow)
        narrowLines > CAPTION_NARROW_LINES && lines(MEDIA_WIDTH - BUBBLE_PADDING_H * 2) < narrowLines
    }
}

/** Which arm of [MessageBubble] draws a row's attachment: the one dispatch the bubble's layout and its drawing share. */
internal enum class BubbleArm {
    // No attachment, or a link card that has not decoded yet: nothing is drawn in the slot.
    None,
    Video,
    TapToDownload,
    Voice,
    File,
    LinkCard,
    Sticker,
    Photo,

    // The pictures one sender sent in one album, as a grid (ADR 2026-12.tpnz).
    Album,
    ;

    /** Whether this arm runs edge to edge across the bubble. */
    val bleeds: Boolean get() = this == Photo || this == Video || this == LinkCard || this == Album
}

/**
 * The arm a row's attachment takes, in the bubble's order: an album's grid first, whatever its anchor row holds (each tile
 * draws its own picture's state), then a video ahead of the tap card and the name (a video is named only so an older
 * build can show it as a file), the tap card while nothing is arriving, then voice, a named file, a link card (by its one
 * MIME, ahead of the picture), a sticker and, last, a picture.
 */
internal fun bubbleArmOf(
    row: ChatRow,
    sticker: Boolean,
    arriving: Boolean,
    album: Boolean = false,
): BubbleArm =
    when {
        row.attachmentHash == null -> BubbleArm.None
        album -> BubbleArm.Album
        row.videoDurationMs != null && VideoAttachment.isVideo(row.attachmentMime) -> BubbleArm.Video
        row.attachmentAwaitsTap && !arriving && row.attachmentSize != null -> BubbleArm.TapToDownload
        VoiceAudio.isVoice(row.attachmentMime) -> BubbleArm.Voice
        row.attachmentName != null -> BubbleArm.File
        row.attachmentMime == LinkPreviewBlob.MIME -> if (row.linkCard != null) BubbleArm.LinkCard else BubbleArm.None
        sticker -> BubbleArm.Sticker
        else -> BubbleArm.Photo
    }

/**
 * How flush media sits in its bubble. [flushTop]: nothing is drawn above it, so it meets the bubble's top edge.
 * [flushBottom]: nothing is drawn below it, so it meets the bottom edge and the time and ticks ride on it
 * ([metaOnMedia]) rather than on a line of their own.
 */
internal data class BubbleMediaLayout(
    val bleeds: Boolean,
    val flushTop: Boolean,
    val flushBottom: Boolean,
) {
    val metaOnMedia: Boolean get() = flushBottom
}

/**
 * The layout for [arm], given whether the bubble draws something above the attachment ([headerAbove]: the sender's
 * name, the heard-author line, a quote) and below it ([contentBelow]: the body, a location, the not-relayed marker).
 * A link card never meets the bottom: its link is in the body, which always follows it.
 */
internal fun bubbleMediaLayout(
    arm: BubbleArm,
    headerAbove: Boolean,
    contentBelow: Boolean,
): BubbleMediaLayout {
    val bleeds = arm.bleeds
    return BubbleMediaLayout(
        bleeds = bleeds,
        flushTop = bleeds && !headerAbove,
        flushBottom = bleeds && arm != BubbleArm.LinkCard && !contentBelow,
    )
}

/**
 * Draws the content [bleed] past each side of its parent's padding: measured that much wider, reported that much
 * narrower, and placed that far back, so the parent lays out as if the content fitted its padding. The bubble's shape
 * clips what reaches its edge.
 */
internal fun Modifier.bleedHorizontal(bleed: Dp): Modifier =
    layout { measurable, constraints ->
        val side = bleed.roundToPx()
        val wider =
            if (constraints.hasBoundedWidth) {
                constraints.copy(minWidth = constraints.minWidth + 2 * side, maxWidth = constraints.maxWidth + 2 * side)
            } else {
                constraints.copy(minWidth = constraints.minWidth + 2 * side)
            }
        val placeable = measurable.measure(wider)
        val reported = (placeable.width - 2 * side).coerceAtLeast(0).coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(reported, placeable.height) { placeable.place(-side, 0) }
    }

// The pill at its lightest: over a white picture. A tint that reads there reads over anything darker.
private val PILL_OVER_WHITE = MEDIA_PILL.compositeOver(Color.White)

// WCAG's floor for a graphical object such as a tick (1.4.11).
private const val GRAPHIC_CONTRAST = 3f

/** The read tick's tint on the pill: [accent] (a light coral) lightened as far as the pill over white needs. */
internal fun onMediaReadTint(accent: Color): Color = accent.readableOn(PILL_OVER_WHITE, minRatio = GRAPHIC_CONTRAST)

// How far a link card's band lifts the bubble's fill toward the surface: far enough to read as the card's own.
internal const val LINK_BAND_LIFT = 0.5f
