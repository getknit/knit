package app.getknit.knit.data.sticker

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun aReaderThatGivesUpClosesTheStreamItWasBlockedOnSoTheReadEnds() {
        // On Android, closing a stream wakes a thread blocked reading it; this stream stands in for that, unblocking its
        // read only when closed. The reader gives up at the timeout and must then let the provider's stream go.
        val entered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val returned = CountDownLatch(1)
        serve(
            "content://com.example.packs/stuck",
            object : InputStream() {
                override fun read(): Int = read(ByteArray(1), 0, 1)

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    entered.countDown()
                    closed.await()
                    returned.countDown()
                    throw java.io.IOException("closed while blocked")
                }

                override fun close() = closed.countDown()
            },
        )

        val read = runBlocking { ContentStickerReader(resolver, timeoutMs = 2_000).read("content://com.example.packs/stuck", 1_000) }

        assertEquals(StickerSourceRead.Unreadable, read)
        assertTrue("the read reached the stream", entered.await(10, TimeUnit.SECONDS))
        assertTrue("the reader closed the stream it gave up on", closed.await(10, TimeUnit.SECONDS))
        assertTrue("the blocked read ended", returned.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun stalledReadsHoldAtMostTwoThreadsOfTheirOwn() {
        // Three reads at once into providers that never answer: two threads at most, so a provider that stalls can never
        // take the IO threads the database and the mesh wait on. The third read waits its turn and times out.
        val inside = AtomicInteger()
        val most = AtomicInteger()
        for (n in 0 until 3) {
            serve(
                "content://com.example.packs/stall$n",
                object : InputStream() {
                    override fun read(): Int = read(ByteArray(1), 0, 1)

                    override fun read(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ): Int {
                        most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                        try {
                            release.await()
                        } finally {
                            inside.decrementAndGet()
                        }
                        return -1
                    }
                },
            )
        }

        // Two seconds each, all three awaited together: ample for every read the pool lets in to reach its stream.
        val reads =
            runBlocking {
                (0 until 3)
                    .map { n ->
                        async { ContentStickerReader(resolver, timeoutMs = 2_000).read("content://com.example.packs/stall$n", 1_000) }
                    }.awaitAll()
            }

        assertEquals(List(3) { StickerSourceRead.Unreadable }, reads)
        assertEquals("reads inside a provider at once", 2, most.get())
    }

    @Test
    fun theProvidersStreamIsClosedExactlyOnceWhetherItAnswersOrStalls() {
        // Two closes of one descriptor from two threads can shut a descriptor number the process has reused, so the read
        // and the wait that gives up on it close the stream once between them, never once each.
        val answered = CountingStream(ByteArrayInputStream(ByteArray(100)))
        serve("content://com.example.packs/answers", answered)
        val stalled =
            CountingStream(
                object : InputStream() {
                    override fun read(): Int {
                        release.await()
                        return -1
                    }
                },
                wakeOnClose = true,
            )
        serve("content://com.example.packs/stalls", stalled)

        val first = runBlocking { ContentStickerReader(resolver).read("content://com.example.packs/answers", 1_000) }
        val second = runBlocking { ContentStickerReader(resolver, timeoutMs = 2_000).read("content://com.example.packs/stalls", 1_000) }

        assertEquals(100, (first as StickerSourceRead.Bytes).bytes.size)
        assertEquals(StickerSourceRead.Unreadable, second)
        assertTrue("the stalled read ended", stalled.ended.await(10, TimeUnit.SECONDS))
        assertEquals("closes of the stream that answered", 1, answered.closes.get())
        assertEquals("closes of the stream that stalled", 1, stalled.closes.get())
    }

    /**
     * [inner], counting its closes. With [wakeOnClose], a read blocked on it ends when it is closed, as a read blocked on a
     * descriptor does on Android, and [ended] counts down.
     */
    private class CountingStream(
        private val inner: InputStream,
        private val wakeOnClose: Boolean = false,
    ) : InputStream() {
        val closes = AtomicInteger()
        val ended = CountDownLatch(1)
        private val woken = CountDownLatch(1)

        override fun read(): Int = read(ByteArray(1), 0, 1)

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (!wakeOnClose) return inner.read(b, off, len)
            woken.await()
            ended.countDown()
            throw java.io.IOException("closed while blocked")
        }

        override fun close() {
            closes.incrementAndGet()
            woken.countDown()
        }
    }
}
