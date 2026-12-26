package app.getknit.knit.ui.voice

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import app.getknit.knit.data.VoiceAudio
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * Records a voice note straight into memory.
 *
 * `MediaRecorder` insists on a sink it can write to, and the obvious sink — a file in `cacheDir` — is the
 * one thing ADR 029 forbids: attachment bytes must never exist as plaintext on disk, which is why the in-app
 * camera hands its capture over as a [ByteArray] instead of staging a JPEG. So the sink here is one end of a
 * [ParcelFileDescriptor.createPipe], drained on a background coroutine into a [ByteArrayOutputStream].
 *
 * That is what forces the output format. A pipe is not seekable, and `MediaRecorder`'s MPEG-4 muxer must
 * rewind to write its `moov` atom, so `.m4a` cannot be produced this way at all.
 * [MediaRecorder.OutputFormat.AAC_ADTS] is a pure stream with a self-describing header on every frame, so it
 * writes to a pipe happily. Two further properties of ADTS earn their keep on the failure paths below:
 * `VoiceAudio.durationMs` can measure the capture without a decoder, and **a truncated ADTS stream is still
 * a valid one** — every frame stands alone — so bytes that reached us before a failed [stop] are playable
 * rather than garbage.
 *
 * **No `MediaRecorder` call is made on the caller's thread.** Each one waits on the platform's media process, which
 * sets itself no deadline: on the main thread a slow answer is a frozen app, and the same wait in `MediaPlayer` was an
 * ANR in 2.14.0 (#414). So a recording is one piece of work on the process's own threads ([Capture]), which opens the
 * microphone, waits to be told it is over, and lets the microphone go. [start], [stop] and [cancel] only talk to it.
 *
 * Recording holds the microphone, an exclusive system resource. Every exit path ([stop], [cancel], a duration cap, a
 * caller that is itself cancelled, a microphone that opens after the caller gave up) ends with it released, which is
 * why the work belongs to no ViewModel's scope and why the owning ViewModel calls [cancel] from `onCleared`.
 *
 * Not thread-safe: drive it from a single thread (the ViewModel's, or the PTT button's session).
 *
 * Every recording takes its turn at the microphone ([MicTurn]) as [who]: a chat's ends the PTT button's, which [stop]
 * then gives nothing for ([lost]).
 */
class VoiceRecorder internal constructor(
    private val newRecorder: () -> MediaRecorder,
    private val sampleRate: () -> Int = ::encoderSampleRate,
    private val newPipe: () -> VoicePipe = VoicePipe::open,
    // One that only runs forward: a wall clock put right mid-note would move the counter, the cap and [stop]'s cut.
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val turn: MicTurn = MicTurn(),
    private val who: MicTurn.Who = MicTurn.Who.CHAT,
) {
    /** A chat's recorder. */
    constructor(context: Context) : this(context, MicTurn.Who.CHAT)

    internal constructor(context: Context, who: MicTurn.Who) :
        this(newRecorder = { mediaRecorder(context) }, turn = MicTurn.app, who = who)

    /** The recording being opened or made; null once it is told to end, however long its teardown then takes. */
    private var capture: Capture? = null

    /**
     * The latest recording's work, teardown included. The next one here waits for it, so two of one chat's never hold
     * the microphone at once. Another chat has a recorder of its own, which a teardown that hangs here cannot refuse.
     */
    private var latest: Job? = null

    /** Milliseconds since the microphone opened, or 0 before it has and when not recording: the composer's counter. */
    fun elapsedMs(): Long = capture?.elapsedMs() ?: 0L

    /**
     * The loudest sample of the last moment or so, normalised to 0f..1f, for the live level meter. Transient UI
     * only — the *stored* waveform is derived from the finished bytes by `VoiceAudio.peaks`, so the meter can
     * never disagree with the bars the bubble ends up drawing.
     */
    fun amplitude(): Float = capture?.level ?: 0f

    /** Whether the recording going on here was ended for another recorder's ([MicTurn]): there is nothing left to keep. */
    fun lost(): Boolean = capture?.isOver() == true

    /** Whether a [start] now would be refused because a chat is recording: only ever so for the PTT button's. */
    fun mustWait(): Boolean = who == MicTurn.Who.BUTTON && turn.chatHolds()

    /**
     * Opens the microphone and returns true once it records. False when it could not be opened — already in use by a
     * call or another app, a device without one, or a media process that has not answered within [OPEN_TIMEOUT_MS] —
     * and when a [cancel] or a [stop] came first. Whatever the reason for a false, and when the caller is cancelled
     * while it waits, a microphone that opens after all is closed again at once. The caller has already cleared the
     * `RECORD_AUDIO` gate.
     */
    suspend fun start(): Boolean {
        if (capture != null) return false
        val mine = Capture(after = latest)
        capture = mine
        latest = mine.work
        var opened = false
        try {
            val answer = withTimeoutOrNull(OPEN_TIMEOUT_MS) { mine.opened.await() }
            if (answer == null) Log.w(TAG, "voice recorder has not opened the microphone in $OPEN_TIMEOUT_MS ms; giving up")
            opened = answer == true && capture === mine
        } finally {
            if (!opened) {
                val _ = mine.end(keep = false)
                if (capture === mine) capture = null
            }
        }
        return opened
    }

    /**
     * Stops recording and returns the captured ADTS bytes, or null when nothing usable was captured.
     *
     * It waits for the recording's work to finish, since the tail of the note arrives while the recorder shuts down:
     * without the wait the clip is silently cut short. A media process that does not shut down within
     * [CLOSE_TIMEOUT_MS] costs only that tail, because ADTS frames are self-contained and everything that reached the
     * pipe is already here. For the same reason **a failed `MediaRecorder.stop()` does not discard the recording**
     * (see [close]): the bytes are judged on their own terms. The caller's minimum-length check is the real gate; see
     * [ChatViewModel].
     *
     * The note ends where the person ended it. A media process that is slow to stop goes on recording meanwhile, and what
     * was said after this call was not meant to be kept, so it is cut off.
     */
    suspend fun stop(): ByteArray? {
        val mine = capture ?: return null
        capture = null
        val said = mine.longestMs() + TAIL_MS
        if (!mine.end(keep = true)) {
            Log.i(TAG, "voice recording was ended for another; nothing kept")
            return null
        }
        if (withTimeoutOrNull(CLOSE_TIMEOUT_MS) { mine.work.join() } == null) {
            Log.w(TAG, "voice recorder has not shut down in $CLOSE_TIMEOUT_MS ms; keeping what it captured")
        }
        val bytes = withContext(Dispatchers.IO) { VoiceAudio.firstMs(mine.bytes(), said) }
        if (bytes.isEmpty()) {
            Log.w(TAG, "voice recording produced no bytes")
            return null
        }
        val durationMs = VoiceAudio.durationMs(bytes)
        if (durationMs == null) {
            Log.w(TAG, "voice recording produced ${bytes.size} bytes that are not ADTS")
            return null
        }
        Log.d(TAG, "voice recording captured ${bytes.size} bytes / ${durationMs}ms")
        return bytes
    }

    /** Abandons the recording, open or still opening, and discards its bytes. Safe to call when not recording. */
    fun cancel() {
        val _ = capture?.end(keep = false)
        capture = null
    }

    /** One recording, from opening the microphone to letting it go. It begins once the work of the one [after] is done. */
    private inner class Capture(
        after: Job?,
    ) {
        /** Whether the microphone opened. False as soon as the recording is told to end, whatever it is waiting on. */
        val opened = CompletableDeferred<Boolean>()

        /** Completed when the recording is over: true to keep what it captured, false to drop it. */
        private val over = CompletableDeferred<Boolean>()

        private val sink = ByteArrayOutputStream()

        /** When the platform was asked to start: the microphone can have heard nothing before it. */
        @Volatile
        private var askedAt: Long? = null

        /** When it answered that it had. */
        @Volatile
        private var startedAt: Long? = null

        /** The level meter's reading, taken by the recording's own work: the question waits on the media process too. */
        @Volatile
        var level = 0f
            private set

        /**
         * The recording's whole life. It ends once the microphone is free and the pipe has run dry, and nothing cancels
         * it: [end] is how it is told. Last of the properties, since it reads the others at once, on another thread.
         */
        val work: Job =
            recordings.launch {
                after?.join()
                if (!turn.hold(who, drop = { val _ = end(keep = false) }) { record() }) opened.complete(false)
            }

        fun elapsedMs(): Long = startedAt?.let { clock() - it } ?: 0L

        /**
         * The most the microphone can have heard by now. Not [elapsedMs], which starts later: a start that is slow to
         * answer is already recording, and a note measured from the answer would lose that much off its end. It errs the
         * other way: nobody can say when the microphone really went live, so a slow start leaves a slow stop that much room.
         */
        fun longestMs(): Long = askedAt?.let { clock() - it } ?: 0L

        /** What has been captured so far; whole once the recording's work has finished. */
        fun bytes(): ByteArray = sink.toByteArray()

        fun isOver(): Boolean = over.isCompleted

        /** Says the recording is over, without waiting for it. The first call decides, and only it is answered true. */
        fun end(keep: Boolean): Boolean {
            val first = over.complete(keep)
            opened.complete(false)
            return first
        }

        private suspend fun record() {
            // Told to end before it began: the microphone never opens.
            if (over.isCompleted) return
            val pipe = runCatching { newPipe() }.getOrNull()
            if (pipe == null) {
                opened.complete(false)
                return
            }
            coroutineScope {
                launch { drain(pipe.input) }
                // Closing the write side signals EOF to the drain, which is what lets this scope end.
                pipe.output.use { output -> recordInto(output) }
            }
        }

        private suspend fun recordInto(output: ParcelFileDescriptor) {
            val recorder = open(output)
            if (recorder == null) {
                opened.complete(false)
                return
            }
            startedAt = clock()
            opened.complete(true)
            close(recorder, keep = untilOver(recorder))
        }

        /** Reads the level until the recording is over; the answer is whether to keep it. */
        private suspend fun untilOver(recorder: MediaRecorder): Boolean {
            // Looked at before the level is asked for: one that opened too late is closed without another wait.
            while (!over.isCompleted) {
                level = levelOf(recorder)
                val _ = withTimeoutOrNull(LEVEL_MS) { over.join() }
            }
            return over.await()
        }

        /**
         * A started recorder writing to [output], or null when no source would open.
         *
         * Tries [MediaRecorder.AudioSource.VOICE_RECOGNITION] first and falls back to `MIC`. The former is the
         * better source for speech — the platform applies no AGC/noise suppression tuned for hands-free calling,
         * which pumps audibly on ordinary talking — but it is a *hint* the HAL may decline, and a device that
         * declines it would otherwise open a recorder that captures nothing.
         */
        @WorkerThread
        private fun open(output: ParcelFileDescriptor): MediaRecorder? {
            val rate = sampleRate()
            for (source in AUDIO_SOURCES) {
                if (over.isCompleted) return null
                val recorder = runCatching { newRecorder() }.getOrNull() ?: continue
                val started =
                    runCatching {
                        configure(recorder, source, rate, output)
                        recorder.prepare()
                        askedAt = clock()
                        recorder.start()
                    }
                if (started.isSuccess) {
                    Log.d(TAG, "voice recording started source=$source rate=$rate")
                    return recorder
                }
                val why = started.exceptionOrNull()
                Log.w(TAG, "voice recorder source=$source rate=$rate failed: ${why?.javaClass?.simpleName}: ${why?.message}")
                val _ = runCatching { recorder.release() }
            }
            Log.w(TAG, "voice recorder failed to start on every audio source")
            return null
        }

        /**
         * Drains the pipe's read side continuously. It has to run for the whole recording: a pipe holds only a page or
         * so, and a full one blocks the recorder's own writer thread, which stalls and then fails the recording itself.
         *
         * (Suppressed for multiple jumps deliberately: EOF and the byte cap are different ends to a recording,
         * and which one hit decides whether the caller gets the whole thing.)
         */
        @WorkerThread
        @Suppress("LoopWithTooManyJumpStatements")
        private fun drain(from: InputStream) {
            runCatching {
                from.use { input ->
                    val buffer = ByteArray(DRAIN_BUFFER_BYTES)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        // Bound the capture so a forgotten recording can't grow without limit. The
                        // ViewModel also stops at MAX_DURATION_MS; this is the byte-side backstop.
                        if (sink.size() + n > MAX_BYTES) break
                        sink.write(buffer, 0, n)
                    }
                }
            }.onFailure { Log.w(TAG, "voice pipe drain ended: ${it.javaClass.simpleName}") }
        }
    }

    companion object {
        /** The shortest voice note worth sending: a press let go sooner was a fumble. Asked of the clock and of the bytes. */
        const val MIN_DURATION_MS = 700

        /** Longest voice note the composer will record. Well inside the 8 MiB attachment cap at [BIT_RATE]. */
        const val MAX_DURATION_MS = 5 * 60 * 1000L

        /**
         * Byte backstop on one recording. Generous against [MAX_DURATION_MS] at [BIT_RATE] so it only ever
         * catches a runaway encoder, never a legitimate long note.
         */
        const val MAX_BYTES = 4 * 1024 * 1024

        // VOICE_RECOGNITION first (no AGC/noise suppression tuned for hands-free calling, which pumps on
        // ordinary speech), MIC as the universally-available fallback.
        private val AUDIO_SOURCES =
            intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC).toList()

        /** Preferred sample rates, best-for-speech first. See [encoderSampleRate]. */
        private val SAMPLE_RATES = listOf(16_000, 22_050, 24_000, 32_000, 44_100, 48_000)

        private const val CHANNELS = 1
        private const val BIT_RATE = 32_000

        /** `getMaxAmplitude` is a 16-bit PCM magnitude, so this is its ceiling. */
        private const val MAX_AMPLITUDE = 32_767f

        private const val DRAIN_BUFFER_BYTES = 8 * 1024

        /** How often the level meter is read: about as often as the composer draws it. */
        private const val LEVEL_MS = 60L

        /**
         * How long a press waits for the microphone before it is told there is none. An ordinary phone opens it in a
         * few hundred milliseconds, and no one holds a button through five seconds of nothing.
         */
        internal const val OPEN_TIMEOUT_MS = 5_000L

        /** How long a finished note waits for the recorder to shut down before it goes without the tail. */
        internal const val CLOSE_TIMEOUT_MS = 5_000L

        /**
         * How much longer than the recording its note may play: the encoder's lead-in and its last frame, 64 ms each at
         * 16 kHz, and what two clocks drift apart in five minutes.
         */
        internal const val TAIL_MS = 250L

        /** What the recording threads are called in a thread dump. */
        internal const val THREAD_NAME = "knit-voice-recorder"

        private const val TAG = "VoiceRecorder"

        /**
         * Where recordings run: on the process's threads, never a ViewModel's scope, which is cancelled at the very
         * moment its recording has to let the microphone go. One thread per call in flight, so a hung media process
         * costs a parked thread or two and holds up nobody else.
         */
        private val recordings =
            CoroutineScope(
                SupervisorJob() +
                    Executors
                        .newCachedThreadPool { task -> Thread(task, THREAD_NAME).apply { isDaemon = true } }
                        .asCoroutineDispatcher(),
            )

        private fun mediaRecorder(context: Context): MediaRecorder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

        /**
         * Configures [recorder] for [source], ready to prepare; throws when it won't have it. The sample rate is the
         * device's own answer, not ours: an encoder handed a rate it does not support can accept the
         * configuration and then emit nothing at all, which surfaces much later as a `stop()` that throws and a
         * recording that was never there. Asking [encoderSampleRate] up front turns that into a decision.
         */
        @WorkerThread
        private fun configure(
            recorder: MediaRecorder,
            source: Int,
            sampleRate: Int,
            output: ParcelFileDescriptor,
        ) {
            recorder.setAudioSource(source)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioChannels(CHANNELS)
            recorder.setAudioSamplingRate(sampleRate)
            recorder.setAudioEncodingBitRate(BIT_RATE)
            recorder.setOutputFile(output.fileDescriptor)
            // An encoder that dies mid-recording is otherwise completely silent until stop() throws.
            recorder.setOnErrorListener { _, what, extra -> Log.w(TAG, "voice recorder error what=$what extra=$extra") }
        }

        /**
         * Ends [recorder] and lets the microphone go. Never throws.
         *
         * To [keep] the note it is stopped, which flushes the encoder. `stop()` throws a bare `RuntimeException` when
         * the encoder produced no valid data, but it also throws on some devices while having produced perfectly good
         * data, and the two are indistinguishable from the exception; so it is only logged, and the bytes decide. To
         * drop it, `reset()` rather than `stop()`: there is nothing here worth throwing about.
         */
        @WorkerThread
        private fun close(
            recorder: MediaRecorder,
            keep: Boolean,
        ) {
            runCatching { if (keep) recorder.stop() else recorder.reset() }
                .onFailure {
                    // Expected on a very short capture, and seen on some devices even after a good one.
                    if (keep) Log.w(TAG, "voice recorder stop() threw (${it.javaClass.simpleName}); judging the bytes instead")
                }
            val _ = runCatching { recorder.release() }
        }

        @WorkerThread
        private fun levelOf(recorder: MediaRecorder): Float =
            (runCatching { recorder.maxAmplitude }.getOrDefault(0) / MAX_AMPLITUDE).coerceIn(0f, 1f)

        /**
         * The first of [SAMPLE_RATES] the device's own AAC encoder advertises, or the last as a blind fallback.
         * Speech-first ordering: 16 kHz is plenty for a voice note, is the native rate of the
         * `VOICE_RECOGNITION` source, and keeps a five-minute note small enough to cross BLE.
         */
        @WorkerThread
        private fun encoderSampleRate(): Int {
            val supported =
                runCatching {
                    val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                    codecs.codecInfos
                        .filter { it.isEncoder && MediaFormat.MIMETYPE_AUDIO_AAC in it.supportedTypes }
                        .firstNotNullOfOrNull { info ->
                            info.getCapabilitiesForType(MediaFormat.MIMETYPE_AUDIO_AAC).audioCapabilities
                        }
                }.getOrNull() ?: return SAMPLE_RATES.first()
            return SAMPLE_RATES.firstOrNull { supported.isSampleRateSupported(it) } ?: SAMPLE_RATES.last()
        }
    }
}

/** Where the recorder writes ([output]) and this process reads ([input]): memory, never a file. */
internal class VoicePipe(
    val input: InputStream,
    val output: ParcelFileDescriptor,
) {
    companion object {
        fun open(): VoicePipe {
            val (read, write) = ParcelFileDescriptor.createPipe()
            return VoicePipe(ParcelFileDescriptor.AutoCloseInputStream(read), write)
        }
    }
}
