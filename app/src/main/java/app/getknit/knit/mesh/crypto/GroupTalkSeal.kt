package app.getknit.knit.mesh.crypto

import app.getknit.knit.mesh.protocol.FrameId
import com.google.crypto.tink.subtle.Hkdf
import java.io.ByteArrayOutputStream

/**
 * The payload of a [app.getknit.knit.mesh.protocol.FrameType.GROUP_TALK] frame (experimental, the group mesh call's
 * Phase 1, debug builds only): one walkie chunk sealed under its speaker's talk key, which the speaker's `gcall` beacon
 * handed every member on the group's sender-key ratchet. One frame per chunk for the whole group, so the seal is a
 * symmetric one under a key all members hold, not a ratchet step per member:
 *
 * ```
 * payload = 0x01 · kid (4 bytes, big-endian) · varint b · varint q · AES-256-GCM(key, nonce, plaintext, aad) ‖ tag
 * key     = HKDF-SHA256(ikm = k, salt = UTF-8(sid), info = "knit/gtalk/v1/chunk", 32)
 * nonce   = the first 12 of the frame id's 16 random bytes (FrameId.toBytesOrNull)
 * aad     = MessageCrypto.header(frame id, sender id, sentAt, sid)
 * ```
 *
 * Why this shape:
 *  - **The nonce is the frame id's own randomness** (the crypto and security design passes of 2026-11-25), so every
 *    frame has its own nonce whatever the chunk's numbers do: a speaker's burst numbers restart, a chunk sent twice
 *    under two ids gets two nonces, and 96 random bits under one join's key never meet in practice. A frame id that is
 *    not what [FrameId.new] mints seals and opens nothing.
 *  - **The AAD binds the frame's id, sender, stamp and the session**, all inside the signed envelope too, so a chunk
 *    cannot be lifted into another frame, another speaker's name or another session.
 *  - **`b` and `q` ride in clear** for the call layer's replay floor (`GroupCallManager.admit`), and a reader drops a
 *    chunk whose clear numbers differ from the plaintext's (`GroupCallInbound`); [kid] picks the key.
 *  - **The plaintext is today's `TalkWire` chunk**, unchanged; a group frame never carries a report.
 *
 * Pure: Tink's HKDF and the JDK's AES-GCM ([AesGcm]), no Android, so `GroupTalkSealTest` pins the layout on the JVM.
 * Every failure is null, never a throw, and nothing here names a key in a message.
 */
object GroupTalkSeal {
    const val VERSION = 1
    const val LABEL = "knit/gtalk/v1/chunk"
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val TAG_BYTES = 16
    const val KID_BYTES = 4

    /** The id [beaconAad] binds in place of a frame id. */
    const val BEACON_AAD_ID = "gcall"

    private const val HKDF_MAC = "HMACSHA256"
    private val INFO = LABEL.toByteArray(Charsets.US_ASCII)
    private const val VARINT_BITS = 7
    private const val VARINT_MORE = 0x80
    private const val VARINT_MASK = 0x7F
    private const val VARINT_MAX_BYTES = 5
    private const val BYTE = 0xFF
    private const val BYTE_BITS = 8

    /** The clear half of a payload: the key's id and the chunk's burst and number. */
    class Header(
        val kid: Int,
        val b: Int,
        val q: Int,
        internal val ctFrom: Int,
    )

    /** An opened chunk: its clear numbers and the plaintext. */
    class Opened(
        val kid: Int,
        val b: Int,
        val q: Int,
        val plain: ByteArray,
    )

    /** The chunk key of talk key [k] in session [sid]; the caller zeroes it once used. */
    fun chunkKey(
        k: ByteArray,
        sid: String,
    ): ByteArray = Hkdf.computeHkdf(HKDF_MAC, k, sid.toByteArray(Charsets.UTF_8), INFO, KEY_BYTES)

    /** The nonce frame [frameId] seals under: the first [NONCE_BYTES] of its random bytes, or null for an id [FrameId.new] never minted. */
    fun nonceOf(frameId: String): ByteArray? = FrameId.toBytesOrNull(frameId)?.copyOf(NONCE_BYTES)

    /** The AAD of frame [frameId] from [senderId] stamped [sentAt] in session [sid]. */
    fun aad(
        frameId: String,
        senderId: String,
        sentAt: Long,
        sid: String,
    ): ByteArray = MessageCrypto.header(frameId, senderId, sentAt, sid)

