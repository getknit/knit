package app.getknit.knit.data.message

import androidx.room3.Entity
import androidx.room3.Index

/**
 * One `blocked_frames` entry: what a block hides stays hidden (ADR 2026-09.bts9's 2026-12-18 amendment, the session-set
 * contract §4, revision 180; DB v48). Matched on
 * [peerId] and [frameId] together, compared by bytes, never on the id alone: a frame from anyone else under the same id is
 * not this one.
 *
 * - [peerId]: the frame's signed sender.
 * - [frameId]: the frame's id, which a re-sent copy keeps.
 * - [bucket]: the bucket it counts against: a node id in `blockedNodeIds`, or `t:` and a device tag in
 * `blockedDeviceTags` (`BlockedFrames.bucketOf`); for a [KIND_FOREIGN] post, its group's creator's.
 * - [kind]: what gives way first in its bucket: [KIND_FOREIGN], a frame whose sender is not the bucket's owner (a post in a
 *   group naming the owner as its creator), then [KIND_GROUP], the owner's group post, then [KIND_DIRECT], anything the
 *   owner addressed to this phone.
 * - [seq]: this phone's sequence at the latest sight, raised each time the frame is seen again. It alone orders eviction:
 *   no clock orders or ends the record.
 *
 * Written by `BlockedFrames`, read by `InboundPipeline.heldByBlockRecord`. At most
 * [app.getknit.knit.data.MessageRepository.BLOCKED_KEPT_PER_ENTRY] per bucket and
 * [app.getknit.knit.data.MessageRepository.BLOCKED_KEPT_TOTAL] in all, by [kind] and then oldest first. A
 * contact's removal keeps it, a backup carries it (`BackupTables.CARRIED`), and a wipe of the database clears it.
 */
@Entity(
    tableName = "blocked_frames",
    primaryKeys = ["peerId", "frameId"],
    indices = [Index(value = ["bucket", "kind", "seq"])],
)
data class BlockedFrameEntity(
    val peerId: String,
    val frameId: String,
    val bucket: String,
    val kind: Int,
    val seq: Long,
) {
    companion object {
        /** Anything addressed to this phone: a DM, sealed or not, and a reaction. */
        const val KIND_DIRECT = 0

        /** The owner's group post: it gives way before the owner's direct frames. */
        const val KIND_GROUP = 1

        /** A frame whose sender is not the bucket's owner: it gives way first, so it can never push out the owner's own. */
        const val KIND_FOREIGN = 2
    }
}

/**
 * A frame to put in `blocked_frames` ([BlockedFrameEntity]): its sender, its id, the bucket it counts against, whether
 * it is a group post, and whether its sender is someone other than the entry's owner ([foreign]).
 */
data class BlockedFrame(
    val peerId: String,
    val frameId: String,
    val bucket: String,
    val group: Boolean,
    val foreign: Boolean = false,
)
