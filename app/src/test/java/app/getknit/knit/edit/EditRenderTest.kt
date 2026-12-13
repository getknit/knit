package app.getknit.knit.edit

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.decodeBoundedFromBytes
import app.getknit.knit.data.encodeSentPhoto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The edited picture on real Skia pixels (Robolectric's native graphics): its size after a crop and a turn, where the
 * photo's pixels land, what a box leaves of what it covers, and that the photo drawn from is never touched.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditRenderTest {
    @Test
    fun anUneditedPhotoExportsPixelForPixel() {
        val photo = patterned(120, 80)

        val out = EditRender.export(photo, ImageEdit(120, 80))

        assertEquals(120 to 80, out.width to out.height)
        assertTrue(pixels(photo).contentEquals(pixels(out)))
    }

    @Test
    fun aCropThenAQuarterTurnPutsEachPhotoPixelWhereTheGeometrySays() {
        val photo = patterned(120, 80)
        val edit = ImageEdit(120, 80).croppedTo(EditRect(10f, 5f, 70f, 45f)).rotated()

        val out = EditRender.export(photo, edit)

        assertEquals(40 to 60, out.width to out.height)
        for ((x, y) in listOf(10 to 5, 69 to 5, 10 to 44, 40 to 25, 69 to 44)) {
            // A pixel's centre, mapped: the pixel it lands in holds the photo's colour.
            val at = EditGeometry.toOutput(x + 0.5f, y + 0.5f, edit.crop, edit.quarterTurns)
            assertEquals("photo ($x, $y)", photo.getPixel(x, y), out.getPixel(at.x.toInt(), at.y.toInt()))
        }
    }

    @Test
    fun aBoxLeavesNothingOfWhatItCoversAndNothingOutsideItChanges() {
        val photo = patterned(120, 80)
        val edit = ImageEdit(120, 80).withMark(Mark.Box(EditRect(20f, 10f, 60f, 50f), Color.BLACK))

        val out = EditRender.export(photo, edit)

        for (y in 0 until 80) {
            for (x in 0 until 120) {
                val inside = x in 20 until 60 && y in 10 until 50
                assertEquals("($x, $y)", if (inside) Color.BLACK else photo.getPixel(x, y), out.getPixel(x, y))
            }
        }
    }

    @Test
    fun aBoxSurvivesTheEncodeTheEditIsSentAs() {
        val photo = patterned(120, 80)
        val edit = ImageEdit(120, 80).withMark(Mark.Box(EditRect(16f, 8f, 64f, 56f), Color.BLACK))

        val (mime, bytes) = encodeSentPhoto(EditRender.export(photo, edit))

        assertEquals("image/jpeg", mime)
        val decoded = checkNotNull(decodeBoundedFromBytes(bytes, 4096))
        // A JPEG block clear of the box's edge, where its ringing could be.
        for (y in 16 until 48) {
            for (x in 24 until 56) {
                val pixel = decoded.getPixel(x, y)
                assertTrue(
                    "($x, $y) is ${Integer.toHexString(pixel)}",
                    Color.red(pixel) < 8 && Color.green(pixel) < 8 && Color.blue(pixel) < 8,
                )
            }
        }
    }

    @Test
    fun aStrokeAndALabelAreDrawnAndThePhotoDrawnFromIsUntouched() {
        val photo = patterned(120, 80)
        val before = pixels(photo)
        val stroke = Mark.Stroke(listOf(EditPoint(10f, 70f), EditPoint(60f, 70f), EditPoint(110f, 70f)), Color.RED, 6f)
        val (w, h) = EditRender.measure("A", Mark.Label.Kind.Text)
        val label = Mark.Label("A", Mark.Label.Kind.Text, 60f, 30f, 30f, 0f, Color.YELLOW, w, h)

        val out = EditRender.export(photo, ImageEdit(120, 80).withMark(stroke).withMark(label))

        assertTrue("the photo drawn from changed", before.contentEquals(pixels(photo)))
        assertEquals("on the line", Color.RED, out.getPixel(60, 70))
        assertTrue(
            "the label drew nothing",
            (45 until 75).any { x ->
                (20 until 40).any { y -> out.getPixel(x, y) != photo.getPixel(x, y) }
            },
        )
        assertTrue("a label is measured wider than nothing", w > 0f && h > 0f)
    }

    @Test
    fun aPhotoWithTransparencyKeepsItAndAnOpaqueOneStaysOpaque() {
        val clear = patterned(40, 30).apply { setHasAlpha(true) }.also { it.setPixel(0, 0, Color.TRANSPARENT) }

        val out = EditRender.export(clear, ImageEdit(40, 30).rotated())

        assertTrue(out.hasAlpha())
        assertEquals(0, Color.alpha(out.getPixel(29, 0)))
        assertEquals("image/webp", encodeSentPhoto(out).first)
        assertNotEquals(true, EditRender.export(patterned(40, 30), ImageEdit(40, 30)).hasAlpha())
    }

    @Test(expected = IllegalArgumentException::class)
    fun anEditForAnotherSizeOfPhotoIsRefused() {
        EditRender.export(patterned(40, 30), ImageEdit(30, 40))
    }

    /** Every pixel a different colour, so a shift anywhere shows; opaque, as a decoded photo is. */
    private fun patterned(
        width: Int,
        height: Int,
    ): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(false)
            for (y in 0 until height) {
                for (x in 0 until width) setPixel(x, y, Color.rgb(64 + x % 192, 64 + y % 192, 64 + (x * 7 + y * 13) % 192))
            }
        }

    private fun pixels(bitmap: Bitmap): IntArray =
        IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
}
