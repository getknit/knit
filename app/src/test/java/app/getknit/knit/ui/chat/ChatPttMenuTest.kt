package app.getknit.knit.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ptt.PttOffer
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** GitHub #71: a chat's own way to take the push-to-talk button's voice notes, and to let them go. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatPttMenuTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val offer = mutableStateOf(PttOffer.NONE)
    private val asks = mutableListOf<Boolean>()

    private fun show() {
        compose.setContent {
            KnitTheme {
                ChatScreenContent(
                    chatSettled = true,
                    conversationId = "bob",
                    state = ChatUiState(isRoom = false, myNodeId = "me"),
                    inputState = TextFieldState(""),
                    pendingAttachment = null,
                    replyingTo = null,
                    now = 1_700_000_060_000L,
                    onBack = {},
                    onOpenProfile = {},
                    onOpenGroupDetails = {},
                    onSend = {},
                    onAttachClick = {},
                    onClearAttachment = {},
                    onReceiveImage = {},
                    onTyping = {},
                    onMentionAdded = {},
                    onStartReply = {},
                    onCancelReply = {},
                    onReact = { _, _ -> },
                    onDeleteMessage = {},
                    onBlock = {},
                    onUnblock = {},
                    onCopy = {},
                    onSaveAttachment = { _, _, _ -> },
                    pttOffer = offer.value,
                    onPttTarget = { asks += it },
                )
            }
        }
    }

    private fun openMenu() = compose.onNodeWithContentDescription("More options").performClick()

    @Test
    fun theOverflowTakesTheButtonAndLetsItGo() {
        show()
        offer.value = PttOffer.USE
        openMenu()
        compose.onNodeWithText("Use for push-to-talk button").performClick()
        assertEquals(listOf(true), asks)

        offer.value = PttOffer.IN_USE
        openMenu()
        compose.onNodeWithText("Stop using for push-to-talk button").performClick()
        assertEquals(listOf(true, false), asks)
    }

    @Test
    fun withNoButtonTheOverflowSaysNothingOfOne() {
        show()
        openMenu()
        compose.onNodeWithTag("chat_search").assertIsDisplayed()
        compose.onNodeWithTag("chat_ptt_target").assertDoesNotExist()
    }
}
