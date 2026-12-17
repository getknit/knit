package app.getknit.knit.ui.chat

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.R
import app.getknit.knit.ui.theme.KnitTheme
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The fullscreen video's use of its player: released off the main thread (doing it there was an ANR, 2.14.0), and set up
 * once however the picture's bytes and its surface arrive.
 */
@RunWith(AndroidJUnit4::class)
class FullscreenVideoPlayerTest {
    /** The v2 rule queues effects, as the app's main thread does; the older one runs each as it launches, so none cross. */
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun closingTheVideoReleasesItsPlayerOffTheMainThread() {
        val releasedOn = CompletableFuture<Thread>()
        val player = mockk<MediaPlayer>(relaxed = true)
        every { player.release() } answers { releasedOn.complete(Thread.currentThread()) }
        var open by mutableStateOf(true)
        compose.setContent {
            KnitTheme {
                if (open) {
                    FullscreenVideoPlayer(
                        load = { ByteArray(1) },
                        width = 480,
                        height = 270,
                        onDismiss = {},
                        onSave = {},
                        newPlayer = { player },
                    )
                }
            }
        }
        compose.onNodeWithTag("chat_video_player").assertExists()

        open = false
        compose.waitForIdle()

        compose.onNodeWithTag("chat_video_player").assertDoesNotExist()
        assertNotSame(Looper.getMainLooper().thread, releasedOn.get(AWAIT_S, TimeUnit.SECONDS))
    }

    /**
     * The bytes land between the surface's recomposition and the effect it launched, so that effect already sees both, and
     * the bytes' own recomposition launches another. The second set-up threw and said the playing video couldn't be played.
     */
    @Test
    fun aVideoLoadedJustAsItsSurfaceArrivesIsSetUpOnce() {
        val player = playerThatTakesOneSource()
        val surfaceIn = CompletableDeferred<Unit>()
        showVideo(player) {
            surfaceIn.await()
            // Resumed by the frame that recomposes for the surface, so queued ahead of the effect that frame launches.
            withFrameNanos {}
            ByteArray(1)
        }

        compose.runOnUiThread { surfaceIn.complete(Unit) }
        compose.mainClock.autoAdvance = false
        compose.mainClock.scheduler.runCurrent()
        compose.runOnUiThread { giveSurface() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        verify(exactly = 1) { player.setDataSource(any<MediaDataSource>()) }
        verify(exactly = 1) { player.prepareAsync() }
        compose.onNodeWithText(UNPLAYABLE).assertDoesNotExist()
    }

    /** A surface replaced before the video is ready: the player keeps its source and moves to the new surface. */
    @Test
    fun aSurfaceReplacedWhileTheVideoLoadsGoesToTheSamePlayer() {
        val player = playerThatTakesOneSource()
        val surfaces = mutableListOf<Surface?>()
        every { player.setSurface(captureNullable(surfaces)) } answers {}
        showVideo(player) { ByteArray(1) }

        val first = compose.runOnUiThread { giveSurface() }
        compose.waitForIdle()
        compose.runOnUiThread { textureView().surfaceTextureListener!!.onSurfaceTextureDestroyed(first) }
        compose.waitForIdle()
        compose.runOnUiThread { giveSurface() }
        compose.waitForIdle()

        verify(exactly = 1) { player.setDataSource(any<MediaDataSource>()) }
        assertEquals(2, surfaces.distinct().size)
        compose.onNodeWithText(UNPLAYABLE).assertDoesNotExist()
    }

    /** As the platform's does: a second source is refused in every state but idle. */
    private fun playerThatTakesOneSource(): MediaPlayer =
        mockk<MediaPlayer>(relaxed = true).also {
            every { it.setDataSource(any<MediaDataSource>()) } returns Unit andThenThrows IllegalStateException()
        }

    private fun showVideo(
        player: MediaPlayer,
        load: suspend () -> ByteArray?,
    ) {
        compose.setContent {
            KnitTheme {
                FullscreenVideoPlayer(
                    load = load,
                    width = 480,
                    height = 270,
                    onDismiss = {},
                    onSave = {},
                    newPlayer = { player },
                )
            }
        }
        compose.waitForIdle()
    }

    /** Robolectric draws no texture, so its surface is announced by hand. */
    private fun giveSurface(): SurfaceTexture =
        SurfaceTexture(0).also { textureView().surfaceTextureListener!!.onSurfaceTextureAvailable(it, 480, 270) }

    private fun textureView(): TextureView = checkNotNull(find(ShadowDialog.getLatestDialog().window!!.decorView))

    private fun find(view: View): TextureView? =
        when (view) {
            is TextureView -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }

    private companion object {
        val UNPLAYABLE: String
            get() = ApplicationProvider.getApplicationContext<Context>().getString(R.string.chat_video_unplayable)

        /** A real thread does the release: a bound for CI's one-vCPU runner, never reached by a passing run. */
        const val AWAIT_S = 10L
    }
}
