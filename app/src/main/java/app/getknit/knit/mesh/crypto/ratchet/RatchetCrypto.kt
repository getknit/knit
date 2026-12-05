package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.mesh.crypto.AesGcm
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519
import java.security.GeneralSecurityException
import java.security.MessageDigest

/**
 * The primitive layer of the DM epoch-rekey ratchet (crypto scheme v2 — see
 * docs/FORWARD_SECRECY_RATCHET.md): X3DH-style session bootstrap, per-epoch key derivation, and the
 * forward-only message-key chain. Pure byte-array functions over Tink's subtle X25519/HKDF (present
 * since minSdk 29 can't use platform XDH), so everything here runs unchanged under JVM unit tests and
 * doubles as the normative reference for a non-Tink (iOS CryptoKit) implementation.
 *
 * Domain separation: every derivation is labeled under `knit/dm/v2/...` — plus the two `knit/dm/v3/...`
 * labels the v3 scheme adds on top of the unchanged v2 chain (ADR 059), and the `knit/dm/v4/...` and
 * `knit/pq/v1/pqkeys` labels of the post-quantum init and its keys (ADR 2026-11.d97g) — disjoint from RFC 9180's HPKE
 * labels, so reusing the X25519 identity key for both HPKE (v1) and X3DH (v2) cannot cross-derive.
 *
 * All functions are deterministic except the keypair helpers; none of them touch Android, IO, or state.
 */
@Suppress("TooManyFunctions") // the primitive layer: one function per derivation; v3 added two, v4 six
object RatchetCrypto {
    const val KEY_BYTES = 32

    /** HKDF output: first 32 bytes key the epoch's message chain, second 32 feed the export API. */
    const val EPOCH_SECRET_BYTES = 64

    private const val MAC = "HMACSHA256"
    private const val BYTE_MASK = 0xFFL
    private val ZERO_SALT = ByteArray(KEY_BYTES)

    /** A fixed, public X25519 scalar for [acceptsPublicKey]'s probe; nothing derived from it is ever used. */
    private val PROBE_PRIV = ByteArray(KEY_BYTES) { 0x5A }

    private val LABEL_X3DH = "knit/dm/v2/x3dh".toByteArray()
    private val LABEL_EPOCH = "knit/dm/v2/epoch".toByteArray()
    private val LABEL_MSG_KEY = "knit/dm/v2/mk".toByteArray()
    private val LABEL_CHAIN_KEY = "knit/dm/v2/ck".toByteArray()
    private val LABEL_SPK = "knit/dm/v2/spk".toByteArray()
    private val LABEL_EXPORT_ROOT = "knit/dm/v2/export/root".toByteArray()
    private val LABEL_EXPORT_EPOCH = "knit/dm/v2/export/epoch".toByteArray()
    private val LABEL_ROOT_TAG = "knit/dm/v2/root-tag".toByteArray()
    private val LABEL_NONCE_V3 = "knit/dm/v3/nonce".toByteArray()
    private val LABEL_HEADER_V3 = "knit/dm/v3/hdr".toByteArray()
    private val LABEL_PQXDH = "knit/dm/v4/pqxdh".toByteArray()
    private val LABEL_HEADER_V4 = "knit/dm/v4/hdr".toByteArray()
    private val LABEL_NONCE_V4 = "knit/dm/v4/nonce".toByteArray()
    private val LABEL_PQSPK = "knit/dm/v4/pqspk".toByteArray()
    private val LABEL_PQKEYS = "knit/pq/v1/pqkeys".toByteArray()

    /** The node id's width in `pqkeysSigningBytes`: 26 ASCII characters (`NodeId.LENGTH`). */
    private const val NODE_ID_BYTES = 26

    /** The KEM pieces' widths, as `PqCrypto` names them; repeated so this layer stays a byte-layout reference. */
    private const val KEM_EK_BYTES = 1568
    private const val KEM_SS_BYTES = 32
    private const val ASCII_LIMIT = 0x80

    /** An X25519 keypair as raw RFC 7748 bytes (the only key shape the v2 wire ever carries). */
    class KeyPair(
        val priv: ByteArray,
        val pub: ByteArray,
    )

    fun generateKeyPair(): KeyPair {
        val priv = X25519.generatePrivateKey()
        return KeyPair(priv, X25519.publicFromPrivate(priv))
    }

