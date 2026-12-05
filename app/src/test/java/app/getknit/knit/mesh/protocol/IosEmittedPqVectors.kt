package app.getknit.knit.mesh.protocol

import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.sealBytes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * Carol's post-quantum frames as the iPhone emits them (`ios-emitted-v1.json`, knit-ios, the pqxdh contract's Vectors):
 * her `pqkeys` frame, her profile carrying `CAP_PQ` and `pqv`, a v4 init she seals to Alice, a v4 init iOS's stand-in for
 * Alice seals to her and her v3 answer, and the file's `pq` section with the KEM prekeys, her identity key, every seal's
 * draws and the two replays. Every signature is verified, never compared: CryptoKit randomizes Ed25519 and ML-DSA. Every
 * frame re-encodes byte for byte, and each seal is rebuilt here from its recorded draws (the `kct` and secret iOS's
 * encapsulation produced, handed back through the seam by [Draw.RecordedKem]) to the same signed bytes.
 */
internal class IosEmittedPqVectors(
    private val file: JsonObject,
    private val alice: VectorParty,
    private val carol: VectorParty,
    /** `ratchet.prekeys`, A9's signed prekeys. */
    private val prekeys: Map<String, VectorPrekey>,
) {
    private val pq: JsonObject = file.getValue("pq").jsonObject
    private val identities = mapOf("alice" to alice, "carol" to carol)

    private fun frame(name: String): JsonObject =
        file
            .getValue("frames")
            .jsonObject
            .getValue(name)
            .jsonObject

    private fun seal(name: String): JsonObject =
        pq
            .getValue("seals")
            .jsonObject
            .getValue(name)
            .jsonObject

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.hex(key: String): ByteArray = str(key).fromHex()

    /** The KEM prekeys of `pq.kemPrekeys`, each checked against its fixed seed: `d‖z = fixtureBytes(64, seedSeed)`. */
    val kemPrekeys: Map<String, VectorKemPrekey> by lazy {
        pq.getValue("kemPrekeys").jsonObject.mapValues { (name, element) ->
            val e = element.jsonObject
            val prekey = VectorKemPrekey(name, e.getValue("id").jsonPrimitive.int, e.getValue("seedSeed").jsonPrimitive.int)
            assertArrayEquals("$name's seed", e.hex("seed"), prekey.seed)
            assertArrayEquals("$name's encapsulation key derives from its seed", e.hex("ek"), prekey.pub)
            prekey
        }
    }

    /** A frame from [sender] as the file lists it: its signature verifies, and both layers re-encode to their own bytes. */
    private fun relayOf(
        wireBytes: ByteArray,
        sender: VectorParty,
        name: String,
    ): Pair<WireEnvelope, RelayEnvelope> {
        val wire = checkNotNull(WireCodec.decodeWire(wireBytes)) { "$name does not decode" }
        assertArrayEquals("$name's WireEnvelope re-encodes differently", wireBytes, WireCodec.encodeWire(wire))
        assertTrue("$name's signature does not verify", MessageCrypto.verify(sender.bundle, wire.sig, wire.signed))
        val relay = checkNotNull(WireCodec.decodeEnvelope(wire.signed)) { "$name's RelayEnvelope does not decode" }
        assertArrayEquals("$name's RelayEnvelope re-encodes differently", wire.signed, WireCodec.encodeEnvelope(relay))
        assertEquals("$name's sender", sender.nodeId, relay.senderId)
        return wire to relay
    }

    /**
     * `carolPqKeys` (contract §4): the Ed25519 frame signature, `kem.sig` over `pqspkSigningBytes` and `idk.sig` over
     * `pqkeysSigningBytes` rebuilt from her bundle all verify; the KEM key is `carolKem1`'s and passes the modulus check;
     * the ML-DSA key is the one her Ed25519 seed derives (ξ as `pq.identityKey` lists it); the version is `pq.pqKeysVersion`.
     */
    fun assertPqKeys() {
        val entry = frame(pq.str("pqKeysFrame"))
        val (wire, relay) = relayOf(entry.hex("wire"), carol, "carolPqKeys")
        assertEquals(FrameType.PQKEYS, relay.type)
        assertTrue("a canonical frame id", FrameId.toBytesOrNull(relay.id) != null)
        assertTrue("under the signed cap", wire.signed.size <= PqKeysContent.MAX_SIGNED_BYTES)
        val content = checkNotNull(WireCodec.decodePayload<PqKeysContent>(relay.payload))
        assertArrayEquals("the payload re-encodes", relay.payload, WireCodec.encodePayload(content))
        val version = pq.getValue("pqKeysVersion").jsonPrimitive.long
        assertEquals(version, content.version)
        assertEquals(version, entry.getValue("version").jsonPrimitive.long)
        val kem = kemPrekeys.getValue("carolKem1")
        assertEquals(kem.id, content.kem.id)
        assertArrayEquals("the KEM key is carolKem1's", kem.pub, content.kem.pub)
        assertTrue("it passes FIPS 203's modulus check", PqCrypto.acceptsEncapsulationKey(content.kem.pub))
        assertTrue(
            "kem.sig verifies under carol's Ed25519 key",
            MessageCrypto.verify(carol.bundle, content.kem.sig, RatchetCrypto.pqspkSigningBytes(content.kem.id, content.kem.pub)),
        )
        val identity = pq.getValue("identityKey").jsonObject
        assertArrayEquals("ξ is HKDF over carol's Ed25519 seed", identity.hex("xi"), carol.pqXi())
        assertArrayEquals("her ML-DSA key derives from ξ", identity.hex("publicKey"), carol.pqPublicKey())
        assertArrayEquals("the frame carries it", carol.pqPublicKey(), content.idk.pub)
        val signed =
            RatchetCrypto.pqkeysSigningBytes(
                carol.nodeId,
                carol.bundle.sigPublicKey(),
                carol.bundle.dhPublicKey(),
                content.version,
                content.kem.id,
                content.kem.pub,
            )
        assertTrue(
            "idk.sig verifies over the bytes rebuilt from her bundle",
            PqCrypto.mlDsaVerify(content.idk.pub, signed, content.idk.sig),
        )
    }

    /** `carolPqProfile` (contract §5): `CAP_PQ` beside her ratchet bits, `pqv` naming her `pqkeys` version, her prekey signed. */
    fun assertProfile() {
        val entry = frame(pq.str("profileFrame"))
        val (_, relay) = relayOf(entry.hex("wire"), carol, "carolPqProfile")
        assertEquals(FrameType.PROFILE, relay.type)
        val profile = checkNotNull(WireCodec.decodePayload<ProfileContent>(relay.payload))
        assertArrayEquals("the payload re-encodes", relay.payload, WireCodec.encodePayload(profile))
        assertEquals(carol.bundle.encoded, profile.pubKey)
        assertEquals(entry.getValue("version").jsonPrimitive.long, profile.version)
        val caps = checkNotNull(profile.capabilities)
        assertEquals(entry.getValue("capabilities").jsonPrimitive.long, caps)
        assertEquals(Protocol.CAP_PQ, caps and Protocol.CAP_PQ)
        val ratchetBits = Protocol.CAP_RATCHET or Protocol.CAP_INLINE_ACK or Protocol.CAP_CRYPTO_V3
        assertEquals("CAP_PQ rides beside the ratchet bits", ratchetBits, caps and ratchetBits)
        assertEquals("pqv names her pqkeys version", pq.getValue("pqKeysVersion").jsonPrimitive.long, profile.pqv)
        val prekey = checkNotNull(profile.prekey)
        val spk = prekeys.getValue(entry.str("prekey"))
        assertEquals(spk.id, prekey.id)
        assertArrayEquals(spk.keys.pub, prekey.pub)
        assertTrue(MessageCrypto.verify(carol.bundle, prekey.sig, RatchetCrypto.spkSigningBytes(prekey.id, prekey.pub)))
    }

    private fun drawsOf(name: String): List<Draw> =
        seal(name).getValue("draws").jsonArray.map { element ->
            val d = element.jsonObject
            when (val kind = d.str("kind")) {
                "keyPair" -> Draw.Key(d.getValue("seed").jsonPrimitive.int)
                "kem" -> Draw.RecordedKem(d.str("ekSha256"), d.hex("kct"), d.hex("secret"))
                else -> error("$name: unknown draw kind $kind")
            }
        }

    /** A party of the replays: its A9 prekey and its KEM prekey, and the seals it makes drawing [plan]. */
    private fun party(
        name: String,
        plan: List<Draw>,
    ) = TranscriptParty(
        name,
        identities.getValue(name),
        listOf(prekeys.getValue("${name}Spk1")),
        plan,
        kemHolds = listOf(kemPrekeys.getValue("${name}Kem1")),
    )

    /**
     * [me] seals seal entry [name] the way `MeshManager.sealEnvelopeFor` seals a DM, ready toward the peer when the entry
     * names its KEM prekey: the plaintext and version the entry states, and the signed bytes of the frame the file holds
     * (its `wire` in `pq.seals`, or `frames`), whose signature is verified, never compared.
     */
    private suspend fun reseal(
        me: TranscriptParty,
        name: String,
    ): RelayEnvelope {
        val entry = seal(name)
        assertEquals("$name: the sender", me.name, entry.str("sender"))
        val to = identities.getValue(entry.str("recipient"))
        entry["peerKemPrekey"]?.let { me.kemPins[to.nodeId] = kemPrekeys.getValue(it.jsonPrimitive.content) }
        val v = entry.getValue("v").jsonPrimitive.int
        val (plaintext, scheme) = MessageContent(body = entry.str("body")).sealBytes(v3 = v == EncEnvelope.VERSION_DM_V3)
        assertEquals("$name: the plaintext", entry.str("plaintext"), plaintext.toHex())
        assertEquals(
            "$name: the schema",
            entry.str("plaintextSchema"),
            if (v ==
                EncEnvelope.VERSION_DM_V3
            ) {
                "MessageContentV2"
            } else {
                "MessageContent"
            },
        )
        val spk = prekeys.getValue(entry.str("peerPrekey"))
        val id = entry.str("id")
        val sentAt = entry.getValue("sentAt").jsonPrimitive.long
        val enc =
            checkNotNull(
                me.sessions.sealDm(
                    peerId = to.nodeId,
                    peerIkPub = to.bundle.dhPublicKey(),
                    peerSpk = RatchetEngine.PeerPrekey(spk.id, spk.keys.pub),
                    plaintext = plaintext,
                    aad = MessageCrypto.header(id, me.nodeId, sentAt, to.nodeId),
                    now = sentAt,
                    scheme = scheme,
                ),
            ) { "$name: the seal failed" }
        assertEquals("$name: the envelope version", v, enc.v)
        val rebuilt =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = me.nodeId,
                sentAt = sentAt,
                recipientId = to.nodeId,
                payload = WireCodec.encodePayload(ChatContent(enc = enc)),
            )
        val listed = (entry["wire"] ?: frame(name).getValue("wire")).jsonPrimitive.content.fromHex()
        val (wire, relay) = relayOf(listed, me.identity, name)
        assertEquals("$name: the signed bytes", wire.signed.toHex(), WireCodec.encodeEnvelope(rebuilt).toHex())
        return relay
    }

    /** [me] opens [relay] from [sender] the way `InboundPipeline.decryptAndDeliverV2` does: peek, then commit. */
    private suspend fun open(
        me: TranscriptParty,
        sender: VectorParty,
        relay: RelayEnvelope,
        name: String,
    ) {
        assertEquals("$name: addressed to ${me.name}", me.nodeId, relay.recipientId)
        val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(relay.payload)?.enc)
        val header = checkNotNull(enc.r)
        val nonce = enc.nonce.takeIf { enc.v == EncEnvelope.VERSION_RATCHET }
        val aad = MessageCrypto.header(relay.id, relay.senderId, relay.sentAt, me.nodeId)
        val ik = sender.bundle.dhPublicKey()
        val peek = me.sessions.peekOpen(me.nodeId, sender.nodeId, ik, header, nonce, enc.ct, aad, relay.sentAt)
        check(peek is RatchetEngine.OpenOutcome.Opened) { "$name: the peek gave ${Transcript.outcomeName(peek)}" }
        val entry = seal(name)
        assertEquals("$name: the plaintext", entry.str("plaintext"), peek.plaintext.toHex())
        val v3 = enc.v == EncEnvelope.VERSION_DM_V3
        val content = checkNotNull(if (v3) MessageContentV2.decode(peek.plaintext) else MessageContent.decode(peek.plaintext))
        assertEquals("$name: the body", entry.str("body"), content.body)
        assertTrue(
            "$name: commits what it peeked",
            me.sessions.commitOpen(
                me.nodeId,
                sender.nodeId,
                ik,
                header,
                nonce,
                enc.ct,
                aad,
                relay.sentAt,
            ) {
            },
        )
    }

    /** The v4 shape of a frame carrying a post-quantum init (contract §6): empty nonce and keys, `pq` naming [kem]. */
    private fun assertV4(
        relay: RelayEnvelope,
        kem: VectorKemPrekey,
        name: String,
    ) {
        val enc = checkNotNull(WireCodec.decodePayload<ChatContent>(relay.payload)?.enc)
        assertEquals("$name: v4", EncEnvelope.VERSION_DM_PQ, enc.v)
        assertEquals("$name: no carried nonce", 0, enc.nonce.size)
        assertTrue("$name: no wrapped keys", enc.keys.isEmpty())
        val pqInit = checkNotNull(enc.r?.init?.pq) { "$name carries no KEM half" }
        assertEquals("$name: kpkid", kem.id, pqInit.kpkid)
        assertEquals("$name: kct", PqCrypto.MLKEM_CT_BYTES, pqInit.kct.size)
        val recorded = drawsOf(name).filterIsInstance<Draw.RecordedKem>().single()
        assertArrayEquals("$name: the kct its draw recorded", recorded.kct, pqInit.kct)
        assertArrayEquals("$name: which decapsulates to its secret", recorded.secret, PqCrypto.mlKemDecapsulate(kem.seed, pqInit.kct))
    }

    /** `pq.replay.carolInitiates`: Carol's v4 init rebuilt from its draws, and Alice opening it under a post-quantum root. */
    suspend fun assertCarolInitiates() {
        assertEquals(listOf("open:carolV4InitToAlice"), replaySteps("carolInitiates"))
        val carolSide = party("carol", drawsOf("carolV4InitToAlice"))
        val relay = reseal(carolSide, "carolV4InitToAlice")
        assertV4(relay, kemPrekeys.getValue("aliceKem1"), "carolV4InitToAlice")
        carolSide.draws.assertSpent()
        val aliceSide = party("alice", emptyList())
        open(aliceSide, carol, relay, "carolV4InitToAlice")
        val session = checkNotNull(aliceSide.store.sessionOf(carol.nodeId))
        assertTrue("alice holds a post-quantum root", session.rootIsPq)
        aliceSide.draws.assertSpent()
    }

    /**
     * `pq.replay.aliceInitiates`: the stand-in Alice's v4 init rebuilt from its draws; Carol opening it and her v3 answer
     * rebuilt from its draw; and Alice opening that answer, which confirms her post-quantum session.
     */
    suspend fun assertAliceInitiates() {
        assertEquals(listOf("seal:aliceV4InitToCarol", "open:carolV3AnswerToAlice"), replaySteps("aliceInitiates"))
        val aliceSide = party("alice", drawsOf("aliceV4InitToCarol"))
        val init = reseal(aliceSide, "aliceV4InitToCarol")
        assertV4(init, kemPrekeys.getValue("carolKem1"), "aliceV4InitToCarol")
        val carolSide = party("carol", drawsOf("carolV3AnswerToAlice"))
        open(carolSide, alice, init, "aliceV4InitToCarol")
        assertTrue("carol holds a post-quantum root", checkNotNull(carolSide.store.sessionOf(alice.nodeId)).rootIsPq)
        val answer = reseal(carolSide, "carolV3AnswerToAlice")
        val answerEnc = checkNotNull(WireCodec.decodePayload<ChatContent>(answer.payload)?.enc)
        assertEquals("the answer is v3", EncEnvelope.VERSION_DM_V3, answerEnc.v)
        assertEquals("with no init", null, answerEnc.r?.init)
        open(aliceSide, carol, answer, "carolV3AnswerToAlice")
        val session = checkNotNull(aliceSide.store.sessionOf(carol.nodeId))
        assertTrue("alice's session is confirmed", session.confirmed)
        assertTrue("under the post-quantum root", session.rootIsPq)
        aliceSide.draws.assertSpent()
        carolSide.draws.assertSpent()
    }

    /**
     * Nothing post-quantum in the file goes unread (the unit-test review): `pq.seals` and `pq.replay` hold exactly the
     * entries these checks read, every seal is resealed or opened by a replay, and the frames with no `sealed` block are
     * the ones before this change plus exactly the four read here. A new entry from iOS fails here until a check reads it.
     */
    fun assertCoverage() {
        assertEquals(SEALS, pq.getValue("seals").jsonObject.keys)
        val replays = pq.getValue("replay").jsonObject
        assertEquals(setOf("carolInitiates", "aliceInitiates"), replays.keys)
        val stepped =
            replays.keys
                .flatMap { replaySteps(it) }
                .map { it.substringAfter(':') }
                .toSet()
        // carolV4InitToAlice and carolV3AnswerToAlice are opened by a replay step; every seal is also resealed here.
        assertEquals("every seal is named by a replay step", SEALS, stepped + RESEALED_ONLY)
        val unsealed =
            file
                .getValue("frames")
                .jsonObject
                .filterValues { "sealed" !in it.jsonObject }
                .keys
        assertEquals("the post-quantum frames are exactly the ones read here", PQ_FRAMES, unsealed - PRE_PQ_UNSEALED)
    }

    private fun replaySteps(name: String): List<String> =
        pq
            .getValue("replay")
            .jsonObject
            .getValue(name)
            .jsonArray
            .map { it.jsonObject }
            .onEach { assertEquals("alice", it.str("actor")) }
            .map { "${it.str("op")}:${it.str("frame")}" }

    private companion object {
        val SEALS = setOf("carolV4InitToAlice", "aliceV4InitToCarol", "carolV3AnswerToAlice")

        /** Seals no replay step names, each rebuilt here all the same: none today. */
        val RESEALED_ONLY = emptySet<String>()

        val PQ_FRAMES = setOf("carolPqKeys", "carolPqProfile", "carolV4InitToAlice", "carolV3AnswerToAlice")

        /** The frames with no `sealed` block before the post-quantum export (knit-ios 63ba75f3), each read by its own test. */
        val PRE_PQ_UNSEALED =
            setOf(
                "carolDmToBob",
                "carolGroupChat",
                "carolGroupLeave",
                "carolGroupRename",
                "carolProfile",
                "carolRatchetProfile",
                "carolRoomPost",
            )
    }
}
