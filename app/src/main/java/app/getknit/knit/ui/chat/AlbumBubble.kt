package app.getknit.knit.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.getknit.knit.R
import app.getknit.knit.mesh.ArrivingFile
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.ui.image.BlobImage
import app.getknit.knit.ui.image.thumbBitmap
import app.getknit.knit.ui.preview.PREVIEW_NOW
import app.getknit.knit.ui.preview.PreviewMedia
import coil3.compose.AsyncImage

/**
 * An album's pictures as one grid (ADR 2026-12.tpnz), shaped by the album's [count] ([albumGrid]) and drawn edge to edge in
 * its bubble like a single picture (ADR 2026-12.k5bq). [rows] are the album's rows this window holds; each tile draws the
 * row at its place, or a placeholder while that picture has not arrived. A tile reuses what a single picture's bubble
 * draws: the decoded picture, cropped to its cell; the ThumbHash while the bytes are on their way; the filter's hiding,
 * revealed tile by tile; the tap to download a picture only Bluetooth could bring; and a mark for bytes that will not
 * decode. A tap on a held, shown picture opens the viewer on it, swiping through the album's other held pictures.
 *
 * Past four pictures the last tile says how many more there are, and stands for them ([albumMoreTap]): its tap downloads
 * every one of them still waiting for a tap, and once none is, opens the viewer on the first of them it may show. It
 * never opens a picture the filter hides: [onOpen] is handed only pages it may show, and its start among them.
 */
@Composable
internal fun AlbumGrid(
    rows: List<ChatRow>,
    count: Int,
    onOpen: (row: ChatRow, pages: List<ChatRow>) -> Unit,
    onDownload: (hash: String) -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    arrivals: Map<String, ArrivingFile> = emptyMap(),
) {
    val grid = albumGrid(count)
    val byIndex = remember(rows) { rows.groupBy { it.album?.index }.mapValues { it.value.first() } }
    val viewable = albumViewable(rows)
    // The pictures the filter hid and the reader revealed, by hash: a tile's own tap, or the "+N" tile's over it.
    var revealed by remember { mutableStateOf(emptySet<String>()) }
    val description = pluralStringResource(R.plurals.chat_album_desc, count, count)
    Box(
        modifier
            .size(grid.width, grid.height)
            .semantics { contentDescription = description }
            .testTag("chat_album"),
    ) {
        for (tile in grid.tiles) {
            val row = byIndex[tile.index]
            // The "+N" tile's scrim takes its taps and says what they do: the picture under it draws no mark of its own.
            val covered = tile.index == grid.tiles.last().index && grid.more > 0
            Box(Modifier.offset(tile.x, tile.y).size(tile.width, tile.height)) {
                AlbumTileContent(
                    row = row,
                    covered = covered,
                    arrival = row?.attachmentHash?.let(arrivals::get),
                    revealed = row?.attachmentHash in revealed,
                    onReveal = { row?.attachmentHash?.let { revealed = revealed + it } },
                    // A tile revealed past the filter is not among the pages: it opens alone.
                    onOpen = {
                        row?.let {
                            onOpen(
                                it,
                                viewable.takeIf { pages -> pages.any { p -> p.attachmentHash == it.attachmentHash } } ?: listOf(it),
                            )
                        }
                    },
                    onDownload = onDownload,
                    onLongClick = onLongClick,
                )
                if (covered) {
                    AlbumMoreTile(
                        more = grid.more,
                        tap = albumMoreTap(rows, from = tile.index, arrivals = arrivals, revealed = revealed),
                        onOpen = onOpen,
                        onDownload = onDownload,
                        onReveal = { revealed = revealed + it },
                        onLongClick = onLongClick,
                    )
                }
            }
        }
    }
}

/** What a tap on an album's "+N" tile does ([albumMoreTap]). */
internal sealed interface AlbumMoreTap {
    /** Approves the download of [hashes], the pictures it stands for that wait for a tap (ADR 2026-10.js2p). */
    data class Download(
        val hashes: List<String>,
    ) : AlbumMoreTap

    /** Opens the viewer on [start], swiping through [pages], which always hold it. */
    data class Open(
        val start: ChatRow,
        val pages: List<ChatRow>,
    ) : AlbumMoreTap

