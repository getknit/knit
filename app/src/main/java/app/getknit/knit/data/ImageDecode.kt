package app.getknit.knit.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.min

/*
 * Shared image-decoding helpers used by [AvatarStore] and [AttachmentStore]. Decodes are
 * EXIF-corrected (so portrait photos aren't stored sideways) and bounded by an `inSampleSize`
 * pre-pass taken from the long side, after a cap on the pixels the header declares (so a large
 * source image, or a small file that claims one, can't OOM the full decode; #399).
 */

/**
 * Decodes [uri] applying its EXIF orientation, sub-sampling during decode so the long side lands between
 * [maxDim] and twice it ([sampleSizeFor]). Pair with [downscale] for an exact bound. Returns null if the
 * stream can't be read, also when the resolver refuses it by throwing ([openOrNull]), and when its header
 * declares more than [MAX_DECLARED_PIXELS].
 */
internal fun decodeOrientedBounded(
    context: Context,
    uri: Uri,
    maxDim: Int,
): Bitmap? = decodeOrientedBounded(maxDim) { context.contentResolver.openInputStream(uri) }

/**
 * The in-memory twin of the [Uri] overload above, for an image that never had a Uri — the in-app
 * camera's captured JPEG. Note this is *not* [decodeBoundedFromBytes], which skips EXIF orientation
 * because it only feeds the content classifier; a photo decoded without it is stored sideways.
 */
internal fun decodeOrientedBounded(
    bytes: ByteArray,
    maxDim: Int,
): Bitmap? = decodeOrientedBounded(maxDim) { ByteArrayInputStream(bytes) }

/**
 * Shared body of the two overloads above. [source] is opened three times — the bounds pre-pass, the
 * sub-sampled decode, and the EXIF read — because each consumes the stream. A source that will not open
 * at any of the three is unreadable: a picture whose orientation cannot be read is not one to send
 * as if it were upright.
 */
private fun decodeOrientedBounded(
    maxDim: Int,
    source: () -> InputStream?,
): Bitmap? {
    // inJustDecodeBounds populates bounds.outWidth/outHeight and returns null by design, so the
    // null check must be on the source, not on decodeStream's (always-null) result.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    (openOrNull(source) ?: return null).use {
        BitmapFactory.decodeStream(it, null, bounds)
    }
    if (declaresTooMany(bounds.outWidth, bounds.outHeight)) return null

    val options =
        BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDim)
        }
    val bitmap =
        (openOrNull(source) ?: return null).use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null

    val orientation =
        (openOrNull(source) ?: return null).use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    return rotatedForExif(bitmap, orientation)
}

/**
 * [decodeOrientedBounded], refusing a picture that ends before its pixels do. The decode beneath fills what a cut-short
 * file never reached with blank and answers a photo; the face review shows the person what will be sent, so a photo
 * that is only partly there is unreadable instead (ADR 2026-10.whkk).
 */
internal fun decodeWholeOriented(
    context: Context,
    uri: Uri,
    maxDim: Int,
): Bitmap? =
    if (decodesWhole(maxDim) { ImageDecoder.createSource(context.contentResolver, uri) }) {
        decodeOrientedBounded(context, uri, maxDim)
    } else {
        null
    }

/** The in-memory twin of the [Uri] overload above, for the in-app camera's JPEG. */
internal fun decodeWholeOriented(
    bytes: ByteArray,
    maxDim: Int,
): Bitmap? =
    if (decodesWhole(maxDim) { ImageDecoder.createSource(ByteBuffer.wrap(bytes)) }) {
        decodeOrientedBounded(bytes, maxDim)
    } else {
        null
    }

/**
 * Whether [source] decodes to its last pixel. [ImageDecoder] throws where the stream runs out unless it is handed a
 * partial-image listener, and none is: so a truncated JPEG (or PNG, WebP, HEIF) is false, as is one that will not open.
 * The sample is taken from the header, at least an eighth and enough that neither side passes [maxDim], so a small file
 * declaring a huge picture costs no more memory here than in the decode after it; the decoder still reads every row. A
 * header past [MAX_DECLARED_PIXELS] is refused before any row is read, as the decode after it would refuse it.
 */
