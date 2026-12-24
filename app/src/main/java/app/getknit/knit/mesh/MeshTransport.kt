package app.getknit.knit.mesh

import androidx.annotation.WorkerThread
import app.getknit.knit.mesh.lora.BoardKind
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File

/**
 * A directly-connected mesh neighbor, identified by its node id. [protoVersion]/[capabilities] are the
 * peer's advertised protocol version and feature bits parsed from the endpoint-info advert (Wi-Fi Aware
 * `serviceSpecificInfo` / the BLE service-data payload; see
 * [app.getknit.knit.mesh.protocol.Protocol]); they default to 0 (unknown) for a bare/legacy peer and in
 * the non-radio fakes. They are an unauthenticated routing hint, never a trust input.
 */
data class Peer(
    val nodeId: String,
    val protoVersion: Int = 0,
    val capabilities: Long = 0L,
)

/**
 * Coarse health of the radio layer, surfaced to the UI so "no neighbors because the radio can't run"
 * is distinguishable from "no neighbors nearby" — and, within that, so an *actionable* radio-off state
 * is distinguishable from a transient fault:
 * - [Healthy]: the radio is attached and advertising/discovering.
 * - [ForegroundOnly]: the radio is on and attached, but the OS lets it discover only while Knit is on
 *   screen — on API 29-32 Wi-Fi Aware publish/subscribe are gated on the foreground-only location app-op,
 *   and a service started off screen (a boot, a sticky restart) holds no background exemption for it (ADR
 *   2026-09.535d). Not a fault: whatever was up stays up, and opening Knit lifts it for the rest of the
 *   session. Bluetooth reads it too on API 30, where the scan is gated on the same app-op (GitHub #72). Ranked
 *   between [LocationOff] and [Degraded] by the composite.
 * - [LocationOff]: the radio is on, but the phone's Location switch is off, and API 29-30 give a Bluetooth scan
 *   no results without it (GitHub #72). The plane still advertises and still takes a peer's dial; it finds nobody
 *   itself. The switch is the user's to flip, so the UI names it. Ranked just below [Healthy] by the composite.
 * - [Degraded]: the radio is on but the last advertise/discover/attach attempt failed — typically
 *   because another app (e.g. Quick Share) has seized it. Usually self-heals; a mesh restart may help.
 * - [Unavailable]: the radio is switched off (the user turned Wi-Fi/Bluetooth off, or airplane mode is
 *   on) or absent — nothing the app can do but wait for the user to turn a radio back on. The UI turns
 *   this into an actionable "turn on Wi-Fi or Bluetooth" hint rather than a generic failure.
 */
enum class TransportHealth { Healthy, LocationOff, ForegroundOnly, Degraded, Unavailable }

/**
 * Which physical radio a [MeshTransport] drives. [CompositeMeshTransport] tags each child with it so the
 * Diagnostics screen can attribute a peer/count to Bluetooth vs Wi-Fi Aware vs LoRa, and stamps it on every
 * [InboundFrame] it merges ([InboundFrame.kind]) so the delivery path can record which plane a frame arrived
 * on (`DeliveryPlane` — a presentation fact only; carry, relay and convergence never read it, ADR 019/040).
 * [Other] is the default for fakes / the demo transport, which have no real radio. [DirectLink] is no radio at all:
 * a contact's direct Internet link (`mesh/inet/DirectLinkTransport`, ADR 2026-10.a5yj), never nearby, never met.
 */
enum class TransportKind { Bluetooth, WifiAware, LoRa, Other, DirectLink }

/**
 * What protects one live link's bytes, for the Diagnostics screen's chip on a node row (ADR 2026-11.8mhs). Presentation
 * only: nothing routes, sends, relays or custodies by it, and a peer's claim never sets it — each is what this phone's
 * own end of the link runs on.
 * - [SEALED]: every byte after the handshake rides the link seal (`SealedLinkSocket`), or a direct link's lane, which is
 *   always AES-GCM (`mesh/inet/LinkLane`). A sealed radio link is proven too.
 * - [PROVEN]: plain bytes, but the handshake proved the peer's key (ADR 2026-11.264w): an older build without the seal.
 * - [LEGACY]: plain and unproven, an older build without either.
 */
enum class LinkSecurity { SEALED, PROVEN, LEGACY }

/**
 * A per-radio status line for the Diagnostics screen, produced by [CompositeMeshTransport.statuses]. [linked]
 * is the count of live data-path links right now (≤1 for Wi-Fi Aware's ephemeral NDP, up to the link budget
 * for Bluetooth); [nearby] is the smoothed coordination-plane [MeshTransport.reachable] count. [contended] is
 * this radio's [MeshTransport.radioContended] (Bluetooth: A2DP streaming, never call audio), shown as a diagnostic flag;
 * [initiatorHeld] is its [MeshTransport.initiatorHeld] (Wi-Fi Aware has stopped starting data paths from this
 * phone), shown as a flag and a Diagnostics section with the way back. [switchedOff] is its
 * [MeshTransport.switchedOff]: Knit itself has the plane off (the Settings switch, low-power mode, or a debug build's
 * switch), so its [TransportHealth.Unavailable] is not a radio the user turned off and asks nothing of them (ADR
 * 2026-10.d44b). [dormant] is its [MeshTransport.dormant]: the plane is up but detached because no phone that could use
 * it is near (GitHub #44) — idle, not off, and its health says nothing worse for it. [blindedAdvert] is its
 * [MeshTransport.advertBlinded]: the advert on air carries a rotating tag rather than the node id (ADR 2026-11.xp6d).
 * [boardKind] is a LoRa child's board kind (ADR 2026-11.gsqu, Stage 2), null for every other radio: every board kind is
 * its own child under the one [TransportKind.LoRa], so the field log and Diagnostics key a LoRa line by both.
 */
data class TransportStatus(
    val kind: TransportKind,
    val health: TransportHealth,
    val linked: Int,
    val nearby: Int,
    val contended: Boolean = false,
    val initiatorHeld: Boolean = false,
    val switchedOff: Boolean = false,
    val dormant: Boolean = false,
    val blindedAdvert: Boolean = false,
    val boardKind: BoardKind? = null,
)

/** Shared "never contended" default for [MeshTransport.radioContended], so a transport without the signal
 *  allocates nothing (only the Bluetooth plane overrides it). */
internal val NOT_CONTENDED: StateFlow<Boolean> = MutableStateFlow(false)

/** Shared "never held" default for [MeshTransport.initiatorHeld] (only the Wi-Fi Aware plane overrides it). */
internal val NEVER_HELD: StateFlow<Boolean> = MutableStateFlow(false)

/** Shared "never switched off" default for [MeshTransport.switchedOff] (only `SwitchableTransport` overrides it). */
internal val NEVER_SWITCHED_OFF: StateFlow<Boolean> = MutableStateFlow(false)

/** Shared "never dormant" default for [MeshTransport.dormant] (only the Wi-Fi Aware plane overrides it). */
internal val NEVER_DORMANT: StateFlow<Boolean> = MutableStateFlow(false)

/** Shared empty default for [MeshTransport.awareCandidatesNear] / [MeshTransport.awareCandidatesHeard]. */
internal val NO_AWARE_CANDIDATES: StateFlow<Set<String>> = MutableStateFlow(emptySet())

// [MeshTransport.freeLinked]'s default: a transport that makes no direct links holds no free one.
private val NO_FREE_LINKS: StateFlow<Set<String>> = MutableStateFlow(emptySet())

