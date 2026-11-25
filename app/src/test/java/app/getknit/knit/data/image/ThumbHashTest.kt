package app.getknit.knit.data.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.random.Random

/**
 * The port against the upstream Java reference (evanw/thumbhash `a652ce6`): the known answers below are what
 * `ThumbHash.rgbaToThumbHash` and `thumbHashToRGBA` give for [image]'s three pictures, run on the reference itself.
 * Then the bound peer bytes are read through: nothing but a hash [ThumbHash.encode] could have written is decoded, and
 * nothing throws.
 */
class ThumbHashTest {
    private class Known(
        val kind: Int,
        val w: Int,
        val h: Int,
        val hash: String,
        val decodedW: Int,
        val decodedH: Int,
        val decodedSha256: String,
        val ratio: Float,
    )

    private val known =
        listOf(
            Known(
                kind = 0,
                w = 100,
                h = 75,
                hash = "df070a359a8087877078888888788778808008f878",
                decodedW = 32,
                decodedH = 23,
                decodedSha256 = "d7f9c45b85a964540160c47bfa7775a051e8837f9c5b236b417e95a30f46447b",
                ratio = 1.4f,
            ),
            Known(
                kind = 1,
                w = 60,
                h = 100,
                hash = "2056061c0a8c0888788887887778708188f878",
                decodedW = 18,
                decodedH = 32,
                decodedSha256 = "2c1b7de64e4f5bb72561b8fd68c89637ff859b3de75209f1bc3d510a72603447",
                ratio = 0.5714286f,
            ),
            Known(
                kind = 2,
                w = 100,
                h = 100,
                hash = "696d82150235cc0479864655a801898a088807788778808b77",
                decodedW = 32,
                decodedH = 32,
                decodedSha256 = "73abd9f79cbe4d6a37d8f44a6888717a170ba63f9f47b643cd4ef235287bc2a5",
                ratio = 1.0f,
            ),
        )

    @Test
    fun encodesAsTheReferenceDoes() {
        for (k in known) {
            assertEquals("kind ${k.kind}", k.hash, ThumbHash.encode(k.w, k.h, image(k.kind, k.w, k.h)).hex())
        }
    }

    @Test
    fun decodesAsTheReferenceDoes() {
        for (k in known) {
            val hash = k.hash.unhex()
            val decoded = checkNotNull(ThumbHash.decode(hash)) { "kind ${k.kind} must decode" }
            assertEquals("kind ${k.kind} width", k.decodedW, decoded.width)
            assertEquals("kind ${k.kind} height", k.decodedH, decoded.height)
            assertEquals("kind ${k.kind} pixels", k.decodedSha256, sha256(decoded.rgba))
            assertEquals("kind ${k.kind} ratio", k.ratio, checkNotNull(ThumbHash.aspectRatio(hash)), 0f)
            assertEquals("kind ${k.kind} alpha", k.kind == 2, ThumbHash.hasAlpha(hash))
        }
    }

    @Test
    fun everyHashTheEncoderWritesIsWellFormedAndAtMostTheCap() {
        val random = Random(seed = 5)
        val sizes = listOf(1 to 1, 1 to 100, 100 to 1, 2 to 3, 37 to 91, 91 to 37, 64 to 64, 100 to 100, 100 to 99)
        for ((w, h) in sizes) {
            for (alpha in listOf(false, true)) {
                val px = random.nextBytes(w * h * 4)
                for (i in 3 until px.size step 4) px[i] = if (alpha && random.nextBoolean()) 0 else -1
                val hash = ThumbHash.encode(w, h, px)
                assertTrue("${w}x$h alpha=$alpha is well formed (${hash.hex()})", ThumbHash.isWellFormed(hash))
                assertTrue("${w}x$h alpha=$alpha is at most ${ThumbHash.MAX_BYTES} B (${hash.size})", hash.size <= ThumbHash.MAX_BYTES)
                assertNotNull(ThumbHash.decode(hash))
            }
        }
    }

    @Test
    fun aHashOfTheWrongLengthForItsHeaderIsRefusedByEveryReader() {
        val opaque = known[0].hash.unhex()
        val transparent = known[2].hash.unhex()
        val refused =
            listOf(
                ByteArray(0),
                ByteArray(4),
                opaque.copyOf(opaque.size - 1),
                opaque.copyOf(opaque.size + 1),
                transparent.copyOf(transparent.size + 1),
                ByteArray(ThumbHash.MAX_BYTES + 1),
                // The alpha bit flipped against the length the hash has.
                opaque.copyOf().also { it[2] = (it[2].toInt() or 0x80).toByte() },
                transparent.copyOf().also { it[2] = (it[2].toInt() and 0x7f).toByte() },
            )
        for (hash in refused) assertRefused(hash)
    }

