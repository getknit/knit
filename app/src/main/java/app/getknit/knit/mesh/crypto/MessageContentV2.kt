@file:OptIn(ExperimentalSerializationApi::class) // Cbor and @CborLabel are experimental kotlinx APIs

package app.getknit.knit.mesh.crypto

import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.protocol.AlbumTag
import app.getknit.knit.mesh.protocol.BadgeEntry
import app.getknit.knit.mesh.protocol.CanonicalText
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.ProfilePayload
import app.getknit.knit.mesh.protocol.ReactionPayload
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleSpans
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.mesh.protocol.VideoInfo
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.CborLabel
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray

/**
 * The v3 sealed plaintext (crypto scheme v3, ADR 059): the same facts as [MessageContent], laid out for a
 * size-capped radio — integer map keys in place of the named ones, and every id, hash and key as its raw
 * bytes rather than the text the domain carries (a 22-char frame id is 16 bytes, a 26-char node id 16, a
 * 64-hex hash 32). A tick's plaintext drops from 39 B to 21, a twelve-ack batch by 72. The domain object
 * is unchanged: this is a codec, chosen per frame by the peer's capability, and both directions convert.
 *
 * **Discriminated by the envelope**: a v3 [EncEnvelope] carries this schema, a v2 one the named schema. The
 * label-0 version is the compact schema's own version axis (elided while it is the default, so it costs
 * nothing) — kept so the two layers stay independently versioned the way `MessageContent.v` and
 * `EncEnvelope.v` are, and mirrored by [MAX_SUPPORTED] on decode.
 *
 * **Canonical or not at all.** Every raw field round-trips: [encodeOrNull] refuses (returns null, and the
 * caller seals the named v2 form instead) any id, hash or key whose decoded bytes do not re-encode to the
 * exact string — the JDK base64 decoder and `NodeId`'s base32 both discard stray trailing bits, so a
 * pattern match would accept strings that come back different. No shipped build ever minted a
 * non-canonical id for anything that gets acked, reacted to or quoted, so the fallback is hostile-input
 * hygiene rather than a compatibility path, but it is what keeps this codec unable to lose a frame.
 * [MessageContent.gk] is not modelled (the group-key ctls stay v2; label 13 is reserved for a raw-seed form)
 * and refuses the same way, as does [MessageContent.xf] (the direct-transfer ctl stays v2: a rare control frame
 * with nothing to gain from the compact layout), and so do [MessageContent.cl] (the call ctl, for the same reason) and
 * [MessageContent.sc] (the scope config, likewise — and [wireOf] has no label for it, so a compact form would drop it)
 * and [MessageContent.pk] (the presence key, ADR 2026-11.xp6d: a padded fixed-size ctl with no label here either).
 *
 * Nested types are this codec's own rather than the domain's: `Mention`/`ReplyRef`/`ReactionPayload`/
 * `ProfilePayload` are shared with the cleartext `ChatContent`, whose shape is frozen (docs/WIRE_COMPAT.md
 * rule 2). Plain classes, since they hold `ByteArray`s. Pure — JVM-tested in `MessageContentV2Test`.
 */
internal object MessageContentV2 {
    /** The compact schema version this build writes (label 0, elided while default). */
    const val VERSION = 1

    /** The highest compact schema version this build reads; a higher one decodes to null. */
    const val MAX_SUPPORTED = 1

    /** [content] in the compact layout, or null when something in it has no canonical raw form (see the kdoc). */
    fun encodeOrNull(content: MessageContent): ByteArray? {
        if (content.v != MessageContent.VERSION || content.hasNamedOnlyPayload()) return null
        return try {
            compactCbor.encodeToByteArray(wireOf(content))
        } catch (_: NonCanonical) {
            null
        }
    }

    /**
     * The rare control payloads the compact layout does not model: the group key, a transfer, a call, a scope config, a
     * presence key, an app update, a group walkie's talk key.
     */
    private fun MessageContent.hasNamedOnlyPayload(): Boolean =
        gk != null || xf != null || cl != null || sc != null || pk != null || au != null || gt != null