    /** Recomputes the public half of a stored raw X25519 private key (prekeys persist priv-only). */
    fun publicFromPrivate(priv: ByteArray): ByteArray = X25519.publicFromPrivate(priv)

    /**
     * Raw X25519 shared secret; throws Tink's `InvalidKeyException` (a `GeneralSecurityException`) on a public key
     * it refuses — a low-order point, or the wrong length. On the open side a refused epoch key (`ek`) is a bad
     * header, while a refused init ephemeral or peer identity key throws out of the X3DH response and the pipeline
     * drops the frame as undecryptable; the seal side (`RatchetSessions`) treats it as "cannot seal", because a peer
     * can sign such a point as its prekey (#172).
     */
    fun dh(
        priv: ByteArray,
        pub: ByteArray,
    ): ByteArray = X25519.computeSharedSecret(priv, pub)

    /**
     * Whether X25519 takes [pub] as a peer's public key at all — the same check every [dh] against it runs, done
     * once with a fixed throwaway scalar. Tink refuses by the public key alone (its banned low-order points and
     * the length), so the scalar is irrelevant; asking Tink rather than listing the points keeps the two from
     * drifting. A prekey that fails is never pinned (#172).
     */
    fun acceptsPublicKey(pub: ByteArray): Boolean =
        try {
            dh(PROBE_PRIV, pub)
            true
        } catch (_: GeneralSecurityException) {
            false
        }

    /**
     * Initiator side of the session bootstrap: three DHs against the responder's identity and signed
     * prekey. DH1 binds our identity, DH2 binds theirs, DH3 (ephemeral-prekey) is the forward-secrecy
     * core — no long-term-only pair can reconstruct the root once [ekPriv] and the prekey retire.
     */
    fun x3dhInitiate(
        ikPriv: ByteArray,
        ekPriv: ByteArray,
        peerIkPub: ByteArray,
        peerSpkPub: ByteArray,
    ): ByteArray =
        x3dhRoot(
            dh1 = dh(ikPriv, peerSpkPub),
            dh2 = dh(ekPriv, peerIkPub),
            dh3 = dh(ekPriv, peerSpkPub),
        )

    /** Responder mirror of [x3dhInitiate]; both sides derive the identical session root. */
    fun x3dhRespond(
        ikPriv: ByteArray,
        spkPriv: ByteArray,
        peerIkPub: ByteArray,
        peerEkPub: ByteArray,
    ): ByteArray =
        x3dhRoot(
            dh1 = dh(spkPriv, peerIkPub),
            dh2 = dh(ikPriv, peerEkPub),
            dh3 = dh(spkPriv, peerEkPub),
        )

    private fun x3dhRoot(
        dh1: ByteArray,
        dh2: ByteArray,
        dh3: ByteArray,
    ): ByteArray {
        // The 0xFF prefix pads the ikm the way X3DH does, keeping the first HKDF block distinct from
        // any raw-DH-only construction.
        val ikm = ByteArray(KEY_BYTES) { 0xFF.toByte() } + dh1 + dh2 + dh3
        return Hkdf.computeHkdf(MAC, ikm, ZERO_SALT, LABEL_X3DH, KEY_BYTES)
    }

    /**
     * Initiator side of the post-quantum session bootstrap (PQXDH, crypto scheme v4, the pqxdh contract §6): the same
     * three DHs as [x3dhInitiate], plus [ssKem], the secret of our ML-KEM-1024 encapsulation to the responder's KEM
     * prekey, under the v4 label. The root is `HKDF(ikm = 0xFF*32 ‖ DH1 ‖ DH2 ‖ DH3 ‖ ss_kem, salt = 0*32,
     * info = "knit/dm/v4/pqxdh", L = 32)`; everything derived from it keeps its v2 formula and label. Neither the KEM
     * key nor `kct` enters the KDF (contract §11): the AAD of every frame carrying the init binds them
     * ([headerBindingBytesV4]). This function and [x3dhRespondPq] (through their one private helper) are the only places
     * the v4 root's ikm and info are assembled, so a revision of that rule is a change here and nowhere else.
     */
    fun x3dhInitiatePq(
        ikPriv: ByteArray,
        ekPriv: ByteArray,
        peerIkPub: ByteArray,
        peerSpkPub: ByteArray,
        ssKem: ByteArray,
    ): ByteArray {
        require(ssKem.size == KEM_SS_BYTES) { "an ML-KEM shared secret is $KEM_SS_BYTES bytes" }
        return pqxdhRoot(listOf(dh(ikPriv, peerSpkPub), dh(ekPriv, peerIkPub), dh(ekPriv, peerSpkPub)), ssKem)
    }

