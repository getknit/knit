package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.protocol.frameIdOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** [ResealHold]'s keying, expiry and bounds (spec C-4.4-19; the relay-reroot contract §3). */
class ResealHoldTest {
    private val bob = "bbbbbbbbbbbbbbbbbbbbbbbbbe"
    private val carol = "ccccccccccccccccccccccccce"
    private val alice = "aaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val ttl = ScopeRegistry.DEFAULT_TTL_MS
    private val now = 10 * ttl

    private companion object {
        const val SCOPE = "scope"
    }

    private fun reseal(
        label: String,
        to: String = bob,
        sentAt: Long = now,
        body: Byte = 9,
    ): CarriedFrame {
        val frame = dmFrame(frameIdOf(label), alice, to, sentAt, byteArrayOf(body))
        return CarriedFrame(frame.envelope, MessageDigest.getInstance("SHA-512").digest(frame.signed), frame.signed)
    }

    private fun ResealHold.labels(peer: String) = live(peer, SCOPE, ttl, now).map { it.envelope.id }

    @Test
    fun `a newer re-seal of an id replaces the older`() {
        val hold = ResealHold()
        hold.put(bob, reseal("a", body = 1), SCOPE, ttl, now)
        val newer = reseal("a", body = 2)
        hold.put(bob, newer, SCOPE, ttl, now)
        assertEquals(1, hold.count())
        assertTrue(
            hold
                .live(bob, SCOPE, ttl, now)
                .single()
                .signed
                .contentEquals(newer.signed),
        )
    }

    @Test
    fun `a dead re-seal is refused, and one that lapses leaves at the next read`() {
        val hold = ResealHold()
        assertFalse(hold.put(bob, reseal("dead", sentAt = now - ttl), SCOPE, ttl, now))
        assertTrue(hold.put(bob, reseal("lapsing", sentAt = now - ttl + 1), SCOPE, ttl, now))
        assertEquals(listOf(frameIdOf("lapsing")), hold.labels(bob))
        assertEquals(emptyList<CarriedFrame>(), hold.live(bob, SCOPE, ttl, now + 1))
        assertEquals(0, hold.count())
        assertEquals(emptySet<String>(), hold.peers())
    }

    @Test
    fun `the per-peer bound evicts an entry some relay took before an older one none did`() {
        val hold = ResealHold(perPeer = 2)
        hold.put(bob, reseal("old", sentAt = now - 2), SCOPE, ttl, now)
        val pushed = reseal("pushed", sentAt = now - 1)
        hold.put(bob, pushed, SCOPE, ttl, now)
        hold.markPushed(bob, pushed, place("ws://one"), setOf(place("ws://one")))
        hold.put(bob, reseal("new"), SCOPE, ttl, now)
        assertEquals(listOf(frameIdOf("old"), frameIdOf("new")), hold.labels(bob))
    }

    @Test
    fun `with nothing pushed the bound evicts the oldest, and only that peer's`() {
        val hold = ResealHold(perPeer = 2)
        hold.put(carol, reseal("carol", to = carol, sentAt = now - 10), SCOPE, ttl, now)
        hold.put(bob, reseal("b1", sentAt = now - 2), SCOPE, ttl, now)
        hold.put(bob, reseal("b2", sentAt = now - 1), SCOPE, ttl, now)
        hold.put(bob, reseal("b3"), SCOPE, ttl, now)
        assertEquals(listOf(frameIdOf("b2"), frameIdOf("b3")), hold.labels(bob))
        assertEquals(listOf(frameIdOf("carol")), hold.labels(carol))
    }

    @Test
    fun `the overall bounds evict from the peer holding the most, pushed first`() {
        // Revision 130: the peer holding the most loses one, and of its entries one a relay took goes first.
        val hold = ResealHold(overall = 2)
        hold.put(carol, reseal("carol", to = carol, sentAt = now - 9), SCOPE, ttl, now)
        val pushed = reseal("b1")
        hold.put(bob, pushed, SCOPE, ttl, now)
        hold.markPushed(bob, pushed, place("ws://one"), setOf(place("ws://one")))
        hold.put(bob, reseal("b2", sentAt = now - 5), SCOPE, ttl, now)
        assertEquals(listOf(frameIdOf("carol")), hold.labels(carol))
        assertEquals(listOf(frameIdOf("b2")), hold.labels(bob))
        assertEquals(2, hold.count())

        val bytes = ResealHold(maxBytes = 1L)
        bytes.put(bob, reseal("big"), SCOPE, ttl, now)
        assertEquals("over the byte bound, nothing stays", 0, bytes.count())
    }