    /** Signals one non-canonical id/hash/key inside [wireOf]: the whole content falls back to the named form. */
    private class NonCanonical : RuntimeException()

    private fun wireOf(content: MessageContent): Wire =
        Wire(
            body = content.body,
            mentions = content.mentions.map { MentionV2(nodeId = nodeIdBytes(it.nodeId), name = it.name) },
            attachmentHash = content.attachmentHash?.let(::hashBytes),
            attachmentMime = content.attachmentMime,
            attachmentKey = content.attachmentKey?.let(::keyBytes),
            attachmentName = content.attachmentName,
            attachmentSize = content.attachmentSize,
            video = content.video?.let { VideoV2(it.durationMs, it.width, it.height, it.poster) },
            replyTo = content.replyTo?.let(::replyRefOf),
            ctl = content.ctl,
            ack = content.ack?.let(::frameIdBytes),
            acks = content.acks?.map(::frameIdBytes),
            rp = content.rp?.let { ReactionV2(messageId = frameIdBytes(it.messageId), emoji = it.emoji) },
            pr =
                content.pr?.let {
                    ProfileV2(
                        name = it.name,
                        status = it.status,
                        avatarHash = it.avatarHash?.let(::hashBytes),
                        version = it.version,
                        openToChat = it.openToChat,
                        loraNode = it.loraNode,
                        loraKey = it.loraKey?.let(::keyBytes),
                        badges = it.badges?.map { badge -> BadgeV2(w = badge.w, r = badge.r) },
                        meshcoreKey = it.meshcoreKey?.let(::keyBytes),
                        meshcoreSig = it.meshcoreSig?.let(::keyBytes),
                        // Written only as true: a false would spend a byte saying what absence already says.
                        contactRequest = it.contactRequest?.takeIf { flag -> flag },
                    )
                },
            st = StyleSpans.pack(content.styles),
            lang = content.lang,
            reads = content.reads,
            rm = content.rm,
            pad = content.pad?.let { ByteArray(it.coerceAtLeast(0)) },
            thumb = content.thumb?.bytes,
            ed = content.ed,
            al = content.al?.bytes,
            ot = content.ot,
        )

    private fun replyRefOf(ref: ReplyRef): ReplyRefV2 =
        ReplyRefV2(
            messageId = frameIdBytes(ref.messageId),
            authorId = nodeIdBytes(ref.authorId),
            author = ref.author,
            snippet = ref.snippet,
            hasAttachment = ref.hasAttachment,
        )

    private fun frameIdBytes(id: String): ByteArray = FrameId.toBytesOrNull(id) ?: throw NonCanonical()

    private fun nodeIdBytes(id: String): ByteArray = NodeId.toBytesOrNull(id) ?: throw NonCanonical()

    private fun hashBytes(hex: String): ByteArray = CanonicalText.hashBytesOrNull(hex) ?: throw NonCanonical()

    private fun keyBytes(key: String): ByteArray = CanonicalText.base64BytesOrNull(key) ?: throw NonCanonical()

