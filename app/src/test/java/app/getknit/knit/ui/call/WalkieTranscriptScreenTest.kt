package app.getknit.knit.ui.call

import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.CallState
import app.getknit.knit.call.Captions
import app.getknit.knit.call.SttModelState
import app.getknit.knit.call.TranscriptLine
import app.getknit.knit.call.WalkieStats
import app.getknit.knit.ui.theme.KnitTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The walkie transcript on the call screen (docs/VOICE_CALLS.md C-3.11-9): the diagnostics toggle trades the walkie's
 * card for the transcript, the header's CC button turns the transcript off and on, the card offers the model's download
 * while it is missing, and a live call keeps its toggle as it was.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// The small phone the call screen's previews draw (360 × 640): the card has the least room there.
@Config(qualifiers = "w360dp-h640dp")
class WalkieTranscriptScreenTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private var downloads = 0
    private var cancels = 0
    private var dismisses = 0

    private fun render(
        transcript: TranscriptUi,
        walkie: Boolean = true,
        // A screen shorter than the window, for the card that gets no room.
        height: Dp? = null,
    ) {
        compose.setContent {
            KnitTheme {
                CallScreen(
                    modifier = height?.let { Modifier.requiredHeight(it) } ?: Modifier,
                    state =
                        CallState(
                            id = "c1",
                            peerId = "hzwyqdbj74hu6gkurmcyxomaca",
                            outgoing = true,
                            phase = CallPhase.Connected,
                            startedAt = 0,
                            connectedAt = 0,
                            walkie = walkie,
                        ),
                    name = "Ada",
                    avatarHash = null,
                    route = null,
                    stats = null,
                    onAnswer = {},
                    onDecline = {},
                    onHangUp = {},
                    onMute = {},
                    onRoute = {},
                    clock = { 0L },
                    walkieStats = WalkieStats(path = "Bluetooth Coded · direct"),
                    transcript = transcript,
                    onSttDownload = { downloads++ },
                    onSttCancel = { cancels++ },
                    onSttDismiss = { dismisses++ },
                    statsShown = true,
                )
            }
        }
    }

    private fun ui(
        model: SttModelState = SttModelState.Ready,
        lines: List<TranscriptLine> = emptyList(),
    ) = TranscriptUi(lines, model, modelBytes = 44_256_550, metered = false)

    @Test
    fun theToggleTradesTheWalkieDiagnosticsForTheTranscript() {
        render(ui(lines = listOf(TranscriptLine(0, 0, TranscriptLine.State.Text("Meet me at the north gate")))))
        compose.onNodeWithText("Walkie diagnostics").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithText("Meet me at the north gate").assertIsDisplayed()
        compose.onNodeWithText("Walkie diagnostics").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show walkie diagnostics").performClick()
        compose.onNodeWithText("Walkie diagnostics").assertIsDisplayed()
    }

    @Test
    fun theCcButtonTurnsTheTranscriptOffAndBackOverTheDiagnostics() {
        render(ui(lines = listOf(TranscriptLine(0, 0, TranscriptLine.State.Text("Meet me at the north gate")))))
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithContentDescription("Hide captions").performClick()
        compose.onNodeWithText("Meet me at the north gate").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show walkie diagnostics").performClick()
        compose.onNodeWithText("Walkie diagnostics").assertIsDisplayed()
        // Turning the transcript back on puts it in the card's place, so the diagnostics give way.
        compose.onNodeWithContentDescription("Show captions").performClick()
        compose.onNodeWithText("Meet me at the north gate").assertIsDisplayed()
        compose.onNodeWithText("Walkie diagnostics").assertDoesNotExist()
    }

    @Test
    fun aBurstStillPlayingShowsTheWordsSoFar() {
        render(ui(lines = listOf(TranscriptLine(0, 0, TranscriptLine.State.Listening, live = "Meet me at"))))
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithText("Meet me at…").assertIsDisplayed()
        compose.onNodeWithText("Listening…").assertDoesNotExist()
    }

    @Test
    fun withoutTheModelTheCardOffersItsDownload() {
        render(ui(model = SttModelState.Absent, lines = listOf(TranscriptLine(0, 0, TranscriptLine.State.NoModel))))
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithText("44 MB", substring = true).assertIsDisplayed()
        // The bursts heard so far wait for the model: the offer says why they have no text.
        compose.onNodeWithText("Not transcribed", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Download").performClick()
        assertEquals(1, downloads)
    }

    @Test
    fun whereTheScreenLeavesTheCardNoRoomItIsOneLineThatOpensIt() {
        // The face and the controls leave the card under its least height: one line, not a sliver, and the whole card,
        // offer and all, a tap away in a sheet.
        render(ui(model = SttModelState.Absent), height = ShortScreen)
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithText("Download").assertDoesNotExist()
        compose.onNodeWithTag("call_transcript_line").assertIsDisplayed().performClick()
        compose.onNodeWithText("Download").performClick()
        assertEquals(1, downloads)
    }

    @Test
    fun theDownloadsOfferCanBeClosedButTheTranscriptCannot() {
        render(ui(model = SttModelState.Absent))
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithText("Settings › Calls", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Dismiss").performClick()
        assertEquals(1, dismisses)
    }

    @Test
    fun aTranscriptWithItsModelHasNoClose() {
        render(ui(lines = listOf(TranscriptLine(0, 0, TranscriptLine.State.Text("Meet me at the north gate")))))
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithText("Dismiss").assertDoesNotExist()
    }

    @Test
    fun aDownloadUnderWayCanBeCancelled() {
        render(ui(model = SttModelState.Downloading(done = 17_400_000, total = 44_256_550)))
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithText("17 MB of 44 MB", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(1, cancels)
    }

    @Test
    fun aFailedDownloadSaysWhyAndOffersAnotherTry() {
        render(ui(model = SttModelState.Failed("No Internet connection")))
        compose.onNodeWithContentDescription("Hide walkie diagnostics").performClick()
        compose.onNodeWithText("No Internet connection", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, downloads)
    }

    // A live call with CC left on drew its captions card while it still rang (Connecting): an empty card squeezed
    // between the face and the answer buttons.
    @Test
    fun aLiveCallsCaptionsWaitForTheAnswer() {
        var phase by mutableStateOf(CallPhase.Connecting)
        compose.setContent {
            KnitTheme {
                CallScreen(
                    state =
                        CallState(
                            id = "c1",
                            peerId = "hzwyqdbj74hu6gkurmcyxomaca",
                            outgoing = true,
                            phase = phase,
                            startedAt = 0,
                            connectedAt = if (phase == CallPhase.Connected) 0L else null,
                        ),
                    name = "Ada",
                    avatarHash = null,
                    route = null,
                    stats = null,
                    onAnswer = {},
                    onDecline = {},
                    onHangUp = {},
                    onMute = {},
                    onRoute = {},
                    clock = { 0L },
                    captions = CaptionsUi(Captions(), SttModelState.Ready, modelBytes = 141_878_244, metered = false),
                    captionsOn = true,
                )
            }
        }
        compose.onNodeWithTag("live_captions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Hide captions").assertDoesNotExist()

        compose.runOnIdle { phase = CallPhase.Connected }
        compose.onNodeWithTag("live_captions").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide captions").assertIsDisplayed()
    }

    @Test
    fun aLiveCallKeepsItsToggleAsItWas() {
        render(ui(lines = listOf(TranscriptLine(0, 0, TranscriptLine.State.Text("never shown")))), walkie = false)
        compose.onNodeWithContentDescription("Hide call diagnostics").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide captions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show captions").assertDoesNotExist()
        compose.onNodeWithText("never shown").assertDoesNotExist()
    }
}

// Shorter than the card's least room under the face and the walkie's controls: a phone with a long notice, a group's
// strip or a large font comes to the same.
private val ShortScreen = 480.dp
