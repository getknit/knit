package app.getknit.knit.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.call.LiveGroupCall
import app.getknit.knit.data.message.CallRecord
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * A call's record draws in its thread as a line with its outcome, never as a bubble of its JSON body
 * (docs/VOICE_CALLS.md §3.12). Its own class rather than more of `ChatScreenContentTest`, which is at detekt's size
 * ceiling.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatCallLineTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private fun callRow(
        record: CallRecord,
        people: Map<String, String> = emptyMap(),
    ) = ChatRow(
        id = CallRecord.rowId(record.id),
        body = record.encode(),
        mine = record.outgoing,
        senderName = "Bob",
        senderNodeId = if (record.outgoing) "me" else "bob",
        kind = MessageEntity.KIND_CALL,
        avatarHash = null,
        sentAt = 1_700_000_000_001L,
        received = true,
        call = record,
        callPeople = people,
    )

    private fun draw(
        conversationId: String,
        state: ChatUiState,
        groupCall: LiveGroupCall? = null,
        onOpenGroupCall: () -> Unit = {},
    ) {
        compose.setContent {
            KnitTheme {
                ChatScreenContent(
                    chatSettled = true,
                    conversationId = conversationId,
                    state = state,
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
                    groupCall = groupCall,
                    onOpenGroupCall = onOpenGroupCall,
                )
            }
        }
    }

    @Test
    fun aCallsRecordIsALineWithItsOutcomeNotABubble() {
        val rows =
            listOf(
                callRow(CallRecord(id = "c1", outgoing = true, connectedAt = 0L, endedAt = 222_000L)),
                callRow(CallRecord(id = "c2", outgoing = false, missed = true)),
                callRow(CallRecord(id = "c3", outgoing = true, reason = CallPayload.REASON_NO_ROUTE, connectedAt = 0L, endedAt = 95_000L)),
            )
        draw("bob", ChatUiState(myNodeId = "me", rows = rows))

        compose.onNodeWithText("Outgoing call · 3:42 · ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Missed call · ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Call dropped · 1:35 · ", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("\"id\"", substring = true).assertCountEquals(0)
    }

    private val people = mapOf("alex" to "Alex", "emma" to "Emma Jean")

    private fun groupRecord(
        id: String,
        ended: Boolean,
        joinedMs: Long?,
    ) = CallRecord(
        id = id,
        outgoing = true,
        walkie = true,
        group = true,
        connectedAt = 0L,
        endedAt = if (ended) 252_000L else null,
        participants = listOf("alex", "emma", "me"),
        joinedMs = joinedMs,
    )

    /**
     * ADR 2026-11.ry36's amendment of 2026-12-01: a group call is a card where it began. While on, the card whose row the
     * call names shows who is in it and Join; an older card of the group, ended, shows its history and no button.
     */
    @Test
    fun aGroupCallIsACardWithJoinWhileOnAndItsHistoryAfter() {
        val rows =
            listOf(
                callRow(groupRecord("old", ended = true, joinedMs = null), people),
                callRow(groupRecord("now", ended = false, joinedMs = null), people),
            )
        val live = LiveGroupCall("g-1", CallRecord.rowId("now"), setOf("alex"), joined = false)
        draw("g-1", ChatUiState(myNodeId = "me", rows = rows, isGroup = true, canMeshCall = true), groupCall = live)

        compose.onNodeWithTag("chat_group_call_live").assertIsDisplayed()
        compose.onNodeWithText("On now").assertIsDisplayed()
        compose.onNodeWithText("Alex").assertIsDisplayed()
        compose.onNodeWithTag("chat_group_call_join").assertExists()
        compose.onNodeWithText("Join").assertExists()
        // The ended one: how long, who was in it, and that this phone was not.
        compose.onNodeWithTag("chat_group_call_ended").assertIsDisplayed()
        compose.onNodeWithText("4:12 · ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Alex and Emma Jean").assertIsDisplayed()
        compose.onNodeWithText("You weren't in it").assertIsDisplayed()
        compose.onAllNodesWithText("Mesh call · 2 in it").assertCountEquals(0)
    }

    @Test
    fun aCallThisPhoneIsInOffersOpen() {
        var opened = 0
        val inIt = LiveGroupCall("g-1", CallRecord.rowId("c"), setOf("alex", "me"), joined = true)
        draw(
            "g-1",
            ChatUiState(myNodeId = "me", rows = listOf(callRow(groupRecord("c", false, 0L), people)), isGroup = true, canMeshCall = true),
            groupCall = inIt,
            onOpenGroupCall = { opened++ },
        )
        compose.onNodeWithText("You're in this call").assertIsDisplayed()
        compose.onNodeWithTag("chat_group_call_open").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun aCallThisPhoneLeftOffersRejoinAndAnEndedOneItWasInSaysForHowLong() {
        val left = LiveGroupCall("g-1", CallRecord.rowId("c"), setOf("alex"), joined = false)
        val rows = listOf(callRow(groupRecord("c", false, 60_000L), people), callRow(groupRecord("d", true, 190_000L), people))
        draw("g-1", ChatUiState(myNodeId = "me", rows = rows, isGroup = true, canMeshCall = true), groupCall = left)
        compose.onNodeWithText("On now · you left").assertIsDisplayed()
        compose.onNodeWithText("Rejoin").assertExists()
        compose.onNodeWithText("You were in it for 3:10").assertIsDisplayed()
    }
}
