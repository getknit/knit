package app.getknit.knit.data

import app.getknit.knit.data.changes.DataChange
import app.getknit.knit.data.changes.DataChangeSink
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.message.AttachmentFetchRow
import app.getknit.knit.data.message.AttachmentIdentityRow
import app.getknit.knit.data.message.AttachmentNamer
import app.getknit.knit.data.message.BlockedFrame
import app.getknit.knit.data.message.BlockedFrameEntity
import app.getknit.knit.data.message.CommonsAttachmentRow
import app.getknit.knit.data.message.ConversationActivity
import app.getknit.knit.data.message.ConversationAt
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.ConversationSender
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeletedDmEntity
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.HeldResealEntity
import app.getknit.knit.data.message.HeldResealSize
import app.getknit.knit.data.message.MessageDao
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.MessagePlace
import app.getknit.knit.data.message.MissingAttachment
import app.getknit.knit.data.message.OwnPost
import app.getknit.knit.data.message.PeerAttachment
import app.getknit.knit.data.message.PeerSentAt
import app.getknit.knit.data.message.QuoteSettlement
import app.getknit.knit.data.message.ResendPassEntity
import app.getknit.knit.data.message.ResendWaitEntity
import app.getknit.knit.data.message.ThreadHeadRow
import app.getknit.knit.data.ratchet.SessionSetRows
import app.getknit.knit.data.search.SearchQuery
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.runCatchingUnlessCancelled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Single source of truth for chat messages. Retention caps ([sweepRetention]) bound the table against a
 * Sybil flood — the rooms and strangers' request threads, which anyone in radio range can write into. An
 * accepted thread is unbounded on purpose: it is the user's own history. The caps are constructor params
 * (with production defaults) so tests can drive tiny ones.
 *
 * No reader here returns a whole table or a whole thread. The chat screen reads a window
 * ([observeNewestMessages]) and the list screens read per-thread summaries ([observeNewestPerConversation]
 * and its companions), so a thread's length costs nothing at open.
 */
