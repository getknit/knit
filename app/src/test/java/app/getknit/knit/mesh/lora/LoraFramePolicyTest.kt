package app.getknit.knit.mesh.lora

import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.PqInit
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoraFramePolicyTest {
    private fun env(
        type: String,
        recipientId: String? = null,
        group: GroupInfo? = null,
        sentAt: Long = 0L,
        payload: ByteArray = ByteArray(0),
    ) = RelayEnvelope(
        type = type,
        id = "id",
        senderId = "alice",
        sentAt = sentAt,
        recipientId = recipientId,
        group = group,
        payload = payload,
    )

    private fun fanout(env: RelayEnvelope) = LoraFramePolicy.eligible(env)

    /**
     * The admit rule (ADR 2026-10.rp3s): the board airs only what this phone's user wrote. One predicate, so the deferred
     * "Forward over LoRa" is one clause in one place; and nothing is ours before our own id is known.
     */
    @Test
    fun onlyOurOwnFramesAirAndNothingBeforeOurIdIsKnown() {
        assertTrue(LoraFramePolicy.airs("alice", selfId = "alice"))
        assertFalse("a pocket-mate's frame never airs", LoraFramePolicy.airs("bob", selfId = "alice"))
        assertFalse("nothing is ours before our id is read", LoraFramePolicy.airs("alice", selfId = null))
    }

    @Test
    fun aBroadcastRoomChatFansOutButItsReactionAndAProfileDoNot() {
        assertTrue(fanout(env(FrameType.CHAT)))
        // ADR 2026-10.rp3s: a room reaction is never worth the air, and no key bootstrap rides this plane.
        assertFalse("a room reaction never airs", fanout(env(FrameType.REACTION)))
        assertFalse("a profile never airs", fanout(env(FrameType.PROFILE)))
        assertTrue(LoraFramePolicy.isBroadcastRoomChat(env(FrameType.CHAT)))
        assertFalse(LoraFramePolicy.isBroadcastRoomChat(env(FrameType.CHAT, recipientId = "bob")))
    }

    @Test
    fun neitherDmFormNorGroupFormChatFansOut() {
        // ADR 2026-10.x9fa: our DMs ride compact, offered beside the signed copy; no DM-form mesh frame airs, whatever
        // it really is (a DM, or a sealed receipt/reaction/ctl riding as one).
        assertFalse("a DM-form chat never rides the fan-out", fanout(env(FrameType.CHAT, recipientId = "bob")))
        assertTrue(LoraFramePolicy.isDmForm(env(FrameType.CHAT, recipientId = "bob")))
        assertFalse(LoraFramePolicy.isDmForm(env(FrameType.CHAT)))
        assertFalse(
            "a group chat is not carried — the plane has no group conversation",
            fanout(env(FrameType.CHAT, group = GroupInfo(id = "g-x", members = listOf("alice", "bob"), createdBy = "alice"))),
        )
        assertFalse(
            "a group reaction is private",
            fanout(env(FrameType.REACTION, group = GroupInfo(id = "g-x", members = listOf("alice", "bob"), createdBy = "alice"))),
        )
    }

    @Test
    fun noPostQuantumFrameEverAirs() {
        // ADR 2026-11.d97g (the pqxdh contract §5): LoRa refuses a `pqkeys` frame and a v4 DM. The policy is an allow-list
        // of one shape, so both fall out of it, ours included; this pins that they do.
        assertFalse("a pqkeys frame never airs", fanout(env(FrameType.PQKEYS)))
        val v4 =
            EncEnvelope(
                v = EncEnvelope.VERSION_DM_PQ,
                nonce = ByteArray(0),
                ct = byteArrayOf(1),
                keys = emptyList(),
                r =
                    RatchetHeader(
                        se = 1,
                        ek = ByteArray(32),
                        pe = 0,
                        n = 0,
                        init = RatchetInit(ByteArray(32), pkid = 1, at = 1L, pq = PqInit(kpkid = 1, kct = ByteArray(1568))),
                    ),
            )
        val dm = env(FrameType.CHAT, recipientId = "bob", payload = WireCodec.encodePayload(ChatContent(enc = v4)))
        assertFalse("a v4 DM never rides the fan-out", fanout(dm))
        assertTrue(LoraFramePolicy.isDmForm(dm))
    }

    @Test
    fun typingGroupMetaRequestsAndReceiptsNeverRide() {
        assertFalse(fanout(env(FrameType.TYPING)))
        assertFalse(fanout(env(FrameType.GROUP_UPDATE)))
        assertFalse(fanout(env(FrameType.GROUP_LEAVE)))
        assertFalse(fanout(env(FrameType.KEY_REQ)))
        assertFalse(fanout(env(FrameType.BLOB_REQ)))
        // The room ✓✓ (a cleartext receipt) left with the targeted path (ADR 2026-10.rp3s).
        assertFalse(fanout(env(FrameType.RECEIPT, recipientId = "bob")))
    }

    @Test
    fun aChatOlderThanTheWindowIsNotFreshButAProfileStampNeverAges() {
        assertTrue(LoraFramePolicy.isFresh(env(FrameType.CHAT, sentAt = 0L), now = LoraFramePolicy.FRESH_MS))
        assertFalse(LoraFramePolicy.isFresh(env(FrameType.CHAT, sentAt = 0L), now = LoraFramePolicy.FRESH_MS + 1))
        assertTrue(LoraFramePolicy.isFresh(env(FrameType.PROFILE, sentAt = 0L), now = Long.MAX_VALUE / 2))
    }
}
