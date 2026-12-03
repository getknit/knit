package app.getknit.knit.ui.stickers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.getknit.knit.data.sticker.HeldStickerPack
import app.getknit.knit.data.sticker.StickerPackRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Settings › Chats › Sticker packs (ADR 2026-12.xhy9): the packs other apps added, and Remove. */
class StickerPacksViewModel(
    private val packs: StickerPackRepository,
) : ViewModel() {
    /** Null until the first read, so the empty state never flashes before the list. */
    val held: StateFlow<List<HeldStickerPack>?> =
        packs.observePacks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    fun remove(packKey: String) {
        viewModelScope.launch { packs.remove(packKey) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
