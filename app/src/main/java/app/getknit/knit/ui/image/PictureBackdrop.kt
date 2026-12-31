package app.getknit.knit.ui.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.graphics.createBitmap
import app.getknit.knit.data.image.ThumbFrom
import app.getknit.knit.data.image.ThumbHash
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Size
import coil3.transform.Transformation

/**
 * What fills the sides of a slot wider than its picture: the picture itself, blurred and dimmed (ADR 2026-12.k5bq's
 * 2026-12-30 amendment). The blur is the picture's own ThumbHash, a bitmap of at most [ThumbHash.DECODED_EDGE] px drawn
 * stretched, because `Modifier.blur` does nothing before Android 12. An animated picture gives its first frame.
 *
 * A see-through picture gets an empty backdrop: its own ghost would show behind it, so it stays on the bubble's fill.
 */
internal object PictureBackdrop : Transformation() {
    override val cacheKey: String = "picture-backdrop"

    override suspend fun transform(
        input: Bitmap,
        size: Size,
    ): Bitmap {
        val thumb = ThumbFrom.picture(input)
        val blur = thumb?.takeIf { ThumbHash.hasAlpha(it.bytes) == false }?.let(::thumbBitmap) ?: return createBitmap(1, 1)
        return createBitmap(blur.width, blur.height).also { out ->
            Canvas(out).apply {
                drawBitmap(blur.asAndroidBitmap(), 0f, 0f, null)
                drawColor(DIM)
            }
        }
    }

    // Black at 30%: the picture's edge reads against a blur of its own colours.
    private val DIM = Color.argb(77, 0, 0, 0)
}

/**
 * The request for [image]'s [PictureBackdrop]: decoded small, through the same fetcher and decoders as the picture (the
 * peer bound of #401 included), and cached under a key of its own, so it never stands in for the picture.
 */
internal fun backdropRequest(
    context: Context,
    image: BlobImage,
): ImageRequest =
    ImageRequest
        .Builder(context)
        .data(image)
        .size(ThumbHash.MAX_ENCODE_EDGE)
        .transformations(PictureBackdrop)
        .build()
