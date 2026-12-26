package app.getknit.knit.ui.ptt

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.ptt.PttArmStart
import app.getknit.knit.ptt.PttDisarm
import app.getknit.knit.ptt.PttLinkState
import app.getknit.knit.ptt.PttMode
import app.getknit.knit.ptt.PttPin
import app.getknit.knit.ptt.PttPinGate
import app.getknit.knit.ptt.PttPins
import app.getknit.knit.ptt.PttSession
import app.getknit.knit.ui.conversationTitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The chat the button's notes go to, as the settings screen shows it. */
sealed interface PttTargetUi {
    /** None is chosen. */
    data object None : PttTargetUi

    /** Chosen, and called [name]. [id] is what "Don't send voice notes" lets go of. */
    data class Named(
        val id: String,
        val name: String,
    ) : PttTargetUi

    /** Chosen, and no longer a chat a note may go to: blocked, removed, left. */
    data object Gone : PttTargetUi
}

/** The paired button and what it does. */
data class PttButtonUi(
    val link: PttLinkState = PttLinkState.IDLE,
    val battery: Int? = null,
    val armed: Boolean = false,
    // Asked for and not armed yet: the switch waits rather than taking a second tap.
    val arming: Boolean = false,
    // Why it disarmed itself since it was last armed.
    val disarmed: PttDisarm? = null,
    val target: PttTargetUi = PttTargetUi.None,
    val mode: PttMode = PttMode.HOLD,
)

/** [loaded] is false until the store was read, so a chosen button is never first shown as none. */
data class PttSettingsState(
    val loaded: Boolean = false,
    val button: PttButtonUi? = null,
)

/** Something to tell the user once. */
enum class PttSettingsEvent {
    ARM_FAILED,

    /** Android's Nearby devices permission is missing: asking again fails the same way. */
    NO_BLUETOOTH,
}

/**
 * The hardware push-to-talk button's settings (GitHub #71, ADR 2026-12.9f2t). What the user decides is written on
 * [appScope], so Back straight after a tap loses none of it; only the wait for an arming to take belongs to the screen.
 */
internal class PttSettingsViewModel(
    private val store: PttPreferenceStore,
    private val session: PttSession,
    private val pins: PttPins,
    private val describe: (PttTarget) -> Flow<PttTargetUi>,
    // `PttService.arm`: only ever called from a tap on this screen.
    private val armButton: () -> PttArmStart,
    private val appScope: CoroutineScope,
) : ViewModel() {
    private val arming = MutableStateFlow(false)
    private val _events = Channel<PttSettingsEvent>(Channel.BUFFERED)
    val events: Flow<PttSettingsEvent> = _events.receiveAsFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val target: Flow<PttTargetUi> =
        store.target.distinctUntilChanged().flatMapLatest { pinned -> pinned?.let(describe) ?: flowOf(PttTargetUi.None) }

    private val live: Flow<PttButtonUi> =
        combine(session.linkState, session.battery, session.armed, arming, session.lastDisarm) { link, battery, armed, arming, disarmed ->
            PttButtonUi(link, battery, armed, arming && !armed, disarmed)
        }

    val state: StateFlow<PttSettingsState> =
        combine(store.device.map { it != null }.distinctUntilChanged(), live, target, store.mode) { chosen, live, target, mode ->
            PttSettingsState(loaded = true, button = live.copy(target = target, mode = mode).takeIf { chosen })
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), PttSettingsState())

    /** Arms the button. Call with the microphone granted, from the tap or from the answer to its permission dialog. */
    fun arm() {
        if (arming.value || session.armed.value) return
        arming.value = true
        viewModelScope.launch {
            val start = armButton()
            val armed = start == PttArmStart.STARTED && withTimeoutOrNull(ARM_WAIT_MS) { session.armed.first { it } } != null
            arming.value = false
            if (!armed) _events.send(if (start == PttArmStart.NO_BLUETOOTH) PttSettingsEvent.NO_BLUETOOTH else PttSettingsEvent.ARM_FAILED)
        }
    }

    /** Disarms it, dropping a note being recorded. The service that held the microphone follows the session and stops. */
    fun disarm() {
        appScope.launch { session.disarm() }
    }

    /** Forgets the button, the chat and the mode. Not while it is arming. An arming that lands later still ends itself ([PttSession]). */
    fun forget() {
        if (arming.value) return
        appScope.launch {
            // Bounded: a press in the middle of sending holds the session, and the disarm goes on without this wait.
            withTimeoutOrNull(DISARM_WAIT_MS) { session.disarm() }
            store.clear()
        }
    }

    fun setMode(mode: PttMode) {
        appScope.launch { store.setMode(mode) }
    }

    fun stopSendingTo(conversationId: String) = pins.stop(conversationId)

    private companion object {
        const val STOP_MS = 5_000L
        const val ARM_WAIT_MS = 5_000L
        const val DISARM_WAIT_MS = 5_000L
    }
}

/** Names a pinned chat as the chat list does, and says when it is gone by the rule that would refuse a note. */
internal class PttTargetNames(
    private val context: Context,
    private val gate: PttPinGate,
    private val peers: PeerRepository,
    private val groups: GroupRepository,
    private val me: suspend () -> String,
) {
    fun of(target: PttTarget): Flow<PttTargetUi> =
        combine(
            gate.changes(target).map { gate.check(target) == PttPin.Gone }.distinctUntilChanged(),
            peers.observeDirectory(),
            groups.observeGroups(setOf(target.id)),
        ) { gone, directory, rows ->
            if (gone) {
                PttTargetUi.Gone
            } else {
                PttTargetUi.Named(target.id, conversationTitle(context, target.id, rows.firstOrNull(), directory, me(), null).text)
            }
        }.distinctUntilChanged()
}
