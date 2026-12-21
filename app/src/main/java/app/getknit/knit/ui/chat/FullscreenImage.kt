package app.getknit.knit.ui.chat

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.getknit.knit.R
import app.getknit.knit.ui.image.BlobImage
import coil3.compose.AsyncImage

/**
 * A tapped attachment plus the bubble metadata the fullscreen viewer shows in its top bar. [pages] are the pictures a
 * swipe moves between — an album's held pictures in order (ADR 2026-12.tpnz), or [image] alone — and the viewer opens on
 * [image]. The viewer draws [pages] and nothing else: [image] is only where it starts, so a start that is not among the
 * pages (a picture the content filter hides) is never drawn, and no pages at all draws nothing.
 */
internal data class FullscreenImage(
    val image: BlobImage,
    val mine: Boolean,
    val senderName: String,
    val sentAt: Long,
    val pages: List<BlobImage> = listOf(image),
)

/**
 * Fullscreen, pinch-to-zoom/pan viewer for a tapped image. The top bar floats white over the black
 * backdrop, Signal-style: a back arrow (left) dismisses it, the sender ("You"/peer) and relative send
 * time sit in the middle, and an overflow menu (right) offers Save, and Show in chat where the viewer was opened
 * from outside the thread ("Media, links and files", ADR 2026-11.dgvf); back press / outside tap also dismiss.
 */
@Composable
internal fun FullscreenImageViewer(
    fullscreen: FullscreenImage,
    now: Long,
    onDismiss: () -> Unit,
    // Saves the picture on screen: the one tapped, or the page an album's swipe reached.
    onSave: (BlobImage) -> Unit,
    onShowInChat: (() -> Unit)? = null,
) {
    // Only the pages: an album opened with none (every picture hidden or on its way) shows nothing, never its start.
    val pages = fullscreen.pages
    if (pages.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var menuOpen by remember { mutableStateOf(false) }
        val pager = rememberPagerState(initialPage = pages.indexOf(fullscreen.image).coerceAtLeast(0)) { pages.size }
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.96f)),
            contentAlignment = Alignment.Center,
        ) {
            // One picture is one page with no swipe; an album's pictures swipe, each zooming on its own (ADR 2026-12.tpnz).
            HorizontalPager(
                state = pager,
                userScrollEnabled = pages.size > 1,
                // By place, never by hash: a forked sender can repeat one picture in an album, and a key used twice throws.
                modifier = Modifier.fillMaxSize().testTag("viewer_pager"),
            ) { page -> ZoomablePicture(pages[page]) }
            if (pages.size > 1) {
                Text(
                    text = stringResource(R.string.chat_album_page, pager.currentPage + 1, pages.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 16.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("viewer_page"),
                )
            }
            Row(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = Color.White,
                    )
                }
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text =
                            if (fullscreen.mine) {
                                stringResource(R.string.chat_self_name)
                            } else {
                                fullscreen.senderName
                            },
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text =
                            relativeTime(
                                fullscreen.sentAt,
                                now,
                                stringResource(R.string.chat_time_just_now),
                            ),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.7f),
                        maxLines = 1,
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.chat_more_options),
                            tint = Color.White,
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_save)) },
                            leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onSave(pages[pager.currentPage.coerceIn(pages.indices)])
                            },
                        )
                        onShowInChat?.let { show ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.media_show_in_chat)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Chat, contentDescription = null) },
                                modifier = Modifier.testTag("viewer_show_in_chat"),
                                onClick = {
                                    menuOpen = false
                                    show()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One picture of the viewer, pinch to zoom and pan; a swipe at its own size goes to the pager. */
@Composable
private fun ZoomablePicture(image: BlobImage) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transformState =
        rememberTransformableState { _, zoomChange, panChange, _ ->
            scale = (scale * zoomChange).coerceIn(1f, 5f)
            offset = if (scale > 1f) offset + panChange else Offset.Zero
        }
    AsyncImage(
        model = image,
        contentDescription = stringResource(R.string.chat_image_viewer_desc),
        contentScale = ContentScale.Fit,
        modifier =
            Modifier
                .fillMaxSize()
                // A pan at the picture's own size is the pager's swipe, never the picture's.
                .transformable(transformState, canPan = { scale > 1f })
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                ),
    )
}

internal fun relativeTime(
    sentAt: Long,
    now: Long,
    justNow: String,
): String {
    // DateUtils renders anything under a minute (and any slight clock skew into the future) as
    // "0 minutes ago"; show a friendlier "Just now" instead.
    if (now - sentAt < DateUtils.MINUTE_IN_MILLIS) return justNow
    return DateUtils
        .getRelativeTimeSpanString(
            sentAt,
            now,
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
}