    @Test
    fun `a push is recorded only against the bytes still held`() {
        val hold = ResealHold(perPeer = 2)
        val stale = reseal("a", body = 1)
        hold.put(bob, stale, SCOPE, ttl, now)
        hold.put(bob, reseal("a", body = 2), SCOPE, ttl, now)
        assertFalse(hold.markPushed(bob, stale, place("ws://one"), setOf(place("ws://one")))) // the replaced bytes: not this entry's push
        hold.put(bob, reseal("b", sentAt = now - 2), SCOPE, ttl, now)
        hold.put(bob, reseal("c", sentAt = now - 1), SCOPE, ttl, now)
        assertEquals("the oldest went, not the newest as a pushed one would", listOf(frameIdOf("c"), frameIdOf("a")), hold.labels(bob))
    }

    @Test
    fun `a DM whose row is present and ticked leaves the hold, and one with no row stays`() {
        val hold = ResealHold()
        hold.put(bob, reseal("a"), SCOPE, ttl, now)
        hold.put(bob, reseal("b"), SCOPE, ttl, now)
        hold.dropAcked(bob, setOf(frameIdOf("a")))
        assertEquals(setOf(frameIdOf("b")), hold.ids(bob))
        hold.dropAcked(bob, emptySet()) // b's row is missing: kept to its TTL
        assertEquals(setOf(frameIdOf("b")), hold.ids(bob))
    }

    @Test
    fun `an entry rides its own root's scope, and leaves once the session's root moves past it`() {
        val hold = ResealHold()
        hold.put(bob, reseal("old"), SCOPE, ttl, now)
        hold.put(bob, reseal("new"), "next", ttl, now)
        assertEquals(listOf(frameIdOf("old")), hold.labels(bob))
        assertEquals(listOf(frameIdOf("new")), hold.live(bob, "next", ttl, now).map { it.envelope.id })
        hold.retainScope(bob, null) // nothing to judge by
        assertEquals(2, hold.count())
        hold.retainScope(bob, "next")
        assertEquals(setOf(frameIdOf("new")), hold.ids(bob))
    }

    @Test
    fun `a push owes no more once every relay of the placement took it, and the drops are reported`() {
        val hold = ResealHold()
        val frame = reseal("a")
        hold.put(bob, frame, SCOPE, ttl, now)
        val placement = setOf(place("ws://one"), place("ws://two"))
        assertTrue(hold.owesPush(frameIdOf("a")))
        assertFalse(hold.markPushed(bob, frame, place("ws://one"), placement))
        assertTrue(hold.owesPush(frameIdOf("a")))
        assertTrue(hold.markPushed(bob, frame, place("ws://two"), placement))
        assertFalse("reported once", hold.markPushed(bob, frame, place("ws://two"), placement))
        assertFalse(hold.owesPush(frameIdOf("a")))
        assertEquals(emptyList<String>(), hold.drainDropped())
        hold.put(bob, reseal("a", body = 3), SCOPE, ttl, now)
        assertTrue("a newer re-seal owes its own push", hold.owesPush(frameIdOf("a")))
        assertEquals("a replacement is no drop", emptyList<String>(), hold.drainDropped())
        hold.dropAcked(bob, setOf(frameIdOf("a")))
        assertEquals(listOf(frameIdOf("a")), hold.drainDropped())
    }

    @Test
    fun `a set entry rides every scope of the peer while its session is held`() {
        val hold = ResealHold()
        hold.put(bob, reseal("s1"), "scope-of-s1", ttl, now, sessionTag = 1L)
        hold.put(bob, reseal("s2"), "scope-of-s2", ttl, now, sessionTag = 2L)
        listOf("scope-of-s1", "scope-of-s2", "a-third-session").forEach { scope ->
            assertEquals(listOf(frameIdOf("s1"), frameIdOf("s2")), hold.live(bob, scope, ttl, now, set = true).map { it.envelope.id })
        }
        // A classical scope takes only its own entries.
        assertEquals(emptyList<String>(), hold.live(bob, "a-third-session", ttl, now).map { it.envelope.id })
    }

