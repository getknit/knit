package app.getknit.knit.data.message

import androidx.room3.Entity

/**
 * One DM this phone's user deleted, kept so that it stays deleted (the session-set contract §4, revisions 68, 80 and 85; DB
 * v48): a copy of it that arrives later files nothing, and still draws its ✓✓ as a held DM's copy does
 * (`InboundPipeline.deletedCopy`). Keyed by the DM's sender and its id together, never the id alone, so a frame from anyone
 * else under the same id is not this DM. Only a DM to this phone in its one-to-one thread with [peerId] is kept.
 *
 * - [peerId]: the DM's sender, whose thread it was in.
 * - [messageId]: the DM's id.
 * - [deletedAt]: this phone's clock at the delete; the trim forgets the oldest first, then by id. Nothing records when a
 *   deleted message was written.
 *
 * What adds to it: the user's own deletes, of one message ([app.getknit.knit.data.MessageRepository.delete]) or of a whole
 * conversation ([app.getknit.knit.data.MessageRepository.deleteByConversation]), in the thread of a peer the session set
 * holds or would enter at a seal (revisions 82 and 85: written and read for set peers only); never retention's trims, and
 * never another peer's thread. §13's known edge: a DM deleted while its sender was classical can file once more after the
 * sender enters the set and sends it again. Removing the
 * contact drops the peer's record ([app.getknit.knit.data.MessageRepository.forgetDeletedFrom]); `BlockListWatch`
 * doesn't drop it, and
 * wiping the identity clears it with the database. At most [app.getknit.knit.data.MessageRepository.DELETED_KEPT_PER_PEER]
 * per peer, the oldest deleted forgotten first. Carried in a backup with the messages (`BackupTables.CARRIED`).
 */
@Entity(tableName = "deleted_dms", primaryKeys = ["peerId", "messageId"])
data class DeletedDmEntity(
    val peerId: String,
    val messageId: String,
    val deletedAt: Long,
)
