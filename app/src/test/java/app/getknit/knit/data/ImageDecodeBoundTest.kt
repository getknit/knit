package app.getknit.knit.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The bound every decode in `ImageDecode.kt` keeps (#399): the sample comes from the long side, so a picture narrow on
 * one side and long on the other is no longer decoded at full size, and a header declaring more than
 * [MAX_DECLARED_PIXELS], or [PEER_MAX_DECLARED_PIXELS] for someone else's bytes, is refused before any decode.
 * Native graphics, so the platform's own codecs decide, as on a phone.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageDecodeBoundTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(context.cacheDir, "bound-${System.nanoTime()}").apply { mkdirs() }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun uriOf(bytes: ByteArray): Uri = Uri.fromFile(File(dir, "pick-${System.nanoTime()}").apply { writeBytes(bytes) })

    @Test
    fun aThinPictureSamplesByItsLongSide() {
        // Both sides had to stay above the bound for the old loop to halve, so this sampled 1: a gigabyte at full size.
        assertTrue(sampleSizeFor(THIN_W, THIN_H, PHOTO) >= 128)
        assertTrue(sampleSizeFor(THIN_W, THIN_H, SCREEN) >= 256)
        assertTrue(sampleSizeFor(THIN_H, THIN_W, SCREEN) >= 256)
    }

    @Test
    fun aPhotoSamplesAsItDidBefore() {
        assertEquals(2, sampleSizeFor(4000, 3000, PHOTO))
        assertEquals(1, sampleSizeFor(PHOTO, PHOTO, PHOTO))
        assertEquals(1, sampleSizeFor(10, 10, PHOTO))
        assertEquals(1, sampleSizeFor(0, 3000, PHOTO))
    }

    @Test
    fun theLongSideLandsBetweenTheBoundAndTwiceIt() {
        val sides = listOf(1, 63, 255, 256, 511, 512, 1023, 1279, 1280, 2559, 2560, 4000, 16_320, 200_000, 65_535)
        for (maxDim in listOf(1, 100, SCREEN, PHOTO, 4096)) {
            for (w in sides) {
                for (h in sides) {
                    val sample = sampleSizeFor(w, h, maxDim)
                    val long = maxOf(w, h) / sample
                    assertTrue("$w × $h at $maxDim samples $sample", Integer.bitCount(sample) == 1)
                    assertTrue("$w × $h at $maxDim keeps $long", long < 2 * maxDim)
                    assertTrue("$w × $h at $maxDim drops to $long", long >= maxDim || sample == 1)
                }
            }
        }
    }

    @Test
    fun theDeclaredCapAdmitsEveryPhoneCamera() {
        assertFalse(declaresTooMany(16_320, 12_240)) // a 200-megapixel camera
        assertFalse(declaresTooMany(THIN_W, THIN_H))
        assertTrue(declaresTooMany(20_000, 20_000))
        assertTrue(declaresTooMany(Int.MAX_VALUE, Int.MAX_VALUE)) // no overflow to a small or negative count
    }

    @Test
    fun thePeerCapAdmitsWhatEveryKnitSends() {
        assertFalse(declaresTooMany(PHOTO, PHOTO, PEER_MAX_DECLARED_PIXELS))
        assertFalse(declaresTooMany(2048, 2048, PEER_MAX_DECLARED_PIXELS))
        assertTrue(declaresTooMany(2049, 2048, PEER_MAX_DECLARED_PIXELS))
        assertTrue(declaresTooMany(THIN_W, THIN_H, PEER_MAX_DECLARED_PIXELS))
        assertTrue(declaresPastPeerBound(blankPng(2049, 2048)))
        assertFalse(declaresPastPeerBound(blankPng(2048, 2048)))
        assertFalse("a header that will not read is left to its decode", declaresPastPeerBound(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun aThinPickDecodesBounded() {
        val png = blankPng(THIN_W, THIN_H)
        assertTrue("the fixture is a small file: ${png.size} bytes", png.size < 100_000)
        assertWithinTwice(checkNotNull(decodeOrientedBounded(png, PHOTO)), PHOTO)
        assertWithinTwice(checkNotNull(decodeOrientedBounded(context, uriOf(png), PHOTO)), PHOTO)
    }

    @Test
    fun aThinPeerPictureUnderThePeerCapDecodesBounded() {
        val png = blankPng(PEER_THIN_W, PEER_THIN_H)
        for (maxDim in listOf(SCREEN, AVATAR)) {
            val bitmap = checkNotNull(decodeBoundedFromBytes(png, maxDim)) { "at $maxDim" }
            assertTrue("${bitmap.width} × ${bitmap.height} at $maxDim", maxOf(bitmap.width, bitmap.height) <= maxDim)
        }
    }

    @Test
    fun aPeerPicturePastThePeerCapIsNotDecoded() {
        // Interlaced, the decoder holds the whole picture whatever the sample: the cap is the only bound on it.
        assertNull(decodeBoundedFromBytes(blankPng(THIN_W, THIN_H, interlaced = true), SCREEN))
        assertNull(decodeBoundedFromBytes(blankPng(THIN_W, THIN_H), SCREEN))
        assertNull(decodeBoundedFromBytes(blankPng(2049, 2048, interlaced = true), AVATAR))
        assertNotNull(decodeBoundedFromBytes(blankPng(2048, 2048, interlaced = true), AVATAR))
    }

    @Test
    fun aHeaderPastTheCapIsUnreadableOnEveryPath() {
        // 400 megapixels in a small file: it would sample to a bounded decode, and is refused before one all the same.
        val png = blankPng(20_000, 20_000)
        assertNull(decodeBoundedFromBytes(png, SCREEN))
        assertNull(decodeOrientedBounded(png, PHOTO))
        assertNull(decodeOrientedBounded(context, uriOf(png), PHOTO))
        assertNull(decodeWholeOriented(png, PHOTO))
        assertNull(decodeWholeOriented(context, uriOf(png), PHOTO))
    }

    private fun assertWithinTwice(
        bitmap: Bitmap,
        maxDim: Int,
    ) {
        val pixels = bitmap.width.toLong() * bitmap.height
        assertTrue("${bitmap.width} × ${bitmap.height} at $maxDim", pixels <= 4L * maxDim * maxDim)
        assertTrue("${bitmap.width} × ${bitmap.height} at $maxDim", maxOf(bitmap.width, bitmap.height) < 2 * maxDim)
    }
}

private const val THIN_W = 1279
private const val THIN_H = 200_000
private const val PHOTO = 1280
private const val SCREEN = 512
private const val AVATAR = 256
private const val PEER_THIN_W = 100
private const val PEER_THIN_H = 40_000
