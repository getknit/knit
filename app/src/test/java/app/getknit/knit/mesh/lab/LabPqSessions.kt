package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import org.junit.Assert.assertTrue

/*
 * The post-quantum session scenarios' shared reads and waits (ADR 2026-11.d97g; `PqSessionLabTest`, `PqReRootLabTest`,
 * `PqOwedResetLabTest`): a pair switched to post-quantum by a restart, one root on both sides, a session row's fields, what
 * a held DM frame carries (its init's kind, its reset flag), read off the wire, and a side restored from before its pin.
 */

/**
 * A post-quantum node whose downgrade gates run on the lab clock ([LabLimits.downgradeOnLabClock]), with its periodic re-offer
 * round a day apart: the cases poke that round themselves ([LabNode.reoffer]) after a jump, and a periodic round that read
 * the clock just before one would claim the owed frame while the case's own round ran. No case waits on the periodic round.
 */
internal val PQ_LAB_CLOCK = PQ_LIMITS.copy(downgradeOnLabClock = true, reofferIntervalMs = PQ_DAY_MS)

/** Switches each node's build to post-quantum by a restart (its links go), and waits for its first publish. */
internal suspend fun MeshLab.goPostQuantum(vararg nodes: LabNode) {
    nodes.forEach {
        it.postQuantum = true
        it.restart()
        awaitPublished(it)
    }
}

/** Waits until [a] and [b] hold one post-quantum root, both confirmed; fails with both rows. */
internal suspend fun MeshLab.awaitOneRoot(
    a: LabNode,
    b: LabNode,
    timeoutMs: Long = MeshLab.AWAIT_MS,
) {
    val ok =
        tryAwait(1, timeoutMs) {
            val ra = a.ratchetRow(b)
            val rb = b.ratchetRow(a)
            val one =
                ra != null && rb != null && ra.rootIsPq && rb.rootIsPq && ra.confirmed && rb.confirmed &&
                    RatchetCrypto.rootTag(ra.root) == RatchetCrypto.rootTag(rb.root)
            if (one) 1 else 0
        }
    assertTrue("${a.name} and ${b.name} never met on one post-quantum root: ${a.rowLine(b)} / ${b.rowLine(a)}", ok)
}

/** [x] and [y] as (the smaller node id, the larger): ids compare as ASCII strings (the pqxdh contract §9). */
internal fun bySize(
    x: LabNode,
    y: LabNode,
): Pair<LabNode, LabNode> = if (x.nodeId < y.nodeId) x to y else y to x

/** The DM thread between [a] and [b], as each names it: an oracle's conversation. */
internal fun dmThreadOf(
    a: LabNode,
    b: LabNode,
): (LabNode) -> String = { n -> if (n === a) n.dmWith(b) else n.dmWith(a) }

/** The rows of [peer]'s DM thread on this node whose body is [text]. */
internal suspend fun LabNode.count(
    peer: LabNode,
    text: String,
): Int = decrypted(dmWith(peer)).count { it.second == text }

/** Whether this node's session with [peer] stands on a post-quantum root. */
internal suspend fun LabNode.rootIsPq(peer: LabNode): Boolean = ratchetRow(peer)?.rootIsPq == true

/** [peer]'s session row on this node, the fields a failed root wait reads. */
internal suspend fun LabNode.rowLine(peer: LabNode): String =
    ratchetRow(peer)?.let {
        "$name: root ${RatchetCrypto.rootTag(it.root)} pq=${it.rootIsPq} confirmed=${it.confirmed} initiator=${it.weAreInitiator} " +
            "prev=${it.prevRoot?.let(RatchetCrypto::rootTag)} prevPq=${it.prevRootIsPq} resetAt=${it.lastResetSentAt} " +
            "unreadableAt=${it.lastUnreadableResetAt} era=${it.establishedAt} se=${it.sendEpoch}"
    } ?: "$name: no row"

/** The init a DM frame carries ([initKind]): none, a classical one (v2/v3), or a post-quantum one (v4). */
internal enum class Init { NONE, CLASSICAL, PQ }

/** A DM-form chat frame: addressed, no group. */
internal fun WireEnvelope.isDm(): Boolean =
    WireCodec.decodeEnvelope(signed)?.let { it.type == FrameType.CHAT && it.group == null && it.recipientId != null } == true

/** [isDm], signed by [node]. */
internal fun WireEnvelope.isDmFrom(node: LabNode): Boolean = isDm() && WireCodec.decodeEnvelope(signed)?.senderId == node.nodeId

/** Whether this frame's envelope id is [id]. */
internal fun WireEnvelope.idIs(id: String): Boolean = WireCodec.decodeEnvelope(signed)?.id == id

/** The ratchet header of a chat frame, or null. */
internal fun WireEnvelope.header(): RatchetHeader? =
    WireCodec
        .decodeEnvelope(signed)
        ?.takeIf { it.type == FrameType.CHAT }
        ?.let { WireCodec.decodeChecked<ChatContent>(it.payload) }
        ?.enc
        ?.r

/** The init a DM frame carries, by kind; [Init.NONE] for a ratchet frame with none, null for anything else. */
internal fun WireEnvelope.initKind(): Init? {
    if (!isDm()) return null
    val r = header() ?: return null
    val init = r.init ?: return Init.NONE
    return if (init.pq == null) Init.CLASSICAL else Init.PQ
}

/** A DM from [node] carrying an init of [kind] with `FLAG_RESET`: a reset (or, v4, a re-root). */
internal fun WireEnvelope.isResetFrom(
    node: LabNode,
    kind: Init,
): Boolean = isDmFrom(node) && initKind() == kind && (header()?.flags ?: 0) and RatchetHeader.FLAG_RESET != 0

/** A v4 init with `FLAG_RESET` from [node]: a re-root (or a v4 reset). */
internal fun WireEnvelope.isReRootFrom(node: LabNode): Boolean = isResetFrom(node, Init.PQ)

/** A DM from [node] whose header carries `FLAG_RESET`, whatever its init's kind: a reset or a marker. */
internal fun WireEnvelope.isFlaggedFrom(node: LabNode): Boolean = isDmFrom(node) && (header()?.flags ?: 0) and RatchetHeader.FLAG_RESET != 0

/** This frame's envelope id, or null. */
internal fun WireEnvelope.envelopeId(): String? = WireCodec.decodeEnvelope(signed)?.id

/**
 * Restores this node from a backup made before it pinned [peer]'s post-quantum keys (the pqxdh contract §8: a peer that
 * lost its state, or restored an old backup): its ratchet tables come back empty, as every restore's do, and it holds
 * neither [peer]'s ML-DSA pin nor its `pqkeys` frame, so it is neither locked nor ready toward [peer], and its next seal
 * toward it is a classical init. [peer] still holds it locked. Its links go, as a restore's do.
 */
internal suspend fun LabNode.restoreFromBackupBeforePinning(peer: LabNode) =
    restoreFromBackup(
        inFile = {
            db.peerPqDao().deleteKeys(listOf(peer.nodeId))
            db.peerPqDao().deletePins(listOf(peer.nodeId))
        },
    )

/** Waits until every DM [a] and [b] authored to each other holds the other's ✓✓. */
internal suspend fun MeshLab.awaitTickedBothWays(
    a: LabNode,
    b: LabNode,
) {
    val landed =
        tryAwait(1) {
            val missing = a.missingAcks(a.dmWith(b), listOf(a, b)) + b.missingAcks(b.dmWith(a), listOf(a, b))
            if (missing.isEmpty()) 1 else 0
        }
    assertTrue("the ticks between ${a.name} and ${b.name} never landed", landed)
}