private fun decodesWhole(
    maxDim: Int,
    source: () -> ImageDecoder.Source,
): Boolean =
    runCatching {
        ImageDecoder
            .decodeBitmap(source()) { decoder, info, _ ->
                check(!declaresTooMany(info.size.width, info.size.height)) { "declares too many pixels" }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(maxOf(WHOLE_CHECK_SAMPLE, wholeCheckSample(info.size.width, info.size.height, maxDim)))
            }.recycle()
    }.onFailure { Log.w(TAG, "image is not whole: ${it.javaClass.simpleName}") }
        .isSuccess

/** The smallest power of two that brings both sides to [maxDim] or under. */
internal fun wholeCheckSample(
    width: Int,
    height: Int,
    maxDim: Int,
): Int {
    var sample = 1
    while (width / sample > maxDim || height / sample > maxDim) sample *= 2
    return sample
}

private const val WHOLE_CHECK_SAMPLE = 8

/**
 * [source] opened, or null when it will not open. A content resolver refuses by throwing, not by answering
 * null: `FileNotFoundException` for a file Knit may not open, `SecurityException` for an item it holds no
 * grant for (one revoked or expired, or deleted since it was shared). Nothing above the decode caught
 * either, so a share Knit could not read crashed the app and the mesh service with it (#268).
 */
private fun openOrNull(source: () -> InputStream?): InputStream? =
    try {
        source()
    } catch (e: IOException) {
        Log.w(TAG, "image source would not open: ${e.javaClass.simpleName}")
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "image source refused: ${e.javaClass.simpleName}")
        null
    }

private const val TAG = "ImageDecode"

/**
 * [bytes]' EXIF orientation tag ([ExifInterface.ORIENTATION_UNDEFINED] when they carry none), or null when their
 * metadata will not parse — an orientation nobody can read is not one a caller may assume is upright.
 */
internal fun exifOrientation(bytes: ByteArray): Int? =
    runCatching {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
    }.getOrNull()

/** Rotates [bitmap] upright per its EXIF [orientation]; returns it unchanged when no rotation applies. */
@Suppress("MagicNumber") // rotation degrees (90/180/270) mirror the named ORIENTATION_ROTATE_* constants
private fun rotatedForExif(bitmap: Bitmap, orientation: Int): Bitmap {
    val degrees =
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
    val matrix = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

/**
 * Largest power-of-two sample size that keeps the decoded **long** side at or above [maxDim], so the coarse
 * decode never drops below the target before [downscale] applies the exact bound, and leaves it under twice
 * [maxDim]: a decode returns at most (2 × [maxDim])² pixels whatever the picture's shape. Sampling only while
 * both sides stayed above [maxDim] left a picture narrow on one side and long on the other at full size (#399).
 * A photo samples as before: [downscale] bounds by the long side, so the short side below [maxDim] costs
 * nothing. This bounds what the decode returns, not what the decoder holds on the way: an interlaced PNG or
 * a progressive JPEG keeps rows or coefficients for the whole picture whatever the sample, which only the
 * declared-pixel caps ([MAX_DECLARED_PIXELS], [PEER_MAX_DECLARED_PIXELS]) bound.
 */
internal fun sampleSizeFor(
    width: Int,
    height: Int,
    maxDim: Int,
): Int {
    if (width <= 0 || height <= 0 || maxDim <= 0) return 1
    val long = maxOf(width, height).toLong()
    var sample = 1L
    while (long / (sample * 2) >= maxDim) sample *= 2
    return sample.toInt()
}

/**
 * Whether a header's [width] × [height] passes [limit]. The bound beneath [sampleSizeFor]: whatever a decoder makes of
 * the sample size, and whatever it holds for the whole picture while it decodes, no picture whose header claims more
 * than [limit] is decoded.
 */
internal fun declaresTooMany(
    width: Int,
    height: Int,
    limit: Long = MAX_DECLARED_PIXELS,
): Boolean = width.toLong() * height.toLong() > limit

/**
 * Whether [bytes]' header declares more than [PEER_MAX_DECLARED_PIXELS]: a picture from someone else that no honest
 * sender makes. False when the header will not read, which leaves that picture to its decode.
 */
internal fun declaresPastPeerBound(bytes: ByteArray): Boolean =
    declaredSize(bytes)?.let { (width, height) -> declaresTooMany(width, height, PEER_MAX_DECLARED_PIXELS) } == true

/**
 * The most pixels a picture's header may declare and still be decoded: 2²⁸, about 268 megapixels, above a 200-megapixel
 * camera's 16 320 × 12 240, so every photo a phone takes still opens. A picture past it is unreadable, not shrunk.
 */
internal const val MAX_DECLARED_PIXELS = 1L shl 28

/**
 * The most pixels a picture someone else chose may declare and still be decoded ([decodeBoundedFromBytes], a link
 * preview's picture): 2048², 2²². Knit on Android and on iOS sends no photo past 1280 pixels on its long side and no
 * animation past 512, and iOS plays no frame past 2048². Below it, an interlaced or progressive picture's whole-image
 * buffer stays in the tens of megabytes; at [MAX_DECLARED_PIXELS] it would be a gigabyte, on a path with no tap.
 */
internal const val PEER_MAX_DECLARED_PIXELS = 1L shl 22

/**
 * Decodes a bitmap from in-memory [bytes], sub-sampled by the long side ([sampleSizeFor]) and downscaled so
 * neither side exceeds [maxDim] (so screening a peer-supplied image can't OOM); null when the header declares
 * more than [PEER_MAX_DECLARED_PIXELS], since these bytes are someone else's. For an animated GIF this yields its first frame, which
 * is enough for content classification. Returns null if the bytes can't be decoded — also when the decoder
 * throws on them instead of answering null, as Robolectric's ImageIO does on a sealed photo whose ciphertext
 * happens to start "BM" (#139): the receive-side screen stores a blob whatever it decides, and a throw from here
 * dropped it.
 */
internal fun decodeBoundedFromBytes(
    bytes: ByteArray,
    maxDim: Int,
): Bitmap? =
    runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (declaresTooMany(bounds.outWidth, bounds.outHeight, PEER_MAX_DECLARED_PIXELS)) return null
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDim)
            }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { downscale(it, maxDim) }
    }.getOrNull()

