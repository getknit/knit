package app.getknit.knit.mesh.crypto

import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.GroupLaneInvite
import app.getknit.knit.mesh.protocol.WireCodec
import com.google.crypto.tink.subtle.Hkdf

/**
 * A group call's lane invite (experimental, ADR 2026-12.fc65): the payload of a [app.getknit.knit.mesh.protocol.FrameType.GROUP_CALL]
 * frame that names its group, carrying a [GroupLaneInvite] sealed under the host's own talk key — the key its HERE beacon
 * handed every member of the session on the group ratchet ([GroupTalkSeal]) — so only members in the session open it, and
 * a new invite costs no group-ratchet step (ry36's epoch and rekey budgets stay the chat's):
 *
 * ```
 * payload = 0x02 · kid (4 bytes, big-endian) · AES-256-GCM(key, nonce, CBOR(GroupLaneInvite), aad) ‖ tag
 * key     = HKDF-SHA256(ikm = k, salt = UTF-8(sid), info = "knit/gcall/v1/lane-invite", 32)
 * nonce   = the first 12 of the frame id's 16 random bytes (FrameId.toBytesOrNull)
 * aad     = MessageCrypto.header(frame id, sender id, sentAt, sid + "|" + group id + "|" + kid as 8 lowercase hex digits)
 * ```
 *
 * Why this shape:
 *  - **The version byte is 0x02**, a CBOR unsigned integer, never the map a beacon's `ChatContent` starts with, so a build
 *    that predates the form fails its `decodeChecked<ChatContent>` and drops the frame before any ratchet peek (counted
 *    `GROUP_CALL_UNOPENED` there, once per invite). A new build branches on it before that decode.
 *  - **Its own label**, so the invite key and a `gtalk` chunk key ([GroupTalkSeal.LABEL]) of one talk key never meet: a
 *    frame id is fresh per frame, and the labels keep it so even if one were reused across the two types.
 *  - **The nonce is the frame id's own randomness**, as a chunk's: every send is a fresh frame id and `sentAt`, never a
 *    verbatim re-send, so a talk key that seals an invite every beacon round never repeats a nonce. A frame id that is not
 *    what [FrameId.new] mints seals and opens nothing.
 *  - **The AAD binds frame, sender, stamp, session, group and kid** (the crypto design pass's NB-2): the group and the
 *    kid ride beside the session after a `|` each, which neither a canonical session id nor a group id carries, so an
 *    invite lifted into another group's `gcall`, another frame, another sender, another session or under another kid
 *    fails its tag. `MessageCrypto.header`'s own layout is unchanged; only its last field is the triple.
 *  - **The kid rides in clear** too, so the receiver picks the sender's key ([header]); the receiver takes an invite
 *    only under the sender's newest key, which the call layer decides.
 *
 * Pure: Tink's HKDF and the JDK's AES-GCM ([AesGcm]), no Android, so `GroupLaneSealTest` pins the layout on the JVM. Every
 * failure is null, never a throw. Every derived key and every plaintext copy here is zeroed before it returns; the
 * decoded invite's `k` is the caller's to zero.
 */
object GroupLaneSeal {
    const val VERSION = 2
    const val LABEL = "knit/gcall/v1/lane-invite"
    const val KEY_BYTES = 32
    const val KID_BYTES = 4
    const val TAG_BYTES = 16

    /** The header's length: the version byte and the kid. */
    const val HEADER_BYTES = 1 + KID_BYTES

    private const val HKDF_MAC = "HMACSHA256"
    private val INFO = LABEL.toByteArray(Charsets.US_ASCII)
    private const val SEPARATOR = '|'
    private const val KID_HEX_CHARS = 2 * KID_BYTES
    private const val BYTE = 0xFF
    private const val BYTE_BITS = 8

    /** The invite key of talk key [k] in session [sid]; the caller zeroes it once used. */
    fun inviteKey(
        k: ByteArray,
        sid: String,
    ): ByteArray = Hkdf.computeHkdf(HKDF_MAC, k, sid.toByteArray(Charsets.UTF_8), INFO, KEY_BYTES)

