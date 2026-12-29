package app.getknit.knit.data.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A session reset's JSON body, and the notice-shaped DM row it becomes. */
class SessionResetRecordTest {
    @Test
    fun encodeThenDecodeRoundTripsAndGarbageDecodesToNull() {
        val theirs = SessionResetRecord(ours = false)
        assertEquals(theirs, SessionResetRecord.decode(theirs.encode()))
        SessionResetRecord.Cause.entries.forEach { cause ->
            val ours = SessionResetRecord(ours = true, cause = cause)
            assertEquals(ours, SessionResetRecord.decode(ours.encode()))
        }
        assertNull(SessionResetRecord.decode(""))
        assertNull(SessionResetRecord.decode("{\"cause\":\"UNREADABLE\"}"))
    }

    @Test
    fun aCauseFromANewerBuildStillSaysWhoseResetItWas() {
        assertEquals(SessionResetRecord(ours = true), SessionResetRecord.decode("{\"ours\":true,\"cause\":\"FROM_THE_FUTURE\"}"))
    }

    @Test
    fun theRowIsANoticeInTheContactsThreadKeyedByTheSession() {
        val record = SessionResetRecord(ours = true, cause = SessionResetRecord.Cause.REQUESTED)
        val row = StatusNotices.sessionReset("peer", sessionId = "s1", at = 5L, record = record)
        assertEquals("peer", row.conversationId)
        assertEquals("peer", row.senderId)
        assertEquals(5L, row.sentAt)
        assertEquals(MessageEntity.KIND_SESSION_RESET, row.kind)
        assertTrue(row.received)
        assertTrue(row.isStatusNotice)
        assertEquals(record, SessionResetRecord.decode(row.body))
        assertEquals("one line for one reset", row.id, StatusNotices.sessionReset("peer", "s1", at = 9L, record = record).id)
        assertNotEquals("the next reset gets its own", row.id, StatusNotices.sessionReset("peer", "s2", at = 9L, record = record).id)
    }
}
