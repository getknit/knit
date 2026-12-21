package app.getknit.knit.ui.edit

import android.graphics.Bitmap
import app.getknit.knit.data.encodeSentPhoto
import app.getknit.knit.edit.EditHistory
import app.getknit.knit.edit.EditRender
import app.getknit.knit.edit.ImageEdit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * One staged photo in the editor at a time, from the moment it is opened to the moment its edited bytes are handed back.
 * The chat owns one; the screen draws [pending] and reports each change here.
 *
 * The photo is the staged photo's own bytes, decoded: with Cover faces on they are already covered, and an edit only ever
 * draws over them, crops or turns them, so no edit or undo can bring back what the review covered. Nothing leaves without
 * [finish]: a cancelled edit hands nothing back, and an edit is only ever handed back as the person last saw it.
 */
class PhotoEditor(
    private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    /**
     * The photo in the editor, the staged attachment it came from ([hash]), its edits, and whether bytes are being made.
     * [session] names this one opening of the editor: the screen's saved state is keyed by it, never by [hash], since the
     * same photo picked again after the process died has the same hash but none of the edit that state belonged to.
     */
    data class Pending(
        val photo: Bitmap,
        val hash: String,
        val history: EditHistory,
        val busy: Boolean = false,
        val session: Long,
    ) {
        val edit: ImageEdit get() = history.current
    }

    /** A finished edit, for the staged attachment [hash]. */
    sealed interface Finished {
        val hash: String

        /** Nothing was changed: the staged photo stays as it is. */
        data class Unchanged(
            override val hash: String,
        ) : Finished

        /** The edited photo's bytes as [encodeSentPhoto] made them, to take [hash]'s place. */
        class Edited(
            override val hash: String,
            val mime: String,
            val bytes: ByteArray,
        ) : Finished
    }

    private val _pending = MutableStateFlow<Pending?>(null)

    /** The edit on screen, or null when there is none. */
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    /** Puts [photo], the staged attachment [hash] decoded, in the editor as a new [Pending.session], replacing any edit open. */
    fun open(
        photo: Bitmap,
        hash: String,
    ) {
        // Random, not counted: a counter starts again when the process does, and would name an earlier session.
        _pending.value = Pending(photo, hash, EditHistory.of(photo.width, photo.height), session = Random.nextLong())
    }

    /** Applies [change] to the edit shown, as one step undo takes back. Nothing while bytes are being made. */
    fun change(change: (ImageEdit) -> ImageEdit) = history { it.push(change(it.current)) }

    fun undo() = history { it.undo() }

    fun redo() = history { it.redo() }

    /**
     * Closes the editor and hands nothing back. Refused while the bytes are being made: Done was pressed, and the edit
     * is on its way into the staged photo's place, which [close] ends.
     */
    fun cancel() {
        _pending.update { pending -> pending?.takeIf { it.busy } }
    }

    /**
     * The photo as the person last saw it, edited and encoded to send. The editor stays open and busy, covering the
     * composer, until the caller has put the edit in the staged photo's place and calls [close]: closed any earlier,
     * the unedited photo would sit staged, and sendable, while the edit is ingested. [Finished.Unchanged], with the
     * editor closed, when nothing was changed; null when there is nothing to finish (no edit, or bytes already being
     * made) or it was cancelled while the bytes were being made.
     */
    suspend fun finish(): Finished? {
        val shown = _pending.value?.takeIf { !it.busy } ?: return null
        if (!shown.edit.changed) {
            return Finished.Unchanged(shown.hash).takeIf { _pending.compareAndSet(shown, null) }
        }
        val busy = shown.copy(busy = true)
        if (!_pending.compareAndSet(shown, busy)) return null
        val (mime, bytes) = withContext(work) { encodeSentPhoto(EditRender.export(shown.photo, shown.edit)) }
        return Finished.Edited(shown.hash, mime, bytes).takeIf { _pending.value == busy }
    }

    /** Closes the editor once a finished edit has been put in place, or could not be. */
    fun close() {
        _pending.value = null
    }

    /**
     * The photo as shown, edited and encoded, for a copy kept outside the chat, the editor left open; null when there
     * is nothing to copy. The edit shown is the one copied, whatever is changed while its bytes are made.
     */
    suspend fun copy(): Pair<String, ByteArray>? {
        val shown = _pending.value?.takeIf { !it.busy } ?: return null
        return withContext(work) { encodeSentPhoto(EditRender.export(shown.photo, shown.edit)) }
    }

    private fun history(change: (EditHistory) -> EditHistory) {
        _pending.update { pending ->
            if (pending != null && !pending.busy) pending.copy(history = change(pending.history)) else pending
        }
    }
}
