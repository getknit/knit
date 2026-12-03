package app.getknit.knit.data.sticker

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reading one sticker from a caller's provider (ADR 2026-12.xhy9): whole up to the bound, refused one byte past it, and a
 * provider that stalls cannot hold the import up. Real time throughout (`runBlocking`): the read runs on its own IO
 * thread, and a test scheduler would reach the timeout before that thread had read anything.
 */
@RunWith(AndroidJUnit4::class)
class ContentStickerReaderTest {
    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver

    /** Holds a stalled stream's read until the test is over, so no IO thread outlives it. */
    private val release = CountDownLatch(1)

    @After
    fun tearDown() = release.countDown()

    private fun serve(
        uri: String,
        stream: InputStream,
    ) = shadowOf(resolver).registerInputStream(Uri.parse(uri), stream)

    @Test
    fun aStickerUpToTheBoundIsReadWhole() {
        val bytes = ByteArray(40_000) { it.toByte() }
        serve("content://com.example.packs/a", ByteArrayInputStream(bytes))

        val read = runBlocking { ContentStickerReader(resolver).read("content://com.example.packs/a", max = bytes.size) }

        assertArrayEquals(bytes, (read as StickerSourceRead.Bytes).bytes)
    }

    @Test
    fun oneBytePastTheBoundIsTooLarge() {
        serve("content://com.example.packs/a", ByteArrayInputStream(ByteArray(40_001)))

        val read = runBlocking { ContentStickerReader(resolver).read("content://com.example.packs/a", max = 40_000) }

        assertEquals(StickerSourceRead.TooLarge, read)
    }

    @Test
    fun aProviderThatThrowsIsUnreadable() {
        serve(
            "content://com.example.packs/a",
            object : InputStream() {
                override fun read(): Int = throw SecurityException("no grant")
            },
        )

        assertEquals(
            StickerSourceRead.Unreadable,
            runBlocking { ContentStickerReader(resolver).read("content://com.example.packs/a", 1_000) },
        )
    }

    @Test
    fun aStreamThatStallsIsUnreadableOnceTheTimeoutPassesWhileItIsStillBlocked() {
        val entered = CountDownLatch(1)
        serve(
            "content://com.example.packs/slow",
            object : InputStream() {
                override fun read(): Int = read(ByteArray(1), 0, 1)

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    entered.countDown()
                    // Blocks until the test ends: the provider never answers while the reader waits.
                    release.await()
                    return -1
                }
            },
        )

        // Two seconds: ten times what a stalled dispatch takes, so the read has reached the stream before the reader gives
        // up on it. The stream returns only at teardown, so an answer at all is the reader not waiting for it.
        val read = runBlocking { ContentStickerReader(resolver, timeoutMs = 2_000).read("content://com.example.packs/slow", 1_000) }

        assertEquals(StickerSourceRead.Unreadable, read)
        assertTrue("the read reached the stream", entered.await(10, TimeUnit.SECONDS))
    }
}
