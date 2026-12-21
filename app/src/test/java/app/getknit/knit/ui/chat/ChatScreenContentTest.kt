package app.getknit.knit.ui.chat

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.R
import app.getknit.knit.TextLimits
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.draft.Draft
import app.getknit.knit.data.emoji.EmojiCatalogLoader
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.GroupFace
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.TransferPhase
import app.getknit.knit.data.sticker.HeldStickerPack
import app.getknit.knit.data.sticker.PackStickerItem
import app.getknit.knit.data.sticker.Sticker
import app.getknit.knit.location.GeoPoint
import app.getknit.knit.location.LocationFix
import app.getknit.knit.location.LocationPrecision
import app.getknit.knit.mesh.protocol.BodyStyle
import app.getknit.knit.mesh.protocol.LinkCard
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.VideoInfo
import app.getknit.knit.notifications.MuteFor
import app.getknit.knit.translate.TranslateLang
import app.getknit.knit.ui.theme.KnitTheme
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowToast
import java.time.Duration

/**
 * Drives the stateless `ChatScreenContent` — the send/attach button-mode switch, the long-press that
 * opens the camera, and the reply banner.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("LargeClass") // one screen's whole content contract over one shared content() harness, as ChatViewModelTest
class ChatScreenContentTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private var sends = 0
    private var attaches = 0
    private var cameras = 0
    private var cancelledReply = 0
    private var cancelledEdits = 0
    private var files = 0
    private var voiceStarts = 0
    private var clearedLocations = 0
    private var locationClicks = 0
    private var searches = 0
    private var mediaOpens = 0
    private val mutePicks = mutableListOf<MuteFor>()
    private var unmutes = 0
    private var accepts = 0
    private var consentsAccepted = 0
    private var longVideoSends = 0
    private var longVideoDismissals = 0
    private val downloads = mutableListOf<String>()

    private fun content(
        input: String,
        // Held by a test that needs to read back what the field kept of its keystrokes.
        inputState: TextFieldState = TextFieldState(input),
        replyingTo: ReplyRef? = null,
        editing: EditingMessage? = null,
        state: ChatUiState = ChatUiState(isRoom = true, myNodeId = "me"),
        pendingAttachment: AttachmentStore.Ingested? = null,
        linkPreviewLoading: Boolean = false,
        stagedLocation: ChatViewModel.StagedLocation? = null,
        onDraftChanged: (Draft) -> Unit = {},
        showTransferConsent: TransferConsent? = null,
        longVideoMs: Long? = null,
        onLoadOlder: () -> Unit = {},
        // A search hit to open the thread on, and the reveal it asks for when the window has not reached it.
        jumpToMessageId: String? = null,
        onRevealMessage: (String) -> Unit = {},
        // A hit handed back by the thread's own scoped search, read inside the composition so a test can hand one
        // over a running screen, and the clear it is answered with.
        handedJumpId: (() -> String?)? = null,
        onHandedJumpConsumed: () -> Unit = {},
        // Read inside the composition, so a test can swap the state under a running screen (the rows landing).
        liveState: (() -> ChatUiState)? = null,
        onOpenMessageDetails: (String) -> Unit = {},
        mutedUntil: Long? = null,
        canMute: Boolean = false,
        stickers: StickerUi? = null,
        // Read inside the composition, so a test can settle a chat that is already on screen.
        chatSettled: () -> Boolean = { true },
    ): @androidx.compose.runtime.Composable () -> Unit =
        {
            KnitTheme {
                ChatScreenContent(
                    conversationId = Conversations.NEARBY,
                    state = liveState?.invoke() ?: state,
                    chatSettled = chatSettled(),
                    inputState = inputState,
                    pendingAttachment = pendingAttachment,
                    stagedLocation = stagedLocation,
                    onClearLocation = { clearedLocations++ },
                    onLocationClick = { locationClicks++ },
                    linkPreviewLoading = linkPreviewLoading,
                    onDraftChanged = onDraftChanged,
                    replyingTo = replyingTo,
                    now = 1_700_000_000_000L,
                    onBack = {},
                    onOpenProfile = {},
                    onOpenGroupDetails = {},
                    onOpenMessageDetails = onOpenMessageDetails,
                    onSend = { sends++ },
                    onAttachClick = { attaches++ },
                    onCameraClick = { cameras++ },
                    onFileClick = { files++ },
                    onStartVoice = { voiceStarts++ },
                    onAcceptTransfer = { accepts++ },
                    showTransferConsent = showTransferConsent,
                    onAcceptTransferConsent = { consentsAccepted++ },
                    longVideoMs = longVideoMs,
                    onSendLongVideo = { longVideoSends++ },
                    onDismissLongVideo = { longVideoDismissals++ },
                    onClearAttachment = {},
                    onReceiveImage = {},
                    onTyping = {},
                    onMentionAdded = {},
                    onStartReply = {},
                    onCancelReply = { cancelledReply++ },
                    editing = editing,
                    onCancelEdit = { cancelledEdits++ },
                    onReact = { _, _ -> },
                    onDeleteMessage = {},
                    onBlock = {},
                    onUnblock = {},
                    onCopy = {},
                    onSaveAttachment = { _, _, _ -> },
                    onDownloadAttachment = { downloads += it },
                    onLoadOlder = onLoadOlder,
                    jumpToMessageId = jumpToMessageId,
                    onRevealMessage = onRevealMessage,
                    handedJumpId = handedJumpId?.invoke(),
                    onHandedJumpConsumed = onHandedJumpConsumed,
                    onSearch = { searches++ },
                    onOpenMedia = { mediaOpens++ },
                    mutedUntil = mutedUntil,
                    canMute = canMute,
                    onMute = { mutePicks += it },
                    onUnmute = { unmutes++ },
                    stickers = stickers,
                )
            }
        }

    private fun transferRow(view: TransferView) =
        ChatRow(
            id = "xfer:${view.id}",
            body = "",
            mine = view.outgoing,
            senderName = "Bob",
            senderNodeId = "bob",
            kind = MessageEntity.KIND_FILE_TRANSFER,
            avatarHash = null,
            sentAt = 1_700_000_000_001L,
            received = true,
            transfer = view,
        )

    private fun transferView(
        phase: TransferPhase,
        id: String = "t1",
        name: String = "clip.mp4",
        mime: String? = "video/mp4",
        savedUri: String? = null,
    ) = TransferView(
        id,
        outgoing = false,
        name = name,
        size = 2_000L,
        mime = mime,
        phase = phase,
        bytes = 0L,
        savedUri = savedUri,
        reason = null,
        interrupted = false,
    )

    @Test
    fun anIncomingTransferOfferDrawsItsAnswersAndAcceptAnswers() {
        compose.setContent(
            content(input = "", state = ChatUiState(myNodeId = "me", rows = listOf(transferRow(transferView(TransferPhase.Offered))))),
        )

        compose.onNodeWithTag("transfer_decline").assertIsDisplayed()
        compose.onNodeWithTag("transfer_accept").performClick()
        assertEquals(1, accepts)
    }

    @Test
    fun aReceivedFileOffersOpenButAnAppPackageDoesNot() {
        val rows =
            listOf(
                transferRow(transferView(TransferPhase.Done, savedUri = "content://media/1")),
                transferRow(
                    transferView(
                        TransferPhase.Done,
                        id = "t2",
                        name = "Knit.apk",
                        mime = "application/vnd.android.package-archive",
                        savedUri = "content://media/2",
                    ),
                ),
            )
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me", rows = rows)))

        compose.onAllNodesWithTag("transfer_card").assertCountEquals(2)
        compose.onAllNodesWithTag("transfer_open").assertCountEquals(1)
        compose.onAllNodesWithTag("transfer_accept").assertCountEquals(0)
    }

    /**
     * The disclosure reaches the screen, takes its receiving-end wording, and its button answers.
     *
     * Matched by text rather than by tag: a `ModalBottomSheet` composes in its own window, which is also why
     * `uiautomator` cannot see the tag either. The scroll to the button is as much the point as the click —
     * Robolectric's default screen is 320×470, shorter than this sheet's copy, which is exactly the phone on
     * which an unscrollable sheet would strand its own Continue button.
     */
    @Test
    fun theDirectTransferDisclosureTakesItsReceivingWordingAndItsButtonAnswers() {
        compose.setContent(
            content(input = "", showTransferConsent = TransferConsent(incoming = true, transferId = "t1")),
        )

        compose.onNodeWithText("Receive this file?").assertIsDisplayed()
        compose.onNodeWithText("How it works").assertIsDisplayed()
        // The sender's half of the sheet stays out of a receiver's copy.
        compose.onNodeWithText("Send a file directly?").assertDoesNotExist()
        compose
            .onNodeWithText("Knit does not scan files for harmful content", substring = true)
            .performScrollTo()
            .assertIsDisplayed()

        compose.onNodeWithText("Continue").performScrollTo().performClick()
        assertEquals(1, consentsAccepted)
    }

    /**
     * A picked video past 61 s asks before it is encoded (ADR 2026-10.hmfe's 2026-10-31 amendment): the question
     * names the clip's own length, and each answer reaches the ViewModel. Matched by text, since a dialog composes in
     * its own window.
     */
    @Test
    fun aLongVideoAsksWithItsLengthAndBothAnswersReachTheViewModel() {
        compose.setContent(content(input = "", longVideoMs = 134_400L))

        compose.onNodeWithText("Send the first 61 seconds?").assertIsDisplayed()
        compose.onNodeWithText("This video is 2:14 long", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Send").performClick()
        assertEquals(1, longVideoSends)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(1, longVideoDismissals)
    }

    /**
     * A staged portrait clip is no narrower than a staged photo's 72dp square, and its length fits on one line. At the
     * clip's own 9:16 the tile was 40dp wide: the ✕ covered most of it and "1:01" wrapped onto two lines.
     */
    @Test
    fun aStagedPortraitVideoIsWideEnoughForItsLengthOnOneLine() {
        val video = VideoInfo(durationMs = 61_000L, width = 480, height = 854, poster = ByteArray(0))
        val staged = AttachmentStore.Ingested(hash = "v1", mime = "video/mp4", name = "video.mp4", video = video)
        compose.setContent(content(input = "", pendingAttachment = staged))

        compose.onNodeWithTag("chat_staged_video").assertWidthIsAtLeast(72.dp)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("1:01").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { val _ = it(layouts) }
        // The clock's one-line width against the room the badge gives it: past it, "1:01" wraps or is cut off.
        val clock = layouts.single()
        assertTrue(
            "1:01 needs ${clock.multiParagraph.intrinsics.maxIntrinsicWidth} px, has ${clock.layoutInput.constraints.maxWidth}",
            clock.multiParagraph.intrinsics.maxIntrinsicWidth <= clock.layoutInput.constraints.maxWidth,
        )
    }

    /** A thread of [count] rows, newest last, in the oldest-first shape the ViewModel emits. */
    private fun rows(count: Int) =
        (1..count).map { i ->
            ChatRow(
                id = "m$i",
                body = "message $i",
                mine = false,
                senderName = "Bob",
                senderNodeId = "bob",
                avatarHash = null,
                sentAt = 1_700_000_000_000L + i,
                received = false,
            )
        }

    // The keyboard closed because each of these opened a window of its own, which takes the focus: the claim these
    // pin is one root while they are open (Robolectric moves no focus between windows, so a focus check alone would
    // pass on the old code; it guards only against a layer that takes Compose focus itself).

    @Test
    fun theLongPressMenuDrawsInTheScreensOwnWindow() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(2))))
        compose.onNodeWithTag("chat_input").requestFocus()

        compose.onNodeWithText("message 2").performTouchInput { longClick() }

        compose.onNodeWithTag("chat_message_menu").assertExists()
        compose.onAllNodes(isRoot()).assertCountEquals(1)
        // The thread behind the menu is hidden from TalkBack, which hears the menu's pane title instead.
        compose.onNodeWithText("message 1").assertDoesNotExist()
        compose.onNode(hasPaneTitle("Message options")).assertExists()

        // A tap off the menu closes it: the top corner, shown first to be outside it.
        val menu = compose.onNodeWithTag("chat_message_menu").getUnclippedBoundsInRoot()
        assertFalse("the menu covers the tap point", menu.left <= 1.dp && menu.top <= 1.dp)
        compose.onRoot().performTouchInput { click(Offset(1f, 1f)) }
        compose.onNodeWithTag("chat_message_menu").assertDoesNotExist()
        compose.onNodeWithText("message 1").assertExists()
        compose.onNodeWithTag("chat_input").assertIsFocused()
    }

    @Test
    fun aTapOnTheMenusOwnPaddingDoesNotCloseIt() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(1))))
        compose.onNodeWithText("message 1").performTouchInput { longClick() }

        // Just inside the menu's top edge, past the rounded corner, over no control: the gap above the emoji row.
        compose.onNodeWithTag("chat_message_menu").performTouchInput { click(Offset(centerX, 1f)) }

        compose.onNodeWithTag("chat_message_menu").assertExists()
    }

    @Test
    fun aTapOnAMenuItemDoesWhatItSays() {
        var details = 0
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(1)),
                onOpenMessageDetails = { details++ },
            ),
        )

        compose.onNodeWithText("message 1").performTouchInput { longClick() }
        compose.onNodeWithText("Message info").performClick()

        assertEquals(1, details)
        compose.onNodeWithTag("chat_message_menu").assertDoesNotExist()
    }

    @Test
    fun theDeleteConfirmationDrawsInTheScreensOwnWindow() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(2))))
        compose.onNodeWithTag("chat_input").requestFocus()

        compose.onNodeWithText("message 2").performTouchInput { longClick() }
        compose.onNodeWithText("Delete message").performClick()

        compose.onNodeWithText("Delete message?").assertExists()
        compose.onAllNodes(isRoot()).assertCountEquals(1)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Delete message?").assertDoesNotExist()
        compose.onNodeWithTag("chat_input").assertIsFocused()
    }

    @Test
    fun theMoreReactionsSheetDrawsInTheScreensOwnWindow() {
        val loader = EmojiCatalogLoader(open = { "😀\t0\t0\tgrinning face\n".byteInputStream() }, canRender = { true })
        val inner = content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(1)))
        compose.setContent {
            KoinIsolatedContext(context = koinApplication { modules(module { single { loader } }) }) { inner() }
        }

        compose.onNodeWithText("message 1").performTouchInput { longClick() }
        compose.onNodeWithTag("chat_react_more").performClick()

        compose.onNodeWithTag("emoji_sheet").assertExists()
        compose.onAllNodes(isRoot()).assertCountEquals(1)
    }

    @Test
    fun anInWindowSheetClosesOnATapAboveItButNotOnItsOwnBody() {
        var open by mutableStateOf(true)
        compose.setContent {
            KnitTheme {
                MessageMenuHost {
                    if (open) {
                        InWindowSheet(paneTitle = "sheet", onDismiss = { open = false }, modifier = Modifier.testTag("sheet")) {
                            Text("sheet body", Modifier.padding(64.dp))
                        }
                    }
                }
            }
        }

        compose.onNodeWithTag("sheet").assertExists()
        compose.onAllNodes(isRoot()).assertCountEquals(1)
        compose.onNodeWithText("sheet body").performClick()
        compose.onNodeWithTag("sheet").assertExists()
        compose.onRoot().performTouchInput { click(Offset(1f, 1f)) }
        compose.onNodeWithTag("sheet").assertDoesNotExist()
    }

    @Test
    fun aThreadWithMoreHistorySaysSoAboveItsOldestMessage() {
        compose.setContent(
            content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(3), hasOlder = true)),
        )

        compose.onNodeWithText("Loading earlier messages…").assertExists()
    }

    @Test
    fun aFullyLoadedThreadSaysNothingAboveItsOldestMessage() {
        compose.setContent(
            content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(3), hasOlder = false)),
        )

        compose.onNodeWithText("Loading earlier messages…").assertDoesNotExist()
    }

    @Test
    fun scrollingBackToTheOldestLoadedMessageAsksForAnotherPage() {
        var pages = 0
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(60), hasOlder = true),
                onLoadOlder = { pages++ },
            ),
        )
        // The thread opens resting on the newest message, so nothing has been asked for yet.
        assertEquals(0, pages)

        // The list is reversed, so its last index is the oldest row — the visual top.
        compose.onNodeWithTag("chat_thread").performScrollToIndex(59)
        compose.waitForIdle()

        assertTrue("reaching the oldest loaded message reads more history", pages > 0)
    }

    /** A search hit inside the first window: revealed (a no-op there) and scrolled into view. */
    @Test
    fun aSearchHitInsideTheWindowIsScrolledIntoView() {
        val revealed = mutableListOf<String>()
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(60), hasOlder = true),
                jumpToMessageId = "m5",
                onRevealMessage = { revealed += it },
            ),
        )
        compose.waitForIdle()

        assertEquals(listOf("m5"), revealed)
        compose.onNodeWithText("message 5").assertIsDisplayed()
    }

    /** A hit older than the window: the reveal widens it, and the scroll waits for the rows to arrive. */
    @Test
    fun aSearchHitBeyondTheWindowWaitsForTheRowsToReachIt() {
        val revealed = mutableListOf<String>()
        var live by mutableStateOf(ChatUiState(isRoom = true, myNodeId = "me", rows = rows(3), hasOlder = true))
        compose.setContent(
            content(
                input = "",
                jumpToMessageId = "m40",
                onRevealMessage = { revealed += it },
                liveState = { live },
            ),
        )
        compose.waitForIdle()
        assertEquals(listOf("m40"), revealed)
        compose.onNodeWithText("message 40").assertDoesNotExist()

        live = live.copy(rows = rows(60))
        compose.waitForIdle()

        compose.onNodeWithText("message 40").assertIsDisplayed()
        assertEquals("revealed once, not again when the rows land", listOf("m40"), revealed)
    }

    /** The seed state has no rows and no history; a hit asked for then must outlive it. */
    @Test
    fun aSearchHitRequestedWhileLoadingSurvivesUntilTheRowsLand() {
        val revealed = mutableListOf<String>()
        var live by mutableStateOf(ChatUiState(isRoom = true, myNodeId = "me", isLoading = true))
        compose.setContent(
            content(input = "", jumpToMessageId = "m5", onRevealMessage = { revealed += it }, liveState = { live }),
        )
        compose.waitForIdle()

        live = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(60), hasOlder = false)
        compose.waitForIdle()

        assertEquals(listOf("m5"), revealed)
        compose.onNodeWithText("message 5").assertIsDisplayed()
    }

    /**
     * A hit handed back by this thread's own search (ADR 2026-10.4cyt) is cleared as it is taken, so the same message
     * found a second time jumps again — the route argument's once-per-value guard would refuse it.
     */
    @Test
    fun aHandedBackHitJumpsEachTimeItIsHanded() {
        val revealed = mutableListOf<String>()
        var handed by mutableStateOf<String?>(null)
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(60), hasOlder = true),
                onRevealMessage = { revealed += it },
                handedJumpId = { handed },
                onHandedJumpConsumed = { handed = null },
            ),
        )
        compose.waitForIdle()
        assertTrue(revealed.isEmpty())

        handed = "m5"
        compose.waitForIdle()
        assertNull("consumed as it was taken", handed)
        compose.onNodeWithText("message 5").assertIsDisplayed()

        // Back down at the newest, so the second hand-over has to scroll again rather than find it on screen.
        compose.onNodeWithTag("chat_thread").performScrollToIndex(0)
        compose.onNodeWithText("message 5").assertDoesNotExist()

        handed = "m5"
        compose.waitForIdle()
        assertEquals(listOf("m5", "m5"), revealed)
        assertNull(handed)
        compose.onNodeWithText("message 5").assertIsDisplayed()
    }

    /** A hit the fully loaded thread does not hold — retention trimmed it — opens the thread at its newest. */
    @Test
    fun aSearchHitAbsentFromAFullyLoadedThreadIsDropped() {
        val revealed = mutableListOf<String>()
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(3), hasOlder = false),
                jumpToMessageId = "m99",
                onRevealMessage = { revealed += it },
            ),
        )
        compose.waitForIdle()

        assertEquals(listOf("m99"), revealed)
        compose.onNodeWithText("message 3").assertIsDisplayed()
    }

    @Test
    fun sendButtonSendsWhenTheInputIsNotEmpty() {
        compose.setContent(content(input = "hello"))

        compose.onNodeWithTag("chat_send").performClick()

        assertEquals(1, sends)
        assertEquals(0, attaches)
    }

    /**
     * Enter breaks the line and never sends: the soft keyboard is asked for a plain Enter rather than a Send
     * action, and a hardware Enter lands in the draft. Ctrl+Enter is the keyboard's send, and it must not
     * leave a newline behind in the draft on its way out.
     */
    @Test
    fun enterStartsANewLineAndCtrlEnterSends() {
        val state = TextFieldState("hello")
        compose.setContent(content(input = "hello", inputState = state))

        compose.onNodeWithTag("chat_input").assert(hasImeAction(ImeAction.Default))
        compose.onNodeWithTag("chat_input").requestFocus()
        compose.onNodeWithTag("chat_input").performKeyInput { pressKey(Key.Enter) }

        assertEquals("hello\n", state.text.toString())
        assertEquals(0, sends)

        compose.onNodeWithTag("chat_input").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }

        assertEquals(1, sends)
        assertEquals("hello\n", state.text.toString())
    }

    /**
     * The cap refuses a paste whole, so the toast is the only sign anything happened. Filling the field to the
     * cap exactly is not a refusal, and a held key waits out the toast on screen instead of queueing more.
     */
    @Test
    fun aPastePastTheCapIsRefusedOutLoud() {
        val state = TextFieldState("")
        compose.setContent(content(input = "", inputState = state))
        val input = compose.onNodeWithTag("chat_input")

        input.performTextInput("x".repeat(TextLimits.MESSAGE))
        assertEquals(TextLimits.MESSAGE, state.text.length)
        assertEquals(0, ShadowToast.shownToastCount())

        input.performTextInput("y")
        assertEquals("x".repeat(TextLimits.MESSAGE), state.text.toString())
        assertEquals(1, ShadowToast.shownToastCount())
        val limit = TextLimits.MESSAGE
        assertEquals(
            ApplicationProvider
                .getApplicationContext<Context>()
                .resources
                .getQuantityString(R.plurals.chat_message_too_long, limit, limit),
            ShadowToast.getTextOfLatestToast(),
        )

        input.performTextInput("y")
        assertEquals(1, ShadowToast.shownToastCount())

        ShadowSystemClock.advanceBy(Duration.ofMillis(3_500))
        input.performTextInput("y")
        assertEquals(2, ShadowToast.shownToastCount())
    }

    /**
     * Shared text or a translation can land past the cap. The field must stay editable, or the only way out is
     * clearing it; only an edit that makes the draft longer is refused. The deletions come first, because the
     * toast's throttle would hide a false refusal that followed a real one.
     */
    @Test
    fun aDraftOverTheCapCanBeCutDownButNotGrown() {
        val limit = TextLimits.MESSAGE
        val over = "x".repeat(limit + 500)
        val state = TextFieldState(over)
        compose.setContent(content(input = over, inputState = state))
        val input = compose.onNodeWithTag("chat_input")
        val counter = compose.onNodeWithTag("chat_message_length", useUnmergedTree = true)

        counter.assertTextEquals("${limit + 500}/$limit")

        input.performTextInputSelection(TextRange(3))
        assertEquals(TextRange(3), state.selection)

        val shorter = "x".repeat(limit + 100)
        input.performTextReplacement(shorter)
        assertEquals(shorter, state.text.toString())
        counter.assertTextEquals("${limit + 100}/$limit")
        assertEquals("a deletion is not a refusal", 0, ShadowToast.shownToastCount())

        val sameLength = "z".repeat(limit + 100)
        input.performTextReplacement(sameLength)
        assertEquals(sameLength, state.text.toString())
        assertEquals("an edit of the same length is not a refusal", 0, ShadowToast.shownToastCount())

        input.performTextInput("y")
        assertEquals(sameLength, state.text.toString())
        assertEquals(1, ShadowToast.shownToastCount())

        // The send trims before it measures, so a draft over only by a trailing space shows no counter.
        input.performTextReplacement("x".repeat(limit) + " ")
        assertEquals(limit + 1, state.text.length)
        counter.assertDoesNotExist()
    }

    @Test
    fun sendButtonBecomesAttachWhenTheInputIsEmpty() {
        compose.setContent(content(input = ""))

        compose.onNodeWithTag("chat_send").performClick()

        assertEquals(0, sends)
        assertEquals(1, attaches)
    }

    /** The second tap of a double tap on whatever opened the chat lands here, with the draft already back (#418). */
    @Test
    fun aDraftIsNotSentByATapBeforeTheChatHasSettled() {
        var settled by mutableStateOf(false)
        compose.setContent(content(input = "half a thought", chatSettled = { settled }))

        compose.onNodeWithTag("chat_send").performClick()
        assertEquals(0, sends)

        settled = true
        compose.onNodeWithTag("chat_send").performClick()
        assertEquals(1, sends)
    }

    @Test
    fun noPickerOrCameraOpensBeforeTheChatHasSettled() {
        var settled by mutableStateOf(false)
        val dm = ChatUiState(isRoom = false, myNodeId = "me", canSendFile = true)
        compose.setContent(content(input = "", state = dm, chatSettled = { settled }))

        fun pressEach() {
            compose.onNodeWithTag("chat_send").performClick()
            compose.onNodeWithTag("chat_send").performTouchInput { longClick() }
            compose.onNodeWithTag("chat_attach_file").performClick()
        }

        pressEach()
        assertEquals(listOf(0, 0, 0), listOf(attaches, cameras, files))

        settled = true
        pressEach()
        assertEquals(listOf(1, 1, 1), listOf(attaches, cameras, files))
    }

    /** The mic acts on the finger coming down, so a stray tap is enough to open the microphone. */
    @Test
    fun theMicStartsNoRecordingBeforeTheChatHasSettled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_MICROPHONE, true)
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        var settled by mutableStateOf(false)
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me"), chatSettled = { settled }))

        compose.onNodeWithTag("chat_voice_record").performTouchInput { click() }
        assertEquals(0, voiceStarts)

        settled = true
        compose.onNodeWithTag("chat_voice_record").performTouchInput { click() }
        assertEquals(1, voiceStarts)
    }

    /** A card's buttons act at once, with nothing asked first, so they wait too. */
    @Test
    fun aCardInTheThreadTakesNoTapBeforeTheChatHasSettled() {
        var settled by mutableStateOf(false)
        val offer = ChatUiState(myNodeId = "me", rows = listOf(transferRow(transferView(TransferPhase.Offered))))
        compose.setContent(content(input = "", state = offer, chatSettled = { settled }))

        compose.onNodeWithTag("transfer_accept").performClick()
        assertEquals(0, accepts)

        settled = true
        compose.onNodeWithTag("transfer_accept").performClick()
        assertEquals(1, accepts)
    }

    @Test
    fun theThreadScrollsAndTheFieldTakesFocusBeforeTheChatHasSettled() {
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me", rows = rows(60)), chatSettled = { false }))
        compose.onNodeWithText("message 60").assertIsDisplayed()

        compose.onNodeWithTag("chat_thread").performTouchInput { swipeDown() }
        compose.onNodeWithText("message 60").assertDoesNotExist()

        compose.onNodeWithTag("chat_input").performClick()
        compose.onNodeWithTag("chat_input").assertIsFocused()
    }

    /** Someone who scrolls at once still has their finger down when the chat settles. */
    @Test
    fun aScrollUnderWayWhenTheChatSettlesGoesOn() {
        var settled by mutableStateOf(false)
        val state = ChatUiState(myNodeId = "me", rows = rows(60))
        compose.setContent(content(input = "", state = state, chatSettled = { settled }))
        val thread = compose.onNodeWithTag("chat_thread")

        thread.performTouchInput {
            down(topCenter)
            repeat(5) { moveBy(Offset(0f, height / 40f)) }
        }
        settled = true
        compose.waitForIdle()
        compose.onNodeWithText("message 60").assertIsDisplayed()

        thread.performTouchInput {
            repeat(20) { moveBy(Offset(0f, height / 25f)) }
            up()
        }
        compose.onNodeWithText("message 60").assertDoesNotExist()
    }

    /** Long-press is the camera's only entry point, so it has to reach past the button's own click. */
    @Test
    fun longPressingTheAttachButtonOpensTheCamera() {
        compose.setContent(content(input = ""))

        compose.onNodeWithTag("chat_send").performTouchInput { longClick() }

        assertEquals(1, cameras)
        assertEquals(0, attaches)
        assertEquals(0, sends)
    }

    /**
     * In Send mode the same button must not open a camera — that would interrupt the send it looks like
     * it triggers. With no long-press handler the gesture still resolves to an ordinary click on
     * release, exactly as it did when this was a `FilledIconButton`.
     */
    @Test
    fun longPressingInSendModeSendsAndNeverOpensTheCamera() {
        compose.setContent(content(input = "hello"))

        compose.onNodeWithTag("chat_send").performTouchInput { longClick() }

        assertEquals(0, cameras)
        assertEquals(1, sends)
    }

    /**
     * The file picker is its own control in the field beside the mic, not a menu behind the trailing
     * button's long press. The first cut hid it behind that gesture and it was unfindable; worse, it was
     * also gated on the peer's advertised capability, so it was frequently not there at all.
     */
    @Test
    fun theAttachFileButtonIsOfferedOutsideTheRoomAndOpensThePicker() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me", canSendFile = true)))

        compose.onNodeWithTag("chat_attach_file").performClick()

        assertEquals(1, files)
        assertEquals(0, cameras)
        assertEquals(0, attaches)
    }

    /**
     * The floor the ATF suite (and Play's pre-launch report) enforces: a 48x48dp touch target. The two
     * inline buttons sit flush against each other with no spacer, so this size *is* the spacing — the gap
     * a reader sees between the paperclip and the mic is the 12dp inset a 24dp glyph needs inside a 48dp
     * target, not padding that could be trimmed. Shrink the box and the a11y suite fails.
     */
    @Test
    fun theAttachFileButtonKeepsAFullTouchTarget() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me", canSendFile = true)))

        val bounds = compose.onNodeWithTag("chat_attach_file").getUnclippedBoundsInRoot()
        assertTrue("width ${bounds.right - bounds.left} < 48dp", (bounds.right - bounds.left) >= 48.dp)
        assertTrue("height ${bounds.bottom - bounds.top} < 48dp", (bounds.bottom - bounds.top) >= 48.dp)
    }

    @Test
    fun theRoomOffersNoAttachFileButton() {
        compose.setContent(content(input = ""))

        compose.onNodeWithTag("chat_attach_file").assertDoesNotExist()
    }

    /** The long press keeps the camera it has always had — the file picker did not take that gesture. */
    @Test
    fun theAttachFileButtonDoesNotDisplaceTheCameraLongPress() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me", canSendFile = true)))

        compose.onNodeWithTag("chat_send").performTouchInput { longClick() }

        assertEquals(1, cameras)
        assertEquals(0, files)
    }

    /**
     * A staged file has nothing to thumbnail, and handing its bytes to the image loader drew a blank
     * square with only the ✕ on it — it read as broken rather than staged.
     */
    @Test
    fun aStagedFileShowsItsNameAndSizeRatherThanAnEmptyThumbnail() {
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(isRoom = false, myNodeId = "me", canSendFile = true),
                pendingAttachment =
                    AttachmentStore.Ingested(
                        hash = "h",
                        mime = "application/pdf",
                        name = "quarterly-report.pdf",
                        sizeBytes = 1_400_000,
                    ),
            ),
        )

        compose.onNodeWithText("quarterly-report.pdf", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun replyBannerShowsAndCancels() {
        compose.setContent(
            content(
                input = "",
                replyingTo = ReplyRef(messageId = "m1", authorId = "bob", author = "Bob", snippet = "earlier", hasAttachment = false),
            ),
        )

        compose.onNodeWithTag("reply_preview").assertIsDisplayed()
        compose.onNodeWithTag("reply_cancel").performClick()
        assertEquals(1, cancelledReply)
    }

    private val editing =
        EditingMessage(
            messageId = "m1",
            original = "see you at five",
            stashText = "",
            stashSpans = emptyList(),
            stashMentions = emptyList(),
            stashReply = null,
        )

    @Test
    fun anEditStandsWhereAReplyWouldAndItsButtonSavesInsteadOfAttaching() {
        // ADR 2026-12.awwd: the edit's banner, not the reply's, and Save in place of Send or Attach.
        compose.setContent(
            content(
                input = "see you at six",
                replyingTo = ReplyRef(messageId = "m0", authorId = "bob", author = "Bob", snippet = "earlier", hasAttachment = false),
                editing = editing,
            ),
        )

        compose.onNodeWithTag("edit_preview").assertIsDisplayed()
        compose.onNodeWithTag("reply_preview").assertDoesNotExist()
        compose.onNodeWithContentDescription("Save edit").performClick()
        assertEquals(1, sends)
        assertEquals(0, attaches)
    }

    @Test
    fun anEditEmptiedToNothingSavesNothingAndAttachesNothing() {
        compose.setContent(content(input = "   ", editing = editing))

        compose.onNodeWithContentDescription("Save edit").performClick()
        assertEquals(0, sends)
        assertEquals(0, attaches)
    }

    @Test
    fun theEditBannersCrossEndsTheEdit() {
        compose.setContent(content(input = "see you at six", editing = editing))

        compose.onNodeWithTag("edit_cancel").performClick()
        assertEquals(1, cancelledEdits)
    }

    @Test
    fun theLongPressMenuOffersNoReplyWhileAnEditIsOpen() {
        // An edit carries no reply: one picked during it would sit unseen under the edit's banner, and be dropped when
        // the edit ended.
        var edit by mutableStateOf<EditingMessage?>(null)
        compose.setContent {
            content(input = "see you at six", editing = edit, state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(1)))()
        }

        compose.onNodeWithText("message 1").performTouchInput { longClick() }
        compose.onNodeWithText("Reply").assertExists()
        compose.onRoot().performTouchInput { click(Offset(1f, 1f)) }
        compose.onNodeWithTag("chat_message_menu").assertDoesNotExist()

        edit = editing
        compose.onNodeWithText("message 1").performTouchInput { longClick() }
        compose.onNodeWithTag("chat_message_menu").assertExists()
        compose.onNodeWithText("Reply").assertDoesNotExist()
    }

    // --- What the field's words are for, across the screen's recreation (ComposerSession) ----------------------------

    // A rotation, a dark-mode, language or font-size change, a screen opened over the chat and back, and process death
    // all recreate the screen with the field's words saved (rememberComposerState). These pin that what the words are
    // for comes back with them, through the holders ChatScreen itself uses.

    private val sentRow =
        ChatRow(
            id = "m1",
            body = "see you at five, @Ada",
            mine = true,
            senderName = "You",
            senderNodeId = "me",
            avatarHash = null,
            sentAt = 1_700_000_000_000L,
            received = true,
            editable = true,
            mentions = listOf(Mention(nodeId = "ada", name = "Ada")),
        )

    private val draftReply = ReplyRef(messageId = "m0", authorId = "bob", author = "Bob", snippet = "lunch?")

    private class Composer(
        val session: ComposerSession,
        val field: TextFieldState,
        val mentions: SnapshotStateList<Mention>,
    )

    /**
     * The chat's composer over [ChatScreenContent], held as ChatScreen holds it; [reports] are the drafts it kept. Its
     * `onDraftChanged` mirrors ChatScreen.kt's `holdsDraft` gate rather than running it, so these tests prove that the
     * edit, the reply and the mentions survive the restore, not ChatScreen's wiring of the gate.
     */
    private fun StateRestorationTester.composer(reports: MutableList<Draft>): () -> Composer {
        var held: Composer? = null
        setContent {
            val composer = Composer(rememberComposerSession(), rememberComposerState(), rememberComposerMentions())
            held = composer
            content(
                input = "",
                inputState = composer.field,
                replyingTo = composer.session.replyingTo,
                editing = composer.session.editing,
                onDraftChanged = { if (composer.session.holdsDraft) reports += it },
            )()
        }
        return { checkNotNull(held) }
    }

    @Test
    fun anEditComesBackWithItsWordsAndTheyAreNeverKeptAsTheDraft() {
        // Lost, the edit's words stayed in the field: the field reported them as the draft, which saved them over the
        // draft the edit had set aside, and the button became Send, which posted them as a new message.
        val restoration = StateRestorationTester(compose)
        val reports = mutableListOf<Draft>()
        val composer = restoration.composer(reports)
        val bold = listOf(StyleSpan(0, 4, BodyStyle.BOLD))
        val bob = Mention(nodeId = "bob", name = "Bob")
        compose.runOnIdle {
            with(composer()) {
                field.setTextAndBodySpans("half a draft for @Bob", bold)
                mentions += bob
                session.replyingTo = draftReply
            }
        }
        // The draft's translation, which the edit puts aside with it.
        val translated = DraftTranslationMark("medio borrador", bold, TranslateLang("es"), TranslateLang.EN, guessed = true)
        compose.runOnIdle { with(composer()) { session.startEdit(sentRow, field, mentions, translated) } }
        compose.waitForIdle()
        reports.clear()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithTag("edit_preview").assertIsDisplayed()
        compose.onNodeWithContentDescription("Save edit").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("see you at five, @Ada", composer().field.text.toString())
            assertEquals("the edit's mentions", sentRow.mentions, composer().mentions.toList())
            assertEquals("the edit's words were kept as the draft", emptyList<Draft>(), reports)
        }

        // Ending it, after the recreation, still puts the draft, its formatting, mentions, reply and translation back.
        var ended: EditingMessage? = null
        compose.runOnIdle { with(composer()) { ended = session.endEdit(field, mentions) } }
        compose.runOnIdle {
            assertEquals(translated, ended?.stashTranslation)
            with(composer()) {
                assertEquals("half a draft for @Bob", field.text.toString())
                assertEquals(bold, field.bodySpans())
                assertEquals(listOf(bob), mentions.toList())
                assertEquals(draftReply, session.replyingTo)
            }
        }
        compose.onNodeWithTag("edit_preview").assertDoesNotExist()
        compose.onNodeWithTag("reply_preview").assertIsDisplayed()
    }

    @Test
    fun aReplyBeingWrittenComesBackWithItsWordsAndMentions() {
        val restoration = StateRestorationTester(compose)
        val composer = restoration.composer(mutableListOf())
        val bob = Mention(nodeId = "bob", name = "Bob")
        compose.runOnIdle {
            with(composer()) {
                field.setTextAndPlaceCursorAtEnd("ask @Bob")
                mentions += bob
                session.replyingTo = draftReply
            }
        }

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithTag("reply_preview").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(draftReply, composer().session.replyingTo)
            assertEquals(listOf(bob), composer().mentions.toList())
        }
    }

    private val card =
        LinkCard(
            url = "https://example.com/a",
            host = "example.com",
            title = "Mesh networking",
            description = "How phones find each other",
            hasImage = false,
        )

    private fun cardRow(
        linkCard: LinkCard?,
        flagged: Boolean = false,
    ) = ChatRow(
        id = "m-card",
        body = "see https://example.com/a",
        mine = false,
        senderName = "Bob",
        senderNodeId = "bob",
        avatarHash = null,
        sentAt = 1_700_000_000_000L,
        received = false,
        attachmentHash = "h-card",
        attachmentMime = LinkPreviewBlob.MIME,
        attachmentReady = true,
        attachmentFlagged = flagged,
        linkCard = linkCard,
    )

    /** ADR 2026-10.js2p: a large attachment only Bluetooth could bring waits for the tap, which reaches the mesh. */
    @Test
    fun aLargeAttachmentAwaitingTheTapShowsItsSizeAndDownloadsOnTap() {
        val row =
            cardRow(linkCard = null).copy(
                attachmentHash = "h-big",
                attachmentMime = "application/pdf",
                attachmentName = "Survey map.pdf",
                attachmentSize = 4_200_000L,
                attachmentReady = false,
                attachmentAwaitsTap = true,
            )
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = listOf(row))))

        compose.onNodeWithTag("chat_attachment_tap_to_download").assertIsDisplayed().performClick()
        assertEquals(listOf("h-big"), downloads)
    }

    /** A phone without Wi-Fi Aware is never told the plane fetches the attachment on its own (the Moto G trial). */
    @Test
    fun theTapCardNamesWifiAwareOnlyWhereThePhoneHasIt() {
        var wifiAware by mutableStateOf(false)
        compose.setContent {
            TapToDownloadCard(label = "Photo", declaredSize = 2_000_000, onDownload = {}, onLongClick = {}, wifiAware = wifiAware)
        }
        val card = compose.onNodeWithTag("chat_attachment_tap_to_download")
        card
            .assert(hasContentDescription("Can take minutes over Bluetooth.", substring = true))
            .assert(!hasContentDescription("Wi-Fi Aware", substring = true))
        wifiAware = true
        card.assert(hasContentDescription("Wi-Fi Aware gets it on its own.", substring = true))
    }

    /** A group is the one thread that has to say it per bubble: the header names the group, not the person. */
    @Test
    fun aVerifiedAuthorWearsTheShieldBesideTheirNameInAGroup() {
        compose.setContent(
            content(
                input = "",
                state =
                    ChatUiState(
                        isRoom = false,
                        isGroup = true,
                        myNodeId = "me",
                        title = "Trailhead Crew",
                        rows = listOf(rows(1).single().copy(senderVerified = true)),
                    ),
            ),
        )

        compose.onNodeWithTag("chat_verified_shield", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("You verified Bob", useUnmergedTree = true).assertIsDisplayed()
    }

    /** The cluster branch must leave the tappable root — and its tag, which five device tests wait on — in place. */
    @Test
    fun aGroupHeaderDrawingItsMembersClusterKeepsItsTappableAvatar() {
        val faces = listOf("a", "b", "c").map { GroupFace(nodeId = it, name = it.uppercase(), avatarHash = null) }
        compose.setContent(
            content(
                input = "",
                state =
                    ChatUiState(
                        isRoom = false,
                        isGroup = true,
                        myNodeId = "me",
                        title = "Trailhead Crew",
                        memberCount = 4,
                        groupFaces = faces,
                        rows = rows(1),
                    ),
            ),
        )

        compose.onNodeWithTag("chat_group_avatar").assertIsDisplayed().assertHasClickAction()
    }

    @Test
    fun anUnverifiedAuthorWearsNoShield() {
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(isRoom = false, isGroup = true, myNodeId = "me", title = "Trailhead Crew", rows = rows(1)),
            ),
        )

        compose.onAllNodesWithTag("chat_verified_shield", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aDecodedCardDrawsAsOneLabelledNodeWithItsTitleAndHost() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = listOf(cardRow(card)))))
        compose.onNodeWithTag("chat_link_card").assertIsDisplayed()
        compose.onNodeWithTag("chat_link_card").assertContentDescriptionEquals("Link preview: Mesh networking, example.com")
        compose.onNodeWithTag("chat_link_card_hidden").assertDoesNotExist()
    }

    @Test
    fun aCardThatHasNotDecodedDrawsNeitherACardNorAPhotoSpinner() {
        compose.setContent(
            content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = listOf(cardRow(linkCard = null)))),
        )
        compose.onNodeWithTag("chat_link_card").assertDoesNotExist()
        compose.onNodeWithText("Photo appears once a device that has it is reachable").assertDoesNotExist()
        compose.onNodeWithText("see https://example.com/a", substring = true).assertIsDisplayed()
    }

    private fun quoteRow(
        quote: QuoteView,
        body: String = "on my way",
        flagged: Boolean = false,
    ) = ChatRow(
        id = "r1",
        body = body,
        mine = false,
        senderName = "Bob",
        senderNodeId = "bob",
        avatarHash = null,
        sentAt = 1_700_000_000_000L,
        received = false,
        moderationFlagged = flagged,
        quote = quote,
    )

    private fun showQuote(row: ChatRow) =
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = listOf(row))))

    @Test
    fun anUnverifiedQuoteSaysSoUnderItsWords() {
        showQuote(quoteRow(QuoteView("o1", "Ada", "Meet at the trailhead", hasAttachment = false, state = QuoteState.Unverified)))

        compose.onNodeWithText("Meet at the trailhead", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Unverified — original not on this phone", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aVerifiedQuoteCarriesNoCue() {
        showQuote(quoteRow(QuoteView("o1", "Ada", "Meet at the trailhead", hasAttachment = false, state = QuoteState.Verified)))

        compose.onNodeWithText("Ada", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Unverified — original not on this phone", useUnmergedTree = true).assertDoesNotExist()
    }

    /** A MeshCore quote placed on no held post (ADR 2026-11.gsqu's 2026-12-05 amendment) shows its words and jumps nowhere. */
    @Test
    fun aMeshcoreQuotePlacedNowhereHasNothingToJumpTo() {
        showQuote(quoteRow(QuoteView("", "“Carol” (unverified)", "Heading to…", hasAttachment = false, state = QuoteState.Unverified)))

        compose.onNodeWithText("Heading to…", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("“Carol” (unverified)", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("chat_quote", useUnmergedTree = true).assertHasNoClickAction()
    }

    @Test
    fun aMeshcoreQuotePlacedOnAHeldPostJumpsThere() {
        val placed = QuoteView("o1", "“Alice” (unverified)", "Heading to the trailhead", hasAttachment = false, state = QuoteState.Verified)
        showQuote(quoteRow(placed))

        compose.onNodeWithTag("chat_quote", useUnmergedTree = true).assertHasClickAction()
    }

    @Test
    fun anUnavailableQuoteShowsNothingOfTheClaim() {
        showQuote(quoteRow(QuoteView("o1", "", "", hasAttachment = false, state = QuoteState.Unavailable)))

        compose.onNodeWithText("Quoted message unavailable", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aHiddenReplyWithNoTextCollapsesItsQuoteUntilTapped() {
        // Its body is blank, so the quote carries the hint; the tap reveals rather than jumping to the original.
        showQuote(
            quoteRow(
                QuoteView("o1", "Ada", "something vile", hasAttachment = false, state = QuoteState.Verified),
                body = "",
                flagged = true,
            ),
        )

        compose.onNodeWithText("Quoted message hidden — tap to reveal", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("something vile", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("chat_quote", useUnmergedTree = true).performClick()
        compose.onNodeWithText("something vile", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aHiddenReplyWithTextLeavesTheHintToItsBody() {
        showQuote(
            quoteRow(
                QuoteView("o1", "Ada", "something vile", hasAttachment = false, state = QuoteState.Verified),
                flagged = true,
            ),
        )

        compose.onNodeWithText("Quoted message hidden", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Message hidden — tap to reveal", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("on my way", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aFlaggedCardHidesWholeUntilTapped() {
        compose.setContent(
            content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = listOf(cardRow(card, flagged = true)))),
        )
        compose.onNodeWithTag("chat_link_card_hidden").assertIsDisplayed()
        compose.onNodeWithTag("chat_link_card").assertDoesNotExist()
        compose.onNodeWithTag("chat_link_card_hidden").performClick()
        compose.onNodeWithTag("chat_link_card").assertIsDisplayed()
    }

    @Test
    fun aStagedCardShowsItsTitleAndHostBesideTheClearBadge() {
        val staged = AttachmentStore.Ingested(hash = "h-card", mime = LinkPreviewBlob.MIME, link = card)
        compose.setContent(content(input = "see https://example.com/a", pendingAttachment = staged))
        compose.onNodeWithTag("chat_link_staged").assertIsDisplayed()
        compose
            .onNodeWithTag("chat_link_staged")
            .assertContentDescriptionEquals("Link preview: Mesh networking, example.com. Tap the cross to send without it")
    }

    @Test
    fun theLoadingLineShowsWhileNothingIsStagedAndTheDraftReachesTheCallback() {
        val drafts = ArrayList<Draft>()
        compose.setContent(content(input = "https://example.com/a", linkPreviewLoading = true, onDraftChanged = { drafts += it }))
        compose.onNodeWithTag("chat_link_preview_loading").assertIsDisplayed()
        assertEquals(listOf(Draft("https://example.com/a")), drafts)
    }

    @Test
    fun theLoadingLineYieldsToAStagedAttachment() {
        val staged = AttachmentStore.Ingested(hash = "h-card", mime = LinkPreviewBlob.MIME, link = card)
        compose.setContent(content(input = "x", linkPreviewLoading = true, pendingAttachment = staged))
        compose.onNodeWithTag("chat_link_preview_loading").assertDoesNotExist()
        compose.onNodeWithTag("chat_link_staged").assertIsDisplayed()
    }

    // ---- Location sharing: the card, the staged tile and the pin ----

    private val point = GeoPoint(37.421998, -122.084, 12)

    private fun locationRow(body: String = "See you at the gate\ngeo:37.421998,-122.084000;u=12") =
        ChatRow(
            id = "m-loc",
            body = body,
            mine = false,
            senderName = "Bob",
            senderNodeId = "bob",
            avatarHash = null,
            sentAt = 1_700_000_000_000L,
            received = false,
            location = point,
        )

    @Test
    fun aBodyWithAPositionDrawsTheCardInPlaceOfItsLine() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = listOf(locationRow()))))
        compose.onNodeWithTag("chat_location_card").assertIsDisplayed()
        compose.onNodeWithTag("chat_location_card").assertContentDescriptionEquals("Location: 37.421998, -122.084000, Accurate to 12 m")
        compose.onNodeWithTag("chat_location_copy").assertIsDisplayed()
        compose.onNodeWithText("See you at the gate").assertIsDisplayed()
        compose.onNodeWithText("geo:", substring = true).assertDoesNotExist()
    }

    @Test
    fun aPositionAloneDrawsOnlyTheCard() {
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(isRoom = true, myNodeId = "me", rows = listOf(locationRow(body = "geo:37.421998,-122.084000;u=12"))),
            ),
        )
        compose.onNodeWithTag("chat_location_card").assertIsDisplayed()
        compose.onNodeWithText("geo:", substring = true).assertDoesNotExist()
    }

    @Test
    fun aFormattedBodyIsDrawnWithItsStylesAndAPositionLeavesThemOnTheWords() {
        // "gate" bold over a body that ends on a position: the card takes the token's line, the bold stays on its word.
        val row = locationRow().copy(styles = listOf(StyleSpan(15, 19, BodyStyle.BOLD)))
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = listOf(row))))

        val text =
            compose
                .onNodeWithText("See you at the gate", useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .single()
        val bold = text.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals("gate", text.text.substring(bold.start, bold.end))
    }

    @Test
    fun aPlainBodyDrawsNoCard() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me", rows = rows(1))))
        compose.onNodeWithTag("chat_location_card").assertDoesNotExist()
    }

    @Test
    fun aStagedPositionShowsItsTileTurnsTheButtonIntoSendAndClearsFromItsBadge() {
        val staged =
            ChatViewModel.StagedLocation(
                fix = LocationFix(37.421998, -122.084, 12f, timeMs = 1_700_000_000_000L, elapsedRealtimeMs = 0L),
                status = ChatViewModel.StagedLocation.Status.Ready,
                precision = LocationPrecision.Fine,
            )
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me"), stagedLocation = staged))
        compose.onNodeWithTag("chat_location_staged").assertIsDisplayed()
        // The tile is one node for TalkBack, so its texts are read off its description.
        compose
            .onNodeWithTag(
                "chat_location_staged",
            ).assert(hasContentDescription("Your location, 37.421998, -122.084000, Accurate to 12 m", substring = true))
        compose.onNodeWithTag("chat_location_staged").assert(hasContentDescription("Sent only to this chat", substring = true))
        compose.onNodeWithText("Refresh").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
        // The overflow drops its offer while a tile is staged: the tile's Refresh is the way to ask again.
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_send_location").assertDoesNotExist()
        compose.onNodeWithTag("chat_location_clear").performClick()
        assertEquals(1, clearedLocations)
    }

    @Test
    fun aFailedTileSaysSoAndOffersARetryAndTheRoomTileNamesEveryoneNearby() {
        val failed =
            ChatViewModel.StagedLocation(
                fix = null,
                status = ChatViewModel.StagedLocation.Status.Failed,
                precision = LocationPrecision.Fine,
            )
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me"), stagedLocation = failed))
        compose.onNodeWithText("Try again").assertIsDisplayed()
        compose.onNodeWithTag("chat_location_staged").assert(hasContentDescription("Couldn't get a fix", substring = true))
        compose
            .onNodeWithTag(
                "chat_location_staged",
            ).assert(hasContentDescription("Everyone nearby will see your exact location", substring = true))
    }

    @Test
    fun sendLocationLivesInTheRoomsOverflowAndNowhereInTheField() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me")))
        compose.onNodeWithTag("chat_attach_location").assertDoesNotExist()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_send_location").assertIsDisplayed()
        // The room's menu ends there: nobody to block, nothing to configure.
        compose.onNodeWithTag("chat_send_large_file").assertDoesNotExist()
        compose.onNodeWithText("Block").assertDoesNotExist()
        compose.onNodeWithTag("chat_send_location").performClick()
        assertEquals(1, locationClicks)
    }

    @Test
    fun sendLocationLeadsADmsOverflowAndStaysOfferedWithADraft() {
        compose.setContent(content(input = "hello", state = ChatUiState(isRoom = false, myNodeId = "me")))
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_send_location").assertIsDisplayed()
        compose.onNodeWithTag("chat_send_large_file").assertIsDisplayed()
    }

    @Test
    fun searchLeadsADmsOverflowAndOpensItsSearch() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me")))
        compose.onNodeWithContentDescription("More options").performClick()
        val search = compose.onNodeWithTag("chat_search").getUnclippedBoundsInRoot()
        val location = compose.onNodeWithTag("chat_send_location").getUnclippedBoundsInRoot()
        assertTrue("Search comes first", search.top < location.top)
        compose.onNodeWithTag("chat_search").performClick()
        assertEquals(1, searches)
    }

    @Test
    fun mediaLinksAndFilesFollowsSearchInADmsOverflowAndOpensTheScreen() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me")))
        compose.onNodeWithContentDescription("More options").performClick()
        val search = compose.onNodeWithTag("chat_search").getUnclippedBoundsInRoot()
        val media = compose.onNodeWithTag("chat_media").getUnclippedBoundsInRoot()
        val location = compose.onNodeWithTag("chat_send_location").getUnclippedBoundsInRoot()
        // Right after Search, with nothing between: the items stack edge to edge.
        assertEquals(search.bottom.value, media.top.value, 0.5f)
        assertTrue("and ahead of Send location", media.top < location.top)
        compose.onNodeWithTag("chat_media").performClick()
        assertEquals(1, mediaOpens)
    }

    @Test
    fun anUnmutedChatsOverflowOffersMuteAndItsSpansAndMediaStillFollowsSearch() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me"), canMute = true))
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_unmute").assertDoesNotExist()
        val search = compose.onNodeWithTag("chat_search").getUnclippedBoundsInRoot()
        val media = compose.onNodeWithTag("chat_media").getUnclippedBoundsInRoot()
        assertEquals(search.bottom.value, media.top.value, 0.5f)

        compose.onNodeWithTag("chat_mute").performClick()
        compose.onNodeWithText("1 hour").assertIsDisplayed()
        compose.onNodeWithText("7 days").assertIsDisplayed()
        compose.onNodeWithText("Always").assertIsDisplayed()
        compose.onNodeWithTag("mute_for_eight_hours").performClick()

        assertEquals(listOf(MuteFor.EIGHT_HOURS), mutePicks)
        compose.onNodeWithTag("mute_for_eight_hours").assertDoesNotExist()
    }

    @Test
    fun theMuteDialogKeepsCancelWholeWhenTheKeyboardLeavesLittleRoom() {
        // With the keyboard up, the in-window dialog has only the room above it: the choices scroll, and Cancel keeps the
        // height a button needs rather than being squeezed under them.
        compose.setContent {
            Box(Modifier.requiredHeight(RoomAboveKeyboard)) {
                content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me"), canMute = true)()
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_mute").performClick()

        val cancel = compose.onNodeWithText("Cancel").assertHeightIsAtLeast(ButtonMinHeight).getUnclippedBoundsInRoot()
        assertTrue("Cancel inside the room above the keyboard, not pushed past it", cancel.bottom <= RoomAboveKeyboard)
        compose.onNodeWithTag("mute_for_always").performScrollTo().performClick()
        assertEquals(listOf(MuteFor.ALWAYS), mutePicks)
    }

    @Test
    fun aMutedChatsOverflowUnmutesInOneTap() {
        compose.setContent(
            content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me"), canMute = true, mutedUntil = Long.MAX_VALUE),
        )
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_mute").assertDoesNotExist()
        compose.onNodeWithTag("chat_unmute").performClick()

        assertEquals(1, unmutes)
        assertTrue(mutePicks.isEmpty())
        compose.onNodeWithTag("mute_for_hour").assertDoesNotExist()
    }

    @Test
    fun aRigWithNoMutesOffersNone() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, myNodeId = "me")))
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_mute").assertDoesNotExist()
        compose.onNodeWithTag("chat_unmute").assertDoesNotExist()
    }

    @Test
    fun theNearbyRoomsOverflowOffersMediaLinksAndFiles() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = true, myNodeId = "me")))
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_media").assertIsDisplayed()
    }

    @Test
    fun theBridgedRoomsOverflowIsSearchAlone() {
        compose.setContent(content(input = "", state = ChatUiState(isRoom = false, isBridged = true, myNodeId = "me")))
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithTag("chat_search").assertIsDisplayed()
        // A bridged LoRa room carries text alone: no media to list (ADR 2026-11.dgvf).
        compose.onNodeWithTag("chat_media").assertDoesNotExist()
        compose.onNodeWithTag("chat_send_location").assertDoesNotExist()
        compose.onNodeWithTag("chat_send_large_file").assertDoesNotExist()
        compose.onNodeWithText("Block").assertDoesNotExist()
    }

    // --- Stickers (ADR 2026-11.rk6d) ---

    private val savedStickers = mutableListOf<Sticker>()
    private val removedStickers = mutableListOf<String>()
    private val sentStickers = mutableListOf<Sticker>()
    private val sentPack = mutableListOf<PackStickerItem>()

    private fun stickerUi(
        savedHashes: Set<String> = emptySet(),
        saved: List<Sticker> = emptyList(),
        recent: List<Sticker> = emptyList(),
        packs: List<HeldStickerPack> = emptyList(),
    ) = StickerUi(
        actions = StickerActions(savedHashes, onSave = { savedStickers += it }, onRemove = { removedStickers += it }),
        saved = flowOf(saved),
        recent = flowOf(recent),
        onSend = { sentStickers += it },
        packs = flowOf(packs),
        onSendPack = { sentPack += it },
    )

    private val circle = PackStickerItem("com.example/garden", "circle", "Coral circle", "image/webp", animated = false)

    private fun pack(
        title: String = "Garden friends",
        stickers: List<PackStickerItem> = listOf(circle),
    ) = HeldStickerPack(
        packKey = stickers.firstOrNull()?.packKey ?: "com.example/$title",
        callerPackage = "com.example",
        callerLabel = "Example Stickers",
        packId = "garden",
        version = 1,
        title = title,
        publisher = "Example Studio",
        stickers = stickers,
    )

    private fun stickerRow(
        body: String = "",
        ready: Boolean = true,
    ) = ChatRow(
        id = "s1",
        body = body,
        mine = false,
        senderName = "Bob",
        senderNodeId = "bob",
        avatarHash = null,
        sentAt = 1_700_000_000_001L,
        received = false,
        attachmentHash = "cipher",
        attachmentMime = "image/webp",
        attachmentKey = "a2V5",
        attachmentReady = ready,
        attachmentSticker = true,
        stickerPlainHash = "plain",
    )

    private val tracked = Sticker(plainHash = "plain", blobHash = "cipher", blobKey = "a2V5", mime = "image/webp", animated = false)

    @Test
    fun aStickerIsDrawnWithoutABubbleAndATapOpensNoViewer() {
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me", rows = listOf(stickerRow())), stickers = stickerUi()))

        compose.onNodeWithTag("chat_sticker", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("chat_sticker_image", useUnmergedTree = true).performClick()

        // The photo viewer is a window of its own: a sticker opens none.
        compose.onAllNodes(isRoot()).assertCountEquals(1)
    }

    @Test
    fun aCaptionedOrArrivingStickerKeepsItsBubble() {
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(myNodeId = "me", rows = listOf(stickerRow(body = "look"), stickerRow(ready = false).copy(id = "s2"))),
                stickers = stickerUi(),
            ),
        )

        compose.onNodeWithTag("chat_sticker", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("chat_sticker_image", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun theLongPressMenuSavesAStickerAndRemovesASavedOne() {
        var saved by mutableStateOf(emptySet<String>())
        // The menu's label follows the tray: rebuilt as the saved set changes, as the screen does.
        compose.setContent {
            content(input = "", state = ChatUiState(myNodeId = "me", rows = listOf(stickerRow())), stickers = stickerUi(saved))()
        }

        compose.onNodeWithTag("chat_sticker_image", useUnmergedTree = true).performTouchInput { longClick() }
        compose.onNodeWithText("Save sticker").performClick()

        assertEquals(listOf(tracked), savedStickers)
        compose.onNodeWithTag("chat_message_menu").assertDoesNotExist()

        saved = setOf("plain")
        compose.onNodeWithTag("chat_sticker_image", useUnmergedTree = true).performTouchInput { longClick() }
        compose.onNodeWithText("Remove from stickers").performClick()

        assertEquals(listOf("plain"), removedStickers)
    }

    @Test
    fun aPhotoOffersNoSaveSticker() {
        // Everything a sticker has but its shape: a ready picture with a plaintext name, captionless, drawn in its bubble.
        val photo = stickerRow().copy(attachmentMime = "image/jpeg", attachmentSticker = false)
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me", rows = listOf(photo)), stickers = stickerUi()))

        compose.onNodeWithTag("chat_sticker", useUnmergedTree = true).assertDoesNotExist()
        // The bubble, by its author's name: a photo with no bytes behind it in a test draws only its placeholder.
        compose.onNodeWithText("Bob", useUnmergedTree = true).performTouchInput { longClick() }

        compose.onNodeWithTag("chat_message_menu").assertExists()
        compose.onNodeWithText("Save sticker").assertDoesNotExist()
    }

    @Test
    fun theTrayOpensFromTheComposerAndATapSendsWhileItStaysOpen() {
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me"), stickers = stickerUi(saved = listOf(tracked))))

        compose.onNodeWithContentDescription("Stickers").performClick()
        compose.onNodeWithTag("sticker_tray").assertExists()
        compose.onNodeWithTag("sticker_cell", useUnmergedTree = true).performClick()

        assertEquals(listOf(tracked), sentStickers)
        compose.onNodeWithTag("sticker_tray").assertExists()
        // In the chat's own window, so the keyboard stays up.
        compose.onAllNodes(isRoot()).assertCountEquals(1)
    }

    @Test
    fun anEmptyTraySaysHowToSaveAndWhatRecentHolds() {
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me"), stickers = stickerUi()))
        compose.onNodeWithContentDescription("Stickers").performClick()

        compose.onNodeWithText("Long-press a sticker in a chat to save it here.").assertExists()
        compose.onNodeWithTag("sticker_tab_recent").performClick()
        compose.onNodeWithText("Stickers you send show up here, including ones from your keyboard.").assertExists()
    }

    @Test
    fun aRecentStickerCanBeSavedFromTheTray() {
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me"), stickers = stickerUi(recent = listOf(tracked))))
        compose.onNodeWithContentDescription("Stickers").performClick()

        // Nothing saved yet, so the tray opens on what was sent.
        compose.onNodeWithTag("sticker_cell", useUnmergedTree = true).performTouchInput { longClick() }
        compose.onNodeWithText("Save sticker").performClick()

        assertEquals(listOf(tracked), savedStickers)
        assertTrue(sentStickers.isEmpty())
    }

    @Test
    fun anEmptyTrayOpensOnTheFirstPackAndATapSendsWhileItStaysOpen() {
        // ADR 2026-12.xhy9: nothing saved or sent yet, so the tray opens on the first pack another app added.
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me"), stickers = stickerUi(packs = listOf(pack()))))
        compose.onNodeWithContentDescription("Stickers").performClick()

        compose.onNodeWithTag("sticker_tab_pack").assertIsSelected().assertTextEquals("Garden friends")
        // TalkBack reads the label the pack gave the sticker.
        compose.onNodeWithContentDescription("Coral circle", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("sticker_pack_cell", useUnmergedTree = true).performClick()

        assertEquals(listOf(circle), sentPack)
        assertTrue(sentStickers.isEmpty())
        compose.onNodeWithTag("sticker_tray").assertExists()
    }

    @Test
    fun aPackStickerOffersNothingToKeepAndTheTrayStillOpensOnWhatWasSaved() {
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(myNodeId = "me"),
                stickers = stickerUi(saved = listOf(tracked), packs = listOf(pack())),
            ),
        )
        compose.onNodeWithContentDescription("Stickers").performClick()

        compose.onNodeWithTag("sticker_tab_saved").assertIsSelected()
        compose.onNodeWithTag("sticker_tab_pack").performClick()
        // Always there, so nothing to save or remove: a long-press opens no menu.
        compose.onNodeWithTag("sticker_pack_cell", useUnmergedTree = true).performTouchInput { longClick() }
        compose.onNodeWithText("Save sticker").assertDoesNotExist()
        assertTrue(sentPack.isEmpty())
    }

    @Test
    fun noPackShowsNoPackTabAndEachPackHeldIsATabOfItsOwn() {
        compose.setContent(content(input = "", state = ChatUiState(myNodeId = "me"), stickers = stickerUi()))
        compose.onNodeWithContentDescription("Stickers").performClick()

        compose.onNodeWithTag("sticker_tab_saved").assertExists()
        compose.onNodeWithTag("sticker_tab_pack").assertDoesNotExist()
    }

    @Test
    fun twoPacksAreTwoTabsAndEachShowsItsOwnStickers() {
        val star = PackStickerItem("com.other/space", "star", "Violet star", "image/webp", animated = false)
        compose.setContent(
            content(
                input = "",
                state = ChatUiState(myNodeId = "me"),
                stickers = stickerUi(packs = listOf(pack(), pack(title = "Space", stickers = listOf(star)))),
            ),
        )
        compose.onNodeWithContentDescription("Stickers").performClick()

        compose.onAllNodesWithTag("sticker_tab_pack").assertCountEquals(2)
        compose.onNodeWithText("Space").performClick()
        compose.onNodeWithContentDescription("Violet star", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Coral circle", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("sticker_pack_cell", useUnmergedTree = true).performClick()
        assertEquals(listOf(star), sentPack)
    }

    @Test
    fun theBridgedRoomOffersNoStickers() {
        compose.setContent(
            content(input = "", state = ChatUiState(isRoom = false, isBridged = true, myNodeId = "me"), stickers = stickerUi()),
        )

        compose.onNodeWithContentDescription("Stickers").assertDoesNotExist()
    }

    private fun hasPaneTitle(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)
}

// About the room a 640 dp phone leaves the chat with the keyboard up.
private val RoomAboveKeyboard = 300.dp

// Material's least button height (ButtonDefaults.MinHeight).
private val ButtonMinHeight = 40.dp
