package app.getknit.knit.mesh.crypto.pq

import com.google.crypto.tink.subtle.Hkdf
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithRandom
import org.bouncycastle.crypto.signers.MLDSASigner
import java.security.InvalidKeyException
import java.security.SecureRandom

/**
 * The post-quantum primitive layer (ADR 2026-11.d97g, Phases 1a and 1e; the pqxdh contract §1 and §3): ML-KEM-1024
 * (FIPS 203) for the DM session root's KEM half and ML-DSA-87 (FIPS 204) for the identity key a `pqkeys` frame
 * endorses. Pure byte-array functions over BouncyCastle's lightweight API, used directly and never installed as a JCE
 * provider, so everything here runs unchanged under JVM unit tests and is the normative Android reference beside
 * `RatchetCrypto`.
 *
 * Every private key is held as its seed: ML-KEM's 64-byte `d‖z`, ML-DSA's 32-byte ξ. ξ is derived from the Ed25519
 * identity's RFC 8032 secret key ([identitySeed]), never stored, so every copy of the identity regenerates the same
 * ML-DSA key and a peer's pin of it can never be lost on its own.
 *
 * Nothing here logs, and no exception message carries a key, a seed or a secret. Every private key BouncyCastle
 * expands from a seed is destroyed after its one use; the seeds themselves are the caller's to zero.
 */
object PqCrypto {
    /** ML-KEM-1024's encapsulation (public) key. */
    const val MLKEM_EK_BYTES = 1568

    /** ML-KEM-1024's ciphertext, `kct` on the wire. */
    const val MLKEM_CT_BYTES = 1568

    /** ML-KEM's shared secret, `ss_kem` in the root. */
    const val MLKEM_SS_BYTES = 32

    /** An ML-KEM private key as stored: its seed `d‖z`. */
    const val MLKEM_SEED_BYTES = 64

    /** ML-KEM's modulus q: every coefficient of an encapsulation key is below it. */
    private const val MLKEM_Q = 3329

    /** The encoded vector `t` at the head of an ML-KEM-1024 encapsulation key: k = 4 polynomials of 384 bytes. */
    private const val MLKEM_T_BYTES = 1536

    /** ML-DSA-87's public key. */
    const val MLDSA_PK_BYTES = 2592

    /** ML-DSA-87's signature. */
    const val MLDSA_SIG_BYTES = 4627

    /** An ML-DSA private key as derived: its seed ξ. */
    const val MLDSA_SEED_BYTES = 32

    /** RFC 8032's Ed25519 secret key, the input of [identitySeed]. */
    const val ED25519_SEED_BYTES = 32

    private const val MAC = "HMACSHA256"

    /** SHA-256's output length: HKDF's all-zero salt is this long, as `RatchetCrypto`'s is. */
    private const val HASH_BYTES = 32
    private val ZERO_SALT = ByteArray(HASH_BYTES)
    private val LABEL_MLDSA = "knit/pq/v1/mldsa87".toByteArray()

    private val KEM = MLKEMParameters.ml_kem_1024
    private val DSA = MLDSAParameters.ml_dsa_87

    /**
     * ξ, the ML-DSA-87 seed of this identity: `HKDF(ikm = the Ed25519 seed, salt = 0*32, info = "knit/pq/v1/mldsa87",
     * L = 32)` (contract §3). [ed25519Seed] is RFC 8032's 32-byte secret key — Tink's `Ed25519PrivateKey`
     * `privateKeyBytes`, iOS's `signingSeed` — never the clamped scalar, which iOS cannot read and which would derive a
     * key no other copy of the identity agrees on.
     */
    fun identitySeed(ed25519Seed: ByteArray): ByteArray {
        require(ed25519Seed.size == ED25519_SEED_BYTES) { "an Ed25519 seed is $ED25519_SEED_BYTES bytes" }
        return Hkdf.computeHkdf(MAC, ed25519Seed, ZERO_SALT, LABEL_MLDSA, MLDSA_SEED_BYTES)
    }

    /** The ML-DSA-87 public key of seed [xi]. */
    fun mlDsaPublicKey(xi: ByteArray): ByteArray {
        val key = mlDsaPrivate(xi)
        return try {
            key.publicKeyParameters.encoded
        } finally {
            key.destroy()
        }
    }