    @Test
    fun `a set entry leaves with its session`() {
        val hold = ResealHold()
        hold.put(bob, reseal("s1"), "scope-of-s1", ttl, now, sessionTag = 1L)
        hold.put(bob, reseal("s2"), "scope-of-s2", ttl, now, sessionTag = 2L)
        hold.retainSessions(bob, setOf(2L))
        assertEquals(listOf(frameIdOf("s2")), hold.live(bob, "scope-of-s1", ttl, now, set = true).map { it.envelope.id })
        assertEquals(listOf(frameIdOf("s1")), hold.drainDropped())
    }

    @Test
    fun `a classical entry stays in the set scope its root became`() {
        val hold = ResealHold()
        hold.put(bob, reseal("old"), "migrated", ttl, now)
        hold.retainSessions(bob, setOf(7L))
        assertEquals(listOf(frameIdOf("old")), hold.live(bob, "migrated", ttl, now, set = true).map { it.envelope.id })
        assertEquals(emptyList<String>(), hold.live(bob, "another", ttl, now, set = true).map { it.envelope.id })
    }

    @Test
    fun `a never-acking peer at its own bound never evicts another peer's re-seals`() {
        val hold = ResealHold(perPeer = 8, overall = 10)
        repeat(2) { hold.put(carol, reseal("c$it", to = carol), SCOPE, ttl, now) }
        repeat(20) { hold.put(bob, reseal("b$it"), SCOPE, ttl, now) }
        assertEquals("carol keeps both", 2, hold.ids(carol).size)
        assertEquals("bob keeps the rest of the room", 8, hold.ids(bob).size)
    }

    @Test
    fun `the byte bound evicts from the peer holding the most bytes`() {
        // Carol holds the most bytes in two large re-seals, Bob the most entries in small ones: the byte bound reads bytes.
        fun sized(
            label: String,
            to: String,
            bytes: Int,
            sentAt: Long = now,
        ): CarriedFrame {
            val frame = dmFrame(frameIdOf(label), alice, to, sentAt, ByteArray(bytes) { 7 })
            return CarriedFrame(frame.envelope, MessageDigest.getInstance("SHA-512").digest(frame.signed), frame.signed)
        }

        fun CarriedFrame.bytes() = (signed.size + sig.size).toLong()
        val large = listOf(sized("c0", carol, 4_000, sentAt = now - 2), sized("c1", carol, 4_000, sentAt = now - 1))
        val small = (0 until 5).map { sized("b$it", bob, 10) }
        val hold = ResealHold(maxBytes = large.sumOf { it.bytes() } + small.take(4).sumOf { it.bytes() } + small[4].bytes() / 2)
        large.forEach { hold.put(carol, it, SCOPE, ttl, now) }
        small.forEach { hold.put(bob, it, SCOPE, ttl, now) }
        assertEquals("carol, the most bytes, loses her oldest", listOf(frameIdOf("c1")), hold.labels(carol))
        assertEquals("bob, the most entries, keeps every one", small.map { it.envelope.id }, hold.labels(bob))
    }

    @Test
    fun `a push owes no more only once every scope it rides at every relay took it`() {
        // Revision 137 item 1: a relay counts once all of the peer's plan scopes there took it, not on its first scope.
        val hold = ResealHold()
        val frame = reseal("a")
        hold.put(bob, frame, null, ttl, now, sessionTag = 7L)
        val owed = setOf(ResealHold.MarkPlace("ws://one", "s1", set = true), ResealHold.MarkPlace("ws://one", "s2", set = true))
        assertFalse("one scope of two at the relay", hold.markPushed(bob, frame, owed.first(), owed))
        assertTrue(hold.owesPush(frameIdOf("a")))
        assertTrue("both", hold.markPushed(bob, frame, owed.last(), owed))
        assertFalse(hold.owesPush(frameIdOf("a")))
    }

    private fun place(url: String) = ResealHold.MarkPlace(url, SCOPE)
}