    /**
     * Responder mirror of [x3dhInitiatePq]: [ssKem] is the decapsulation of the init's `kct` under the KEM prekey its
     * `kpkid` names. A corrupt `kct` decapsulates to another secret (implicit rejection), so the root differs and the
     * frame fails its AEAD like any `AEAD_FAIL`.
     */
    fun x3dhRespondPq(
        ikPriv: ByteArray,
        spkPriv: ByteArray,
        peerIkPub: ByteArray,
        peerEkPub: ByteArray,
        ssKem: ByteArray,
    ): ByteArray {
        require(ssKem.size == KEM_SS_BYTES) { "an ML-KEM shared secret is $KEM_SS_BYTES bytes" }
        return pqxdhRoot(listOf(dh(spkPriv, peerIkPub), dh(ikPriv, peerEkPub), dh(spkPriv, peerEkPub)), ssKem)
    }

    /**
     * The v4 root from DH1..DH3 in order and the KEM secret, under X3DH's 0xFF*32 ikm prefix (see [x3dhRoot]). Only
     * [x3dhInitiatePq] and [x3dhRespondPq] call it. The DH values and the assembled ikm are zeroed here; [ssKem] is the
     * caller's to zero, since a vector replay feeds the same one to both sides.
     */
    private fun pqxdhRoot(
        dhs: List<ByteArray>,
        ssKem: ByteArray,
    ): ByteArray {
        // Written in place, so no partial copy of the ikm is left behind unzeroed.
        val ikm = ByteArray(KEY_BYTES + dhs.sumOf { it.size } + ssKem.size)
        ikm.fill(0xFF.toByte(), 0, KEY_BYTES)
        var at = KEY_BYTES
        (dhs + listOf(ssKem)).forEach { part ->
            part.copyInto(ikm, at)
            at += part.size
        }
        return try {
            Hkdf.computeHkdf(MAC, ikm, ZERO_SALT, LABEL_PQXDH, KEY_BYTES)
        } finally {
            dhs.forEach { it.fill(0) }
            ikm.fill(0)
        }
    }

    /** The two halves of a derived epoch secret. */
    class EpochKeys(
        val chainKey: ByteArray,
        val export: ByteArray,
    )

    /**
     * Derives one direction's epoch secret. [sessionRoot] salts the HKDF (static per session — a
     * deliberate non-chain: custody holes are permanent, so epochs must derive independently), and the
     * info binds direction + both epoch counters so no two epochs of a session can collide even if a
     * DH result repeated. [senderIsInitiator] is the epoch sender's role in the *session*, not who is
     * calling this function — both sides pass the same value for the same epoch.
     */
    fun deriveEpoch(
        sessionRoot: ByteArray,
        dhShared: ByteArray,
        senderIsInitiator: Boolean,
        senderEpoch: Int,
        baseEpoch: Int,
    ): EpochKeys {
        val info =
            LABEL_EPOCH +
                byteArrayOf(if (senderIsInitiator) 'i'.code.toByte() else 'r'.code.toByte()) +
                u32be(senderEpoch) + u32be(baseEpoch)
        val okm = Hkdf.computeHkdf(MAC, dhShared, sessionRoot, info, EPOCH_SECRET_BYTES)
        return EpochKeys(chainKey = okm.copyOfRange(0, KEY_BYTES), export = okm.copyOfRange(KEY_BYTES, EPOCH_SECRET_BYTES))
    }

    /** The AES-256-GCM key for chain index `n`, given `chainKey_n`. Single-use; deleted after decrypt. */
    fun messageKey(chainKey: ByteArray): ByteArray = Hkdf.computeHkdf(MAC, chainKey, ZERO_SALT, LABEL_MSG_KEY, KEY_BYTES)

    /** Advances the forward-only chain: `chainKey_{n+1}` from `chainKey_n` (one-way; enables delete-as-you-go). */
    fun nextChainKey(chainKey: ByteArray): ByteArray = Hkdf.computeHkdf(MAC, chainKey, ZERO_SALT, LABEL_CHAIN_KEY, KEY_BYTES)

