package app.getknit.knit.mesh.protocol

import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.pq.KemEncapsulator
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.deterministicPqSigner
import app.getknit.knit.mesh.crypto.pq.recordedKemEncapsulator
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import com.google.crypto.tink.subtle.Hkdf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/**
 * The post-quantum known answers of `ratchet-v1.json`'s `kats` (ADR 2026-11.d97g, the pqxdh contract's Vectors and §3, §4,
 * §6): `mlkem1024`, `mldsa87` and `pqxdh`, walked through the same first exchange as the classical `kats` — Alice
 * initiates to Bob's signed prekey ([bobSpk]) and to his KEM prekey 1 ([PqVectors.bobKem1]) with the same ephemeral and
 * epoch-1 keys, so a port checks each v4 step against the v3 one beside it. Deterministic throughout: the encapsulation
 * takes a recorded `m` and the signature FIPS 204's deterministic variant, so the section is rebuilt and compared whole.
 */
@Suppress("LongParameterList") // the classical kats' draws, which these walk the same exchange with
internal class RatchetPqKats(
    private val alice: VectorParty,
    private val bob: VectorParty,
    private val aliceEph: RatchetCrypto.KeyPair,
    private val aliceEpoch1: RatchetCrypto.KeyPair,
    private val bobSpk: RatchetCrypto.KeyPair,
    private val bobSpkId: Int,
    private val sessionAt: Long,
    /** The classical kats' frame AAD (`MessageCrypto.header`), which the v4 nonce binds the same way. */
    private val aad: ByteArray,
) {
    private val bobKem = PqVectors.bobKem1
    private val m = fixtureBytes(PqCrypto.MLKEM_SS_BYTES, PqVectors.SEED_KAT_KEM_M)
    private val sent = recordedKemEncapsulator(m).encapsulate(bobKem.pub)

    private val dh1 = RatchetCrypto.dh(alice.agreementScalar, bobSpk.pub)
    private val dh2 = RatchetCrypto.dh(aliceEph.priv, bob.bundle.dhPublicKey())
    private val dh3 = RatchetCrypto.dh(aliceEph.priv, bobSpk.pub)
    private val ikm = ByteArray(32) { 0xFF.toByte() } + dh1 + dh2 + dh3 + sent.secret
    private val root =
        RatchetCrypto.x3dhInitiatePq(alice.agreementScalar, aliceEph.priv, bob.bundle.dhPublicKey(), bobSpk.pub, sent.secret)

    // Alice's first send epoch under the v4 root: se 1 on Bob's prekey (pe 0), as the classical kats' aliceKeys.
    private val aliceDh = RatchetCrypto.dh(aliceEpoch1.priv, bobSpk.pub)
    private val aliceKeys = RatchetCrypto.deriveEpoch(root, aliceDh, senderIsInitiator = true, senderEpoch = 1, baseEpoch = 0)

    private fun header(flags: Int) =
        RatchetEngine.FrameHeader(
            se = 1,
            ek = aliceEpoch1.pub,
            pe = 0,
            n = 0,
            init =
                RatchetEngine.InitPayload(
                    eph = aliceEph.pub,
                    pkid = bobSpkId,
                    at = sessionAt,
                    pq = RatchetEngine.PqInitPayload(kpkid = bobKem.id, kct = sent.kct),
                ),
            flags = flags,
        )

    private val xi = alice.pqXi()
    private val dsaPub = PqCrypto.mlDsaPublicKey(xi)
    private val dsaMessage = MLDSA_MESSAGE.encodeToByteArray()
    private val dsaSig = deterministicPqSigner.sign(xi, dsaMessage)

    private val aliceKem = PqVectors.aliceKem1

    private fun pqkeysBytes(): ByteArray =
        RatchetCrypto.pqkeysSigningBytes(
            alice.nodeId,
            alice.bundle.sigPublicKey(),
            alice.bundle.dhPublicKey(),
            PQKEYS_VERSION,
            aliceKem.id,
            aliceKem.pub,
        )

    /** The self-checks a regeneration and a replay both run: each answer agrees with its other derivation. */
    fun assertAgrees() {
        assertArrayEquals("bob decapsulates alice's kct to her secret", sent.secret, PqCrypto.mlKemDecapsulate(bobKem.seed, sent.kct))
        assertTrue("the KEM prekey passes FIPS 203's modulus check", PqCrypto.acceptsEncapsulationKey(bobKem.pub))
        assertEquals(PqCrypto.MLKEM_EK_BYTES, bobKem.pub.size)
        assertEquals(PqCrypto.MLKEM_CT_BYTES, sent.kct.size)
        val responder =
            RatchetCrypto.x3dhRespondPq(bob.agreementScalar, bobSpk.priv, alice.bundle.dhPublicKey(), aliceEph.pub, sent.secret)
        assertArrayEquals("both sides derive one v4 root", root, responder)
        assertEquals(160, ikm.size)
        assertArrayEquals("the spelled-out ikm and info are the root's", root, Hkdf.computeHkdf(MAC, ikm, ByteArray(32), PQXDH_INFO, 32))
        assertArrayEquals(
            "ξ is HKDF over the Ed25519 seed",
            xi,
            Hkdf.computeHkdf(MAC, alice.signingSeed, ByteArray(32), MLDSA_INFO, 32),
        )
        assertEquals(PqCrypto.MLDSA_PK_BYTES, dsaPub.size)
        assertEquals(PqCrypto.MLDSA_SIG_BYTES, dsaSig.size)
        assertTrue("the signature verifies", PqCrypto.mlDsaVerify(dsaPub, dsaMessage, dsaSig))
        assertTrue(
            "so does a hedged one over the same message",
            PqCrypto.mlDsaVerify(dsaPub, dsaMessage, PqCrypto.mlDsaSign(xi, dsaMessage)),
        )
        assertEquals(140, RatchetCrypto.headerBindingBytesV4(header(0)).size)
        assertEquals(1_687, pqkeysBytes().size)
        val pqspk = RatchetCrypto.pqspkSigningBytes(bobKem.id, bobKem.pub)
        assertTrue(MessageCrypto.verify(bob.bundle, bob.sign(pqspk), pqspk))
    }

    fun mlkemJson(): JsonObject =
        buildJsonObject {
            put("note", MLKEM_NOTE)
            put("prekey", bobKem.name)
            put("seedSeed", bobKem.seedNumber)
            put("seed", bobKem.seed.toHex())
            put("ek", bobKem.pub.toHex())
            put("ekSha256", TranscriptJson.sha256(bobKem.pub))
            put("mSeed", PqVectors.SEED_KAT_KEM_M)
            put("m", m.toHex())
            put("kct", sent.kct.toHex())
            put("sharedSecret", sent.secret.toHex())
        }

    fun mldsaJson(): JsonObject =
        buildJsonObject {
            put("note", MLDSA_NOTE)
            put("identity", "alice")
            put("ed25519Seed", alice.signingSeed.toHex())
            put("info", MLDSA_INFO.toHex())
            put("xi", xi.toHex())
            put("publicKey", dsaPub.toHex())
            put("publicKeySha256", TranscriptJson.sha256(dsaPub))
            put("messageText", MLDSA_MESSAGE)
            put("message", dsaMessage.toHex())
            put("signature", dsaSig.toHex())
            put("signatureNote", "FIPS 204's deterministic variant (rnd = 0^32), pure ML-DSA-87, empty context: verify, never compare")
        }

    fun pqxdhJson(): JsonObject =
        buildJsonObject {
            put("note", PQXDH_NOTE)
            put("initiator", "alice")
            put("responder", "bob")
            putJsonObject("initiate") {
                put("ikPriv", alice.agreementScalar.toHex())
                put("ekPriv", aliceEph.priv.toHex())
                put("peerIkPub", bob.bundle.dhPublicKey().toHex())
                put("peerSpkPub", bobSpk.pub.toHex())
                put("peerKemPrekey", bobKem.name)
                put("kpkid", bobKem.id)
                put("ssKem", sent.secret.toHex())
            }
            putJsonObject("respond") {
                put("ikPriv", bob.agreementScalar.toHex())
                put("spkPriv", bobSpk.priv.toHex())
                put("peerIkPub", alice.bundle.dhPublicKey().toHex())
                put("peerEkPub", aliceEph.pub.toHex())
                put("kemSeed", bobKem.seed.toHex())
                put("kct", sent.kct.toHex())
            }
            put("dh1", dh1.toHex())
            put("dh2", dh2.toHex())
            put("dh3", dh3.toHex())
            put("ikm", ikm.toHex())
            put("info", PQXDH_INFO.toHex())
            put("root", root.toHex())
            putJsonObject("headerBindingBytesV4") {
                put("initFlags0", headerJson(header(0)))
                put("initFlags1", headerJson(header(1)))
            }
            put("messageNonceV4", nonceJson())
            put("pqspkSigningBytes", pqspkJson())
            put("pqkeysSigningBytes", pqkeysJson())
        }

    private fun headerJson(header: RatchetEngine.FrameHeader) =
        buildJsonObject {
            val init = checkNotNull(header.init)
            val pq = checkNotNull(init.pq)
            put("se", header.se)
            put("ek", header.ek.toHex())
            put("pe", header.pe)
            put("n", header.n)
            put("flags", header.flags)
            putJsonObject("init") {
                put("eph", init.eph.toHex())
                put("pkid", init.pkid)
                put("at", init.at)
                putJsonObject("pq") {
                    put("kpkid", pq.kpkid)
                    put("kctSha256", TranscriptJson.sha256(pq.kct))
                    put("kctNote", "kats.mlkem1024.kct")
                }
            }
            put("bytes", RatchetCrypto.headerBindingBytesV4(header).toHex())
        }

    private fun nonceJson() =
        buildJsonObject {
            val mk = RatchetCrypto.messageKey(aliceKeys.chainKey)
            val boundAad = aad + RatchetCrypto.headerBindingBytesV4(header(0))
            put(
                "note",
                "alice's first v4 frame (se 1, n 0, pe 0, with its init): her epoch-1 chain under the v4 root, as kats.deriveEpoch " +
                    "derives it under the classical one; boundAad = aad || headerBindingBytesV4(initFlags0)",
            )
            put("dhShared", aliceDh.toHex())
            put("chainKey", aliceKeys.chainKey.toHex())
            put("mk", mk.toHex())
            put("aadText", aad.decodeToString())
            put("aad", aad.toHex())
            put("headerBinding", "initFlags0")
            put("boundAad", boundAad.toHex())
            put("nonce", RatchetCrypto.messageNonceV4(mk, boundAad).toHex())
        }

    private fun pqspkJson() =
        buildJsonObject {
            val bytes = RatchetCrypto.pqspkSigningBytes(bobKem.id, bobKem.pub)
            put("owner", "bob")
            put("prekey", bobKem.name)
            put("id", bobKem.id)
            put("bytes", bytes.toHex())
            put("sig", bob.sign(bytes).toHex())
            put("sigNote", "Ed25519 by the owner's signing key; Tink's is RFC 8032 deterministic, but verify, never compare")
        }

    private fun pqkeysJson() =
        buildJsonObject {
            val bytes = pqkeysBytes()
            put("note", "the bytes alice's ML-DSA-87 key signs in a pqkeys frame; keyed-v1.json's frames.alicePqKeys carries them signed")
            put("nodeId", alice.nodeId)
            put("sigPub", alice.bundle.sigPublicKey().toHex())
            put("hpkePub", alice.bundle.dhPublicKey().toHex())
            put("version", PQKEYS_VERSION)
            put("kemPrekey", aliceKem.name)
            put("kemSeedSeed", aliceKem.seedNumber)
            put("kemSeed", aliceKem.seed.toHex())
            put("kemId", aliceKem.id)
            put("length", bytes.size)
            put("bytes", bytes.toHex())
        }

    companion object {
        private const val MAC = "HMACSHA256"
        private val PQXDH_INFO = "knit/dm/v4/pqxdh".encodeToByteArray()
        private val MLDSA_INFO = "knit/pq/v1/mldsa87".encodeToByteArray()
        const val MLDSA_MESSAGE = "Knit post-quantum identity"

        /** Alice's `pqkeys` version, keyed-v1's `frames.alicePqKeys`: its frame's `sentAt`, 5 s after her profile. */
        const val PQKEYS_VERSION = 1_756_100_005_000L

        const val MLKEM_NOTE =
            "ML-KEM-1024 (FIPS 203). The private key is stored as its seed d||z (64 bytes); ek is the encapsulation key it " +
                "derives (1,568 bytes). m is the encapsulation's randomness, for a port that can seed it: Android encapsulates " +
                "with it and gets kct and sharedSecret. A port that cannot seed it (iOS) derives ek from the seed, " +
                "decapsulates kct and compares sharedSecret."
        const val MLDSA_NOTE =
            "ML-DSA-87 (FIPS 204), the identity key of the pqxdh contract §3: xi = HKDF-SHA256(ikm = the Ed25519 seed " +
                "(RFC 8032's secret key, never the clamped scalar), salt = 0*32, info = 'knit/pq/v1/mldsa87', L = 32), and the " +
                "key pair is ML-DSA.KeyGen_internal(xi). Both sides derive xi and the public key and verify the signature."
        const val PQXDH_NOTE =
            "The v4 root (the pqxdh contract §6) over kats.x3dh's exchange plus bob's KEM prekey 1: DH1 = X25519(alice ik, " +
                "bob spk), DH2 = X25519(alice eph, bob ik), DH3 = X25519(alice eph, bob spk), ssKem = kats.mlkem1024's " +
                "sharedSecret; ikm = 0xFF*32 || DH1 || DH2 || DH3 || ssKem (160 bytes), root = HKDF-SHA256(ikm, salt = " +
                "0*32, info, 32). Everything derived from the root keeps its v2 formula and label."
    }
}

