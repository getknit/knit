package app.getknit.knit.mesh.crypto

import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.GroupLaneInvite
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.transfer.GroupCredentials
import app.getknit.knit.transfer.TransferManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A group call's lane invite seal (ADR 2026-12.fc65), pinned byte for byte. The expected bytes were computed by an
 * independent HKDF-SHA256, AES-256-GCM and hand-written CBOR (Python's `cryptography`) from the formula in [GroupLaneSeal]'s
 * KDoc, so a change to the label, the salt, the nonce, the AAD (its group and kid included), the layout or the invite's
 * encoding fails here.
 */
class GroupLaneSealTest {
    private val k = ByteArray(32) { it.toByte() }
    private val id = "oKGio6SlpqeoqaqrrK2urw" // the 16 bytes a0..af, as FrameId.new would spell them
    private val sid = "sLGys7S1tre4ubq7vL2-vw" // b0..bf
    private val invite = GroupLaneInvite("DIRECT-kn-abcdefgh", "passphrase0123456789ABCD", 45_000, ByteArray(32) { (0x40 + it).toByte() })

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Suppress("LongParameterList") // one default per bound field, so each case moves one
    private fun seal(
        key: ByteArray = k,
        session: String = sid,
        group: String = GROUP,
        frameId: String = id,
        sender: String = SENDER,
        sentAt: Long = SENT_AT,
        kid: Int = KID,
    ) = GroupLaneSeal.seal(key, session, group, frameId, sender, sentAt, kid, invite)

    @Suppress("LongParameterList")
    private fun open(
        payload: ByteArray,
        key: ByteArray = k,
        session: String = sid,
        group: String = GROUP,
        frameId: String = id,
        sender: String = SENDER,
        sentAt: Long = SENT_AT,
    ) = GroupLaneSeal.open(key, session, group, frameId, sender, sentAt, payload)

    @Test
    fun theInviteKeyThePlaintextAndTheWholePayloadArePinned() {
        assertEquals("knit/gcall/v1/lane-invite", GroupLaneSeal.LABEL)
        assertArrayEquals(hex("0cf8a20687679f566ca2b1f97d35caa268eb00733904fe514fc134c1cca5e19b"), GroupLaneSeal.inviteKey(k, sid))
        assertArrayEquals(
            // map(4): "s" text(18), "p" text(24), "o" 45000, "k" bytes(32)
            hex(
                "a46173724449524543542d6b6e2d616263646566676861707818706173737068726173653031323334353637383941424344616f19afc8616b" +
                    "5820404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f",
            ),
            WireCodec.encodePayload(invite),
        )
        assertArrayEquals(
            // 0x02 · kid 01020304 · ciphertext ‖ tag
            hex(
                "020102030461c856c42d6d267d3b611948237b917928d8e5ed8e5018f9b42fa636e0aeb04894a67566ad486a54e06ba0873d36c4f5ce762e" +
                    "68c4b837b143fbc3645dbdd2ebaee6efe7f28269e4e499c94b800f0ccac4f3e0372be391da84b2104ec4b5912d1e98cdfefb577ef26c39f7",
            ),
            seal(),
        )
        assertArrayEquals(
            "$id|$SENDER|$SENT_AT|$sid|$GROUP|01020304".toByteArray(),
            GroupLaneSeal.aad(id, SENDER, SENT_AT, sid, GROUP, KID),
        )
    }

    @Test
    fun aSealOpensUnderTheSameFrameAndNothingElse() {
        val payload = checkNotNull(seal())
        assertEquals(KID, GroupLaneSeal.header(payload))
        val opened = checkNotNull(open(payload))
        assertEquals(invite.s, opened.s)
        assertEquals(invite.p, opened.p)
        assertEquals(invite.o, opened.o)
        assertArrayEquals(invite.k, opened.k)
        assertNotNull(opened.validated())

        assertNull("another group", open(payload, group = "g-other-group"))
        assertNull("another session", open(payload, session = FrameId.new()))
        assertNull("another sender", open(payload, sender = "someone-else"))
        assertNull("another stamp", open(payload, sentAt = SENT_AT + 1))
        assertNull("another frame", open(payload, frameId = FrameId.new()))
        assertNull("another key", open(payload, key = ByteArray(32) { 7 }))
        assertNull("a short key", open(payload, key = k.copyOf(16)))
        // The kid is bound: an invite whose clear kid was rewritten fails under the very key it was sealed with.
        val otherKid = payload.copyOf().also { it[4] = (it[4] + 1).toByte() }
        assertEquals(KID + 1, GroupLaneSeal.header(otherKid))
        assertNull("another kid", open(otherKid))
        for (i in GroupLaneSeal.HEADER_BYTES until payload.size) {
            val flipped = payload.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("a flipped bit at $i", open(flipped))
        }
    }

    @Test
    fun aGroupOrASessionThatCouldReadAsAnotherBindsNothing() {
        assertNull(seal(group = "g-a|b"))
        assertNull(seal(group = ""))
        assertNull(GroupLaneSeal.aad(id, SENDER, SENT_AT, "a|b", GROUP, KID))
        // A session id FrameId.new never mints seals nothing, as a frame id it never mints does.
        assertNull(seal(session = "gw-pin-group"))
        assertNull(seal(frameId = "not-a-frame-id"))
        assertNull(seal(frameId = id.take(FrameId.TALK_LENGTH)))
        assertNull(seal(key = k.copyOf(16)))
        val payload = checkNotNull(seal())
        assertNull(open(payload, frameId = "not-a-frame-id"))
        assertNull(open(payload, session = "gw-pin-group"))
    }

    @Test
    fun theInviteKeyIsNotTheChunkKeyAndAChunkIsNeverAnInvite() {
        assertFalse(GroupLaneSeal.inviteKey(k, sid).contentEquals(GroupTalkSeal.chunkKey(k, sid)))
        // The invite's bytes sealed under the chunk key, in the invite's layout: the label keeps them apart.
        val nonce = checkNotNull(GroupTalkSeal.nonceOf(id))
        val aad = checkNotNull(GroupLaneSeal.aad(id, SENDER, SENT_AT, sid, GROUP, KID))
        val ct = AesGcm.encrypt(GroupTalkSeal.chunkKey(k, sid), WireCodec.encodePayload(invite), aad, nonce).second
        val underChunkKey = byteArrayOf(GroupLaneSeal.VERSION.toByte(), 1, 2, 3, 4) + ct
        assertNull(open(underChunkKey))
        // A gtalk chunk's payload is version 1: neither claimed nor opened as an invite.
        val chunk = checkNotNull(GroupTalkSeal.seal(k, sid, id, SENDER, SENT_AT, KID, 0, 0, byteArrayOf(1, 2, 3)))
        assertFalse(GroupLaneSeal.claims(chunk))
        assertNull(GroupLaneSeal.header(chunk))
        assertNull(open(chunk))
    }

    /**
     * What an older build does with an invite: its `handleGroupCall` decodes a beacon's `ChatContent` before any ratchet
     * peek, and 0x02 (a CBOR unsigned integer) never decodes as that map, so the frame is dropped there, unpeeked.
     */
    @Test
    fun anOlderBuildsBeaconDecodeRefusesTheInviteBeforeAnyPeek() {
        val payload = checkNotNull(seal())
        assertTrue(GroupLaneSeal.claims(payload))
        assertNull(WireCodec.decodeChecked<ChatContent>(payload))
        assertNull(WireCodec.decodePayload<ChatContent>(payload))
        // And a beacon's payload, a CBOR map, is never claimed.
        assertFalse(GroupLaneSeal.claims(WireCodec.encodePayload(ChatContent(body = "x"))))
    }

    @Test
    fun aShortOrForeignPayloadHasNoHeader() {
        assertNull(GroupLaneSeal.header(ByteArray(0)))
        assertNull(GroupLaneSeal.header(byteArrayOf(2, 1, 2, 3, 4)))
        assertNull(GroupLaneSeal.header(byteArrayOf(2, 1, 2, 3, 4) + ByteArray(GroupLaneSeal.TAG_BYTES - 1)))
        assertEquals(0x01020304, GroupLaneSeal.header(byteArrayOf(2, 1, 2, 3, 4) + ByteArray(GroupLaneSeal.TAG_BYTES)))
        assertNull(GroupLaneSeal.header(byteArrayOf(3, 1, 2, 3, 4) + ByteArray(GroupLaneSeal.TAG_BYTES)))
        assertFalse(GroupLaneSeal.claims(ByteArray(0)))
    }

    @Test
    fun anInviteValidatesOnlyWhenEveryPartIsUsable() {
        assertNotNull(invite.validated())
        val fresh = GroupCredentials.random()
        assertNotNull(GroupLaneInvite(fresh.ssid, fresh.passphrase, TransferManager.PORT_MIN, invite.k).validated())
        assertNotNull(GroupLaneInvite(fresh.ssid, fresh.passphrase, TransferManager.PORT_MAX, invite.k).validated())
        assertNull("not ours", GroupLaneInvite("DIRECT-xy-abcdefgh", invite.p, invite.o, invite.k).validated())
        assertNull("no name", GroupLaneInvite("", invite.p, invite.o, invite.k).validated())
        assertNull("a short passphrase", GroupLaneInvite(invite.s, "short", invite.o, invite.k).validated())
        assertNull("a passphrase past WPA's", GroupLaneInvite(invite.s, "x".repeat(64), invite.o, invite.k).validated())
        assertNull("a port below", GroupLaneInvite(invite.s, invite.p, TransferManager.PORT_MIN - 1, invite.k).validated())
        assertNull("a port above", GroupLaneInvite(invite.s, invite.p, TransferManager.PORT_MAX + 1, invite.k).validated())
        assertNull("a short secret", GroupLaneInvite(invite.s, invite.p, invite.o, ByteArray(31)).validated())
        assertNull("a long secret", GroupLaneInvite(invite.s, invite.p, invite.o, ByteArray(33)).validated())
    }

    @Test
    fun anInviteNeverShowsItsSecretsAndAMissingFieldFailsToDecode() {
        val shown = invite.toString()
        assertFalse(invite.p in shown)
        assertFalse("${invite.o}" in shown)
        assertEquals("GroupLaneInvite(s=${invite.s})", shown)
        // Every field is required: an invite without its secret does not decode at all.
        val noKey = hex("a3617372444952454354") // map(3) {"s": "DIRECT"} truncated: not an invite
        assertNull(WireCodec.decodeChecked<GroupLaneInvite>(noKey))
        val threeFields =
            byteArrayOf(0xa3.toByte()) +
                WireCodec.encodePayload(invite).let { full ->
                    // The first three fields of the pinned encoding, without "k".
                    full.copyOfRange(1, full.size - (2 + 2 + 32))
                }
        assertNull(WireCodec.decodeChecked<GroupLaneInvite>(threeFields))
    }

    private companion object {
        const val GROUP = "g-pin-group"
        const val SENDER = "pin-sender"
        const val SENT_AT = 1_764_000_000_000L
        const val KID = 0x01020304
    }
}