    /**
     * The AAD of invite frame [frameId] from [senderId] stamped [sentAt] under talk key [kid] in session [sid] of group
     * [groupId], or null when the session or the group could make two different triples read the same (a `|` in either,
     * or an empty one).
     */
    @Suppress("LongParameterList") // the layout's fields, each bound here
    fun aad(
        frameId: String,
        senderId: String,
        sentAt: Long,
        sid: String,
        groupId: String,
        kid: Int,
    ): ByteArray? {
        if (!bindable(sid) || !bindable(groupId)) return null
        val kidHex = Integer.toHexString(kid).padStart(KID_HEX_CHARS, '0')
        return MessageCrypto.header(frameId, senderId, sentAt, "$sid$SEPARATOR$groupId$SEPARATOR$kidHex")
    }

    // A session or group id the AAD can carry unambiguously: non-empty, with no separator in it.
    private fun bindable(id: String): Boolean = id.isNotEmpty() && SEPARATOR !in id

    /** The kid of [payload], or null when it is not this layout or holds less than a tag after its header. */
    fun header(payload: ByteArray): Int? {
        if (payload.size < HEADER_BYTES + TAG_BYTES || payload[0].toInt() != VERSION) return null
        var kid = 0
        for (i in 1..KID_BYTES) kid = (kid shl BYTE_BITS) or (payload[i].toInt() and BYTE)
        return kid
    }

    /** Whether [payload] claims this layout by its first byte alone: where a receiver branches off the beacon's form. */
    fun claims(payload: ByteArray): Boolean = payload.isNotEmpty() && payload[0].toInt() == VERSION

    /**
     * [invite] sealed under talk key [k] ([kid]) of session [sid] on group [groupId], as frame [frameId] from [senderId]
     * stamped [sentAt]; null when the frame id or the session is not canonical, the key is not [KEY_BYTES] or the
     * group cannot be bound ([aad]). The invite is sealed as it is: the caller validates it first.
     */
    @Suppress("LongParameterList") // the layout's fields, each bound somewhere
    fun seal(
        k: ByteArray,
        sid: String,
        groupId: String,
        frameId: String,
        senderId: String,
        sentAt: Long,
        kid: Int,
        invite: GroupLaneInvite,
    ): ByteArray? {
        if (k.size != KEY_BYTES || FrameId.toBytesOrNull(sid) == null) return null
        val nonce = GroupTalkSeal.nonceOf(frameId) ?: return null
        val aad = aad(frameId, senderId, sentAt, sid, groupId, kid) ?: return null
        val plain = runCatching { WireCodec.encodePayload(invite) }.getOrNull() ?: return null
        val key = inviteKey(k, sid)
        val ct =
            try {
                runCatching { AesGcm.encrypt(key, plain, aad, nonce).second }.getOrNull()
            } finally {
                key.fill(0)
                plain.fill(0)
            } ?: return null
        val out = ByteArray(HEADER_BYTES + ct.size)
        out[0] = VERSION.toByte()
        for (i in 0 until KID_BYTES) out[1 + i] = (kid ushr ((KID_BYTES - 1 - i) * BYTE_BITS)).toByte()
        ct.copyInto(out, HEADER_BYTES)
        return out
    }

    /**
     * [payload] of frame [frameId] from [senderId] stamped [sentAt] opened under talk key [k] of session [sid] on group
     * [groupId], decoded; null on any failure — a layout this is not, an id [FrameId.new] never minted, a key of the
     * wrong size, a tag that fails, a plaintext that is not an invite (or whose text is not UTF-8). Not validated: the
     * caller runs [GroupLaneInvite.validated] and zeroes the invite's `k` once used.
     */
    @Suppress("LongParameterList") // the layout's fields, each bound somewhere
    fun open(
        k: ByteArray,
        sid: String,
        groupId: String,
        frameId: String,
        senderId: String,
        sentAt: Long,
        payload: ByteArray,
    ): GroupLaneInvite? {
        if (k.size != KEY_BYTES || FrameId.toBytesOrNull(sid) == null) return null
        val kid = header(payload) ?: return null
        val nonce = GroupTalkSeal.nonceOf(frameId) ?: return null
        val aad = aad(frameId, senderId, sentAt, sid, groupId, kid) ?: return null
        val ct = payload.copyOfRange(HEADER_BYTES, payload.size)
        val key = inviteKey(k, sid)
        val plain =
            try {
                runCatching { AesGcm.decrypt(key, nonce, ct, aad) }.getOrNull()
            } finally {
                key.fill(0)
            } ?: return null
        return try {
            WireCodec.decodeChecked<GroupLaneInvite>(plain)
        } finally {
            plain.fill(0)
        }
    }
}
