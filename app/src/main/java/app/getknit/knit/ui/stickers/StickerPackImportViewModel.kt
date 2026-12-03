package app.getknit.knit.ui.stickers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.getknit.knit.data.sticker.StickerPackCaller
import app.getknit.knit.data.sticker.StickerPackContract
import app.getknit.knit.data.sticker.StickerPackContract.Reason
import app.getknit.knit.data.sticker.StickerPackImporter
import app.getknit.knit.data.sticker.StickerPackImporter.Outcome
import app.getknit.knit.ui.StorageGate
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * One sticker-pack request from [caller] (ADR 2026-12.xhy9), from its first check to the result handed back. It waits
 * for the [storage] gate, since a request can start Knit's process cold; a phone whose Keystore refuses answers
 * `not_ready`. [importer] is resolved only once storage is open, so nothing opens the database on the main thread.
 *
 * Nothing is read from the caller until [add]: before that the request is its shape alone, already checked.
 */
class StickerPackImportViewModel(
    private val request: StickerPackContract.Request,
    private val caller: StickerPackCaller,
    private val storage: StorageGate,
    private val importer: () -> StickerPackImporter,
) : ViewModel() {
    sealed interface State {
        /** Storage opening, or the held pack being read. */
        data object Checking : State

        /** Waiting on the person; [update] when this replaces a pack already held. */
        data class Asking(
            val update: Boolean,
        ) : State

        /** Reading and checking the stickers. */
        data object Adding : State

        /** Over: hand [outcome] back and close. */
        data class Done(
            val outcome: Outcome,
        ) : State
    }

    private val _state = MutableStateFlow<State>(State.Checking)
    val state: StateFlow<State> = _state.asStateFlow()

    private var resolved: StickerPackImporter? = null
    private var adding: Job? = null

    init {
        viewModelScope.launch {
            storage.open()
            val gate = storage.state.first { it == StorageGate.State.Ready || (it is StorageGate.State.Unavailable && !it.trying) }
            if (gate != StorageGate.State.Ready) {
                _state.value = State.Done(Outcome.refused(Reason.NotReady))
                return@launch
            }
            val ready = importer().also { resolved = it }
            _state.value =
                when (val before = ready.before(request, caller)) {
                    is StickerPackImporter.Before.Ask -> State.Asking(before.update)
                    is StickerPackImporter.Before.Done -> State.Done(before.outcome)
                }
        }
    }

    /** The person agreed: read, check and keep the pack. */
    fun add() {
        val importer = resolved
        if (_state.value !is State.Asking || importer == null) return
        _state.value = State.Adding
        adding = viewModelScope.launch { _state.value = State.Done(importer.import(request, caller)) }
    }

    /**
     * The person said no, or backed out. While the stickers are being read this stops the read (a provider that stalls
     * must never hold the card up) and keeps nothing. The store's write, once begun, runs to its end
     * (`StickerPackImporter.import`): then the import's own result stands, since the pack was kept, and the caller
     * hears that rather than a decline.
     */
    fun decline() {
        if (_state.value is State.Done) return
        val job = adding
        if (job == null) {
            _state.value = State.Done(Outcome(StickerPackContract.Result.Declined))
            return
        }
        job.cancel()
        viewModelScope.launch {
            job.join()
            if (_state.value !is State.Done) _state.value = State.Done(Outcome(StickerPackContract.Result.Declined))
        }
    }
}
