package app.getknit.knit.mesh.crypto

import app.getknit.knit.identity.NodeId
import com.google.crypto.tink.subtle.Hkdf
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The per-connection crypto of a group call's lane (experimental, ADR 2026-12.fc65, the design pass's R2): what the lane's
 * I/O layer calls once a member's TCP connection reaches the host over the call's Wi-Fi Direct group. The lane secret is
 * the [app.getknit.knit.mesh.protocol.GroupLaneInvite]'s `k`, which only members in the session open ([GroupLaneSeal]).
 *
 * The connection, in order:
 *  1. The member writes a fresh [NONCE_BYTES]-byte nonce, the host writes its own.
 *  2. Both derive one AES-256-GCM key per direction ([keys]): `HKDF(laneSecret, salt = hostNonce ‖ memberNonce,
 *     info = "knit/gcall/v1/lane/h2m" | "…/m2h")`, so two connections under one secret never share a key, nor the two
 *     directions of one.
 *  3. Every frame after is sealed by a [Sealer] and opened by an [Opener]: its nonce is the frame's index in its direction
 *     (zero-padded big-endian, as `call/CallLane`'s), its AAD the session id. A frame replayed, dropped, moved or sent the
 *     other way fails its tag, and the opener refuses everything after the first failure: the connection is over.
 *  4. The member's first sealed frame is a HELLO: its identity's signature over [helloTranscript], which the host verifies
 *     against the pinned bundle of a member in the call ([verify]); the host answers with a WELCOME signed over
 *     [welcomeTranscript]. Both bind the session, the host's talk key id the lane secret came under, both node ids and both
 *     nonces, each under its own label, so a HELLO is never a WELCOME, a proof never moves to another connection, session,
 *     key or pair, and one member can never pass as another — knowing the secret is not enough.
 *
 * Domain-separated from `call/CallLane`'s `knit/call/v1/…` labels, which do not move. Pure (Tink's HKDF, the JDK's AES-GCM,
 * an injected signer), no Android, JVM-tested in `GroupLaneCryptoTest`, its derivations pinned in `vectors/wire-v1.json`.
 * Never a key in a log line or a `toString`.
 */
object GroupLaneCrypto {
    /** Each side's handshake nonce. */
    const val NONCE_BYTES = 16

    /** The lane secret's and each direction key's bytes. */
    const val KEY_BYTES = 32

    const val H2M_LABEL = "knit/gcall/v1/lane/h2m"
    const val M2H_LABEL = "knit/gcall/v1/lane/m2h"
    const val HELLO_LABEL = "knit/gcall/v1/lane-hello"
    const val WELCOME_LABEL = "knit/gcall/v1/lane-welcome"

    /** A sealed frame's tag. */
    const val TAG_BYTES = 16

    private const val HKDF_MAC = "HMACSHA256"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = TAG_BYTES * 8
    private const val GCM_NONCE_BYTES = 12
    private const val COUNTER_BYTES = 8
    private const val BYTE_BITS = 8
    private const val BYTE = 0xFF
    private const val KID_BYTES = 4
    private const val MAX_FIELD = 0xFFFF

    /** One connection's two direction keys; [wipe] once the connection ends. [toString] shows neither. */
    class Keys(
        val h2m: ByteArray,
        val m2h: ByteArray,
    ) {
        fun wipe() {
            h2m.fill(0)
            m2h.fill(0)
        }

        override fun toString(): String = "GroupLaneCrypto.Keys"
    }

    /**
     * The direction keys of one connection under [laneSecret], salted by the host's nonce then the member's; throws
     * [IllegalArgumentException] for a secret or a nonce of the wrong size (the I/O layer reads both at fixed length).
     */
    fun keys(
        laneSecret: ByteArray,
        hostNonce: ByteArray,
        memberNonce: ByteArray,
    ): Keys {
        require(laneSecret.size == KEY_BYTES) { "lane secret must be $KEY_BYTES bytes" }
        require(hostNonce.size == NONCE_BYTES && memberNonce.size == NONCE_BYTES) { "lane nonces must be $NONCE_BYTES bytes" }
        val salt = hostNonce + memberNonce
        return Keys(
            h2m = Hkdf.computeHkdf(HKDF_MAC, laneSecret, salt, H2M_LABEL.toByteArray(Charsets.US_ASCII), KEY_BYTES),
            m2h = Hkdf.computeHkdf(HKDF_MAC, laneSecret, salt, M2H_LABEL.toByteArray(Charsets.US_ASCII), KEY_BYTES),
        )
    }

    /** The host's sealer and opener for [keys] in session [sid]: it sends host to member and reads member to host. */
    fun host(
        keys: Keys,
        sid: String,
    ): Pair<Sealer, Opener> = Sealer(keys.h2m, sid) to Opener(keys.m2h, sid)

    /** The member's sealer and opener for [keys] in session [sid]. */
    fun member(
        keys: Keys,
        sid: String,
    ): Pair<Sealer, Opener> = Sealer(keys.m2h, sid) to Opener(keys.h2m, sid)

    /**
     * One direction's sending half: the [n]th frame sealed under nonce n, AAD the session id. A copy of the key, so the
     * caller may wipe [Keys]; [wipe] once the connection ends. Thread-safe.
     */
    class Sealer(
        key: ByteArray,
        sid: String,
    ) {
        private val key = key.copyOf()
        private val aad = sid.toByteArray(Charsets.UTF_8)
        private var n = 0L

        /** [plain] sealed as the next frame, `ct ‖ tag`; throws [IllegalStateException] once wiped or out of counters. */
        @Synchronized
        fun seal(plain: ByteArray): ByteArray {
            check(n >= 0) { "lane sealer spent" }
            return cipher(Cipher.ENCRYPT_MODE, key, n++, aad).doFinal(plain)
        }

        @Synchronized
        fun wipe() {
            key.fill(0)
            n = -1
        }

        override fun toString(): String = "GroupLaneCrypto.Sealer"
    }

