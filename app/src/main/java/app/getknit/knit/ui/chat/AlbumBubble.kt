package app.getknit.knit.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.unit.dp
import app.getknit.knit.R
import app.getknit.knit.mesh.ArrivingFile
import app.getknit.knit.ui.image.BlobImage
import app.getknit.knit.ui.image.thumbBitmap
import coil3.compose.AsyncImage

/**
 * An album's pictures as one grid (ADR 2026-12.tpnz), shaped by the album's [count] ([albumGrid]) and drawn edge to edge in
 * its bubble like a single picture (ADR 2026-12.k5bq). [rows] are the album's rows this window holds; each tile draws the
 * row at its place, or a placeholder while that picture has not arrived. A tile reuses what a single picture's bubble
 * draws: the decoded picture, cropped to its cell; the ThumbHash while the bytes are on their way; the filter's hiding,
 * revealed tile by tile; the tap to download a picture only Bluetooth could bring; and a mark for bytes that will not
 * decode. A tap on a held, shown picture opens the viewer on it, swiping through the album's other held pictures.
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
    // What the viewer swipes through: every held picture the filter does not hide, in album order.
    // Each picture once: a forked sender can name one hash in two rows (the security review), and the viewer pages by place.
    val viewable =
        rows.filter { it.attachmentReady && !it.attachmentFlagged && it.attachmentHash != null }.distinctBy { it.attachmentHash }
    val description = pluralStringResource(R.plurals.chat_album_desc, count, count)
    Box(
        modifier
            .size(grid.width, grid.height)
            .semantics { contentDescription = description }
            .testTag("chat_album"),
    ) {
        for (tile in grid.tiles) {
            val row = byIndex[tile.index]
            Box(Modifier.offset(tile.x, tile.y).size(tile.width, tile.height)) {
                AlbumTileContent(
                    row = row,
                    arrival = row?.attachmentHash?.let(arrivals::get),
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
                if (tile.index == grid.tiles.last().index && grid.more > 0) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.45f))
                            .combinedClickable(
                                onClick = { (row ?: rows.lastOrNull())?.let { onOpen(it, viewable) } },
                                onLongClick = onLongClick,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.chat_album_more, grid.more),
                            style = MaterialTheme.typography.headlineSmall,
                            color = Color.White,
                            modifier = Modifier.testTag("chat_album_more"),
                        )
                    }
                }
            }
        }
    }
}

/** One cell of [AlbumGrid]: the picture at its place, cropped to fill it, or what stands in for it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumTileContent(
    row: ChatRow?,
    arrival: ArrivingFile?,
    onOpen: () -> Unit,
    onDownload: (hash: String) -> Unit,
    onLongClick: () -> Unit,
) {
    val hash = row?.attachmentHash
    var revealed by remember(hash) { mutableStateOf(false) }
    var failed by remember(hash) { mutableStateOf(false) }
    val hidden = row != null && row.attachmentFlagged && !revealed
    val held = row?.takeIf { it.attachmentReady && !failed }
    val image = held?.attachmentHash?.let { BlobImage(it, held.attachmentMime, held.attachmentKey) }
    val placeholder = remember(row?.thumb) { row?.thumb?.let(::thumbBitmap) }
    // A picture only Bluetooth could bring waits for a tap (ADR 2026-10.js2p), unless its bytes are already arriving.
    val waiting = row != null && hash != null && image == null && !hidden
    val awaitsTap = waiting && row.attachmentAwaitsTap && arrival == null
    val waitingLabel = stringResource(R.string.chat_album_photo_waiting)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .combinedClickable(
                    onClickLabel = if (image != null && !hidden) stringResource(R.string.chat_view_photo) else null,
                    onClick = {
                        when {
                            hidden -> revealed = true
                            image != null -> onOpen()
                            awaitsTap -> onDownload(checkNotNull(hash))
                        }
                    },
                    onLongClick = onLongClick,
                ).testTag("chat_album_tile"),
        contentAlignment = Alignment.Center,
    ) {
        when {
            row == null -> {
                Box(Modifier.fillMaxSize().semantics { contentDescription = waitingLabel })
            }

            hidden -> {
                Icon(Icons.Filled.VisibilityOff, contentDescription = stringResource(R.string.moderation_image_hidden))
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
                if (!decoded) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }

            failed -> {
                Icon(
                    Icons.Filled.BrokenImage,
                    contentDescription = stringResource(R.string.chat_attachment_unavailable),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                if (awaitsTap) {
                    Icon(
                        Icons.Filled.Download,
                        contentDescription = stringResource(R.string.chat_attachment_download_action),
                        tint = if (placeholder != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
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
