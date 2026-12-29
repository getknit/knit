package app.getknit.knit.mesh

import app.getknit.knit.data.MessageRepository

/**
 * [ResendQuota]'s store over the database (the session-set contract §6, revisions 86 to 92): the live copies in
 * `resent_copies` and the waits in `resend_waits`, through [messages].
 */
internal class ResendQuotaStore(
    private val messages: MessageRepository,
    // This phone's node id, for [owedTo]'s read of our own unacked DMs.
    private val me: suspend () -> String = { "" },
) : ResendQuota.Store {
    override suspend fun record(
        tag: String,
        at: Long,
    ) = messages.recordResentCopy(tag, at)

    override suspend fun live(now: Long): Set<String> = messages.liveResentCopies(now)

    override suspend fun waits(): List<ResendQuota.Wait> =
        messages.resendWaits().mapNotNull { row ->
            val kind = ResendQuota.WaitKind.of(row.kind) ?: return@mapNotNull null
            ResendQuota.Wait(row.seq, row.peerId, kind, row.ids.split(',').filter { it.isNotEmpty() }, row.heldAt)
        }

    override suspend fun addWait(
        peer: String,
        kind: ResendQuota.WaitKind,
        ids: List<String>,
        at: Long,
    ): Long = messages.addResendWait(peer, kind.code, ids, at)

    override suspend fun updateWait(
        seq: Long,
        ids: List<String>,
    ) = messages.updateResendWait(seq, ids)

    override suspend fun removeWait(seq: Long) = messages.removeResendWait(seq)

    override suspend fun removeWaitsOf(peer: String) = messages.forgetResendWaitsOf(peer)

    override suspend fun owedTo(peer: String): Set<String> =
        messages.unackedDmsTo(peer, me(), since = Long.MIN_VALUE).mapTo(HashSet()) {
            it.id
        }
}
