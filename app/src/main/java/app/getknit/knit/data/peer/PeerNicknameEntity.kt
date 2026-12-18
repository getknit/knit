package app.getknit.knit.data.peer

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * The name the user calls one peer on this phone (ADR 2026-12.ak69): [nickname] replaces the peer's own profile name on
 * every surface here, and never leaves the phone — not on the wire, not in a message body or a mention, not in a log.
 * [setAt] is our clock at the write.
 *
 * A table of its own and not a column on [PeerEntity]: `peers` rows are evicted by `PeerRepository.sweepCap` and fully
 * replaced by every profile upsert, and a nickname is the user's own word, so it outlives both. Carried in a backup.
 * Cleared by `ContactRemover` (removal clears our own signals, ADR 2026-09.adgd); a block keeps it.
 */
@Entity(tableName = "peer_nicknames")
data class PeerNicknameEntity(
    @PrimaryKey val nodeId: String,
    val nickname: String,
    val setAt: Long,
)
