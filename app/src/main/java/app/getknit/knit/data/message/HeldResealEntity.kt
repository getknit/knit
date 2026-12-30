package app.getknit.knit.data.message

import androidx.room3.Entity

/**
 * Our newest re-seal of one DM to [peerId], kept byte for byte so it can go to that peer again over a link (#434, ADR
 * 2026-10.dmgw's 2026-12-29 amendment; DB v49). Every custody keeps the first bytes stored under a frame id, so after both
 * live passes of a re-seal are missed, custody serves the peer only the original it can no longer open: this row is the
 * re-seal's way back on the radios, sent point to point while the peer is linked (`mesh/HeldReseals`).
 *
 * - [peerId], [messageId]: the DM and its recipient, our own send.
 * - [rootTag]: the root tag the seal committed under (a set peer's session, a classical peer's root), null for a copy
 *   sealed outside the ratchet: it is kept only while that session can still be sent on at our side.
 * - [envelopeSentAt]: the signed envelope's own `sentAt`, which the copy expires 48 h past (never the row's write time).
 * - [sealSeq]: this phone's seal order, drawn right after the seal: a newer re-seal of the same id replaces the row and
 *   an older one never does, and "oldest first" reads it.
 * - [heldAt]: this phone's clock when the row was written.
 * - [lastSentAt]: when it last went over a link, this phone's clock; null while it never has (the flood is not counted).
 * - [attempts]: how many times it went over a link since it was written, the back-off's exponent.
 * - [sig], [signed]: the frame, verbatim.
 *
 * Never in a backup (`BackupTables.DEVICE_LOCAL`): a restored phone re-seals under the sessions it holds then. Cleared
 * with the database by a sign-out or a wipe.
 */
@Entity(tableName = "held_reseals", primaryKeys = ["peerId", "messageId"])
data class HeldResealEntity(
    val peerId: String,
    val messageId: String,
    val rootTag: Long?,
    val envelopeSentAt: Long,
    val sealSeq: Long,
    val heldAt: Long,
    val lastSentAt: Long?,
    val attempts: Int,
    val sig: ByteArray,
    val signed: ByteArray,
) {
    // A row is one seal of one DM: (peer, id, seal order) names it, and the default equals would compare the arrays by
    // reference (detekt and Room both flag a ByteArray in a data class).
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is HeldResealEntity && peerId == other.peerId && messageId == other.messageId && sealSeq == other.sealSeq)

    override fun hashCode(): Int = (peerId.hashCode() * 31 + messageId.hashCode()) * 31 + sealSeq.hashCode()
}

/** One peer's held re-seals, counted, and their bytes: what the overall bounds read ([MessageDao.heldResealSizes]). */
data class HeldResealSize(
    val peerId: String,
    val count: Int,
    val bytes: Long,
)
