package app.getknit.knit.mesh.crypto.pq

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithContext
import org.bouncycastle.crypto.signers.MLDSASigner
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.InvalidKeyException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * [PqCrypto], the post-quantum primitive layer (ADR 2026-11.d97g; the pqxdh contract §1 and §3). BouncyCastle itself is
 * proven against NIST's answers in [BouncyCastlePqTest]; this pins what Knit builds on it: the sizes, ξ's derivation
 * from the Ed25519 seed (against an HKDF written from RFC 5869 on bare `javax.crypto`, not Tink), hedged pure ML-DSA
 * with an empty context and its deterministic test seam, a verify that refuses rather than throws, the encapsulation
 * seam, the §7.2 key check and implicit rejection.
 */
class PqCryptoTest {
    private val acvp: JsonObject by lazy {
        val text =
            checkNotNull(javaClass.getResourceAsStream("/pq/acvp-pq.json")) { "no /pq/acvp-pq.json among the test resources" }
                .use { it.readBytes().decodeToString() }
        Json.parseToJsonElement(text).jsonObject
    }

    private fun case(name: String) = acvp.getValue(name).jsonObject

    private fun JsonObject.hex(field: String): ByteArray = getValue(field).jsonPrimitive.content.hexToByteArray()

    private val ed25519Seed = ByteArray(32) { (it * 7 + 3).toByte() }
    private val message = "knit/pq/v1/pqkeys and then some".encodeToByteArray()

    @Test
    fun theSizesAreTheContractsAndWhatTheLibraryProduces() {
        assertEquals(1568, PqCrypto.MLKEM_EK_BYTES)
        assertEquals(1568, PqCrypto.MLKEM_CT_BYTES)
        assertEquals(32, PqCrypto.MLKEM_SS_BYTES)
        assertEquals(64, PqCrypto.MLKEM_SEED_BYTES)
        assertEquals(2592, PqCrypto.MLDSA_PK_BYTES)
        assertEquals(4627, PqCrypto.MLDSA_SIG_BYTES)
        assertEquals(32, PqCrypto.MLDSA_SEED_BYTES)

        val seed = PqCrypto.mlKemNewSeed()
        val ek = PqCrypto.mlKemPublicKey(seed)
        val sent = KemEncapsulator.RANDOM.encapsulate(ek)
        assertEquals(PqCrypto.MLKEM_SEED_BYTES, seed.size)
        assertEquals(PqCrypto.MLKEM_EK_BYTES, ek.size)
        assertEquals(PqCrypto.MLKEM_CT_BYTES, sent.kct.size)
        assertEquals(PqCrypto.MLKEM_SS_BYTES, sent.secret.size)

        val xi = PqCrypto.identitySeed(ed25519Seed)
        assertEquals(PqCrypto.MLDSA_SEED_BYTES, xi.size)
        assertEquals(PqCrypto.MLDSA_PK_BYTES, PqCrypto.mlDsaPublicKey(xi).size)
        assertEquals(PqCrypto.MLDSA_SIG_BYTES, PqSigner.HEDGED.sign(xi, message).size)
    }

    @Test
    fun xiIsTheReferenceHkdfOfTheEd25519SeedAndStable() {
        val xi = PqCrypto.identitySeed(ed25519Seed)

        assertArrayEquals(referenceHkdf(ed25519Seed, ByteArray(32), "knit/pq/v1/mldsa87".toByteArray(), 32), xi)
        assertArrayEquals(xi, PqCrypto.identitySeed(ed25519Seed.copyOf()))
        assertArrayEquals(PqCrypto.mlDsaPublicKey(xi), PqCrypto.mlDsaPublicKey(PqCrypto.identitySeed(ed25519Seed)))
        assertFalse(xi.contentEquals(PqCrypto.identitySeed(ed25519Seed.copyOf().also { it[0] = (it[0] + 1).toByte() })))
        assertThrows(IllegalArgumentException::class.java) { PqCrypto.identitySeed(ByteArray(64)) }
    }

    @Test
    fun aHedgedSignatureVerifiesUnderItsKeyAndIsFreshEachTime() {
        val xi = PqCrypto.identitySeed(ed25519Seed)
        val pub = PqCrypto.mlDsaPublicKey(xi)
        val signature = PqSigner.HEDGED.sign(xi, message)
        val again = PqSigner.HEDGED.sign(xi, message)

        assertTrue(PqCrypto.mlDsaVerify(pub, message, signature))
        assertTrue(PqCrypto.mlDsaVerify(pub, message, again))
        assertFalse("hedged: a fresh rnd each time, so never compared", signature.contentEquals(again))
        val otherPub = PqCrypto.mlDsaPublicKey(PqCrypto.identitySeed(ByteArray(32)))
        assertFalse(PqCrypto.mlDsaVerify(otherPub, message, signature))
    }

