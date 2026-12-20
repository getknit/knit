package app.getknit.knit.data

import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.identity.PeerLabel
import app.getknit.knit.identity.PeerLabelIndex

/**
 * One emission of the cached peer table together with the collision-aware label index built over it
 * (plus this device's own name — see [PeerRepository.observeDirectory]). A ViewModel that used to
 * collect `observePeers()` collects this instead and resolves every name through [label], so two
 * peers who render to the same name come out as `Name (Alias)` on every surface at once (ADR 058).
 */
data class PeerDirectory(
    val peers: List<PeerEntity>,
    val labels: PeerLabelIndex,
    /**
     * The same universe labelled without the user's nicknames (ADR 2026-12.ak69): what a peer is called by everyone else.
     * [labels] itself when no peer has a nickname.
     */
    val publicLabels: PeerLabelIndex = labels,
    /** The user's own names for peers, by node id: on this phone's surfaces only, never on the wire. */
    val nicknames: Map<String, String> = emptyMap(),
    /**
     * The hash of the user's own photo for a peer, by node id (ADR 2026-12.zffz): on this phone's surfaces only, never on
     * the wire. Its bytes are in `peer_local_photos`, never in `blobs`.
     */
    val localFaces: Map<String, String> = emptyMap(),
) {
    /** The peer rows by node id — the `peersByNode` map every ViewModel used to build itself. */
    val byNode: Map<String, PeerEntity> by lazy { peers.associateBy { it.nodeId } }

    /** The node ids whose key the user has verified out of band — one input of `Conversations.isAccepted`. */
    val verified: Set<String> by lazy { peers.filter { it.verified }.mapTo(HashSet()) { it.nodeId } }

    /**
     * The label for [nodeId]: a cached peer's stored name, our own name for our own id, or the alias for
     * an identity this device has never pinned — discriminated whenever another known identity renders
     * to the same name.
     */
    fun label(nodeId: String): PeerLabel {
        val row = byNode[nodeId]
        return if (row != null) labels.labelFor(nodeId, row.name) else labels.labelFor(nodeId)
    }

    /**
     * The label for [nodeId] as everyone else knows it: [label] without the user's nickname (ADR 2026-12.ak69). Every
     * name that leaves the phone — a mention's text and token, a quoted reply's author — is this one's.
     */
    fun publicLabel(nodeId: String): PeerLabel {
        val row = byNode[nodeId]
        return if (row != null) publicLabels.labelFor(nodeId, row.name) else publicLabels.labelFor(nodeId)
    }

    /**
     * The hash of the face [nodeId] wears on this phone: the user's photo for them (ADR 2026-12.zffz), else the photo they
     * advertised and this phone holds ([PeerEntity.avatarHash]). What every avatar here draws; the image loader finds
     * either. Never the source of a hash that acts on the blob plane or leaves the phone: that is [publicFaceHash].
     */
    fun faceHash(nodeId: String): String? = localFaces[nodeId] ?: byNode[nodeId]?.avatarHash

    /** The photo [nodeId] wears for everyone else: their own, held and screened, never the user's local one. */
    fun publicFaceHash(nodeId: String): String? = byNode[nodeId]?.avatarHash

    /** Whether the user gave [nodeId] a photo of their own. */
    fun hasLocalFace(nodeId: String): Boolean = nodeId in localFaces

    /** The user's nickname for [nodeId], or null when it has none. */
    fun nickname(nodeId: String): String? = nicknames[nodeId]

    /**
     * The texts a received mention of [nodeId] is drawn under, [publicLabel]'s first (ADR 2026-11.p6dk): a sender writes
     * the name everyone knows, never this phone's nickname (ADR 2026-12.ak69); same name rule as [publicLabel].
     */
    fun mentionTexts(nodeId: String): List<String> {
        val row = byNode[nodeId]
        return if (row != null) publicLabels.mentionTexts(nodeId, row.name) else publicLabels.mentionTexts(nodeId)
    }

    /** Another person's [text] as names are shown now: blank while Content filtering hides it (ADR 2026-11.y4pc). */
    fun shown(text: String): String = labels.shown(text)

    /** A group's stored [name] as group names are shown now: blank while Content filtering hides it. */
    fun shownGroup(name: String): String = labels.shownGroup(name)

    companion object {
        /** No peers, nothing discriminated — the state before the first emission. */
        val EMPTY = PeerDirectory(emptyList(), PeerLabelIndex.EMPTY)
    }
}