@Suppress("TooManyFunctions", "LargeClass") // one thin delegate per query the screens and the mesh read, as MessageDao has
class MessageRepository(
    private val dao: MessageDao,
    private val nearbyMaxMessages: Int = DEFAULT_NEARBY_MAX_MESSAGES,
    private val nearbyMaxAgeMs: Long = DEFAULT_NEARBY_MAX_AGE_MS,
    private val roomMaxPerStranger: Int = DEFAULT_ROOM_MAX_PER_STRANGER,
    private val maxPerPendingThread: Int = DEFAULT_MAX_PER_PENDING_THREAD,
    private val pendingThreadMaxAgeMs: Long = DEFAULT_PENDING_THREAD_MAX_AGE_MS,
    private val maxPendingThreads: Int = DEFAULT_MAX_PENDING_THREADS,
    // Told the id of each row a write here touches, after the write (`DataChange`); a no-op outside a debug build.
    private val changes: DataChangeSink = DataChangeSink.NONE,
    // The write transaction a delete and the owed re-answers it drops share (revision 69 §4); the database's in the app.
    private val writeTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
    // When a user's delete lands in the deleted record (the session-set contract §4, revision 80).
    private val clock: () -> Long = System::currentTimeMillis,
    // Whether a delete in [peerId]'s thread joins the deleted record: a peer the session set holds, or one it would enter at
    // a seal (revisions 82 and 85). Asked before the delete's transaction, never inside it. None outside the app's wiring.
    private val recordsDeletesOf: suspend (peerId: String) -> Boolean = { false },
    // `blocked_frames`' bounds (the session-set contract §4, revision 180): parameters only so a case can reach them.
    private val blockedPerEntry: Int = BLOCKED_KEPT_PER_ENTRY,
    private val blockedTotal: Int = BLOCKED_KEPT_TOTAL,
) {
    /**
     * Runs a delete in [conversationId] and drops, in the same write transaction, the owed sealed-again ✓✓ ids it removed
     * (the session-set contract §4, revision 69: an owed re-answer goes with its message). An owed id is always a DM in
     * its sender's one-to-one thread, whose id is the sender's (revision 68's binding), so only that peer's row is read.
     */
    private suspend fun <T> deletingIn(
        conversationId: String,
        // The whole thread goes: the peer's in-memory re-answer state goes whole too.
        wholeThread: Boolean = false,
        delete: suspend () -> T,
    ): T {
        var result: T? = null
        var gone: List<String> = emptyList()
        writeTransaction {
            result = delete()
            gone = dropOwedReAnswersGone(conversationId)
            // A ✓✓ held toward the thread's author goes with its DM too (revision 177), and so does a re-seal of ours held for
            // the link (#434).
            if (Conversations.kindFor(conversationId) == ConversationKind.DM) {
                dao.dropHeldReceiptsGone(conversationId)
                dropHeldResealsGone(conversationId)
            }
        }
        // Revision 72: the pacer's in-memory copy follows, after the commit (it only ever drops).
        if (wholeThread) {
            owedReAnswersDropped?.invoke(conversationId, null)
        } else if (gone.isNotEmpty()) {
            owedReAnswersDropped?.invoke(conversationId, gone)
        }
        if (Conversations.kindFor(conversationId) == ConversationKind.DM) heldReceiptsDropped?.invoke(conversationId, wholeThread)
        @Suppress("UNCHECKED_CAST") // assigned inside the lambda, which ran
        return result as T
    }

    /** Drops our held re-seals toward [peerId] ([HeldResealEntity], #434) whose DM's row is gone. */
    private suspend fun dropHeldResealsGone(peerId: String) {
        val held = dao.heldResealsOf(peerId).map { it.messageId }
        if (held.isEmpty()) return
        val present = held.chunked(ACKED_AMONG_CHUNK).flatMapTo(HashSet()) { dao.idsPresent(it) }
        held.filterNot { it in present }.chunked(ACKED_AMONG_CHUNK).forEach { dao.deleteHeldResealsAmong(peerId, it) }
    }

    /** Drops [peerId]'s owed sealed-again ✓✓ ids whose rows are gone; the ids it dropped. */
    private suspend fun dropOwedReAnswersGone(peerId: String): List<String> {
        val stored = dao.owedReAnswersOf(peerId) ?: return emptyList()
        val owed = SessionSetRows.decodeIds(stored)
        if (owed.isEmpty()) return emptyList()
        val present = owed.chunked(ACKED_AMONG_CHUNK).flatMap { dao.idsPresent(it) }.toSet()
        val gone = owed.filter { it !in present }
        if (gone.isNotEmpty()) dao.storeOwedReAnswersOf(peerId, SessionSetRows.encodeIds(owed - gone.toSet()))
        return gone
    }

    /**
     * Told, after a delete's commit, which of a peer's owed sealed-again ✓✓ ids went with their messages (null: the
     * whole thread, so everything of the peer's): the inbound pipeline's pacer and answered record forget them
     * (revision 72). Set once by the pipeline; null outside the app.
     */
    @Volatile
    var owedReAnswersDropped: ((peerId: String, ids: Collection<String>?) -> Unit)? = null

    /**
     * Told, after a delete's commit in a one-to-one thread, that some of the author's DMs went ([wholeThread]: all of them),
     * so the ✓✓ held toward that author for DMs no longer held go too (the session-set contract §8, revision 177). Called
     * possibly inside a caller's write transaction, so it takes no lock: the mesh only enqueues. Set once by the mesh.
     */
    @Volatile
    var heldReceiptsDropped: ((peerId: String, wholeThread: Boolean) -> Unit)? = null

    /** Which of [ids] still have a message row from [senderId]. */
    suspend fun idsFrom(
        senderId: String,
        ids: Collection<String>,
    ): Set<String> = ids.chunked(ACKED_AMONG_CHUNK).flatMapTo(HashSet()) { dao.idsFrom(senderId, it) }

    /**
     * Told which ids of a peer's DMs a delete took (null: the whole thread): the quota hold takes them out of its waits and
     * passes, in its queue and its store together (revisions 92 and 95). It may be called inside a caller's write
     * transaction (a group leave), so it must take no lock of its own: the mesh's only enqueues. Set once by the mesh; with
     * none set, the store's waits are edited here. Only a one-to-one thread's deletes reach it.
     */
    @Volatile
    var resendWaitsDropped: (suspend (peerId: String, ids: Collection<String>?) -> Unit)? = null

    /**
     * The newest [limit] messages in a thread, oldest first — the chat screen's window. Reversing here keeps
     * the ascending shape the screen folds; `asReversed` is a view, not a copy. See
     * [MessageDao.observeNewestForConversation] for why the window exists and why it is stable.
     */
    fun observeNewestMessages(
        conversationId: String,
        limit: Int,
    ): Flow<List<MessageEntity>> = dao.observeNewestForConversation(conversationId, limit).map { it.asReversed() }

    /**
     * One page of a thread, **newest first**: the newest [limit] rows, or with a cursor the [limit] rows just older
     * than the row at ([beforeSentAt], [beforeId]) — see [MessageDao.olderThan]. For a reader outside the app that
     * pages back through a whole thread (the debug USB control's `history`); the chat screen grows its window instead.
     */
    suspend fun page(
        conversationId: String,
        beforeSentAt: Long?,
        beforeId: String?,
        limit: Int,
    ): List<MessageEntity> =
        if (beforeSentAt == null || beforeId == null) {
            dao.newestIn(conversationId, limit)
        } else {
            dao.olderThan(conversationId, beforeSentAt, beforeId, limit)
        }

    /**
     * The newest [limit] rows of [conversationId], newest first ([MessageDao.newestIn]): what a MeshCore quoted reply is
     * placed among (ADR 2026-11.gsqu's 2026-12-05 amendment).
     */
    suspend fun newestIn(
        conversationId: String,
        limit: Int,
    ): List<MessageEntity> = dao.newestIn(conversationId, limit)

    /**
     * Ordinary messages whose body matches the typed query [raw], newest first and at most [limit], in the
     * threads [conversations] (an allow-list — the caller's visible threads, never every thread), from
     * senders not in [blocked]; [hideFlagged] leaves out text the on-device moderator flagged. Empty for a
     * query with nothing to ask ([SearchQuery.toMatch]) or for no threads at all. Bounded and served by the
     * `messages_fts` index — see [MessageDao.searchBodies].
     */
    suspend fun search(
        raw: String,
        conversations: Collection<String>,
        blocked: Set<String>,
        hideFlagged: Boolean,
        limit: Int,
    ): List<MessageEntity> {
        val match = SearchQuery.toMatch(raw) ?: return emptyList()
        if (conversations.isEmpty()) return emptyList()
        return dao.searchBodies(match, conversations, blocked, hideFlagged, limit)
    }

    /** How deep [id] sits from the newest end of its thread — the window that just reaches a quoted message. */
    suspend fun depthOf(
        conversationId: String,
        id: String,
    ): Int = dao.depthOf(conversationId, id)

    /** Everyone who has posted an ordinary message in [conversationId] — the @-mention candidates. */
    fun observeSendersIn(conversationId: String): Flow<List<String>> = dao.observeSendersIn(conversationId)

    /**
     * Where [conversationId]'s mention window starts (ADR 2026-11.p6dk): the oldest of its newest [size] counted rows, or
     * null while it holds fewer, when every row is inside. Rows from us or from the [blocked] never count. See
     * [MessageDao.observeMentionWindowEdge].
     */
    fun observeMentionWindowEdge(
        conversationId: String,
        me: String,
        blocked: Collection<String>,
        size: Int,
    ): Flow<MessagePlace?> = dao.observeMentionWindowEdge(conversationId, me, blocked, size - 1)

    /** One message by id, null once it is deleted — backs the message-details screen. */
    fun observeMessage(id: String): Flow<MessageEntity?> = dao.observeById(id)

    suspend fun save(message: MessageEntity) {
        dao.upsert(message)
        changes.emit(DataChange.Message(message.id, message.conversationId))
    }

    /**
     * Writes [message] only if no row with its id exists yet; true when it was inserted. The inbound
     * delivery write — first-write-wins, so a custody re-serve of a message we already hold never rewrites
     * the row (its arrival plane included).
     */
    suspend fun saveIfAbsent(message: MessageEntity): Boolean {
        val inserted = dao.insertIfAbsent(message) != -1L
        if (inserted) changes.emit(DataChange.Message(message.id, message.conversationId))
        return inserted
    }

    suspend fun exists(id: String): Boolean = dao.exists(id)

    /** Rewrites the body of [message]'s row, never inserting it; false when the row is gone ([MessageDao.updateBody]). */
    suspend fun updateBody(message: MessageEntity): Boolean {
        val updated = dao.updateBody(message.id, message.kind, message.body) > 0
        if (updated) changes.emit(DataChange.Message(message.id, message.conversationId))
        return updated
    }

    /** One edit to apply to a stored row ([applyEdit], [applyOwnEdit]): the words and the edit's numbers (ADR 2026-12.awwd). */
    data class EditWrite(
        val messageId: String,
        val senderId: String,
        val body: String,
        val styles: String?,
        val mentions: String,
        val bodyLang: String?,
        val authorReads: String?,
        val editSeq: Int,
        /** The edit frame's raw `sentAt` (ordering); our clock on our own edit. */
        val editSentAt: Long,
        /** The shown time: the raw stamp clamped to our skew window on receipt; our clock on our own edit. */
        val editedAt: Long,
        val editId: String,
    )

    /**
     * Applies a received edit to its row when it wins [app.getknit.knit.data.message.EditRules.wins]'s order and
     * [EditWrite.senderId] wrote the row; [moderation] is this phone's verdict on the new words. True when it was
     * written. The caller has checked [app.getknit.knit.data.message.EditRules.refusal] against the row it read.
     */
    suspend fun applyEdit(
        edit: EditWrite,
        moderation: Int,
        conversationId: String,
    ): Boolean {
        val written =
            dao.applyEdit(
                id = edit.messageId,
                senderId = edit.senderId,
                body = edit.body,
                styles = edit.styles,
                mentions = edit.mentions,
                bodyLang = edit.bodyLang,
                authorReads = edit.authorReads,
                moderation = moderation,
                editSeq = edit.editSeq,
                editSentAt = edit.editSentAt,
                editedAt = edit.editedAt,
                editId = edit.editId,
            ) > 0
        if (written) changes.emit(DataChange.Message(edit.messageId, conversationId))
        return written
    }

    /**
     * Applies this phone's own edit ([EditWrite.senderId] is us, [EditWrite.editSeq] one past the row's); true when it
     * was written. [draftTranslatedFrom] as for a send: the language the composer translated the new words from.
     */
    suspend fun applyOwnEdit(
        edit: EditWrite,
        draftTranslatedFrom: String?,
        conversationId: String,
    ): Boolean {
        val written =
            dao.applyOwnEdit(
                id = edit.messageId,
                me = edit.senderId,
                body = edit.body,
                styles = edit.styles,
                mentions = edit.mentions,
                bodyLang = edit.bodyLang,
                authorReads = edit.authorReads,
                draftTranslatedFrom = draftTranslatedFrom,
                editSeq = edit.editSeq,
                editedAt = edit.editedAt,
                editId = edit.editId,
            ) > 0
        if (written) changes.emit(DataChange.Message(edit.messageId, conversationId))
        return written
    }

    /** Rewrites the words of our own message that has not left yet ([MessageDao.rewriteUnsent]); true when it had not. */
    suspend fun rewriteUnsent(
        row: MessageEntity,
        body: String,
        styles: String?,
        mentions: String,
        bodyLang: String?,
        authorReads: String?,
        draftTranslatedFrom: String?,
    ): Boolean {
        val written =
            dao.rewriteUnsent(row.id, row.senderId, body, styles, mentions, bodyLang, authorReads, draftTranslatedFrom) > 0
        if (written) changes.emit(DataChange.Message(row.id, row.conversationId))
        return written
    }

    /** Our own row whose current edit is [editId], or null: what a receipt naming an edit's id acknowledges. */
    suspend fun findOwnByEditId(
        editId: String,
        me: String,
    ): MessageEntity? = dao.findOwnByEditId(editId, me)

    /** Marks our own edit [editId] acknowledged; true when it was its row's current edit and was not yet. */
    suspend fun markEditAcked(
        editId: String,
        me: String,
    ): Boolean = dao.markEditAcked(editId, me) > 0

    /** The stored row for [id], or null. */
    suspend fun find(id: String): MessageEntity? = dao.findById(id)

    /** Up to [limit] unjudged replies by someone other than [me] that quote [originalId] (ADR 2026-10.gpa3). */
    suspend fun repliesAwaiting(
        originalId: String,
        me: String,
        limit: Int,
    ): List<MessageEntity> = dao.repliesAwaiting(originalId, me, limit)

    /** Writes [settlement] into reply [id]'s quote columns unless it was already judged; true when it was written. */
    suspend fun applyQuoteVerdict(
        id: String,
        settlement: QuoteSettlement,
    ): Boolean {
        val written = dao.applyQuoteVerdict(id, settlement.check, settlement.snippet, settlement.hasAttachment, settlement.flagged) > 0
        if (written) changes.emit(DataChange.Message(id, null))
        return written
    }

    /** Up to [limit] unjudged replies by someone other than [me] whose original is held — the start-up backlog. */
    suspend fun unsettledQuotes(
        me: String,
        limit: Int,
    ): List<MessageEntity> = dao.unsettledQuotes(me, limit)

    /** The DM recipient of message [id], or null for a broadcast/group message or one we don't hold. */
    suspend fun recipientOf(id: String): String? = dao.recipientOf(id)

    suspend fun conversationOf(id: String): String? = dao.conversationOf(id)

    /** [MessageDao.sealedConfirmedOf]: whether our own DM [id] was sealed only inside a confirmed session; null when not held. */
    suspend fun sealedConfirmedOf(id: String): Boolean? = dao.sealedConfirmedOf(id)

    /** [MessageDao.clearSealedConfirmed]: a copy of our DM [id] was just sealed outside a confirmed session. */
    suspend fun clearSealedConfirmed(id: String) = dao.clearSealedConfirmed(id)

    /** The sender of message [id], or null when it isn't held: which sender a receive gate finds under an id. */
    suspend fun senderOf(id: String): String? = dao.senderOf(id)

    /**
     * Flips message [id]'s delivery tick, noting the plane the receipt arrived on ([via]). Idempotent, and
     * the plane is written only by the receipt that first flips the tick — see [MessageDao.markReceived].
     * This is the enum↔code boundary: the column stores [DeliveryPlane.code].
     */
    suspend fun markReceived(
        id: String,
        via: DeliveryPlane,
    ) {
        dao.markReceived(id, via.code)
        changes.emit(DataChange.Message(id, null))
    }

    /** Outgoing DMs to [recipientId] that are still awaiting the recipient's key before they can be sent. */
    suspend fun pendingForRecipient(recipientId: String): List<MessageEntity> = dao.pendingForRecipient(recipientId)

    /** Marks our own edit [editId] sent ([MessageDao.markEditSent]). */
    suspend fun markEditSent(
        editId: String,
        me: String,
    ) {
        val _ = dao.markEditSent(editId, me)
    }

    /** Our own DMs to [recipientId] and group messages whose current edit has not gone out ([MessageDao.unsentEditsFor]). */
    suspend fun unsentEditsFor(
        recipientId: String,
        me: String,
    ): List<MessageEntity> = dao.unsentEditsFor(recipientId, me)

    /** Our own DMs to [recipientId] whose current edit is unacknowledged, edited since [since] ([MessageDao.unackedEditsTo]). */
    suspend fun unackedEditsTo(
        recipientId: String,
        me: String,
        since: Long,
    ): List<MessageEntity> = dao.unackedEditsTo(recipientId, me, since)

    /** Every recipient with a DM still awaiting its key or its consent ([pendingForRecipient]). */
    suspend fun pendingRecipients(): List<String> = dao.pendingRecipients()

    suspend fun unackedDmsTo(
        recipientId: String,
        me: String,
        since: Long,
    ): List<MessageEntity> = dao.unackedDmsTo(recipientId, me, since)

    /** Which of [ids] are our DMs to [peer] present and ticked ([MessageDao.receivedAmong]), in chunks under the bind limit. */
    suspend fun ackedAmong(
        ids: Collection<String>,
        me: String,
        peer: String,
    ): Set<String> = ids.chunked(ACKED_AMONG_CHUNK).flatMapTo(HashSet()) { dao.receivedAmong(it, me, peer) }

    /** [peerIds]' DM thread heads on our clock ([MessageDao.threadHeads]), in chunks under the bind limit. */
    suspend fun threadHeads(
        peerIds: Collection<String>,
        me: String,
    ): List<ThreadHeadRow> = peerIds.chunked(ACKED_AMONG_CHUNK).flatMap { dao.threadHeads(it, me) }

    /** Which of [ids] are our DMs to [peer] still present ([MessageDao.presentAmong]), in chunks under the bind limit. */
    suspend fun presentAmong(
        ids: Collection<String>,
        me: String,
        peer: String,
    ): Set<String> = ids.chunked(ACKED_AMONG_CHUNK).flatMapTo(HashSet()) { dao.presentAmong(it, me, peer) }

    /** Our own DMs sent in [since]..[until] still unticked, by peer and time ([MessageDao.unackedDmsBetween]). */
    suspend fun unackedDmsBetween(
        me: String,
        since: Long,
        until: Long,
    ): List<PeerSentAt> = dao.unackedDmsBetween(me, since, until)

    /** Our own DM attachments sent in [since]..[until] ([MessageDao.ownDmAttachmentsBetween]). */
    suspend fun ownDmAttachmentsBetween(
        me: String,
        since: Long,
        until: Long,
    ): List<PeerAttachment> = dao.ownDmAttachmentsBetween(me, since, until)

    /** DMs to us that arrived in [since]..[until] with an attachment, by arrival ([MessageDao.peerDmAttachmentsArrivedBetween]). */
    suspend fun peerDmAttachmentsArrivedBetween(
        me: String,
        since: Long,
        until: Long,
    ): List<PeerAttachment> = dao.peerDmAttachmentsArrivedBetween(me, since, until)

    /** Our own group posts sent in [since]..[until] ([MessageDao.ownGroupPostsBetween]). */
    suspend fun ownGroupPostsBetween(
        me: String,
        since: Long,
        until: Long,
    ): List<OwnPost> = dao.ownGroupPostsBetween(me, Conversations.GROUP_ID_PREFIX + "%", since, until)

    /** Raises [senderId]'s row [id]'s latest-copy stamp to [at] when later ([MessageDao.raiseFrameSentAt]). */
    suspend fun raiseFrameSentAt(
        id: String,
        senderId: String,
        at: Long,
    ) {
        dao.raiseFrameSentAt(id, senderId, at)
    }

    /** Clears the pending-key flag once a stuck DM has finally been sealed and flooded. */
    suspend fun clearPending(id: String) {
        dao.clearPending(id)
        changes.emit(DataChange.Message(id, null))
    }

    /**
     * Marks our own MeshCore room post [id] as never sent ([neverSent], the plane's `STALE`) or as unconfirmed — given up
     * at the write, so it may have aired (ADR 2026-11.gsqu's Stage 6 amendment). One statement each, so a row deleted
     * meanwhile stays deleted, and only our own words in that room are touched. True when a row was marked.
     */
    suspend fun markPublicPostEnded(
        id: String,
        me: String,
        neverSent: Boolean,
    ): Boolean {
        val marked = dao.markPublicPostEnded(id, Conversations.MESHCORE_PUBLIC, me, neverSent) > 0
        if (marked) changes.emit(DataChange.Message(id, Conversations.MESHCORE_PUBLIC))
        return marked
    }

    /**
     * Deletes a single message from this device only: the user's delete. A DM to us in its sender's one-to-one thread, a
     * set peer's ([recordsDeletesOf]), joins the deleted record in the same write ([DeletedDmEntity], the session-set
     * contract §4, revisions 80, 82 and 85), so a later copy of it files nothing. A classical peer's delete is not recorded:
     * §13's known edge, such a DM can file once more after its sender enters the set and sends it again.
     */
    suspend fun delete(id: String) {
        // The thread is read first: for a reader of the change, which can no longer look it up afterwards, and for the record.
        val conversation = dao.conversationOf(id)
        if (conversation == null) {
            dao.deleteById(id)
        } else {
            val remember = recordsDeletesOf(conversation)
            deletingIn(conversation) {
                if (remember) {
                    dao.rememberDeleted(id, clock())
                    dao.trimDeleted(conversation, DELETED_KEPT_PER_PEER)
                }
                dao.deleteById(id)
                if (resendWaitsDropped == null) forgetWaitingIds(conversation, setOf(id))
            }
            owedReAnswersDropped?.invoke(conversation, listOf(id))
            dropResendWaits(conversation, listOf(id))
        }
        changes.emit(DataChange.Message(id, conversation))
    }

    /**
     * Deletes all messages in a thread from this device only: the user's delete of a whole conversation, or leaving a group.
     * A set peer's DMs to us in it join the deleted record (revisions 80, 82 and 85), unless [remember] is false: removing
     * the contact drops the record instead ([forgetDeletedFrom]). Retention's trims never come through here.
     */
    suspend fun deleteByConversation(
        conversationId: String,
        remember: Boolean = true,
    ) {
        val records = remember && recordsDeletesOf(conversationId)
        deletingIn(conversationId, wholeThread = true) {
            if (records) {
                dao.rememberDeletedIn(conversationId, clock())
                dao.trimDeleted(conversationId, DELETED_KEPT_PER_PEER)
            }
            dao.deleteByConversation(conversationId)
            // Every DM the quota hold's waits toward this peer named is gone with the thread (revision 92).
            if (resendWaitsDropped == null) {
                dao.deleteResendWaitsOf(conversationId)
                dao.deleteResendPassesOf(conversationId)
            }
        }
        dropResendWaits(conversationId, null)
        changes.emit(DataChange.ThreadTrimmed(conversationId))
    }

    /** Writes or raises the re-sent copy [tag] at [at] ([ResentCopyEntity], revisions 86 and 87). */
    suspend fun recordResentCopy(
        tag: String,
        at: Long,
    ) = dao.recordResentCopy(tag, at)

    /**
     * The tags of the re-sent copies live at [now] (revision 87): stamped no earlier than custody's DM TTL plus the skew
     * before it, and no later than the skew after it. Prunes the aged ones first, so no row outlives the window.
     */
    suspend fun liveResentCopies(now: Long): Set<String> {
        val from = now - ForwardRepository.DEFAULT_TTL_MS - Protocol.MAX_FUTURE_SKEW_MS
        dao.pruneResentCopies(from)
        return dao.resentCopiesIn(from, now + Protocol.MAX_FUTURE_SKEW_MS).toSet()
    }

    /** Adds a wait of the quota hold ([ResendWaitEntity], revision 91) at the queue's tail: its sequence. */
    suspend fun addResendWait(
        peerId: String,
        kind: Int,
        ids: List<String>,
        heldAt: Long,
    ): Long = dao.insertResendWait(ResendWaitEntity(peerId = peerId, kind = kind, ids = ids.joinToString(","), heldAt = heldAt))

    /** Rewrites the ids wait [seq] still owes. */
    suspend fun updateResendWait(
        seq: Long,
        ids: List<String>,
    ) = dao.updateResendWait(seq, ids.joinToString(","))

    /** Drops wait [seq]. */
    suspend fun removeResendWait(seq: Long) = dao.deleteResendWait(seq)

    /** Drops every wait toward [peerId] (its run ended, or it was removed or is in `blockedNodeIds`). */
    suspend fun forgetResendWaitsOf(peerId: String) = dao.deleteResendWaitsOf(peerId)

    /**
     * Tells the quota hold [ids] of [conversationId]'s DMs went (null: the whole thread), through [resendWaitsDropped]: only
     * for a one-to-one thread, since a group's or a room's ids never sit in its waits or passes.
     */
    private suspend fun dropResendWaits(
        conversationId: String,
        ids: Collection<String>?,
    ) {
        if (Conversations.kindFor(conversationId) != ConversationKind.DM) return
        resendWaitsDropped?.invoke(conversationId, ids)
    }

    /** Takes [ids], deleted, out of [peerId]'s waits; a wait left with none goes (revision 92). */
    private suspend fun forgetWaitingIds(
        peerId: String,
        ids: Set<String>,
    ) {
        for (wait in dao.resendWaits().filter { it.peerId == peerId }) {
            val held = wait.ids.split(',').filter { it.isNotEmpty() }
            val left = held.filterNot { it in ids }
            when {
                left.size == held.size -> {}

                left.isEmpty() -> {
                    dao.deleteResendWait(wait.seq)
                }

                else -> {
                    dao.updateResendWait(wait.seq, left.joinToString(","))
                }
            }
        }
    }

    /** Adds a pending second pass ([ResendPassEntity], revision 95): its row. */
    suspend fun addResendPass(
        peerId: String,
        dueAt: Long,
        ids: Collection<String>,
        unsealed: Collection<String>,
    ): Long =
        dao.insertResendPass(
            ResendPassEntity(peerId = peerId, dueAt = dueAt, ids = ids.joinToString(","), unsealed = unsealed.joinToString(",")),
        )

    /** Rewrites pass [seq]; with no id left, drops it. */
    suspend fun updateResendPass(
        seq: Long,
        ids: Collection<String>,
        unsealed: Collection<String>,
    ) = if (ids.isEmpty()) dao.deleteResendPass(seq) else dao.updateResendPass(seq, ids.joinToString(","), unsealed.joinToString(","))

    /** Drops pass [seq]. */
    suspend fun removeResendPass(seq: Long) = dao.deleteResendPass(seq)

    /** Drops every pass toward [peerId]. */
    suspend fun forgetResendPassesOf(peerId: String) = dao.deleteResendPassesOf(peerId)

    /** Every pending pass. */
    suspend fun resendPasses(): List<ResendPassEntity> = dao.resendPasses()

    /** Every wait of the quota hold, first held first. */
    suspend fun resendWaits(): List<ResendWaitEntity> = dao.resendWaits()

    /** [peerId]'s held re-seal of [messageId] ([HeldResealEntity], #434), if any. */
    suspend fun heldReseal(
        peerId: String,
        messageId: String,
    ): HeldResealEntity? = dao.heldReseal(peerId, messageId)

    /** Writes [row] over the one held for its (peer, id). */
    suspend fun putHeldReseal(row: HeldResealEntity) = dao.upsertHeldReseal(row)

    /** [peerId]'s held re-seals, oldest seal first. */
    suspend fun heldResealsOf(peerId: String): List<HeldResealEntity> = dao.heldResealsOf(peerId)

    /** Every peer with a held re-seal. */
    suspend fun heldResealPeers(): Set<String> = dao.heldResealPeers().toSet()

    /** Each peer's held re-seals, counted, and their bytes. */
    suspend fun heldResealSizes(): List<HeldResealSize> = dao.heldResealSizes()

    /** The highest seal order held, or null with none. */
    suspend fun maxHeldResealSeq(): Long? = dao.maxHeldResealSeq()

    /** Drops [peerId]'s held re-seal of [messageId] while it is still the seal [sealSeq]. */
    suspend fun removeHeldReseal(
        peerId: String,
        messageId: String,
        sealSeq: Long,
    ) = dao.deleteHeldReseal(peerId, messageId, sealSeq)

    /** Drops every held re-seal toward [peerId]. */
    suspend fun forgetHeldResealsOf(peerId: String) = dao.deleteHeldResealsOf(peerId)

    /** Records that [peerId]'s held re-seal [messageId], still the seal [sealSeq], went over a link at [at]. */
    suspend fun markHeldResealSent(
        peerId: String,
        messageId: String,
        sealSeq: Long,
        at: Long,
    ) = dao.markHeldResealSent(peerId, messageId, sealSeq, at)

    /** Drops the re-sent copies past custody's DM TTL plus the skew at [now] (the 10-min sweep). */
    suspend fun pruneResentCopies(now: Long) = dao.pruneResentCopies(now - ForwardRepository.DEFAULT_TTL_MS - Protocol.MAX_FUTURE_SKEW_MS)

    /** Whether [senderId]'s DM [id] is in the deleted record ([DeletedDmEntity]): matched on sender and id, never id alone. */
    suspend fun isDeleted(
        senderId: String,
        id: String,
    ): Boolean = dao.isDeleted(senderId, id)

    /** Drops [peerId]'s deleted record whole: the contact was removed (revision 80). [BlockListWatch] doesn't drop it. */
    suspend fun forgetDeletedFrom(peerId: String) = dao.forgetDeletedFrom(peerId)

    /**
     * Records [frames] in `blocked_frames` ([BlockedFrameEntity], ADR 2026-09.bts9's 2026-12-18 amendment) in one
     * write, each
     * at a new sequence: a frame already recorded is seen again. Every entry still pending from an earlier failed write
     * ([pendingBlocked]) goes in the same write, first. Then each bucket it touched keeps its newest
     * [BLOCKED_KEPT_PER_ENTRY] and the record its newest [BLOCKED_KEPT_TOTAL]: past the total, frames from someone other
     * than their bucket's owner go first wherever they are, then the largest bucket gives way; within a bucket, others'
     * frames go first, then the owner's group posts, then the rest, each oldest first. A failure throws, and nothing of the
     * write lands; [frames] stay pending, read as recorded until a later write lands them ([BlockedFrames] fails
     * closed).
     */
    suspend fun recordBlocked(
        frames: Collection<BlockedFrame>,
        // Which pending entries go with this write: every one (the gate's write, the frequent pass), or only those of these
        // buckets ([BlockedFrames.recordBeforeUnblock]'s, so one fault elsewhere never holds it up).
        pendingOf: Set<String>? = null,
    ) {
        val pending = pendingBlockedSnapshot().filter { pendingOf == null || it.bucket in pendingOf }
        val all = (pending + frames).distinctBy { it.peerId to it.frameId }
        if (all.isEmpty()) return
        try {
            writeTransaction { writeBlocked(all) }
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception, // kept pending, then thrown on for the caller to fail closed
        ) {
            keepPending(frames)
            throw e
        }
        forgetPending(all)
    }

    /**
     * Writes the entries a failed write left pending (the 60 s pass, revision 180's pending record); how many went. A
     * failure throws and keeps them pending.
     */
    suspend fun writePendingBlocked(): Int {
        val pending = pendingBlockedSnapshot()
        if (pending.isNotEmpty()) recordBlocked(emptyList())
        return pending.size
    }

    private suspend fun writeBlocked(frames: List<BlockedFrame>) {
        var seq = dao.latestBlockedSeq()
        dao.putBlocked(
            frames.map {
                val kind =
                    when {
                        it.foreign -> BlockedFrameEntity.KIND_FOREIGN
                        it.group -> BlockedFrameEntity.KIND_GROUP
                        else -> BlockedFrameEntity.KIND_DIRECT
                    }
                BlockedFrameEntity(it.peerId, it.frameId, it.bucket, kind, ++seq)
            },
        )
        for (bucket in frames.map { it.bucket }.distinct()) {
            val over = dao.blockedIn(bucket) - blockedPerEntry
            if (over > 0) dao.evictBlocked(bucket, over)
        }
        // Past the total, others' entries go first in any bucket (revision 180): a forger's posts across several
        // creators' buckets never push out an owner's own. Then the largest bucket gives way, by its own tiers.
        val over = dao.blockedTotal() - blockedTotal
        if (over > 0) dao.evictOldestForeign(over)
        while (true) {
            val left = dao.blockedTotal() - blockedTotal
            val largest = if (left > 0) dao.largestBlockedBucket() else null
            if (largest == null) break
            dao.evictBlocked(largest, 1)
        }
    }

    /**
     * Whether [peerId]'s frame [id] is in `blocked_frames`, read for a frame about to be judged: true raises it to a
     * new
     * sequence (a sighting keeps an id still being sent from giving way). An entry still pending answers true with no
     * sighting. A sighting that fails to write still answers true.
     */
    suspend fun heldByBlockRecord(
        peerId: String,
        id: String,
    ): Boolean {
        if (isPendingBlocked(peerId, id)) return true
        if (!dao.isBlockRecorded(peerId, id)) return false
        runCatchingUnlessCancelled { writeTransaction { dao.sightBlocked(peerId, id, dao.latestBlockedSeq() + 1) } }
        return true
    }

    /**
     * The pending record (the session-set contract §4, revision 180's ruling (a)): entries whose write failed, in memory,
     * read as recorded by every check until a later write lands them. Bounded as the record is, in memory: per bucket, then
     * in all, where the oldest entry from someone other than its bucket's owner goes first anywhere, then the bucket with
     * the most entries gives way by its tiers (others' frames, group posts, the rest), oldest first. A restart loses them.
     */
    private val pendingBlocked = LinkedHashMap<Pair<String, String>, BlockedFrame>()

    private fun pendingBlockedSnapshot(): List<BlockedFrame> = synchronized(pendingBlocked) { pendingBlocked.values.toList() }

    private fun isPendingBlocked(
        peerId: String,
        id: String,
    ): Boolean = synchronized(pendingBlocked) { pendingBlocked.containsKey(peerId to id) }

    private fun keepPending(frames: Collection<BlockedFrame>) =
        synchronized(pendingBlocked) {
            for (frame in frames) {
                val key = frame.peerId to frame.frameId
                pendingBlocked.remove(key)
                pendingBlocked[key] = frame
                val inBucket = pendingBlocked.values.filter { it.bucket == frame.bucket }
                if (inBucket.size > PENDING_BLOCKED_PER_ENTRY) evictPending(inBucket)
            }
            while (pendingBlocked.size > PENDING_BLOCKED_MAX) {
                val foreign = pendingBlocked.values.firstOrNull { it.foreign }
                val victim =
                    foreign ?: pendingBlocked.values
                        .groupBy { it.bucket }
                        .maxBy { (_, entries) -> entries.size }
                        .value
                        .let(::tierFirst)
                pendingBlocked.remove(victim.peerId to victim.frameId)
            }
        }

    /** Drops [bucket]'s first entry by the record's tiers (others' frames, group posts, the rest), oldest first. */
    private fun evictPending(bucket: List<BlockedFrame>) {
        val victim = tierFirst(bucket)
        pendingBlocked.remove(victim.peerId to victim.frameId)
    }

    /** The entry of [entries] that gives way first: others' frames, then group posts, then the rest, oldest first. */
    private fun tierFirst(entries: List<BlockedFrame>): BlockedFrame =
        entries.firstOrNull { it.foreign } ?: entries.firstOrNull { it.group } ?: entries.first()

    private fun forgetPending(frames: Collection<BlockedFrame>) =
        synchronized(pendingBlocked) { frames.forEach { pendingBlocked.remove(it.peerId to it.frameId) } }

    /**
     * Whether [peerId]'s frame [id] is in `blocked_frames` or still pending its write, with no sighting: matched on
     * sender and
     * id, never id alone.
     */
    suspend fun isBlockRecorded(
        peerId: String,
        id: String,
    ): Boolean = isPendingBlocked(peerId, id) || dao.isBlockRecorded(peerId, id)

    /** `blocked_frames` whole, oldest sequence first. */
    suspend fun blockedFrames(): List<BlockedFrameEntity> = dao.blockedFrames()

    /** Number of messages still referencing [hash] (0 once an attachment's last message is gone). */
    suspend fun countByAttachmentHash(hash: String): Int = dao.countByAttachmentHash(hash)

    /** Every conversation naming attachment [hash] (`MessageDao.conversationsOfAttachment`). */
    suspend fun conversationsOfAttachment(hash: String): List<String> = dao.conversationsOfAttachment(hash)

    /** Each conversation naming attachment [hash], with when its newest such row reached us (`MessageDao.attachmentNamedAt`). */
    suspend fun attachmentNamedAt(
        hash: String,
        me: String,
    ): List<ConversationAt> = dao.attachmentNamedAt(hash, me)

    /** At most [limit] messages naming attachment [hash], with their threads (`MessageDao.namingAttachment`). */
    suspend fun namingAttachment(
        hash: String,
        limit: Int,
    ): List<AttachmentNamer> = dao.namingAttachment(hash, limit)

    /** Base64 per-attachment key for an encrypted attachment by its ciphertext [hash], if stored. */
    suspend fun attachmentKeyForHash(hash: String): String? = dao.attachmentKeyForHash(hash)

    /** MIME a stored message gives attachment [hash] — how a landed blob is recognised as a voice note. */
    suspend fun attachmentMimeForHash(hash: String): String? = dao.attachmentMimeForHash(hash)

    /** Records the locally-derived voice-note duration/waveform on every row naming attachment [hash]. */
    suspend fun setVoiceMeta(
        hash: String,
        durationMs: Int?,
        peaks: String?,
    ) = dao.setVoiceMeta(hash, durationMs, peaks)

    /** Marks message [id]'s video poster explicit (ADR 2026-10.hmfe). */
    suspend fun markPosterFlagged(id: String) {
        dao.markPosterFlagged(id)
        changes.emit(DataChange.Message(id, null))
    }

    /** A held video's own duration and upright size, over the sender's claim, on every row naming [hash] as a video. */
    suspend fun setVideoMeta(
        hash: String,
        durationMs: Long,
        width: Int,
        height: Int,
    ) = dao.setVideoMeta(hash, durationMs, width, height)

    /** Whether a row naming attachment [hash] still lacks its voice-note duration — [setVoiceMeta]'s want. */
    suspend fun voiceMetaWanted(hash: String): Boolean = dao.voiceMetaWanted(hash)

    /** Marks attachment [hash] animated on every row naming it — the "GIF" label's locally-derived flag. */
    suspend fun markAttachmentAnimated(hash: String) = dao.markAttachmentAnimated(hash)

    /** Marks every row naming [hash] as a sticker ([StickerShape], ADR 2026-11.rk6d). */
    suspend fun markAttachmentSticker(hash: String) = dao.markAttachmentSticker(hash)

    /**
     * Attachments stored rows name but the store lacks, each with the sender of the earliest such row and every row
     * naming it, for `BluetoothFetchGate` to fold ([me] is this node, ADR 2026-10.js2p).
     */
    suspend fun attachmentsNeedingFetch(me: String): List<MissingAttachment> =
        dao
            .attachmentFetchRows(me, commonsGlob = Conversations.COMMONS_PREFIX + "*")
            .groupBy { it.hash }
            .map { (hash, rows) -> MissingAttachment(hash, rows.first().senderId, rows) }

    /** The attachments other members' rows in the commons [conversationId] name and the store lacks (spec §7.4). */
    suspend fun commonsAttachmentsMissing(
        conversationId: String,
        me: String,
        since: Long,
        skip: List<String>,
        limit: Int,
    ): List<CommonsAttachmentRow> = dao.commonsAttachmentsMissing(conversationId, me, since, skip, limit)

    /** Every row naming attachment [hash], earliest first, as `BluetoothFetchGate` judges it ([me] is this node). */
    suspend fun attachmentFetchRows(
        hash: String,
        me: String,
    ): List<AttachmentFetchRow> = dao.attachmentFetchRowsFor(hash, me, commonsGlob = Conversations.COMMONS_PREFIX + "*")

    /** The user's "Tap to download" on attachment [hash], kept on every row naming it (ADR 2026-10.js2p). */
    suspend fun approveAttachmentFetch(hash: String) = dao.approveAttachmentFetch(hash)

    /** The held identity a file whose bytes hash to [bytesHash] already goes by, if any (ADR 2026-10.mptm). */
    suspend fun attachmentIdentityFor(bytesHash: String): AttachmentIdentityRow? = dao.identityFor(bytesHash)

    /**
     * A held sealed attachment whose plaintext hashes to [plainHash], from a conversation [author] was party to, if
     * any (ADR 2026-10.mptm).
     */
    suspend fun sealedAttachmentHolding(
        plainHash: String,
        author: String,
    ): AttachmentIdentityRow? = dao.sealedHolding(plainHash, author)

    /** The key of a sealed row naming [hash] whose plaintext name is not recorded yet, if any. */
    suspend fun attachmentKeyWantingPlain(hash: String): String? = dao.keyWantingPlain(hash)

    /** Records [plain] as the plaintext name of the sealed attachment [hash] where it is not known yet. */
    suspend fun setAttachmentPlainHash(
        hash: String,
        plain: String,
    ) = dao.setAttachmentPlainHash(hash, plain)

    /**
     * Whether the message naming attachment [hash] crossed a **short-range radio** between [me] and
     * [peer] — our send that they acked over one, or their send that reached us over one (spec §9.5's
     * defer gate). The plane set lives here so the mesh layer's call site names no [DeliveryPlane] at all.
     */
    suspend fun attachmentCarriedByRadio(
        hash: String,
        me: String,
        peer: String,
    ): Boolean = dao.attachmentCarriedByRadio(hash, me, peer, DeliveryPlane.shortRangeCodes)

    /**
     * Whether [me] authored a message naming attachment [hash] at all, acked or not — what tells the
     * defer gate's grace apart from a carried frame or an avatar, which never had an ack coming.
     */
    suspend fun attachmentAuthoredHere(
        hash: String,
        me: String,
    ): Boolean = dao.attachmentAuthoredHere(hash, me)

    /** Distinct conversations the local user ([me]) has authored in — the "threads I started" accepted signal. */
    suspend fun conversationsIAuthoredIn(me: String): List<String> = dao.conversationsIAuthoredIn(me)

    /** The live form of [conversationsIAuthoredIn], for the screens that partition chats from requests. */
    fun observeConversationsIAuthoredIn(me: String): Flow<List<String>> = dao.observeConversationsIAuthoredIn(me)

    /** Every distinct conversation with any message — the candidate set for the pending-request count. */
    suspend fun distinctConversations(): List<String> = dao.distinctConversations()

    /**
     * The live form of [distinctConversations], minus threads whose every row is from a sender in [blocked]
     * — the conversations a list screen may show a row for. Any kind of row counts.
     */
    fun observeConversations(blocked: Set<String> = emptySet()): Flow<List<String>> = dao.observeDistinctConversations(blocked)

    /**
     * The newest row of the given [kinds] in every conversation, keyed by conversation id, ignoring senders
     * in [blocked] — what a list row shows and sorts on. See [MessageDao.observeNewestPerConversation] for
     * the shape that keeps it cheap. Map order is the DAO's, newest thread first.
     */
    fun observeNewestPerConversation(
        kinds: Set<Int>,
        blocked: Set<String>,
    ): Flow<Map<String, MessageEntity>> =
        dao.observeNewestPerConversation(kinds, blocked).map { heads -> heads.associateBy { it.conversationId } }

    /**
     * Who has posted an ordinary message in each group, keyed by group id, ignoring senders in [blocked] —
     * the "a known peer has spoken here" half of [Conversations.isAccepted] for every group at once.
     */
    fun observeGroupSenders(blocked: Set<String>): Flow<Map<String, Set<String>>> =
        dao.observeGroupSenders(Conversations.GROUP_ID_PREFIX + "*", blocked).map { rows -> rows.senderSets() }

    /** The unread badge for one thread — see [MessageDao.countUnreadIn] for what counts. */
    suspend fun countUnreadIn(
        conversationId: String,
        since: Long,
        me: String,
        blocked: Set<String>,
    ): Int = dao.countUnreadIn(conversationId, since, me, blocked)

    /** The channel the newest heard post in [conversationId] named, or null — the Meshtastic room's stand-in title. */
    fun observeNewestOriginChannel(conversationId: String): Flow<String?> = dao.observeNewestOriginChannel(conversationId)

    /** The newest `sentAt` in [conversationId], null for an empty thread. */
    suspend fun newestSentAt(conversationId: String): Long? = dao.newestSentAt(conversationId)

    /** How many ordinary messages anyone but [me] has sent — see [MessageDao.countFromOthers]. */
    suspend fun countFromOthers(me: String): Int = dao.countFromOthers(me)

    /** How many rows [me] is the sender of — see [MessageDao.countMine]. */
    suspend fun countMine(me: String): Int = dao.countMine(me)

    /**
     * Node ids [me] has exchanged messages with in both directions — the open-to-chat cue's "we have already
     * met" set (see [MessageDao.observeAcquaintedPeers] for what counts as an exchange).
     */
    fun observeAcquaintedPeers(me: String): Flow<List<String>> =
        dao.observeAcquaintedPeers(
            me = me,
            nearbyId = Conversations.NEARBY,
            groupPattern = Conversations.GROUP_ID_PREFIX + "%",
        )

    /** Distinct senders who have posted in [conversationId] — a group is accepted once a known peer is among them. */
    suspend fun sendersIn(conversationId: String): List<String> = dao.sendersIn(conversationId)

    /** Whether [conversationId] holds any ordinary message — the gate for writing a peer status notice. */
    suspend fun hasMessagesIn(conversationId: String): Boolean = dao.hasMessagesIn(conversationId)

    /**
     * Bounds the local `messages` table so a Sybil flood can't exhaust storage. Unlike the convergent
     * `forward_store`, `messages` is pure local state (no content digest), so this is plain GC — no mutex, no
     * transaction, a partial sweep is harmless. [protected] holds the conversation ids exempt from wholesale
     * eviction (accepted / verified / user-authored — the same set the notify gate treats as "not a request").
     *  - a public **room** — Nearby, and the two bridged board rooms — is capped by age, then per stranger,
     *    then by count with strangers evicted first (see below; in a bridged room every heard post counts as a
     *    stranger's, whatever its sender column says);
     *  - a **protected** thread is never trimmed, by count or by age: it is the user's own history, and the
     *    chat screen reads it through a bounded window (ADR 2026-09.hd5n) while the list screens read
     *    per-thread summaries, so its length costs nothing at open;
     *  - a **stranger's request** thread keeps only its newest few and is dropped once stale; and the number of
     *    live request threads is itself capped (a DM-flood is many one-message threads), oldest-by-activity first.
     *
     * Returns the request threads it dropped whole, by conversation id, so the caller can let go of what it keeps for
     * those senders (a DM's id is its peer's node id).
     *
     * The bridged room must take the room rule and not the default one: it is nobody's request thread, so the
     * stale-drop branch below would delete a whole neighbourhood's history a week after the board came off,
     * and the newest-few cap would leave it fifty posts deep. It is also the higher-volume of the two rooms —
     * its authors are a whole region rather than whoever is in radio range.
     *
     * A room's count cap used to be newest-first alone, which made it the flood's friend: 2,000 posts from
     * fresh identities — free, on this mesh — evicted every honest post in the room, contacts' included. The
     * cap now reads who wrote what. [knownSenders] are the people the user already talks to (the accepted,
     * verified and DM'd peers, and the user); everyone else is a stranger, and a stranger keeps at most
     * [roomMaxPerStranger] newest posts — the same per-identity quota custody applies. When the room is still
     * over [nearbyMaxMessages], strangers' oldest posts go first; only a room over cap on known senders alone
     * trims a known sender's post. Sybil is not solved here — ten identities still fill a room — and is not
     * meant to be: `mesh/IngressBudget` bounds how fast one *link* can hand those over, and this rule decides
     * what the bounded flood is allowed to displace.
     */
    suspend fun sweepRetention(
        now: Long,
        protected: Set<String>,
        knownSenders: Set<String> = emptySet(),
    ): Set<String> {
        val dropped = HashSet<String>()
        // The fixed rooms plus every commons with history: a commons is a room by the same rule (its authors
        // are a whole relay's membership, and it is nobody's request thread), but its ids are dynamic.
        val activity = dao.conversationActivity()
        val rooms = ROOMS + activity.map { it.conversationId }.filter { Conversations.isPublicRoom(it) }
        for (room in rooms) {
            if (trimRoom(room, now, knownSenders) > 0) changes.emit(DataChange.ThreadTrimmed(room))
        }

        val pending = mutableListOf<ConversationActivity>()
        for (conv in activity) {
            val id = conv.conversationId
            // Rooms were trimmed above; a protected thread is never trimmed.
            if (id in rooms || id in protected) continue

            if (conv.lastSentAt < now - pendingThreadMaxAgeMs) {
                deletingIn(id, wholeThread = true) { dao.deleteByConversation(id) } // a stale request thread — drop it wholesale
                dropResendWaits(id, null)
                dropped += id
                changes.emit(DataChange.ThreadTrimmed(id))
            } else {
                if (conv.count > maxPerPendingThread && deletingIn(id) { dao.deleteOldestInConversation(id, maxPerPendingThread) } > 0) {
                    changes.emit(DataChange.ThreadTrimmed(id))
                }
                pending += conv
            }
        }
        if (pending.size > maxPendingThreads) {
            pending
                .sortedByDescending { it.lastSentAt }
                .drop(maxPendingThreads)
                .forEach {
                    deletingIn(it.conversationId, wholeThread = true) { dao.deleteByConversation(it.conversationId) }
                    dropResendWaits(it.conversationId, null)
                    dropped += it.conversationId
                    changes.emit(DataChange.ThreadTrimmed(it.conversationId))
                }
        }
        return dropped
    }

    /** [sweepRetention]'s room rule for one room (age, then per stranger, then count); how many rows it deleted. */
    private suspend fun trimRoom(
        room: String,
        now: Long,
        knownSenders: Set<String>,
    ): Int {
        // A room holds no DM, so no owed re-answer; the drop runs all the same, so no trim path is left out.
        return deletingIn(room) {
            var trimmed = dao.deleteOlderThan(room, now - nearbyMaxAgeMs)
            for (sender in dao.sendersOverIn(room, roomMaxPerStranger)) {
                if (sender !in knownSenders) trimmed += dao.deleteOldestBySenderInConversation(room, sender, roomMaxPerStranger)
            }
            val over = dao.countIn(room) - nearbyMaxMessages
            if (over > 0) trimmed += dao.deleteOldestFromStrangersIn(room, knownSenders, over)
            trimmed += dao.deleteOldestInConversation(room, nearbyMaxMessages) // the last resort: over cap on known senders alone
            trimmed
        }
    }

    companion object {
        /**
         * Deleted DM ids kept per peer (the session-set contract §4, revision 68: at least 1,000), the oldest deleted
         * forgotten first.
         */
        const val DELETED_KEPT_PER_PEER = 1_000

        /**
         * `blocked_frames` entries kept per bucket (the session-set contract §4, revision 180): 2,048, others' frames
         * going
         * first, then group posts, then the rest, oldest sequence first.
         */
        const val BLOCKED_KEPT_PER_ENTRY = 2_048

        /** `blocked_frames` entries kept in all (revision 180): past it the largest bucket gives way. */
        const val BLOCKED_KEPT_TOTAL = 16_384

        /** Pending `blocked_frames` entries kept in memory in all, and per bucket: `PendingInbound`'s bounds. */
        private const val PENDING_BLOCKED_MAX = 512
        private const val PENDING_BLOCKED_PER_ENTRY = 200

        /** Ids per [ackedAmong] and [presentAmong] query: well under SQLite's 999 bind variables. */
        private const val ACKED_AMONG_CHUNK = 500

        /** The public rooms, which take the count-and-age cap rather than the per-thread request rules. */
        private val ROOMS = setOf(Conversations.NEARBY, Conversations.MESHTASTIC, Conversations.MESHCORE_PUBLIC)

        /** Newest broadcast-room messages retained locally (ambient chatter — the primary unbounded vector). */
        private const val DEFAULT_NEARBY_MAX_MESSAGES = 2_000

        /** Broadcast-room messages older than this are reclaimed regardless of count. */
        private const val DEFAULT_NEARBY_MAX_AGE_MS = 30L * 24 * 60 * 60_000 // 30 days

        /**
         * Newest room posts kept per stranger — custody's per-identity quota
         * ([app.getknit.knit.data.forward.ForwardRepository.DEFAULT_MAX_PER_SENDER]) applied to what is kept.
         */
        private const val DEFAULT_ROOM_MAX_PER_STRANGER = 200

        /** A stranger's request thread keeps at most this many newest messages. */
        private const val DEFAULT_MAX_PER_PENDING_THREAD = 50

        /** A request thread with no activity in this long is dropped wholesale. */
        private const val DEFAULT_PENDING_THREAD_MAX_AGE_MS = 7L * 24 * 60 * 60_000 // 7 days

        /** Cap on the number of live request threads (a Sybil DM-flood is many one-message threads). */
        private const val DEFAULT_MAX_PENDING_THREADS = 100
    }
}

/** Each thread's senders as a set, keyed by thread (file-level so the repository stays within detekt's function cap). */
private fun List<ConversationSender>.senderSets(): Map<String, Set<String>> =
    groupBy({ it.conversationId }, { it.senderId }).mapValues { (_, senders) -> senders.toSet() }
