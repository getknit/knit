package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import java.nio.ByteBuffer

/**
 * What a group call's lane carries, sealed, between a member and its host (ADR 2026-12.fc65). Every frame is a type byte
 * and its body; [GroupLaneFrames.decode] takes only a body of the exact shape its type allows and returns null for
 * anything else, so a peer's malformed frame ends that one connection and never throws past it.
 */
sealed interface GroupLaneFrame {
    /** The member's first frame: its node id and its identity signature over the handshake. */
    class Hello(
        val memberId: String,
        val sig: ByteArray,
    ) : GroupLaneFrame

    /** The host's answer: its node id and its identity signature over the handshake. */
    class Welcome(
        val hostId: String,
        val sig: ByteArray,
    ) : GroupLaneFrame

    /** A call frame (`gtalk` or `gcall`), the signed envelope as it is. */
    class Wire(
        val wire: WireEnvelope,
    ) : GroupLaneFrame

    /** A liveness ping, carrying the sender's clock. */
    class Ping(
        val at: Long,
    ) : GroupLaneFrame

    /** The answer to [Ping]: its clock echoed, and the answerer's. */
    class Pong(
        val at: Long,
        val peerAt: Long,
    ) : GroupLaneFrame

    /** Host to member: who is on the lane, and which member bridges which members off it. */
    class Roster(
        val members: List<String>,
        val bridges: Map<String, List<String>>,
    ) : GroupLaneFrame

    /** Member to host: the members off the lane it hears directly over Bluetooth, and its own fitness to bridge. */
    class Hears(
        val heard: List<String>,
        val sco: Boolean,
        val charging: Boolean,
        val batteryLow: Boolean,
    ) : GroupLaneFrame

    /** A clean goodbye before the connection closes. */
    data object Bye : GroupLaneFrame
}

@OptIn(ExperimentalSerializationApi::class)
object GroupLaneFrames {
    /** The largest frame body either end sends or takes: a call frame is a few hundred bytes (#355), a roster under 2 KiB. */
    const val MAX_BODY = 4 * 1024

    /** The most node ids a roster, a bridge's list or a hears report names: more than a call ever holds. */
    const val MAX_IDS = 32

    /** The longest node id taken (a node id is 26 characters). */
    const val MAX_ID_CHARS = 64

    /** The longest identity signature taken. */
    const val MAX_SIG_BYTES = 128

    private const val HELLO: Byte = 1
    private const val WELCOME: Byte = 2
    private const val WIRE: Byte = 3
    private const val PING: Byte = 4
    private const val PONG: Byte = 5
    private const val ROSTER: Byte = 6
    private const val HEARS: Byte = 7
    private const val BYE: Byte = 8

    private const val LONG_BYTES = 8

    @Serializable
    private class Signed(
        val i: String,
        @ByteString val s: ByteArray,
    )

    @Serializable
    private class RosterBody(
        val m: List<String>,
        val b: Map<String, List<String>> = emptyMap(),
    )

    @Serializable
    private class HearsBody(
        val h: List<String>,
        val f: Int = 0,
    )

    private const val SCO = 1
    private const val CHARGING = 2
    private const val LOW = 4

    fun encode(frame: GroupLaneFrame): ByteArray =
        when (frame) {
            is GroupLaneFrame.Hello -> {
                byteArrayOf(HELLO) + cbor(Signed.serializer(), Signed(frame.memberId, frame.sig))
            }

            is GroupLaneFrame.Welcome -> {
                byteArrayOf(WELCOME) + cbor(Signed.serializer(), Signed(frame.hostId, frame.sig))
            }

            is GroupLaneFrame.Wire -> {
                byteArrayOf(WIRE) + WireCodec.encodeWire(frame.wire)
            }

            is GroupLaneFrame.Ping -> {
                ByteBuffer
                    .allocate(1 + LONG_BYTES)
                    .put(PING)
                    .putLong(frame.at)
                    .array()
            }

            is GroupLaneFrame.Pong -> {
                ByteBuffer
                    .allocate(1 + 2 * LONG_BYTES)
                    .put(PONG)
                    .putLong(frame.at)
                    .putLong(frame.peerAt)
                    .array()
            }

            is GroupLaneFrame.Roster -> {
                byteArrayOf(ROSTER) + cbor(RosterBody.serializer(), RosterBody(frame.members, frame.bridges))
            }

            is GroupLaneFrame.Hears -> {
                val flags = (if (frame.sco) SCO else 0) or (if (frame.charging) CHARGING else 0) or (if (frame.batteryLow) LOW else 0)
                byteArrayOf(HEARS) + cbor(HearsBody.serializer(), HearsBody(frame.heard, flags))
            }

            GroupLaneFrame.Bye -> {
                byteArrayOf(BYE)
            }
        }

    /** The frame [plain] holds, or null when it is anything but a well-formed frame of a known type. Never throws. */
    @Suppress("CyclomaticComplexMethod") // a flat dispatch over the frame types, each with its exact shape
    fun decode(plain: ByteArray): GroupLaneFrame? =
        runCatching {
            if (plain.isEmpty() || plain.size - 1 > MAX_BODY) return null
            val body = plain.copyOfRange(1, plain.size)
            when (plain[0]) {
                HELLO -> {
                    signed(body)?.let { GroupLaneFrame.Hello(it.i, it.s) }
                }

                WELCOME -> {
                    signed(body)?.let { GroupLaneFrame.Welcome(it.i, it.s) }
                }

                WIRE -> {
                    WireCodec.decodeWire(body)?.let { GroupLaneFrame.Wire(it) }
                }

                PING -> {
                    if (body.size == LONG_BYTES) GroupLaneFrame.Ping(ByteBuffer.wrap(body).long) else null
                }

                PONG -> {
                    if (body.size == 2 * LONG_BYTES) {
                        ByteBuffer.wrap(body).let { GroupLaneFrame.Pong(it.long, it.long) }
                    } else {
                        null
                    }
                }

                ROSTER -> {
                    val r = WireCodec.cbor.decodeFromByteArray(RosterBody.serializer(), body)
                    val ok =
                        ids(r.m) && r.b.size <= MAX_IDS && r.b.keys.all(::id) && r.b.values.all(::ids)
                    if (ok) GroupLaneFrame.Roster(r.m, r.b) else null
                }

                HEARS -> {
                    val h = WireCodec.cbor.decodeFromByteArray(HearsBody.serializer(), body)
                    if (ids(h.h)) {
                        GroupLaneFrame.Hears(h.h, h.f and SCO != 0, h.f and CHARGING != 0, h.f and LOW != 0)
                    } else {
                        null
                    }
                }

                BYE -> {
                    if (body.isEmpty()) GroupLaneFrame.Bye else null
                }

                else -> {
                    null
                }
            }
        }.getOrNull()

    private fun signed(body: ByteArray): Signed? {
        val s = WireCodec.cbor.decodeFromByteArray(Signed.serializer(), body)
        return s.takeIf { id(it.i) && it.s.size in 1..MAX_SIG_BYTES }
    }

    private fun id(s: String): Boolean = s.length in 1..MAX_ID_CHARS

    private fun ids(list: List<String>): Boolean = list.size <= MAX_IDS && list.all(::id)

    private fun <T> cbor(
        serializer: kotlinx.serialization.KSerializer<T>,
        value: T,
    ): ByteArray = WireCodec.cbor.encodeToByteArray(serializer, value)
}
