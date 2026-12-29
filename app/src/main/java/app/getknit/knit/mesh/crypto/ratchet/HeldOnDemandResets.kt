package app.getknit.knit.mesh.crypto.ratchet

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

/**
 * The user's on-demand resets held in the caller (the session-set contract §6, revision 38 as revision 179 reads it): one
 * toward a set peer in the keep set whose signed prekey is pinned here, made while this phone wasn't post-quantum ready
 * toward it ([RatchetSessions.DeclineKind.NOT_READY]). The core has no on-demand input and owes nothing for it, so the
 * caller keeps it and makes it once ready, as a fresh tap would: through `RatchetSessions.declareInSet`, so the fold and
 * the decline apply then.
 *
 * - **At most one per peer:** a second tap at the held mark adds nothing. A tap at a later mark replaces the held entry:
 *   the loss that moved the mark covers the first tap, not this one, so this one is held in its place.
 * - **In memory:** a restart drops every held reset, and the user resets again.
 * - **A loss drops it:** any loss heard from the peer or declared toward it after the tap, whatever minted the declaration
 *   (the 48 h retry, the heuristic, the lock, a restore), covers the reset. Each entry keeps the peer's
 *   [RatchetSessions.lossMark] as read before the tap, and a later mark drops it.
 * - **Leaving the keep set drops it** at the start pass and the 60 s pass. A peer that leaves and returns between two
 *   passes may still get it, at the cost of one declaration.
 *
 * Pure: the caller reads the keep set, the marks and readiness, and sends.
 */
class HeldOnDemandResets(
    /**
     * Peer to the loss mark read before its tap; a seam for a test that steps between [take]'s read and its remove. It must
     * give an atomic `compute`, as `ConcurrentHashMap` does: [hold] reads its outcome from the last run of the lambda.
     */
    private val held: ConcurrentMap<String, Long> = ConcurrentHashMap(),
) {
    /**
     * Holds [peerId]'s reset with its loss mark [mark] as read before the tap: true when none was held or the held one is
     * at an earlier mark (replaced: a loss since that tap covers it, and the next release would drop it); false when one
     * is held at [mark] or later already, which covers this tap. Marks only rise, so an earlier [mark] is a tap a counted
     * loss covers. Atomic per peer: a [take] that read the replaced mark then finds none to take.
     */
    fun hold(
        peerId: String,
        mark: Long,
    ): Boolean {
        var placed = false
        held.compute(peerId) { _, old ->
            if (old == null || mark > old) {
                placed = true
                mark
            } else {
                placed = false
                old
            }
        }
        return placed
    }

    /** Whether a reset toward [peerId] is held. */
    operator fun contains(peerId: String): Boolean = held.containsKey(peerId)

    /** The peers a reset is held toward. */
    fun peers(): Set<String> = held.keys.toSet()

    /**
     * Whether [peerId]'s held reset goes now ([Take.GO], taken), waits ([Take.WAITS], kept: this phone isn't [ready]), was
     * dropped now ([Take.DROPPED]: a loss since the tap moved [markNow] past the held mark, or the peer isn't [kept]), or
     * none is held ([Take.NONE]). One caller alone takes a given hold. A release the ratchet still holds back for
     * readiness is put back with [hold] at [markNow].
     */
    fun take(
        peerId: String,
        kept: Boolean,
        markNow: Long,
        ready: Boolean,
    ): Take {
        val mark = held[peerId] ?: return Take.NONE
        return when {
            !kept || markNow != mark -> if (held.remove(peerId, mark)) Take.DROPPED else Take.NONE
            !ready -> Take.WAITS
            held.remove(peerId, mark) -> Take.GO
            else -> Take.NONE
        }
    }

    /** Drops [peerId]'s held reset, if any; true when one was held. */
    fun drop(peerId: String): Boolean = held.remove(peerId) != null

    /** What [take] found. */
    enum class Take {
        /** None held. */
        NONE,

        /** Held, and dropped now: a loss since the tap covers it, or the peer left the keep set. */
        DROPPED,

        /** Held, and still held: this phone isn't ready toward the peer yet. */
        WAITS,

        /** Held, and taken to go now. */
        GO,
    }
}
