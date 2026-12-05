package app.getknit.knit.ui.preview

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.core.graphics.createBitmap
import app.getknit.knit.ui.theme.KnitTheme
import coil3.Image
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler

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
 * `KnitTheme` uses `dynamicColor = false`, so the static light/dark color schemes apply without a real
 * `Context`; its one other `Context` read — the reduce-motion setting — short-circuits on
 * `LocalInspectionMode`, so previews render with motion as it ships. Preview functions across the UI package are declared
 * top-level and non-private (never `private`) so detekt's default `UnusedPrivateMember` rule doesn't
 * flag them as unused — the preview renderer invokes them reflectively, never from code.
 */
@Composable
fun KnitPreview(content: @Composable () -> Unit) {
    KnitTheme {
        Surface {
            content()
        }
    }
}

/**
 * [KnitPreview] with a picture behind every `AsyncImage`: a preview has no blob bytes for Coil to decode, so a photo,
 * a video's poster or a link card's picture would otherwise stay its loading placeholder. Every request draws the same
 * fixed gradient, light at one corner and dark at the other, so a pill drawn on it is seen over both. Kept to the
 * previews that draw media, so no other screenshot changes when it does.
 */
@OptIn(ExperimentalCoilApi::class)
@Composable
fun PreviewMedia(content: @Composable () -> Unit) {
    val handler = remember { AsyncImagePreviewHandler { previewPicture() } }
    CompositionLocalProvider(LocalAsyncImagePreviewHandler provides handler) {
        KnitPreview(content)
    }
}

private const val PICTURE_WIDTH = 400
private const val PICTURE_HEIGHT = 300
private const val PICTURE_DARK = 0xFF1F4E6B.toInt()
private const val PICTURE_LIGHT = 0xFFF6E7C8.toInt()

private fun previewPicture(): Image {
    val bitmap = createBitmap(PICTURE_WIDTH, PICTURE_HEIGHT)
    val w = PICTURE_WIDTH.toFloat()
    val h = PICTURE_HEIGHT.toFloat()
    val paint = Paint().apply { shader = LinearGradient(0f, 0f, w, h, PICTURE_DARK, PICTURE_LIGHT, Shader.TileMode.CLAMP) }
    Canvas(bitmap).drawRect(0f, 0f, w, h, paint)
    return bitmap.asImage()
}