    /**
     * The AAD of a `gcall` beacon's group seal from [senderId] in group [groupId]: domain-separated by an id no chat can
     * carry ([BEACON_AAD_ID], never what [FrameId.new] mints, and `FrameId.admits` refuses it on a `chat`) and stamp 0,
     * binding neither the frame id nor `sentAt`, so the one ciphertext sealed per join rides every re-sent envelope
     * verbatim (the crypto design pass of 2026-11-25). The session is not in it either: a phone that has not joined yet
     * must still open it, and the sealed payload names the session itself.
     */
    fun beaconAad(
        senderId: String,
        groupId: String,
    ): ByteArray = MessageCrypto.header(BEACON_AAD_ID, senderId, 0L, groupId)

    /**
     * [plain] (a `TalkWire` chunk numbered [b], [q]) sealed under talk key [k] ([kid]) of session [sid], as frame
     * [frameId] from [senderId] stamped [sentAt]; null when the id is not canonical, the key is not [KEY_BYTES] or a
     * number is negative.
     */
    @Suppress("LongParameterList") // the layout's fields, each bound somewhere
    fun seal(
        k: ByteArray,
        sid: String,
        frameId: String,
        senderId: String,
        sentAt: Long,
        kid: Int,
        b: Int,
        q: Int,
        plain: ByteArray,
    ): ByteArray? {
        if (k.size != KEY_BYTES || b < 0 || q < 0) return null
        val nonce = nonceOf(frameId) ?: return null
        val key = chunkKey(k, sid)
        val sealed =
            try {
                runCatching { AesGcm.encrypt(key, plain, aad(frameId, senderId, sentAt, sid), nonce).second }.getOrNull()
            } finally {
                key.fill(0)
            }
        val ct = sealed ?: return null
        val out = ByteArrayOutputStream(1 + KID_BYTES + 2 * VARINT_MAX_BYTES + ct.size)
        out.write(VERSION)
        for (i in KID_BYTES - 1 downTo 0) out.write((kid ushr (i * BYTE_BITS)) and BYTE)
        writeVarint(out, b)
        writeVarint(out, q)
        out.write(ct)
        return out.toByteArray()
    }

    /** The clear [Header] of [payload], or null when it is not this layout (or holds less than a tag after it). */
    fun header(payload: ByteArray): Header? {
        if (payload.size < 1 + KID_BYTES || payload[0].toInt() != VERSION) return null
        var kid = 0
        for (i in 1..KID_BYTES) kid = (kid shl BYTE_BITS) or (payload[i].toInt() and BYTE)
        val (b, afterB) = readVarint(payload, 1 + KID_BYTES) ?: return null
        val (q, afterQ) = readVarint(payload, afterB) ?: return null
        if (payload.size - afterQ < TAG_BYTES) return null
        return Header(kid, b, q, afterQ)
    }

    /**
     * [payload] of frame [frameId] from [senderId] stamped [sentAt] opened under talk key [k] of session [sid]; null on
     * any failure — a layout this is not, an id [FrameId.new] never minted, a key of the wrong size, a tag that fails.
     */
    fun open(
        k: ByteArray,
        sid: String,
        frameId: String,
        senderId: String,
        sentAt: Long,
        payload: ByteArray,
    ): Opened? {
        if (k.size != KEY_BYTES) return null
        val header = header(payload) ?: return null
        val nonce = nonceOf(frameId) ?: return null
        val ct = payload.copyOfRange(header.ctFrom, payload.size)
        val key = chunkKey(k, sid)
        val plain =
            try {
                runCatching { AesGcm.decrypt(key, nonce, ct, aad(frameId, senderId, sentAt, sid)) }.getOrNull()
            } finally {
                key.fill(0)
            }
        return plain?.let { Opened(header.kid, header.b, header.q, it) }
    }

    private fun writeVarint(
        out: ByteArrayOutputStream,
        value: Int,
    ) {
        var v = value
        while (v >= VARINT_MORE) {
            out.write((v and VARINT_MASK) or VARINT_MORE)
            v = v ushr VARINT_BITS
        }
        out.write(v)
    }

    // The value and the offset after it, or null for a varint that runs off the end or past an Int.
    private fun readVarint(
        bytes: ByteArray,
        from: Int,
    ): Pair<Int, Int>? {
        var value = 0L
        var at = from
        for (i in 0 until VARINT_MAX_BYTES) {
            if (at >= bytes.size) return null
            val b = bytes[at++].toInt() and BYTE
            value = value or ((b and VARINT_MASK).toLong() shl (VARINT_BITS * i))
            if (b and VARINT_MORE == 0) return value.takeIf { it <= Int.MAX_VALUE }?.let { it.toInt() to at }
        }
        return null
    }
}
