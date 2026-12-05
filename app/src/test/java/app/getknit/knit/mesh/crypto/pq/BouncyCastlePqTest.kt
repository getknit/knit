package app.getknit.knit.mesh.crypto.pq

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithContext
import org.bouncycastle.crypto.signers.MLDSASigner
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The proof the post-quantum change rests on (ADR 2026-11.d97g; the pqxdh contract's order item 1): BouncyCastle's
 * lightweight API, used directly and never as a provider, imports an ML-KEM-1024 key from its 64-byte seed `d‖z` and
 * an ML-DSA-87 key from its 32-byte seed ξ, encapsulates and decapsulates, and verifies, all against NIST's own ACVP
 * known answers (`src/test/resources/pq/acvp-pq.json`), so a wrong parameter set or seed layout cannot pass by
 * agreeing with itself.
 */
class BouncyCastlePqTest {
    private val acvp: JsonObject by lazy {
        val text =
            checkNotNull(javaClass.getResourceAsStream("/pq/acvp-pq.json")) { "no /pq/acvp-pq.json among the test resources" }
                .use { it.readBytes().decodeToString() }
        Json.parseToJsonElement(text).jsonObject
    }

    private fun case(name: String) = acvp.getValue(name).jsonObject

    private fun JsonObject.hex(field: String): ByteArray = getValue(field).jsonPrimitive.content.hexToByteArray()

    @Test
    fun `an ML-KEM-1024 key imported from d and z derives NIST's encapsulation key`() {
        val kat = case("mlkem1024KeyGen")
        val key = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_1024, kat.hex("d") + kat.hex("z"))

        assertArrayEquals(kat.hex("ek"), key.publicKeyParameters.encoded)
        assertEquals(EK_BYTES, key.publicKeyParameters.encoded.size)
        assertArrayEquals("the seed round-trips as d‖z", kat.hex("d") + kat.hex("z"), key.seed)
    }

    @Test
    fun `an ML-KEM-1024 encapsulation with a fixed m gives NIST's ciphertext and secret`() {
        val kat = case("mlkem1024Encap")
        val ek = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_1024, kat.hex("ek"))

        val sent = MLKEMGenerator.internalGenerateEncapsulated(ek, kat.hex("m"))

        assertArrayEquals(kat.hex("c"), sent.encapsulation)
        assertArrayEquals(kat.hex("k"), sent.secret)
        assertEquals(CT_BYTES, sent.encapsulation.size)
        assertEquals(SECRET_BYTES, sent.secret.size)
    }

    @Test
    fun `a key imported from its seed decapsulates what was sealed to its public half`() {
        val kat = case("mlkem1024KeyGen")
        val key = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_1024, kat.hex("d") + kat.hex("z"))
        val sent = MLKEMGenerator.internalGenerateEncapsulated(key.publicKeyParameters, ByteArray(SECRET_BYTES) { it.toByte() })

        val opened = MLKEMExtractor(key).extractSecret(sent.encapsulation)

        assertArrayEquals(sent.secret, opened)
        val tampered = sent.encapsulation.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(
            "a changed ciphertext decapsulates to another secret (implicit rejection), never throws",
            sent.secret.contentEquals(MLKEMExtractor(key).extractSecret(tampered)),
        )
    }

    @Test
    fun `an encapsulation key that fails FIPS 203's modulus check is refused at import`() {
        val bad = case("mlkem1024EkCheckFails")
        val good = case("mlkem1024EkCheckPasses")

        assertThrows(IllegalArgumentException::class.java) {
            MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_1024, bad.hex("ek"))
        }
        MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_1024, good.hex("ek"))
    }

    @Test
    fun `an ML-DSA-87 key imported from xi derives NIST's public key`() {
        val kat = case("mldsa87KeyGen")
        val key = MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_87, kat.hex("seed"))

        assertArrayEquals(kat.hex("pk"), key.publicKeyParameters.encoded)
        assertEquals(PK_BYTES, key.publicKeyParameters.encoded.size)
    }

    @Test
    fun `pure ML-DSA-87 verifies NIST's signature and refuses NIST's modified one`() {
        listOf("mldsa87SigVerPasses" to true, "mldsa87SigVerFails" to false).forEach { (name, expected) ->
            val kat = case(name)
            val verifier = MLDSASigner()
            val pub = MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_87, kat.hex("pk"))
            verifier.init(false, ParametersWithContext(pub, kat.hex("context")))
            val message = kat.hex("message")
            verifier.update(message, 0, message.size)

            assertEquals(name, expected, verifier.verifySignature(kat.hex("signature")))
        }
    }

    @Test
    fun `a key from xi signs with an empty context and its public half verifies it`() {
        val key = MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_87, case("mldsa87KeyGen").hex("seed"))
        val message = "knit/pq/v1/pqkeys".encodeToByteArray()
        val signer = MLDSASigner().apply { init(true, key) }
        signer.update(message, 0, message.size)
        val signature = signer.generateSignature()

        val verifier = MLDSASigner().apply { init(false, key.publicKeyParameters) }
        verifier.update(message, 0, message.size)

        assertEquals(SIG_BYTES, signature.size)
        assertTrue(verifier.verifySignature(signature))
    }

    private companion object {
        const val EK_BYTES = 1568
        const val CT_BYTES = 1568
        const val SECRET_BYTES = 32
        const val PK_BYTES = 2592
        const val SIG_BYTES = 4627
    }
}
