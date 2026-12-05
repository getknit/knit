package app.getknit.knit.data.peer

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * Cached profile of a peer learned from the mesh, keyed by its [nodeId]. [avatarHash] is the content
 * hash of the peer's avatar; the bytes live in the encrypted `blobs` table (see
 * [app.getknit.knit.data.blob.BlobEntity]) and are only set once the avatar payload has arrived, so a
 * non-null hash always implies the blob is present.
 *
 * [pubKey] is the peer's pinned end-to-end public-key bundle (base64; see
 * [app.getknit.knit.mesh.crypto.PublicKeyBundle]), learned from their profile frame on a
 * trust-on-first-use basis. [verified] is true once the local user has confirmed that key out of band
 * (safety number / QR). The pinned key is immutable once set — a profile advertising a different key
 * for the same nodeId is refused (it could only arise from a nodeId hash collision), so [verified]
 * stays bound to that key and is never silently inherited by a swapped-in key.
 *
 * [deviceTag] is the peer's key-independent device tag (see [app.getknit.knit.identity.DeviceTag]),
 * used only to keep a block sticky when the peer regenerates its key (and thus its nodeId).
 *
 * [protoVersion]/[capabilities] are the peer's advertised protocol version and feature bits (see
 * [app.getknit.knit.mesh.protocol.Protocol]), learned (authenticated) from their profile frame; null
 * until a profile carrying them arrives. `CAP_RATCHET` is consumed at send time (v2 DM gating); the
 * rest are diagnostics.
 *
 * [prekeyId]/[prekeyPub]/[prekeySig] are the peer's current ratchet signed prekey (verified against
 * the pinned [pubKey] before storing — see `InboundPipeline.handleProfile`), and [prekeyProfileAt] the
 * `sentAt` of the profile frame that carried it (the last-writer-wins clock for prekey updates,
 * including the null-prekey downgrade case). All null until a v2-capable profile arrives. The key
 * bytes are base64 like [pubKey] — a `ByteArray` column would break this data class's equality, which
 * Room's flow dedup relies on.
 *
 * [openToChat] is the peer's declared "open to chat" availability, as their latest profile carried it
 * (`ProfileContent.openToChat` / `ProfilePayload.openToChat`); false when their profile predates the flag.
 * A presentation field: it moves with name/status under the same last-writer-wins watermark ([updatedAt]).
 */
