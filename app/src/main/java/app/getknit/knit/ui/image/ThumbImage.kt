package app.getknit.knit.ui.image

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.getknit.knit.data.image.ThumbHash
import app.getknit.knit.mesh.protocol.Thumb

/**
 * [thumb] as a bitmap to draw while its picture is on the way (ADR 2026-11.sv25): at most
 * [ThumbHash.DECODED_EDGE] px a side, so cheap enough to build under `remember`. Null when the thumb will not decode,
 * and never a throw: the bubble then falls back to the arriving card.
 */
@Suppress("MagicNumber") // channel offsets of an RGBA quad and an ARGB int
internal fun thumbBitmap(thumb: Thumb): ImageBitmap? =
    runCatching {
        val image = ThumbHash.decode(thumb.bytes) ?: return null
        val rgba = image.rgba
        val argb =
            IntArray(image.width * image.height) { i ->
                val o = i * 4
                ((rgba[o + 3].toInt() and 255) shl 24) or
                    ((rgba[o].toInt() and 255) shl 16) or
                    ((rgba[o + 1].toInt() and 255) shl 8) or
                    (rgba[o + 2].toInt() and 255)
            }
        Bitmap.createBitmap(argb, image.width, image.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }.getOrNull()

/** The width / height [thumb] remembers of its picture, or null when it will not read. */
internal fun thumbRatio(thumb: Thumb): Float? = ThumbHash.aspectRatio(thumb.bytes)
