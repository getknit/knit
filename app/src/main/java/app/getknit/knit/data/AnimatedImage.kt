package app.getknit.knit.data

/**
 * Whether an image's bytes hold more than one frame — the one fact that tells a GIF from a photo once both
 * have been through the ingest pipeline. A picked GIF is re-encoded to an animated WebP ([AttachmentStore]),
 * and a transparent PNG or a keyboard sticker becomes a *still* WebP, so the attachment's MIME cannot say
 * which one a message carries; only the frames can.
 *
 * Read from the bytes on both ends — the sender at ingest, the recipient when the blob lands
 * (`InboundPipeline.onObtained`) — exactly as a voice note's waveform is (`VoiceAudio`), so the flag costs
 * no wire field and both ends agree by construction. It drives a label ("GIF" in place of "Photo") and
 * nothing else: a wrong answer mislabels a preview, it never changes what is drawn or sent.
 *
 * Three containers can animate: GIF (a second image descriptor), WebP (the VP8X header's animation flag) and
 * PNG (an APNG `acTL` chunk ahead of the image data, claiming more than one frame). Anything else is still.
 * Every walk is bounds-checked, so truncated or hostile bytes read as still rather than throwing.
 *
 * Pure Kotlin, no Android — JVM-tested in `AnimatedImageTest`.
 */
object AnimatedImage {
    /** The attachment MIMEs whose container can carry more than one frame — the only ones worth a look. */
    val ANIMATABLE_MIMES: Set<String> = setOf("image/gif", "image/webp", "image/png")

    @Suppress("MagicNumber") // the WebP brand sits at a fixed offset in its RIFF header
    fun isAnimated(bytes: ByteArray): Boolean =
        when {
            isGif(bytes) -> gifHasSecondFrame(bytes)
            bytes.startsWith(RIFF) && bytes.matchesAt(WEBP, 8) -> webpIsAnimated(bytes)
            bytes.startsWith(PNG) -> pngIsAnimated(bytes)
            else -> false
        }

    /**
     * What a GIF's header and image descriptors declare ([GifShape]), or null when [bytes] are not a GIF. Read before
     * anything decodes one: the platform's GIF decoder (`Movie`, through giflib's `DGifSlurp`) holds every frame's
     * raster at once, one byte per pixel of the rectangle each descriptor claims, and LZW packs a flat frame about a
     * thousand to one, so these numbers, not the file's length, are what a decode costs (#404).
     *
     * A frame counts from its descriptor, before its data is read, because the decoder allocates its raster there. So
     * does every data sub-block of an extension, which giflib keeps too, one allocation and one entry in an array grown
     * one at a time for each: two bytes of file apiece. A walk that runs off the end, or meets a block that is not one,
     * stops with what it has counted: the decoder stops there too.
     */
    fun gifShape(bytes: ByteArray): GifShape? = if (isGif(bytes)) walkGif(bytes, stopAfterFrames = Int.MAX_VALUE) else null

    /**
     * A GIF's logical screen ([width] × [height]), how many image descriptors it holds ([frames]), the pixels those
     * descriptors' rectangles add up to ([rasterPixels]), and how many data sub-blocks its extensions carry
     * ([extensionBlocks]).
     */
    data class GifShape(
        val width: Int,
        val height: Int,
        val frames: Int,
        val rasterPixels: Long,
        val extensionBlocks: Int = 0,
    )

    private fun isGif(bytes: ByteArray): Boolean = bytes.size >= GIF_HEADER && (bytes.startsWith(GIF87A) || bytes.startsWith(GIF89A))

    /** A single-frame GIF with a looping extension is still — the frames are what count. */
    private fun gifHasSecondFrame(bytes: ByteArray): Boolean = isGif(bytes) && walkGif(bytes, stopAfterFrames = 2).frames > 1

