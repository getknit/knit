package app.getknit.knit.identity

import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.data.crypto.PqSignedPrekey
import app.getknit.knit.data.crypto.PqSpoolWrapper
import app.getknit.knit.data.crypto.PublishedPqKeys
import app.getknit.knit.data.crypto.SignedPrekey

/**
 * The device's mesh identity: a 128-bit [nodeId] (used as the mesh advert/endpoint name and the author of
 * messages/profiles) that is the hash of the long-term end-to-end [publicKeyBundle]. Because the
 * nodeId is *derived from* the keypair (see [NodeId.fromPublicKeyBundle]), identity is self-certifying
 * — no peer can claim our nodeId without our private key. The keypair (see [IdentityKeyStore]) is
 * generated once and survives independently of the database, so the nodeId is stable for the life of
 * that keypair.
 *
 * Separately, [deviceTag] is a key-independent, reinstall-surviving device tag used *only* for soft
 * block-list continuity (a blocked peer that regenerates their key returns under a new nodeId but the
 * same tag) — see [DeviceTag]. It is never part of routing, addressing, or trust.
 */
class Identity(
    private val keyStore: IdentityKeyStore,
    private val deviceIdSource: DeviceIdSource,
) : IdentitySource {
    @Volatile
    private var cachedNodeId: String? = null

    @Volatile
    private var cachedDeviceTag: String? = null

    /** This device's node id — the self-certifying hash of its [publicKeyBundle]. */
    override suspend fun nodeId(): String = cachedNodeId ?: NodeId.fromPublicKeyBundle(publicKeyBundle()).also { cachedNodeId = it }

    /** The base64 public-key bundle this device advertises in its profile (`ProfileContent.pubKey`). */
    override fun publicKeyBundle(): String = keyStore.keys().publicBundle.encoded

    /** This device's soft block-continuity tag (null when the platform reports no stable device id). */
    fun deviceTag(): String? = cachedDeviceTag ?: DeviceTag.derive(deviceIdSource.rawDeviceId()).also { cachedDeviceTag = it }

    /**
     * The raw X25519 identity private scalar — the input of the spool plane's **pair secret**
     * (`ScopeCrypto.pairSecret`, spec §3.5), the one scope input derived from the identity rather than a
     * session. Read on demand, never cached here, so the key stays behind the store's keystore wrap.
     */
    fun dhIdentityPrivate(): ByteArray = keyStore.dhIdentityPrivate()

    /** The current ratchet signed prekey to publish in the profile (v2 DM bootstrap), minting on first use. */
    fun currentPrekey(now: Long): SignedPrekey = keyStore.currentPrekey(now)

    /** Rotates the signed prekey when due; on true the caller must bump `profileVersion` so it re-floods. */
    fun rotatePrekeyIfDue(now: Long): Boolean = keyStore.rotatePrekeyIfDue(now)

    /** Rotates the signed prekey now, due or not (the first start after a restore); the caller bumps the version. */
    fun rotatePrekey(now: Long) = keyStore.rotatePrekey(now)

    /** Option (d)'s answered-init record (the session-set contract §3) within its 48 h at [now]: `IdentityKeyStore.answeredInits`. */
    fun answeredInits(now: Long): List<AnsweredInit> = keyStore.answeredInits(now)

    /** Adds [answers] to the record in one write: `IdentityKeyStore.recordAnsweredInits`. The caller coalesces. */
    fun recordAnsweredInits(
        answers: List<AnsweredInit>,
        now: Long,
    ) = keyStore.recordAnsweredInits(answers, now)

    // Post-quantum (ADR 2026-11.d97g): the key store's own members, for `MeshManager`'s publish and the key answers.

    /** The newest KEM prekey in publishable form, minting the first while post-quantum is on; null when off and none. */
    fun currentPqPrekey(now: Long): PqSignedPrekey? = keyStore.currentPqPrekey(now)

    /** Whether a `pqkeys` frame is owed (a first mint, a rotation, a restore): `IdentityKeyStore.pqPublishOwed`. */
    fun pqPublishOwed(): Boolean = keyStore.pqPublishOwed()

    /** The version the next `pqkeys` frame carries: `max(now, last published + 1)`. */
    fun nextPqKeysVersion(now: Long): Long = keyStore.nextPqKeysVersion(now)

    /** Records our own published `pqkeys` frame (and drops its spool wrapper). */
    fun recordPublishedPqKeys(published: PublishedPqKeys) = keyStore.recordPublishedPqKeys(published)

    /** Whether the recorded `pqkeys` frame still owes its one flood (revision 9). */
    fun pqFloodOwed(): Boolean = keyStore.pqFloodOwed()

    /** The recorded `pqkeys` frame at [version] went out on the flood. */
    fun markPqKeysFlooded(version: Long) = keyStore.markPqKeysFlooded(version)

    /** What this identity last published as its `pqkeys` frame, or null before its first. */
    fun lastPublishedPqKeys(): PublishedPqKeys? = keyStore.lastPublishedPqKeys()

    /** This identity's ML-DSA-87 public key, derived from the Ed25519 seed. */
    fun pqIdentityPublicKey(): ByteArray = keyStore.pqIdentityPublicKey()

    /** This identity's ML-DSA-87 signature over [message] (hedged). */
    fun pqSign(message: ByteArray): ByteArray = keyStore.pqSign(message)

    /** The spool wrapper of the current `pqkeys` frame, or null before its first wrap (the spool's to make). */
    fun pqSpoolWrapper(): PqSpoolWrapper? = keyStore.pqSpoolWrapper()

    /** Keeps [wrapper] as the one spool wrapper, before the spool pushes it. */
    fun recordPqSpoolWrapper(wrapper: PqSpoolWrapper) = keyStore.recordPqSpoolWrapper(wrapper)
}
