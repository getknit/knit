package app.getknit.knit.ui.stickers

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.getknit.knit.R
import app.getknit.knit.data.sticker.StickerPackContract
import app.getknit.knit.ui.components.ButtonRow
import app.getknit.knit.ui.preview.KnitPreview
import app.getknit.knit.ui.stickers.StickerPackImportViewModel.State
import kotlinx.coroutines.delay

/**
 * The sticker-pack import's consent (ADR 2026-12.xhy9), drawn in the activity's own translucent window rather than a
 * dialog window, so the window's `filterTouchesWhenObscured` covers its buttons: an overlay cannot tap Add.
 *
 * Add arms only after the card has been shown, in a focused window, for [ARM_DELAY_MS], and disarms in the same
 * composition that sees the window lose focus, so a tap can never land on an Add armed before another window came over
 * it. The caller is the foreground app and can start the import just before a tap it has the person making anyway;
 * without the delay that tap would land on Add, as Android's own install and permission dialogs guard against.
 *
 * The caller's name and icon come from Android; the title, publisher and count are the request's, set apart as the
 * pack's own words. Nothing is decoded before Add: the dialog shows no picture of the pack. A tap outside the card, Back
 * or Not now declines; while the stickers are read the card shows progress, and Back stops the read and declines.
 *
 * While storage opens and the held pack is read ([State.Checking]) only the scrim is drawn for [CHECKING_GRACE_MS]: a
 * request that ends there (unchanged, or refused) closes without a card flashing up and away. A check that runs longer
 * (a cold start, a migration, a slow Keystore) draws the card with a progress bar and Not now, so the person sees what
 * is asked and why nothing has happened yet, and a tap on the scrim never declines a card they have not seen.
 *
 * Everything above the buttons scrolls in the one weighted child, so a long name, a large font or a phone on its side
 * never pushes Add and Not now out of the card.
 */