    /**
     * Walks the GIF block stream to the trailer, the end of the bytes or a block that is not one, counting image
     * descriptors and their rectangles; stops early once [stopAfterFrames] are counted.
     */
    @Suppress("MagicNumber", "LoopWithTooManyJumpStatements", "CyclomaticComplexMethod") // GIF89a block layout
    private fun walkGif(
        bytes: ByteArray,
        stopAfterFrames: Int,
    ): GifShape {
        var at = GIF_HEADER
        val screenFlags = bytes.u8(10)
        if (screenFlags and 0x80 != 0) at += colorTableSize(screenFlags)
        var frames = 0
        var raster = 0L
        var extensionBlocks = 0
        walk@ while (at < bytes.size && frames < stopAfterFrames) {
            when (bytes.u8(at)) {
                0x2C -> {
                    frames++
                    if (at + 10 > bytes.size) break@walk
                    raster += bytes.u16le(at + 5).toLong() * bytes.u16le(at + 7)
                    val flags = bytes.u8(at + 9)
                    at += 10
                    if (flags and 0x80 != 0) at += colorTableSize(flags)
                    at += 1 // LZW minimum code size
                    at = skipSubBlocks(bytes, at) ?: break@walk
                }

                0x21 -> {
                    at = skipSubBlocks(bytes, at + 2) { extensionBlocks++ } ?: break@walk // introducer + label
                }

                else -> {
                    break@walk // the trailer (0x3B), or bytes that are not a block
                }
            }
        }
        return GifShape(bytes.u16le(6), bytes.u16le(8), frames, raster, extensionBlocks)
    }

    /** A packed field's colour table: 3 bytes per entry, 2^(n+1) entries. */
    @Suppress("MagicNumber") // GIF packed-field layout
    private fun colorTableSize(flags: Int): Int = 3 * (1 shl ((flags and 0x07) + 1))

    /**
     * The offset past a run of GIF data sub-blocks (size byte, data), ending at its zero terminator, calling [onBlock]
     * for each sub-block that holds data; null when the run is cut off.
     */
    private inline fun skipSubBlocks(
        bytes: ByteArray,
        start: Int,
        onBlock: () -> Unit = {},
    ): Int? {
        var at = start
        while (at < bytes.size) {
            val size = bytes.u8(at)
            at += 1 + size
            if (size == 0) return at
            onBlock()
        }
        return null
    }

    /** A WebP animates when its first chunk is the extended header (VP8X) with the animation bit set. */
    @Suppress("MagicNumber") // WebP container layout: chunk tag at 12, VP8X flags at 20
    private fun webpIsAnimated(bytes: ByteArray): Boolean = bytes.matchesAt(VP8X, 12) && bytes.size > 20 && bytes.u8(20) and 0x02 != 0

    /**
     * An APNG declares itself with an `acTL` chunk before the first `IDAT`; a plain PNG never carries one.
     * One declared frame is a still picture in APNG clothing, so it takes a frame count above one.
     */
    @Suppress("MagicNumber", "ReturnCount") // PNG chunk layout: length, type, data, CRC
    private fun pngIsAnimated(bytes: ByteArray): Boolean {
        var at = PNG.size
        while (at + 8 <= bytes.size) {
            val length = bytes.u32(at)
            if (length < 0 || length > bytes.size - at) return false // past the end: truncated, or lying
            when {
                bytes.matchesAt(ACTL, at + 4) -> return at + 12 <= bytes.size && bytes.u32(at + 8) > 1
                bytes.matchesAt(IDAT, at + 4) -> return false
            }
            at += 12 + length
        }
        return false
    }

    @Suppress("MagicNumber")
    private fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF

    /** A little-endian unsigned 16-bit field, as every GIF dimension is. */
    @Suppress("MagicNumber")
    private fun ByteArray.u16le(at: Int): Int = u8(at) or (u8(at + 1) shl 8)

    /** A big-endian unsigned 32-bit field, or -1 when it overflows an Int (no real chunk is that long). */
    @Suppress("MagicNumber")
    private fun ByteArray.u32(at: Int): Int {
        val value = (u8(at).toLong() shl 24) or (u8(at + 1).toLong() shl 16) or (u8(at + 2).toLong() shl 8) or u8(at + 3).toLong()
        return if (value > Int.MAX_VALUE) -1 else value.toInt()
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = matchesAt(prefix, 0)

    private fun ByteArray.matchesAt(
        prefix: ByteArray,
        offset: Int,
    ): Boolean = size >= offset + prefix.size && prefix.indices.all { this[offset + it] == prefix[it] }

    private fun ascii(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    /** Signature (6) + logical screen descriptor (7). */
    private const val GIF_HEADER = 13

    private val GIF87A = ascii("GIF87a")
    private val GIF89A = ascii("GIF89a")
    private val RIFF = ascii("RIFF")
    private val WEBP = ascii("WEBP")
    private val VP8X = ascii("VP8X")
    private val ACTL = ascii("acTL")
    private val IDAT = ascii("IDAT")

    @Suppress("MagicNumber") // raw file-signature bytes
    private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
}