/**
 * The post-quantum `negative` cases of `ratchet-v1.json` (the pqxdh contract's Vectors, §4 step 6 and §6): one v4 frame
 * each, refused. Alice seals her v4 opening to a fresh Bob holding `bobSpk1` and `bobKem1`, and Bob opens one frame built
 * from it. Appended after every earlier negative, which do not move. Every one sets `pipelineReplay`: `InboundPipelineTest`
 * replays a case whose Bob holds `bobKem1` on a rig with post-quantum on and that KEM seed. `malformedEncapsulationKey` is
 * no frame; its `pqkeys` frame is replayed there on its own.
 */
internal class RatchetPqNegatives(
    private val alice: VectorParty,
    private val bob: VectorParty,
    private val aliceSpk1: VectorPrekey,
    private val bobSpk1: VectorPrekey,
    private val t0: Long,
) {
    private val bobKem1 = PqVectors.bobKem1

    private fun transcript(
        name: String,
        note: String,
        replay: Boolean,
    ) = Transcript(
        name,
        note,
        listOf(
            TranscriptParty("alice", alice, listOf(aliceSpk1), OPENING_ALICE_V4),
            TranscriptParty("bob", bob, listOf(bobSpk1), emptyList(), kemHolds = listOf(bobKem1)),
        ),
    ).apply {
        pin("alice", "bob", bobSpk1)
        pin("bob", "alice", aliceSpk1)
        pinKem("alice", "bob", bobKem1)
        field("pipelineReplay", JsonPrimitive(replay))
    }

    /** A case: Alice's v4 opening, and [build] on it. */
    private suspend fun negative(
        name: String,
        note: String,
        replay: Boolean = true,
        build: suspend Transcript.(TranscriptFrame) -> Unit,
    ): JsonObject =
        transcript(name, note, replay)
            .apply {
                val first = seal("alice", "bob", "Hi Bob", t0, v3 = false)
                assertEquals("$name: ready toward bob, alice's opening is v4", EncEnvelope.VERSION_DM_PQ, first.enc.v)
                assertTrue(
                    "$name: and carries its KEM half",
                    first.enc.r
                        ?.init
                        ?.pq != null,
                )
                build(first)
            }.json()

    private fun TranscriptFrame.withEnc(
        description: String,
        v: Int = enc.v,
        change: (RatchetHeader) -> RatchetHeader = { it },
    ): TranscriptFrame =
        mutated(
            description,
            EncEnvelope(v = v, nonce = enc.nonce, ct = enc.ct, keys = enc.keys, r = change(checkNotNull(enc.r)), g = enc.g),
        )

    private fun RatchetHeader.withPq(pq: PqInit?): RatchetHeader {
        val init = checkNotNull(init)
        return RatchetHeader(se, ek, pe, n, RatchetInit(eph = init.eph, pkid = init.pkid, at = init.at, pq = pq), flags)
    }

    private fun RatchetHeader.pq(): PqInit = checkNotNull(init?.pq)

    /** Bob still holds nothing for Alice: a refusal commits nothing. */
    private val nothingCommitted: suspend (TranscriptParty) -> Unit = { me ->
        assertNull("nothing committed", me.store.session(alice.nodeId))
    }

    suspend fun negatives(): List<JsonObject> =
        listOf(
            malformedEncapsulationKey(),
            negative("shortKct", "a v4 init whose kct is 1,567 bytes, not 1,568: a bad header, refused before any key work") { first ->
                val bad =
                    first.withEnc(
                        "r.init.pq.kct = its first 1,567 bytes",
                    ) { it.withPq(PqInit(it.pq().kpkid, it.pq().kct.copyOf(1_567))) }
                open("bob", bad, t0 + 5 * SECOND, BAD_HEADER)
            },
            negative(
                "v4WithoutPq",
                "a v4 envelope whose init carries no KEM half: a bad header by version (InboundPipeline.pqShapeValid), refused " +
                    "before the engine. The same header in a v3 envelope would be a classical init",
            ) { first ->
                val bad = first.withEnc("r.init.pq = absent (v stays 4)") { it.withPq(null) }
                refusedByPipeline("bob", bad, t0 + 5 * SECOND, DropReason.RATCHET_BAD_HEADER, atSessions = nothingCommitted)
            },
            negative(
                "v3WithPq",
                "the mirror: a v3 envelope whose init carries a KEM half, a bad header by version (pqShapeValid) before the " +
                    "engine. A v2 one is refused the same way, and its carried nonce makes the engine refuse it too",
            ) { first ->
                val bad = first.withEnc("v = 3 (the init keeps its pq)", v = EncEnvelope.VERSION_DM_V3)
                refusedByPipeline("bob", bad, t0 + 5 * SECOND, DropReason.RATCHET_BAD_HEADER, atSessions = nothingCommitted)
            },
            negative(
                "tamperedKct",
                "a kct of the right length with its first byte xor 1: ML-KEM's implicit rejection decapsulates it to another " +
                    "secret, so the root differs (and the header binding hashes kct too): AEAD_FAIL, reset-triggering like any. " +
                    "Nothing commits",
            ) { first ->
                val bad =
                    first.withEnc(
                        "r.init.pq.kct's first byte xor 1",
                    ) { it.withPq(PqInit(it.pq().kpkid, PqVectors.flipped(it.pq().kct))) }
                open("bob", bad, t0 + 5 * SECOND, AEAD_FAIL)
            },
            negative(
                "unknownKpkid",
                "the init names KEM prekey 2, the newest Bob holds (1) plus 1: in range and never held, so the missing-prekey " +
                    "path, as an unknown pkid (prekeyGone): EPOCH_GONE, reset-triggering. Bob holds no session (revision 13), so " +
                    "no anchored init can keep the X25519 base without its KEM half",
            ) { first ->
                val bad = first.withEnc("r.init.pq.kpkid = 2") { it.withPq(PqInit(2, it.pq().kct)) }
                open("bob", bad, t0 + 5 * SECOND, EPOCH_GONE)
            },
            negative("kpkidBelowOne", "kpkid is 1 or more (revision 7): kpkid 0 is a bad header, refused before any key work") { first ->
                val bad = first.withEnc("r.init.pq.kpkid = 0") { it.withPq(PqInit(0, it.pq().kct)) }
                open("bob", bad, t0 + 5 * SECOND, BAD_HEADER)
            },
        )

    /**
     * Not a frame: Bob's KEM prekey with one coefficient out of range, which FIPS 203 §7.2's check refuses (contract §4
     * step 6, revision 2). Its `pqkeys` frame, signed in full by Bob, is refused before its pin (`PQKEYS_KEM_INVALID`), and a
     * seal toward it (if one were ever held) encapsulates nothing: no init, no session.
     */
    private suspend fun malformedEncapsulationKey(): JsonObject {
        val ek = PqVectors.withCoefficientAtQ(bobKem1.pub)
        assertFalse("the modulus check refuses it", PqCrypto.passesModulusCheck(ek))
        assertFalse(PqCrypto.acceptsEncapsulationKey(ek))
        val version = t0
        val frame =
            PqVectors.pqKeysFrame(bob, FrameId.fromBytes(fixtureBytes(16, MALFORMED_FRAME_ID_SEED)), version, version, bobKem1, kemPub = ek)
        val wire = bob.signedWire(frame)
        // Every signature over it is good, so only step 6 can refuse it.
        val content = checkNotNull(WireCodec.decodePayload<PqKeysContent>(frame.payload))
        assertTrue(MessageCrypto.verify(bob.bundle, content.kem.sig, RatchetCrypto.pqspkSigningBytes(content.kem.id, content.kem.pub)))
        val signed = RatchetCrypto.pqkeysSigningBytes(bob.nodeId, bob.bundle.sigPublicKey(), bob.bundle.dhPublicKey(), version, 1, ek)
        assertTrue(PqCrypto.mlDsaVerify(content.idk.pub, signed, content.idk.sig))
        assertSealsNothingTo(ek)
        return buildJsonObject {
            put("name", "malformedEncapsulationKey")
            put(
                "note",
                "not a frame of the ratchet: an encapsulation key FIPS 203 §7.2's modulus check refuses (the pqxdh contract §4 " +
                    "step 6, revision 2), which each port runs itself — CryptoKit's import accepts it. Bob's pqkeys frame " +
                    "carrying it, every signature good, is refused before its pin; a seal toward it, were one ever held, " +
                    "encapsulates nothing and persists nothing",
            )
            put("kind", "encapsulationKey")
            put("pipelineReplay", false)
            put("prekey", bobKem1.name)
            put("mutation", "coefficient 0 of t set to q = 3329: byte 0 = 0x01, byte 1's low nibble = 0xd (its high nibble kept)")
            put("ek", ek.toHex())
            put("modulusCheck", false)
            put("expect", "REFUSED")
            putJsonObject("pqkeys") {
                put("sender", "bob")
                put("version", version)
                put("now", version)
                put("drop", DropReason.PQKEYS_KEM_INVALID.name)
                put("pipelineReplay", true)
                put("signedBytes", checkNotNull(WireCodec.decodeWire(wire)).signed.size)
                put("wire", wire.toHex())
            }
            putJsonObject("seal") {
                put("actor", "alice")
                put("peer", "bob")
                put("expect", "NO_SEAL")
                put("note", "alice ready toward bob with this key: the encapsulation refuses it, so no init and no session")
            }
        }
    }

    /**
     * A seal toward [ek] through the production encapsulator: X3DH's ephemeral is drawn, the encapsulation refuses the key,
     * and the seal reads it as "cannot seal" (`RatchetSessions.refusedAsNull`) with nothing persisted.
     */
    private suspend fun assertSealsNothingTo(ek: ByteArray) {
        val store = MemoryRatchetStore()
        val sessions =
            RatchetSessions(
                store = store,
                dhIdentityPriv = { alice.agreementScalar },
                spkPrivFor = { null },
                engine = RatchetEngine(newKeyPair = { keyPairFrom(OPENING_ALICE_V4.first().seed) }, kem = KemEncapsulator.RANDOM),
                kemSeedFor = { null },
                pqPeer = { RatchetSessions.PqPeer(locked = true, kem = RatchetEngine.PeerKemPrekey(bobKem1.id, ek)) },
            )
        val aad = MessageCrypto.header(Transcript.frameIdFor("malformedEncapsulationKey/0"), alice.nodeId, t0, bob.nodeId)
        val sealed =
            sessions.sealDm(
                bob.nodeId,
                bob.bundle.dhPublicKey(),
                RatchetEngine.PeerPrekey(bobSpk1.id, bobSpk1.keys.pub),
                MessageContent(body = "Hi Bob").encode(),
                aad,
                t0,
            )
        assertNull("a seal to a malformed key seals nothing", sealed)
        assertNull("and persists nothing", store.sessionOf(bob.nodeId))
    }

    companion object {
        const val SECOND = 1_000L
        const val BAD_HEADER = "BAD_HEADER"
        const val AEAD_FAIL = "AEAD_FAIL"
        const val EPOCH_GONE = "EPOCH_GONE"
        private const val MALFORMED_FRAME_ID_SEED = 58

        /** Alice's v4 opening: the X3DH ephemeral and epoch 1 as the classical negatives draw them, and her one encapsulation. */
        val OPENING_ALICE_V4: List<Draw> = listOf(Draw.Key(60), Draw.Kem(PqVectors.SEED_NEGATIVE_KEM_M), Draw.Key(61))
    }
}

