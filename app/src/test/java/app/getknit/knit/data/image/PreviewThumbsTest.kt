package app.getknit.knit.data.image

import app.getknit.knit.data.image.PreviewThumbs.Partition.PRIVATE
import app.getknit.knit.data.image.PreviewThumbs.Partition.PUBLIC
import app.getknit.knit.mesh.protocol.Thumb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The in-memory thumb store (ADR 2026-11.sv25): who may write an entry, who reads it, and what pushes one out. */
class PreviewThumbsTest {
    private fun thumb(b: Int) = Thumb(byteArrayOf(b.toByte()))

    @Test
    fun anEntryIsReadOnlyUnderTheSenderThatWroteIt() {
        val store = PreviewThumbs()
        store.putIfAbsent("alice", "m1", thumb(1), PRIVATE)
        assertEquals(thumb(1), store.get("alice", "m1"))
        assertNull("another sender under the same id reads nothing", store.get("mallory", "m1"))
    }

    @Test
    fun aSecondSenderUnderTheSameIdNeitherReplacesNorBlocksTheFirst() {
        val store = PreviewThumbs()
        store.putIfAbsent("mallory", "m1", thumb(9), PRIVATE)
        store.putIfAbsent("alice", "m1", thumb(1), PRIVATE)
        store.putIfAbsent("mallory", "m1", thumb(8), PRIVATE)
        assertEquals(thumb(1), store.get("alice", "m1"))
        assertEquals("first write wins, as the row does", thumb(9), store.get("mallory", "m1"))
    }

    @Test
    fun theFirstWriteWinsForOneSendersMessage() {
        val store = PreviewThumbs()
        store.putIfAbsent("alice", "m1", thumb(1), PRIVATE)
        store.putIfAbsent("alice", "m1", thumb(2), PUBLIC)
        assertEquals(thumb(1), store.get("alice", "m1"))
        assertEquals(1, store.thumbs.value.size)
    }

    @Test
    fun aFullPublicPartitionNeverPushesOutAPrivateEntry() {
        val store = PreviewThumbs(privateCapacity = 2, publicCapacity = 2)
        store.putIfAbsent("alice", "dm", thumb(1), PRIVATE)
        repeat(50) { store.putIfAbsent("room-$it", "post-$it", thumb(2), PUBLIC) }
        assertEquals(thumb(1), store.get("alice", "dm"))
        assertEquals("the public partition keeps its newest", 3, store.thumbs.value.size)
        assertEquals(thumb(2), store.get("room-49", "post-49"))
        assertNull(store.get("room-0", "post-0"))
    }

    @Test
    fun aFullPartitionDropsItsOldestEntry() {
        val store = PreviewThumbs(privateCapacity = 2, publicCapacity = 2)
        store.putIfAbsent("a", "1", thumb(1), PRIVATE)
        store.putIfAbsent("a", "2", thumb(2), PRIVATE)
        store.putIfAbsent("a", "3", thumb(3), PRIVATE)
        assertNull(store.get("a", "1"))
        assertEquals(thumb(3), store.get("a", "3"))
    }

    @Test
    fun forgettingAMessageDropsItsEntriesWhoeverSentThem() {
        val store = PreviewThumbs()
        store.putIfAbsent("alice", "m1", thumb(1), PRIVATE)
        store.putIfAbsent("mallory", "m1", thumb(2), PUBLIC)
        store.putIfAbsent("alice", "m2", thumb(3), PRIVATE)
        store.forget(listOf("m1"))
        assertNull(store.get("alice", "m1"))
        assertNull(store.get("mallory", "m1"))
        assertEquals(thumb(3), store.get("alice", "m2"))
    }
}
