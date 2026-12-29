package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId

/**
 * What a lost database key marks (the session-set contract §3, §10 and §13, revisions 176 and 183, Android only). The
 * loss deletes `knit.db`, pins and contacts included, and keeps `identity.key`, whose option (d) record holds the inits
 * this phone answered up to the loss. Without the marks, a re-served copy of one re-added its session once the peer was
 * pinned again, with none of the session's history, and the peer's frames under it failed until the heuristic declared
 * (the set soak, seed 372).
 *
 * The first start after the loss marks them before the transport (`MeshManager.markLostKeyIfPending`, revision 53's
 * order), through [RatchetSessions.markAnsweredBeforeLoss]: per peer, as a restore marks them, with a state loss and no
 * reset after the wipe (revision 183). The state loss's declaration is owed from the peer's entry and minted as v4 once the
 * peer is kept and its `pqkeys` are held; this phone's own classical §7 reset, which the peer's lock refuses, never
 * stands in for it. Without that, a reset the lock refused held the heuristic behind its 6 h floor while the peer sealed
 * under a session the marks had dropped (Android's Q1 order). Toward a peer the record doesn't name, the phone still
 * declares by the heuristic (§10).
 */
object LostDatabaseKey {
    /**
     * [record]'s ids by peer for a loss at [lostAt], both this phone's clock: every entry answered within
     * [IdentityKeyStore.ANSWERED_TTL_MS] before the loss. An init answered more than 48 h before the loss isn't marked, as
     * the record itself keeps none past then. There is no upper bound: the two stamps are one clock read at two moments,
     * and a clock stepped back between an answer and the wipe stamps the loss before the answer, so a bound would drop a
     * real answered init and leave its re-serve free to re-add the session. Nothing answered after the loss can be in the
     * record when the marks are written: no init is answered between the wipe and the first start's marks, and on a retry
     * a peer answered since is in the set and skipped ([RatchetSessions.markAnsweredBeforeLoss]). An alias of the wrong
     * size marks nothing. Pure.
     */
    fun marks(
        record: List<AnsweredInit>,
        lostAt: Long,
    ): Map<String, List<SessionId>> =
        record
            .filter { it.alias.size == SessionId.SIZE && lostAt - it.at < IdentityKeyStore.ANSWERED_TTL_MS }
            .groupBy({ it.peerId }, { SessionId.of(it.alias) })
            .mapValues { (_, ids) -> ids.distinct() }
}
