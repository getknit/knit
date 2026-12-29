package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.Protocol
import kotlin.math.abs

/**
 * The stamps one copy of a DM goes out under (the session-set contract §6, revisions 68, 80 and 147): the stamp a seal
 * that goes outside the set takes as its frame's `sentAt`, and the message's written time inside the sealed content
 * (`MessageContent.ot`), or none.
 *
 * Toward a peer in the session set every frame takes its stamp from the seal itself (§8, "One stamp per seal": a draw
 * from the peer's stamp source, under the lock), so this decides only `ot`. A re-send (a re-seal on any path, or the first
 * flight of a DM that waited) always carries the written time: its draw is past it, since the written time was itself a
 * draw or an earlier clock reading, unless the clock stepped back past θ (§13). A first send carries none: its written time
 * is its draw ([MeshManager.sendChat] stamps the row with it). Should such a copy still seal outside the set (a standing
 * that couldn't be read), it travels on [now] as before. Toward any other peer the copy keeps the written time as its
 * `sentAt` and carries no `ot`, so it is the bytes it was before the field. Pure: the caller reads its own clock.
 */
internal data class ResendStamp(
    /** The frame's `sentAt` if the seal goes outside the set; a set peer's seal draws its own. */
    val classicalSentAt: Long,
    /** The message's written time, sealed as `MessageContent.ot`; null when the copy keeps it as its `sentAt`. */
    val ot: Long?,
) {
    companion object {
        /** The stamps for a re-send of a DM written at [writtenAt] going out at [now], toward a set peer when [inSet]. */
        fun of(
            writtenAt: Long,
            now: Long,
            inSet: Boolean,
        ): ResendStamp = if (inSet) ResendStamp(now, writtenAt) else ResendStamp(writtenAt, null)

        /**
         * Whether a copy toward a set peer counts toward the quota hold (revisions 80, 82, 86 and 87): every re-send, and a
         * first send whose stamp [sentAt] is more than the skew off its written time [writtenAt], in either direction.
         */
        fun counts(
            writtenAt: Long,
            sentAt: Long,
            firstSend: Boolean,
        ): Boolean = !firstSend || abs(sentAt - writtenAt) > Protocol.MAX_FUTURE_SKEW_MS
    }
}
