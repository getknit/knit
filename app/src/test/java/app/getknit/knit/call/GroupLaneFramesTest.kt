package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.WireEnvelope
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupLaneFramesTest {
    private fun round(frame: GroupLaneFrame): GroupLaneFrame = GroupLaneFrames.decode(GroupLaneFrames.encode(frame))!!

    @Test
    fun everyFrameRoundTrips() {
        val hello = round(GroupLaneFrame.Hello("alice", byteArrayOf(1, 2, 3))) as GroupLaneFrame.Hello
        assertEquals("alice", hello.memberId)
        assertArrayEquals(byteArrayOf(1, 2, 3), hello.sig)
        val welcome = round(GroupLaneFrame.Welcome("host", byteArrayOf(9))) as GroupLaneFrame.Welcome
        assertEquals("host", welcome.hostId)
        val wire = WireEnvelope(ttl = 1, sig = byteArrayOf(7), signed = byteArrayOf(8, 9))
        val back = (round(GroupLaneFrame.Wire(wire)) as GroupLaneFrame.Wire).wire
        assertArrayEquals(wire.signed, back.signed)
        assertArrayEquals(wire.sig, back.sig)
        assertEquals(42L, (round(GroupLaneFrame.Ping(42)) as GroupLaneFrame.Ping).at)
        val pong = round(GroupLaneFrame.Pong(1, 2)) as GroupLaneFrame.Pong
        assertEquals(1L to 2L, pong.at to pong.peerAt)
        val roster = round(GroupLaneFrame.Roster(listOf("h", "a"), mapOf("a" to listOf("m")))) as GroupLaneFrame.Roster
        assertEquals(listOf("h", "a"), roster.members)
        assertEquals(mapOf("a" to listOf("m")), roster.bridges)
        val hears = round(GroupLaneFrame.Hears(listOf("m"), sco = true, charging = false, batteryLow = true)) as GroupLaneFrame.Hears
        assertEquals(listOf("m"), hears.heard)
        assertTrue(hears.sco && !hears.charging && hears.batteryLow)
        assertEquals(GroupLaneFrame.Bye, round(GroupLaneFrame.Bye))
    }

    @Test
    fun aMalformedFrameDecodesToNothingAndNeverThrows() {
        val shapes =
            listOf(
                byteArrayOf(),
                byteArrayOf(4, 0, 0, 0), // a ping three bytes short
                byteArrayOf(4) + ByteArray(9), // a ping a byte long
                byteArrayOf(5) + ByteArray(8), // a pong half its length
                byteArrayOf(8, 1), // a goodbye with a body
                byteArrayOf(99), // an unknown type
                byteArrayOf(6, 0x7f, 0x00), // a roster that is not CBOR
                byteArrayOf(1, 0xa0.toByte()), // a hello with no fields
                byteArrayOf(3, 0x01), // a call frame that is not a wire envelope
                byteArrayOf(3) + ByteArray(GroupLaneFrames.MAX_BODY + 1), // past the largest body
            )
        shapes.forEach { assertNull("decoded ${it.joinToString()}", GroupLaneFrames.decode(it)) }
    }

    @Test
    fun aRosterOrReportNamingTooManyOrTooLongIdsIsRefused() {
        val many = (0..GroupLaneFrames.MAX_IDS).map { "m$it" }
        assertNull(GroupLaneFrames.decode(GroupLaneFrames.encode(GroupLaneFrame.Roster(many, emptyMap()))))
        assertNull(GroupLaneFrames.decode(GroupLaneFrames.encode(GroupLaneFrame.Hears(many, false, false, false))))
        val long = "x".repeat(GroupLaneFrames.MAX_ID_CHARS + 1)
        assertNull(GroupLaneFrames.decode(GroupLaneFrames.encode(GroupLaneFrame.Roster(listOf(long), emptyMap()))))
        assertNull(GroupLaneFrames.decode(GroupLaneFrames.encode(GroupLaneFrame.Hello(long, byteArrayOf(1)))))
        assertNull(GroupLaneFrames.decode(GroupLaneFrames.encode(GroupLaneFrame.Hello("a", ByteArray(0)))))
    }
}
