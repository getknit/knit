package app.getknit.knit.mesh

/**
 * The frame ids whose latest failed open is one that later state on this phone may still cure, so the frame is worth
 * delivering again after a restart: a group frame that met no seed (`GROUP_RATCHET_NO_KEY` / `GROUP_RATCHET_AEAD_FAIL`),
 * a peer's reset our replacement floor refused (`RATCHET_RESET_FLOORED`, ADR 2026-11.sfms) and the follow-ups it
 * explains, and a seed parked for a group we do not hold yet ([PendingGroupKeys]). Read by the spool client through
 * `InboundPipeline.mayOpenLater`, which persists a §9.6 accounted id (docs/SPOOL_PROTOCOL.md, ADR 062) only when this
 * says false: a frame in the 24–48 h band is one custody refuses dead on arrival, so none of the custody replays
 * (`MeshManager.replayCustodiedGroupFrames`, `replayCustodiedSeedDms`, sfms' follow-up replay) can ever hand it back,
 * and the spool's re-pull after a restart is its one way in. A stale true costs that re-pull, which every band frame
 * took before the accounted set was persisted; a false that should have been true costs the frame, so every doubt
 * leans true.
 *
 * Keyed by envelope id, never by router admission: the copy that failed may have come over a radio, and the spool's copy
 * of the same id then dedups at `MeshRouter.handleInbound` without reaching the pipeline. Each id remembers the senders
 * whose frame under it failed, and an open clears only its own sender ([opened]): an id is cleartext on the air, and
 * another signer's frame under it opening must not clear the real one.
 *
 * In memory, bounded to [maxIds] ids evicted oldest first (a re-noted id moves to the newest end) and [MAX_SENDERS_PER_ID]
 * senders per id. The spool reads it on the call stack that delivered its copy, so the entries it leans on are minutes
 * old at most (the router's dedup window, for a radio copy that failed first). No I/O, no side effect on read; every
 * method is `@Synchronized`.
 */
class OpenableLater(
    maxIds: Int = MAX_IDS,
) {
    // id -> senders whose frame under it failed curably, insertion-ordered so the eldest id is the oldest noted.
    private val byId =
        object : LinkedHashMap<String, LinkedHashSet<String>>(32, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LinkedHashSet<String>>): Boolean = size > maxIds
        }

    /** Records that [senderId]'s frame [id] failed in a way later state may cure. */
    @Synchronized
    fun note(
        id: String,
        senderId: String,
    ) {
        val senders = byId.remove(id) ?: LinkedHashSet()
        senders.remove(senderId)
        senders.add(senderId)
        while (senders.size > MAX_SENDERS_PER_ID) senders.remove(senders.first())
        byId[id] = senders
    }

    /** [senderId]'s frame [id] opened: it needs no later delivery. Another sender's entry under the id stays. */
    @Synchronized
    fun opened(
        id: String,
        senderId: String,
    ) {
        val senders = byId[id] ?: return
        if (senders.remove(senderId) && senders.isEmpty()) byId.remove(id)
    }

    /** Whether any frame under [id] last failed curably and has not opened since. Reads only. */
    @Synchronized
    fun contains(id: String): Boolean = byId.containsKey(id)

    /** How many ids are held. */
    @Synchronized
    fun size(): Int = byId.size

    companion object {
        /**
         * 512: the spool's own per-scope listing bound, so one scope's whole backlog pulled ahead of its seed fits. The
         * spool reads each id right after its own delivery, so eviction only matters for a radio copy that failed minutes
         * before the spool's copy, behind more than this many newer curable failures; that loses the frame's one
         * re-pull after a restart, nothing sooner.
         */
        const val MAX_IDS = 512

        /** Distinct signers remembered under one id; more is another signer reusing the id, and the oldest gives way. */
        const val MAX_SENDERS_PER_ID = 4
    }
}
