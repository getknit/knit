package app.getknit.knit.data.message

import app.getknit.knit.data.message.EditRules.Refusal
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [EditRules] (ADR 2026-12.awwd): which of our messages the composer may edit, which incoming edits a receiver admits,
 * and the order that makes every phone keep the same one of two edits whatever order they land in.
 */
class EditRulesTest {
    private val me = "me-node"
    private val peer = "peer-node"
    private val group = Conversations.groupIdFor(listOf(me, peer, "third-node"))
    private val sentAt = 1_000_000L
    private val target = FrameId.new()

    private fun ours(
        body: String = "see you at five",
        conversationId: String = peer,
        editSeq: Int = 0,
    ) = MessageEntity(id = "m1", senderId = me, conversationId = conversationId, body = body, sentAt = sentAt, editSeq = editSeq)

    private fun theirs(
        body: String = "see you at five",
        conversationId: String = peer,
        arrivedAt: Long? = sentAt + 10,
        kind: Int = MessageEntity.KIND_NORMAL,
        originNode: Long? = null,
    ) = MessageEntity(
        id = "m1",
        senderId = peer,
        conversationId = conversationId,
        body = body,
        sentAt = sentAt,
        arrivedAt = arrivedAt,
        kind = kind,
        originNode = originNode,
    )

    @Test
    fun ourDmOrGroupWordsAreEditableUntilTheWindowsLastMillisecond() {
        assertTrue(EditRules.canEdit(ours(), me, sentAt + EditRules.EDIT_WINDOW_MS))
        assertFalse("one past the window", EditRules.canEdit(ours(), me, sentAt + EditRules.EDIT_WINDOW_MS + 1))
        assertTrue("a group's", EditRules.canEdit(ours(conversationId = group), me, sentAt))
    }

    @Test
    fun theTenthEditIsTheLast() {
        assertTrue(EditRules.canEdit(ours(editSeq = EditRules.MAX_EDITS - 1), me, sentAt))
        assertFalse(EditRules.canEdit(ours(editSeq = EditRules.MAX_EDITS), me, sentAt))
    }

    @Test
    fun somebodyElsesRowsRoomsBoardsBlanksAndPositionsAreNeverEditable() {
        assertFalse("not ours", EditRules.canEdit(theirs(), me, sentAt))
        assertFalse("the Nearby room", EditRules.canEdit(ours(conversationId = Conversations.NEARBY), me, sentAt))
        assertFalse("a commons", EditRules.canEdit(ours(conversationId = Conversations.commonsIdFor("ab".repeat(32))), me, sentAt))
        assertFalse("a bridged room", EditRules.canEdit(ours(conversationId = Conversations.MESHTASTIC), me, sentAt))
        assertFalse("a photo with no caption", EditRules.canEdit(ours(body = ""), me, sentAt))
        assertFalse("a shared position", EditRules.canEdit(ours(body = "geo:51.5,-0.12"), me, sentAt))
    }

    @Test
    fun anEditFrameMustNameItsTargetCarryWordsAndNothingElse() {
        assertNull(EditRules.frameRefusal(seq = 1, targetId = target, body = "six", carriesAttachment = false))
        assertEquals(Refusal.SEQUENCE, EditRules.frameRefusal(seq = 0, targetId = target, body = "six", carriesAttachment = false))
        assertEquals(
            Refusal.SEQUENCE,
            EditRules.frameRefusal(seq = EditRules.MAX_EDITS + 1, targetId = target, body = "six", carriesAttachment = false),
        )
        assertEquals(Refusal.NO_TARGET, EditRules.frameRefusal(seq = 1, targetId = "", body = "six", carriesAttachment = false))
        assertEquals(Refusal.NO_TARGET, EditRules.frameRefusal(seq = 1, targetId = null, body = "six", carriesAttachment = false))
        assertEquals(
            "a peer-sized id is no message id: it would be a held edit's key",
            Refusal.NO_TARGET,
            EditRules.frameRefusal(seq = 1, targetId = "m".repeat(4096), body = "six", carriesAttachment = false),
        )
        assertEquals(
            "one character off the canonical form",
            Refusal.NO_TARGET,
            EditRules.frameRefusal(seq = 1, targetId = "\uFEFF" + target.drop(1), body = "six", carriesAttachment = false),
        )
        assertEquals(Refusal.ATTACHMENT, EditRules.frameRefusal(seq = 1, targetId = target, body = "six", carriesAttachment = true))
        assertEquals(Refusal.BODY, EditRules.frameRefusal(seq = 1, targetId = target, body = "  ", carriesAttachment = false))
        assertEquals(
            "an edit never turns words into a position",
            Refusal.BODY,
            EditRules.frameRefusal(seq = 1, targetId = target, body = "meet at geo:51.5,-0.12", carriesAttachment = false),
        )
    }

