package app.getknit.knit.ui.ptt

import android.content.Context
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.R
import app.getknit.knit.ptt.PttDisarm
import app.getknit.knit.ptt.PttLinkState
import app.getknit.knit.ptt.PttMode
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** Settings › Push-to-talk button (GitHub #71): what it says, and what each control asks for. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PttSettingsScreenContentTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val asked = mutableListOf<String>()

    private fun render(
        button: PttButtonUi?,
        loaded: Boolean = true,
        canArm: Boolean = true,
        choice: PttChoice = PttChoice.IDLE,
        disarmedToChoose: Boolean = false,
    ) = compose.setContent {
        KnitTheme {
            PttSettingsScreenContent(
                state = PttSettingsState(loaded, button, choice, disarmedToChoose),
                canArm = canArm,
                onBack = {},
                onArm = { asked += "arm $it" },
                onForget = { asked += "forget" },
                onChoose = { asked += "button" },
                onOpenSettings = { asked += it },
                onChooseTarget = { asked += "choose" },
                onStopSendingTo = { asked += "stop $it" },
                onMode = { asked += "$it" },
            )
        }
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun nothingIsSaidBeforeTheStoreWasRead() {
        render(button = null, loaded = false)
        compose.onNodeWithTag("ptt_no_button").assertDoesNotExist()
        compose.onNodeWithTag("ptt_arm").assertDoesNotExist()
    }

    /** The one place the user learns why a silenced phone records nothing. */
    @Test
    fun withNoButtonItSaysSoAndStillExplains() {
        render(button = null)
        compose.onNodeWithTag("ptt_no_button").assertIsDisplayed()
        compose.onNodeWithTag("ptt_arm").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.ptt_settings_help_sound)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun withNoButtonOneIsChosenAndTheLineSaysHowToWakeIt() {
        render(button = null)
        compose.onNodeWithTag("ptt_choice").assertTextEquals(context.getString(R.string.ptt_settings_choose_hint))
        tap("ptt_choose")
        assertEquals(listOf("button"), asked)
    }

    @Test
    fun whileLookingNothingElseTakesATap() {
        render(PttButtonUi(), choice = PttChoice.LOOKING)
        for (tag in listOf("ptt_choose", "ptt_forget", "ptt_arm")) compose.onNodeWithTag(tag).assertIsNotEnabled()
        compose.onNodeWithTag("ptt_choice").assertTextEquals(context.getString(R.string.ptt_settings_choosing))
    }

    @Test
    fun aSwitchInTheWayIsNamedAndOpened() {
        render(button = null, choice = PttChoice.LOCATION_OFF)
        compose.onNodeWithTag("ptt_choice").assertTextEquals(context.getString(R.string.ptt_settings_choose_location_off))
        tap("ptt_choice_settings")
        assertEquals(listOf(Settings.ACTION_LOCATION_SOURCE_SETTINGS), asked)
    }

    @Test
    fun aPhoneWithoutTheListSaysSoAndOffersNothing() {
        render(button = null, choice = PttChoice.UNSUPPORTED)
        compose.onNodeWithTag("ptt_choice").assertTextEquals(context.getString(R.string.ptt_settings_choose_unsupported))
        compose.onNodeWithTag("ptt_choose").assertDoesNotExist()
    }

    /** A chosen button leaves the line out until there is something to say. */
    @Test
    fun anotherButtonCanBeChosen() {
        render(PttButtonUi())
        compose.onNodeWithTag("ptt_choice").assertDoesNotExist()
        tap("ptt_choose")
        assertEquals(listOf("button"), asked)
    }

    @Test
    fun anArmedButtonShowsItsLinkAndBatteryAndDisarms() {
        render(PttButtonUi(PttLinkState.CONNECTED, battery = 80, armed = true))
        compose.onNodeWithTag("ptt_status").assertTextEquals(context.getString(R.string.ptt_settings_connected))
        compose.onNodeWithTag("ptt_battery").assertTextEquals("Battery 80%")
        compose.onNodeWithTag("ptt_arm").assertIsOn()
        tap("ptt_arm")
        assertEquals(listOf("arm false"), asked)
    }

    /** Disarmed, the link's last state says nothing about the button now. */
    @Test
    fun aDisarmedButtonSaysWhyAndArms() {
        render(PttButtonUi(PttLinkState.FAILED, battery = 80, disarmed = PttDisarm.EXPIRED))
        compose.onNodeWithTag("ptt_status").assertTextEquals(context.getString(R.string.ptt_settings_not_armed))
        compose.onNodeWithTag("ptt_battery").assertDoesNotExist()
        compose.onNodeWithTag("ptt_disarmed").assertTextEquals(context.getString(R.string.ptt_settings_disarmed_expired))
        compose.onNodeWithTag("ptt_arm").assertIsOff()
        tap("ptt_arm")
        assertEquals(listOf("arm true"), asked)
    }

    /** Its own reason wins over an older one, and waits for the list to close: until then the switch takes no tap. */
    @Test
    fun aButtonDisarmedToChooseAnotherSaysSo() {
        render(PttButtonUi(disarmed = PttDisarm.EXPIRED), disarmedToChoose = true)
        compose.onNodeWithTag("ptt_disarmed").assertTextEquals(context.getString(R.string.ptt_settings_disarmed_choosing))
    }

    @Test
    fun whileTheListIsOpenTheDisarmIsNotExplained() {
        render(PttButtonUi(), choice = PttChoice.LOOKING, disarmedToChoose = true)
        compose.onNodeWithTag("ptt_disarmed").assertDoesNotExist()
    }

    @Test
    fun whileArmingNeitherTheSwitchNorForgetTakesATap() {
        render(PttButtonUi(arming = true, disarmed = PttDisarm.STORM))
        compose.onNodeWithTag("ptt_arm").assertIsNotEnabled()
        compose.onNodeWithTag("ptt_forget").assertIsNotEnabled()
        compose.onNodeWithTag("ptt_disarmed").assertDoesNotExist()
    }

    @Test
    fun withNoMicrophoneItCannotBeArmed() {
        render(PttButtonUi(), canArm = false)
        compose.onNodeWithTag("ptt_arm").assertIsNotEnabled()
    }

    @Test
    fun forgettingAsksFirst() {
        render(PttButtonUi())
        tap("ptt_forget")
        assertEquals(emptyList<String>(), asked)
        compose.onNodeWithTag("ptt_forget_confirm").performClick()
        assertEquals(listOf("forget"), asked)
        compose.onNodeWithTag("ptt_forget_confirm").assertDoesNotExist()
    }

    @Test
    fun theChatIsNamedChosenAndLetGo() {
        render(PttButtonUi(target = PttTargetUi.Named("dm-1", "Ada")))
        compose.onNodeWithText("Ada").performScrollTo().assertIsDisplayed()
        tap("ptt_target")
        tap("ptt_target_clear")
        compose.onNodeWithText(context.getString(R.string.ptt_settings_mode_tap)).performScrollTo().performClick()
        assertEquals(listOf("choose", "stop dm-1", "${PttMode.TOGGLE}"), asked)
    }

    @Test
    fun aChatThatIsGoneSaysSoAndLeavesNothingToLetGo() {
        render(PttButtonUi(target = PttTargetUi.Gone))
        compose.onNodeWithText(context.getString(R.string.ptt_settings_target_gone)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ptt_target_clear").assertDoesNotExist()
    }

    @Test
    fun everyStateAndReasonHasItsOwnWords() {
        // IDLE is the instant between arming and the first dial.
        assertEquals(
            PttLinkState.entries.size - 1,
            PttLinkState.entries
                .map(::statusText)
                .toSet()
                .size,
        )
        assertEquals(
            PttDisarm.entries.size,
            PttDisarm.entries
                .map(::disarmedText)
                .toSet()
                .size,
        )
    }
}
