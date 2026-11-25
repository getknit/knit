package app.getknit.knit.mesh.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * A picture's ThumbHash as a message carries it (`th`): the placeholder a receiver draws until the bytes land. On the
 * wire it is one CBOR byte string, forever, in every layout (`MessageContent`, `MessageContentV2` label 21,
 * `ChatContent`).
 *
 * The bytes are the sender's word and nothing more. [ThumbSerializer] wraps whatever byte string arrives, so a
 * malformed thumb never fails the decode of the message around it; the readers that keep one
 * (`MessageContent.normalized`, room delivery) keep it only when `ThumbHash.isWellFormed` says so.
 */
@Serializable(with = ThumbSerializer::class)
class Thumb(
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is Thumb && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "Thumb(${bytes.size} B)"
}

/** [Thumb] as a bare byte string, as `StyleRunsSerializer` carries styles: no map, no inner label. */
object ThumbSerializer : KSerializer<Thumb> {
    private val bytes = ByteArraySerializer()

    override val descriptor: SerialDescriptor = SerialDescriptor("app.getknit.knit.Thumb", bytes.descriptor)

    override fun serialize(
        encoder: Encoder,
        value: Thumb,
    ) = encoder.encodeSerializableValue(bytes, value.bytes)

    override fun deserialize(decoder: Decoder): Thumb = Thumb(decoder.decodeSerializableValue(bytes))
}
