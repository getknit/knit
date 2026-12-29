@file:OptIn(ExperimentalSerializationApi::class) // @ByteString on the styles field is an experimental kotlinx API

package app.getknit.knit.mesh.crypto

import app.getknit.knit.data.image.ThumbHash
import app.getknit.knit.data.message.MentionStore
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.message.StyleStore
import app.getknit.knit.data.message.album
import app.getknit.knit.data.message.replyRef
import app.getknit.knit.data.message.videoInfo
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.AlbumTag
import app.getknit.knit.mesh.protocol.AppUpdatePayload
import app.getknit.knit.mesh.protocol.AttachmentName
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.mesh.protocol.DeclaredLangs
import app.getknit.knit.mesh.protocol.GroupKeyPayload
import app.getknit.knit.mesh.protocol.GroupTalkKeyPayload
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.PresenceKeyPayload
import app.getknit.knit.mesh.protocol.ProfilePayload
import app.getknit.knit.mesh.protocol.ReactionPayload
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.ScopeConfigPayload
import app.getknit.knit.mesh.protocol.StyleRunsSerializer
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.mesh.protocol.TransferPayload
import app.getknit.knit.mesh.protocol.VideoInfo
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * The plaintext payload of an encrypted DM/group message — everything that must stay private. It is
 * CBOR-serialized and AES-256-GCM-encrypted into [app.getknit.knit.mesh.protocol.EncEnvelope.ct]; the
 * cleartext [app.getknit.knit.mesh.protocol.RelayEnvelope] only keeps the routing metadata (id, sender,
 * recipientId/group) that relays need.
 *
 * [v] versions the *decrypted plaintext schema* — deliberately independent of
 * [app.getknit.knit.mesh.protocol.EncEnvelope.v] (the crypto scheme), so the two layers move
 * separately. It rides inside the authenticated ciphertext (it isn't on the wire). An unsupported
 * version is dropped on delivery (see `MeshManager.decrypt`).
 *
 * [attachmentKey] is the base64 AES key for the (separately encrypted, content-addressed by ciphertext
 * hash) image blob referenced by [attachmentHash]; null for text-only messages.
 *
 * Note [v] is elided on the wire while it equals [VERSION] (`encodeDefaults = false`), so it cannot
 * discriminate a second layout. The compact layout crypto scheme v3 carries — the same facts with integer
 * keys and raw ids, [MessageContentV2] — is therefore discriminated by `EncEnvelope.v` and keeps a
 * reserved label-0 version of its own; this class stays the domain object both layouts convert to.
 */
@Serializable
data class MessageContent(
    val v: Int = VERSION,
    val body: String,
    val mentions: List<Mention> = emptyList(),
    val attachmentHash: String? = null,
    val attachmentMime: String? = null,
    val attachmentKey: String? = null,
    // An arbitrary-file attachment's own name and byte count (additive; ADR 2026-09.qq2r). Both null for an image
    // or a voice note, whose bubbles describe themselves. Sealed rather than cleartext for ADR 035's
    // reason — a name is a far louder signal to a blind carrier than the mime that decision removed — and
    // spent as wire at all only because a name is the one thing about a file that is NOT a function of
    // bytes both ends hold, so `docs/WIRE_COMPAT.md`'s derive-don't-carry rule cannot reach it.
    //
    // [attachmentName] is normalized through [app.getknit.knit.mesh.protocol.AttachmentName] on decode, and
    // [attachmentSize] is a label the bubble draws before the bytes arrive — never an allocation bound
    // (docs/SPOOL_PROTOCOL.md C-4.5-8). Once the blob lands its stored length is the authority.
    val attachmentName: String? = null,
    val attachmentSize: Long? = null,
    // A short video's duration, upright size and poster (additive; ADR 2026-10.hmfe): what its bubble draws
    // before the bytes land, sealed like the name for the same reason. Labels only; the bytes are the authority.
    val video: VideoInfo? = null,
    // Quoted-reply reference for an encrypted DM/group, carried here (inside the ciphertext) so the
    // quoted author + snippet stay private — never on the cleartext [ChatContent.replyTo] for these.
    // Relies, like every field here, on cryptoCbor's `encodeDefaults = false` to stay off the wire when
    // null; do not enable encodeDefaults or every DM frame inflates with an empty reply.
    val replyTo: ReplyRef? = null,
    // Control marker for ratchet session management and sealed metadata (additive;
    // [CTL_SESSION_RESET], [CTL_GROUP_KEY], [CTL_GROUP_KEY_REQ], [CTL_GROUP_KEY_ACK], [CTL_RECEIPT],
    // [CTL_REACTION], [CTL_SCOPE_CONFIG], [CTL_PROFILE], [CTL_TRANSFER], [CTL_CALL], [CTL_PRESENCE_KEY], [CTL_APP_UPDATE],
    // [CTL_GROUP_TALK_KEY]). A non-null value
    // means this frame is machinery, not conversation: it is never persisted as a message, never
    // acked-as-a-message, and notifies only as a reaction to a message we wrote, post-commit (ADR
    // 2026-10.59fu) — see docs/FORWARD_SECRECY_RATCHET.md §7. Inside the ciphertext deliberately: a relay cannot
    // distinguish machinery from an ordinary DM. An unknown value is consumed as a silent no-op,
    // which is what lets new ctl values ship additively.
    val ctl: Int? = null,
    // Group-key payload for the CTL_GROUP_KEY* values (additive; docs/GROUP_FORWARD_SECRECY.md §3).
    val gk: GroupKeyPayload? = null,
    // Acked frame id for [CTL_RECEIPT] (additive; docs/ENCRYPTED_RECEIPTS_REACTIONS.md).
    val ack: String? = null,
    // Reaction payload for [CTL_REACTION] (additive; docs/ENCRYPTED_RECEIPTS_REACTIONS.md).
    val rp: ReactionPayload? = null,
    // Profile payload for [CTL_PROFILE] (additive; docs/SEALED_PROFILE_UPDATES.md).
    val pr: ProfilePayload? = null,
    // Batched acked frame ids for [CTL_RECEIPT] (additive; docs/ENCRYPTED_RECEIPTS_REACTIONS.md §2).
    // Single-ack ticks keep [ack]; a batch is one custody-escalated group tick covering every id.
    val acks: List<String>? = null,
    // Direct-transfer signaling for [CTL_TRANSFER] (additive): the offer, answer and one-shot Wi-Fi Direct
    // credentials of a file transfer whose bytes never ride the mesh.
    val xf: TransferPayload? = null,
    // Voice-call signaling for [CTL_CALL] (additive; experimental, docs/VOICE_CALLS.md §3): the offer, answer,
    // late candidates and hang-up of a 1:1 call whose media never rides the mesh.
    val cl: CallPayload? = null,
    // A scope's relays and bounds for [CTL_SCOPE_CONFIG] (additive; docs/SPOOL_PROTOCOL.md §5). Named layout only:
    // the compact v3 codec refuses it, as it does `gk`, `xf` and `cl`.
    val sc: ScopeConfigPayload? = null,
    // One or two presence keys for [CTL_PRESENCE_KEY] (additive; ADR 2026-11.xp6d). Named layout only, like `sc`: the
    // compact v3 codec refuses it and the compact LoRa door never admits it.
    val pk: PresenceKeyPayload? = null,
    // This app's own build, or the ask for it, for [CTL_APP_UPDATE] (additive; ADR 2026-11.29m7). Named layout only,
    // like `pk`: the compact v3 codec refuses it.
    val au: AppUpdatePayload? = null,
    // A group walkie speaker's talk key for [CTL_GROUP_TALK_KEY] (additive; experimental, the group mesh call's Phase 1).
    // Named layout only, like `au`: the compact v3 codec refuses it. Acted on inside a `gcall` beacon alone.
    val gt: GroupTalkKeyPayload? = null,
    // The body's formatting as ranges (additive; ADR 2026-10.p95v): one CBOR byte string under "s", absent while
    // empty, so an unformatted message seals to the bytes it did before styles existed. Conversational: mapped by
    // [sealedContent], never set on a ctl. Label 17 in the compact layout ([MessageContentV2]). Normalised against
    // the clamped body on delivery (`InboundPipeline.deliverChat`), never trusted as sent.
    @SerialName("s")
    @ByteString
    @Serializable(with = StyleRunsSerializer::class)
    val styles: List<StyleSpan> = emptyList(),
    // The language the body was typed in and the one its author reads (additive; ADR 2026-10.t2h6's 2026-10-29 amendment), each
    // a [app.getknit.knit.mesh.protocol.LanguageRegistry] index under "l" / "r", labels 18 / 19 in the compact layout.
    // Absent for English or unknown ("l") and for "the same as l" ("r"), so an English message by an English reader
    // seals to the bytes it did before they existed. Conversational: mapped by [sealedContent] (through
    // `DeclaredLangs.of`, so the implied case costs nothing even off an unnormalised row), never set on a ctl, and read
    // only off the plaintext (`InboundPipeline.plaintextContent`), never the shell. A CBOR uint forever: a text or
    // out-of-range value fails this whole content's decode (`DECRYPT_FAILED`, the sender's one message), and an index
    // this phone does not know, or a negative one, reads as nothing (`DeclaredLangs.fromWire`). The sender's claim: a label for
    // translation and the composer's hint, never a moderation, trust, routing or crypto input.
    @SerialName("l")
    val lang: Int? = null,
    @SerialName("r")
    val reads: Int? = null,
    // The read mask (additive; ADR 2026-11.z6jw): bit i says the sender has also *read* the i-th id of the list this frame
    // acks, exactly as sent and before any dedupe — `listOfNotNull(ack) + acks` on a [CTL_RECEIPT], [acks] alone on a
    // plain sealed DM carrying inline acks (ADR 054; a plain DM never sets [ack], and a sender must not). Bits at or past
    // the list's size are ignored, which is what lets a sender pick a spelling whose width depends on the list's length
    // alone ([ReadMask.encode]: one byte up to four ids, then a set bit past the list), so neither whether anything was
    // read nor which ids were changes the frame's length. A frame with any bit set holds at most 64 ids. Machinery: never
    // mapped by [sealedContent], never set on anything but a receipt or inline acks, and absent toward an author whose
    // pinned profile lacks `Protocol.CAP_READ_RECEIPTS` (the frame is then byte-identical to one built before the field).
    // Toward one that has it, every receipt and every inline-ack DM carries it. Label 20 in the compact layout. A build that
    // predates it ignores the key and applies the ids as a plain ✓✓, which a read implies.
    val rm: Long? = null,
    // Filler that means nothing, as a byte count (additive; ADR 2026-11.gsqu's Stage 4 review): one CBOR byte string of
    // that many zero bytes under "p", label 12 in the compact layout (the label `MessageContentV2` reserved for exactly
    // this). A sender sizes it so every copy of one sealed profile version is one length whether or not it carries the
    // MeshCore key (`MeshcoreProfilePad`); a reader discards it. Absent while null, so nothing unpadded moved a byte.
    @SerialName("p")
    @ByteString
    @Serializable(with = PadSerializer::class)
    val pad: Int? = null,
    // A picture's ThumbHash (additive; ADR 2026-11.sv25): one CBOR byte string under "th", label 21 in the compact
    // layout, absent while null, so a message without one seals to the bytes it did before the field. A byte string
    // forever: a wrong-typed "th" fails this whole content's decode, as "s" does. Any length decodes ([Thumb] wraps
    // what came); [normalized] keeps it only when it is a well-formed hash beside an image attachment. Conversational:
    // mapped by [sealedContent] (from the caller, the row holds none), never set on a ctl. Read only off the plaintext,
    // never a sealed frame's shell. A placeholder the receiver draws, the sender's word: never a trust, routing or
    // download input.
    @SerialName("th")
    @ByteString
    val thumb: Thumb? = null,
    // The author's edit number for the message [replyTo] names (additive; ADR 2026-12.awwd): set, this frame is an edit
    // that replaces that message's words in place, counted from 1. A CBOR uint under "ed", label 22 in the compact layout,
    // absent while null, so a message that is not an edit seals to the bytes it did before the field. Read only off the
    // plaintext of a frame whose [ctl] is null (`InboundPipeline`'s edit doors), never the cleartext shell. Built only by
    // `MeshManager.sendEdit` and its re-send, never by [sealedContent]: an edited row re-sent under its own id is an
    // ordinary message carrying its current words. A build that predates it ignores the key and stores the frame as an
    // ordinary reply to the message it corrects. Decoded wide (a `Long`): kotlinx CBOR narrows a uint past `Int.MAX_VALUE`
    // into an `Int` silently, so a fork's `2^32 + 3` would read as edit 3 here and as itself on another port; read whole,
    // it is out of range on both and refused (`InboundPipeline.planEdit`).
    val ed: Long? = null,
    // The album this picture was sent in (additive; ADR 2026-12.tpnz): one CBOR byte string of exactly five bytes under
    // "al", label 23 in the compact layout, absent while null, so a picture sent alone, and every other message, seals to
    // the bytes it did before the field. A byte string forever: a wrong-typed "al" fails this whole content's decode, as
    // "th" does. Any length decodes ([AlbumTag] wraps what came); [normalized] keeps it only when it is a well-formed tag
    // ([Album.ofWire]) beside an image attachment. Conversational: mapped by [sealedContent] from the row, never set on a
    // ctl. Read only off the plaintext, never a sealed frame's shell. A drawing hint, the sender's word: never a trust,
    // routing, custody or download input. A build that predates it ignores the key and draws the picture alone.
    @SerialName("al")
    @ByteString
    val al: AlbumTag? = null,
    // When the message was written, in ms on its sender's clock, on a copy that goes out later than that (additive; the
    // session-set contract §6, revisions 68, 69 and 80): label 24 in the compact layout, absent unless set, so every
    // other frame seals to the bytes it did before the field. Set only by the one re-send helper (`ResendStamp`), never
    // by [sealedContent] and never on a ctl. The frame's own `sentAt` is then the time of that copy, which carriers,
    // custody and the ratchet read. A receiver reads it only for a DM to itself in its one-to-one thread with the sender
    // (`InboundPipeline.filedAt`), clamped to at most the frame's `sentAt` plus `Protocol.MAX_FUTURE_SKEW_MS`, and files
    // the row and its notification by it; anywhere else it is ignored. A negative value reads as absent. A CBOR integer
    // forever: another type fails this whole content's decode, as a wrong-typed "l" does.
    @SerialName("ot")
    val ot: Long? = null,
) {
    @OptIn(ExperimentalSerializationApi::class)
    fun encode(): ByteArray = cryptoCbor.encodeToByteArray(this)

    /** Whether this build understands this content schema version. */
    fun isSupported(): Boolean = v <= MAX_SUPPORTED

    /**
     * This content with every open sender-supplied string brought inside its own rules — [attachmentName], the transfer
     * offer's `xf.name` and the sealed profile's `meshcoreSig` ([strictMeshcoreSig]) — and its [thumb] dropped unless it is
     * one a picture's bubble can draw ([admittedThumb]), and its [al] dropped unless it is a well-formed album tag beside a
     * picture ([admittedAlbum]). Applied by **both** decoders ([decode] and
     * [MessageContentV2.decode]) so the repair happens once, at the boundary, and no call site downstream has to remember it.
     */
    internal fun normalized(): MessageContent {
        val name = attachmentName?.let(AttachmentName::sanitize)
        val transfer = xf?.let { it.copy(name = AttachmentName.sanitize(it.name)) }
        val profile = pr?.let(::strictMeshcoreSig)
        val kept = admittedThumb(thumb, attachmentHash, attachmentMime)
        val album = admittedAlbum(al, attachmentHash, attachmentMime)
        val repaired = copy(attachmentName = name, xf = transfer, pr = profile, thumb = kept, al = album)
        return if (repaired == this) this else repaired
    }

    /**
     * [profile] with its `meshcoreSig` dropped, alone, unless it is the canonical base64 of exactly
     * [MeshcoreBind.SIG_BYTES] bytes beside a key (ADR 2026-11.gsqu, Stage 5d, security N5): a strict decoder on both
     * layouts, never a throw and never the profile. Whether it verifies is the receiver's question (`InboundPipeline`).
     */
    private fun strictMeshcoreSig(profile: ProfilePayload): ProfilePayload {
        val sig = profile.meshcoreSig ?: return profile
        return if (profile.meshcoreKey != null && MeshcoreBind.sigBytesOrNull(sig) != null) profile else profile.copy(meshcoreSig = null)
    }

    companion object {
        /** Current plaintext-content schema version this build originates. */
        const val VERSION = 1

        /** Highest content schema version this build can read; a higher [v] is dropped on delivery. */
        const val MAX_SUPPORTED = 1

        /** [ctl]: this frame requests a ratchet session reset (carries a fresh init; not a message). */
        const val CTL_SESSION_RESET = 1

        /** [ctl]: [gk] distributes one or more group send-epoch seeds (docs/GROUP_FORWARD_SECRECY.md §3). */
        const val CTL_GROUP_KEY = 2

        /** [ctl]: [gk] asks the recipient to re-send its current seeds for [GroupKeyPayload.groupId]. */
        const val CTL_GROUP_KEY_REQ = 3

        /** [ctl]: [gk] acknowledges adopting the sender's seed ([GroupKeyPayload.ackEpoch]) — stops re-sends. */
        const val CTL_GROUP_KEY_ACK = 4

        /**
         * [ctl]: [ack] is a sealed delivery receipt for the named frame — the encrypted replacement
         * for the cleartext receipt frame. Flips the sender's tick only; deliberately does NOT
         * vaccine-purge custody (a carrier can't read it, so nobody purges — the delivered DM ages
         * out on the custody TTL uniformly; docs/ENCRYPTED_RECEIPTS_REACTIONS.md).
         */
        const val CTL_RECEIPT = 5

        /** [ctl]: [rp] is a sealed reaction (or retraction) — DM form or group form. */
        const val CTL_REACTION = 6

        /**
         * [ctl]: [sc] names the relays a conversation's scope lives on and the bounds its members assume
         * (docs/SPOOL_PROTOCOL.md §5) — DM form for the pair, group sender-key form for a group. Applied last-writer-wins
         * on `(version, issuer)`, the issuer being the frame's authenticated sender; a config the receiver refuses is
         * the usual chain-advancing silent no-op, as is the whole ctl on a build that predates it.
         */
        const val CTL_SCOPE_CONFIG = 7

        /**
         * [ctl]: [pr] is a sealed profile update (name/status/avatar) for an already-established
         * contact — the encrypted replacement for re-flooding a cleartext `profile` frame. The
         * cleartext frame keeps its one irreplaceable job, first contact: it is authenticated against
         * the `pubKey` inside its own payload, so it can never be encrypted.
         */
        const val CTL_PROFILE = 8

        /**
         * [ctl]: [xf] is direct-transfer signaling — the offer, answer and one-shot Wi-Fi Direct credentials of
         * a file transfer whose bytes never ride the mesh (`transfer/TransferManager`). Never persisted as a
         * message; a build without the feature consumes it as the usual silent no-op.
         */
        const val CTL_TRANSFER = 9

        /**
         * [ctl]: [cl] is voice-call signaling (`call/CallManager`, docs/VOICE_CALLS.md §3) — experimental, sent only
         * toward a pinned profile carrying `Protocol.CAP_CALL`. Never persisted as a message; a build without the
         * feature consumes it as the usual silent no-op.
         */
        const val CTL_CALL = 10

        /**
         * [ctl]: [pk] hands the sender's current and next presence keys to a direct contact (ADR 2026-11.xp6d, "The
         * presence key"): what lets the receiver resolve the sender's blinded Bluetooth advert. Sealed under a confirmed
         * session only and sent point to point over a live link (signed, `relay = false`), never flooded, custodied,
         * cast or relayed; padded to one size ([PresenceKeyFrame]). Applied inside the commit that opened it, ordered
         * by generation within the root era it opened under (`InboundPipeline`); a refusal is the chain-advancing
         * no-op. A build without the feature consumes it as the usual silent no-op.
         */
        const val CTL_PRESENCE_KEY = 11

        /**
         * [ctl]: [au] is this app's own build, or a contact's ask for it (ADR 2026-11.29m7): what lets an older phone ask a
         * nearby contact for a newer Knit over a direct transfer. Sealed under a confirmed session only and sent point to
         * point over a live link (signed, `relay = false`), never flooded, custodied, cast or relayed, like
         * [CTL_PRESENCE_KEY]. A build without the feature consumes it as the usual silent no-op.
         */
        const val CTL_APP_UPDATE = 12

        /**
         * [ctl]: [gt] is a group walkie speaker's talk key (the group mesh call, ADR
         * 2026-11.ry36): sealed once per join on the group's sender-key ratchet and re-sent verbatim in a signed, non-custodial
         * `gcall` beacon (`MeshManager.sendGroupTalkKey`), or, to one member who came back past the call's rekey budget,
         * sealed fresh on the pair's DM ratchet in a `gcall` addressed to them, naming its group in [gt]'s `g`
         * (`MeshManager.sendGroupTalkKeyTo`, ADR 2026-11.ry36's amendment). Acted on only in those beacons
         * (`InboundPipeline.handleGroupCall`); inside a `chat` it is the usual chain-advancing silent no-op
         * (`InboundPipeline.commitGroupCtl`), as it is on a build without the feature.
         */
        const val CTL_GROUP_TALK_KEY = 13

        /**
         * [ctl]: retired (the session-set contract §9, revision 186; `docs/WIRE_COMPAT.md`). A pqxdh-era build sent it to
         * re-root a classical DM session on a post-quantum one (ADR 2026-11.d97g, the pqxdh contract §9), only inside a v4
         * envelope carrying a `FLAG_RESET` init. No build sends it now, and on receipt it is a no-op whatever the frame's
         * session did: no re-seal, no seed flush, no row, no notification, no echo. The value is never reused. A build
         * without v4 never sees one: it drops the v4 envelope at the version gate.
         */
        const val CTL_PQ_ROOT = 14

        @OptIn(ExperimentalSerializationApi::class)
        fun decode(bytes: ByteArray): MessageContent? =
            runCatching { cryptoCbor.decodeFromByteArray<MessageContent>(bytes) }.getOrNull()?.normalized()
    }
}

/**
 * The sealed content of one of our own DM or group messages, read off its stored row. The one builder
 * `MeshManager.sendChat` and its re-seal (`resealAndFlood`, behind both `flushPendingFor` and the reset's
 * `resealRecentDmsTo`) share, so a conversational field added to [MessageContent] is mapped once. Two hand-built
 * copies drifted twice: the re-seal dropped [MessageContent.attachmentName] / [MessageContent.attachmentSize]
 * (ADR 2026-09.qq2r), so the first copy a reset peer could open was a file with no name (#131).
 * `MessageContentTest` fails when a new field is neither mapped here nor named as machinery.
 */
internal fun MessageEntity.sealedContent(
    // The picture's ThumbHash (ADR 2026-11.sv25), which the row does not hold: the send passes what ingest computed, and
    // a re-seal what `PreviewThumbs` still has for (us, this id) — none after a restart, and the copy then goes without.
    // Required, so every seal site decides; one that is not an image's is dropped here, as a receiver would drop it.
    thumb: Thumb?,
): MessageContent {
    // Re-normalised here, not trusted off the row: an English message by an English reader seals to its old bytes
    // whoever wrote the row (ADR 2026-10.t2h6's 2026-10-29 amendment).
    val declared = DeclaredLangs.of(bodyLang, authorReads)
    return MessageContent(
        body = body,
        mentions = MentionStore.decode(mentions),
        attachmentHash = attachmentHash,
        attachmentMime = attachmentMime,
        attachmentKey = attachmentKey,
        attachmentName = attachmentName,
        attachmentSize = attachmentSize,
        video = videoInfo(),
        replyTo = replyRef(),
        styles = StyleStore.decode(styles),
        lang = declared.langIndex,
        reads = declared.readsIndex,
        thumb = admittedThumb(thumb, attachmentHash, attachmentMime),
        al = admittedAlbum(album()?.toWire(), attachmentHash, attachmentMime),
    )
}

/**
 * [tag] when it names an album place a picture can take (ADR 2026-12.tpnz), else null: exactly a well-formed tag
 * ([Album.ofWire]) beside an attachment whose MIME is an image. A video, a file, a voice note or a link card is drawn on
 * its own. The one bound every door applies — both content decoders ([MessageContent.normalized]), the room and commons
 * delivery, and the sender's own seal — so a malformed drawing hint is dropped alone and never costs the message around
 * it. Never throws.
 */
internal fun admittedAlbum(
    tag: AlbumTag?,
    attachmentHash: String?,
    attachmentMime: String?,
): AlbumTag? =
    tag?.takeIf {
        attachmentHash != null && attachmentMime?.startsWith("image/") == true && Album.ofWire(it) != null
    }

/**
 * [thumb] when a picture's bubble can draw it (ADR 2026-11.sv25), else null: a well-formed ThumbHash
 * ([ThumbHash.isWellFormed], which bounds its length) beside an attachment whose MIME is an image. A video keeps its
 * poster, and a file, a voice note or a link card has no picture to stand in for. The one bound every door applies —
 * both content decoders ([MessageContent.normalized]), the room and commons delivery, and the sender's own seal — so a
 * malformed cosmetic field is dropped alone and never costs the message around it. Never throws.
 */
internal fun admittedThumb(
    thumb: Thumb?,
    attachmentHash: String?,
    attachmentMime: String?,
): Thumb? =
    thumb?.takeIf {
        attachmentHash != null && attachmentMime?.startsWith("image/") == true && ThumbHash.isWellFormed(it.bytes)
    }

/**
 * [MessageContent.pad] on the wire: a byte string of that many zero bytes, read back as its length. The domain keeps the
 * count, not the bytes, so the data class stays equal by value and no filler is ever held.
 */
internal object PadSerializer : KSerializer<Int> {
    private val bytes = ByteArraySerializer()

    override val descriptor: SerialDescriptor = SerialDescriptor("app.getknit.knit.Pad", bytes.descriptor)

    override fun serialize(
        encoder: Encoder,
        value: Int,
    ) = encoder.encodeSerializableValue(bytes, ByteArray(value.coerceAtLeast(0)))

    override fun deserialize(decoder: Decoder): Int = decoder.decodeSerializableValue(bytes).size
}
