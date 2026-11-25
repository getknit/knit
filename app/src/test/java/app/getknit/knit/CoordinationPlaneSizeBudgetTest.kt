package app.getknit.knit

import app.getknit.knit.data.message.REPLY_SNIPPET_MAX
import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.DmAckCoalescer
import app.getknit.knit.mesh.INLINE_ACK_BYTES
import app.getknit.knit.mesh.LORA_DIRECT_PLAINTEXT_BYTES
import app.getknit.knit.mesh.LORA_DIRECT_TICK_ACKS
import app.getknit.knit.mesh.MAX_INLINE_ACKS
import app.getknit.knit.mesh.bluetooth.BleSideChannel
import app.getknit.knit.mesh.compactCopyOf
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.ReadMask
import app.getknit.knit.mesh.crypto.TinkInit
import app.getknit.knit.mesh.crypto.b64
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.sealBytes
import app.getknit.knit.mesh.link.FastFrameCodec
import app.getknit.knit.mesh.link.FrameTranscoder
import app.getknit.knit.mesh.link.IdElision
import app.getknit.knit.mesh.lora.LORA_DIRECT_OVERHEAD
import app.getknit.knit.mesh.lora.LoraFrameCodec
import app.getknit.knit.mesh.lora.LoraMeshTransport
import app.getknit.knit.mesh.lora.LoraSizeHint
import app.getknit.knit.mesh.lora.MeshtasticProto
import app.getknit.knit.mesh.lora.meshcore.Cobs
import app.getknit.knit.mesh.lora.meshcore.MeshcoreProto
import app.getknit.knit.mesh.lora.meshcore.MeshcoreTraits
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.PrekeyInfo
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.ProfilePayload
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import app.getknit.knit.mesh.protocol.ReactionContent
import app.getknit.knit.mesh.protocol.ReactionPayload
import app.getknit.knit.mesh.protocol.ReceiptContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.TestThumbs
import app.getknit.knit.mesh.protocol.Thumb
import app.getknit.knit.mesh.protocol.TypingContent
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.wifiaware.WifiAwareTransport
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.hybrid.HpkePrivateKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Executable size budget for the Wi-Fi Aware coordination-plane fast path ([WifiAwareTransport]'s
 * `fastFanout`/`fastSend`, one `sendMessage` of ≤ [WifiAwareTransport.COORD_MSG_MAX] bytes including
 * the 1-byte tag). Every representative frame is built with **real** crypto (Tink Ed25519 signatures,
 * a real [RatchetEngine] session for the v2 sealed forms) and real-length ids (22-char [FrameId],
 * 26-char [NodeId]), so the pinned ≤/> expectations are the measured truth about what rides the fast
 * plane and what silently no-ops — not hand-derived CBOR arithmetic. Prints a size table so codec/dict
 * work (`mesh/link/FastFrameCodec`) can be tuned against the same fixtures.
 */
@Suppress("LargeClass") // one fixture set (party/sealer/frames) pinned against every size-capped plane; splitting would scatter it
class CoordinationPlaneSizeBudgetTest {
    /** A device identity: its cipher (private keys), its public bundle, and the nodeId it derives to. */
    private class Party(
        val crypto: MessageCrypto,
        val bundle: PublicKeyBundle,
        /** The raw X25519 identity scalar (the extraction IdentityKeyStore.dhIdentityPrivate performs). */
        val dhPriv: ByteArray,
    ) {
        val nodeId: String = NodeId.fromPublicKeyBundle(bundle.encoded)

        /** Wraps + signs [env] with this party's key (mirrors MeshManager.sign). */
        fun sign(
            env: RelayEnvelope,
            relay: Boolean = true,
        ): WireEnvelope {
            val signed = WireCodec.encodeEnvelope(env)
            return WireEnvelope(relay = relay, sig = crypto.signRaw(signed), signed = signed)
        }
    }

    private fun party(): Party {
        TinkInit.ensure()
        val hybrid = KeysetHandle.generateNew(KeyTemplates.get(HYBRID_TEMPLATE).toParameters(), RegistryConfiguration.get())
        val sig = KeysetHandle.generateNew(KeyTemplates.get(SIG_TEMPLATE).toParameters(), RegistryConfiguration.get())
        val dhPriv =
            (hybrid.primary.key as HpkePrivateKey).privateKeyBytes.toByteArray(InsecureSecretKeyAccess.get())
        return Party(MessageCrypto(hybrid, sig), PublicKeyBundle.fromPrivate(hybrid, sig), dhPriv)
    }

