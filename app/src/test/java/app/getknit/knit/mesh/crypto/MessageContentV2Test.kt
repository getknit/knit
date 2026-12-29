package app.getknit.knit.mesh.crypto

import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.BodyStyle
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.GroupKeyPayload
import app.getknit.knit.mesh.protocol.GroupTalkKeyPayload
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.PresenceKeyPayload
import app.getknit.knit.mesh.protocol.ProfilePayload
import app.getknit.knit.mesh.protocol.ReactionPayload
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.ScopeConfigPayload
import app.getknit.knit.mesh.protocol.StyleKey
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.protocol.StyleSpans
import app.getknit.knit.mesh.protocol.TestThumbs
import app.getknit.knit.mesh.protocol.TransferPayload
import app.getknit.knit.mesh.protocol.VideoInfo
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.CborLabel
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The v3 compact plaintext codec (ADR 059): a lossless round trip for everything the domain carries, a
 * refusal (never a mangling) for anything without a canonical raw form, and a byte layout pinned by hand.
 */
class MessageContentV2Test {
    private val frameId = FrameId.new()
    private val nodeId = NodeId.derive("alice")
    private val hash = "ab".repeat(32)
    private val key = b64(ByteArray(32) { it.toByte() })

    private fun roundTrip(content: MessageContent): MessageContent {
        val bytes = checkNotNull(MessageContentV2.encodeOrNull(content)) { "must have a compact form" }
        return checkNotNull(MessageContentV2.decode(bytes)) { "must decode" }
    }