    /** The domain [MessageContent] for compact [bytes], or null when malformed or a newer compact schema. */
    fun decode(bytes: ByteArray): MessageContent? =
        runCatching {
            val w = compactCbor.decodeFromByteArray<Wire>(bytes)
            if (w.v > MAX_SUPPORTED) return@runCatching null
            MessageContent(
                body = w.body,
                mentions = w.mentions.map { Mention(nodeId = nodeIdText(it.nodeId), name = it.name) },
                attachmentHash = w.attachmentHash?.let(CanonicalText::hashText),
                attachmentMime = w.attachmentMime,
                attachmentKey = w.attachmentKey?.let(::b64),
                attachmentName = w.attachmentName,
                attachmentSize = w.attachmentSize,
                video = w.video?.let { VideoInfo(it.durationMs, it.width, it.height, it.poster) },
                replyTo =
                    w.replyTo?.let {
                        ReplyRef(
                            messageId = FrameId.fromBytes(it.messageId),
                            authorId = nodeIdText(it.authorId),
                            author = it.author,
                            snippet = it.snippet,
                            hasAttachment = it.hasAttachment,
                        )
                    },
                ctl = w.ctl,
                ack = w.ack?.let(FrameId::fromBytes),
                acks = w.acks?.map(FrameId::fromBytes),
                rp = w.rp?.let { ReactionPayload(messageId = FrameId.fromBytes(it.messageId), emoji = it.emoji) },
                pr =
                    w.pr?.let {
                        ProfilePayload(
                            name = it.name,
                            status = it.status,
                            avatarHash = it.avatarHash?.let(CanonicalText::hashText),
                            version = it.version,
                            openToChat = it.openToChat,
                            loraNode = it.loraNode,
                            loraKey = it.loraKey?.let(::b64),
                            badges = it.badges?.map { badge -> BadgeEntry(w = badge.w, r = badge.r) },
                            meshcoreKey = it.meshcoreKey?.let(::b64),
                            // Any length decodes; `MessageContent.normalized` drops all but 64 bytes beside a key.
                            meshcoreSig = it.meshcoreSig?.let(::b64),
                            contactRequest = it.contactRequest?.takeIf { flag -> flag },
                        )
                    },
                styles = StyleSpans.unpack(w.st),
                lang = w.lang,
                reads = w.reads,
                rm = w.rm,
                pad = w.pad?.size,
                // Any length decodes; `MessageContent.normalized` drops all but a well-formed hash beside an image.
                thumb = w.thumb?.let(::Thumb),
                ed = w.ed,
                // Any length decodes; `MessageContent.normalized` drops all but a well-formed tag beside an image.
                al = w.al?.let(::AlbumTag),
                ot = w.ot,
            )
        }.getOrNull()?.normalized()

    private fun nodeIdText(bytes: ByteArray): String {
        require(bytes.size == NodeId.BYTES) { "a node id is ${NodeId.BYTES} bytes, got ${bytes.size}" }
        return NodeId.fromBytes(bytes)
    }

