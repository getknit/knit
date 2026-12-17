package app.getknit.knit.ui.chat

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.getknit.knit.data.video.ClipFixtures
import app.getknit.knit.ui.BackgroundStarts
import app.getknit.knit.ui.media.MediaProcess
import app.getknit.knit.ui.media.WatchedPlayer
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The fullscreen video on the platform's own player and media process, which the JVM test mocks. Closing a video while
 * that process hangs was an ANR (2.14.0, moto g57); [MediaProcess] makes it hang here.
 *
 * Driven without a Compose test rule, so the composition runs on the phone's own clock as it does in the app.
 *
 *     ./gradlew :app:pixel7api33DebugAndroidTest \
 *         -Pandroid.testInstrumentationRunnerArguments.class=app.getknit.knit.ui.chat.FullscreenVideoPlayerInstrumentedTest
 */
class FullscreenVideoPlayerInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val main = Handler(Looper.getMainLooper())
    private val opened = LinkedBlockingQueue<WatchedPlayer>()
    private val players = mutableListOf<WatchedPlayer>()
    private var open by mutableStateOf(false)
    private lateinit var dir: File
    private lateinit var clip: ByteArray
    private var scenario: ActivityScenario<ComponentActivity>? = null

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "fullscreen-video-test").apply { mkdirs() }
        val still = createBitmap(WIDTH, HEIGHT).apply { eraseColor(Color.GREEN) }
        clip = ClipFixtures.stillsClip(context, listOf(still), CLIP_MS, File(dir, "clip.mp4")).readBytes()
        BackgroundStarts.allow()
        scenario =
            ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
                activity.setContent {
                    KnitTheme {
                        if (open) {
                            FullscreenVideoPlayer(
                                load = { clip },
                                width = WIDTH,
                                height = HEIGHT,
                                onDismiss = {},
                                onSave = {},
                                newPlayer = { WatchedPlayer().also(opened::add) },
                            )
                        }
                    }
                }
            }
    }

    @After
    fun tearDown() {
        scenario?.close()
        dir.deleteRecursively()
    }

    /**
     * Closed at its end, not mid-play: a playing video's position is still read on the main thread, which is a hang of
     * its own and not the one under test.
     */
    @Test
    fun closingAVideoLeavesTheMainThreadFreeWhileTheMediaProcessHangs() {
        MediaProcess.assumeFreezable()
        val player = openVideo()
        // The end is told on the main thread, and the position loop checks for it there just before every read, so no
        // read can follow this.
        player.awaitEnded()

        MediaProcess.freeze().use {
            closeVideo()
            player.assertOnlyTheReleaseIsStuck()
        }

        player.awaitReleased()
        openVideo().awaitPlaying()
    }

    /** The old player's decoder may still be shutting down when the next video opens. */
    @Test
    fun aVideoReopenedAtOncePlaysEveryTime() {
        repeat(REOPENS) {
            val player = openVideo()
            player.awaitPlaying()
            closeVideo()
            // Gone from the screen, or the next open would be merged into this close and change nothing.
            player.awaitReleasing()
        }
        players.forEach { it.awaitReleased() }
    }

    private fun openVideo(): WatchedPlayer {
        main.post { open = true }
        val player = opened.poll(WatchedPlayer.AWAIT_S, TimeUnit.SECONDS)
        assertNotNull("the video did not open", player)
        return player!!.also(players::add)
    }

    private fun closeVideo() {
        main.post { open = false }
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 240

        const val CLIP_MS = 3_000L
        const val REOPENS = 5
    }
}
