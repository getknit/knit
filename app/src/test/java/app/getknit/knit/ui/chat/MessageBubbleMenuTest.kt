package app.getknit.knit.ui.chat

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ui.theme.KnitTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicInteger

/**
 * The long-press menu's Translate (ADR 2026-10.t2h6), whose offer is answered after the menu opens. The menu is drawn
 * in the chat's own window by [MessageMenuHost] (ADR 2026-11.pk9u), apart from the bubble, in a list as on the screen:
 * an offer answered in the frame that layer first composes used to be lost, and Translate never showed on a phone.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageBubbleMenuTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private val row =
        ChatRow(
            id = "m1",
            body = "message 1",
            mine = false,
            senderName = "Bob",
            senderNodeId = "bob",
            avatarHash = null,
            sentAt = 1_700_000_000_001L,
            received = false,
        )

    private val translated = mutableListOf<String>()

    private val edited = mutableListOf<String>()

    private val jumpedTo = mutableListOf<String>()

    private fun bubble(
        shown: ChatRow = row,
        onEdit: ((ChatRow) -> Unit)? = null,
        list: Modifier = Modifier,
        offersTranslate: suspend (ChatRow) -> Boolean = { false },
    ) {
        compose.setContent {
            KnitTheme {
                MessageMenuHost {
                    LazyColumn(list) {
                        item {
                            MessageBubble(
                                row = shown,
                                onEdit = onEdit,
                                now = 1_700_000_000_000L,
                                showSenderName = false,
                                onImageClick = {},
                                onOpenProfile = {},
                                onReact = { _, _ -> },
                                onDelete = {},
                                onBlock = {},
                                onCopy = {},
                                onQuoteClick = { jumpedTo += it },
                                onTranslate = { translated += it.id },
                                offersTranslate = offersTranslate,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun openMenu() {
        compose.onNodeWithText("message 1").performTouchInput { longClick() }
        compose.onNodeWithTag("chat_message_menu").assertExists()
    }

    private fun translateShown() = compose.onAllNodesWithText("Translate").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun anOfferAnsweredAsTheMenuOpensShowsTranslate() {
        // Answered without suspending, as the chat's own rule is on a phone: in the frame the layer first composes.
        bubble { true }
        openMenu()

        compose.waitUntil(AWAIT_MS) { translateShown() }
        compose.onNodeWithText("Translate").performClick()

        assertEquals(listOf("m1"), translated)
        compose.onNodeWithTag("chat_message_menu").assertDoesNotExist()
    }

    @Test
    fun anOfferAnsweredLaterStillShowsTranslate() {
        val answer = CompletableDeferred<Boolean>()
        val asked = AtomicInteger()
        bubble {
            asked.incrementAndGet()
            answer.await()
        }
        openMenu()
        compose.waitUntil(AWAIT_MS) { asked.get() == 1 }
        compose.waitForIdle()
        compose.onNodeWithText("Translate").assertDoesNotExist()

        answer.complete(true)

        compose.waitUntil(AWAIT_MS) { translateShown() }
    }

    @Test
    fun aRefusedOfferShowsNoTranslate() {
        val answered = AtomicInteger()
        bubble {
            answered.incrementAndGet()
            false
        }
        openMenu()

        // The answer is in before the menu is read: otherwise its absence proves nothing.
        compose.waitUntil(AWAIT_MS) { answered.get() == 1 }
        compose.waitForIdle()
        compose.onNodeWithText("Translate").assertDoesNotExist()
        compose.onNodeWithText("Reply").assertExists()
    }

    @Test
    fun ourEditableMessageOffersEditWhichHandsTheRowOverAndClosesTheMenu() {
        // ADR 2026-12.awwd: the screen passes Edit only for a row ChatRow.editable allows.
        bubble(shown = row.copy(mine = true, editable = true), onEdit = { edited += it.id })
        openMenu()

        compose.onNodeWithText("Edit").performClick()

        assertEquals(listOf("m1"), edited)
        compose.onNodeWithTag("chat_message_menu").assertDoesNotExist()
    }

    @Test
    fun aMessageWithNoEditPassedOffersNone() {
        bubble(shown = row.copy(mine = true))
        openMenu()

        compose.onNodeWithText("Reply").assertExists()
        compose.onNodeWithText("Edit").assertDoesNotExist()
    }

    @Test
    fun anEditedMessageSaysSoBesideItsTime() {
        bubble(shown = row.copy(editedAt = 1_700_000_000_500L, editId = "e1"))

        compose.onNodeWithTag("chat_bubble_edited", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aMessageNeverEditedSaysNothing() {
        bubble()

        compose.onNodeWithTag("chat_bubble_edited", useUnmergedTree = true).assertDoesNotExist()
    }

    // A link is a clickable of its own over the words, so a press on it never reached the bubble's long press.
    @Test
    fun aLongPressOnALinkOpensTheMenuAndNotTheLink() {
        bubble(shown = row.copy(body = LINK))

        compose.onNodeWithText(SHOWN_LINK, useUnmergedTree = true).performTouchInput { longClick() }

        compose.onNodeWithTag("chat_message_menu").assertExists()
        assertNull(openedLink())
    }

    // A list stopped mid-fling takes the press before anything inside it, as the chat's noTapsUntil does (#418).
    @Test
    fun aPressTheListTookFirstOpensNoMenuOverALink() {
        var taken = 0
        val takesPresses =
            Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val pressed = awaitPointerEvent(PointerEventPass.Initial).changes.filter { it.pressed && !it.previousPressed }
                        pressed.forEach { it.consume() }
                        taken += pressed.size
                    }
                }
            }
        bubble(shown = row.copy(body = LINK), list = takesPresses)

        compose.onNodeWithText(SHOWN_LINK, useUnmergedTree = true).performTouchInput { longClick() }
        compose.waitForIdle()

        assertEquals(1, taken)
        compose.onNodeWithTag("chat_message_menu").assertDoesNotExist()
        assertNull(openedLink())
    }

    @Test
    fun aTapOnALinkStillOpensIt() {
        bubble(shown = row.copy(body = LINK))

        compose.onNodeWithText(SHOWN_LINK, useUnmergedTree = true).performTouchInput { click() }
        compose.waitForIdle()

        assertEquals(LINK, openedLink()?.dataString)
        compose.onNodeWithTag("chat_message_menu").assertDoesNotExist()
    }

    @Test
    fun aLongPressOnAQuoteOpensTheMenuAndATapStillJumps() {
        val quote = QuoteView(messageId = "q1", author = "Ann", snippet = "earlier", hasAttachment = false, state = QuoteState.Verified)
        bubble(shown = row.copy(quote = quote))

        compose.onNodeWithTag("chat_quote", useUnmergedTree = true).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("q1"), jumpedTo)

        compose.onNodeWithTag("chat_quote", useUnmergedTree = true).performTouchInput { longClick() }
        compose.onNodeWithTag("chat_message_menu").assertExists()
        assertEquals(listOf("q1"), jumpedTo)
    }

    private fun openedLink(): Intent? = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity

    private companion object {
        const val AWAIT_MS = 5_000L

        // Long enough to be drawn shortened, which leaves nothing in the bubble but the link.
        const val LINK =
            "https://example.org/a/very/long/path/that/wraps/over/several/lines/of/the/bubble/and/leaves/no/plain/words/to/press"
        const val SHOWN_LINK = "example.org/a/very/long/path/that/wraps/…\u200E"
    }
}
