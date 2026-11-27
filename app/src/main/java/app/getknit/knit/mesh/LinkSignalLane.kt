package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.ScopeSync

/**
 * The lanes a direct link's signal ([FrameType.LINK]) may come by (`docs/DIRECT_LINKS.md` L-2-2, L-2-8; ADR 2026-10.a5yj's
 * 2026-11-26 amendment, GitLab #237): a spool's sig ([Lane.RELAY]), or its author's own sealed Bluetooth or Wi-Fi Aware link
 * to this phone, point to point ([Lane.RADIO]). Nothing else: never a copy someone relayed or handed on, a side-channel
 * page, a coordination-plane fast frame, a LoRa packet or a contact's direct link.
 *
 * One rule, asked in two places that must agree. `MeshRouter.handleInbound` asks it first, ahead of the reopen guard, the
 * ingress meter and the seen mark, so a copy from no lane never spends the id the honest copy needs (both lanes carry one
 * seal under one id, and the first copy by id wins). `InboundPipeline`'s `link` arm asks it again ahead of the open, with
 * the link's proof standing for its seal: a sealed link is always proven ([LinkSecurity.SEALED]), so a copy the router let
 * through always passes there, and the pipeline is never the stricter of the two.
 */
internal object LinkSignalLane {
    enum class Lane { RELAY, RADIO }

    /**
     * The planes a radio lane never runs on: LoRa, which makes no link, and a contact's direct link, an Internet path whose
     * stream is no radio. Every other plane that hands in a sealed link's frame is a phone radio's — Bluetooth or Wi-Fi
     * Aware on a phone; a fake or the mesh lab's radio, which stand in for one, under [TransportKind.Other].
     */
    val NOT_RADIO_KINDS: Set<TransportKind> = setOf(TransportKind.LoRa, TransportKind.DirectLink)

    /**
     * The lane a `link` copy came by, or null when it came by none. [fromNodeId] is who handed it in (a `spool:` source for
     * a sig), [onLink] whether it came off a link, so [fromNodeId] is that link's peer ([InboundFrame.onLink]), and
     * [sealed] whether that link is a phone radio's sealed one (the router reads it off the delivering link,
     * [MeshTransport.radioLinkSealed], which only a Bluetooth or Wi-Fi Aware plane, or a fake standing in for one, says;
     * the pipeline passes the proof).
     */
    @Suppress("LongParameterList") // the copy and each fact about how it arrived
    fun of(
        wire: WireEnvelope,
        env: RelayEnvelope,
        fromNodeId: String,
        kind: TransportKind,
        onLink: Boolean,
        sealed: Boolean,
    ): Lane? =
        when {
            ScopeSync.isSpoolSource(fromNodeId) -> {
                Lane.RELAY
            }

            onLink && sealed && fromNodeId == env.senderId && kind !in NOT_RADIO_KINDS && wire.ttl == 0 && !wire.relay -> {
                Lane.RADIO
            }

            else -> {
                null
            }
        }
}
