package app.getknit.knit.data.message

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * One wait of the quota hold on re-sent copies (the session-set contract §6, revision 91; DB v48): a batch the hold
 * keeps back, so a restart keeps it and keeps its place. Visited at every pass until it goes or its peer's run ends.
 *
 * - [seq]: its place in the queue, first held first.
 * - [peerId]: the set peer the copies go to; its rows go when that peer's run ends, or the peer is removed or in
 *   `blockedNodeIds`.
 * - [kind]: what it holds (`ResendQuota.WaitKind`): a run's next batch, a start-pass chunk, or second-pass ids that didn't fit.
 * - [ids]: the DM ids still owed, comma-separated.
 * - [heldAt]: when it was first held, this phone's clock.
 *
 * Never in a backup (`BackupTables.DEVICE_LOCAL`); cleared with the database by a sign-out or a wipe.
 */
@Entity(tableName = "resend_waits")
data class ResendWaitEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val peerId: String,
    val kind: Int,
    val ids: String,
    val heldAt: Long,
)