    @Test
    fun onlyTheAuthorInTheOriginalsOwnThreadMayEditIt() {
        val now = sentAt + 60_000
        assertNull(EditRules.refusal(theirs(), senderId = peer, sealedIn = peer, now = now))
        assertEquals(Refusal.AUTHOR, EditRules.refusal(theirs(), senderId = "mallory-node", sealedIn = peer, now = now))
        assertEquals(Refusal.CONVERSATION, EditRules.refusal(theirs(), senderId = peer, sealedIn = group, now = now))
        assertEquals(
            "a board post is nobody's to edit",
            Refusal.SHAPE,
            EditRules.refusal(theirs(originNode = 42L), senderId = peer, sealedIn = peer, now = now),
        )
        assertEquals(
            "a notice is nobody's words",
            Refusal.SHAPE,
            EditRules.refusal(theirs(kind = MessageEntity.KIND_NORMAL + 1), senderId = peer, sealedIn = peer, now = now),
        )
    }

    @Test
    fun theArrivalBoundIsOurClockFromTheOriginalsArrivalAndHoldsAtItsLastMillisecond() {
        val original = theirs(arrivedAt = sentAt + 10)
        val bound = sentAt + 10 + EditRules.EDIT_WINDOW_MS + EditRules.DELIVERY_SLACK_MS + Protocol.MAX_FUTURE_SKEW_MS
        assertEquals(bound, EditRules.arrivalBoundOf(original))
        assertNull(EditRules.refusal(original, senderId = peer, sealedIn = peer, now = bound))
        assertEquals(Refusal.TOO_LATE, EditRules.refusal(original, senderId = peer, sealedIn = peer, now = bound + 1))
    }

    @Test
    fun theHigherNumberWinsThenTheLaterRawStampThenTheLargerId() {
        val unedited = theirs()
        assertTrue("any edit beats none", EditRules.wins(1, sentAt, "a", unedited))
        val edited = unedited.copy(editSeq = 2, editSentAt = 5_000, editId = "m")
        assertTrue(EditRules.wins(3, 1, "a", edited))
        assertFalse("a lower number loses whatever its stamp", EditRules.wins(1, Long.MAX_VALUE, "z", edited))
        assertTrue(EditRules.wins(2, 5_001, "a", edited))
        assertFalse(EditRules.wins(2, 4_999, "z", edited))
        assertTrue(EditRules.wins(2, 5_000, "n", edited))
        assertFalse("the same edit again changes nothing", EditRules.wins(2, 5_000, "m", edited))
        assertFalse(EditRules.wins(2, 5_000, "l", edited))
    }

    @Test
    fun twoEditsSettleOnTheSameWinnerInEitherOrder() {
        // An author whose clock runs an hour ahead: the stamps are compared raw, never against our clock, so the
        // order two phones hear them in cannot change which one stays (the ADR's exception to ADR 2026-09.gdhp).
        val ahead = sentAt + 60 * 60_000L
        val first = Triple(1, ahead, "e1")
        val second = Triple(2, ahead + 60_000, "e2")

        fun settle(vararg edits: Triple<Int, Long, String>): String? {
            var row = theirs()
            for ((seq, at, id) in edits) {
                if (EditRules.wins(seq, at, id, row)) row = row.copy(editSeq = seq, editSentAt = at, editId = id)
            }
            return row.editId
        }
        assertEquals("e2", settle(first, second))
        assertEquals("e2", settle(second, first))
    }
}
