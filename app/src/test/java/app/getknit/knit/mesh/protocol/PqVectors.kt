package app.getknit.knit.mesh.protocol

import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.deterministicPqSigner
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto

/*
 * The post-quantum fixtures `ratchet-v1.json` and `keyed-v1.json` share (ADR 2026-11.d97g, the pqxdh contract's Vectors
 * section): each party's ML-KEM-1024 prekey from a fixed seed `d‖z`, its ML-DSA-87 identity key derived from its Ed25519
 * seed (§3), and its `pqkeys` frame (§4). Signing goes through `deterministicPqSigner` (FIPS 204's deterministic variant),
 * so every frame here is rebuilt byte for byte on every run; the app signs hedged, and a reader verifies, never compares.
 */

/** An ML-KEM-1024 prekey a party holds (its seed `d‖z`) or a peer pins (its encapsulation key), under kpkid [id]. */
internal class VectorKemPrekey(
    val name: String,
    val id: Int,
    /** The `fixtureBytes(64, seed)` seed number, recorded in the file. */
    val seedNumber: Int,
) {
    val seed: ByteArray = fixtureBytes(PqCrypto.MLKEM_SEED_BYTES, seedNumber)
    val pub: ByteArray = PqCrypto.mlKemPublicKey(seed)
}

/** ξ, [VectorParty]'s ML-DSA-87 seed: HKDF over its Ed25519 seed (`knit/pq/v1/mldsa87`, contract §3). */
internal fun VectorParty.pqXi(): ByteArray = PqCrypto.identitySeed(signingSeed)

/** [VectorParty]'s ML-DSA-87 public key, the one its `pqkeys` frame carries and a peer pins once. */
internal fun VectorParty.pqPublicKey(): ByteArray = PqCrypto.mlDsaPublicKey(pqXi())

internal object PqVectors {
    // fixtureBytes seeds no earlier section takes (they use 1-8, 21-23, 31-33, 41-52 and the draws from 60).
    const val SEED_BOB_KEM = 53
    const val SEED_ALICE_KEM = 54

    /** The KAT's encapsulation randomness `m`. */
    const val SEED_KAT_KEM_M = 55

    /** The negatives' one encapsulation draw: Alice's v4 opening to Bob. */
    const val SEED_NEGATIVE_KEM_M = 56

    /** The ξ of the identity key a forger swaps in (`keyed-v1.json`'s `changedIdentityKey`). */
    const val SEED_OTHER_XI = 57

    val bobKem1 = VectorKemPrekey("bobKem1", 1, SEED_BOB_KEM)
    val aliceKem1 = VectorKemPrekey("aliceKem1", 1, SEED_ALICE_KEM)

    /** FIPS 203 §7.2's modulus, which every coefficient of an encapsulation key is below. */
    const val MLKEM_Q = 3329

    /**
     * [ek] with its first coefficient set to q = 3329, the out-of-range value FIPS 203 §7.2's check refuses and CryptoKit's
     * import accepts (contract §4 step 6, revision 2): `c0 = b0 | (b1 & 0x0F) << 8`, so `b0 = 0x01` and `b1`'s low nibble
     * `0xD`, its high nibble (half of `c1`) untouched.
     */
    @Suppress("MagicNumber") // FIPS 203's byte lanes, as PqCrypto.passesModulusCheck names them
    fun withCoefficientAtQ(ek: ByteArray): ByteArray =
        ek.copyOf().also {
            it[0] = (MLKEM_Q and 0xFF).toByte()
            it[1] = ((it[1].toInt() and 0xF0) or (MLKEM_Q shr 8)).toByte()
        }

    /** One byte of [bytes] xor 1, a copy: the tampering every signature reject uses. */
    fun flipped(
        bytes: ByteArray,
        at: Int = 0,
    ): ByteArray = bytes.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }

    /**
     * [author]'s `pqkeys` frame (contract §4), shaped as `MeshManager.publishPqKeysIfOwed` builds it: `kem.sig` the author's
     * Ed25519 over `pqspkSigningBytes`, `idk` its ML-DSA key and the signature over `pqkeysSigningBytes` rebuilt from its
     * own bundle and node id. Each override is one reject's single defect: [kemPub] and [kemSig] for the KEM half, [xi] for
     * another identity key (signed under it, so only the pin can refuse it), [idkSig] for the ML-DSA signature, and
     * [recipientId] only to pad a frame past the cap.
     */
    @Suppress("LongParameterList") // one argument per field a reject changes
    fun pqKeysFrame(
        author: VectorParty,
        id: String,
        sentAt: Long,
        version: Long,
        kem: VectorKemPrekey,
        kemPub: ByteArray = kem.pub,
        kemSig: (ByteArray) -> ByteArray = { it },
        xi: ByteArray = author.pqXi(),
        idkSig: (ByteArray) -> ByteArray = { it },
        recipientId: String? = null,
    ): RelayEnvelope {
        val signed =
            RatchetCrypto.pqkeysSigningBytes(
                author.nodeId,
                author.bundle.sigPublicKey(),
                author.bundle.dhPublicKey(),
                version,
                kem.id,
                kemPub,
            )
        val content =
            PqKeysContent(
                version = version,
                kem = PqPrekey(kem.id, kemPub, kemSig(author.sign(RatchetCrypto.pqspkSigningBytes(kem.id, kemPub)))),
                idk = PqIdentity(PqCrypto.mlDsaPublicKey(xi), idkSig(deterministicPqSigner.sign(xi, signed))),
            )
        return RelayEnvelope(
            type = FrameType.PQKEYS,
            id = id,
            senderId = author.nodeId,
            sentAt = sentAt,
            recipientId = recipientId,
            payload = WireCodec.encodePayload(content),
        )
    }
}
