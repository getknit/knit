package app.getknit.knit.mesh.crypto.pq

import app.getknit.knit.mesh.protocol.Protocol

/**
 * Whether this build's post-quantum is on (ADR 2026-11.d97g, the pqxdh contract §2, revision 1): the one predicate the
 * pipeline, `MeshManager`, `KeyExchange`, `IdentityKeyStore` and the engine read, so they never disagree.
 *
 * On when the switch is on — [buildDefault] (`BuildConfig.POST_QUANTUM`), or a debug build's persisted bridge override
 * ([override], always null in a release build, which has no switch) — and this build's profile carries the ratchet bits
 * and `CAP_PQ` ([withheldCapabilities] withholds neither: the lab's "no post-quantum" phone withholds `CAP_PQ`, as
 * `MeshManager.withheldCapabilities` does); **or** whatever those say, once this identity has published a `pqkeys` frame
 * ([published]) or pinned any peer's ML-DSA key ([notePinned], primed at mesh start). Peers then hold its pin and lock and
 * would seal v4 to a phone that can't open it, and DMs to the peers it locked would wait for good, so it can't be turned
 * off: [log] says so once, and it stays on.
 *
 * Pure and synchronous: [isOn] is read from a profile's capability bits and from `IdentityKeyStore` under its monitor, so
 * every input is a plain read; the override and the pin are held here as volatile fields the caller primes.
 */
class PostQuantumSwitch(
    private val buildDefault: Boolean,
    private val withheldCapabilities: Long = 0L,
    // Whether this identity has published a `pqkeys` frame: `IdentityKeyStore.lastPublishedPqKeys() != null`. Must not read
    // this switch (the key store asks [isOn] under its own monitor, and reads its file for this).
    private val published: () -> Boolean = { false },
    private val log: (String) -> Unit = {},
) {
    /** A debug build's bridge override, persisted by the caller and primed at start; null leaves [buildDefault]. */
    @Volatile
    var override: Boolean? = null

    @Volatile
    private var pinnedAny = false

    @Volatile
    private var loggedStuck = false

    /** Some peer's ML-DSA key is pinned (a pin just landed, or the start found one): post-quantum can't turn off now. */
    fun notePinned() {
        pinnedAny = true
    }

    /** Whether the switch alone asks for post-quantum, before the "can't turn off" rule. */
    fun wanted(): Boolean = (override ?: buildDefault) && withheldCapabilities and REQUIRED == 0L

    /** Whether post-quantum is on now (the contract §2). */
    fun isOn(): Boolean {
        if (wanted()) return true
        if (!pinnedAny && !published()) return false
        if (!loggedStuck) {
            loggedStuck = true
            log("post-quantum stays on: this identity has published its pqkeys or pinned a peer's, and peers hold its lock")
        }
        return true
    }

    companion object {
        /** The bits a profile must carry for post-quantum to be on: `CAP_PQ` rides only beside the ratchet bits. */
        private const val REQUIRED = Protocol.CAP_PQ or Protocol.CAP_RATCHET or Protocol.CAP_CRYPTO_V3
    }
}
