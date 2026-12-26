package app.getknit.knit.ui.ptt

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.ptt.PttArmStart
import app.getknit.knit.ptt.PttButtonChooser
import app.getknit.knit.ptt.PttChooserStart
import app.getknit.knit.ptt.PttChosen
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

/** Where choosing a button stands: what the line under the choose button says. */
enum class PttChoice {
    /** Nothing asked. The line says how to wake the button. */
    IDLE,

    /** Android is looking, or its list is open. */
    LOOKING,
    BLUETOOTH_OFF,
    LOCATION_OFF,
    NOTHING_FOUND,
    FAILED,

    /** This phone has no list to choose from. */
    UNSUPPORTED,
}

/** [loaded] is false until the store was read, so a chosen button is never first shown as none. */
data class PttSettingsState(
    val loaded: Boolean = false,
    val button: PttButtonUi? = null,
    val choice: PttChoice = PttChoice.IDLE,
    // Choosing another button disarmed this one, and nothing has armed it since.
    val disarmedToChoose: Boolean = false,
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
    private val chooser: PttButtonChooser,
    private val appScope: CoroutineScope,
) : ViewModel() {
    private val arming = MutableStateFlow(false)
    private val _events = Channel<PttSettingsEvent>(Channel.BUFFERED)
    val events: Flow<PttSettingsEvent> = _events.receiveAsFlow()

    private val choice = MutableStateFlow(if (chooser.supported) PttChoice.IDLE else PttChoice.UNSUPPORTED)
    private val disarmedToChoose = MutableStateFlow(false)
    private val _lists = Channel<IntentSender>(Channel.CONFLATED)

    /** Android's device list, for the screen to launch once it is on screen; its result comes back to [onChosen]. */
    val lists: Flow<IntentSender> = _lists.receiveAsFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val target: Flow<PttTargetUi> =
        store.target.distinctUntilChanged().flatMapLatest { pinned -> pinned?.let(describe) ?: flowOf(PttTargetUi.None) }

    private val live: Flow<PttButtonUi> =
        combine(session.linkState, session.battery, session.armed, arming, session.lastDisarm) { link, battery, armed, arming, disarmed ->
            PttButtonUi(link, battery, armed, arming && !armed, disarmed)
        }

    val state: StateFlow<PttSettingsState> =
        combine(
            store.device.map { it != null }.distinctUntilChanged(),
            live,
            target,
            store.mode,
            combine(choice, disarmedToChoose, ::Pair),
        ) { chosen, live, target, mode, (choice, disarmed) ->
            PttSettingsState(
                loaded = true,
                button = live.copy(target = target, mode = mode).takeIf { chosen },
                choice = choice,
                disarmedToChoose = disarmed && !live.armed,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), PttSettingsState())

    /** Arms the button. Call with the microphone granted, from the tap or from the answer to its permission dialog. */
    fun arm() {
        if (arming.value || session.armed.value || choice.value == PttChoice.LOOKING) return
        arming.value = true
        viewModelScope.launch {
            val start = armButton()
            val armed = start == PttArmStart.STARTED && withTimeoutOrNull(ARM_WAIT_MS) { session.armed.first { it } } != null
            arming.value = false
            if (armed) disarmedToChoose.value = false
            if (!armed) _events.send(if (start == PttArmStart.NO_BLUETOOTH) PttSettingsEvent.NO_BLUETOOTH else PttSettingsEvent.ARM_FAILED)
        }
    }

    /**
     * Asks Android for its list of nearby devices. The button in use is disarmed first: connected, it would not show up in
     * the list, and nor would one whose waiting link takes it the moment it wakes. [from] is the screen's own activity.
     */
    fun choose(from: Activity) {
        if (arming.value || choice.value == PttChoice.LOOKING || choice.value == PttChoice.UNSUPPORTED) return
        choice.value = PttChoice.LOOKING
        viewModelScope.launch {
            if (session.armed.value) disarmedToChoose.value = true
            withTimeoutOrNull(DISARM_WAIT_MS) { session.disarm() }
            when (val start = chooser.open(from)) {
                // Still looking, until the list's result.
                is PttChooserStart.Ready -> _lists.send(start.list)

                PttChooserStart.BluetoothOff -> choice.value = PttChoice.BLUETOOTH_OFF

                PttChooserStart.LocationOff -> choice.value = PttChoice.LOCATION_OFF

                PttChooserStart.NothingFound -> choice.value = PttChoice.NOTHING_FOUND

                PttChooserStart.Cancelled -> choice.value = PttChoice.IDLE

                PttChooserStart.Failed -> choice.value = PttChoice.FAILED
            }
        }
    }

    /** Back from Android's settings: the line that sent the user there may be wrong by now, and the next tap looks again. */
    fun onReturn() {
        if (choice.value == PttChoice.BLUETOOTH_OFF || choice.value == PttChoice.LOCATION_OFF) choice.value = PttChoice.IDLE
    }

    /** The list's result, also in a process that never opened it. The chat and the mode stay for the new button. */
    fun onChosen(
        resultCode: Int,
        data: Intent?,
    ) {
        choice.value =
            when (val chosen = chooser.chosen(resultCode, data)) {
                is PttChosen.Button -> {
                    disarmedToChoose.value = false
                    appScope.launch {
                        store.setDevice(chosen.device)
                        chooser.release(keep = chosen.device)
                    }
                    PttChoice.IDLE
                }

                PttChosen.NothingFound -> {
                    PttChoice.NOTHING_FOUND
                }

                PttChosen.Cancelled -> {
                    PttChoice.IDLE
                }

                PttChosen.Failed -> {
                    PttChoice.FAILED
                }
            }
    }

    /** Disarms it, dropping a note being recorded. The service that held the microphone follows the session and stops. */
    fun disarm() {
        appScope.launch { session.disarm() }
    }

    /** Forgets the button, the chat and the mode. Not while it is arming. An arming that lands later still ends itself ([PttSession]). */
    fun forget() {
        if (arming.value || choice.value == PttChoice.LOOKING) return
        disarmedToChoose.value = false
        appScope.launch {
            // Bounded: a press in the middle of sending holds the session, and the disarm goes on without this wait.
            withTimeoutOrNull(DISARM_WAIT_MS) { session.disarm() }
            store.clear()
            chooser.release(keep = null)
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