/** Shared "no live link" default for [MeshTransport.linkSecurity]: a plane that makes no link names none. */
internal val NO_LINK_SECURITY: StateFlow<Map<String, LinkSecurity>> = MutableStateFlow(emptyMap())

/** Shared "never blinded" default for [MeshTransport.advertBlinded] (only the Bluetooth plane overrides it). */
internal val NEVER_BLINDED: StateFlow<Boolean> = MutableStateFlow(false)

/** Shared "no newcomer watch" default for [MeshTransport.seesNewcomers]: a plane that does not say so never counts. */
internal val SEES_NO_NEWCOMERS: StateFlow<Boolean> = MutableStateFlow(false)

/**
 * A frame received from a neighbor: the verbatim [wire] (its [WireEnvelope.signed]/[WireEnvelope.sig]
 * are forwarded byte-for-byte on relay) plus the already-decoded [envelope] (so the router and delivery
 * paths don't each re-decode it), tagged with the neighbor it arrived from and the radio it arrived over.
 *
 * [kind] is stamped by [CompositeMeshTransport] as it merges its children — the one place that knows which
 * child emitted the frame (`FramedLink` is shared by Bluetooth and Wi-Fi Aware and cannot tell) — so a
 * transport constructs frames without it and the default [TransportKind.Other] holds for fakes and the demo
 * transport. Read only by the delivery path to record the plane a message arrived on, and by the indirect-reach
 * tracker to leave LoRa out of it (ADR 2026-10.fw8g); never by routing.
 */
data class InboundFrame(
    val wire: WireEnvelope,
    val envelope: RelayEnvelope,
    val fromNodeId: String,
    val kind: TransportKind = TransportKind.Other,
    // It came in on a link — an L2CAP channel, a Wi-Fi Aware data path or a direct link, all a [app.getknit.knit.mesh.link.FramedLink]
    // — so [fromNodeId] is that link's peer, not a name the frame gave itself (ADR 2026-11.264w). False for a side-channel
    // page, a hop-less fast frame, a LoRa packet and a spool pull. The unsigned blob control is acted on only when true.
    val onLink: Boolean = false,
    // The link that delivered it proved [fromNodeId] (both ends carry the link proof, the link is sealed, or it is a
    // contact's direct link): only then may custody count that peer as the frame's source (the custody-carry-policy
    // contract's §3). Stamped by the child at its emit site; false for every off-link arrival and an older peer's link.
    val proven: Boolean = false,
    // The delivering link's identity, opaque and compared with `===` ([MeshTransport.linkToken]); null when unknown.
    val link: Any? = null,
)

/** What a transferred file is, so the receiver can route an avatar apart from a chat attachment. */
enum class FileKind(
    val wire: String,
) {
    AVATAR("AVATAR"),
    ATTACHMENT("ATTACHMENT"),
    ;

    companion object {
        /**
         * Resolve an on-wire file-header `kind` token to a [FileKind]. The token is an explicit literal
         * (frozen for peer interop), NOT the enum constant name — so R8 obfuscation may rename the constants
         * without moving the JSON file-header sidecar. Unknown tokens fall back to [ATTACHMENT] (route as a
         * chat attachment, never an avatar) — the same safe default the prior `valueOf(...)` read used.
         */
        fun fromWire(token: String): FileKind = entries.firstOrNull { it.wire == token } ?: ATTACHMENT
    }
}

/**
 * Metadata sent alongside a file so the receiver can identify it: [kind] (avatar vs attachment),
 * [key] (the blob's content hash, an avatar's too), and the file's [mime] type.
 *
 * [offset] is the first byte to send: the asker already holds the ones before it from a transfer a link drop cut
 * off (work item #116, ADR 2026-10.wtyc). 0 sends the whole file, as every send did before.
 *
 * [fastOnly] is the asker's `blobreq` saying it takes these bytes over a fast route only (ADR 2026-10.js2p): the
 * composite sends them over a live Wi-Fi Aware link, over a contact's direct Internet link when that is the asker's only
 * link (ADR 2026-10.a5yj), or over a Wi-Fi Aware link it raises for them, and otherwise drops them, never handing them to
 * the Bluetooth link. A send that `sendFile` accepted and then dropped that way calls [onDropped], so the
 * holder forgets the serve and answers the asker's next query truthfully rather than SENDING for a copy that went
 * nowhere. Local to this node: nothing here rides the link.
 */
data class FileMeta(
    val kind: FileKind,
    val key: String,
    val mime: String,
    val offset: Long = 0,
    val fastOnly: Boolean = false,
    val onDropped: (() -> Unit)? = null,
)

/**
 * A file received from a neighbor, already saved at [path], tagged with its [FileMeta] fields. [resumedFrom] is
 * the byte the stream started at when it was the rest of a cut transfer, spliced onto the prefix this node kept
 * ([PartialBlobs]); 0 for a whole file. A spliced file that fails its hash check drops that prefix (#116).
 */
data class ReceivedFile(
    val fromNodeId: String,
    val path: String,
    val kind: FileKind,
    val key: String,
    val mime: String,
    val resumedFrom: Long = 0,
    // The plane the bytes crossed, stamped by the composite as on [InboundFrame.kind]: a file off a contact's direct
    // link writes its proof of a hold under that link's plane (`MeshManager.watchIncomingFiles`, ADR 2026-10.a5yj).
    val via: TransportKind = TransportKind.Other,
)

/**
 * A copy of a file being fed to a neighbour on a link whose feeds share one pace budget, as the link reads it
 * ([MeshTransport.fileFeed], ADR 2026-10.nsr7). [etaMs] is how long the rest should take, by the rate the receiver's
 * progress reports measured or, before the first, by the pace; null while the copy is queued and its pace not known.
 * [live] is false once the feed stalled (no progress, or no write, for the stall window) or ran past the deadline its
 * first measurement set: a feed that is not live holds no parked ask. [measured] says [etaMs] came from the receiver.
 */
data class FileFeed(
    val etaMs: Long?,
    val live: Boolean,
    val measured: Boolean = false,
    // How soon [live] can next flip on its own (a stall or a deadline coming due), so a holder polls then and not every
    // second; null when nothing is due.
    val recheckMs: Long? = null,
)

/**
 * A receiver's note on a file streaming in ([MeshTransport.fileProgress], ADR 2026-10.nsr7): from [from], under [key],
 * [held] bytes of it (the whole length so far, a kept prefix included) [ms] after its header arrived.
 */
data class FileProgress(
    val from: String,
    val key: String,
    val held: Long,
    val ms: Long,
)

/**
 * A file streaming in on a live link right now (#115): its [key], the [bytes] in so far, and the [total] its
 * sender declared in the `FILE_HEADER` — null from a build that predates the field. The total is a label, never
 * a bound (the link holds its own ceiling); one the bytes have overrun is no total at all, so [fraction] is null
 * and the bubble shows the bytes alone.
 */
data class ArrivingFile(
    val key: String,
    val bytes: Long,
    val total: Long?,
) {
    /** The share in so far, 0..1, or null when there is no total to hold the bytes against. */
    val fraction: Float?
        get() = total?.takeIf { it > 0 && bytes <= it }?.let { bytes.toFloat() / it }
}

