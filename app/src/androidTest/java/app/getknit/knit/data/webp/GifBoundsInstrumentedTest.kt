package app.getknit.knit.data.webp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.get
import app.getknit.knit.data.AnimatedImage
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.AttachmentStore.IngestResult
import app.getknit.knit.data.crypto.DatabaseKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * The GIF door's bounds (#404) against the platform's own decoder, which the JVM tests cannot run: `Movie`, through
 * giflib's `DGifSlurp`, holds every frame's raster, every extension sub-block and its screen-sized bitmaps at once.
 *
 * - **On every bound**, a GIF whose frames are real LZW covering every pixel decodes whole and becomes a WebP, and the
 *   native heap it costs stays inside what the bounds were sized for ([ON_BOUND_BUDGET]).
 * - **One past a bound**, the same kind of file is refused at [AttachmentStore]'s door as unreadable, quickly, and
 *   costs next to nothing ([REFUSED_BUDGET]): before #404 each went to `Movie`, the 4096² one at about 192 MiB.
 * - **GIFs shaped like real ones** (a keyboard reaction, a screen recording of changed rectangles, a flat cartoon), at
 *   real LZW ratios, pass every bound and become a WebP: the bounds refuse what a crafted file declares, not what an
 *   honest one holds.
 *
 * The cost is the peak of `Debug.getNativeHeapAllocatedSize()` (where a Bitmap's pixels live since Android 8) above
 * where it stood, sampled while the work runs. The app runs beside the test (`.agents/context/testing.md`, I1), so its
 * own allocations are noise in the number: the budgets leave room for that, and the number is logged under [TAG].
 *
 *     ./gradlew :app:pixel7api33DebugAndroidTest \
 *         -Pandroid.testInstrumentationRunnerArguments.class=app.getknit.knit.data.webp.GifBoundsInstrumentedTest
 */
class GifBoundsInstrumentedTest {
    /** The fixture itself: what [GifWriter] compresses, the platform decodes back to the same pixels. */
    @Test
    fun theWritersLzwDecodesToItsOwnPixels() {
        val w = 300
        val h = 200
        val gif = GifWriter(w, h).frame(0, 0, w, h, delayMs = 100, indices = GifWriter.gradient(w, h, shift = 0)).bytes()
        val decoded = firstFrame(gif)
        assertEquals(w, decoded.width)
        // The first and the last pixel decode to their own colours, so every code between was read as written.
        val pixels = GifWriter.gradient(w, h, shift = 0)
        assertEquals(describe(colourOf(pixels.first().toInt() and 0xFF)), describe(decoded[0, 0]))
        assertEquals(describe(colourOf(pixels.last().toInt() and 0xFF)), describe(decoded[w - 1, h - 1]))
    }

    /** 2048² a side, the screen's whole bound, and 16 whole frames of it: 2²⁶ px of raster, the raster's bound. */
    @Test
    fun aGifOnTheScreenAndRasterBoundsDecodesWholeWithinItsBudget() {
        val side = 2048
        val frames = (WebpTranscode.MAX_GIF_RASTER_PIXELS / (side.toLong() * side)).toInt()
        val writer = GifWriter(side, side)
        val first = GifWriter.lzw(GifWriter.flat(side, side, FIRST_INDEX))
        val rest = GifWriter.lzw(GifWriter.flat(side, side, OTHER_INDEX))
        repeat(frames) { writer.frame(0, 0, side, side, delayMs = 100, compressed = if (it == 0) first else rest) }
        val gif = writer.bytes()
        val shape = requireNotNull(AnimatedImage.gifShape(gif))
        assertEquals("on the raster bound", WebpTranscode.MAX_GIF_RASTER_PIXELS, shape.rasterPixels)
        assertEquals("on the screen bound", WebpTranscode.MAX_GIF_SCREEN_PIXELS, side.toLong() * side)
        assertNull(WebpTranscode.gifPastBounds(gif))

        // giflib holds every frame's raster at once, a byte a pixel: a cost under that means the meter missed the decode,
        // or the decoder stopped before the last frame.
        val webp = transcodedWithin(ON_BOUND_BUDGET, "on the screen and raster bounds", gif, floor = WebpTranscode.MAX_GIF_RASTER_PIXELS)

        // The first frame's far corner is its own colour: the decoder read the whole frame, not a prefix of it.
        val shown = firstFrame(webp)
        // Lossy WebP moves a flat colour by a step or two; the other frames' colour is far from it on every channel.
        val corner = shown[shown.width - 1, shown.height - 1]
        val wanted = colourOf(FIRST_INDEX)
        assertTrue("corner ${describe(corner)}, wanted ${describe(wanted)}", AnimationFixtures.near(corner, wanted, tolerance = 8))
        assertTrue(!AnimationFixtures.near(colourOf(OTHER_INDEX), wanted, tolerance = 8))
    }

    @Test
    fun aGifOnTheFrameBoundDecodesWithinItsBudget() {
        val side = 64
        val writer = GifWriter(side, side)
        repeat(AnimatedFrames.MAX_SOURCE_FRAMES) {
            writer.frame(0, 0, side, side, delayMs = 20, indices = GifWriter.gradient(side, side, shift = it))
        }
        transcodedWithin(ON_BOUND_BUDGET, "on the frame bound", writer.bytes())
    }

    @Test
    fun aGifOnTheExtensionBoundDecodesWithinItsBudget() {
        val side = 128
        val gif =
            GifWriter(side, side)
                .comment(WebpTranscode.MAX_GIF_EXTENSION_BLOCKS - 2 - 2) // the loop's two, each frame's control one
                .frame(0, 0, side, side, delayMs = 100, indices = GifWriter.gradient(side, side, shift = 0))
                .frame(0, 0, side, side, delayMs = 100, indices = GifWriter.gradient(side, side, shift = 40))
                .bytes()
        assertEquals(WebpTranscode.MAX_GIF_EXTENSION_BLOCKS, AnimatedImage.gifShape(gif)?.extensionBlocks)

        transcodedWithin(ON_BOUND_BUDGET, "on the extension bound", gif)
    }

    /**
     * One past each bound, every frame real LZW that `Movie` would decode whole: refused at the door, as unreadable,
     * without the decoder's cost or its time.
     */
    @Test
    fun aGifPastEachBoundIsRefusedAtTheDoorWithoutTheDecodersCost() {
        val store = appStore()
        val past =
            listOf(
                // Before #404: two screen-sized bitmaps in Movie and one in MovieSource, 64 MiB each, and 32 MB of raster.
                "a 4096² screen of two whole frames" to wholeFrames(4096, frames = 2),
                "a 2049 × 2048 screen" to pixelFrames(2049, 2048, frames = 2),
                "1001 frames" to pixelFrames(1, 1, frames = AnimatedFrames.MAX_SOURCE_FRAMES + 1),
                "17 whole 2048² frames" to wholeFrames(2048, frames = 17),
                // Before #404: about 4M sub-blocks kept by giflib, each its own allocation.
                "8 MiB of one-byte extension sub-blocks" to pixelFrames(1, 1, frames = 2, comments = MAX_BYTES / 2 - 2048),
            )
        for ((case, gif) in past) {
            assertTrue("$case: ${gif.size} B", gif.size <= MAX_BYTES)
            // Timed inside the measured work: the collection before it is not the door's time.
            val (timed, cost) =
                peakNativeDuring {
                    val started = SystemClock.elapsedRealtime()
                    runBlocking { store.ingest(gif, "image/gif") } to SystemClock.elapsedRealtime() - started
                }
            val (result, tookMs) = timed
            Log.i(TAG, "refused: $case, ${gif.size} B, ${mib(cost)} MiB native, $tookMs ms")
            assertEquals(case, IngestResult.Failed(IngestResult.Reason.Unreadable), result)
            assertTrue("$case cost ${mib(cost)} MiB", cost < REFUSED_BUDGET)
            assertTrue("$case took $tookMs ms", tookMs < REFUSED_WITHIN_MS)
        }
    }

    /**
     * Shaped like what people send, at the ratios LZW reaches on them: each is within every bound, under the 8 MiB the
     * door reads, and becomes an animated WebP.
     */
    @Test
    fun gifsShapedLikeRealOnesPassTheBoundsAndBecomeWebp() {
        val shaped =
            listOf(
                // A keyboard or GIF-service reaction: 480 × 270, eight seconds at 15 fps, every frame whole.
                "a reaction GIF" to reaction(),
                // A screen recording, optimised: one whole 1280 × 720 frame, then only the rectangle that changed.
                "a screen recording" to screenRecording(),
                // A flat cartoon, the most LZW packs a real picture: 1000 × 750, large areas of one colour.
                "a flat cartoon" to
                    GifWriter(1000, 750).apply { repeat(30) { frame(0, 0, 1000, 750, 100, indices = cartoon(1000, 750, it)) } }.bytes(),
            )
        for ((case, gif) in shaped) {
            val shape = requireNotNull(AnimatedImage.gifShape(gif))
            Log.i(
                TAG,
                "$case: ${gif.size} B, ${shape.width}x${shape.height}, ${shape.frames} frames, ${shape.rasterPixels / gif.size}:1 raster",
            )
            assertTrue("$case: ${gif.size} B", gif.size <= MAX_BYTES)
            assertNull(case, WebpTranscode.gifPastBounds(gif))
            transcodedWithin(ON_BOUND_BUDGET, case, gif)
        }
    }

    /** A [side]² GIF of [frames] whole frames of one colour, each real LZW `Movie` would decode whole. */
    private fun wholeFrames(
        side: Int,
        frames: Int,
    ): ByteArray {
        val flat = GifWriter.lzw(GifWriter.flat(side, side, FIRST_INDEX))
        return GifWriter(side, side).apply { repeat(frames) { frame(0, 0, side, side, 100, compressed = flat) } }.bytes()
    }

    /** A [w] × [h] screen of [frames] one-pixel frames, after a comment of [comments] one-byte sub-blocks. */
    private fun pixelFrames(
        w: Int,
        h: Int,
        frames: Int,
        comments: Int = 0,
    ): ByteArray {
        val pixel = GifWriter.lzw(GifWriter.flat(1, 1, FIRST_INDEX))
        val writer = GifWriter(w, h)
        if (comments > 0) writer.comment(comments)
        repeat(frames) { writer.frame(0, 0, 1, 1, 20, compressed = pixel) }
        return writer.bytes()
    }

    private fun reaction(): ByteArray =
        GifWriter(480, 270).apply { repeat(120) { frame(0, 0, 480, 270, 70, indices = GifWriter.gradient(480, 270, shift = it)) } }.bytes()

    private fun screenRecording(): ByteArray {
        val writer = GifWriter(1280, 720).frame(0, 0, 1280, 720, 100, indices = GifWriter.gradient(1280, 720, shift = 0))
        repeat(199) {
            val changed = GifWriter.gradient(320, 180, shift = it)
            writer.frame((it * 37) % 960, (it * 23) % 540, 320, 180, 100, indices = changed)
        }
        return writer.bytes()
    }

    /** [gif] through the GIF door's transcode, at the door's own settings, costing under [budget] of native heap. */
    private fun transcodedWithin(
        budget: Long,
        case: String,
        gif: ByteArray,
        floor: Long = 0,
    ): ByteArray {
        val (webp, cost) = peakNativeDuring { WebpTranscode.shrink(gif, MAX_DIMENSION, MAX_FPS, QUALITY) }
        Log.i(TAG, "transcoded: $case, ${gif.size} B -> ${webp?.size} B, ${mib(cost)} MiB native")
        assertNotNull("$case was transcoded", webp)
        assertTrue("$case: ${webp!!.size} B is an animated WebP", AnimatedImage.isAnimated(webp))
        assertTrue("$case cost ${mib(cost)} MiB", cost < budget)
        assertTrue("$case cost ${mib(cost)} MiB, under the ${mib(floor)} MiB it must hold", cost >= floor)
        return webp
    }

    /**
     * [work]'s result and the most the native heap stood above where it began while [work] ran, sampled every
     * millisecond or two. Garbage from earlier work is collected first, so a `Movie` already dropped is not counted.
     */
    private fun <T> peakNativeDuring(work: () -> T): Pair<T, Long> {
        repeat(3) {
            Runtime.getRuntime().gc()
            System.runFinalization()
        }
        val base = Debug.getNativeHeapAllocatedSize()
        val peak = AtomicLong(base)
        val running = AtomicBoolean(true)
        val sampler =
            thread(name = "native-peak") {
                while (running.get()) {
                    peak.accumulateAndGet(Debug.getNativeHeapAllocatedSize(), ::maxOf)
                    SystemClock.sleep(1)
                }
            }
        val result =
            try {
                work()
            } finally {
                peak.accumulateAndGet(Debug.getNativeHeapAllocatedSize(), ::maxOf)
                running.set(false)
                sampler.join()
            }
        return result to (peak.get() - base)
    }

    /** The app's own store, its database key settled first (I1). */
    private fun appStore(): AttachmentStore {
        val koin = GlobalContext.get()
        koin.get<DatabaseKey>().getOrCreate()
        return koin.get()
    }

    /** Large flat regions moving across a flat ground: a cartoon's shapes, frame [t]. */
    private fun cartoon(
        w: Int,
        h: Int,
        t: Int,
    ): ByteArray {
        val out = ByteArray(w * h) { CARTOON_GROUND.toByte() }
        for (shape in 0 until CARTOON_SHAPES) {
            val x0 = (shape * 211 + t * 13) % (w - 200)
            val y0 = (shape * 137 + t * 7) % (h - 150)
            for (y in y0 until y0 + 150) for (x in x0 until x0 + 200) out[y * w + x] = (shape * 40 + 10).toByte()
        }
        return out
    }

    /** The first frame of [bytes], decoded in software by the platform's `ImageDecoder`, as Coil decodes it. */
    private fun firstFrame(bytes: ByteArray): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    /** The colour [GifWriter]'s palette gives [index], as the platform decodes a one-pixel GIF of it. */
    private fun colourOf(index: Int): Int {
        val gif = GifWriter(1, 1).frame(0, 0, 1, 1, 100, indices = byteArrayOf(index.toByte())).bytes()
        return firstFrame(gif)[0, 0]
    }

    private fun describe(color: Int): String = "#%06x".format(color and 0xFFFFFF).let { "$it (a ${Color.alpha(color)})" }

    private fun mib(bytes: Long): Long = bytes / (1024 * 1024)

    private companion object {
        const val TAG = "GifBoundsTest"

        // AttachmentStore's GIF door: 480 px, 15 fps, q70, and the most it reads of a source.
        const val MAX_DIMENSION = 480
        const val MAX_FPS = 15
        const val QUALITY = 70
        const val MAX_BYTES = 8 * 1024 * 1024

        /**
         * What a GIF on every bound may cost: 64 MiB of raster, three 2048² bitmaps (48 MiB), the 480 px sample and its
         * encodes, and room for the app beside the test.
         */
        const val ON_BOUND_BUDGET = 160L * 1024 * 1024

        /** What a refused GIF may cost: the bytes held and the walk, and room for the app beside the test. */
        const val REFUSED_BUDGET = 24L * 1024 * 1024

        /** A refusal reads a header; an emulator on a shared runner is slow (I4), so this is generous. */
        const val REFUSED_WITHIN_MS = 5_000L

        const val FIRST_INDEX = 30
        const val OTHER_INDEX = 160
        const val CARTOON_GROUND = 200
        const val CARTOON_SHAPES = 5
    }
}
