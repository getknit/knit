package app.getknit.knit.mesh.crypto.pq

import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.signers.MLDSASigner
import java.security.InvalidKeyException

/**
 * The test form of the [KemEncapsulator] seam: FIPS 203's encapsulation with a recorded [m] instead of a fresh one, so a
 * test or a vector writer gets the same `kct` and secret every run. Never in the app: a fixed `m` sealed to the same
 * key twice gives the same secret twice. iOS cannot seed its encapsulation at all, which is why the vectors record
 * `kct` rather than `m` (the pqxdh contract, Vectors).
 */
fun recordedKemEncapsulator(m: ByteArray): KemEncapsulator {
    require(m.size == PqCrypto.MLKEM_SS_BYTES) { "FIPS 203's m is 32 bytes" }
    return KemEncapsulator { ek ->
        val pub = PqCrypto.importEncapsulationKey(ek) ?: throw InvalidKeyException("not an ML-KEM-1024 encapsulation key")
        val sent = MLKEMGenerator.internalGenerateEncapsulated(pub, m)
        KemEncapsulation(kct = sent.encapsulation, secret = sent.secret)
    }
}

/**
 * The test form of the [PqSigner] seam: FIPS 204's deterministic variant (an all-zero `rnd`, BouncyCastle's form when it
 * is given no randomness), so a test or a vector writer gets the same signature every run. The app signs hedged
 * ([PqSigner.HEDGED]); a reader verifies either and never compares them.
 */
val deterministicPqSigner: PqSigner =
    PqSigner { xi, message ->
        val signer = MLDSASigner().apply { init(true, MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_87, xi)) }
        signer.update(message, 0, message.size)
        signer.generateSignature()
    }