/** [bytes]' width and height as their header declares them, or null when it will not read. Nothing is decoded. */
internal fun declaredSize(bytes: ByteArray): Pair<Int, Int>? = boundsOf { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }

/**
 * [stream]'s width and height as its header declares them, or null when it will not read. Nothing is decoded, and only
 * as much of [stream] is read as the header takes; the caller closes it.
 */
internal fun declaredSize(stream: InputStream): Pair<Int, Int>? = boundsOf { BitmapFactory.decodeStream(stream, null, it) }

private inline fun boundsOf(read: (BitmapFactory.Options) -> Unit): Pair<Int, Int>? =
    runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        read(bounds)
        (bounds.outWidth to bounds.outHeight).takeIf { (w, h) -> w > 0 && h > 0 }
    }.getOrNull()

/**
 * Whether [bytes] decode, at exactly the [width] × [height] their header declares — the check a picture passes
 * before it leaves untouched (`AttachmentStore.passThrough`). Read at an eighth of the pixels: the decoder still
 * walks the whole stream, and nothing is held.
 */
internal fun decodesAt(
    bytes: ByteArray,
    width: Int,
    height: Int,
): Boolean =
    declaredSize(bytes) == (width to height) &&
        runCatching {
            val options = BitmapFactory.Options().apply { inSampleSize = PASS_THROUGH_CHECK_SAMPLE }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { it.recycle() } != null
        }.getOrDefault(false)

private const val PASS_THROUGH_CHECK_SAMPLE = 8

/** Scales [src] down so neither side exceeds [max], preserving aspect ratio; returns [src] if already within bounds. */
internal fun downscale(
    src: Bitmap,
    max: Int,
): Bitmap {
    if (src.width <= max && src.height <= max) return src
    val ratio = min(max.toFloat() / src.width, max.toFloat() / src.height)
    val w = (src.width * ratio).toInt().coerceAtLeast(1)
    val h = (src.height * ratio).toInt().coerceAtLeast(1)
    return src.scale(w, h)
}