/**
 * `ratchet-v1.json`'s `dmV4` section (the pqxdh contract's Vectors, §6 and §9): whole Alice–Bob exchanges under the
 * post-quantum init, through the session layer as `dm` runs them, every draw (the KEM encapsulations' `m`, `kct` and secret
 * among them) recorded so a port rebuilds each frame byte for byte from the recorded `kct`.
 *
 * - `v4Opening`: Alice, ready toward Bob, initiates v4; her frames stay v4 until Bob's answer confirms her, and every frame
 *   after is v3 under the post-quantum root.
 * - `reRoot`: a classical session, then Alice becomes ready and re-roots it (`FLAG_RESET`, `CTL_PQ_ROOT`), numbering her
 *   new send epochs past every local epoch she holds (revision 18); a frame Bob sealed on the old root before the re-root
 *   landed still opens (revision 15), and Bob's answer confirms the new root.
 * - `reRootOverOwnReset`: Alice's classical reset, which Bob (locked) refuses; then ready, she re-roots over it, and the
 *   re-root carries the reset's ask (`CTL_SESSION_RESET`) instead (revision 18 (b)), its epochs again past every one held.
 * - `resetTowardPqPeerKeepsEras` (revision 25, F1): a classical reset toward a peer whose profile carries `CAP_PQ`
 *   (`pqCapable`) numbers its send epochs past every one held and keeps receive state, so a frame Bob sealed on the old
 *   root still opens, and Bob's answer confirms the reset's root.
 */