    /**
     * One direction's reading half: the [n]th frame opened under nonce n. Null for a frame that fails its tag — tampered,
     * replayed, dropped from or moved within the stream, or the other direction's — and for every frame after it, so a
     * caller that misses the null still reads nothing more. Thread-safe.
     */
    class Opener(
        key: ByteArray,
        sid: String,
    ) {
        private val key = key.copyOf()
        private val aad = sid.toByteArray(Charsets.UTF_8)
        private var n = 0L

        /** The next frame's plaintext, or null when it fails or the opener is spent. */
        @Synchronized
        fun open(sealed: ByteArray): ByteArray? {
            if (n < 0 || sealed.size < TAG_BYTES) return spend()
            return try {
                cipher(Cipher.DECRYPT_MODE, key, n++, aad).doFinal(sealed)
            } catch (_: GeneralSecurityException) {
                spend()
            }
        }

        @Synchronized
        fun wipe() {
            spend()
        }

        private fun spend(): ByteArray? {
            key.fill(0)
            n = -1
            return null
        }

        override fun toString(): String = "GroupLaneCrypto.Opener"
    }

    /**
     * What member [memberId] signs as its HELLO on a connection to host [hostId] in session [sid], under the host's talk key
     * [kid] whose invite carried the lane secret, with the connection's nonces ([transcript]).
     */
    @Suppress("LongParameterList") // every fact the proof binds
    fun helloTranscript(
        sid: String,
        kid: Int,
        hostId: String,
        memberId: String,
        hostNonce: ByteArray,
        memberNonce: ByteArray,
    ): ByteArray = transcript(HELLO_LABEL, sid, kid, hostId, memberId, hostNonce, memberNonce)

    /** What host [hostId] signs as its WELCOME to [memberId]: [helloTranscript]'s facts under the welcome's own label. */
    @Suppress("LongParameterList") // every fact the proof binds
    fun welcomeTranscript(
        sid: String,
        kid: Int,
        hostId: String,
        memberId: String,
        hostNonce: ByteArray,
        memberNonce: ByteArray,
    ): ByteArray = transcript(WELCOME_LABEL, sid, kid, hostId, memberId, hostNonce, memberNonce)

    /** [transcript] signed by this phone's identity through [signer] (`MessageCrypto.signRaw`). */
    fun sign(
        transcript: ByteArray,
        signer: (ByteArray) -> ByteArray,
    ): ByteArray = signer(transcript)

    /**
     * Whether [sig] over [transcript] is [expectedId]'s: [bundle] is the key this phone pinned for that id, it derives
     * that id ([NodeId.fromPublicKeyBundle]), and the signature verifies under it — the checks `InboundPipeline`'s
     * one-hop verify makes. False for a null bundle (nobody pinned), and on any failure; never throws.
     */
    fun verify(
        transcript: ByteArray,
        sig: ByteArray,
        bundle: PublicKeyBundle?,
        expectedId: String,
    ): Boolean =
        bundle != null &&
            runCatching { NodeId.fromPublicKeyBundle(bundle.encoded) == expectedId }.getOrDefault(false) &&
            MessageCrypto.verify(bundle, sig, transcript)

    /**
     * `label ‖ 0x00 ‖ lp(sid) ‖ kid (4 bytes, big-endian) ‖ lp(hostId) ‖ lp(memberId) ‖ hostNonce ‖ memberNonce`, where
     * `lp` is a 2-byte big-endian length then the UTF-8 bytes: every field has its own length, so no two fact sets read
     * the same. Throws [IllegalArgumentException] for a nonce of the wrong size or a field past 64 KiB.
     */
    @Suppress("LongParameterList") // every fact the proof binds
    private fun transcript(
        label: String,
        sid: String,
        kid: Int,
        hostId: String,
        memberId: String,
        hostNonce: ByteArray,
        memberNonce: ByteArray,
    ): ByteArray {
        require(hostNonce.size == NONCE_BYTES && memberNonce.size == NONCE_BYTES) { "lane nonces must be $NONCE_BYTES bytes" }
        val out = ByteArrayOutputStream()
        out.write(label.toByteArray(Charsets.US_ASCII))
        out.write(0)
        writeField(out, sid)
        for (i in KID_BYTES - 1 downTo 0) out.write((kid ushr (i * BYTE_BITS)) and BYTE)
        writeField(out, hostId)
        writeField(out, memberId)
        out.write(hostNonce)
        out.write(memberNonce)
        return out.toByteArray()
    }

    private fun writeField(
        out: ByteArrayOutputStream,
        value: String,
    ) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_FIELD) { "transcript field too long" }
        out.write((bytes.size ushr BYTE_BITS) and BYTE)
        out.write(bytes.size and BYTE)
        out.write(bytes)
    }

    private fun cipher(
        mode: Int,
        key: ByteArray,
        index: Long,
        aad: ByteArray,
    ): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce(index)))
            updateAAD(aad)
        }

    /** Zero-padded big-endian frame index: unique per frame under a key unique per direction and connection. */
    private fun nonce(index: Long): ByteArray =
        ByteArray(GCM_NONCE_BYTES).also { out ->
            for (i in 0 until COUNTER_BYTES) out[GCM_NONCE_BYTES - 1 - i] = (index ushr (BYTE_BITS * i)).toByte()
        }
}
