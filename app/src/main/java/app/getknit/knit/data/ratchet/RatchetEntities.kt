package app.getknit.knit.data.ratchet

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine

/**
 * One DM ratchet session per peer (crypto scheme v2 — docs/FORWARD_SECRECY_RATCHET.md). Columns mirror
 * `RatchetEngine.SessionState` one-to-one; the repository maps between them. Key material lives in the
 * SQLCipher-encrypted DB — same at-rest posture as carried ciphertext and attachment keys. Sessions die
 * with a DB wipe by design (the identity + prekeys in `identity.key` survive); the reset path recovers.
 */
@Entity(tableName = "ratchet_sessions")
data class RatchetSessionEntity(
    @PrimaryKey val peerId: String,
    val confirmed: Boolean,
    val weAreInitiator: Boolean,
    val root: ByteArray,
    val prevRoot: ByteArray?,
    val prevRootWeAreInitiator: Boolean,
    val prevRootExpiresAt: Long,
    /**
     * Set exactly while [prevRoot] is our own init, abandoned unconfirmed on a lost race: that init's own
     * `establishedAt` (rule C, ADR 2026-10.4mjm). Null on every row before v29. Added by `MIGRATION_28_29`, so the
     * column sits last in a migrated table and here in a fresh one; Room matches columns by name.
     */
    val prevRootOwnInitAt: Long? = null,
    val establishedAt: Long,
    val initEphPub: ByteArray?,
    val initPkid: Int,
    val peerInitEphPub: ByteArray?,
    val peerBasePub: ByteArray?,
    val peerBaseEpoch: Int,
    val sendEpoch: Int,
    val sendEpochPub: ByteArray?,
    val sendChainKey: ByteArray?,
    val sendCount: Int,
    val sendEpochStartedAt: Long,
    val sendEpochBaseEpoch: Int,
    val sendEpochExport: ByteArray?,
    val highestPeAcked: Int,
    val lastResetSentAt: Long,
    val updatedAt: Long,
    /**
     * The post-quantum fields (ADR 2026-11.d97g, the pqxdh contract §6 and §9), added by `MIGRATION_41_42` and so last
     * here as in a migrated table: whether [root] and [prevRoot] came from a v4 init, the KEM prekey id and ciphertext of
     * our own unconfirmed v4 init (the init is rebuilt from the row on every seal), and the stamp of the last reset that
     * starts the 6 h undecryptable floor (a re-root stamps [lastResetSentAt] only). See `RatchetEngine.SessionState`.
     */
    val rootIsPq: Boolean = false,
    val prevRootIsPq: Boolean = false,
    val initKpkid: Int? = null,
    val initKct: ByteArray? = null,
    val lastUnreadableResetAt: Long = 0L,
)

/**
 * One of OUR epoch keypairs for [peerId]'s session — the peer DHs new epochs against [pub], so [priv]
 * must survive until the epoch is superseded-and-acknowledged. **Deleting these rows is the
 * forward-secrecy guarantee** (see `RatchetRepository.sweep`).
 */
@Entity(
    tableName = "ratchet_local_epochs",
    primaryKeys = ["peerId", "epoch"],
    indices = [Index("createdAt")],
)
data class RatchetLocalEpochEntity(
    val peerId: String,
    val epoch: Int,
    val priv: ByteArray,
    val pub: ByteArray,
    val createdAt: Long,
)

/**
 * One inbound epoch chain from [peerId]: the forward-only [chainKey] positioned at index [next]. The chain
 * needs no root once derived — which is what lets a superseded session root expire while its epochs keep
 * decrypting late custody re-serves — but [rootTag] names the root that derived it (`RatchetCrypto.rootTag`,
 * ADR 2026-10.gcrd): a peer's reset restarts its epoch numbering, so two eras can hold the same [epoch], and
 * only the matching root's candidate may read this row. The tag sits last in the key so the any-era lookup by
 * `(peerId, epoch)` runs on the key's index.
 */
@Entity(
    tableName = "ratchet_recv_epochs",
    primaryKeys = ["peerId", "epoch", "rootTag", "ekFingerprint"],
    indices = [Index("lastUsedAt")],
)
data class RatchetRecvEpochEntity(
    val peerId: String,
    val epoch: Int,
    val rootTag: Long,
    val chainKey: ByteArray,
    val next: Int,
    val lastUsedAt: Long,
    /**
     * The epoch-key fingerprint (session-set contract §4, revisions 4 and 34): the peer's epoch public key (`ek`) this
     * chain was derived from, its 32 bytes as they ride the header. It is part of the key, so two eras' chains for one
     * number under one root coexist: a responder that lost its state and derived the same root again from its
     * surviving prekey restarts its numbering, and the old era's row keeps opening the old era's late frames while the
     * new era's row sits beside it, until each ages out under the 48 h receive TTL. A frame whose `ek` matches neither
     * a row nor the sentinel takes a fresh derivation, which writes its own row and never replaces another.
     *
     * The empty blob ([RatchetEngine.ANY_EK]) is the "unknown, any key" sentinel, since a key column can't hold a
     * null (revision 34): every classical row (the classical engine always writes it, so its behaviour is unchanged),
     * every row from before DB v48, and every receive row a peer's §10 entry migrated but the one at `peerBaseEpoch`
     * under the current root (revision 24). Lookups read the exact key and the sentinel, the exact one first. Added by
     * `MIGRATION_47_48`'s rebuild.
     */
    val ekFingerprint: ByteArray = RatchetEngine.ANY_EK,
)

/**
 * A stored out-of-order message key (single-use; consumed on decrypt, swept after 48 h), tagged with the root
 * that derived it like [RatchetRecvEpochEntity.rootTag].
 */
@Entity(
    tableName = "ratchet_skipped_keys",
    primaryKeys = ["peerId", "epoch", "idx", "rootTag", "ekFingerprint"],
    indices = [Index("createdAt")],
)
data class RatchetSkippedKeyEntity(
    val peerId: String,
    val epoch: Int,
    val idx: Int,
    val rootTag: Long,
    val msgKey: ByteArray,
    val createdAt: Long,
    /**
     * As [RatchetRecvEpochEntity.ekFingerprint], part of the key: two eras' keys for one `(epoch, idx)` under one root
     * coexist. The sentinel on every key from before DB v48, every classical key and every key §10 migrated.
     */
    val ekFingerprint: ByteArray = RatchetEngine.ANY_EK,
)
