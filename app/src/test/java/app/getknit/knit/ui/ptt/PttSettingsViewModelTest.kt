package app.getknit.knit.ui.ptt

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind
import app.getknit.knit.ptt.PttArmStart
import app.getknit.knit.ptt.PttButtonChooser
import app.getknit.knit.ptt.PttChooserStart
import app.getknit.knit.ptt.PttChosen
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttDisarm
import app.getknit.knit.ptt.PttLinkState
import app.getknit.knit.ptt.PttMode
import app.getknit.knit.ptt.PttPins
import app.getknit.knit.ptt.PttSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** GitHub #71: the push-to-talk button's settings, over a real store and a session that says what it was asked. */
@OptIn(ExperimentalCoroutinesApi::class)
class PttSettingsViewModelTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val main = StandardTestDispatcher()
    private val armed = MutableStateFlow(false)
    private val lastDisarm = MutableStateFlow<PttDisarm?>(null)
    private val session =
        mockk<PttSession> {
            every { linkState } returns MutableStateFlow(PttLinkState.CONNECTED)
            every { battery } returns MutableStateFlow(80)
            every { armed } returns this@PttSettingsViewModelTest.armed
            every { lastDisarm } returns this@PttSettingsViewModelTest.lastDisarm
            coEvery { disarm() } coAnswers {
                deviceAtDisarm = store.device.first()
                this@PttSettingsViewModelTest.armed.value = false
            }
        }
    private val pins = mockk<PttPins>(relaxed = true)
    private var asked = 0
    private var start = PttArmStart.STARTED
    private lateinit var store: PttPreferenceStore

    /** What the phone's own list does next, and what was given back after the store was written. */
    private class FakeChooser : PttButtonChooser {
        override var supported = true
        var start: PttChooserStart = PttChooserStart.Failed
        var chosen: PttChosen = PttChosen.Cancelled
        var hold: CompletableDeferred<Unit>? = null
        var opened = 0
        val released = mutableListOf<PttDeviceRef?>()
        var onRelease: suspend () -> Unit = {}

        override suspend fun open(from: Activity): PttChooserStart {
            opened++
            hold?.await()
            return start
        }

        override fun chosen(
            resultCode: Int,
            data: Intent?,
        ) = chosen

        override suspend fun release(keep: PttDeviceRef?) {
            released += keep
            onRelease()
        }
    }

    private val chooser = FakeChooser()
    private val activity = mockk<Activity>()

    /** The button still stored as the session was told to disarm. */
    private var deviceAtDisarm: PttDeviceRef? = null

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.screen(paired: Boolean = true): PttSettingsViewModel {
        store = PttPreferenceStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })
        if (paired) store.setDevice(PttDeviceRef("00:11:22:33:44:55", addressType = 0, profile = "hm10"))
        return PttSettingsViewModel(
            store = store,
            session = session,
            pins = pins,
            describe = { flowOf(PttTargetUi.Named(it.id, "Ada")) },
            armButton = {
                asked++
                start
            },
            chooser = chooser,
            appScope = backgroundScope,
        )
    }

    private suspend fun PttSettingsViewModel.choice(wanted: PttChoice) = state.first { it.loaded && it.choice == wanted }

    @Test
    fun aChosenButtonIsNeverFirstShownAsNone() =
        runTest(main) {
            val vm = screen()
            store.setTarget(PttTarget("peer", PttTargetKind.DM))
            assertEquals(PttSettingsState(), vm.state.value)
            val state = vm.state.first { it.loaded }
            assertEquals(PttButtonUi(PttLinkState.CONNECTED, 80, target = PttTargetUi.Named("peer", "Ada")), state.button)
        }

    @Test
    fun withNoButtonThereIsNothingToArm() =
        runTest(main) {
            assertNull(
                screen(paired = false)
                    .state
                    .first { it.loaded }
                    .button,
            )
        }

    @Test
    fun theSwitchWaitsForTheSessionAndTakesNoSecondTap() =
        runTest(main) {
            val vm = screen()
            vm.arm()
            vm.arm()
            runCurrent()
            assertEquals(1, asked)
            assertTrue(checkNotNull(vm.state.first { it.button?.arming == true }.button).run { !armed })

            armed.value = true
            val button = checkNotNull(vm.state.first { it.button?.armed == true }.button)
            assertFalse(button.arming)
        }

    @Test
    fun anArmingThatIsRefusedOrNeverTakesSaysSoAndCanBeTriedAgain() =
        runTest(main) {
            val vm = screen()
            start = PttArmStart.REFUSED
            vm.arm()
            assertEquals(PttSettingsEvent.ARM_FAILED, vm.events.first())
            start = PttArmStart.NO_BLUETOOTH
            vm.arm()
            assertEquals(PttSettingsEvent.NO_BLUETOOTH, vm.events.first())

            start = PttArmStart.STARTED
            vm.arm()
            assertEquals(PttSettingsEvent.ARM_FAILED, vm.events.first())
            assertEquals(3, asked)
            assertFalse(checkNotNull(vm.state.first { it.button?.arming == false }.button).armed)
        }

    /** Confirm, then Back at once: the button must still be gone when the screen is next opened. */
    @Test
    fun forgettingOutlivesTheScreenAndDisarmsFirst() =
        runTest(main) {
            val vm = screen()
            armed.value = true
            vm.forget()
            vm.viewModelScope.cancel()
            assertNull(store.device.first { it == null })
            assertFalse(armed.value)
            coVerify(exactly = 1) { session.disarm() }
            assertNotNull("disarmed before the button was cleared", deviceAtDisarm)
        }

    /** The session arms the button it reads: forgetting under an arming could leave a forgotten one armed. */
    @Test
    fun aButtonIsNotForgottenWhileItIsArming() =
        runTest(main) {
            val vm = screen()
            vm.arm()
            vm.forget()
            advanceTimeBy(1_000)
            coVerify(exactly = 0) { session.disarm() }
            assertTrue(store.device.first() != null)
        }

    /** A connected button is in no list, and a waiting link takes one the moment it wakes. */
    @Test
    fun choosingDisarmsFirstThenHandsTheScreenTheListOnce() =
        runTest(main) {
            val vm = screen()
            val list = mockk<IntentSender>()
            armed.value = true
            chooser.start = PttChooserStart.Ready(list)
            chooser.hold = CompletableDeferred()
            vm.choose(activity)
            vm.choose(activity)
            runCurrent()
            assertFalse("disarmed before Android looks", armed.value)
            assertEquals(1, chooser.opened)
            vm.choice(PttChoice.LOOKING)
            checkNotNull(chooser.hold).complete(Unit)
            assertSame(list, vm.lists.first())
            runCurrent()
            vm.choice(PttChoice.LOOKING)
        }

    @Test
    fun whileLookingItNeitherArmsNorForgets() =
        runTest(main) {
            val vm = screen()
            chooser.hold = CompletableDeferred()
            vm.choose(activity)
            runCurrent()
            vm.arm()
            vm.forget()
            advanceTimeBy(1_000)
            assertEquals(0, asked)
            assertNotNull(store.device.first())
        }

    @Test
    fun whatStandsInTheWayIsSaidAndCanBeTriedAgain() =
        runTest(main) {
            val vm = screen(paired = false)
            for ((start, said) in listOf(
                PttChooserStart.BluetoothOff to PttChoice.BLUETOOTH_OFF,
                PttChooserStart.LocationOff to PttChoice.LOCATION_OFF,
                PttChooserStart.NothingFound to PttChoice.NOTHING_FOUND,
                PttChooserStart.Failed to PttChoice.FAILED,
            )) {
                chooser.start = start
                vm.choose(activity)
                vm.choice(said)
            }
            assertEquals(4, chooser.opened)
        }

    @Test
    fun aScreenThatWentAwayMidSearchIsBackWhereItStarted() =
        runTest(main) {
            val vm = screen(paired = false)
            chooser.start = PttChooserStart.Cancelled
            chooser.hold = CompletableDeferred()
            vm.choose(activity)
            vm.choice(PttChoice.LOOKING)
            checkNotNull(chooser.hold).complete(Unit)
            vm.choice(PttChoice.IDLE)
        }

    /** Back from Android's settings, only the two lines that sent the user there can be out of date. */
    @Test
    fun comingBackClearsOnlyTheSwitchesLines() =
        runTest(main) {
            val vm = screen(paired = false)
            for ((start, left) in listOf(
                PttChooserStart.BluetoothOff to PttChoice.IDLE,
                PttChooserStart.LocationOff to PttChoice.IDLE,
                PttChooserStart.NothingFound to PttChoice.NOTHING_FOUND,
            )) {
                chooser.start = start
                vm.choose(activity)
                vm.state.first { it.loaded && it.choice != PttChoice.IDLE && it.choice != PttChoice.LOOKING }
                vm.onReturn()
                runCurrent()
                vm.choice(left)
            }
        }

    /** An armed button that choosing disarmed stays disarmed: the screen says why until it is armed again. */
    @Test
    fun aDisarmMadeByChoosingIsSaidUntilItIsArmedAgain() =
        runTest(main) {
            val vm = screen()
            armed.value = true
            vm.choose(activity)
            vm.state.first { it.disarmedToChoose && it.choice == PttChoice.FAILED }

            vm.arm()
            armed.value = true
            vm.state.first { it.button?.armed == true && !it.disarmedToChoose }
            armed.value = false
            assertFalse(vm.state.first { it.button?.armed == false }.disarmedToChoose)

            vm.choose(activity)
            runCurrent()
            assertFalse("it was not armed", vm.state.first { it.choice == PttChoice.FAILED }.disarmedToChoose)
        }

    @Test
    fun aNewButtonHasNothingToExplain() =
        runTest(main) {
            val vm = screen()
            armed.value = true
            vm.choose(activity)
            vm.state.first { it.disarmedToChoose }
            chooser.chosen = PttChosen.Button(PttDeviceRef("66:77:88:99:AA:BB", addressType = null, profile = "auto"))
            vm.onChosen(-1, null)
            vm.state.first { it.choice == PttChoice.IDLE && !it.disarmedToChoose }
        }

    /** Picked, then Back at once. The old button's record goes only after the new one is stored. */
    @Test
    fun aPickedButtonReplacesTheOldOneAndKeepsItsChat() =
        runTest(main) {
            val vm = screen()
            val chat = PttTarget("peer", PttTargetKind.DM)
            store.setTarget(chat)
            val picked = PttDeviceRef("66:77:88:99:AA:BB", addressType = null, profile = "auto")
            var storedAtRelease: PttDeviceRef? = null
            val released = CompletableDeferred<Unit>()
            chooser.onRelease = {
                storedAtRelease = store.device.first()
                released.complete(Unit)
            }
            chooser.chosen = PttChosen.Button(picked)
            vm.onChosen(-1, null)
            vm.viewModelScope.cancel()
            assertEquals(picked, store.device.first { it == picked })
            released.await()
            assertEquals(chat, store.target.first())
            assertEquals(listOf<PttDeviceRef?>(picked), chooser.released)
            assertEquals(picked, storedAtRelease)
        }

    @Test
    fun aClosedListChangesNothingAndAnEmptyOneSaysSo() =
        runTest(main) {
            val vm = screen()
            val before = store.device.first()
            chooser.chosen = PttChosen.NothingFound
            vm.onChosen(2, null)
            vm.choice(PttChoice.NOTHING_FOUND)
            chooser.chosen = PttChosen.Cancelled
            vm.onChosen(0, null)
            vm.choice(PttChoice.IDLE)
            chooser.chosen = PttChosen.Failed
            vm.onChosen(-1, null)
            vm.choice(PttChoice.FAILED)
            assertEquals(before, store.device.first())
            assertEquals(emptyList<PttDeviceRef?>(), chooser.released)
        }

    @Test
    fun aPhoneWithoutTheListNeverAsksForIt() =
        runTest(main) {
            chooser.supported = false
            val vm = screen(paired = false)
            vm.choose(activity)
            runCurrent()
            vm.choice(PttChoice.UNSUPPORTED)
            assertEquals(0, chooser.opened)
        }

    @Test
    fun forgettingGivesBackAndroidsRecord() =
        runTest(main) {
            val vm = screen()
            val released = CompletableDeferred<Unit>()
            chooser.onRelease = { released.complete(Unit) }
            vm.forget()
            released.await()
            assertEquals(listOf<PttDeviceRef?>(null), chooser.released)
            assertNull(store.device.first())
        }

    @Test
    fun theModeIsStoredAndTheReasonForADisarmIsShown() =
        runTest(main) {
            val vm = screen()
            lastDisarm.value = PttDisarm.STORM
            vm.setMode(PttMode.TOGGLE)
            val button = checkNotNull(vm.state.first { it.button?.mode == PttMode.TOGGLE }.button)
            assertEquals(PttDisarm.STORM, button.disarmed)
        }
}
