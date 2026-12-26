package app.getknit.knit.ui.share

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ui.chatlist.ConversationRow
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * Drives the stateless `ShareTargetScreenContent` (the share-sheet destination picker). It reuses the
 * chat-list `ConversationListItem`, so each row carries the `chat_row_<id>` testTag; tapping one must
 * forward its conversation id to `onPick`.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShareTargetScreenContentTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val now = 1_700_000_000_000L

    private fun row(
        id: String,
        title: String,
        isRoom: Boolean = false,
    ) = ConversationRow(
        id = id,
        title = title,
        avatarHash = null,
        isRoom = isRoom,
        isGroup = false,
        lastPreview = "hi",
        lastMessageAt = now - 60_000L,
        unreadCount = 0,
    )

    @Test
    fun rowsRenderAndTappingOnePicksItsConversationId() {
        var picked: String? = null
        compose.setContent {
            KnitTheme {
                ShareTargetScreenContent(
                    conversations = listOf(row("nearby", "Nearby", isRoom = true), row("dm-1", "Ada")),
                    now = now,
                    onBack = {},
                    onPick = { picked = it },
                )
            }
        }

        compose.onNodeWithTag("chat_row_dm-1").assertIsDisplayed()
        compose.onNodeWithTag("chat_row_dm-1").performClick()
        assertEquals("dm-1", picked)
    }

    /** A file can go only to a DM or a group (ADR 2026-09.qq2r), so a file-only share lists no room, bridged or not. */
    @Test
    fun aFileOnlyShareListsNoRoom() {
        val rows = listOf(row("nearby", "Nearby", isRoom = true), row("meshtastic", "LongFast", isRoom = true), row("dm-1", "Ada"))
        compose.setContent {
            KnitTheme {
                ShareTargetScreenContent(conversations = rows, now = now, fileOnly = true, onBack = {}, onPick = {})
            }
        }

        compose.onNodeWithTag("chat_row_dm-1").assertIsDisplayed()
        compose.onNodeWithTag("chat_row_nearby").assertDoesNotExist()
        compose.onNodeWithTag("chat_row_meshtastic").assertDoesNotExist()
    }

    /** The push-to-talk button's picker says when there is no chat to pick; a list still loading, or a share's, says nothing. */
    @Test
    fun anEmptyListSaysSoOnlyWhenGivenTheWords() {
        val words = mutableStateOf<String?>(null)
        compose.setContent {
            KnitTheme {
                ShareTargetScreenContent(
                    conversations = listOf(row("nearby", "Nearby", isRoom = true)),
                    now = now,
                    fileOnly = true,
                    onBack = {},
                    onPick = {},
                    emptyText = words.value,
                )
            }
        }
        compose.onNodeWithTag("share_target_empty").assertDoesNotExist()
        words.value = "No chats yet"
        compose.onNodeWithTag("share_target_empty").assertTextEquals("No chats yet")
    }
}
