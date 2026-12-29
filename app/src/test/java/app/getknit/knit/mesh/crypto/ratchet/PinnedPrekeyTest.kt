package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.data.peer.PeerEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

/**
 * [pinnedPrekeyOf], the read a set seal makes of the peer's row under the ratchet lock (the session-set contract §5,
 * revision 175). A null answer leaves the caller's copy standing, so a row that can't name a whole prekey must give
 * null, never a half one.
 */
class PinnedPrekeyTest {
    @Test
    fun anIdAndAPubGiveThatPrekey() {
        val pub = ByteArray(32) { it.toByte() }
        val prekey = pinnedPrekeyOf(row(id = 7, pub = Base64.getEncoder().encodeToString(pub)))
        assertEquals(7, prekey?.id)
        assertArrayEquals(pub, prekey?.pub)
    }

    @Test
    fun noIdGivesNone() {
        assertNull(pinnedPrekeyOf(row(id = null, pub = Base64.getEncoder().encodeToString(ByteArray(32)))))
    }

    @Test
    fun noPubGivesNone() {
        assertNull(pinnedPrekeyOf(row(id = 7, pub = null)))
    }

    @Test
    fun aPubThatDoesNotDecodeGivesNone() {
        assertNull(pinnedPrekeyOf(row(id = 7, pub = "not base64 !")))
    }

    private fun row(
        id: Int?,
        pub: String?,
    ) = PeerEntity(nodeId = "bbbbbbbb", prekeyId = id, prekeyPub = pub)
}