    /** Reveals the picture [hash] the filter hid under the tile, as that tile's own tap would. */
    data class Reveal(
        val hash: String,
    ) : AlbumMoreTap

    /** Nothing to do yet: the pictures it stands for are still on their way. */
    data object None : AlbumMoreTap
}

/**
 * What the viewer swipes through from [rows]: every held picture the filter does not hide, in album order. Each picture
 * once: a forked sender can name one hash in two rows (the security review), and the viewer pages by place.
 */
internal fun albumViewable(rows: List<ChatRow>): List<ChatRow> =
    rows.filter { it.attachmentReady && !it.attachmentFlagged && it.attachmentHash != null }.distinctBy { it.attachmentHash }

/**
 * What a tap on the "+N" tile does: the tile at index [from] and every picture past it, which have no tile of their own.
 * First it downloads every one of them that waits for a tap, the tile's own picture included, since the scrim covers its
 * download mark. Then it opens the viewer on the first of them it may show, with every picture it may show as the pages.
 * A tile picture the filter hid is revealed first and then opens alone, as a tile's own tap does; past that, the viewer
 * opens on the album's first held picture. It never opens a picture [albumViewable] leaves out (a tile not revealed), and
 * never with no pages.
 */
internal fun albumMoreTap(
    rows: List<ChatRow>,
    from: Int,
    arrivals: Map<String, ArrivingFile> = emptyMap(),
    revealed: Set<String> = emptySet(),
): AlbumMoreTap {
    val rest = rows.filter { (it.album?.index ?: -1) >= from }.sortedBy { it.album?.index }
    val waiting = rest.filter { it.waitsForTap(arrivals) }.mapNotNull { it.attachmentHash }.distinct()
    val viewable = albumViewable(rows)
    val viewableHashes = viewable.mapTo(HashSet()) { it.attachmentHash }
    val firstShown = rest.firstOrNull { it.attachmentHash in viewableHashes }?.attachmentHash
    val hiddenTile = rows.firstOrNull { it.album?.index == from }?.takeIf { it.attachmentFlagged && it.attachmentHash != null }
    val hiddenHash = hiddenTile?.attachmentHash
    return when {
        waiting.isNotEmpty() -> AlbumMoreTap.Download(waiting)
        firstShown != null -> AlbumMoreTap.Open(viewable.first { it.attachmentHash == firstShown }, viewable)
        hiddenHash != null && hiddenHash !in revealed -> AlbumMoreTap.Reveal(hiddenHash)
        hiddenTile != null && hiddenTile.attachmentReady -> AlbumMoreTap.Open(hiddenTile, listOf(hiddenTile))
        viewable.isNotEmpty() -> AlbumMoreTap.Open(viewable.first(), viewable)
        else -> AlbumMoreTap.None
    }
}

/** Whether this picture waits for the reader's tap before its bytes are fetched, and none are arriving yet. */
private fun ChatRow.waitsForTap(arrivals: Map<String, ArrivingFile>): Boolean {
    val hash = attachmentHash ?: return false
    return !attachmentReady && !attachmentFlagged && attachmentAwaitsTap && arrivals[hash] == null
}

