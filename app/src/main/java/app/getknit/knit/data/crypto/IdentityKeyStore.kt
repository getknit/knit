package app.getknit.knit.data.crypto

import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import app.getknit.knit.crash.TraceText
import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.TinkInit
import app.getknit.knit.mesh.crypto.cryptoCbor
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.PqSigner
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.PublicKeySign
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HpkePrivateKey
import com.google.crypto.tink.signature.Ed25519PrivateKey
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.encodeToByteArray

/** This device's long-term E2E private keysets plus the public bundle it advertises. */
data class IdentityKeys(
    val hybridPrivate: KeysetHandle,
    val sigPrivate: KeysetHandle,
    val publicBundle: PublicKeyBundle,
)

/**
 * One of this device's ratchet signed prekeys, in publishable form: the raw X25519 public key plus the
 * detached Ed25519 signature over [RatchetCrypto.spkSigningBytes]. The private half never leaves
 * [IdentityKeyStore].
 */
class SignedPrekey(
    val id: Int,
    val pub: ByteArray,
    val sig: ByteArray,
    val createdAt: Long,
)

/**
 * This device's current ML-KEM-1024 prekey in publishable form (`PqPrekey` in a `pqkeys` frame, ADR 2026-11.d97g): its
 * id in its own space (`kpkid`), the encapsulation key, and the detached Ed25519 signature over
 * [RatchetCrypto.pqspkSigningBytes]. The private seed never leaves [IdentityKeyStore].
 */
class PqSignedPrekey(
    val id: Int,
    val pub: ByteArray,
    val sig: ByteArray,
    val createdAt: Long,
)

/**
 * The `pqkeys` frame this identity last published, as the publisher recorded it: its content [version] (the order a
 * receiver keeps, contract §4), the KEM prekey id it carried, and the frame's own [sig] and [signed] bytes, so the
 * author can serve its frame byte for byte even after a database loss.
 */
class PublishedPqKeys(
    val version: Long,
    val kpkid: Int,
    val sig: ByteArray,
    val signed: ByteArray,
) {
    override fun toString(): String = "PublishedPqKeys(version=$version, kpkid=$kpkid, ${signed.size} B)"
}

/**
 * The one spool wrapper of this identity's current `pqkeys` frame (the pqxdh contract §5, revisions 3 and 5): the
 * published content byte for byte in a fresh frame — a new canonical id, [sentAt] our clock at the wrap, a new Ed25519
 * frame signature [sig] over [signed]. Shared by every DM and pair scope and persisted beside the published frame, so a
 * restart or a second scope never mints another id. The spool round re-wraps it once [sentAt] is half the scope's
 * retention old, and stores the new one before it pushes. Key answers and the flood serve the published frame, never this.
 */
class PqSpoolWrapper(
    val signed: ByteArray,
    val sig: ByteArray,
    val sentAt: Long,
) {
    override fun toString(): String = "PqSpoolWrapper(sentAt=$sentAt, ${signed.size} B)"
}

/**
 * One v4 init of [peerId]'s this phone answered in the session set (the session-set contract §3, option (d)): its alias
 * ([alias], `SessionId.ofEphemeral` of the init's ephemeral, 16 bytes) and [at], this phone's clock when it was answered.
 * After a restore, a re-served copy of it is dropped rather than added again, and it enters its peer (revision 48).
 */
class AnsweredInit(
    val peerId: String,
    val alias: ByteArray,
    val at: Long,
) {
    override fun equals(other: Any?): Boolean =
        other is AnsweredInit && peerId == other.peerId && alias.contentEquals(other.alias) && at == other.at

    override fun hashCode(): Int = (peerId.hashCode() * HASH_PRIME + alias.contentHashCode()) * HASH_PRIME + at.hashCode()

    override fun toString(): String = "AnsweredInit($peerId, at=$at)"

    private companion object {
        const val HASH_PRIME = 31
    }
}

