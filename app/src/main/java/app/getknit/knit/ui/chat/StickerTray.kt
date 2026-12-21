package app.getknit.knit.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.getknit.knit.R
import app.getknit.knit.data.sticker.HeldStickerPack
import app.getknit.knit.data.sticker.PackStickerItem
import app.getknit.knit.data.sticker.Sticker
import app.getknit.knit.ui.image.BlobImage
import app.getknit.knit.ui.image.PackStickerImage
import app.getknit.knit.ui.preview.KnitPreview
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * What the chat hands the sticker tray and the bubbles (ADR 2026-11.rk6d): the long-press menu's [actions], the tray's
 * lists as flows the open tray alone collects, and the sends a tap makes — the screen's, which add the reply being
 * drafted. [packs] are the sticker packs other apps handed Knit and [onSendPack] sends one of their stickers (ADR
 * 2026-12.xhy9); each pack is a tab of its own.
 */
class StickerUi(
    val actions: StickerActions,
    val saved: Flow<List<Sticker>>,
    val recent: Flow<List<Sticker>>,
    val onSend: (Sticker) -> Unit,
    val packs: Flow<List<HeldStickerPack>> = flowOf(emptyList()),
    val onSendPack: (PackStickerItem) -> Unit = {},
)

/**
 * The tray's tabs: [Saved], [Recent], then a [Pack] per pack held (ADR 2026-12.xhy9). [key] is what the tray remembers
 * across a configuration change, a plain string so it saves, and the tab's test tag.
 */
sealed interface StickerTab {
    val key: String

    data object Saved : StickerTab {
        override val key = "saved"
    }

    data object Recent : StickerTab {
        override val key = "recent"
    }

    data class Pack(
        val pack: HeldStickerPack,
    ) : StickerTab {
        override val key = "pack:${pack.packKey}"
    }
}

