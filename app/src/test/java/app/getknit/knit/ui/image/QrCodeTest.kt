package app.getknit.knit.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.mesh.crypto.VerifyPayload
import app.getknit.knit.ui.scan.QrDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The code a phone shows reads back, through the scanner's own decoder, as what it was made from. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QrCodeTest {
    private fun pixels(bitmap: Bitmap) =
        IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }

    @Test
    fun aRenderedPayloadScansBackToItself() {
        val payload = VerifyPayload.encode("s4mpl3n0d3", "BUNDLE-abcdef0123456789")

        val bitmap = checkNotNull(QrCode.render(payload, SIZE_PX)) { "nothing rendered" }.asAndroidBitmap()

        assertEquals(SIZE_PX to SIZE_PX, bitmap.width to bitmap.height)
        val pixels = pixels(bitmap)
        assertEquals("black on white, whatever the theme", setOf(Color.BLACK, Color.WHITE), pixels.toSet())
        val luma = ByteArray(pixels.size) { Color.red(pixels[it]).toByte() }
        assertEquals(payload, QrDecoder.decode(luma, SIZE_PX, 1, SIZE_PX, SIZE_PX))
    }

    @Test
    fun aPayloadNoCodeCanHoldRendersNothing() {
        assertNotNull(QrCode.render("x".repeat(MOST_BYTES), SIZE_PX))
        assertNull(QrCode.render("x".repeat(MOST_BYTES + 1), SIZE_PX))
    }

    private companion object {
        const val SIZE_PX = 480

        /** The most a QR code carries in byte mode: version 40 at error correction L (ISO/IEC 18004). */
        const val MOST_BYTES = 2_953
    }
}
