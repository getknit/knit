package app.getknit.knit.mesh.protocol

import app.getknit.knit.identity.DeviceTag
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** keyed-v1's clock: Alice's profile stamp, the one `KeyedVectorTest` counts every frame from. */
internal const val KEYED_PUBLISHED_AT = 1_756_100_000_000L

/**
 * `keyed-v1.json`'s post-quantum entries (ADR 2026-11.d97g, the pqxdh contract §4, §5 and Vectors), for [KeyedVectorTest]:
 * Alice's `pqkeys` frame (`frames.alicePqKeys`), her profile carrying `CAP_PQ` and `pqv` (`frames.aliceProfilePq`), and
 * `pqkeysRejects`, each one of her frames a receiver refuses with the `DropReason` it names. Every frame is rebuilt byte for
 * byte: the ML-DSA-87 signature is FIPS 204's deterministic variant ([PqVectors]).
 */
internal class KeyedPqVectors(
    private val alice: VectorParty,
) {
    /** Alice's `pqkeys` frame as `MeshManager.publishPqKeysIfOwed` builds it: her KEM prekey 1, version = `sentAt`. */
    fun pqKeysFrame(): RelayEnvelope =
        PqVectors.pqKeysFrame(alice, FrameId.fromBytes(fixtureBytes(16, PQKEYS_ID_SEED)), PQ_AT, PQ_AT, PqVectors.aliceKem1)

    /** Alice's profile after the publish: the ratchet bits, `CAP_PQ` beside them, and `pqv` naming that frame's version. */
    fun profilePqFrame(): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.PROFILE,
            id = "profile-${alice.nodeId}-$PROFILE_PQ_AT",
            senderId = alice.nodeId,
            sentAt = PROFILE_PQ_AT,
            payload =
                WireCodec.encodePayload(
                    ProfileContent(
                        name = "Alice",
                        status = "Testing the wire",
                        pubKey = alice.bundle.encoded,
                        deviceTag = DeviceTag.derive("vector-device-alice"),
                        protoVersion = Protocol.VERSION,
                        capabilities = PQ_CAPABILITIES,
                        version = 2L,
                        pqv = PQ_AT,
                    ),
                ),
        )

    /**
     * One `pqkeys` frame a receiver refuses: [after] names the frame it pinned first (null: it holds nothing post-quantum for
     * Alice, only her bundle), [now] its clock, and [drop] the `DropReason` the pipeline records (`InboundPipeline.handlePqKeys`).
     */
    class PqReject(
        val name: String,
        val note: String,
        val after: String?,
        val now: Long,
        val drop: DropReason,
        val frame: RelayEnvelope,
    )

    private fun id(seed: Int) = FrameId.fromBytes(fixtureBytes(16, seed))

    fun rejects(): List<PqReject> = signatureRejects() + clockRejects()

    private fun signatureRejects(): List<PqReject> {
        val kem = PqVectors.aliceKem1
        return listOf(
            PqReject(
                "badMlDsaSignature",
                "idk.sig's first byte xor 1: every other check passes, and the ML-DSA-87 verify over the signed bytes rebuilt from " +
                    "the pinned bundle fails (contract §4 step 8)",
                null,
                PQ_AT,
                DropReason.PQKEYS_IDK_SIG_INVALID,
                PqVectors.pqKeysFrame(alice, id(25), PQ_AT, PQ_AT, kem, idkSig = { PqVectors.flipped(it) }),
            ),
            PqReject(
                "badPqspkSignature",
                "kem.sig's first byte xor 1: the KEM prekey's Ed25519 signature (knit/dm/v4/pqspk) fails under the pinned key " +
                    "(step 5), before the modulus check and any ML-DSA verify",
                null,
                PQ_AT,
                DropReason.PQKEYS_KEM_SIG_INVALID,
                PqVectors.pqKeysFrame(alice, id(26), PQ_AT, PQ_AT, kem, kemSig = { PqVectors.flipped(it) }),
            ),
            PqReject(
                "changedIdentityKey",
                "after alicePqKeys is pinned, a newer frame carrying another ML-DSA-87 key (xi = fixtureBytes(32, " +
                    "${PqVectors.SEED_OTHER_XI})), validly signed under it: the pin refuses it (step 7) and counts pqPinRefused",
                "alicePqKeys",
                PQ_AT + MINUTE,
                DropReason.PQKEYS_PIN_REFUSED,
                PqVectors.pqKeysFrame(
                    alice,
                    id(27),
                    PQ_AT + MINUTE,
                    PQ_AT + MINUTE,
                    kem,
                    xi = fixtureBytes(PqCrypto.MLDSA_SEED_BYTES, PqVectors.SEED_OTHER_XI),
                ),
            ),
            PqReject(
                "olderVersion",
                "after alicePqKeys is pinned, a validly signed frame one version older: ignored before any signature is checked " +
                    "(step 4's order), so a replay never reaches an ML-DSA verify",
                "alicePqKeys",
                PQ_AT + MINUTE,
                DropReason.PQKEYS_STALE,
                PqVectors.pqKeysFrame(alice, id(28), PQ_AT + MINUTE, PQ_AT - 1, kem),
            ),
        )
    }

    private fun clockRejects(): List<PqReject> {
        val kem = PqVectors.aliceKem1
        val future = PQ_AT + Protocol.MAX_FUTURE_SKEW_MS + 1
        val aged = PQ_AT - PqReadiness.PQ_PREKEY_MAX_AGE_MS - 1
        return listOf(
            PqReject(
                "equalVersionHeld",
                "the contrast to pqkeysAccepts' equalVersionNoPrekey: alicePqKeys pinned and its prekey still held, its content " +
                    "re-served in a fresh frame at the same version is ignored (step 4), before any signature is checked",
                "alicePqKeys",
                PQ_AT + MINUTE,
                DropReason.PQKEYS_STALE,
                reWrap(38, PQ_AT + MINUTE),
            ),
            PqReject(
                "overCap",
                "alicePqKeys' content in a frame whose signed bytes are MAX_PQKEYS_SIGNED_BYTES + 1 (10,241), padded inside its " +
                    "payload with an unknown key ('pad', a byte string) a reader skips, so its envelope and routing fields are " +
                    "alicePqKeys' own and the payload decodes to the same content: dropped at the door before decode, as an " +
                    "oversized profile is",
                null,
                PQ_AT,
                DropReason.PQKEYS_OVERSIZE,
                overCapPqKeysFrame(),
            ),
            PqReject(
                "futureVersion",
                "version = now + MAX_FUTURE_SKEW_MS (5 min) + 1 at the fixed now: refused, never clamped (step 4, revision 1)",
                null,
                PQ_AT,
                DropReason.PQKEYS_FUTURE,
                PqVectors.pqKeysFrame(alice, id(29), PQ_AT, future, kem),
            ),
            PqReject(
                "agedVersion",
                "version = now - PQ_PREKEY_MAX_AGE (28 days) - 1 at the fixed now: refused, never pinned or stored (step 4, " +
                    "revision 8). One millisecond younger is accepted",
                null,
                PQ_AT,
                DropReason.PQKEYS_AGED,
                PqVectors.pqKeysFrame(alice, id(30), PQ_AT, aged, kem),
            ),
        )
    }

    /**
     * [pqKeysFrame]'s content in a frame whose `signed` is one byte over the cap, padded inside the payload: the content's
     * three-entry CBOR map becomes four, the fourth an unknown key `pad` with a byte string, which `WireCodec`
     * (`ignoreUnknownKeys`) skips. Nothing a router reads (`recipientId`, `group`, the id) is touched. A byte string's
     * length prefix grows at 24, 256 and 65,536, so a step can overshoot by its width: walk back to the size.
     */
    private fun overCapPqKeysFrame(): RelayEnvelope {
        val target = PqKeysContent.MAX_SIGNED_BYTES + 1
        val base = PqVectors.pqKeysFrame(alice, id(PQKEYS_OVER_CAP_ID_SEED), PQ_AT, PQ_AT, PqVectors.aliceKem1)
        check(base.payload[0] == CBOR_MAP_OF_3) { "PqKeysContent encodes as a three-entry map" }

        fun frame(n: Int) =
            RelayEnvelope(
                type = base.type,
                id = base.id,
                senderId = base.senderId,
                sentAt = base.sentAt,
                payload = byteArrayOf(CBOR_MAP_OF_4) + base.payload.copyOfRange(1, base.payload.size) + PAD_KEY + cborBytes(n),
            )
        var n = maxOf(0, target - WireCodec.encodeEnvelope(frame(0)).size)
        while (n > 0 && WireCodec.encodeEnvelope(frame(n)).size > target) n--
        val env = frame(n)
        check(WireCodec.encodeEnvelope(env).size == target) { "no padding length makes a $target-byte pqkeys frame" }
        val decoded = checkNotNull(WireCodec.decodePayload<PqKeysContent>(env.payload)) { "the padded payload still decodes" }
        check(WireCodec.encodePayload(decoded).contentEquals(base.payload)) { "to alicePqKeys' own content" }
        return env
    }

    /** A CBOR byte string of [n] zero bytes, with its definite-length head (major type 2). */
    @Suppress("MagicNumber") // RFC 8949's head encodings
    private fun cborBytes(n: Int): ByteArray {
        val head =
            when {
                n < 24 -> byteArrayOf((0x40 or n).toByte())
                n < 256 -> byteArrayOf(0x58, n.toByte())
                else -> byteArrayOf(0x59, (n ushr 8).toByte(), n.toByte())
            }
        return head + ByteArray(n)
    }

    /** A `pqkeys` frame a receiver pins: an inside edge of a clock window, or the equal-version exception (revision 10). */
    class PqAccept(
        val name: String,
        val note: String,
        val after: String?,
        /** The frame [after] pinned was then evicted from the pool: the pin and its version floor stay, the prekey does not. */
        val prekeyEvicted: Boolean,
        val now: Long,
        val frame: RelayEnvelope,
    )

    /** [pqKeysFrame]'s content, byte for byte, in a fresh frame: a spool re-wrap (contract §5), not a publish. */
    private fun reWrap(
        seed: Int,
        sentAt: Long,
    ): RelayEnvelope {
        val base = pqKeysFrame()
        return RelayEnvelope(type = base.type, id = id(seed), senderId = base.senderId, sentAt = sentAt, payload = base.payload)
    }

    fun accepts(): List<PqAccept> {
        val kem = PqVectors.aliceKem1
        return listOf(
            PqAccept(
                "futureVersionEdge",
                "version = now + MAX_FUTURE_SKEW_MS exactly: inside the window, pinned. A port that refuses at >= fails here",
                null,
                false,
                PQ_AT,
                PqVectors.pqKeysFrame(alice, id(35), PQ_AT, PQ_AT + Protocol.MAX_FUTURE_SKEW_MS, kem),
            ),
            PqAccept(
                "agedVersionEdge",
                "version = now - PQ_PREKEY_MAX_AGE (28 days) exactly: inside the window, pinned. A port that refuses at <= fails here",
                null,
                false,
                PQ_AT,
                PqVectors.pqKeysFrame(alice, id(36), PQ_AT, PQ_AT - PqReadiness.PQ_PREKEY_MAX_AGE_MS, kem),
            ),
            PqAccept(
                "equalVersionNoPrekey",
                "alicePqKeys was pinned, then its frame and prekey were evicted from the pool while the pin and its version " +
                    "floor stayed. Its content re-served in a fresh frame (a re-wrap) at the same version is accepted and " +
                    "re-pins the prekey: an equal version is ignored only while a prekey is held (step 4, revision 10)",
                "alicePqKeys",
                true,
                PQ_AT + MINUTE,
                reWrap(37, PQ_AT + MINUTE),
            ),
        )
    }

    /**
     * What a receiver with post-quantum on does with Alice's `pqkeys` [wire] at [now], holding [held] (or nothing) for her:
     * `InboundPipeline.handlePqKeys`' steps in the contract's order, over the same primitives, cheap checks first. Null is a
     * pin. A mirror for the vectors' own consistency (each reject fails exactly where it says, and nowhere earlier); the
     * pipeline's own replay of these entries is owed to `InboundPipelineTest`.
     */
    fun verdict(
        wire: ByteArray,
        now: Long,
        held: PqKeysContent?,
        floor: Long? = held?.version,
    ): DropReason? {
        val envelope = checkNotNull(WireCodec.decodeWire(wire))
        if (envelope.signed.size > PqKeysContent.MAX_SIGNED_BYTES) return DropReason.PQKEYS_OVERSIZE
        assertTrue("the frame signature verifies", MessageCrypto.verify(alice.bundle, envelope.sig, envelope.signed))
        val relay = checkNotNull(WireCodec.decodeEnvelope(envelope.signed))
        assertEquals(FrameType.PQKEYS, relay.type)
        val content = checkNotNull(WireCodec.decodePayload<PqKeysContent>(relay.payload))
        return orderVerdict(content, now, held?.version, floor) ?: signatureVerdict(content, held)
    }

    /**
     * Steps 3 and 4: the lengths, the clock window, and the order against the frame [held] and the pin's version [floor],
     * which outlives an evicted frame. With a frame held, an equal or older version is ignored; with none, only an older
     * one (revision 10), as `PeerPqRepository.staleFor` rules.
     */
    @Suppress("ReturnCount") // one refusal per step
    private fun orderVerdict(
        content: PqKeysContent,
        now: Long,
        held: Long?,
        floor: Long?,
    ): DropReason? {
        val wellFormed =
            content.kem.id >= 1 &&
                listOf(
                    content.kem.pub.size to PqCrypto.MLKEM_EK_BYTES,
                    content.kem.sig.size to ED25519_SIG_BYTES,
                    content.idk.pub.size to PqCrypto.MLDSA_PK_BYTES,
                    content.idk.sig.size to PqCrypto.MLDSA_SIG_BYTES,
                ).all { (size, want) -> size == want }
        if (!wellFormed) return DropReason.PQKEYS_MALFORMED
        if (content.version > now + Protocol.MAX_FUTURE_SKEW_MS) return DropReason.PQKEYS_FUTURE
        if (PqReadiness.aged(content.version, now)) return DropReason.PQKEYS_AGED
        val stale = if (held != null) content.version <= maxOf(held, floor ?: Long.MIN_VALUE) else floor != null && content.version < floor
        if (stale) return DropReason.PQKEYS_STALE
        return null
    }

    /** Steps 5 to 8: `kem.sig`, the modulus check, the pin and `idk.sig`. */
    @Suppress("ReturnCount") // one refusal per step
    private fun signatureVerdict(
        content: PqKeysContent,
        held: PqKeysContent?,
    ): DropReason? {
        if (!MessageCrypto.verify(alice.bundle, content.kem.sig, RatchetCrypto.pqspkSigningBytes(content.kem.id, content.kem.pub))) {
            return DropReason.PQKEYS_KEM_SIG_INVALID
        }
        if (!PqCrypto.acceptsEncapsulationKey(content.kem.pub)) return DropReason.PQKEYS_KEM_INVALID
        if (held != null && !held.idk.pub.contentEquals(content.idk.pub)) return DropReason.PQKEYS_PIN_REFUSED
        val signed =
            RatchetCrypto.pqkeysSigningBytes(
                alice.nodeId,
                alice.bundle.sigPublicKey(),
                alice.bundle.dhPublicKey(),
                content.version,
                content.kem.id,
                content.kem.pub,
            )
        return if (PqCrypto.mlDsaVerify(content.idk.pub, signed, content.idk.sig)) null else DropReason.PQKEYS_IDK_SIG_INVALID
    }

    fun content(wire: ByteArray): PqKeysContent =
        checkNotNull(
            WireCodec.decodePayload<PqKeysContent>(
                checkNotNull(WireCodec.decodeEnvelope(checkNotNull(WireCodec.decodeWire(wire)).signed)).payload,
            ),
        )

    /** `frames.alicePqKeys` and `frames.aliceProfilePq`, rebuilt from [frames] byte for byte, and what each must carry. */
    fun assertFrames(frames: JsonObject) {
        fun wire(name: String) =
            frames
                .getValue(name)
                .jsonObject
                .getValue("wire")
                .jsonPrimitive.content
                .fromHex()
        for ((name, frame) in listOf("alicePqKeys" to pqKeysFrame(), "aliceProfilePq" to profilePqFrame())) {
            assertEquals("keyed vector '$name' drifted", wire(name).toHex(), alice.signedWire(frame).toHex())
            val envelope = checkNotNull(WireCodec.decodeWire(wire(name)))
            assertTrue(MessageCrypto.verify(alice.bundle, envelope.sig, envelope.signed))
        }
        assertNull("a receiver holding nothing pins alicePqKeys", verdict(wire("alicePqKeys"), PQ_AT, held = null))
        val content = content(wire("alicePqKeys"))
        assertArrayEquals(alice.pqPublicKey(), content.idk.pub)
        assertEquals(PQ_AT, content.version)
        assertEquals(RatchetPqKats.PQKEYS_VERSION, content.version)
        val profile =
            checkNotNull(
                WireCodec.decodePayload<ProfileContent>(
                    checkNotNull(WireCodec.decodeEnvelope(checkNotNull(WireCodec.decodeWire(wire("aliceProfilePq"))).signed)).payload,
                ),
            )
        assertEquals(Protocol.CAP_PQ, checkNotNull(profile.capabilities) and Protocol.CAP_PQ)
        assertEquals("pqv names the newest pqkeys version", content.version, profile.pqv)
    }

    /** `pqkeysRejects`: each rebuilt byte for byte and refused with its stated drop at its stated `now` and holding. */
    fun assertRejects(
        pinned: JsonObject,
        frames: JsonObject,
    ) {
        val rejects = rejects()
        assertEquals(rejects.map { it.name }.toSet(), pinned.keys)
        val alicePqKeys =
            content(
                frames
                    .getValue("alicePqKeys")
                    .jsonObject
                    .getValue("wire")
                    .jsonPrimitive.content
                    .fromHex(),
            )
        for (reject in rejects) {
            val entry = pinned.getValue(reject.name).jsonObject
            val wire =
                entry
                    .getValue("wire")
                    .jsonPrimitive.content
                    .fromHex()
            assertEquals(reject.name, alice.signedWire(reject.frame).toHex(), wire.toHex())
            val held =
                entry
                    .getValue("after")
                    .jsonPrimitive.contentOrNull
                    ?.let { alicePqKeys }
            val drop = DropReason.valueOf(entry.getValue("drop").jsonPrimitive.content)
            assertEquals(reject.name, drop, verdict(wire, entry.getValue("now").jsonPrimitive.long, held))
        }
    }

    /** `pqkeysAccepts`: each rebuilt byte for byte and pinned at its stated `now` and holding. */
    fun assertAccepts(
        pinned: JsonObject,
        frames: JsonObject,
    ) {
        val accepts = accepts()
        assertEquals(accepts.map { it.name }.toSet(), pinned.keys)
        val alicePqKeys =
            content(
                frames
                    .getValue("alicePqKeys")
                    .jsonObject
                    .getValue("wire")
                    .jsonPrimitive.content
                    .fromHex(),
            )
        for (accept in accepts) {
            val entry = pinned.getValue(accept.name).jsonObject
            val wire =
                entry
                    .getValue("wire")
                    .jsonPrimitive.content
                    .fromHex()
            assertEquals(accept.name, alice.signedWire(accept.frame).toHex(), wire.toHex())
            assertEquals(accept.name, "PINNED", entry.getValue("expect").jsonPrimitive.content)
            val after =
                entry
                    .getValue("after")
                    .jsonPrimitive.contentOrNull
                    ?.let { alicePqKeys }
            val evicted = entry.getValue("prekeyEvicted").jsonPrimitive.boolean
            val held = after?.takeIf { !evicted }
            assertNull(accept.name, verdict(wire, entry.getValue("now").jsonPrimitive.long, held, floor = after?.version))
        }
    }

    fun alicePqKeysJson(): JsonObject =
        buildJsonObject {
            put("sender", "alice")
            put("version", PQ_AT)
            put("kemPrekey", PqVectors.aliceKem1.name)
            put("kemId", PqVectors.aliceKem1.id)
            put("kemSeed", PqVectors.aliceKem1.seed.toHex())
            put("idkPub", alice.pqPublicKey().toHex())
            put("signedBytes", WireCodec.encodeEnvelope(pqKeysFrame()).size)
            put("maxSignedBytes", PqKeysContent.MAX_SIGNED_BYTES)
            put(
                "note",
                "kem.sig is Ed25519 over pqspkSigningBytes; idk.sig is ML-DSA-87 (FIPS 204's deterministic variant here, hedged " +
                    "in the app) over pqkeysSigningBytes rebuilt from the pinned bundle: verify both, never compare",
            )
            put("wire", alice.signedWire(pqKeysFrame()).toHex())
        }

    fun aliceProfilePqJson(): JsonObject =
        buildJsonObject {
            put("sender", "alice")
            put("capabilities", PQ_CAPABILITIES)
            put("capabilitiesHex", "0x%x".format(PQ_CAPABILITIES))
            put("pqv", PQ_AT)
            put("wire", alice.signedWire(profilePqFrame()).toHex())
        }

    fun rejectsJson(): JsonObject =
        buildJsonObject {
            for (reject in rejects()) {
                putJsonObject(reject.name) {
                    put("note", reject.note)
                    put("sender", "alice")
                    put("after", reject.after)
                    put("now", reject.now)
                    put("drop", reject.drop.name)
                    put("pipelineReplay", true)
                    put("signedBytes", WireCodec.encodeEnvelope(reject.frame).size)
                    put("wire", alice.signedWire(reject.frame).toHex())
                }
            }
        }

    fun acceptsJson(): JsonObject =
        buildJsonObject {
            for (accept in accepts()) {
                putJsonObject(accept.name) {
                    put("note", accept.note)
                    put("sender", "alice")
                    put("after", accept.after)
                    put("prekeyEvicted", accept.prekeyEvicted)
                    put("now", accept.now)
                    put("expect", "PINNED")
                    put("pipelineReplay", true)
                    put("signedBytes", WireCodec.encodeEnvelope(accept.frame).size)
                    put("wire", alice.signedWire(accept.frame).toHex())
                }
            }
        }

    private companion object {
        /** Alice's `pqkeys` publish: its `sentAt` and version, 5 s after her profile; her post-quantum profile a second later. */
        const val PQ_AT = KEYED_PUBLISHED_AT + 5_000L
        const val PROFILE_PQ_AT = KEYED_PUBLISHED_AT + 6_000L
        const val MINUTE = 60_000L
        const val PQKEYS_ID_SEED = 24
        const val PQKEYS_OVER_CAP_ID_SEED = 34
        const val ED25519_SIG_BYTES = 64
        const val CBOR_MAP_OF_3: Byte = 0xA3.toByte()
        const val CBOR_MAP_OF_4: Byte = 0xA4.toByte()

        /** The unknown key `overCap` pads under: CBOR text "pad". */
        val PAD_KEY = byteArrayOf(0x63) + "pad".encodeToByteArray()

        /** keyed-v1's v1 capabilities with the ratchet bits `CAP_PQ` rides beside (contract §2), and `CAP_PQ`. */
        const val PQ_CAPABILITIES =
            0x9L or Protocol.CAP_RATCHET or Protocol.CAP_INLINE_ACK or Protocol.CAP_CRYPTO_V3 or Protocol.CAP_PQ
    }
}