internal class RatchetPqTranscripts(
    private val alice: VectorParty,
    private val bob: VectorParty,
    private val aliceSpk1: VectorPrekey,
    private val bobSpk1: VectorPrekey,
    private val t0: Long,
) {
    private val aliceKem1 = PqVectors.aliceKem1
    private val bobKem1 = PqVectors.bobKem1

    private fun transcript(
        name: String,
        note: String,
        alicePlan: List<Draw>,
        bobPlan: List<Draw>,
    ) = Transcript(
        name,
        note,
        listOf(
            TranscriptParty("alice", alice, listOf(aliceSpk1), alicePlan, kemHolds = listOf(aliceKem1)),
            TranscriptParty("bob", bob, listOf(bobSpk1), bobPlan, kemHolds = listOf(bobKem1)),
        ),
    ).apply {
        pin("alice", "bob", bobSpk1)
        pin("bob", "alice", aliceSpk1)
    }

    suspend fun scenarios(): JsonArray =
        buildJsonArray {
            add(v4Opening())
            add(reRoot())
            add(reRootOverOwnReset())
            add(resetTowardPqPeerKeepsEras())
        }

    private fun TranscriptFrame.assertForm(
        v: Int,
        withInit: Boolean,
    ) = apply {
        assertEquals("step $step's envelope version", v, enc.v)
        assertEquals("step $step carries an init", withInit, enc.r?.init != null)
    }

    private fun Transcript.sendEpochOf(who: String): Int =
        checkNotNull(
            party(who).store.sessionOf(
                party(
                    if (who ==
                        "alice"
                    ) {
                        "bob"
                    } else {
                        "alice"
                    },
                ).nodeId,
            ),
        ).sendEpoch

    private suspend fun v4Opening(): JsonObject =
        transcript(
            "v4Opening",
            "Alice and Bob each hold the other's KEM prekey (kemPins): Alice initiates with a v4 init to Bob's signed prekey " +
                "and KEM prekey 1. Her frames are v4, carrying the init, until Bob's answer confirms her session; Bob, the " +
                "responder, is confirmed from the start and answers v3. Every frame after is v3 under the post-quantum root, " +
                "byte for byte the classical form.",
            listOf(Draw.Key(184), Draw.Kem(185), Draw.Key(186), Draw.Key(187)),
            listOf(Draw.Key(188)),
        ).apply {
            pinKem("alice", "bob", bobKem1)
            pinKem("bob", "alice", aliceKem1)
            val first = seal("alice", "bob", "Hi Bob", t0, v3 = false).assertForm(EncEnvelope.VERSION_DM_PQ, withInit = true)
            val second =
                seal(
                    "alice",
                    "bob",
                    "Are you there?",
                    t0 + SECOND,
                    v3 = false,
                ).assertForm(EncEnvelope.VERSION_DM_PQ, withInit = true)
            open("bob", first, t0 + 5 * SECOND, OPENED)
            open("bob", second, t0 + 6 * SECOND, OPENED)
            val reply =
                seal(
                    "bob",
                    "alice",
                    "Hi Alice",
                    t0 + 10 * SECOND,
                    v3 = true,
                ).assertForm(EncEnvelope.VERSION_DM_V3, withInit = false)
            open("alice", reply, t0 + 12 * SECOND, OPENED)
            val next = seal("alice", "bob", "Good to hear from you", t0 + 15 * SECOND, v3 = true)
            next.assertForm(EncEnvelope.VERSION_DM_V3, withInit = false)
            open("bob", next, t0 + 16 * SECOND, OPENED)
            assertTrue("the root is post-quantum", checkNotNull(party("bob").store.sessionOf(alice.nodeId)).rootIsPq)
        }.json()

    private suspend fun reRoot(): JsonObject =
        transcript(
            "reRoot",
            "A classical session (Alice's v3 init, Bob's answer, Alice's epoch 2). Then Alice becomes ready toward Bob " +
                "(pinKem), and Bob seals a frame on the classical root that is still in flight when Alice re-roots: a v4 init " +
                "with FLAG_RESET whose plaintext is CTL_PQ_ROOT. Her new send epoch is numbered past every local epoch she " +
                "holds, max(sendEpoch, highest local epoch) + 1 = 3, never 1 (revision 18), and she keeps the old root's " +
                "receive chains, so Bob's in-flight frame still opens (revision 15). Bob opens the re-root (a replacement), " +
                "and his answer under the new root confirms Alice, whose next frame is v3.",
            listOf(Draw.Key(189), Draw.Key(190), Draw.Key(191), Draw.Key(192), Draw.Kem(193), Draw.Key(194), Draw.Key(195)),
            listOf(Draw.Key(196), Draw.Key(197), Draw.Key(198)),
        ).apply {
            val first = seal("alice", "bob", "Hi Bob", t0, v3 = true).assertForm(EncEnvelope.VERSION_DM_V3, withInit = true)
            open("bob", first, t0 + 5 * SECOND, OPENED)
            val reply = seal("bob", "alice", "Hi Alice", t0 + 10 * SECOND, v3 = true)
            open("alice", reply, t0 + 12 * SECOND, OPENED)
            val next = seal("alice", "bob", "Good to hear from you", t0 + 15 * SECOND, v3 = true)
            open("bob", next, t0 + 16 * SECOND, OPENED)
            readyToward("alice", "bob", bobKem1, t0 + 20 * SECOND)
            val inFlight = seal("bob", "alice", "Sealed before the re-root", t0 + 30 * SECOND, v3 = true)
            val held = checkNotNull(party("alice").store.localEpochsOf(bob.nodeId).maxOfOrNull { it.epoch })
            val before = sendEpochOf("alice")
            val reRoot = checkNotNull(reRoot("alice", "bob", t0 + 10 * MINUTE, REROOT))
            reRoot.assertForm(EncEnvelope.VERSION_DM_PQ, withInit = true)
            assertEquals("the re-root numbers past every local epoch held", maxOf(before, held) + 1, checkNotNull(reRoot.enc.r).se)
            open("bob", reRoot, t0 + 10 * MINUTE + 5 * SECOND, OPENED, onOpened = { assertEquals(MessageContent.CTL_PQ_ROOT, it?.ctl) })
            open("alice", inFlight, t0 + 10 * MINUTE + 6 * SECOND, OPENED, note = "sealed on the classical root before the re-root landed")
            val answer = seal("bob", "alice", "Under the new root", t0 + 10 * MINUTE + 10 * SECOND, v3 = true)
            answer.assertForm(EncEnvelope.VERSION_DM_V3, withInit = false)
            open("alice", answer, t0 + 10 * MINUTE + 12 * SECOND, OPENED)
            val confirmed = seal("alice", "bob", "Confirmed", t0 + 10 * MINUTE + 15 * SECOND, v3 = true)
            confirmed.assertForm(EncEnvelope.VERSION_DM_V3, withInit = false)
            open("bob", confirmed, t0 + 10 * MINUTE + 16 * SECOND, OPENED)
            assertTrue(checkNotNull(party("alice").store.sessionOf(bob.nodeId)).rootIsPq)
        }.json()

    private suspend fun reRootOverOwnReset(): JsonObject =
        transcript(
            "reRootOverOwnReset",
            "A classical session, then Bob becomes ready toward Alice and so locks her. Alice, not ready yet, sends a " +
                "classical reset (v2, FLAG_RESET), which restarts her send epochs at 1; Bob refuses it unread " +
                "(DOWNGRADE_REFUSED). Alice then becomes ready and re-roots over her own pending reset, past the reset's " +
                "60 s floor: the re-root carries CTL_SESSION_RESET in place of CTL_PQ_ROOT (revision 18 (b)), so Bob runs " +
                "his reset arm, and its epoch is numbered past every local epoch she holds (the reset's 1 and the old " +
                "root's 2): 3. Bob's answer confirms the new root.",
            listOf(
                Draw.Key(9),
                Draw.Key(10),
                Draw.Key(12),
                Draw.Key(13),
                Draw.Key(14),
                Draw.Iv(15),
                Draw.Key(16),
                Draw.Kem(17),
                Draw.Key(112),
            ),
            listOf(Draw.Key(11), Draw.Key(18)),
        ).apply {
            val first = seal("alice", "bob", "Hi Bob", t0, v3 = true)
            open("bob", first, t0 + 5 * SECOND, OPENED)
            val reply = seal("bob", "alice", "Hi Alice", t0 + 10 * SECOND, v3 = true)
            open("alice", reply, t0 + 12 * SECOND, OPENED)
            val next = seal("alice", "bob", "Good to hear from you", t0 + 15 * SECOND, v3 = true)
            open("bob", next, t0 + 16 * SECOND, OPENED)
            readyToward("bob", "alice", aliceKem1, t0 + 20 * SECOND)
            val reset =
                checkNotNull(
                    reset("alice", "bob", t0 + 30 * SECOND, RatchetSessions.ResetCause.ON_DEMAND, REROOT, decidedBy = "noFloor"),
                )
            open("bob", reset, t0 + 35 * SECOND, DOWNGRADE_REFUSED, note = "a classical init from a peer Bob has locked")
            readyToward("alice", "bob", bobKem1, t0 + 40 * SECOND)
            val held = checkNotNull(party("alice").store.localEpochsOf(bob.nodeId).maxOfOrNull { it.epoch })
            val before = sendEpochOf("alice")
            val reRoot = checkNotNull(reRoot("alice", "bob", t0 + 2 * MINUTE, REROOT))
            reRoot.assertForm(EncEnvelope.VERSION_DM_PQ, withInit = true)
            assertEquals("the re-root numbers past every local epoch held", maxOf(before, held) + 1, checkNotNull(reRoot.enc.r).se)
            open(
                "bob",
                reRoot,
                t0 + 2 * MINUTE + 5 * SECOND,
                OPENED,
                note = "the reset's ask rides the re-root: CTL_SESSION_RESET",
                onOpened = { assertEquals(MessageContent.CTL_SESSION_RESET, it?.ctl) },
            )
            val answer = seal("bob", "alice", "Under the new root", t0 + 2 * MINUTE + 10 * SECOND, v3 = true)
            answer.assertForm(EncEnvelope.VERSION_DM_V3, withInit = false)
            open("alice", answer, t0 + 2 * MINUTE + 12 * SECOND, OPENED)
        }.json()

    private suspend fun resetTowardPqPeerKeepsEras(): JsonObject =
        transcript(
            "resetTowardPqPeerKeepsEras",
            "A classical session (Alice's v3 init, Bob's answer, Alice's epoch 2), neither side ready. Bob seals a frame on " +
                "that root, still in flight when Alice sends a classical reset (ON_DEMAND, v2, FLAG_RESET) toward Bob, whose " +
                "stored profile carries CAP_PQ (pqCapable): such a peer may be locked and keep sealing on the root the reset " +
                "replaced, so the reset takes the re-root's bookkeeping (revisions 22 and 25, F1). Its send epoch is numbered " +
                "past every local epoch she holds, max(sendEpoch, highest local epoch) + 1 = 3, never 1, and she keeps the old " +
                "root's receive chains, so Bob's in-flight frame still opens. Bob adopts the reset (a replacement) and his " +
                "answer under the new root confirms Alice.",
            listOf(Draw.Key(301), Draw.Key(302), Draw.Key(303), Draw.Key(304), Draw.Key(305), Draw.Iv(306)),
            listOf(Draw.Key(308), Draw.Key(309), Draw.Key(310)),
        ).apply {
            val first = seal("alice", "bob", "Hi Bob", t0, v3 = true).assertForm(EncEnvelope.VERSION_DM_V3, withInit = true)
            open("bob", first, t0 + 5 * SECOND, OPENED)
            val reply = seal("bob", "alice", "Hi Alice", t0 + 10 * SECOND, v3 = true)
            open("alice", reply, t0 + 12 * SECOND, OPENED)
            val next = seal("alice", "bob", "Good to hear from you", t0 + 15 * SECOND, v3 = true)
            open("bob", next, t0 + 16 * SECOND, OPENED)
            val inFlight = seal("bob", "alice", "Sealed before the reset", t0 + 30 * SECOND, v3 = true)
            val held = checkNotNull(party("alice").store.localEpochsOf(bob.nodeId).maxOfOrNull { it.epoch })
            val before = sendEpochOf("alice")
            val reset =
                checkNotNull(
                    reset(
                        "alice",
                        "bob",
                        t0 + 10 * MINUTE,
                        RatchetSessions.ResetCause.ON_DEMAND,
                        REROOT,
                        decidedBy = "noFloor",
                        pqCapable = true,
                    ),
                )
            assertEquals("the reset numbers past every local epoch held", maxOf(before, held) + 1, checkNotNull(reset.enc.r).se)
            open("alice", inFlight, t0 + 10 * MINUTE + 3 * SECOND, OPENED, note = "sealed on the old root before the reset landed")
            open(
                "bob",
                reset,
                t0 + 10 * MINUTE + 5 * SECOND,
                OPENED,
                onOpened = { assertEquals(MessageContent.CTL_SESSION_RESET, it?.ctl) },
            )
            val answer = seal("bob", "alice", "Under the reset's root", t0 + 10 * MINUTE + 10 * SECOND, v3 = true)
            answer.assertForm(EncEnvelope.VERSION_DM_V3, withInit = false)
            open("alice", answer, t0 + 10 * MINUTE + 12 * SECOND, OPENED)
            assertTrue(checkNotNull(party("alice").store.sessionOf(bob.nodeId)).confirmed)
        }.json()

    companion object {
        const val SECOND = 1_000L
        const val MINUTE = 60_000L
        const val OPENED = "OPENED"
        const val REROOT = "REROOT"
        const val DOWNGRADE_REFUSED = "DOWNGRADE_REFUSED"

        /** What `transcriptFormat` adds for the post-quantum transcripts. */
        fun formatJson(): JsonObject =
            buildJsonObject {
                put(
                    "note",
                    "dmV4 and the post-quantum negatives use dm's layout with these additions. A party may hold KEM prekeys " +
                        "(holdsKemPrekeys: kats.mlkem1024's form, seed d||z = fixtureBytes(64, seed): bobKem1 seed 53, aliceKem1 " +
                        "seed 54, both kpkid 1) and be ready toward a peer. parties.kemPins is the START state only, before step 0; a " +
                        "party that becomes ready later does so at its pinKem step, and is not ready before it. A " +
                        "seal by a party ready toward its peer mints a v4 init while its init is unconfirmed (plaintext: the named " +
                        "MessageContent). A kem draw is one ML-KEM-1024 encapsulation to the peer's KEM prekey: m = " +
                        "fixtureBytes(32, seed), and the kct and secret it produced, which a port that cannot seed its " +
                        "encapsulation hands back from its seam in order. A v4 header's init carries pq {kpkid, kct}; v4 binds " +
                        "headerBindingBytesV4 and derives its nonce with messageNonceV4 (kats.pqxdh). A session digest adds pq " +
                        "only once a v4 root or init touched it.",
                )
                putJsonArray("ops") {
                    add(JsonPrimitive("pinKem: from here actor is ready toward peer, holding kemPrekey (and has locked it)"))
                    add(
                        JsonPrimitive(
                            "reRoot: actor re-roots its classical session with peer (RatchetSessions.sealPqReRoot): a v4 init " +
                                "with FLAG_RESET; plaintextOffered is CTL_PQ_ROOT and plaintextSealed what it sealed: the " +
                                "same, or CTL_SESSION_RESET over its own pending classical reset; its first send epoch is " +
                                "max(sendEpoch, highest local epoch held) + 1",
                        ),
                    )
                }
                putJsonObject("fields") {
                    put(
                        "pqCapable",
                        "on a reset step, only where true: the peer's stored profile carries CAP_PQ (InboundPipeline." +
                            "sendSessionReset's pqCapable), so the reset keeps eras as reRoot does: its send epochs are numbered past " +
                            "every local epoch the actor holds, and it keeps its receive state. Absent is false: ADR 027's " +
                            "restart at 1 and purge",
                    )
                }
            }
    }
}
