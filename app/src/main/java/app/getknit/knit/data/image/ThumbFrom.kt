package app.getknit.knit.data.image

import android.graphics.Bitmap
import app.getknit.knit.data.decodeOrientedBounded
import app.getknit.knit.data.downscale
import app.getknit.knit.mesh.protocol.Thumb

/** A picture's [ThumbHash], from the exact bytes a send stores: upright (EXIF applied), first frame of an animation. */
internal object ThumbFrom {
    /**
     * [bytes]' thumb, or null when they will not decode. Never throws: a picture without a thumb is sent as it always
     * was, never refused for it.
     */
    fun picture(bytes: ByteArray): Thumb? =
        runCatching {
            val decoded = decodeOrientedBounded(bytes, ThumbHash.MAX_ENCODE_EDGE) ?: return null
            picture(decoded).also { decoded.recycle() }
        }.getOrNull()

    /** [decoded]'s thumb, or null when its pixels will not read. Never throws, and leaves [decoded] to its owner. */
    @Suppress("MagicNumber") // channel shifts of an ARGB int
    fun picture(decoded: Bitmap): Thumb? =
        runCatching {
            val small = downscale(decoded, ThumbHash.MAX_ENCODE_EDGE)
            val w = small.width
            val h = small.height
            val argb = IntArray(w * h)
            small.getPixels(argb, 0, w, 0, 0, w, h)
            if (small !== decoded) small.recycle()
            val rgba = ByteArray(argb.size * 4)
            for ((i, c) in argb.withIndex()) {
                rgba[i * 4] = (c shr 16).toByte()
                rgba[i * 4 + 1] = (c shr 8).toByte()
                rgba[i * 4 + 2] = c.toByte()
                rgba[i * 4 + 3] = (c ushr 24).toByte()
            }
            Thumb(ThumbHash.encode(w, h, rgba))
        }.getOrNull()
}
