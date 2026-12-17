package app.getknit.knit.ui.media

import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The platform's own [MediaPlayer], with the moments a test waits for. With [holdReads] the clip it is given answers
 * no read until [letReadsGo], so it is never prepared.
 */
internal class WatchedPlayer(
    holdReads: Boolean = false,
) : MediaPlayer() {
    private val reads = CountDownLatch(if (holdReads) 1 else 0)
    private val reading = CompletableFuture<Unit>()
    private val started = CompletableFuture<Unit>()
    private val ended = CompletableFuture<Unit>()
    private val releasing = CompletableFuture<Unit>()
    private val released = CompletableFuture<Unit>()

    /** Waits until the media process has asked for a part of the clip. */
    fun awaitReading() {
        reading.get(AWAIT_S, TimeUnit.SECONDS)
    }

    fun letReadsGo() = reads.countDown()

    /** Waits until the clip has been started and its clock has moved: the platform is really playing it. */
    fun awaitPlaying() {
        // Not asked before the start: a position read from a player with no source is an error that ends it.
        started.get(AWAIT_S, TimeUnit.SECONDS)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_S)
        while (currentPosition <= 0) {
            assertTrue("started, but still at 0 after $AWAIT_S s", System.nanoTime() < deadline)
            Thread.sleep(POLL_MS)
        }
    }

    /** Waits until the owner has been told that the clip played to its end. */
    fun awaitEnded() {
        ended.get(AWAIT_S, TimeUnit.SECONDS)
    }

    /** Waits until the owner has let go of this player, whether or not the media process has answered. */
    fun awaitReleasing() {
        releasing.get(AWAIT_S, TimeUnit.SECONDS)
    }

    /** Waits until the media process has answered the release. */
    fun awaitReleased() {
        released.get(AWAIT_S, TimeUnit.SECONDS)
    }

    /**
     * Checks that the main thread answers while this player's release does not. Without the second half a main thread
     * that answers proves nothing.
     */
    fun assertOnlyTheReleaseIsStuck() {
        awaitReleasing()
        assertMainThreadAnswers()
        assertThrows("the media process answered, so nothing was stuck", TimeoutException::class.java) {
            released.get(STUCK_S, TimeUnit.SECONDS)
        }
        assertMainThreadAnswers()
    }

    override fun setDataSource(dataSource: MediaDataSource) = super.setDataSource(Source(dataSource))

    override fun setOnCompletionListener(listener: OnCompletionListener?) =
        super.setOnCompletionListener(
            listener?.let { owner ->
                OnCompletionListener {
                    owner.onCompletion(it)
                    ended.complete(Unit)
                }
            },
        )

    override fun start() {
        super.start()
        started.complete(Unit)
    }

    override fun release() {
        releasing.complete(Unit)
        super.release()
        released.complete(Unit)
    }

    private inner class Source(
        private val clip: MediaDataSource,
    ) : MediaDataSource() {
        override fun getSize(): Long = clip.size

        override fun readAt(
            position: Long,
            buffer: ByteArray,
            offset: Int,
            size: Int,
        ): Int {
            reading.complete(Unit)
            reads.await()
            return clip.readAt(position, buffer, offset, size)
        }

        override fun close() = clip.close()
    }

    companion object {
        /** Sized for a software-rendered emulator; a passing run never waits this long. */
        const val AWAIT_S = 30L

        /** Android calls an app not responding after 5 s without an answer. */
        private const val ANR_S = 5L

        /** How long a release must stay unanswered to count as stuck. On a healthy phone it answers in milliseconds. */
        private const val STUCK_S = 2L
        private const val POLL_MS = 50L

        fun assertMainThreadAnswers() {
            val answered = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post { answered.countDown() }
            assertTrue("the main thread is blocked", answered.await(ANR_S, TimeUnit.SECONDS))
        }
    }
}