    /**
     * Author-side v2 epoch ratchet against [to] (which published signed prekey [toSpk]): real engine
     * state driving real sealed frames, distilled from InboundPipelineTest's V2Author. The first [dm]
     * carries the X3DH [RatchetInit]; later ones are the steady-state form — both budgets matter.
     */
    private class V2Sealer(
        val party: Party,
        private val to: Party,
        private val toSpk: RatchetCrypto.KeyPair,
    ) {
        private val engine = RatchetEngine()
        private var session: RatchetEngine.SessionState =
            engine
                .initiate(
                    peerId = to.nodeId,
                    ownIkPriv = party.dhPriv,
                    peerIkPub = to.bundle.dhPublicKey(),
                    peerSpk = RatchetEngine.PeerPrekey(id = SPK_ID, pub = toSpk.pub),
                    now = SESSION_AT,
                ).session

        /** Marks the session confirmed (as the peer's first reply would), so later frames drop the init. */
        fun confirm() {
            session = session.copy(confirmed = true)
        }

        fun dm(
            id: String,
            body: String,
            ctl: Int? = null,
            ack: String? = null,
            rp: ReactionPayload? = null,
            acks: List<String>? = null,
            attachmentHash: String? = null,
            attachmentKey: String? = null,
            replyTo: ReplyRef? = null,
            pr: ProfilePayload? = null,
            /** Seal crypto scheme v3 — derived nonce, compact plaintext (ADR 059) — instead of v2. */
            v3: Boolean = false,
            /** A picture's ThumbHash beside the attachment (ADR 2026-11.sv25). */
            thumb: Thumb? = null,
        ): RelayEnvelope {
            val aad = MessageCrypto.header(id, party.nodeId, SENT_AT, to.nodeId)
            val (plain, scheme) =
                MessageContent(
                    body = body,
                    attachmentHash = attachmentHash,
                    attachmentMime = attachmentHash?.let { "image/jpeg" },
                    attachmentKey = attachmentKey,
                    ctl = ctl,
                    ack = ack,
                    rp = rp,
                    acks = acks,
                    replyTo = replyTo,
                    pr = pr,
                    thumb = thumb,
                ).sealBytes(v3)
            check(!v3 || scheme == EncEnvelope.VERSION_DM_V3) { "fixture asked for v3 but the content has no compact form" }
            val sealed = checkNotNull(engine.seal(session, plain, aad, toSpk.pub, now = SESSION_AT, v3 = v3))
            session = sealed.session
            val h = sealed.header
            return RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = party.nodeId,
                sentAt = SENT_AT,
                recipientId = to.nodeId,
                payload =
                    WireCodec.encodePayload(
                        ChatContent(
                            attachmentHash = attachmentHash,
                            enc =
                                EncEnvelope(
                                    v = scheme,
                                    nonce = sealed.nonce ?: ByteArray(0),
                                    ct = sealed.ct,
                                    keys = emptyList(),
                                    r =
                                        RatchetHeader(
                                            se = h.se,
                                            ek = h.ek,
                                            pe = h.pe,
                                            n = h.n,
                                            init = h.init?.let { RatchetInit(eph = it.eph, pkid = it.pkid, at = it.at) },
                                            flags = h.flags,
                                        ),
                                ),
                        ),
                    ),
            )
        }
    }

    /** The on-air message size for [wire]: the encoded envelope plus the transport's 1-byte tag. */
    private fun legacySize(wire: WireEnvelope): Int = WireCodec.encodeWire(wire).size + 1

    /** Legacy + compact budgets for [wire]: prints the row, sanity-checks the crypto, returns the sizes. */
    private fun report(
        label: String,
        wire: WireEnvelope,
        author: Party,
    ): Sizes {
        val legacy = legacySize(wire)
        val compact = checkNotNull(FastFrameCodec.encodeCompact(wire)) { "$label must be compact-encodable" }
        val parts =
            when {
                compact.size <= WifiAwareTransport.COORD_MSG_MAX -> {
                    1
                }

                else -> {
                    checkNotNull(
                        FastFrameCodec.fragment(compact, WifiAwareTransport.COORD_MSG_MAX, fragId = 1),
                    ) { "$label must fit ${FastFrameCodec.MAX_PARTS} parts" }.size
                }
            }
        val deflated = if ((compact[1].toInt() and 0x02) != 0) "deflated" else "stored"
        val best = checkNotNull(FastFrameCodec.encodeBest(wire, transcode = true)) { "$label must encode" }
        val transcodedParts =
            if (best.frame.size <= WifiAwareTransport.COORD_MSG_MAX) {
                1
            } else {
                checkNotNull(
                    FastFrameCodec.fragment(best.frame, WifiAwareTransport.COORD_MSG_MAX, fragId = 1),
                ) { "$label transcoded fit" }.size
            }
        val form = if (best.transcoded) "0x05" else "0x03"
        val lora = transcodedLoraParts(wire)
        val esp32 = transcodedLoraParts(wire, esp32PayloadCap)
        println(
            "size-budget: $label legacy=${legacy}B compact=${compact.size}B ($deflated) parts=$parts " +
                "transcoded=${best.frame.size}B ($form) parts=$transcodedParts lora@${MeshtasticProto.MAX_PAYLOAD}=$lora " +
                "lora@$esp32PayloadCap=$esp32 (cap ${WifiAwareTransport.COORD_MSG_MAX})",
        )
        assertEquals("raw Ed25519 signature", 64, wire.sig.size)
        assertTrue("$label verifies", MessageCrypto.verify(author.bundle, wire.sig, wire.signed))
        val decoded = checkNotNull(FastFrameCodec.decodeCompact(compact)) { "$label compact round-trip" }
        assertTrue("$label signature survives the compact round-trip", MessageCrypto.verify(author.bundle, decoded.sig, decoded.signed))
        assertTrue("compact never expands past legacy", compact.size < legacy)
        assertFalse("$label reproduces through the transcoder", best.transcodeRefused)
        val rebuilt = checkNotNull(FastFrameCodec.decodeCompact(best.frame)) { "$label transcoded round-trip" }
        val rebuiltVerifies = MessageCrypto.verify(author.bundle, rebuilt.sig, rebuilt.signed)
        assertTrue("$label signature survives the transcoded round-trip", rebuiltVerifies)
        assertTrue("the transcoded pick never exceeds compact", best.frame.size <= compact.size)
        return Sizes(legacy, compact.size, parts, best.frame.size, transcodedParts)
    }

    private class Sizes(
        val legacy: Int,
        val compact: Int,
        val parts: Int,
        val transcoded: Int,
        val transcodedParts: Int,
    )

    /** Part count for [wire] on the LoRa hop in the transcoded form (ADR 060) at [cap], or null when nothing fits ≤ 3. */
    private fun transcodedLoraParts(
        wire: WireEnvelope,
        cap: Int = MeshtasticProto.MAX_PAYLOAD,
    ): Int? =
        LoraFrameCodec
            .encode(wire, fragId = 1, maxPayload = cap, transcode = true)
            ?.size

    /**
     * The unsigned form (ADR 059): the v3 live-link tick, `relay = false`, no signature — its AEAD is the
     * authenticator. Reported like [report] minus the signature checks, plus the packet count at every cap.
     */
    private fun reportUnsigned(
        label: String,
        wire: WireEnvelope,
    ): ByteArray {
        assertEquals("the unsigned form", 0, wire.sig.size)
        assertFalse(wire.relay)
        val compact = checkNotNull(FastFrameCodec.encodeCompact(wire)) { "$label must be compact-encodable" }
        val deflated = if ((compact[1].toInt() and 0x02) != 0) "deflated" else "stored"
        val lora = checkNotNull(loraParts(wire))
        val esp32 = checkNotNull(LoraFrameCodec.encode(wire, fragId = 1, maxPayload = esp32PayloadCap)).size
        val best = checkNotNull(FastFrameCodec.encodeBest(wire, transcode = true)) { "$label must encode" }
        println(
            "size-budget: $label legacy=${legacySize(wire)}B compact=${compact.size}B ($deflated) " +
                "parts@255=${if (compact.size <= WifiAwareTransport.COORD_MSG_MAX) 1 else "2+"} " +
                "parts@${MeshtasticProto.MAX_PAYLOAD}=$lora parts@$esp32PayloadCap=$esp32 transcoded=${best.frame.size}B",
        )
        assertArrayEquals(
            "$label rebuilds through the transcoder",
            wire.signed,
            checkNotNull(FastFrameCodec.decodeCompact(best.frame)).signed,
        )
        val decoded = checkNotNull(FastFrameCodec.decodeCompact(compact)) { "$label compact round-trip" }
        assertEquals(0, decoded.sig.size)
        assertArrayEquals(wire.signed, decoded.signed)
        return compact
    }

    // --- fixtures ---

    private fun cleartextReceipt(alice: Party): WireEnvelope =
        alice.sign(
            RelayEnvelope(
                type = FrameType.RECEIPT,
                id = FrameId.new(),
                senderId = alice.nodeId,
                sentAt = SENT_AT,
                payload = WireCodec.encodePayload(ReceiptContent(ackId = FrameId.new())),
            ),
        )

    private fun cleartextReaction(
        alice: Party,
        emoji: String = "👍",
    ): WireEnvelope =
        alice.sign(
            RelayEnvelope(
                type = FrameType.REACTION,
                id = FrameId.new(),
                senderId = alice.nodeId,
                sentAt = SENT_AT,
                payload = WireCodec.encodePayload(ReactionContent(messageId = FrameId.new(), emoji = emoji)),
            ),
        )

    private fun fullProfile(
        alice: Party,
        spk: RatchetCrypto.KeyPair,
        /** A fresh id by default; the id every build mints and every door demands is [FrameId.profileId]. */
        id: String = FrameId.new(),
    ): WireEnvelope {
        val spkSig = alice.crypto.signRaw(RatchetCrypto.spkSigningBytes(SPK_ID, spk.pub))
        return alice.sign(
            RelayEnvelope(
                type = FrameType.PROFILE,
                id = id,
                senderId = alice.nodeId,
                sentAt = SENT_AT,
                payload =
                    WireCodec.encodePayload(
                        ProfileContent(
                            name = "Alice Example",
                            status = "Out exploring the mesh",
                            pubKey = alice.bundle.encoded,
                            deviceTag = "0123456789abcdef",
                            protoVersion = Protocol.VERSION,
                            capabilities = Protocol.LOCAL_CAPABILITIES,
                            prekey = PrekeyInfo(id = SPK_ID, pub = spk.pub, sig = spkSig),
                            version = SENT_AT,
                            // The largest profile is one with every flag set: the open-to-chat key rides
                            // only while true, the bound-board node only while bound (a full 32-bit
                            // number is its widest encoding) and the board's signing key only while it
                            // signs (44 characters of base64), so the budget is measured with all three.
                            openToChat = true,
                            loraNode = 0xFFFFFFFFL,
                            loraKey = "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=",
                        ),
                    ),
            ),
        )
    }

    private fun typingDm(
        alice: Party,
        to: Party,
    ): WireEnvelope =
        alice.sign(
            RelayEnvelope(
                type = FrameType.TYPING,
                id = FrameId.new(),
                senderId = alice.nodeId,
                sentAt = SENT_AT,
                recipientId = to.nodeId,
                payload = WireCodec.encodePayload(TypingContent()),
            ),
            relay = false,
        )

    private fun typingGroup(alice: Party): WireEnvelope =
        alice.sign(
            RelayEnvelope(
                type = FrameType.TYPING,
                id = FrameId.new(),
                senderId = alice.nodeId,
                sentAt = SENT_AT,
                payload = WireCodec.encodePayload(TypingContent(groupId = "g-" + "a".repeat(24))),
            ),
            relay = false,
        )

    // --- budgets: cleartext frames ---

    @Test
    fun cleartextReceiptFitsOneMessage() {
        val alice = party()
        val sizes = report("cleartext-receipt", cleartextReceipt(alice), alice)
        assertTrue(sizes.legacy <= WifiAwareTransport.COORD_MSG_MAX)
        assertEquals("one message, with headroom regained", 1, sizes.parts)
    }

    @Test
    fun cleartextReactionFitsOneMessage() {
        val alice = party()
        val sizes = report("cleartext-reaction", cleartextReaction(alice), alice)
        assertTrue(sizes.legacy <= WifiAwareTransport.COORD_MSG_MAX)
        assertEquals(1, sizes.parts)
    }

    @Test
    fun typingCuesFitOneMessage() {
        val alice = party()
        val bob = party()
        val dm = report("typing-dm", typingDm(alice, bob), alice)
        val group = report("typing-group", typingGroup(alice), alice)
        assertTrue(dm.legacy <= WifiAwareTransport.COORD_MSG_MAX && group.legacy <= WifiAwareTransport.COORD_MSG_MAX)
        assertEquals(1, dm.parts)
        assertEquals(1, group.parts)
    }

    @Test
    fun fullProfileBudget() {
        val alice = party()
        val sizes = report("profile-full", fullProfile(alice, RatchetCrypto.generateKeyPair()), alice)
        assertTrue(
            "a full profile (pubKey + prekey) outgrows one message — fastFanout no-ops it today",
            sizes.legacy > WifiAwareTransport.COORD_MSG_MAX,
        )
        assertTrue("compact + fragmentation carries it in <= 3", sizes.parts <= FastFrameCodec.MAX_PARTS)
    }

    // --- budgets: v2 sealed frames (the frames Tier 0 exists for) ---

    @Test
    fun sealedCtlReceiptBudget() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        val first = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new()), relay = false)
        sealer.confirm()
        val steady = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new()), relay = false)
        val initSizes = report("sealed-receipt-init", first, alice)
        val steadySizes = report("sealed-receipt-steady", steady, alice)
        assertTrue("sealed receipts outgrow one legacy message (why Tier 0 exists)", steadySizes.legacy > WifiAwareTransport.COORD_MSG_MAX)
        assertTrue("the init form is the larger of the two", initSizes.legacy > steadySizes.legacy)
        assertTrue("compact + fragmentation carries both in <= 2", initSizes.parts <= 2 && steadySizes.parts <= 2)
    }

    @Test
    fun batchedSealedReceiptNeverRidesTheFastPlane() {
        // The executable reason AckSync structurally keeps pending batches off fastSend: a batched tick
        // (the custody escalation) outgrows even the compact fragment budget well before its 64-ack cap,
        // so the coordination plane could never carry it — escalated batches ride custody (NDP) only.
        // (Not routed through report(): that helper checkNotNull's fragmentation, and failing to fit IS
        // this test's point.)
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        sealer.confirm()
        val batch =
            alice.sign(
                sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, acks = List(16) { FrameId.new() }),
                relay = false,
            )
        val legacy = legacySize(batch)
        assertTrue("a 16-ack batch outgrows one legacy message", legacy > WifiAwareTransport.COORD_MSG_MAX)
        val compact = checkNotNull(FastFrameCodec.encodeCompact(batch)) { "batched tick must still compact-encode" }
        val frags = FastFrameCodec.fragment(compact, WifiAwareTransport.COORD_MSG_MAX, fragId = 1)
        assertTrue(
            "a 16-ack batch cannot ride the fast plane the way a single tick does (single ticks fit <= 2 fragments)",
            frags == null || frags.size > 2,
        )
    }

    @Test
    fun sealedCtlReactionBudget() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        sealer.confirm()
        val steady =
            alice.sign(
                sealer.dm(
                    FrameId.new(),
                    body = "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload(messageId = FrameId.new(), emoji = "👍"),
                ),
            )
        val sizes = report("sealed-reaction-steady", steady, alice)
        assertTrue("sealed reactions outgrow one legacy message", sizes.legacy > WifiAwareTransport.COORD_MSG_MAX)
        assertTrue(sizes.parts <= 2)
    }

    @Test
    fun shortSealedDmChatBudget() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        sealer.confirm()
        val steady = alice.sign(sealer.dm(FrameId.new(), body = "See you at the north gate in ten minutes"))
        val sizes = report("sealed-dm-40char-steady", steady, alice)
        assertTrue("even a short sealed DM outgrows one legacy message", sizes.legacy > WifiAwareTransport.COORD_MSG_MAX)
        assertTrue(sizes.parts <= 2)
    }

    // --- budgets: crypto scheme v3 (ADR 059) — the derived nonce, the compact plaintext, and the unsigned live-link tick ---

    /**
     * The v3 unsigned tick is the one-packet form on every plane: one Wi-Fi Aware message (255), one nominal
     * LoRa packet (233), and one packet at the MTU-255 ESP32 boards' measured cap. The signed v3 DM ✓✓ keeps
     * its signature and custody and stays two packets — round 2's transcoder is what takes that one down.
     */
    @Test
    fun theUnsignedV3TickFitsOnePacketOnEveryPlane() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        sealer.confirm()
        val env = sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new(), v3 = true)
        val unsigned = WireEnvelope(relay = false, sig = ByteArray(0), signed = WireCodec.encodeEnvelope(env))
        val compact = reportUnsigned("unsigned-v3-tick", unsigned)
        assertTrue("one Wi-Fi Aware message (was 2)", compact.size <= WifiAwareTransport.COORD_MSG_MAX)
        assertEquals("one nominal LoRa packet (was 2)", 1, loraParts(unsigned))
        assertEquals(
            "one packet at the ESP32 cap of $esp32PayloadCap (needs the measured TORADIO_OVERHEAD; was 2)",
            1,
            checkNotNull(LoraFrameCodec.encode(unsigned, fragId = 1, maxPayload = esp32PayloadCap)).size,
        )

        // The same tick signed and v2 — what a peer without the bit still gets — is the two-packet form.
        val signedV2 = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new()), relay = false)
        assertEquals(2, report("sealed-receipt-steady-v2", signedV2, alice).parts)
    }

    @Test
    fun v3KeepsTheSignedFormsTwoPacketsButLighter() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        val init = alice.sign(sealer.dm(FrameId.new(), body = "a".repeat(100), v3 = true))
        report("sealed-dm-100char-init-v3", init, alice)
        assertTrue(checkNotNull(loraParts(init)) <= FastFrameCodec.MAX_PARTS)
        sealer.confirm()
        val receipt = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new(), v3 = true))
        val receiptV2 = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new()))
        val v3 = report("sealed-receipt-steady-v3", receipt, alice)
        val v2 = report("sealed-receipt-steady-v2", receiptV2, alice)
        assertTrue("the signed v3 ✓✓ is ≥ 25 B lighter than v2 (${v2.compact} → ${v3.compact})", v2.compact - v3.compact >= 25)
        assertTrue("…and still custody-shaped: two packets", v3.parts == 2)
        val dm = alice.sign(sealer.dm(FrameId.new(), body = "b".repeat(100), v3 = true))
        report("sealed-dm-100char-steady-v3", dm, alice)
        assertTrue("a 100-char v3 DM rides in 2 LoRa packets", checkNotNull(loraParts(dm)) <= 2)
        val acks = List(DmAckCoalescer.MAX_LORA_TICK_ACKS) { FrameId.new() }
        val batch = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, acks = acks, v3 = true))
        val batchV2 = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, acks = acks))
        val batchSizes = report("coalesced-dm-tick-12-v3", batch, alice)
        val v2Batch = report("coalesced-dm-tick-12-v2", batchV2, alice)
        assertTrue("raw ids: ≥ 72 B lighter than the v2 batch", v2Batch.compact - batchSizes.compact >= 72)
        assertTrue(checkNotNull(LoraFrameCodec.encode(batch, fragId = 1, maxPayload = esp32PayloadCap)).size <= FastFrameCodec.MAX_PARTS)
    }

    /**
     * ADR 060: the transcoder (tag `0x05`) is what puts the **signed** v3 forms in one packet on every plane —
     * the DM ✓✓ with its signature and custody intact (221 B), a sealed reaction (229 B; two at the ESP32 cap),
     * a 40-char DM on Wi-Fi Aware (244 B) — and the profile bootstrap in two at the ESP32 cap instead of three.
     * A 100-char DM is the structural floor and stays two.
     */
    @Test
    fun theTranscoderPutsTheSignedV3FormsInOnePacket() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        sealer.confirm()
        val tick = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new(), v3 = true))
        val tickSizes = report("sealed-receipt-steady-v3", tick, alice)
        assertEquals("the signed ✓✓ in one Wi-Fi Aware message (was 2)", 1, tickSizes.transcodedParts)
        assertEquals("…in one nominal LoRa packet (was 2)", 1, transcodedLoraParts(tick))
        assertEquals("…and in one packet at the ESP32 cap of $esp32PayloadCap (was 2)", 1, transcodedLoraParts(tick, esp32PayloadCap))
        val reaction =
            alice.sign(
                sealer.dm(
                    FrameId.new(),
                    body = "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload(messageId = FrameId.new(), emoji = "👍"),
                    v3 = true,
                ),
            )
        val reactionSizes = report("sealed-reaction-steady-v3", reaction, alice)
        assertEquals("a sealed reaction in one message", 1, reactionSizes.transcodedParts)
        assertEquals("…and one nominal LoRa packet", 1, transcodedLoraParts(reaction))
        val short = alice.sign(sealer.dm(FrameId.new(), body = "See you at the north gate in ten minutes", v3 = true))
        val shortSizes = report("sealed-dm-40char-steady-v3", short, alice)
        assertEquals("a 40-char DM in one Wi-Fi Aware message (was 2)", 1, shortSizes.transcodedParts)
        assertTrue("…and still two LoRa packets (244 B: past the 231-B cap)", checkNotNull(transcodedLoraParts(short)) <= 2)
        val profile = fullProfile(alice, RatchetCrypto.generateKeyPair())
        report("profile-full-transcoded", profile, alice)
        assertEquals("the profile bootstrap in two packets at the ESP32 cap (was 3)", 2, transcodedLoraParts(profile, esp32PayloadCap))
        val acks = List(DmAckCoalescer.MAX_LORA_TICK_ACKS) { FrameId.new() }
        val batch = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, acks = acks, v3 = true))
        report("coalesced-dm-tick-12-v3-transcoded", batch, alice)
        assertTrue("a 12-ack tick in <= 2 packets at the ESP32 cap (was 3)", checkNotNull(transcodedLoraParts(batch, esp32PayloadCap)) <= 2)
        val long = alice.sign(sealer.dm(FrameId.new(), body = "b".repeat(100), v3 = true))
        report("sealed-dm-100char-steady-v3-transcoded", long, alice)
        assertTrue("a 100-char DM is the structural floor: still 2 LoRa packets", checkNotNull(transcodedLoraParts(long)) <= 2)
    }

    /**
     * The open emoji set (any RGI emoji, capped at [TextLimits.REACTION] UTF-16 units on both ends): the
     * emoji rides verbatim inside the AEAD and through the transcoder, so every extra UTF-8 byte is one
     * wire byte. The longest sequence Unicode ships (a two-person kiss with skin tones, 35 B) takes the
     * sealed v3 reaction from 229 B to 261 B — two coordination messages and two LoRa packets, the
     * pre-ADR-060 status quo — and the cap's own worst case (290 B) stays two: never three, never refused.
     * The cleartext room form has the headroom and stays one packet everywhere.
     */
    @Test
    fun theWorstCaseEmojiKeepsEveryReactionFormWithinTwoPackets() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        sealer.confirm()
        assertTrue("the fixture is a legal reaction", isValidReactionEmoji(LONGEST_RGI))
        assertEquals("the cap's worst case is exactly at the cap", TextLimits.REACTION, CAP_MAX.length)
        val longest =
            alice.sign(
                sealer.dm(
                    FrameId.new(),
                    body = "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload(FrameId.new(), LONGEST_RGI),
                    v3 = true,
                ),
            )
        val longestSizes = report("sealed-reaction-longest-rgi-v3", longest, alice)
        assertEquals("the longest RGI sequence pushes a sealed reaction back to two messages", 2, longestSizes.transcodedParts)
        assertTrue(checkNotNull(transcodedLoraParts(longest)) <= 2)
        assertTrue(checkNotNull(transcodedLoraParts(longest, esp32PayloadCap)) <= 2)
        val capMax =
            alice.sign(
                sealer.dm(
                    FrameId.new(),
                    body = "",
                    ctl = MessageContent.CTL_REACTION,
                    rp = ReactionPayload(FrameId.new(), CAP_MAX),
                    v3 = true,
                ),
            )
        report("sealed-reaction-cap-max-v3", capMax, alice)
        assertTrue("the receive cap bounds a sealed reaction at two LoRa packets", checkNotNull(transcodedLoraParts(capMax)) <= 2)
        assertTrue(checkNotNull(transcodedLoraParts(capMax, esp32PayloadCap)) <= 2)
        val room = cleartextReaction(alice, LONGEST_RGI)
        val roomSizes = report("cleartext-reaction-longest-rgi", room, alice)
        assertEquals("a room reaction keeps one message", 1, roomSizes.transcodedParts)
        assertEquals(1, transcodedLoraParts(room))
        assertEquals(1, transcodedLoraParts(room, esp32PayloadCap))
    }

    @Test
    fun fragBudgetArithmetic() {
        // 3 parts x (cap - 4 B frag header) is the ceiling for any compact frame on this plane.
        assertEquals(
            753,
            FastFrameCodec.MAX_PARTS * (WifiAwareTransport.COORD_MSG_MAX - FastFrameCodec.FRAG_HEADER_BYTES),
        )
    }

    /** A plaintext Nearby-room chat (both addressing fields null) — the frame LoRa exists to carry. */
    private fun broadcastChat(
        alice: Party,
        body: String,
        replyTo: ReplyRef? = null,
    ): WireEnvelope =
        alice.sign(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = FrameId.new(),
                senderId = alice.nodeId,
                sentAt = SENT_AT,
                payload = WireCodec.encodePayload(ChatContent(body = body, replyTo = replyTo)),
            ),
        )

    // --- budgets: the LoRa hop (Meshtastic Data.payload cap = 231 B on the air, <= 3 fragments) ---

    /**
     * The largest `Data.payload` a board behind a 255-byte BLE MTU takes in one write
     * (`LoraMeshTransport.TORADIO_OVERHEAD`, measured: 228).
     */
    private val esp32PayloadCap = 255 - LoraMeshTransport.TORADIO_OVERHEAD

    /**
     * Part count for [wire] on the LoRa hop in the untranscoded `0x03` form, or null when nothing fits <= 3
     * fragments. The pre-ADR-060 baseline — a stricter bound than the plane's own, which encodes `transcode =
     * true` (see [transcodedLoraParts]); a budget the hint promises is pinned against *that*, not this.
     */
    private fun loraParts(wire: WireEnvelope): Int? = LoraFrameCodec.encode(wire, fragId = 1)?.size

    @Test
    fun broadcastChatFitsTheLoraHop() {
        val alice = party()
        val short = checkNotNull(loraParts(broadcastChat(alice, "See you at the north gate"))) { "40-char room chat must fit" }
        val long = checkNotNull(loraParts(broadcastChat(alice, "x".repeat(200)))) { "200-char room chat must fit" }
        assertTrue("a short room post fits one LoRa packet", short == 1)
        assertTrue("a 200-char room post fits <= 3 LoRa packets", long <= FastFrameCodec.MAX_PARTS)
    }

    @Test
    fun cleartextMetadataFitsOneLoraPacket() {
        val alice = party()
        assertEquals(1, loraParts(cleartextReceipt(alice)))
        assertEquals(1, loraParts(cleartextReaction(alice)))
    }

    @Test
    fun theProfileBootstrapFitsTheLoraHop() {
        val alice = party()
        val parts =
            checkNotNull(loraParts(fullProfile(alice, RatchetCrypto.generateKeyPair()))) {
                "the profile is the key bootstrap — it MUST fit <= 3 LoRa packets or first contact never verifies"
            }
        assertTrue("profile in <= 3 LoRa packets (was $parts)", parts <= FastFrameCodec.MAX_PARTS)
    }

    @Test
    fun aSealedTickFitsTheLoraHop() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        sealer.confirm()
        val tick = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new()), relay = false)
        val parts = checkNotNull(loraParts(tick)) { "a single sealed tick must fit the LoRa hop" }
        assertTrue("sealed tick in <= 3 LoRa packets (was $parts)", parts <= FastFrameCodec.MAX_PARTS)
    }

    /**
     * ADR 039: the sealed DM is what the long-range plane now carries. Pins the ceilings the docs quote — a
     * 100-char DM rides in 2 packets steady-state and ≤ 3 with the X3DH init attached (every frame until the
     * peer's first reply), an attachment *reference* still fits, and a max-length message is `loraTooBig`.
     */
    @Test
    fun sealedDmsFitTheLoraHop() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        val init = alice.sign(sealer.dm(FrameId.new(), body = "a".repeat(100)))
        report("sealed-dm-100char-init", init, alice)
        val initParts = checkNotNull(loraParts(init)) { "a session-initial 100-char DM must fit the LoRa hop" }
        assertTrue("session-initial DM in <= 3 LoRa packets (was $initParts)", initParts <= FastFrameCodec.MAX_PARTS)

        sealer.confirm()
        val steady = alice.sign(sealer.dm(FrameId.new(), body = "b".repeat(100)))
        report("sealed-dm-100char-steady", steady, alice)
        assertTrue("a 100-char steady-state DM rides in 2 LoRa packets", checkNotNull(loraParts(steady)) <= 2)

        val withImage =
            alice.sign(sealer.dm(FrameId.new(), body = "photo", attachmentHash = "ab".repeat(32), attachmentKey = "k".repeat(44)))
        val imageParts = checkNotNull(loraParts(withImage)) { "a DM carrying an attachment reference must fit" }
        assertTrue("attachment-ref DM in <= 3 LoRa packets (was $imageParts)", imageParts <= FastFrameCodec.MAX_PARTS)

        val huge = alice.sign(sealer.dm(FrameId.new(), body = "c".repeat(TextLimits.MESSAGE)))
        assertEquals("a max-length DM is loraTooBig — it rides the radios and custody instead", null, loraParts(huge))
    }

    /**
     * ADR 054: a coalesced DM tick at its cap replaces up to twelve single ticks, so it must still cross the
     * board — checked at the real ESP32 cap (MTU 255 → a 228-B `Data.payload`), not just the nominal 231.
     */
    @Test
    fun aCoalescedDmTickFitsTheLoraHop() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        sealer.confirm()
        val acks = List(DmAckCoalescer.MAX_LORA_TICK_ACKS) { FrameId.new() }
        val tick = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, acks = acks))
        report("coalesced-dm-tick-${acks.size}", tick, alice)
        val parts =
            checkNotNull(LoraFrameCodec.encode(tick, fragId = 1, maxPayload = esp32PayloadCap)) {
                "a coalesced tick at its cap must fit the LoRa hop"
            }
        assertTrue("coalesced tick in <= 3 LoRa packets at the ESP32 cap (was ${parts.size})", parts.size <= FastFrameCodec.MAX_PARTS)
    }

    /**
     * ADR 054: a DM at the composer's budget that also carries its full complement of inline acks must still
     * cross the board — `MeshManager.inlineAcksFor` reserves [INLINE_ACK_BYTES] per ack out of the same budget.
     * Measured in the transcoded form `LoraMeshTransport` sends (ADR 060): this fixture is 596 B there against
     * a 681-B ceiling, but 675-683 B untranscoded, so pinning it on [loraParts] made the test a coin flip on
     * the crypto's own entropy once the measured on-air cap took [MeshtasticProto.MAX_PAYLOAD] from 233 to 231.
     */
    @Test
    fun aBudgetDmWithInlineAcksStillFitsTheLoraHop() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        val body = "a".repeat(LoraSizeHint.DM_BODY_BYTES - MAX_INLINE_ACKS * INLINE_ACK_BYTES)
        val dm = alice.sign(sealer.dm(FrameId.new(), body = body, acks = List(MAX_INLINE_ACKS) { FrameId.new() }))
        report("sealed-dm-budget-with-inline-acks-init", dm, alice)
        val parts = checkNotNull(transcodedLoraParts(dm)) { "a budget DM with inline acks must fit the LoRa hop" }
        assertTrue("budget DM + inline acks in <= 3 LoRa packets (was $parts)", parts <= FastFrameCodec.MAX_PARTS)
    }

    /**
     * ADR 042: the contact-card intro is a session-initial `CTL_PROFILE` DM — the X3DH init plus a full
     * presentation payload (a 32-char name, a 100-char status, an avatar hash) — and it must cross the LoRa
     * hop, since a LoRa-only pair's intro has no other path until the session exists.
     */
    @Test
    fun anIntroFitsTheLoraHop() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        val payload =
            ProfilePayload(
                name = "n".repeat(TextLimits.DISPLAY_NAME),
                status = "s".repeat(TextLimits.STATUS),
                // Random bytes, not a pattern: deflate would fold a repeated hash or name to nothing and hide its cost.
                avatarHash = Random(PROFILE_SEED).nextBytes(32).joinToString("") { "%02x".format(it) },
                version = 1_756_100_000_000L,
                openToChat = true,
                loraNode = 0xFFFFFFFFL,
                loraKey = "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=",
            )
        val intro = alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_PROFILE, pr = payload))
        report("intro-ctl-profile-init", intro, alice)
        // Measured in the form the plane sends. Since the ADR 060 flag-day `LoraMeshTransport` transcodes
        // unconditionally (it has no per-peer capability), so the `0x05` form is the bound that matters —
        // the board key (ADR 2026-09.ggq4, 35 B on this layout) took the max-size intro's legacy `0x03` form
        // to 684 B, three bytes past the three-packet ceiling, while its transcoded form is 600 B.
        val parts = checkNotNull(transcodedLoraParts(intro)) { "a session-initial intro must fit the LoRa hop" }
        assertTrue("session-initial intro in <= 3 LoRa packets (was $parts)", parts <= FastFrameCodec.MAX_PARTS)
        val esp32Parts = checkNotNull(transcodedLoraParts(intro, esp32PayloadCap)) { "and at the ESP32 line's cap" }
        assertTrue("session-initial intro in <= 3 packets at the ESP32 cap (was $esp32Parts)", esp32Parts <= FastFrameCodec.MAX_PARTS)
    }

    /**
     * ADR 2026-11.sv25: a picture carries its ThumbHash on every plane, so the two signed frames that carry one must still
     * ride the Wi-Fi Aware coordination plane within [FastFrameCodec.MAX_PARTS] messages with the largest hash (25 B): a
     * v3-sealed photo DM, session-initial and steady, and a room photo post, bare and captioned. The headroom printed is
     * what the three-part ceiling leaves over the compact form the plane would fall back to.
     */
    @Test
    fun aPictureWithItsLargestThumbStillRidesTheWifiAwarePlane() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        val thumb = TestThumbs.LARGEST
        assertEquals(25, thumb.bytes.size)
        val ceiling = FastFrameCodec.MAX_PARTS * (WifiAwareTransport.COORD_MSG_MAX - FastFrameCodec.FRAG_HEADER_BYTES)
        val caption = "Look at the view from the north ridge, worth the climb after all"

        fun fits(
            label: String,
            wire: WireEnvelope,
        ) {
            val sizes = report(label, wire, alice)
            println("size-budget: $label headroom=${ceiling - sizes.compact}B of ${ceiling}B (transcoded ${ceiling - sizes.transcoded}B)")
            assertTrue("$label within ${FastFrameCodec.MAX_PARTS} Wi-Fi Aware messages", sizes.parts <= FastFrameCodec.MAX_PARTS)
            assertTrue("$label transcoded within the same", sizes.transcodedParts <= FastFrameCodec.MAX_PARTS)
        }

        fun photoDm(body: String) =
            alice.sign(
                sealer.dm(FrameId.new(), body = body, attachmentHash = PICTURE_HASH, attachmentKey = PICTURE_KEY, v3 = true, thumb = thumb),
            )
        fits("photo-dm-thumb-init-v3", photoDm(""))
        fits("photo-dm-thumb-caption-init-v3", photoDm(caption))
        sealer.confirm()
        fits("photo-dm-thumb-steady-v3", photoDm(""))
        fits("photo-dm-thumb-caption-steady-v3", photoDm(caption))

        fun roomPhoto(body: String) =
            alice.sign(
                RelayEnvelope(
                    type = FrameType.CHAT,
                    id = FrameId.new(),
                    senderId = alice.nodeId,
                    sentAt = SENT_AT,
                    payload =
                        WireCodec.encodePayload(
                            ChatContent(body = body, attachmentHash = PICTURE_HASH, attachmentMime = "image/jpeg", thumb = thumb),
                        ),
                ),
            )
        fits("room-photo-thumb", roomPhoto(""))
        fits("room-photo-thumb-caption", roomPhoto(caption))
    }

    /**
     * ADR 2026-11.sv25 on the compact LoRa copy ([LORA_DIRECT_PLAINTEXT_BYTES], 168 B at the MTU floor): a bare picture DM
     * and a reply to a picture keep their thumb whole; a reply quoting a short line of text (a 25-character snippet) is
     * past the cap with it and fits without it, which is the copy [compactCopyOf] sends — the thumb rides the signed copy
     * instead. Measured: the shed is what puts a picture reply on the board for snippets of roughly 10 to 37 bytes; past
     * that the copy is too long thumbless too, as any DM reply that long always was.
     */
    @Test
    fun theCompactCopyOfAPictureKeepsItsThumbWhereItFits() {
        val cap = LORA_DIRECT_PLAINTEXT_BYTES
        val picture =
            MessageContent(
                body = "",
                attachmentHash = PICTURE_HASH,
                attachmentMime = "image/jpeg",
                attachmentKey = PICTURE_KEY,
                thumb = TestThumbs.LARGEST,
            )

        fun reply(snippet: String) =
            ReplyRef(
                messageId = FrameId.new(),
                authorId = NodeId.fromBytes(ByteArray(16)),
                author = "Alice",
                snippet = snippet,
                hasAttachment = snippet.isEmpty(),
            )

        fun size(content: MessageContent) = checkNotNull(MessageContentV2.encodeOrNull(content)).size
        val bare = size(picture)
        val toPicture = size(picture.copy(replyTo = reply("")))
        val quotingText = picture.copy(replyTo = reply("See you at the north gate"))
        val withThumb = size(quotingText)
        val shed = size(quotingText.copy(thumb = null))
        println(
            "lora-direct: picture bare=${bare}B reply-to-picture=${toPicture}B reply-quoting-text=${withThumb}B " +
                "(thumbless ${shed}B) cap=${cap}B",
        )
        assertTrue("a bare picture DM keeps its thumb ($bare > $cap)", bare <= cap)
        assertTrue("a reply to a picture keeps its thumb ($toPicture > $cap)", toPicture <= cap)
        assertTrue("a reply quoting text is past the cap with its thumb", withThumb > cap)
        assertTrue("…and fits without it", shed <= cap)
        assertArrayEquals(
            "the copy sheds the thumb alone",
            MessageContentV2.encodeOrNull(quotingText.copy(thumb = null)),
            checkNotNull(compactCopyOf(quotingText, cap)).plaintext,
        )
    }

    /**
     * ADR 040: the composer's "long message" hint is sized by [LoraSizeHint]'s body budgets, which must be
     * *under* the real ceilings — a draft at the budget must still fit in ≤ 3 packets in every form the hint
     * covers: a room post (deflate-hostile body, the honest upper bound — real text compresses better), a
     * session-initial DM, and each with the largest reply and an attachment reference riding along. Measured
     * in the transcoded form the plane sends (ADR 060), where the tightest of them keeps 63 B of headroom —
     * untranscoded, the DM-with-a-photo and DM-reply forms land within a byte or two of the 681-B ceiling.
     */
    @Test
    fun theComposerHintBudgetsFitTheLoraHop() {
        val alice = party()
        val bob = party()
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        val random = Random(seed = 7)
        // Printable ASCII, uniformly random: ~6.5 bits of entropy per byte, so the codec's deflate gains nothing.
        val noise = String(CharArray(LoraSizeHint.ROOM_BODY_BYTES) { (PRINTABLE_FIRST + random.nextInt(PRINTABLE_COUNT)).toChar() })
        val reply =
            ReplyRef(
                messageId = FrameId.new(),
                authorId = bob.nodeId,
                author = "n".repeat(TextLimits.DISPLAY_NAME),
                snippet = "s".repeat(REPLY_SNIPPET_MAX),
                hasAttachment = true,
            )

        fun fits(
            label: String,
            wire: WireEnvelope,
        ) {
            val parts = checkNotNull(transcodedLoraParts(wire)) { "$label must fit the LoRa hop at its hint budget" }
            assertTrue("$label in <= 3 LoRa packets (was $parts)", parts <= FastFrameCodec.MAX_PARTS)
        }
        val room = LoraSizeHint.ROOM_BODY_BYTES
        fits("room post", broadcastChat(alice, noise.take(room)))
        fits("room reply", broadcastChat(alice, noise.take(LoraSizeHint.budget(room, replying = true, attached = false)), replyTo = reply))
        val dm = LoraSizeHint.DM_BODY_BYTES
        fits("session-initial DM", alice.sign(sealer.dm(FrameId.new(), body = noise.take(dm))))
        fits(
            "session-initial DM reply",
            alice.sign(
                sealer.dm(FrameId.new(), body = noise.take(LoraSizeHint.budget(dm, replying = true, attached = false)), replyTo = reply),
            ),
        )
        fits(
            "session-initial DM with a photo",
            alice.sign(
                sealer.dm(
                    FrameId.new(),
                    body = noise.take(LoraSizeHint.budget(dm, replying = false, attached = true)),
                    attachmentHash = "ab".repeat(32),
                    attachmentKey = "k".repeat(44),
                ),
            ),
        )
    }

    /**
     * The room's LoRa budget is **one packet** at the MTU-255 floor (ADR 2026-10.rp3s): a room post rides the board
     * only when `LoraFrameCodec.encodeBest` fits it in one, so [LoraSizeHint.ROOM_BODY_BYTES] is the body that does
     * whatever the words are. Pinned with incompressible text — uniformly random printable ASCII and random emoji —
     * because the `0x05` deflate makes the fit content-dependent: ordinary prose deflates and fits more, so for it the
     * hint errs toward warning, while for noise it must never fail to warn. Its reply and attachment reserves are
     * larger than the whole budget, which is why the composer warns on any room reply or attachment.
     */
    @Test
    fun aRoomPostAtTheHintBudgetFitsOneLoraPacketAtTheMtuFloor() {
        val alice = party()
        val random = Random(seed = 11)
        val room = LoraSizeHint.ROOM_BODY_BYTES
        val ascii = String(CharArray(room) { (PRINTABLE_FIRST + random.nextInt(PRINTABLE_COUNT)).toChar() })
        // Four-byte code points, so the byte budget is reached at a quarter of the characters.
        val emoji =
            buildString {
                while (LoraSizeHint.utf8Length(this) + EMOJI_BYTES <= room) appendCodePoint(EMOJI_FIRST + random.nextInt(EMOJI_COUNT))
            }
        for ((label, body) in listOf("ascii" to ascii, "emoji" to emoji)) {
            assertTrue("$label body is at most the budget", LoraSizeHint.utf8Length(body) <= room)
            val parts = transcodedLoraParts(broadcastChat(alice, body), cap = esp32PayloadCap)
            assertEquals("a $label room post at the hint budget is one LoRa packet at the MTU floor", 1, parts)
        }
        // And the budget is the honest one: a few bytes more noise and the post needs a second packet.
        val over = String(CharArray(room + ROOM_SLACK_BYTES) { (PRINTABLE_FIRST + random.nextInt(PRINTABLE_COUNT)).toChar() })
        assertTrue("the budget is not slack", (transcodedLoraParts(broadcastChat(alice, over), cap = esp32PayloadCap) ?: 0) > 1)
        assertTrue("a room reply has no room in one packet", LoraSizeHint.REPLY_RESERVE_BYTES >= room)
        assertTrue("nor a room attachment", LoraSizeHint.ATTACHMENT_RESERVE_BYTES >= room)
    }

    /**
     * The MeshCore column (ADR 2026-11.gsqu §4 and its Stage 5c-1 amendment): an own room post rides the elided form
     * (`0x06`, the sender a 4-byte prefix) in at most two bound channel-data packets ([MeshcoreProto.CHANNEL_DATA_CAP],
     * 164 B; each part carries 152 B of the frame beside its 8-byte commitment to the other), as
     * `LoraFrameCodec.encodeBest(elide = true, bind = true)` builds it. Measured with incompressible text, as the
     * Meshtastic budget is: [LoraSizeHint.MESHCORE_ONE_PACKET_ROOM_BODY_BYTES] fits one packet and
     * [LoraSizeHint.MESHCORE_ROOM_BODY_BYTES], the composer's budget, fits two; [ROOM_SLACK_BYTES] more needs a further
     * packet at each. Every form decodes back to the frame through a resolver that knows the author.
     */
    @Test
    fun aMeshcoreRoomPostAtItsHintBudgetFitsTwoElidedPackets() {
        val alice = party()
        val cap = MeshcoreProto.CHANNEL_DATA_CAP
        val author = NodeId.toBytes(alice.nodeId)

        fun parts(body: String): Int? {
            val wire = broadcastChat(alice, body)
            val encoded =
                LoraFrameCodec.encodeBest(wire, fragId = 1, maxPayload = cap, transcode = true, elide = true, bind = true) ?: return null
            assertTrue("rides elided", encoded.elided)
            if (encoded.parts.size > 2) return encoded.parts.size
            val frame =
                if (encoded.parts.size == 1) {
                    encoded.parts.single()
                } else {
                    encoded.parts.fold(ByteArray(0)) { acc, p -> acc + checkNotNull(FastFrameCodec.parseBoundFragment(p)).payload }
                }
            val back =
                FastFrameCodec.decodeElided(
                    frame,
                ) { prefix -> listOf(author).filter { it.copyOf(prefix.size).contentEquals(prefix) } }
            assertTrue("decodes back to the frame", back.any { it.signed.contentEquals(wire.signed) })
            return encoded.parts.size
        }

        fun ascii(
            random: Random,
            bytes: Int,
        ) = String(CharArray(bytes) { (PRINTABLE_FIRST + random.nextInt(PRINTABLE_COUNT)).toChar() })

        fun emoji(
            random: Random,
            bytes: Int,
        ) = buildString {
            while (LoraSizeHint.utf8Length(this) + EMOJI_BYTES <=
                bytes
            ) {
                appendCodePoint(EMOJI_FIRST + random.nextInt(EMOJI_COUNT))
            }
        }
        for ((packets, budget) in listOf(
            1 to LoraSizeHint.MESHCORE_ONE_PACKET_ROOM_BODY_BYTES,
            2 to LoraSizeHint.MESHCORE_ROOM_BODY_BYTES,
        )) {
            for (seed in 0 until SIZE_SEEDS) {
                val random = Random(seed)
                for ((label, body) in listOf("ascii" to ascii(random, budget), "emoji" to emoji(random, budget))) {
                    val took = parts(body)
                    assertTrue(
                        "a $label MeshCore room post of ${LoraSizeHint.utf8Length(body)} B fits $packets (was $took)",
                        took != null && took <= packets,
                    )
                }
                val over = parts(ascii(random, budget + ROOM_SLACK_BYTES))
                assertTrue("the $packets-packet budget is not slack (was $over)", over == null || over > packets)
            }
            // The most incompressible ASCII that fits, printed for the record (the measured figure the budget sits under).
            val most =
                (budget..budget + ROOM_SLACK_BYTES).last { n ->
                    (0 until SIZE_SEEDS).all {
                        (parts(ascii(Random(it), n)) ?: 9) <=
                            packets
                    }
                }
            println("meshcore@$cap: an elided room post of random ASCII fits $packets packet(s) up to $most B (budget $budget B)")
        }
        assertEquals("more than two never airs", 2, MeshcoreTraits.roomPartLimit)
    }

    /**
     * A MeshCore compact DM (ADR 2026-11.gsqu §2): the seal rides COBS-framed as a contact text DM, so its cap is
     * [MeshcoreProto.DIRECT_SEAL_CAP] = 156 B, 157 B ([MeshcoreProto.DIRECT_TEXT_CAP]) on the air after COBS, whatever its
     * bytes — the worst case, a seal with no zero byte, takes the one COBS byte and no more. The plaintext budget is that
     * less the seal's 51 B, 105 B; the composer's body budget ([LoraSizeHint.dmBodyBytes]) and the inline acks out of it
     * fit with incompressible bodies, and the budget is not slack.
     */
    @Test
    fun aMeshcoreDmAtItsBudgetIsOneCompactTextAfterCobs() {
        assertEquals(156, MeshcoreProto.DIRECT_SEAL_CAP)
        assertEquals(157, MeshcoreProto.DIRECT_TEXT_CAP)
        val budget = MeshcoreTraits.directBudget()
        assertEquals(105, budget.plaintextBytes)
        for (seal in listOf(
            ByteArray(MeshcoreProto.DIRECT_SEAL_CAP) { 1 },
            ByteArray(MeshcoreProto.DIRECT_SEAL_CAP) { (it % 7).toByte() },
        )) {
            val cobs = Cobs.encode(seal)
            assertTrue("a 156-B seal is at most 157 B after COBS (was ${cobs.size})", cobs.size <= MeshcoreProto.DIRECT_TEXT_CAP)
            assertTrue("and carries no zero byte", cobs.none { it.toInt() == 0 })
        }
        assertTrue(
            "one more byte does not fit",
            Cobs.encode(ByteArray(MeshcoreProto.DIRECT_SEAL_CAP + 1) { 1 }).size > MeshcoreProto.DIRECT_TEXT_CAP,
        )
        val body = LoraSizeHint.dmBodyBytes(budget)
        val random = Random(seed = 17)

        fun ascii(bytes: Int) = String(CharArray(bytes) { (PRINTABLE_FIRST + random.nextInt(PRINTABLE_COUNT)).toChar() })

        fun plaintext(
            text: String,
            acks: Int,
        ): Int =
            MessageContent(body = text, acks = List(acks) { FrameId.new() }.takeIf { it.isNotEmpty() })
                .sealBytes(v3 = true)
                .plaintext.size
        for (acks in 0..MAX_INLINE_ACKS) {
            val bytes = body - acks * INLINE_ACK_BYTES
            if (bytes < 0) continue
            val size = plaintext(ascii(bytes), acks)
            println("meshcore-direct: body=${bytes}B acks=$acks plaintext=${size}B cap=${budget.plaintextBytes}B")
            assertTrue(
                "a DM at the MeshCore budget with $acks inline acks fits ($size > ${budget.plaintextBytes})",
                size <= budget.plaintextBytes,
            )
            assertTrue("its seal fits the COBS cap", size + LORA_DIRECT_OVERHEAD <= MeshcoreProto.DIRECT_SEAL_CAP)
        }
        assertTrue("the budget is not slack", plaintext(ascii(body + DM_SLACK_BYTES), acks = 0) > budget.plaintextBytes)
    }

    /**
     * A compact DM's plaintext cap at the MTU-255 floor (ADR 2026-10.x9fa, its PKI amendment): the firmware PKI-encrypts
     * every compact DM and refuses an encoded `Data` past 227 B (`Router.cpp:1349` at v2.8.1), so the packet is at most
     * [MeshtasticProto.MAX_PAYLOAD] less the 12-byte PKC overhead — under the floor's `want_ack` write — less the
     * [LORA_DIRECT_OVERHEAD] bytes of header and tag around the content. Derived here apart from the plane's own function,
     * and pinned at 168.
     */
    private val compactPlaintextCap: Int
        get() =
            minOf(
                MeshtasticProto.MAX_PAYLOAD - MeshtasticProto.PKC_OVERHEAD_BYTES,
                esp32PayloadCap - MeshtasticProto.WANT_ACK_FIELD_BYTES,
            ) - LORA_DIRECT_OVERHEAD

    /**
     * A DM's LoRa budget is **one compact packet** at the MTU-255 floor (ADR 2026-10.x9fa): the pair-sealed unicast carries
     * the v3 compact content inside [LORA_DIRECT_OVERHEAD] bytes of header and tag, and the firmware's PKI check bounds
     * the packet ([compactPlaintextCap]). [LoraSizeHint.DM_BODY_BYTES] covers the body
     * and the inline acks `MeshManager.inlineAcksFor` may spend out of it, at [INLINE_ACK_BYTES] each — pinned here with
     * incompressible bodies (random printable ASCII, random four-byte emoji: the compact content is not deflated, but
     * the hint must not depend on that) at every ack count, and shown not to be slack.
     */
    @Test
    fun aDmAtTheHintBudgetIsOneCompactPacketAtTheMtuFloor() {
        val cap = compactPlaintextCap
        assertEquals("the PKI check binds: 219 less the 51 around the content", 168, cap)
        val budget = LoraSizeHint.DM_BODY_BYTES
        val random = Random(seed = 13)

        fun ascii(bytes: Int) = String(CharArray(bytes) { (PRINTABLE_FIRST + random.nextInt(PRINTABLE_COUNT)).toChar() })

        fun emoji(bytes: Int) =
            buildString {
                while (LoraSizeHint.utf8Length(this) + EMOJI_BYTES <= bytes) appendCodePoint(EMOJI_FIRST + random.nextInt(EMOJI_COUNT))
            }

        fun plaintext(
            body: String,
            acks: Int,
            rm: Long? = null,
        ): Int {
            val content =
                MessageContent(
                    body = body,
                    acks = List(acks) { FrameId.new() }.takeIf { it.isNotEmpty() },
                    rm =
                        rm.takeIf {
                            acks >
                                0
                        },
                )
            return content
                .sealBytes(v3 = true)
                .also { assertEquals(EncEnvelope.VERSION_DM_V3, it.scheme) }
                .plaintext.size
        }
        for (acks in 0..MAX_INLINE_ACKS) {
            val bodyBytes = budget - acks * INLINE_ACK_BYTES
            for ((label, body) in listOf("ascii" to ascii(bodyBytes), "emoji" to emoji(bodyBytes))) {
                val size = plaintext(body, acks)
                println("lora-direct: $label body=${LoraSizeHint.utf8Length(body)}B acks=$acks plaintext=${size}B cap=${cap}B")
                assertTrue("a $label DM at the budget with $acks inline acks is one compact packet ($size > $cap)", size <= cap)
                // Read receipts (ADR 2026-11.z6jw): no byte is reserved for the mask, so the 6 B an ack's 23 leave over its 17
                // must hold it — every id read (-1) and the widest partial mask (all but the first id read) alike.
                if (acks > 0) {
                    // Up to four acks every spelling is one byte: none, all and the widest partial alike.
                    val partial = (1L shl acks) - 2
                    for (rm in listOf(-1L, partial, 0L)) {
                        val withMask = plaintext(body, acks, rm)
                        assertTrue("a $label DM with $acks acks and rm=$rm is one compact packet ($withMask > $cap)", withMask <= cap)
                    }
                }
            }
        }
        assertTrue("the budget is not slack", plaintext(ascii(budget + DM_SLACK_BYTES), acks = 0) > cap)
        assertTrue("a DM reply has no room in one packet", LoraSizeHint.REPLY_RESERVE_BYTES >= budget)
        assertTrue("nor a DM attachment", LoraSizeHint.ATTACHMENT_RESERVE_BYTES >= budget)
    }

    /**
     * Crypto 5 (ADR 2026-10.x9fa): the coalesced ✓✓'s compact copy is one packet at the MTU floor. `MeshManager`
     * splits a flush into ticks of at most [LORA_DIRECT_TICK_ACKS] ids, riders included, each a v3 `CTL_RECEIPT` inside
     * [LORA_DIRECT_PLAINTEXT_BYTES] — [compactPlaintextCap], the PKI packet less the 51 bytes around the content. The cap
     * is exact: one id more is past the packet, which the plane would refuse and the re-probe would re-air every 4 h. A
     * single id rides `ack`, which is never larger.
     */
    @Test
    fun aCompactTickAtItsCapIsOnePacketAtTheMtuFloor() {
        val cap = compactPlaintextCap
        assertEquals("the manager's budget is this floor's", cap, LORA_DIRECT_PLAINTEXT_BYTES)

        fun tick(ids: Int): Int {
            val acks = List(ids) { FrameId.new() }
            val content =
                if (ids == 1) {
                    MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = acks.single())
                } else {
                    MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = acks)
                }
            return checkNotNull(MessageContentV2.encodeOrNull(content)).size
        }
        val full = tick(LORA_DIRECT_TICK_ACKS)
        println("lora-direct tick: ${LORA_DIRECT_TICK_ACKS} ids = ${full}B, one id = ${tick(1)}B, cap ${cap}B")
        assertTrue("$LORA_DIRECT_TICK_ACKS ids are one packet ($full > $cap)", full <= cap)
        assertTrue("and the cap is not slack", tick(LORA_DIRECT_TICK_ACKS + 1) > cap)
        assertTrue(tick(1) <= cap)
        assertTrue("the signed tick keeps its own, larger cap", DmAckCoalescer.MAX_LORA_TICK_ACKS > LORA_DIRECT_TICK_ACKS)
        // Read receipts (ADR 2026-11.z6jw): a capable author's tick always carries a mask whose width depends on the tick's
        // length alone (review round 1, B1). For every length up to the cap and every read subset, the compact tick is as
        // long as the same tick with nothing read — the band never learns which were read — and the full tick with its
        // mask is still one packet.
        for (n in 1..LORA_DIRECT_TICK_ACKS) {
            val acks = List(n) { FrameId.new() }

            fun masked(read: Set<String>): Int {
                val rm = ReadMask.encode(acks, read)
                val content =
                    if (n == 1) {
                        MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = acks.single(), rm = rm)
                    } else {
                        MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = acks, rm = rm)
                    }
                return checkNotNull(MessageContentV2.encodeOrNull(content)).size
            }
            val none = masked(emptySet())
            for (bits in 0L until (1L shl n)) {
                val read = acks.filterIndexedTo(HashSet()) { i, _ -> (bits ushr i) and 1L == 1L }
                assertEquals("n=$n bits=$bits: a read moves no byte", none, masked(read))
            }
            assertTrue("$n ids and a mask are one packet ($none > $cap)", none <= cap)
            if (n == LORA_DIRECT_TICK_ACKS) {
                println("lora-direct tick with mask: $n ids = ${none}B, cap ${cap}B")
                assertTrue("the full tick with its mask keeps 6 B of slack ($none)", none <= READ_MASKED_TICK_BYTES)
            }
        }
    }

    // --- budgets: the BLE side channel (one extended-advertising page = one AUX PDU, <= 3 fragments; #13) ---

    /** Page count for [wire] on the BLE side channel (the transcoded form), or null when nothing fits <= 3. */
    private fun sidePages(wire: WireEnvelope): Int? {
        val best = FastFrameCodec.encodeBest(wire, transcode = true) ?: return null
        if (best.frame.size <= BleSideChannel.PAGE_BYTES) return 1
        return FastFrameCodec.fragment(best.frame, BleSideChannel.PAGE_BYTES, fragId = 1)?.size
    }

    /**
     * What `shouldFastFanout` admits — the plaintext room, the cleartext metadata, the profile, plus the room
     * typing cue — is what the page carries; DM-form frames (the sealed tick, a DM) never ride it. Pin that the
     * interactive set is one page each and the bootstrap profile stays inside the fragment ceiling, so a change
     * to the frame shapes or the page budget shows up here before it shows up as a silent `bleSideTooBig`.
     */
    @Test
    fun theInteractiveSetRidesOneSidePageEachAndTheProfileFitsTheCeiling() {
        val alice = party()
        val receipt = checkNotNull(sidePages(cleartextReceipt(alice)))
        val reaction = checkNotNull(sidePages(cleartextReaction(alice, "👍")))
        val typing = checkNotNull(sidePages(typingGroup(alice)))
        val short = checkNotNull(sidePages(broadcastChat(alice, "See you at the north gate")))
        val long = checkNotNull(sidePages(broadcastChat(alice, "x".repeat(200))))
        val profile = checkNotNull(sidePages(fullProfile(alice, RatchetCrypto.generateKeyPair())))
        println(
            "side-budget: receipt=$receipt reaction=$reaction typing=$typing post40=$short post200=$long " +
                "profile=$profile (page ${BleSideChannel.PAGE_BYTES}B, ceiling " +
                "${FastFrameCodec.MAX_PARTS * (BleSideChannel.PAGE_BYTES - FastFrameCodec.FRAG_HEADER_BYTES)}B)",
        )
        assertEquals("a cleartext receipt is one page", 1, receipt)
        assertEquals("a cleartext reaction is one page", 1, reaction)
        assertEquals("a typing cue is one page", 1, typing)
        assertEquals("a 40-char room post is one page", 1, short)
        assertTrue("a 200-char room post fits the ceiling", long <= FastFrameCodec.MAX_PARTS)
        assertTrue("the profile bootstrap fits the ceiling (was $profile)", profile <= FastFrameCodec.MAX_PARTS)
        assertTrue(
            "a page is one AUX PDU: under the 251-B HCI fragment and the 252-B AD structure",
            BleSideChannel.PAGE_BYTES + BleSideChannel.AD_OVERHEAD <= 251,
        )
    }

    // --- budgets: a MeshCore board (ADR 2026-10.jend: 164 B a packet over BLE, <= 3 fragments) ---

    /** One form of a frame on the MeshCore hop: its bytes and its packets at [MESHCORE_PAYLOAD] ("-": not this form). */
    private class Form(
        val frame: ByteArray?,
    ) {
        /** Packets this form takes, or null past [FastFrameCodec.MAX_PARTS]. */
        val parts: Int?
            get() = frame?.let { if (it.size <= MESHCORE_PAYLOAD) 1 else FastFrameCodec.fragment(it, MESHCORE_PAYLOAD, fragId = 1)?.size }

        override fun toString(): String = frame?.let { "${it.size}B/${parts ?: ">3"}" } ?: "-"
    }

    /** The four forms of one frame on the MeshCore hop, as the size report prints them. */
    private class MeshCoreRow(
        val today: Form,
        val unsigned: Form,
        val elided: Form,
        val both: Form,
    )

    /**
     * [wire] as today's `0x05`, then the two cuts measured for a MeshCore board: unsigned on a direct hop (item 1 —
     * the signature dropped, `relay = false`, as ADR 059's live-link tick; DM-form frames only) and elided
     * ([IdElision], item 2 — a profile's derived id and sender, everyone else's sender as a prefix and a DM's
     * recipient too). Every elided form must decode back to the frame among its candidates.
     */
    private fun meshCoreRow(
        label: String,
        wire: WireEnvelope,
        author: Party,
        knows: List<Party>,
    ): MeshCoreRow {
        val dmForm = WireCodec.decodeEnvelope(wire.signed)?.recipientId != null
        val bare = WireEnvelope(relay = false, sig = ByteArray(0), signed = wire.signed)
        val ids = knows.map { NodeId.toBytes(it.nodeId) }
        val resolve = { prefix: ByteArray -> ids.filter { it.copyOf(prefix.size).contentEquals(prefix) } }

        fun elided(w: WireEnvelope): ByteArray? {
            val frame = FastFrameCodec.encodeElided(w, prefixSender = true, prefixRecipient = true) ?: return null
            val back = FastFrameCodec.decodeElided(frame, resolve)
            assertTrue("$label: the elided form decodes back to the frame", back.any { it.signed.contentEquals(w.signed) })
            return frame
        }
        val row =
            MeshCoreRow(
                today = Form(checkNotNull(FastFrameCodec.encodeBest(wire, transcode = true)).frame),
                unsigned = Form(if (dmForm) FastFrameCodec.encodeTranscoded(bare) else null),
                elided = Form(checkNotNull(elided(wire)) { "$label must elide" }),
                both = Form(if (dmForm) elided(bare) else null),
            )
        assertTrue("$label verifies", MessageCrypto.verify(author.bundle, wire.sig, wire.signed))
        println(
            "meshcore@$MESHCORE_PAYLOAD: $label 0x05=${row.today} unsigned=${row.unsigned} " +
                "elided=${row.elided} unsigned+elided=${row.both}",
        )
        return row
    }

    /**
     * What the two cuts buy on a MeshCore board, frame by frame. Today's `0x05` forms take one more packet at 164 B
     * than at Meshtastic's 231 (the spike's Q9); dropping the signature on a direct hop and leaving out the ids the
     * receiver rebuilds take the ✓✓ and a short DM back down. The table is the measurement; the pins are the claims
     * the follow-up to ADR 2026-10.jend rests on.
     */
    @Suppress("LongMethod") // one table: every row is a frame the plane carries, measured in the same four forms
    @Test
    fun theMeshCoreHopWithAndWithoutTheCuts() {
        val alice = party()
        val bob = party()
        val both = listOf(alice, bob)
        val sealer = V2Sealer(alice, bob, RatchetCrypto.generateKeyPair())
        val init =
            meshCoreRow("sealed-dm-100char-init-v3", alice.sign(sealer.dm(FrameId.new(), body = "a".repeat(100), v3 = true)), alice, both)
        sealer.confirm()
        val tick =
            meshCoreRow(
                "sealed-receipt-steady-v3",
                alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, ack = FrameId.new(), v3 = true)),
                alice,
                both,
            )
        val reaction =
            meshCoreRow(
                "sealed-reaction-steady-v3",
                alice.sign(
                    sealer.dm(
                        FrameId.new(),
                        body = "",
                        ctl = MessageContent.CTL_REACTION,
                        rp = ReactionPayload(messageId = FrameId.new(), emoji = "👍"),
                        v3 = true,
                    ),
                ),
                alice,
                both,
            )
        val short =
            meshCoreRow(
                "sealed-dm-40char-steady-v3",
                alice.sign(sealer.dm(FrameId.new(), body = "See you at the north gate in ten minutes", v3 = true)),
                alice,
                both,
            )
        val long =
            meshCoreRow("sealed-dm-100char-steady-v3", alice.sign(sealer.dm(FrameId.new(), body = "b".repeat(100), v3 = true)), alice, both)
        val acks = List(DmAckCoalescer.MAX_LORA_TICK_ACKS) { FrameId.new() }
        meshCoreRow(
            "coalesced-dm-tick-12-v3",
            alice.sign(sealer.dm(FrameId.new(), body = "", ctl = MessageContent.CTL_RECEIPT, acks = acks, v3 = true)),
            alice,
            both,
        )
        val fixtureProfile = meshCoreRow("profile-full-fresh-id", fullProfile(alice, RatchetCrypto.generateKeyPair()), alice, both)
        val profile =
            meshCoreRow(
                "profile-full-minted-id",
                fullProfile(alice, RatchetCrypto.generateKeyPair(), id = FrameId.profileId(alice.nodeId, SENT_AT)),
                alice,
                both,
            )
        val post100 = meshCoreRow("room-chat-100char", broadcastChat(alice, "c".repeat(100)), alice, both)
        val post200 = meshCoreRow("room-chat-200char", broadcastChat(alice, "Lorem ipsum dolor sit amet ".repeat(8).take(200)), alice, both)
        val minted = fullProfile(alice, RatchetCrypto.generateKeyPair(), id = FrameId.profileId(alice.nodeId, SENT_AT))
        println(
            "meshcore@$MESHCORE_PAYLOAD: profile id as minted costs " +
                "${checkNotNull(profile.today.frame).size - checkNotNull(fixtureProfile.today.frame).size}B over the fixture's fresh id; " +
                "on Meshtastic it is lora@${MeshtasticProto.MAX_PAYLOAD}=${transcodedLoraParts(minted)} " +
                "lora@$esp32PayloadCap=${transcodedLoraParts(minted, esp32PayloadCap)}",
        )
        // init, reaction, long, post100 and post200 are measured, not pinned: the table above is their record.
        listOf(init, reaction, long, post100, post200).forEach { assertTrue(it.elided.parts != null) }
        assertEquals("today the signed ✓✓ is two packets at 164", 2, tick.today.parts)
        assertEquals("unsigned on a direct hop, the ✓✓ is one", 1, tick.unsigned.parts)
        assertEquals("…and still one with the ids elided", 1, tick.both.parts)
        assertTrue("a short DM drops a packet with both cuts", checkNotNull(short.both.parts) < checkNotNull(short.today.parts))
        // Measured on the bodies, not the frames: today's frame deflates, and how well depends on the random keys' hex.
        val profileSaved =
            checkNotNull(FrameTranscoder.transcode(minted.signed)).size -
                checkNotNull(IdElision.elide(minted.signed, prefixSender = true, prefixRecipient = true)).size
        assertTrue("the minted profile loses its derived id and sender ($profileSaved B)", profileSaved >= PROFILE_DERIVED_SAVING)
        assertEquals("…and still takes three packets: the lean profile (item 3) is what could take one off", 3, profile.elided.parts)
    }

    /**
     * Item 3's measurement: what each optional profile field costs on the MeshCore hop, elided, and what a lean
     * profile — the fields a room reader needs to verify and name a post's author — would take. Nothing here is a
     * wire form: a lean profile is only the full one with fields left out, so the sizes are what the signed object
     * would weigh, not a design (a receiver today would let it replace the full profile it holds).
     */
    @Test
    fun theLeanProfileOnTheMeshCoreHop() {
        val alice = party()
        val spk = RatchetCrypto.generateKeyPair()
        val spkSig = alice.crypto.signRaw(RatchetCrypto.spkSigningBytes(SPK_ID, spk.pub))
        val full =
            ProfileContent(
                name = "Alice Example",
                status = "Out exploring the mesh",
                // Random bytes, not a pattern: deflate would fold a repeated hash or name to nothing and hide its cost.
                avatarHash = Random(PROFILE_SEED).nextBytes(32).joinToString("") { "%02x".format(it) },
                pubKey = alice.bundle.encoded,
                deviceTag = "0123456789abcdef",
                protoVersion = Protocol.VERSION,
                capabilities = Protocol.LOCAL_CAPABILITIES,
                prekey = PrekeyInfo(id = SPK_ID, pub = spk.pub, sig = spkSig),
                version = SENT_AT,
                openToChat = true,
                loraNode = 0xFFFFFFFFL,
                loraKey = "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=",
            )

        fun frame(content: ProfileContent): ByteArray {
            val wire =
                alice.sign(
                    RelayEnvelope(
                        type = FrameType.PROFILE,
                        id = FrameId.profileId(alice.nodeId, SENT_AT),
                        senderId = alice.nodeId,
                        sentAt = SENT_AT,
                        payload = WireCodec.encodePayload(content),
                    ),
                )
            val elided = checkNotNull(FastFrameCodec.encodeElided(wire, prefixSender = true, prefixRecipient = true))
            assertArrayEquals(wire.signed, FastFrameCodec.decodeElided(elided) { emptyList() }.single().signed)
            return elided
        }

        fun parts(frame: ByteArray): Int? = Form(frame).parts
        val whole = frame(full).size
        val without =
            linkedMapOf(
                "status" to full.copy(status = ""),
                "avatarHash" to full.copy(avatarHash = null),
                "deviceTag" to full.copy(deviceTag = null),
                "protoVersion" to full.copy(protoVersion = null),
                "capabilities" to full.copy(capabilities = null),
                "prekey" to full.copy(prekey = null),
                "openToChat" to full.copy(openToChat = false),
                "loraNode" to full.copy(loraNode = null),
                "loraKey" to full.copy(loraKey = null),
            )
        without.forEach { (field, content) ->
            println("meshcore@$MESHCORE_PAYLOAD: profile field $field costs ${whole - frame(content).size}B")
        }
        val lean = ProfileContent(name = full.name, status = "", pubKey = full.pubKey, version = SENT_AT)
        val leanCaps = lean.copy(protoVersion = Protocol.VERSION, capabilities = Protocol.LOCAL_CAPABILITIES)
        val leanShort = lean.copy(name = "Alice")
        val leanLongest = lean.copy(name = LONGEST_NAME)
        assertEquals(TextLimits.DISPLAY_NAME, LONGEST_NAME.length)
        val rows =
            linkedMapOf(
                "full (with avatar)" to frame(full),
                "lean: name+pubKey+version" to frame(lean),
                "lean + protoVersion+capabilities" to frame(leanCaps),
                "lean, 5-char name" to frame(leanShort),
                "lean, ${TextLimits.DISPLAY_NAME}-char name" to frame(leanLongest),
            )
        rows.forEach { (label, f) -> println("meshcore@$MESHCORE_PAYLOAD: profile $label ${f.size}B/${parts(f)}") }
        assertEquals("the full profile takes three packets even elided", 3, parts(checkNotNull(rows["full (with avatar)"])))
        assertTrue("a lean profile takes at most two", checkNotNull(parts(frame(leanLongest))) <= 2)
    }

    @Test
    fun loraFragmentCeilingArithmetic() {
        // 3 parts x (231-B payload - 4-B fragment header) is the most any compact frame can carry over LoRa: the
        // firmware transmits at most a 237-byte Data, and Knit's private portnum plus the payload framing take 6.
        assertEquals(231, MeshtasticProto.MAX_PAYLOAD)
        assertEquals(681, FastFrameCodec.MAX_PARTS * (MeshtasticProto.MAX_PAYLOAD - FastFrameCodec.FRAG_HEADER_BYTES))
    }

    private companion object {
        /** A sealed picture's ciphertext hash and key, in their canonical forms so the v3 layout takes them raw. */
        val PICTURE_HASH = "ab".repeat(32)
        val PICTURE_KEY = b64(ByteArray(32) { it.toByte() })

        /** A full compact ✓✓ (nine ids) with its read mask: 158 B of ids and header plus 4 B of mask (ADR 2026-11.z6jw). */
        const val READ_MASKED_TICK_BYTES = 162

        /** 👩🏽‍❤️‍💋‍👨🏼 — the longest RGI emoji sequence Unicode ships: 10 code points, 15 UTF-16 units, 35 B UTF-8. */
        const val LONGEST_RGI = "\uD83D\uDC69\uD83C\uDFFD\u200D\u2764\uFE0F\u200D\uD83D\uDC8B\u200D\uD83D\uDC68\uD83C\uDFFC"

        /** The largest string the receive cap admits: 16 × 👍 = 32 UTF-16 units, 64 B UTF-8. */
        val CAP_MAX = "👍".repeat(TextLimits.REACTION / 2)
        const val PRINTABLE_FIRST = 0x21
        const val PRINTABLE_COUNT = 0x5E

        /** Emoji from the Emoticons block (U+1F600..U+1F64F): four UTF-8 bytes each, and no deflate gain. */
        const val EMOJI_FIRST = 0x1F600
        const val EMOJI_COUNT = 0x50
        const val EMOJI_BYTES = 4

        /** How far past [LoraSizeHint.DM_BODY_BYTES] a body must go before it no longer fits one compact packet. */
        const val DM_SLACK_BYTES = 20

        /**
         * How far past the room budget a noise body must already need a second packet: the budget sits a few bytes
         * under the measured one-packet maximum (109 B of random printable ASCII at 228, 2026-10-29): the hint warns a
         * few bytes early on noise, and never stays quiet past what fits.
         */
        const val ROOM_SLACK_BYTES = 24
        const val HYBRID_TEMPLATE = "DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM_RAW"
        const val SIG_TEMPLATE = "ED25519_RAW"
        const val SPK_ID = 1

        /** Seeds each MeshCore room budget is measured over. */
        const val SIZE_SEEDS = 8

        /** A MeshCore companion's channel-data payload over BLE on an ESP32 board (the spike's Q1: 165 less one). */
        const val MESHCORE_PAYLOAD = 164

        /** The minted profile id's ~50 B of text and the sender's 17 B, each down to a 1-byte null. */
        const val PROFILE_DERIVED_SAVING = 60
        const val PROFILE_SEED = 0x1EA9

        /** A display name at the cap, spelled like one so deflate cannot fold it. */
        const val LONGEST_NAME = "Maximiliana Ortega de la Cruz Jr"

        /** Fixed realistic clocks so every run measures identical frames. */
        const val SENT_AT = 1_755_700_000_000L
        const val SESSION_AT = 1_755_700_000_000L
    }
}
