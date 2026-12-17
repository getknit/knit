package app.getknit.knit.ui.chat

import android.media.MediaPlayer
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ui.theme.KnitTheme
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Closing the fullscreen video leaves the main thread free: releasing its player there was an ANR (2.14.0). */
@RunWith(AndroidJUnit4::class)
class FullscreenVideoPlayerTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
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

    private companion object {
        /** A real thread does the release: a bound for CI's one-vCPU runner, never reached by a passing run. */
        const val AWAIT_S = 10L
    }
}
