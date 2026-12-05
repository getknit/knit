package app.getknit.knit.mesh.crypto.pq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F4's owed reset's floor (the pqxdh contract §8, revision 28): once per remnant init ephemeral, once per peer per 6 h. */
class PqRemnantResetsTest {
    private val e1 = byteArrayOf(1, 2, 3)
    private val e2 = byteArrayOf(4, 5, 6)

    /** One ephemeral makes a reset owed once, ever; another inside the peer's 6 h does not; another past it does. */
    @Test
    fun oncePerEphemeralAndOncePerPeerPerSixHours() {
        val floor = PqRemnantResets()
        assertTrue(floor.take("alice", e1, T))
        assertFalse("the same ephemeral", floor.take("alice", e1, T + 1))
        assertFalse("another inside 6 h", floor.take("alice", e2, T + PqRemnantResets.PEER_FLOOR_MS - 1))
        assertTrue("another peer has its own floor", floor.take("bob", e2, T + 1))
        assertTrue("another past 6 h", floor.take("alice", e2, T + PqRemnantResets.PEER_FLOOR_MS))
    }

    /** The same ephemeral after 6 h still makes nothing owed: it was raised once already. */
    @Test
    fun theSameEphemeralAfterSixHoursStaysSpent() {
        val floor = PqRemnantResets()
        assertTrue(floor.take("alice", e1, T))
        assertFalse(floor.take("alice", e1, T + 2 * PqRemnantResets.PEER_FLOOR_MS))
    }

    /** A clock stepped back reads as inside the floor, never as past it. */
    @Test
    fun aClockSteppedBackIsInsideTheFloor() {
        val floor = PqRemnantResets()
        assertTrue(floor.take("alice", e1, T))
        assertFalse(floor.take("alice", e2, T - PqRemnantResets.PEER_FLOOR_MS))
        val pastTheFirst = T + PqRemnantResets.PEER_FLOOR_MS
        assertTrue("the refusal recorded nothing: past 6 h from the first, it goes", floor.take("alice", e2, pastTheFirst))
    }

    /** Past its bounds the oldest goes first: the oldest ephemeral may be raised again, and the oldest peer's floor ends. */
    @Test
    fun theOldestIsEvictedFirst() {
        val floor = PqRemnantResets(maxPeers = 2, maxEphemerals = 2)
        assertTrue(floor.take("a", e1, T))
        assertTrue(floor.take("b", e1, T))
        assertTrue(floor.take("c", e1, T))
        assertTrue("a's ephemeral and floor were evicted", floor.take("a", e1, T + 1))
        assertFalse("c's are still held", floor.take("c", e1, T + 1))
        assertFalse("and c's floor", floor.take("c", e2, T + 1))
    }

    private companion object {
        const val T = 1_000_000_000L
    }
}
