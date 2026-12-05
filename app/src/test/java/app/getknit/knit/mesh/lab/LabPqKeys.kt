package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.FakeSpool
import org.junit.Assert.assertTrue

/*
 * The `pqkeys` scenarios' shared reads and waits (ADR 2026-11.d97g; `PqKeysLabTest`, `PqKeysForkLabTest`): a node booted
 * with post-quantum on, waits on a publish, a pin and a want, and what crossed a link, read off the transports' logs.
 */

/** A node with post-quantum on ([LabLimits.postQuantum]). */
internal val PQ_LIMITS = LabLimits(postQuantum = true)

/** Past a timer the scenario just stepped to: one second over. */
internal const val PQ_SLACK_MS = 1_000L

internal const val PQ_DAY_MS = 24 * 60 * 60_000L

// The node id prefix `LabTransport.sent` names a peer by.
private const val SENT_ID_CHARS = 6

/** A node with post-quantum on and no board, so no LoRa copy races the radio paths a scenario counts. */
internal suspend fun MeshLab.pqNode(
    name: String,
    spool: FakeSpool? = null,
    limits: LabLimits = PQ_LIMITS,
): LabNode = node(name, limits, spool = spool, board = false)

/** Waits for [node]'s first `pqkeys` publish to be recorded. */
internal suspend fun MeshLab.awaitPublished(node: LabNode) {
    assertTrue("${node.name} never published its pqkeys", tryAwait(1) { if (node.publishedPqKeys() != null) 1 else 0 })
}

/**
 * Waits until [node]'s owed `pqkeys` flood has gone out: `MeshManager.floodOwnPqKeysIfOwed` clears the flag after
 * `router.originate`, whose send hands the frame to every pipe it then had before returning, so a link made after this
 * is never named by that flood.
 */
internal suspend fun MeshLab.awaitFlooded(node: LabNode) {
    assertTrue("${node.name}'s pqkeys flood never went out", tryAwait(1) { if (node.pqFloodOwed()) 0 else 1 })
}

/** Waits until [holder] holds [author]'s `pqkeys` frame at [version]. */
internal suspend fun MeshLab.awaitPinned(
    holder: LabNode,
    author: LabNode,
    version: Long,
    timeoutMs: Long = MeshLab.AWAIT_MS,
) {
    val ok = tryAwait(1, timeoutMs) { if (holder.pqKeysOf(author.nodeId)?.version == version) 1 else 0 }
    assertTrue(
        "${holder.name} never pinned ${author.name}'s pqkeys at $version (holds ${holder.pqKeysOf(author.nodeId)})\n" +
            report(listOf(holder, author)),
        ok,
    )
}

/** Waits until [node]'s next pass would want [author]'s `pqkeys` at [version] ([LabNode.pqWantsNow]). */
internal suspend fun MeshLab.awaitWant(
    node: LabNode,
    author: LabNode,
    version: Long,
) {
    val ok = tryAwait(1) { if (node.pqWantsNow().any { it.n == author.nodeId && it.v == version }) 1 else 0 }
    assertTrue(
        "${node.name} never wanted ${author.name}'s pqkeys at $version: ${node.pqWantsNow()}; " +
            "holds ${node.pqKeysOf(author.nodeId)}, keeps ${node.manager.pqKeepSet().keeps(author.nodeId)}, " +
            "pqv ${node.pinned(author.nodeId)?.let { it.capabilities to it.pqv }}",
        ok,
    )
}

/** This node's published `pqkeys` version; fails when it has published none. */
internal fun LabNode.publishedVersion(): Long = checkNotNull(publishedPqKeys()) { "$name has published no pqkeys" }.version

/** The ids of the `pqkeys` frames this node handed [peer], flood copies ([relay]) or answers, in order of arrival. */
internal fun LabNode.pqKeysSentTo(
    peer: LabNode,
    relay: Boolean,
): List<String> = pqKeysSentTo(peer.nodeId, relay)

/** [pqKeysSentTo] toward a node id, for an end no [LabNode] stands behind. */
internal fun LabNode.pqKeysSentTo(
    peerId: String,
    relay: Boolean,
): List<String> =
    transport.sent.mapNotNull { line ->
        val parts = line.split(' ')
        parts[3].takeIf { parts[1] == peerId.take(SENT_ID_CHARS) && parts[2] == FrameType.PQKEYS && parts[4] == "relay=$relay" }
    }

/** The post-quantum wants this node's `keyreq`s carried to [peer], in order. */
internal fun LabNode.pqAsksTo(peer: LabNode): List<PqWant> = transport.keyAsks.filter { it.to == peer.nodeId }.flatMap { it.pq }

internal fun WireEnvelope.isPqKeys(): Boolean = WireCodec.decodeEnvelope(signed)?.type == FrameType.PQKEYS

internal fun WireEnvelope.isPqKeysFrom(node: LabNode): Boolean =
    WireCodec.decodeEnvelope(signed)?.let { it.type == FrameType.PQKEYS && it.senderId == node.nodeId } == true
