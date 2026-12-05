package app.getknit.knit.ui.call

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.getknit.knit.R
import app.getknit.knit.ui.components.Avatar
import app.getknit.knit.ui.preview.KnitPreview

/**
 * One member in a group mesh call as the call screen draws them (ADR 2026-11.ry36): [me] is this phone, [name] the label
 * the chat gives them, and [speaking] whether their burst plays (or, for [me], whether this phone is talking).
 */
data class CallParticipant(
    val nodeId: String,
    val name: String,
    val avatarHash: String?,
    val me: Boolean = false,
    val speaking: Boolean = false,
)

/**
 * Who is in a group mesh call now: this phone and every member whose live HERE names the session, or whose chunk the
 * session just played (`GroupCallState.connected`), each an avatar over a name, the one talking ringed. A count heads the strip; past
 * [MAX_SHOWN] the rest are a "+N". Members of the group who are not in the call are not drawn.
 */
@Composable
fun ParticipantStrip(
    participants: List<CallParticipant>,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().testTag("call_participants"), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            pluralStringResource(R.plurals.call_group_in_call, participants.size, participants.size),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
            participants.take(MAX_SHOWN).forEach { Participant(it) }
            val more = participants.size - MAX_SHOWN
            if (more > 0) {
                Box(Modifier.size(FACE), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.call_group_more, more),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Participant(p: CallParticipant) {
    // This phone reads "You" under its own face, which keeps its own initial.
    val name = if (p.me) stringResource(R.string.call_caller_you) else p.name
    val talking = stringResource(R.string.call_group_talking, name)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .width(FACE + 24.dp)
                .testTag("call_participant")
                .semantics(mergeDescendants = true) { if (p.speaking) contentDescription = talking },
    ) {
        val ring = if (p.speaking) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier
        Box(ring.padding(3.dp)) { Avatar(avatarHash = p.avatarHash, name = p.name.ifBlank { name }, nodeId = p.nodeId, size = FACE) }
        Spacer(Modifier.height(4.dp))
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            color = if (p.speaking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * The members in the call, ordered for the strip: this phone first, then the rest by name, so nobody jumps as speakers
 * change. [speakerId] is whose burst plays, [talking] whether this phone holds the button.
 */
internal fun participantsInCall(
    me: CallParticipant,
    others: List<CallParticipant>,
    speakerId: String?,
    talking: Boolean,
): List<CallParticipant> =
    listOf(me.copy(me = true, speaking = talking)) +
        others
            .filter { it.nodeId != me.nodeId }
            .sortedBy { it.name.lowercase() }
            .map { it.copy(speaking = !talking && it.nodeId == speakerId) }

private val FACE = 40.dp
private const val MAX_SHOWN = 4

@Preview
@Composable
fun ParticipantStripPreview() =
    KnitPreview {
        ParticipantStrip(
            participantsInCall(
                me = CallParticipant("me", "Walter", null),
                others = listOf(CallParticipant("a", "Alex", null), CallParticipant("e", "Emma Jean", null)),
                speakerId = "e",
                talking = false,
            ),
        )
    }

@Preview
@Composable
fun ParticipantStripCrowdedPreview() =
    KnitPreview {
        ParticipantStrip(
            participantsInCall(
                me = CallParticipant("me", "Walter", null),
                others = ('a'..'h').map { CallParticipant("$it", "Member ${it.uppercaseChar()}", null) },
                speakerId = null,
                talking = true,
            ),
        )
    }