/**
 * How a file from a neighbour would most likely reach us ([MeshTransport.bulkRouteTo]): [Linked] when a
 * high-throughput plane (Wi-Fi Aware) holds a live link to it now, [Reachable] when that plane sees it but holds no
 * link (a holder serving a large attachment arms one and waits for it, `CompositeMeshTransport.sendFile`), else
 * [None]. `BlobExchange` orders its first ask by it (ADR 2026-10.f7gg); nothing routes on it.
 */
enum class BulkRoute { Linked, Reachable, None }

/** One entry per key; when two links stream the same blob, the copy furthest along is the one that counts. */
fun Iterable<ArrivingFile>.furthestByKey(): Map<String, ArrivingFile> =
    groupingBy { it.key }.reduce { _, kept, other -> if (other.bytes > kept.bytes) other else kept }

/**
 * A store-and-forward digest received from a neighbor: the message [ids] it currently holds in custody, so we
 * push back only the frames it lacks (see [MeshTransport.sendDigest] / `ForwardSync.onDigest`).
 */
data class ReceivedDigest(
    val fromNodeId: String,
    val ids: List<String>,
    // The plane the digest crossed, stamped by the composite: the answer to one off a contact's direct link is filtered
    // by that link's [PairView], whatever the radios hold by the time it is answered.
    val via: TransportKind = TransportKind.Other,
    // The link that delivered it proved [fromNodeId] ([InboundFrame.proven]): only a proven digest feeds custody's carry
    // ledger and has a memo (the custody-carry-policy contract's §3 and §6). An unproven one is answered and leaves
    // nothing behind, since its node id is only a claim. Stamped by the child that emitted it.
    val proven: Boolean = false,
    // The delivering link's identity, opaque and compared with `===` ([MeshTransport.linkToken]); null when unknown.
    val link: Any? = null,
)

/**
 * The plane [kind] and the link [link] that would carry a send to a peer now ([MeshTransport.carrier]): what custody's memo
 * stamps a release with, so the release stops being pending when that link ends (the custody-carry-policy contract's §6).
 * [link] is opaque and compared with `===`; null when the plane names no link object.
 */
class LinkCarrier(
    val kind: TransportKind,
    val link: Any?,
    // Whether [link] proved the peer's node id ([MeshTransport.linkProven]): only a round over such a link leaves a pending
    // release or a credited hand-off behind (§3, §6), whatever the digest it answers proved.
    val proven: Boolean = false,
    // What [link] holds for the peer now, read in the same read as [link] so the counts are that link's; null when the
    // plane can't say, which custody answers with the first round of each digest and no other (§2).
    val outbound: LinkOutbound? = null,
)

/**
 * What a link holds for one peer and has not sent ([LinkCarrier.outbound]): what custody cuts its next round on (the
 * custody-carry-policy contract's §2, release on drain). Sender-local; nothing here moves a byte on the wire.
 */
class LinkOutbound(
    // Frames, keys and digests accepted for the peer and not yet sent, whoever queued them: the link's own queue plus the
    // buffer below it, estimated where the plane can't see it. A file's own bytes are never counted. [NOT_DRAINING] once
    // the link's writer has ended, so a link that is going away is never read as drained.
    val unwritten: Long,
    // The rate the plane's estimate of the buffer below drains at, bytes a second, so custody can tell when [unwritten]
    // will be under a round; null when the plane counts everything it holds, and signals [MeshTransport.outboundDrained].
    val drainBytesPerSec: Long? = null,
    // A file to or from the peer is queued or streaming on this link and the blob plane doesn't count it stalled: a round
    // then carries only frames addressed to the peer, with their keys (§2, "a file comes first").
    val fileMoving: Boolean = false,
) {
    companion object {
        /** What [unwritten] reads once the link's writer ended: past any round, and safe to add an estimate to. */
        const val NOT_DRAINING = Long.MAX_VALUE / 2
    }
}

/**
 * What a contact's direct link may carry to and from one peer, as one snapshot of its rule (`mesh/inet/LinkPairFilter`,
 * ADR 2026-10.a5yj): so a digest, the frames pushed against it and the link's own drops agree. [admits] is a frame's
 * verdict (a blob control frame is never admitted by it); [admitsBlob] is a blob's, by its conversation's addressees.
 */
interface PairView {
    fun admits(env: RelayEnvelope): Boolean

    suspend fun admitsBlob(hash: String): Boolean
}

/**
 * Abstraction over the radio layer that discovers neighbors and exchanges [WireEnvelope] frames with
 * them. Implemented by [app.getknit.knit.mesh.wifiaware.WifiAwareTransport] (Wi-Fi Aware / NAN) and
 * [app.getknit.knit.mesh.bluetooth.BluetoothMeshTransport] (Bluetooth LE), run **simultaneously** by
 * [CompositeMeshTransport]; keeping the rest of the app behind this interface is what lets the two planes
 * compose — and another sibling transport drop in — without touching orchestration.
 */
@Suppress("TooManyFunctions") // the radio seam is inherently wide: lifecycle + sends + files + cross-plane hints
interface MeshTransport {
    /**
     * Currently-connected neighbors — the peers we hold a live data-path link to *right now*. Under the
     * Wi-Fi Aware cue-driven transport this is at most one and flaps as ephemeral syncs come and go, so it
     * is the routing target for [send]/[sendFile] and the sync-on-contact hooks, **not** a UI signal; use
     * [reachable] for "who's nearby".
     */
    val neighbors: StateFlow<Set<Peer>>

    /**
     * Smoothed "who's nearby" set for the UI: peers seen recently over the coordination plane (discovery +
     * cues), which does not require a data path — so it stays steady while [neighbors] flaps through
     * ephemeral data-path syncs. Defaults to [neighbors] for transports (fakes, demo) that don't
     * distinguish the two.
     */
    val reachable: StateFlow<Set<Peer>> get() = neighbors

    /**
     * The peers this short-range plane hears close enough to corroborate that they are physically present — a subset
     * of [reachable], which a long-reach PHY widens past a sibling's range (Bluetooth's Coded PHY holds a peer from one
     * advert at −101 dBm, far past a Wi-Fi Aware NDP). [CompositeMeshTransport] pushes the short-range siblings' sets
     * to each child through [onForeignNear]; the Wi-Fi Aware wedge watchdog's process kill reads it (ADR 2026-09.9dnk).
     * Defaults to [reachable] for a transport whose reach is its range.
     */
    val near: StateFlow<Set<Peer>> get() = reachable

    /**
     * Coarse radio health: [TransportHealth.Degraded] when Quick Share seizes the radios (on but failing),
     * [TransportHealth.Unavailable] when the radio is switched off (Wi-Fi/Bluetooth off or airplane mode).
     */
    val health: StateFlow<TransportHealth>

    /**
     * True if this transport has a **coordination plane** — a small best-effort message channel that reaches
     * neighbors with no data path (Wi-Fi Aware cues, the BLE side channel's advertising pages) — so
     * [CompositeMeshTransport] routes the fast path ([fastFanout]/[fastSend]) here rather than turning it
     * into a plain [send]. A transport whose reliable [send] rides persistent links and declares this
     * (Bluetooth) sends that link copy itself inside [fastFanout]/[fastSend], side channel or not.
     */
    val hasFastPlane: Boolean get() = false

    /**
     * Which physical radio this transport is — so a merged [CompositeMeshTransport] can attribute peers and
     * counts to Bluetooth vs Wi-Fi Aware vs LoRa for the Diagnostics screen, and stamp [InboundFrame.kind] so
     * the delivery path can record the plane a message arrived on. Never a routing input. Defaults to
     * [TransportKind.Other]; only the real radio transports override it.
     */
    val kind: TransportKind get() = TransportKind.Other

