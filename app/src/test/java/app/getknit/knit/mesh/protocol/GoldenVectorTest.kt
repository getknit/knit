package app.getknit.knit.mesh.protocol

import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkWire
import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.crypto.GroupLaneCrypto
import app.getknit.knit.mesh.crypto.GroupLaneSeal
import app.getknit.knit.mesh.crypto.GroupTalkSeal
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.PresenceKeyFrame
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.ReadMask
import app.getknit.knit.mesh.crypto.b64
import app.getknit.knit.mesh.crypto.cryptoCbor
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Golden vectors for the frozen v1 wire (definite-length CBOR, raw-key bundle). Pins the exact bytes of a
 * fixed instance of every wire type so an accidental format change — a re-typed field, a codec-config flip
 * (e.g. losing `useDefiniteLengthEncoding`), a field reorder — fails loudly. The expected bytes live in
 * `vectors/wire-v1.json`, which the iOS port copies and tests its own codec against byte for byte; see
 * `vectors/README.md` and docs/WIRE_COMPAT.md.
 *
 * The map headers are definite-length (`a5` = map(5), not the indefinite `bf…ff`), which is what pins the
 * v1 `useDefiniteLengthEncoding = true` flip. To regenerate after an *intended* wire change, run this class
 * with `KNIT_WRITE_VECTORS=1` and review the diff of the JSON: every byte that moved is in it.
 *
 * Keyed vectors — fixed identities, signed frames, a sealed DM, the safety number — are in
 * [KeyedVectorTest]; frames the iOS port emits are checked by [IosEmittedVectorTest].
 */
@OptIn(ExperimentalSerializationApi::class)
@Suppress("LargeClass") // one fixture per wire type over one frozen file: it grows by an entry per additive field, by design
class GoldenVectorTest {
    private fun bytes(
        n: Int,
        seed: Int,
    ) = ByteArray(n) { ((it * 7 + seed) and 0xFF).toByte() }

