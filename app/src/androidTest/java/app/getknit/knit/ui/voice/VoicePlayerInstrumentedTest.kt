package app.getknit.knit.ui.voice

import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.getknit.knit.data.AudioFixtures
import app.getknit.knit.data.blob.BlobDao
import app.getknit.knit.ui.BackgroundStarts
import app.getknit.knit.ui.media.MediaProcess
import app.getknit.knit.ui.media.WatchedPlayer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Voice notes on the platform's own player and media process, which the JVM test mocks: a note made by the phone's AAC
 * encoder plays to its end, and neither a media process that hangs ([MediaProcess]) nor a note it never loads blocks
 * the main thread or the notes after it.
 *
 *     ./gradlew :app:pixel7api33DebugAndroidTest \
 *         -Pandroid.testInstrumentationRunnerArguments.class=app.getknit.knit.ui.voice.VoicePlayerInstrumentedTest
 */
class VoicePlayerInstrumentedTest {
    /** The app's own DAO with the notes held beside it, so nothing the app sweeps can take one mid-test. */
    private class Notes(
        dao: BlobDao,
        private val notes: Map<String, ByteArray>,
    ) : BlobDao by dao {
        override suspend fun bytes(hash: String): ByteArray? = notes[hash]
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val made = LinkedBlockingQueue<WatchedPlayer>()
    private val players = mutableListOf<WatchedPlayer>()

    @Volatile
    private var holdReads = false
    private lateinit var voice: VoicePlayer
    private var scenario: ActivityScenario<ComponentActivity>? = null

    @Before
    fun setUp() {
        val short = AudioFixtures.adts(AudioFixtures.tone(RATE, toneMs = SHORT_MS, totalMs = SHORT_MS), RATE)
        // An ADTS stream after itself is a longer one. A minute of it outlasts any test here.
        val long = ByteArray(short.size * LONG_REPEATS) { short[it % short.size] }
        val notes = mapOf(SHORT to short, LONG to long, OTHER to long)
        voice =
            VoicePlayer(
                context,
                Notes(GlobalContext.get().get<BlobDao>(), notes),
                newPlayer = { WatchedPlayer(holdReads).also(made::add) },
            )
        // Since Android 15 only an app in front is given the audio focus a note asks for.
        BackgroundStarts.allow()
        scenario = ActivityScenario.launch(ComponentActivity::class.java)
    }

    @After
    fun tearDown() {
        // First, or a main thread stuck on a held read would hold up the activity's close.
        made.drainTo(players)
        players.forEach { it.letReadsGo() }
        voice.stop()
        scenario?.close()
    }

    @Test
    fun aNotePlaysToItsEndAndLetsItsPlayerGo() {
        voice.play(SHORT, key = null)
        val player = nextPlayer()
        val playing = awaitNowPlaying("the note to play") { it?.hash == SHORT && it.positionMs > 0 }
        // The encoder pads the tone out to whole frames and adds its own lead-in, and the player only estimates the
        // length of a stream that does not say it (1984 ms on API 33).
        val length = SHORT_MS - LENGTH_SLACK_MS..SHORT_MS + LENGTH_SLACK_MS
        assertTrue("${playing!!.durationMs} ms", playing.durationMs in length)

        awaitNowPlaying("the note to end") { it == null }
        player.awaitReleased()
    }

    /**
     * Stopped from a pause, not mid-play: a playing note's position is still read on the main thread, which is a hang
     * of its own and not the one under test.
     */
    @Test
    fun stoppingANoteLeavesTheMainThreadFreeWhileTheMediaProcessHangs() {
        MediaProcess.assumeFreezable()
        voice.play(LONG, key = null)
        val player = nextPlayer()
        player.awaitPlaying()
        voice.pause()
        awaitNowPlaying("the pause") { it?.playing == false }

        MediaProcess.freeze().use {
            voice.stop()
            player.assertOnlyTheReleaseIsStuck()
            awaitNowPlaying("the stop") { now -> now == null }
        }

        player.awaitReleased()
        voice.play(OTHER, key = null)
        nextPlayer().awaitPlaying()
    }

    @Test
    fun aNoteTheMediaProcessNeverLoadsIsGivenUpWithTheMainThreadFree() {
        holdReads = true
        voice.play(LONG, key = null)
        val stuck = nextPlayer()
        stuck.awaitReading()
        WatchedPlayer.assertMainThreadAnswers()

        holdReads = false
        voice.play(OTHER, key = null)

        nextPlayer().awaitPlaying()
        awaitNowPlaying("the second note") { it?.hash == OTHER }
        stuck.letReadsGo()
        stuck.awaitReleased()
    }

    private fun nextPlayer(): WatchedPlayer {
        val player = made.poll(WatchedPlayer.AWAIT_S, TimeUnit.SECONDS)
        assertNotNull("no player was made for the note", player)
        return player!!.also(players::add)
    }

    private fun awaitNowPlaying(
        what: String,
        settled: (VoicePlayer.Playback?) -> Boolean,
    ): VoicePlayer.Playback? =
        runBlocking {
            runCatching {
                withTimeout(TimeUnit.SECONDS.toMillis(WatchedPlayer.AWAIT_S)) { voice.nowPlaying.first(settled) }
            }.getOrElse { throw AssertionError("waited for $what, at ${voice.nowPlaying.value}", it) }
        }

    private companion object {
        const val SHORT = "short"
        const val LONG = "long"
        const val OTHER = "other"
        const val RATE = 16_000
        const val SHORT_MS = 2_000
        const val LONG_REPEATS = 30
        const val LENGTH_SLACK_MS = 500
    }
}