    @Test
    fun aTickRoundTripsAndIsPinnedByteForByte() {
        val tick = MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = frameId)
        val bytes = checkNotNull(MessageContentV2.encodeOrNull(tick))
        // map(2) { 7: 5, 8: h'<16 bytes>' } — no body, no version: 21 bytes against the named form's 39.
        assertEquals(21, bytes.size)
        assertEquals(0xA2, bytes[0].toInt() and 0xFF)
        assertEquals(0x07, bytes[1].toInt())
        assertEquals(0x05, bytes[2].toInt())
        assertEquals(0x08, bytes[3].toInt())
        assertEquals(0x50, bytes[4].toInt() and 0xFF) // bstr(16)
        assertArrayEquals(checkNotNull(FrameId.toBytesOrNull(frameId)), bytes.copyOfRange(5, 21))
        assertEquals(39, tick.encode().size)
        assertEquals(tick, roundTrip(tick))
    }

    @Test
    fun aTwelveAckBatchIsSeventyTwoBytesLighter() {
        val acks = List(12) { FrameId.new() }
        val batch = MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = acks)
        val compact = checkNotNull(MessageContentV2.encodeOrNull(batch))
        assertTrue("${batch.encode().size} - ${compact.size}", batch.encode().size - compact.size >= 72)
        assertEquals(acks, roundTrip(batch).acks)
    }

    @Test
    fun everyFieldRoundTrips() {
        val full =
            MessageContent(
                body = "see you at the gate — 👍",
                mentions = listOf(Mention(nodeId, "Alice"), Mention(NodeId.derive("bob"), "Bob (2)")),
                attachmentHash = hash,
                attachmentMime = "image/jpeg",
                attachmentKey = key,
                replyTo =
                    ReplyRef(
                        messageId = FrameId.new(),
                        authorId = nodeId,
                        author = "Alice",
                        snippet = "earlier",
                        hasAttachment = true,
                    ),
                ctl = null,
                ack = null,
                rp = ReactionPayload(messageId = FrameId.new(), emoji = "🔥"),
                pr =
                    ProfilePayload(
                        name = "Alice",
                        status = "out",
                        avatarHash = "cd".repeat(32),
                        version = 1_756_100_000_000L,
                        openToChat = true,
                    ),
                acks = listOf(FrameId.new(), FrameId.new()),
            )
        assertEquals(full, roundTrip(full))
        val retraction =
            MessageContent(body = "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload(messageId = frameId, emoji = null))
        assertEquals(retraction, roundTrip(retraction))
        val plain = MessageContent(body = "just text")
        assertEquals(plain, roundTrip(plain))
        // A plain message encodes to exactly { 1: body }.
        assertEquals(0xA1, checkNotNull(MessageContentV2.encodeOrNull(plain))[0].toInt() and 0xFF)
    }

    @Test
    fun anythingWithoutACanonicalRawFormIsRefusedNotMangled() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        assertNull("a 36-char UUID id", MessageContentV2.encodeOrNull(MessageContent(body = "", ctl = 5, ack = uuid)))
        assertNull(
            "a 25-char node id",
            MessageContentV2.encodeOrNull(MessageContent(body = "", mentions = listOf(Mention(nodeId.dropLast(1), "x")))),
        )
        assertNull(
            "uppercase base32",
            MessageContentV2.encodeOrNull(MessageContent(body = "", mentions = listOf(Mention(nodeId.uppercase(), "x")))),
        )
        // A 22-char base64url string whose last char carries non-zero padding bits: it decodes, but not to
        // bytes that re-encode to it — the JDK decoder silently discards those bits.
        val padded = frameId.dropLast(1) + "B"
        assertNull(FrameId.toBytesOrNull(padded))
        assertNull("padding-bit base64url", MessageContentV2.encodeOrNull(MessageContent(body = "", ctl = 5, ack = padded)))
        assertNull("uppercase hex", MessageContentV2.encodeOrNull(MessageContent(body = "", attachmentHash = hash.uppercase())))
        assertNull("a short hash", MessageContentV2.encodeOrNull(MessageContent(body = "", attachmentHash = "abcd")))
        assertNull("an unpadded key", MessageContentV2.encodeOrNull(MessageContent(body = "", attachmentKey = key.trimEnd('='))))
        assertNull(
            "a group-key ctl",
            MessageContentV2.encodeOrNull(MessageContent(body = "", ctl = 2, gk = GroupKeyPayload(groupId = "g-1"))),
        )
        val transfer = MessageContent(body = "", ctl = MessageContent.CTL_TRANSFER, xf = TransferPayload(id = "t1", phase = 2))
        assertNull("a direct-transfer ctl", MessageContentV2.encodeOrNull(transfer))
        assertEquals(EncEnvelope.VERSION_RATCHET, transfer.sealBytes(v3 = true).scheme)
        val call = MessageContent(body = "", ctl = MessageContent.CTL_CALL, cl = CallPayload(id = "c1", ph = CallPayload.PHASE_END))
        assertNull("a call ctl", MessageContentV2.encodeOrNull(call))
        assertEquals(EncEnvelope.VERSION_RATCHET, call.sealBytes(v3 = true).scheme)
        // The compact layout has no label for `sc`: encoded there, a scope config would ship as `ctl = 7` with no payload.
        val config =
            MessageContent(
                body = "",
                ctl = MessageContent.CTL_SCOPE_CONFIG,
                sc = ScopeConfigPayload(spools = listOf("wss://a.example/spool/v1"), maxFrames = 400, ttlMs = 1L, maxBlob = 1, version = 1),
            )
        assertNull("a scope-config ctl", MessageContentV2.encodeOrNull(config))
        assertEquals(EncEnvelope.VERSION_RATCHET, config.sealBytes(v3 = true).scheme)
        assertNull("a foreign content version", MessageContentV2.encodeOrNull(MessageContent(v = 2, body = "")))
        // The board key goes through the same canonical check (#175): an unpadded one would be rewritten padded, and
        // one that does not decode at all used to throw IllegalArgumentException out of the seal.
        for (loraKey in listOf("QQ", "!!!!")) {
            val profile =
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "A", status = "", version = 5L, loraNode = 7L, loraKey = loraKey),
                )
            assertNull("board key $loraKey", MessageContentV2.encodeOrNull(profile))
            assertEquals(EncEnvelope.VERSION_RATCHET, profile.sealBytes(v3 = true).scheme)
        }
        // And the seam every seal site uses falls back to the named form instead of losing the frame.
        val (bytes, scheme) = MessageContent(body = "", ctl = 5, ack = uuid).sealBytes(v3 = true)
        assertEquals(EncEnvelope.VERSION_RATCHET, scheme)
        assertNotNull(MessageContent.decode(bytes))
        assertEquals(EncEnvelope.VERSION_DM_V3, MessageContent(body = "", ctl = 5, ack = frameId).sealBytes(v3 = true).scheme)
        assertEquals(EncEnvelope.VERSION_RATCHET, MessageContent(body = "", ctl = 5, ack = frameId).sealBytes(v3 = false).scheme)
    }

    @Test
    fun malformedBytesDecodeToNull() {
        assertNull(MessageContentV2.decode(byteArrayOf(0x7F)))
        // A wrong-width id inside an otherwise valid map: { 8: h'0102' }.
        assertNull(MessageContentV2.decode(byteArrayOf(0xA1.toByte(), 0x08, 0x42, 0x01, 0x02)))
        // A newer compact schema version: { 0: 2 }.
        assertNull(MessageContentV2.decode(byteArrayOf(0xA1.toByte(), 0x00, 0x02)))
        // An unknown label is ignored, not fatal: { 1: "hi", 99: 1 }.
        val unknownLabel = byteArrayOf(0xA2.toByte(), 0x01, 0x62, 'h'.code.toByte(), 'i'.code.toByte(), 0x18, 0x63, 0x01)
        assertEquals("hi", checkNotNull(MessageContentV2.decode(unknownLabel)).body)
    }

    @Test
    fun aFileAttachmentRoundTripsItsNameAndSize() {
        val file =
            MessageContent(
                body = "",
                attachmentHash = hash,
                attachmentMime = "application/pdf",
                attachmentKey = key,
                attachmentName = "report.pdf",
                attachmentSize = 1_400_000L,
            )
        val back = roundTrip(file)
        assertEquals("report.pdf", back.attachmentName)
        assertEquals(1_400_000L, back.attachmentSize)
        assertEquals("application/pdf", back.attachmentMime)
    }

    /** A video's description takes label 16 and its poster rides as raw bytes (ADR 2026-10.hmfe). */
    @Test
    fun aVideoDescriptionRoundTripsWithItsPosterRaw() {
        val poster = ByteArray(5_000) { (it * 7).toByte() }
        val plain = MessageContent(body = "", attachmentHash = hash, attachmentMime = "video/mp4", attachmentKey = key)
        val video = plain.copy(video = VideoInfo(durationMs = 61_000L, width = 480, height = 854, poster = poster))
        assertEquals(video.video, roundTrip(video).video)
        val growth = checkNotNull(MessageContentV2.encodeOrNull(video)).size - checkNotNull(MessageContentV2.encodeOrNull(plain)).size
        assertTrue("the poster is raw, not base64: grew $growth B", growth < poster.size + 32)
    }

    /** The open-to-chat flag is additive: a profile without it carries no label 5, so an older peer's bytes are unchanged. */
    @Test
    fun aProfileWithoutTheOpenToChatFlagCarriesNoLabelFive() {
        val off = MessageContent(body = "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "A", status = "", version = 5L))
        val on = off.copy(pr = checkNotNull(off.pr).copy(openToChat = true))
        val offBytes = checkNotNull(MessageContentV2.encodeOrNull(off))
        val onBytes = checkNotNull(MessageContentV2.encodeOrNull(on))
        assertEquals("label 5 + `f5`", offBytes.size + 2, onBytes.size)
        assertFalse(checkNotNull(roundTrip(off).pr).openToChat)
        assertTrue(checkNotNull(roundTrip(on).pr).openToChat)
    }

    /**
     * The MeshCore board's key (ADR 2026-11.gsqu, Stage 4) takes label 9 as 32 raw bytes, and a profile that claims none
     * carries no label 9, so every profile's bytes are what they were.
     */
    @Test
    fun aMeshcoreKeyTakesLabelNineAsRawBytesAndIsElidedWhileUnclaimed() {
        val off = MessageContent(body = "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "A", status = "", version = 5L))
        val on = off.copy(pr = checkNotNull(off.pr).copy(meshcoreKey = MESHCORE_KEY))
        val offBytes = checkNotNull(MessageContentV2.encodeOrNull(off))
        val onBytes = checkNotNull(MessageContentV2.encodeOrNull(on))
        assertEquals("label 9 + bstr(32): 1 + 2 + 32", offBytes.size + 35, onBytes.size)
        assertTrue("the raw key, not its base64", hex(onBytes).contains("095820" + MESHCORE_KEY_HEX))
        assertEquals(on, roundTrip(on))
        assertNull(checkNotNull(roundTrip(off).pr).meshcoreKey)
        // A spelling that is not canonical has no raw form: the codec refuses rather than mangles (the caller seals named).
        assertNull(MessageContentV2.encodeOrNull(off.copy(pr = checkNotNull(off.pr).copy(meshcoreKey = MESHCORE_KEY.trimEnd('=')))))
    }

    /**
     * The board's bind signature (ADR 2026-11.gsqu, Stage 5d) takes profile label 10 as 64 raw bytes beside the key, elided
     * while unclaimed. Strict on the way in, on both layouts: anything but 64 canonical bytes beside a key is dropped alone,
     * the profile and its key kept (security N5).
     */
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun aBindSignatureTakesLabelTenAsRawBytesAndIsStrictOnTheWayIn() {
        val sig = ByteArray(64) { (it * 3).toByte() }
        val off = MessageContent(body = "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "A", status = "", version = 5L))
        val keyed = off.copy(pr = checkNotNull(off.pr).copy(meshcoreKey = MESHCORE_KEY))
        val on = keyed.copy(pr = checkNotNull(keyed.pr).copy(meshcoreSig = b64(sig)))
        val keyedBytes = checkNotNull(MessageContentV2.encodeOrNull(keyed))
        val onBytes = checkNotNull(MessageContentV2.encodeOrNull(on))
        assertEquals("label 10 + bstr(64): 1 + 2 + 64", keyedBytes.size + 67, onBytes.size)
        assertTrue("the raw signature", hex(onBytes).contains("0a5840" + hex(sig)))
        assertEquals(on, roundTrip(on))
        assertEquals("named", on, MessageContent.decode(on.encode()))

        for ((what, bad) in listOf(
            "63 bytes" to keyed.copy(pr = checkNotNull(keyed.pr).copy(meshcoreSig = b64(sig.copyOf(63)))),
            "65 bytes" to keyed.copy(pr = checkNotNull(keyed.pr).copy(meshcoreSig = b64(sig + 0))),
            "beside no key" to off.copy(pr = checkNotNull(off.pr).copy(meshcoreSig = b64(sig))),
        )) {
            for ((layout, decoded) in listOf(
                "compact" to roundTrip(bad),
                "named" to MessageContent.decode(bad.encode()),
            )) {
                val pr = checkNotNull(checkNotNull(decoded) { "$what, $layout: the profile survives" }.pr)
                assertNull("$what, $layout", pr.meshcoreSig)
                assertEquals("$what, $layout: the key stays", checkNotNull(bad.pr).meshcoreKey, pr.meshcoreKey)
            }
        }
        // A non-canonical spelling has no raw form (the caller seals named), and the named decoder drops it.
        val unpadded = keyed.copy(pr = checkNotNull(keyed.pr).copy(meshcoreSig = b64(sig).trimEnd('=')))
        assertNull(MessageContentV2.encodeOrNull(unpadded))
        assertNull(MessageContent.decode(unpadded.encode())?.pr?.meshcoreSig)
        // An older build models no label 10 and keeps the rest.
        assertEquals(
            MessageContent.CTL_PROFILE,
            compactCbor.decodeFromByteArray(OlderWire.serializer(), onBytes).ctl,
        )
    }

    /** Neither layout's profile prints the key or the signature (security N4). */
    @Test
    fun aProfileNamesNeitherKeyNorSignatureWhenPrinted() {
        val sig = b64(ByteArray(64) { 9 })
        val pr = ProfilePayload(name = "A", status = "", version = 5L, meshcoreKey = MESHCORE_KEY, meshcoreSig = sig)
        val printed = MessageContent(body = "", ctl = MessageContent.CTL_PROFILE, pr = pr).toString()
        assertFalse(printed, printed.contains(MESHCORE_KEY.take(8)))
        assertFalse(printed, printed.contains(sig.take(8)))
        assertTrue(printed, printed.contains("meshcoreSig=set"))
    }

    /** The pad (ADR 2026-11.gsqu's Stage 4 review) takes the reserved label 12 as zero bytes, and its count round-trips. */
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun aPadTakesLabelTwelveAsZeroBytes() {
        val padded =
            MessageContent(body = "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "A", status = "", version = 5L), pad = 4)
        assertTrue(hex(checkNotNull(MessageContentV2.encodeOrNull(padded))).endsWith("0c4400000000"))
        assertEquals(padded, roundTrip(padded))
        assertEquals(4, MessageContent.decode(padded.encode())?.pad)
        // An older build models no label 12 and skips it, as kotlinx skips every label it does not model.
        assertEquals(
            MessageContent.CTL_PROFILE,
            compactCbor.decodeFromByteArray(OlderWire.serializer(), checkNotNull(MessageContentV2.encodeOrNull(padded))).ctl,
        )
    }

    /** An older build's compact layout, which models labels 1–8 of the profile only: what it reads of a label-9 profile. */
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun anOlderBuildReadsAMeshcoreProfileAndSkipsTheKey() {
        val on =
            MessageContent(
                body = "",
                ctl = MessageContent.CTL_PROFILE,
                pr = ProfilePayload(name = "Ann", status = "out", version = 9L, loraNode = 7L, meshcoreKey = MESHCORE_KEY),
            )
        val old = compactCbor.decodeFromByteArray(OlderWire.serializer(), checkNotNull(MessageContentV2.encodeOrNull(on)))
        assertEquals(MessageContent.CTL_PROFILE, old.ctl)
        val pr = checkNotNull(old.pr)
        assertEquals("Ann", pr.name)
        assertEquals("out", pr.status)
        assertEquals(9L, pr.version)
        assertEquals(7L, pr.loraNode)
    }

    /**
     * The contact-request mark (ADR 2026-11.sc3w) takes profile label 11 as a CBOR `true` and nothing else: a profile
     * without it (every answer, every fan-out copy) keeps its bytes, a `false` spends none, and an older build reads
     * the profile and skips the mark.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun aContactRequestTakesLabelElevenOnlyAsTrueAndLeavesOtherProfilesUnchanged() {
        val off = MessageContent(body = "", ctl = MessageContent.CTL_PROFILE, pr = ProfilePayload(name = "A", status = "", version = 5L))
        val on = off.copy(pr = checkNotNull(off.pr).copy(contactRequest = true))
        val offBytes = checkNotNull(MessageContentV2.encodeOrNull(off))
        val onBytes = checkNotNull(MessageContentV2.encodeOrNull(on))
        // The profile map grows by one entry, `0b f5`; its header byte counts it.
        assertEquals("label 11 + `f5`", offBytes.size + 2, onBytes.size)
        assertTrue(hex(onBytes).endsWith("0bf5"))
        val falseBytes = checkNotNull(MessageContentV2.encodeOrNull(off.copy(pr = checkNotNull(off.pr).copy(contactRequest = false))))
        assertEquals("false is written as absence", hex(offBytes), hex(falseBytes))
        assertEquals(true, checkNotNull(roundTrip(on).pr).contactRequest)
        assertNull(checkNotNull(roundTrip(off).pr).contactRequest)
        assertEquals(on, roundTrip(on))

        val old = compactCbor.decodeFromByteArray(OlderWire.serializer(), onBytes)
        assertEquals(MessageContent.CTL_PROFILE, old.ctl)
        assertEquals("A", checkNotNull(old.pr).name)
        assertEquals(5L, checkNotNull(old.pr).version)
    }

    /** The two file labels are additive: an image's compact bytes must not move because they exist. */
    @Test
    fun anImageAttachmentCarriesNeitherLabel() {
        val image = MessageContent(body = "", attachmentHash = hash, attachmentMime = "image/jpeg", attachmentKey = key)
        val bytes = checkNotNull(MessageContentV2.encodeOrNull(image))
        // map(3): hash, mime, key — labels 14/15 absent, so no byte of an image frame changed.
        assertEquals(0xA3, bytes[0].toInt() and 0xFF)
        val back = roundTrip(image)
        assertNull(back.attachmentName)
        assertNull(back.attachmentSize)
    }

    /** Label 21 is additive like 14/15: a thumbless image is still map(3), and a thumb adds label 21 alone, raw. */
    @Test
    fun aThumbTakesLabelTwentyOneAsItsRawBytes() {
        val image = MessageContent(body = "", attachmentHash = hash, attachmentMime = "image/jpeg", attachmentKey = key)
        val thumbed = image.copy(thumb = TestThumbs.LARGEST)
        val bytes = checkNotNull(MessageContentV2.encodeOrNull(thumbed))
        assertEquals(0xA4, bytes[0].toInt() and 0xFF)
        val tail = byteArrayOf(0x15, 0x58, 0x19) + TestThumbs.LARGEST.bytes
        assertArrayEquals(tail, bytes.copyOfRange(bytes.size - tail.size, bytes.size))
        assertEquals(28, bytes.size - checkNotNull(MessageContentV2.encodeOrNull(image)).size)
        assertEquals(thumbed, roundTrip(thumbed))
    }

    /**
     * ADR 2026-12.awwd in the compact layout: a reply that is not an edit is the bytes it was (pinned, hand-written hex),
     * and an edit adds label 22 alone, a uint: two bytes up to the 23rd edit. The named layout likewise: `"ed"` absent.
     */
    @Test
    fun anEditTakesLabelTwentyTwoAndAMessageThatIsNotOneIsUnchanged() {
        val target = FrameId.fromBytes(ByteArray(16) { it.toByte() })
        val reply = MessageContent(body = "fixed", replyTo = ReplyRef(messageId = target, authorId = nodeId, author = "", snippet = ""))
        val plain = checkNotNull(MessageContentV2.encodeOrNull(reply))
        // map(2): {1: "fixed", 6: {1: id, 2: node, 3: "", 4: ""}} — no label 22.
        assertEquals(
            "a2" + "01" + "656669786564" + "06" + "a4" + "01" + "50" + hex(ByteArray(16) { it.toByte() }) +
                "02" + "50" + hex(checkNotNull(NodeId.toBytesOrNull(nodeId))) + "03" + "60" + "04" + "60",
            hex(plain),
        )
        val edit = checkNotNull(MessageContentV2.encodeOrNull(reply.copy(ed = 1L)))
        assertEquals("a3" + hex(plain).drop(2) + "16" + "01", hex(edit))
        assertEquals(2, edit.size - plain.size)
        assertEquals(2, checkNotNull(MessageContentV2.encodeOrNull(reply.copy(ed = 23L))).size - plain.size)
        assertEquals(reply.copy(ed = 10L), roundTrip(reply.copy(ed = 10L)))
        assertNull(roundTrip(reply).ed)
        // The named layout: a message that is not an edit carries no "ed" key, and an edit round-trips it.
        assertFalse(hex(reply.encode()).contains("626564"))
        assertTrue(hex(reply.copy(ed = 10L).encode()).endsWith("626564" + "0a"))
        assertEquals(10L, MessageContent.decode(reply.copy(ed = 10L).encode())?.ed)
        assertEquals(4, reply.copy(ed = 10L).encode().size - reply.encode().size)
    }

    /**
     * `ed` is read whole in both layouts (the security review): kotlinx CBOR would narrow a uint past `Int.MAX_VALUE` into
     * an `Int` silently, so `2^32 + 3` read as edit 3. Decoded wide, it stays itself, out of range, and is refused.
     */
    @Test
    fun anEditNumberPastAnIntIsReadWholeInBothLayouts() {
        val huge = (1L shl 32) + 3
        val compact = MessageContentV2.decode(unhex("a2" + "0160" + "16" + "1b0000000100000003"))
        assertEquals(huge, checkNotNull(compact).ed)
        val named = MessageContent.decode(unhex("a2" + "64626f6479" + "60" + "626564" + "1b0000000100000003"))
        assertEquals(huge, checkNotNull(named).ed)
    }

    /**
     * Label 24, a later copy's written time (the session-set contract §6, revisions 69 and 80): a CBOR uint, the layout's
     * last label, absent unless set. Labels 22 and 23 are left unwritten here. Hand-written hex.
     */
    @Test
    fun aWrittenTimeTakesLabelTwentyFourAsAUintAfterEveryOtherLabel() {
        val image = MessageContent(body = "", attachmentHash = hash, attachmentMime = "image/jpeg", attachmentKey = key)
        val thumbed = image.copy(thumb = TestThumbs.LARGEST)
        val resent = thumbed.copy(ot = 1_000L)
        val bytes = checkNotNull(MessageContentV2.encodeOrNull(resent))
        assertEquals(0xA5, bytes[0].toInt() and 0xFF)
        // ... 21: thumb, then 24: 1000 — last. Label 24 is itself two bytes (0x18 0x18).
        val tail = byteArrayOf(0x18, 0x18, 0x19, 0x03, 0xE8.toByte())
        assertArrayEquals(tail, bytes.copyOfRange(bytes.size - tail.size, bytes.size))
        assertEquals(5, bytes.size - checkNotNull(MessageContentV2.encodeOrNull(thumbed)).size)
        assertEquals(resent, roundTrip(resent))
        // {1: "hi"} stays itself; {1: "hi", 24: 1} adds three bytes.
        assertEquals("a1" + "01" + "626869", hex(checkNotNull(MessageContentV2.encodeOrNull(MessageContent(body = "hi")))))
        assertEquals(
            "a2" + "01" + "626869" + "1818" + "01",
            hex(checkNotNull(MessageContentV2.encodeOrNull(MessageContent(body = "hi", ot = 1L)))),
        )
    }

    /** A name is normalized on the way out of the codec, not trusted from whoever encoded it. */
    @Test
    fun aHostileNameIsRepairedOnDecode() {
        val hostile =
            MessageContent(
                body = "",
                attachmentHash = hash,
                attachmentKey = key,
                attachmentName = "../../etc/passwd",
            )
        assertEquals("....etcpasswd", roundTrip(hostile).attachmentName)
    }

    /**
     * ADR 2026-10.p95v in the compact layout: an unformatted message is still exactly `{1: body}`, and a styled one adds
     * label 17 and one byte string — 4 bytes for one bold word. Hand-written hex.
     */
    @Test
    fun stylesTakeLabelSeventeenAsOneByteStringAndAPlainMessageIsUnchanged() {
        val plain = MessageContent(body = "make it bold")
        assertEquals("a1" + "01" + "6c6d616b6520697420626f6c64", hex(checkNotNull(MessageContentV2.encodeOrNull(plain))))
        val bold = listOf(StyleSpan(8, 12, BodyStyle.BOLD))
        val styled = plain.copy(styles = bold)
        assertEquals(
            "a2" + "01" + "6c6d616b6520697420626f6c64" + "11" + "420820",
            hex(checkNotNull(MessageContentV2.encodeOrNull(styled))),
        )
        assertEquals(StyleSpans.wireCost(bold, StyleKey.LABEL), 4)
        assertEquals(bold, roundTrip(styled).styles)
        // The same entries as the named layout's "s", byte for byte.
        val overlapping = plain.copy(styles = listOf(StyleSpan(0, 12, BodyStyle.ITALIC), StyleSpan(130, 150, BodyStyle.MONOSPACE)))
        assertEquals(overlapping.styles, roundTrip(overlapping).styles)
    }

    /**
     * The compact layout's drift guard: every [MessageContent] field either survives a round trip through this codec
     * or is named in [NAMED_ONLY] (the codec refuses a content holding one, so it seals named). A field added to
     * [MessageContent] and never given a label here would otherwise be silently dropped from every v3 frame.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun everyMessageContentFieldRoundTripsOrIsNamedOnly() {
        val full =
            MessageContent(
                body = "hello",
                mentions = listOf(Mention(nodeId, "Alice")),
                attachmentHash = hash,
                // An image, so the thumb survives `normalized`: every field set, not a message a composer writes.
                attachmentMime = "image/png",
                attachmentKey = key,
                attachmentName = "a.pdf",
                attachmentSize = 1_400_000L,
                video = VideoInfo(durationMs = 1_000L, width = 2, height = 3, poster = byteArrayOf(4)),
                replyTo = ReplyRef(messageId = FrameId.new(), authorId = nodeId, author = "Alice", snippet = "s"),
                ctl = MessageContent.CTL_RECEIPT,
                ack = FrameId.new(),
                rp = ReactionPayload(messageId = FrameId.new(), emoji = "🔥"),
                pr = ProfilePayload(name = "Alice", status = "out", version = 5L),
                acks = listOf(FrameId.new()),
                styles = listOf(StyleSpan(0, 5, BodyStyle.BOLD)),
                lang = 1,
                reads = 24,
                rm = -2L,
                pad = 3,
                thumb = TestThumbs.LANDSCAPE,
                ed = 3L,
                al = checkNotNull(Album.of(id = 5, index = 0, count = 2)).toWire(),
                ot = 1_756_100_005_000L,
            )
        val set = JSON.encodeToJsonElement(MessageContent.serializer(), full).jsonObject.keys
        val fields =
            MessageContent
                .serializer()
                .descriptor.elementNames
                .toSet()
        assertEquals("a new MessageContent field must be set here and given a label, or named in NAMED_ONLY", fields - NAMED_ONLY, set)
        assertEquals(full, roundTrip(full))
        for (named in listOf(
            full.copy(gk = GroupKeyPayload(groupId = "g")),
            full.copy(xf = TransferPayload(id = "t", phase = 1)),
            full.copy(cl = CallPayload(id = "c", ph = CallPayload.PHASE_OFFER)),
            full.copy(
                sc = ScopeConfigPayload(spools = listOf("wss://a.example/spool/v1"), maxFrames = 1, ttlMs = 1L, maxBlob = 1, version = 1),
            ),
            full.copy(pk = PresenceKeyPayload(generation = 1L, key = ByteArray(32))),
            full.copy(gt = GroupTalkKeyPayload(sid = "s", kid = 1, k = ByteArray(32))),
        )) {
            assertNull("a named-only payload refuses the compact form", MessageContentV2.encodeOrNull(named))
        }
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun unhex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** The top-level compact layout as an older build models it, reduced to what a profile reads. */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    private class OlderWire(
        @CborLabel(7)
        val ctl: Int? = null,
        @CborLabel(11)
        val pr: OlderProfileV2? = null,
    )

    /** `ProfileV2` before label 9. */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    private class OlderProfileV2(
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
    )

    private companion object {
        /** RFC 8032 TEST 1's public key: a full-order Ed25519 point, as a MeshCore board's is. */
        const val MESHCORE_KEY = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo="
        const val MESHCORE_KEY_HEX = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"

        /** The schema version (elided while default) and the payloads [MessageContentV2] has no label for. */
        val NAMED_ONLY = setOf("v", "gk", "xf", "cl", "sc", "pk", "au", "gt")

        /** Omits what equals its default, as the CBOR codec does, so the keys left are the fields the fixture set. */
        val JSON = Json { encodeDefaults = false }
    }
}
