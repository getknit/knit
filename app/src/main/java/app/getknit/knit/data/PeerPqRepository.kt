package app.getknit.knit.data

import androidx.room3.withWriteTransaction
import app.getknit.knit.data.peer.PeerPqKeysEntity
import app.getknit.knit.data.peer.PeerPqPinEntity
import app.getknit.knit.data.peer.PqEvictedFrame
import app.getknit.knit.data.peer.PqKeysSize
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
 * oldest outside the keep set going first, a kept peer's never; [boundPool] keeps every direct contact's frame, caps the
 * frames of peers kept only through a group roster at [rosterMaxBytes], and caps the rest at [poolMaxBytes], strangers
 * before linked peers (revisions 37 and 39).
 * The keep set is the caller's predicate (contract §5, revision 4: acceptance alone, never `mayAnswer`).
 */
class PeerPqRepository(
    private val db: KnitDatabase,
    private val maxPins: Int = MAX_PINS,
    private val poolMaxBytes: Long = POOL_MAX_BYTES,
    private val rosterMaxBytes: Long = ROSTER_MAX_BYTES,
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

    /** Which serve tier a peer's `pqkeys` frame sits in (the pqxdh contract §5, revision 39): see [boundPool]. */
    enum class ServeTier {
        /** A direct contact (accepted, verified or written to): never evicted. */
        DIRECT,

        /** Kept only through a group roster: its own tier, capped at [rosterMaxBytes], oldest first. */
        ROSTERED,

        /** Anyone else: the pool, capped at [poolMaxBytes], strangers before linked peers. */
        OTHER,
    }

    /**
     * Bounds the frames held to serve, in the pqxdh contract §5's three tiers (revision 39), by the caller's [tier]:
     * - a [ServeTier.DIRECT] contact's frame is never evicted: evicting it makes us unready toward a locked contact, and
     *   acceptance bounds the tier;
     * - a [ServeTier.ROSTERED] peer's (kept only through a group roster) goes in its own tier capped at [rosterMaxBytes],
     *   oldest stored first: rosters aren't bounded by acceptance, and one hostile contact can roster many identities it
     *   minted (revision 16's adversary);
     * - every [ServeTier.OTHER] peer's goes in the pool capped at [poolMaxBytes]: strangers first, then peers [linked] to us
     *   now (the caller's snapshot of its live links), oldest stored first within each.
     *
     * The two caps are independent: a flood in one tier never evicts the other's frames. The pin stays: it is the lock, and
     * its version floor keeps an older frame out. Re-reads the whole table and resets the running totals
     * [boundPoolIfOver] keeps. Returns the frames evicted, for their ids.
     */
    suspend fun boundPool(
        linked: Set<String> = emptySet(),
        tier: suspend (String) -> ServeTier,
    ): List<PqEvictedFrame> {
        val rows = dao.keySizesOldestFirst()
        val byTier = rows.groupBy { tier(it.nodeId) }
        val rostered = byTier[ServeTier.ROSTERED].orEmpty()
        val (near, strangers) = byTier[ServeTier.OTHER].orEmpty().partition { it.nodeId in linked }
        val evicted = ArrayList<String>()
        rosterBytes.set(evictOver(rostered, rosterMaxBytes, evicted))
        othersBytes.set(evictOver(strangers + near, poolMaxBytes, evicted))
        if (evicted.isEmpty()) return emptyList()
        return db.withWriteTransaction {
            evicted.chunked(SQL_CHUNK).flatMap { chunk -> dao.signedOf(chunk).also { dao.deleteKeys(chunk) } }
        }
    }

    /** Adds to [evicted] the first of [order] until what is left fits [cap]; returns the bytes left. */
    private fun evictOver(
        order: List<PqKeysSize>,
        cap: Long,
        evicted: MutableList<String>,
    ): Long {
        var total = order.sumOf { it.bytes }
        for (row in order) {
            if (total <= cap) break
            evicted += row.nodeId
            total -= row.bytes
        }
        return total
    }

    /**
     * A frame of [bytes] was just kept for a peer in [senderTier]: adds it to that tier's running total and runs
     * [boundPool] only once the total passes its cap (the security review: no full scan per frame). A direct contact's
     * frame is never bounded, so it runs nothing. A total is unknown until the first scan, which this then runs. A
     * replacement counts again, so a total only overstates, and an overstated total only brings the next scan sooner.
     */
    suspend fun boundPoolIfOver(
        bytes: Long,
        senderTier: ServeTier,
        linked: Set<String> = emptySet(),
        tier: suspend (String) -> ServeTier,
    ): List<PqEvictedFrame> {
        val (running, cap) =
            when (senderTier) {
                ServeTier.DIRECT -> return emptyList()
                ServeTier.ROSTERED -> rosterBytes to rosterMaxBytes
                ServeTier.OTHER -> othersBytes to poolMaxBytes
            }
        val known = running.get()
        if (known >= 0 && known + bytes <= cap) {
            running.addAndGet(bytes)
            return emptyList()
        }
        return boundPool(linked, tier)
    }

    // The bytes of each bounded tier's frames as of the last [boundPool], plus what was kept since; -1 unknown.
    private val othersBytes = AtomicLong(-1)
    private val rosterBytes = AtomicLong(-1)

    companion object {
        /**
         * Pins kept before the oldest outside the keep set go: thousands, at about 70 bytes a row, so a crowd of fresh
         * identities can't grow the table without bound and a contact's pin is never the price.
         */
        const val MAX_PINS = 5_000

        /** Bytes of `pqkeys` frames kept for peers outside the keep set: about a hundred 9 kB frames. */
        const val POOL_MAX_BYTES = 1_000_000L

        /**
         * Bytes of `pqkeys` frames kept for peers kept only through a group roster (the pqxdh contract §5, revision 39): 2 MiB,
         * iOS's number, about two hundred and thirty 9 kB frames.
         */
        const val ROSTER_MAX_BYTES = 2L * 1024 * 1024

        /** Ids per `IN (…)` delete, under SQLite's bound-parameter limit. */
        private const val SQL_CHUNK = 500

        /** What a pin holds of an ML-DSA public key: its SHA-256. */
        fun idkHash(idkPub: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(idkPub)
    }
}