@Composable
internal fun StickerPackImportScreenContent(
    ask: StickerPackAsk,
    state: State,
    onAdd: () -> Unit,
    onDecline: () -> Unit,
) {
    val focused = LocalWindowInfo.current.isWindowFocused
    // A preview is one frame with no clock: it draws the card as it reads once armed.
    val inspecting = LocalInspectionMode.current
    // Keyed like the effect: a new state, disarmed, the moment asking or focus changes, never a frame later.
    var armed by remember(state is State.Asking, focused) { mutableStateOf(inspecting) }
    LaunchedEffect(state is State.Asking, focused) {
        if (inspecting) return@LaunchedEffect
        if (state is State.Asking && focused) {
            delay(ARM_DELAY_MS)
            armed = true
        }
    }
    val asking = state is State.Asking && armed
    // Keyed like the arming: a new state, hidden, each time checking starts; a preview draws the first frame, the scrim.
    var checkingShown by remember(state is State.Checking) { mutableStateOf(false) }
    LaunchedEffect(state is State.Checking) {
        if (inspecting || state !is State.Checking) return@LaunchedEffect
        delay(CHECKING_GRACE_MS)
        checkingShown = true
    }
    val cardDrawn = state !is State.Done && (state !is State.Checking || checkingShown)
    BackHandler(onBack = onDecline)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = SCRIM_ALPHA))
                // A tap on the scrim declines, as outside a dialog. A gesture, not a clickable: a clickable would merge
                // the card into one node, and TalkBack declines with Back or Not now.
                // Never while the card is still unseen (a check inside its grace): a tap then declines nothing the person read.
                .pointerInput(state is State.Adding, cardDrawn) {
                    if (cardDrawn && state !is State.Adding) detectTapGestures { onDecline() }
                }.safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        if (!cardDrawn) return@Box
        val paneTitle = stringResource(R.string.sticker_import_pane)
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
            modifier =
                Modifier
                    .padding(24.dp)
                    .widthIn(max = 400.dp)
                    .fillMaxWidth()
                    // Swallows taps on the card, so only the scrim around it declines; no semantics, so TalkBack reads no button.
                    .pointerInput(Unit) { detectTapGestures {} }
                    .semantics { this.paneTitle = paneTitle }
                    .testTag("sticker_import"),
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                // The one weighted child: it takes what the buttons leave and scrolls, and shrinks to its content when
                // there is room, so the card stays as short as what it says.
                Column(
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .testTag("sticker_import_body"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ImportDetails(ask, update = state is State.Asking && state.update)
                }
                Spacer(Modifier.height(20.dp))
                if (state is State.Adding) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("sticker_import_adding")) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        Spacer(Modifier.size(12.dp))
                        Text(stringResource(R.string.sticker_import_adding), style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    if (state is State.Checking) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("sticker_import_checking"))
                        Spacer(Modifier.height(12.dp))
                    }
                    val update = state is State.Asking && state.update
                    ButtonRow {
                        TextButton(onClick = onDecline, modifier = Modifier.testTag("sticker_import_decline")) {
                            Text(stringResource(R.string.sticker_import_not_now), textAlign = TextAlign.Center)
                        }
                        Button(onClick = onAdd, enabled = asking, modifier = Modifier.testTag("sticker_import_add")) {
                            Text(
                                stringResource(if (update) R.string.sticker_import_update else R.string.sticker_import_add),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Who asks and what for: the request line, then the pack's own words, then where they came from. */
@Composable
private fun ImportDetails(
    ask: StickerPackAsk,
    update: Boolean,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ask.callerIcon?.let {
            Image(bitmap = it, contentDescription = null, modifier = Modifier.size(40.dp))
            Spacer(Modifier.size(12.dp))
        }
        Text(
            text =
                stringResource(
                    if (update) R.string.sticker_import_update_request else R.string.sticker_import_request,
                    ask.callerLabel,
                ),
            style = MaterialTheme.typography.titleMedium,
        )
    }
    Spacer(Modifier.height(12.dp))
    Text(
        text = ask.title,
        style = MaterialTheme.typography.headlineSmall,
        // No line cap: the body scrolls, the contract bounds the title's length, and the person agrees to this name.
        modifier = Modifier.testTag("sticker_import_title"),
    )
    Text(
        text = stringResource(R.string.sticker_import_by, ask.publisher),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = pluralStringResource(R.plurals.sticker_import_count, ask.count, ask.count),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.sticker_import_note, ask.callerLabel),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private const val SCRIM_ALPHA = 0.32f

/** How long the card must be on screen, in a focused window, before Add takes a tap. */
internal const val ARM_DELAY_MS = 500L

/** How long a check runs on the scrim alone before the card shows it, so a request that ends there flashes nothing. */
internal const val CHECKING_GRACE_MS = 450L

private val PREVIEW_ASK =
    StickerPackAsk(callerLabel = "Example Stickers", callerIcon = null, title = "Garden friends", publisher = "Example Studio", count = 24)

/** A caller's icon for the previews: a filled disc, as no launcher icon is at hand in a render. */
private fun previewIcon(): ImageBitmap =
    ImageBitmap(PREVIEW_ICON_PX, PREVIEW_ICON_PX).also { bitmap ->
        val half = PREVIEW_ICON_PX / 2f
        Canvas(bitmap).drawCircle(Offset(half, half), half, Paint().apply { color = Color(PREVIEW_ICON_COLOR) })
    }

private const val PREVIEW_ICON_PX = 128
private const val PREVIEW_ICON_COLOR = 0xFF2E7D32

/** The card at its longest: an icon beside the request line, and a caller, title and publisher at their 48 characters. */
private fun longestAsk() =
    StickerPackAsk(
        callerLabel = "Wonderfully Expressive Sticker Collections Maker",
        callerIcon = previewIcon(),
        title = "Garden Friends and Their Very Long Summer Holiday",
        publisher = "Example Illustration Studio and Partners Limited",
        count = StickerPackContract.MAX_STICKERS,
    )

@Preview
@Composable
fun StickerPackImportAskPreview() =
    KnitPreview { StickerPackImportScreenContent(PREVIEW_ASK, State.Asking(update = false), onAdd = {}, onDecline = {}) }

/** The update's card with every line at its longest: the worst case the layout audit squeezes. */
@Preview
@Composable
fun StickerPackImportLongestPreview() =
    KnitPreview { StickerPackImportScreenContent(longestAsk(), State.Asking(update = true), onAdd = {}, onDecline = {}) }

/** The longest card on a phone on its side, where the card has about 250 dp of height and its words scroll. */
@Preview
@Composable
fun StickerPackImportLandscapePreview() =
    KnitPreview { StickerPackImportScreenContent(longestAsk(), State.Asking(update = true), onAdd = {}, onDecline = {}) }

/** Storage opening or the held pack being read, first frame: the scrim alone, so a request that ends here flashes no card. */
@Preview
@Composable
fun StickerPackImportCheckingPreview() =
    KnitPreview { StickerPackImportScreenContent(PREVIEW_ASK, State.Checking, onAdd = {}, onDecline = {}) }

@Preview
@Composable
fun StickerPackImportAddingPreview() = KnitPreview { StickerPackImportScreenContent(PREVIEW_ASK, State.Adding, onAdd = {}, onDecline = {}) }
