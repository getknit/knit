package app.getknit.knit.mesh.spool

import app.getknit.knit.data.crypto.PqSpoolWrapper
import app.getknit.knit.data.crypto.PublishedPqKeys
import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Our own `pqkeys` frame as the spool carries it (ADR 2026-11.d97g; the pqxdh contract §5, revisions 1, 3 and 5;
 * `docs/SPOOL_PROTOCOL.md` C-4.4-15 to C-4.4-18). Never the published frame: a phone publishes one a week, a DM or pair
 * scope keeps a frame 48 h, and past that age C-9.2-1's outward guard and the spool's tombstones (S-6.2-4) refuse the
 * old bytes. The spool gets a **wrapper** instead: the published frame's payload byte for byte (its `version` and both
 * inner signatures unchanged, so it is no publish, and a member that holds the frame ignores it as an equal version)
 * under a new canonical id, `sentAt` our clock at the wrap, and a fresh Ed25519 frame signature.
 *
 * One wrapper serves every scope, persisted beside the published frame in `identity.key`
 * (`IdentityKeyStore.pqSpoolWrapper`): one per scope, or one per process, would mint a new id at each and pile stale 9 kB
 * blobs toward every scope's frame cap. A publish drops it, so the next round wraps the new frame. [current] re-wraps it
 * once it is half a scope's retention old (24 h for the 48 h DM scope, so a live copy is always listed) and stores the new
 * one before it hands it out, so nothing is pushed that a restart would forget. Key answers and the flood serve the
 * published frame, never this.
 *
 * Pure but for its seams: [published], [stored] and [record] are `identity.key`'s; [signRaw] is the Ed25519 signer every
 * frame of ours is signed with; [lock] is the one every publish of the frame takes (`MeshManager`'s profile lock), so a
 * wrap of an older publication never lands after a newer publish dropped its wrapper.
 */
class SpoolPqKeys(
    private val on: () -> Boolean,
    private val published: () -> PublishedPqKeys?,
    private val stored: () -> PqSpoolWrapper?,
    private val record: (PqSpoolWrapper) -> Unit,
    private val signRaw: (ByteArray) -> ByteArray,
    private val lock: Mutex,
    private val clock: () -> Long,
    private val newId: () -> String = FrameId::new,
) {
    /**
     * Our `pqkeys` for a round whose scopes keep frames [ttlMs] (the smallest, when the round heals several): the stored
     * wrapper while it is younger than half of that, else a new wrapper, stored before it is returned. Null while
     * post-quantum is off or nothing is published. Throws what [record] or [signRaw] throws; nothing is stored then.
     */
    suspend fun current(ttlMs: Long): CarriedFrame? {
        if (!on()) return null
        // Floored, so a scope declaring a tiny retention can't make every round re-wrap (a new 9 kB blob each time).
        val ttl = ttlMs.coerceAtLeast(MIN_REWRAP_TTL_MS)
        return lock.withLock {
            val frame = published() ?: return@withLock null
            val now = clock()
            val wrapper = stored()?.takeUnless { due(it, now, ttl) || !wraps(it, frame) } ?: wrap(frame, now)?.also(record)
            wrapper?.let(::carried)
        }
    }

    /** [published]'s frame under a new id, stamped [now] and signed afresh; null for a record that is no `pqkeys` frame. */
    private fun wrap(
        published: PublishedPqKeys,
        now: Long,
    ): PqSpoolWrapper? {
        val env = WireCodec.decodeEnvelope(published.signed)?.takeIf { it.type == FrameType.PQKEYS } ?: return null
        val signed =
            WireCodec.encodeEnvelope(
                RelayEnvelope(
                    type = env.type,
                    id = newId(),
                    senderId = env.senderId,
                    sentAt = now,
                    recipientId = env.recipientId,
                    group = env.group,
                    payload = env.payload,
                ),
            )
        return PqSpoolWrapper(signed, signRaw(signed), now)
    }

    companion object {
        /**
         * The least retention [current] re-wraps for: half of it, 3 h, is the shortest a wrapper lives. A scope's declared
         * retention is the spool's word, and one of minutes would otherwise mint a fresh wrapper every round.
         */
        const val MIN_REWRAP_TTL_MS = 6 * 60 * 60_000L

        /**
         * Whether [wrapper] still wraps [published] (defence in depth, the stage 2b security review): its payload — the
         * frame's `version` and both inner signatures — byte for byte the published frame's. A publish drops the wrapper; one
         * that survived some other way is never handed out for a frame it does not carry.
         */
        fun wraps(
            wrapper: PqSpoolWrapper,
            published: PublishedPqKeys,
        ): Boolean {
            val ours = WireCodec.decodeEnvelope(wrapper.signed) ?: return false
            val theirs = WireCodec.decodeEnvelope(published.signed) ?: return false
            return ours.type == FrameType.PQKEYS && ours.senderId == theirs.senderId && ours.payload.contentEquals(theirs.payload)
        }

        /**
         * Whether [wrapper] is owed a re-wrap at [now] for scopes that keep frames [ttlMs]: once it is half of that old
         * (revision 5), or stamped past our clock's future window, which only a clock that stepped back leaves. Kept, a
         * wrapper from the future would not be re-wrapped for as long as the step, while the spool ages it out from its
         * arrival and then refuses the same bytes as a tombstone.
         */
        fun due(
            wrapper: PqSpoolWrapper,
            now: Long,
            ttlMs: Long,
        ): Boolean = wrapper.sentAt <= now - ttlMs / 2 || wrapper.sentAt > now + Protocol.MAX_FUTURE_SKEW_MS

        /** [wrapper] as a frame a round seals beside custody's, or null if its bytes do not decode. */
        fun carried(wrapper: PqSpoolWrapper): CarriedFrame? =
            WireCodec.decodeEnvelope(wrapper.signed)?.let { CarriedFrame(envelope = it, sig = wrapper.sig, signed = wrapper.signed) }
    }
}