    @Test
    fun aLuminanceSizeTheEncoderNeverWritesIsRefused() {
        // Zero for either kind, and 6 or 7 on a transparent hash, whose luminance is at most 5 terms a side.
        for ((alpha, size) in listOf(false to 0, true to 0, true to 6, true to 7)) {
            for (landscape in listOf(false, true)) {
                val hash = header(alpha, landscape, size)
                val padded = hash.copyOf(hash.size + 30)
                for (n in hash.size..padded.size) assertRefused(padded.copyOf(n))
            }
        }
    }

    @Test
    fun everyWellFormedHeaderDecodesWithinTheEdge() {
        val random = Random(seed = 11)
        for (alpha in listOf(false, true)) {
            for (landscape in listOf(false, true)) {
                for (size in 1..(if (alpha) 5 else 7)) {
                    val head = header(alpha, landscape, size)
                    val n = (head.size..ThumbHash.MAX_BYTES).single { ThumbHash.isWellFormed(head.copyOf(it)) }
                    repeat(20) {
                        // The header the case names, then AC nibbles that are anything.
                        val hash = head.copyOf(n)
                        random.nextBytes(hash, head.size, n)
                        val decoded = checkNotNull(ThumbHash.decode(hash)) { "alpha=$alpha landscape=$landscape size=$size" }
                        assertTrue(decoded.width in 1..ThumbHash.DECODED_EDGE && decoded.height in 1..ThumbHash.DECODED_EDGE)
                        assertEquals(decoded.width * decoded.height * 4, decoded.rgba.size)
                    }
                }
            }
        }
    }

    @Test
    fun randomBytesNeverThrowAndDecodeOnlyWhenWellFormed() {
        val random = Random(seed = 23)
        repeat(20_000) {
            val hash = random.nextBytes(random.nextInt(0, 40))
            val wellFormed = ThumbHash.isWellFormed(hash)
            assertEquals(wellFormed, ThumbHash.decode(hash) != null)
            assertEquals(wellFormed, ThumbHash.aspectRatio(hash) != null)
            assertEquals(wellFormed, ThumbHash.hasAlpha(hash) != null)
        }
    }

    private fun assertRefused(hash: ByteArray) {
        val label = hash.hex()
        assertFalse("well formed: $label", ThumbHash.isWellFormed(hash))
        assertNull("decoded: $label", ThumbHash.decode(hash))
        assertNull("ratio: $label", ThumbHash.aspectRatio(hash))
        assertNull("alpha: $label", ThumbHash.hasAlpha(hash))
    }

    /** A hash's first five (six with alpha) bytes: the flags and [size], every DC and scale left at zero. */
    private fun header(
        alpha: Boolean,
        landscape: Boolean,
        size: Int,
    ): ByteArray {
        val header24 = if (alpha) 1 shl 23 else 0
        val header16 = size or (if (landscape) 1 shl 15 else 0)
        val bytes =
            byteArrayOf(
                header24.toByte(),
                (header24 shr 8).toByte(),
                (header24 shr 16).toByte(),
                header16.toByte(),
                (header16 shr 8).toByte(),
            )
        return if (alpha) bytes + 0 else bytes
    }

    private companion object {
        /** The reference run's three pictures, built exactly as its harness built them. */
        fun image(
            kind: Int,
            w: Int,
            h: Int,
        ): ByteArray {
            val px = ByteArray(w * h * 4)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val i = (y * w + x) * 4
                    var r: Int
                    var g: Int
                    var b: Int
                    var a = 255
                    when (kind) {
                        0 -> {
                            r = x * 255 / (w - 1)
                            g = y * 255 / (h - 1)
                            b = 128
                        }

                        1 -> {
                            r = if ((x / 10 + y / 10) % 2 == 0) 230 else 30
                            g = 40 + y
                            b = 200 - x
                        }

                        else -> {
                            val dx = x - w / 2
                            val dy = y - h / 2
                            val inside = dx * dx + dy * dy < (w / 3) * (w / 3)
                            r = 250
                            g = 200 - dy
                            b = 20 + dx
                            a = if (inside) 255 else 0
                            if (!inside) {
                                r = 0
                                g = 0
                                b = 0
                            }
                        }
                    }
                    px[i] = r.toByte()
                    px[i + 1] = g.toByte()
                    px[i + 2] = b.toByte()
                    px[i + 3] = a.toByte()
                }
            }
            return px
        }

        fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

        fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    }
}