    /**
     * Pure ML-DSA-87 over [message] with an empty context, never a pre-hash form, **hedged**: FIPS 204's `rnd` comes
     * from [random], as iOS's backends do (the crypto design pass on the pqxdh contract). The app signs only through
     * [PqSigner.HEDGED]; a test feeds the seam a deterministic signer instead. A signature is verified, never compared.
     */
    fun mlDsaSign(
        xi: ByteArray,
        message: ByteArray,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        val key = mlDsaPrivate(xi)
        return try {
            val signer = MLDSASigner().apply { init(true, ParametersWithRandom(key, random)) }
            signer.update(message, 0, message.size)
            signer.generateSignature()
        } finally {
            key.destroy()
        }
    }

    /**
     * Whether [signature] is pure ML-DSA-87 by [publicKey] over [message] with an empty context. False — never a throw —
     * on anything malformed, wrong lengths included: the inbound path calls this on a peer's bytes (contract §4, step 7)
     * and nothing may throw out of the inbound handler.
     */
    @Suppress("TooGenericExceptionCaught") // a peer's bytes: whatever BouncyCastle throws on them is a refusal
    fun mlDsaVerify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        if (publicKey.size != MLDSA_PK_BYTES || signature.size != MLDSA_SIG_BYTES) return false
        return try {
            val verifier = MLDSASigner().apply { init(false, MLDSAPublicKeyParameters(DSA, publicKey)) }
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: RuntimeException) {
            false
        }
    }

    /** A fresh ML-KEM-1024 private key, as its 64-byte seed `d‖z`. */
    fun mlKemNewSeed(random: SecureRandom = SecureRandom()): ByteArray = ByteArray(MLKEM_SEED_BYTES).also { random.nextBytes(it) }

    /** The ML-KEM-1024 encapsulation key of [seed] (`d‖z`). */
    fun mlKemPublicKey(seed: ByteArray): ByteArray {
        val key = mlKemPrivate(seed)
        return try {
            key.publicKeyParameters.encoded
        } finally {
            key.destroy()
        }
    }

    /**
     * Whether [ek] is an ML-KEM-1024 encapsulation key at all: its length and FIPS 203 §7.2's modulus check, run here
     * explicitly ([passesModulusCheck]) and then BouncyCastle's own at import. False, never a throw. A key that fails is
     * never pinned (contract §4, step 5, revision 2), the way `RatchetCrypto.acceptsPublicKey` keeps a refused X25519
     * prekey out (#172).
     */
    fun acceptsEncapsulationKey(ek: ByteArray): Boolean = importEncapsulationKey(ek) != null

    /**
     * ML-KEM-1024 decapsulation of [kct] under the key of [seed], or null when either has the wrong length. A corrupt
     * [kct] of the right length decapsulates to another secret (FIPS 203's implicit rejection) and fails the frame's
     * AEAD. A [kct] of the wrong length is a bad header the caller refuses before any key work (contract §6); null here
     * keeps a missed check from throwing out of the inbound handler. The caller zeroes the secret once the root is
     * derived.
     */
    fun mlKemDecapsulate(
        seed: ByteArray,
        kct: ByteArray,
    ): ByteArray? {
        if (kct.size != MLKEM_CT_BYTES || seed.size != MLKEM_SEED_BYTES) return null
        val key = mlKemPrivate(seed)
        return try {
            MLKEMExtractor(key).extractSecret(kct)
        } catch (_: IllegalArgumentException) {
            null
        } finally {
            key.destroy()
        }
    }

    /**
     * Imports [ek] for an encapsulation, or null when it is not one. Shared by [acceptsEncapsulationKey] and the
     * encapsulators, so the check that pins a key and the one that seals to it are the same.
     */
    internal fun importEncapsulationKey(ek: ByteArray): MLKEMPublicKeyParameters? {
        if (!passesModulusCheck(ek)) return null
        return try {
            MLKEMPublicKeyParameters(KEM, ek)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * FIPS 203 §7.2's encapsulation-key check, written out rather than left to a library (the pqxdh contract's revision
     * 2): [ek] is 1,568 bytes, and every 12-bit coefficient ByteDecode12 reads from its first 1,536 bytes (the vector
     * `t`; the last 32 are the seed ρ) is below q = 3329. Each 3 bytes hold two: `c0 = b0 | (b1 & 0x0F) << 8`,
     * `c1 = b1 >> 4 | b2 << 4`. iOS found CryptoKit's import accepts keys that fail it, so both ports run this same rule.
     */
    @Suppress("MagicNumber") // FIPS 203's byte lanes and nibbles; naming them would only obscure the formula
    internal fun passesModulusCheck(ek: ByteArray): Boolean {
        if (ek.size != MLKEM_EK_BYTES) return false
        for (i in 0 until MLKEM_T_BYTES step 3) {
            val b0 = ek[i].toInt() and 0xFF
            val b1 = ek[i + 1].toInt() and 0xFF
            val b2 = ek[i + 2].toInt() and 0xFF
            val c0 = b0 or ((b1 and 0x0F) shl 8)
            val c1 = (b1 shr 4) or (b2 shl 4)
            if (c0 >= MLKEM_Q || c1 >= MLKEM_Q) return false
        }
        return true
    }

    private fun mlKemPrivate(seed: ByteArray): MLKEMPrivateKeyParameters {
        require(seed.size == MLKEM_SEED_BYTES) { "an ML-KEM seed is $MLKEM_SEED_BYTES bytes" }
        // A copy: BouncyCastle may keep the array it is given, and destroy() zeroes what it keeps — never the caller's.
        return MLKEMPrivateKeyParameters(KEM, seed.copyOf())
    }

    private fun mlDsaPrivate(xi: ByteArray): MLDSAPrivateKeyParameters {
        require(xi.size == MLDSA_SEED_BYTES) { "an ML-DSA seed is $MLDSA_SEED_BYTES bytes" }
        // A copy, as for ML-KEM: destroying the key zeroed the caller's ξ when it was handed over as is.
        return MLDSAPrivateKeyParameters(DSA, xi.copyOf())
    }
}

