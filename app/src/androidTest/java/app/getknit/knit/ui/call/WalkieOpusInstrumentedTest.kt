package app.getknit.knit.ui.call

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.getknit.knit.call.BurstPcm
import app.getknit.knit.call.OpusPackets
import app.getknit.knit.call.SttPolicy
import app.getknit.knit.call.TalkChunker
import app.getknit.knit.call.VoxPolicy
import app.getknit.knit.call.VoxSensitivity
import app.getknit.knit.call.WalkiePolicy
import app.getknit.knit.data.AudioFixtures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * A walkie burst through the phone's own Opus encoder and decoder (`MediaCodec`, docs/VOICE_CALLS.md §3.11), which the
 * JVM tests never touch. Calls are on in release, and a phone whose Opus codec is missing or misbehaves is the same
 * class of gap as #353's HEVC encoder.
 *
 * The first case speaks a known tone through [TalkRecorder.nextFrom], the debug bridge's stand-in for a voice, so
 * what [TalkPlayer] decodes can be held against what went in: the same pitch, the same length, at the walkie's bit
 * rate, every packet one 20 ms Opus frame and every chunk one size, whether or not the encoder keeps the constant
 * bitrate it offers (C-3.11-5: a chunk's size must say nothing about what was said). The second records from the
 * microphone itself. The third arms the microphone hands-free (C-3.11-11) on a file of two utterances and a click.
 * One more stalls a press's encoder and reads the platform's list of recordings to see the microphone close.
 *
 *     ./gradlew :app:pixel7api33DebugAndroidTest \
 *         -Pandroid.testInstrumentationRunnerArguments.class=app.getknit.knit.ui.call.WalkieOpusInstrumentedTest
 */
class WalkieOpusInstrumentedTest {
    @get:Rule
    val microphone: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var scope: CoroutineScope
    private lateinit var dir: File

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        dir = File(context.cacheDir, "walkie-opus-test").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun aSpokenToneComesBackOutOfTheDecoderAtItsPitchAndLength() {
        val tone = AudioFixtures.tone(rate = WalkiePolicy.SAMPLE_RATE, toneMs = BURST_MS, totalMs = BURST_MS, level = LEVEL)
        val pcm = File(dir, "tone.pcm").apply { writeBytes(littleEndian(tone)) }
        val recorder =
            TalkRecorder(scope).apply {
                applyGain = false
                nextFrom = pcm
            }
        val packets = Collections.synchronizedList(mutableListOf<ByteArray>())
        val take = checkNotNull(runBlocking { recorder.start(headset = false) }) { "the Opus encoder would not open" }
        val collector = scope.launch { for (packet in take.packets) packets += packet }
        // The file is read at the microphone's pace; once a packet per 20 ms of the tone has come out it is read through,
        // and stop() flushes the encoder and joins the capture, so the wait only has to cover the reading.
        awaitPackets(packets, BURST_MS / FRAME_MS)
        runBlocking {
            recorder.stop(take)
            collector.join()
        }

        val burst = packets.toList()
        assertOneFrameEach(burst)
        val sizes = burst.map { it.size }
        val meanBytes = sizes.average()
        Log.i(TAG, "tone: ${burst.size} packets, sizes ${sizes.distinct().sorted()}, mean $meanBytes B")
        // 8 kbps of 20 ms frames is 20 bytes each; an encoder that ignored the rate would write its default, 4 to 8 times that.
        assertTrue("mean packet $meanBytes B at ${WalkiePolicy.BIT_RATE} bps", meanBytes in 10.0..40.0)
        // An encoder that keeps constant bitrate runs at the full rate: taken for one that does not, it would be opened at the
        // lower one, and the padding below would hide it. The first and last packets are its ramp and flush.
        val steady = sizes.drop(1).dropLast(1).distinct()
        if (steady.size == 1) assertEquals("a constant encoder's packet", OpusPackets.PACKET_BYTES, steady.single())

        // What goes out, as `WalkieTalk` cuts it. Android 10 and 11's encoder ignores constant bitrate (#355), so its packets
        // vary, and the chunks must not.
        val chunker = TalkChunker()
        val chunks = burst.mapNotNull(chunker::add)
        assertEquals("whole chunks", burst.size / CHUNK_PACKETS, chunks.size)
        assertEquals("chunk sizes", setOf(CHUNK_PACKETS * (OpusPackets.PACKET_BYTES + 1)), chunks.map { it.size }.toSet())

        // The decoder hears the packets as the peer gets them, padding and all.
        val sent = (chunks + chunker.flush()).flatMap(OpusPackets::split)
        assertOneFrameEach(sent)
        assertEquals("packets sent", burst.size, sent.size)
        val heard = decode(sent)
        val heardMs = heard.size * 1_000L / SttPolicy.SAMPLE_RATE
        assertTrue("decoded $heardMs ms of a $BURST_MS ms burst", heardMs in BURST_MS - 100L..BURST_MS + 200L)
        val rms = AudioFixtures.rms(heard, SttPolicy.SAMPLE_RATE, fromMs = 200, toMs = BURST_MS - 200)
        // A 0.3-level sine has an RMS of 0.21; narrowband Opus keeps a pure tone's level within a few dB.
        assertTrue("decoded RMS $rms", rms in 0.1..0.35)
        val pitch = AudioFixtures.crossingsPerSecond(heard, SttPolicy.SAMPLE_RATE, fromMs = 200, toMs = BURST_MS - 200) / 2
        assertTrue("decoded pitch $pitch Hz", pitch in AudioFixtures.TONE_HZ * 0.97..AudioFixtures.TONE_HZ * 1.03)
    }

    /**
     * The tone is easy on a variable encoder. This voice is not: at 8 kbps Android 11's encoder takes some of its chunks
     * past the constant size, so it holds the lower rate such an encoder is opened at (`WalkiePolicy.VARIABLE_BIT_RATE`).
     */
    @Test
    fun aVoicesChunksAreOneSizeWhateverItSays() {
        val pcm = File(dir, "voice.pcm").apply { writeBytes(littleEndian(voice(VOICE_MS))) }
        val recorder = TalkRecorder(scope).apply { nextFrom = pcm }
        val packets = Collections.synchronizedList(mutableListOf<ByteArray>())
        val take = checkNotNull(runBlocking { recorder.start(headset = false) }) { "the Opus encoder would not open" }
        val collector = scope.launch { for (packet in take.packets) packets += packet }
        awaitPackets(packets, VOICE_MS / FRAME_MS)
        runBlocking {
            recorder.stop(take)
            collector.join()
        }

        val burst = packets.toList()
        val raw = burst.chunked(CHUNK_PACKETS).map { OpusPackets.join(it).size }
        Log.i(TAG, "voice: chunks before the padding $raw")
        val chunker = TalkChunker()
        val sizes = burst.mapNotNull(chunker::add).map { it.size }
        assertEquals("whole chunks", burst.size / CHUNK_PACKETS, sizes.size)
        assertEquals("chunk sizes", setOf(CHUNK_PACKETS * (OpusPackets.PACKET_BYTES + 1)), sizes.toSet())
    }

    /** A voice's shape without a recording: harmonics gliding fast in short syllables, a hiss between, pauses. */
    private fun voice(ms: Int): ShortArray {
        val rate = WalkiePolicy.SAMPLE_RATE
        val noise = Random(1)
        var phase = 0.0
        return ShortArray(rate * ms / 1_000) { i ->
            val t = i.toDouble() / rate
            val syllable = sin(PI * ((t * 8) % 1.0))
            phase += 2 * PI * (300 + 200 * sin(2 * PI * 9 * t)) / rate
            val voiced = (1..20).sumOf { sin(it * phase) / it.toDouble().pow(0.2) } / 6
            val hiss = noise.nextDouble(-1.0, 1.0)
            val sample = if (t % 2.0 > 1.6) 0.0 else voiced * syllable * syllable + hiss * (1 - syllable) * 0.05
            (sample * LEVEL * Short.MAX_VALUE).toInt().coerceIn(-Short.MAX_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /**
     * The microphone's own path: an `AudioRecord` at 16 kHz mono from the fallback profile's sources (no call-path
     * verdict here), the noise suppressor where the phone has one, into the encoder, and back out of the decoder for
     * about as long as was spoken.
     */
    @Test
    fun aBurstFromTheMicrophoneComesOutAsOpusFramesThatDecode() {
        // A device without one fails here, never skips, and says which of the two below was missing.
        assertTrue("a microphone", context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
        val recorder = TalkRecorder(scope)
        val packets = Collections.synchronizedList(mutableListOf<ByteArray>())
        val take = checkNotNull(runBlocking { recorder.start(headset = false) }) { "the microphone or the Opus encoder would not open" }
        val collector = scope.launch { for (packet in take.packets) packets += packet }
        awaitPackets(packets, MIC_PACKETS)
        runBlocking {
            recorder.stop(take)
            collector.join()
        }

        assertNotNull("a source opened", recorder.lastSource)
        Log.i(TAG, "microphone: source ${recorder.lastSource}, noise suppressor ${recorder.suppressor}, ${packets.size} packets")
        assertTrue("suppressor ${recorder.suppressor}", recorder.suppressor in SUPPRESSOR_STATES)
        val burst = packets.toList()
        assertOneFrameEach(burst)
        val heardMs = decode(burst).size * 1_000L / SttPolicy.SAMPLE_RATE
        val spokenMs = burst.size * FRAME_MS.toLong()
        assertTrue("decoded $heardMs ms of $spokenMs", heardMs in spokenMs - 100..spokenMs + 200)
    }

    /**
     * A press whose encoder stalls ends its burst, and the microphone closes with it (security shape 18): before, the
     * press loop read on with no burst to feed, the lift's stop waited on it for good, and every later press found the
     * microphone busy. The oracle is the device's list of recordings, not the recorder's state: another app's recording
     * can only hold it non-empty and turn the test red.
     */
    @Test
    fun aPressWhoseEncoderStallsClosesTheMicrophone() {
        assertTrue("a microphone", context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
        val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
        val recorder = TalkRecorder(scope)
        val take = checkNotNull(runBlocking { recorder.start(headset = false) }) { "the microphone or the Opus encoder would not open" }
        awaitRecording(audio, recording = true)

        recorder.faultStall = true
        awaitRecording(audio, recording = false)
        assertFalse("the stall seam closed it, not a stall of its own", recorder.faultStall)
        // The lift still returns, and the microphone is free for the next press.
        runBlocking { withTimeout(LIFT_BUDGET_MS) { recorder.stop(take) } }
        val next = checkNotNull(runBlocking { recorder.start(headset = false) }) { "the next press found the microphone busy" }
        runBlocking { recorder.cancel(next) }
        awaitRecording(audio, recording = false)
    }

    private fun awaitRecording(
        audio: AudioManager,
        recording: Boolean,
    ) {
        val deadline = System.currentTimeMillis() + AWAIT_MS
        while (audio.activeRecordingConfigurations.isNotEmpty() != recording) {
            assertTrue("recording=$recording after $AWAIT_MS ms", System.currentTimeMillis() < deadline)
            Thread.sleep(POLL_MS)
        }
    }

    /** Every packet is one 20 ms frame (what the player's timestamps count on) and fits a chunk's one-byte length. */
    private fun assertOneFrameEach(burst: List<ByteArray>) {
        assertTrue("packets", burst.isNotEmpty())
        burst.forEachIndexed { i, packet ->
            assertTrue("packet $i is ${packet.size} B", packet.size in 1..MAX_PACKET)
            assertEquals("packet $i plays", FRAME_MS * 1_000L, OpusPackets.durationUs(packet))
        }
    }

    /** [burst] through [TalkPlayer], what its tap hands the transcript gathered by the transcript's own [BurstPcm]. */
    private fun decode(burst: List<ByteArray>): FloatArray {
        val audio = BurstPcm(capMs = DECODE_CAP_MS)
        val player = TalkPlayer(tap = { pcm, rate, channels -> audio.add(pcm, rate, channels) })
        runBlocking {
            withContext(Dispatchers.IO) {
                // play() waits on the track to play the burst out; a track that never drains would wait for good.
                withTimeout(PLAY_BUDGET_MS) { player.play(burst, first = true, last = true) }
            }
        }
        return audio.drain()
    }

    /**
     * Hands-free (C-3.11-11) on the real encoder: an armed microphone fed two utterances 2 s apart, then a 100 ms click,
     * hands the walkie exactly two bursts, each its utterance with its pre-roll before and its hang after, and drops
     * the click unsent.
     */
    @Test
    fun handsFreeSendsEachUtteranceAsItsOwnBurstAndDropsAClick() {
        val quiet = { ms: Int -> AudioFixtures.tone(rate = WalkiePolicy.SAMPLE_RATE, toneMs = 0, totalMs = ms) }
        val voice = { ms: Int -> AudioFixtures.tone(rate = WalkiePolicy.SAMPLE_RATE, toneMs = ms, totalMs = ms, level = LEVEL) }
        val speech =
            quiet(1_000) + voice(UTTERANCE_MS) + quiet(2_000) + voice(UTTERANCE_MS) + quiet(2_000) + voice(CLICK_MS) + quiet(3_000)
        val pcm = File(dir, "utterances.pcm").apply { writeBytes(littleEndian(speech)) }
        val recorder = TalkRecorder(scope).apply { nextFrom = pcm }
        // Each burst sent, its packets, and the collector draining them.
        val bursts = Collections.synchronizedList(mutableListOf<Triple<TalkRecorder.Burst, MutableList<ByteArray>, Job>>())
        val armed =
            recorder.monitor(
                object : TalkRecorder.Monitor {
                    override fun headset() = false

                    override fun sensitivity() = VoxSensitivity.MEDIUM

                    override fun hearing() = false

                    override fun commit(burst: TalkRecorder.Burst): TalkRecorder.Take {
                        val packets = Collections.synchronizedList(mutableListOf<ByteArray>())
                        bursts += Triple(burst, packets, scope.launch { for (packet in burst.packets) packets += packet })
                        return TalkRecorder.Take.ACCEPTED
                    }

                    override fun lost() = Unit
                },
            )
        assertTrue("the armed monitor opened", armed)
        val deadline = System.currentTimeMillis() + AWAIT_MS
        // A copy to read: the capture thread adds to the list meanwhile.
        while (recorder.voxDropped.get() < 1 || bursts.toList().any { !it.first.ended.isCompleted }) {
            assertTrue(
                "after $AWAIT_MS ms: ${recorder.voxOpened.get()} opened, ${bursts.size} sent, ${recorder.voxDropped.get()} dropped",
                System.currentTimeMillis() < deadline,
            )
            Thread.sleep(POLL_MS)
        }
        runBlocking { recorder.unmonitor() }

        assertEquals("bursts sent", 2, bursts.size)
        assertEquals("the click, dropped", 1, recorder.voxDropped.get())
        assertEquals("bursts opened", 3, recorder.voxOpened.get())
        for ((take, packets, collector) in bursts.toList()) {
            assertTrue("a sent burst ends with its tail", runBlocking { take.ended.await() })
            // A burst over is not its collector done: the last packets may still be on their way into the list.
            runBlocking { collector.join() }
            assertOneFrameEach(packets.toList())
            // The utterance, its pre-roll before and its hang after, give or take the encoder's ramp and flush.
            val expected = ((VoxPolicy.PRE_ROLL_MS + UTTERANCE_MS + VoxPolicy.HANG_MS) / FRAME_MS).toInt()
            assertTrue("${packets.size} packets, about $expected", packets.size in expected - 10..expected + 10)
        }
    }

    private fun awaitPackets(
        packets: List<ByteArray>,
        count: Int,
    ) {
        val deadline = System.currentTimeMillis() + AWAIT_MS
        while (packets.size < count) {
            assertTrue("${packets.size} of $count packets after $AWAIT_MS ms", System.currentTimeMillis() < deadline)
            Thread.sleep(POLL_MS)
        }
    }

    private fun littleEndian(samples: ShortArray): ByteArray =
        ByteBuffer
            .allocate(samples.size * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply { asShortBuffer().put(samples) }
            .array()

    private companion object {
        const val TAG = "WalkieOpusTest"
        const val BURST_MS = 2_000
        const val VOICE_MS = 6_000
        const val FRAME_MS = 20
        const val CHUNK_PACKETS = (WalkiePolicy.CHUNK_MS / FRAME_MS).toInt()
        const val LEVEL = 0.3
        const val MIC_PACKETS = 75
        const val UTTERANCE_MS = 1_500
        const val CLICK_MS = 100
        const val MAX_PACKET = 255
        const val DECODE_CAP_MS = 10_000L
        const val PLAY_BUDGET_MS = 30_000L
        const val LIFT_BUDGET_MS = 5_000L

        // Sized for a software-rendered emulator: a 2 s burst read at the microphone's pace.
        const val AWAIT_MS = 30_000L
        const val POLL_MS = 50L
        val SUPPRESSOR_STATES = setOf("on", "off", "call path", "unavailable", "refused")
    }
}
