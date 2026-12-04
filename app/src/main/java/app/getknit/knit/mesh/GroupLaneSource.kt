package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.WireEnvelope

/**
 * The source a frame off a group call's Wi-Fi Direct lane is handed to the router under (ADR 2026-12.fc65): `lane:` and
 * the host's node id, never the frame's sender, as a spool's pull is handed under its own source (`ScopeSync`). So a
 * lane frame spends the lane's own walkie bucket and never its sender's, is never read as radio or presence evidence
 * (`TalkRadioPaths`, `isRelayedRadioEvidence`), and is never an overhear for a pending relay.
 */
object GroupLaneSource {
    private const val PREFIX = "lane:"

    /** The source for frames off the lane whose host is [hostId]. */
    fun of(hostId: String): String = PREFIX + hostId

    /** Whether [fromNodeId] is a lane's source rather than a link peer. */
    fun isLaneSource(fromNodeId: String): Boolean = fromNodeId.startsWith(PREFIX)
}

/**
 * A group call's Wi-Fi Direct lane as the call's wiring hands it to the mesh (ADR 2026-12.fc65): whether it carries this
 * phone's call frames now, whether this phone bridges, who is on it, and where frames go down it.
 */
interface GroupLanePort {
    /** A lane carries this phone's call frames now. */
    val up: Boolean

    /** This phone bridges members off the lane: every call frame it takes goes out on the radios once, hop spent. */
    val bridging: Boolean

    /** The lane's roster as the host last sent it. */
    val onLane: Set<String>

    /** A call frame down the lane. */
    fun send(wire: WireEnvelope)

    /** [sender]'s verified frame came straight off a radio link of its own. */
    fun onHeardDirect(sender: String)

    /** A copy of [sender]'s frame came over the lane (before the dedup). */
    fun onLaneFrame(sender: String)

    /** [sender]'s beacon (or invite) reached this phone over a radio: a host answers one off its lane with its invite. */
    fun onHereHeard(sender: String)

    /**
     * Whether [sender] is a member of the session this lane serves (its roster less departed, blocked and unaccepted
     * members): what a radio copy needs before the lane takes it when the pipeline's verdict on its frame is not in hand —
     * its cast came first (ADR 2026-12.f92p). Fails closed.
     */
    fun admits(sender: String): Boolean = false
}
