package app.getknit.knit.mesh.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * The album a picture was sent in (`al`, ADR 2026-12.tpnz): the pictures one pick sent, each its own message, drawn by the
 * receiver as one grid. On the wire it is one CBOR byte string, forever, in every layout (`MessageContent`,
 * `MessageContentV2` label 23, `ChatContent`), of exactly [WIRE_BYTES] bytes: the album's 4-byte [id], big-endian, then one
 * byte holding [index] in its high nibble and `count - 1` in its low one. Absent on a picture sent alone.
 *
 * The bytes are the sender's word and a drawing hint only, never a trust, routing, custody or download input. [AlbumSerializer]
 * wraps whatever byte string arrives, so a malformed tag never fails the decode of the message around it; [ofWire] is the
 * one reader, and it answers null for anything but a well-formed tag (`MessageContent.normalized` and room delivery then
 * drop it alone). A receiver groups rows by (conversation, sender, [id]), so the id is only ever compared within one
 * sender's own rows: another sender naming the same id draws its own album, never joins this one.
 */
@Serializable(with = AlbumSerializer::class)
class AlbumTag(
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is AlbumTag && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "AlbumTag(${bytes.size} B)"
}

/** [AlbumTag] as a bare byte string, as `ThumbSerializer` carries a thumb: no map, no inner label. */
object AlbumSerializer : KSerializer<AlbumTag> {
    private val bytes = ByteArraySerializer()

    override val descriptor: SerialDescriptor = SerialDescriptor("app.getknit.knit.Album", bytes.descriptor)

    override fun serialize(
        encoder: Encoder,
        value: AlbumTag,
    ) = encoder.encodeSerializableValue(bytes, value.bytes)

    override fun deserialize(decoder: Decoder): AlbumTag = AlbumTag(decoder.decodeSerializableValue(bytes))
}

/**
 * One picture's place in its album: the album's [id], its [index] from 0, and how many pictures the album holds ([count]).
 * The domain form of [AlbumTag]; built only through [of] or [ofWire], so every instance is in range.
 */
@ConsistentCopyVisibility
data class Album private constructor(
    val id: Int,
    val index: Int,
    val count: Int,
) {
    /** This place as its wire tag. */
    fun toWire(): AlbumTag {
        val bytes = ByteArray(WIRE_BYTES)
        for (i in 0 until ID_BYTES) bytes[i] = (id ushr (Byte.SIZE_BITS * (ID_BYTES - 1 - i))).toByte()
        bytes[ID_BYTES] = ((index shl NIBBLE_BITS) or (count - 1)).toByte()
        return AlbumTag(bytes)
    }

    companion object {
        /** The tag's length: a 4-byte id and one packed byte. Any other length is not a tag this build reads. */
        const val WIRE_BYTES = 5

        /** The fewest pictures an album holds: one picture is sent untagged. */
        const val MIN_COUNT = 2

        /** The most pictures one tag can name (a nibble of `count - 1`). What the composer lets a pick hold is [MAX_PICK]. */
        const val MAX_COUNT = 16

        /** The most pictures one pick stages and sends as an album. */
        const val MAX_PICK = 10

        private const val NIBBLE = 0x0F
        private const val NIBBLE_BITS = 4
        private const val BYTE = 0xFF
        private const val ID_BYTES = 4

        /** [id], [index] and [count] as an album place, or null when they are out of range. */
        fun of(
            id: Int,
            index: Int,
            count: Int,
        ): Album? = if (count in MIN_COUNT..MAX_COUNT && index in 0 until count) Album(id, index, count) else null

        /**
         * The place [tag] names, or null for anything but exactly [WIRE_BYTES] bytes naming an index inside a count of at
         * least [MIN_COUNT]. Never throws.
         */
        fun ofWire(tag: AlbumTag?): Album? {
            val b = tag?.bytes?.takeIf { it.size == WIRE_BYTES } ?: return null
            var id = 0
            for (i in 0 until ID_BYTES) id = (id shl Byte.SIZE_BITS) or (b[i].toInt() and BYTE)
            val packed = b[ID_BYTES].toInt() and BYTE
            return of(id, index = packed ushr NIBBLE_BITS, count = (packed and NIBBLE) + 1)
        }
    }
}
