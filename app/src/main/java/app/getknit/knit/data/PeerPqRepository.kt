package app.getknit.knit.data

import androidx.room3.withWriteTransaction
import app.getknit.knit.data.peer.PeerPqKeysEntity
import app.getknit.knit.data.peer.PeerPqPinEntity
import app.getknit.knit.data.peer.PqEvictedFrame
import app.getknit.knit.data.peer.PqWantRow
import app.getknit.knit.mesh.protocol.Protocol
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * The post-quantum pins and the `pqkeys` frames this phone keeps (ADR 2026-11.d97g, the pqxdh contract §4, §5 and §8):
 * `peer_pq_pins` (the lock) and `peer_pq_keys` (the KEM prekey readiness reads, and the frame served byte for byte).
 *
 * Both tables are bounded on their own and neither is swept with `peers`: a pin evicted with a stranger's `peers` row
 * would reopen first-pin for a forger. [boundPins] keeps at most [maxPins] pins, those with no `peers` row and then the
 * oldest outside the keep set going first, a kept peer's never; [boundPool] keeps every keep-set peer's frame and caps
 * the rest at [poolMaxBytes], oldest first. The keep set is the caller's predicate (contract §5, revision 4: acceptance
 * alone, never `mayAnswer`).
 */
class PeerPqRepository(
    private val db: KnitDatabase,
    private val maxPins: Int = MAX_PINS,
    private val poolMaxBytes: Long = POOL_MAX_BYTES,
) {
    private val dao = db.peerPqDao()

    /** What [store] did with a verified frame. */
    enum class Stored {
        /** The ML-DSA key was pinned for the first time, and the frame kept. */
        FIRST_PIN,

        /** The pin stood and matched; the frame replaced an older one. */
        UPDATED,

        /** The frame was no newer than the one held: nothing moved. */
        STALE,

        /** Another ML-DSA key was pinned between the caller's check and this write: nothing moved. */
        PIN_REFUSED,
    }

    suspend fun pin(nodeId: String): PeerPqPinEntity? = dao.pin(nodeId)

    /** Whether [nodeId] is locked: its ML-DSA key is pinned (contract §8). */
    suspend fun locked(nodeId: String): Boolean = dao.pin(nodeId) != null

    /** Whether any peer's ML-DSA key is pinned: one half of the switch's "can't turn off" rule (contract §2). */
    suspend fun anyPinned(): Boolean = dao.anyPin()

    suspend fun keys(nodeId: String): PeerPqKeysEntity? = dao.keys(nodeId)

    /** The want set's rows: peers whose stored profile carries `CAP_PQ`, with their `pqv` and the version held. */
    suspend fun wantRows(): List<PqWantRow> = dao.wantRows(Protocol.CAP_PQ)

    /**
     * Step 9 of contract §4, in one write transaction: pin [idkPub]'s hash for [nodeId] when none is pinned (our clock
     * [now] as `pinnedAt`), and keep the frame — [version], the KEM prekey, [signed] and [sig]. The pin is re-read inside
     * the transaction, so a different key pinned since the caller's step 7 is refused here rather than overwritten. A
     * [version] at or below the held frame's, or below the pin's version floor, is [Stored.STALE], even with no frame row
     * held (a pool eviction must not let an older authentic frame roll the prekey back); an accepted one raises the floor.
     * With no frame held, a [version] equal to the floor is the same frame re-served after a pool eviction ([staleFor]) and
     * is kept again: the peer never signs two frames of one version.
     */
    @Suppress("LongParameterList") // the frame's fields, one argument each
    suspend fun store(
        nodeId: String,
        idkPub: ByteArray,
        version: Long,
        kemId: Int,
        kemPub: ByteArray,
        signed: ByteArray,
        sig: ByteArray,
        now: Long,
    ): Stored {
        val hash = idkHash(idkPub)
        return db.withWriteTransaction {
            val pinned = dao.pin(nodeId)
            if (pinned != null && !MessageDigest.isEqual(pinned.idkHash, hash)) return@withWriteTransaction Stored.PIN_REFUSED
            if (staleFor(version, pinned?.versionFloor, dao.keys(nodeId)?.version)) return@withWriteTransaction Stored.STALE
            if (pinned == null) dao.insertPin(nodeId, hash, now, version) else dao.raiseFloor(nodeId, version)
            dao.upsertKeys(nodeId, version, kemId, kemPub, signed, sig, now)
            if (pinned == null) Stored.FIRST_PIN else Stored.UPDATED
        }
    }

    /**
     * **Step 4's order** (the pqxdh contract §4), one rule for the pipeline's early check and [store]'s re-check: a frame at
     * or below the [held] frame's version is stale; with none held, one below the pin's [floor] is, and one equal to it is
     * the frame a pool eviction took, re-pinned (Android-local; the floor still refuses every older version).
     */
    fun staleFor(
        version: Long,
        floor: Long?,
        held: Long?,
    ): Boolean = if (held != null) version <= maxOf(held, floor ?: Long.MIN_VALUE) else floor != null && version < floor

    /**
     * Keeps at most [maxPins] pins. Past it, the pins whose `peers` row is gone go first — a flood of fresh identities that
     * `PeerRepository.sweepCap` already swept (the security review) — then the oldest outside the keep set ([kept]), each
     * with its frame (the prekey and the pin come from the same frame, contract §7). A kept peer's pin is never evicted, so
     * a table of nothing but kept peers stays over the cap. Returns the frames evicted, for their ids.
     */
    suspend fun boundPins(kept: suspend (String) -> Boolean): List<PqEvictedFrame> {
        val over = dao.countPins() - maxPins
        if (over <= 0) return emptyList()
        val evicted = ArrayList<String>()
        for (nodeId in dao.pinsInEvictionOrder()) {
            if (evicted.size >= over) break
            if (!kept(nodeId)) evicted += nodeId
        }
        if (evicted.isEmpty()) return emptyList()
        return db.withWriteTransaction {
            evicted.chunked(SQL_CHUNK).flatMap { chunk ->
                dao.signedOf(chunk).also {
                    dao.deletePins(chunk)
                    dao.deleteKeys(chunk)
                }
            }
        }
    }

    /**
     * Caps the frames held for peers outside the keep set ([kept]) at [poolMaxBytes], the oldest stored first; a kept
     * peer's frame is never evicted here (its row is one per node id, so the keep set bounds them). The pin stays: it is
     * the lock, and its version floor keeps an older frame out. Re-reads the whole table, and resets the running total
     * [boundPoolIfOver] keeps. Returns the frames evicted, for their ids.
     */
    suspend fun boundPool(kept: suspend (String) -> Boolean): List<PqEvictedFrame> {
        val others = dao.keySizesOldestFirst().filterNot { kept(it.nodeId) }
        var total = others.sumOf { it.bytes }
        val evicted = ArrayList<String>()
        for (row in others) {
            if (total <= poolMaxBytes) break
            evicted += row.nodeId
            total -= row.bytes
        }
        othersBytes.set(total)
        if (evicted.isEmpty()) return emptyList()
        return db.withWriteTransaction {
            evicted.chunked(SQL_CHUNK).flatMap { chunk -> dao.signedOf(chunk).also { dao.deleteKeys(chunk) } }
        }
    }

    /**
     * A frame of [bytes] was just kept for a peer outside the keep set: adds it to the running total of such frames and
     * runs [boundPool] only once that total passes [poolMaxBytes] (the security review: no full scan per frame). The total
     * is unknown until the first scan, which this then runs. A replacement counts again, so the total only overstates,
     * and an overstated total only brings the next scan sooner.
     */
    suspend fun boundPoolIfOver(
        bytes: Long,
        kept: suspend (String) -> Boolean,
    ): List<PqEvictedFrame> {
        val known = othersBytes.get()
        if (known >= 0 && known + bytes <= poolMaxBytes) {
            othersBytes.addAndGet(bytes)
            return emptyList()
        }
        return boundPool(kept)
    }

    // The bytes of the frames held outside the keep set as of the last [boundPool], plus what was kept since; -1 unknown.
    private val othersBytes = AtomicLong(-1)

    companion object {
        /**
         * Pins kept before the oldest outside the keep set go: thousands, at about 70 bytes a row, so a crowd of fresh
         * identities can't grow the table without bound and a contact's pin is never the price.
         */
        const val MAX_PINS = 5_000

        /** Bytes of `pqkeys` frames kept for peers outside the keep set: about a hundred 9 kB frames. */
        const val POOL_MAX_BYTES = 1_000_000L

        /** Ids per `IN (…)` delete, under SQLite's bound-parameter limit. */
        private const val SQL_CHUNK = 500

        /** What a pin holds of an ML-DSA public key: its SHA-256. */
        fun idkHash(idkPub: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(idkPub)
    }
}
