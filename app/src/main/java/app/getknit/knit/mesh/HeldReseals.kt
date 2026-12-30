package app.getknit.knit.mesh

import app.getknit.knit.data.message.HeldResealEntity
import app.getknit.knit.data.message.HeldResealSize
import app.getknit.knit.mesh.crypto.ratchet.SessionTransactor
import app.getknit.knit.mesh.spool.ScopeRegistry
import java.util.concurrent.atomic.AtomicLong

/**
 * Our re-seals of DMs, kept for the link (#434, ADR 2026-10.dmgw's 2026-12-29 amendment). A re-seal keeps its DM's id, and
 * every custody keeps the first bytes stored under an id, so once both live passes of a re-seal (the reset's, then the one
 * past the routers' dedup window) have missed the peer, custody serves it only the original, sealed under the session its
 * loss took. The relay plane already holds the re-seal for a spool (`ResealHold`); this is the radio's half. Every re-seal
 * of a DM to a peer is kept here byte for byte, persisted, and sent point to point while that peer is linked, until its ✓✓.
 * No new seal, no wire change, and custody's keep-first rule is left as it is.
 *
 * The rules, each a defect the design pass named:
 *
 * - **One row per (peer, DM), the newest seal.** Two re-seals of one id can finish out of order (a tick against an
 *   inbound reset), so a write replaces the row only when it wins ([wins]): first by the peer's current session, read
 *   before the write (a copy whose session moved never displaces one whose session holds, and always loses to one), then
 *   by the envelope's `sentAt` and this phone's seal order ([newer]): a set peer's copy travels on its seal's own stamp, a
 *   classical one keeps the written time and is ordered by [nextSeq], drawn right after the seal from a start read before
 *   it ([primeSeq]). A newer write starts the back-off again.
 * - **The flood is no attempt.** A new copy is due at the next look ([isDue]).
 * - **Due:** never sent on a link; or a link to the peer came up since its last send and that send is at least the
 *   routers' dedup window old ([SeenSet.DEFAULT_TTL_MS]: inside it the far router, and on Bluetooth the link's crossing
 *   memo, drop the copy as a duplicate); or its back-off ran out, [ResetReseal.SECOND_PASS_MS] doubling to [MAX_BACKOFF_MS]
 *   per send, so a link that stays up for days still retries past the crossing memo, and one that flaps (Wi-Fi Aware) is
 *   not sent the copy at every link-up. At most [ResealRuns.BATCH] a peer a look, oldest seal first.
 * - **Gone:** its DM is ticked or its row is gone; it is [TTL_MS] past the signed envelope's own `sentAt` (never the
 *   row's write time); the session it was sealed under can no longer be sent on at our side ([sessionMoved]: a set
 *   peer's live or our own pending session, a classical peer's current root; a copy, or a root, with no tag keeps until
 *   ack or expiry); the peer is in `blockedNodeIds` (every peer, read before each send), or a set peer is out of the set
 *   or outside the keep set; the DM was deleted (the repository drops the row with it); the bounds ([PER_PEER], and
 *   [OVERALL] rows or [MAX_BYTES] overall, `ResealHold`'s numbers, the largest holder losing its oldest seal first).
 * - **A read that fails** keeps every row of that peer and sends nothing that look.
 *
 * Why a copy under a receive-only session must go (blocking in the design pass): once we hear the peer's loss, a copy
 * sealed under the session it lost can't open there, and each one it meets counts toward another declared loss
 * (`LossRules`' undecryptable count). Why the copy goes with its hop spent ([MeshManager.sendHeldReseals]): the addressee
 * custodies and delivers it, and floods nothing.
 *
 * The rules are here, pure; [MeshManager] reads the facts ([Facts]) and sends. Every write runs in [transact], so a hold,
 * a removal and a send's mark never interleave; a removal and a mark name the seal they judged ([HeldResealEntity.sealSeq]),
 * so a newer copy written meanwhile is never dropped or marked in its place. Nothing here runs under a ratchet lock.
 */