    /**
     * The v3 AES-GCM nonce for one message (crypto scheme v3, ADR 059): derived, never carried. Derived from
     * the **message key** rather than the chain key so a stored skipped key — which is all
     * `ratchet_skipped_keys` keeps — can still open its frame, and so each root candidate / ladder rung
     * derives its own. [aad] is mixed in so that a send-chain rollback (a restored database re-sealing a
     * different plaintext under the same chain index) still gets a distinct nonce from the fresh frame id
     * the AAD carries — the same (key, nonce) posture v2's random IV had. Uniqueness under one key
     * otherwise follows from the key itself being single-use.
     */
    fun messageNonce(
        msgKey: ByteArray,
        aad: ByteArray,
    ): ByteArray = Hkdf.computeHkdf(MAC, msgKey, ZERO_SALT, LABEL_NONCE_V3 + aad, AesGcm.IV_BYTES)

    /**
     * The bytes a v3 frame binds its ratchet header with, appended to the caller's AAD. The v2 header needed
     * no integrity mechanism of its own because the frame's Ed25519 signature covered it; the v3 unsigned
     * point-to-point tick has no signature, and `flags` (bit 0 = a reset request) and `init.at` (the
     * session-establishment clock) are the two header fields the derived key does not already bind — so the
     * AEAD binds the whole header explicitly. An explicit layout, not the CBOR bytes, so it never depends on
     * an encoder reproducing them canonically.
     */
    fun headerBindingBytes(header: RatchetEngine.FrameHeader): ByteArray {
        val init = header.init
        val initBytes =
            if (init == null) byteArrayOf(0) else byteArrayOf(1) + init.eph + u32be(init.pkid) + u64be(init.at)
        return LABEL_HEADER_V3 + u32be(header.se) + header.ek + u32be(header.pe) + u32be(header.n) +
            byteArrayOf(header.flags.toByte()) + initBytes
    }

    /**
     * The v4 AES-GCM nonce (the pqxdh contract §6): v3's derivation under its own label, `HKDF(ikm = msgKey,
     * salt = 0*32, info = "knit/dm/v4/nonce" ‖ boundAad, L = 12)`, where [boundAad] is the frame's AAD with
     * [headerBindingBytesV4] appended, as v3 builds it.
     */
    fun messageNonceV4(
        msgKey: ByteArray,
        boundAad: ByteArray,
    ): ByteArray = Hkdf.computeHkdf(MAC, msgKey, ZERO_SALT, LABEL_NONCE_V4 + boundAad, AesGcm.IV_BYTES)

    /**
     * The 140 bytes a v4 frame binds its header with, in place of [headerBindingBytes] (the pqxdh contract §6):
     * `"knit/dm/v4/hdr" ‖ u32be(se) ‖ ek ‖ u32be(pe) ‖ u32be(n) ‖ u8(flags) ‖ 0x01 ‖ eph ‖ u32be(pkid) ‖ u64be(at) ‖
     * u32be(kpkid) ‖ SHA-256(kct)`. A v4 frame always carries its init, so there is no "no init" form, and [header]
     * must carry one with its post-quantum half. `kpkid` and the hash of `kct` are bound because neither enters the
     * root's KDF: a frame whose `kct` or `kpkid` was swapped fails the AEAD even where the swap would decapsulate.
     */
    fun headerBindingBytesV4(header: RatchetEngine.FrameHeader): ByteArray {
        val init = requireNotNull(header.init) { "a v4 header carries its init" }
        val pq = requireNotNull(init.pq) { "a v4 init carries its post-quantum half" }
        return LABEL_HEADER_V4 + u32be(header.se) + header.ek + u32be(header.pe) + u32be(header.n) +
            byteArrayOf(header.flags.toByte(), 1) + init.eph + u32be(init.pkid) + u64be(init.at) +
            u32be(pq.kpkid) + MessageDigest.getInstance("SHA-256").digest(pq.kct)
    }

    /**
     * The bytes a KEM prekey's detached Ed25519 signature covers (`PqPrekey.sig`): `"knit/dm/v4/pqspk" ‖ u32be(id) ‖
     * pub`. Its own label, so an X25519 prekey's signature ([spkSigningBytes]) can never stand for a KEM prekey's.
     */
    fun pqspkSigningBytes(
        id: Int,
        pub: ByteArray,
    ): ByteArray = LABEL_PQSPK + u32be(id) + pub

