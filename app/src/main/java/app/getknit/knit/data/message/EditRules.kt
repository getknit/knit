package app.getknit.knit.data.message

import app.getknit.knit.location.GeoUri
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.Protocol

/**
 * Which messages can be edited, which incoming edits are admitted, and which of two edits wins (ADR 2026-12.awwd).
 * Pure: the send side ([canEdit]) and every receive door ([frameRefusal], [refusal], [wins]) read the same rules, so
 * the composer never offers an edit the receivers would refuse.
 */
object EditRules {
    /** Edits an author may make to one message: the frame's `ed` runs 1..this. Signal's number. */
    const val MAX_EDITS = 10

    /** How long after sending the author may edit, on the author's own clock (the send side's rule). */
    const val EDIT_WINDOW_MS = 24 * 60 * 60_000L

    /**
     * How long past the edit window an honest edit can still reach a phone: the spool keeps a sealed frame 48 h
     * (custody keeps it 24 h), so an edit sent at the window's last minute lands within this of the original.
     */
    const val DELIVERY_SLACK_MS = 48 * 60 * 60_000L

    /** Why an incoming edit was refused, for `DropReason.EDIT_REFUSED`'s log line; never carries text. */
    enum class Refusal {
        /** `ed` outside 1..[MAX_EDITS]. */
        SEQUENCE,

        /**
         * The edit names no original a frame id could be: `replyTo` absent, or its id not the canonical 16-byte form every
         * message id is minted in ([FrameId.toBytesOrNull]) — so a held edit's key is never a peer-sized string.
         */
        NO_TARGET,

        /** The new body is blank or holds a position. */
        BODY,

        /** The edit frame carries an attachment, a thumb or a video: an edit changes words only. */
        ATTACHMENT,

        /** The original's author is somebody else. */
        AUTHOR,

        /** The original sits in another conversation than the one the edit was sealed in. */
        CONVERSATION,

        /** The original is not somebody's editable words: a notice, a board post, blank, a position, a room post. */
        SHAPE,

        /** The edit reached us later than any honest copy could ([arrivalBoundOf]). */
        TOO_LATE,
    }

    /**
     * Whether the person may start editing their own [row] at [now] (our clock): a DM or group message of theirs, with
     * words and no position, sent within [EDIT_WINDOW_MS], edited fewer than [MAX_EDITS] times.
     */
    fun canEdit(
        row: MessageEntity,
        me: String?,
        now: Long,
    ): Boolean =
        row.writtenBy(me) &&
            editableShape(row) &&
            row.editSeq < MAX_EDITS &&
            now <= row.sentAt + EDIT_WINDOW_MS

    /** Whether [body] can be what a message is edited to: words, with no position in them. */
    fun editableBody(body: String): Boolean = body.isNotBlank() && GeoUri.find(body) == null

    /**
     * Whether [row] is the kind of message an edit may change: somebody's own words (not a notice, not a board post) in
     * a DM or a group, with a body that [editableBody] accepts.
     */
    fun editableShape(row: MessageEntity): Boolean =
        row.kind == MessageEntity.KIND_NORMAL &&
            row.originNode == null &&
            takesEdits(row.conversationId) &&
            editableBody(row.body)

    /** Whether [conversationId] is a thread edits exist in: a DM or a group, never a room, a commons or a board. */
    fun takesEdits(conversationId: String): Boolean =
        when (Conversations.kindFor(conversationId)) {
            ConversationKind.DM, ConversationKind.GROUP -> true
            else -> false
        }

    /**
     * What the edit frame alone rules out, before any original is read: an `ed` out of range, no target, a body
     * [editableBody] refuses, or attachment fields riding along. Null when the frame is shaped like an edit.
     */
    fun frameRefusal(
        seq: Int,
        targetId: String?,
        body: String,
        carriesAttachment: Boolean,
    ): Refusal? =
        when {
            seq !in 1..MAX_EDITS -> Refusal.SEQUENCE
            targetId == null || FrameId.toBytesOrNull(targetId) == null -> Refusal.NO_TARGET
            carriesAttachment -> Refusal.ATTACHMENT
            !editableBody(body) -> Refusal.BODY
            else -> null
        }

    /**
     * Whether an edit from [senderId], sealed in [sealedIn], may change [original], read at [now] on our clock. Null when
     * it may. [original] is the row as this phone holds it; a held edit folding into a row just written reads that row.
     */
    fun refusal(
        original: MessageEntity,
        senderId: String,
        sealedIn: String,
        now: Long,
    ): Refusal? =
        when {
            original.senderId != senderId -> Refusal.AUTHOR
            original.conversationId != sealedIn -> Refusal.CONVERSATION
            !editableShape(original) -> Refusal.SHAPE
            now > arrivalBoundOf(original) -> Refusal.TOO_LATE
            else -> null
        }

    /**
     * The last moment on our clock an honest edit of [original] can arrive: its arrival (our clock) plus the edit window,
     * the delivery slack and the skew. Both ends are ours, so a forked author's stamps cannot move it.
     */
    fun arrivalBoundOf(original: MessageEntity): Long =
        (original.arrivedAt ?: original.sentAt) + EDIT_WINDOW_MS + DELIVERY_SLACK_MS + Protocol.MAX_FUTURE_SKEW_MS

    /**
     * Whether an edit `(seq, sentAt, editId)` replaces the one [row] shows: a higher `ed`, then the later raw `sentAt`,
     * then the larger frame id. Raw, never clamped (ADR 2026-12.awwd), so every phone keeps the same edit whatever order
     * they land in. A row never edited ([MessageEntity.editSeq] 0) loses to any edit.
     */
    fun wins(
        seq: Int,
        sentAt: Long,
        editId: String,
        row: MessageEntity,
    ): Boolean = wins(seq, sentAt, editId, row.editSeq, row.editSentAt, row.editId)

    /** [wins] against a held edit's three numbers rather than a row's. */
    fun wins(
        seq: Int,
        sentAt: Long,
        editId: String,
        currentSeq: Int,
        currentSentAt: Long?,
        currentId: String?,
    ): Boolean =
        when {
            seq != currentSeq -> seq > currentSeq
            currentSentAt == null -> true
            sentAt != currentSentAt -> sentAt > currentSentAt
            else -> editId > currentId.orEmpty()
        }
}
