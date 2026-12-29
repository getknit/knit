package app.getknit.knit.data.message

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * One pending second pass of a set re-seal (the session-set contract §6, revision 95; DB v48): dmgw's second seal of a
 * batch's ids, kept so a restart before it falls due still sends it at the first pass after. It ends as a wait does
 * ([ResendWaitEntity]): it went, or its peer is out of the set, in `blockedNodeIds` or removed, or its ids were
 * deleted.
 *
 * - [seq]: its row.
 * - [peerId]: the set peer it re-seals to.
 * - [dueAt]: when it falls due, this phone's clock.
 * - [ids]: the DM ids it seals again, comma-separated.
 * - [unsealed]: those its first pass couldn't seal, owed the second try whatever their stamp; comma-separated.
 *
 * Never in a backup (`BackupTables.DEVICE_LOCAL`); cleared with the database by a sign-out or a wipe.
 */
@Entity(tableName = "resend_passes")
data class ResendPassEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val peerId: String,
    val dueAt: Long,
    val ids: String,
    val unsealed: String,
)
