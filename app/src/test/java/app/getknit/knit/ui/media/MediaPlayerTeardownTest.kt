package app.getknit.knit.ui.media

import android.media.MediaPlayer
import android.view.Surface
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A player is released away from its caller, whatever the media process does with the call (the 2.14.0 moto g57 ANR). */
class MediaPlayerTeardownTest {
    @Test
    fun aPlayerIsReleasedOnAThreadOfItsOwn() {
        val releasedOn = CompletableFuture<Thread>()
        val player = mockk<MediaPlayer>(relaxed = true)
        every { player.release() } answers { releasedOn.complete(Thread.currentThread()) }

        MediaPlayerTeardown.release(player)

        val thread = releasedOn.get(AWAIT_S, TimeUnit.SECONDS)
        assertNotSame(Thread.currentThread(), thread)
        assertEquals(MediaPlayerTeardown.THREAD_NAME, thread.name)
        assertTrue("a hung release must not keep the process alive", thread.isDaemon)
    }

    /** On the caller's own thread, so nothing the old player still has to say can arrive once the call has returned. */
    @Test
    fun theListenersAreSilencedBeforeTheCallReturns() {
        val silencedOn = ConcurrentLinkedQueue<Thread>()
        val player = mockk<MediaPlayer>(relaxed = true)
        every { player.setOnPreparedListener(null) } answers { silencedOn += Thread.currentThread() }
        every { player.setOnCompletionListener(null) } answers { silencedOn += Thread.currentThread() }
        every { player.setOnErrorListener(null) } answers { silencedOn += Thread.currentThread() }

        MediaPlayerTeardown.release(player)

        assertEquals(List(3) { Thread.currentThread() }, silencedOn.toList())
    }

    @Test
    fun theSurfaceGoesAfterThePlayerEvenWhenTheReleaseThrows() {
        val surfaceGone = CountDownLatch(1)
        val player = mockk<MediaPlayer>(relaxed = true)
        val surface = mockk<Surface>(relaxed = true)
        every { player.release() } throws IllegalStateException("media process died")
        every { surface.release() } answers { surfaceGone.countDown() }

        MediaPlayerTeardown.release(player, surface)

        assertTrue(surfaceGone.await(AWAIT_S, TimeUnit.SECONDS))
        verifyOrder {
            player.release()
            surface.release()
        }
    }

    // The rule's bound, not the latch's: a release run inline would hang here, and must fail rather than return late.
    @Test(timeout = 30_000)
    fun aHungReleaseDoesNotHoldUpTheNext() {
        val hung = CountDownLatch(1)
        val unhang = CountDownLatch(1)
        val nextGone = CountDownLatch(1)
        val stuck = mockk<MediaPlayer>(relaxed = true)
        val next = mockk<MediaPlayer>(relaxed = true)
        every { stuck.release() } answers {
            hung.countDown()
            unhang.await()
        }
        every { next.release() } answers { nextGone.countDown() }

        try {
            MediaPlayerTeardown.release(stuck)
            assertTrue(hung.await(AWAIT_S, TimeUnit.SECONDS))
            MediaPlayerTeardown.release(next)
            assertTrue("the second release waited for the hung first", nextGone.await(AWAIT_S, TimeUnit.SECONDS))
        } finally {
            unhang.countDown()
        }
    }

    private companion object {
        /** Real threads: a bound for CI's one-vCPU runner, never reached by a passing run. */
        const val AWAIT_S = 10L
    }
}
