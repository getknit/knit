package app.getknit.knit.linkpreview

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.blankPng
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** The card picture's decode + re-encode under Robolectric's native graphics: bounded, typed, and picky about size. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewImageTest {
    private fun png(
        width: Int,
        height: Int,
    ): ByteArray =
        ByteArrayOutputStream()
            .also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", it) }
            .toByteArray()

    @Test
    fun anOpaquePictureComesBackAsABoundedJpeg() {
        val shrunk = requireNotNull(PreviewImage.shrink(png(1600, 900)))
        assertEquals("image/jpeg", shrunk.mime)
        assertTrue(shrunk.bytes.isNotEmpty())
        assertTrue(shrunk.bytes.size <= LinkPreviewBlob.IMAGE_MAX_BYTES)
        assertNotNull(
            "the result is itself decodable",
            app.getknit.knit.data
                .decodeBoundedFromBytes(shrunk.bytes, PreviewImage.MAX_DIM),
        )
    }

    @Test
    fun aBannerStillMakesACard() {
        // Long and short: the decode samples by its long side (#399), and the short side it leaves is under MIN_DIM.
        assertNotNull(PreviewImage.shrink(png(2000, 100)))
    }

    @Test
    fun aPicturePastWhatAnyPeerMaySendIsNotDecoded() {
        assertNull(PreviewImage.shrink(blankPng(2049, 2048, interlaced = true)))
        assertNotNull(PreviewImage.shrink(blankPng(2048, 2048, interlaced = true)))
    }

    @Test
    fun aTinyPictureAndGarbageYieldNothing() {
        assertNull("a favicon or tracking pixel is not a preview", PreviewImage.shrink(png(32, 32)))
        assertNull(PreviewImage.shrink(png(400, 20)))
        assertNull(PreviewImage.shrink(byteArrayOf(1, 2, 3)))
    }
}
