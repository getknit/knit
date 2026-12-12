package app.getknit.knit.data.webp

import java.io.ByteArrayOutputStream

/**
 * GIFs written in the test with real LZW compression, so a flat frame packs about a thousand to one, as a crafted
 * file's does, and a gradient packs as a real picture's does. [AnimationFixtures.gif] never compresses, which is right
 * for checking the transcode's colours but cannot reach the declared sizes #404 is about inside a file a test can hold.
 *
 * Every frame's data is valid and covers every pixel of its rectangle, so the platform's decoder (`Movie`, through
 * giflib) decodes it whole: what it holds is what it would hold for a real file of that shape.
 */
class GifWriter(
    private val width: Int,
    private val height: Int,
) {
    private val out = ByteArrayOutputStream()

    init {
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        out.u16(width)
        out.u16(height)
        out.write(GLOBAL_TABLE_256)
        out.write(0) // background colour index
        out.write(0) // pixel aspect ratio
        out.write(PALETTE)
        // NETSCAPE2.0: loop for ever.
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
    }

    /** A comment extension of [count] one-byte sub-blocks: what giflib keeps one allocation for apiece. */
    fun comment(count: Int): GifWriter {
        out.write(byteArrayOf(0x21, 0xFE.toByte()))
        repeat(count) { out.write(byteArrayOf(1, 0x20)) }
        out.write(0)
        return this
    }

    /**
     * One frame covering [w] × [h] at ([x], [y]), shown [delayMs] and disposed to none, its pixels the palette
     * [indices] row by row, compressed by [lzw]. [compressed], when given, is that data already made, for a frame
     * repeated many times.
     */
    @Suppress("LongParameterList") // a frame's rectangle, its time and its pixels
    fun frame(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        delayMs: Int,
        indices: ByteArray? = null,
        compressed: ByteArray? = null,
    ): GifWriter {
        // Graphic control: dispose to none, the delay in hundredths, no transparency.
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04))
        out.u16(delayMs / 10)
        out.write(byteArrayOf(0x00, 0x00))
        out.write(0x2C)
        out.u16(x)
        out.u16(y)
        out.u16(w)
        out.u16(h)
        out.write(0) // no local table, not interlaced
        out.write(compressed ?: lzw(requireNotNull(indices)))
        return this
    }

    /** The finished file. */
    fun bytes(): ByteArray {
        out.write(0x3B)
        return out.toByteArray()
    }

    companion object {
        /** A frame of one colour everywhere, [w] × [h]. */
        fun flat(
            w: Int,
            h: Int,
            index: Int,
        ): ByteArray = ByteArray(w * h) { index.toByte() }

        /**
         * A diagonal gradient across the palette, moved [shift] steps: a picture's smooth areas, which LZW packs a few
         * to one, as it packs a real GIF's.
         */
        fun gradient(
            w: Int,
            h: Int,
            shift: Int,
        ): ByteArray {
            val out = ByteArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) out[y * w + x] = ((x + y) / GRADIENT_STEP + shift).toByte()
            }
            return out
        }

        /**
         * [indices] as GIF image data, with an 8-bit minimum code size: standard GIF LZW, codes from 9 to 12 bits, a
         * clear code whenever the table fills, in sub-blocks of at most 255 bytes. The code size grows when the
         * decoder's would: after the `2^n - 258`th code since a clear, as giflib's `DGifDecompressInput` counts.
         */
        @Suppress("CyclomaticComplexMethod") // one LZW loop
        fun lzw(indices: ByteArray): ByteArray {
            val bits = BitWriter()
            // The table (prefix code × next byte → code), valid only where its stamp is this run's: a clear resets it
            // by moving the stamp, not by filling a million entries.
            val codes = IntArray(MAX_CODES * 256)
            val stamps = IntArray(MAX_CODES * 256)
            var stamp = 1
            var width = MIN_CODE_SIZE + 1
            var next = FIRST_CODE
            var sinceClear = 0

            fun emit(code: Int) {
                bits.write(code, width)
                sinceClear++
                if (FIRST_CODE + sinceClear > (1 shl width) && width < MAX_BITS) width++
            }

            bits.write(CLEAR, width)
            if (indices.isEmpty()) {
                bits.write(END, width)
                return subBlocks(bits.bytes())
            }
            var prefix = indices[0].toInt() and 0xFF
            for (i in 1 until indices.size) {
                val c = indices[i].toInt() and 0xFF
                val key = prefix * 256 + c
                if (stamps[key] == stamp) {
                    prefix = codes[key]
                    continue
                }
                emit(prefix)
                if (next < MAX_CODES) {
                    codes[key] = next++
                    stamps[key] = stamp
                } else {
                    bits.write(CLEAR, width)
                    stamp++
                    width = MIN_CODE_SIZE + 1
                    next = FIRST_CODE
                    sinceClear = 0
                }
                prefix = c
            }
            emit(prefix)
            bits.write(END, width)
            return subBlocks(bits.bytes())
        }

        private fun subBlocks(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(MIN_CODE_SIZE)
            var at = 0
            while (at < data.size) {
                val n = minOf(SUB_BLOCK, data.size - at)
                out.write(n)
                out.write(data, at, n)
                at += n
            }
            out.write(0)
            return out.toByteArray()
        }

        private fun ByteArrayOutputStream.u16(value: Int) {
            write(value and 0xFF)
            write((value shr 8) and 0xFF)
        }

        /** A 256-entry palette: a hue ramp, so neighbouring indices are neighbouring colours. */
        private val PALETTE =
            ByteArray(256 * 3).also { table ->
                for (i in 0 until 256) {
                    val hsv = floatArrayOf(i * 360f / 256, 0.6f, 0.9f)
                    val color = android.graphics.Color.HSVToColor(hsv)
                    table[i * 3] =
                        android.graphics.Color
                            .red(color)
                            .toByte()
                    table[i * 3 + 1] =
                        android.graphics.Color
                            .green(color)
                            .toByte()
                    table[i * 3 + 2] =
                        android.graphics.Color
                            .blue(color)
                            .toByte()
                }
            }

        /** Logical screen flags: a global table of 256 entries, 8 bits of colour resolution. */
        private const val GLOBAL_TABLE_256 = 0xF7
        private const val MIN_CODE_SIZE = 8
        private const val CLEAR = 256
        private const val END = 257
        private const val FIRST_CODE = 258
        private const val MAX_BITS = 12
        private const val MAX_CODES = 1 shl MAX_BITS
        private const val SUB_BLOCK = 255
        private const val GRADIENT_STEP = 4
    }

    /** Packs codes least-significant bit first, as GIF's LZW stream is. */
    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var acc = 0
        private var count = 0

        fun write(
            code: Int,
            width: Int,
        ) {
            acc = acc or (code shl count)
            count += width
            while (count >= 8) {
                out.write(acc and 0xFF)
                acc = acc ushr 8
                count -= 8
            }
        }

        fun bytes(): ByteArray {
            if (count > 0) out.write(acc and 0xFF)
            acc = 0
            count = 0
            return out.toByteArray()
        }
    }
}
