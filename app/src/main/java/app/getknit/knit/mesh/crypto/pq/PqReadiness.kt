package app.getknit.knit.mesh.crypto.pq

import app.getknit.knit.data.peer.PeerPqKeysEntity
import app.getknit.knit.data.peer.PqWantRow
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.Protocol

/**
 * Which peers this phone is ready to seal v4 toward, and whose `pqkeys` it wants (ADR 2026-11.d97g, the pqxdh contract
 * §5 and §7, revision 1). Pure, over rows the caller read (`PeerPqRepository`) and an injected clock, so stage 3's seal
 * gate, `KeyExchange`'s `pqWants` and the spool read one rule.
 *
 * Every age here is judged by the frame's own raw `version` (the publisher's wall clock), never our arrival time: a frame
 * re-served late is exactly as old as it says. A `version` ahead of our clock never got past the door (it was refused,
 * not clamped), and a `pqv` ahead of it wants nothing until our clock passes it.
 */
object PqReadiness {
    /** How old a held KEM prekey may be and still be sealed to: four rotations, of the five the peer keeps (contract §7). */
    const val PQ_PREKEY_MAX_AGE_MS = 28 * 24 * 60 * 60_000L

    /**
     * Whether this phone is ready toward a peer (contract §7): post-quantum is [on] and it holds the peer's verified KEM
     * prekey from a `pqkeys` frame whose [heldVersion] is no older than [PQ_PREKEY_MAX_AGE_MS] before [now]. `CAP_PQ` is
     * only the hint to fetch; a locked peer is ready until its prekey ages out, and then this phone asks.
     */
    fun ready(
        on: Boolean,
        heldVersion: Long?,
        now: Long,
    ): Boolean = on && heldVersion != null && !aged(heldVersion, now)

    /**
     * The ratchet facade's view of a peer ([RatchetSessions.PqPeer], read under its seal lock): [locked] from the pin table
     * (`peer_pq_pins`, never the profile row's bits), and the KEM prekey of [held] — the peer's stored frame — exactly while
     * this phone is [ready] toward it (contract §7, §8).
     */
    fun ratchetPeer(
        on: Boolean,
        locked: Boolean,
        held: PeerPqKeysEntity?,
        now: Long,
    ): RatchetSessions.PqPeer {
        val kem = held?.takeIf { ready(on, it.version, now) }?.let { RatchetEngine.PeerKemPrekey(it.kemId, it.kemPub) }
        return if (!locked && kem == null) RatchetSessions.PqPeer.CLASSICAL else RatchetSessions.PqPeer(locked, kem)
    }

    /** Whether a frame at [version] is past [PQ_PREKEY_MAX_AGE_MS] at [now]. */
    fun aged(
        version: Long,
        now: Long,
    ): Boolean = version < now - PQ_PREKEY_MAX_AGE_MS

    /**
     * The `pqkeys` frames wanted now (contract §5, revision 1), each with the lowest version that ends the want: with
     * post-quantum [on], every row (a peer whose pinned profile carries `CAP_PQ`, `PeerPqRepository.wantRows`) whose
     * peer is in the keep set ([keeps]) and is not [me], and for which this phone holds no frame, one below the
     * profile's `pqv`, or one past [PQ_PREKEY_MAX_AGE_MS]. A missing `pqv` reads as 0. A `pqv` more than
     * `Protocol.MAX_FUTURE_SKEW_MS` past [now] wants nothing yet. The version asked is `pqv`, or for an aged frame
     * `max(pqv, held + 1)`: asking for the held version would be answered with the frame already held, for ever.
     */
    suspend fun wants(
        on: Boolean,
        rows: List<PqWantRow>,
        me: String,
        now: Long,
        keeps: suspend (String) -> Boolean,
    ): List<PqWant> {
        if (!on) return emptyList()
        val out = ArrayList<PqWant>()
        for (row in rows) {
            want(row, me, now)?.let { if (keeps(row.nodeId)) out += it }
        }
        return out
    }

    /** [wants]' rule for one row, before the keep set: the want it raises, or null. */
    fun want(
        row: PqWantRow,
        me: String,
        now: Long,
    ): PqWant? {
        if (row.nodeId == me) return null
        val pqv = row.pqv ?: 0L
        if (pqv > now + Protocol.MAX_FUTURE_SKEW_MS) return null
        val held = row.held
        return when {
            held == null -> PqWant(row.nodeId, pqv)
            held < pqv -> PqWant(row.nodeId, pqv)
            aged(held, now) -> PqWant(row.nodeId, maxOf(pqv, held + 1))
            else -> null
        }
    }
}