    /**
     * The 1,687 bytes a `pqkeys` frame's ML-DSA-87 signature covers (`PqIdentity.sig`, the pqxdh contract §4):
     * `"knit/pq/v1/pqkeys" ‖ nodeId ‖ sigPub ‖ hpkePub ‖ u64be(version) ‖ u32be(kemId) ‖ kemPub`. The node id and the
     * classical bundle's raw keys ([sigPub] Ed25519, [hpkePub] X25519, `PublicKeyBundle.sigPublicKey` /
     * `dhPublicKey`) bind the ML-DSA key to the identity it endorses; a receiver rebuilds them from its own pin, never
     * from the frame. Every width is fixed, so a wrong one is a caller's bug and throws.
     */
    @Suppress("LongParameterList") // the signed bytes' six fields, one argument each
    fun pqkeysSigningBytes(
        nodeId: String,
        sigPub: ByteArray,
        hpkePub: ByteArray,
        version: Long,
        kemId: Int,
        kemPub: ByteArray,
    ): ByteArray {
        val id = nodeId.toByteArray(Charsets.US_ASCII)
        require(nodeId.length == NODE_ID_BYTES && nodeId.all { it.code < ASCII_LIMIT }) { "a node id is $NODE_ID_BYTES ASCII bytes" }
        require(sigPub.size == KEY_BYTES && hpkePub.size == KEY_BYTES) { "the bundle's raw keys are $KEY_BYTES bytes each" }
        require(kemPub.size == KEM_EK_BYTES) { "an ML-KEM-1024 encapsulation key is $KEM_EK_BYTES bytes" }
        return LABEL_PQKEYS + id + sigPub + hpkePub + u64be(version) + u32be(kemId) + kemPub
    }

    /**
     * The bytes a signed prekey's detached Ed25519 signature covers. Detached (rather than leaning on
     * the profile frame signature alone) so a prekey stored apart from its frame stays re-verifiable.
     */
    fun spkSigningBytes(
        id: Int,
        pub: ByteArray,
    ): ByteArray = LABEL_SPK + u32be(id) + pub

    /**
     * Stable per-session export secret (the spool-plane `pairwiseRoot`); both sides derive the same
     * value. Consumed by `ScopeCrypto` for DM scope derivation (docs/SPOOL_PROTOCOL.md §3).
     */
    fun exportRoot(sessionRoot: ByteArray): ByteArray = Hkdf.computeHkdf(MAC, sessionRoot, ZERO_SALT, LABEL_EXPORT_ROOT, KEY_BYTES)

    /**
     * Per-epoch export secret — reserved for an epoch-keyed outer seal (`sealv = 2`, extension
     * register of docs/SPOOL_PROTOCOL.md); the v1 seal is scope-static, so this stays API-only.
     */
    fun exportEpochSeal(epochExport: ByteArray): ByteArray = Hkdf.computeHkdf(MAC, epochExport, ZERO_SALT, LABEL_EXPORT_EPOCH, KEY_BYTES)

    /**
     * Names the session root a stored receive chain or skipped key was derived under (#135, ADR 2026-10.gcrd).
     * A reset restarts the resetter's epoch numbering, so `(peer, epoch)` alone lets a chain drained under a kept
     * `prevRoot` decide a new-era frame of the same number; the tag keeps each root's rows apart. One-way, so a
     * row never holds the root it came from and a superseded root still vanishes with its drain window. Local
     * storage only: never on the wire, not part of the reference a port implements.
     */
    fun rootTag(sessionRoot: ByteArray): Long =
        Hkdf.computeHkdf(MAC, sessionRoot, ZERO_SALT, LABEL_ROOT_TAG, Long.SIZE_BYTES).fold(0L) { acc, b ->
            (acc shl Byte.SIZE_BITS) or (b.toLong() and BYTE_MASK)
        }

    @Suppress("MagicNumber") // big-endian byte-lane shifts; naming 24/16/8 would only obscure them
    private fun u32be(value: Int): ByteArray =
        byteArrayOf(
            (value ushr 24).toByte(),
            (value ushr 16).toByte(),
            (value ushr 8).toByte(),
            value.toByte(),
        )

    @Suppress("MagicNumber") // as above, eight lanes
    private fun u64be(value: Long): ByteArray = ByteArray(Long.SIZE_BYTES) { i -> (value ushr (56 - 8 * i)).toByte() }
}
