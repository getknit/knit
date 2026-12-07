package app.getknit.knit.mesh

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What became of the `CTL_GROUP_KEY_ACK` the pipeline owed each `(group, sender)` seed it adopted, so the acceptance
 * watcher's ack on accept (`MeshManager.ackSeedsOnGroupAccept`, ADR 2026-12.ajfq) does not seal a second ack for the
 * epoch the pipeline's post-commit ack (`InboundPipeline.ackGroupSeed`) sealed for the same adoption.
 *
 * The race it closes (a regression from #387's f0b1bf1c7, `CustodyLabTest`'s card-only contact): the user accepts a
 * group before its seed lands, so the group enters the watcher's accepted set only when the seed's own commit writes its
 * row. That pass reads the never-sealed members at its start, and the pipeline's ack, its gate now open, seals beside it;
 * when the read came first, both acked the same epoch, and the sender's chain took a DM it should not have.
 *
 * - **Marked before the commit, never inside it.** The pipeline [begin]s a [Ticket] for every `CTL_GROUP_KEY` before
 *   its ratchet commit, and the watcher is woken only by that commit, so a pass that the seed's own row triggered always
 *   finds the ticket. Nothing here suspends or locks: the pass's own ack reaches the transaction and the ratchet mutex,
 *   and the commit closure already holds both, so any shared lock would deadlock inbound against the watcher.
 * - **Settled as soon as the seal returns**, before the ack is originated, and in a `finally` on every other exit (not
 *   committed, nothing adopted, a throw, cancellation). An unsettled ticket would stall the single acceptance collector.
 * - **The pass waits, then decides** ([awaitAndTake]): it skips its ack only when the last settled outcome is
 *   [Outcome.Sealed] at exactly the epoch it would ack (never `≥`: the pipeline acks the highest adopted number, the pass
 *   the newest mint, ADR 2026-12.ajfq). [Outcome.Quiet], [Outcome.CannotSeal], [Outcome.Failed] or no record leave the
 *   pass's own rule in force. A ticket still pending never by itself suppresses an ack: a re-sent seed whose gate read
 *   quiet just before another trigger accepted the group would go unacked until the next re-send.
 * - **The pipeline's ack is never suppressed.** Every re-sent copy of an unacked seed is still answered there (lost-ack
 *   recovery); this only gates the pass's line.
 * - **Concurrent copies** (custody and a link, or a spool pull) each hold their own ticket, and the pass awaits them all.
 *
 * Bounded without a cap or a timer: one record per `(group, sender)` of a group we hold, replaced in place, taken by the
 * pass that consumes it and dropped with its group ([retainGroups]); tickets live only while their frame is in flight.
 * In memory only: a restart loses the records, which leaves the pass on its own never-sealed rule, as before this class.
 * Pure (no Android), JVM-tested (`SeedAckLedgerTest`).
 */
class SeedAckLedger {
    /** What one adoption's ack came to. */
    sealed interface Outcome {
        /** The ack for [epoch] was sealed (it is being originated). */
        data class Sealed(
            val epoch: Int,
        ) : Outcome

        /** The ack was held: we are quiet toward the sender (`AnswerSeal.Quiet`). The pass owes it. */
        data object Quiet : Outcome

        /** The ack could not seal (no bundle, no session). */
        data object CannotSeal : Outcome

        /** A seed was adopted and the ack's fate is unknown (a throw, cancellation): the record is dropped. */
        data object Failed : Outcome

        /** Nothing was adopted (not committed, nothing worth acking): any earlier record stands. */
        data object NotAdopted : Outcome
    }

    private data class Key(
        val groupId: String,
        val senderId: String,
    )

    /** The tickets in flight for one key and the last settled outcome, if any. Immutable, replaced through [slots]. */
    private data class Slot(
        val pending: List<Ticket> = emptyList(),
        val record: Outcome? = null,
    )

    private val slots = ConcurrentHashMap<Key, Slot>()

    /** One `CTL_GROUP_KEY` frame in flight. [settle] it exactly once; later calls do nothing. */
    inner class Ticket internal constructor(
        groupId: String,
        senderId: String,
    ) {
        private val key = Key(groupId, senderId)
        private val done = AtomicBoolean(false)
        internal val settled = CompletableDeferred<Unit>()

        /** Whether [settle] has run. */
        val isSettled: Boolean get() = done.get()

        /** Records [outcome] for the key (see [Outcome]) and releases any pass waiting on this ticket. Never suspends. */
        fun settle(outcome: Outcome) {
            if (!done.compareAndSet(false, true)) return
            slots.compute(key) { _, slot ->
                val current = slot ?: Slot()
                val record =
                    when (outcome) {
                        is Outcome.Sealed, Outcome.Quiet, Outcome.CannotSeal -> outcome
                        Outcome.Failed -> null
                        Outcome.NotAdopted -> current.record
                    }
                Slot(current.pending - this, record).takeUnless { it.pending.isEmpty() && it.record == null }
            }
            settled.complete(Unit)
        }
    }

    /** Registers a frame carrying a seed for [groupId] from [senderId], before its commit. Never suspends. */
    fun begin(
        groupId: String,
        senderId: String,
    ): Ticket {
        val ticket = Ticket(groupId, senderId)
        slots.compute(Key(groupId, senderId)) { _, slot -> (slot ?: Slot()).let { it.copy(pending = it.pending + ticket) } }
        return ticket
    }

    /**
     * Waits for every ticket in flight for [groupId] from [senderId] when called (holding nothing), then takes and
     * returns the last settled outcome, or null if none. Tickets begun while waiting are not waited for: their
     * adoption's own ack is the pipeline's, and the pass judges what had landed when it looked.
     */
    suspend fun awaitAndTake(
        groupId: String,
        senderId: String,
    ): Outcome? {
        val key = Key(groupId, senderId)
        slots[key]?.pending?.forEach { it.settled.await() }
        var taken: Outcome? = null
        slots.computeIfPresent(key) { _, slot ->
            taken = slot.record
            slot.copy(record = null).takeUnless { it.pending.isEmpty() }
        }
        return taken
    }

    /** Drops the records of every group not in [held] (left, deleted); tickets in flight stay until they settle. */
    fun retainGroups(held: Set<String>) {
        for (key in slots.keys) {
            if (key.groupId in held) continue
            slots.computeIfPresent(key) { _, slot -> slot.copy(record = null).takeUnless { it.pending.isEmpty() } }
        }
    }

    companion object {
        /** Whether the pass should leave its ack to the pipeline: [record] is a sealed ack at exactly [epoch]. */
        fun sealedAt(
            record: Outcome?,
            epoch: Int,
        ): Boolean = record is Outcome.Sealed && record.epoch == epoch
    }
}
