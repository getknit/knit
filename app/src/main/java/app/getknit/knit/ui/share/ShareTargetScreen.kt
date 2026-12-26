package app.getknit.knit.ui.share

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.getknit.knit.R
import app.getknit.knit.ui.chatlist.ChatListViewModel
import app.getknit.knit.ui.chatlist.ConversationListItem
import app.getknit.knit.ui.chatlist.ConversationRow
import app.getknit.knit.ui.components.BarTitle
import app.getknit.knit.ui.preview.KnitPreview
import app.getknit.knit.ui.preview.PREVIEW_NOW
import app.getknit.knit.ui.util.rememberCurrentTimeMillis
import org.koin.androidx.compose.koinViewModel

/**
 * The share-sheet destination picker: when another app shares text/an image into Knit, tap a
 * conversation — the Nearby room, a group, or an existing DM — to open it with the shared content
 * staged in the draft. The target list reuses [ChatListViewModel]'s conversation rows (so it shows
 * Nearby + active groups + DMs with history); [onPick] receives the chosen conversation id, and
 * [onBack] (UI or hardware Back) abandons the share. A [fileOnly] share lists only the DMs and groups, the
 * only threads a file can go to (ADR 2026-09.qq2r).
 */
@Composable
fun ShareTargetScreen(
    onBack: () -> Unit,
    onPick: (conversationId: String) -> Unit,
    fileOnly: Boolean = false,
    viewModel: ChatListViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // A ticking clock so each row's relative timestamp recomposes as time passes (see ChatListScreen).
    val now by rememberCurrentTimeMillis()

    // Hardware Back must also clear the inbox, else a lingering payload would prefill the next chat.
    BackHandler(onBack = onBack)

    ShareTargetScreenContent(
        conversations = state.conversations,
        fileOnly = fileOnly,
        now = now,
        onBack = onBack,
        onPick = onPick,
    )
}

/**
 * The rows a share can go to. A file reaches only a DM or a group, so a [fileOnly] share drops every room, the
 * Meshtastic room among them; the chat still refuses one on its own, this only stops offering it.
 */
internal fun shareTargets(
    conversations: List<ConversationRow>,
    fileOnly: Boolean,
): List<ConversationRow> = if (fileOnly) conversations.filterNot { it.isRoom } else conversations

@Composable
internal fun ShareTargetScreenContent(
    conversations: List<ConversationRow>,
    now: Long,
    fileOnly: Boolean = false,
    onBack: () -> Unit,
    onPick: (conversationId: String) -> Unit,
    // The push-to-talk button's chat is picked from the same list (`PttTargetScreen`), under its own words.
    title: String = stringResource(R.string.share_target_title),
    tag: String = "screen_share_target",
    // Said in place of an empty list; null says nothing, as while the list is still loading.
    emptyText: String? = null,
) {
    Scaffold(
        modifier = Modifier.testTag(tag),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                title = { BarTitle(title) },
            )
        },
    ) { padding ->
        val targets = shareTargets(conversations, fileOnly)
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            if (targets.isEmpty() && emptyText != null) {
                item {
                    Text(
                        text = emptyText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp).testTag("share_target_empty"),
                    )
                }
            }
            items(targets, key = { it.id }) { row ->
                ConversationListItem(row = row, now = now, onClick = { onPick(row.id) })
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun ShareTargetScreenPreview() =
    KnitPreview {
        ShareTargetScreenContent(
            conversations =
                listOf(
                    ConversationRow(
                        id = "room",
                        title = "Nearby",
                        avatarHash = null,
                        isRoom = true,
                        isGroup = false,
                        lastPreview = "Anyone at the north gate?",
                        lastMessageAt = PREVIEW_NOW - 3 * 60_000L,
                        unreadCount = 0,
                    ),
                    ConversationRow(
                        id = "group-1",
                        title = "Hiking Crew",
                        avatarHash = null,
                        isRoom = false,
                        isGroup = true,
                        lastPreview = "Lena: bringing the trail map",
                        lastMessageAt = PREVIEW_NOW - 60 * 60_000L,
                        unreadCount = 0,
                    ),
                    ConversationRow(
                        id = "dm-1",
                        title = "Ada Lovelace",
                        avatarHash = null,
                        isRoom = false,
                        isGroup = false,
                        lastPreview = "See you at the meetup tonight!",
                        lastMessageAt = PREVIEW_NOW - 5 * 60_000L,
                        unreadCount = 2,
                    ),
                ),
            now = PREVIEW_NOW,
            onBack = {},
            onPick = {},
        )
    }