    /**
     * True for a transport whose data path is high-throughput relative to its siblings (a Wi-Fi Aware NDP
     * moves megabytes in well under a second; Bluetooth's L2CAP CoC takes seconds-to-minutes), so
     * [CompositeMeshTransport] can prefer it for **large file payloads** ([FileKind.ATTACHMENT] blobs) while
     * frames, digests, and avatars keep the normal preference order. A routing capability, deliberately
     * distinct from [kind] (which never steers routing). Default false; only Wi-Fi Aware overrides it.
     */
    val highThroughput: Boolean get() = false

    /**
     * Whether a sighting on this transport implies the peer is **physically near** (BLE/NAN range), so a
     * sibling plane may act on its sets — the Bluetooth scan-boost chase and the attachment-upload deferral read
     * its [reachable], and the Wi-Fi Aware wedge watchdog's "owed peer genuinely nearby" corroboration reads its
     * narrower [near] (a Coded-PHY advert keeps a peer reachable far past an NDP's range, ADR 2026-09.9dnk).
     * A long-range plane (LoRa, whose peer may be kilometres away) overrides this to false so those siblings
     * ignore its sightings; [CompositeMeshTransport] excludes non-short-range children from every foreign set
     * and from [CompositeMeshTransport.shortRangeReachable]. A routing/semantics flag, deliberately distinct
     * from [kind] (which never steers routing). Default true — only a long-range transport overrides it.
     */
    val shortRange: Boolean get() = true

    /**
     * Whether this plane rides the Internet rather than a radio — a contact's direct link (ADR 2026-10.a5yj). Such a
     * plane is never what the "radios off" header or the mesh's health speaks for: [CompositeMeshTransport] leaves it out
     * of [health], so a live link never hides radios the user turned off, and out of its short-range sets with
     * [shortRange] false. Default false.
     */
    val viaInternet: Boolean get() = false

    /**
     * Whether this transport's radio is contended by another user of the same radio — for Bluetooth, A2DP audio
     * streaming (`BtAudioState.Streaming`) and nothing else: call audio on a headset (SCO, LE Audio) does not set it,
     * though the Bluetooth plane's own back-offs read that too (`BluetoothAudioMonitor.contended`, #362). Read by the
     * Wi-Fi Aware plane's ICM rule (`NanIcmPolicy`, wired in `di/MeshModule`, ADR 2026-10.486r) and shown in the
     * Diagnostics transport row; no transport gates its connections on it. Defaults to never contended
     * ([NOT_CONTENDED]); only the Bluetooth plane overrides it.
     */
    val radioContended: StateFlow<Boolean> get() = NOT_CONTENDED

    /**
     * Whether this transport has stopped **initiating** data paths because doing so kept costing the phone
     * its own Wi-Fi (`mesh/wifiaware/NanInitiatorPolicy`, ADR 2026-09.m8kc, work item #78). Diagnostic-only:
     * the plane is still [TransportHealth.Healthy] — discovery, cues, the responder and the fast plane run,
     * and nearby phones can still connect to this one. Surfaced in the Diagnostics transport row with
     * [releaseInitiatorHold] as the way back. Defaults to never held ([NEVER_HELD]); only Wi-Fi Aware overrides it.
     */
    val initiatorHeld: StateFlow<Boolean> get() = NEVER_HELD

    /**
     * Whether Knit itself has this plane switched off — low-power mode or a debug build's switch, applied by
     * `SwitchableTransport` (ADR 2026-10.d44b). The plane then reads [TransportHealth.Unavailable] like a radio the
     * user turned off, and this is what tells the two apart, so no surface asks the user to turn on a radio that is
     * on. Defaults to never ([NEVER_SWITCHED_OFF]).
     */
    val switchedOff: StateFlow<Boolean> get() = NEVER_SWITCHED_OFF

    /**
     * Whether this plane is up but **detached** on purpose because nothing nearby could use it — Wi-Fi Aware's dormancy
     * (`mesh/wifiaware/NanDormancyPolicy`, GitHub #44): attached Aware costs a screen-on phone about two thirds of its
     * Wi-Fi throughput. Not [switchedOff]: the plane wakes by itself for a phone that can use it, and its health reads
     * Healthy unless the radio is off by evidence. Carried as [TransportStatus.dormant]. Defaults to never
     * ([NEVER_DORMANT]); only Wi-Fi Aware overrides it, and `SwitchableTransport` passes its child's through.
     */
    val dormant: StateFlow<Boolean> get() = NEVER_DORMANT

    /**
     * What protects each live link this plane holds right now, by the peer's node id ([LinkSecurity], ADR 2026-11.8mhs):
     * one entry per link, gone with the link. Diagnostic-only: the Diagnostics screen's chip on a node row; nothing
     * routes, sends or custodies on it. [CompositeMeshTransport.linkSecurity] merges the children by kind. Defaults to
     * none ([NO_LINK_SECURITY]); the planes that make links override it.
     */
    val linkSecurity: StateFlow<Map<String, LinkSecurity>> get() = NO_LINK_SECURITY

    /**
     * Whether the advert this plane has on air now carries a rotating tag instead of the node id (ADR 2026-11.xp6d): what
     * is aired, never what the build or a switch asks for. Diagnostic-only, carried as [TransportStatus.blindedAdvert].
     * Defaults to never ([NEVER_BLINDED]); only the Bluetooth plane overrides it.
     */
    val advertBlinded: StateFlow<Boolean> get() = NEVER_BLINDED

    /**
     * The peers this short-range plane has positive evidence can run Wi-Fi Aware, heard **near** enough to be worth
     * waking a dormant Aware plane for (the Bluetooth plane: a service-data advert whose flags carry `FLAG_AWARE`,
     * GitHub #44). A subset of [awareCandidatesHeard]. [CompositeMeshTransport] pushes the union of the siblings' sets
     * through [onForeignAwareCandidates]. Default empty: a plane that cannot tell never names one.
     */
    val awareCandidatesNear: StateFlow<Set<String>> get() = NO_AWARE_CANDIDATES

    /**
     * As [awareCandidatesNear], but every candidate this plane still **hears**, with a linger long enough that a peer
     * heard in every scan window never drops out between them: what keeps a dormant-able Aware plane attached. Default
     * empty.
     */
    val awareCandidatesHeard: StateFlow<Set<String>> get() = NO_AWARE_CANDIDATES

    /**
     * Whether this plane demonstrably watches for newcomers right now (Bluetooth: adapter on, started, and its last scan
     * window really ran). Wi-Fi Aware goes dormant only while some sibling says so, since that sibling is then what
     * tells it a phone came; [CompositeMeshTransport] ORs it across the short-range siblings. Default false.
     */
    val seesNewcomers: StateFlow<Boolean> get() = SEES_NO_NEWCOMERS

    /** Frames received from neighbors (after transport-level decode, before mesh dedup/relay). */
    val inbound: Flow<InboundFrame>

    /** Files received from neighbors (avatars, attachments), emitted once fully transferred and saved. */
    val incomingFiles: Flow<ReceivedFile>

