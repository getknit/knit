package app.getknit.knit.ui.call

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.R
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.CallState
import app.getknit.knit.call.GroupRelayGap
import app.getknit.knit.call.TalkLink
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The group call screen's relay notice (docs/VOICE_CALLS.md C-3.15-21): where the relays reach none of the members out
 * of range, the screen says so in place of a "no radio link yet" that promises a link nobody will make, and a tap gives
 * the reason. Three members apart on a relay that carries calls only for ticket holders otherwise each saw a call that
 * seemed not to work (the #380 follow-up).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w360dp-h640dp")
class CallRelayGapNoticeTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun text(id: Int) = context.getString(id)

    private fun render(
        group: String?,
        link: TalkLink,
        gap: GroupRelayGap?,
    ) {
        compose.setContent {
            KnitTheme {
                CallScreen(
                    state =
                        CallState(
                            id = "c1",
                            peerId = group ?: "hzwyqdbj74hu6gkurmcyxomaca",
                            outgoing = true,
                            phase = CallPhase.Connected,
                            startedAt = 0,
                            connectedAt = 0,
                            walkie = true,
                            group = group,
                        ),
                    name = "Climbing",
                    avatarHash = null,
                    route = null,
                    stats = null,
                    onAnswer = {},
                    onDecline = {},
                    onHangUp = {},
                    onMute = {},
                    onRoute = {},
                    clock = { 0L },
                    link = link,
                    relayGap = gap,
                )
            }
        }
    }

    @Test
    fun withNobodyInRangeTheNoticeStandsInForNoRadioLinkAndATapGivesTheTicketReason() {
        render(GROUP, TalkLink.NONE, GroupRelayGap.LOCKED)
        compose.onNodeWithText(text(R.string.call_walkie_group_relay_gap)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.call_walkie_group_link_none)).assertDoesNotExist()

        compose.onNodeWithTag("call_relay_gap").performClick()
        compose.onNodeWithText(text(R.string.call_walkie_group_relay_locked_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.call_walkie_group_relay_locked_body)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_close)).performClick()
        compose.onNodeWithText(text(R.string.call_walkie_group_relay_locked_title)).assertDoesNotExist()
    }

    @Test
    fun withMembersInRangeTheNoticeStillShowsAndATapGivesTheNoCallsReason() {
        render(GROUP, TalkLink.DIRECT, GroupRelayGap.NO_CASTS)
        compose.onNodeWithText(text(R.string.call_walkie_group_relay_gap)).assertIsDisplayed()

        compose.onNodeWithTag("call_relay_gap").performClick()
        compose.onNodeWithText(text(R.string.call_walkie_group_relay_no_casts_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.call_walkie_group_relay_locked_title)).assertDoesNotExist()
    }

    @Test
    fun withAWayThroughOtherPhonesBothNoticesShow() {
        render(GROUP, TalkLink.MESH, GroupRelayGap.LOCKED)
        compose.onNodeWithTag("call_relay_gap").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.call_walkie_group_link_mesh)).assertIsDisplayed()
    }

    @Test
    fun withNoGapTheGroupKeepsItsNoRadioLinkNotice() {
        render(GROUP, TalkLink.NONE, gap = null)
        compose.onNodeWithText(text(R.string.call_walkie_group_link_none)).assertIsDisplayed()
        compose.onNodeWithTag("call_relay_gap").assertDoesNotExist()
    }

    @Test
    fun aOneToOneCallNeverShowsIt() {
        render(group = null, TalkLink.NONE, GroupRelayGap.LOCKED)
        compose.onNodeWithTag("call_relay_gap").assertDoesNotExist()
    }

    private companion object {
        const val GROUP = "g-00112233445566778899aabb"
    }
}