    /** Every wire type as a fixed instance → its encoded bytes, in a stable order. */
    @Suppress("LongMethod") // a flat list of one fixture per wire type — clearer as one block than split
    private fun vectors(): Map<String, ByteArray> =
        linkedMapOf(
            "wireEnvelope" to
                WireCodec.encodeWire(
                    WireEnvelope(ttl = 7, hops = 3, relay = false, sig = bytes(64, 1), signed = bytes(8, 2)),
                ),
            "relayEnvelope" to
                WireCodec.encodeEnvelope(
                    RelayEnvelope(
                        type = FrameType.CHAT,
                        id = "m1",
                        senderId = "alice00000000000000000000aa",
                        sentAt = 100L,
                        recipientId = "bob0000000000000000000000bb",
                        payload = bytes(4, 3),
                    ),
                ),
            "chatContent" to
                WireCodec.encodePayload(
                    ChatContent(
                        body = "hi there",
                        mentions = listOf(Mention("node1", "Ann")),
                        attachmentHash = "abc123",
                        attachmentMime = "image/webp",
                    ),
                ),
            "profileContent" to
                WireCodec.encodePayload(
                    ProfileContent(
                        "Ann",
                        "hiking",
                        avatarHash = "av1",
                        pubKey = "pk1",
                        deviceTag = "dt1",
                        protoVersion = 1,
                        capabilities = 15L,
                    ),
                ),
            "groupInfo" to
                WireCodec.encodePayload(
                    GroupInfo(
                        id = "g-1",
                        name = "Team",
                        members = listOf("a", "b"),
                        createdBy = "a",
                        photoHash = "ph1",
                        photoUpdatedAt = 42L,
                    ),
                ),
            // Additive `departed` (roster-integrity change): the departed-less "groupInfo" vector above
            // must stay byte-identical forever; this pins the field's encoding when present.
            "groupInfoDeparted" to
                WireCodec.encodePayload(
                    GroupInfo(
                        id = "g-1",
                        members = listOf("a", "b"),
                        createdBy = "a",
                        departed = listOf("c"),
                    ),
                ),
            "receiptContent" to WireCodec.encodePayload(ReceiptContent(ackId = "m1")),
            "reactionContent" to WireCodec.encodePayload(ReactionContent(messageId = "m1", emoji = "👍")),
            "groupLeaveContent" to WireCodec.encodePayload(GroupLeaveContent(groupId = "g-1")),
            "keyReqContent" to WireCodec.encodePayload(KeyReqContent(nodeIds = listOf("a", "b"))),
            "blobReqContent" to WireCodec.encodePayload(BlobReqContent(hash = "h1")),
            // An ask that resumes a transfer a link drop cut off, 400 000 bytes in (#116, ADR 2026-10.wtyc).
            "blobReqContentResumed" to WireCodec.encodePayload(BlobReqContent(hash = "h1", offset = 400_000)),
            // An ask for the bytes over Wi-Fi Aware only: the user has not approved a large Bluetooth download (ADR 2026-10.js2p).
            "blobReqContentFastOnly" to WireCodec.encodePayload(BlobReqContent(hash = "h1", fastOnly = true)),
            // A pull-through with its hop budget and its deadline (#195, ADR 2026-10.2drc): a root's ask, and an echo's
            // fetch-only ask with no budget left.
            "blobReqContentPull" to WireCodec.encodePayload(BlobReqContent(hash = "h1", pull = 3, until = 1_800_000_000_000)),
            "blobReqContentPullSpent" to WireCodec.encodePayload(BlobReqContent(hash = "h1", pull = 0)),
            // The holder query and its answer (ADR 2026-10.6e5t): every state a build emits, the load and the query echo.
            "blobHaveContent" to WireCodec.encodePayload(BlobHaveContent(hashes = listOf("h1", "h2"))),
            "blobHasContent" to
                WireCodec.encodePayload(
                    BlobHasContent(
                        items =
                            listOf(
                                BlobHasItem("h1", BlobHasItem.HAVE, size = 140_948),
                                BlobHasItem("h2", BlobHasItem.SENDING, size = 4_096),
                                BlobHasItem("h3", BlobHasItem.FETCHING),
                                BlobHasItem("h4", BlobHasItem.NONE),
                            ),
                        load = 2,
                        re = "q1",
                    ),
                ),
            // A state reserved for a later build (PARTIAL, with the bytes it holds): decodes, and is never taken for HAVE.
            "blobHasContentReserved" to
                WireCodec.encodePayload(BlobHasContent(items = listOf(BlobHasItem("h1", BlobHasItem.PARTIAL, size = 1_000, held = 400)))),
            // A SENDING answer that says when the asker's copy should land (ADR 2026-10.nsr7).
            "blobHasContentSendingEta" to
                WireCodec.encodePayload(
                    BlobHasContent(items = listOf(BlobHasItem("h1", BlobHasItem.SENDING, size = 409_600, eta = 140_000))),
                ),
            // A receiver's progress report: the bytes it holds, ms after the header by its own clock (ADR 2026-10.nsr7).
            "blobProgressContent" to WireCodec.encodePayload(BlobProgressContent(hash = "h1", held = 245_760, ms = 13_500)),
            // An asker withdraws its ask: the holder drops it if parked, and a copy queued and not yet streaming.
            "blobCancelContent" to WireCodec.encodePayload(BlobCancelContent(hash = "h1")),
            "typingContent" to WireCodec.encodePayload(TypingContent(groupId = "g-1")),
            "mention" to WireCodec.encodePayload(Mention("node1", "Ann")),
            "replyRef" to WireCodec.encodePayload(ReplyRef("m0", "a", "Ann", "see you", hasAttachment = true)),
            "wrappedKey" to WireCodec.encodePayload(WrappedKey(to = "bob", wk = bytes(80, 4))),
            "encEnvelope" to
                WireCodec.encodePayload(
                    EncEnvelope(nonce = bytes(12, 5), ct = bytes(48, 6), keys = listOf(WrappedKey(to = "bob", wk = bytes(80, 4)))),
                ),
            // v2 (epoch ratchet) additions — the v1 fixtures above must stay byte-identical forever.
            "ratchetInit" to WireCodec.encodePayload(RatchetInit(eph = bytes(32, 7), pkid = 3, at = 1234L)),
            "ratchetHeader" to
                WireCodec.encodePayload(
                    RatchetHeader(
                        se = 2,
                        ek = bytes(32, 8),
                        pe = 1,
                        n = 5,
                        init = RatchetInit(eph = bytes(32, 7), pkid = 3, at = 1234L),
                        flags = RatchetHeader.FLAG_RESET,
                    ),
                ),
            "prekeyInfo" to WireCodec.encodePayload(PrekeyInfo(id = 7, pub = bytes(32, 9), sig = bytes(64, 11))),
            // A v2 envelope: `v` present (non-default), `keys` the 1-byte empty array (`80`), `r` set.
            "encEnvelopeV2" to
                WireCodec.encodePayload(
                    EncEnvelope(
                        v = EncEnvelope.VERSION_RATCHET,
                        nonce = bytes(12, 5),
                        ct = bytes(48, 6),
                        keys = emptyList(),
                        r =
                            RatchetHeader(
                                se = 1,
                                ek = bytes(32, 8),
                                pe = 0,
                                n = 0,
                                init = RatchetInit(eph = bytes(32, 7), pkid = 3, at = 1234L),
                            ),
                    ),
                ),
            // Group sender-key (v2 group form) additions — earlier fixtures stay byte-identical forever.
            "groupSeed" to WireCodec.encodePayload(GroupSeed(epoch = 3, seed = bytes(32, 7), mintedAt = 1234L)),
            "groupKeyPayload" to
                WireCodec.encodePayload(
                    GroupKeyPayload(groupId = "g-1", keys = listOf(GroupSeed(epoch = 3, seed = bytes(32, 7), mintedAt = 1234L))),
                ),
            // Sealed receipts/reactions (crypto v2 ctl additions) — the reaction ctl's `rp` payload.
            // Deliberately field-compatible with the cleartext ReactionContent (same names, same CBOR),
            // so a port can reuse one codec; the retraction form pins emoji-absent = null = retract.
            "reactionPayload" to WireCodec.encodePayload(ReactionPayload(messageId = "m1", emoji = "👍")),
            "reactionPayloadRetraction" to WireCodec.encodePayload(ReactionPayload(messageId = "m1")),
            // A group-form v2 envelope: `v` present, `keys` the 1-byte empty array, tiny `g` header, no `r`.
            "encEnvelopeGroup" to
                WireCodec.encodePayload(
                    EncEnvelope(
                        v = EncEnvelope.VERSION_RATCHET,
                        nonce = bytes(12, 5),
                        ct = bytes(48, 6),
                        keys = emptyList(),
                        g = GroupRatchetHeader(se = 2, n = 57),
                    ),
                ),
            // The additive ProfileContent.prekey field, appended after the v1 fields.
            "profileContentPrekey" to
                WireCodec.encodePayload(
                    ProfileContent(
                        "Ann",
                        "hiking",
                        avatarHash = "av1",
                        pubKey = "pk1",
                        deviceTag = "dt1",
                        protoVersion = 1,
                        capabilities = 31L,
                        prekey = PrekeyInfo(id = 7, pub = bytes(32, 9), sig = bytes(64, 11)),
                    ),
                ),
            // The additive ProfileContent.version field (ADR 022), appended after `prekey`. It carries the
            // profile version that used to be implicit in the envelope `sentAt`, freeing `sentAt` to be a
            // publish stamp the sender refreshes so the frame stays inside custody's `sentAt + ttl` window.
            "profileContentVersion" to
                WireCodec.encodePayload(
                    ProfileContent(
                        "Ann",
                        "hiking",
                        avatarHash = "av1",
                        pubKey = "pk1",
                        deviceTag = "dt1",
                        protoVersion = 1,
                        capabilities = 31L,
                        prekey = PrekeyInfo(id = 7, pub = bytes(32, 9), sig = bytes(64, 11)),
                        version = 1_700_000_000_000L,
                    ),
                ),
            // The additive ProfileContent.openToChat flag: defaulted, so it is elided while off (every fixture
            // above is byte-identical) and rides as one text key + `f5` while on. The same field on the sealed
            // ProfilePayload and its compact ProfileV2 mirror (label 5) follow below, each followed by the
            // bound-board node (`loraNode`, a text key + uint on the two wire layouts, label 6 on the compact one).
            "profileContentOpenToChat" to
                WireCodec.encodePayload(
                    ProfileContent(
                        "Ann",
                        "hiking",
                        avatarHash = "av1",
                        pubKey = "pk1",
                        deviceTag = "dt1",
                        protoVersion = 1,
                        capabilities = 31L,
                        prekey = PrekeyInfo(id = 7, pub = bytes(32, 9), sig = bytes(64, 11)),
                        version = 1_700_000_000_000L,
                        openToChat = true,
                    ),
                ),
            "profileContentLoraNode" to
                WireCodec.encodePayload(
                    ProfileContent(
                        "Ann",
                        "hiking",
                        avatarHash = "av1",
                        pubKey = "pk1",
                        deviceTag = "dt1",
                        protoVersion = 1,
                        capabilities = 31L,
                        prekey = PrekeyInfo(id = 7, pub = bytes(32, 9), sig = bytes(64, 11)),
                        version = 1_700_000_000_000L,
                        loraNode = 0xdeadbeefL,
                    ),
                ),
            // The bound board's signing key beside its number (Meshtastic 2.8 XEdDSA): base64 of the 32 raw
            // Curve25519 bytes on the two public layouts, the raw bytes on the compact sealed one.
            "profileContentLoraKey" to
                WireCodec.encodePayload(
                    ProfileContent(
                        "Ann",
                        "hiking",
                        avatarHash = "av1",
                        pubKey = "pk1",
                        deviceTag = "dt1",
                        protoVersion = 1,
                        capabilities = 31L,
                        prekey = PrekeyInfo(id = 7, pub = bytes(32, 9), sig = bytes(64, 11)),
                        version = 1_700_000_000_000L,
                        loraNode = 0xdeadbeefL,
                        loraKey = "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=",
                    ),
                ),
            // The spool plane's shared group root (docs/SPOOL_PROTOCOL.md §3.2), gossiped as the additive
            // `gr` field of the existing group-key ctl payload. The second fixture is the root-only
            // distribution: `keys` defaults to empty and stays off the wire entirely, which is exactly the
            // shape a receiver must still adopt from.
            // The sealed profile update (CTL_PROFILE). `version` is the sender's own profile version —
            // the same number a cleartext ProfileContent frame carries as its envelope `sentAt` — so the
            // sealed and cleartext paths converge on one ordering. The second fixture is the
            // avatar-cleared shape: a null avatarHash stays off the wire entirely.
            "profilePayload" to
                WireCodec.encodePayload(ProfilePayload(name = "Ann", status = "hiking", avatarHash = "av1", version = 1700L)),
            "profilePayloadNoAvatar" to WireCodec.encodePayload(ProfilePayload(name = "Ann", status = "", version = 1700L)),
            "profilePayloadOpenToChat" to
                WireCodec.encodePayload(
                    ProfilePayload(name = "Ann", status = "hiking", avatarHash = "av1", version = 1700L, openToChat = true),
                ),
            "profilePayloadLoraNode" to
                WireCodec.encodePayload(
                    ProfilePayload(name = "Ann", status = "hiking", avatarHash = "av1", version = 1700L, loraNode = 0xdeadbeefL),
                ),
            "profilePayloadLoraKey" to
                WireCodec.encodePayload(
                    ProfilePayload(
                        name = "Ann",
                        status = "hiking",
                        avatarHash = "av1",
                        version = 1700L,
                        loraNode = 0xdeadbeefL,
                        loraKey = "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=",
                    ),
                ),
            // The supporter badges (docs/SUPPORTER_BADGE.md, ADR 2026-10.r99s): sealed-only, so there is no
            // `profileContent` twin. The wrapper is opaque here; its own bytes are pinned by SupporterBadgeTest.
            "profilePayloadBadges" to
                WireCodec.encodePayload(
                    ProfilePayload(
                        name = "Ann",
                        status = "hiking",
                        avatarHash = "av1",
                        version = 1700L,
                        badges = listOf(BadgeEntry(w = bytes(24, 21), r = bytes(16, 0))),
                    ),
                ),
            // The MeshCore board's key (ADR 2026-11.gsqu, Stage 4): sealed-only like the badges, so there is no
            // `profileContent` twin. RFC 8032 TEST 1's public key, a full-order Ed25519 point as a board's is.
            "profilePayloadMeshcoreKey" to
                WireCodec.encodePayload(
                    ProfilePayload(
                        name = "Ann",
                        status = "hiking",
                        avatarHash = "av1",
                        version = 1700L,
                        meshcoreKey = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
                    ),
                ),
            // The board's bind signature beside it (ADR 2026-11.gsqu, Stage 5d): sealed-only, fixture bytes here (the real
            // bind and its refusals are `meshcore-bind-v1.json`'s).
            "profilePayloadMeshcoreSig" to
                WireCodec.encodePayload(
                    ProfilePayload(
                        name = "Ann",
                        status = "hiking",
                        avatarHash = "av1",
                        version = 1700L,
                        meshcoreKey = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
                        meshcoreSig = b64(bytes(64, 23)),
                    ),
                ),
            "groupRootPayload" to WireCodec.encodePayload(GroupRootPayload(root = bytes(32, 13), version = 2, minter = "aa")),
            "groupKeyPayloadRoot" to
                WireCodec.encodePayload(
                    GroupKeyPayload(groupId = "g-1", gr = GroupRootPayload(root = bytes(32, 13), version = 2, minter = "aa")),
                ),
            // The sealed receipt ctl plaintext, both forms (docs/ENCRYPTED_RECEIPTS_REACTIONS.md §2):
            // the single-ack tick (previously unpinned) and the additive batched form a custody-escalated
            // group tick carries — `acks` present, `ack` absent. Encoded via the production
            // MessageContent.encode() path (cryptoCbor — config-identical to WireCodec's).
            "messageContentReceipt" to
                MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = "m1").encode(),
            "messageContentReceiptBatch" to
                MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = listOf("m1", "m2")).encode(),
            // The sealed direct-transfer ctl plaintext (an OFFER): the additive `xf` beside the ctl marker.
            "messageContentTransferOffer" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_TRANSFER,
                    xf =
                        TransferPayload(
                            id = frameId(3),
                            phase = TransferPayload.PHASE_OFFER,
                            name = "clip.mp4",
                            size = 123_456_789L,
                            mime = "video/mp4",
                        ),
                ).encode(),
            // A peer update (ADR 2026-11.29m7): an OFFER of this app's own APK carries `ap` beside the file's facts, and the
            // link-local CTL_APP_UPDATE carries `au`, the announce, the ask and its decline, on the named form only.
            "messageContentTransferOfferApp" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_TRANSFER,
                    xf =
                        TransferPayload(
                            id = frameId(3),
                            phase = TransferPayload.PHASE_OFFER,
                            name = "Knit-2.14.0.apk",
                            size = 124_000_000L,
                            mime = "application/vnd.android.package-archive",
                            ap = AppPin(requestId = frameId(4), versionCode = 21_400_900L, sha256 = bytes(32, 21)),
                        ),
                ).encode(),
            "messageContentAppUpdateAnnounce" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_APP_UPDATE,
                    au =
                        AppUpdatePayload(
                            phase = AppUpdatePayload.PHASE_ANNOUNCE,
                            versionCode = 21_400_900L,
                            versionName = "2.14.0",
                            certPin = 0x0123_4567_89ab_cdefL,
                            size = 124_000_000L,
                            minSdk = 29,
                        ),
                ).encode(),
            "messageContentAppUpdateRequest" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_APP_UPDATE,
                    au = AppUpdatePayload(phase = AppUpdatePayload.PHASE_REQUEST, versionCode = 21_400_900L, requestId = frameId(4)),
                ).encode(),
            "messageContentAppUpdateDecline" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_APP_UPDATE,
                    au =
                        AppUpdatePayload(
                            phase = AppUpdatePayload.PHASE_DECLINE,
                            versionCode = 21_400_900L,
                            requestId = frameId(4),
                            reason = AppUpdatePayload.REASON_NOT_NOW,
                        ),
                ).encode(),
            // A joiner's Wi-Fi Direct client channels (ADR 2026-11.8zm5): the receiver's ACCEPT and the callee's joining RINGING
            // carry the packed `ch` mask (2.4 GHz channel 6 and 5180 MHz here: bits 5 and 13).
            "messageContentTransferAcceptChannels" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_TRANSFER,
                    xf = TransferPayload(id = frameId(3), phase = TransferPayload.PHASE_ACCEPT, ch = (1L shl 5) or (1L shl 13)),
                ).encode(),
            "messageContentCallRingingChannels" to
                call(
                    CallPayload(
                        id = frameId(8),
                        ph = CallPayload.PHASE_RINGING,
                        dx = CallPayload.DIRECT_JOINING,
                        ch = (1L shl 5) or (1L shl 13),
                    ),
                ),
            // The sealed voice-call ctl plaintext (docs/VOICE_CALLS.md §3.2; experimental, CAP_CALL builds only): the
            // additive `cl` beside the ctl marker, on the named form like the transfer's (MessageContentV2 refuses it).
            // An OFFER naming the Wi-Fi Direct group its caller would host (§3.10), the callee's joining RINGING, the
            // one CANDS, the caller's ICE restart (§3.8), a walkie session's OFFER with its cast flag (§3.11, §2.7),
            // and an END with its reason.
            "messageContentCallOffer" to
                call(
                    CallPayload(
                        id = frameId(8),
                        ph = CallPayload.PHASE_OFFER,
                        sdp = CALL_SDP,
                        dw = DirectInvite(s = "DIRECT-kn-call", p = "passphrase", o = 47_001, k = b64(bytes(32, 9))),
                    ),
                ),
            "messageContentCallRingingJoining" to
                call(CallPayload(id = frameId(8), ph = CallPayload.PHASE_RINGING, dx = CallPayload.DIRECT_JOINING)),
            "messageContentCallCands" to
                call(
                    CallPayload(
                        id = frameId(8),
                        ph = CallPayload.PHASE_CANDS,
                        cand = listOf("candidate:3 1 udp 41885439 203.0.113.9 49170 typ relay raddr 0.0.0.0 rport 0"),
                    ),
                ),
            "messageContentCallRestart" to call(CallPayload(id = frameId(8), ph = CallPayload.PHASE_OFFER, gen = 1, sdp = CALL_SDP)),
            "messageContentCallWalkieOffer" to
                call(CallPayload(id = frameId(8), ph = CallPayload.PHASE_OFFER, m = CallPayload.MEDIA_WALKIE, ct = true)),
            "messageContentCallEnd" to
                call(CallPayload(id = frameId(8), ph = CallPayload.PHASE_END, rsn = CallPayload.REASON_NO_ROUTE)),
            // The sealed scope-config ctl plaintext (docs/SPOOL_PROTOCOL.md §5, ctl 7): the additive `sc` beside the ctl
            // marker, on the named form only (MessageContentV2 refuses it). The DM form carries no group id; the group
            // form names its group and a second relay with a bearer token. Every field but `groupId` is required.
            "messageContentScopeConfigDm" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_SCOPE_CONFIG,
                    sc =
                        ScopeConfigPayload(
                            spools = listOf("wss://public-2.spool.getknit.app/spool/v1"),
                            maxFrames = 400,
                            ttlMs = 172_800_000L,
                            maxBlob = 65_536,
                            version = 2,
                        ),
                ).encode(),
            "messageContentScopeConfigGroup" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_SCOPE_CONFIG,
                    sc =
                        ScopeConfigPayload(
                            groupId = "g-1",
                            spools = listOf("wss://public-1.spool.getknit.app/spool/v1", "wss://relay.example/spool/v1?k=tok"),
                            maxFrames = 400,
                            ttlMs = 172_800_000L,
                            maxBlob = 65_536,
                            version = 5,
                        ),
                ).encode(),
            // Crypto scheme v3 (ADR 059) — every fixture above stays byte-identical. The envelope is v2's DM
            // form with `v = 3` and an EMPTY nonce (`40`); the unsigned wire envelope carries `sig` as the
            // empty byte string; the compact plaintext is the labeled `MessageContentV2` layout with raw ids.
            "encEnvelopeV3" to
                WireCodec.encodePayload(
                    EncEnvelope(
                        v = EncEnvelope.VERSION_DM_V3,
                        nonce = ByteArray(0),
                        ct = bytes(48, 6),
                        keys = emptyList(),
                        r = RatchetHeader(se = 2, ek = bytes(32, 8), pe = 1, n = 5),
                    ),
                ),
            "wireEnvelopeUnsigned" to WireCodec.encodeWire(WireEnvelope(relay = false, sig = ByteArray(0), signed = bytes(8, 2))),
            "messageContentV2Plain" to compact(MessageContent(body = "hi there")),
            "messageContentV2Receipt" to compact(MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = frameId(1))),
            "messageContentV2ReceiptBatch" to
                compact(MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = listOf(frameId(1), frameId(2)))),
            "messageContentV2Reaction" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_REACTION,
                        rp = ReactionPayload(messageId = frameId(1), emoji = "👍"),
                    ),
                ),
            "messageContentV2Full" to
                compact(
                    MessageContent(
                        body = "hi there",
                        mentions = listOf(Mention(nodeId(3), "Ann")),
                        attachmentHash = hex(bytes(32, 4)),
                        attachmentMime = "image/webp",
                        attachmentKey = b64(bytes(32, 5)),
                        replyTo =
                            ReplyRef(
                                messageId = frameId(6),
                                authorId = nodeId(3),
                                author = "Ann",
                                snippet = "see you",
                                hasAttachment = true,
                            ),
                        pr = ProfilePayload(name = "Ann", status = "hiking", avatarHash = hex(bytes(32, 7)), version = 1700L),
                    ),
                ),
            "messageContentV2ProfileOpenToChat" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr =
                            ProfilePayload(
                                name = "Ann",
                                status = "hiking",
                                avatarHash = hex(bytes(32, 7)),
                                version = 1700L,
                                openToChat = true,
                            ),
                    ),
                ),
            "messageContentV2ProfileLoraNode" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr =
                            ProfilePayload(
                                name = "Ann",
                                status = "hiking",
                                avatarHash = hex(bytes(32, 7)),
                                version = 1700L,
                                loraNode = 0xdeadbeefL,
                            ),
                    ),
                ),
            "messageContentV2ProfileLoraKey" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr =
                            ProfilePayload(
                                name = "Ann",
                                status = "hiking",
                                avatarHash = hex(bytes(32, 7)),
                                version = 1700L,
                                loraNode = 0xdeadbeefL,
                                loraKey = "oR62IJmFUE0Tgcw0GcypU5ZqUFCQllVBy2snB/BKQA4=",
                            ),
                    ),
                ),
            "messageContentV2ProfileBadges" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr =
                            ProfilePayload(
                                name = "Ann",
                                status = "hiking",
                                avatarHash = hex(bytes(32, 7)),
                                version = 1700L,
                                badges = listOf(BadgeEntry(w = bytes(24, 21), r = bytes(16, 0))),
                            ),
                    ),
                ),
            "messageContentV2ProfileMeshcoreKey" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr =
                            ProfilePayload(
                                name = "Ann",
                                status = "hiking",
                                avatarHash = hex(bytes(32, 7)),
                                version = 1700L,
                                meshcoreKey = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
                            ),
                    ),
                ),
            // Label 10, the bind signature beside label 9 (Stage 5d), on the compact layout and under "meshcoreSig" on the named.
            "messageContentV2ProfileMeshcoreSig" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr =
                            ProfilePayload(
                                name = "Ann",
                                status = "hiking",
                                avatarHash = hex(bytes(32, 7)),
                                version = 1700L,
                                meshcoreKey = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
                                meshcoreSig = b64(bytes(64, 23)),
                            ),
                    ),
                ),
            "messageContentProfileMeshcoreSig" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr =
                        ProfilePayload(
                            name = "Ann",
                            status = "hiking",
                            avatarHash = "av1",
                            version = 1700L,
                            meshcoreKey = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
                            meshcoreSig = b64(bytes(64, 23)),
                        ),
                ).encode(),
            // The pad (ADR 2026-11.gsqu's Stage 4 review): the keyless copy of a profile version whose keyed copies carry the
            // MeshCore key, padded to their length — label 12 on the compact layout, "p" on the named one, zero bytes.
            "messageContentV2ProfilePadded" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr = ProfilePayload(name = "Ann", status = "hiking", avatarHash = hex(bytes(32, 7)), version = 1700L),
                        pad = 32,
                    ),
                ),
            "messageContentProfilePadded" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "hiking", avatarHash = "av1", version = 1700L),
                    pad = 52,
                ).encode(),
            // A request to add the sender back (ADR 2026-11.sc3w): label 11 on the compact layout, "contactRequest" on the
            // named one, emitted only as true. Every profile fixture above stays byte-identical: absent unless set.
            "messageContentV2ProfileContactRequest" to
                compact(
                    MessageContent(
                        body = "",
                        ctl = MessageContent.CTL_PROFILE,
                        pr =
                            ProfilePayload(
                                name = "Ann",
                                status = "hiking",
                                avatarHash = hex(bytes(32, 7)),
                                version = 1700L,
                                contactRequest = true,
                            ),
                    ),
                ),
            "messageContentProfileContactRequest" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_PROFILE,
                    pr = ProfilePayload(name = "Ann", status = "hiking", avatarHash = "av1", version = 1700L, contactRequest = true),
                ).encode(),
            // Arbitrary-file attachments (ADR 2026-09.qq2r): the sealed name/size, in both plaintext layouts.
            // Every fixture above stays byte-identical — the two fields are additive and absent unless set,
            // which is what makes an image or a voice note's frame the same bytes it was before files existed.
            "messageContentFile" to
                MessageContent(
                    body = "",
                    attachmentHash = hex(bytes(32, 4)),
                    attachmentMime = "application/pdf",
                    attachmentKey = b64(bytes(32, 5)),
                    attachmentName = "report.pdf",
                    attachmentSize = 1_400_000L,
                ).encode(),
            "messageContentV2File" to
                compact(
                    MessageContent(
                        body = "",
                        attachmentHash = hex(bytes(32, 4)),
                        attachmentMime = "application/pdf",
                        attachmentKey = b64(bytes(32, 5)),
                        attachmentName = "report.pdf",
                        attachmentSize = 1_400_000L,
                    ),
                ),
            // Short videos (ADR 2026-10.hmfe): the description a video's bubble draws before its bytes land, sealed in
            // both plaintext layouts and cleartext in a room post, plus the room's declared size. Every fixture above
            // stays byte-identical: the fields are additive and absent unless set.
            "messageContentVideo" to
                MessageContent(
                    body = "",
                    attachmentHash = hex(bytes(32, 4)),
                    attachmentMime = "video/mp4",
                    attachmentKey = b64(bytes(32, 5)),
                    attachmentName = "video.mp4",
                    attachmentSize = 3_000_000L,
                    video = VideoInfo(durationMs = 61_000L, width = 480, height = 854, poster = bytes(6, 13)),
                ).encode(),
            "messageContentV2Video" to
                compact(
                    MessageContent(
                        body = "",
                        attachmentHash = hex(bytes(32, 4)),
                        attachmentMime = "video/mp4",
                        attachmentKey = b64(bytes(32, 5)),
                        attachmentName = "video.mp4",
                        attachmentSize = 3_000_000L,
                        video = VideoInfo(durationMs = 61_000L, width = 480, height = 854, poster = bytes(6, 13)),
                    ),
                ),
            "chatContentVideo" to
                WireCodec.encodePayload(
                    ChatContent(
                        body = "look",
                        attachmentHash = hex(bytes(32, 4)),
                        attachmentMime = "video/mp4",
                        attachmentSize = 3_000_000L,
                        video = VideoInfo(durationMs = 30_000L, width = 854, height = 480, poster = bytes(6, 14)),
                    ),
                ),
            // Formatting (ADR 2026-10.p95v): style ranges beside the plain body, one byte string under label 17 in the
            // compact layout and "s" in the named one and a room post, the same entries in all three. Overlapping styles,
            // a length past 15 (a two-byte entry) and a start delta of 128 (a two-byte uvarint). Every fixture above stays
            // byte-identical: the field is absent while there are no styles.
            "messageContentStyles" to MessageContent(body = STYLED_BODY, styles = STYLED_SPANS).encode(),
            "messageContentV2Styles" to compact(MessageContent(body = STYLED_BODY, styles = STYLED_SPANS)),
            "chatContentStyles" to WireCodec.encodePayload(ChatContent(body = STYLED_BODY, styles = STYLED_SPANS)),
            // Declared languages (ADR 2026-10.t2h6's 2026-10-29 amendment): the body's language and the language its author
            // reads, each a LanguageRegistry index, under "l" / "r" in the named layout and a room post, labels 18 / 19 in
            // the compact one. Both set in each, with an index of 24 or more in each (a two-byte uint). Every fixture above
            // stays byte-identical: both are absent while implied.
            "messageContentLang" to MessageContent(body = "hola", lang = 1, reads = 24).encode(),
            "messageContentV2Lang" to compact(MessageContent(body = "hola", lang = 27, reads = 0)),
            "chatContentLang" to WireCodec.encodePayload(ChatContent(body = "hola", lang = 2, reads = 60)),
            // Read receipts (ADR 2026-11.z6jw): the read mask over a receipt's list as sent, "rm" in the named layout and
            // label 20 in the compact one — a partial mask (the second id read: 0b10) on a batch with its `ack`, every id read
            // (-1) on a compact batch, and a plain DM's inline acks with nothing read (0). Every fixture above stays
            // byte-identical: the field is absent toward an author who reads none.
            "messageContentReadReceipt" to
                MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, ack = "m1", acks = listOf("m2", "m3"), rm = 2L).encode(),
            "messageContentV2ReadReceipt" to
                compact(MessageContent(body = "", ctl = MessageContent.CTL_RECEIPT, acks = listOf(frameId(1), frameId(2)), rm = -1L)),
            "messageContentV2InlineAcksRead" to
                compact(MessageContent(body = "hi there", acks = listOf(frameId(1)), rm = 0L)),
            // A full nine-id compact tick, ids 5–8 read: past four ids the mask carries the first bit past the list
            // (`ReadMask.encode`), so its width is the list's alone (review round 1, B1) — 0x1e0 | 0x200 = 0x3e0 here.
            "messageContentV2ReadReceiptNine" to
                (1..9).map { frameId(it) }.let { nine ->
                    compact(
                        MessageContent(
                            body = "",
                            ctl = MessageContent.CTL_RECEIPT,
                            acks = nine,
                            rm = ReadMask.encode(nine, nine.drop(5).toSet()),
                        ),
                    )
                },
            // Link-preview cards: the container a card attachment's blob holds. Its own type under its own MIME,
            // so no fixture above moves; `v` is required and always emitted (an elided version cannot gate), and
            // the text-only shape pins that an absent picture costs no bytes at all.
            "linkPreviewBlob" to
                LinkPreviewBlob(
                    v = LinkPreviewBlob.VERSION,
                    url = "https://example.com/a?b=1",
                    title = "Title",
                    description = "Desc",
                    image = bytes(8, 12),
                    imageMime = "image/webp",
                ).encode(),
            "linkPreviewBlobTextOnly" to
                LinkPreviewBlob(v = LinkPreviewBlob.VERSION, url = "https://example.com/", title = "Title").encode(),
            // The commons post (docs/SPOOL_PROTOCOL.md §7.4): a new `commons` type wrapping an ordinary
            // ChatContent behind the room's 32-byte scope id. Additive — nothing above changes.
            "commonsPost" to WireCodec.encodePayload(CommonsPost(scope = bytes(32, 14), chat = ChatContent(body = "hello"))),
            "commonsPostFull" to
                WireCodec.encodePayload(
                    CommonsPost(
                        scope = bytes(32, 14),
                        chat =
                            ChatContent(
                                body = "hi @Ann",
                                mentions = listOf(Mention(nodeId(3), "Ann")),
                                replyTo = ReplyRef(messageId = frameId(6), authorId = nodeId(3), author = "Ann", snippet = "see you"),
                            ),
                    ),
                ),
            // The commons' follow-ons (spec §7.4, C-7.4-13), additive — nothing above moves. An attachment that names
            // its type, its own key and (for a file) its name, and a member's reaction in place of the chat.
            "commonsPostAttachment" to
                WireCodec.encodePayload(
                    CommonsPost(
                        scope = bytes(32, 14),
                        chat =
                            ChatContent(
                                body = "menu",
                                attachmentHash = hex(bytes(32, 4)),
                                attachmentMime = "application/pdf",
                                attachmentSize = 3_000_000L,
                                attachmentName = "menu.pdf",
                                attachmentKey = b64(bytes(32, 5)),
                            ),
                    ),
                ),
            "commonsReaction" to
                WireCodec.encodePayload(
                    CommonsPost(scope = bytes(32, 14), reaction = ReactionContent(messageId = frameId(6), emoji = "👍")),
                ),
            // The seed's founding roster (work item #47): the additive `group` beside `keys` and `gr`. The
            // roster half of GroupInfo only — no photo fields — which is what GroupEntity.toFoundingInfo emits.
            "groupKeyPayloadRoster" to
                WireCodec.encodePayload(
                    GroupKeyPayload(
                        groupId = "g-1",
                        keys = listOf(GroupSeed(epoch = 3, seed = bytes(32, 7), mintedAt = 1234L)),
                        gr = GroupRootPayload(root = bytes(32, 13), version = 2, minter = "aa"),
                        group =
                            GroupInfo(
                                id = "g-1",
                                name = "Team",
                                members = listOf("aa", "bb"),
                                createdBy = "aa",
                                departed = listOf("cc"),
                            ),
                    ),
                ),
            // A direct link's OFFER (ADR 2026-10.a5yj, experimental; CAP_INET_LINK builds only): the plaintext a `link`
            // frame seals on the DM ratchet, raw — no MessageContent around it. One candidate of each kind (0 IPv6
            // temporary, 1 IPv6, 2 host, 3 IPv4 reflexive) and the sender's network kind.
            "linkSignalOffer" to
                WireCodec.encodePayload(
                    LinkSignal(
                        ph = LinkSignal.PHASE_OFFER,
                        id = bytes(LinkSignal.ID_BYTES, 15),
                        k = bytes(LinkSignal.KEY_BYTES, 16),
                        c =
                            listOf(
                                LinkCand(a = bytes(16, 0x20), p = 40_001, t = 0),
                                LinkCand(a = bytes(16, 0x21), p = 40_002, t = 1),
                                LinkCand(a = byteArrayOf(192.toByte(), 168.toByte(), 1, 20), p = 40_003, t = 2),
                                LinkCand(a = byteArrayOf(203.toByte(), 0, 113, 9), p = 61_000, t = 3),
                            ),
                        nt = LinkSignal.NET_CELLULAR,
                    ),
                ),
            // Its DECLINE (docs/DIRECT_LINKS.md L-2-6): the OFFER's id back, an empty k, no candidates.
            "linkSignalDecline" to
                WireCodec.encodePayload(
                    LinkSignal(
                        ph = LinkSignal.PHASE_DECLINE,
                        id = bytes(LinkSignal.ID_BYTES, 15),
                        k = ByteArray(0),
                        nt = LinkSignal.NET_WIFI,
                    ),
                ),
            // A DECLINE with `m` (L-2-7, L-7-11): beside a radio, this end's network is metered — not links off. An `m`
            // left false is absent, so the two vectors above are unchanged by it.
            "linkSignalDeclineMetered" to
                WireCodec.encodePayload(
                    LinkSignal(
                        ph = LinkSignal.PHASE_DECLINE,
                        id = bytes(LinkSignal.ID_BYTES, 15),
                        k = ByteArray(0),
                        nt = LinkSignal.NET_CELLULAR,
                        m = true,
                    ),
                ),
            // The sealed presence key (ADR 2026-11.xp6d, ctl 11): the additive `pk` beside the ctl marker, on the named form
            // only (MessageContentV2 refuses it), padded by `p` to PresenceKeyFrame.PLAINTEXT_BYTES with or without the
            // next pair. Short keys g / k / ng / nk / p; g and k required. Every fixture above stays byte-identical.
            "messageContentPresenceKey" to PresenceKeyFrame.content(listOf(PRESENCE_GENERATION to bytes(32, 17))).encode(),
            "messageContentPresenceKeyNext" to
                PresenceKeyFrame
                    .content(listOf(PRESENCE_GENERATION to bytes(32, 17), PRESENCE_GENERATION + 1 to bytes(32, 18)))
                    .encode(),
            // The group walkie's beacon plaintext (ctl 13, `gt`; experimental, debug builds only, ADR 2026-11.ry36), named
            // form only, sealed on the group's sender-key ratchet under `GroupTalkSeal.beaconAad`: a here with its 32-byte
            // talk key and no `p` (the Phase 1 bytes), and a leave naming the kid with an empty `k` and `p` 1.
            "messageContentGroupTalkKeyHere" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_GROUP_TALK_KEY,
                    gt = GroupTalkKeyPayload(sid = frameId(22), kid = GROUP_TALK_KID, k = bytes(GroupTalkKeyPayload.KEY_BYTES, 21)),
                ).encode(),
            "messageContentGroupTalkKeyLeave" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_GROUP_TALK_KEY,
                    gt =
                        GroupTalkKeyPayload(
                            sid = frameId(22),
                            kid = GROUP_TALK_KID,
                            k = ByteArray(0),
                            ph = GroupTalkKeyPayload.PHASE_LEAVE,
                        ),
                ).encode(),
            // The pairwise here (ADR 2026-11.ry36's amendment of 2026-11-27): sealed on the DM ratchet to one member in a
            // `gcall` that names no group, so `g` names it inside the seal, a canonical group id. Named form only.
            "messageContentGroupTalkKeyPairwise" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_GROUP_TALK_KEY,
                    gt =
                        GroupTalkKeyPayload(
                            sid = frameId(22),
                            kid = GROUP_TALK_KID,
                            k = bytes(GroupTalkKeyPayload.KEY_BYTES, 21),
                            g = "g-" + hex(bytes(12, 26)),
                        ),
                ).encode(),
            // The flagged here (ADR 2026-12.f92p): a build with group casts writes `c` on every group-form here, false and
            // true at one length, so a ticket holder's here is no longer than anyone's. Absent, the here above is unchanged.
            "messageContentGroupTalkKeyHereCast" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_GROUP_TALK_KEY,
                    gt =
                        GroupTalkKeyPayload(
                            sid = frameId(22),
                            kid = GROUP_TALK_KID,
                            k = bytes(GroupTalkKeyPayload.KEY_BYTES, 21),
                            c = false,
                        ),
                ).encode(),
            "messageContentGroupTalkKeyHereCastTicketed" to
                MessageContent(
                    body = "",
                    ctl = MessageContent.CTL_GROUP_TALK_KEY,
                    gt =
                        GroupTalkKeyPayload(
                            sid = frameId(22),
                            kid = GROUP_TALK_KID,
                            k = bytes(GroupTalkKeyPayload.KEY_BYTES, 21),
                            c = true,
                        ),
                ).encode(),
            // One `gtalk` chunk's payload (`GroupTalkSeal`): the here's talk key, its session and kid, frame id 23's nonce,
            // sender 24, a TalkWire chunk numbered b 3, q 7. AES-GCM under a fixed key and nonce is deterministic.
            "groupTalkChunk" to
                checkNotNull(
                    GroupTalkSeal.seal(
                        k = bytes(GroupTalkKeyPayload.KEY_BYTES, 21),
                        sid = frameId(22),
                        frameId = frameId(23),
                        senderId = nodeId(24),
                        sentAt = GROUP_TALK_SENT_AT,
                        kid = GROUP_TALK_KID,
                        b = 3,
                        q = 7,
                        plain = TalkWire.encode(TalkWire.tagOf(frameId(22)), TalkChunk(b = 3, q = 7, a = bytes(6, 25))),
                    ),
                ),
            // A group call's lane invite (ADR 2026-12.fc65; additive, Android only: iOS has no Wi-Fi Direct and drops the
            // form as a beacon that does not open). Its plaintext, its seal under the here's talk key (session 22, frame
            // id 28, sender 24, the group bound in the AAD) and that key's invite key; then one lane connection's two
            // direction keys under secret 29 with nonces 30 (host) and 31 (member), and the member's HELLO transcript.
            "groupLaneInvite" to WireCodec.encodePayload(laneInvite()),
            "groupLaneInviteSeal" to
                checkNotNull(
                    GroupLaneSeal.seal(
                        k = bytes(GroupTalkKeyPayload.KEY_BYTES, 21),
                        sid = frameId(22),
                        groupId = "g-" + hex(bytes(12, 26)),
                        frameId = frameId(28),
                        senderId = nodeId(24),
                        sentAt = GROUP_TALK_SENT_AT,
                        kid = GROUP_TALK_KID,
                        invite = laneInvite(),
                    ),
                ),
            "groupLaneInviteKey" to GroupLaneSeal.inviteKey(bytes(GroupTalkKeyPayload.KEY_BYTES, 21), frameId(22)),
            "groupLaneKeyH2m" to GroupLaneCrypto.keys(bytes(32, 29), bytes(16, 30), bytes(16, 31)).h2m,
            "groupLaneKeyM2h" to GroupLaneCrypto.keys(bytes(32, 29), bytes(16, 30), bytes(16, 31)).m2h,
            "groupLaneHello" to
                GroupLaneCrypto.helloTranscript(frameId(22), GROUP_TALK_KID, nodeId(24), nodeId(32), bytes(16, 30), bytes(16, 31)),
            // A picture's ThumbHash (ADR 2026-11.sv25): one byte string under "th" in the named layout and a room post, label
            // 21 in the compact one, the largest hash an encoder writes (25 B, a sticker with alpha). Every fixture above
            // stays byte-identical: the field is absent unless set.
            "messageContentThumb" to
                MessageContent(
                    body = "",
                    attachmentHash = hex(bytes(32, 4)),
                    attachmentMime = "image/webp",
                    attachmentKey = b64(bytes(32, 5)),
                    thumb = TestThumbs.LARGEST,
                ).encode(),
            "messageContentV2Thumb" to
                compact(
                    MessageContent(
                        body = "",
                        attachmentHash = hex(bytes(32, 4)),
                        attachmentMime = "image/webp",
                        attachmentKey = b64(bytes(32, 5)),
                        thumb = TestThumbs.LARGEST,
                    ),
                ),
            "chatContentThumb" to
                WireCodec.encodePayload(
                    ChatContent(
                        body = "look",
                        attachmentHash = hex(bytes(32, 4)),
                        attachmentMime = "image/jpeg",
                        thumb = TestThumbs.LARGEST,
                    ),
                ),
            // A picture sent in an album (ADR 2026-12.tpnz): `al`, five raw bytes — the album's id big-endian, then the index in
            // the high nibble and `count - 1` in the low one. Label 23 in the compact (v3 DM) layout, "al" in the named one a
            // group seals and in a room post. Every fixture above stays byte-identical: the field is absent unless set.
            "messageContentAlbum" to
                MessageContent(
                    body = "",
                    attachmentHash = hex(bytes(32, 4)),
                    attachmentMime = "image/webp",
                    attachmentKey = b64(bytes(32, 5)),
                    al = checkNotNull(Album.of(id = 0x5eed0a1b, index = 2, count = 4)).toWire(),
                ).encode(),
            "messageContentV2Album" to
                compact(
                    MessageContent(
                        body = "",
                        attachmentHash = hex(bytes(32, 4)),
                        attachmentMime = "image/webp",
                        attachmentKey = b64(bytes(32, 5)),
                        al = checkNotNull(Album.of(id = 0x5eed0a1b, index = 2, count = 4)).toWire(),
                    ),
                ),
            "chatContentAlbum" to
                WireCodec.encodePayload(
                    ChatContent(
                        body = "beach",
                        attachmentHash = hex(bytes(32, 4)),
                        attachmentMime = "image/jpeg",
                        al = checkNotNull(Album.of(id = 0x5eed0a1b, index = 3, count = 4)).toWire(),
                    ),
                ),
            // A later copy of a DM carrying the time it was written (the session-set contract §6, revisions 69 and 80): "ot"
            // last in the named layout, label 24 last in the compact one, a CBOR uint in ms. Every fixture above stays
            // byte-identical: the field is absent unless set.
            "messageContentResent" to MessageContent(body = "hi there", ot = 1_756_100_005_000L).encode(),
            "messageContentV2Resent" to compact(MessageContent(body = "hi there", ot = 1_756_100_005_000L)),
            // A key request carrying post-quantum asks (ADR 2026-11.d97g, the pqxdh contract §5): `pq` after `nodeIds`, each
            // want a node id and the lowest `pqkeys` version that answers it; `nodeIds` still written, empty. The pq-less
            // "keyReqContent" above stays byte-identical: the field is absent unless set.
            "keyReqContentPq" to
                WireCodec.encodePayload(
                    KeyReqContent(
                        nodeIds = emptyList(),
                        pq = listOf(PqWant(n = nodeId(40), v = 1_756_100_005_000L), PqWant(n = "b", v = 0L)),
                    ),
                ),
            // A message edit (ADR 2026-12.awwd): a reply naming the original with an empty author and snippet, and `ed`, the
            // edit's number — label 22 in the compact (v3 DM) layout, "ed" in the named one a group seals. Every fixture
            // above stays byte-identical: the field is absent unless set.
            "messageContentV2Edit" to
                compact(
                    MessageContent(
                        body = "see you at 7",
                        replyTo = ReplyRef(messageId = frameId(42), authorId = nodeId(43), author = "", snippet = ""),
                        ed = 2L,
                    ),
                ),
            "messageContentEditNamed" to
                MessageContent(
                    body = "see you at 7",
                    mentions = listOf(Mention(nodeId(44), "Bob")),
                    replyTo = ReplyRef(messageId = frameId(42), authorId = nodeId(43), author = "", snippet = ""),
                    ed = 2L,
                ).encode(),
        )

    private fun laneInvite(): GroupLaneInvite = GroupLaneInvite("DIRECT-kn-abcdefgh", "passphrase0123456789ABCD", 45_000, bytes(32, 27))

    private fun compact(content: MessageContent): ByteArray =
        checkNotNull(MessageContentV2.encodeOrNull(content)) {
            "fixture must be compact-encodable"
        }

    private fun call(payload: CallPayload): ByteArray = MessageContent(body = "", ctl = MessageContent.CTL_CALL, cl = payload).encode()

    private fun frameId(seed: Int): String = FrameId.fromBytes(bytes(16, seed))

    private fun nodeId(seed: Int): String = NodeId.fromBytes(bytes(16, seed))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `every wire type matches its pinned definite-length CBOR`() {
        assumeFalse("KNIT_WRITE_VECTORS=1 rewrites the file instead", VectorFiles.writing)
        assertEquals("vectors/$FILE must name exactly the fixtures built here", vectors().keys, expected.keys)
        vectors().forEach { (name, encoded) ->
            assertEquals("golden vector '$name' drifted — an unintended wire change", expected.getValue(name), encoded.toHex())
        }
    }

    @Test
    fun `KNIT_WRITE_VECTORS=1 rewrites the vector file from the fixtures`() {
        assumeTrue(VectorFiles.writing)
        val bundle = probeBundle()
        VectorFiles.write(
            FILE,
            buildJsonObject {
                put("about", ABOUT)
                putJsonObject("vectors") { vectors().forEach { (name, encoded) -> put(name, encoded.toHex()) } }
                putJsonObject("bundle") {
                    put("encoded", bundle)
                    put("nodeId", NodeId.fromPublicKeyBundle(bundle))
                }
                putJsonArray("languageRegistry") { LanguageRegistry.CODES.forEach(::add) }
            },
        )
    }

    /**
     * The language registry a frame's `lang` and `reads` index into (ADR 2026-10.t2h6's 2026-10-29 amendment) is wire
     * law shared with Knit for iOS: append only. The pinned list must be a prefix of today's, so a reorder, a rename or
     * a removal fails here; an append passes, and lands in the file with the next `KNIT_WRITE_VECTORS=1`.
     */
    @Test
    fun `the language registry only ever grows at its end`() {
        assumeFalse("KNIT_WRITE_VECTORS=1 rewrites the file instead", VectorFiles.writing)
        assertTrue("vectors/$FILE pins no languages", languageRegistry.isNotEmpty())
        assertTrue(
            "LanguageRegistry.CODES must keep vectors/$FILE's languageRegistry as its prefix (append only, never reorder)",
            languageRegistry.size <= LanguageRegistry.CODES.size,
        )
        assertEquals(languageRegistry, LanguageRegistry.CODES.take(languageRegistry.size))
        assertEquals("a language is listed once", LanguageRegistry.CODES.size, LanguageRegistry.CODES.toSet().size)
    }

    @Test
    fun `the two envelopes decode from their pinned bytes and re-encode identically`() {
        assumeFalse("KNIT_WRITE_VECTORS=1 rewrites the file instead", VectorFiles.writing)
        val wire = expected.getValue("wireEnvelope").fromHex()
        assertArrayEquals(wire, WireCodec.encodeWire(requireNotNull(WireCodec.decodeWire(wire))))
        val relay = expected.getValue("relayEnvelope").fromHex()
        assertArrayEquals(relay, WireCodec.encodeEnvelope(requireNotNull(WireCodec.decodeEnvelope(relay))))
    }

    @Test
    fun `raw-key bundle matches its pinned encoding, decodes, and derives its pinned nodeId`() {
        assumeFalse("KNIT_WRITE_VECTORS=1 rewrites the file instead", VectorFiles.writing)
        // An independent encoder producing the same raw-key CBOR layout (what an iOS client emits) must match
        // byte-for-byte, decode via the production path, and derive the same self-certifying nodeId.
        val bundle = probeBundle()
        assertEquals(bundleEncoded, bundle)
        assertNotNull("raw-key bundle must decode", PublicKeyBundle.decode(bundle))
        assertEquals(bundleNodeId, NodeId.fromPublicKeyBundle(bundle))
    }

    private fun probeBundle(): String = b64(cryptoCbor.encodeToByteArray(BundleProbe(sigPub = bytes(32, 10), hpkePub = bytes(32, 20))))

    /** Mirror of the private `PublicKeyBundle.Proto` (same field names/order/@ByteString) for the vector. */
    @Serializable
    private class BundleProbe(
        @ByteString val sigPub: ByteArray,
        @ByteString val hpkePub: ByteArray,
    )

    /**
     * The presence key's plaintext (ADR 2026-11.xp6d) has no compact form, and pads to one size whether or not it carries
     * the next pair, so a listener on an unencrypted link cannot tell the two apart by length.
     */
    @Test
    fun `the presence key is named-only and both of its forms are one size`() {
        val one = PresenceKeyFrame.content(listOf(PRESENCE_GENERATION to bytes(32, 17)))
        val two = PresenceKeyFrame.content(listOf(PRESENCE_GENERATION to bytes(32, 17), PRESENCE_GENERATION + 1 to bytes(32, 18)))
        for (content in listOf(one, two)) {
            assertEquals(null, MessageContentV2.encodeOrNull(content))
            assertEquals(PresenceKeyFrame.PLAINTEXT_BYTES, content.encode().size)
        }
    }

    private companion object {
        // The group walkie fixtures' kid and the chunk's stamp (2025-11-24T16:00:00Z).
        const val GROUP_TALK_KID = 0x0a0b0c0d
        const val GROUP_TALK_SENT_AT = 1_764_000_000_000L

        /** A presence-key generation as a phone mints one: a millisecond wall clock (2026-11-02T00:00:00Z). */
        const val PRESENCE_GENERATION = 1_793_577_600_000L

        const val FILE = "wire-v1.json"

        // A call fixture's SDP: its bytes are what is pinned, not its sense; the real one is 2–5 KB (§3.6).
        const val CALL_SDP = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n"

        // A styled fixture's body (160 units) and its spans, normalised: bold and italic overlapping at the front (an
        // eighteen-unit italic, a two-byte entry), monospace 128 units on (a two-byte delta), a short strike after it.
        val STYLED_BODY =
            (
                "Bold and italic overlap here, then a long stretch of plain words follows so that the next span " +
                    "sits more than 128 units on: run make then stop."
            ).padEnd(160, '.')
        val STYLED_SPANS =
            listOf(
                StyleSpan(0, 4, BodyStyle.BOLD),
                StyleSpan(2, 20, BodyStyle.ITALIC),
                StyleSpan(130, 140, BodyStyle.MONOSPACE),
                StyleSpan(150, 152, BodyStyle.STRIKETHROUGH),
            )
        const val ABOUT =
            "Knit's frozen v1 wire: the definite-length CBOR of one fixed instance of every wire type, the raw-key " +
                "bundle probe, and the append-only language registry a chat frame's lang and reads index into. GoldenVectorTest builds each fixture and compares it with these bytes. See vectors/README.md."

        private val file by lazy { VectorFiles.read(FILE) }
        val expected: Map<String, String> by lazy {
            file.getValue("vectors").jsonObject.mapValues { it.value.jsonPrimitive.content }
        }
        val bundleEncoded: String by lazy {
            file
                .getValue("bundle")
                .jsonObject
                .getValue("encoded")
                .jsonPrimitive.content
        }
        val languageRegistry: List<String> by lazy {
            file.getValue("languageRegistry").jsonArray.map { it.jsonPrimitive.content }
        }
        val bundleNodeId: String by lazy {
            file
                .getValue("bundle")
                .jsonObject
                .getValue("nodeId")
                .jsonPrimitive.content
        }
    }
}