/**
 * The "+N" over an album's last tile: a scrim saying how many pictures it stands for, with a download mark while any of
 * them waits for a tap, or the filter's mark while the picture under it is hidden. It takes a tap only when [tap] has
 * something to do, so a reader using TalkBack is never offered an action that does nothing; its long-press is the
 * bubble's menu either way.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumMoreTile(
    more: Int,
    tap: AlbumMoreTap,
    onOpen: (row: ChatRow, pages: List<ChatRow>) -> Unit,
    onDownload: (hash: String) -> Unit,
    onReveal: (hash: String) -> Unit,
    onLongClick: () -> Unit,
) {
    val label =
        when (tap) {
            is AlbumMoreTap.Download -> pluralStringResource(R.plurals.chat_album_download_rest, tap.hashes.size, tap.hashes.size)
            is AlbumMoreTap.Open -> stringResource(R.string.chat_view_photo)
            is AlbumMoreTap.Reveal -> stringResource(R.string.media_reveal)
            AlbumMoreTap.None -> null
        }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .then(
                if (tap == AlbumMoreTap.None) {
                    Modifier
                } else {
                    Modifier.combinedClickable(
                        onClickLabel = label,
                        onClick = {
                            when (tap) {
                                is AlbumMoreTap.Download -> tap.hashes.forEach(onDownload)
                                is AlbumMoreTap.Open -> onOpen(tap.start, tap.pages)
                                is AlbumMoreTap.Reveal -> onReveal(tap.hash)
                                AlbumMoreTap.None -> Unit
                            }
                        },
                        onLongClick = onLongClick,
                    )
                },
            ).testTag("chat_album_more_tile"),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            when (tap) {
                is AlbumMoreTap.Download -> {
                    Icon(Icons.Filled.Download, contentDescription = null, tint = Color.White)
                }

                is AlbumMoreTap.Reveal -> {
                    Icon(Icons.Filled.VisibilityOff, contentDescription = null, tint = Color.White)
                }

                else -> {}
            }
            Text(
                stringResource(R.string.chat_album_more, more),
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                modifier = Modifier.testTag("chat_album_more"),
            )
        }
    }
}

/**
 * One cell of [AlbumGrid]: the picture at its place, cropped to fill it, or what stands in for it. It takes a tap only
 * when the tap does something (reveal, open, download), so a picture still on its way is no button to TalkBack; its
 * long-press then falls to the bubble's own menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumTileContent(
    row: ChatRow?,
    covered: Boolean,
    arrival: ArrivingFile?,
    revealed: Boolean,
    onReveal: () -> Unit,
    onOpen: () -> Unit,
    onDownload: (hash: String) -> Unit,
    onLongClick: () -> Unit,
) {
    val hash = row?.attachmentHash
    var failed by remember(hash) { mutableStateOf(false) }
    val hidden = row != null && row.attachmentFlagged && !revealed
    val held = row?.takeIf { it.attachmentReady && !failed }
    val image = held?.attachmentHash?.let { BlobImage(it, held.attachmentMime, held.attachmentKey) }
    val placeholder = remember(row?.thumb) { row?.thumb?.let(::thumbBitmap) }
    // A picture only Bluetooth could bring waits for a tap (ADR 2026-10.js2p), unless its bytes are already arriving.
    val waiting = row != null && hash != null && image == null && !hidden
    val awaitsTap = waiting && row.attachmentAwaitsTap && arrival == null
    val waitingLabel = stringResource(R.string.chat_album_photo_waiting)
    val tapLabel =
        when {
            covered -> null
            hidden -> stringResource(R.string.media_reveal)
            image != null -> stringResource(R.string.chat_view_photo)
            awaitsTap -> stringResource(R.string.chat_attachment_download_action)
            else -> null
        }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .then(
                    if (tapLabel == null) {
                        Modifier
                    } else {
                        Modifier.combinedClickable(
                            onClickLabel = tapLabel,
                            onClick = {
                                when {
                                    hidden -> onReveal()
                                    image != null -> onOpen()
                                    awaitsTap -> onDownload(checkNotNull(hash))
                                }
                            },
                            onLongClick = onLongClick,
                        )
                    },
                ).testTag("chat_album_tile"),
        contentAlignment = Alignment.Center,
    ) {
        when {
            row == null -> {
                Box(Modifier.fillMaxSize().semantics { contentDescription = waitingLabel })
            }

            hidden -> {
                if (!covered) Icon(Icons.Filled.VisibilityOff, contentDescription = stringResource(R.string.moderation_image_hidden))
            }

            image != null -> {
                // A preview's picture comes from its handler in the same frame: drawn settled, as the single picture's is.
                val inspecting = LocalInspectionMode.current
                var decoded by remember(hash) { mutableStateOf(inspecting) }
                AsyncImage(
                    model = image,
                    contentDescription = stringResource(R.string.chat_attachment_image_desc),
                    // Cropped to its cell (ADR 2026-12.tpnz); the viewer opens it whole.
                    contentScale = ContentScale.Crop,
                    onSuccess = { decoded = true },
                    onError = { failed = true },
                    modifier = Modifier.fillMaxSize(),
                )
                if (!decoded && !covered) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }

            failed -> {
                if (!covered) {
                    Icon(
                        Icons.Filled.BrokenImage,
                        contentDescription = stringResource(R.string.chat_attachment_unavailable),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            else -> {
                if (placeholder != null) {
                    Image(
                        bitmap = placeholder,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.Low,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // Under the "+N" scrim, the scrim's own mark says what a tap does.
                when {
                    covered -> {}

                    awaitsTap -> {
                        Icon(
                            Icons.Filled.Download,
                            contentDescription = stringResource(R.string.chat_attachment_download_action),
                            tint = if (placeholder != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    else -> {
                        ArrivalIndicator(
                            key = hash,
                            arrival = arrival,
                            size = 20.dp,
                            color = if (placeholder != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            stopped = row.attachmentWait.stopped,
                        )
                    }
                }
            }
        }
    }
}

/** The state a preview album's picture is in. */
private enum class PreviewTile { Held, Arriving, Hidden, WaitsForTap }

