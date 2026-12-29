package app.getknit.knit.mesh.crypto.ratchet.set

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** §2 and §10's ids: the labels, the truncation, the order and the hex form the trace vectors carry. */
class SessionIdTest {
    private fun sha(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach(md::update)
        return md.digest()
    }

    @Test
    fun `ofEphemeral is the first 16 bytes of SHA-256 over the 14-byte label and the ephemeral`() {
        val eph = ByteArray(32) { it.toByte() }
        val label = "knit/dm/v4/sid".toByteArray(Charsets.US_ASCII)
        assertEquals(14, label.size)
        assertArrayEquals(sha(label, eph).copyOf(16), SessionId.ofEphemeral(eph).toByteArray())
    }

    @Test
    fun `ofEphemeral refuses anything but 32 bytes`() {
        assertThrows(IllegalArgumentException::class.java) { SessionId.ofEphemeral(ByteArray(31)) }
        assertThrows(IllegalArgumentException::class.java) { SessionId.ofEphemeral(ByteArray(33)) }
    }

    @Test
    fun `ofRootTag hashes the 19-byte label and the tag big-endian`() {
        val label = "knit/dm/v4/sid-root".toByteArray(Charsets.US_ASCII)
        assertEquals(19, label.size)
        val tag = 0x0102030405060708L
        val be = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        assertArrayEquals(sha(label, be).copyOf(16), SessionId.ofRootTag(tag).toByteArray())
        assertNotEquals(SessionId.ofRootTag(tag), SessionId.ofRootTag(java.lang.Long.reverseBytes(tag)))
    }

    @Test
    fun `the two labels never name the same session for the same bytes`() {
        val eight = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val padded = eight + ByteArray(24)
        assertNotEquals(SessionId.ofEphemeral(padded), SessionId.ofRootTag(0x0102030405060708L))
    }

    @Test
    fun `ids compare as unsigned bytes`() {
        val low = SessionId.of(ByteArray(16).also { it[0] = 0x7f })
        val high = SessionId.of(ByteArray(16).also { it[0] = 0x80.toByte() })
        assertTrue(low < high)
        assertTrue(Fx.sid(1) < Fx.sid(2))
        assertEquals(0, Fx.sid(3).compareTo(Fx.sid(3)))
    }

    @Test
    fun `value equality and a lowercase hex round trip`() {
        val id = SessionId.ofEphemeral(ByteArray(32) { 0xAB.toByte() })
        val hex = id.toString()
        assertEquals(32, hex.length)
        assertEquals(hex.lowercase(), hex)
        assertEquals(id, SessionId.fromHex(hex))
        assertEquals(id, SessionId.fromHex(hex.uppercase()))
        assertEquals(id.hashCode(), SessionId.fromHex(hex).hashCode())
        assertEquals("000000000000000000000000000000ff", SessionId.of(ByteArray(16).also { it[15] = -1 }).toString())
    }

    @Test
    fun `the wrapped bytes are copied both ways`() {
        val raw = ByteArray(16)
        val id = SessionId.of(raw)
        raw[0] = 9
        id.toByteArray()[1] = 9
        assertEquals(SessionId.of(ByteArray(16)), id)
    }
}