    /**
     * The top-level layout. Labels are append-only. **12 and 13 stay reserved** for the two additive
     * follow-ons — `12 = pad`, a length-hiding byte string a reader discards, and `13 = gk`, the group-key
     * payload with raw 32-byte seeds (44 B each as base64 today) — both readable by this build already,
     * since `ignoreUnknownKeys` skips a label it does not model: a new label is additive, a new *form* (the
     * group form) is a new envelope version. `14`/`15` are the file attachment's name and byte count (ADR
     * 2026-09.qq2r), which took the next free labels rather than the reserved pair, and `16` a short video's
     * duration, size and poster (ADR 2026-10.hmfe), and `17` the body's styles (ADR 2026-10.p95v): one byte string of
     * the same entries the named layouts carry under `"s"`, absent while there are none. Its type is a byte string
     * forever; a new style rides inside the bytes. `18` and `19` are the body's declared language and the language its
     * author reads (ADR 2026-10.t2h6's 2026-10-29 amendment), each a `LanguageRegistry` index, the named layouts' `"l"`
     * and `"r"`: absent while implied (English, or the same as `18`), and a CBOR uint forever, so a text or out-of-range
     * value fails this decode. Label 12 is spent as reserved (ADR 2026-11.gsqu's Stage 4 review): `MessageContent.pad`,
     * filler a reader discards, that keeps every copy of one sealed profile version one length. `20` is the read mask
     * (`MessageContent.rm`, ADR 2026-11.z6jw) over the receipt's id list as sent: a CBOR integer whose bits at or past the
     * list's end mean nothing, spelt so its width depends on the list's length alone (`ReadMask.encode`) — never confuse it
     * with `19`, the language the author reads. `21` is a picture's ThumbHash (`MessageContent.thumb`, ADR 2026-11.sv25), the
     * named layouts' `"th"`: its raw bytes, absent while there is none, and a byte string forever; any length decodes and
     * [MessageContent.normalized] keeps only a well-formed hash beside an image. `22` is an edit's number
     * (`MessageContent.ed`, ADR 2026-12.awwd), the named layouts' `"ed"`: a CBOR uint, absent on every frame that is not an
     * edit, so those encode byte-identically to before it (two bytes up to the 23rd edit). `23` is a picture's album tag
     * (`MessageContent.al`, ADR 2026-12.tpnz), the named layouts' `"al"`: its five raw bytes, absent on a picture sent alone,
     * and a byte string forever; any length decodes and [MessageContent.normalized] keeps only a well-formed tag beside an
     * image. `24` is a re-sent copy's original time (`MessageContent.ot`, the session-set contract §6, revisions 69 and
     * 80): a CBOR unsigned integer in ms, absent unless set, and the last label of the layout. Never recycle a label.
     * The nested layouts are append-only too: `ProfileV2`'s label 5 is the open-to-chat flag (defaulted, so
     * elided while off — a profile without it decodes as before), label 6 the bound LoRa board's node
     * number (nullable, elided while unbound) and label 7 that board's signing key (32 raw bytes here, base64
     * on the public layouts; nullable, elided unless the board signs). Label 8 is the supporter badges
     * (docs/SUPPORTER_BADGE.md): sealed-only, so it has no public twin, and each entry is `{1: wrapper, 2: r}`.
     * Label 9 is the MeshCore board's public key (ADR 2026-11.gsqu, Stage 4): sealed-only too, 32 raw bytes here and
     * canonical base64 on `ProfilePayload`, nullable and elided while unclaimed. Its length and point are the receiver's
     * check (`MeshcoreKey`), never this codec's: a key of the wrong shape decodes and is dropped there, field alone.
     * Label 10 is that board's signature over the bind (ADR 2026-11.gsqu, Stage 5d, `MeshcoreBind`): sealed-only, 64 raw
     * bytes here and canonical base64 on `ProfilePayload`, nullable and elided while unclaimed. One that is not exactly 64
     * bytes, or rides beside no key, is dropped alone by [MessageContent.normalized], which both decoders apply.
     * Label 11 is the contact-request mark (ADR 2026-11.sc3w, `ProfilePayload.contactRequest`): sealed-only, a CBOR
     * boolean written only as `true` on an intro its sender's user asked for (a link imported, a code scanned), elided
     * otherwise, so every other profile's bytes are unchanged; `false` and absent read alike.
     */
    @Serializable
    @Suppress("MagicNumber") // the CBOR labels are the layout itself, pinned by GoldenVectorTest
    private class Wire(
        @CborLabel(0)
        val v: Int = VERSION,
        @CborLabel(1)
        val body: String = "",
        @CborLabel(2)
        val mentions: List<MentionV2> = emptyList(),
        @CborLabel(3)
        val attachmentHash: ByteArray? = null,
        @CborLabel(4)
        val attachmentMime: String? = null,
        @CborLabel(5)
        val attachmentKey: ByteArray? = null,
        @CborLabel(6)
        val replyTo: ReplyRefV2? = null,
        @CborLabel(7)
        val ctl: Int? = null,
        @CborLabel(8)
        val ack: ByteArray? = null,
        @CborLabel(9)
        val acks: List<ByteArray>? = null,
        @CborLabel(10)
        val rp: ReactionV2? = null,
        @CborLabel(11)
        val pr: ProfileV2? = null,
        @CborLabel(12)
        val pad: ByteArray? = null,
        @CborLabel(14)
        val attachmentName: String? = null,
        @CborLabel(15)
        val attachmentSize: Long? = null,
        @CborLabel(16)
        val video: VideoV2? = null,
        @CborLabel(17)
        val st: ByteArray? = null,
        @CborLabel(18)
        val lang: Int? = null,
        @CborLabel(19)
        val reads: Int? = null,
        @CborLabel(20)
        val rm: Long? = null,
        @CborLabel(21)
        val thumb: ByteArray? = null,
        @CborLabel(22)
        val ed: Long? = null,
        @CborLabel(23)
        val al: ByteArray? = null,
        @CborLabel(24)
        val ot: Long? = null,
    )

