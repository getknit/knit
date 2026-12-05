package app.getknit.knit.mesh.link

import app.getknit.knit.mesh.bluetooth.SideCarousel
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for [FrameKey] — the dedup key the Bluetooth plane's carriers share. */
class FrameKeyTest {
    private val env = RelayEnvelope(type = FrameType.CHAT, id = "id-1", senderId = "alice", payload = ByteArray(0))

    private fun wire(sig: ByteArray) = WireEnvelope(sig = sig, signed = byteArrayOf(1, 2, 3))

    @Test
    fun aSignedFrameKeysOnItsSignaturePrefix() {
        val sig = ByteArray(64) { it.toByte() }
        assertEquals("0001020304050607", FrameKey.of(wire(sig), env))
        assertEquals("0001020304050607", FrameKey.ofSigned(wire(sig)))
    }

    @Test
    fun aReSealKeepsItsIdButNotItsKey() {
        // A re-seal carries a fresh signature under the same id — the id would suppress it; the key must not.
        val a = FrameKey.of(wire(ByteArray(64) { 1 }), env)
        val b = FrameKey.of(wire(ByteArray(64) { 2 }), env)
        assertNotEquals(a, b)
    }

    @Test
    fun anUnsignedFrameKeysOnItsIdAndNeedsTheEnvelope() {
        assertEquals("u:id-1", FrameKey.of(wire(ByteArray(0)), env))
        assertNull(FrameKey.ofSigned(wire(ByteArray(0))))
    }

    @Test
    fun aPqKeysAnswerKeysApartFromItsFloodSoTheLinkMemoWritesIt() {
        // The pqkeys lab: Bob's router relayed Alice's own `pqkeys` flood back to her, which marked the link; her answer to his
        // `keyreq`, the same signed bytes point to point, must still cross.
        val sig = ByteArray(64) { 9 }
        val crossings = LinkCrossings(clock = { 0L })
        val e = RelayEnvelope(type = FrameType.PQKEYS, id = "k-1", senderId = "alice", payload = ByteArray(0))
        val signed = WireCodec.encodeEnvelope(e)
        val flood = WireEnvelope(sig = sig, signed = signed)
        val answer = WireEnvelope(relay = false, sig = sig, signed = signed)
        assertNotEquals(FrameKey.ofSigned(flood), FrameKey.ofSigned(answer))
        assertEquals("both forms agree", FrameKey.of(answer, e), FrameKey.ofSigned(answer))
        assertTrue(crossings.firstCrossing("bob", checkNotNull(FrameKey.ofSigned(flood))))
        assertTrue("the answer crosses after its flood", crossings.firstCrossing("bob", checkNotNull(FrameKey.ofSigned(answer))))
        assertFalse("one answer per link per window", crossings.firstCrossing("bob", checkNotNull(FrameKey.ofSigned(answer))))
    }

    @Test
    fun anyOtherPointToPointFrameKeysAsItsFloodWould() {
        // A profile's key ahead and its custody copy cross in one digest round: the memo folds them into one write.
        val sig = ByteArray(64) { 3 }
        listOf(env, RelayEnvelope(type = FrameType.PROFILE, id = "p-1", senderId = "alice", payload = ByteArray(0))).forEach { e ->
            val signed = WireCodec.encodeEnvelope(e)
            assertEquals(
                FrameKey.ofSigned(WireEnvelope(sig = sig, signed = signed)),
                FrameKey.ofSigned(WireEnvelope(relay = false, sig = sig, signed = signed)),
            )
        }
        // Undecodable bytes key on the signature, as before.
        assertEquals("0303030303030303", FrameKey.ofSigned(WireEnvelope(relay = false, sig = sig, signed = byteArrayOf(1, 2, 3))))
    }

    @Test
    fun theSideChannelUsesTheSameKey() {
        val w = wire(ByteArray(64) { 7 })
        assertEquals(FrameKey.of(w, env), SideCarousel.frameKey(w, env))
    }
}