    /**
     * Store-and-forward digests received from neighbors: each advertises the custody ids it holds on link-up so
     * we reply with just the frames it lacks (the data-path id-diff — see `ForwardSync.onDigest`). Default empty
     * for transports (fakes, demo) without a data path; only Wi-Fi Aware overrides it.
     */
    val incomingDigests: Flow<ReceivedDigest> get() = emptyFlow()

    /**
     * The node id of a peer whose link's own queue fell under the plane's line or emptied ([LinkCarrier.outbound]): custody
     * looks for its next round then. Conflated, emitted without suspending off the writer's thread, never from a link's
     * close. Default empty: custody then looks every `ROUND_CHECK_MS` while it has an answer open to that peer.
     */
    val outboundDrained: Flow<String> get() = emptyFlow()

    /**
     * Brings the plane up. Never on the main thread: a start registers receivers and opens server sockets, and the mesh
     * runs it on its lifecycle worker ([OffMainMeshController]).
     */
    @WorkerThread
    fun start()

    /**
     * Takes the plane down. Never on the main thread: a stop can block and touch the network (Bluetooth waits out a
     * bring-up in flight and closes its sockets, a direct link's close sends its BYE, which Android answers on the main
     * thread with `NetworkOnMainThreadException`, d2d51d75c). The mesh runs it on its lifecycle worker
     * ([OffMainMeshController]).
     */
    @WorkerThread
    fun stop()

    /** Hints the transport to rescan / reconnect now (e.g. after device motion or a heartbeat). */
    fun heal()

    /**
     * Hints that [peers] (by nodeId) are currently served by a **higher-preference** plane, so this transport
     * should not spend an on-demand data-path sync bringing up its own link to them — the other plane already
     * carries their data. It still relays/floods over any link it does hold and stays discoverable; only the
     * cue-driven sync is suppressed. When a peer leaves the set (loses the other plane), syncing to it resumes.
     * Driven by [CompositeMeshTransport] from the higher-preference children's live links. Default no-op — only
     * a transport with a scarce on-demand data path (Wi-Fi Aware) overrides it; link-based/fake transports and
     * the always-linked Bluetooth plane ignore it.
     */
    fun suppressDataPath(peers: Set<String>) {}

    /**
     * Hints that [peers] (by nodeId) were recently seen on a connected Internet spool (`ScopeSync`'s
     * `peerLiveAt`, within `SPOOL_COVER_MS`: a frame the peer itself pushed, never one of our own uploads, ADR
     * 2026-11.b9q8), so a plane with no data path of its own need not spend air on
     * a DM-form frame to them — the frame is in the spool anyway, and the spool is the reliable, free path
     * (ADR 2026-09.y5f3). A **cover** hint and nothing more: it is fed from spool presence, never from a
     * link, and must never become an election input (`LoraGatewayPolicy` reads [suppressDataPath]'s link
     * set for that). Driven by `MeshManager`; forwarded to every child by [CompositeMeshTransport]. Default
     * no-op — only the LoRa plane overrides it.
     */
    fun coveredByInternet(peers: Set<String>) {}

    /**
     * The direct contacts' presence keys (ADR 2026-11.xp6d): node id → the keys held for it, newest first (at most
     * three), as the key store lists them. The whole listing each time, on every change of the keys or of the direct
     * contacts; never logged. Driven by `MeshManager`; forwarded to every child by [CompositeMeshTransport]. Default
     * no-op — only the Bluetooth plane reads blinded adverts.
     */
    fun onPresenceKeys(keys: Map<String, List<ByteArray>>) {}

    /**
     * This phone's own current presence key, the one its advert tags derive from (ADR 2026-11.xp6d, step 5b), as the key
     * engine publishes it ([PresenceKeyEngine.ownKey]); null while there is none to air (before the session's first
     * settle, or a build that sends no keys of its own). Driven by `MeshManager`: null once before every [start], then on
     * the session the engine's value (null again until its first settle) and each change of the current generation. A
     * value equal to the one held ([OwnPresenceKey]'s equality) is no change. Never logged beyond its generation, and
     * never read from storage by a transport: what is held at a bring-up is the last value handed here. Forwarded by
     * [CompositeMeshTransport] to the Bluetooth plane alone. Default no-op: only the Bluetooth plane writes tags.
     */
    fun onOwnPresenceKey(key: OwnPresenceKey?) {}

    /**
     * A synchronous read of the own key the engine holds now ([PresenceKeyEngine.ownKey]'s value), with no dispatch
     * between the engine and the caller: what a tag about to air is checked against (step 5b). [onOwnPresenceKey]'s
     * collector is a coroutine hop behind the engine, so a fresh pair that lands inside that hop could air one reserved
     * tag under the demoted key; comparing the generation [read] answers just before airing closes it. Null exactly when
     * the feed's value is. Non-suspending, lock-free, safe from any thread. Set by `MeshManager` before every [start];
     * forwarded by [CompositeMeshTransport] to the Bluetooth plane alone. Default no-op.
     */
    fun onOwnPresenceKeySource(read: () -> OwnPresenceKey?) {}

    /**
     * Who may be sent this phone's next advert tag over a live link (`TAG_NEXT`, ADR 2026-11.xp6d, step 5b's W5):
     * [hears] answers for a node id, at the moment of each send (never cached at link-up), true when the id is neither
     * blocked nor among those who left the own key's audience while a kept generation was live
     * (`PresenceKeyPolicy.hearsTagNext`). Fast, non-suspending and safe from any thread: it reads in-memory snapshots,
     * never Room or the key engine's lock. It answers false until the session has read the block list and the engine's
     * first pass has run. Set by `MeshManager` before every [start]; forwarded by [CompositeMeshTransport] to the
     * Bluetooth plane alone. Default no-op.
     */
    fun onTagNextRecipients(hears: (nodeId: String) -> Boolean) {}

    /**
     * How the advertiser asks the key engine for a pass (ADR 2026-11.xp6d, step 5b): its tag schedule's mark stands past
     * the window's lead (a clock pushed ahead, then corrected), so a new key generation should start, and the engine's
     * pass reads the same persisted mark (`PresenceKeyPolicy.AdvanceCause.MARK`). [request] is non-suspending and
     * launches one pass on the session; the transport calls it at most once per key generation. Set by `MeshManager`
     * before every [start]; forwarded by [CompositeMeshTransport] to the Bluetooth plane alone. Default no-op.
     */
    fun onPresenceKeyPassRequester(request: () -> Unit) {}

    /**
     * Lends the Wi-Fi radio to another **same-app** role — the one-shot Wi-Fi Direct group of a direct file
     * transfer (`transfer/`). On Android 12+ two interface requests from one app carry equal priority and
     * neither evicts the other, so a transport whose radio cannot share (Wi-Fi Aware) has to let go of its
     * session first — and must stop re-attaching while the other role holds the slot, or its attach loop
     * burns `NanAttachPolicy`'s leak budget failing every 3 s. Availability never flaps for a same-app
     * hand-over, so there is no edge to recover on: [resume] is the explicit way back. Default no-op —
     * Bluetooth, LoRa and fakes ignore both.
     */
    fun pause() {}

    /** Reverse of [pause]: takes the radio back and attaches again at once, clearing any attach backoff. */
    fun resume() {}

    /**
     * The user's "Try again" for [initiatorHeld]: forgets the coincidences that held the initiator role and
     * lets the next owed sync initiate. Three more Wi-Fi drops re-hold it. Default no-op — only Wi-Fi Aware
     * has the role; [CompositeMeshTransport] fans it out to every child.
     */
    fun releaseInitiatorHold() {}

