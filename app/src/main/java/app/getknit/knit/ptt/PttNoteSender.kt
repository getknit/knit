package app.getknit.knit.ptt

import android.util.Log
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.ui.voice.VoiceRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Keeps the CPU up while a note is recorded and sent: its cap is a timer, which a suspended CPU stretches. */
interface PttAwake {
    fun hold()

    /** Never throws, held or not. */
    fun release()
}

/**
 * The voice note a press of the hardware button records and sends (GitHub #71, ADR 2026-12.9f2t), with nobody looking at
 * the screen. So it is sent only where it was meant to go when it began: the pinned conversation is asked about at the
 * press ([targetValid]) and again once the note is ready to go ([send]), and a pin changed, cleared or no longer allowed
 * by then drops the note. Every message names a DM's peer or a group, never neither, which `sendChat` reads as the
 * Nearby room.
 *
 * The microphone is closed and [awake] let go on every way out of [start], [send] and [cancel], a throw included. A throw
 * is only ever a refusal or a failed note ([orIfThrown]): one that escaped would end the session, which would go on
 * reading armed.
 *
 * Called on the session's one thread, as its [recorder] must be.
 */
internal class PttNoteSender(
    private val store: PttPreferenceStore,
    private val gate: PttPinGate,
    private val recorder: VoiceRecorder,
    attachments: Lazy<AttachmentStore>,
    blobs: Lazy<BlobRepository>,
    mesh: Lazy<MeshController>,
    private val awake: PttAwake,
) : PttNotes {
    private val attachments by attachments
    private val blobs by blobs
    private val mesh by mesh

    /** The pin as last read, by a press or by [watch]. */
    private var pinned: PttTarget? = null

    /** The conversation the last [targetValid] allowed, until [start] takes it. */
    private var allowed: PttTarget? = null

    /** The conversation the note being recorded is for; null while none is. */
    private var recordingFor: PttTarget? = null

    override suspend fun targetValid(): Boolean {
        allowed = null
        if (recorder.mustWait()) return false
        allowed =
            orIfThrown(null) {
                readPin()?.takeIf { pin -> check(pin).let { it is PttPin.Dm || it is PttPin.Group } }
            }
        return allowed != null
    }

    override suspend fun start(): Boolean {
        val target = allowed ?: return false
        allowed = null
        var opened = false
        try {
            awake.hold()
            opened = orIfThrown(false) { recorder.start() }
        } finally {
            if (!opened) close()
        }
        // Nothing suspends once the microphone is open: a cancellation here would leave it so with nobody to close it.
        if (opened) recordingFor = target
        return opened
    }

    override suspend fun send(): PttNoteResult {
        val target = recordingFor ?: return PttNoteResult.FAILED
        recordingFor = null
        return try {
            orIfThrown(PttNoteResult.FAILED) { finish(target) }
        } finally {
            close()
        }
    }

    override suspend fun cancel() {
        recordingFor = null
        close()
    }

    override fun mustStop(): PttStop? {
        val target = recordingFor ?: return null
        return when {
            recorder.lost() -> PttStop.CHAT_RECORDING
            target != pinned -> PttStop.TARGET_INVALID
            else -> null
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun watch() {
        try {
            store.target
                .distinctUntilChanged()
                .flatMapLatest { target ->
                    pinned = target
                    if (target == null) emptyFlow() else gate.changes(target).map { target }
                }.conflate()
                // A pin that is gone is cleared, which [store] says here in turn.
                .collect { check(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception, // the press and the send still ask for themselves
        ) {
            Log.w(TAG, "pin watch ended: ${e.javaClass.simpleName}")
        }
    }

    // The recording, judged as the composer judges one (`ChatViewModel.stopVoiceRecordingAndStage`), then sent.
    private suspend fun finish(target: PttTarget): PttNoteResult {
        if (recorder.elapsedMs() < VoiceRecorder.MIN_DURATION_MS) return PttNoteResult.TOO_SHORT
        val bytes = recorder.stop() ?: return PttNoteResult.FAILED
        if ((VoiceAudio.durationMs(bytes) ?: 0) < VoiceRecorder.MIN_DURATION_MS) return PttNoteResult.TOO_SHORT
        val stored = attachments.ingestVoice(bytes) as? AttachmentStore.IngestResult.Success ?: return PttNoteResult.FAILED
        var sent = false
        try {
            sent = sendTo(target, stored.ingested)
        } finally {
            if (!sent) withContext(NonCancellable) { blobs.deleteIfUnreferenced(stored.ingested.hash) }
        }
        return if (sent) PttNoteResult.SENT else PttNoteResult.FAILED
    }

    // Asked last, right before the send: a block that landed while the note was being stored still stops it.
    private suspend fun sendTo(
        target: PttTarget,
        note: AttachmentStore.Ingested,
    ): Boolean {
        if (readPin() != target) {
            Log.i(TAG, "pin changed during the note; dropped")
            return false
        }
        return when (val pin = check(target)) {
            is PttPin.Dm -> {
                mesh.sendChat("", note, recipientId = pin.peerId)
            }

            is PttPin.Group -> {
                mesh.sendChat("", note, group = pin.info)
            }

            PttPin.Gone, PttPin.Unknown -> {
                Log.i(TAG, "pin not allowed at the send; dropped")
                false
            }
        }
    }

    // A pin that is gone is forgotten, so it cannot come back by itself when a block is lifted or a group remade.
    private suspend fun check(target: PttTarget): PttPin {
        val pin = gate.check(target)
        if (pin == PttPin.Gone) {
            Log.i(TAG, "pin no longer allowed; cleared")
            store.unpin(target)
        }
        return pin
    }

    private suspend fun readPin(): PttTarget? = store.target.first().also { pinned = it }

    private suspend fun <T> orIfThrown(
        otherwise: T,
        block: suspend () -> T,
    ): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Throwable,
        ) {
            Log.w(TAG, "note failed: ${e.javaClass.simpleName}")
            otherwise
        }

    private fun close() {
        recorder.cancel()
        awake.release()
    }

    private companion object {
        const val TAG = "PttNoteSender"
    }
}
