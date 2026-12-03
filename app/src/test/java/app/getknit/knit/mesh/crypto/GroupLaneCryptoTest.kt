package app.getknit.knit.mesh.crypto

import app.getknit.knit.identity.NodeId
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A group call lane's per-connection crypto (ADR 2026-12.fc65, the design pass's R2): the direction keys, the counter-nonce
 * frames and the signed HELLO / WELCOME transcripts. The pinned bytes were computed by an independent HKDF-SHA256 and
 * AES-256-GCM (Python's `cryptography`) from the formulas in [GroupLaneCrypto]'s KDoc.
 */
class GroupLaneCryptoTest {
    private val secret = ByteArray(32) { (0x40 + it).toByte() }
    private val hostNonce = ByteArray(16) { (0x60 + it).toByte() }
    private val memberNonce = ByteArray(16) { (0x70 + it).toByte() }
    private val sid = "sLGys7S1tre4ubq7vL2-vw"

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private class Party(
        val crypto: MessageCrypto,
        val bundle: PublicKeyBundle,
    ) {
        val nodeId: String = NodeId.fromPublicKeyBundle(bundle.encoded)
    }

    private fun party(): Party {
        TinkInit.ensure()
        val hybrid = KeysetHandle.generateNew(KeyTemplates.get(HYBRID_TEMPLATE).toParameters(), RegistryConfiguration.get())
        val sig = KeysetHandle.generateNew(KeyTemplates.get("ED25519_RAW").toParameters(), RegistryConfiguration.get())
        return Party(MessageCrypto(hybrid, sig), PublicKeyBundle.fromPrivate(hybrid, sig))
    }

    @Test
    fun theDirectionKeysAndTheFirstFrameArePinned() {
        val keys = GroupLaneCrypto.keys(secret, hostNonce, memberNonce)
        assertArrayEquals(hex("c5115fc391112b2ee5858f8b3fab4472a6e0945392c9871e4832ccad786c4658"), keys.h2m)
        assertArrayEquals(hex("158707872063656cb4e3d25f9e8a5c1366d3a0edf2078c87be1222682329076f"), keys.m2h)
        // The member's first frame: counter 0 under m2h, AAD the session id.
        val (memberSeal, _) = GroupLaneCrypto.member(keys, sid)
        assertArrayEquals(hex("7ec3fd4bcd07e46e45fcf22b40ef7f0aa6b588d315"), memberSeal.seal("hello".toByteArray()))
        assertEquals("GroupLaneCrypto.Keys", keys.toString())
    }

    @Test
    fun theKeysDifferPerDirectionAndPerNoncePair() {
        val keys = GroupLaneCrypto.keys(secret, hostNonce, memberNonce)
        assertFalse(keys.h2m.contentEquals(keys.m2h))
        val otherMember = GroupLaneCrypto.keys(secret, hostNonce, ByteArray(16) { 1 })
        val otherHost = GroupLaneCrypto.keys(secret, ByteArray(16) { 1 }, memberNonce)
        val swapped = GroupLaneCrypto.keys(secret, memberNonce, hostNonce)
        val otherSecret = GroupLaneCrypto.keys(ByteArray(32) { 9 }, hostNonce, memberNonce)
        for (other in listOf(otherMember, otherHost, swapped, otherSecret)) {
            assertFalse(other.h2m.contentEquals(keys.h2m))
            assertFalse(other.m2h.contentEquals(keys.m2h))
        }
        assertThrows(IllegalArgumentException::class.java) { GroupLaneCrypto.keys(secret.copyOf(31), hostNonce, memberNonce) }
        assertThrows(IllegalArgumentException::class.java) { GroupLaneCrypto.keys(secret, hostNonce.copyOf(15), memberNonce) }
        assertThrows(IllegalArgumentException::class.java) { GroupLaneCrypto.keys(secret, hostNonce, memberNonce.copyOf(17)) }
    }

    @Test
    fun framesOpenInOrderBothWays() {
        val keys = GroupLaneCrypto.keys(secret, hostNonce, memberNonce)
        val (hostSeal, hostOpen) = GroupLaneCrypto.host(keys, sid)
        val (memberSeal, memberOpen) = GroupLaneCrypto.member(keys, sid)
        keys.wipe() // the sealers and openers hold their own copies
        for (i in 0 until 5) {
            assertArrayEquals(byteArrayOf(i.toByte()), hostOpen.open(memberSeal.seal(byteArrayOf(i.toByte()))))
            assertArrayEquals(byteArrayOf((i + 10).toByte()), memberOpen.open(hostSeal.seal(byteArrayOf((i + 10).toByte()))))
        }
    }

    @Test
    fun aReplayedReorderedOrDroppedFrameFailsAndEndsTheDirection() {
        fun pair(): Pair<GroupLaneCrypto.Sealer, GroupLaneCrypto.Opener> {
            val keys = GroupLaneCrypto.keys(secret, hostNonce, memberNonce)
            return GroupLaneCrypto.member(keys, sid).first to GroupLaneCrypto.host(keys, sid).second
        }

        // Replayed: frame 0 again, where frame 1 is due.
        pair().let { (seal, open) ->
            val f0 = seal.seal(byteArrayOf(0))
            assertArrayEquals(byteArrayOf(0), open.open(f0))
            assertNull(open.open(f0))
            assertNull("spent once a frame failed", open.open(seal.seal(byteArrayOf(1))))
        }
        // Reordered: frame 1 before frame 0.
        pair().let { (seal, open) ->
            val f0 = seal.seal(byteArrayOf(0))
            val f1 = seal.seal(byteArrayOf(1))
            assertNull(open.open(f1))
            assertNull(open.open(f0))
        }
        // Dropped: frame 0 never arrives.
        pair().let { (seal, open) ->
            seal.seal(byteArrayOf(0))
            assertNull(open.open(seal.seal(byteArrayOf(1))))
        }
        // The other direction's frame, another session's and a tampered one.
        val keys = GroupLaneCrypto.keys(secret, hostNonce, memberNonce)
        val hostSeal = GroupLaneCrypto.host(keys, sid).first
        assertNull(GroupLaneCrypto.host(keys, sid).second.open(hostSeal.seal(byteArrayOf(0))))
        val memberSeal = GroupLaneCrypto.member(keys, sid).first
        assertNull(GroupLaneCrypto.host(keys, "another-session").second.open(memberSeal.seal(byteArrayOf(0))))
        val sealed = GroupLaneCrypto.member(keys, sid).first.seal(byteArrayOf(0))
        sealed[0] = (sealed[0].toInt() xor 1).toByte()
        assertNull(GroupLaneCrypto.host(keys, sid).second.open(sealed))
        assertNull("shorter than a tag", GroupLaneCrypto.host(keys, sid).second.open(ByteArray(15)))
    }

    @Test
    fun aWipedSealerSealsNothing() {
        val keys = GroupLaneCrypto.keys(secret, hostNonce, memberNonce)
        val (seal, open) = GroupLaneCrypto.host(keys, sid)
        seal.wipe()
        open.wipe()
        assertThrows(IllegalStateException::class.java) { seal.seal(byteArrayOf(0)) }
        assertNull(open.open(ByteArray(32)))
    }

    @Test
    fun theHelloTranscriptIsPinnedAndEveryFactMovesIt() {
        val hello = GroupLaneCrypto.helloTranscript(sid, KID, "pin-host", "pin-member", hostNonce, memberNonce)
        assertArrayEquals(
            hex(
                "6b6e69742f6763616c6c2f76312f6c616e652d68656c6c6f000016734c4779733753317472653475627137764c322d767701020304" +
                    "000870696e2d686f7374000a70696e2d6d656d626572606162636465666768696a6b6c6d6e6f707172737475767778797a7b7c7d7e7f",
            ),
            hello,
        )
        val variants =
            listOf(
                GroupLaneCrypto.welcomeTranscript(sid, KID, "pin-host", "pin-member", hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript("another", KID, "pin-host", "pin-member", hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID + 1, "pin-host", "pin-member", hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID, "pin-member", "pin-host", hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID, "pin-hos", "tpin-member", hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID, "pin-host", "pin-member", memberNonce, hostNonce),
            )
        for (v in variants) assertFalse(v.contentEquals(hello))
        assertThrows(IllegalArgumentException::class.java) {
            GroupLaneCrypto.helloTranscript(sid, KID, "h", "m", hostNonce.copyOf(8), memberNonce)
        }
    }

    @Test
    fun aSignedTranscriptVerifiesOnlyForItsSignerAndItsFacts() {
        val host = party()
        val member = party()
        val mallory = party()
        val hello = GroupLaneCrypto.helloTranscript(sid, KID, host.nodeId, member.nodeId, hostNonce, memberNonce)
        val sig = GroupLaneCrypto.sign(hello, member.crypto::signRaw)
        assertTrue(GroupLaneCrypto.verify(hello, sig, member.bundle, member.nodeId))

        assertFalse("another id's pin", GroupLaneCrypto.verify(hello, sig, member.bundle, mallory.nodeId))
        assertFalse("another key under the id", GroupLaneCrypto.verify(hello, sig, mallory.bundle, member.nodeId))
        assertFalse("nobody pinned", GroupLaneCrypto.verify(hello, sig, null, member.nodeId))
        assertFalse("an empty signature", GroupLaneCrypto.verify(hello, ByteArray(0), member.bundle, member.nodeId))
        // The same signature over any other fact set: another session, kid, pair, nonce pair, or the WELCOME.
        val others =
            listOf(
                GroupLaneCrypto.helloTranscript("another", KID, host.nodeId, member.nodeId, hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID + 1, host.nodeId, member.nodeId, hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID, mallory.nodeId, member.nodeId, hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID, host.nodeId, mallory.nodeId, hostNonce, memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID, host.nodeId, member.nodeId, ByteArray(16), memberNonce),
                GroupLaneCrypto.helloTranscript(sid, KID, host.nodeId, member.nodeId, hostNonce, ByteArray(16)),
                GroupLaneCrypto.welcomeTranscript(sid, KID, host.nodeId, member.nodeId, hostNonce, memberNonce),
            )
        for (t in others) assertFalse(GroupLaneCrypto.verify(t, sig, member.bundle, member.nodeId))

        // The host's WELCOME, under the host's key, and never mistaken for the member's HELLO.
        val welcome = GroupLaneCrypto.welcomeTranscript(sid, KID, host.nodeId, member.nodeId, hostNonce, memberNonce)
        val hostSig = GroupLaneCrypto.sign(welcome, host.crypto::signRaw)
        assertTrue(GroupLaneCrypto.verify(welcome, hostSig, host.bundle, host.nodeId))
        assertFalse(GroupLaneCrypto.verify(hello, hostSig, host.bundle, host.nodeId))
    }

    private companion object {
        const val KID = 0x01020304
        const val HYBRID_TEMPLATE = "DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM_RAW"
    }
}
