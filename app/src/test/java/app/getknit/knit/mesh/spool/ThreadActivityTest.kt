package app.getknit.knit.mesh.spool

import org.junit.Assert.assertEquals
import org.junit.Test

/** [ThreadActivity]: a set peer's unit rank on this phone's clock (the session-set contract §11, revisions 108 and 117). */
class ThreadActivityTest {
    private val bob = "bbbbbbbbbbbbbbbbbbbbbbbbbe"
    private val carol = "ccccccccccccccccccccccccce"
    private val dave = "ddddddddddddddddddddddddde"

    @Test
    fun `the newer of our own send and the peer's arrival heads the thread`() {
        val heads = listOf(ThreadHead(bob, ownSentAt = 100, peerArrivedAt = 300), ThreadHead(carol, ownSentAt = 500, peerArrivedAt = 200))
        assertEquals(mapOf(bob to 300L, carol to 500L), ThreadActivity.of(heads) { true })
    }

    @Test
    fun `a request thread's arrivals count for nothing, our own messages still do`() {
        val heads = listOf(ThreadHead(bob, ownSentAt = null, peerArrivedAt = 900), ThreadHead(carol, ownSentAt = 50, peerArrivedAt = 900))
        assertEquals(mapOf(carol to 50L), ThreadActivity.of(heads) { false })
    }

    @Test
    fun `units go newest first, ties by node id, none last`() {
        val order = listOf(dave to null, carol to 10L, bob to 10L, dave + "x" to 20L).sortedWith(ThreadActivity.PEER_ORDER)
        assertEquals(listOf(dave + "x", bob, carol, dave), order.map { it.first })
    }

    @Test
    fun `the relay rank puts every anchor before any second member`() {
        val ranks =
            listOf(
                RelayRank(bob, unit = 1, activityAt = 900),
                RelayRank(carol, unit = 0, activityAt = 10),
                RelayRank(dave, unit = null, activityAt = 999),
                RelayRank(bob, unit = 0, activityAt = 900),
            ).sortedWith(RelayRank.UNIT_ORDER)
        assertEquals(listOf(bob to 0, carol to 0, bob to 1, dave to null), ranks.map { it.peerId to it.unit })
    }
}
