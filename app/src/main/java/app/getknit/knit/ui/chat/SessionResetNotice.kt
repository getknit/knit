package app.getknit.knit.ui.chat

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.getknit.knit.R
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.SessionResetRecord

/**
 * A [MessageEntity.KIND_SESSION_RESET] row's line: whose reset it was, why when it was ours, and the time, which is what
 * the line is for. [body] is the row's [SessionResetRecord]; one this build cannot read still says a reset happened.
 * Only a debug build writes these rows, and any build draws one it finds.
 */
@Composable
internal fun sessionResetNoticeText(
    body: String,
    peerName: String,
    at: Long,
): String {
    val record = remember(body) { SessionResetRecord.decode(body) }
    val sentence =
        when {
            record == null -> stringResource(R.string.chat_notice_session_reset)
            record.ours -> stringResource(ourResetText(record.cause))
            else -> stringResource(R.string.chat_notice_session_reset_theirs, peerName)
        }
    val time = DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_TIME)
    return stringResource(R.string.chat_notice_session_reset_at, sentence, time)
}

/** The sentence for a reset of ours, by its [cause]. */
@StringRes
private fun ourResetText(cause: SessionResetRecord.Cause?): Int =
    when (cause) {
        SessionResetRecord.Cause.STATE_LOST -> R.string.chat_notice_session_reset_ours_state_lost
        SessionResetRecord.Cause.UNREADABLE -> R.string.chat_notice_session_reset_ours_unreadable
        SessionResetRecord.Cause.DOWNGRADE -> R.string.chat_notice_session_reset_ours_downgrade
        SessionResetRecord.Cause.UNANSWERED -> R.string.chat_notice_session_reset_ours_unanswered
        SessionResetRecord.Cause.UPGRADED -> R.string.chat_notice_session_reset_ours_upgraded
        SessionResetRecord.Cause.REQUESTED -> R.string.chat_notice_session_reset_ours_requested
        null -> R.string.chat_notice_session_reset_ours
    }
