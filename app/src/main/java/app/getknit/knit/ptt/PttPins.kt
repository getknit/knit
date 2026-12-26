package app.getknit.knit.ptt

import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What a chat's menu says about the push-to-talk button. */
enum class PttOffer {
    /** Nothing: no button is chosen, or no note may go to this chat. */
    NONE,

    /** The button's notes could go here. */
    USE,

    /** They do. */
    IN_USE,
}

/**
 * Which chat the button's notes go to, as the user sets it: from the chat's own menu and from the settings screen's picker
 * (GitHub #71). Setting it never arms the button. The writes run on [scope], the app's: the screen that asked for one is
 * often on its way out, and a pin the user was told is set must be.
 */
class PttPins internal constructor(
    private val store: PttPreferenceStore,
    private val gate: PttPinGate,
    private val scope: CoroutineScope,
) {
    /** What [conversationId]'s menu offers. The chat list is read for it only once a button is chosen. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun offer(conversationId: String): Flow<PttOffer> {
        val target = targetOf(conversationId) ?: return flowOf(PttOffer.NONE)
        return combine(store.device, store.target) { device, pinned -> if (device == null) null else pinned == target }
            .distinctUntilChanged()
            .flatMapLatest { pinned ->
                if (pinned == null) return@flatMapLatest flowOf(PttOffer.NONE)
                gate.changes(target).map {
                    when (gate.check(target)) {
                        is PttPin.Dm, is PttPin.Group -> if (pinned) PttOffer.IN_USE else PttOffer.USE
                        PttPin.Gone, PttPin.Unknown -> PttOffer.NONE
                    }
                }
            }.distinctUntilChanged()
    }

    /** Sends the button's notes to [conversationId]; nothing for a room, which none may go to. */
    fun use(conversationId: String) {
        val target = targetOf(conversationId) ?: return
        scope.launch { store.setTarget(target) }
    }

    /** Stops sending them to [conversationId]; a chat chosen since stays. */
    fun stop(conversationId: String) {
        val target = targetOf(conversationId) ?: return
        scope.launch { store.unpin(target) }
    }

    private fun targetOf(conversationId: String): PttTarget? =
        when (Conversations.kindFor(conversationId)) {
            ConversationKind.DM -> PttTarget(conversationId, PttTargetKind.DM)
            ConversationKind.GROUP -> PttTarget(conversationId, PttTargetKind.GROUP)
            else -> null
        }
}
