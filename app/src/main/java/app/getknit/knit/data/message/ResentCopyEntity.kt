package app.getknit.knit.data.message

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * One re-sent DM copy toward a set peer that carriers may still hold (the session-set contract §6, revisions 86 and 87;
 * DB v48): what `ResendQuota` counts against half a carrier's per-sender quota. Written or raised whenever such a copy
 * seals and floods, a late first send included; never by a ✓✓ or a re-answer. It outlives the message row, so a copy of a
 * DM since deleted or trimmed, or of one to a peer since removed, still counts until it ages out.
 *
 * - [tag]: SHA-256 of our own node id followed by the DM's id, hex. The tag is unkeyed. No peer is named.
 * - [stampedAt]: the latest copy's frame `sentAt`, this phone's clock.
 *
 * Pruned past custody's DM TTL plus the skew (the 10-min sweep and every count read), so no row lives past 24 h 5 min.
 * Never in a backup (`BackupTables.DEVICE_LOCAL`); cleared with the database by a sign-out or a wipe. After a restore or a
 * reinstall the count starts at 0 while carriers still hold earlier copies: §13's edge (revision 93), the clock-step edge's
 * size.
 */
@Entity(tableName = "resent_copies")
data class ResentCopyEntity(
    @PrimaryKey val tag: String,
    val stampedAt: Long,
)
