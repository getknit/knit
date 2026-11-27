package app.getknit.knit.mesh.crypto

import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.GroupTalkKeyPayload
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.encodeToByteArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The group walkie chunk's seal (`gtalk`, the group mesh call's Phase 1), the beacon's AAD and its `gt` payload with
 * its phase (ADR 2026-11.ry36), pinned byte for byte. The
 * expected bytes were computed by an independent HKDF-SHA256 and AES-256-GCM (Python's `cryptography`) from the formula
 * in [GroupTalkSeal]'s KDoc, so a change to the label, the salt, the nonce, the AAD or the layout fails here.
 */
class GroupTalkSealTest {
    private val k = ByteArray(32) { it.toByte() }
    private val id = "oKGio6SlpqeoqaqrrK2urw" // the 16 bytes a0..af, as FrameId.new would spell them
    private val plain = hex("001234ac0205010203") // a TalkWire chunk: tag 0x1234, b 300, q 5, three audio bytes

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun seal(
        frameId: String = id,
        b: Int = 300,
        q: Int = 5,
    ) = GroupTalkSeal.seal(k, SID, frameId, SENDER, SENT_AT, KID, b, q, plain)

    @Test
    fun theChunkKeyAndTheWholePayloadArePinned() {
        assertArrayEquals(hex("230ce2db6cf0fe7442c766417a705c18ed98e24753b3cd8b20be86058deb7102"), GroupTalkSeal.chunkKey(k, SID))
        assertArrayEquals(
            // 0x01 · kid 01020304 · varint 300 (ac 02) · varint 5 · ciphertext ‖ tag
            hex("0101020304ac02053a9b0c514cf8a18c9b165d374cd169ef93b0867debad93aa6f"),
            seal(),
        )
        assertEquals("knit/gtalk/v1/chunk", GroupTalkSeal.LABEL)
    }

    @Test
    fun theNonceIsTheFrameIdsFirstTwelveRandomBytes() {
        val bytes = checkNotNull(FrameId.toBytesOrNull(id))
        assertArrayEquals(bytes.copyOf(12), GroupTalkSeal.nonceOf(id))
        // An id FrameId.new never mints seals and opens nothing: there would be no nonce of its own.
        assertNull(GroupTalkSeal.nonceOf("not-a-frame-id"))
        assertNull(seal(frameId = "not-a-frame-id"))
        assertNull(seal(frameId = id.take(FrameId.TALK_LENGTH)))
    }

    @Test
    fun theBeaconAadBindsNeitherAFrameIdNorAStamp() {
        assertArrayEquals("gcall|$SENDER|0|group-1".toByteArray(), GroupTalkSeal.beaconAad(SENDER, "group-1"))
        // No chat can carry its id: a chat's id is what FrameId.new mints, and "gcall" is not.
        assertNull(FrameId.toBytesOrNull(GroupTalkSeal.BEACON_AAD_ID))
    }

    @Test
    fun aSealOpensUnderTheSameFrameAndNothingElse() {
        val payload = checkNotNull(seal())
        val opened = checkNotNull(GroupTalkSeal.open(k, SID, id, SENDER, SENT_AT, payload))
        assertEquals(KID, opened.kid)
        assertEquals(300, opened.b)
        assertEquals(5, opened.q)
        assertArrayEquals(plain, opened.plain)

        val other = FrameId.new()
        assertNull("another session", GroupTalkSeal.open(k, "gw-other", id, SENDER, SENT_AT, payload))
        assertNull("another speaker", GroupTalkSeal.open(k, SID, id, "someone-else", SENT_AT, payload))
        assertNull("another stamp", GroupTalkSeal.open(k, SID, id, SENDER, SENT_AT + 1, payload))
        assertNull("another frame", GroupTalkSeal.open(k, SID, other, SENDER, SENT_AT, payload))
        assertNull("another key", GroupTalkSeal.open(ByteArray(32) { 7 }, SID, id, SENDER, SENT_AT, payload))
        assertNull("a short key", GroupTalkSeal.open(k.copyOf(16), SID, id, SENDER, SENT_AT, payload))
        for (i in payload.indices.drop(1 + GroupTalkSeal.KID_BYTES + 3)) {
            val flipped = payload.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("byte $i flipped", GroupTalkSeal.open(k, SID, id, SENDER, SENT_AT, flipped))
        }
    }

    @Test
    fun theClearHeaderReadsItsKidAndNumbersAndRefusesAnythingElse() {
        val payload = checkNotNull(seal(b = 0, q = 200))
        val header = checkNotNull(GroupTalkSeal.header(payload))
        assertEquals(KID, header.kid)
        assertEquals(0, header.b)
        assertEquals(200, header.q)
        // A kid with its high bit set reads back whole, not sign-mangled.
        val high = checkNotNull(GroupTalkSeal.seal(k, SID, id, SENDER, SENT_AT, -2, 1, 1, plain))
        assertEquals(-2, GroupTalkSeal.header(high)?.kid)

        assertNull("empty", GroupTalkSeal.header(ByteArray(0)))
        assertNull("another version", GroupTalkSeal.header(payload.copyOf().also { it[0] = 2 }))
        assertNull("no room for a tag", GroupTalkSeal.header(payload.copyOf(1 + GroupTalkSeal.KID_BYTES + 2 + 15)))
        assertNull("a varint off the end", GroupTalkSeal.header(hex("0101020304ff")))
        assertNotNull(GroupTalkSeal.header(payload))
    }

    @Test
    fun aSealRefusesANegativeNumberOrAKeyOfTheWrongSize() {
        assertNull(seal(b = -1))
        assertNull(seal(q = -1))
        assertNull(GroupTalkSeal.seal(k.copyOf(31), SID, id, SENDER, SENT_AT, KID, 0, 0, plain))
    }

    @Test
    fun twoFramesOfOneChunkSealToTwoCiphertexts() {
        val one = checkNotNull(seal(frameId = FrameId.new()))
        val two = checkNotNull(seal(frameId = FrameId.new()))
        assertEquals(one.size, two.size)
        assertFalse(one.contentEquals(two))
    }

    /**
     * The beacon's phase (ADR 2026-11.ry36): a here leaves `p` out (`encodeDefaults = false`), so its bytes are Phase 1's
     * exactly; a leave carries `p` 1 and an empty `k`, never padding, so a decoder that predates `p` reads no key out of
     * it. Both are pinned by hand from the CBOR rules, and both round-trip with their phase.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun theBeaconsPhaseIsAbsentOnAHereAndALeaveCarriesItWithAnEmptyKey() {
        fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
        val here = GroupTalkKeyPayload(sid = "gw-abc", kid = 0x01020304, k = ByteArray(GroupTalkKeyPayload.KEY_BYTES) { 9 })
        val leave = GroupTalkKeyPayload(sid = "gw-abc", kid = 0x01020304, k = ByteArray(0), ph = GroupTalkKeyPayload.PHASE_LEAVE)
        // map(3) · "s" "gw-abc" · "i" uint32 · "k" bytes(32)
        assertEquals(
            "a3" + "6173" + "66" + "67772d616263" + "6169" + "1a01020304" + "616b" + "5820" + "09".repeat(32),
            cryptoCbor.encodeToByteArray(here).hex(),
        )
        // map(4) · … · "k" bytes(0) · "p" 1
        assertEquals(
            "a4" + "6173" + "66" + "67772d616263" + "6169" + "1a01020304" + "616b" + "40" + "6170" + "01",
            cryptoCbor.encodeToByteArray(leave).hex(),
        )
        assertEquals(
            cryptoCbor.encodeToByteArray(PhaseOneTalkKey(here.sid, here.kid, here.k)).hex(),
            cryptoCbor.encodeToByteArray(here).hex(),
        )
        for (payload in listOf(here, leave)) {
            val content = MessageContent(body = "", ctl = MessageContent.CTL_GROUP_TALK_KEY, gt = payload)
            assertEquals(payload, MessageContent.decode(content.encode())!!.gt)
            assertNull(MessageContentV2.encodeOrNull(content))
        }
        assertEquals(
            GroupTalkKeyPayload.PHASE_LEAVE,
            MessageContent.decode(MessageContent(body = "", ctl = 13, gt = leave).encode())!!.gt?.ph,
        )
        // The phase tells two beacons apart, and the leave's toString names it.
        assertFalse(here == GroupTalkKeyPayload(here.sid, here.kid, here.k, ph = GroupTalkKeyPayload.PHASE_LEAVE))
        assertTrue(leave.toString().contains("ph=1"))
    }

    /** The Phase 1 `gt` payload, as the branch's first builds encoded it: a here must stay byte-identical to it. */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    private class PhaseOneTalkKey(
        @SerialName("s") val sid: String,
        @SerialName("i") val kid: Int,
        @SerialName("k") @ByteString val k: ByteArray,
    )

    private companion object {
        const val SID = "gw-pin-group"
        const val SENDER = "pin-sender"
        const val SENT_AT = 1_764_000_000_000L
        const val KID = 0x01020304
    }
}