/** An album of [count] pictures as [MessageBubble] draws it; [tiles] by index, a missing index not yet arrived. */
@Composable
private fun PreviewAlbum(
    count: Int,
    tiles: Map<Int, PreviewTile>,
    mine: Boolean = false,
    caption: String = "",
) {
    val rows =
        tiles.entries.sortedBy { it.key }.map { (index, state) ->
            ChatRow(
                id = "album-$index",
                body = if (index == tiles.keys.max()) caption else "",
                mine = mine,
                senderName = "Ada Lovelace",
                senderNodeId = "node-ada",
                avatarHash = null,
                sentAt = PREVIEW_NOW - 3 * 60_000L + index,
                received = true,
                read = mine,
                attachmentHash = "preview-album-$index",
                attachmentMime = "image/jpeg",
                attachmentReady = state == PreviewTile.Held || state == PreviewTile.Hidden,
                attachmentFlagged = state == PreviewTile.Hidden,
                attachmentAwaitsTap = state == PreviewTile.WaitsForTap,
                attachmentSize = if (state == PreviewTile.WaitsForTap) 2_400_000L else null,
                album = Album.of(PREVIEW_ALBUM_ID, index, count),
            )
        }
    val album = AlbumItem(rows)
    PreviewMedia {
        MessageBubble(
            row = album.anchor,
            now = PREVIEW_NOW,
            showSenderName = !mine,
            album = album,
            onImageClick = {},
            onOpenProfile = {},
            onReact = { _, _ -> },
            onDelete = {},
            onBlock = {},
            onCopy = {},
        )
    }
}

private const val PREVIEW_ALBUM_ID = 0x5EED

/** Two photos sent together (ADR 2026-12.tpnz): side by side, the time and ticks on the grid. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleAlbumTwoPreview() = PreviewAlbum(count = 2, tiles = mapOf(0 to PreviewTile.Held, 1 to PreviewTile.Held), mine = true)

/** Three photos with a caption that wraps to the grid's width: one tall on the left, two stacked on the right. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleAlbumThreeCaptionPreview() =
    PreviewAlbum(
        count = 3,
        tiles = mapOf(0 to PreviewTile.Held, 1 to PreviewTile.Held, 2 to PreviewTile.Held),
        caption = "The ridge at sunrise, the hut, and the long way down before the cloud came in over the valley",
    )

/**
 * Four photos in every state a tile has: held, one the filter hides until tapped, one only Bluetooth could bring waiting
 * for a tap, and one not arrived at all.
 */
@Preview(showBackground = true)
@Composable
fun MessageBubbleAlbumFourStatesPreview() =
    PreviewAlbum(
        count = 4,
        tiles = mapOf(0 to PreviewTile.Held, 1 to PreviewTile.Hidden, 3 to PreviewTile.WaitsForTap),
    )

/** Seven photos: the fourth tile says three more, with the download mark while those wait for a tap. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleAlbumMorePreview() =
    PreviewAlbum(
        count = 7,
        tiles = (0 until 7).associateWith { if (it < 3) PreviewTile.Held else PreviewTile.WaitsForTap },
        caption = "Day two",
    )

/** Seven photos still on their way: placeholders, and "+3" with nothing to do yet. */
@Preview(showBackground = true)
@Composable
fun MessageBubbleAlbumArrivingPreview() =
    PreviewAlbum(count = 7, tiles = mapOf(0 to PreviewTile.Arriving, 2 to PreviewTile.Arriving, 6 to PreviewTile.Arriving))
