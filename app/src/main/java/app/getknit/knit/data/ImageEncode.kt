package app.getknit.knit.data

import android.graphics.Bitmap
import android.os.Build
import java.io.ByteArrayOutputStream

/**
 * The lossy WebP format for this API level. `WEBP` (deprecated at API 30) is the only lossy WebP form on
 * API 29, and `WEBP_LOSSY` does not exist there; on 30+ the deprecated constant still works but the new
 * one is the documented form. Shared by every site that re-encodes a picture with transparency
 * (`AttachmentStore`, `WebpTranscode`, `PreviewImage`) so the branch is written once.
 */
@Suppress("DEPRECATION")
internal fun lossyWebpFormat(): Bitmap.CompressFormat =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Bitmap.CompressFormat.WEBP_LOSSY
    } else {
        Bitmap.CompressFormat.WEBP
    }

/**
 * The long edge a still photo is sent at, and the qualities it is encoded at: `AttachmentStore`'s, and what face
 * redaction encodes a covered photo at, so that `AttachmentStore.passThrough` sends the covered photo as its own bytes
 * rather than encoding it a second time.
 */
internal const val PHOTO_MAX_DIMENSION = 1280
internal const val PHOTO_JPEG_QUALITY = 85
internal const val PHOTO_WEBP_QUALITY = 85

/**
 * [bitmap] as the bytes and MIME type a still photo is sent as: JPEG at [PHOTO_JPEG_QUALITY], or lossy WebP at
 * [PHOTO_WEBP_QUALITY] when it has transparency, which JPEG would turn black. Encoded from pixels, so it carries no
 * metadata, and at `AttachmentStore`'s own qualities, so its pass-through sends these bytes as they are. Shared by face
 * redaction (ADR 2026-10.whkk) and the photo editor, so neither keeps the other's classes in a build without it.
 */
internal fun encodeSentPhoto(bitmap: Bitmap): Pair<String, ByteArray> {
    val alpha = bitmap.hasAlpha()
    val bytes =
        ByteArrayOutputStream().use { out ->
            if (alpha) {
                bitmap.compress(lossyWebpFormat(), PHOTO_WEBP_QUALITY, out)
            } else {
                bitmap.compress(Bitmap.CompressFormat.JPEG, PHOTO_JPEG_QUALITY, out)
            }
            out.toByteArray()
        }
    return (if (alpha) "image/webp" else "image/jpeg") to bytes
}
