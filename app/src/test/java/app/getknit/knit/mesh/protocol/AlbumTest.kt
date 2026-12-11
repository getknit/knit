package app.getknit.knit.mesh.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The album tag's five bytes (ADR 2026-12.tpnz): what every port packs, and what this one refuses. */
class AlbumTest {
    /** The id big-endian, then the index in the high nibble and `count - 1` in the low one. Hand-written bytes. */
    @Test
    fun aPlaceIsItsIdThenOnePackedByte() {
        val place = checkNotNull(Album.of(id = 0x01020304, index = 2, count = 5))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 0x24), place.toWire().bytes)
        val last = checkNotNull(Album.of(id = -1, index = 15, count = 16))
        assertArrayEquals(byteArrayOf(-1, -1, -1, -1, -1), last.toWire().bytes)
        assertEquals(last, Album.ofWire(last.toWire()))
    }

    @Test
    fun everyPlaceInEveryCountRoundTrips() {
        for (count in Album.MIN_COUNT..Album.MAX_COUNT) {
            for (index in 0 until count) {
                val place = checkNotNull(Album.of(id = 0x7f00ff01 xor (count * 31 + index), index = index, count = count))
                assertEquals(place, Album.ofWire(place.toWire()))
            }
        }
    }

    /** One picture is never an album, an index must sit inside its count, and a nibble holds at most 16. */
    @Test
    fun aPlaceOutOfRangeIsNone() {
        assertNull(Album.of(id = 1, index = 0, count = 1))
        assertNull(Album.of(id = 1, index = 0, count = 0))
        assertNull(Album.of(id = 1, index = 3, count = 3))
        assertNull(Album.of(id = 1, index = -1, count = 3))
        assertNull(Album.of(id = 1, index = 0, count = Album.MAX_COUNT + 1))
        assertNotNull(Album.of(id = 1, index = 0, count = Album.MAX_PICK))
    }

    /** A sender's word: any other length, a count of one or an index past its count reads as no album, never a throw. */
    @Test
    fun aMalformedTagReadsAsNoAlbum() {
        assertNull(Album.ofWire(null))
        assertNull(Album.ofWire(AlbumTag(ByteArray(0))))
        assertNull(Album.ofWire(AlbumTag(byteArrayOf(1, 2, 3, 4))))
        assertNull(Album.ofWire(AlbumTag(byteArrayOf(1, 2, 3, 4, 0x11, 0))))
        // count 1 (low nibble 0), and index 4 of 3 (0x42).
        assertNull(Album.ofWire(AlbumTag(byteArrayOf(1, 2, 3, 4, 0x00))))
        assertNull(Album.ofWire(AlbumTag(byteArrayOf(1, 2, 3, 4, 0x42))))
    }
}
