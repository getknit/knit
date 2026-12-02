package app.getknit.knit.ui.chat

import android.icu.text.ListFormatter
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WifiCalling3
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.getknit.knit.R
import app.getknit.knit.call.LiveGroupCall
import app.getknit.knit.data.message.CallRecord
import app.getknit.knit.ui.preview.KnitPreview

/**
 * A group mesh call's card in its thread (ADR 2026-11.ry36's amendment of 2026-12-01, docs/VOICE_CALLS.md C-3.15-9):
 * one per call, where the call began, for every member whose phone saw it. While the call is on ([live], its row the
 * card's) it names who is in it and offers Join, Open (this phone is in it) or Rejoin (this phone left it); once it
 * ended it stays as the call's history: how long it ran, when it began, who was in it and whether this phone was.
 * [people] names the members seen in it other than this phone, by node id. Join and Rejoin go through the screen's
 * microphone gate ([joinEnabled]); no intent or notification action joins a call (C-3.15-8).
 */
@Composable
fun GroupCallCard(
    record: CallRecord,
    sentAt: Long,
    live: LiveGroupCall?,
    people: Map<String, String>,
    onJoin: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    joinEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val started = DateUtils.formatDateTime(context, sentAt, DateUtils.FORMAT_SHOW_TIME)
    val left = live != null && !live.joined && record.joinedMs != null
    val status =
        when {
            live?.joined == true -> stringResource(R.string.chat_group_call_you_in)
            left -> stringResource(R.string.chat_group_call_you_left)
            live != null -> stringResource(R.string.chat_group_call_on_now)
            else -> record.durationMs?.let { stringResource(R.string.chat_call_record_with_detail, callDuration(it), started) } ?: started
        }
    // While on, who is in it now; after, everyone seen in it.
    val names = if (live != null) live.inIt.mapNotNull { people[it] } else people.values.toList()
    val you =
        when {
            live != null -> null
            record.joinedMs == null -> stringResource(R.string.chat_group_call_not_joined)
            else -> stringResource(R.string.chat_group_call_joined_for, callDuration(record.joinedMs))
        }
    Box(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        val on = live != null
        val container = if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant
        val content = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
        CompositionLocalProvider(LocalContentColor provides content) {
            Column(
                Modifier
                    .widthIn(max = CARD_WIDTH)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(container)
                    .padding(12.dp)
                    .testTag(if (on) "chat_group_call_live" else "chat_group_call_ended"),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.WifiCalling3, contentDescription = null, modifier = Modifier.size(24.dp))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(stringResource(R.string.chat_mesh_call), style = MaterialTheme.typography.titleSmall)
                        Text(status, style = MaterialTheme.typography.bodySmall)
                    }
                    when {
                        live?.joined == true -> {
                            FilledTonalButton(onClick = onOpen, modifier = Modifier.testTag("chat_group_call_open")) {
                                Text(stringResource(R.string.chat_group_call_open))
                            }
                        }

                        live != null -> {
                            FilledTonalButton(
                                onClick = onJoin,
                                enabled = joinEnabled,
                                modifier = Modifier.testTag("chat_group_call_join"),
                            ) {
                                Text(stringResource(if (left) R.string.chat_group_call_rejoin else R.string.chat_group_call_join))
                            }
                        }

                        else -> {}
                    }
                }
                if (names.isNotEmpty()) {
                    Text(
                        peopleLine(names),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 36.dp, top = 6.dp),
                    )
                }
                you?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 36.dp, top = 2.dp))
                }
            }
        }
    }
}

// "Alex, Emma Jean and Walter", or the first three and how many more.
@Composable
private fun peopleLine(names: List<String>): String {
    val sorted = names.sortedBy { it.lowercase() }
    if (sorted.size <= SHOWN_NAMES) return ListFormatter.getInstance().format(sorted)
    val more = sorted.size - SHOWN_NAMES
    return pluralStringResource(R.plurals.chat_group_call_people_more, more, sorted.take(SHOWN_NAMES).joinToString(", "), more)
}

private val CARD_WIDTH = 360.dp
private const val SHOWN_NAMES = 3
private const val PREVIEW_AT = 1_764_600_000_000L

private val previewPeople = mapOf("a" to "Alex", "e" to "Emma Jean", "d" to "Dae")

private fun previewRecord(
    ended: Boolean,
    joinedMs: Long?,
) = CallRecord(
    id = "c",
    outgoing = true,
    walkie = true,
    group = true,
    connectedAt = PREVIEW_AT,
    endedAt = if (ended) PREVIEW_AT + 252_000L else null,
    participants = listOf("a", "e", "d", "me"),
    joinedMs = joinedMs,
)

@Preview(showBackground = true)
@Composable
fun GroupCallCardLivePreview() =
    KnitPreview {
        GroupCallCard(
            previewRecord(false, null),
            PREVIEW_AT,
            LiveGroupCall("g", "call:c", setOf("a", "e"), joined = false),
            previewPeople,
            {},
            {},
        )
    }

@Preview(showBackground = true)
@Composable
fun GroupCallCardInItPreview() =
    KnitPreview {
        GroupCallCard(
            previewRecord(
                false,
                0L,
            ),
            PREVIEW_AT,
            LiveGroupCall("g", "call:c", setOf("a", "e", "me"), joined = true),
            previewPeople,
            {
            },
            {},
        )
    }

@Preview(showBackground = true)
@Composable
fun GroupCallCardLeftPreview() =
    KnitPreview {
        GroupCallCard(
            previewRecord(false, 60_000L),
            PREVIEW_AT,
            LiveGroupCall("g", "call:c", setOf("a"), joined = false),
            previewPeople,
            {},
            {},
        )
    }

@Preview(showBackground = true)
@Composable
fun GroupCallCardEndedPreview() =
    KnitPreview {
        GroupCallCard(previewRecord(true, 190_000L), PREVIEW_AT, live = null, people = previewPeople, onJoin = {}, onOpen = {})
    }

@Preview(showBackground = true)
@Composable
fun GroupCallCardMissedPreview() =
    KnitPreview {
        GroupCallCard(previewRecord(true, null), PREVIEW_AT, live = null, people = previewPeople, onJoin = {}, onOpen = {})
    }
