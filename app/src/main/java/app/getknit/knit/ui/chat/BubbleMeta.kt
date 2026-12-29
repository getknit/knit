package app.getknit.knit.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.getknit.knit.R
import app.getknit.knit.ui.theme.KnitMotion
import java.time.ZoneId

/**
 * Edited when its author changed its words, the time a message was sent, and when someone else's arrived where its row
 * carries that ([LateArrivalStamp]); our own message's delivery tick and the plane its receipt came back over, or the plane
 * a received message reached this phone over. [BubbleMetaStyle.OnMedia] draws it white in [MEDIA_PILL] on a picture that
 * meets the bubble's bottom edge (ADR 2026-12.k5bq), with the read tick in a coral light enough to read on it.
 */
@Composable
internal fun BubbleMeta(
    row: ChatRow,
    now: Long,
    style: BubbleMetaStyle,
    modifier: Modifier = Modifier,
) {
    val onMedia = style == BubbleMetaStyle.OnMedia
    val quiet = if (onMedia) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val readTint = if (onMedia) onMediaReadTint(MaterialTheme.colorScheme.primaryFixedDim) else null
    Row(
        modifier =
            modifier.then(
                when (style) {
                    // Under a sticker the time and tick sit in a pill of their own, read against it.
                    BubbleMetaStyle.StickerPill -> {
                        Modifier
                            .padding(top = 2.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                            .testTag("chat_bubble_meta")
                    }

                    // On a picture, a dark pill: the picture under it can be any colour.
                    BubbleMetaStyle.OnMedia -> {
                        Modifier
                            .background(MEDIA_PILL, RoundedCornerShape(10.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                            .testTag("chat_media_meta")
                    }

                    BubbleMetaStyle.Footer -> {
                        Modifier.testTag("chat_bubble_meta")
                    }
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        // Its author changed its words after sending (ADR 2026-12.awwd); when, the details screen says.
        if (row.editedAt != null) {
            Text(
                text = stringResource(R.string.chat_edited),
                style = MaterialTheme.typography.labelSmall,
                color = quiet,
                modifier = Modifier.testTag("chat_bubble_edited"),
            )
        }
        // Someone else's DM filed at the time it was written from a later copy says when it arrived too, and TalkBack
        // reads both times in words.
        val late = row.arrivedAt?.let { arrivedAt -> rememberLateArrivalStamp(row.sentAt, arrivedAt, now) }
        Text(
            text = late?.written ?: bubbleTime(row.sentAt, now),
            style = MaterialTheme.typography.labelSmall,
            color = quiet,
            modifier = if (late != null) Modifier.semantics { contentDescription = late.spoken } else Modifier,
        )
        // Our own messages show a delivery tick: one check sent, two checks acked — and, on a
        // DM their LoRa radio has acked, the LoRa mark ahead of the one check until the receipt.
        if (row.mine) {
            val tickStatus =
                DeliveryStatus.ofTick(
                    received = row.received,
                    radioReached = row.radioReached,
                    read = row.read,
                    ended = row.postEnded,
                )
            val tickDescription =
                deliveryLabel(
                    status = tickStatus,
                    plane = row.deliveredVia,
                    mine = true,
                    // On a group send the glyph alone says only "at least one
                    // member has it"; these make the description say which many.
                    delivered = row.deliveredCount,
                    total = row.recipientTotal,
                    read = row.readCount,
                ).resolve()
            // A receipt landing is the one moment a mesh messenger actually earns its
            // keep, and until now it passed silently. The glyph and the tick cross
            // together as one unit, so the pair reads as a single event rather than as
            // two icons independently changing their minds. Keyed on the status, so each
            // step (✓, their radio, ✓✓) animates as one.
            //
            // The description sits on the AnimatedContent rather than on the Icons so
            // there is exactly one labelled node at every instant: mid-transition both
            // the outgoing ✓ and the incoming ✓✓ are composed, and two Icons carrying
            // two different delivery sentences is precisely the sort of thing the ATF
            // audit is there to catch. Spoken output is unchanged.
            //
            // (transitionSpec is not a @Composable lambda, so the transitions are read
            // from the theme out here and captured.)
            val tickEnter = KnitMotion.enterPop()
            val tickExit = KnitMotion.exitPop()
            AnimatedContent(
                targetState = tickStatus,
                transitionSpec = { tickEnter togetherWith tickExit },
                label = "deliveryTick",
                modifier = Modifier.semantics { contentDescription = tickDescription },
            ) { status ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    // A plane glyph ahead of the ✓✓ (a globe for the Internet, the
                    // radio-waves mark for LoRa) says the receipt came back over that
                    // plane rather than a nearby radio. It sits before the tick so the
                    // tick keeps the same trailing position on every row, and only once
                    // acked: an un-acked send has no plane to show — except the LoRa mark
                    // ahead of one check, which says their radio, not their phone, has it.
                    val glyph = tickGlyph(status, row.deliveredVia)
                    val glyphTag = tickGlyphTag(status, row.deliveredVia)
                    if (glyph != null) {
                        Icon(
                            imageVector = glyph,
                            // Decorative: the description above already says
                            // "Delivered over the Internet"; announcing both repeats it.
                            contentDescription = null,
                            tint = quiet,
                            modifier =
                                Modifier
                                    .size(12.dp)
                                    .then(glyphTag?.let { Modifier.testTag(it) } ?: Modifier),
                        )
                    }
                    Icon(
                        imageVector = deliveryIcon(status),
                        contentDescription = null,
                        tint =
                            when {
                                !onMedia -> deliveryTint(status)
                                status == DeliveryStatus.Read && readTint != null -> readTint
                                else -> quiet
                            },
                        modifier =
                            Modifier
                                .size(14.dp)
                                .then(
                                    if (status == DeliveryStatus.Read) {
                                        Modifier.testTag("chat_tick_read")
                                    } else {
                                        Modifier
                                    },
                                ),
                    )
                }
            }
        }
        // A received message has no tick — delivery is not ours to report — but the
        // same glyph still says it reached this phone over the Internet or LoRa rather
        // than a nearby radio. Here it carries its own description: with no tick beside
        // it, nothing else would announce it.
        val arrivalGlyph = if (row.mine) null else planeGlyph(row.deliveredVia)
        if (arrivalGlyph != null) {
            Icon(
                imageVector = arrivalGlyph,
                contentDescription =
                    deliveryLabel(DeliveryStatus.Delivered, row.deliveredVia, mine = false).resolve(),
                tint = quiet,
                modifier = Modifier.size(12.dp).testTag("chat_arrived_${planeTag(row.deliveredVia)}"),
            )
        }
    }
}

/**
 * [LateArrivalStamp.of] in the device's words, read again as [now] moves, so an arrival's weekday turns to its date while
 * the thread stays open.
 */
@Composable
private fun rememberLateArrivalStamp(
    sentAt: Long,
    arrivedAt: Long,
    now: Long,
): LateArrivalStamp {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(sentAt, arrivedAt, now, configuration) {
        val zone = ZoneId.systemDefault()
        LateArrivalStamp.of(sentAt, arrivedAt, now, zone, DeviceStampWords(context, zone))
    }
}
