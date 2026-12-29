package app.getknit.knit.mesh.crypto.ratchet

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.Provider
import java.security.SecureRandomSpi
import java.security.Security

/**
 * The set soak's only source of randomness while it runs ([RatchetSoakSetTest], the session-set contract's revision 172):
 * a SHA-256 counter stream keyed by the seed, so every key a run draws — the soak's identities and prekeys, the engine's
 * ephemerals through Tink, the ML-KEM seeds and encapsulations through `new SecureRandom()` — and so every session id
 * and §5's order between them, replays exactly from the seed. Test-only: no production code changes, and nothing is
 * patched in place (unit-test review B3: a static final swapped by `Unsafe` doesn't survive the JIT).
 *
 * [install] adds one JCA provider, first in the list, serving `SecureRandom`. Two readers take it:
 * - `new SecureRandom()` (`PqCrypto`'s ML-KEM) takes the first provider serving one;
 * - Tink's `internal.Random` builds each thread's generator once, on that thread's first draw, from the first provider
 *   named `AndroidOpenSSL`, `GmsCore_OpenSSL` or `Conscrypt` it finds by name, before any other (tink-android 1.24.0's
 *   `Random.create`). Robolectric installs Conscrypt, so this provider takes the first of those names, which nothing
 *   else in the JVM holds.
 *
 * So the stream reaches Tink only on a thread whose first Tink draw comes after [install]: the soak runs each seed on a
 * fresh thread, with Room's queries on it too, and [reseed] names that thread. A draw from any other thread is counted
 * ([foreignDraws]) and fails the run. The returned undo removes the provider; the seed's thread, and its generator, end.
 */
internal object SeededRandomness {
    private val lock = Any()
    private var key = ByteArray(0)
    private var counter = 0L
    private var buffer = ByteArray(0)
    private var used = 0

    @Volatile private var owner: Thread? = null

    /** Draws since the last [reseed] from a thread other than the one it named. */
    @Volatile
    var foreignDraws = 0
        private set

    /** Restarts the stream at [seed], for draws on the calling thread. */
    fun reseed(seed: Int) =
        synchronized(lock) {
            key = sha256("knit soak set randomness|$seed".toByteArray())
            counter = 0L
            buffer = ByteArray(0)
            used = 0
            owner = Thread.currentThread()
            foreignDraws = 0
        }

    /** Fills [out] from the stream. */
    fun next(out: ByteArray) =
        synchronized(lock) {
            if (Thread.currentThread() !== owner) foreignDraws++
            for (i in out.indices) {
                if (used == buffer.size) {
                    buffer = sha256(key + ByteBuffer.allocate(Long.SIZE_BYTES).putLong(counter++).array())
                    used = 0
                }
                out[i] = buffer[used++]
            }
        }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** The JCA face of the stream: every instance draws from the one shared stream. */
    class Spi : SecureRandomSpi() {
        override fun engineSetSeed(seed: ByteArray) = Unit

        override fun engineNextBytes(bytes: ByteArray) = next(bytes)

        override fun engineGenerateSeed(numBytes: Int): ByteArray = ByteArray(numBytes).also(::next)
    }

    private class SeededProvider : Provider(PROVIDER, 1.0, "the set soak's seeded randomness") {
        init {
            // Tink asks for SHA1PRNG by name; `new SecureRandom()` takes any.
            putService(Service(this, "SecureRandom", "SHA1PRNG", Spi::class.java.name, null, null))
        }
    }

    /**
     * Installs the provider first in the list; returns what removes it. Checks before it changes anything, so a throw
     * leaves the JVM as it was.
     */
    fun install(): () -> Unit {
        check(Security.getProvider(PROVIDER) == null) { "a provider named $PROVIDER is installed already: Tink would take it" }
        check(Security.insertProviderAt(SeededProvider(), 1) == 1) { "the seeded provider didn't go first" }
        return { Security.removeProvider(PROVIDER) }
    }

    /** The first name Tink's `Random.create` looks up (see the class KDoc). */
    private const val PROVIDER = "AndroidOpenSSL"
}