@Entity(tableName = "peers", indices = [Index("advertisedAvatar")])
data class PeerEntity(
    @PrimaryKey val nodeId: String,
    val name: String = "",
    val status: String = "",
    val avatarHash: String? = null,
    val pubKey: String? = null,
    val verified: Boolean = false,
    val deviceTag: String? = null,
    val protoVersion: Int? = null,
    val capabilities: Long? = null,
    val updatedAt: Long = 0L,
    val prekeyId: Int? = null,
    val prekeyPub: String? = null,
    val prekeySig: String? = null,
    val prekeyProfileAt: Long? = null,
    val openToChat: Boolean = false,
    /**
     * The Meshtastic node number of the board this peer's latest profile says they hold
     * (`ProfileContent.loraNode` / `ProfilePayload.loraNode`), or null when it named none. A presentation
     * field under the same [updatedAt] watermark; a self-asserted claim, so several peers may name one node
     * (a board that changed hands) and ingest picks the newest — see `PeerDao.findByLoraNode`.
     */
    val loraNode: Long? = null,
    /**
     * That board's Curve25519 public key (`ProfileContent.loraKey` / `ProfilePayload.loraKey`), base64 like [pubKey],
     * or null when the profile named none — a board whose number is not its key's CRC32 (pre-2.8, or no key yet), or a
     * peer on a build before this one. Advertised whether or not the board signs (#243). A presentation field under
     * the same [updatedAt] watermark; what a heard post's signature is checked against at ingest, which is what makes a
     * match verified rather than claimed — an unsigned post stays unsigned, never a mismatch.
     */
    val loraKey: String? = null,
    /**
     * When this phone last heard from the peer: the newest `sentAt` among the signed frames of theirs it has
     * accepted, never past our own clock at acceptance, kept to within six hours
     * (`app.getknit.knit.data.LabelFade.SEEN_GATE_MS`). The one reader is the name-clash fade (ADR
     * 2026-10.k8ge): a stranger not heard from for a week stops adding an alias to anyone else's label.
     * **Presentation only** — the stamp is sender-asserted and rides custody replays, so it must never feed a
     * presence tier (`ui/Reach.kt`), routing, custody or eviction. One bounded exception: `MeshcoreBoardMap` reads it to
     * stop a claimant silent for 30 days from contesting another's MeshCore key (ADR 2026-11.gsqu, Stage 4). It adds no
     * claim and no route, but it decides between two: the silent claimant leaves the map, and the live one's claim is then
     * uncontested and taught. Keeping a stale claimant "live" needs that identity's own signed frames inside the window.
     * Writes merge with `MAX`, so it never moves back.
     */
    val lastSeenAt: Long = 0L,
    /**
     * The photo this peer's newest applied profile **advertises** — decided the moment the profile is heard, bytes or
     * no bytes — beside [avatarHash], the photo that **renders** once its bytes are local and screened (ADR 2026-09.nxcq's
     * split, applied to peers by ADR 2026-11.4ckq, #258). Null with [advertisedKnown] true: the profile advertises no
     * photo. Written by every profile writer under the presentation watermark ([updatedAt]) whether or not the sender is
     * blocked (the decided hash is not presentation; the want and adopt sites read the block). The durable want: the
     * database re-arm asks for it while its bytes are not held, and a landing blob is adopted by the rows that advertise
     * it (`PeerDao.awaitingAvatar`). **Never drawn**: a surface that reads it shows a hash whose bytes may not be here.
     */
    val advertisedAvatar: String? = null,
    /**
     * Whether [advertisedAvatar] is known: false on a row no profile has written it on yet — a row from before DB v30
     * (until the start-up pass reads it from the held profile frame), or one a pushed photo created — where a push is
     * adopted as it was before the column. True once any profile writer has recorded what it advertises.
     */
    val advertisedKnown: Boolean = false,
    /**
     * The MeshCore board this peer's latest **sealed** profile claims (`ProfilePayload.meshcoreKey`, ADR 2026-11.gsqu,
     * Stage 4): canonical base64 of its 32-byte Ed25519 key, already checked by `MeshcoreKey`. Its presence is their claim
     * of the compact DM door on that board. Written only by the sealed profile writer, under the presentation watermark
     * ([updatedAt]), where absent (or a key that fails the check) clears; the cleartext writer never names it, so a
     * cleartext profile can neither set nor revert it — it rides a `copy` of the row. A routing hint for teaching our own
     * board, never what an inbound DM is attributed by. Never in a log line, a field-log line, a debug-bridge or a
     * USB-control reply: it ties this node id to a radio identity whose adverts flood publicly.
     */
    val meshcoreKey: String? = null,
    /**
     * The version of the peer's newest `pqkeys` frame as its pinned profile names it (`ProfileContent.pqv`, ADR
     * 2026-11.d97g): present exactly when that profile carries `CAP_PQ`. Written by the cleartext profile writer under the
     * presentation watermark ([updatedAt]) beside [capabilities]; the sealed writer never names it. The want set reads it
     * (a held frame older than it is asked for); a missing one reads as 0. Raw, never clamped: a `pqv` past our clock's
     * skew window wants nothing until the clock passes it.
     */
    val pqv: Long? = null,
) {
    /**
     * The generated form with [meshcoreKey] said only as set or unset: a row printed anywhere — a test failure, a log line
     * someone adds later — must not put this node id beside its MeshCore radio identity (ADR 2026-11.gsqu, Stage 4).
     */
    override fun toString(): String =
        "PeerEntity(nodeId=$nodeId, name=$name, status=$status, avatarHash=$avatarHash, pubKey=$pubKey, verified=$verified, " +
            "deviceTag=$deviceTag, protoVersion=$protoVersion, capabilities=$capabilities, updatedAt=$updatedAt, " +
            "prekeyId=$prekeyId, prekeyPub=$prekeyPub, prekeySig=$prekeySig, prekeyProfileAt=$prekeyProfileAt, " +
            "openToChat=$openToChat, loraNode=$loraNode, loraKey=$loraKey, lastSeenAt=$lastSeenAt, " +
            "advertisedAvatar=$advertisedAvatar, advertisedKnown=$advertisedKnown, " +
            "meshcoreKey=${if (meshcoreKey != null) "set" else "unset"}, pqv=$pqv)"
}
