package app.getknit.knit.mesh.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The receiver's lane invite memory (ADR 2026-12.fc65, R1): newer-than-taken per sender and session, one held each. */
class GroupLaneInboxTest {
    private fun held(
        sentAt: Long,
        kid: Int = 1,
    ) = GroupLaneInbox.Held("f$sentAt", sentAt, "g-1", kid, ByteArray(0))

    @Test
    fun anInviteIsTakenOnlyNewerThanTheLastFromItsSenderInTheSession() {
        val inbox = GroupLaneInbox()
        assertTrue(inbox.admits("a", "s1", 10))
        inbox.take("a", "s1", 10)
        assertFalse("a copy", inbox.admits("a", "s1", 10))
        assertFalse("older", inbox.admits("a", "s1", 9))
        assertTrue(inbox.admits("a", "s1", 11))
        assertTrue("another sender", inbox.admits("b", "s1", 1))
        assertTrue("another session starts over", inbox.admits("a", "s2", 1))
    }

    @Test
    fun oneInviteIsHeldPerSenderTheNewestAndReleasedOnce() {
        val inbox = GroupLaneInbox()
        inbox.hold("a", held(10))
        inbox.hold("a", held(5))
        inbox.hold("a", held(12, kid = 2))
        assertEquals(1, inbox.heldCount())
        val out = inbox.release("a")
        assertEquals(12L, out?.sentAt)
        assertEquals(2, out?.kid)
        assertNull(inbox.release("a"))
    }

    @Test
    fun takingAnInviteDropsAHeldOneNoNewer() {
        val inbox = GroupLaneInbox()
        inbox.hold("a", held(10))
        inbox.take("a", "s1", 10)
        assertNull(inbox.release("a"))
        inbox.hold("a", held(20))
        inbox.take("a", "s1", 15)
        assertEquals(20L, inbox.release("a")?.sentAt)
    }

    @Test
    fun bothMemoriesAreBoundedOldestFirst() {
        val inbox = GroupLaneInbox(maxSenders = 2)
        inbox.hold("a", held(1))
        inbox.hold("b", held(1))
        inbox.hold("c", held(1))
        assertEquals(2, inbox.heldCount())
        assertNull(inbox.release("a"))
        inbox.take("a", "s", 5)
        inbox.take("b", "s", 5)
        inbox.take("c", "s", 5)
        assertTrue("a's taken stamp went first", inbox.admits("a", "s", 5))
        assertFalse(inbox.admits("c", "s", 5))
    }
}
