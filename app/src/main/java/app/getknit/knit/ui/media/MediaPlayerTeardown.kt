package app.getknit.knit.ui.media

import android.media.MediaPlayer
import android.view.Surface
import androidx.annotation.AnyThread
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The one way a [MediaPlayer] is released: on a thread of its own, never the caller's.
 *
 * `MediaPlayer.release()` is a blocking call into the platform's media process, which shuts the decoder down before it
 * answers and sets itself no deadline. Closing a video made that call on the main thread, and on a moto g57 the answer
 * had not come when Android declared the app not responding (Play Console, 2.14.0). A hung media process now costs a
 * parked thread.
 *
 * The threads are the process's, not a composition's or a ViewModel's: those scopes are cancelled at the very moment
 * the player has to go. And there is one per release in flight rather than one for all, since a single worker stuck in
 * a hung release would keep every later player, and the decoder it holds, from ever being freed.
 */
internal object MediaPlayerTeardown {
    /** What the releasing threads are called in a thread dump. */
    const val THREAD_NAME = "knit-player-release"

    private val threads: ExecutorService =
        Executors.newCachedThreadPool { task -> Thread(task, THREAD_NAME).apply { isDaemon = true } }

    /**
     * Silences [player]'s listeners at once, then releases it and the [surface] it drew on, in that order. The caller
     * must not touch [player] again.
     */
    @AnyThread
    fun release(
        player: MediaPlayer,
        surface: Surface? = null,
    ) {
        // Plain field writes, no call to the media process: nothing the old player still has to say reaches its owner.
        player.setOnPreparedListener(null)
        player.setOnCompletionListener(null)
        player.setOnErrorListener(null)
        threads.execute {
            val _ = runCatching { player.release() }
            surface?.release()
        }
    }
}
