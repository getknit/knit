package app.getknit.knit.mesh

import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.message.HeldResealEntity
import app.getknit.knit.data.message.HeldResealSize

/** [HeldReseals]' store over the database (#434): the rows of `held_reseals`, through [messages]. */
internal class HeldResealsStore(
    private val messages: MessageRepository,
) : HeldReseals.Store {
    override suspend fun find(
        peerId: String,
        messageId: String,
    ): HeldResealEntity? = messages.heldReseal(peerId, messageId)

    override suspend fun put(row: HeldResealEntity) = messages.putHeldReseal(row)

    override suspend fun rowsOf(peerId: String): List<HeldResealEntity> = messages.heldResealsOf(peerId)

    override suspend fun peers(): Set<String> = messages.heldResealPeers()

    override suspend fun sizes(): List<HeldResealSize> = messages.heldResealSizes()

    override suspend fun maxSeq(): Long? = messages.maxHeldResealSeq()

    override suspend fun remove(
        peerId: String,
        messageId: String,
        sealSeq: Long,
    ) = messages.removeHeldReseal(peerId, messageId, sealSeq)

    override suspend fun removePeer(peerId: String) = messages.forgetHeldResealsOf(peerId)

    override suspend fun markSent(
        peerId: String,
        messageId: String,
        sealSeq: Long,
        at: Long,
    ) = messages.markHeldResealSent(peerId, messageId, sealSeq, at)
}
