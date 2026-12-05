package app.getknit.knit.data.peer

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * The post-quantum pin of one peer (ADR 2026-11.d97g, the pqxdh contract §8): [idkHash] is SHA-256 of the ML-DSA-87
 * public key its first verified `pqkeys` frame carried, and [pinnedAt] our clock at that first pin. A row is the **lock**:
 * from then on a `pqkeys` frame with another key is refused, no profile clears the peer's ratchet bits or prekey pin, and
 * stage 3 refuses its classical inits. Written once and never replaced (`PeerPqDao.insertPin` ignores a second pin).
 * [versionFloor] is the highest `pqkeys` version ever accepted from the peer (the stage 2 review): it only climbs and
 * outlives the frame row, so a pool eviction of the frame can never let an older authentic frame roll the prekey back.
 *
 * A table of its own and not columns on [PeerEntity], whose `SELECT *` every directory emission reads and whose upsert is
 * a full replace (the security design pass). **Not** swept with `peers`: `PeerRepository.sweepCap` evicting a stranger's
 * row must not reopen first-pin for a forger, so this table has its own cap (`PeerPqRepository.MAX_PINS`), the oldest
 * pins outside the keep set going first. Carried in a backup with the peer data (contract §8).
 */
@Entity(tableName = "peer_pq_pins")
data class PeerPqPinEntity(
    @PrimaryKey val nodeId: String,
    val idkHash: ByteArray,
    val pinnedAt: Long,
    val versionFloor: Long,
) {
    // Identity is the node id, as PeerProfileEntity's is: the default equals would compare the hash by reference.
    override fun equals(other: Any?): Boolean = this === other || (other is PeerPqPinEntity && nodeId == other.nodeId)

    override fun hashCode(): Int = nodeId.hashCode()
}

/**
 * The newest verified `pqkeys` frame of one peer (ADR 2026-11.d97g, the pqxdh contract §4 and §5): its raw content
 * [version] (never clamped: a far-future one was refused at the door, so this is the order a newer frame must beat), the
 * KEM prekey a v4 init encapsulates to ([kemId], [kemPub], whose Ed25519 signature was verified on the way in), and the
 * frame's own [signed] and [sig], served byte for byte in a key answer. [storedAt] is our clock at the write, the age the
 * stranger pool evicts by.
 *
 * Readiness (contract §7) reads [version] against `PQ_PREKEY_MAX_AGE`. Bounded per contract §5: the keep set's rows stay,
 * and the others share a byte-capped pool (`PeerPqRepository.POOL_MAX_BYTES`). Carried in a backup beside its pin.
 */
@Entity(tableName = "peer_pq_keys")
data class PeerPqKeysEntity(
    @PrimaryKey val nodeId: String,
    val version: Long,
    val kemId: Int,
    val kemPub: ByteArray,
    val signed: ByteArray,
    val sig: ByteArray,
    val storedAt: Long,
) {
    override fun equals(other: Any?): Boolean = this === other || (other is PeerPqKeysEntity && nodeId == other.nodeId)

    override fun hashCode(): Int = nodeId.hashCode()

    // Key bytes are never printed.
    override fun toString(): String = "PeerPqKeysEntity(nodeId=$nodeId, version=$version, kemId=$kemId, ${signed.size} B)"
}

/** A `pqkeys` frame an eviction removed: its sender and its `signed` bytes, whose id the pipeline remembers. */
class PqEvictedFrame(
    val nodeId: String,
    val signed: ByteArray,
)

/** One stored `pqkeys` frame's size and age, for the pool's bound. */
data class PqKeysSize(
    val nodeId: String,
    val bytes: Long,
    val storedAt: Long,
)

/**
 * A peer whose pinned profile carries `CAP_PQ`, with the profile's [pqv] and the version of the `pqkeys` frame held for
 * it ([held], null for none): the want set's input (contract §5).
 */
data class PqWantRow(
    val nodeId: String,
    val pqv: Long?,
    val held: Long?,
)