    /**
     * Reverse of [suppressDataPath]: hints that [peers] (by nodeId) are currently reachable over some **other**
     * plane's coordination layer but not necessarily linked here — cross-plane presence this transport can't see
     * itself. A radio that duty-cycles its discovery (Bluetooth) uses it to briefly boost its scan to try to catch
     * a peer another radio already sees, so a Wi-Fi Aware sighting can be promoted onto the cheaper persistent BLE
     * plane before the peer is even in BLE range. Default no-op — only the Bluetooth plane overrides it; Wi-Fi
     * Aware / fakes ignore it. Driven by [CompositeMeshTransport] from the *other* children's [reachable] sets.
     */
    fun onForeignReachable(peers: Set<String>) {}

    /**
     * Hints that [peers] (by nodeId) are heard **near** over some other short-range plane — its [near] set, a subset of
     * what [onForeignReachable] carries. Driven by [CompositeMeshTransport] from the other short-range children's
     * [near]; read by the Wi-Fi Aware wedge watchdog's corroboration, where a merely reachable peer (a far Coded
     * advert) must not corroborate a process kill (ADR 2026-09.9dnk). Default no-op.
     */
    fun onForeignNear(peers: Set<String>) {}

    /**
     * The other short-range planes' word on phones that can run Wi-Fi Aware (GitHub #44): the union of their
     * [awareCandidatesNear] ([near], what wakes a dormant Aware plane) and [awareCandidatesHeard] ([heard], what keeps
     * it attached), and the OR of their [seesNewcomers]. Driven by [CompositeMeshTransport] beside [onForeignNear];
     * LoRa is excluded as there. Default no-op — only Wi-Fi Aware overrides it.
     */
    fun onForeignAwareCandidates(
        near: Set<String>,
        heard: Set<String>,
        seesNewcomers: Boolean,
    ) {}

    /**
     * Hints that a **large file transfer** with [peer nodeId] is imminent (an attachment blob is about to be
     * requested from or served to it), so a transport with an on-demand data path (Wi-Fi Aware) may arm a
     * link bring-up even when digest parity or higher-plane suppression would otherwise skip it — in the
     * steady state a BLE-linked pair has converged digests and a suppressed NAN sync, so the fast plane's
     * NDP never exists exactly when an image needs it. Best-effort and bounded: the mark is TTL'd, respects
     * the transport's own freshness/backoff/admission gates, and never feeds recovery machinery (wedge
     * watchdog, subscribe re-arm). Must be cheap and non-blocking — callers sit on the inbound dispatch
     * path. Returns whether any on-demand plane actually armed (false ⇒ don't wait for a link that won't
     * come). Default no-op false — a link-based transport (Bluetooth) is always "up" and needs no arming.
     */
    fun expectBulkTransfer(nodeId: String): Boolean = false

    /**
     * Keeps a link to [nodeId] open, or raises one, for a live call that wants its link between its bursts (a walkie
     * call, docs/VOICE_CALLS.md §3.11): a transport that tears idle links down keeps this one for a short TTL, which the
     * call renews by calling again. True when this transport holds or is raising a link. The default is
     * [expectBulkTransfer]: a transport whose links never idle out has nothing to hold.
     */
    fun holdLink(nodeId: String): Boolean = expectBulkTransfer(nodeId)

    /**
     * The [PairView] of the contact's direct link to [nodeId] while one is up, else null: what custody and the blob
     * exchange filter by when they answer a digest or an ask that crossed that link (ADR 2026-10.a5yj). Default null:
     * only the link plane has one.
     */
    suspend fun pairView(nodeId: String): PairView? = null

    /**
     * Whether a phone radio holds a live link to [nodeId] now — never a contact's direct Internet link: what *near*, *a
     * radio path* and *proof a radio carried it* mean, where [neighbors] means *a link to send on*. Default: [neighbors],
     * for a transport (a single radio, a fake) that has no other kind of link.
     */
    fun radioLinked(nodeId: String): Boolean = neighbors.value.any { it.nodeId == nodeId }

    /**
     * The identity of this plane's live link to [nodeId], opaque and compared with `===`: a new link to the same peer is a
     * new object, which is how custody tells a relink from the same link (the custody-carry-policy contract's §6). The same
     * object the plane stamps on what that link delivers ([InboundFrame.link], [ReceivedDigest.link]), non-null and distinct
     * per link. Default null: a plane that names no link object. A lock-free read that never calls into custody: custody
     * asks it, and a plane may read custody's progress under its own lock.
     */
    fun linkToken(nodeId: String): Any? = null

    /**
     * The plane and link a send to [nodeId] would go over now, or null when nothing holds the peer: what custody stamps a
     * release with. Default: this plane, when it holds the peer. [CompositeMeshTransport] answers with the child [send]
     * uses, Bluetooth first. Short, taking only the link's own locks (its [LinkCarrier.outbound]), and never calls into custody.
     */
    fun carrier(nodeId: String): LinkCarrier? =
        if (neighbors.value.any { it.nodeId == nodeId }) LinkCarrier(kind, linkToken(nodeId), linkProven(nodeId)) else null

    /**
     * Whether this plane's live link to [nodeId] proved the peer's node id (both ends carry the link proof, the link is
     * sealed, or it is a contact's direct link): the proof [InboundFrame.proven] stamps, read for the link a send would go
     * over now. Default false, which leaves custody's memo and credits unwritten. Lock-free, as [linkToken].
     */
    fun linkProven(nodeId: String): Boolean = false

    /**
     * Whether this plane is a phone radio whose links a direct link's signal may cross (`docs/DIRECT_LINKS.md` L-2-8):
     * Bluetooth or Wi-Fi Aware, by [kind]. Never a plane that only keeps the default kind, so a new child is no radio lane
     * until it says so; a fake or the mesh lab's radio, which stand in for a phone's, override it.
     */
    val phoneRadio: Boolean get() = kind == TransportKind.Bluetooth || kind == TransportKind.WifiAware

    /**
     * Whether [link] — a token this plane stamps ([InboundFrame.link]) or hands out ([linkToken]) — is a link whose bytes
     * ride the link seal (ADR 2026-11.8mhs), which also proved its peer. Default: a [app.getknit.knit.mesh.link.FramedLink]
     * that says so; a fake whose tokens are its own answers for them.
     */
    fun linkSealed(link: Any?): Boolean = (link as? app.getknit.knit.mesh.link.FramedLink)?.sealed == true

    /**
     * Whether [link] is a sealed link of this plane's and this plane a phone radio ([phoneRadio], [linkSealed]): the one
     * kind of link a direct link's signal crosses (`LinkSignalLane`, L-2-8), as the router reads it off the delivering link.
     * The composite asks its children.
     */
    fun radioLinkSealed(link: Any?): Boolean = phoneRadio && linkSealed(link)

    /**
     * Whether a phone radio holds a sealed link to [nodeId] now ([radioLinkSealed] of its [linkToken]): what
     * [sendShortRange] would carry a direct link's signal on (L-2-8). Default: this plane, when it is one holding such a link.
     */
    fun sealedRadioLinked(nodeId: String): Boolean = shortRange && !viaInternet && radioLinkSealed(linkToken(nodeId))

    /**
     * Whether a plane of [kind] still holds [link] as its live link to [nodeId]: false once that link ended or was replaced.
     * Lock-free, and never calls into custody, as [linkToken].
     */
    fun carries(
        kind: TransportKind,
        nodeId: String,
        link: Any?,
    ): Boolean = kind == this.kind && neighbors.value.any { it.nodeId == nodeId } && linkToken(nodeId) === link

