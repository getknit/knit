package app.getknit.knit.mesh.crypto.ratchet.set

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * A DM session's 16-byte name (session-set contract §2, §10). Both sides compute it from what they already hold, so it
 * never travels. A session's **id** is always [ofRootTag] of its root's tag (revision 5, iOS's G1), however each side
 * came to hold it: added in the set or migrated from an FSR §7 row (a confirmed initiator's row holds no ephemeral,
 * `RatchetEngine` nulls it at confirmation, so an ephemeral-based id would differ across the pair). Its **alias**, kept
 * beside the id where the ephemeral is known, is [ofEphemeral] of the init's ephemeral: what §3 matches an arriving init
 * by before any key work.
 *
 * Value equality over the bytes; ordered as unsigned bytes, which is §5's "smallest id" and §4's "each by id";
 * [toString] is lowercase hex, the form the trace vectors carry.
 */
class SessionId private constructor(
    private val bytes: ByteArray,
) : Comparable<SessionId> {
    /** A copy of the 16 bytes. */
    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is SessionId && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun compareTo(other: SessionId): Int {
        for (i in 0 until SIZE) {
            val c = (bytes[i].toInt() and BYTE_MASK) - (other.bytes[i].toInt() and BYTE_MASK)
            if (c != 0) return c
        }
        return 0
    }

    override fun toString(): String =
        buildString(SIZE * 2) {
            for (b in bytes) {
                val v = b.toInt() and BYTE_MASK
                append(HEX[v ushr NIBBLE])
                append(HEX[v and NIBBLE_MASK])
            }
        }

    companion object {
        /** Bytes in an id: the first 16 of the SHA-256. */
        const val SIZE = 16

        /** Bytes in an init ephemeral (X25519 public key). */
        const val EPHEMERAL_SIZE = 32

        private const val BYTE_MASK = 0xff
        private const val NIBBLE = 4
        private const val NIBBLE_MASK = 0x0f
        private const val HEX = "0123456789abcdef"

        /** §2's label, 14 ASCII bytes. */
        private val EPHEMERAL_LABEL = "knit/dm/v4/sid".toByteArray(Charsets.US_ASCII)

        /** §10's label, 19 ASCII bytes. */
        private val ROOT_LABEL = "knit/dm/v4/sid-root".toByteArray(Charsets.US_ASCII)

        /** `SHA-256("knit/dm/v4/sid" ‖ eph)[0:16]` (§2). [eph] is the 32-byte init ephemeral; `kct` is not hashed. */
        fun ofEphemeral(eph: ByteArray): SessionId {
            require(eph.size == EPHEMERAL_SIZE) { "init ephemeral is $EPHEMERAL_SIZE bytes, got ${eph.size}" }
            return SessionId(hash(EPHEMERAL_LABEL, eph))
        }

        /**
         * `SHA-256("knit/dm/v4/sid-root" ‖ rootTag)[0:16]` (§10), [tag] as 8 bytes big-endian: `RatchetCrypto.rootTag`'s
         * value. Every migrated session, current or previous root, is named this way.
         */
        fun ofRootTag(tag: Long): SessionId = SessionId(hash(ROOT_LABEL, ByteBuffer.allocate(Long.SIZE_BYTES).putLong(tag).array()))

        /** Wraps 16 bytes already computed (a store row, a trace vector). */
        fun of(bytes: ByteArray): SessionId {
            require(bytes.size == SIZE) { "session id is $SIZE bytes, got ${bytes.size}" }
            return SessionId(bytes.copyOf())
        }

        /** Parses [toString]'s form (either case). */
        fun fromHex(hex: String): SessionId {
            require(hex.length == SIZE * 2) { "session id is ${SIZE * 2} hex digits, got ${hex.length}" }
            return SessionId(ByteArray(SIZE) { i -> hex.substring(i * 2, i * 2 + 2).toInt(radix = 16).toByte() })
        }

        private fun hash(
            label: ByteArray,
            body: ByteArray,
        ): ByteArray {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(label)
            md.update(body)
            return md.digest().copyOf(SIZE)
        }
    }
}