internal class HeldReseals(
    private val store: Store,
    private val transact: SessionTransactor = SessionTransactor.None,
    private val perPeer: Int = PER_PEER,
    private val overall: Int = OVERALL,
    private val maxBytes: Long = MAX_BYTES,
    private val batch: Int = ResealRuns.BATCH,
) {
    /** Where the rows are kept: `held_reseals`. */
    interface Store {
        suspend fun find(
            peerId: String,
            messageId: String,
        ): HeldResealEntity?

        suspend fun put(row: HeldResealEntity)

        /** [peerId]'s rows, oldest seal first. */
        suspend fun rowsOf(peerId: String): List<HeldResealEntity>

        suspend fun peers(): Set<String>

        suspend fun sizes(): List<HeldResealSize>

        suspend fun maxSeq(): Long?

        /** Drops [peerId]'s row of [messageId] while it is still the seal [sealSeq]. */
        suspend fun remove(
            peerId: String,
            messageId: String,
            sealSeq: Long,
        )

        suspend fun removePeer(peerId: String)

        /** Marks [peerId]'s row of [messageId], while it is still the seal [sealSeq], sent at [at]: one more attempt. */
        suspend fun markSent(
            peerId: String,
            messageId: String,
            sealSeq: Long,
            at: Long,
        )
    }

    /** What a look knows of a peer's sessions, read outside the store's transaction. */
    sealed interface Session {
        /** A set peer: the root tags of the sessions it can still be sent on under, and whether it left the set or keep set. */
        data class InSet(
            val sendable: Set<Long>,
            val gone: Boolean = false,
        ) : Session

        /** A classical peer: its §7 row's current root tag, null with none. */
        data class Classical(
            val rootTag: Long?,
        ) : Session
    }

    /** The reads a look takes. Any of them may throw: the look then keeps that peer's rows and sends nothing. */
    interface Facts {
        suspend fun blocked(): Set<String>

        /** Which of [ids], our DMs to [peerId], are ticked. */
        suspend fun acked(
            peerId: String,
            ids: Collection<String>,
        ): Set<String>

        /** Which of [ids], our DMs to [peerId], still have a row. */
        suspend fun present(
            peerId: String,
            ids: Collection<String>,
        ): Set<String>

        suspend fun session(peerId: String): Session
    }

    // This process's seal order, started past the highest held (-1: not read yet). Only an order between seals: never a
    // clock, so a clock stepped back across a restart can't make an older seal look newer.
    private val seq = AtomicLong(-1)

    /**
     * Reads where this process's seal order starts, once: call it before the seal, so the draw right after it
     * ([nextSeq]) never waits on the store between the ratchet lock's release and the draw.
     */
    suspend fun primeSeq() {
        if (seq.get() < 0) seq.compareAndSet(-1, store.maxSeq() ?: 0L)
    }

    /**
     * The next seal order: draw it right after a seal, so two re-seals of one id are ordered as they sealed. After
     * [primeSeq] it never suspends.
     */
    suspend fun nextSeq(): Long {
        primeSeq()
        return seq.incrementAndGet()
    }

    /**
     * Keeps [row], a re-seal just flooded, unless the seal held for its DM wins ([wins]); then trims to the bounds. [session]
     * is the peer's session as read just before, outside this transaction; null when the read failed, and then only the
     * stamp and seal order decide. True when it was kept.
     */
    suspend fun hold(
        row: HeldResealEntity,
        session: Session? = null,
    ): Boolean =
        transact.transact {
            val existing = store.find(row.peerId, row.messageId)
            if (existing != null && !wins(row, existing, session)) return@transact false
            store.put(row.copy(lastSentAt = null, attempts = 0))
            trim(row.peerId)
            true
        }

    /** Drops the oldest seals past the bounds: [row]'s peer's own first, then the largest holder's. */
    private suspend fun trim(peerId: String) {
        // One grouped read a write when nothing is over: the rows themselves are read only for a peer that must lose one.
        var sizes = store.sizes()
        val own = sizes.firstOrNull { it.peerId == peerId }?.count ?: 0
        if (own > perPeer) {
            store.rowsOf(peerId).take(own - perPeer).forEach { store.remove(it.peerId, it.messageId, it.sealSeq) }
            sizes = store.sizes()
        }
        while (true) {
            val count = sizes.sumOf { it.count }
            val bytes = sizes.sumOf { it.bytes }
            val largest =
                when {
                    count > overall -> sizes.maxByOrNull { it.count }
                    bytes > maxBytes -> sizes.maxByOrNull { it.bytes }
                    else -> null
                } ?: return
            val victim = store.rowsOf(largest.peerId).firstOrNull() ?: return
            store.remove(victim.peerId, victim.messageId, victim.sealSeq)
            sizes = store.sizes()
        }
    }

    /** The peers anything is held for. */
    suspend fun peers(): Set<String> = store.peers()

    /** Drops every row toward [peerId]: it is gone, in `blockedNodeIds`, or removed. */
    suspend fun dropPeer(peerId: String) = transact.transact { store.removePeer(peerId) }

    /**
     * One look at [peerId]'s rows at [now]: drops what is gone, and, while the peer is [linked], answers what is due, at most
     * [batch], oldest seal first. [linkUpAt] is when its current link came up, null when unknown. A failed read keeps every
     * row and answers nothing.
     */
    suspend fun look(
        peerId: String,
        now: Long,
        linked: Boolean,
        linkUpAt: Long?,
        facts: Facts,
    ): List<HeldResealEntity> {
        val rows = store.rowsOf(peerId)
        if (rows.isEmpty()) return emptyList()
        val blocked = runCatchingUnlessCancelled { facts.blocked() }.getOrElse { return emptyList() }
        if (peerId in blocked) {
            dropPeer(peerId)
            return emptyList()
        }
        val ids = rows.map { it.messageId }
        val read =
            runCatchingUnlessCancelled {
                Triple(facts.acked(peerId, ids), facts.present(peerId, ids), facts.session(peerId))
            }.getOrElse { return emptyList() }
        val (acked, present, session) = read
        if (session is Session.InSet && session.gone) {
            dropPeer(peerId)
            return emptyList()
        }
        val (gone, kept) =
            rows.partition {
                it.messageId in acked || it.messageId !in present || expired(it, now) ||
                    sessionMoved(it, session)
            }
        if (gone.isNotEmpty()) transact.transact { gone.forEach { store.remove(it.peerId, it.messageId, it.sealSeq) } }
        if (!linked) return emptyList()
        return kept.filter { isDue(it, now, linkUpAt) }.take(batch)
    }

    /** Records that [sent] went over a link at [at]: one more attempt each, the seal each was judged as. */
    suspend fun markSent(
        sent: List<HeldResealEntity>,
        at: Long,
    ) {
        if (sent.isEmpty()) return
        transact.transact { sent.forEach { store.markSent(it.peerId, it.messageId, it.sealSeq, at) } }
    }

    companion object {
        /** Per peer: a DM scope's frame bound, as the relay's hold ([app.getknit.knit.mesh.spool.ResealHold.PER_PEER]). */
        const val PER_PEER = ScopeRegistry.DEFAULT_MAX_FRAMES

        /** Every peer together, by count. */
        const val OVERALL = 1_024

        /** Every peer together, by the bytes of the frames. */
        const val MAX_BYTES = 8L * 1024 * 1024

        /** How long past its envelope's `sentAt` a copy is kept: the relay hold's limit, the spool's scope TTL (48 h). */
        const val TTL_MS = ScopeRegistry.DEFAULT_TTL_MS

        /** The longest back-off between two sends over one link. */
        const val MAX_BACKOFF_MS = 3 * 60 * 60_000L

        /** Whether [incoming] is a newer seal of its DM than [existing]: by the envelope's `sentAt`, then the seal order. */
        fun newer(
            incoming: HeldResealEntity,
            existing: HeldResealEntity,
        ): Boolean =
            incoming.envelopeSentAt > existing.envelopeSentAt ||
                (incoming.envelopeSentAt == existing.envelopeSentAt && incoming.sealSeq > existing.sealSeq)

        /**
         * Whether [incoming] displaces [existing], the seal held for the same DM. Judged first by the peer's current
         * [session], when it was read: a copy whose own session moved never displaces one whose session has not, and one
         * whose session has not always displaces one whose session moved. Two re-seals of one id can finish out of order
         * (a tick's against a reset's), and a classical peer's copies all carry the written time, so the seal order
         * alone can put the dead root's copy on top (crypto review of #434); a peer leaving the set does the same with the
         * stamps, its set copy's later stamp beating its classical one. Otherwise [newer].
         */
        fun wins(
            incoming: HeldResealEntity,
            existing: HeldResealEntity,
            session: Session?,
        ): Boolean {
            if (session != null) {
                val incomingMoved = sessionMoved(incoming, session)
                val existingMoved = sessionMoved(existing, session)
                if (incomingMoved != existingMoved) return existingMoved
            }
            return newer(incoming, existing)
        }

        /** How long after its last send a copy sent [attempts] times waits by back-off alone. */
        fun backoffMs(attempts: Int): Long {
            var wait = ResetReseal.SECOND_PASS_MS
            repeat((attempts - 1).coerceAtLeast(0)) {
                if (wait >= MAX_BACKOFF_MS) return MAX_BACKOFF_MS
                wait *= 2
            }
            return wait.coerceAtMost(MAX_BACKOFF_MS)
        }

        /** Whether [row] is due at [now] on a link that came up at [linkUpAt] (null: unknown, so only the back-off). */
        fun isDue(
            row: HeldResealEntity,
            now: Long,
            linkUpAt: Long?,
        ): Boolean {
            val last = row.lastSentAt ?: return true
            val since = now - last
            if (linkUpAt != null && linkUpAt > last && since >= SeenSet.DEFAULT_TTL_MS) return true
            return since >= backoffMs(row.attempts)
        }

        /** Whether [row] is [TTL_MS] past its envelope's own `sentAt` at [now]. */
        fun expired(
            row: HeldResealEntity,
            now: Long,
        ): Boolean = now - row.envelopeSentAt >= TTL_MS

        /**
         * Whether the session [row] was sealed under can no longer be sent on at our side: a set peer's, not among its live
         * sessions and our own pending one; a classical peer's, not its current root. A copy with no tag, or a classical
         * peer with no root, keeps until ack or expiry.
         */
        fun sessionMoved(
            row: HeldResealEntity,
            session: Session,
        ): Boolean {
            val tag = row.rootTag ?: return false
            return when (session) {
                is Session.InSet -> tag !in session.sendable
                is Session.Classical -> session.rootTag != null && session.rootTag != tag
            }
        }
    }
}