    @Test
    fun ourVerifyAcceptsNistsPureEmptyContextSignatureAndRefusesItUnderAnyOtherContext() {
        // Contract §1: pure ML-DSA-87 with an empty context, shared with iOS. NIST's own deterministic sigGen answer for
        // exactly that interface, through our verify — an independent oracle, unlike a sign-then-verify round trip.
        val kat = case("mldsa87SigGenPureEmptyContext")
        assertEquals("", kat.getValue("context").jsonPrimitive.content)
        assertTrue(PqCrypto.mlDsaVerify(kat.hex("pk"), kat.hex("message"), kat.hex("signature")))

        val verifier = MLDSASigner()
        verifier.init(false, ParametersWithContext(MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_87, kat.hex("pk")), byteArrayOf(0)))
        verifier.update(kat.hex("message"), 0, kat.hex("message").size)
        assertFalse("the same signature under a one-byte context must not verify", verifier.verifySignature(kat.hex("signature")))
    }

    @Test
    fun ourSignatureIsPureEmptyContextAsAnIndependentVerifierReadsIt() {
        val xi = PqCrypto.identitySeed(ed25519Seed)
        val pub = MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_87, PqCrypto.mlDsaPublicKey(xi))
        val signature = PqSigner.HEDGED.sign(xi, message)

        fun verifiesUnder(context: ByteArray): Boolean =
            MLDSASigner()
                .apply {
                    init(false, ParametersWithContext(pub, context))
                    update(message, 0, message.size)
                }.verifySignature(signature)

        assertTrue("an independently built empty-context verifier accepts ours", verifiesUnder(ByteArray(0)))
        assertFalse(verifiesUnder(byteArrayOf(0)))

        // And our verify refuses a signature made under any other context, by an independently built signer.
        val priv = MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_87, xi.copyOf())
        val withContext =
            MLDSASigner()
                .apply {
                    init(true, ParametersWithContext(priv, byteArrayOf(7)))
                    update(message, 0, message.size)
                }.generateSignature()
        val emptyContext =
            MLDSASigner()
                .apply {
                    init(true, ParametersWithContext(priv, ByteArray(0)))
                    update(message, 0, message.size)
                }.generateSignature()
        assertFalse(PqCrypto.mlDsaVerify(PqCrypto.mlDsaPublicKey(xi), message, withContext))
        assertTrue(PqCrypto.mlDsaVerify(PqCrypto.mlDsaPublicKey(xi), message, emptyContext))
    }

    /** Each key BouncyCastle expands is destroyed after use; destroying one must zero its own copy, never the caller's seed. */
    @Test
    fun usingASeedLeavesTheCallersBytesAsTheyWere() {
        val xi = PqCrypto.identitySeed(ed25519Seed)
        val xiBefore = xi.copyOf()
        val pub = PqCrypto.mlDsaPublicKey(xi)
        val signature = PqSigner.HEDGED.sign(xi, message)
        assertArrayEquals(xiBefore, xi)
        assertTrue(PqCrypto.mlDsaVerify(pub, message, signature))

        // Defence in depth only: BC 1.86 copies an ML-KEM seed itself (its key generation concatenates d and z into a
        // fresh array), so this half passes with or without our copy. The ML-DSA half above is the one that guards it:
        // BC keeps the caller's ξ array, and destroying the key zeroed it before we copied.
        val seed = PqCrypto.mlKemNewSeed()
        val seedBefore = seed.copyOf()
        val sent = KemEncapsulator.RANDOM.encapsulate(PqCrypto.mlKemPublicKey(seed))
        PqCrypto.mlKemDecapsulate(seed, sent.kct)
        assertArrayEquals(seedBefore, seed)
        assertArrayEquals(sent.secret, PqCrypto.mlKemDecapsulate(seed, sent.kct))
    }

    @Test
    fun theTestSignerIsDeterministicAndVerifiesAsTheAppsDoes() {
        val xi = PqCrypto.identitySeed(ed25519Seed)
        val signature = deterministicPqSigner.sign(xi, message)

        assertArrayEquals(signature, deterministicPqSigner.sign(xi, message))
        assertTrue(PqCrypto.mlDsaVerify(PqCrypto.mlDsaPublicKey(xi), message, signature))
    }

    @Test
    fun verifyAnswersFalseOnAnythingMalformedAndNeverThrows() {
        val xi = PqCrypto.identitySeed(ed25519Seed)
        val pub = PqCrypto.mlDsaPublicKey(xi)
        val signature = deterministicPqSigner.sign(xi, message)

        assertFalse("a short key", PqCrypto.mlDsaVerify(pub.copyOf(pub.size - 1), message, signature))
        assertFalse("a long key", PqCrypto.mlDsaVerify(pub + 0, message, signature))
        assertFalse("an empty key", PqCrypto.mlDsaVerify(ByteArray(0), message, signature))
        assertFalse("a short signature", PqCrypto.mlDsaVerify(pub, message, signature.copyOf(signature.size - 1)))
        assertFalse("a long signature", PqCrypto.mlDsaVerify(pub, message, signature + 0))
        assertFalse("a flipped signature bit", PqCrypto.mlDsaVerify(pub, message, flipped(signature, 100)))
        assertFalse("a flipped key bit", PqCrypto.mlDsaVerify(flipped(pub, 100), message, signature))
        assertFalse("a flipped message bit", PqCrypto.mlDsaVerify(pub, flipped(message, 0), signature))
        assertFalse("a key of the right length that is noise", PqCrypto.mlDsaVerify(ByteArray(pub.size) { 0x7F }, message, signature))
        assertFalse("a signature that is all ones", PqCrypto.mlDsaVerify(pub, message, ByteArray(signature.size) { -1 }))
    }

    @Test
    fun theSeamWithARecordedMGivesNistsCiphertextAndSecret() {
        val kat = case("mlkem1024Encap")

        val sent = recordedKemEncapsulator(kat.hex("m")).encapsulate(kat.hex("ek"))

        assertArrayEquals(kat.hex("c"), sent.kct)
        assertArrayEquals(kat.hex("k"), sent.secret)
    }

    @Test
    fun aKeyFromItsSeedDecapsulatesWhatTheSeamSealedToIt() {
        val kat = case("mlkem1024KeyGen")
        val seed = kat.hex("d") + kat.hex("z")
        val ek = PqCrypto.mlKemPublicKey(seed)
        assertArrayEquals(kat.hex("ek"), ek)

        val recorded = recordedKemEncapsulator(ByteArray(32) { it.toByte() }).encapsulate(ek)
        assertArrayEquals(recorded.secret, PqCrypto.mlKemDecapsulate(seed, recorded.kct))
        assertArrayEquals(
            "a recorded m is reproducible",
            recorded.kct,
            recordedKemEncapsulator(ByteArray(32) { it.toByte() }).encapsulate(ek).kct,
        )

        val fresh = KemEncapsulator.RANDOM.encapsulate(ek)
        assertArrayEquals(fresh.secret, PqCrypto.mlKemDecapsulate(seed, fresh.kct))
        assertFalse("the app's seam draws a fresh m", fresh.kct.contentEquals(KemEncapsulator.RANDOM.encapsulate(ek).kct))
    }

    @Test
    fun aTamperedCiphertextDecapsulatesToAnotherSecretWithoutThrowing() {
        val seed = PqCrypto.mlKemNewSeed()
        val sent = KemEncapsulator.RANDOM.encapsulate(PqCrypto.mlKemPublicKey(seed))

        val opened = checkNotNull(PqCrypto.mlKemDecapsulate(seed, flipped(sent.kct, 0)))

        assertEquals(PqCrypto.MLKEM_SS_BYTES, opened.size)
        assertFalse(sent.secret.contentEquals(opened))
        assertFalse("another key's secret", sent.secret.contentEquals(PqCrypto.mlKemDecapsulate(PqCrypto.mlKemNewSeed(), sent.kct)))
        assertNull("a wrong-length kct is a bad header, refused, never thrown", PqCrypto.mlKemDecapsulate(seed, sent.kct.copyOf(1567)))
        assertNull("so is a long one", PqCrypto.mlKemDecapsulate(seed, sent.kct + 0))
        assertNull("and a seed of the wrong length", PqCrypto.mlKemDecapsulate(seed.copyOf(32), sent.kct))
    }

    @Test
    fun theKeyCheckRefusesNistsFailingKeyAndWrongLengthsAndTheSeamWontSealToThem() {
        val bad = case("mlkem1024EkCheckFails").hex("ek")
        val good = case("mlkem1024EkCheckPasses").hex("ek")

        assertTrue(PqCrypto.acceptsEncapsulationKey(good))
        assertTrue(PqCrypto.acceptsEncapsulationKey(PqCrypto.mlKemPublicKey(PqCrypto.mlKemNewSeed())))
        assertFalse("FIPS 203 §7.2's modulus check", PqCrypto.acceptsEncapsulationKey(bad))
        assertFalse("a short key", PqCrypto.acceptsEncapsulationKey(good.copyOf(good.size - 1)))
        assertFalse("a long key", PqCrypto.acceptsEncapsulationKey(good + 0))
        assertFalse("an X25519 key", PqCrypto.acceptsEncapsulationKey(ByteArray(32) { 9 }))
        assertThrows(InvalidKeyException::class.java) { KemEncapsulator.RANDOM.encapsulate(bad) }
        assertThrows(InvalidKeyException::class.java) { KemEncapsulator.RANDOM.encapsulate(good.copyOf(100)) }
    }

    /**
     * The pqxdh contract's revision 2: FIPS 203 §7.2's modulus check runs here, explicitly, whatever the library does
     * (CryptoKit's import accepts keys that fail it). One coefficient at exactly q = 3329 fails, at 3328 it passes, in
     * either lane of a 3-byte group.
     */
    @Test
    fun theModulusCheckIsOursAndRefusesACoefficientOfExactlyQ() {
        val nistFails = case("mlkem1024EkCheckFails").hex("ek")
        assertFalse("NIST's failing key, which BouncyCastle refuses too", PqCrypto.passesModulusCheck(nistFails))
        assertTrue(PqCrypto.passesModulusCheck(case("mlkem1024EkCheckPasses").hex("ek")))
        assertFalse("a short key", PqCrypto.passesModulusCheck(ByteArray(1567)))

        val valid = PqCrypto.mlKemPublicKey(PqCrypto.mlKemNewSeed())
        // c0 = b0 | (b1 & 0x0F) << 8 in bytes 300..301; 3329 = 0xD01, 3328 = 0xD00.
        val c0AtQ = valid.copyOf().also { setC0(it, 300, 3329) }
        val c0BelowQ = valid.copyOf().also { setC0(it, 300, 3328) }
        // c1 = b1 >> 4 | b2 << 4 in bytes 1533..1535, the last group of the vector t.
        val c1AtQ = valid.copyOf().also { setC1(it, 1533, 3329) }
        val c1BelowQ = valid.copyOf().also { setC1(it, 1533, 3328) }

        listOf(c0AtQ, c1AtQ).forEach {
            assertFalse(PqCrypto.passesModulusCheck(it))
            assertFalse(PqCrypto.acceptsEncapsulationKey(it))
            assertThrows(InvalidKeyException::class.java) { KemEncapsulator.RANDOM.encapsulate(it) }
        }
        listOf(c0BelowQ, c1BelowQ).forEach {
            assertTrue(PqCrypto.passesModulusCheck(it))
            assertTrue(PqCrypto.acceptsEncapsulationKey(it))
        }
        // The seed ρ after t is not coefficients: all ones there passes.
        assertTrue(PqCrypto.passesModulusCheck(valid.copyOf().also { it.fill(-1, 1536, 1568) }))
    }

    @Test
    fun anEncapsulationNamesNoKeyMaterialWhenPrinted() {
        val sent = recordedKemEncapsulator(ByteArray(32)).encapsulate(PqCrypto.mlKemPublicKey(PqCrypto.mlKemNewSeed()))
        val printed = sent.toString()

        assertFalse(printed.contains(sent.secret.toHexString(), ignoreCase = true))
        assertFalse(printed.contains(sent.kct.copyOf(8).toHexString(), ignoreCase = true))
    }

    private companion object {
        fun setC0(
            ek: ByteArray,
            group: Int,
            value: Int,
        ) {
            ek[group] = (value and 0xFF).toByte()
            ek[group + 1] = ((ek[group + 1].toInt() and 0xF0) or (value shr 8)).toByte()
        }

        fun setC1(
            ek: ByteArray,
            group: Int,
            value: Int,
        ) {
            ek[group + 1] = ((ek[group + 1].toInt() and 0x0F) or ((value and 0x0F) shl 4)).toByte()
            ek[group + 2] = (value shr 4).toByte()
        }

        fun flipped(
            bytes: ByteArray,
            index: Int,
        ): ByteArray = bytes.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }

        /** RFC 5869 HKDF-SHA256 (extract then expand) on bare javax.crypto, as `RatchetCryptoTest`'s is: no Tink. */
        fun referenceHkdf(
            ikm: ByteArray,
            salt: ByteArray,
            info: ByteArray,
            length: Int,
        ): ByteArray {
            val prk = hmac(salt, ikm)
            val out = ByteArray(length)
            var previous = ByteArray(0)
            var filled = 0
            var counter = 1
            while (filled < length) {
                previous = hmac(prk, previous + info + byteArrayOf(counter.toByte()))
                val take = minOf(previous.size, length - filled)
                System.arraycopy(previous, 0, out, filled, take)
                filled += take
                counter++
            }
            return out
        }

        fun hmac(
            key: ByteArray,
            data: ByteArray,
        ): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(data)
            }
    }
}