    /** [VideoInfo] (label 16, ADR 2026-10.hmfe): its own layout, like every nested type here. */
    @Serializable
    @Suppress("MagicNumber") // the CBOR labels are the layout itself, pinned by GoldenVectorTest
    private class VideoV2(
        @CborLabel(1)
        val durationMs: Long,
        @CborLabel(2)
        val width: Int,
        @CborLabel(3)
        val height: Int,
        @CborLabel(4)
        val poster: ByteArray,
    )

    @Serializable
    @Suppress("MagicNumber") // the CBOR labels are the layout itself, pinned by GoldenVectorTest
    private class MentionV2(
        @CborLabel(1)
        val nodeId: ByteArray,
        @CborLabel(2)
        val name: String,
    )

    @Serializable
    @Suppress("MagicNumber") // the CBOR labels are the layout itself, pinned by GoldenVectorTest
    private class ReplyRefV2(
        @CborLabel(1)
        val messageId: ByteArray,
        @CborLabel(2)
        val authorId: ByteArray,
        @CborLabel(3)
        val author: String,
        @CborLabel(4)
        val snippet: String,
        @CborLabel(5)
        val hasAttachment: Boolean = false,
    )

    @Serializable
    @Suppress("MagicNumber") // the CBOR labels are the layout itself, pinned by GoldenVectorTest
    private class ReactionV2(
        @CborLabel(1)
        val messageId: ByteArray,
        @CborLabel(2)
        val emoji: String? = null,
    )

    @Serializable
    @Suppress("MagicNumber") // the CBOR labels are the layout itself, pinned by GoldenVectorTest
    private class ProfileV2(
        @CborLabel(1)
        val name: String,
        @CborLabel(2)
        val status: String,
        @CborLabel(3)
        val avatarHash: ByteArray? = null,
        @CborLabel(4)
        val version: Long = 0L,
        @CborLabel(5)
        val openToChat: Boolean = false,
        @CborLabel(6)
        val loraNode: Long? = null,
        @CborLabel(7)
        val loraKey: ByteArray? = null,
        @CborLabel(8)
        val badges: List<BadgeV2>? = null,
        @CborLabel(9)
        val meshcoreKey: ByteArray? = null,
        @CborLabel(10)
        val meshcoreSig: ByteArray? = null,
        @CborLabel(11)
        val contactRequest: Boolean? = null,
    ) {
        /** Names neither the key nor the signature (security N4): a decode failure's message never carries them. */
        override fun toString(): String =
            "ProfileV2(v=$version, meshcoreKey=${meshcoreKey != null}, meshcoreSig=${meshcoreSig != null}, contactRequest=$contactRequest)"
    }

    @Serializable
    @Suppress("MagicNumber") // the CBOR labels are the layout itself, pinned by GoldenVectorTest
    private class BadgeV2(
        @CborLabel(1)
        val w: ByteArray,
        @CborLabel(2)
        val r: ByteArray,
    )
}

/** What a DM-form seal site hands the ratchet: the plaintext bytes and the scheme they are laid out for. */
internal class SealBytes(
    val plaintext: ByteArray,
    val scheme: Int,
) {
    operator fun component1(): ByteArray = plaintext

    operator fun component2(): Int = scheme
}

/**
 * The bytes to seal this content under toward a peer, and the scheme: the compact v3 layout when the peer
 * reads it ([v3]) and the content has a canonical compact form, else the named layout under v2. A seal
 * site never picks v3 except through this, so a content the compact codec refuses can only ever fall
 * back — never be lost.
 */
internal fun MessageContent.sealBytes(v3: Boolean): SealBytes {
    if (v3) MessageContentV2.encodeOrNull(this)?.let { return SealBytes(it, EncEnvelope.VERSION_DM_V3) }
    return SealBytes(encode(), EncEnvelope.VERSION_RATCHET)
}
