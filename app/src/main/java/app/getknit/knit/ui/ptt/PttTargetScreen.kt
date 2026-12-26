package app.getknit.knit.ui.ptt

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.getknit.knit.R
import app.getknit.knit.ui.chatlist.ChatListViewModel
import app.getknit.knit.ui.preview.KnitPreview
import app.getknit.knit.ui.preview.PREVIEW_NOW
import app.getknit.knit.ui.share.ShareTargetScreenContent
import app.getknit.knit.ui.util.rememberCurrentTimeMillis
import org.koin.androidx.compose.koinViewModel

/**
 * Which chat the push-to-talk button's voice notes go to (GitHub #71): the share picker's list of DMs and groups, off the
 * chat list's own rows, so a request or a blocked chat is never offered. Like the share picker, a visit counts as one to
 * the chat list for the What's new card.
 */
@Composable
fun PttTargetScreen(
    onBack: () -> Unit,
    onPick: (conversationId: String) -> Unit,
    viewModel: ChatListViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val now by rememberCurrentTimeMillis()
    ShareTargetScreenContent(
        conversations = state.conversations,
        now = now,
        fileOnly = true,
        title = stringResource(R.string.ptt_target_title),
        tag = PTT_TARGET_TAG,
        emptyText = stringResource(R.string.ptt_target_empty).takeUnless { state.isLoading },
        onBack = onBack,
        onPick = onPick,
    )
}

internal const val PTT_TARGET_TAG = "screen_ptt_target"

@Preview(showBackground = true)
@Composable
fun PttTargetScreenEmptyPreview() =
    KnitPreview {
        ShareTargetScreenContent(
            conversations = emptyList(),
            now = PREVIEW_NOW,
            fileOnly = true,
            title = stringResource(R.string.ptt_target_title),
            tag = PTT_TARGET_TAG,
            emptyText = stringResource(R.string.ptt_target_empty),
            onBack = {},
            onPick = {},
        )
    }