/**
 * One ML-KEM-1024 encapsulation: [kct] rides the init (`PqInit.kct`), [secret] joins the X3DH values in the root
 * (`RatchetCrypto.x3dhInitiatePq`). Its [toString] names neither.
 */
class KemEncapsulation(
    val kct: ByteArray,
    val secret: ByteArray,
) {
    override fun toString(): String = "KemEncapsulation(kct=${kct.size} B)"
}

/**
 * The seam every ML-DSA-87 signature of ours goes through (the crypto design pass on the pqxdh contract): [HEDGED] in
 * the app; a test or a vector writer passes a deterministic one. The contract verifies a signature and never compares
 * it, so the two are interchangeable to every reader.
 */
fun interface PqSigner {
    /** Pure ML-DSA-87, empty context, of [message] under the key of seed [xi]. Does not zero [xi]. */
    fun sign(
        xi: ByteArray,
        message: ByteArray,
    ): ByteArray

    companion object {
        /** Hedged signing with a fresh `rnd` from [SecureRandom]: the only form the app uses. */
        val HEDGED: PqSigner = PqSigner { xi, message -> PqCrypto.mlDsaSign(xi, message) }
    }
}

/**
 * The seam every ML-KEM encapsulation goes through (contract, Vectors): [RANDOM] in the app; a test passes one fed from
 * a recorded `m` (`recordedKemEncapsulator`, in the test sources only: a fixed `m` is never reachable from the app). iOS
 * cannot seed its encapsulation, so the vectors record `kct` rather than `m` and both sides rebuild a transcript from
 * it; this seam is how a test here does the same.
 */
fun interface KemEncapsulator {
    /**
     * Encapsulates to the peer's [ek]. Throws [InvalidKeyException] on a key [PqCrypto.acceptsEncapsulationKey]
     * refuses, as `RatchetCrypto.dh` does on an X25519 key Tink refuses, so the seal side reads both as "cannot seal".
     */
    fun encapsulate(ek: ByteArray): KemEncapsulation

    companion object {
        /** FIPS 203's encapsulation with a fresh `m` from [SecureRandom]: the only form the app uses. */
        val RANDOM: KemEncapsulator =
            KemEncapsulator { ek ->
                val pub = PqCrypto.importEncapsulationKey(ek) ?: throw InvalidKeyException("not an ML-KEM-1024 encapsulation key")
                val sent = MLKEMGenerator(SecureRandom()).generateEncapsulated(pub)
                KemEncapsulation(kct = sent.encapsulation, secret = sent.secret)
            }
    }
}