    /**
     * Whether a file to [nodeId] would go out over a plane that rides the Internet ([viaInternet]): such a copy shares no
     * radio's pace budget, so it never parks behind a radio feed. Default false.
     */
    fun fileRidesInternet(nodeId: String): Boolean = false

    /**
     * The peers this transport holds a **free** direct link to (ADR 2026-10.a5yj, `docs/DIRECT_LINKS.md` L-7-11): one
     * made while neither end's network was metered, the one kind of link that carries an attachment beside a radio.
     * Default none: only the link plane makes one.
     */
    val freeLinked: StateFlow<Set<String>> get() = NO_FREE_LINKS

    /** Whether [nodeId] is in [freeLinked] now. */
    fun freeLinkTo(nodeId: String): Boolean = nodeId in freeLinked.value

    /**
     * Asks for a free link to [nodeId] to carry the attachment [blobKey] beside a radio (L-7-11): true when one is up or
     * being raised, so the caller may wait for [freeLinked] to name the peer; false when none will come for it — the
     * link would not carry that blob, this phone's network is metered, or the contact cannot be offered a link now.
     * Never waits for the link. Default false.
     */
    suspend fun raiseFreeLink(
        nodeId: String,
        blobKey: String,
    ): Boolean = false

    /**
     * Whether [nodeId], holding the attachment [blobKey], may raise a free link to this phone for it (L-7-11): the pair
     * qualifies for a link and a link between them would carry that blob. Nothing of this phone's own state — its network,
     * its switch, its backoff — counts: the holder decides with its own, and an asker that waits too long only widens
     * later, where one that waits too short takes a second copy. What an asker's grace counts on, as it counts on a
     * [BulkRoute.Reachable] plane. Default false.
     */
    suspend fun freeLinkMay(
        nodeId: String,
        blobKey: String,
    ): Boolean = false

    /**
     * Whether a free link to [nodeId] is up or still being raised ([raiseFreeLink]): what a copy waiting for one reads,
     * so it goes to the radio as soon as the attempt ends without one. Default false.
     */
    fun freeLinkRaising(nodeId: String): Boolean = false

    /**
     * Whether the links hold a free link to [nodeId] that would carry the attachment [blobKey] and that may not be in
     * [freeLinked] yet: its punch is up and it counts as free, and this end's handshake may still be running (#295). The
     * peer's end can publish first and ask over the radio, which nothing orders behind this end's publish, so the holder
     * takes the ask as one for the link about to be published, and [raiseFreeLink]'s wait carries the copy. A link only
     * being attempted is not one: an asker that counts on a free link has seen it up, and an ask from outside that window
     * stays refused (ADR 2026-10.a5yj). Default false.
     */
    suspend fun freeLinkComing(
        nodeId: String,
        blobKey: String,
    ): Boolean = false

    /**
     * How a file from [nodeId] would most likely reach us: over a live high-throughput link, over one such a plane
     * can raise, or over neither ([BulkRoute]). A read of the plane's own sets, cheap and non-blocking, for
     * `BlobExchange` to put a Wi-Fi Aware neighbour ahead of a Bluetooth-only one when it picks whom to ask first.
     * The default answers from this transport's own [neighbors] and [reachable], and only for a
     * [highThroughput] one; the composite asks its high-throughput child.
     */
    fun bulkRouteTo(nodeId: String): BulkRoute =
        when {
            !highThroughput -> BulkRoute.None
            neighbors.value.any { it.nodeId == nodeId } -> BulkRoute.Linked
            reachable.value.any { it.nodeId == nodeId } -> BulkRoute.Reachable
            else -> BulkRoute.None
        }

    /**
     * The files whose bytes are streaming **in** on a live link right now — a `FILE_HEADER` has arrived and
     * its `FILE_END` has not — by key, with how far each has got. `BlobExchange` reads only the keys, so a blob
     * already on the way is neither wanted again nor re-asked for on the 60 s tick: a re-ask against a slow
     * BLE transfer bought a second full copy from every holder (work item #79). The chat reads the bytes and
     * the declared total to draw the attachment's progress (#115). A pull, like the side scan's
     * `streamInFlight` (ADR 2026-09.u8qj), so there is no memo to expire or abort to signal — a torn link
     * clears its own state and the next tick asks again. Default empty: a plane with no data path (LoRa)
     * carries no files.
     *
     * A file stays here past its `FILE_END`, whole, until the consumer of [incomingFiles] has taken it
     * ([fileTaken]): between the link's end and the store's own mark (`BlobStore.storing`) it sits in the cache, in
     * this transport's buffer and behind the consumer's earlier files, and a want or a first ask's timer that read
     * the link and the store there found the bytes nowhere and asked again (#138).
     */
    fun arrivingFiles(): Map<String, ArrivingFile> = emptyMap()

    /**
     * The consumer of [incomingFiles] is done with [key] from [fromNodeId] — stored, refused, or dropped — so it
     * stops counting in [arrivingFiles]. Idempotent; a key no live link holds is a no-op. Default no-op: a plane
     * with no data path carries no files.
     */
    fun fileTaken(
        fromNodeId: String,
        key: String,
    ) {}

    /**
     * True while a file from [nodeId] is streaming in on a live link: its `FILE_HEADER` is in and its `FILE_END` is
     * not. A link delivers in order, so anything that peer has already fed us is behind this file in the stack's
     * buffer. `BlobExchange` holds the 60 s re-ask to that peer until it is false: an ask for a blob still in the
     * buffer finds the holder done feeding it, and buys a second copy (#121). Default false: a plane with no data
     * path carries no files.
     */
    fun fileArrivingFrom(nodeId: String): Boolean = false

    /**
     * How long the file streaming in from [nodeId] has left, at its rate so far: what `BlobExchange` weighs before its
     * fetch waits out that peer's stream of another file (ADR 2026-10.nsr7). Null when nothing streams in from it, or
     * no rate or size is known yet. Default null.
     */
    fun fileArrivingEtaMs(nodeId: String): Long? = null

    /**
     * [nodeId] withdrew its ask for [key] (a `blobcancel`, ADR 2026-10.nsr7): one copy of it queued to that peer and not
     * yet streaming is dropped from its link. True when one was. Default false: a plane with no data path queues none.
     */
    fun cancelQueuedFile(
        nodeId: String,
        key: String,
    ): Boolean = false

    /**
     * True while a file under [key] is queued on, or streaming over, a live link toward [nodeId] — from the
     * enqueue [sendFile] accepted to the end of the stream, and after it for as long as that link goes on
     * feeding [nodeId] a later file, which the stack delivers behind it (#121). Read by `BlobExchange.onRequest`
     * so a re-ask (an older build's, one whose serve is still queued behind a multi-minute blob to the same peer,
     * or one that crossed the copy in the stack's buffer) never queues a second copy behind the first (#79).
     * Default false.
     */
    fun fileInFlightTo(
        nodeId: String,
        key: String,
    ): Boolean = false

