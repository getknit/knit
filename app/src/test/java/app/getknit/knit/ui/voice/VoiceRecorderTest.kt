@file:OptIn(ExperimentalCoroutinesApi::class) // StandardTestDispatcher / runCurrent are experimental kotlinx APIs

package app.getknit.knit.ui.voice

import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.adts
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A voice note is recorded without its caller, the main thread, ever waiting on the media process (#414), and the
 * microphone is let go however the recording ends.
 *
 * The caller runs on virtual time, so a deadline passes only when the test says so ([pass]); the recording's own work
 * runs on real threads, so what it does is awaited ([until]).
 */
class VoiceRecorderTest {
    /** A recorder that waited on the caller's thread would hang here with nothing to end it: it must fail instead. */
    @get:Rule
    val hang: Timeout = Timeout.seconds(60)

    /**
     * One platform recorder and the pipe it was given. A call named in [unanswered] is left waiting until [answer], as a
     * hung media process leaves it.
     */
    private inner class Mic(
        private val name: String,
        unanswered: Set<String> = emptySet(),
        private val failing: Set<String> = emptySet(),
    ) {
        private val answers = unanswered.associateWith { CountDownLatch(1) }
        private val asked = ConcurrentHashMap.newKeySet<String>()

        val recorder =
            mockk<MediaRecorder>(relaxed = true).also { r ->
                every { r.prepare() } answers { call("prepare") }
                every { r.start() } answers { call("start") }
                every { r.maxAmplitude } answers { LOUD.also { call("level") } }
                every { r.stop() } answers { call("stop") }
                every { r.reset() } answers { call("reset") }
                every { r.release() } answers { call("release") }
            }

        private fun call(what: String) {
            // Coroutines' debug mode adds " @coroutine#n" while one runs.
            callers += Thread.currentThread().let { Caller(it.name.substringBefore(" @"), it.isDaemon) }
            asked += what
            answers[what]?.await()
            if (what != "level") log += "$name $what"
            check(what !in failing) { what }
        }

        fun isAsked(what: String) = what in asked

        fun answer(what: String) = answers.getValue(what).countDown()

        fun answerAll() = answers.values.forEach { it.countDown() }
    }

    /** The thread a recorder was called on, as it was at the call. */
    private data class Caller(
        val name: String,
        val isDaemon: Boolean,
    )

    /** What a recorder writes to and the app reads from: a read waits for the next block until the write side is closed. */
    private class Pipe {
        private val blocks = LinkedBlockingQueue<ByteArray>()
        private val written = AtomicInteger()
        private val reads = AtomicInteger()

        val input =
            object : InputStream() {
                override fun read(): Int = error("the recorder reads in blocks")

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    reads.incrementAndGet()
                    val next = blocks.take()
                    if (next === END) return -1
                    next.copyInto(buffer, offset)
                    return next.size
                }
            }

        val output = mockk<ParcelFileDescriptor>(relaxed = true).also { every { it.close() } answers { blocks += END } }

        fun write(bytes: ByteArray) {
            written.incrementAndGet()
            blocks += bytes
        }

        /** Every block written has been taken and kept: the reader has come back for one more. */
        fun isRunDry() = reads.get() > written.get()

        private companion object {
            val END = ByteArray(0)
        }
    }

    private val scheduler = TestCoroutineScheduler()
    private val caller = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
    private val log = ConcurrentLinkedQueue<String>()
    private val callers = ConcurrentLinkedQueue<Caller>()
    private val mics = mutableListOf<Mic>()
    private val voices = mutableListOf<VoiceRecorder>()
    private val pipes = ConcurrentLinkedQueue<Pipe>()

    /** The recorder's clock: not 0 at the start, so a moment never noted cannot pass for one. */
    private val now = AtomicLong(1_000_000)

    @After
    fun tearDown() {
        // A recording left open reads its level for as long as the process lives.
        voices.forEach { it.cancel() }
        mics.forEach { it.answerAll() }
        caller.cancel()
    }

    private fun mic(
        name: String,
        unanswered: Set<String> = emptySet(),
        failing: Set<String> = emptySet(),
    ) = Mic(name, unanswered, failing).also(mics::add)

    /** The recorder under test, which gets [using] in turn from the platform. */
    private fun voice(vararg using: Mic): VoiceRecorder = voice(MicTurn(), MicTurn.Who.CHAT, *using)

    private fun voice(
        turn: MicTurn,
        who: MicTurn.Who,
        vararg using: Mic,
    ): VoiceRecorder {
        val recorders = ConcurrentLinkedQueue(using.map { it.recorder })
        return VoiceRecorder(
            newRecorder = { recorders.remove() },
            sampleRate = { 16_000 },
            newPipe = { Pipe().also(pipes::add).let { VoicePipe(it.input, it.output) } },
            clock = now::get,
            turn = turn,
            who = who,
        ).also(voices::add)
    }

    /** The microphone hears [ms] of sound, the recorder writes it, and that much time goes by. */
    private fun say(ms: Int): ByteArray {
        val heard = adts(frames = ms * SAMPLE_RATE / (SAMPLES_PER_FRAME * 1_000))
        pipes.last().write(heard)
        now.addAndGet(ms.toLong())
        return heard
    }

    /** Runs the caller's coroutines until [settled]; a real thread does the awaited work, so this polls. */
    private fun until(
        what: String,
        settled: () -> Boolean,
    ) = poll(what) {
        scheduler.runCurrent()
        settled()
    }

    /** As [until], with the caller standing still: what it has been told meanwhile, it has not seen. */
    private fun poll(
        what: String,
        settled: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_S)
        while (true) {
            if (settled()) return
            assertTrue("waited $AWAIT_S s for $what; so far: $log", System.nanoTime() < deadline)
            Thread.sleep(POLL_MS)
        }
    }

    /** Lets [ms] pass for the caller, and for nobody else. */
    private fun pass(ms: Long) {
        scheduler.advanceTimeBy(ms + 1)
        scheduler.runCurrent()
    }

    private fun VoiceRecorder.starting(): Deferred<Boolean> = caller.async { start() }.also { scheduler.runCurrent() }

    private fun VoiceRecorder.stopping(): Deferred<ByteArray?> = caller.async { stop() }.also { scheduler.runCurrent() }

    private fun <T> Deferred<T>.answer(what: String): T {
        until(what) { isCompleted }
        return getCompleted()
    }

    /** GitHub #71: the chat's user is looking at it, so its recording takes the microphone from the PTT button's. */
    @Test
    fun aChatsRecordingEndsTheButtonsAndOpensOnlyOnceItIsClosed() {
        val turn = MicTurn(waitMs = NEVER_MS)
        val slow = mic("button", unanswered = setOf("reset"))
        val button = voice(turn, MicTurn.Who.BUTTON, slow)
        val chat = voice(turn, MicTurn.Who.CHAT, mic("chat"))
        assertTrue(button.starting().answer("the button's microphone"))
        assertFalse(button.lost())

        val start = chat.starting()
        until("the button's recording to be told") { slow.isAsked("reset") }
        assertTrue(button.lost())
        assertFalse("opened beside the button's", "chat prepare" in log)
        slow.answer("reset")

        assertTrue(start.answer("the chat's microphone"))
        assertEquals(
            listOf("button prepare", "button start", "button reset", "button release", "chat prepare", "chat start"),
            log.toList(),
        )
        assertNull("what the button heard is dropped", button.stopping().answer("the button's note"))
    }

    @Test
    fun aButtonsRecordingThatWillNotCloseDoesNotKeepTheMicrophoneFromTheChat() {
        val turn = MicTurn(waitMs = 1)
        val stuck = mic("button", unanswered = setOf("reset"))
        val button = voice(turn, MicTurn.Who.BUTTON, stuck)
        assertTrue(button.starting().answer("the button's microphone"))
        assertTrue(voice(turn, MicTurn.Who.CHAT, mic("chat")).starting().answer("the chat's microphone"))
    }

    /** The user slid to cancel, or left the chat, while the button's recording was still closing. */
    @Test
    fun aChatCancelledWhileItWaitsForTheButtonsNeverOpensAndLeavesTheTurnFree() {
        val turn = MicTurn(waitMs = NEVER_MS)
        val slow = mic("button", unanswered = setOf("reset"))
        assertTrue(voice(turn, MicTurn.Who.BUTTON, slow).starting().answer("the button's microphone"))
        val chat = voice(turn, MicTurn.Who.CHAT, mic("chat"))
        val start = chat.starting()
        until("the button's recording to be told") { slow.isAsked("reset") }

        chat.cancel()
        assertFalse(start.answer("the refusal"))
        slow.answer("reset")
        until("the chat's turn to end") { !turn.chatHolds() }
        assertFalse("opened after its cancel", "chat prepare" in log)
        assertTrue(voice(turn, MicTurn.Who.BUTTON, mic("next")).starting().answer("the button's next"))
    }

    @Test
    fun theButtonDoesNotRecordWhileAChatDoesAndMayOnceItIsDone() {
        val turn = MicTurn()
        val chat = voice(turn, MicTurn.Who.CHAT, mic("chat"))
        val button = voice(turn, MicTurn.Who.BUTTON, mic("button"))
        assertFalse(button.mustWait())
        assertTrue(chat.starting().answer("the chat's microphone"))
        assertTrue(button.mustWait())
        assertFalse(button.starting().answer("the refusal"))
        assertFalse("the chat's was touched", chat.lost())

        chat.cancel()
        until("the chat's microphone to be let go") { !button.mustWait() }
        assertTrue(button.starting().answer("the button's microphone"))
    }

    /** The turn goes with the recording, not with a caller that remembers to give it back. */
    @Test
    fun aMicrophoneThatWouldNotOpenLeavesNobodysTurnTaken() {
        val turn = MicTurn(waitMs = NEVER_MS)
        val broken = arrayOf(mic("a", failing = setOf("start")), mic("b", failing = setOf("start")))
        assertFalse(voice(turn, MicTurn.Who.BUTTON, *broken).starting().answer("the failure"))
        assertTrue(voice(turn, MicTurn.Who.CHAT, mic("chat")).starting().answer("the chat's microphone"))
    }

    @Test
    fun aNoteIsRecordedOnThreadsOfItsOwn() {
        val voice = voice(mic("a"))
        assertTrue(voice.starting().answer("the microphone to open"))
        until("the level meter") { voice.amplitude() > 0.9f }

        val note = say(ms = 1_000)
        assertArrayEquals(note, voice.stopping().answer("the note"))

        assertEquals(listOf("a prepare", "a start", "a stop", "a release"), log.toList())
        // A daemon, or a hung call would keep the process alive.
        assertEquals(setOf(Caller(VoiceRecorder.THREAD_NAME, isDaemon = true)), callers.toSet())
        assertEquals(0L, voice.elapsedMs())
    }

    @Test
    fun aSlideToCancelWhileTheMicrophoneIsOpeningLetsItGoOnceItOpens() {
        val mic = mic("a", unanswered = setOf("start"))
        val voice = voice(mic)
        val start = voice.starting()
        until("the start") { mic.isAsked("start") }

        voice.cancel()
        assertFalse(start.answer("the refusal, with the media process still silent"))
        assertTrue("nothing has answered yet", "a start" !in log)

        mic.answer("start")
        until("the microphone to be let go") { "a release" in log }
        assertEquals(listOf("a prepare", "a start", "a reset", "a release"), log.toList())
        assertFalse("it closes before anything else is asked of it", mic.isAsked("level"))
    }

    /** The microphone has opened and the caller has not heard yet: the slide came first, and the start must not say yes. */
    @Test
    fun aSlideToCancelJustAsTheMicrophoneOpensStillWins() {
        // Held until the caller is waiting, or an answer that beat it there would be a start that had already said yes.
        val mic = mic("a", unanswered = setOf("start"))
        val voice = voice(mic)
        val start = voice.starting()
        poll("the start") { mic.isAsked("start") }
        mic.answer("start")
        poll("the microphone to open") { mic.isAsked("level") }

        voice.cancel()

        assertFalse("said yes to a recording already cancelled", start.answer("the refusal"))
        until("the microphone to be let go") { "a release" in log }
    }

    @Test
    fun aMicrophoneThatDoesNotOpenInTimeIsGivenUpAndLetGoOnceItOpens() {
        val mic = mic("a", unanswered = setOf("prepare"))
        val start = voice(mic).starting()
        until("the prepare") { mic.isAsked("prepare") }
        assertFalse("given up too soon", start.isCompleted)

        pass(VoiceRecorder.OPEN_TIMEOUT_MS)
        assertFalse(start.answer("the refusal"))

        mic.answer("prepare")
        until("the microphone to be let go") { "a release" in log }
    }

    /** A ViewModel that is cleared cancels its scope before its `onCleared` runs. */
    @Test
    fun aCallerThatGoesAwayWhileTheMicrophoneIsOpeningLeavesItClosed() {
        val mic = mic("a", unanswered = setOf("start"))
        val voice = voice(mic)
        val start = voice.starting()
        until("the start") { mic.isAsked("start") }

        caller.cancel()
        until("the caller to end") { start.isCancelled }

        mic.answer("start")
        until("the microphone to be let go") { "a release" in log }
    }

    @Test
    fun aRecorderThatNeverShutsDownStillGivesWhatItCaptured() {
        val mic = mic("a", unanswered = setOf("stop"))
        val voice = voice(mic)
        assertTrue(voice.starting().answer("the microphone to open"))
        val note = say(ms = 1_000)
        until("the note to be read") { pipes.last().isRunDry() }

        val stop = voice.stopping()
        until("the stop") { mic.isAsked("stop") }
        assertFalse("its tail may still come", stop.isCompleted)
        pass(VoiceRecorder.CLOSE_TIMEOUT_MS)

        assertArrayEquals(note, stop.answer("the note"))
        mic.answer("stop")
        until("the microphone to be let go") { "a release" in log }
    }

    /**
     * A media process that is slow to stop records on. The person has let go and the composer says so, and what they say
     * next must not be in the note, however the wait for the recorder ends.
     */
    @Test
    fun nothingSaidAfterTheReleaseIsInTheNote() {
        for (answers in listOf(true, false)) {
            val mic = mic("a", unanswered = setOf("stop"))
            val voice = voice(mic)
            assertTrue(voice.starting().answer("the microphone to open"))
            val meant = say(ms = 2_000)
            val stop = voice.stopping()
            until("the stop") { mic.isAsked("stop") }

            val whole = meant + say(ms = 3_000)
            until("all of it to be read") { pipes.last().isRunDry() }
            if (answers) mic.answer("stop") else pass(VoiceRecorder.CLOSE_TIMEOUT_MS)

            val note = checkNotNull(stop.answer("the note"))
            assertArrayEquals("the note is the start of what was heard", whole.copyOf(note.size), note)
            val durationMs = checkNotNull(VoiceAudio.durationMs(note))
            assertTrue("$durationMs ms kept of 2000 meant", durationMs in 1_950..2_000 + VoiceRecorder.TAIL_MS.toInt())
            mic.answerAll()
        }
    }

    /** The microphone is live before a slow start says so, and those words are not the ones to take off the end. */
    @Test
    fun aStartThatIsSlowToAnswerCostsTheNoteNothing() {
        val mic = mic("a", unanswered = setOf("start"))
        val voice = voice(mic)
        val start = voice.starting()
        until("the start") { mic.isAsked("start") }
        val before = say(ms = 2_000)
        mic.answer("start")
        assertTrue(start.answer("the microphone to open"))
        assertEquals("the counter runs from the answer", 0L, voice.elapsedMs())

        val after = say(ms = 1_000)
        assertEquals(1_000L, voice.elapsedMs())
        assertArrayEquals(before + after, voice.stopping().answer("the note"))
    }

    /** `MediaRecorder.stop()` throws on an encoder that produced nothing, and on some phones after a good note too. */
    @Test
    fun aStopThatThrowsIsJudgedByTheBytes() {
        val good = voice(mic("a", failing = setOf("stop")))
        assertTrue(good.starting().answer("the microphone to open"))
        val note = say(ms = 1_000)
        assertArrayEquals(note, good.stopping().answer("the note"))

        val empty = voice(mic("b", failing = setOf("stop")))
        assertTrue(empty.starting().answer("the microphone to open"))
        assertNull(empty.stopping().answer("no note"))
        until("both microphones to be let go") { "a release" in log && "b release" in log }
    }

    /** Two at once would fight over one microphone: since Android 10 the second captures silence. */
    @Test
    fun theNextNoteWaitsForTheLastOneToLetTheMicrophoneGo() {
        val first = mic("a", unanswered = setOf("release"))
        val voice = voice(first, mic("b"))
        assertTrue(voice.starting().answer("the microphone to open"))
        voice.cancel()
        until("the release") { first.isAsked("release") }

        val next = voice.starting()
        // Another chat's recorder, asked after it, has opened: the next note had every chance to.
        assertTrue(voice(mic("other")).starting().answer("another recorder to open"))
        assertFalse("opened beside the one still closing: $log", next.isCompleted || "b prepare" in log)

        first.answer("release")
        assertTrue(next.answer("the next note"))
    }

    @Test
    fun aMicrophoneNoSourceOpensIsRefusedAndLetGo() {
        val voice = voice(mic("a", failing = setOf("prepare")), mic("b", failing = setOf("start")), mic("c"))

        assertFalse(voice.starting().answer("the refusal"))

        assertEquals(listOf("a prepare", "a release", "b prepare", "b start", "b release"), log.toList())
        assertEquals(0L, voice.elapsedMs())
        assertTrue("a refusal is not the end of it", voice.starting().answer("the next press"))
    }

    private companion object {
        /** Real threads: a bound for CI's one-vCPU runner, never reached by a passing run. */
        const val AWAIT_S = 10L
        const val POLL_MS = 2L

        /** Longer than any test may run ([hang]): a wait that has to end by being answered. */
        const val NEVER_MS = 120_000L

        /** What [adts] frames are made of, at its default rate. */
        const val SAMPLE_RATE = 22_050
        const val SAMPLES_PER_FRAME = 1_024

        /** The loudest the platform reports. */
        const val LOUD = 32_767
    }
}
