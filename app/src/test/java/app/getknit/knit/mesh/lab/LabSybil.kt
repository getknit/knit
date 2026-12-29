package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.GroupLeaveContent
import app.getknit.knit.mesh.protocol.KeyReqContent
import app.getknit.knit.mesh.protocol.PqIdentity
import app.getknit.knit.mesh.protocol.PqKeysContent
import app.getknit.knit.mesh.protocol.PqPrekey
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.PrekeyInfo
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.ReactionContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.VectorParty
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import com.google.crypto.tink.subtle.X25519
import kotlin.random.Random

/**
 * An identity a modified client mints for free (the malicious-fork review): fresh keys from [seed], so a self-certifying
 * [profile] every node pins like any other, and frames it signs itself. Nothing stands behind it, no stack answers for
 * it: a [LabNode] floods what it signs ([LabNode.flood]), as a fork's radio would. Its frames are sealed DMs ([sealedNoise])
 * to [nodeId]s that do not exist either, so no honest node opens one; they reach custody and nothing else.
 */
class LabSybil(
    seed: Int,
    private val name: String,
) {
    private val party = Random(seed).let { VectorParty(it.nextBytes(KEY_BYTES), it.nextBytes(KEY_BYTES)) }

    val nodeId: String = party.nodeId

    /**
     * The profile that pins this identity everywhere, published at [at]; no prekey, so nobody seals to it. With
     * [signedBytes], its status is padded so the frame's `signed` is exactly that long (the profile cap, #234).
     */
    fun profile(
        at: Long,
        signedBytes: Int? = null,
    ): WireEnvelope {
        fun frame(pad: Int) =
            RelayEnvelope(
                type = FrameType.PROFILE,
                id = FrameId.profileId(nodeId, at),
                senderId = nodeId,
                sentAt = at,
                payload =
                    WireCodec.encodePayload(
                        ProfileContent(
                            name = name,
                            status = "x".repeat(pad),
                            pubKey = party.bundle.encoded,
                            protoVersion = Protocol.VERSION,
                            version = at,
                        ),
                    ),
            )
        if (signedBytes == null) return signed(frame(0))
        // A text string's length prefix grows at 24 and 256, so a step can overshoot by its width: walk back to the size.
        var pad = maxOf(0, signedBytes - WireCodec.encodeEnvelope(frame(0)).size)
        while (pad > 0 && WireCodec.encodeEnvelope(frame(pad)).size > signedBytes) pad--
        val env = frame(pad)
        check(WireCodec.encodeEnvelope(env).size == signedBytes) { "no status length makes a $signedBytes-byte profile" }
        return signed(env)
    }

    /**
     * A DM to [to] stamped [sentAt], which the fork picks: a custodial frame every carrier holds for a day. With
     * [signedBytes], its noise is sized so the frame's `signed` is exactly that long (custody's byte cap, #227). With
     * [id], it squats another author's frame id, read off the air or a carried envelope (#301).
     */
    fun dm(
        to: String,
        sentAt: Long,
        signedBytes: Int? = null,
        id: String = FrameId.new(),
    ): WireEnvelope {
        fun frame(ct: Int) =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = nodeId,
                sentAt = sentAt,
                recipientId = to,
                payload = WireCodec.encodePayload(ChatContent(enc = sealedNoise(Random(sentAt), ct))),
            )
        if (signedBytes == null) return signed(frame(KEY_BYTES))
        // A byte string's length prefix grows at 24 and 256, so a step can overshoot by its width: walk back to the size.
        var ct = maxOf(0, signedBytes - WireCodec.encodeEnvelope(frame(0)).size)
        while (ct > 0 && WireCodec.encodeEnvelope(frame(ct)).size > signedBytes) ct--
        val env = frame(ct)
        check(WireCodec.encodeEnvelope(env).size == signedBytes) { "no noise length makes a $signedBytes-byte frame" }
        return signed(env)
    }

    /**
     * A ratchet-form DM to [to] stamped [sentAt] that opens under no session: a v2 header on an epoch of ours and no init.
     * Signed, so its addressee authenticates it and fails it as `RATCHET_NO_SESSION`, the drop that reopens its id there.
     * With [relay] false it is handed to the fork's neighbours and flooded no further, so custody never holds it.
     */
    fun ratchetDm(
        to: String,
        sentAt: Long,
        relay: Boolean = true,
    ): WireEnvelope {
        val random = Random(sentAt)
        val enc =
            EncEnvelope(
                v = EncEnvelope.VERSION_RATCHET,
                nonce = random.nextBytes(NONCE_BYTES),
                ct = random.nextBytes(KEY_BYTES + TAG_BYTES),
                keys = emptyList(),
                r = RatchetHeader(se = 1, ek = random.nextBytes(KEY_BYTES), pe = 1, n = 0),
            )
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = FrameId.new(),
                senderId = nodeId,
                sentAt = sentAt,
                recipientId = to,
                payload = WireCodec.encodePayload(ChatContent(enc = enc)),
            )
        val bytes = WireCodec.encodeEnvelope(env)
        return WireEnvelope(relay = relay, sig = party.sign(bytes), signed = bytes)
    }

    /**
     * A post sealed to nobody in [group] stamped [sentAt]: a fork names whatever roster and creator it likes, so the group
     * is made up, and only its id must derive from its roster for custody to carry it.
     */
    fun groupPost(
        group: GroupInfo,
        sentAt: Long,
    ): WireEnvelope =
        signed(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = FrameId.new(),
                senderId = nodeId,
                sentAt = sentAt,
                group = group,
                payload = WireCodec.encodePayload(ChatContent(enc = sealedNoise(Random(sentAt)))),
            ),
        )

    /** This identity's signed leave of [groupId] stamped [sentAt], as any member's own leave is. */
    fun groupLeave(
        groupId: String,
        sentAt: Long,
    ): WireEnvelope =
        signed(
            RelayEnvelope(
                type = FrameType.GROUP_LEAVE,
                id = FrameId.new(),
                senderId = nodeId,
                sentAt = sentAt,
                payload = WireCodec.encodePayload(GroupLeaveContent(groupId)),
            ),
        )

    /** A Nearby-room post of [body] stamped [sentAt]: cleartext, delivered to everyone who hears it, carried for six hours. */
    fun room(
        body: String,
        sentAt: Long,
    ): WireEnvelope =
        signed(
            RelayEnvelope(
                type = FrameType.CHAT,
                id = FrameId.new(),
                senderId = nodeId,
                sentAt = sentAt,
                payload = WireCodec.encodePayload(ChatContent(body = body)),
            ),
        )

    /**
     * A cleartext reaction of [emoji] on [messageId] stamped [sentAt]: the form a room reaction and an unsealable one
     * flood in, naming only an id, so anyone who saw the id on the air can send one.
     */
    fun reaction(
        messageId: String,
        emoji: String,
        sentAt: Long,
    ): WireEnvelope =
        signed(
            RelayEnvelope(
                type = FrameType.REACTION,
                id = FrameId.new(),
                senderId = nodeId,
                sentAt = sentAt,
                payload = WireCodec.encodePayload(ReactionContent(messageId, emoji)),
            ),
        )

    /**
     * A group walkie chunk (`gtalk`) stamped [sentAt] that opens under no key: a fresh id, a random kid and noise in
     * `GroupTalkSeal`'s layout, signed by this identity and marked for relay at ttl 1, as a fork's radio would flood one
     * to spend the walkie budget of every phone past an honest relay. Its signature verifies only where this identity is
     * pinned ([profile]).
     */
    fun groupTalk(sentAt: Long): WireEnvelope {
        val random = Random(sentAt xor FrameId.new().hashCode().toLong())
        val payload = byteArrayOf(1) + random.nextBytes(4) + byteArrayOf(0, 0) + random.nextBytes(KEY_BYTES)
        val env = RelayEnvelope(type = FrameType.GROUP_TALK, id = FrameId.new(), senderId = nodeId, sentAt = sentAt, payload = payload)
        val bytes = WireCodec.encodeEnvelope(env)
        return WireEnvelope(ttl = 1, sig = party.sign(bytes), signed = bytes)
    }

    // This identity's post-quantum keys (ADR 2026-11.d97g), from its own seed: an ML-DSA-87 seed and an ML-KEM-1024 one.
    private val pqRandom = Random(seed.toLong() xor PQ_SEED_SALT)
    private val xi = pqRandom.nextBytes(PqCrypto.MLDSA_SEED_BYTES)
    private val kemPub by lazy { PqCrypto.mlKemPublicKey(pqRandom.nextBytes(PqCrypto.MLKEM_SEED_BYTES)) }
    private val idkPub by lazy { PqCrypto.mlDsaPublicKey(xi) }

    /**
     * Its `pqkeys` frame at [version], stamped [sentAt], signed as a publisher signs one (the pqxdh contract §4): `kem.sig`
     * by its Ed25519 key, `idk.sig` by ML-DSA over the bytes built from its node id and bundle. With [badIdkSig] the
     * ML-DSA signature is noise of the right length, which only step 8's verify can refuse. Under a fresh canonical id.
     */
    fun pqKeys(
        version: Long,
        sentAt: Long = version,
        badIdkSig: Boolean = false,
    ): WireEnvelope {
        val signedBytes =
            RatchetCrypto.pqkeysSigningBytes(nodeId, party.bundle.sigPublicKey(), party.bundle.dhPublicKey(), version, 1, kemPub)
        val idkSig = if (badIdkSig) Random(version).nextBytes(PqCrypto.MLDSA_SIG_BYTES) else PqCrypto.mlDsaSign(xi, signedBytes)
        return signed(
            RelayEnvelope(
                type = FrameType.PQKEYS,
                id = FrameId.new(),
                senderId = nodeId,
                sentAt = sentAt,
                payload =
                    WireCodec.encodePayload(
                        PqKeysContent(
                            version = version,
                            kem = PqPrekey(1, kemPub, party.sign(RatchetCrypto.pqspkSigningBytes(1, kemPub))),
                            idk = PqIdentity(idkPub, idkSig),
                        ),
                    ),
            ),
        )
    }

    // An X25519 signed prekey from its own seed, for [ratchetProfile]: nobody ever opens what is sealed to it.
    private val spkPub by lazy { X25519.publicFromPrivate(Random(seed.toLong() xor SPK_SEED_SALT).nextBytes(KEY_BYTES)) }

    /**
     * A profile at [at] that a ratchet seal can reach: this build's capabilities with `CAP_PQ`, a signed X25519 prekey (id
     * 1) and `pqv` = [pqv], the version of the [pqKeys] frame it floods beside it. A node ready toward it ([pqKeys] pinned)
     * seals it a v4 init, as it would an honest peer, so a fork can spend that node's resets on itself; nothing it is sent
     * is ever opened. The plain [profile] carries no prekey, so nobody seals to it at all.
     */
    fun ratchetProfile(
        at: Long,
        pqv: Long,
    ): WireEnvelope =
        signed(
            RelayEnvelope(
                type = FrameType.PROFILE,
                id = FrameId.profileId(nodeId, at),
                senderId = nodeId,
                sentAt = at,
                payload =
                    WireCodec.encodePayload(
                        ProfileContent(
                            name = name,
                            status = "",
                            pubKey = party.bundle.encoded,
                            protoVersion = Protocol.VERSION,
                            capabilities = Protocol.LOCAL_CAPABILITIES or Protocol.CAP_PQ,
                            prekey = PrekeyInfo(1, spkPub, party.sign(RatchetCrypto.spkSigningBytes(1, spkPub))),
                            version = at,
                            pqv = pqv,
                        ),
                    ),
            ),
        )

    /** A `keyreq` asking for [pq] alone, signed by this identity, point to point (`relay = false`) as `KeyExchange` asks. */
    fun keyRequest(
        pq: List<PqWant>,
        sentAt: Long,
    ): WireEnvelope {
        val bytes =
            WireCodec.encodeEnvelope(
                RelayEnvelope(
                    type = FrameType.KEY_REQ,
                    id = FrameId.new(),
                    senderId = nodeId,
                    sentAt = sentAt,
                    payload = WireCodec.encodePayload(KeyReqContent(emptyList(), pq)),
                ),
            )
        return WireEnvelope(relay = false, sig = party.sign(bytes), signed = bytes)
    }

    private fun signed(env: RelayEnvelope): WireEnvelope {
        val bytes = WireCodec.encodeEnvelope(env)
        return WireEnvelope(sig = party.sign(bytes), signed = bytes)
    }

    companion object {
        private const val KEY_BYTES = 32

        /**
         * A sealed body nobody can open: [ctBytes] random bytes in a v1 envelope wrapped to no one. Custody carries a DM or
         * group frame only sealed (`InboundPipeline.canCarry`), and a fork pays nothing to fake the seal.
         */
        fun sealedNoise(
            random: Random,
            ctBytes: Int = KEY_BYTES,
        ): EncEnvelope = EncEnvelope(nonce = random.nextBytes(NONCE_BYTES), ct = random.nextBytes(ctBytes), keys = emptyList())

        private const val NONCE_BYTES = 12
        private const val PQ_SEED_SALT = 0x5051_4B45_5953L
        private const val SPK_SEED_SALT = 0x5350_4B53_4545L
        private const val TAG_BYTES = 16
    }
}