    /**
     * The copy of the file under [key] a link toward [nodeId] is feeding, when that link's feeds share one pace budget —
     * a Bluetooth link not on Coded (ADR 2026-10.8jwn) — and the copy is streaming, or queued with nothing else
     * streaming so the writer is about to take it. Null otherwise: a copy queued behind another file is not fed yet,
     * and one fed in full no longer is, unlike [fileInFlightTo]. Read by `BlobExchange.onRequest`, which feeds one such
     * copy of a blob at a time and parks the rest while it is [FileFeed.live] (ADR 2026-10.g24x, 2026-10.nsr7). Default
     * null: a plane whose feeds take nothing from each other is never waited on.
     */
    fun fileFeed(
        nodeId: String,
        key: String,
    ): FileFeed? = null

    /**
     * The rate, in bytes a second, a file fed to [nodeId] now would most likely go at: the rate its link last measured
     * from a receiver's reports, else the share its pace would give it beside the feeds already going. `BlobExchange`
     * serves the fastest parked ask first, and serves one beside a slower feed only when its own copy would end first
     * (ADR 2026-10.nsr7). Default 0: unknown, which never goes ahead of a feed.
     */
    fun expectedFileRate(nodeId: String): Int = 0

    /**
     * [nodeId] reported how much of the file under [key] it holds ([FrameType.BLOB_PROGRESS], ADR 2026-10.nsr7): the
     * link streaming that key to it takes the report, and every other link ignores it. Default: ignored.
     */
    fun onFileProgress(
        nodeId: String,
        key: String,
        held: Long,
        ms: Long,
    ) {}

    /**
     * Every couple of seconds of chunks of a file streaming in on a link whose feeds share one pace budget, how much of
     * it is held ([FileProgress]): `BlobExchange` sends it back to the sender as a `blobprog` (ADR 2026-10.nsr7). A
     * stall emits nothing. Default: never.
     */
    val fileProgress: Flow<FileProgress> get() = emptyFlow()

    /**
     * Fires when a link of this transport changes how long a file's feed has left: it ends the stream, fed or not (on the
     * writer the write woke, so a holder that parked asks behind that feed serves them while the CPU is up, ADR
     * 2026-10.g24x); the pace settles or moves; the first progress report measures it (ADR 2026-10.nsr7). A bare poke:
     * the holder re-reads its parked asks. Default: never.
     */
    val fileFeedsChanged: Flow<Unit> get() = emptyFlow()

    /**
     * How many files the plane a file to [nodeId] would ride is feeding right now, this node's own sends: what a
     * `blobhas` answer names as its `load` (ADR 2026-10.6e5t). A Bluetooth holder splits one pace budget across every
     * link it is feeding (ADR 2026-10.8jwn), so an asker choosing between two holders takes the less loaded one.
     * Default 0: a plane with no data path feeds nothing.
     */
    fun feedingLoad(nodeId: String): Int = 0

    /**
     * True while the live link to [nodeId] runs far below its plane's pace — Bluetooth on the Coded PHY, which the
     * experiment paces apart (ADR 2026-10.yvn6). An asker ranks a holder on such a link after one on a full-speed
     * link (ADR 2026-10.6e5t). Default false.
     */
    fun slowLinkTo(nodeId: String): Boolean = false

    /** Sends [wire] to one neighbor, or to all neighbors when [to] is null. */
    suspend fun send(
        wire: WireEnvelope,
        to: Peer? = null,
    )

    /**
     * Sends [wire] to the neighbor [to] over the quickest link this transport holds to it: for a frame that is live or
     * lost and wants latency over the steadiest plane — a walkie chunk (docs/VOICE_CALLS.md §3.11). The default is
     * [send]; the composite prefers its [highThroughput] child when that child holds a link to [to].
     */
    suspend fun sendLive(
        wire: WireEnvelope,
        to: Peer,
    ) = send(wire, to)

    /**
     * Sends [wire] to [to] over a phone radio's sealed link to it ([sealedRadioLinked]), and over nothing else: never a
     * contact's direct link, LoRa, a side channel or the coordination plane. A direct link's signal (L-2-8), point to point
     * and never custodied. True when such a link took it; false, sending nothing, when none holds [to]. The pick and the
     * send are one step, so a caller never asks first and sends on another link after.
     */
    suspend fun sendShortRange(
        wire: WireEnvelope,
        to: Peer,
    ): Boolean {
        if (!sealedRadioLinked(to.nodeId)) return false
        send(wire, to)
        return true
    }

    /**
     * True while the link [sendLive] would carry a frame to [nodeId] on is near its floor: its link-RSSI reads put it at
     * the fade threshold, or they stopped answering. A walkie chunk then goes through a relay as well as over that link
     * (docs/VOICE_CALLS.md §3.11, ADR 2026-10.79yb's ninth amendment), since a dying link keeps counting as a path until
     * its supervision timeout. False with no such link, or on a plane that cannot tell. Default false.
     */
    fun liveLinkFading(nodeId: String): Boolean = false

    /**
     * Best-effort **coordination-plane** fan-out of [wire] to every neighbor at once, with **no data path** —
     * a fast path for a frame small enough to ride the tiny Wi-Fi Aware message channel (~255 B/message;
     * toward capable peers the Wi-Fi Aware transport compacts/deflates the framing and can split one frame
     * across ≤ 3 messages, so somewhat larger frames ride too — `mesh/link/FastFrameCodec`). Because it
     * needs no NDP it reaches every neighbor simultaneously (the closest thing to a star on hardware capped at
     * one data path at a time), instead of waiting for a cue-driven pairwise sync. The reliable path (the
     * normal [send] flood + store-and-forward custody) always runs regardless; this only makes a small frame
     * *also* arrive near-instantly, deduped by the receiver's [MeshRouter] SeenSet. Default no-op — only a
     * transport with a message channel (Wi-Fi Aware) overrides it; the fakes ignore it.
     */
    fun fastFanout(wire: WireEnvelope) {}

    /**
     * Best-effort **coordination-plane** send of [wire] to a single peer [to] — the targeted sibling of
     * [fastFanout], for a small point-to-point reply that must reach one node with **no data path** (e.g. a
     * broadcast/group delivery receipt back to the message's author, which works whether the message arrived
     * over an NDP flood or a coordination-plane fast-fanout). No-op if [to] isn't currently reachable over the
     * coordination plane or no eligible encoding fits (~255 B/message; the Wi-Fi Aware transport compacts and
     * fragments ≤ 3 messages toward capable peers, which is what lets a sealed receipt ride). Default no-op —
     * only a transport with
     * a message channel (Wi-Fi Aware) overrides it; the fakes ignore it.
     */
    fun fastSend(
        wire: WireEnvelope,
        to: Peer,
    ) {}

    /**
     * Sends a file (avatar or attachment) tagged with [meta] to a single neighbor. Returns whether the
     * transfer was **accepted for delivery** (enqueued on a live link, or scheduled by the composite's
     * fast-plane wait); false means no live route existed — the file went nowhere and the caller's
     * event-driven retry (neighbor join / periodic re-offer) is the recovery. Best-effort: true does not
     * guarantee the bytes arrive (the link can still die mid-stream).
     */
    suspend fun sendFile(
        file: File,
        to: Peer,
        meta: FileMeta,
    ): Boolean

    /**
     * Advertises the custody message [ids] we hold to a single neighbor [to] over the data-path socket (an
     * [app.getknit.knit.mesh.link.LinkFraming.Type.DIGEST] record), so it replies with only the frames we
     * lack. Default no-op — only a transport with a data path overrides it; the fakes/demo ignore it.
     */
    suspend fun sendDigest(
        to: Peer,
        ids: List<String>,
    ) {}
}
