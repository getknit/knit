package app.getknit.knit.data.image

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * ThumbHash (© 2023 Evan Wallace, MIT; https://github.com/evanw/thumbhash at `a652ce6`), ported line for line from
 * its Java reference so the two produce the same bytes: a picture's blurred placeholder, its approximate aspect ratio
 * and whether it has transparency, in at most [MAX_BYTES] bytes.
 *
 * A sender encodes the exact picture it sends; a receiver draws [decode] until the bytes land. Peer bytes are read
 * only through [isWellFormed]: [decode], [aspectRatio] and [hasAlpha] answer null for anything else and never throw,
 * and every loop is bounded by the header's own dimensions (at most 7) and a [DECODED_EDGE]-px output.
 */
internal object ThumbHash {
    /** The largest edge [encode] takes; a larger picture gains nothing and costs time. */
    const val MAX_ENCODE_EDGE = 100

    /** The longest hash [encode] writes: an opaque square is 24 B, a transparent one 25 B. */
    const val MAX_BYTES = 25

    /** The long edge of what [decode] draws. */
    const val DECODED_EDGE = 32

    private const val HEADER_BYTES = 5
    private const val P_Q_TERMS = 3
    private const val ALPHA_TERMS = 5
    private const val OPAQUE_LUMA_LIMIT = 7
    private const val ALPHA_LUMA_LIMIT = 5

    /** A decoded placeholder: [width] × [height] pixels, RGBA row by row, not premultiplied. */
    class Image(
        val width: Int,
        val height: Int,
        val rgba: ByteArray,
    )

    /**
     * The ThumbHash of a [w] × [h] picture whose [rgba] pixels (not premultiplied) run row by row. Both edges must be at
     * most [MAX_ENCODE_EDGE].
     */
    @Suppress("CyclomaticComplexMethod", "LongMethod", "MagicNumber") // the reference's arithmetic, kept as written
    fun encode(
        w: Int,
        h: Int,
        rgba: ByteArray,
    ): ByteArray {
        require(w in 1..MAX_ENCODE_EDGE && h in 1..MAX_ENCODE_EDGE) { "${w}x$h doesn't fit in 100x100" }
        require(rgba.size == w * h * 4) { "expected ${w * h * 4} bytes, got ${rgba.size}" }

        var avgR = 0f
        var avgG = 0f
        var avgB = 0f
        var avgA = 0f
        var j = 0
        repeat(w * h) {
            val alpha = (rgba[j + 3].toInt() and 255) / 255.0f
            avgR += alpha / 255.0f * (rgba[j].toInt() and 255)
            avgG += alpha / 255.0f * (rgba[j + 1].toInt() and 255)
            avgB += alpha / 255.0f * (rgba[j + 2].toInt() and 255)
            avgA += alpha
            j += 4
        }
        if (avgA > 0) {
            avgR /= avgA
            avgG /= avgA
            avgB /= avgA
        }

        val hasAlpha = avgA < w * h
        val lLimit = if (hasAlpha) ALPHA_LUMA_LIMIT else OPAQUE_LUMA_LIMIT
        val lx = max(1, Math.round((lLimit * w).toFloat() / max(w, h).toFloat()))
        val ly = max(1, Math.round((lLimit * h).toFloat() / max(w, h).toFloat()))
        val l = FloatArray(w * h)
        val p = FloatArray(w * h)
        val q = FloatArray(w * h)
        val a = FloatArray(w * h)

        j = 0
        for (i in 0 until w * h) {
            val alpha = (rgba[j + 3].toInt() and 255) / 255.0f
            val r = avgR * (1.0f - alpha) + alpha / 255.0f * (rgba[j].toInt() and 255)
            val g = avgG * (1.0f - alpha) + alpha / 255.0f * (rgba[j + 1].toInt() and 255)
            val b = avgB * (1.0f - alpha) + alpha / 255.0f * (rgba[j + 2].toInt() and 255)
            l[i] = (r + g + b) / 3.0f
            p[i] = (r + g) / 2.0f - b
            q[i] = r - g
            a[i] = alpha
            j += 4
        }

        val lChannel = Channel(max(3, lx), max(3, ly)).encode(w, h, l)
        val pChannel = Channel(P_Q_TERMS, P_Q_TERMS).encode(w, h, p)
        val qChannel = Channel(P_Q_TERMS, P_Q_TERMS).encode(w, h, q)
        val aChannel = if (hasAlpha) Channel(ALPHA_TERMS, ALPHA_TERMS).encode(w, h, a) else null

        val isLandscape = w > h
        val header24 =
            Math.round(63.0f * lChannel.dc) or
                (Math.round(31.5f + 31.5f * pChannel.dc) shl 6) or
                (Math.round(31.5f + 31.5f * qChannel.dc) shl 12) or
                (Math.round(31.0f * lChannel.scale) shl 18) or
                (if (hasAlpha) 1 shl 23 else 0)
        val header16 =
            (if (isLandscape) ly else lx) or
                (Math.round(63.0f * pChannel.scale) shl 3) or
                (Math.round(63.0f * qChannel.scale) shl 9) or
                (if (isLandscape) 1 shl 15 else 0)
        val acStart = if (hasAlpha) HEADER_BYTES + 1 else HEADER_BYTES
        val acCount = lChannel.ac.size + pChannel.ac.size + qChannel.ac.size + (aChannel?.ac?.size ?: 0)
        val hash = ByteArray(acStart + (acCount + 1) / 2)
        hash[0] = header24.toByte()
        hash[1] = (header24 shr 8).toByte()
        hash[2] = (header24 shr 16).toByte()
        hash[3] = header16.toByte()
        hash[4] = (header16 shr 8).toByte()
        if (aChannel != null) {
            hash[5] = (Math.round(15.0f * aChannel.dc) or (Math.round(15.0f * aChannel.scale) shl 4)).toByte()
        }

        var acIndex = 0
        acIndex = lChannel.writeTo(hash, acStart, acIndex)
        acIndex = pChannel.writeTo(hash, acStart, acIndex)
        acIndex = qChannel.writeTo(hash, acStart, acIndex)
        aChannel?.writeTo(hash, acStart, acIndex)
        return hash
    }

    /**
     * Whether [hash] is one [encode] could have written: at least the header, a luminance size the header's alpha bit
     * allows (1 to 7 opaque, 1 to 5 transparent), and exactly the length that header implies. Never throws.
     */
    fun isWellFormed(hash: ByteArray): Boolean {
        if (hash.size < HEADER_BYTES || hash.size > MAX_BYTES) return false
        val header = Header.of(hash)
        val limit = if (header.hasAlpha) ALPHA_LUMA_LIMIT else OPAQUE_LUMA_LIMIT
        if (header.lumaSize !in 1..limit) return false
        val count =
            Channel.termCount(header.lx, header.ly) + 2 * Channel.termCount(P_Q_TERMS, P_Q_TERMS) +
                (if (header.hasAlpha) Channel.termCount(ALPHA_TERMS, ALPHA_TERMS) else 0)
        return hash.size == header.acStart + (count + 1) / 2
    }

    /** Whether the picture [hash] describes has transparency, or null when [hash] is not [isWellFormed]. */
    fun hasAlpha(hash: ByteArray): Boolean? = if (isWellFormed(hash)) Header.of(hash).hasAlpha else null

    /** The approximate width / height of the picture [hash] describes, or null when [hash] is not [isWellFormed]. */
    fun aspectRatio(hash: ByteArray): Float? = if (isWellFormed(hash)) Header.of(hash).ratio else null

    /** The placeholder [hash] describes, at most [DECODED_EDGE] px on its long side, or null when it is not [isWellFormed]. */
    @Suppress("CyclomaticComplexMethod", "LongMethod", "MagicNumber", "NestedBlockDepth") // the reference's arithmetic
    fun decode(hash: ByteArray): Image? {
        if (!isWellFormed(hash)) return null
        val header = Header.of(hash)
        val hasAlpha = header.hasAlpha
        val lx = header.lx
        val ly = header.ly
        val aDc = if (hasAlpha) (hash[5].toInt() and 15).toFloat() / 15.0f else 1.0f
        val aScale = if (hasAlpha) ((hash[5].toInt() shr 4) and 15).toFloat() / 15.0f else 0f

        var acIndex = 0
        val lChannel = Channel(lx, ly)
        val pChannel = Channel(P_Q_TERMS, P_Q_TERMS)
        val qChannel = Channel(P_Q_TERMS, P_Q_TERMS)
        acIndex = lChannel.decode(hash, header.acStart, acIndex, header.lScale)
        acIndex = pChannel.decode(hash, header.acStart, acIndex, header.pScale * 1.25f)
        acIndex = qChannel.decode(hash, header.acStart, acIndex, header.qScale * 1.25f)
        val aChannel = if (hasAlpha) Channel(ALPHA_TERMS, ALPHA_TERMS).also { it.decode(hash, header.acStart, acIndex, aScale) } else null
        val lAc = lChannel.ac
        val pAc = pChannel.ac
        val qAc = qChannel.ac

        val ratio = header.ratio
        val w = Math.round(if (ratio > 1.0f) DECODED_EDGE.toFloat() else DECODED_EDGE * ratio)
        val h = Math.round(if (ratio > 1.0f) DECODED_EDGE / ratio else DECODED_EDGE.toFloat())
        val rgba = ByteArray(w * h * 4)
        val cxStop = max(lx, if (hasAlpha) ALPHA_TERMS else P_Q_TERMS)
        val cyStop = max(ly, if (hasAlpha) ALPHA_TERMS else P_Q_TERMS)
        val fx = FloatArray(cxStop)
        val fy = FloatArray(cyStop)
        var i = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                var l = header.lDc
                var p = header.pDc
                var q = header.qDc
                var a = aDc

                for (cx in 0 until cxStop) fx[cx] = Math.cos(Math.PI / w * (x + 0.5f) * cx).toFloat()
                for (cy in 0 until cyStop) fy[cy] = Math.cos(Math.PI / h * (y + 0.5f) * cy).toFloat()

                var j = 0
                for (cy in 0 until ly) {
                    val fy2 = fy[cy] * 2.0f
                    var cx = if (cy > 0) 0 else 1
                    while (cx * ly < lx * (ly - cy)) {
                        l += lAc[j] * fx[cx] * fy2
                        cx++
                        j++
                    }
                }

                j = 0
                for (cy in 0 until P_Q_TERMS) {
                    val fy2 = fy[cy] * 2.0f
                    var cx = if (cy > 0) 0 else 1
                    while (cx < P_Q_TERMS - cy) {
                        val f = fx[cx] * fy2
                        p += pAc[j] * f
                        q += qAc[j] * f
                        cx++
                        j++
                    }
                }

                if (aChannel != null) {
                    val aAc = aChannel.ac
                    j = 0
                    for (cy in 0 until ALPHA_TERMS) {
                        val fy2 = fy[cy] * 2.0f
                        var cx = if (cy > 0) 0 else 1
                        while (cx < ALPHA_TERMS - cy) {
                            a += aAc[j] * fx[cx] * fy2
                            cx++
                            j++
                        }
                    }
                }

                val b = l - 2.0f / 3.0f * p
                val r = (3.0f * l - b + q) / 2.0f
                val g = r - q
                rgba[i] = max(0, Math.round(255.0f * min(1f, r))).toByte()
                rgba[i + 1] = max(0, Math.round(255.0f * min(1f, g))).toByte()
                rgba[i + 2] = max(0, Math.round(255.0f * min(1f, b))).toByte()
                rgba[i + 3] = max(0, Math.round(255.0f * min(1f, a))).toByte()
                i += 4
            }
        }
        return Image(w, h, rgba)
    }

    /** The fixed fields of a hash at least [HEADER_BYTES] long; nothing past them is read. */
    @Suppress("MagicNumber") // bit positions of the reference's header
    private class Header private constructor(
        header24: Int,
        header16: Int,
    ) {
        val hasAlpha = (header24 shr 23) != 0
        val isLandscape = (header16 shr 15) != 0

        /** The luminance size the header stores: the short side's for a landscape picture, else the long side's. */
        val lumaSize = header16 and 7
        private val limit = if (hasAlpha) ALPHA_LUMA_LIMIT else OPAQUE_LUMA_LIMIT
        val lx = max(3, if (isLandscape) limit else lumaSize)
        val ly = max(3, if (isLandscape) lumaSize else limit)

        /** The reference's `thumbHashToApproximateAspectRatio`: unclamped sizes, nonzero once [isWellFormed]. */
        val ratio = (if (isLandscape) limit else lumaSize).toFloat() / (if (isLandscape) lumaSize else limit).toFloat()
        val acStart = if (hasAlpha) HEADER_BYTES + 1 else HEADER_BYTES
        val lDc = (header24 and 63).toFloat() / 63.0f
        val pDc = ((header24 shr 6) and 63).toFloat() / 31.5f - 1.0f
        val qDc = ((header24 shr 12) and 63).toFloat() / 31.5f - 1.0f
        val lScale = ((header24 shr 18) and 31).toFloat() / 31.0f
        val pScale = ((header16 shr 3) and 63).toFloat() / 63.0f
        val qScale = ((header16 shr 9) and 63).toFloat() / 63.0f

        companion object {
            fun of(hash: ByteArray): Header =
                Header(
                    header24 = (hash[0].toInt() and 255) or ((hash[1].toInt() and 255) shl 8) or ((hash[2].toInt() and 255) shl 16),
                    header16 = (hash[3].toInt() and 255) or ((hash[4].toInt() and 255) shl 8),
                )
        }
    }

    /** One channel's DCT terms: [dc], and the [ac] terms of the triangle `cx * ny < nx * (ny - cy)`, normalised. */
    private class Channel(
        val nx: Int,
        val ny: Int,
    ) {
        var dc = 0f
        val ac = FloatArray(termCount(nx, ny))
        var scale = 0f

        @Suppress("MagicNumber") // the reference's DCT arithmetic
        fun encode(
            w: Int,
            h: Int,
            channel: FloatArray,
        ): Channel {
            var n = 0
            val fx = FloatArray(w)
            for (cy in 0 until ny) {
                var cx = 0
                while (cx * ny < nx * (ny - cy)) {
                    var f = 0f
                    for (x in 0 until w) fx[x] = Math.cos(Math.PI / w * cx * (x + 0.5f)).toFloat()
                    for (y in 0 until h) {
                        val fy = Math.cos(Math.PI / h * cy * (y + 0.5f)).toFloat()
                        for (x in 0 until w) f += channel[x + y * w] * fx[x] * fy
                    }
                    f /= w * h
                    if (cx > 0 || cy > 0) {
                        ac[n++] = f
                        scale = max(scale, abs(f))
                    } else {
                        dc = f
                    }
                    cx++
                }
            }
            if (scale > 0) {
                for (i in ac.indices) ac[i] = 0.5f + 0.5f / scale * ac[i]
            }
            return this
        }

        @Suppress("MagicNumber") // nibble arithmetic
        fun decode(
            hash: ByteArray,
            start: Int,
            index: Int,
            scale: Float,
        ): Int {
            var at = index
            for (i in ac.indices) {
                val data = hash[start + (at shr 1)].toInt() shr ((at and 1) shl 2)
                ac[i] = ((data and 15).toFloat() / 7.5f - 1.0f) * scale
                at++
            }
            return at
        }

        @Suppress("MagicNumber") // nibble arithmetic
        fun writeTo(
            hash: ByteArray,
            start: Int,
            index: Int,
        ): Int {
            var at = index
            for (v in ac) {
                val k = start + (at shr 1)
                hash[k] = (hash[k].toInt() or (Math.round(15.0f * v) shl ((at and 1) shl 2))).toByte()
                at++
            }
            return at
        }

        companion object {
            fun termCount(
                nx: Int,
                ny: Int,
            ): Int {
                var n = 0
                for (cy in 0 until ny) {
                    var cx = if (cy > 0) 0 else 1
                    while (cx * ny < nx * (ny - cy)) {
                        n++
                        cx++
                    }
                }
                return n
            }
        }
    }
}
