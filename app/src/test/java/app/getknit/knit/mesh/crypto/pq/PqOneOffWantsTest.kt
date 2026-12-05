package app.getknit.knit.mesh.crypto.pq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one-off wants' bound (the pqxdh contract §5, revision 8; the stage 3 security review): strangers go first. */
class PqOneOffWantsTest {
    @Test
    fun strangersAreEvictedBeforeKeepSetPeers() {
        val wants = PqOneOffWants(max = 3)
        assertTrue(wants.add("contact", kept = true))
        assertTrue(wants.add("s1", kept = false))
        assertTrue(wants.add("s2", kept = false))
        assertTrue(wants.add("s3", kept = false))
        assertEquals("the oldest stranger went, the contact stayed", listOf("contact", "s2", "s3"), wants.peers())
        assertFalse("again: not new", wants.add("s3", kept = false))
        wants.add("c2", kept = true)
        wants.add("c3", kept = true)
        assertEquals("every stranger out before a contact", listOf("contact", "c2", "c3"), wants.peers())
        wants.add("c4", kept = true)
        assertEquals("all kept: the oldest goes", listOf("c2", "c3", "c4"), wants.peers())
        wants.remove("c3")
        assertEquals(listOf("c2", "c4"), wants.peers())
    }

    @Test
    fun aStrangerAgainstAFullKeptSetIsNotKept() {
        val wants = PqOneOffWants(max = 3)
        listOf("c1", "c2", "c3").forEach { wants.add(it, kept = true) }
        assertFalse("evicted at once: not new", wants.add("s", kept = false))
        assertEquals(listOf("c1", "c2", "c3"), wants.peers())
    }
}