/**
 * Generates and persists this device's long-term end-to-end identity keypairs — a Tink **hybrid**
 * keypair (HPKE/X25519 — wraps v1 per-message content keys to us; its X25519 half doubles as the v2
 * ratchet DH identity, see [dhIdentityPrivate]) and an **Ed25519** keypair (signs our outbound
 * frames) — plus the rotating **ratchet signed prekeys** (v2 session bootstrap, X3DH-style). The
 * private material is serialized, wrapped (AES-256-GCM under a hardware-backed AndroidKeyStore key)
 * via [KeystoreSecret], and stored in `filesDir/identity.key`.
 *
 * With post-quantum on ([pqOn], ADR 2026-11.d97g; the pqxdh contract §3) the same file holds the rotating
 * **ML-KEM-1024 prekeys** (seeds `d‖z`, their own id space, rotating with the X25519 prekey) and what this identity
 * last published as its `pqkeys` frame. The **ML-DSA-87 identity key is derived, never stored**: ξ comes from the Ed25519
 * seed ([pqSign]), so every copy of the identity (a backup, a restore) regenerates the key peers pin.
 *
 * This lives **outside** the Room database on purpose: the identity (and the prekeys peers may hold
 * in-flight session initiations against) must survive anything that takes `knit.db` down — the
 * [DatabaseKey] lost-wrap wipe path — otherwise every such event would mint a new nodeId and
 * break peers' pinned keys and decryptability of stored ciphertext.
 *
 * Mirrors [DatabaseKey]'s "generate once, transparently load thereafter" lifecycle, and its rule for a failed
 * unwrap (ADR 2026-10.47rw): a new identity is minted only when there is no file or the old one is proven lost
 * (kept aside first); a Keystore refusal throws [KeystoreUnavailableException] and caches nothing, so the next
 * call tries again and finds the same identity. A wrap that opens but does not parse is never a reason to mint: every
 * peer pins the node id this file certifies. It is unwrapped again first, over [rereadDelaysMs], since a Keystore can
 * hand back other bytes than it sealed with its tag verified, and what still fails is a crash whose message and frames
 * carry each read's [CborShape].
 *
 * [pqOn] is whether this build's post-quantum is on (contract §2), read at each call; nothing post-quantum is minted
 * while it answers false, and the first call after it turns true mints. The caller owns the switch; this class never
 * reads settings, but it treats a file that records a publication as on whatever [pqOn] says (`pqOnHere`), so a
 * published identity stays on here too.
 */
