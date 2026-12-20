package app.getknit.knit.data.peer

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * The photo the user gave one peer on this phone (ADR 2026-12.zffz): [bytes] (a 256² JPEG, `AvatarStore.encodeLocalFace`)
 * replaces the peer's own photo on every surface here, and never leaves the phone. [hash] is the SHA-256 of [bytes], the
 * same namespace as a blob's, so a renderer keeps naming a face by one hash. [setAt] is our clock at the write.
 *
 * Its bytes are in its row and never in `blobs`: everything in `blobs` is served to any peer that asks for its hash and
 * swept when no row names it. A table of its own and not a column on [PeerEntity], as `peer_nicknames` is: `peers` rows
 * are evicted by `PeerRepository.sweepCap` and fully replaced by every profile upsert. Carried in a backup. Cleared by
 * `ContactRemover` (ADR 2026-09.adgd); a block keeps it.
 */
@Entity(tableName = "peer_local_photos")
data class PeerLocalPhotoEntity(
    @PrimaryKey val nodeId: String,
    val hash: String,
    val bytes: ByteArray,
    val setAt: Long,
) {
    // A ByteArray compares by identity; a row is its id, its hash (which names its bytes) and its stamp.
    override fun equals(other: Any?): Boolean =
        other is PeerLocalPhotoEntity && other.nodeId == nodeId && other.hash == hash && other.setAt == setAt

    override fun hashCode(): Int = (nodeId.hashCode() * 31 + hash.hashCode()) * 31 + setAt.hashCode()
}
