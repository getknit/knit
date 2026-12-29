package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RelayEnvelope

/**
 * One relay's view of the copy count ([SpoolCopies], the session-set contract §11): the questions a heal round asks of it
 * for a scope, with the counting key, the peer's-frame rule and each copy's life worked out in one place. Only DM-form
 * scopes are counted ([peerOf]); every question about a group or a commons answers as if there were no count.
 *
 * A frame a scope can't count is held aside there ([counts] false): never folded, pushed or pulled, and accounted when a
 * listing shows the spool holds it anyway. The peer's own frame goes into its unit anchor alone, once per relay; ours into
 * any scope with a place and a push left. A copy into the pair scope (revision 166) or a declaration's into its armed restore
 * anchor (revision 155) spends no place ([placeFree]).
 */
internal class ScopeCopyCount(
    private val copies: SpoolCopies,
    // The relay's key in the count (`SpoolAccountedLedger.spoolKey`).
    private val spoolKey: String,
    // This phone's wall clock: a copy's life starts at its `sentAt`, or now for a stamp past the skew bound ahead ([startOf]).
    private val clock: () -> Long,
    // A scope's TTL as this relay applies it: a counted copy's life is its start ([startOf]) plus this.
    private val ttlOf: (Scope) -> Long,
) {
    /** Whether [env]'s copy [idHex] may fold into [scope] here: counted there already, or a place and a push are left. */
    fun counts(
        scope: Scope,
        idHex: String,
        env: RelayEnvelope,
        // Whether a counted blob's re-push is free: not once the memo of what this relay was sent
        // evicted it at its cap.
        free: Boolean = true,
        // The copy's frame signature, hex: one a floor debt recorded, held or carried by custody, takes the debt's place and its
        // push past the cap (revision 201). An original's never matches.
        sigHex: String? = null,
    ): Boolean {
        val peer = peerOf(scope) ?: return true
        val key = SpoolCopies.key(env, peer)
        val peerFrame = scope.set && env.senderId == peer
        if (peerFrame && scope.rank?.unit != 0) return copies.isCounted(spoolKey, key, idHex)
        return copies.mayPush(
            spoolKey,
            key,
            scope.idHex,
            idHex,
            peerFrame,
            free = free,
            placeFree = placeFree(scope, env),
            sigHex = sigHex,
        )
    }

    /**
     * A listing holds [env]'s copy [idHex] in [scope]: counted there if a place is left (a listing spends no push). True when
     * it is counted now, or the scope isn't counted at all; false for a copy the scope can't count.
     */
    fun listed(
        scope: Scope,
        idHex: String,
        env: RelayEnvelope,
    ): Boolean {
        val peer = peerOf(scope) ?: return true
        val peerFrame = scope.set && env.senderId == peer
        if (peerFrame && scope.rank?.unit != 0) return false
        val key = SpoolCopies.key(env, peer)
        return copies.onListed(spoolKey, key, peer, scope.idHex, idHex, lifeOf(scope, env), peerFrame, placeFree = placeFree(scope, env))
    }

    /** The spool took [blobHex], a copy of [env], into [scope]: a new scope spends a place, a new blob a push. */
    fun pushed(
        scope: Scope,
        blobHex: String,
        env: RelayEnvelope,
        // As [counts]' `free`: a re-push that wasn't free spends a push.
        free: Boolean = true,
    ) {
        val peer = peerOf(scope) ?: return
        val key = SpoolCopies.key(env, peer)
        copies.onPushed(spoolKey, key, peer, scope.idHex, blobHex, lifeOf(scope, env), spend = !free, placeFree = placeFree(scope, env))
    }

    /** Whether our attachment [aHash] may go into [scope] as [aidHex]: counted there, or a place is left. */
    fun attachmentMayPush(
        scope: Scope,
        aHash: String,
        aidHex: String,
    ): Boolean {
        val peer = peerOf(scope) ?: return true
        return copies.mayPush(
            spoolKey,
            SpoolCopies.attachmentKey(peer, aHash),
            scope.idHex,
            aidHex,
            countPushes = false,
            placeFree = pairCopy(scope),
        )
    }

    /** The spool holds every chunk of [ref] in [scope] as [aidHex]: by our puts, or [listed] already. Spends a place. */
    fun attachmentTaken(
        scope: Scope,
        ref: ScopeAttachments.Ref,
        aidHex: String,
        listed: Boolean,
    ) {
        val peer = peerOf(scope) ?: return
        val key = SpoolCopies.attachmentKey(peer, ref.aHash)
        val until = startOf(ref.sentAt) + ttlOf(scope)
        if (listed) {
            copies.onListed(spoolKey, key, peer, scope.idHex, aidHex, until, placeFree = pairCopy(scope))
        } else {
            copies.onPushed(spoolKey, key, peer, scope.idHex, aidHex, until, countPushes = false, placeFree = pairCopy(scope))
        }
    }

    /**
     * Whether [env] is a declaration going into its armed restore anchor (revision 155): such a copy spends no place. A
     * restorer's set may hold four sessions toward the peer after §6's retries, each a scope the declaration goes into, and
     * the anchor, the one scope the peer still reads, would be the fifth. The anchor's id list confines it to declarations
     * ([ScopeFrames.mayRefill]); its pushes still count.
     */
    private fun anchorCopy(
        scope: Scope,
        env: RelayEnvelope,
    ): Boolean = scope.restoreAnchor && scope.anchorFrameIds?.contains(env.id) == true

    /**
     * Whether [env]'s copy into [scope] spends no place: one into the pair scope ([pairCopy]) or a declaration into its armed
     * restore anchor ([anchorCopy]). Its pushes still count.
     */
    private fun placeFree(
        scope: Scope,
        env: RelayEnvelope,
    ): Boolean = pairCopy(scope) || anchorCopy(scope, env)

    /**
     * Whether [scope] is the peer's pair scope (spec §3.5), whose copies spend no place (revision 166): the count bounds new
     * scope ids, and a pair has one pair scope whose id never changes, so churn can't multiply it. Counted, it could be
     * refused as the fifth place, and it is the only scope a reinstalled peer with no live session reads. A frame's copy
     * still spends a push; an attachment spends none anywhere.
     */
    private fun pairCopy(scope: Scope): Boolean = scope.pair

    /** A counted copy's end: its start ([startOf]) plus the scope's TTL. */
    private fun lifeOf(
        scope: Scope,
        env: RelayEnvelope,
    ): Long = startOf(env.sentAt) + ttlOf(scope)

    /**
     * Where a counted copy's life starts (§11 under revision 164): its [sentAt] while that lies at most `MAX_FUTURE_SKEW_MS`
     * ahead of the clock, now past that. Inside the skew the frame stays pushable until its own `sentAt` plus the TTL, so the
     * count lasts as long. Past it the stamp was written by a clock since stepped back, and a re-seal keeps it: an end read
     * from it would lie past [SpoolCopies.ENTRY_LIFE_BOUND_MS] ahead and [SpoolCopies.expire] would start a fresh count each
     * table derivation. Read from now, the fresh count lasts until the clock steps back again, with the skew as slack for a
     * small correction. iOS differs past the skew: it takes no age from the stamp, and the count lasts while something holds
     * the frame (revision 164).
     */
    private fun startOf(sentAt: Long): Long {
        val now = clock()
        return if (sentAt - now <= Protocol.MAX_FUTURE_SKEW_MS) sentAt else now
    }

    companion object {
        /** The peer a DM-form scope counts copies for, or null for a scope the count leaves alone (a group, a commons). */
        fun peerOf(scope: Scope): String? = scope.peerId?.takeIf { scope.commonsId == null }

        /**
         * The frames whose attachments a scope heals: [frames] without those whose copy is held aside there ([asideSigs], by
         * signature hex) and not accounted either. Such a frame doesn't ride the scope, so neither does its attachment.
         */
        fun attachmentFrames(
            frames: List<CarriedFrame>,
            asideSigs: Set<String>,
        ): List<CarriedFrame> = if (asideSigs.isEmpty()) frames else frames.filterNot { hex(it.sig) in asideSigs }
    }
}