@Suppress("TooManyFunctions") // one entry point per key the identity file holds, and the post-quantum ones beside them
class IdentityKeyStore(
    private val secret: KeystoreSecret,
    private val rereadDelaysMs: List<Long> = KeystoreSecret.RETRY_DELAYS_MS,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val pqOn: () -> Boolean = { false },
) {
    @Volatile
    private var cached: Loaded? = null

    init {
        TinkInit.ensure()
    }

    /** Returns the device identity keys, generating and persisting them on first use. */
    fun keys(): IdentityKeys = loaded().keys

    /**
     * The raw X25519 scalar of the hybrid identity key, for the v2 ratchet's X3DH derivations. Safe to
     * reuse across HPKE and X3DH: every ratchet derivation is domain-separated under `knit/dm/v2/...`
     * labels, disjoint from RFC 9180's.
     */
    fun dhIdentityPrivate(): ByteArray =
        (
            loaded()
                .keys.hybridPrivate.primary.key as HpkePrivateKey
        ).privateKeyBytes
            .toByteArray(InsecureSecretKeyAccess.get())

    /**
     * The newest signed prekey in publishable form, minting the first one on demand. Rotation is
     * [rotatePrekeyIfDue]'s job — callers that publish (the profile path) only ever read this.
     */
    @Synchronized
    fun currentPrekey(now: Long): SignedPrekey {
        val state = loaded()
        val newest = state.stored.prekeys?.maxByOrNull { it.id }
        if (newest != null) return signedPrekey(newest)
        return signedPrekey(checkNotNull(mint(state, now, x25519 = true, kem = false).prekeys?.maxByOrNull { it.id }))
    }

    /**
     * Mints a fresh signed prekey when the newest is older than [SPK_ROTATE_MS] (or none exists),
     * pruning retention to the newest [SPK_KEEP]. Returns true when a rotation happened — the caller
     * must then bump `profileVersion` so the new prekey re-floods. Old privates are retained so
     * in-flight initiations against a recently superseded prekey still open (~[SPK_KEEP] weeks).
     *
     * With post-quantum on ([pqOnHere]), the KEM prekey rotates on the same cadence and, when both are due, in the same
     * write (contract §3): when there is none yet or the newest is at least [SPK_ROTATE_MS] old. An X25519 rotation never
     * takes a younger KEM prekey with it (the crypto review's N2), so the [SPK_KEEP] kept KEM privates always span at
     * least four cadences plus one, however a late switch-on or a lazy mint put the two out of phase. A KEM-only mint
     * returns false, since the profile has nothing new to carry until the `pqkeys` frame is out; the caller learns of
     * every KEM mint from [pqPublishOwed], which survives a restart.
     *
     * A prekey that cannot be stored is false too, and the next heal tries again: the old one stands, and a phone that
     * never had one finds out in [currentPrekey], which throws. Both callers run this inline, the mesh start and the
     * heal basket, so a throw here would cost every step after it, each time.
     */
    @Synchronized
    @Suppress("TooGenericExceptionCaught") // whatever the Keystore or the disk threw, the old prekey stands
    fun rotatePrekeyIfDue(now: Long): Boolean {
        val state = loaded()
        val newest = state.stored.prekeys?.maxByOrNull { it.id }
        val x25519Due = newest == null || now - newest.createdAt >= SPK_ROTATE_MS
        val newestKem = state.stored.pqPrekeys?.maxByOrNull { it.id }
        val kemDue = pqOnHere(state.stored) && (newestKem == null || now - newestKem.createdAt >= SPK_ROTATE_MS)
        if (!x25519Due && !kemDue) return false
        return try {
            mint(state, now, x25519 = x25519Due, kem = kemDue)
            x25519Due
        } catch (e: Exception) {
            Log.w(TAG, "prekey not rotated; trying again at the next heal", e)
            false
        }
    }

    /**
     * Mints a fresh signed prekey now, whatever the newest one's age — the first start after a backup
     * restore, where the phone this identity came from may have minted prekeys after the snapshot and a
     * peer may hold one of those ids against a different public key. The caller bumps `profileVersion`
     * (a restore does, unconditionally) so the fresh prekey outranks any the old phone published.
     *
     * With post-quantum on ([pqOnHere]: always, for an identity that has published) the KEM prekey is minted too,
     * for the same reason in its own id space: the old phone may have published a `kpkid` past the snapshot's against
     * another key. [pqPublishOwed] then answers true.
     */
    @Synchronized
    fun rotatePrekey(now: Long) {
        val state = loaded()
        mint(state, now, x25519 = true, kem = pqOnHere(state.stored))
    }

    /**
     * The newest KEM prekey in publishable form, minting the first one when post-quantum is on and there is none;
     * null when it is off and none was ever minted. Rotation is [rotatePrekeyIfDue]'s job, as for [currentPrekey].
     */
    @Synchronized
    fun currentPqPrekey(now: Long): PqSignedPrekey? {
        val state = loaded()
        val newest =
            state.stored.pqPrekeys?.maxByOrNull { it.id }
                ?: if (pqOnHere(state.stored)) {
                    mint(state, now, x25519 = false, kem = true).pqPrekeys?.maxByOrNull { it.id }
                } else {
                    null
                }
        return newest?.let(::pqSignedPrekey)
    }

    /** The private seed (`d‖z`) of KEM prekey [kpkid], or null when it has been pruned or never existed. */
    @Synchronized
    fun pqPrekeySeedFor(kpkid: Int): ByteArray? =
        loaded()
            .stored.pqPrekeys
            ?.firstOrNull { it.id == kpkid }
            ?.seed
            ?.copyOf()

    /**
     * Whether a `pqkeys` frame is owed: post-quantum is on and the newest KEM prekey is not the one the last recorded
     * publication carried (a first mint, a rotation, a restore). Read from the file rather than kept as a flag, so a
     * process that dies between a mint and its publication still publishes after the restart.
     */
    @Synchronized
    fun pqPublishOwed(): Boolean {
        val stored = loaded().stored
        if (!pqOnHere(stored)) return false
        val newest = stored.pqPrekeys?.maxOfOrNull { it.id } ?: return false
        return stored.pqPublished?.kpkid != newest
    }

    /** What this identity last published as its `pqkeys` frame, or null before its first publication. */
    @Synchronized
    fun lastPublishedPqKeys(): PublishedPqKeys? =
        loaded().stored.pqPublished?.let { PublishedPqKeys(it.version, it.kpkid, it.sig.copyOf(), it.signed.copyOf()) }

    /**
     * The version the next `pqkeys` frame carries: `max(now, last published + 1)` (contract §4). Wall clock so a
     * restored identity, whose recorded version is the snapshot's, still outranks what the old phone published since.
     */
    @Synchronized
    fun nextPqKeysVersion(now: Long): Long = maxOf(now, (loaded().stored.pqPublished?.version ?: 0L) + 1)

    /**
     * Records [published] as this identity's own `pqkeys` frame, in the same wrapped file as the keys, so the author
     * serves it after a database loss. Versions only climb: a [published] not above the recorded one is a publisher's
     * bug and throws.
     */
    @Synchronized
    fun recordPublishedPqKeys(published: PublishedPqKeys) {
        val state = loaded()
        val last = state.stored.pqPublished?.version
        require(last == null || published.version > last) { "a pqkeys version only climbs" }
        val record =
            StoredPqPublished(published.version, published.kpkid, published.sig.copyOf(), published.signed.copyOf(), floodOwed = true)
        // The old frame's spool wrapper goes with it: the next spool round wraps this one (contract §5, revision 5).
        store(state, state.stored.copy(pqPublished = record, pqSpoolWrap = null))
    }

    /**
     * Whether the recorded `pqkeys` frame still owes its one flood (the pqxdh contract §4, revision 9): set by
     * [recordPublishedPqKeys], cleared by [markPqKeysFlooded] once it went out to a linked neighbour. Read from the file,
     * so a restart before the first link-up floods at the next session's.
     */
    @Synchronized
    fun pqFloodOwed(): Boolean = loaded().stored.pqPublished?.floodOwed == true

    /** The recorded frame at [version] went out on the flood: its flag clears. A no-op for any other version. */
    @Synchronized
    fun markPqKeysFlooded(version: Long) {
        val state = loaded()
        val record = state.stored.pqPublished?.takeIf { it.version == version && it.floodOwed } ?: return
        store(state, state.stored.copy(pqPublished = record.copy(floodOwed = false)))
    }

    /**
     * The spool wrapper of the current `pqkeys` frame ([PqSpoolWrapper]), or null before the first wrap of it: a publish
     * ([recordPublishedPqKeys]) drops the old one, so the next spool round wraps the new frame.
     */
    @Synchronized
    fun pqSpoolWrapper(): PqSpoolWrapper? =
        loaded().stored.pqSpoolWrap?.let { PqSpoolWrapper(it.signed.copyOf(), it.sig.copyOf(), it.sentAt) }

    /**
     * Keeps [wrapper] as the one spool wrapper, in the same wrapped file as the published frame, before the caller pushes
     * it. Only with a publication on record, since a wrapper wraps it: the caller wraps [lastPublishedPqKeys]'s content
     * and nothing else. A wrap of an older publication can't land here after a newer publish, as both run under the
     * caller's own lock (the profile's).
     */
    @Synchronized
    fun recordPqSpoolWrapper(wrapper: PqSpoolWrapper) {
        val state = loaded()
        requireNotNull(state.stored.pqPublished) { "a spool wrapper wraps a published pqkeys frame" }
        store(state, state.stored.copy(pqSpoolWrap = StoredPqWrap(wrapper.signed.copyOf(), wrapper.sig.copyOf(), wrapper.sentAt)))
    }

    /**
     * Option (d)'s record (the session-set contract §3, revision 5): the v4 inits this phone answered in the set, within
     * [ANSWERED_TTL_MS] before [now] by this phone's clock, an entry stamped ahead of [now] included ([answeredInWindow]),
     * as the file holds them now. A restore reads it from the restored file, and a lost database key for the loss's time.
     * Empty while none was ever answered: release builds, where no pair is in the set, never write it.
     */
    @Synchronized
    fun answeredInits(now: Long): List<AnsweredInit> =
        loaded()
            .stored.answered
            .orEmpty()
            .filter { answeredInWindow(it.at, now) }
            .map { AnsweredInit(it.peerId, it.alias.copyOf(), it.at) }

    /**
     * Adds [answers] to the record and rewrites the file once ([boundAnswered]: entries past [ANSWERED_TTL_MS] at [now]
     * pruned, at most [ANSWERED_PER_PEER] per peer and [ANSWERED_MAX] in all, the oldest out). The caller coalesces, so a
     * peer can't force one rewrite per init. Nothing to add writes nothing.
     */
    @Synchronized
    fun recordAnsweredInits(
        answers: List<AnsweredInit>,
        now: Long,
    ) {
        if (answers.isEmpty()) return
        val state = loaded()
        val held =
            state.stored.answered
                .orEmpty()
                .map { AnsweredInit(it.peerId, it.alias, it.at) }
        val kept = boundAnswered(held + answers, now).map { StoredAnswered(it.peerId, it.alias.copyOf(), it.at) }
        store(state, state.stored.copy(answered = kept))
    }

    /**
     * Drops [peerId]'s entries from option (d)'s record, in one write when it held any (`BlockListWatch`, a removal of
     * the contact or a declined request). Nothing held for it writes nothing. A Keystore seal and a file rewrite under
     * this store's monitor: never on the main thread (`AnsweredInitWriter` runs it on its own IO scope).
     */
    @WorkerThread
    fun forgetAnswered(peerId: String) = forgetAnsweredWhere { it == peerId }

    /**
     * Drops every entry of option (d)'s record whose peer [drop] names, in one write when any goes; nothing to drop writes
     * nothing. A restore keeps only its wiped peers' entries this way. Off the main thread, as [forgetAnswered].
     */
    @WorkerThread
    @Synchronized
    fun forgetAnsweredWhere(drop: (peerId: String) -> Boolean) {
        val state = loaded()
        val held = state.stored.answered ?: return
        if (held.none { drop(it.peerId) }) return
        store(state, state.stored.copy(answered = held.filterNot { drop(it.peerId) }))
    }

    /**
     * This identity's ML-DSA-87 signature over [message] (a `pqkeys` frame's `idk.sig`, contract §4) through the signing
     * seam ([PqSigner.HEDGED] in the app). The key is derived for this one call from the Ed25519 seed (contract §3: ξ is
     * never stored, so every copy of the identity signs with the same key), and ξ and the seed are zeroed after.
     */
    fun pqSign(
        message: ByteArray,
        signer: PqSigner = PqSigner.HEDGED,
    ): ByteArray = withPqIdentitySeed { xi -> signer.sign(xi, message) }

    /** This identity's ML-DSA-87 public key, the one a `pqkeys` frame carries and peers pin once. */
    fun pqIdentityPublicKey(): ByteArray = withPqIdentitySeed(PqCrypto::mlDsaPublicKey)

    /** Runs [use] on ξ, derived from the Ed25519 seed, and zeroes both after, whatever post-quantum's switch says. */
    private inline fun <T> withPqIdentitySeed(use: (ByteArray) -> T): T {
        val seed = ed25519Seed()
        val xi =
            try {
                PqCrypto.identitySeed(seed)
            } finally {
                seed.fill(0)
            }
        return try {
            use(xi)
        } finally {
            xi.fill(0)
        }
    }

    /**
     * Whether post-quantum is on for this store: the caller's [pqOn], or a file that records a publication. Contract §2:
     * once an identity has published a `pqkeys` frame its peers hold its pin and lock, so it stays on whatever the
     * switch says — and a restore of a published identity mints and republishes whatever order the caller wires its
     * switch in (the crypto review's N3).
     */
    private fun pqOnHere(stored: Stored): Boolean = pqOn() || stored.pqPublished != null

    /**
     * The Ed25519 signing key's RFC 8032 secret key (the 32-byte seed, never the clamped scalar), a fresh copy the
     * caller zeroes. Tink's `Ed25519PrivateKey.privateKeyBytes` is that seed: `IdentityKeyStorePqTest` pins that its
     * RFC 8032 public key is the bundle's signing key.
     */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE) // lint's VisibleForTests refuses any other caller
    internal fun ed25519Seed(): ByteArray =
        (
            loaded()
                .keys.sigPrivate.primary.key as Ed25519PrivateKey
        ).privateKeyBytes
            .toByteArray(InsecureSecretKeyAccess.get())

    /** The private half of prekey [id], or null when it has been pruned (initiator must re-init). */
    @Synchronized
    fun prekeyPrivFor(id: Int): ByteArray? =
        loaded()
            .stored.prekeys
            ?.firstOrNull { it.id == id }
            ?.priv

    @Synchronized
    private fun loaded(): Loaded {
        cached?.let { return it }
        val state =
            when (val read = secret.read()) {
                is Unwrapped.Present -> {
                    parseOrReread(read.bytes)
                }

                Unwrapped.Absent -> {
                    generateAndStore(freshKey = false)
                }

                is Unwrapped.Lost -> {
                    Log.w(TAG, "Identity keys lost (${read.reason}); regenerating", read.cause)
                    secret.keepAside()
                    generateAndStore(freshKey = read.reason == Loss.KEY_INVALIDATED)
                }

                is Unwrapped.Unavailable -> {
                    throw KeystoreUnavailableException("identity keys", read.cause)
                }
            }
        cached = state
        return state
    }

    /**
     * Parses [first], unwrapping again after each of [rereadDelaysMs] while what opens does not parse. A verified tag
     * vouches for the bytes, so a parse failure is a bad build or a Keystore handing back other bytes than it sealed:
     * on Play, 2.9.0, one Redmi Note 14 Pro+ (API 36) opened its identity and failed mid-array, which no build writes.
     * A glitch on the way out reads right a moment later. A bad build, or bytes altered on the way in, fail every
     * read; the exception then says whether the reads agreed and what each one looked like, and nothing is minted. Its
     * frames say it too ([TraceText]): that is the only part of this crash Play keeps, and the phone that needs it
     * cannot open Diagnostics.
     */
    private fun parseOrReread(first: ByteArray): Loaded {
        val reads = mutableListOf(first)
        var firstFailure: Throwable? = null
        var stoppedBy: String? = null
        for (attempt in 0..rereadDelaysMs.size) {
            if (attempt > 0) {
                sleep(rereadDelaysMs[attempt - 1])
                when (val again = secret.read()) {
                    is Unwrapped.Present -> reads += again.bytes
                    else -> stoppedBy = "read ${attempt + 1} ${again.verdict()}"
                }
                if (stoppedBy != null) break
            }
            val parsed = runCatching { parse(reads.last()) }
            parsed.getOrNull()?.let { loaded ->
                if (attempt > 0) Log.w(TAG, "identity parsed on read ${attempt + 1}; the Keystore handed back other bytes before")
                return loaded
            }
            val failure = checkNotNull(parsed.exceptionOrNull())
            Log.w(TAG, "identity read ${attempt + 1} opened but does not parse", failure)
            if (firstFailure == null) firstFailure = failure
        }
        val described = describeReads(reads, stoppedBy)
        throw TraceText.carry(
            IllegalStateException("identity keys unwrapped but do not parse; not minting over them. $described", firstFailure),
            described,
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun parse(blob: ByteArray): Loaded {
        val stored = cryptoCbor.decodeFromByteArray<Stored>(blob)
        val hybrid = TinkProtoKeysetFormat.parseKeyset(stored.hybridPriv, InsecureSecretKeyAccess.get(), RegistryConfiguration.get())
        val sig = TinkProtoKeysetFormat.parseKeyset(stored.sigPriv, InsecureSecretKeyAccess.get(), RegistryConfiguration.get())
        return Loaded(IdentityKeys(hybrid, sig, PublicKeyBundle.fromPrivate(hybrid, sig)), stored)
    }

    /**
     * Mints the identity and proves its wrap reads back before anything signs with it: a Keystore that seals but
     * never opens again would otherwise have the next start read the file as lost and mint a second node id.
     */
    @OptIn(ExperimentalSerializationApi::class)
    private fun generateAndStore(freshKey: Boolean): Loaded {
        val hybrid = KeysetHandle.generateNew(KeyTemplates.get(HYBRID_TEMPLATE).toParameters(), RegistryConfiguration.get())
        val sig = KeysetHandle.generateNew(KeyTemplates.get(SIG_TEMPLATE).toParameters(), RegistryConfiguration.get())
        val stored =
            Stored(
                hybridPriv = TinkProtoKeysetFormat.serializeKeyset(hybrid, InsecureSecretKeyAccess.get(), RegistryConfiguration.get()),
                sigPriv = TinkProtoKeysetFormat.serializeKeyset(sig, InsecureSecretKeyAccess.get(), RegistryConfiguration.get()),
            )
        val state = Loaded(IdentityKeys(hybrid, sig, PublicKeyBundle.fromPrivate(hybrid, sig)), stored)
        val blob = cryptoCbor.encodeToByteArray(stored)
        runCatching { secret.store(blob, freshKey) }.onFailure { throw KeystoreUnavailableException("new identity keys", it) }
        val back = secret.read()
        if (back !is Unwrapped.Present || !back.bytes.contentEquals(blob)) {
            throw KeystoreUnavailableException("new identity keys", (back as? Unwrapped.Unavailable)?.cause)
        }
        return state
    }

    /**
     * Mints X25519 prekey `newest.id + 1` when [x25519] and KEM prekey `newest kpkid + 1` when [kem], each list pruned to
     * its newest [SPK_KEEP], and persists both in one write. The rebuild is a [Stored.copy], never a constructor call:
     * the old three-argument rebuild here would have dropped every field added since on each rotation.
     */
    private fun mint(
        state: Loaded,
        now: Long,
        x25519: Boolean,
        kem: Boolean,
    ): Stored {
        var next = state.stored
        if (x25519) {
            val nextId = (next.prekeys?.maxOfOrNull { it.id } ?: 0) + 1
            val fresh = StoredPrekey(id = nextId, priv = RatchetCrypto.generateKeyPair().priv, createdAt = now)
            next = next.copy(prekeys = (next.prekeys.orEmpty() + fresh).sortedByDescending { it.id }.take(SPK_KEEP))
        }
        if (kem) {
            val nextId = (next.pqPrekeys?.maxOfOrNull { it.id } ?: 0) + 1
            val fresh = StoredPqPrekey(id = nextId, seed = PqCrypto.mlKemNewSeed(), createdAt = now)
            next = next.copy(pqPrekeys = (next.pqPrekeys.orEmpty() + fresh).sortedByDescending { it.id }.take(SPK_KEEP))
        }
        store(state, next)
        return next
    }

    /** Persists [next] beside [state]'s keys, then caches it: a write that throws leaves the cache as it was. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun store(
        state: Loaded,
        next: Stored,
    ) {
        secret.store(cryptoCbor.encodeToByteArray(next))
        cached = Loaded(state.keys, next)
    }

    private fun signedPrekey(record: StoredPrekey): SignedPrekey {
        val pub = RatchetCrypto.publicFromPrivate(record.priv)
        return SignedPrekey(
            id = record.id,
            pub = pub,
            sig = signer().sign(RatchetCrypto.spkSigningBytes(record.id, pub)),
            createdAt = record.createdAt,
        )
    }

    private fun pqSignedPrekey(record: StoredPqPrekey): PqSignedPrekey {
        val pub = PqCrypto.mlKemPublicKey(record.seed)
        return PqSignedPrekey(
            id = record.id,
            pub = pub,
            sig = signer().sign(RatchetCrypto.pqspkSigningBytes(record.id, pub)),
            createdAt = record.createdAt,
        )
    }

    private fun Unwrapped.verdict(): String =
        when (this) {
            is Unwrapped.Lost -> "lost ($reason)"
            is Unwrapped.Unavailable -> "refused (${cause.javaClass.simpleName})"
            Unwrapped.Absent -> "found no file"
            is Unwrapped.Present -> "opened"
        }

    private fun signer(): PublicKeySign = loaded().keys.sigPrivate.getPrimitive(RegistryConfiguration.get(), PublicKeySign::class.java)

    private class Loaded(
        val keys: IdentityKeys,
        val stored: Stored,
    )

    /**
     * The identity file's plaintext. A data class so every rebuild is a `copy` that keeps the fields it does not name
     * (see [mint]); its generated `toString` would print key bytes, so it is never logged or interpolated.
     */
    @Serializable
    private data class Stored(
        val hybridPriv: ByteArray,
        val sigPriv: ByteArray,
        // Additive (nullable): blobs written by older builds parse fine, and cryptoCbor's
        // ignoreUnknownKeys lets an older build read a newer blob (dropping the prekeys is safe — they
        // regenerate).
        val prekeys: List<StoredPrekey>? = null,
        // Post-quantum (ADR 2026-11.d97g), additive the same way. An older build that rotates its X25519 prekey
        // rewrites the file without these: a downgrade loses the KEM prekeys peers may hold and the own frame, which a
        // re-upgrade re-mints and re-publishes.
        val pqPrekeys: List<StoredPqPrekey>? = null,
        val pqPublished: StoredPqPublished? = null,
        // The spool wrapper of [pqPublished] (contract §5, revision 5), additive the same way; null until the first wrap.
        val pqSpoolWrap: StoredPqWrap? = null,
        // Option (d)'s answered-init record (the session-set contract §3), additive the same way: null until the first v4
        // init answered in the set, so a release build's file is what it was. An older build that rewrites the file drops
        // it, which only lets a later restore re-add a pre-wipe init (§13's edge).
        val answered: List<StoredAnswered>? = null,
    )

    @Serializable
    private class StoredPrekey(
        val id: Int,
        val priv: ByteArray,
        val createdAt: Long,
    )

    /** An ML-KEM-1024 prekey: its `kpkid` and its 64-byte seed `d‖z`. */
    @Serializable
    private class StoredPqPrekey(
        val id: Int,
        val seed: ByteArray,
        val createdAt: Long,
    )

    /**
     * [PublishedPqKeys] as stored, with [floodOwed]: recorded but not yet flooded (revision 9). Additive: a record without
     * it reads as flooded.
     */
    @Serializable
    private data class StoredPqPublished(
        val version: Long,
        val kpkid: Int,
        val sig: ByteArray,
        val signed: ByteArray,
        val floodOwed: Boolean = false,
    )

    /** [AnsweredInit] as stored. */
    @Serializable
    private class StoredAnswered(
        val peerId: String,
        val alias: ByteArray,
        val at: Long,
    )

    /** [PqSpoolWrapper] as stored. */
    @Serializable
    private class StoredPqWrap(
        val signed: ByteArray,
        val sig: ByteArray,
        val sentAt: Long,
    )

    companion object {
        private const val TAG = "IdentityKeyStore"

        /** The AndroidKeyStore alias the identity file is wrapped under, and the file's name in `filesDir`. */
        const val KEYSTORE_ALIAS = "knit_identity_key"
        const val FILE_NAME = "identity.key"

        /** Every field name the identity file holds: the only text [CborShape] may print from it. */
        private val FIELD_NAMES: Set<String> =
            (
                Stored.serializer().descriptor.elementNames +
                    StoredPrekey.serializer().descriptor.elementNames +
                    StoredPqPrekey.serializer().descriptor.elementNames +
                    StoredPqPublished.serializer().descriptor.elementNames +
                    StoredPqWrap.serializer().descriptor.elementNames +
                    StoredAnswered.serializer().descriptor.elementNames
            ).toSet()

        /** Option (d)'s window (contract §3): an answered init is kept, and read, for 48 h after its answer. */
        const val ANSWERED_TTL_MS = 48 * 60 * 60_000L

        /**
         * Whether a record stamped [at] is inside option (d)'s window at [now], both this phone's clock: younger than
         * [ANSWERED_TTL_MS], with no bound ahead. The session-set contract §8 (revisions 63 and 65): a list that suppresses
         * repeats keeps an entry stamped ahead of the clock, since a step back only keeps it longer, which can suppress a
         * repeat but never adds one; dropping it let a re-served answered init re-add its session after a restore or a lost
         * key. An entry ages out once the clock has passed it by the TTL; [ANSWERED_PER_PEER] and [ANSWERED_MAX] bound the
         * rest.
         */
        fun answeredInWindow(
            at: Long,
            now: Long,
        ): Boolean = now - at < ANSWERED_TTL_MS

        /** Option (d)'s per-peer bound (contract §3): the 8 newest answered inits of a peer. */
        const val ANSWERED_PER_PEER = 8

        /**
         * The record's bound across peers: 256 entries, about 14 KB in the file (a peer id, a 16-byte alias and a stamp
         * each). Thirty-two peers answering at the per-peer bound within 48 h is far past an honest phone's traffic, and a
         * Sybil flood of fresh v4 inits from many identities only evicts the oldest entries: what that costs is a restore
         * that re-adds a pre-wipe init (§13's known edge), never a message, and the file never grows past it.
         */
        const val ANSWERED_MAX = 256

        /**
         * The record's bounds over [entries] at [now] (contract §3): entries [ANSWERED_TTL_MS] old or older pruned (one
         * stamped ahead of [now] is kept, [answeredInWindow]), one entry per (peer, alias) keeping the newest stamp, then
         * [ANSWERED_PER_PEER] of each peer, then [ANSWERED_MAX] in all. Pure.
         *
         * The caps rank by the session-set contract §8, revision 184: an entry stamped ahead of [now] ranks as if stamped
         * now (`minOf(at, now)`), so a clock stepped back can't let entries stamped ahead crowd out a real answer, and of
         * two that rank alike the one written last is kept. Write order is [entries]' order: callers pass the stored
         * record followed by the new answers (`recordAnsweredInits`, `AnsweredInitWriter`'s pending list in append order),
         * and the result keeps that order, so the stored record stays in write order for the next call.
         */
        fun boundAnswered(
            entries: List<AnsweredInit>,
            now: Long,
        ): List<AnsweredInit> {
            val written = entries.withIndex().filter { answeredInWindow(it.value.at, now) }
            val unique =
                written
                    .groupBy { it.value.peerId to it.value.alias.toList() }
                    .values
                    .map { same -> same.maxWith(compareBy({ it.value.at }, { it.index })) }
            val byRank = compareByDescending<IndexedValue<AnsweredInit>> { minOf(it.value.at, now) }.thenByDescending { it.index }
            val perPeer = unique.groupBy { it.value.peerId }.values.flatMap { it.sortedWith(byRank).take(ANSWERED_PER_PEER) }
            return perPeer
                .sortedWith(byRank)
                .take(ANSWERED_MAX)
                .sortedBy { it.index }
                .map { it.value }
        }

        /**
         * Whether the unparsed [reads] were the same bytes, and the shape of each different one: `3 reads, the same
         * bytes every time: 1043 B {hybridPriv:[i×92 sigPriv:[i×154]@203 …` says the Keystore keeps answering what it sealed.
         */
        private fun describeReads(
            reads: List<ByteArray>,
            stoppedBy: String?,
        ): String {
            val distinct = mutableListOf<IndexedValue<ByteArray>>()
            reads.withIndex().forEach { read -> if (distinct.none { it.value.contentEquals(read.value) }) distinct += read }
            val count = if (reads.size == 1) "1 read" else "${reads.size} reads"
            val shapes =
                if (distinct.size == 1) {
                    val agreement = if (reads.size == 1) "" else ", the same bytes every time"
                    "$count$agreement: ${CborShape.describe(reads.first(), FIELD_NAMES)}"
                } else {
                    "$count, ${distinct.size} different: " +
                        distinct.joinToString("; ") { (index, bytes) -> "read ${index + 1} ${CborShape.describe(bytes, FIELD_NAMES)}" }
                }
            return if (stoppedBy == null) shapes else "$shapes; $stoppedBy"
        }

        /**
         * The node id the identity in [blob] (a [KeystoreSecret]'s plaintext, as [keys] would load it)
         * certifies — parsed without persisting anything, so a backup restore can check the identity it is
         * about to install against its manifest. Throws on a blob that is not an identity, and never mints or
         * stores anything — which is exactly what a verification must never do.
         */
        @OptIn(ExperimentalSerializationApi::class)
        fun nodeIdOf(blob: ByteArray): String {
            TinkInit.ensure()
            val stored = cryptoCbor.decodeFromByteArray<Stored>(blob)
            val hybrid = TinkProtoKeysetFormat.parseKeyset(stored.hybridPriv, InsecureSecretKeyAccess.get(), RegistryConfiguration.get())
            val sig = TinkProtoKeysetFormat.parseKeyset(stored.sigPriv, InsecureSecretKeyAccess.get(), RegistryConfiguration.get())
            return NodeId.fromPublicKeyBundle(PublicKeyBundle.fromPrivate(hybrid, sig).encoded)
        }

        // HPKE with X25519 + HKDF-SHA256 + AES-256-GCM (Tink's own impl; works on minSdk 29). The _RAW
        // (NO_PREFIX) variants emit bare RFC 9180 wrapped keys (`enc‖ct`) and RFC 8032 signatures (64 B) —
        // no 5-byte Tink output prefix — so the wire is Tink-free and iOS-interoperable (the launch-baseline
        // wire layout; see PublicKeyBundle + docs/WIRE_COMPAT.md). Changing these re-mints every nodeId.
        private const val HYBRID_TEMPLATE = "DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM_RAW"
        private const val SIG_TEMPLATE = "ED25519_RAW"

        /** Signed-prekey rotation cadence; the PFS horizon of session *initiations* (design doc §prekeys). */
        private const val SPK_ROTATE_MS = 7 * 24 * 60 * 60_000L

        /**
         * Prekey privates retained (current + 4 predecessors ≈ 35 days of initiation lateness). Public because a restore
         * reads it as the peer's retention too: a reset sealed against a prekey fewer than this many ids behind the peer's
         * newest still opens, so it is never re-rooted (`RatchetSessions.restoreResetOwed`, ADR 2026-11.dgj2).
         */
        const val SPK_KEEP = 5
    }
}