/** The composer's sticker button, at the start of the field: opens the tray. The trailing buttons' shape and inset. */
@Composable
internal fun StickerTrayButton(onClick: () -> Unit) {
    Box(
        modifier =
            Modifier
                .size(48.dp)
                .testTag("chat_stickers")
                .clip(CircleShape)
                // The label rides the icon's contentDescription, as on the paperclip, so TalkBack reads it once.
                .clickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.EmojiEmotions,
            contentDescription = stringResource(R.string.sticker_tray_title),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * The sticker tray (ADR 2026-11.rk6d): the stickers the user saved and the ones this phone sent lately. In the chat's
 * window ([InWindowSheet]) so the keyboard stays up, as the emoji sheet does. A tap sends the sticker and leaves the
 * tray open for the next one; the lists are collected only while it is open.
 */
@Composable
internal fun StickerTraySheet(
    stickers: StickerUi,
    onDismiss: () -> Unit,
) {
    val saved by stickers.saved.collectAsStateWithLifecycle(initialValue = null)
    val recent by stickers.recent.collectAsStateWithLifecycle(initialValue = null)
    val packs by stickers.packs.collectAsStateWithLifecycle(initialValue = null)
    InWindowSheet(
        paneTitle = stringResource(R.string.sticker_tray_title),
        onDismiss = onDismiss,
        modifier = Modifier.testTag("sticker_tray"),
    ) {
        StickerTraySheetContent(
            saved = saved,
            recent = recent,
            savedHashes = stickers.actions.savedHashes,
            onSend = stickers.onSend,
            onSave = stickers.actions.onSave,
            onRemove = stickers.actions.onRemove,
            packs = packs,
            onSendPack = stickers.onSendPack,
        )
    }
}

/**
 * The tray's body, stateless apart from the tab and an open cell menu: [saved], [recent] and [packs] are null until
 * their first read, and until all three are read the tray draws nothing in its height and picks no tab. It opens on
 * Saved, or on Recent when nothing is saved and something was sent, or on the first pack when both are empty;
 * [initialTab] (a [StickerTab.key]) exists for the previews. A long-press on a saved or recent cell offers Remove from
 * stickers on a saved one, else Save sticker. Each pack held is a tab named by the pack's own title, and its cells only
 * send: a pack sticker is always there, so there is nothing to keep.
 */
@Composable
internal fun StickerTraySheetContent(
    saved: List<Sticker>?,
    recent: List<Sticker>?,
    savedHashes: Set<String>,
    onSend: (Sticker) -> Unit,
    onSave: (Sticker) -> Unit,
    onRemove: (plainHash: String) -> Unit,
    modifier: Modifier = Modifier,
    initialTab: String? = null,
    packs: List<HeldStickerPack>? = emptyList(),
    onSendPack: (PackStickerItem) -> Unit = {},
) {
    var chosen by rememberSaveable { mutableStateOf(initialTab) }
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .fillMaxHeight(TRAY_HEIGHT_FRACTION),
    ) {
        // Nothing, tab row included, until all three lists are read. Drawn early, an empty Saved said "no saved
        // stickers" and then jumped to the first pack once the packs landed, and the two-tab row became a scrolling
        // one under the finger. The tray keeps its height meanwhile, so nothing below it moves.
        if (saved == null || recent == null || packs == null) return@Column
        val tabs = listOf(StickerTab.Saved, StickerTab.Recent) + packs.map(StickerTab::Pack)
        val tab =
            tabs.firstOrNull { it.key == chosen } ?: when {
                saved.isNotEmpty() -> StickerTab.Saved
                recent.isNotEmpty() -> StickerTab.Recent
                packs.isNotEmpty() -> StickerTab.Pack(packs.first())
                else -> StickerTab.Saved
            }
        StickerTabs(tabs = tabs, selected = tab, onSelect = { chosen = it.key })
        if (tab is StickerTab.Pack) {
            PackGrid(tab.pack.stickers, onSendPack)
            return@Column
        }
        val shown = if (tab == StickerTab.Saved) saved else recent
        when {
            shown.isEmpty() -> {
                Text(
                    text = stringResource(if (tab == StickerTab.Saved) R.string.sticker_saved_empty else R.string.sticker_recent_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 32.dp, vertical = 48.dp)
                            .testTag("sticker_empty"),
                )
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(CELL_MIN),
                    modifier = Modifier.fillMaxSize().testTag("sticker_grid"),
                    contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(shown, key = { it.plainHash }) { sticker ->
                        StickerCell(
                            sticker = sticker,
                            saved = sticker.plainHash in savedHashes,
                            onSend = { onSend(sticker) },
                            onSave = { onSave(sticker) },
                            onRemove = { onRemove(sticker.plainHash) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The tray's tab row. Saved and Recent alone fill the row as before; with packs it scrolls, each pack's tab its own
 * title, so a long one or a dozen packs never squeeze the rest.
 */
@Composable
private fun StickerTabs(
    tabs: List<StickerTab>,
    selected: StickerTab,
    onSelect: (StickerTab) -> Unit,
) {
    val index = tabs.indexOf(selected)
    val content: @Composable () -> Unit = {
        tabs.forEach { entry ->
            Tab(
                selected = entry == selected,
                onClick = { onSelect(entry) },
                text = { Text(tabLabel(entry), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag(if (entry is StickerTab.Pack) "sticker_tab_pack" else "sticker_tab_${entry.key}"),
            )
        }
    }
    if (tabs.size <= 2) {
        PrimaryTabRow(selectedTabIndex = index, tabs = content)
    } else {
        PrimaryScrollableTabRow(selectedTabIndex = index, edgePadding = 0.dp, tabs = content)
    }
}

@Composable
private fun tabLabel(tab: StickerTab): String =
    when (tab) {
        StickerTab.Saved -> stringResource(R.string.sticker_tab_saved)
        StickerTab.Recent -> stringResource(R.string.sticker_tab_recent)
        is StickerTab.Pack -> tab.pack.title
    }

/** A pack's stickers, in the pack's own order: a tap sends. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PackGrid(
    pack: List<PackStickerItem>,
    onSend: (PackStickerItem) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(CELL_MIN),
        modifier = Modifier.fillMaxSize().testTag("sticker_pack_grid"),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(pack, key = { it.stickerId }) { sticker ->
            val label = sticker.label
            val sendLabel = stringResource(R.string.sticker_send)
            Box(
                modifier =
                    Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp))
                        // A long-press keeps a plain click's tap from sending what a person held to see a menu, as the
                        // other tabs offer one; there is nothing to keep, so it does nothing.
                        .combinedClickable(onClick = { onSend(sticker) }, onLongClick = {}, hapticFeedbackEnabled = false)
                        // One node TalkBack reads by name and sends with a tap, offering no long-press that does nothing.
                        .clearAndSetSemantics {
                            contentDescription = label
                            role = Role.Button
                            testTag = "sticker_pack_cell"
                            onClick(label = sendLabel) {
                                onSend(sticker)
                                true
                            }
                        }.padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = PackStickerImage(sticker.packKey, sticker.stickerId, sticker.mime),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().stickerOutline(stickerOutlineColor()),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerCell(
    sticker: Sticker,
    saved: Boolean,
    onSend: () -> Unit,
    onSave: () -> Unit,
    onRemove: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val keepLabel = stringResource(if (saved) R.string.chat_action_remove_sticker else R.string.chat_action_save_sticker)
    Box(
        modifier =
            Modifier
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.sticker_send),
                    onClick = onSend,
                    onLongClickLabel = keepLabel,
                    onLongClick = { menuOpen = true },
                ).padding(6.dp)
                .testTag("sticker_cell"),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = BlobImage(sticker.blobHash, sticker.mime, sticker.blobKey),
            contentDescription = stringResource(R.string.sticker_label),
            contentScale = ContentScale.Fit,
            // The tray's sheet is dark in a dark theme too: the same outline the chat draws.
            modifier = Modifier.fillMaxSize().stickerOutline(stickerOutlineColor()),
        )
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(keepLabel) },
                onClick = {
                    menuOpen = false
                    if (saved) onRemove() else onSave()
                },
                modifier = Modifier.testTag("sticker_cell_keep"),
            )
        }
    }
}

/** The smallest grid cell: four across a 360 dp phone. */
private val CELL_MIN = 80.dp

/** As the emoji sheet: tall enough for a few rows over the keyboard. */
private const val TRAY_HEIGHT_FRACTION = 0.6f

// The previews carry no blob bytes, so each cell draws empty: they show the tray's frame, tabs and empty states.
private val PREVIEW_STICKERS =
    List(6) { Sticker(plainHash = "p$it", blobHash = "b$it", blobKey = null, mime = "image/webp", animated = false) }

@Preview
@Composable
fun StickerTrayEmptyPreview() =
    KnitPreview {
        StickerTraySheetContent(
            saved = emptyList(),
            recent = emptyList(),
            savedHashes = emptySet(),
            onSend = {},
            onSave = {},
            onRemove = {},
        )
    }

@Preview
@Composable
fun StickerTraySavedPreview() =
    KnitPreview {
        StickerTraySheetContent(
            saved = PREVIEW_STICKERS,
            recent = emptyList(),
            savedHashes = PREVIEW_STICKERS.map { it.plainHash }.toSet(),
            onSend = {},
            onSave = {},
            onRemove = {},
        )
    }

// Two packs with no bytes behind them, so each cell draws empty: the preview shows the scrolling tabs and the grid.
private val PREVIEW_PACKS =
    listOf("Garden friends" to "Example Studio", "Very long sticker pack title" to "Someone").mapIndexed { p, (title, publisher) ->
        HeldStickerPack(
            packKey = "com.example/p$p",
            callerPackage = "com.example",
            callerLabel = "Example stickers",
            packId = "p$p",
            version = 1,
            title = title,
            publisher = publisher,
            stickers = List(6) { PackStickerItem("com.example/p$p", "s$it", "Sticker $it", "image/webp", animated = false) },
        )
    }

@Preview
@Composable
fun StickerTrayPackPreview() =
    KnitPreview {
        StickerTraySheetContent(
            saved = emptyList(),
            recent = emptyList(),
            savedHashes = emptySet(),
            onSend = {},
            onSave = {},
            onRemove = {},
            packs = PREVIEW_PACKS,
        )
    }
