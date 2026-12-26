package app.getknit.knit.ui.ptt

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind
import app.getknit.knit.ptt.PttArmStart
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
            appScope = backgroundScope,
        )
    }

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
