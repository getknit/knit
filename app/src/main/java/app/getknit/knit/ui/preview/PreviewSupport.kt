package app.getknit.knit.ui.preview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.core.graphics.createBitmap
import app.getknit.knit.ui.image.BlobImage
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.KnitTheme
import coil3.Image
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Size

/**
 * A fixed "now" for previews so relative-timestamp rendering (e.g. "5m", "1h") is deterministic
 * instead of drifting with the wall clock. Sample message times are expressed relative to this.
 */
const val PREVIEW_NOW: Long = 1_700_000_000_000L

/**
 * Shared wrapper for `@Preview` composables. Wraps [content] in [KnitTheme] (so previews pick up the
 * coral brand palette and typography instead of bare Material defaults) and a [Surface] (so the
 * preview gets a themed background rather than a transparent one).
 *
 * `KnitTheme` uses `Appearance.Default` (Coral), so the static light/dark color schemes apply without a real
 * `Context`; its one other `Context` read — the reduce-motion setting — short-circuits on
 * `LocalInspectionMode`, so previews render with motion as it ships. Preview functions across the UI package are declared
 * top-level and non-private (never `private`) so detekt's default `UnusedPrivateMember` rule doesn't
 * flag them as unused — the preview renderer invokes them reflectively, never from code.
 */
@Composable
fun KnitPreview(
    // The Appearance screen's choices to draw in; Coral and the defaults unless a preview is about them.
    appearance: Appearance = Appearance.Default,
    content: @Composable () -> Unit,
) {
    KnitTheme(appearance = appearance) {
        Surface {
            content()
        }
    }
}

/**
 * [KnitPreview] with a picture behind every `AsyncImage`: a preview has no blob bytes for Coil to decode, so a photo,
 * a video's poster or a link card's picture would otherwise stay its loading placeholder. Every request draws the same
 * gradient, light at one corner and dark at the other, so a pill drawn on it is seen over both: 400 × 300, or the shape a
 * picture's hash names after an `@` (`preview-shot@216x485`), so a preview's picture has the ratio its bubble was
 * given. One over twice as tall as wide gets a screenshot's dark bars at its top and bottom, to show they are kept.
 * Kept to the previews that draw media, so no other screenshot changes when it does.
 */
@OptIn(ExperimentalCoilApi::class)
@Composable
fun PreviewMedia(content: @Composable () -> Unit) {
    val handler = remember { AsyncImagePreviewHandler { request -> previewImage(request) } }
    CompositionLocalProvider(LocalAsyncImagePreviewHandler provides handler) {
        KnitPreview(content = content)
    }
}

private const val PICTURE_WIDTH = 400
private const val PICTURE_HEIGHT = 300
private const val PICTURE_DARK = 0xFF1F4E6B.toInt()
private const val PICTURE_LIGHT = 0xFFF6E7C8.toInt()
private const val SCREENSHOT_BAR = 0xFF111111.toInt()

// A screenshot's status bar and navigation bar, as fractions of its height.
private const val STATUS_BAR = 0.04f
private const val NAV_BAR = 0.05f
private val PICTURE_SHAPE = Regex("@(\\d+)x(\\d+)$")

// The handler stands in for Coil's whole engine, so a request's transformations are applied here.
private suspend fun previewImage(request: ImageRequest): Image =
    request.transformations
        .fold(previewPicture((request.data as? BlobImage)?.hash)) { bitmap, step -> step.transform(bitmap, Size.ORIGINAL) }
        .asImage()

private fun previewPicture(hash: String?): Bitmap {
    val shape = hash?.let { PICTURE_SHAPE.find(it) }?.destructured
    val width = shape?.component1()?.toInt() ?: PICTURE_WIDTH
    val height = shape?.component2()?.toInt() ?: PICTURE_HEIGHT
    val bitmap = createBitmap(width, height)
    val w = width.toFloat()
    val h = height.toFloat()
    val canvas = Canvas(bitmap)
    val paint = Paint().apply { shader = LinearGradient(0f, 0f, w, h, PICTURE_DARK, PICTURE_LIGHT, Shader.TileMode.CLAMP) }
    canvas.drawRect(0f, 0f, w, h, paint)
    if (height > 2 * width) {
        val bar = Paint().apply { color = SCREENSHOT_BAR }
        canvas.drawRect(0f, 0f, w, h * STATUS_BAR, bar)
        canvas.drawRect(0f, h * (1f - NAV_BAR), w, h, bar)
    }
    return bitmap
}
