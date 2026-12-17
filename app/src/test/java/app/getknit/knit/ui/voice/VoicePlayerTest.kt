@file:OptIn(ExperimentalCoroutinesApi::class) // StandardTestDispatcher / setMain / runCurrent are experimental kotlinx APIs

package app.getknit.knit.ui.voice

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.blob.BlobDao
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * A voice note is prepared and released without the main thread waiting on the media process. The player's coroutines
 * run on virtual time: [TestCoroutineScheduler.runCurrent], never `advanceUntilIdle`, since a playing note's ticker
 * never goes idle.
 */
@RunWith(AndroidJUnit4::class)
class VoicePlayerTest {
    /** One platform player, holding the listeners the code under test gave it. */
    private class FakePlayer {
        var onPrepared: MediaPlayer.OnPreparedListener? = null
        var onError: MediaPlayer.OnErrorListener? = null
        var onCompletion: MediaPlayer.OnCompletionListener? = null
        val releasedOn = CompletableFuture<Thread>()
        val mock =
            mockk<MediaPlayer>(relaxed = true).also { player ->
                every { player.setOnPreparedListener(any()) } answers { onPrepared = firstArg() }
                every { player.setOnErrorListener(any()) } answers { onError = firstArg() }
                every { player.setOnCompletionListener(any()) } answers { onCompletion = firstArg() }
                every { player.release() } answers { releasedOn.complete(Thread.currentThread()) }
                every { player.isPlaying } returns true
            }
    }

    private val scheduler = TestCoroutineScheduler()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = shadowOf(context.getSystemService(AudioManager::class.java))
    private val made = mutableListOf<FakePlayer>()
    private lateinit var voice: VoicePlayer

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        val blobs = mockk<BlobDao>()
        coEvery { blobs.bytes(any()) } returns ByteArray(1)
        voice = VoicePlayer(context, blobs, newPlayer = { FakePlayer().also(made::add).mock })
    }

    @After
    fun tearDown() {
        // Ends the ticker, which would otherwise outlive the test on the virtual clock.
        voice.stop()
        scheduler.runCurrent()
        Dispatchers.resetMain()
    }

    private fun tap(hash: String) {
        voice.play(hash, key = null)
        scheduler.runCurrent()
    }

    private fun FakePlayer.prepared() {
        checkNotNull(onPrepared) { "nothing is waiting for this player to be prepared" }.onPrepared(mock)
        scheduler.runCurrent()
    }

    @Test
    fun aNotePlaysOnceItsPlayerIsPrepared() {
        tap("a")
        verify { made.single().mock.prepareAsync() }
        verify(exactly = 0) { made.single().mock.prepare() }
        verify(exactly = 0) { made.single().mock.start() }
        assertNull(voice.nowPlaying.value)

        made.single().prepared()

        verify { made.single().mock.start() }
        assertEquals("a", voice.nowPlaying.value?.hash)
    }

    @Test
    fun aNoteThatCannotBePreparedIsDroppedAndTheNextPlays() {
        tap("a")
        checkNotNull(made.single().onError).onError(made.single().mock, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        scheduler.runCurrent()

        assertDroppedThenTheNextPlays()
    }

    @Test
    fun aPrepareThatNeverAnswersIsGivenUpAndTheNextPlays() {
        tap("a")
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()

        assertDroppedThenTheNextPlays()
    }

    private fun assertDroppedThenTheNextPlays() {
        assertNull(voice.nowPlaying.value)
        assertNotNull("the audio focus was kept", audio.lastAbandonedAudioFocusRequest)
        verify(exactly = 0) { made.single().mock.start() }
        assertReleasedOffMain(made.single())

        tap("b")
        made.last().prepared()
        assertEquals("b", voice.nowPlaying.value?.hash)
    }

    @Test
    fun aSecondNoteTakesTheFirstOnesPlace() {
        tap("a")
        made.single().prepared()

        tap("b")
        assertReleasedOffMain(made.first())
        assertNull("the first note can still stop the second", made.first().onCompletion)
        made.last().prepared()

        assertEquals(2, made.size)
        assertEquals("b", voice.nowPlaying.value?.hash)
    }

    @Test
    fun aTapWhileANoteIsPreparingWaitsItsTurn() {
        tap("a")
        tap("b")
        assertEquals("the second note did not wait for the first", 1, made.size)

        made.single().prepared()
        assertReleasedOffMain(made.first())
        assertEquals(2, made.size)
        made.last().prepared()

        assertEquals("b", voice.nowPlaying.value?.hash)
    }

    @Test
    fun aStopWhileANoteIsPreparingStillStopsIt() {
        tap("a")
        voice.stop()
        scheduler.runCurrent()

        made.single().prepared()

        assertNull(voice.nowPlaying.value)
        assertReleasedOffMain(made.single())
    }

    @Test
    fun aNoteThatEndsIsUnloaded() {
        tap("a")
        made.single().prepared()

        checkNotNull(made.single().onCompletion).onCompletion(made.single().mock)
        scheduler.runCurrent()

        assertNull(voice.nowPlaying.value)
        assertReleasedOffMain(made.single())
    }

    private fun assertReleasedOffMain(player: FakePlayer) {
        assertNotSame(Looper.getMainLooper().thread, player.releasedOn.get(AWAIT_S, TimeUnit.SECONDS))
    }

    private companion object {
        /** A real thread does the release: a bound for CI's one-vCPU runner, never reached by a passing run. */
        const val AWAIT_S = 10L
    }
}
