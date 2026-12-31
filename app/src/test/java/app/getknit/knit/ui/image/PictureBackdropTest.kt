package app.getknit.knit.ui.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.getknit.knit.data.LinkCardStore
import app.getknit.knit.data.RoomDbTest
import app.getknit.knit.data.blankPng
import app.getknit.knit.data.blob.BlobEntity
import app.getknit.knit.data.image.ThumbHash
import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** The blur beside a picture its caption widened (ADR 2026-12.k5bq), loaded through the app's own Coil components. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureBackdropTest : RoomDbTest() {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val loader by lazy {
        ImageLoader
            .Builder(context)
            .diskCache(null)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(CACHE_BYTES).build() }
            .components { knitImageComponents(db.blobDao(), mockk<LinkCardStore>(), db.stickerPackDao(), db.peerLocalPhotoDao()) }
            .build()
    }

    @Test
    fun anOpaquePictureGivesASmallDimmedBlurOfItself() {
        val backdrop = backdropOf(solid(Color.rgb(200, 100, 50)))
        assertTrue("${backdrop.width} x ${backdrop.height}", maxOf(backdrop.width, backdrop.height) <= ThumbHash.DECODED_EDGE)
        assertTrue("${backdrop.width} x ${backdrop.height} stands tall", backdrop.height > backdrop.width)
        val middle = backdrop.getPixel(backdrop.width / 2, backdrop.height / 2)
        assertEquals("opaque", 255, Color.alpha(middle))
        // The picture's own colour under 30% black, as near as a ThumbHash keeps it.
        assertEquals(140f, Color.red(middle).toFloat(), TOLERANCE)
        assertEquals(70f, Color.green(middle).toFloat(), TOLERANCE)
        assertEquals(35f, Color.blue(middle).toFloat(), TOLERANCE)
    }

    @Test
    fun aSeeThroughPictureGivesNothingToDrawBehindIt() {
        val backdrop = backdropOf(solid(Color.argb(90, 200, 100, 50)))
        assertEquals(0, Color.alpha(backdrop.getPixel(0, 0)))
    }

    @Test
    fun theBackdropIsNeverServedForThePicture() =
        runBlocking {
            hold(solid(Color.rgb(200, 100, 50)))
            assertTrue(loader.execute(backdropRequest(context, IMAGE)) is SuccessResult)
            val picture =
                loader.execute(
                    ImageRequest
                        .Builder(context)
                        .data(IMAGE)
                        .size(HEIGHT)
                        .allowHardware(false)
                        .build(),
                )
            assertEquals(WIDTH, (picture as SuccessResult).image.width)
        }

    @Test
    fun aHeaderPastThePeerCapIsRefusedHereToo() =
        runBlocking {
            hold(blankPng(2049, 2048, interlaced = true))
            val refused = loader.execute(backdropRequest(context, IMAGE))
            assertTrue("$refused", refused is ErrorResult && refused.throwable is PastBoundPicture)
        }

    private fun backdropOf(png: ByteArray): Bitmap =
        runBlocking {
            hold(png)
            val result = loader.execute(backdropRequest(context, IMAGE))
            assertTrue("$result", result is SuccessResult)
            (result as SuccessResult).image.toBitmap()
        }

    private suspend fun hold(png: ByteArray) {
        db.blobDao().insert(BlobEntity(IMAGE.hash, "image/png", png))
    }

    private fun solid(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}

private val IMAGE = BlobImage("shot", "image/png")
private const val WIDTH = 216
private const val HEIGHT = 485
private const val TOLERANCE = 12f
private const val CACHE_BYTES = 8L * 1024 * 1024
